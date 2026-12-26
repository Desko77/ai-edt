/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.junit.Test;

/** Regression tests for unsupported nested addresses in object summaries. */
public class ObjectSummaryToolNestedAddressTest
{
    @Test
    public void nestedAddressProducesAnExplicitUnsupportedAddressRefusal()
    {
        String address = "Catalog.SyntheticCatalog.TabularSection.SyntheticRows"; //$NON-NLS-1$
        ObjectSummaryTool.Target parsed = ObjectSummaryTool.parseTarget(address);
        assertTrue(parsed.ownerFqn, parsed.ownerFqn.equals("Catalog.SyntheticCatalog")); //$NON-NLS-1$
        assertTrue(parsed.nestedTail, parsed.nestedTail.equals("TabularSection.SyntheticRows")); //$NON-NLS-1$
        assertFalse("nested target remains unsupported by object_summary", parsed.isSupported()); //$NON-NLS-1$

        String result = ObjectSummaryTool.unsupportedNestedTarget(address, parsed);
        assertTrue(result, result.contains("Catalog.SyntheticCatalog")); //$NON-NLS-1$
        assertTrue(result, result.contains(address));
        assertTrue(result, result.contains("get_metadata_details")); //$NON-NLS-1$
        assertFalse(result, result.contains("No such object")); //$NON-NLS-1$
        assertFalse(result, result.contains("objectSummary")); //$NON-NLS-1$

        ObjectSummaryTool.Target topLevel = ObjectSummaryTool.parseTarget("Catalog.SyntheticCatalog"); //$NON-NLS-1$
        assertTrue(topLevel.isSupported());
        ObjectSummaryTool.Target module = ObjectSummaryTool.parseTarget("CommonModule.SyntheticModule"); //$NON-NLS-1$
        assertTrue(module.isSupported());
        ObjectSummaryTool.Target unknown = ObjectSummaryTool.parseTarget("UnknownKind.Synthetic.Name"); //$NON-NLS-1$
        assertTrue("an unknown type is not silently reclassified as a nested catalog address", //$NON-NLS-1$
            unknown.isSupported());
    }
}
