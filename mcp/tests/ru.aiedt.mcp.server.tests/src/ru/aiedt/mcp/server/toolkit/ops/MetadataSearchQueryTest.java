/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.List;

import org.junit.Test;

public class MetadataSearchQueryTest
{
    @Test
    public void eachAlternativeUsesOnlyItsMostSelectivePrefix()
    {
        assertEquals(List.of("кли?нт", "кидк"), //$NON-NLS-1$ //$NON-NLS-2$
            MetadataSearchQuery.parse(" возврат | от клиента | кидк ").nativePatterns().subList(1, 3)); //$NON-NLS-1$
        assertEquals(List.of("экипаж"), MetadataSearchQuery.parse("лётный экипаж").nativePatterns()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("товар"), MetadataSearchQuery.parse("ё еееее товары").nativePatterns()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("товар"), MetadataSearchQuery.parse("товар|товары").nativePatterns()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test(expected = IllegalArgumentException.class)
    public void emptyAlternativesDoNotStartAnUnfilteredSearch()
    {
        MetadataSearchQuery.parse(" | "); //$NON-NLS-1$
    }

    @Test
    public void formsUseAConservativePrefixAndDoNotEquateUnrelatedWords()
    {
        assertEquals("летн", MetadataSearchQuery.stem("летного")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("летн", MetadataSearchQuery.stem("летный")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("экипаж", MetadataSearchQuery.stem("экипажа")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("от", MetadataSearchQuery.stem("от")); //$NON-NLS-1$ //$NON-NLS-2$
        var query = MetadataSearchQuery.parse("возврат от"); //$NON-NLS-1$
        assertNull(query.match("ВозвратОтходов", List.of("возврат отходов"), null)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void fullPhrasesRankAheadOfUnorderedWordsAndForms()
    {
        var query = MetadataSearchQuery.parse("летный экипаж"); //$NON-NLS-1$
        assertEquals(MetadataSearchQuery.Rank.PHRASE,
            query.match("A", List.of("Должность летный экипаж"), null).rank()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(MetadataSearchQuery.Rank.WORDS,
            query.match("A", List.of("Экипаж опытный летный"), null).rank()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(MetadataSearchQuery.Rank.FORMS,
            query.match("A", List.of("Должность лётного экипажа"), null).rank()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void userWildcardsNeverBecomeSearchOperators()
    {
        var literal = MetadataSearchQuery.parse("A*?\\Z"); //$NON-NLS-1$
        assertEquals(List.of("a"), literal.nativePatterns()); //$NON-NLS-1$
        assertNull(literal.match("AXXXZ", List.of(), null)); //$NON-NLS-1$
        assertEquals(MetadataSearchQuery.Rank.COMMENT, literal.match("A", List.of(), "A*?\\Z").rank()); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
