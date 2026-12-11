/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import ru.aiedt.mcp.server.wire.ToolResult;

/**
 * The one budget a single MCP call shares with the HTTP server that carries it.
 * <p>
 * The JDK's embedded server cuts an exchange off at {@link #SERVER_DEADLINE_SECONDS}. A tool that
 * waits past that point is still working while nobody is left to read its answer: the client gets
 * a broken exchange, no result and no key to come back with. So no caller-supplied wait may be
 * allowed to promise longer than one request can hold, and every place that does the waiting
 * takes its ceiling from here rather than from a number of its own.
 * </p>
 * <p>
 * The deadline is a server fact, not a tool's opinion: it is set on the JDK server from
 * {@link #SERVER_DEADLINE_SECONDS}, the timeout reader clamps to {@link #MAX_WAIT_SECONDS}, and
 * {@code scripts/check-tool-wait-deadline.py} reads the same field to fail a tree whose waits grew
 * past it. There is one copy of the number, and it lives here.
 * </p>
 * <p>
 * Work that legitimately outlives one call is not bounded by this class. The tools that already
 * run long work in the background answer a {@code Pending} envelope at the soft wait and keep the
 * work in their own registry; the budget of such a job is the job's, while the wait of the
 * request is capped here.
 * </p>
 */
public final class ResponseDeadline
{
    /**
     * The JDK server property that bounds how long one response may take. The server reads it once,
     * in a static initializer, so it can only be set before the first server is created.
     */
    public static final String MAX_RESPONSE_TIME_PROPERTY = "sun.net.httpserver.maxRspTime"; //$NON-NLS-1$

    /**
     * The JDK server property that bounds how long one request may take, read at the same moment
     * and for the same reason as {@link #MAX_RESPONSE_TIME_PROPERTY}.
     */
    public static final String MAX_REQUEST_TIME_PROPERTY = "sun.net.httpserver.maxReqTime"; //$NON-NLS-1$

    /**
     * How long the embedded HTTP server is told to allow one exchange, in seconds. The request and
     * the response properties both carry it: a tool call spends its time between the two.
     */
    public static final int SERVER_DEADLINE_SECONDS = 600;

    /**
     * What is held back from the deadline for turning the tool's answer into bytes and writing
     * them. A wait that ends exactly at the deadline leaves nothing for the answer it was waiting
     * for, which is the same failure one moment later.
     */
    public static final int HEADROOM_SECONDS = 30;

    /** The longest a single call may wait for anything, in seconds. */
    public static final int MAX_WAIT_SECONDS = SERVER_DEADLINE_SECONDS - HEADROOM_SECONDS;

    private ResponseDeadline()
    {
        // static helper
    }

    /**
     * @return the longest a single call may wait, in milliseconds
     */
    public static long maxWaitMillis()
    {
        return MAX_WAIT_SECONDS * 1000L;
    }

    /**
     * Cuts a wait in milliseconds down to what one call can carry.
     *
     * @param requestedMillis what the caller asked for
     * @return the requested value, or {@link #maxWaitMillis()} when it is larger
     */
    public static long capWaitMillis(long requestedMillis)
    {
        return Math.min(requestedMillis, maxWaitMillis());
    }

    /**
     * Cuts a wait in seconds down to what one call can carry.
     *
     * @param requestedSeconds what the caller asked for
     * @return the requested value, or {@link #MAX_WAIT_SECONDS} when it is larger
     */
    public static int capWaitSeconds(int requestedSeconds)
    {
        return Math.min(requestedSeconds, MAX_WAIT_SECONDS);
    }

    /**
     * Cuts a wait in seconds down to what one call can carry.
     *
     * @param requestedSeconds what the caller asked for
     * @return the requested value, or {@link #MAX_WAIT_SECONDS} when it is larger
     */
    public static long capWaitSeconds(long requestedSeconds)
    {
        return Math.min(requestedSeconds, MAX_WAIT_SECONDS);
    }

    /**
     * Adds to a {@code Pending} answer how long its call actually waited, and says so when that is
     * less than the caller asked for.
     * <p>
     * A caller that named a longer budget than one request can hold has to learn that from the
     * answer: the work it started is still running, the answer carries the key that collects it,
     * and the wait it named was cut. Saying nothing is what makes a capped wait look like a tool
     * that ignores its own argument.
     * </p>
     *
     * @param answer the {@code Pending} answer being built
     * @param requestedWaitMs the wait the caller asked for
     * @param waitedMs the wait this call actually performed
     * @return the same answer, for chaining
     */
    public static ToolResult noteCutWait(ToolResult answer, long requestedWaitMs, long waitedMs)
    {
        answer.put("waitedMs", waitedMs); //$NON-NLS-1$
        if (requestedWaitMs > waitedMs)
        {
            answer.put("requestedWaitMs", requestedWaitMs) //$NON-NLS-1$
                .put("waitCut", Boolean.TRUE) //$NON-NLS-1$
                .put("waitCutExplanation", waitCutExplanation()); //$NON-NLS-1$
        }
        return answer;
    }

    /**
     * The sentence that names the ceiling, for an answer that has to say a wait was cut.
     *
     * @return the sentence, ending with a full stop
     */
    public static String oneRequestCeiling()
    {
        return "One HTTP request cannot wait longer than " + MAX_WAIT_SECONDS + " seconds."; //$NON-NLS-1$
    }

    /**
     * The sentence that explains a wait cut to one request and points at the key that collects
     * the work it left running.
     *
     * @return the explanation
     */
    public static String waitCutExplanation()
    {
        return oneRequestCeiling()
            + " The work it started keeps running; use the key in this answer to collect it."; //$NON-NLS-1$
    }
}
