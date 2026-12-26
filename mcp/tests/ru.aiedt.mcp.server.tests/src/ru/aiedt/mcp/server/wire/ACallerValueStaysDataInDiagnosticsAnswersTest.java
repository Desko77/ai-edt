/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import ru.aiedt.mcp.server.toolkit.ops.DiagnosticsFacadeTool;
import ru.aiedt.mcp.server.wire.jsonrpc.ToolCallResult;

/**
 * A value the caller passes to {@code diagnostics} is data. A line break inside it must not turn
 * the next line of it into a heading or a code fence of the plugin's answer: the plugin's own
 * heading stays where it was, and the value stays readable.
 * <p>
 * Three answers write such a value raw. {@code get_project_errors} echoes an {@code objects}
 * argument that is not a JSON array in a {@code # Request Failed} refusal; {@code help} with
 * {@code find} puts the query into the first line of the answer, and with an unknown
 * {@code topic} quotes it in a refusal of its own. None opens the way the router reads as a
 * failure, so the containment the wire applies to a refused Markdown answer does not reach them:
 * the value has to be contained where it is written. The first refusal quotes an unknown
 * {@code severity} the same way, but {@code get_project_errors} asks for the marker service
 * before it reads that argument, so a headless run cannot reach it; that path is verified
 * against a running EDT instead.
 * </p>
 * <p>
 * CommonMark ends a line at LF, at CRLF and at a lone CR alike, so all three are asked for. All
 * three answers are written before any project or service is touched, which is what makes the
 * test deterministic without a runtime behind it.
 * </p>
 */
public class ACallerValueStaysDataInDiagnosticsAnswersTest
{
    private static final String HEADING = "# Sample heading"; //$NON-NLS-1$

    private static final String FENCE = "```Sample heading"; //$NON-NLS-1$

    /** What the next line of a raw value can open: a heading, or a code fence. */
    private static final String[] STRUCTURE = {HEADING, FENCE};

    /** Every line ending CommonMark reads as one. */
    private static final String[] LINE_ENDINGS = {"\n", "\r\n", "\r"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private static final String OWN_REFUSAL_HEADING = "# Request Failed"; //$NON-NLS-1$

    private static final String OWN_FIND_HEADING = "# diagnostics - find \"Probe63"; //$NON-NLS-1$

    private static final String OBJECTS_REFUSAL =
        "# Request Failed\n\nobjects must be a JSON array of FQN strings, " //$NON-NLS-1$
            + "e.g. [\"Catalog.Products\", \"Document.SalesOrder\"] - got: "; //$NON-NLS-1$

    /** The objects value is echoed in the refusal; its next line must stay data. */
    @Test
    public void anObjectsValueKeepsItsNextLineOutOfTheRefusalsStructure()
    {
        for (String lineEnding : LINE_ENDINGS)
        {
            for (String structure : STRUCTURE)
            {
                Map<String, String> params = new HashMap<>();
                params.put("operation", "get_project_errors"); //$NON-NLS-1$ //$NON-NLS-2$
                params.put("objects", "probe" + lineEnding + structure); //$NON-NLS-1$

                String answer = new DiagnosticsFacadeTool().execute(params);

                assertTrue("the answer is the objects refusal: " + answer, //$NON-NLS-1$
                    answer.startsWith(OBJECTS_REFUSAL + "probe")); //$NON-NLS-1$
                assertValueStaysData(answer, OWN_REFUSAL_HEADING, "probe", structure); //$NON-NLS-1$
            }
        }
    }

    /** The search text is written into the answer's own heading; its next line must stay data. */
    @Test
    public void aHelpSearchValueKeepsItsNextLineOutOfTheHeadingsStructure()
    {
        for (String lineEnding : LINE_ENDINGS)
        {
            for (String structure : STRUCTURE)
            {
                Map<String, String> params = new HashMap<>();
                params.put("operation", "help"); //$NON-NLS-1$ //$NON-NLS-2$
                params.put("find", "Probe63" + lineEnding + structure); //$NON-NLS-1$

                String answer = new DiagnosticsFacadeTool().execute(params);

                assertValueStaysData(answer, OWN_FIND_HEADING, "Probe63", structure); //$NON-NLS-1$
            }
        }
    }

    /** The unknown topic is quoted in the refusal; its next line must stay data. */
    @Test
    public void anUnknownTopicValueKeepsItsNextLineOutOfTheRefusalsStructure()
    {
        // Lower case on purpose: the topic is normalized before it is quoted, and a capital
        // letter would gain an underscore in front of it.
        String[] lowerCase = {"# sample heading", "```sample heading"}; //$NON-NLS-1$ //$NON-NLS-2$
        for (String lineEnding : LINE_ENDINGS)
        {
            for (String structure : lowerCase)
            {
                Map<String, String> params = new HashMap<>();
                params.put("operation", "help"); //$NON-NLS-1$ //$NON-NLS-2$
                params.put("topic", "probe" + lineEnding + structure); //$NON-NLS-1$

                String answer = new DiagnosticsFacadeTool().execute(params);

                assertTrue("the answer is the unknown-topic refusal: " + answer, //$NON-NLS-1$
                    answer.startsWith("# Unknown topic 'probe")); //$NON-NLS-1$
                assertValueStaysData(answer, "# Unknown topic 'probe", "probe", structure); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    /** A value without a line break answers exactly as it did before. */
    @Test
    public void anOrdinaryValueReadsAsBefore()
    {
        Map<String, String> objectsParams = new HashMap<>();
        objectsParams.put("operation", "get_project_errors"); //$NON-NLS-1$ //$NON-NLS-2$
        objectsParams.put("objects", "Catalog.Products"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(OBJECTS_REFUSAL + "Catalog.Products", //$NON-NLS-1$
            new DiagnosticsFacadeTool().execute(objectsParams));

        Map<String, String> findParams = new HashMap<>();
        findParams.put("operation", "help"); //$NON-NLS-1$ //$NON-NLS-2$
        findParams.put("find", "Probe63"); //$NON-NLS-1$

        assertTrue(new DiagnosticsFacadeTool().execute(findParams)
            .startsWith("# diagnostics - find \"Probe63\"\n\n")); //$NON-NLS-1$
    }

    /** The containment the router already applies to a Markdown refusal it recognizes still holds. */
    @Test
    public void theRouterStillContainsARefusalItReadsAsFailed()
    {
        ToolCallResult shaped = McpRequestRouter.shapeResult(new DiagnosticsFacadeTool(),
            new HashMap<String, String>(), "Error: invalid severity\n# Sample heading", null, false); //$NON-NLS-1$

        assertEquals("a refused Markdown answer goes as text", "text", //$NON-NLS-1$ //$NON-NLS-2$
            shaped.getContent().get(0).getType());
        assertEquals(Boolean.TRUE, shaped.getIsError());
        String text = shaped.getContent().get(0).getText();
        assertTrue(text, text.startsWith("Error: invalid severity")); //$NON-NLS-1$
        assertTrue("the heading of the value is escaped: " + text, //$NON-NLS-1$
            text.contains("\n\\# Sample heading")); //$NON-NLS-1$
    }

    /** An ordinary Markdown answer that succeeded crosses the router unchanged and unmarked. */
    @Test
    public void theRouterLeavesAnOrdinaryMarkdownAnswerAlone()
    {
        String ordinary = "# diagnostics - operations\n\n- ordinary line"; //$NON-NLS-1$

        ToolCallResult shaped = McpRequestRouter.shapeResult(new DiagnosticsFacadeTool(),
            new HashMap<String, String>(), ordinary, null, true);

        assertEquals("text", shaped.getContent().get(0).getType()); //$NON-NLS-1$
        assertEquals(ordinary, shaped.getContent().get(0).getText());
        assertNull(shaped.getIsError());
    }

    /**
     * Reads the answer the way a client would split its lines, and holds it to three things: the
     * plugin's own heading is still the first line, the value can still be read, and no line
     * after the first opens the structure the value carried.
     *
     * @param answer the tool's answer
     * @param ownHeading what its first line must still be
     * @param valueStart the start of the value, which must still be in the answer
     * @param structure the line start the value carried
     */
    private static void assertValueStaysData(String answer, String ownHeading, String valueStart,
        String structure)
    {
        String[] lines = answer.split("\\r\\n|\\r|\\n", -1); //$NON-NLS-1$
        assertTrue("the plugin's own heading is still the first line: " + answer, //$NON-NLS-1$
            lines[0].startsWith(ownHeading));
        // The words of the value without the markup that made them structure.
        String readable = structure.replace("#", "").replace("`", "").trim(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the value stays readable: " + answer, //$NON-NLS-1$
            answer.contains(valueStart) && answer.contains(readable));
        for (int i = 1; i < lines.length; i++)
        {
            assertFalse("line " + i + " of the answer opened plugin structure: " + answer, //$NON-NLS-1$ //$NON-NLS-2$
                lines[i].startsWith(structure));
        }
    }
}
