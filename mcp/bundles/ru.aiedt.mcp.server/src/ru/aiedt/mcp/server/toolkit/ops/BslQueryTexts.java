/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The query texts a BSL module snapshot holds, recovered the way the compiler would read them:
 * names in comments and in string literals assign nothing, a literal is a literal, and a value
 * built in code is not a query text this scan can hand to a validator.
 * <p>
 * The scanner walks the module line by line keeping track of whether it stands inside a string
 * literal (a literal continues on the next line only when that line opens with {@code |}), and
 * matches assignments to a {@code Text}/{@code Текст} property on what is left. A literal that
 * opens a query keyword becomes a recoverable query; an assignment whose right side is built in
 * code, or a literal glued to more code, becomes a not-checked entry with a reason, so a dynamic
 * query is never silently dropped. A module whose text cannot be read this way - a string literal
 * that is never closed - fails instead of answering, because an answer built over a broken module
 * is a guess.
 * </p>
 */
public final class BslQueryTexts
{
    private BslQueryTexts()
    {
    }

    /**
     * One recovered query assignment: the query text when it is a literal, or the reason it could
     * not be recovered, with the module place it was found at.
     */
    public static final class Recovered
    {
        /** The query text as the literal's value reads it, or {@code null} when dynamic. */
        public final String text;

        /** Whether the value is built in code rather than stated as a literal. */
        public final boolean dynamic;

        /** Why the query was not checked, for a dynamic entry; {@code null} otherwise. */
        public final String reason;

        /** The line the assignment starts on, 1-based. */
        public final int startLine;

        /** The line the literal closes on (the assignment line for a dynamic entry), 1-based. */
        public final int endLine;

        /** The enclosing method's name, or {@code null} at module level. */
        public final String methodName;

        Recovered(String text, boolean dynamic, String reason, int startLine, int endLine,
            String methodName)
        {
            this.text = text;
            this.dynamic = dynamic;
            this.reason = reason;
            this.startLine = startLine;
            this.endLine = endLine;
            this.methodName = methodName;
        }
    }

    /**
     * The module text cannot be read as module text. Unchecked: a module this broken is a defect
     * in the input, and every caller's answer to it is a refusal that carries the message.
     */
    public static final class BrokenModule extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        BrokenModule(String message)
        {
            super(message);
        }
    }

    /**
     * An assignment to a {@code Text}/{@code Текст} property (with or without a receiver), matched
     * on the code skeleton of a line - literals and comments are blanked before this runs.
     */
    private static final Pattern TEXT_ASSIGNMENT = Pattern.compile(
        "^\\s*(?:\\w+\\s*\\.\\s*)?(?:\u0442\u0435\u043A\u0441\u0442|text)\\s*=", //$NON-NLS-1$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);

    /** A literal that opens a query is a query text; anything else is some other text. */
    private static final Pattern QUERY_OPENER = Pattern.compile(
        "^(?:\u0412\u042B\u0411\u0420\u0410\u0422\u042C|SELECT)\\b", //$NON-NLS-1$
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);

    /** One literal piece as it sits on one line: raw content between the quotes, unescaped. */
    private static final class Piece
    {
        final StringBuilder raw = new StringBuilder();

        /** The column the literal's opening quote (or continuation marker) stood at. */
        final int openColumn;

        /** Whether this piece continues a literal that opened on an earlier line. */
        final boolean continuation;

        /** Whether this piece's literal closed on this line; the close quote's column when it did. */
        int closeColumn = -1;

        Piece(int openColumn, boolean continuation)
        {
            this.openColumn = openColumn;
            this.continuation = continuation;
        }

        boolean closed()
        {
            return closeColumn >= 0;
        }
    }

    /** A literal being collected across lines for an assignment that started a query. */
    private static final class Collector
    {
        final int startLine;

        final String methodName;

        final StringBuilder text = new StringBuilder();

        Collector(int startLine, String methodName)
        {
            this.startLine = startLine;
            this.methodName = methodName;
        }
    }

    /**
     * Reads the query assignments a module snapshot holds, in document order.
     *
     * @param lines the module lines, no line terminators
     * @return the recovered entries: static query literals and dynamic not-checked assignments
     * @throws BrokenModule when the text cannot be read as module text
     */
    public static List<Recovered> scan(List<String> lines)
    {
        List<Recovered> found = new ArrayList<>();
        boolean inString = false;
        int stringOpenLine = 0;
        String currentMethod = null;
        Collector collector = null;
        for (int i = 0; i < lines.size(); i++)
        {
            String line = lines.get(i);
            StringBuilder masked = new StringBuilder(line.length());
            List<Piece> pieces = new ArrayList<>();
            int j = 0;
            if (inString)
            {
                String continued = line.trim();
                if (continued.isEmpty() || continued.charAt(0) != '|')
                {
                    throw new BrokenModule("the module does not parse: a string literal opened on " //$NON-NLS-1$
                        + "line " + stringOpenLine + " is never closed"); //$NON-NLS-1$ //$NON-NLS-2$
                }
                int bar = line.indexOf('|');
                Piece piece = new Piece(bar, true);
                for (int k = 0; k <= bar; k++)
                {
                    masked.append(' ');
                }
                j = bar + 1;
                pieces.add(piece);
            }
            boolean inComment = false;
            for (; j < line.length(); j++)
            {
                char symbol = line.charAt(j);
                if (inString)
                {
                    masked.append(' ');
                    if (symbol == '"')
                    {
                        if (j + 1 < line.length() && line.charAt(j + 1) == '"')
                        {
                            appendToOpenPiece(pieces, '"');
                            // The escaped pair is one literal character but two source
                            // characters, and the skeleton has to stay as long as the line:
                            // the closing column of a literal is read off it below.
                            masked.append(' ');
                            j++;
                        }
                        else
                        {
                            inString = false;
                            closeOpenPiece(pieces, j);
                        }
                    }
                    else
                    {
                        appendToOpenPiece(pieces, symbol);
                    }
                }
                else if (inComment)
                {
                    masked.append(' ');
                }
                else if (symbol == '"')
                {
                    inString = true;
                    stringOpenLine = i + 1;
                    masked.append(' ');
                    pieces.add(new Piece(j, false));
                }
                else if (symbol == '/' && j + 1 < line.length() && line.charAt(j + 1) == '/')
                {
                    inComment = true;
                    masked.append("  "); //$NON-NLS-1$
                    j++;
                }
                else
                {
                    masked.append(symbol);
                }
            }

            String skeleton = masked.toString();
            // Method state first: entries on the header or end line still belong to the method
            // that line closes or opens, the way a reader expects.
            if (BslModuleAccess.METHOD_END_PATTERN.matcher(skeleton).find())
            {
                currentMethod = null;
            }
            Matcher header = BslModuleAccess.METHOD_START_PATTERN.matcher(skeleton);
            if (header.find() && header.group(1) != null)
            {
                currentMethod = header.group(1);
            }

            // A collector waiting for the literal it started keeps its pieces across lines.
            if (collector != null && !pieces.isEmpty() && pieces.get(0).continuation)
            {
                // The continuation piece is the first thing on the line: it carries the newline.
                collector.text.append('\n').append(pieces.get(0).raw);
                if (pieces.get(0).closed())
                {
                    finish(found, collector, pieces.get(0).closeColumn, skeleton, i + 1);
                    collector = null;
                }
            }

            Matcher assignment = TEXT_ASSIGNMENT.matcher(skeleton);
            if (assignment.find() && assignment.start() == 0)
            {
                int afterEquals = assignment.end();
                int p = afterEquals;
                while (p < line.length() && (line.charAt(p) == ' ' || line.charAt(p) == '\t'))
                {
                    p++;
                }
                Piece opened = null;
                if (p < line.length() && line.charAt(p) == '"')
                {
                    for (Piece piece : pieces)
                    {
                        if (piece.openColumn == p)
                        {
                            opened = piece;
                            break;
                        }
                    }
                }
                if (opened == null)
                {
                    // No literal opens the value: it is built in code (a template call, a
                    // variable, a function). Reported, never dropped.
                    found.add(new Recovered(null, true,
                        "the value is built in code, not stated as a literal", i + 1, i + 1, //$NON-NLS-1$
                        currentMethod));
                }
                else
                {
                    Collector fresh = new Collector(i + 1, currentMethod);
                    fresh.text.append(opened.raw);
                    if (opened.closed())
                    {
                        finish(found, fresh, opened.closeColumn, skeleton, i + 1);
                    }
                    else
                    {
                        collector = fresh;
                    }
                }
            }
        }
        if (inString)
        {
            throw new BrokenModule("the module does not parse: a string literal opened on " //$NON-NLS-1$
                + "line " + stringOpenLine + " is never closed"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return found;
    }

    /**
     * Appends a character to the piece currently open on this line, if any.
     *
     * @param pieces the line's pieces
     * @param symbol the character as the literal reads it (already unescaped)
     */
    private static void appendToOpenPiece(List<Piece> pieces, char symbol)
    {
        if (!pieces.isEmpty())
        {
            Piece last = pieces.get(pieces.size() - 1);
            if (!last.closed())
            {
                last.raw.append(symbol);
            }
        }
    }

    /**
     * Closes the piece currently open on this line.
     *
     * @param pieces the line's pieces
     * @param column the close quote's column
     */
    private static void closeOpenPiece(List<Piece> pieces, int column)
    {
        if (!pieces.isEmpty())
        {
            pieces.get(pieces.size() - 1).closeColumn = column;
        }
    }

    /**
     * Classifies a collected literal: a query that opens with a query keyword is recovered; a
     * literal glued to more code is a dynamic entry; any other literal is some other text and
     * declares no query.
     *
     * @param found the entries collected so far
     * @param collector the assignment being finished
     * @param closeColumn the column the literal closed at, on its closing line
     * @param closingLine the closing line's lexical skeleton, with literals and comments masked
     * @param closingLineNumber the closing line's 1-based number
     */
    private static void finish(List<Recovered> found, Collector collector, int closeColumn,
        String closingLine, int closingLineNumber)
    {
        String after = closingLine.substring(closeColumn + 1).trim();
        if (after.endsWith(";")) //$NON-NLS-1$
        {
            after = after.substring(0, after.length() - 1).trim();
        }
        if (!after.isEmpty())
        {
            found.add(new Recovered(null, true,
                "the literal is glued to more code (" + after + ")", collector.startLine, //$NON-NLS-1$ //$NON-NLS-2$
                closingLineNumber, collector.methodName));
            return;
        }
        String text = collector.text.toString();
        if (QUERY_OPENER.matcher(text.trim()).find())
        {
            found.add(new Recovered(text, false, null, collector.startLine, closingLineNumber,
                collector.methodName));
        }
        // A literal that opens no query keyword is some other text: not a query, not reported.
    }
}
