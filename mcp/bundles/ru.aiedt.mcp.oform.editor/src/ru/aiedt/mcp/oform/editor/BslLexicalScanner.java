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
 * that is not closed yet is therefore the literal the user has typed so far, and the next call -
 * after the closing quote - reads it as closed. The same is true of a directive whose name is
 * half-typed: nothing is remembered, nothing is carried over.</p>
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
     * A line comment: a doubled slash to the end of its line. The end of line is not part of it,
     * so the line break itself stays uncolored.
     */
    private static int comment(CharSequence text, int start, List<Lexeme> lexemes)
    {
        int end = start;
        while (end < text.length() && text.charAt(end) != '\n' && text.charAt(end) != '\r')
        {
            end++;
        }
        lexemes.add(new Lexeme(Kind.COMMENT, start, end));
        return end;
    }

    /**
     * A string literal: it opens at a quote and closes at the next quote that is not doubled, where
     * two quotes in a row are one quote of the text and not the end of the literal. A literal may
     * run over several lines - BSL continues it with a leading bar - so the search for the closing
     * quote does not stop at a line break. A literal that is not closed yet runs to the end of the
     * text: the rest is what the user has typed, and it is still the literal.
     */
    private static int literal(CharSequence text, int start, List<Lexeme> lexemes)
    {
        int end = start + 1;
        while (end < text.length())
        {
            if (text.charAt(end) != '"')
            {
                end++;
            }
            else if (end + 1 < text.length() && text.charAt(end + 1) == '"')
            {
                end += 2;
            }
            else
            {
                end++;
                break;
            }
        }
        lexemes.add(new Lexeme(Kind.STRING, start, end));
        return end;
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
            if (character != ' ' && character != '\t')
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
