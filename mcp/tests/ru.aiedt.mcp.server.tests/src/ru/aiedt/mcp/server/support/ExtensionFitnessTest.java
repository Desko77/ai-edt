/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.junit.Test;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.extension.BasicFeatureExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.MdClassExtensionFactory;

/**
 * Guards the check that asks what a release breaks in an extension.
 * <p>
 * Use in-memory EDT configurations to exercise the model walk without workspace projects. A
 * project that is not there is refused by name rather than answered with an empty verdict.
 * </p>
 */
public class ExtensionFitnessTest
{
    @Test
    public void anAbsentExtensionIsRefusedRatherThanAnsweredEmpty()
    {
        ExtensionFitness.Verdict verdict =
            ExtensionFitness.check("no such extension", "no such base");
        assertNotNull("an empty finding list from a project nobody found would be read as a clean "
            + "bill of health", verdict.cannotTell);
        assertTrue(verdict.findings.isEmpty());
    }

    @Test
    public void aRefusalNamesWhichSideIsMissing()
    {
        ExtensionFitness.Verdict verdict = ExtensionFitness.check("no such extension", "nor this");
        assertTrue(verdict.cannotTell, verdict.cannotTell.contains("no such extension"));
    }

    @Test
    public void aFindingCarriesWhatItIsAboutAndWhatHappened()
    {
        // Three fields and all three are load bearing: which coupling, what kind of coupling, and
        // what the release did to it. A finding missing any of them cannot be acted on.
        ExtensionFitness.Finding finding =
            new ExtensionFitness.Finding("Catalog.Products.Price", "attribute type",
                "the type changed: Number -> String");
        assertTrue(finding.object.contains("Price"));
        assertTrue(finding.kind.contains("type"));
        assertTrue(finding.what.contains("Number -> String"));
    }

    /**
     * What the extension keeps is a list of entries, and an entry is not a type.
     * <p>
     * An ordinary composition holds the types themselves, so naming each element names the type.
     * The extension holds one entry per type - a state beside a type - and an entry has no name of
     * its own. Read as an ordinary composition it yields nothing, the two sides never get compared,
     * and a delivery that retyped a borrowed field passes as though it had left it alone. That is
     * what a stand showed: the extension had Number against a delivery holding String, and the
     * check reported no finding at all.
     * </p>
     */
    @Test
    public void aBorrowedTypeIsNamedThroughItsEntry()
    {
        assertEquals("Number",
            ExtensionFitness.MdChildren.renderBorrowed(new Composition(new Entry(new Named("Number")))));
    }

    @Test
    public void severalBorrowedTypesRenderInAStableOrder()
    {
        // Sorted, so the same composition renders the same way whichever order it is held in -
        // otherwise two identical types compare unequal and every borrowed field cries wolf.
        String forwards = ExtensionFitness.MdChildren.renderBorrowed(
            new Composition(new Entry(new Named("String")), new Entry(new Named("Number"))));
        String backwards = ExtensionFitness.MdChildren.renderBorrowed(
            new Composition(new Entry(new Named("Number")), new Entry(new Named("String"))));
        assertEquals(forwards, backwards);
        assertEquals("Number, String", forwards);
    }

    @Test
    public void whatCannotBeReadIsNothing()
    {
        // An empty name would compare equal to another empty name, which is how two sides that
        // were never read come to look like two sides that agree. Nothing readable here, so
        // nothing is the answer.
        assertNull(ExtensionFitness.MdChildren.renderBorrowed(null));
        assertNull(ExtensionFitness.MdChildren.renderBorrowed("not a composition at all"));
    }

    @Test
    public void aCompositionWithNoEntriesIsAnAnswerOfItsOwn()
    {
        // Measured on a real extension: an adopted attribute the extension never retyped carries
        // <typeExtension/> with nothing in it. That is a record - "I take whatever the delivery
        // has" - and not a failure to read one. Told apart from unreadable because the caller does
        // different things with them: this one is skipped, the other is reported.
        assertEquals(ExtensionFitness.MdChildren.NO_OPINION,
            ExtensionFitness.MdChildren.renderBorrowed(new Composition()));
    }

    @Test
    public void noOpinionIsNotAName()
    {
        // The hazard the older wording guarded: a value that renders as a name and compares equal
        // to another empty one. It has to stay distinguishable from any real type name.
        assertTrue(ExtensionFitness.MdChildren.NO_OPINION.isEmpty());
        assertNull(ExtensionFitness.MdChildren.renderBorrowed(
            new Composition(new Entry(new Named("")))));
    }

    @Test
    public void aSameNamedReplacementDoesNotMatchTheAdoptionLink()
    {
        Catalog extension = adoptedCatalog();
        Catalog delivery = catalog(extension.getUuid());

        assertOnlyFinding(checkModels(extension, delivery), "Catalog.Products", "object UUID",
            "the delivery has a different object under this name (UUID mismatch)");
    }

    @Test
    public void matchingSourceUuidsProduceNoFindingEvenWhenTheExtensionHasItsOwnUuids()
    {
        Catalog extension = adoptedCatalog();
        Catalog delivery = catalog(extension.getExtendedConfigurationObject());
        CatalogAttribute field = borrowedAttribute();
        extension.getAttributes().add(field);
        delivery.getAttributes().add(attribute(field.getExtendedConfigurationObject()));

        ExtensionFitness.Verdict verdict = checkModels(extension, delivery);
        assertEquals(1, verdict.adoptedObjects);
        assertTrue(verdict.findings.isEmpty());
    }

    @Test
    public void aSameNamedAttributeReplacementIsReportedEvenWithoutAControlledType()
    {
        Catalog extension = adoptedCatalog();
        Catalog delivery = catalog(extension.getExtendedConfigurationObject());
        CatalogAttribute field = borrowedAttribute();
        extension.getAttributes().add(field);
        delivery.getAttributes().add(attribute(field.getUuid()));

        assertOnlyFinding(checkModels(extension, delivery), "Catalog.Products.Price", "attribute UUID",
            "the delivery has a different attribute under this name (UUID mismatch)");
    }

    @Test
    public void aMissingDeliveryAttributeUuidIsNotAgreement()
    {
        Catalog extension = adoptedCatalog();
        Catalog delivery = catalog(extension.getExtendedConfigurationObject());
        extension.getAttributes().add(borrowedAttribute());
        delivery.getAttributes().add(attribute(null));

        assertOnlyFinding(checkModels(extension, delivery), "Catalog.Products.Price", "attribute UUID",
            "the UUID could not be read on the delivery's side, so nothing was compared");
    }

    /**
     * An adopted address with no link has no base to compare with, and that is one condition of
     * the project - counted once, not reported per object.
     * <p>
     * Measured on a real extension: 46 adopted objects carried {@code objectBelonging=Adopted}
     * and no {@code extendedConfigurationObject}, and the check answered 52 findings that each
     * said the UUID could not be read. The one real finding among them was unreadable.
     * </p>
     */
    @Test
    public void anAdoptedObjectWithNoLinkIsOneSummaryFinding()
    {
        Catalog extension = adoptedCatalog();
        extension.setExtendedConfigurationObject(null);

        ExtensionFitness.Verdict verdict = checkModels(extension, catalog(extension.getUuid()));
        assertOnlySummary(verdict, "1 adopted object and 0 adopted attributes");
        assertEquals(1, verdict.unlinkedObjects);
        assertEquals(0, verdict.unlinkedAttributes);
    }

    /**
     * A project where every adopted object lacks a link answers with the summary alone: no
     * per-object UUID line is left to be read as one more thing to fix.
     */
    @Test
    public void aProjectWhereEveryAdoptedObjectLacksALinkIsOneSummaryFinding()
    {
        Catalog first = adoptedCatalogWithoutLink();
        first.setName("First"); //$NON-NLS-1$
        first.getAttributes().add(borrowedAttributeWithoutLink());
        Catalog second = adoptedCatalogWithoutLink();
        second.setName("Second"); //$NON-NLS-1$
        Catalog firstDelivery = catalog("First", first.getUuid()); //$NON-NLS-1$
        firstDelivery.getAttributes().add(attribute(UUID.randomUUID()));
        Catalog secondDelivery = catalog("Second", second.getUuid()); //$NON-NLS-1$

        ExtensionFitness.Verdict verdict = checkModels(List.of(first, second),
            List.of(firstDelivery, secondDelivery));

        assertEquals(2, verdict.adoptedObjects);
        assertOnlySummary(verdict, "2 adopted objects and 1 adopted attribute");
        assertEquals(2, verdict.unlinkedObjects);
        assertEquals(1, verdict.unlinkedAttributes);
        ExtensionFitness.Finding summary = verdict.findings.get(0);
        assertEquals("Examples: Catalog.First, Catalog.First.Price, Catalog.Second", //$NON-NLS-1$
            summary.what.substring(summary.what.indexOf("Examples: "), //$NON-NLS-1$
                summary.what.indexOf(". update_borrowed"))); //$NON-NLS-1$
    }

    /**
     * The summary does not replace the check: a linked project still reports what the release did
     * to each borrowed object, and carries no summary at all.
     */
    @Test
    public void aLinkedProjectKeepsItsPerObjectFindingsAndNoSummary()
    {
        Catalog extension = adoptedCatalog();
        ExtensionFitness.Verdict verdict = checkModels(extension, catalog(UUID.randomUUID()));

        assertOnlyFinding(verdict, "Catalog.Products", "object UUID", //$NON-NLS-1$ //$NON-NLS-2$
            "the delivery has a different object under this name (UUID mismatch)"); //$NON-NLS-1$
        assertEquals(0, verdict.unlinkedObjects);
        assertEquals(0, verdict.unlinkedAttributes);
    }

    /**
     * The summary comes last, and the answer says how many objects and attributes it stands for
     * and how to link them - the two facts the 52 flat lines did not give.
     */
    @Test
    public void aMixedProjectKeepsTheRealFindingsBeforeTheSummary()
    {
        Catalog linked = adoptedCatalog();
        linked.setName("Linked"); //$NON-NLS-1$
        Catalog linkedDelivery = catalog("Linked", UUID.randomUUID()); //$NON-NLS-1$

        Catalog unlinked = adoptedCatalogWithoutLink();
        unlinked.setName("Unlinked"); //$NON-NLS-1$
        unlinked.getAttributes().add(borrowedAttributeWithoutLink());
        Catalog unlinkedDelivery = catalog("Unlinked", unlinked.getUuid()); //$NON-NLS-1$
        unlinkedDelivery.getAttributes().add(attribute(UUID.randomUUID()));

        ExtensionFitness.Verdict verdict = checkModels(List.of(linked, unlinked),
            List.of(linkedDelivery, unlinkedDelivery));

        assertEquals(2, verdict.findings.size());
        ExtensionFitness.Finding real = verdict.findings.get(0);
        assertEquals("Catalog.Linked", real.object); //$NON-NLS-1$
        assertEquals("the delivery has a different object under this name (UUID mismatch)", //$NON-NLS-1$
            real.what);
        ExtensionFitness.Finding summary = verdict.findings.get(1);
        assertEquals("adoption link", summary.kind); //$NON-NLS-1$
        assertEquals("1 adopted object and 1 adopted attribute", summary.object); //$NON-NLS-1$
        assertEquals(1, verdict.unlinkedObjects);
        assertEquals(1, verdict.unlinkedAttributes);
        assertTrue(summary.what, summary.what.contains("update_borrowed lists every one of them " //$NON-NLS-1$
            + "under notChecked")); //$NON-NLS-1$
        assertTrue(summary.what,
            summary.what.contains("borrow_object (borrow_child for a borrowed attribute) writes it")); //$NON-NLS-1$
    }

    /**
     * An unlinked attribute is the same condition as an unlinked object: counted in the summary,
     * not compared with a same-named delivery attribute whose UUID may belong to another thing.
     */
    @Test
    public void anUnlinkedAttributeIsCountedOnceRatherThanCompared()
    {
        Catalog extension = adoptedCatalog();
        Catalog delivery = catalog(extension.getExtendedConfigurationObject());
        CatalogAttribute field = borrowedAttributeWithoutLink();
        extension.getAttributes().add(field);
        delivery.getAttributes().add(attribute(null));

        ExtensionFitness.Verdict verdict = checkModels(extension, delivery);
        assertOnlySummary(verdict, "0 adopted objects and 1 adopted attribute");
        assertEquals(0, verdict.unlinkedObjects);
        assertEquals(1, verdict.unlinkedAttributes);
    }

    @Test
    public void aNativeAttributeHasNoSourceUuidToCompare()
    {
        Catalog extension = adoptedCatalog();
        Catalog delivery = catalog(extension.getExtendedConfigurationObject());
        extension.getAttributes().add(attribute(UUID.randomUUID()));
        delivery.getAttributes().add(attribute(UUID.randomUUID()));

        ExtensionFitness.Verdict verdict = checkModels(extension, delivery);
        assertEquals(1, verdict.adoptedObjects);
        assertTrue(verdict.findings.isEmpty());
    }

    private static ExtensionFitness.Verdict checkModels(Catalog extension, Catalog delivery)
    {
        return checkModels(List.of(extension), List.of(delivery));
    }

    private static ExtensionFitness.Verdict checkModels(List<Catalog> extension,
        List<Catalog> delivery)
    {
        Configuration extConfig = MdClassFactory.eINSTANCE.createConfiguration();
        Configuration deliveryConfig = MdClassFactory.eINSTANCE.createConfiguration();
        extConfig.getCatalogs().addAll(extension);
        deliveryConfig.getCatalogs().addAll(delivery);
        ExtensionFitness.Verdict verdict = new ExtensionFitness.Verdict();
        ExtensionFitness.walk(extConfig, deliveryConfig, verdict);
        return verdict;
    }

    private static void assertOnlyFinding(ExtensionFitness.Verdict verdict, String object, String kind,
        String what)
    {
        assertEquals(1, verdict.findings.size());
        ExtensionFitness.Finding finding = verdict.findings.get(0);
        assertEquals(object, finding.object);
        assertEquals(kind, finding.kind);
        assertEquals(what, finding.what);
    }

    /**
     * Asserts the answer is the one summary finding for addresses without an adoption link.
     *
     * @param verdict the answer
     * @param affected the count phrase the finding is about
     */
    private static void assertOnlySummary(ExtensionFitness.Verdict verdict, String affected)
    {
        assertEquals("the linked objects keep their own findings and the unlinked ones are one " //$NON-NLS-1$
            + "summary: " + verdict.findings, 1, verdict.findings.size());
        ExtensionFitness.Finding summary = verdict.findings.get(0);
        assertEquals("adoption link", summary.kind); //$NON-NLS-1$
        assertEquals(affected, summary.object);
        assertEquals(ExtensionFitness.describeAffected(verdict.unlinkedObjects,
            verdict.unlinkedAttributes), summary.object);
    }

    private static Catalog adoptedCatalog()
    {
        Catalog catalog = catalog(UUID.randomUUID());
        catalog.setObjectBelonging(ObjectBelonging.ADOPTED);
        catalog.setExtendedConfigurationObject(UUID.randomUUID());
        return catalog;
    }

    private static Catalog adoptedCatalogWithoutLink()
    {
        Catalog catalog = adoptedCatalog();
        catalog.setExtendedConfigurationObject(null);
        return catalog;
    }

    private static Catalog catalog(UUID uuid)
    {
        return catalog("Products", uuid); //$NON-NLS-1$
    }

    private static Catalog catalog(String name, UUID uuid)
    {
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName(name);
        catalog.setUuid(uuid);
        return catalog;
    }

    private static CatalogAttribute borrowedAttribute()
    {
        CatalogAttribute attribute = attribute(UUID.randomUUID());
        attribute.setObjectBelonging(ObjectBelonging.ADOPTED);
        attribute.setExtendedConfigurationObject(UUID.randomUUID());
        attribute.setType(null);
        BasicFeatureExtension block = MdClassExtensionFactory.eINSTANCE.createBasicFeatureExtension();
        block.setTypeExtension(MdClassExtensionFactory.eINSTANCE.createTypeDescriptionExtension());
        attribute.setExtension(block);
        return attribute;
    }

    private static CatalogAttribute borrowedAttributeWithoutLink()
    {
        CatalogAttribute attribute = borrowedAttribute();
        attribute.setExtendedConfigurationObject(null);
        return attribute;
    }

    private static CatalogAttribute attribute(UUID uuid)
    {
        CatalogAttribute attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        attribute.setName("Price");
        attribute.setUuid(uuid);
        TypeDescription type = McoreFactory.eINSTANCE.createTypeDescription();
        Type string = McoreFactory.eINSTANCE.createType();
        string.setName("String");
        type.getTypes().add(string);
        attribute.setType(type);
        return attribute;
    }

    /** Stands in for the extension composition block: it answers getTypes with its entries. */
    public static final class Composition
    {
        private final List<Entry> entries;

        Composition(Entry... entries)
        {
            this.entries = Arrays.asList(entries);
        }

        public List<Entry> getTypes()
        {
            return entries;
        }
    }

    /** Stands in for one entry: a state beside a type, and no name of its own. */
    public static final class Entry
    {
        private final Named type;

        Entry(Named type)
        {
            this.type = type;
        }

        public String getState()
        {
            return "Checked";
        }

        public Named getType()
        {
            return type;
        }
    }

    /** Stands in for the type an entry points at. */
    public static final class Named
    {
        private final String name;

        Named(String name)
        {
            this.name = name;
        }

        public String getName()
        {
            return name;
        }
    }
}
