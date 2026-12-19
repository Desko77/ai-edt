/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.Test;

import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.PendingWorkRegistry;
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
        assertTrue(warning, warning.contains("calls updateInfobase for every extension project")); //$NON-NLS-1$
        assertTrue(warning, warning.contains("not preserved or verified unchanged")); //$NON-NLS-1$
        assertTrue(warning, warning.contains("no extension-only path in EDT's orchestration is confirmed")); //$NON-NLS-1$
        String viaParent = body.get("viaParentProject").getAsString(); //$NON-NLS-1$
        assertTrue(viaParent, viaParent.contains("\"" + baseProjectName + "\"")); //$NON-NLS-1$
        assertTrue(viaParent, viaParent.contains("see updateScope and scopeWarning")); //$NON-NLS-1$
        assertTrue("viaParentProject must not repeat the whole scope warning", //$NON-NLS-1$
            viaParent.length() < warning.length());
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

    /** A project that does not resolve is refused by the gate itself, not left to fall through. */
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
        assertTrue(body.get("error").getAsString().contains("not found or is not open")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(body.get("nextStep").getAsString().contains("Open the project")); //$NON-NLS-1$ //$NON-NLS-2$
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
