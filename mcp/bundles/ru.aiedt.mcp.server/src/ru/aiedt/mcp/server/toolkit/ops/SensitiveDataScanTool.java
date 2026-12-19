/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import ru.aiedt.mcp.server.support.WatchForCancel;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.Path;

import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.TextSuggest;
import ru.aiedt.mcp.server.support.SensitivePatternLibrary;
import ru.aiedt.mcp.server.support.SubsystemMembership;
import ru.aiedt.mcp.server.support.UiSync;
import ru.aiedt.mcp.server.support.WalkNarrowing;

/**
 * Scans the project for potential personal-data / secret leaks: attribute
 * names, hardcoded tokens, comment leaks, sensitive log records.
 */
public class SensitiveDataScanTool implements IMcpTool
{
    public static final String NAME = "sensitive_data_scan"; //$NON-NLS-1$

    private static final java.util.List<String> SCOPES = java.util.List.of(
        WalkNarrowing.PROJECT, WalkNarrowing.SUBSYSTEM, WalkNarrowing.MODULE);

    private static final Pattern STRING_LITERAL = Pattern.compile("\"([^\"]*)\""); //$NON-NLS-1$

    /** The check names the scan knows, in the spelling the schema and the answer use. */
    private static final List<String> CHECK_NAMES = java.util.List.of("ATTRIBUTE_NAME", //$NON-NLS-1$
        "HARDCODED_SECRET", "COMMENT_LEAK", "LOG_SENSITIVE"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Back-compat alias of `security_audit` `operation=sensitive_data_scan`; prefer the facade for new prompts. " //$NON-NLS-1$
            + "Scan project for sensitive-data findings: attribute names that match the " //$NON-NLS-1$
            + "personal-data dictionary (Password, Passport, СНИЛС, etc.), hardcoded secrets " //$NON-NLS-1$
            + "in BSL string literals (Bearer tokens, AWS keys, JWT, base64), email/phone " //$NON-NLS-1$
            + "leaks in comments, log records that may include sensitive fields. 4 check kinds."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", "Name of the EDT project to work in", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("scope", //$NON-NLS-1$
                "project | subsystem | module, and absent, the selectors decide the area.") //$NON-NLS-1$
            .stringProperty("moduleFqn", //$NON-NLS-1$
                "Module FQN, for example CommonModule.Sales.") //$NON-NLS-1$
            .stringProperty("subsystemName", "Subsystem name.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("checks", //$NON-NLS-1$
                "Comma-separated: ATTRIBUTE_NAME, HARDCODED_SECRET, COMMENT_LEAK, LOG_SENSITIVE, " //$NON-NLS-1$
                    + "or all (default all). Unknown names refuse the call.") //$NON-NLS-1$
            .stringProperty("severity_filter", "info | warning | error | all (default warning). " //$NON-NLS-1$ //$NON-NLS-2$
                + "Findings below it are counted as omittedBelowSeverityFilter.") //$NON-NLS-1$
            .stringProperty("customPatterns", //$NON-NLS-1$
                "Comma-separated additional regex patterns for ATTRIBUTE_NAME, or a JSON array of them " //$NON-NLS-1$
                    + "written as text. A pattern that does not compile refuses the call.") //$NON-NLS-1$
            .stringProperty("format", "json | markdown (default json)") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        if (projectName == null || projectName.isEmpty())
        {
            return ToolResult.error("projectName is required").toJson(); //$NON-NLS-1$
        }
        WalkNarrowing.Decision decision = WalkNarrowing.decide(params, SCOPES,
            WalkNarrowing.Selectors.MODULE_AND_SUBSYSTEM);
        if (decision.refused())
        {
            return ToolResult.error(decision.refusal()).toJson();
        }
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }
        try
        {
            return UiSync.call(() -> {
                try
                {
                    return runScan(project, params, decision);
                }
                catch (Exception e)
                {
                    Activator.logError("sensitive_data_scan error", e); //$NON-NLS-1$
                    return ToolResult.error(e.getMessage()).toJson();
                }
            });
        }
        catch (UiSync.UiBusyException e)
        {
            return ToolResult.error(e.getMessage()).put("tag", e.tag()).toJson(); //$NON-NLS-1$
        }
    }

    /**
     * The scan itself, without the UI-thread hop {@link #execute} wraps it in.
     *
     * @param project the project
     * @param params the call arguments
     * @param decision the accepted walk
     * @return the JSON answer
     */
    String runScan(IProject project, Map<String, String> params, WalkNarrowing.Decision decision)
        throws Exception
    {
        Set<String> checks;
        try
        {
            checks = parseChecks(JsonUtils.extractStringArgument(params, "checks")); //$NON-NLS-1$
        }
        catch (IllegalArgumentException unknown)
        {
            return ToolResult.error(unknown.getMessage()).toJson();
        }
        String severity = orDefault(JsonUtils.extractStringArgument(params, "severity_filter"), //$NON-NLS-1$
            "warning"); //$NON-NLS-1$
        if (!"all".equalsIgnoreCase(severity) && !"error".equalsIgnoreCase(severity) //$NON-NLS-1$ //$NON-NLS-2$
            && !"warning".equalsIgnoreCase(severity) && !"info".equalsIgnoreCase(severity)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return ToolResult.error(TextSuggest.invalidValue("severity_filter", severity, //$NON-NLS-1$
                java.util.Arrays.asList("error", "warning", "info", "all"))).toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
        String format = orDefault(JsonUtils.extractStringArgument(params, "format"), "json"); //$NON-NLS-1$ //$NON-NLS-2$
        Set<Pattern> custom;
        try
        {
            custom = parseCustomPatterns(
                JsonUtils.extractStringArgument(params, "customPatterns")); //$NON-NLS-1$
        }
        catch (IllegalArgumentException broken)
        {
            return ToolResult.error(broken.getMessage()).toJson();
        }
        SubsystemMembership membership = null;
        IFile onlyModule = null;
        if (WalkNarrowing.SUBSYSTEM.equals(decision.area()))
        {
            membership = SubsystemMembership.resolve(project,
                SubsystemMembership.configurationOf(project), decision.subsystemName());
            if (membership.refused())
            {
                return ToolResult.error(membership.refusal()).toJson();
            }
        }
        else if (WalkNarrowing.MODULE.equals(decision.area()))
        {
            BslModuleAccess.ModulePathResolution resolution =
                BslModuleAccess.resolveModulePath(project, decision.moduleFqn());
            if (!resolution.isResolved())
            {
                return ToolResult.error(resolution.getHint()).toJson();
            }
            onlyModule = project.getFile(new Path("src").append(resolution.getPath())); //$NON-NLS-1$
            if (!onlyModule.exists())
            {
                return ToolResult.error("Module '" + decision.moduleFqn() + "' was not found.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        List<Map<String, Object>> findings = new ArrayList<>();
        // One watch for the whole call: both scans walk the same project, and an operator
        // who cancels means the call, not one of its halves.
        WatchForCancel watch = WatchForCancel.begin();

        // Attribute names live on metadata, not in a module. A module walk does not report them;
        // a subsystem walk reports them only for objects in the composition.
        if (isEnabled("ATTRIBUTE_NAME", checks) && onlyModule == null) //$NON-NLS-1$
        {
            scanAttributes(project, custom, findings, watch, membership);
        }
        if (isEnabled("HARDCODED_SECRET", checks) //$NON-NLS-1$
            || isEnabled("COMMENT_LEAK", checks) //$NON-NLS-1$
            || isEnabled("LOG_SENSITIVE", checks)) //$NON-NLS-1$
        {
            scanBslFiles(project, checks, findings, watch, membership, onlyModule);
        }

        // Severity filter
        List<Map<String, Object>> filtered = new ArrayList<>();
        int omitted = 0;
        for (Map<String, Object> f : findings)
        {
            String sev = (String) f.get("severity"); //$NON-NLS-1$
            if (sev == null || matchesSeverity(sev, severity))
            {
                filtered.add(f);
            }
            else
            {
                omitted++;
            }
        }
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("findings", filtered.size()); //$NON-NLS-1$
        if (omitted > 0)
        {
            // A finding the filter dropped is still a finding: without the count an all-INFO
            // result reads as a clean project.
            stats.put("omittedBelowSeverityFilter", Integer.valueOf(omitted)); //$NON-NLS-1$
        }
        // One watch spans two walks that count different things - metadata objects, then module
        // files - so the unit names both. "files" would report a count of objects as a count of
        // files whenever ATTRIBUTE_NAME is on, which it is by default.
        String cancelled = watch.note("objects and modules"); //$NON-NLS-1$
        ToolResult result = composition(ToolResult.success(), membership).put("scope", decision.area()); //$NON-NLS-1$
        if ("markdown".equalsIgnoreCase(format)) //$NON-NLS-1$
        {
            return result
                .put("statistics", stats) //$NON-NLS-1$
                .put("text", renderMarkdown(filtered, stats, cancelled)) //$NON-NLS-1$
                .put("cancelled", cancelled) //$NON-NLS-1$
                .toJson();
        }
        return result
            .put("statistics", stats) //$NON-NLS-1$
            .put("findings", filtered) //$NON-NLS-1$
            .put("cancelled", cancelled) //$NON-NLS-1$
            .toJson();
    }

    private static ToolResult composition(ToolResult result, SubsystemMembership membership)
    {
        if (membership == null)
        {
            return result;
        }
        return result.put("subsystemName", membership.subsystemName()) //$NON-NLS-1$
            .put("nestedSubsystemsIncluded", true) //$NON-NLS-1$
            .put("compositionSize", membership.compositionSize()) //$NON-NLS-1$
            .put("composition", membership.compositionNote()); //$NON-NLS-1$
    }

    private void scanAttributes(IProject project, Set<Pattern> custom,
        List<Map<String, Object>> findings, WatchForCancel watch, SubsystemMembership membership)
    {
        IConfigurationProvider provider = Activator.getDefault().getConfigurationProvider();
        if (provider == null)
        {
            return;
        }
        Configuration config = provider.getConfiguration(project);
        if (config == null)
        {
            return;
        }
        for (java.lang.reflect.Method m : config.getClass().getMethods())
        {
            if (watch.raised())
            {
                return;
            }
            if (m.getParameterCount() != 0)
            {
                continue;
            }
            String name = m.getName();
            if (!name.startsWith("get") || "getClass".equals(name)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                continue;
            }
            if (!java.util.List.class.isAssignableFrom(m.getReturnType()))
            {
                continue;
            }
            try
            {
                Object value = m.invoke(config);
                if (value instanceof java.util.List)
                {
                    for (Object item : (java.util.List<?>) value)
                    {
                        // One metadata object is the boundary: its attributes, dimensions
                        // and resources are read together or not at all.
                        if (watch.stopHere())
                        {
                            return;
                        }
                        if (item instanceof MdObject)
                        {
                            MdObject object = (MdObject) item;
                            String owner = object.eClass().getName() + "." + object.getName(); //$NON-NLS-1$
                            if (membership != null && !membership.coversObject(owner))
                            {
                                continue;
                            }
                            scanMdObjectAttributes(object, custom, findings);
                        }
                    }
                }
            }
            catch (Throwable ignored)
            {
                // best-effort
            }
        }
    }

    /**
     * Scans one metadata object's attributes, dimensions and resources for sensitive data.
     * A collection getter this build does not expose is skipped.
     *
     * @param obj the object to scan
     * @param custom the caller's extra name patterns
     * @param findings the list findings are added to
     */
    @SuppressWarnings("unchecked")
    private void scanMdObjectAttributes(MdObject obj, Set<Pattern> custom,
        List<Map<String, Object>> findings)
    {
        try
        {
            for (String getter : new String[] { "getAttributes", "getDimensions", //$NON-NLS-1$ //$NON-NLS-2$
                "getResources" }) //$NON-NLS-1$
            {
                java.lang.reflect.Method m;
                try
                {
                    m = obj.getClass().getMethod(getter);
                }
                catch (NoSuchMethodException nsme)
                {
                    continue;
                }
                Object value = m.invoke(obj);
                if (!(value instanceof java.util.List))
                {
                    continue;
                }
                for (Object attr : (java.util.List<Object>) value)
                {
                    if (!(attr instanceof MdObject))
                    {
                        continue;
                    }
                    String attrName = ((MdObject) attr).getName();
                    if (attrName == null)
                    {
                        continue;
                    }
                    if (SensitivePatternLibrary.isSensitiveName(attrName)
                        || matchesAnyCustom(attrName, custom))
                    {
                        Map<String, Object> finding = new LinkedHashMap<>();
                        finding.put("kind", "ATTRIBUTE_NAME"); //$NON-NLS-1$ //$NON-NLS-2$
                        finding.put("severity", "WARNING"); //$NON-NLS-1$ //$NON-NLS-2$
                        finding.put("ownerFqn", obj.eClass().getName() + "." + obj.getName()); //$NON-NLS-1$ //$NON-NLS-2$
                        finding.put("attribute", attrName); //$NON-NLS-1$
                        finding.put("message", //$NON-NLS-1$
                            "Attribute name '" + attrName + "' looks like sensitive data"); //$NON-NLS-1$ //$NON-NLS-2$
                        findings.add(finding);
                    }
                }
            }
        }
        catch (Throwable ignored)
        {
            // best-effort
        }
    }

    private boolean matchesAnyCustom(String name, Set<Pattern> custom)
    {
        if (custom == null || custom.isEmpty())
        {
            return false;
        }
        for (Pattern pattern : custom)
        {
            if (pattern.matcher(name).find())
            {
                return true;
            }
        }
        return false;
    }

    private void scanBslFiles(IProject project, Set<String> checks,
        List<Map<String, Object>> findings, WatchForCancel watch, SubsystemMembership membership,
        IFile onlyModule) throws Exception
    {
        if (onlyModule != null)
        {
            // Asked before the file is read. The project and subsystem walks poll at each file;
            // this branch is the one file, and skipping the poll scans it after a cancel and
            // leaves the answer without the stop.
            if (watch.stopHere())
            {
                return;
            }
            scanBslFile(onlyModule, checks, findings);
            return;
        }
        org.eclipse.core.resources.IResourceVisitor visitor = resource -> {
            if (resource instanceof IFile && resource.getName().endsWith(".bsl") //$NON-NLS-1$
                && (membership == null || membership.coversPath(
                    resource.getProjectRelativePath().toString())))
            {
                if (watch.stopHere())
                {
                    // Returning false would only skip this one resource's children, and a
                    // walk over a whole project has plenty more to visit. Thrown, and
                    // caught below, so the findings collected so far are kept.
                    throw new org.eclipse.core.runtime.OperationCanceledException();
                }
                scanBslFile((IFile) resource, checks, findings);
            }
            return true;
        };
        try
        {
            project.accept(visitor, IResource.DEPTH_INFINITE, IResource.NONE);
        }
        catch (org.eclipse.core.runtime.OperationCanceledException stopped)
        {
            // The watch already remembers it, and the answer reads that rather than this.
        }
    }

    /** How many lines one log-record call may be gathered across before it is judged as it is. */
    private static final int LOG_RECORD_LINE_LIMIT = 20;

    /** A log-record call being gathered across the lines it is written on. */
    private static final class OpenLogRecord
    {
        /** The line the call starts on - the one a finding names. */
        private final int line;

        /** The text gathered so far, from the call name onward. */
        private final StringBuilder text = new StringBuilder();

        /** How many lines have been gathered into it. */
        private int lines;

        OpenLogRecord(int line)
        {
            this.line = line;
        }
    }

    /**
     * Gathers a log-record call across the lines it spans, and judges it once it is whole.
     *
     * @param open the call being gathered, or <code>null</code> when none is
     * @param line the line just read
     * @param lineNumber its number, one-based
     * @param file the file being scanned
     * @param findings where a finding goes
     * @return the call still being gathered, or <code>null</code> when nothing is open
     */
    private OpenLogRecord trackLogRecord(OpenLogRecord open, String line, int lineNumber, IFile file,
        List<Map<String, Object>> findings)
    {
        OpenLogRecord gathering = open;
        if (gathering == null)
        {
            Matcher start = SensitivePatternLibrary.LOG_RECORD_START.matcher(line);
            if (!start.find())
            {
                return null;
            }
            gathering = new OpenLogRecord(lineNumber);
            gathering.text.append(line.substring(start.start()));
        }
        else
        {
            gathering.text.append(' ').append(line);
        }
        gathering.lines++;
        if (bracketsStillOpen(gathering.text.toString())
            && gathering.lines < LOG_RECORD_LINE_LIMIT)
        {
            return gathering;
        }
        reportSensitiveNames(gathering, file, findings);
        return null;
    }

    /**
     * Whether the gathered text has an unclosed bracket, counting outside string literals.
     * <p>
     * Outside them because a comment or a message inside a call is written in the language of the
     * user - "Ошибка (код 5)" - and its brackets say nothing about where the call ends.
     * </p>
     *
     * @param text the gathered text
     * @return whether the call is still open
     */
    private static boolean bracketsStillOpen(String text)
    {
        String outsideLiterals = STRING_LITERAL.matcher(text).replaceAll("\"\""); //$NON-NLS-1$
        int depth = 0;
        for (int at = 0; at < outsideLiterals.length(); at++)
        {
            char character = outsideLiterals.charAt(at);
            if (character == '(')
            {
                depth++;
            }
            else if (character == ')')
            {
                depth--;
            }
        }
        return depth > 0;
    }

    /**
     * Whether the text carries this name as a name of its own, rather than inside a longer one.
     * <p>
     * The first argument of a log record is conventionally ИмяСобытия, which carries "имя" as a
     * substring; a check that counted that reported nearly every call in a configuration and so
     * said nothing about any of them. A name counts when what sits on either side of it is not
     * part of an identifier - a dot, a bracket, a space, a quote, the end of the text.
     * </p>
     *
     * @param lowered the text, lower case
     * @param name the sensitive name, lower case
     * @return whether the text names it
     */
    private static boolean carriesAsAName(String lowered, String name)
    {
        int at = lowered.indexOf(name);
        while (at >= 0)
        {
            boolean clearBefore = at == 0 || !partOfAName(lowered.charAt(at - 1));
            int after = at + name.length();
            boolean clearAfter = after >= lowered.length() || !partOfAName(lowered.charAt(after));
            if (clearBefore && clearAfter)
            {
                return true;
            }
            at = lowered.indexOf(name, at + 1);
        }
        return false;
    }

    /**
     * Whether a character can be part of an identifier.
     *
     * @param character the character
     * @return whether it continues a name
     */
    private static boolean partOfAName(char character)
    {
        return Character.isLetterOrDigit(character) || character == '_';
    }

    /**
     * Reports the first sensitive field name the gathered call carries, if any.
     *
     * @param record the gathered call
     * @param file the file it is in
     * @param findings where a finding goes
     */
    private static void reportSensitiveNames(OpenLogRecord record, IFile file,
        List<Map<String, Object>> findings)
    {
        String lowered = record.text.toString().toLowerCase();
        for (String sensitive : SensitivePatternLibrary.SENSITIVE_NAMES)
        {
            if (!carriesAsAName(lowered, sensitive))
            {
                continue;
            }
            Map<String, Object> finding = new LinkedHashMap<>();
            finding.put("kind", "LOG_SENSITIVE"); //$NON-NLS-1$ //$NON-NLS-2$
            finding.put("severity", "INFO"); //$NON-NLS-1$ //$NON-NLS-2$
            finding.put("file", file.getProjectRelativePath().toString()); //$NON-NLS-1$
            finding.put("line", Integer.valueOf(record.line)); //$NON-NLS-1$
            finding.put("matchedTerm", sensitive); //$NON-NLS-1$
            finding.put("message", //$NON-NLS-1$
                "Log record may include sensitive field '" + sensitive + "'"); //$NON-NLS-1$ //$NON-NLS-2$
            findings.add(finding);
            return;
        }
    }

    private void scanBslFile(IFile file, Set<String> checks, List<Map<String, Object>> findings)
    {
        try (BufferedReader reader = new BufferedReader(
            new InputStreamReader(file.getContents(), StandardCharsets.UTF_8)))
        {
            String line;
            int lineNumber = 0;
            OpenLogRecord openRecord = null;
            while ((line = reader.readLine()) != null)
            {
                lineNumber++;
                if (isEnabled("HARDCODED_SECRET", checks)) //$NON-NLS-1$
                {
                    Matcher literalMatcher = STRING_LITERAL.matcher(line);
                    while (literalMatcher.find())
                    {
                        String literal = literalMatcher.group(1);
                        Pattern matched = SensitivePatternLibrary.matchSecret(literal);
                        if (matched != null)
                        {
                            Map<String, Object> finding = new LinkedHashMap<>();
                            finding.put("kind", "HARDCODED_SECRET"); //$NON-NLS-1$ //$NON-NLS-2$
                            finding.put("severity", "ERROR"); //$NON-NLS-1$ //$NON-NLS-2$
                            finding.put("file", file.getProjectRelativePath().toString()); //$NON-NLS-1$
                            finding.put("line", lineNumber); //$NON-NLS-1$
                            finding.put("pattern", matched.pattern()); //$NON-NLS-1$
                            finding.put("message", //$NON-NLS-1$
                                "Hardcoded secret-like literal detected"); //$NON-NLS-1$
                            findings.add(finding);
                        }
                    }
                }
                if (isEnabled("COMMENT_LEAK", checks)) //$NON-NLS-1$
                {
                    if (SensitivePatternLibrary.EMAIL_IN_COMMENT.matcher(line).find())
                    {
                        Map<String, Object> finding = new LinkedHashMap<>();
                        finding.put("kind", "COMMENT_LEAK"); //$NON-NLS-1$ //$NON-NLS-2$
                        finding.put("severity", "WARNING"); //$NON-NLS-1$ //$NON-NLS-2$
                        finding.put("subkind", "email"); //$NON-NLS-1$ //$NON-NLS-2$
                        finding.put("file", file.getProjectRelativePath().toString()); //$NON-NLS-1$
                        finding.put("line", lineNumber); //$NON-NLS-1$
                        finding.put("message", "Email address in BSL comment"); //$NON-NLS-1$ //$NON-NLS-2$
                        findings.add(finding);
                    }
                    if (SensitivePatternLibrary.PHONE_IN_COMMENT.matcher(line).find())
                    {
                        Map<String, Object> finding = new LinkedHashMap<>();
                        finding.put("kind", "COMMENT_LEAK"); //$NON-NLS-1$ //$NON-NLS-2$
                        finding.put("severity", "WARNING"); //$NON-NLS-1$ //$NON-NLS-2$
                        finding.put("subkind", "phone"); //$NON-NLS-1$ //$NON-NLS-2$
                        finding.put("file", file.getProjectRelativePath().toString()); //$NON-NLS-1$
                        finding.put("line", lineNumber); //$NON-NLS-1$
                        finding.put("message", "Phone number in BSL comment"); //$NON-NLS-1$ //$NON-NLS-2$
                        findings.add(finding);
                    }
                }
                if (isEnabled("LOG_SENSITIVE", checks)) //$NON-NLS-1$
                {
                    openRecord = trackLogRecord(openRecord, line, lineNumber, file, findings);
                }
            }
            if (openRecord != null)
            {
                // The file ended with the call still open. What was gathered is judged rather than
                // dropped: a call whose bracket never closes is a file this scan could not parse,
                // not a call without sensitive fields.
                reportSensitiveNames(openRecord, file, findings);
            }
        }
        catch (Exception e)
        {
            Activator.logWarning("Failed to scan BSL " + file.getFullPath() + ": " //$NON-NLS-1$ //$NON-NLS-2$
                + e.getMessage());
        }
    }

    private static boolean isEnabled(String check, Set<String> enabled)
    {
        return enabled == null || enabled.isEmpty() || enabled.contains(check);
    }

    /**
     * Reads the checks argument into the canonical check names.
     * <p>
     * Names are matched without regard to case, because the schema spells them upper case and
     * callers do not. The word {@code all} - which the facade schema names as the default - selects
     * every check and reads as no selection. A name that is none of these is rejected rather than
     * dropped, beside {@code all} as well as alone.
     * </p>
     *
     * @param raw the argument value, or <code>null</code>
     * @return the canonical names, or <code>null</code> when every check is selected
     * @throws IllegalArgumentException on an unknown name; the message is the refusal text
     */
    private static Set<String> parseChecks(String raw)
    {
        if (raw == null || raw.isEmpty())
        {
            return null;
        }
        Set<String> set = new HashSet<>();
        boolean all = false;
        for (String part : raw.split("\\s*,\\s*")) //$NON-NLS-1$
        {
            if (part.isEmpty())
            {
                continue;
            }
            if ("all".equalsIgnoreCase(part)) //$NON-NLS-1$
            {
                all = true;
                continue;
            }
            String canonical = null;
            for (String known : CHECK_NAMES)
            {
                if (known.equalsIgnoreCase(part))
                {
                    canonical = known;
                    break;
                }
            }
            if (canonical == null)
            {
                List<String> valid = new ArrayList<>(CHECK_NAMES);
                valid.add("all"); //$NON-NLS-1$
                throw new IllegalArgumentException(
                    TextSuggest.invalidValue("checks", part, valid)); //$NON-NLS-1$
            }
            set.add(canonical);
        }
        return all ? null : set;
    }

    /**
     * Reads the customPatterns argument into compiled patterns.
     * <p>
     * Case folds for the whole of Unicode, because attribute names are written in Cyrillic as
     * often as in Latin, and the word classes read Cyrillic letters as word characters for the
     * same reason. A pattern that does not compile refuses the call: skipping it would answer
     * "nothing found" for a check that never ran.
     * </p>
     *
     * @param raw the argument value, or <code>null</code>
     * @return the compiled patterns, or <code>null</code> when the argument is absent
     * @throws IllegalArgumentException on a pattern that does not compile; the message names it
     */
    static Set<Pattern> parseCustomPatterns(String raw)
    {
        List<String> texts = splitPatterns(raw);
        if (texts == null)
        {
            return null;
        }
        Set<Pattern> patterns = new java.util.LinkedHashSet<>();
        for (String text : texts)
        {
            try
            {
                patterns.add(Pattern.compile(text, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
                    | Pattern.UNICODE_CHARACTER_CLASS));
            }
            catch (java.util.regex.PatternSyntaxException broken)
            {
                throw new IllegalArgumentException("customPatterns: the pattern '" + text //$NON-NLS-1$
                    + "' does not compile: " + broken.getMessage()); //$NON-NLS-1$
            }
        }
        return patterns;
    }

    /**
     * Splits the customPatterns argument into pattern texts.
     * <p>
     * A value that opens as a JSON array is read as one, so a pattern is never cut at a comma it
     * carries. Anything else splits at commas, except a comma inside a {n,m} quantifier, which is
     * part of the pattern it sits in.
     * </p>
     *
     * @param raw the argument value, or <code>null</code>
     * @return the pattern texts, or <code>null</code> when the argument is absent or yields nothing
     */
    private static List<String> splitPatterns(String raw)
    {
        if (raw == null || raw.trim().isEmpty())
        {
            return null;
        }
        String value = raw.trim();
        if (value.startsWith("[")) //$NON-NLS-1$
        {
            List<String> fromArray = new ArrayList<>();
            try
            {
                com.google.gson.JsonElement parsed = com.google.gson.JsonParser.parseString(value);
                if (parsed.isJsonArray())
                {
                    for (com.google.gson.JsonElement element : parsed.getAsJsonArray())
                    {
                        if (element.isJsonPrimitive())
                        {
                            String text = element.getAsString().trim();
                            if (!text.isEmpty())
                            {
                                fromArray.add(text);
                            }
                        }
                    }
                    return fromArray.isEmpty() ? null : fromArray;
                }
            }
            catch (RuntimeException notJson)
            {
                // Not the array it opened like - read it as a comma-separated string below.
            }
        }
        List<String> texts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int braceDepth = 0;
        for (int at = 0; at < value.length(); at++)
        {
            char character = value.charAt(at);
            if (character == '{')
            {
                braceDepth++;
            }
            else if (character == '}' && braceDepth > 0)
            {
                braceDepth--;
            }
            if (character == ',' && braceDepth == 0)
            {
                addPatternText(texts, current);
            }
            else
            {
                current.append(character);
            }
        }
        addPatternText(texts, current);
        return texts.isEmpty() ? null : texts;
    }

    /**
     * Closes one pattern text of a comma-separated customPatterns value.
     *
     * @param texts where the trimmed text goes
     * @param current the characters gathered so far; emptied by the call
     */
    private static void addPatternText(List<String> texts, StringBuilder current)
    {
        String text = current.toString().trim();
        current.setLength(0);
        if (!text.isEmpty())
        {
            texts.add(text);
        }
    }

    private static boolean matchesSeverity(String sev, String filter)
    {
        if (filter == null || "all".equalsIgnoreCase(filter)) //$NON-NLS-1$
        {
            return true;
        }
        switch (filter.toLowerCase())
        {
            case "error": //$NON-NLS-1$
                return "ERROR".equals(sev); //$NON-NLS-1$
            case "warning": //$NON-NLS-1$
                return "ERROR".equals(sev) || "WARNING".equals(sev); //$NON-NLS-1$ //$NON-NLS-2$
            case "info": //$NON-NLS-1$
                return true;
            default:
                return true;
        }
    }

    private static String renderMarkdown(List<Map<String, Object>> findings,
        Map<String, Object> stats, String cancelled)
    {
        StringBuilder sb = new StringBuilder("# Sensitive data scan\n\n"); //$NON-NLS-1$
        sb.append("**Findings:** ").append(stats.get("findings")).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Object omitted = stats.get("omittedBelowSeverityFilter"); //$NON-NLS-1$
        if (omitted != null)
        {
            sb.append(omitted).append(" findings below severity_filter were omitted.\n\n"); //$NON-NLS-1$
        }
        if (cancelled != null)
        {
            sb.append("> **").append(cancelled).append("**\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (findings.isEmpty())
        {
            // Only sayable when the scan finished. Stopped short, nothing found
            // means nothing was looked at, which is a different statement.
            sb.append(cancelled != null
                ? "Nothing had been found when the scan stopped.\n" //$NON-NLS-1$
                : "No sensitive data findings.\n"); //$NON-NLS-1$
            return sb.toString();
        }
        sb.append("| Kind | Severity | Location | Message |\n"); //$NON-NLS-1$
        sb.append("|---|---|---|---|\n"); //$NON-NLS-1$
        for (Map<String, Object> f : findings)
        {
            String location = f.containsKey("file") //$NON-NLS-1$
                ? f.get("file") + ":" + f.get("line") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                : (String) f.get("ownerFqn"); //$NON-NLS-1$
            sb.append("| ").append(cell(f.get("kind"))).append(" | ").append(cell(f.get("severity"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                .append(" | ").append(cell(location)).append(" | ").append(cell(f.get("message"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                .append(" |\n"); //$NON-NLS-1$
        }
        return sb.toString();
    }

    private static String cell(Object value)
    {
        return ru.aiedt.mcp.server.support.MarkdownTableHelper.escapeForTable(
            value == null ? null : String.valueOf(value));
    }

    private static String orDefault(String value, String fallback)
    {
        return value != null && !value.isEmpty() ? value : fallback;
    }
}
