/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.StandardAttribute;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.SourceType;
import com._1c.g5.v8.dt.platform.version.Version;

import ru.aiedt.mcp.server.support.BmObjectHelper.ChildResolution;
import ru.aiedt.mcp.server.support.BmObjectHelper.ChildResolution.Status;

/**
 * The reading walk over a child address writes nothing to the model, and says where it stopped.
 * <p>
 * The writing walk materializes a standard attribute the owner does not store yet, because a
 * property has to be set on something. A reader that did the same would leave a fresh entry in the
 * model for every agent that merely asked about {@code StandardAttribute.Date} - so the two
 * variants share the kind list and the walk, and part ways only at that one point.
 * </p>
 */
public class AChildAddressIsReadWithoutWritingTheModelTest
{
    private static final MdClassFactory FACTORY = MdClassFactory.eINSTANCE;

    private static final String[] ATTRIBUTE_Y = { "Catalog", "X", "Attribute", "Y" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    private static final String[] STANDARD_CODE = { "Catalog", "X", "StandardAttribute", "Code" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /** The writing walk still materializes a standard attribute, as it always did. */
    @Test
    public void theWritingWalkStillMaterializesAStandardAttribute()
    {
        Catalog catalog = catalog();

        EObject found = BmObjectHelper.resolveChildByPath(catalog, STANDARD_CODE, 2);

        assertNotNull(found);
        assertEquals(1, catalog.getStandardAttributes().size());
    }

    /** The reading walk answers a stored child and leaves the standard attributes alone. */
    @Test
    public void theReadingWalkAnswersAStoredChildAndWritesNothing()
    {
        Catalog catalog = catalog();
        var attribute = FACTORY.createCatalogAttribute();
        attribute.setName("Y"); //$NON-NLS-1$
        catalog.getAttributes().add(attribute);

        ChildResolution resolution = BmObjectHelper.resolveChildReadOnly(catalog, ATTRIBUTE_Y, 2, null);

        assertEquals(Status.RESOLVED, resolution.status);
        assertSame(attribute, resolution.object);
        assertEquals(List.of(attribute), resolution.path);
        assertEquals(0, catalog.getStandardAttributes().size());
    }

    /**
     * A standard attribute the platform provides and the model never stored is answered with the
     * platform default - an object that hangs off no owner - and the model is left alone.
     */
    @Test
    public void anUnstoredStandardAttributeIsAnsweredByADefaultThatHangsOffNoOwner()
    {
        Catalog catalog = catalog();
        catalog.getFields().add(standardField("Code")); //$NON-NLS-1$
        assertEquals(0, catalog.getStandardAttributes().size());

        ChildResolution resolution =
            BmObjectHelper.resolveChildReadOnly(catalog, STANDARD_CODE, 2, Version.LATEST);

        assertEquals(Status.DEFAULTS, resolution.status);
        assertTrue(resolution.object instanceof StandardAttribute);
        assertEquals("Code", ((StandardAttribute)resolution.object).getName()); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull("the default is a separate object, not a child of the catalog", //$NON-NLS-1$
            resolution.object.eContainer());
        assertEquals(0, catalog.getStandardAttributes().size());
    }

    /** A name the platform does not provide is a miss, among the ones it does. */
    @Test
    public void anUnknownStandardAttributeNameIsNotFoundAmongTheProvidedOnes()
    {
        Catalog catalog = catalog();
        catalog.getFields().add(standardField("Code")); //$NON-NLS-1$
        catalog.getFields().add(standardField("Description")); //$NON-NLS-1$

        ChildResolution resolution = BmObjectHelper.resolveChildReadOnly(catalog,
            new String[] { "Catalog", "X", "StandardAttribute", "Date" }, 2, Version.LATEST); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertEquals(Status.NOT_FOUND, resolution.status);
        assertNull(resolution.object);
        assertSame(catalog, resolution.owner);
        assertEquals("StandardAttribute", resolution.kind); //$NON-NLS-1$
        assertEquals("Date", resolution.name); //$NON-NLS-1$
        assertEquals(List.of("Code", "Description"), resolution.available); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, catalog.getStandardAttributes().size());
    }

    /**
     * An object whose standard fields cannot be read - a bare one, or one whose derived data has
     * not run - cannot tell a missing standard attribute from a name the platform never provided,
     * and the answer says so instead of claiming a miss.
     */
    @Test
    public void anObjectWithoutStandardFieldsCannotTellAndSaysSo()
    {
        Catalog catalog = catalog();

        ChildResolution resolution =
            BmObjectHelper.resolveChildReadOnly(catalog, STANDARD_CODE, 2, Version.LATEST);

        assertEquals(Status.UNVERIFIED, resolution.status);
        assertNull(resolution.object);
        assertEquals(0, catalog.getStandardAttributes().size());
    }

    /** The other ways an address fails are told apart, each with what the owner does have. */
    @Test
    public void aMissingNameAnAbsentCollectionAndAnOddTailAreToldApart()
    {
        Catalog catalog = catalog();
        var attribute = FACTORY.createCatalogAttribute();
        attribute.setName("Ref"); //$NON-NLS-1$
        catalog.getAttributes().add(attribute);

        ChildResolution missing = BmObjectHelper.resolveChildReadOnly(catalog, ATTRIBUTE_Y, 2, null);
        assertEquals(Status.NOT_FOUND, missing.status);
        assertEquals("Y", missing.name); //$NON-NLS-1$
        assertEquals("Attribute", missing.kind); //$NON-NLS-1$
        assertEquals(List.of("Ref"), missing.available); //$NON-NLS-1$

        ChildResolution absent = BmObjectHelper.resolveChildReadOnly(catalog,
            new String[] { "Catalog", "X", "Dimension", "D" }, 2, null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(Status.NO_COLLECTION, absent.status);
        assertEquals("Dimension", absent.kind); //$NON-NLS-1$
        assertEquals(List.of("Attribute"), absent.available); //$NON-NLS-1$

        ChildResolution odd = BmObjectHelper.resolveChildReadOnly(catalog,
            new String[] { "Catalog", "X", "Attribute" }, 2, null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(Status.MALFORMED, odd.status);
        assertNull(odd.kind);
    }

    /** A nested path resolves pair by pair, and the path records every step. */
    @Test
    public void aNestedPathResolvesPairByPair()
    {
        Catalog catalog = catalog();
        var section = FACTORY.createCatalogTabularSection();
        section.setName("T"); //$NON-NLS-1$
        catalog.getTabularSections().add(section);
        var attribute = FACTORY.createTabularSectionAttribute();
        attribute.setName("Y"); //$NON-NLS-1$
        section.getAttributes().add(attribute);

        ChildResolution resolution = BmObjectHelper.resolveChildReadOnly(catalog,
            new String[] { "Catalog", "X", "TabularSection", "T", "Attribute", "Y" }, 2, null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$

        assertEquals(Status.RESOLVED, resolution.status);
        assertSame(attribute, resolution.object);
        assertEquals(List.of(section, attribute), resolution.path);
    }

    /**
     * The Russian spelling of a standard attribute reaches the entry the model stores under the
     * English one: the name is translated through the owner's standard fields, where both
     * spellings live.
     */
    @Test
    public void aRussianNameReachesTheStoredStandardAttributeThroughTheFields()
    {
        Document document = document();
        document.getFields().add(standardField("Date", "\u0414\u0430\u0442\u0430")); //$NON-NLS-1$ //$NON-NLS-2$
        StandardAttribute stored = FACTORY.createStandardAttribute();
        stored.setName("Date"); //$NON-NLS-1$
        document.getStandardAttributes().add(stored);

        ChildResolution resolution = BmObjectHelper.resolveChildReadOnly(document,
            new String[] { "Document", "X", "StandardAttribute", "\u0414\u0430\u0442\u0430" }, 2, null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertEquals(Status.RESOLVED, resolution.status);
        assertSame(stored, resolution.object);
        assertEquals(1, document.getStandardAttributes().size());
    }

    /**
     * The Russian spelling of a standard attribute the model does not store answers the platform
     * default under the English name, in any case, and writes nothing.
     */
    @Test
    public void aRussianNameOfAnUnstoredStandardAttributeAnswersTheDefaultUnderTheEnglishName()
    {
        Document document = document();
        document.getFields().add(standardField("Date", "\u0414\u0430\u0442\u0430")); //$NON-NLS-1$ //$NON-NLS-2$

        ChildResolution resolution = BmObjectHelper.resolveChildReadOnly(document,
            new String[] { "Document", "X", "StandardAttribute", "\u0434\u0410\u0422\u0410" }, 2, Version.LATEST); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertEquals(Status.DEFAULTS, resolution.status);
        assertEquals("Date", ((StandardAttribute)resolution.object).getName()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, document.getStandardAttributes().size());
    }

    /** A missing standard attribute is refused with both spellings of the ones the platform provides. */
    @Test
    public void aMissingStandardAttributeIsRefusedWithBothSpellings()
    {
        Catalog catalog = catalog();
        catalog.getFields().add(standardField("Code", "\u041a\u043e\u0434")); //$NON-NLS-1$ //$NON-NLS-2$
        catalog.getFields().add(standardField("Description", null)); //$NON-NLS-1$ //$NON-NLS-2$

        ChildResolution resolution = BmObjectHelper.resolveChildReadOnly(catalog,
            new String[] { "Catalog", "X", "StandardAttribute", "Date" }, 2, Version.LATEST); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(Status.NOT_FOUND, resolution.status);
        assertEquals(List.of("Code (\u041a\u043e\u0434)", "Description"), resolution.available); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * The writing walk is not changed by the Russian spelling. It never reaches a stored entry
     * through it, and it creates nothing under it - least of all an entry with a Russian name.
     */
    @Test
    public void theWritingWalkCreatesNothingForARussianName()
    {
        Document document = document();
        document.getFields().add(standardField("Date", "\u0414\u0430\u0442\u0430")); //$NON-NLS-1$ //$NON-NLS-2$
        String[] address = { "Document", "X", "StandardAttribute", "\u0414\u0430\u0442\u0430" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertNull(BmObjectHelper.resolveChildByPath(document, address, 2));
        assertEquals(0, document.getStandardAttributes().size());

        StandardAttribute stored = FACTORY.createStandardAttribute();
        stored.setName("Date"); //$NON-NLS-1$
        document.getStandardAttributes().add(stored);
        assertNull(BmObjectHelper.resolveChildByPath(document, address, 2));
        assertEquals(1, document.getStandardAttributes().size());
        assertEquals("Date", document.getStandardAttributes().get(0).getName()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static Document document()
    {
        Document document = FACTORY.createDocument();
        document.setName("X"); //$NON-NLS-1$
        return document;
    }

    /**
     * The reading walk reads the kind of a standard attribute in any spelling and case, English
     * or Russian, so an unstored attribute is answered whatever way the kind was written.
     */
    @Test
    public void theReadingWalkReadsTheStandardAttributeKindInAnyCase()
    {
        Catalog catalog = catalog();
        catalog.getFields().add(standardField("Code", "\u041a\u043e\u0434")); //$NON-NLS-1$ //$NON-NLS-2$
        for (String kind : List.of("standardattribute", "STANDARDATTRIBUTE", //$NON-NLS-1$
            "\u0441\u0442\u0430\u043d\u0434\u0430\u0440\u0442\u043d\u044b\u0439\u0440\u0435\u043a\u0432\u0438\u0437\u0438\u0442", //$NON-NLS-1$
            "\u0421\u0442\u0430\u043d\u0434\u0430\u0440\u0442\u043d\u044b\u0439\u0420\u0435\u043a\u0432\u0438\u0437\u0438\u0442")) //$NON-NLS-1$
        {
            ChildResolution resolution = BmObjectHelper.resolveChildReadOnly(catalog,
                new String[] { "Catalog", "X", kind, "\u041a\u043e\u0434" }, 2, Version.LATEST); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertEquals(kind, Status.DEFAULTS, resolution.status);
            assertEquals(kind, "Code", ((StandardAttribute)resolution.object).getName()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        assertEquals(0, catalog.getStandardAttributes().size());

        // The writing walk keeps its exact spelling, as it always has: a lower-case kind
        // materializes nothing there.
        Catalog bare = catalog();
        assertNull(BmObjectHelper.resolveChildByPath(bare,
            new String[] { "Catalog", "X", "standardattribute", "Code" }, 2)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(0, bare.getStandardAttributes().size());
    }

    private static Catalog catalog()
    {
        Catalog catalog = FACTORY.createCatalog();
        catalog.setName("X"); //$NON-NLS-1$
        return catalog;
    }

    private static com._1c.g5.v8.dt.mcore.Field standardField(String name)
    {
        return standardField(name, null);
    }

    private static com._1c.g5.v8.dt.mcore.Field standardField(String name, String nameRu)
    {
        var field = McoreFactory.eINSTANCE.createField();
        field.setName(name);
        field.setNameRu(nameRu);
        field.getSourceTypes().add(SourceType.STANDARD_FIELDS);
        return field;
    }
}
