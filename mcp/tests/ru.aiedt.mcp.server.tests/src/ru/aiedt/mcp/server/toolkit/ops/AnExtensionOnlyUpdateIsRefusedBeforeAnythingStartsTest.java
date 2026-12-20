/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Test;

import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.PendingWorkRegistry;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.wire.ToolResult;

/**
 * An explicit extension-only update is refused before anything runs, and the ordinary update of an
 * extension names the base configuration and the other extensions it covers in every answer form.
 *
 * <p>The gate takes what follows it as a supplier, so a test hands in a recording stand-in and
 * asks whether it was called; the production call sits in {@code execute()} before
 * {@code ProjectStateGuard.checkReadyOrError} and {@code runOrAnswer}, so the refusal cannot reach
 * readiness, the run registry, the infobase claim or the platform call. The scope wrapper is
 * applied to one answer of each class the update can produce - success, refusal, error,
 * confirmationRequired, dry run and Pending - because the caller must learn what an extension
 * update covers before deciding about it, not only after it finished.</p>
 *
 * <p>The worker itself is driven where the answer depends on the platform failing: the two
 * lookups it makes - the applications manager and the parent of an extension - are seams, so a
 * stand-in manager stands for a platform class that did not link, without a live EDT.</p>
 */
public class AnExtensionOnlyUpdateIsRefusedBeforeAnythingStartsTest
{
    /** A stand-in for the whole of the rest of the call, counting whether it ever ran. */
    private static final class Launch implements Supplier<String>
    {
        private final AtomicInteger runs = new AtomicInteger();

        @Override
        public String get()
        {
            this.runs.incrementAndGet();
            return "started"; //$NON-NLS-1$
        }

        boolean ran()
        {
            return this.runs.get() > 0;
        }
    }

    /** The updater on stand-ins for the two platform pieces its worker looks up. */
    private static final class UpdaterOnAStandInPlatform extends DatabaseUpdater
    {
        private final IApplicationManager manager;

        private final IProject parent;

        UpdaterOnAStandInPlatform(IApplicationManager manager, IProject parent)
        {
            this.manager = manager;
            this.parent = parent;
        }

        @Override
        IApplicationManager applicationManager()
        {
            return this.manager;
        }

        @Override
        IProject parentProjectOf(IProject project)
        {
            return this.parent;
        }
    }

    /** A tracked update run for one project, held until the test releases it. */
    private static final class HeldRun implements AutoCloseable
    {
        private final String runKey;

        private final CountDownLatch started = new CountDownLatch(1);

        private final CountDownLatch release = new CountDownLatch(1);

        private final CountDownLatch finished = new CountDownLatch(1);

        HeldRun(String projectName) throws Exception
        {
            this.runKey = PendingWorkRegistry.computeRunKey("f16-scope-" + System.nanoTime(), "app-1"); //$NON-NLS-1$ //$NON-NLS-2$
            PendingWorkRegistry.PendingEntry entry = PendingWorkRegistry.UPDATE.getOrStart(this.runKey,
                held -> {
                    HeldRun.this.started.countDown();
                    try
                    {
                        HeldRun.this.release.await(20, TimeUnit.SECONDS);
                    }
                    catch (InterruptedException interrupted)
                    {
                        Thread.currentThread().interrupt();
                    }
                    finally
                    {
                        HeldRun.this.finished.countDown();
                    }
                    return "{\"success\":true}"; //$NON-NLS-1$
                });
            entry.subject = projectName;
            entry.workKind = DatabaseUpdater.WORK_KIND;
            entry.startedBy = DatabaseUpdater.NAME;
            assertTrue("the run begins before the test goes on", this.started.await(20, TimeUnit.SECONDS)); //$NON-NLS-1$
        }

        @Override
        public void close() throws Exception
        {
            this.release.countDown();
            assertTrue("the held run finishes", this.finished.await(20, TimeUnit.SECONDS)); //$NON-NLS-1$
            PendingWorkRegistry.UPDATE.remove(this.runKey);
        }
    }

    private static JsonObject parse(String answer)
    {
        return JsonParser.parseString(answer).getAsJsonObject();
    }

    private static void assertScopeFields(JsonObject body, String baseProjectName)
    {
        assertEquals(baseProjectName, body.get("infobaseProject").getAsString()); //$NON-NLS-1$
        assertEquals("baseConfigurationAndDependentExtensionProjects", //$NON-NLS-1$ //$NON-NLS-2$
            body.get("updateScope").getAsString()); //$NON-NLS-1$
        String warning = body.get("scopeWarning").getAsString(); //$NON-NLS-1$
        assertTrue(warning, warning.contains("not an extension-only update")); //$NON-NLS-1$
        assertTrue(warning, warning.contains("\"" + baseProjectName + "\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(warning, warning.contains("base configuration")); //$NON-NLS-1$
        assertTrue("the dependents are named without one method for both update kinds: " + warning, //$NON-NLS-1$
            warning.contains("updates every extension project depending on that base")); //$NON-NLS-1$
        assertTrue("an incremental update and a full one reach them by different calls: " + warning, //$NON-NLS-1$
            warning.contains("by updateInfobase, or by reloadInfobase when the update is full")); //$NON-NLS-1$
        assertTrue(warning, warning.contains("not preserved or verified unchanged")); //$NON-NLS-1$
        assertTrue(warning, warning.contains("no extension-only path in EDT's orchestration is confirmed")); //$NON-NLS-1$
        String viaParent = body.get("viaParentProject").getAsString(); //$NON-NLS-1$
        assertTrue(viaParent, viaParent.contains(baseProjectName)); //$NON-NLS-1$
        assertTrue(viaParent, viaParent.contains("see updateScope and scopeWarning")); //$NON-NLS-1$
        assertTrue("viaParentProject must not repeat the whole scope warning", //$NON-NLS-1$
            viaParent.length() < warning.length());
    }

    /** An open scratch project of the test workspace, by name. */
    private static IProject anOpenProject(String name) throws Exception
    {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        if (project.exists())
        {
            project.delete(true, true, new NullProgressMonitor());
        }
        project.create(new NullProgressMonitor());
        project.open(new NullProgressMonitor());
        return project;
    }

    /** The scratch projects go away again. */
    private static void remove(IProject... projects) throws Exception
    {
        for (IProject project : projects)
        {
            if (project.exists())
            {
                project.delete(true, true, new NullProgressMonitor());
            }
        }
    }

    /**
     * A manager whose state read fails with the given error, and which holds one application -
     * on the base project only, the way a configuration project holds the infobase an extension
     * shares.
     */
    private static IApplicationManager managerFailingItsStateReadWith(Error failure, IProject base)
    {
        IApplication application = (IApplication)Proxy.newProxyInstance(
            IApplication.class.getClassLoader(), new Class<?>[] { IApplication.class },
            (proxy, method, args) -> "getId".equals(method.getName()) ? "app-1" : null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return (IApplicationManager)Proxy.newProxyInstance(
            IApplicationManager.class.getClassLoader(), new Class<?>[] { IApplicationManager.class },
            (proxy, method, args) -> {
                if ("getDefaultApplication".equals(method.getName())) //$NON-NLS-1$
                {
                    return args[0] == base ? Optional.of(application) : Optional.empty();
                }
                if ("getUpdateState".equals(method.getName())) //$NON-NLS-1$
                {
                    throw failure;
                }
                return null;
            });
    }

    /** The updater told which base one extension project has, the way the platform would say it. */
    private static DatabaseUpdater knowingTheBaseOf(IProject extension, IProject base)
    {
        return new DatabaseUpdater()
        {
            @Override
            IProject parentProjectOf(IProject project)
            {
                return project != null && extension.getName().equals(project.getName()) ? base : null;
            }
        };
    }

    /** The worker as execute() runs it: no scan, no data-loss comparison, no refresh, no entry. */
    private static JsonObject runTheWorker(DatabaseUpdater updater, String projectName)
    {
        DatabaseUpdater.UpdateScope scope = new DatabaseUpdater.UpdateScope();
        String raw = updater.updateDatabase(projectName, null, false, true, false, false, true,
            List.of(), false, false, false, new ArrayList<>(), Map.of("refreshWorkspace", "false"), //$NON-NLS-1$ //$NON-NLS-2$
            null, scope);
        return parse(scope.decorate(raw));
    }

    /** The row of one project's tracked run in a status answer. */
    private static JsonObject rowOf(JsonObject status, String subject)
    {
        for (JsonElement element : status.getAsJsonArray("updates")) //$NON-NLS-1$
        {
            JsonObject row = element.getAsJsonObject();
            if (row.has("subject") && subject.equals(row.get("subject").getAsString())) //$NON-NLS-1$
            {
                return row;
            }
        }
        throw new AssertionError("no tracked update of " + subject + " in " + status); //$NON-NLS-1$
    }

    /** The extension-only request is an error, starts nothing, and names the base project. */
    @Test
    public void anExtensionOnlyRequestIsRefusedBeforeTheLaunch()
    {
        Launch launch = new Launch();

        String answer = DatabaseUpdater.passTheExtensionOnlyGate("Ext", "Base", true, true, true, launch); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse("nothing that follows the gate ran", launch.ran()); //$NON-NLS-1$
        JsonObject body = parse(answer);
        assertFalse("the refusal is an error, not a success carrying a warning", //$NON-NLS-1$
            body.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue("the caller has to be able to tell nothing was started", //$NON-NLS-1$
            body.get("nothingStarted").getAsBoolean()); //$NON-NLS-1$
        assertTrue(body.get("extensionOnly").getAsBoolean()); //$NON-NLS-1$
        assertEquals("Ext", body.get("projectName").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Base", body.get("baseProjectName").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("extensionOnlyUnsupported", body.get("reason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        String error = body.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("no confirmed extension-only path in EDT's orchestration")); //$NON-NLS-1$
        assertTrue("the refusal names the base configuration it would otherwise change: " + error, //$NON-NLS-1$
            error.contains("\"Base\"")); //$NON-NLS-1$
        assertTrue("the refusal names the other extensions too: " + error, //$NON-NLS-1$
            error.contains("other extensions")); //$NON-NLS-1$
        assertTrue("the refusal says nothing was written: " + error, //$NON-NLS-1$
            error.contains("Nothing was updated, claimed or queued")); //$NON-NLS-1$
        assertTrue("the refusal describes the orchestration in order: " + error, //$NON-NLS-1$
            error.contains("runs the base project's application first") //$NON-NLS-1$
                && error.contains("and only then calls updateInfobase")); //$NON-NLS-1$
    }

    /**
     * The refusal is actionable: it names the ordinary call that does work and the fact that the
     * export reads the infobase rather than the project model.
     */
    @Test
    public void theRefusalSaysWhatToDoInstead()
    {
        JsonObject body = parse(
            DatabaseUpdater.passTheExtensionOnlyGate("Ext", "Base", true, true, true, null)); //$NON-NLS-1$ //$NON-NLS-2$

        String error = body.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("update_database again without extensionOnly")); //$NON-NLS-1$
        assertTrue(error, error.contains("scopeWarning")); //$NON-NLS-1$
        assertTrue(error, error.contains("export_extension reads the infobase, not the project model")); //$NON-NLS-1$
        String next = body.get("nextStep").getAsString(); //$NON-NLS-1$
        assertTrue(next, next.contains("without extensionOnly")); //$NON-NLS-1$
        assertTrue(next, next.contains("report the refusal to the owner")); //$NON-NLS-1$
    }

    /** extensionOnly on a configuration project is refused rather than silently treated as ordinary. */
    @Test
    public void extensionOnlyOnAConfigurationProjectIsRefusedToo()
    {
        Launch launch = new Launch();

        String answer = DatabaseUpdater.passTheExtensionOnlyGate("Cfg", null, true, false, true, launch); //$NON-NLS-1$

        assertFalse(launch.ran());
        JsonObject body = parse(answer);
        assertFalse(body.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("notAnExtensionProject", body.get("reason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(body.get("nothingStarted").getAsBoolean()); //$NON-NLS-1$
        assertTrue(body.get("error").getAsString().contains("is not an extension project")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(body.get("nextStep").getAsString().contains("Drop extensionOnly")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** An extension whose base project is unavailable keeps its type and gets its own reason. */
    @Test
    public void anExtensionWithAnUnavailableBaseIsNotCalledAConfigurationProject()
    {
        Launch launch = new Launch();

        String answer = DatabaseUpdater.passTheExtensionOnlyGate("Ext", null, true, true, true, launch); //$NON-NLS-1$

        assertFalse(launch.ran());
        JsonObject body = parse(answer);
        assertFalse(body.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("extensionBaseProjectUnavailable", body.get("reason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(body.get("nothingStarted").getAsBoolean()); //$NON-NLS-1$
        String error = body.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("is an extension project")); //$NON-NLS-1$
        assertTrue(error, error.contains("base configuration project is not available")); //$NON-NLS-1$
        assertFalse("never advise dropping the flag for an extension project", //$NON-NLS-1$
            error.contains("Drop extensionOnly")); //$NON-NLS-1$
        String next = body.get("nextStep").getAsString(); //$NON-NLS-1$
        assertTrue(next, next.contains("Open or connect")); //$NON-NLS-1$
        assertFalse(next, next.contains("Drop extensionOnly")); //$NON-NLS-1$
    }

    /** A project that does not resolve is refused by the gate itself, in the resolver's own words. */
    @Test
    public void aMissingProjectIsRefusedByTheGateItself()
    {
        Launch launch = new Launch();

        String answer = DatabaseUpdater.passTheExtensionOnlyGate("Missing", null, false, false, true, launch); //$NON-NLS-1$

        assertFalse(launch.ran());
        JsonObject body = parse(answer);
        assertFalse(body.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("projectNotFound", body.get("reason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(body.get("nothingStarted").getAsBoolean()); //$NON-NLS-1$
        String error = body.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.startsWith("extensionOnly=true was refused before anything was started: ")); //$NON-NLS-1$
        assertTrue("the gate says what the resolver says about the name: " + error, //$NON-NLS-1$
            error.contains(ProjectResolver.describeNotFound("Missing"))); //$NON-NLS-1$
        assertTrue("the refusal says nothing was written: " + error, //$NON-NLS-1$
            error.contains("Nothing was started: no infobase was claimed")); //$NON-NLS-1$
        assertTrue(body.get("nextStep").getAsString().contains("<base>.<ext>")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A short name that fits two extension projects resolves to neither, and the gate says so in
     * the resolver's words - the candidates and the open projects - rather than sending the reader
     * to open a project that is already open. Checked through the whole call, because the refusal
     * has to come before anything is started or written.
     */
    @Test
    public void anAmbiguousShortNameIsRefusedWithTheResolversOwnWording() throws Exception
    {
        IProject first = anOpenProject("aiedt-scope-gate-one.Ext"); //$NON-NLS-1$
        IProject second = anOpenProject("aiedt-scope-gate-two.Ext"); //$NON-NLS-1$
        try
        {
            assertNull("the precondition: the short name fits both", ProjectResolver.resolve("Ext")); //$NON-NLS-1$ //$NON-NLS-2$

            JsonObject body = parse(new DatabaseUpdater().execute(
                Map.of("projectName", "Ext", "extensionOnly", "true"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

            assertFalse(body.get("success").getAsBoolean()); //$NON-NLS-1$
            assertEquals("projectNotFound", body.get("reason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(body.get("nothingStarted").getAsBoolean()); //$NON-NLS-1$
            String error = body.get("error").getAsString(); //$NON-NLS-1$
            assertTrue("the gate's text is the resolver's: " + error, //$NON-NLS-1$
                error.contains(ProjectResolver.describeNotFound("Ext"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse("not the generic wording that sends an ambiguous name to open a project: " //$NON-NLS-1$
                + error, error.contains("was not found or is not open")); //$NON-NLS-1$
            assertTrue("the next step is the full name: " + body.get("nextStep"), //$NON-NLS-1$
                body.get("nextStep").getAsString().contains("<base>.<ext>")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            remove(first, second);
        }
    }

    /**
     * A linkage error raised after the scope was recorded is answered as a failed update that
     * still carries the scope. Left to escape, it reached the caller as the registry's bare
     * failedInBackground answer, without a word about the base configuration the run went through.
     */
    @Test
    public void aLinkageErrorAfterTheScopeIsKnownIsAnsweredWithTheScope() throws Exception
    {
        IProject base = anOpenProject("aiedt-scope-linkage-base"); //$NON-NLS-1$
        IProject extension = anOpenProject("aiedt-scope-linkage-ext"); //$NON-NLS-1$
        try
        {
            DatabaseUpdater updater = new UpdaterOnAStandInPlatform(managerFailingItsStateReadWith(
                new LinkageError("aiedt stands for a platform class that did not link"), base), base); //$NON-NLS-1$

            JsonObject body = runTheWorker(updater, extension.getName());

            assertFalse("a linkage error is a failed update, never a success", //$NON-NLS-1$
                body.get("success").getAsBoolean()); //$NON-NLS-1$
            // The form every unhandled failure of the update takes: the message, and the scope.
            assertTrue(body.get("error").getAsString().contains("Unexpected failure")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("the failure's own words reach the caller: " + body, //$NON-NLS-1$
                body.get("error").getAsString().contains("did not link")); //$NON-NLS-1$ //$NON-NLS-2$
            assertScopeFields(body, base.getName());
        }
        finally
        {
            remove(base, extension);
        }
    }

    /**
     * Only a linkage error is answered. Any other Error - a failed platform assertion, memory,
     * stack - is the runtime's to raise: dressed as a tool answer it would hide the one thing the
     * caller could act on.
     */
    @Test
    public void anyOtherErrorIsLeftToTheRuntime() throws Exception
    {
        IProject base = anOpenProject("aiedt-scope-assertion-base"); //$NON-NLS-1$
        IProject extension = anOpenProject("aiedt-scope-assertion-ext"); //$NON-NLS-1$
        try
        {
            DatabaseUpdater updater = new UpdaterOnAStandInPlatform(managerFailingItsStateReadWith(
                new AssertionError("a platform assertion failed"), base), base); //$NON-NLS-1$

            try
            {
                runTheWorker(updater, extension.getName());
                fail("an AssertionError must not be answered as a tool result"); //$NON-NLS-1$
            }
            catch (AssertionError expected)
            {
                assertEquals("a platform assertion failed", expected.getMessage()); //$NON-NLS-1$
            }
        }
        finally
        {
            remove(base, extension);
        }
    }

    /** Without the flag the ordinary extension update still runs: it is warned about, not removed. */
    @Test
    public void anOrdinaryExtensionUpdateStillRuns()
    {
        Launch launch = new Launch();

        String answer =
            DatabaseUpdater.passTheExtensionOnlyGate("Ext", "Base", true, true, false, launch); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue("without extensionOnly the call proceeds", launch.ran()); //$NON-NLS-1$
        assertEquals("started", answer); //$NON-NLS-1$
    }

    /** The holder names the base and the other extensions once the base project is resolved. */
    @Test
    public void theScopeHolderDecoratesEveryAnswerItIsGiven()
    {
        JsonObject before = parse(DatabaseUpdater.withUpdateScope("{\"success\":true}", "Ext", "Base")); //$NON-NLS-1$ //$NON-NLS-2$
        assertScopeFields(before, "Base"); //$NON-NLS-1$

        DatabaseUpdater.UpdateScope scope = new DatabaseUpdater.UpdateScope();
        String untouched = scope.decorate("{\"success\":true}"); //$NON-NLS-1$
        assertEquals("before a base project is resolved the answer is untouched", //$NON-NLS-1$
            "{\"success\":true}", untouched); //$NON-NLS-1$
        scope.viaParent("Ext", "Base"); //$NON-NLS-1$ //$NON-NLS-2$
        assertScopeFields(parse(scope.decorate("{\"success\":true}")), "Base"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A success answer keeps its fields and gains the scope. */
    @Test
    public void aSuccessAnswerCarriesTheScope()
    {
        String raw = ToolResult.success().put("updateComplete", true).put("message", "Database update finished successfully") //$NON-NLS-1$ //$NON-NLS-2$
            .toJson();

        JsonObject body = parse(DatabaseUpdater.withUpdateScope(raw, "Ext", "Base")); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(body.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(body.get("updateComplete").getAsBoolean()); //$NON-NLS-1$
        assertScopeFields(body, "Base"); //$NON-NLS-1$
    }

    /** A state-not-UPDATED refusal keeps its state and gains the scope. */
    @Test
    public void aNotUpdatedRefusalCarriesTheScope()
    {
        String raw = ToolResult.error("The database was not updated: the update ended in state " //$NON-NLS-1$
            + "INCREMENTAL_UPDATE_REQUIRED rather than UPDATED.") //$NON-NLS-1$
            .put("stateAfter", "INCREMENTAL_UPDATE_REQUIRED").put("updateComplete", false).toJson(); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject body = parse(DatabaseUpdater.withUpdateScope(raw, "Ext", "Base")); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse(body.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("INCREMENTAL_UPDATE_REQUIRED", body.get("stateAfter").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertScopeFields(body, "Base"); //$NON-NLS-1$
    }

    /** An exception answer keeps its cause fields and gains the scope. */
    @Test
    public void anErrorAnswerCarriesTheScope()
    {
        String raw = ToolResult.error("Could not update the database: locked") //$NON-NLS-1$
            .put("applicationId", "app-1").put("projectName", "Ext").toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        JsonObject body = parse(DatabaseUpdater.withUpdateScope(raw, "Ext", "Base")); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse(body.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("app-1", body.get("applicationId").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertScopeFields(body, "Base"); //$NON-NLS-1$
    }

    /** The confirmationRequired answer, the point of decision about data loss, names what it covers. */
    @Test
    public void aConfirmationRequiredRefusalCarriesTheScope()
    {
        String raw = "{\"success\":false,\"status\":\"confirmationRequired\",\"nothingStarted\":true," //$NON-NLS-1$
            + "\"error\":\"resend with acceptDataLoss=true\",\"dataLossTables\":[\"Catalog.Products\"]}"; //$NON-NLS-1$

        JsonObject body = parse(DatabaseUpdater.withUpdateScope(raw, "Ext", "Base")); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse(body.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("confirmationRequired", body.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalog.Products", body.getAsJsonArray("dataLossTables").get(0).getAsString()); //$NON-NLS-1$
        assertScopeFields(body, "Base"); //$NON-NLS-1$
    }

    /** A dry run goes through the same wrapper and says nothing was updated. */
    @Test
    public void aDryRunAnswerCarriesTheScope()
    {
        IApplicationManager manager = (IApplicationManager)Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[] { IApplicationManager.class },
            (proxy, method, args) -> "getUpdateState".equals(method.getName()) //$NON-NLS-1$
                ? ApplicationUpdateState.UPDATED : null);
        IApplication application = (IApplication)Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[] { IApplication.class },
            (proxy, method, args) -> null);
        String raw = DatabaseUpdater.whatAnUpdateWouldFace(manager, application, null,
            "app-1", "Ext", true, "Base"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        JsonObject body = parse(DatabaseUpdater.withUpdateScope(raw, "Ext", "Base")); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(body.get("dryRun").getAsBoolean()); //$NON-NLS-1$
        assertEquals("Base", body.get("infobaseOwner").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(body.get("scopeWarning").getAsString().startsWith("Dry run: nothing was updated.")); //$NON-NLS-1$ //$NON-NLS-2$
        assertScopeFields(body, "Base"); //$NON-NLS-1$
    }

    /**
     * A dry run that could not read the state is still a dry run: nothing was started, and its
     * warning has to say so, the way the dry run that could read does.
     */
    @Test
    public void aDryRunThatCouldNotReadTheStateStillSaysItIsADryRun()
    {
        IApplicationManager manager = managerFailingItsStateReadWith(
            new LinkageError("aiedt stands for a platform class that did not link"), null); //$NON-NLS-1$
        IApplication application = (IApplication)Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[] { IApplication.class },
            (proxy, method, args) -> null);
        String raw = DatabaseUpdater.whatAnUpdateWouldFace(manager, application, null,
            "app-1", "Ext", true, "Base"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        JsonObject body = parse(raw);
        assertFalse(body.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue("the answer of a dry run says it is one, whatever it could read: " + raw, //$NON-NLS-1$
            body.has("dryRun") && body.get("dryRun").getAsBoolean()); //$NON-NLS-1$
        JsonObject scoped = parse(DatabaseUpdater.withUpdateScope(raw, "Ext", "Base")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(scoped.get("scopeWarning").getAsString().startsWith("Dry run: nothing was updated.")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A status read names the infobase a tracked extension update goes through - the caller who
     * asks by project may never have seen the Pending answer that named it - and invents no scope
     * for the run of a configuration project.
     */
    @Test
    public void aStatusReadNamesTheScopeOfAnExtensionsRun() throws Exception
    {
        IProject base = anOpenProject("aiedt-scope-status-base"); //$NON-NLS-1$
        IProject extension = anOpenProject("aiedt-scope-status-ext"); //$NON-NLS-1$
        try (HeldRun ofTheExtension = new HeldRun(extension.getName());
            HeldRun ofTheBase = new HeldRun(base.getName()))
        {
            JsonObject status = parse(knowingTheBaseOf(extension, base)
                .execute(Map.of("statusOnly", "true"))); //$NON-NLS-1$ //$NON-NLS-2$

            assertTrue(status.get("statusOnly").getAsBoolean()); //$NON-NLS-1$
            assertScopeFields(rowOf(status, extension.getName()), base.getName());
            assertFalse("a configuration project has no base to name", //$NON-NLS-1$
                rowOf(status, base.getName()).has("infobaseProject")); //$NON-NLS-1$
        }
        finally
        {
            remove(base, extension);
        }
    }

    /**
     * Cancelling by project names the scope of the runs it stopped tracking - the exit for a
     * caller whose first answer never arrived - and claims none when there was nothing to stop.
     */
    @Test
    public void cancellingByProjectNamesTheScopeOfWhatItStopped() throws Exception
    {
        IProject base = anOpenProject("aiedt-scope-cancel-base"); //$NON-NLS-1$
        IProject extension = anOpenProject("aiedt-scope-cancel-ext"); //$NON-NLS-1$
        try (HeldRun held = new HeldRun(extension.getName()))
        {
            DatabaseUpdater updater = knowingTheBaseOf(extension, base);

            JsonObject stopped = parse(updater.execute(
                Map.of("cancel", "true", "projectName", extension.getName()))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertEquals(1, stopped.get("stoppedTracking").getAsInt()); //$NON-NLS-1$
            assertScopeFields(stopped, base.getName());

            JsonObject again = parse(updater.execute(
                Map.of("cancel", "true", "projectName", extension.getName()))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertEquals(0, again.get("stoppedTracking").getAsInt()); //$NON-NLS-1$
            assertFalse("nothing was stopped, so no scope is claimed: " + again, //$NON-NLS-1$
                again.has("infobaseProject")); //$NON-NLS-1$
        }
        finally
        {
            remove(base, extension);
        }
    }

    /**
     * The facade's own account of the ordinary update names the dependent extensions without one
     * method name for both update kinds: EDT calls updateInfobase for them after an incremental
     * update and reloadInfobase after a full one.
     */
    @Test
    public void theFacadeHelpNamesTheDependentsWithoutOneMethodForBothUpdateKinds()
    {
        String help = new InfobaseAdminFacadeTool()
            .execute(Map.of("operation", "help", "topic", "update_database")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertTrue(help, help.contains("then updates every extension project in this workspace depending on that base")); //$NON-NLS-1$
        assertFalse(help, help.contains("then calls updateInfobase")); //$NON-NLS-1$
    }

    /** The first answer of a slow update, Pending, names the scope the worker runs with. */
    @Test
    public void aPendingAnswerCarriesTheScope() throws Exception
    {
        String runKey = PendingWorkRegistry.computeRunKey("f16-pending-" + System.nanoTime(), "app-1", //$NON-NLS-1$ //$NON-NLS-2$
            "false", "true", "false", "false"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        try
        {
            String answer = DatabaseUpdater.runOrAnswer(false, runKey, PendingWorkRegistry.UPDATE,
                "Ext", 50L, entry -> //$NON-NLS-1$
                {
                    try
                    {
                        release.await(20, TimeUnit.SECONDS);
                    }
                    catch (InterruptedException interrupted)
                    {
                        Thread.currentThread().interrupt();
                    }
                    finally
                    {
                        finished.countDown();
                    }
                    return "{\"success\":true}"; //$NON-NLS-1$
                }, "Base"); //$NON-NLS-1$

            JsonObject body = parse(answer);
            assertEquals("Pending", body.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("update_database", body.get("operation").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("Ext", body.get("projectName").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertScopeFields(body, "Base"); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            assertTrue("the worker finishes after the test releases it", //$NON-NLS-1$
                finished.await(20, TimeUnit.SECONDS));
            PendingWorkRegistry.UPDATE.remove(runKey);
        }
    }
}
