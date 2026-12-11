/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.util.Map;

import ru.aiedt.mcp.server.wire.JsonUtils;

/**
 * Reads a timeout in seconds under one canonical argument name, {@code timeoutSeconds},
 * while still accepting the legacy names some tools shipped with so no existing caller
 * breaks.
 * <p>
 * Precedence when more than one is present: {@code timeoutSeconds} (the canonical name)
 * wins, then {@code timeoutMs} (milliseconds, rounded to the nearest second), then
 * {@code timeout} (seconds). A name that is absent - or blank, which is how a client sends
 * a field it left alone - is skipped and the next name is tried; a name that carries a value
 * the type cannot take is refused, naming the argument and the value, because falling through
 * to a lower-precedence name would answer a different wait from the one the caller asked for.
 * When no name yields a value the caller's default is used. The result is clamped to the
 * caller's bounds and then to what one HTTP request can carry.
 * <p>
 * The second clamp is the shared rule of {@link ResponseDeadline}: a tool that reads its
 * timeout here cannot promise a wait the server would cut the answer off before. The caller's
 * own maximum may be smaller and is applied first, so the tighter of the two wins. A tool whose
 * timeout is the budget of a background job rather than the wait of the call - the analyzer of
 * {@code code_review}, the question of {@code naparnik} - does not read it through here, and
 * {@code scripts/check-tool-wait-deadline.py} names each such reader with its reason.
 * </p>
 */
public final class TimeoutArgs
{
    /** The one name every tool now accepts for a timeout. */
    public static final String CANONICAL = "timeoutSeconds"; //$NON-NLS-1$

    private TimeoutArgs()
    {
    }

    /**
     * Reads a timeout in seconds.
     *
     * @param params the tool arguments
     * @param defaultSeconds the value when no timeout argument is given
     * @param minSeconds the lower bound; a smaller value is raised to it
     * @param maxSeconds the upper bound, or {@code 0} (or negative) for no caller bound; the
     *            shared one-request ceiling applies whatever this is
     * @return the timeout in seconds, within {@code [minSeconds, maxSeconds]} and at most
     *         {@link ResponseDeadline#MAX_WAIT_SECONDS}
     * @throws ru.aiedt.mcp.server.wire.ArgumentValueRefusedException when an accepted name carries
     *             a value that is not a whole number
     */
    public static int readSeconds(Map<String, String> params, int defaultSeconds, int minSeconds,
        int maxSeconds)
    {
        Integer raw = rawSeconds(params);
        int seconds = raw != null ? raw.intValue() : defaultSeconds;
        if (seconds < minSeconds)
        {
            seconds = minSeconds;
        }
        if (maxSeconds > 0 && seconds > maxSeconds)
        {
            seconds = maxSeconds;
        }
        return ResponseDeadline.capWaitSeconds(seconds);
    }

    /**
     * What the caller asked for, before any bound is applied.
     * <p>
     * A tool that caps the wait needs this to tell the caller the wait was shortened; the capped
     * value alone cannot say whether anything was asked for at all. The value is the raw request,
     * so it may be larger than {@link ResponseDeadline#MAX_WAIT_SECONDS}: a tool that reports what
     * it was asked for must be able to read it.
     * </p>
     *
     * @param params the tool arguments.
     * @return the requested seconds under any accepted name, or <code>null</code> when none was given
     * @throws ru.aiedt.mcp.server.wire.ArgumentValueRefusedException when an accepted name carries
     *             a value that is not a whole number
     */
    public static Integer requestedSeconds(Map<String, String> params)
    {
        return rawSeconds(params);
    }

    /**
     * The requested seconds from whichever accepted name is present, or {@code null}
     * when none is given (or the ones given are blank).
     *
     * @throws ru.aiedt.mcp.server.wire.ArgumentValueRefusedException when an accepted name carries
     *             a value that is not a whole number
     */
    private static Integer rawSeconds(Map<String, String> params)
    {
        Integer seconds = JsonUtils.extractIntegerArgument(params, CANONICAL);
        if (seconds != null)
        {
            return seconds;
        }
        Integer millis = JsonUtils.extractIntegerArgument(params, "timeoutMs"); //$NON-NLS-1$
        if (millis != null)
        {
            return Integer.valueOf((int) Math.round(millis.intValue() / 1000.0));
        }
        Integer waiting = JsonUtils.extractIntegerArgument(params, "waitSeconds"); //$NON-NLS-1$
        if (waiting != null)
        {
            // The name a caller coming back for a pending run reaches for, and the name vanessa
            // already answers to. Read here as well, because a caller asked for 600 seconds on a
            // tool that did not know the word and was answered after 30 without being told why.
            return waiting;
        }
        return JsonUtils.extractIntegerArgument(params, "timeout"); //$NON-NLS-1$
    }
}
