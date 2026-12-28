/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Set;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.StandardAttribute;
import com._1c.g5.v8.dt.metadata.common.FillChecking;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.SourceType;
import com._1c.g5.v8.dt.mcore.StringQualifiers;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.platform.version.Version;

/**
 * A nested address - an owner followed by (kind, name) pairs - is answered with the card of the
 * element it names.
 * <p>
 * The reader used to take the first two segments and describe the owner: {@code
 * Catalog.X.Attribute.Y} came back as the whole catalog, and nothing in the answer said the rest
 * of the address had been dropped. The metadata search hands out exactly these addresses, so an
 * agent that opened a hit read a different object than the one it had found.
 * </p>
 */
public class NestedMetadataDetailsTest
{
    private static final MdClassFactory FACTORY = MdClassFactory.eINSTANCE;

    private static final Version VERSION = Version.LATEST;

    /** The card of an attribute names the attribute, not its owner. */
    @Test
    public void anAttributeAnswersWithItsOwnCardAndNotTheOwners()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Catalog catalog = catalog(configuration, "X"); //$NON-NLS-1$
        var attribute = FACTORY.createCatalogAttribute();
        attribute.setName("Y"); //$NON-NLS-1$
        attribute.setComment("An attribute comment"); //$NON-NLS-1$
        attribute.getSynonym().put("en", "The attribute"); //$NON-NLS-1$ //$NON-NLS-2$
        attribute.setType(stringType(50));
        catalog.getAttributes().add(attribute);

        String answer = details(configuration, "Catalog.X.Attribute.Y", false); //$NON-NLS-1$

        assertTrue(answer, answer.startsWith("## Catalog.X.Attribute.Y\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Kind | Attribute (CatalogAttribute) |")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Name | Y |")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Synonym | The attribute |")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Comment | An attribute comment |")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Type | String(50) |")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Indexing | ")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Fill Checking | ")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("## Catalog: X")); //$NON-NLS-1$
    }

    /** A tabular-section attribute is found through the whole address. */
    @Test
    public void aTabularSectionAttributeIsFoundThroughTheWholeAddress()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Catalog catalog = catalog(configuration, "X"); //$NON-NLS-1$
        var section = FACTORY.createCatalogTabularSection();
        section.setName("T"); //$NON-NLS-1$
        catalog.getTabularSections().add(section);
        var attribute = FACTORY.createTabularSectionAttribute();
        attribute.setName("Y"); //$NON-NLS-1$
        attribute.setComment("Inside the section"); //$NON-NLS-1$
        section.getAttributes().add(attribute);

        String answer = details(configuration, "Catalog.X.TabularSection.T.Attribute.Y", false); //$NON-NLS-1$

        assertTrue(answer, answer.startsWith("## Catalog.X.TabularSection.T.Attribute.Y\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Kind | Attribute (TabularSectionAttribute) |")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Comment | Inside the section |")); //$NON-NLS-1$
    }

    /** The card of a tabular section lists the section's attributes. */
    @Test
    public void aTabularSectionCardListsItsAttributes()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Catalog catalog = catalog(configuration, "X"); //$NON-NLS-1$
        var section = FACTORY.createCatalogTabularSection();
        section.setName("T"); //$NON-NLS-1$
        catalog.getTabularSections().add(section);
        var attribute = FACTORY.createTabularSectionAttribute();
        attribute.setName("Price"); //$NON-NLS-1$
        attribute.setType(stringType(10));
        section.getAttributes().add(attribute);

        String answer = details(configuration, "Catalog.X.TabularSection.T", false); //$NON-NLS-1$

        assertTrue(answer, answer.startsWith("## Catalog.X.TabularSection.T\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Kind | TabularSection (CatalogTabularSection) |")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("### Attributes")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Price |  | String(10) |")); //$NON-NLS-1$
    }

    /** The addresses declined by the summary tools are still resolved by the details reader. */
    @Test
    public void syntheticNestedAddressRemainsReadableByMetadataDetails()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Catalog catalog = catalog(configuration, "SyntheticCatalog"); //$NON-NLS-1$
        var section = FACTORY.createCatalogTabularSection();
        section.setName("SyntheticRows"); //$NON-NLS-1$
        catalog.getTabularSections().add(section);

        String address = "Catalog.SyntheticCatalog.TabularSection.SyntheticRows"; //$NON-NLS-1$
        String answer = details(configuration, address, false);

        assertTrue(answer, answer.startsWith("## " + address + "\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Kind | TabularSection")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("**Error:**")); //$NON-NLS-1$
    }

    /** A standard attribute the model stores is read from the model. */
    @Test
    public void aStoredStandardAttributeShowsItsStoredProperties()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Document document = FACTORY.createDocument();
        document.setName("Order"); //$NON-NLS-1$
        configuration.getDocuments().add(document);
        StandardAttribute stored = FACTORY.createStandardAttribute();
        stored.setName("Date"); //$NON-NLS-1$
        stored.setFillChecking(FillChecking.SHOW_ERROR);
        document.getStandardAttributes().add(stored);

        String answer = details(configuration, "Document.Order.StandardAttribute.Date", false); //$NON-NLS-1$

        assertTrue(answer, answer.startsWith("## Document.Order.StandardAttribute.Date\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Kind | StandardAttribute |")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Fill Checking | ShowError |")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("not saved in the model")); //$NON-NLS-1$
    }

    /**
     * A standard attribute the platform provides and the model never stored is answered with the
     * platform defaults, is marked as such, and nothing is written into the model.
     */
    @Test
    public void anUnstoredStandardAttributeIsAnsweredWithPlatformDefaultsAndNothingIsWritten()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Catalog catalog = catalog(configuration, "X"); //$NON-NLS-1$
        // What EDT's derived data puts on a live catalog: a field per standard attribute.
        catalog.getFields().add(standardField("Code")); //$NON-NLS-1$
        catalog.getFields().add(standardField("Description")); //$NON-NLS-1$
        assertEquals(0, catalog.getStandardAttributes().size());

        String answer = details(configuration, "Catalog.X.StandardAttribute.Code", false); //$NON-NLS-1$

        assertTrue(answer, answer.startsWith("## Catalog.X.StandardAttribute.Code\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Kind | StandardAttribute |")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Name | Code |")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("default properties")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("not saved in the model")); //$NON-NLS-1$
        assertEquals("reading must not materialize a standard attribute", 0, //$NON-NLS-1$
            catalog.getStandardAttributes().size());
    }

    /**
     * A standard attribute that is not stored and whose name is not among the owner's standard
     * fields is refused as missing, with the names the platform does provide.
     */
    @Test
    public void anUnknownStandardAttributeNameIsRefusedWithTheProvidedOnes()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Catalog catalog = catalog(configuration, "X"); //$NON-NLS-1$
        catalog.getFields().add(standardField("Code")); //$NON-NLS-1$
        catalog.getFields().add(standardField("Description")); //$NON-NLS-1$

        String answer = details(configuration, "Catalog.X.StandardAttribute.Date", false); //$NON-NLS-1$

        assertTrue(answer, answer.contains("**Error:** no such element: Catalog.X.StandardAttribute.Date")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("Code, Description")); //$NON-NLS-1$
        assertEquals(0, catalog.getStandardAttributes().size());
    }

    /**
     * A standard attribute the model stores is found by its Russian name too. The entry is stored
     * under the English one, so the Russian spelling is translated through the owner's standard
     * fields first, and what is shown is what the model holds - not the platform defaults.
     */
    @Test
    public void aStoredStandardAttributeIsFoundByItsRussianName()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Document document = FACTORY.createDocument();
        document.setName("Order"); //$NON-NLS-1$
        configuration.getDocuments().add(document);
        document.getFields().add(standardField("Date", "\u0414\u0430\u0442\u0430")); //$NON-NLS-1$ //$NON-NLS-2$
        StandardAttribute stored = FACTORY.createStandardAttribute();
        stored.setName("Date"); //$NON-NLS-1$
        stored.setFillChecking(FillChecking.SHOW_ERROR);
        document.getStandardAttributes().add(stored);

        String answer = details(configuration,
            "Document.Order.StandardAttribute.\u0414\u0430\u0442\u0430", false); //$NON-NLS-1$

        assertTrue(answer, answer.startsWith("## Document.Order.StandardAttribute.Date\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Fill Checking | ShowError |")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("not saved in the model")); //$NON-NLS-1$
        assertEquals(1, document.getStandardAttributes().size());
        assertSame(stored, document.getStandardAttributes().get(0));
    }

    /**
     * A standard attribute the model does not store is found by its Russian name too, in any
     * case, and answered with the platform defaults under the English address.
     */
    @Test
    public void anUnstoredStandardAttributeIsFoundByItsRussianNameInAnyCase()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Catalog catalog = catalog(configuration, "X"); //$NON-NLS-1$
        catalog.getFields().add(standardField("Code", "\u041a\u043e\u0434")); //$NON-NLS-1$ //$NON-NLS-2$

        String answer = details(configuration,
            "Catalog.X.StandardAttribute.\u043a\u041e\u0414", false); //$NON-NLS-1$

        assertTrue(answer, answer.startsWith("## Catalog.X.StandardAttribute.Code\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Name | Code |")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("not saved in the model")); //$NON-NLS-1$
        assertEquals(0, catalog.getStandardAttributes().size());
    }

    /**
     * A refusal names each provided standard attribute by both of its spellings, when the model
     * knows a Russian one, and the sentence starts with a capital letter.
     */
    @Test
    public void aRefusalNamesTheProvidedStandardAttributesByBothSpellings()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Catalog catalog = catalog(configuration, "X"); //$NON-NLS-1$
        catalog.getFields().add(standardField("Code", "\u041a\u043e\u0434")); //$NON-NLS-1$ //$NON-NLS-2$
        catalog.getFields().add(standardField("Description", "\u041d\u0430\u0438\u043c\u0435\u043d\u043e\u0432\u0430\u043d\u0438\u0435")); //$NON-NLS-1$ //$NON-NLS-2$

        String answer = details(configuration, "Catalog.X.StandardAttribute.Date", false); //$NON-NLS-1$

        assertTrue(answer, answer.contains(
            "Standard attribute names in Catalog.X: Code (\u041a\u043e\u0434), Description (\u041d\u0430\u0438\u043c\u0435\u043d\u043e\u0432\u0430\u043d\u0438\u0435)")); //$NON-NLS-1$
        assertFalse(answer, answer.contains(" standard attribute names in ")); //$NON-NLS-1$
    }

    /**
     * The kind of a standard attribute is read in any case, English or Russian, and the card opens
     * with the canonical address.
     */
    @Test
    public void theKindOfAStandardAttributeIsReadInAnyCase()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Catalog catalog = catalog(configuration, "X"); //$NON-NLS-1$
        catalog.getFields().add(standardField("Code", "\u041a\u043e\u0434")); //$NON-NLS-1$ //$NON-NLS-2$

        for (String address : new String[] { "Catalog.X.standardattribute.\u041a\u043e\u0434", //$NON-NLS-1$
            "Catalog.X.\u0421\u0442\u0430\u043d\u0434\u0430\u0440\u0442\u043d\u044b\u0439\u0420\u0435\u043a\u0432\u0438\u0437\u0438\u0442.\u041a\u043e\u0434" }) //$NON-NLS-1$
        {
            String answer = details(configuration, address, false);
            assertTrue(address + ":\n" + answer, answer.startsWith("## Catalog.X.StandardAttribute.Code\n")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(address, answer.contains("not saved in the model")); //$NON-NLS-1$
        }
        assertEquals(0, catalog.getStandardAttributes().size());
    }

    /**
     * A standard attribute that is not stored and whose standard fields cannot be read is refused
     * differently from a name the platform does not provide: the model simply cannot tell.
     */
    @Test
    public void anUnreadableStandardFieldListIsRefusedDifferentlyFromAMissingOne()
    {
        Configuration configuration = FACTORY.createConfiguration();
        catalog(configuration, "X"); //$NON-NLS-1$

        String answer = details(configuration, "Catalog.X.StandardAttribute.Date", false); //$NON-NLS-1$

        assertTrue(answer, answer.contains("**Error:** Catalog.X.StandardAttribute.Date is not stored in the model")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("could not be read")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("no such element")); //$NON-NLS-1$
    }

    /** A misspelled name is refused by it, with the names the owner does have. */
    @Test
    public void aMissingElementIsRefusedByNameWithTheOwnersNames()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Catalog catalog = catalog(configuration, "X"); //$NON-NLS-1$
        var attribute = FACTORY.createCatalogAttribute();
        attribute.setName("Description"); //$NON-NLS-1$
        catalog.getAttributes().add(attribute);

        String answer = details(configuration, "Catalog.X.Attribute.Descripton", false); //$NON-NLS-1$

        assertTrue(answer, answer.contains("**Error:** no such element: Catalog.X.Attribute.Descripton")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("Did you mean 'Description'")); //$NON-NLS-1$
        assertEquals(1, catalog.getAttributes().size());
    }

    /** An unknown kind and an odd tail are refused, naming the part that did not resolve. */
    @Test
    public void anUnknownKindAndAnOddTailAreRefused()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Catalog catalog = catalog(configuration, "X"); //$NON-NLS-1$
        var attribute = FACTORY.createCatalogAttribute();
        attribute.setName("Y"); //$NON-NLS-1$
        catalog.getAttributes().add(attribute);

        String unknownKind = details(configuration, "Catalog.X.Atribute.Y", false); //$NON-NLS-1$
        assertTrue(unknownKind, unknownKind.contains("**Error:** unknown child kind 'Atribute'")); //$NON-NLS-1$
        assertTrue(unknownKind, unknownKind.contains("Catalog.X.Atribute.Y")); //$NON-NLS-1$
        assertTrue(unknownKind, unknownKind.contains("Attribute")); //$NON-NLS-1$

        String noCollection = details(configuration, "Catalog.X.Dimension.D", false); //$NON-NLS-1$
        assertTrue(noCollection, noCollection.contains("**Error:** Catalog.X has no Dimension collection")); //$NON-NLS-1$

        String oddTail = details(configuration, "Catalog.X.Attribute", false); //$NON-NLS-1$
        assertTrue(oddTail, oddTail.contains("**Error:** invalid nested address: Catalog.X.Attribute")); //$NON-NLS-1$
        assertFalse(oddTail, oddTail.contains("## Catalog: X")); //$NON-NLS-1$
    }

    /** The Russian spelling of the kinds reaches the same card under the English address. */
    @Test
    public void russianKindsReachTheSameCard()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Catalog catalog = catalog(configuration, "X"); //$NON-NLS-1$
        var attribute = FACTORY.createCatalogAttribute();
        attribute.setName("Y"); //$NON-NLS-1$
        catalog.getAttributes().add(attribute);

        String answer = details(configuration, "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.X.\u0420\u0435\u043a\u0432\u0438\u0437\u0438\u0442.Y", //$NON-NLS-1$
            false);

        assertTrue(answer, answer.startsWith("## Catalog.X.Attribute.Y\n")); //$NON-NLS-1$
    }

    /** A top-level object is still described the way it always was. */
    @Test
    public void aTopLevelObjectIsStillDescribedAsBefore()
    {
        Configuration configuration = FACTORY.createConfiguration();
        catalog(configuration, "X"); //$NON-NLS-1$

        String answer = details(configuration, "Catalog.X", false); //$NON-NLS-1$

        assertTrue(answer, answer.startsWith("## Catalog: X\n")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("### Basic Properties")); //$NON-NLS-1$
    }

    /** {@code full: true} widens the card to every stored property. */
    @Test
    public void fullWidensTheCardToEveryStoredProperty()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Catalog catalog = catalog(configuration, "X"); //$NON-NLS-1$
        var attribute = FACTORY.createCatalogAttribute();
        attribute.setName("Y"); //$NON-NLS-1$
        attribute.setType(stringType(50));
        attribute.setMultiLine(true);
        catalog.getAttributes().add(attribute);

        String answer = details(configuration, "Catalog.X.Attribute.Y", true); //$NON-NLS-1$

        assertTrue(answer, answer.contains("### All Properties")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Type | String(50) |")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Multi Line | Yes |")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("| Choice History On Input | ")); //$NON-NLS-1$
        assertEquals(1, count(answer, "| Name | Y |")); //$NON-NLS-1$
    }

    /** {@code outline} answers with the section map of the card; {@code sections} picks one. */
    @Test
    public void outlineAndSectionsWorkOnANestedCard()
    {
        Configuration configuration = FACTORY.createConfiguration();
        Catalog catalog = catalog(configuration, "X"); //$NON-NLS-1$
        var section = FACTORY.createCatalogTabularSection();
        section.setName("T"); //$NON-NLS-1$
        catalog.getTabularSections().add(section);
        var attribute = FACTORY.createTabularSectionAttribute();
        attribute.setName("Price"); //$NON-NLS-1$
        section.getAttributes().add(attribute);

        String outline = MetadataDetailsReader.objectSection(configuration, "Catalog.X.TabularSection.T", //$NON-NLS-1$
            false, "en", Set.of(), true, VERSION); //$NON-NLS-1$
        assertTrue(outline, outline.contains("| Properties | ")); //$NON-NLS-1$
        assertTrue(outline, outline.contains("| Attributes | 1 |")); //$NON-NLS-1$
        assertFalse(outline, outline.contains("| Price |")); //$NON-NLS-1$

        String onlyAttributes = MetadataDetailsReader.objectSection(configuration, //$NON-NLS-1$
            "Catalog.X.TabularSection.T", false, "en", Set.of("Attributes"), false, VERSION); //$NON-NLS-1$
        assertTrue(onlyAttributes, onlyAttributes.contains("| Price |")); //$NON-NLS-1$
        assertFalse(onlyAttributes, onlyAttributes.contains("| Kind |")); //$NON-NLS-1$
    }

    private static String details(Configuration configuration, String fqn, boolean full)
    {
        return MetadataDetailsReader.objectSection(configuration, fqn, full, "en", null, false, VERSION); //$NON-NLS-1$
    }

    private static Catalog catalog(Configuration configuration, String name)
    {
        Catalog catalog = FACTORY.createCatalog();
        catalog.setName(name);
        configuration.getCatalogs().add(catalog);
        return catalog;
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

    private static com._1c.g5.v8.dt.mcore.Field standardField(String name)
    {
        return standardField(name, null);
    }

    /**
     * A standard field the way EDT's derived data infers it: an English name and, when the
     * platform has a Russian one, that too.
     */
    private static com._1c.g5.v8.dt.mcore.Field standardField(String name, String nameRu)
    {
        var field = McoreFactory.eINSTANCE.createField();
        field.setName(name);
        field.setNameRu(nameRu);
        field.getSourceTypes().add(SourceType.STANDARD_FIELDS);
        return field;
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
