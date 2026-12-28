/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

/**
 * A tool argument was supplied with a value the type of that argument cannot take.
 * <p>
 * The numeric and boolean extractors in {@link JsonUtils} throw this rather than answer the
 * caller's default, so a call that sent {@code limit: "abc"} or {@code dryRun: "maybe"} is told the
 * argument was refused instead of being shown the answer for the default while the caller believes
 * its own value was applied. A missing argument, or one supplied blank, is not invalid and never
 * reaches this class: absent still answers the caller's default, exactly as it did before.
 * </p>
 * <p>
 * It is a {@link RuntimeException} rather than an {@link IllegalArgumentException} on purpose. Tools
 * catch {@code IllegalArgumentException} around their own parsing of model values and of JSON the
 * caller embedded, and a refusal must not be mistaken for one of those and dropped. The one place
 * that turns it into the tool call's error answer is {@code McpRequestRouter}; a tool reads its
 * arguments and lets this travel.
 * </p>
 */
public final class ArgumentValueRefusedException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    /**
     * How much of an over-long supplied value the message quotes. An argument can carry a whole JSON
     * document, and echoing it back would cost more than the answer the caller asked for.
     */
    static final int MAX_QUOTED_VALUE = 200;

    private final String argumentName;

    private final String suppliedValue;

    private final String reason;

    private final String allowedForm;

    /**
     * @param argumentName the argument as the caller named it
     * @param suppliedValue the value as the caller supplied it, before any trimming or conversion
     * @param reason what is wrong with the value, as a clause that follows "which": "is not a
     *            number", "is not a whole number", "is outside the range this argument accepts"
     * @param allowedForm what the argument does accept, with its range
     */
    public ArgumentValueRefusedException(String argumentName, String suppliedValue, String reason,
        String allowedForm)
    {
        super(buildMessage(argumentName, suppliedValue, reason, allowedForm));
        this.argumentName = argumentName;
        this.suppliedValue = suppliedValue;
        this.reason = reason;
        this.allowedForm = allowedForm;
    }

    /**
     * @return the argument as the caller named it
     */
    public String argumentName()
    {
        return argumentName;
    }

    /**
     * @return the value as the caller supplied it, untrimmed and unconverted
     */
    public String suppliedValue()
    {
        return suppliedValue;
    }

    /**
     * @return what is wrong with the value, as the message states it
     */
    public String reason()
    {
        return reason;
    }

    /**
     * @return what the argument does accept
     */
    public String allowedForm()
    {
        return allowedForm;
    }

    /**
     * Builds the one sentence a caller reads: which argument, which value, why it cannot be used,
     * that the call did not run, and what the argument accepts.
     *
     * @param argumentName the argument as the caller named it
     * @param suppliedValue the value as the caller supplied it
     * @param reason what is wrong with it
     * @param allowedForm what the argument does accept
     * @return the refusal text
     */
    private static String buildMessage(String argumentName, String suppliedValue, String reason,
        String allowedForm)
    {
        return "Argument '" + argumentName + "' was supplied as " + quoted(suppliedValue) + ", which " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + reason + ". Nothing was executed. Allowed form: " + allowedForm + '.'; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Quotes the value for the message, cutting one that is too long to echo.
     *
     * @param value the value as supplied; may be <code>null</code>
     * @return the value in single quotes, with a note when only its beginning is shown
     */
    private static String quoted(String value)
    {
        String shown = value == null ? "" : value; //$NON-NLS-1$
        if (shown.length() <= MAX_QUOTED_VALUE)
        {
            return "'" + shown + '\''; //$NON-NLS-1$
        }
        return "'" + shown.substring(0, MAX_QUOTED_VALUE) + "' (" + MAX_QUOTED_VALUE //$NON-NLS-1$ //$NON-NLS-2$
            + " characters shown; the value is longer)"; //$NON-NLS-1$
    }
}
