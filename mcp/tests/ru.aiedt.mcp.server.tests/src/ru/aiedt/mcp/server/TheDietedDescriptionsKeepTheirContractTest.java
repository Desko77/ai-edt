/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.OperationContract;
import ru.aiedt.mcp.server.support.OperationParameters;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;

/**
 * The F32 diet shortened descriptions, never declarations and never facts. This holds both
 * halves of that claim: the shortened arguments are still declared with their type,
 * requiredness and default, and what left a schema can still be read through the help of the
 * operation that owns it.
 */
public class TheDietedDescriptionsKeepTheirContractTest
{
    /**
     * One shortened argument: tool, name, type, whether the schema requires it, and a default
     * phrase the description still has to carry when it carried one before the diet.
     */
    private static final String[][] SHORTENED =
    {
        {"cluster_admin", "operation", "string", "false", ""},
        {"code_search", "operation", "string", "true", ""},
        {"config_io", "operation", "string", "true", ""},
        {"diagnostics", "operation", "string", "true", ""},
        {"docs_lookup", "operation", "string", "true", ""},
        {"extension_workshop", "operation", "string", "true", ""},
        {"infobase_admin", "operation", "string", "true", ""},
        {"insights", "operation", "string", "true", ""},
        {"mxl_workshop", "operation", "string", "true", ""},
        {"project_admin", "operation", "string", "true", ""},
        {"security_audit", "operation", "string", "true", ""},
        {"support_registry", "operation", "string", "true", ""},
        {"tag_admin", "operation", "string", "false", ""},
        {"workspace_marks", "operation", "string", "true", ""},
        {"xdto_workshop", "operation", "string", "true", ""},
        {"external_data_source_workshop", "operation", "string", "true", ""},
        {"launch_debugger", "action", "string", "true", ""},
        {"cluster_admin", "topic", "string", "false", ""},
        {"code_search", "topic", "string", "false", ""},
        {"config_io", "topic", "string", "false", ""},
        {"diagnostics", "topic", "string", "false", ""},
        {"docs_lookup", "topic", "string", "false", ""},
        {"extension_workshop", "topic", "string", "false", ""},
        {"infobase_admin", "topic", "string", "false", ""},
        {"insights", "topic", "string", "false", ""},
        {"mxl_workshop", "topic", "string", "false", ""},
        {"project_admin", "topic", "string", "false", ""},
        {"security_audit", "topic", "string", "false", ""},
        {"support_registry", "topic", "string", "false", ""},
        {"tag_admin", "topic", "string", "false", ""},
        {"workspace_marks", "topic", "string", "false", ""},
        {"xdto_workshop", "topic", "string", "false", ""},
        {"external_data_source_workshop", "topic", "string", "false", ""},
        {"launch_debugger", "topic", "string", "false", ""},
        {"edit_metadata", "topic", "string", "false", ""},
        {"cluster_admin", "find", "string", "false", ""},
        {"code_search", "find", "string", "false", ""},
        {"config_io", "find", "string", "false", ""},
        {"diagnostics", "find", "string", "false", ""},
        {"docs_lookup", "find", "string", "false", ""},
        {"edit_form", "find", "string", "false", ""},
        {"infobase_admin", "find", "string", "false", ""},
        {"insights", "find", "string", "false", ""},
        {"launch_debugger", "find", "string", "false", ""},
        {"project_admin", "find", "string", "false", ""},
        {"security_audit", "find", "string", "false", ""},
        {"support_registry", "find", "string", "false", ""},
        {"tag_admin", "find", "string", "false", ""},
        {"workspace_marks", "find", "string", "false", ""},
        {"compare_three_way", "intent", "string", "false", "REPORT (default)"},
        {"validate_query", "describeResult", "boolean", "false", "Default: false"},
        {"config_io", "outputPath", "string", "false", ""},
        {"write_module_source", "source", "string", "false", ""},
        {"write_module_source", "confirmFullReplace", "boolean", "false", ""},
        {"get_form_screenshot", "savePath", "string", "false", ""},
        {"get_form_screenshot", "activePage", "string", "false", ""},
        {"get_form_screenshot", "formPath", "string", "false", ""},
        {"edit_form", "autoGenerateColumns", "boolean", "false", "Default: false"},
        {"edit_form", "hyperlink", "boolean", "false", "Default: false"},
        {"vanessa", "connectionString", "string", "false", ""},
        {"external_object_workshop", "baseProjectName", "string", "false", ""},
        {"external_object_workshop", "targetProjectName", "string", "false", ""},
        {"external_object_workshop", "synonym", "string", "false", ""},
        {"get_mcp_history", "entryId", "string", "false", ""},
        {"infobase_admin", "bypassedCheckIds", "array", "false", ""},
        {"infobase_admin", "applicationId", "string", "false", ""},
        {"infobase_admin", "launchConfigurationName", "string", "false", ""},
        {"infobase_admin", "path", "string", "false", ""},
        {"infobase_admin", "statusOnly", "boolean", "false", "default false"},
        {"diagnostics", "projectName", "string", "false", ""},
        {"project_admin", "projectName", "string", "false", ""},
        {"workspace_marks", "projectName", "string", "false", ""},
    };

    /** The facades whose argument-operation enumeration left the schema for the help catalogue. */
    private static final String[][] CATALOGUED =
    {
        {"cluster_admin", "ClusterAdminFacadeTool"},
        {"code_search", "CodeSearchTool"},
        {"config_io", "ConfigIoFacadeTool"},
        {"diagnostics", "DiagnosticsFacadeTool"},
        {"docs_lookup", "DocsLookupFacadeTool"},
        {"extension_workshop", "ExtensionWorkshopTool"},
        {"infobase_admin", "InfobaseAdminFacadeTool"},
        {"insights", "InsightsFacadeTool"},
        {"mxl_workshop", "MxlWorkshopTool"},
        {"project_admin", "ProjectAdminFacadeTool"},
        {"security_audit", "SecurityAuditFacadeTool"},
        {"support_registry", "SupportRegistryTool"},
        {"tag_admin", "TagAdminFacadeTool"},
        {"workspace_marks", "WorkspaceMarksFacadeTool"},
        {"xdto_workshop", "XdtoWorkshopTool"},
        {"external_data_source_workshop", "ExternalDataSourceWorkshopTool"},
        {"launch_debugger", "LaunchDebuggerTool"},
    };

    @Before
    public void registerEveryTool()
    {
        McpToolCatalog registry = McpToolCatalog.getInstance();
        registry.clear();
        new McpHttpEndpoint().registerTools();
    }

    @After
    public void clearRegistry()
    {
        McpToolCatalog.getInstance().clear();
    }

    @Test
    public void theShortenedArgumentsAreStillDeclaredWithTypeRequirednessAndDefaults()
    {
        for (String[] row : SHORTENED)
        {
            String toolName = row[0];
            String argument = row[1];
            IMcpTool tool = toolNamed(toolName);
            assertNotNull("the tool must still be registered: " + toolName, tool);
            JsonObject schema = JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
            JsonObject properties = schema.getAsJsonObject("properties");
            JsonElement declared = properties.get(argument);
            assertNotNull(toolName + "." + argument + " must stay declared in the schema",
                declared);
            JsonObject property = declared.getAsJsonObject();
            assertEquals(toolName + "." + argument + " lost its type",
                row[2], property.get("type").getAsString());
            assertEquals(toolName + "." + argument + " changed its requiredness",
                Boolean.valueOf("true".equals(row[3])), Boolean.valueOf(isRequired(schema, argument)));
            assertTrue(toolName + "." + argument + " lost its description",
                property.has("description")
                    && !property.get("description").getAsString().trim().isEmpty());
            if (!row[4].isEmpty())
            {
                assertTrue(toolName + "." + argument + " lost the default it named: " + row[4],
                    property.get("description").getAsString().contains(row[4]));
            }
        }
    }

    @Test
    public void helpForTheOperationsStillCarriesWhatLeftTheSchema()
    {
        // The operation enumeration moved from the operation argument to the help catalogue.
        for (String[] pair : CATALOGUED)
        {
            IMcpTool tool = toolNamed(pair[0]);
            assertNotNull("the facade must still be registered: " + pair[0], tool);
            boolean actionTool = "launch_debugger".equals(pair[0]);
            String catalog = textOf(help(tool, actionTool ? "action" : "operation", null));
            assertNotNull("the help catalogue must answer for " + pair[0], catalog);
            for (String operation : OperationParameters.operationsOf(pair[1]))
            {
                if ("help".equals(operation))
                {
                    continue;
                }
                assertTrue(pair[0] + " help catalogue no longer names operation " + operation,
                    catalog.contains(operation));
            }
        }

        // bypassedCheckIds lost its rationale from the schema; the condition the contract of
        // update_database carries still states it, and statusOnly's detail is still answered.
        String update = textOf(help(toolNamed("infobase_admin"), "operation", "update_database"));
        JsonObject updateContract = OperationContract.parseFenced(update);
        assertNotNull("update_database must answer with its contract", updateContract);
        JsonObject bypassed = OperationContract.argument(updateContract, "bypassedCheckIds");
        assertNotNull("the contract must still declare bypassedCheckIds", bypassed);
        String conditions = bypassed.has("conditions")
            ? bypassed.get("conditions").getAsString() : "";
        assertTrue("the moved rationale is not in the update_database contract: " + conditions,
            conditions.contains("not yours to fix") && conditions.contains("bypassedFindings"));
        JsonObject statusOnly = OperationContract.argument(updateContract, "statusOnly");
        assertNotNull("the contract must still declare statusOnly", statusOnly);
        assertTrue("statusOnly lost the rule that a finished result is not consumed",
            statusOnly.get("description").getAsString().contains("NOT consumed"));

        // The per-operation projectName conditions survive in the answers of operations that
        // read them, including the operations the facade handles from its own schema.
        String saveBaseline = textOf(help(toolNamed("diagnostics"), "operation", "save_baseline"));
        assertTrue("save_baseline no longer states the projectName requirement it had",
            saveBaseline.contains("Required for revalidate_objects")
                && saveBaseline.contains("save_baseline"));
        String projectAdmin = textOf(help(toolNamed("project_admin"), "operation", "create_project"));
        assertTrue("create_project lost the requiredness of projectName",
            projectAdmin.toLowerCase(java.util.Locale.ROOT).contains("project name (required"));
        String getTags = textOf(help(toolNamed("workspace_marks"), "operation", "get_tags"));
        assertTrue("get_tags lost the requiredness of projectName",
            getTags.contains("Name of the EDT project (required)")
                || getTags.toLowerCase(java.util.Locale.ROOT).contains("project name (required"));

        // And the facts a delegated operation owns are still in its contract, not only in a
        // schema the client does not receive in tools/list.
        String export = textOf(help(toolNamed("config_io"), "operation",
            "export_database_configuration"));
        assertTrue("the guarded dump lost its overwrite condition", export.contains("overwrite=true"));
        String compare = textOf(help(toolNamed("insights"), "operation", "compare_three_way"));
        assertTrue("compare_three_way lost its irreversible intent", compare.contains("IRREVERSIBLE"));
    }

    private static IMcpTool toolNamed(String name)
    {
        for (IMcpTool candidate : McpToolCatalog.getInstance().getAllTools())
        {
            if (name.equals(candidate.getName()))
            {
                return candidate;
            }
        }
        return null;
    }

    private static boolean isRequired(JsonObject schema, String argument)
    {
        JsonElement required = schema.get("required");
        if (required == null || !required.isJsonArray())
        {
            return false;
        }
        JsonArray names = required.getAsJsonArray();
        for (JsonElement name : names)
        {
            if (name.isJsonPrimitive() && argument.equals(name.getAsString()))
            {
                return true;
            }
        }
        return false;
    }

    private static String help(IMcpTool tool, String selector, String topic)
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put(selector, "help");
        if (topic != null)
        {
            params.put("topic", topic);
        }
        try
        {
            return tool.execute(params);
        }
        catch (RuntimeException | LinkageError thrown)
        {
            return null;
        }
    }

    private static String textOf(String response)
    {
        if (response == null)
        {
            return null;
        }
        String trimmed = response.stripLeading();
        if (!trimmed.startsWith("{"))
        {
            return response;
        }
        try
        {
            JsonElement parsed = JsonParser.parseString(trimmed);
            if (!parsed.isJsonObject())
            {
                return null;
            }
            JsonObject envelope = parsed.getAsJsonObject();
            JsonElement success = envelope.get("success");
            if (success != null && success.isJsonPrimitive() && success.getAsJsonPrimitive().isBoolean()
                && !success.getAsBoolean())
            {
                return null;
            }
            for (String key : new String[] {"text", "help", "message", "body"})
            {
                JsonElement value = envelope.get(key);
                if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString())
                {
                    return value.getAsString();
                }
            }
            return null;
        }
        catch (RuntimeException notJson)
        {
            return null;
        }
    }
}
