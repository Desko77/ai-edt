/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import org.junit.Test;

/**
 * The guard runs the regular-expression work on its own worker thread and hands any throwable back
 * to the calling thread, so the tool can turn a stack overflow into a refusal.
 */
public class RegexStackGuardTest
{
    /** A stack overflow thrown inside the body comes back as the failure, not out of the guard. */
    @Test
    public void aStackOverflowInTheBodyComesBackAsTheFailure()
    {
        StackOverflowError overflow = new StackOverflowError("probe"); //$NON-NLS-1$
        RegexStackGuard.Outcome<String> outcome = RegexStackGuard.run("regex-guard-test", () -> //$NON-NLS-1$
        {
            throw overflow;
        });

        assertNull(outcome.value);
        assertSame(overflow, outcome.failure);
    }

    /** The body runs on the named worker thread and its value is carried back. */
    @Test
    public void theBodyRunsOnItsOwnWorkerThreadAndReturnsItsValue()
    {
        Thread caller = Thread.currentThread();
        RegexStackGuard.Outcome<Thread> outcome = RegexStackGuard.run("regex-guard-test", //$NON-NLS-1$
            () -> Thread.currentThread());

        assertNull(outcome.failure);
        assertNotNull(outcome.value);
        assertNotSame("the body must not run on the calling thread", caller, outcome.value); //$NON-NLS-1$
        assertEquals("regex-guard-test", outcome.value.getName()); //$NON-NLS-1$
    }
}
