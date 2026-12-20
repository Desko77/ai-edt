/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Language;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

import ru.aiedt.mcp.server.toolkit.ops.EditMetadataTool;

/**
 * The external-object project has no Configuration of its own, but an available parent
 * configuration still names the default language its root synonym belongs to. Without one the
 * fallback stays {@code ru}; an explicit map of languages and the namePrefix policy do not change.
 */
public class AnExternalObjectSynonymUsesTheParentConfigurationLanguageTest
{
    private static Configuration englishConfiguration()
    {
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        Language english = MdClassFactory.eINSTANCE.createLanguage();
        english.setName("English"); //$NON-NLS-1$
        english.setLanguageCode("en"); //$NON-NLS-1$
        configuration.setDefaultLanguage(english);
        return configuration;
    }

    private static MdObject externalObject()
    {
        return MdClassFactory.eINSTANCE.createExternalDataProcessor();
    }

    @Test
    public void aGeneratedSynonymUsesTheDefaultLanguageOfTheParentConfiguration()
    {
        MdObject root = externalObject();
        EditMetadataTool.SynonymResult outcome = BmExternalObjectProjectHelper.applyRootSynonym(
            root, englishConfiguration(), "SalesReport", null); //$NON-NLS-1$

        assertTrue(outcome.applied);
        assertEquals(EditMetadataTool.SYNONYM_SOURCE_GENERATED, outcome.source);
        assertEquals("Sales report", root.getSynonym().get("en")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(root.getSynonym().get("ru")); //$NON-NLS-1$
        assertEquals(1, root.getSynonym().size());
    }

    @Test
    public void anExplicitStringSynonymUsesTheDefaultLanguageOfTheParentConfiguration()
    {
        MdObject root = externalObject();
        EditMetadataTool.SynonymResult outcome = BmExternalObjectProjectHelper.applyRootSynonym(
            root, englishConfiguration(), "SalesReport", "Custom report"); //$NON-NLS-1$

        assertTrue(outcome.applied);
        assertEquals(EditMetadataTool.SYNONYM_SOURCE_EXPLICIT, outcome.source);
        assertEquals("Custom report", root.getSynonym().get("en")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(root.getSynonym().get("ru")); //$NON-NLS-1$
    }

    @Test
    public void withoutAnAvailableParentConfigurationTheSynonymFallsBackToRu()
    {
        MdObject withoutParent = externalObject();
        EditMetadataTool.SynonymResult outcome = BmExternalObjectProjectHelper.applyRootSynonym(
            withoutParent, null, "SalesReport", null); //$NON-NLS-1$

        assertTrue(outcome.applied);
        assertEquals("Sales report", withoutParent.getSynonym().get("ru")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(withoutParent.getSynonym().get("en")); //$NON-NLS-1$

        MdObject withoutDefaultLanguage = externalObject();
        BmExternalObjectProjectHelper.applyRootSynonym(
            withoutDefaultLanguage, MdClassFactory.eINSTANCE.createConfiguration(),
            "SalesReport", null); //$NON-NLS-1$

        assertEquals("Sales report", withoutDefaultLanguage.getSynonym().get("ru")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(withoutDefaultLanguage.getSynonym().get("en")); //$NON-NLS-1$
    }

    @Test
    public void anExplicitLanguageMapIsKeptAsGiven()
    {
        MdObject root = externalObject();
        EditMetadataTool.SynonymResult outcome = BmExternalObjectProjectHelper.applyRootSynonym(
            root, englishConfiguration(), "SalesReport",
            "{\"ru\":\"Мой отчет\",\"en\":\"My report\"}"); //$NON-NLS-1$

        assertTrue(outcome.applied);
        assertEquals(EditMetadataTool.SYNONYM_SOURCE_EXPLICIT, outcome.source);
        assertEquals(2, root.getSynonym().size());
        assertEquals("Мой отчет", root.getSynonym().get("ru")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("My report", root.getSynonym().get("en")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theParentNamePrefixIsNotStrippedFromTheExternalObjectName()
    {
        Configuration parent = englishConfiguration();
        parent.setNamePrefix("Ext_"); //$NON-NLS-1$
        MdObject root = externalObject();
        EditMetadataTool.SynonymResult outcome = BmExternalObjectProjectHelper.applyRootSynonym(
            root, parent, "Ext_SalesReport", null); //$NON-NLS-1$

        assertTrue(outcome.applied);
        assertEquals("Ext_Sales report", root.getSynonym().get("en")); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
