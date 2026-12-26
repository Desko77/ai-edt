/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

/**
 * A topic a facade does not know is quoted in the refusal its help answers. The topic is the
 * caller's text: a line break inside it must not turn its next line into a heading or a code
 * fence of the plugin's answer. The refusal's own heading stays, and the topic stays readable.
 * <p>
 * {@code code_search} and {@code launch_debugger} write this refusal themselves; the facades
 * that answer an unknown topic through {@code FacadeParameterHelp} are covered where that helper
 * is. Both are reached through {@code execute}, the way a client reaches them, and answer before
 * any project or service is asked for. The topic is normalized before it is quoted, and a
 * capital letter would gain an underscore in front of it, so the values are lower case.
 * </p>
 */
public class AFacadeUnknownTopicStaysDataInTheHelpRefusalTest
{
    /** Every line ending CommonMark reads as one. */
    private static final String[] LINE_ENDINGS = {"\n", "\r\n", "\r"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** What the next line of a raw topic can open: a heading, or a code fence. */
    private static final String[] STRUCTURE = {"# sample heading", "```sample heading"}; //$NON-NLS-1$ //$NON-NLS-2$

    private static final String OWN_FIRST_LINE = "# Unknown topic 'probe"; //$NON-NLS-1$

    private static String codeSearchHelp(String topic)
    {
        Map<String, String> params = new HashMap<>();
        params.put("operation", "help"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("topic", topic); //$NON-NLS-1$
        return new CodeSearchTool().execute(params);
    }

    private static String launchDebuggerHelp(String topic)
    {
        Map<String, String> params = new HashMap<>();
        params.put("action", "help"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("topic", topic); //$NON-NLS-1$
        return new LaunchDebuggerTool().execute(params);
    }

    /** code_search quotes an unknown topic in its refusal; the topic's next line must stay data. */
    @Test
    public void anUnknownTopicStaysDataInCodeSearch()
    {
        for (String lineEnding : LINE_ENDINGS)
        {
            for (String structure : STRUCTURE)
            {
                assertTopicStaysData(codeSearchHelp("probe" + lineEnding + structure), structure); //$NON-NLS-1$
            }
        }
    }

    /** launch_debugger writes the same refusal its own way; the topic's next line must stay data. */
    @Test
    public void anUnknownTopicStaysDataInLaunchDebugger()
    {
        for (String lineEnding : LINE_ENDINGS)
        {
            for (String structure : STRUCTURE)
            {
                assertTopicStaysData(launchDebuggerHelp("probe" + lineEnding + structure), structure); //$NON-NLS-1$
            }
        }
    }

    /** A topic without a line break is quoted exactly as it was before. */
    @Test
    public void anOrdinaryTopicReadsAsBefore()
    {
        assertTrue(codeSearchHelp("zzzqqqq").startsWith("# Unknown topic 'zzzqqqq'.")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(launchDebuggerHelp("zzzqqqq").startsWith("# Unknown topic 'zzzqqqq'.")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static void assertTopicStaysData(String answer, String structure)
    {
        String[] lines = answer.split("\\r\\n|\\r|\\n", -1); //$NON-NLS-1$
        assertEquals("the refusal's own heading is still the first line: " + answer, //$NON-NLS-1$
            OWN_FIRST_LINE, lines[0]);
        assertTrue("the topic stays readable: " + answer, answer.contains("sample heading")); //$NON-NLS-1$ //$NON-NLS-2$
        for (int i = 1; i < lines.length; i++)
        {
            assertFalse("line " + i + " of the answer opened plugin structure: " + answer, //$NON-NLS-1$ //$NON-NLS-2$
                lines[i].startsWith(structure));
        }
    }
}
