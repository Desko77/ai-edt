/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;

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

    private static final int MAX_FILE_WORKERS = 4;

    // Active searches already have one guarded worker each. Only additional workers compete
    // for this process-wide allowance; an unrelated search never has to wait for one.
    private static final Semaphore EXTRA_FILE_WORKERS = new Semaphore(Math.min(MAX_FILE_WORKERS - 1,
        Math.max(0, Runtime.getRuntime().availableProcessors() - 2)));

    /**
     * How many characters the matcher may read between two looks at the clock. Small enough that
     * the delay after the budget runs out is a fraction of a millisecond, large enough that the
     * check does not weigh on an ordinary scan.
     */
    private static final int MATCH_CLOCK_STRIDE = 1 << 12;

    private final Semaphore extraFileWorkers;

    /** Creates a searcher using the shared process-wide worker allowance. */
    public CodeTextSearcher()
    {
        this(EXTRA_FILE_WORKERS);
    }

    /**
     * @param extraFileWorkers the shared allowance used by this searcher and any competing searchers
     */
    CodeTextSearcher(Semaphore extraFileWorkers)
    {
        this.extraFileWorkers = extraFileWorkers;
    }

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

        /**
         * @param deadline the common deadline after which neither pass may keep scanning
         * @return the deadline to use for pass 2
         */
        default long retryDeadline(long deadline)
        {
            return deadline;
        }

        /**
         * @param pass 1 for the initial scan, 2 for the flexible-whitespace retry
         * @param resource the resource about to be visited in walk order
         * @throws CoreException to stop the walk at this resource
         */
        default void beforeVisit(int pass, IResource resource) throws CoreException
        {
            // No-op in production.
        }

        /**
         * @param file the physical module to read (possibly on a file worker)
         * @return the decoded module text
         * @throws Exception when reading the module fails
         */
        default String readFile(IFile file) throws Exception
        {
            return BslModuleAccess.readFileText(file);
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
            firstPass.scan(roots);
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
            if (!unfinished(firstPass))
            {
                firstPass.wasInterrupted = true;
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
        if (collector.totalMatches == 0 && !collector.cancelled && !collector.wasInterrupted && !isRegex && !wholeWord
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
                    retry.scan(retryRoots);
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
                + " file(s); the matches below are what had been found so far._\n\n" //$NON-NLS-1$
                + incompleteModule(collector.interruptedModule) + formatted;
        }
        if (collector.timedOut)
        {
            boolean filtered = (fileMask != null && !fileMask.isEmpty()) || metadataFolderPrefix != null;
            return timeoutBanner(timeoutSeconds, collector.scannedFiles, filtered,
                collector.interruptedModule) + formatted;
        }
        return (collector.wasInterrupted ? incompleteModule(collector.interruptedModule) : "") + formatted; //$NON-NLS-1$
    }

    private static String incompleteModule(String module)
    {
        return module == null ? "" : "_The scan did not finish module " //$NON-NLS-1$ //$NON-NLS-2$
            + MarkdownContainment.data(module) + "._\n\n"; //$NON-NLS-1$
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
     * @param checkpoint checks the scan stop signals
     * @return the lines without separators
     */
    private static List<String> splitIntoLines(String content, Runnable checkpoint)
    {
        List<String> lines = new ArrayList<>();
        int length = content.length();
        int start = 0;
        int i = 0;
        int remaining = MATCH_CLOCK_STRIDE;
        while (i < length)
        {
            if (--remaining == 0)
            {
                checkpoint.run();
                remaining = MATCH_CLOCK_STRIDE;
            }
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
     * @param checkpoint checks the scan stop signals
     * @return the start offset of every line, ascending; the first entry is 0
     */
    private static int[] lineStartOffsets(String content, int lineCount, Runnable checkpoint)
    {
        int[] starts = new int[lineCount];
        int length = content.length();
        int line = 0;
        int i = 0;
        int remaining = MATCH_CLOCK_STRIDE;
        while (i < length && line < lineCount - 1)
        {
            if (--remaining == 0)
            {
                checkpoint.run();
                remaining = MATCH_CLOCK_STRIDE;
            }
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
     * @param checkpoint checks the scan stop signals
     * @return the offset the match's line is read from
     */
    private static int startOfContent(String content, int start, int end, Runnable checkpoint)
    {
        int from = start;
        int remaining = MATCH_CLOCK_STRIDE;
        for (int i = start; i < end && Character.isWhitespace(content.charAt(i)); i++)
        {
            if (--remaining == 0)
            {
                checkpoint.run();
                remaining = MATCH_CLOCK_STRIDE;
            }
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

        private final Runnable checkpoint;

        private int readsUntilCheck = MATCH_CLOCK_STRIDE;

        BudgetCheckedText(CharSequence text, Runnable checkpoint)
        {
            this.text = text;
            this.checkpoint = checkpoint;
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
                checkpoint.run();
                readsUntilCheck = MATCH_CLOCK_STRIDE;
            }
            return text.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end)
        {
            return new BudgetCheckedText(text.subSequence(start, end), checkpoint);
        }

        @Override
        public String toString()
        {
            return text.toString();
        }
    }

    /** The coordinator is the sole writer of the report; workers return one module each. */
    private record PendingModule(String path, Future<ModuleResult> result)
    {
    }

    private static final class ModuleResult
    {
        final List<MatchInfo> details = new ArrayList<>();

        int matches;

        boolean started;

        Exception readFailure;

        StopReason stop;
    }

    private enum StopReason
    {
        CANCELLED, INTERRUPTED, TIMED_OUT
    }

    /** Stops at a checkpoint without building a stack trace in the scanner. */
    private static final class MatchStopped
        extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        final StopReason reason;

        MatchStopped(StopReason reason)
        {
            super(null, null, false, false);
            this.reason = reason;
        }
    }

    /** Coordinates one pass. Only the visitor submits, and only it can merge in walk order. */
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

        private final Deque<PendingModule> pending = new ArrayDeque<>();
        private ExecutorService workers;
        private final List<Thread> workerThreads = new CopyOnWriteArrayList<>();
        private int windowSize;
        private volatile boolean interrupted;

        int totalMatches;
        int totalMatchedFiles;
        int scannedFiles;
        int skippedFiles;
        int collectedMatches;
        boolean wasInterrupted;
        boolean timedOut;
        boolean cancelled;
        boolean walkFailed;
        String interruptedModule;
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
            this.fileMask = fileMask == null ? null : fileMask.toLowerCase(Locale.ROOT);
            this.metadataFolderPrefix = metadataFolderPrefix;
            this.collectDetails = collectDetails;
            this.maxResults = maxResults;
            this.linesBefore = linesBefore;
            this.linesAfter = linesAfter;
            this.deadline = deadline;
            this.cancellation = cancellation;
        }

        void scan(List<IResource> roots) throws CoreException
        {
            int borrowed = 0;
            try
            {
                checkBeforeNextModule();
                // No search ever waits for another search's workers. Single-worker calls run
                // directly on the already stack-guarded coordinator.
                while (borrowed < MAX_FILE_WORKERS - 1 && extraFileWorkers.tryAcquire())
                {
                    borrowed++;
                }
                if (borrowed != 0)
                {
                    windowSize = borrowed + 1;
                    workers = Executors.newFixedThreadPool(windowSize, task ->
                    {
                        Thread thread = RegexStackGuard.newWorker("aiedt-code-search-file", task); //$NON-NLS-1$
                        workerThreads.add(thread);
                        return thread;
                    });
                }
                for (IResource src : roots)
                {
                    try
                    {
                        src.accept(this);
                    }
                    catch (CoreException | OperationCanceledException failure)
                    {
                        // The failed resource follows every file already offered by the visitor.
                        // An earlier module that cannot finish ends the prefix first. Keep a
                        // diagnostic for the later walk failure without changing the reply.
                        try
                        {
                            drain();
                        }
                        catch (RuntimeException | Error earlier)
                        {
                            Activator.logError("search_in_code: a later resource walk also failed: " //$NON-NLS-1$
                                + failure.getMessage(), failure);
                            throw earlier;
                        }
                        throw failure;
                    }
                    drain();
                    scanProvided(src.getProject());
                }
            }
            finally
            {
                try
                {
                    if (workers != null)
                    {
                        shutDownWorkers();
                    }
                }
                finally
                {
                    extraFileWorkers.release(borrowed);
                }
            }
        }

        @Override
        public boolean visit(IResource resource) throws CoreException
        {
            checkBeforeNextModule();
            passProbe.beforeVisit(pass, resource);
            if (!(resource instanceof IFile file) || !"bsl".equalsIgnoreCase(file.getFileExtension())) //$NON-NLS-1$
            {
                return true;
            }
            String relative = resource.getProjectRelativePath().toString();
            String displayPath = relative.startsWith("src/") ? relative.substring(4) : relative; //$NON-NLS-1$
            if (!passesFilters(displayPath))
            {
                return true;
            }
            Callable<String> read = () -> passProbe.readFile(file);
            int detailLimit = detailLimit();
            if (workers == null)
            {
                scanInline(displayPath, read, detailLimit);
            }
            else
            {
                // Hold at most one unmerged result per worker. No outstanding item retains raw text.
                pending.addLast(new PendingModule(displayPath, workers.submit(() -> scanModule(read, detailLimit))));
                if (pending.size() >= windowSize)
                {
                    mergeNext();
                }
            }
            return true;
        }

        private int detailLimit()
        {
            return collectDetails ? maxResults - collectedMatches : 0;
        }

        private boolean passesFilters(String displayPath)
        {
            return (fileMask == null || fileMask.isEmpty() || displayPath.toLowerCase(Locale.ROOT).contains(fileMask))
                && (metadataFolderPrefix == null || displayPath.startsWith(metadataFolderPrefix));
        }

        private void scanProvided(IProject project)
        {
            checkBeforeNextModule();
            // No provider API is dispatched to the file workers. The SPI does not promise that
            // a single call can list or read provider modules in parallel.
            for (IModuleSource module : ModuleSources.list(project))
            {
                checkBeforeNextModule();
                String displayPath = module.modulePath();
                if (displayPath != null && passesFilters(displayPath))
                {
                    scanInline(displayPath, () -> String.join("\n", module.lines()), detailLimit()); //$NON-NLS-1$
                }
            }
        }

        private void scanInline(String displayPath, Callable<String> read, int detailLimit)
        {
            scanningModule = displayPath;
            merge(displayPath, scanModule(read, detailLimit));
        }

        private void drain()
        {
            while (!pending.isEmpty() && !timedOut && !cancelled && !wasInterrupted)
            {
                mergeNext();
            }
        }

        private void mergeNext()
        {
            PendingModule module = pending.removeFirst();
            scanningModule = module.path();
            // On interrupt, allow the head worker to return its partial hit count. Its checkpoint
            // sees the shared stop even if interrupting get() consumed the coordinator's flag.
            try
            {
                for (;;)
                {
                    try
                    {
                        merge(module.path(), module.result().get());
                        return;
                    }
                    catch (InterruptedException stopped)
                    {
                        interruptReaders();
                    }
                }
            }
            catch (ExecutionException failed)
            {
                throw RegexStackGuard.unchecked(failed.getCause());
            }
            finally
            {
                if (interrupted)
                {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private void interruptReaders()
        {
            if (!interrupted)
            {
                // Publish the reason first: an interrupted read may throw IOException and clear
                // the worker's interrupt flag. It must not be reported as an unreadable module.
                interrupted = true;
                workerThreads.forEach(Thread::interrupt);
            }
        }

        private void checkBeforeNextModule()
        {
            if (Thread.currentThread().isInterrupted())
            {
                interruptReaders();
            }
            StopReason stop = stopReason();
            if (stop != null)
            {
                drain();
                stop(stop, null);
            }
        }

        private StopReason stopReason()
        {
            if (cancellation != null && cancellation.isCancelled())
            {
                return StopReason.CANCELLED;
            }
            if (interrupted || Thread.currentThread().isInterrupted())
            {
                return StopReason.INTERRUPTED;
            }
            return System.nanoTime() - deadline >= 0 ? StopReason.TIMED_OUT : null;
        }

        private void checkMatch()
        {
            StopReason stop = stopReason();
            if (stop != null)
            {
                throw new MatchStopped(stop);
            }
        }

        private void stop(StopReason reason, String module)
        {
            switch (reason)
            {
            case CANCELLED -> cancelled = true;
            case INTERRUPTED -> wasInterrupted = true;
            case TIMED_OUT -> timedOut = true;
            }
            interruptedModule = module;
            throw new OperationCanceledException();
        }

        private void shutDownWorkers()
        {
            // Interrupt an in-progress read where the resource implementation supports it, and
            // stop every matcher even after a failure that isn't a budget expiry or operator cancel.
            workers.shutdownNow();
            boolean restoreInterrupt = Thread.interrupted();
            try
            {
                // Keep the reservation until each actual thread has exited, not just until the
                // executor marks itself terminated (which happens on its last worker).
                for (Thread thread : workerThreads)
                {
                    for (;;)
                    {
                        try
                        {
                            thread.join();
                            break;
                        }
                        catch (InterruptedException stopped)
                        {
                            restoreInterrupt = true;
                        }
                    }
                }
            }
            finally
            {
                pending.clear();
                if (restoreInterrupt)
                {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private void merge(String path, ModuleResult result)
        {
            if (result.started)
            {
                scannedFiles++;
            }
            if (result.readFailure != null)
            {
                skippedFiles++;
                Activator.logWarning("search_in_code could not read " + path + ": " //$NON-NLS-1$ //$NON-NLS-2$
                    + result.readFailure.getMessage());
            }
            totalMatches += result.matches;
            if (result.matches > 0)
            {
                totalMatchedFiles++;
                matchCountByFile.put(path, result.matches);
                int keep = Math.min(result.details.size(), detailLimit());
                if (keep > 0)
                {
                    matchesByFile.computeIfAbsent(path, key -> new ArrayList<>()).addAll(result.details.subList(0, keep));
                    collectedMatches += keep;
                }
            }
            if (result.stop != null)
            {
                stop(result.stop, path);
            }
        }

        private ModuleResult scanModule(Callable<String> read, int detailLimit)
        {
            ModuleResult result = new ModuleResult();
            try
            {
                checkMatch();
                result.started = true;
                String content = read.call();
                checkMatch();
                scanText(content, detailLimit, result);
            }
            catch (MatchStopped stopped)
            {
                result.stop = stopped.reason;
            }
            catch (InterruptedException stopped)
            {
                Thread.currentThread().interrupt();
                result.stop = stopReason();
            }
            catch (Exception unreadable)
            {
                result.stop = stopReason();
                if (result.stop == null)
                {
                    result.readFailure = unreadable;
                }
            }
            return result;
        }

        /** Count one hit per starting line, with the original content and offsets. */
        private void scanText(String content, int detailLimit, ModuleResult result)
        {
            Runnable checkpoint = this::checkMatch;
            if (prefilter != null && !prefilter.mayMatch(content, checkpoint))
            {
                return;
            }
            Matcher matcher = pattern.matcher(new BudgetCheckedText(content, checkpoint));
            if (!matcher.find())
            {
                return;
            }
            List<String> lines = splitIntoLines(content, checkpoint);
            if (lines.isEmpty())
            {
                return;
            }
            int[] lineStarts = lineStartOffsets(content, lines.size(), checkpoint);
            int lineCursor = 0;
            int lastLine = -1;
            do
            {
                int start = startOfContent(content, matcher.start(), matcher.end(), checkpoint);
                while (lineCursor + 1 < lineStarts.length && lineStarts[lineCursor + 1] <= start)
                {
                    if ((++lineCursor & (MATCH_CLOCK_STRIDE - 1)) == 0)
                    {
                        checkpoint.run();
                    }
                }
                if (lineCursor == lastLine)
                {
                    continue;
                }
                lastLine = lineCursor;
                result.matches++;
                if (result.details.size() < detailLimit)
                {
                    int from = Math.max(0, lineCursor - linesBefore);
                    int to = Math.min(lines.size() - 1, lineCursor + linesAfter);
                    List<String> context = new ArrayList<>();
                    for (int j = from; j <= to; j++)
                    {
                        context.add((j + 1) + ": " + lines.get(j)); //$NON-NLS-1$
                    }
                    result.details.add(new MatchInfo(lineCursor + 1, context));
                }
            } while (matcher.find());
        }
    }
}
