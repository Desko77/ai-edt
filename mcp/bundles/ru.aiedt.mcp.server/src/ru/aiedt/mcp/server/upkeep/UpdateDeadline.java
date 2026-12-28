/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.upkeep;

import java.util.function.LongSupplier;

import org.eclipse.core.runtime.IProgressMonitor;

/**
 * A progress monitor with a wall-clock budget, handed to p2 so a manual check or install cannot
 * wait on an unresponsive site for ever.
 * <p>
 * Cancellation is cooperative, the way p2 expects it: the transport and the provisioning job poll
 * {@link #isCanceled()} and abort when it turns true. The deadline is therefore expressed through
 * that same flag rather than by interrupting a thread, so the work is given a chance to stop at a
 * point where nothing has been committed yet.
 * </p>
 * <p>
 * The wrapper distinguishes the two reasons for stopping. An expired budget answers
 * {@link #timedOut()}, while a cancellation that came from the job's own monitor - the user pressing
 * Cancel in the progress view, or the bundle stopping - stays a cancellation.
 * </p>
 */
final class UpdateDeadline
    implements IProgressMonitor
{
    private final IProgressMonitor delegate;

    private final long timeoutNanos;

    private final long startedNanos;

    private final LongSupplier clock;

    private volatile boolean expired;

    private volatile boolean cancelledByCaller;

    UpdateDeadline(IProgressMonitor delegate, long timeoutMillis, LongSupplier clock)
    {
        this.delegate = delegate;
        this.timeoutNanos = Math.max(0L, timeoutMillis) * 1_000_000L;
        this.clock = clock;
        this.startedNanos = clock.getAsLong();
    }

    /**
     * Wraps a monitor unless it is already one of ours, so a caller that supplied a shorter budget
     * keeps it.
     *
     * @param monitor the monitor to wrap, may be <code>null</code>
     * @param timeoutMillis the budget to apply when there is no wrapper yet
     * @return the monitor p2 should receive, never <code>null</code>
     */
    static UpdateDeadline wrapIfNeeded(IProgressMonitor monitor, long timeoutMillis)
    {
        if (monitor instanceof UpdateDeadline)
        {
            return (UpdateDeadline) monitor;
        }
        return new UpdateDeadline(monitor, timeoutMillis, System::nanoTime);
    }

    /**
     * @return <code>true</code> when the budget ran out before a cancellation arrived from the
     *         underlying monitor
     */
    boolean timedOut()
    {
        return expired;
    }

    @Override
    public void beginTask(String name, int totalWork)
    {
        if (delegate != null)
        {
            delegate.beginTask(name, totalWork);
        }
    }

    @Override
    public void done()
    {
        if (delegate != null)
        {
            delegate.done();
        }
    }

    @Override
    public void internalWorked(double work)
    {
        if (delegate != null)
        {
            delegate.internalWorked(work);
        }
    }

    @Override
    public boolean isCanceled()
    {
        if (cancelledByCaller || (delegate != null && delegate.isCanceled()))
        {
            return true;
        }
        if (!expired && clock.getAsLong() - startedNanos >= timeoutNanos)
        {
            expired = true;
        }
        return expired;
    }

    @Override
    public void setCanceled(boolean value)
    {
        cancelledByCaller = value;
        if (delegate != null)
        {
            delegate.setCanceled(value);
        }
    }

    @Override
    public void setTaskName(String name)
    {
        if (delegate != null)
        {
            delegate.setTaskName(name);
        }
    }

    @Override
    public void subTask(String name)
    {
        if (delegate != null)
        {
            delegate.subTask(name);
        }
    }

    @Override
    public void worked(int work)
    {
        if (delegate != null)
        {
            delegate.worked(work);
        }
    }
}
