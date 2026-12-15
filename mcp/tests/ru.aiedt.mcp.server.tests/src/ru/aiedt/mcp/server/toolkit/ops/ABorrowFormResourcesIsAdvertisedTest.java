/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The resource borrow of a form is offered before it can run: the schema names the operation, the
 * catalogue lists it, and a call reaches the facade's own handler.
 * <p>
 * What it refuses is as much a part of the offer as what it accepts: an address that is not a form
 * is refused by naming the forms it does accept, before any project is touched, so a caller cannot
 * mistake a borrow of the owner for a borrow of the form's composition.
 * </p>
 */
public class ABorrowFormResourcesIsAdvertisedTest
{
    private static final String OPERATION = "borrow_form_resources"; //$NON-NLS-1$

    private static JsonObject json(String answer)
    {
        return JsonParser.parseString(answer).getAsJsonObject();
    }

    private static String help(String topic)
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("operation", "help"); //$NON-NLS-1$ //$NON-NLS-2$
        if (topic != null)
        {
            params.put("topic", topic); //$NON-NLS-1$
        }
        return new ExtensionWorkshopTool().execute(params);
    }

    /** The schema names the operation, so a client can build the call from it. */
    @Test
    public void theSchemaNamesTheOperation()
    {
        JsonObject schema = json(new ExtensionWorkshopTool().getInputSchema());
        JsonObject operation = schema.getAsJsonObject("properties").getAsJsonObject("operation"); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(operation.toString(), operation.get("description").getAsString().contains(OPERATION)); //$NON-NLS-1$
    }

    /** The no-topic help is the catalogue, and an operation nobody lists is an operation nobody calls. */
    @Test
    public void theCatalogueListsTheOperation()
    {
        JsonObject answer = json(help(null));

        assertTrue(answer.toString(), answer.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(answer.toString(), answer.get("help").getAsString().contains(OPERATION)); //$NON-NLS-1$
    }

    /** Its own topic answers with the arguments it reads, and not with those of another operation. */
    @Test
    public void itsTopicNamesItsOwnArguments()
    {
        JsonObject answer = json(help(OPERATION));

        assertTrue(answer.toString(), answer.get("success").getAsBoolean()); //$NON-NLS-1$
        String text = answer.get("text").getAsString(); //$NON-NLS-1$
        assertTrue(text, text.contains("objectFqn")); //$NON-NLS-1$
        assertTrue(text, text.contains("projectName")); //$NON-NLS-1$
        assertTrue("the operation reads the base configuration: " + text, //$NON-NLS-1$
            text.contains("baseProjectName")); //$NON-NLS-1$
        assertTrue("it does not read includeChildren, so its help has to say so: " + text, //$NON-NLS-1$
            text.contains("does not read it")); //$NON-NLS-1$
    }

    /** The operation runs in this facade: nothing shapes a standalone route for it. */
    @Test
    public void itIsDispatchedHereAndNotRouted()
    {
        Map<String, String> call = new LinkedHashMap<>();
        call.put("operation", OPERATION); //$NON-NLS-1$

        assertNull(new ExtensionWorkshopTool().routesTo(call));
    }

    /** An address that is not a form is refused, naming the shapes this operation accepts. */
    @Test
    public void anAddressThatIsNotAFormIsRefused()
    {
        Map<String, String> call = new LinkedHashMap<>();
        call.put("operation", OPERATION); //$NON-NLS-1$
        call.put("projectName", "NoSuchProjectForAFormResourceBorrow"); //$NON-NLS-1$ //$NON-NLS-2$
        call.put("objectFqn", "Catalog.Goods"); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject answer = json(new ExtensionWorkshopTool().execute(call));

        assertFalse(answer.toString(), answer.get("success").getAsBoolean()); //$NON-NLS-1$
        String error = answer.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("Catalog.Goods")); //$NON-NLS-1$
        assertTrue(error, error.contains("CommonForm.Name")); //$NON-NLS-1$
        assertTrue(error, error.contains("Type.Owner.Form.Name")); //$NON-NLS-1$
    }

    /** The two shapes of a form address are recognized, in either language of the kind. */
    @Test
    public void aFormAddressIsRecognized()
    {
        assertTrue(ExtensionWorkshopTool.namesAForm("CommonForm.ItemForm")); //$NON-NLS-1$
        assertTrue(ExtensionWorkshopTool.namesAForm("ОбщаяФорма.ItemForm")); //$NON-NLS-1$
        assertTrue(ExtensionWorkshopTool.namesAForm("Catalog.Goods.Form.ItemForm")); //$NON-NLS-1$
        assertTrue(ExtensionWorkshopTool.namesAForm("Справочник.Goods.Форма.ItemForm")); //$NON-NLS-1$

        assertFalse(ExtensionWorkshopTool.namesAForm("Catalog.Goods")); //$NON-NLS-1$
        assertFalse(ExtensionWorkshopTool.namesAForm("Catalog.Goods.Attribute.Code")); //$NON-NLS-1$
        assertFalse(ExtensionWorkshopTool.namesAForm("DocumentOrder"));
        assertFalse(ExtensionWorkshopTool.namesAForm(""));
        assertFalse(ExtensionWorkshopTool.namesAForm(null));
        assertEquals(false, ExtensionWorkshopTool.namesAForm("CommonForm")); //$NON-NLS-1$
    }
}
