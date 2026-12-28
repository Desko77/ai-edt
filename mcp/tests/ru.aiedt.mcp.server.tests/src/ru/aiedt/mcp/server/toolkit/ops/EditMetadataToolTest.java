/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.eclipse.jface.preference.IPreferenceStore;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.support.BmObjectHelper;
import ru.aiedt.mcp.server.support.ModelEditabilityGuard;
import ru.aiedt.mcp.server.settings.ToolSettingsStore;

/**
 * Covers the F2 delegated, preset-gated operations ({@code delete_metadata_object},
 * {@code rename_metadata_object}, {@code add_metadata_attribute}) at the point that matters headless:
 * the gate path must return a parseable JSON document.
 * <p>
 * {@code EditMetadataTool.getResponseType()} is JSON, so {@code McpRequestRouter.shapeStructured} runs
 * {@code JsonParser.parseString} over whatever the operation returns and fails the call if it is not
 * JSON. The three delegated handlers run {@code ToolGate.gateOrNull} first; when it trips they must
 * therefore hand back JSON, not the gate's plain rejection text - the same reason the enabled
 * rename path is wrapped by {@code convertRenamerMarkdownToJson}. This test pins that: an unwrapped
 * gate string would make {@code JsonParser.parseString} below throw.
 * </p>
 * <p>
 * {@code ToolGate.gateOrNull} asks {@code McpToolCatalog.isToolEnabled}, which is
 * {@code tools.containsKey(name) && !disabled}. The three names are switched off in the tool settings
 * before each test and the settings are put back after, so the gate trips whatever the JVM-wide
 * catalogue holds at that moment - which is exactly why these assertions see the disabled branch.
 * The ENABLED route (gate returns {@code null}, the standalone runs) needs a live EDT workspace and
 * is a live-verify item; the standalone-vs-facade wording equivalence is structural (router and
 * facade share {@code ToolGate}, see {@code ToolGateTest}). {@code dispatch} is called reflectively
 * because it is private and, unlike {@code execute}, never touches {@code PlatformUI}.
 * </p>
 */
public class EditMetadataToolTest
{
    /** What dispatch answers for an operation it has no handler for. */
    private static final String UNIMPLEMENTED = "not implemented"; //$NON-NLS-1$

    private static final Set<String> GATED = Set.of("delete_metadata_object", "rename_metadata_object", //$NON-NLS-1$ //$NON-NLS-2$
        "add_metadata_attribute"); //$NON-NLS-1$

    private IPreferenceStore store;

    private String presetBefore;

    private String disabledBefore;

    /** Switches the three gated names off, remembering the settings they replace. */
    @Before
    public void theGatedOperationsAreSwitchedOff()
    {
        store = Activator.getDefault().getPreferenceStore();
        presetBefore = store.getString(PrefKeys.PREF_TOOL_PRESET);
        disabledBefore = store.getString(PrefKeys.PREF_DISABLED_TOOLS);
        ToolSettingsStore.getInstance().setDisabledTools(GATED);
    }

    /** Puts the tool settings back as they were before the test. */
    @After
    public void theSettingsGoBack()
    {
        store.setValue(PrefKeys.PREF_DISABLED_TOOLS, disabledBefore);
        store.setValue(PrefKeys.PREF_TOOL_PRESET, presetBefore);
    }

    private static String invokeDispatch(String op, Map<String, String> params) throws Exception
    {
        Method dispatch = EditMetadataTool.class.getDeclaredMethod("dispatch", String.class, Map.class); //$NON-NLS-1$
        dispatch.setAccessible(true);
        return (String)dispatch.invoke(new EditMetadataTool(), op, params);
    }

    private static void assertGatedRejectionIsValidJson(String op) throws Exception
    {
        String result = invokeDispatch(op, new HashMap<>());
        // Must parse as JSON: an unwrapped gate string (the bug this guards) would throw here, the
        // very failure shapeStructured would hit at runtime for this JSON-typed tool.
        JsonElement parsed = JsonParser.parseString(result);
        assertTrue("gated rejection must be a JSON object", parsed.isJsonObject()); //$NON-NLS-1$
        // The gate tripped (the names are switched off) and named the operation it rejected.
        assertTrue("must carry the disabled wording", result.contains("is disabled")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("must name the gated operation", result.contains(op)); //$NON-NLS-1$
        // Not the registry's unknown-op fallback - the op IS registered, it was gated.
        assertFalse("registered op must not read as unimplemented", result.contains(UNIMPLEMENTED)); //$NON-NLS-1$
    }

    @Test
    public void deleteMetadataObjectGatePathIsValidJson() throws Exception
    {
        assertGatedRejectionIsValidJson("delete_metadata_object"); //$NON-NLS-1$
    }

    @Test
    public void renameMetadataObjectGatePathIsValidJson() throws Exception
    {
        assertGatedRejectionIsValidJson("rename_metadata_object"); //$NON-NLS-1$
    }

    @Test
    public void addMetadataAttributeGatePathIsValidJson() throws Exception
    {
        assertGatedRejectionIsValidJson("add_metadata_attribute"); //$NON-NLS-1$
    }

    @Test
    public void dispatchOfAnUnregisteredOperationIsTheNotImplementedFallback() throws Exception
    {
        // Contrast case: an op the registry truly does not know about hits dispatch's own JSON
        // fallback - proving the three names above are registered operations that were gated, not
        // unknown ones. Both branches return JSON (edit_metadata is JSON-typed throughout).
        String op = "not_a_real_edit_metadata_operation_xyz"; //$NON-NLS-1$
        String result = invokeDispatch(op, new HashMap<>());
        JsonElement parsed = JsonParser.parseString(result);
        assertTrue(parsed.isJsonObject());
        assertTrue("unknown op must read as unimplemented, got: " + result, //$NON-NLS-1$
            result.contains(UNIMPLEMENTED));
        assertTrue(result.contains(op));
    }


    /**
     * A formatted metadata response keeps the dry-run tag that the write helper supplies.
     */
    @Test
    public void formattedDryRunResultCarriesThePreviewFlag()
    {
        BmObjectHelper.Result result = new BmObjectHelper.Result();
        result.ok = true;
        result.fqn = "Catalog.Products"; //$NON-NLS-1$
        result.message = "Dry run: property would be set."; //$NON-NLS-1$
        result.tags.put("dryRun", true); //$NON-NLS-1$

        JsonElement json = JsonParser.parseString(EditMetadataTool.formatResult(result,
            "set_object_property")); //$NON-NLS-1$
        assertTrue(json.getAsJsonObject().get("dryRun").getAsBoolean()); //$NON-NLS-1$
        assertEquals("set_object_property", json.getAsJsonObject().get("operation").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A rename refusal that carries the text supportLock line reaches the facade caller with the
     * same fields as a structured field, while the readable error text stays intact.
     */
    @Test
    public void renameRefusalKeepsSupportLockAsAFieldInTheFacadeAnswer() throws Exception
    {
        ModelEditabilityGuard.Editability editability = new ModelEditabilityGuard.Editability();
        editability.answered = true;
        editability.canEdit = false;
        editability.userMode = "ChangesNotAllowed"; //$NON-NLS-1$
        editability.route = "test"; //$NON-NLS-1$
        String line = ModelEditabilityGuard.supportLockLine(
            ModelEditabilityGuard.decide("Document.Order", editability)); //$NON-NLS-1$
        assertNotNull("fixture must produce a supportLock line", line); //$NON-NLS-1$
        String markdown = "Error: Object 'Document.Order' is on vendor support and changes to it " //$NON-NLS-1$
            + "are not allowed (mode ChangesNotAllowed). Nothing was changed.\n" + line; //$NON-NLS-1$

        Method convert = EditMetadataTool.class.getDeclaredMethod("convertRenamerMarkdownToJson", //$NON-NLS-1$
            String.class, String.class);
        convert.setAccessible(true);
        JsonObject answer = JsonParser.parseString(
            (String)convert.invoke(null, markdown, "rename_metadata_object")).getAsJsonObject(); //$NON-NLS-1$

        assertFalse(answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("rename_metadata_object", answer.get("operation").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(answer.get("error").getAsString().contains("is on vendor support")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(answer.get("error").getAsString().contains(line)); //$NON-NLS-1$
        JsonObject supportLock = answer.getAsJsonObject("supportLock"); //$NON-NLS-1$
        assertNotNull("supportLock must be a field of the facade answer", supportLock); //$NON-NLS-1$
        assertEquals("Document.Order", supportLock.get("object").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("ChangesNotAllowed", supportLock.get("userSupportMode").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("false", supportLock.get("canEdit").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ModelEditabilityGuard.NAME, supportLock.get("guard").getAsString()); //$NON-NLS-1$
        assertTrue(supportLock.get("hint").getAsString().contains("configuration extension")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * An ordinary rename refusal carries no supportLock field when its text has no tag line.
     */
    @Test
    public void aRenameRefusalWithoutTheTagCarriesNoSupportLockField() throws Exception
    {
        Method convert = EditMetadataTool.class.getDeclaredMethod("convertRenamerMarkdownToJson", //$NON-NLS-1$
            String.class, String.class);
        convert.setAccessible(true);
        JsonObject answer = JsonParser.parseString(
            (String)convert.invoke(null, "Error: No such object: Document.Missing", //$NON-NLS-1$
                "rename_metadata_object")).getAsJsonObject(); //$NON-NLS-1$

        assertFalse(answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertFalse(answer.toString(), answer.has("supportLock")); //$NON-NLS-1$
    }

    /**
     * Extension-adoption previews return a plan and do not invoke the adopt service.
     */
    @Test
    public void extensionAdoptDryRunReturnsTheBorrowPlan()
    {
        JsonElement json = JsonParser.parseString(MiscOps.dryRunAdoptPlan("adopt_object",
            "Catalog.Products")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(json.getAsJsonObject().get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(json.getAsJsonObject().get("dryRun").getAsBoolean()); //$NON-NLS-1$
        assertEquals("wouldBorrow", json.getAsJsonObject().get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("dryRun", json.getAsJsonObject().get("reason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
