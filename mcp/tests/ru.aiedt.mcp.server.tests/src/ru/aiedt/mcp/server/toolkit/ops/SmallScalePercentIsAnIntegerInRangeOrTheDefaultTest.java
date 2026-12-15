/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import ru.aiedt.mcp.server.wire.ArgumentValueRefusedException;

/**
 * check_print_width reads its smallScalePercent through the shared extractor, and the operation
 * keeps its own range for a whole number.
 * <p>
 * A call that sends a word or a fraction never reaches the operation: the shared extractor refuses
 * it before the operation starts, naming the argument and the value as supplied. A whole number
 * inside the type reaches the operation, which refuses the ones outside 10..100 and a value the
 * caller sent blank. The call goes through the operation itself, so what is tested is the argument
 * parsing the server runs, not a copy of it; a value that parses gets past the refusal and on to
 * the next check the call fails on - the project names it never sent.
 * </p>
 */
public class SmallScalePercentIsAnIntegerInRangeOrTheDefaultTest
{
    private static final String REFUSAL = "smallScalePercent must be between 10 and 100"; //$NON-NLS-1$

    private static String answerOf(String value)
    {
        return new MxlWorkshopTool().execute(parameters(value));
    }

    /**
     * @param value the percentage as the caller would write it, or <code>null</code> to leave it out
     * @return the call's arguments
     */
    private static Map<String, String> parameters(String value)
    {
        Map<String, String> params = new HashMap<>();
        params.put("operation", "check_print_width"); //$NON-NLS-1$ //$NON-NLS-2$
        if (value != null)
        {
            params.put("smallScalePercent", value); //$NON-NLS-1$
        }
        return params;
    }

    @Test
    public void anAbsentArgumentIsNotRefused()
    {
        assertFalse(answerOf(null).contains(REFUSAL));
    }

    @Test
    public void anIntegerInsideTheRangeIsNotRefused()
    {
        assertFalse(answerOf("75").contains(REFUSAL)); //$NON-NLS-1$
        assertFalse("the boundaries are in range", answerOf("10").contains(REFUSAL)); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answerOf("100").contains(REFUSAL)); //$NON-NLS-1$
    }

    @Test
    public void aNumberOutsideTheRangeIsRefused()
    {
        assertTrue(answerOf("9").contains(REFUSAL)); //$NON-NLS-1$
        assertTrue(answerOf("101").contains(REFUSAL)); //$NON-NLS-1$
    }

    /**
     * A word and a fraction are refused by the shared extractor, before the operation reads its
     * project: the refusal names the argument and the value, and says nothing ran. It used to be
     * the operation's own range wording; the operation cannot answer for a value it never received.
     */
    @Test
    public void aNonNumericOrFractionalValueIsRefusedBeforeTheOperationStarts()
    {
        ArgumentValueRefusedException word = refused("seventy"); //$NON-NLS-1$
        assertRefusalNames(word, "seventy", "is not a number"); //$NON-NLS-1$ //$NON-NLS-2$

        ArgumentValueRefusedException fraction = refused("12.5"); //$NON-NLS-1$
        assertRefusalNames(fraction, "12.5", "is not a whole number"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A value the caller sent empty is still refused, by the operation: the shared extractor reads
     * blank as "not supplied", and this operation will not quietly take its default for a key the
     * caller did send.
     */
    @Test
    public void aBlankSuppliedValueIsRefusedByTheOperation()
    {
        assertTrue(answerOf("").contains(REFUSAL)); //$NON-NLS-1$
    }

    /**
     * @param value the value that must be refused
     * @return the refusal it threw
     */
    private static ArgumentValueRefusedException refused(String value)
    {
        try
        {
            answerOf(value);
        }
        catch (ArgumentValueRefusedException refused)
        {
            return refused;
        }
        fail("the operation answered for a value the extractor cannot read: " + value); //$NON-NLS-1$
        return null;
    }

    /**
     * @param refused the refusal
     * @param value the value that was sent
     * @param reason what is wrong with it
     */
    private static void assertRefusalNames(ArgumentValueRefusedException refused, String value,
        String reason)
    {
        String message = refused.getMessage();
        assertTrue(message, message.contains("'smallScalePercent'")); //$NON-NLS-1$
        assertTrue(message, message.contains("'" + value + "'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(message, message.contains(reason));
        assertTrue(message, message.contains("Nothing was executed")); //$NON-NLS-1$
    }
}
