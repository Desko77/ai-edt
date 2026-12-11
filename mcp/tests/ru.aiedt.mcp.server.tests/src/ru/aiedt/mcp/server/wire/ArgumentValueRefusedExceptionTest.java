/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Holds the refusal wording to what a caller needs to put the call right: which argument, which
 * value it sent, and what the argument accepts.
 * <p>
 * The message is the whole answer the caller gets for the call - the router turns it into the error
 * document verbatim - so a message that named only "invalid argument" would leave the caller
 * guessing which of its arguments was refused and what to send instead.
 * </p>
 */
public class ArgumentValueRefusedExceptionTest
{
    private static final String INT_FORM =
        "a whole number from -2147483648 to 2147483647, written as digits, such as 100 or 100.0"; //$NON-NLS-1$

    @Test
    public void theMessageNamesTheArgumentTheValueAndTheAllowedForm()
    {
        ArgumentValueRefusedException refused = new ArgumentValueRefusedException("limit", "2.7", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "is not a whole number", INT_FORM); //$NON-NLS-1$

        assertEquals("Argument 'limit' was supplied as '2.7', which is not a whole number. " //$NON-NLS-1$
            + "Nothing was executed. Allowed form: " + INT_FORM + '.', refused.getMessage()); //$NON-NLS-1$
    }

    @Test
    public void theMessageSaysNothingWasExecuted()
    {
        ArgumentValueRefusedException refused =
            new ArgumentValueRefusedException("count", "many", "is not a number", INT_FORM); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertTrue(refused.getMessage(), refused.getMessage().contains("Nothing was executed")); //$NON-NLS-1$
    }

    /**
     * An argument can carry a whole JSON document. Echoing it back would spend the response the
     * caller asked for on repeating what it already knows.
     */
    @Test
    public void anOverLongValueIsCutRatherThanEchoedWhole()
    {
        String body = "x".repeat(ArgumentValueRefusedException.MAX_QUOTED_VALUE * 3); //$NON-NLS-1$
        ArgumentValueRefusedException refused =
            new ArgumentValueRefusedException("layout", body, "is not a number", INT_FORM); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse("the whole value must not be echoed", refused.getMessage().contains(body)); //$NON-NLS-1$
        assertTrue(refused.getMessage(), refused.getMessage()
            .contains(body.substring(0, ArgumentValueRefusedException.MAX_QUOTED_VALUE)));
        assertTrue(refused.getMessage(), refused.getMessage().contains("the value is longer")); //$NON-NLS-1$
    }

    @Test
    public void thePartsAreAvailableWithoutParsingTheProse()
    {
        ArgumentValueRefusedException refused = new ArgumentValueRefusedException("offset", "1e99", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "is outside the range this argument accepts", INT_FORM); //$NON-NLS-1$

        assertEquals("offset", refused.argumentName()); //$NON-NLS-1$
        assertEquals("1e99", refused.suppliedValue()); //$NON-NLS-1$
        assertEquals("is outside the range this argument accepts", refused.reason()); //$NON-NLS-1$
        assertEquals(INT_FORM, refused.allowedForm());
    }
}
