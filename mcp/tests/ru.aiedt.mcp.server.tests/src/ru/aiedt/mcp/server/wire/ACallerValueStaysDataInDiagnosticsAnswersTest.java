/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceRegistration;

import com._1c.g5.v8.dt.validation.marker.IMarkerManager;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.toolkit.ops.DiagnosticsFacadeTool;
import ru.aiedt.mcp.server.wire.jsonrpc.ToolCallResult;

/**
 * A value the caller passes to {@code diagnostics} is data. A line break inside it must not turn
 * the next line of it into a heading or a code fence of the plugin's answer: the plugin's own
 * heading stays where it was, and the value stays readable.
 * <p>
 * Two answers write such a value raw. {@code get_project_errors} quotes an unknown
 * {@code severity} in a {@code # Request Failed} refusal, and {@code help} with {@code find}
 * puts the query into the first line of the answer. Neither opens the way the router reads as a
 * failure, so the containment the wire applies to a refused Markdown answer does not reach them:
 * the value has to be contained where it is written.
 * </p>
 * <p>
 * CommonMark ends a line at LF, at CRLF and at a lone CR alike, so all three are asked for. A
 * headless runtime may offer no marker service, and {@code get_project_errors} asks for one
 * before it reads {@code severity}: a stand-in {@code IMarkerManager} is registered around the
 * calls that need it and taken away after them. Nothing in the product opens to let this test in.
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

    /** The severity value is quoted in the refusal; its next line must stay data. */
    @Test
    public void aSeverityValueKeepsItsNextLineOutOfTheRefusalsStructure() throws Exception
    {
        for (String lineEnding : LINE_ENDINGS)
        {
            for (String structure : STRUCTURE)
            {
                Map<String, String> params = new HashMap<>();
                params.put("operation", "get_project_errors"); //$NON-NLS-1$ //$NON-NLS-2$
                params.put("severity", "probe" + lineEnding + structure); //$NON-NLS-1$

                String answer = getProjectErrorsWithAMarkerManager(params);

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

    /** A value without a line break answers exactly as it did before. */
    @Test
    public void anOrdinaryValueReadsAsBefore() throws Exception
    {
        Map<String, String> severityParams = new HashMap<>();
        severityParams.put("operation", "get_project_errors"); //$NON-NLS-1$ //$NON-NLS-2$
        severityParams.put("severity", "probe"); //$NON-NLS-1$

        assertEquals("# Request Failed\n\nUnrecognized severity 'probe'. " //$NON-NLS-1$
            + "Use a group level (ERROR, WARNING, INFO, ALL) or one of the concrete native " //$NON-NLS-1$
            + "levels (ERRORS, BLOCKER, CRITICAL, MAJOR, MINOR, TRIVIAL, NONE).", //$NON-NLS-1$
            getProjectErrorsWithAMarkerManager(severityParams));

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
        assertTrue("the value stays readable: " + answer, //$NON-NLS-1$
            answer.contains(valueStart) && answer.contains("Sample heading")); //$NON-NLS-1$
        for (int i = 1; i < lines.length; i++)
        {
            assertFalse("line " + i + " of the answer opened plugin structure: " + answer, //$NON-NLS-1$ //$NON-NLS-2$
                lines[i].startsWith(structure));
        }
    }

    /**
     * Runs {@code diagnostics} while a marker service stands in for the one a headless runtime
     * may not have, so that {@code get_project_errors} reaches the place that reads
     * {@code severity}. The stand-in is never asked for a marker: an unknown severity is refused
     * before any is read.
     *
     * @param params the call's arguments
     * @return the tool's answer
     * @throws Exception when waiting for the stand-in to be tracked is interrupted
     */
    private static String getProjectErrorsWithAMarkerManager(Map<String, String> params)
        throws Exception
    {
        InvocationHandler present = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class)
            {
                switch (method.getName())
                {
                case "toString": //$NON-NLS-1$
                    return "marker manager stand-in"; //$NON-NLS-1$
                case "hashCode": //$NON-NLS-1$
                    return Integer.valueOf(System.identityHashCode(proxy));
                default:
                    return Boolean.valueOf(proxy == args[0]);
                }
            }
            throw new UnsupportedOperationException(method.getName());
        };
        IMarkerManager standIn = (IMarkerManager)Proxy.newProxyInstance(
            IMarkerManager.class.getClassLoader(), new Class<?>[] {IMarkerManager.class}, present);
        ServiceRegistration<IMarkerManager> registration = FrameworkUtil.getBundle(Activator.class)
            .getBundleContext().registerService(IMarkerManager.class, standIn, null);
        try
        {
            Activator activator = Activator.getDefault();
            assertNotNull("the plugin bundle is running", activator); //$NON-NLS-1$
            long deadline = System.currentTimeMillis() + 5_000L;
            while (activator.getMarkerManager() == null && System.currentTimeMillis() < deadline)
            {
                Thread.sleep(20L);
            }
            assertNotNull("the stand-in marker manager was not picked up by the plugin", //$NON-NLS-1$
                activator.getMarkerManager());
            return new DiagnosticsFacadeTool().execute(params);
        }
        finally
        {
            registration.unregister();
        }
    }
}
