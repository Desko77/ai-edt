/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

/**
 * Whether a tool's answer reads as a failure, for the two callers that have to know.
 * <p>
 * A tool reports trouble in more than one way, because a tool answers in more than one shape: a
 * JSON body carries {@code success:false}, a text answer opens with {@code Error:}, a markdown
 * answer opens with {@code **Error:**}, {@code write_module_source} says it failed while writing,
 * {@code edit_form} answers in yaml. None of them throws - a refusal is a normal answer here - so
 * anything that needs to tell success from failure has to read the shape.
 * </p>
 * <p>
 * It lives in one place because it used to live in two, and because a shape missing here is a
 * shape missing everywhere. The idempotency store knew all four shapes; the request router carried
 * its own copy that knew only the JSON one, so a tool refusing in plain text was recorded in the
 * call history as having succeeded - and the history window's "failures only" filter hid exactly
 * the calls somebody opened it to find. The markdown header was missing from both for as long as
 * it existed: {@code run_yaxunit_tests} refuses with it, and so do six other markdown tools, so
 * their refusals reached the client without {@code isError} and entered the history as successes.
 * Two copies of a rule are two answers to the same question, and the one nobody is looking at is
 * the one that goes stale.
 * </p>
 * <p>
 * Conservative on purpose: only well-known failure shapes count. For the idempotency store a false
 * positive is the expensive direction - a success read as a failure evicts the entry and lets a
 * retry mutate twice - while a false negative only costs a fresh operation id.
 * </p>
 */
public final class FailureShape
{
    /**
     * The {@code edit_form} yaml header's verdict, anchored to the start of a line.
     * <p>
     * Anchored, and not searched for anywhere, because this is asked of EVERY tool's answer now,
     * including the source of a module. A search that matched the phrase wherever it appeared would
     * read a module containing it as a failed call - and put a successful read into the history as
     * a failure, where the "failures only" filter would show it as a defect that never happened.
     * The two shapes above are anchored for the same reason: both are written at the very start of
     * the answer they belong to.
     * </p>
     */
    private static final java.util.regex.Pattern STATUS_ERROR_LINE =
        java.util.regex.Pattern.compile("^status:\\s*error\\s*$", java.util.regex.Pattern.MULTILINE);

    /**
     * The {@code tag} line of the same yaml header when it says the write's outcome is unknown.
     * Anchored like the status line, and for the same reason.
     */
    private static final java.util.regex.Pattern OUTCOME_UNKNOWN_TAG_LINE =
        java.util.regex.Pattern.compile("^tag:\\s*outcomeUnknown\\s*$", java.util.regex.Pattern.MULTILINE);

    /** The member the JSON tools tag an unknown outcome with, beside the error. */
    private static final String TAG = "tag"; //$NON-NLS-1$

    /** The member {@code extension_workshop}'s cleanup reports it as, instead of a tag. */
    private static final String STATUS = "status"; //$NON-NLS-1$

    /** What both of them say. */
    private static final String OUTCOME_UNKNOWN = "outcomeUnknown"; //$NON-NLS-1$

    /**
     * How the markdown tools open a refusal: the word as a bold heading, not as the plain
     * {@code Error:} the text tools use.
     * <p>
     * Read at the head of the answer only, like the other two shapes. Searched for anywhere it
     * would read the source of a module that mentions it, or a report that lists one failed item
     * among successful ones, as a failed call.
     * </p>
     */
    static final String MARKDOWN_ERROR = "**Error:**"; //$NON-NLS-1$

    private FailureShape()
    {
        // Utility.
    }

    /**
     * Reads a tool's answer as success or failure.
     *
     * @param result what the tool returned; <code>null</code> counts as a failure, since a tool
     *            that returned nothing did not do the thing
     * @return whether the answer reads as a failure
     */
    public static boolean looksFailed(String result)
    {
        if (result == null)
        {
            return true;
        }
        Boolean own = topLevelSuccess(result);
        if (own != null)
        {
            return !own.booleanValue();
        }
        if (result.contains("\"success\":false") || result.contains("\"success\": false")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return true;
        }
        String head = result.stripLeading();
        if (head.startsWith("Error:") || head.startsWith(MARKDOWN_ERROR) //$NON-NLS-1$
            || head.startsWith("Failed while writing")) //$NON-NLS-1$
        {
            return true;
        }
        return STATUS_ERROR_LINE.matcher(result).find();
    }

    /**
     * Whether a tool's answer says its write may have landed and the caller must read the target
     * before deciding anything.
     * <p>
     * Read apart from {@link #looksFailed}, which counts it as a failure: the unknown outcome is
     * answered in the failure shapes - {@code status: error} in yaml, {@code success:false} in JSON
     * - because it is not a success. What differs is what a holder of the key may do with it. A
     * known failure left nothing behind and a retry may run; an unknown one may be a write that
     * landed, and a retry would double it. So the idempotency store evicts the one and keeps the
     * other, and this is how it tells them apart.
     * </p>
     * <p>
     * Three shapes say it, each in the place that shape keeps its verdict: a {@code tag} line of
     * the yaml header, a top-level {@code tag} member of a JSON answer, and a top-level
     * {@code status} member. The word inside a refusal's prose, or inside a nested per-item
     * result, does not count - for the same reason a nested {@code success:false} is not the
     * answer's verdict.
     * </p>
     *
     * @param result what the tool returned; may be <code>null</code>
     * @return whether the answer reports an unknown outcome
     */
    public static boolean isOutcomeUnknown(String result)
    {
        if (result == null)
        {
            return false;
        }
        if (OUTCOME_UNKNOWN_TAG_LINE.matcher(result).find())
        {
            return true;
        }
        return OUTCOME_UNKNOWN.equals(topLevelText(result, TAG))
            || OUTCOME_UNKNOWN.equals(topLevelText(result, STATUS));
    }

    /**
     * The answer's own {@code success}, read as the key of the outermost object.
     * <p>
     * An answer carries other answers: a call history listing embeds the recorded result of every
     * call it lists, a batch its per-item results, a multi-target termination its per-launch rows.
     * A search for {@code "success":false} anywhere in the text reads one of those as the verdict
     * of the whole, so a listing that contains one failed call is handed to the client with
     * {@code isError} and recorded in the history as a failure itself - where the "failures only"
     * filter shows a defect that never happened. The idempotency store reads the same answer, and
     * a success read as a failure evicts the entry, which is what lets a retry mutate twice.
     * </p>
     * <p>
     * Nested text is skipped rather than searched: the scan walks strings whole, so an escaped
     * {@code \"success\":false} inside a recorded result is passed over, and only depth one is
     * read.
     * </p>
     *
     * @param result the answer.
     * @return the verdict the answer states about itself, or <code>null</code> when it is not a
     *         JSON object or states none
     */
    static Boolean topLevelSuccess(String result)
    {
        String stated = topLevelScalar(result, "success"); //$NON-NLS-1$
        if (stated == null || stated.startsWith("\"")) //$NON-NLS-1$
        {
            // Not stated, or stated as a string: a verdict is a boolean.
            return null;
        }
        if ("false".equals(stated)) //$NON-NLS-1$
        {
            return Boolean.FALSE;
        }
        return "true".equals(stated) ? Boolean.TRUE : null; //$NON-NLS-1$
    }

    /**
     * The value of a top-level string member of a JSON object, or <code>null</code> when the
     * answer is not a JSON object or does not state that member as a string at depth one.
     *
     * @param result the answer.
     * @param name the member to read
     * @return the member's text, unquoted, or <code>null</code>
     */
    private static String topLevelText(String result, String name)
    {
        String scalar = topLevelScalar(result, name);
        if (scalar == null || !scalar.startsWith("\"")) //$NON-NLS-1$
        {
            return null;
        }
        return scalar.substring(1, scalar.length() - 1);
    }

    /**
     * The scalar after a top-level key of a JSON object, as the text it was written as: a
     * quoted string with its quotes, or a literal such as {@code true}.
     *
     * @param result the answer.
     * @param name the member to read
     * @return the scalar's text, or <code>null</code> when the answer is not a JSON object or
     *         states no such member at depth one
     */
    private static String topLevelScalar(String result, String name)
    {
        int length = result.length();
        int at = 0;
        while (at < length && Character.isWhitespace(result.charAt(at)))
        {
            at++;
        }
        if (at >= length || result.charAt(at) != '{')
        {
            return null;
        }
        name = "\"" + name + "\""; //$NON-NLS-1$ //$NON-NLS-2$
        at++;
        int depth = 1;
        while (at < length)
        {
            char c = result.charAt(at);
            if (c == '"')
            {
                int end = endOfString(result, at);
                if (end < 0)
                {
                    return null;
                }
                if (depth == 1)
                {
                    int colon = skipSpace(result, end + 1);
                    if (colon < length && result.charAt(colon) == ':'
                        && name.regionMatches(0, result, at, name.length()))
                    {
                        return scalarAfterColon(result, colon);
                    }
                }
                at = end + 1;
                continue;
            }
            if (c == '{' || c == '[')
            {
                depth++;
            }
            else if (c == '}' || c == ']')
            {
                depth--;
                if (depth == 0)
                {
                    return null;
                }
            }
            at++;
        }
        return null;
    }

    /**
     * The scalar that follows a top-level colon: a quoted string whole, or a bare literal up to
     * the next delimiter.
     *
     * @param result the answer.
     * @param colon the index of the colon
     * @return the scalar's text, or <code>null</code> when none follows
     */
    private static String scalarAfterColon(String result, int colon)
    {
        int at = skipSpace(result, colon + 1);
        if (at >= result.length())
        {
            return null;
        }
        if (result.charAt(at) == '"')
        {
            int end = endOfString(result, at);
            return end < 0 ? null : result.substring(at, end + 1);
        }
        int end = at;
        while (end < result.length() && ",}] \t\r\n".indexOf(result.charAt(end)) < 0) //$NON-NLS-1$
        {
            end++;
        }
        return result.substring(at, end);
    }

    private static int skipSpace(String text, int from)
    {
        int at = from;
        while (at < text.length() && Character.isWhitespace(text.charAt(at)))
        {
            at++;
        }
        return at;
    }

    /**
     * The closing quote of the string that opens at the given position.
     *
     * @param text the answer.
     * @param quote the opening quote.
     * @return the index of the closing quote, or -1 when the string never closes
     */
    private static int endOfString(String text, int quote)
    {
        for (int at = quote + 1; at < text.length(); at++)
        {
            char c = text.charAt(at);
            if (c == '\\')
            {
                at++;
                continue;
            }
            if (c == '"')
            {
                return at;
            }
        }
        return -1;
    }
}
