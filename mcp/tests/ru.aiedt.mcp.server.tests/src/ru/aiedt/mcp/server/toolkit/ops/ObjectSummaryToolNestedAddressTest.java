/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Method;
import java.util.Map;

import org.junit.Test;

/** Regression tests for unsupported nested addresses in object summaries. */
public class ObjectSummaryToolNestedAddressTest
{
    @Test
    public void nestedAddressParsingPreservesOwnerAndTailWithoutAFalseMissingObject() throws Exception
    {
        String address = "Catalog.SyntheticCatalog.TabularSection.SyntheticRows"; //$NON-NLS-1$
        Method parse = ObjectSummaryTool.class.getDeclaredMethod("parseTarget", String.class); //$NON-NLS-1$
        parse.setAccessible(true);
        Object parsed = parse.invoke(null, address);

        Method owner = parsed.getClass().getDeclaredMethod("ownerFqn"); //$NON-NLS-1$
        Method tail = parsed.getClass().getDeclaredMethod("nestedTail"); //$NON-NLS-1$
        Method supported = parsed.getClass().getDeclaredMethod("isSupported"); //$NON-NLS-1$
        owner.setAccessible(true);
        tail.setAccessible(true);
        supported.setAccessible(true);

        assertEquals("Catalog.SyntheticCatalog", owner.invoke(parsed)); //$NON-NLS-1$
        assertEquals("TabularSection.SyntheticRows", tail.invoke(parsed)); //$NON-NLS-1$
        assertEquals(Boolean.FALSE, supported.invoke(parsed));

        Map<String, String> params = Map.of(
            "projectName", "SyntheticProject", //$NON-NLS-1$ //$NON-NLS-2$
            "objectFqn", address, //$NON-NLS-1$
            "includeReferences", "false", //$NON-NLS-1$ //$NON-NLS-2$
            "includeErrors", "false"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new ObjectSummaryTool().execute(params);
        assertTrue("a missing synthetic project must remain distinct from the nested-address refusal", //$NON-NLS-1$
            result.contains("SyntheticProject")); //$NON-NLS-1$
        assertFalse("unsupported nested address is not evidence that the owner does not exist", //$NON-NLS-1$
            result.contains("No such object: " + address)); //$NON-NLS-1$
    }
}
