/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.version.Version;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.MarkdownContainment;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.toolkit.mdreport.MetadataFormatterHub;
import ru.aiedt.mcp.server.support.BmObjectHelper;
import ru.aiedt.mcp.server.support.BmObjectHelper.ChildResolution;
import ru.aiedt.mcp.server.support.BmSupportRegistryHelper;
import ru.aiedt.mcp.server.support.DefaultLanguage;
import ru.aiedt.mcp.server.support.ExternalProjectResolver;
import ru.aiedt.mcp.server.support.MetadataTypeCatalog;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.StockPictures;
import ru.aiedt.mcp.server.support.TextSuggest;
import ru.aiedt.mcp.server.support.UiSync;

/**
 * Describes named metadata objects in detail, one section each.
 * <p>
 * The object descriptions are the formatter's job; this tool is the plumbing around it - resolving
 * the project, reading the model on the UI thread, splitting each FQN into a type and a name, and
 * choosing the synonym language. An external-object project has no configuration, so its objects are
 * resolved straight from the project model instead.
 * </p>
 * <p>
 * An FQN may go on past the object - {@code Catalog.X.Attribute.Y}, {@code
 * Catalog.X.TabularSection.T.Attribute.Y} - and then it is the element at the end that is
 * described, never the owner. The address is walked by the same kind list and the same walk the
 * write paths use ({@link BmObjectHelper#resolveChildReadOnly(EObject, String[], int, Version)}),
 * read-only, so a standard attribute the model does not store is answered and not created.
 * </p>
 */
public class MetadataDetailsReader
    implements IMcpTool
{
    private static final String DEFAULT_LANGUAGE = "ru"; //$NON-NLS-1$

    private static final String SECTION_SEPARATOR = "\n---\n\n"; //$NON-NLS-1$

    /** The most names a refusal lists before it says how many more there are. */
    private static final int NAMES_IN_A_REFUSAL = 40;

    @Override
    public String getName()
    {
        return "get_metadata_details"; //$NON-NLS-1$
    }

    @Override
    public String getDescription()
    {
        return "Get the properties of one or more metadata objects from a 1C configuration. Returns a " //$NON-NLS-1$
            + "basic summary by default, or every property when 'full: true' is passed. For a one-call " //$NON-NLS-1$
            + "bundle of details + modules + structure use ai_context; for details + references + " //$NON-NLS-1$
            + "errors use object_summary."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", "Name of the EDT project (required)", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("objectFqns", //$NON-NLS-1$
                "Array of FQNs (e.g. ['Catalog.Products', 'Document.SalesOrder']). Russian type names " //$NON-NLS-1$
                    + "work too (e.g. '\u0421\u043F\u0440\u0430\u0432\u043E\u0447\u043D\u0438\u043A.\u041D\u043E\u043C\u0435\u043D\u043A\u043B\u0430\u0442\u0443\u0440\u0430'). Required.", true) //$NON-NLS-1$
            .booleanProperty("full", //$NON-NLS-1$
                "true returns every property, false returns just the key facts. Default: false") //$NON-NLS-1$
            .booleanProperty("outline", //$NON-NLS-1$
                "true answers with the object's section map alone - every section against how many rows " //$NON-NLS-1$
                    + "it holds - and no content. Ask this first about a large object, then pull the one " //$NON-NLS-1$
                    + "section you need with 'sections'. Default: false") //$NON-NLS-1$
            .stringArrayProperty("sections", //$NON-NLS-1$
                "Return only these sections, e.g. ['Attributes'] or ['Tabular Sections','Forms']. Case, " //$NON-NLS-1$
                    + "spaces, hyphens and underscores are ignored, so 'tabularSections' also works. " //$NON-NLS-1$
                    + "A name the object has no section for is reported, together with the names it does " //$NON-NLS-1$
                    + "have. Omit for the whole object.", false) //$NON-NLS-1$
            .stringProperty("language", //$NON-NLS-1$
                "Language code for synonyms (e.g. 'en', 'ru'). Falls back to the configuration's " //$NON-NLS-1$
                    + "default when omitted.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        if (projectName == null || projectName.isEmpty())
        {
            return "metadata-details.md"; //$NON-NLS-1$
        }
        return "metadata-details-" + projectName.toLowerCase(Locale.ROOT) + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        if (projectName == null || projectName.isEmpty())
        {
            return "Error: projectName parameter is required"; //$NON-NLS-1$
        }

        List<String> objectFqns = JsonUtils.extractArrayArgument(params, "objectFqns"); //$NON-NLS-1$
        if (objectFqns == null || objectFqns.isEmpty())
        {
            return "Error: objectFqns is required - an array of FQNs like 'Catalog.Products'"; //$NON-NLS-1$
        }

        boolean full = JsonUtils.extractBooleanArgument(params, "full", false); //$NON-NLS-1$
        String language = JsonUtils.extractStringArgument(params, "language"); //$NON-NLS-1$
        List<String> requested = JsonUtils.extractArrayArgument(params, "sections"); //$NON-NLS-1$
        Set<String> sections = requested == null || requested.isEmpty() ? null
            : new LinkedHashSet<>(requested);
        boolean outline = JsonUtils.extractBooleanArgument(params, "outline", false); //$NON-NLS-1$
        View view = new View(sections, outline);

        try
        {
            return UiSync.call(() -> describe(projectName, objectFqns, full, language, view));
        }
        catch (Exception e)
        {
            return "Error: " + TextSuggest.safeMessage(e); //$NON-NLS-1$
        }
    }

    /**
     * Resolves the project and describes each object. Runs on the UI thread.
     *
     * @param projectName the project
     * @param objectFqns the FQNs to describe
     * @param full whether to dump every property
     * @param language the requested synonym language, or <code>null</code>
     * @param view which sections to write, and whether to write only their names and sizes
     * @return the markdown, or an {@code Error:} line
     */
    private static String describe(String projectName, List<String> objectFqns, boolean full,
        String language, View view)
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
            return "Error: no configuration provider available"; //$NON-NLS-1$
        }

        if (ExternalProjectResolver.isExternalProject(project))
        {
            return describeExternal(project, projectName, objectFqns, full, language, view);
        }

        Configuration configuration = configurationProvider.getConfiguration(project);
        if (configuration == null)
        {
            return "Error: unable to load configuration for project: " + projectName; //$NON-NLS-1$
        }
        String effectiveLanguage = effectiveLanguage(language, configuration);
        Function<MdObject, String> supportMode = BmSupportRegistryHelper.userModes(project);
        Version version = platformVersion(project);

        StringBuilder builder = new StringBuilder();
        builder.append("# Metadata Object Details: ").append(projectName).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        for (String fqn : objectFqns)
        {
            builder.append(objectSection(configuration, fqn, full, effectiveLanguage, view, supportMode,
                version));
            builder.append(SECTION_SEPARATOR);
        }
        return builder.toString();
    }

    /**
     * The platform version the project targets, for the defaults of a standard attribute the model
     * does not store.
     *
     * @param project the project
     * @return the project's version, or the latest one the environment knows when it cannot be read
     */
    private static Version platformVersion(IProject project)
    {
        try
        {
            Activator activator = Activator.getDefault();
            IV8ProjectManager manager = activator == null ? null : activator.getV8ProjectManager();
            IV8Project v8Project = manager == null ? null : manager.getProject(project);
            Version version = v8Project == null ? null : v8Project.getVersion();
            if (version != null)
            {
                return version;
            }
        }
        catch (RuntimeException e)
        {
            // A project closing or mid-import: fall back to the runtime-version support the way
            // the stock pictures do, and a missing version degrades to the latest one - which is
            // all a reader of platform defaults needs.
            Activator.logWarning("Reading the platform version of " + project.getName() //$NON-NLS-1$
                + " failed: " + e.getMessage()); //$NON-NLS-1$
        }
        return StockPictures.versionOf(project.getName());
    }

    /**
     * How much of an object the caller wants.
     * <p>
     * Carried as one value rather than two parameters because it travels through every describe method
     * unchanged, and a pair of unrelated-looking arguments threaded through four signatures is how they
     * end up passed in the wrong order.
     * </p>
     */
    private static final class View
    {
        /** The sections asked for, or <code>null</code> for all of them. */
        final Set<String> sections;

        /** Whether only the section map was asked for. */
        final boolean outline;

        View(Set<String> sections, boolean outline)
        {
            this.sections = sections;
            this.outline = outline;
        }
    }

    /**
     * Describes each object of an external-object project, straight from the project model.
     *
     * @param project the project
     * @param projectName the project name, for the heading
     * @param objectFqns the FQNs to describe
     * @param full whether to dump every property
     * @param language the requested synonym language, or <code>null</code>
     * @param view which sections to write, and whether to write only their names and sizes
     * @return the markdown
     */
    private static String describeExternal(IProject project, String projectName, List<String> objectFqns,
        boolean full, String language, View view)
    {
        String effectiveLanguage = language != null && !language.isEmpty() ? language : DEFAULT_LANGUAGE;
        Version version = platformVersion(project);

        StringBuilder builder = new StringBuilder();
        builder.append("# Metadata Object Details: ").append(projectName).append(" (external)\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        for (String fqn : objectFqns)
        {
            builder.append(externalObjectSection(
                normalized -> ExternalProjectResolver.resolveByFqn(project, normalized),
                fqn, full, effectiveLanguage, view.sections, view.outline, version));
            builder.append(SECTION_SEPARATOR);
        }
        return builder.toString();
    }

    /**
     * Answers one requested FQN of an external-object project.
     * <p>
     * An FQN that resolves to nothing is refused by name. Nothing stands in for it: describing the
     * project's root object because the root happens to resolve would answer a question nobody
     * asked, and a caller who misspelled an FQN would read a full description of a different
     * object instead of learning their request found nothing.
     * </p>
     * <p>
     * Package-private with the resolver handed in so the refusal is testable without a live
     * external-project model. Without a platform version, which is this overload, the defaults of
     * a standard attribute the model does not store are read for the latest version the
     * environment knows.
     * </p>
     *
     * @param resolve resolves a normalized FQN to the project's object, or <code>null</code>
     * @param fqn the requested FQN, as the caller wrote it
     * @param full whether to dump every property
     * @param language the synonym language
     * @param sections which sections to write, or <code>null</code> for all of them
     * @param outline whether to write only the section map
     * @return the object's markdown, or a {@code **Error:**} line
     */
    static String externalObjectSection(Function<String, MdObject> resolve, String fqn, boolean full,
        String language, Set<String> sections, boolean outline)
    {
        return externalObjectSection(resolve, fqn, full, language, sections, outline, null);
    }

    /**
     * Answers one requested FQN of an external-object project, a nested address included.
     * <p>
     * The root is resolved by its first two segments and the rest of the address is walked by the
     * same read-only walk a configuration object gets, so an attribute of an external data
     * processor opens the way an attribute of a catalog does.
     * </p>
     *
     * @param resolve resolves a normalized FQN to the project's object, or <code>null</code>
     * @param fqn the requested FQN, as the caller wrote it
     * @param full whether to dump every property
     * @param language the synonym language
     * @param sections which sections to write, or <code>null</code> for all of them
     * @param outline whether to write only the section map
     * @param version the project's platform version; may be <code>null</code>
     * @return the object's markdown, or a {@code **Error:**} line
     */
    static String externalObjectSection(Function<String, MdObject> resolve, String fqn, boolean full,
        String language, Set<String> sections, boolean outline, Version version)
    {
        String normalized = MetadataTypeCatalog.normalizeFqn(fqn);
        String[] parts = normalized.split("\\."); //$NON-NLS-1$
        String rootFqn = parts.length >= 2 ? parts[0] + "." + parts[1] : normalized; //$NON-NLS-1$ //$NON-NLS-2$
        MdObject object = resolve.apply(rootFqn);
        if (object == null)
        {
            return "**Error:** no such object: " + fqn + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (parts.length > 2)
        {
            return nestedSection(parts[0], object, parts, fqn, full, language, sections, outline, version);
        }
        return MetadataFormatterHub.format(object, full, language, sections, outline);
    }

    /**
     * Describes one object of a configuration, or the nested element an address names under it.
     * <p>
     * Package-private for the nested-address test: the project's platform version is handed in
     * rather than read from a workspace.
     * </p>
     *
     * @param configuration the configuration
     * @param fqn the fully qualified name
     * @param full whether to dump every property
     * @param language the synonym language
     * @param sections which sections to write, or <code>null</code> for all of them
     * @param outline whether to write only the section map
     * @param version the project's platform version, for a standard attribute the model does not
     *            store; may be <code>null</code>
     * @return the object's markdown, or a {@code **Error:**} line
     */
    static String objectSection(Configuration configuration, String fqn, boolean full, String language,
        Set<String> sections, boolean outline, Version version)
    {
        return objectSection(configuration, fqn, full, language, new View(sections, outline), null,
            version);
    }

    /**
     * Describes one object of a configuration, or the nested element an address names under it.
     *
     * @param configuration the configuration
     * @param fqn the fully qualified name
     * @param full whether to dump every property
     * @param language the synonym language
     * @param view which sections to write, and whether to write only their names and sizes
     * @param supportMode the support mode of an object, or <code>null</code> when the project is not
     *            on support
     * @param version the project's platform version; may be <code>null</code>
     * @return the object's markdown, or a {@code **Error:**} line
     */
    private static String objectSection(Configuration configuration, String fqn, boolean full,
        String language, View view, Function<MdObject, String> supportMode, Version version)
    {
        // The configuration root is an MdObject like any other, but it lives in no
        // collection, so the Type.Name lookup below could never find it and the answer
        // was "no such object" for the one object every project certainly has. Asking
        // the model about the root - its name, synonym, default language, mobile and
        // interface properties - meant reading the .mdo by hand instead.
        String rootAnswer = configurationRootDetails(configuration, fqn, full, language, view, supportMode);
        if (rootAnswer != null)
        {
            return rootAnswer;
        }
        String[] parts = fqn.split("\\."); //$NON-NLS-1$
        if (parts.length < 2)
        {
            return "**Error:** invalid FQN: " + fqn //$NON-NLS-1$
                + ". Expected the form Type.Name (e.g. Catalog.Products)\n"; //$NON-NLS-1$
        }
        String type = parts[0];
        String name = parts[1];
        String normalizedType = MetadataTypeCatalog.toEnglishSingular(type);
        if (normalizedType != null)
        {
            type = normalizedType;
        }
        MdObject object = MetadataTypeCatalog.findObject(configuration, type, name);
        if (object == null)
        {
            return "**Error:** no such object: " + fqn + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (parts.length > 2)
        {
            return nestedSection(type, object, parts, fqn, full, language, view.sections, view.outline,
                version);
        }
        return MetadataFormatterHub.format(object, full, language, view.sections, view.outline,
            supportMode);
    }

    /**
     * Answers the nested part of an address with the element it names, or a refusal naming the part
     * that did not resolve.
     * <p>
     * The address used to be cut at its second segment and the owner described instead, with
     * nothing in the answer to say so. An agent that had searched for an attribute and opened the
     * hit read a different object than the one it had found.
     * </p>
     *
     * @param type the canonical type segment, for the address on the heading
     * @param owner the object the first two segments name
     * @param parts the FQN split on dots
     * @param fqn the FQN as the caller wrote it, for the refusal
     * @param full whether to dump every property
     * @param language the synonym language
     * @param sections which sections to write, or <code>null</code> for all of them
     * @param outline whether to write only the section map
     * @param version the project's platform version; may be <code>null</code>
     * @return the element's card, or a {@code **Error:**} line
     */
    private static String nestedSection(String type, MdObject owner, String[] parts, String fqn,
        boolean full, String language, Set<String> sections, boolean outline, Version version)
    {
        ChildResolution resolution = BmObjectHelper.resolveChildReadOnly(owner, parts, 2, version);
        if (resolution.resolved())
        {
            String kind = BmObjectHelper.canonicalChildKind(parts[parts.length - 2]);
            return MetadataFormatterHub.formatNested(resolution.object,
                address(type, owner, parts, resolution.path), kind,
                resolution.status == ChildResolution.Status.DEFAULTS, full, language, sections, outline);
        }
        return nestedRefusal(resolution, type, owner, parts, fqn);
    }

    /**
     * The address an answer opens with: the canonical type, the owner's own name, and then each
     * resolved pair as the English kind and the name the model spells.
     * <p>
     * The caller's spelling of the kinds may be Russian and of the names another case; the address
     * handed back is the one the search prints and every tool takes.
     * </p>
     *
     * @param type the canonical type segment
     * @param owner the object the first two segments name
     * @param parts the FQN split on dots
     * @param path the children the walk resolved, the last one the addressed element
     * @return the address
     */
    private static String address(String type, MdObject owner, String[] parts, List<EObject> path)
    {
        StringBuilder address = new StringBuilder(type).append('.').append(owner.getName()); //$NON-NLS-1$
        for (int step = 0; step < path.size(); step++)
        {
            String written = parts[2 + 2 * step];
            String kind = BmObjectHelper.canonicalChildKind(written);
            address.append('.').append(kind == null ? written : kind).append('.').append(nameOf(path.get(step))); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return address.toString();
    }

    /**
     * Says which part of a nested address did not resolve, and what the owner has instead.
     * <p>
     * Each failure is its own sentence. An unknown kind, a collection the owner does not have, a
     * misspelled name and a standard attribute the model cannot vouch for are different mistakes,
     * and a refusal that named none of them would send the agent back to guess. The names are
     * listed where they are cheap - the walk already holds them, a standard attribute by both of
     * its spellings - and a close one is pointed out.
     * </p>
     *
     * @param resolution how the walk stopped
     * @param type the canonical type segment
     * @param owner the object the first two segments name
     * @param parts the FQN split on dots
     * @param fqn the FQN as the caller wrote it
     * @return the refusal, a {@code **Error:**} line
     */
    private static String nestedRefusal(ChildResolution resolution, String type, MdObject owner,
        String[] parts, String fqn)
    {
        // Everything the caller or the model spelled goes into the line contained: an address is
        // data, and a value that opens with a hash must not open a heading in an error line.
        String asked = MarkdownContainment.data(fqn);
        if (resolution.status == ChildResolution.Status.MALFORMED)
        {
            return "**Error:** invalid nested address: " + asked //$NON-NLS-1$
                + ". After the owner, a nested address continues with kind and name pairs, for example " //$NON-NLS-1$
                + MarkdownContainment.data(parts[0]) + "." + MarkdownContainment.data(parts[1]) //$NON-NLS-1$ //$NON-NLS-2$
                + ".Attribute.Name\n"; //$NON-NLS-1$
        }
        String where = MarkdownContainment.data(address(type, owner, parts, resolution.path));
        String kind = MarkdownContainment.data(resolution.kind);
        if (resolution.status == ChildResolution.Status.NO_COLLECTION)
        {
            if (BmObjectHelper.childKindGetter(resolution.kind) == null)
            {
                return "**Error:** unknown child kind '" + kind + "' in " + asked + ". " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + whatItHas(where, resolution.available) + "\n"; //$NON-NLS-1$
            }
            return "**Error:** " + where + " has no " + kind + " collection, so " + asked + " cannot be read. " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + whatItHas(where, resolution.available) + "\n"; //$NON-NLS-1$
        }
        if (resolution.status == ChildResolution.Status.UNVERIFIED)
        {
            // Not a missing element: the name may well be one the platform provides, and only the
            // model's standard fields could tell - and could not be read.
            return "**Error:** " + asked + " is not stored in the model, and the standard fields of " //$NON-NLS-1$ //$NON-NLS-2$
                + where + " could not be read to tell whether the platform provides a standard attribute " //$NON-NLS-1$
                + "with this name. This is not a missing element. Ask for " + where + " to read what it holds.\n"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        boolean standard = "StandardAttribute".equals(BmObjectHelper.canonicalChildKind(resolution.kind)); //$NON-NLS-1$
        String what = standard ? "standard attribute" : kind; //$NON-NLS-1$
        String name = MarkdownContainment.data(resolution.name);
        StringBuilder refusal = new StringBuilder("**Error:** no such element: ").append(asked) //$NON-NLS-1$
            .append(". ").append(where).append(" has no ").append(what).append(" named '") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .append(name).append("'."); //$NON-NLS-1$
        String close = TextSuggest.closest(resolution.name, spellings(resolution.available));
        if (close != null)
        {
            refusal.append(" Did you mean '").append(MarkdownContainment.data(close)).append("'?"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!resolution.available.isEmpty())
        {
            // A sentence of its own, so it opens with a capital like the one before it.
            refusal.append(' ').append(Character.toUpperCase(what.charAt(0))).append(what.substring(1)) //$NON-NLS-1$
                .append(" names in ").append(where).append(": ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(MarkdownContainment.data(names(resolution.available)));
        }
        return refusal.append('\n').toString();
    }

    /**
     * Every spelling the names of a refusal carry: {@code Date (Дата)} names two, and a caller who
     * misspelled either should be offered the one they meant.
     *
     * @param listed the names as the walk listed them
     * @return each English name and each Russian one beside it, in order
     */
    private static List<String> spellings(List<String> listed)
    {
        List<String> spellings = new ArrayList<>();
        for (String name : listed)
        {
            int open = name.lastIndexOf(" ("); //$NON-NLS-1$
            if (open > 0 && name.endsWith(")")) //$NON-NLS-1$
            {
                spellings.add(name.substring(0, open));
                spellings.add(name.substring(open + 2, name.length() - 1));
            }
            else
            {
                spellings.add(name);
            }
        }
        return spellings;
    }

    /**
     * The sentence about what an object does have, for a refusal that names what it has not.
     *
     * @param where the object's address
     * @param kinds the kinds of child collection it holds, in walk order
     * @return the sentence
     */
    private static String whatItHas(String where, List<String> kinds)
    {
        if (kinds.isEmpty())
        {
            return where + " holds no child collection this tool reads."; //$NON-NLS-1$
        }
        return where + " has: " + String.join(", ", kinds); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Lists names for a refusal, cut after {@link #NAMES_IN_A_REFUSAL} with the rest counted.
     *
     * @param names the names, in the model's order
     * @return the list
     */
    private static String names(List<String> names)
    {
        if (names.size() <= NAMES_IN_A_REFUSAL)
        {
            return String.join(", ", names); //$NON-NLS-1$
        }
        return String.join(", ", names.subList(0, NAMES_IN_A_REFUSAL)) + ", ... (+" //$NON-NLS-1$ //$NON-NLS-2$
            + (names.size() - NAMES_IN_A_REFUSAL) + " more)"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The name an object spells, or its model class when it has none.
     *
     * @param object the object, not <code>null</code>
     * @return the name, never <code>null</code>
     */
    private static String nameOf(EObject object)
    {
        org.eclipse.emf.ecore.EStructuralFeature feature = object.eClass().getEStructuralFeature("name"); //$NON-NLS-1$
        Object name = feature == null ? null : object.eGet(feature);
        return name == null || name.toString().isEmpty() ? object.eClass().getName() : name.toString();
    }

    /**
     * Reads an FQN as a request for the configuration root.
     *
     * @param fqn the requested FQN (nullable)
     * @return the name asked for, {@code ""} when the root was addressed without one, or
     *         <code>null</code> when this FQN is about some other object
     */
    static String rootRequestName(String fqn)
    {
        if (fqn == null)
        {
            return null;
        }
        String trimmed = fqn.trim();
        int dot = trimmed.indexOf('.');
        String head = dot < 0 ? trimmed : trimmed.substring(0, dot);
        if (!"Configuration".equalsIgnoreCase(head) && !"Конфигурация".equalsIgnoreCase(head)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return null;
        }
        return dot < 0 ? "" : trimmed.substring(dot + 1).trim(); //$NON-NLS-1$
    }

    /**
     * Answers for the configuration root, which no collection holds.
     * <p>
     * Accepts {@code Configuration} on its own and {@code Configuration.<name>}, in
     * English or Russian. A name that does not match is refused by NAME rather than
     * silently formatting the only configuration there is - the caller who spelled it
     * wrong is otherwise told about an object they did not ask for.
     * </p>
     *
     * @param configuration the project's configuration (non-null)
     * @param fqn the requested FQN
     * @param full whether the caller asked for the full view
     * @param language the requested language, or <code>null</code>
     * @param view the requested sections
     * @param supportMode the support mode of an object, or <code>null</code> when the project is not
     *            on support
     * @return the formatted root, an error naming the mismatch, or <code>null</code> when
     *         {@code fqn} does not address the root at all
     */
    private static String configurationRootDetails(Configuration configuration, String fqn,
        boolean full, String language, View view, Function<MdObject, String> supportMode)
    {
        String asked = rootRequestName(fqn);
        if (asked == null)
        {
            return null;
        }
        String actual = configuration.getName();
        // Case-insensitive like every other FQN lookup here - the collection search matches
        // object names with equalsIgnoreCase, and a root that alone insisted on exact case
        // would be a rule nobody could guess from the other objects.
        if (!asked.isEmpty() && !asked.equalsIgnoreCase(actual))
        {
            return "**Error:** no such configuration: " + asked //$NON-NLS-1$
                + ". This project's configuration is named " + actual //$NON-NLS-1$
                + " - ask for Configuration." + actual + " or just Configuration.\n"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return MetadataFormatterHub.format(configuration, full, language, view.sections, view.outline,
            supportMode);
    }

    /**
     * The language the synonyms are read by, as a code - the form the synonym map and the formatter
     * both key on. A requested value that is a language name is translated through the
     * configuration's language list, and an unset request answers the configuration's default
     * language code.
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
}
