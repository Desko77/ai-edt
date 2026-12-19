/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * What the Tools tab says while a session preset is in force.
 * <p>
 * The checkboxes edit the saved selection, not the tools of the current run. Opening the tab must
 * not turn that selection into the session preset, and confirming another preset may change only
 * what the next start will use. A visible notice has to name the preset and the variable so nobody
 * reads the saved selection as the one answering requests now.
 * </p>
 */
public class TheToolsTabAnnouncesTheSessionPresetTest
{
    @Test
    public void theTabNamesTheSessionPresetAndSavesOnlyTheUsersFutureChoice()
    {
        try (AToolsTabOnAShell tab = AToolsTabOnAShell.openWithSessionPreset("READ_ONLY",
            PrefKeys.PREF_TOOL_PRESET, ToolProfile.ALL_TOOLS.name(),
            PrefKeys.PREF_DISABLED_TOOLS, "",
            PrefKeys.PREF_UNLISTED_TOOLS, ""))
        {
            String notice = tab.labelTextContaining("Session preset in effect:");
            assertNotNull("the Tools tab has to announce the preset that is in force", notice);
            assertTrue(notice.contains(ToolProfile.READ_ONLY.getDisplayName()));
            assertTrue(notice.contains("AIEDT_TOOL_PRESET"));
            assertNotNull("the preset label has to say that the combo shows the saved choice",
                tab.labelTextContaining("Saved preset:")); //$NON-NLS-1$

            assertEquals("the combo shows the saved choice", ToolProfile.ALL_TOOLS.ordinal(),
                tab.presetCombo().getSelectionIndex());
            assertFalse("opening the tab does not seed unsaved changes from the session preset",
                tab.hasChanges());
            assertEquals(ToolProfile.READ_ONLY, tab.toolStore().getActivePreset());
            assertEquals(ToolProfile.ALL_TOOLS, tab.toolStore().getSavedPreset());

            tab.choosePreset(ToolProfile.EDITING);
            assertTrue(tab.hasChanges());
            tab.save();

            assertFalse(tab.hasChanges());
            assertEquals(ToolProfile.EDITING.name(),
                tab.store().getString(PrefKeys.PREF_TOOL_PRESET));
            assertEquals(ToolProfile.EDITING, tab.toolStore().getSavedPreset());
            assertEquals("the user's choice is saved for next time", ToolProfile.EDITING,
                new ToolSettingsStore(null, warning -> {
                    // A valid saved preset produces no warning.
                }).getActivePreset());
            assertEquals("the session preset still rules this session", ToolProfile.READ_ONLY,
                tab.toolStore().getActivePreset());
            assertEquals(ToolProfile.READ_ONLY.getDisabledTools(),
                tab.toolStore().getDisabledTools());
            assertNotNull("the notice is still there after saving",
                tab.labelTextContaining("Session preset in effect:"));
        }
    }

    @Test
    public void anUnknownEnvironmentValueIsAnnouncedOnTheWidgetToo()
    {
        try (AToolsTabOnAShell tab = AToolsTabOnAShell.openWithSessionPreset("not-a-preset", //$NON-NLS-1$
            PrefKeys.PREF_TOOL_PRESET, ToolProfile.ALL_TOOLS.name(),
            PrefKeys.PREF_DISABLED_TOOLS, "",
            PrefKeys.PREF_UNLISTED_TOOLS, ""))
        {
            String notice = tab.labelTextContaining("not a selectable tool preset"); //$NON-NLS-1$
            assertNotNull("the Tools tab has to announce the ignored value", notice); //$NON-NLS-1$
            assertTrue(notice.contains("not-a-preset")); //$NON-NLS-1$
            assertEquals("the saved choice is still what the combo shows", //$NON-NLS-1$
                ToolProfile.ALL_TOOLS.ordinal(), tab.presetCombo().getSelectionIndex());
        }
    }
}
