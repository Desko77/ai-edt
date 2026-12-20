/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.extension.MdObjectExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.toolkit.ops.ListInterceptorsTool;
import ru.aiedt.mcp.server.toolkit.ops.MetadataObjectDeleter;

/**
 * Read-only planning and guarded application of cleanup of extension borrowings which have no
 * differences from the current base.
 *
 * <p><b>What a candidate is.</b> A top-level adopted object whose adoption link points at a base
 * object with the same name and uuid, whose extension block records no overridden property or
 * module state, whose borrowed children are only simple declarations (attributes, tabular
 * sections, dimensions, resources, enum values and similar) that are linked to the same-named base
 * child and carry no overrides themselves. Any other child collection, a native child, a source
 * file other than the object's own {@code .mdo}, an interceptor on the object or a textual mention
 * of the object's name or FQN elsewhere in the extension's sources excludes the candidate.
 *
 * <p><b>What is compared.</b> The extension block states are the authoritative record of
 * overrides: any state other than {@code NONE} (except the adoption marker itself), any non-empty
 * type composition or other content in the block is a difference. Borrowed requirement-type
 * children are paired with the base by uuid, their names must match and their own blocks must be
 * empty of overrides. Repository sources: an object directory may hold only {@code <Name>.mdo}; a
 * module, form, template, command or any other extra file excludes the object. Interceptors are
 * read by the same scan {@code list_interceptors} and {@code update_borrowed} use, and every file
 * under the extension's {@code src/} outside the candidate's own directory is searched for the
 * candidate name or FQN as a whole identifier (case-insensitive), except the plain object
 * declaration lines in {@code Configuration.mdo}.
 *
 * <p><b>What is not compared.</b> Borrowed forms, templates, commands, role rights and any other
 * child collection not in {@link #SIMPLE_CHILD_COLLECTIONS} are not compared deeply: an object
 * that carries one is excluded rather than guessed. Base-side objects that the extension did not
 * borrow are inherited and are not a difference. Raw copies of primitive properties are not
 * compared because an empty extension block means the base value is inherited; an explicit block
 * state that happens to equal the base value is still treated as a difference. Textual reference
 * scanning does not prove absence of dynamic string-built references; it is a conservative
 * syntactic check. The base infobase, compiled runtime state, module execution and the platform's
 * own applicability verdict are not inspected.
 *
 * <p><b>The way back.</b> A successful apply creates a {@link MergeRestorePoint} point and returns
 * its {@code pointId}. The point covers project files only; the infobase is not rolled back. The
 * restore tool requires the explicit {@code pointId}.
 */
public final class ExtensionCleanup
{
    /** Said wherever a point is promised. */
    public static final String INFOBASE_WARNING =
        "The restore point covers project files only. It does not roll back the infobase."; //$NON-NLS-1$

    /** How the files are put back. */
    public static final String RESTORE_HINT =
        "Restore project files only by the returned pointId with git operation=restore_merge_point. " //$NON-NLS-1$
            + "The latest point is not selected for you."; //$NON-NLS-1$

    /** What the textual reference check can and cannot see. */
    public static final String REFERENCE_SCOPE_WARNING =
        "References are checked only as static text under the extension's src/ directory: the " //$NON-NLS-1$
            + "candidate name or FQN as a whole identifier, case-insensitive. Names assembled at " //$NON-NLS-1$
            + "run time in code and references not written by name are not found."; //$NON-NLS-1$

    /** What the comparison with the base actually reads. */
    public static final String COMPARISON_SCOPE_WARNING =
        "Comparison with the base uses the extension block and the borrowed children, not every " //$NON-NLS-1$
            + "raw property value. A field of the block whose value equals its EMF default is read " //$NON-NLS-1$
            + "as absence of an override."; //$NON-NLS-1$

    /**
     * The warnings every plan and every cleanup help answer carries.
     *
     * @return the warnings in a stable order
     */
    public static List<String> planWarnings()
    {
        return List.of(INFOBASE_WARNING, RESTORE_HINT, REFERENCE_SCOPE_WARNING,
            COMPARISON_SCOPE_WARNING);
    }

    /** How deep a borrowed child walk may go before it stops trusting itself. */
    private static final int MAX_CHILD_DEPTH = 12;

    /** Files larger than this are not read for the textual reference check. */
    private static final long MAX_SCANNED_FILE_BYTES = 16L * 1024L * 1024L;

    /**
     * Child collections whose elements are simple metadata declarations with a uuid link and an
     * extension block. Everything else (forms, templates, commands, rights and unknown
     * collections) makes the object not a candidate, because it was not compared.
     */
    private static final Set<String> SIMPLE_CHILD_COLLECTIONS = Set.of(
        "attributes", "tabularSections", "dimensions", "resources", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "addressingAttributes", "accountingFlags", "extDimensionAccountingFlags", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "enumValues", "recalculation", "operations", "parameters", "urlTemplates", "methods"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$

    /** Generated model content that is not an author change. */
    private static final Set<String> GENERATED_CONTAINMENTS = Set.of(
        "producedTypes", "dbViewDefs", "basicTypes"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** A reason one borrowed object is not a cleanup candidate. */
    public static final class Excluded
    {
        /** The object's FQN in the extension. */
        public final String fqn;

        /** A stable machine-readable reason. */
        public final String reason;

        /** Human-readable details, for example overridden property names or referring files. */
        public final List<String> details = new ArrayList<>();

        /**
         * @param fqn the object's FQN
         * @param reason the machine-readable reason
         */
        public Excluded(String fqn, String reason)
        {
            this.fqn = fqn;
            this.reason = reason;
        }

        /**
         * Adds a detail line.
         *
         * @param detail the line
         * @return this exclusion
         */
        public Excluded detail(String detail)
        {
            if (detail != null && !detail.isEmpty())
            {
                details.add(detail);
            }
            return this;
        }

        /**
         * Adds all detail lines.
         *
         * @param lines the lines
         * @return this exclusion
         */
        public Excluded details(Collection<String> lines)
        {
            for (String line : lines)
            {
                detail(line);
            }
            return this;
        }
    }

    /** The result of the model-only part of candidate assessment. */
    public static final class Assessment
    {
        /** FQNs that passed every model check. */
        public final List<String> candidates = new ArrayList<>();

        /** Objects that did not pass, with the first reason found. */
        public final List<Excluded> excluded = new ArrayList<>();
    }

    /** A checked plan shown by preview and required by apply. */
    public static final class Plan
    {
        /** Extension project name. */
        public String extension;

        /** Base project name. */
        public String base;

        /** Digest over candidates, exclusions and both project states. */
        public String planDigest;

        /** Why no plan exists. Null when the plan was built. */
        public String error;

        /** Stable code for the refusal in {@link #error}. */
        public String reason;

        /** Sorted candidate FQNs. */
        public final List<String> candidates = new ArrayList<>();

        /** Sorted exclusion rows. */
        public final List<Excluded> excluded = new ArrayList<>();

        /** Warnings shown beside the plan. */
        public final List<String> warnings = new ArrayList<>();

        /** Things {@code update_borrowed} could not verify. */
        public final List<Map<String, String>> notChecked = new ArrayList<>();

        /** State summary of the extension project. */
        public final Map<String, Object> extensionState = new LinkedHashMap<>();

        /** State summary of the base project. */
        public final Map<String, Object> baseState = new LinkedHashMap<>();

        /**
         * @return true when no plan could be built
         */
        public boolean refused()
        {
            return error != null;
        }
    }

    /** Result of one textual reference sweep. */
    public static final class SourceScan
    {
        /** Relative paths with a match. */
        public final List<String> matches = new ArrayList<>();

        /** Why the sweep could not be trusted. Null when it ran. */
        public String error;
    }

    /** One read of the extension source tree, reused for every candidate of a plan. */
    public static final class SourceIndex
    {
        /** The extension src directory. */
        final Path root;

        /** Regular files read once, in relative-path order. */
        final List<IndexedFile> files = new ArrayList<>();

        /** Why the tree could not be read. Null when it was read. */
        String error;

        SourceIndex(Path root)
        {
            this.root = root;
        }
    }

    /** One text file already read into the source index. */
    private static final class IndexedFile
    {
        final String relative;

        final String text;

        IndexedFile(String relative, String text)
        {
            this.relative = relative;
            this.text = text;
        }
    }

    /** A point created before deletions. */
    public static final class Point
    {
        /** The point id, when created. */
        public String pointId;

        /** Why it was not created. */
        public String error;
    }

    /** Progress visible after the UI work has started but its caller no longer waits for it. */
    static final class Progress
    {
        String pointId;

        final List<String> deleted = new ArrayList<>();

        final List<String> failed = new ArrayList<>();

        final List<String> remaining = new ArrayList<>();

        final Map<String, String> failureReasons = new LinkedHashMap<>();
    }

    /** What an apply did, or why it refused before writing. */
    public static final class Outcome
    {
        /** One of {@code applied}, {@code partial}, {@code refused}, {@code outcomeUnknown}. */
        public String status;

        /** The refusal or partial-failure text. */
        public String error;

        /** A stable reason code. */
        public String reason;

        /** True when the caller has to call preview again. */
        public boolean newPreviewRequired;

        /** Restore point created before deletions. */
        public String pointId;

        /** Candidates whose deletion succeeded. */
        public final List<String> deleted = new ArrayList<>();

        /** Candidates whose deletion was attempted and failed. */
        public final List<String> failed = new ArrayList<>();

        /** Candidates not attempted after the first failure or after a cancellation. */
        public final List<String> remaining = new ArrayList<>();

        /** Failure text per failed FQN. */
        public final Map<String, String> failureReasons = new LinkedHashMap<>();

        /** The plan read at the start of apply. */
        public Plan plan;
    }

    /** An EDT project-backed cleanup session. */
    public interface Session
    {
        /** Builds a fresh plan from the live model; never writes. */
        Plan plan();

        /**
         * Re-checks, before any write, that every candidate of the already built plan can still
         * be removed. The plan itself is the single read of the live model and sources; this
         * hook exists for callers that need an extra precondition without rebuilding it.
         *
         * @param plan the fresh plan just built in this UI run
         * @return FQN to refusal reason, empty when every candidate may proceed
         */
        Map<String, String> removalProblems(Plan plan);

        /** Creates the restore point that covers project files. */
        Point createRestorePoint();

        /** Deletes one candidate from the extension. Returns false and fills reason on failure. */
        boolean deleteObject(String fqn, StringBuilder reason);
    }

    /** Runs the destructive part on the UI thread, or fails with UiSync.UiBusyException. */
    public interface ApplyRunner
    {
        /**
         * @param work the work to run
         * @return its outcome
         */
        Outcome run(Supplier<Outcome> work);
    }

    private ExtensionCleanup()
    {
        // Static helpers and nested data only.
    }

    /**
     * Checks the model part of every borrowed top-level object. Plain data and EMF factories work
     * without a workspace, which keeps the rules testable on in-memory configurations.
     *
     * @param extConfig extension configuration
     * @param baseConfig base configuration
     * @return candidates and exclusions
     */
    public static Assessment assessModel(Configuration extConfig, Configuration baseConfig)
    {
        Assessment assessment = new Assessment();
        if (extConfig == null || baseConfig == null)
        {
            return assessment;
        }
        for (String type : MetadataTypeCatalog.getAllEnglishSingularNames())
        {
            List<? extends MdObject> extObjects;
            try
            {
                extObjects = MetadataTypeCatalog.getObjects(extConfig, type);
            }
            catch (RuntimeException noSuchCollection)
            {
                continue;
            }
            if (extObjects == null)
            {
                continue;
            }
            for (MdObject ext : extObjects)
            {
                if (ext == null || ext.getName() == null || ext.getName().isEmpty())
                {
                    continue;
                }
                boolean adopted = isAdopted(ext);
                if (!adopted && ext.getExtendedConfigurationObject() == null)
                {
                    continue; // a native extension object is never a cleanup candidate
                }
                String fqn = type + "." + ext.getName(); //$NON-NLS-1$
                if (!adopted)
                {
                    assessment.excluded.add(new Excluded(fqn, "notAdopted")); //$NON-NLS-1$
                    continue;
                }
                java.util.UUID link = ext.getExtendedConfigurationObject();
                if (link == null)
                {
                    assessment.excluded.add(new Excluded(fqn, "noAdoptionLink")); //$NON-NLS-1$
                    continue;
                }
                MdObject base = findByUuid(baseObjects(baseConfig, type), link);
                if (base == null)
                {
                    assessment.excluded.add(new Excluded(fqn, "baseObjectNotFound")); //$NON-NLS-1$
                    continue;
                }
                if (!ext.getName().equals(base.getName()))
                {
                    assessment.excluded.add(new Excluded(fqn, "baseNameDiffers") //$NON-NLS-1$
                        .detail("base name: " + base.getName())); //$NON-NLS-1$
                    continue;
                }
                Excluded bad = verifyObject(ext, base, fqn, 0);
                if (bad != null)
                {
                    assessment.excluded.add(bad);
                }
                else
                {
                    assessment.candidates.add(fqn);
                }
            }
        }
        Collections.sort(assessment.candidates);
        sortExcluded(assessment.excluded);
        return assessment;
    }

    /**
     * Applies the dependency filters to model candidates: an interceptor owner, a missing source
     * directory, unexpected source files of the object or a textual mention of its name/FQN
     * elsewhere in {@code src/} all exclude it. This is the single filter used by preview and by
     * the model tests.
     *
     * @param assessment model assessment to filter in place
     * @param interceptorOwners FQNs of objects owning at least one interceptor
     * @param sourceIndex one read of the extension {@code src/} tree, or null when the candidates
     *            are expected to be excluded by an interceptor before the source check
     */
    public static void applyDependencies(Assessment assessment, Set<String> interceptorOwners,
        SourceIndex sourceIndex)
    {
        List<String> kept = new ArrayList<>();
        List<Excluded> added = new ArrayList<>();
        for (String fqn : assessment.candidates)
        {
            Excluded problem = dependencyProblem(fqn, interceptorOwners, sourceIndex);
            if (problem != null)
            {
                added.add(problem);
            }
            else
            {
                kept.add(fqn);
            }
        }
        assessment.candidates.clear();
        assessment.candidates.addAll(kept);
        assessment.excluded.addAll(added);
        sortExcluded(assessment.excluded);
    }

    /**
     * Checks the dependencies of one model candidate against the already read source index.
     *
     * @param fqn candidate FQN
     * @param interceptorOwners FQNs of objects owning an interceptor
     * @param sourceIndex source index, or null when the source checks cannot run
     * @return the exclusion, or null when the candidate passes
     */
    private static Excluded dependencyProblem(String fqn, Set<String> interceptorOwners,
        SourceIndex sourceIndex)
    {
        String name = shortName(fqn);
        if (interceptorOwners != null && ownsInterceptor(interceptorOwners, fqn))
        {
            return new Excluded(fqn, "interceptor") //$NON-NLS-1$
                .detail("the object owns an interceptor in an extension module"); //$NON-NLS-1$
        }
        String type = typeOf(fqn);
        String directory = MetadataTypeCatalog.getDirectoryName(type);
        if (directory == null)
        {
            return new Excluded(fqn, "sourceDirectoryUnknown") //$NON-NLS-1$
                .detail("type " + type + " has no source directory mapping"); //$NON-NLS-1$
        }
        if (sourceIndex == null)
        {
            return new Excluded(fqn, "sourceScanUnavailable"); //$NON-NLS-1$
        }
        if (sourceIndex.error != null)
        {
            return new Excluded(fqn, "sourceScanUnavailable").detail(sourceIndex.error); //$NON-NLS-1$
        }
        String objectDir = directory + "/" + name; //$NON-NLS-1$
        List<String> sourceProblems = objectSourceProblems(sourceIndex, objectDir, name);
        if (!sourceProblems.isEmpty())
        {
            return new Excluded(fqn, "objectSourceHasExtraOrMissingFiles").details(sourceProblems); //$NON-NLS-1$
        }
        SourceScan references = scanIndex(sourceIndex, fqn, name, objectDir);
        if (references.error != null)
        {
            return new Excluded(fqn, "sourceScanUnavailable").detail(references.error); //$NON-NLS-1$
        }
        if (!references.matches.isEmpty())
        {
            return new Excluded(fqn, "referencedByExtensionSource").details(references.matches); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Builds a read-only preview plan from the live projects.
     *
     * @param extension extension project
     * @param baseProjectName base project name, or null to derive it from the extension's parent
     * @return the plan, or a plan carrying the refusal
     */
    public static Plan preview(IProject extension, String baseProjectName)
    {
        Plan plan = new Plan();
        if (extension == null)
        {
            plan.error = "The extension project was not resolved."; //$NON-NLS-1$
            plan.reason = "projectNotFound"; //$NON-NLS-1$
            return plan;
        }
        plan.extension = extension.getName();
        BorrowedSyncReader.Report report = BorrowedSyncReader.read(extension, baseProjectName, null);
        if (report.error != null)
        {
            plan.error = report.error;
            plan.reason = "baseUnavailable"; //$NON-NLS-1$
            return plan;
        }
        IProject baseProject = report.baseProject;
        plan.base = report.baseProjectName;
        IConfigurationProvider provider = Activator.getDefault().getConfigurationProvider();
        if (provider == null)
        {
            plan.error = "The configuration provider is unavailable."; //$NON-NLS-1$
            plan.reason = "configurationUnavailable"; //$NON-NLS-1$
            return plan;
        }
        Configuration extConfig = report.extensionConfiguration;
        Configuration baseConfig = baseProject == null ? null : provider.getConfiguration(baseProject);
        if (extConfig == null || baseConfig == null)
        {
            plan.error = "One of the configurations is not loaded - both projects have to be open and indexed."; //$NON-NLS-1$
            plan.reason = "configurationUnavailable"; //$NON-NLS-1$
            return plan;
        }

        // update_borrowed's verdict is the precondition for comparing with the current base.
        if (!report.notChecked.isEmpty())
        {
            plan.notChecked.addAll(report.notChecked);
            plan.error = "update_borrowed could not verify the borrowed objects against the base, so " //$NON-NLS-1$
                + "nothing was planned. Resolve the update_borrowed notChecked entries and preview again."; //$NON-NLS-1$
            plan.reason = "updateBorrowedUnverified"; //$NON-NLS-1$
            return plan;
        }
        List<String> outOfSync = new ArrayList<>();
        for (BorrowedSyncReader.Row row : report.rows)
        {
            if (row.status != BorrowedSyncClassification.Status.IN_SYNC
                && row.status != BorrowedSyncClassification.Status.BASE_WIDER)
            {
                outOfSync.add(row.fqn + " (" + BorrowedSyncClassification.wire(row.status) + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        if (!outOfSync.isEmpty())
        {
            plan.error = "update_borrowed reports changes against the current base (" //$NON-NLS-1$
                + String.join(", ", outOfSync) + "), so comparing with the current base is not safe. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Run update_borrowed and preview again. Nothing was planned."; //$NON-NLS-1$
            plan.reason = "updateBorrowedOutOfSync"; //$NON-NLS-1$
            return plan;
        }

        int maxInterceptors = 1000;
        ListInterceptorsTool.Scan scan = ListInterceptorsTool.scan(extension, baseProject, null,
            maxInterceptors);
        if (scan.error != null)
        {
            plan.error = "The interceptor scan failed, so dependencies could not be verified: " //$NON-NLS-1$
                + scan.error + ". Nothing was planned."; //$NON-NLS-1$
            plan.reason = "interceptorScanUnverified"; //$NON-NLS-1$
            return plan;
        }
        if (scan.truncated)
        {
            plan.error = "The interceptor scan was truncated, so dependencies could not be verified. " //$NON-NLS-1$
                + "Nothing was planned."; //$NON-NLS-1$
            plan.reason = "interceptorScanUnverified"; //$NON-NLS-1$
            return plan;
        }
        Set<String> interceptorOwners = new HashSet<>();
        for (Map<String, Object> hit : scan.hits)
        {
            String module = String.valueOf(hit.get("module")); //$NON-NLS-1$
            String owner = ownerFqnOfModule(extension.getName(), module);
            if (owner == null)
            {
                plan.error = "An interceptor module '" + module //$NON-NLS-1$
                    + "' does not map to a metadata object, so its owner cannot be excluded. " //$NON-NLS-1$
                    + "Nothing was planned."; //$NON-NLS-1$
                plan.reason = "interceptorOwnerUnknown"; //$NON-NLS-1$
                return plan;
            }
            interceptorOwners.add(owner);
            Object fits = hit.get("signatureFits"); //$NON-NLS-1$
            Object targetExists = hit.get("targetExists"); //$NON-NLS-1$
            if (Boolean.FALSE.equals(fits) || Boolean.FALSE.equals(targetExists))
            {
                plan.error = "update_borrowed reports handlerSignatureChanged for an interceptor in " //$NON-NLS-1$
                    + module + ", so the current base is not in sync. Nothing was planned."; //$NON-NLS-1$
                plan.reason = "updateBorrowedOutOfSync"; //$NON-NLS-1$
                return plan;
            }
            if (fits == null && !Boolean.FALSE.equals(targetExists))
            {
                Map<String, String> entry = new LinkedHashMap<>();
                entry.put("fqn", module); //$NON-NLS-1$
                entry.put("reason", "the interceptor signatures could not be compared: " //$NON-NLS-1$
                    + hit.get("signatureNote")); //$NON-NLS-1$
                plan.notChecked.add(entry);
                plan.error = "update_borrowed could not verify the interceptor signatures, so the " //$NON-NLS-1$
                    + "current base is not verified. Nothing was planned."; //$NON-NLS-1$
                plan.reason = "updateBorrowedUnverified"; //$NON-NLS-1$
                return plan;
            }
        }

        Assessment assessment = assessModel(extConfig, baseConfig);
        Path srcRoot = extension.getLocation() == null ? null
            : extension.getLocation().toFile().toPath().resolve("src"); //$NON-NLS-1$
        if (srcRoot == null || !Files.isDirectory(srcRoot))
        {
            plan.error = "The extension source directory is not available, so references and source " //$NON-NLS-1$
                + "files could not be checked. Nothing was planned."; //$NON-NLS-1$
            plan.reason = "sourceScanUnavailable"; //$NON-NLS-1$
            return plan;
        }
        SourceIndex sourceIndex = readSourceIndex(srcRoot);
        if (sourceIndex.error != null)
        {
            plan.error = "Extension source references could not be checked: " //$NON-NLS-1$
                + sourceIndex.error + ". Nothing was planned."; //$NON-NLS-1$
            plan.reason = "referenceScanUnverified"; //$NON-NLS-1$
            return plan;
        }
        applyDependencies(assessment, interceptorOwners, sourceIndex);
        Collections.sort(assessment.candidates);
        sortExcluded(assessment.excluded);
        plan.candidates.addAll(assessment.candidates);
        plan.excluded.addAll(assessment.excluded);
        plan.warnings.addAll(planWarnings());

        try
        {
            Path baseSrcRoot = baseProject.getLocation().toFile().toPath().resolve("src"); //$NON-NLS-1$
            if (!Files.isDirectory(baseSrcRoot))
            {
                plan.error = "The base source directory is not available, so the base state could not " //$NON-NLS-1$
                    + "be fingerprinted. Nothing was planned."; //$NON-NLS-1$
                plan.reason = "sourceScanUnavailable"; //$NON-NLS-1$
                return plan;
            }
            plan.extensionState.put("name", extension.getName()); //$NON-NLS-1$
            plan.extensionState.put("sourceDigest", sourceFingerprint(srcRoot)); //$NON-NLS-1$
            ObjectCounts extCounts = objectCounts(extConfig, true);
            plan.extensionState.put("modelDigest", extCounts.digest); //$NON-NLS-1$
            plan.extensionState.put("objects", Integer.valueOf(extCounts.objects)); //$NON-NLS-1$
            plan.extensionState.put("state", extCounts.state); //$NON-NLS-1$
            plan.baseState.put("name", baseProject.getName()); //$NON-NLS-1$
            plan.baseState.put("sourceDigest", sourceFingerprint(baseSrcRoot)); //$NON-NLS-1$
            ObjectCounts baseCounts = objectCounts(baseConfig, false);
            plan.baseState.put("modelDigest", baseCounts.digest); //$NON-NLS-1$
            plan.baseState.put("objects", Integer.valueOf(baseCounts.objects)); //$NON-NLS-1$
            plan.planDigest = planDigest(plan);
            return plan;
        }
        catch (IOException e)
        {
            plan.error = "The project sources could not be fingerprinted: " + e.getMessage() //$NON-NLS-1$
                + ". Nothing was planned."; //$NON-NLS-1$
            plan.reason = "stateFingerprintFailed"; //$NON-NLS-1$
            return plan;
        }
    }

    /**
     * Applies a plan only when the supplied digest still matches the live plan. The destructive
     * work runs through the supplied runner, which the facade binds to {@code UiSync.call}.
     *
     * @param session live session
     * @param expectedDigest digest returned by preview
     * @param runner UI-thread runner
     * @return what happened
     */
    public static Outcome apply(Session session, String expectedDigest, ApplyRunner runner)
    {
        if (expectedDigest == null || expectedDigest.isBlank())
        {
            return refused("expectedPlanDigest is required - call preview_cleanup first. " //$NON-NLS-1$
                + "Nothing was deleted.", "missingPlanDigest"); //$NON-NLS-1$
        }
        Progress progress = new Progress();
        try
        {
            return runner.run(() -> applyOnUi(session, expectedDigest.trim(), progress));
        }
        catch (UiSync.UiOutcomeUnknownException unknown)
        {
            // The work was already running when the wait was interrupted. It may still be
            // deleting on the UI thread, so the answer must not read as a refusal with empty
            // deletion lists. Report the partial progress and the already created point.
            return outcomeUnknown(unknown.getMessage(), progress);
        }
        catch (UiSync.UiBusyException busy)
        {
            Outcome out = new Outcome();
            out.status = "refused"; //$NON-NLS-1$
            out.reason = "edtModelBusy"; //$NON-NLS-1$
            String message = busy.getMessage();
            out.error = message != null && message.toLowerCase(java.util.Locale.ROOT)
                .contains("nothing was changed") ? message //$NON-NLS-1$
                    : (message == null ? "The EDT UI thread is busy." : message) //$NON-NLS-1$
                        + " Nothing was deleted."; //$NON-NLS-1$
            return out;
        }
        catch (Throwable failure)
        {
            if (progress.pointId != null || !progress.deleted.isEmpty() || !progress.failed.isEmpty())
            {
                return outcomeUnknown("Cleanup was interrupted by " + messageOf(failure) + ".", //$NON-NLS-1$
                    progress);
            }
            Outcome out = new Outcome();
            out.status = "refused"; //$NON-NLS-1$
            out.reason = "applyFailed"; //$NON-NLS-1$
            out.error = "Cleanup could not run (" + messageOf(failure) //$NON-NLS-1$
                + "). Nothing was deleted."; //$NON-NLS-1$
            return out;
        }
    }

    /**
     * Builds the answer for work whose outcome was not received by its caller. Lists contain only
     * what was actually recorded before the answer was formed; an empty list is not invented for a
     * status that says the work may still be running.
     *
     * @param detail the interruption or failure text
     * @param progress what the started work has recorded so far
     * @return an outcome with {@code status=outcomeUnknown}
     */
    private static Outcome outcomeUnknown(String detail, Progress progress)
    {
        Outcome out = new Outcome();
        out.status = "outcomeUnknown"; //$NON-NLS-1$
        out.reason = "applyOutcomeUnknown"; //$NON-NLS-1$
        String base = detail == null || detail.isBlank() ? "The cleanup outcome is unknown." : detail; //$NON-NLS-1$
        out.error = base + " The deletion may still be running on the EDT UI thread; do not retry " //$NON-NLS-1$
            + "blindly; call preview_cleanup to see the current plan." //$NON-NLS-1$
            + (progress.pointId != null
                ? " The restore point already created is pointId=" + progress.pointId + "." //$NON-NLS-1$ //$NON-NLS-2$
                : " No restore point has been created yet."); //$NON-NLS-1$
        out.pointId = progress.pointId;
        out.deleted.addAll(progress.deleted);
        out.failed.addAll(progress.failed);
        out.remaining.addAll(progress.remaining);
        out.failureReasons.putAll(progress.failureReasons);
        return out;
    }

    private static String messageOf(Throwable failure)
    {
        return failure.getMessage() == null || failure.getMessage().isBlank()
            ? failure.getClass().getSimpleName() : failure.getMessage();
    }

    /**
     * Runs the destructive half on the UI thread after the plan and digest checks.
     * <p>
     * Before every deletion the loop reads the call's cancellation flag, so an operator's cancel
     * stops the deletions that have not started yet: the outcome is then an exact partial with
     * the candidates it did not attempt. A refactoring that already started is not taken back.
     * The restore point id is written to the platform log immediately after the point is created
     * and before the first deletion. The final outcome is logged once when the deletions finish;
     * a failure after the point is logged separately with only the known lists and an unknown
     * status. Both records outlive an answer to the agent that was dropped while this work ran.
     * </p>
     *
     * @param session live session
     * @param expectedDigest the expected plan digest
     * @param progress mutable progress visible if the caller stops waiting while this work runs
     * @return the outcome
     */
    private static Outcome applyOnUi(Session session, String expectedDigest, Progress progress)
    {
        Plan plan;
        try
        {
            plan = session.plan();
        }
        catch (Throwable failure)
        {
            return refused("The plan could not be read (" + messageOf(failure) //$NON-NLS-1$
                + "). Nothing was deleted.", "planFailed"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (plan == null)
        {
            return refused("The plan could not be read. Nothing was deleted.", "planFailed"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (plan.error != null)
        {
            Outcome out = refused(plan.error, plan.reason == null ? "planRefused" : plan.reason); //$NON-NLS-1$
            out.plan = plan;
            return out;
        }
        if (!expectedDigest.equals(plan.planDigest))
        {
            Outcome out = refused("expectedPlanDigest does not match the current plan. Call " //$NON-NLS-1$
                + "preview_cleanup again and pass the new planDigest. Nothing was deleted.", //$NON-NLS-1$
                "planDigestMismatch"); //$NON-NLS-1$
            out.newPreviewRequired = true;
            out.plan = plan;
            return out;
        }
        if (plan.candidates.isEmpty())
        {
            Outcome out = refused("The current plan has no cleanup candidates; there is nothing to " //$NON-NLS-1$
                + "delete and no restore point was taken.", "noCandidates"); //$NON-NLS-1$
            out.plan = plan;
            return out;
        }

        // The plan just built in this UI run is the single pre-write model and source check.
        Map<String, String> problems;
        try
        {
            problems = session.removalProblems(plan);
        }
        catch (Throwable failure)
        {
            problems = new LinkedHashMap<>();
            problems.put("*", messageOf(failure)); //$NON-NLS-1$
        }
        if (problems != null && !problems.isEmpty())
        {
            Outcome out = refused("Some candidates can no longer be removed safely: " //$NON-NLS-1$
                + describeProblems(problems) + ". Nothing was deleted and no restore point was taken.", //$NON-NLS-1$
                "candidateNotRemovable"); //$NON-NLS-1$
            out.failureReasons.putAll(problems);
            out.plan = plan;
            return out;
        }

        Point point;
        try
        {
            point = session.createRestorePoint();
        }
        catch (Throwable failure)
        {
            point = new Point();
            point.error = messageOf(failure);
        }
        if (point == null || point.pointId == null || point.pointId.isBlank())
        {
            String why = point == null || point.error == null || point.error.isBlank()
                ? "no point id was returned" : point.error;
            Outcome out = refused("The restore point could not be created (" + why //$NON-NLS-1$
                + "); nothing was deleted.", "restorePointNotCreated"); //$NON-NLS-1$ //$NON-NLS-2$
            out.plan = plan;
            return out;
        }

        progress.pointId = point.pointId;
        try
        {
            return applyAfterRestorePoint(session, plan, point.pointId, progress);
        }
        catch (Throwable failure)
        {
            logInterrupted(plan, point.pointId, progress, failure);
            if (failure instanceof RuntimeException runtime)
            {
                throw runtime;
            }
            if (failure instanceof Error error)
            {
                throw error;
            }
            throw new IllegalStateException(failure);
        }
    }

    /**
     * Runs the deletions once the restore point exists. The point id is recorded before the first
     * deletion; a failure that escapes this method is logged separately by the caller as an
     * interrupted outcome, so the ordinary final record is not written twice.
     *
     * @param session live session
     * @param plan the fresh plan already accepted for deletion
     * @param pointId the created restore point
     * @param progress what this work has recorded so far
     * @return the outcome of the deletions
     */
    private static Outcome applyAfterRestorePoint(Session session, Plan plan, String pointId, Progress progress)
    {
        logRestorePoint(plan, pointId);
        Outcome out = new Outcome();
        out.plan = plan;
        out.pointId = pointId;
        // The call's cancellation flag travels to this thread together with the work
        // (ToolCallScope.carryCancellation in UiSync.call), so the operator's cancel is readable
        // between two deletions. The checkpoint goes before every deletion: a cancel that
        // arrived while the plan was read leaves everything in place.
        ToolCallScope scope = ToolCallScope.current();
        ToolCallScope.Cancellation cancellation = scope == null ? null : scope.cancellation();
        List<String> candidates = new ArrayList<>(plan.candidates);
        String stoppedBy = null;
        for (int i = 0; i < candidates.size(); i++)
        {
            String fqn = candidates.get(i);
            if (cancellation != null && cancellation.isCancelled())
            {
                String given = cancellation.reason();
                stoppedBy = given == null || given.isBlank() ? "no reason given" : given; //$NON-NLS-1$
                for (int j = i; j < candidates.size(); j++)
                {
                    // Not attempted, so not failed: the candidate goes to the remaining list.
                    out.remaining.add(candidates.get(j));
                    progress.remaining.add(candidates.get(j));
                }
                break;
            }
            StringBuilder why = new StringBuilder();
            boolean ok;
            try
            {
                ok = session.deleteObject(fqn, why);
            }
            catch (Throwable failure)
            {
                ok = false;
                why.append(messageOf(failure));
            }
            if (ok)
            {
                out.deleted.add(fqn);
                progress.deleted.add(fqn);
                continue;
            }
            String failureText = why.length() == 0 ? "deletion failed" : why.toString(); //$NON-NLS-1$
            out.failed.add(fqn);
            out.failureReasons.put(fqn, failureText);
            progress.failed.add(fqn);
            progress.failureReasons.put(fqn, failureText);
            for (int j = i + 1; j < candidates.size(); j++)
            {
                out.remaining.add(candidates.get(j));
                progress.remaining.add(candidates.get(j));
            }
            break;
        }
        if (!out.failed.isEmpty())
        {
            out.status = "partial"; //$NON-NLS-1$
            out.reason = "deletionFailed"; //$NON-NLS-1$
            out.error = "Cleanup stopped after deleting " + out.deleted.size() + " of " //$NON-NLS-1$
                + candidates.size() + " candidate(s): " + out.failed.size() + " failed and " //$NON-NLS-1$ //$NON-NLS-2$
                + out.remaining.size() + " remain. Restore point pointId=" + out.pointId //$NON-NLS-1$
                + " covers project files only; the infobase is not rolled back."; //$NON-NLS-1$
        }
        else if (stoppedBy != null)
        {
            out.status = "partial"; //$NON-NLS-1$
            out.reason = "cancelled"; //$NON-NLS-1$
            out.error = "Cleanup stopped on a cancellation request (" + stoppedBy //$NON-NLS-1$
                + ") after deleting " + out.deleted.size() + " of " + candidates.size() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + " candidate(s); " + out.remaining.size() + " remain and were not attempted. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Restore point pointId=" + out.pointId //$NON-NLS-1$
                + " covers project files only; the infobase is not rolled back."; //$NON-NLS-1$
        }
        else
        {
            out.status = "applied"; //$NON-NLS-1$
            out.reason = null;
            out.error = null;
        }
        logApplied(out);
        return out;
    }

    /**
     * Records the restore point immediately after it was created and before the first deletion.
     * The answer to the agent can be lost while this UI work is still running, and a later failure
     * must not take the id with it. This is not the final outcome record.
     *
     * @param plan the plan being applied
     * @param pointId the created restore point
     */
    private static void logRestorePoint(Plan plan, String pointId)
    {
        try
        {
            Activator.logInfo("Extension cleanup restore point: project=" + plan.extension //$NON-NLS-1$
                + " pointId=" + pointId); //$NON-NLS-1$
        }
        catch (RuntimeException notLogged)
        {
            // Logging is best effort; an unavailable logger must not change the cleanup.
        }
    }

    /**
     * Records an unexpected failure after the restore point exists, when the ordinary final
     * outcome was not produced or logged. Only the lists recorded before the failure are named,
     * alongside the unknown status and {@code final=false}; an empty known list is not presented
     * as an exact result. This path does not write the ordinary final record.
     *
     * @param plan the plan being applied
     * @param pointId the restore point created before the failure
     * @param progress what the work had recorded before the failure
     * @param failure what stopped the work
     */
    private static void logInterrupted(Plan plan, String pointId, Progress progress, Throwable failure)
    {
        try
        {
            Activator.logInfo("Extension cleanup apply interrupted: project=" + plan.extension //$NON-NLS-1$
                + " status=outcomeUnknown pointId=" + pointId //$NON-NLS-1$
                + " final=false" //$NON-NLS-1$
                + " deletedKnown=" + progress.deleted + " failedKnown=" + progress.failed //$NON-NLS-1$ //$NON-NLS-2$
                + " remainingKnown=" + progress.remaining //$NON-NLS-1$
                + " cause=" + messageOf(failure)); //$NON-NLS-1$
        }
        catch (RuntimeException notLogged)
        {
            // Logging is best effort; an unavailable logger must not replace the failure.
        }
    }

    /**
     * Leaves one line in the platform log for an apply that reached its deletions. The answer to
     * the agent can be dropped: an operator signal takes its place, or the server cuts the
     * exchange at its deadline. The restore point and the exact lists must outlive that, and the
     * log is where they are found again.
     *
     * @param out the outcome of the deletions, with its plan
     */
    private static void logApplied(Outcome out)
    {
        try
        {
            Activator.logInfo("Extension cleanup apply: project=" + out.plan.extension //$NON-NLS-1$
                + " status=" + out.status //$NON-NLS-1$
                + (out.reason == null ? "" : " reason=" + out.reason) //$NON-NLS-1$ //$NON-NLS-2$
                + " pointId=" + out.pointId //$NON-NLS-1$
                + " deleted=" + out.deleted + " failed=" + out.failed //$NON-NLS-1$ //$NON-NLS-2$
                + " remaining=" + out.remaining); //$NON-NLS-1$
        }
        catch (RuntimeException notLogged)
        {
            // The outcome is still the agent's answer. A log that could not be written must not
            // replace it with a failure.
        }
    }

    /**
     * Builds the session that acts on the live EDT extension. Methods that touch the model are
     * meant to be called through {@code UiSync.call}; apply already does so.
     *
     * @param extension extension project
     * @param baseProjectName base project name, or null to derive
     * @return the session
     */
    public static Session session(IProject extension, String baseProjectName)
    {
        return new Session()
        {
            @Override
            public Plan plan()
            {
                return preview(extension, baseProjectName);
            }

            @Override
            public Map<String, String> removalProblems(Plan plan)
            {
                // The plan was just built in this same UI run; re-reading the model and all src/
                // files here would only double the cost of apply. Its candidate assessment is the
                // pre-write removability check.
                return new LinkedHashMap<>();
            }

            @Override
            public Point createRestorePoint()
            {
                Point point = new Point();
                MergeRestorePoint.Created created = MergeRestorePoint.create(extension);
                if (created.error != null)
                {
                    point.error = created.error;
                }
                else
                {
                    point.pointId = created.pointId;
                }
                return point;
            }

            @Override
            public boolean deleteObject(String fqn, StringBuilder reason)
            {
                Map<String, String> params = new HashMap<>();
                params.put("projectName", extension.getName()); //$NON-NLS-1$
                params.put("objectFqn", fqn); //$NON-NLS-1$
                params.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
                String answer = new MetadataObjectDeleter().execute(params);
                try
                {
                    JsonElement parsed = JsonParser.parseString(answer);
                    if (parsed.isJsonObject())
                    {
                        JsonObject object = parsed.getAsJsonObject();
                        JsonElement success = object.get("success"); //$NON-NLS-1$
                        if (success != null && success.isJsonPrimitive()
                            && success.getAsJsonPrimitive().isBoolean() && success.getAsBoolean())
                        {
                            return true;
                        }
                        JsonElement error = object.get("error"); //$NON-NLS-1$
                        reason.append(error != null && !error.isJsonNull() ? error.getAsString()
                            : answer);
                        return false;
                    }
                }
                catch (RuntimeException notJson)
                {
                    // Fall through to the raw answer, which is a failure because success was not
                    // proven.
                }
                reason.append(answer);
                return false;
            }
        };
    }

    /**
     * Verifies one adopted object against its base object.
     *
     * @param ext extension object
     * @param base base object
     * @param fqn address for the answer
     * @param depth nesting depth
     * @return the exclusion, or null when the object passed
     */
    private static Excluded verifyObject(MdObject ext, MdObject base, String fqn, int depth)
    {
        if (depth > MAX_CHILD_DEPTH)
        {
            return new Excluded(fqn, "comparisonDepthExceeded"); //$NON-NLS-1$
        }
        EObject block = ext.getExtension();
        if (block == null)
        {
            if (depth == 0)
            {
                return new Excluded(fqn, "extensionBlockMissing"); //$NON-NLS-1$
            }
            // A borrowed child without a block records "take everything from the base".
        }
        else
        {
            if (!(block instanceof MdObjectExtension))
            {
                return new Excluded(fqn, "extensionBlockTypeNotCompared") //$NON-NLS-1$
                    .detail(block.eClass().getName());
            }
            List<String> overrides = blockOverrides(block, depth == 0);
            if (!overrides.isEmpty())
            {
                return new Excluded(fqn, "propertyOverride").details(overrides); //$NON-NLS-1$
            }
        }

        for (EReference reference : ext.eClass().getEAllReferences())
        {
            if (reference.isDerived() || reference.isTransient() || !reference.isContainment())
            {
                continue;
            }
            String name = reference.getName();
            if ("extension".equals(name) || GENERATED_CONTAINMENTS.contains(name)) //$NON-NLS-1$
            {
                continue;
            }
            Object value = ext.eGet(reference, false);
            if (value == null)
            {
                continue;
            }
            if (reference.isMany())
            {
                Collection<?> items = value instanceof Collection<?> collection ? collection : List.of();
                if (items.isEmpty())
                {
                    continue;
                }
                if (!SIMPLE_CHILD_COLLECTIONS.contains(name))
                {
                    return new Excluded(fqn, "childCollectionNotCompared") //$NON-NLS-1$
                        .detail(name);
                }
                for (Object item : items)
                {
                    if (!(item instanceof MdObject child))
                    {
                        return new Excluded(fqn, "childNotMetadataObject").detail(name); //$NON-NLS-1$
                    }
                    String childName = child.getName() == null ? "" : child.getName(); //$NON-NLS-1$
                    String childFqn = fqn + "." + name + "." + childName; //$NON-NLS-1$ //$NON-NLS-2$
                    java.util.UUID link = child.getExtendedConfigurationObject();
                    if (link == null)
                    {
                        return new Excluded(fqn, "ownChildNotAllowed").detail(childFqn); //$NON-NLS-1$
                    }
                    if (!isAdopted(child))
                    {
                        return new Excluded(fqn, "childNotAdopted").detail(childFqn); //$NON-NLS-1$
                    }
                    MdObject baseChild = findChildByUuid(base, reference, link);
                    if (baseChild == null)
                    {
                        return new Excluded(fqn, "childBaseNotFound").detail(childFqn); //$NON-NLS-1$
                    }
                    if (!childName.equals(baseChild.getName()))
                    {
                        return new Excluded(fqn, "childNameDiffers").detail(childFqn); //$NON-NLS-1$
                    }
                    Excluded bad = verifyObject(child, baseChild, childFqn, depth + 1);
                    if (bad != null)
                    {
                        // Report the exclusion against the top-level candidate being assessed,
                        // with the child address and its details kept beside it.
                        Excluded owner = new Excluded(fqn, bad.reason);
                        owner.detail("child: " + childFqn); //$NON-NLS-1$
                        owner.details(bad.details);
                        return owner;
                    }
                }
            }
            else if (value instanceof EObject)
            {
                return new Excluded(fqn, "containmentNotCompared").detail(name); //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * Lists the non-empty override records in an extension block. The adoption marker itself is
     * allowed: it is {@code extendedConfigurationObject=CHECKED} on a top-level object, and a
     * borrowed child may carry that state or none.
     *
     * @param block the extension block
     * @param topLevel true for the adopted top-level object
     * @return feature descriptions that record an override, empty when none do
     */
    private static List<String> blockOverrides(EObject block, boolean topLevel)
    {
        List<String> overrides = new ArrayList<>();
        for (EStructuralFeature feature : block.eClass().getEAllStructuralFeatures())
        {
            if (feature.isDerived() || feature.isTransient())
            {
                continue;
            }
            String name = feature.getName();
            Object value = block.eGet(feature, false);
            if ("extendedConfigurationObject".equals(name)) //$NON-NLS-1$
            {
                if (topLevel)
                {
                    if (value != MdPropertyState.CHECKED)
                    {
                        overrides.add(name + "=" + stateName(value)); //$NON-NLS-1$
                    }
                }
                else if (value instanceof MdPropertyState state && state != MdPropertyState.NONE
                    && state != MdPropertyState.CHECKED)
                {
                    overrides.add(name + "=" + stateName(value)); //$NON-NLS-1$
                }
                continue;
            }
            if (value == null)
            {
                continue;
            }
            if (value instanceof MdPropertyState state)
            {
                if (state != MdPropertyState.NONE)
                {
                    overrides.add(name + "=" + state.getName()); //$NON-NLS-1$
                }
                continue;
            }
            if (feature.isMany())
            {
                if (value instanceof Collection<?> collection && !collection.isEmpty())
                {
                    overrides.add(name);
                }
                continue;
            }
            if (value instanceof Boolean flag)
            {
                if (flag.booleanValue())
                {
                    overrides.add(name);
                }
                continue;
            }
            if (value instanceof EObject nested)
            {
                if (hasSubstance(nested))
                {
                    overrides.add(name);
                }
                continue;
            }
            Object defaultValue = feature.getDefaultValue();
            if (!value.equals(defaultValue))
            {
                overrides.add(name);
            }
        }
        return overrides;
    }

    /**
     * Whether an EMF object carries any non-default content.
     *
     * @param object the object
     * @return true for non-empty lists, non-zero numbers, true flags, nested content or non-default scalars
     */
    private static boolean hasSubstance(EObject object)
    {
        for (EStructuralFeature feature : object.eClass().getEAllStructuralFeatures())
        {
            if (feature.isDerived() || feature.isTransient())
            {
                continue;
            }
            Object value = object.eGet(feature, false);
            if (value == null)
            {
                continue;
            }
            if (feature.isMany())
            {
                if (value instanceof Collection<?> collection && !collection.isEmpty())
                {
                    return true;
                }
                continue;
            }
            if (value instanceof MdPropertyState state)
            {
                if (state != MdPropertyState.NONE)
                {
                    return true;
                }
                continue;
            }
            if (value instanceof EObject nested)
            {
                if (hasSubstance(nested))
                {
                    return true;
                }
                continue;
            }
            if (value instanceof Boolean flag)
            {
                if (flag.booleanValue())
                {
                    return true;
                }
                continue;
            }
            if (value instanceof Number number)
            {
                if (number.doubleValue() != 0d)
                {
                    return true;
                }
                continue;
            }
            if (value instanceof String text)
            {
                if (!text.isEmpty())
                {
                    return true;
                }
                continue;
            }
            if (!value.equals(feature.getDefaultValue()))
            {
                return true;
            }
        }
        return false;
    }

    private static String stateName(Object state)
    {
        return state instanceof MdPropertyState propertyState ? propertyState.getName()
            : String.valueOf(state);
    }

    private static boolean isAdopted(MdObject object)
    {
        try
        {
            ObjectBelonging belonging = object.getObjectBelonging();
            return belonging != null && "ADOPTED".equalsIgnoreCase(String.valueOf(belonging)); //$NON-NLS-1$
        }
        catch (RuntimeException | LinkageError cannotTell)
        {
            return false;
        }
    }

    private static List<? extends MdObject> baseObjects(Configuration baseConfig, String type)
    {
        try
        {
            return MetadataTypeCatalog.getObjects(baseConfig, type);
        }
        catch (RuntimeException noSuchCollection)
        {
            return null;
        }
    }

    private static MdObject findByUuid(List<? extends MdObject> objects, java.util.UUID uuid)
    {
        if (objects == null || uuid == null)
        {
            return null;
        }
        for (MdObject object : objects)
        {
            if (object != null && uuid.equals(object.getUuid()))
            {
                return object;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static MdObject findChildByUuid(MdObject base, EReference reference, java.util.UUID uuid)
    {
        Object value = base.eGet(reference, false);
        if (value instanceof Collection<?> items)
        {
            for (Object item : items)
            {
                if (item instanceof MdObject child && uuid.equals(child.getUuid()))
                {
                    return child;
                }
            }
        }
        else if (value instanceof MdObject child && uuid.equals(child.getUuid()))
        {
            return child;
        }
        return null;
    }

    private static boolean ownsInterceptor(Set<String> owners, String fqn)
    {
        for (String owner : owners)
        {
            if (owner.equals(fqn) || owner.startsWith(fqn + ".")) //$NON-NLS-1$
            {
                return true;
            }
        }
        return false;
    }

    private static String ownerFqnOfModule(String projectName, String modulePath)
    {
        String relative = modulePath;
        String prefix = "/" + projectName + "/"; //$NON-NLS-1$ //$NON-NLS-2$
        if (relative.startsWith(prefix))
        {
            relative = relative.substring(prefix.length());
        }
        if (relative.startsWith("src/")) //$NON-NLS-1$
        {
            relative = relative.substring(4);
        }
        String[] segments = relative.split("/"); //$NON-NLS-1$
        if (segments.length < 2)
        {
            return null;
        }
        String type = MetadataTypeCatalog.getTypeByDirectoryName(segments[0]);
        return type == null ? null : type + "." + segments[1]; //$NON-NLS-1$
    }

    private static String typeOf(String fqn)
    {
        int dot = fqn.indexOf('.');
        return dot < 0 ? fqn : fqn.substring(0, dot);
    }

    private static String shortName(String fqn)
    {
        int dot = fqn.indexOf('.');
        return dot < 0 ? fqn : fqn.substring(dot + 1);
    }

    private static void sortExcluded(List<Excluded> excluded)
    {
        excluded.sort(Comparator.comparing((Excluded row) -> row.fqn).thenComparing(row -> row.reason));
    }

    private static Outcome refused(String error, String reason)
    {
        Outcome out = new Outcome();
        out.status = "refused"; //$NON-NLS-1$
        out.error = error;
        out.reason = reason;
        return out;
    }

    private static String describeProblems(Map<String, String> problems)
    {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, String> entry : problems.entrySet())
        {
            parts.add(entry.getKey() + ": " + entry.getValue()); //$NON-NLS-1$
        }
        return String.join("; ", parts); //$NON-NLS-1$
    }

    /**
     * Reads every regular file under the extension {@code src} once. The same index serves every
     * candidate of the plan and the object-source checks.
     *
     * @param srcRoot extension {@code src} directory
     * @return the index, with {@link SourceIndex#error} set when the tree is unavailable or a file
     *         cannot be read reliably
     */
    static SourceIndex readSourceIndex(Path srcRoot)
    {
        SourceIndex index = new SourceIndex(srcRoot);
        if (srcRoot == null || !Files.isDirectory(srcRoot))
        {
            index.error = "the extension source directory is not available"; //$NON-NLS-1$
            return index;
        }
        try (Stream<Path> walk = Files.walk(srcRoot))
        {
            for (Path file : walk.filter(Files::isRegularFile).sorted().toList())
            {
                String relative = srcRoot.relativize(file).toString().replace('\\', '/');
                if (Files.size(file) > MAX_SCANNED_FILE_BYTES)
                {
                    index.error = "the file is too large to scan reliably: " + relative; //$NON-NLS-1$
                    index.files.clear();
                    return index;
                }
                String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                index.files.add(new IndexedFile(relative, text));
            }
        }
        catch (IOException e)
        {
            index.error = "the extension sources could not be read (" + e.getMessage() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
            index.files.clear();
        }
        index.files.sort(Comparator.comparing(file -> file.relative));
        return index;
    }

    /**
     * Returns whether an object's source directory holds only its own {@code .mdo}.
     *
     * @param srcRoot extension {@code src} directory
     * @param objectDir project-relative object directory
     * @param name object name
     * @return problems, empty when the directory is exactly as expected
     */
    static List<String> objectSourceProblems(Path srcRoot, String objectDir, String name)
    {
        SourceIndex index = readSourceIndex(srcRoot);
        if (index.error != null)
        {
            return List.of(index.error);
        }
        return objectSourceProblems(index, objectDir, name);
    }

    /**
     * Returns whether an object's source directory holds only its own {@code .mdo}, from the
     * already read source index.
     *
     * @param index the source index
     * @param objectDir project-relative object directory
     * @param name object name
     * @return problems, empty when the directory is exactly as expected
     */
    private static List<String> objectSourceProblems(SourceIndex index, String objectDir, String name)
    {
        List<String> problems = new ArrayList<>();
        String prefix = objectDir + "/"; //$NON-NLS-1$
        List<String> files = new ArrayList<>();
        for (IndexedFile file : index.files)
        {
            if (file.relative.startsWith(prefix))
            {
                files.add(file.relative.substring(prefix.length()));
            }
        }
        if (files.isEmpty())
        {
            problems.add("the object source directory is missing: " + objectDir); //$NON-NLS-1$
            return problems;
        }
        String expected = name + ".mdo"; //$NON-NLS-1$
        Collections.sort(files);
        if (!files.contains(expected))
        {
            problems.add("the object source file is missing: " + objectDir + "/" + expected); //$NON-NLS-1$ //$NON-NLS-2$
        }
        for (String file : files)
        {
            if (!expected.equals(file))
            {
                problems.add("unexpected object source file: " + objectDir + "/" + file); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return problems;
    }

    /**
     * Searches every file under the extension {@code src} except the candidate's own directory for
     * a whole-identifier mention of its name or FQN. Plain object declaration lines in
     * {@code Configuration.mdo} are structural lists, not references, and are ignored. This
     * convenience entry reads the tree once for a single candidate; a plan uses one
     * {@link SourceIndex} for every candidate.
     *
     * @param srcRoot extension {@code src} directory
     * @param fqn candidate FQN
     * @param name candidate short name
     * @param objectDir candidate project-relative object directory
     * @return matches or the reason the scan is not trustworthy
     */
    public static SourceScan scanReferences(Path srcRoot, String fqn, String name, String objectDir)
    {
        SourceIndex index = readSourceIndex(srcRoot);
        if (index.error != null)
        {
            SourceScan result = new SourceScan();
            result.error = index.error;
            return result;
        }
        return scanIndex(index, fqn, name, objectDir);
    }

    /**
     * Searches the already read source index for one candidate.
     *
     * @param index the source index
     * @param fqn candidate FQN
     * @param name candidate short name
     * @param objectDir candidate project-relative object directory
     * @return matches or the reason the scan is not trustworthy
     */
    private static SourceScan scanIndex(SourceIndex index, String fqn, String name, String objectDir)
    {
        SourceScan result = new SourceScan();
        String ownPrefix = objectDir + "/"; //$NON-NLS-1$
        Pattern byName = identifierPattern(name);
        Pattern byFqn = identifierPattern(fqn);
        for (IndexedFile file : index.files)
        {
            if (file.relative.equals(objectDir) || file.relative.startsWith(ownPrefix))
            {
                continue;
            }
            boolean configuration = "Configuration/Configuration.mdo".equals(file.relative); //$NON-NLS-1$
            String[] lines = file.text.split("\\r?\\n|\\r", -1); //$NON-NLS-1$
            for (String line : lines)
            {
                if (configuration && isPlainDeclaration(line, fqn))
                {
                    continue;
                }
                if (byName.matcher(line).find() || byFqn.matcher(line).find())
                {
                    result.matches.add(file.relative);
                    break;
                }
            }
        }
        return result;
    }

    private static Pattern identifierPattern(String token)
    {
        return Pattern.compile("(?<![\\p{L}\\p{N}_])" + Pattern.quote(token) //$NON-NLS-1$
            + "(?![\\p{L}\\p{N}_])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE); //$NON-NLS-1$
    }

    private static boolean isPlainDeclaration(String line, String fqn)
    {
        String trimmed = line.trim();
        int open = trimmed.indexOf('>');
        int close = trimmed.lastIndexOf('<');
        if (open <= 0 || close <= open || !trimmed.startsWith("<") || !trimmed.endsWith(">")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return false;
        }
        return trimmed.substring(open + 1, close).trim().equals(fqn);
    }

    /**
     * SHA-256 of the sorted paths, sizes and bytes of every regular file under a source tree.
     *
     * @param root the source directory
     * @return hex digest
     * @throws IOException when a file cannot be read
     */
    static String sourceFingerprint(Path root) throws IOException
    {
        MessageDigest sha = sha256();
        try (Stream<Path> walk = Files.walk(root))
        {
            List<Path> files = walk.filter(Files::isRegularFile).sorted().toList();
            byte[] buffer = new byte[8192];
            for (Path file : files)
            {
                String relative = root.relativize(file).toString().replace('\\', '/');
                sha.update(relative.getBytes(StandardCharsets.UTF_8));
                sha.update((byte)0);
                try (InputStream input = Files.newInputStream(file))
                {
                    int read;
                    while ((read = input.read(buffer)) >= 0)
                    {
                        sha.update(buffer, 0, read);
                    }
                }
                sha.update((byte)0);
            }
        }
        return hex(sha.digest());
    }

    private static final class ObjectCounts
    {
        String digest;
        int objects;
        String state;
    }

    private static ObjectCounts objectCounts(Configuration config, boolean includeAdoption)
    {
        List<String> lines = new ArrayList<>();
        for (String type : MetadataTypeCatalog.getAllEnglishSingularNames())
        {
            List<? extends MdObject> objects;
            try
            {
                objects = MetadataTypeCatalog.getObjects(config, type);
            }
            catch (RuntimeException noSuchCollection)
            {
                continue;
            }
            if (objects == null)
            {
                continue;
            }
            for (MdObject object : objects)
            {
                if (object == null)
                {
                    continue;
                }
                StringBuilder line = new StringBuilder(type).append('|').append(object.getName()) //$NON-NLS-1$
                    .append('|').append(object.getUuid());
                if (includeAdoption)
                {
                    line.append('|').append(object.getObjectBelonging()).append('|') //$NON-NLS-1$
                        .append(object.getExtendedConfigurationObject());
                }
                lines.add(line.toString());
            }
        }
        Collections.sort(lines);
        ObjectCounts counts = new ObjectCounts();
        counts.objects = lines.size();
        counts.state = String.join("\n", lines); //$NON-NLS-1$
        counts.digest = sha256Hex(counts.state);
        return counts;
    }

    private static String planDigest(Plan plan)
    {
        StringBuilder text = new StringBuilder("extension-cleanup-plan-v1\n"); //$NON-NLS-1$
        text.append("extension=").append(plan.extension).append('\n'); //$NON-NLS-1$
        text.append("base=").append(plan.base).append('\n'); //$NON-NLS-1$
        text.append("extensionState=").append(stateText(plan.extensionState)).append('\n'); //$NON-NLS-1$
        text.append("baseState=").append(stateText(plan.baseState)).append('\n'); //$NON-NLS-1$
        for (String candidate : plan.candidates)
        {
            text.append("candidate=").append(candidate).append('\n'); //$NON-NLS-1$
        }
        for (Excluded excluded : plan.excluded)
        {
            text.append("excluded=").append(excluded.fqn).append('|').append(excluded.reason) //$NON-NLS-1$
                .append('\n');
        }
        return sha256Hex(text.toString());
    }

    private static String stateText(Map<String, Object> state)
    {
        StringBuilder text = new StringBuilder();
        for (Map.Entry<String, Object> entry : new java.util.TreeMap<>(state).entrySet())
        {
            text.append(entry.getKey()).append('=').append(entry.getValue()).append(';'); //$NON-NLS-1$
        }
        return text.toString();
    }

    private static MessageDigest sha256()
    {
        try
        {
            return MessageDigest.getInstance("SHA-256"); //$NON-NLS-1$
        }
        catch (NoSuchAlgorithmException impossible)
        {
            throw new IllegalStateException("SHA-256 is required by every Java runtime", impossible); //$NON-NLS-1$
        }
    }

    private static String sha256Hex(String text)
    {
        MessageDigest sha = sha256();
        return hex(sha.digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static String hex(byte[] bytes)
    {
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte value : bytes)
        {
            hex.append(Character.forDigit((value >> 4) & 0xF, 16));
            hex.append(Character.forDigit(value & 0xF, 16));
        }
        return hex.toString();
    }
}
