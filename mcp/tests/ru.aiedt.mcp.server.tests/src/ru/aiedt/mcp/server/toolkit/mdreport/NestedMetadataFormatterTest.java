/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.mdreport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Set;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.AttributeUse;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogCommand;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.DataProcessorTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.StandardAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.TabularSectionAttribute;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.StringQualifiers;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;

/**
 * The card of a nested element is the element's own: its address as the heading, the rows its
 * owner's tables are made of, and - for a tabular section - its attributes under them.
 */
public class NestedMetadataFormatterTest
{
    private static final MdClassFactory FACTORY = MdClassFactory.eINSTANCE;

    private static final String ADDRESS = "Catalog.X.Attribute.Y"; //$NON-NLS-1$

    /** A compact card is the wide attribute row turned on its side, under the address. */
    @Test
    public void anAttributeCardIsTheWideTableRowTurnedOnItsSide()
    {
        CatalogAttribute attribute = FACTORY.createCatalogAttribute();
        attribute.setName("Y"); //$NON-NLS-1$
        attribute.setComment("Kept for the audit"); //$NON-NLS-1$
        attribute.getSynonym().put("en", "The code"); //$NON-NLS-1$ //$NON-NLS-2$
        attribute.setType(stringType(50));
        // Cleared, not unset: the table writes Undefined for a cleared fill value and a dash for
        // an unset one, and the card says the same.
        attribute.setFillValue(McoreFactory.eINSTANCE.createUndefinedValue());

        String card = NestedMetadataFormatter.format(attribute, ADDRESS, "Attribute", false, false, "en", //$NON-NLS-1$ //$NON-NLS-2$
            null, false);

        assertTrue(card, card.startsWith("## " + ADDRESS + "\n")); //$NON-NLS-1$ //$NON-NLS-1$
        assertTrue(card, card.contains("### Properties")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Kind | Attribute (CatalogAttribute) |")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Name | Y |")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Synonym | The code |")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Comment | Kept for the audit |")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Type | String(50) |")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Indexing | DontIndex |")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Fill Checking | ")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Full Text Search | ")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Password Mode | No |")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Multi Line | No |")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Quick Choice | ")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Create On Input | ")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Fill Value | Undefined |")); //$NON-NLS-1$
        assertFalse(card, card.contains("### All Properties")); //$NON-NLS-1$
    }

    /** A property the kind does not carry is left out, not shown as a No. */
    @Test
    public void aKindThatLacksAPropertyLeavesItsRowOut()
    {
        CatalogCommand command = FACTORY.createCatalogCommand();
        command.setName("Print"); //$NON-NLS-1$

        String card = NestedMetadataFormatter.format(command, "Catalog.X.Command.Print", "Command", false, false, //$NON-NLS-1$ //$NON-NLS-2$
            "en", null, false); //$NON-NLS-1$

        assertTrue(card, card.contains("| Kind | Command (CatalogCommand) |")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Group | ")); //$NON-NLS-1$
        assertFalse(card, card.contains("| Type |")); //$NON-NLS-1$
        assertFalse(card, card.contains("| Indexing |")); //$NON-NLS-1$
    }

    /** {@code full} widens the card to every stored property, each written once. */
    @Test
    public void fullWidensToEveryStoredPropertyWithoutRepeatingOne()
    {
        CatalogAttribute attribute = FACTORY.createCatalogAttribute();
        attribute.setName("Y"); //$NON-NLS-1$
        attribute.setType(stringType(50));
        attribute.setMultiLine(true);

        String card = NestedMetadataFormatter.format(attribute, ADDRESS, "Attribute", false, true, //$NON-NLS-1$
            "en", null, false); //$NON-NLS-1$

        assertTrue(card, card.contains("### All Properties")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Type | String(50) |")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Multi Line | Yes |")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Choice History On Input | ")); //$NON-NLS-1$
        assertEquals(1, count(card, "| Name | Y |")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, count(card, "| Multi Line | Yes |")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A tabular section's card lists its attributes, in both views. */
    @Test
    public void aTabularSectionListsItsAttributesInBothViews()
    {
        CatalogTabularSection section = FACTORY.createCatalogTabularSection();
        section.setName("T"); //$NON-NLS-1$
        TabularSectionAttribute price = FACTORY.createTabularSectionAttribute();
        price.setName("Price"); //$NON-NLS-1$
        price.setType(stringType(10));
        section.getAttributes().add(price);

        for (boolean full : new boolean[] { false, true })
        {
            String card = NestedMetadataFormatter.format(section, "Catalog.X.TabularSection.T", //$NON-NLS-1$
                "TabularSection", false, full, "en", null, false); //$NON-NLS-1$
            assertTrue(card, card.contains("| Kind | TabularSection (CatalogTabularSection) |")); //$NON-NLS-1$
            assertTrue(card, card.contains("### Attributes")); //$NON-NLS-1$
            assertTrue(card, card.contains("| Price |  | String(10)" + (full ? " | DontIndex | " : " |"))); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** A standard attribute from the platform defaults is marked as not saved. */
    @Test
    public void aStandardAttributeFromDefaultsIsMarkedAsNotSaved()
    {
        StandardAttribute attribute = FACTORY.createStandardAttribute();
        attribute.setName("Code"); //$NON-NLS-1$

        String card = NestedMetadataFormatter.format(attribute, "Catalog.X.StandardAttribute.Code", //$NON-NLS-1$
            "StandardAttribute", true, false, "en", null, false); //$NON-NLS-1$

        assertTrue(card, card.contains("| Kind | StandardAttribute |")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Storage | " + NestedMetadataFormatter.DEFAULTS_NOT_SAVED + " |")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(card, card.contains("| Data History | ")); //$NON-NLS-1$
        assertTrue(card, card.contains("| Fill Checking | ")); //$NON-NLS-1$
    }

    /**
     * A catalog tabular section carries Use and Line Number Length, and its card shows both - once,
     * in the compact view and in the full one alike.
     */
    @Test
    public void aCatalogTabularSectionCardCarriesUseAndLineNumberLengthOnceInBothViews()
    {
        CatalogTabularSection section = FACTORY.createCatalogTabularSection();
        section.setName("T"); //$NON-NLS-1$
        section.setUse(AttributeUse.FOR_FOLDER);
        section.setLineNumberLength(7);
        TabularSectionAttribute price = FACTORY.createTabularSectionAttribute();
        price.setName("Price"); //$NON-NLS-1$
        section.getAttributes().add(price);

        for (boolean full : new boolean[] { false, true })
        {
            String card = NestedMetadataFormatter.format(section, "Catalog.X.TabularSection.T", //$NON-NLS-1$
                "TabularSection", false, full, "en", null, false); //$NON-NLS-1$
            assertTrue("full=" + full + ":\n" + card, card.contains("| Use | ForFolder |")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("full=" + full + ":\n" + card, card.contains("| Line Number Length | 7 |")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("full=" + full + ":\n" + card, 1, count(card, "| Use | ForFolder |")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("full=" + full + ":\n" + card, 1, count(card, "| Line Number Length | 7 |")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("full=" + full + ":\n" + card, 1, count(card, "| Fill Checking | DontCheck |")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * A tabular section kind that has neither property shows neither, in either view: nothing is
     * invented for a kind, and nothing the model does not hold is written as a row.
     */
    @Test
    public void aTabularSectionKindWithoutThosePropertiesShowsNeither()
    {
        DataProcessorTabularSection section = FACTORY.createDataProcessorTabularSection();
        section.setName("T"); //$NON-NLS-1$

        for (boolean full : new boolean[] { false, true })
        {
            String card = NestedMetadataFormatter.format(section, "DataProcessor.P.TabularSection.T", //$NON-NLS-1$
                "TabularSection", false, full, "en", null, false); //$NON-NLS-1$
            assertFalse("full=" + full + ":\n" + card, card.contains("| Use |")); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse("full=" + full + ":\n" + card, card.contains("| Line Number Length |")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("full=" + full + ":\n" + card, card.contains("| Fill Checking | ")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** {@code outline} answers the section map; {@code sections} keeps the named section alone. */
    @Test
    public void sectionsAndOutlineSelectTheCardsSections()
    {
        CatalogTabularSection section = FACTORY.createCatalogTabularSection();
        section.setName("T"); //$NON-NLS-1$
        TabularSectionAttribute price = FACTORY.createTabularSectionAttribute();
        price.setName("Price"); //$NON-NLS-1$
        section.getAttributes().add(price);

        String outline = NestedMetadataFormatter.format(section, "Catalog.X.TabularSection.T", //$NON-NLS-1$
            "TabularSection", false, false, "en", Set.of(), true); //$NON-NLS-1$
        assertTrue(outline, outline.contains("| Properties | ")); //$NON-NLS-1$
        assertTrue(outline, outline.contains("| Attributes | 1 |")); //$NON-NLS-1$
        assertFalse(outline, outline.contains("| Price |")); //$NON-NLS-1$

        String only = NestedMetadataFormatter.format(section, "Catalog.X.TabularSection.T", //$NON-NLS-1$
            "TabularSection", false, false, "en", Set.of("Attributes"), false); //$NON-NLS-1$
        assertTrue(only, only.contains("| Price |")); //$NON-NLS-1$
        assertFalse(only, only.contains("| Kind |")); //$NON-NLS-1$

        String missing = NestedMetadataFormatter.format(section, "Catalog.X.TabularSection.T", //$NON-NLS-1$
            "TabularSection", false, false, "en", Set.of("Forms"), false); //$NON-NLS-1$
        assertTrue(missing, missing.contains("Sections not found")); //$NON-NLS-1$
    }

    private static TypeDescription stringType(int length)
    {
        TypeDescription description = McoreFactory.eINSTANCE.createTypeDescription();
        Type type = McoreFactory.eINSTANCE.createType();
        type.setName("String"); //$NON-NLS-1$
        description.getTypes().add(type);
        StringQualifiers qualifiers = McoreFactory.eINSTANCE.createStringQualifiers();
        qualifiers.setLength(length);
        description.setStringQualifiers(qualifiers);
        return description;
    }

    private static int count(String text, String part)
    {
        int found = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + part.length()))
        {
            found++;
        }
        return found;
    }
}
