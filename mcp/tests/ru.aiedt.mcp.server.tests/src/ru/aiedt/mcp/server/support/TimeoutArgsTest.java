/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import ru.aiedt.mcp.server.wire.ArgumentValueRefusedException;

/**
 * Verifies the unified timeout reader: the canonical {@code timeoutSeconds} and the legacy aliases
 * ({@code timeout} in seconds, {@code timeoutMs} in milliseconds) with the documented precedence,
 * the seconds default, and the clamp - including the SuspendWaiter rule that {@code timeoutMs} beats
 * {@code timeout} when no canonical value is given.
 */
public class TimeoutArgsTest
{
    private static Map<String, String> args(String... kv)
    {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2)
        {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    public void absentUsesDefault()
    {
        assertEquals(60, TimeoutArgs.readSeconds(args(), 60, 1, 0));
    }

    @Test
    public void canonicalTimeoutSeconds()
    {
        assertEquals(45, TimeoutArgs.readSeconds(args("timeoutSeconds", "45"), 60, 1, 0)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void legacyTimeoutAliasStillWorks()
    {
        assertEquals(20, TimeoutArgs.readSeconds(args("timeout", "20"), 60, 1, 0)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void timeoutMsAliasConvertsToSeconds()
    {
        assertEquals(5, TimeoutArgs.readSeconds(args("timeoutMs", "5000"), 60, 1, 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(2, TimeoutArgs.readSeconds(args("timeoutMs", "1500"), 60, 1, 0)); // rounds //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void canonicalWinsOverBothAliases()
    {
        assertEquals(45, TimeoutArgs.readSeconds( //$NON-NLS-1$
            args("timeoutSeconds", "45", "timeoutMs", "9000", "timeout", "10"), 60, 1, 0)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
    }

    @Test
    public void timeoutMsBeatsTimeoutWhenNoCanonical()
    {
        // Preserves the pre-existing wait_for_break precedence.
        assertEquals(9, TimeoutArgs.readSeconds(args("timeoutMs", "9000", "timeout", "10"), 60, 1, 0)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void clampBelowMinAndAboveMax()
    {
        assertEquals(1, TimeoutArgs.readSeconds(args("timeoutSeconds", "0"), 60, 1, 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, TimeoutArgs.readSeconds(args("timeoutSeconds", "-5"), 60, 1, 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(120, TimeoutArgs.readSeconds(args("timeoutSeconds", "999"), 30, 5, 120)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aMissingUpperBoundStillStopsAtOneRequest()
    {
        // "No caller bound" is not "no bound": the shared ceiling of one HTTP request applies
        // whatever the caller's maximum is, and it is the tighter value that wins.
        assertEquals(ResponseDeadline.MAX_WAIT_SECONDS,
            TimeoutArgs.readSeconds(args("timeoutSeconds", "999"), 60, 1, 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ResponseDeadline.MAX_WAIT_SECONDS,
            TimeoutArgs.readSeconds(args("timeoutSeconds", "1800"), 60, 1, 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("a smaller caller bound is the one applied", 120, //$NON-NLS-1$
            TimeoutArgs.readSeconds(args("timeoutSeconds", "999"), 30, 5, 120)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A timeout the caller supplied and this cannot read is refused, naming that argument.
     * <p>
     * It used to be skipped - the next accepted name was tried, or the caller's default was used -
     * which answered a different wait from the one the caller asked for and said nothing about the
     * substitution. Only an absent (or blank) name falls through now; a value that is present is the
     * caller's word and is either honoured or refused.
     * </p>
     */
    @Test
    public void aSuppliedUnparseableTimeoutIsRefused()
    {
        ArgumentValueRefusedException canonical = refused(
            () -> TimeoutArgs.readSeconds(args("timeoutSeconds", "abc"), 60, 1, 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(canonical.getMessage(), canonical.getMessage().contains("'timeoutSeconds'")); //$NON-NLS-1$
        assertTrue(canonical.getMessage(), canonical.getMessage().contains("'abc'")); //$NON-NLS-1$

        // The lower-precedence name is not a fallback for a value the caller did supply.
        ArgumentValueRefusedException alongsideAlias = refused(
            () -> TimeoutArgs.readSeconds(args("timeoutSeconds", "abc", "timeout", "20"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                60, 1, 0));
        assertTrue(alongsideAlias.getMessage(),
            alongsideAlias.getMessage().contains("'timeoutSeconds'")); //$NON-NLS-1$

        ArgumentValueRefusedException millis = refused(
            () -> TimeoutArgs.readSeconds(args("timeoutMs", "xx", "timeout", "15"), 60, 1, 0)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(millis.getMessage(), millis.getMessage().contains("'timeoutMs'")); //$NON-NLS-1$
        assertTrue(millis.getMessage(), millis.getMessage().contains("'xx'")); //$NON-NLS-1$
    }

    @Test
    public void aBlankTimeoutCountsAsNotSupplied()
    {
        // A client that sends an optional field it left alone sends it empty, not absent.
        assertEquals(20, TimeoutArgs.readSeconds(args("timeoutSeconds", "", "timeout", "20"), 60, 1, 0)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(60, TimeoutArgs.readSeconds(args("timeoutSeconds", ""), 60, 1, 0)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Runs one read and hands back the refusal it threw; a default answered instead fails the test.
     *
     * @param read the read that must refuse
     * @return the refusal
     */
    private static ArgumentValueRefusedException refused(Runnable read)
    {
        try
        {
            read.run();
        }
        catch (ArgumentValueRefusedException refused)
        {
            return refused;
        }
        fail("the timeout read answered a value instead of refusing one"); //$NON-NLS-1$
        return null;
    }

    @Test
    public void subSecondTimeoutMsClampsToMin()
    {
        // 499ms rounds to 0s, then the minimum lifts it to 1s.
        assertEquals(1, TimeoutArgs.readSeconds(args("timeoutMs", "499"), 60, 1, 0)); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
