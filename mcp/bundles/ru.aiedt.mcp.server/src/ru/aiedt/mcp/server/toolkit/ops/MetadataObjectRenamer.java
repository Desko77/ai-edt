/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.CompositeChange;
import org.eclipse.swt.widgets.Display;
import org.eclipse.text.edits.TextEdit;
import org.eclipse.ui.PlatformUI;
import org.osgi.framework.Bundle;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.md.refactoring.core.IMdRefactoringService;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.refactoring.core.CleanReferenceProblem;
import com._1c.g5.v8.dt.refactoring.core.EditingForbiddenProblem;
import com._1c.g5.v8.dt.refactoring.core.INativeChangeRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringProblem;
import com._1c.g5.v8.dt.refactoring.core.RefactoringStatus;
import com._1c.g5.v8.dt.refactoring.core.ltk.BmObjectTextContentChange;
import com._1c.g5.v8.dt.refactoring.core.ltk.BmObjectTextContentCompositeChange;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.MarkdownContainment;
import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.support.MarkdownTableHelper;
import ru.aiedt.mcp.server.support.BmDcsHelper;
import ru.aiedt.mcp.server.support.BmObjectHelper;
import ru.aiedt.mcp.server.support.ExternalProjectResolver;
import ru.aiedt.mcp.server.support.MetadataGuards;
import ru.aiedt.mcp.server.support.MetadataTypeCatalog;
import ru.aiedt.mcp.server.support.ModelEditabilityGuard;
import ru.aiedt.mcp.server.support.ProjectResolver;
import ru.aiedt.mcp.server.support.TextSearcherCompatibility;
import ru.aiedt.mcp.server.support.TextSuggest;

/**
 * Rename a metadata object (top-level or nested attribute / tabular section / dimension / resource /
 * form / template / command) with full cascade refactoring across BSL modules, forms and metadata.
 * <p>
 * Runs in two phases: a non-mutating preview that lists every change with file / line / column /
 * method context, and a confirm pass that performs the rename. Both phases number the changes the
 * same way - one number per change the write may switch off, a regular item one number it cannot
 * skip, an empty composite none - so a number read off the preview turns off exactly the change
 * whose places carry it, however many text edits that change holds. The places of a numbered
 * change come from the change's own edits and from EDT's exact-match text search, which also
 * lists the textual mentions no change rewrites. The search is reached by reflective cross-bundle
 * class loading because the plugin deliberately does not declare compile-time dependencies on the
 * BSL UI bundle (doing so would break headless installs); when it could not run, the preview says
 * so instead of reading as a complete list.
 * </p>
 * <p>
 * After a confirmed rename, an optional off-thread scan walks BSL modules for surviving whole-word
 * textual mentions of the OLD name (string literals, query text, comments) that the semantic refactoring
 * does not touch.
 * </p>
 */
public class MetadataObjectRenamer implements IMcpTool
{
    public static final String NAME = "rename_metadata_object"; //$NON-NLS-1$

    /** The EDT bundle that owns the text search this tool reaches by name. */
    private static final String SEARCH_CORE = "com._1c.g5.v8.dt.search.core"; //$NON-NLS-1$

    /** The derived-data provider EDT 14 appends to the TextSearcher constructor. */
    private static final String DERIVED_PROVIDER = "com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Back-compat alias of `edit_metadata` `operation=rename_metadata_object`; prefer the facade for new prompts. " //$NON-NLS-1$
            + "Change the name of a metadata object or one of its children (Attribute, TabularSection, " //$NON-NLS-1$
            + "Dimension, Resource, Form, Template, Command), cascading the update. " //$NON-NLS-1$
            + "Every usage across BSL code, forms, and nearby metadata is rewritten to match. " //$NON-NLS-1$
            + "WORKFLOW: 1) Call without confirm (or with dryRun=true) to receive a dry run listing each change and its index. " //$NON-NLS-1$
            + "2) Look over the dry run - one index per change, repeated on every place of that change; each row carries a file, a description and an on/off flag. " //$NON-NLS-1$
            + "3) Call again with confirm=true. Optionally add disableIndices to leave chosen changes and all their places alone. " //$NON-NLS-1$
            + "Accepts FQNs like 'Catalog.Products', 'Document.SalesOrder.Attribute.Amount', " //$NON-NLS-1$
            + "'Catalog.Nomenclature.Template.PrintForm', 'Document.Order.Form.OrderForm' or " //$NON-NLS-1$
            + "'Document.Order.Command.DoSomething'. A child address must carry the owner, the child type " //$NON-NLS-1$
            + "and the child name; it never renames the owner. " //$NON-NLS-1$
            + "Type names in Russian work too. When confirmed it also sweeps BSL modules for " //$NON-NLS-1$
            + "leftover plain-text traces of the former name that the refactoring leaves alone " //$NON-NLS-1$
            + "(scanLeftovers, default true)."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("projectName", "Name of the EDT project (required)", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("objectFqn", //$NON-NLS-1$
                "FQN of the object you want to rename " //$NON-NLS-1$
                    + "(for example 'Catalog.Products', 'Document.SalesOrder.Attribute.Amount', " //$NON-NLS-1$
                    + "'Catalog.Nomenclature.Template.PrintForm', 'Document.Order.Form.OrderForm', " //$NON-NLS-1$
                    + "'Document.Order.Command.DoSomething'). " //$NON-NLS-1$
                    + "Names in Russian are accepted; a child address carries the owner, the child type and the child name.", true) //$NON-NLS-1$
            .stringProperty("newName", "The name to give the object (required)", true) //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("confirm", //$NON-NLS-1$
                "Pass true to carry out the rename. Defaults to false, which only builds the dry run. Ignored when dryRun=true.") //$NON-NLS-1$
            .booleanProperty("dryRun", //$NON-NLS-1$
                "Preview only: list the changes without writing, even when confirm=true. Default false.") //$NON-NLS-1$
            .stringProperty("disableIndices", //$NON-NLS-1$
                "Numbers of changes to leave out, comma-separated (taken from the dry run). " //$NON-NLS-1$
                    + "A number removes every place listed under it. Only skippable changes may be turned off. " //$NON-NLS-1$
                    + "Example: '2,3,5'") //$NON-NLS-1$
            .integerProperty("maxResults", //$NON-NLS-1$
                "Upper bound on how many places the dry run lists (default 20). 0 removes the cap.") //$NON-NLS-1$
            .booleanProperty("scanLeftovers", //$NON-NLS-1$
                "Once the rename is confirmed, comb BSL modules for whole-word plain-text traces " //$NON-NLS-1$
                    + "of the FORMER name (string literals / query text / comments) that the semantic " //$NON-NLS-1$
                    + "refactoring leaves untouched. Default true; listed as items to review by hand.") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        if (projectName != null && !projectName.isEmpty())
        {
            return "rename-refactoring-" + projectName.toLowerCase() + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "rename-refactoring.md"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String objectFqn = JsonUtils.extractStringArgument(params, "objectFqn"); //$NON-NLS-1$
        String newName = JsonUtils.extractStringArgument(params, "newName"); //$NON-NLS-1$
        boolean confirmRequested = JsonUtils.extractBooleanArgument(params, "confirm", false); //$NON-NLS-1$ //$NON-NLS-2$
        boolean dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$ //$NON-NLS-2$
        final boolean confirm = appliesRename(confirmRequested, dryRun);
        String disableIndicesStr = JsonUtils.extractStringArgument(params, "disableIndices"); //$NON-NLS-1$
        int maxResults = Math.max(0, JsonUtils.extractIntArgument(params, "maxResults", 20)); //$NON-NLS-1$ //$NON-NLS-2$
        boolean scanLeftovers = JsonUtils.extractBooleanArgument(params, "scanLeftovers", true); //$NON-NLS-1$ //$NON-NLS-2$

        // Parse disableIndices (silent skip on NumberFormatException).
        Set<Integer> disableIndices = new HashSet<>();
        if (disableIndicesStr != null && !disableIndicesStr.isEmpty())
        {
            for (String part : disableIndicesStr.split(",")) //$NON-NLS-1$
            {
                try
                {
                    disableIndices.add(Integer.parseInt(part.trim()));
                }
                catch (NumberFormatException e)
                {
                    // silent skip
                }
            }
        }

        if (projectName == null || projectName.isEmpty())
        {
            return "Error: projectName must be supplied. " //$NON-NLS-1$
                + "Example: {projectName: 'MyProject', objectFqn: 'Catalog.Products', newName: 'Goods'}"; //$NON-NLS-1$
        }
        if (objectFqn == null || objectFqn.isEmpty())
        {
            return "Error: objectFqn must be supplied. " //$NON-NLS-1$
                + "Such as: 'Catalog.Products', 'Document.SalesOrder.Attribute.Amount', " //$NON-NLS-1$
                + "'Catalog.Products.TabularSection.Prices'"; //$NON-NLS-1$
        }
        if (newName == null || newName.isEmpty())
        {
            return "Error: newName must be supplied. " //$NON-NLS-1$
                + "Example: {projectName: 'MyProject', objectFqn: 'Catalog.Products', newName: 'Goods'}"; //$NON-NLS-1$
        }
        String mixedAlphabet = ru.aiedt.mcp.server.support.OneAlphabetPerWord.whatIsWrong(newName);
        if (mixedAlphabet != null)
        {
            return "Error: " + mixedAlphabet; //$NON-NLS-1$
        }

        final Set<Integer> finalDisableIndices = disableIndices;
        AtomicReference<String> resultRef = new AtomicReference<>();
        Display display = PlatformUI.getWorkbench().getDisplay();
        display.syncExec(() ->
        {
            try
            {
                resultRef.set(executeInternal(projectName, objectFqn, newName, confirm, finalDisableIndices,
                    maxResults));
            }
            catch (Exception e)
            {
                Activator.logError("Unhandled exception in rename_metadata_object", e); //$NON-NLS-1$
                resultRef.set("Error: " + e.getMessage()); //$NON-NLS-1$
            }
        });
        String result = resultRef.get();

        // Post-execute leftover scan - OFF the UI thread (file I/O + regex, no BM/UI access; running it
        // here does not extend the syncExec UI freeze). Only when something was actually renamed.
        if (scanLeftovers && confirm && result != null && !result.startsWith("Error") //$NON-NLS-1$
            && !result.contains("performedCount: 0\n")) //$NON-NLS-1$
        {
            String oldName = objectFqn.substring(objectFqn.lastIndexOf('.') + 1);
            IProject scanProject = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
            if (!oldName.isEmpty() && scanProject != null && scanProject.exists())
            {
                result += buildLeftoverScan(scanProject, oldName);
            }
        }
        return result;
    }

    /**
     * Whether a call writes or previews. A preview is the default, and an explicit {@code dryRun=true}
     * wins over {@code confirm=true} so a caller who asks for a preview never gets a write.
     *
     * @param confirm whether the caller passed confirm=true
     * @param dryRun whether the caller passed dryRun=true
     * @return {@code true} only when the rename may be applied
     */
    static boolean appliesRename(boolean confirm, boolean dryRun)
    {
        return confirm && !dryRun;
    }

    /**
     * UI-thread entry point. Resolves the target object, builds EDT's rename refactoring collection, then
     * branches to preview or execute.
     */
    private String executeInternal(String projectName, String objectFqn, String newName, boolean confirm,
        Set<Integer> disableIndices, int maxResults)
    {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
        if (project == null || !project.exists())
        {
            return "Error: " + ProjectResolver.describeNotFound(projectName); //$NON-NLS-1$
        }

        IConfigurationProvider configProvider = Activator.getDefault().getConfigurationProvider();
        if (configProvider == null)
        {
            return "Error: Configuration provider is unavailable"; //$NON-NLS-1$
        }
        // An external-object project answers getConfiguration() with a foreign configuration - finding a
        // namesake there would rename the wrong object.
        if (ExternalProjectResolver.isExternalProject(project))
        {
            return "Error: rename_metadata_object cannot handle external-object projects yet ('" //$NON-NLS-1$
                + projectName
                + "' contains external data processors / reports). Rename the object from the EDT UI, " //$NON-NLS-1$
                + "or build it again under the new name."; //$NON-NLS-1$
        }

        Configuration config = configProvider.getConfiguration(project);
        if (config == null)
        {
            return "Error: Unable to obtain the configuration for project: " + projectName; //$NON-NLS-1$
        }

        IMdRefactoringService refactoringService = Activator.getDefault().getMdRefactoringService();
        if (refactoringService == null)
        {
            return "Error: IMdRefactoringService is unavailable"; //$NON-NLS-1$
        }

        objectFqn = MetadataTypeCatalog.normalizeFqn(objectFqn);
        Resolution resolution = resolveObject(config, objectFqn);
        MdObject targetObject = resolution.object;
        if (targetObject == null)
        {
            return "Error: " + resolution.error; //$NON-NLS-1$
        }

        String targetRefusal = targetRefusal(project, config, targetObject, objectFqn, newName);
        if (targetRefusal != null)
        {
            return "Error: " + targetRefusal; //$NON-NLS-1$
        }

        // Returns a COLLECTION because renaming a base object also renames in extension projects.
        Collection<IRefactoring> refactorings;
        try
        {
            refactorings = refactoringService.createMdObjectRenameRefactoring(targetObject, newName);
        }
        catch (RuntimeException | LinkageError failure)
        {
            if (isNewChildKind(resolution.kind))
            {
                Activator.logError("Could not build the rename refactoring for " + objectFqn, failure); //$NON-NLS-1$
                return "Error: " + refactoringBuildRefusal(resolution.kind, objectFqn, failure); //$NON-NLS-1$
            }
            throw failure;
        }
        boolean built = refactorings != null && !refactorings.isEmpty();
        if (built && isNewChildKind(resolution.kind))
        {
            // A child kind is supported only when the service actually produced a refactoring with
            // work in it; a returned-but-empty refactoring would rename nothing.
            built = false;
            for (IRefactoring refactoring : refactorings)
            {
                Collection<IRefactoringItem> items = refactoring.getItems();
                if (items != null && !items.isEmpty())
                {
                    built = true;
                    break;
                }
            }
        }
        if (!built)
        {
            if (isNewChildKind(resolution.kind))
            {
                return "Error: " + unsupportedRefactoring(resolution.kind, objectFqn, //$NON-NLS-1$
                    "the EDT refactoring service returned no rename refactoring for it"); //$NON-NLS-1$
            }
            return "Error: Could not build the rename refactoring for: " + objectFqn; //$NON-NLS-1$
        }

        String forbiddenRefusal = forbiddenEditRefusal(objectFqn, refactorings);
        if (forbiddenRefusal != null)
        {
            return "Error: " + forbiddenRefusal; //$NON-NLS-1$
        }

        if (!confirm)
        {
            return buildPreview(project, objectFqn, newName, targetObject, refactorings, maxResults);
        }
        return performRename(objectFqn, newName, refactorings, disableIndices);
    }

    /**
     * Builds the markdown preview. The changes are numbered the way the write numbers them (see
     * {@link #numberChanges}), each with its places: line, column and context read from the change's
     * own edits, refined by EDT's exact text search where it found the same spot. The search's
     * matches that no change rewrites are listed apart, without a number, and a search that did not
     * run is said so in the answer rather than reading as "nothing found".
     */
    private String buildPreview(IProject project, String objectFqn, String newName, MdObject targetObject,
        Collection<IRefactoring> refactorings, int maxResults)
    {
        String oldName = targetObject.getName();

        // Pipeline A: EDT exact-match text search (reflective). Never throws; reports what it did.
        ExactSearch search = runExactSearch(project, targetObject);

        // The changes, numbered as the write will number them.
        List<NumberedChange> numbered = numberChanges(refactorings);
        Set<String> consumed = new HashSet<>();
        List<ChangePoint> allChanges = new ArrayList<>();
        for (NumberedChange entry : numbered)
        {
            if (entry.leaf == null)
            {
                // Regular rename item: not skippable, but the number is taken and shown.
                allChanges.add(new ChangePoint(entry.index, "rename", null, null, entry.item.getName(), //$NON-NLS-1$
                    entry.item.isOptional(), entry.item.isChecked(), -1, -1, null, null));
                continue;
            }
            allChanges.addAll(placesOf(entry, search.matches, consumed));
        }
        List<ExactMatchInfo> uncovered = new ArrayList<>();
        for (Map.Entry<String, ExactMatchInfo> match : search.matches.entrySet())
        {
            if (!consumed.contains(match.getKey()))
            {
                uncovered.add(match.getValue());
            }
        }
        List<String> allProblems = collectUnresolvedReferences(refactorings);

        // Assemble markdown.
        long enabledCount = allChanges.stream().filter(c -> c.enabled).count();
        int shown = (maxResults > 0) ? Math.min(allChanges.size(), maxResults) : allChanges.size();

        StringBuilder sb = new StringBuilder();
        sb.append("---\n"); //$NON-NLS-1$
        sb.append("action: preview\n"); //$NON-NLS-1$
        sb.append("objectFqn: ").append(objectFqn).append('\n');
        sb.append("newName: ").append(newName).append('\n');
        sb.append("totalChanges: ").append(allChanges.size()).append('\n');
        sb.append("numberedChanges: ").append(numbered.size()).append('\n');
        sb.append("enabledChanges: ").append(enabledCount).append('\n');
        sb.append("unresolvedReferences: ").append(allProblems.size()).append('\n');
        sb.append("debugExactMatches: ").append(search.matches.size()).append('\n');
        sb.append("exactSearch: ").append(search.status).append('\n');
        sb.append("---\n"); //$NON-NLS-1$

        sb.append("# Rename Dry Run: `").append(objectFqn).append("` → `").append(newName) //$NON-NLS-1$ //$NON-NLS-2$
            .append("`\n\n"); //$NON-NLS-1$

        sb.append("**Change points in total:** ").append(allChanges.size()).append(" | ") //$NON-NLS-1$ //$NON-NLS-2$
            .append("**Numbered changes:** ").append(numbered.size()) //$NON-NLS-1$ //$NON-NLS-2$
            .append(" | **On by default:** ").append(enabledCount).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        if (allChanges.size() > shown)
        {
            sb.append("_Listing ").append(shown).append(" out of ").append(allChanges.size()) //$NON-NLS-1$ //$NON-NLS-2$
                .append(" places. Add `maxResults=").append(allChanges.size()).append("` for the whole list._\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        if (!ExactSearch.SEARCHED.equals(search.status))
        {
            sb.append("> ⚠️ ").append(MarkdownContainment.data(exactSearchWarning(search, project.getName(), oldName))) //$NON-NLS-1$
                .append("\n\n"); //$NON-NLS-1$
        }

        sb.append("## Detected Changes\n\n"); //$NON-NLS-1$
        sb.append("_One number per change, repeated on every place of that change; an empty group takes no number._\n\n"); //$NON-NLS-1$
        sb.append("| # | Kind | Details | Line | Col | On? | Optional | Project | FQN |\n"); //$NON-NLS-1$
        sb.append("|---|------|-------------|------|-----|---------|-----------|---------|-----|\n"); //$NON-NLS-1$
        for (int i = 0; i < shown; i++)
        {
            ChangePoint cp = allChanges.get(i);
            String enabledMark = cp.enabled ? "✅" : "❌"; //$NON-NLS-1$ //$NON-NLS-2$
            String optionalMark = cp.optional ? "Y" : "N"; //$NON-NLS-1$ //$NON-NLS-2$
            String description = cp.description != null ? escapeMarkdownCell(cp.description) : "—"; //$NON-NLS-1$
            String projectCell = cp.project != null ? escapeMarkdownCell(cp.project) : "—"; //$NON-NLS-1$
            String fqnCell = cp.fqn != null ? escapeMarkdownCell(cp.fqn) : "—"; //$NON-NLS-1$
            String line = cp.lineNumber > 0 ? String.valueOf(cp.lineNumber) : "—"; //$NON-NLS-1$
            String column = cp.columnNumber > 0 ? String.valueOf(cp.columnNumber) : "—"; //$NON-NLS-1$
            sb.append("| ").append(cp.index).append(" | ").append(cp.type).append(" | ") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                .append(MarkdownContainment.data(description))
                .append(" | ").append(line).append(" | ").append(column).append(" | ").append(enabledMark) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                .append(" | ").append(optionalMark).append(" | ").append(projectCell).append(" | ") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                .append(fqnCell).append(" |\n"); //$NON-NLS-1$
        }
        if (allChanges.size() > shown)
        {
            sb.append("| ... | | | | | | | | _").append(allChanges.size() - shown).append(" additional_ |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append('\n');

        // Code Context section.
        boolean anyContext = false;
        for (int i = 0; i < shown; i++)
        {
            if (allChanges.get(i).codeContext != null)
            {
                anyContext = true;
                break;
            }
        }
        if (anyContext)
        {
            sb.append("## Source Snippets\n"); //$NON-NLS-1$
            for (int i = 0; i < shown; i++)
            {
                ChangePoint cp = allChanges.get(i);
                if (cp.codeContext == null)
                {
                    continue;
                }
                sb.append("### #").append(cp.index); //$NON-NLS-1$
                if (cp.methodName != null)
                {
                    sb.append(" — ").append(MarkdownContainment.codeSpan(cp.methodName)); //$NON-NLS-1$
                }
                if (cp.fqn != null && cp.lineNumber > 0)
                {
                    sb.append(" · ").append(MarkdownContainment.codeSpan(escapeMarkdownCell(cp.fqn))) //$NON-NLS-1$
                        .append(':').append(cp.lineNumber);
                }
                sb.append('\n').append(MarkdownContainment.fence("bsl", cp.codeContext)).append('\n'); //$NON-NLS-1$
            }
        }

        if (!uncovered.isEmpty())
        {
            sb.append("## Text mentions the rename will not change\n\n"); //$NON-NLS-1$
            sb.append("_EDT's text search found ").append(uncovered.size()).append(" mention(s) of `") //$NON-NLS-1$ //$NON-NLS-2$
                .append(oldName).append("` that no numbered change above rewrites. The rename leaves them as ") //$NON-NLS-1$
                .append("they are, so they carry no number. Check them by hand._\n\n"); //$NON-NLS-1$
            sb.append("| Where | Line | Col | Project | FQN |\n"); //$NON-NLS-1$
            sb.append("|-------|------|-----|---------|-----|\n"); //$NON-NLS-1$
            for (ExactMatchInfo info : uncovered)
            {
                sb.append("| ").append(MarkdownContainment.codeSpan(escapeMarkdownCell(info.where))) //$NON-NLS-1$
                    .append(" | ").append(info.lineNumber > 0 ? String.valueOf(info.lineNumber) : "—") //$NON-NLS-1$ //$NON-NLS-2$
                    .append(" | ").append(info.columnNumber > 0 ? String.valueOf(info.columnNumber) : "—") //$NON-NLS-1$ //$NON-NLS-2$
                    .append(" | ").append(info.project != null ? escapeMarkdownCell(info.project) : "—") //$NON-NLS-1$ //$NON-NLS-2$
                    .append(" | ").append(info.fqn != null ? escapeMarkdownCell(info.fqn) : "—") //$NON-NLS-1$ //$NON-NLS-2$
                    .append(" |\n"); //$NON-NLS-1$
            }
            sb.append('\n');
            for (ExactMatchInfo info : uncovered)
            {
                if (info.codeContext == null)
                {
                    continue;
                }
                sb.append("### — ").append(MarkdownContainment.codeSpan(escapeMarkdownCell(info.where))); //$NON-NLS-1$
                if (info.lineNumber > 0)
                {
                    sb.append(':').append(info.lineNumber); //$NON-NLS-1$
                }
                if (info.methodName != null)
                {
                    sb.append(" — ").append(MarkdownContainment.codeSpan(info.methodName)); //$NON-NLS-1$
                }
                sb.append('\n').append(MarkdownContainment.fence("bsl", info.codeContext)).append('\n'); //$NON-NLS-1$
            }
        }

        if (!allProblems.isEmpty())
        {
            sb.append("## Unresolved References\n\n"); //$NON-NLS-1$
            for (String problem : allProblems)
            {
                sb.append("- ").append(problem).append('\n'); //$NON-NLS-1$
            }
            sb.append('\n');
        }

        sb.append("> Re-run with `confirm=true` to apply it.\n"); //$NON-NLS-1$
        sb.append("> A number names one change. Add `disableIndices='1,2,3'` to leave out every place of those " //$NON-NLS-1$
            + "numbers (skippable changes only).\n"); //$NON-NLS-1$
        return sb.toString();
    }

    /**
     * The one-line warning for an exact search that did not run to the end.
     *
     * @param search what the search did
     * @param projectName the project searched in
     * @param oldName the former name searched for
     * @return the sentence, without the leading marker
     */
    static String exactSearchWarning(ExactSearch search, String projectName, String oldName)
    {
        switch (search.status)
        {
            case ExactSearch.NO_MODULE_INDEX:
                return "Exact-text search was not run: EDT has no main text search index for project '" //$NON-NLS-1$
                    + projectName + "'. Places of `" + oldName + "` in modules, DCS and dynamic lists may be " //$NON-NLS-1$ //$NON-NLS-2$
                    + "missing from the list."; //$NON-NLS-1$
            case ExactSearch.PROJECT_LOADING:
                return "Exact-text search was not run: EDT is still loading the project (its external property " //$NON-NLS-1$
                    + "manager is not active yet). Run the preview again in a minute; places of `" + oldName //$NON-NLS-1$
                    + "` may be missing from the list."; //$NON-NLS-1$
            case ExactSearch.PARTIAL:
                return "Exact-text search ran only partly: " + search.detail + ". Places of `" + oldName //$NON-NLS-1$ //$NON-NLS-2$
                    + "` may be missing from the list."; //$NON-NLS-1$
            default:
                return "Exact-text search was not performed (" + search.detail + "). Places of `" + oldName //$NON-NLS-1$ //$NON-NLS-2$
                    + "` may be missing from the list."; //$NON-NLS-1$
        }
    }

    /**
     * Performs the rename: applies disableIndices first, by the numbering the preview showed (see
     * {@link #numberChanges}), then runs each refactoring.
     */
    private String performRename(String objectFqn, String newName, Collection<IRefactoring> refactorings,
        Set<Integer> disableIndices)
    {
        // Capture what the refactoring could not resolve before applying it: after a partial apply
        // the status would not say any more which references stayed behind.
        List<String> unresolved = collectUnresolvedReferences(refactorings);

        // Apply disableIndices BEFORE perform() - the numbering the preview showed, so a number
        // switches off the change whose places carried it.
        if (!disableIndices.isEmpty())
        {
            List<NumberedChange> numbered = numberChanges(refactorings);
            for (NumberedChange entry : numbered)
            {
                if (entry.leaf != null && disableIndices.contains(entry.index))
                {
                    entry.leaf.setEnabled(false);
                }
            }
            Set<INativeChangeRefactoringItem> judged =
                Collections.newSetFromMap(new IdentityHashMap<>());
            for (NumberedChange entry : numbered)
            {
                if (entry.item instanceof INativeChangeRefactoringItem nativeItem && judged.add(nativeItem))
                {
                    // If all leaf changes under this native item are now disabled AND the item is
                    // optional: uncheck it so EDT skips the whole subtree.
                    if (nativeItem.isOptional() && isCompletelyDisabled(entry.nativeRoot))
                    {
                        nativeItem.setChecked(false);
                    }
                }
            }
        }

        List<String> performed = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (IRefactoring refactoring : refactorings)
        {
            try
            {
                refactoring.perform();
                performed.add(refactoring.getTitle());
            }
            catch (Exception e)
            {
                Activator.logError("Could not apply rename refactoring: " + refactoring.getTitle(), e); //$NON-NLS-1$
                errors.add(refactoring.getTitle() + ": " + e.getMessage()); //$NON-NLS-1$
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("---\n"); //$NON-NLS-1$
        sb.append("action: executed\n"); //$NON-NLS-1$
        sb.append("objectFqn: ").append(objectFqn).append('\n');
        sb.append("newName: ").append(newName).append('\n');
        sb.append("disabledCount: ").append(disableIndices.size()).append('\n');
        sb.append("performedCount: ").append(performed.size()).append('\n');
        sb.append("errors: ").append(errors.size()).append('\n');
        sb.append("unresolvedReferences: ").append(unresolved.size()).append('\n');
        sb.append("---\n"); //$NON-NLS-1$

        sb.append("# Rename Done: `").append(objectFqn).append("` → `").append(newName) //$NON-NLS-1$ //$NON-NLS-2$
            .append("`\n\n"); //$NON-NLS-1$

        if (!performed.isEmpty())
        {
            sb.append("## Applied\n\n"); //$NON-NLS-1$
            for (String title : performed)
            {
                sb.append("- ").append(MarkdownContainment.data(title)).append('\n'); //$NON-NLS-1$
            }
            sb.append('\n');
        }
        if (!errors.isEmpty())
        {
            sb.append("## Failures\n\n"); //$NON-NLS-1$
            for (String error : errors)
            {
                sb.append("- ").append(MarkdownContainment.data(error)).append('\n'); //$NON-NLS-1$
            }
            sb.append('\n');
        }
        if (!unresolved.isEmpty())
        {
            sb.append("## Unresolved References\n\n"); //$NON-NLS-1$
            for (String reference : unresolved)
            {
                sb.append("- ").append(reference).append('\n'); //$NON-NLS-1$
            }
            sb.append('\n');
        }
        if (!disableIndices.isEmpty())
        {
            sb.append('_').append(disableIndices.size()).append(" change point(s) were left out on request._\n"); //$NON-NLS-1$
        }
        return sb.toString();
    }

    /**
     * Numbers the changes the write may switch off, in the order the write walks them: each
     * refactoring's items in order; a native item's change tree depth-first, one number per
     * non-composite leaf and none for an empty composite; a regular item one number it cannot skip.
     * The preview and the apply both read this list, so their numbers cannot drift apart.
     *
     * @param refactorings the refactorings the service built
     * @return every numbered change in order
     */
    static List<NumberedChange> numberChanges(Collection<IRefactoring> refactorings)
    {
        List<NumberedChange> out = new ArrayList<>();
        int[] counter = {0};
        for (IRefactoring refactoring : refactorings)
        {
            Collection<IRefactoringItem> items = refactoring.getItems();
            if (items == null)
            {
                continue;
            }
            for (IRefactoringItem item : items)
            {
                if (item instanceof INativeChangeRefactoringItem nativeItem)
                {
                    Change nativeChange = nativeItem.getNativeChange();
                    if (nativeChange != null)
                    {
                        numberLeaves(nativeChange, nativeChange, nativeItem, null, null, counter, out);
                    }
                }
                else
                {
                    out.add(new NumberedChange(counter[0]++, null, null, item, null, null));
                }
            }
        }
        return out;
    }

    /**
     * Walks one native change tree. A composite with a children array recurses and takes no number;
     * anything else is a leaf and takes the next number. A BmObjectTextContentCompositeChange also
     * names the project and object its children edit.
     */
    private static void numberLeaves(Change change, Change root, IRefactoringItem item, String contextFqn,
        String contextProject, int[] counter, List<NumberedChange> out)
    {
        if (change instanceof BmObjectTextContentCompositeChange<?> bmComposite)
        {
            contextProject = bmComposite.getProjectName();
            Object modifiedElement = bmComposite.getModifiedElement();
            if (modifiedElement instanceof IBmObject bmObj)
            {
                contextFqn = safeTopFqn(bmObj);
            }
        }
        if (change instanceof CompositeChange composite)
        {
            Change[] children = composite.getChildren();
            if (children != null)
            {
                for (Change child : children)
                {
                    numberLeaves(child, root, item, contextFqn, contextProject, counter, out);
                }
                return;
            }
        }
        out.add(new NumberedChange(counter[0]++, change, root, item, contextFqn, contextProject));
    }

    /**
     * Reports whether every leaf under a Change is disabled (or the composite is empty).
     */
    private boolean isCompletelyDisabled(Change change)
    {
        if (change instanceof CompositeChange composite)
        {
            Change[] children = composite.getChildren();
            if (children == null || children.length == 0)
            {
                return true;
            }
            for (Change child : children)
            {
                if (!isCompletelyDisabled(child))
                {
                    return false;
                }
            }
            return true;
        }
        return !change.isEnabled();
    }

    /**
     * Bounded whole-word regex scan of BSL modules in the renamed project AND any open extension
     * projects. Runs OFF the UI thread.
     */
    private String buildLeftoverScan(IProject project, String oldName)
    {
        final int cap = 100;
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        Pattern wholeWord = Pattern.compile(
            "(?<![\\p{L}\\p{Nd}_])" + Pattern.quote(oldName) + "(?![\\p{L}\\p{Nd}_])", //$NON-NLS-1$ //$NON-NLS-2$
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

        List<String> hits = new ArrayList<>();
        boolean[] flags = new boolean[2]; // [0]=cap reached, [1]=timeout
        List<String> scannedExtras = new ArrayList<>();

        try
        {
            List<IProject> projects = new ArrayList<>();
            projects.add(project);
            try
            {
                for (IProject p : ResourcesPlugin.getWorkspace().getRoot().getProjects())
                {
                    if (!p.equals(project) && p.isOpen() && BmDcsHelper.isExtensionProject(p))
                    {
                        projects.add(p);
                    }
                }
            }
            catch (Exception e)
            {
                Activator.logWarning("rename leftover scan: workspace listing failed: " + e.getMessage()); //$NON-NLS-1$
            }

            for (IProject p : projects)
            {
                if (hits.size() >= cap || System.nanoTime() > deadline)
                {
                    break;
                }
                IResource src = p.findMember("src"); //$NON-NLS-1$
                if (src != null)
                {
                    boolean isInput = p.equals(project);
                    scanBslForWord(src, wholeWord, hits, cap, deadline, flags, isInput ? "" : p.getName()); //$NON-NLS-1$
                    if (!isInput)
                    {
                        scannedExtras.add(p.getName());
                    }
                }
            }
        }
        catch (Exception e)
        {
            Activator.logWarning("rename leftover scan aborted: " + e.getMessage()); //$NON-NLS-1$
            return "\n\n> Leftover-mention scan did not complete: " + e.getMessage() + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
        }

        StringBuilder sb = new StringBuilder();
        sb.append("\n\n## Surviving plain-text uses of `").append(oldName).append("`\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (!scannedExtras.isEmpty())
        {
            sb.append("_Additionally swept ").append(scannedExtras.size()).append(" extension project(s): ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(String.join(", ", scannedExtras)).append("._\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        if (hits.isEmpty())
        {
            sb.append("_Nothing left in BSL modules; the semantic refactoring caught every reference._\n"); //$NON-NLS-1$
            return sb.toString();
        }

        sb.append("Typed references were rewritten, yet these **plain-text** whole-word occurrences of the " //$NON-NLS-1$
            + "former name are still present (in string literals like query text or " //$NON-NLS-1$
            + "`НайтиПоНаименованию(\"...\")`, " //$NON-NLS-1$
            + "and comments). Check whichever ones pointed at the renamed object; a few may be chance " //$NON-NLS-1$
            + "matches.\n\n"); //$NON-NLS-1$
        sb.append("| File | Line | Snippet |\n"); //$NON-NLS-1$
        sb.append("|------|------|------|\n"); //$NON-NLS-1$
        for (String hit : hits)
        {
            sb.append(hit).append('\n');
        }
        if (flags[0])
        {
            sb.append("\n_Limited to ").append(cap) //$NON-NLS-1$
                .append(" matches; run search_in_code (wholeWord=true) to get them all._\n"); //$NON-NLS-1$
        }
        if (flags[1])
        {
            sb.append("\n_The scan ran out of time; this list may be incomplete._\n"); //$NON-NLS-1$
        }
        return sb.toString();
    }

    /**
     * Recursive scan of a workspace resource for whole-word matches of the old name in .bsl files.
     * bounded by cap and deadline at every recursion and every line.
     */
    private void scanBslForWord(IResource res, Pattern wholeWord, List<String> hits, int cap, long deadline,
        boolean[] flags, String projectLabel)
    {
        if (hits.size() >= cap)
        {
            flags[0] = true;
            return;
        }
        if (System.nanoTime() > deadline)
        {
            flags[1] = true;
            return;
        }
        if (res instanceof IContainer container)
        {
            IResource[] members;
            try
            {
                members = container.members();
            }
            catch (Exception e)
            {
                return;
            }
            if (members == null)
            {
                return;
            }
            for (IResource member : members)
            {
                if (hits.size() >= cap || System.nanoTime() > deadline)
                {
                    break;
                }
                scanBslForWord(member, wholeWord, hits, cap, deadline, flags, projectLabel);
            }
        }
        else if (res instanceof IFile file)
        {
            if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".bsl")) //$NON-NLS-1$
            {
                return;
            }
            List<String> lines;
            try
            {
                lines = BslModuleAccess.readFileLines(file);
            }
            catch (Exception e)
            {
                return;
            }
            String rel = file.getProjectRelativePath().toString();
            String displayPath = projectLabel.isEmpty() ? rel : projectLabel + "/" + rel; //$NON-NLS-1$
            for (int i = 0; i < lines.size(); i++)
            {
                if (hits.size() >= cap)
                {
                    flags[0] = true;
                    return;
                }
                if (System.nanoTime() > deadline)
                {
                    flags[1] = true;
                    return;
                }
                String line = lines.get(i);
                if (wholeWord.matcher(line).find())
                {
                    String snippet = line.trim();
                    if (snippet.length() > 120)
                    {
                        snippet = snippet.substring(0, 120) + "..."; //$NON-NLS-1$
                    }
                    hits.add("| " + escapeMarkdownCell(displayPath) + " | " + (i + 1) + " | " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + escapeMarkdownCell(snippet) + " |"); //$NON-NLS-1$
                }
            }
        }
    }

    // -- Cascade refactoring mechanism (reflective cross-bundle access) --

    /** What pipeline A - EDT's exact-match text search - did and found. */
    static final class ExactSearch
    {
        /** The search ran over every search string. */
        static final String SEARCHED = "searched"; //$NON-NLS-1$

        /** Some search strings failed; the matches are the ones the others found. */
        static final String PARTIAL = "partial"; //$NON-NLS-1$

        /** EDT has no main text search index for the project, so nothing was searched. */
        static final String NO_MODULE_INDEX = "noModuleIndex"; //$NON-NLS-1$

        /** EDT is still loading the project; nothing was searched. */
        static final String PROJECT_LOADING = "projectLoading"; //$NON-NLS-1$

        /** The search could not be built or every search string failed. */
        static final String NOT_PERFORMED = "notPerformed"; //$NON-NLS-1$

        String status = NOT_PERFORMED;

        /** Why the search fell short, for the statuses that have a reason. */
        String detail;

        /** Every match found, keyed by its match key. */
        final Map<String, ExactMatchInfo> matches = new LinkedHashMap<>();
    }

    /**
     * Pipeline A: EDT's exact-match text search for the former name over modules, DCS and dynamic
     * list queries, driven the way EDT's own rename drives it. Never throws: whatever kept the search
     * from running is reported in the status, because a search that did not run must not read as
     * "nothing found".
     * <p>
     * The rename processor is asked for the BSL rename, never the wrapping BslRenameRefactoring:
     * the wrapper's createChange runs this very search a second time and folds every match into a
     * change of its own, so the places the rename does not rewrite could not be told from the ones
     * it does. The processor's own Change is not built either - the write is the refactoring
     * service's tree, and coverage is decided against that tree, so the processor is read only for
     * the former name and the context element the search needs.
     * </p>
     *
     * @param project the project to search in
     * @param targetObject the object being renamed
     * @return what the search did and found
     */
    private ExactSearch runExactSearch(IProject project, MdObject targetObject)
    {
        ExactSearch search = new ExactSearch();
        try
        {
            Bundle core = Platform.getBundle(SEARCH_CORE);
            if (core == null || core.getState() == Bundle.UNINSTALLED)
            {
                search.detail = "EDT search bundle " + SEARCH_CORE + " is unavailable"; //$NON-NLS-1$
                return search;
            }
            Object bslInjector = getBslInjector();
            Object renameProvider = getInstance(bslInjector,
                getClassOrThrow("com._1c.g5.v8.dt.bsl.bm.ui.refactoring.BslBmRenameRefactoringProvider")); //$NON-NLS-1$
            Object renameContext = createRenameElementContext(targetObject);
            Class<?> renameContextIface =
                getClassOrThrow("org.eclipse.xtext.ui.refactoring.ui.IRenameElementContext"); //$NON-NLS-1$
            Object processor = renameProvider.getClass()
                .getMethod("getRenameProcessor", renameContextIface) //$NON-NLS-1$
                .invoke(renameProvider, renameContext);
            if (processor == null)
            {
                search.detail = "EDT built no rename processor for the object"; //$NON-NLS-1$
                Activator.logWarning("rename_metadata_object: exact-match pipeline returned no rename processor"); //$NON-NLS-1$
                return search;
            }
            String oldName = (String)invokeMethod(processor, "getOriginalName", new Class<?>[0]); //$NON-NLS-1$
            EObject contextElement = (EObject)invokeMethod(processor, "getContextElement", new Class<?>[0]); //$NON-NLS-1$
            if (oldName == null || contextElement == null)
            {
                search.detail = "the rename processor carries no original name or context element"; //$NON-NLS-1$
                Activator.logWarning("rename_metadata_object: exact-match pipeline is missing base state: " //$NON-NLS-1$
                    + "originalName=" + (oldName != null) //$NON-NLS-1$
                    + ", contextPresent=" + (contextElement != null)); //$NON-NLS-1$
                return search;
            }

            Class<?> supplierClass =
                getClassOrThrow("com._1c.g5.v8.dt.bsl.bm.ui.refactoring.BslTextSearchRefactoringSupplier"); //$NON-NLS-1$
            Object supplier = getInstance(bslInjector, supplierClass);
            Object searchInjector = getSearchCoreInjector();
            if (searchInjector == null)
            {
                search.detail = "the EDT search injector is unavailable"; //$NON-NLS-1$
                return search;
            }
            Object factory = getInstance(searchInjector,
                getClassOrThrow("com._1c.g5.v8.dt.search.core.refactoring.TextSearchRefactoringParticipantFactory")); //$NON-NLS-1$
            Class<?> supplierInterface =
                getClassOrThrow("com._1c.g5.v8.dt.search.core.refactoring.ITextSearchRefactoringSupplier"); //$NON-NLS-1$
            Object participant = factory.getClass()
                .getMethod("create", String.class, EObject.class, supplierInterface) //$NON-NLS-1$
                .invoke(factory, oldName, contextElement, supplier);

            Class<?> indexProviderClass =
                getClassOrThrow("com._1c.g5.v8.dt.search.core.text.ITextSearchIndexProvider"); //$NON-NLS-1$
            Class<?> externalPropMgrRegistryClass =
                getClassOrThrow("com._1c.g5.v8.dt.md.IExternalPropertyManagerRegistry"); //$NON-NLS-1$
            Class<?> hostResMgrClass =
                getClassOrThrow("com._1c.g5.v8.dt.core.platform.management.IDtHostResourceManager"); //$NON-NLS-1$
            Object indexProvider = getInstance(searchInjector, indexProviderClass);
            Object externalPropMgrRegistry = getInstance(searchInjector, externalPropMgrRegistryClass);
            Object hostResourceManager = getInstance(searchInjector, hostResMgrClass);

            // No main text index, nothing to search in. Said plainly instead of a search that
            // would answer "nothing found".
            if (Boolean.FALSE.equals(mainIndexExists(core, indexProviderClass, indexProvider, project)))
            {
                search.status = ExactSearch.NO_MODULE_INDEX;
                return search;
            }

            Collection<?> searchStrings = (Collection<?>)supplier.getClass()
                .getMethod("getSearchStrings", EObject.class, String.class) //$NON-NLS-1$
                .invoke(supplier, contextElement, oldName);

            Class<?> resultCollectorClass =
                getClassOrThrow("com._1c.g5.v8.dt.search.core.refactoring.TextSearchRefactoringResultCollector"); //$NON-NLS-1$
            Object collector = resultCollectorClass.getConstructor(String.class).newInstance(oldName);

            Class<?> scopeSettingsClass = getClassOrThrow("com._1c.g5.v8.dt.search.core.TextSearchScopeSettings"); //$NON-NLS-1$
            Object searchScopeSettings = scopeSettingsClass.getConstructor().newInstance();
            Class<?> searchInClass = getClassOrThrow("com._1c.g5.v8.dt.search.core.SearchIn"); //$NON-NLS-1$
            Object modules = getEnumConstant("com._1c.g5.v8.dt.search.core.SearchIn", "MODULES"); //$NON-NLS-1$ //$NON-NLS-2$
            Object dcs = getEnumConstant("com._1c.g5.v8.dt.search.core.SearchIn", "DCS"); //$NON-NLS-1$ //$NON-NLS-2$
            Object dynamicListQuery =
                getEnumConstant("com._1c.g5.v8.dt.search.core.SearchIn", "DYNAMIC_LIST_QUERY"); //$NON-NLS-1$ //$NON-NLS-2$
            scopeSettingsClass.getMethod("addSearchIn", searchInClass.arrayType()) //$NON-NLS-1$
                .invoke(searchScopeSettings, arrayOf(searchInClass, modules, dcs, dynamicListQuery));
            // The projects EDT's own rename would search: the project and its dependent extensions.
            Object projects = participant.getClass().getMethod("getProjects", IProject.class) //$NON-NLS-1$
                .invoke(participant, project);
            scopeSettingsClass.getMethod("addProjects", Collection.class).invoke(searchScopeSettings, projects); //$NON-NLS-1$

            Class<?> searcherClass = core.loadClass(SEARCH_CORE + ".TextSearcher"); //$NON-NLS-1$
            Class<?> collectorInterface = getClassOrThrow("com._1c.g5.v8.dt.search.core.ISearchResultCollector"); //$NON-NLS-1$
            // The descriptor differs by release: 12.3 takes a boolean after the search string, 13 does
            // not, 14 drops the boolean and appends the derived-data provider.
            Constructor<?> searcherCtor = TextSearcherCompatibility.select(searcherClass,
                new Class<?>[] {scopeSettingsClass, collectorInterface, IBmModelManager.class, indexProviderClass,
                    externalPropMgrRegistryClass, hostResMgrClass},
                () -> core.loadClass(DERIVED_PROVIDER));
            Method searchMethod = searcherClass.getMethod("search", IProgressMonitor.class); //$NON-NLS-1$
            IBmModelManager modelManager = Activator.getDefault().getBmModelManager();
            Object derivedProvider =
                searcherCtor.getParameterCount() == 8 && searcherCtor.getParameterTypes()[1] != boolean.class
                    ? getInstance(searchInjector, searcherCtor.getParameterTypes()[7]) : null;

            int attempted = 0;
            int failed = 0;
            Throwable firstFailure = null;
            for (Object searchStringObj : searchStrings)
            {
                attempted++;
                String searchString = (String)searchStringObj;
                try
                {
                    Object[] standard = {searchString, searchScopeSettings, collector, modelManager, indexProvider,
                        externalPropMgrRegistry, hostResourceManager};
                    Object searcher =
                        searcherCtor.newInstance(TextSearcherCompatibility.arguments(searcherCtor, standard,
                            () -> derivedProvider));
                    searchMethod.invoke(searcher, new NullProgressMonitor());
                }
                catch (ReflectiveOperationException | RuntimeException | LinkageError ex)
                {
                    failed++;
                    Throwable cause = EdtMetadataSearch.root(ex);
                    if (firstFailure == null)
                    {
                        firstFailure = cause;
                    }
                    Activator.logWarning("rename_metadata_object: exact search failed for one search string: " //$NON-NLS-1$
                        + TextSuggest.safeMessage(cause));
                }
            }
            if (firstFailure != null)
            {
                if (failed == attempted)
                {
                    // Nothing was searched: the failure stands for the whole search.
                    reportSearchFailure(search, firstFailure);
                    return search;
                }
                search.status = ExactSearch.PARTIAL;
                search.detail = failed + " of " + attempted + " search strings failed (" //$NON-NLS-1$ //$NON-NLS-2$
                    + TextSuggest.safeMessage(firstFailure) + ")"; //$NON-NLS-1$
            }
            else
            {
                search.status = ExactSearch.SEARCHED;
            }

            Class<?> simpleCollectorClass = getClassOrThrow("com._1c.g5.v8.dt.search.core.SimpleSearchResultCollector"); //$NON-NLS-1$
            // Every match of the collector, not only the ones overlapping a change: the ones no
            // change rewrites are what the preview must still show.
            Object matches = simpleCollectorClass.getMethod("getMatches").invoke(collector); //$NON-NLS-1$
            search.matches.putAll(toExactMatchMap(matches));
        }
        catch (Exception | LinkageError ex)
        {
            reportSearchFailure(search, EdtMetadataSearch.root(ex));
        }
        return search;
    }

    /**
     * Records why the search did not run: EDT still loading the project is its own status, anything
     * else is "not performed" with the reason.
     */
    private static void reportSearchFailure(ExactSearch search, Throwable cause)
    {
        if (EdtMetadataSearch.isProjectLoading(cause))
        {
            search.status = ExactSearch.PROJECT_LOADING;
            Activator.logWarning("rename_metadata_object: exact search deferred, EDT is loading the project"); //$NON-NLS-1$
            return;
        }
        search.status = ExactSearch.NOT_PERFORMED;
        search.detail = cause.getClass().getSimpleName() + ": " + TextSuggest.safeMessage(cause); //$NON-NLS-1$
        Activator.logError("rename_metadata_object: exact search was not performed", cause); //$NON-NLS-1$
    }

    /**
     * Whether EDT's main text search index exists for the project: {@code false} when there is none,
     * {@code true} when the index says it exists, {@code null} when it cannot be told - then the
     * search runs anyway and its own outcome is reported.
     */
    private static Boolean mainIndexExists(Bundle core, Class<?> indexProviderClass, Object indexProvider,
        IProject project)
    {
        try
        {
            Object index = indexProviderClass.getMethod("get", IProject.class).invoke(indexProvider, project); //$NON-NLS-1$
            if (index == null)
            {
                return Boolean.FALSE;
            }
            Class<?> base = core.loadClass("com._1c.g5.v8.dt.internal.search.core.text.BaseTextSearchIndex"); //$NON-NLS-1$
            if (!base.isInstance(index))
            {
                return null;
            }
            Method check = base.getDeclaredMethod("isMainIndexExists"); //$NON-NLS-1$
            check.setAccessible(true);
            return (Boolean)check.invoke(index);
        }
        catch (ReflectiveOperationException | RuntimeException ex)
        {
            // The index state is a courtesy, not a gate: an index that cannot be asked (a release
            // without BaseTextSearchIndex, an index being rebuilt) is searched anyway, and the
            // search then reports its own outcome.
            return null;
        }
    }

    /**
     * An injector's {@code getInstance(Class)}, the way EDT's own code asks its services. The runtime
     * class is Guice's package-private InjectorImpl, whose public method is not accessible from here
     * until it is opened, so the method is opened rather than looked up on the public Injector type.
     */
    private static Object getInstance(Object injector, Class<?> type) throws Exception
    {
        Method getInstance = injector.getClass().getMethod("getInstance", Class.class); //$NON-NLS-1$
        if (!getInstance.canAccess(injector))
        {
            getInstance.setAccessible(true);
        }
        return getInstance.invoke(injector, type);
    }

    /**
     * Walks the matches collection (mixed TextSearchFileMatch / TextSearchModelMatch) into a keyed map.
     */
    private Map<String, ExactMatchInfo> toExactMatchMap(Object matches)
    {
        Map<String, ExactMatchInfo> result = new LinkedHashMap<>();
        if (!(matches instanceof Collection<?>))
        {
            return result;
        }
        for (Object match : (Collection<?>)matches)
        {
            if (isInstanceOf(match, "com._1c.g5.v8.dt.search.core.text.TextSearchFileMatch")) //$NON-NLS-1$
            {
                ExactMatchInfo info = createFileExactMatchInfo(match);
                if (info != null)
                {
                    IFile file = (IFile)invokeNoArg(match, "getFile"); //$NON-NLS-1$
                    int fileOffset = intValue(invokeNoArg(match, "getFileOffset")); //$NON-NLS-1$
                    int textLength = intValue(invokeNoArg(match, "getTextLength")); //$NON-NLS-1$
                    if (file != null)
                    {
                        String key = getFileMatchKey(file, fileOffset, textLength);
                        info.key = key;
                        result.put(key, info);
                    }
                }
            }
            else if (isInstanceOf(match, "com._1c.g5.v8.dt.search.core.text.TextSearchModelMatch")) //$NON-NLS-1$
            {
                ExactMatchInfo info = createModelExactMatchInfo(match);
                if (info != null)
                {
                    long objectId = longValue(invokeNoArg(match, "getObjectId")); //$NON-NLS-1$
                    EStructuralFeature feature = (EStructuralFeature)invokeNoArg(match, "getFeature"); //$NON-NLS-1$
                    int textOffset = intValue(invokeNoArg(match, "getTextOffset")); //$NON-NLS-1$
                    int textLength = intValue(invokeNoArg(match, "getTextLength")); //$NON-NLS-1$
                    String key = getModelMatchKey(objectId, feature, textOffset, textLength);
                    info.key = key;
                        result.put(key, info);
                }
            }
        }
        return result;
    }

    /**
     * Builds an ExactMatchInfo from a TextSearchFileMatch. Returns null on any failure.
     */
    private ExactMatchInfo createFileExactMatchInfo(Object match)
    {
        try
        {
            IFile file = (IFile)invokeNoArg(match, "getFile"); //$NON-NLS-1$
            if (file == null)
            {
                return null;
            }
            long lineNumber = longValue(invokeNoArg(match, "getLineNumber")); //$NON-NLS-1$
            String fqn = getBslFqn(file);
            String project = file.getProject().getName();
            String content = BslModuleAccess.readFileText(file);
            int fileOffset = intValue(invokeNoArg(match, "getFileOffset")); //$NON-NLS-1$
            int columnNumber = computeColumnNumber(content, fileOffset);
            String codeContext = extractContext(content, (int)lineNumber);
            String methodName = null;
            Module module = BslModuleAccess.loadModule(file.getProject(),
                BslModuleAccess.extractModulePath(file.getFullPath().toString()));
            if (module != null)
            {
                methodName = findContainingMethodAst(module, (int)lineNumber);
            }
            if (methodName == null)
            {
                methodName = findContainingMethodText(content, (int)lineNumber);
            }
            return new ExactMatchInfo(file.getFullPath().toString(), fileOffset, (int)lineNumber, columnNumber,
                codeContext, methodName, fqn, project, file.getProjectRelativePath().toString());
        }
        catch (Exception e)
        {
            return null;
        }
    }

    /**
     * Builds an ExactMatchInfo from a TextSearchModelMatch. Returns null on any failure.
     */
    private ExactMatchInfo createModelExactMatchInfo(Object match)
    {
        try
        {
            Object optional = invokeNoArg(match, "resolveMatchObject"); //$NON-NLS-1$
            Object presentObj = invokeNoArg(optional, "isPresent"); //$NON-NLS-1$
            boolean present = Boolean.TRUE.equals(presentObj);
            if (!present)
            {
                return null;
            }
            Object resolved = invokeNoArg(optional, "get"); //$NON-NLS-1$
            if (!(resolved instanceof EObject))
            {
                return null;
            }
            EStructuralFeature feature = (EStructuralFeature)invokeNoArg(match, "getFeature"); //$NON-NLS-1$
            String content = getFeatureText((EObject)resolved, feature);
            if (content == null)
            {
                return null;
            }
            int textOffset = intValue(invokeNoArg(match, "getTextOffset")); //$NON-NLS-1$
            int lineNumber = computeLineNumber(content, textOffset);
            int columnNumber = computeColumnNumber(content, textOffset);
            String project = null;
            String fqn = null;
            if (resolved instanceof IBmObject bmObject)
            {
                project = bmObject.bmGetEngine().getId();
                IBmObject top = bmObject.bmGetTopObject();
                if (top != null)
                {
                    fqn = safeTopFqn(top);
                }
            }
            String owner = objectFqn((EObject)resolved);
            String where = feature != null ? owner + "." + feature.getName() : owner; //$NON-NLS-1$
            return new ExactMatchInfo(null, textOffset, lineNumber, columnNumber, extractContext(content, lineNumber),
                null, fqn, project, where);
        }
        catch (Exception e)
        {
            return null;
        }
    }

    /**
     * Match-key builders. The exact-match map uses these as keys; {@link #findExactMatchInfos} reproduces
     * them to look up infos that overlap a Change.
     */
    private static String getFileMatchKey(IFile file, int offset, int length)
    {
        return file.getFullPath().toString() + "[" + offset + "," + length + "]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static String getModelMatchKey(long objectId, EStructuralFeature feature, int offset, int length)
    {
        return "(" + objectId + "," + feature.getFeatureID() + ")[" + offset + "," + length + "]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    }

    /**
     * The places of one numbered leaf, all carrying the leaf's number: the exact matches that fall
     * inside its edits (taken from the search once, never twice), then the edits the matches did not
     * cover, read from the content the change rewrites - a BM object's feature or a source file.
     * A leaf whose places cannot be read at all is one row without a location.
     */
    private List<ChangePoint> placesOf(NumberedChange entry, Map<String, ExactMatchInfo> exactMatches,
        Set<String> consumed)
    {
        Change leaf = entry.leaf;
        boolean enabled = leaf.isEnabled();
        List<ExactMatchInfo> exact = findExactMatchInfos(leaf, exactMatches);
        exact.removeIf(info -> consumed.contains(info.key));
        for (ExactMatchInfo info : exact)
        {
            consumed.add(info.key);
        }
        logPreviewMapping(leaf, entry.contextFqn, entry.contextProject, exact.size());

        String fqn = entry.contextFqn;
        String project = entry.contextProject;
        String content = null;
        TextEdit edit = null;
        Module module = null;
        try
        {
            if (leaf instanceof BmObjectTextContentChange<?> bmChange)
            {
                project = projectNameOf(bmChange);
                Object modifiedElement = bmChange.getModifiedElement();
                if (modifiedElement instanceof IBmObject ibm)
                {
                    fqn = safeTopFqn(ibm);
                }
                if (modifiedElement instanceof Module ownerModule)
                {
                    module = ownerModule;
                }
                content = bmChange.getCurrentContent(new NullProgressMonitor());
                edit = bmChange.getEdit();
            }
            else
            {
                IFile file = getIFile(leaf);
                if (file != null)
                {
                    project = file.getProject().getName();
                    String resolvedFqn = getBslFqn(file);
                    if (resolvedFqn != null && !resolvedFqn.isEmpty())
                    {
                        fqn = resolvedFqn;
                    }
                    content = BslModuleAccess.readFileText(file);
                    module = BslModuleAccess.loadModule(file.getProject(),
                        BslModuleAccess.extractModulePath(file.getFullPath().toString()));
                }
                edit = getChangeEdit(leaf);
            }
        }
        catch (Exception e)
        {
            Activator.logError("Could not read the location of change " + entry.index, e); //$NON-NLS-1$
            content = null;
            edit = null;
        }

        List<ChangePoint> places = new ArrayList<>();
        for (ExactMatchInfo exactMatch : exact)
        {
            String exactFqn = exactMatch.fqn != null ? exactMatch.fqn : fqn;
            String exactProject = exactMatch.project != null ? exactMatch.project : project;
            places.add(new ChangePoint(entry.index, "bslRef", exactFqn, exactProject, leaf.getName(), //$NON-NLS-1$
                entry.optional, enabled, exactMatch.lineNumber, exactMatch.columnNumber,
                exactMatch.codeContext, exactMatch.methodName));
        }
        if (content != null && !content.isEmpty() && edit != null)
        {
            for (TextEdit leafEdit : getLeafEdits(edit))
            {
                if (covered(leafEdit, exact))
                {
                    continue;
                }
                int matchedLineNumber = computeLineNumber(content, leafEdit.getOffset());
                int matchedColumnNumber = computeColumnNumber(content, leafEdit.getOffset());
                String matchedMethodName = null;
                if (module != null)
                {
                    matchedMethodName = findContainingMethodAst(module, matchedLineNumber);
                }
                if (matchedMethodName == null)
                {
                    matchedMethodName = findContainingMethodText(content, matchedLineNumber);
                }
                places.add(new ChangePoint(entry.index, "bslRef", fqn, project, leaf.getName(), //$NON-NLS-1$
                    entry.optional, enabled, matchedLineNumber, matchedColumnNumber,
                    extractContext(content, matchedLineNumber), matchedMethodName));
            }
        }
        if (places.isEmpty())
        {
            places.add(new ChangePoint(entry.index, "bslRef", fqn, project, leaf.getName(), entry.optional, //$NON-NLS-1$
                enabled, -1, -1, null, null));
        }
        return places;
    }

    /** Whether one of the exact matches lies inside the edit, so the edit adds no place of its own. */
    private static boolean covered(TextEdit edit, List<ExactMatchInfo> exact)
    {
        for (ExactMatchInfo info : exact)
        {
            if (containsOffset(edit, info.matchOffset))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The project a BM object change names, or {@code null} when its object is no BM object: the
     * change casts to IBmObject, and a change that is not one still has places worth reading.
     */
    private static String projectNameOf(BmObjectTextContentChange<?> bmChange)
    {
        try
        {
            return bmChange.getProjectName();
        }
        catch (RuntimeException notABmObject)
        {
            // Not a BM object: the project stays unnamed and the places are still read.
            return null;
        }
    }


    /**
     * The exact-match infos that overlap this change, each once: first by the model key of its BM
     * edits, then file matches inside the same object's edits, then file matches inside a source
     * file's edits. Keyed by the match key, so one match never appears twice.
     */
    private List<ExactMatchInfo> findExactMatchInfos(Change change, Map<String, ExactMatchInfo> exactMatches)
    {
        LinkedHashMap<String, ExactMatchInfo> map = new LinkedHashMap<>();
        if (exactMatches == null || exactMatches.isEmpty())
        {
            return new ArrayList<>();
        }

        if (change instanceof BmObjectTextContentChange<?> bmChange)
        {
            Object modifiedElement = bmChange.getModifiedElement();
            if (modifiedElement instanceof IBmObject bmObject)
            {
                EStructuralFeature feature = getBmChangeFeature(bmChange);
                if (feature != null)
                {
                    TextEdit bmEdit = bmChange.getEdit();
                    if (bmEdit != null)
                    {
                        for (TextEdit leafEdit : getLeafEdits(bmEdit))
                        {
                            String key = getModelMatchKey(bmObject.bmGetId(), feature, leafEdit.getOffset(),
                                leafEdit.getLength());
                            ExactMatchInfo info = exactMatches.get(key);
                            if (info != null)
                            {
                                map.put(info.key, info);
                            }
                        }
                    }
                }
                String projectName = bmChange.getProjectName();
                String objectFqn = safeTopFqn(bmObject);
                TextEdit bmEdit = bmChange.getEdit();
                if (bmEdit != null)
                {
                    for (ExactMatchInfo info : exactMatches.values())
                    {
                        if (info == null || info.filePath == null)
                        {
                            continue;
                        }
                        if (projectName != null && !projectName.equals(info.project))
                        {
                            continue;
                        }
                        if (objectFqn != null && !objectFqn.equals(info.fqn))
                        {
                            continue;
                        }
                        for (TextEdit leafEdit : getLeafEdits(bmEdit))
                        {
                            if (containsOffset(leafEdit, info.matchOffset))
                            {
                                map.put(info.key, info);
                                break;
                            }
                        }
                    }
                }
            }
        }

        // Always: file-based lookup.
        IFile file = getIFile(change);
        TextEdit edit = getChangeEdit(change);
        if (file != null && edit != null)
        {
            String filePath = file.getFullPath().toString();
            for (ExactMatchInfo info : exactMatches.values())
            {
                if (info == null || info.filePath == null)
                {
                    continue;
                }
                if (!filePath.equals(info.filePath))
                {
                    continue;
                }
                for (TextEdit leafEdit : getLeafEdits(edit))
                {
                    if (containsOffset(leafEdit, info.matchOffset))
                    {
                        map.put(info.key, info);
                        break;
                    }
                }
            }
        }

        return new ArrayList<>(map.values());
    }

    private static boolean containsOffset(TextEdit edit, int offset)
    {
        if (edit == null || edit.getOffset() < 0)
        {
            return false;
        }
        int start = edit.getOffset();
        int end = edit.getLength() > 0 ? start + edit.getLength() : start + 1;
        return offset >= start && offset < end;
    }

    /**
     * Diagnostic one-liner logged only for custom source-file changes with zero exact matches. Swallows
     * any exception.
     */
    private void logPreviewMapping(Change change, String fqn, String project, int exactMatchesCount)
    {
        try
        {
            if (!isCustomSourceFileChange(change) || exactMatchesCount != 0)
            {
                return;
            }
            TextEdit edit = getChangeEdit(change);
            List<TextEdit> leafEdits = edit != null ? getLeafEdits(edit) : List.of();
            int leafEditsCount = leafEdits.size();
            StringBuilder offsets = new StringBuilder();
            for (int i = 0; i < leafEdits.size(); i++)
            {
                TextEdit le = leafEdits.get(i);
                if (i > 0)
                {
                    offsets.append(';');
                }
                offsets.append(le.getOffset()).append(',').append(le.getLength());
            }
            IFile file = getIFile(change);
            String filePath = file != null ? file.getFullPath().toString() : "null"; //$NON-NLS-1$
            Activator.logInfo("rename_metadata_object: preview mapping for a custom changeType=" //$NON-NLS-1$
                + change.getClass().getSimpleName()
                + ", exactHits=" + exactMatchesCount //$NON-NLS-1$
                + ", leafCount=" + leafEditsCount //$NON-NLS-1$
                + ", editOffsets=" + offsets.toString() //$NON-NLS-1$
                + ", proj=" + project //$NON-NLS-1$
                + ", targetFqn=" + fqn //$NON-NLS-1$
                + ", filePath=" + filePath //$NON-NLS-1$
                + ", changeName=" + change.getName()); //$NON-NLS-1$
        }
        catch (Exception e)
        {
            Activator.logError("Could not log preview mapping diagnostics", e); //$NON-NLS-1$
        }
    }

    // -- Data holders --

    /** One change the write may switch off, with the number the preview and the apply share. */
    static final class NumberedChange
    {
        final int index;

        /** The leaf LTK Change; {@code null} for a regular item. */
        final Change leaf;

        /** The native item's change tree the leaf is in; {@code null} for a regular item. */
        final Change nativeRoot;

        final IRefactoringItem item;

        final boolean optional;

        /** The project and object the nearest enclosing BmObjectTextContentCompositeChange names. */
        final String contextFqn;

        final String contextProject;

        NumberedChange(int index, Change leaf, Change nativeRoot, IRefactoringItem item, String contextFqn,
            String contextProject)
        {
            this.index = index;
            this.leaf = leaf;
            this.nativeRoot = nativeRoot;
            this.item = item;
            this.optional = item.isOptional();
            this.contextFqn = contextFqn;
            this.contextProject = contextProject;
        }
    }

    /** One row in the preview: a place of a numbered change, or a regular item. */
    private static final class ChangePoint
    {
        final int index;
        final String type;
        final String fqn;
        final String project;
        final String description;
        final boolean optional;
        final boolean enabled;
        final int lineNumber;
        final int columnNumber;
        final String codeContext;
        final String methodName;

        ChangePoint(int index, String type, String fqn, String project, String description, boolean optional,
            boolean enabled, int lineNumber, int columnNumber, String codeContext, String methodName)
        {
            this.index = index;
            this.type = type;
            this.fqn = fqn;
            this.project = project;
            this.description = description;
            this.optional = optional;
            this.enabled = enabled;
            this.lineNumber = lineNumber;
            this.columnNumber = columnNumber;
            this.codeContext = codeContext;
            this.methodName = methodName;
        }
    }

    /** Precise location data for one true textual occurrence of the old name. */
    private static final class ExactMatchInfo
    {
        final String filePath;
        final int matchOffset;
        final int lineNumber;
        final int columnNumber;
        final String codeContext;
        final String methodName;
        final String fqn;
        final String project;

        /** Where the text lives, for the reader: a module path, or the object and its feature. */
        final String where;

        /** The match key in the exact-match map; assigned when the info is put into the map. */
        String key;

        ExactMatchInfo(String filePath, int matchOffset, int lineNumber, int columnNumber, String codeContext,
            String methodName, String fqn, String project, String where)
        {
            this.filePath = filePath;
            this.matchOffset = matchOffset;
            this.lineNumber = lineNumber;
            this.columnNumber = columnNumber;
            this.codeContext = codeContext;
            this.methodName = methodName;
            this.fqn = fqn;
            this.project = project;
            this.where = where;
        }
    }

    // -- Helpers --

    private static String escapeMarkdownCell(String s)
    {
        return MarkdownTableHelper.escapeForTable(s);
    }

    /**
     * EDT 2026.1 restricts {@code bmGetFqn()} to top objects - nested ones throw "may be called on top
     * objects only". Tries in order: own FQN, top-object FQN, null.
     */
    private static String safeTopFqn(IBmObject bmObj)
    {
        if (bmObj == null)
        {
            return null;
        }
        try
        {
            return bmObj.bmGetFqn();
        }
        catch (Exception topObjectsOnly)
        {
            try
            {
                IBmObject top = bmObj.bmGetTopObject();
                return top != null ? top.bmGetFqn() : null;
            }
            catch (Exception e)
            {
                return null;
            }
        }
    }

    private static String getBslFqn(IFile file)
    {
        if (file == null)
        {
            return null;
        }
        return fallbackBslFqn(file.getFullPath());
    }

    private static String fallbackBslFqn(IPath path)
    {
        if (path == null || path.segmentCount() < 4 || !"src".equals(path.segment(0))) //$NON-NLS-1$
        {
            return null;
        }
        String topLevelType;
        switch (path.segment(1))
        {
            case "CommonModules": //$NON-NLS-1$
                topLevelType = "CommonModule"; //$NON-NLS-1$
                break;
            case "Catalogs": //$NON-NLS-1$
                topLevelType = "Catalog"; //$NON-NLS-1$
                break;
            case "Documents": //$NON-NLS-1$
                topLevelType = "Document"; //$NON-NLS-1$
                break;
            case "Enums": //$NON-NLS-1$
                topLevelType = "Enum"; //$NON-NLS-1$
                break;
            case "Reports": //$NON-NLS-1$
                topLevelType = "Report"; //$NON-NLS-1$
                break;
            case "DataProcessors": //$NON-NLS-1$
                topLevelType = "DataProcessor"; //$NON-NLS-1$
                break;
            case "CommonForms": //$NON-NLS-1$
                topLevelType = "CommonForm"; //$NON-NLS-1$
                break;
            case "CommonCommands": //$NON-NLS-1$
                topLevelType = "CommonCommand"; //$NON-NLS-1$
                break;
            case "HTTPServices": //$NON-NLS-1$
                topLevelType = "HTTPService"; //$NON-NLS-1$
                break;
            case "WebServices": //$NON-NLS-1$
                topLevelType = "WebService"; //$NON-NLS-1$
                break;
            case "WSReferences": //$NON-NLS-1$
                topLevelType = "WSReference"; //$NON-NLS-1$
                break;
            case "InformationRegisters": //$NON-NLS-1$
                topLevelType = "InformationRegister"; //$NON-NLS-1$
                break;
            case "AccumulationRegisters": //$NON-NLS-1$
                topLevelType = "AccumulationRegister"; //$NON-NLS-1$
                break;
            case "AccountingRegisters": //$NON-NLS-1$
                topLevelType = "AccountingRegister"; //$NON-NLS-1$
                break;
            case "CalculationRegisters": //$NON-NLS-1$
                topLevelType = "CalculationRegister"; //$NON-NLS-1$
                break;
            case "BusinessProcesses": //$NON-NLS-1$
                topLevelType = "BusinessProcess"; //$NON-NLS-1$
                break;
            case "Tasks": //$NON-NLS-1$
                topLevelType = "Task"; //$NON-NLS-1$
                break;
            default:
                return null;
        }
        return topLevelType + "." + path.segment(2); //$NON-NLS-1$
    }

    private static IFile getIFile(Change change)
    {
        Object modifiedElement = invokeNoArg(change, "getModifiedElement"); //$NON-NLS-1$
        IFile file = getIFileFromModifiedElement(modifiedElement);
        if (file != null)
        {
            return file;
        }
        Object affected = invokeNoArg(change, "getAffectedObjects"); //$NON-NLS-1$
        if (affected instanceof Object[] arr && arr.length == 1 && arr[0] instanceof IFile f)
        {
            return f;
        }
        return null;
    }

    private static IFile getIFileFromModifiedElement(Object modifiedElement)
    {
        if (modifiedElement == null)
        {
            return null;
        }
        Object file = invokeNoArg(modifiedElement, "getFile"); //$NON-NLS-1$
        return file instanceof IFile f ? f : null;
    }

    private static TextEdit getChangeEdit(Change change)
    {
        Object edit = invokeNoArg(change, "getEdit"); //$NON-NLS-1$
        return edit instanceof TextEdit textEdit ? textEdit : null;
    }

    private static List<TextEdit> getLeafEdits(TextEdit edit)
    {
        List<TextEdit> result = new ArrayList<>();
        collectLeafEdits(edit, result);
        return result;
    }

    private static void collectLeafEdits(TextEdit edit, List<TextEdit> result)
    {
        if (edit == null)
        {
            return;
        }
        TextEdit[] children = edit.getChildren();
        if (children == null || children.length == 0)
        {
            if (edit.getOffset() >= 0 && edit.getLength() >= 0)
            {
                result.add(edit);
            }
        }
        else
        {
            for (TextEdit child : children)
            {
                collectLeafEdits(child, result);
            }
        }
    }

    private static int computeLineNumber(String content, int offset)
    {
        if (content == null)
        {
            return 1;
        }
        int limit = Math.min(offset, content.length());
        int count = 1;
        for (int i = 0; i < limit; i++)
        {
            if (content.charAt(i) == '\n')
            {
                count++;
            }
        }
        return count;
    }

    private static int computeColumnNumber(String content, int offset)
    {
        if (content == null)
        {
            return 1;
        }
        int norm = Math.max(0, Math.min(offset, content.length()));
        int lastLB = Math.max(content.lastIndexOf('\n', norm - 1), content.lastIndexOf('\r', norm - 1));
        return norm - lastLB;
    }

    private static String extractContext(String content, int lineNumber)
    {
        if (content == null || lineNumber < 1)
        {
            return null;
        }
        String[] lines = content.split("\n", -1); //$NON-NLS-1$
        if (lineNumber > lines.length)
        {
            return null;
        }
        int lineIdx = lineNumber - 1;
        int startIdx = Math.max(0, lineIdx - 3);
        int endIdx = Math.min(lines.length - 1, lineIdx + 3);
        StringBuilder sb = new StringBuilder();
        for (int i = startIdx; i <= endIdx; i++)
        {
            String prefix = (i == lineIdx) ? ">>>" : "   "; //$NON-NLS-1$ //$NON-NLS-2$
            sb.append(String.format("%4d: %s %s\n", Integer.valueOf(i + 1), prefix, //$NON-NLS-1$
                MarkdownContainment.data(lines[i].replace("\r", "")))); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return sb.toString();
    }

    private static String findContainingMethodAst(Module module, int lineNumber)
    {
        for (com._1c.g5.v8.dt.bsl.model.Method method : module.allMethods())
        {
            int startLine = BslModuleAccess.getStartLine(method);
            int endLine = BslModuleAccess.getEndLine(method);
            if (startLine > 0 && lineNumber >= startLine && lineNumber <= endLine)
            {
                return BslModuleAccess.buildSignature(method);
            }
        }
        return null;
    }

    private static String findContainingMethodText(String content, int lineNumber)
    {
        if (content == null || lineNumber < 1)
        {
            return null;
        }
        String[] lines = content.split("\n", -1); //$NON-NLS-1$
        if (lineNumber > lines.length)
        {
            return null;
        }
        int lineIdx = lineNumber - 1;
        for (int i = lineIdx - 1; i >= 0; i--)
        {
            String trimmed = lines[i].trim().replace("\r", ""); //$NON-NLS-1$ //$NON-NLS-2$
            if (BslModuleAccess.METHOD_START_PATTERN.matcher(trimmed).find())
            {
                StringBuilder method = new StringBuilder();
                // Prepend any leading BSL method annotations (&-directives).
                for (int k = i - 1; k >= 0; k--)
                {
                    String kt = lines[k].trim();
                    if (kt.startsWith("&")) //$NON-NLS-1$
                    {
                        method.insert(0, kt + " "); //$NON-NLS-1$
                    }
                    else
                    {
                        break;
                    }
                }
                method.append(trimmed);
                return method.toString();
            }
            if (BslModuleAccess.METHOD_END_PATTERN.matcher(trimmed).find())
            {
                break;
            }
        }
        return null;
    }

    private static boolean isBslReferenceChange(Change change, String currentFqn)
    {
        if (currentFqn != null && !currentFqn.isBlank())
        {
            return true;
        }
        if (change instanceof BmObjectTextContentChange<?>)
        {
            return true;
        }
        IFile file = getIFile(change);
        return file != null && getBslFqn(file) != null;
    }

    private static boolean isFullTextSearchSourceFileChange(Change change)
    {
        return isInstanceOf(change, "com._1c.g5.v8.dt.lcore.refactoring.FullTextSearchSourceFileChange"); //$NON-NLS-1$
    }

    private static boolean isCustomSourceFileChange(Change change)
    {
        return isInstanceOf(change, "com._1c.g5.v8.dt.lcore.refactoring.CustomSourceFileChange") //$NON-NLS-1$
            && !isFullTextSearchSourceFileChange(change);
    }

    // -- Reflection helpers (hide the cross-bundle class loading) --

    private static Object invokeMethod(Object target, String methodName, Class<?>[] parameterTypes,
        Object... args) throws Exception
    {
        Method m = findMethod(target.getClass(), methodName, parameterTypes);
        if (!m.canAccess(target))
        {
            m.setAccessible(true);
        }
        return m.invoke(target, args);
    }

    private static Object invokeNoArg(Object target, String methodName)
    {
        if (target == null)
        {
            return null;
        }
        try
        {
            return invokeMethod(target, methodName, new Class<?>[0]);
        }
        catch (Exception e)
        {
            return null;
        }
    }

    private static Method findMethod(Class<?> type, String methodName, Class<?>... parameterTypes)
        throws NoSuchMethodException
    {
        Class<?> current = type;
        while (current != null)
        {
            try
            {
                return current.getDeclaredMethod(methodName, parameterTypes);
            }
            catch (NoSuchMethodException e)
            {
                // try interfaces
                for (Class<?> iface : current.getInterfaces())
                {
                    try
                    {
                        return iface.getMethod(methodName, parameterTypes);
                    }
                    catch (NoSuchMethodException ignored)
                    {
                        // continue
                    }
                }
                current = current.getSuperclass();
            }
        }
        return type.getMethod(methodName, parameterTypes);
    }

    private static Class<?> getClassOrThrow(String className) throws ClassNotFoundException
    {
        try
        {
            return Class.forName(className);
        }
        catch (ClassNotFoundException e)
        {
            Bundle bundle = getOwningBundle(className);
            if (bundle == null)
            {
                Activator.logWarning("rename_metadata_object: could not find an owning bundle for class " //$NON-NLS-1$
                    + className);
                throw e;
            }
            return bundle.loadClass(className);
        }
    }

    private static Bundle getOwningBundle(String className)
    {
        String bundleId;
        if (className.startsWith("com._1c.g5.v8.dt.bsl.ui.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.bsl.ui"; //$NON-NLS-1$
        }
        else if (className.startsWith("com._1c.g5.v8.dt.bsl.bm.ui.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.bsl.bm.ui"; //$NON-NLS-1$
        }
        else if (className.startsWith("com._1c.g5.v8.dt.search.core.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.search.core"; //$NON-NLS-1$
        }
        else if (className.startsWith("com._1c.g5.v8.dt.internal.search.core.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.search.core"; //$NON-NLS-1$
        }
        else if (className.startsWith("com._1c.g5.v8.dt.core.platform.management.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.core"; //$NON-NLS-1$
        }
        else if (className.startsWith("org.eclipse.xtext.ui.")) //$NON-NLS-1$
        {
            bundleId = "org.eclipse.xtext.ui"; //$NON-NLS-1$
        }
        else
        {
            return null;
        }
        Bundle bundle = Platform.getBundle(bundleId);
        if (bundle == null)
        {
            Activator.logWarning("rename_metadata_object: could not resolve bundle: " + bundleId); //$NON-NLS-1$
        }
        return bundle;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Object getEnumConstant(String className, String constantName) throws Exception
    {
        Class<Enum> enumClass = (Class<Enum>)getClassOrThrow(className);
        return Enum.valueOf(enumClass, constantName);
    }

    private static Object arrayOf(Class<?> componentType, Object... values)
    {
        Object array = Array.newInstance(componentType, values.length);
        for (int i = 0; i < values.length; i++)
        {
            Array.set(array, i, values[i]);
        }
        return array;
    }

    private static boolean isInstanceOf(Object value, String className)
    {
        try
        {
            return getClassOrThrow(className).isInstance(value);
        }
        catch (ClassNotFoundException e)
        {
            return false;
        }
    }

    private static Object getBslInjector() throws Exception
    {
        Class<?> activatorClass = getClassOrThrow("com._1c.g5.v8.dt.bsl.ui.internal.BslActivator"); //$NON-NLS-1$
        Object activator = activatorClass.getMethod("getInstance").invoke(null); //$NON-NLS-1$
        return activatorClass.getMethod("getInjector", String.class).invoke(activator, //$NON-NLS-1$
            "com._1c.g5.v8.dt.bsl.Bsl"); //$NON-NLS-1$
    }

    private static Object getSearchCoreInjector() throws Exception
    {
        Class<?> pluginClass =
            getClassOrThrow("com._1c.g5.v8.dt.internal.search.core.SearchCorePlugin"); //$NON-NLS-1$
        Object plugin = pluginClass.getMethod("getDefault").invoke(null); //$NON-NLS-1$
        return pluginClass.getMethod("getInjector").invoke(plugin); //$NON-NLS-1$
    }

    private static Object createRenameElementContext(EObject targetObject) throws Exception
    {
        Class<?> contextClass =
            getClassOrThrow("com._1c.g5.v8.dt.bsl.bm.ui.refactoring.ConfigurationObjectRenameElementContext"); //$NON-NLS-1$
        Constructor<?> c =
            contextClass.getDeclaredConstructor(URI.class, EClass.class, IBmObject.class);
        c.setAccessible(true);
        return c.newInstance(EcoreUtil.getURI(targetObject), targetObject.eClass(), targetObject);
    }

    private static Object getFieldValue(Object target, String fieldName)
    {
        if (target == null)
        {
            return null;
        }
        Class<?> type = target.getClass();
        while (type != null)
        {
            try
            {
                Field f = type.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.get(target);
            }
            catch (NoSuchFieldException e)
            {
                type = type.getSuperclass();
            }
            catch (Exception e)
            {
                return null;
            }
        }
        return null;
    }

    private static EStructuralFeature getBmChangeFeature(BmObjectTextContentChange<?> change)
    {
        Object feature = getFieldValue(change, "feature"); //$NON-NLS-1$
        return feature instanceof EStructuralFeature sf ? sf : null;
    }

    private static String getFeatureText(EObject object, EStructuralFeature feature)
    {
        if (object == null || feature == null)
        {
            return null;
        }
        Object value = object.eGet(feature);
        return value instanceof String text ? text : null;
    }

    private static int intValue(Object obj)
    {
        return obj instanceof Number ? ((Number)obj).intValue() : 0;
    }

    private static long longValue(Object obj)
    {
        return obj instanceof Number ? ((Number)obj).longValue() : 0L;
    }

    // -- FQN resolution --

    /** The child kinds this tool can rename, in the canonical English spelling. */
    private static final Set<String> RENAMABLE_CHILD_KINDS = Set.of(
        "Attribute", "TabularSection", "Dimension", "Resource", "Form", "Template", "Command"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$

    /** Child kinds added by this task whose rename depends on EDT's refactoring service. */
    private static final Set<String> SERVICE_CHECKED_CHILD_KINDS = Set.of("Form", "Template", "Command"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /**
     * A resolved address: the target object and its canonical child kind (null for a top-level
     * object), or the reason the address was refused.
     */
    static final class Resolution
    {
        final MdObject object;

        final String kind;

        final String error;

        private Resolution(MdObject object, String kind, String error)
        {
            this.object = object;
            this.kind = kind;
            this.error = error;
        }

        static Resolution found(MdObject object, String kind)
        {
            return new Resolution(object, kind, null);
        }

        static Resolution refused(String error)
        {
            return new Resolution(null, null, error);
        }
    }

    /**
     * Resolves a {@code Type.Name} or {@code Type.Name.ChildType.ChildName} address.
     * <p>
     * A child address must carry the owner, the child type and the child name. An address with an
     * odd number of segments or with an empty segment is refused instead of falling back to the
     * owner - a caller who forgets the child name must not rename the owner object. The child is
     * looked up only in the collection the resolved owner exposes for that kind, so same-named
     * children of different owners or kinds never mix.
     * </p>
     *
     * @param config the configuration to resolve in
     * @param fqn the normalized address
     * @return the target and its child kind, or the refusal with its reason
     */
    static Resolution resolveObject(Configuration config, String fqn)
    {
        if (fqn == null || fqn.isEmpty())
        {
            return Resolution.refused("objectFqn must be supplied"); //$NON-NLS-1$
        }
        String[] segments = fqn.split("\\.", -1); //$NON-NLS-1$
        for (String segment : segments)
        {
            if (segment.isEmpty())
            {
                return Resolution.refused("Incomplete address '" + fqn + "': every segment must be " //$NON-NLS-1$ //$NON-NLS-2$
                    + "filled in. A child address is Type.Name.ChildType.ChildName (for example " //$NON-NLS-1$
                    + "'Document.Order.Form.OrderForm')."); //$NON-NLS-1$
            }
        }
        if (segments.length < 2)
        {
            return Resolution.refused("Incomplete address '" + fqn + "': use Type.Name for an object " //$NON-NLS-1$ //$NON-NLS-2$
                + "(for example 'Catalog.Products') or Type.Name.ChildType.ChildName for a child " //$NON-NLS-1$
                + "(for example 'Document.Order.Form.OrderForm')."); //$NON-NLS-1$
        }
        MdObject current = MetadataTypeCatalog.findObject(config, segments[0], segments[1]);
        if (current == null)
        {
            return Resolution.refused(noSuchObject(fqn));
        }
        if (segments.length == 2)
        {
            return Resolution.found(current, null);
        }
        if ((segments.length % 2) != 0)
        {
            return Resolution.refused("Incomplete address '" + fqn + "': a child is written as " //$NON-NLS-1$ //$NON-NLS-2$
                + "Type.Name.ChildType.ChildName with the owner, the child type and the child name " //$NON-NLS-1$
                + "(for example 'Document.Order.Form.OrderForm'). The owner object is renamed only by " //$NON-NLS-1$
                + "its two-segment address 'Type.Name' and is not renamed through a child address."); //$NON-NLS-1$
        }
        String kind = null;
        for (int i = 2; i + 1 < segments.length; i += 2)
        {
            String childType = segments[i];
            String childName = segments[i + 1];
            kind = renamableChildKind(childType);
            if (kind == null)
            {
                return Resolution.refused("Unsupported child type '" + childType + "' in objectFqn '" //$NON-NLS-1$ //$NON-NLS-2$
                    + fqn + "'. This tool renames top-level objects and the child types Attribute, " //$NON-NLS-1$
                    + "TabularSection, Dimension, Resource, Form, Template and Command. Write a child " //$NON-NLS-1$
                    + "address as Type.Name.ChildType.ChildName (for example 'Document.Order.Form.OrderForm')."); //$NON-NLS-1$
            }
            // The collection is the one the EDT model exposes on this owner for the kind; an owner
            // that has no such collection has no child of this kind.
            EList<? extends EObject> children = BmObjectHelper.getChildListByKind(current, kind);
            List<MdObject> matches = new ArrayList<>();
            if (children != null)
            {
                for (EObject child : children)
                {
                    if (child instanceof MdObject mdObject && childName.equalsIgnoreCase(mdObject.getName()))
                    {
                        matches.add(mdObject);
                    }
                }
            }
            if (matches.isEmpty())
            {
                return Resolution.refused(noSuchObject(fqn));
            }
            if (matches.size() > 1)
            {
                return Resolution.refused("Ambiguous address '" + fqn + "': " + matches.size() //$NON-NLS-1$ //$NON-NLS-2$
                    + " children of type '" + childType + "' are named '" + childName //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "'. The address must name exactly one child; nothing was renamed."); //$NON-NLS-1$
            }
            current = matches.get(0);
        }
        return Resolution.found(current, kind);
    }

    /**
     * The canonical child kind an FQN type token names, or {@code null} when this tool cannot rename
     * that kind. Singular spellings come from the one child-kind table the server already keeps;
     * the plural forms are accepted here the way the old four kinds accepted them.
     *
     * @param childType the type token from the address
     * @return the canonical English kind, or {@code null}
     */
    static String renamableChildKind(String childType)
    {
        if (childType == null || childType.isEmpty())
        {
            return null;
        }
        String canonical = BmObjectHelper.canonicalChildKind(childType);
        if (canonical != null && RENAMABLE_CHILD_KINDS.contains(canonical))
        {
            return canonical;
        }
        switch (childType.toLowerCase(Locale.ROOT))
        {
            case "attributes": //$NON-NLS-1$
            case "реквизиты":
                return "Attribute"; //$NON-NLS-1$
            case "tabularsections": //$NON-NLS-1$
            case "табличныечасти":
                return "TabularSection"; //$NON-NLS-1$
            case "dimensions": //$NON-NLS-1$
            case "измерения":
                return "Dimension"; //$NON-NLS-1$
            case "resources": //$NON-NLS-1$
            case "ресурсы":
                return "Resource"; //$NON-NLS-1$
            case "forms": //$NON-NLS-1$
            case "формы":
                return "Form"; //$NON-NLS-1$
            case "templates": //$NON-NLS-1$
            case "макеты":
                return "Template"; //$NON-NLS-1$
            case "commands": //$NON-NLS-1$
            case "команды":
                return "Command"; //$NON-NLS-1$
            default:
                return null;
        }
    }

    /** Whether the child kind is one whose rename was added by F110. */
    private static boolean isNewChildKind(String kind)
    {
        return kind != null && SERVICE_CHECKED_CHILD_KINDS.contains(kind);
    }

    /**
     * The refusal text for an address whose object or child does not resolve; the message tells
     * the caller the address shape and the child types the tool accepts.
     *
     * @param fqn the requested address
     * @return the message without the leading "Error: "
     */
    private static String noSuchObject(String fqn)
    {
        return "No such object: " + fqn + ". " //$NON-NLS-1$
            + "Verify the FQN shape: 'Type.Name' for top-level objects (e.g. 'Catalog.Products'), " //$NON-NLS-1$
            + "'Type.Name.ChildType.ChildName' for a child (e.g. 'Document.Order.Attribute.Amount', " //$NON-NLS-1$
            + "'Document.Order.Form.OrderForm', 'Catalog.Nomenclature.Template.PrintForm' or " //$NON-NLS-1$
            + "'Document.Order.Command.DoSomething'). Recognized child types: Attribute, " //$NON-NLS-1$
            + "TabularSection, Dimension, Resource, Form, Template, Command."; //$NON-NLS-1$
    }

    /**
     * The refusal text when the installed EDT refactoring service cannot rename a child kind.
     *
     * @param kind the canonical child kind
     * @param fqn the requested address
     * @param reason what the service answered
     * @return the message without the leading "Error: "
     */
    private static String unsupportedRefactoring(String kind, String fqn, String reason)
    {
        return "Unsupported rename for " + kind + " '" + fqn + "': the installed EDT refactoring " //$NON-NLS-1$ //$NON-NLS-2$
            + "service did not provide a rename refactoring for this child type (" + reason //$NON-NLS-1$
            + "). Nothing was changed."; //$NON-NLS-1$
    }

    /**
     * Reports a failed refactoring build for a new child kind without calling every failure
     * unsupported: a missing EDT class or method is the unsupported type, any other service
     * failure keeps its own reason.
     * <p>
     * A LinkageError is treated as that missing API - it covers NoSuchMethodError,
     * NoClassDefFoundError and AbstractMethodError. The family is broader than a missing method:
     * ExceptionInInitializerError, UnsatisfiedLinkError and ClassCircularityError also extend it,
     * and those rare failures are accepted under this label.
     * </p>
     *
     * @param kind the canonical child kind
     * @param fqn the requested address
     * @param failure what the service threw
     * @return the message without the leading "Error: "
     */
    static String refactoringBuildRefusal(String kind, String fqn, Throwable failure)
    {
        String reason = TextSuggest.safeMessage(failure);
        if (failure instanceof LinkageError)
        {
            return unsupportedRefactoring(kind, fqn, reason);
        }
        return "The EDT refactoring service failed to build the rename for " + kind + " '" + fqn //$NON-NLS-1$ //$NON-NLS-2$
            + "': " + reason + ". Nothing was changed."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The checks that refuse a rename before anything is built or written: a borrowed object, a
     * name already taken in the target's own collection, and an object closed for editing.
     *
     * @param project the project being written to
     * @param config the project configuration
     * @param target the object to rename
     * @param fqn the object's address
     * @param newName the requested name
     * @return the refusal, or {@code null} when the rename may proceed
     */
    static String targetRefusal(IProject project, Configuration config, MdObject target, String fqn,
        String newName)
    {
        String borrowed = borrowedRefusal(target, fqn);
        if (borrowed != null)
        {
            return borrowed;
        }
        String conflict = nameConflict(config, target, newName, fqn);
        if (conflict != null)
        {
            return conflict;
        }
        MetadataGuards.Verdict editability = ModelEditabilityGuard.checkObject(project, target);
        if (editability.blocked)
        {
            String message = editability.error != null ? editability.error : "the object cannot be edited"; //$NON-NLS-1$
            if (editability.hint != null && !editability.hint.isEmpty())
            {
                message = message + " - " + editability.hint; //$NON-NLS-1$
            }
            // The structured tag other write paths carry on their text answer; a caller parsing
            // supportLock keeps reading it from the same line.
            String line = ModelEditabilityGuard.supportLockLine(editability);
            if (line != null && !line.isEmpty())
            {
                message = message + "\n" + line; //$NON-NLS-1$
            }
            return message;
        }
        return null;
    }

    /**
     * Whether the target is borrowed into an extension configuration. A borrowed object keeps the
     * base configuration's name, so renaming it is forbidden.
     *
     * @param target the object to rename
     * @return {@code true} when its object belonging is ADOPTED
     */
    static boolean isBorrowed(MdObject target)
    {
        return target != null && target.getObjectBelonging() == ObjectBelonging.ADOPTED;
    }

    /**
     * The refusal for a borrowed object, or {@code null} when the object belongs to this
     * configuration.
     *
     * @param target the object to rename
     * @param fqn the object's address
     * @return the refusal text, or {@code null}
     */
    static String borrowedRefusal(MdObject target, String fqn)
    {
        if (!isBorrowed(target))
        {
            return null;
        }
        return "Rename refused: '" + fqn + "' is adopted (borrowed) from the base configuration, " //$NON-NLS-1$ //$NON-NLS-2$
            + "so its name cannot be changed in an extension project. Rename the base object instead, " //$NON-NLS-1$
            + "or build the extension object under the new name. Nothing was changed."; //$NON-NLS-1$
    }

    /**
     * Checks the requested name against the other objects in the same collection - the same owner
     * and the same child kind for a contained child, or the configuration list that holds a
     * top-level object. Top-level metadata objects are resource roots, not EMF-contained children,
     * so their collection is found through the configuration. Names are compared ignoring case, the
     * way 1C compares metadata names.
     *
     * @param config the project configuration
     * @param target the object to rename
     * @param newName the requested name
     * @param fqn the object's address
     * @return the refusal text, or {@code null} when the name is free
     */
    static String nameConflict(Configuration config, MdObject target, String newName, String fqn)
    {
        if (target == null || newName == null || newName.isEmpty())
        {
            return null;
        }
        EObject container = target.eContainer();
        EStructuralFeature feature = target.eContainingFeature();
        if (container != null && feature != null)
        {
            Object siblings = container.eGet(feature);
            if (siblings instanceof Collection<?>)
            {
                return conflictIn((Collection<?>)siblings, target, newName, fqn);
            }
            return null;
        }
        if (config == null)
        {
            return null;
        }
        for (EReference reference : config.eClass().getEAllReferences())
        {
            if (!reference.isMany())
            {
                continue;
            }
            Object value;
            try
            {
                value = config.eGet(reference, false);
            }
            catch (RuntimeException notReadable)
            {
                continue;
            }
            if (!(value instanceof Collection<?>))
            {
                continue;
            }
            Collection<?> siblings = (Collection<?>)value;
            boolean holdsTarget = false;
            for (Object sibling : siblings)
            {
                if (sibling == target)
                {
                    holdsTarget = true;
                    break;
                }
            }
            if (!holdsTarget)
            {
                continue;
            }
            String conflict = conflictIn(siblings, target, newName, fqn);
            if (conflict != null)
            {
                return conflict;
            }
        }
        return null;
    }

    /**
     * Looks for another metadata object of one collection whose name equals the requested one
     * ignoring case.
     *
     * @param siblings the objects of the collection the target belongs to
     * @param target the object being renamed
     * @param newName the requested name
     * @param fqn the object's address
     * @return the refusal text, or {@code null} when no sibling carries the name
     */
    private static String conflictIn(Collection<?> siblings, MdObject target, String newName, String fqn)
    {
        for (Object sibling : siblings)
        {
            if (sibling == target || !(sibling instanceof MdObject))
            {
                continue;
            }
            MdObject other = (MdObject)sibling;
            if (other.getName() != null && newName.equalsIgnoreCase(other.getName()))
            {
                return "Rename conflict: another object named '" + other.getName() //$NON-NLS-1$
                    + "' already exists in the same collection as '" + fqn + "'. Names in a 1C " //$NON-NLS-1$ //$NON-NLS-2$
                    + "metadata collection are case-insensitive; choose a different newName. " //$NON-NLS-1$
                    + "Nothing was changed."; //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * The references EDT's refactoring status could not resolve, in a form fit for the answer.
     *
     * @param refactorings the refactorings the service built
     * @return one line per unresolved reference
     */
    static List<String> collectUnresolvedReferences(Collection<IRefactoring> refactorings)
    {
        List<String> references = new ArrayList<>();
        for (IRefactoring refactoring : refactorings)
        {
            RefactoringStatus status = refactoring.getStatus();
            if (status == null || status.getProblems() == null)
            {
                continue;
            }
            for (IRefactoringProblem problem : status.getProblems())
            {
                // A forbidden edit is refused before the preview or the apply, not listed as a
                // reference that simply stayed behind.
                if (problem instanceof EditingForbiddenProblem)
                {
                    continue;
                }
                references.add(describeProblem(problem));
            }
        }
        return references;
    }

    /**
     * The objects the refactoring reports as forbidden to edit - for example a borrowed object a
     * rename would have to touch. Their presence refuses the rename before any write.
     *
     * @param refactorings the refactorings the service built
     * @return the addresses of the forbidden objects
     */
    static List<String> editingForbiddenObjects(Collection<IRefactoring> refactorings)
    {
        Set<String> forbidden = new LinkedHashSet<>();
        for (IRefactoring refactoring : refactorings)
        {
            RefactoringStatus status = refactoring.getStatus();
            if (status == null || status.getProblems() == null)
            {
                continue;
            }
            for (IRefactoringProblem problem : status.getProblems())
            {
                if (problem instanceof EditingForbiddenProblem)
                {
                    forbidden.add(objectFqn(problem.getObject()));
                }
            }
        }
        return new ArrayList<>(forbidden);
    }

    /**
     * The refusal for an {@link EditingForbiddenProblem} any built refactoring carries, or
     * {@code null} when there is none. Runs before the preview/apply branch, so neither a preview
     * nor an apply proceeds for any target kind.
     *
     * @param fqn the requested address
     * @param refactorings the built refactorings
     * @return the refusal without the leading "Error: ", or {@code null}
     */
    static String forbiddenEditRefusal(String fqn, Collection<IRefactoring> refactorings)
    {
        List<String> forbidden = editingForbiddenObjects(refactorings);
        if (forbidden.isEmpty())
        {
            return null;
        }
        return editingForbiddenRefusal(fqn, forbidden);
    }

    /**
     * The refusal text for a rename that would touch a forbidden object.
     *
     * @param fqn the requested address
     * @param forbidden the addresses reported as forbidden
     * @return the message without the leading "Error: "
     */
    private static String editingForbiddenRefusal(String fqn, List<String> forbidden)
    {
        return "Rename refused: changing '" + fqn + "' would modify borrowed or non-editable " //$NON-NLS-1$ //$NON-NLS-2$
            + "objects reported by the EDT refactoring: " + String.join(", ", forbidden) //$NON-NLS-1$
            + ". Nothing was changed."; //$NON-NLS-1$
    }

    /**
     * Describes one refactoring problem with the address of the object it concerns.
     *
     * @param problem the EDT problem
     * @return the description line
     */
    private static String describeProblem(IRefactoringProblem problem)
    {
        StringBuilder description = new StringBuilder();
        if (problem instanceof CleanReferenceProblem clean)
        {
            addFqn(description, clean.getReferencingObject());
            EStructuralFeature reference = clean.getReference();
            if (reference != null)
            {
                if (description.length() > 0)
                {
                    description.append(" → "); //$NON-NLS-1$
                }
                description.append(MarkdownContainment.data(reference.getName()));
            }
        }
        EObject object = problem.getObject();
        if (object != null)
        {
            if (description.length() > 0)
            {
                description.append(" | "); //$NON-NLS-1$
            }
            description.append(objectFqn(object));
        }
        if (description.length() == 0)
        {
            description.append(problem.getClass().getSimpleName());
        }
        return description.toString();
    }

    /**
     * Appends the address of an object when it can be named.
     *
     * @param out the description being built
     * @param object the object
     */
    private static void addFqn(StringBuilder out, EObject object)
    {
        if (object == null)
        {
            return;
        }
        String fqn = objectFqn(object);
        if (fqn != null && !fqn.isEmpty())
        {
            out.append(MarkdownContainment.data(fqn));
        }
    }

    /**
     * Names a metadata object for a problem line: a nested metadata object by its full
     * {@code Type.Name.ChildType.ChildName} address, a top-level object by its BM address when the
     * runtime provides one, otherwise the model type and its name.
     *
     * @param object the object to name
     * @return the address, never empty
     */
    static String objectFqn(EObject object)
    {
        if (object == null)
        {
            return "unknown object"; //$NON-NLS-1$
        }
        if (object instanceof MdObject mdObject)
        {
            String nested = nestedAddress(mdObject);
            if (nested != null)
            {
                return nested;
            }
        }
        if (object instanceof IBmObject bmObject)
        {
            String fqn = safeTopFqn(bmObject);
            if (fqn != null && !fqn.isEmpty())
            {
                return fqn;
            }
        }
        if (object instanceof MdObject mdObject)
        {
            String fqn = ModelEditabilityGuard.fqnOf(mdObject);
            if (fqn != null && !fqn.isEmpty())
            {
                return fqn;
            }
        }
        return object.eClass().getName();
    }

    /**
     * Builds the full child address of a nested metadata object by walking its containment to the
     * top-level owner and finding the child collection it belongs to. Answers {@code null} for a
     * top-level object or when the collection or owner address cannot be determined.
     *
     * @param object the nested metadata object
     * @return its full address, or {@code null}
     */
    private static String nestedAddress(MdObject object)
    {
        EObject container = object.eContainer();
        if (!(container instanceof MdObject parent) || parent instanceof Configuration)
        {
            return null;
        }
        String kind = childKindOf(parent, object);
        if (kind == null)
        {
            return null;
        }
        String parentAddress = objectFqn(parent);
        if (parentAddress == null || parentAddress.isEmpty())
        {
            return null;
        }
        String name = object.getName();
        return parentAddress + "." + kind + "." + (name == null ? "?" : name); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The canonical kind of a contained child, found by looking for the child in the owner's
     * known child collections by object identity.
     *
     * @param parent the owning metadata object
     * @param child the child to name
     * @return the canonical kind, or {@code null} when the child is in no known collection
     */
    private static String childKindOf(MdObject parent, MdObject child)
    {
        for (String kind : BmObjectHelper.childCollectionKinds())
        {
            EList<? extends EObject> children = BmObjectHelper.getChildListByKind(parent, kind);
            if (children == null)
            {
                continue;
            }
            for (EObject candidate : children)
            {
                if (candidate == child)
                {
                    return kind;
                }
            }
        }
        return null;
    }
}