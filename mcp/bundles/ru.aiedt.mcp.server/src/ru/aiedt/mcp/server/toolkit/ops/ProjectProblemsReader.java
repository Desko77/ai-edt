/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;

import com._1c.g5.v8.dt.validation.marker.IExtraInfoMap;
import com._1c.g5.v8.dt.validation.marker.StandardExtraInfo;
import com._1c.g5.v8.dt.validation.marker.IMarkerManager;
import com._1c.g5.v8.dt.validation.marker.Marker;
import com._1c.g5.v8.dt.validation.marker.MarkerSeverity;
import com.e1c.g5.v8.dt.check.settings.CheckUid;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.settings.ToolParamSettings;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.MarkdownContainment;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.session.SessionChangeTracker;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.MarkdownTableHelper;
import ru.aiedt.mcp.server.support.BmExtensionHelper;
import ru.aiedt.mcp.server.support.DiagnosticsBaselineStore;
import ru.aiedt.mcp.server.support.FileMarkers;
import ru.aiedt.mcp.server.support.MetadataTypeCatalog;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.modules.ModuleSources;
import ru.aiedt.mcp.server.support.ProjectStateGuard;

/**
 * Reports the validation problems EDT holds, filtered and scoped to what an agent actually asked
 * about.
 * <p>
 * The severity argument is read as a group, not a single level: {@code ERROR} covers the four levels
 * an agent means by "error", and each wider group adds the next one down. Scope decides how much is
 * scanned - only what the session touched, only named objects, the project, or everything - and a
 * compact mode folds a large set into per-check and per-location counts. Under the EDT markers a
 * second pass picks up plain Eclipse problem markers the model does not carry.
 * </p>
 */
public class ProjectProblemsReader
    implements IMcpTool
{
    private static final int LIMIT_MIN = 1;

    private static final int LIMIT_MAX = 1000;

    private static final int DEFAULT_LIMIT = 100;

    private static final int COMPACT_SCAN_CAP = 5000;

    private static final int PROJECT_SUMMARY_THRESHOLD = 200;

    private static final int REFRESH_ATTEMPTS = 3;

    private static final long REFRESH_SLEEP_MS = 300;

    private static final long READY_WAIT_MS = 60000;

    private static final int DEDUP_MESSAGE_LENGTH = 80;

    private static final int EXAMPLE_LENGTH = 100;

    private static final int TOP_LOCATIONS = 20;

    @Override
    public String getName()
    {
        return "get_project_errors"; //$NON-NLS-1$
    }

    @Override
    public String getDescription()
    {
        return "Back-compat alias of `diagnostics` `operation=get_project_errors`; prefer the facade for new prompts. " //$NON-NLS-1$
            + "Get configuration problems from EDT, each with its check code, description, object " //$NON-NLS-1$
            + "location, and severity. severity accepts group levels (ERROR is the default, returning " //$NON-NLS-1$
            + "ERRORS+BLOCKER+CRITICAL+MAJOR; WARNING adds MINOR; INFO adds TRIVIAL; ALL removes the filter) " //$NON-NLS-1$
            + "or the concrete EDT levels themselves (ERRORS, BLOCKER, CRITICAL, MAJOR, MINOR, TRIVIAL, " //$NON-NLS-1$
            + "NONE). A typo such as 'ERORR' raises a clear error instead of silently returning everything. " //$NON-NLS-1$
            + "Scope (default 'session') limits the scan to files touched since EDT started - " //$NON-NLS-1$
            + "handy right after write_module_source / edit_metadata. Each finding carries the " //$NON-NLS-1$
            + "line it sits on where the check reports one, or @<character offset> where the " //$NON-NLS-1$
            + "check gives only that; the cell is empty for a finding on an object as a whole. " //$NON-NLS-1$
            + "scope=object needs 'objects'; " //$NON-NLS-1$
            + "scope=project / scope=all scan everything (scope=project auto-summarizes past 200 markers). " //$NON-NLS-1$
            + "Results can be filtered to specific objects by FQN (e.g. 'Document.SalesOrder', 'Catalog.Products'). " //$NON-NLS-1$
            + "Russian type names work too (e.g. '\u0414\u043E\u043A\u0443\u043C\u0435\u043D\u0442.\u041F\u0440\u0438\u0445\u043E\u0434\u043D\u0430\u044F\u041D\u0430\u043A\u043B\u0430\u0434\u043D\u0430\u044F', " //$NON-NLS-1$
            + "'\u0421\u043F\u0440\u0430\u0432\u043E\u0447\u043D\u0438\u043A.\u041D\u043E\u043C\u0435\u043D\u043A\u043B\u0430\u0442\u0443\u0440\u0430'). compact=true collapses the result into grouped counts (per checkId " //$NON-NLS-1$
            + "and per location, one representative message each) instead of one row per marker - reach for " //$NON-NLS-1$
            + "it on large error sets."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", //$NON-NLS-1$
                "Restrict results to this project (optional). Also accepted as 'project'. " //$NON-NLS-1$
                    + "Omitted, the answer covers the whole workspace - and a workspace where a " //$NON-NLS-1$
                    + "configuration and its extension carry the same object names is exactly " //$NON-NLS-1$
                    + "where that matters.") //$NON-NLS-1$
            .stringProperty("severity", //$NON-NLS-1$
                "Severity filter. Group levels (recommended): ERROR (the default - " //$NON-NLS-1$
                    + "ERRORS+BLOCKER+CRITICAL+MAJOR), WARNING (adds MINOR), INFO (adds TRIVIAL), ALL " //$NON-NLS-1$
                    + "(no filtering). Concrete native levels are accepted too: ERRORS, BLOCKER, CRITICAL, " //$NON-NLS-1$
                    + "MAJOR, MINOR, TRIVIAL, NONE.") //$NON-NLS-1$
            .stringProperty("checkId", //$NON-NLS-1$
                "Keep only checks whose id contains this substring (e.g. 'ql-temp-table-index') (optional)") //$NON-NLS-1$
            .stringArrayProperty("objects", //$NON-NLS-1$
                "Keep only these object FQNs (e.g. ['Document.SalesOrder', 'Catalog.Products']); Russian " //$NON-NLS-1$
                    + "type names work too (e.g. '\u0414\u043E\u043A\u0443\u043C\u0435\u043D\u0442.\u041F\u0440\u043E\u0434\u0430\u0436\u0430\u0422\u043E\u0432\u0430\u0440\u043E\u0432'). Limits the result to " //$NON-NLS-1$
                    + "these objects, and implies scope=object when set.") //$NON-NLS-1$
            .integerProperty("limit", "Cap on the number of results (default: 100, max: 1000)") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("scope", //$NON-NLS-1$
                "Marker scope: 'session' (default - only files touched since EDT started, tracked " //$NON-NLS-1$
                    + "internally), 'object' (needs 'objects'), 'project' (every marker in the " //$NON-NLS-1$
                    + "project, auto-summarized past 200), 'all' (every open project). Passing " //$NON-NLS-1$
                    + "'objects' implies scope=object. Note: a full revalidation (revalidate_objects " //$NON-NLS-1$
                    + "with no objects given) or clean_project marks the entire project as changed, so " //$NON-NLS-1$
                    + "scope=session right afterward reports the whole project - use scope=object with " //$NON-NLS-1$
                    + "explicit FQNs to narrow it down.") //$NON-NLS-1$
            .stringProperty("fileFilter", //$NON-NLS-1$
                "Substring filter on the marker's location text, applied on top of scope. E.g. " //$NON-NLS-1$
                    + "'CommonModule.Common' to keep only common modules.") //$NON-NLS-1$
            .booleanProperty("waitForRefresh", //$NON-NLS-1$
                "If true (the default), poll the marker stream up to 3x300ms after an empty first " //$NON-NLS-1$
                    + "read, giving EDT time to publish freshly-computed markers. Turn off on very " //$NON-NLS-1$
                    + "large projects when speed matters more than freshness.") //$NON-NLS-1$
            .booleanProperty("compact", //$NON-NLS-1$
                "If true (default false), returns a grouped summary instead of one row per marker: a " //$NON-NLS-1$
                    + "'by check' table (checkId, count, one sample message) and a 'top locations' " //$NON-NLS-1$
                    + "table (location, count). Aggregates across up to 5000 markers and " //$NON-NLS-1$
                    + "bypasses the scope=project past-200 summarizer. Best when a flat list would be " //$NON-NLS-1$
                    + "unreadable.") //$NON-NLS-1$
            .booleanProperty("extraInfo", //$NON-NLS-1$
                "If true (default false), adds an 'Extra' column carrying whatever the check " //$NON-NLS-1$
                    + "attached to the marker beyond its position - model feature ids, and any " //$NON-NLS-1$
                    + "custom keys the check chose to record. Most findings carry nothing here; " //$NON-NLS-1$
                    + "use it when a message alone does not say what the check objected to.") //$NON-NLS-1$
            .booleanProperty("sinceBaseline", //$NON-NLS-1$
                "If true (default false), answers only with findings absent from the baseline " //$NON-NLS-1$
                    + "recorded for this project (diagnostics operation=save_baseline) and adds " //$NON-NLS-1$
                    + "resolvedSinceBaseline. Needs projectName; refuses when no baseline is " //$NON-NLS-1$
                    + "recorded.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        if (projectName == null || projectName.isEmpty())
        {
            // "project" is what a caller reaches for, and an unrecognised name was simply dropped:
            // the answer then covered the whole workspace and looked like a filtered one. Measured
            // on the demo stand - 3 findings under projectName, 32 under project.
            projectName = JsonUtils.extractStringArgument(params, "project"); //$NON-NLS-1$
        }
        String severity = JsonUtils.extractStringArgument(params, "severity"); //$NON-NLS-1$
        String checkId = JsonUtils.extractStringArgument(params, "checkId"); //$NON-NLS-1$
        String objectsRaw = JsonUtils.extractStringArgument(params, "objects"); //$NON-NLS-1$
        String objectsRefusal = objectsNotArrayRefusal(objectsRaw);
        if (objectsRefusal != null)
        {
            return objectsRefusal;
        }
        List<String> objects = parseObjectsList(objectsRaw);
        String scope = JsonUtils.extractStringArgument(params, "scope"); //$NON-NLS-1$
        String fileFilter = JsonUtils.extractStringArgument(params, "fileFilter"); //$NON-NLS-1$
        boolean waitForRefresh = JsonUtils.extractBooleanArgument(params, "waitForRefresh", true); //$NON-NLS-1$
        boolean compact = JsonUtils.extractBooleanArgument(params, "compact", false); //$NON-NLS-1$
        boolean extraInfo = JsonUtils.extractBooleanArgument(params, "extraInfo", false); //$NON-NLS-1$
        boolean sinceBaseline = JsonUtils.extractBooleanArgument(params, "sinceBaseline", false); //$NON-NLS-1$
        if (sinceBaseline && (projectName == null || projectName.isEmpty()))
        {
            // The baseline is recorded per project, so a comparison without a project has nothing
            // to compare against - and answering the unfiltered workspace would read as one.
            return baselineNeedsProjectRefusal();
        }

        if (projectName != null && !projectName.isEmpty())
        {
            String gate = waitForRefresh ? ProjectStateGuard.checkReadyOrWait(projectName, READY_WAIT_MS)
                : ProjectStateGuard.checkReadyOrError(projectName);
            if (gate != null)
            {
                // The one place this markdown tool answers with a JSON error object.
                return ToolResult.error(gate).toJson();
            }
        }

        String resolvedScope =
            scope == null || scope.isEmpty() ? (objects.isEmpty() ? "session" : "object") //$NON-NLS-1$ //$NON-NLS-2$
                : scope.toLowerCase(Locale.ROOT);

        int configured = ToolParamSettings.getInstance()
            .getParameterValue("get_project_errors", "limit", DEFAULT_LIMIT); //$NON-NLS-1$ //$NON-NLS-2$
        int limit = JsonUtils.extractIntArgument(params, "limit", configured); //$NON-NLS-1$
        limit = Math.max(LIMIT_MIN, Math.min(LIMIT_MAX, limit));

        String answer = getProjectErrors(projectName, severity, checkId, objects, limit, resolvedScope, fileFilter,
            waitForRefresh, compact, extraInfo, sinceBaseline);
        if (answer.startsWith("# Request Failed")) //$NON-NLS-1$
        {
            return answer;
        }
        // Markers come from the validation of the model, and the model holds none of the modules
        // a provider keeps outside it: a clean answer over such a project is clean about part of
        // the code. Without a project named the answer spans the workspace, and so does the count.
        List<IProject> covered = new ArrayList<>();
        if (projectName == null || projectName.isEmpty())
        {
            for (IProject candidate : ResourcesPlugin.getWorkspace().getRoot().getProjects())
            {
                if (candidate.isAccessible())
                {
                    covered.add(candidate);
                }
            }
        }
        else
        {
            IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
            if (project.exists())
            {
                covered.add(project);
            }
        }
        return ModuleSources.appendCoverage(covered, "markers", answer); //$NON-NLS-1$
    }

    /**
     * Counts every error standing against a project, not only against named objects.
     * <p>
     * The baseline an irreversible operation is judged against. Counting only the objects that
     * moved lets a project that was already broken come back clean, and hides an error the
     * operation caused somewhere it did not touch directly - which is exactly where a dependency
     * that travelled without its owner shows up.
     * </p>
     *
     * @param projectName the project.
     * @return the count, or -1 when the marker service cannot be reached - which is not zero, and
     *         zero is what a clean project looks like
     */
    public static long countAllErrors(String projectName)
    {
        Activator activator = Activator.getDefault();
        IMarkerManager markerManager = activator == null ? null : activator.getMarkerManager();
        if (markerManager == null)
        {
            return -1L;
        }
        ICheckRepository checkRepository = activator == null ? null : activator.getCheckRepository();
        Filter filter = new Filter(projectName, parseSeverityFilter("ERROR"), null, //$NON-NLS-1$
            new HashSet<>(), new HashSet<>(), false, null);
        return countMatching(markerManager, checkRepository, filter, targetProjects(projectName))
            .value;
    }

    /**
     * Counts the errors standing against a named set of objects.
     * <p>
     * Exists so that "how many errors are on these objects" has ONE answer in this codebase. The
     * caller is a merge, which leaves a configuration in a state nobody has looked at yet and must
     * not report success without saying whether the project still validates - but a second counter
     * written next to the merge would drift from this one, and two answers to one question is worse
     * than a slightly wider public surface here.
     * </p>
     *
     * @param projectName the project the objects belong to; may be <code>null</code> for all.
     * @param objects the object FQNs to count against; empty counts nothing.
     * @return the number of ERROR-severity markers, or -1 when the marker service is unavailable
     *         and the question therefore has no answer rather than the answer zero
     */
    public static long countErrorsOn(String projectName, List<String> objects)
    {
        if (objects == null || objects.isEmpty())
        {
            return 0L;
        }
        Activator activator = Activator.getDefault();
        IMarkerManager markerManager = activator == null ? null : activator.getMarkerManager();
        if (markerManager == null)
        {
            // Not zero. Zero is what a clean project looks like, and this is not that.
            return -1L;
        }
        ICheckRepository checkRepository = activator == null ? null : activator.getCheckRepository();
        Set<String> objectFqns = new HashSet<>();
        for (String fqn : objects)
        {
            objectFqns.addAll(MetadataTypeCatalog.getAllFqnVariants(fqn));
        }
        Filter filter = new Filter(projectName, parseSeverityFilter("ERROR"), null, objectFqns, //$NON-NLS-1$
            new HashSet<>(), false, null);
        return countMatching(markerManager, checkRepository, filter, targetProjects(projectName)).value;
    }

    /** What stands in for the object of a marker whose object data the environment has not computed. */
    static final String OBJECT_NOT_COMPUTED = "(object data not computed)"; //$NON-NLS-1$

    /** How many markers of the call in progress on this thread had no computed object data. */
    private static final ThreadLocal<int[]> UNCOMPUTED_MARKERS = ThreadLocal.withInitial(() -> new int[1]);

    /**
     * Reads the object a marker is reported on, and survives a marker that cannot say.
     * <p>
     * The environment computes a marker's object data apart from the marker itself, and a marker
     * can be met before that has happened - or after it failed: reading the presentation then
     * throws from inside the marker. One such marker must not cost the caller every other row, so
     * it is counted and given a placeholder: it matches no object or file filter, and is listed
     * under the placeholder when nothing narrows the question.
     * </p>
     *
     * @param marker the marker
     * @return the presentation, or {@link #OBJECT_NOT_COMPUTED} when the marker cannot give one
     */
    static String presentationOf(Marker marker)
    {
        return presentationFrom(marker::getObjectPresentation);
    }

    /**
     * Runs a read of a marker's object presentation and survives its failure.
     *
     * @param read the read; the seam a test drives without a marker of the environment
     * @return what the read answered, or {@link #OBJECT_NOT_COMPUTED} when it threw
     */
    static String presentationFrom(java.util.function.Supplier<String> read)
    {
        try
        {
            return read.get();
        }
        catch (RuntimeException notComputed)
        {
            UNCOMPUTED_MARKERS.get()[0]++;
            return OBJECT_NOT_COMPUTED;
        }
    }

    /**
     * The sentence an answer ends with when markers without computed object data were met.
     *
     * @param uncomputed how many such markers the call met
     * @return the note, or an empty string when there were none
     */
    static String uncomputedNote(int uncomputed)
    {
        if (uncomputed <= 0)
        {
            return ""; //$NON-NLS-1$
        }
        return "\n\n_" + uncomputed + " marker(s) carry no computed object data: they match no object or " //$NON-NLS-1$ //$NON-NLS-2$
            + "file filter and are listed as " + OBJECT_NOT_COMPUTED + " when nothing narrows the question. " //$NON-NLS-1$ //$NON-NLS-2$
            + "project_admin operation=clean_project rebuilds that data._\n"; //$NON-NLS-1$
    }

    /**
     * What a failed read says: the exception's own text, or its class when it carries none.
     *
     * @param failure what was thrown
     * @return a description that is never the word null
     */
    static String failureText(Throwable failure)
    {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }

    /**
     * The full entry point.
     *
     * @param projectName the project to restrict to, or <code>null</code>/empty for all
     * @param severity the severity filter argument
     * @param checkId a check id substring to keep, or <code>null</code>/empty for any
     * @param objects the object FQNs to keep
     * @param limit the most rows to return, already clamped
     * @param scope the resolved scope
     * @param fileFilter a presentation substring to keep, or <code>null</code>/empty for any
     * @param waitForRefresh whether to poll after an empty first read
     * @param compact whether to fold the result into grouped counts
     * @param extraInfo whether to carry each marker's non-positional extra info
     * @param sinceBaseline whether to answer only with findings absent from the recorded baseline
     * @return the markdown report, or a {@code # Error} document
     */
    public static String getProjectErrors(String projectName, String severity, String checkId,
        List<String> objects, int limit, String scope, String fileFilter, boolean waitForRefresh,
        boolean compact, boolean extraInfo, boolean sinceBaseline)
    {
        int[] uncomputed = UNCOMPUTED_MARKERS.get();
        uncomputed[0] = 0;
        try
        {
            String answer = collectProjectErrors(projectName, severity, checkId, objects, limit, scope,
                fileFilter, waitForRefresh, compact, extraInfo, sinceBaseline);
            return answer + uncomputedNote(uncomputed[0]);
        }
        finally
        {
            UNCOMPUTED_MARKERS.remove();
        }
    }

    /**
     * The ten-argument overload without the baseline comparison: the comparison is off.
     *
     * @param projectName the project to restrict to, or <code>null</code>/empty for all
     * @param severity the severity filter argument
     * @param checkId a check id substring to keep, or <code>null</code>/empty for any
     * @param objects the object FQNs to keep
     * @param limit the most rows to return, already clamped
     * @param scope the resolved scope
     * @param fileFilter a presentation substring to keep, or <code>null</code>/empty for any
     * @param waitForRefresh whether to poll after an empty first read
     * @param compact whether to fold the result into grouped counts
     * @param extraInfo whether to carry each marker's non-positional extra info
     * @return the markdown report, or a {@code # Error} document
     */
    public static String getProjectErrors(String projectName, String severity, String checkId,
        List<String> objects, int limit, String scope, String fileFilter, boolean waitForRefresh,
        boolean compact, boolean extraInfo)
    {
        return getProjectErrors(projectName, severity, checkId, objects, limit, scope, fileFilter,
            waitForRefresh, compact, extraInfo, false);
    }

    /**
     * The body of {@link #getProjectErrors}, without the count of markers that had no object data.
     */
    private static String collectProjectErrors(String projectName, String severity, String checkId,
        List<String> objects, int limit, String scope, String fileFilter, boolean waitForRefresh,
        boolean compact, boolean extraInfo, boolean sinceBaseline)
    {
        try
        {
            Activator activator = Activator.getDefault();
            IMarkerManager markerManager = activator == null ? null : activator.getMarkerManager();
            if (markerManager == null)
            {
                return "# Request Failed\n\nThe IMarkerManager service is unavailable"; //$NON-NLS-1$
            }
            ICheckRepository checkRepository = activator == null ? null : activator.getCheckRepository();

            Set<MarkerSeverity> severityFilter;
            try
            {
                severityFilter = parseSeverityFilter(severity);
            }
            catch (IllegalArgumentException e)
            {
                return "# Request Failed\n\n" + MarkdownContainment.data(e.getMessage()); //$NON-NLS-1$
            }

            if (projectName != null && !projectName.isEmpty()
                && !ResourcesPlugin.getWorkspace().getRoot().getProject(projectName).exists())
            {
                return "# Request Failed\n\n" //$NON-NLS-1$
                    + MarkdownContainment.data(ProjectResolver.describeNotFound(projectName));
            }

            String resolvedScope = scope == null ? "all" : scope.toLowerCase(Locale.ROOT); //$NON-NLS-1$

            boolean sessionScope = "session".equals(resolvedScope); //$NON-NLS-1$
            if (sessionScope && SessionChangeTracker.size() == 0)
            {
                return "# No Session Changes\n\nscope=session is set, but no files have been touched since " //$NON-NLS-1$
                    + "EDT started yet.\n\nUse scope=project to scan the whole project, or write a " //$NON-NLS-1$
                    + "module first via write_module_source / edit_metadata."; //$NON-NLS-1$
            }

            Set<String> sessionFqns = sessionScope ? buildSessionFqns() : new HashSet<>();
            Set<String> objectFqns = new HashSet<>();
            for (String fqn : objects)
            {
                objectFqns.addAll(MetadataTypeCatalog.getAllFqnVariants(fqn));
            }
            // Named before the markers are counted. An address the model does not hold matches no
            // marker, so the answer below is a clean page - and a clean page over a mistyped FQN
            // reads as "this object has no errors", which is the opposite of what happened.
            String unresolved = unresolvedNotice(projectName, objects);

            Filter filter =
                new Filter(projectName, severityFilter, checkId, objectFqns, sessionFqns, sessionScope, fileFilter);

            // The comparison needs every matching marker, not a page of them: a page cut short
            // would read the findings it never collected as resolved. Same cap the compact view
            // already scans.
            int collectLimit = compact || sinceBaseline ? Math.max(limit, COMPACT_SCAN_CAP) : limit;

            List<ErrorInfo> collected = waitForRefresh
                ? retryEmptyRead(
                    () -> collectMarkers(markerManager, checkRepository, filter, collectLimit, extraInfo))
                : collectMarkers(markerManager, checkRepository, filter, collectLimit, extraInfo);

            if (collected.size() < collectLimit)
            {
                collectEclipseMarkers(collected, targetProjects(projectName), filter, collectLimit);
            }

            if (sinceBaseline)
            {
                return renderSinceBaseline(DiagnosticsBaselineStore.stateDir(), projectName,
                    collapseErrors(collected), collected.size(), unresolved, severityFilter, checkId,
                    fileFilter, objectFqns, sessionScope, sessionFqns, limit, collectLimit);
            }

            if (compact)
            {
                return unresolved + formatCompact(collected, resolvedScope, projectName, severity, checkId,
                    objects, collectLimit);
            }
            if ("project".equals(resolvedScope) && collected.size() >= limit) //$NON-NLS-1$
            {
                // Counted through the SAME filter the rows came through. It used to be counted by
                // project alone, so a caller who had narrowed to one check and legitimately filled
                // the page was told the project holds forty thousand markers and advised to pass
                // the filter it had just passed. A number that answers a question nobody asked
                // reads as a refusal, and this one was sending callers back to narrow something
                // already narrow.
                MatchCount total =
                    countMatching(markerManager, checkRepository, filter, targetProjects(projectName));
                // Against what came back, not against a fixed threshold. Exactly `limit` matches
                // with `limit` rows returned is a COMPLETE answer, and heading it "more matches
                // than fit" tells the caller to narrow a request that already returned everything.
                if (total.exceeds(collected.size()) && total.exceeds(PROJECT_SUMMARY_THRESHOLD))
                {
                    // This used to RETURN here, so an overflowing project answered with the
                    // header alone - "Returned: 300" above an empty page, while the 300 rows
                    // sat collected and were thrown away. Finding out which checks fire on a
                    // large configuration then took one call per object. The warning belongs
                    // in front of the rows, not instead of them.
                    return unresolved + capNotice(total, collected.size(), filter.isNarrowed())
                        + formatMarkers(collected, resolvedScope, projectName, severity, checkId,
                            objects, limit, extraInfo);
                }
            }
            return unresolved
                + formatMarkers(collected, resolvedScope, projectName, severity, checkId, objects, limit, extraInfo);
        }
        catch (Exception e)
        {
            return "# Request Failed\n\nCould not collect project errors: " //$NON-NLS-1$
                + MarkdownContainment.data(failureText(e));
        }
    }

    /**
     * Five-argument legacy overload. Scope becomes {@code object} when objects are given and
     * {@code all} otherwise - note {@code all}, not {@code session}.
     *
     * @param projectName the project to restrict to
     * @param severity the severity filter argument
     * @param checkId a check id substring to keep
     * @param objects the object FQNs to keep
     * @param limit the most rows to return
     * @return the markdown report
     */
    public static String getProjectErrors(String projectName, String severity, String checkId,
        List<String> objects, int limit)
    {
        String scope = objects != null && !objects.isEmpty() ? "object" : "all"; //$NON-NLS-1$ //$NON-NLS-2$
        return getProjectErrors(projectName, severity, checkId, objects == null ? new ArrayList<>() : objects,
            limit, scope, null, false, false, false);
    }

    /**
     * Eight-argument legacy overload; compact is off.
     *
     * @param projectName the project to restrict to
     * @param severity the severity filter argument
     * @param checkId a check id substring to keep
     * @param objects the object FQNs to keep
     * @param limit the most rows to return
     * @param scope the scope
     * @param fileFilter a presentation substring to keep
     * @param waitForRefresh whether to poll after an empty first read
     * @return the markdown report
     */
    public static String getProjectErrors(String projectName, String severity, String checkId,
        List<String> objects, int limit, String scope, String fileFilter, boolean waitForRefresh)
    {
        return getProjectErrors(projectName, severity, checkId, objects, limit, scope, fileFilter,
            waitForRefresh, false, false);
    }

    /**
     * Parses the {@code objects} argument, a JSON array of strings. Package-visible because
     * {@code save_baseline} narrows its baseline through the same argument and the same reading of
     * it.
     *
     * @param raw the raw argument value
     * @return the FQNs, never <code>null</code>, empty when the argument is missing or not an array
     */
    static List<String> parseObjectsList(String raw)
    {
        List<String> result = new ArrayList<>();
        if (raw == null)
        {
            return result;
        }
        String value = raw.trim();
        if (value.isEmpty())
        {
            return result;
        }
        try
        {
            JsonElement parsed = JsonParser.parseString(value);
            if (parsed.isJsonArray())
            {
                for (JsonElement element : parsed.getAsJsonArray())
                {
                    if (element.isJsonPrimitive())
                    {
                        result.add(element.getAsString());
                    }
                }
            }
        }
        catch (Exception e)
        {
            // Not a JSON array; leave the list empty.
        }
        return result;
    }

    /**
     * The refusal for an {@code objects} argument that is not a JSON array.
     * <p>
     * A scalar or unparseable value parses to the same empty list as an omitted argument, and the
     * query then runs unfiltered while the caller reads the answer as filtered. Refusing with the
     * shape the argument should have had is cheaper than a wrong answer that looks right.
     * </p>
     *
     * @param raw the raw argument value; may be <code>null</code>
     * @return the refusal markdown, or <code>null</code> when the argument is absent, blank or a
     *         JSON array
     */
    static String objectsNotArrayRefusal(String raw)
    {
        if (raw == null || raw.trim().isEmpty())
        {
            return null;
        }
        try
        {
            if (JsonParser.parseString(raw.trim()).isJsonArray())
            {
                return null;
            }
        }
        catch (RuntimeException e)
        {
            // Not JSON at all; the refusal below says what was expected.
        }
        return "# Request Failed\n\nobjects must be a JSON array of FQN strings, " //$NON-NLS-1$
            + "e.g. [\"Catalog.Products\", \"Document.SalesOrder\"] - got: " //$NON-NLS-1$
            + MarkdownContainment.data(raw);
    }

    // --------------------------------------------------------------- baseline comparison

    /**
     * The refusal a baseline comparison gets when no project stands behind it. The baseline is
     * recorded per project, so a comparison over the unfiltered workspace has nothing to subtract
     * from - and answering it would read as one.
     *
     * @return the refusal markdown, naming the operation that records a baseline
     */
    static String baselineNeedsProjectRefusal()
    {
        return "# Request Failed\n\nsinceBaseline=true subtracts a baseline recorded for a project, " //$NON-NLS-1$
            + "and projectName is missing. Record one first: diagnostics operation=save_baseline " //$NON-NLS-1$
            + "projectName=<name>, then ask with projectName and sinceBaseline=true."; //$NON-NLS-1$
    }

    /**
     * The refusal a comparison gets when the project has no baseline recorded.
     *
     * @param projectName the project asked about
     * @return the refusal markdown, naming the operation that records a baseline
     */
    static String baselineAbsentRefusal(String projectName)
    {
        return "# Request Failed\n\nProject '" + MarkdownContainment.data(projectName) //$NON-NLS-1$ //$NON-NLS-2$
            + "' has no recorded baseline. " //$NON-NLS-1$
            + "Record one first: diagnostics operation=save_baseline projectName=" //$NON-NLS-1$
            + MarkdownContainment.data(projectName) + "."; //$NON-NLS-1$
    }

    /**
     * The refusal a comparison gets when the baseline file exists but this build cannot use it.
     * <p>
     * An unreadable file is never an empty baseline: empty says the project was clean when the
     * baseline was taken, and a file that cannot be read says nothing of the sort.
     * </p>
     *
     * @param projectName the project asked about
     * @param why what is wrong with the file
     * @return the refusal markdown, naming the operation that records a baseline again
     */
    static String baselineUnreadableRefusal(String projectName, String why)
    {
        return "# Request Failed\n\nThe baseline of project '" + MarkdownContainment.data(projectName) //$NON-NLS-1$ //$NON-NLS-2$
            + "' cannot be read: " //$NON-NLS-1$
            + MarkdownContainment.data(why) + ". Record it again: diagnostics operation=save_baseline projectName=" //$NON-NLS-1$
            + MarkdownContainment.data(projectName) + "."; //$NON-NLS-1$
    }

    /**
     * The refusal a baseline save gets when the collection reached its cap.
     * <p>
     * A baseline over a truncated read would hold less than everything, and the comparison after
     * it would name resolved the findings the save never saw. Reading without the cap is not the
     * remedy either: the cap is what keeps one call's rows bounded, and a whole-project baseline
     * is exactly the call that would otherwise hold every marker of a large configuration.
     * </p>
     *
     * @param cap the cap the collection reached
     * @return the refusal markdown, naming the narrowing that fits under the cap
     */
    static String cappedBaselineRefusal(int cap)
    {
        return "# Request Failed\n\nThe collection reached its cap of " + cap //$NON-NLS-1$
            + " markers, so a baseline written now would hold less than everything - " //$NON-NLS-1$
            + "it was not written. Narrow the area: pass objects=[...] to record the baseline " //$NON-NLS-1$
            + "of named objects only."; //$NON-NLS-1$
    }

    /**
     * Renders the findings that stand now and did not stand at the recorded baseline.
     * <p>
     * The subtraction happens inside the frame of the query - severity, check id, file filter and
     * the object or session scope the caller asked with - so the two sides answer the same
     * question. A baseline scoped to named objects is compared over those objects alone; the
     * findings of anything else are named as not compared rather than left to read as new. The
     * answer opens with the same notice about requested addresses the model does not hold that
     * the plain report opens with: without it, a mistyped FQN reads as an empty diff - the
     * opposite of what happened.
     * </p>
     * <p>
     * A read that reached its collection cap saw only part of what stands, and every baseline
     * record the unseen part holds would count as resolved. So a truncated read answers with its
     * new findings - counted among the markers it did read, and says so - and carries no resolved
     * count at all, which is what separates "not determined" from zero.
     * </p>
     * <p>
     * Package-visible with its inputs already mapped, so a plain test drives the comparison
     * without a workspace: the current findings arrive as records and the baseline directory as
     * a path.
     * </p>
     *
     * @param baselineDir the directory the baseline lives in; <code>null</code> answers a refusal
     * @param projectName the project whose baseline is subtracted
     * @param current the findings standing now, already collapsed and already filtered by the
     *            query's own filters
     * @param collectedCount how many markers the current findings were collected from
     * @param unresolved the notice naming requested addresses the model does not hold, prefixed
     *            to the answer exactly as the plain report prefixes it; may be empty
     * @param severityFilter the severity set the query kept, or <code>null</code> for every level
     * @param checkId the check-id substring of the query, or <code>null</code>/empty for any
     * @param fileFilter the presentation substring of the query, or <code>null</code>/empty for any
     * @param objectFqns the FQN variants of the query's object filter
     * @param sessionScope whether the query is scoped to the session's objects
     * @param sessionFqns the session's FQN variants; empty outside session scope
     * @param limit the most rows to return
     * @param collectLimit the cap the current findings were collected under
     * @return the markdown report
     */
    static String renderSinceBaseline(java.nio.file.Path baselineDir, String projectName,
        List<DiagnosticsBaselineStore.Diagnostic> current, int collectedCount, String unresolved,
        Set<MarkerSeverity> severityFilter, String checkId, String fileFilter, Set<String> objectFqns,
        boolean sessionScope, Set<String> sessionFqns, int limit, int collectLimit)
    {
        if (projectName == null || projectName.isEmpty())
        {
            return baselineNeedsProjectRefusal();
        }
        java.nio.file.Path dir = baselineDir;
        if (dir == null)
        {
            return "# Request Failed\n\nThe plugin state location is unavailable, " //$NON-NLS-1$
                + "so no baseline can be read."; //$NON-NLS-1$
        }
        DiagnosticsBaselineStore.Baseline baseline;
        try
        {
            baseline = DiagnosticsBaselineStore.load(dir, projectName);
        }
        catch (DiagnosticsBaselineStore.UnreadableBaselineException unreadable)
        {
            return baselineUnreadableRefusal(projectName, unreadable.getMessage());
        }
        catch (java.io.IOException failed)
        {
            return "# Request Failed\n\nCould not read the baseline of project '" //$NON-NLS-1$
                + MarkdownContainment.data(projectName) + "': " + MarkdownContainment.data(failureText(failed));
        }
        if (baseline == null)
        {
            return baselineAbsentRefusal(projectName);
        }

        // The frame applies the object set and the session set together, the way the marker
        // filter applied them to the rows above: a record that fits only one of the two was
        // never in the question, and counting it resolved would read a narrowing as a cure.
        List<DiagnosticsBaselineStore.Diagnostic> framed = DiagnosticsBaselineStore.frame(
            baseline.diagnostics, severityNamesOf(severityFilter), checkId, fileFilter, objectFqns,
            sessionScope, sessionFqns);

        List<DiagnosticsBaselineStore.Diagnostic> compared = current;
        int notCompared = 0;
        if (baseline.isScoped())
        {
            Set<String> scopeVariants = new HashSet<>();
            for (String fqn : baseline.objects)
            {
                scopeVariants.addAll(MetadataTypeCatalog.getAllFqnVariants(fqn));
            }
            compared = DiagnosticsBaselineStore.withinObjects(current, scopeVariants);
            notCompared = current.size() - compared.size();
        }

        DiagnosticsBaselineStore.Diff diff = DiagnosticsBaselineStore.compare(framed, compared);

        boolean truncated = collectedCount >= collectLimit;
        StringBuilder builder = new StringBuilder();
        if (diff.appeared.isEmpty())
        {
            builder.append("# Nothing New Since Baseline\n\n"); //$NON-NLS-1$
        }
        else
        {
            builder.append("# Configuration Issues (since baseline)\n\n"); //$NON-NLS-1$
        }
        builder.append("**Baseline saved at:** ").append(baseline.savedAt).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        builder.append("**New since baseline:** ").append(diff.appearedCount()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (truncated)
        {
            builder.append("**Scan truncated:** the scan reached its cap of ").append(collectLimit) //$NON-NLS-1$
                .append(" markers; findings past the cap were neither listed nor compared, " //$NON-NLS-1$
                    + "the number of resolved findings is not determined, and new findings are " //$NON-NLS-1$
                    + "counted among the read markers only.\n"); //$NON-NLS-1$
        }
        else
        {
            builder.append("**resolvedSinceBaseline:** ").append(diff.resolvedCount).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (notCompared > 0)
        {
            builder.append("**Not compared:** the baseline covers only ") //$NON-NLS-1$
                .append(MarkdownContainment.data(String.join(", ", baseline.objects))) //$NON-NLS-1$
                .append("; ").append(notCompared) //$NON-NLS-1$
                .append(" finding(s) of other objects stand outside the comparison.\n"); //$NON-NLS-1$
        }
        builder.append("\n"); //$NON-NLS-1$
        if (diff.appeared.isEmpty())
        {
            return unresolved + builder.toString();
        }
        int shown = Math.min(diff.appeared.size(), limit);
        builder.append("| Message | Where | Severity | Check | Count |\n"); //$NON-NLS-1$
        builder.append("|-------------|----------|----------|------------|-------|\n"); //$NON-NLS-1$
        for (int i = 0; i < shown; i++)
        {
            DiagnosticsBaselineStore.Diagnostic finding = diff.appeared.get(i);
            builder.append("| ").append(MarkdownTableHelper.escapeForTable(finding.message)) //$NON-NLS-1$
                .append(" | ").append(MarkdownTableHelper.escapeForTable(finding.objectPresentation)) //$NON-NLS-1$
                .append(" | ").append(finding.severity == null ? "" : finding.severity) //$NON-NLS-1$ //$NON-NLS-2$
                .append(" | `").append(finding.checkId).append("` | ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(finding.count)
                .append(" |\n"); //$NON-NLS-1$
        }
        if (diff.appeared.size() > limit)
        {
            builder.append("\n_Showing ").append(limit).append(" of ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(diff.appeared.size()).append(" new finding(s) - raise limit to see the rest._\n"); //$NON-NLS-1$
        }
        return unresolved + builder.toString();
    }

    /**
     * Maps the collected rows to the records a baseline is made of, collapsing identical triples.
     * Each record carries the marker's short check code beside its identity, so a later query
     * naming either spelling of the check meets the record, and the place the row is shown at
     * beside the reference it is identified by, so the same query filters and prints the record
     * the way it filters and prints the marker standing now.
     *
     * @param errors the collected rows
     * @return the collapsed records, one per identical triple
     */
    static List<DiagnosticsBaselineStore.Diagnostic> collapseErrors(List<ErrorInfo> errors)
    {
        List<DiagnosticsBaselineStore.Diagnostic> findings = new ArrayList<>();
        for (ErrorInfo error : errors)
        {
            findings.add(new DiagnosticsBaselineStore.Diagnostic(
                error.objectKey == null ? "" : error.objectKey, //$NON-NLS-1$
                checkIdentityOf(error), error.checkCode,
                error.message == null ? "" : error.message, //$NON-NLS-1$
                error.severityNative)
                    .shownAt(error.objectPresentation));
        }
        return DiagnosticsBaselineStore.collapse(findings);
    }

    /**
     * The check identity a row reports: its symbolic id, or its short code when there is no
     * symbolic one - the same choice the report's Check column makes.
     *
     * @param error the row
     * @return the identity, never <code>null</code>
     */
    private static String checkIdentityOf(ErrorInfo error)
    {
        if (error.checkId != null && !error.checkId.isEmpty())
        {
            return error.checkId;
        }
        return error.checkCode == null ? "" : error.checkCode; //$NON-NLS-1$
    }

    /**
     * The native severity names a filter set stands for.
     *
     * @param severityFilter the parsed severity filter, or <code>null</code> for no filter
     * @return the names, or <code>null</code> when every level passes
     */
    private static Set<String> severityNamesOf(Set<MarkerSeverity> severityFilter)
    {
        if (severityFilter == null)
        {
            return null;
        }
        Set<String> names = new HashSet<>();
        for (MarkerSeverity severity : severityFilter)
        {
            names.add(severity.name());
        }
        return names;
    }

    /** The ceiling a baseline snapshot collects under: the compact view's own scan cap. */
    static final int BASELINE_COLLECT_CAP = COMPACT_SCAN_CAP;

    /** What a baseline snapshot holds, or the refusal that stopped it. */
    static final class BaselineSnapshot
    {
        /** The refusal to answer with; <code>null</code> when the snapshot was taken. */
        final String refusal;

        /** The collapsed findings, one record per identical triple. */
        final List<DiagnosticsBaselineStore.Diagnostic> diagnostics;

        /** Whether the collection reached its cap and may hold less than everything. */
        final boolean capped;

        BaselineSnapshot(String refusal)
        {
            this.refusal = refusal;
            this.diagnostics = new ArrayList<>();
            this.capped = false;
        }

        BaselineSnapshot(List<DiagnosticsBaselineStore.Diagnostic> diagnostics, boolean capped)
        {
            this.refusal = null;
            this.diagnostics = diagnostics;
            this.capped = capped;
        }
    }

    /**
     * Collects every finding standing on a project, all severities and all checks, as the record a
     * baseline is written from.
     *
     * @param projectName the project to collect over
     * @param objects the object FQNs to narrow to; empty for the whole project
     * @return the snapshot, or the refusal that stopped it
     */
    static BaselineSnapshot collectBaselineSnapshot(String projectName, List<String> objects)
    {
        if (projectName == null || projectName.isEmpty())
        {
            return new BaselineSnapshot("projectName is required"); //$NON-NLS-1$
        }
        try
        {
            Activator activator = Activator.getDefault();
            IMarkerManager markerManager = activator == null ? null : activator.getMarkerManager();
            if (markerManager == null)
            {
                return new BaselineSnapshot("# Request Failed\n\nThe IMarkerManager service is unavailable"); //$NON-NLS-1$
            }
            if (!ResourcesPlugin.getWorkspace().getRoot().getProject(projectName).exists())
            {
                return new BaselineSnapshot("# Request Failed\n\n" //$NON-NLS-1$
                    + MarkdownContainment.data(ProjectResolver.describeNotFound(projectName)));
            }
            String gate = ProjectStateGuard.checkReadyOrWait(projectName, READY_WAIT_MS);
            if (gate != null)
            {
                return new BaselineSnapshot(gate);
            }
            ICheckRepository checkRepository = activator.getCheckRepository();
            Set<String> objectFqns = new HashSet<>();
            for (String fqn : objects)
            {
                objectFqns.addAll(MetadataTypeCatalog.getAllFqnVariants(fqn));
            }
            Filter filter =
                new Filter(projectName, null, null, objectFqns, new HashSet<>(), false, null);
            // The same retry the error report makes: right after a validation or a build the
            // markers are still on their way, and a single empty read here would record an empty
            // baseline that names every standing finding new.
            List<ErrorInfo> collected = retryEmptyRead(
                () -> collectMarkers(markerManager, checkRepository, filter, BASELINE_COLLECT_CAP,
                    false));
            if (collected.size() < BASELINE_COLLECT_CAP)
            {
                collectEclipseMarkers(collected, targetProjects(projectName), filter,
                    BASELINE_COLLECT_CAP);
            }
            return new BaselineSnapshot(collapseErrors(collected), collected.size() >= BASELINE_COLLECT_CAP);
        }
        catch (Exception e)
        {
            return new BaselineSnapshot("# Request Failed\n\nCould not collect project errors: " //$NON-NLS-1$
                + MarkdownContainment.data(failureText(e)));
        }
    }

    /**
     * The heading that names the requested addresses the model does not hold.
     * <p>
     * Asked through {@link BmExtensionHelper#addressResolves}, which is the same question
     * {@code revalidate_objects} answers, and which knows that a form, a template or an attribute
     * is not a BM top object. Without a named project there is nothing to ask, and the notice is
     * empty.
     * </p>
     *
     * @param projectName the project the addresses belong to; may be <code>null</code>
     * @param objects the requested addresses; may be empty
     * @return the notice, ending in a blank line, or an empty string when every address resolves
     */
    static String unresolvedNotice(String projectName, List<String> objects)
    {
        if (projectName == null || projectName.isEmpty() || objects == null || objects.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
        if (!project.exists())
        {
            return ""; //$NON-NLS-1$
        }
        return describeMissing(missingAmong(objects, fqn -> BmExtensionHelper.addressResolves(project, fqn)));
    }

    /**
     * The addresses a resolver does not recognise, in the order they were asked for.
     * <p>
     * Split out from the lookup so the decision can be driven by a test: a mixed request, where one
     * address stands and another does not, is the case that matters and the one a workspace-bound
     * method cannot be asked about.
     * </p>
     *
     * @param objects the requested addresses
     * @param resolves answers whether the model holds an address
     * @return the addresses it does not hold; empty when every one of them stands
     */
    static List<String> missingAmong(List<String> objects, java.util.function.Predicate<String> resolves)
    {
        List<String> missing = new ArrayList<>();
        if (objects == null)
        {
            return missing;
        }
        for (String fqn : objects)
        {
            if (!resolves.test(fqn))
            {
                missing.add(fqn);
            }
        }
        return missing;
    }

    /**
     * The wording of the notice, kept apart from the lookup so it can be read without a workspace.
     *
     * @param missing the addresses the model does not hold; empty gives an empty notice
     * @return the notice, ending in a blank line
     */
    static String describeMissing(List<String> missing)
    {
        if (missing == null || missing.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        return "# Addresses Not In The Model\n\n" //$NON-NLS-1$
            + "The project holds no object under: " + MarkdownContainment.data(String.join(", ", missing)) //$NON-NLS-1$ //$NON-NLS-2$
            + ".\nNothing below is filtered to " + (missing.size() == 1 ? "that address" : "them") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " - check the spelling of the FQN.\n\n"; //$NON-NLS-1$
    }

    // Package-visible for ProjectProblemsSeverityNoticeTest: the compact path once
    // reached this with the filters stripped, and told a caller who had asked for ALL
    // that the default was in force. A test is what keeps the two paths saying the same
    // thing.
    /**
     * The answer for a query that matched nothing, naming every filter that was in
     * force when it matched nothing.
     * <p>
     * Every filter, including the ones the caller did not set. An empty answer is a
     * claim about the project, and it is only true within the filters that produced it;
     * omitting one turns "nothing at this severity" into "nothing", which is how a check
     * with live findings came to be recorded as a check that does not fire.
     * </p>
     *
     * @param resolvedScope the scope actually used.
     * @param projectName the project filter, or <code>null</code>/empty for none.
     * @param severity the severity argument as given, <code>null</code> for the default.
     * @param checkId the check filter, or <code>null</code>/empty for none.
     * @param objects the object filter; never <code>null</code>.
     * @return the markdown.
     */
    static String nothingFoundMessage(String resolvedScope, String projectName, String severity,
        String checkId, List<String> objects)
    {
        StringBuilder builder = new StringBuilder("# Nothing Found\n\n"); //$NON-NLS-1$
        if (resolvedScope != null && !resolvedScope.isEmpty())
        {
            builder.append("Scope: **").append(MarkdownContainment.data(resolvedScope)).append("**\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (projectName != null && !projectName.isEmpty())
        {
            builder.append("Project: **").append(MarkdownContainment.data(projectName)).append("**\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // Named whether or not it was passed. The severity filter is the one that
        // silently empties an answer: it defaults to the ERROR group, and a check
        // reporting MINOR - which most style and doc-comment checks do - then reads
        // as "not firing" rather than "filtered out". Leaving the default unstated
        // is what let that be mistaken for a missing feature.
        builder.append("Severity: ").append(describeSeverityFilter(severity)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (checkId != null && !checkId.isEmpty())
        {
            builder.append("Check: ").append(MarkdownContainment.codeSpan(checkId)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (objects != null && !objects.isEmpty())
        {
            builder.append("Objects: ").append(MarkdownContainment.data(String.join(", ", objects))) //$NON-NLS-1$ //$NON-NLS-2$
                .append("\n"); //$NON-NLS-1$
        }
        builder.append("\nNothing matches the given criteria."); //$NON-NLS-1$
        if (!isEveryLevel(severity))
        {
            // Only severity is worth suggesting. compact=true builds on the same
            // filter, so it would come back just as empty - offering it as a way
            // round the severity filter would send the caller in a circle.
            builder.append(" Findings below that level are excluded - pass severity=ALL " //$NON-NLS-1$
                + "to see every level."); //$NON-NLS-1$
        }
        return builder.toString();
    }

    /**
     * Spells out the severity filter actually in force, for an answer that came back
     * empty.
     * <p>
     * The default is a filter like any other, and it is the one that catches people
     * out: most style, module-structure and doc-comment checks report MINOR, which the
     * ERROR group drops. An empty answer that lists scope, project and objects but not
     * the severity reads as "this check does not fire here" - and has been taken to
     * mean the filter was broken, or the check unavailable, when the findings were
     * sitting there one argument away.
     * </p>
     *
     * @param severity the severity argument as given, possibly <code>null</code>.
     * @return a phrase naming the level and what it leaves out.
     */
    // Package-visible for ProjectProblemsReaderTest: the exact levels each group covers
    // is the content of the message, so it is what a test has to hold.
    static String describeSeverityFilter(String severity)
    {
        String requested =
            severity == null || severity.isEmpty() ? null : severity.trim().toUpperCase(Locale.ROOT);
        if (requested == null)
        {
            return "**ERROR** (the default - BLOCKER, CRITICAL, MAJOR, ERRORS; " //$NON-NLS-1$
                + "MINOR and TRIVIAL are NOT included)"; //$NON-NLS-1$
        }
        switch (requested)
        {
        case "ERROR": //$NON-NLS-1$
            return "**ERROR** (BLOCKER, CRITICAL, MAJOR, ERRORS; " //$NON-NLS-1$
                + "MINOR and TRIVIAL are NOT included)"; //$NON-NLS-1$
        case "WARNING": //$NON-NLS-1$
            return "**WARNING** (the ERROR group plus MINOR; TRIVIAL is NOT included)"; //$NON-NLS-1$
        case "INFO": //$NON-NLS-1$
            return "**INFO** (the ERROR group plus MINOR and TRIVIAL)"; //$NON-NLS-1$
        case "ALL": //$NON-NLS-1$
            return "**ALL** (no severity filter)"; //$NON-NLS-1$
        default:
            return "**" + requested + "** (that native level alone)"; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Whether the severity argument lets every level through, i.e. whether an empty
     * answer still has a severity filter left to blame.
     *
     * @param severity the severity argument as given, possibly <code>null</code>.
     * @return <code>true</code> only for ALL.
     */
    static boolean isEveryLevel(String severity)
    {
        return severity != null && "ALL".equalsIgnoreCase(severity.trim()); //$NON-NLS-1$
    }

    /**
     * Turns the severity argument into the set of levels it stands for.
     *
     * @param severity the severity argument
     * @return the levels to keep, or <code>null</code> for no filter
     * @throws IllegalArgumentException when the value is neither a group nor a native level
     */
    private static Set<MarkerSeverity> parseSeverityFilter(String severity)
    {
        Set<MarkerSeverity> errorGroup = EnumSet.of(MarkerSeverity.ERRORS, MarkerSeverity.BLOCKER,
            MarkerSeverity.CRITICAL, MarkerSeverity.MAJOR);
        if (severity == null || severity.isEmpty())
        {
            return errorGroup;
        }
        switch (severity.toUpperCase(Locale.ROOT))
        {
        case "ERROR": //$NON-NLS-1$
            return errorGroup;
        case "WARNING": //$NON-NLS-1$
            errorGroup.add(MarkerSeverity.MINOR);
            return errorGroup;
        case "INFO": //$NON-NLS-1$
            errorGroup.add(MarkerSeverity.MINOR);
            errorGroup.add(MarkerSeverity.TRIVIAL);
            return errorGroup;
        case "ALL": //$NON-NLS-1$
            return null;
        default:
            try
            {
                return EnumSet.of(MarkerSeverity.valueOf(severity.toUpperCase(Locale.ROOT)));
            }
            catch (IllegalArgumentException e)
            {
                throw new IllegalArgumentException("Unrecognized severity '" + severity //$NON-NLS-1$
                    + "'. Use a group level (ERROR, WARNING, INFO, ALL) or one of the concrete native levels " //$NON-NLS-1$
                    + "(ERRORS, BLOCKER, CRITICAL, MAJOR, MINOR, TRIVIAL, NONE)."); //$NON-NLS-1$
            }
        }
    }

    /**
     * Builds the set of FQN variants of the objects the session touched.
     *
     * @return the lowercased FQN variants, never <code>null</code>
     */
    private static Set<String> buildSessionFqns()
    {
        Set<String> fqns = new HashSet<>();
        for (String path : SessionChangeTracker.getModifiedPaths())
        {
            String[] parts = path.split("/"); //$NON-NLS-1$
            int srcIndex = -1;
            for (int i = 0; i < parts.length; i++)
            {
                if ("src".equals(parts[i])) //$NON-NLS-1$
                {
                    srcIndex = i;
                    break;
                }
            }
            if (srcIndex < 0 || srcIndex + 2 >= parts.length)
            {
                continue;
            }
            String type = MetadataTypeCatalog.getTypeByDirectoryName(parts[srcIndex + 1]);
            if (type == null)
            {
                continue;
            }
            fqns.addAll(MetadataTypeCatalog.getAllFqnVariants(type + "." + parts[srcIndex + 2])); //$NON-NLS-1$
        }
        return fqns;
    }

    /**
     * Reads until the reader answers non-empty, retrying an empty first read a few times.
     * <p>
     * A validation that has just been asked for publishes its markers with a delay, and a single
     * read right after a build meets none of them - which reads as a clean project, and for a
     * baseline record would mean an empty "before" that names every standing finding new. One
     * helper serves the report and the baseline record so the two cannot drift apart.
     * </p>
     * <p>
     * Package-visible so a plain test drives the retry without a marker manager behind it.
     * </p>
     *
     * @param <T> the row type
     * @param read the read to repeat; must never answer <code>null</code>
     * @return the first non-empty answer, or the empty last answer when every retry stays empty
     */
    static <T> List<T> retryEmptyRead(java.util.function.Supplier<List<T>> read)
    {
        List<T> collected = read.get();
        if (!collected.isEmpty())
        {
            return collected;
        }
        for (int attempt = 0; attempt < REFRESH_ATTEMPTS; attempt++)
        {
            try
            {
                Thread.sleep(REFRESH_SLEEP_MS);
            }
            catch (InterruptedException interrupted)
            {
                Thread.currentThread().interrupt();
                break;
            }
            collected = read.get();
            if (!collected.isEmpty())
            {
                return collected;
            }
        }
        return collected;
    }

    /**
     * Collects the EDT markers that pass the filter, up to the limit.
     *
     * @param markerManager the marker manager
     * @param checkRepository the check repository, for resolving short ids
     * @param filter the predicate
     * @param collectLimit the most to collect
     * @param extraInfo whether each row should carry the marker's non-positional extra info
     * @return the collected rows
     */
    private static List<ErrorInfo> collectMarkers(IMarkerManager markerManager,
        ICheckRepository checkRepository, Filter filter, int collectLimit, boolean extraInfo)
    {
        List<ErrorInfo> result = new ArrayList<>();
        // The check-id filter runs on the mapped row, not the raw marker: only the
        // row carries the resolved symbolic id, and testing the same value the
        // report prints is what keeps the filter and the grouped view in step.
        markerManager.markers()
            .filter(filter::matchesEdt)
            .map(marker -> toErrorInfo(marker, checkRepository, extraInfo))
            .filter(error -> filter.matchesCheckIdentity(error.checkId, error.checkCode))
            .limit(collectLimit)
            .forEach(result::add);
        return result;
    }

    /**
     * What the position column shows for one finding.
     * <p>
     * The line when the check reported one. Some checks give an exact character offset and no
     * line at all; throwing that away would leave the column empty next to a finding whose place
     * is known exactly, so the offset is printed instead, marked with {@code @} so the two can
     * never be read as the same number. Nothing at all means the finding has no place inside a
     * file - it is about the object as a whole.
     * </p>
     *
     * @param error the row
     * @return the cell text, possibly empty
     */
    private static String positionCell(ErrorInfo error)
    {
        if (error.line >= 0)
        {
            return Integer.toString(error.line);
        }
        return error.charStart >= 0 ? "@" + error.charStart : ""; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Maps an EDT marker to a report row.
     *
     * @param marker the marker
     * @param checkRepository the check repository, for resolving the short id
     * @return the row
     */
    private static ErrorInfo toErrorInfo(Marker marker, ICheckRepository checkRepository,
        boolean withExtraInfo)
    {
        String checkCode = marker.getCheckId();
        String resolvedCheckId = resolveCheckId(checkRepository, checkCode, marker.getProject());
        boolean hasDocumentation = CheckDocReader.hasCheckDocumentation(resolvedCheckId);
        MarkerSeverity severity = marker.getSeverity();
        String severityNative = severity != null ? severity.name() : MarkerSeverity.NONE.name();
        // The position lives in the marker's extra info, not on the marker itself. Without it a
        // module with eight findings of one check can only be compared by count - which tells a
        // caller that its own rule is wrong somewhere, and nothing about where.
        int line = -1;
        int charStart = -1;
        int charEnd = -1;
        String extraRendered = null;
        try
        {
            IExtraInfoMap extra = marker.getExtraInfo();
            if (extra != null)
            {
                line = extra.getIntOrDefault(StandardExtraInfo.TEXT_LINE, -1);
                charStart = extra.getIntOrDefault(StandardExtraInfo.TEXT_OFFSET, -1);
                int length = extra.getIntOrDefault(StandardExtraInfo.TEXT_LENGTH, -1);
                charEnd = charStart >= 0 && length >= 0 ? charStart + length : -1;
                if (withExtraInfo)
                {
                    extraRendered = renderExtraInfo(extra);
                }
            }
        }
        catch (RuntimeException e)
        {
            // A marker whose extra info will not read is still worth reporting without a position;
            // losing the finding entirely would be the worse trade.
            line = -1;
        }
        return new ErrorInfo(checkCode, resolvedCheckId, hasDocumentation, marker.getMessage(),
            presentationOf(marker), severityNative, line, charStart, charEnd, extraRendered);
    }

    /**
     * Renders what a check attached to its marker beyond the position already shown in
     * its own columns.
     * <p>
     * The map is the check's, not ours: past the standard keys it may hold anything the
     * check chose to record. That is the point of surfacing it - when a message says
     * only "property (method) of object not found", whatever the check kept about WHAT
     * it failed to find is the difference between reproducing its rule and guessing at
     * it. Nothing is interpreted here; the entries are handed over as they were written.
     * </p>
     * <p>
     * The three position keys are left out because the line and offset columns already
     * carry them, and repeating them in every row would bury the rare entry that is
     * actually worth reading.
     * </p>
     *
     * @param extra the marker's extra info; an {@code IExtraInfoMap} is a
     *            {@code Map<String, String>}, and a plain map serves just as well.
     * @return {@code key=value} pairs joined by "; ", ordered by key, or
     *         <code>null</code> when nothing is left after the position keys.
     */
    // Package-visible for ProjectProblemsExtraInfoTest.
    static String renderExtraInfo(Map<String, String> extra)
    {
        if (extra == null || extra.isEmpty())
        {
            return null;
        }
        List<String> rendered = new ArrayList<>();
        for (Map.Entry<String, String> entry : extra.entrySet())
        {
            String key = entry.getKey();
            if (key == null || isPositionKey(key))
            {
                continue;
            }
            rendered.add(key + "=" + entry.getValue()); //$NON-NLS-1$
        }
        if (rendered.isEmpty())
        {
            return null;
        }
        // Sorted so two runs over the same marker read the same way - a caller diffing
        // our answer against its own must not see a change that is only map ordering.
        rendered.sort(null);
        return String.join("; ", rendered); //$NON-NLS-1$
    }

    /** Whether this key is one the line / offset columns already report. */
    private static boolean isPositionKey(String key)
    {
        return key.equals(StandardExtraInfo.TEXT_LINE.getKey())
            || key.equals(StandardExtraInfo.TEXT_OFFSET.getKey())
            || key.equals(StandardExtraInfo.TEXT_LENGTH.getKey());
    }

    /**
     * Resolves a marker's short check id to its symbolic id.
     *
     * @param checkRepository the check repository; may be <code>null</code>
     * @param shortUid the short id
     * @param project the project the marker belongs to
     * @return the symbolic check id, or <code>null</code> when it cannot be resolved
     */
    private static String resolveCheckId(ICheckRepository checkRepository, String shortUid, IProject project)
    {
        if (checkRepository == null || shortUid == null || shortUid.isEmpty() || project == null)
        {
            return null;
        }
        try
        {
            CheckUid uid = checkRepository.getUidForShortUid(shortUid, project);
            return uid != null ? uid.getCheckId() : null;
        }
        catch (Exception e)
        {
            return null;
        }
    }

    /**
     * Appends Eclipse problem markers that the EDT pass did not already cover.
     *
     * @param collected the rows so far, appended in place
     * @param projects the projects to scan
     * @param filter the predicate
     * @param collectLimit the most to hold
     */
    private static void collectEclipseMarkers(List<ErrorInfo> collected, IProject[] projects, Filter filter,
        int collectLimit)
    {
        Set<String> seen = new HashSet<>();
        for (ErrorInfo info : collected)
        {
            seen.add(dedupKey(info.objectPresentation, info.message));
        }

        for (IProject project : projects)
        {
            if (collected.size() >= collectLimit)
            {
                return;
            }
            if (project == null || !project.isOpen())
            {
                continue;
            }
            IMarker[] markers;
            try
            {
                markers = project.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_INFINITE);
            }
            catch (CoreException e)
            {
                continue;
            }
            for (IMarker marker : markers)
            {
                if (collected.size() >= collectLimit)
                {
                    return;
                }
                MarkerSeverity mapped = mapEclipseSeverity(
                    marker.getAttribute(IMarker.SEVERITY, IMarker.SEVERITY_INFO));
                String sourceId = marker.getAttribute(IMarker.SOURCE_ID, ""); //$NON-NLS-1$
                String location = marker.getAttribute(IMarker.LOCATION, ""); //$NON-NLS-1$
                String resourcePath = marker.getResource().getFullPath().toString();
                String presentation = eclipsePresentation(location, resourcePath,
                    marker.getAttribute(IMarker.LINE_NUMBER, -1));
                if (!filter.matchesEclipse(mapped, sourceId, presentation))
                {
                    continue;
                }
                String message = marker.getAttribute(IMarker.MESSAGE, ""); //$NON-NLS-1$
                String key = dedupKey(presentation, message);
                if (!seen.add(key))
                {
                    continue;
                }
                boolean hasDocumentation = CheckDocReader.hasCheckDocumentation(sourceId);
                // An Eclipse marker keeps its position in the standard attributes rather than in
                // extra info; -1 is what getAttribute answers when the attribute is absent, which
                // is the same "no position" the EDT path reports.
                collected.add(new ErrorInfo(sourceId, null, hasDocumentation, message, presentation,
                    mapped.name(), marker.getAttribute(IMarker.LINE_NUMBER, -1),
                    marker.getAttribute(IMarker.CHAR_START, -1),
                    marker.getAttribute(IMarker.CHAR_END, -1),
                    // A plain Eclipse problem marker carries no EDT extra info: the map
                    // belongs to the validation model, and these come from under it.
                    null,
                    // The identity keeps the line off the reference: a finding that moved is
                    // the same finding, not one new and one resolved.
                    eclipseIdentityRef(location, resourcePath)));
            }
        }
    }

    /**
     * Maps an Eclipse severity to the closest EDT level.
     *
     * @param eclipseSeverity one of the {@link IMarker} severities
     * @return {@code ERRORS}, {@code MINOR} or {@code TRIVIAL}
     */
    private static MarkerSeverity mapEclipseSeverity(int eclipseSeverity)
    {
        if (eclipseSeverity == IMarker.SEVERITY_ERROR)
        {
            return MarkerSeverity.ERRORS;
        }
        if (eclipseSeverity == IMarker.SEVERITY_WARNING)
        {
            return MarkerSeverity.MINOR;
        }
        return MarkerSeverity.TRIVIAL;
    }

    /**
     * Builds a presentation for an Eclipse marker: its location, else path and line, else path.
     *
     * @param marker the marker
     * @return the presentation
     */
    private static String buildEclipsePresentation(IMarker marker)
    {
        return eclipsePresentation(marker.getAttribute(IMarker.LOCATION, ""), //$NON-NLS-1$
            marker.getResource().getFullPath().toString(), marker.getAttribute(IMarker.LINE_NUMBER, -1));
    }

    /**
     * The place an Eclipse marker is shown at and filtered by: its location when it carries one,
     * else its path with the line it sits on, else the path alone.
     *
     * @param location the marker's location attribute; may be <code>null</code> or empty
     * @param resourcePath the marker's resource path
     * @param line the line the marker sits on, or {@code -1} when it carries none
     * @return the presentation, never <code>null</code>
     */
    static String eclipsePresentation(String location, String resourcePath, int line)
    {
        if (location != null && !location.isEmpty())
        {
            return location;
        }
        if (line >= 0)
        {
            return resourcePath + ":" + line; //$NON-NLS-1$
        }
        return resourcePath;
    }

    /**
     * The identity reference of a plain Eclipse marker: its location when it carries one, else
     * its path alone - never the line.
     * <p>
     * The presentation the report shows names the place precisely, and the line belongs there.
     * The identity is a different question: a finding one line lower is the same finding, and a
     * key that carried the line read every code shift as one new and one resolved finding.
     * </p>
     *
     * @param location the marker's location attribute, or an empty string
     * @param resourcePath the marker's resource path
     * @return the reference, never <code>null</code>
     */
    static String eclipseIdentityRef(String location, String resourcePath)
    {
        if (location != null && !location.isEmpty())
        {
            return location;
        }
        return resourcePath;
    }

    /**
     * Builds the key two markers are considered the same by.
     *
     * @param presentation the object presentation
     * @param message the message
     * @return the dedup key
     */
    private static String dedupKey(String presentation, String message)
    {
        String left = presentation == null ? "" : presentation.toLowerCase(Locale.ROOT); //$NON-NLS-1$
        String right = message == null ? "" : message.toLowerCase(Locale.ROOT); //$NON-NLS-1$
        if (right.length() > DEDUP_MESSAGE_LENGTH)
        {
            right = right.substring(0, DEDUP_MESSAGE_LENGTH);
        }
        return left + "::" + right; //$NON-NLS-1$
    }

    /**
     * @param projectName the project to restrict to, or <code>null</code>/empty for all
     * @return the projects the Eclipse pass scans
     */
    private static IProject[] targetProjects(String projectName)
    {
        if (projectName != null && !projectName.isEmpty())
        {
            return new IProject[] {ResourcesPlugin.getWorkspace().getRoot().getProject(projectName)};
        }
        return ResourcesPlugin.getWorkspace().getRoot().getProjects();
    }

    /**
     * How many markers match the filter, counted up to a ceiling.
     * <p>
     * The ceiling is the point. Without a check-id filter this is a cheap pass over marker
     * metadata, but a check id can only be tested on the mapped row, which means resolving every
     * marker against the check repository - on a large configuration that is tens of thousands of
     * resolutions to produce one number in a banner. So it stops at the same ceiling the summary
     * view already scans, and says it stopped rather than pretending the number is exact.
     * </p>
     *
     * @param markerManager the marker manager
     * @param checkRepository the check repository, needed only when a check id is being matched
     * @param filter the same filter the rows came through
     * @return the count, and whether counting stopped early
     */
    private static MatchCount countMatching(IMarkerManager markerManager,
        ICheckRepository checkRepository, Filter filter, IProject[] projects)
    {
        java.util.stream.Stream<Marker> matching = markerManager.markers().filter(filter::matchesEdt);
        long counted;
        Set<String> edtKeys = new HashSet<>();
        if (filter.hasCheckIdentityFilter())
        {
            counted = matching.map(marker -> toErrorInfo(marker, checkRepository, false))
                .filter(error -> filter.matchesCheckIdentity(error.checkId, error.checkCode))
                .limit(COMPACT_SCAN_CAP + 1L)
                .peek(error -> edtKeys.add(dedupKey(error.objectPresentation, error.message)))
                .count();
        }
        else
        {
            counted = matching.limit(COMPACT_SCAN_CAP + 1L)
                .peek(marker -> {
                    ErrorInfo error = toErrorInfo(marker, checkRepository, false);
                    edtKeys.add(dedupKey(error.objectPresentation, error.message));
                })
                .count();
        }
        // The rows come from two sources and the count used to come from one. A project whose
        // problems are partly Eclipse markers was told it matched fewer than were listed - the
        // header could name a number smaller than the number of rows underneath it, which reads
        // as arithmetic nobody can trust rather than as the cap it was meant to explain.
        counted += countEclipseMatching(projects, filter, edtKeys, COMPACT_SCAN_CAP + 1L - counted);
        return new MatchCount(Math.min(counted, COMPACT_SCAN_CAP), counted > COMPACT_SCAN_CAP);
    }

    /**
     * Counts Eclipse problem markers the EDT pass did not already account for.
     * <p>
     * Deduplicated against the EDT keys exactly as {@code collectEclipseMarkers} deduplicates the
     * rows, so the count and the listing answer the same question. Bounded by what is left of the
     * scan cap: past it the answer is "more than", and counting further would buy nothing.
     * </p>
     *
     * @param projects the projects to scan; may be <code>null</code>.
     * @param filter the predicate.
     * @param edtKeys dedup keys the EDT pass already produced.
     * @param room how many more may be counted before the cap is passed.
     * @return the number of additional matches
     */
    private static long countEclipseMatching(IProject[] projects, Filter filter, Set<String> edtKeys,
        long room)
    {
        if (projects == null || room <= 0)
        {
            return 0;
        }
        Set<String> seen = new HashSet<>(edtKeys);
        long counted = 0;
        for (IProject project : projects)
        {
            if (project == null || !project.isOpen() || counted >= room)
            {
                continue;
            }
            IMarker[] markers;
            try
            {
                markers = project.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_INFINITE);
            }
            catch (CoreException cannotRead)
            {
                // The same silence collectEclipseMarkers keeps: a project that will not answer
                // contributes nothing to either the rows or the count, and the two stay in step.
                continue;
            }
            for (IMarker marker : markers)
            {
                if (counted >= room)
                {
                    break;
                }
                MarkerSeverity mapped = mapEclipseSeverity(
                    marker.getAttribute(IMarker.SEVERITY, IMarker.SEVERITY_INFO));
                String sourceId = marker.getAttribute(IMarker.SOURCE_ID, ""); //$NON-NLS-1$
                String presentation = buildEclipsePresentation(marker);
                if (!filter.matchesEclipse(mapped, sourceId, presentation))
                {
                    continue;
                }
                if (seen.add(dedupKey(presentation, marker.getAttribute(IMarker.MESSAGE, "")))) //$NON-NLS-1$
                {
                    counted++;
                }
            }
        }
        return counted;
    }

    /**
     * A count that knows whether it is the whole answer.
     */
    static final class MatchCount
    {
        final long value;

        final boolean atLeast;

        MatchCount(long value, boolean atLeast)
        {
            this.value = value;
            this.atLeast = atLeast;
        }

        /**
         * Whether the number of matches is known to be above a threshold.
         * <p>
         * A count that stopped at its ceiling knows one thing: the true number is above the ceiling.
         * That answers every threshold up to and including the ceiling, and no threshold above it.
         * Answering {@code true} regardless would claim knowledge it does not have.
         * </p>
         *
         * @param threshold the number to compare against.
         * @return true when the count is certainly greater
         */
        boolean exceeds(long threshold)
        {
            return atLeast ? threshold <= value : value > threshold;
        }

        @Override
        public String toString()
        {
            return atLeast ? "more than " + value : Long.toString(value); //$NON-NLS-1$
        }
    }

    /**
     * Renders the rows as one line per marker.
     *
     * @param errors the rows
     * @param resolvedScope the scope, for the header
     * @param projectName the project filter, for the empty message
     * @param severity the severity argument, for the empty message
     * @param checkId the check filter, for the empty message
     * @param objects the object filter, for the empty message
     * @param limit the limit, for the "limited" note
     * @param extraInfo whether to carry the per-marker extra info column
     * @return the markdown
     */
    private static String formatMarkers(List<ErrorInfo> errors, String resolvedScope, String projectName,
        String severity, String checkId, List<String> objects, int limit, boolean extraInfo)
    {
        if (errors.isEmpty())
        {
            return nothingFoundMessage(resolvedScope, projectName, severity, checkId, objects);
        }

        StringBuilder builder = new StringBuilder("# Configuration Issues\n\n"); //$NON-NLS-1$
        builder.append("**Scope:** ").append(MarkdownContainment.data(scopeOrAll(resolvedScope))) //$NON-NLS-1$
            .append("\n"); //$NON-NLS-1$
        builder.append("**Found:** ").append(errors.size()); //$NON-NLS-1$
        if (errors.size() >= limit)
        {
            builder.append("+ (capped at ").append(limit).append(")"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        builder.append("\n\n"); //$NON-NLS-1$
        builder.append("| Message | Where | Line | Severity | Check | Docs |"); //$NON-NLS-1$
        builder.append(extraInfo ? " Extra |\n" : "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        builder.append("|-------------|----------|------|----------|------------|----------|"); //$NON-NLS-1$
        builder.append(extraInfo ? "-------|\n" : "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        for (ErrorInfo error : errors)
        {
            String displayCheckId =
                error.checkId != null && !error.checkId.isEmpty() ? error.checkId : error.checkCode;
            builder.append("| ").append(MarkdownTableHelper.escapeForTable(error.message)) //$NON-NLS-1$
                .append(" | ").append(MarkdownTableHelper.escapeForTable(error.objectPresentation)) //$NON-NLS-1$
                .append(" | ").append(positionCell(error)) //$NON-NLS-1$
                .append(" | ").append(error.severityNative) //$NON-NLS-1$
                .append(" | `").append(displayCheckId).append("` | ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(error.hasDocumentation ? "true" : "false"); //$NON-NLS-1$ //$NON-NLS-2$
            if (extraInfo)
            {
                builder.append(" | ").append(error.extra == null ? "" //$NON-NLS-1$ //$NON-NLS-2$
                    : MarkdownTableHelper.escapeForTable(error.extra));
            }
            builder.append(" |\n"); //$NON-NLS-1$
        }
        return builder.toString();
    }

    /**
     * The banner in front of a capped listing: how many match what was asked, how many came back,
     * and what to do about the difference.
     * <p>
     * Which advice is worth giving depends on whether the caller has already narrowed. Telling
     * somebody who passed a check id to pass a check id is how this message used to read, and it
     * made a working call look like a refusal.
     * </p>
     *
     * @param total how many markers match the filter
     * @param returned how many this answer carries
     * @param narrowed whether the caller already restricted the question
     * @return a markdown block ending in a blank line, ready to prefix the listing
     */
    static String capNotice(MatchCount total, int returned, boolean narrowed)
    {
        StringBuilder notice = new StringBuilder("# More Matches Than Fit\n\n"); //$NON-NLS-1$
        notice.append("**Matching this request:** ").append(total) //$NON-NLS-1$
            .append("\n**Returned below:** ").append(returned).append(" (capped)\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        notice.append("For the whole picture ask for a summary instead: `compact=true` groups every " //$NON-NLS-1$
            + "marker by check id, and it scans up to ").append(COMPACT_SCAN_CAP) //$NON-NLS-1$
            .append(" markers regardless of `limit` - so those counts are exact for a project up to " //$NON-NLS-1$
                + "that size."); //$NON-NLS-1$
        notice.append(narrowed
            ? " This request is already filtered, so the rest is more of the same: raise `limit` to " //$NON-NLS-1$
                + "see further, or narrow again." //$NON-NLS-1$
            : " To narrow instead, pass `objects=[...]`, `checkId=...`, or `scope=session` for this " //$NON-NLS-1$
                + "session's changes only."); //$NON-NLS-1$
        return notice.append("\n\n").toString(); //$NON-NLS-1$
    }

    /**
     * Renders the rows as per-check and per-location counts.
     *
     * @param errors the rows
     * @param resolvedScope the scope, for the header
     * @param projectName the project filter, for the header
     * @param severity the severity argument, for the empty message
     * @param checkId the check filter, for the empty message
     * @param objects the object filter, for the empty message
     * @param scanCap the collection cap, for the "cap reached" note
     * @return the markdown
     */
    private static String formatCompact(List<ErrorInfo> errors, String resolvedScope, String projectName,
        String severity, String checkId, List<String> objects, int scanCap)
    {
        if (errors.isEmpty())
        {
            // The filters have to travel with the empty answer. Dropping them here told a
            // caller who had passed severity=ALL that the default ERROR filter was in
            // force and advised passing ALL - an empty answer lying about why it is empty,
            // which is the very fault this message exists to cure.
            return formatMarkers(errors, resolvedScope, projectName, severity, checkId, objects, 0, false);
        }

        Map<String, Integer> checkCounts = new HashMap<>();
        Map<String, String> checkExamples = new HashMap<>();
        Map<String, Integer> locationCounts = new HashMap<>();
        for (ErrorInfo error : errors)
        {
            String check = checkKey(error);
            checkCounts.merge(check, 1, Integer::sum);
            checkExamples.putIfAbsent(check, error.message);
            String location = error.objectPresentation != null && !error.objectPresentation.isEmpty()
                ? error.objectPresentation : "(unlocated)"; //$NON-NLS-1$
            locationCounts.merge(location, 1, Integer::sum);
        }

        StringBuilder builder = new StringBuilder("# Configuration Issues (compact)\n\n"); //$NON-NLS-1$
        builder.append("**Scope:** ").append(MarkdownContainment.data(scopeOrAll(resolvedScope))) //$NON-NLS-1$
            .append("\n"); //$NON-NLS-1$
        if (projectName != null && !projectName.isEmpty())
        {
            builder.append("**In project:** ").append(MarkdownContainment.data(projectName)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        builder.append("**Total markers:** ").append(errors.size()); //$NON-NLS-1$
        if (errors.size() >= scanCap)
        {
            builder.append("+ (hit the aggregation cap of ").append(scanCap) //$NON-NLS-1$
                .append("; counts below are a lower bound)"); //$NON-NLS-1$
        }
        builder.append("\n\n"); //$NON-NLS-1$

        builder.append("**Grouped by check (").append(checkCounts.size()).append("):**\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        builder.append("| Check | Count | Sample |\n"); //$NON-NLS-1$
        builder.append("|-------|-------|---------|\n"); //$NON-NLS-1$
        List<Map.Entry<String, Integer>> checkList = new ArrayList<>(checkCounts.entrySet());
        checkList.sort((left, right) -> Integer.compare(right.getValue(), left.getValue()));
        for (Map.Entry<String, Integer> entry : checkList)
        {
            builder.append("| `").append(MarkdownTableHelper.escapeForTable(entry.getKey())).append("` | ").append(entry.getValue()) //$NON-NLS-1$ //$NON-NLS-2$
                .append(" | ").append(MarkdownTableHelper.escapeForTable(truncate(checkExamples.get(entry.getKey())))) //$NON-NLS-1$
                .append(" |\n"); //$NON-NLS-1$
        }
        builder.append("\n"); //$NON-NLS-1$

        int locationCount = locationCounts.size();
        builder.append("**Busiest ").append(Math.min(TOP_LOCATIONS, locationCount)).append(" of ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(locationCount).append(" locations:**\n\n"); //$NON-NLS-1$
        builder.append("| Where | Count |\n"); //$NON-NLS-1$
        builder.append("|----------|-------|\n"); //$NON-NLS-1$
        List<Map.Entry<String, Integer>> locationList = new ArrayList<>(locationCounts.entrySet());
        locationList.sort((left, right) -> Integer.compare(right.getValue(), left.getValue()));
        int shown = Math.min(TOP_LOCATIONS, locationList.size());
        for (int i = 0; i < shown; i++)
        {
            Map.Entry<String, Integer> entry = locationList.get(i);
            builder.append("| ").append(MarkdownTableHelper.escapeForTable(entry.getKey())).append(" | ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(entry.getValue()).append(" |\n"); //$NON-NLS-1$
        }
        builder.append("\n_compact mode shows grouped counts only. Drop compact, or pass checkId / " //$NON-NLS-1$
            + "objects, to see individual markers._\n"); //$NON-NLS-1$
        return builder.toString();
    }

    /**
     * The aggregation key of a row: its symbolic id, then its short code, then a placeholder.
     *
     * @param error the row
     * @return the key
     */
    private static String checkKey(ErrorInfo error)
    {
        if (error.checkId != null && !error.checkId.isEmpty())
        {
            return error.checkId;
        }
        if (error.checkCode != null && !error.checkCode.isEmpty())
        {
            return error.checkCode;
        }
        return "(unidentified check)"; //$NON-NLS-1$
    }

    /**
     * @param resolvedScope the scope
     * @return the scope, or {@code all} when it is empty
     */
    private static String scopeOrAll(String resolvedScope)
    {
        return resolvedScope == null || resolvedScope.isEmpty() ? "all" : resolvedScope; //$NON-NLS-1$
    }

    /**
     * Flattens a message to one line and caps its length.
     *
     * @param text the message
     * @return the flattened, capped text, never <code>null</code>
     */
    private static String truncate(String text)
    {
        if (text == null)
        {
            return ""; //$NON-NLS-1$
        }
        String flattened = text.replace("\n", " ").replace("\r", " "); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        if (flattened.length() > EXAMPLE_LENGTH)
        {
            return flattened.substring(0, EXAMPLE_LENGTH) + "..."; //$NON-NLS-1$
        }
        return flattened;
    }

    /** One problem, flattened to what the report shows. */
    static final class ErrorInfo
    {
        private final String checkCode;

        private final String checkId;

        private final boolean hasDocumentation;

        private final String message;

        private final String objectPresentation;

        /**
         * The presentation the finding is identified by. The object presentation for a model
         * marker; for a plain Eclipse marker its location or path with the line taken off - the
         * line moves with the code, and a finding that moved must not read as one new and one
         * resolved.
         */
        private final String objectKey;

        private final String severityNative;

        /**
         * The line the finding sits on, or {@code -1} when it has none.
         * <p>
         * Not every finding has one: a check that fires on an object as a whole has nothing to
         * point at inside a module. Absent is reported as an empty cell rather than as line zero,
         * because a caller reconciling its own findings against ours would otherwise read the
         * zero as a real position and go looking at the top of the file.
         * </p>
         */
        private final int line;

        /** Character offset of the finding, or {@code -1}. */
        private final int charStart;

        /** Character offset just past the finding, or {@code -1}. */
        private final int charEnd;

        /**
         * What the check attached to the marker beyond its position, already rendered,
         * or {@code null} - which is both "the caller did not ask" and "there was
         * nothing". The two need not be told apart: neither puts anything in the row.
         */
        private final String extra;

        ErrorInfo(String checkCode, String checkId, boolean hasDocumentation, String message,
            String objectPresentation, String severityNative)
        {
            this(checkCode, checkId, hasDocumentation, message, objectPresentation, severityNative,
                -1, -1, -1, null);
        }

        ErrorInfo(String checkCode, String checkId, boolean hasDocumentation, String message,
            String objectPresentation, String severityNative, int line, int charStart, int charEnd,
            String extra)
        {
            this(checkCode, checkId, hasDocumentation, message, objectPresentation, severityNative,
                line, charStart, charEnd, extra, objectPresentation);
        }

        ErrorInfo(String checkCode, String checkId, boolean hasDocumentation, String message,
            String objectPresentation, String severityNative, int line, int charStart, int charEnd,
            String extra, String objectKey)
        {
            this.extra = extra;
            this.checkCode = checkCode;
            this.checkId = checkId;
            this.hasDocumentation = hasDocumentation;
            this.message = message;
            this.objectPresentation = objectPresentation;
            this.objectKey = objectKey;
            this.severityNative = severityNative;
            this.line = line;
            this.charStart = charStart;
            this.charEnd = charEnd;
        }
    }

    /** The marker predicate, holding every filter the two channels share. */
    static final class Filter
    {
        private final String projectName;

        private final Set<MarkerSeverity> severityFilter;

        private final String checkId;

        private final Set<String> objectFqns;

        private final Set<String> sessionFqns;

        private final boolean sessionScope;

        private final String fileFilter;

        Filter(String projectName, Set<MarkerSeverity> severityFilter, String checkId,
            Set<String> objectFqns, Set<String> sessionFqns, boolean sessionScope, String fileFilter)
        {
            this.projectName = projectName;
            this.severityFilter = severityFilter;
            this.checkId = checkId;
            this.objectFqns = objectFqns;
            this.sessionFqns = sessionFqns;
            this.sessionScope = sessionScope;
            this.fileFilter = fileFilter;
        }

        /**
         * Whether a check id has to be matched on the mapped row.
         *
         * @return true when counting cannot skip the mapping step
         */
        boolean hasCheckIdentityFilter()
        {
            return checkId != null && !checkId.isEmpty();
        }

        /**
         * Whether the caller restricted the question beyond naming a project.
         * <p>
         * The project name does not count: it says where to look, not what to look for.
         * </p>
         *
         * @return true when a check, an object, a file or the session scope is in force
         */
        boolean isNarrowed()
        {
            return hasCheckIdentityFilter() || sessionScope || (fileFilter != null && !fileFilter.isEmpty())
                || (objectFqns != null && !objectFqns.isEmpty());
        }

        boolean matchesEdt(Marker marker)
        {
            IProject project = marker.getProject();
            if (project == null)
            {
                return false;
            }
            if (projectName != null && !projectName.isEmpty() && !project.getName().equals(projectName))
            {
                return false;
            }
            if (severityFilter != null)
            {
                MarkerSeverity severity = marker.getSeverity();
                if (severity == null || !severityFilter.contains(severity))
                {
                    return false;
                }
            }
            return matchesPresentation(presentationOf(marker));
        }

        boolean matchesEclipse(MarkerSeverity mapped, String sourceId, String presentation)
        {
            if (severityFilter != null && !severityFilter.contains(mapped))
            {
                return false;
            }
            if (!matchesCheckIdentity(null, sourceId))
            {
                return false;
            }
            return matchesPresentation(presentation);
        }

        /**
         * Applies the {@code checkId} filter to a row's check identity.
         * <p>
         * An EDT marker carries a short opaque uid; the symbolic id the report
         * prints ({@code common-module-type}) is resolved from it separately.
         * Matching only the uid made the filter reject every marker the grouped
         * view had just listed by symbolic id, so both spellings are accepted -
         * whichever the caller copied out of a previous report.
         *
         * @param symbolicId the resolved symbolic check id; may be <code>null</code>
         * @param shortCode the marker's own check code; may be <code>null</code>
         * @return <code>true</code> when the row survives the filter
         */
        boolean matchesCheckIdentity(String symbolicId, String shortCode)
        {
            if (checkId == null || checkId.isEmpty())
            {
                return true;
            }
            String needle = checkId.toLowerCase(Locale.ROOT);
            return contains(symbolicId, needle) || contains(shortCode, needle);
        }

        private static boolean contains(String candidate, String lowercaseNeedle)
        {
            return candidate != null && candidate.toLowerCase(Locale.ROOT).contains(lowercaseNeedle);
        }

        private boolean matchesPresentation(String presentation)
        {
            String presLower = presentation == null ? "" : presentation.toLowerCase(Locale.ROOT); //$NON-NLS-1$
            if (!objectFqns.isEmpty() && !containsAnySegment(presLower, objectFqns))
            {
                return false;
            }
            if (sessionScope && !containsAnySegment(presLower, sessionFqns))
            {
                return false;
            }
            if (fileFilter != null && !fileFilter.isEmpty()
                && !presLower.contains(fileFilter.toLowerCase(Locale.ROOT)))
            {
                return false;
            }
            return true;
        }

        /**
         * Whether the presentation names any of the FQNs, whole segments only.
         * <p>
         * A substring match keeps {@code "Catalog.ProductsExtra"} for a request about
         * {@code "Catalog.Products"}, so the markers of an object nobody asked about arrive as the
         * markers of the one asked about. {@code fileFilter} stays a documented substring filter;
         * the object and session sets are FQNs and match on segment boundaries.
         * </p>
         *
         * @param haystack the lowercased presentation
         * @param needles the lowercased FQN variants
         * @return <code>true</code> when any FQN stands in the presentation on segment boundaries
         */
        private static boolean containsAnySegment(String haystack, Set<String> needles)
        {
            for (String needle : needles)
            {
                if (FileMarkers.matchesAtSegmentBoundary(haystack, needle))
                {
                    return true;
                }
            }
            return false;
        }
    }
}
