/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import ru.aiedt.mcp.server.support.ArgumentVocabulary;
import ru.aiedt.mcp.server.support.UnreadArguments;

/**
 * Every creation path that makes an MdObject with a synonym map asks the shared writer for the
 * synonym, with the caller's value or the name to generate one from.
 * <p>
 * The full model transaction of a creation path needs a live EDT workspace, which the headless
 * suite does not have. The behaviour of the shared writer on the real model types is pinned in
 * {@link SynonymFromNameTest}; this class pins the wiring of every path to it, so a path that
 * creates a form, a template, a service element or an external data source element without a
 * synonym fails here even though no workspace can be opened to notice it otherwise.
 * </p>
 * <p><b>Creation-path census (B24).</b> Writer = {@code EditMetadataTool.applyMdObjectSynonym*}
 * through the shared {@code MetadataSynonym} generator. Paths that already wrote a synonym and
 * keep doing so: {@code create_object} and the {@code add_*_attribute}/{@code add_tabular_section}
 * operations in ObjectOps, {@code add_metadata_attribute} (AttributeAdder),
 * {@code add_register_field}/{@code add_addressing_attribute}/{@code add_accounting_flag}/
 * {@code add_ext_dimension_accounting_flag}/{@code add_recalculation}/{@code add_recalculation_dimension}/
 * {@code add_enum_value} (SpecializedOps). Paths B24 added: the nested managed form
 * (FormCreateOps), templates (TemplateOps, MxlWorkshopTool, BmDcsHelper via dcs_workshop create_schema /
 * edit_metadata create_report_schema), commands (create_object_command), URL templates/methods,
 * WebServiceOperation/Parameter and HTTPService URLTemplate/Method (ServiceOps), the root of a new
 * base project (BmConfigurationProjectHelper/create_project), the root of a new extension
 * (BmExtensionProjectHelper/extension_workshop create_extension_project), ExternalDataSource
 * Table/Field/Function (ExternalDataSourceWorkshopTool), the root ExternalDataProcessor/Report
 * (BmExternalObjectProjectHelper/external_object_workshop create), addressing attributes created by
 * set_task_addressing (SpecializedOps), and ordinary forms (ru.aiedt.mcp.oform
 * OrdinaryFormCreation). {@code add_predefined_item} has no synonym map: its presentation
 * {@code description} uses the same generator rule and keeps an explicit value.
 * </p>
 * <p><b>Excluded because the model element has no synonym.</b> Content link records in ContentOps
 * (ContainedObject and the subsystem/exchange-plan/functional-option content entries); command
 * interface fragments and StandardCommandGroup/AdjustableBoolean/ForRoleType in
 * BmCommandInterfaceHelper and the Form* helpers; form-model attributes, commands, items and titles
 * (BmFormHelper, FormItemsOps, FormAppearanceOps, FormBaseSetup, FormCreateOps inner-attribute
 * fallback) - those are not metadata MdObjects and a form title is not a synonym; XDTO package
 * content (BmXdtoHelper); DCS schema items/settings (DcsWorkshopTool/BmDcsHelper beyond its
 * Template); spreadsheet cells/areas (MxlWorkshopTool/BmTemplateHelper); flowchart route points
 * (RouteMapOps); role rights and RLS templates (RoleOps); the predefined-item container,
 * ExtDimensionType and StandardAttribute materialisation (PredefinedOps/BmObjectHelper); the inner
 * form.model.Form of a CommonForm (BmCommonFormPostCreate, not an MdObject; the CommonForm wrapper
 * is covered by create_object). Project/extension Configuration roots are covered above as
 * MdObjects. Infobase references, launch configurations, markers and clusters are not metadata.
 * </p>
 */
public class EveryCreationPathCarriesItsSynonymTest
{
    /**
     * A nested managed form reads the caller's synonym (never the form title), keeps an explicit
     * one, and gets a generated one otherwise; the write happens inside the creating transaction,
     * after the existing-name check.
     */
    @Test
    public void aNestedManagedFormCarriesItsSynonym() throws IOException
    {
        String source = source("toolkit/ops/FormCreateOps.java");
        assertTrue(source, source.contains("JsonUtils.extractStringArgument(params, \"synonym\")")); //$NON-NLS-1$
        int apply = source.indexOf("applyMdObjectSynonym(form, synonym, formName,"); //$NON-NLS-1$
        assertTrue("the Form wrapper must be given the explicit synonym or its name", apply > 0); //$NON-NLS-1$
        assertTrue("the form's title must not stand in for its synonym", //$NON-NLS-1$
            !source.contains("applyMdObjectSynonym(form, title"));
        assertTrue("the existing-form check precedes the creation and its synonym", //$NON-NLS-1$
            source.indexOf("if (BmObjectHelper.findByName(forms, formName) != null)") < apply); //$NON-NLS-1$
        assertTrue("the synonym is written before the form joins the owner's forms", //$NON-NLS-1$
            apply < source.indexOf("forms.add(form);")); //$NON-NLS-1$
        assertTrue("the outcome is reported", //$NON-NLS-1$
            source.contains("addSynonymTags(r, formSynonymRef.get())")); //$NON-NLS-1$
    }

    /**
     * Both template constructors (edit_metadata add_template and mxl_workshop create_template) read
     * the synonym, write it before the template joins the owner's collection and report the
     * outcome. The common-template route is create_object, which already carries it.
     */
    @Test
    public void aTemplateCarriesItsSynonymInEveryConstructor() throws IOException
    {
        String templateOps = source("toolkit/ops/TemplateOps.java");
        assertTrue(templateOps,
            templateOps.contains("JsonUtils.extractStringArgument(params, \"synonym\")")); //$NON-NLS-1$
        int addTemplateApply = templateOps.indexOf("applyMdObjectSynonym(template, synonym,"); //$NON-NLS-1$
        assertTrue("add_template writes the template's synonym", addTemplateApply > 0); //$NON-NLS-1$
        assertTrue("add_template writes it before templates.add",
            addTemplateApply < templateOps.indexOf("templates.add(template);")); //$NON-NLS-1$
        assertTrue("add_template reports the outcome",
            templateOps.contains("addSynonymTags(r, synonymOut[0])")); //$NON-NLS-1$

        String mxl = source("toolkit/ops/MxlWorkshopTool.java");
        assertTrue("mxl_workshop declares the synonym argument",
            mxl.contains("stringProperty(\"synonym\"")); //$NON-NLS-1$
        int mxlApply = mxl.indexOf("applyMdObjectSynonym(template, synonym,"); //$NON-NLS-1$
        assertTrue("create_template writes the template's synonym", mxlApply > 0); //$NON-NLS-1$
        assertTrue("create_template writes it before templates.add",
            mxlApply < mxl.indexOf("templates.add(template);")); //$NON-NLS-1$
        assertTrue("the common-template route hands the explicit synonym to create_object",
            mxl.contains("create.put(\"synonym\", synonym);"));
        assertTrue("mxl_workshop reports the outcome",
            mxl.contains("addSynonymTags(r, synonymOut[0])")); //$NON-NLS-1$

        String dcs = source("toolkit/ops/DcsWorkshopTool.java");
        assertTrue("dcs_workshop declares the synonym argument",
            dcs.contains("stringProperty(\"synonym\"")); //$NON-NLS-1$
        assertTrue("create_schema passes the synonym to the helper",
            dcs.contains("createSchemaOnObject(project, objectName, templateName,")
                && dcs.contains("synonym, dryRun)"));
        String helper = source("support/BmDcsHelper.java");
        int dcsApply = helper.indexOf("applyMdObjectSynonymToConfiguration("); //$NON-NLS-1$
        assertTrue("the DCS schema's Template gets a synonym", dcsApply > 0); //$NON-NLS-1$
        assertTrue("the synonym is generated from the template name", //$NON-NLS-1$
            helper.indexOf("template, synonym", dcsApply) > dcsApply); //$NON-NLS-1$
        assertTrue("the DCS synonym is written before templates.add",
            dcsApply < helper.indexOf("templates.add(template);", dcsApply));
        assertTrue("an existing DCS template is refused before the synonym is written",
            helper.indexOf("Template already exists") < dcsApply);
    }

    /**
     * External data source tables, fields and functions get the generator's text in the
     * configuration's default language - not their technical name copied under a hard-coded "ru".
     */
    @Test
    public void anExternalDataSourceElementUsesTheSharedSynonymWriter() throws IOException
    {
        String source = source("toolkit/ops/ExternalDataSourceWorkshopTool.java");
        assertTrue(source, source.contains("applyMdObjectSynonym(table, synonym, name,")); //$NON-NLS-1$
        assertTrue(source, source.contains("applyMdObjectSynonym(field, synonym, name,")); //$NON-NLS-1$
        assertTrue(source, source.contains("applyMdObjectSynonym(fn, synonym, name,")); //$NON-NLS-1$
        assertFalse("no synonym is copied under a hard-coded language",
            source.contains("getSynonym().put(")); //$NON-NLS-1$
        assertFalse("the old name-copying helper is gone", source.contains("putSynonym(")); //$NON-NLS-1$
        assertTrue("the schema tells what an omitted synonym does",
            source.contains("generated from") && source.contains("namePrefix")); //$NON-NLS-1$ //$NON-NLS-2$
        int tableApply = source.indexOf("applyMdObjectSynonym(table, synonym, name,"); //$NON-NLS-1$
        assertTrue("an existing table returns before the synonym is written",
            source.indexOf("return; // idempotent") < tableApply); //$NON-NLS-1$
        assertTrue("the synonym is written before the table joins the data source",
            tableApply < source.indexOf("eds.getTables().add(table);")); //$NON-NLS-1$
    }

    /**
     * A service and every named element its constructors make (service, operation, parameter,
     * URL template, method) get a synonym; the explicit synonym is for the service the caller
     * named, the nested elements generate theirs from their own names.
     */
    @Test
    public void serviceCreationPathsWriteSynonymsForEveryNamedElement() throws IOException
    {
        String source = source("toolkit/ops/ServiceOps.java");
        int count = occurrences(source, "applyMdObjectSynonym(");
        assertTrue("every named service element goes through the writer: " + count, count >= 9); //$NON-NLS-1$
        assertTrue(source.contains("applyMdObjectSynonym(newTemplate, synonym, name,")); //$NON-NLS-1$
        assertTrue(source.contains("applyMdObjectSynonym(method, synonym, name,")); //$NON-NLS-1$
        assertTrue(source.contains("applyMdObjectSynonym(service, synonym, name,")); //$NON-NLS-1$
        assertTrue(source.contains("applyMdObjectSynonym(op, synonym, name,")); //$NON-NLS-1$
        assertTrue(source.contains("applyMdObjectSynonym(param, synonym, name,")); //$NON-NLS-1$
        assertTrue(source.contains("applyMdObjectSynonym(tmpl, null,")); //$NON-NLS-1$
        assertTrue(source.contains("applyMdObjectSynonym(m, null,")); //$NON-NLS-1$
        assertTrue(source.contains("putSynonymTags(result, serviceSynOut[0])")); //$NON-NLS-1$
        assertTrue(source.contains("addSynonymTags(r, synOut[0])")); //$NON-NLS-1$
    }

    /**
     * A root external object is an MdObject with a synonym map: create turns the name into its
     * synonym (or keeps the explicit one), and the answer names the source.
     */
    @Test
    public void aRootExternalObjectCarriesItsSynonym() throws IOException
    {
        String helper = source("support/BmExternalObjectProjectHelper.java");
        assertTrue(helper, helper.contains("applyMdObjectSynonymToConfiguration(")); //$NON-NLS-1$
        assertTrue(helper, helper.contains("MetadataSynonym.configurationOf(parentProject)")); //$NON-NLS-1$
        assertTrue(helper, helper.contains(
            "applyRootSynonym(externalObject, parentConfiguration, name, synonym)")); //$NON-NLS-1$
        assertTrue(helper, helper.contains("parentConfiguration, false)")); //$NON-NLS-1$
        assertFalse(helper, helper.contains("externalObject, synonym, name, (Configuration) null)")); //$NON-NLS-1$
        int apply = helper.indexOf("applyRootSynonym(externalObject, parentConfiguration, name, synonym)"); //$NON-NLS-1$
        assertTrue("an existing project returns before the synonym is written",
            helper.indexOf("if (target.exists())") < apply);
        assertTrue("the synonym is written before the project is created",
            apply < helper.indexOf("mgr.create("));
        String tool = source("toolkit/ops/ExternalObjectWorkshopTool.java");
        assertTrue(tool, tool.contains("stringProperty(\"synonym\"")); //$NON-NLS-1$
        assertTrue(tool, tool.contains("createExternalObjectProject(name, kind, parent, synonym)")); //$NON-NLS-1$
        assertTrue(tool, tool.contains("res.synonymSource")); //$NON-NLS-1$
    }

    /** A command takes an explicit synonym first and keeps title only as its legacy alias. */
    @Test
    public void aCommandSynonymOutranksTheTitleAlias() throws IOException
    {
        String source = source("toolkit/ops/SpecializedOps.java");
        assertTrue(source, source.contains("JsonUtils.extractStringArgument(params, \"synonym\")")); //$NON-NLS-1$
        assertTrue(source, source.contains("synonym != null && !synonym.trim().isEmpty()")); //$NON-NLS-1$
        assertTrue(source, source.contains("? synonym : titleFinal;")); //$NON-NLS-1$
        assertTrue(source, source.contains("applyMdObjectSynonym(command, commandSynonym, name,")); //$NON-NLS-1$
        assertTrue(source, source.contains("addSynonymTags(r, synOut[0])")); //$NON-NLS-1$
        assertTrue("an addressing attribute created in set_task_addressing is not left blank", //$NON-NLS-1$
            source.contains("applyMdObjectSynonymToConfiguration(attribute, null,")); //$NON-NLS-1$
    }

    /**
     * The synonym of a newly created element is written after its name and before the element
     * joins its owner's collection - inside the same transaction the dry run rolls back. No
     * creation path writes a synonym directly around the shared writer.
     */
    @Test
    public void aSynonymIsWrittenInsideTheCreatingTransactionAndNowhereElse() throws IOException
    {
        String[] files = {
            "toolkit/ops/FormCreateOps.java", //$NON-NLS-1$
            "toolkit/ops/TemplateOps.java", //$NON-NLS-1$
            "toolkit/ops/MxlWorkshopTool.java", //$NON-NLS-1$
            "support/BmDcsHelper.java", //$NON-NLS-1$
            "toolkit/ops/ServiceOps.java", //$NON-NLS-1$
            "toolkit/ops/ExternalDataSourceWorkshopTool.java", //$NON-NLS-1$
            "toolkit/ops/SpecializedOps.java", //$NON-NLS-1$
            "toolkit/ops/ObjectOps.java", //$NON-NLS-1$
            "toolkit/ops/AttributeAdder.java" //$NON-NLS-1$
        };
        List<String> outside = new ArrayList<>();
        for (String file : files)
        {
            String source = source(file);
            for (String call : new String[] { "applyMdObjectSynonym(", //$NON-NLS-1$
                "applyMdObjectSynonymToConfiguration(" }) //$NON-NLS-1$
            {
                int from = 0;
                while (true)
                {
                    int at = source.indexOf(call, from);
                    if (at < 0)
                    {
                        break;
                    }
                    from = at + 1;
                    if (!insideTransactionScope(source, at))
                    {
                        outside.add(file + " @" + at); //$NON-NLS-1$
                    }
                }
            }
        }
        assertTrue("synonym writes outside a transaction scope: " + outside, outside.isEmpty()); //$NON-NLS-1$
        for (String file : files)
        {
            assertFalse(file + " writes the synonym map directly", //$NON-NLS-1$
                source(file).contains("getSynonym().put(")); //$NON-NLS-1$
        }
    }

    /**
     * The facade gate accepts the synonym argument on every edit_metadata operation whose handler
     * reads it. Without the regenerated operation-parameter map the answer is the refusal
     * "Argument synonym is not read by ...".
     */
    @Test
    public void theSynonymArgumentPassesTheFacadeGateForEveryOperation()
    {
        List<String> operations = List.of(
            "create_form", //$NON-NLS-1$
            "add_template", //$NON-NLS-1$
            "add_url_template", //$NON-NLS-1$
            "add_url_template_method", //$NON-NLS-1$
            "add_web_service_operation", //$NON-NLS-1$
            "add_operation_parameter", //$NON-NLS-1$
            "create_web_service", //$NON-NLS-1$
            "create_http_service", //$NON-NLS-1$
            "create_object_command"); //$NON-NLS-1$
        List<String> refused = new ArrayList<>();
        for (String operation : operations)
        {
            List<String> unread = UnreadArguments.of("EditMetadataTool", operation, //$NON-NLS-1$
                Map.of("synonym", "x")); //$NON-NLS-1$ //$NON-NLS-2$
            if (!unread.isEmpty())
            {
                refused.add(operation + " -> " + unread); //$NON-NLS-1$
            }
        }
        assertTrue("synonym is refused by the operation map: " + refused, refused.isEmpty()); //$NON-NLS-1$
    }

    /** The synonym arguments added to the project and workshop tools pass their own gates too. */
    @Test
    public void theNewSynonymArgumentsPassTheOtherToolGates()
    {
        List<String> refused = new ArrayList<>();
        Map<String, String> extensionCall = Map.of("projectName", "Probe", "baseProjectName", "Base", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "synonym", "x"); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> extensionUnread = UnreadArguments.of("ExtensionWorkshopTool", //$NON-NLS-1$
            "create_extension_project", extensionCall); //$NON-NLS-1$
        if (!extensionUnread.isEmpty())
        {
            refused.add("ExtensionWorkshopTool.create_extension_project -> " + extensionUnread); //$NON-NLS-1$
        }
        Map<String, String> projectCall = Map.of("projectName", "Probe", "synonym", "x"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        List<String> projectUnread = UnreadArguments.of("ProjectAdminFacadeTool", "create_project", //$NON-NLS-1$ //$NON-NLS-2$
            projectCall);
        if (!projectUnread.isEmpty())
        {
            refused.add("ProjectAdminFacadeTool.create_project -> " + projectUnread); //$NON-NLS-1$
        }
        Map<String, String> plainCall = Map.of("operation", "create", "projectName", "Probe", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "synonym", "x"); //$NON-NLS-1$ //$NON-NLS-2$
        if (!ArgumentVocabulary.read("mxl_workshop", new MxlWorkshopTool(), //$NON-NLS-1$
            Map.of("operation", "create_template", "synonym", "x")).unknown().isEmpty()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            refused.add("mxl_workshop.create_template"); //$NON-NLS-1$
        }
        if (!ArgumentVocabulary.read("dcs_workshop", new DcsWorkshopTool(), //$NON-NLS-1$
            Map.of("operation", "create_schema", "synonym", "x")).unknown().isEmpty()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            refused.add("dcs_workshop.create_schema"); //$NON-NLS-1$
        }
        if (!ArgumentVocabulary.read("external_object_workshop", new ExternalObjectWorkshopTool(), //$NON-NLS-1$
            plainCall).unknown().isEmpty())
        {
            refused.add("external_object_workshop.create"); //$NON-NLS-1$
        }
        if (!ArgumentVocabulary.read("external_data_source_workshop", //$NON-NLS-1$
            new ExternalDataSourceWorkshopTool(), Map.of("operation", "add_table", "synonym", "x")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                .unknown().isEmpty())
        {
            refused.add("external_data_source_workshop.add_table"); //$NON-NLS-1$
        }
        if (!ArgumentVocabulary.read("create_project", new ProjectCreator(), //$NON-NLS-1$
            Map.of("projectName", "Probe", "synonym", "x")).unknown().isEmpty()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            refused.add("create_project"); //$NON-NLS-1$
        }
        assertTrue("synonym is refused by a tool gate: " + refused, refused.isEmpty()); //$NON-NLS-1$
    }

    /** An omitted synonym is generated by the shared helper, never left for the model default. */
    @Test
    public void aPredefinedItemsPresentationFollowsTheSamePrefixRule() throws IOException
    {
        String source = source("toolkit/ops/PredefinedOps.java");
        assertTrue(source, source.contains("EditMetadataTool.generateSynonymFromName(name, project)")); //$NON-NLS-1$
        assertFalse(source, source.contains("EditMetadataTool.generateSynonymFromName(name)")); //$NON-NLS-1$
    }

    /** The ordinary-forms bundle resolves its generated synonym with the same helper. */
    @Test
    public void theOrdinaryFormBundleUsesTheSharedGenerator() throws IOException
    {
        Path bundle = bundleProject();
        Path oform = bundle.getParent().resolve(
            "ru.aiedt.mcp.oform/src/ru/aiedt/mcp/oform/OrdinaryFormCreation.java"); //$NON-NLS-1$
        String source = Files.readString(oform, StandardCharsets.UTF_8);
        assertTrue(source, source.contains("MetadataSynonym.generatedFromName(name, project)")); //$NON-NLS-1$
        assertTrue(source, source.contains("return MetadataSynonym.generatedFromName(name);")); //$NON-NLS-1$
    }

    /**
     * Whether the call at {@code call} sits inside the body of a transaction lambda or of the
     * anonymous transaction task's {@code execute} method. Comments and string literals are
     * skipped so a brace in prose cannot close the scope early.
     */
    private static boolean insideTransactionScope(String source, int call)
    {
        String[] markers = {
            "(tx, owner) -> {", //$NON-NLS-1$
            "(tx, parent) -> {", //$NON-NLS-1$
            "tx -> {", //$NON-NLS-1$
            "public Void execute(IBmTransaction tx, IProgressMonitor pm)" //$NON-NLS-1$
        };
        for (String marker : markers)
        {
            int at = source.lastIndexOf(marker, call);
            if (at < 0)
            {
                continue;
            }
            int open = source.indexOf('{', at + marker.length() - 1);
            if (open < 0 || open > call)
            {
                continue;
            }
            int close = matchingBrace(source, open);
            if (close > call)
            {
                return true;
            }
        }
        return false;
    }

    private static int matchingBrace(String source, int open)
    {
        int depth = 0;
        int i = open;
        while (i < source.length())
        {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/')
            {
                i = source.indexOf('\n', i);
                if (i < 0)
                {
                    return -1;
                }
                continue;
            }
            if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*')
            {
                int end = source.indexOf("*/", i + 2); //$NON-NLS-1$
                if (end < 0)
                {
                    return -1;
                }
                i = end + 2;
                continue;
            }
            if (c == '"' || c == '\'')
            {
                char quote = c;
                i++;
                while (i < source.length() && source.charAt(i) != quote)
                {
                    if (source.charAt(i) == '\\')
                    {
                        i++;
                    }
                    i++;
                }
                i++;
                continue;
            }
            if (c == '{')
            {
                depth++;
            }
            else if (c == '}')
            {
                depth--;
                if (depth == 0)
                {
                    return i;
                }
            }
            i++;
        }
        return -1;
    }

    private static int occurrences(String source, String needle)
    {
        int count = 0;
        int at = 0;
        while ((at = source.indexOf(needle, at)) >= 0)
        {
            count++;
            at += needle.length();
        }
        return count;
    }

    private static String source(String relative) throws IOException
    {
        Path bundle = bundleProject();
        assertNotNull("the bundle project not found from " + System.getProperty("user.dir"), bundle); //$NON-NLS-1$ //$NON-NLS-2$
        return Files.readString(
            bundle.resolve("src/ru/aiedt/mcp/server/" + relative), StandardCharsets.UTF_8); //$NON-NLS-1$
    }

    /**
     * The bundle project directory, walking up from the working directory.
     *
     * @return the directory, or {@code null} when this process is not standing in the tree
     */
    private static Path bundleProject()
    {
        Path dir = Path.of(System.getProperty("user.dir", ".")).toAbsolutePath(); //$NON-NLS-1$ //$NON-NLS-2$
        for (int i = 0; i < 16 && dir != null; i++)
        {
            Path nested = dir.resolve("mcp/bundles/ru.aiedt.mcp.server/build.properties"); //$NON-NLS-1$
            if (Files.isRegularFile(nested))
            {
                return nested.getParent();
            }
            Path beside = dir.resolve("bundles/ru.aiedt.mcp.server/build.properties"); //$NON-NLS-1$
            if (Files.isRegularFile(beside))
            {
                return beside.getParent();
            }
            if (dir.getFileName() != null
                && "ru.aiedt.mcp.server".equals(dir.getFileName().toString()) //$NON-NLS-1$
                && Files.isRegularFile(dir.resolve("build.properties"))) //$NON-NLS-1$
            {
                return dir;
            }
            dir = dir.getParent();
        }
        return null;
    }
}
