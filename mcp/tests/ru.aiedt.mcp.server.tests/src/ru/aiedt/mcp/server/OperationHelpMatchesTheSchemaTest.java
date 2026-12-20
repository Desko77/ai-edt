/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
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

    /** Whether an answer is this tool's own general catalog, headed with its name. */
    private static boolean isCatalogOf(IMcpTool tool, String catalog)
    {
        if (catalog == null)
        {
            return false;
        }
        String trimmed = catalog.stripLeading();
        return trimmed.startsWith("# " + tool.getName()) //$NON-NLS-1$
            || trimmed.startsWith(tool.getName() + " - "); //$NON-NLS-1$
    }

    private static List<String> cataloguedOperations(IMcpTool tool)
    {
        List<String> operations = new ArrayList<>();
        String catalog = textOf(help(tool, null));
        if (!isCatalogOf(tool, catalog))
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
        if (operations.isEmpty() && !recorded.isEmpty() && declaresTopic(tool))
        {
            // These facades draw their catalog as plain operation names rather than as bold
            // bullets. The operation map is what the catalog is checked against; a name it lists
            // and the catalog names is an operation topic the help must answer.
            for (String name : recorded)
            {
                if (!"help".equals(name) && namesOperation(catalog, name) //$NON-NLS-1$
                    && !operations.contains(name))
                {
                    operations.add(name);
                }
            }
        }
        return operations;
    }

    /** Whether the tool's schema declares the help-topic argument. */
    private static boolean declaresTopic(IMcpTool tool)
    {
        try
        {
            JsonElement parsed = JsonParser.parseString(tool.getInputSchema());
            if (!parsed.isJsonObject())
            {
                return false;
            }
            JsonElement properties = parsed.getAsJsonObject().get("properties"); //$NON-NLS-1$
            return properties != null && properties.isJsonObject()
                && properties.getAsJsonObject().has("topic"); //$NON-NLS-1$
        }
        catch (RuntimeException notJson)
        {
            return false;
        }
    }

    /** Whether the catalog names one operation, in either spelling the dispatcher accepts. */
    private static boolean namesOperation(String catalog, String operation)
    {
        for (String spelling : spellings(operation))
        {
            Pattern token = Pattern.compile("(?<![a-z0-9_])" + Pattern.quote(spelling) //$NON-NLS-1$
                + "(?![a-z0-9_])"); //$NON-NLS-1$
            if (token.matcher(catalog).find())
            {
                return true;
            }
        }
        return false;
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
        Map<String, Integer> judgedByFacade = new LinkedHashMap<>();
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
                    // Every contract built from the operation map must keep the rule that round 2
                    // established: requiredness for one operation is not derived, and an argument
                    // must not be advertised as optional because the union schema does not require
                    // it for the whole call.
                    if (!OperationContract.REQUIREDNESS_NOT_DERIVED.equals(
                        stringOf(contract, "requiredness")))
                    {
                        drifted.add(facade.getName() + " topic=" + operation
                            + " was built from the operation map but does not say requiredness was "
                            + "not derived for the operation");
                    }
                    if (!contract.has("schemaRequires") || !contract.has("requirednessNote"))
                    {
                        drifted.add(facade.getName() + " topic=" + operation
                            + " does not say what the schema requires or why per-operation "
                            + "requiredness is open");
                    }
                    JsonElement arguments = contract.get("arguments");
                    if (arguments != null && arguments.isJsonArray())
                    {
                        for (JsonElement entry : arguments.getAsJsonArray())
                        {
                            JsonObject argument = entry.getAsJsonObject();
                            if (argument.has("required"))
                            {
                                drifted.add(facade.getName() + " topic=" + operation
                                    + " states required on " + stringOf(argument, "name")
                                    + " although per-operation requiredness is not derived");
                            }
                        }
                    }
                }
                judged++;
                Integer previous = judgedByFacade.get(facade.getName());
                judgedByFacade.put(facade.getName(),
                    Integer.valueOf(previous == null ? 1 : previous.intValue() + 1));
            }
        }
        // One facade with many operations can hide that another facade's topics were barely
        // judged. These floors are the recorded operation counts of the contracts that gained an
        // operation topic or a stricter answer; a facade dropping below its floor is a lost
        // contract, not a cheaper one.
        Map<String, Integer> atLeast = new LinkedHashMap<>();
        atLeast.put("edit_metadata", Integer.valueOf(167)); //$NON-NLS-1$
        atLeast.put("dcs_workshop", Integer.valueOf(75)); //$NON-NLS-1$
        atLeast.put("mxl_workshop", Integer.valueOf(19)); //$NON-NLS-1$
        atLeast.put("xdto_workshop", Integer.valueOf(8)); //$NON-NLS-1$
        atLeast.put("external_data_source_workshop", Integer.valueOf(6)); //$NON-NLS-1$
        atLeast.put("extension_workshop", Integer.valueOf(21)); //$NON-NLS-1$
        for (Map.Entry<String, Integer> floor : atLeast.entrySet())
        {
            Integer count = judgedByFacade.get(floor.getKey());
            assertTrue("the sweep must have judged at least " + floor.getValue() + " operation "
                + "topics of " + floor.getKey() + ", judged per facade: " + judgedByFacade,
                count != null && count.intValue() >= floor.getValue().intValue());
        }
        assertTrue("the sweep must have judged the catalogued operations of every facade, judged "
            + judged, judged > 100);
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
        assertEquals("requiredness for one operation was not derived from the union schema",
            OperationContract.REQUIREDNESS_NOT_DERIVED, stringOf(contract, "requiredness"));
        JsonObject objectType = OperationContract.argument(contract, "objectType");
        assertNotNull("create_object's argument contract must name objectType", objectType);
        assertFalse("objectType is required by the handler and must not be advertised as optional",
            objectType.has("required"));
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
    public void theFourNewHelpTopicsAnswerWithAContract()
    {
        String[][] pairs = {
            {"dcs_workshop", "add_dataset"}, //$NON-NLS-1$ //$NON-NLS-2$
            {"mxl_workshop", "set_cell"}, //$NON-NLS-1$ //$NON-NLS-2$
            {"xdto_workshop", "remove_object_type"}, //$NON-NLS-1$ //$NON-NLS-2$
            {"external_data_source_workshop", "add_table"}}; //$NON-NLS-1$ //$NON-NLS-2$
        for (String[] pair : pairs)
        {
            IMcpTool facade = toolNamed(pair[0]);
            assertNotNull("the facade must be registered: " + pair[0], facade);
            JsonObject contract = OperationContract.parseFenced(textOf(help(facade, pair[1])));
            assertNotNull(pair[0] + " topic=" + pair[1] + " must answer with a contract", contract);
            assertEquals(pair[1], stringOf(contract, "operation"));
            assertEquals("a map contract does not claim per-operation requiredness",
                OperationContract.REQUIREDNESS_NOT_DERIVED, stringOf(contract, "requiredness"));
            List<String> problems = OperationContract.disagreements(facade.getInputSchema(), contract);
            assertTrue(pair[0] + " topic=" + pair[1] + " disagrees with its schema: "
                + String.join("; ", problems), problems.isEmpty());
        }
    }

    @Test
    public void theDcsParametersContractKeepsTheSelectorsRequirednessAndLeavesPerOperationRequirednessOpen()
    {
        IMcpTool dcs = toolNamed("dcs_workshop");
        assertNotNull("dcs_workshop must be registered", dcs); //$NON-NLS-1$
        String response = textOf(help(dcs, "parameters")); //$NON-NLS-1$
        JsonObject contract = OperationContract.parseFenced(response);
        assertNotNull("topic=parameters must answer with a structured union contract", contract); //$NON-NLS-1$
        assertEquals("the union schema contract is not a whole single-operation schema contract", //$NON-NLS-1$
            OperationContract.REQUIREDNESS_UNION_SCHEMA, stringOf(contract, "requiredness")); //$NON-NLS-1$
        JsonObject selector = OperationContract.argument(contract, "operation"); //$NON-NLS-1$
        assertNotNull("the selector must be in the union contract", selector); //$NON-NLS-1$
        assertTrue("the union schema's selector stays required", //$NON-NLS-1$
            selector.has("required") && selector.get("required").getAsBoolean()); //$NON-NLS-1$
        JsonArray schemaRequires = contract.getAsJsonArray("schemaRequires"); //$NON-NLS-1$
        assertNotNull("the union contract names what the schema itself requires", schemaRequires); //$NON-NLS-1$
        assertEquals(1, schemaRequires.size());
        assertEquals("operation", schemaRequires.get(0).getAsString()); //$NON-NLS-1$
        assertTrue("the union contract says why the other arguments are left open", //$NON-NLS-1$
            contract.has("requirednessNote")); //$NON-NLS-1$
        int open = 0;
        for (JsonElement entry : contract.getAsJsonArray("arguments"))
        {
            JsonObject argument = entry.getAsJsonObject();
            String name = stringOf(argument, "name"); //$NON-NLS-1$
            if ("operation".equals(name)) //$NON-NLS-1$
            {
                continue;
            }
            assertFalse("requiredness of " + name + " for an operation is unknown, not false", //$NON-NLS-1$
                argument.has("required")); //$NON-NLS-1$
            open++;
        }
        assertTrue("the schema declares arguments beyond the selector", open > 10); //$NON-NLS-1$
        List<String> problems = OperationContract.disagreements(dcs.getInputSchema(), contract);
        assertTrue("the union contract must agree with the schema it came from: "
            + String.join("; ", problems), problems.isEmpty());
    }

    @Test
    public void dcsWorkshopSaysWhenAnOperationHasNoRecordedContract()
    {
        IMcpTool dcs = toolNamed("dcs_workshop");
        assertNotNull("dcs_workshop must be registered", dcs); //$NON-NLS-1$
        for (String operation : new String[] {"create_schema", "repair_schema"}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertFalse("the premise: the operation map does not record " + operation, //$NON-NLS-1$
                OperationParameters.recordsOperation("DcsWorkshopTool", operation)); //$NON-NLS-1$
            String text = textOf(help(dcs, operation));
            assertNotNull(text);
            assertTrue("an unrecorded operation must say so: " + text,
                text.contains("No per-operation parameter contract is recorded for `" //$NON-NLS-1$
                    + operation + "`")); //$NON-NLS-1$
            assertNull("an unrecorded operation must not claim a structured contract", //$NON-NLS-1$
                OperationContract.parseFenced(text));
        }
    }

    @Test
    public void dcsWorkshopCatalogNamesExactlyTheOperationsTheMapRecords()
    {
        IMcpTool dcs = toolNamed("dcs_workshop");
        assertNotNull("dcs_workshop must be registered", dcs); //$NON-NLS-1$
        String catalog = textOf(help(dcs, null));
        assertNotNull(catalog);
        String marker = "Operations with a per-operation contract (from the operation-parameter map): "; //$NON-NLS-1$
        int start = catalog.indexOf(marker);
        assertTrue("the catalog must say which operations have a contract: " + catalog, start >= 0); //$NON-NLS-1$
        int end = catalog.indexOf('\n', start + marker.length());
        assertTrue("the contract list must end on its own line", end > start); //$NON-NLS-1$
        List<String> fromCatalog = new ArrayList<>();
        for (String name : catalog.substring(start + marker.length(), end).split(",")) //$NON-NLS-1$
        {
            if (!name.trim().isEmpty())
            {
                fromCatalog.add(name.trim());
            }
        }
        List<String> fromMap = OperationParameters.operationsOf("DcsWorkshopTool"); //$NON-NLS-1$
        assertTrue("the premise: the map records operations for dcs_workshop", fromMap.size() >= 75); //$NON-NLS-1$
        assertEquals("the catalog's contract list must be exactly the map's rows", //$NON-NLS-1$
            new LinkedHashSet<>(fromMap), new LinkedHashSet<>(fromCatalog));
        assertEquals("the catalog must not list an operation twice", fromCatalog.size(), //$NON-NLS-1$
            new LinkedHashSet<>(fromCatalog).size());
        assertFalse("create_schema has no recorded contract and must not be listed among them", //$NON-NLS-1$
            fromCatalog.contains("create_schema")); //$NON-NLS-1$
        assertFalse("repair_schema has no recorded contract and must not be listed among them", //$NON-NLS-1$
            fromCatalog.contains("repair_schema")); //$NON-NLS-1$
        assertTrue("the catalog still documents create_schema among the operations: " + catalog, //$NON-NLS-1$
            catalog.contains("create_schema")); //$NON-NLS-1$
        assertTrue("the catalog still documents repair_schema among the operations: " + catalog, //$NON-NLS-1$
            catalog.contains("repair_schema")); //$NON-NLS-1$
    }

    @Test
    public void theNewHelpTopicArgumentsAreDeclaredAndPassTheUnreadArgumentGate()
    {
        String[][] tools = {
            {"xdto_workshop", "XdtoWorkshopTool", "remove_object_type"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            {"external_data_source_workshop", "ExternalDataSourceWorkshopTool", "add_table"}}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (String[] triple : tools)
        {
            IMcpTool tool = toolNamed(triple[0]);
            assertNotNull(tool);
            JsonObject schema = JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
            assertTrue(triple[0] + " must declare topic in its schema",
                schema.getAsJsonObject("properties").has("topic"));
            Map<String, String> arguments = new LinkedHashMap<>();
            arguments.put("operation", triple[2]);
            arguments.put("topic", triple[2]);
            arguments.put("name", "Probe"); //$NON-NLS-1$
            assertTrue("the real unread-argument gate must accept the help topic argument: "
                + triple[0],
                UnreadArguments.of(triple[1], triple[2], arguments).isEmpty());
        }
    }

    @Test
    public void aTypoedExtensionWorkshopTopicNamesTheClosestOperation()
    {
        IMcpTool workshop = toolNamed("extension_workshop");
        assertNotNull("extension_workshop must be registered", workshop);
        String response = help(workshop, "borrow_objct");
        assertTrue(response, response.contains("Unknown topic"));
        assertTrue("the refusal must name the nearest operation: " + response,
            response.contains("borrow_object"));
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
            if (!isCatalogOf(tool, catalog))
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
                if (!namesOperation(catalog, operation))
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
