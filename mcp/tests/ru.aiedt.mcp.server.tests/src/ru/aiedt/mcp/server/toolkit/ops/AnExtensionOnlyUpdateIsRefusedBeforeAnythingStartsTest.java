/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.Test;

import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.wire.ToolResult;

/**
 * An explicit extension-only update is refused before anything runs, and the ordinary update of an
 * extension names the base configuration and the other extensions it covers.
 *
 * <p>The gate takes what follows it as a supplier, so a test hands in a recording stand-in and
 * asks whether it was called: the refusal has to leave the readiness check, the run registry, the
 * infobase claim and the platform call untouched. The scope warning is a contract of the answer in
 * both the update and the dry run, not a footnote a caller has to infer from the code.</p>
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

    /** The extension-only request is an error, starts nothing, and names the base project. */
    @Test
    public void anExtensionOnlyRequestIsRefusedBeforeTheLaunch()
    {
        Launch launch = new Launch();

        String answer = DatabaseUpdater.passTheExtensionOnlyGate("Ext", "Base", true, true, launch); //$NON-NLS-1$ //$NON-NLS-2$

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
        assertTrue(error, error.contains("no supported EDT path")); //$NON-NLS-1$
        assertTrue("the refusal names the base configuration it would otherwise change: " + error, //$NON-NLS-1$
            error.contains("\"Base\"")); //$NON-NLS-1$
        assertTrue("the refusal names the other extensions too: " + error, //$NON-NLS-1$
            error.contains("other extensions")); //$NON-NLS-1$
        assertTrue("the refusal says nothing was written: " + error, //$NON-NLS-1$
            error.contains("Nothing was updated, claimed or queued")); //$NON-NLS-1$
    }

    /**
     * The refusal is actionable: it names the ordinary call that does work and the fact that the
     * export reads the infobase rather than the project model.
     */
    @Test
    public void theRefusalSaysWhatToDoInstead()
    {
        JsonObject body = parse(
            DatabaseUpdater.passTheExtensionOnlyGate("Ext", "Base", true, true, null)); //$NON-NLS-1$ //$NON-NLS-2$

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

        String answer = DatabaseUpdater.passTheExtensionOnlyGate("Cfg", null, true, true, launch); //$NON-NLS-1$

        assertFalse(launch.ran());
        JsonObject body = parse(answer);
        assertFalse(body.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("notAnExtensionProject", body.get("reason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(body.get("nothingStarted").getAsBoolean()); //$NON-NLS-1$
        assertTrue(body.get("error").getAsString().contains("is not an extension project")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Without the flag the ordinary extension update still runs: it is warned about, not removed. */
    @Test
    public void anOrdinaryExtensionUpdateStillRuns()
    {
        Launch launch = new Launch();

        String answer = DatabaseUpdater.passTheExtensionOnlyGate("Ext", "Base", true, false, launch); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue("without extensionOnly the call proceeds", launch.ran()); //$NON-NLS-1$
        assertEquals("started", answer); //$NON-NLS-1$
    }

    /** The answer of the ordinary extension update names the base configuration and the other projects. */
    @Test
    public void theOrdinaryScopeWarningNamesTheBaseAndOtherExtensions()
    {
        ToolResult result = ToolResult.success();

        DatabaseUpdater.putViaParentScope(result, "Ext", "Base"); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject body = parse(result.toJson());
        assertEquals("Base", body.get("infobaseProject").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("baseConfigurationAndDependentExtensionProjects", //$NON-NLS-1$ //$NON-NLS-2$
            body.get("updateScope").getAsString()); //$NON-NLS-1$
        String warning = body.get("scopeWarning").getAsString(); //$NON-NLS-1$
        assertTrue(warning, warning.contains("not an extension-only update")); //$NON-NLS-1$
        assertTrue(warning, warning.contains("\"Base\"")); //$NON-NLS-1$
        assertTrue(warning, warning.contains("base configuration")); //$NON-NLS-1$
        assertTrue(warning, warning.contains("every extension project")); //$NON-NLS-1$
        assertTrue(warning, warning.contains("not preserved or verified unchanged")); //$NON-NLS-1$
        assertTrue(warning, warning.contains("extensionOnly=true")); //$NON-NLS-1$
        String viaParent = body.get("viaParentProject").getAsString(); //$NON-NLS-1$
        assertTrue(viaParent, viaParent.contains("not an extension-only update")); //$NON-NLS-1$
        assertTrue(viaParent, viaParent.contains("\"Base\"")); //$NON-NLS-1$
    }

    /** A dry run through the base project announces the same scope and says it changed nothing. */
    @Test
    public void aDryRunThroughTheBaseProjectCarriesTheScopeWarning()
    {
        IApplicationManager manager = (IApplicationManager)Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[] { IApplicationManager.class },
            (proxy, method, args) -> "getUpdateState".equals(method.getName()) //$NON-NLS-1$
                ? ApplicationUpdateState.UPDATED : null);
        IApplication application = (IApplication)Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[] { IApplication.class },
            (proxy, method, args) -> null);

        String answer = DatabaseUpdater.whatAnUpdateWouldFace(manager, application, null,
            "app-1", "Ext", true, "Base"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        JsonObject body = parse(answer);
        assertNotNull(body);
        String warning = body.get("scopeWarning").getAsString(); //$NON-NLS-1$
        assertTrue(warning, warning.startsWith("Dry run: nothing was updated.")); //$NON-NLS-1$
        assertTrue(warning, warning.contains("not an extension-only update")); //$NON-NLS-1$
        assertTrue(warning, warning.contains("\"Base\"")); //$NON-NLS-1$
        assertEquals("baseConfigurationAndDependentExtensionProjects", //$NON-NLS-1$ //$NON-NLS-2$
            body.get("updateScope").getAsString()); //$NON-NLS-1$
    }
}
