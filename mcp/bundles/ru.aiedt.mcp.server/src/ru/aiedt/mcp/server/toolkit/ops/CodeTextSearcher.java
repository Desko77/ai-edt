/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceVisitor;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.OperationCanceledException;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.settings.ToolParamSettings;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.MarkdownContainment;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.MarkdownTableHelper;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.TimeoutArgs;
import ru.aiedt.mcp.server.support.modules.IModuleSource;
import ru.aiedt.mcp.server.support.modules.ModuleSources;
import ru.aiedt.mcp.server.support.ToolCallScope;

/**
 * Searches the text of every BSL module in a project, plainly or by regex, and answers with the
 * matches and their surroundings, a bare count, or a per-file tally.
 * <p>
 * No model is loaded: the file bytes are read and scanned, so the search works on a project the index
 * has not caught up with. A per-file pre-filter skips a file whose whole text cannot match before it
 * is split into lines, which is what makes an unfiltered search over a large configuration
 * bearable. A match may span lines - a pattern whose whitespace runs across a line break - and is
 * filed under the line it starts on. A soft wall-clock budget bounds that search - when it runs out
 * the partial results come back under a banner rather than nothing at all. The same budget is read
 * while a pattern is matching, not only between files: a caller's pattern whose quantifiers
 * backtrack without progress is stopped in the module it hangs on, that module is named in the
 * banner, and its hits are reported as incomplete.
 * </p>
 */
public class CodeTextSearcher
    implements IMcpTool
{
    private static final int MAX_RESULTS_CAP = 500;

    private static final int CONTEXT_LINES_CAP = 5;

    private static final int TIMEOUT_MIN_SECONDS = 5;

    private static final int TIMEOUT_MAX_SECONDS = 120;

    private static final int TOP_FILES = 5;

    /**
     * How many characters the matcher may read between two looks at the clock. Small enough that
     * the delay after the budget runs out is a fraction of a millisecond, large enough that the
     * check does not weigh on an ordinary scan.
     */
    private static final int MATCH_CLOCK_STRIDE = 1 << 12;

    /**
     * A checkpoint called before each scan pass. Production passes a no-op; a test may raise the
     * cancellation flag or throw at a chosen pass without building a pattern that exhausts the
     * stack.
     */
    @FunctionalInterface
    interface PassProbe
    {
        /**
         * @param pass 1 for the initial scan, 2 for the flexible-whitespace retry
         */
        void beforePass(int pass);

        default long retryDeadline(long deadline)
        {
            return deadline;
        }

        default void beforeVisit(int pass, IResource resource) throws CoreException
        {
            // No-op in production.
        }
    }

    /** What the flexible-whitespace retry produced, filled by the guarded worker. */
    private static final class RetryRun
    {
        SearchCollector collector;

        /** An {@link OperationCanceledException} left the walk without a recorded budget or cancel. */
        boolean stoppedByCancelSignal;

        /** The walk itself failed. Not a spent time budget and not an interrupt. */
        CoreException walkFailure;
    }

    @Override
    public String getName()
    {
        return "search_in_code"; //$NON-NLS-1$
    }

    @Override
    public String getDescription()
    {
        return "Back-compat alias of `code_search` `operation=text_search`; prefer the facade for new prompts. " //$NON-NLS-1$
            + "Full-text search across all BSL modules of a project - or of every open " //$NON-NLS-1$
            + "project when projectName is omitted - literal or regex, with context " //$NON-NLS-1$
            + "lines, case sensitivity, and file/metadata-type filters. " //$NON-NLS-1$
            + "Use outputMode 'count' or 'files' for a cheap probe before a full search. " //$NON-NLS-1$
            + "wholeWord=true matches whole tokens only (avoids 'КурсыВалют' matching 'КурсыВалютРасчетов'). " //$NON-NLS-1$
            + "compact=true trims large result sets to the first N hits plus summary stats. " //$NON-NLS-1$
            + "On large configurations, narrow with metadataType or fileMask rather than raising timeoutSeconds."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", //$NON-NLS-1$
                "The EDT project to search in. Omit to search every open project that has "
                    + "sources - the answer then names them, so an empty result says how "
                    + "widely it was looked for.") //$NON-NLS-1$
            .stringProperty("query", "Literal text or a regex pattern to look for (required)", true) //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("caseSensitive", "Whether letter case must match exactly. Default: false") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("isRegex", "Treat query as a regular expression rather than literal text. Default: false") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("maxResults", //$NON-NLS-1$
                "Ceiling on how many matches come back with context. Default: 100, max: 500") //$NON-NLS-1$
            .integerProperty("contextLines", //$NON-NLS-1$
                "Number of surrounding lines to include before/after each match. Default: 2, max: 5") //$NON-NLS-1$
            .integerProperty("linesBefore", //$NON-NLS-1$
                "Lines shown BEFORE a match (asymmetric context). Falls back to contextLines when omitted. " //$NON-NLS-1$
                    + "Pair with linesAfter for grep -B/-A style output.") //$NON-NLS-1$
            .integerProperty("linesAfter", //$NON-NLS-1$
                "Lines shown AFTER a match (asymmetric context). Falls back to contextLines when omitted.") //$NON-NLS-1$
            .stringProperty("fileMask", //$NON-NLS-1$
                "Keep only modules whose path contains this substring (e.g. 'CommonModules' or 'Documents/SalesOrder')") //$NON-NLS-1$
            .stringProperty("metadataType", //$NON-NLS-1$
                "Narrows the search to one metadata kind: 'documents', 'catalogs', 'commonModules', " //$NON-NLS-1$
                    + "'informationRegisters', 'accumulationRegisters', 'reports', 'dataProcessors', " //$NON-NLS-1$
                    + "'exchangePlans', 'businessProcesses', 'tasks', 'constants', 'commonCommands', " //$NON-NLS-1$
                    + "'commonForms', 'webServices', 'httpServices'. Tighter and more dependable than fileMask.") //$NON-NLS-1$
            .stringProperty("outputMode", //$NON-NLS-1$
                "Controls the shape of the reply: 'full' returns matches with context (the default), 'count' " //$NON-NLS-1$
                    + "gives just the total (fastest), 'files' lists per-file hit counts with no context") //$NON-NLS-1$
            .booleanProperty("wholeWord", //$NON-NLS-1$
                "Limit hits to whole tokens - 'КурсыВалют' will not match 'КурсыВалютРасчетов'. " //$NON-NLS-1$
                    + "Wraps the query (or regex) in word boundaries (\\b...\\b). Default: false.") //$NON-NLS-1$
            .booleanProperty("compact", //$NON-NLS-1$
                "When outputMode=full, trims the reply to the first maxResults matches plus " //$NON-NLS-1$
                    + "summary statistics and the busiest 5 files by hit count. Useful for large result sets " //$NON-NLS-1$
                    + "when context budget is tight. Default: false.") //$NON-NLS-1$
            .integerProperty("timeoutSeconds", //$NON-NLS-1$
                "Soft wall-clock budget for the file scan, in seconds (default 25, range 5-120). On a " //$NON-NLS-1$
                    + "very large configuration (thousands of objects) an unfiltered search can outrun it; " //$NON-NLS-1$
                    + "the tool then returns whatever partial results it gathered, with a hint to narrow " //$NON-NLS-1$
                    + "via metadataType / fileMask. Narrowing the search beats raising this value.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String query = JsonUtils.extractStringArgument(params, "query"); //$NON-NLS-1$
        if (query == null || query.isEmpty())
        {
            return "search-results.md"; //$NON-NLS-1$
        }
        String safe = query.replaceAll("[^a-zA-Z0-9\\u0400-\\u04ff]", "-").toLowerCase(); //$NON-NLS-1$ //$NON-NLS-2$
        if (safe.length() > 40)
        {
            safe = safe.substring(0, 40);
        }
        return "search-" + safe + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        return execute(params, Pattern::compile, pass -> { });
    }

    /**
     * Runs a search with the compiler and pass probe the caller supplies. Production uses
     * {@link Pattern#compile} and a no-op probe; the test seam throws a stack overflow or raises
     * cancellation at a chosen pass without a hostile pattern or input.
     *
     * @param params the tool arguments
     * @param patternCompiler builds the search patterns
     * @param passProbe called before each scan pass
     * @return the answer
     */
    String execute(Map<String, String> params, RegexStackGuard.PatternCompiler patternCompiler,
        PassProbe passProbe)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String query = JsonUtils.extractStringArgument(params, "query"); //$NON-NLS-1$

        if (query == null || query.isEmpty())
        {
            return "Error: query is required"; //$NON-NLS-1$
        }

        boolean caseSensitive = JsonUtils.extractBooleanArgument(params, "caseSensitive", false); //$NON-NLS-1$
        boolean isRegex = JsonUtils.extractBooleanArgument(params, "isRegex", false); //$NON-NLS-1$
        boolean wholeWord = JsonUtils.extractBooleanArgument(params, "wholeWord", false); //$NON-NLS-1$
        boolean compact = JsonUtils.extractBooleanArgument(params, "compact", false); //$NON-NLS-1$

        ToolParamSettings settings = ToolParamSettings.getInstance();
        int maxResults = JsonUtils.extractIntArgument(params, "maxResults", //$NON-NLS-1$
            settings.getParameterValue("search_in_code", "maxResults", 100)); //$NON-NLS-1$ //$NON-NLS-2$
        int contextLines = JsonUtils.extractIntArgument(params, "contextLines", //$NON-NLS-1$
            settings.getParameterValue("search_in_code", "contextLines", 2)); //$NON-NLS-1$ //$NON-NLS-2$
        // Asymmetric context (RSV 5.0 -B/-A parity). Default each side to the symmetric
        // contextLines so the wire contract is unchanged when neither is passed.
        int linesBefore = JsonUtils.extractIntArgument(params, "linesBefore", contextLines); //$NON-NLS-1$
        int linesAfter = JsonUtils.extractIntArgument(params, "linesAfter", contextLines); //$NON-NLS-1$

        String fileMask = JsonUtils.extractStringArgument(params, "fileMask"); //$NON-NLS-1$
        String metadataType = JsonUtils.extractStringArgument(params, "metadataType"); //$NON-NLS-1$
        String outputMode = JsonUtils.extractStringArgument(params, "outputMode"); //$NON-NLS-1$

        int timeoutSeconds = TimeoutArgs.readSeconds(params, 25, TIMEOUT_MIN_SECONDS,
            TIMEOUT_MAX_SECONDS);

        if (outputMode == null || outputMode.isEmpty())
        {
            outputMode = "full"; //$NON-NLS-1$
        }
        outputMode = outputMode.toLowerCase(Locale.ROOT);
        if (!"full".equals(outputMode) && !"count".equals(outputMode) && !"files".equals(outputMode)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            return "Error: outputMode must be one of 'full', 'count', or 'files'"; //$NON-NLS-1$
        }

        maxResults = Math.max(1, Math.min(MAX_RESULTS_CAP, maxResults));
        contextLines = Math.max(0, Math.min(CONTEXT_LINES_CAP, contextLines));
        linesBefore = Math.max(0, Math.min(CONTEXT_LINES_CAP, linesBefore));
        linesAfter = Math.max(0, Math.min(CONTEXT_LINES_CAP, linesAfter));

        List<IProject> searched = new ArrayList<>();
        if (projectName != null && !projectName.isEmpty())
        {
            IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
            if (project == null || !project.exists())
            {
                return "Error: " + ProjectResolver.describeNotFound(projectName); //$NON-NLS-1$
            }
            searched.add(project);
        }
        else
        {
            // Every open project with sources in it. Without this the caller had to name one, and
            // the empty answer that came back from the wrong guess read as "this text is nowhere" -
            // which is the single most misleading thing a search can say.
            for (IProject candidate : ResourcesPlugin.getWorkspace().getRoot().getProjects())
            {
                if (candidate.isOpen() && candidate.findMember("src") != null) //$NON-NLS-1$
                {
                    searched.add(candidate);
                }
            }
            if (searched.isEmpty())
            {
                return "Error: no open project in this workspace has a src/ folder to search"; //$NON-NLS-1$
            }
        }

        // The text is scanned as a whole, so a match may span lines; MULTILINE keeps ^ and $
        // meaning the start and the end of each line, as they did when lines were scanned
        // one at a time.
        int flags = Pattern.UNICODE_CHARACTER_CLASS | Pattern.MULTILINE;
        if (!caseSensitive)
        {
            flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        }
        String effective = isRegex ? query : Pattern.quote(query);
        if (wholeWord)
        {
            effective = "\\b(?:" + effective + ")\\b"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        // Compilation can recurse in the pattern parser too, so it runs on the guarded worker like
        // matching. A stack overflow becomes the same refusal; a syntax error keeps its message.
        final String expression = effective;
        final int patternFlags = flags;
        RegexStackGuard.Outcome<Pattern> compiled = RegexStackGuard.run("aiedt-code-search-compile", //$NON-NLS-1$
            () -> patternCompiler.compile(expression, patternFlags));
        if (compiled.failure instanceof StackOverflowError)
        {
            return RegexStackGuard.stackOverflowRefusal("query", null, //$NON-NLS-1$
                "projectName, metadataType or fileMask"); //$NON-NLS-1$
        }
        if (compiled.failure instanceof PatternSyntaxException)
        {
            PatternSyntaxException e = (PatternSyntaxException)compiled.failure;
            return "Error: failed to compile the regex pattern '" + query + "': " + e.getMessage(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (compiled.failure != null)
        {
            throw RegexStackGuard.unchecked(compiled.failure);
        }
        Pattern pattern = compiled.value;
        LiteralSearchPrefilter prefilter = !isRegex && expression.equals(pattern.pattern())
            && pattern.flags() == (patternFlags | Pattern.UNICODE_CASE)
                ? LiteralSearchPrefilter.compile(query, caseSensitive) : null;

        String metadataFolderPrefix = null;
        if (metadataType != null && !metadataType.isEmpty())
        {
            metadataFolderPrefix = resolveMetadataFolder(metadataType);
            if (metadataFolderPrefix == null)
            {
                return "Error: metadataType '" + metadataType //$NON-NLS-1$
                    + "' is not recognized. Accepted values: documents, catalogs, commonModules, informationRegisters, " //$NON-NLS-1$
                    + "accumulationRegisters, reports, dataProcessors, exchangePlans, " //$NON-NLS-1$
                    + "businessProcesses, tasks, constants, commonCommands, commonForms, " //$NON-NLS-1$
                    + "webServices, httpServices"; //$NON-NLS-1$
            }
        }

        boolean collectDetails = "full".equals(outputMode); //$NON-NLS-1$
        long deadline = System.nanoTime() + timeoutSeconds * 1_000_000_000L;
        // The scan runs on a worker thread, which has no ThreadLocal call scope; capture the
        // cancellation flag here and hand it to the visitor so an operator cancel still stops it.
        ToolCallScope scope = ToolCallScope.current();
        ToolCallScope.Cancellation cancellation = scope != null ? scope.cancellation() : null;
        SearchCollector collector = new SearchCollector(pattern, fileMask, metadataFolderPrefix,
            collectDetails, maxResults, linesBefore, linesAfter, deadline, cancellation, prefilter, passProbe, 1);

        List<IResource> roots = new ArrayList<>();
        for (IProject project : searched)
        {
            IResource src = project.findMember("src"); //$NON-NLS-1$
            if (src != null && src.exists())
            {
                roots.add(src);
            }
        }
        if (roots.isEmpty())
        {
            return "Error: no src/ folder found in project " + projectName; //$NON-NLS-1$
        }
        // The caller's regex runs on a worker thread with an explicit 1 MB stack: a repeated group
        // recurses once per character, and a long line can exhaust the stack in milliseconds,
        // before the time budget is read. The worker catches that overflow at its boundary, so
        // the caller's stack stays whole and the call can answer with an ordinary refusal rather
        // than let a StackOverflowError escape through the visitor.
        final SearchCollector firstPass = collector;
        RegexStackGuard.Outcome<Void> scanned = RegexStackGuard.run("aiedt-code-search", () -> //$NON-NLS-1$
        {
            passProbe.beforePass(1);
            // One collector across every root, so the result ceiling and the time budget mean the
            // same thing whether one project was searched or eight.
            for (IResource src : roots)
            {
                src.accept(firstPass);
                firstPass.scanProvided(src.getProject());
            }
            return null;
        });
        if (scanned.failure instanceof StackOverflowError)
        {
            return RegexStackGuard.stackOverflowRefusal("query", firstPass.scanningModule, //$NON-NLS-1$
                "projectName, metadataType or fileMask"); //$NON-NLS-1$
        }
        if (scanned.failure instanceof CoreException)
        {
            return "Error: the project search failed: " + MarkdownContainment.data(scanned.failure.getMessage()); //$NON-NLS-1$
        }
        if (scanned.failure != null)
        {
            // Soft timeout or an operator cancel were already recorded in the collector; anything
            // else is a failure the caller must see unchanged.
            if (!(scanned.failure instanceof OperationCanceledException))
            {
                throw RegexStackGuard.unchecked(scanned.failure);
            }
        }

        // RSV 5.9 parity: an exact literal search that finds nothing, for a query of
        // several whitespace-separated tokens, gets ONE whitespace-flexible retry
        // (tokens rejoined with \s+). Catches copy-pasted snippets whose line breaks
        // or indentation differ from the on-disk source. Not applied to regex/wholeWord.
        boolean relaxedRetry = false;
        boolean retryCutShort = false;
        boolean retryInterrupted = false;
        CoreException retryWalkFailure = null;
        if (collector.totalMatches == 0 && !collector.cancelled && !isRegex && !wholeWord
            && hasFlexibleWhitespace(query))
        {
            // The retry is driven by a regex too: \s+ between quoted tokens can recurse on a long
            // whitespace run. Run its pattern build and scan on a guarded worker, keeping the same
            // cancellation, partial-result and cut-short bookkeeping as before.
            final RetryRun retried = new RetryRun();
            final String retryFileMask = fileMask;
            final String retryMetadataFolderPrefix = metadataFolderPrefix;
            final boolean retryCollectDetails = collectDetails;
            final int retryMaxResults = maxResults;
            final int retryLinesBefore = linesBefore;
            final int retryLinesAfter = linesAfter;
            final long retryDeadline = deadline;
            final ToolCallScope.Cancellation retryCancellation = cancellation;
            final List<IResource> retryRoots = roots;
            RegexStackGuard.Outcome<Void> retryOutcome = RegexStackGuard.run("aiedt-code-search-retry", () -> //$NON-NLS-1$
            {
                passProbe.beforePass(2);
                Pattern relaxed = buildWhitespaceFlexPattern(query, caseSensitive, patternCompiler);
                if (relaxed == null)
                {
                    return null;
                }
                long deadlineForRetry = passProbe.retryDeadline(retryDeadline);
                SearchCollector retry = new SearchCollector(relaxed, retryFileMask, retryMetadataFolderPrefix,
                    retryCollectDetails, retryMaxResults, retryLinesBefore, retryLinesAfter, deadlineForRetry,
                    retryCancellation, null, passProbe, 2);
                retried.collector = retry;
                try
                {
                    for (IResource src : retryRoots)
                    {
                        src.accept(retry);
                        retry.scanProvided(src.getProject());
                    }
                }
                catch (OperationCanceledException e)
                {
                    // A spent budget and an operator cancel are already on the collector. This signal
                    // alone is not a timeout.
                    retried.stoppedByCancelSignal = true;
                }
                catch (CoreException e)
                {
                    retried.walkFailure = e;
                }
                return null;
            });
            if (retryOutcome.failure instanceof StackOverflowError)
            {
                SearchCollector retry = retried.collector;
                return RegexStackGuard.stackOverflowRefusal("query", //$NON-NLS-1$
                    retry != null ? retry.scanningModule : null,
                    "projectName, metadataType or fileMask"); //$NON-NLS-1$
            }
            if (retryOutcome.failure != null)
            {
                throw RegexStackGuard.unchecked(retryOutcome.failure);
            }
            SearchCollector retry = retried.collector;
            if (retry != null)
            {
                retryWalkFailure = retried.walkFailure;
                retry.walkFailed = retryWalkFailure != null;
                if (retry.totalMatches > 0)
                {
                    collector = retry;
                    relaxedRetry = true;
                }
                else if (retry.cancelled)
                {
                    // Cancelled mid-retry: surface the cancel banner, not a time-budget one.
                    collector.cancelled = true;
                    copyRetryProgress(collector, retry);
                }
                else if (retry.timedOut)
                {
                    // Only a spent retry budget may tell the caller to raise timeoutSeconds.
                    retryCutShort = true;
                    collector.timedOut = true;
                    copyRetryProgress(collector, retry);
                }
                else if (retry.wasInterrupted)
                {
                    retryInterrupted = true;
                    collector.wasInterrupted = true;
                    copyRetryProgress(collector, retry);
                }
                else if (retryWalkFailure != null)
                {
                    collector.walkFailed = true;
                    copyRetryProgress(collector, retry);
                }
                else if (retried.stoppedByCancelSignal)
                {
                    // The walk stopped on a cancel signal that named neither a budget nor the operator.
                    retryInterrupted = true;
                    collector.wasInterrupted = true;
                    copyRetryProgress(collector, retry);
                }
            }
        }

        String formatted;
        if ("count".equals(outputMode)) //$NON-NLS-1$
        {
            formatted = formatCountOutput(query, collector);
        }
        else if ("files".equals(outputMode)) //$NON-NLS-1$
        {
            formatted = formatFilesOutput(query, collector);
        }
        else
        {
            formatted = formatFullOutput(query, collector, compact);
        }

        if (relaxedRetry && retryWalkFailure == null)
        {
            formatted = "_No exact match; retried with flexible whitespace (\\\\s+ between tokens) " //$NON-NLS-1$
                + "and this is what came up._\n\n" + formatted; //$NON-NLS-1$
        }
        else if (retryCutShort)
        {
            formatted = "_No exact match; a flexible-whitespace retry started but was cut short " //$NON-NLS-1$
                + "by the time budget - narrow the query or metadataType and try again._\n\n" + formatted; //$NON-NLS-1$
        }
        if (retryWalkFailure != null)
        {
            String detail = retryWalkFailure.getMessage();
            if (detail == null || detail.isBlank())
            {
                detail = "the walk failed"; //$NON-NLS-1$
            }
            formatted = "_No exact match; the flexible-whitespace retry did not finish because the " //$NON-NLS-1$
                + "walk failed: " + MarkdownContainment.data(detail) //$NON-NLS-1$
                + (relaxedRetry ? ". The partial hits are shown below._\n\n" : "._\n\n") + formatted; //$NON-NLS-1$ //$NON-NLS-2$
        }
        else if (retryInterrupted)
        {
            formatted = "_No exact match; the flexible-whitespace retry was interrupted before it " //$NON-NLS-1$
                + "finished._\n\n" + formatted; //$NON-NLS-1$
        }

        if (searched.size() > 1)
        {
            // Named, not just counted. An empty answer from a workspace search is a much stronger
            // claim than an empty answer from one project, and the reader has to be able to tell
            // which one they are looking at.
            StringBuilder names = new StringBuilder();
            for (IProject project : searched)
            {
                if (names.length() > 0)
                {
                    names.append(", "); //$NON-NLS-1$
                }
                names.append(MarkdownContainment.data(project.getName()));
            }
            formatted = "_Searched " + searched.size() + " projects: " + names //$NON-NLS-1$ //$NON-NLS-2$
                + "._\n\n" + formatted; //$NON-NLS-1$
        }

        if (collector.cancelled)
        {
            return "_Search cancelled by the operator after scanning " + collector.scannedFiles //$NON-NLS-1$
                + " file(s); the matches below are what had been found so far._\n\n" + formatted; //$NON-NLS-1$
        }
        if (collector.timedOut)
        {
            boolean filtered = (fileMask != null && !fileMask.isEmpty()) || metadataFolderPrefix != null;
            return timeoutBanner(timeoutSeconds, collector.scannedFiles, filtered,
                collector.interruptedModule) + formatted;
        }
        return formatted;
    }

    /** True when the query splits into 2+ whitespace-separated tokens (a retry candidate). */
    private static boolean hasFlexibleWhitespace(String query)
    {
        return query != null && query.trim().split("\\s+").length >= 2; //$NON-NLS-1$
    }

    /**
     * Builds a pattern that matches the query's tokens in order, each literal-quoted, rejoined
     * with {@code \s+} so any run of whitespace (spaces, tabs, line breaks) between tokens matches.
     * Returns {@code null} for a single-token query or a malformed pattern.
     */
    private static Pattern buildWhitespaceFlexPattern(String query, boolean caseSensitive,
        RegexStackGuard.PatternCompiler patternCompiler)
    {
        String[] parts = query.trim().split("\\s+"); //$NON-NLS-1$
        if (parts.length < 2)
        {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++)
        {
            if (i > 0)
            {
                sb.append("\\s+"); //$NON-NLS-1$
            }
            sb.append(Pattern.quote(parts[i]));
        }
        int flags = Pattern.UNICODE_CHARACTER_CLASS | Pattern.MULTILINE;
        if (!caseSensitive)
        {
            flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        }
        try
        {
            return patternCompiler.compile(sb.toString(), flags);
        }
        catch (PatternSyntaxException e)
        {
            return null;
        }
    }

    /**
     * Maps a metadata-type token to the folder under {@code src/} its objects live in.
     *
     * @param metadataType the token, in any case
     * @return the folder prefix ending in {@code /}, or <code>null</code> when the token is not one
     *         this filter accepts
     */
    private static String resolveMetadataFolder(String metadataType)
    {
        switch (metadataType.toLowerCase(Locale.ROOT))
        {
        case "documents": //$NON-NLS-1$
            return "Documents/"; //$NON-NLS-1$
        case "catalogs": //$NON-NLS-1$
            return "Catalogs/"; //$NON-NLS-1$
        case "commonmodules": //$NON-NLS-1$
            return "CommonModules/"; //$NON-NLS-1$
        case "informationregisters": //$NON-NLS-1$
            return "InformationRegisters/"; //$NON-NLS-1$
        case "accumulationregisters": //$NON-NLS-1$
            return "AccumulationRegisters/"; //$NON-NLS-1$
        case "reports": //$NON-NLS-1$
            return "Reports/"; //$NON-NLS-1$
        case "dataprocessors": //$NON-NLS-1$
            return "DataProcessors/"; //$NON-NLS-1$
        case "exchangeplans": //$NON-NLS-1$
            return "ExchangePlans/"; //$NON-NLS-1$
        case "businessprocesses": //$NON-NLS-1$
            return "BusinessProcesses/"; //$NON-NLS-1$
        case "tasks": //$NON-NLS-1$
            return "Tasks/"; //$NON-NLS-1$
        case "constants": //$NON-NLS-1$
            return "Constants/"; //$NON-NLS-1$
        case "commoncommands": //$NON-NLS-1$
            return "CommonCommands/"; //$NON-NLS-1$
        case "commonforms": //$NON-NLS-1$
            return "CommonForms/"; //$NON-NLS-1$
        case "webservices": //$NON-NLS-1$
            return "WebServices/"; //$NON-NLS-1$
        case "httpservices": //$NON-NLS-1$
            return "HTTPServices/"; //$NON-NLS-1$
        case "enums": //$NON-NLS-1$
            return "Enums/"; //$NON-NLS-1$
        case "chartsofcharacteristictypes": //$NON-NLS-1$
            return "ChartsOfCharacteristicTypes/"; //$NON-NLS-1$
        case "chartsofaccounts": //$NON-NLS-1$
            return "ChartsOfAccounts/"; //$NON-NLS-1$
        case "chartsofcalculationtypes": //$NON-NLS-1$
            return "ChartsOfCalculationTypes/"; //$NON-NLS-1$
        default:
            return null;
        }
    }

    /**
     * Formats the count-only answer.
     *
     * @param query the query, for the heading
     * @param collector the finished collector
     * @return the report
     */
    private static String formatCountOutput(String query, SearchCollector collector)
    {
        StringBuilder builder = new StringBuilder();
        builder.append("## Hit Count for \"").append(MarkdownContainment.data(query)).append("\"\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        appendHitTotal(builder, collector);
        if (collector.skippedFiles > 0)
        {
            builder.append("**Caution:** ").append(collector.skippedFiles) //$NON-NLS-1$
                .append(" file(s) were skipped as unreadable\n"); //$NON-NLS-1$
        }
        if (collector.wasInterrupted)
        {
            builder.append("**Caution:** the search was cut short, so results may be incomplete\n"); //$NON-NLS-1$
        }
        return builder.toString();
    }

    /**
     * Formats the per-file tally answer.
     *
     * @param query the query, for the heading
     * @param collector the finished collector
     * @return the report
     */
    private static String formatFilesOutput(String query, SearchCollector collector)
    {
        StringBuilder builder = new StringBuilder();
        builder.append("## Matched Modules for \"").append(MarkdownContainment.data(query)).append("\"\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        appendHitTotal(builder, collector);
        builder.append("\n"); //$NON-NLS-1$
        if (collector.skippedFiles > 0)
        {
            builder.append("**Caution:** ").append(collector.skippedFiles) //$NON-NLS-1$
                .append(" file(s) were skipped as unreadable\n\n"); //$NON-NLS-1$
        }
        if (collector.wasInterrupted)
        {
            builder.append("**Caution:** the search was cut short, so results may be incomplete\n\n"); //$NON-NLS-1$
        }
        if (collector.matchCountByFile.isEmpty())
        {
            builder.append(unfinished(collector) ? "No hits were collected before the scan stopped.\n" //$NON-NLS-1$
                : "Nothing matched.\n"); //$NON-NLS-1$
            return builder.toString();
        }
        builder.append("| Module | Hits |\n"); //$NON-NLS-1$
        builder.append("|------|---------|\n"); //$NON-NLS-1$
        for (Map.Entry<String, Integer> entry : collector.matchCountByFile.entrySet())
        {
            builder.append("| ").append(MarkdownTableHelper.escapeForTable(entry.getKey())) //$NON-NLS-1$
                .append(" | ").append(entry.getValue()).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return builder.toString();
    }

    /**
     * Formats the full answer, with the surrounding lines of each match.
     *
     * @param query the query, for the heading
     * @param collector the finished collector
     * @param compact whether to trim to statistics plus the top files
     * @return the report
     */
    private static String formatFullOutput(String query, SearchCollector collector, boolean compact)
    {
        StringBuilder builder = new StringBuilder();
        builder.append("## Search Hits for \"").append(MarkdownContainment.data(query)).append("\"\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (unfinished(collector) && collector.totalMatches == 0)
        {
            builder.append("**Overall:** 0 hits collected before the scan stopped"); //$NON-NLS-1$
        }
        else
        {
            builder.append("**Overall:** ").append(collector.totalMatches).append(" hits across ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(collector.totalMatchedFiles).append(" modules"); //$NON-NLS-1$
        }
        if (collector.collectedMatches < collector.totalMatches)
        {
            builder.append(" (limited to the first ").append(collector.collectedMatches).append(")"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        builder.append("\n"); //$NON-NLS-1$
        if (collector.skippedFiles > 0)
        {
            builder.append("**Caution:** ").append(collector.skippedFiles) //$NON-NLS-1$
                .append(" file(s) were skipped as unreadable\n"); //$NON-NLS-1$
        }
        if (collector.wasInterrupted)
        {
            builder.append("**Caution:** the search was cut short, so results may be incomplete\n"); //$NON-NLS-1$
        }
        builder.append("\n"); //$NON-NLS-1$

        if (collector.totalMatches == 0)
        {
            builder.append(unfinished(collector) ? "No hits were collected before the scan stopped.\n" //$NON-NLS-1$
                : "Nothing matched.\n"); //$NON-NLS-1$
            return builder.toString();
        }

        if (compact)
        {
            builder.append(buildTopFilesTable(collector));
            if (collector.collectedMatches < collector.totalMatches)
            {
                builder.append("_compact mode: stopped at the first ").append(collector.collectedMatches) //$NON-NLS-1$
                    .append(" hits with context. Raise `maxResults` (max 500) or narrow the " //$NON-NLS-1$
                        + "query (metadataType, fileMask, wholeWord) for a fuller view._\n\n"); //$NON-NLS-1$
            }
        }

        for (Map.Entry<String, List<MatchInfo>> entry : collector.matchesByFile.entrySet())
        {
            builder.append("### ").append(MarkdownContainment.data(entry.getKey())).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
            for (MatchInfo match : entry.getValue())
            {
                builder.append("**At line ").append(match.lineNumber).append(":**\n"); //$NON-NLS-1$ //$NON-NLS-2$
                StringBuilder code = new StringBuilder();
                for (String contextLine : match.contextLines)
                {
                    code.append(contextLine).append('\n');
                }
                builder.append(MarkdownContainment.fence("bsl", code.toString())).append('\n'); //$NON-NLS-1$
            }
        }
        return builder.toString();
    }

    /**
     * Builds the "top files by match count" table for compact mode.
     *
     * @param collector the finished collector
     * @return the table block
     */
    private static String buildTopFilesTable(SearchCollector collector)
    {
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(collector.matchCountByFile.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        int count = Math.min(TOP_FILES, entries.size());
        StringBuilder builder = new StringBuilder();
        builder.append("**Top ").append(count).append(" files by hit count:**\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        builder.append("| Module | Hits |\n"); //$NON-NLS-1$
        builder.append("|------|---------|\n"); //$NON-NLS-1$
        for (int i = 0; i < count; i++)
        {
            Map.Entry<String, Integer> entry = entries.get(i);
            builder.append("| ").append(MarkdownTableHelper.escapeForTable(entry.getKey())) //$NON-NLS-1$
                .append(" | ").append(entry.getValue()).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        builder.append("\n"); //$NON-NLS-1$
        return builder.toString();
    }

    /**
     * Writes the hit total. A scan that stopped before it finished does not present a collected
     * zero as the total of a finished search.
     *
     * @param builder the answer being written
     * @param collector the collector the answer is read from
     */
    private static void appendHitTotal(StringBuilder builder, SearchCollector collector)
    {
        if (unfinished(collector) && collector.totalMatches == 0)
        {
            builder.append("**Total hits:** 0 collected before the scan stopped (not a finished total)\n"); //$NON-NLS-1$
            return;
        }
        builder.append("**Total hits:** ").append(collector.totalMatches).append(" across **") //$NON-NLS-1$ //$NON-NLS-2$
            .append(collector.totalMatchedFiles).append("** modules\n"); //$NON-NLS-1$
    }

    /**
     * Copies the retry's own progress onto the answer. A cut-short retry must not report the files
     * the completed first pass already scanned.
     */
    private static void copyRetryProgress(SearchCollector collector, SearchCollector retry)
    {
        collector.scannedFiles = retry.scannedFiles;
        collector.interruptedModule = retry.interruptedModule;
    }

    /**
     * True when the walk stopped on the budget, an interrupt, an operator cancel or a failed walk.
     */
    private static boolean unfinished(SearchCollector collector)
    {
        return collector.timedOut || collector.wasInterrupted || collector.cancelled || collector.walkFailed;
    }

    /**
     * Builds the partial-results banner prepended when the soft budget was spent.
     *
     * @param timeoutSeconds the budget that was spent
     * @param scannedFiles how many files had been scanned
     * @param filtered whether a fileMask or metadataType was already narrowing the search
     * @param interruptedModule the module whose match the budget stopped, or <code>null</code>
     *            when the scan stopped between files
     * @return the banner
     */
    private static String timeoutBanner(int timeoutSeconds, int scannedFiles, boolean filtered,
        String interruptedModule)
    {
        StringBuilder builder = new StringBuilder();
        builder.append("> [!] SCAN CUT SHORT - stopped after the ").append(timeoutSeconds) //$NON-NLS-1$
            .append("s soft time limit (~").append(scannedFiles).append(" files scanned so far). "); //$NON-NLS-1$ //$NON-NLS-2$
        if (interruptedModule != null)
        {
            builder.append("The pattern was still matching `").append(interruptedModule) //$NON-NLS-1$
                .append("` when the limit ran out, so that module's hits are incomplete. "); //$NON-NLS-1$
        }
        if (filtered)
        {
            builder.append("Narrow the filter further, try outputMode=count/files first, or raise " //$NON-NLS-1$
                + "timeoutSeconds (up to 120).\n\n"); //$NON-NLS-1$
        }
        else
        {
            builder.append("On a big configuration, scope the search down with metadataType (e.g. " //$NON-NLS-1$
                + "commonModules, documents) or fileMask, try outputMode=count/files first, or raise " //$NON-NLS-1$
                + "timeoutSeconds (up to 120).\n\n"); //$NON-NLS-1$
        }
        return builder.toString();
    }

    /**
     * Splits raw file text into lines, handling every line ending and dropping the empty line a
     * trailing newline would otherwise add - the same lines {@code readFileLines} would give.
     *
     * @param content the file text with separators preserved
     * @return the lines without separators
     */
    private static List<String> splitIntoLines(String content)
    {
        List<String> lines = new ArrayList<>();
        int length = content.length();
        int start = 0;
        int i = 0;
        while (i < length)
        {
            char symbol = content.charAt(i);
            if (symbol == '\n')
            {
                lines.add(content.substring(start, i));
                i++;
                start = i;
            }
            else if (symbol == '\r')
            {
                lines.add(content.substring(start, i));
                i++;
                if (i < length && content.charAt(i) == '\n')
                {
                    i++;
                }
                start = i;
            }
            else
            {
                i++;
            }
        }
        if (start < length)
        {
            lines.add(content.substring(start));
        }
        return lines;
    }

    /**
     * Records where each line of the text begins, in the separator terms of
     * {@code splitIntoLines}: an offset belongs to the line started by the largest recorded start
     * not above it.
     *
     * @param content the file text with separators preserved
     * @param lineCount how many lines {@code splitIntoLines} gave
     * @return the start offset of every line, ascending; the first entry is 0
     */
    private static int[] lineStartOffsets(String content, int lineCount)
    {
        int[] starts = new int[lineCount];
        int length = content.length();
        int line = 0;
        int i = 0;
        while (i < length && line < lineCount - 1)
        {
            char symbol = content.charAt(i);
            if (symbol == '\n')
            {
                i++;
                starts[++line] = i;
            }
            else if (symbol == '\r')
            {
                i++;
                if (i < length && content.charAt(i) == '\n')
                {
                    i++;
                }
                starts[++line] = i;
            }
            else
            {
                i++;
            }
        }
        return starts;
    }

    /**
     * Where a match starts for the line it is reported on.
     * <p>
     * A match that opens with whitespace running across a line break - {@code \s+ВЫБРАТЬ} matched
     * from the end of the line above - starts after the last of those breaks. A match made only of
     * whitespace and ending on a line break keeps its start, the line that break ends.
     * </p>
     *
     * @param content the file text with separators preserved
     * @param start where the match starts
     * @param end where the match ends
     * @return the offset the match's line is read from
     */
    private static int startOfContent(String content, int start, int end)
    {
        int from = start;
        for (int i = start; i < end && Character.isWhitespace(content.charAt(i)); i++)
        {
            char symbol = content.charAt(i);
            // A line ends at a line feed, or at a carriage return that no line feed follows;
            // the carriage return of a CRLF pair is left to its line feed, so the pair counts once.
            boolean loneReturn = symbol == '\r'
                && (i + 1 >= content.length() || content.charAt(i + 1) != '\n');
            if ((symbol == '\n' || loneReturn) && i + 1 < end)
            {
                from = i + 1;
            }
        }
        return from;
    }

    /** One match: the line it is on, and the window of lines around it. */
    private static final class MatchInfo
    {
        final int lineNumber;

        final List<String> contextLines;

        MatchInfo(int lineNumber, List<String> contextLines)
        {
            this.lineNumber = lineNumber;
            this.contextLines = contextLines;
        }
    }

    /**
     * The text of one module, seen by the matcher through a check of the search's budget.
     * <p>
     * A regular expression supplied by the caller runs inside the matcher without a boundary of
     * its own: a pattern whose quantifiers backtrack over a long line spends its time inside one
     * {@link Matcher#find()}, while the budget was only read between files. The matcher reads the
     * text through this view, so every few thousand characters it looks at the clock and throws
     * when the budget is spent. The exception unwinds the matcher on the thread that ran it - no
     * worker is left behind to keep a core busy - and the scan keeps the hits it had already found.
     * </p>
     * <p>
     * The characters are the very same ones: this view only counts reads on the way through, so a
     * match, its position and the order of the hits are whatever they were without it.
     * </p>
     */
    private static final class BudgetCheckedText
        implements CharSequence
    {
        private final CharSequence text;

        private final long deadline;

        private int readsUntilCheck = MATCH_CLOCK_STRIDE;

        BudgetCheckedText(CharSequence text, long deadline)
        {
            this.text = text;
            this.deadline = deadline;
        }

        @Override
        public int length()
        {
            return text.length();
        }

        @Override
        public char charAt(int index)
        {
            if (--readsUntilCheck <= 0)
            {
                if (System.nanoTime() - deadline > 0)
                {
                    throw new MatchBudgetSpentException();
                }
                readsUntilCheck = MATCH_CLOCK_STRIDE;
            }
            return text.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end)
        {
            return new BudgetCheckedText(text.subSequence(start, end), deadline);
        }

        @Override
        public String toString()
        {
            return text.toString();
        }
    }

    /**
     * Ends one module's match when the search's budget is spent. It carries no message and no
     * stack trace: the answer, not the exception, says which module was interrupted and that its
     * hits are incomplete.
     */
    private static final class MatchBudgetSpentException
        extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        MatchBudgetSpentException()
        {
            super(null, null, false, false);
        }
    }

    /**
     * The resource visitor that walks {@code src/}, filters, scans, and accumulates every statistic
     * the three output modes read back.
     */
    private final class SearchCollector
        implements IResourceVisitor
    {
        private final Pattern pattern;

        private final LiteralSearchPrefilter prefilter;

        private final PassProbe passProbe;

        private final int pass;

        private final String fileMask;

        private final String metadataFolderPrefix;

        private final boolean collectDetails;

        private final int maxResults;

        private final int linesBefore;

        private final int linesAfter;

        private final long deadline;

        private final ToolCallScope.Cancellation cancellation;

        int totalMatches;

        int totalMatchedFiles;

        int scannedFiles;

        int skippedFiles;

        int collectedMatches;

        boolean wasInterrupted;

        boolean timedOut;

        boolean cancelled;

        /** The flexible-whitespace walk failed. Not a timeout and not an interrupt. */
        boolean walkFailed;

        /**
         * The module whose match the budget stopped, or <code>null</code> when the scan stopped
         * between files. Named in the banner so the caller knows which module is incomplete.
         */
        String interruptedModule;

        /**
         * The module whose text the matcher is working on, or the last one it worked on. Named
         * in the refusal when the caller's regex exhausts the worker's stack.
         */
        String scanningModule;

        final Map<String, Integer> matchCountByFile = new LinkedHashMap<>();

        final Map<String, List<MatchInfo>> matchesByFile = new LinkedHashMap<>();

        SearchCollector(Pattern pattern, String fileMask, String metadataFolderPrefix,
            boolean collectDetails, int maxResults, int linesBefore, int linesAfter, long deadline,
            ToolCallScope.Cancellation cancellation, LiteralSearchPrefilter prefilter, PassProbe passProbe, int pass)
        {
            this.pattern = pattern;
            this.prefilter = prefilter;
            this.passProbe = passProbe;
            this.pass = pass;
            this.fileMask = fileMask;
            this.metadataFolderPrefix = metadataFolderPrefix;
            this.collectDetails = collectDetails;
            this.maxResults = maxResults;
            this.linesBefore = linesBefore;
            this.linesAfter = linesAfter;
            this.deadline = deadline;
            this.cancellation = cancellation;
        }

        @Override
        public boolean visit(IResource resource) throws CoreException
        {
            if (wasInterrupted || Thread.currentThread().isInterrupted())
            {
                wasInterrupted = true;
                return false;
            }
            passProbe.beforeVisit(pass, resource);
            if (cancellation != null && cancellation.isCancelled())
            {
                // The operator cancelled: stop the scan at this file boundary and keep whatever was
                // found so far, the same way the time budget does. One check per resource is enough.
                cancelled = true;
                throw new OperationCanceledException();
            }
            if (timedOut || System.nanoTime() - deadline > 0)
            {
                timedOut = true;
                throw new OperationCanceledException();
            }
            if (resource.getType() != IResource.FILE)
            {
                return true;
            }
            IFile file = (IFile)resource;
            if (!"bsl".equalsIgnoreCase(file.getFileExtension())) //$NON-NLS-1$
            {
                return true;
            }

            String relative = resource.getProjectRelativePath().toString();
            String displayPath = relative.startsWith("src/") ? relative.substring(4) : relative; //$NON-NLS-1$
            if (!passesFilters(displayPath))
            {
                return true;
            }

            scannedFiles++;
            try
            {
                searchInFile(file, displayPath);
            }
            catch (Exception e)
            {
                skippedFiles++;
                Activator.logWarning("search_in_code could not read " + displayPath + ": " //$NON-NLS-1$ //$NON-NLS-2$
                    + e.getMessage());
            }
            return true;
        }

        private boolean passesFilters(String displayPath)
        {
            if (fileMask != null && !fileMask.isEmpty()
                && !displayPath.toLowerCase(Locale.ROOT).contains(fileMask.toLowerCase(Locale.ROOT)))
            {
                return false;
            }
            return metadataFolderPrefix == null || displayPath.startsWith(metadataFolderPrefix);
        }

        /**
         * Scans the modules the providers hold for a project - the ones with an address but no
         * file the walk could visit - under the same filters, budget and counters as the files.
         * A hit is reported under the module's address, so it is readable and writable by the
         * path shown.
         *
         * @param project the project whose files were just walked
         */
        void scanProvided(IProject project)
        {
            for (IModuleSource module : ModuleSources.list(project))
            {
                if (cancellation != null && cancellation.isCancelled())
                {
                    cancelled = true;
                    throw new OperationCanceledException();
                }
                if (timedOut || System.nanoTime() - deadline > 0)
                {
                    timedOut = true;
                    throw new OperationCanceledException();
                }
                String displayPath = module.modulePath();
                if (displayPath == null || !passesFilters(displayPath))
                {
                    continue;
                }
                scannedFiles++;
                try
                {
                    searchInText(String.join("\n", module.lines()), displayPath); //$NON-NLS-1$
                }
                catch (Exception e)
                {
                    skippedFiles++;
                    Activator.logWarning("search_in_code could not read " + displayPath + ": " //$NON-NLS-1$ //$NON-NLS-2$
                        + e.getMessage());
                }
            }
        }

        /**
         * Scans one file, first skipping it whole when nothing can match, then scanning its text as
         * a whole.
         *
         * @param file the file
         * @param displayPath its src-relative path
         * @throws Exception when the file cannot be read
         */
        private void searchInFile(IFile file, String displayPath) throws Exception
        {
            searchInText(BslModuleAccess.readFileText(file), displayPath);
        }

        /**
         * Scans module text as a whole, so a match may span lines.
         * <p>
         * A hit is counted once per line it starts on, as the search counted lines before a match
         * could span them; whitespace that opens a match across a line break is not where it
         * starts (see {@link #startOfContent}). An empty text has no lines and no hits.
         * </p>
         * <p>
         * The text is handed to the matcher through {@link BudgetCheckedText}, so the search's
         * budget also ends the match inside this module. When it does, the hits found so far are
         * kept, the scan is marked as timed out, and this module is remembered for the banner.
         * </p>
         *
         * @param content the module text
         * @param displayPath the address the hits are reported under
         */
        private void searchInText(String content, String displayPath)
        {
            scanningModule = displayPath;
            int fileMatches = 0;
            try
            {
                if (prefilter != null && !prefilter.mayMatch(content, () ->
                {
                    if (System.nanoTime() - deadline > 0)
                    {
                        throw new MatchBudgetSpentException();
                    }
                }))
                {
                    return;
                }
                Matcher matcher = pattern.matcher(new BudgetCheckedText(content, deadline));
                if (!matcher.find())
                {
                    return;
                }
                List<String> lines = splitIntoLines(content);
                if (lines.isEmpty())
                {
                    return;
                }
                int[] lineStarts = lineStartOffsets(content, lines.size());
                int lineCursor = 0;
                int lastLine = -1;
                do
                {
                    int start = startOfContent(content, matcher.start(), matcher.end());
                    while (lineCursor + 1 < lineStarts.length && lineStarts[lineCursor + 1] <= start)
                    {
                        lineCursor++;
                    }
                    if (lineCursor == lastLine)
                    {
                        continue;
                    }
                    lastLine = lineCursor;
                    totalMatches++;
                    fileMatches++;
                    if (collectDetails && collectedMatches < maxResults)
                    {
                        int from = Math.max(0, lineCursor - linesBefore);
                        int to = Math.min(lines.size() - 1, lineCursor + linesAfter);
                        List<String> window = new ArrayList<>();
                        for (int j = from; j <= to; j++)
                        {
                            window.add((j + 1) + ": " + lines.get(j)); //$NON-NLS-1$
                        }
                        matchesByFile.computeIfAbsent(displayPath, key -> new ArrayList<>())
                            .add(new MatchInfo(lineCursor + 1, window));
                        collectedMatches++;
                    }
                } while (matcher.find());
            }
            catch (MatchBudgetSpentException spent)
            {
                // The pattern was still matching when the search's budget ran out. The hits found
                // before that are real and stay; the scan ends and the banner names this module so
                // the caller can tell which module's hits are incomplete.
                timedOut = true;
                interruptedModule = displayPath;
            }
            if (fileMatches > 0)
            {
                totalMatchedFiles++;
                matchCountByFile.put(displayPath, fileMatches);
            }
        }
    }
}
