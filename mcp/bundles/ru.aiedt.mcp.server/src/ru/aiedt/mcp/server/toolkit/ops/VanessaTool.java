/*
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import org.eclipse.core.resources.IProject;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.jface.preference.IPreferenceStore;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.support.AllureResultReader;
import ru.aiedt.mcp.server.support.ClientDialogReader;
import ru.aiedt.mcp.server.support.ContainmentUnavailableException;
import ru.aiedt.mcp.server.support.ErrorTags;
import ru.aiedt.mcp.server.support.InfobaseAddress;
import ru.aiedt.mcp.server.support.InfobaseIdentity;
import ru.aiedt.mcp.server.support.LaunchConfigAccess;
import ru.aiedt.mcp.server.support.MonopolyLock;
import ru.aiedt.mcp.server.support.OwnedProcessContainment;
import ru.aiedt.mcp.server.support.OwnedProcessContainments;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.RuntimeClientAccountPreparation;
import ru.aiedt.mcp.server.support.RuntimeClientInfobaseBinding;
import ru.aiedt.mcp.server.support.RuntimeClientLaunchSelection;
import com.e1c.g5.dt.applications.IApplicationManager;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.FailureScreenshots;
import ru.aiedt.mcp.server.support.JUnitReportFormatter;
import ru.aiedt.mcp.server.support.JUnitRunOutcome;
import ru.aiedt.mcp.server.support.JUnitXmlReader;
import ru.aiedt.mcp.server.support.PendingWorkRegistry;
import ru.aiedt.mcp.server.support.ResponseDeadline;
import ru.aiedt.mcp.server.support.RunReceipts;
import ru.aiedt.mcp.server.support.TextSuggest;
import com.google.gson.JsonObject;

/**
 * Scenario UI testing of a 1C configuration via <b>Vanessa Automation</b>: plays
 * Gherkin feature files ("Дано / Когда / Тогда") against a running infobase and
 * reports which scenario step failed and why. Complements {@code yaxunit_tests}
 * (which checks code from the inside) by driving the program from the outside -
 * opening forms, clicking buttons, filling fields.
 *
 * <p><b>External process, like {@code code_review}</b>: the user points
 * {@link PrefKeys#PREF_VANESSA_EPF} at {@code vanessa-automation.epf}
 * and {@link PrefKeys#PREF_VANESSA_1C_EXE} at the 1C thick client
 * ({@code 1cv8.exe}); this tool launches
 * {@code 1cv8 ENTERPRISE /IBConnectionString ... /Execute <epf> /C "StartFeaturePlayer;VAParams=<json>"},
 * waits for the run to finish, reads the result files Vanessa writes - one
 * {@code <uuid>-result.json} per scenario, under the Allure output key it was given - and
 * returns scenario counts + failure details + failure screenshots. When either path is
 * not configured it returns a setup hint instead of failing hard.
 *
 * <p><b>Tier-1 (synchronous)</b>: the run blocks up to {@code timeoutSeconds};
 * a very long suite should raise the timeout. The Vanessa launch parameters
 * (the {@code /C} command and the {@code VAParams.json} keys) are Vanessa-version
 * sensitive - the command line and the key names of the settings file are logged so they can
 * be reconciled against the installed Vanessa build. Values are not: one may carry a secret.
 */
public class VanessaTool implements IMcpTool
{
    public static final String NAME = "vanessa"; //$NON-NLS-1$

    private final NamedRuntime namedRuntime;

    public VanessaTool()
    {
        this(new NamedRuntime(LaunchConfigAccess::getLaunchManager, ProjectResolver::resolve,
            () -> Activator.getDefault().getApplicationManager(),
            key -> Activator.getDefault().getPreferenceStore().getString(key), System::getenv,
            () -> Files.createTempDirectory("ai-edt-vanessa-named").toFile(),
            OwnedProcessContainments::isAvailable,
            (project, binding) -> leaseNamedInfobase(InfobaseIdentity.of(binding.infobase()),
                () -> InfobaseAddress.releaseExact(project, binding.infobase())),
            OwnedProcessContainments::spawn));
    }

    VanessaTool(NamedRuntime runtime)
    {
        namedRuntime = java.util.Objects.requireNonNull(runtime);
    }

    /** Side-effect boundaries of the named branch; admission and the lifecycle stay in this tool. */
    record NamedRuntime(Supplier<ILaunchManager> launches,
        java.util.function.Function<String, IProject> project, Supplier<IApplicationManager> applications,
        java.util.function.Function<String, String> preference,
        java.util.function.Function<String, String> windowsLocation, NamedDirectory newDirectory,
        BooleanSupplier containmentAvailable, NamedLease lease, NamedRunner runner) { }

    @FunctionalInterface
    interface NamedDirectory { File create() throws java.io.IOException; }

    @FunctionalInterface
    interface NamedLease
    {
        Supplier<NamedLeaseRelease> acquire(IProject project, RuntimeClientInfobaseBinding.Binding binding);
    }

    enum NamedLeaseRelease { RESTORED, RESTORE_FAILED, CLAIM_STILL_HELD }

    private static final String NAMED_RESTORE_HINT = "Reconnect the infobase in EDT."; //$NON-NLS-1$

    @FunctionalInterface
    interface NamedRunner
    {
        OwnedProcessContainment start(List<String> command, File dir, Map<String, String> environment)
            throws Exception;
    }

    private static final int DEFAULT_TIMEOUT_SEC = 300;
    static final int MAX_TIMEOUT_SEC = 3600;
    private static final int OUTPUT_TAIL = 3000;

    /** 1C on Windows writes its console output in the OEM/ANSI Russian codepage. */
    private static final Charset CP1251 = charset("windows-1251"); //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    /**
     * Polls a scenario run this tool started.
     *
     * @param domain the registry domain the key was found in
     * @param operation unused; the tool names none
     * @return {@code vanessa} when the key is in the scenario registry, or {@code null}
     */
    @Override
    public String resumes(String domain, String operation)
    {
        return PendingWorkRegistry.VANESSA.domain().equals(domain) ? NAME : null;
    }

    /**
     * What an agent reads before it calls the tool, in the catalogue and on the preference page.
     *
     * @return the description
     */
    @Override
    public String getDescription()
    {
        return "Run Gherkin UI scenarios through Vanessa Automation; yaxunit_tests tests code. " //$NON-NLS-1$
            + "Choose exactly one: featurePath, scenarioText, formToOpen, or compose a list action " //$NON-NLS-1$
            + "without any of those three. For a list action, listKind and listName open the list, " //$NON-NLS-1$
            + "column and columnValue select a row, buttonTitle or buttonName presses a button, " //$NON-NLS-1$
            + "and windowWaitSeconds controls the wait for the opened window. List actions and " //$NON-NLS-1$
            + "formToOpen default testManager and testClient to true and refuse false. Reports " //$NON-NLS-1$
            + "failed steps and screenshots. Requires vanessa-automation.epf and the 1C thick " //$NON-NLS-1$
            + "client configured in EDT preferences. Owned modal observations return " //$NON-NLS-1$
            + "blockingWindows with title, texts, buttons and imageFile; nonmodal startup remains unknown. A soft deadline does not ask to raise timeoutSeconds or kill the client."; //$NON-NLS-1$
    }

    /**
     * Declares scenario inputs, continuation options and launch controls.
     *
     * @return JSON Schema of the tool arguments
     */
    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("featurePath", "File calls: .feature file/directory; alternatives: scenarioText, formToOpen, composed list action. With runKey: no featurePath/scenarioText. projectName resolves relative paths against its project.") //$NON-NLS-1$
            .stringProperty("scenarioText", "Gherkin text stored in a temporary run directory; steps depend on Vanessa version. Refused with featurePath.") //$NON-NLS-1$
            .stringProperty("formToOpen", "Form name in opening-step syntax; composes a scenario, not combined with featurePath/scenarioText. Add-in captures the test client's top window even when covered.") //$NON-NLS-1$
            .stringProperty("openStep", "Opening step: {form} is the name; default opens a common form. List/object/extension forms require version-specific Vanessa wording.") //$NON-NLS-1$
            .stringProperty("startStep", "Step acquiring a client; default launches TestClient or attaches to a running one.") //$NON-NLS-1$
            .stringProperty("listKind", "List metadata kind: catalog/document/documentJournal/chartOfCharacteristicTypes/chartOfAccounts/chartOfCalculationTypes/informationRegister/accumulationRegister/accountingRegister/calculationRegister.") //$NON-NLS-1$
            .stringProperty("listName", //$NON-NLS-1$
                "Name of the metadata object whose list form the scenario opens.") //$NON-NLS-1$
            .stringProperty("tableName", //$NON-NLS-1$
                "Name of the list's table on the form the steps address (default Список).") //$NON-NLS-1$
            .stringProperty("column", //$NON-NLS-1$
                "Caption of the column the row to act on is found by.") //$NON-NLS-1$
            .stringProperty("columnValue", //$NON-NLS-1$
                "Value of that column; an empty string is a value and is looked for as empty.") //$NON-NLS-1$
            .stringProperty("whenSeveral", "Matching rows: unique (default) requires exactly one before moving; first moves to the first match.") //$NON-NLS-1$
            .stringProperty("buttonTitle", "Button title to press; exactly one of buttonTitle/buttonName.") //$NON-NLS-1$
            .stringProperty("buttonName", "Button name to press; exactly one of buttonTitle/buttonName.") //$NON-NLS-1$
            .stringProperty("windowTitle", "Expected window title after pressing the button; omitted: wait for a title different from the pre-click title.") //$NON-NLS-1$
            .integerProperty("windowWaitSeconds", //$NON-NLS-1$
                "Seconds the step that waits for the window waits (default 10).") //$NON-NLS-1$
            .stringProperty("connectionString", "1C infobase connection string, e.g. 'File=\"C:\\\\ib\";' or 'Srvr=\"host\";Ref=\"base\";'. Omitted: named project's bound infobase, already known to EDT. Server infobase: explicit string required. Pwd refused (client command-line exposure to every process); use password-free or OS authentication. Not accepted with runKey.") //$NON-NLS-1$
            .booleanProperty("async", "Return runKey without waiting for the run; poll with it for results, or pass runKey and cancel=true to stop the client.") //$NON-NLS-1$
            .stringProperty("runKey", //$NON-NLS-1$
                "The key from a Pending reply: comes back for that run rather than starting one.") //$NON-NLS-1$
            .booleanProperty("cancel", "With runKey: stops client and worker processes; prior scenario writes to the infobase remain.") //$NON-NLS-1$
            .integerProperty("waitSeconds", //$NON-NLS-1$
                "With runKey: how long to wait this time before answering Pending again.") //$NON-NLS-1$
            .objectProperty("vanessaParams", "VAParams.json additions as JSON (e.g. tag/scenario filters). Names are Vanessa-version-specific; unknown names ignored. Parameters used by this tool to read results are refused.") //$NON-NLS-1$
            .stringProperty("projectName", "Optional EDT project: resolves relative featurePath; its directory is the working directory.") //$NON-NLS-1$
            .integerProperty("timeoutSeconds", //$NON-NLS-1$
                "Soft observation deadline in seconds (default 300, max 3600); Pending retains the owned client until exit or explicit cancel.") //$NON-NLS-1$
            .stringProperty("infobaseUser", "1C login name for the run. For a base with users, omission opens a login window and the run waits its entire deadline. No password accepted here.") //$NON-NLS-1$
            .booleanProperty("testManager", "Start as test manager (default true; explicit false is honored for file/text scenarios): required for UI-testing types in form-driving scenarios; otherwise a step returns Тип не определен. List action/formToOpen: omitted=true, false refused.") //$NON-NLS-1$
            .booleanProperty("vanessaExt", "Enable VanessaExt for any input mode. Omitted: enabled for composed form/list actions, unchanged for file/text. Composed actions refuse false; enabling does not prove the add-in is installed.")
            .booleanProperty("testClient", "Include a test client in VAParams for the start step to launch (default false). Without it the TestClient start step has no client; its result has an empty client type and PID 0. List action/formToOpen: omitted=true, false refused.") //$NON-NLS-1$
            .integerProperty("testClientPort", "Test client listening port (default 48010); change if another run or EDT holds it.") //$NON-NLS-1$
            .booleanProperty("screenshots", //$NON-NLS-1$
                "Capture a screenshot on step failure (default true).") //$NON-NLS-1$
            .booleanProperty("keepOpen", "Keep 1C client open for observation (default false); run times out here because the client never exits.") //$NON-NLS-1$
            .stringProperty("launchConfigurationName", "Named-profile launch: the saved EDT launch configuration whose infobase access starts the test manager.") //$NON-NLS-1$
            .stringProperty("testClientProfile", "Named-profile launch: exact name of a saved Vanessa TestClient profile.") //$NON-NLS-1$
 //$NON-NLS-1$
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
        if (params != null && params.containsKey("vanessaExt")
            && JsonUtils.extractBooleanArgumentNullable(params, "vanessaExt") == null)
        {
            return ToolResult.error("vanessaExt must be a boolean (true or false).").toJson();
        }
        if (params != null && params.containsKey("stepDelaySeconds")) //$NON-NLS-1$
        {
            return ToolResult.error("stepDelaySeconds names no Vanessa parameter: the run would " //$NON-NLS-1$
                + "have played at full speed while the answer described a slowed one. Watch a " //$NON-NLS-1$
                + "run through keepOpen instead.").toJson(); //$NON-NLS-1$
        }
        String runKey = JsonUtils.extractStringArgument(params, "runKey"); //$NON-NLS-1$
        if (runKey != null && !runKey.isEmpty())
        {
            // A key means the caller is coming back for a run, not starting one.
            if (OWNED.containsKey(runKey) && preparationLeft(runKey)) return collectOwned(runKey, params);
            if (JsonUtils.extractBooleanArgument(params, "cancel", false)) //$NON-NLS-1$
            {
                return cancelRun(runKey);
            }
            return collect(runKey, params);
        }
        return start(params);
    }

    /**
     * How long a run is waited for before the caller is given a key instead.
     * <p>
     * Long enough that a run over a handful of scenarios simply answers, short enough that nobody
     * sits on a connection through a suite.
     * </p>
     */
    private static final long ASYNC_FIRST_WAIT_MS = 20_000L;

    /**
     * The longest one poll may wait. A caller asking for more is answered Pending sooner and can
     * poll again; holding an HTTP handler for longer serves nobody.
     */
    private static final int MAX_POLL_WAIT_SEC = 120;

    /**
     * Comes back for a run that was still playing.
     *
     * @param runKey the key from the Pending reply.
     * @param params the call, read for how long to wait this time.
     * @return the result, or another Pending reply
     */
    private static final java.util.concurrent.ConcurrentMap<String, AtomicBoolean> PREPARATION_EXIT =
        new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentMap<String, OwnedVanessaRun> OWNED =
        new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ScheduledThreadPoolExecutor OWNED_MONITOR =
        new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "vanessa-owned-observer"); t.setDaemon(true); return t;
        });
    private static java.util.concurrent.ScheduledFuture<?> monitorTask;

    /**
     * Set before the monitor and the live containments are closed. A launch that reaches the
     * synchronized block after this must not start a client nobody will track.
     */
    private static final AtomicBoolean SHUTDOWN = new AtomicBoolean();

    private static synchronized void monitorOwnedRuns()
    {
        if (monitorTask == null || monitorTask.isDone())
        {
            OWNED_MONITOR.setRemoveOnCancelPolicy(true);
            monitorTask = OWNED_MONITOR.scheduleWithFixedDelay(() -> {
                OWNED.forEach((key, run) -> {
                    run.observe();
                    OwnedProcessContainment process = RUNNING.get(key);
                    if (!run.statusOnly && run.result() == null && process != null && process.isTreeAlive()) {
                        if (!process.established()) {
                            run.setPhase("containmentFailed");
                        }
                        else {
                            run.windows = ClientDialogReader.ofPid(process.pid(), ClientDialogReader.imagesFor(NAME));
                            if (run.windows.windows().stream().anyMatch(ClientDialogReader.Window::modal))
                                run.setPhase("modalBlocked");
                            else run.setPhase("unknown");
                        }
                    }
                    if (run.completedAt > 0 && !run.cleanupRequired() && System.currentTimeMillis() - run.completedAt > 300_000L)
                        if (OWNED.remove(key, run)) PREPARATION_EXIT.remove(key);
                });
                synchronized (VanessaTool.class) {
                    if (OWNED.isEmpty() && monitorTask != null) {
                        monitorTask.cancel(false);
                        monitorTask = null;
                    }
                }
            }, 1, 1, TimeUnit.SECONDS);
        }
    }

    @FunctionalInterface
    interface LaunchPort { OwnedProcessContainment start() throws Exception; }

    static OwnedProcessContainment launchOwned(String key, LaunchPort launch) throws Exception
    {
        synchronized (LAUNCHING)
        {
            if (SHUTDOWN.get() || CANCELLED.containsKey(key)) return null;
            OwnedProcessContainment process = launch.start();
            if (CANCELLED.containsKey(key) && process != null) {
                process.terminateAndAwait(STOP_WAIT_SEC * 1000L);
                // A release that cannot be confirmed is retained and reaches the run cleanup;
                // closing it here would publish a stop nobody observed.
                process.tryClose();
            }
            return process;
        }
    }

    static OwnedProcessContainment cancellationTarget(String key,
        AtomicReference<OwnedProcessContainment> reference)
    {
        OwnedProcessContainment process = reference.get();
        if (process != null) return process;
        synchronized (LAUNCHING)
        {
            CANCELLED.put(key, System.currentTimeMillis());
            return reference.get();
        }
    }

    /**
     * The production wiring of one owned run around its containment.
     * <p>
     * The liveness answer is the containment's, not a snapshot of {@code Process.descendants()}.
     * The stop path terminates the whole job and closes it only when the containment reports no
     * process; a stop that could not confirm that leaves the handle open and the run owned.
     * </p>
     *
     * @param key the run's key
     * @param reference the containment once the launch has published it
     * @param finish builds the answer once the tree is gone
     * @param release returns the infobase and the claim
     * @return the run the monitor observes
     */
    static OwnedVanessaRun ownRun(String key, AtomicReference<OwnedProcessContainment> reference,
        Supplier<String> finish, Runnable release)
    {
        return ownRun(key, reference, finish, () -> {
            release.run();
            return true;
        });
    }

    /**
     * The production wiring with a release that reports whether it completed.
     *
     * @param key the run's key
     * @param reference the containment once the launch has published it
     * @param finish builds the answer once the tree is gone
     * @param cleanup returns the infobase and the claim; {@code false} keeps the run owned
     * @return the run the monitor observes
     */
    static OwnedVanessaRun ownRun(String key, AtomicReference<OwnedProcessContainment> reference,
        Supplier<String> finish, BooleanSupplier cleanup)
    {
        return ownRun(key, reference, finish, cleanup, null, UnaryOperator.identity());
    }

    private static OwnedVanessaRun ownRun(String key, AtomicReference<OwnedProcessContainment> reference,
        Supplier<String> finish, BooleanSupplier cleanup, Runnable onCancel, UnaryOperator<String> afterCleanup)
    {
        return new OwnedVanessaRun(() -> {
            OwnedProcessContainment process = reference.get();
            return process == null || process.isTreeAlive();
        }, () -> {
            OwnedProcessContainment process = cancellationTarget(key, reference);
            if (process == null) return false;
            if (onCancel != null)
            {
                if (!process.isTreeAlive()) return true; // observation retries cleanup, without re-stopping
                onCancel.run();
                return process.terminateAndAwait(STOP_WAIT_SEC * 1000L);
            }
            boolean stopped = process.terminateAndAwait(STOP_WAIT_SEC * 1000L);
            if (!stopped) return false;
            return process.tryClose();
        }, finish, cleanup, afterCleanup);
    }

    /**
     * The answer of a retained unassigned root, always naming the run key.
     *
     * @param key the run's normal key
     * @param process the retained containment
     * @return the answer
     */
    static String unassignedRootAnswer(String key, OwnedProcessContainment process)
    {
        return ToolResult.error("The client could not be assigned to the owned " //$NON-NLS-1$
            + "containment. Its suspended root is retained; it never ran and no " //$NON-NLS-1$
            + "result files exist.") //$NON-NLS-1$
            .put("runKey", key) //$NON-NLS-1$
            .put("pid", process.pid()) //$NON-NLS-1$
            .put("cleanupRequired", true) //$NON-NLS-1$
            .put("containment", containmentOf(process)) //$NON-NLS-1$
            .put("containmentProof", containmentProofOf(process)) //$NON-NLS-1$
            .toJson();
    }

    /**
     * The containment that owned this run, as a read-only snapshot.
     *
     * @param process the containment, or {@code null} before one was published
     * @return the answer member
     */
    static String containmentOf(OwnedProcessContainment process)
    {
        if (process == null)
        {
            return "notStarted"; //$NON-NLS-1$
        }
        return process.established() ? "windowsJobObject" : "unassignedSuspended"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The recorded terminal proof, as a read-only snapshot.
     * <p>
     * This never asks the containment whether the tree is alive and never queries the
     * operating system: a close can terminate a tree without a zero observation, and a summary
     * must not manufacture one. {@link OwnedProcessContainment.Proof#NOT_PROVEN} is answered as
     * not yet proven even when the containment is already closed.
     * </p>
     *
     * @param process the containment, or {@code null}
     * @return the answer member
     */
    static String containmentProofOf(OwnedProcessContainment process)
    {
        if (process == null)
        {
            return "notYetProven"; //$NON-NLS-1$
        }
        switch (process.proof())
        {
            case JOB_OBJECT_ACTIVE_PROCESSES_ZERO:
                return "jobObjectActiveProcessesZero"; //$NON-NLS-1$
            case ROOT_HANDLE_EXIT:
                return "rootHandleExit"; //$NON-NLS-1$
            default:
                return "notYetProven"; //$NON-NLS-1$
        }
    }

    /**
     * Releases the containment first and only then runs the rest of the cleanup.
     * <p>
     * The split is the guarantee: a {@code tryClose()} that returns {@code false} leaves every
     * other resource untouched - the infobase hold, the claim, the composed scenario, the
     * parameters file, the run map, the cancellation mark and the client permit. The caller
     * retries; only a confirmed release runs {@code after}.
     * </p>
     *
     * @param process the containment, or {@code null} when none was published
     * @param after the remaining cleanup
     * @return {@code true} when the containment was released and {@code after} ran
     */
    static boolean releaseContainmentFirst(OwnedProcessContainment process, Runnable after)
    {
        if (process != null && !process.tryClose())
        {
            return false;
        }
        after.run();
        return true;
    }

    private static boolean preparationLeft(String key)
    {
        AtomicBoolean exited = PREPARATION_EXIT.get(key);
        return exited != null && exited.get();
    }

    public static int shutdownOwnedRuns()
    {
        SHUTDOWN.set(true);
        synchronized (VanessaTool.class) {
            if (monitorTask != null) monitorTask.cancel(false);
        }
        OWNED_MONITOR.shutdown();
        try { OWNED_MONITOR.awaitTermination(2, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        int unfinished;
        synchronized (LAUNCHING)
        {
            for (OwnedVanessaRun run : OWNED.values())
            {
                try { run.observe(); }
                catch (RuntimeException unavailable) { }
            }
            unfinished = (int) OWNED.values().stream().filter(r -> r.result() == null).count();
            // KILL_ON_JOB_CLOSE makes this the stop that leaves no owned writer behind. A launch
            // that has not reached LAUNCHING yet reads SHUTDOWN there and starts nothing.
            java.util.Iterator<Map.Entry<String, OwnedProcessContainment>> live =
                RUNNING.entrySet().iterator();
            while (live.hasNext())
            {
                Map.Entry<String, OwnedProcessContainment> entry = live.next();
                try
                {
                    if (entry.getValue().tryClose())
                    {
                        live.remove();
                    }
                }
                catch (RuntimeException alreadyGone) { }
            }
        }
        return unfinished;
    }

    public static boolean isOwnedLivePoll(String key, String starter, Map<String, String> args)
    {
        OwnedVanessaRun run = key == null ? null : OWNED.get(key);
        return NAME.equals(starter) && run != null && args != null
            && key.equals(args.get("runKey"))
            && (!args.containsKey("projectName") || java.util.Objects.equals(run.projectName, args.get("projectName")))
            && args.keySet().stream().allMatch(k -> java.util.Set.of("runKey", "waitSeconds", "cancel", "projectName").contains(k));
    }

    private static String collectOwned(String key, Map<String, String> args)
    {
        OwnedVanessaRun run = OWNED.get(key);
        if (run == null) return ToolResult.error("Owned run is no longer retained (collected or expired).").toJson();
        if (!isOwnedLivePoll(key, NAME, args))
            return ToolResult.error("An owned run poll accepts only runKey, waitSeconds and cancel.").toJson();
        if (JsonUtils.extractBooleanArgument(args, "cancel", false)) run.cancel();
        else if (SHUTDOWN.get() || OWNED_MONITOR.isShutdown()) run.observe();
        long waitMs = Math.max(0, Math.min(MAX_POLL_WAIT_SEC,
            JsonUtils.extractIntArgument(args, "waitSeconds", 20))) * 1000L;
        String result = run.await(waitMs);
        if (result == null && run.cleanupPending())
        {
            OwnedProcessContainment live = RUNNING.get(key);
            return ToolResult.success().put("operation", NAME).put("status", "Pending") //$NON-NLS-1$ //$NON-NLS-2$
                .put("runKey", key) //$NON-NLS-1$
                .put("elapsedMs", System.currentTimeMillis() - run.startedAt) //$NON-NLS-1$
                .put("phase", "cleanupRequired") //$NON-NLS-1$ //$NON-NLS-2$
                .put("cleanupRequired", true) //$NON-NLS-1$
                .put("retryable", true) //$NON-NLS-1$
                .put("heldResource", run.statusOnly ? "named manager cleanup" : "owned client containment")
                .put("containment", containmentOf(live)) //$NON-NLS-1$
                .put("containmentProof", containmentProofOf(live)) //$NON-NLS-1$
                .put("hint", run.statusOnly ? "Named manager cleanup is not confirmed. Poll this key again."
                    : "The client tree is stopped, but its containment release is not " //$NON-NLS-1$
                    + "confirmed. The infobase and the claim stay held. Poll this key again or " //$NON-NLS-1$
                    + "cancel it; the retry is bounded and does not claim a termination it did " //$NON-NLS-1$
                    + "not observe.") //$NON-NLS-1$
                .toJson();
        }
        if (result != null && run.cleanupRequired())
        {
            OwnedProcessContainment released = RUNNING.get(key);
            return ToolResult.error("The client exited, but an owned resource remains unresolved.")
                .put("runKey", key).put("cleanupRequired", true).put("retryable", false)
                .put("heldResource", "owned infobase lease") //$NON-NLS-1$ //$NON-NLS-2$
                .put("containment", containmentOf(released)) //$NON-NLS-1$
                .put("containmentProof", containmentProofOf(released)) //$NON-NLS-1$
                .toJson();
        }
        if (result != null && OWNED.remove(key, run)) {
            PREPARATION_EXIT.remove(key);
            return result;
        }
        OwnedProcessContainment live = RUNNING.get(key);
        ToolResult pending = ToolResult.success().put("operation", NAME).put("status", "Pending")
            .put("runKey", key).put("elapsedMs", System.currentTimeMillis() - run.startedAt)
            .put("phase", run.phase()).put("phaseSource", "ownedProcessLifecycle")
            .put("containment", containmentOf(live)) //$NON-NLS-1$
            .put("containmentProof", containmentProofOf(live)) //$NON-NLS-1$
            .put("phaseObservedAt", run.phaseObservedAt).put("progressAvailable", false)
            .put("progressUnavailableReason", "No verified Vanessa live-step feed is available.")
            .put("hint", "The owned client is retained. Poll this key or explicitly cancel it.");
        if (!run.statusOnly)
        {
            pending.put(ClientDialogReader.WINDOWS, run.windows.fields())
                .put(ClientDialogReader.ERROR, run.windows.error());
        }
        return pending.toJson();
    }

    private String collect(String runKey, Map<String, String> params)
    {
        if (OWNED.containsKey(runKey) && preparationLeft(runKey)) {
            PendingWorkRegistry.PendingEntry preparing = PendingWorkRegistry.VANESSA.get(runKey);
            if (preparing != null) PendingWorkRegistry.VANESSA.remove(runKey, preparing);
            return collectOwned(runKey, params);
        }
        PendingWorkRegistry registry = PendingWorkRegistry.VANESSA;
        registry.pruneExpired();
        PendingWorkRegistry.PendingEntry entry = registry.get(runKey);
        if (entry == null)
        {
            return ToolResult.error("runKey not found - the run finished and its result was " //$NON-NLS-1$
                + "already collected, it was cancelled, or it was abandoned long enough to be " //$NON-NLS-1$
                + "dropped. Whatever the scenarios reached before that stays written: read the " //$NON-NLS-1$
                + "infobase, not this answer, to find out what they did.").toJson(); //$NON-NLS-1$
        }
        long wait = Math.max(1000L, Math.min(MAX_POLL_WAIT_SEC,
            JsonUtils.extractIntArgument(params, "waitSeconds", 20)) * 1000L); //$NON-NLS-1$
        String done = entry.isDone() && !preparationLeft(runKey) ? null : entry.await(wait);
        if (done != null && preparationLeft(runKey))
        {
            registry.remove(runKey, entry);
            if (OWNED.containsKey(runKey)) return collectOwned(runKey, params);
            return done;
        }
        return ToolResult.success()
            .put("operation", NAME) //$NON-NLS-1$
            .put("status", "Pending") //$NON-NLS-1$ //$NON-NLS-2$
            .put("runKey", runKey) //$NON-NLS-1$
            .put("elapsedMs", entry.elapsedMs()) //$NON-NLS-1$
            .put("hint", "Still playing. Come back with the same runKey, or stop it with " //$NON-NLS-1$ //$NON-NLS-2$
                + "cancel=true.") //$NON-NLS-1$
            .toJson();
    }

    /**
     * Runs the scenarios, waiting for them or handing back a key to come back with.
     *
     * @param params the call's arguments.
     * @return the result, or a Pending reply
     */
    private String start(Map<String, String> params)
    {
        // Read before a preference, an infobase or a process: a call that names the route must be
        // answered as that route, and a call that names half of it must not fall back to the
        // legacy one because the other half was left out.
        String launchConfigurationName = JsonUtils.extractStringArgument(params,
            "launchConfigurationName"); //$NON-NLS-1$
        String testClientProfile = JsonUtils.extractStringArgument(params,
            "testClientProfile"); //$NON-NLS-1$
        if (NamedProfileVaParams.isNamed(launchConfigurationName, testClientProfile))
        {
            try
            {
                return namedProfile(params, launchConfigurationName, testClientProfile);
            }
            catch (RuntimeException | LinkageError unavailable)
            {
                return ToolResult.error("The named manager inputs could not be resolved. Nothing was started.").toJson();
            }
        }
        IPreferenceStore store = Activator.getDefault().getPreferenceStore();
        String epf = trimmed(store.getString(PrefKeys.PREF_VANESSA_EPF));
        String exe = trimmed(store.getString(PrefKeys.PREF_VANESSA_1C_EXE));
        if (epf == null || exe == null)
        {
            return ToolResult.error("vanessa is not configured. Set BOTH the Vanessa Automation .epf " //$NON-NLS-1$
                + "path and the 1C thick-client (1cv8.exe) path in EDT -> Window -> Preferences -> EDT " //$NON-NLS-1$
                + "MCP Server. Download vanessa-automation.epf from " //$NON-NLS-1$
                + "github.com/Pr-Mex/vanessa-automation. The run also needs a Vanessa-ready infobase " //$NON-NLS-1$
                + "reachable by the given connectionString.").toJson(); //$NON-NLS-1$
        }
        File epfFile = new File(epf);
        if (!epfFile.isFile())
        {
            return ToolResult.error("Configured Vanessa Automation .epf not found: " + epf).toJson(); //$NON-NLS-1$
        }
        File exeFile = new File(exe);
        if (!exeFile.isFile())
        {
            return ToolResult.error("Configured 1C thick client not found: " + exe).toJson(); //$NON-NLS-1$
        }

        String connectionString = JsonUtils.extractStringArgument(params, "connectionString"); //$NON-NLS-1$
        String infobaseFrom = null;
        InfobaseAddress.Address infobaseAddress = null;
        if (connectionString == null || connectionString.trim().isEmpty())
        {
            // The caller has EDT open, and EDT already knows which infobase the project belongs to
            // - it is the one update_database writes into. Making them type it again is asking for
            // what the environment holds, and a typed string can name a different infobase.
            String projectForInfobase = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
            IProject project = projectForInfobase == null || projectForInfobase.trim().isEmpty()
                ? null : ProjectResolver.resolve(projectForInfobase);
            InfobaseAddress.Address address = InfobaseAddress.ofProject(project);
            if (address.found())
            {
                connectionString = address.connectionString();
                infobaseFrom = address.name();
                infobaseAddress = address;
            }
        }
        if (connectionString == null || connectionString.trim().isEmpty())
        {
            return ToolResult.error("The infobase is not named. Pass projectName and the " //$NON-NLS-1$
                + "infobase the project is bound to is used, or connectionString to name one " //$NON-NLS-1$
                + "directly. A project with no infobase application, or one bound to a server " //$NON-NLS-1$
                + "infobase, has to be named directly.").toJson(); //$NON-NLS-1$
        }
        // The test manager is started with /IBConnectionString, which reads Usr= in this string.
        // The test client does not. Vanessa reads the client's path as File= or Srvr=/Ref=, and a
        // Usr field in that path becomes part of the catalog it looks for. The client blocks take
        // the user back out and pass it as /N in the additional parameters.
        connectionString = namingTheUser(connectionString,
            JsonUtils.extractStringArgument(params, "infobaseUser")); //$NON-NLS-1$
        String secretRefusal = whyASecretCannotBePassed(connectionString);
        if (secretRefusal != null)
        {
            return ToolResult.error(secretRefusal).toJson();
        }
        String[] paramsRefusal = new String[1];
        JsonObject extraVaParams =
            extraParams(JsonUtils.extractStringArgument(params, "vanessaParams"), paramsRefusal); //$NON-NLS-1$
        if (paramsRefusal[0] != null)
        {
            return ToolResult.error(paramsRefusal[0]).toJson();
        }
        String featurePathArg = JsonUtils.extractStringArgument(params, "featurePath"); //$NON-NLS-1$
        String scenarioText = JsonUtils.extractStringArgument(params, "scenarioText"); //$NON-NLS-1$
        String formToOpen = JsonUtils.extractStringArgument(params, "formToOpen"); //$NON-NLS-1$
        boolean hasPath = featurePathArg != null && !featurePathArg.trim().isEmpty();
        boolean hasText = scenarioText != null && !scenarioText.trim().isEmpty();
        boolean hasForm = formToOpen != null && !formToOpen.trim().isEmpty();
        // The list arguments are a fourth way of naming the scenario. Counted with the other
        // three, a call that brings only them reaches the composition below; counted afterwards,
        // that call has named nothing and is refused before any of it runs.
        boolean hasList = anyListArgumentGiven(params);
        String badlyNamed = whyTheScenarioIsNotNamed(hasPath, hasText, hasForm, hasList);
        if (badlyNamed != null)
        {
            return ToolResult.error(badlyNamed).toJson();
        }
        String openStep = JsonUtils.extractStringArgument(params, "openStep"); //$NON-NLS-1$
        String startStep = JsonUtils.extractStringArgument(params, "startStep"); //$NON-NLS-1$
        if (hasList)
        {
            String badlyMixed = whyTheListWayIsNotTheOnlyOne(hasPath, hasText, hasForm, openStep);
            if (badlyMixed != null)
            {
                return ToolResult.error(badlyMixed).toJson();
            }
            String notOneLine = whyStartStepIsNotOneLine(startStep);
            if (notOneLine != null)
            {
                return ToolResult.error(notOneLine).toJson();
            }
        }
        if (hasForm)
        {
            String badlyFormed = whyTheFormCannotBeNamed(formToOpen, openStep, startStep);
            if (badlyFormed != null)
            {
                return ToolResult.error(badlyFormed).toJson();
            }
            scenarioText = scenarioForForm(formToOpen.trim(), startStep, openStep);
            hasText = true;
        }
        ListActionArgs listAction = null;
        if (hasList)
        {
            String[] refused = new String[1];
            listAction = ListActionArgs.read(params, refused);
            if (refused[0] != null)
            {
                return ToolResult.error(refused[0]).toJson();
            }
            scenarioText = listAction.scenario(startStep);
            hasText = true;
        }

        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        File workingDir = null;
        if (projectName != null && !projectName.isEmpty())
        {
            IProject project = ProjectResolver.resolve(projectName);
            if (project == null)
            {
                return ProjectResolver.notFound(projectName).toJson();
            }
            if (project.getLocation() != null)
            {
                workingDir = project.getLocation().toFile();
            }
        }

        File featurePath = null;
        if (hasPath)
        {
            featurePath = resolveFeaturePath(featurePathArg.trim(), workingDir);
            if (!featurePath.exists())
            {
                return featurePathNotFound(featurePath);
            }
        }
        final String composedScenario = hasText ? scenarioText : null;
        // What identifies this run in its receipt: the feature the caller named, or the list
        // arguments that composed the scenario. A run given as text is named inside play(),
        // where the composed file's path is known; the text itself never goes.
        final Map<String, Object> receiptFilters = new java.util.LinkedHashMap<>();
        if (hasPath)
        {
            receiptFilters.put("featurePath", featurePath.getAbsolutePath()); //$NON-NLS-1$
        }
        else if (hasList)
        {
            for (String key : RECEIPT_LIST_KEYS)
            {
                String value = JsonUtils.extractStringArgument(params, key);
                if (value != null)
                {
                    receiptFilters.put(key, value);
                }
            }
        }
        final InfobaseAddress.Address settledAddress = infobaseAddress;
        final String settledInfobase = infobaseFrom;
        final String settledConnection = connectionString;

        boolean screenshots = JsonUtils.extractBooleanArgument(params, "screenshots", true); //$NON-NLS-1$
        if (listAction != null)
        {
            String captureOff = whyTheCaptureCannotBeOff(screenshots);
            if (captureOff != null)
            {
                return ToolResult.error(captureOff).toJson();
            }
        }
        boolean keepOpen = JsonUtils.extractBooleanArgument(params, "keepOpen", false); //$NON-NLS-1$
        int timeoutSec = JsonUtils.extractIntArgument(params, "timeoutSeconds", DEFAULT_TIMEOUT_SEC); //$NON-NLS-1$
        Integer namedPort = JsonUtils.extractIntegerArgument(params, "testClientPort"); //$NON-NLS-1$
        if (namedPort == null && params != null && params.containsKey("testClientPort")) //$NON-NLS-1$
        {
            return ToolResult.error("testClientPort is not a whole number a port can be: " //$NON-NLS-1$
                + "a port is 1 to " + HIGHEST_PORT + ". Read as a number it cannot be, the " //$NON-NLS-1$ //$NON-NLS-2$
                + "run would have started on the default port instead of the one named.").toJson(); //$NON-NLS-1$
        }
        Boolean askedManager = JsonUtils.extractBooleanArgumentNullable(params, "testManager"); //$NON-NLS-1$
        Boolean askedClient = JsonUtils.extractBooleanArgumentNullable(params, "testClient"); //$NON-NLS-1$
        // A list action and formToOpen both open a form. The step that starts TestClient has
        // nothing to start unless this run is a test manager and names the client, so an omitted
        // argument is turned on and an explicit false is refused before anything is launched.
        // Arbitrary scenarios default the manager on, but do not infer a second test client.
        boolean drivesForm = drivesAForm(listAction != null, hasForm);
        if (drivesForm)
        {
            String clientRefusal = whyAFormDrivingRunRefusesTheClient(askedManager, askedClient);
            if (clientRefusal != null)
            {
                return ToolResult.error(clientRefusal).toJson();
            }
        }
        final boolean settledWantsManager = wantsTestManager(askedManager);
        final boolean settledWantsTestClient = wantsTheClientTheFormNeeds(drivesForm, askedClient);
        final int settledClientPort = namedPort != null ? namedPort.intValue() : TEST_CLIENT_PORT;
        String portRefusal = whyThePortCannotBeUsed(settledClientPort);
        if (portRefusal != null)
        {
            return ToolResult.error(portRefusal).toJson();
        }
        if (timeoutSec <= 0)
        {
            timeoutSec = DEFAULT_TIMEOUT_SEC;
        }
        else if (timeoutSec > MAX_TIMEOUT_SEC)
        {
            timeoutSec = MAX_TIMEOUT_SEC;
        }
        if (listAction != null && listAction.waitSeconds > timeoutSec)
        {
            return ToolResult.error("windowWaitSeconds is " + listAction.waitSeconds //$NON-NLS-1$
                + ", above the run's own timeoutSeconds of " + timeoutSec //$NON-NLS-1$
                + ". The run would be killed before the step gave up waiting, and the answer " //$NON-NLS-1$
                + "would read as a stuck run rather than a window that never opened. Raise " //$NON-NLS-1$
                + "timeoutSeconds or lower windowWaitSeconds.").toJson(); //$NON-NLS-1$
        }

        // Everything the run needs is settled by now, so it can be handed to a job as it is.
        // Settled copies, because a job closes over what it is given and the timeout above is
        // clamped after it is read.
        final int settledTimeout = timeoutSec;
        final File settledExe = exeFile;
        final File settledEpf = epfFile;
        final File settledFeature = featurePath;
        // The keys each composing branch sets for itself: the capture keys wherever the
        // composed scenario saves its frame, and the asynchronous-step ceiling on the branch
        // whose step carries a wait.
        Boolean askedAddin = JsonUtils.extractBooleanArgumentNullable(params, "vanessaExt");
        String addinProblem = addinRefusal(drivesForm, askedAddin);
        if (addinProblem != null)
        {
            return ToolResult.error(addinProblem).toJson();
        }
        final JsonObject settledOurs = listAction != null ? listAction.ourKeys()
            : addinKeys(hasForm, askedAddin);
        final JsonObject settledSought = listAction != null ? listAction.sought() : null;
        // One key per run, not one per set of arguments. Coalescing belongs to reads whose
        // result can be handed to a second caller; a run drives a client against an infobase, so
        // two identical calls are two runs - and the second is refused below while the first goes.
        // Sharing a key let a second call take over the first caller's, and made the key stale
        // whenever a setting the run reads - the configured processor, for one - changed under it.
        String jobKey = PendingWorkRegistry.computeRunKey(NAME,
            java.util.UUID.randomUUID().toString());
        boolean async = JsonUtils.extractBooleanArgument(params, "async", false); //$NON-NLS-1$
        File runDirForJob = workingDir;
        PendingWorkRegistry registry = PendingWorkRegistry.VANESSA;
        registry.pruneExpired();
        PendingWorkRegistry.PendingEntry entry;
        synchronized (ADMISSION)
        {
            // Read and submit as one decision. Apart, two callers arriving together both find the
            // domain idle, and the second is queued behind a run that may take an hour instead of
            // being refused.
            if (SHUTDOWN.get() || OWNED_MONITOR.isShutdown()) return ToolResult.error("Vanessa is shutting down; no client was started.").toJson();
            java.util.List<String> going = new ArrayList<>(registry.unfinishedKeys());
            going.addAll(OWNED.keySet());
            if (!going.isEmpty())
            {
                return ToolResult.error(alreadyGoing(going)).toJson();
            }
            entry = registry.getOrStart(jobKey,
                () -> play(settledExe, settledEpf, settledConnection, settledFeature,
                    composedScenario, screenshots, keepOpen, settledTimeout,
                    settledClientPort, extraVaParams, settledOurs, settledSought, runDirForJob,
                    jobKey, settledInfobase, settledAddress, settledWantsTestClient,
                    settledWantsManager, receiptFilters, projectName));
            // The name a poll of this run arrives under, so a live key exempts only this tool's
            // own resumption path from the heavy gates.
            entry.startedBy = NAME;
            AtomicBoolean exited = new AtomicBoolean();
            PREPARATION_EXIT.put(jobKey, exited);
            entry.attachWorkExit(() -> exited.set(true));
        }
        long waitMs = async ? ASYNC_FIRST_WAIT_MS
            : ResponseDeadline.capWaitMillis(settledTimeout * 1000L);
        String done = entry.await(waitMs);
        if (done != null && preparationLeft(jobKey))
        {
            registry.remove(jobKey, entry);
            if (OWNED.containsKey(jobKey)) return collectOwned(jobKey, java.util.Map.of("runKey", jobKey, "waitSeconds",
                String.valueOf(async ? 0 : Math.max(0, settledTimeout - entry.elapsedMs() / 1000L))));
            return done;
        }
        return ResponseDeadline.noteCutWait(ToolResult.success()
            .put("operation", NAME) //$NON-NLS-1$
            .put("status", "Pending") //$NON-NLS-1$ //$NON-NLS-2$
            .put(ru.aiedt.mcp.server.support.PendingEnvelope.MARK, true)
            .put("runKey", jobKey) //$NON-NLS-1$
            .put("elapsedMs", entry.elapsedMs()) //$NON-NLS-1$
            .put("hint", "The scenarios are still playing. Come back with runKey=\"" //$NON-NLS-1$ //$NON-NLS-2$
                + jobKey + "\", or stop it with that key and cancel=true. Poll by the key: " //$NON-NLS-1$
                + "repeating the arguments does not find this run, and is refused while it " //$NON-NLS-1$
                + "goes."), //$NON-NLS-1$
            async ? ASYNC_FIRST_WAIT_MS : settledTimeout * 1000L, waitMs).toJson();
    }

    /**
     * Starts the named-profile route, without falling through to the legacy TestClient path.
     * <p>
     * The launch configuration is selected before the feature is read: the runtime-client type is
     * enumerated, exactly one configuration has to carry the exact name, and that configuration
     * has to name a project and an application. The selected project, not the request and not the
     * process working directory, is what a relative {@code featurePath}
     * is bound to. The selection reads the stored configuration only: no working copy is saved and
     * no configuration is created or repaired as a side effect of the call.
     * </p>
     *
     * @param params the call's arguments.
     * @param launchConfigurationName the value under the launch configuration argument.
     * @param testClientProfile the value under the profile argument.
     * @return a refusal, a Pending key, or the terminal status
     */
    private String namedProfile(Map<String, String> params,
        String launchConfigurationName, String testClientProfile)
    {
        String refusal = NamedProfileVaParams.whyThePairIsNotNamed(launchConfigurationName,
            testClientProfile);
        if (refusal == null)
        {
            refusal = NamedProfileVaParams.whyTheProfileCannotBeNamed(testClientProfile);
        }
        String scenarioText = JsonUtils.extractStringArgument(params, "scenarioText"); //$NON-NLS-1$
        String formToOpen = JsonUtils.extractStringArgument(params, "formToOpen"); //$NON-NLS-1$
        boolean hasText = scenarioText != null && !scenarioText.trim().isEmpty();
        boolean hasForm = formToOpen != null && !formToOpen.trim().isEmpty();
        if (refusal == null)
        {
            refusal = NamedProfileVaParams.whyTheScenarioIsNotOnePreparedFile(hasText, hasForm,
                anyListArgumentGiven(params));
        }
        if (refusal == null)
        {
            refusal = NamedProfileVaParams.whyAnArgumentIsRefused(params, START_STEP);
        }
        JsonObject extra = null;
        if (refusal == null)
        {
            String[] paramsRefusal = new String[1];
            extra = extraParams(
                JsonUtils.extractStringArgument(params, "vanessaParams"), paramsRefusal); //$NON-NLS-1$
            // The legacy reader names the key it refused and quotes the parser's tail, both of
            // which can carry the caller's own text. A named-profile answer repeats neither: the
            // route says that vanessaParams was refused, and why, in its own words.
            if (paramsRefusal[0] != null || NamedProfileVaParams.whyVaParamsIsUnsafe(extra) != null)
            {
                refusal = NamedProfileVaParams.whyTheVaParamsWereRefused();
            }
        }
        if (refusal != null)
        {
            return ToolResult.error(refusal).toJson();
        }
        String featurePathArg = JsonUtils.extractStringArgument(params, "featurePath"); //$NON-NLS-1$
        if (featurePathArg == null || featurePathArg.trim().isEmpty())
        {
            return ToolResult.error("featurePath is not named. The named-profile launch takes " //$NON-NLS-1$
                + "one prepared .feature file whose header selects the profile.").toJson(); //$NON-NLS-1$
        }
        RuntimeClientLaunchSelection.Selection selection = RuntimeClientLaunchSelection.selectIdentity(
            namedRuntime.launches().get(), launchConfigurationName,
            JsonUtils.extractStringArgument(params, "projectName")); //$NON-NLS-1$
        if (!selection.selected())
        {
            return ToolResult.error(selection.reason()).toJson();
        }
        String path = featurePathArg.trim();
        IProject project = namedRuntime.project().apply(selection.projectName());
        File projectLocation = null;
        if (!new File(path).isAbsolute() && project != null && project.getLocation() != null)
        {
            projectLocation = project.getLocation().toFile();
        }
        NamedProfileVaParams.BoundFeature bound = NamedProfileVaParams.bindFeaturePath(path,
            projectLocation);
        if (!bound.bound())
        {
            return ToolResult.error(bound.refusal()).toJson();
        }
        File featurePath = bound.file();
        refusal = featurePath.exists() ? NamedProfileVaParams.whyTheFeatureCannotCarryTheProfile(featurePath)
            : NamedProfileVaParams.whyTheFeatureIsNotThere();
        if (refusal != null)
        {
            return ToolResult.error(refusal).toJson();
        }
        RuntimeClientInfobaseBinding.Binding binding = RuntimeClientInfobaseBinding.bind(
            selection.configuration(), project, namedRuntime.applications().get());
        if (!binding.bound())
        {
            return ToolResult.error(binding.reason()).toJson();
        }
        File executable = namedConfiguredFile(PrefKeys.PREF_VANESSA_1C_EXE);
        File epf = namedConfiguredFile(PrefKeys.PREF_VANESSA_EPF);
        if (executable == null || epf == null)
        {
            return ToolResult.error("Configure the Vanessa EPF and 1C thick client before starting the named manager.").toJson();
        }
        if (!namedRuntime.containmentAvailable().getAsBoolean())
        {
            return ToolResult.error("The named manager requires Windows job-object containment. Nothing was started.").toJson();
        }

        String key = PendingWorkRegistry.computeRunKey(NAME, java.util.UUID.randomUUID().toString());
        boolean async = JsonUtils.extractBooleanArgument(params, "async", false);
        int timeout = Math.min(MAX_TIMEOUT_SEC, Math.max(1,
            JsonUtils.extractIntArgument(params, "timeoutSeconds", DEFAULT_TIMEOUT_SEC)));
        PendingWorkRegistry registry = PendingWorkRegistry.VANESSA;
        registry.pruneExpired();
        PendingWorkRegistry.PendingEntry entry;
        JsonObject settings = extra;
        synchronized (ADMISSION)
        {
            if (SHUTDOWN.get() || OWNED_MONITOR.isShutdown())
                return ToolResult.error("Vanessa is shutting down; no client was started.").toJson();
            List<String> going = new ArrayList<>(registry.unfinishedKeys());
            going.addAll(OWNED.keySet());
            if (!going.isEmpty()) return ToolResult.error(alreadyGoing(going)).toJson();
            entry = registry.getOrStart(key, () -> playNamed(key, selection, binding, project,
                executable, epf, featurePath, testClientProfile, settings));
            entry.startedBy = NAME;
            AtomicBoolean exited = new AtomicBoolean();
            PREPARATION_EXIT.put(key, exited);
            entry.attachWorkExit(() -> exited.set(true));
        }
        long waitMs = async ? 0L : ResponseDeadline.capWaitMillis(timeout * 1000L);
        String done = entry.await(waitMs);
        if (done != null && preparationLeft(key))
        {
            registry.remove(key, entry);
            if (OWNED.containsKey(key)) return collectOwned(key, Map.of("runKey", key, "waitSeconds",
                String.valueOf(async ? 0 : Math.max(0, timeout - entry.elapsedMs() / 1000L))));
            PREPARATION_EXIT.remove(key);
            return done;
        }
        return ResponseDeadline.noteCutWait(ToolResult.success().put("operation", NAME)
            .put("status", "Pending")
            .put(ru.aiedt.mcp.server.support.PendingEnvelope.MARK, true).put("runKey", key)
            .put("elapsedMs", entry.elapsedMs())
            .put("hint", "The named manager run is still going. Poll it with runKey=\"" + key + "\"."),
            async ? 0L : timeout * 1000L, waitMs).toJson();
    }

    private File namedConfiguredFile(String preference)
    {
        String value = trimmed(namedRuntime.preference().apply(preference));
        if (value == null) return null;
        File file = new File(value);
        return file.isAbsolute() && file.isFile() ? file : null;
    }

    private String playNamed(String key, RuntimeClientLaunchSelection.Selection selection,
        RuntimeClientInfobaseBinding.Binding binding, IProject project, File executable, File epf,
        File feature, String profile, JsonObject extra)
    {
        if (!THE_CLIENT.tryAcquire())
            return ToolResult.error("Another Vanessa client still owns the launch slot. Nothing was started.").toJson();
        AtomicBoolean slotReleased = new AtomicBoolean();
        Runnable releaseSlot = () -> {
            if (slotReleased.compareAndSet(false, true)) THE_CLIENT.release();
        };
        File runDir = null;
        Supplier<NamedLeaseRelease> releaseLease = null;
        AtomicReference<NamedLeaseRelease> leaseRelease = new AtomicReference<>();
        UnaryOperator<String> afterCleanup = answer -> namedRestoreAnswer(answer, leaseRelease.get());
        boolean handedOff = false;
        String notStarted = ToolResult.error("The named manager could not be prepared or started.").toJson();
        try
        {
            String refused = refusedBeforeLaunch(key);
            if (refused != null) return refused;
            runDir = namedRuntime.newDirectory().create();
            Map<String, String> environment = namedEnvironment(executable, runDir,
                namedRuntime.windowsLocation());
            if (environment == null)
                return ToolResult.error("Required Windows locations for the named manager are unavailable. Nothing was started.").toJson();

            File vaParams = new File(runDir, "VAParams.json");
            RuntimeClientAccountPreparation.Preparation command = RuntimeClientAccountPreparation.prepareManager(
                selection, binding, executable, epf, "StartFeaturePlayer;VAParams=" + vaParams.getAbsolutePath());
            if (!command.prepared()) return ToolResult.error(command.reason()).toJson();
            File reportDir = runDir;
            JsonObject settings = NamedProfileVaParams.build(feature, new File(reportDir, "junit.xml"),
                new File(runDir, "screenshots"), false, false, profile, extra);
            writeUtf8Bom(vaParams, prettyJson(settings));
            // Avoid taking a lease after an already-observed preparation cancellation.
            refused = refusedBeforeLaunch(key);
            if (refused != null) return refused;
            releaseLease = namedRuntime.lease().acquire(project, binding);
            if (releaseLease == null)
                return ToolResult.error("The selected infobase lease could not be confirmed. Nothing was started. Check its synchronization state in EDT.").toJson();
            Supplier<NamedLeaseRelease> ownedLease = releaseLease;
            AtomicReference<OwnedProcessContainment> ref = new AtomicReference<>();
            AtomicBoolean cancelled = new AtomicBoolean();
            OwnedVanessaRun owned = ownRun(key, ref,
                () -> namedTerminal(ref.get(), reportDir, profile, cancelled.get()), () -> {
                    OwnedProcessContainment process = ref.get();
                    if (!releaseNamedContainment(process) || !deleteNamedParams(vaParams)
                        || !releaseNamedLease(ownedLease, leaseRelease)) return false;
                    RUNNING.remove(key, process);
                    CANCELLED.remove(key);
                    releaseSlot.run();
                    return true;
                }, () -> cancelled.set(true), afterCleanup);
            owned.projectName = selection.projectName();
            owned.statusOnly = true;
            synchronized (LAUNCHING)
            {
                // Publish ownership and the returned handle together, under the cancellation lock.
                OwnedProcessContainment process = launchOwned(key, () -> namedRuntime.runner().start(
                    List.copyOf(command.command().command()), reportDir, environment));
                if (process == null)
                {
                    refused = refusedBeforeLaunch(key);
                    notStarted = refused != null ? refused : ToolResult.error("The named manager was not started.").toJson();
                }
                else
                {
                    ref.set(process);
                    RUNNING.put(key, process);
                    OWNED.put(key, owned);
                    handedOff = true;
                    if (!process.established()) owned.setPhase("containmentFailed");
                }
            }
            if (handedOff)
            {
                try { monitorOwnedRuns(); }
                catch (RuntimeException unavailable) { /* polling still observes the owned run */ }
                return "owned";
            }
        }
        catch (Exception | LinkageError failed)
        {
            if (handedOff) return "owned";
        }
        finally
        {
            if (!handedOff)
            {
                File params = runDir == null ? null : new File(runDir, "VAParams.json");
                Supplier<NamedLeaseRelease> lease = releaseLease;
                BooleanSupplier cleanup = () -> {
                    boolean removed = params == null || deleteNamedParams(params);
                    boolean released = lease == null || releaseNamedLease(lease, leaseRelease);
                    if (removed && released) releaseSlot.run();
                    return removed && released;
                };
                if (!cleanup.getAsBoolean())
                {
                    // No process was handed off, but an EDT lease or our parameters may remain.
                    // Retain the same key; even this failure is not terminal until cleanup settles.
                    String answer = notStarted;
                    OwnedVanessaRun retained = new OwnedVanessaRun(() -> false, () -> true,
                        () -> answer, cleanup, afterCleanup);
                    retained.projectName = selection.projectName();
                    retained.statusOnly = true;
                    OWNED.put(key, retained);
                    try { monitorOwnedRuns(); }
                    catch (RuntimeException unavailable) { /* polling still observes the owned run */ }
                }
                CANCELLED.remove(key);
            }
        }
        return afterCleanup.apply(notStarted);
    }

    private static boolean deleteNamedParams(File params)
    {
        try { Files.deleteIfExists(params.toPath()); return true; }
        catch (java.io.IOException | RuntimeException unavailable) { return false; }
    }

    private static boolean releaseNamedContainment(OwnedProcessContainment process)
    {
        try { return process.tryClose(); }
        catch (RuntimeException unavailable) { return false; }
    }

    private static boolean releaseNamedLease(Supplier<NamedLeaseRelease> lease,
        AtomicReference<NamedLeaseRelease> outcome)
    {
        NamedLeaseRelease release = outcome.get();
        if (release == null || release == NamedLeaseRelease.CLAIM_STILL_HELD)
        {
            try { release = lease.get(); }
            catch (RuntimeException | LinkageError unavailable) { return false; }
            outcome.set(release);
        }
        return release == NamedLeaseRelease.RESTORED || release == NamedLeaseRelease.RESTORE_FAILED;
    }

    private static String namedRestoreAnswer(String answer, NamedLeaseRelease outcome)
    {
        if (outcome != NamedLeaseRelease.RESTORE_FAILED) return answer;
        JsonObject result = com.google.gson.JsonParser.parseString(answer).getAsJsonObject();
        result.addProperty("infobaseRestored", false); //$NON-NLS-1$
        result.addProperty("retryable", false); //$NON-NLS-1$
        result.addProperty("hint", NAMED_RESTORE_HINT); //$NON-NLS-1$
        return result.toString();
    }

    private static Map<String, String> namedEnvironment(File executable, File runDir,
        java.util.function.Function<String, String> location)
    {
        java.util.LinkedHashMap<String, String> variables = new java.util.LinkedHashMap<>();
        for (String key : List.of("SystemRoot", "APPDATA", "LOCALAPPDATA", "USERPROFILE"))
        {
            String value = location.apply(key);
            if (value == null || value.length() > 1024) return null;
            Path path = Path.of(value);
            if (!path.isAbsolute() || !Files.isDirectory(path) || path.toString().contains(";")) return null;
            variables.put(key, path.normalize().toString());
        }
        Path system = Path.of(variables.get("SystemRoot")).resolve("System32");
        if (!Files.isDirectory(system) || executable.getParent().contains(";")) return null;
        variables.put("PATH", executable.getParent() + ";" + system);
        variables.put("TEMP", runDir.getAbsolutePath());
        variables.put("TMP", runDir.getAbsolutePath());
        return Map.copyOf(variables);
    }

    static Supplier<NamedLeaseRelease> leaseNamedInfobase(String subject, Supplier<BooleanSupplier> disconnect)
    {
        if (subject == null) return null;
        MonopolyLock.Claim claim = MonopolyLock.claim(subject, NAME);
        if (!claim.granted()) return null;
        boolean transferred = false;
        try
        {
            if (claim.held.unprotectedReason() != null || !claim.held.isStillHeld()) return null;
            BooleanSupplier restore = disconnect.get();
            if (restore == null) return null;
            transferred = true;
            return new Supplier<NamedLeaseRelease>()
            {
                private NamedLeaseRelease restored;

                @Override public NamedLeaseRelease get()
                {
                    if (restored == null)
                    {
                        try
                        {
                            restored = restore.getAsBoolean()
                                ? NamedLeaseRelease.RESTORED : NamedLeaseRelease.RESTORE_FAILED;
                        }
                        catch (RuntimeException | LinkageError unavailable)
                        {
                            restored = NamedLeaseRelease.RESTORE_FAILED;
                        }
                        finally
                        {
                            claim.close();
                        }
                        if (restored == NamedLeaseRelease.RESTORE_FAILED)
                            Activator.logWarning("Vanessa could not restore the infobase connection. " //$NON-NLS-1$
                                + NAMED_RESTORE_HINT);
                    }
                    return claim.held.isStillHeld() ? NamedLeaseRelease.CLAIM_STILL_HELD : restored;
                }
            };
        }
        finally
        {
            if (!transferred) claim.close();
        }
    }

    private static String namedTerminal(OwnedProcessContainment process, File runDir, String profile,
        boolean cancelled)
    {
        String setup = NamedProfileConnectEvidence.UNKNOWN;
        String scenario = NamedProfileConnectEvidence.UNKNOWN;
        if (!cancelled && process.established()
            && process.proof() == OwnedProcessContainment.Proof.JOB_OBJECT_ACTIVE_PROCESSES_ZERO)
        {
            NamedProfileConnectEvidence.Terminal terminal = NamedProfileConnectEvidence.terminal(runDir, profile);
            setup = terminal.setup();
            scenario = terminal.scenario();
        }
        ToolResult result = process.established() && "passed".equals(scenario) //$NON-NLS-1$
            ? ToolResult.success() : ToolResult.error("The named scenario did not report a pass."); //$NON-NLS-1$
        if (cancelled)
        {
            result = ToolResult.success().put("status", "Cancelled").put("clientStopped", true);
        }
        return result.put("managerLaunch", process.established() ? "started" : "containmentFailed") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .put("stockSetup", setup).put("scenario", scenario) //$NON-NLS-1$ //$NON-NLS-2$
            .put("exactPeer", NamedProfileConnectEvidence.UNKNOWN).toJson(); //$NON-NLS-1$
    }

    /**
     * Plays the scenarios and reads what they left behind.
     *
     * @param exeFile the client.
     * @param epfFile the Vanessa data processor it runs.
     * @param connectionString the infobase.
     * @param featurePath the scenarios, when they are a file that already exists.
     * @param composedScenario the scenarios as text, written into this run's own directory;
     *            exactly one of the two is given.
     * @param screenshots whether to capture one when a step fails.
     * @param keepOpen whether to leave the client running afterwards.
     * @param timeoutSec how long to wait for the run.
     * @param clientPort the port the test client listens on.
     * @param extraVaParams what the caller added to the Vanessa document.
     * @param oursVaParams the keys this tool sets on the branch the call took, or
     *            <code>null</code> on a branch that composes no scenario of its own.
     * @param sought what the composed scenario was after, named back in the answer, or
     *            <code>null</code> on a branch that composes none.
     * @param workingDir where to run.
     * @param jobKey the key this run is cancelled by.
     * @param infobaseName the infobase this resolved from the project, or <code>null</code>
     *            when the caller named the connection string itself.
     * @param infobaseAddress the infobase EDT holds, as it was resolved once, or
     *            <code>null</code> when the caller named the connection string itself.
     * @param withTestClient whether to name a test client for the start step to launch.
     * @param asTestManager whether the client is started as a test manager.
     * @param receiptFilters what identifies the run in its receipt, filled by the caller on the
     *            file and list branches and completed here on the text branch, once the composed
     *            file's path is known.
     * @param receiptProject the project the call named, or <code>null</code> when the infobase was
     *            named directly.
     * @return the answer
     */
    private String finishOwned(File epfFile, File junitFile, File shotsDir, File composedFile,
        String jobKey, String infobaseName, boolean asTestManager, Map<String, Object> receiptFilters,
        String receiptProject, JsonObject sought, ProcessResult pr) throws Exception
    {
        int timeoutSec = 0;
        boolean keepOpen = false;
        String heldBack = null;
        String leftBehind;
            // Removed here rather than in the finally: every answer below is built before a
            // finally runs, and the paths that need this most are the ones that go wrong.
            leftBehind = removeComposed(composedFile);

            if (pr.cancelledBeforeLaunch)
            {
                return ToolResult.success()
                    .put("operation", NAME) //$NON-NLS-1$
                    .put("status", "Cancelled") //$NON-NLS-1$ //$NON-NLS-2$
                    .put("runKey", jobKey) //$NON-NLS-1$
                    .put("clientStopped", false) //$NON-NLS-1$
                    .put("message", "The run was cancelled while it was preparing. No client " //$NON-NLS-1$
                        + "was started and the infobase was not touched by it.") //$NON-NLS-1$
                    .toJson();
            }
            Activator.logInfo("vanessa: exit=" + pr.exitCode + " timedOut=" + pr.timedOut //$NON-NLS-1$ //$NON-NLS-2$
                + " output:\n" + redactSecrets(pr.output)); //$NON-NLS-1$

            // A kept-open (or slow) run may have written the report before the process was
            // killed on timeout - prefer a real report over a bare timeout error.
            File resultDir = junitFile.getAbsoluteFile().getParentFile();
            boolean vanessaReported = AllureResultReader.resultsIn(resultDir).length > 0;
            if (!vanessaReported && !junitFile.isFile())
            {
                if (pr.timedOut)
                {
                    return timeoutAnswer(timeoutSec, keepOpen, heldBack, pr.output, pr.dialogs)
                        .put("composedScenarioLeftBehind", leftBehind) //$NON-NLS-1$
                        .put("infobaseNotReleased", heldBack).toJson(); //$NON-NLS-1$
                }
                String incomplete = whatTheDistributionIsMissing(epfFile);
                return ToolResult.error("Vanessa produced no result files (exit " + pr.exitCode //$NON-NLS-1$
                    + "). The run may not have started (bad connectionString, an unadopted Vanessa " //$NON-NLS-1$
                    + "extension in the infobase, a login window, or Vanessa-version-specific launch " //$NON-NLS-1$
                    + "parameters - the launched command and the key names of VAParams.json " //$NON-NLS-1$
                    + "are in the EDT .log). " //$NON-NLS-1$
                    + (incomplete == null ? "" : incomplete + " ") //$NON-NLS-1$
                    + tail(pr.output))
                    .put("composedScenarioLeftBehind", leftBehind).toJson(); //$NON-NLS-1$
            }

            JUnitRunOutcome results = vanessaReported
                ? AllureResultReader.parse(resultDir) : JUnitXmlReader.parse(junitFile);
            List<String> shots = collectScreenshots(shotsDir);
            java.util.Map<String, String> pathByName = new java.util.LinkedHashMap<>();
            for (String path : shots)
            {
                pathByName.put(new File(path).getName(), path);
            }
            List<JUnitRunOutcome.TestCase> broken = new ArrayList<>(results.getFailureDetails());
            broken.addAll(results.getErrorDetails());
            FailureScreenshots attributed =
                FailureScreenshots.attribute(broken, new ArrayList<>(pathByName.keySet()));

            String summary = results.getTotal() + " scenario steps, " + results.getPassed() //$NON-NLS-1$
                + " passed, " + results.getFailures() + " failed, " + results.getErrors() //$NON-NLS-1$ //$NON-NLS-2$
                + " errored, " + results.getSkipped() + " skipped"; //$NON-NLS-1$ //$NON-NLS-2$
            if (results.getTotal() == 0)
            {
                summary += " - WARNING: 0 scenarios ran (check featurePath, that the Vanessa " //$NON-NLS-1$
                    + "extension is adopted in the infobase, and any tag filter)"; //$NON-NLS-1$
            }

            ToolResult ok = ToolResult.success()
                .put("operation", NAME) //$NON-NLS-1$
                // Named when this worked it out from the project rather than being told: a run
                // against the wrong infobase looks exactly like a run against the right one.
                .put("infobase", infobaseName) //$NON-NLS-1$
                .put("passed", results.isPassed()) //$NON-NLS-1$
                .put("summary", summary) //$NON-NLS-1$
                .put("total", results.getTotal()) //$NON-NLS-1$
                .put("failures", results.getFailures()) //$NON-NLS-1$
                .put("errors", results.getErrors()) //$NON-NLS-1$
                .put("skipped", results.getSkipped()) //$NON-NLS-1$
                .put("screenshots", shots) //$NON-NLS-1$
                .put("composedScenarioLeftBehind", leftBehind) //$NON-NLS-1$
                .put("screenshotsByStep", attributed.byStep()) //$NON-NLS-1$
                .put("screenshotsNotAttributed", attributed.unattributed()) //$NON-NLS-1$
                .put("markdown", JUnitReportFormatter.format(results) //$NON-NLS-1$
                    + attributed.toMarkdown(pathByName));
            for (JUnitRunOutcome.TestCase failure : broken)
            {
                String hint = uiTypeHint(asTestManager, failure.message);
                if (hint != null) { ok.put("launchHint", hint); break; }
            }
            // The path the answer names is the one this run was read from, chosen by which of the
            // two the run actually produced.
            ok = withProducedPaths(ok, resultDir, junitFile, vanessaReported);
            // The run reached a result (a report after a timeout counts): file its receipt. The
            // write failing costs the receipt, never the answer.
            Map<String, Object> receiptFields = new java.util.LinkedHashMap<>();
            receiptFields.put("tool", NAME); //$NON-NLS-1$
            receiptFields.put("projectName", receiptProject); //$NON-NLS-1$
            receiptFields.put("filters", receiptFilters); //$NON-NLS-1$
            receiptFields.put("total", results.getTotal()); //$NON-NLS-1$
            receiptFields.put("passed", results.getPassed()); //$NON-NLS-1$
            receiptFields.put("failures", results.getFailures()); //$NON-NLS-1$
            receiptFields.put("errors", results.getErrors()); //$NON-NLS-1$
            receiptFields.put("skipped", results.getSkipped()); //$NON-NLS-1$
            receiptFields.put("reportPath", receiptReportPath(resultDir, junitFile, vanessaReported)); //$NON-NLS-1$
            receiptFields.put("screenshots", shots); //$NON-NLS-1$
            RunReceipts.Outcome receipt = RunReceipts.write(receiptFields);
            if (receipt.path != null)
            {
                ok.put("receiptPath", receipt.path.toString()); //$NON-NLS-1$
            }
            else
            {
                ok.put("receiptError", receipt.error); //$NON-NLS-1$
            }
            if (sought != null)
            {
                ok.put("sought", sought); //$NON-NLS-1$
                if (!results.isPassed())
                {
                    // A scenario that failed is a run that happened, not a call that went wrong:
                    // what was sought and what was on screen belong in the answer the same way.
                    String onScreen = onScreenOf(firstFailureOf(results));
                    ok.put("onScreen", onScreen); //$NON-NLS-1$
                    if (onScreen.isEmpty())
                    {
                        ok.put("onScreenNote", ON_SCREEN_EMPTY_NOTE); //$NON-NLS-1$
                    }
                }
            }
            return ok.toJson();
    }

    private String play(File exeFile, File epfFile, String connectionString, File featurePath,
        String composedScenario, boolean screenshots, boolean keepOpen,
        int timeoutSec, int clientPort, JsonObject extraVaParams, JsonObject oursVaParams,
        JsonObject sought, File workingDir, String jobKey,
        String infobaseName, InfobaseAddress.Address infobaseAddress, boolean withTestClient,
        boolean asTestManager, Map<String, Object> receiptFilters, String receiptProject)
    {
        String refused = refusedBeforeLaunch(jobKey);
        if (refused != null)
        {
            return refused;
        }
        // The client is only ever started under an authoritative containment. Refusing here is
        // the honest answer on a machine that cannot offer one: the alternative is a process-tree
        // snapshot that cannot see a child started just before its parent exits.
        String containmentRefusal = OwnedProcessContainments.unavailableReason();
        if (containmentRefusal != null)
        {
            return ToolResult.error(containmentRefusal).toJson();
        }
        boolean mine;
        try
        {
            mine = THE_CLIENT.tryAcquire(WAIT_FOR_THE_CLIENT_SEC, TimeUnit.SECONDS);
        }
        catch (InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
            return ToolResult.error("Interrupted while waiting for the running scenario run to " //$NON-NLS-1$
                + "finish.").toJson(); //$NON-NLS-1$
        }
        if (!mine)
        {
            return ToolResult.error(
                alreadyGoing(PendingWorkRegistry.VANESSA.unfinishedKeys())).toJson();
        }
        Path outDir = null;
        // Deleted when the run is over, whatever ended it. The directory itself is kept - the
        // caller reads the report and the screenshots out of it - and a scenario typing a
        // password would otherwise sit there beside them for as long as the directory does.
        File composedFile = null;
        String leftBehind = null;
        // Once the client is launched it may be reading the scenario, and an interrupt throws
        // out of the wait without stopping it. Raised by the launch itself, at the one point a
        // process exists: a missing executable and a denied start both throw on the way there,
        // and neither leaves anything holding the file.
        AtomicBoolean clientLaunched = new AtomicBoolean(false);
        boolean handedOff = false;
        MonopolyLock.Claim claim = null;
        InfobaseAddress.Hold hold = null;
        try
        {
            outDir = Files.createTempDirectory("ai-edt-vanessa"); //$NON-NLS-1$
            File shotsDir = new File(outDir.toFile(), "screenshots"); //$NON-NLS-1$
            shotsDir.mkdirs();
            File junitFile = new File(outDir.toFile(), "junit.xml"); //$NON-NLS-1$
            File paramsFile = new File(outDir.toFile(), "VAParams.json"); //$NON-NLS-1$
            File playing = scenarioFileFor(outDir.toFile(), featurePath);
            if (playing != featurePath)
            {
                // Recorded before the write, not after: a write that throws halfway leaves a
                // partial scenario, and nothing would be tracking it to remove.
                composedFile = playing;
                writeUtf8Bom(playing, withTheFramePath(composedScenario, shotsDir));
            }
            if (composedScenario != null && receiptFilters.isEmpty())
            {
                // The text stays out of the receipt - a scenario may type a password. Where it
                // was played from and how long it was is what identifies the run.
                receiptFilters.put("featurePath", playing.getAbsolutePath()); //$NON-NLS-1$
                receiptFilters.put("scenarioTextLength", //$NON-NLS-1$
                    Integer.valueOf(composedScenario.length()));
            }

            String vaParamsJson = buildVaParams(playing, junitFile, shotsDir, screenshots,
                keepOpen, connectionString, clientPort, timeoutSec, withTestClient,
                extraVaParams, oursVaParams);
            writeUtf8Bom(paramsFile, vaParamsJson);

            File runDir = workingDir != null ? workingDir : outDir.toFile();
            List<String> command =
                buildCommand(exeFile, connectionString, epfFile, paramsFile, asTestManager);
            // The connectionString may carry Pwd="..." - never log it in the clear.
            Activator.logInfo("vanessa: launching " + redactSecrets(String.join(" ", command)) //$NON-NLS-1$ //$NON-NLS-2$
                + "\nVAParams.json keys: " + keysOf(vaParamsJson)); //$NON-NLS-1$

            ProcessResult pr;
            String heldBack = null;
            // A file infobase admits one owner. While EDT holds it, the client starts and never
            // connects: the process lives out its whole deadline without one event reaching the
            // infobase log, and the answer reads as a run that timed out rather than one that
            // never began. The claim keeps the other thick-client operations out of an infobase
            // that is standing released.
            String subject = infobaseAddress == null || infobaseAddress.infobase() == null
                ? null : InfobaseIdentity.of(infobaseAddress.infobase());
            claim = subject == null ? null : MonopolyLock.claim(subject, "vanessa");
            if (claim != null && !claim.granted()) return ToolResult.error(claim.refusal()).toJson();
            hold = InfobaseAddress.release(infobaseAddress);
            heldBack = hold.why();
            final File ownedScenario = composedFile;
            final MonopolyLock.Claim ownedClaim = claim;
            final InfobaseAddress.Hold ownedHold = hold;
            final AtomicReference<OwnedProcessContainment> processRef = new AtomicReference<>();
            final String key = jobKey;
            final AtomicBoolean holdUnresolved = new AtomicBoolean();
            final AtomicBoolean permitReleased = new AtomicBoolean();
            OwnedVanessaRun owned = ownRun(key, processRef, () -> {
                OwnedProcessContainment process = processRef.get();
                if (process != null && !process.established())
                {
                    return unassignedRootAnswer(key, process);
                }
                ProcessResult ended = new ProcessResult();
                ended.exitCode = process == null ? -1 : process.exitCode();
                try {
                    return finishOwned(epfFile, junitFile, shotsDir, ownedScenario, key, infobaseName,
                        asTestManager, receiptFilters, receiptProject, sought, ended);
                } catch (Exception failed) {
                    return ToolResult.error("Vanessa result could not be read.").toJson();
                }
            }, () -> {
                OwnedProcessContainment process = processRef.get();
                releaseContainmentFirst(process, () -> {
                    boolean cleanupFailed = false;
                    try { ownedHold.close(); } catch (RuntimeException failed) {
                        cleanupFailed = true; holdUnresolved.set(true);
                    }
                    try { if (ownedClaim != null) ownedClaim.close(); }
                    catch (RuntimeException failed) { cleanupFailed = true; }
                    if (ownedScenario != null && removeComposed(ownedScenario) != null) cleanupFailed = true;
                    try { Files.deleteIfExists(paramsFile.toPath()); }
                    catch (java.io.IOException failed) { cleanupFailed = true; }
                    if (process != null) RUNNING.remove(key, process);
                    CANCELLED.remove(key);
                    if (!holdUnresolved.get() && (ownedClaim == null || !ownedClaim.held.isStillHeld())
                        && permitReleased.compareAndSet(false, true)) THE_CLIENT.release();
                    if (cleanupFailed) throw new IllegalStateException("Owned client exited; cleanup needs operator attention.");
                });
            });
            owned.ownershipHeld = () -> {
                boolean held = holdUnresolved.get() || (ownedClaim != null && ownedClaim.held.isStillHeld());
                if (!held && permitReleased.compareAndSet(false, true)) THE_CLIENT.release();
                return held;
            };
            owned.projectName = receiptProject;
            synchronized (LAUNCHING)
            {
                if (SHUTDOWN.get())
                    return ToolResult.error("Vanessa is shutting down; no client was started.").toJson();
                if (CANCELLED.containsKey(jobKey)) return refusedBeforeLaunch(jobKey);
                OWNED.put(jobKey, owned);
                try {
                    OwnedProcessContainment process = launchOwned(jobKey,
                        () -> OwnedProcessContainments.spawn(command, runDir));
                    if (process == null) {
                        OWNED.remove(jobKey, owned);
                        String cancelled = refusedBeforeLaunch(jobKey);
                        return cancelled != null ? cancelled
                            : ToolResult.error("Vanessa is shutting down; no client was started.").toJson();
                    }
                    processRef.set(process);
                    RUNNING.put(jobKey, process);
                    clientLaunched.set(true);
                    handedOff = true;
                    if (!process.established())
                    {
                        owned.setPhase("containmentFailed");
                    }
                } catch (ContainmentUnavailableException unavailable) {
                    OWNED.remove(jobKey, owned);
                    return ToolResult.error(unavailable.getMessage()).toJson();
                } catch (Exception failed) {
                    OwnedProcessContainment started = processRef.get();
                    boolean closed = false;
                    if (started != null)
                    {
                        try { closed = started.tryClose(); }
                        catch (RuntimeException alreadyGone) { closed = false; }
                    }
                    if (started != null && !closed)
                    {
                        // The containment is retained; keep the run under its normal key so the
                        // caller can poll or cancel it and shutdown can retry the release.
                        RUNNING.put(jobKey, started);
                        handedOff = true;
                        owned.setPhase("cleanupRequired");
                        return ToolResult.error("The client could not be released after a launch " //$NON-NLS-1$
                            + "failure; the run is retained under its key.") //$NON-NLS-1$
                            .put("runKey", jobKey) //$NON-NLS-1$
                            .put("pid", started.pid()) //$NON-NLS-1$
                            .put("cleanupRequired", true) //$NON-NLS-1$
                            .put("retryable", true) //$NON-NLS-1$
                            .put("phase", "cleanupRequired") //$NON-NLS-1$ //$NON-NLS-2$
                            .put("containment", containmentOf(started)) //$NON-NLS-1$
                            .put("containmentProof", containmentProofOf(started)) //$NON-NLS-1$
                            .toJson();
                    }
                    OWNED.remove(jobKey, owned);
                    throw failed;
                }
            }
            composedFile = null;
            try { monitorOwnedRuns(); }
            catch (RuntimeException unavailable) {
                Activator.logWarning("Vanessa observer unavailable; owned client remains tracked for polling.");
            }
            return "owned";
        }
        catch (Exception e)
        {
            Activator.logError("Error in vanessa", e); //$NON-NLS-1$
            String stillHere = scenarioAfterFailure(clientLaunched.get(), leftBehind, composedFile);
            composedFile = null;
            return ToolResult.error("Error running Vanessa: " + TextSuggest.safeMessage(e)) //$NON-NLS-1$
                .put("composedScenarioLeftBehind", stillHere).toJson(); //$NON-NLS-1$
        }
        finally
        {
            String stillThere = removeComposed(composedFile);
            if (stillThere != null)
            {
                Activator.logWarning("vanessa: the composed scenario could not be removed: " //$NON-NLS-1$
                    + stillThere);
            }
            if (!handedOff)
            {
                if (hold != null) hold.close();
                if (claim != null) claim.close();
                THE_CLIENT.release();
            }
            if (!handedOff && jobKey != null)
            {
                // The run is over however it ended. A cancel arriving now has nothing to stop and
                // must say so, rather than read a mark left behind by this one.
                CANCELLED.remove(jobKey);
            }
        }
        // The output dir (Vanessa's result files + screenshots) is intentionally NOT deleted: the
        // agent reads the returned screenshot paths. It is a temp dir the OS reclaims.
    }

    /**
     * Why neither way of naming the scenario will do, when neither will.
     * <p>
     * Both given is refused rather than resolved by precedence: nothing in the call says which was
     * meant, and running the wrong one drives a client against a live infobase.
     * </p>
     *
     * @param hasPath whether a feature path was given.
     * @param hasText whether the scenario arrived as text.
     * @return the refusal, or {@code null} when exactly one of them was given
     */
    static String whyTheScenarioIsNotNamed(boolean hasPath, boolean hasText)
    {
        return whyTheScenarioIsNotNamed(hasPath, hasText, false);
    }

    /**
     * Why this call does not say what to play, when the list arguments are not part of the question.
     *
     * @param hasPath whether a file or directory was named.
     * @param hasText whether the scenario itself was given.
     * @param hasForm whether a form to open was named, from which a scenario is composed.
     * @return the refusal, or <code>null</code>
     * @see #whyTheScenarioIsNotNamed(boolean, boolean, boolean, boolean)
     */
    static String whyTheScenarioIsNotNamed(boolean hasPath, boolean hasText, boolean hasForm)
    {
        return whyTheScenarioIsNotNamed(hasPath, hasText, hasForm, false);
    }

    /**
     * Why this call does not say what to play, or <code>null</code> when it does.
     * <p>
     * Four ways name a scenario, and a call carries exactly one of them: a file, the scenario
     * text, a form to open, or the list arguments that compose an action in a list. None of them,
     * and there is nothing to play; more than one, and the call does not say which was meant.
     * </p>
     *
     * @param hasPath whether a file or directory was named.
     * @param hasText whether the scenario itself was given.
     * @param hasForm whether a form to open was named, from which a scenario is composed.
     * @param hasList whether any list argument is present, which composes a scenario of its own.
     * @return the refusal, or <code>null</code>
     */
    static String whyTheScenarioIsNotNamed(boolean hasPath, boolean hasText, boolean hasForm,
        boolean hasList)
    {
        int named = (hasPath ? 1 : 0) + (hasText ? 1 : 0) + (hasForm ? 1 : 0) + (hasList ? 1 : 0);
        if (named > 1)
        {
            return "featurePath, scenarioText, formToOpen and the list arguments each name what " //$NON-NLS-1$
                + "to play, and only one of them can be it. Pass the path to a file that exists, " //$NON-NLS-1$
                + "the scenario text to be written for this run, the form to open and snapshot, " //$NON-NLS-1$
                + "or the list arguments."; //$NON-NLS-1$
        }
        if (named == 0)
        {
            return "featurePath is required (a .feature file or a directory), or scenarioText " //$NON-NLS-1$
                + "with the scenario itself, or formToOpen with the form to open and snapshot, or " //$NON-NLS-1$
                + "the list arguments (listKind, listName, column, columnValue and a button) to " //$NON-NLS-1$
                + "open a list, go to a row and capture what a button opened."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Why a form cannot be put into a scenario, or <code>null</code> when it can.
     * <p>
     * The name goes into a Gherkin step, and a step is one line with the name usually in quotes. A
     * name carrying a quote or a line break composes a scenario Vanessa reads as something else -
     * and the run then fails somewhere far from the cause, or worse, succeeds having done the
     * wrong thing.
     * </p>
     *
     * @param form the form the caller named.
     * @param openStep the wording, or <code>null</code> for the default.
     * @return the refusal, or <code>null</code>
     */
    static String whyTheFormCannotBeNamed(String form, String openStep)
    {
        return whyTheFormCannotBeNamed(form, openStep, null);
    }

    /**
     * Why a form cannot be put into a scenario, or <code>null</code> when it can.
     *
     * @param form the form the caller named.
     * @param openStep the wording that opens it, or <code>null</code> for the default.
     * @param startStep the wording that gets a client, or <code>null</code> for the default.
     * @return the refusal, or <code>null</code>
     */
    static String whyTheFormCannotBeNamed(String form, String openStep, String startStep)
    {
        if (startStep != null && (startStep.indexOf('\n') >= 0 || startStep.indexOf('\r') >= 0))
        {
            return "startStep is one step and therefore one line."; //$NON-NLS-1$
        }
        if (form == null || form.trim().isEmpty())
        {
            return "formToOpen is empty. Name the form the opening step expects."; //$NON-NLS-1$
        }
        if (form.indexOf('"') >= 0 || form.indexOf('\n') >= 0 || form.indexOf('\r') >= 0)
        {
            return "formToOpen carries a quote or a line break, and the name goes into one line " //$NON-NLS-1$
                + "of a scenario. Pass the name alone, or write the whole scenario in " //$NON-NLS-1$
                + "scenarioText."; //$NON-NLS-1$
        }
        String wording = openStep == null || openStep.trim().isEmpty() ? OPEN_STEP : openStep;
        if (!wording.contains("{form}")) //$NON-NLS-1$
        {
            return "openStep does not say where the form name goes. Put {form} in it, as in " //$NON-NLS-1$
                + OPEN_STEP + "."; //$NON-NLS-1$
        }
        if (wording.indexOf('\n') >= 0 || wording.indexOf('\r') >= 0)
        {
            return "openStep is one step and therefore one line."; //$NON-NLS-1$
        }
        return null;
    }

    /** Folders the multi-file distribution loads from beside its own file. */
    private static final String[] COMPANIONS = { "locales", "lib" }; //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * What a Vanessa distribution is missing beside its own file, or <code>null</code>.
     * <p>
     * Vanessa ships two ways. The single-file build carries everything; the ordinary one loads
     * companion processors from {@code locales} and {@code lib} next to itself and, when they are
     * not there, opens a modal naming a file nobody asked about and produces no report. The run
     * then spends its whole time budget waiting on a window, and the answer is a list of guesses -
     * none of which is the true one.
     * </p>
     * <p>
     * Only said when it is certainly true: a folder that is absent or empty beside a file whose
     * name does not mark it as the single-file build.
     * </p>
     *
     * @param epf the configured data processor.
     * @return the sentence to add to a failure, or <code>null</code> when nothing is missing
     */
    static String whatTheDistributionIsMissing(File epf)
    {
        if (epf == null || epf.getName().toLowerCase().contains("-single")) //$NON-NLS-1$
        {
            return null;
        }
        File beside = epf.getParentFile();
        if (beside == null)
        {
            return null;
        }
        List<String> missing = new ArrayList<>();
        for (String companion : COMPANIONS)
        {
            File folder = new File(beside, companion);
            String[] inside = folder.list();
            if (!folder.isDirectory() || inside == null || inside.length == 0)
            {
                missing.add(companion);
            }
        }
        if (missing.isEmpty())
        {
            return null;
        }
        return "This distribution is incomplete: " + String.join(" and ", missing) //$NON-NLS-1$ //$NON-NLS-2$
            + " beside " + epf.getName() + (missing.size() == 1 ? " is" : " are") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " missing or empty, and Vanessa loads companion processors from there before it " //$NON-NLS-1$
            + "runs anything. Point the preference at the single-file build instead."; //$NON-NLS-1$
    }

    /** How the scenario opens a form when the caller does not say otherwise. */
    static final String OPEN_STEP = "Я открываю общую форму \"{form}\""; //$NON-NLS-1$

    /** How the scenario gets a client to work in when the caller does not say otherwise. */
    static final String START_STEP =
        "Я запускаю сценарий открытия TestClient или подключаю уже существующий"; //$NON-NLS-1$

    /**
     * A scenario that opens one form and has it photographed.
     * <p>
     * The frame is saved by the step {@code И я сохраняю скриншот}, written by
     * {@link #frameAfterTheAction()}, into the run's screenshots directory - where
     * {@code КаталогOutputСкриншоты} points, which this tool already sets for every run, and
     * whose images the report reader already hands back. VanessaExt draws the test client's top
     * window into the file itself, so the frame is that window and not the screen, whatever
     * covers it.
     * </p>
     * <p>
     * Both step wordings are arguments with a default rather than text built into this file. They
     * belong to Vanessa and differ between its versions and between kinds of form: a list form and
     * an object form are opened by different words, and one wording nailed down here would fit one
     * of them. The same reasoning gave {@code vanessaParams} its open shape.
     * </p>
     *
     * @param form what to put where the wording says {@code {form}}.
     * @param startStep how to get a client, or <code>null</code> for {@link #START_STEP}.
     * @param openStep how to open the form, or <code>null</code> for {@link #OPEN_STEP}.
     * @return the scenario text
     */
    static String scenarioForForm(String form, String startStep, String openStep)
    {
        String opening = openStep == null || openStep.trim().isEmpty() ? OPEN_STEP : openStep;
        String starting = startStep == null || startStep.trim().isEmpty() ? START_STEP : startStep;
        return "#language: ru\n\n" //$NON-NLS-1$
            + "Функционал: Снимок формы\n\n" //$NON-NLS-1$
            + "Контекст:\n" //$NON-NLS-1$
            + "    Дано " + starting + "\n\n" //$NON-NLS-1$ //$NON-NLS-2$
            + "Сценарий: Снимок формы " + form + "\n" //$NON-NLS-1$ //$NON-NLS-2$
            + "    Когда " + opening.replace("{form}", form) + "\n" //$NON-NLS-1$ //$NON-NLS-2$
            + frameAfterTheAction()
            + "    И Я закрываю все окна клиентского приложения\n"; //$NON-NLS-1$
    }

    /**
     * The words each metadata kind's list is opened by, with {@code {list}} where the name goes.
     * <p>
     * Vanessa has no single "open a list" step: each kind is opened by its own wording, and the
     * words belong to Vanessa and differ between its versions. The map holds the spellings of the
     * step library this tool was verified against, one entry per kind it can open.
     * </p>
     */
    static final java.util.Map<String, String> LIST_OPEN_STEPS = listOpenSteps();

    /**
     * Fills {@link #LIST_OPEN_STEPS}.
     *
     * @return the kind to wording map, unmodifiable
     */
    private static java.util.Map<String, String> listOpenSteps()
    {
        java.util.Map<String, String> steps = new java.util.LinkedHashMap<>();
        steps.put("catalog", "Я открываю основную форму списка справочника \"{list}\""); //$NON-NLS-1$ //$NON-NLS-2$
        steps.put("document", "Я открываю основную форму списка документа \"{list}\""); //$NON-NLS-1$ //$NON-NLS-2$
        steps.put("documentJournal", "Я открываю основную форму журнала документов \"{list}\""); //$NON-NLS-1$ //$NON-NLS-2$
        steps.put("chartOfCharacteristicTypes", //$NON-NLS-1$
            "Я открываю основную форму списка плана видов характеристик \"{list}\""); //$NON-NLS-1$
        steps.put("chartOfAccounts", "Я открываю основную форму списка плана счетов \"{list}\""); //$NON-NLS-1$ //$NON-NLS-2$
        steps.put("chartOfCalculationTypes", //$NON-NLS-1$
            "Я открываю основную форму списка плана видов расчета \"{list}\""); //$NON-NLS-1$
        steps.put("informationRegister", //$NON-NLS-1$
            "Я открываю основную форму списка регистра сведений \"{list}\""); //$NON-NLS-1$
        steps.put("accumulationRegister", //$NON-NLS-1$
            "Я открываю основную форму списка регистра накопления \"{list}\""); //$NON-NLS-1$
        steps.put("accountingRegister", //$NON-NLS-1$
            "Я открываю основную форму списка регистра бухгалтерии \"{list}\""); //$NON-NLS-1$
        steps.put("calculationRegister", //$NON-NLS-1$
            "Я открываю основную форму списка регистра расчета \"{list}\""); //$NON-NLS-1$
        return java.util.Collections.unmodifiableMap(steps);
    }

    /** The names of the arguments that compose the list action; present means the branch is taken. */
    private static final String[] LIST_ARGUMENTS = {
        "listKind", "listName", "tableName", "column", "columnValue", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "whenSeveral", "buttonTitle", "buttonName", "windowTitle", "windowWaitSeconds"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

    /** The list arguments that name a run in its receipt: what was opened and what was pressed. */
    private static final String[] RECEIPT_LIST_KEYS = {
        "listKind", "listName", "tableName", "column", "columnValue", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "buttonName", "buttonTitle"}; //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Whether the call carries any of the list arguments, and so asks for the action they compose.
     * <p>
     * Asked by presence and not by validity: an empty {@code listKind} still names the branch, and
     * the refusal it earns is the one about the branch it asked for.
     * </p>
     *
     * @param params the call's arguments.
     * @return true when at least one list argument is present
     */
    static boolean anyListArgumentGiven(Map<String, String> params)
    {
        if (params == null)
        {
            return false;
        }
        for (String name : LIST_ARGUMENTS)
        {
            if (params.containsKey(name))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Why the list arguments cannot share the call with another way of naming what to play, or
     * <code>null</code> when they are alone.
     * <p>
     * One call, one way: the list arguments compose a scenario of their own, and a call that also
     * named a file, a text or a form says nothing about which of the two it meant to play - the
     * same refusal the older pairings earn. {@code openStep} is refused for the narrower reason
     * that it names one way of opening a form while {@code listKind} names another, and the
     * composed scenario opens the list by its own words.
     * </p>
     *
     * @param hasPath whether a feature path was given.
     * @param hasText whether the scenario itself was given.
     * @param hasForm whether a form to open was given.
     * @param openStep the wording the caller gave for opening, or <code>null</code>.
     * @return the refusal, or <code>null</code>
     */
    static String whyTheListWayIsNotTheOnlyOne(boolean hasPath, boolean hasText, boolean hasForm,
        String openStep)
    {
        if (hasPath || hasText || hasForm)
        {
            return "The list arguments (listKind, listName and the rest) compose the scenario on " //$NON-NLS-1$
                + "their own, and featurePath, scenarioText and formToOpen each name what to play " //$NON-NLS-1$
                + "as well. Pass one way: the list arguments, or one of those."; //$NON-NLS-1$
        }
        if (openStep != null && !openStep.trim().isEmpty())
        {
            return "openStep names one way of opening a form and listKind names another: the " //$NON-NLS-1$
                + "scenario composed from the list arguments opens the list by its own words. " //$NON-NLS-1$
                + "Leave openStep out, or write the whole scenario in scenarioText."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Why the step that gets a client cannot span lines, or <code>null</code> when it is one line.
     *
     * @param startStep the wording the caller gave, or <code>null</code>.
     * @return the refusal, or <code>null</code>
     */
    static String whyStartStepIsNotOneLine(String startStep)
    {
        if (startStep != null && (startStep.indexOf('\n') >= 0 || startStep.indexOf('\r') >= 0))
        {
            return "startStep is one step and therefore one line."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Why the capture cannot be switched off on the list action, or <code>null</code> when it is on.
     * <p>
     * The frame of the window the button opened is the point of the call, and the run's own
     * captures are what photograph a step that failed on the way to it. A caller switching them
     * off would be answered with a failure no picture was taken of - a run that looks fine until
     * the report says otherwise.
     * </p>
     *
     * @param screenshots whether the call asked for screenshots.
     * @return the refusal, or <code>null</code>
     */
    static String whyTheCaptureCannotBeOff(boolean screenshots)
    {
        if (screenshots)
        {
            return null;
        }
        return "screenshots=false leaves a failing step photographed by nothing: the frame " //$NON-NLS-1$
            + "after the action would be the only image the run writes, and a failure would be " //$NON-NLS-1$
            + "reported without a picture of what was on screen. Leave the argument out or pass " //$NON-NLS-1$
            + "true - the frame of the window the button opened is the point of this call."; //$NON-NLS-1$
    }

    /**
     * Whether this call opens a form, so the step that starts TestClient has to have a client.
     * <p>
     * A list action and {@code formToOpen} both compose a scenario that begins with that step and
     * then opens a form. File/text scenarios do not imply a test client; their test manager
     * defaults on independently, while an explicit false remains supported.
     * </p>
     *
     * @param hasListAction whether the call carried the list arguments
     * @param hasForm whether the call named {@code formToOpen}
     * @return whether the run drives a form
     */
    static boolean drivesAForm(boolean hasListAction, boolean hasForm)
    {
        return hasListAction || hasForm;
    }

    /**
     * Why a form-driving run cannot start, or <code>null</code> when it can.
     * <p>
     * An omitted argument is not a refusal: the run turns it on. An explicit {@code false} is,
     * because the step that starts TestClient then has no client to start. The UI-testing types
     * exist only under a test manager, and the start step launches the client this tool names.
     * </p>
     *
     * @param testManager what the caller passed, or <code>null</code> when left out
     * @param testClient what the caller passed, or <code>null</code> when left out
     * @return the refusal, or <code>null</code>
     */
    static String whyAFormDrivingRunRefusesTheClient(Boolean testManager, Boolean testClient)
    {
        boolean managerOff = Boolean.FALSE.equals(testManager);
        boolean clientOff = Boolean.FALSE.equals(testClient);
        if (!managerOff && !clientOff)
        {
            return null;
        }
        String which;
        if (managerOff && clientOff)
        {
            which = "testManager and testClient are false"; //$NON-NLS-1$
        }
        else if (managerOff)
        {
            which = "testManager is false"; //$NON-NLS-1$
        }
        else
        {
            which = "testClient is false"; //$NON-NLS-1$
        }
        return which + ". A list action and formToOpen open a form, and the step that starts " //$NON-NLS-1$
            + "TestClient has no client to start without both: the UI-testing types exist only " //$NON-NLS-1$
            + "under a test manager, and the start step launches the client this tool names, " //$NON-NLS-1$
            + "the one that opens the infobase of the run. Leave either argument out and it is " //$NON-NLS-1$
            + "turned on."; //$NON-NLS-1$
    }

    /** The test manager is on unless the caller explicitly disables it. */
    static boolean wantsTestManager(Boolean asked)
    {
        return !Boolean.FALSE.equals(asked);
    }

    /**
     * Whether the run names a test client.
     * <p>
     * On a form-driving call an omitted argument is on. An explicit false stays false, so a
     * refusal that was skipped cannot be turned into a run that claims the opposite. On any other
     * call the argument is off unless the caller asked.
     * </p>
     *
     * @param drivesForm whether this call opens a form
     * @param asked what the caller passed, or <code>null</code> when left out
     * @return whether the flag is on for the run
     */
    static boolean wantsTheClientTheFormNeeds(boolean drivesForm, Boolean asked)
    {
        if (Boolean.TRUE.equals(asked)) return true;
        if (Boolean.FALSE.equals(asked)) return false;
        return drivesForm;
    }

    static String addinRefusal(boolean composed, Boolean asked)
    {
        return composed && Boolean.FALSE.equals(asked)
            ? "Composed form/list actions require vanessaExt=true; false was refused before launch." : null;
    }

    static JsonObject addinKeys(boolean composed, Boolean asked)
    {
        if (composed) return screenshotKeys();
        if (asked == null) return null;
        JsonObject keys = new JsonObject();
        keys.addProperty("ИспользоватьКомпонентуVanessaExt", asked);
        return keys;
    }

    static String uiTypeHint(boolean manager, String message)
    {
        return !manager && message != null && message.contains("Тип не определен")
            && message.contains("Тестируемая")
            ? "UI-testing types require testManager=true. This run explicitly disabled the test manager; enable it and retry only if the scenario is safe to repeat." : null;
    }

    /**
     * {@code СпособСнятияСкриншотовВнешнейКомпонентой}: the current window of the test client.
     * <p>
     * Vanessa 1.2.042.19, the choice list on the screenshots page
     * ({@code VanessaAutomation/Forms/УправляемаяФорма/Ext/Form.xml}): 0 is the whole screen,
     * 1 is the current test client window, 2 is every window of the test client. A failure
     * screenshot reads this number off the settings, and so does the frame-saving step: it
     * passes no capture method of its own, so the frame the composed scenario saves is the test
     * client's top window rather than the screen.
     * </p>
     */
    static final int CLIENT_WINDOW = 1;

    /**
     * The keys that decide what the frame-saving step captures.
     * <p>
     * With the add-in pair written, Vanessa saves the frame through VanessaExt, and the step
     * reads {@link #CLIENT_WINDOW} off the settings as its capture method: the frame is the test
     * client's top window rather than the screen, whatever covers it. A screenshot command would
     * name a program this tool has no reason to assume is installed on the machine, so the add-in
     * is what these branches rely on. The keys are written on every branch that composes a
     * scenario carrying the frame step, and a failure screenshot honors the same method.
     * </p>
     *
     * @return the keys, ready to be merged into the run's document
     */
    static JsonObject screenshotKeys()
    {
        JsonObject o = new JsonObject();
        o.addProperty("ИспользоватьКомпонентуVanessaExt", true); //$NON-NLS-1$
        o.addProperty("ИспользоватьВнешнююКомпонентуДляСкриншотов", true); //$NON-NLS-1$
        o.addProperty("СпособСнятияСкриншотовВнешнейКомпонентой", CLIENT_WINDOW); //$NON-NLS-1$
        return o;
    }

    /**
     * The line that saves the frame of the window the action opened, once it is open.
     * <p>
     * Vanessa's own step {@code И я сохраняю скриншот} (1.2.042.19,
     * {@code features/Libraries/РаботаСФайлами/РаботаСФайлами/Forms/Форма/Ext/Form/Module.bsl}):
     * the file name carries an extension and the file's directory has to exist, which is why the
     * run creates its screenshots directory before the scenario is written. The step passes no
     * capture method of its own, so VanessaExt reads {@link #CLIENT_WINDOW} off the settings and
     * draws the test client's top window into the file itself - the frame is that window and not
     * the screen, whatever covers it. The path stands here as {@link #FRAME_PATH_TOKEN}, settled
     * by {@link #withTheFramePath(String, File)} once the run's directory exists.
     * </p>
     *
     * @return the line, already indented and terminated
     */
    static String frameAfterTheAction()
    {
        return "    И я сохраняю скриншот \"" + FRAME_PATH_TOKEN + "\"\n"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Where the frame file's path stands in a composed scenario until the run's directory exists. */
    static final String FRAME_PATH_TOKEN = "$AI-EDT-FRAME-PATH$"; //$NON-NLS-1$

    /** The frame file's name inside the run's screenshots directory. */
    static final String FRAME_FILE_NAME = "frame-after-action.png"; //$NON-NLS-1$

    /**
     * Puts the run's frame file where the composed scenario left the placeholder.
     * <p>
     * The scenario is composed before the run's directory exists, and the step takes an absolute
     * path whose directory has to be there. The whole path lands inside the step's own quotes, so
     * a directory name with spaces or Cyrillic in it stays one value of one step. A scenario
     * without the placeholder - one the caller wrote - is passed through unchanged.
     * </p>
     *
     * @param composedScenario the scenario text, or <code>null</code>.
     * @param shotsDir the run's screenshots directory, already created.
     * @return the scenario text with the frame path settled, or the text unchanged
     */
    static String withTheFramePath(String composedScenario, File shotsDir)
    {
        if (composedScenario == null || !composedScenario.contains(FRAME_PATH_TOKEN))
        {
            return composedScenario;
        }
        return composedScenario.replace(FRAME_PATH_TOKEN,
            new File(shotsDir, FRAME_FILE_NAME).getAbsolutePath());
    }

    /**
     * The window the failing step's own text names, or an empty string when it names none.
     * <p>
     * Two step families name one: a button that was not found writes {@code ТекущееОкно=} followed
     * by the active window's title, and a window that never opened is reported as
     * {@code Текущее окно <%3>.} - the title inside angle brackets, then the full stop that closes
     * the sentence. The brackets and that stop belong to Vanessa's sentence and are not part of
     * the title. Everything else Vanessa writes about a failure names no window at all, and an
     * empty string is what that honestly reads as - a title guessed at from anywhere else would
     * put a window on screen the run never saw.
     * </p>
     *
     * @param failureText the message of the failing step, as the report carries it.
     * @return the window title, or an empty string
     */
    static String onScreenOf(String failureText)
    {
        if (failureText == null || failureText.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        int buttonWindow = failureText.indexOf("ТекущееОкно="); //$NON-NLS-1$
        if (buttonWindow >= 0)
        {
            return restOfTheLine(failureText, buttonWindow + "ТекущееОкно=".length()); //$NON-NLS-1$
        }
        int waitedWindow = failureText.indexOf("Текущее окно "); //$NON-NLS-1$
        if (waitedWindow >= 0)
        {
            return titleInsideTheSentenceBrackets(
                restOfTheLine(failureText, waitedWindow + "Текущее окно ".length())); //$NON-NLS-1$
        }
        return ""; //$NON-NLS-1$
    }

    /**
     * The title Vanessa wrapped as {@code <%3>}, or the text unchanged when it is not wrapped.
     * <p>
     * The waiting step's refusal puts the active window's title between angle brackets. Those
     * brackets are the sentence's, the same shape as the count step's {@code <%1>}, and a caller
     * reading them back would be told the window is named {@code <Реализация товаров>} when its
     * title is {@code Реализация товаров}.
     * </p>
     *
     * @param value the remainder of the sentence, already without the closing full stop.
     * @return the title
     */
    private static String titleInsideTheSentenceBrackets(String value)
    {
        if (value.length() >= 2 && value.charAt(0) == '<' && value.charAt(value.length() - 1) == '>')
        {
            return value.substring(1, value.length() - 1).trim();
        }
        return value;
    }

    /**
     * The text from a position to the end of its line, without the full stop that closes the
     * sentence it was read out of.
     * <p>
     * Vanessa ends the waiting step's refusal with a full stop after the title it names; the stop
     * closes Vanessa's sentence and is not part of the title. A title that genuinely ends in one
     * loses it, which is the cheaper of the two readings.
     * </p>
     *
     * @param text the text to cut from.
     * @param from where the wanted part starts.
     * @return the rest of that line, trimmed
     */
    private static String restOfTheLine(String text, int from)
    {
        int end = text.indexOf('\n', from);
        int cr = text.indexOf('\r', from);
        if (cr >= 0 && (end < 0 || cr < end))
        {
            end = cr;
        }
        String value = (end < 0 ? text.substring(from) : text.substring(from, end)).trim();
        if (value.endsWith(".")) //$NON-NLS-1$
        {
            return value.substring(0, value.length() - 1).trim();
        }
        return value;
    }

    /**
     * The message of the first step that did not pass, or <code>null</code> when the report names
     * none.
     *
     * @param results the parsed report.
     * @return that message, or <code>null</code>
     */
    static String firstFailureOf(JUnitRunOutcome results)
    {
        if (!results.getFailureDetails().isEmpty())
        {
            return results.getFailureDetails().get(0).message;
        }
        if (!results.getErrorDetails().isEmpty())
        {
            return results.getErrorDetails().get(0).message;
        }
        return null;
    }

    /** Said beside an empty onScreen, so an honest empty is not read as a missing read. */
    static final String ON_SCREEN_EMPTY_NOTE =
        "The failing step's own text names no window, and no other is guessed at: onScreen is " //$NON-NLS-1$
            + "empty because Vanessa wrote nothing to read one from."; //$NON-NLS-1$

    /** Seconds the window-waiting step waits when the caller names none. */
    static final int DEFAULT_WINDOW_WAIT_SEC = 10;

    /**
     * The arguments of the list action, settled and validated as one thing.
     * <p>
     * Ten arguments that only mean anything together are read once, refused once and composed
     * once, rather than threaded through the caller a parameter at a time. What they settle into:
     * the scenario, the {@code sought} the answer names back, and the Vanessa keys the branch
     * needs for its capture.
     * </p>
     */
    static final class ListActionArgs
    {
        final String listKind;
        final String listName;
        final String tableName;
        final String column;
        final String columnValue;
        final boolean requireOne;
        final String buttonName;
        final String buttonTitle;
        final String windowTitle;
        final int waitSeconds;

        ListActionArgs(String listKind, String listName, String tableName, String column,
            String columnValue, boolean requireOne, String buttonName, String buttonTitle,
            String windowTitle, int waitSeconds)
        {
            this.listKind = listKind;
            this.listName = listName;
            this.tableName = tableName;
            this.column = column;
            this.columnValue = columnValue;
            this.requireOne = requireOne;
            this.buttonName = buttonName;
            this.buttonTitle = buttonTitle;
            this.windowTitle = windowTitle;
            this.waitSeconds = waitSeconds;
        }

        /**
         * Reads and settles the list arguments, or fills the refusal when they do not make a
         * scenario.
         * <p>
         * Every value lands inside a step's quotes - double quotes in most steps, single quotes in
         * a Gherkin table row - so a value carrying the quote it is wrapped in, or a line break,
         * is refused rather than composed into a scenario Vanessa would read as something else.
         * {@code column} and {@code columnValue} also land in a table cell, and a Gherkin table
         * splits that cell on every vertical bar, so a bar is refused there too. The one value
         * read exactly as given is {@code columnValue}: an empty string is a value there, looked
         * for as empty.
         * </p>
         *
         * @param params the call's arguments.
         * @param refusal filled with why the call cannot proceed, when it cannot.
         * @return the settled arguments, or <code>null</code> with the refusal filled
         */
        static ListActionArgs read(Map<String, String> params, String[] refusal)
        {
            String listKind = JsonUtils.extractStringArgument(params, "listKind"); //$NON-NLS-1$
            if (listKind == null || listKind.trim().isEmpty())
            {
                refusal[0] = "listKind is empty. Name the metadata kind of the list the scenario " //$NON-NLS-1$
                    + "opens: " + String.join(", ", LIST_OPEN_STEPS.keySet()) + "."; //$NON-NLS-1$ //$NON-NLS-2$
                return null;
            }
            listKind = listKind.trim();
            if (!LIST_OPEN_STEPS.containsKey(listKind))
            {
                refusal[0] = "listKind '" + listKind + "' names no metadata kind this tool can " //$NON-NLS-1$ //$NON-NLS-2$
                    + "open a list of: " + String.join(", ", LIST_OPEN_STEPS.keySet()) + "."; //$NON-NLS-1$ //$NON-NLS-2$
                return null;
            }
            String listName = JsonUtils.extractStringArgument(params, "listName"); //$NON-NLS-1$
            if (listName == null || listName.trim().isEmpty())
            {
                refusal[0] = "listName is empty. Name the metadata object whose list the " //$NON-NLS-1$
                    + "scenario opens."; //$NON-NLS-1$
                return null;
            }
            listName = listName.trim();
            String namedBadly = whyItCannotGoIntoAStep("listName", listName, false, '"'); //$NON-NLS-1$
            if (namedBadly != null)
            {
                refusal[0] = namedBadly;
                return null;
            }
            String tableName = JsonUtils.extractStringArgument(params, "tableName"); //$NON-NLS-1$
            if (tableName == null)
            {
                tableName = "Список"; //$NON-NLS-1$
            }
            else if (tableName.trim().isEmpty())
            {
                refusal[0] = "tableName is an empty string. The steps address the list's table by " //$NON-NLS-1$
                    + "name, and an empty one addresses nothing - leave the argument out and the " //$NON-NLS-1$
                    + "usual Список is used."; //$NON-NLS-1$
                return null;
            }
            else
            {
                tableName = tableName.trim();
                String tableBadly = whyItCannotGoIntoAStep("tableName", tableName, false, '"'); //$NON-NLS-1$
                if (tableBadly != null)
                {
                    refusal[0] = tableBadly;
                    return null;
                }
            }
            String column = JsonUtils.extractStringArgument(params, "column"); //$NON-NLS-1$
            if (column == null || column.trim().isEmpty())
            {
                refusal[0] = "column is empty. Name the caption of the column the row to act on " //$NON-NLS-1$
                    + "is found by."; //$NON-NLS-1$
                return null;
            }
            column = column.trim();
            // Both quote kinds: the column stands inside a Gherkin table row in single quotes and
            // inside the counting step's own double quotes. The bar is the table's own separator.
            String columnBadly = whyItCannotGoIntoAStep("column", column, true, '"', '\''); //$NON-NLS-1$
            if (columnBadly != null)
            {
                refusal[0] = columnBadly;
                return null;
            }
            String columnValue = JsonUtils.extractStringArgument(params, "columnValue"); //$NON-NLS-1$
            if (columnValue == null)
            {
                refusal[0] = "columnValue is missing. Name the value of the column the row is " //$NON-NLS-1$
                    + "found by - an empty string is a value and is looked for as empty, but the " //$NON-NLS-1$
                    + "argument has to be there to carry it."; //$NON-NLS-1$
                return null;
            }
            String valueBadly = whyItCannotGoIntoAStep("columnValue", columnValue, true, '"', '\''); //$NON-NLS-1$
            if (valueBadly != null)
            {
                refusal[0] = valueBadly;
                return null;
            }
            String whenSeveral = JsonUtils.extractStringArgument(params, "whenSeveral"); //$NON-NLS-1$
            boolean requireOne = true;
            if (whenSeveral != null && !whenSeveral.trim().isEmpty())
            {
                String asked = whenSeveral.trim();
                if ("first".equals(asked)) //$NON-NLS-1$
                {
                    requireOne = false;
                }
                else if (!"unique".equals(asked)) //$NON-NLS-1$
                {
                    refusal[0] = "whenSeveral '" + asked + "' is neither unique nor first. unique " //$NON-NLS-1$ //$NON-NLS-2$
                        + "(the default) demands exactly one matching row before moving to it; " //$NON-NLS-1$
                        + "first moves to the first match Vanessa meets and says nothing about " //$NON-NLS-1$
                        + "how many there were."; //$NON-NLS-1$
                    return null;
                }
            }
            String buttonName = JsonUtils.extractStringArgument(params, "buttonName"); //$NON-NLS-1$
            String buttonTitle = JsonUtils.extractStringArgument(params, "buttonTitle"); //$NON-NLS-1$
            boolean nameGiven = buttonName != null && !buttonName.trim().isEmpty();
            boolean titleGiven = buttonTitle != null && !buttonTitle.trim().isEmpty();
            if (nameGiven && titleGiven)
            {
                refusal[0] = "buttonTitle and buttonName both name the button to press. Pass one " //$NON-NLS-1$
                    + "of them: the scenario presses by title or by name, never both."; //$NON-NLS-1$
                return null;
            }
            if (!nameGiven && !titleGiven)
            {
                refusal[0] = "Neither buttonTitle nor buttonName names the button the scenario " //$NON-NLS-1$
                    + "presses. Pass one of them."; //$NON-NLS-1$
                return null;
            }
            if (nameGiven)
            {
                buttonName = buttonName.trim();
                buttonTitle = null;
                String nameBadly = whyItCannotGoIntoAStep("buttonName", buttonName, false, '\''); //$NON-NLS-1$
                if (nameBadly != null)
                {
                    refusal[0] = nameBadly;
                    return null;
                }
            }
            else
            {
                buttonTitle = buttonTitle.trim();
                buttonName = null;
                String titleBadly = whyItCannotGoIntoAStep("buttonTitle", buttonTitle, false, '"'); //$NON-NLS-1$
                if (titleBadly != null)
                {
                    refusal[0] = titleBadly;
                    return null;
                }
            }
            String windowTitle = JsonUtils.extractStringArgument(params, "windowTitle"); //$NON-NLS-1$
            if (windowTitle != null && !windowTitle.trim().isEmpty())
            {
                windowTitle = windowTitle.trim();
                String windowBadly = whyItCannotGoIntoAStep("windowTitle", windowTitle, false, '"'); //$NON-NLS-1$
                if (windowBadly != null)
                {
                    refusal[0] = windowBadly;
                    return null;
                }
            }
            else
            {
                windowTitle = null;
            }
            Integer named = JsonUtils.extractIntegerArgument(params, "windowWaitSeconds"); //$NON-NLS-1$
            if (named == null && params != null && params.containsKey("windowWaitSeconds")) //$NON-NLS-1$
            {
                refusal[0] = "windowWaitSeconds is not a whole number of seconds, and the " //$NON-NLS-1$
                    + "window-waiting step carries exactly that many in its text. Vanessa would " //$NON-NLS-1$
                    + "read whatever it was given, or nothing, and wait for a time nobody asked " //$NON-NLS-1$
                    + "for."; //$NON-NLS-1$
                return null;
            }
            int waitSeconds = named != null ? named.intValue() : DEFAULT_WINDOW_WAIT_SEC;
            if (waitSeconds < 1)
            {
                refusal[0] = "windowWaitSeconds is " + waitSeconds + ", and a window cannot be " //$NON-NLS-1$ //$NON-NLS-2$
                    + "waited for less than a second."; //$NON-NLS-1$
                return null;
            }
            return new ListActionArgs(listKind, listName, tableName, column, columnValue,
                requireOne, buttonName, buttonTitle, windowTitle, waitSeconds);
        }

        /**
         * Why a value cannot go into the step it is destined for, or <code>null</code> when it can.
         *
         * @param argument the argument the value came under, for the refusal to name.
         * @param value the value as it will be substituted.
         * @param inATableCell whether the value is written into a Gherkin table cell, which splits
         *            on every vertical bar.
         * @param quotes the quote characters the steps wrap this value in.
         * @return the refusal, or <code>null</code>
         */
        private static String whyItCannotGoIntoAStep(String argument, String value,
            boolean inATableCell, char... quotes)
        {
            for (char quote : quotes)
            {
                if (value.indexOf(quote) >= 0)
                {
                    return argument + " carries a quote, and the value goes inside that very " //$NON-NLS-1$
                        + "quote in a step. Pass the value alone, or write the whole scenario in " //$NON-NLS-1$
                        + "scenarioText."; //$NON-NLS-1$
                }
            }
            if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0)
            {
                return argument + " spans lines, and a step is one line of a scenario. Pass the " //$NON-NLS-1$
                    + "value alone, or write the whole scenario in scenarioText."; //$NON-NLS-1$
            }
            if (inATableCell && value.indexOf('|') >= 0)
            {
                return argument + " carries a vertical bar, and the value goes into a cell of a " //$NON-NLS-1$
                    + "Gherkin table, which splits the row on every bar. The step would look for " //$NON-NLS-1$
                    + "something other than the value that was passed. Pass the value alone, or " //$NON-NLS-1$
                    + "write the whole scenario in scenarioText."; //$NON-NLS-1$
            }
            return null;
        }

        /**
         * The scenario the arguments compose.
         * <p>
         * Every step is the wording of Vanessa's own step library, verbatim; what this method adds
         * is the order and the frame file. The row is demanded to be the only one before the move
         * unless {@code whenSeveral=first} said otherwise, the button is pressed by name or by
         * title, and the window is waited for, and {@link #frameAfterTheAction()} then saves the
         * frame of the window it opened into the run's screenshots directory.
         * </p>
         *
         * @param startStep how to get a client, or <code>null</code> for {@link #START_STEP}.
         * @return the scenario text
         */
        String scenario(String startStep)
        {
            String starting = startStep == null || startStep.trim().isEmpty()
                ? START_STEP : startStep.trim();
            StringBuilder s = new StringBuilder();
            s.append("#language: ru\n\n"); //$NON-NLS-1$
            s.append("Функционал: Снимок после действия\n\n"); //$NON-NLS-1$
            s.append("Контекст:\n"); //$NON-NLS-1$
            s.append("    Дано ").append(starting).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
            s.append("Сценарий: Действие в списке ").append(listName).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            s.append("    Когда ") //$NON-NLS-1$
                .append(LIST_OPEN_STEPS.get(listKind).replace("{list}", listName)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            if (windowTitle == null)
            {
                // The remembered title is what the different-from wait compares against; with a
                // named window there is nothing to remember.
                s.append("    И я запоминаю заголовок текущего окна как \"ОкноДо\"\n"); //$NON-NLS-1$
            }
            if (requireOne)
            {
                s.append("    И в таблице \"").append(tableName).append("\" 1 строк, у которых ") //$NON-NLS-1$ //$NON-NLS-2$
                    .append("колонка \"").append(column).append("\" \"Равно\" \"") //$NON-NLS-1$ //$NON-NLS-2$
                    .append(columnValue).append("\"\n"); //$NON-NLS-1$
            }
            s.append("    И в таблице \"").append(tableName).append("\" я перехожу к строке\n"); //$NON-NLS-1$ //$NON-NLS-2$
            s.append("        | '").append(column).append("' |\n"); //$NON-NLS-1$ //$NON-NLS-2$
            s.append("        | '").append(columnValue).append("' |\n"); //$NON-NLS-1$ //$NON-NLS-2$
            if (buttonName != null)
            {
                s.append("    И я нажимаю на кнопку с именем '").append(buttonName).append("'\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            else
            {
                s.append("    И я нажимаю на кнопку \"").append(buttonTitle).append("\"\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (windowTitle != null)
            {
                s.append("    И я жду открытия окна \"").append(windowTitle) //$NON-NLS-1$
                    .append("\" в течение ").append(waitSeconds).append(" секунд\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            else
            {
                s.append("    И я жду открытия окна отличного от \"$ОкноДо$\" в течение ") //$NON-NLS-1$
                    .append(waitSeconds).append(" секунд\n"); //$NON-NLS-1$
            }
            s.append(frameAfterTheAction());
            s.append("    И Я закрываю все окна клиентского приложения\n"); //$NON-NLS-1$
            return s.toString();
        }

        /**
         * What the answer names back as sought.
         * <p>
         * The button appears as the one value it was given - the title or the name - and the
         * window as either its named title or the remembered title it had to differ from.
         * </p>
         *
         * @return the sought object, ready for the answer
         */
        JsonObject sought()
        {
            JsonObject o = new JsonObject();
            o.addProperty("listKind", listKind); //$NON-NLS-1$
            o.addProperty("listName", listName); //$NON-NLS-1$
            o.addProperty("tableName", tableName); //$NON-NLS-1$
            o.addProperty("column", column); //$NON-NLS-1$
            o.addProperty("columnValue", columnValue); //$NON-NLS-1$
            o.addProperty("button", buttonName != null ? buttonName : buttonTitle); //$NON-NLS-1$
            if (windowTitle != null)
            {
                o.addProperty("windowTitle", windowTitle); //$NON-NLS-1$
            }
            else
            {
                o.addProperty("differentFrom", "$ОкноДо$"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            o.addProperty("windowWaitSeconds", waitSeconds); //$NON-NLS-1$
            return o;
        }

        /**
         * The Vanessa keys this branch of the call sets for itself.
         * <p>
         * The screenshot pair, and the asynchronous-step ceiling set to the same number the
         * waiting step carries in its text: Vanessa waits the greater of the key and the step's
         * own seconds, so a document from anywhere else with a larger key would hold the wait
         * above what the caller asked for.
         * </p>
         *
         * @return the keys, ready to be merged into the run's document
         */
        JsonObject ourKeys()
        {
            JsonObject o = screenshotKeys();
            o.addProperty("ТаймаутДляАсинхронныхШагов", waitSeconds); //$NON-NLS-1$
            return o;
        }
    }

    /**
     * The connection string with the user named in it, for the test manager.
     * <p>
     * The manager is started with {@code /IBConnectionString}, and that switch reads {@code Usr=}
     * in the string. The test client the start step launches does not. Vanessa 1.2.042.19,
     * {@code ПолучитьСтрокуЗапускаDesktopПриложение} in
     * {@code VanessaAutomation/Forms/УправляемаяФорма/Ext/Form/Module.bsl}, treats
     * {@code ПутьКИнфобазе} as a path. A string containing {@code File=} has {@code File=} removed,
     * every semicolon removed and one surrounding pair of quotes removed, and that result is
     * checked as a directory (lines 42778-42783, {@code УбратьКавычки} at 42685-42691). A missing
     * directory is {@code Каталог <%1> не найден} at 43058-43060. {@code Srvr=} becomes {@code /S}
     * and {@code ";Ref="} becomes a backslash (42786-42788), so a {@code Usr} field after
     * {@code Ref} stays on the server argument. A bare catalog, with no {@code =} and no semicolon,
     * is wrapped as {@code File="...";} when the directory exists (42946-42949). {@code ws=}
     * becomes {@code /WS} (42789-42790). The user reaches that client as {@code /N"..."} in
     * {@code ДопПараметры}, which the same procedure appends to the command line (42838-42844).
     * Vanessa writes that form itself: {@code ЗаполнитьДанныеТекущейИнфобазы} at 42631 and 42640,
     * and {@code features/Libraries/VB/step_definitions/VBForm/Forms/Форма/Ext/Form/Module.bsl}
     * line 144. The settings loader reads {@code TestClient.datatestclients} first
     * ({@code PathToInfobase} and {@code AddItionalParameters}, lines 51809 and 53172-53202, the
     * name table at 53407 and 53544) and the command-line runner then overwrites the row from
     * {@code КлиентыТестирования} (51872-51876, {@code ПрочитатьДанныеКлиентовТестирования} at
     * 27735-27736), so both blocks carry the same path and the same parameters.
     * {@link #pathTheTestClientOpens} and {@link #parametersTheTestClientReceives} take the user
     * back out of the string this method built.
     * </p>
     *
     * @param connectionString the infobase.
     * @param user the 1C user, or <code>null</code> when the caller named none.
     * @return the string, unchanged when there is no user to name
     */
    static String namingTheUser(String connectionString, String user)
    {
        if (connectionString == null || user == null || user.trim().isEmpty())
        {
            return connectionString;
        }
        String said = connectionString.trim();
        if (!said.endsWith(";")) //$NON-NLS-1$
        {
            said = said + ";"; //$NON-NLS-1$
        }
        return said + "Usr=\"" + user.trim() + "\";"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The path the test client is given: the connection string without its {@code Usr} field.
     * <p>
     * {@code File="catalog";} and {@code Srvr="server";Ref="base";} are the forms Vanessa converts
     * into a launch argument. A {@code Usr} field in either one is not a user to Vanessa; see
     * {@link #namingTheUser}. Quotes stay, including a semicolon inside them, because the field
     * split that drops them turns a path into a different path.
     * </p>
     *
     * @param connectionString the manager's string, which may name a user, or <code>null</code>.
     * @return the path, or <code>null</code> when there was no string
     */
    static String pathTheTestClientOpens(String connectionString)
    {
        return pathAndUser(connectionString)[0];
    }

    /**
     * The additional parameters the test client is given.
     * <p>
     * Empty when the string names no user. Otherwise {@code /N"..."}, the form Vanessa 1.2.042.19
     * writes in {@code ЗаполнитьДанныеТекущейИнфобазы} (lines 42631 and 42640 of
     * {@code VanessaAutomation/Forms/УправляемаяФорма/Ext/Form/Module.bsl}) and in the step at
     * {@code features/Libraries/VB/step_definitions/VBForm/Forms/Форма/Ext/Form/Module.bsl} line 144.
     * {@code ПолучитьСтрокуЗапускаDesktopПриложение} appends {@code ДопПараметры} to the command
     * line unchanged (42838-42844); {@code ЗапуститьСеанс1СЧерез1cv8} puts that line after the
     * executable (42893) and {@code ВыполнитьКомандуОСБезПоказаЧерногоОкна} in
     * {@code VanessaAutomation/Forms/ОбщегоНазначенияVA/Ext/Form/Module.bsl} writes it into a batch
     * file as one line (711) after doubling {@code %} only (674). The characters inside {@code /N}
     * are the decoded {@code Usr} value, the same name {@code /IBConnectionString} gives the test
     * manager. A quote in the name is written twice: a quoted parameter of the platform command
     * line carries a quote that way ({@code /IBName}, {@code /IBConnectionString}, {@code /C}), and
     * Vanessa's filler does not add a second escaping pass. The value is the last {@code Usr}
     * field.
     * </p>
     *
     * @param connectionString the manager's string, which may name a user, or <code>null</code>.
     * @return {@code /N"..."}, or an empty string when there is no user
     */
    static String parametersTheTestClientReceives(String connectionString)
    {
        String user = pathAndUser(connectionString)[1];
        if (user == null || user.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        return "/N\"" + user.replace("\"", "\"\"") + "\""; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /**
     * The connection string split into the path and the last user named in it.
     *
     * @param connectionString the string, or <code>null</code>.
     * @return the path at {@code [0]} and the user at {@code [1]}, the user <code>null</code>
     *         when none is named
     */
    private static String[] pathAndUser(String connectionString)
    {
        if (connectionString == null)
        {
            return new String[] {null, null};
        }
        StringBuilder kept = new StringBuilder();
        StringBuilder field = new StringBuilder();
        String user = null;
        boolean quoted = false;
        for (int i = 0; i < connectionString.length(); i++)
        {
            char c = connectionString.charAt(i);
            if (c == '"')
            {
                quoted = !quoted;
                field.append(c);
                continue;
            }
            if (c == ';' && !quoted)
            {
                user = keepOrDrop(field, kept, user, true);
                continue;
            }
            field.append(c);
        }
        user = keepOrDrop(field, kept, user, false);
        return new String[] {kept.toString(), user};
    }

    /**
     * Keeps one field, or remembers it when it is the user.
     *
     * @param field the field, quotes included, with no separator.
     * @param kept the path so far.
     * @param user the last user seen, or <code>null</code>.
     * @param hadSeparator whether a semicolon ended this field.
     * @return the user, replaced when this field names one
     */
    private static String keepOrDrop(StringBuilder field, StringBuilder kept, String user,
        boolean hadSeparator)
    {
        if (isUserField(field))
        {
            String value = valueOfField(field);
            if (!value.isEmpty())
            {
                user = value;
            }
        }
        else
        {
            kept.append(field);
            if (hadSeparator)
            {
                kept.append(';');
            }
        }
        field.setLength(0);
        return user;
    }

    /**
     * Whether this field is {@code Usr}, rather than a path that happens to contain those letters.
     *
     * @param field one field of a connection string.
     * @return true when the name before {@code =} is {@code Usr}
     */
    private static boolean isUserField(CharSequence field)
    {
        return "usr".equals(fieldName(field).toLowerCase(java.util.Locale.ROOT)); //$NON-NLS-1$
    }

    /**
     * The name of a field, up to the first {@code =} that is not inside quotes.
     *
     * @param field one field of a connection string.
     * @return the name, trimmed, quotes removed
     */
    private static String fieldName(CharSequence field)
    {
        StringBuilder name = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < field.length(); i++)
        {
            char c = field.charAt(i);
            if (c == '"')
            {
                quoted = !quoted;
                continue;
            }
            if (c == '=' && !quoted)
            {
                break;
            }
            name.append(c);
        }
        return name.toString().trim();
    }

    /**
     * The value of a field, read by the rules of a 1C connection string.
     * <p>
     * Quotes around the value are delimiters. A doubled quote inside them is one quote, and spaces
     * inside them stay, including at the edges, because those spaces are part of the name. An
     * unquoted value is trimmed: spaces outside quotes are not part of it.
     * </p>
     *
     * @param field one field of a connection string.
     * @return the value, or an empty string when the field has no {@code =}
     */
    private static String valueOfField(CharSequence field)
    {
        int separator = -1;
        boolean quoted = false;
        for (int i = 0; i < field.length(); i++)
        {
            char c = field.charAt(i);
            if (c == '"')
            {
                quoted = !quoted;
                continue;
            }
            if (c == '=' && !quoted)
            {
                separator = i;
                break;
            }
        }
        if (separator < 0)
        {
            return ""; //$NON-NLS-1$
        }
        int start = separator + 1;
        while (start < field.length() && field.charAt(start) <= ' ')
        {
            start++;
        }
        if (start >= field.length())
        {
            return ""; //$NON-NLS-1$
        }
        if (field.charAt(start) != '"')
        {
            int end = field.length();
            while (end > start && field.charAt(end - 1) <= ' ')
            {
                end--;
            }
            return field.subSequence(start, end).toString();
        }
        StringBuilder value = new StringBuilder();
        int i = start + 1;
        while (i < field.length())
        {
            char c = field.charAt(i);
            if (c == '"')
            {
                if (i + 1 < field.length() && field.charAt(i + 1) == '"')
                {
                    value.append('"');
                    i += 2;
                    continue;
                }
                break;
            }
            value.append(c);
            i++;
        }
        return value.toString();
    }

    /**
     * Where this run's scenario lives.
     * <p>
     * The file the caller named, or - when the scenario arrived as text - the place in the run's
     * own directory it will be written to, beside the report and the screenshots. Naming the place
     * without writing it is deliberate: the caller records the path first, so a write that fails
     * halfway still leaves something to remove.
     * </p>
     *
     * @param outDir the run's own directory.
     * @param featurePath the file the caller named, or {@code null} when the scenario is text.
     * @return the file to play; the same object when the caller named one
     */
    static File scenarioFileFor(File outDir, File featurePath)
    {
        return featurePath != null ? featurePath : new File(outDir, "composed.feature"); //$NON-NLS-1$
    }

    /**
     * Removes a scenario this run composed.
     *
     * @param composed the file, or {@code null} when the caller named their own.
     * @return the path when the file is still there afterwards, or {@code null} when it is gone
     */
    static String removeComposed(File composed)
    {
        if (composed == null || !composed.exists())
        {
            return null;
        }
        if (composed.delete() || !composed.exists())
        {
            return null;
        }
        // Held by the client that has not fully exited, or by a scanner. Said out loud rather than
        // swallowed: the directory is kept for the report, so a scenario that typed a password
        // stays beside it until somebody removes it.
        return composed.getAbsolutePath();
    }

    /** Resolves a relative featurePath against the project dir; leaves absolute paths as-is. */
    static File resolveFeaturePath(String featurePathArg, File workingDir)
    {
        File f = new File(featurePathArg);
        if (!f.isAbsolute() && workingDir != null)
        {
            return new File(workingDir, featurePathArg);
        }
        return f;
    }

    /** How many .feature files a not-found refusal names. */
    private static final int FEATURE_CANDIDATES = 5;

    /**
     * The refusal for a featurePath that is not there, naming what is.
     * <p>
     * A path that misses by one letter reads the same as one that misses by a whole directory, so
     * the refusal names the nearest .feature files of the directory the caller pointed into - or,
     * when that directory does not exist either, of the nearest ancestor that does, which is said
     * outright rather than left to be inferred from the names.
     * </p>
     *
     * @param asked the resolved path the caller asked for, known not to exist; relative to the
     *            working directory when no project resolved it
     * @return the refusal as a tool result document
     */
    static String featurePathNotFound(File asked)
    {
        File named = asked.getAbsoluteFile();
        StringBuilder refusal = new StringBuilder("featurePath not found: ") //$NON-NLS-1$
            .append(named.getAbsolutePath());
        File pointedAt = named.getParentFile();
        File searched = nearestExistingDirectory(pointedAt);
        if (searched != null && !searched.equals(pointedAt))
        {
            refusal.append(". The directory named does not exist; the nearest one that does is ") //$NON-NLS-1$
                .append(searched.getAbsolutePath());
        }
        List<File> nearest = nearestFeatureFiles(named, FEATURE_CANDIDATES);
        if (nearest.isEmpty())
        {
            refusal.append(". No .feature file exists there."); //$NON-NLS-1$
        }
        else
        {
            refusal.append(". Nearest .feature files: "); //$NON-NLS-1$
            for (int i = 0; i < nearest.size(); i++)
            {
                if (i > 0)
                {
                    refusal.append(", "); //$NON-NLS-1$
                }
                refusal.append(nearest.get(i).getName());
            }
            refusal.append('.');
        }
        return ToolResult.error(refusal.toString()).toJson();
    }

    /**
     * The .feature files nearest by name to one that was not found.
     * <p>
     * Ranked by edit distance between file names, so a misspelling is answered with what it was
     * meant to be rather than with an alphabetical sample. Only regular files of the one directory
     * count: a subdirectory's scenarios are not what a path into this directory was reaching for.
     * </p>
     *
     * @param named the path the caller asked for, known not to exist
     * @param limit how many names to answer with, at most
     * @return the nearest files, nearest first; empty when the directory holds none
     */
    static List<File> nearestFeatureFiles(File named, int limit)
    {
        File searched = nearestExistingDirectory(named.getAbsoluteFile().getParentFile());
        if (searched == null)
        {
            return List.of();
        }
        File[] files = searched.listFiles();
        if (files == null)
        {
            return List.of();
        }
        String wanted = named.getName().toLowerCase(Locale.ROOT);
        List<File> candidates = new ArrayList<>();
        for (File file : files)
        {
            if (file.isFile() && file.getName().toLowerCase(Locale.ROOT).endsWith(".feature")) //$NON-NLS-1$
            {
                candidates.add(file);
            }
        }
        candidates.sort((left, right) ->
        {
            int byDistance = Integer.compare(
                TextSuggest.levenshtein(wanted, left.getName().toLowerCase(Locale.ROOT)),
                TextSuggest.levenshtein(wanted, right.getName().toLowerCase(Locale.ROOT)));
            return byDistance != 0 ? byDistance : left.getName().compareToIgnoreCase(right.getName());
        });
        return candidates.size() > limit ? new ArrayList<>(candidates.subList(0, limit)) : candidates;
    }

    /**
     * The deepest ancestor of a directory that exists.
     *
     * @param dir the directory a path pointed into; may be {@code null}
     * @return that directory when it exists, else its nearest existing ancestor, or {@code null}
     *         when neither it nor any ancestor is there (a path whose every parent is missing)
     */
    private static File nearestExistingDirectory(File dir)
    {
        File searched = dir;
        while (searched != null && !searched.isDirectory())
        {
            searched = searched.getParentFile();
        }
        return searched;
    }

    /**
     * The Vanessa {@code VAParams.json} (Russian keys - Vanessa-version sensitive). Points
     * Vanessa at the feature path, names the test client the start step launches, asks for a
     * JUnit report and (optional) failure screenshots, and closes the client when done so the
     * poller detects exit. Only the key names of the result are logged: a value may carry a
     * secret.
     *
     * @param featurePath the scenarios, a file or a directory of them.
     * @param junitFile where Vanessa writes the report this run is read from.
     * @param shotsDir where Vanessa writes failure screenshots.
     * @param screenshots whether to capture one when a step fails.
     * @param keepOpen whether to leave the client running afterwards.
     * @param connectionString the infobase, as the test manager is started with it. {@code Usr} in
     *            it is taken out of the test client's path and passed as {@code /N}.
     * @param clientPort the port the test client listens on.
     * @param clientTimeoutSec the whole budget of the run; the client share of it is taken by
     *            {@link #clientWaitWithin(int)}.
     * @param withTestClient whether to name a test client for the start step to launch.
     * @param extra what the caller added to the Vanessa document, merged last.
     * @return the document, ready to be written
     */
    static String buildVaParams(File featurePath, File junitFile, File shotsDir,
        boolean screenshots, boolean keepOpen, String connectionString,
        int clientPort, int clientTimeoutSec, boolean withTestClient, JsonObject extra)
    {
        return buildVaParams(featurePath, junitFile, shotsDir, screenshots, keepOpen,
            connectionString, clientPort, clientTimeoutSec, withTestClient, extra, null);
    }

    /**
     * The Vanessa {@code VAParams.json}, with the keys of this call's own branch.
     *
     * @param featurePath the scenarios, a file or a directory of them.
     * @param junitFile where Vanessa writes the report this run is read from.
     * @param shotsDir where Vanessa writes failure screenshots.
     * @param screenshots whether to capture one when a step fails.
     * @param keepOpen whether to leave the client running afterwards.
     * @param connectionString the infobase, as the test manager is started with it. {@code Usr} in
     *            it is taken out of the test client's path and passed as {@code /N}.
     * @param clientPort the port the test client listens on.
     * @param clientTimeoutSec the whole budget of the run.
     * @param withTestClient whether to name a test client for the start step to launch.
     * @param extra what the caller added to the Vanessa document, merged last.
     * @param ours the keys this tool sets on the branch the call took - the capture keys
     *            wherever it composes a scenario that saves a frame, and the
     *            asynchronous-step ceiling on the branch whose step carries a wait - or
     *            <code>null</code> on a branch that composes none.
     * @return the document, ready to be written
     */
    static String buildVaParams(File featurePath, File junitFile, File shotsDir,
        boolean screenshots, boolean keepOpen, String connectionString,
        int clientPort, int clientTimeoutSec, boolean withTestClient, JsonObject extra,
        JsonObject ours)
    {
        JsonObject o = new JsonObject();
        // The step that starts TestClient has no client to start without this block: the run
        // answers "Тип не определен (ТестируемаяГруппаФормы)" with an empty client type and PID 0,
        // because the UI-testing types exist only once a client runs under the test manager.
        if (withTestClient)
        {
            o.add("TestClient", //$NON-NLS-1$
                testClient(connectionString, clientPort, clientWaitWithin(clientTimeoutSec)));
            // datatestclients only adds a row. The start step launches the current row, which
            // stays "Этот клиент" unless КлиентыТестирования names the row and activates it.
            // The command-line runner reads that key after the settings load, by the Russian
            // name, and the client type is stored as given - "Thin" would launch the thick client.
            o.add("КлиентыТестирования", //$NON-NLS-1$
                clientTheStartStepActivates(connectionString, clientPort));
        }
        // Without this Vanessa opens its own window and waits there. Every run then spends its
        // whole time budget on a form nobody is looking at, ends killed, and writes no report -
        // which reads exactly like a scenario that never started.
        o.addProperty("ВыполнитьСценарии", true); //$NON-NLS-1$
        // A directory of features, or the parent of a single .feature file.
        // getAbsoluteFile() first so getParentFile() is non-null even for a bare filename.
        File dir = featurePath.isDirectory() ? featurePath : featurePath.getAbsoluteFile().getParentFile();
        o.addProperty("КаталогФич", dir != null ? dir.getAbsolutePath() : featurePath.getAbsolutePath()); //$NON-NLS-1$
        if (!featurePath.isDirectory())
        {
            // The directory is what Vanessa loads from, so the file has to be named separately -
            // otherwise every other .feature sitting beside it plays too. Asked as isDirectory
            // and not as isFile, this decision and the one above cannot disagree about a path
            // that changed underneath them.
            com.google.gson.JsonArray only = new com.google.gson.JsonArray();
            only.add(featurePath.getAbsolutePath());
            o.add("СписокФичДляВыполнения", only); //$NON-NLS-1$
        }
        // Vanessa has no JUnit parameters of its own: its documented keys for a machine
        // readable result are the Allure pair, and the xml it writes there is what a JUnit
        // reader consumes. Asked under the names below, it writes nothing and reports nothing,
        // which reads as a run that produced no result.
        o.addProperty("ДелатьОтчетВФорматеАллюр", true); //$NON-NLS-1$
        o.addProperty("КаталогOutputAllureБазовый", //$NON-NLS-1$
            junitFile.getAbsoluteFile().getParentFile().getAbsolutePath());
        // The names Vanessa documents. Under any others it writes no screenshots and says
        // nothing, exactly as it wrote no report while the JUnit names were used.
        o.addProperty("ДелатьСкриншотПриВозникновенииОшибки", screenshots); //$NON-NLS-1$
        o.addProperty("КаталогOutputСкриншоты", shotsDir.getAbsolutePath()); //$NON-NLS-1$
        // The names Vanessa documents. Under any others the run ends when Vanessa itself
        // decides to, and the test client it started is left behind.
        o.addProperty("ЗакрытьTestClientПослеЗапускаСценариев", !keepOpen); //$NON-NLS-1$
        o.addProperty("ЗавершитьРаботуСистемы", !keepOpen); //$NON-NLS-1$
        if (ours != null)
        {
            // Merged before the caller's own, though the passthrough is barred from carrying these
            // names anyway: the order is a statement about whose keys these are, not a defence.
            for (java.util.Map.Entry<String, com.google.gson.JsonElement> e : ours.entrySet())
            {
                o.add(e.getKey(), e.getValue());
            }
        }
        if (extra != null)
        {
            for (java.util.Map.Entry<String, com.google.gson.JsonElement> e : extra.entrySet())
            {
                o.add(e.getKey(), e.getValue());
            }
        }
        return prettyJson(o);
    }

    /** The port the test client listens on when the caller names none. */
    static final int TEST_CLIENT_PORT = 48010;

    /**
     * The profile name both client tables carry, so they name one row.
     * <p>
     * {@code datatestclients} merges by this name, and {@code КлиентыТестирования} finds the same
     * row and makes it the current one. A second name would be a second client the start step
     * never launches.
     * </p>
     */
    static final String TEST_CLIENT_PROFILE = "AiEdt"; //$NON-NLS-1$

    /**
     * The longest the run waits for the test client to answer. A client that has not come up
     * within this is not coming, and without a ceiling a long suite would spend its whole
     * budget waiting for one that never will.
     */
    static final int TEST_CLIENT_WAIT_CEILING_SEC = 600;

    /**
     * Why the test client cannot be told to listen on the given port.
     * <p>
     * Vanessa writes the number down as it is given, and a client told to listen on a number
     * that is not a port simply does not listen - the start step then fails for a reason that
     * names neither the port nor this tool.
     * </p>
     *
     * @param port the port the caller named.
     * @return the refusal, or <code>null</code> when the port can be used
     */
    static String whyThePortCannotBeUsed(int port)
    {
        if (port >= 1 && port <= HIGHEST_PORT)
        {
            return null;
        }
        return "testClientPort is " + port + ", which is not a port: a port is 1 to " //$NON-NLS-1$ //$NON-NLS-2$
            + HIGHEST_PORT + ". Vanessa writes the number down as given, and a client told to " //$NON-NLS-1$
            + "listen on it does not listen."; //$NON-NLS-1$
    }

    /** The highest port a client can be told to listen on. */
    static final int HIGHEST_PORT = 65535;

    /** The most that is held back for Vanessa to write its report and exit. */
    private static final int REPORT_RESERVE_CEILING_SEC = 60;

    /** The share of a small budget held back, when a whole minute would be most of it. */
    private static final int RESERVE_SHARE = 3;

    /**
     * Seconds Vanessa waits for the test client, out of the run's own budget.
     * <p>
     * Kept under the budget so Vanessa reaches its own timeout, writes the report and exits
     * before this tool kills the process, and under a ceiling so a long suite does not spend
     * all of its time on a client that is not coming. What is held back is a third of the
     * budget or a minute, whichever is smaller, so a short run keeps a reserve too.
     * </p>
     *
     * @param budgetSec the whole budget of the run.
     * @return the seconds to wait for the client
     */
    static int clientWaitWithin(int budgetSec)
    {
        // A whole minute is most of a small budget, so what is held back is a share of it
        // until the budget is large enough for the minute to be the smaller of the two.
        int reserve = Math.min(REPORT_RESERVE_CEILING_SEC,
            Math.max(1, budgetSec / RESERVE_SHARE));
        return Math.max(1, Math.min(budgetSec - reserve, TEST_CLIENT_WAIT_CEILING_SEC));
    }

    /**
     * The {@code TestClient} block of VAParams: which infobase the client opens, on which port and
     * as which client type.
     *
     * @param connectionString the infobase, as the test manager is started with it. {@code Usr} in
     *            it is taken out of the test client's path and passed as {@code /N}.
     * @param clientPort the port the client listens on.
     * @param clientTimeoutSec seconds Vanessa waits for the client to answer. Taken from the
     *            run's own budget up to {@link #TEST_CLIENT_WAIT_CEILING_SEC}.
     * @return the block, holding one client
     */
    static JsonObject testClient(String connectionString, int clientPort, int clientTimeoutSec)
    {
        JsonObject client = new JsonObject();
        client.addProperty("Name", TEST_CLIENT_PROFILE); //$NON-NLS-1$
        client.addProperty("PathToInfobase", pathTheTestClientOpens(connectionString)); //$NON-NLS-1$
        client.addProperty("PortTestClient", clientPort); //$NON-NLS-1$
        // Vanessa spells this key with that capital I. Correcting it leaves the key unread.
        // The value is /N"user" when the connection string names one, and empty when it does not.
        // Usr stays out of the path: Vanessa derives a directory from File= and a server argument
        // from Srvr= and Ref=, and a user field in that string becomes part of either.
        client.addProperty("AddItionalParameters", //$NON-NLS-1$
            parametersTheTestClientReceives(connectionString));
        client.addProperty("ClientType", "Thin"); //$NON-NLS-1$ //$NON-NLS-2$
        client.addProperty("ComputerName", "localhost"); //$NON-NLS-1$ //$NON-NLS-2$
        com.google.gson.JsonArray clients = new com.google.gson.JsonArray();
        clients.add(client);
        JsonObject block = new JsonObject();
        block.addProperty("runtestclientwithmaximizedwindow", true); //$NON-NLS-1$
        block.addProperty("testclienttimeout", clientTimeoutSec); //$NON-NLS-1$
        block.add("datatestclients", clients); //$NON-NLS-1$
        return block;
    }

    /**
     * The row the start step launches: the same profile as {@code datatestclients}, made current.
     * <p>
     * Vanessa 1.2.042.19 reads {@code КлиентыТестирования} by that name
     * ({@code ПолучитьЗначениеПараметра} matches the key or its upper case, not the English
     * alias) and requires {@code Имя}, {@code ТипКлиента}, {@code ПутьКИнфобазе},
     * {@code ДопПараметры} and {@code ИмяКомпьютера}. {@code АктивизироватьСтроку} defaults to
     * true and sets the current row, which is the row
     * {@code ЯЗапускаюСценарийОткрытияTestClientИлиПодключаюУжеСуществующий} launches.
     * {@code ТипКлиента} is stored as given, so it is {@code Тонкий} and not {@code Thin}.
     * {@code ПутьКИнфобазе} is {@link #pathTheTestClientOpens} and {@code ДопПараметры} is
     * {@link #parametersTheTestClientReceives}, the same split the English block carries: the
     * command-line runner overwrites the row from this block after the English one has loaded.
     * </p>
     *
     * @param connectionString the infobase, as the test manager is started with it. {@code Usr} in
     *            it is taken out of the path and passed as {@code /N}.
     * @param clientPort the port the client listens on.
     * @return one row, ready to be the value of {@code КлиентыТестирования}
     */
    static com.google.gson.JsonArray clientTheStartStepActivates(String connectionString,
        int clientPort)
    {
        JsonObject row = new JsonObject();
        row.addProperty("Имя", TEST_CLIENT_PROFILE); //$NON-NLS-1$
        row.addProperty("ПутьКИнфобазе", pathTheTestClientOpens(connectionString)); //$NON-NLS-1$
        row.addProperty("ПортЗапускаТестКлиента", clientPort); //$NON-NLS-1$
        row.addProperty("ДопПараметры", parametersTheTestClientReceives(connectionString)); //$NON-NLS-1$
        row.addProperty("ТипКлиента", "Тонкий"); //$NON-NLS-1$ //$NON-NLS-2$
        row.addProperty("ИмяКомпьютера", "localhost"); //$NON-NLS-1$ //$NON-NLS-2$
        row.addProperty("АктивизироватьСтроку", true); //$NON-NLS-1$
        com.google.gson.JsonArray rows = new com.google.gson.JsonArray();
        rows.add(row);
        return rows;
    }

    /**
     * The parameters this tool sets because it reads the result back from where they point.
     * <p>
     * Moving the report or the screenshot directory would leave the run reading an empty file and
     * reporting that nothing failed; leaving the client open would leave the run waiting for an
     * exit that never comes. A caller asking for one of these is told so rather than obeyed.
     * </p>
     */
    static final java.util.Set<String> OURS_TO_SET = lowerCased(
        "ДелатьОтчетВФорматеАллюр", "КаталогOutputAllureБазовый", //$NON-NLS-1$ //$NON-NLS-2$
        "ЗакрытьTestClientПослеЗапускаСценариев", "ЗавершитьРаботуСистемы", //$NON-NLS-1$ //$NON-NLS-2$
        // Turned off, Vanessa opens its window and waits there: the run spends its whole budget on
        // a form nobody is looking at and writes no report.
        "ВыполнитьСценарии", //$NON-NLS-1$
        // The passthrough takes values and lists of them, so it cannot carry the object this block
        // needs; what it can carry is a value that replaces the block with something the start step
        // cannot use. Its port and its deadline are arguments of this tool instead.
        "TestClient", //$NON-NLS-1$
        // The row the start step launches. A passthrough replacing it would leave the current
        // row on "Этот клиент" while the answer still said the run opened the project's base.
        "КлиентыТестирования", //$NON-NLS-1$
        // These come from arguments of this tool. Letting the passthrough set them too would mean
        // the later one silently wins, and the caller who passed screenshots=true would be told it
        // ran with screenshots while it did not.
        "КаталогФич", "ДелатьСкриншотПриВозникновенииОшибки", //$NON-NLS-1$ //$NON-NLS-2$
        "КаталогOutputСкриншоты", "СписокФичДляВыполнения", //$NON-NLS-1$ //$NON-NLS-2$
        // The screenshot pair, the capture method and the asynchronous-step ceiling, set by the
        // branches that compose a scenario of their own. Letting the passthrough carry any of
        // them would raise the ceiling above the seconds the caller named, turn the capture off
        // while the answer still promised a frame, or put the whole screen back where a failure
        // screenshot was asked for the test client's window.
        "ИспользоватьКомпонентуVanessaExt", "ИспользоватьВнешнююКомпонентуДляСкриншотов", //$NON-NLS-1$ //$NON-NLS-2$
        "СпособСнятияСкриншотовВнешнейКомпонентой", //$NON-NLS-1$
        "ТаймаутДляАсинхронныхШагов"); //$NON-NLS-1$

    /**
     * The English names Vanessa's name table gives keys this tool sets, lower-cased.
     * <p>
     * {@code ТаблицаИменНоваяСтрока} reads {@code useaddin} as
     * {@code ИспользоватьКомпонентуVanessaExt}, {@code useaddinforscreencapture} as
     * {@code ИспользоватьВнешнююКомпонентуДляСкриншотов}, {@code screencaptureaddinmethod} as
     * {@code СпособСнятияСкриншотовВнешнейКомпонентой}, {@code timeoutforasynchronoussteps}
     * as {@code ТаймаутДляАсинхронныхШагов}, and {@code testclienttable} as
     * {@code КлиентыТестирования}. They are not keys this tool writes - the document carries the
     * Russian names - so they do not belong in {@link #OURS_TO_SET}, whose census is the keys
     * that were written. A passthrough carrying one is merged after those keys. The settings
     * loader then skips {@code клиентытестирования}, so the English name would be dropped and
     * the current row would stay whatever it was. The capture method is the exception it does
     * assign by the Russian name, which is why the English alias is barred here too.
     * </p>
     */
    static final java.util.Set<String> OURS_BY_ENGLISH_NAME = lowerCased(
        "useaddin", "useaddinforscreencapture", "screencaptureaddinmethod", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "timeoutforasynchronoussteps", "testclienttable"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Field names a connection string carries a password under that no rule would catch.
     * <p>
     * The platform names most of them after the word - Pwd, DBPwd, SPwd - and one after neither:
     * WSP, the web-server password. Four were found one at a time, each after the previous list
     * looked complete, which is why the rule below asks what a name READS like and this set only
     * holds what the rule cannot see.
     * </p>
     */
    private static final java.util.Set<String> SECRET_FIELDS =
        lowerCased("WSP", "/P"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * The given names, lower-cased, as an unmodifiable set.
     *
     * @param names the names.
     * @return them, ready to be compared against a lower-cased name
     */
    private static java.util.Set<String> lowerCased(String... names)
    {
        java.util.Set<String> set = new java.util.LinkedHashSet<>();
        for (String name : names)
        {
            set.add(name.toLowerCase(java.util.Locale.ROOT));
        }
        return java.util.Collections.unmodifiableSet(set);
    }

    /**
     * Splits a connection string into its fields, leaving a semicolon inside quotes alone.
     * <p>
     * A path may carry one - {@code File="C:\\Bases\\archive;old"} - and treating it as a
     * separator turned an innocent call into a refusal.
     * </p>
     *
     * @param connectionString the string.
     * @return its fields
     */
    static java.util.List<String> fieldsOf(String connectionString)
    {
        java.util.List<String> fields = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < connectionString.length(); i++)
        {
            char c = connectionString.charAt(i);
            if (c == '"')
            {
                quoted = !quoted;
                continue;
            }
            if (c == ';' && !quoted)
            {
                fields.add(current.toString());
                current.setLength(0);
                continue;
            }
            current.append(c);
        }
        fields.add(current.toString());
        return fields;
    }

    /**
     * Reads the parameters a caller wants added to the Vanessa document.
     * <p>
     * Vanessa's parameter names are Russian and differ between its versions, and it ignores a name
     * it does not know. So the names are the caller's to give: naming them here would mean writing
     * a key nobody could check, and a run that quietly ignored it would still report success.
     * </p>
     *
     * @param raw the JSON object the caller passed, or <code>null</code>.
     * @param refusal filled with why the call cannot proceed, when it cannot.
     * @return the parameters to add, or <code>null</code> when there are none or one is refused
     */
    static JsonObject extraParams(String raw, String[] refusal)
    {
        if (raw == null || raw.trim().isEmpty())
        {
            return null;
        }
        com.google.gson.JsonElement parsed;
        try
        {
            parsed = com.google.gson.JsonParser.parseString(raw.trim());
        }
        catch (RuntimeException notJson)
        {
            refusal[0] = "vanessaParams is not JSON: " //$NON-NLS-1$
                + (notJson.getMessage() != null ? notJson.getMessage()
                    : notJson.getClass().getSimpleName());
            return null;
        }
        if (!parsed.isJsonObject())
        {
            refusal[0] = "vanessaParams takes an object of Vanessa parameter names to values, " //$NON-NLS-1$
                + "for example {\"ТегиСценариев\":\"smoke\"}"; //$NON-NLS-1$
            return null;
        }
        JsonObject given = parsed.getAsJsonObject();
        for (String key : given.keySet())
        {
            // Without a locale, lower-casing turns I into a dotless letter where the machine is
            // set to Turkish, and a protected name stops matching. The English names are the same
            // settings under the names Vanessa's own table gives them.
            String lower = key.toLowerCase(java.util.Locale.ROOT);
            if (OURS_TO_SET.contains(lower) || OURS_BY_ENGLISH_NAME.contains(lower))
            {
                refusal[0] = "'" + key + "' is set by this tool, from its own " //$NON-NLS-1$ //$NON-NLS-2$
                    + "arguments. Passing it here as well would leave the answer describing a " //$NON-NLS-1$
                    + "run that did not happen the way it says."; //$NON-NLS-1$
                return null;
            }
            if (readsLikeASecret(key))
            {
                // The refusal on a password covered the connection string and stopped there, while
                // everything here is written into VAParams.json on disk and lives as long as the
                // run directory does. A value cannot be told from a secret by looking at it, so
                // the name is what is asked - the same rule the connection string is held to.
                refusal[0] = "'" + key + "' reads like a password, and vanessaParams is written " //$NON-NLS-1$ //$NON-NLS-2$
                    + "to VAParams.json on disk. Use an infobase that needs no password, or one " //$NON-NLS-1$
                    + "that accepts the operating system's authentication."; //$NON-NLS-1$
                return null;
            }
            if (!isAValueOrAListOfThem(given.get(key)))
            {
                // Vanessa reads its parameters as values, so anything else arrives as a shape it
                // cannot use - and it ignores what it cannot use, leaving the run unfiltered and
                // reported as a success. A list was checked for being a list without its items
                // being looked at, which let a list of objects through.
                refusal[0] = "'" + key + "' is given something other than a value or a list of " //$NON-NLS-1$ //$NON-NLS-2$
                    + "them; that is what a Vanessa parameter takes."; //$NON-NLS-1$
                return null;
            }
        }
        return given;
    }

    /**
     * Whether a parameter name reads like a password.
     * <p>
     * Asked of the name and not of the value: a secret looks like any other text, and a rule that
     * guessed from values would refuse ordinary parameters while letting a plainly named one
     * through.
     * </p>
     *
     * @param name the parameter name.
     * @return true when the name reads like one that carries a secret
     */
    private static boolean readsLikeASecret(String name)
    {
        if (name == null)
        {
            return false;
        }
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return SECRET_FIELDS.contains(lower) || lower.contains("pwd") //$NON-NLS-1$
            || lower.contains("pass") || lower.contains("пароль"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Whether this is something Vanessa can read as a parameter.
     *
     * @param value what the caller gave for one parameter.
     * @return true when it is a value, or a list of values
     */
    private static boolean isAValueOrAListOfThem(com.google.gson.JsonElement value)
    {
        if (value == null || value.isJsonNull() || value.isJsonPrimitive())
        {
            return true;
        }
        if (!value.isJsonArray())
        {
            return false;
        }
        for (com.google.gson.JsonElement item : value.getAsJsonArray())
        {
            if (item != null && !item.isJsonNull() && !item.isJsonPrimitive())
            {
                return false;
            }
        }
        return true;
    }

    /**
     * The names in a JSON document, without their values.
     * <p>
     * The document is worth logging - which parameters a run went out with is the first thing
     * anyone asks after a failure - and its values are not: a caller may put a password into a
     * parameter of their own, and this file is written where the log can reach it.
     * </p>
     *
     * @param json the document.
     * @return its keys, comma separated
     */
    static String keysOf(String json)
    {
        try
        {
            com.google.gson.JsonElement parsed = com.google.gson.JsonParser.parseString(json);
            if (!parsed.isJsonObject())
            {
                return "(not an object)"; //$NON-NLS-1$
            }
            return String.join(", ", parsed.getAsJsonObject().keySet()); //$NON-NLS-1$
        }
        catch (RuntimeException notJson)
        {
            return "(unreadable)"; //$NON-NLS-1$
        }
    }

    /**
     * {@code 1cv8 ENTERPRISE /IBConnectionString "<conn>" /DisableStartupMessages
     * /Execute <epf> /C "StartFeaturePlayer;VAParams=<params>"} (thick client;
     * {@code /DisableStartupMessages} avoids the "update configuration?" modal).
     */
    private static List<String> buildCommand(File exe, String connectionString, File epf,
        File paramsFile, boolean asTestManager)
    {
        List<String> c = new ArrayList<>();
        c.add(exe.getAbsolutePath());
        c.add("ENTERPRISE"); //$NON-NLS-1$
        c.add("/IBConnectionString"); //$NON-NLS-1$
        c.add(connectionString);
        c.add("/DisableStartupMessages"); //$NON-NLS-1$
        if (asTestManager)
        {
            // The UI-testing types exist only in a client started this way. Without it a step
            // that drives a form answers "Тип не определен" and the scenario stops there.
            c.add("/TESTMANAGER"); //$NON-NLS-1$
        }
        c.add("/Execute"); //$NON-NLS-1$
        c.add(epf.getAbsolutePath());
        c.add("/C"); //$NON-NLS-1$
        c.add("StartFeaturePlayer;VAParams=" + paramsFile.getAbsolutePath()); //$NON-NLS-1$
        return c;
    }

    private static final class ProcessResult
    {
        int exitCode = -1;
        boolean timedOut;
        boolean cancelledBeforeLaunch;
        String output = ""; //$NON-NLS-1$
        ClientDialogReader.Outcome dialogs = ClientDialogReader.Outcome.none();
    }

    /**
     * The containment of each running scenario run, by the key its caller polls with.
     * <p>
     * Held only while the tree is owned. Cancelling a run means terminating the job, and nothing
     * else in this plugin can reach the client once the call that started it has returned.
     * </p>
     */
    private static final java.util.Map<String, OwnedProcessContainment> RUNNING =
        new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Keys whose run has been asked to stop.
     * <p>
     * A run that has begun but has not yet started its client is reachable by nothing else: the
     * process map is still empty for it, and completing its future reaches only work that has not
     * started - measured, and the reason a queued run needs no mark. Without this one, a cancel in
     * that window would answer that nothing was running and the client would launch afterwards.
     * </p>
     */
    private static final java.util.Map<String, Long> CANCELLED =
        new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * How long a mark is kept when nothing reads it.
     * <p>
     * A run reads its mark and takes it. One cancelled before it began never reads anything, and
     * its key - unique to that run - is never used again, so the mark would be kept for the life
     * of the server. Nothing can still be waiting to read a mark older than the longest run: the
     * only run that could is one queued behind another, and it starts within one run's length.
     * </p>
     */
    private static final long MARK_LIFETIME_MS = (MAX_TIMEOUT_SEC + 60) * 1000L;

    /**
     * Drops marks no run can still be waiting to read.
     */
    private static void forgetOldMarks()
    {
        long now = System.currentTimeMillis();
        CANCELLED.entrySet().removeIf(mark -> now - mark.getValue() > MARK_LIFETIME_MS);
    }

    /**
     * The right to be the scenario client.
     * <p>
     * The domain's executor takes one run at a time, but hands overflow back to the submitting
     * thread rather than refusing it, so a full queue would put a second client on the same
     * infobase. Two clients playing scenarios there would be reading each other's work, so the
     * second one waits briefly and is refused rather than launched.
     * </p>
     * <p>
     * One permit for every run, not one per infobase: runs against different bases do not conflict
     * with each other, and taking them together would need a wider executor as well.
     * </p>
     */
    private static final java.util.concurrent.Semaphore THE_CLIENT =
        new java.util.concurrent.Semaphore(1);

    /** How long a second run waits for the first before it is refused. */
    private static final long WAIT_FOR_THE_CLIENT_SEC = 5;

    /**
     * Why this run was not started, naming what is holding the place.
     * <p>
     * The key is named because a run owns its own and its caller may never have received it - it
     * went away while waiting - leaving a run that holds the domain and that nobody could name.
     * Whoever reads this refusal can.
     * </p>
     *
     * @param going the keys of the runs already under way.
     * @return the refusal text
     */
    private static String alreadyGoing(java.util.List<String> going)
    {
        StringBuilder why = new StringBuilder("Another scenario run is in progress. Runs are "); //$NON-NLS-1$
        why.append("taken one at a time, whichever infobase they name, so this one was not "); //$NON-NLS-1$
        why.append("started. Wait for it to finish"); //$NON-NLS-1$
        if (going.isEmpty())
        {
            // No key to name: the run holding the slot either finished between the check and this
            // message, or is a synchronous call that was never handed one. cancel takes a runKey
            // and nothing else, so advising it here would send the caller after a key that does
            // not exist.
            why.append(". The run holding the slot carries no runKey - it was started " //$NON-NLS-1$
                + "synchronously, or it finished while this answer was being written - so " //$NON-NLS-1$
                + "cancel cannot address it. Try again; a synchronous run ends with its " //$NON-NLS-1$
                + "client."); //$NON-NLS-1$
            return why.toString();
        }
        why.append(", or stop it with cancel=true and runKey="); //$NON-NLS-1$
        for (int i = 0; i < going.size(); i++)
        {
            why.append(i == 0 ? "" : ", ").append('"').append(going.get(i)).append('"'); //$NON-NLS-1$
        }
        why.append('.');
        return why.toString();
    }

    /** Guards reading that the domain is idle and submitting the run that makes it busy. */
    private static final Object ADMISSION = new Object();

    /**
     * Guards spawning the client and registering it, against a cancel looking for it.
     * <p>
     * Without it a cancel can write its mark, find nothing registered, and report that no client
     * was running while the owned client is in the middle of being spawned.
     * </p>
     */
    private static final Object LAUNCHING = new Object();

    static
    {
        PendingWorkRegistry.VANESSA.stopsWith(VanessaTool::stopTheClient);
        PendingWorkRegistry.VANESSA.ownedPollsWith(VanessaTool::isOwnedLivePoll);
    }

    /**
     * The answer a run gives when it was told to stop before it launched anything.
     * <p>
     * Reading the mark consumes it: a later run under the same key is a run of its own, and a mark
     * left behind by this one would refuse it for no reason.
     * </p>
     *
     * @param jobKey the run's key; a run nobody can cancel has none.
     * @return the refusal, or {@code null} when this run may go ahead
     */
    // A mark set for a run that never began is never read here, and outlives it. That costs the
    // next call under the same key one refusal, which says so and clears the mark. Clearing it
    // early instead would trade that for a client launched after a cancel reported success, and
    // between a visible retry and an untracked client the retry is the one to keep.
    static String refusedBeforeLaunch(String jobKey)
    {
        if (jobKey == null || CANCELLED.remove(jobKey) == null)
        {
            return null;
        }
        return ToolResult.success()
            .put("operation", NAME) //$NON-NLS-1$
            .put("status", "Cancelled") //$NON-NLS-1$ //$NON-NLS-2$
            .put("runKey", jobKey) //$NON-NLS-1$
            .put("clientStopped", false) //$NON-NLS-1$
            .put("message", "The run was cancelled before the client started. Nothing was " //$NON-NLS-1$
                + "launched and the infobase was not touched by it. The cancellation is spent: " //$NON-NLS-1$
                + "call again to run these scenarios.") //$NON-NLS-1$
            .toJson();
    }

    /**
     * Stops a running scenario run.
     * <p>
     * The client is destroyed with its children first, the same order the timeout uses: the worker
     * processes 1C starts outlive their parent otherwise. Then the entry is dropped, so a later
     * poll on that key says the run is gone rather than waiting for a result nobody will produce.
     * </p>
     *
     * @param runKey the key from the Pending reply.
     * @return what happened, for the caller
     */
    static String cancelRun(String runKey)
    {
        if (OWNED.containsKey(runKey)) return collectOwned(runKey,
            java.util.Map.of("runKey", runKey, "cancel", "true"));
        PendingWorkRegistry registry = PendingWorkRegistry.VANESSA;
        PendingWorkRegistry.PendingEntry entry = registry.get(runKey);
        if (entry != null && entry.isDone())
        {
            // It already finished. Cancelling it would throw away the one thing worth having, so
            // the answer is what the run produced. Done and readable are a moment apart, and when
            // the result is not there yet this falls through and cancels as usual.
            String produced = entry.await(1000L);
            if (produced != null)
            {
                registry.remove(runKey, entry);
                OwnedVanessaRun published = OWNED.get(runKey);
                if (published != null && published.statusOnly)
                    return collectOwned(runKey, Map.of("runKey", runKey, "cancel", "true", "waitSeconds", "0"));
                return produced;
            }
        }
        PendingWorkRegistry.StopOutcome stopping = stopTheClient(runKey);
        OwnedVanessaRun published = OWNED.get(runKey);
        if (published != null && published.statusOnly)
            return collectOwned(runKey, Map.of("runKey", runKey, "waitSeconds", "0"));
        boolean stopped = stopping != PendingWorkRegistry.StopOutcome.NOTHING_TO_STOP;
        boolean tracked = entry != null;
        // A cancellation mark prevents a queued preparation from spawning; a running body
        // remains tracked until its actual work-exit callback settles.
        if (entry != null && preparationLeft(runKey)) registry.remove(runKey, entry);
        if (!stopped && !tracked)
        {
            CANCELLED.remove(runKey);
            return ToolResult.error("No run under runKey \"" + runKey + "\" - it finished and its " //$NON-NLS-1$ //$NON-NLS-2$
                + "result was collected, it was cancelled already, or it was abandoned long " //$NON-NLS-1$
                + "enough to be dropped.").toJson(); //$NON-NLS-1$
        }
        return ToolResult.success()
            .put("operation", NAME) //$NON-NLS-1$
            .put("status", "Cancelled") //$NON-NLS-1$ //$NON-NLS-2$
            .put("runKey", runKey) //$NON-NLS-1$
            .put("clientStopped", stopping == PendingWorkRegistry.StopOutcome.STOPPED) //$NON-NLS-1$
            .put("message", messageFor(stopping)) //$NON-NLS-1$
            .toJson();
    }

    /** How long a cancel waits for the client to go before it says it has not. */
    private static final long STOP_WAIT_SEC = 5;

    /**
     * Stops one run's client and waits to see whether it went.
     * <p>
     * Terminating the job asks the whole tree to stop; the operating system completes that
     * asynchronously. Reporting the request as the outcome told a caller this run was done with
     * the infobase while a client of it was still writing there. The job reports no associated
     * process before {@link PendingWorkRegistry.StopOutcome#STOPPED} is returned.
     * </p>
     *
     * @param runKey the run's key.
     * @return which of the three things happened
     */
    static PendingWorkRegistry.StopOutcome stopTheClient(String runKey)
    {
        if (runKey == null)
        {
            return PendingWorkRegistry.StopOutcome.NOTHING_TO_STOP;
        }
        OwnedVanessaRun ownedRun = OWNED.get(runKey);
        if (ownedRun != null)
            return ownedRun.cancel() ? PendingWorkRegistry.StopOutcome.STOPPED
                : PendingWorkRegistry.StopOutcome.STILL_RUNNING;
        OwnedProcessContainment running = null;
        synchronized (LAUNCHING)
        {
            // A named run can have been registered while cancellation was waiting for spawn.
            // Cancel via its owner rather than removing its handle from the tracking map.
            ownedRun = OWNED.get(runKey);
            if (ownedRun == null)
            {
                forgetOldMarks();
                CANCELLED.put(runKey, Long.valueOf(System.currentTimeMillis()));
                running = RUNNING.remove(runKey);
            }
        }
        if (ownedRun != null)
            return ownedRun.cancel() ? PendingWorkRegistry.StopOutcome.STOPPED
                : PendingWorkRegistry.StopOutcome.STILL_RUNNING;
        if (running == null)
        {
            return PendingWorkRegistry.StopOutcome.NOTHING_TO_STOP;
        }
        // Terminating the job is the whole tree, including a worker started after its parent had
        // exited; it waits for the job to report no associated process rather than trusting the
        // termination request alone.
        boolean gone = running.terminateAndAwait(STOP_WAIT_SEC * 1000L);
        boolean closed = false;
        if (gone)
        {
            try { closed = running.tryClose(); }
            catch (RuntimeException alreadyGone) { closed = false; }
        }
        if (!closed)
        {
            // The handle stays tracked so the plugin stop can close it and a later cancel can
            // retry; a stop that could not confirm the release does not publish a stop.
            RUNNING.put(runKey, running);
            return PendingWorkRegistry.StopOutcome.STILL_RUNNING;
        }
        return PendingWorkRegistry.StopOutcome.STOPPED;
    }

    /**
     * What a cancel is told, according to what stopping actually came to.
     *
     * @param stopping what happened.
     * @return the sentence for the caller
     */
    private static String messageFor(PendingWorkRegistry.StopOutcome stopping)
    {
        if (stopping == PendingWorkRegistry.StopOutcome.STOPPED)
        {
            return "The client and its worker processes are gone. Whatever the scenarios had " //$NON-NLS-1$
                + "already written to the infobase stays written - stopping a run is not " //$NON-NLS-1$
                + "undoing it."; //$NON-NLS-1$
        }
        if (stopping == PendingWorkRegistry.StopOutcome.STILL_RUNNING)
        {
            return "The client was told to stop and had not gone " + STOP_WAIT_SEC + " seconds " //$NON-NLS-1$ //$NON-NLS-2$
                + "later. It or one of its worker processes may still be running against the " //$NON-NLS-1$
                + "infobase; check the machine's process list."; //$NON-NLS-1$
        }
        return "No client was found under this key, and the run will not start one. That is not " //$NON-NLS-1$
            + "a promise that none ran: a client that had already exited looks the same from " //$NON-NLS-1$
            + "here. Read the infobase to find out what the scenarios did."; //$NON-NLS-1$
    }

    /**
     * Stops one run's client, if it still has one.
     * <p>
     * Children first, the order the timeout uses: the worker processes 1C starts outlive their
     * parent otherwise. Installed as the domain's stopper, so a cancel arriving through the task
     * interface stops the same client a cancel through this tool would - and marks the run the
     * same way, so a client that has not registered yet is stopped too.
     * </p>
     *
     * @param runKey the run's key.
     * @return whether there was a client to stop; {@link #stopTheClient} says whether it went
     */
    static boolean stopClient(String runKey)
    {
        return stopTheClient(runKey) != PendingWorkRegistry.StopOutcome.NOTHING_TO_STOP;
    }

    /**
     * The answer a run gives when the client is still going at the deadline.
     * <p>
     * A window that was holding the client is named by its title and its first line of text, and
     * the answer does not suggest waiting longer: more time would meet the same window. With no
     * such window the answer is the one this gave before the windows were read.
     * </p>
     *
     * @param timeoutSec how long the run was waited for
     * @param keepOpen whether the client was left open on purpose
     * @param heldBack why the infobase was not released, or {@code null}
     * @param output what the client printed
     * @param dialogs the windows read before the client was stopped
     * @return the error result, including {@code blockingWindows}
     */
    static ToolResult timeoutAnswer(int timeoutSec, boolean keepOpen, String heldBack, String output,
        ClientDialogReader.Outcome dialogs)
    {
        ClientDialogReader.Outcome read = dialogs == null ? ClientDialogReader.Outcome.none() : dialogs;
        ClientDialogReader.Window window = read.windows().isEmpty()
            ? null : ClientDialogReader.topModal(read.windows());
        return ToolResult.error(timeoutMessage(timeoutSec, keepOpen, heldBack, output, window))
            .put(ClientDialogReader.WINDOWS, read.fields())
            .put(ClientDialogReader.ERROR, read.error());
    }

    /**
     * The sentence a timed-out run shows.
     * <p>
     * The window's title and its first text are the sentence when a window was holding the run.
     * {@code timeoutSeconds} is named only when no window was found, which is the case a longer
     * wait might actually finish.
     * </p>
     *
     * @param timeoutSec how long the run was waited for
     * @param keepOpen whether the client was left open on purpose
     * @param heldBack why the infobase was not released, or {@code null}
     * @param output what the client printed
     * @param window the top holding window, or {@code null} when none was read
     * @return the error text
     */
    private static String timeoutMessage(int timeoutSec, boolean keepOpen, String heldBack,
        String output, ClientDialogReader.Window window)
    {
        StringBuilder message = new StringBuilder();
        message.append("Vanessa run timed out after ").append(timeoutSec).append('s'); //$NON-NLS-1$
        if (keepOpen)
        {
            message.append(" (keepOpen=true keeps 1C open, so it never exits - set keepOpen=false)."); //$NON-NLS-1$
        }
        else if (window == null)
        {
            message.append(". Raise timeoutSeconds, or the run may be stuck on a 1C login/update dialog."); //$NON-NLS-1$
        }
        else
        {
            message.append('.');
        }
        if (window != null)
        {
            String title = window.title() == null ? "" : window.title().trim(); //$NON-NLS-1$
            String text = window.texts().isEmpty() ? "" : window.texts().get(0); //$NON-NLS-1$
            message.append(" The run is held by a 1C window"); //$NON-NLS-1$
            if (!title.isEmpty())
            {
                message.append(" \"").append(title).append('"'); //$NON-NLS-1$
            }
            if (text != null && !text.isEmpty())
            {
                message.append(title.isEmpty() ? " " : ": "); //$NON-NLS-1$ //$NON-NLS-2$
                message.append('"').append(text).append('"'); //$NON-NLS-1$
            }
            message.append('.');
        }
        // Named before the deadline is blamed: a client that never got the infobase spends the
        // whole deadline and looks exactly like a slow run.
        if (heldBack != null)
        {
            message.append(' ').append(heldBack).append('.');
        }
        message.append(' ').append(tail(output));
        return message.toString();
    }

    /**
     * The result file of a run: the one this asked for, or the xml Vanessa wrote beside it.
     * <p>
     * Vanessa names the files it writes itself, so the run directory is searched when the
     * expected name is not there. The newest is taken: a directory of this run holds only
     * what this run put in it.
     * </p>
     *
     * @param asked the file this run asked Vanessa for.
     * @return that file when it exists, otherwise the newest xml beside it, otherwise the
     *         file that was asked for
     */
    static File theResultOf(File asked)
    {
        if (asked == null || asked.isFile())
        {
            return asked;
        }
        File dir = asked.getAbsoluteFile().getParentFile();
        File[] xml = dir == null ? null
            : dir.listFiles((d, name) -> name.toLowerCase(Locale.ROOT).endsWith(".xml")); //$NON-NLS-1$
        if (xml == null || xml.length == 0)
        {
            return asked;
        }
        File newest = xml[0];
        for (File one : xml)
        {
            if (one.lastModified() > newest.lastModified())
            {
                newest = one;
            }
        }
        return newest;
    }

    /**
     * The path a receipt records as {@code reportPath}: the results directory on the Allure
     * branch, which is the directory the answer names as {@code resultsDir}, and the JUnit file
     * on the branch that was read from one.
     *
     * @param resultDir the directory the run's results were read from
     * @param junitFile the file a JUnit reader takes, whether or not it exists
     * @param vanessaReported whether the run left Vanessa's own result files in that directory
     * @return the path the receipt and the answer both point at
     */
    static String receiptReportPath(File resultDir, File junitFile, boolean vanessaReported)
    {
        if (vanessaReported)
        {
            return resultDir.getAbsolutePath();
        }
        return junitFile.getAbsolutePath();
    }

    /**
     * Names what the run really produced, under names its reader can act on.
     * <p>
     * Vanessa is asked for a machine-readable result through the Allure pair and writes one
     * {@code <uuid>-result.json} per scenario into the directory it was given, choosing the file
     * names itself. An answer that named {@code out/junit.xml} on that branch named a file nothing
     * ever wrote, and a caller that opened it found nothing where the run's results were said to
     * be. The directory and the files are reported as they are; a JUnit file is named only on the
     * branch where the run was read from one, which is a caller-supplied {@code vanessaParams}
     * document that orders JUnit output itself.
     * </p>
     *
     * @param answer the answer so far.
     * @param resultDir the directory the run's results were read from.
     * @param junitFile the file a JUnit reader takes, whether or not it exists.
     * @param vanessaReported whether the run left Vanessa's own result files in that directory.
     * @return the answer with the produced paths on it
     */
    static ToolResult withProducedPaths(ToolResult answer, File resultDir, File junitFile,
        boolean vanessaReported)
    {
        if (vanessaReported)
        {
            List<String> names = new ArrayList<>();
            for (File one : AllureResultReader.resultsIn(resultDir))
            {
                names.add(one.getName());
            }
            return answer.put("resultsDir", resultDir.getAbsolutePath()) //$NON-NLS-1$
                .put("resultFiles", names); //$NON-NLS-1$
        }
        return answer.put("junitXmlPath", junitFile.getAbsolutePath()); //$NON-NLS-1$
    }

    static List<String> collectScreenshots(File shotsDir)
    {
        List<String> shots = new ArrayList<>();
        File[] files = shotsDir.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".png")); //$NON-NLS-1$
        if (files != null)
        {
            java.util.Arrays.sort(files, java.util.Comparator.comparing(File::getName));
            for (File f : files)
            {
                shots.add(f.getAbsolutePath());
            }
        }
        return shots;
    }

    private static void writeUtf8Bom(File file, String content) throws Exception
    {
        try (OutputStream os = Files.newOutputStream(file.toPath()))
        {
            os.write(0xEF);
            os.write(0xBB);
            os.write(0xBF);
            os.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String prettyJson(JsonObject o)
    {
        return new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(o);
    }

    private static String trimmed(String s)
    {
        if (s == null)
        {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String tail(String s)
    {
        if (s == null || s.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        // 1C may echo the connection string (with its password) in its console output.
        String r = redactSecrets(s);
        String t = r.length() > OUTPUT_TAIL ? r.substring(r.length() - OUTPUT_TAIL) : r;
        return "Output tail: " + t.trim(); //$NON-NLS-1$
    }

    /**
     * What becomes of a composed scenario when the run ends in an exception.
     * <p>
     * A launched client may be reading the file: an interrupt - the endpoint shutting its executor
     * down, for one - throws out of the wait without stopping it, and a synchronous run registers
     * no key, so nothing here can stop that process either. Then the file stays and the answer
     * names it, because breaking a live run to tidy up is the worse of the two.
     * </p>
     * <p>
     * Nothing holds it before the launch, and a launch can fail before there is anything to hold
     * it with - a missing executable, a start the operating system refuses. A scenario carries
     * whatever the caller composed, so one nobody is reading is taken away rather than left in the
     * run directory.
     * </p>
     *
     * @param clientLaunched whether a process was actually started.
     * @param leftBehind a path an earlier removal already reported, or <code>null</code>.
     * @param composed the composed scenario, or <code>null</code> when the caller named its own.
     * @return the path still on disk, or <code>null</code> when nothing was left
     */
    static String scenarioAfterFailure(boolean clientLaunched, String leftBehind, File composed)
    {
        if (!clientLaunched)
        {
            return removeComposed(composed);
        }
        if (leftBehind != null)
        {
            return leftBehind;
        }
        return composed != null && composed.exists() ? composed.getAbsolutePath() : null;
    }

    /**
     * Whether a connection string carries a secret, and why that cannot be accepted.
     * <p>
     * The connection string reaches the client as a command-line argument, and a command line is
     * readable by every process on the machine - through the task list, through
     * {@code Win32_Process}. The masking applied elsewhere covers this plugin's log and its answer;
     * it does not reach the process the operating system has already started.
     * </p>
     * <p>
     * The environment's own launch configuration does carry credentials, but it cannot run an
     * external data processor - its 26 attributes include a startup option and no equivalent of
     * {@code /Execute} - so a scenario run cannot go through it. What remains is not to take the
     * secret: a base reached without a password, or one that accepts the operating system's own
     * authentication.
     * </p>
     *
     * @param connectionString what the caller passed.
     * @return the refusal, or <code>null</code> when nothing secret was passed
     */
    static String whyASecretCannotBePassed(String connectionString)
    {
        if (!carriesASecret(connectionString))
        {
            return null;
        }
        return "The connection string carries a password, and it is not accepted: it would reach " //$NON-NLS-1$
            + "the client as a command-line argument, where every process on this machine can read " //$NON-NLS-1$
            + "it. Run against an infobase that needs no password, or one that accepts the " //$NON-NLS-1$
            + "operating system's authentication, and leave Pwd out of the connection string."; //$NON-NLS-1$
    }

    /**
     * Whether a connection string names a password.
     * <p>
     * Both spellings the platform accepts are looked for - the quoted one and the bare one - in any
     * case, and the value is not read: what is being decided is whether a secret is present, and
     * reading it would put it somewhere.
     * </p>
     *
     * @param connectionString what the caller passed; <code>null</code> carries nothing.
     * @return true when a password is named
     */
    static boolean carriesASecret(String connectionString)
    {
        if (connectionString == null || connectionString.isEmpty())
        {
            return false;
        }
        for (String field : fieldsOf(connectionString))
        {
            int equals = field.indexOf('=');
            String name = (equals < 0 ? field : field.substring(0, equals)).trim();
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            // /P takes its value joined to it rather than after an equals sign, so the name alone
            // is never seen: the field reads /Psecret.
            if (lower.startsWith("/p")) //$NON-NLS-1$
            {
                return true;
            }
            if (SECRET_FIELDS.contains(lower) || lower.contains("pwd") //$NON-NLS-1$
                || lower.contains("pass")) //$NON-NLS-1$
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Masks the password out of anything that may carry a 1C connection string
     * ({@code Pwd="..."} or {@code Pwd=...}) before it is logged or returned.
     */
    static String redactSecrets(String s)
    {
        if (s == null || s.isEmpty())
        {
            return s;
        }
        String r = s.replaceAll("(?i)(Pwd\\s*=\\s*\")[^\"]*\"", "$1***\""); //$NON-NLS-1$ //$NON-NLS-2$
        r = r.replaceAll("(?i)(Pwd\\s*=\\s*)([^\";\\s]+)", "$1***"); //$NON-NLS-1$ //$NON-NLS-2$
        return r;
    }

    private static Charset charset(String name)
    {
        try
        {
            return Charset.forName(name);
        }
        catch (Exception e)
        {
            return StandardCharsets.UTF_8;
        }
    }
}
