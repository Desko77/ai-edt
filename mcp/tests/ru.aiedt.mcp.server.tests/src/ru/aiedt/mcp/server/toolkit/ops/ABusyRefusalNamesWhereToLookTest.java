/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import ru.aiedt.mcp.server.support.UiSync;

/**
 * A write turned away because the model was busy says where the model's state can be read.
 * <p>
 * The refusal has always said "nothing was changed" and left the caller with two indistinguishable
 * choices, wait or give up. The sentence added to it names the reading that tells a holder apart
 * from a wedged worker, and it is added in one place - the exception's own message - so every tool
 * that composes its refusal from that message carries it without copying it.
 * </p>
 */
public class ABusyRefusalNamesWhereToLookTest
{
    /** The refusal this project composes for a write that could not reach the UI thread. */
    private static final String BUSY_MESSAGE =
        "The EDT UI thread did not respond within 60000 ms (it is busy, or a modal dialog is " //$NON-NLS-1$
            + "open); nothing was changed"; //$NON-NLS-1$

    /**
     * The answer a writing tool gives names the facade and the operation that reads the transaction
     * state, beside the condition it already named.
     */
    @Test
    public void aWritingToolsBusyRefusalNamesTheModelAvailabilityOperation()
    {
        String answer = EditFormTool.uiBusyAnswer(new UiSync.UiBusyException(BUSY_MESSAGE));

        assertTrue(answer, answer.contains("nothing was changed")); //$NON-NLS-1$
        assertTrue("a caller has to be told where the model state is read: " + answer, //$NON-NLS-1$
            answer.contains("diagnostics")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("operation=model_availability")); //$NON-NLS-1$
    }

    /**
     * The condition keeps its own words and gains exactly one sentence: the original message is a
     * prefix of the refusal, so nothing a caller already matched on has been reworded.
     */
    @Test
    public void theMessageKeepsItsWordingAndGainsOneSentence()
    {
        String message = new UiSync.UiBusyException(BUSY_MESSAGE).getMessage();

        assertEquals(BUSY_MESSAGE + " " + UiSync.UiBusyException.MODEL_AVAILABILITY_HINT, message); //$NON-NLS-1$
    }
}
