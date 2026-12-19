/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The facade tells an agent that rename_metadata_object previews without writing and accepts the
 * full nested address, in the schema and in the parameter help topic alike.
 */
public class ARenameHelpDescribesItsPreviewAndAddressesTest
{
    /**
     * The schema descriptions name rename as a previewing operation and describe a child address.
     */
    @Test
    public void theSchemaSaysRenamePreviewsAndNamesTheChildAddress()
    {
        String schema = new EditMetadataTool().getInputSchema();
        JsonObject properties = JsonParser.parseString(schema).getAsJsonObject()
            .getAsJsonObject("properties"); //$NON-NLS-1$
        JsonObject confirm = properties.getAsJsonObject("confirm"); //$NON-NLS-1$
        assertNotNull("confirm is declared", confirm); //$NON-NLS-1$
        String confirmText = confirm.get("description").getAsString(); //$NON-NLS-1$
        assertTrue(confirmText, confirmText.contains("rename_metadata_object")); //$NON-NLS-1$
        assertTrue(confirmText, confirmText.contains("dryRun=true")); //$NON-NLS-1$
        assertTrue(confirmText, confirmText.contains("preview")); //$NON-NLS-1$

        JsonObject objectFqn = properties.getAsJsonObject("objectFqn"); //$NON-NLS-1$
        assertNotNull("objectFqn is declared", objectFqn); //$NON-NLS-1$
        String objectText = objectFqn.get("description").getAsString(); //$NON-NLS-1$
        assertTrue(objectText, objectText.contains("rename_metadata_object")); //$NON-NLS-1$
        assertTrue(objectText, objectText.contains("Type.Name.ChildType.ChildName")); //$NON-NLS-1$
        assertTrue(objectText, objectText.contains("Document.Order.Form.OrderForm")); //$NON-NLS-1$
    }

    /**
     * The parameters help topic carries the same rule and the full address example.
     */
    @Test
    public void theParametersHelpSaysRenamePreviewsAndNamesTheChildAddress()
    {
        String answer = new EditMetadataTool().execute(
            Map.of("operation", "help", "topic", "parameters")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject envelope = JsonParser.parseString(answer).getAsJsonObject();
        String text = envelope.get("text").getAsString(); //$NON-NLS-1$

        String confirm = section(text, "confirm"); //$NON-NLS-1$
        assertNotNull("the confirm section exists", confirm); //$NON-NLS-1$
        assertTrue(confirm, confirm.contains("rename_metadata_object")); //$NON-NLS-1$
        assertTrue(confirm, confirm.contains("dryRun=true")); //$NON-NLS-1$
        assertTrue(confirm, confirm.contains("Document.Order.Form.OrderForm")); //$NON-NLS-1$
        assertTrue(confirm, confirm.contains("never")); //$NON-NLS-1$

        String objectFqn = section(text, "objectFqn"); //$NON-NLS-1$
        assertNotNull("the objectFqn section exists", objectFqn); //$NON-NLS-1$
        assertTrue(objectFqn, objectFqn.contains("Document.Order.Form.OrderForm")); //$NON-NLS-1$
        assertTrue(objectFqn, objectFqn.contains("Type.Name.ChildType.ChildName")); //$NON-NLS-1$
        assertTrue(objectFqn, objectFqn.contains("never rename")); //$NON-NLS-1$
    }

    /**
     * The write-blocking preset still refuses the rename preview: the preview does not widen the
     * existing gate.
     */
    @Test
    public void theRenameStillStaysBehindTheWritePresetGate()
    {
        assertTrue(EditMetadataTool.WRITES_WITHOUT_PREVIEW.contains("rename_metadata_object")); //$NON-NLS-1$
        assertTrue(EditMetadataTool.WRITES_WITHOUT_PREVIEW.contains("delete_metadata_object")); //$NON-NLS-1$
    }

    /**
     * Returns the body of one parameter-help section.
     *
     * @param text the whole parameters help
     * @param name the section name
     * @return the section body, or {@code null} when the heading is absent
     */
    private static String section(String text, String name)
    {
        String heading = "### " + name + "\n\n"; //$NON-NLS-1$ //$NON-NLS-2$
        int start = text.indexOf(heading);
        if (start < 0)
        {
            return null;
        }
        start += heading.length();
        int end = text.indexOf("\n### ", start); //$NON-NLS-1$
        return text.substring(start, end < 0 ? text.length() : end);
    }
}
