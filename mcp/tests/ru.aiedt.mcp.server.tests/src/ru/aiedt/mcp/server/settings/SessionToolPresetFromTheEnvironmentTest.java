/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.jface.preference.IPreferenceStore;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import ru.aiedt.mcp.server.Activator;

/**
 * The tool preset requested for one EDT run through {@code AIEDT_TOOL_PRESET}.
 * <p>
 * The variable is read once for the process and never written into the preference store. The store
 * keeps the user's saved selection for the next start, while every read the server makes sees the
 * session preset. The tests build a store from an explicit environment value, which is what a fresh
 * process does at class load; the real singleton reads the process environment the same way.
 * </p>
 */
public class SessionToolPresetFromTheEnvironmentTest
{
    private static final String[] TOOL_KEYS =
        {PrefKeys.PREF_DISABLED_TOOLS, PrefKeys.PREF_UNLISTED_TOOLS, PrefKeys.PREF_TOOL_PRESET};

    private IPreferenceStore preferences;

    private final Map<String, String> previousValues = new HashMap<>();

    private final Map<String, Boolean> previousDefaults = new HashMap<>();

    @Before
    public void capturePreferences()
    {
        preferences = Activator.getDefault().getPreferenceStore();
        for (String key : TOOL_KEYS)
        {
            previousValues.put(key, preferences.getString(key));
            previousDefaults.put(key, preferences.isDefault(key));
        }
    }

    @After
    public void restorePreferences()
    {
        for (String key : TOOL_KEYS)
        {
            if (previousDefaults.get(key).booleanValue())
            {
                preferences.setToDefault(key);
            }
            else
            {
                preferences.setValue(key, previousValues.get(key));
            }
        }
    }

    private static void savePreset(ToolProfile preset)
    {
        ToolSettingsStore.getInstance().applyPreset(preset);
    }

    @Test
    public void theEnvironmentPresetWinsOverTheSavedPresetWithoutChangingIt()
    {
        savePreset(ToolProfile.ALL_TOOLS);
        List<String> warnings = new ArrayList<>();

        ToolSettingsStore session = new ToolSettingsStore("READ_ONLY", warnings::add);

        assertEquals(ToolProfile.READ_ONLY, session.getActivePreset());
        assertEquals(ToolProfile.READ_ONLY, session.getSessionPreset());
        assertTrue(session.isSessionPresetActive());
        assertTrue(session.presetBlocksWrites());
        assertEquals(ToolProfile.READ_ONLY.getDisabledTools(), session.getDisabledTools());
        assertEquals(ToolProfile.READ_ONLY.getUnlistedTools(), session.getUnlistedTools());

        assertEquals("the stored choice stays what the user picked", ToolProfile.ALL_TOOLS,
            session.getSavedPreset());
        assertEquals(ToolProfile.ALL_TOOLS.getDisabledTools(), session.getSavedDisabledTools());
        assertEquals(ToolProfile.ALL_TOOLS.getUnlistedTools(), session.getSavedUnlistedTools());
        assertEquals(ToolProfile.ALL_TOOLS.name(), preferences.getString(PrefKeys.PREF_TOOL_PRESET));
        assertEquals("", preferences.getString(PrefKeys.PREF_DISABLED_TOOLS));
        assertEquals("", preferences.getString(PrefKeys.PREF_UNLISTED_TOOLS));
        assertTrue(warnings.isEmpty());
    }

    @Test
    public void aChoiceSavedDuringTheSessionAppliesOnlyAtTheNextStart()
    {
        savePreset(ToolProfile.ALL_TOOLS);
        List<String> warnings = new ArrayList<>();
        ToolSettingsStore session = new ToolSettingsStore("READ_ONLY", warnings::add);
        assertEquals(ToolProfile.READ_ONLY, session.getActivePreset());

        // What the Tools tab writes when the user picks another preset and confirms.
        session.applyPreset(ToolProfile.EDITING);

        assertEquals(ToolProfile.EDITING.name(), preferences.getString(PrefKeys.PREF_TOOL_PRESET));
        assertEquals(ToolProfile.EDITING, session.getSavedPreset());
        assertEquals(ToolProfile.EDITING.getDisabledTools(), session.getSavedDisabledTools());
        assertEquals("the session preset still wins after the user saves another choice",
            ToolProfile.READ_ONLY, session.getActivePreset());
        assertEquals(ToolProfile.READ_ONLY.getDisabledTools(), session.getDisabledTools());
        assertTrue(session.isSessionPresetActive());

        ToolSettingsStore nextStart = new ToolSettingsStore(null, warnings::add);
        assertFalse(nextStart.isSessionPresetActive());
        assertEquals("the saved choice is what a later run without the variable applies",
            ToolProfile.EDITING, nextStart.getActivePreset());
        assertEquals(ToolProfile.EDITING.getDisabledTools(), nextStart.getDisabledTools());
    }

    @Test
    public void anUnknownEnvironmentValueIsIgnoredAndWarnedOnceWithTheAllowedIds()
    {
        savePreset(ToolProfile.CANONICAL);
        List<String> warnings = new ArrayList<>();

        ToolSettingsStore session = new ToolSettingsStore("  not-a-preset  ", warnings::add);

        assertEquals(ToolProfile.CANONICAL, session.getActivePreset());
        assertFalse(session.isSessionPresetActive());
        assertNull(session.getSessionPreset());
        assertEquals(ToolProfile.CANONICAL.getDisabledTools(), session.getDisabledTools());
        assertEquals(ToolProfile.CANONICAL.getUnlistedTools(), session.getUnlistedTools());
        assertEquals(ToolProfile.CANONICAL, session.getSavedPreset());
        assertEquals(ToolProfile.CANONICAL.name(),
            preferences.getString(PrefKeys.PREF_TOOL_PRESET));

        // Repeated reads must not repeat the warning: one bad value is one log entry per process.
        session.getDisabledTools();
        session.getUnlistedTools();
        session.getActivePreset();
        session.getSessionPresetNotice();
        assertEquals(1, warnings.size());
        String warning = warnings.get(0);
        assertTrue("the warning names the rejected value", warning.contains("not-a-preset"));
        for (String id : ToolProfile.selectableIds())
        {
            assertTrue("the warning lists " + id, warning.contains(id));
        }
        assertFalse("the hand-picked marker is not a selectable preset", warning.contains("CUSTOM"));

        String notice = session.getSessionPresetNotice();
        assertTrue("the page explains why the saved selection is in effect",
            notice.contains("not-a-preset"));
        assertTrue(notice.contains("ignored"));
    }

    @Test
    public void thePresetIdIsReadIgnoringCaseAndSurroundingWhitespace()
    {
        savePreset(ToolProfile.ALL_TOOLS);
        for (ToolProfile preset : ToolProfile.values())
        {
            if (preset == ToolProfile.CUSTOM)
            {
                continue;
            }
            List<String> warnings = new ArrayList<>();
            ToolSettingsStore session = new ToolSettingsStore(
                " \t" + preset.name().toLowerCase(Locale.ROOT) + "  ", warnings::add);

            assertEquals(preset, session.getActivePreset());
            assertEquals(preset.getDisabledTools(), session.getDisabledTools());
            assertEquals(preset.getUnlistedTools(), session.getUnlistedTools());
            assertTrue("a valid id is not warned about: " + preset, warnings.isEmpty());
        }

        assertEquals(ToolProfile.READ_ONLY, ToolProfile.fromId("  read_only  "));
        assertNull(ToolProfile.fromId("   "));
        assertNull(ToolProfile.fromId(null));
        assertNull("CUSTOM is the hand-picked fallback, not a selectable preset",
            ToolProfile.fromId("CUSTOM"));
        assertEquals(6, ToolProfile.selectableIds().size());
        assertTrue(ToolProfile.selectableIds().containsAll(Arrays.asList("ALL_TOOLS", "CANONICAL",
            "READ_ONLY", "EDITING", "DEBUG_AND_TEST", "CODE_REVIEW")));
    }

    @Test
    public void aBlankValueIsTheSameAsNoVariable()
    {
        savePreset(ToolProfile.EDITING);
        List<String> warnings = new ArrayList<>();

        ToolSettingsStore blank = new ToolSettingsStore("  \t ", warnings::add);
        assertFalse(blank.isSessionPresetActive());
        assertEquals(ToolProfile.EDITING, blank.getActivePreset());
        assertEquals(ToolProfile.EDITING.getDisabledTools(), blank.getDisabledTools());
        assertEquals("", blank.getSessionPresetNotice());
        assertTrue(warnings.isEmpty());

        ToolSettingsStore absent = new ToolSettingsStore(null, warnings::add);
        assertFalse(absent.isSessionPresetActive());
        assertEquals(ToolProfile.EDITING, absent.getActivePreset());
        assertEquals(ToolProfile.EDITING.getDisabledTools(), absent.getDisabledTools());
        assertEquals("", absent.getSessionPresetNotice());
        assertTrue(warnings.isEmpty());
    }

    @Test
    public void theHandPickedMarkerIsRejectedWithTheWarning()
    {
        savePreset(ToolProfile.ALL_TOOLS);
        List<String> warnings = new ArrayList<>();

        ToolSettingsStore session = new ToolSettingsStore("CUSTOM", warnings::add);

        assertEquals(ToolProfile.ALL_TOOLS, session.getActivePreset());
        assertFalse(session.isSessionPresetActive());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("CUSTOM"));
        assertTrue("CUSTOM is known and only not selectable: " + warnings.get(0), //$NON-NLS-1$
            warnings.get(0).contains("not a selectable tool preset")); //$NON-NLS-1$
        assertFalse(warnings.get(0).contains("not a known")); //$NON-NLS-1$
    }

    @Test
    public void togglingDuringASessionEditsTheSavedSelectionNotTheSessionSet()
    {
        savePreset(ToolProfile.ALL_TOOLS);
        List<String> warnings = new ArrayList<>();
        ToolSettingsStore session = new ToolSettingsStore("READ_ONLY", warnings::add);
        String writer = ToolProfile.READ_ONLY.getDisabledTools().iterator().next();
        assertFalse("the fixture needs a tool READ_ONLY disables", //$NON-NLS-1$
            writer.isEmpty());

        session.setToolEnabled(writer, false);

        assertEquals("the saved selection gains only the ticked tool",
            Set.of(writer), session.getSavedDisabledTools());
        assertEquals("the session preset still governs this run",
            ToolProfile.READ_ONLY.getDisabledTools(), session.getDisabledTools());
        assertEquals(ToolProfile.READ_ONLY, session.getActivePreset());
        assertTrue(warnings.isEmpty());

        savePreset(ToolProfile.ALL_TOOLS);
        ToolCategory group = ToolCategory.values()[0];
        session.setGroupEnabled(group, false);

        assertEquals("the saved selection gains only the group switched off",
            new java.util.HashSet<>(group.getToolNames()), session.getSavedDisabledTools());
        assertEquals("the session preset still governs this run after a group edit",
            ToolProfile.READ_ONLY.getDisabledTools(), session.getDisabledTools());
        assertEquals(ToolProfile.READ_ONLY, session.getActivePreset());
        assertTrue(warnings.isEmpty());
    }

    @Test
    public void aDeniedEnvironmentReadLeavesTheSavedPresetInForce()
    {
        savePreset(ToolProfile.EDITING);
        String value = ToolSettingsStore.environmentPresetValue(() -> {
            throw new SecurityException("environment denied"); //$NON-NLS-1$
        });
        assertNull("a denied environment read is no session value", value); //$NON-NLS-1$

        List<String> warnings = new ArrayList<>();
        ToolSettingsStore store = new ToolSettingsStore(value, warnings::add);
        assertFalse(store.isSessionPresetActive());
        assertEquals(ToolProfile.EDITING, store.getActivePreset());
        assertEquals(ToolProfile.EDITING.getDisabledTools(), store.getDisabledTools());
        assertTrue(warnings.isEmpty());
    }

    @Test
    public void aNonBreakingSpaceAroundThePresetIdIsIgnored()
    {
        savePreset(ToolProfile.ALL_TOOLS);
        List<String> warnings = new ArrayList<>();
        ToolSettingsStore session = new ToolSettingsStore(
            "\u00A0read_only\u00A0", warnings::add); //$NON-NLS-1$

        assertEquals(ToolProfile.READ_ONLY, session.getActivePreset());
        assertTrue(session.isSessionPresetActive());
        assertTrue("a valid id surrounded by non-breaking spaces is not warned about", //$NON-NLS-1$
            warnings.isEmpty());
        assertEquals(ToolProfile.READ_ONLY, ToolProfile.fromId("\u00A0read_only\u00A0")); //$NON-NLS-1$
    }

    @Test
    public void theNoticeNamesTheActiveSessionPresetAndWhyItIsInForce()
    {
        savePreset(ToolProfile.ALL_TOOLS);
        List<String> warnings = new ArrayList<>();

        ToolSettingsStore session = new ToolSettingsStore("read_only", warnings::add);
        String notice = session.getSessionPresetNotice();

        assertTrue(notice.contains("Session preset in effect"));
        assertTrue("the notice names the preset the user sees",
            notice.contains(ToolProfile.READ_ONLY.getDisplayName()));
        assertTrue("the notice carries the preset id", notice.contains(ToolProfile.READ_ONLY.name()));
        assertEquals("AIEDT_TOOL_PRESET", ToolSettingsStore.TOOL_PRESET_ENVIRONMENT_VARIABLE);
        assertTrue(notice.contains(ToolSettingsStore.TOOL_PRESET_ENVIRONMENT_VARIABLE));
        assertTrue(notice.contains("read_only"));
        assertTrue("the notice says the saved selection is not the one in effect",
            notice.contains("saved"));
        assertTrue(notice.contains("not in effect"));
        assertTrue(warnings.isEmpty());

        assertEquals("", new ToolSettingsStore(null, warnings::add).getSessionPresetNotice());
    }
}
