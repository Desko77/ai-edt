/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.support.BmDcsHelper;
import ru.aiedt.mcp.server.support.ErrorTags;
import ru.aiedt.mcp.server.support.MetadataGuards;
import ru.aiedt.mcp.server.support.OperationParameters;
import ru.aiedt.mcp.server.support.UnreadArguments;

/**
 * A settings write changes the settings variant a call names, and no other.
 * <p>
 * Reported on 1.3.2: a filter, a grouping or a selected field written with a {@code variantName}
 * landed in the first variant whatever the name said. Only {@code set_settings_parameter} looked
 * the name up; every other settings operation reached its settings through a helper that took the
 * first variant, so the argument was dropped and the answer read as success.
 * </p>
 * <p>
 * A schema with two or more variants now refuses a settings write that names none, and says which
 * variants there are and how to add one. A schema with one variant, and one with none, take the
 * write as they always did.
 * </p>
 * <p>
 * Run against a composition schema built from {@code DcsFactory.eINSTANCE}, which needs no
 * workspace. The variants and what they hold are built through the model and not through the
 * operations under test, so a resolver that wrote into the first variant could not build the
 * fixture that exposes it.
 * </p>
 */
public class ASettingsWriteGoesToTheNamedVariantOnlyTest
{
    /** The first variant of the schema, the one the defect wrote into. */
    private static final String FIRST = "Основной"; //$NON-NLS-1$

    /** The variant the calls name. */
    private static final String NAMED = "Расширенный"; //$NON-NLS-1$

    /** The wire name of the refusal. */
    private static final String NOTICE_TAG = ErrorTags.SETTINGS_VARIANT_REQUIRED.wire();

    private DcsWorkshopTool tool;

    private EObject schema;

    /**
     * Builds an empty composition schema and pins the output parameters the platform is asked for.
     */
    @Before
    public void buildASchema()
    {
        Object built = BmDcsHelper.createElement("createDataCompositionSchema"); //$NON-NLS-1$
        Assume.assumeTrue("the composition model is not in this runtime", //$NON-NLS-1$
            built instanceof EObject);
        schema = (EObject)built;
        tool = new DcsWorkshopTool();
        // set_output_parameter checks its name against the platform's output parameters. That set
        // is built by the platform-version bundles of the EDT installation, which answer only for
        // the versions they carry, so the set the check reads is pinned to one spelling pair.
        DcsWorkshopTool.outputParameterNamesForTests =
            Collections.unmodifiableList(Arrays.<String[]>asList(new String[] { "Заголовок", "Title" })); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Puts the output parameter names back the way the production path reads them.
     */
    @After
    public void clearThePinnedNames()
    {
        DcsWorkshopTool.outputParameterNamesForTests = null;
    }

    // -----------------------------------------------------------------------
    // The variant that was named
    // -----------------------------------------------------------------------

    /**
     * The reported defect: a filter, a grouping and a selected field written with a variant name
     * land in that variant, and the first one keeps what it had.
     *
     * @throws Exception if a call refuses
     */
    @Test
    public void aFilterAGroupingAndASelectedFieldGoToTheVariantThatWasNamed() throws Exception
    {
        twoVariants();
        EObject first = settingsOf(FIRST);
        EObject named = settingsOf(NAMED);
        EObject firstBefore = EcoreUtil.copy(first);
        EObject namedBefore = EcoreUtil.copy(named);

        run("add_filter", "field", "Клиент", "value", "1", "variantName", NAMED); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        run("add_grouping", "field", "Номенклатура", "variantName", NAMED); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        run("add_settings_selected_field", "field", "Сумма", "variantName", NAMED); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertFalse("the variant that was named is the one the three writes changed", //$NON-NLS-1$
            EcoreUtil.equals(namedBefore, named));
        assertEquals("the filter went in beside the one that was there", 2, //$NON-NLS-1$
            containerSize(named, "filter")); //$NON-NLS-1$
        assertEquals("the grouping went into the structure", 1, structureSize(named)); //$NON-NLS-1$
        assertEquals("the selected field went in beside the one that was there", 2, //$NON-NLS-1$
            containerSize(named, "selection")); //$NON-NLS-1$
        assertTrue("the first variant is exactly as it was", EcoreUtil.equals(firstBefore, first)); //$NON-NLS-1$
        assertEquals("it kept its one filter item", 1, containerSize(first, "filter")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("and no grouping", 0, structureSize(first)); //$NON-NLS-1$
        assertEquals("and its one selected field", 1, containerSize(first, "selection")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("and no variant appeared or disappeared", Arrays.asList(FIRST, NAMED), //$NON-NLS-1$
            variantNames());
    }

    /**
     * Every operation of the settings half changes the variant it names and leaves the other one
     * alone. The table is held to the catalog, so a settings operation added later has to be given
     * its own line here rather than slipping past unverified.
     *
     * @throws Exception if a call refuses
     */
    @Test
    public void everySettingsOperationChangesTheNamedVariantAndLeavesTheOtherAlone() throws Exception
    {
        Map<String, String[]> writes = settingsWrites();
        assertEquals("the settings half of the catalog changed - this table has to follow it", //$NON-NLS-1$
            DcsWorkshopTool.SETTINGS_OPS, writes.keySet());
        List<String> wroteNothing = new ArrayList<>();
        List<String> wroteElsewhere = new ArrayList<>();
        for (Map.Entry<String, String[]> write : writes.entrySet())
        {
            rebuild();
            twoVariants();
            declareAPeriodParameter();
            EObject firstBefore = EcoreUtil.copy(settingsOf(FIRST));
            EObject namedBefore = EcoreUtil.copy(settingsOf(NAMED));

            try
            {
                tool.applyToSchemaForTest(write.getKey(), withVariant(write.getValue()), schema);
            }
            catch (Exception refused)
            {
                throw new AssertionError(write.getKey() //$NON-NLS-1$
                    + " refused instead of writing into the variant that was named: " + refused, refused); //$NON-NLS-1$
            }

            if (EcoreUtil.equals(namedBefore, settingsOf(NAMED)))
            {
                wroteNothing.add(write.getKey());
            }
            if (!EcoreUtil.equals(firstBefore, settingsOf(FIRST))
                || !variantNames().equals(Arrays.asList(FIRST, NAMED))) //$NON-NLS-1$
            {
                wroteElsewhere.add(write.getKey());
            }
        }
        assertTrue("wrote nothing into the variant that was named: " + wroteNothing, //$NON-NLS-1$
            wroteNothing.isEmpty());
        assertTrue("changed the first variant, or the set of variants, as well: " + wroteElsewhere, //$NON-NLS-1$
            wroteElsewhere.isEmpty());
    }

    /**
     * A variant the schema does not hold is refused by name, the ones it does hold are listed, and
     * nothing reaches the first variant - the write used to go there.
     *
     * @throws Exception if a call refuses that should not
     */
    @Test
    public void aVariantThatIsNotThereIsRefusedAndNothingIsWritten() throws Exception
    {
        twoVariants();
        EObject before = EcoreUtil.copy(schema);

        try
        {
            run("add_filter", "field", "Клиент", "value", "1", "variantName", "НетТакого"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            fail("a variant the schema does not hold has no settings to write into"); //$NON-NLS-1$
        }
        catch (MetadataGuards.BlockedGuardException refused)
        {
            assertEquals(ErrorTags.NOT_FOUND.wire(), refused.verdict.tag.name);
            assertEquals("settingsVariant", refused.verdict.tag.data.get("kind")); //$NON-NLS-1$ //$NON-NLS-2$
            String message = refused.getMessage();
            assertTrue(message, message.contains("НетТакого") //$NON-NLS-1$
                && message.contains(FIRST) && message.contains(NAMED));
        }
        assertTrue("the first variant did not take a write meant for another one", //$NON-NLS-1$
            EcoreUtil.equals(before, schema));
    }

    /**
     * {@code remove_conditional_appearance} names its variant through {@code target}, and takes the
     * item out of that variant alone.
     *
     * @throws Exception if a call refuses
     */
    @Test
    public void aRemovalThatNamesAVariantInTargetChangesThatVariantAlone() throws Exception
    {
        twoVariants();
        EObject first = settingsOf(FIRST);
        EObject firstBefore = EcoreUtil.copy(first);

        run("remove_conditional_appearance", "index", "0", "target", NAMED); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertEquals("the variant named in target lost its appearance item", 0, //$NON-NLS-1$
            containerSize(settingsOf(NAMED), "conditionalAppearance")); //$NON-NLS-1$
        assertTrue("the first variant kept its own", EcoreUtil.equals(firstBefore, first)); //$NON-NLS-1$
    }

    /**
     * A {@code target} that names one variant beside a {@code variantName} that names another is
     * refused: taking either would report on settings the caller did not mean.
     *
     * @throws Exception if the preparing call refuses
     */
    @Test
    public void aTargetAndAVariantNameThatDisagreeAreRefused() throws Exception
    {
        twoVariants();
        EObject before = EcoreUtil.copy(schema);

        try
        {
            run("remove_conditional_appearance", "index", "0", "target", FIRST, "variantName", NAMED); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            fail("two arguments naming two variants do not say which one to change"); //$NON-NLS-1$
        }
        catch (MetadataGuards.BlockedGuardException refusedByTag)
        {
            fail("a disagreement between two arguments is not a tagged lookup failure: " //$NON-NLS-1$
                + refusedByTag.getMessage());
        }
        catch (RuntimeException refused)
        {
            assertTrue(refused.getMessage(),
                refused.getMessage().contains(FIRST) && refused.getMessage().contains(NAMED)); //$NON-NLS-1$
        }
        assertTrue("nothing was taken out of either variant", EcoreUtil.equals(before, schema)); //$NON-NLS-1$
    }

    // -----------------------------------------------------------------------
    // No variant named
    // -----------------------------------------------------------------------

    /**
     * The refusal of a write that names no variant: it says which variants there are, that nothing
     * was written, what to pass, and how to add a variant - in the text itself, which is what a
     * caller reads - and carries the same names in the tag.
     *
     * @throws Exception if the preparing calls refuse
     */
    @Test
    public void theNoticeNamesTheVariantsAndHowToAddOne() throws Exception
    {
        twoVariants();

        MetadataGuards.BlockedGuardException refused = refusalOf("add_filter", //$NON-NLS-1$
            "field", "Клиент", "value", "1"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(NOTICE_TAG, refused.verdict.tag.name);
        assertEquals(Arrays.asList(FIRST, NAMED), refused.verdict.tag.data.get("variants")); //$NON-NLS-1$
        assertEquals("variantName", refused.verdict.tag.data.get("argument")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("add_settings_variant", refused.verdict.tag.data.get("createWith")); //$NON-NLS-1$ //$NON-NLS-2$
        String notice = refused.getMessage();
        assertTrue(notice, notice.contains("2 settings variants")); //$NON-NLS-1$
        assertTrue(notice, notice.contains(FIRST) && notice.contains(NAMED));
        assertTrue(notice, notice.contains("nothing was written")); //$NON-NLS-1$
        assertTrue(notice, notice.contains("variantName")); //$NON-NLS-1$
        assertTrue(notice, notice.contains("add_settings_variant")); //$NON-NLS-1$
        assertNull("the whole notice travels in the text; there is no second half to lose", //$NON-NLS-1$
            refused.verdict.hint);
    }

    /**
     * The plain answer a caller reads: the notice under {@code error}, beside the operation and the
     * schema, with the structured tag next to it.
     *
     * @throws Exception if the preparing calls refuse
     */
    @Test
    public void thePlainAnswerCarriesTheWholeNoticeBesideTheStructuredTag() throws Exception
    {
        twoVariants();

        MetadataGuards.BlockedGuardException refused = refusalOf("add_filter", //$NON-NLS-1$
            "field", "Клиент", "value", "1"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        // What the schema route does with a guard's refusal: the text goes on the failed result,
        // and the tag beside it.
        BmDcsHelper.Result result = new BmDcsHelper.Result();
        result.schemaFqn = "Report.Sales"; //$NON-NLS-1$
        result.error = refused.verdict.error;
        result.tags.put(refused.verdict.tag.name, refused.verdict.tag.data);

        JsonObject answer = JsonParser.parseString(tool.formatResultForTest(result, "add_filter")) //$NON-NLS-1$
            .getAsJsonObject();

        assertFalse(answer.get("success").getAsBoolean()); //$NON-NLS-1$
        String error = answer.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.startsWith("add_filter failed: ")); //$NON-NLS-1$
        assertTrue(error, error.contains(FIRST) && error.contains(NAMED));
        assertTrue(error, error.contains("nothing was written") //$NON-NLS-1$
            && error.contains("add_settings_variant")); //$NON-NLS-1$
        assertEquals(JsonParser.parseString("[\"Основной\",\"Расширенный\"]"), //$NON-NLS-1$
            answer.get(NOTICE_TAG).getAsJsonObject().get("variants")); //$NON-NLS-1$
        assertEquals("add_settings_variant", //$NON-NLS-1$
            answer.get(NOTICE_TAG).getAsJsonObject().get("createWith").getAsString()); //$NON-NLS-1$
    }

    /**
     * No settings operation writes anything into a schema of several variants when the call names
     * none: each one refuses with the notice, and the whole schema is as it was.
     *
     * @throws Exception if a call refuses for another reason
     */
    @Test
    public void withoutAVariantNameNoSettingsOperationWritesIntoASchemaOfSeveralVariants()
        throws Exception
    {
        Map<String, String[]> writes = settingsWrites();
        List<String> answeredOtherwise = new ArrayList<>();
        List<String> changedTheSchema = new ArrayList<>();
        for (Map.Entry<String, String[]> write : writes.entrySet())
        {
            rebuild();
            twoVariants();
            declareAPeriodParameter();
            EObject before = EcoreUtil.copy(schema);

            try
            {
                tool.applyToSchemaForTest(write.getKey(), params(write.getValue()), schema);
                answeredOtherwise.add(write.getKey() + " answered as a write"); //$NON-NLS-1$
            }
            catch (MetadataGuards.BlockedGuardException refused)
            {
                if (!NOTICE_TAG.equals(refused.verdict.tag.name))
                {
                    answeredOtherwise.add(write.getKey() + " refused with " //$NON-NLS-1$ //$NON-NLS-2$
                        + refused.verdict.tag.name + ": " + refused.getMessage()); //$NON-NLS-1$
                }
            }
            catch (RuntimeException refused)
            {
                answeredOtherwise.add(write.getKey() + " refused for another reason: " + refused); //$NON-NLS-1$
            }
            if (!EcoreUtil.equals(before, schema))
            {
                changedTheSchema.add(write.getKey());
            }
        }
        assertTrue("calls that were not refused with the notice: " + answeredOtherwise, //$NON-NLS-1$
            answeredOtherwise.isEmpty());
        assertTrue("calls that changed the schema although nothing was to be written: " //$NON-NLS-1$
            + changedTheSchema, changedTheSchema.isEmpty());
    }

    // -----------------------------------------------------------------------
    // What keeps working as it did
    // -----------------------------------------------------------------------

    /**
     * Through {@code edit_metadata} the argument used to be turned away before it could write: the
     * map of what each operation reads gave no settings operation but
     * {@code set_settings_parameter} a variantName, so the guard against unread arguments refused
     * the call. Every settings operation the facade hands to the workshop reads it now.
     */
    @Test
    public void theEditMetadataFacadePassesTheVariantNameToEverySettingsOperation()
    {
        assertTrue("the operation map has to be packaged for the guard to answer", //$NON-NLS-1$
            OperationParameters.available());
        List<String> refused = new ArrayList<>();
        for (String op : Arrays.asList(
            "add_conditional_appearance", "add_order", "add_settings_chart", "add_settings_filter", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "add_settings_filter_group", "add_settings_group", "add_settings_order", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "add_settings_selected_field", "add_settings_table", "add_user_field", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "clear_settings_selected_fields", "remove_conditional_appearance", "remove_settings_filter", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "remove_settings_item", "remove_settings_order", "remove_settings_selected_field", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "set_output_parameter", "set_settings_parameter", "set_settings_item_user_mode")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            List<String> read = OperationParameters.of("EditMetadataTool", op); //$NON-NLS-1$
            List<String> unread = UnreadArguments.of("EditMetadataTool", op, //$NON-NLS-1$
                params("variantName", NAMED)); //$NON-NLS-1$
            if (!read.contains("variantName") || !unread.isEmpty()) //$NON-NLS-1$
            {
                refused.add(op + " reads " + read + ", refuses " + unread); //$NON-NLS-1$
            }
        }
        assertTrue("settings operations of edit_metadata that still refuse variantName as unread: " //$NON-NLS-1$
            + refused, refused.isEmpty());
    }

    /**
     * A schema with one variant takes a settings write that names none, as it always did.
     *
     * @throws Exception if a call refuses
     */
    @Test
    public void aSchemaWithOneVariantTakesTheWriteWithoutAVariantName() throws Exception
    {
        addVariant(FIRST, emptySettings());

        run("add_filter", "field", "Клиент", "value", "1"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        run("add_grouping", "field", "Номенклатура"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        run("add_settings_selected_field", "field", "Сумма"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        EObject settings = settingsOf(FIRST);
        assertEquals("the filter is in the variant there is", 1, containerSize(settings, "filter")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("and the grouping", 1, structureSize(settings)); //$NON-NLS-1$
        assertEquals("and the selected field", 1, containerSize(settings, "selection")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("no other variant appeared", Collections.singletonList(FIRST), variantNames()); //$NON-NLS-1$
    }

    /**
     * A schema with no variant yet gets one, named as the EDT wizard names it, and takes the write.
     *
     * @throws Exception if a call refuses
     */
    @Test
    public void aSchemaWithNoVariantGetsOneAndTakesTheWrite() throws Exception
    {
        assertEquals("the schema starts without a variant", Collections.emptyList(), variantNames()); //$NON-NLS-1$

        run("add_filter", "field", "Клиент", "value", "1"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertEquals("one variant, named as the EDT wizard names it", Collections.singletonList(FIRST), //$NON-NLS-1$
            variantNames());
        assertEquals("the filter is in it", 1, containerSize(settingsOf(FIRST), "filter")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Settings that are their own top object - a dynamic list's, which has no variants above them -
     * take the write, and refuse a variant name rather than ignore it.
     *
     * @throws Exception if the list-shaped call refuses
     */
    @Test
    public void settingsWithNoVariantsAboveThemTakeTheWriteAndRefuseAVariantName() throws Exception
    {
        Object built = BmDcsHelper.createElement("createDataCompositionSettings"); //$NON-NLS-1$
        Assume.assumeTrue("the composition model is not in this runtime", built instanceof EObject); //$NON-NLS-1$
        EObject listSettings = (EObject)built;
        Map<String, String> call = params("field", "Клиент", "value", "1"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        tool.applyToSchemaForTest("add_filter", call, listSettings); //$NON-NLS-1$

        assertEquals("the settings took the write", 1, containerSize(listSettings, "filter")); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            tool.applyToSchemaForTest("add_filter", withVariant("field", "Клиент", "value", "2"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                listSettings);
            fail("settings with no variants above them have no variant to name"); //$NON-NLS-1$
        }
        catch (RuntimeException refused)
        {
            assertTrue(refused.getMessage(), refused.getMessage().contains("dynamic list")); //$NON-NLS-1$
        }
        assertEquals("and the refused call added nothing", 1, containerSize(listSettings, "filter")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // -----------------------------------------------------------------------
    // Driving the tool and building the model
    // -----------------------------------------------------------------------

    /**
     * Every settings operation with the arguments that make it write into settings that hold one
     * of everything a removal or an update addresses.
     *
     * @return operation name to its arguments, in the order the arguments are passed
     */
    private static Map<String, String[]> settingsWrites()
    {
        Map<String, String[]> writes = new LinkedHashMap<>();
        writes.put("add_appearance", args("appearance", "TextColor=#FF0000")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        writes.put("add_chart", args()); //$NON-NLS-1$
        writes.put("add_filter", args("field", "Клиент", "value", "1")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        writes.put("add_filter_group", args()); //$NON-NLS-1$
        writes.put("add_grouping", args("field", "Номенклатура")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        writes.put("add_order", args("field", "Номенклатура")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        writes.put("add_settings_chart", args()); //$NON-NLS-1$
        writes.put("add_settings_filter_group", args()); //$NON-NLS-1$
        writes.put("add_settings_order", args("field", "Номенклатура")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        writes.put("add_settings_selected_field", args("field", "Сумма")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        writes.put("add_settings_table", args()); //$NON-NLS-1$
        writes.put("add_user_field", args("name", "Маржа", "expression", "1")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        writes.put("clear_settings_selected_fields", args()); //$NON-NLS-1$
        writes.put("deselect_field", args("field", "Склад")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        writes.put("remove_appearance", args("index", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        writes.put("remove_conditional_appearance", args("index", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        writes.put("remove_settings_filter", args("index", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        writes.put("remove_settings_item", args("itemPath", "Filter[0]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        writes.put("remove_settings_order", args("index", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        writes.put("remove_settings_selected_field", args("field", "Склад")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        writes.put("remove_user_field", args("name", "Итог")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        writes.put("select_field", args("field", "Прибыль")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        writes.put("set_output_param", args("name", "Заголовок", "value", "Отчет")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        writes.put("set_output_parameter", args("name", "Заголовок", "value", "Отчет")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        writes.put("set_param_value", args("name", "Период", "value", "2026-01-01")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        // The fixture starts the filter item in QuickAccess, so Normal must change it.
        writes.put("set_settings_item_user_mode", //$NON-NLS-1$
            args("container", "filter", "index", "0", "viewMode", "Normal")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        writes.put("set_settings_parameter", args("name", "Период", "value", "2026-01-01")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        writes.put("set_user_field", args("name", "Итог", "expression", "2")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        return writes;
    }

    /**
     * Runs one schema operation and answers the refusal it must give.
     *
     * @param op the operation name
     * @param keysAndValues argument names and values, alternating; no variant is named
     * @return the refusal the operation threw
     */
    private MetadataGuards.BlockedGuardException refusalOf(String op, String... keysAndValues)
    {
        try
        {
            tool.applyToSchemaForTest(op, params(keysAndValues), schema);
        }
        catch (MetadataGuards.BlockedGuardException refused)
        {
            return refused;
        }
        catch (Exception other)
        {
            throw new AssertionError(op + " refused for another reason: " + other, other); //$NON-NLS-1$ //$NON-NLS-2$
        }
        throw new AssertionError(op + " wrote instead of asking which variant to change"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Runs one schema operation.
     *
     * @param op the operation name
     * @param keysAndValues argument names and values, alternating
     * @return what the operation reports
     * @throws Exception if the operation refuses
     */
    private Object run(String op, String... keysAndValues) throws Exception
    {
        return tool.applyToSchemaForTest(op, params(keysAndValues), schema);
    }

    /**
     * Pairs argument names with values.
     *
     * @param keysAndValues argument names and values, alternating
     * @return the arguments
     */
    private static String[] args(String... keysAndValues)
    {
        return keysAndValues;
    }

    /**
     * The arguments of a call, without a variant.
     *
     * @param keysAndValues argument names and values, alternating
     * @return the arguments
     */
    private static Map<String, String> params(String... keysAndValues)
    {
        Map<String, String> params = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keysAndValues.length; i += 2)
        {
            params.put(keysAndValues[i], keysAndValues[i + 1]);
        }
        return params;
    }

    /**
     * The arguments of a call that names the variant to change.
     *
     * @param keysAndValues argument names and values, alternating
     * @return the arguments, with the variant added
     */
    private static Map<String, String> withVariant(String... keysAndValues)
    {
        Map<String, String> params = params(keysAndValues);
        params.put("variantName", NAMED); //$NON-NLS-1$
        return params;
    }

    /**
     * Builds an empty composition schema in place of the current one.
     */
    private void rebuild()
    {
        Object built = BmDcsHelper.createElement("createDataCompositionSchema"); //$NON-NLS-1$
        assertNotNull("the composition model is not in this runtime", built); //$NON-NLS-1$
        schema = (EObject)built;
    }

    /**
     * Gives the schema two settings variants that hold the same content, so that a write into one
     * of them is the only difference between the two.
     */
    private void twoVariants()
    {
        addVariant(FIRST, richSettings());
        addVariant(NAMED, richSettings());
    }

    /**
     * Appends a settings variant of that name to the schema.
     *
     * @param name the name of the variant
     * @param settings the settings it carries
     */
    private void addVariant(String name, EObject settings)
    {
        Object variant = BmDcsHelper.createElement("createSettingsVariant"); //$NON-NLS-1$
        assertNotNull("the composition model carries no settings variant factory", variant); //$NON-NLS-1$
        assertNull(BmDcsHelper.setProperty(variant, "name", name)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(BmDcsHelper.setProperty(variant, "settings", settings)); //$NON-NLS-1$ //$NON-NLS-2$
        EList<EObject> variants = BmDcsHelper.getEObjectList(schema, "getSettingsVariants"); //$NON-NLS-1$
        assertNotNull("a schema lists its settings variants", variants); //$NON-NLS-1$
        variants.add((EObject)variant);
    }

    /**
     * Settings that carry nothing yet.
     *
     * @return the settings
     */
    private static EObject emptySettings()
    {
        Object settings = BmDcsHelper.createElement("createDataCompositionSettings"); //$NON-NLS-1$
        assertNotNull("the composition model carries no settings factory", settings); //$NON-NLS-1$
        return (EObject)settings;
    }

    /**
     * Settings that hold one of everything a removal or an update addresses: a filter item, an
     * order item, a selected field, a conditional-appearance item and a user field.
     *
     * @return the settings
     */
    private static EObject richSettings()
    {
        EObject settings = emptySettings();

        Object filterItem = BmDcsHelper.createElement("createDataCompositionFilterItem"); //$NON-NLS-1$
        assertNotNull(filterItem);
        assertNull(BmDcsHelper.setProperty(filterItem, "left", field("Склад"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(BmDcsHelper.setProperty(filterItem, "viewMode", "QuickAccess")); //$NON-NLS-1$ //$NON-NLS-2$
        containerOn(settings, "filter", "createDataCompositionFilter", filterItem); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        Object orderItem = BmDcsHelper.createElement("createDataCompositionOrderItem"); //$NON-NLS-1$
        assertNotNull(orderItem);
        assertNull(BmDcsHelper.setProperty(orderItem, "field", field("Склад"))); //$NON-NLS-1$ //$NON-NLS-2$
        containerOn(settings, "order", "createDataCompositionOrder", orderItem); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        Object selectedField = BmDcsHelper.createElement("createDataCompositionSelectedField"); //$NON-NLS-1$
        assertNotNull(selectedField);
        assertNull(BmDcsHelper.setProperty(selectedField, "field", field("Склад"))); //$NON-NLS-1$ //$NON-NLS-2$
        containerOn(settings, "selection", "createDataCompositionSelectedFields", selectedField); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        Object appearance = BmDcsHelper.createElement("createDataCompositionConditionalAppearanceItem"); //$NON-NLS-1$
        assertNotNull(appearance);
        containerOn(settings, "conditionalAppearance", "createDataCompositionConditionalAppearance", //$NON-NLS-1$ //$NON-NLS-2$
            appearance);

        Object userField = BmDcsHelper.createElement("createDataCompositionUserFieldExpression"); //$NON-NLS-1$
        assertNotNull(userField);
        assertNull(BmDcsHelper.setProperty(userField, "dataPath", "Итог")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNull(BmDcsHelper.setProperty(userField, "detailExpression", "1")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        containerOn(settings, "userFields", "createDataCompositionUserFields", userField); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return settings;
    }

    /**
     * Puts a container holding the given items on a settings property, the way the model
     * serializes it.
     *
     * @param settings the settings to fill
     * @param property the container property, such as {@code filter}
     * @param factory the factory method of the container
     * @param items what the container holds
     */
    private static void containerOn(EObject settings, String property, String factory,
        Object... items)
    {
        Object container = BmDcsHelper.createElement(factory);
        assertNotNull("the composition model carries no " + factory, container); //$NON-NLS-1$
        EList<EObject> list = BmDcsHelper.getEObjectList(container, "getItems"); //$NON-NLS-1$
        assertNotNull("a container lists its items", list); //$NON-NLS-1$
        for (Object item : items)
        {
            list.add((EObject)item);
        }
        assertNull(BmDcsHelper.setProperty(settings, property, container));
    }

    /**
     * A field value carrier with that path, the way a filter, an order and a selection store it.
     *
     * @param path the data path of the field
     * @return the carrier
     */
    private static Object field(String path)
    {
        Object carrier = BmDcsHelper.createDataCompositionField(path);
        assertNotNull("the composition model builds no field for '" + path + "'", carrier); //$NON-NLS-1$ //$NON-NLS-2$
        return carrier;
    }

    /**
     * Declares a schema parameter, which only a settings parameter value can be written for.
     *
     * @throws Exception if the declaration refuses
     */
    private void declareAPeriodParameter() throws Exception
    {
        run("add_parameter", "name", "Период", "type", "Date"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    }

    // -----------------------------------------------------------------------
    // Reading the model
    // -----------------------------------------------------------------------

    /**
     * The names of the schema's settings variants, in order.
     *
     * @return the names
     */
    private List<String> variantNames()
    {
        List<String> names = new ArrayList<>();
        EList<EObject> variants = BmDcsHelper.getEObjectList(schema, "getSettingsVariants"); //$NON-NLS-1$
        assertNotNull("a schema lists its settings variants", variants); //$NON-NLS-1$
        for (EObject variant : variants)
        {
            names.add(String.valueOf(variant.eGet(variant.eClass().getEStructuralFeature("name")))); //$NON-NLS-1$
        }
        return names;
    }

    /**
     * The settings of the variant with that name.
     *
     * @param variantName the variant
     * @return its settings
     */
    private EObject settingsOf(String variantName)
    {
        EList<EObject> variants = BmDcsHelper.getEObjectList(schema, "getSettingsVariants"); //$NON-NLS-1$
        assertNotNull("a schema lists its settings variants", variants); //$NON-NLS-1$
        for (EObject variant : variants)
        {
            String name = String.valueOf(variant.eGet(variant.eClass().getEStructuralFeature("name"))); //$NON-NLS-1$
            if (variantName.equals(name))
            {
                Object settings = variant.eGet(variant.eClass().getEStructuralFeature("settings")); //$NON-NLS-1$
                assertNotNull("the variant '" + variantName + "' carries settings", settings); //$NON-NLS-1$ //$NON-NLS-2$
                return (EObject)settings;
            }
        }
        throw new AssertionError("no variant named '" + variantName + "' was found"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * How many items a container property of the settings holds.
     *
     * @param settings the settings
     * @param property the container property, such as {@code filter}
     * @return the item count, zero when the container is absent
     */
    private static int containerSize(EObject settings, String property)
    {
        Object container = settings.eGet(settings.eClass().getEStructuralFeature(property));
        if (container == null)
        {
            return 0;
        }
        EList<EObject> items = BmDcsHelper.getEObjectList(container, "getItems"); //$NON-NLS-1$
        return items == null ? 0 : items.size();
    }

    /**
     * How many items the structure of the settings holds.
     *
     * @param settings the settings
     * @return the item count, zero when the structure is absent
     */
    private static int structureSize(EObject settings)
    {
        EList<EObject> items = BmDcsHelper.getEObjectList(settings, "getItems"); //$NON-NLS-1$
        return items == null ? 0 : items.size();
    }
}
