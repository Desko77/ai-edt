/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The contract of one tool operation, built from the declarations the call is actually checked
 * against rather than from a second prose copy.
 * <p>
 * A contract answers what a caller has to send: each argument with its type, its declared default
 * and allowed values when the schema carries them, the shape of an array or object, and the rules
 * the one-sentence schema description no longer has room for. Requiredness is either read from the
 * schema ({@code requiredness: "schema"}) or marked as not derived for the operation
 * ({@code requiredness: "notDerivedForThisOperation"}); a union-schema contract states only what
 * the schema itself requires of the call ({@code requiredness: "unionSchema"}). Every fact is read
 * from the live schema, the operation-parameter map derived from the source, or the rules held
 * beside the operation; nothing here is maintained as a separate list.
 * </p>
 * <p>
 * The answer has two forms at once. The data structure is stable and machine-readable: the same
 * contract is embedded as a fenced JSON document, marked with {@code contractVersion}. The text
 * around it is the readable parameter help agents already read. A caller that parses the block
 * gets the contract without prose parsing; a caller that reads the text still gets every sentence
 * it got before.
 * </p>
 */
public final class OperationContract
{
    /** The version of the structured document. A consumer checks this before trusting member names. */
    public static final int VERSION = 1;

    /** The requiredness of a contract whose arguments came whole out of the schema. */
    public static final String REQUIREDNESS_SCHEMA = "schema"; //$NON-NLS-1$

    /**
     * The requiredness of a contract whose argument names came from the operation map. The facade
     * schema's required list applies to the call (the selector), not to this operation, and the
     * handler does not declare per-argument requiredness in a form one derivation can read.
     */
    public static final String REQUIREDNESS_NOT_DERIVED = "notDerivedForThisOperation"; //$NON-NLS-1$

    /**
     * The requiredness of a contract for a facade's whole union schema. The schema's required list
     * applies to the call (the selector), not to each operation sharing that schema; arguments the
     * schema explicitly requires keep {@code required: true}, and the rest carry no {@code required}
     * claim because the schema does not settle what an operation's handler needs.
     */
    public static final String REQUIREDNESS_UNION_SCHEMA = "unionSchema"; //$NON-NLS-1$

    /** What opens the embedded structured contract. */
    public static final String FENCE_OPEN = "```json\n"; //$NON-NLS-1$

    /** What closes it. */
    public static final String FENCE_CLOSE = "```"; //$NON-NLS-1$

    private static final String KEY_TYPE = "type"; //$NON-NLS-1$

    private static final String KEY_DESCRIPTION = "description"; //$NON-NLS-1$

    private static final String KEY_PROPERTIES = "properties"; //$NON-NLS-1$

    private static final String KEY_REQUIRED = "required"; //$NON-NLS-1$

    private static final String KEY_ITEMS = "items"; //$NON-NLS-1$

    private static final String KEY_ENUM = "enum"; //$NON-NLS-1$

    private static final String KEY_DEFAULT = "default"; //$NON-NLS-1$

    private OperationContract()
    {
    }

    /**
     * Builds the contract of one operation.
     *
     * @param tool the wire name of the tool the caller addresses
     * @param operation the operation the contract is about; for a single-operation tool its name
     * @param purpose what the operation does, or <code>null</code>; static prose held beside the
     *            operation or read from the catalog it is registered in
     * @param schemaJson the live schema the call is checked against
     * @param ownNames the arguments this operation reads itself; <code>null</code> means every
     *            property of the schema
     * @param sharedNames the arguments accepted here but not established as this operation's own
     * @param conditions parameter name to the rules the schema description no longer carries
     * @param schemaSource where the schema came from, named for the caller
     * @param argumentSource where the set of arguments came from, named for the caller
     * @return the contract, or <code>null</code> when the schema cannot be read as a property schema
     */
    public static JsonObject build(String tool, String operation, String purpose,
        String schemaJson, Collection<String> ownNames, Collection<String> sharedNames,
        Map<String, String> conditions, String schemaSource, String argumentSource)
    {
        return build(tool, operation, purpose, schemaJson, ownNames, sharedNames, conditions,
            schemaSource, argumentSource, false);
    }

    /**
     * Builds the contract of a facade's union schema: every property, with requiredness stated only
     * for the arguments the schema itself requires.
     *
     * @param tool the wire name of the facade
     * @param purpose what the tool does, or <code>null</code>
     * @param schemaJson the facade's union schema
     * @param conditions parameter name to the rules the schema description no longer carries
     * @param schemaSource where the schema came from, named for the caller
     * @param argumentSource where the set of arguments came from, named for the caller
     * @return the contract, or <code>null</code> when the schema cannot be read as a property schema
     */
    public static JsonObject buildUnion(String tool, String purpose, String schemaJson,
        Map<String, String> conditions, String schemaSource, String argumentSource)
    {
        return build(tool, tool, purpose, schemaJson, null, null, conditions, schemaSource,
            argumentSource, true);
    }

    private static JsonObject build(String tool, String operation, String purpose,
        String schemaJson, Collection<String> ownNames, Collection<String> sharedNames,
        Map<String, String> conditions, String schemaSource, String argumentSource,
        boolean unionSchema)
    {
        JsonObject schema;
        Set<String> required;
        try
        {
            JsonElement parsed = JsonParser.parseString(schemaJson);
            if (!parsed.isJsonObject())
            {
                return null;
            }
            schema = parsed.getAsJsonObject();
            JsonElement properties = schema.get(KEY_PROPERTIES);
            if (properties == null || !properties.isJsonObject())
            {
                return null;
            }
            required = requiredOf(schema);
        }
        catch (RuntimeException notJson)
        {
            return null;
        }
        if (required == null)
        {
            // A required list that is not a list of names leaves requiredness unknown. Saying
            // "optional" about every argument would be a claim nobody declared.
            return null;
        }
        JsonObject properties = schema.getAsJsonObject(KEY_PROPERTIES);
        Set<String> own = new TreeSet<>();
        Set<String> shared = new TreeSet<>();
        boolean fromMap = ownNames != null;
        if (!fromMap)
        {
            // A tool with one operation: every property belongs to it. The selector itself is not
            // an argument of the operation and stays out of the contract of what it takes.
            for (String name : properties.keySet())
            {
                own.add(name);
            }
        }
        else
        {
            own.addAll(ownNames);
            if (sharedNames != null)
            {
                shared.addAll(sharedNames);
            }
            shared.removeAll(own);
        }
        Set<String> names = new TreeSet<>(own);
        names.addAll(shared);

        JsonObject contract = new JsonObject();
        contract.addProperty("contractVersion", VERSION); //$NON-NLS-1$
        contract.addProperty("tool", tool); //$NON-NLS-1$
        contract.addProperty("operation", operation); //$NON-NLS-1$
        if (purpose != null && !purpose.isBlank())
        {
            contract.addProperty("purpose", purpose); //$NON-NLS-1$
        }
        JsonObject source = new JsonObject();
        if (schemaSource != null && !schemaSource.isBlank())
        {
            source.addProperty("schema", schemaSource); //$NON-NLS-1$
        }
        if (argumentSource != null && !argumentSource.isBlank())
        {
            source.addProperty("arguments", argumentSource); //$NON-NLS-1$
        }
        contract.add("source", source); //$NON-NLS-1$
        if (fromMap)
        {
            // The argument names came from the derived operation map, not from this operation's
            // own schema: the facade's union schema requires only its selector, and a handler's
            // refusal is not a declaration this can read. Saying "required": false about each
            // argument would answer a question the source was never asked. Record what the
            // schema does require, and say that per-operation requiredness was not derived.
            contract.addProperty("requiredness", REQUIREDNESS_NOT_DERIVED); //$NON-NLS-1$
            JsonArray schemaRequires = new JsonArray();
            for (String name : required)
            {
                schemaRequires.add(name);
            }
            contract.add("schemaRequires", schemaRequires); //$NON-NLS-1$
            contract.addProperty("requirednessNote", //$NON-NLS-1$
                "The schema's required list applies to the call, not to this operation; " //$NON-NLS-1$
                    + "per-argument requiredness is not derived from the handler."); //$NON-NLS-1$
        }
        else if (unionSchema)
        {
            // The facade's union schema requires the selector for every call and does not say
            // which further arguments one operation's handler requires. Keep the schema's explicit
            // requirements and leave the others unstated rather than calling them optional.
            contract.addProperty("requiredness", REQUIREDNESS_UNION_SCHEMA); //$NON-NLS-1$
            JsonArray schemaRequires = new JsonArray();
            for (String name : required)
            {
                schemaRequires.add(name);
            }
            contract.add("schemaRequires", schemaRequires); //$NON-NLS-1$
            contract.addProperty("requirednessNote", //$NON-NLS-1$
                "This is the facade's union schema: its required list applies to the call, not to " //$NON-NLS-1$
                    + "one operation. Only the arguments it explicitly requires carry required; " //$NON-NLS-1$
                    + "per-argument requiredness for an operation is not derived here."); //$NON-NLS-1$
        }
        else
        {
            contract.addProperty("requiredness", REQUIREDNESS_SCHEMA); //$NON-NLS-1$
        }
        JsonArray arguments = new JsonArray();
        for (String name : names)
        {
            JsonObject argument = new JsonObject();
            argument.addProperty("name", name); //$NON-NLS-1$
            JsonElement propertyElement = properties.get(name);
            boolean declaredInSchema = propertyElement != null;
            JsonObject property = propertyElement != null && propertyElement.isJsonObject()
                ? propertyElement.getAsJsonObject() : null;
            String type = property == null ? "unknown" : kindOf(property); //$NON-NLS-1$
            argument.addProperty("type", type); //$NON-NLS-1$
            if (!fromMap)
            {
                if (!unionSchema)
                {
                    argument.addProperty("required", required.contains(name)); //$NON-NLS-1$
                }
                else if (required.contains(name))
                {
                    argument.addProperty("required", true); //$NON-NLS-1$
                }
            }
            argument.addProperty("scope", own.contains(name) ? "operation" : "shared"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            argument.addProperty("declaredInSchema", declaredInSchema); //$NON-NLS-1$
            if (!declaredInSchema)
            {
                // Read by the operation and absent from the schema it advertises. Recorded as a
                // fact rather than hidden: this is the difference between a help answer and the
                // schema that a validating client checks the call against.
                argument.addProperty("shapeValid", true); //$NON-NLS-1$
            }
            else if (property == null)
            {
                argument.addProperty("shapeValid", false); //$NON-NLS-1$
            }
            else
            {
                argument.addProperty("shapeValid", true); //$NON-NLS-1$
                JsonElement described = property.get(KEY_DESCRIPTION);
                if (described != null && described.isJsonPrimitive())
                {
                    argument.addProperty("description", described.getAsString()); //$NON-NLS-1$
                }
                if (property.has(KEY_DEFAULT))
                {
                    argument.add("default", property.get(KEY_DEFAULT).deepCopy()); //$NON-NLS-1$
                }
                JsonElement allowed = property.get(KEY_ENUM);
                if (allowed != null && allowed.isJsonArray())
                {
                    argument.add("allowedValues", allowed.deepCopy()); //$NON-NLS-1$
                }
                argument.addProperty("form", formOf(property, type)); //$NON-NLS-1$
            }
            String rules = conditions == null ? null : conditions.get(name);
            if (rules != null && !rules.isEmpty())
            {
                argument.addProperty("conditions", rules); //$NON-NLS-1$
            }
            arguments.add(argument);
        }
        contract.add("arguments", arguments); //$NON-NLS-1$
        return contract;
    }

    /**
     * The required list of a schema, or <code>null</code> when it cannot be read as names.
     *
     * @param schema the schema object
     * @return the names, never <code>null</code> unless the list is malformed
     */
    private static Set<String> requiredOf(JsonObject schema)
    {
        Set<String> names = new LinkedHashSet<>();
        JsonElement listed = schema.get(KEY_REQUIRED);
        if (listed == null)
        {
            return names;
        }
        if (!listed.isJsonArray())
        {
            return null;
        }
        for (JsonElement name : listed.getAsJsonArray())
        {
            if (!name.isJsonPrimitive() || !name.getAsJsonPrimitive().isString())
            {
                return null;
            }
            names.add(name.getAsString());
        }
        return names;
    }

    /**
     * What a parameter is, in the words a caller builds a value from.
     *
     * @param property one property of the schema.
     * @return the kind, never <code>null</code>
     */
    public static String kindOf(JsonObject property)
    {
        JsonElement type = property.get(KEY_TYPE);
        String named = type != null && type.isJsonPrimitive() ? type.getAsString() : "unknown"; //$NON-NLS-1$
        if (!"array".equals(named)) //$NON-NLS-1$
        {
            return named;
        }
        JsonElement items = property.get(KEY_ITEMS);
        if (items != null && items.isJsonObject())
        {
            JsonElement inner = items.getAsJsonObject().get(KEY_TYPE);
            if (inner != null && inner.isJsonPrimitive())
            {
                return "array of " + inner.getAsString(); //$NON-NLS-1$
            }
        }
        return named;
    }

    /**
     * The shape of a parameter beyond its type: what an array holds, which members an object
     * declares.
     *
     * @param property the property declaration.
     * @param type the kind already worked out, for the scalar fallback.
     * @return the form, never <code>null</code>
     */
    private static String formOf(JsonObject property, String type)
    {
        if (type.startsWith("array of ") || "array".equals(type)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return type;
        }
        if ("object".equals(type)) //$NON-NLS-1$
        {
            JsonElement nested = property.get(KEY_PROPERTIES);
            if (nested != null && nested.isJsonObject() && nested.getAsJsonObject().size() > 0)
            {
                return "object with keys: " + String.join(", ", //$NON-NLS-1$ //$NON-NLS-2$
                    new TreeSet<>(nested.getAsJsonObject().keySet()));
            }
            return "object"; //$NON-NLS-1$
        }
        return type;
    }

    /**
     * The stable structured document embedded in a help answer, rendered for being read.
     *
     * @param contract the contract
     * @return the fenced JSON block, ending in a newline
     */
    public static String fence(JsonObject contract)
    {
        Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
        return FENCE_OPEN + gson.toJson(contract) + "\n" + FENCE_CLOSE + "\n"; //$NON-NLS-1$
    }

    /**
     * The structured contract embedded in an answer, for a consumer that would rather parse the
     * block than repeat the prose. Returns <code>null</code> when the answer carries none.
     *
     * @param answer the help answer; may be <code>null</code>
     * @return the parsed contract, or <code>null</code> when there is no readable block
     */
    public static JsonObject parseFenced(String answer)
    {
        if (answer == null)
        {
            return null;
        }
        int opened = answer.indexOf(FENCE_OPEN);
        if (opened < 0)
        {
            return null;
        }
        int end = answer.indexOf(FENCE_CLOSE, opened + FENCE_OPEN.length());
        if (end < 0)
        {
            return null;
        }
        try
        {
            JsonElement parsed = JsonParser.parseString(
                answer.substring(opened + FENCE_OPEN.length(), end).trim());
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        }
        catch (RuntimeException notJson)
        {
            return null;
        }
    }

    /**
     * One argument of a contract by name.
     *
     * @param contract the contract, may be <code>null</code>
     * @param name the argument name
     * @return its object, or <code>null</code> when the contract does not declare it
     */
    public static JsonObject argument(JsonObject contract, String name)
    {
        if (contract == null || name == null)
        {
            return null;
        }
        JsonElement arguments = contract.get("arguments"); //$NON-NLS-1$
        if (arguments == null || !arguments.isJsonArray())
        {
            return null;
        }
        for (JsonElement entry : arguments.getAsJsonArray())
        {
            if (!entry.isJsonObject())
            {
                continue;
            }
            JsonObject argument = entry.getAsJsonObject();
            JsonElement listed = argument.get("name"); //$NON-NLS-1$
            if (listed != null && listed.isJsonPrimitive() && name.equals(listed.getAsString()))
            {
                return argument;
            }
        }
        return null;
    }

    /**
     * How a contract disagrees with the schema it was said to come from.
     * <p>
     * This is the check that keeps the two halves from drifting: a hand-edited contract, a renamed
     * schema property or a changed type is named here instead of being read as fact by the next
     * caller. An argument the contract explicitly marks as not declared in the schema is not a
     * disagreement - the operation really reads it and the answer says so.
     * </p>
     *
     * @param schemaJson the live schema
     * @param contract the contract to check
     * @return the disagreements, empty when the contract agrees with the schema
     */
    public static List<String> disagreements(String schemaJson, JsonObject contract)
    {
        List<String> problems = new ArrayList<>();
        JsonObject schema;
        Set<String> declaredRequired;
        try
        {
            JsonElement parsed = JsonParser.parseString(schemaJson);
            if (!parsed.isJsonObject())
            {
                return Collections.singletonList("the schema is not a JSON object"); //$NON-NLS-1$
            }
            schema = parsed.getAsJsonObject();
            declaredRequired = requiredOf(schema);
        }
        catch (RuntimeException notJson)
        {
            return Collections.singletonList("the schema would not parse"); //$NON-NLS-1$
        }
        if (declaredRequired == null)
        {
            return Collections.singletonList("the schema's required list is not a list of names"); //$NON-NLS-1$
        }
        JsonElement propertiesElement = schema.get(KEY_PROPERTIES);
        if (propertiesElement == null || !propertiesElement.isJsonObject())
        {
            return Collections.singletonList("the schema declares no properties object"); //$NON-NLS-1$
        }
        JsonObject properties = propertiesElement.getAsJsonObject();
        JsonElement arguments = contract == null ? null : contract.get("arguments"); //$NON-NLS-1$
        if (arguments == null || !arguments.isJsonArray())
        {
            return Collections.singletonList("the contract carries no arguments array"); //$NON-NLS-1$
        }
        String requiredness = stringOf(contract, "requiredness"); //$NON-NLS-1$
        Set<String> seen = new TreeSet<>();
        for (JsonElement entry : arguments.getAsJsonArray())
        {
            if (!entry.isJsonObject())
            {
                problems.add("an argument is not an object"); //$NON-NLS-1$
                continue;
            }
            JsonObject argument = entry.getAsJsonObject();
            String name = stringOf(argument, "name"); //$NON-NLS-1$
            if (name == null || name.isEmpty())
            {
                problems.add("an argument has no name"); //$NON-NLS-1$
                continue;
            }
            if (!seen.add(name))
            {
                problems.add(name + " is listed twice"); //$NON-NLS-1$
            }
            JsonElement propertyElement = properties.get(name);
            boolean declared = booleanOf(argument, "declaredInSchema", true); //$NON-NLS-1$
            if (!declared)
            {
                if (propertyElement != null)
                {
                    problems.add(name + " is marked undeclared but the schema declares it"); //$NON-NLS-1$
                }
                continue;
            }
            if (propertyElement == null)
            {
                problems.add(name + " is not declared in the schema"); //$NON-NLS-1$
                continue;
            }
            if (!propertyElement.isJsonObject())
            {
                problems.add(name + " is declared in the schema in a shape that is not a property object"); //$NON-NLS-1$
                continue;
            }
            JsonObject property = propertyElement.getAsJsonObject();
            String type = kindOf(property);
            String listedType = stringOf(argument, "type"); //$NON-NLS-1$
            if (listedType != null && !type.equals(listedType))
            {
                problems.add(name + " is a " + type + " in the schema and a " + listedType //$NON-NLS-1$ //$NON-NLS-2$
                    + " in the contract"); //$NON-NLS-1$
            }
            // Requiredness is compared when the contract claims to state what the schema states:
            // a whole-schema contract says every argument, a union-schema contract says only the
            // arguments it lists as required, and a contract from the operation map states none.
            if ((REQUIREDNESS_SCHEMA.equals(requiredness)
                || REQUIREDNESS_UNION_SCHEMA.equals(requiredness))
                && argument.has("required")) //$NON-NLS-1$
            {
                boolean required = declaredRequired.contains(name);
                boolean listedRequired = booleanOf(argument, "required", false); //$NON-NLS-1$
                if (required != listedRequired)
                {
                    problems.add(name + (required ? " is required in the schema and optional in the contract" //$NON-NLS-1$
                        : " is optional in the schema and required in the contract")); //$NON-NLS-1$
                }
            }
        }
        // A property the contract claims to cover cannot silently be missing from it: that is the
        // same drift read the other way round. Only a contract built whole out of the schema
        // claims that; one whose arguments come from the operation map is a subset by design.
        for (Map.Entry<String, JsonElement> property : properties.entrySet())
        {
            JsonObject argument = argument(contract, property.getKey());
            if (argument == null && coversItsSchema(contract))
            {
                problems.add(property.getKey() + " is declared in the schema and absent from the contract"); //$NON-NLS-1$
            }
        }
        return problems;
    }

    /**
     * Whether the contract claims to list every property of the schema. The contract says so in
     * its own {@code requiredness} member: a contract built from the whole schema, whether a single
     * operation's schema or a facade's union schema, names every property; one built from the
     * operation map carries {@link #REQUIREDNESS_NOT_DERIVED} and names a subset of the facade's
     * union schema.
     *
     * @param contract the contract
     * @return true when the contract lists every property of its schema
     */
    private static boolean coversItsSchema(JsonObject contract)
    {
        if (contract == null)
        {
            return false;
        }
        String requiredness = stringOf(contract, "requiredness"); //$NON-NLS-1$
        return REQUIREDNESS_SCHEMA.equals(requiredness)
            || REQUIREDNESS_UNION_SCHEMA.equals(requiredness);
    }

    private static String stringOf(JsonObject object, String key)
    {
        JsonElement value = object == null ? null : object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    private static boolean booleanOf(JsonObject object, String key, boolean fallback)
    {
        JsonElement value = object == null ? null : object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()
            ? value.getAsBoolean() : fallback;
    }
}
