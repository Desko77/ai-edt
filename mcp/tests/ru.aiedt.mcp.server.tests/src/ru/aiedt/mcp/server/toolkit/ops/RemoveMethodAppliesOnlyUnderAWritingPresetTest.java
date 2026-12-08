/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.jface.preference.IPreferenceStore;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.settings.ToolProfile;
import ru.aiedt.mcp.server.settings.ToolSettingsStore;

/**
 * A preset that promises not to write keeps that promise through {@code remove_method}: the apply
 * mode is gated on the canonical writer the deletion goes through, while the preview - which reads
 * and writes nothing - still answers under the same preset.
 * <p>
 * The tool sits in the BSL group those presets leave on, exactly like the readers; its writing
 * half is the writer name {@code write_module_source}, and the gate asks about that name, the way
 * every internal caller of the writer does.
 * </p>
 */
public class RemoveMethodAppliesOnlyUnderAWritingPresetTest
{
    private IPreferenceStore store;

    private String presetBefore;

    @Before
    public void aWriteBlockingPreset()
    {
        store = Activator.getDefault().getPreferenceStore();
        presetBefore = store.getString(PrefKeys.PREF_TOOL_PRESET);
        ToolSettingsStore.getInstance().applyPreset(ToolProfile.READ_ONLY);
    }

    @After
    public void thePresetGoesBack()
    {
        ToolSettingsStore.getInstance().applyPreset(ToolProfile.CANONICAL);
        store.setValue(PrefKeys.PREF_TOOL_PRESET, presetBefore);
    }

    private static JsonObject call(String mode)
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "AiEdtNoSuchProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("modulePath", "CommonModules/M/Module.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("methodName", "Что_Угодно"); //$NON-NLS-1$ //$NON-NLS-2$
        if (mode != null)
        {
            params.put("mode", mode); //$NON-NLS-1$
        }
        params.put("token", "0000000000000000000000000000000000000000000000000000000000000000"); //$NON-NLS-1$
        return JsonParser.parseString(new MethodRemover().execute(params)).getAsJsonObject();
    }

    /** Under Read-only, apply refuses before anything is read or written. */
    @Test
    public void applyIsRefusedUnderReadOnly()
    {
        JsonObject refused = call("apply"); //$NON-NLS-1$
        assertFalse(refused.toString(), refused.get("success").getAsBoolean()); //$NON-NLS-1$
        String error = refused.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.toLowerCase().contains("preset")); //$NON-NLS-1$
    }

    /** The preview is a read, and a read is what Read-only exists to allow. */
    @Test
    public void previewStillAnswersUnderReadOnly()
    {
        // Preview reaches the project resolution and fails there - a failure about the project,
        // never the preset refusal, is the proof the preview was not gated.
        JsonObject preview = call("preview"); //$NON-NLS-1$
        String text = preview.toString();
        assertFalse(text, text.toLowerCase().contains("preset does not allow writing")); //$NON-NLS-1$
        assertFalse(text, text.toLowerCase().contains("active tool preset")); //$NON-NLS-1$
    }

    /** Every write-blocking preset, not just Read-only, holds the same line. */
    @Test
    public void everyWriteBlockingPresetRefusesTheApply()
    {
        for (ToolProfile preset : new ToolProfile[] { ToolProfile.READ_ONLY,
            ToolProfile.DEBUG_AND_TEST, ToolProfile.CODE_REVIEW })
        {
            ToolSettingsStore.getInstance().applyPreset(preset);
            JsonObject refused = call("apply"); //$NON-NLS-1$
            assertFalse(preset.name() + " let the removal through: " + refused, //$NON-NLS-1$
                refused.get("success").getAsBoolean()); //$NON-NLS-1$
            assertTrue(refused.get("error").getAsString().toLowerCase().contains("preset")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }
}
