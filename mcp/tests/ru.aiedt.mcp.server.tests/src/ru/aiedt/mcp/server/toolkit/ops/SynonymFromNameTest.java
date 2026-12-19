/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Language;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

import ru.aiedt.mcp.server.support.BmObjectHelper;

/**
 * Covers the synonym a new metadata object is given when the caller does not supply one.
 * <p>
 * An attribute with no synonym is not a cosmetic gap: the technical name is what a user then reads
 * on a form, in a report and in a choice list. The editor never leaves it blank - it splits the
 * name into words - and neither does a reference configuration, where every one of the 2795
 * attributes, 561 resources, 433 dimensions and 437 enum values carries one. These tests pin the
 * splitting, since it has to work on Cyrillic names, which is what the configurations this plugin
 * edits are written in.
 * </p>
 */
public class SynonymFromNameTest
{
    @Test
    public void aCyrillicCompoundNameBecomesWords()
    {
        assertEquals("Валюта документа", //$NON-NLS-1$
            EditMetadataTool.generateSynonymFromName("ВалютаДокумента")); //$NON-NLS-1$
        assertEquals("Дата начала периода действия", //$NON-NLS-1$
            EditMetadataTool.generateSynonymFromName("ДатаНачалаПериодаДействия")); //$NON-NLS-1$
    }

    @Test
    public void aLatinCompoundNameBecomesWords()
    {
        assertEquals("Document currency", //$NON-NLS-1$
            EditMetadataTool.generateSynonymFromName("DocumentCurrency")); //$NON-NLS-1$
    }

    @Test
    public void aSingleWordIsLeftAsItIs()
    {
        assertEquals("Организация", EditMetadataTool.generateSynonymFromName("Организация")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Amount", EditMetadataTool.generateSynonymFromName("Amount")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anAcronymKeepsItsCapitals()
    {
        // Splitting inside an acronym would produce "Сумма Р К С Н общая" - the run of capitals is
        // one word, and only the word that follows it starts a new one.
        assertEquals("Сумма РКСН общая", //$NON-NLS-1$
            EditMetadataTool.generateSynonymFromName("СуммаРКСНОбщая")); //$NON-NLS-1$
    }

    @Test
    public void nothingIsInventedForAnEmptyName()
    {
        assertEquals("", EditMetadataTool.generateSynonymFromName("")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(null, EditMetadataTool.generateSynonymFromName(null));
    }

    /**
     * The owner's examples: the name is split into words and an acronym stays whole. A digit ends
     * a word as a small letter does, which is what the ordinary-form designer already did.
     */
    @Test
    public void theOwnersExamplesAndADigitBoundary()
    {
        assertEquals("Форма списка", //$NON-NLS-1$
            EditMetadataTool.generateSynonymFromName("ФормаСписка")); //$NON-NLS-1$
        assertEquals("Сумма НДС", EditMetadataTool.generateSynonymFromName("СуммаНДС")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Адрес ЭП", EditMetadataTool.generateSynonymFromName("АдресЭП")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Проба2 формы", EditMetadataTool.generateSynonymFromName("Проба2Формы")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Мой_Отчет", EditMetadataTool.generateSynonymFromName("Мой_Отчет")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A nested managed form (the form an owner's Forms collection holds) and a template are
     * MdObjects with a synonym map: the shared writer gives each of them the generated text.
     */
    @Test
    public void aCreatedFormAndTemplateGetTheGeneratedSynonym()
    {
        Configuration configuration = configuration("Расш_", "ru"); //$NON-NLS-1$ //$NON-NLS-2$
        MdObject form = BmObjectHelper.createOwnerScopedObject(
            MdClassFactory.eINSTANCE.createCatalog(), "Form"); //$NON-NLS-1$
        assertNotNull("the nested form model object is reachable", form); //$NON-NLS-1$
        form.setName("Расш_ФормаСписка"); //$NON-NLS-1$

        EditMetadataTool.SynonymResult formSynonym =
            EditMetadataTool.applyMdObjectSynonymToConfiguration(form, null, form.getName(), configuration);
        assertTrue(formSynonym.applied);
        assertEquals("Форма списка", form.getSynonym().get("ru")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(EditMetadataTool.SYNONYM_SOURCE_GENERATED, formSynonym.source);
        assertEquals("Расш_ФормаСписка", form.getName()); //$NON-NLS-1$ //$NON-NLS-2$

        MdObject template = BmObjectHelper.createGenericObject("Template"); //$NON-NLS-1$
        assertNotNull("the template model object is reachable", template); //$NON-NLS-1$
        template.setName("МакетПечати"); //$NON-NLS-1$
        EditMetadataTool.SynonymResult templateSynonym =
            EditMetadataTool.applyMdObjectSynonymToConfiguration(template, null, template.getName(), configuration);
        assertTrue(templateSynonym.applied);
        assertEquals("Макет печати", template.getSynonym().get("ru")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The external data source elements are MdObjects with the ordinary synonym map: they get
     * the words of the name, not the name copied under a hard-coded language.
     */
    @Test
    public void anExternalDataSourceElementGetsTheGeneratedSynonym()
    {
        Configuration configuration = configuration(null, "ru"); //$NON-NLS-1$
        for (String type : new String[] { "Table", "Field", "Function" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            MdObject element = BmObjectHelper.createGenericObject(type);
            assertNotNull(type, element);
            String name = "НоменклатураТоваров"; //$NON-NLS-1$
            element.setName(name);
            EditMetadataTool.SynonymResult synonym =
                EditMetadataTool.applyMdObjectSynonymToConfiguration(element, null, name, configuration);
            assertTrue(type, synonym.applied);
            assertEquals(type, "Номенклатура товаров", element.getSynonym().get("ru")); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(type + " must not copy the technical name", //$NON-NLS-1$
                name.equals(element.getSynonym().get("ru"))); //$NON-NLS-1$
        }
    }

    /**
     * An explicit synonym wins over generation and is kept exactly as given, including a map of
     * languages. The object's name is never changed.
     */
    @Test
    public void anExplicitSynonymIsKeptAsGiven()
    {
        Configuration configuration = configuration("Расш_", "ru"); //$NON-NLS-1$ //$NON-NLS-2$
        MdObject form = BmObjectHelper.createOwnerScopedObject(
            MdClassFactory.eINSTANCE.createCatalog(), "Form"); //$NON-NLS-1$
        form.setName("Расш_ФормаСписка"); //$NON-NLS-1$

        EditMetadataTool.SynonymResult explicit =
            EditMetadataTool.applyMdObjectSynonymToConfiguration(form, "  Мой список  ", form.getName(), configuration); //$NON-NLS-1$
        assertTrue(explicit.applied);
        assertEquals(EditMetadataTool.SYNONYM_SOURCE_EXPLICIT, explicit.source);
        assertEquals("Мой список", form.getSynonym().get("ru")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, form.getSynonym().size());
        assertEquals("Расш_ФормаСписка", form.getName()); //$NON-NLS-1$ //$NON-NLS-2$

        MdObject template = BmObjectHelper.createGenericObject("Template"); //$NON-NLS-1$
        template.setName("МакетПечати"); //$NON-NLS-1$
        EditMetadataTool.SynonymResult translated = EditMetadataTool.applyMdObjectSynonymToConfiguration(template,
            "{\"ru\":\"Печатный макет\",\"en\":\"Print template\"}", template.getName(), //$NON-NLS-1$
            configuration);
        assertTrue(translated.applied);
        assertEquals(EditMetadataTool.SYNONYM_SOURCE_EXPLICIT, translated.source);
        Map<String, String> map = template.getSynonym().map();
        assertEquals("Печатный макет", map.get("ru")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Print template", map.get("en")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(2, map.size());
    }

    /**
     * Only the configuration's own namePrefix is removed, and only when text remains after it.
     * A foreign prefix, an empty prefix, no prefix and a name that is the prefix alone are kept.
     */
    @Test
    public void onlyTheConfiguredPrefixIsRemovedAndOnlyWhenTextRemains()
    {
        Configuration prefixed = configuration("Расш_", "ru"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Форма списка", //$NON-NLS-1$
            EditMetadataTool.generateSynonymFromName("Расш_ФормаСписка", prefixed)); //$NON-NLS-1$
        assertEquals("Сумма НДС", //$NON-NLS-1$
            EditMetadataTool.generateSynonymFromName("Расш_СуммаНДС", prefixed)); //$NON-NLS-1$
        assertEquals("Расш_", EditMetadataTool.generateSynonymFromName("Расш_", prefixed)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Друг_Форма списка", //$NON-NLS-1$
            EditMetadataTool.generateSynonymFromName("Друг_ФормаСписка", prefixed)); //$NON-NLS-1$
        assertEquals("Форма списка", //$NON-NLS-1$
            EditMetadataTool.generateSynonymFromName("ФормаСписка", prefixed)); //$NON-NLS-1$

        Configuration emptyPrefix = configuration("", "ru"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Расш_Форма списка", //$NON-NLS-1$
            EditMetadataTool.generateSynonymFromName("Расш_ФормаСписка", emptyPrefix)); //$NON-NLS-1$
        Configuration absentPrefix = configuration(null, "ru"); //$NON-NLS-1$
        assertEquals("Расш_Форма списка", //$NON-NLS-1$
            EditMetadataTool.generateSynonymFromName("Расш_ФормаСписка", absentPrefix)); //$NON-NLS-1$

        // A name shorter than the prefix is not cut; a whitespace-only prefix is no prefix at all.
        assertEquals("Р", EditMetadataTool.nameWithoutNamePrefix("Р", prefixed)); //$NON-NLS-1$ //$NON-NLS-2$
        Configuration whitespacePrefix = configuration("   ", "ru"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("ФормаСписка", //$NON-NLS-1$
            EditMetadataTool.nameWithoutNamePrefix("ФормаСписка", whitespacePrefix)); //$NON-NLS-1$
        assertEquals("   ФормаСписка", //$NON-NLS-1$
            EditMetadataTool.nameWithoutNamePrefix("   ФормаСписка", whitespacePrefix)); //$NON-NLS-1$
    }

    /**
     * The default language of the configuration decides the code the synonym is written under;
     * a non-Russian configuration must not receive a dangling "ru" entry.
     */
    @Test
    public void theConfigurationDefaultLanguageDecidesTheEntry()
    {
        Configuration english = configuration(null, "en"); //$NON-NLS-1$
        MdObject template = BmObjectHelper.createGenericObject("Template"); //$NON-NLS-1$
        template.setName("ФормаСписка"); //$NON-NLS-1$

        EditMetadataTool.SynonymResult synonym =
            EditMetadataTool.applyMdObjectSynonymToConfiguration(template, null, template.getName(), english);
        assertTrue(synonym.applied);
        assertEquals("Форма списка", template.getSynonym().get("en")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("no synonym is stored under the fallback language", //$NON-NLS-1$
            template.getSynonym().containsKey("ru")); //$NON-NLS-1$
    }

    /** The source of the applied synonym reaches the tag map the tool answers with. */
    @Test
    public void theSynonymSourceIsReportedInTheTags()
    {
        Configuration configuration = configuration(null, "ru"); //$NON-NLS-1$
        MdObject form = BmObjectHelper.createOwnerScopedObject(
            MdClassFactory.eINSTANCE.createCatalog(), "Form"); //$NON-NLS-1$
        form.setName("ФормаСписка"); //$NON-NLS-1$
        EditMetadataTool.SynonymResult generated =
            EditMetadataTool.applyMdObjectSynonymToConfiguration(form, null, form.getName(), configuration);
        BmObjectHelper.Result generatedResult = new BmObjectHelper.Result();
        generatedResult.ok = true;
        EditMetadataTool.addSynonymTags(generatedResult, generated);
        assertEquals("generated", generatedResult.tags.get("synonymSource")); //$NON-NLS-1$ //$NON-NLS-2$

        EditMetadataTool.SynonymResult explicit =
            EditMetadataTool.applyMdObjectSynonymToConfiguration(form, "Мой список", form.getName(), configuration); //$NON-NLS-1$
        BmObjectHelper.Result explicitResult = new BmObjectHelper.Result();
        explicitResult.ok = true;
        EditMetadataTool.addSynonymTags(explicitResult, explicit);
        assertEquals("explicit", explicitResult.tags.get("synonymSource")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A configuration whose default language is the given code and whose name prefix is as given.
     *
     * @param prefix the name prefix; may be <code>null</code> or empty
     * @param languageCode the default language code
     * @return the configuration
     */
    private static Configuration configuration(String prefix, String languageCode)
    {
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        if (prefix != null)
        {
            configuration.setNamePrefix(prefix);
        }
        Language language = MdClassFactory.eINSTANCE.createLanguage();
        language.setName(languageCode);
        language.setLanguageCode(languageCode);
        configuration.setDefaultLanguage(language);
        return configuration;
    }
}
