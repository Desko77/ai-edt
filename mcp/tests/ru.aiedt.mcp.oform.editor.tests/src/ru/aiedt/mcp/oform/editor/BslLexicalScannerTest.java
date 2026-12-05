/**
 * AI-EDT Ordinary Form Editor - Tests
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * What the module tab colors and what it must not: keywords in either language only as whole
 * language tokens, comments and strings by their own lexical rules, and directives only where the
 * language puts them. The scanner reads the text alone and keeps no state between calls, so an
 * unfinished edit is simply the text the user has typed so far.
 */
public class BslLexicalScannerTest
{
    /** A Russian keyword is a keyword whatever its case, and the identifier that carries it is not. */
    @Test
    public void russianKeywordsAreWholeLanguageTokens()
    {
        assertEquals("KEYWORD", style("Процедура Тест()", 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("KEYWORD", style("пРОЦЕДУРА Тест()", 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("TEXT", style("Процедура1 = 2;", 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("TEXT", style("Имя = 1;", 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("TEXT", style("Значение = 1;", 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("KEYWORD", style("КонецПроцедуры", 0)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** An English keyword is the same token as its Russian counterpart. */
    @Test
    public void englishKeywordsAreWholeLanguageTokens()
    {
        assertEquals("KEYWORD", style("Procedure Test()", 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("KEYWORD", style("procedure Test()", 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("KEYWORD", style("EndProcedure", 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("KEYWORD", style("Then", 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("TEXT", style("ProcedureX()", 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("TEXT", style("forEach = 1;", 0)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("TEXT", style("notable = 1;", 0)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A line comment runs to the end of its line and stops there. */
    @Test
    public void aLineCommentDoesNotLeaveItsLine()
    {
        String text = "А = 1; // комментарий Если\nБ = 2;"; //$NON-NLS-1$

        assertEquals("COMMENT", style(text, text.indexOf("//"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("COMMENT", style(text, text.indexOf("Если"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("TEXT", style(text, text.indexOf("Б"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A comment marker inside a string opens no comment, and a keyword there is no keyword. */
    @Test
    public void aStringKeepsItsCommentMarkersAndKeywords()
    {
        String text = "А = \"// не комментарий Если\";"; //$NON-NLS-1$
        int close = text.indexOf("\";"); //$NON-NLS-1$

        assertEquals("STRING", style(text, text.indexOf('"'))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("STRING", style(text, text.indexOf("//"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("STRING", style(text, text.indexOf("Если"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("STRING", style(text, close)); //$NON-NLS-1$
        assertEquals("TEXT", style(text, close + 1)); //$NON-NLS-1$
    }

    /** A doubled quote is a quote inside the literal, not two boundaries. */
    @Test
    public void aDoubledQuoteStaysInsideOneString()
    {
        String text = "А = \"он сказал \"\"да\"\" и // всё\"; Б = 2;"; //$NON-NLS-1$
        int end = text.lastIndexOf('"'); //$NON-NLS-1$

        assertEquals("STRING", style(text, text.indexOf('"'))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("STRING", style(text, text.indexOf("да"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("STRING", style(text, text.indexOf("//"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("STRING", style(text, end)); //$NON-NLS-1$
        assertEquals("TEXT", style(text, text.indexOf(';', end))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A BSL literal may continue on the next line, with LF and with CRLF. */
    @Test
    public void aMultilineStringIsOneLiteralWithEitherLineEnding()
    {
        for (String ending : new String[] { "\n", "\r\n" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String text = "А = \"первая" + ending + "|вторая\"; Б = 2;"; //$NON-NLS-1$ //$NON-NLS-2$
            int continuation = text.indexOf("|вторая"); //$NON-NLS-1$

            assertEquals("STRING", style(text, continuation)); //$NON-NLS-1$
            assertEquals("STRING", style(text, continuation + 3)); //$NON-NLS-1$
            assertEquals("TEXT", style(text, text.indexOf("Б"))); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** A pragma at the start of a line is a directive; an ampersand inside an expression is not. */
    @Test
    public void aDirectiveIsRecognizedOnlyWhereTheLanguagePutsIt()
    {
        String source = "&НаКлиенте\nПроцедура Тест()\nКонецПроцедуры"; //$NON-NLS-1$

        assertEquals("DIRECTIVE", style(source, 0)); //$NON-NLS-1$
        assertEquals("DIRECTIVE", style(source, 1)); //$NON-NLS-1$
        assertEquals("KEYWORD", style(source, source.indexOf("Процедура"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("DIRECTIVE", style("\t&НаСервере", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("TEXT", style("А = 1 & 2;", 6)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("TEXT", style("&", 0)); //$NON-NLS-1$
    }

    /** A directive is the ampersand or the number sign with the name that follows it. */
    @Test
    public void aDirectiveCarriesItsNameAndStopsBeforeTheParameters()
    {
        String pragma = "\t&Перед(\"ПриЗаписи\")"; //$NON-NLS-1$
        assertEquals("DIRECTIVE", style(pragma, 1)); //$NON-NLS-1$
        assertEquals("DIRECTIVE", style(pragma, pragma.indexOf("Перед"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("TEXT", style(pragma, pragma.indexOf('('))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("STRING", style(pragma, pragma.indexOf('"') + 1)); //$NON-NLS-1$ //$NON-NLS-2$

        String preprocessor = "#Если Сервер Тогда\n#КонецЕсли"; //$NON-NLS-1$
        assertEquals("DIRECTIVE", style(preprocessor, 0)); //$NON-NLS-1$
        assertEquals("DIRECTIVE", style(preprocessor, 1)); //$NON-NLS-1$
        assertEquals("TEXT", style(preprocessor, preprocessor.indexOf("Сервер"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("KEYWORD", style(preprocessor, preprocessor.indexOf("Тогда"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("DIRECTIVE", style(preprocessor, preprocessor.indexOf("#КонецЕсли"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** An unfinished literal is the literal the user has so far; it recolors once it is closed. */
    @Test
    public void anUnfinishedLiteralIsStillTheUsersText()
    {
        String unfinished = "А = \"не закрыта\nПроцедура"; //$NON-NLS-1$
        assertEquals("STRING", style(unfinished, unfinished.indexOf('"'))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("STRING", style(unfinished, unfinished.indexOf("Процедура"))); //$NON-NLS-1$ //$NON-NLS-2$

        String closed = unfinished + "\"; Б = 2;"; //$NON-NLS-1$
        assertEquals("STRING", style(closed, closed.indexOf("\";"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("TEXT", style(closed, closed.indexOf("Б"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("TEXT", style(closed, closed.indexOf("2"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A directive typed one character at a time becomes one when its name starts. */
    @Test
    public void anUnfinishedDirectiveGainsItsStyleWithItsName()
    {
        assertEquals("TEXT", style("&", 0)); //$NON-NLS-1$
        assertEquals("DIRECTIVE", style("&Н", 0)); //$NON-NLS-1$
        assertEquals("DIRECTIVE", style("&На", 0)); //$NON-NLS-1$
        assertEquals("DIRECTIVE", style("#Е", 0)); //$NON-NLS-1$
    }

    /** The scan covers exactly the text it was given. */
    @Test
    public void everyRunLiesInsideTheText()
    {
        String text = "&НаКлиенте\nПроцедура Тест()\n\t// note\n\tА = \"x\";\nКонецПроцедуры\n"; //$NON-NLS-1$
        for (BslLexicalScanner.Lexeme lexeme : BslLexicalScanner.scan(text))
        {
            assertTrue(lexeme.start() >= 0 && lexeme.end() <= text.length());
            assertTrue(lexeme.start() < lexeme.end());
        }
    }

    /** The kind the text at an offset carries, or TEXT when no run covers it. */
    private static String style(String text, int offset)
    {
        for (BslLexicalScanner.Lexeme lexeme : BslLexicalScanner.scan(text))
        {
            if (offset >= lexeme.start() && offset < lexeme.end())
            {
                return lexeme.kind().name();
            }
        }
        return "TEXT"; //$NON-NLS-1$
    }
}
