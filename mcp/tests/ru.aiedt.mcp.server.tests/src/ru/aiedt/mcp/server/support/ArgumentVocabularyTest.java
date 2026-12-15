/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.ops.CodeSearchTool;
import ru.aiedt.mcp.server.wire.SchemaComposer;

/**
 * Which of a call's argument names a tool accepts, and what is said about the rest.
 * <p>
 * The accepted set is the tool's schema plus, for a facade, the parameters of the operation the call
 * names, plus the call-level vocabulary in {@link ArgumentVocabulary}. Everything else is named: in a
 * refusal for a writing tool, in a notice for a reading one. This test pins that composition and the
 * two sentences, because the sentence is the whole answer a caller gets - a refusal that does not
 * name the nearest declared name leaves the caller guessing, which is the defect it exists to close.
 * </p>
 * <p>
 * A deliberately wrong name is the material: the case only means something if the wrong name is
 * reported. The last case pins the one thing the check must not do - refuse on a guess - by naming an
 * operation the map does not record.
 * </p>
 */
public class ArgumentVocabularyTest
{
    /** A tool with a schema and nothing else, so the composition can be read on its own. */
    private static class TwoArgumentTool
        implements IMcpTool
    {
        @Override
        public String getName()
        {
            return "two_argument_tool"; //$NON-NLS-1$
        }

        @Override
        public String getDescription()
        {
            return "A tool with two arguments."; //$NON-NLS-1$
        }

        @Override
        public String getInputSchema()
        {
            return SchemaComposer.object()
                .stringProperty("projectName", "the project") //$NON-NLS-1$ //$NON-NLS-2$
                .integerProperty("limit", "how many") //$NON-NLS-1$ //$NON-NLS-2$
                .build();
        }

        @Override
        public String execute(Map<String, String> params)
        {
            return "{}"; //$NON-NLS-1$
        }
    }

    /** A tool whose schema is not JSON, which tells nothing about what it accepts. */
    private static final class UnreadableSchemaTool
        extends TwoArgumentTool
    {
        @Override
        public String getInputSchema()
        {
            return "not a schema"; //$NON-NLS-1$
        }
    }

    @Test
    public void aDeclaredNameIsAccepted()
    {
        ArgumentVocabulary.Reading reading = ArgumentVocabulary.read("two_argument_tool", //$NON-NLS-1$
            new TwoArgumentTool(), args("projectName", "P", "limit", "5")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertTrue(reading.established());
        assertTrue(reading.unknown().toString(), reading.unknown().isEmpty());
    }

    /**
     * The defect itself: a name one letter away from a declared one is unknown, and the answer says
     * which declared name it was probably meant to be.
     */
    @Test
    public void aWrongNameIsNamedWithTheNearestDeclaredOne()
    {
        ArgumentVocabulary.Reading reading = ArgumentVocabulary.read("two_argument_tool", //$NON-NLS-1$
            new TwoArgumentTool(), args("limt", "5")); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(List.of("limt"), reading.unknown()); //$NON-NLS-1$
        assertEquals("limit", reading.suggestionFor("limt")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull("a name nothing is close to has no suggestion to make", //$NON-NLS-1$
            reading.suggestionFor("completelyDifferent")); //$NON-NLS-1$
    }

    /**
     * The call-level vocabulary is accepted without any schema declaring it: the same call would
     * otherwise be refused over a name the server itself reads.
     */
    @Test
    public void aServiceFieldAndAnAliasAreNotUnknown()
    {
        assertTrue(ArgumentVocabulary.isCallLevel("runKey")); //$NON-NLS-1$
        assertTrue(ArgumentVocabulary.isCallLevel("waitSeconds")); //$NON-NLS-1$
        assertFalse(ArgumentVocabulary.isCallLevel("waitSecondsTypo")); //$NON-NLS-1$

        ArgumentVocabulary.Reading reading = ArgumentVocabulary.read("two_argument_tool", //$NON-NLS-1$
            new TwoArgumentTool(), args("limit", "5", "runKey", "k", "timeoutMs", "900")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$

        assertTrue(reading.unknown().toString(), reading.unknown().isEmpty());
    }

    /**
     * A facade is judged by the operation it names, not by its schema union: {@code maxResults} is
     * declared by no schema {@code code_search} advertises and is what {@code text_search} reads.
     */
    @Test
    public void theParametersOfTheNamedOperationAreAccepted()
    {
        ArgumentVocabulary.Reading reading = ArgumentVocabulary.read("code_search", //$NON-NLS-1$
            new CodeSearchTool(), args("operation", "text_search", "query", "Counterpart", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                "maxResults", "5")); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("text_search", reading.operation()); //$NON-NLS-1$
        assertTrue("the operation's own parameters are what this call may carry: " //$NON-NLS-1$
            + reading.unknown(), reading.unknown().isEmpty());
    }

    /**
     * An operation the map does not record is left alone. Not recorded is not the same as reads
     * nothing, and a check that guessed there would turn working calls away.
     */
    @Test
    public void anOperationTheMapDoesNotRecordSaysNothing()
    {
        ArgumentVocabulary.Reading reading = ArgumentVocabulary.read("code_search", //$NON-NLS-1$
            new CodeSearchTool(), args("operation", "noSuchOperation", "anythingAtAll", "1")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertFalse(reading.established());
        assertTrue(reading.unknown().toString(), reading.unknown().isEmpty());
    }

    /** A schema that cannot be read is an absence of knowledge, not a licence to refuse. */
    @Test
    public void anUnreadableSchemaSaysNothing()
    {
        ArgumentVocabulary.Reading reading = ArgumentVocabulary.read("unreadable", //$NON-NLS-1$
            new UnreadableSchemaTool(), args("anything", "1")); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse(reading.established());
        assertTrue(reading.unknown().isEmpty());
    }

    /**
     * What a caller is told, word for word on the facts that matter: the tool, the name, the nearest
     * declared one, and - for a writing tool - that nothing ran.
     */
    @Test
    public void theRefusalSaysNothingRanAndTheNoticeSaysTheToolAnswered()
    {
        ArgumentVocabulary.Reading reading = ArgumentVocabulary.read("two_argument_tool", //$NON-NLS-1$
            new TwoArgumentTool(), args("limt", "5")); //$NON-NLS-1$ //$NON-NLS-2$

        String refusal = reading.refusal();
        assertTrue(refusal, refusal.contains("'two_argument_tool'")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("'limt'")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("did you mean 'limit'")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("Nothing was executed")); //$NON-NLS-1$

        String notice = reading.notice();
        assertTrue(notice, notice.contains("'two_argument_tool'")); //$NON-NLS-1$
        assertTrue(notice, notice.contains("'limt'")); //$NON-NLS-1$
        assertTrue("a reader executed, and the notice must not claim otherwise", //$NON-NLS-1$
            !notice.contains("Nothing was executed")); //$NON-NLS-1$
    }

    /**
     * Pairs into a call's argument map.
     *
     * @param pairs name, value, name, value ...
     * @return the map, in the order given
     */
    private static Map<String, String> args(String... pairs)
    {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2)
        {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }
}
