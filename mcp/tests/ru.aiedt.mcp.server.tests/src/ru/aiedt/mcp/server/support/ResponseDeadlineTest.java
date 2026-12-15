/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import ru.aiedt.mcp.server.wire.ToolResult;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The one rule a single HTTP exchange imposes on a tool's wait, checked as arithmetic rather than
 * as a number written twice.
 * <p>
 * The deadline and the cap are two constants of the same class, and the only thing that matters is
 * their relation: a wait allowed to reach the deadline leaves nothing for the answer the wait was
 * for. The caps below are what every caller-supplied timeout ends at, so a wrong relation here
 * would be a wrong relation for every tool at once.
 * </p>
 */
public class ResponseDeadlineTest
{
    @Test
    public void theLongestWaitLeavesRoomForTheAnswer()
    {
        assertTrue("a call must be allowed to wait at all", ResponseDeadline.MAX_WAIT_SECONDS > 0); //$NON-NLS-1$
        assertTrue("the wait has to end before the exchange does", //$NON-NLS-1$
            ResponseDeadline.MAX_WAIT_SECONDS < ResponseDeadline.SERVER_DEADLINE_SECONDS);
        assertEquals(ResponseDeadline.MAX_WAIT_SECONDS * 1000L, ResponseDeadline.maxWaitMillis());
    }

    @Test
    public void aWaitBeyondOneRequestIsCutToTheSharedLimit()
    {
        assertEquals(ResponseDeadline.MAX_WAIT_SECONDS,
            ResponseDeadline.capWaitSeconds(1800));
        assertEquals(ResponseDeadline.MAX_WAIT_SECONDS,
            ResponseDeadline.capWaitSeconds(1800L));
        assertEquals(ResponseDeadline.maxWaitMillis(),
            ResponseDeadline.capWaitMillis(1800_000L));
    }

    @Test
    public void aWaitWithinOneRequestIsLeftAlone()
    {
        assertEquals(30, ResponseDeadline.capWaitSeconds(30));
        assertEquals(30_000L, ResponseDeadline.capWaitMillis(30_000L));
        assertEquals(0L, ResponseDeadline.capWaitMillis(0L));
    }

    /**
     * The JDK reads these two property names, not ours. A rename would turn the deadline off in
     * silence, which is exactly what no test of the constant itself would notice.
     */
    @Test
    public void thePropertiesAreTheOnesTheJdkServerReads()
    {
        assertEquals("sun.net.httpserver.maxRspTime", //$NON-NLS-1$
            ResponseDeadline.MAX_RESPONSE_TIME_PROPERTY);
        assertEquals("sun.net.httpserver.maxReqTime", //$NON-NLS-1$
            ResponseDeadline.MAX_REQUEST_TIME_PROPERTY);
    }

    /**
     * A Pending answer that waited less than it was asked for says so; one that waited exactly
     * what it was asked for does not claim a cut that never happened.
     */
    @Test
    public void aCutWaitIsNamedOnTheAnswerAndAnHonouredOneIsNot()
    {
        JsonObject cut = parse(ResponseDeadline.noteCutWait(ToolResult.success(),
            ResponseDeadline.maxWaitMillis() + 600_000L, ResponseDeadline.maxWaitMillis()).toJson());
        assertTrue("the answer names the wait it actually performed", //$NON-NLS-1$
            cut.has("waitedMs")); //$NON-NLS-1$
        assertEquals(ResponseDeadline.maxWaitMillis(), cut.get("waitedMs").getAsLong()); //$NON-NLS-1$
        assertTrue("the answer says the wait was cut", cut.get("waitCut").getAsBoolean()); //$NON-NLS-1$
        assertTrue("and names the ceiling", //$NON-NLS-1$
            cut.get("waitCutExplanation").getAsString() //$NON-NLS-1$
                .contains(String.valueOf(ResponseDeadline.MAX_WAIT_SECONDS)));

        JsonObject honest = parse(ResponseDeadline.noteCutWait(ToolResult.success(),
            30_000L, 30_000L).toJson());
        assertFalse("a wait that fitted one request is not called cut", //$NON-NLS-1$
            honest.has("waitCut")); //$NON-NLS-1$
        assertEquals(30_000L, honest.get("waitedMs").getAsLong()); //$NON-NLS-1$
    }

    private static JsonObject parse(String json)
    {
        return JsonParser.parseString(json).getAsJsonObject();
    }
}
