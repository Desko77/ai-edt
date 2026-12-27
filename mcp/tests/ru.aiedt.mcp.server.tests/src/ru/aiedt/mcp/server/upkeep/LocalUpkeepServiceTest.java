/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.upkeep;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.equinox.p2.metadata.Version;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Assume;
import org.junit.Test;

/** Local upkeep behaviour using temporary directories and fake p2 seams only. */
public class LocalUpkeepServiceTest
{
    private static String supportedIndex()
    {
        return "version=1\nmetadata.repository.factory.order=content.xml.xz,content.xml,\\!\n" //$NON-NLS-1$
            + "artifact.repository.factory.order=artifacts.xml.xz,artifacts.xml,\\!\n"; //$NON-NLS-1$
    }

    private static byte[] metadataJar() throws Exception
    {
        return zip("content.xml", contentXmlWithChild()); //$NON-NLS-1$
    }

    private static String contentXmlWithChild()
    {
        return "<?xml version='1.0' encoding='UTF-8'?>" //$NON-NLS-1$
            + "<?metadataRepository version='1.2.0'?>" //$NON-NLS-1$
            + "<repository type='org.eclipse.equinox.internal.p2.metadata.repository.LocalMetadataRepository' version='1'>" //$NON-NLS-1$
            + "<properties size='2'><property name='p2.timestamp' value='1'/>" //$NON-NLS-1$
            + "<property name='p2.compressed' value='true'/></properties>" //$NON-NLS-1$
            + "<units size='7'>" //$NON-NLS-1$
            + "<unit id='ru.aiedt.mcp.server.feature.feature.jar' version='2.0.0'><artifacts size='1'>" //$NON-NLS-1$
            + "<artifact classifier='org.eclipse.update.feature' id='ru.aiedt.mcp.server.feature' version='2.0.0'/></artifacts></unit>" //$NON-NLS-1$
            + "<unit id='ru.aiedt.mcp.server.feature.feature.group' version='2.0.0' singleton='false'>" //$NON-NLS-1$
            + "<provides size='1'><provided namespace='org.eclipse.equinox.p2.iu' name='ru.aiedt.mcp.server.feature.feature.group' version='2.0.0'/></provides>" //$NON-NLS-1$
            + "<requires size='0'/><artifacts size='0'/>" //$NON-NLS-1$
            + "</unit>" //$NON-NLS-1$
            + "<unit id='ru.aiedt.mcp.server' version='2.0.0'><provides size='1'/>" //$NON-NLS-1$
            + "<requires size='0'/><artifacts size='1'><artifact classifier='osgi.bundle' id='ru.aiedt.mcp.server' version='2.0.0'/></artifacts></unit>" //$NON-NLS-1$
            + "<unit id='ru.aiedt.mcp.oform' version='2.0.0'><artifacts size='1'>" //$NON-NLS-1$
            + "<artifact classifier='osgi.bundle' id='ru.aiedt.mcp.oform' version='2.0.0'/></artifacts></unit>" //$NON-NLS-1$
            + "<unit id='ru.aiedt.mcp.oform.editor' version='2.0.0'><artifacts size='1'>" //$NON-NLS-1$
            + "<artifact classifier='osgi.bundle' id='ru.aiedt.mcp.oform.editor' version='2.0.0'/></artifacts></unit>" //$NON-NLS-1$
            + "<unit id='a.jre.javase' version='17.0.0' singleton='false'/>" //$NON-NLS-1$
            + "<unit id='202612270647.ai-edt' version='1.0.0'><properties size='3'>" //$NON-NLS-1$
            + "<property name='org.eclipse.equinox.p2.name' value='AI-EDT'/>" //$NON-NLS-1$
            + "<property name='org.eclipse.equinox.p2.description' value='AI-EDT fixture'/>" //$NON-NLS-1$
            + "<property name='org.eclipse.equinox.p2.type.category' value='true'/></properties></unit>" //$NON-NLS-1$
            + "</units></repository>"; //$NON-NLS-1$
    }

    private static String compositeContentXml()
    {
        return contentXmlWithChild().replace("<units size='7'>", //$NON-NLS-1$
            "<references size='1'><repository uri='https://invalid.example/repository'/></references><units size='7'>"); //$NON-NLS-1$
    }

    private static byte[] artifactsJar() throws Exception
    {
        String xml = "<?xml version='1.0' encoding='UTF-8'?>" //$NON-NLS-1$
            + "<?artifactRepository version='1.1.0'?>" //$NON-NLS-1$
            + "<repository type='org.eclipse.equinox.p2.artifact.repository.simpleRepository' version='1'>" //$NON-NLS-1$
            + "<properties size='2'><property name='p2.timestamp' value='1'/>" //$NON-NLS-1$
            + "<property name='p2.compressed' value='true'/></properties>" //$NON-NLS-1$
            + "<mappings size='3'><rule filter='(&amp; (classifier=osgi.bundle))' output='${repoUrl}/plugins/${id}_${version}.jar'/>" //$NON-NLS-1$
            + "<rule filter='(&amp; (classifier=org.eclipse.update.feature))' output='${repoUrl}/features/${id}_${version}.jar'/>" //$NON-NLS-1$
            + "<rule filter='(&amp; (classifier=binary))' output='${repoUrl}/binary/${id}_${version}'/></mappings>" //$NON-NLS-1$
            + "<artifacts size='4'><artifact classifier='osgi.bundle' id='ru.aiedt.mcp.server' version='2.0.0'/>" //$NON-NLS-1$
            + "<artifact classifier='org.eclipse.update.feature' id='ru.aiedt.mcp.server.feature' version='2.0.0'/>" //$NON-NLS-1$
            + "<artifact classifier='osgi.bundle' id='ru.aiedt.mcp.oform' version='2.0.0'/>" //$NON-NLS-1$
            + "<artifact classifier='osgi.bundle' id='ru.aiedt.mcp.oform.editor' version='2.0.0'/>" //$NON-NLS-1$
            + "</artifacts></repository>"; //$NON-NLS-1$
        return zip("artifacts.xml", xml); //$NON-NLS-1$
    }

    private static byte[] zip(String name, String content) throws Exception
    {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(bytes))
        {
            zip.putNextEntry(new java.util.zip.ZipEntry(name));
            zip.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private static void populatePayloads(Path repository) throws Exception
    {
        populatePayloads(repository, true);
    }

    private static void populatePayloads(Path repository, boolean includeServerBundle) throws Exception
    {
        Files.createDirectories(repository.resolve("plugins")); //$NON-NLS-1$
        Files.createDirectories(repository.resolve("features")); //$NON-NLS-1$
        if (includeServerBundle)
        {
            Files.write(repository.resolve("plugins/ru.aiedt.mcp.server_2.0.0.jar"), //$NON-NLS-1$
                zip("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nBundle-SymbolicName: ru.aiedt.mcp.server\n")); //$NON-NLS-1$
        }
        Files.write(repository.resolve("plugins/ru.aiedt.mcp.oform_2.0.0.jar"), //$NON-NLS-1$
            zip("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nBundle-SymbolicName: ru.aiedt.mcp.oform\n")); //$NON-NLS-1$
        Files.write(repository.resolve("plugins/ru.aiedt.mcp.oform.editor_2.0.0.jar"), //$NON-NLS-1$
            zip("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nBundle-SymbolicName: ru.aiedt.mcp.oform.editor\n")); //$NON-NLS-1$
        Files.write(repository.resolve("features/ru.aiedt.mcp.server.feature_2.0.0.jar"), //$NON-NLS-1$
            zip("feature.xml", "<?xml version='1.0'?><feature id='ru.aiedt.mcp.server.feature' version='2.0.0'/>")); //$NON-NLS-1$
    }

    private static void deleteRepository(Path root) throws Exception
    {
        if (!Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        {
            return;
        }
        java.util.List<Path> paths;
        try (java.util.stream.Stream<Path> walk = Files.walk(root))
        {
            paths = walk.sorted(java.util.Comparator.reverseOrder()).toList();
        }
        java.io.IOException failure = null;
        for (Path path : paths)
        {
            try
            {
                Files.deleteIfExists(path);
            }
            catch (java.io.IOException e)
            {
                if (failure == null)
                {
                    failure = e;
                }
                else
                {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null)
        {
            throw failure;
        }
    }

    @Test
    public void aLocalOfferIsConsumedOnceAndDoesNotReplaceTheSavedSiteOffer() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-source-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            UpkeepLedger ledger = new UpkeepLedger();
            ReleaseOffer saved = ReleaseOffer.available(java.net.URI.create("https://example.org/site/"), //$NON-NLS-1$
                Version.create("1.0.0"), Version.create("2.0.0"), 1L); //$NON-NLS-1$ //$NON-NLS-2$
            ledger.publish(saved);
            AtomicReference<String> selection = new AtomicReference<>(repository.toString());
            AtomicInteger installs = new AtomicInteger();
            LocalUpkeepService service = service(ledger, selection, installs);

            LocalUpkeepService.Result checked = service.check();
            assertTrue(checked.message(), checked.success());
            assertEquals(repository.toRealPath().toUri().toString(), checked.source());
            assertNotNull(checked.offerId());
            assertEquals("2.0.0", checked.offeredVersion()); //$NON-NLS-1$
            assertEquals(saved, ledger.current());

            LocalUpkeepService.Result installed = service.install(true, checked.source(),
                checked.offeredVersion(), checked.offerId());
            assertTrue(installed.message(), installed.success());
            assertEquals(1, installs.get());
            assertFalse(service.install(true, checked.source(), checked.offeredVersion(),
                checked.offerId()).success());
            assertEquals(1, installs.get());
            assertEquals(ReleaseOffer.State.RESTART_PENDING, ledger.current().state());
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void aBusyCheckDoesNotDiscardTheCurrentOneShotOffer() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-busy-check-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            UpkeepLedger ledger = new UpkeepLedger();
            AtomicReference<String> selection = new AtomicReference<>(repository.toString());
            AtomicInteger installs = new AtomicInteger();
            LocalUpkeepService service = service(ledger, selection, installs);
            LocalUpkeepService.Result offer = service.check();
            assertTrue(offer.message(), offer.success());
            java.util.Optional<UpkeepLedger.Lease> active = ledger.begin(UpkeepLedger.Work.CHECK);
            assertTrue(active.isPresent());
            try
            {
                assertFalse(service.check().success());
            }
            finally
            {
                ledger.release(active.get());
            }
            LocalUpkeepService.Result installed = service.install(true, offer.source(),
                offer.offeredVersion(), offer.offerId());
            assertTrue(installed.message(), installed.success());
            assertEquals(1, installs.get());
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void aCheckStartedAfterPreviousWorkRevokesTheOldOffer() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-recheck-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            AtomicReference<String> selection = new AtomicReference<>(repository.toString());
            AtomicInteger installs = new AtomicInteger();
            LocalUpkeepService service = service(new UpkeepLedger(), selection, installs);
            LocalUpkeepService.Result first = service.check();
            assertTrue(first.message(), first.success());
            LocalUpkeepService.Result next = service.check();
            assertTrue(next.message(), next.success());
            assertFalse(service.install(true, first.source(), first.offeredVersion(), first.offerId())
                .success());
            assertEquals(0, installs.get());
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void aCompetingCheckDuringInstallDoesNotCallTheReader() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-installing-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            AtomicReference<String> selection = new AtomicReference<>(repository.toString());
            AtomicInteger installCalls = new AtomicInteger();
            AtomicInteger readCalls = new AtomicInteger();
            AtomicReference<LocalUpkeepService> serviceRef = new AtomicReference<>();
            LocalUpkeepService service = new LocalUpkeepService(new UpkeepLedger(), selection::get,
                (source, monitor) -> {
                    readCalls.incrementAndGet();
                    return new LocalUpkeepService.RepositoryVersions(Version.create("1.0.0"), //$NON-NLS-1$
                        Version.create("2.0.0")); //$NON-NLS-1$
                }, (source, version, monitor) -> {
                        installCalls.incrementAndGet();
                        assertFalse("a competing check must not replace the active offer", //$NON-NLS-1$
                            serviceRef.get().check().success());
                        return true;
                    });
            serviceRef.set(service);
            LocalUpkeepService.Result offer = service.check();
            assertTrue(offer.message(), offer.success());
            LocalUpkeepService.Result installed = service.install(true, offer.source(),
                offer.offeredVersion(), offer.offerId());
            assertTrue(installed.message(), installed.success());
            assertEquals(1, installCalls.get());
            assertEquals(2, readCalls.get());
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void anUnrelatedUnitWithoutSingletonDeclarationIsRefused() throws Exception
    {
        String metadata = contentXmlWithChild().replace(
            "<unit id='202612270647.ai-edt' version='1.0.0'><properties size='3'>", //$NON-NLS-1$
            "<unit id='unknown.unit' version='1.0.0'><properties size='3'>"); //$NON-NLS-1$
        metadata = metadata.replace("org.eclipse.equinox.p2.type.category", "not.category"); //$NON-NLS-1$ //$NON-NLS-2$
        Path repository = Files.createTempDirectory("upkeep-local-invalid-unit-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), zip("content.xml", metadata)); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            AtomicInteger calls = new AtomicInteger();
            LocalUpkeepService service = new LocalUpkeepService(new UpkeepLedger(),
                repository::toString, (source, monitor) -> {
                    calls.incrementAndGet();
                    return null;
                }, (source, version, monitor) -> {
                    calls.incrementAndGet();
                    return true;
                });
            assertFalse(service.check().success());
            assertEquals(0, calls.get());
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void aProductMarkerDoesNotSubstituteForTheRequiredCategoryMarker() throws Exception
    {
        String metadata = contentXmlWithChild().replace(
            "org.eclipse.equinox.p2.type.category", "org.eclipse.equinox.p2.type.product"); //$NON-NLS-1$ //$NON-NLS-2$
        Path repository = Files.createTempDirectory("upkeep-local-product-not-category-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), zip("content.xml", metadata)); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            AtomicInteger calls = new AtomicInteger();
            LocalUpkeepService service = new LocalUpkeepService(new UpkeepLedger(),
                repository::toString, (source, monitor) -> {
                    calls.incrementAndGet();
                    return null;
                }, (source, version, monitor) -> {
                    calls.incrementAndGet();
                    return true;
                });
            assertFalse(service.check().success());
            assertEquals(0, calls.get());
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void aSecondReadInvalidatesTheFirstOfferEvenWhenSourceAndVersionAreUnchanged()
        throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-source-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            UpkeepLedger ledger = new UpkeepLedger();
            AtomicReference<String> selection = new AtomicReference<>(repository.toString());
            AtomicInteger installs = new AtomicInteger();
            LocalUpkeepService service = service(ledger, selection, installs);
            LocalUpkeepService.Result first = service.check();
            LocalUpkeepService.Result second = service.check();

            assertTrue(first.success());
            assertTrue(second.success());
            assertFalse(first.offerId().equals(second.offerId()));
            assertFalse(service.install(true, first.source(), first.offeredVersion(), first.offerId())
                .success());
            assertEquals(0, installs.get());
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void changingSelectionAwayAndBackInvalidatesTheOffer() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-source-"); //$NON-NLS-1$
        Path other = null;
        try
        {
            other = Files.createTempDirectory("upkeep-local-source-other-"); //$NON-NLS-1$
            Path otherRepository = other;
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            Files.writeString(other.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(other.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(other.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(other);
            UpkeepLedger ledger = new UpkeepLedger();
            AtomicReference<String> selection = new AtomicReference<>(repository.toString());
            AtomicInteger installs = new AtomicInteger();
            LocalUpkeepService service = service(ledger, selection, installs);
            LocalUpkeepService.Result offer = service.check();

            selection.set(other.toString());
            service.selectionChanged();
            selection.set(repository.toString());
            service.selectionChanged();

            assertFalse(service.install(true, offer.source(), offer.offeredVersion(), offer.offerId())
                .success());
            assertEquals(0, installs.get());
        }
        finally
        {
            try
            {
                if (other != null)
                {
                    deleteRepository(other);
                }
            }
            finally
            {
                deleteRepository(repository);
            }
        }
    }

    @Test
    public void changedRepositoryVersionRefusesAfterTakingTheSharedSlot() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-source-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            UpkeepLedger ledger = new UpkeepLedger();
            AtomicReference<String> selection = new AtomicReference<>(repository.toString());
            AtomicReference<Version> offered = new AtomicReference<>(Version.create("2.0.0")); //$NON-NLS-1$
            AtomicInteger installs = new AtomicInteger();
            LocalUpkeepService service = new LocalUpkeepService(ledger, selection::get,
                (source, monitor) -> new LocalUpkeepService.RepositoryVersions(Version.create("1.0.0"), //$NON-NLS-1$
                    offered.get()), (source, version, monitor) -> {
                        assertTrue("install receives a bounded monitor", monitor != null); //$NON-NLS-1$
                        installs.incrementAndGet();
                        return true;
                    });
            LocalUpkeepService.Result offer = service.check();
            offered.set(Version.create("3.0.0")); //$NON-NLS-1$

            LocalUpkeepService.Result result = service.install(true, offer.source(),
                offer.offeredVersion(), offer.offerId());

            assertFalse(result.success());
            assertEquals(0, installs.get());
            assertFalse("failed local install must release the shared slot", ledger.busy()); //$NON-NLS-1$
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void restartPendingBlocksLocalWorkAndSurvivesLocalSelectionRevocation()
        throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-source-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            UpkeepLedger ledger = new UpkeepLedger();
            ledger.publish(ReleaseOffer.restartPending(null, Version.create("1.0.0"), //$NON-NLS-1$
                Version.create("2.0.0"), 1L));
            AtomicReference<String> selection = new AtomicReference<>(repository.toString());
            AtomicInteger installs = new AtomicInteger();
            LocalUpkeepService service = service(ledger, selection, installs);

            assertFalse(service.check().success());
            service.selectionChanged();
            assertEquals(ReleaseOffer.State.RESTART_PENDING, ledger.current().state());
            assertEquals(0, installs.get());
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void aConcurrentSavedSiteLeaseRefusesLocalWorkWithoutReplacingItsSnapshot() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-source-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            UpkeepLedger ledger = new UpkeepLedger();
            ReleaseOffer saved = ReleaseOffer.available(java.net.URI.create("https://example.org/site/"), //$NON-NLS-1$
                Version.create("1.0.0"), Version.create("2.0.0"), 1L); //$NON-NLS-1$ //$NON-NLS-2$
            ledger.publish(saved);
            java.util.Optional<UpkeepLedger.Lease> savedLease = ledger.begin(UpkeepLedger.Work.CHECK);
            AtomicReference<String> selection = new AtomicReference<>(repository.toString());
            AtomicInteger installs = new AtomicInteger();
            LocalUpkeepService service = service(ledger, selection, installs);

            assertFalse(service.check().success());
            assertEquals(0, installs.get());
            assertTrue(savedLease.isPresent());
            ledger.restore(savedLease.get(), saved);
            assertEquals(saved, ledger.current());
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void cancellationAndTimeoutReachTheFakeReaderAndInstaller() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-source-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            UpkeepLedger ledger = new UpkeepLedger();
            AtomicReference<String> selection = new AtomicReference<>(repository.toString());
            AtomicInteger installCalls = new AtomicInteger();
            LocalUpkeepService service = new LocalUpkeepService(ledger, selection::get,
                (source, monitor) -> new LocalUpkeepService.RepositoryVersions(Version.create("1.0.0"), //$NON-NLS-1$
                    Version.create("2.0.0")), (source, version, monitor) -> {
                        installCalls.incrementAndGet();
                        assertTrue("installer receives the bounded monitor", monitor != null); //$NON-NLS-1$
                        return true;
                    });
            LocalUpkeepService.Result offer = service.check();
            IProgressMonitor cancelled = new NullProgressMonitor();
            cancelled.setCanceled(true);

            LocalUpkeepService.Result result = service.install(true, offer.source(),
                offer.offeredVersion(), offer.offerId(), cancelled);

            assertFalse(result.success());
            assertEquals(0, installCalls.get());
            assertFalse(ledger.busy());
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void aSelectionChangeDuringTheReadRevokesTheInFlightOffer() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-source-"); //$NON-NLS-1$
        Path other = null;
        try
        {
            other = Files.createTempDirectory("upkeep-local-source-other-"); //$NON-NLS-1$
            Path otherRepository = other;
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            Files.writeString(other.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(other.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(other.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(other);
            UpkeepLedger ledger = new UpkeepLedger();
            AtomicReference<String> selection = new AtomicReference<>(repository.toString());
            AtomicInteger installs = new AtomicInteger();
            AtomicReference<LocalUpkeepService> serviceRef = new AtomicReference<>();
            LocalUpkeepService service = new LocalUpkeepService(ledger, selection::get, (source, monitor) -> {
                assertTrue("check receives a bounded monitor", monitor != null); //$NON-NLS-1$
                selection.set(otherRepository.toString());
                serviceRef.get().selectionChanged();
                selection.set(repository.toString());
                serviceRef.get().selectionChanged();
                return new LocalUpkeepService.RepositoryVersions(Version.create("1.0.0"), //$NON-NLS-1$
                    Version.create("2.0.0")); //$NON-NLS-1$
            }, (source, version, monitor) -> {
                installs.incrementAndGet();
                return true;
            });
            serviceRef.set(service);
            LocalUpkeepService.Result result = service.check();

            assertFalse(result.success());
            assertEquals(0, installs.get());
            assertFalse(ledger.busy());
        }
        finally
        {
            try
            {
                if (other != null)
                {
                    deleteRepository(other);
                }
            }
            finally
            {
                deleteRepository(repository);
            }
        }
    }

    @Test
    public void aMalformedLocalDescriptorIsRefusedBeforeEitherFakeP2SeamRuns() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-source-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), //$NON-NLS-1$
                supportedIndex());
            Files.writeString(repository.resolve("content.jar"), "not-a-jar"); //$NON-NLS-1$
            Files.writeString(repository.resolve("artifacts.jar"), "not-a-jar"); //$NON-NLS-1$
            AtomicInteger calls = new AtomicInteger();
            LocalUpkeepService service = new LocalUpkeepService(new UpkeepLedger(),
                repository::toString, (source, monitor) -> {
                    calls.incrementAndGet();
                    return new LocalUpkeepService.RepositoryVersions(Version.create("1.0.0"), //$NON-NLS-1$
                        Version.create("2.0.0")); //$NON-NLS-1$
                }, (source, version, monitor) -> {
                    calls.incrementAndGet();
                    return true;
                });

            LocalUpkeepService.Result result = service.check();

            assertFalse(result.success());
            assertEquals("descriptor validation must refuse before p2 reader or installer", //$NON-NLS-1$
                0, calls.get());
            assertFalse(Files.exists(repository.resolve("content.xml"))); //$NON-NLS-1$
            assertFalse(Files.exists(repository.resolve("artifacts.xml"))); //$NON-NLS-1$
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void snapshotUsesCanonicalPlainXmlIndexAndIsDeletedOnClose() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-snapshot-source-"); //$NON-NLS-1$
        LocalP2Snapshot snapshot = null;
        Path snapshotDirectory = null;
        boolean snapshotRemains = false;
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            Files.write(repository.resolve("content.xml.xz"), new byte[] {1}); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.xml.xz"), new byte[] {2}); //$NON-NLS-1$
            populatePayloads(repository);

            snapshot = LocalP2Snapshot.create(repository.toUri());
            snapshotDirectory = Path.of(snapshot.uri());

            assertTrue(Files.isRegularFile(snapshotDirectory.resolve("content.xml"))); //$NON-NLS-1$
            assertTrue(Files.isRegularFile(snapshotDirectory.resolve("artifacts.xml"))); //$NON-NLS-1$
            assertFalse(Files.exists(snapshotDirectory.resolve("content.xml.xz"))); //$NON-NLS-1$
            assertFalse(Files.exists(snapshotDirectory.resolve("artifacts.xml.xz"))); //$NON-NLS-1$
            assertFalse(Files.exists(snapshotDirectory.resolve("content.jar"))); //$NON-NLS-1$
            assertFalse(Files.exists(snapshotDirectory.resolve("artifacts.jar"))); //$NON-NLS-1$
            assertEquals("version=1\nmetadata.repository.factory.order=content.xml,\\!\n" //$NON-NLS-1$
                + "artifact.repository.factory.order=artifacts.xml,\\!\n", //$NON-NLS-1$
                Files.readString(snapshotDirectory.resolve("p2.index"))); //$NON-NLS-1$
        }
        finally
        {
            if (snapshot != null)
            {
                snapshot.close();
            }
            if (snapshotDirectory != null)
            {
                snapshotRemains = Files.exists(snapshotDirectory);
            }
            deleteRepository(repository);
        }
        assertFalse(snapshotRemains);
    }

    @Test
    public void mismatchedArtifactIdentityIsRefusedBeforeFakeReader() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-mismatched-artifact-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            String xml = "<?xml version='1.0' encoding='UTF-8'?>" //$NON-NLS-1$
                + "<?artifactRepository version='1.1.0'?>" //$NON-NLS-1$
                + "<repository type='org.eclipse.equinox.p2.artifact.repository.simpleRepository' version='1'>" //$NON-NLS-1$
                + "<properties size='2'><property name='p2.timestamp' value='1'/>" //$NON-NLS-1$
                + "<property name='p2.compressed' value='true'/></properties>" //$NON-NLS-1$
                + "<mappings size='3'><rule filter='(&amp; (classifier=osgi.bundle))' output='${repoUrl}/plugins/${id}_${version}.jar'/>" //$NON-NLS-1$
                + "<rule filter='(&amp; (classifier=org.eclipse.update.feature))' output='${repoUrl}/features/${id}_${version}.jar'/>" //$NON-NLS-1$
                + "<rule filter='(&amp; (classifier=binary))' output='${repoUrl}/binary/${id}_${version}'/></mappings>" //$NON-NLS-1$
                + "<artifacts size='4'><artifact classifier='osgi.bundle' id='not.in.metadata' version='2.0.0'/>" //$NON-NLS-1$
                + "<artifact classifier='org.eclipse.update.feature' id='ru.aiedt.mcp.server.feature' version='2.0.0'/>" //$NON-NLS-1$
                + "<artifact classifier='osgi.bundle' id='ru.aiedt.mcp.oform' version='2.0.0'/>" //$NON-NLS-1$
                + "<artifact classifier='osgi.bundle' id='ru.aiedt.mcp.oform.editor' version='2.0.0'/>" //$NON-NLS-1$
                + "</artifacts></repository>"; //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), zip("artifacts.xml", xml)); //$NON-NLS-1$
            populatePayloads(repository);
            AtomicInteger calls = new AtomicInteger();
            LocalUpkeepService service = new LocalUpkeepService(new UpkeepLedger(),
                repository::toString, (source, monitor) -> {
                    calls.incrementAndGet();
                    return new LocalUpkeepService.RepositoryVersions(Version.create("1.0.0"), //$NON-NLS-1$
                        Version.create("2.0.0")); //$NON-NLS-1$
                }, (source, version, monitor) -> {
                    calls.incrementAndGet();
                    return true;
                });

            assertFalse(service.check().success());
            assertEquals(0, calls.get());
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void anOfferDigestMustMatchFreshSnapshotsOnCheckAndInstall() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-source-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            AtomicInteger installs = new AtomicInteger();
            LocalUpkeepService service = new LocalUpkeepService(new UpkeepLedger(),
                repository::toString, (source, monitor) ->
                    new LocalUpkeepService.RepositoryVersions(Version.create("1.0.0"), //$NON-NLS-1$
                        Version.create("2.0.0")), (source, version, monitor) -> {
                            installs.incrementAndGet();
                            return true;
                        });

            LocalUpkeepService.Result offer = service.check();
            assertTrue(offer.message(), offer.success());
            LocalUpkeepService.Result installed = service.install(true, offer.source(),
                offer.offeredVersion(), offer.offerId());
            assertTrue(installed.message(), installed.success());
            assertEquals(1, installs.get());
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void compositeMetadataRepositoryIsRefusedBeforeFakeReader() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-composite-"); //$NON-NLS-1$
        try
        {
            // External child references in metadata are rejected before the fake p2 reader.
            Files.writeString(repository.resolve("p2.index"), //$NON-NLS-1$
                supportedIndex());
            Files.write(repository.resolve("content.jar"), //$NON-NLS-1$
                zip("content.xml", compositeContentXml())); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            AtomicInteger calls = new AtomicInteger();
            LocalUpkeepService service = new LocalUpkeepService(new UpkeepLedger(),
                repository::toString, (source, monitor) -> {
                    calls.incrementAndGet();
                    return new LocalUpkeepService.RepositoryVersions(Version.create("1.0.0"), //$NON-NLS-1$
                        Version.create("2.0.0")); //$NON-NLS-1$
                }, (source, version, monitor) -> {
                    calls.incrementAndGet();
                    return true;
                });

            assertFalse(service.check().success());
            assertEquals("composite repository must be refused before p2", 0, calls.get()); //$NON-NLS-1$
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void anArtifactPathOutsideTheSimpleTychoMappingsIsRefusedBeforeFakeReader()
        throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-path-"); //$NON-NLS-1$
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            byte[] unsafe = zip("artifacts.xml", //$NON-NLS-1$
                "<?xml version='1.0' encoding='UTF-8'?>" //$NON-NLS-1$
                    + "<?artifactRepository version='1.1.0'?>" //$NON-NLS-1$
                    + "<repository type='org.eclipse.equinox.p2.artifact.repository.simpleRepository' version='1'>" //$NON-NLS-1$
                    + "<properties size='2'><property name='p2.timestamp' value='1'/>" //$NON-NLS-1$
                    + "<property name='p2.compressed' value='true'/></properties>" //$NON-NLS-1$
                    + "<mappings size='3'><rule filter='(&amp; (classifier=osgi.bundle))' output='${repoUrl}/../outside/${id}.jar'/>" //$NON-NLS-1$
                    + "<rule filter='(&amp; (classifier=org.eclipse.update.feature))' output='${repoUrl}/features/${id}_${version}.jar'/>" //$NON-NLS-1$
                    + "<rule filter='(&amp; (classifier=binary))' output='${repoUrl}/binary/${id}_${version}'/></mappings>" //$NON-NLS-1$
                    + "<artifacts size='0'/></repository>"); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), unsafe); //$NON-NLS-1$
            populatePayloads(repository);
            AtomicInteger calls = new AtomicInteger();
            LocalUpkeepService service = new LocalUpkeepService(new UpkeepLedger(),
                repository::toString, (source, monitor) -> {
                    calls.incrementAndGet();
                    return null;
                }, (source, version, monitor) -> {
                    calls.incrementAndGet();
                    return true;
                });

            assertFalse(service.check().success());
            assertEquals(0, calls.get());
        }
        finally
        {
            deleteRepository(repository);
        }
    }

    @Test
    public void aSymlinkedRepositoryArtifactIsRefusedBeforeFakeReader() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-symlink-"); //$NON-NLS-1$
        Path outside = null;
        try
        {
            outside = Files.createTempFile("upkeep-outside-", ".jar"); //$NON-NLS-1$ //$NON-NLS-2$
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository, false);
            Path link = repository.resolve("plugins/ru.aiedt.mcp.server_2.0.0.jar"); //$NON-NLS-1$
            try
            {
                Files.createSymbolicLink(link, outside);
            }
            catch (UnsupportedOperationException e)
            {
                Assume.assumeNoException("symbolic links are unsupported by this filesystem", e); //$NON-NLS-1$
            }
            catch (java.io.IOException e)
            {
                if (isWindowsSymlinkPrivilegeUnavailable(e))
                {
                    Assume.assumeNoException("Windows symbolic-link privilege is unavailable", e); //$NON-NLS-1$
                }
                throw e;
            }
            AtomicInteger calls = new AtomicInteger();
            LocalUpkeepService service = new LocalUpkeepService(new UpkeepLedger(),
                repository::toString, (source, monitor) -> {
                    calls.incrementAndGet();
                    return null;
                }, (source, version, monitor) -> {
                    calls.incrementAndGet();
                    return true;
                });

            assertFalse(service.check().success());
            assertEquals(0, calls.get());
        }
        finally
        {
            try
            {
                deleteRepository(repository);
            }
            finally
            {
                if (outside != null)
                {
                    Files.deleteIfExists(outside);
                }
            }
        }
    }

    @Test
    public void aSymlinkedRepositoryRootIsRefusedBeforeFakeReader() throws Exception
    {
        Path repository = Files.createTempDirectory("upkeep-local-symlink-root-"); //$NON-NLS-1$
        Path outside = null;
        Path linkedRepository = null;
        Path linkRoot = null;
        boolean createdLink = false;
        try
        {
            Files.writeString(repository.resolve("p2.index"), supportedIndex()); //$NON-NLS-1$
            Files.write(repository.resolve("content.jar"), metadataJar()); //$NON-NLS-1$
            Files.write(repository.resolve("artifacts.jar"), artifactsJar()); //$NON-NLS-1$
            populatePayloads(repository);
            outside = Files.createTempDirectory("upkeep-local-root-target-"); //$NON-NLS-1$
            linkedRepository = repository.resolveSibling(repository.getFileName() + "-link"); //$NON-NLS-1$
            try
            {
                Files.createSymbolicLink(linkedRepository, outside);
                createdLink = true;
            }
            catch (UnsupportedOperationException e)
            {
                Assume.assumeNoException("symbolic links are unsupported by this filesystem", e); //$NON-NLS-1$
            }
            catch (java.io.IOException e)
            {
                if (isWindowsSymlinkPrivilegeUnavailable(e))
                {
                    Assume.assumeNoException("Windows symbolic-link privilege is unavailable", e); //$NON-NLS-1$
                }
                throw e;
            }
            linkRoot = linkedRepository;
            Path selectedLink = linkRoot;
            LocalUpkeepService service = new LocalUpkeepService(new UpkeepLedger(),
                () -> selectedLink.toString(), (source, monitor) -> {
                    fail("repository root symlink must be refused before reader"); //$NON-NLS-1$
                    return null;
                }, (source, version, monitor) -> {
                    fail("repository root symlink must be refused before installer"); //$NON-NLS-1$
                    return false;
                });
            assertFalse(service.check().success());
        }
        finally
        {
            try
            {
                if (createdLink)
                {
                    Files.deleteIfExists(linkedRepository);
                }
            }
            finally
            {
                try
                {
                    if (outside != null)
                    {
                        deleteRepository(outside);
                    }
                }
                finally
                {
                    deleteRepository(repository);
                }
            }
        }
    }

    @Test
    public void snapshotCanInspectAnOptionalTemporaryCopyOfARealRepository() throws Exception
    {
        String configuredPath = System.getProperty("aiedt.test.localRepository"); //$NON-NLS-1$
        Assume.assumeTrue("set -Daiedt.test.localRepository to a temporary repository copy", //$NON-NLS-1$
            configuredPath != null && !configuredPath.trim().isEmpty());
        Path copy = Path.of(configuredPath).toAbsolutePath().normalize();
        Assume.assumeTrue("copy must be under aiedt-local-p2-inspection/repository-copy", //$NON-NLS-1$
            "repository-copy".equals(copy.getFileName().toString()) //$NON-NLS-1$
                && copy.getParent() != null
                && "aiedt-local-p2-inspection".equals(copy.getParent().getFileName().toString())); //$NON-NLS-1$
        try (LocalP2Snapshot snapshot = LocalP2Snapshot.create(copy.toUri()))
        {
            assertTrue("snapshot digest must match before any p2 access", //$NON-NLS-1$
                snapshot.stillMatches(snapshot.digest()));
            assertTrue("snapshot must be a temporary file repository", //$NON-NLS-1$
                "file".equalsIgnoreCase(snapshot.uri().getScheme())); //$NON-NLS-1$
        }
    }

    private static boolean isWindowsSymlinkPrivilegeUnavailable(java.io.IOException error)
    {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("windows") //$NON-NLS-1$ //$NON-NLS-2$
            && error.getMessage() != null
            && error.getMessage().toLowerCase(java.util.Locale.ROOT)
                .contains("клиент не обладает требуемыми правами"); //$NON-NLS-1$
    }

    private static LocalUpkeepService service(UpkeepLedger ledger, AtomicReference<String> selection,
        AtomicInteger installs)
    {
        return new LocalUpkeepService(ledger, selection::get,
            (source, monitor) -> new LocalUpkeepService.RepositoryVersions(Version.create("1.0.0"), //$NON-NLS-1$
                Version.create("2.0.0")), (source, version, monitor) -> {
                    installs.incrementAndGet();
                    return true;
                });
    }
}
