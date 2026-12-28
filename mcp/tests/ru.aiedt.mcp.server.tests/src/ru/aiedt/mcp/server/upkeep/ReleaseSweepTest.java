/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.upkeep;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.net.URI;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.equinox.p2.metadata.Version;
import org.eclipse.jface.preference.PreferenceStore;
import org.junit.Test;

import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.support.WorkspacePhase;
import ru.aiedt.mcp.server.upkeep.ReleaseOffer.State;
import ru.aiedt.mcp.server.upkeep.ReleaseSweep.Schedule;
import ru.aiedt.mcp.server.upkeep.UpkeepLedger.Work;

/**
 * Covers what the watcher decides before it ever talks to anything: whether there is work to do,
 * when to do it next, and which settings it is allowed to react to.
 * <p>
 * The last of those is not a detail. The watcher writes the last-check mark through the same
 * preference store it listens to, so an allow-list that is a little too generous turns every
 * completed check into an immediate reschedule - a loop that would look like a working feature
 * while hammering somebody else's server.
 * </p>
 * <p>
 * Start and shutdown are exercised on a watcher of the test's own, never on the shared instance:
 * stopping that one would leave it stopped for the rest of the session.
 * </p>
 */
public class ReleaseSweepTest
{
    private static final String SITE = "https://example.org/aiedt/"; //$NON-NLS-1$
    private static final String OTHER_SITE = "https://mirror.example.org/aiedt/"; //$NON-NLS-1$
    private static final long NOW = 1_800_000_000_000L;
    private static final long HOUR = 60L * 60L * 1000L;
    private static final long MINUTE = 60L * 1000L;

    @Test
    public void anUninitializedStoreHasNothingToWatch()
    {
        Schedule schedule = ReleaseSweep.read(new PreferenceStore());
        assertFalse(schedule.runnable());
        assertEquals(State.DORMANT, schedule.startingPoint().state());
    }

    @Test
    public void withNoPluginToReadTheWatcherStaysOff()
    {
        // Reached while the bundle is stopping, when the store has already gone. Answering "off" is
        // what stops a run in flight from trying to schedule another one on the way out.
        Schedule schedule = ReleaseSweep.read(null);
        assertFalse(schedule.runnable());
        assertEquals(State.DORMANT, schedule.startingPoint().state());
    }

    @Test
    public void aConfiguredSiteRunsOnlyOnceTheFeatureIsSwitchedOn()
    {
        PreferenceStore store = new PreferenceStore();
        store.setDefault(PrefKeys.PREF_UPKEEP_ENABLED, PrefKeys.DEFAULT_UPKEEP_ENABLED);
        store.setValue(PrefKeys.PREF_UPKEEP_SITE_URL, SITE);
        store.setValue(PrefKeys.PREF_UPKEEP_ENABLED, false);

        Schedule off = ReleaseSweep.read(store);
        assertFalse(off.runnable());
        // Dormant, not "awaiting an answer": the address is fine, nobody asked for it to be used.
        assertEquals(State.DORMANT, off.startingPoint().state());

        store.setToDefault(PrefKeys.PREF_UPKEEP_ENABLED);
        Schedule on = ReleaseSweep.read(store);
        assertTrue(on.runnable());
        assertEquals(State.NO_DATA, on.startingPoint().state());
        assertEquals(SITE, on.startingPoint().site().toString());
    }

    @Test
    public void anAddressThatCannotBeUsedSaysSoInsteadOfGoingQuiet()
    {
        PreferenceStore store = new PreferenceStore();
        store.setValue(PrefKeys.PREF_UPKEEP_ENABLED, true);
        store.setValue(PrefKeys.PREF_UPKEEP_SITE_URL, "http://example.org/aiedt/"); //$NON-NLS-1$

        Schedule schedule = ReleaseSweep.read(store);
        assertFalse(schedule.runnable());

        ReleaseOffer starting = schedule.startingPoint();
        assertEquals(State.CHECK_FAILED, starting.state());
        assertNotNull(starting.note());
        assertTrue(starting.note().contains("https")); //$NON-NLS-1$
        // No check was attempted, so there is no time to report one at.
        assertEquals(0L, starting.checkedAtMillis());
    }

    @Test
    public void aLocalSiteNeedsItsOwnPermission()
    {
        PreferenceStore store = new PreferenceStore();
        store.setValue(PrefKeys.PREF_UPKEEP_ENABLED, true);
        store.setValue(PrefKeys.PREF_UPKEEP_SITE_URL, "file:/tmp/aiedt-site/"); //$NON-NLS-1$

        assertFalse(ReleaseSweep.read(store).runnable());

        store.setValue(PrefKeys.PREF_UPKEEP_ALLOW_LOCAL_SITE, true);
        assertTrue(ReleaseSweep.read(store).runnable());
    }

    @Test
    public void theFirstCheckWaitsOutTheStartupDelay()
    {
        Schedule schedule = configured(store(SITE, 24, 5));
        assertEquals(5L * MINUTE, schedule.delayFrom(NOW));
    }

    @Test
    public void aCheckJustMadeIsNotRepeatedOnTheNextRestart()
    {
        PreferenceStore store = store(SITE, 24, 5);
        store.setValue(PrefKeys.PREF_UPKEEP_LAST_CHECK_SITE, SITE);
        store.setValue(PrefKeys.PREF_UPKEEP_LAST_CHECK_MILLIS, NOW);

        // Six restarts in a day must not produce six checks; the wait counts from the last answer.
        assertEquals(24L * HOUR, configured(store).delayFrom(NOW));
    }

    @Test
    public void aMarkLeftOverFromAnotherSiteDoesNotPostponeTheNewOne()
    {
        PreferenceStore store = store(SITE, 24, 5);
        store.setValue(PrefKeys.PREF_UPKEEP_LAST_CHECK_SITE, OTHER_SITE);
        store.setValue(PrefKeys.PREF_UPKEEP_LAST_CHECK_MILLIS, NOW);

        // Someone correcting a wrong address expects an answer today, not tomorrow.
        assertEquals(5L * MINUTE, configured(store).delayFrom(NOW));
    }

    @Test
    public void aFailedCheckIsRetriedSoonerThanTheFullInterval()
    {
        Schedule schedule = configured(store(SITE, 24, 5));
        assertEquals(24L * HOUR, schedule.normalDelay());
        assertTrue(schedule.retryDelay() < schedule.normalDelay());
    }

    @Test
    public void anIntervalOfZeroDoesNotBecomeAHotLoop()
    {
        // Nothing in the preference page can produce this, but a hand-edited settings file can, and
        // the failure mode is a request per pass against somebody else's server.
        Schedule schedule = configured(store(SITE, 0, 0));
        assertTrue(schedule.normalDelay() > 0L);
        assertTrue(schedule.delayFrom(NOW) > 0L);
    }

    @Test
    public void theWatcherIgnoresTheMarkItWritesItself()
    {
        assertFalse(ReleaseSweep.affectsSchedule(PrefKeys.PREF_UPKEEP_LAST_CHECK_MILLIS));
        assertFalse(ReleaseSweep.affectsSchedule(PrefKeys.PREF_UPKEEP_LAST_CHECK_SITE));
        assertFalse(ReleaseSweep.affectsSchedule(PrefKeys.PREF_UPKEEP_NOTIFIED_VERSION));
        assertFalse(ReleaseSweep.affectsSchedule(null));
    }

    @Test
    public void theWatcherReactsToEverySettingThatChangesItsWork()
    {
        assertTrue(ReleaseSweep.affectsSchedule(PrefKeys.PREF_UPKEEP_ENABLED));
        assertTrue(ReleaseSweep.affectsSchedule(PrefKeys.PREF_UPKEEP_SITE_URL));
        assertTrue(ReleaseSweep.affectsSchedule(PrefKeys.PREF_UPKEEP_INTERVAL_HOURS));
        assertTrue(ReleaseSweep.affectsSchedule(PrefKeys.PREF_UPKEEP_STARTUP_DELAY_MINUTES));
        assertTrue(ReleaseSweep.affectsSchedule(PrefKeys.PREF_UPKEEP_ALLOW_LOCAL_SITE));
        assertFalse("local-source selection must not reschedule the saved-site watcher", //$NON-NLS-1$
            ReleaseSweep.affectsSchedule(PrefKeys.PREF_UPKEEP_LOCAL_SOURCE));
    }

    @Test
    public void onlyAChangeOfSourceThrowsAwayWhatWasKnown()
    {
        assertTrue(ReleaseSweep.invalidatesOffer(PrefKeys.PREF_UPKEEP_SITE_URL));
        assertTrue(ReleaseSweep.invalidatesOffer(PrefKeys.PREF_UPKEEP_ALLOW_LOCAL_SITE));
        assertFalse("local-source selection invalidates only local offers", //$NON-NLS-1$
            ReleaseSweep.invalidatesOffer(PrefKeys.PREF_UPKEEP_LOCAL_SOURCE));
        assertTrue("local-source selection invalidates local offers", //$NON-NLS-1$
            ReleaseSweep.invalidatesLocalOffer(PrefKeys.PREF_UPKEEP_LOCAL_SOURCE));
        assertFalse(ReleaseSweep.invalidatesLocalOffer(PrefKeys.PREF_UPKEEP_SITE_URL));
        // A new interval moves the next question without making the last answer wrong.
        assertFalse(ReleaseSweep.invalidatesOffer(PrefKeys.PREF_UPKEEP_INTERVAL_HOURS));
        assertFalse(ReleaseSweep.invalidatesOffer(PrefKeys.PREF_UPKEEP_STARTUP_DELAY_MINUTES));
    }

    @Test
    public void anythingThatInvalidatesAnAnswerAlsoReschedules()
    {
        // Otherwise the offer would be dropped and nothing would ever be scheduled to replace it.
        for (String property : new String[] {PrefKeys.PREF_UPKEEP_SITE_URL,
            PrefKeys.PREF_UPKEEP_ALLOW_LOCAL_SITE})
        {
            assertTrue(property, ReleaseSweep.affectsSchedule(property));
        }
    }

    @Test
    public void aFailedCheckIsNotRememberedAsAnAnswer()
    {
        // The stored mark survives a restart and has no room for "and that one failed". Recording a
        // failure there would read back next session as a completed check, and the short retry the
        // failure earned would silently become the full interval.
        assertFalse(ReleaseSweep.recordsAnswer(State.CHECK_FAILED));
        assertFalse("a cancelled attempt is not an answer either", //$NON-NLS-1$
            ReleaseSweep.recordsAnswer(State.CANCELLED));
        assertFalse("a timed out attempt is not an answer either", //$NON-NLS-1$
            ReleaseSweep.recordsAnswer(State.TIMED_OUT));
        assertTrue(ReleaseSweep.recordsAnswer(State.UP_TO_DATE));
        assertTrue(ReleaseSweep.recordsAnswer(State.UPDATE_AVAILABLE));
    }

    @Test
    public void everyConsumerSeesTheSameState()
    {
        assertSame(ReleaseSweep.get(), ReleaseSweep.get());
        assertSame(ReleaseSweep.get().ledger(), ReleaseSweep.get().ledger());
        assertNotNull(ReleaseSweep.get().ledger().current());
    }

    @Test
    public void aWatcherThatWasNeverStartedShutsDownCleanly()
    {
        ReleaseSweep sweep = new ReleaseSweep();
        sweep.shutdown();
        assertFalse(sweep.pending());
    }

    @Test
    public void startingWithShippedDefaultsSchedulesACheck()
    {
        PreferenceStore source = new PreferenceStore();
        source.setDefault(PrefKeys.PREF_UPKEEP_ENABLED, PrefKeys.DEFAULT_UPKEEP_ENABLED);
        source.setDefault(PrefKeys.PREF_UPKEEP_SITE_URL, PrefKeys.DEFAULT_UPKEEP_SITE_URL);
        source.setDefault(PrefKeys.PREF_UPKEEP_INTERVAL_HOURS, PrefKeys.DEFAULT_UPKEEP_INTERVAL_HOURS);
        source.setDefault(PrefKeys.PREF_UPKEEP_STARTUP_DELAY_MINUTES, PrefKeys.DEFAULT_UPKEEP_STARTUP_DELAY_MINUTES);
        ReleaseSweep sweep = new ReleaseSweep(() -> source);
        try
        {
            sweep.start();
            assertTrue(sweep.isRunning());
            assertTrue(sweep.pending());
            assertEquals(State.NO_DATA, sweep.ledger().current().state());
        }
        finally
        {
            sweep.shutdown();
        }
    }

    @Test
    public void aSlotHeldByOtherWorkOnlyPostponesTheCheck()
    {
        ReleaseSweep sweep = new ReleaseSweep(PreferenceStore::new);
        try
        {
            sweep.start();
            assertFalse(sweep.pending());
            // An install holds the slot. The check has to wait its turn, not give up.
            assertTrue(sweep.ledger().begin(Work.INSTALL).isPresent());

            sweep.sweep(ReleaseSweep.read(store(SITE, 24, 5)), null);
            assertTrue(sweep.pending());
        }
        finally
        {
            sweep.shutdown();
        }
    }

    @Test
    public void aFinishedPassGivesTheWorkSlotBack()
    {
        // The invariant a whole class of bugs hides behind: whatever a pass decides, it must not
        // walk away holding the slot. One left behind is silent and permanent - every later check
        // is refused, the state sticks at "checking", and nothing in the log says why.
        //
        // The site is a local directory that does not exist, so this settles without a network
        // request whichever way it goes: unmanaged when p2 does not run this instance, otherwise a
        // failure to read the directory.
        //
        // A pass turns back before the check while the workspace is building, which is correct and
        // is not the branch under test. Drain the build families first, or the last assertion below
        // fails wherever a build happens to be queued - which on a busy CI runner is a coin toss.
        quietWorkspace();
        ReleaseSweep sweep = new ReleaseSweep(PreferenceStore::new);
        try
        {
            sweep.start();
            PreferenceStore store = store("file:/aiedt-tests-no-such-update-site/", 24, 5); //$NON-NLS-1$
            store.setValue(PrefKeys.PREF_UPKEEP_ALLOW_LOCAL_SITE, true);

            sweep.sweep(ReleaseSweep.read(store), null);

            assertFalse("the pass finished still holding the work slot", //$NON-NLS-1$
                sweep.ledger().busy());
            assertNotEquals("the state was left mid-flight", //$NON-NLS-1$
                State.CHECKING, sweep.ledger().current().state());
            // Proof the pass got as far as taking the slot, rather than turning back at one of the
            // guards before it. Without this the assertions above would also hold for a pass that
            // did nothing at all, and the bug they exist to catch would slip through.
            assertNotEquals("the pass never reached the check", //$NON-NLS-1$
                State.DORMANT, sweep.ledger().current().state());
        }
        finally
        {
            sweep.shutdown();
        }
    }

    @Test
    public void aPendingRestartStopsTheWatcherAskingAgain()
    {
        ReleaseSweep sweep = new ReleaseSweep(PreferenceStore::new);
        try
        {
            sweep.start();
            sweep.ledger().publish(ReleaseOffer.restartPending(URI.create(SITE),
                Version.create("3.1.0.202608011200"), //$NON-NLS-1$
                Version.create("3.2.0.202609011200"), NOW)); //$NON-NLS-1$

            sweep.sweep(ReleaseSweep.read(store(SITE, 24, 5)), null);

            // Nothing but a restart changes this, and a restart ends the process. Coming back every
            // hour to be refused again would be a loop that can never do anything.
            assertFalse(sweep.pending());
            assertEquals(State.RESTART_PENDING, sweep.ledger().current().state());
        }
        finally
        {
            sweep.shutdown();
        }
    }

    @Test
    public void anInternalRescheduleCancellationKeepsTheOfferAndSchedulesNothing()
    {
        quietWorkspace();
        PreferenceStore source = new PreferenceStore();
        source.setValue(PrefKeys.PREF_UPKEEP_SITE_URL, SITE);
        source.setValue(PrefKeys.PREF_UPKEEP_ENABLED, false);
        ReleaseSweep sweep = new ReleaseSweep(() -> source);
        try
        {
            sweep.start();
            assertFalse(sweep.pending());
            sweep.ledger().publish(ReleaseOffer.available(URI.create(SITE), //$NON-NLS-1$
                Version.create("3.1.0.202608011200"), Version.create("3.2.0.202609011200"), NOW)); //$NON-NLS-1$ //$NON-NLS-2$
            Schedule runnable = configured(store(SITE, 24, 5));
            NullProgressMonitor canceled = new NullProgressMonitor();
            canceled.setCanceled(true);

            IStatus status = sweep.sweep(runnable, canceled);

            assertEquals(IStatus.CANCEL, status.getSeverity());
            assertEquals("an internal reschedule must not erase the offer", State.UPDATE_AVAILABLE, //$NON-NLS-1$
                sweep.ledger().current().state());
            assertTrue(sweep.ledger().current().hasUpdate());
            assertFalse(sweep.ledger().busy());
            assertFalse("the reschedule already owns the next wake-up", sweep.pending()); //$NON-NLS-1$
        }
        finally
        {
            sweep.shutdown();
        }
    }

    @Test
    public void aManualCheckWithTheBackgroundOptInOffLeavesNoWakeUp()
    {
        PreferenceStore source = new PreferenceStore();
        source.setValue(PrefKeys.PREF_UPKEEP_SITE_URL, SITE);
        source.setValue(PrefKeys.PREF_UPKEEP_ENABLED, false);
        ReleaseSweep sweep = new ReleaseSweep(() -> source);
        try
        {
            sweep.start();
            assertFalse(sweep.pending());
            ReleaseOffer result = ReleaseOffer.available(URI.create(SITE), //$NON-NLS-1$
                Version.create("3.1.0.202608011200"), Version.create("3.2.0.202609011200"), NOW); //$NON-NLS-1$ //$NON-NLS-2$

            // Drive the scheduling decision with a finished answer: a zero deadline would exit
            // before the realign line and leave the condition this test exists to hold untested.
            sweep.realignAfterManualCheck(ReleaseSweep.read(source), result);
            assertFalse("a manual check must not schedule the disabled watcher", sweep.pending()); //$NON-NLS-1$

            // The same answer with the background opt-in on does realign the schedule, so the
            // assertion above cannot pass by the scheduling path being broken altogether.
            sweep.realignAfterManualCheck(ReleaseSweep.read(store(SITE, 24, 5)), result);
            assertTrue("an enabled background lookup is realigned after a manual check", //$NON-NLS-1$
                sweep.pending());
        }
        finally
        {
            sweep.shutdown();
        }
    }

    @Test
    public void aTimedOutBackgroundCheckPublishesTimeoutAndSchedulesRetry()
    {
        quietWorkspace();
        PreferenceStore source = new PreferenceStore();
        source.setValue(PrefKeys.PREF_UPKEEP_SITE_URL, SITE);
        source.setValue(PrefKeys.PREF_UPKEEP_ENABLED, false);
        ReleaseSweep sweep = new ReleaseSweep(() -> source);
        try
        {
            sweep.start();
            assertFalse(sweep.pending());
            UpdateDeadline expired = new UpdateDeadline(null, 0L, System::nanoTime);

            IStatus status = sweep.sweep(configured(store(SITE, 24, 5)), expired);

            assertEquals(IStatus.OK, status.getSeverity());
            assertEquals(State.TIMED_OUT, sweep.ledger().current().state());
            assertNotNull(sweep.ledger().current().note());
            assertTrue(sweep.ledger().current().note(), //$NON-NLS-1$
                sweep.ledger().current().note().contains("timed out")); //$NON-NLS-1$
            assertFalse(sweep.ledger().busy());
            assertTrue("a timed-out background check has to be retried", sweep.pending()); //$NON-NLS-1$
        }
        finally
        {
            sweep.shutdown();
        }
    }

    @Test
    public void aWatcherDoesNotComeBackAfterItHasBeenShutDown()
    {
        // The bundle stops once, and a start arriving afterwards is a race with shutdown rather
        // than a request: honouring it would put back the listener and the job that shutdown exists
        // to take away.
        ReleaseSweep sweep = new ReleaseSweep();
        sweep.shutdown();
        sweep.start();
        assertFalse(sweep.isRunning());
        assertFalse(sweep.pending());
    }

    /**
     * Waits for the workspace to stop building, so a pass under test is not turned back by the
     * guard that keeps checks out of the way of a build.
     * <p>
     * Bounded rather than joining the job families outright: an unbounded join would trade a
     * failing test for a hung suite, and every caller here still asserts what it needs afterwards.
     * </p>
     */
    private static void quietWorkspace()
    {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (WorkspacePhase.busy() && System.currentTimeMillis() < deadline)
        {
            try
            {
                Thread.sleep(50L);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static PreferenceStore store(String site, int intervalHours, int startupDelayMinutes)
    {
        PreferenceStore store = new PreferenceStore();
        store.setValue(PrefKeys.PREF_UPKEEP_ENABLED, true);
        store.setValue(PrefKeys.PREF_UPKEEP_SITE_URL, site);
        store.setValue(PrefKeys.PREF_UPKEEP_INTERVAL_HOURS, intervalHours);
        store.setValue(PrefKeys.PREF_UPKEEP_STARTUP_DELAY_MINUTES, startupDelayMinutes);
        return store;
    }

    private static Schedule configured(PreferenceStore store)
    {
        Schedule schedule = ReleaseSweep.read(store);
        assertTrue("the fixture should be runnable", schedule.runnable()); //$NON-NLS-1$
        return schedule;
    }
}
