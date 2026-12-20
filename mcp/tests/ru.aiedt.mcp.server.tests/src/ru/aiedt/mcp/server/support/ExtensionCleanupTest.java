/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.eclipse.core.runtime.ILogListener;
import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.extension.BasicFeatureExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.CatalogExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.MdClassExtensionFactory;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;

import ru.aiedt.mcp.server.Activator;

/**
 * The cleanup rules, the source scans and the guarded apply run on plain data where possible, so
 * they are exercised without a live EDT workspace. A model is built with the EMF factories and the
 * source scans use a temporary directory; the live deletion itself is a live-stand check.
 */
public class ExtensionCleanupTest
{
    private static final UUID BASE_UUID = UUID.fromString("00000000-0000-0000-0000-000000000101"); //$NON-NLS-1$

    private static final UUID BASE_ATTR_UUID = UUID.fromString("00000000-0000-0000-0000-000000000102"); //$NON-NLS-1$

    private static final UUID EXT_UUID = UUID.fromString("00000000-0000-0000-0000-000000000201"); //$NON-NLS-1$

    private static final UUID EXT_ATTR_UUID = UUID.fromString("00000000-0000-0000-0000-000000000202"); //$NON-NLS-1$

    private static Catalog baseCatalog(String name, UUID uuid)
    {
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName(name);
        catalog.setUuid(uuid);
        return catalog;
    }

    private static CatalogAttribute baseAttribute(String name, UUID uuid)
    {
        CatalogAttribute attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        attribute.setName(name);
        attribute.setUuid(uuid);
        return attribute;
    }

    private static CatalogExtension cleanCatalogBlock()
    {
        CatalogExtension block = MdClassExtensionFactory.eINSTANCE.createCatalogExtension();
        block.setExtendedConfigurationObject(MdPropertyState.CHECKED);
        return block;
    }

    private static Catalog borrowedCatalog(String name, UUID uuid, UUID baseUuid, CatalogExtension block)
    {
        Catalog catalog = baseCatalog(name, uuid);
        catalog.setObjectBelonging(ObjectBelonging.ADOPTED);
        catalog.setExtendedConfigurationObject(baseUuid);
        catalog.setExtension(block);
        return catalog;
    }

    private static CatalogAttribute borrowedAttribute(String name, UUID uuid, UUID baseUuid,
        BasicFeatureExtension block)
    {
        CatalogAttribute attribute = baseAttribute(name, uuid);
        attribute.setObjectBelonging(ObjectBelonging.ADOPTED);
        attribute.setExtendedConfigurationObject(baseUuid);
        if (block != null)
        {
            attribute.setExtension(block);
        }
        return attribute;
    }

    private static Configuration configuration(Catalog... catalogs)
    {
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        for (Catalog catalog : catalogs)
        {
            configuration.getCatalogs().add(catalog);
        }
        return configuration;
    }

    private static Catalog baseWithAttribute(String extra)
    {
        Catalog base = baseCatalog("Products", BASE_UUID);
        base.getAttributes().add(baseAttribute("Price", BASE_ATTR_UUID));
        if (extra != null)
        {
            base.getAttributes().add(baseAttribute(extra, UUID.fromString("00000000-0000-0000-0000-000000000103"))); //$NON-NLS-1$
        }
        return base;
    }

    private static Catalog cleanBorrowed()
    {
        Catalog borrowed = borrowedCatalog("Products", EXT_UUID, BASE_UUID, cleanCatalogBlock());
        borrowed.getAttributes().add(borrowedAttribute("Price", EXT_ATTR_UUID, BASE_ATTR_UUID, null));
        return borrowed;
    }

    private static ExtensionCleanup.Excluded excludedFor(ExtensionCleanup.Assessment assessment,
        String fqn)
    {
        for (ExtensionCleanup.Excluded row : assessment.excluded)
        {
            if (row.fqn.equals(fqn))
            {
                return row;
            }
        }
        return null;
    }

    /**
     * The reference set: a clean borrowed catalog is a candidate even when the base has an extra
     * child the extension did not borrow, and any override or own child excludes the object.
     */
    @Test
    public void theReferenceCandidateSetMatchesTheExpectedOne()
    {
        Configuration base = configuration(baseWithAttribute("Unborrowed")); //$NON-NLS-1$
        Configuration ext = configuration(cleanBorrowed());
        ExtensionCleanup.Assessment assessment = ExtensionCleanup.assessModel(ext, base);
        assertEquals(List.of("Catalog.Products"), assessment.candidates); //$NON-NLS-1$

        Catalog modified = borrowedCatalog("Changed", UUID.randomUUID(), //$NON-NLS-1$
            UUID.fromString("00000000-0000-0000-0000-000000000301"), cleanCatalogBlock()); //$NON-NLS-1$
        Catalog changedBase = baseCatalog("Changed", UUID.fromString("00000000-0000-0000-0000-000000000301")); //$NON-NLS-1$ //$NON-NLS-2$
        CatalogExtension changedBlock = (CatalogExtension)modified.getExtension();
        changedBlock.setCodeLength(MdPropertyState.CHECKED);
        Configuration ext2 = configuration(cleanBorrowed(), modified);
        Configuration base2 = configuration(baseWithAttribute("Unborrowed"), changedBase); //$NON-NLS-1$

        ExtensionCleanup.Assessment second = ExtensionCleanup.assessModel(ext2, base2);
        assertEquals(List.of("Catalog.Products"), second.candidates); //$NON-NLS-1$
        ExtensionCleanup.Excluded excluded = excludedFor(second, "Catalog.Changed"); //$NON-NLS-1$
        assertNotNull(excluded);
        assertEquals("propertyOverride", excluded.reason); //$NON-NLS-1$
    }

    /** An object owning an interceptor is not offered for deletion. */
    @Test
    public void anObjectWithAnInterceptorIsNotACandidate()
    {
        Configuration base = configuration(baseWithAttribute(null));
        Configuration ext = configuration(cleanBorrowed());
        ExtensionCleanup.Assessment assessment = ExtensionCleanup.assessModel(ext, base);
        ExtensionCleanup.applyDependencies(assessment, Set.of("Catalog.Products"), null); //$NON-NLS-1$
        assertTrue(assessment.candidates.isEmpty());
        assertEquals("interceptor", excludedFor(assessment, "Catalog.Products").reason); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A native child, including a prefixed one, is an extension change and not a candidate. */
    @Test
    public void aNativePrefixedChildExcludesItsOwner()
    {
        Configuration base = configuration(baseWithAttribute(null));
        Catalog borrowed = cleanBorrowed();
        CatalogAttribute own = baseAttribute("Ext_Extra", UUID.randomUUID()); //$NON-NLS-1$
        own.setObjectBelonging(ObjectBelonging.NATIVE);
        borrowed.getAttributes().add(own);
        ExtensionCleanup.Assessment assessment =
            ExtensionCleanup.assessModel(configuration(borrowed), base);
        assertTrue(assessment.candidates.isEmpty());
        ExtensionCleanup.Excluded excluded = excludedFor(assessment, "Catalog.Products"); //$NON-NLS-1$
        assertNotNull(excluded);
        assertEquals("ownChildNotAllowed", excluded.reason); //$NON-NLS-1$
    }

    /** A reference outside the candidate's own directory excludes it; own files do not count. */
    @Test
    public void aReferenceInAnotherExtensionFileExcludesTheCandidate() throws Exception
    {
        Configuration base = configuration(baseWithAttribute(null));
        Configuration ext = configuration(cleanBorrowed());
        ExtensionCleanup.Assessment assessment = ExtensionCleanup.assessModel(ext, base);
        Path root = Files.createTempDirectory("aiedt-cleanup-dependency"); //$NON-NLS-1$
        try
        {
            Path src = root.resolve("src"); //$NON-NLS-1$
            Files.createDirectories(src.resolve("Catalogs/Products")); //$NON-NLS-1$
            Files.writeString(src.resolve("Catalogs/Products/Products.mdo"), //$NON-NLS-1$
                "<name>Products</name>\n", StandardCharsets.UTF_8); //$NON-NLS-1$
            Files.createDirectories(src.resolve("CommonModules/Use")); //$NON-NLS-1$
            Files.writeString(src.resolve("CommonModules/Use/Module.bsl"), //$NON-NLS-1$
                "// uses Catalog.Products\n", StandardCharsets.UTF_8); //$NON-NLS-1$
            ExtensionCleanup.SourceIndex index = ExtensionCleanup.readSourceIndex(src);
            assertNull(index.error);
            ExtensionCleanup.applyDependencies(assessment, Set.of(), index);
            assertTrue(assessment.candidates.isEmpty());
            ExtensionCleanup.Excluded excluded = excludedFor(assessment, "Catalog.Products"); //$NON-NLS-1$
            assertEquals("referencedByExtensionSource", excluded.reason); //$NON-NLS-1$
            assertTrue(excluded.details.contains("CommonModules/Use/Module.bsl")); //$NON-NLS-1$
        }
        finally
        {
            deleteTree(root);
        }
    }

    /** A child linked by UUID but not marked adopted is not accepted as a borrowed child. */
    @Test
    public void aChildLinkedByUuidButNotAdoptedExcludesItsOwner()
    {
        Configuration base = configuration(baseWithAttribute(null));
        Catalog borrowed = cleanBorrowed();
        CatalogAttribute child = borrowedAttribute("Price", EXT_ATTR_UUID, BASE_ATTR_UUID, null); //$NON-NLS-1$
        child.setObjectBelonging(ObjectBelonging.NATIVE);
        borrowed.getAttributes().clear();
        borrowed.getAttributes().add(child);
        ExtensionCleanup.Assessment assessment =
            ExtensionCleanup.assessModel(configuration(borrowed), base);
        assertTrue(assessment.candidates.isEmpty());
        ExtensionCleanup.Excluded excluded = excludedFor(assessment, "Catalog.Products"); //$NON-NLS-1$
        assertNotNull(excluded);
        assertEquals("childNotAdopted", excluded.reason); //$NON-NLS-1$
    }

    /** A borrowed attribute with a recorded override excludes its owner. */
    @Test
    public void anOverriddenBorrowedChildExcludesItsOwner()
    {
        Configuration base = configuration(baseWithAttribute(null));
        Catalog borrowed = cleanBorrowed();
        BasicFeatureExtension block = MdClassExtensionFactory.eINSTANCE.createBasicFeatureExtension();
        block.setSynonym(MdPropertyState.CHECKED);
        borrowed.getAttributes().clear();
        borrowed.getAttributes().add(borrowedAttribute("Price", EXT_ATTR_UUID, BASE_ATTR_UUID, block)); //$NON-NLS-1$
        ExtensionCleanup.Assessment assessment =
            ExtensionCleanup.assessModel(configuration(borrowed), base);
        assertTrue(assessment.candidates.isEmpty());
        ExtensionCleanup.Excluded excluded = excludedFor(assessment, "Catalog.Products"); //$NON-NLS-1$
        assertNotNull(excluded);
        assertEquals("propertyOverride", excluded.reason); //$NON-NLS-1$
        assertTrue(excluded.details.toString(), excluded.details.contains("synonym=Checked")); //$NON-NLS-1$
    }

    /** A borrowed form is not compared deeply: the object carrying one is excluded, not guessed. */
    @Test
    public void aBorrowedFormCollectionIsNotSilentlyTreatedAsEqual()
    {
        Configuration base = configuration(baseWithAttribute(null));
        Catalog borrowed = cleanBorrowed();
        borrowed.getForms().add(borrowedCatalogLikeForm());
        ExtensionCleanup.Assessment assessment =
            ExtensionCleanup.assessModel(configuration(borrowed), base);
        assertTrue(assessment.candidates.isEmpty());
        ExtensionCleanup.Excluded excluded = excludedFor(assessment, "Catalog.Products"); //$NON-NLS-1$
        assertEquals("childCollectionNotCompared", excluded.reason); //$NON-NLS-1$
        assertEquals(List.of("forms"), excluded.details); //$NON-NLS-1$
    }

    private static com._1c.g5.v8.dt.metadata.mdclass.CatalogForm borrowedCatalogLikeForm()
    {
        com._1c.g5.v8.dt.metadata.mdclass.CatalogForm form =
            MdClassFactory.eINSTANCE.createCatalogForm();
        form.setName("ItemForm"); //$NON-NLS-1$
        form.setObjectBelonging(ObjectBelonging.ADOPTED);
        form.setExtendedConfigurationObject(UUID.randomUUID());
        return form;
    }

    /** The textual scan finds other files, ignores the candidate directory and plain declarations. */
    @Test
    public void theReferenceScanFindsOtherFilesAndSkipsOwnAndDeclarations() throws Exception
    {
        Path root = Files.createTempDirectory("aiedt-cleanup-scan"); //$NON-NLS-1$
        try
        {
            Path src = root.resolve("src"); //$NON-NLS-1$
            Files.createDirectories(src.resolve("Catalogs/Products")); //$NON-NLS-1$
            Files.createDirectories(src.resolve("Configuration")); //$NON-NLS-1$
            Files.createDirectories(src.resolve("CommonModules/ProductsExtra")); //$NON-NLS-1$
            Files.createDirectories(src.resolve("Catalogs/Other")); //$NON-NLS-1$
            Files.createDirectories(src.resolve("Configuration/CommandInterface")); //$NON-NLS-1$
            Files.writeString(src.resolve("Catalogs/Products/Products.mdo"), //$NON-NLS-1$
                "<name>Products</name> Catalog.Products\n", StandardCharsets.UTF_8); //$NON-NLS-1$
            Files.writeString(src.resolve("Configuration/Configuration.mdo"), //$NON-NLS-1$
                "  <catalogs>Catalog.Products</catalogs>\n", StandardCharsets.UTF_8); //$NON-NLS-1$
            Files.writeString(src.resolve("CommonModules/ProductsExtra/Module.bsl"), //$NON-NLS-1$
                "// ProductsExtra only\n", StandardCharsets.UTF_8); //$NON-NLS-1$
            Files.writeString(src.resolve("Catalogs/Other/Other.mdo"), //$NON-NLS-1$
                "<type>Catalog.Products</type>\n", StandardCharsets.UTF_8); //$NON-NLS-1$
            Files.writeString(src.resolve("Configuration/CommandInterface/CommandInterface.xml"), //$NON-NLS-1$
                "<command>Catalog.Products.Command.Open</command>\n", StandardCharsets.UTF_8); //$NON-NLS-1$

            ExtensionCleanup.SourceScan scan =
                ExtensionCleanup.scanReferences(src, "Catalog.Products", "Products", "Catalogs/Products"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertNull(scan.error);
            assertTrue(scan.matches.toString(), scan.matches.contains("Catalogs/Other/Other.mdo")); //$NON-NLS-1$
            assertTrue(scan.matches.toString(),
                scan.matches.contains("Configuration/CommandInterface/CommandInterface.xml")); //$NON-NLS-1$
            assertFalse(scan.matches.toString(), scan.matches.contains("Configuration/Configuration.mdo")); //$NON-NLS-1$
            assertFalse(scan.matches.toString(), scan.matches.contains("Catalogs/Products/Products.mdo")); //$NON-NLS-1$
            assertFalse(scan.matches.toString(), scan.matches.contains("CommonModules/ProductsExtra/Module.bsl")); //$NON-NLS-1$
        }
        finally
        {
            deleteTree(root);
        }
    }

    /** Only the object's own .mdo may sit in its source directory. */
    @Test
    public void anExtraObjectSourceFileIsAProblem() throws Exception
    {
        Path root = Files.createTempDirectory("aiedt-cleanup-source"); //$NON-NLS-1$
        try
        {
            Path src = root.resolve("src"); //$NON-NLS-1$
            Path object = src.resolve("Catalogs/Products"); //$NON-NLS-1$
            Files.createDirectories(object);
            Files.writeString(object.resolve("Products.mdo"), "<name>Products</name>\n", //$NON-NLS-1$ //$NON-NLS-2$
                StandardCharsets.UTF_8);
            assertTrue(ExtensionCleanup.objectSourceProblems(src, "Catalogs/Products", "Products") //$NON-NLS-1$ //$NON-NLS-2$
                .isEmpty());
            Files.createDirectories(object.resolve("Ext")); //$NON-NLS-1$
            Files.writeString(object.resolve("Ext/ObjectModule.bsl"), "// overridden\n", //$NON-NLS-1$ //$NON-NLS-2$
                StandardCharsets.UTF_8);
            List<String> problems =
                ExtensionCleanup.objectSourceProblems(src, "Catalogs/Products", "Products"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(1, problems.size());
            assertTrue(problems.get(0), problems.get(0).contains("Ext/ObjectModule.bsl")); //$NON-NLS-1$
        }
        finally
        {
            deleteTree(root);
        }
    }

    /** A stale digest is refused before any point or deletion. */
    @Test
    public void aStaleDigestIsRefusedBeforeAnyWrite()
    {
        FakeSession session = new FakeSession("Catalog.A", "Catalog.B"); //$NON-NLS-1$ //$NON-NLS-2$
        String previewed = session.plan().planDigest;
        session.candidates.remove("Catalog.A"); // the extension changed after preview //$NON-NLS-1$
        ExtensionCleanup.Outcome outcome =
            ExtensionCleanup.apply(session, previewed, work -> work.get());
        assertEquals("refused", outcome.status); //$NON-NLS-1$
        assertEquals("planDigestMismatch", outcome.reason); //$NON-NLS-1$
        assertTrue(outcome.newPreviewRequired);
        assertTrue(outcome.deleted.isEmpty());
        assertFalse(session.pointCalled);
        assertEquals(List.of("Catalog.B"), session.candidates); //$NON-NLS-1$
    }

    /** A busy EDT model stops apply before a point or a deletion. */
    @Test
    public void aBusyModelRefusesBeforeAnyWrite()
    {
        FakeSession session = new FakeSession("Catalog.A"); //$NON-NLS-1$
        String digest = session.plan().planDigest;
        ExtensionCleanup.Outcome outcome = ExtensionCleanup.apply(session, digest, work ->
        {
            throw new UiSync.UiBusyException(
                "The EDT UI thread did not respond within 1 ms (it is busy, or a modal dialog is open); nothing was changed"); //$NON-NLS-1$
        });
        assertEquals("refused", outcome.status); //$NON-NLS-1$
        assertEquals("edtModelBusy", outcome.reason); //$NON-NLS-1$
        assertTrue(outcome.deleted.isEmpty());
        assertFalse(session.pointCalled);
        assertEquals(List.of("Catalog.A"), session.candidates); //$NON-NLS-1$
    }

    /** A candidate that stopped being removable is refused before deletion of anything. */
    @Test
    public void oneNonRemovableCandidateAbortsTheWholeApply()
    {
        FakeSession session = new FakeSession("Catalog.A", "Catalog.B"); //$NON-NLS-1$ //$NON-NLS-2$
        session.precheck.put("Catalog.B", "referencedByExtensionSource"); //$NON-NLS-1$ //$NON-NLS-2$
        ExtensionCleanup.Outcome outcome = ExtensionCleanup.apply(session, session.plan().planDigest,
            work -> work.get());
        assertEquals("refused", outcome.status); //$NON-NLS-1$
        assertEquals("candidateNotRemovable", outcome.reason); //$NON-NLS-1$
        assertTrue(outcome.deleted.isEmpty());
        assertFalse(session.pointCalled);
        assertEquals(2, session.candidates.size());
    }

    /** Success deletes every candidate, returns the point id, and a repeat does not change the set. */
    @Test
    public void successDeletesAllCandidatesAndARepeatChangesNothing()
    {
        FakeSession session = new FakeSession("Catalog.A", "Catalog.B"); //$NON-NLS-1$ //$NON-NLS-2$
        String digest = session.plan().planDigest;
        ExtensionCleanup.Outcome outcome = ExtensionCleanup.apply(session, digest, work -> work.get());
        assertEquals("applied", outcome.status); //$NON-NLS-1$
        assertEquals(List.of("Catalog.A", "Catalog.B"), outcome.deleted); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("point-1", outcome.pointId); //$NON-NLS-1$
        assertTrue(session.pointCalled);
        assertTrue(session.candidates.isEmpty());

        ExtensionCleanup.Outcome again = ExtensionCleanup.apply(session, digest, work -> work.get());
        assertEquals("refused", again.status); //$NON-NLS-1$
        assertEquals("planDigestMismatch", again.reason); //$NON-NLS-1$
        assertTrue(again.newPreviewRequired);
        assertTrue(again.deleted.isEmpty());
        assertTrue(session.candidates.isEmpty());
        assertEquals(1, session.pointCalls);
        assertEquals(2, session.deleteCalls);
    }

    /** A failure in the middle reports exactly what was deleted, failed and remained, with the point. */
    @Test
    public void aMidwayFailureReportsExactPartialListsAndPointId()
    {
        FakeSession session = new FakeSession("Catalog.A", "Catalog.B", "Catalog.C"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        session.failDelete.add("Catalog.B"); //$NON-NLS-1$
        ExtensionCleanup.Outcome outcome = ExtensionCleanup.apply(session, session.plan().planDigest,
            work -> work.get());
        assertEquals("partial", outcome.status); //$NON-NLS-1$
        assertEquals(List.of("Catalog.A"), outcome.deleted); //$NON-NLS-1$
        assertEquals(List.of("Catalog.B"), outcome.failed); //$NON-NLS-1$
        assertEquals(List.of("Catalog.C"), outcome.remaining); //$NON-NLS-1$
        assertEquals("deletionFailed", outcome.reason); //$NON-NLS-1$
        assertEquals("point-1", outcome.pointId); //$NON-NLS-1$
        assertEquals("the delete refactoring refused", outcome.failureReasons.get("Catalog.B")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(outcome.error.contains("infobase is not rolled back")); //$NON-NLS-1$
        assertEquals(List.of("Catalog.B", "Catalog.C"), session.candidates); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A RuntimeException midway still gives exact partial lists and the created pointId. */
    @Test
    public void aRuntimeExceptionMidwayReportsExactPartialListsAndPointId()
    {
        FakeSession session = new FakeSession("Catalog.A", "Catalog.B", "Catalog.C"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        session.throwRuntime.add("Catalog.B"); //$NON-NLS-1$
        ExtensionCleanup.Outcome outcome = ExtensionCleanup.apply(session, session.plan().planDigest,
            work -> work.get());
        assertEquals("partial", outcome.status); //$NON-NLS-1$
        assertEquals(List.of("Catalog.A"), outcome.deleted); //$NON-NLS-1$
        assertEquals(List.of("Catalog.B"), outcome.failed); //$NON-NLS-1$
        assertEquals(List.of("Catalog.C"), outcome.remaining); //$NON-NLS-1$
        assertEquals("point-1", outcome.pointId); //$NON-NLS-1$
        assertTrue(outcome.failureReasons.get("Catalog.B").contains("runtime failure in delete")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** An Error midway is caught by the deletion loop and still reports exact partial lists. */
    @Test
    public void anErrorMidwayReportsExactPartialListsAndPointId()
    {
        FakeSession session = new FakeSession("Catalog.A", "Catalog.B", "Catalog.C"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        session.throwError.add("Catalog.B"); //$NON-NLS-1$
        ExtensionCleanup.Outcome outcome = ExtensionCleanup.apply(session, session.plan().planDigest,
            work -> work.get());
        assertEquals("partial", outcome.status); //$NON-NLS-1$
        assertEquals(List.of("Catalog.A"), outcome.deleted); //$NON-NLS-1$
        assertEquals(List.of("Catalog.B"), outcome.failed); //$NON-NLS-1$
        assertEquals(List.of("Catalog.C"), outcome.remaining); //$NON-NLS-1$
        assertEquals("point-1", outcome.pointId); //$NON-NLS-1$
        assertTrue(outcome.failureReasons.get("Catalog.B").contains("error in delete")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A wait interrupted after the work started is not a refusal with empty deletion lists. */
    @Test
    public void anInterruptedWaitAfterTheWorkStartedReportsOutcomeUnknownWithPointId()
    {
        FakeSession session = new FakeSession("Catalog.A", "Catalog.B"); //$NON-NLS-1$ //$NON-NLS-2$
        String digest = session.plan().planDigest;
        ExtensionCleanup.Outcome outcome = ExtensionCleanup.apply(session, digest, work ->
        {
            work.get(); // the started work runs to completion and records its progress
            throw new UiSync.UiOutcomeUnknownException(
                "Interrupted while the work was already running on the EDT UI thread; it may still apply"); //$NON-NLS-1$
        });
        assertEquals("outcomeUnknown", outcome.status); //$NON-NLS-1$
        assertEquals("applyOutcomeUnknown", outcome.reason); //$NON-NLS-1$
        assertEquals("point-1", outcome.pointId); //$NON-NLS-1$
        assertEquals(List.of("Catalog.A", "Catalog.B"), outcome.deleted); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(outcome.failed.isEmpty());
        assertTrue(outcome.remaining.isEmpty());
    }

    /**
     * The operator's cancel reaches the deletion loop through the call's cancellation flag, the
     * same way {@code UiSync.call} carries it to the UI thread. A cancel raised between two
     * deletions stops before the next one: the candidate that was next is not attempted, so it
     * is reported as remaining, not as failed, and the answer is an exact partial with the point.
     */
    @Test
    public void aCancelBetweenDeletionsStopsBeforeTheNextOneAndReportsWhatRemains()
    {
        ToolCallScope.Cancellation cancellation = new ToolCallScope.Cancellation();
        FakeSession session = new FakeSession("Catalog.A", "Catalog.B", "Catalog.C"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        session.afterDelete = () -> cancellation.cancel("cancelled by operator"); //$NON-NLS-1$
        ToolCallScope.enter(ToolCallScope.forCancellation(cancellation));
        try
        {
            ExtensionCleanup.Outcome outcome = ExtensionCleanup.apply(session,
                session.plan().planDigest, work -> ToolCallScope.carryCancellation(work).get());
            assertEquals("partial", outcome.status); //$NON-NLS-1$
            assertEquals("cancelled", outcome.reason); //$NON-NLS-1$
            assertEquals(List.of("Catalog.A"), outcome.deleted); //$NON-NLS-1$
            assertTrue(outcome.failed.toString(), outcome.failed.isEmpty());
            assertEquals(List.of("Catalog.B", "Catalog.C"), outcome.remaining); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(outcome.failureReasons.toString(), outcome.failureReasons.isEmpty());
            assertEquals("point-1", outcome.pointId); //$NON-NLS-1$
            assertTrue(outcome.error, outcome.error.contains("cancelled by operator")); //$NON-NLS-1$
            assertTrue(outcome.error, outcome.error.contains("infobase is not rolled back")); //$NON-NLS-1$
            assertEquals("the next deletion must not start after the cancel", 1, session.deleteCalls); //$NON-NLS-1$
            assertEquals(List.of("Catalog.B", "Catalog.C"), session.candidates); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            ToolCallScope.exit();
        }
    }

    /**
     * A cancel that arrives while the plan was being read leaves every candidate in place. The
     * restore point is already taken by then, so the answer is still the partial shape that
     * carries it, with nothing deleted and nothing attempted.
     */
    @Test
    public void aCancelBeforeTheFirstDeletionDeletesNothing()
    {
        ToolCallScope.Cancellation cancellation = new ToolCallScope.Cancellation();
        cancellation.cancel("cancelled by operator"); //$NON-NLS-1$
        FakeSession session = new FakeSession("Catalog.A", "Catalog.B"); //$NON-NLS-1$ //$NON-NLS-2$
        ToolCallScope.enter(ToolCallScope.forCancellation(cancellation));
        try
        {
            ExtensionCleanup.Outcome outcome = ExtensionCleanup.apply(session,
                session.plan().planDigest, work -> ToolCallScope.carryCancellation(work).get());
            assertEquals("partial", outcome.status); //$NON-NLS-1$
            assertEquals("cancelled", outcome.reason); //$NON-NLS-1$
            assertTrue(outcome.deleted.toString(), outcome.deleted.isEmpty());
            assertTrue(outcome.failed.toString(), outcome.failed.isEmpty());
            assertEquals(List.of("Catalog.A", "Catalog.B"), outcome.remaining); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("point-1", outcome.pointId); //$NON-NLS-1$
            assertEquals("no deletion may start once the call is cancelled", 0, session.deleteCalls); //$NON-NLS-1$
            assertEquals(2, session.candidates.size());
        }
        finally
        {
            ToolCallScope.exit();
        }
    }

    /**
     * When the caller stops waiting after a cancel, the unknown outcome carries what the loop
     * recorded, including the candidates it did not attempt. They are not invented as deleted
     * and not dropped: the reader sees exactly how far the deletions could have gone.
     */
    @Test
    public void anInterruptedWaitAfterACancelReportsTheRecordedRemaining()
    {
        ToolCallScope.Cancellation cancellation = new ToolCallScope.Cancellation();
        FakeSession session = new FakeSession("Catalog.A", "Catalog.B", "Catalog.C"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        session.afterDelete = () -> cancellation.cancel("cancelled by operator"); //$NON-NLS-1$
        ToolCallScope.enter(ToolCallScope.forCancellation(cancellation));
        try
        {
            ExtensionCleanup.Outcome outcome = ExtensionCleanup.apply(session,
                session.plan().planDigest, work ->
                {
                    work.get();
                    throw new UiSync.UiOutcomeUnknownException(
                        "Interrupted while the work was already running on the EDT UI thread; it may still apply"); //$NON-NLS-1$
                });
            assertEquals("outcomeUnknown", outcome.status); //$NON-NLS-1$
            assertEquals("applyOutcomeUnknown", outcome.reason); //$NON-NLS-1$
            assertEquals("point-1", outcome.pointId); //$NON-NLS-1$
            assertEquals(List.of("Catalog.A"), outcome.deleted); //$NON-NLS-1$
            assertTrue(outcome.failed.toString(), outcome.failed.isEmpty());
            assertEquals(List.of("Catalog.B", "Catalog.C"), outcome.remaining); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(1, session.deleteCalls);
        }
        finally
        {
            ToolCallScope.exit();
        }
    }

    /**
     * The answer to the agent can be dropped: an operator signal replaces it, or the exchange is
     * cut at the server deadline. The restore point and the exact lists must survive that, so an
     * apply that reached its deletions leaves one line in the platform log. It names the project,
     * the status, the point and every list, and it is written once.
     */
    @Test
    public void anApplyThatTookARestorePointIsWrittenToThePlatformLog()
    {
        FakeSession session = new FakeSession("Catalog.A", "Catalog.B", "Catalog.C"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        session.failDelete.add("Catalog.B"); //$NON-NLS-1$
        List<String> logged = new ArrayList<>();
        ILogListener listener = (status, plugin) ->
        {
            synchronized (logged)
            {
                logged.add(String.valueOf(status.getMessage()));
            }
        };
        Activator.getDefault().getLog().addLogListener(listener);
        ExtensionCleanup.Outcome outcome;
        try
        {
            outcome = ExtensionCleanup.apply(session, session.plan().planDigest, work -> work.get());
        }
        finally
        {
            Activator.getDefault().getLog().removeLogListener(listener);
        }
        List<String> lines = new ArrayList<>();
        synchronized (logged)
        {
            assertFalse("the listener saw nothing at all, so this proves nothing", logged.isEmpty()); //$NON-NLS-1$
            for (String line : logged)
            {
                if (line.startsWith("Extension cleanup apply:")) //$NON-NLS-1$
                {
                    lines.add(line);
                }
            }
        }
        assertEquals(lines.toString(), 1, lines.size());
        String line = lines.get(0);
        assertTrue(line, line.contains("project=Ext")); //$NON-NLS-1$
        assertTrue(line, line.contains("status=" + outcome.status)); //$NON-NLS-1$
        assertTrue(line, line.contains("reason=deletionFailed")); //$NON-NLS-1$
        assertTrue(line, line.contains("pointId=point-1")); //$NON-NLS-1$
        assertTrue(line, line.contains("deleted=[Catalog.A]")); //$NON-NLS-1$
        assertTrue(line, line.contains("failed=[Catalog.B]")); //$NON-NLS-1$
        assertTrue(line, line.contains("remaining=[Catalog.C]")); //$NON-NLS-1$
        assertEquals("partial", outcome.status); //$NON-NLS-1$
    }

    /**
     * The final answer can be lost while the UI work is still running. A failure after the restore
     * point was created but before any deletion must leave the point id in the platform log on its
     * own, separate from the ordinary final line. The interrupted record carries only the known
     * lists and says the outcome is not final, rather than presenting an empty remaining list as
     * an exact result.
     */
    @Test
    public void aFailureAfterTheRestorePointStillLeavesItsIdAndAnUnknownOutcomeInTheLog()
    {
        FakeSession session = new FakeSession("Catalog.A", "Catalog.B"); //$NON-NLS-1$ //$NON-NLS-2$
        session.breakPlanAfterPoint = true;
        List<String> logged = new ArrayList<>();
        ILogListener listener = (status, plugin) ->
        {
            synchronized (logged)
            {
                logged.add(String.valueOf(status.getMessage()));
            }
        };
        Activator.getDefault().getLog().addLogListener(listener);
        ExtensionCleanup.Outcome outcome;
        try
        {
            outcome = ExtensionCleanup.apply(session, session.plan().planDigest, work -> work.get());
        }
        finally
        {
            Activator.getDefault().getLog().removeLogListener(listener);
        }
        assertEquals("outcomeUnknown", outcome.status); //$NON-NLS-1$
        assertEquals("applyOutcomeUnknown", outcome.reason); //$NON-NLS-1$
        assertEquals("point-1", outcome.pointId); //$NON-NLS-1$
        assertTrue(outcome.deleted.toString(), outcome.deleted.isEmpty());
        assertTrue(outcome.failed.toString(), outcome.failed.isEmpty());
        assertTrue(outcome.remaining.toString(), outcome.remaining.isEmpty());
        assertEquals("no deletion may start after the plan was broken", 0, session.deleteCalls); //$NON-NLS-1$
        List<String> pointLines = new ArrayList<>();
        List<String> interruptedLines = new ArrayList<>();
        List<String> finalLines = new ArrayList<>();
        synchronized (logged)
        {
            for (String line : logged)
            {
                if (line.startsWith("Extension cleanup restore point:")) //$NON-NLS-1$
                {
                    pointLines.add(line);
                }
                if (line.startsWith("Extension cleanup apply interrupted:")) //$NON-NLS-1$
                {
                    interruptedLines.add(line);
                }
                if (line.startsWith("Extension cleanup apply:")) //$NON-NLS-1$
                {
                    finalLines.add(line);
                }
            }
        }
        assertEquals(logged.toString(), 1, pointLines.size());
        String pointLine = pointLines.get(0);
        assertTrue(pointLine, pointLine.contains("project=Ext")); //$NON-NLS-1$
        assertTrue(pointLine, pointLine.contains("pointId=point-1")); //$NON-NLS-1$
        assertEquals(logged.toString(), 1, interruptedLines.size());
        String line = interruptedLines.get(0);
        assertTrue(line, line.contains("project=Ext")); //$NON-NLS-1$
        assertTrue(line, line.contains("pointId=point-1")); //$NON-NLS-1$
        assertTrue(line, line.contains("status=outcomeUnknown")); //$NON-NLS-1$
        assertFalse(line, line.contains("status=applied")); //$NON-NLS-1$
        assertTrue(line, line.contains("final=false")); //$NON-NLS-1$
        assertTrue(line, line.contains("deletedKnown=[]")); //$NON-NLS-1$
        assertTrue(line, line.contains("failedKnown=[]")); //$NON-NLS-1$
        assertTrue(line, line.contains("remainingKnown=[]")); //$NON-NLS-1$
        assertFalse(line, line.contains("remaining=[]")); //$NON-NLS-1$
        assertTrue(finalLines.toString(), finalLines.isEmpty());
        assertTrue("the point was not recorded before the interrupted outcome", //$NON-NLS-1$
            logged.indexOf(pointLine) < logged.indexOf(line));
    }

    private static void deleteTree(Path root) throws Exception
    {
        if (root == null || !Files.exists(root))
        {
            return;
        }
        try (var walk = Files.walk(root))
        {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(path ->
            {
                try
                {
                    Files.deleteIfExists(path);
                }
                catch (Exception ignored)
                {
                    // a temp directory cleanup failure does not change the assertion
                }
            });
        }
    }

    /** A fake live session with a real digest over its mutable candidate set. */
    private static final class FakeSession implements ExtensionCleanup.Session
    {
        final List<String> candidates = new ArrayList<>();

        final Set<String> deleted = new LinkedHashSet<>();

        final Set<String> failDelete = new LinkedHashSet<>();

        final Set<String> throwRuntime = new LinkedHashSet<>();

        final Set<String> throwError = new LinkedHashSet<>();

        final Map<String, String> precheck = new LinkedHashMap<>();

        /** Run after every successful deletion; a test raises the cancel flag from here. */
        Runnable afterDelete;

        /** Break the plan after the restore point exists, to fail the apply before deletion. */
        boolean breakPlanAfterPoint;

        ExtensionCleanup.Plan lastPlan;

        boolean pointCalled;

        int pointCalls;

        int deleteCalls;

        FakeSession(String... candidates)
        {
            this.candidates.addAll(List.of(candidates));
        }

        @Override
        public ExtensionCleanup.Plan plan()
        {
            ExtensionCleanup.Plan plan = new ExtensionCleanup.Plan();
            plan.extension = "Ext"; //$NON-NLS-1$
            plan.base = "Base"; //$NON-NLS-1$
            plan.candidates.addAll(candidates);
            java.util.Collections.sort(plan.candidates);
            plan.planDigest = "digest:" + String.join(",", plan.candidates) + "|" + deleted; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            lastPlan = plan;
            return plan;
        }

        @Override
        public Map<String, String> removalProblems(ExtensionCleanup.Plan plan)
        {
            Map<String, String> problems = new LinkedHashMap<>();
            for (String fqn : plan.candidates)
            {
                if (precheck.containsKey(fqn))
                {
                    problems.put(fqn, precheck.get(fqn));
                }
            }
            return problems;
        }

        @Override
        public ExtensionCleanup.Point createRestorePoint()
        {
            pointCalled = true;
            pointCalls++;
            if (breakPlanAfterPoint)
            {
                try
                {
                    java.lang.reflect.Field candidates = ExtensionCleanup.Plan.class.getField("candidates"); //$NON-NLS-1$
                    candidates.setAccessible(true);
                    candidates.set(lastPlan, null);
                }
                catch (ReflectiveOperationException broken)
                {
                    throw new AssertionError(broken);
                }
            }
            ExtensionCleanup.Point point = new ExtensionCleanup.Point();
            point.pointId = "point-1"; //$NON-NLS-1$
            return point;
        }

        @Override
        public boolean deleteObject(String fqn, StringBuilder reason)
        {
            deleteCalls++;
            if (throwRuntime.contains(fqn))
            {
                throw new RuntimeException("runtime failure in delete"); //$NON-NLS-1$
            }
            if (throwError.contains(fqn))
            {
                throw new AssertionError("error in delete"); //$NON-NLS-1$
            }
            if (failDelete.contains(fqn))
            {
                reason.append("the delete refactoring refused"); //$NON-NLS-1$
                return false;
            }
            deleted.add(fqn);
            boolean removed = candidates.remove(fqn);
            if (afterDelete != null)
            {
                afterDelete.run();
            }
            return removed;
        }
    }
}
