/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.upkeep;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.net.URI;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.equinox.p2.metadata.Version;
import org.eclipse.jface.preference.PreferenceStore;
import org.junit.Test;

import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.upkeep.ReleaseOffer.State;

/**
 * Covers the manual route that the settings page and the status bar share: it works without the
 * background opt-in, uses the saved address, refuses an approval that no longer names the offered
 * version, and treats cancellation before applying as a change that did not happen.
 */
public class ReleaseSweepManualTest
{
    private static final String SITE = "https://example.org/aiedt/"; //$NON-NLS-1$
    private static final URI SITE_URI = URI.create(SITE);
    private static final Version INSTALLED = Version.create("3.1.0.202608011200"); //$NON-NLS-1$
    private static final Version OFFERED = Version.create("3.2.0.202609011200"); //$NON-NLS-1$
    private static final long NOW = 1_800_000_000_000L;

    @Test
    public void aManualCheckIsNotGatedByTheBackgroundOptIn()
    {
        PreferenceStore store = new PreferenceStore();
        store.setValue(PrefKeys.PREF_UPKEEP_SITE_URL, SITE);
        store.setValue(PrefKeys.PREF_UPKEEP_ENABLED, false);
        ReleaseSweep sweep = new ReleaseSweep(() -> store);

        // A zero deadline settles before any network call while still proving the manual route
        // reached the claim and cancellation path rather than turning back at the opt-in switch.
        ReleaseOffer result = sweep.checkNow(null, 0L);

        assertEquals(State.TIMED_OUT, result.state());
        assertNotNull(result.note());
        assertTrue(result.note(), result.note().contains("timed out")); //$NON-NLS-1$
        assertFalse(result.note(), result.note().contains("was cancelled")); //$NON-NLS-1$
        assertFalse(sweep.ledger().busy());
    }

    @Test
    public void aManualCheckWithoutSavedAddressIsUnavailableAndTouchesNothing()
    {
        PreferenceStore store = new PreferenceStore();
        store.setValue(PrefKeys.PREF_UPKEEP_ENABLED, true);
        ReleaseSweep sweep = new ReleaseSweep(() -> store);

        assertFalse("no saved address means no manual check", sweep.manualCheckAvailable()); //$NON-NLS-1$
        ReleaseOffer result = sweep.checkNow(null, 0L);

        assertEquals(State.DORMANT, result.state());
        assertFalse(sweep.ledger().busy());
    }

    @Test
    public void anInstallRefusesWhenTheOfferChangedSinceTheUserApprovedIt()
    {
        PreferenceStore store = new PreferenceStore();
        store.setValue(PrefKeys.PREF_UPKEEP_SITE_URL, SITE);
        ReleaseSweep sweep = new ReleaseSweep(() -> store);
        sweep.ledger().publish(ReleaseOffer.available(SITE_URI, INSTALLED, OFFERED, NOW));
        Version approved = Version.create("3.2.0.202608011200"); //$NON-NLS-1$

        ReleaseOffer after = sweep.installNow(approved, null, 60_000L);

        assertEquals(State.CHECK_FAILED, after.state());
        assertNotNull(after.note());
        assertTrue(after.note(), after.note().contains(approved.toString()));
        assertTrue(after.note(), after.note().contains(OFFERED.toString()));
        assertTrue(after.note(), after.note().contains("nothing was installed")); //$NON-NLS-1$
        assertEquals(after.state(), sweep.ledger().current().state());
        assertFalse(sweep.ledger().busy());
    }

    @Test
    public void aTimedOutInstallIsReportedAsATimeoutNotAUserCancel()
    {
        PreferenceStore store = new PreferenceStore();
        store.setValue(PrefKeys.PREF_UPKEEP_SITE_URL, SITE);
        ReleaseSweep sweep = new ReleaseSweep(() -> store);
        sweep.ledger().publish(ReleaseOffer.available(SITE_URI, INSTALLED, OFFERED, NOW));

        ReleaseOffer after = sweep.installNow(OFFERED, null, 0L);

        assertEquals(State.TIMED_OUT, after.state());
        assertNotNull(after.note());
        assertTrue(after.note(), after.note().contains("timed out")); //$NON-NLS-1$
        assertFalse(after.note(), after.note().contains("was cancelled")); //$NON-NLS-1$
        assertEquals(State.TIMED_OUT, sweep.ledger().current().state());
        assertFalse(sweep.ledger().busy());
    }

    @Test
    public void aCancelledInstallChangesNothingAndSaysSo()
    {
        PreferenceStore store = new PreferenceStore();
        store.setValue(PrefKeys.PREF_UPKEEP_SITE_URL, SITE);
        ReleaseSweep sweep = new ReleaseSweep(() -> store);
        sweep.ledger().publish(ReleaseOffer.available(SITE_URI, INSTALLED, OFFERED, NOW));
        NullProgressMonitor monitor = new NullProgressMonitor();
        monitor.setCanceled(true);

        ReleaseOffer after = sweep.installNow(OFFERED, monitor, 60_000L);

        assertEquals(State.CANCELLED, after.state());
        assertNotNull(after.note());
        assertTrue(after.note(), after.note().contains("cancelled")); //$NON-NLS-1$
        assertFalse(after.note(), after.note().contains("timed out")); //$NON-NLS-1$
        assertTrue(after.note(), after.note().contains("nothing was installed")); //$NON-NLS-1$
        assertEquals(State.CANCELLED, sweep.ledger().current().state());
        assertFalse(sweep.ledger().busy());
    }
}
