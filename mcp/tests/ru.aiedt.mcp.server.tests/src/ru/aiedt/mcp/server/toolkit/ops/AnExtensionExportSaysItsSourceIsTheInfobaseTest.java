/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The help of export_extension names the source of the .cfe: the project's infobase, not the EDT
 * project model. It also names update_database as the call that puts the project's extension
 * changes there, says the export itself does not update the infobase or check that the two sides
 * agree, and says which project to name - the base configuration, not the extension project.
 *
 * <p>Read from the tool's own schema and description and from the facade help topic a caller
 * actually asks for, because the facade renders its own schema for the operation.</p>
 */
public class AnExtensionExportSaysItsSourceIsTheInfobaseTest
{
    /** The standalone tool description names the infobase as the source and update_database as the update. */
    @Test
    public void theStandaloneDescriptionNamesTheInfobaseAsTheSource()
    {
        String description = new ExportExtensionTool().getDescription();

        assertTrue(description, description.contains("FROM THE PROJECT'S INFOBASE")); //$NON-NLS-1$
        assertTrue(description, description.contains("not from the EDT project model")); //$NON-NLS-1$
        assertTrue(description, description.contains("update_database")); //$NON-NLS-1$
        assertTrue(description, description.contains("does not update the infobase")); //$NON-NLS-1$
        assertTrue(description, description.contains("does not check that the project and the infobase agree")); //$NON-NLS-1$
    }

    /** The standalone schema repeats the source on the project and the extension name. */
    @Test
    public void theStandaloneSchemaNamesTheSourceAndTheUpdateCall()
    {
        String schema = new ExportExtensionTool().getInputSchema();

        assertTrue(schema, schema.contains("exported from that infobase, not from the project model")); //$NON-NLS-1$
        assertTrue(schema, schema.contains("update_database is the update call for the extension project")); //$NON-NLS-1$
    }

    /**
     * The standalone schema says which project to name: the base configuration, whose infobase is
     * read. An extension project has no infobase application, and naming it here is refused as
     * having none.
     */
    @Test
    public void theStandaloneSchemaSaysWhichProjectToName()
    {
        String schema = new ExportExtensionTool().getInputSchema();

        assertTrue(schema, schema.contains("Name the base configuration project the extension depends on")); //$NON-NLS-1$
        assertTrue(schema, schema.contains("an extension project has no infobase application of its own")); //$NON-NLS-1$
    }

    /** The facade help topic for export_extension says where the file comes from and what to run first. */
    @Test
    public void theFacadeHelpTopicSaysWhereTheCfeComesFrom()
    {
        Map<String, String> params = new HashMap<>();
        params.put("operation", "help"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("topic", "export_extension"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject answer = JsonParser.parseString(new ExtensionWorkshopTool().execute(params))
            .getAsJsonObject();
        String text = answer.get("text").getAsString(); //$NON-NLS-1$

        assertTrue(text, text.contains("export_extension reads it from the project's infobase, not from the project model")); //$NON-NLS-1$
        assertTrue(text, text.contains("run update_database for the extension project first")); //$NON-NLS-1$
    }

    /**
     * The facade help says on its projectName line what update_database takes as the extension's
     * name and export_extension does not: the base configuration project.
     */
    @Test
    public void theFacadeHelpTopicSaysWhichProjectToName()
    {
        Map<String, String> params = new HashMap<>();
        params.put("operation", "help"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("topic", "export_extension"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject answer = JsonParser.parseString(new ExtensionWorkshopTool().execute(params))
            .getAsJsonObject();
        String text = answer.get("text").getAsString(); //$NON-NLS-1$

        assertTrue(text, text.contains("pass the base configuration project the extension depends on")); //$NON-NLS-1$
        assertTrue(text, text.contains("not the extension project, which has no infobase application of its own")); //$NON-NLS-1$
    }
}
