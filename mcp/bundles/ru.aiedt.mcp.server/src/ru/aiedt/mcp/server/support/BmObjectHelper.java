/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.InternalEObject;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.AbstractBmTask;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.md.resource.StandardAttributeUtil;
import com._1c.g5.v8.dt.metadata.mdclass.BasicDbObject;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.StandardAttribute;
import com._1c.g5.v8.dt.mcore.Field;
import com._1c.g5.v8.dt.mcore.FieldSource;
import com._1c.g5.v8.dt.mcore.SourceType;
import com._1c.g5.v8.dt.platform.version.Version;
import com._1c.g5.wiring.ServiceAccess;
import com._1c.g5.wiring.ServiceProperties;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.ToolResult;

/**
 * Helper for BM-transaction operations on metadata objects (Catalog, Document,
 * Register, etc.). Used by {@code EditMetadataTool} as a backing for the
 * operations in the "Objects" group.
 * <p>
 * Most operations are implemented via reflection on the EMF-generated
 * {@link MdObject} hierarchy: each metadata type has slightly different
 * containment lists (e.g. {@code getAttributes()} vs {@code getDimensions()}),
 * so we look the method up by name and invoke it. Failures are surfaced as
 * informative error strings instead of stack traces.
 * <p>
 * <b>State:</b> Phase 3 skeleton. Initial revision exposes the most-needed
 * operations (createObject, setObjectProperty, addObjectAttribute,
 * removeObjectAttribute, addTabularSection, removeTabularSection,
 * addTabularSectionAttribute, removeTabularSectionAttribute). Per-type
 * specifics (Catalog vs ChartOfAccounts vs Register) are added incrementally.
 */
public final class BmObjectHelper
{
    /** Service name of the metadata model factory among the registered {@code IModelObjectFactory} services. */
    private static final String MD_OBJECT_FACTORY_SERVICE = "MdObjectFactory"; //$NON-NLS-1$

    private BmObjectHelper()
    {
        // utility class
    }

    /**
     * Whether a written value is the one the model already had as its default.
     * <p>
     * A value equal to the default is not serialized, so the property reaches the object and the
     * file shows nothing. Measured live 01.09: {@code create_object} on a scheduled job answered
     * three properties applied and the .mdo carried two - {@code use=false} is the default and went
     * unwritten. Read against the file, that looks like a property lost on the way.
     * </p>
     * <p>
     * Asked of EMF rather than guessed: a feature that is not set after a write held that value
     * already.
     * </p>
     *
     * @param target the object written to.
     * @param property the feature name.
     * @return <code>true</code> when the value will not appear in the file
     */
    public static boolean equalsModelDefault(Object target, String property)
    {
        if (!(target instanceof EObject) || property == null)
        {
            return false;
        }
        try
        {
            EObject eObject = (EObject)target;
            org.eclipse.emf.ecore.EStructuralFeature feature =
                eObject.eClass().getEStructuralFeature(property);
            return feature != null && !eObject.eIsSet(feature);
        }
        catch (RuntimeException notAnAnswer)
        {
            // A model that will not answer is not a model saying "default".
            return false;
        }
    }

    /**
     * Why a property could not be set from text.
     * <p>
     * Colour, font and border are composite values in the model, not scalars: the setter takes a
     * built object, and text cannot become one here. Until they are supported, the answer names
     * the property and the shape it wants rather than passing out the reflection failure, which
     * said only "argument type mismatch" and sent the caller looking for a defect.
     * </p>
     *
     * @param propertyName the property that was being set, never <code>null</code>
     * @param paramType the type its setter takes, never <code>null</code>
     * @return the refusal text, never <code>null</code>
     */
    static String compositeRefusal(String propertyName, Class<?> paramType)
    {
        String wanted = paramType.getSimpleName();
        return "Cannot set " + propertyName + " from text: it takes " + wanted //$NON-NLS-1$ //$NON-NLS-2$
            + ", which is a composite value built from parts rather than written as one string. " //$NON-NLS-1$
            + "Composite properties - colour, font, border and the like - are not settable through " //$NON-NLS-1$
            + "this operation. Nothing was changed."; //$NON-NLS-1$
    }

    /**
     * Result of a metadata-mutation operation.
     * <p>
     * {@link #tags} carries machine-readable structured fields (e.g.
     * {@code supportLock}, {@code standardAttributeConflict},
     * {@code alreadyExists}, {@code notFound}) surfaced into the JSON
     * response so AI agents can branch on them without parsing the
     * {@link #error} text.
     */
    public static final class Result
    {
        public boolean ok;
        public String error;
        public String fqn;
        public String message;
        public Map<String, Object> tags = new LinkedHashMap<>();

        /**
         * Whether the action answered {@link Unchanged} - the model did not move - so the write
         * owes the owner no export.
         */
        public boolean modelUnchanged;
    }

    /**
     * The answer of a writing action that changed nothing in the model. The write entry skips the
     * owner export for it: an export of an owner whose model did not move rewrites the file it
     * came from and waits out a synchronization that has nothing to carry, and the warnings that
     * export can leave on an answer would describe a write that never happened. An action may
     * answer with it only when nothing it touched moved - a get-or-create that attached a fresh
     * object changed the model even when the edit the caller named did not take place.
     */
    public static final class Unchanged
    {
        private final String message;

        /**
         * @param message the answer the caller reads, worded as the operation's own
         */
        private Unchanged(String message)
        {
            this.message = message;
        }

        /**
         * The unchanged answer of an operation whose own wording the caller keeps reading.
         *
         * @param message the answer the caller reads, worded as the operation's own
         * @return the marker the write entry skips the owner export for
         */
        public static Unchanged of(String message)
        {
            return new Unchanged(message);
        }

        @Override
        public String toString()
        {
            return message;
        }
    }

    /**
     * Functional callback executed inside a BM read-write transaction with the
     * resolved owner already in hand.
     */
    @FunctionalInterface
    public interface MdObjectAction
    {
        Object execute(IBmTransaction tx, MdObject owner) throws Exception;
    }

    /**
     * Optional pre-flight guard executed inside the BM read-write transaction
     * after {@link MetadataGuards#checkSupplierLock} but before the
     * {@link MdObjectAction}. Use it to add context-specific guards that need
     * the candidate name / kind known to the caller (e.g.
     * {@link MetadataGuards#checkStandardAttributeConflict}).
     * <p>
     * Throw {@link MetadataGuards.BlockedGuardException} to abort with a
     * structured {@code Verdict} that propagates into {@link Result#tags}.
     */
    @FunctionalInterface
    public interface PreExecuteCheck
    {
        void validate(MdObject owner) throws Exception;
    }

    /**
     * Executes the given action inside a BM read-write transaction against the
     * resolved owner FQN. {@code dryRun=true} runs the action then rolls back
     * by throwing a sentinel exception that {@link IBmModel#execute} treats as
     * normal abort - changes never reach the model.
     * <p>
     * This overload takes no caller-provided check. It delegates to the
     * {@link #executeWriteOnObject(IProject, String, boolean, MdObjectAction, PreExecuteCheck)}
     * variant with a {@code null} preCheck; the support-registry and supplier-lock
     * guards of that variant run for every write.
     */
    public static Result executeWriteOnObject(IProject project, String ownerFqn, boolean dryRun,
        MdObjectAction action)
    {
        return executeWriteOnObject(project, ownerFqn, dryRun, action, null);
    }

    /**
     * Lazy owner auto-borrow for {@link #executeWriteOnObject}. Invoked only when
     * {@code findObject} returned {@code null} for a {@code Type.Name} owner: if the
     * project is an extension, adopts the base-config object (idempotent -
     * {@code attemptBorrow} short-circuits when already adopted / extension-own) and
     * re-resolves it against a FRESH Configuration read (the pre-borrow
     * {@code Configuration} reference may not reflect the newly adopted object).
     * Returns the re-resolved owner, or {@code null} when the project is not an
     * extension, the borrow failed, or the object still does not resolve (the caller
     * then falls through to the original {@code notFound} error). Records
     * {@code autoBorrowed} / {@code autoBorrowSkipped} in {@code r.tags} so the outcome
     * is visible in the response. Generalizes the RSV owner auto-borrow ergonomics from
     * the two per-op call sites (add_object_attribute / add_tabular_section_attribute)
     * to every {@code executeWriteOnObject} caller with a single hook, without adding a
     * parameter to the ~50-site signature.
     */
    private static MdObject maybeLazyBorrowOwner(IProject project,
        IConfigurationProvider configProvider, String[] parts, String normalized, Result r,
        boolean dryRun)
    {
        if (!BmDcsHelper.isExtensionProject(project))
        {
            return null;
        }
        if (dryRun)
        {
            // Preserve the dryRun contract (this shared path must not mutate on a
            // preview): do NOT adopt on dryRun. Record that a real run would auto-borrow
            // and leave the owner unresolved, so the caller reports the honest
            // "Owner not found" for the preview - the wouldAutoBorrow tag tells the agent
            // a real run will adopt-and-proceed.
            r.tags.put("wouldAutoBorrow", normalized); //$NON-NLS-1$
            return null;
        }
        try
        {
            BmExtensionHelper.BorrowResult ob =
                BmExtensionHelper.attemptBorrow(project, null, normalized, null);
            if (!ob.ok)
            {
                Map<String, Object> sk = new LinkedHashMap<>();
                sk.put("ownerFqn", normalized); //$NON-NLS-1$
                sk.put("reason", ob.error != null ? ob.error : "unknown"); //$NON-NLS-1$ //$NON-NLS-2$
                r.tags.put("autoBorrowSkipped", java.util.Collections.singletonList(sk)); //$NON-NLS-1$
                return null;
            }
            Configuration fresh = configProvider.getConfiguration(project);
            if (fresh == null)
            {
                r.tags.put("autoBorrowResolveFailed", normalized); //$NON-NLS-1$
                return null;
            }
            MdObject reResolved = MetadataTypeCatalog.findObject(fresh, parts[0], parts[1]);
            if (reResolved == null)
            {
                // Borrow reported ok, but the object still does not resolve (provider
                // staleness, or the adopter's attach-check disagreeing with findObject).
                // Surface it structurally instead of masquerading as a clean not-found.
                r.tags.put("autoBorrowResolveFailed", normalized); //$NON-NLS-1$
            }
            else if (!ob.alreadyBorrowed)
            {
                r.tags.put("autoBorrowed", //$NON-NLS-1$
                    java.util.Collections.singletonList(normalized));
            }
            return reResolved;
        }
        catch (Exception e)
        {
            // Defensive: this runs on the resolution path for every executeWriteOnObject
            // caller. A borrow failure must degrade to the original "Owner not found"
            // (return null), never throw out of the resolve phase. Surface the cause as a
            // tag so the agent can tell a borrow crash from a plain typo.
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            r.tags.put("autoBorrowError", msg); //$NON-NLS-1$
            Activator.logWarning("lazy auto-borrow of '" + normalized + "' failed: " + msg); //$NON-NLS-1$ //$NON-NLS-2$
            return null;
        }
    }

    /**
     * Executes the given action inside a BM read-write transaction, behind three guards.
     * <p>
     * GUARD 0 runs before the transaction opens: the support registry's own answer for the address,
     * asked by {@link ModelEditabilityGuard#checkFqn}. A refusal there fills {@link Result#error} and
     * {@link Result#tags} and returns before a service is reached or any of the model is touched.
     * Inside the transaction two more guards run:
     * </p>
     * <ol>
     *   <li>GUARD 1 - {@link MetadataGuards#checkSupplierLock} - always.</li>
     *   <li>GUARD 2 - {@code preCheck.validate(owner)} - optional, caller-provided.</li>
     * </ol>
     * Both of those may throw {@link MetadataGuards.BlockedGuardException} with
     * a structured {@link MetadataGuards.Verdict}. The verdict's
     * {@link MetadataGuards.ErrorTag} is captured into {@link Result#tags} so
     * the response carries a machine-readable field next to the {@code error}
     * string.
     */
    public static Result executeWriteOnObject(IProject project, String ownerFqn, boolean dryRun,
        MdObjectAction action, PreExecuteCheck preCheck)
    {
        return executeWriteOnObject(project, ownerFqn, dryRun, action, preCheck, true);
    }

    /**
     * As {@link #executeWriteOnObject(IProject, String, boolean, MdObjectAction, PreExecuteCheck)}
     * but with explicit control over lazy owner auto-borrow. {@code autoBorrowOwner=false}
     * suppresses the adopt-on-not-found step, so a caller that exposes its own
     * {@code auto_borrow=false} opt-out (add_object_attribute /
     * add_tabular_section_attribute) is honored end to end instead of being defeated by
     * this shared path. The public 4-/5-arg overloads pass {@code true}, so the ~48 other
     * callers keep the ergonomic default (adopt-on-not-found) with zero changes.
     */
    public static Result executeWriteOnObject(IProject project, String ownerFqn, boolean dryRun,
        MdObjectAction action, PreExecuteCheck preCheck, boolean autoBorrowOwner)
    {
        return executeOnObject(project, ownerFqn, dryRun, action, preCheck, autoBorrowOwner, true);
    }

    /**
     * Runs a read against a resolved owner with no write question asked.
     * <p>
     * The reading operations - {@code mxl_workshop} reading a template, naming its areas, measuring
     * its print width - reach the model through this entry, which asks nothing: no support question,
     * no supplier lock, no adoption of a not-yet-resolved owner, so a template of a closed object
     * stays readable the way EDT reads it. The action still runs inside a transaction that rolls
     * back, because the reader of a template without a spreadsheet model touches the model to build
     * its answer.
     * </p>
     *
     * @param project the workspace project
     * @param ownerFqn the owner the read is aimed at, the way the write entry takes it
     * @param action the read to execute inside the transaction
     * @return the result of the read, or an error result
     */
    public static Result executeReadOnObject(IProject project, String ownerFqn,
        MdObjectAction action)
    {
        return executeOnObject(project, ownerFqn, true, action, null, false, false);
    }

    /**
     * Whether a finished write still owes the owner an export: it succeeded, it was not a preview,
     * and its action did not answer that the model did not move. The unchanged answer owes nothing
     * - an export of an owner whose model did not move rewrites the file it came from and waits out
     * a synchronization that has nothing to carry.
     *
     * @param r the result of the write
     * @param dryRun whether the call asked for a preview
     * @return whether the owner export runs
     */
    static boolean exportOwed(Result r, boolean dryRun)
    {
        return r.ok && !dryRun && !r.modelUnchanged;
    }

    /**
     * The one body behind the write and the read entries.
     *
     * @param project the workspace project
     * @param ownerFqn the owner the call is aimed at
     * @param dryRun whether the transaction commits or rolls back
     * @param action the action to execute inside the transaction
     * @param preCheck a caller-provided check, or <code>null</code>
     * @param autoBorrowOwner whether a not-found owner is adopted on the fly
     * @param guarded whether the write questions are asked: the support registry before anything
     *        else, the supplier lock inside the transaction. A read passes <code>false</code>.
     * @return the result of the action, or an error result
     */
    private static Result executeOnObject(IProject project, String ownerFqn, boolean dryRun,
        MdObjectAction action, PreExecuteCheck preCheck, boolean autoBorrowOwner, boolean guarded)
    {
        Result r = new Result();
        r.fqn = ownerFqn;
        if (dryRun)
        {
            r.tags.put("dryRun", true); //$NON-NLS-1$
        }
        if (project == null || ownerFqn == null || ownerFqn.isEmpty())
        {
            r.error = "project and ownerFqn are required"; //$NON-NLS-1$
            return r;
        }

        // GUARD 0: the support registry's own answer, asked by the address before any service is
        // reached. It runs here so that a preview is judged by the same question a real call is,
        // and so that the refusal arrives before anything of the model is touched to find out. The
        // one case it cannot see is an owner this very call adopts (the address of a not-yet-adopted
        // base object resolves to nothing); that one is asked again below, once the owner exists.
        if (guarded)
        {
            MetadataGuards.Verdict notEditable = ModelEditabilityGuard.checkFqn(project, ownerFqn);
            if (notEditable.blocked)
            {
                r.error = notEditable.error + (notEditable.hint == null
                    || notEditable.hint.isEmpty() ? "" : " - " + notEditable.hint); //$NON-NLS-1$ //$NON-NLS-2$
                if (notEditable.tag != null)
                {
                    r.tags.put(notEditable.tag.name, notEditable.tag.data);
                }
                return r;
            }
        }

        IConfigurationProvider configProvider = Activator.getDefault().getConfigurationProvider();
        if (configProvider == null)
        {
            r.error = "Error: configuration provider is not published as a service"; //$NON-NLS-1$
            return r;
        }
        Configuration config = configProvider.getConfiguration(project);

        String normalized = MetadataTypeCatalog.normalizeFqn(ownerFqn);
        MdObject owner;
        // J2/J3 foundation: the Configuration root itself as a mutation owner.
        // Config-level properties (logo / splash / mainSectionPicture /
        // compatibilityMode) and the command interface live on Configuration,
        // not on any Type.Name child. The sentinel "Configuration" resolves to
        // the project's own Configuration - the same object every read path uses
        // via IConfigurationProvider.getConfiguration. (An extension project
        // exposes its own Adopted Configuration.mdo here.)
        boolean externalProject = ExternalProjectResolver.isExternalProject(project);
        if ("Configuration".equalsIgnoreCase(normalized)) //$NON-NLS-1$
        {
            // An external-object project has no configuration of its own. If it was created against
            // one it still ANSWERS getConfiguration() - with that other project's configuration - so
            // accepting the sentinel here would quietly write into a foreign configuration.
            if (externalProject)
            {
                r.error = "'Configuration' does not exist in the external-object project '" //$NON-NLS-1$
                    + project.getName() + "': it holds external object roots, not a configuration. " //$NON-NLS-1$
                    + "Address the root instead, e.g. ExternalDataProcessor.<Name> or ExternalReport.<Name>."; //$NON-NLS-1$
                return r;
            }
            if (config == null)
            {
                r.error = "No Configuration root in project '" + project.getName() + "'."; //$NON-NLS-1$ //$NON-NLS-2$
                return r;
            }
            owner = config;
        }
        else
        {
            String[] parts = normalized.split("\\.", 2); //$NON-NLS-1$
            if (parts.length < 2)
            {
                r.error = "ownerFqn must be 'Type.Name' (or 'Configuration' for the config root)"; //$NON-NLS-1$
                return r;
            }
            if (externalProject)
            {
                // The roots of an external-object project live in the project's own model, never in
                // a Configuration. This test must come first: with a base project present, config is
                // non-null (it is the BASE configuration), so a check that waits for null never runs
                // and the owner is hunted for in the wrong model - which is what answered
                // "Owner not found" for every external object that has a base project.
                owner = resolveExternalObjectOwner(project, parts[1]);
                if (owner == null)
                {
                    r.error = "Owner not found: '" + normalized + "' - project '" + project.getName() //$NON-NLS-1$ //$NON-NLS-2$
                        + "' holds no external object root under that name."; //$NON-NLS-1$
                    return r;
                }
            }
            else if (config != null)
            {
                // Nested subsystem owner (Subsystem.A.Subsystem.B): findObject only walks
                // the top-level subsystem list and compares names literally, so a nested
                // FQN resolves to null there even though the subsystem exists. Resolve via
                // the nested walker the read path (get_command_interface) uses, so write ops
                // target the same nested subsystem reads already return. Only activates for
                // a nested Subsystem FQN; every other type and a bare Subsystem.X keep the
                // flat path unchanged (no blast radius on the ~48 other ops).
                if ("Subsystem".equalsIgnoreCase(parts[0]) //$NON-NLS-1$
                    && parts[1].toLowerCase().contains(".Subsystem.".toLowerCase())) //$NON-NLS-1$ //$NON-NLS-2$
                {
                    owner = MetadataTypeCatalog.findNestedSubsystem(config, normalized);
                }
                else
                {
                    owner = MetadataTypeCatalog.findObject(config, parts[0], parts[1]);
                }
                if (owner == null && autoBorrowOwner)
                {
                    // #3 (RSV parity): lazy owner auto-borrow. In an extension
                    // project an owner-scoped write on a base-config object that was
                    // never adopted resolves to null here. Adopt it (idempotent) and
                    // re-resolve so the write proceeds instead of failing with
                    // "Owner not found". Fires ONLY on the not-found path, so objects
                    // that already resolve (extension-own / adopted / base project)
                    // are untouched. Borrow runs before the write transaction opens -
                    // the same ordering the legacy per-op eager borrow relied on - so
                    // the re-resolved owner carries a committed bmId the transaction
                    // re-fetches. Gated by autoBorrowOwner (honors a caller's
                    // auto_borrow=false). On dryRun it does NOT adopt: it records a
                    // wouldAutoBorrow tag and leaves owner null so the preview keeps the
                    // "no mutation" contract; a real run adopts and surfaces autoBorrowed.
                    owner = maybeLazyBorrowOwner(project, configProvider, parts, normalized, r, dryRun);
                    if (owner != null && guarded)
                    {
                        // The adoption is what made the owner resolvable, so the address question
                        // above could not have seen it: the freshly adopted object is asked about
                        // here, once it exists.
                        MetadataGuards.Verdict adopted =
                            ModelEditabilityGuard.checkObject(project, owner);
                        if (adopted.blocked)
                        {
                            r.error = adopted.error + (adopted.hint == null
                                || adopted.hint.isEmpty() ? "" : " - " + adopted.hint); //$NON-NLS-1$ //$NON-NLS-2$
                            if (adopted.tag != null)
                            {
                                r.tags.put(adopted.tag.name, adopted.tag.data);
                            }
                            return r;
                        }
                    }
                }
            }
            else
            {
                r.error = "Could not resolve owner '" + normalized + "' in project '" //$NON-NLS-1$ //$NON-NLS-2$
                    + project.getName() + "': the project has no configuration and holds no " //$NON-NLS-1$
                    + "external objects."; //$NON-NLS-1$
                return r;
            }
        }
        if (owner == null)
        {
            r.error = "Owner not found: " + normalized; //$NON-NLS-1$
            Map<String, Object> notFoundData = new LinkedHashMap<>();
            notFoundData.put("ownerFqn", normalized); //$NON-NLS-1$
            r.tags.put(ErrorTags.NOT_FOUND.wire(), notFoundData);
            // The call that finds the object by the part of the name a caller is surest of:
            // the semantic search reads name, synonym and comment, case-insensitively.
            int dot = normalized.indexOf('.');
            Map<String, Object> search = new LinkedHashMap<>();
            search.put("operation", "semantic_metadata_search"); //$NON-NLS-1$ //$NON-NLS-2$
            search.put("projectName", project.getName()); //$NON-NLS-1$
            search.put("query", dot > 0 ? normalized.substring(dot + 1) : normalized); //$NON-NLS-1$
            r.tags.put(ToolResult.HELP_HINT, ToolResult.nextCall("insights", search)); //$NON-NLS-1$
            return r;
        }
        if (!(owner instanceof IBmObject))
        {
            r.error = "Owner is not a BM object: " + normalized; //$NON-NLS-1$
            return r;
        }

        IBmModelManager bmModelManager = Activator.getDefault().getBmModelManager();
        if (bmModelManager == null)
        {
            r.error = "object model manager is not published as a service"; //$NON-NLS-1$
            return r;
        }
        IBmModel bmModel = bmModelManager.getModel(project);
        if (bmModel == null)
        {
            r.error = "object model not loaded for project: " + project.getName(); //$NON-NLS-1$
            return r;
        }

        long bmId = ((IBmObject) owner).bmGetId();
        try
        {
            bmModel.execute(new AbstractBmTask<Void>("BmObjectHelper.write") //$NON-NLS-1$
            {
                @Override
                public Void execute(IBmTransaction tx, IProgressMonitor pm)
                {
                    try
                    {
                        MdObject txOwner = (MdObject) tx.getObjectById(bmId);
                        if (txOwner == null)
                        {
                            throw new RuntimeException("Owner not found in transaction"); //$NON-NLS-1$
                        }

                        // GUARD 1: supplier lock - on a write, never on a read
                        if (guarded)
                        {
                            MetadataGuards.Verdict lock = MetadataGuards.checkSupplierLock(txOwner);
                            if (lock.blocked)
                            {
                                throw new MetadataGuards.BlockedGuardException(lock);
                            }
                        }

                        // GUARD 2: caller-provided preCheck (optional)
                        if (preCheck != null)
                        {
                            preCheck.validate(txOwner);
                        }

                        Object actionResult = action.execute(tx, txOwner);
                        if (actionResult != null)
                        {
                            r.message = actionResult.toString();
                        }
                        if (actionResult instanceof Unchanged)
                        {
                            r.modelUnchanged = true;
                        }
                        if (dryRun)
                        {
                            // Throw to abort the transaction - the model preserves no state.
                            throw new DryRunAbort("dryRun"); //$NON-NLS-1$
                        }
                    }
                    catch (DryRunAbort e)
                    {
                        throw e;
                    }
                    catch (MetadataGuards.BlockedGuardException e)
                    {
                        throw e;
                    }
                    catch (Exception e)
                    {
                        throw new RuntimeException(e.getMessage() != null ? e.getMessage()
                            : e.getClass().getSimpleName(), e);
                    }
                    return null;
                }
            });
            r.ok = true;
        }
        catch (DryRunAbort dra)
        {
            // Expected for dryRun
            r.ok = true;
            if (r.message == null || r.message.isEmpty())
            {
                r.message = "Dry run completed without applying changes."; //$NON-NLS-1$
            }
        }
        catch (Exception e)
        {
            MetadataGuards.BlockedGuardException blocked = MetadataGuards.BlockedGuardException
                .unwrap(e);
            if (blocked != null)
            {
                MetadataGuards.Verdict v = blocked.verdict;
                r.error = v.error != null ? v.error : "blocked"; //$NON-NLS-1$
                if (v.hint != null && !v.hint.isEmpty())
                {
                    r.error = r.error + " - " + v.hint; //$NON-NLS-1$
                }
                if (v.tag != null)
                {
                    r.tags.put(v.tag.name, v.tag.data);
                }
            }
            else
            {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                r.error = cause.getMessage() != null ? cause.getMessage()
                    : cause.getClass().getSimpleName();
            }
            Activator.logWarning("BmObjectHelper write failed for " + normalized + ": " + r.error); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // C5: when a lazy owner auto-borrow adopted the object but the action then FAILED,
        // the adopt was not force-exported (forceExport below is gated on r.ok) - it is only
        // a transient in-BM adoption that clean_project / resync_to_disk clears. Relabel the
        // tag so the response does not claim a successful adopt that persisted nothing.
        if (!r.ok && r.tags.containsKey("autoBorrowed")) //$NON-NLS-1$
        {
            r.tags.put("autoBorrowedButActionFailed", r.tags.remove("autoBorrowed")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // Persist mutation to disk. Without forceExport, child mutations
        // (add_object_attribute, add_tabular_section_attribute, add_form,
        // add_template, set_object_property, ...) live only in the BM in-memory
        // index - they are visible to get_metadata_details and to validators,
        // but the parent .mdo file on disk does not reflect them. dryRun is
        // skipped because the transaction was rolled back, and an action that
        // answered Unchanged is skipped because there is no mutation to carry.
        if (exportOwed(r, dryRun))
        {
            try
            {
                BmExportHelper.Result exp = BmExportHelper.forceExportAndWait(bmModelManager,
                    project, normalized);
                if (exp != null && !exp.isOk())
                {
                    String detail = exp.error != null ? exp.error : "forceExport returned not-ok"; //$NON-NLS-1$
                    Activator.logWarning("forceExport after mutation on " + normalized //$NON-NLS-1$
                        + " did not complete cleanly: " + detail); //$NON-NLS-1$
                    r.tags.put("forceExportWarning", detail); //$NON-NLS-1$
                }
                // Row 42: the mutation IS committed to the BM model, but the
                // asynchronous on-disk flush did not confirm within the budget
                // (backlogged/stuck synchronization manager on a large or
                // post-hang config). Tell the agent truthfully instead of a bare
                // timeout: the object exists in BM, do not re-add, re-drive the
                // disk flush via resync_to_disk.
                if (exp != null && exp.syncFlushPending)
                {
                    r.tags.put("committedToBm", Boolean.TRUE); //$NON-NLS-1$
                    r.tags.put("diskFlushPending", Boolean.TRUE); //$NON-NLS-1$
                    r.tags.put("diskFlushHint", "Change is committed to the in-memory BM " //$NON-NLS-1$
                        + "model but the .mdo disk flush did not confirm within the wait budget " //$NON-NLS-1$
                        + "(large or still-settling config). The object IS present - " //$NON-NLS-1$
                        + "get_metadata_details will show it; do NOT re-add (it will report " //$NON-NLS-1$
                        + "'already exists'). To complete the on-disk write: re-run " //$NON-NLS-1$
                        + "resync_to_disk objects=[\"" + normalized + "\"] once EDT settles, then " //$NON-NLS-1$ //$NON-NLS-2$
                        + "re-check the .mdo. If it stays stale, restart EDT and resync."); //$NON-NLS-1$
                }
            }
            catch (Exception persistEx)
            {
                Activator.logWarning("forceExport after mutation on " + normalized //$NON-NLS-1$
                    + " threw: " + persistEx.getMessage()); //$NON-NLS-1$
                r.tags.put("forceExportWarning", persistEx.getMessage()); //$NON-NLS-1$
            }
        }
        return r;
    }

    /**
     * The composition refusal of a creating operation, answered before any borrowing runs.
     * <p>
     * A borrowing adopts its object in a commit of its own, so it survives the rollback of the
     * transaction the refusal inside a creation throws in - answered only there, a refused call
     * would leave the extension holding the owner and the reference targets it borrowed. The
     * question is therefore asked first, on the owner the call can see without adopting anything:
     * the object the address already resolves to in the project's own configuration, otherwise the
     * base-configuration object at the same address. The two views differ in nothing the carrier
     * decision reads - the owner's class and its chain of containers are the same - so the refusal
     * is the one {@link BmDefinedTypeHelper#creationCompositeStringRefusal} answers once the
     * element sits attached, asked here through the same code rather than a second copy of rules.
     * </p>
     * <p>
     * Nothing answers for the owner - neither configuration holds it, or the configuration service
     * is unreachable - and the question is left to the check inside the transaction, which stays
     * where it is for the paths this entry cannot see.
     * </p>
     *
     * @param project the project the call writes in, possibly <code>null</code>
     * @param ownerFqn the owner the call names
     * @param tabularSectionName the tabular section a column call names, or <code>null</code>
     * @param childKind the kind of the element the call creates (Attribute, Dimension, ...)
     * @param name the name the call gives the element
     * @param typeFqns the requested types, possibly comma-joined in one element
     * @param qualifierOptions the qualifiers the caller asked for, possibly <code>null</code>
     * @return the refusal text, or <code>null</code> when the composition is acceptable or the
     *         question cannot be answered before the borrowing
     */
    public static String preBorrowCompositeStringRefusal(IProject project, String ownerFqn,
        String tabularSectionName, String childKind, String name, List<String> typeFqns,
        BmDefinedTypeHelper.QualifierOptions qualifierOptions)
    {
        if (project == null || ownerFqn == null || ownerFqn.isEmpty()
            || childKind == null || childKind.isEmpty()
            || typeFqns == null || typeFqns.isEmpty())
        {
            return null;
        }
        IConfigurationProvider provider = Activator.getDefault() == null
            ? null : Activator.getDefault().getConfigurationProvider();
        if (provider == null)
        {
            return null;
        }
        String normalized = MetadataTypeCatalog.normalizeFqn(ownerFqn);
        String[] parts = normalized.split("\\.", 2); //$NON-NLS-1$
        if (parts.length != 2)
        {
            return null;
        }
        Configuration config = provider.getConfiguration(project);
        MdObject view = config == null ? null
            : MetadataTypeCatalog.findObject(config, parts[0], parts[1]);
        if (view == null)
        {
            // The base configuration holds the objects the extension did not adopt; its object at
            // the same address answers the carrier question the adopted one would.
            IProject parent = BmCommonModuleGuards.parentProjectOf(project);
            Configuration baseConfig = parent == null ? null : provider.getConfiguration(parent);
            view = baseConfig == null ? null
                : MetadataTypeCatalog.findObject(baseConfig, parts[0], parts[1]);
        }
        return preBorrowCompositeStringRefusalOnView(view, tabularSectionName, childKind, name,
            typeFqns, qualifierOptions);
    }

    /**
     * The question of {@link #preBorrowCompositeStringRefusal} on an owner view already resolved.
     * <p>
     * Split out so the decision is asked without a workspace: the view is what the resolving half
     * reads out of the configurations, and the decision below it needs nothing else. The question
     * is asked only where the creating path inside the transaction would ask it - an element of the
     * same name already in the collection takes the idempotent or the mismatch path instead, and a
     * composition repeated on an existing element without a length is judged by the length the
     * model carries, which only the transaction sees.
     * </p>
     *
     * @param ownerView the owner as the call sees it, possibly <code>null</code>
     * @param tabularSectionName the tabular section a column call names, or <code>null</code>
     * @param childKind the kind of the element the call creates
     * @param name the name the call gives the element
     * @param typeFqns the requested types, possibly comma-joined in one element
     * @param qualifierOptions the qualifiers the caller asked for, possibly <code>null</code>
     * @return the refusal text, or <code>null</code> when the composition is acceptable or the
     *         question cannot be answered on this view
     */
    static String preBorrowCompositeStringRefusalOnView(MdObject ownerView,
        String tabularSectionName, String childKind, String name, List<String> typeFqns,
        BmDefinedTypeHelper.QualifierOptions qualifierOptions)
    {
        MdObject carrier = ownerView;
        if (tabularSectionName != null && !tabularSectionName.isEmpty())
        {
            EList<MdObject> sections = ownerView == null ? null : getTabularSections(ownerView);
            carrier = sections == null ? null : findByName(sections, tabularSectionName);
            if (carrier == null)
            {
                return null;
            }
        }
        if (carrier == null || name == null || name.isEmpty())
        {
            return null;
        }
        String getter = childKindGetter(childKind);
        if (getter == null)
        {
            return null;
        }
        EList<MdObject> existing = listByGetter(carrier, getter);
        if (existing != null && findByName(existing, name) != null)
        {
            return null;
        }
        MdObject child = createOwnerScopedObject(carrier, childKind);
        if (child == null)
        {
            return null;
        }
        return BmDefinedTypeHelper.creationCompositeStringRefusal(carrier, child, typeFqns,
            qualifierOptions);
    }

    /**
     * Reads a containment list of an owner through one named getter, answering <code>null</code>
     * when the owner's class has no such getter or it answers no list.
     *
     * @param owner the object to read
     * @param getter the getter's name (e.g. {@code getAttributes})
     * @return the list, or <code>null</code>
     */
    @SuppressWarnings("unchecked")
    private static EList<MdObject> listByGetter(MdObject owner, String getter)
    {
        try
        {
            Object result = owner.getClass().getMethod(getter).invoke(owner);
            return result instanceof EList ? (EList<MdObject>)result : null;
        }
        catch (Exception e)
        {
            return null;
        }
    }

    /**
     * Resolves the root external object (ExternalDataProcessor / ExternalReport)
     * of an external-object project by name. External-object projects
     * (.epf/.erf) have no Configuration - the roots live as top objects in the
     * project's own BM model, exposed via
     * {@link IExternalObjectProject#getExternalObjects()}. An external-object
     * project normally holds exactly one root, so a name match is sufficient.
     *
     * @param project the external-object project.
     * @param name the root object name (the {@code Name} part of the FQN).
     * @return the matching root {@link MdObject}, or {@code null} when the
     *         project is not an external-object project or no root matches.
     */
    private static MdObject resolveExternalObjectOwner(IProject project, String name)
    {
        try
        {
            IV8ProjectManager pm = Activator.getDefault().getV8ProjectManager();
            if (pm == null)
            {
                return null;
            }
            IV8Project v8 = pm.getProject(project);
            if (!(v8 instanceof IExternalObjectProject))
            {
                return null;
            }
            for (MdObject o : ((IExternalObjectProject) v8).getExternalObjects())
            {
                if (name != null && name.equals(o.getName()))
                {
                    return o;
                }
            }
        }
        catch (Exception e)
        {
            // Resolution failed - caller treats this as "no configuration".
            Activator.logWarning("resolveExternalObjectOwner failed for '" //$NON-NLS-1$
                + name + "': " + e.getMessage()); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Marker exception used to abort a transaction cleanly when {@code dryRun=true}.
     */
    private static final class DryRunAbort extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        DryRunAbort(String msg)
        {
            super(msg);
        }
    }

    // -----------------------------------------------------------------------
    // Operation shortcuts
    // -----------------------------------------------------------------------

    /**
     * Backward-compatible entry point. Delegates to
     * {@link #createGenericObject(String)} - which adds an EPackage-based
     * fallback path to the original reflection-only implementation.
     *
     * <p>For child objects (Attribute, TabularSection, Form, Command, ...),
     * prefer {@link #createOwnerScopedObject(MdObject, String)} - in EDT
     * 2026.1 those kinds have no generic factory method (e.g. there is no
     * {@code createAttribute()}, only {@code createCatalogAttribute()},
     * {@code createDocumentAttribute()} etc.).
     */
    public static MdObject createObject(String englishType)
    {
        return createGenericObject(englishType);
    }

    /**
     * Creates a top-level or generic-shape metadata object via
     * {@link MdClassFactory}.
     *
     * <p>Strategy:
     * <ol>
     *   <li>{@code MdClassFactory.create<typeName>()} via reflection</li>
     *   <li>{@code MdClassFactory.eINSTANCE.create(eClass)} where the EClass
     *       is resolved through {@code MdClassPackage.eINSTANCE.get<typeName>()}</li>
     * </ol>
     * The second path covers EDT runtimes where the factory either renames
     * the type-specific create method or only exposes the EClass.
     *
     * @param typeName English bare type name, e.g. {@code "Catalog"},
     *     {@code "Document"}, {@code "Template"}, {@code "URLTemplate"},
     *     {@code "Method"}.
     * @return new {@link MdObject} or {@code null} when neither strategy
     *     resolves a usable EClass.
     */
    public static MdObject createGenericObject(String typeName)
    {
        if (typeName == null || typeName.isEmpty())
        {
            return null;
        }
        MdObject obj = createViaFactory("create" + typeName); //$NON-NLS-1$
        if (obj != null)
        {
            return obj;
        }
        return createViaPackage(typeName);
    }

    /**
     * Creates a top-level metadata object through the project-aware model object
     * factory - the route the EDT wizard takes - so the object carries the
     * per-type defaults the wizard writes into the {@code .mdo} (level count,
     * code length, standard commands, produced types, ...), and answers why
     * nothing was created when it produced no object.
     *
     * <p>{@link MdClassFactory} instantiates the EClass and stops there, which
     * leaves those features at their Ecore defaults. The factory runs the type's
     * {@code IMdObjectInitializer} for the given project version instead, and
     * falls back to {@link MdClassFactory} itself for an EClass that has no
     * initializer, so no type loses its old behaviour. A UUID is still ensured
     * here, as the other creation routes in this class do - the catalog and the
     * document initializers set one, but nothing in the factory contract makes
     * every initializer do so.
     *
     * <p>The outcome carries the difference the caller needs: a name the runtime
     * has no EClass for is a name to correct, while a factory that is not
     * registered or that threw means the per-type initializers did not run at
     * all - and the fallback {@link #createGenericObject(String)} then builds an
     * object without any of the wizard's defaults. There is deliberately no
     * object-only entry point: a caller that dropped the reason would have nothing
     * to tell a degraded object from a fully initialized one.
     *
     * @param typeName English bare type name, e.g. {@code "Catalog"},
     *     {@code "Document"}.
     * @param v8Project project whose version and configuration the defaults are
     *     taken from; {@code null} makes the initializers unrunnable and is
     *     reported as an unreachable factory.
     * @return the outcome of the attempt; its object is {@code null} unless the
     *     factory produced one.
     */
    public static CreationOutcome createInitializedObjectWithReason(String typeName, IV8Project v8Project)
    {
        if (typeName == null || typeName.isEmpty())
        {
            return CreationOutcome.typeUnresolved("No metadata type name was given."); //$NON-NLS-1$
        }
        if (v8Project == null)
        {
            return CreationOutcome.factoryUnavailable("no V8 project was resolved, so the " //$NON-NLS-1$
                + "per-type initializers cannot run"); //$NON-NLS-1$
        }
        EClass eClass = resolveMdEClass(typeName);
        // EFactory.create() throws IllegalArgumentException on an abstract or
        // interface EClass, and the factory turns that into null - which the
        // caller would read as "the type does not resolve". Asked here instead,
        // so an unusable type name is refused before the fallback hides it.
        if (eClass == null || eClass.isAbstract() || eClass.isInterface())
        {
            return CreationOutcome.typeUnresolved("'" + typeName //$NON-NLS-1$
                + "' has no usable metadata EClass on this runtime"); //$NON-NLS-1$
        }
        IModelObjectFactory factory;
        try
        {
            factory = modelObjectFactory();
        }
        catch (RuntimeException e)
        {
            Activator.logWarning("Metadata model object factory '" //$NON-NLS-1$
                + MD_OBJECT_FACTORY_SERVICE + "' is not available: " + e.getMessage()); //$NON-NLS-1$
            return CreationOutcome.factoryUnavailable("the metadata model object factory '" //$NON-NLS-1$
                + MD_OBJECT_FACTORY_SERVICE + "' could not be resolved: " + e.getMessage()); //$NON-NLS-1$
        }
        if (factory == null)
        {
            return CreationOutcome.factoryUnavailable("the metadata model object factory '" //$NON-NLS-1$
                + MD_OBJECT_FACTORY_SERVICE + "' is not registered on this runtime"); //$NON-NLS-1$
        }
        try
        {
            Object created = factory.create(eClass, v8Project);
            if (created instanceof MdObject)
            {
                MdObject obj = (MdObject) created;
                if (obj.getUuid() == null)
                {
                    obj.setUuid(UUID.randomUUID());
                }
                return CreationOutcome.created(obj);
            }
            return CreationOutcome.factoryFailed("MdObjectFactory.create(" + typeName //$NON-NLS-1$
                + ") answered " + (created == null ? "no object" //$NON-NLS-1$ //$NON-NLS-2$
                    : created.getClass().getName()) + " instead of a metadata object"); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            Activator.logWarning("MdObjectFactory.create(" + typeName //$NON-NLS-1$
                + ") failed: " + e.getMessage()); //$NON-NLS-1$
            return CreationOutcome.factoryFailed("MdObjectFactory.create(" + typeName //$NON-NLS-1$
                + ") failed: " + e.getMessage()); //$NON-NLS-1$
        }
    }

    /**
     * Fills the wizard's input-by-string references on a new, attached catalog or document.
     * Other kinds and an already populated list are left unchanged.
     *
     * @param object the new top object, after attachment in the creating BM transaction
     * @throws IllegalStateException when the metadata factory is unavailable
     */
    public static void fillDefaultInputByString(MdObject object)
    {
        if (!(object instanceof Catalog) && !(object instanceof Document))
        {
            return;
        }
        if (!((BasicDbObject)object).getInputByString().isEmpty())
        {
            return;
        }
        IModelObjectFactory factory = modelObjectFactory();
        if (factory == null)
        {
            throw new IllegalStateException("MdObjectFactory is unavailable for inputByString defaults."); //$NON-NLS-1$
        }
        // The reference updater requires the engine and FQN assigned by attachTopObject.
        factory.fillDefaultReferences(object);
    }

    /**
     * Replaces a new object's input-by-string list with exactly the requested fields.
     * Empty or partially unresolved requests fail inside the creating transaction.
     *
     * @param object the attached object whose fields can be resolved
     * @param fqn the object's fully qualified name
     * @param names comma-separated field names
     * @param project the owning workspace project
     * @throws IllegalArgumentException when any requested field cannot be applied
     */
    public static void applyCreatedInputByString(MdObject object, String fqn, String names, IProject project)
    {
        if (object instanceof BasicDbObject && ((BasicDbObject)object).getFields().isEmpty())
        {
            applyInitialInputByString((BasicDbObject)object, fqn, names);
            return;
        }
        List<String> resolved = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        List<String> diagnostics = new ArrayList<>();
        String refused = BmDefinedTypeHelper.applyInputByString(object, fqn, names, project,
            resolved, unresolved, diagnostics);
        if (refused != null || !unresolved.isEmpty())
        {
            throw new IllegalArgumentException((refused != null ? refused
                : "inputByString: unresolved fields " + unresolved) + " Nothing was created."); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Selects fields from the initializer's references before derived fields are built.
     * No new URI is constructed and a reference to another owner is not accepted.
     *
     * @param object the new database object whose derived fields are still empty
     * @param fqn the attached object's address
     * @param names comma-separated names of the requested fields
     * @throws IllegalArgumentException when the whole requested list cannot be resolved
     */
    private static void applyInitialInputByString(BasicDbObject object, String fqn, String names)
    {
        Map<String, Field> available = new LinkedHashMap<>();
        for (Field field : object.getInputByString())
        {
            String id = null;
            if (field.eIsProxy())
            {
                URI uri = ((InternalEObject)field).eProxyURI();
                if (uri != null && BmUriUtil.isBmUri(uri) && fqn.equals(BmUriUtil.extractTopObjectFqn(uri)))
                {
                    String path = BmUriUtil.extractContainmentPath(uri);
                    if (path != null && path.startsWith("/fields:")) //$NON-NLS-1$
                    {
                        id = BmUriUtil.decodeCollectionItemId(path.substring("/fields:".length())); //$NON-NLS-1$
                    }
                }
            }
            else
            {
                id = field.getFieldId();
            }
            if (id != null)
            {
                available.put(id, field);
            }
        }
        List<Field> selected = new ArrayList<>();
        for (String part : (names == null ? "" : names).split(",")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String name = part.trim();
            if (name.isEmpty())
            {
                continue;
            }
            Field match = available.entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(name)
                    || entry.getKey().substring(entry.getKey().lastIndexOf(':') + 1).equalsIgnoreCase(name))
                .map(Map.Entry::getValue).findFirst().orElse(null);
            if (match == null)
            {
                throw new IllegalArgumentException("inputByString: field '" + name //$NON-NLS-1$
                    + "' is unavailable; initial fields: " + available.keySet() + ". Nothing was created."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            selected.add(match);
        }
        if (selected.isEmpty())
        {
            throw new IllegalArgumentException("inputByString: give at least one field. Nothing was created."); //$NON-NLS-1$
        }
        object.getInputByString().clear();
        object.getInputByString().addAll(selected);
    }

    /**
     * Creates a child metadata object - a recalculation, an enumeration value, a service
     * method - through the project-aware factory, and through the raw factory when that
     * factory cannot run.
     *
     * @param typeName English bare type name, e.g. {@code "EnumValue"}.
     * @param v8Project project whose version the defaults are taken from; may be
     *     {@code null}, which makes the factory unrunnable.
     * @param defaultsLost told the warning when the object came from the raw factory
     *     because the project-aware one was unreachable or failed; may be {@code null}.
     * @return the object, or {@code null} when the type does not resolve.
     */
    public static MdObject createChildObject(String typeName, IV8Project v8Project,
        Consumer<String> defaultsLost)
    {
        CreationOutcome creation = createInitializedObjectWithReason(typeName, v8Project);
        MdObject created = creation.getObject();
        if (created != null)
        {
            return created;
        }
        created = createGenericObject(typeName);
        if (created != null && creation.isFactoryFailure() && defaultsLost != null)
        {
            defaultsLost.accept(creation.getDefaultsWarning());
        }
        return created;
    }

    /**
     * The V8 project of a workspace project.
     *
     * @param project the project; may be {@code null}.
     * @return the V8 project, or {@code null} when there is no project manager or it
     *     does not know the project.
     */
    public static IV8Project v8ProjectOf(IProject project)
    {
        Activator activator = Activator.getDefault();
        IV8ProjectManager manager = activator != null ? activator.getV8ProjectManager() : null;
        return manager != null && project != null ? manager.getProject(project) : null;
    }

    /**
     * Stands in for the factory lookup while a test drives the routes on which the
     * service is missing or the factory throws. {@code null} outside tests, and the
     * lookup below asks the service registry then.
     */
    private static Supplier<IModelObjectFactory> factorySupplier;

    /**
     * Sets the factory lookup {@link #modelObjectFactory()} answers with, in place of
     * the service registry.
     *
     * <p>Package-visible on purpose: the test in this package is the only caller, and
     * a running runtime keeps resolving the published service.
     *
     * @param supplier the lookup to use, or {@code null} to go back to the registry.
     */
    static void setFactorySupplier(Supplier<IModelObjectFactory> supplier)
    {
        factorySupplier = supplier;
    }

    /**
     * The metadata model object factory EDT publishes for the application model.
     *
     * <p>Taken by service name because {@code IModelObjectFactory} is registered
     * by several bundles - the metadata model, forms, graphical schemes and the
     * core - and an unfiltered {@code ServiceAccess.get} refuses to choose
     * between them. The name is the one {@code MdPlugin} registers itself under.
     *
     * @return the factory, or {@code null} when no such service is registered.
     * @throws RuntimeException when the registry holds more than one match and
     *     cannot choose between them.
     */
    private static IModelObjectFactory modelObjectFactory()
    {
        Supplier<IModelObjectFactory> supplier = factorySupplier;
        if (supplier != null)
        {
            return supplier.get();
        }
        return ServiceAccess.get(IModelObjectFactory.class,
            ServiceProperties.SERVICE_NAME, MD_OBJECT_FACTORY_SERVICE);
    }

    /**
     * What a creation through the project-aware factory produced, and why it produced
     * nothing when it did not.
     *
     * <p>The failures are told apart because they mean different things to a caller:
     * an unresolvable type is a name to correct, while an unreachable or failing
     * factory is a runtime on which the wizard's initializers did not run - and any
     * object the caller then builds through the raw factory carries none of the
     * per-type defaults a wizard-created {@code .mdo} holds.
     */
    public static final class CreationOutcome
    {
        /**
         * How the creation ended.
         */
        public enum Status
        {
            /** The object came from the project-aware factory. */
            CREATED,
            /** No usable EClass: the name is unknown, abstract or an interface. */
            TYPE_UNRESOLVED,
            /** No metadata model object factory is registered on this runtime. */
            FACTORY_UNAVAILABLE,
            /** The factory was reached and threw, or answered with something else. */
            FACTORY_FAILED
        }

        private final MdObject object;
        private final Status status;
        private final String reason;

        /**
         * @param object the created object, or {@code null} when nothing was created.
         * @param status how the creation ended.
         * @param reason why nothing was created, or {@code null} when the factory produced
         *     the object.
         */
        private CreationOutcome(MdObject object, Status status, String reason)
        {
            this.object = object;
            this.status = status;
            this.reason = reason;
        }

        /**
         * @return the created object, or {@code null} when nothing was created.
         */
        public MdObject getObject()
        {
            return object;
        }

        /**
         * @return how the creation ended.
         */
        public Status getStatus()
        {
            return status;
        }

        /**
         * Whether the initialized route did not run because the factory was unreachable
         * or failed - the case in which the raw fallback loses the wizard defaults.
         *
         * @return {@code true} for an unavailable or failing factory, {@code false} for
         *     a created object and for a type that does not resolve.
         */
        public boolean isFactoryFailure()
        {
            return status == Status.FACTORY_UNAVAILABLE || status == Status.FACTORY_FAILED;
        }

        /**
         * @return why nothing was created, in the words the caller reports, or
         *     {@code null} when the factory produced the object.
         */
        public String getReason()
        {
            return reason;
        }

        /**
         * The sentence a creating operation answers with when it had to fall back to the
         * raw factory: what the object is missing, and why the initialized route did not
         * run.
         *
         * @return the warning, or {@code null} when none is due - the object came from the
         *     factory, or the type does not resolve and the call is refused instead.
         */
        public String getDefaultsWarning()
        {
            if (!isFactoryFailure())
            {
                return null;
            }
            return "Created without the EDT wizard defaults (level count, code length, " //$NON-NLS-1$
                + "standard commands, produced types): " + reason; //$NON-NLS-1$
        }

        /**
         * @param object the object the factory produced.
         * @return the outcome of a creation that went through the factory.
         */
        private static CreationOutcome created(MdObject object)
        {
            return new CreationOutcome(object, Status.CREATED, null);
        }

        /**
         * @param reason why the name has no usable EClass.
         * @return the outcome of a name this runtime cannot turn into a metadata type.
         */
        private static CreationOutcome typeUnresolved(String reason)
        {
            return new CreationOutcome(null, Status.TYPE_UNRESOLVED, reason);
        }

        /**
         * @param reason why the factory could not be reached.
         * @return the outcome of a runtime without a usable metadata model object factory.
         */
        private static CreationOutcome factoryUnavailable(String reason)
        {
            return new CreationOutcome(null, Status.FACTORY_UNAVAILABLE, reason);
        }

        /**
         * @param reason what the factory did instead of answering an object.
         * @return the outcome of a factory that was reached and failed.
         */
        private static CreationOutcome factoryFailed(String reason)
        {
            return new CreationOutcome(null, Status.FACTORY_FAILED, reason);
        }
    }

    /**
     * Resolves the EClass of a bare English metadata type name through
     * {@code MdClassPackage.eINSTANCE.get<typeName>()}.
     *
     * @param typeName English bare type name, e.g. {@code "Catalog"}.
     * @return the EClass, or {@code null} when the name has no package getter.
     */
    private static EClass resolveMdEClass(String typeName)
    {
        if (typeName == null || typeName.isEmpty())
        {
            return null;
        }
        try
        {
            Method getter = MdClassPackage.class.getMethod("get" + typeName); //$NON-NLS-1$
            Object lookup = getter.invoke(MdClassPackage.eINSTANCE);
            if (lookup instanceof EClass)
            {
                return (EClass) lookup;
            }
        }
        catch (NoSuchMethodException nsme)
        {
            return null;
        }
        catch (Exception e)
        {
            Activator.logWarning("EClass lookup for " + typeName //$NON-NLS-1$
                + " failed: " + e.getMessage()); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Creates a child metadata object (Attribute, TabularSection, Form,
     * Command, Predefined, PredefinedItem, Dimension, Resource, ContentItem)
     * inside the given owner.
     *
     * <p>EDT 2026.1 has NO generic {@code createAttribute()} /
     * {@code createForm()} / etc. - those names exist only as type-specific
     * methods like {@code createCatalogAttribute()} or
     * {@code createInformationRegisterForm()}. This method dispatches to the
     * correct one based on the owner's EClass.
     *
     * <p>Strategy:
     * <ol>
     *   <li>{@code create<owner.eClass().getName()><kind>()} -
     *       e.g. owner=Catalog + kind=Attribute -> {@code createCatalogAttribute()}.</li>
     *   <li>{@code create<kind>()} - generic fallback for kinds that DO have a
     *       generic method (e.g. {@code createTemplate}, {@code createTabularSectionAttribute}).</li>
     *   <li>{@code MdClassFactory.eINSTANCE.create(eClass)} via
     *       {@code MdClassPackage.eINSTANCE.get<typeName>()} - tried for both
     *       the type-specific name and the bare kind name.</li>
     * </ol>
     *
     * <p>Special case: a {@code TabularSection} owner. The attribute under a
     * standard tabular section uses the generic
     * {@code createTabularSectionAttribute()}; DataProcessor and Report have
     * their own subclasses ({@code createDataProcessorTabularSectionAttribute},
     * {@code createReportTabularSectionAttribute}).
     */
    public static MdObject createOwnerScopedObject(MdObject owner, String kind)
    {
        if (owner == null || kind == null || kind.isEmpty())
        {
            return null;
        }
        String ownerType = owner.eClass().getName();

        // TabularSection-attribute special case: dispatch by the TS subclass.
        if ("Attribute".equals(kind) && ownerType.endsWith("TabularSection")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            // DataProcessorTabularSection / ReportTabularSection MUST use their
            // own concrete subclasses - falling back to the generic
            // TabularSectionAttribute would corrupt the BM model on persist.
            if ("DataProcessorTabularSection".equals(ownerType) //$NON-NLS-1$
                || "ReportTabularSection".equals(ownerType)) //$NON-NLS-1$
            {
                MdObject obj = createViaFactory("create" + ownerType + "Attribute"); //$NON-NLS-1$ //$NON-NLS-2$
                if (obj != null)
                {
                    return obj;
                }
                obj = createViaPackage(ownerType + "Attribute"); //$NON-NLS-1$
                // Do NOT fall through to generic createTabularSectionAttribute
                // - DP/Report tabular sections require the concrete subclass.
                return obj;
            }
            // Catalog/Document/etc. tabular sections share generic TabularSectionAttribute
            MdObject obj = createViaFactory("createTabularSectionAttribute"); //$NON-NLS-1$
            if (obj != null)
            {
                return obj;
            }
            return createViaPackage("TabularSectionAttribute"); //$NON-NLS-1$
        }

        // External-object roots reuse the DataProcessor/Report child factories:
        // ExternalDataProcessor.getAttributes() is EList<DataProcessorAttribute>,
        // ExternalReport.getForms() is EList<ReportForm>, etc. The concrete child
        // classes drop the "External" prefix, so the factory is
        // create<DataProcessor|Report><kind>, not create<ownerType><kind>. Template
        // is generic for both (createTemplate) and falls through to Strategy 2.
        String factoryOwnerType = ownerType;
        if ("ExternalDataProcessor".equals(ownerType)) //$NON-NLS-1$
        {
            factoryOwnerType = "DataProcessor"; //$NON-NLS-1$
        }
        else if ("ExternalReport".equals(ownerType)) //$NON-NLS-1$
        {
            factoryOwnerType = "Report"; //$NON-NLS-1$
        }

        // Strategy 1: type-specific factory (createCatalogAttribute, etc.)
        String typeSpecific = "create" + factoryOwnerType + kind; //$NON-NLS-1$
        MdObject obj = createViaFactory(typeSpecific);
        if (obj != null)
        {
            return obj;
        }
        // Strategy 2: generic factory (createTemplate, createTabularSectionAttribute, ...)
        obj = createViaFactory("create" + kind); //$NON-NLS-1$
        if (obj != null)
        {
            return obj;
        }
        // Strategy 3: EPackage lookup (type-specific then bare kind)
        obj = createViaPackage(factoryOwnerType + kind);
        if (obj != null)
        {
            return obj;
        }
        return createViaPackage(kind);
    }

    /**
     * Invokes a no-arg factory method on {@link MdClassFactory#eINSTANCE} via
     * reflection. Sets a fresh UUID on the returned object.
     *
     * @return new {@link MdObject} or {@code null} when the method is missing
     *     or fails to return an MdObject.
     */
    private static MdObject createViaFactory(String methodName)
    {
        try
        {
            Method m = MdClassFactory.class.getMethod(methodName);
            Object result = m.invoke(MdClassFactory.eINSTANCE);
            if (result instanceof MdObject)
            {
                MdObject created = (MdObject) result;
                created.setUuid(UUID.randomUUID());
                return created;
            }
        }
        catch (NoSuchMethodException nsme)
        {
            return null;
        }
        catch (Exception e)
        {
            Activator.logWarning("MdClassFactory." + methodName //$NON-NLS-1$
                + " failed: " + e.getMessage()); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Creates a metadata-model {@link org.eclipse.emf.ecore.EObject} of the
     * given type that is NOT an {@link MdObject} - e.g. a predefined-data
     * container ({@code CatalogPredefined}) or a predefined item
     * ({@code CatalogPredefinedItem}), which extend {@code Predefined} /
     * {@code PredefinedItem} rather than MdObject. Tries
     * {@code MdClassFactory.create<typeName>()} first, then the EClass path
     * ({@code MdClassPackage.get<typeName>()} + {@code MdClassFactory.create(EClass)}).
     * Unlike {@link #createGenericObject(String)} it does NOT set a UUID
     * (predefined items use {@code setId(UUID)}, a different feature) and returns
     * the raw object so the caller can populate it reflectively.
     *
     * @return the created EObject, or {@code null} when neither path resolves.
     */
    public static Object createMdClassEObject(String typeName)
    {
        if (typeName == null || typeName.isEmpty())
        {
            return null;
        }
        try
        {
            Method m = MdClassFactory.class.getMethod("create" + typeName); //$NON-NLS-1$
            Object res = m.invoke(MdClassFactory.eINSTANCE);
            if (res != null)
            {
                return res;
            }
        }
        catch (NoSuchMethodException nsme)
        {
            // fall through to the EClass path
        }
        catch (Exception e)
        {
            Activator.logWarning("createMdClassEObject create" + typeName //$NON-NLS-1$
                + " failed: " + e.getMessage()); //$NON-NLS-1$
        }
        try
        {
            Method getter = MdClassPackage.class.getMethod("get" + typeName); //$NON-NLS-1$
            Object lookup = getter.invoke(MdClassPackage.eINSTANCE);
            if (lookup instanceof EClass)
            {
                EClass eClass = (EClass) lookup;
                if (!eClass.isAbstract() && !eClass.isInterface())
                {
                    return MdClassFactory.eINSTANCE.create(eClass);
                }
            }
        }
        catch (NoSuchMethodException nsme)
        {
            return null;
        }
        catch (Exception e)
        {
            Activator.logWarning("createMdClassEObject EClass path for " + typeName //$NON-NLS-1$
                + " failed: " + e.getMessage()); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * EPackage-based fallback: looks up the EClass for {@code typeName} via
     * {@code MdClassPackage.eINSTANCE.get<typeName>()} and instantiates it
     * through {@code MdClassFactory.eINSTANCE.create(EClass)}.
     *
     * <p>This works even when the factory does not expose a no-arg
     * {@code create<typeName>()} method - which is the case for EDT runtimes
     * that only register the EClass but not a wrapper in the EFactory
     * interface.
     */
    private static MdObject createViaPackage(String typeName)
    {
        EClass eClass = resolveMdEClass(typeName);
        if (eClass == null)
        {
            return null;
        }
        // Distinguish abstract/interface EClasses (EFactory.create() throws
        // IllegalArgumentException on those) from genuine instantiation
        // failures - the caller might want to know the difference for picking
        // a more concrete subtype.
        if (eClass.isAbstract() || eClass.isInterface())
        {
            Activator.logWarning("createViaPackage(" + typeName //$NON-NLS-1$
                + ") - EClass is abstract/interface, cannot instantiate. " //$NON-NLS-1$
                + "Caller must use a concrete subtype."); //$NON-NLS-1$
            return null;
        }
        try
        {
            Object created = MdClassFactory.eINSTANCE.create(eClass);
            if (created instanceof MdObject)
            {
                MdObject result = (MdObject) created;
                result.setUuid(UUID.randomUUID());
                return result;
            }
        }
        catch (Exception e)
        {
            Activator.logWarning("createViaPackage(" + typeName //$NON-NLS-1$
                + ") - factory create failed: " + e.getMessage()); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Adds the given object to the configuration's collection for its type
     * (e.g. {@code config.getCatalogs()}).
     *
     * @return {@code true} when added.
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public static boolean addToConfiguration(Configuration config, MdObject obj)
    {
        if (config == null || obj == null)
        {
            return false;
        }
        String typeName = obj.eClass().getName();
        String collection = MetadataTypeCatalog.getConfigReferenceName(typeName);
        if (collection == null)
        {
            return false;
        }
        // collection is e.g. "catalogs" - the EMF getter is "getCatalogs"
        String getter = "get" + Character.toUpperCase(collection.charAt(0)) //$NON-NLS-1$
            + collection.substring(1);
        try
        {
            // Acronym collections do NOT capitalize cleanly from the camelCase
            // config-reference name: xdtoPackages -> getXDTOPackages,
            // wsReferences -> getWSReferences, httpServices -> getHTTPServices.
            // Try the exact getter first, then a case-insensitive match, so
            // create_object for XDTOPackage / WSReference / HTTPService actually
            // registers the object instead of silently failing to attach.
            Method m = findNoArgGetter(config, getter);
            if (m == null)
            {
                Activator.logWarning("addToConfiguration: Configuration has no getter '" //$NON-NLS-1$
                    + getter + "' (or case-insensitive match) for " + typeName); //$NON-NLS-1$
                return false;
            }
            Object list = m.invoke(config);
            if (list instanceof EList)
            {
                ((EList) list).add(obj);
                return true;
            }
        }
        catch (Exception e)
        {
            Activator.logWarning("addToConfiguration failed for " + typeName //$NON-NLS-1$
                + ": " + e.getMessage()); //$NON-NLS-1$
        }
        return false;
    }

    /**
     * Tells whether the configuration collection this type is created into holds
     * its members by containment. A contained member (a Language today) is
     * serialized inline in the configuration .mdo and joins the BM namespace the
     * moment it is added to the collection, so attaching it again as a top object
     * is rejected by the transaction service with "The object is already
     * attached". Reference-held collections (catalogs, subsystems, ...) answer
     * {@code false}: their members stay free top objects until an explicit
     * {@code IBmTransaction.attachTopObject} registers them.
     *
     * @param typeName English singular metadata type name, e.g. {@code "Language"}
     * @return {@code true} when the type joins the configuration as an inline
     *     contained child and must not be attached as a top object
     */
    public static boolean isInlineConfigurationChild(String typeName)
    {
        String collection = MetadataTypeCatalog.getConfigReferenceName(typeName);
        if (collection == null)
        {
            return false;
        }
        // The feature name casing does not always follow the catalog spelling
        // (xDTOPackages vs xdtoPackages), so the match is case-insensitive -
        // the same tolerance findNoArgGetter applies to the collection getter.
        for (EReference reference : MdClassPackage.eINSTANCE.getConfiguration().getEAllReferences())
        {
            if (reference.getName().equalsIgnoreCase(collection))
            {
                return reference.isContainment();
            }
        }
        return false;
    }

    /**
     * Finds a no-arg getter by name, falling back to a case-insensitive match.
     * EMF acronym collections (XDTOPackages / WSReferences / HTTPServices) have
     * getters whose casing does not match a naive capitalize of the camelCase
     * config-reference name, so the exact lookup misses them.
     */
    private static Method findNoArgGetter(Object target, String getterName)
    {
        try
        {
            return target.getClass().getMethod(getterName);
        }
        catch (NoSuchMethodException nsm)
        {
            for (Method m : target.getClass().getMethods())
            {
                if (m.getParameterCount() == 0 && m.getName().equalsIgnoreCase(getterName))
                {
                    return m;
                }
            }
            return null;
        }
    }

    /**
     * Sets a generic EMF-feature-backed property on an object via
     * {@code setXxx(...)} reflection. Returns {@code null} on success or an
     * error message.
     */
    public static String setProperty(EObject obj, String propertyName, Object value)
    {
        return setProperty(obj, propertyName, value, null);
    }

    /**
     * Project-aware variant of {@link #setProperty(EObject, String, Object)}:
     * {@code fillValue} on a reference-typed attribute resolves its enum value,
     * predefined item or empty reference against the project's configuration,
     * which needs the project the attribute lives in. Every other property
     * behaves exactly as in the project-less overload.
     *
     * @param project the owning project; may be {@code null}
     * @return {@code null} on success or an error message
     */
    public static String setProperty(EObject obj, String propertyName, Object value,
        org.eclipse.core.resources.IProject project)
    {
        if (obj == null || propertyName == null || propertyName.isEmpty())
        {
            return "owner and propertyName are required"; //$NON-NLS-1$
        }
        // fillValue is an mcore.Value EObject (not a scalar) whose subtype
        // depends on the attribute's own type - delegate to the defined-type
        // helper which builds the matching Value (Boolean / Number / String /
        // Date / Undefined / a ReferenceValue holding an enum value, a
        // predefined item or the type's EmptyRef). coerceValue cannot do this:
        // it sees only the setFillValue(Value) parameter type, not the
        // attribute's type.
        if ("fillValue".equalsIgnoreCase(propertyName)) //$NON-NLS-1$
        {
            return BmDefinedTypeHelper.applyFillValue(obj,
                value == null ? null : value.toString(), project);
        }
        String setter = "set" + Character.toUpperCase(propertyName.charAt(0)) //$NON-NLS-1$
            + propertyName.substring(1);
        for (Method m : obj.getClass().getMethods())
        {
            if (!setter.equals(m.getName()) || m.getParameterCount() != 1)
            {
                continue;
            }
            Class<?> paramType = m.getParameterTypes()[0];
            Object converted;
            try
            {
                converted = coerceValue(obj, value, paramType);
            }
            catch (IllegalArgumentException rejected)
            {
                // A number that does not parse, a boolean that is not one of the accepted
                // spellings, and an enum name the type does not have all throw here, before the
                // setter runs. The message names what was wrong. The catch after invoke is only
                // for a value the setter received and refused.
                return "Failed to set " + propertyName + ": " + rejected.getMessage(); //$NON-NLS-1$ //$NON-NLS-2$
            }
            try
            {
                if (converted == null && paramType.isPrimitive())
                {
                    // A primitive has no null. Passing one reaches the JDK as
                    // "Cannot invoke java.lang.Number.intValue() because the return value of
                    // sun.invoke.util.ValueConversions.primitiveConversion(...) is null" - a message
                    // about JDK internals, which reads as a defect in the model rather than as a
                    // value that was never supplied. Say which value is missing instead.
                    return "Cannot set " + propertyName + ": it takes a " //$NON-NLS-1$ //$NON-NLS-2$
                        + paramType.getName() + " and no value was supplied. Pass propertyValue."; //$NON-NLS-1$
                }
                if (converted == null && value != null)
                {
                    return compositeRefusal(propertyName, paramType);
                }
                m.invoke(obj, converted);
                return null;
            }
            catch (IllegalArgumentException typeMismatch)
            {
                // The setter took the value and the model refused it. Reaching the caller as
                // "argument type mismatch" - the JDK's own words - names neither the property nor
                // what it wanted, and reads as a defect rather than as a value of the wrong shape.
                return compositeRefusal(propertyName, m.getParameterTypes()[0]);
            }
            catch (Exception e)
            {
                return "Failed to set " + propertyName + ": " + e.getMessage(); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }

        // No setXxx() found. Localized properties (synonym, toolTip, explanation)
        // have no setter on the object - they are an EMap<lang,text> reached via
        // getXxx() (synonym is an EMF EMap, NOT a LocalString-with-setter). When
        // the getter yields such an EMap (or a LocalString whose getContent() is
        // one), fill it directly so set_object_property synonym=... works.
        String emapResult = setLocalizedEMapProperty(obj, propertyName, value);
        if (!NOT_AN_EMAP.equals(emapResult))
        {
            return emapResult; // null = success, or a concrete error message
        }
        return TextSuggest.propertyNotFound(propertyName, obj.eClass().getName(),
            settablePropertyNames(obj));
    }

    /**
     * Names the properties exposed as one-argument {@code setXxx(...)} setters on the
     * given object, decapitalized the way callers spell them ({@code setVisible} ->
     * {@code visible}). Shared by the object and the form-item write paths so a wrong
     * property name earns the same correction from both.
     *
     * @param target the object whose public methods are scanned, never <code>null</code>
     * @return the sorted set of settable property names, never <code>null</code>
     */
    public static java.util.SortedSet<String> settablePropertyNames(Object target)
    {
        java.util.TreeSet<String> settable = new java.util.TreeSet<>();
        for (Method setterMethod : target.getClass().getMethods())
        {
            if (setterMethod.getName().startsWith("set") && setterMethod.getName().length() > 3 //$NON-NLS-1$
                && setterMethod.getParameterCount() == 1)
            {
                settable.add(Character.toLowerCase(setterMethod.getName().charAt(3))
                    + setterMethod.getName().substring(4));
            }
        }
        return settable;
    }

    /** Sentinel: the property is not an EMap-backed localized string. */
    private static final String NOT_AN_EMAP = "notAnEMap"; //$NON-NLS-1$

    /**
     * Fills a localized {@code EMap<lang,text>} property (synonym / toolTip /
     * explanation) that has a getter but no setter. Returns {@code null} on
     * success, an error message on failure, or {@link #NOT_AN_EMAP} when the
     * property is not an EMap-backed string (so the caller can keep its
     * "not found" handling).
     */
    private static String setLocalizedEMapProperty(EObject obj, String propertyName, Object value)
    {
        String getter = "get" + Character.toUpperCase(propertyName.charAt(0)) //$NON-NLS-1$
            + propertyName.substring(1);
        try
        {
            Object holder = obj.getClass().getMethod(getter).invoke(obj);
            Object emapObj = holder;
            if (holder != null && !(holder instanceof org.eclipse.emf.common.util.EMap))
            {
                // LocalString wrapper exposes its EMap via getContent().
                try
                {
                    emapObj = holder.getClass().getMethod("getContent").invoke(holder); //$NON-NLS-1$
                }
                catch (NoSuchMethodException noContent)
                {
                    emapObj = null;
                }
            }
            if (emapObj instanceof org.eclipse.emf.common.util.EMap)
            {
                @SuppressWarnings("unchecked")
                org.eclipse.emf.common.util.EMap<String, String> emap =
                    (org.eclipse.emf.common.util.EMap<String, String>) emapObj;
                // The configuration's own default language. Written under a language the
                // configuration does not declare, a synonym is stored where nothing reads it and
                // the object shows an empty synonym while the write reported success.
                emap.put(DefaultLanguage.codeFor(obj), value == null ? "" : value.toString()); //$NON-NLS-1$
                return null;
            }
        }
        catch (NoSuchMethodException noGetter)
        {
            // No getter at all -> not an EMap-backed property. Let the caller
            // fall back to its "property not found" message.
            return NOT_AN_EMAP;
        }
        catch (Exception e)
        {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            return "Failed to set " + propertyName + " (localized): " + cause.getMessage(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return NOT_AN_EMAP;
    }

    /**
     * Best-effort coercion from a String parameter value to the EMF setter's
     * expected primitive / boxed type. Other types are passed through.
     *
     * @param owner the object being written, which names the configuration whose default language
     *            a localized string is stored under; may be <code>null</code>.
     * @param value what the caller gave.
     * @param targetType what the setter takes.
     * @return the coerced value, or the value unchanged
     */
    private static Object coerceValue(EObject owner, Object value, Class<?> targetType)
    {
        if (value == null || targetType.isInstance(value))
        {
            return value;
        }
        String s = value.toString();
        if (targetType == String.class)
        {
            return s;
        }
        if (targetType == boolean.class || targetType == Boolean.class)
        {
            return Boolean.valueOf(BooleanLiteral.parse(s));
        }
        if (targetType == int.class || targetType == Integer.class)
        {
            return Integer.valueOf(s);
        }
        if (targetType == long.class || targetType == Long.class)
        {
            return Long.valueOf(s);
        }
        if (targetType.isEnum())
        {
            // EMF enums (TemplateType, FormType, RightType, ...) name their
            // Java literals in SCREAMING_SNAKE while exposing the BSL/UI name
            // ("SpreadsheetDocument") through getName()/getLiteral(). Enum.valueOf
            // searches Java names and fails on the human-readable form. EMF
            // generates a static get(String) that resolves the literal, so try
            // it first and fall back to Enum.valueOf for plain Java enums.
            try
            {
                Method getter = targetType.getMethod("get", String.class); //$NON-NLS-1$
                if (java.lang.reflect.Modifier.isStatic(getter.getModifiers())
                    && targetType.isAssignableFrom(getter.getReturnType()))
                {
                    Object resolved = getter.invoke(null, s);
                    if (resolved != null)
                    {
                        return resolved;
                    }
                    // Some EMF enums also expose getByName when name != literal.
                    try
                    {
                        Method byName = targetType.getMethod("getByName", String.class); //$NON-NLS-1$
                        if (java.lang.reflect.Modifier.isStatic(byName.getModifiers())
                            && targetType.isAssignableFrom(byName.getReturnType()))
                        {
                            Object byNameResolved = byName.invoke(null, s);
                            if (byNameResolved != null)
                            {
                                return byNameResolved;
                            }
                        }
                    }
                    catch (NoSuchMethodException ignored)
                    {
                        // not an EMF enum with getByName, drop through
                    }
                }
            }
            catch (NoSuchMethodException ignored)
            {
                // plain Java enum, fall through to Enum.valueOf
            }
            catch (Exception emfLookupEx)
            {
                // reflective failure: surface the original Enum.valueOf path
                // so the caller still sees a recognisable error message.
            }
            try
            {
                @SuppressWarnings({ "rawtypes", "unchecked" })
                Object e = Enum.valueOf((Class<Enum>) targetType, s);
                return e;
            }
            catch (IllegalArgumentException badEnum)
            {
                // Enum.valueOf rejects the human-readable literal with a bare
                // "No enum constant X.Y" and no valid list. Surface the enum's
                // literals (EMF getLiteral / getName when present, else the Java
                // constant name) so the caller can self-correct in one round-trip.
                throw new IllegalArgumentException(TextSuggest.invalidValue(
                    "enum value", s, enumLiterals(targetType))); //$NON-NLS-1$
            }
        }
        // 1.43.x: wrap raw String into a LocalString EObject when the setter
        // expects one (synonym / tooltip / ...). Without this branch every
        // localised-string property fails with IllegalArgumentException because
        // the reflective setter only accepts LocalString, never a plain String.
        if (isLocalStringType(targetType))
        {
            Object localString = createLocalString(s, DefaultLanguage.codeFor(owner));
            if (localString != null)
            {
                return localString;
            }
        }
        Object formReference = resolveFormReference(owner, s, targetType);
        if (formReference != null)
        {
            return formReference;
        }
        return value;
    }

    /**
     * Whether a setter parameter type is a form type the given form fits.
     * <p>
     * A form is an {@code EObject}, so a setter that takes any {@code EObject} would accept one too;
     * such a property is not a form reference, and text written to it is not a form's name. The
     * parameter has to be the model's form interface or one of its per-purpose subtypes.
     * </p>
     *
     * @param targetType what the setter takes
     * @param form one of the owner's forms
     * @return <code>true</code> when the setter takes a form and this form is one it takes
     */
    static boolean takesAForm(Class<?> targetType, EObject form)
    {
        if (targetType == null || form == null || !targetType.isInstance(form))
        {
            return false;
        }
        Class<?> formBase = interfaceNamed(form.getClass(), "BasicForm"); //$NON-NLS-1$
        return formBase != null && formBase.isAssignableFrom(targetType);
    }

    /**
     * Finds an interface by its simple name among everything a class implements.
     *
     * @param type the class to look through, with its superclasses and their interfaces
     * @param simpleName the interface's simple name
     * @return the interface, or <code>null</code> when the class implements none by that name
     */
    private static Class<?> interfaceNamed(Class<?> type, String simpleName)
    {
        for (Class<?> current = type; current != null; current = current.getSuperclass())
        {
            for (Class<?> declared : current.getInterfaces())
            {
                Class<?> found = interfaceNamedAmong(declared, simpleName);
                if (found != null)
                {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * Finds an interface by its simple name in one interface and everything it extends.
     *
     * @param candidate the interface to look at first
     * @param simpleName the interface's simple name
     * @return the interface, or <code>null</code> when neither it nor a parent carries that name
     */
    private static Class<?> interfaceNamedAmong(Class<?> candidate, String simpleName)
    {
        if (candidate.getSimpleName().equals(simpleName))
        {
            return candidate;
        }
        for (Class<?> parent : candidate.getInterfaces())
        {
            Class<?> found = interfaceNamedAmong(parent, simpleName);
            if (found != null)
            {
                return found;
            }
        }
        return null;
    }

    /**
     * Resolves text that names one of the owner's forms into the form object a reference setter
     * takes.
     * <p>
     * The default-form slots hold a form, not a scalar: {@code setDefaultForm(BasicForm)} on a data
     * processor or report, {@code setDefaultObjectForm(CatalogForm)} and its siblings on the types
     * that keep one slot per purpose. With only text to pass, no operation could change one - the
     * write reached the setter and came back as a refusal about a composite value. The text is the
     * form's name or its address ({@code DataProcessor.Обработка.Form.Форма}); a name the owner does
     * not declare, and an address naming another owner's form, are refused with the forms this owner
     * has, so the caller corrects it in one round trip.
     * </p>
     *
     * @param owner the object being written
     * @param text what the caller gave
     * @param targetType what the setter takes
     * @return the form to pass to the setter, or <code>null</code> when this is not a form reference
     */
    private static Object resolveFormReference(EObject owner, String text, Class<?> targetType)
    {
        if (owner == null || text == null || text.isEmpty())
        {
            return null;
        }
        EList<? extends EObject> forms = getChildListByKind(owner, "Form"); //$NON-NLS-1$
        // The parameter type decides: an owner holds forms whatever the property is, and only a
        // setter that takes one of them is a reference to resolve. Comparing against the owner's
        // first form covers the per-purpose types without naming any of them - the plugin does not
        // compile against them.
        if (forms == null || forms.isEmpty() || !takesAForm(targetType, forms.get(0)))
        {
            return null;
        }
        String name = text;
        int lastDot = text.lastIndexOf('.');
        if (lastDot >= 0)
        {
            name = addressesOneOfTheseForms(owner, text) ? text.substring(lastDot + 1) : null;
        }
        EObject form = name == null ? null : findChildByNameReflective(forms, name);
        if (form != null)
        {
            return form;
        }
        List<String> names = new ArrayList<>();
        for (EObject child : forms)
        {
            String childName = eObjectName(child);
            if (childName != null)
            {
                names.add(childName);
            }
        }
        throw new IllegalArgumentException(TextSuggest.invalidValue("form", text, names)); //$NON-NLS-1$
    }

    /**
     * Tells whether a form address names a form of this owner: the address ends in a form kind and
     * a name, and the part before them is the owner's own address.
     *
     * @param owner the object being written
     * @param address the address the caller wrote
     * @return true when the address is one of this owner's form addresses
     */
    private static boolean addressesOneOfTheseForms(EObject owner, String address)
    {
        String[] segments = address.split("\\."); //$NON-NLS-1$
        if (segments.length < 3 || !"Form".equals(canonicalChildKind(segments[segments.length - 2]))) //$NON-NLS-1$
        {
            return false;
        }
        String ownerName = eObjectName(owner);
        if (ownerName == null)
        {
            return false;
        }
        StringBuilder prefix = new StringBuilder();
        for (int i = 0; i < segments.length - 2; i++)
        {
            prefix.append(i == 0 ? "" : ".").append(segments[i]); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String ownerAddress = owner.eClass().getName() + "." + ownerName; //$NON-NLS-1$
        return MetadataTypeCatalog.normalizeFqn(prefix.toString()).equalsIgnoreCase(ownerAddress);
    }

    /**
     * Collects the human-readable literals of an enum type for diagnostic
     * listing: prefers the EMF {@code getLiteral()}, then {@code getName()},
     * falling back to the Java constant {@code name()} for plain enums. Used
     * by {@link #coerceValue} to turn a bare "No enum constant X.Y" into a
     * self-correcting "Invalid enum value 'Y'. Did you mean ...? Valid: ...".
     */
    private static List<String> enumLiterals(Class<?> targetType)
    {
        Object[] consts = targetType.getEnumConstants();
        if (consts == null || consts.length == 0)
        {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<>(consts.length);
        for (Object c : consts)
        {
            String lit = reflectiveEnumLabel(c, "getLiteral"); //$NON-NLS-1$
            if (lit == null)
            {
                lit = reflectiveEnumLabel(c, "getName"); //$NON-NLS-1$
            }
            if (lit == null)
            {
                lit = ((Enum<?>) c).name();
            }
            out.add(lit);
        }
        return out;
    }

    /** Invokes a no-arg String getter on an enum constant; null on any failure. */
    private static String reflectiveEnumLabel(Object enumConstant, String getter)
    {
        try
        {
            Method m = enumConstant.getClass().getMethod(getter);
            Object v = m.invoke(enumConstant);
            if (v instanceof String && !((String) v).isEmpty())
            {
                return (String) v;
            }
        }
        catch (Exception ignored)
        {
            // not an EMF enum with this getter
        }
        return null;
    }

    private static boolean isLocalStringType(Class<?> targetType)
    {
        if (targetType == null)
        {
            return false;
        }
        // EDT exposes LocalString through com._1c.g5.v8.dt.mcore.LocalString.
        // Match by full class name so we do not introduce a compile-time
        // dependency from BmObjectHelper to the EDT mcore package (the
        // existing helpers stay reflection-only for the same reason). Exact
        // FQN only - a fuzzy endsWith(".LocalString") would also match
        // unrelated classes from third-party packages, leading to confusing
        // IllegalArgumentException downstream.
        return "com._1c.g5.v8.dt.mcore.LocalString".equals(targetType.getName()); //$NON-NLS-1$
    }

    /**
     * Builds a LocalString EObject through reflection and seeds it with the
     * given text under the requested language code (defaults to {@code ru}).
     * Returns {@code null} when McoreFactory is unavailable on the runtime -
     * the caller falls back to passing the raw String, which lets reflection
     * surface a meaningful "argument type mismatch" error rather than silently
     * succeeding without setting the property.
     */
    private static Object createLocalString(String text, String lang)
    {
        if (text == null)
        {
            return null;
        }
        try
        {
            Class<?> factoryCls = null;
            try
            {
                factoryCls = Class.forName("com._1c.g5.v8.dt.mcore.McoreFactory"); //$NON-NLS-1$
            }
            catch (ClassNotFoundException ignored)
            {
                // Try the alternative capitalisation seen in some EDT builds.
            }
            if (factoryCls == null)
            {
                try
                {
                    factoryCls = Class.forName("com._1c.g5.v8.dt.mcore.MCoreFactory"); //$NON-NLS-1$
                }
                catch (ClassNotFoundException ignored)
                {
                    // Neither spelling of the factory resolving means this EDT has no mcore
                    // factory at all - nothing to build a LocalString with, and the caller
                    // falls back to the raw String.
                    return null;
                }
            }
            Object factory = factoryCls.getField("eINSTANCE").get(null); //$NON-NLS-1$
            Object localString = factory.getClass().getMethod("createLocalString") //$NON-NLS-1$
                .invoke(factory);
            if (localString == null)
            {
                return null;
            }
            Object content = localString.getClass().getMethod("getContent") //$NON-NLS-1$
                .invoke(localString);
            if (!(content instanceof Map))
            {
                // Unexpected shape: return null so the caller falls back to
                // passing the raw String, which surfaces a meaningful
                // "argument type mismatch" rather than silently writing an
                // empty LocalString to the property.
                return null;
            }
            @SuppressWarnings("unchecked")
            Map<Object, Object> contentMap = (Map<Object, Object>) content;
            contentMap.put(lang != null && !lang.isEmpty() ? lang : DefaultLanguage.FALLBACK,
                text);
            return localString;
        }
        catch (Exception ignored)
        {
            // Measured 2026-08-18 against the mcore bundle: McoreFactory carries 78
            // create* methods and createLocalString is NOT among them, and the jar has
            // no LocalString class either. This branch therefore never succeeds - it
            // always lands here and the caller passes the raw String instead. Kept
            // rather than deleted because removing it is a product decision that has
            // been deferred; the measurement is recorded so nobody repeats it.
            return null;
        }
    }

    /**
     * Returns the {@code getAttributes()} list reflectively, or {@code null}
     * when the type does not carry one.
     */
    @SuppressWarnings("unchecked")
    public static EList<MdObject> getAttributes(MdObject owner)
    {
        try
        {
            Method m = owner.getClass().getMethod("getAttributes"); //$NON-NLS-1$
            Object result = m.invoke(owner);
            if (result instanceof EList)
            {
                return (EList<MdObject>) result;
            }
        }
        catch (Exception ignored)
        {
            // type does not expose getAttributes()
        }
        return null;
    }

    /**
     * Returns the {@code getTabularSections()} list reflectively, or {@code null}
     * when the type does not carry one.
     */
    @SuppressWarnings("unchecked")
    public static EList<MdObject> getTabularSections(MdObject owner)
    {
        try
        {
            Method m = owner.getClass().getMethod("getTabularSections"); //$NON-NLS-1$
            Object result = m.invoke(owner);
            if (result instanceof EList)
            {
                return (EList<MdObject>) result;
            }
        }
        catch (Exception ignored)
        {
            // type does not expose getTabularSections()
        }
        return null;
    }

    /**
     * Looks up a child by case-insensitive name in the given list.
     */
    public static MdObject findByName(EList<? extends MdObject> list, String name)
    {
        if (list == null || name == null)
        {
            return null;
        }
        for (MdObject child : list)
        {
            if (name.equalsIgnoreCase(child.getName()))
            {
                return child;
            }
        }
        return null;
    }

    /**
     * Maps a child-FQN kind segment to its containment-list getter on the
     * parent metadata object. Accepts the English kind name and the Russian
     * aliases used in FQNs / adopt_child. Returns {@code null} for an unknown
     * kind (the caller then treats the FQN as a plain top-object FQN).
     *
     * @param kind the kind segment (e.g. {@code Attribute} / {@code Реквизит})
     * @return the getter name (e.g. {@code getAttributes}) or {@code null}
     */
    public static String childKindGetter(String kind)
    {
        return kind == null ? null : CHILD_KIND_GETTERS.get(kind.toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * The English kind a child-address segment names, in the spelling an FQN stores.
     *
     * @param kind the segment as a caller wrote it ({@code Attribute}, {@code Реквизит},
     *        {@code urltemplate}); may be {@code null}
     * @return the English kind ({@code StandardAttribute}, {@code URLTemplate}), or {@code null}
     *         when the segment names no child collection
     */
    public static String canonicalChildKind(String kind)
    {
        if (kind == null)
        {
            return null;
        }
        return CANONICAL_BY_SPELLING.get(kind.toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * Filled while {@link #CHILD_KIND_GETTERS} is built, so the walk and the address list cannot
     * drift apart. Not published: {@link #CHILD_COLLECTION_KINDS} is the copy callers see.
     */
    private static final List<String> CANONICAL_CHILD_KINDS = new ArrayList<>();

    /**
     * The Russian spelling of each canonical kind, filled by the same {@link #put} that fills the
     * getter map - a reverse view of the one table, not a second one. Declared before the getter
     * map's initializer so {@code put} finds it built.
     */
    private static final Map<String, String> RUSSIAN_KIND_BY_CANONICAL = new HashMap<>();

    /**
     * Every spelling of a child kind, lower case, to the English kind an address stores
     * ({@code standardattribute} to {@code StandardAttribute}). Filled by the same {@link #put}.
     */
    private static final Map<String, String> CANONICAL_BY_SPELLING = new HashMap<>();

    /**
     * Every child kind an address or a borrow may name, in either language, and the getter that
     * returns that collection.
     * <p>
     * One list, because there were two and they had drifted: the one used for addresses knew
     * accounting flags, enum values, addressing attributes, columns and standard attributes and not
     * forms, templates or the children of a service; the one used for borrowing into an extension
     * knew the other half. Whichever kind a list happened to lack came back as no such child.
     * </p>
     * <p>
     * Keyed in lower case and asked in lower case: the kind arrives from a caller, who writes it as
     * they please - Attribute, attribute, РЕКВИЗИТ.
     * </p>
     */
    private static final Map<String, String> CHILD_KIND_GETTERS = buildChildKindGetters();

    /** The canonical English kind of each collection, in walk order. */
    private static final List<String> CHILD_COLLECTION_KINDS =
        java.util.Collections.unmodifiableList(new ArrayList<>(CANONICAL_CHILD_KINDS));

    /**
     * Builds the child-kind map and records each canonical English name as it goes.
     *
     * @return kind in lower case to the getter of its collection
     */
    private static Map<String, String> buildChildKindGetters()
    {
        Map<String, String> kinds = new HashMap<>();
        put(kinds, "getAttributes", "Attribute", "attribute", "реквизит"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        put(kinds, "getTabularSections", "TabularSection", "tabularsection", "табличнаячасть"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        put(kinds, "getDimensions", "Dimension", "dimension", "измерение"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        put(kinds, "getResources", "Resource", "resource", "ресурс"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        put(kinds, "getAccountingFlags", "AccountingFlag", "accountingflag", "признакучета"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        put(kinds, "getExtDimensionAccountingFlags", "ExtDimensionAccountingFlag", //$NON-NLS-1$ //$NON-NLS-2$
            "extdimensionaccountingflag", "признакучетасубконто"); //$NON-NLS-1$ //$NON-NLS-2$
        put(kinds, "getCommands", "Command", "command", "команда"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        put(kinds, "getEnumValues", "EnumValue", "enumvalue", "значениеперечисления"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        put(kinds, "getAddressingAttributes", "AddressingAttribute", "addressingattribute", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "реквизитадресации"); //$NON-NLS-1$
        put(kinds, "getColumns", "Column", "column", "графа"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        put(kinds, "getStandardAttributes", "StandardAttribute", "standardattribute", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "стандартныйреквизит"); //$NON-NLS-1$
        put(kinds, "getSubsystems", "Subsystem", "subsystem", "подсистема"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        put(kinds, "getForms", "Form", "form", "форма"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        put(kinds, "getTemplates", "Template", "template", "макет"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        put(kinds, "getUrlTemplates", "URLTemplate", "urltemplate", "шаблонurl"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        put(kinds, "getMethods", "Method", "method", "метод"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        put(kinds, "getOperations", "Operation", "operation", "операция"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        return kinds;
    }

    /**
     * Records one kind under its canonical English name and each spelling a caller may write.
     * The same spellings are recorded for {@link #canonicalChildKind(String)}.
     *
     * @param kinds the map being built
     * @param getter the getter of that collection
     * @param canonical the English kind a child address uses, as in {@code Attribute}
     * @param spellings the kind as a caller may write it, lower case
     */
    private static void put(Map<String, String> kinds, String getter, String canonical,
        String... spellings)
    {
        CANONICAL_CHILD_KINDS.add(canonical);
        kinds.put(canonical.toLowerCase(java.util.Locale.ROOT), getter);
        CANONICAL_BY_SPELLING.put(canonical.toLowerCase(java.util.Locale.ROOT), canonical);
        for (String spelling : spellings)
        {
            kinds.put(spelling, getter);
            CANONICAL_BY_SPELLING.put(spelling, canonical);
            // The one non-ASCII spelling is the Russian name the platform itself writes in full
            // names; recorded here so the reverse view needs no table of its own.
            if (!spelling.isEmpty() && spelling.codePointAt(0) > 0x7F)
            {
                RUSSIAN_KIND_BY_CANONICAL.putIfAbsent(canonical,
                    Character.toUpperCase(spelling.charAt(0)) + spelling.substring(1));
            }
        }
    }

    /**
     * The Russian name of a child kind as the platform writes it in a full name, capitalized the
     * way 1C capitalizes kind names ({@code Форма} for {@code Form}).
     *
     * @param canonicalKind the canonical English kind (e.g. {@code Form})
     * @return the capitalized Russian name, or the canonical kind itself when the table records no
     *         Russian spelling for it
     */
    public static String russianChildKindName(String canonicalKind)
    {
        String russian = canonicalKind == null ? null : RUSSIAN_KIND_BY_CANONICAL.get(canonicalKind);
        return russian != null ? russian : canonicalKind;
    }

    /**
     * The English kind of every containment collection, in the order a child walk visits them.
     * <p>
     * The same list {@link #childKindGetter} is built from. A kind an address can name is a kind
     * the walk visits, and a kind the list does not have - a module, a predefined item - is not
     * visited.
     * </p>
     *
     * @return the canonical English kinds
     */
    public static List<String> childCollectionKinds()
    {
        return CHILD_COLLECTION_KINDS;
    }

    /** {@code true} when the segment names a known child kind (see {@link #childKindGetter}). */
    public static boolean isChildKind(String segment)
    {
        return childKindGetter(segment) != null;
    }

    /**
     * Returns the containment list for a child kind reflectively (e.g.
     * {@code getAttributes()} / {@code getDimensions()}), or {@code null} when
     * the owner has no such collection.
     *
     * @param owner the parent metadata object
     * @param kind the child kind (English or Russian)
     * @return the EList, or {@code null}
     */
    @SuppressWarnings("unchecked")
    public static EList<? extends EObject> getChildListByKind(EObject owner, String kind)
    {
        String getter = childKindGetter(kind);
        if (getter == null || owner == null)
        {
            return null;
        }
        try
        {
            Object res = owner.getClass().getMethod(getter).invoke(owner);
            if (res instanceof EList)
            {
                // Children are EObjects; most are MdObject, but some (e.g.
                // StandardAttribute) extend only DataHistorySupport - so the
                // element type is EObject, not MdObject.
                return (EList<? extends EObject>) res;
            }
        }
        catch (Exception ignored)
        {
            // type does not expose this collection
        }
        return null;
    }

    /**
     * Where a walk over a child address stopped, when it stopped short of its last pair.
     * <p>
     * The writing variant answers a child or nothing, and nothing is all a writer needs: it
     * either has the child to write to or reports the whole address missing. A reader owes the
     * caller more. A kind the owner does not have, a kind that is not a kind, a misspelled name,
     * a standard attribute the platform provides but the model never stored - each is a different
     * sentence, and each carries the names the caller may have meant. This is that sentence, and
     * {@link #resolveChildReadOnly(EObject, String[], int, Version)} is what answers it.
     * </p>
     */
    public static final class ChildResolution
    {
        /** How the walk ended. */
        public enum Status
        {
            /** Every pair resolved; {@link #object} is the child the address names. */
            RESOLVED,
            /** A standard attribute the owner does not store; {@link #object} is the platform default. */
            DEFAULTS,
            /** The owner has the collection, and it holds no child of that name. */
            NOT_FOUND,
            /** A standard attribute is not stored, and the owner's standard fields could not be
             * read to tell whether the platform provides one. */
            UNVERIFIED,
            /** The kind segment names no collection this owner has - an unknown kind, or a kind
             * this kind of object does not carry. */
            NO_COLLECTION,
            /** The tail is not a whole number of (kind, name) pairs. */
            MALFORMED
        }

        /** How the walk ended; never <code>null</code>. */
        public final Status status;

        /** The child, for {@link Status#RESOLVED} and {@link Status#DEFAULTS}; else <code>null</code>. */
        public final EObject object;

        /** Every child the walk stepped through, the addressed one last; empty at the first pair. */
        public final List<EObject> path;

        /** The object the unresolved pair was looked up in; <code>null</code> when all resolved. */
        public final EObject owner;

        /** The unresolved kind segment as the caller wrote it; <code>null</code> when all resolved. */
        public final String kind;

        /** The unresolved name segment as the caller wrote it; <code>null</code> when all resolved. */
        public final String name;

        /** The names the collection holds, or the owner's standard fields; empty when nothing cheap is known. */
        public final List<String> available;

        ChildResolution(Status status, EObject object, List<EObject> path, EObject owner, String kind,
            String name, List<String> available)
        {
            this.status = status;
            this.object = object;
            this.path = Collections.unmodifiableList(new ArrayList<>(path));
            this.owner = owner;
            this.kind = kind;
            this.name = name;
            this.available = Collections.unmodifiableList(new ArrayList<>(available));
        }

        /** {@code true} when the walk reached a child, stored or not. */
        public boolean resolved()
        {
            return object != null;
        }
    }

    /**
     * Resolves a nested child metadata object from a child-FQN tail: walks
     * pairs of {@code (kind, name)} in {@code segments} starting at
     * {@code startIdx}, navigating containment lists from {@code top}. Supports
     * nested paths such as {@code TabularSection.T.Attribute.Y}. Returns
     * {@code null} when any segment fails to resolve.
     * <p>
     * This is the writing variant: a standard attribute the owner does not store yet is
     * materialized into the model so that a property can be set on it (see
     * {@link #materializeStandardAttribute(EObject, String)}). A caller that only reads wants
     * {@link #resolveChildReadOnly(EObject, String[], int, Version)}, which writes nothing and
     * says where the walk stopped.
     * </p>
     *
     * @param top the resolved top metadata object
     * @param segments the full FQN split on '.'
     * @param startIdx index of the first kind segment (usually 2)
     * @return the resolved child, or {@code null}
     */
    public static EObject resolveChildByPath(EObject top, String[] segments, int startIdx)
    {
        return walkChildPath(top, segments, startIdx, true, null).object;
    }

    /**
     * Resolves a nested child address for a reader: the same kind list and the same walk as
     * {@link #resolveChildByPath(EObject, String[], int)}, and nothing is written to the model.
     * <p>
     * A standard attribute the owner does not store is not materialized. It is answered with the
     * platform default the environment itself shows for it - a separate object that hangs off no
     * owner - or, when the owner's standard fields cannot be read, with a refusal that says so and
     * is not the same as a name the platform does not provide.
     * </p>
     *
     * @param top the resolved top metadata object
     * @param segments the full FQN split on '.'
     * @param startIdx index of the first kind segment (usually 2)
     * @param version the project's platform version the defaults are read for; <code>null</code>
     *            reads them for the latest version the environment knows
     * @return how the walk ended and the child it reached; never <code>null</code>
     */
    public static ChildResolution resolveChildReadOnly(EObject top, String[] segments, int startIdx,
        Version version)
    {
        return walkChildPath(top, segments, startIdx, false, version);
    }

    /**
     * The one walk behind both variants.
     * <p>
     * The kind list is {@link #childKindGetter(String)} and nothing else, so an address a writer
     * resolves is an address a reader resolves, and the other way round. Only the missing standard
     * attribute differs: the writer materializes it, the reader answers its default or a refusal.
     * </p>
     *
     * @param top the resolved top metadata object
     * @param segments the full FQN split on '.'
     * @param startIdx index of the first kind segment
     * @param materialize whether a missing standard attribute is created in the model
     * @param version the platform version the defaults of an unstored standard attribute are read for
     * @return how the walk ended; never <code>null</code>
     */
    private static ChildResolution walkChildPath(EObject top, String[] segments, int startIdx,
        boolean materialize, Version version)
    {
        // Reject a malformed child tail: child segments must come in (kind, name)
        // pairs. An odd count (e.g. "Document.X.Attribute" - a trailing kind with
        // no name) or no child segments at all stops here instead of silently
        // falling back to `top` (which would answer the parent).
        if (top == null || segments == null
            || segments.length <= startIdx
            || (segments.length - startIdx) % 2 != 0)
        {
            return new ChildResolution(ChildResolution.Status.MALFORMED, null, List.of(), null, null,
                null, List.of());
        }
        EObject current = top;
        List<EObject> path = new ArrayList<>();
        for (int i = startIdx; i + 1 < segments.length; i += 2)
        {
            String kind = segments[i];
            String name = segments[i + 1];
            EList<? extends EObject> list = getChildListByKind(current, kind);
            if (list == null)
            {
                return new ChildResolution(ChildResolution.Status.NO_COLLECTION, null, path, current, kind,
                    name, collectionsOf(current));
            }
            EObject found = findChildByNameReflective(list, name);
            // The reading walk reads the kind the way the caller wrote it, in any case; the
            // writing walk keeps to the exact spelling it always required.
            boolean standard = materialize ? isStandardAttributeKind(kind)
                : isStandardAttributeKindInAnyCase(kind);
            if (found == null && standard && !materialize)
            {
                // The model stores a standard attribute under its English name, and the caller may
                // have written the Russian one (Дата for Date). Both spellings live on the owner's
                // standard fields, so the name is translated through them and the stored entry
                // looked up again. The writing walk keeps to the name as written, as it always has.
                String english = standardFieldName(current, name);
                found = english == null || english.equals(name) ? null
                    : findChildByNameReflective(list, english);
            }
            if (found == null && standard)
            {
                if (materialize)
                {
                    // Standard attributes (Date / Number / Posted / ...) are lazy on
                    // a freshly-created object - not in getStandardAttributes() until
                    // customized. Materialize the entry so its property can be set.
                    found = materializeStandardAttribute(current, name);
                }
                else
                {
                    return unstoredStandardAttribute(current, path, kind, name, version);
                }
            }
            if (found == null)
            {
                return new ChildResolution(ChildResolution.Status.NOT_FOUND, null, path, current, kind,
                    name, namesOf(list));
            }
            path.add(found);
            current = found;
        }
        return new ChildResolution(ChildResolution.Status.RESOLVED, current, path, null, null, null,
            List.of());
    }

    /**
     * Whether a kind segment names the StandardAttribute collection in any spelling and case.
     * <p>
     * The kind table is keyed in lower case, so the collection is found whatever way the kind is
     * written; the reading walk, which answers an address rather than writes to it, recognizes the
     * standard attribute by the same rule.
     * </p>
     *
     * @param kind the kind segment as the caller wrote it
     * @return <code>true</code> when it names the standard attributes
     */
    private static boolean isStandardAttributeKindInAnyCase(String kind)
    {
        return "StandardAttribute".equals(canonicalChildKind(kind)); //$NON-NLS-1$
    }

    /**
     * Answers a standard attribute the owner does not store, for a reader.
     * <p>
     * The names come from the model - the owner's fields marked as standard, which EDT's derived
     * data infers for a live object - and not from a list of this plugin's own. A field of that
     * name goes to {@link StandardAttributeUtil#getDefault(Field, Version)}, which is what the
     * environment's own standard-attributes view shows for an unstored one: a fresh object that
     * hangs off no owner, so nothing is added to the model. No standard fields at all - a bare
     * object, or one whose derived data has not run - cannot tell either way, and that is a
     * different answer from a name the platform does not provide. The name is matched against
     * both spellings a field carries, English and Russian, ignoring case; the default is built
     * under the English one, which is the address the card opens with.
     * </p>
     *
     * @param owner the object the standard attribute was looked up in
     * @param path the children the walk stepped through so far
     * @param kind the kind segment as the caller wrote it
     * @param name the standard attribute's name as the caller wrote it, in either spelling
     * @param version the platform version the defaults are read for; may be <code>null</code>
     * @return the default, a missing name with the provided ones, or a refusal that says the
     *         model could not tell
     */
    private static ChildResolution unstoredStandardAttribute(EObject owner, List<EObject> path,
        String kind, String name, Version version)
    {
        List<Field> fields = standardFields(owner);
        List<String> names = new ArrayList<>();
        for (Field field : fields)
        {
            names.add(bothSpellings(field));
        }
        if (fields.isEmpty())
        {
            return new ChildResolution(ChildResolution.Status.UNVERIFIED, null, path, owner, kind, name,
                names);
        }
        Field field = null;
        for (Field candidate : fields)
        {
            if (isNameOf(name, candidate))
            {
                field = candidate;
                break;
            }
        }
        if (field == null)
        {
            return new ChildResolution(ChildResolution.Status.NOT_FOUND, null, path, owner, kind, name,
                names);
        }
        StandardAttribute defaults;
        try
        {
            defaults = StandardAttributeUtil.getDefault(field, version == null ? Version.LATEST : version);
        }
        catch (RuntimeException e)
        {
            // The default could not be built for this object on this version. The name IS one the
            // platform provides, so this is not "no such attribute": the caller is told the
            // properties could not be read.
            Activator.logWarning("StandardAttributeUtil.getDefault(" + name + ") on " //$NON-NLS-1$ //$NON-NLS-2$
                + owner.eClass().getName() + " failed: " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
            return new ChildResolution(ChildResolution.Status.UNVERIFIED, null, path, owner, kind, name,
                names);
        }
        if (defaults == null)
        {
            return new ChildResolution(ChildResolution.Status.UNVERIFIED, null, path, owner, kind, name,
                names);
        }
        path.add(defaults);
        return new ChildResolution(ChildResolution.Status.DEFAULTS, defaults, path, owner, kind, name,
            names);
    }

    /**
     * The English name of the standard field a written name spells, in either language.
     * <p>
     * A standard attribute is stored under its English name, and the platform's Russian name for
     * it - {@code Дата} for {@code Date} - is what a Russian-speaking caller writes. Both live on
     * the field the owner's derived data infers, so the field is the only table this consults.
     * </p>
     *
     * @param owner the object whose standard fields are read
     * @param written the name as the caller wrote it
     * @return the field's English name, or <code>null</code> when no standard field is so named
     */
    private static String standardFieldName(EObject owner, String written)
    {
        for (Field field : standardFields(owner))
        {
            if (isNameOf(written, field))
            {
                return field.getName();
            }
        }
        return null;
    }

    /**
     * Whether a written name is a field's name in either of its spellings, ignoring case.
     *
     * @param written the name as the caller wrote it; may be <code>null</code>
     * @param field the field, not <code>null</code>
     * @return <code>true</code> when it spells the field's English or Russian name
     */
    private static boolean isNameOf(String written, Field field)
    {
        if (written == null)
        {
            return false;
        }
        String nameRu = field.getNameRu();
        return written.equalsIgnoreCase(field.getName())
            || (nameRu != null && !nameRu.isEmpty() && written.equalsIgnoreCase(nameRu));
    }

    /**
     * How a field is named in a refusal: by its English name, with the Russian one beside it
     * when the model knows one, so a caller who wrote either recognizes it.
     *
     * @param field the field, not <code>null</code>
     * @return the English name, or {@code English (Russian)}
     */
    private static String bothSpellings(Field field)
    {
        String nameRu = field.getNameRu();
        return nameRu == null || nameRu.isEmpty() ? field.getName()
            : field.getName() + " (" + nameRu + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The fields of a field source that the platform marks as standard.
     * <p>
     * Empty for an owner that is no field source, and for one whose derived data has not run: the
     * reference is transient, and a bare object holds nothing in it. A failure to read is logged
     * and reads the same - the caller cannot tell, and says so.
     * </p>
     *
     * @param owner the object to read
     * @return the standard fields, in the model's order; never <code>null</code>
     */
    private static List<Field> standardFields(EObject owner)
    {
        List<Field> fields = new ArrayList<>();
        if (!(owner instanceof FieldSource))
        {
            return fields;
        }
        try
        {
            for (Field field : ((FieldSource)owner).getFields())
            {
                if (field != null && field.getName() != null
                    && field.getSourceTypes().contains(SourceType.STANDARD_FIELDS))
                {
                    fields.add(field);
                }
            }
        }
        catch (RuntimeException e)
        {
            Activator.logWarning("Reading the standard fields of " + owner.eClass().getName() //$NON-NLS-1$
                + " failed: " + e.getMessage()); //$NON-NLS-1$
            fields.clear();
        }
        return fields;
    }

    /**
     * The canonical English kinds of the child collections of an object that hold something.
     *
     * @param owner the object to read
     * @return the kinds, in walk order; empty when every collection is empty or absent
     */
    private static List<String> collectionsOf(EObject owner)
    {
        List<String> kinds = new ArrayList<>();
        for (String kind : CHILD_COLLECTION_KINDS)
        {
            EList<? extends EObject> list = getChildListByKind(owner, kind);
            if (list != null && !list.isEmpty())
            {
                kinds.add(kind);
            }
        }
        return kinds;
    }

    /**
     * The names of the children in a containment list, in list order.
     *
     * @param list the containment list
     * @return the names of the children that have one; never <code>null</code>
     */
    private static List<String> namesOf(EList<? extends EObject> list)
    {
        List<String> names = new ArrayList<>();
        for (EObject child : list)
        {
            String name = eObjectName(child);
            if (name != null)
            {
                names.add(name);
            }
        }
        return names;
    }

    /**
     * Finds a child EObject by case-insensitive name reflectively via
     * {@code getName()}. Works for both MdObject children (Attribute /
     * TabularSection / Dimension / ...) and non-MdObject children such as
     * {@code StandardAttribute} (which exposes {@code getName()} but extends
     * only DataHistorySupport, not MdObject).
     *
     * @param list the containment list (elements are EObjects)
     * @param name the child name to match
     * @return the child that matched, or {@code null} when the collection holds no such name
     */
    private static EObject findChildByNameReflective(EList<? extends EObject> list, String name)
    {
        if (list == null || name == null)
        {
            return null;
        }
        for (EObject child : list)
        {
            String childName = eObjectName(child);
            if (childName != null && name.equalsIgnoreCase(childName))
            {
                return child;
            }
        }
        return null;
    }

    /**
     * The name a metadata child answers to, or {@code null} when it exposes no {@code getName()}.
     *
     * @param child the object to read
     * @return its name, or {@code null}
     */
    private static String eObjectName(EObject child)
    {
        if (child == null)
        {
            return null;
        }
        try
        {
            Object name = child.getClass().getMethod("getName").invoke(child); //$NON-NLS-1$
            return name == null ? null : name.toString();
        }
        catch (Exception noName)
        {
            return null;
        }
    }

    /** {@code true} when the kind segment names the StandardAttribute collection. */
    private static boolean isStandardAttributeKind(String kind)
    {
        return "StandardAttribute".equals(kind) || "СтандартныйРеквизит".equals(kind); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * {@code true} for a recognized predefined StandardAttribute name across the
     * common metadata types (Catalog / Document / Register / ChartOf* / ...).
     * Used to avoid materializing a garbage entry from a typo'd FQN. Not
     * exhaustive for every exotic type, but covers the names that actually carry
     * customizable per-attribute properties.
     */
    private static boolean isKnownStandardAttributeName(String name)
    {
        if (name == null)
        {
            return false;
        }
        switch (name)
        {
            case "Ref": //$NON-NLS-1$
            case "DeletionMark": //$NON-NLS-1$
            case "Code": //$NON-NLS-1$
            case "Description": //$NON-NLS-1$
            case "Date": //$NON-NLS-1$
            case "Number": //$NON-NLS-1$
            case "Posted": //$NON-NLS-1$
            case "Owner": //$NON-NLS-1$
            case "Parent": //$NON-NLS-1$
            case "IsFolder": //$NON-NLS-1$
            case "Predefined": //$NON-NLS-1$
            case "PredefinedDataName": //$NON-NLS-1$
            case "Presentation": //$NON-NLS-1$
            case "Period": //$NON-NLS-1$
            case "Recorder": //$NON-NLS-1$
            case "LineNumber": //$NON-NLS-1$
            case "Active": //$NON-NLS-1$
                return true;
            default:
                return false;
        }
    }

    /**
     * Materializes a predefined {@code StandardAttribute} (Date / Number /
     * Posted / Ref / DeletionMark / ...) into the owner's
     * {@code getStandardAttributes()} list so its properties (fillChecking /
     * fillValue / fullTextSearch) can be set. On a freshly-created object the
     * standard attributes are NOT present in the list - they are lazy and EDT
     * only materializes one when it is customized. We create the entry with the
     * given name (EDT binds it to the predefined attribute by name on load).
     * <p>
     * Only the writing walk calls this, so that a property can be set on the entry. A reader
     * answers the platform default instead and leaves the model alone: see
     * {@link #resolveChildReadOnly(EObject, String[], int, Version)}.
     * </p>
     *
     * @param owner the metadata object (Document / Catalog / ...)
     * @param name the standard attribute name (e.g. {@code Date})
     * @return the existing or freshly-created StandardAttribute, or {@code null}
     */
    @SuppressWarnings("unchecked")
    public static EObject materializeStandardAttribute(EObject owner, String name)
    {
        EList<? extends EObject> list = getChildListByKind(owner, "StandardAttribute"); //$NON-NLS-1$
        if (list == null)
        {
            return null;
        }
        EObject existing = findChildByNameReflective(list, name);
        if (existing != null)
        {
            return existing;
        }
        // Guard against a typo creating a garbage standard attribute: only
        // materialize a recognized predefined name. An unknown name returns null
        // (the caller reports "Child element not found"), which is safer than
        // committing a bogus <standardAttributes> entry EDT cannot bind.
        if (!isKnownStandardAttributeName(name))
        {
            return null;
        }
        try
        {
            Class<?> factoryClass =
                Class.forName("com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory"); //$NON-NLS-1$
            Object factory = factoryClass.getField("eINSTANCE").get(null); //$NON-NLS-1$
            Object stdAttr = factoryClass.getMethod("createStandardAttribute").invoke(factory); //$NON-NLS-1$
            stdAttr.getClass().getMethod("setName", String.class).invoke(stdAttr, name); //$NON-NLS-1$
            ((EList<EObject>) list).add((EObject) stdAttr);
            return (EObject) stdAttr;
        }
        catch (Exception e)
        {
            Activator.logWarning("materializeStandardAttribute(" + name + ") failed: " //$NON-NLS-1$ //$NON-NLS-2$
                + e.getMessage());
            return null;
        }
    }

    /**
     * Builds a {@link MetadataGuards.BlockedGuardException} carrying an
     * {@code alreadyExists} tag. Use this in mutation lambdas instead of a
     * plain {@code RuntimeException} so the response surfaces a structured
     * field next to the human-readable error.
     */
    public static MetadataGuards.BlockedGuardException alreadyExists(String childName,
        String ownerFqn, String kind)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("name", childName); //$NON-NLS-1$
        data.put("ownerFqn", ownerFqn); //$NON-NLS-1$
        data.put("kind", kind); //$NON-NLS-1$
        return new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
            kind + " already exists: " + childName, //$NON-NLS-1$
            "Use the matching remove operation first, or pick a different name.", //$NON-NLS-1$
            new MetadataGuards.ErrorTag(ErrorTags.ALREADY_EXISTS.wire(), data)));
    }

    /**
     * Builds a {@link MetadataGuards.BlockedGuardException} carrying a
     * {@code notFound} tag.
     */
    public static MetadataGuards.BlockedGuardException notFound(String childName, String ownerFqn,
        String kind)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("name", childName); //$NON-NLS-1$
        data.put("ownerFqn", ownerFqn); //$NON-NLS-1$
        data.put("kind", kind); //$NON-NLS-1$
        return new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
            kind + " not found: " + childName, //$NON-NLS-1$
            "Verify the name and try again.", //$NON-NLS-1$
            new MetadataGuards.ErrorTag(ErrorTags.NOT_FOUND.wire(), data)));
    }

    // -----------------------------------------------------------------------
    // 1.40: Idempotency property comparison
    // -----------------------------------------------------------------------

    /**
     * Compares the requested properties against the existing object's getters
     * via reflection. Returns a list of mismatch records (one per non-matching
     * property) or an empty list when every requested property matches.
     * <p>
     * Property names are EMF/JavaBean style ({@code lengthOfDescription},
     * {@code hierarchical}, {@code type}, ...). Values are stringified via
     * {@code toString()} for comparison - sufficient for primitives, enums and
     * String-valued properties. For deep type compositions use specific
     * comparators outside this helper.
     *
     * @param existing  the object found in the model (must not be null)
     * @param requested map propertyName -&gt; requested-value-as-string (case-sensitive on key)
     * @return list of mismatch records, each shaped
     *         {@code {name, requested, existing}} - never null
     */
    public static java.util.List<Map<String, Object>> compareProperties(MdObject existing,
        Map<String, String> requested)
    {
        java.util.List<Map<String, Object>> mismatches = new java.util.ArrayList<>();
        if (existing == null || requested == null || requested.isEmpty())
        {
            return mismatches;
        }
        for (Map.Entry<String, String> entry : requested.entrySet())
        {
            String name = entry.getKey();
            String requestedValue = entry.getValue();
            if (name == null || name.isEmpty())
            {
                continue;
            }
            String existingValue = readProperty(existing, name);
            if (existingValue == null && requestedValue == null)
            {
                continue;
            }
            if (existingValue != null && existingValue.equals(requestedValue))
            {
                continue;
            }
            // case-insensitive equality for boolean/enum-like strings
            if (existingValue != null && requestedValue != null
                && existingValue.equalsIgnoreCase(requestedValue))
            {
                continue;
            }
            Map<String, Object> mm = new LinkedHashMap<>();
            mm.put("name", name); //$NON-NLS-1$
            mm.put("requested", requestedValue == null ? "" : requestedValue); //$NON-NLS-1$ //$NON-NLS-2$
            mm.put("existing", existingValue == null ? "" : existingValue); //$NON-NLS-1$ //$NON-NLS-2$
            mismatches.add(mm);
        }
        return mismatches;
    }

    /**
     * Reads a property by JavaBean getter via reflection. Returns the value
     * stringified via {@code toString()}, or {@code null} when no matching
     * getter exists or the value is null.
     */
    private static String readProperty(Object obj, String propertyName)
    {
        if (obj == null || propertyName == null || propertyName.isEmpty())
        {
            return null;
        }
        String capName = Character.toUpperCase(propertyName.charAt(0)) + propertyName.substring(1);
        // Try get<Name>() and is<Name>() (boolean)
        for (String prefix : new String[] { "get", "is" })
        {
            try
            {
                Method m = obj.getClass().getMethod(prefix + capName);
                Object result = m.invoke(obj);
                return result == null ? null : result.toString();
            }
            catch (NoSuchMethodException ignored)
            {
                // try next
            }
            catch (Exception e)
            {
                Activator.logWarning("readProperty " + propertyName + " failed: " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
                return null;
            }
        }
        return null;
    }

    /**
     * Builds a {@code propertyMismatch} {@link MetadataGuards.BlockedGuardException}
     * for use in idempotent mutation lambdas: when an existing object is found
     * AND its actual properties differ from the requested ones, throw this
     * exception instead of {@link #alreadyExists(String, String, String)}.
     * <p>
     * The resulting tag carries {@code mismatches=[{name,requested,existing}]}
     * plus context fields - AI agents branch on it to call
     * {@code setObjectProperty} for each diff and re-run.
     */
    public static MetadataGuards.BlockedGuardException propertyMismatch(String childName,
        String ownerFqn, String kind, java.util.List<Map<String, Object>> mismatches)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("name", childName); //$NON-NLS-1$
        data.put("ownerFqn", ownerFqn); //$NON-NLS-1$
        data.put("kind", kind); //$NON-NLS-1$
        data.put("mismatches", mismatches); //$NON-NLS-1$
        return new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
            kind + " '" + childName + "' already exists with different properties.", //$NON-NLS-1$ //$NON-NLS-2$
            "Use setObjectProperty to update each mismatching property, or remove the object and recreate.", //$NON-NLS-1$
            new MetadataGuards.ErrorTag(ErrorTags.PROPERTY_MISMATCH.wire(), data)));
    }

    /**
     * Builds a {@code idempotentSkip} success-style tag (not an exception):
     * surface this in the mutation lambda's return value to indicate
     * "object already exists with matching properties - nothing to do".
     * <p>
     * Caller does NOT throw; instead returns the result string and adds the
     * tag to {@link Result#tags} after the lambda completes successfully.
     */
    public static Map<String, Object> idempotentSkipTag(String childName, String ownerFqn,
        String kind)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("name", childName); //$NON-NLS-1$
        data.put("ownerFqn", ownerFqn); //$NON-NLS-1$
        data.put("kind", kind); //$NON-NLS-1$
        return data;
    }
}
