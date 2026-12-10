/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.ops.BslCodeReviewTool;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * A code review that outlives the soft wait is answered with a {@code Pending} envelope and a key,
 * not kept on the request thread until the HTTP server cuts the exchange off.
 * <p>
 * The analyzer is a real external process and a real run takes minutes, so the work here is a
 * probe that holds a latch: what is under test is the road's decision for the tool name
 * {@code code_review} - the listed generic-Pending subject - and the answer it produces when that
 * work has not finished. The probe is reached through the same {@link ToolRoad#runBody} the router
 * calls, with a soft wait short enough for a suite; production always passes
 * {@link PendingExecutor#DEFAULT_SOFT_TIMEOUT_MS}.
 * </p>
 */
public class ACodeReviewPastTheSoftWaitAnswersPendingTest
{
    /** Short enough that a latch held past it always turns into a Pending answer. */
    private static final long SOFT_MS = 200L;

    @Test
    public void aReviewPastTheSoftWaitAnswersPendingWithAKeyAndKeepsRunning() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        String runKey = null;
        try
        {
            String pending = ToolRoad.runBody(new ReviewProbe(release), args("long"), null, SOFT_MS); //$NON-NLS-1$
            JsonObject body = JsonParser.parseString(pending).getAsJsonObject();

            assertEquals("the call answers while the analysis is still running", //$NON-NLS-1$
                "Pending", body.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("the answer is marked as an envelope the router turns into a task", //$NON-NLS-1$
                body.get("pendingEnvelope").getAsBoolean()); //$NON-NLS-1$
            runKey = body.get("runKey").getAsString(); //$NON-NLS-1$
            assertFalse("the key is what the caller comes back with", runKey.isEmpty()); //$NON-NLS-1$
            String hint = body.get("hint").getAsString(); //$NON-NLS-1$
            assertTrue("the hint names the key to poll: " + hint, hint.contains(runKey)); //$NON-NLS-1$
            assertTrue("and says the work continues in the background: " + hint, //$NON-NLS-1$
                hint.contains("continues in the background")); //$NON-NLS-1$

            release.countDown();
            String finished = PendingExecutor.resume(PendingWorkRegistry.GENERIC,
                BslCodeReviewTool.NAME, runKey, 10_000L, null);
            assertTrue("the key collects the report the analysis produced", //$NON-NLS-1$
                finished.contains("\"findings\"")); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            if (runKey != null)
            {
                PendingWorkRegistry.GENERIC.remove(runKey);
            }
        }
    }

    @Test
    public void aReviewWithinTheSoftWaitAnswersDirectly()
    {
        String answer = ToolRoad.runBody(new ReviewProbe(null), args("short"), null, 10_000L); //$NON-NLS-1$
        JsonObject body = JsonParser.parseString(answer).getAsJsonObject();

        assertFalse("a review that fits the wait is not turned into a task", //$NON-NLS-1$
            body.has("status") && "Pending".equals(body.get("status").getAsString())); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the caller gets the findings themselves", body.has("findings")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Why the two answers above are the product's and not the probe's: {@code code_review} is the
     * subject the road wraps, and the generic soft wait is itself inside one request.
     */
    @Test
    public void theReviewIsWhatTheRoadWrapsAndTheSoftWaitFitsOneRequest()
    {
        assertTrue("code_review must be a listed generic-Pending tool", //$NON-NLS-1$
            GenericPending.applies(BslCodeReviewTool.NAME));
        assertEquals("a direct call runs under the review's own name", //$NON-NLS-1$
            BslCodeReviewTool.NAME, ToolRoad.pendingSubject(new BslCodeReviewTool(), args("subject"))); //$NON-NLS-1$
        assertTrue("the generic soft wait has to end before the response deadline", //$NON-NLS-1$
            PendingExecutor.DEFAULT_SOFT_TIMEOUT_MS < ResponseDeadline.maxWaitMillis());
    }

    private static Map<String, String> args(String tag)
    {
        return Map.of("projectName", "ReviewProbe" + tag); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The analyzer's place: a tool named {@code code_review} whose body holds the latch when it has
     * one, and answers the shape the real tool answers.
     */
    private static final class ReviewProbe implements IMcpTool
    {
        private final CountDownLatch hold;

        ReviewProbe(CountDownLatch hold)
        {
            this.hold = hold;
        }

        @Override
        public String getName()
        {
            return BslCodeReviewTool.NAME;
        }

        @Override
        public String getDescription()
        {
            return "a probe standing in for the analyzer"; //$NON-NLS-1$
        }

        @Override
        public String getInputSchema()
        {
            return "{\"type\":\"object\",\"properties\":{\"projectName\":{\"type\":\"string\"}}}"; //$NON-NLS-1$
        }

        @Override
        public ResponseType getResponseType()
        {
            return ResponseType.JSON;
        }

        @Override
        public String execute(Map<String, String> params)
        {
            if (hold != null)
            {
                try
                {
                    hold.await(30, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
            }
            return "{\"project\":\"probe\",\"findingsCount\":0,\"truncated\":false,\"findings\":[]}"; //$NON-NLS-1$
        }
    }
}
