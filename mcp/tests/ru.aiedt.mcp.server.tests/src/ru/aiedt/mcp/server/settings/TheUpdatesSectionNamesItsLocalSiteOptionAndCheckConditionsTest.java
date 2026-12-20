/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.settings;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.Locale;

import org.eclipse.swt.widgets.Button;
import org.junit.Test;

/**
 * Pins the wording of the Updates section against the accepted manual-check contract: https is
 * required except for an explicitly allowed local file directory, and Check for Updates is only
 * offered when the saved address is accepted and no restart is pending.
 */
public class TheUpdatesSectionNamesItsLocalSiteOptionAndCheckConditionsTest
{
    private static final String SITE = "https://updates.example.com/aiedt"; //$NON-NLS-1$

    private static final String LOCAL_LABEL =
        "Accept a local directory (file:) as the update site"; //$NON-NLS-1$

    @Test
    public void theSiteTooltipNamesHttpsAndTheLocalFileException()
    {
        try (AGeneralTabOnAShell tab = AGeneralTabOnAShell.open(PrefKeys.PREF_UPKEEP_SITE_URL, SITE))
        {
            String tooltip = tab.textHolding(SITE).getToolTipText();

            assertTrue("the tooltip names https: " + tooltip, tooltip.contains("https")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("the tooltip names the local file: option: " + tooltip, //$NON-NLS-1$
                tooltip.contains("file:")); //$NON-NLS-1$
            assertTrue("the tooltip says file: needs the option below: " + tooltip, //$NON-NLS-1$
                tooltip.contains("option below")); //$NON-NLS-1$
        }
    }

    @Test
    public void theManualCheckTooltipNamesItsConditionsAndTheLocalOptionKeepsItsLabel()
    {
        try (AGeneralTabOnAShell tab = AGeneralTabOnAShell.open(PrefKeys.PREF_UPKEEP_SITE_URL, SITE))
        {
            Button check = tab.buttonLabelled("Check for Updates"); //$NON-NLS-1$
            String tooltip = check.getToolTipText().toLowerCase(Locale.ROOT);

            assertTrue("the tooltip needs an accepted saved address: " + tooltip, //$NON-NLS-1$
                tooltip.contains("accepted")); //$NON-NLS-1$
            assertTrue("the tooltip needs no pending restart: " + tooltip, //$NON-NLS-1$
                tooltip.contains("restart")); //$NON-NLS-1$
            assertTrue("the tooltip keeps the background switch out of the condition: " + tooltip, //$NON-NLS-1$
                tooltip.contains("background")); //$NON-NLS-1$
            assertNotNull("the file: option keeps its accepted label", //$NON-NLS-1$
                tab.buttonLabelled(LOCAL_LABEL));
            assertNotNull("the page still names its install button", //$NON-NLS-1$
                tab.buttonLabelled("Update Now")); //$NON-NLS-1$
        }
    }
}
