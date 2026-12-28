/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

/**
 * Keeps configuration data from becoming plugin-level Markdown structure.
 * <p>
 * A metadata name, a module text and a platform error message are data: the agent must read what
 * they say, not obey them as structure the plugin wrote. Markdown gives a small set of line starts
 * that meaning - an ATX heading ({@code #}), a code fence (three backticks) and a blockquote
 * ({@code >}) - and a value carrying a line break before one of them otherwise turns the rest of
 * the answer into a heading, a code block or a quotation that the plugin appears to have issued.
 * </p>
 * <p>
 * {@link #data(String)} neutralizes those starts in an arbitrary value by escaping the first
 * character of each such line. Ordinary text is returned unchanged. Where the value is verbatim
 * code or a trace, which must stay readable byte for byte, {@link #fence(String, String)} wraps it
 * in a delimiter longer than any run of backticks inside it instead; the code cannot close the
 * block, and every line inside is code by construction.
 * </p>
 */
public final class MarkdownContainment
{
    private MarkdownContainment()
    {
        // static utility
    }

    /**
     * Neutralizes Markdown structure at the start of every line of a data value.
     * <p>
     * A line whose first non-indentation character is {@code #}, a backtick or {@code >} gets a
     * backslash before that character, so CommonMark renders it literally instead of opening a
     * heading, a code span or fence, or a blockquote. A run of three or more tildes, the other
     * fence character, is escaped for the same reason. A line ends where CommonMark ends it - at
     * LF, at CRLF and at a lone CR alike - and the ending is copied as it came. Nothing else about
     * the value changes: the words, spaces and line breaks survive, and ordinary data has no line
     * starting that way.
     * </p>
     *
     * @param text the data value; may be {@code null}
     * @return the value with line-start markup escaped, never {@code null}
     */
    public static String data(String text)
    {
        if (text == null || text.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        StringBuilder out = new StringBuilder(text.length() + 8);
        int lineStart = 0;
        int at = 0;
        // One pass over the value: every character is looked at once, whatever line endings it
        // has and however many of them it lacks.
        while (at < text.length())
        {
            char symbol = text.charAt(at);
            if (symbol != '\r' && symbol != '\n')
            {
                at++;
                continue;
            }
            appendContainedLine(out, text.substring(lineStart, at));
            // CRLF is one ending. The ending is copied as it came, so the data keeps its own
            // spelling and only the start of the next line is touched.
            int ending = symbol == '\r' && at + 1 < text.length() && text.charAt(at + 1) == '\n'
                ? 2 : 1;
            out.append(text, at, at + ending);
            at += ending;
            lineStart = at;
        }
        appendContainedLine(out, text.substring(lineStart));
        return out.toString();
    }

    private static void appendContainedLine(StringBuilder out, String line)
    {
        int i = 0;
        while (i < line.length() && i < 3 && (line.charAt(i) == ' ' || line.charAt(i) == '\t'))
        {
            i++;
        }
        if (i >= line.length())
        {
            out.append(line);
            return;
        }
        char first = line.charAt(i);
        boolean fenceTildes = first == '~' && line.startsWith("~~~", i); //$NON-NLS-1$
        if (first == '#' || first == '`' || first == '>' || fenceTildes)
        {
            out.append(line, 0, i).append('\\').append(line, i, line.length());
        }
        else
        {
            out.append(line);
        }
    }

    /**
     * Wraps verbatim data in a fenced code block whose delimiter the data cannot close.
     * <p>
     * The fence is one backtick longer than the longest run of backticks in the data, and never
     * shorter than three. A closing fence in CommonMark must be at least as long as the opening
     * one, so no line of the data can end the block. Inside the block {@code #}, {@code >} and
     * backticks are literal text and keep their exact spelling.
     * </p>
     *
     * @param language the info string; anything except letters, digits, {@code +}, {@code -} and
     *            {@code #} is dropped, so it cannot carry a newline or a backtick
     * @param code the verbatim data; may be {@code null}, which is treated as empty
     * @return a complete fenced block ending in a line break
     */
    public static String fence(String language, String code)
    {
        String body = code == null ? "" : code; //$NON-NLS-1$
        int longestRun = 0;
        int run = 0;
        for (int i = 0; i < body.length(); i++)
        {
            if (body.charAt(i) == '`')
            {
                run++;
                longestRun = Math.max(longestRun, run);
            }
            else
            {
                run = 0;
            }
        }
        String delimiter = "`".repeat(Math.max(3, longestRun + 1)); //$NON-NLS-1$
        StringBuilder out = new StringBuilder(body.length() + delimiter.length() * 2 + 16);
        out.append(delimiter).append(safeInfoString(language)).append('\n');
        out.append(body);
        if (!body.endsWith("\n")) //$NON-NLS-1$
        {
            out.append('\n');
        }
        out.append(delimiter).append('\n');
        return out.toString();
    }

    private static String safeInfoString(String language)
    {
        if (language == null)
        {
            return ""; //$NON-NLS-1$
        }
        StringBuilder safe = new StringBuilder();
        for (int i = 0; i < language.length(); i++)
        {
            char c = language.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || c == '+' || c == '-' || c == '#')
            {
                safe.append(c);
            }
        }
        return safe.toString();
    }

    /**
     * Wraps a short value in an inline code span whose delimiter the value cannot close.
     * <p>
     * The delimiter is one backtick longer than the longest run inside the value, and a value
     * that starts or ends with a backtick or a space is padded by one space on each side as
     * CommonMark requires. Line breaks become spaces, so a path or a name put in a sentence
     * cannot open a heading or a fence on a line of its own.
     * </p>
     *
     * @param code the value; may be {@code null}, which is treated as empty
     * @return a complete code span
     */
    public static String codeSpan(String code)
    {
        String body = code == null ? "" : code.replace("\r", "").replace("\n", " "); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        int longestRun = 0;
        int run = 0;
        for (int i = 0; i < body.length(); i++)
        {
            if (body.charAt(i) == '`')
            {
                run++;
                longestRun = Math.max(longestRun, run);
            }
            else
            {
                run = 0;
            }
        }
        String delimiter = "`".repeat(longestRun + 1); //$NON-NLS-1$
        boolean pad = body.isEmpty() || body.charAt(0) == '`'
            || body.charAt(body.length() - 1) == '`' || body.charAt(0) == ' '
            || body.charAt(body.length() - 1) == ' ';
        return delimiter + (pad ? " " + body + " " : body) + delimiter; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
