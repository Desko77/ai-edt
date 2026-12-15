/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

/**
 * The diagnostics facade dispatches the transaction-state reading, and the answer says what the
 * running EDT version could not tell.
 * <p>
 * The OSGi harness has no model behind its BM services, which is exactly the case worth pinning: the
 * operation must answer a verdict rather than throw, must state the threshold it judged by, and must
 * list the facts no EDT version publishes - a wait queue written down as zero would be the defect
 * this whole reading exists to avoid.
 * </p>
 */
public class AModelAvailabilityAnswerSaysWhatItCannotKnowTest
{
    /**
     * The operation answers its own report: a verdict, the stated threshold, and the coverage list.
     */
    @Test
    public void theOperationAnswersAVerdictThresholdAndCoverage()
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("operation", "model_availability"); //$NON-NLS-1$

        String answer = new DiagnosticsFacadeTool().execute(params);

        assertTrue(answer, answer.startsWith("# Model availability")); //$NON-NLS-1$
        assertTrue("the answer has to carry a verdict: " + answer, //$NON-NLS-1$
            answer.contains("**Verdict:**")); //$NON-NLS-1$
        assertTrue("the threshold has to be stated beside the verdict: " + answer, //$NON-NLS-1$
            answer.contains("**Threshold:** 30.0 s")); //$NON-NLS-1$
        assertTrue("what the version cannot answer has to be listed: " + answer, //$NON-NLS-1$
            answer.contains("**Not available on this EDT version**")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("threads waiting for the model")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("transaction counters")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("when an active transaction began")); //$NON-NLS-1$
    }
}
