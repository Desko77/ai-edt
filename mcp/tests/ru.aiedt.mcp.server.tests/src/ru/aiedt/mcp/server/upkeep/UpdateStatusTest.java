/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.upkeep;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.net.URI;

import org.eclipse.equinox.p2.metadata.Version;
import org.junit.Test;

/**
 * Covers the wording the Updates section shows without SWT: the saved address is the one manual
 * actions use, every state the page has to name gets its own text, and a refusal keeps its reason.
 */
public class UpdateStatusTest
{
    private static final String SITE = "https://example.org/aiedt/"; //$NON-NLS-1$
    private static final URI SITE_URI = URI.create(SITE);
    private static final Version INSTALLED = Version.create("3.1.0.202608011200"); //$NON-NLS-1$
    private static final Version OFFERED = Version.create("3.2.0.202609011200"); //$NON-NLS-1$
    private static final long NOW = 1_800_000_000_000L;

    @Test
    public void anUnsavedAddressIsNamedAndTheSavedOneIsWhatWillBeUsed()
    {
        String notice = UpdateStatus.unsavedSiteNotice("https://new.example.org/aiedt/", SITE); //$NON-NLS-1$

        assertNotNull(notice);
        assertTrue(notice, notice.contains("not saved")); //$NON-NLS-1$
        assertTrue(notice, notice.contains(SITE));
        assertTrue(notice, notice.contains("saved")); //$NON-NLS-1$
        assertNull(UpdateStatus.unsavedSiteNotice("  " + SITE + " ", SITE)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void noSavedAddressIsUnavailable()
    {
        assertFalse(UpdateStatus.siteUsable("", false)); //$NON-NLS-1$
        String text = UpdateStatus.describe(ReleaseOffer.dormant(), "", false, null); //$NON-NLS-1$

        assertTrue(text, text.contains("Unavailable")); //$NON-NLS-1$
        assertTrue(text, text.toLowerCase().contains("no update site")); //$NON-NLS-1$
        assertFalse(UpdateStatus.canCheck(ReleaseOffer.dormant(), "", false, false)); //$NON-NLS-1$
        assertFalse(UpdateStatus.canInstall(
            ReleaseOffer.available(SITE_URI, INSTALLED, OFFERED, NOW), "", false, false)); //$NON-NLS-1$
    }

    @Test
    public void anUnmanagedProfileIsUnavailableWithItsOwnReason()
    {
        ReleaseOffer unmanaged = ReleaseOffer.unmanaged(SITE_URI,
            "this installation is not managed by p2, so it cannot be updated from a site"); //$NON-NLS-1$
        String text = UpdateStatus.describe(unmanaged, SITE, false, null);

        assertTrue(text, text.contains("Unavailable")); //$NON-NLS-1$
        assertTrue(text, text.contains("not managed by p2")); //$NON-NLS-1$
    }

    @Test
    public void busyCheckAndInstallAreBothVisible()
    {
        String checking = UpdateStatus.describe(ReleaseOffer.dormant(), SITE, false,
            ReleaseJobs.Kind.CHECK);
        assertTrue(checking, checking.contains("Checking")); //$NON-NLS-1$
        assertFalse(UpdateStatus.canCheck(ReleaseOffer.dormant(), SITE, false, true));

        ReleaseOffer installing =
            ReleaseOffer.available(SITE_URI, INSTALLED, OFFERED, NOW).installing();
        String installingText =
            UpdateStatus.describe(installing, SITE, false, ReleaseJobs.Kind.INSTALL);
        assertTrue(installingText, installingText.contains("Installing")); //$NON-NLS-1$
        assertTrue(installingText, installingText.contains(OFFERED.toString()));
        assertFalse(UpdateStatus.canCheck(installing, SITE, false, true));
        assertFalse(UpdateStatus.canInstall(installing, SITE, false, true));
    }

    @Test
    public void upToDateAndAvailableStatesAreDistinct()
    {
        String upToDate = UpdateStatus.describe(
            ReleaseOffer.upToDate(SITE_URI, INSTALLED, NOW), SITE, false, null);
        assertTrue(upToDate, upToDate.contains("No updates")); //$NON-NLS-1$

        ReleaseOffer available = ReleaseOffer.available(SITE_URI, INSTALLED, OFFERED, NOW);
        String availableText = UpdateStatus.describe(available, SITE, false, null);
        assertTrue(availableText, availableText.contains(OFFERED.toString()));
        assertTrue(UpdateStatus.canCheck(available, SITE, false, false));
        assertTrue(UpdateStatus.canInstall(available, SITE, false, false));
    }

    @Test
    public void installCancelledIsNamedAndNothingWasInstalled()
    {
        ReleaseOffer cancelled = ReleaseOffer.cancelled(SITE_URI, INSTALLED, OFFERED,
            "The update installation was cancelled; nothing was installed.", NOW); //$NON-NLS-1$
        String text = UpdateStatus.describe(cancelled, SITE, false, null);

        assertTrue(text, text.contains("cancelled")); //$NON-NLS-1$
        assertTrue(text, text.contains("nothing was installed")); //$NON-NLS-1$
        assertFalse(UpdateStatus.canInstall(cancelled, SITE, false, false));
    }

    @Test
    public void installTimeoutIsNamedAsTimeoutAndNotAsCancel()
    {
        ReleaseOffer timedOut = ReleaseOffer.timedOut(SITE_URI, INSTALLED, OFFERED,
            "The update installation timed out; nothing was installed.", NOW); //$NON-NLS-1$
        String text = UpdateStatus.describe(timedOut, SITE, false, null);

        assertTrue(text, text.contains("timed out")); //$NON-NLS-1$
        assertFalse(text, text.contains("was cancelled")); //$NON-NLS-1$
        assertFalse(UpdateStatus.canInstall(timedOut, SITE, false, false));
    }

    @Test
    public void restartPendingIsNamedWithTheVersionWaitingForTheRestart()
    {
        ReleaseOffer pending = ReleaseOffer.restartPending(SITE_URI, INSTALLED, OFFERED, NOW);
        String text = UpdateStatus.describe(pending, SITE, false, null);

        assertTrue(text, text.contains("Restart required")); //$NON-NLS-1$
        assertTrue(text, text.contains(OFFERED.toString()));
        assertFalse(UpdateStatus.canCheck(pending, SITE, false, false));
        assertFalse(UpdateStatus.canInstall(pending, SITE, false, false));
    }

    @Test
    public void aJobThatDidNotStartGetsItsOwnReason()
    {
        String busy = UpdateStatus.launchProblem(ReleaseJobs.Launch.BUSY);
        String unavailable = UpdateStatus.launchProblem(ReleaseJobs.Launch.UNAVAILABLE);
        assertNotNull(busy);
        assertTrue(busy.toLowerCase().contains("running")); //$NON-NLS-1$
        assertNotNull(unavailable);
        assertTrue(unavailable.toLowerCase().contains("not started")); //$NON-NLS-1$
        assertNull(UpdateStatus.launchProblem(ReleaseJobs.Launch.STARTED));
    }

    @Test
    public void aRefusalKeepsItsReason()
    {
        ReleaseOffer failed =
            ReleaseOffer.failed(SITE_URI, INSTALLED, "p2 refused the profile change", NOW); //$NON-NLS-1$
        String text = UpdateStatus.describe(failed, SITE, false, null);

        assertTrue(text, text.contains("failed")); //$NON-NLS-1$
        assertTrue(text, text.contains("p2 refused the profile change")); //$NON-NLS-1$
    }
}
