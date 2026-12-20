/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * Two families of helpers that happen to be needed by the same callers.
 * <p>
 * <b>Envelope builders</b> ({@code build*}) produce the small JSON documents the HTTP layer sends
 * outside the tool-call path: JSON-RPC error envelopes, the server-info payload and the health
 * payload.
 * </p>
 * <p>
 * <b>Argument extractors</b> ({@code extract*}) read a tool's parameters. Tools are handed a
 * {@code Map<String, String>}, never typed JSON, so every value arrives as text: a JSON
 * {@code true} as {@code "true"}, a JSON {@code 10} as {@code "10"}, a nested object as its compact
 * JSON form, and an explicit JSON {@code null} not at all - the key is simply missing. The extractors
 * below absorb that; parsing a numeric argument by hand is a bug waiting to happen. They parse
 * through {@code double}, which is also why they still accept the {@code "10.0"} that builds before
 * the {@link GsonHolder} number policy produced.
 * </p>
 * <p>
 * <b>Absent is not invalid.</b> The numeric and boolean extractors answer the caller's default only
 * when the argument was not supplied - or was supplied blank, which is how an optional field a
 * client left alone arrives. A value that was supplied and cannot be used - not a number, not
 * whole, outside the type's range, or not one of the accepted boolean spellings - is refused with
 * {@link ArgumentValueRefusedException} instead of being collapsed into the default. Collapsing
 * told a caller its value had been applied when the default had; the typed exception lets one
 * place, {@code McpRequestRouter}, turn the refusal into the call's error answer, while every tool
 * keeps reading its arguments exactly as it did.
 * </p>
 */
public final class JsonUtils
{
    private static final String KEY_JSONRPC = "jsonrpc"; //$NON-NLS-1$

    private static final String KEY_ERROR = "error"; //$NON-NLS-1$

    private static final String KEY_ID = "id"; //$NON-NLS-1$

    private static final String KEY_CODE = "code"; //$NON-NLS-1$

    private static final String KEY_MESSAGE = "message"; //$NON-NLS-1$

    private static final String KEY_NAME = "name"; //$NON-NLS-1$

    private static final String KEY_VERSION = "version"; //$NON-NLS-1$

    private static final String KEY_EDT_VERSION = "edt_version"; //$NON-NLS-1$

    private static final String KEY_PROTOCOL_VERSION = "protocol_version"; //$NON-NLS-1$

    private static final String KEY_PROTOCOL_VERSIONS = "protocol_versions"; //$NON-NLS-1$

    private static final String KEY_STATUS = "status"; //$NON-NLS-1$

    private static final String STATUS_RUNNING = "running"; //$NON-NLS-1$

    private static final String STATUS_OK = "ok"; //$NON-NLS-1$

    private static final String UNKNOWN_ERROR = "Unknown error"; //$NON-NLS-1$

    private static final String JSON_ARRAY_PREFIX = "["; //$NON-NLS-1$

    private static final String LIST_SEPARATOR = ","; //$NON-NLS-1$

    private static final char UNDERSCORE = '_';

    /** What is wrong with a supplied number, as the clause that follows "which". */
    private static final String NOT_A_NUMBER = "is not a number"; //$NON-NLS-1$

    /** A supplied number whose value is not whole, or is one of the non-finite spellings. */
    private static final String NOT_WHOLE = "is not a whole number"; //$NON-NLS-1$

    /** A whole supplied number the type cannot hold. */
    private static final String OUT_OF_RANGE = "is outside the range this argument accepts"; //$NON-NLS-1$

    /** What an int argument accepts, for the refusal message. */
    private static final String INT_FORM =
        "a whole number from -2147483648 to 2147483647, written as digits, such as 100 or 100.0"; //$NON-NLS-1$

    /** What a long argument accepts, for the refusal message. */
    private static final String LONG_FORM =
        "a whole number from -9223372036854775808 to 9223372036854775807, written as digits, such as 100 or 100.0"; //$NON-NLS-1$

    /** What is wrong with a supplied boolean, as the clause that follows "which". */
    private static final String NOT_A_BOOLEAN = "is not a boolean"; //$NON-NLS-1$

    /** What a boolean argument accepts, for the refusal message. */
    private static final String BOOLEAN_FORM =
        "true, false, 1, 0, yes or no (case-insensitive; surrounding spaces ignored)"; //$NON-NLS-1$

    private JsonUtils()
    {
        // static access only
    }

    /**
     * Builds a stand-alone JSON-RPC error envelope for the HTTP layer.
     * <p>
     * A <code>null</code> request id leaves the {@code id} member out of the document entirely,
     * which is what today's clients receive for 401/403/500/503 answers.
     * </p>
     *
     * @param code one of the {@code McpServerMeta.ERROR_*} codes
     * @param message the human-readable reason; <code>null</code> becomes {@code Unknown error}
     * @param requestId the id to echo: a {@link String} or a {@link Number}; anything else,
     *            including <code>null</code>, omits the member
     * @return the JSON document
     */
    public static String buildJsonRpcError(int code, String message, Object requestId)
    {
        JsonObject error = new JsonObject();
        error.addProperty(KEY_CODE, Integer.valueOf(code));
        error.addProperty(KEY_MESSAGE, message != null ? message : UNKNOWN_ERROR);

        JsonObject envelope = new JsonObject();
        envelope.addProperty(KEY_JSONRPC, McpServerMeta.JSONRPC_VERSION);
        envelope.add(KEY_ERROR, error);
        if (requestId instanceof String)
        {
            envelope.addProperty(KEY_ID, (String)requestId);
        }
        else if (requestId instanceof Number)
        {
            envelope.addProperty(KEY_ID, (Number)requestId);
        }
        return GsonHolder.toJson(envelope);
    }

    /**
     * Builds the bare error payload used for HTTP-level failures that are not JSON-RPC at all.
     *
     * @param message the reason; <code>null</code> becomes {@code Unknown error}
     * @return a document of the shape <code>{"error":"..."}</code>
     */
    public static String buildSimpleError(String message)
    {
        JsonObject payload = new JsonObject();
        payload.addProperty(KEY_ERROR, message != null ? message : UNKNOWN_ERROR);
        return GsonHolder.toJson(payload);
    }

    /**
     * Builds the diagnostic payload served by a plain {@code GET /mcp}.
     * <p>
     * The keys are snake_case, unlike the MCP messages themselves. External health scripts read
     * them; leave them alone.
     * </p>
     *
     * @param name the server name
     * @param version the plugin version
     * @param edtVersion the version of the hosting EDT
     * @param protocolVersion the revision an {@code initialize} handshake settles on by default
     * @param protocolVersions every revision this server serves; <code>null</code> or empty leaves
     *            the list out rather than publishing an empty one
     * @return the JSON document
     */
    public static String buildServerInfo(String name, String version, String edtVersion,
        String protocolVersion, java.util.Collection<String> protocolVersions)
    {
        JsonObject payload = new JsonObject();
        payload.addProperty(KEY_NAME, name);
        payload.addProperty(KEY_VERSION, version);
        payload.addProperty(KEY_EDT_VERSION, edtVersion);
        payload.addProperty(KEY_PROTOCOL_VERSION, protocolVersion);
        // One revision was named here while five were served, which reads as "this is all it
        // speaks" - the single most misleading line in the whole endpoint, because a client
        // choosing a revision from it would never pick the current one. The scalar stays: it is
        // what a handshake settles on by default, and something out there reads it.
        if (protocolVersions != null && !protocolVersions.isEmpty())
        {
            JsonArray revisions = new JsonArray();
            for (String revision : protocolVersions)
            {
                revisions.add(revision);
            }
            payload.add(KEY_PROTOCOL_VERSIONS, revisions);
        }
        payload.addProperty(KEY_STATUS, STATUS_RUNNING);
        return GsonHolder.toJson(payload);
    }

    /**
     * Builds the minimal health payload - status plus EDT version. The live {@code GET /health} endpoint
     * builds its own, richer body (with server metrics) in {@code McpHttpEndpoint}; this helper remains
     * for tests and any caller that wants just the base fields.
     *
     * @param edtVersion the version of the hosting EDT
     * @return the JSON document
     */
    public static String buildHealthResponse(String edtVersion)
    {
        JsonObject payload = new JsonObject();
        payload.addProperty(KEY_STATUS, STATUS_OK);
        payload.addProperty(KEY_EDT_VERSION, edtVersion);
        return GsonHolder.toJson(payload);
    }

    /**
     * Reads a string argument verbatim: no trimming, no coercion of the empty string.
     *
     * @param params the tool parameters; may be <code>null</code>
     * @param argumentName the argument name; may be <code>null</code>
     * @return the value, or <code>null</code> when it was not supplied
     */
    public static String extractStringArgument(Map<String, String> params, String argumentName)
    {
        if (params == null || argumentName == null)
        {
            return null;
        }
        return params.get(argumentName);
    }

    /**
     * Reads an argument that carries a JSON object of name to scalar value.
     * <p>
     * A tool is handed text, so a nested object arrives as its compact JSON form and has to be
     * parsed back. Only primitive members are taken, each in its string form: a nested object or
     * array under a property name has no meaning for the callers of this - they set one value per
     * property - and taking it would hand the setter a string of JSON.
     * </p>
     * <p>
     * Insertion order is kept, so a refusal names the properties in the order the caller wrote
     * them rather than in whatever order a hash landed on.
     * </p>
     *
     * @param params the tool parameters; may be <code>null</code>
     * @param argumentName the argument name
     * @return the members in the order given, or an empty map when the argument is missing, empty,
     *         not an object, or carries no primitive member
     */
    public static Map<String, String> extractObjectArgument(Map<String, String> params,
        String argumentName)
    {
        String raw = extractStringArgument(params, argumentName);
        if (raw == null || raw.trim().isEmpty())
        {
            return new java.util.LinkedHashMap<>();
        }
        Map<String, String> members = new java.util.LinkedHashMap<>();
        try
        {
            JsonElement parsed = JsonParser.parseString(raw.trim());
            if (!parsed.isJsonObject())
            {
                return members;
            }
            for (Map.Entry<String, JsonElement> member : parsed.getAsJsonObject().entrySet())
            {
                if (member.getValue().isJsonPrimitive())
                {
                    members.put(member.getKey(), member.getValue().getAsString());
                }
            }
        }
        catch (RuntimeException notJson)
        {
            // A value that does not parse carries nothing this can use. The caller reports the
            // argument as unusable; guessing at a shape here would invent members nobody wrote.
            return new java.util.LinkedHashMap<>();
        }
        return members;
    }

    /**
     * Says why an object argument cannot be used, when one was supplied at all.
     * <p>
     * {@link #extractObjectArgument} is forgiving on purpose: text that is not an object reads as
     * no members, which is right for a caller that wants to look and move on. It is wrong for a
     * caller that promises all of the request or none of it - there, "nothing came back" and
     * "nothing was asked" have to be told apart, or a malformed object silently becomes an object
     * nobody asked for. Ask this first, and refuse before doing any work.
     * </p>
     *
     * @param params the tool parameters; may be <code>null</code>
     * @param argumentName the argument name
     * @return the reason, or <code>null</code> when the argument is absent or fully usable
     */
    public static String objectArgumentProblem(Map<String, String> params, String argumentName)
    {
        String raw = extractStringArgument(params, argumentName);
        if (raw == null || raw.trim().isEmpty())
        {
            return null;
        }
        JsonElement parsed;
        try
        {
            parsed = JsonParser.parseString(raw.trim());
        }
        catch (RuntimeException notJson)
        {
            return "'" + argumentName + "' is not JSON: " + notJson.getMessage(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!parsed.isJsonObject())
        {
            return "'" + argumentName + "' has to be a JSON object of name to value, and this is " //$NON-NLS-1$ //$NON-NLS-2$
                + (parsed.isJsonArray() ? "an array." : "not one."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        List<String> unusable = new ArrayList<>();
        for (Map.Entry<String, JsonElement> member : parsed.getAsJsonObject().entrySet())
        {
            if (!member.getValue().isJsonPrimitive())
            {
                unusable.add(member.getKey());
            }
        }
        if (!unusable.isEmpty())
        {
            return "'" + argumentName + "' carries a value that is not a single value for: " //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", unusable) //$NON-NLS-1$
                + ". Each name takes one value - text, a number or true/false."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Reads a list argument, accepting either spelling clients use: a JSON array
     * (<code>["a","b"]</code>) or a comma-separated string (<code>a, b</code>).
     * <p>
     * Inside a JSON array only primitive elements are taken, each in its string form; objects and
     * nested arrays are skipped. A value that opens like an array but does not parse falls back to
     * comma splitting. Comma splitting trims the parts and drops the empty ones.
     * </p>
     *
     * @param params the tool parameters; may be <code>null</code>
     * @param argumentName the argument name
     * @return the elements, or <code>null</code> when the argument is missing, empty or yields
     *         nothing; never an empty list
     */
    public static List<String> extractArrayArgument(Map<String, String> params, String argumentName)
    {
        String raw = extractStringArgument(params, argumentName);
        if (raw == null)
        {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty())
        {
            return null;
        }

        List<String> elements = new ArrayList<>();
        if (value.startsWith(JSON_ARRAY_PREFIX))
        {
            try
            {
                JsonElement parsed = JsonParser.parseString(value);
                if (parsed.isJsonArray())
                {
                    for (JsonElement element : parsed.getAsJsonArray())
                    {
                        if (element.isJsonPrimitive())
                        {
                            elements.add(element.getAsString());
                        }
                    }
                    return elements.isEmpty() ? null : elements;
                }
            }
            catch (JsonParseException e)
            {
                // Not the array it pretended to be - fall through and treat it as a plain list.
            }
        }

        for (String part : value.split(LIST_SEPARATOR))
        {
            String element = part.trim();
            if (!element.isEmpty())
            {
                elements.add(element);
            }
        }
        return elements.isEmpty() ? null : elements;
    }

    /**
     * Reads a boolean argument, answering the default when the argument is absent or blank.
     * <p>
     * A supplied value that is not one of the accepted spellings is refused; see
     * {@link #extractBooleanArgumentNullable(Map, String)}.
     * </p>
     *
     * @param params the tool parameters; may be <code>null</code>
     * @param argumentName the argument name
     * @param defaultValue the value to use when the argument is missing or blank
     * @return the boolean value
     * @throws ArgumentValueRefusedException when a value was supplied and it is not one of the
     *             accepted boolean spellings
     */
    public static boolean extractBooleanArgument(Map<String, String> params, String argumentName,
        boolean defaultValue)
    {
        Boolean value = extractBooleanArgumentNullable(params, argumentName);
        return value != null ? value.booleanValue() : defaultValue;
    }

    /**
     * Reads a boolean argument while keeping "not supplied" distinguishable from "supplied false".
     * <p>
     * Recognized, case-insensitively and after trimming: {@code true} / {@code 1} / {@code yes} and
     * {@code false} / {@code 0} / {@code no}. An absent argument and a blank one both read as
     * <code>null</code>, which is what an optional field a client left alone arrives as. A supplied
     * value that is none of those spellings is refused with {@link ArgumentValueRefusedException}
     * instead of being collapsed into "not supplied": a caller that sent a value must not be told
     * its value was used when the default was.
     * </p>
     *
     * @param params the tool parameters; may be <code>null</code>
     * @param argumentName the argument name
     * @return {@link Boolean#TRUE}, {@link Boolean#FALSE}, or <code>null</code>
     * @throws ArgumentValueRefusedException when a value was supplied and it is not one of the
     *             accepted boolean spellings
     */
    public static Boolean extractBooleanArgumentNullable(Map<String, String> params,
        String argumentName)
    {
        String raw = extractStringArgument(params, argumentName);
        if (raw == null)
        {
            return null;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty())
        {
            return null;
        }
        switch (value)
        {
        case "true": //$NON-NLS-1$
        case "1": //$NON-NLS-1$
        case "yes": //$NON-NLS-1$
            return Boolean.TRUE;
        case "false": //$NON-NLS-1$
        case "0": //$NON-NLS-1$
        case "no": //$NON-NLS-1$
            return Boolean.FALSE;
        default:
            throw new ArgumentValueRefusedException(argumentName, raw, NOT_A_BOOLEAN, BOOLEAN_FORM);
        }
    }

    /**
     * Refuses every supplied argument the given tool schema declares as boolean whose value is
     * neither blank nor one of the accepted boolean spellings.
     * <p>
     * A background tool's whole body runs on a worker thread, so its own argument reading happens
     * after the job has been dispatched and the typed refusal would surface there as a failure of
     * the job rather than as the call's refusal. This pass reads the schema - the one place that
     * says which arguments are booleans - and checks those arguments before dispatch; values of
     * every other type are left to their own reader and are not touched here.
     * </p>
     *
     * @param inputSchema the tool's input schema, as {@code IMcpTool.getInputSchema()} returns it
     * @param params the flattened call arguments; may be <code>null</code>
     * @throws ArgumentValueRefusedException when a supplied boolean-declared argument is not one
     *             of the accepted boolean spellings
     */
    public static void validateDeclaredBooleanArguments(String inputSchema,
        Map<String, String> params)
    {
        if (inputSchema == null || params == null || params.isEmpty())
        {
            return;
        }
        Set<String> booleans = DECLARED_BOOLEAN_ARGUMENTS.get(inputSchema);
        if (booleans == null)
        {
            Set<String> parsed = declaredBooleanArguments(inputSchema);
            Set<String> raced = DECLARED_BOOLEAN_ARGUMENTS.putIfAbsent(inputSchema, parsed);
            booleans = raced != null ? raced : parsed;
        }
        for (String name : booleans)
        {
            if (params.containsKey(name))
            {
                extractBooleanArgumentNullable(params, name);
            }
        }
    }

    /** Boolean argument names per schema text, so the hot preflight parses each schema once. */
    private static final Map<String, Set<String>> DECLARED_BOOLEAN_ARGUMENTS =
        new ConcurrentHashMap<>();

    /**
     * Reads the boolean-declared argument names out of one schema. An unreadable schema yields an
     * empty set: that is the catalogue's problem, not something a call can judge, and the tool's
     * own reader still refuses what it cannot take.
     *
     * @param inputSchema the tool's input schema
     * @return the boolean argument names in declaration order, never <code>null</code>
     */
    private static Set<String> declaredBooleanArguments(String inputSchema)
    {
        JsonElement parsed;
        try
        {
            parsed = JsonParser.parseString(inputSchema);
        }
        catch (RuntimeException unreadable)
        {
            return Collections.emptySet();
        }
        if (!parsed.isJsonObject())
        {
            return Collections.emptySet();
        }
        JsonElement properties = parsed.getAsJsonObject().get("properties"); //$NON-NLS-1$
        if (properties == null || !properties.isJsonObject())
        {
            return Collections.emptySet();
        }
        Set<String> names = new LinkedHashSet<>();
        for (Map.Entry<String, JsonElement> property : properties.getAsJsonObject().entrySet())
        {
            JsonElement declaration = property.getValue();
            if (declaration == null || !declaration.isJsonObject())
            {
                continue;
            }
            JsonElement type = declaration.getAsJsonObject().get("type"); //$NON-NLS-1$
            if (type == null || !type.isJsonPrimitive()
                || !"boolean".equals(type.getAsString())) //$NON-NLS-1$
            {
                continue;
            }
            names.add(property.getKey());
        }
        return Collections.unmodifiableSet(names);
    }

    /**
     * Reads a long argument. Accepts the {@code "10.0"} spelling that numeric arguments arrive in.
     * <p>
     * A value the caller supplied but this type cannot hold is refused; only an absent or blank
     * argument answers the default. See the class comment for why those two are not the same thing.
     * </p>
     *
     * @param params the tool parameters; may be <code>null</code>
     * @param argumentName the argument name
     * @param defaultValue the value to use when the argument is missing or blank
     * @return the long value
     * @throws ArgumentValueRefusedException when a value was supplied and it is not a whole number
     *             this type can hold
     */
    public static long extractLongArgument(Map<String, String> params, String argumentName,
        long defaultValue)
    {
        String raw = extractStringArgument(params, argumentName);
        Double number = parseNumericArgument(raw, argumentName, LONG_FORM);
        if (number == null)
        {
            return defaultValue;
        }
        double value = number.doubleValue();
        if (!isIntegral(value))
        {
            throw new ArgumentValueRefusedException(argumentName, raw, NOT_WHOLE, LONG_FORM);
        }
        if (value < Long.MIN_VALUE || value > Long.MAX_VALUE)
        {
            throw new ArgumentValueRefusedException(argumentName, raw, OUT_OF_RANGE, LONG_FORM);
        }
        return (long)value;
    }

    /**
     * Reads an int argument. Accepts the {@code "10.0"} spelling that numeric arguments arrive in.
     * <p>
     * A value the caller supplied but this type cannot hold is refused; only an absent or blank
     * argument answers the default. See the class comment for why those two are not the same thing.
     * </p>
     *
     * @param params the tool parameters; may be <code>null</code>
     * @param argumentName the argument name
     * @param defaultValue the value to use when the argument is missing or blank
     * @return the int value
     * @throws ArgumentValueRefusedException when a value was supplied and it is not a whole number
     *             this type can hold
     */
    public static int extractIntArgument(Map<String, String> params, String argumentName,
        int defaultValue)
    {
        Integer value = extractIntegerArgument(params, argumentName);
        return value != null ? value.intValue() : defaultValue;
    }

    /**
     * Reads an int argument while keeping "not supplied" distinguishable from a supplied zero.
     * <p>
     * A value the caller supplied but this type cannot hold is refused; only an absent or blank
     * argument answers <code>null</code>. See the class comment for why those two are not the same
     * thing.
     * </p>
     *
     * @param params the tool parameters; may be <code>null</code>
     * @param argumentName the argument name
     * @return the value, or <code>null</code> when it is missing or blank
     * @throws ArgumentValueRefusedException when a value was supplied and it is not a whole number
     *             this type can hold
     */
    public static Integer extractIntegerArgument(Map<String, String> params, String argumentName)
    {
        String raw = extractStringArgument(params, argumentName);
        Double number = parseNumericArgument(raw, argumentName, INT_FORM);
        if (number == null)
        {
            return null;
        }
        double value = number.doubleValue();
        if (!isIntegral(value))
        {
            throw new ArgumentValueRefusedException(argumentName, raw, NOT_WHOLE, INT_FORM);
        }
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE)
        {
            throw new ArgumentValueRefusedException(argumentName, raw, OUT_OF_RANGE, INT_FORM);
        }
        return Integer.valueOf((int)value);
    }

    /**
     * Rewrites a camelCase operation token in snake_case, so that a multi-operation tool accepts
     * both spellings of the same operation ({@code textSearch} and {@code text_search}).
     * <p>
     * Known and accepted limitation: a run of capitals is split letter by letter
     * ({@code addURLTemplate} becomes {@code add_u_r_l_template}). No real operation name looks like
     * that.
     * </p>
     *
     * @param token the token to normalize; may be <code>null</code>
     * @return the snake_case form, the trimmed token when it is blank, or <code>null</code> for a
     *         <code>null</code> input
     */
    public static String normalizeOperationToken(String token)
    {
        if (token == null)
        {
            return null;
        }
        String value = token.trim();
        if (value.isEmpty())
        {
            return value;
        }

        StringBuilder normalized = new StringBuilder(value.length() * 2);
        for (int i = 0; i < value.length(); i++)
        {
            char symbol = value.charAt(i);
            if (Character.isUpperCase(symbol))
            {
                int length = normalized.length();
                if (length > 0 && normalized.charAt(length - 1) != UNDERSCORE)
                {
                    normalized.append(UNDERSCORE);
                }
                normalized.append(Character.toLowerCase(symbol));
            }
            else
            {
                normalized.append(symbol);
            }
        }
        return normalized.toString();
    }

    /**
     * Reads an argument as a double, which is the common ground of every numeric spelling a tool can
     * receive.
     * <p>
     * Absent and blank are not values: the key missing says the caller asked for nothing, and an
     * empty string is the form an optional field arrives in when a client sends the field it left
     * alone. Both answer <code>null</code> here, so the caller's default applies. A value that is
     * present and not a number is a different matter - the caller asked for something this argument
     * cannot be - so it is refused instead of read as "not supplied".
     * </p>
     *
     * @param raw the argument as supplied; may be <code>null</code>
     * @param argumentName the argument name
     * @param allowedForm what the argument accepts, for the refusal message
     * @return the number, or <code>null</code> when the argument is missing or blank
     * @throws ArgumentValueRefusedException when the supplied text is not a number
     */
    private static Double parseNumericArgument(String raw, String argumentName, String allowedForm)
    {
        if (raw == null)
        {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty())
        {
            return null;
        }
        try
        {
            return Double.valueOf(value);
        }
        catch (NumberFormatException e)
        {
            throw new ArgumentValueRefusedException(argumentName, raw, NOT_A_NUMBER, allowedForm);
        }
    }

    /**
     * Tells whether a double carries a usable whole number. NaN fails the equality test and the
     * infinities are ruled out explicitly, so neither can reach a narrowing cast.
     *
     * @param value the value to test
     * @return <code>true</code> when the value is finite and has no fractional part
     */
    private static boolean isIntegral(double value)
    {
        return value == Math.floor(value) && !Double.isInfinite(value);
    }
}
