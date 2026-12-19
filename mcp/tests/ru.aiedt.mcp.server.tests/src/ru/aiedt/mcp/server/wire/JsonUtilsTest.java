/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

/**
 * Covers the two helper families in {@link JsonUtils}: the JSON envelopes served outside the
 * tool-call path, and the argument extractors tools read their parameters through.
 */
public class JsonUtilsTest
{
    // ---- string argument ----

    @Test
    public void stringArgumentComesBackVerbatimWhenPresent()
    {
        Map<String, String> params = new HashMap<>();
        params.put("project", "Demo");
        assertEquals("Demo", JsonUtils.extractStringArgument(params, "project"));
    }

    @Test
    public void stringArgumentIsNullWhenMissingOrWhenParamsAreAbsent()
    {
        assertNull(JsonUtils.extractStringArgument(new HashMap<>(), "missing"));
        assertNull(JsonUtils.extractStringArgument(null, "anything"));
        assertNull(JsonUtils.extractStringArgument(new HashMap<>(), null));
    }

    // ---- boolean argument ----

    @Test
    public void booleanArgumentRecognizesTrueSpellings()
    {
        Map<String, String> params = new HashMap<>();
        params.put("a", "true");
        params.put("b", "yes");
        params.put("c", "1");
        assertTrue(JsonUtils.extractBooleanArgument(params, "a", false));
        assertTrue(JsonUtils.extractBooleanArgument(params, "b", false));
        assertTrue(JsonUtils.extractBooleanArgument(params, "c", false));
    }

    @Test
    public void booleanArgumentRecognizesFalseSpellings()
    {
        Map<String, String> params = new HashMap<>();
        params.put("a", "false");
        params.put("b", "no");
        params.put("c", "0");
        assertFalse(JsonUtils.extractBooleanArgument(params, "a", true));
        assertFalse(JsonUtils.extractBooleanArgument(params, "b", true));
        assertFalse(JsonUtils.extractBooleanArgument(params, "c", true));
    }

    @Test
    public void booleanArgumentFallsBackToDefaultForMissingOrBlank()
    {
        assertTrue(JsonUtils.extractBooleanArgument(new HashMap<>(), "missing", true));
        assertFalse(JsonUtils.extractBooleanArgument(new HashMap<>(), "missing", false));
        assertTrue(JsonUtils.extractBooleanArgument(null, "flag", true));
        Map<String, String> params = new HashMap<>();
        params.put("empty", ""); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("spaces", "   "); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(JsonUtils.extractBooleanArgument(params, "empty", true)); //$NON-NLS-1$
        assertFalse(JsonUtils.extractBooleanArgument(params, "spaces", false)); //$NON-NLS-1$
    }

    /**
     * Every spelling that read as a value before still reads as the same value, in any case and
     * with surrounding spaces. The refusal is for what could not be read, and nothing else.
     */
    @Test
    public void booleanArgumentAcceptsEverySpellingInAnyCaseAndWithSpaces()
    {
        Map<String, String> params = new HashMap<>();
        for (String truth : new String[] {"true", "TRUE", "True", " tRuE ", "1", " 1 ", "yes", "YeS", " YES "}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
        {
            params.put("flag", truth); //$NON-NLS-1$
            assertTrue("expected true for '" + truth + "'", //$NON-NLS-1$ //$NON-NLS-2$
                JsonUtils.extractBooleanArgument(params, "flag", false)); //$NON-NLS-1$
            assertEquals("expected true for '" + truth + "'", Boolean.TRUE, //$NON-NLS-1$ //$NON-NLS-2$
                JsonUtils.extractBooleanArgumentNullable(params, "flag")); //$NON-NLS-1$
        }
        for (String lie : new String[] {"false", "FALSE", "False", " fAlSe ", "0", " 0 ", "no", "No", " NO "}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
        {
            params.put("flag", lie); //$NON-NLS-1$
            assertFalse("expected false for '" + lie + "'", //$NON-NLS-1$ //$NON-NLS-2$
                JsonUtils.extractBooleanArgument(params, "flag", true)); //$NON-NLS-1$
            assertEquals("expected false for '" + lie + "'", Boolean.FALSE, //$NON-NLS-1$ //$NON-NLS-2$
                JsonUtils.extractBooleanArgumentNullable(params, "flag")); //$NON-NLS-1$
        }
    }

    /**
     * A supplied value that is none of the accepted boolean spellings is refused, naming the
     * argument, the value as supplied and the form the argument takes.
     */
    @Test
    public void booleanArgumentRefusesUnrecognizedSuppliedValues()
    {
        Map<String, String> params = new HashMap<>();
        for (String unusable : new String[] {"maybe", "2", "on"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            params.put("flag", unusable); //$NON-NLS-1$

            ArgumentValueRefusedException refused =
                refused(() -> JsonUtils.extractBooleanArgument(params, "flag", true)); //$NON-NLS-1$

            assertTrue(refused.getMessage(), refused.getMessage().contains("'flag'")); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().contains("'" + unusable + "'")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(refused.getMessage(), refused.getMessage().contains("Nothing was executed")); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:")); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().contains("true")); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().contains("false")); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().contains("yes")); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().contains("no")); //$NON-NLS-1$
            assertEquals(unusable, refused.suppliedValue());
        }
    }

    /**
     * The nullable reader refuses the same unusable value, and absent or blank still reads as
     * "not supplied" rather than as a refusal.
     */
    @Test
    public void nullableBooleanRefusesUnrecognizedValueAndKeepsAbsentDistinctFromFalse()
    {
        Map<String, String> params = new HashMap<>();
        params.put("on", "TRUE"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("off", "No"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("empty", ""); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("spaces", "   "); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Boolean.TRUE, JsonUtils.extractBooleanArgumentNullable(params, "on")); //$NON-NLS-1$
        assertEquals(Boolean.FALSE, JsonUtils.extractBooleanArgumentNullable(params, "off")); //$NON-NLS-1$
        assertNull(JsonUtils.extractBooleanArgumentNullable(params, "empty")); //$NON-NLS-1$
        assertNull(JsonUtils.extractBooleanArgumentNullable(params, "spaces")); //$NON-NLS-1$
        assertNull(JsonUtils.extractBooleanArgumentNullable(null, "flag")); //$NON-NLS-1$
        assertNull(JsonUtils.extractBooleanArgumentNullable(new HashMap<>(), "flag")); //$NON-NLS-1$

        params.put("flag", "maybe"); //$NON-NLS-1$ //$NON-NLS-2$
        ArgumentValueRefusedException refused =
            refused(() -> JsonUtils.extractBooleanArgumentNullable(params, "flag")); //$NON-NLS-1$
        assertTrue(refused.getMessage(), refused.getMessage().contains("'flag'")); //$NON-NLS-1$
        assertTrue(refused.getMessage(), refused.getMessage().contains("'maybe'")); //$NON-NLS-1$
        assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:")); //$NON-NLS-1$
    }

    /**
     * The schema-driven pass used before background work refuses only arguments the tool declares
     * as boolean; values of other argument types are left to the tool's own reader.
     */
    @Test
    public void declaredBooleanArgumentsAreValidatedWithoutTouchingOtherTypes()
    {
        String schema = "{\"type\":\"object\",\"properties\":{" //$NON-NLS-1$
            + "\"flag\":{\"type\":\"boolean\"}," //$NON-NLS-1$
            + "\"label\":{\"type\":\"string\"}," //$NON-NLS-1$
            + "\"count\":{\"type\":\"integer\"}}}"; //$NON-NLS-1$
        Map<String, String> params = new HashMap<>();
        params.put("flag", "maybe"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("label", "maybe"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("count", "not a number"); //$NON-NLS-1$ //$NON-NLS-2$

        ArgumentValueRefusedException refused =
            refused(() -> JsonUtils.validateDeclaredBooleanArguments(schema, params));

        assertTrue(refused.getMessage(), refused.getMessage().contains("'flag'")); //$NON-NLS-1$
        assertTrue(refused.getMessage(), refused.getMessage().contains("'maybe'")); //$NON-NLS-1$
        assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed form:")); //$NON-NLS-1$

        Map<String, String> valid = new HashMap<>();
        valid.put("flag", " YES "); //$NON-NLS-1$ //$NON-NLS-2$
        valid.put("label", "anything"); //$NON-NLS-1$ //$NON-NLS-2$
        valid.put("count", "not a number"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonUtils.validateDeclaredBooleanArguments(schema, valid);

        Map<String, String> blank = new HashMap<>();
        blank.put("flag", "   "); //$NON-NLS-1$ //$NON-NLS-2$
        JsonUtils.validateDeclaredBooleanArguments(schema, blank);
    }

    /**
     * The declared-boolean pass judges only a plain top-level boolean property. Union types,
     * nested properties, unreadable or non-object schemas and malformed declarations are skipped
     * rather than turned into false refusals.
     */
    @Test
    public void declaredBooleanValidationSkipsShapesItCannotJudge()
    {
        String[] skipped = {
            "{\"type\":\"object\",\"properties\":{\"flag\":{\"type\":[\"boolean\",\"string\"]}}}", //$NON-NLS-1$
            "{\"type\":\"object\",\"properties\":{\"group\":{\"type\":\"object\"," //$NON-NLS-1$
                + "\"properties\":{\"inner\":{\"type\":\"boolean\"}}}}}", //$NON-NLS-1$
            "{\"type\":\"object\"}", //$NON-NLS-1$
            "{\"type\":\"object\",\"properties\":{\"flag\":\"boolean\"}}", //$NON-NLS-1$
            "{\"type\":\"object\",\"properties\":{\"flag\":{\"description\":\"no type\"}}}", //$NON-NLS-1$
            "not json", //$NON-NLS-1$
            "[]"}; //$NON-NLS-1$
        Map<String, String> params = new HashMap<>();
        params.put("flag", "maybe"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("inner", "maybe"); //$NON-NLS-1$ //$NON-NLS-2$
        for (String schema : skipped)
        {
            JsonUtils.validateDeclaredBooleanArguments(schema, params);
        }
        JsonUtils.validateDeclaredBooleanArguments(null, params);
        JsonUtils.validateDeclaredBooleanArguments(skipped[0], null);
        JsonUtils.validateDeclaredBooleanArguments(skipped[0], new HashMap<>());
    }

    // ---- int argument ----

    @Test
    public void intArgumentAcceptsAWholeNumber()
    {
        Map<String, String> params = new HashMap<>();
        params.put("limit", "100");
        assertEquals(100, JsonUtils.extractIntArgument(params, "limit", 0));
    }

    @Test
    public void intArgumentAcceptsTheTrailingZeroFormClientsProduce()
    {
        Map<String, String> params = new HashMap<>();
        params.put("limit", "100.0");
        assertEquals(100, JsonUtils.extractIntArgument(params, "limit", 0));
    }

    /**
     * Every spelling that read as a value before still reads as the same value. The refusal is for
     * what could not be read, and nothing else: a padded number, an exponent and a signed number all
     * go through the same {@code double} door they always did.
     */
    @Test
    public void intArgumentAcceptsEveryWholeSpellingItAcceptedBefore()
    {
        Map<String, String> params = new HashMap<>();
        params.put("plain", "100"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("padded", " 100 "); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("exponent", "1e2"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("signed", "+100"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("negative", "-100"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(100, JsonUtils.extractIntArgument(params, "plain", 0)); //$NON-NLS-1$
        assertEquals(100, JsonUtils.extractIntArgument(params, "padded", 0)); //$NON-NLS-1$
        assertEquals(100, JsonUtils.extractIntArgument(params, "exponent", 0)); //$NON-NLS-1$
        assertEquals(100, JsonUtils.extractIntArgument(params, "signed", 0)); //$NON-NLS-1$
        assertEquals(-100, JsonUtils.extractIntArgument(params, "negative", 0)); //$NON-NLS-1$
    }

    /**
     * A fractional value is refused rather than read as the default. Reading the default told the
     * caller its own limit had been applied when the server had quietly used another one.
     */
    @Test
    public void intArgumentRefusesAFractionalValue()
    {
        Map<String, String> params = new HashMap<>();
        params.put("limit", "2.7"); //$NON-NLS-1$ //$NON-NLS-2$

        ArgumentValueRefusedException refused =
            refused(() -> JsonUtils.extractIntArgument(params, "limit", 7)); //$NON-NLS-1$

        assertTrue(refused.getMessage(), refused.getMessage().contains("'limit'")); //$NON-NLS-1$
        assertTrue(refused.getMessage(), refused.getMessage().contains("'2.7'")); //$NON-NLS-1$
        assertTrue(refused.getMessage(), refused.getMessage().contains("Nothing was executed")); //$NON-NLS-1$
        assertEquals("2.7", refused.suppliedValue()); //$NON-NLS-1$
    }

    @Test
    public void intArgumentRefusesAValueOutsideItsRange()
    {
        Map<String, String> params = new HashMap<>();
        params.put("above", "99999999999"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("below", "-99999999999"); //$NON-NLS-1$ //$NON-NLS-2$

        ArgumentValueRefusedException above =
            refused(() -> JsonUtils.extractIntArgument(params, "above", 7)); //$NON-NLS-1$
        ArgumentValueRefusedException below =
            refused(() -> JsonUtils.extractIntArgument(params, "below", 7)); //$NON-NLS-1$

        assertTrue(above.getMessage(), above.getMessage().contains("'99999999999'")); //$NON-NLS-1$
        assertTrue(above.getMessage(), above.getMessage().contains("-2147483648 to 2147483647")); //$NON-NLS-1$
        assertTrue(below.getMessage(), below.getMessage().contains("'-99999999999'")); //$NON-NLS-1$
    }

    @Test
    public void intArgumentRefusesANonNumericValue()
    {
        Map<String, String> params = new HashMap<>();
        params.put("limit", "abc"); //$NON-NLS-1$ //$NON-NLS-2$

        ArgumentValueRefusedException refused =
            refused(() -> JsonUtils.extractIntArgument(params, "limit", 7)); //$NON-NLS-1$

        assertTrue(refused.getMessage(), refused.getMessage().contains("'limit'")); //$NON-NLS-1$
        assertTrue(refused.getMessage(), refused.getMessage().contains("'abc'")); //$NON-NLS-1$
        assertEquals("is not a number", refused.reason()); //$NON-NLS-1$
    }

    /**
     * Absent and blank are not invalid. An optional field a client left alone arrives as an empty
     * string, and the argument it did not send is missing from the map, so both answer the default
     * exactly as before.
     */
    @Test
    public void anAbsentOrBlankIntArgumentStillAnswersTheDefault()
    {
        assertEquals(7, JsonUtils.extractIntArgument(new HashMap<>(), "limit", 7)); //$NON-NLS-1$
        Map<String, String> params = new HashMap<>();
        params.put("blank", ""); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("spaces", "   "); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(7, JsonUtils.extractIntArgument(params, "blank", 7)); //$NON-NLS-1$
        assertEquals(7, JsonUtils.extractIntArgument(params, "spaces", 7)); //$NON-NLS-1$
        assertEquals(7, JsonUtils.extractIntArgument(null, "limit", 7)); //$NON-NLS-1$
    }

    @Test
    public void integerArgumentDistinguishesSuppliedZeroFromAbsent()
    {
        Map<String, String> params = new HashMap<>();
        params.put("zero", "0");
        assertEquals(Integer.valueOf(0), JsonUtils.extractIntegerArgument(params, "zero"));
        assertNull(JsonUtils.extractIntegerArgument(params, "missing"));
        assertNull(JsonUtils.extractIntegerArgument(null, "zero"));
    }

    /**
     * The nullable reader takes the same spellings as the defaulting one: it is the implementation
     * behind {@code extractIntArgument}, and a form accepted by one must not be refused by the
     * other.
     */
    @Test
    public void integerArgumentAcceptsTheFormsTheIntReaderAccepts()
    {
        Map<String, String> params = new HashMap<>();
        params.put("trailingZero", "100.0"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("exponent", "1e2"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("padded", " 100 "); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Integer.valueOf(100), JsonUtils.extractIntegerArgument(params, "trailingZero")); //$NON-NLS-1$
        assertEquals(Integer.valueOf(100), JsonUtils.extractIntegerArgument(params, "exponent")); //$NON-NLS-1$
        assertEquals(Integer.valueOf(100), JsonUtils.extractIntegerArgument(params, "padded")); //$NON-NLS-1$
    }

    @Test
    public void integerArgumentRefusesASuppliedValueItCannotUse()
    {
        Map<String, String> params = new HashMap<>();
        params.put("frac", "1.5"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("word", "abc"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("huge", "99999999999"); //$NON-NLS-1$ //$NON-NLS-2$

        ArgumentValueRefusedException fractional =
            refused(() -> JsonUtils.extractIntegerArgument(params, "frac")); //$NON-NLS-1$
        ArgumentValueRefusedException textual =
            refused(() -> JsonUtils.extractIntegerArgument(params, "word")); //$NON-NLS-1$
        ArgumentValueRefusedException huge =
            refused(() -> JsonUtils.extractIntegerArgument(params, "huge")); //$NON-NLS-1$

        assertTrue(fractional.getMessage(), fractional.getMessage().contains("'1.5'")); //$NON-NLS-1$
        assertTrue(textual.getMessage(), textual.getMessage().contains("'abc'")); //$NON-NLS-1$
        assertTrue(huge.getMessage(), huge.getMessage().contains("'99999999999'")); //$NON-NLS-1$
    }

    // ---- long argument ----

    @Test
    public void longArgumentAcceptsLargeWholeNumbers()
    {
        // 2^53 is the largest whole number a double can represent exactly; the extractor
        // routes through double, so anything above this loses precision. Assert the largest
        // value that still round-trips, proving large whole numbers are accepted.
        Map<String, String> params = new HashMap<>();
        params.put("offset", "9007199254740992");
        assertEquals(9007199254740992L, JsonUtils.extractLongArgument(params, "offset", 0L));
    }

    @Test
    public void longArgumentAcceptsTheTrailingZeroFormAsBefore()
    {
        Map<String, String> params = new HashMap<>();
        params.put("offset", "10.0"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(10L, JsonUtils.extractLongArgument(params, "offset", -1L)); //$NON-NLS-1$
    }

    @Test
    public void longArgumentRefusesAFractionalValue()
    {
        Map<String, String> params = new HashMap<>();
        params.put("offset", "3.14"); //$NON-NLS-1$ //$NON-NLS-2$

        ArgumentValueRefusedException refused =
            refused(() -> JsonUtils.extractLongArgument(params, "offset", -1L)); //$NON-NLS-1$

        assertTrue(refused.getMessage(), refused.getMessage().contains("'offset'")); //$NON-NLS-1$
        assertTrue(refused.getMessage(), refused.getMessage().contains("'3.14'")); //$NON-NLS-1$
        assertEquals("is not a whole number", refused.reason()); //$NON-NLS-1$
    }

    @Test
    public void longArgumentRefusesANonNumericValue()
    {
        Map<String, String> params = new HashMap<>();
        params.put("offset", "soon"); //$NON-NLS-1$ //$NON-NLS-2$

        ArgumentValueRefusedException refused =
            refused(() -> JsonUtils.extractLongArgument(params, "offset", -1L)); //$NON-NLS-1$

        assertTrue(refused.getMessage(), refused.getMessage().contains("'soon'")); //$NON-NLS-1$
    }

    @Test
    public void longArgumentRefusesAValueOutsideItsRange()
    {
        Map<String, String> params = new HashMap<>();
        params.put("offset", "99999999999999999999"); //$NON-NLS-1$ //$NON-NLS-2$

        ArgumentValueRefusedException refused =
            refused(() -> JsonUtils.extractLongArgument(params, "offset", -1L)); //$NON-NLS-1$

        assertTrue(refused.getMessage(), refused.getMessage().contains("'99999999999999999999'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("is outside the range this argument accepts", refused.reason()); //$NON-NLS-1$
    }

    @Test
    public void anAbsentLongArgumentStillAnswersTheDefault()
    {
        assertEquals(-1L, JsonUtils.extractLongArgument(new HashMap<>(), "offset", -1L)); //$NON-NLS-1$
        Map<String, String> params = new HashMap<>();
        params.put("blank", ""); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(-1L, JsonUtils.extractLongArgument(params, "blank", -1L)); //$NON-NLS-1$
        assertEquals(-1L, JsonUtils.extractLongArgument(null, "offset", -1L)); //$NON-NLS-1$
    }

    // ---- array argument ----

    @Test
    public void arrayArgumentReadsAJsonArrayLiteral()
    {
        Map<String, String> params = new HashMap<>();
        params.put("targets", "[\"Catalog.A\",\"Document.B\"]");
        List<String> values = JsonUtils.extractArrayArgument(params, "targets");

        assertEquals(2, values.size());
        assertEquals("Catalog.A", values.get(0));
        assertEquals("Document.B", values.get(1));
    }

    @Test
    public void arrayArgumentReadsACommaSeparatedList()
    {
        Map<String, String> params = new HashMap<>();
        params.put("targets", " Catalog.A , Document.B ,, ");
        List<String> values = JsonUtils.extractArrayArgument(params, "targets");

        assertEquals(2, values.size());
        assertEquals("Catalog.A", values.get(0));
        assertEquals("Document.B", values.get(1));
    }

    @Test
    public void arrayArgumentIsNullForAbsentEmptyOrBlankValues()
    {
        assertNull(JsonUtils.extractArrayArgument(null, "targets"));
        assertNull(JsonUtils.extractArrayArgument(new HashMap<>(), "missing"));
        Map<String, String> params = new HashMap<>();
        params.put("blank", "");
        params.put("spaces", "   ");
        assertNull(JsonUtils.extractArrayArgument(params, "blank"));
        assertNull(JsonUtils.extractArrayArgument(params, "spaces"));
    }

    @Test
    public void arrayArgumentSkipsNonPrimitiveEntriesOfAJsonArray()
    {
        Map<String, String> params = new HashMap<>();
        params.put("targets", "[\"keep\",{\"drop\":true},[1]]");
        List<String> values = JsonUtils.extractArrayArgument(params, "targets");
        assertEquals(1, values.size());
        assertEquals("keep", values.get(0));
    }

    /**
     * Runs one extraction and hands back the refusal it threw.
     * <p>
     * Written out rather than declared on the test, because the assertions that call it are about
     * the refusal text as much as about the fact that one was thrown: a default that was answered
     * instead must fail here, not pass silently.
     * </p>
     *
     * @param extraction the extraction that must refuse
     * @return the refusal
     */
    private static ArgumentValueRefusedException refused(Runnable extraction)
    {
        try
        {
            extraction.run();
        }
        catch (ArgumentValueRefusedException refused)
        {
            return refused;
        }
        fail("the extraction answered a value instead of refusing one"); //$NON-NLS-1$
        return null;
    }

    // ---- operation token normalization ----

    @Test
    public void camelCaseTokenIsRewrittenInSnakeCase()
    {
        // A single uppercase boundary is the documented mechanism...
        assertEquals("text_search", JsonUtils.normalizeOperationToken("textSearch"));
        // ...and consecutive capitals each get their own underscore (the SUT splits per
        // uppercase letter rather than grouping an acronym into one word).
        assertEquals("add_u_r_l_template", JsonUtils.normalizeOperationToken("addURLTemplate"));
    }

    @Test
    public void snakeCaseTokenPassesThroughUnchanged()
    {
        assertEquals("already_snake", JsonUtils.normalizeOperationToken("already_snake"));
    }

    @Test
    public void blankOrNullTokenHandling()
    {
        assertNull(JsonUtils.normalizeOperationToken(null));
        assertEquals("", JsonUtils.normalizeOperationToken(""));
        assertEquals("", JsonUtils.normalizeOperationToken("   "));
    }

    // ---- envelope builders ----

    @Test
    public void jsonRpcErrorEnvelopeCarriesVersionCodeAndMessage()
    {
        String document = JsonUtils.buildJsonRpcError(-32600, "Bad request", Integer.valueOf(1));

        assertTrue(document.contains("\"jsonrpc\":\"2.0\""));
        assertTrue(document.contains("\"code\":-32600"));
        assertTrue(document.contains("\"message\":\"Bad request\""));
        assertTrue(document.contains("\"id\":1"));
    }

    @Test
    public void jsonRpcErrorEnvelopeSubstitutesForMissingMessage()
    {
        String document = JsonUtils.buildJsonRpcError(-32603, null, 1);
        assertTrue(document.contains("\"message\":\"Unknown error\""));
    }

    @Test
    public void jsonRpcErrorEnvelopeEchoesStringIds()
    {
        String document = JsonUtils.buildJsonRpcError(-32600, "x", "req-9");
        assertTrue(document.contains("\"id\":\"req-9\""));
    }

    @Test
    public void jsonRpcErrorEnvelopeOmitsIdWhenNoneIsSupplied()
    {
        String document = JsonUtils.buildJsonRpcError(-32600, "x", null);
        assertFalse(document.contains("\"id\""));
    }

    @Test
    public void simpleErrorWrapsTheReason()
    {
        assertTrue(JsonUtils.buildSimpleError("denied").contains("\"error\":\"denied\""));
        assertTrue(JsonUtils.buildSimpleError(null).contains("\"error\":\"Unknown error\""));
    }

    @Test
    public void serverInfoPayloadExposesNameVersionAndRunningStatus()
    {
        String document = JsonUtils.buildServerInfo("srv", "3.1", "2026.1", "2025-11-25",
            java.util.Arrays.asList("2026-07-28", "2025-11-25"));

        assertTrue(document.contains("\"name\":\"srv\""));
        assertTrue(document.contains("\"version\":\"3.1\""));
        assertTrue(document.contains("\"edt_version\":\"2026.1\""));
        assertTrue(document.contains("\"protocol_version\":\"2025-11-25\""));
        assertTrue(document.contains("\"status\":\"running\""));
    }

    /**
     * The scalar named one revision while five were served, and a client picking from it would
     * never reach the current one. Both members are published: the scalar is what a handshake
     * settles on, the list is what the server actually serves.
     */
    @Test
    public void serverInfoNamesEveryRevisionItServes()
    {
        String document = JsonUtils.buildServerInfo("srv", "3.1", "2026.1",
            McpServerMeta.PROTOCOL_VERSION, McpServerMeta.SUPPORTED_PROTOCOL_VERSIONS);

        for (String revision : McpServerMeta.SUPPORTED_PROTOCOL_VERSIONS)
        {
            assertTrue("every served revision must be named: " + revision + " in " + document,
                document.contains('"' + revision + '"'));
        }
        assertTrue("the current revision is the one a reader would otherwise miss",
            document.contains('"' + McpServerMeta.MODERN_PROTOCOL_VERSION + '"'));
    }

    /** No list is better than an empty one, which would read as "it serves no revision at all". */
    @Test
    public void anAbsentListIsLeftOutRatherThanPublishedEmpty()
    {
        assertFalse(JsonUtils.buildServerInfo("srv", "3.1", "2026.1", "2025-11-25", null)
            .contains("protocol_versions"));
        assertFalse(JsonUtils
            .buildServerInfo("srv", "3.1", "2026.1", "2025-11-25", java.util.Collections.emptyList())
            .contains("protocol_versions"));
    }

    @Test
    public void healthPayloadReportsOkAndTheEdtRevision()
    {
        String document = JsonUtils.buildHealthResponse("2026.1");
        assertTrue(document.contains("\"status\":\"ok\""));
        assertTrue(document.contains("\"edt_version\":\"2026.1\""));
    }
}
