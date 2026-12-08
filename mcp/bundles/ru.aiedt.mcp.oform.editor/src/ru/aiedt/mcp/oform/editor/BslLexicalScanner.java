/**
 * AI-EDT Ordinary Form Editor
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * What a piece of BSL text is made of, lexically: the words the language reserves, the comments,
 * the literals and the compiler directives - and nothing else, so that a presentation colors these
 * four and leaves the widget's own text color alone everywhere else.
 *
 * <p>The scan is the one the editor needs for a colored widget, not a parser: it decides on the
 * characters of the text only, from left to right, and it keeps no state between calls. A literal
 * follows the language's own shape. A quote closed on its line is one literal. A quote left open at
 * the end of its line opens a multi-line literal, and only a line whose first non-blank character
 * is a bar continues it; the closing quote of such a bar part ends it. A line between the parts
 * that starts with two slashes is a comment, exactly as the language's lexer reads it, and the
 * parts themselves keep their slashes and their doubled quotes as text. A quote left open with no
 * bar after it therefore colors its own line and no more, so the code below it keeps its own
 * colors instead of being swallowed by a literal that never closes.</p>
 *
 * <p>EDT's own BSL highlighting is not reused: the token-to-style mapping lives in
 * {@code com._1c.g5.v8.dt.bsl.ui.syntaxcoloring}, which the BSL UI bundle does not export, and the
 * exported highlighting reconciler is installed against a stock {@code XtextEditor} and
 * {@code XtextSourceViewer}. Taking its lexer alone would mean depending on generated parser code
 * to color a text this page already holds; a local scan keeps the module tab free of both.</p>
 */
final class BslLexicalScanner
{
    /**
     * The words the language reserves, in both spellings and in lower case: language data, not
     * interface text. A word is compared whole, so {@code Процедура1} and
     * {@code ПроцедураИзменена} are ordinary identifiers - the language does not read a keyword out
     * of the beginning of a name.
     */
    private static final Set<String> KEYWORDS = Set.of(
        // Russian spellings
        "процедура", "конецпроцедуры", "функция", "конецфункции", "если", "тогда",
        "иначеесли", "иначе", "конецесли", "пока", "цикл", "конеццикла",
        "для", "каждого", "из", "по", "попытка", "исключение", "конецпопытки",
        "вызватьисключение", "возврат", "продолжить", "прервать", "перейти",
        "перем", "знач", "новый", "экспорт", "и", "или", "не",
        "истина", "ложь", "неопределено", "асинх", "ждать",
        "добавитьобработчик", "удалитьобработчик",
        // English spellings
        "procedure", "endprocedure", "function", "endfunction", "if", "then",
        "elsif", "else", "endif", "while", "do", "enddo", "for", "each", "in", "to",
        "try", "except", "endtry", "raise", "return", "continue", "break", "goto",
        "var", "val", "new", "export", "and", "or", "not", "true", "false",
        "undefined", "null", "async", "await", "addhandler", "removehandler");

    /** The four styles the module tab paints. Everything else keeps the widget's text color. */
    enum Kind
    {
        KEYWORD, COMMENT, STRING, DIRECTIVE
    }

    /** One run of text that carries one of the four styles. */
    static final class Lexeme
    {
        private final Kind kind;

        private final int start;

        private final int end;

        /**
         * @param kind what the run is
         * @param start the first character of the run
         * @param end the character after the run
         */
        Lexeme(Kind kind, int start, int end)
        {
            this.kind = kind;
            this.start = start;
            this.end = end;
        }

        /** @return what the run is */
        Kind kind()
        {
            return kind;
        }

        /** @return the first character of the run */
        int start()
        {
            return start;
        }

        /** @return the character after the run */
        int end()
        {
            return end;
        }
    }

    private BslLexicalScanner()
    {
    }

    /**
     * The styled runs of a text, in the order they appear.
     *
     * @param text the text to read
     * @return the runs; empty when the text carries none of the four styles
     */
    static List<Lexeme> scan(CharSequence text)
    {
        List<Lexeme> lexemes = new ArrayList<>();
        int index = 0;
        while (index < text.length())
        {
            char character = text.charAt(index);
            if (character == '/' && index + 1 < text.length() && text.charAt(index + 1) == '/')
            {
                index = comment(text, index, lexemes);
            }
            else if (character == '"')
            {
                index = literal(text, index, lexemes);
            }
            else if ((character == '&' || character == '#') && startsLine(text, index))
            {
                index = directive(text, index, lexemes);
            }
            else if (isWordStart(character))
            {
                index = word(text, index, lexemes);
            }
            else
            {
                index++;
            }
        }
        return lexemes;
    }

    /**
     * A literal: one quoted text, or a multi-line literal whose further lines begin with a bar. The
     * opening quote closed on its own line is one run; otherwise the opening line is one run, and
     * every following bar line is another, until the quote that closes the last one. Between those
     * lines only blank lines and comment lines may stand - a comment there is a comment, and any
     * other line means the literal ended with the line before it, so the scan resumes at that
     * line's first non-blank character.
     *
     * @return the first character the scan has not read as part of the literal
     */
    private static int literal(CharSequence text, int start, List<Lexeme> lexemes)
    {
        int closing = closingQuote(text, start + 1);
        if (closing >= 0)
        {
            lexemes.add(new Lexeme(Kind.STRING, start, closing));
            return closing;
        }
        int end = lineEnd(text, start);
        lexemes.add(new Lexeme(Kind.STRING, start, end));
        int cursor = end;
        while (true)
        {
            cursor = nextPart(text, cursor, lexemes);
            if (cursor >= text.length() || text.charAt(cursor) != '|')
            {
                return cursor;
            }
            int partClosing = closingQuote(text, cursor + 1);
            if (partClosing >= 0)
            {
                lexemes.add(new Lexeme(Kind.STRING, cursor, partClosing));
                return partClosing;
            }
            int partEnd = lineEnd(text, cursor);
            lexemes.add(new Lexeme(Kind.STRING, cursor, partEnd));
            cursor = partEnd;
        }
    }

    /**
     * The first non-blank character after the lines that may stand between the parts of a
     * multi-line literal: line breaks, blank lines and comment lines. A comment line is reported as
     * a comment on the way, which is what it is whether the literal continues or not.
     */
    private static int nextPart(CharSequence text, int from, List<Lexeme> lexemes)
    {
        int cursor = from;
        while (cursor < text.length())
        {
            char character = text.charAt(cursor);
            if (character == '\r' || character == '\n' || character == ' ' || character == '\t'
                || character == '\u00A0')
            {
                cursor++;
            }
            else if (character == '/' && cursor + 1 < text.length() && text.charAt(cursor + 1) == '/')
            {
                cursor = comment(text, cursor, lexemes);
            }
            else
            {
                return cursor;
            }
        }
        return cursor;
    }

    /**
     * The character after the quote that closes a literal opened before {@code from}, or
     * {@code -1} when the line ends first. Two quotes in a row are one quote of the text, not the
     * end of the literal.
     */
    private static int closingQuote(CharSequence text, int from)
    {
        int cursor = from;
        while (cursor < text.length())
        {
            char character = text.charAt(cursor);
            if (character == '\r' || character == '\n')
            {
                return -1;
            }
            if (character != '"')
            {
                cursor++;
            }
            else if (cursor + 1 < text.length() && text.charAt(cursor + 1) == '"')
            {
                cursor += 2;
            }
            else
            {
                return cursor + 1;
            }
        }
        return -1;
    }

    /**
     * A line comment: a doubled slash to the end of its line. The end of line is not part of it,
     * so the line break itself stays uncolored.
     */
    private static int comment(CharSequence text, int start, List<Lexeme> lexemes)
    {
        int end = lineEnd(text, start);
        lexemes.add(new Lexeme(Kind.COMMENT, start, end));
        return end;
    }

    /** @return the index of the line break at or after {@code from}, or the text's length */
    private static int lineEnd(CharSequence text, int from)
    {
        int cursor = from;
        while (cursor < text.length() && text.charAt(cursor) != '\r' && text.charAt(cursor) != '\n')
        {
            cursor++;
        }
        return cursor;
    }

    /**
     * A compiler directive: the ampersand of a pragma or the number sign of a preprocessor
     * instruction with the name that follows it. Only the sign and the name carry the style - the
     * parameter list of a pragma is ordinary code, so the strings in it are strings. A sign without
     * a name is what the user has typed so far and is left uncolored; the next character makes it
     * a directive.
     */
    private static int directive(CharSequence text, int start, List<Lexeme> lexemes)
    {
        int end = start + 1;
        if (end < text.length() && isWordStart(text.charAt(end)))
        {
            while (end < text.length() && isWordPart(text.charAt(end)))
            {
                end++;
            }
            lexemes.add(new Lexeme(Kind.DIRECTIVE, start, end));
        }
        return end;
    }

    /**
     * Whether the character at an offset is the first non-blank character of its line: the position
     * where BSL puts a directive, and nowhere else in an expression.
     */
    private static boolean startsLine(CharSequence text, int index)
    {
        for (int before = index - 1; before >= 0; before--)
        {
            char character = text.charAt(before);
            if (character == '\n' || character == '\r')
            {
                return true;
            }
            if (character != ' ' && character != '\t' && character != '\u00A0')
            {
                return false;
            }
        }
        return true;
    }

    /**
     * A word: the language's reserved words are one style, every other word is the widget's own.
     * A word is read to its end before it is compared, so a keyword is never found inside a longer
     * name.
     */
    private static int word(CharSequence text, int start, List<Lexeme> lexemes)
    {
        int end = start;
        while (end < text.length() && isWordPart(text.charAt(end)))
        {
            end++;
        }
        String candidate = text.subSequence(start, end).toString().toLowerCase(Locale.ROOT);
        if (KEYWORDS.contains(candidate))
        {
            lexemes.add(new Lexeme(Kind.KEYWORD, start, end));
        }
        return end;
    }

    /** @param character a character of the text @return whether a word may begin with it */
    private static boolean isWordStart(char character)
    {
        return Character.isLetter(character) || character == '_';
    }

    /** @param character a character of the text @return whether a word may continue with it */
    private static boolean isWordPart(char character)
    {
        return Character.isLetterOrDigit(character) || character == '_';
    }
}
