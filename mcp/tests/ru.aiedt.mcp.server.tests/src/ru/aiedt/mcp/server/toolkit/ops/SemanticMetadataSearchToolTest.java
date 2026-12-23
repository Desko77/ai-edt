/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;

import ru.aiedt.mcp.server.support.ToolCallScope;

public class SemanticMetadataSearchToolTest
{
    private static final MdClassFactory FACTORY = MdClassFactory.eINSTANCE;

    @Test
    public void alternativesMatchAllWordsInAnyOrderAcrossNameAndSynonym()
    {
        Configuration cfg = FACTORY.createConfiguration();
        Catalog catalog = catalog(cfg, "ВозвратОтПокупателя"); //$NON-NLS-1$
        catalog.getSynonym().put("ru", "Товары клиента"); //$NON-NLS-1$ //$NON-NLS-2$
        Map<String, Object> body = SemanticMetadataSearchTool.searchBody(cfg, "клиента возврат | скидки", null, 5); //$NON-NLS-1$
        assertEquals(1, count(body));
        assertEquals("name+synonym", hits(body).get(0).get("matchField")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void formsAndYoMatchButShortWordsDoNotMatchInsideAnotherWord()
    {
        Configuration cfg = FACTORY.createConfiguration();
        Catalog catalog = catalog(cfg, "Positions"); //$NON-NLS-1$
        catalog.getSynonym().put("ru", "Должность лётного экипажа"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, count(SemanticMetadataSearchTool.searchBody(cfg, "летный экипаж", null, 5))); //$NON-NLS-1$
        assertEquals(0, count(SemanticMetadataSearchTool.searchBody(cfg, "дол", null, 5))); //$NON-NLS-1$
    }

    @Test
    public void aMidWordSubstringStillFindsTheFormerHit()
    {
        Configuration cfg = FACTORY.createConfiguration();
        catalog(cfg, "Скидки"); //$NON-NLS-1$
        assertEquals(1, count(SemanticMetadataSearchTool.searchBody(cfg, "кидк", null, 5))); //$NON-NLS-1$
    }

    @Test
    public void wildcardCharactersAreLiteralAndCommentsAreLast()
    {
        Configuration cfg = FACTORY.createConfiguration();
        catalog(cfg, "One").setComment("Value*?\\ here"); //$NON-NLS-1$ //$NON-NLS-2$
        catalog(cfg, "Two").setComment("ValueXYZ here"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, count(SemanticMetadataSearchTool.searchBody(cfg, "Value*?\\", null, 5))); //$NON-NLS-1$
        Catalog exact = catalog(cfg, "Value"); //$NON-NLS-1$
        exact.setComment("also present"); //$NON-NLS-1$
        List<Map<String, Object>> rows = hits(SemanticMetadataSearchTool.searchBody(cfg, "Value", null, 5)); //$NON-NLS-1$
        assertEquals("Catalog.Value", rows.get(0).get("fqn")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(rows.get(0).containsKey("comment")); //$NON-NLS-1$
        assertEquals("comment", rows.get(2).get("matchField")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void fallbackNamesItsCoverageEvenWithoutHits()
    {
        Configuration cfg = FACTORY.createConfiguration();
        assertEquals("top-level metadata only (EDT search unavailable)", //$NON-NLS-1$
            SemanticMetadataSearchTool.searchBody(cfg, "absent", null, 5).get("scope")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void cancellationBeforeTheFirstObjectDoesNotClaimAbsence()
    {
        var flag = new ToolCallScope.Cancellation();
        flag.cancel("test"); //$NON-NLS-1$
        ToolCallScope.enter(ToolCallScope.forCancellation(flag));
        try
        {
            Configuration cfg = FACTORY.createConfiguration();
            catalog(cfg, "A"); //$NON-NLS-1$
            Map<String, Object> body = SemanticMetadataSearchTool.searchBody(cfg, "none", null, 5); //$NON-NLS-1$
            assertEquals(0, count(body));
            assertEquals(Boolean.TRUE, body.get("incomplete")); //$NON-NLS-1$
            assertTrue(body.containsKey("cancelled")); //$NON-NLS-1$
        }
        finally
        {
            ToolCallScope.exit();
        }
    }

    static Catalog catalog(Configuration cfg, String name)
    {
        Catalog catalog = FACTORY.createCatalog();
        catalog.setName(name);
        cfg.getCatalogs().add(catalog);
        return catalog;
    }

    static int count(Map<String, Object> body)
    {
        return ((Number)body.get("matchCount")).intValue(); //$NON-NLS-1$
    }

    @SuppressWarnings("unchecked") //$NON-NLS-1$
    static List<Map<String, Object>> hits(Map<String, Object> body)
    {
        return (List<Map<String, Object>>)body.get("results"); //$NON-NLS-1$
    }
}
