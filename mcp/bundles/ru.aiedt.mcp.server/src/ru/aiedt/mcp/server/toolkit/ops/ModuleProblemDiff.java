/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.diagnostics.Severity;
import org.eclipse.xtext.validation.CheckMode;
import org.eclipse.xtext.validation.IResourceValidator;
import org.eclipse.xtext.validation.Issue;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.support.WorkspacePhase;

/** Multiset difference of two snapshots from the same validator and module. */
final class ModuleProblemDiff
{
    static final int LIMIT = 20;

    private static final long BUDGET_NANOS = TimeUnit.SECONDS.toNanos(3);

    private static final ThreadPoolExecutor VALIDATOR = new ThreadPoolExecutor(1, 1, 0,
        TimeUnit.MILLISECONDS, new SynchronousQueue<>(), task -> {
            Thread thread = new Thread(task, "aiedt-module-problem-diff"); //$NON-NLS-1$
            thread.setDaemon(true);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());

    record Finding(int line, String severity, String message, String checkId)
    {
        private Key key()
        {
            return new Key(severity, checkId, message);
        }
    }

    record Added(Finding problem, boolean uncertain) { }

    record Result(List<Added> added, int newTotal, int previous, int resolved, int uncertain)
    {
        boolean truncated()
        {
            return added.size() < newTotal;
        }
    }

    record Validation(boolean checked, String reason, List<Finding> findings)
    {
        static Validation checked(List<Finding> findings)
        {
            return new Validation(true, null, List.copyOf(findings));
        }

        static Validation unavailable(String reason)
        {
            return new Validation(false, reason, List.of());
        }
    }

    record Report(String status, String reason, String body) { }

    private record Key(String severity, String checkId, String message) { }

    /** Exact line mappings for unique text lines; storage is linear in module size. */
    private static final class LineMap
    {
        private final int[] oldToNew;

        private LineMap(int[] oldToNew)
        {
            this.oldToNew = oldToNew;
        }

        Integer newLine(int oldLine)
        {
            return oldLine > 0 && oldLine <= oldToNew.length && oldToNew[oldLine - 1] > 0
                ? Integer.valueOf(oldToNew[oldLine - 1]) : null;
        }
    }

    private static final Comparator<Finding> ORDER = Comparator
        .comparingInt((Finding finding) -> "ERROR".equals(finding.severity) ? 0 : 1) //$NON-NLS-1$
        .thenComparingInt(finding -> finding.line > 0 ? finding.line : Integer.MAX_VALUE)
        .thenComparing(Finding::checkId).thenComparing(Finding::message);

    private ModuleProblemDiff() { }

    static String notChecked(List<String> before, String reason)
    {
        Validation unavailable = Validation.unavailable(reason);
        return render(before, before, unavailable, unavailable);
    }

    static Report notCheckedReport(List<String> before, String reason)
    {
        return new Report("notChecked", reason, notChecked(before, reason)); //$NON-NLS-1$
    }

    static int maximumConcurrentPasses()
    {
        return VALIDATOR.getMaximumPoolSize();
    }

    private static boolean isCancelled(long deadline, boolean interrupted)
    {
        return interrupted || System.nanoTime() >= deadline;
    }

    static String render(List<String> before, List<String> after, Validation oldValidation,
        Validation newValidation)
    {
        return report(before, after, oldValidation, newValidation).body;
    }

    static Report report(List<String> before, List<String> after, Validation oldValidation,
        Validation newValidation)
    {
        LineMap lineMap = lineMap(before, after);
        return report(before, after, oldValidation, newValidation, lineMap);
    }

    private static Report report(List<String> before, List<String> after, Validation oldValidation,
        Validation newValidation, LineMap lineMap)
    {
        StringBuilder text = new StringBuilder();
        text.append("validationDiffScope: isolatedModuleBsl\n"); //$NON-NLS-1$
        if (!oldValidation.checked || !newValidation.checked)
        {
            String reason = !oldValidation.checked ? oldValidation.reason : newValidation.reason;
            text.append("validationDiffStatus: notChecked\n") //$NON-NLS-1$
                .append("validationDiffReason: ").append(safe(reason)).append('\n') //$NON-NLS-1$
                .append("\n**Module validation difference was not checked:** ") //$NON-NLS-1$
                .append(safe(reason))
                .append(". This isolated BSL check excludes background project checks and may miss " //$NON-NLS-1$
                    + "undefined-variable even at zero. Use diagnostics operation=revalidate_objects " //$NON-NLS-1$
                    + "for the object, then diagnostics operation=get_project_errors for project findings."); //$NON-NLS-1$
            return new Report("notChecked", reason, text.toString()); //$NON-NLS-1$
        }

        Result diff = compare(before, after, oldValidation.findings, newValidation.findings, lineMap);
        text.append("validationDiffStatus: checked\n") //$NON-NLS-1$
            .append("validationPrevious: ").append(diff.previous).append('\n') //$NON-NLS-1$
            .append("validationResolved: ").append(diff.resolved).append('\n') //$NON-NLS-1$
            .append("validationNewTotal: ").append(diff.newTotal).append('\n') //$NON-NLS-1$
            .append("\n**New module problems (after write):**\n"); //$NON-NLS-1$
        if (diff.added.isEmpty())
        {
            text.append("None."); //$NON-NLS-1$
        }
        else
        {
            for (Added added : diff.added)
            {
                Finding finding = added.problem;
                text.append("- ").append(finding.severity).append(" line ").append(finding.line)
                    .append(" [").append(safe(finding.checkId)).append("]: ")
                    .append(safe(finding.message));
                if (added.uncertain)
                {
                    text.append(" (match uncertain)"); //$NON-NLS-1$
                }
                text.append('\n');
            }
            if (diff.truncated())
            {
                text.append("- ... ").append(diff.newTotal - diff.added.size()) //$NON-NLS-1$
                    .append(" more new problem(s) omitted.\n"); //$NON-NLS-1$
            }
        }
        text.append("\n**Previous module problems (before write):**\n"); //$NON-NLS-1$
        if (oldValidation.findings.isEmpty())
        {
            text.append("None."); //$NON-NLS-1$
        }
        else
        {
            for (Finding finding : oldValidation.findings.subList(0,
                Math.min(LIMIT, oldValidation.findings.size())))
            {
                Integer currentLine = lineMap.newLine(finding.line);
                text.append("- ").append(finding.severity).append(" line ")
                    .append(currentLine != null ? currentLine : finding.line);
                if (currentLine != null && currentLine.intValue() != finding.line)
                {
                    text.append(" (was line ").append(finding.line).append(')'); //$NON-NLS-1$
                }
                else if (currentLine == null && !before.equals(after))
                {
                    text.append(" (original line ").append(finding.line).append(')'); //$NON-NLS-1$
                }
                text.append(" [").append(safe(finding.checkId)).append("]: ") //$NON-NLS-1$
                    .append(safe(finding.message)).append('\n');
            }
        }
        text.append("\nThis isolated BSL check excludes background project checks and may miss " //$NON-NLS-1$
            + "undefined-variable even at zero. Use diagnostics operation=revalidate_objects " //$NON-NLS-1$
            + "for the object, then diagnostics operation=get_project_errors for project findings."); //$NON-NLS-1$
        return new Report("checked", null, text.toString()); //$NON-NLS-1$
    }

    private static LineMap lineMap(List<String> before, List<String> after)
    {
        Map<String, Integer> oldPositions = new HashMap<>();
        Set<String> repeatedOld = new HashSet<>();
        for (int i = 0; i < before.size(); i++)
        {
            String line = before.get(i);
            if (oldPositions.putIfAbsent(line, i + 1) != null)
            {
                repeatedOld.add(line);
            }
        }
        Map<String, Integer> newCounts = new HashMap<>();
        for (String line : after)
        {
            newCounts.merge(line, 1, Integer::sum);
        }
        int[] oldToNew = new int[before.size()];
        for (int i = 0; i < after.size(); i++)
        {
            String line = after.get(i);
            Integer oldLine = oldPositions.get(line);
            if (oldLine == null || repeatedOld.contains(line) || newCounts.get(line).intValue() != 1)
            {
                continue;
            }
            oldToNew[oldLine.intValue() - 1] = i + 1;
        }
        return new LineMap(oldToNew);
    }

    static String validateAndRender(IProject project, List<String> before, List<String> after)
    {
        return validateAndReport(project, before, after).body;
    }

    static Report validateAndReport(IProject project, List<String> before, List<String> after)
    {
        if (WorkspacePhase.busy())
        {
            return report(before, after, Validation.unavailable("workspace background validation is busy"), //$NON-NLS-1$
                Validation.unavailable("workspace background validation is busy")); //$NON-NLS-1$
        }
        long deadline = System.nanoTime() + BUDGET_NANOS;
        Future<Report> future;
        try
        {
            future = VALIDATOR.submit(() -> validateAndRenderSequentially(project, before, after, deadline));
        }
        catch (RuntimeException e)
        {
            return notCheckedReport(before, "module validation is busy"); //$NON-NLS-1$
        }
        try
        {
            long remaining = deadline - System.nanoTime();
            return future.get(Math.max(1, remaining), TimeUnit.NANOSECONDS);
        }
        catch (TimeoutException e)
        {
            future.cancel(true);
            return notCheckedReport(before, "three-second validation budget expired"); //$NON-NLS-1$
        }
        catch (InterruptedException e)
        {
            future.cancel(true);
            Thread.currentThread().interrupt();
            return notCheckedReport(before, "validation was interrupted"); //$NON-NLS-1$
        }
        catch (ExecutionException e)
        {
            return notCheckedReport(before, "BSL validator unavailable: " + safe(e.getCause() == null //$NON-NLS-1$
                ? e.getMessage() : e.getCause().getMessage()));
        }
    }

    private static Report validateAndRenderSequentially(IProject project, List<String> before,
        List<String> after, long deadline)
    {
        LineMap lineMap = lineMap(before, after);
        Validation[] results = new Validation[2];
        String[] sources = {String.join("\n", before), String.join("\n", after)}; //$NON-NLS-1$
        for (int i = 0; i < sources.length; i++)
        {
            if (isCancelled(deadline, Thread.currentThread().isInterrupted()))
            {
                results[i] = Validation.unavailable("validation was interrupted or the three-second budget expired"); //$NON-NLS-1$
                break;
            }
            try
            {
                List<Finding> findings = validateOne(project, sources[i], deadline);
                if (isCancelled(deadline, Thread.currentThread().isInterrupted()))
                {
                    results[i] = Validation.unavailable("validation was interrupted or the three-second budget expired"); //$NON-NLS-1$
                    break;
                }
                results[i] = Validation.checked(findings);
            }
            catch (Exception e)
            {
                results[i] = Validation.unavailable("BSL validator unavailable: " //$NON-NLS-1$
                    + safe(e.getMessage()));
                break;
            }
        }
        if (results[0] == null)
        {
            results[0] = Validation.unavailable("previous module text was not checked"); //$NON-NLS-1$
        }
        if (results[1] == null)
        {
            results[1] = Validation.unavailable("three-second validation budget expired"); //$NON-NLS-1$
        }
        return report(before, after, results[0], results[1], lineMap);
    }

    private static List<Finding> validateOne(IProject project, String source, long deadline)
        throws Exception
    {
        URI lookup = BslModuleAccess.BSL_LOOKUP_URI;
        IResourceServiceProvider services = IResourceServiceProvider.Registry.INSTANCE
            .getResourceServiceProvider(lookup);
        if (services == null)
        {
            throw new IllegalStateException("BSL language services are unavailable"); //$NON-NLS-1$
        }
        IResourceValidator validator = services.get(IResourceValidator.class);
        if (validator == null)
        {
            throw new IllegalStateException("BSL validator is unavailable"); //$NON-NLS-1$
        }
        com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider provider =
            services.get(com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider.class);
        if (provider == null)
        {
            Activator activator = Activator.getDefault();
            provider = activator == null ? null : activator.getResourceSetProvider();
        }
        if (provider == null)
        {
            throw new IllegalStateException("BSL resource-set provider is unavailable"); //$NON-NLS-1$
        }
        ResourceSet resourceSet = provider.get(project);
        if (resourceSet == null)
        {
            throw new IllegalStateException("BSL resource set is unavailable"); //$NON-NLS-1$
        }
        URI uri = URI.createPlatformResourceURI("/" + project.getName() + "/.aiedt-validation/" //$NON-NLS-1$
            + UUID.randomUUID() + ".bsl", true); //$NON-NLS-1$
        Resource created = resourceSet.createResource(uri);
        if (!(created instanceof XtextResource))
        {
            if (created != null)
            {
                resourceSet.getResources().remove(created);
            }
            throw new IllegalStateException("isolated BSL validation resource is unavailable"); //$NON-NLS-1$
        }
        XtextResource resource = (XtextResource)created;
        try
        {
            resource.load(new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)), null);
            List<Finding> findings = new ArrayList<>();
            for (Issue issue : validator.validate(resource, CheckMode.ALL,
                () -> isCancelled(deadline, Thread.currentThread().isInterrupted())))
            {
                String severity = issue.getSeverity() == Severity.ERROR ? "ERROR" //$NON-NLS-1$
                    : issue.getSeverity() == Severity.INFO ? "INFO" : "WARNING"; //$NON-NLS-1$ //$NON-NLS-2$
                findings.add(new Finding(issue.getLineNumber() == null ? -1 : issue.getLineNumber(),
                    severity, issue.getMessage() == null ? "" : issue.getMessage(), //$NON-NLS-1$
                    issue.getCode() == null ? "" : issue.getCode())); //$NON-NLS-1$
            }
            return findings;
        }
        finally
        {
            try
            {
                resource.unload();
            }
            finally
            {
                resourceSet.getResources().remove(resource);
            }
        }
    }

    private static String safe(String value)
    {
        return value == null || value.isBlank() ? "unknown" : value.replace('\n', ' ').replace('\r', ' '); //$NON-NLS-1$
    }

    static Result compare(List<String> before, List<String> after, List<Finding> oldFindings,
        List<Finding> newFindings)
    {
        return compare(before, after, oldFindings, newFindings, lineMap(before, after));
    }

    private static Result compare(List<String> before, List<String> after, List<Finding> oldFindings,
        List<Finding> newFindings, LineMap lineMap)
    {
        Map<Key, List<Finding>> oldGroups = group(oldFindings);
        Map<Key, List<Finding>> newGroups = group(newFindings);

        int previous = 0;
        int uncertain = 0;
        List<Added> added = new ArrayList<>();
        for (var entry : newGroups.entrySet())
        {
            List<Finding> old = oldGroups.getOrDefault(entry.getKey(), List.of());
            List<Finding> now = entry.getValue();
            previous += Math.min(old.size(), now.size());

            // Match on the mapped, unchanged line first. All other pairing is by count only.
            Map<Integer, Integer> remainingByLine = new HashMap<>();
            for (Finding finding : old)
            {
                Integer mapped = before.equals(after) && finding.line > 0
                    ? Integer.valueOf(finding.line) : lineMap.newLine(finding.line);
                if (mapped != null)
                {
                    remainingByLine.merge(mapped, 1, Integer::sum);
                }
            }
            List<Finding> unmatched = new ArrayList<>();
            for (Finding finding : now)
            {
                int candidates = remainingByLine.getOrDefault(finding.line, 0);
                if (candidates > 0)
                {
                    remainingByLine.put(finding.line, candidates - 1);
                }
                else
                {
                    unmatched.add(finding);
                }
            }
            int stronglyMatched = now.size() - unmatched.size();
            int weakMatches = Math.min(old.size() - stronglyMatched, unmatched.size());
            uncertain += weakMatches;
            for (int i = weakMatches; i < unmatched.size(); i++)
            {
                added.add(new Added(unmatched.get(i), weakMatches > 0));
            }
        }
        added.sort(Comparator.comparing(Added::problem, ORDER));
        return new Result(List.copyOf(added.subList(0, Math.min(LIMIT, added.size()))), added.size(),
            previous, oldFindings.size() - previous, uncertain);
    }

    private static Map<Key, List<Finding>> group(List<Finding> findings)
    {
        Map<Key, List<Finding>> result = new LinkedHashMap<>();
        for (Finding finding : findings.stream().sorted(ORDER).toList())
        {
            result.computeIfAbsent(finding.key(), ignored -> new ArrayList<>()).add(finding);
        }
        return result;
    }

}
