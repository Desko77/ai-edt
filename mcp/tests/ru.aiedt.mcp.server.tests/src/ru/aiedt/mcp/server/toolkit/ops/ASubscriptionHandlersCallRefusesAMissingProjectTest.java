/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * {@code insights operation=subscription_handlers} is answered by the facade itself. A call that
 * names no open project refuses before it can report an empty match list.
 */
public class ASubscriptionHandlersCallRefusesAMissingProjectTest
{
    @Test
    public void aMissingProjectIsARefusalNotAnEmptyMatchList()
    {
        Map<String, String> params = new HashMap<>();
        params.put("operation", "subscription_handlers"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("projectName", "no-such-project"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("metadataType", "Catalog"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectFqn", "Catalog.Products"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("methodName", "BeforeWrite"); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject answer = JsonParser.parseString(new InsightsFacadeTool().execute(params))
            .getAsJsonObject();

        assertFalse(answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(answer.get("error").getAsString().contains("no-such-project")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answer.has("matches")); //$NON-NLS-1$
    }
}
