/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.upkeep;

import java.util.function.Consumer;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.equinox.p2.metadata.Version;

import ru.aiedt.mcp.server.Activator;

/**
 * Runs a manual check or install as a user-visible background job.
 * <p>
 * This is the one route both the status bar and the Updates section use. The job is the place the
 * work actually happens, so the UI thread never waits on a network request or a p2 operation, and
 * the standard progress view provides cancellation for the same work. Only one such job is allowed
 * at a time: a second request is answered with {@link Launch#BUSY} and starts nothing, while the
 * ledger still guards against work started through another consumer.
 * </p>
 */
public final class ReleaseJobs
{
    /** What a manual job does. */
    public enum Kind
    {
        CHECK, INSTALL
    }

    /** Whether a manual request was accepted or refused before starting. */
    public enum Launch
    {
        STARTED, BUSY, UNAVAILABLE
    }

    /** Package-private seam so tests can drive blocking work without a network or p2 profile. */
    interface Operations
    {
        ReleaseOffer check(ReleaseSweep sweep, IProgressMonitor monitor);

        ReleaseOffer install(ReleaseSweep sweep, Version approved, IProgressMonitor monitor);
    }

    private static final Operations DEFAULT_OPERATIONS = new Operations()
    {
        @Override
        public ReleaseOffer check(ReleaseSweep sweep, IProgressMonitor monitor)
        {
            return sweep.checkNow(monitor);
        }

        @Override
        public ReleaseOffer install(ReleaseSweep sweep, Version approved, IProgressMonitor monitor)
        {
            return sweep.installNow(approved, monitor);
        }
    };

    private static final ReleaseJobs INSTANCE = new ReleaseJobs(ReleaseSweep.get());

    private final ReleaseSweep sweep;

    private final Operations operations;

    private final Object monitor = new Object();

    private Job activeJob;

    private Kind activeKind;

    ReleaseJobs(ReleaseSweep sweep, Operations operations)
    {
        this.sweep = sweep;
        this.operations = operations == null ? DEFAULT_OPERATIONS : operations;
    }

    private ReleaseJobs(ReleaseSweep sweep)
    {
        this(sweep, DEFAULT_OPERATIONS);
    }

    /**
     * @return the shared runner used by the status bar and the preferences page
     */
    public static ReleaseJobs get()
    {
        return INSTANCE;
    }

    /**
     * Starts a manual check in the background.
     *
     * @param onFinished called after the job settles, on the job's thread; may be <code>null</code>
     * @return whether the job started
     */
    public Launch check(Consumer<ReleaseOffer> onFinished)
    {
        return launch(Kind.CHECK, null, onFinished);
    }

    /**
     * Starts installing the exact version the user approved, in the background.
     *
     * @param approved the exact version named in the confirmation
     * @param onFinished called after the job settles, on the job's thread; may be <code>null</code>
     * @return whether the job started
     */
    public Launch install(Version approved, Consumer<ReleaseOffer> onFinished)
    {
        if (approved == null)
        {
            return Launch.UNAVAILABLE;
        }
        return launch(Kind.INSTALL, approved, onFinished);
    }

    /**
     * @return <code>true</code> while a manual job is queued or running
     */
    public boolean isBusy()
    {
        synchronized (monitor)
        {
            return activeJob != null;
        }
    }

    /**
     * @return the kind of manual job in flight, or <code>null</code> when none is
     */
    public Kind activeKind()
    {
        synchronized (monitor)
        {
            return activeKind;
        }
    }

    /**
     * Whether the status bar should offer a manual check right now.
     *
     * @return <code>true</code> when a saved, usable site exists, no work is running and no restart
     *         is pending
     */
    public boolean canCheck()
    {
        synchronized (monitor)
        {
            if (activeJob != null)
            {
                return false;
            }
        }
        if (sweep.ledger().busy())
        {
            return false;
        }
        return sweep.manualCheckAvailable();
    }

    private Launch launch(Kind kind, Version approved, Consumer<ReleaseOffer> onFinished)
    {
        final Job job;
        synchronized (monitor)
        {
            if (activeJob != null || sweep.ledger().busy())
            {
                return Launch.BUSY;
            }
            if (!UpkeepPolicy.mayStartWork(sweep.ledger().current().state()))
            {
                return Launch.UNAVAILABLE;
            }
            if (kind == Kind.INSTALL && !sweep.ledger().current().hasUpdate())
            {
                return Launch.UNAVAILABLE;
            }
            job = new Job(titleFor(kind, approved))
            {
                @Override
                protected IStatus run(IProgressMonitor jobMonitor)
                {
                    return runOne(kind, approved, onFinished, jobMonitor);
                }
            };
            // The user asked for this work, so it belongs in the progress view and carries a Cancel
            // button; the monitor it hands us is the cancellation path p2 already honours.
            job.setUser(true);
            activeJob = job;
            activeKind = kind;
        }
        job.schedule();
        return Launch.STARTED;
    }

    private IStatus runOne(Kind kind, Version approved, Consumer<ReleaseOffer> onFinished,
        IProgressMonitor jobMonitor)
    {
        ReleaseOffer result = sweep.ledger().current();
        IStatus status = Status.OK_STATUS;
        try
        {
            if (kind == Kind.CHECK)
            {
                result = operations.check(sweep, jobMonitor);
            }
            else
            {
                result = operations.install(sweep, approved, jobMonitor);
            }
            if (result == null)
            {
                result = sweep.ledger().current();
            }
            if (jobMonitor.isCanceled())
            {
                status = Status.CANCEL_STATUS;
            }
        }
        catch (OperationCanceledException e)
        {
            result = sweep.ledger().current();
            status = Status.CANCEL_STATUS;
        }
        catch (RuntimeException e)
        {
            // The outcome is reported through the ledger and the status surface; the log carries
            // the detail.
            Activator.logError(titleFor(kind, approved) + " failed", e); //$NON-NLS-1$
            result = sweep.ledger().current();
        }
        finally
        {
            synchronized (monitor)
            {
                activeJob = null;
                activeKind = null;
            }
        }
        if (onFinished != null)
        {
            try
            {
                onFinished.accept(result);
            }
            catch (RuntimeException e)
            {
                Activator.logError("The AI-EDT update result could not be reported", e); //$NON-NLS-1$
            }
        }
        return status;
    }

    private static String titleFor(Kind kind, Version approved)
    {
        if (kind == Kind.CHECK)
        {
            return "Checking for an AI-EDT update"; //$NON-NLS-1$
        }
        return "Installing the AI-EDT update" //$NON-NLS-1$
            + (approved == null ? "" : " " + approved); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
