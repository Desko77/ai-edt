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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.OperationContract;
import ru.aiedt.mcp.server.support.OperationParameters;
import ru.aiedt.mcp.server.support.UnreadArguments;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;

/**
 * An operation's help is a contract read from the live schema and the derived operation map, not
 * a hand-written list beside them. This sweeps every catalogued operation through the real tool
 * call and checks the structured contract against the schema it says it came from.
 */
public class OperationHelpMatchesTheSchemaTest
{
    /** An operation in a facade's own catalogue, written `- **name** - ...`. */
    private static final Pattern CATALOGUED = Pattern.compile("\\*\\*([a-z0-9_]+)\\*\\*");

    private McpToolCatalog registry;

    @Before
    public void registerEveryTool()
    {
        registry = McpToolCatalog.getInstance();
        registry.clear();
        new McpHttpEndpoint().registerTools();
    }

    @After
    public void clearRegistry()
    {
        registry.clear();
    }

    private static Map<String, String> params(String operation, String topic)
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("operation", operation);
        if (topic != null)
        {
            params.put("topic", topic);
        }
        return params;
    }

    private static String answer(IMcpTool tool, String operation, String topic)
    {
        try
        {
            return tool.execute(params(operation, topic));
        }
        catch (RuntimeException | LinkageError thrown)
        {
            return null;
        }
    }

    private static String help(IMcpTool tool, String topic)
    {
        return answer(tool, "help", topic);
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

    private static String normalized(String name)
    {
        return name.replace("_", "").toLowerCase(java.util.Locale.ROOT);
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
            JsonObject envelope = JsonParser.parseString(trimmed).getAsJsonObject();
            for (String key : new String[] {"text", "help", "message", "body"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {
                JsonElement value = envelope.get(key);
                if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString())
                {
                    return value.getAsString();
                }
            }
        }
        catch (RuntimeException notJson)
        {
            // Not an envelope after all; fall through to the raw answer.
        }
        return response;
    }

    private static List<String> cataloguedOperations(IMcpTool tool)
    {
        List<String> operations = new ArrayList<>();
        String catalog = textOf(help(tool, null));
        if (catalog == null || !catalog.contains("# " + tool.getName()))
        {
            return operations;
        }
        List<String> recorded = OperationParameters.operationsOf(tool.getClass().getSimpleName());
        Set<String> known = new LinkedHashSet<>();
        for (String name : recorded)
        {
            known.add(normalized(name));
        }
        Matcher offered = CATALOGUED.matcher(catalog);
        while (offered.find())
        {
            String candidate = offered.group(1);
            if ("help".equals(candidate) || operations.contains(candidate))
            {
                continue;
            }
            // A facade whose help lists parameter names in bold too would otherwise have those
            // read as operations. When the derived map knows the facade, only a name that matches
            // one of its operations is an operation.
            if (!known.isEmpty() && !known.contains(normalized(candidate)))
            {
                continue;
            }
            operations.add(candidate);
        }
        return operations;
    }

    private static List<IMcpTool> cataloguedFacades()
    {
        List<IMcpTool> facades = new ArrayList<>();
        for (IMcpTool tool : McpToolCatalog.getInstance().getAllTools())
        {
            if (!cataloguedOperations(tool).isEmpty())
            {
                facades.add(tool);
            }
        }
        return facades;
    }

    @Test
    public void everyCataloguedOperationAnswersWithAContractThatAgreesWithItsSchema()
    {
        List<String> missing = new ArrayList<>();
        List<String> drifted = new ArrayList<>();
        int judged = 0;
        for (IMcpTool facade : cataloguedFacades())
        {
            for (String operation : cataloguedOperations(facade))
            {
                String response = textOf(help(facade, operation));
                JsonObject contract = OperationContract.parseFenced(response);
                if (contract == null)
                {
                    missing.add(facade.getName() + " topic=" + operation
                        + " answered without a structured contract");
                    continue;
                }
                JsonElement source = contract.get("source");
                String schemaOwner = source != null && source.isJsonObject()
                    ? stringOf(source.getAsJsonObject(), "schema") : null;
                if (schemaOwner != null && schemaOwner.endsWith(".getInputSchema()"))
                {
                    schemaOwner = schemaOwner.substring(0,
                        schemaOwner.length() - ".getInputSchema()".length());
                }
                IMcpTool owner = schemaOwner == null ? null : toolNamed(schemaOwner);
                if (owner == null)
                {
                    missing.add(facade.getName() + " topic=" + operation
                        + " names no tool whose schema can be resolved: " + schemaOwner);
                    continue;
                }
                List<String> problems = OperationContract.disagreements(owner.getInputSchema(), contract);
                if (!problems.isEmpty())
                {
                    drifted.add(facade.getName() + " topic=" + operation + ": "
                        + String.join("; ", problems));
                }
                String argumentSource = source != null && source.isJsonObject()
                    ? stringOf(source.getAsJsonObject(), "arguments") : null;
                if (argumentSource != null && argumentSource.startsWith("schema/operation-parameters.tsv#"))
                {
                    String row = argumentSource.substring("schema/operation-parameters.tsv#".length());
                    int colon = row.indexOf(':');
                    if (colon > 0)
                    {
                        Set<String> read = new LinkedHashSet<>(
                            OperationParameters.of(row.substring(0, colon), row.substring(colon + 1)));
                        Set<String> listed = argumentNames(contract);
                        if (!read.equals(listed))
                        {
                            drifted.add(facade.getName() + " topic=" + operation
                                + " lists " + listed + " and the operation map says " + read);
                        }
                    }
                }
                judged++;
            }
        }
        assertTrue("the sweep must have judged at least one facade operation", judged > 10); //$NON-NLS-1$
        assertTrue("these operations answered no contract:\n  " + String.join("\n  ", missing), //$NON-NLS-1$ //$NON-NLS-2$
            missing.isEmpty());
        assertTrue("these contracts disagree with the schema or the operation map:\n  " //$NON-NLS-1$
            + String.join("\n  ", drifted), drifted.isEmpty());
    }

    private static List<String> spellings(String operation)
    {
        List<String> out = new ArrayList<>();
        out.add(operation);
        String[] parts = operation.split("_");
        StringBuilder camel = new StringBuilder(parts[0]);
        for (int i = 1; i < parts.length; i++)
        {
            if (!parts[i].isEmpty())
            {
                camel.append(Character.toUpperCase(parts[i].charAt(0))).append(parts[i].substring(1));
            }
        }
        if (!camel.toString().equals(operation))
        {
            out.add(camel.toString());
        }
        return out;
    }

    private static String stringOf(JsonObject object, String member)
    {
        JsonElement value = object == null ? null : object.get(member);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    private static Set<String> argumentNames(JsonObject contract)
    {
        Set<String> names = new LinkedHashSet<>();
        JsonElement arguments = contract.get("arguments");
        if (arguments != null && arguments.isJsonArray())
        {
            for (JsonElement entry : arguments.getAsJsonArray())
            {
                if (entry.isJsonObject())
                {
                    String name = stringOf(entry.getAsJsonObject(), "name");
                    if (name != null)
                    {
                        names.add(name);
                    }
                }
            }
        }
        return names;
    }

    /**
     * The largest facade has its own envelope. Its operation topic is the contract the gate checks
     * against: every name the real UnreadArguments gate accepts is in the contract, and no name
     * outside it is promised.
     */
    @Test
    public void theEditMetadataOperationContractMatchesTheRealUnreadArgumentsGate()
    {
        IMcpTool metadata = toolNamed("edit_metadata");
        assertNotNull("edit_metadata must be registered", metadata);
        String response = help(metadata, "create_object");
        JsonObject envelope = JsonParser.parseString(response).getAsJsonObject();
        assertTrue("help must stay a successful JSON answer: " + response,
            !envelope.has("success") || envelope.get("success").getAsBoolean());
        JsonObject contract = envelope.getAsJsonObject("contract");
        assertNotNull("the JSON envelope must carry the structured contract: " + response, contract);
        assertNotNull("the readable text must still be there: " + response, envelope.get("text"));
        assertEquals("the embedded block and the envelope carry one contract",
            contract, OperationContract.parseFenced(envelope.get("text").getAsString()));
        Set<String> contractArguments = argumentNames(contract);
        Set<String> acceptedByGate = new LinkedHashSet<>(
            UnreadArguments.readBy("EditMetadataTool", "create_object"));
        assertEquals("the contract must list exactly what the real gate accepts, no more and no "
            + "less, or a caller builds a call the gate refuses or omits an argument it takes",
            acceptedByGate, contractArguments);
        assertTrue("the text still names each accepted argument: " + envelope.get("text").getAsString(),
            envelope.get("text").getAsString().contains("projectName"));
    }

    @Test
    public void aTypoedEditMetadataTopicIsRefusedWithTheClosestOperation()
    {
        IMcpTool metadata = toolNamed("edit_metadata");
        assertNotNull("edit_metadata must be registered", metadata);
        String response = help(metadata, "creat_object");
        JsonObject envelope = JsonParser.parseString(response).getAsJsonObject();
        assertFalse("an unknown topic is a refusal, not a success", envelope.get("success").getAsBoolean());
        String error = envelope.get("error").getAsString();
        assertTrue(error, error.contains("Unknown topic"));
        assertTrue("the refusal must suggest the nearest operation: " + error,
            error.contains("create_object"));
    }

    @Test
    public void everyFacadesCatalogListsEveryOperationTheMapDerives()
    {
        List<String> missing = new ArrayList<>();
        int judgedFacades = 0;
        for (IMcpTool tool : McpToolCatalog.getInstance().getAllTools())
        {
            String facadeClass = tool.getClass().getSimpleName();
            if (!OperationParameters.recordsFacade(facadeClass))
            {
                continue;
            }
            String catalog = textOf(help(tool, null));
            if (catalog == null || !catalog.contains("# " + tool.getName()))
            {
                continue;
            }
            List<String> operations = OperationParameters.operationsOf(facadeClass);
            if (operations.isEmpty())
            {
                continue;
            }
            judgedFacades++;
            for (String operation : operations)
            {
                if ("help".equals(operation))
                {
                    continue;
                }
                boolean named = false;
                for (String spelling : spellings(operation))
                {
                    Pattern token = Pattern.compile("(?<![a-z0-9_])" + Pattern.quote(spelling)
                        + "(?![a-z0-9_])");
                    named |= token.matcher(catalog).find();
                }
                if (!named)
                {
                    missing.add(tool.getName() + " catalog does not name " + operation);
                }
            }
        }
        assertTrue("the catalog sweep judged no facade, which proves nothing", judgedFacades >= 5);
        assertTrue("a facade's general catalog must list every operation its dispatch table "
            + "offers:\n  " + String.join("\n  ", missing), missing.isEmpty());
    }
}
