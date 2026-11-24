/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import ru.aiedt.mcp.server.toolkit.IMcpTool.ResponseType;

/**
 * Unit tests for {@link ModuleQueryValidator}. Covers the tool metadata, the schema and the
 * required-parameter gates at the top of {@code execute}, which answer before any Eclipse resource
 * is touched. The per-query validation flow needs a live EDT model and is exercised on a live
 * workspace, not here; what is pinned here is the contract a caller builds its request from.
 */
public class ModuleQueryValidatorTest
{
    private static ModuleQueryValidator newTool()
    {
        return new ModuleQueryValidator();
    }

    private static Map<String, String> params(String... pairs)
    {
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2)
        {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    @Test
    public void nameIsValidateModuleQueries()
    {
        assertEquals("validate_module_queries", newTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void responseTypeIsJson()
    {
        assertEquals(ResponseType.JSON, newTool().getResponseType());
    }

    @Test
    public void schemaDeclaresParametersAndRequiredPair()
    {
        String schema = newTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"modulePath\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"methodName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"dcsMode\"")); //$NON-NLS-1$
        assertTrue("projectName and modulePath must both be required", //$NON-NLS-1$
            schema.contains("\"required\":[\"projectName\",\"modulePath\"]")); //$NON-NLS-1$
    }

    @Test
    public void missingProjectNameAnswersAnError()
    {
        String result = newTool().execute(params("modulePath", "CommonModules/M/Module.bsl")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(result);
        assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(result, result.contains("projectName is required")); //$NON-NLS-1$
    }

    @Test
    public void missingModulePathAnswersAnError()
    {
        String result = newTool().execute(params("projectName", "AnyProject")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(result);
        assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(result, result.contains("modulePath is required")); //$NON-NLS-1$
    }

    @Test
    public void theDescriptionNamesAllThreeVerdicts()
    {
        // An agent picks tools by their descriptions. A verdict that is not named here is one the
        // caller cannot distinguish, and the whole point of this tool is telling them apart.
        String description = newTool().getDescription();
        assertTrue(description, description.contains("valid")); //$NON-NLS-1$
        assertTrue(description, description.contains("invalid")); //$NON-NLS-1$
        assertTrue(description, description.contains("notChecked")); //$NON-NLS-1$
    }
}
