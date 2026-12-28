/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.settings.ToolParamSettings;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.MarkdownContainment;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.DefaultLanguage;
import ru.aiedt.mcp.server.support.ExternalProjectResolver;
import ru.aiedt.mcp.server.support.MarkdownTableHelper;
import ru.aiedt.mcp.server.support.MetadataTypeCatalog;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.TextSuggest;
import ru.aiedt.mcp.server.support.UiSync;

/**
 * Lists a configuration's metadata objects as a markdown table.
 * <p>
 * With no type named, every collection is walked in a fixed order; with one named, just that
 * collection. Each object carries whether it has an object and a manager module, worked out from the
 * feature the object's own kind keeps a module under. An external-object project has no configuration
 * to walk, so its roots are listed directly instead.
 * </p>
 */
public class MetadataObjectsReader
    implements IMcpTool
{
    private static final String ALL = "all"; //$NON-NLS-1$

    private static final String DEFAULT_LANGUAGE = "ru"; //$NON-NLS-1$

    private static final int LIMIT_MIN = 1;

    private static final int LIMIT_MAX = 1000;

    private static final int DEFAULT_LIMIT = 100;

    /** How an object's module presence is worked out, by the kind of object it is. */
    private enum Category
    {
        DB_OBJECT,
        REGISTER,
        COMMON_MODULE,
        ENUM,
        CONSTANT,
        SERVICE,
        GENERIC
    }

    /**
     * How each kind reports its modules. NOT the list of kinds that get walked.
     * <p>
     * <b>It used to be both, and the two drifted.</b> A kind added to
     * {@link MetadataTypeCatalog} did not have to be added here, and fourteen never were - so
     * {@code metadataType="all"} walked 36 of the catalogue's 50 and said nothing about the rest.
     * Document journals and sequences were among them: a map of a configuration built from that
     * answer simply had no journals in it, and nothing in the answer showed a gap. The walked set
     * now comes from the catalogue, and this array only answers "does this kind have an object or
     * manager module", defaulting to {@link Category#GENERIC} for a kind it does not name.
     * </p>
     */
    private static final Collector[] COLLECTORS = {
        new Collector("documents", "Document", Category.DB_OBJECT), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("catalogs", "Catalog", Category.DB_OBJECT), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("informationregisters", "InformationRegister", Category.REGISTER), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("accumulationregisters", "AccumulationRegister", Category.REGISTER), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("commonmodules", "CommonModule", Category.COMMON_MODULE), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("enums", "Enum", Category.ENUM), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("constants", "Constant", Category.CONSTANT), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("reports", "Report", Category.DB_OBJECT), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("dataprocessors", "DataProcessor", Category.DB_OBJECT), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("exchangeplans", "ExchangePlan", Category.DB_OBJECT), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("businessprocesses", "BusinessProcess", Category.DB_OBJECT), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("tasks", "Task", Category.DB_OBJECT), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("commonattributes", "CommonAttribute", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("eventsubscriptions", "EventSubscription", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("scheduledjobs", "ScheduledJob", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("httpservices", "HTTPService", Category.SERVICE), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("webservices", "WebService", Category.SERVICE), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("chartsofaccounts", "ChartOfAccounts", Category.DB_OBJECT), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("chartsofcharacteristictypes", "ChartOfCharacteristicTypes", Category.DB_OBJECT), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("chartsofcalculationtypes", "ChartOfCalculationTypes", Category.DB_OBJECT), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("calculationregisters", "CalculationRegister", Category.REGISTER), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("accountingregisters", "AccountingRegister", Category.REGISTER), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("xdtopackages", "XDTOPackage", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("commonforms", "CommonForm", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("commoncommands", "CommonCommand", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("commontemplates", "CommonTemplate", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("commonpictures", "CommonPicture", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("roles", "Role", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("subsystems", "Subsystem", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("definedtypes", "DefinedType", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("settingsstorages", "SettingsStorage", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("functionaloptions", "FunctionalOption", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("filtercriteria", "FilterCriterion", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("styleitems", "StyleItem", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("languages", "Language", Category.GENERIC), //$NON-NLS-1$ //$NON-NLS-2$
        new Collector("sessionparameters", "SessionParameter", Category.GENERIC) //$NON-NLS-1$ //$NON-NLS-2$
    };

    @Override
    public String getName()
    {
        return "get_metadata_objects"; //$NON-NLS-1$
    }

    @Override
    public String getDescription()
    {
        return "Lists the metadata objects defined in a 1C configuration. Each row reports Name, Synonym, " //$NON-NLS-1$
            + "Comment, Type, ObjectModule, and ManagerModule for the object. Filtering by metadata type is " //$NON-NLS-1$
            + "supported. Omit projectName to search every open project in the workspace at once - use that " //$NON-NLS-1$
            + "when you are looking for where an object lives rather than listing one project's contents."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", //$NON-NLS-1$
                "EDT project to search. Omit it to search every open project in the workspace; " //$NON-NLS-1$
                    + "results are then grouped per project.") //$NON-NLS-1$
            .stringProperty("metadataType", //$NON-NLS-1$
                "Restricts results to one metadata type: 'all', 'documents', 'catalogs', 'informationRegisters', " //$NON-NLS-1$
                    + "'accumulationRegisters', 'commonModules', 'enums', 'constants', 'reports', " //$NON-NLS-1$
                    + "'dataProcessors', 'exchangePlans', 'businessProcesses', 'tasks', " //$NON-NLS-1$
                    + "'commonAttributes', 'eventSubscriptions', 'scheduledJobs', 'httpServices', " //$NON-NLS-1$
                    + "'webServices', 'chartsOfAccounts', 'chartsOfCharacteristicTypes', " //$NON-NLS-1$
                    + "'chartsOfCalculationTypes', 'calculationRegisters', 'accountingRegisters', " //$NON-NLS-1$
                    + "'xdtoPackages', 'commonForms', 'commonCommands', 'commonTemplates', " //$NON-NLS-1$
                    + "'commonPictures', 'roles', 'subsystems', 'definedTypes', 'settingsStorages', " //$NON-NLS-1$
                    + "'functionalOptions', 'filterCriteria', 'styleItems', 'languages', " //$NON-NLS-1$
                    + "'sessionParameters'. Falls back to 'all' when omitted.") //$NON-NLS-1$
            .stringProperty("nameFilter", "Keeps only objects whose name contains this text (case-insensitive)") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("limit", "Caps the number of rows returned. Defaults to 100 when omitted.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("language", //$NON-NLS-1$
                "ISO language code to select which synonym to show (e.g. 'en', 'ru'). When omitted, the " //$NON-NLS-1$
                    + "configuration's default language is used.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        if (projectName == null || projectName.isEmpty())
        {
            return "metadata-objects.md"; //$NON-NLS-1$
        }
        return "metadata-" + projectName.toLowerCase(Locale.ROOT) + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String metadataTypeArg = JsonUtils.extractStringArgument(params, "metadataType"); //$NON-NLS-1$
        String metadataType = metadataTypeArg == null || metadataTypeArg.isEmpty() ? ALL : metadataTypeArg;
        String nameFilter = JsonUtils.extractStringArgument(params, "nameFilter"); //$NON-NLS-1$
        String language = JsonUtils.extractStringArgument(params, "language"); //$NON-NLS-1$

        int configured = ToolParamSettings.getInstance()
            .getParameterValue("get_metadata_objects", "limit", DEFAULT_LIMIT); //$NON-NLS-1$ //$NON-NLS-2$
        int limit = JsonUtils.extractIntArgument(params, "limit", configured); //$NON-NLS-1$
        limit = Math.max(LIMIT_MIN, Math.min(LIMIT_MAX, limit));

        int effectiveLimit = limit;
        try
        {
            if (projectName == null || projectName.isEmpty())
            {
                return UiSync.call(
                    () -> collectAcrossWorkspace(metadataType, nameFilter, effectiveLimit, language));
            }
            return UiSync.call(() ->
                collectAndFormat(projectName, metadataType, nameFilter, effectiveLimit, language));
        }
        catch (Exception e)
        {
            return "Error: " + TextSuggest.safeMessage(e); //$NON-NLS-1$
        }
    }

    /**
     * Runs the same collection over every open project and reports them together.
     * <p>
     * The reason this exists rather than making the caller loop: asked for one project and given
     * nothing, a caller reads the empty answer as "no such object anywhere" and stops looking. That
     * is wrong whenever the object lives in a sibling extension, which in an EDT workspace is most
     * of the time.
     * </p>
     * <p>
     * A project that cannot be read - closed mid-run, no configuration, an unresolvable model - is
     * reported by name instead of being dropped, so a missing hit is never mistaken for an absent
     * object.
     * </p>
     *
     * @param metadataType the type argument, original case
     * @param nameFilter a name fragment to keep, or <code>null</code>/empty for any
     * @param limit the most rows to show per project
     * @param language the requested synonym language, or <code>null</code>
     * @return the markdown for every project
     */
    private static String collectAcrossWorkspace(String metadataType, String nameFilter, int limit,
        String language)
    {
        IProject[] all = ResourcesPlugin.getWorkspace().getRoot().getProjects();
        List<String> sections = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        List<String> unvisited = new ArrayList<>();
        int searched = 0;
        // The limit is a budget for the whole answer, not per project: the schema promises a cap on
        // rows returned, and handing every project the full limit would multiply it by the project
        // count - exactly the runaway response the cap exists to prevent.
        int remaining = limit;
        for (IProject project : all)
        {
            if (!project.exists() || !project.isOpen())
            {
                continue;
            }
            if (remaining <= 0)
            {
                // Stopping silently would read as "searched everywhere, found nothing there".
                unvisited.add(project.getName());
                continue;
            }
            searched++;
            String section =
                collectAndFormat(project.getName(), metadataType, nameFilter, remaining, language);
            if (section.startsWith("Error:")) //$NON-NLS-1$
            {
                skipped.add(project.getName() + " - " + section.substring("Error:".length()).trim()); //$NON-NLS-1$ //$NON-NLS-2$
                continue;
            }
            remaining -= countRows(section);
            sections.add(section);
        }

        if (searched == 0)
        {
            return "Error: the workspace has no open project to search"; //$NON-NLS-1$
        }

        StringBuilder out = new StringBuilder();
        out.append("# Metadata objects across ").append(searched) //$NON-NLS-1$
            .append(searched == 1 ? " open project" : " open projects").append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        if (nameFilter != null && !nameFilter.isEmpty())
        {
            out.append("Name filter: ").append(MarkdownContainment.codeSpan(nameFilter)).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        for (String section : sections)
        {
            out.append(section);
            if (!section.endsWith("\n")) //$NON-NLS-1$
            {
                out.append('\n');
            }
            out.append('\n');
        }
        if (!skipped.isEmpty() || !unvisited.isEmpty())
        {
            // Naming them matters more than the count: a caller that sees "3 projects searched" and
            // no hit would conclude the object does not exist, when in fact one project never
            // answered.
            out.append("## Not searched\n\n"); //$NON-NLS-1$
            for (String reason : skipped)
            {
                out.append("- ").append(MarkdownContainment.data(reason)).append('\n'); //$NON-NLS-1$
            }
            for (String name : unvisited)
            {
                out.append("- ").append(MarkdownContainment.data(name)) //$NON-NLS-1$
                    .append(" - the row limit was reached before this project; raise `limit` or " //$NON-NLS-1$
                        + "narrow `nameFilter` to reach it\n"); //$NON-NLS-1$
            }
            out.append('\n');
        }
        return out.toString();
    }

    /**
     * Counts the table rows a formatted section reports, so the row budget can be shared between
     * projects.
     * <p>
     * Read off the rendered markdown rather than threaded through the collector: the formatter
     * already applies its own cap and drops rows, so a count taken before it would over-report and
     * the budget would run out while rows were still available.
     * </p>
     *
     * @param section the markdown produced for one project
     * @return the number of data rows in it
     */
    private static int countRows(String section)
    {
        int rows = 0;
        for (String line : section.split("\n")) //$NON-NLS-1$
        {
            String trimmed = line.trim();
            // Data rows start with a pipe; the header and its separator do too, so discount them
            // per table by skipping any row made only of dashes, pipes and colons.
            if (trimmed.startsWith("|") && !trimmed.replace("|", "").replace("-", "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                .replace(":", "").trim().isEmpty()) //$NON-NLS-1$ //$NON-NLS-2$
            {
                rows++;
            }
        }
        // One of the counted rows is the header. Never report a negative consumption.
        return Math.max(0, rows - 1);
    }

    /**
     * Resolves the project and collects its objects. Runs on the UI thread.
     *
     * @param projectName the project
     * @param metadataType the type argument, original case
     * @param nameFilter a name fragment to keep, or <code>null</code>/empty for any
     * @param limit the most rows to show
     * @param language the requested synonym language, or <code>null</code>
     * @return the markdown, or an {@code Error:} line
     */
    private static String collectAndFormat(String projectName, String metadataType, String nameFilter,
        int limit, String language)
    {
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return "Error: " + ProjectResolver.describeNotFound(projectName); //$NON-NLS-1$
        }

        Activator activator = Activator.getDefault();
        IConfigurationProvider configurationProvider =
            activator == null ? null : activator.getConfigurationProvider();
        if (configurationProvider == null)
        {
            return "Error: no configuration provider is available"; //$NON-NLS-1$
        }

        if (ExternalProjectResolver.isExternalProject(project))
        {
            String effectiveLanguage =
                language != null && !language.isEmpty() ? language : DEFAULT_LANGUAGE;
            List<MetadataInfo> objects = new ArrayList<>();
            for (MdObject root : ExternalProjectResolver.getExternalObjects(project))
            {
                objects.add(new MetadataInfo(root.getName(), synonymForLanguage(root, effectiveLanguage),
                    comment(root), ExternalProjectResolver.kindOf(root), false, false));
            }
            // No configuration to translate a language name against and no collection to filter by
            // type: the walk above ignored metadataType, so the answer must not claim it applied one.
            return formatOutput(objects, projectName, metadataType, limit, false);
        }

        Configuration configuration = configurationProvider.getConfiguration(project);
        if (configuration == null)
        {
            return "Error: unable to resolve the configuration for project: " + projectName; //$NON-NLS-1$
        }
        String effectiveLanguage = effectiveLanguage(language, configuration);

        String typeLower = metadataType.toLowerCase(Locale.ROOT);
        List<MetadataInfo> objects = new ArrayList<>();
        if (ALL.equals(typeLower))
        {
            for (String kind : MetadataTypeCatalog.getAllEnglishSingularNames())
            {
                collectOne(configuration, collectorFor(kind), nameFilter, effectiveLanguage,
                    objects);
            }
        }
        else
        {
            Collector collector = findCollector(typeLower);
            if (collector == null)
            {
                return unknownTypeError(metadataType);
            }
            collectOne(configuration, collector, nameFilter, effectiveLanguage, objects);
        }
        return formatOutput(objects, projectName, metadataType, limit, true);
    }

    /**
     * Collects one type's objects into the accumulator.
     *
     * @param configuration the configuration
     * @param collector the collection descriptor
     * @param nameFilter a name fragment to keep
     * @param language the synonym language
     * @param result the accumulator
     */
    private static void collectOne(Configuration configuration, Collector collector, String nameFilter,
        String language, List<MetadataInfo> result)
    {
        List<? extends MdObject> objects = MetadataTypeCatalog.getObjects(configuration, collector.typeName);
        if (objects == null)
        {
            return;
        }
        for (MdObject object : objects)
        {
            String name = object.getName();
            if (nameFilter != null && !nameFilter.isEmpty()
                && (name == null
                    || !name.toLowerCase(Locale.ROOT).contains(nameFilter.toLowerCase(Locale.ROOT))))
            {
                continue;
            }
            result.add(new MetadataInfo(name, synonymForLanguage(object, language), comment(object),
                collector.typeName, hasObjectModule(object, collector.category),
                hasManagerModule(object, collector.category)));
        }
    }

    /**
     * @param object the object
     * @param category its kind
     * @return whether the object has an object-level module
     */
    private static boolean hasObjectModule(MdObject object, Category category)
    {
        switch (category)
        {
        case DB_OBJECT:
            return hasFeature(object, "objectModule"); //$NON-NLS-1$
        case REGISTER:
            return hasFeature(object, "recordSetModule"); //$NON-NLS-1$
        case COMMON_MODULE:
        case SERVICE:
            return hasFeature(object, "module"); //$NON-NLS-1$
        case CONSTANT:
            return hasFeature(object, "valueManagerModule"); //$NON-NLS-1$
        default:
            return false;
        }
    }

    /**
     * @param object the object
     * @param category its kind
     * @return whether the object has a manager module
     */
    private static boolean hasManagerModule(MdObject object, Category category)
    {
        switch (category)
        {
        case DB_OBJECT:
        case REGISTER:
        case ENUM:
        case CONSTANT:
            return hasFeature(object, "managerModule"); //$NON-NLS-1$
        default:
            return false;
        }
    }

    /**
     * @param object the object
     * @param featureName an EMF feature name
     * @return whether the object holds a non-null value under that feature
     */
    private static boolean hasFeature(MdObject object, String featureName)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        return feature != null && object.eGet(feature) != null;
    }

    /**
     * Reads an object's synonym, preferring the requested language and falling back to any non-empty
     * entry.
     * <p>
     * Package-private for the synonym-language test: the map is keyed by language code, and the test
     * pins that contract from the reading side.
     * </p>
     *
     * @param object the object
     * @param language the requested language, as a code
     * @return the synonym, or the empty string
     */
    static String synonymForLanguage(MdObject object, String language)
    {
        EMap<String, String> synonym = object.getSynonym();
        if (synonym == null || synonym.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        Map<String, String> map = new HashMap<>();
        for (Map.Entry<String, String> entry : synonym.entrySet())
        {
            map.put(entry.getKey(), entry.getValue());
        }
        String requested = map.get(language);
        if (requested != null && !requested.isEmpty())
        {
            return requested;
        }
        for (String value : map.values())
        {
            if (value != null && !value.isEmpty())
            {
                return value;
            }
        }
        return ""; //$NON-NLS-1$
    }

    /**
     * @param object the object
     * @return its comment, or the empty string
     */
    private static String comment(MdObject object)
    {
        String comment = object.getComment();
        return comment != null ? comment : ""; //$NON-NLS-1$
    }

    /**
     * The language the synonyms are read by.
     * <p>
     * The answer is a CODE, which is what the synonym map is keyed by: a language object's name
     * ("Русский") would miss the "ru" entry and fall through to whichever synonym happens to be
     * first. A requested value that is a language name is translated through the configuration's
     * language list, so a caller naming the language either way reads the same entry.
     * </p>
     * <p>
     * Package-private for the synonym-language test.
     * </p>
     *
     * @param language the requested language, code or name, or <code>null</code>
     * @param configuration the configuration, for its default language
     * @return the language code to prefer for synonyms
     */
    static String effectiveLanguage(String language, Configuration configuration)
    {
        return DefaultLanguage.resolve(language, configuration);
    }

    /**
     * The collector for a kind, whether or not the category array names it.
     * <p>
     * A kind with no entry still gets walked - it just reports no object or manager module, which
     * is the truth for most of the ones that were missing. Silence about a whole kind was not.
     * </p>
     *
     * @param singular the catalogue's canonical name for the kind.
     * @return a collector for it, never <code>null</code>
     */
    static Collector collectorFor(String singular)
    {
        for (Collector collector : COLLECTORS)
        {
            if (collector.typeName.equals(singular))
            {
                return collector;
            }
        }
        return new Collector(singular.toLowerCase(Locale.ROOT), singular, Category.GENERIC);
    }

    /**
     * Resolves a type token the way the tool does, for the reconciliation test.
     *
     * @param typeLower the token, lower-cased.
     * @return the collector, or <code>null</code> when nothing of that name exists
     */
    static Collector findCollectorForTest(String typeLower)
    {
        return findCollector(typeLower);
    }

    /**
     * @param typeLower the lowercased type token
     * @return the matching collector, or <code>null</code>
     */
    private static Collector findCollector(String typeLower)
    {
        for (Collector collector : COLLECTORS)
        {
            if (collector.token.equals(typeLower))
            {
                return collector;
            }
        }
        // Asked for by name rather than through "all". The catalogue resolves any spelling -
        // singular, plural, Russian - so a kind this array does not carry is still addressable
        // instead of being answered "unknown type".
        MetadataTypeCatalog.MetadataTypeInfo known = MetadataTypeCatalog.resolve(typeLower);
        return known == null ? null
            : new Collector(typeLower, known.getEnglishSingular(), Category.GENERIC);
    }

    /**
     * Renders the collected objects.
     * <p>
     * Package-private for the table and filter tests. The three free-text cells - name, synonym,
     * comment - are escaped for a markdown table cell: a comment written across several lines or
     * carrying a vertical bar would otherwise split its own row, and every row after it would be
     * read against the wrong columns.
     * </p>
     *
     * @param objects the objects
     * @param projectName the project, for the heading
     * @param metadataType the type argument, for the filter line
     * @param limit the most rows to show
     * @param filterApplied whether the walk really narrowed itself to {@code metadataType}; the
     *            filter line is printed only when it did, so an unfiltered walk never claims one
     * @return the markdown
     */
    static String formatOutput(List<MetadataInfo> objects, String projectName, String metadataType,
        int limit, boolean filterApplied)
    {
        StringBuilder builder = new StringBuilder();
        builder.append("## Configuration Metadata Overview: ").append(projectName).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        int total = objects.size();
        int shown = Math.min(total, limit);

        if (filterApplied && !metadataType.equals(ALL))
        {
            builder.append("**Applied filter:** ").append(metadataType).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        builder.append("**Object count:** ").append(total).append(" objects"); //$NON-NLS-1$ //$NON-NLS-2$
        if (shown < total)
        {
            builder.append(" (displaying ").append(shown).append(")"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        builder.append("\n\n"); //$NON-NLS-1$

        if (objects.isEmpty())
        {
            builder.append("No matching metadata objects were found.\n"); //$NON-NLS-1$
            return builder.toString();
        }

        builder.append("| Object Name | Synonym | Comment | Kind | ObjectModule | ManagerModule |\n"); //$NON-NLS-1$
        builder.append("|------|---------|---------|------|--------------|---------------|\n"); //$NON-NLS-1$
        for (int i = 0; i < shown; i++)
        {
            MetadataInfo object = objects.get(i);
            builder.append("| ").append(MarkdownTableHelper.escapeForTable(object.name)) //$NON-NLS-1$
                .append(" | ").append(MarkdownTableHelper.escapeForTable(object.synonym)) //$NON-NLS-1$
                .append(" | ").append(MarkdownTableHelper.escapeForTable(object.comment)) //$NON-NLS-1$
                .append(" | ").append(object.type) //$NON-NLS-1$
                .append(" | ").append(object.hasObjectModule ? "Yes" : "-") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                .append(" | ").append(object.hasManagerModule ? "Yes" : "-") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                .append(" |\n"); //$NON-NLS-1$
        }
        return builder.toString();
    }

    /**
     * Builds the message for an unrecognized type token.
     *
     * @param metadataType the type argument, original case
     * @return the error line
     */
    private static String unknownTypeError(String metadataType)
    {
        // Listed from the catalogue rather than typed out. The hand-written list went stale the
        // moment the walked set stopped coming from the array: documentjournals and sequences were
        // accepted and the message still said they were not, which is worse than saying nothing -
        // a caller reads it and stops trying.
        List<String> accepted = new ArrayList<>(MetadataTypeCatalog.getAllEnglishSingularNames());
        Collections.sort(accepted);
        return "Error: unrecognized metadata type: " + metadataType //$NON-NLS-1$
            + ". Accepted values (case-insensitive, singular or plural): all, " //$NON-NLS-1$
            + String.join(", ", accepted); //$NON-NLS-1$
    }

    /** One object, flattened to the six columns the table shows. Package-private for the tests. */
    static final class MetadataInfo
    {
        private final String name;

        private final String synonym;

        private final String comment;

        private final String type;

        private final boolean hasObjectModule;

        private final boolean hasManagerModule;

        MetadataInfo(String name, String synonym, String comment, String type, boolean hasObjectModule,
            boolean hasManagerModule)
        {
            this.name = name;
            this.synonym = synonym;
            this.comment = comment;
            this.type = type;
            this.hasObjectModule = hasObjectModule;
            this.hasManagerModule = hasManagerModule;
        }
    }

    /** A collection to walk. */
    static final class Collector
    {
        private final String token;

        private final String typeName;

        private final Category category;

        /**
         * The catalogue's canonical name for the kind this walks.
         *
         * @return the singular English name
         */
        String typeName()
        {
            return typeName;
        }

        Collector(String token, String typeName, Category category)
        {
            this.token = token;
            this.typeName = typeName;
            this.category = category;
        }
    }
}
