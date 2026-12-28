/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * The contract of one operation is read from the declarations the call is checked against, and
 * the structured part and the readable text carry the same facts.
 */
public class OperationContractTest
{
    private static final String SCHEMA =
        "{\"type\":\"object\",\"properties\":{"
            + "\"projectName\":{\"type\":\"string\",\"description\":\"which project\"},"
            + "\"mode\":{\"type\":\"string\",\"description\":\"what to do\","
            + "\"enum\":[\"read\",\"write\"],\"default\":\"read\"},"
            + "\"limit\":{\"type\":\"integer\",\"description\":\"how many\",\"default\":50},"
            + "\"tags\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},"
            + "\"description\":\"labels to attach\"},"
            + "\"options\":{\"type\":\"object\",\"description\":\"extra switches\","
            + "\"properties\":{\"deep\":{\"type\":\"boolean\"},"
            + "\"all\":{\"type\":\"boolean\"}}}},"
            + "\"required\":[\"projectName\",\"limit\"]}";

    private static Map<String, String> modeRules()
    {
        Map<String, String> detail = new LinkedHashMap<>();
        detail.put("mode", "write refuses when the project is locked."); //$NON-NLS-1$
        return detail;
    }

    private static JsonObject contract()
    {
        JsonObject built = OperationContract.build("demo_tool", "run_demo", "Runs a demo.", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            SCHEMA, null, null, modeRules(), "demo_tool.getInputSchema()", //$NON-NLS-1$ //$NON-NLS-2$
            "every property declared by the schema"); //$NON-NLS-1$
        assertNotNull("the contract must be built from the live schema", built); //$NON-NLS-1$
        return built;
    }

    @Test
    public void theContractCarriesEveryAttributeTheSchemaDeclares()
    {
        JsonObject contract = contract();
        assertEquals(OperationContract.VERSION, contract.get("contractVersion").getAsInt()); //$NON-NLS-1$
        assertEquals("the schema contract reads requiredness from the schema", //$NON-NLS-1$
            OperationContract.REQUIREDNESS_SCHEMA, contract.get("requiredness").getAsString()); //$NON-NLS-1$
        assertEquals("demo_tool", contract.get("tool").getAsString()); //$NON-NLS-1$
        assertEquals("run_demo", contract.get("operation").getAsString()); //$NON-NLS-1$
        assertEquals("Runs a demo.", contract.get("purpose").getAsString()); //$NON-NLS-1$

        JsonObject projectName = OperationContract.argument(contract, "projectName"); //$NON-NLS-1$
        assertEquals("string", projectName.get("type").getAsString()); //$NON-NLS-1$
        assertTrue("projectName is in the schema's required list", //$NON-NLS-1$
            projectName.get("required").getAsBoolean()); //$NON-NLS-1$
        assertEquals("which project", projectName.get("description").getAsString()); //$NON-NLS-1$

        JsonObject mode = OperationContract.argument(contract, "mode"); //$NON-NLS-1$
        assertEquals("read", mode.get("default").getAsString()); //$NON-NLS-1$
        JsonArray allowed = mode.getAsJsonArray("allowedValues"); //$NON-NLS-1$
        assertEquals(2, allowed.size());
        assertEquals("read", allowed.get(0).getAsString()); //$NON-NLS-1$
        assertEquals("write", allowed.get(1).getAsString()); //$NON-NLS-1$
        assertEquals("write refuses when the project is locked.", //$NON-NLS-1$
            mode.get("conditions").getAsString()); //$NON-NLS-1$
        assertFalse("mode is not in the required list", mode.get("required").getAsBoolean()); //$NON-NLS-1$

        JsonObject limit = OperationContract.argument(contract, "limit"); //$NON-NLS-1$
        assertEquals("integer", limit.get("type").getAsString()); //$NON-NLS-1$
        assertEquals(50, limit.get("default").getAsInt()); //$NON-NLS-1$
        assertTrue(limit.get("required").getAsBoolean()); //$NON-NLS-1$

        JsonObject tags = OperationContract.argument(contract, "tags"); //$NON-NLS-1$
        assertEquals("array of string", tags.get("type").getAsString()); //$NON-NLS-1$
        assertEquals("array of string", tags.get("form").getAsString()); //$NON-NLS-1$

        JsonObject options = OperationContract.argument(contract, "options"); //$NON-NLS-1$
        assertEquals("object", options.get("type").getAsString()); //$NON-NLS-1$
        assertEquals("object with keys: all, deep", options.get("form").getAsString()); //$NON-NLS-1$

        assertTrue(OperationContract.disagreements(SCHEMA, contract).isEmpty());
    }

    @Test
    public void aDisagreementBetweenTheContractAndItsSchemaIsReported()
    {
        JsonObject contract = contract();
        OperationContract.argument(contract, "mode").addProperty("type", "integer"); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> problems = OperationContract.disagreements(SCHEMA, contract);
        assertFalse("a type differing from the schema must be reported", problems.isEmpty()); //$NON-NLS-1$
        assertTrue(String.join("\n", problems), problems.stream()
            .anyMatch(problem -> problem.contains("mode") && problem.contains("integer"))); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject byName = contract();
        OperationContract.argument(byName, "limit").addProperty("required", false); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a changed requiredness must be reported", //$NON-NLS-1$
            OperationContract.disagreements(SCHEMA, byName).isEmpty());

        JsonObject phantom = contract();
        JsonObject invented = new JsonObject();
        invented.addProperty("name", "noSuchArgument"); //$NON-NLS-1$ //$NON-NLS-2$
        invented.addProperty("type", "string"); //$NON-NLS-1$ //$NON-NLS-2$
        invented.addProperty("required", false); //$NON-NLS-1$
        invented.addProperty("declaredInSchema", true); //$NON-NLS-1$
        phantom.getAsJsonArray("arguments").add(invented); //$NON-NLS-1$
        assertFalse("a name the schema does not declare must be reported", //$NON-NLS-1$
            OperationContract.disagreements(SCHEMA, phantom).isEmpty());
    }

    @Test
    public void anArgumentTheOperationReadsWithoutAdvertisingIsMarkedAndIsNoDisagreement()
    {
        JsonObject contract = OperationContract.build("facade", "an_operation", null, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            SCHEMA, Arrays.asList("projectName", "keptOutsideSchema"), //$NON-NLS-1$ //$NON-NLS-2$
            Collections.emptySet(), Collections.emptyMap(),
            "facade.getInputSchema()", "schema/operation-parameters.tsv#Facade:an_operation"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(contract);
        JsonObject unadvertised = OperationContract.argument(contract, "keptOutsideSchema"); //$NON-NLS-1$
        assertNotNull(unadvertised);
        assertFalse(unadvertised.get("declaredInSchema").getAsBoolean()); //$NON-NLS-1$
        assertFalse("a name honestly marked as read without being declared is not drift", //$NON-NLS-1$
            OperationContract.disagreements(SCHEMA, contract).stream()
                .anyMatch(problem -> problem.contains("keptOutsideSchema"))); //$NON-NLS-1$
    }

    @Test
    public void aMapContractDoesNotClaimWhetherItsArgumentsAreRequired()
    {
        JsonObject contract = OperationContract.build("facade", "create_object", null, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            SCHEMA, Arrays.asList("projectName", "mode"), Collections.emptySet(), //$NON-NLS-1$ //$NON-NLS-2$
            Collections.emptyMap(), "facade.getInputSchema()", //$NON-NLS-1$ //$NON-NLS-2$
            "schema/operation-parameters.tsv#Facade:create_object"); //$NON-NLS-1$
        assertNotNull(contract);
        assertEquals("requiredness for one operation was not derived from the handler", //$NON-NLS-1$
            OperationContract.REQUIREDNESS_NOT_DERIVED, contract.get("requiredness").getAsString()); //$NON-NLS-1$
        assertTrue("the schema's own required list is still reported as a fact about the call", //$NON-NLS-1$
            contract.getAsJsonArray("schemaRequires").size() > 0); //$NON-NLS-1$
        for (String name : new String[] {"projectName", "mode"}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            JsonObject argument = OperationContract.argument(contract, name); //$NON-NLS-1$
            assertNotNull(argument);
            assertFalse(name + " must not carry a required claim when requiredness was not derived", //$NON-NLS-1$
                argument.has("required")); //$NON-NLS-1$
        }
        // The union schema requires projectName. A map contract that was handed a required flag
        // from the same union schema must not be compared with that source: the disagreement is
        // not knowledge, the flag came from the wrong schema.
        OperationContract.argument(contract, "projectName").addProperty("required", false); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("a map contract's requiredness is not compared with the union schema", //$NON-NLS-1$
            OperationContract.disagreements(SCHEMA, contract).isEmpty());
    }

    @Test
    public void aUnionSchemaContractMarksRequiredOnlyWhatTheSchemaRequires()
    {
        JsonObject contract = OperationContract.parseFenced(
            ParameterHelp.renderUnion("facade", SCHEMA, Collections.emptyMap())); //$NON-NLS-1$
        assertNotNull("the union parameter help must embed a structured contract", contract); //$NON-NLS-1$
        assertEquals("the union schema contract says where its requiredness came from", //$NON-NLS-1$
            OperationContract.REQUIREDNESS_UNION_SCHEMA,
            contract.get("requiredness").getAsString()); //$NON-NLS-1$
        assertTrue("the union contract says why requiredness is open for an operation", //$NON-NLS-1$
            contract.has("requirednessNote")); //$NON-NLS-1$
        JsonArray schemaRequires = contract.getAsJsonArray("schemaRequires"); //$NON-NLS-1$
        assertNotNull("the union contract lists what the schema requires of the call", schemaRequires); //$NON-NLS-1$
        assertEquals(2, schemaRequires.size());
        for (String name : new String[] {"projectName", "limit"}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            JsonObject argument = OperationContract.argument(contract, name); //$NON-NLS-1$
            assertNotNull(argument);
            assertTrue(name + " must stay required because the schema requires it", //$NON-NLS-1$
                argument.get("required").getAsBoolean()); //$NON-NLS-1$
        }
        for (String name : new String[] {"mode", "tags", "options"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            JsonObject argument = OperationContract.argument(contract, name); //$NON-NLS-1$
            assertNotNull(argument);
            assertFalse(name + " must not be marked optional when the schema does not settle it", //$NON-NLS-1$
                argument.has("required")); //$NON-NLS-1$
        }
        assertTrue("the union schema contract still agrees with the schema it came from", //$NON-NLS-1$
            OperationContract.disagreements(SCHEMA, contract).isEmpty());
    }

    @Test
    public void disagreementsStillCheckWhatAUnionSchemaContractClaims()
    {
        JsonObject contract = OperationContract.parseFenced(
            ParameterHelp.renderUnion("facade", SCHEMA, Collections.emptyMap())); //$NON-NLS-1$
        assertNotNull(contract);
        OperationContract.argument(contract, "projectName").addProperty("required", false); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> problems = OperationContract.disagreements(SCHEMA, contract);
        assertTrue(String.join("\n", problems), problems.stream()
            .anyMatch(problem -> problem.contains("projectName") //$NON-NLS-1$
                && problem.contains("optional in the contract"))); //$NON-NLS-1$

        JsonObject missing = OperationContract.parseFenced(
            ParameterHelp.renderUnion("facade", SCHEMA, Collections.emptyMap())); //$NON-NLS-1$
        assertNotNull(missing);
        JsonArray arguments = missing.getAsJsonArray("arguments"); //$NON-NLS-1$
        for (int i = arguments.size() - 1; i >= 0; i--)
        {
            JsonObject entry = arguments.get(i).getAsJsonObject();
            if ("mode".equals(entry.get("name").getAsString())) //$NON-NLS-1$ //$NON-NLS-2$
            {
                arguments.remove(i);
            }
        }
        List<String> absent = OperationContract.disagreements(SCHEMA, missing);
        assertTrue(String.join("\n", absent), absent.stream()
            .anyMatch(problem -> problem.contains("mode") //$NON-NLS-1$
                && problem.contains("absent from the contract"))); //$NON-NLS-1$
    }

    @Test
    public void aSchemaPropertyMissingFromASchemaContractIsReported()
    {
        JsonObject contract = contract();
        JsonArray arguments = contract.getAsJsonArray("arguments"); //$NON-NLS-1$
        int at = -1;
        for (int i = 0; i < arguments.size(); i++)
        {
            JsonObject entry = arguments.get(i).getAsJsonObject();
            if ("projectName".equals(entry.get("name").getAsString())) //$NON-NLS-1$ //$NON-NLS-2$
            {
                at = i;
                break;
            }
        }
        assertTrue(at >= 0);
        arguments.remove(at);
        List<String> problems = OperationContract.disagreements(SCHEMA, contract);
        assertTrue(String.join("\n", problems), problems.stream()
            .anyMatch(problem -> problem.contains("projectName") //$NON-NLS-1$
                && problem.contains("absent from the contract"))); //$NON-NLS-1$
    }

    @Test
    public void anArgumentMarkedUndeclaredThatTheSchemaDeclaresIsReported()
    {
        JsonObject contract = contract();
        OperationContract.argument(contract, "projectName").addProperty("declaredInSchema", false); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> problems = OperationContract.disagreements(SCHEMA, contract);
        assertTrue(String.join("\n", problems), problems.stream()
            .anyMatch(problem -> problem.contains("projectName") //$NON-NLS-1$
                && problem.contains("marked undeclared"))); //$NON-NLS-1$
    }

    @Test
    public void theEmbeddedStructuredBlockParsesBackToTheContract()
    {
        JsonObject contract = contract();
        String answer = "## run_demo - parameters\n\nSource: demo_tool.getInputSchema().\n\n" //$NON-NLS-1$
            + OperationContract.fence(contract) + "\n### projectName\n"; //$NON-NLS-1$
        JsonObject parsed = OperationContract.parseFenced(answer);
        assertNotNull("the fenced document must parse", parsed); //$NON-NLS-1$
        assertEquals(contract.get("tool").getAsString(), parsed.get("tool").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(contract.get("operation").getAsString(), //$NON-NLS-1$
            parsed.get("operation").getAsString()); //$NON-NLS-1$
        assertEquals("read", OperationContract.argument(parsed, "mode") //$NON-NLS-1$ //$NON-NLS-2$
            .get("default").getAsString()); //$NON-NLS-1$
        assertNull("an answer without a block has no structured part", //$NON-NLS-1$
            OperationContract.parseFenced("## run_demo - parameters\n\nplain text")); //$NON-NLS-1$
    }

    @Test
    public void theReadableTextCarriesTheDeclaredFactsToo()
    {
        String help = ParameterHelp.render("a_tool", SCHEMA, modeRules()); //$NON-NLS-1$
        assertTrue(help, help.contains("Allowed values: read, write")); //$NON-NLS-1$
        assertTrue(help, help.contains("Default: read")); //$NON-NLS-1$
        assertTrue(help, help.contains("Source: schema `a_tool.getInputSchema()`")); //$NON-NLS-1$
        assertEquals("the readable and structured halves come from the same contract", //$NON-NLS-1$
            contractLike(help), OperationContract.parseFenced(help));
    }

    private static JsonObject contractLike(String help)
    {
        JsonObject parsed = OperationContract.parseFenced(help);
        assertNotNull(parsed);
        return parsed;
    }
}
