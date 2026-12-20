/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IResourceDelta;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;

import com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2.IInfobaseSynchronizationStateManager;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.wiring.ServiceAccess;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.ApplicationUpdateType;
import com.e1c.g5.dt.applications.ExecutionContext;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.e1c.g5.dt.applications.infobases.IInfobaseApplication;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.support.TimeoutArgs;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.ApplicationUpdater;
import ru.aiedt.mcp.server.support.BmCommonModuleGuards;
import ru.aiedt.mcp.server.support.BmInfobaseExtensionHelper;
import ru.aiedt.mcp.server.support.DebugSessionBook;
import ru.aiedt.mcp.server.support.BranchInfobaseBook;
import ru.aiedt.mcp.server.support.DataLossPlan;
import ru.aiedt.mcp.server.support.DumpInfoProbe;
import ru.aiedt.mcp.server.support.DumpInfoRebuilder;
import ru.aiedt.mcp.server.support.ErrorTags;
import ru.aiedt.mcp.server.support.GitBranch;
import ru.aiedt.mcp.server.support.InfobaseHolders;
import ru.aiedt.mcp.server.support.InfobaseIdentity;
import ru.aiedt.mcp.server.support.InfobaseOutsideChange;
import ru.aiedt.mcp.server.support.LaunchConfigAccess;
import ru.aiedt.mcp.server.support.MonopolyLock;
import ru.aiedt.mcp.server.support.PendingWorkRegistry;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.ProjectStateGuard;
import ru.aiedt.mcp.server.support.TextSuggest;

/**
 * Pushes a project's configuration into its infobase - a full reload or just the changes - through
 * EDT's application manager.
 * <p>
 * The update can outlast an HTTP handler, so a slow one is handed to a worker and the caller gets a
 * runKey to poll with; a fast one returns in place. Targeting is by launch configuration name
 * (preferred, as it pins the project and application together) or by an explicit project +
 * application id pair. A {@code dryRun} call is a probe rather than a run: answered in place, it
 * reads only what cannot synchronize with the infobase and starts nothing.
 * </p>
 */
public class DatabaseUpdater implements IMcpTool
{
    public static final String NAME = "update_database"; //$NON-NLS-1$

    /**
     * The kind this tool stamps its pending entries with.
     * <p>
     * The UPDATE registry also carries pending {@code edit_metadata} calls (stamped
     * {@code edit_metadata}). A status read that cannot tell them apart would name a metadata
     * write as an update, and a key handed back would resume work the caller never started.
     * </p>
     */
    public static final String WORK_KIND = "update_database"; //$NON-NLS-1$

    private static final int MIN_TIMEOUT_SECONDS = 5;
    private static final int MAX_TIMEOUT_SECONDS = 120;
    private static final int DEFAULT_TIMEOUT_SECONDS = 30;

    /** Cap on how deep a cause-chain we walk to find the actionable root. */
    private static final int CAUSE_CHAIN_DEPTH = 20;
    /** How long to wait (per launch) for a freed client to actually die before the update runs. */
    private static final long FREE_CLIENT_WAIT_MS = 10_000L;
    private static final long FREE_CLIENT_POLL_MS = 200L;

    /**
     * How long to keep the infobase claimed while EDT finishes an update it reported as still
     * running.
     * <p>
     * Ten minutes: long enough for a restructure on a real configuration, short enough that a
     * claim never outlives the answer by a working day. Past it the claim is released and the
     * answer says so - a claim nobody can account for is worse than a race the caller was warned
     * about.
     * </p>
     */
    private static final long BEING_UPDATED_WAIT_MS = 600_000L;

    /** How often to ask whether the update has finished. */
    private static final long BEING_UPDATED_POLL_MS = 1_000L;

    /**
     * How long the dump-info-only Designer run is waited for when an incremental update was asked
     * to compare the infobase's own dump with the stored copy. The same budget a rebuild gives
     * each Designer run: the read is that run, and a shorter one would abandon a base the rebuild
     * would have waited for.
     */
    private static final long CONTENT_VERIFY_TIMEOUT_MS = 600_000L;

    /** The step an answer names when the stored copy has to be rewritten from the infobase. */
    static final String REBUILD_COPY_STEP =
        "infobase_admin operation=sync_control syncOperation=rebuild_dump_info confirm=true"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    /**
     * Polls an update this tool started.
     *
     * @param domain the registry domain the key was found in
     * @param operation unused; a direct call names none, and the facade declares its own poll
     * @return {@code update_database} when the key is in the update registry, or {@code null}
     */
    @Override
    public String resumes(String domain, String operation)
    {
        return PendingWorkRegistry.UPDATE.domain().equals(domain) ? NAME : null;
    }

    @Override
    public String getDescription()
    {
        return "Back-compat alias of `infobase_admin` `operation=update_database`; prefer the facade for new prompts. " //$NON-NLS-1$
            + "Push the current configuration into an application's infobase. " //$NON-NLS-1$
            + "Point it at the target either with launchConfigurationName (preferred; " //$NON-NLS-1$
            + "see list_configurations) or with projectName alone, optionally naming an applicationId. " //$NON-NLS-1$
            + "For an extension project - which has no infobase of its own - the infobase of the " //$NON-NLS-1$
            + "configuration it extends is updated through the base project, which is what carries the " //$NON-NLS-1$
            + "extension's code into it. That ordinary update is NOT extension-only: EDT's orchestration " //$NON-NLS-1$
            + "applies the base configuration from the base project's model and then updates every " //$NON-NLS-1$
            + "extension project depending on it in this workspace, and the answer names that scope in " //$NON-NLS-1$
            + "scopeWarning. extensionOnly=true requests an update of only the named extension: this " //$NON-NLS-1$
            + "build refuses that request before anything is started, because no confirmed extension-only " //$NON-NLS-1$
            + "path in EDT's orchestration exists. " //$NON-NLS-1$
            + "Handles both a full update (complete reload) and an incremental update (changes only). " //$NON-NLS-1$
            + "Before the update starts, protectData (default on) compares the infobase's synchronization " //$NON-NLS-1$
            + "baseline with the model: a data-carrying entity the base holds and the model does not " //$NON-NLS-1$
            + "stops the call before anything is started, with the addresses in dataLossTables and " //$NON-NLS-1$
            + "status=confirmationRequired; resend with acceptDataLoss=true to carry it through. " //$NON-NLS-1$
            + "An incremental update is also refused when the stored ConfigDumpInfo.xml was written " //$NON-NLS-1$
            + "for another infobase than the one this application now points at: the update would be " //$NON-NLS-1$
            + "decided about the wrong base, and the answer names both bases in recordedInfobase and " //$NON-NLS-1$
            + "currentInfobase, with fullUpdate=true as the way past it. A load through " //$NON-NLS-1$
            + "restore_database_snapshot marks that copy, and an incremental update is then refused " //$NON-NLS-1$
            + "with infobaseChanged until the copy is rebuilt or fullUpdate=true is passed. " //$NON-NLS-1$
            + "verifyInfobaseContent (default off) reads the infobase's own dump before an incremental " //$NON-NLS-1$
            + "update and refuses the same way when it does not match the stored copy; a dry run and a " //$NON-NLS-1$
            + "full update do not read it and say so. The answer of an update that " //$NON-NLS-1$
            + "went through says what the file held and which base it is about in infobaseChangeCheck. " //$NON-NLS-1$
            + "Before the update starts, the project is scanned by AI-EDT's own static pre-export scan " //$NON-NLS-1$
            + "(the validate_for_export checks) and a finding stops the call - these are our findings, " //$NON-NLS-1$
            + "not a verdict of the platform. A finding your task did not cause is not yours to fix: " //$NON-NLS-1$
            + "name its check id in bypassedCheckIds, which lets through only the ids named and lists " //$NON-NLS-1$
            + "them in the answer; report those findings to the owner. skipValidation=true skips the " //$NON-NLS-1$
            + "whole scan and stays the last resort. " //$NON-NLS-1$
            + "A slow full / restructure run replies with a Pending status and a runKey instead of blocking - " //$NON-NLS-1$
            + "call this tool again passing that runKey to keep waiting (cancel=true plus the runKey stops tracking)."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("launchConfigurationName", //$NON-NLS-1$
                "Exact name of an existing EDT runtime-client launch configuration (preferred - obtain it via list_configurations)") //$NON-NLS-1$
            .stringProperty("projectName", "Name of the EDT project (required when launchConfigurationName is not supplied)") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("applicationId", //$NON-NLS-1$
                "Application identifier from get_applications. Optional: omitted, the project's default " //$NON-NLS-1$
                    + "application is used, and for an extension project - which has no infobase of its own - " //$NON-NLS-1$
                    + "the default of the configuration it extends. The response says which was updated.") //$NON-NLS-1$
            .booleanProperty("dryRun", //$NON-NLS-1$
                "Answer what an update would face and start nothing: the update state the " //$NON-NLS-1$
                    + "environment holds, whether an update is needed, and - unless refreshWorkspace " //$NON-NLS-1$
                    + "is off - what that refresh picked up. Readiness and the export validation an " //$NON-NLS-1$
                    + "update runs first are NOT checked and are reported as notCheckedInDryRun: " //$NON-NLS-1$
                    + "readiness reaches the infobase synchronization cycle through a thick client and " //$NON-NLS-1$
                    + "does not return while a thick-client session holds the infobase; the export " //$NON-NLS-1$
                    + "validation walks the whole project - diagnostics operation=validate_for_export " //$NON-NLS-1$
                    + "answers it. No run is recorded, no runKey is issued, and no infobase is " //$NON-NLS-1$
                    + "claimed.") //$NON-NLS-1$
            .booleanProperty("fullUpdate", "true triggers a full reload; false runs an incremental update instead (default: false)") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("extensionOnly", //$NON-NLS-1$
                "Request an update of ONLY this extension project's extension in the infobase, leaving " //$NON-NLS-1$
                    + "the base configuration and other extensions unchanged. Only valid for an extension " //$NON-NLS-1$
                    + "project. This build refuses the request before anything is started: no confirmed " //$NON-NLS-1$
                    + "extension-only path in EDT's orchestration exists. Omit it for the ordinary " //$NON-NLS-1$
                    + "update, which goes through the base project and names the base configuration " //$NON-NLS-1$
                    + "and every extension project depending on it in this workspace in scopeWarning.") //$NON-NLS-1$
            .booleanProperty("verifyInfobaseContent", //$NON-NLS-1$
                "Before an incremental update, read the infobase's own ConfigDumpInfo and refuse when it does not match the stored copy (default: false).") //$NON-NLS-1$
            .booleanProperty("autoRestructure", "Apply infobase restructuring automatically when it is required (default: true)") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("protectData", //$NON-NLS-1$
                "Stop the update before it starts when it would delete data (default: true). The " //$NON-NLS-1$
                    + "deletion is computed from the infobase's synchronization baseline - the " //$NON-NLS-1$
                    + "ConfigDumpInfo.xml of its last synchronization, one record per entity the " //$NON-NLS-1$
                    + "base holds, matched by uuid against the model. A data-carrying entity the " //$NON-NLS-1$
                    + "base holds and the model does not (a catalog, document, register, constant or " //$NON-NLS-1$
                    + "common attribute, and under them an attribute, tabular section, dimension, " //$NON-NLS-1$
                    + "resource or accounting flag) means the restructure would drop its table. The " //$NON-NLS-1$
                    + "answer carries dataLossTables with those addresses, dataLossCheck saying what " //$NON-NLS-1$
                    + "was compared, and status=confirmationRequired; nothing is started - no " //$NON-NLS-1$
                    + "update, no claim on the infobase, no client stopped. A rename keeps the uuid " //$NON-NLS-1$
                    + "and is not a deletion. A base with no baseline file, or a model that cannot " //$NON-NLS-1$
                    + "be read whole, is not compared and says so in dataLossCheck instead of " //$NON-NLS-1$
                    + "refusing. Off, nothing is compared and the platform restructures silently, " //$NON-NLS-1$
                    + "which the answer says.") //$NON-NLS-1$
            .booleanProperty("acceptDataLoss", //$NON-NLS-1$
                "Go ahead with a data deletion protectData found (default: false). Without it " //$NON-NLS-1$
                    + "such an update is refused before it starts, and resending the same call " //$NON-NLS-1$
                    + "with acceptDataLoss=true is what carries it through; the answer then names " //$NON-NLS-1$
                    + "what it accepted. Only the deletion this comparison found is ever accepted, " //$NON-NLS-1$
                    + "and only for that call.") //$NON-NLS-1$
            .stringArrayProperty("bypassedCheckIds", //$NON-NLS-1$
                "Check ids from validate_for_export findings that this call knowingly lets through. " //$NON-NLS-1$
                    + "Only the named ids are bypassed; every other finding still stops the update. " //$NON-NLS-1$
                    + "An id the scan does not know is refused before anything is scanned, so a " //$NON-NLS-1$
                    + "caller never believes it bypassed something that was not there. A finding " //$NON-NLS-1$
                    + "your own task did not cause is not yours to fix: name its check id here, and " //$NON-NLS-1$
                    + "the answer lists every finding that was let through in bypassedFindings so " //$NON-NLS-1$
                    + "you can report them to the owner.") //$NON-NLS-1$
            .booleanProperty("skipValidation", //$NON-NLS-1$
                "Skip the pre-update static scan of the whole project (default: false). This is the " //$NON-NLS-1$
                    + "last resort: it skips every check and reports nothing. bypassedCheckIds is " //$NON-NLS-1$
                    + "the narrow way - it lets through only the check ids named there, still refuses " //$NON-NLS-1$
                    + "every other finding, and lists what it bypassed in the answer.") //$NON-NLS-1$
            .booleanProperty("ignoreBranchBinding", "Update even when the branch this project is " //$NON-NLS-1$ //$NON-NLS-2$
                + "on is bound to a different application (see branch_infobase). Off by default: " //$NON-NLS-1$
                + "the binding exists to stop an update restructuring the wrong infobase after a " //$NON-NLS-1$
                + "branch switch, which cannot be undone.") //$NON-NLS-1$
            .booleanProperty("ignoreDumpInfoFormat", "Update even when the stored " //$NON-NLS-1$ //$NON-NLS-2$
                + "ConfigDumpInfo.xml carries a format other than the one recorded for this " //$NON-NLS-1$
                + "infobase by its own Designer (the answer names both formats when it stops you). " //$NON-NLS-1$
                + "Off by default: a file of a foreign format makes the platform answer FullDump " //$NON-NLS-1$
                + "and the update silently becomes a full configuration load. A base with no " //$NON-NLS-1$
                + "recorded format is not compared at all. The way to actually fix the file is " //$NON-NLS-1$
                + "infobase_admin operation=sync_control syncOperation=rebuild_dump_info.") //$NON-NLS-1$
            .booleanProperty("autoFreeClients", "Opt-in: before running the update, stop this project's own " //$NON-NLS-1$ //$NON-NLS-2$
                + "EDT-launched runtime-client sessions for this infobase, so an active client cannot keep " //$NON-NLS-1$
                + "the infobase locked and block the update. Only runtime-client launches that match both this project " //$NON-NLS-1$
                + "and this applicationId get stopped; clients from other projects, Attach sessions, and unrelated " //$NON-NLS-1$
                + "processes are left alone. Defaults to false.") //$NON-NLS-1$
            .stringProperty("timeoutSeconds", //$NON-NLS-1$
                "Soft wait limit in seconds (5-120, default 30). When the update has not finished within this " //$NON-NLS-1$
                    + "window, the call replies with status Pending plus a runKey - invoke this tool again with that " //$NON-NLS-1$
                    + "same runKey to continue waiting. Fast / incremental updates come back synchronously.") //$NON-NLS-1$
            .stringProperty("runKey", //$NON-NLS-1$
                "Resumes a Pending update that was already issued, using its runKey instead of kicking off a new run " //$NON-NLS-1$
                    + "(identical params also reproduce the same runKey). How long this call waits before " //$NON-NLS-1$
                    + "answering Pending again is timeoutSeconds, accepted as waitSeconds too. " //$NON-NLS-1$
                    + "All other params are ignored once " //$NON-NLS-1$
                    + "runKey is supplied. A fresh call without runKey always executes again - it never returns a stale " //$NON-NLS-1$
                    + "cached result.") //$NON-NLS-1$
            .booleanProperty("cancel", //$NON-NLS-1$
                "Detach and stop tracking. With runKey it stops that one update; with projectName and no runKey it stops " //$NON-NLS-1$
                    + "every update still running for that project - the exit for a caller whose failed call never " //$NON-NLS-1$
                    + "returned a runKey. BEST-EFFORT only: it makes the server stop waiting on and caching the result, " //$NON-NLS-1$
                    + "but does NOT abort an update already in progress (it can keep running, still commit, and it holds " //$NON-NLS-1$
                    + "the infobase until it returns). A finished result nobody has collected is left in place.") //$NON-NLS-1$
            .booleanProperty("statusOnly", //$NON-NLS-1$
                "Read what updates are being tracked and start nothing: runKeys, state " //$NON-NLS-1$
                    + "(running / finished-with-result-waiting), elapsed time, progress. " //$NON-NLS-1$
                    + "projectName filters by project. Any other run-shaping parameter beside " //$NON-NLS-1$
                    + "runKey or cancel is refused, not ignored. A finished result is NOT " //$NON-NLS-1$
                    + "consumed by this read - its receiver collects it with the runKey.") //$NON-NLS-1$
            .booleanProperty("refreshWorkspace", //$NON-NLS-1$
                "Refresh the project (and its parent's, for an extension) from disk before the " //$NON-NLS-1$
                    + "update state is read and the update runs (default: true). Files written outside " //$NON-NLS-1$
                    + "this server - a file tool, git checkout, a pull - are otherwise invisible to " //$NON-NLS-1$
                    + "the model, and the update decision would be made against what the disk held " //$NON-NLS-1$
                    + "before them, answering Done or UPDATED over an update that never carried them. " //$NON-NLS-1$
                    + "The answer reports workspaceRefresh.changedResources: how many resources " //$NON-NLS-1$
                    + "the re-read actually changed (added, removed, replaced or content-changed); " //$NON-NLS-1$
                    + "0 means the model already matched the disk. Pass false only " //$NON-NLS-1$
                    + "when every change went through this server.") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    /**
     * The exit for a caller that has no runKey, because the call that failed never returned one.
     * <p>
     * This stops TRACKING. It does not free the infobase and must not claim to: the platform call
     * keeps running and only its own return releases the lock. Those are two different things, and
     * conflating them is what would let a second updater into a database the first is still
     * writing to.
     * </p>
     * <p>
     * When runs were stopped tracking and the workspace still resolves the extension's base, the
     * answer carries the scope those runs were going through: this is the exit for a caller whose
     * first answer, the one that named it, never arrived.
     * </p>
     *
     * @param projectName the project whose runs should stop being tracked.
     * @return the JSON answer
     */
    private String stopTrackingByProject(String projectName)
    {
        if (projectName == null || projectName.isEmpty())
        {
            return ToolResult.error("cancel without runKey needs projectName - it is what " //$NON-NLS-1$
                + "addresses the run when the call that failed never returned a runKey.").toJson(); //$NON-NLS-1$
        }
        int stopped = PendingWorkRegistry.UPDATE.stopTrackingFor(projectName);
        // What this instance holds is keyed by infobase; the runs stopped here are keyed by
        // project, and nothing ties the two. Reporting whatever came first would tell a caller
        // cancelling project A that it still holds an operation belonging to project B, so this
        // answer names no holding at all. MonopolyLock.outstandingHere() reports them properly.
        ToolResult result = ToolResult.success()
            .put("operation", NAME) //$NON-NLS-1$
            .put("projectName", projectName) //$NON-NLS-1$
            .put("stoppedTracking", stopped) //$NON-NLS-1$
            .put("note", stopped > 0 //$NON-NLS-1$
                ? "Stopped tracking " + stopped + " update(s). The work itself is NOT stopped: a " //$NON-NLS-1$ //$NON-NLS-2$
                    + "platform update keeps running and can still commit, and it holds the " //$NON-NLS-1$
                    + "infobase until it returns." //$NON-NLS-1$
                : "Nothing was being tracked for this project. A finished result nobody has " //$NON-NLS-1$
                    + "collected is deliberately left in place - ask for it with its runKey."); //$NON-NLS-1$
        if (stopped == 0)
        {
            return result.toJson();
        }
        // Cancelling by project is the exit for a caller whose first answer never arrived, so the
        // scope that answer carried is said again here. Only what the workspace still resolves:
        // the base of an extension whose update was being tracked.
        return withUpdateScope(result.toJson(), projectName, baseOfTracked(projectName));
    }

    /** The parameters a status read accepts beside itself and the timeout of the poll it is not. */
    private static final java.util.Set<String> STATUS_ONLY_COMPANIONS =
        java.util.Set.of("statusOnly", "projectName", "runKey", "cancel", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "timeoutSeconds", "timeoutMs", "waitSeconds", "timeout"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /**
     * The parameter names a facade hands down for its own routing. They belong to the facade, not
     * to the call: a status read that rejected them would refuse every call that arrives through
     * infobase_admin, which always carries them.
     */
    private static final java.util.Set<String> ROUTING_PARAMETER_NAMES =
        java.util.Set.of("operation"); //$NON-NLS-1$

    /**
     * Answers with what is being tracked, launching nothing.
     * <p>
     * Measured on the stand 15.09: a caller that asked "is an update still going" started a second
     * update to find out. The answer must cost no work of its own, and the registry this tool
     * shares with {@code edit_metadata} must not lend it a metadata write to report: entries carry
     * a kind for exactly that question.
     * </p>
     * <p>
     * Completed-but-not-collected entries are part of the answer - the registry holds them until
     * their receiver collects or TTL evicts them, and "finished, result waiting" is a state a
     * caller has to know, not an absence to hide.
     * </p>
     * <p>
     * The row of a tracked extension update carries the scope fields the Pending answer carried,
     * when the workspace still resolves the extension's base: a caller asking by project may
     * never have seen that answer. A configuration project adds none.
     * </p>
     *
     * @param params the call, which may carry projectName to filter by.
     * @return the JSON answer
     */
    private String readStatus(Map<String, String> params)
    {
        for (String key : params.keySet())
        {
            if (!STATUS_ONLY_COMPANIONS.contains(key) && !ROUTING_PARAMETER_NAMES.contains(key))
            {
                return ToolResult.error("statusOnly reads state and starts nothing; '" + key //$NON-NLS-1$ //$NON-NLS-2$
                    + "' shapes a run that is not started. Drop it, or drop statusOnly.").toJson();
            }
        }
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        PendingWorkRegistry registry = PendingWorkRegistry.UPDATE;
        registry.pruneExpired();
        java.util.List<PendingWorkRegistry.PendingEntry> tracked = registry.trackedOf(WORK_KIND);
        List<JsonObject> updates = new ArrayList<>();
        for (PendingWorkRegistry.PendingEntry entry : tracked)
        {
            if (projectName != null && !projectName.isEmpty()
                && (entry.subject == null || !projectName.equals(entry.subject)))
            {
                continue;
            }
            JsonObject row = new JsonObject();
            row.addProperty("runKey", entry.runKey); //$NON-NLS-1$
            row.addProperty("subject", entry.subject); //$NON-NLS-1$
            row.addProperty("state", entry.isDone() ? "finished" : "running"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            row.addProperty("elapsedMs", entry.elapsedMs()); //$NON-NLS-1$
            if (entry.progressNote != null)
            {
                row.addProperty("progressNote", entry.progressNote); //$NON-NLS-1$
            }
            // The same wrapper as the Pending answer, so a poll by project learns what the run
            // goes through. Only what the workspace resolves is said.
            String base = baseOfTracked(entry.subject);
            updates.add(base == null ? row
                : com.google.gson.JsonParser.parseString(withUpdateScope(row.toString(), entry.subject, base))
                    .getAsJsonObject());
        }
        return ToolResult.success()
            .put("operation", NAME) //$NON-NLS-1$
            .put("statusOnly", true) //$NON-NLS-1$
            .put("trackedUpdates", updates.size()) //$NON-NLS-1$
            .put("updates", updates) //$NON-NLS-1$
            .put("nothingStarted", true) //$NON-NLS-1$
            .put("note", updates.isEmpty() //$NON-NLS-1$
                ? "No update is tracked" + (projectName != null && !projectName.isEmpty() //$NON-NLS-1$
                    ? " for this project" : "") //$NON-NLS-1$ //$NON-NLS-2$
                    + ". Finished entries are reported while their receiver can still collect "
                    + "them; an entry evicted by TTL is gone, not hidden." //$NON-NLS-1$
                : "This is a read: nothing was started or updated. 'finished' means the result is " //$NON-NLS-1$
                    + "waiting to be collected with its runKey.") //$NON-NLS-1$
            .toJson();
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String runKeyParam = JsonUtils.extractStringArgument(params, "runKey"); //$NON-NLS-1$
        boolean statusOnly = JsonUtils.extractBooleanArgument(params, "statusOnly", false); //$NON-NLS-1$

        // Precedence, one answer per call. {runKey, cancel} and {runKey, cancel, statusOnly} is a
        // cancellation - the existing contract decides that. {runKey} and {runKey, statusOnly} is
        // a poll. {cancel, statusOnly} is a cancellation too, because cancel outranks the read.
        // statusOnly never launches a run, and it rejects any parameter that would shape one:
        // a value that cannot apply must not ride along in silence.
        if (runKeyParam != null && !runKeyParam.isEmpty()
            && JsonUtils.extractBooleanArgument(params, "cancel", false)) //$NON-NLS-1$
        {
            boolean removed = PendingWorkRegistry.UPDATE.cancel(runKeyParam);
            return ToolResult.success()
                .put("operation", NAME) //$NON-NLS-1$
                .put("runKey", runKeyParam) //$NON-NLS-1$
                .put("cancelled", removed) //$NON-NLS-1$
                .put("note", removed //$NON-NLS-1$
                    ? "Stopped tracking this update. Best-effort: an update already running against the " //$NON-NLS-1$
                        + "infobase may still finish and commit its changes." //$NON-NLS-1$
                    : "runKey was not found (the update already finished and was already " //$NON-NLS-1$
                        + "retrieved, or it was evicted by TTL).") //$NON-NLS-1$
                .toJson();
        }
        if ((runKeyParam == null || runKeyParam.isEmpty())
            && JsonUtils.extractBooleanArgument(params, "cancel", false)) //$NON-NLS-1$
        {
            return stopTrackingByProject(JsonUtils.extractStringArgument(params, "projectName")); //$NON-NLS-1$
        }
        if (runKeyParam != null && !runKeyParam.isEmpty())
        {
            return resumePending(runKeyParam, params);
        }
        if (statusOnly)
        {
            return readStatus(params);
        }

        String configName = JsonUtils.extractStringArgument(params, "launchConfigurationName"); //$NON-NLS-1$
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String applicationId = JsonUtils.extractStringArgument(params, "applicationId"); //$NON-NLS-1$
        boolean fullUpdate = JsonUtils.extractBooleanArgument(params, "fullUpdate", false); //$NON-NLS-1$ //$NON-NLS-2$
        boolean autoRestructure = JsonUtils.extractBooleanArgument(params, "autoRestructure", true); //$NON-NLS-1$ //$NON-NLS-2$
        boolean protectData = JsonUtils.extractBooleanArgument(params, "protectData", true); //$NON-NLS-1$ //$NON-NLS-2$
        boolean acceptDataLoss = JsonUtils.extractBooleanArgument(params, "acceptDataLoss", false); //$NON-NLS-1$ //$NON-NLS-2$
        boolean autoFreeClients = JsonUtils.extractBooleanArgument(params, "autoFreeClients", false); //$NON-NLS-1$ //$NON-NLS-2$
        boolean ignoreBranchBinding =
            JsonUtils.extractBooleanArgument(params, "ignoreBranchBinding", false); //$NON-NLS-1$
        // Same word the .cf dump uses for the same guard, so one habit covers both.
        boolean skipValidation =
            JsonUtils.extractBooleanArgument(params, "skipValidation", false); //$NON-NLS-1$
        // The check ids this call knowingly lets through. Validated here, before any run is
        // started or joined and before the project is scanned: an id the scan cannot produce means
        // the caller believes something was bypassed when nothing was.
        List<String> bypassedCheckIds = JsonUtils.extractArrayArgument(params, "bypassedCheckIds"); //$NON-NLS-1$
        String bypassProblem = unknownCheckIdsProblem(bypassedCheckIds);
        if (bypassProblem != null)
        {
            return ToolResult.error(bypassProblem).toJson();
        }
        boolean checkOnly = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$
        // Read here as well as in the update body: a value the argument cannot take must be
        // refused before an update is queued, not reported from inside the background run.
        JsonUtils.extractBooleanArgument(params, "refreshWorkspace", true); //$NON-NLS-1$
        boolean extensionOnly = JsonUtils.extractBooleanArgument(params, "extensionOnly", false); //$NON-NLS-1$ //$NON-NLS-2$

        boolean hasName = configName != null && !configName.isEmpty();
        if (!hasName)
        {
            if (projectName == null || projectName.isEmpty())
            {
                return ToolResult.error("projectName is required unless launchConfigurationName is supplied").toJson(); //$NON-NLS-1$
            }
            // applicationId may be omitted. An extension project has no application of its own,
            // so demanding one left the caller with nothing to look up - get_applications on the
            // extension answers "none" - and the parent-infobase route below unreachable through
            // the door an agent actually walks through.
        }

        // A launch configuration name fixes the project + applicationId pair, so prefer it.
        if (hasName)
        {
            DebugPlugin debugPlugin = DebugPlugin.getDefault();
            ILaunchManager launchManager = debugPlugin != null ? debugPlugin.getLaunchManager() : null;
            if (launchManager == null)
            {
                return ToolResult.error("The Eclipse launch manager is currently unavailable").toJson(); //$NON-NLS-1$
            }
            ILaunchConfiguration cfg = LaunchConfigAccess.findLaunchConfigByName(launchManager, configName);
            if (cfg == null)
            {
                return ToolResult.error("No launch configuration named '" + configName //$NON-NLS-1$
                    + "' exists. Call list_configurations to see the available ones.").toJson(); //$NON-NLS-1$
            }
            if (!LaunchConfigAccess.LAUNCH_CONFIG_TYPE_ID.equals(LaunchConfigAccess.getConfigTypeId(cfg)))
            {
                return ToolResult.error("Launch profile '" + cfg.getName() //$NON-NLS-1$
                    + "' is not a runtime-client configuration - update_database needs one of those.").toJson(); //$NON-NLS-1$
            }
            String cfgProject = LaunchConfigAccess.readAttribute(cfg, LaunchConfigAccess.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
            String cfgAppId = LaunchConfigAccess.readAttribute(cfg, LaunchConfigAccess.ATTR_APPLICATION_ID, ""); //$NON-NLS-1$
            if (cfgProject.isEmpty() || cfgAppId.isEmpty())
            {
                return ToolResult.error("Launch profile '" + cfg.getName() //$NON-NLS-1$
                    + "' is missing its project or applicationId attribute, so the update target cannot be determined.").toJson(); //$NON-NLS-1$
            }
            projectName = cfgProject;
            applicationId = cfgAppId;
        }

        // Resolved once for the gate, the Pending body and the worker: a closed base project makes
        // extensionBaseProjectName null while isExtensionProject still knows the project is an
        // extension. The type and the availability of the base are different facts.
        IProject gateProject = ProjectResolver.resolve(projectName);
        boolean gateExtension = BmCommonModuleGuards.isExtensionProject(gateProject);
        String gateBase = extensionBaseProjectName(gateProject);
        if (extensionOnly)
        {
            // An explicit request for extension-only scope is answered before readiness, the
            // registry, any claim or any platform call. Nothing is started on any refusal.
            String extensionRefusal = passTheExtensionOnlyGate(projectName, gateBase,
                gateProject != null, gateExtension, true, null);
            if (extensionRefusal != null)
            {
                return extensionRefusal;
            }
        }

        String notReadyError = ProjectStateGuard.checkReadyOrError(projectName);
        if (notReadyError != null)
        {
            return ToolResult.error(notReadyError).toJson();
        }

        // A slow FULL / restructure update would otherwise hold an HTTP-handler thread for its whole
        // run. Hand it to the worker registry; the caller polls via runKey, and a fast update that
        // finishes inside the window still returns synchronously. updateDatabase() re-resolves its own
        // state from these params, so no live EDT handle crosses the thread boundary. A PROBE is
        // answered on this thread instead and never reaches the registry - see runOrAnswer - while the
        // key below stays the one a real update under these arguments owns.
        final String fProjectName = projectName;
        final String fPendingBase = gateBase;
        final String fApplicationId = applicationId;
        final boolean fFull = fullUpdate;
        final boolean fRestr = autoRestructure;
        final boolean fFree = autoFreeClients;
        final boolean fIgnoreBranch = ignoreBranchBinding;
        final boolean fSkipValidation = skipValidation;
        final List<String> fBypassedCheckIds =
            bypassedCheckIds == null ? List.of() : List.copyOf(bypassedCheckIds);
        final boolean fProtect = protectData;
        final boolean fAcceptLoss = acceptDataLoss;
        final boolean fIgnoreDumpInfo =
            JsonUtils.extractBooleanArgument(params, "ignoreDumpInfoFormat", false); //$NON-NLS-1$ //$NON-NLS-2$
        final boolean fVerifyContent =
            JsonUtils.extractBooleanArgument(params, "verifyInfobaseContent", false); //$NON-NLS-1$ //$NON-NLS-2$
        // The override is part of the run's identity: the same call with and without it is two
        // different intentions, and coalescing them would let a refusal be served as the answer
        // to a caller who had said to go ahead. The data-loss pair is part of it for the same
        // reason - a refused call and its accepted resend are two intentions, and a caller who
        // accepted the loss must not be served a run that refused it. Reading the infobase before
        // the update is part of it too: a call that asked for the comparison and one that did not
        // are not one run. A probe carries none of it - it is not a run, and the key below is the
        // one a real update under these arguments owns.
        String runKey = runKeyFor(fProjectName, fApplicationId, fFull, fRestr, fFree, fIgnoreBranch,
            fIgnoreDumpInfo, fProtect, fAcceptLoss, fVerifyContent, bypassKeyOf(fBypassedCheckIds));
        long timeoutMs = TimeoutArgs.readSeconds(params, DEFAULT_TIMEOUT_SECONDS,
            MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS) * 1000L;

        return runOrAnswer(checkOnly, runKey, PendingWorkRegistry.UPDATE, fProjectName, timeoutMs,
            entry -> {
                List<Map<String, Object>> bypassedFindings = new ArrayList<>();
                UpdateScope scope = new UpdateScope();
                String answer = updateDatabase(fProjectName, fApplicationId, fFull, fRestr, fFree,
                    fIgnoreBranch, fSkipValidation, fBypassedCheckIds, checkOnly, fProtect,
                    fAcceptLoss, bypassedFindings, params, entry, scope);
                return withBypassedFindings(scope.decorate(answer), bypassedFindings);
            }, fPendingBase);
    }

    /**
     * The form a bypass list takes inside a run key: sorted and joined, so two calls naming the
     * same ids in another order are one intention, and an empty list contributes nothing.
     *
     * @param bypassedCheckIds the ids the call lets through; may be <code>null</code>
     * @return the key fragment, never <code>null</code>
     */
    static String bypassKeyOf(List<String> bypassedCheckIds)
    {
        if (bypassedCheckIds == null || bypassedCheckIds.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        return String.join(",", new java.util.TreeSet<>(bypassedCheckIds)); //$NON-NLS-1$
    }

    /**
     * The configuration project an extension project extends, as the platform knows it. A seam
     * rather than a direct static lookup, so the scope of an update can be followed where no
     * platform project model is loaded.
     *
     * @param project the project to ask about; may be {@code null}
     * @return the parent configuration project, or {@code null} when this is not an extension
     *         project or the parent cannot be determined
     */
    IProject parentProjectOf(IProject project)
    {
        return BmCommonModuleGuards.parentProjectOf(project);
    }

    /**
     * The base project an extension project extends, by name, or {@code null} when this is not an
     * extension project (or no extension parent can be named).
     *
     * @param project the project to read
     * @return the parent project's name, or {@code null}
     */
    private String extensionBaseProjectName(IProject project)
    {
        if (project == null)
        {
            return null;
        }
        IProject parent = parentProjectOf(project);
        return parent == null ? null : parent.getName();
    }

    /**
     * The base configuration project of a tracked update's subject, when the workspace says so
     * reliably: the subject resolves, is an extension, and its base is available. Otherwise
     * {@code null}, and the answer that asked claims no scope.
     *
     * @param subject the project the original call named; may be {@code null}
     * @return the base project's name, or {@code null}
     */
    private String baseOfTracked(String subject)
    {
        return extensionBaseProjectName(ProjectResolver.resolve(subject));
    }

    /**
     * The scope warning of an ordinary update that reaches an extension through its base project.
     * <p>
     * The dependent extensions are named without one method for both update kinds on purpose:
     * EDT's orchestration calls {@code updateInfobase} for each of them after an incremental
     * update and {@code reloadInfobase} after a full one.
     * </p>
     *
     * @param projectName the extension project the call named
     * @param baseProjectName the base configuration project that owns the infobase
     * @return the warning, never {@code null}
     */
    static String extensionScopeWarning(String projectName, String baseProjectName)
    {
        return "This is not an extension-only update: extension project \"" + projectName //$NON-NLS-1$
            + "\" has no infobase of its own, so the call goes through base configuration project \"" //$NON-NLS-1$
            + baseProjectName + "\" and its application. That applies what differs between the base " //$NON-NLS-1$
            + "configuration's model and the infobase (a full update reloads it), and EDT then also " //$NON-NLS-1$
            + "updates every extension project depending on that base in this workspace - by " //$NON-NLS-1$
            + "updateInfobase, or by reloadInfobase when the update is full; the base configuration " //$NON-NLS-1$
            + "and those extensions are not preserved or verified unchanged. Pass extensionOnly=true " //$NON-NLS-1$
            + "to request an extension-only update: this build refuses that request before anything " //$NON-NLS-1$
            + "is started because no extension-only path in EDT's orchestration is confirmed."; //$NON-NLS-1$
    }

    /**
     * The scope an update acquired once it resolved its target through an extension's base project.
     * <p>
     * One holder is created per call and filled at the one point where the base project is found.
     * Every outcome of that call then passes through {@link #decorate(String)}, so a refusal before
     * the launch, a data-loss confirmation, a pending wait, a failure the update answers (an
     * exception or a linkage error; any other Error is left to the runtime) and a finished update
     * all name the base configuration and the dependent extension projects the update covers.
     * </p>
     */
    static final class UpdateScope
    {
        private String projectName;

        private String baseProjectName;

        /**
         * Records the base project the call resolved through.
         *
         * @param projectName the extension project the call named
         * @param baseProjectName the base configuration project that owns the infobase
         */
        void viaParent(String projectName, String baseProjectName)
        {
            this.projectName = projectName;
            this.baseProjectName = baseProjectName;
        }

        /**
         * Adds the scope fields to one finished answer.
         *
         * @param answer the answer JSON
         * @return the answer with scope fields, or unchanged when no base project was resolved
         */
        String decorate(String answer)
        {
            return withUpdateScope(answer, this.projectName, this.baseProjectName);
        }
    }

    /**
     * Adds the scope fields of an update that goes through an extension's base project to a ready
     * answer, whatever form the answer took.
     *
     * <p>The wrapper parses the finished JSON and adds {@code infobaseProject},
     * {@code updateScope}, {@code scopeWarning} and {@code viaParentProject}. It is the single place
     * those fields are added, so no return path of the update can carry the warning only on
     * success. A dry-run answer is recognized by its {@code dryRun} field and its warning says
     * nothing was updated.</p>
     *
     * @param answer the answer JSON
     * @param projectName the extension project the call named
     * @param baseProjectName the base configuration project that owns the infobase, or
     *            <code>null</code> when the call did not resolve through a base project
     * @return the answer with the scope fields, or the same answer when there is no base project
     */
    static String withUpdateScope(String answer, String projectName, String baseProjectName)
    {
        if (answer == null || answer.isEmpty() || baseProjectName == null || baseProjectName.isEmpty())
        {
            return answer;
        }
        try
        {
            JsonObject body = com.google.gson.JsonParser.parseString(answer).getAsJsonObject();
            String warning = extensionScopeWarning(projectName, baseProjectName);
            com.google.gson.JsonElement dryRun = body.get("dryRun"); //$NON-NLS-1$
            if (dryRun != null && dryRun.isJsonPrimitive()
                && dryRun.getAsJsonPrimitive().isBoolean() && dryRun.getAsBoolean())
            {
                warning = "Dry run: nothing was updated. " + warning; //$NON-NLS-1$
            }
            body.addProperty("infobaseProject", baseProjectName); //$NON-NLS-1$
            body.addProperty("updateScope", "baseConfigurationAndDependentExtensionProjects"); //$NON-NLS-1$ //$NON-NLS-2$
            body.addProperty("scopeWarning", warning); //$NON-NLS-1$
            body.addProperty("viaParentProject", "This is an extension project and has no infobase " //$NON-NLS-1$
                + "of its own: the infobase of the configuration it extends (" + baseProjectName + ") " //$NON-NLS-1$
                + "was the one this call targeted, and the update was not limited to the extension - " //$NON-NLS-1$
                + "see updateScope and scopeWarning."); //$NON-NLS-1$
            return body.toString();
        }
        catch (RuntimeException notJson)
        {
            // An answer that is not a JSON object is not this helper's to rewrite.
            return answer;
        }
    }

    /**
     * The gate of the explicit extension-only request, and the refusal when nothing may run.
     * <p>
     * The ordinary update of an extension project goes through the base project's application and
     * changes the base configuration and the other extension projects that depend on it. EDT's
     * orchestration has no confirmed extension-only path; {@code IInfobaseUpdateCallback} is public
     * and a headless implementation is possible, but calling the synchronization manager for one
     * extension directly is not what EDT does and has no stand proof. An explicit
     * {@code extensionOnly=true} is refused here before readiness, the run registry, any claim or
     * any platform call. A project that is not an extension, a missing project and an extension
     * whose base project is unavailable are each refused with their own reason and next step.
     * </p>
     *
     * @param projectName the project the call named
     * @param baseProjectName the extension's base project name, or {@code null} when the base
     *            project is unavailable or the project is not an extension
     * @param projectFound whether the project exists and is open in the workspace
     * @param extensionProject whether the project is an extension project by its own type
     * @param extensionOnly whether the caller passed {@code extensionOnly=true}
     * @param launch what runs when the gate allows the call; may be {@code null} when the caller
     *            only needs the refusal
     * @return the refusal JSON when refused, otherwise what {@code launch} returned, or
     *         {@code null}
     */
    static String passTheExtensionOnlyGate(String projectName, String baseProjectName,
        boolean projectFound, boolean extensionProject, boolean extensionOnly,
        java.util.function.Supplier<String> launch)
    {
        if (!extensionOnly)
        {
            return launch == null ? null : launch.get();
        }
        if (!projectFound)
        {
            // The resolver's own wording, because it knows what happened to the name: a project
            // that exists but is closed, a name that is close to one that is open, or a short
            // name that fits several extensions at once. A generic "open the project" sends the
            // reader of an ambiguous short name the wrong way.
            return ToolResult.error("extensionOnly=true was refused before anything was started: " //$NON-NLS-1$
                + ProjectResolver.describeNotFound(projectName) + " Nothing was started: no " //$NON-NLS-1$
                + "infobase was claimed, no update was queued and nothing was written.") //$NON-NLS-1$
                .put("operation", NAME) //$NON-NLS-1$
                .put("projectName", projectName) //$NON-NLS-1$
                .put("extensionOnly", Boolean.TRUE) //$NON-NLS-1$
                .put("nothingStarted", Boolean.TRUE) //$NON-NLS-1$
                .put("reason", "projectNotFound") //$NON-NLS-1$ //$NON-NLS-2$
                .put("nextStep", "Name the project as project_admin operation=list_projects shows " //$NON-NLS-1$
                    + "it - for an extension, the full name <base>.<ext> when the short one is " //$NON-NLS-1$
                    + "ambiguous - or open it in the workspace when it is closed, and retry; an " //$NON-NLS-1$
                    + "extension project needs its base configuration project available too.") //$NON-NLS-1$
                .toJson();
        }
        if (!extensionProject)
        {
            return ToolResult.error("extensionOnly=true asks for an update of only one extension, " //$NON-NLS-1$
                + "but project \"" + projectName + "\" is not an extension project. Nothing was " //$NON-NLS-1$
                + "started: no infobase was claimed, no update was queued and nothing was written. " //$NON-NLS-1$
                + "Drop extensionOnly to update this configuration project normally, or name the " //$NON-NLS-1$
                + "extension project.") //$NON-NLS-1$
                .put("operation", NAME) //$NON-NLS-1$
                .put("projectName", projectName) //$NON-NLS-1$
                .put("extensionOnly", Boolean.TRUE) //$NON-NLS-1$
                .put("nothingStarted", Boolean.TRUE) //$NON-NLS-1$
                .put("reason", "notAnExtensionProject") //$NON-NLS-1$ //$NON-NLS-2$
                .put("nextStep", "Drop extensionOnly to update this configuration project normally, " //$NON-NLS-1$
                    + "or name the extension project.") //$NON-NLS-1$
                .toJson();
        }
        if (baseProjectName == null || baseProjectName.isEmpty())
        {
            return ToolResult.error("extensionOnly=true was refused before anything was started: " //$NON-NLS-1$
                + "project \"" + projectName + "\" is an extension project, but its base configuration " //$NON-NLS-1$
                + "project is not available in the workspace (closed, missing or not connected). " //$NON-NLS-1$
                + "Nothing was started: no infobase was claimed, no update was queued and nothing " //$NON-NLS-1$
                + "was written. Open or connect the base configuration project in EDT and retry, " //$NON-NLS-1$
                + "or leave the infobase unchanged and report the refusal to the owner.") //$NON-NLS-1$
                .put("operation", NAME) //$NON-NLS-1$
                .put("projectName", projectName) //$NON-NLS-1$
                .put("extensionOnly", Boolean.TRUE) //$NON-NLS-1$
                .put("nothingStarted", Boolean.TRUE) //$NON-NLS-1$
                .put("reason", "extensionBaseProjectUnavailable") //$NON-NLS-1$ //$NON-NLS-2$
                .put("nextStep", "Open or connect the extension's base configuration project in EDT " //$NON-NLS-1$
                    + "and retry, or leave the infobase unchanged and report the refusal to the owner.") //$NON-NLS-1$
                .toJson();
        }
        return ToolResult.error("extensionOnly=true was refused before anything was started: this " //$NON-NLS-1$
            + "build has no confirmed extension-only path in EDT's orchestration that updates only " //$NON-NLS-1$
            + "extension project \"" + projectName + "\" in the infobase while leaving the base " //$NON-NLS-1$
            + "configuration \"" + baseProjectName + "\" and other extensions unchanged. EDT's update " //$NON-NLS-1$
            + "orchestration runs the base project's application first, which applies what differs " //$NON-NLS-1$
            + "between the base configuration's model and the infobase (a full update reloads it), " //$NON-NLS-1$
            + "and only then calls updateInfobase for every extension project depending on that base " //$NON-NLS-1$
            + "in this workspace. Nothing was updated, claimed or queued. If updating the base " //$NON-NLS-1$
            + "configuration and the other workspace extensions is acceptable, call update_database " //$NON-NLS-1$
            + "again without extensionOnly and read scopeWarning in its answer; otherwise leave the " //$NON-NLS-1$
            + "infobase as it is and report this refusal to the owner. export_extension reads the " //$NON-NLS-1$
            + "infobase, not the project model.") //$NON-NLS-1$
            .put("operation", NAME) //$NON-NLS-1$
            .put("projectName", projectName) //$NON-NLS-1$
            .put("baseProjectName", baseProjectName) //$NON-NLS-1$
            .put("extensionOnly", Boolean.TRUE) //$NON-NLS-1$
            .put("nothingStarted", Boolean.TRUE) //$NON-NLS-1$
            .put("reason", "extensionOnlyUnsupported") //$NON-NLS-1$ //$NON-NLS-2$
            .put("nextStep", "Call update_database without extensionOnly if an update of the base " //$NON-NLS-1$
                + "configuration and the other extension projects in this workspace is acceptable; " //$NON-NLS-1$
                + "otherwise leave the infobase unchanged and report the refusal to the owner.") //$NON-NLS-1$
            .toJson();
    }

    /**
     * The key a run under these arguments coalesces on: every argument that changes what the run
     * does is part of it, so two calls that would do different things never share one run's answer.
     *
     * @param projectName the project
     * @param applicationId the application naming the infobase
     * @param fullUpdate whether the update loads the whole configuration
     * @param autoRestructure whether restructuring is left automatic
     * @param autoFreeClients whether client sessions are freed
     * @param ignoreBranchBinding whether the branch-binding check is bypassed
     * @param ignoreDumpInfoFormat whether the stored dump-info format check is bypassed
     * @param protectData whether the data-loss comparison is made before the update
     * @param acceptDataLoss whether a deletion it finds is carried through rather than refused
     * @param verifyInfobaseContent whether the infobase's own dump is read before an incremental
     *            update
     * @param bypassedCheckIds the check ids this call lets through, as {@link #bypassKeyOf}
     *            renders them
     * @return the run key
     */
    static String runKeyFor(String projectName, String applicationId, boolean fullUpdate,
        boolean autoRestructure, boolean autoFreeClients, boolean ignoreBranchBinding,
        boolean ignoreDumpInfoFormat, boolean protectData, boolean acceptDataLoss,
        boolean verifyInfobaseContent, String bypassedCheckIds)
    {
        return PendingWorkRegistry.computeRunKey(projectName, applicationId,
            String.valueOf(fullUpdate), String.valueOf(autoRestructure), String.valueOf(autoFreeClients),
            String.valueOf(ignoreBranchBinding), String.valueOf(ignoreDumpInfoFormat),
            String.valueOf(protectData), String.valueOf(acceptDataLoss),
            String.valueOf(verifyInfobaseContent), bypassedCheckIds);
    }

    /**
     * As {@link #runKeyFor(String, String, boolean, boolean, boolean, boolean, boolean, boolean, boolean, boolean, String)}
     * with the infobase read left off, which is the call that does not ask for it.
     *
     * @param projectName the project
     * @param applicationId the application naming the infobase
     * @param fullUpdate whether the update loads the whole configuration
     * @param autoRestructure whether restructuring is left automatic
     * @param autoFreeClients whether client sessions are freed
     * @param ignoreBranchBinding whether the branch-binding check is bypassed
     * @param ignoreDumpInfoFormat whether the stored dump-info format check is bypassed
     * @param protectData whether the data-loss comparison is made before the update
     * @param acceptDataLoss whether a deletion it finds is carried through rather than refused
     * @return the run key
     */
    static String runKeyFor(String projectName, String applicationId, boolean fullUpdate,
        boolean autoRestructure, boolean autoFreeClients, boolean ignoreBranchBinding,
        boolean ignoreDumpInfoFormat, boolean protectData, boolean acceptDataLoss)
    {
        return runKeyFor(projectName, applicationId, fullUpdate, autoRestructure, autoFreeClients,
            ignoreBranchBinding, ignoreDumpInfoFormat, protectData, acceptDataLoss, false, ""); //$NON-NLS-1$
    }

    /**
     * Runs the call: through the run registry for an update, in place for a probe.
     * <p>
     * A probe is answered where it arrives and never enters the registry. It reads and starts
     * nothing, so it has no run to track and no runKey to hand back - but that is not the whole of
     * it. The registry coalesces on the key alone, and the key is built from the arguments an
     * update coalesces on, which a probe shares with the update it asks about. On that path a probe
     * was served a real update's answer - a run it never asked for, reported as the environment's
     * state before the update - and a real update arriving while a probe ran joined the probe and
     * never executed.
     * </p>
     *
     * @param answerInPlace whether this call is a probe, answered on the calling thread
     * @param runKey the key a real run under these arguments owns
     * @param registry the run registry, which a probe does not touch
     * @param projectName the project, named in a Pending body
     * @param timeoutMs how long a real run is waited for before a Pending answer
     * @param work the body: the probe's answer, or the update itself
     * @return a JSON result body
     */
    static String runOrAnswer(boolean answerInPlace, String runKey, PendingWorkRegistry registry,
        String projectName, long timeoutMs, java.util.function.Supplier<String> work)
    {
        return runOrAnswer(answerInPlace, runKey, registry, projectName, timeoutMs,
            entry -> work.get(), null);
    }

    /**
     * As {@link #runOrAnswer(boolean, String, PendingWorkRegistry, String, long, java.util.function.Supplier)}
     * for a body that has to see the entry it runs under.
     * <p>
     * The update claims the launch boundary on it: past {@code appManager.update} a cancel cannot
     * reach the work, and before it a raised flag keeps the call from starting.
     * </p>
     *
     * @param answerInPlace whether this call is a probe, answered on the calling thread
     * @param runKey the key a real run under these arguments owns
     * @param registry the run registry, which a probe does not touch
     * @param projectName the project, named in a Pending body
     * @param timeoutMs how long a real run is waited for before a Pending answer
     * @param work the body, handed the entry it runs under
     * @return a JSON result body
     */
    static String runOrAnswer(boolean answerInPlace, String runKey, PendingWorkRegistry registry,
        String projectName, long timeoutMs,
        java.util.function.Function<PendingWorkRegistry.PendingEntry, String> work)
    {
        return runOrAnswer(answerInPlace, runKey, registry, projectName, timeoutMs, work, null);
    }

    /**
     * As {@link #runOrAnswer(boolean, String, PendingWorkRegistry, String, long, java.util.function.Function)},
     * when the project is an extension whose base configuration project is named before the run
     * starts. A Pending body then carries the same scope fields as the finished answer: the first
     * answer a slow update gives names what it covers.
     *
     * @param extensionBaseProjectName the base configuration project's name, or {@code null}
     * @return a JSON result body
     */
    static String runOrAnswer(boolean answerInPlace, String runKey, PendingWorkRegistry registry,
        String projectName, long timeoutMs,
        java.util.function.Function<PendingWorkRegistry.PendingEntry, String> work,
        String extensionBaseProjectName)
    {
        if (answerInPlace)
        {
            // A probe is not a run: it has no entry, and nothing about it is claimed.
            return work.apply(null);
        }
        registry.pruneExpired();
        // A FRESH call must never be silently served a finished cached result for the same params:
        // update_database asserts "this just happened", so a completed entry from a prior identical
        // call is evicted here, forcing a real re-run. An in-flight identical call still coalesces
        // onto the running future via getOrStart.
        PendingWorkRegistry.PendingEntry existing = registry.get(runKey);
        if (existing != null && existing.isDone())
        {
            registry.remove(runKey);
        }
        PendingWorkRegistry.PendingEntry entry = registry.getOrStart(runKey, work);
        // So a caller who never got the runKey can still address this run - and so the shared
        // registry answers questions about updates with updates: edit_metadata starts its pending
        // work in this same registry, and a kind-less entry cannot be told apart from either.
        entry.subject = projectName;
        entry.workKind = WORK_KIND;
        // The name a poll of this run arrives under, so a live key exempts only this tool's own
        // resumption path from the heavy gates.
        entry.startedBy = NAME;

        String result = entry.await(timeoutMs);
        if (result != null)
        {
            registry.remove(runKey);
            return result;
        }
        String pending = buildPendingJson(runKey, entry, projectName, timeoutMs);
        return withUpdateScope(pending, projectName, extensionBaseProjectName);
    }

    /**
     * Polls a previously-issued runKey: returns the cached result (and removes the entry) or a fresh
     * Pending body.
     *
     * @param runKey the key to poll
     * @param params the call params (for the timeout)
     * @return a JSON result body
     */
    private String resumePending(String runKey, Map<String, String> params)
    {
        PendingWorkRegistry registry = PendingWorkRegistry.UPDATE;
        registry.pruneExpired();
        PendingWorkRegistry.PendingEntry entry = registry.get(runKey);
        if (entry == null)
        {
            return ToolResult
                .error("runKey was not found - the update either already finished and was " //$NON-NLS-1$
                    + "retrieved, or it was abandoned and evicted by TTL. Send a fresh request without runKey " //$NON-NLS-1$
                    + "to start again.") //$NON-NLS-1$
                .put("operation", NAME) //$NON-NLS-1$
                .put("runKey", runKey) //$NON-NLS-1$
                .toJson();
        }
        if (entry.workKind != null && !WORK_KIND.equals(entry.workKind))
        {
            // A key that names a pending edit_metadata call must not resume it as an update - the
            // registry is shared, and resuming the wrong work is worse than not finding the key.
            return ToolResult.error("runKey belongs to " + entry.workKind + ", not to " //$NON-NLS-1$ //$NON-NLS-2$
                + NAME + ". Poll it with that tool - resuming it here would answer for work this " //$NON-NLS-1$
                + "call never started.").put("operation", NAME).put("runKey", runKey).toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        long timeoutMs = TimeoutArgs.readSeconds(params, DEFAULT_TIMEOUT_SECONDS,
            MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS) * 1000L;
        String result = entry.await(timeoutMs);
        if (result != null)
        {
            registry.remove(runKey);
            return result;
        }
        String pending = buildPendingJson(runKey, entry, null, timeoutMs);
        // The run's subject is the project the original call named; the scope of a Pending poll
        // names the same base project the fresh call's Pending did.
        return withUpdateScope(pending, entry.subject, baseOfTracked(entry.subject));
    }

    /**
     * The manager of applications the update asks. A seam rather than a direct lookup, so the
     * worker can be driven against a stand-in manager where no EDT answers.
     *
     * @return the service, or {@code null} when EDT does not offer it
     */
    IApplicationManager applicationManager()
    {
        return Activator.getDefault().getApplicationManager();
    }

    /**
     * The application to update when the caller named none.
     * <p>
     * Asking for the default rather than "the only one" on purpose: a project with several
     * applications already has an answer to this question, and picking a different one here
     * would update an infobase nobody asked about.
     * </p>
     *
     * @param appManager the application manager.
     * @param project the project to ask about.
     * @return the default application, or empty when the project has none.
     */
    private static Optional<IApplication> defaultApplication(IApplicationManager appManager, IProject project)
    {
        try
        {
            return appManager.getDefaultApplication(project);
        }
        catch (Exception e)
        {
            // Reported rather than swallowed: without it the caller is told there is no
            // application, which is a different thing from "could not be asked".
            Activator.logWarning("Could not resolve the default application for " //$NON-NLS-1$
                + project.getName() + ": " + e.getMessage()); //$NON-NLS-1$
            return Optional.empty();
        }
    }

    /**
     * The workspace refresh a probe performs before it reads the update state, or {@code null} when
     * the caller asked for none.
     * <p>
     * A seam rather than a call, because how often a probe refreshes is part of what the answer
     * promises - none when the caller turned it off, exactly one otherwise - and that count is not
     * readable back out of the answer once the refresh has nothing to report.
     * </p>
     */
    interface WorkspaceRefresh
    {
        /**
         * Makes the workspace hear about what the disk holds.
         *
         * @return the report: projects touched, resources changed, any failure noted
         */
        JsonObject refresh();
    }

    /**
     * The refresh a probe asks for, from the call as it arrived.
     * <p>
     * The flag is read here so the whole rule sits in one place: on unless the caller turns it off,
     * and turned off it is not a refresh that reports nothing, it is no refresh at all.
     * </p>
     *
     * @param params the call
     * @param project the project being updated
     * @param infobaseProject the project that owns the infobase - the parent, for an extension
     * @return the refresh to perform, or {@code null} when the caller turned it off
     */
    static WorkspaceRefresh refreshForProbe(Map<String, String> params, IProject project,
        IProject infobaseProject)
    {
        if (!JsonUtils.extractBooleanArgument(params, "refreshWorkspace", true)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return null;
        }
        return () -> refreshFromDisk(project, infobaseProject);
    }

    /**
     * What an update would face, reading only what cannot start one - without a dump-info reading.
     *
     * @param appManager the application manager
     * @param application the application that would be updated
     * @param refresh the workspace refresh to perform first, or {@code null} for none
     * @param applicationId its id, as the answer names it
     * @param projectName the project the call named
     * @param viaParent whether the infobase belongs to the parent configuration
     * @param infobaseOwnerName the project that owns the infobase - the parent, for an extension
     * @return the answer
     */
    static String whatAnUpdateWouldFace(IApplicationManager appManager, IApplication application,
        WorkspaceRefresh refresh, String applicationId, String projectName, boolean viaParent,
        String infobaseOwnerName)
    {
        return whatAnUpdateWouldFace(appManager, application, refresh, applicationId, projectName,
            viaParent, infobaseOwnerName, null, false, false);
    }

    /**
     * What an update would face, reading only what cannot start one.
     * <p>
     * Two things are reachable without running an update: the update state the environment holds -
     * whether an update is needed and of which kind - and, when the caller asked for it, a workspace
     * refresh, so that state is read against a model that has heard about what the disk holds. The
     * COMPOSITION of an update, object by object, is not reachable: nothing in the application API
     * offers it, and it is not worth running an update to find out. Both are said here rather than
     * left for the caller to infer from a short answer.
     * </p>
     * <p>
     * The readiness check an update itself performs is NOT among these reads. It reaches the
     * infobase synchronization cycle - a thick client process, {@code config generation-id},
     * {@code config dump-files}, a load into the infobase - through
     * {@code InfobaseApplicationBehaviourDelegate.check} and
     * {@code IInfobaseSynchronizationManager.retrieveInfobaseChanges}. Behind an open thick-client
     * session that load waits for a monopoly it cannot get, so the check does not return, and a
     * probe that asked for it hung the EDT it was asked about. What it used to fill is now a
     * statement that it was not asked for, which is the whole of what a dry run can honestly say
     * about it.
     * </p>
     * <p>
     * A dump-info format mismatch is REPORTED here and stops nothing: a probe names what an update
     * would be stopped by, and being told is the whole of what it asked for.
     * </p>
     * <p>
     * Nothing is claimed and nothing is recorded: no run, no infobase claim, no change to the update
     * state.
     * </p>
     *
     * @param appManager the application manager, taken whole rather than as the one state it holds,
     *            so what this path reads of it is a fact a stand-in can count.
     * @param application the application that would be updated.
     * @param refresh the workspace refresh to perform first, or {@code null} for none.
     * @param applicationId its id, as the answer names it.
     * @param projectName the project the call named.
     * @param viaParent whether the infobase belongs to the parent configuration.
     * @param infobaseOwnerName the project that owns the infobase - the parent, for an extension.
     * @param dumpInfo the stored dump-info reading, or {@code null} when there is nothing to compare
     * @param ignoreDumpInfoFormat whether the caller said to go ahead over a mismatch
     * @return the answer
     */
    static String whatAnUpdateWouldFace(IApplicationManager appManager, IApplication application,
        WorkspaceRefresh refresh, String applicationId, String projectName, boolean viaParent,
        String infobaseOwnerName, DumpInfoProbe.Reading dumpInfo, boolean ignoreDumpInfoFormat)
    {
        return whatAnUpdateWouldFace(appManager, application, refresh, applicationId, projectName,
            viaParent, infobaseOwnerName, dumpInfo, ignoreDumpInfoFormat, false);
    }

    /**
     * As {@link #whatAnUpdateWouldFace(IApplicationManager, IApplication, WorkspaceRefresh, String, String, boolean, String, DumpInfoProbe.Reading, boolean)},
     * when the caller also asked to compare the infobase's own dump. A probe does not read it: the
     * sentence in {@code infobaseChangeCheck} says so, and nothing is started.
     *
     * @param verifyInfobaseContent whether the caller asked for that comparison
     * @return the answer
     */
    static String whatAnUpdateWouldFace(IApplicationManager appManager, IApplication application,
        WorkspaceRefresh refresh, String applicationId, String projectName, boolean viaParent,
        String infobaseOwnerName, DumpInfoProbe.Reading dumpInfo, boolean ignoreDumpInfoFormat,
        boolean verifyInfobaseContent)
    {
        JsonObject workspaceRefresh = refresh == null ? null : refresh.refresh();
        ApplicationUpdateState state;
        try
        {
            state = appManager.getUpdateState(application);
        }
        catch (Exception | LinkageError cannotRead)
        {
            // dryRun on this refusal as on the answer beside it: nothing was started here either,
            // and the scope wrapper reads that field to say so in its warning.
            return ToolResult.error("Could not read what '" + infobaseOwnerName //$NON-NLS-1$
                + "' holds, so nothing can be said about what an update would face: " + cannotRead) //$NON-NLS-1$
                .put("dryRun", Boolean.TRUE) //$NON-NLS-1$
                .toJson();
        }
        ToolResult answer = ToolResult.success()
            .put("dryRun", Boolean.TRUE) //$NON-NLS-1$
            .put("projectName", projectName) //$NON-NLS-1$
            .put("applicationId", applicationId) //$NON-NLS-1$
            .put("updateState", state == null ? "UNKNOWN" : state.name()) //$NON-NLS-1$ //$NON-NLS-2$
            .put("wouldUpdate", Boolean.valueOf(state == ApplicationUpdateState.INCREMENTAL_UPDATE_REQUIRED //$NON-NLS-1$
                || state == ApplicationUpdateState.FULL_UPDATE_REQUIRED));
        if (viaParent)
        {
            answer.put("infobaseOwner", infobaseOwnerName); //$NON-NLS-1$
        }
        if (workspaceRefresh != null)
        {
            // The answer asserts what the model holds, so it asserts the refresh too: the state
            // below is only as current as the workspace this call just read.
            answer.put("workspaceRefresh", workspaceRefresh); //$NON-NLS-1$
        }
        // Said here rather than acted on: a mismatch would STOP the update, and a probe that
        // stopped things would not be a probe. Named only when there is something to compare -
        // silence about a check that had nothing to read is not an overstatement.
        String dumpInfoCheck = describeDumpInfoFormatCheck(dumpInfo, ignoreDumpInfoFormat);
        if (dumpInfoCheck != null)
        {
            answer.put("dumpInfoFormatCheck", dumpInfoCheck); //$NON-NLS-1$
        }
        // Same shape, same reason: which base the stored copy belongs to and what it holds would
        // decide an incremental update, so the probe names it and stops nothing. A request to
        // read the infobase itself is named and not performed: a dry run starts no Designer run.
        String infobaseChangeCheck = describeInfobaseChangeCheck(dumpInfo);
        if (verifyInfobaseContent)
        {
            infobaseChangeCheck = joinCheck(infobaseChangeCheck, aDryRunDoesNotReadTheInfobase());
        }
        if (infobaseChangeCheck != null)
        {
            answer.put("infobaseChangeCheck", infobaseChangeCheck); //$NON-NLS-1$
        }
        return answer
            .put("notCheckedInDryRun", List.of("readiness", "exportValidation")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .put("notCheckedInDryRunNote", "The readiness check an update itself performs is not run " //$NON-NLS-1$ //$NON-NLS-2$
                + "here. Asking for it reaches the infobase synchronization cycle through a thick " //$NON-NLS-1$
                + "client and does not return while a thick-client session holds the infobase, which " //$NON-NLS-1$
                + "is what a dry run exists to avoid. Only an update can answer it. The export " //$NON-NLS-1$
                + "validation an update runs before writing is not run either: it walks the whole " //$NON-NLS-1$
                + "project. diagnostics operation=validate_for_export runs it.") //$NON-NLS-1$
            .put("composition", "not available without running an update - the application API " //$NON-NLS-1$ //$NON-NLS-2$
                + "reports the state, not the objects an update would carry. " //$NON-NLS-1$
                + "Nothing was claimed, started or recorded by this call.") //$NON-NLS-1$
            .toJson();
    }

    /**
     * Reads the stored dump-info of an application's infobase, the format recorded for that base by
     * its own Designer, and what the file holds beside the base it is claimed for. Every leg that
     * EDT may not be able to answer collapses to a reading with no expectation rather than to an
     * exception: a check with nothing to compare is a fact the answer names, not a failure to run.
     *
     * @param infobaseProject the project that owns the infobase - the parent, for an extension
     * @param application the application the update targets
     * @return the reading; its {@code expectedFormat} is {@code null} when this base has no record
     */
    static DumpInfoProbe.Reading readDumpInfoProbe(IProject infobaseProject, IApplication application)
    {
        if (!(application instanceof IInfobaseApplication))
        {
            return null;
        }
        InfobaseReference infobase = ((IInfobaseApplication)application).getInfobase();
        if (infobase == null || infobase.getUuid() == null)
        {
            return null;
        }
        java.nio.file.Path stored = ru.aiedt.mcp.server.support.SyncBaseline
            .dumpInfoFile(infobaseProject, infobase.getUuid().toString());
        String platformVersion =
            ru.aiedt.mcp.server.support.BmInfobaseExtensionHelper.thickClientPlatformVersion(
                infobaseProject, infobase);
        String identity = ru.aiedt.mcp.server.support.InfobaseIdentity.of(infobase);
        java.nio.file.Path state = DumpInfoProbe.stateFile();
        String expected = DumpInfoProbe.applicableFormat(identity, state, platformVersion);
        String notCompared = DumpInfoProbe.inapplicableReason(identity, state, platformVersion);
        // What the copy is, and what this store recorded for it when an update last left it there.
        // Read in the same pass as the format: both are in the same file, and a caller that reads
        // one of them has no reason to read the file twice.
        InfobaseOutsideChange copy = InfobaseOutsideChange.copyOf(stored, identity);
        InfobaseOutsideChange recorded =
            InfobaseOutsideChange.read(InfobaseOutsideChange.recordFileOf(stored));
        return DumpInfoProbe.reading(stored.toString(), DumpInfoProbe.formatOf(stored), expected,
            platformVersion, notCompared, copy, recorded);
    }

    /**
     * The stored dump-info of an application, or {@code null} when it cannot be read. A launch that
     * cannot read the store has nothing to compare, which is not a reason to refuse the update.
     *
     * @param application the application about to be updated
     * @return the reading, or {@code null}
     */
    public static DumpInfoProbe.Reading dumpInfoOf(IApplication application)
    {
        if (application == null)
        {
            return null;
        }
        try
        {
            return readDumpInfoProbe(application.getProject(), application);
        }
        catch (Exception | LinkageError cannotRead)
        {
            return null;
        }
    }

    /**
     * The sentence that stops a launch-time update on a foreign dump-info format, or {@code null}
     * to go on. Launch paths do not take {@code ignoreDumpInfoFormat}; skipping the update is
     * {@code updateBeforeLaunch=false}.
     *
     * @param dumpInfo the reading, or {@code null}
     * @return the refusal sentence, or {@code null}
     */
    public static String launchUpdateRefusal(DumpInfoProbe.Reading dumpInfo)
    {
        String stop = stopOnForeignDumpInfoFormat(dumpInfo, false);
        if (stop == null)
        {
            return null;
        }
        JsonObject body = com.google.gson.JsonParser.parseString(stop).getAsJsonObject();
        return body.has("error") ? body.get("error").getAsString() : stop; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The update path's format gate. A foreign format returns before {@code askTheManager} runs, so
     * a recording manager closed over by that supplier sees no {@code check} and no {@code update}.
     * {@code updateDatabase} calls this and only then refreshes the workspace and asks the manager.
     *
     * @param manager the application manager the update would ask
     * @param application the application the update would ask about
     * @param dumpInfo the stored-file reading, or {@code null}
     * @param ignore whether the caller passed {@code ignoreDumpInfoFormat}
     * @param askTheManager what the update asks once the format allows it; not called on a refusal
     * @return the refusal JSON, or whatever {@code askTheManager} returned
     */
    static String passTheFormatGate(IApplicationManager manager, IApplication application,
        DumpInfoProbe.Reading dumpInfo, boolean ignore,
        java.util.function.Supplier<String> askTheManager)
    {
        String stop = stopOnForeignDumpInfoFormat(dumpInfo, ignore);
        if (stop != null)
        {
            return stop;
        }
        if (manager == null || application == null || askTheManager == null)
        {
            return null;
        }
        return askTheManager.get();
    }

    /**
     * The refusal an update answers when the stored dump-info carries a foreign format, or
     * <code>null</code> to go ahead - when the formats match, when this base has no recorded
     * format, when there is no stored file, or when the caller said to ignore it.
     *
     * @param dumpInfo the reading of the stored file, or {@code null}
     * @param ignore whether the caller passed {@code ignoreDumpInfoFormat}
     * @return the refusal as a JSON body, or <code>null</code> to go ahead
     */
    static String stopOnForeignDumpInfoFormat(DumpInfoProbe.Reading dumpInfo, boolean ignore)
    {
        if (dumpInfo == null || !dumpInfo.mismatch() || ignore)
        {
            return null;
        }
        return ToolResult.error("The stored ConfigDumpInfo.xml carries format \"" //$NON-NLS-1$
            + dumpInfo.actualFormat + "\" while the Designer of this infobase writes \"" //$NON-NLS-1$
            + dumpInfo.expectedFormat + "\" (recorded for this base on platform " //$NON-NLS-1$
            + dumpInfo.platformVersion + ") - an update would silently become a FULL " //$NON-NLS-1$
            + "configuration load (the platform answers FullDump to a dump-info file it does not " //$NON-NLS-1$
            + "understand), so it was not started. Rebuild the file with the platform's own " //$NON-NLS-1$
            + "Designer dump: infobase_admin operation=sync_control syncOperation=rebuild_dump_info " //$NON-NLS-1$
            + "projectName=<this project> confirm=true, or pass ignoreDumpInfoFormat=true to " //$NON-NLS-1$
            + "update anyway.") //$NON-NLS-1$
            .put("dumpInfoFile", dumpInfo.file) //$NON-NLS-1$
            .put("dumpInfoFormat", dumpInfo.actualFormat) //$NON-NLS-1$
            .put("expectedDumpInfoFormat", dumpInfo.expectedFormat) //$NON-NLS-1$
            .put("platformVersion", dumpInfo.platformVersion) //$NON-NLS-1$
            .put("tag", ErrorTags.DUMP_INFO_FORMAT.wire()) //$NON-NLS-1$
            .put("nextStep", "infobase_admin operation=sync_control syncOperation=rebuild_dump_info confirm=true") //$NON-NLS-1$ //$NON-NLS-2$
            .toJson();
    }

    /**
     * One sentence about the dump-info format check, for answers that went ahead: what was
     * compared, what matched, what was overridden, or that nothing has been recorded for this base.
     *
     * @param dumpInfo the reading, or {@code null}
     * @param ignore whether the caller passed {@code ignoreDumpInfoFormat}
     * @return the sentence, or <code>null</code> when there is nothing to say (no file, or no
     *         application of an infobase kind)
     */
    static String describeDumpInfoFormatCheck(DumpInfoProbe.Reading dumpInfo, boolean ignore)
    {
        if (dumpInfo == null || dumpInfo.actualFormat == null)
        {
            return null;
        }
        if (!dumpInfo.mismatch())
        {
            if (dumpInfo.expectedFormat == null)
            {
                if (dumpInfo.notComparedBecause != null)
                {
                    return dumpInfo.notComparedBecause;
                }
                return "not compared: no format has been recorded for this infobase yet (the " //$NON-NLS-1$
                    + "file carries \"" + dumpInfo.actualFormat //$NON-NLS-1$
                    + "\") - rebuild_dump_info records one from this base's own Designer"; //$NON-NLS-1$
            }
            return "matched: the file carries \"" + dumpInfo.expectedFormat //$NON-NLS-1$
                + "\" as this infobase's own Designer writes"; //$NON-NLS-1$
        }
        return ignore
            ? "OVERRIDDEN by ignoreDumpInfoFormat: the file carries \"" + dumpInfo.actualFormat //$NON-NLS-1$
                + "\", this infobase's Designer writes \"" + dumpInfo.expectedFormat //$NON-NLS-1$
                + "\" - expect a FULL configuration load" //$NON-NLS-1$
            : "mismatch: file \"" + dumpInfo.actualFormat + "\", expected \"" //$NON-NLS-1$ //$NON-NLS-2$
                + dumpInfo.expectedFormat + "\""; //$NON-NLS-1$
    }

    /**
     * The refusal an incremental update answers when the store's dump-info copy was recorded for an
     * infobase other than the one this call targets, or {@code null} to go on.
     * <p>
     * An incremental update is decided against that copy, and the copy belongs to the store of one
     * application: an application pointed at another base reads a file describing the base it used
     * to name, so the update would be decided about the wrong database while answering about this
     * one. A full update is not gated - it loads the model into the base it was given and does not
     * read the copy.
     * </p>
     *
     * @param dumpInfo the reading of the stored file, or {@code null}
     * @param fullUpdate whether the caller asked for a full update
     * @return the refusal as a JSON body, or {@code null} to go on
     */
    static String stopOnAnotherInfobase(DumpInfoProbe.Reading dumpInfo, boolean fullUpdate)
    {
        if (fullUpdate || dumpInfo == null || dumpInfo.recorded == null)
        {
            return null;
        }
        if (dumpInfo.recorded.replacedByLoad())
        {
            return stopOnALoadedInfobase(dumpInfo);
        }
        if (dumpInfo.copy == null || !dumpInfo.recorded.describesAnotherInfobaseThan(dumpInfo.copy))
        {
            return null;
        }
        return ToolResult.error("The stored ConfigDumpInfo.xml of this application was written " //$NON-NLS-1$
            + "for infobase \"" + dumpInfo.recorded.identity + "\" while this application now " //$NON-NLS-1$ //$NON-NLS-2$
            + "points at \"" + dumpInfo.copy.identity + "\". An incremental update is decided by " //$NON-NLS-1$ //$NON-NLS-2$
            + "comparing the model against that file, so it would be decided about the " //$NON-NLS-1$
            + "infobase the file describes, not the one this call names - which is how a base " //$NON-NLS-1$
            + "ends up answered as up to date while it does not hold what the model carries. " //$NON-NLS-1$
            + "Nothing was started. Write the file from the base this application points at: " //$NON-NLS-1$
            + "infobase_admin operation=sync_control syncOperation=rebuild_dump_info " //$NON-NLS-1$
            + "projectName=<this project> confirm=true, or pass fullUpdate=true to load the " //$NON-NLS-1$
            + "configuration into this base without reading the file.") //$NON-NLS-1$
            .put("dumpInfoFile", dumpInfo.file) //$NON-NLS-1$
            .put("recordedInfobase", dumpInfo.recorded.identity) //$NON-NLS-1$
            .put("currentInfobase", dumpInfo.copy.identity) //$NON-NLS-1$
            .put("tag", ErrorTags.INFOBASE_CHANGED.wire()) //$NON-NLS-1$
            .put("nextStep", REBUILD_COPY_STEP) //$NON-NLS-1$
            .toJson();
    }

    /**
     * The refusal an incremental update answers when a load of a {@code .dt} has replaced the
     * infobase and the stored copy has not been rewritten since. A full update is not gated: it
     * loads the model into the base and the record written afterwards drops the mark.
     *
     * @param dumpInfo the reading, whose record carries the load
     * @return the refusal as a JSON body
     */
    static String stopOnALoadedInfobase(DumpInfoProbe.Reading dumpInfo)
    {
        InfobaseOutsideChange recorded = dumpInfo.recorded;
        String when = recorded.replacedAt == null ? "an unrecorded time" : recorded.replacedAt; //$NON-NLS-1$
        return ToolResult.error("The infobase was replaced by loading \"" + recorded.replacedBy //$NON-NLS-1$
            + "\" at " + when + ". The stored ConfigDumpInfo.xml still describes what the last " //$NON-NLS-1$ //$NON-NLS-2$
            + "update here left, so an incremental update would be decided against that copy and " //$NON-NLS-1$
            + "could answer that nothing has to be loaded. Nothing was started. Rewrite the copy " //$NON-NLS-1$
            + "from the base: infobase_admin operation=sync_control syncOperation=rebuild_dump_info " //$NON-NLS-1$
            + "projectName=<this project> confirm=true, or pass fullUpdate=true to load the " //$NON-NLS-1$
            + "configuration into this base without reading the copy.") //$NON-NLS-1$
            .put("dumpInfoFile", dumpInfo.file) //$NON-NLS-1$
            .put("loadedFrom", recorded.replacedBy) //$NON-NLS-1$
            .put("loadedAt", when) //$NON-NLS-1$
            .put("tag", ErrorTags.INFOBASE_CHANGED.wire()) //$NON-NLS-1$
            .put("nextStep", REBUILD_COPY_STEP) //$NON-NLS-1$
            .toJson();
    }

    /**
     * The refusal an incremental update answers when the infobase's own dump does not match the
     * stored copy, or when that dump could not be read. {@code null} when the two match.
     * <p>
     * A failed read carries the read's own failure kind. {@code infobaseChanged} is the tag of a
     * difference of content and of a stored copy that cannot be read.
     * </p>
     *
     * @param dumpInfo the stored reading, or {@code null}
     * @param probe what the read of the infobase answered
     * @return the refusal as a JSON body, or {@code null} when the infobase matches the copy
     */
    static String stopWhenTheInfobaseDiffers(DumpInfoProbe.Reading dumpInfo,
        DumpInfoRebuilder.ContentProbe probe)
    {
        if (probe == null || probe.error != null || probe.content == null || !probe.content.known())
        {
            String reason = probe == null ? "the infobase was not read" //$NON-NLS-1$
                : probe.error != null ? probe.error
                    : "the infobase's dump carried no records"; //$NON-NLS-1$
            return ToolResult.error("The infobase's ConfigDumpInfo.xml could not be read, so the " //$NON-NLS-1$
                + "update was not started: " + reason) //$NON-NLS-1$
                .put("tag", tagOfAFailedRead(probe)) //$NON-NLS-1$
                .toJson();
        }
        if (dumpInfo == null || dumpInfo.copy == null || !dumpInfo.copy.known())
        {
            return ToolResult.error("verifyInfobaseContent was asked for, but the stored " //$NON-NLS-1$
                + "ConfigDumpInfo.xml could not be read, so nothing was compared and the update " //$NON-NLS-1$
                + "was not started. Rewrite the copy from the base: infobase_admin " //$NON-NLS-1$
                + "operation=sync_control syncOperation=rebuild_dump_info " //$NON-NLS-1$
                + "projectName=<this project> confirm=true.") //$NON-NLS-1$
                .put("tag", ErrorTags.INFOBASE_CHANGED.wire()) //$NON-NLS-1$
                .put("nextStep", REBUILD_COPY_STEP) //$NON-NLS-1$
                .toJson();
        }
        if (!dumpInfo.copy.contentDiffersFrom(probe.content))
        {
            return null;
        }
        return ToolResult.error("The infobase holds " + probe.content.records //$NON-NLS-1$
            + " records while the stored copy holds " + dumpInfo.copy.records //$NON-NLS-1$
            + ". An incremental update is decided by comparing the model against that copy, so it " //$NON-NLS-1$
            + "would be decided about content the infobase no longer holds. Nothing was started. " //$NON-NLS-1$
            + "Rewrite the copy from the base: infobase_admin operation=sync_control " //$NON-NLS-1$
            + "syncOperation=rebuild_dump_info projectName=<this project> confirm=true, or pass " //$NON-NLS-1$
            + "fullUpdate=true to load the configuration into this base without reading the copy.") //$NON-NLS-1$
            .put("dumpInfoFile", dumpInfo.file) //$NON-NLS-1$
            .put("infobaseRecords", Integer.valueOf(probe.content.records)) //$NON-NLS-1$
            .put("copyRecords", Integer.valueOf(dumpInfo.copy.records)) //$NON-NLS-1$
            .put("tag", ErrorTags.INFOBASE_CHANGED.wire()) //$NON-NLS-1$
            .put("nextStep", REBUILD_COPY_STEP) //$NON-NLS-1$
            .toJson();
    }

    /**
     * The tag a failed read of the infobase carries. A read that names its own kind keeps it; one
     * that names none is a Designer failure. A difference of content is not this case.
     *
     * @param probe the read, or {@code null} when none was made
     * @return the tag
     */
    private static String tagOfAFailedRead(DumpInfoRebuilder.ContentProbe probe)
    {
        if (probe != null && probe.failureKind != null && !probe.failureKind.isEmpty())
        {
            return probe.failureKind;
        }
        return ErrorTags.THICK_CLIENT_FAILED.wire();
    }

    /**
     * The sentence an update carries when the infobase's own dump matched the stored copy.
     *
     * @param probe the read that matched
     * @return the sentence
     */
    static String describeVerifiedMatch(DumpInfoRebuilder.ContentProbe probe)
    {
        return "the infobase's own dump matches the stored copy: " + probe.content.records //$NON-NLS-1$
            + " records"; //$NON-NLS-1$
    }

    /**
     * @return the sentence a full update carries when it was asked to read the infobase and did not
     */
    static String aFullUpdateDoesNotReadTheInfobase()
    {
        return "a full update loads the configuration and does not read the infobase's dump"; //$NON-NLS-1$
    }

    /**
     * @return the sentence a dry run carries when it was asked to read the infobase and did not
     */
    static String aDryRunDoesNotReadTheInfobase()
    {
        return "the infobase itself was not read: a dry run does not start a Designer run"; //$NON-NLS-1$
    }

    /**
     * Joins two check sentences, either of which may be absent.
     *
     * @param first the sentence already chosen, or {@code null}
     * @param second the sentence to add, or {@code null}
     * @return the joined sentence, or {@code null} when both are absent
     */
    static String joinCheck(String first, String second)
    {
        if (second == null || second.isEmpty())
        {
            return first;
        }
        if (first == null || first.isEmpty())
        {
            return second;
        }
        return first + "; " + second; //$NON-NLS-1$
    }

    /**
     * One sentence about the stored copy's base and content for answers that went ahead: what was
     * compared, what matched, which base the copy belongs to, and that nothing has been recorded
     * yet. A copy whose content differs from the record is named rather than passed over - the
     * update is decided against the file, and the caller is the one who can act on that.
     *
     * @param dumpInfo the reading of the stored file, or {@code null}
     * @return the sentence, or {@code null} when there is nothing to say (no file, or no
     *         application of an infobase kind)
     */
    static String describeInfobaseChangeCheck(DumpInfoProbe.Reading dumpInfo)
    {
        if (dumpInfo == null)
        {
            return null;
        }
        // A load is the fact the next incremental update has to hear, including when the copy
        // itself still matches the record: that match is exactly what hides the replacement.
        // Another base stays the stronger fact when both are true, and the branch below names it.
        if (dumpInfo.recorded != null && dumpInfo.recorded.replacedByLoad()
            && (dumpInfo.copy == null || dumpInfo.copy.identity == null
                || !dumpInfo.recorded.describesAnotherInfobaseThan(dumpInfo.copy)))
        {
            return describeALoad(dumpInfo.recorded);
        }
        if (dumpInfo.copy == null)
        {
            return null;
        }
        String records = dumpInfo.copy.records + " records"; //$NON-NLS-1$
        if (dumpInfo.copy.identity == null)
        {
            return dumpInfo.copy.known()
                ? "not compared: this application does not say where its infobase is, so the " //$NON-NLS-1$
                    + "stored copy (" + records + ") cannot be matched to a base" //$NON-NLS-1$
                : null;
        }
        // Said before the content is looked at, and whether or not the copy reads: which base the
        // store belongs to is the stronger fact, and it holds even for a full update, which reads
        // the copy but does not act on it.
        if (dumpInfo.recorded != null && dumpInfo.recorded.known()
            && dumpInfo.recorded.describesAnotherInfobaseThan(dumpInfo.copy))
        {
            return "the stored copy was recorded for infobase \"" + dumpInfo.recorded.identity //$NON-NLS-1$
                + "\" while this application now points at \"" + dumpInfo.copy.identity //$NON-NLS-1$
                + "\" - a full update does not read the copy, an incremental one would be " //$NON-NLS-1$
                + "decided against the wrong base"; //$NON-NLS-1$
        }
        if (!dumpInfo.copy.known())
        {
            return null;
        }
        if (dumpInfo.recorded == null || !dumpInfo.recorded.known())
        {
            return "not compared: no copy has been recorded for this base yet - the file carries " //$NON-NLS-1$
                + records + ", and an update that finishes records what it leaves"; //$NON-NLS-1$
        }
        if (dumpInfo.recorded.contentDiffersFrom(dumpInfo.copy))
        {
            return "the stored copy is not the one the last update here left: " //$NON-NLS-1$
                + (dumpInfo.recorded.records < 0 ? "an unknown number of records" //$NON-NLS-1$
                    : dumpInfo.recorded.records + " records") //$NON-NLS-1$
                + " then, " + records + " now - an update before launch or another writer " //$NON-NLS-1$ //$NON-NLS-2$
                + "rewrote it, and this update is decided against the file as it is"; //$NON-NLS-1$
        }
        return "matched: " + records + ", the content the last update here left"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The sentence that names a load recorded on the store's copy.
     *
     * @param recorded the record that carries the load
     * @return the sentence
     */
    static String describeALoad(InfobaseOutsideChange recorded)
    {
        String when = recorded.replacedAt == null ? "an unrecorded time" : recorded.replacedAt; //$NON-NLS-1$
        return "the infobase was replaced by loading \"" + recorded.replacedBy + "\" at " + when //$NON-NLS-1$ //$NON-NLS-2$
            + " - the stored copy still describes what the last update here left, so an " //$NON-NLS-1$
            + "incremental update would be decided against that copy. " //$NON-NLS-1$
            + REBUILD_COPY_STEP + " rewrites the copy from the base, or pass fullUpdate=true"; //$NON-NLS-1$
    }

    /**
     * Records which infobase the store's copy now belongs to and what it holds, after an update
     * this server ran has left it there.
     * <p>
     * Read back rather than remembered from the reading taken before the update: the platform
     * rewrites the copy while it works, so what the next update will be decided against is the file
     * as it is now. Called after the update has finished, so a copy written halfway through a
     * failed run is not recorded as one this server left. An unreadable copy is not a reason to
     * keep a load mark: the update that just finished loaded the model into the base, so the mark
     * is cleared and the other keys stay.
     * </p>
     *
     * @param infobaseProject the project that owns the infobase - the parent, for an extension
     * @param application the application whose infobase was updated
     * @return why the record could not be written, or {@code null} when there was nothing to record
     *         or the record was written
     */
    static String recordTheCopy(IProject infobaseProject, IApplication application)
    {
        if (!(application instanceof IInfobaseApplication))
        {
            return null;
        }
        InfobaseReference infobase = ((IInfobaseApplication)application).getInfobase();
        if (infobase == null || infobase.getUuid() == null)
        {
            return null;
        }
        java.nio.file.Path stored =
            ru.aiedt.mcp.server.support.SyncBaseline.dumpInfoFile(infobaseProject,
                infobase.getUuid().toString());
        return recordTheCopy(stored, InfobaseIdentity.of(infobase));
    }

    /**
     * Records the store's copy as it is after an update, and names which record stayed when that
     * fails.
     * <p>
     * Two failures leave two different records behind. A copy that does not read has only a
     * load mark to clear; when the clear fails, the mark stays and the next incremental update
     * refuses on it. A copy that reads is written as the new record; when that fails, the answer
     * names what the record left behind makes of the next incremental update.
     * </p>
     *
     * @param stored the store's {@code ConfigDumpInfo.xml}
     * @param identity the base the copy belongs to, or {@code null}
     * @return the sentence naming the record that stayed and why, or {@code null} when there was
     *         nothing to record or the record was written
     */
    static String recordTheCopy(java.nio.file.Path stored, String identity)
    {
        InfobaseOutsideChange copy = InfobaseOutsideChange.copyOf(stored, identity);
        if (!copy.known())
        {
            // A copy that does not read cannot be recorded as this update's. A load mark on the
            // record would still stop the next incremental update, so it is cleared; a record
            // with no mark is left as it was.
            String notCleared =
                InfobaseOutsideChange.clearTheLoad(InfobaseOutsideChange.recordFileOf(stored));
            return notCleared == null ? null
                : "the load mark on the stored dump-info record of this base could not be " //$NON-NLS-1$
                    + "cleared after the update, so the next incremental update still refuses on " //$NON-NLS-1$
                    + "it: " + notCleared; //$NON-NLS-1$
        }
        try
        {
            copy.writeTo(InfobaseOutsideChange.recordFileOf(stored));
            return null;
        }
        catch (Exception | LinkageError cannotWrite)
        {
            return "the stored dump-info copy of this base could not be recorded after the " //$NON-NLS-1$
                + "update; " + whatTheRecordLeft( //$NON-NLS-1$
                    InfobaseOutsideChange.read(InfobaseOutsideChange.recordFileOf(stored)))
                + ": " + cannotWrite; //$NON-NLS-1$
        }
    }

    /**
     * What the record that stayed beside the copy makes of the next incremental update.
     *
     * @param left the record as it is on disk after the failed write
     * @return the clause naming it
     */
    static String whatTheRecordLeft(InfobaseOutsideChange left)
    {
        if (left.replacedByLoad())
        {
            return "the record left behind still carries its load mark, so the next incremental " //$NON-NLS-1$
                + "update refuses on it"; //$NON-NLS-1$
        }
        if (!left.known())
        {
            return "no recorded content is left, so the next update has nothing to compare the " //$NON-NLS-1$
                + "copy with"; //$NON-NLS-1$
        }
        return "the record the previous update left stays, and the next update compares the " //$NON-NLS-1$
            + "copy with it"; //$NON-NLS-1$
    }

    /**
     * An execution context carrying the active shell.
     * <p>
     * The update is given one, because it wants a shell for any modal it raises. A probe is not:
     * it raises none, and nothing else it reads asks for a shell.
     * </p>
     * <p>
     * The wait for the UI thread is the bounded one {@link ApplicationUpdater} uses: a UI thread
     * held by a modal dialog costs that wait, and the update goes on without a shell.
     * </p>
     *
     * @return the context, carrying a shell when the workbench has one
     */
    static ExecutionContext contextWithActiveShell()
    {
        return ApplicationUpdater.buildExecutionContext(ApplicationUpdater.SHELL_WAIT_MS);
    }

    /**
     * Builds the Pending body returned when the wait budget runs out before the update finishes.
     *
     * @param runKey the key to resume with
     * @param entry the in-flight update
     * @param projectName the project, or {@code null} to omit
     * @param timeoutMs how long was waited
     * @return a JSON Pending body
     */
    private static String buildPendingJson(String runKey, PendingWorkRegistry.PendingEntry entry, String projectName,
        long timeoutMs)
    {
        ToolResult body = ToolResult.success()
            .put("operation", NAME) //$NON-NLS-1$
            .put("status", "Pending") //$NON-NLS-1$ //$NON-NLS-2$
            .put(ru.aiedt.mcp.server.support.PendingEnvelope.MARK, true)
            .put("runKey", runKey) //$NON-NLS-1$
            .put("elapsedMs", entry.elapsedMs()) //$NON-NLS-1$
            .put("waitedMs", timeoutMs) //$NON-NLS-1$
            .put("hint", "Update still running. Re-invoke this tool with runKey=\"" //$NON-NLS-1$ //$NON-NLS-2$
                + runKey + "\" to keep waiting (or resend the same params - they yield the same " //$NON-NLS-1$
                + "runKey). Add cancel=true alongside the runKey to stop tracking it."); //$NON-NLS-1$
        if (projectName != null)
        {
            body.put("projectName", projectName); //$NON-NLS-1$
        }
        return body.toJson();
    }

    /**
     * The worker: resolves the application and runs the update. Runs possibly off the HTTP thread.
     * <p>
     * A successful return does not mean the database is fully updated - only that the call came back
     * without error. The result says so explicitly via {@code updateComplete} so a caller does not read
     * a bare {@code success:true} as "done".
     * </p>
     *
     * @param projectName the project
     * @param requestedApplicationId the application id, or null/empty to resolve the default -
     *            the project's own, else the one belonging to the configuration it extends
     * @param fullUpdate full vs incremental
     * @param autoRestructure whether EDT may restructure
     * @param autoFreeClients whether to free held clients first
     * @param ignoreBranchBinding whether to go ahead when the branch names another application
     * @param skipValidation whether to skip the checks that refuse what the infobase would refuse
     * @param bypassedCheckIds the pre-export check ids this call knowingly lets through
     * @param checkOnly whether to answer what an update would face and start nothing. Reached only
     *            from the caller's thread - a probe is never a tracked run, see {@link #runOrAnswer}
     * @param protectData whether the update stops for a restructure that would delete data
     * @param acceptDataLoss whether the caller accepted that loss up front
     * @param bypassedOut receives the findings the caller let through, for the answer to name
     * @param params the full call, for the refreshWorkspace flag
     * @param entry the run this update belongs to, or <code>null</code> for a probe, which is
     *            answered on the caller's thread and is not a run
     * @param scope the holder that receives the base project once the update resolves through it;
     *            every return of this method passes through its {@link UpdateScope#decorate}
     *            wrapper at the call site, and so does a failure this method answers - an
     *            exception or a linkage error. Any other Error escapes the wrapper, deliberately
     * @return a JSON result body
     */
    String updateDatabase(String projectName, String requestedApplicationId, boolean fullUpdate,
        boolean autoRestructure, boolean autoFreeClients, boolean ignoreBranchBinding,
        boolean skipValidation, List<String> bypassedCheckIds, boolean checkOnly, boolean protectData,
        boolean acceptDataLoss, List<Map<String, Object>> bypassedOut, Map<String, String> params,
        PendingWorkRegistry.PendingEntry entry, UpdateScope scope)
    {
        ExportScanOutcome scanOutcome = exportScanBefore(projectName, skipValidation, checkOnly,
            bypassedCheckIds, DatabaseUpdater::refuseWhatTheInfobaseWillRefuse);
        if (scanOutcome.refusal != null)
        {
            return scanOutcome.refusal;
        }
        bypassedOut.addAll(scanOutcome.bypassed);
        String applicationId = requestedApplicationId;

        // Populated by auto-free so both success and error paths can report what was stopped.
        List<Map<String, Object>> freedClients = null;
        SyncFlowReading syncFlow = null;
        // Held across the whole attempt and released in the finally below, so a throw halfway
        // through an update does not leave a claim behind. A claim outliving its work would be
        // cleared as stale only when this whole EDT went away.
        MonopolyLock infobaseClaim = null;
        // Whoever owns the infobase - the project asked about and, for an extension, its parent.
        // Declared out here so a failure can name who is holding the base, which is the one thing
        // the platform error never says.
        Set<String> ownerNames = new LinkedHashSet<>();
        try
        {
            IProject project = ProjectResolver.resolve(projectName);
            if (project == null)
            {
                return ProjectResolver.notFound(projectName).toJson();
            }

            IApplicationManager appManager = applicationManager();
            if (appManager == null)
            {
                return ToolResult.error("The IApplicationManager service is currently unavailable").toJson(); //$NON-NLS-1$
            }

            // An extension project has no infobase of its own - it shares the one belonging
            // to the configuration it extends, and updating that infobase is what carries
            // the extension's code into it. Asked of the extension alone, this answered "no
            // application found", which reads as "cannot be done" and sent callers down a
            // hand-run export / unpack / substitute / repack / install cycle to get an
            // extension's current module into the base.
            boolean named = applicationId != null && !applicationId.isEmpty();
            Optional<IApplication> appOpt =
                named ? appManager.getApplication(project, applicationId) : defaultApplication(appManager, project);
            IProject infobaseProject = project;
            boolean viaParent = false;
            if (!appOpt.isPresent())
            {
                IProject parent = parentProjectOf(project);
                if (parent != null && parent.exists() && parent.isOpen())
                {
                    Optional<IApplication> parentApp =
                        named ? appManager.getApplication(parent, applicationId)
                            : defaultApplication(appManager, parent);
                    if (parentApp.isPresent())
                    {
                        appOpt = parentApp;
                        infobaseProject = parent;
                        viaParent = true;
                        // From this point every return of this call goes through the one wrapper in
                        // the execute() lambda; no return path can lose the scope.
                        scope.viaParent(projectName, parent.getName());
                    }
                }
            }
            if (!appOpt.isPresent())
            {
                return ToolResult.error(named
                    ? "No application found for: " + applicationId //$NON-NLS-1$
                        + ". Call get_applications to list valid application IDs." //$NON-NLS-1$
                    : "No application to update: " + projectName + " has none, and neither does the " //$NON-NLS-1$ //$NON-NLS-2$
                        + "configuration it extends (if it extends one). Call get_applications to see " //$NON-NLS-1$
                        + "what is available, or name a launchConfigurationName.").toJson(); //$NON-NLS-1$
            }
            if (!named)
            {
                applicationId = appOpt.get().getId();
            }
            // The launches that matter belong to whoever owns the infobase. For an extension routed
            // to its parent that is the parent's name, and filtering by the extension's alone would
            // have quietly matched nothing on the very path the fallback opened.
            ownerNames.add(projectName);
            ownerNames.add(infobaseProject.getName());
            if (viaParent)
            {
                Activator.logInfo("update_database: " + project.getName() //$NON-NLS-1$
                    + " is an extension project and has no infobase; updating the one of its " //$NON-NLS-1$
                    + "parent, " + infobaseProject.getName()); //$NON-NLS-1$
            }

            IApplication application = appOpt.get();

            // The stored ConfigDumpInfo.xml tells the platform's Designer what the last
            // synchronization left behind, and the platform reads it from disk on every
            // dump-files. A file of a format this platform does not understand makes it answer
            // FullDump and the update silently becomes a full load - so the format is compared
            // BEFORE anything is asked of the infobase, while the reason is still readable here.
            DumpInfoProbe.Reading dumpInfo =
                readDumpInfoProbe(infobaseProject, application);
            boolean ignoreDumpInfoFormat =
                JsonUtils.extractBooleanArgument(params, "ignoreDumpInfoFormat", false); //$NON-NLS-1$ //$NON-NLS-2$
            boolean verifyContent =
                JsonUtils.extractBooleanArgument(params, "verifyInfobaseContent", false); //$NON-NLS-1$ //$NON-NLS-2$
            if (checkOnly)
            {
                // Answered here, and only here: the probe reaches this method on the caller's
                // thread, never as a tracked run - see runOrAnswer. What it reads is the state and,
                // if asked, a refresh; what it must not read is the readiness check, which
                // synchronizes with the infobase. The infobase's own dump is among what it must
                // not read: a dry run starts no Designer run, and the answer says so.
                return whatAnUpdateWouldFace(appManager, application,
                    refreshForProbe(params, project, infobaseProject), applicationId, projectName,
                    viaParent, infobaseProject.getName(), dumpInfo, ignoreDumpInfoFormat,
                    verifyContent);
            }
            String formatStop = passTheFormatGate(appManager, application, dumpInfo,
                ignoreDumpInfoFormat, () -> null);
            if (formatStop != null)
            {
                return formatStop;
            }
            // Read in the same pass as the format and checked after it: a foreign format is a fact
            // about the file's shape and is answered first, while this is a fact about WHICH base
            // the file describes. Both stand before the workspace refresh and before anything is
            // asked of the infobase, so a refusal leaves the base and the model as they were.
            String infobaseStop = stopOnAnotherInfobase(dumpInfo, fullUpdate);
            if (infobaseStop != null)
            {
                return infobaseStop;
            }
            // After the mark and the other-base gate, and before this update claims the infobase:
            // the read takes that claim itself, releases the infobase, runs the same dump-info-only
            // Designer path a rebuild uses, and gives the claim back. A full update does not read
            // the copy, so it does not read the infobase either.
            String verificationLine = null;
            if (verifyContent)
            {
                if (fullUpdate)
                {
                    verificationLine = aFullUpdateDoesNotReadTheInfobase();
                }
                else
                {
                    DumpInfoRebuilder.ContentProbe probe = DumpInfoRebuilder.readInfobaseContentViaEdt(
                        infobaseProject.getName(), applicationId, CONTENT_VERIFY_TIMEOUT_MS);
                    String contentStop = stopWhenTheInfobaseDiffers(dumpInfo, probe);
                    if (contentStop != null)
                    {
                        return contentStop;
                    }
                    verificationLine = describeVerifiedMatch(probe);
                }
            }

            boolean refreshWorkspace =
                JsonUtils.extractBooleanArgument(params, "refreshWorkspace", true); //$NON-NLS-1$
            JsonObject workspaceRefresh = null;
            if (refreshWorkspace)
            {
                // Files written outside this server - a file tool, git checkout, a pull - are
                // invisible to the model until the workspace hears about them, and the update
                // decision right below is made against the model. Reported, never silent: 0 means
                // the model already matched the disk, a number names how much this call picked up.
                workspaceRefresh = refreshFromDisk(project, infobaseProject);
            }

            // The data-loss decision, and the place it is taken: after the model has been re-read
            // from disk, so the comparison is against what the update would carry, and before
            // anything is claimed or stopped, so a refusal leaves the base exactly as it was. The
            // deletion is read from the base's own baseline rather than from the platform's
            // confirmation window - see DataLossPlan for why the window cannot name it.
            DataLossPlan.Plan dataLoss =
                readDataLossPlan(infobaseProject, project, application, protectData);
            String dataLossStop = passTheDataLossGate(dataLoss, protectData, acceptDataLoss,
                () -> null);
            if (dataLossStop != null)
            {
                return dataLossStop;
            }

            ApplicationUpdateState stateBefore = appManager.getUpdateState(application);
            if (stateBefore == ApplicationUpdateState.BEING_UPDATED)
            {
                return ToolResult.error("This application has an update already in progress - wait for it to finish.").toJson(); //$NON-NLS-1$
            }

            // The branch says which infobase belongs to this work. Checked BEFORE anything is
            // claimed or freed, because the whole point is to stop short of touching the wrong one
            // - an update that restructures tables is not a thing anybody undoes.
            String branchRefusal =
                branchMismatch(project, infobaseProject, applicationId, ignoreBranchBinding);
            if (branchRefusal != null)
            {
                ToolResult wrongBase = ToolResult.error(branchRefusal);
                wrongBase.put("applicationId", applicationId); //$NON-NLS-1$
                wrongBase.put("projectName", projectName); //$NON-NLS-1$
                return wrongBase.toJson();
            }

            // A neighbouring EDT updating the SAME infobase is the collision this catches. EDT's own
            // BEING_UPDATED state is per-instance and says nothing about the process next door; what
            // that looks like without a claim is a platform error about a locked configuration, or a
            // wait that ends in a timeout - neither of which names anybody.
            String infobaseIdentity = InfobaseIdentity.of(application);
            // claim, not take: take discards which side the refusal came from, and this path is
            // the one that reported "another AI-EDT instance is working on this infobase" about
            // an update THIS instance had left holding the lock.
            MonopolyLock.Claim infobaseAttempt =
                MonopolyLock.claim(infobaseIdentity, "update_database"); //$NON-NLS-1$
            java.util.Optional<MonopolyLock> claim = infobaseAttempt.granted()
                ? java.util.Optional.of(infobaseAttempt.held) : java.util.Optional.empty();
            infobaseClaim = claim.orElse(null);
            if (infobaseIdentity != null && claim.isEmpty())
            {
                // The sentence comes from the attempt, which is the only thing that knows WHICH
                // side refused. Naming a neighbour when the holder is this instance is what the
                // field report quoted, and it sent the reader looking for a process next door.
                boolean ours = MonopolyLock.isHeldByThisInstance(infobaseAttempt.heldBy);
                ToolResult taken = ToolResult.error(infobaseAttempt.refusal());
                if (ours)
                {
                    taken.put("heldByThisInstance", Boolean.TRUE); //$NON-NLS-1$
                }
                taken.put("tag", ErrorTags.BUSY.wire()); //$NON-NLS-1$
                taken.put("applicationId", applicationId); //$NON-NLS-1$
                putHolders(taken, applicationId, ownerNames);
                return taken.toJson();
            }

            // The platform's own flag for "a synchronization flow is working on this infobase
            // right now", read under the claim so the answer belongs to this update. A flow that
            // is already running meets the update inside EDT as a lock error that names nobody;
            // here the refusal still can. The read is a snapshot: a flow begun after it does not
            // stop the update, and the operation description says so.
            syncFlow = probeSyncFlowActive(
                () -> ServiceAccess.get(IInfobaseSynchronizationStateManager.class), application);
            String syncFlowStop = passTheSyncFlowGate(syncFlow, applicationId, () -> null);
            if (syncFlowStop != null)
            {
                return syncFlowStop;
            }

            ApplicationUpdateType updateType =
                fullUpdate ? ApplicationUpdateType.FULL : ApplicationUpdateType.INCREMENTAL;

            ExecutionContext context = contextWithActiveShell();

            Activator.logInfo("Applying database update - project=" + projectName //$NON-NLS-1$
                + ", app=" + applicationId //$NON-NLS-1$
                + ", type=" + updateType //$NON-NLS-1$
                + ", autoRestructure=" + autoRestructure); //$NON-NLS-1$

            IProgressMonitor monitor = new NullProgressMonitor();

            // Freeing the infobase before the update: stop this application's own EDT-tracked
            // runtime-client launches so a running client cannot hold the lock and fail the update.
            // terminate() is async, so each stop is waited out (bounded) before the update runs.
            if (autoFreeClients)
            {
                freedClients = freeClientsForApplication(applicationId, ownerNames);
                if (appManager.getUpdateState(application) == ApplicationUpdateState.BEING_UPDATED)
                {
                    ToolResult busy = ToolResult.error("The application flipped to BEING_UPDATED while " //$NON-NLS-1$
                        + "clients were being freed automatically (a concurrent update is running). The freed clients are listed; " //$NON-NLS-1$
                        + "retry once that update finishes."); //$NON-NLS-1$
                    busy.put("applicationId", applicationId); //$NON-NLS-1$
                    busy.put("autoFreeClients", true); //$NON-NLS-1$
                    busy.put("freedClients", freedClients); //$NON-NLS-1$
                    putHolders(busy, applicationId, ownerNames);
                    return busy.toJson();
                }
            }

            // Asked again, right here. Between the guard above and this line the call opens a
            // shell, may wait on the interface, and stops running clients one by one - seconds at
            // best, and on a large configuration considerably more. A branch checked out in that
            // window would have been checked against a state that no longer holds, and what the
            // guard exists to prevent is precisely the update that restructures the wrong infobase.
            // Cheap to ask, and the only moment where the answer is still true when it matters.
            String branchChanged =
                branchMismatch(project, infobaseProject, applicationId, ignoreBranchBinding);
            if (branchChanged != null)
            {
                ToolResult switched = ToolResult.error("The branch changed while this update was "
                    + "being prepared, and now says another infobase. " + branchChanged);
                switched.put("applicationId", applicationId); //$NON-NLS-1$
                switched.put("projectName", projectName); //$NON-NLS-1$
                switched.put("freedClients", freedClients); //$NON-NLS-1$
                switched.put("branchRecheckedBeforeUpdate", true); //$NON-NLS-1$
                return switched.toJson();
            }

            // The launch boundary. Past this line the work is inside a blocking platform call with
            // no budget: a cancel arriving later cannot pull it out, and the answer says so
            // (STILL_RUNNING). A cancel that arrived earlier raised the flag, and here it keeps the
            // call from starting at all - which is what makes cancelling an update mean something
            // before the base is touched.
            if (entry != null && !entry.claimTheLaunch())
            {
                ToolResult cancelled = ToolResult.error(cancelledBeforeTheLaunch(freedClients));
                cancelled.put("tag", ErrorTags.CANCELLED.wire()); //$NON-NLS-1$
                cancelled.put("projectName", projectName); //$NON-NLS-1$
                cancelled.put("applicationId", applicationId); //$NON-NLS-1$
                if (freedClients != null)
                {
                    cancelled.put("freedClients", freedClients); //$NON-NLS-1$
                }
                return cancelled.toJson();
            }

            ApplicationUpdateState stateAfter =
                appManager.update(application, updateType, context, monitor);
            if (stateAfter == ApplicationUpdateState.BEING_UPDATED)
            {
                stateAfter = awaitUpdateEnd(appManager, application);
            }

            // update() can hand back BEING_UPDATED: the work goes on inside EDT after this call
            // returns. Releasing the claim then would announce the infobase free while it is being
            // restructured, and the neighbour that took it next would meet the platform's own lock
            // instead of our answer - which is the confusion this claim exists to remove. So the
            // claim is held until the state leaves BEING_UPDATED, or until waiting stops being
            // reasonable. Bounded, because a claim held forever is the other failure.
            String stillUpdating = null;
            if (stateAfter == ApplicationUpdateState.BEING_UPDATED)
            {
                stillUpdating = "The update was still running after " //$NON-NLS-1$
                    + (BEING_UPDATED_WAIT_MS / 1000) + " seconds of waiting, and the claim on " //$NON-NLS-1$
                    + "this infobase has been released. Another instance may now take it while " //$NON-NLS-1$
                    + "EDT is still working - check the state before starting anything else."; //$NON-NLS-1$
            }

            boolean updateComplete = stateAfter == ApplicationUpdateState.UPDATED;
            // The record of the copy is written only by an update that finished: the platform
            // rewrites the file while it works, and a run that ended in another state may have left
            // half of its own dump there. A failure to record is named in the answer rather than
            // thrown - the update itself has already happened.
            String recordFailure = updateComplete ? recordTheCopy(infobaseProject, application) : null;
            ToolResult result = ToolResult.success()
                .put("project", projectName) //$NON-NLS-1$
                .put("applicationId", applicationId) //$NON-NLS-1$
                .put("applicationName", application.getName()) //$NON-NLS-1$
                .put("updateType", updateType.name()) //$NON-NLS-1$
                .put("stateBefore", stateBefore.name()) //$NON-NLS-1$
                .put("stateAfter", stateAfter.name()) //$NON-NLS-1$
                .put("updateComplete", updateComplete); //$NON-NLS-1$

            // An answer must not imply protection it did not have. A claim that could not be
            // written still lets the work through - deliberately - but saying nothing about it
            // reports a guarded update where none was guarded.
            if (infobaseClaim != null && infobaseClaim.unprotectedReason() != null)
            {
                result.put("withoutCrossProcessClaim", infobaseClaim.unprotectedReason()); //$NON-NLS-1$
            }

            // What the pre-flight comparison found, said in the same answer the update answers
            // with: the file it read, how many records it compared, and the addresses it named.
            putDataLossCheck(result, dataLoss, protectData, acceptDataLoss);

            // A flow check that could not be made is said rather than passed over - the answer
            // must not read as an update that looked for a running synchronization when it did not.
            putSyncFlowCheck(result, syncFlow);

            if (stillUpdating != null)
            {
                result.put("stillUpdating", stillUpdating); //$NON-NLS-1$
            }

            // The scope fields (infobaseProject, updateScope, scopeWarning, viaParentProject) are
            // added by the UpdateScope wrapper over this answer at the execute() call site.

            // The check that stood before the update: matched, overridden, or without an
            // expectation for this platform. Named only when there was a file to compare - a
            // store without a dump-info file is EDT's own state to report, not this update's.
            String formatCheckLine = describeDumpInfoFormatCheck(dumpInfo, ignoreDumpInfoFormat);
            if (formatCheckLine != null)
            {
                result.put("dumpInfoFormatCheck", formatCheckLine); //$NON-NLS-1$
            }

            // Which base the file the update was decided against belongs to, and what it held: the
            // same check the refusal above stands on, said in the answer of an update that went
            // through - a caller is owed the fact that the update was decided about this base.
            String changeCheckLine = joinCheck(describeInfobaseChangeCheck(dumpInfo), verificationLine);
            if (changeCheckLine != null)
            {
                result.put("infobaseChangeCheck", changeCheckLine); //$NON-NLS-1$
            }
            if (recordFailure != null)
            {
                // Said rather than passed over: the record that stayed shapes the next update.
                result.put("infobaseChangeRecord", recordFailure); //$NON-NLS-1$
            }

            if (updateComplete)
            {
                result.put("message", "Database update finished successfully"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            else if (stateAfter == ApplicationUpdateState.BEING_UPDATED)
            {
                result.put("message", "Update is still running"); //$NON-NLS-1$ //$NON-NLS-2$
                result.put("updateIncomplete", "The update call returned before finishing " //$NON-NLS-1$ //$NON-NLS-2$
                    + "(stateAfter=BEING_UPDATED). The infobase might not yet match the " //$NON-NLS-1$
                    + "configuration - verify the application state with get_applications before " //$NON-NLS-1$
                    + "trusting it."); //$NON-NLS-1$
            }
            else
            {
                // An update that was required and did not reach UPDATED is a failed update, not a
                // successful call with a footnote. The platform refuses inside the run without
                // throwing - the state is the only programmatic sign it leaves, and its own text
                // goes to the workspace log. Measured 15.09 on a real configuration: the caller was
                // left polling a run that had already been refused.
                ToolResult refusal = ToolResult.error("The database was not updated: the update " //$NON-NLS-1$
                    + "ended in state " + stateAfter.name() + " rather than UPDATED. The platform " //$NON-NLS-1$ //$NON-NLS-2$
                    + "refuses inside the run without raising an error, and its own wording is in " //$NON-NLS-1$
                    + "the workspace log (.metadata/.log) - read it there for the reason.")
                    .put("project", projectName) //$NON-NLS-1$
                    .put("applicationId", applicationId) //$NON-NLS-1$
                    .put("applicationName", application.getName()) //$NON-NLS-1$
                    .put("updateType", updateType.name()) //$NON-NLS-1$
                    .put("stateBefore", stateBefore.name()) //$NON-NLS-1$
                    .put("stateAfter", stateAfter.name()) //$NON-NLS-1$
                    .put("updateComplete", Boolean.FALSE); //$NON-NLS-1$
                putDataLossCheck(refusal, dataLoss, protectData, acceptDataLoss);
                putSyncFlowCheck(refusal, syncFlow);
                if (stillUpdating != null)
                {
                    refusal.put("claimReleased", stillUpdating); //$NON-NLS-1$
                }
                return refusal.toJson();
            }

            if (autoFreeClients)
            {
                result.put("autoFreeClients", true); //$NON-NLS-1$
                result.put("freedClients", freedClients); //$NON-NLS-1$
            }
            if (workspaceRefresh != null)
            {
                result.put("workspaceRefresh", workspaceRefresh); //$NON-NLS-1$
            }

            return result.toJson();
        }
        catch (ApplicationException e)
        {
            Activator.logError("Failed to update database for application: " + applicationId, e); //$NON-NLS-1$

            ToolResult errorResult = ToolResult.error("Could not update the database: " + e.getMessage()); //$NON-NLS-1$
            errorResult.put("applicationId", applicationId); //$NON-NLS-1$
            errorResult.put("projectName", projectName); //$NON-NLS-1$
            putCauseChain(errorResult, e);
            if (autoFreeClients && freedClients != null)
            {
                errorResult.put("autoFreeClients", true); //$NON-NLS-1$
                errorResult.put("freedClients", freedClients); //$NON-NLS-1$
            }
            putHolders(errorResult, applicationId, ownerNames);
            putSyncFlowCheck(errorResult, syncFlow);
            return errorResult.toJson();
        }
        catch (Exception | LinkageError e)
        {
            // LinkageError as well, as the other reads of this class catch it: a platform bundle
            // class that failed to link is a state of this runtime the caller can act on, and
            // left to escape it reached the caller as the registry's bare failedInBackground
            // answer - without the scope the update had already recorded. Any other Error is not
            // caught: memory, stack and a failed platform assertion are the runtime's to raise,
            // and dressed as a tool answer they would hide the one thing the caller could act on.
            Activator.logError("Unhandled exception while updating the database", e); //$NON-NLS-1$
            ToolResult errorResult = ToolResult.error("Unexpected failure: " + e.getMessage()); //$NON-NLS-1$
            putCauseChain(errorResult, e);
            if (autoFreeClients && freedClients != null)
            {
                errorResult.put("autoFreeClients", true); //$NON-NLS-1$
                errorResult.put("freedClients", freedClients); //$NON-NLS-1$
            }
            putHolders(errorResult, applicationId, ownerNames);
            putSyncFlowCheck(errorResult, syncFlow);
            return errorResult.toJson();
        }
        finally
        {
            if (infobaseClaim != null)
            {
                infobaseClaim.close();
            }
        }
    }

    /** How many findings an answer lists when the scan holds more; the count stays the full one. */
    private static final int LISTED_FINDINGS_LIMIT = 25;

    /**
     * The export scan an update runs before it writes, or nothing for a dry run or a skipped scan.
     * <p>
     * A dry run answers from what the environment already holds. The scan walks the whole
     * project, so a dry run does not run it and names it in {@code notCheckedInDryRun} instead.
     * </p>
     *
     * @param projectName the project about to be written to an infobase.
     * @param skip whether the caller asked to go ahead unchecked.
     * @param probe whether this call is a dry run.
     * @param bypassedCheckIds the check ids the caller knowingly lets through; may be empty.
     * @param scan the scan to run, {@link #refuseWhatTheInfobaseWillRefuse} outside tests.
     * @return the scan's outcome; its refusal is <code>null</code> to go ahead
     */
    static ExportScanOutcome exportScanBefore(String projectName, boolean skip, boolean probe,
        List<String> bypassedCheckIds, ExportScanRunner scan)
    {
        if (skip || probe)
        {
            // A dry run answers from what the environment already holds, and a skipped scan was
            // the caller's own decision: neither leaves a finding to report.
            return ExportScanOutcome.proceed();
        }
        return scan.run(projectName,
            bypassedCheckIds == null ? List.of() : bypassedCheckIds);
    }

    /** One pre-update export scan: the project, and the check ids the caller lets through. */
    interface ExportScanRunner
    {
        /**
         * Scans one project.
         *
         * @param projectName the project about to be written to an infobase
         * @param bypassedCheckIds the check ids the caller lets through, possibly empty
         * @return the scan's outcome
         */
        ExportScanOutcome run(String projectName, List<String> bypassedCheckIds);
    }

    /** What a pre-update scan answered: a refusal to return, or the findings the caller let through. */
    static final class ExportScanOutcome
    {
        /** The refusal as a JSON body; <code>null</code> to go ahead. */
        final String refusal;

        /** Findings whose check id the caller let through, in scan order. */
        final List<Map<String, Object>> bypassed;

        ExportScanOutcome(String refusal, List<Map<String, Object>> bypassed)
        {
            this.refusal = refusal;
            this.bypassed = bypassed == null ? List.of() : List.copyOf(bypassed);
        }

        /** Going ahead with nothing bypassed. */
        static ExportScanOutcome proceed()
        {
            return new ExportScanOutcome(null, List.of());
        }

        /** A refusal that lets nothing through - the scan itself was the thing that stopped. */
        static ExportScanOutcome refusal(String body)
        {
            return new ExportScanOutcome(body, List.of());
        }
    }

    /**
     * Stops an update the platform is going to refuse anyway, while the reason is still readable.
     * <p>
     * The scan exists for defects that pass every check EDT runs and then break the platform. Until
     * now nothing called it before an update: the caller learned of the defect from the platform, in
     * the platform's words, naming a file the project does not have - and on the measured case not
     * even that, because the update did not return and the answer was a timeout.
     * </p>
     * <p>
     * Opting out is the caller naming the check ids it knows are not part of its task, or - as the
     * last resort - skipping the scan whole. A scan that CANNOT run also blocks, for the same
     * reason it blocks the dump: a guard that did not run has cleared nothing.
     * </p>
     *
     * @param projectName the project about to be written to an infobase.
     * @param bypassedCheckIds the check ids the caller lets through; may be empty.
     * @return the scan's outcome; its refusal is <code>null</code> to go ahead
     */
    private static ExportScanOutcome refuseWhatTheInfobaseWillRefuse(String projectName,
        List<String> bypassedCheckIds)
    {
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            // Not this guard's business: the caller below reports an unknown project properly.
            return ExportScanOutcome.proceed();
        }
        boolean bypassing = bypassedCheckIds != null && !bypassedCheckIds.isEmpty();
        ValidateForExportTool.ExportScan scan;
        try
        {
            // With ids to let through, the whole list is read. A truncated window cannot prove
            // the findings outside it are all named, and letting an update through on a partial
            // reading is exactly the silent bypass this argument must never become.
            scan = new ValidateForExportTool().scanForExport(project, null, null,
                bypassing ? Integer.MAX_VALUE : LISTED_FINDINGS_LIMIT);
        }
        catch (RuntimeException | LinkageError cannotScan)
        {
            return ExportScanOutcome.refusal(ToolResult.error(
                "The pre-update scan could not run, so nothing vouches for this " //$NON-NLS-1$
                    + "project: " + cannotScan + ". Run validate_for_export to see it in full, or pass " //$NON-NLS-1$
                    + "skipValidation=true to update unchecked.").toJson()); //$NON-NLS-1$
        }
        if (scan.error != null)
        {
            return ExportScanOutcome.refusal(ToolResult.error(
                "The pre-update scan could not complete, so nothing vouches for " //$NON-NLS-1$
                    + "this project: " + scan.error + ". Run validate_for_export to see it in full, or " //$NON-NLS-1$
                    + "pass skipValidation=true to update unchecked.").toJson()); //$NON-NLS-1$
        }
        if (scan.findingsCount == 0)
        {
            return ExportScanOutcome.proceed();
        }
        return classifyScan(scan, bypassedCheckIds);
    }

    /**
     * Splits a completed scan into the findings the caller let through and the ones still
     * blocking, and answers with the refusal that names both.
     * <p>
     * Only findings whose check id is in the list are let through. Everything else keeps the guard
     * it always had. The caller is told what it bypassed in the same answer, including when the
     * update then stops on something else, so the findings can be reported to the owner instead of
     * disappearing.
     * </p>
     *
     * @param scan a completed scan whose findings are the whole list, not a window of it
     * @param bypassedCheckIds the check ids the caller lets through; may be <code>null</code>
     * @return the outcome; {@link ExportScanOutcome#refusal} is <code>null</code> to go ahead
     */
    static ExportScanOutcome classifyScan(ValidateForExportTool.ExportScan scan,
        List<String> bypassedCheckIds)
    {
        Set<String> allowed = new LinkedHashSet<>();
        if (bypassedCheckIds != null)
        {
            allowed.addAll(bypassedCheckIds);
        }
        List<Map<String, Object>> bypassed = new ArrayList<>();
        List<Map<String, Object>> blocking = new ArrayList<>();
        for (Map<String, Object> finding : scan.findings)
        {
            if (allowed.contains(String.valueOf(finding.get("check")))) //$NON-NLS-1$
            {
                bypassed.add(finding);
            }
            else
            {
                blocking.add(finding);
            }
        }
        boolean incomplete = scan.limited || scan.findingsCount > scan.findings.size();
        if (!bypassed.isEmpty() && incomplete)
        {
            // A finding the answer does not show could be one the caller never named. Naming ids
            // cannot clear a list that was not read whole, and proceeding here would let an
            // unnamed finding through with nothing saying so.
            return ExportScanOutcome.refusal(ToolResult.error(
                "The pre-update scan was truncated after " + scan.findings.size() + " of " //$NON-NLS-1$ //$NON-NLS-2$
                    + scan.findingsCount + " finding(s), so bypassedCheckIds cannot be applied: a " //$NON-NLS-1$
                    + "finding outside the list could be one you did not name. Run " //$NON-NLS-1$
                    + "validate_for_export for the full list and name every check you are not " //$NON-NLS-1$
                    + "going to fix, or pass skipValidation=true to update unchecked.").toJson()); //$NON-NLS-1$
        }
        if (blocking.isEmpty())
        {
            return new ExportScanOutcome(null, bypassed);
        }
        int total = incomplete ? scan.findingsCount : blocking.size();
        List<Map<String, Object>> listed = blocking.size() > LISTED_FINDINGS_LIMIT
            ? new ArrayList<>(blocking.subList(0, LISTED_FINDINGS_LIMIT))
            : blocking;
        boolean limited = incomplete || blocking.size() > listed.size();
        return ExportScanOutcome.refusal(
            refusalBody(total, listed, limited, bypassed));
    }

    /**
     * The refusal that names AI-EDT's own static scan as its source, both ways past it, and - as
     * the last resort - the whole-scan skip.
     *
     * @param blockingCount how many findings still stop the update
     * @param listed the findings the answer shows
     * @param limited whether more findings exist than the answer shows
     * @param bypassed the findings the caller let through; may be empty
     * @return the refusal as a JSON body
     */
    private static String refusalBody(int blockingCount, List<Map<String, Object>> listed,
        boolean limited, List<Map<String, Object>> bypassed)
    {
        ToolResult refusal = ToolResult.error(blockingCount + " export-breaker(s) found - the " //$NON-NLS-1$
            + "database was NOT updated. These are findings of AI-EDT's own static pre-export scan, " //$NON-NLS-1$
            + "not a verdict of the platform: they pass get_project_errors and are refused when " //$NON-NLS-1$
            + "the infobase loads the configuration. Fix them, or - when a finding is not caused by " //$NON-NLS-1$
            + "your task - bypass the check ids you are not going to fix with bypassedCheckIds, for " //$NON-NLS-1$
            + "example bypassedCheckIds=[\"form-handler-no-event\"]: only the ids you name are let " //$NON-NLS-1$
            + "through, an id the scan does not know is refused before anything is scanned, and the " //$NON-NLS-1$
            + "answer lists every finding that was bypassed. skipValidation=true is the last resort " //$NON-NLS-1$
            + "- it skips the whole scan instead of named ids.") //$NON-NLS-1$
            .put("findingsCount", blockingCount) //$NON-NLS-1$
            .put("findings", listed) //$NON-NLS-1$
            .put("findingsShown", listed.size()) //$NON-NLS-1$
            .put("findingsLimited", limited); //$NON-NLS-1$
        if (bypassed != null && !bypassed.isEmpty())
        {
            refusal.put("bypassedFindings", bypassed) //$NON-NLS-1$
                .put("bypassedCount", bypassed.size()); //$NON-NLS-1$
        }
        return refusal.toJson();
    }

    /**
     * Refuses a bypass list that names a check id this scan cannot produce.
     * <p>
     * The list is a promise about what was let through. Accepting an id nobody knows would leave
     * the caller believing a gate opened that never existed, so the whole call is refused before
     * a run starts and before anything is scanned - the one answer that cannot be mistaken for
     * "nothing to bypass".
     * </p>
     *
     * @param bypassedCheckIds the ids the call names; may be <code>null</code>
     * @return the refusal text, or <code>null</code> when every id is known
     */
    static String unknownCheckIdsProblem(List<String> bypassedCheckIds)
    {
        if (bypassedCheckIds == null || bypassedCheckIds.isEmpty())
        {
            return null;
        }
        List<String> unknown = new ArrayList<>();
        for (String id : bypassedCheckIds)
        {
            if (!ValidateForExportTool.knowsCheckId(id))
            {
                unknown.add(id);
            }
        }
        if (unknown.isEmpty())
        {
            return null;
        }
        StringBuilder named = new StringBuilder();
        for (int i = 0; i < unknown.size(); i++)
        {
            named.append(i > 0 ? (i + 1 == unknown.size() ? " and " : ", ") : "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                .append('\'').append(unknown.get(i)).append('\'');
        }
        return "bypassedCheckIds names " + named + ", which the pre-update scan does not know, so " //$NON-NLS-1$ //$NON-NLS-2$
            + "nothing would have been bypassed. A check id is the 'check' field of a finding; " //$NON-NLS-1$
            + "known ids: " + String.join(", ", ValidateForExportTool.knownCheckIds()) + "."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Adds the findings a call let through to whatever answer the update produced.
     * <p>
     * The list is attached at the one place every outcome passes - the body the run hands back -
     * so a successful update and an update stopped by a later guard both name what the caller
     * bypassed. A refusal from the scan itself already carries the list, and a call that bypassed
     * nothing is answered untouched.
     * </p>
     *
     * @param answer the update's JSON body
     * @param bypassed the findings the caller let through
     * @return the body, with the bypassed list when there is one
     */
    static String withBypassedFindings(String answer, List<Map<String, Object>> bypassed)
    {
        if (answer == null || answer.isEmpty() || bypassed == null || bypassed.isEmpty())
        {
            return answer;
        }
        try
        {
            JsonObject body = com.google.gson.JsonParser.parseString(answer).getAsJsonObject();
            body.add("bypassedFindings", //$NON-NLS-1$
                com.google.gson.JsonParser.parseString(ToolResult.toJsonStatic(bypassed)));
            body.addProperty("bypassedCount", bypassed.size()); //$NON-NLS-1$
            body.addProperty("bypassedFindingsNote", //$NON-NLS-1$
                "Bypassed at the caller's request: AI-EDT's own static pre-export scan reported " //$NON-NLS-1$
                    + "these and the update ran anyway. This is not a platform verdict - report " //$NON-NLS-1$
                    + "them to the owner."); //$NON-NLS-1$
            return body.toString();
        }
        catch (RuntimeException notJson)
        {
            // An answer that is not a JSON object is not this helper's to rewrite. The update's
            // own body is returned rather than replaced by a guess.
            return answer;
        }
    }

    /**
     * Waits for an update EDT reported as still running, while the claim is still held.
     *
     * @param appManager the application manager.
     * @param application the application being updated.
     * @return the state it settled on, or BEING_UPDATED when the wait ran out
     */
    private static ApplicationUpdateState awaitUpdateEnd(IApplicationManager appManager,
        IApplication application)
    {
        long deadline = System.currentTimeMillis() + BEING_UPDATED_WAIT_MS;
        ApplicationUpdateState state = ApplicationUpdateState.BEING_UPDATED;
        while (System.currentTimeMillis() < deadline)
        {
            try
            {
                Thread.sleep(BEING_UPDATED_POLL_MS);
            }
            catch (InterruptedException interrupted)
            {
                Thread.currentThread().interrupt();
                return state;
            }
            try
            {
                state = appManager.getUpdateState(application);
            }
            catch (Exception cannotAsk)
            {
                // The manager will not say. Holding the claim on the strength of a question that
                // cannot be asked would keep the infobase locked for no reason anybody could
                // check, so the wait ends here and the caller is told what state was last seen.
                Activator.logWarning("Could not read the update state while waiting: " //$NON-NLS-1$
                    + cannotAsk.getMessage());
                return state;
            }
            if (state != ApplicationUpdateState.BEING_UPDATED)
            {
                return state;
            }
        }
        return ApplicationUpdateState.BEING_UPDATED;
    }

    /**
     * Reads the data-loss comparison for this call, or answers {@code null} when the caller did not
     * ask for it.
     * <p>
     * The project that owns the infobase carries the baseline; the model compared with it is the
     * union of the projects this update would write, which for an extension routed to its parent is
     * both of them. Reading is all this does - a plan that could not be built comes back saying so.
     * </p>
     *
     * @param infobaseProject the project that owns the infobase
     * @param project the project the call named
     * @param application the application the call resolved to
     * @param protectData whether the caller asked for the protection
     * @return the plan, or {@code null} when nothing was to be compared
     */
    static DataLossPlan.Plan readDataLossPlan(IProject infobaseProject, IProject project,
        IApplication application, boolean protectData)
    {
        if (!protectData)
        {
            return null;
        }
        List<IProject> modelProjects = new ArrayList<>();
        modelProjects.add(project);
        if (!project.equals(infobaseProject))
        {
            modelProjects.add(infobaseProject);
        }
        try
        {
            return DataLossPlan.fromStore.read(infobaseProject, application, modelProjects);
        }
        catch (RuntimeException | LinkageError cannotRead)
        {
            // A comparison that could not be made is reported, never turned into a refusal: what a
            // refusal must rest on is two sides that were really read.
            return DataLossPlan.notCompared(null, "the baseline could not be read (" //$NON-NLS-1$
                + TextSuggest.safeMessage(cannotRead) + ")"); //$NON-NLS-1$
        }
    }

    /**
     * The update path's data-loss gate: a deletion the comparison found returns before
     * {@code launch} runs.
     * <p>
     * This is the same shape as {@link #passTheFormatGate}, for the same reason: production passes a
     * supplier answering {@code null}, because what follows the gate in {@link #updateDatabase} IS
     * the path that starts the update, while a test passes a recording stand-in - which is what
     * makes "a refusal launches nothing" a measurement rather than a reading of the source. The
     * gate sits before the infobase is claimed and before any client is stopped, so a refusal
     * leaves the base free and the answer can say nothing was started.
     * </p>
     *
     * @param plan the comparison, or {@code null} when the caller asked for no protection
     * @param protectData whether the caller asked for the protection
     * @param acceptDataLoss whether the caller accepted the deletion up front
     * @param launch what the update does once the comparison allows it; not called on a refusal
     * @return the refusal JSON, or whatever {@code launch} returned
     */
    static String passTheDataLossGate(DataLossPlan.Plan plan, boolean protectData,
        boolean acceptDataLoss, java.util.function.Supplier<String> launch)
    {
        if (protectData && plan != null && plan.compared && !plan.isEmpty() && !acceptDataLoss)
        {
            return dataLossRefusal(plan);
        }
        return launch == null ? null : launch.get();
    }

    /**
     * The refusal an update answers when the comparison found data the restructure would delete.
     * <p>
     * It names what was compared and what was found, and says in the same breath that nothing was
     * started - the caller has to be able to tell this from an update that ran and failed.
     * </p>
     *
     * @param plan the comparison, non-empty and compared
     * @return the refusal as a JSON body
     */
    static String dataLossRefusal(DataLossPlan.Plan plan)
    {
        return ToolResult.error("The update was not started: it would delete data this infobase " //$NON-NLS-1$
            + "holds. The synchronization baseline " + plan.file + " records " //$NON-NLS-1$
            + plan.dataLoss.size() + (plan.dataLoss.size() == 1 //$NON-NLS-1$
                ? " entity that holds data and is missing from the model, so a restructure " //$NON-NLS-1$
                    + "would drop the table behind it: " //$NON-NLS-1$
                : " entities that hold data and are missing from the model, so a restructure " //$NON-NLS-1$
                    + "would drop the tables behind them: ") //$NON-NLS-1$
            + String.join(", ", plan.dataLoss) + ". Nothing was started - no update, no claim on " //$NON-NLS-1$ //$NON-NLS-2$
            + "the infobase, no client stopped - and the base is as it was. Read the addresses and " //$NON-NLS-1$
            + "resend the same call with acceptDataLoss=true if the loss is intended.") //$NON-NLS-1$
            .put("status", "confirmationRequired") //$NON-NLS-1$ //$NON-NLS-2$
            .put("nothingStarted", Boolean.TRUE) //$NON-NLS-1$
            .put("protectData", Boolean.TRUE) //$NON-NLS-1$
            .put("dataLossCompared", Boolean.TRUE) //$NON-NLS-1$
            .put("dataLossTables", plan.dataLoss) //$NON-NLS-1$
            .put("dataLossCount", plan.dataLoss.size()) //$NON-NLS-1$
            .put("dataLossFile", plan.file) //$NON-NLS-1$
            .put("dataLossCheck", plan.check()) //$NON-NLS-1$
            .put("nextStep", "resend the same call with acceptDataLoss=true") //$NON-NLS-1$ //$NON-NLS-2$
            .toJson();
    }

    /**
     * Adds what the comparison found to an answer.
     * <p>
     * An unprotected update says just that, because a caller reading {@code protectData} needs to
     * know the update ran with the platform restructuring unasked. A protected one says what was
     * compared and how many records it covered, whether or not anything was found - an answer that
     * left the comparison out would read the same whether nothing was lost or nothing was read.
     * </p>
     *
     * @param answer the answer being built
     * @param plan the comparison, or {@code null} when {@code protectData} was off
     * @param protectData whether the caller asked for the protection
     * @param acceptDataLoss whether the caller accepted a deletion up front
     */
    static void putDataLossCheck(ToolResult answer, DataLossPlan.Plan plan, boolean protectData,
        boolean acceptDataLoss)
    {
        answer.put("protectData", Boolean.valueOf(protectData)); //$NON-NLS-1$
        if (!protectData)
        {
            answer.put("dataLossCompared", Boolean.FALSE); //$NON-NLS-1$
            answer.put("dataLossCheck", "not compared: protectData=false, so the model was not " //$NON-NLS-1$
                + "matched against the infobase's synchronization baseline; the platform " //$NON-NLS-1$
                + "restructures without asking."); //$NON-NLS-1$
            return;
        }
        if (plan == null)
        {
            answer.put("dataLossCompared", Boolean.FALSE); //$NON-NLS-1$
            answer.put("dataLossCheck", "not compared: no comparison was made for this call."); //$NON-NLS-1$
            return;
        }
        answer.put("dataLossCompared", Boolean.valueOf(plan.compared)); //$NON-NLS-1$
        if (plan.compared)
        {
            answer.put("dataLossTables", plan.dataLoss); //$NON-NLS-1$
            answer.put("dataLossCount", plan.dataLoss.size()); //$NON-NLS-1$
            answer.put("dataLossFile", plan.file); //$NON-NLS-1$
        }
        answer.put("dataLossCheck", plan.check() //$NON-NLS-1$
            + (plan.compared && !plan.isEmpty() && acceptDataLoss //$NON-NLS-1$
                ? "; acceptDataLoss=true carried it through" //$NON-NLS-1$
                : "")); //$NON-NLS-1$
    }

    /**
     * The answer to "is a synchronization flow running against this infobase right now", as far
     * as this EDT can tell it.
     */
    static final class SyncFlowReading
    {
        /** Whether the platform reports a flow active for the infobase, or {@code null} when the
         * flag could not be read. */
        final Boolean active;

        /** Why the flag could not be read, or {@code null} when it was. */
        final String notCheckedWhy;

        /** The name the answer calls the infobase by. */
        final String infobaseName;

        SyncFlowReading(Boolean active, String notCheckedWhy, String infobaseName)
        {
            this.active = active;
            this.notCheckedWhy = notCheckedWhy;
            this.infobaseName = infobaseName;
        }

        /** A reading the platform answered. */
        static SyncFlowReading checked(boolean active, String infobaseName)
        {
            return new SyncFlowReading(Boolean.valueOf(active), null, infobaseName);
        }

        /** A reading that says the platform was not asked, and why. */
        static SyncFlowReading notChecked(String why, String infobaseName)
        {
            return new SyncFlowReading(null, why, infobaseName);
        }
    }

    /**
     * Asks the platform whether a synchronization flow is active for the application's infobase.
     * <p>
     * The state manager is EDT's own, reached the same way the sync tools reach it, and the flag
     * it answers by is the one EDT raises for its own synchronization flows. A manager that is
     * not there, an application without an infobase and a call that throws all answer a reading
     * that says "not checked" rather than a refusal: an update is not held hostage to a read,
     * but the answer says the guard did not run.
     * </p>
     *
     * @param stateManager supplies the platform's synchronization state manager, or {@code null}
     * @param application the application the update targets
     * @return what the manager answered, or a reading that says it was not asked
     */
    static SyncFlowReading probeSyncFlowActive(
        java.util.function.Supplier<IInfobaseSynchronizationStateManager> stateManager,
        IApplication application)
    {
        String name = application == null ? null : application.getName();
        InfobaseReference infobase =
            application instanceof IInfobaseApplication ? ((IInfobaseApplication)application).getInfobase() : null;
        if (infobase == null || infobase.getUuid() == null)
        {
            return SyncFlowReading.notChecked("the application carries no infobase reference", name); //$NON-NLS-1$
        }
        if (infobase.getName() != null && !infobase.getName().isEmpty())
        {
            name = infobase.getName();
        }
        try
        {
            IInfobaseSynchronizationStateManager mgr = stateManager == null ? null : stateManager.get();
            if (mgr == null)
            {
                return SyncFlowReading.notChecked(
                    "the infobase synchronization state manager is unavailable on this EDT", name); //$NON-NLS-1$
            }
            return SyncFlowReading.checked(mgr.isFlowActive(infobase), name);
        }
        catch (RuntimeException | LinkageError refused)
        {
            Activator.logWarning("update_database: isFlowActive failed for infobase " + name //$NON-NLS-1$
                + ": " + TextSuggest.safeMessage(refused)); //$NON-NLS-1$
            return SyncFlowReading.notChecked(
                "reading the active-flow flag failed: " + TextSuggest.safeMessage(refused), name); //$NON-NLS-1$
        }
    }

    /**
     * The gate an update passes between claiming the infobase and starting the platform call.
     * <p>
     * Only a reading that says a flow IS active stops anything. A reading that could not be made
     * lets the update through - the guard is best-effort by design, and what it could not do is
     * said in the answer rather than turned into a refusal.
     * </p>
     *
     * @param reading what the probe read, or {@code null} for no reading at all
     * @param applicationId the application the update targets, for the refusal to name
     * @param launch what the update does once the flag allows it; not called on a refusal
     * @return the refusal JSON, or whatever {@code launch} returned
     */
    static String passTheSyncFlowGate(SyncFlowReading reading, String applicationId,
        java.util.function.Supplier<String> launch)
    {
        if (reading != null && Boolean.TRUE.equals(reading.active))
        {
            return syncFlowRefusal(reading, applicationId);
        }
        return launch == null ? null : launch.get();
    }

    /**
     * The refusal an update answers when the platform reports a synchronization flow active for
     * the infobase it targets.
     * <p>
     * It names the infobase and says that nothing was started - the caller has to be able to
     * tell this from an update that ran and failed - and the next step is a retry, because the
     * flow it names is the platform's own work and ends on its own.
     * </p>
     *
     * @param reading the reading that found the flow, non-null and active
     * @param applicationId the application the update targeted
     * @return the refusal as a JSON body
     */
    static String syncFlowRefusal(SyncFlowReading reading, String applicationId)
    {
        return ToolResult.error("The update was not started: a synchronization flow is active for " //$NON-NLS-1$
            + "the infobase " + reading.infobaseName + " - EDT is synchronizing this infobase right " //$NON-NLS-1$
            + "now, in this instance or another. Nothing was started - no update, no client stopped - " //$NON-NLS-1$
            + "and the claim on the infobase has been released. Retry once that synchronization " //$NON-NLS-1$
            + "finishes.") //$NON-NLS-1$
            .put("tag", ErrorTags.BUSY.wire()) //$NON-NLS-1$
            .put("infobaseName", reading.infobaseName) //$NON-NLS-1$
            .put("applicationId", applicationId) //$NON-NLS-1$
            .put("nothingStarted", Boolean.TRUE) //$NON-NLS-1$
            .put("nextStep", "wait for the running synchronization to finish, then retry") //$NON-NLS-1$
            .toJson();
    }

    /**
     * Adds the flow check that could not be made to an answer.
     * <p>
     * Said only when the check did not run: an answer that stayed silent would read as an update
     * that looked for a running synchronization flow when it did not, which is the one thing the
     * caller cannot find out any other way.
     * </p>
     *
     * @param answer the answer being built
     * @param reading what the probe read, or {@code null} for no reading at all
     */
    static void putSyncFlowCheck(ToolResult answer, SyncFlowReading reading)
    {
        if (reading != null && reading.notCheckedWhy != null)
        {
            answer.put("syncFlowCheck", "not checked: " + reading.notCheckedWhy //$NON-NLS-1$ //$NON-NLS-2$
                + "; no running synchronization flow was looked for before the update"); //$NON-NLS-1$
        }
    }

    /**
     * The preference access against the running environment: the platform's own infobase
     * preferences manager, wherever it is tracked, and no preference rather than an error where
     * it is not.
     *
     * @return the access, whose reads answer {@code null} when the service is missing
     */
    static PromptAccess platformPromptAccess()
    {
        return infobaseId -> {
            if (infobaseId == null)
            {
                return null;
            }
            Activator activator = Activator.getDefault();
            com._1c.g5.v8.dt.platform.services.core.infobases.IInfobasePreferencesManager manager =
                activator == null ? null : activator.getInfobasePreferencesManager();
            if (manager == null)
            {
                return null;
            }
            try
            {
                return Boolean.valueOf(manager.getPromptConfirmationOnRestructure(infobaseId));
            }
            catch (RuntimeException | LinkageError unreadable)
            {
                return null;
            }
        };
    }

    /**
     * Reads an infobase's ask-confirmation-on-restructure preference - read only.
     * <p>
     * Nothing in this server writes it any more: the preference decides whether the platform opens
     * its own restructure window, and an update that switched it on would leave every later update
     * of that base asking a person. What an update protects itself with is the comparison made
     * before it starts, not a window somebody has to answer.
     * </p>
     */
    @FunctionalInterface
    interface PromptAccess
    {
        /**
         * The preference of one infobase.
         *
         * @param infobaseId the infobase's UUID
         * @return the value, or {@code null} when it cannot be read
         */
        Boolean promptConfirmationOnRestructure(java.util.UUID infobaseId);
    }

    /**
     * Whether the branch says a different infobase than the call names.
     * <p>
     * Only when somebody has said so. With no binding there is nothing to disagree with, and this
     * must not start refusing updates on projects that never asked it to - a guard that fires on
     * its own guesses is worse than none.
     * </p>
     * <p>
     * Two projects, and which one is asked first matters. An extension has no infobase of its own,
     * so the update is routed to the configuration it extends - but the developer works in the
     * EXTENSION, on the extension's branch, and that is the project they bound. Reading only the
     * infobase project meant an extension's binding was never consulted at all: it could be set,
     * reported back, and have no effect whatsoever.
     * </p>
     *
     * @param project the project the call named - the extension, where one is in play.
     * @param infobaseProject the project that owns the infobase, which may be the same one.
     * @param applicationId the application the call resolved to.
     * @param ignoreBranchBinding whether the caller said to go ahead anyway.
     * @return the refusal, or {@code null} when there is nothing to object to
     */
    private static String branchMismatch(IProject project, IProject infobaseProject,
        String applicationId, boolean ignoreBranchBinding)
    {
        String refusal = bindingConflict(project, applicationId, ignoreBranchBinding);
        if (refusal == null && infobaseProject != null && !infobaseProject.equals(project))
        {
            refusal = bindingConflict(infobaseProject, applicationId, ignoreBranchBinding);
        }
        return refusal;
    }

    /**
     * Makes the workspace hear about what the disk holds, before an update decision is read from
     * the model. A file written outside this server - a file tool, git checkout, a pull - is
     * invisible to the model until then, and the update decision below answers against the model:
     * Done or UPDATED over an update that never carried the change. This is the refresh a caller
     * would have had to know to ask for; done here, it cannot be forgotten. The count it reports
     * is what this re-read actually changed - resources added, removed, replaced or whose content
     * moved into the model - so 0 means the model already matched the disk.
     * <p>
     * The platform's {@code refreshLocal} answers nothing about what it found, so the number is
     * measured rather than asked for: a POST_CHANGE listener counts leaf deltas delivered in the
     * calling thread while it is inside {@code refreshLocal}. The platform delivers that operation's
     * notification synchronously before returning. The listener is taken down in a closing step
     * whatever the refresh did - a failed one included.
     * </p>
     *
     * @param project the project being updated
     * @param infobaseProject the project that owns the infobase - the parent, for an extension,
     *            which is where the change usually is
     * @return the report: projects touched, resources changed, any failure noted rather than thrown
     */
    static JsonObject refreshFromDisk(IProject project, IProject infobaseProject)
    {
        JsonObject report = new JsonObject();
        java.util.LinkedHashSet<String> touched = new java.util.LinkedHashSet<>();
        java.util.Set<IProject> watched = new java.util.LinkedHashSet<>();
        for (IProject each : new IProject[] { project, infobaseProject })
        {
            if (each != null && each.isAccessible() && !touched.contains(each.getName()))
            {
                touched.add(each.getName());
                watched.add(each);
            }
        }
        String failure = null;
        RefreshChangeCounter counter = new RefreshChangeCounter(watched);
        counter.register();
        try
        {
            for (IProject each : watched)
            {
                counter.beginRefresh();
                try
                {
                    each.refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());
                }
                catch (Exception e)
                {
                    failure = (failure == null ? "" : failure + "; ") //$NON-NLS-1$ //$NON-NLS-2$
                        + each.getName() + ": " + e.getMessage(); //$NON-NLS-1$
                }
                finally
                {
                    counter.endRefresh();
                }
            }
        }
        finally
        {
            counter.unregister();
        }
        JsonArray names = new JsonArray();
        for (String name : touched)
        {
            names.add(name);
        }
        report.add("projects", names); //$NON-NLS-1$
        report.addProperty("changedResources", Integer.valueOf(counter.changed())); //$NON-NLS-1$
        if (failure != null)
        {
            report.addProperty("refreshError", failure); //$NON-NLS-1$
        }
        return report;
    }

    /**
     * How many refresh counters are registered right now. Exists for the test that says a failed
     * refresh takes its listener down with it: a counter left behind would keep counting other
     * calls' events into a report nobody reads.
     *
     * @return the number of registered counters
     */
    static int activeRefreshCounters()
    {
        return RefreshChangeCounter.ACTIVE.get();
    }

    /**
     * Counts the resource deltas one refresh produced.
     * <p>
     * {@code IResource.refreshLocal} returns nothing about what it found, so the number the
     * report promises is measured here: POST_CHANGE events delivered synchronously in the thread
     * executing {@code refreshLocal} are watched, and their changed leaf resources are counted.
     * Events from every other thread are ignored, including traffic in the same project while the
     * refresh runs.
     * </p>
     */
    static final class RefreshChangeCounter implements IResourceChangeListener
    {
        /** The counters registered right now; see {@link DatabaseUpdater#activeRefreshCounters()}. */
        private static final AtomicInteger ACTIVE = new AtomicInteger();

        private final Set<String> watched = new LinkedHashSet<>();

        private final AtomicInteger changed = new AtomicInteger();

        private volatile Thread refreshThread;

        /**
         * Binds the counter to the projects whose deltas count.
         *
         * @param watched the projects the refresh is asked about
         */
        RefreshChangeCounter(Set<IProject> watched)
        {
            for (IProject project : watched)
            {
                this.watched.add(project.getName());
            }
        }

        /** Marks the calling thread as being inside one watched {@code refreshLocal} call. */
        void beginRefresh()
        {
            refreshThread = Thread.currentThread();
        }

        /** Stops attributing events to the call that just returned or failed. */
        void endRefresh()
        {
            refreshThread = null;
        }

        /** Starts watching the workspace for the deltas the refresh is about to cause. */
        void register()
        {
            ResourcesPlugin.getWorkspace().addResourceChangeListener(this, IResourceChangeEvent.POST_CHANGE);
            ACTIVE.incrementAndGet();
        }

        /**
         * Stops watching. Runs in a closing step whatever the refresh did: a listener left
         * behind would keep counting into a report whose call was already answered.
         */
        void unregister()
        {
            ResourcesPlugin.getWorkspace().removeResourceChangeListener(this);
            ACTIVE.decrementAndGet();
        }

        /**
         * What the refresh changed: leaf resources it added, removed, replaced, or whose content
         * moved into the model.
         *
         * @return the count
         */
        int changed()
        {
            return changed.get();
        }

        /**
         * Walks one notification batch and counts changed leaf deltas of any resource kind, and
         * every node whose kind of resource was replaced - a folder that became a file carries
         * the removal of what it held as its children, and the replacement itself is only on the
         * node.
         *
         * @param event the POST_CHANGE notification
         */
        @Override
        public void resourceChanged(IResourceChangeEvent event)
        {
            if (Thread.currentThread() != refreshThread)
            {
                return;
            }
            IResourceDelta delta = event.getDelta();
            if (delta == null)
            {
                return;
            }
            try
            {
                delta.accept(child -> {
                    IResource resource = child.getResource();
                    if (resource instanceof IProject && !watched.contains(resource.getName()))
                    {
                        return false;
                    }
                    int kind = child.getKind();
                    if (child.getAffectedChildren().length != 0)
                    {
                        if ((kind & IResourceDelta.CHANGED) != 0
                            && (child.getFlags() & (IResourceDelta.TYPE | IResourceDelta.REPLACED)) != 0)
                        {
                            changed.incrementAndGet();
                        }
                        return true;
                    }
                    boolean counts = (kind & (IResourceDelta.ADDED | IResourceDelta.REMOVED)) != 0
                        || (kind & IResourceDelta.CHANGED) != 0
                            && (child.getFlags()
                                & (IResourceDelta.CONTENT | IResourceDelta.TYPE | IResourceDelta.REPLACED)) != 0;
                    if (counts)
                    {
                        changed.incrementAndGet();
                    }
                    return false;
                });
            }
            catch (CoreException walkFailed)
            {
                // A tree that cannot be walked leaves a partial count; the refresh error beside
                // it says more than throwing the answer away would.
                Activator.logWarning("Refresh change count lost part of the delta tree: " //$NON-NLS-1$
                    + walkFailed.getMessage());
            }
        }
    }

    /**
     * The conflict one project's bindings have with this call, if any.
     *
     * @param project the project whose bindings and branch are read.
     * @param applicationId the application the call resolved to.
     * @param ignoreBranchBinding whether the caller said to go ahead anyway.
     * @return the refusal, or {@code null}
     */
    private static String bindingConflict(IProject project, String applicationId,
        boolean ignoreBranchBinding)
    {
        if (ignoreBranchBinding)
        {
            return null;
        }
        boolean hasRules = !BranchInfobaseBook.all(project).isEmpty();
        if (!BranchInfobaseBook.readable(project))
        {
            // The file is there and cannot be read. Refusing is the fail-CLOSED choice and it is
            // the right one here: the rules exist, this server cannot see them, and the operation
            // on the other side of the question rebuilds tables irreversibly.
            return "This project has branch bindings (.settings/" + BranchInfobaseBook.FILE //$NON-NLS-1$
                + ") that cannot be read, so there is no way to tell whether " + applicationId //$NON-NLS-1$
                + " is the right infobase for the current branch. Repair the file, or pass " //$NON-NLS-1$
                + "ignoreBranchBinding=true to update without the check."; //$NON-NLS-1$
        }
        String branch = GitBranch.of(project);
        if (!GitBranch.isBranch(branch))
        {
            if (!hasRules)
            {
                return null;
            }
            // Bindings exist but the branch does not - a detached head, or a HEAD this cannot read.
            // Passing silently would apply exactly none of the rules the project asked for.
            return "This project has branch bindings, but its current branch cannot be determined" //$NON-NLS-1$
                + (branch == null ? " (it is not in a git repository, or HEAD is unreadable)." //$NON-NLS-1$
                    : " - " + branch + ".") //$NON-NLS-1$ //$NON-NLS-2$
                + " Check out a branch, or pass ignoreBranchBinding=true to update without the " //$NON-NLS-1$
                + "check."; //$NON-NLS-1$
        }
        String bound = BranchInfobaseBook.boundTo(project, branch);
        if (bound == null || bound.equals(applicationId))
        {
            return null;
        }
        return "Branch " + branch + " is bound to application " + bound + ", and this call would " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "update " + applicationId + " instead. Updating the wrong infobase restructures its " //$NON-NLS-1$ //$NON-NLS-2$
            + "tables to match a configuration it was not built from, and that is not undone. " //$NON-NLS-1$
            + "Either update " + bound + ", or change the binding with branch_infobase, or pass " //$NON-NLS-1$ //$NON-NLS-2$
            + "ignoreBranchBinding=true if this really is what you want."; //$NON-NLS-1$
    }

    /**
     * Names who is holding the infobase, when anyone visible is.
     * <p>
     * A refused update says what the platform said, and the platform does not say who is in the
     * way. Left at that, a held base and a broken tool look identical from outside, and the reader
     * goes looking in the wrong place.
     * </p>
     *
     * @param result the answer being built.
     * @param applicationId the application whose infobase is concerned.
     * @param ownerNames the projects that own it.
     */
    private static void putHolders(ToolResult result, String applicationId, Set<String> ownerNames)
    {
        Map<String, Object> holders = InfobaseHolders.describe(applicationId, ownerNames);
        if (holders != null)
        {
            result.put("infobaseHolders", holders); //$NON-NLS-1$
        }
    }

    /**
     * Appends the full exception cause chain to the error result. The actionable root cause (e.g. a
     * platform-not-supported message) is often several levels deep and was previously visible only in
     * the workspace {@code .log}; surfacing it here turns blind diagnosis into a read.
     *
     * @param result the error result to enrich
     * @param error the thrown error
     */
    private static void putCauseChain(ToolResult result, Throwable error)
    {
        Throwable cause = error.getCause();
        if (cause == null)
        {
            return;
        }
        result.put("causeMessage", cause.getMessage()); //$NON-NLS-1$
        result.put("causeType", cause.getClass().getSimpleName()); //$NON-NLS-1$

        StringBuilder chain = new StringBuilder();
        Throwable root = cause;
        int guard = 0;
        while (cause != null && guard++ < CAUSE_CHAIN_DEPTH)
        {
            if (chain.length() > 0)
            {
                chain.append(" <- "); //$NON-NLS-1$
            }
            chain.append(cause.getClass().getSimpleName());
            if (cause.getMessage() != null)
            {
                chain.append(": ").append(cause.getMessage()); //$NON-NLS-1$
            }
            root = cause;
            cause = cause.getCause();
        }

        result.put("causeChain", chain.toString()); //$NON-NLS-1$
        result.put("rootCauseType", root.getClass().getSimpleName()); //$NON-NLS-1$
        if (root.getMessage() != null)
        {
            result.put("rootCauseMessage", root.getMessage()); //$NON-NLS-1$
        }
    }

    /**
     * The sentence a cancel that arrived before the update's launch boundary is answered with.
     * <p>
     * The base itself is untouched. Client sessions this call had already stopped to free it are
     * a change that did happen, and the sentence names them rather than calling everything as it
     * was.
     * </p>
     *
     * @param freedClients the rows {@link #freeClientsForApplication} returned, or {@code null}
     *            when no client was freed
     * @return the sentence
     */
    static String cancelledBeforeTheLaunch(List<Map<String, Object>> freedClients)
    {
        long stopped = freedClients == null ? 0L
            : freedClients.stream().filter(row -> Boolean.TRUE.equals(row.get("terminated"))).count(); //$NON-NLS-1$
        if (stopped == 0L)
        {
            return "The update was cancelled before it reached the infobase. Nothing was started; " //$NON-NLS-1$
                + "the base is as it was."; //$NON-NLS-1$
        }
        return "The update was cancelled before it reached the infobase. Nothing was started and " //$NON-NLS-1$
            + "the base itself was not changed, but " + stopped + " client session(s) of this " //$NON-NLS-1$ //$NON-NLS-2$
            + "application were stopped to free it before the cancel arrived and are not started " //$NON-NLS-1$
            + "again - see freedClients."; //$NON-NLS-1$
    }

    /**
     * Stops this application's own EDT-tracked runtime-client launches so a held infobase does not fail
     * the update. A launch is touched only when it resolves the target {@code applicationId}, its
     * config is a runtime-client type, AND its config belongs to {@code projectName}. The applicationId
     * is infobase-scoped, so the project + type checks stop a different project's client on the same
     * infobase - or an Attach session - from being touched. Each {@code terminate()} is async, so this
     * waits (bounded) for the launch to actually die before returning.
     *
     * @param applicationId the application whose clients to free
     * @param projectNames the projects whose launches count as ours to free
     * @return one row per launch that was considered, saying what happened
     */
    private static List<Map<String, Object>> freeClientsForApplication(String applicationId,
        Set<String> projectNames)
    {
        List<Map<String, Object>> freed = new ArrayList<>();
        DebugPlugin debugPlugin = DebugPlugin.getDefault();
        ILaunchManager manager = debugPlugin != null ? debugPlugin.getLaunchManager() : null;
        if (manager == null)
        {
            return freed;
        }

        for (ILaunch launch : manager.getLaunches())
        {
            if (launch.isTerminated())
            {
                continue;
            }
            String appId = DebugSessionBook.findApplicationIdFor(launch);
            if (appId == null || !applicationId.equals(appId))
            {
                continue; // not an EDT launch for this application - never touch
            }
            ILaunchConfiguration cfg = launch.getLaunchConfiguration();
            if (cfg == null)
            {
                continue; // cannot verify project/type - do not risk terminating it
            }
            if (!LaunchConfigAccess.LAUNCH_CONFIG_TYPE_ID.equals(LaunchConfigAccess.getConfigTypeId(cfg)))
            {
                continue;
            }
            if (!projectNames.contains(
                LaunchConfigAccess.readAttribute(cfg, LaunchConfigAccess.ATTR_PROJECT_NAME, ""))) //$NON-NLS-1$
            {
                continue;
            }

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("launchConfiguration", cfg.getName()); //$NON-NLS-1$
            row.put("mode", launch.getLaunchMode()); //$NON-NLS-1$

            if (!launch.canTerminate())
            {
                row.put("terminated", false); //$NON-NLS-1$
                row.put("note", "the launch reports canTerminate=false, so it cannot be stopped"); //$NON-NLS-1$ //$NON-NLS-2$
                freed.add(row);
                continue;
            }

            try
            {
                launch.terminate();
                long deadline = System.currentTimeMillis() + FREE_CLIENT_WAIT_MS;
                while (!launch.isTerminated() && System.currentTimeMillis() < deadline)
                {
                    try
                    {
                        Thread.sleep(FREE_CLIENT_POLL_MS);
                    }
                    catch (InterruptedException ie)
                    {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                row.put("terminated", launch.isTerminated()); //$NON-NLS-1$
                // Guarded: clearSnapshot is bookkeeping. If the registry is unavailable in a degraded
                // OSGi state, the launch still terminated - report the true result, do not let a NPE
                // here overwrite it with terminated=false.
                DebugSessionBook snapshotStore = DebugSessionBook.get();
                if (snapshotStore != null)
                {
                    snapshotStore.clearSnapshot(appId);
                }
            }
            catch (Exception termEx)
            {
                row.put("terminated", false); //$NON-NLS-1$
                row.put("error", termEx.getMessage() != null ? termEx.getMessage() //$NON-NLS-1$
                    : termEx.getClass().getSimpleName());
            }
            freed.add(row);
        }
        return freed;
    }
}
