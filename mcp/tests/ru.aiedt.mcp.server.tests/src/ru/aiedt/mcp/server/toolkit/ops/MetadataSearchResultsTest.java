/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;
import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;

import ru.aiedt.mcp.server.support.BmObjectHelper;

public class MetadataSearchResultsTest
{
    private static final MdClassFactory FACTORY = MdClassFactory.eINSTANCE;

    @Test
    public void synonymAndTabularAttributeResolveToExactlyOneCleanAddress()
    {
        var owner = FACTORY.createCatalog();
        owner.setName("Products"); //$NON-NLS-1$
        var section = FACTORY.createCatalogTabularSection();
        section.setName("Suppliers"); //$NON-NLS-1$
        owner.getTabularSections().add(section);
        var attribute = FACTORY.createTabularSectionAttribute();
        attribute.setName("Price"); //$NON-NLS-1$
        section.getAttributes().add(attribute);
        attribute.getSynonym().put("ru", "Цена"); //$NON-NLS-1$ //$NON-NLS-2$
        var results = new MetadataSearchResults(MetadataSearchQuery.parse("Price | Цена"), "Catalog", 5); //$NON-NLS-1$ //$NON-NLS-2$
        results.accept(MetadataSearchResults.fromModel(attribute, owner));
        results.accept(MetadataSearchResults.fromModel((EObject)attribute.getSynonym().get(0), owner));
        var body = results.finish("Price | Цена", null, null); //$NON-NLS-1$
        assertEquals(1, SemanticMetadataSearchToolTest.count(body));
        String fqn = (String)SemanticMetadataSearchToolTest.hits(body).get(0).get("fqn"); //$NON-NLS-1$
        assertEquals("Catalog.Products.TabularSection.Suppliers.Attribute.Price", fqn); //$NON-NLS-1$
        assertSame(attribute, BmObjectHelper.resolveChildByPath(owner, fqn.split("\\."), 2)); //$NON-NLS-1$
    }

    @Test
    public void predefinedNameIsNotAPseudoAddressAndRanksBelowItsOwner()
    {
        var cfg = FACTORY.createConfiguration();
        var catalog = SemanticMetadataSearchToolTest.catalog(cfg, "Sample"); //$NON-NLS-1$
        var predefined = FACTORY.createCatalogPredefined();
        catalog.setPredefined(predefined);
        var item = FACTORY.createCatalogPredefinedItem();
        item.setName("Sample"); //$NON-NLS-1$
        predefined.getItems().add(item);
        var results = new MetadataSearchResults(MetadataSearchQuery.parse("Sample"), "Catalog", 5); //$NON-NLS-1$ //$NON-NLS-2$
        results.accept(MetadataSearchResults.fromModel(item, catalog));
        results.accept(MetadataSearchResults.fromModel(catalog, catalog));
        var rows = SemanticMetadataSearchToolTest.hits(results.finish("Sample", null, null)); //$NON-NLS-1$
        assertEquals(2, rows.size());
        assertNull(rows.get(0).get("elementName")); //$NON-NLS-1$
        assertEquals("Catalog.Sample", rows.get(1).get("fqn")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Sample", rows.get(1).get("elementName")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void fewOwnersRemainSeparateAndSameOwnerIsCountedOnceInAGroup()
    {
        var r = new MetadataSearchResults(MetadataSearchQuery.parse("Code"), "Catalog", 10); //$NON-NLS-1$ //$NON-NLS-2$
        r.accept(attribute("A", "Code")); //$NON-NLS-1$ //$NON-NLS-2$
        r.accept(attribute("B", "Code")); //$NON-NLS-1$ //$NON-NLS-2$
        r.accept(new MetadataSearchResults.Candidate("Catalog.A.TabularSection.T.Attribute.Code", "Catalog.A", //$NON-NLS-1$ //$NON-NLS-2$
            "Code", "Attribute", 1, List.of(), null, null)); //$NON-NLS-1$ //$NON-NLS-2$
        r.accept(attribute("C", "Code")); //$NON-NLS-1$ //$NON-NLS-2$
        var few = new MetadataSearchResults(MetadataSearchQuery.parse("Code"), "Catalog", 10); //$NON-NLS-1$ //$NON-NLS-2$
        few.accept(attribute("A", "Code")); //$NON-NLS-1$ //$NON-NLS-2$
        few.accept(attribute("B", "Code")); //$NON-NLS-1$ //$NON-NLS-2$
        few.accept(attribute("C", "Code")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(3, SemanticMetadataSearchToolTest.hits(few.finish("Code", null, null)).size()); //$NON-NLS-1$
        r.accept(attribute("D", "Code")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-2$
        var row = SemanticMetadataSearchToolTest.hits(r.finish("Code", null, null)).get(0); //$NON-NLS-1$
        assertEquals(4, row.get("ownerCount")); //$NON-NLS-1$
        assertEquals(List.of("Catalog.A.Attribute.Code", "Catalog.A.TabularSection.T.Attribute.Code", //$NON-NLS-1$ //$NON-NLS-2$
            "Catalog.B.Attribute.Code"), row.get("sampleFqns")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void manyMatchesKeepFullCountAndBestRowsRegardlessOfDeliveryOrder()
    {
        List<MetadataSearchResults.Candidate> input = new ArrayList<>();
        for (int i = 30_000; i > 0; i--)
        {
            String owner = "Item" + i; //$NON-NLS-1$
            input.add(attribute(owner, "Code")); //$NON-NLS-1$
            input.add(attribute(owner, "CodeDetail" + i)); //$NON-NLS-1$
        }
        input.add(new MetadataSearchResults.Candidate("Catalog.Code", "Catalog.Code", "Code", null, 0, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List.of(), null, null));
        // Repeated native name/synonym callbacks and alternative passes are not additional results.
        input.add(attribute("Item10", "Code")); //$NON-NLS-1$ //$NON-NLS-2$
        var forward = collect(input);
        Collections.reverse(input);
        assertEquals(forward, collect(input));
        assertEquals(60_001, SemanticMetadataSearchToolTest.count(forward));
        assertTrue((Boolean)forward.get("truncated")); //$NON-NLS-1$
        var rows = SemanticMetadataSearchToolTest.hits(forward);
        assertEquals("Catalog.Code", rows.get(0).get("fqn")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(30_000, rows.get(1).get("ownerCount")); //$NON-NLS-1$
        assertEquals(3, ((List<?>)rows.get(1).get("sampleFqns")).size()); //$NON-NLS-1$
    }

    @Test
    public void hittingTheIdentityCapMarksTheCountIncomplete()
    {
        var r = new MetadataSearchResults(MetadataSearchQuery.parse("Code"), null, 2, 1); //$NON-NLS-1$
        r.accept(attribute("A", "Code")); //$NON-NLS-1$ //$NON-NLS-2$
        r.accept(attribute("B", "Code")); //$NON-NLS-1$ //$NON-NLS-2$
        var body = r.finish("Code", null, null); //$NON-NLS-1$
        assertEquals(1, SemanticMetadataSearchToolTest.count(body));
        assertEquals(Boolean.TRUE, body.get("incomplete")); //$NON-NLS-1$
        assertEquals("resultCapacity", body.get("stopReason")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static Map<String, Object> collect(List<MetadataSearchResults.Candidate> input)
    {
        var r = new MetadataSearchResults(MetadataSearchQuery.parse("Code"), "Catalog", 2); //$NON-NLS-1$ //$NON-NLS-2$
        input.forEach(r::accept);
        assertTrue(r.retainedRows() <= 2);
        return r.finish("Code", null, null); //$NON-NLS-1$
    }

    private static MetadataSearchResults.Candidate attribute(String owner, String name)
    {
        String ownerFqn = "Catalog." + owner; //$NON-NLS-1$
        return new MetadataSearchResults.Candidate(ownerFqn + ".Attribute." + name, ownerFqn, name, "Attribute", 1, //$NON-NLS-1$ //$NON-NLS-2$
            List.of(), null, null);
    }
}
