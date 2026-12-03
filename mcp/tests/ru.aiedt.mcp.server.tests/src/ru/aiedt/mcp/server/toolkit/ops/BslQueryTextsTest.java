/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import ru.aiedt.mcp.server.toolkit.ops.BslQueryTexts.Recovered;

/**
 * Unit tests for {@link BslQueryTexts}, the pure scanner that recovers query texts from a BSL
 * module snapshot. The scanner reads the module the way the compiler reads it - names in comments
 * and in string literals declare nothing - so every rule below is pinned on module text, with no
 * Eclipse resource behind it.
 */
public class BslQueryTextsTest
{
    private static List<Recovered> scan(String... lines)
    {
        return BslQueryTexts.scan(Arrays.asList(lines));
    }

    /** A literal assigned to the Text property inside a named method is recovered with its place. */
    @Test
    public void aQueryInANamedMethodIsRecoveredWithItsPlace()
    {
        List<Recovered> found = scan(
            "Процедура ПередЗаписью()", //$NON-NLS-1$
            "    Запрос = Новый Запрос;", //$NON-NLS-1$
            "    Запрос.Текст = \"ВЫБРАТЬ ПЕРВЫЕ 1 Ссылка ИЗ Справочник.Номенклатура\";", //$NON-NLS-1$
            "    Возврат;", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertEquals(1, found.size());
        Recovered first = found.get(0);
        assertTrue(first.text, first.text.contains("ВЫБРАТЬ ПЕРВЫЕ 1")); //$NON-NLS-1$
        assertEquals("ПередЗаписью", first.methodName); //$NON-NLS-1$
        assertEquals(3, first.startLine);
        assertEquals(3, first.endLine);
        assertTrue(!first.dynamic);
    }

    /** A module-level literal (no enclosing method) is still recovered, with a null method. */
    @Test
    public void aModuleLevelQueryNamesNoMethod()
    {
        List<Recovered> found = scan("Текст = \"ВЫБРАТЬ 1\";"); //$NON-NLS-1$
        assertEquals(1, found.size());
        assertNull(found.get(0).methodName);
    }

    /** Each independently recoverable query is its own entry, in document order. */
    @Test
    public void moreThanOneQueryIsRecoveredSeparately()
    {
        List<Recovered> found = scan(
            "Функция Две()", //$NON-NLS-1$
            "    Запрос.Текст = \"ВЫБРАТЬ 1\";", //$NON-NLS-1$
            "    Запрос.Текст = \"ВЫБРАТЬ 2\";", //$NON-NLS-1$
            "КонецФункции"); //$NON-NLS-1$
        assertEquals(2, found.size());
        assertTrue(found.get(0).text, found.get(0).text.contains("ВЫБРАТЬ 1")); //$NON-NLS-1$
        assertTrue(found.get(1).text, found.get(1).text.contains("ВЫБРАТЬ 2")); //$NON-NLS-1$
        assertEquals(2, found.get(0).startLine);
        assertEquals(3, found.get(1).startLine);
    }

    /** A multiline literal with | continuation is one query spanning its line range. */
    @Test
    public void aMultilineLiteralIsOneQuerySpanningItsLines()
    {
        List<Recovered> found = scan(
            "Процедура Многострочный()", //$NON-NLS-1$
            "    Запрос.Текст = \"ВЫБРАТЬ", //$NON-NLS-1$
            "        |ИЗ Справочник.Товары", //$NON-NLS-1$
            "        |ГДЕ Ссылка = &Ссылка\";", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertEquals(1, found.size());
        Recovered query = found.get(0);
        assertEquals(2, query.startLine);
        assertEquals(4, query.endLine);
        assertTrue(query.text, query.text.contains("\nИЗ Справочник.Товары")); //$NON-NLS-1$
        assertTrue(query.text, query.text.endsWith("&Ссылка")); //$NON-NLS-1$
    }

    /** A literal that is not a query (does not open with a query keyword) declares no query. */
    @Test
    public void aNonQueryTextLiteralDeclaresNoQuery()
    {
        List<Recovered> found = scan(
            "Процедура Отчет()", //$NON-NLS-1$
            "    ТекстДокумента.Текст = \"произвольный текст, не запрос\";", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertTrue(found.toString(), found.isEmpty());
    }

    /** Dynamically built text is reported as not checked, never silently dropped. */
    @Test
    public void dynamicConstructionIsReportedNotChecked()
    {
        List<Recovered> found = scan(
            "Процедура Динамический(ИмяТаблицы)", //$NON-NLS-1$
            "    Запрос.Текст = \"ВЫБРАТЬ * ИЗ \" + ИмяТаблицы;", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertEquals(1, found.size());
        Recovered dynamic = found.get(0);
        assertTrue(dynamic.dynamic);
        assertNull(dynamic.text);
        assertNotNull(dynamic.reason);
        assertEquals("Динамический", dynamic.methodName); //$NON-NLS-1$
        assertEquals(2, dynamic.startLine);
    }

    /** A wholly computed text (no literal at all) is reported as not checked too. */
    @Test
    public void aComputedTextIsReportedNotChecked()
    {
        List<Recovered> found = scan(
            "Процедура Шаблон()", //$NON-NLS-1$
            "    Текст = СтрШаблон(\"ВЫБРАТЬ * ИЗ %1\", Имя);", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertEquals(1, found.size());
        assertTrue(found.get(0).dynamic);
        assertNull(found.get(0).text);
    }

    /** An assignment inside a string literal or a comment declares nothing. */
    @Test
    public void namesInLiteralsAndCommentsDeclareNothing()
    {
        List<Recovered> found = scan(
            "Процедура Пустая()", //$NON-NLS-1$
            "    Строка = \"Текст = \"\"ВЫБРАТЬ Ложь\"\"\";", //$NON-NLS-1$
            "    // Запрос.Текст = \"ВЫБРАТЬ Ложь\";", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertTrue(found.toString(), found.isEmpty());
    }

    /** An English Text assignment and a lowercase select keyword are both recognized. */
    @Test
    public void englishPropertyAndKeywordsAreRecognized()
    {
        List<Recovered> found = scan(
            "Procedure Eng()", //$NON-NLS-1$
            "    Query.Text = \"select 1\";", //$NON-NLS-1$
            "EndProcedure", //$NON-NLS-1$
            "", //$NON-NLS-1$
            "Function CyrillicCase()", //$NON-NLS-1$
            "    запрос.текст = \"выбрать 2\";", //$NON-NLS-1$
            "EndFunction"); //$NON-NLS-1$
        assertEquals(2, found.size());
        assertEquals("Eng", found.get(0).methodName); //$NON-NLS-1$
        assertEquals("CyrillicCase", found.get(1).methodName); //$NON-NLS-1$
    }

    /** A module whose literal is never closed fails the scan rather than answering a guess. */
    @Test
    public void aBrokenModuleFailsTheScan()
    {
        try
        {
            BslQueryTexts.scan(Arrays.asList("Процедура Сломанная()", //$NON-NLS-1$
                "    Запрос.Текст = \"ВЫБРАТЬ", //$NON-NLS-1$
                "КонецПроцедуры")); //$NON-NLS-1$
            fail("an unclosed literal must fail the scan"); //$NON-NLS-1$
        }
        catch (BslQueryTexts.BrokenModule expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("string literal")); //$NON-NLS-1$
        }
    }

    /** A trailing comment after the closing semicolon does not make a static query dynamic. */
    @Test
    public void aTrailingCommentAfterTheSemicolonKeepsTheQueryStatic()
    {
        List<Recovered> found = scan(
            "Процедура СКомментарием()", //$NON-NLS-1$
            "    Запрос.Текст = \"ВЫБРАТЬ 1\"; // пояснение к запросу", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertEquals(1, found.size());
        Recovered query = found.get(0);
        assertTrue(query.reason, !query.dynamic);
        assertTrue(query.text, query.text.contains("ВЫБРАТЬ 1")); //$NON-NLS-1$
        assertEquals(2, query.startLine);
        assertEquals(2, query.endLine);
    }

    /** A trailing comment on the closing line of a multiline literal keeps the query static. */
    @Test
    public void aTrailingCommentOnAMultilineClosingLineKeepsTheQueryStatic()
    {
        List<Recovered> found = scan(
            "Процедура МногострочныйСКомментарием()", //$NON-NLS-1$
            "    Запрос.Текст = \"ВЫБРАТЬ", //$NON-NLS-1$
            "        |ИЗ Справочник.Товары", //$NON-NLS-1$
            "        |ГДЕ Ссылка = &Ссылка\"; // хвостовой комментарий", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertEquals(1, found.size());
        Recovered query = found.get(0);
        assertTrue(query.reason, !query.dynamic);
        assertEquals(2, query.startLine);
        assertEquals(4, query.endLine);
        assertTrue(query.text, query.text.endsWith("&Ссылка")); //$NON-NLS-1$
    }

    /** An escaped quote inside the literal does not confuse the trailing-comment classification. */
    @Test
    public void anEscapedQuoteBeforeATrailingCommentKeepsTheQueryStatic()
    {
        List<Recovered> found = scan(
            "Процедура КавычкиСКомментарием()", //$NON-NLS-1$
            "    Запрос.Текст = \"ВЫБРАТЬ Т.Наименование ИЗ Справочник.Товары КАК Т ГДЕ Т.Наименование = \"\"х\"\"\"; // комментарий", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertEquals(1, found.size());
        assertTrue(found.get(0).reason, !found.get(0).dynamic);
        assertNotNull(found.get(0).text);
    }

    /**
     * An escaped pair is masked twice, so the skeleton stays as long as the line and the closing
     * column of a literal that ends the line still lands inside it.
     */
    @Test
    public void anEscapedQuoteAtTheEndOfTheLineKeepsTheClosingColumn()
    {
        List<Recovered> found = scan(
            "Процедура КавычкиВКонце()", //$NON-NLS-1$
            "    Запрос.Текст = \"ВЫБРАТЬ \"\"А\"\"\";", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertEquals(1, found.size());
        Recovered query = found.get(0);
        assertTrue(query.reason, !query.dynamic);
        assertTrue(query.text, query.text.contains("\"А\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(2, query.startLine);
        assertEquals(2, query.endLine);
    }

    /** Escaped quotes inside the literal do not hide a code tail that follows it. */
    @Test
    public void anEscapedQuoteDoesNotHideCodeAfterTheLiteral()
    {
        List<Recovered> found = scan(
            "Процедура КавычкиСКонкатенацией(ИмяТаблицы)", //$NON-NLS-1$
            "    Запрос.Текст = \"ВЫБРАТЬ \"\"А\"\" ИЗ \" + ИмяТаблицы;", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertEquals(1, found.size());
        Recovered dynamic = found.get(0);
        assertTrue(dynamic.dynamic);
        assertNull(dynamic.text);
    }

    /** A literal glued to more code stays dynamic even when a comment trails the line. */
    @Test
    public void aDynamicConcatenationWithATrailingCommentStaysDynamic()
    {
        List<Recovered> found = scan(
            "Процедура ДинамическийСКомментарием(ИмяТаблицы)", //$NON-NLS-1$
            "    Запрос.Текст = \"ВЫБРАТЬ * ИЗ \" + ИмяТаблицы; // собран в коде", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertEquals(1, found.size());
        Recovered dynamic = found.get(0);
        assertTrue(dynamic.dynamic);
        assertNull(dynamic.text);
        assertNotNull(dynamic.reason);
    }

    /** An escaped quote inside a query literal does not end the literal. */
    @Test
    public void anEscapedQuoteDoesNotEndTheLiteral()
    {
        List<Recovered> found = scan(
            "Процедура Кавычки()", //$NON-NLS-1$
            "    Запрос.Текст = \"ВЫБРАТЬ Т.Наименование ИЗ Справочник.Товары КАК Т ГДЕ Т.Наименование = \"\"х\"\"\";", //$NON-NLS-1$
            "КонецПроцедуры"); //$NON-NLS-1$
        assertEquals(1, found.size());
        assertTrue(found.get(0).text, found.get(0).text.contains("=\"\"х\"\"") //$NON-NLS-1$
            || found.get(0).text.contains("\"х")); //$NON-NLS-1$
    }
}
