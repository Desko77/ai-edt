/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.upkeep;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.equinox.p2.core.IProvisioningAgent;
import org.eclipse.equinox.p2.core.IProvisioningAgentProvider;
import org.eclipse.equinox.p2.core.ProvisionException;
import org.eclipse.equinox.p2.metadata.IInstallableUnit;
import org.eclipse.equinox.p2.metadata.MetadataFactory;
import org.eclipse.equinox.p2.metadata.MetadataFactory.InstallableUnitDescription;
import org.eclipse.equinox.p2.metadata.Version;
import org.eclipse.equinox.p2.query.IQueryable;
import org.eclipse.equinox.p2.repository.artifact.IArtifactRepositoryManager;
import org.eclipse.equinox.p2.repository.metadata.IMetadataRepository;
import org.eclipse.equinox.p2.repository.metadata.IMetadataRepositoryManager;
import org.junit.Test;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;

/**
 * Covers the two checks that stand between a resolved plan and the running IDE: that the plan is
 * confined to this plugin, and that what it installs is what the caller approved.
 * <p>
 * Neither is a barrier against a hostile site - nothing here is - but both catch the failures that
 * would otherwise be silent. The list handed to an update operation is only a root; p2 works out the
 * rest, and a plan that quietly reached further would look exactly like a successful one.
 * </p>
 */
public class ReleaseAdoptionTest
{
    private static final URI SITE = URI.create("https://example.org/aiedt/"); //$NON-NLS-1$
    private static final Version VERSION = Version.create("3.2.0.202609011200"); //$NON-NLS-1$

    private Path temporaryRoot;

    private void deleteTemporaryRoot() throws Exception
    {
        if (temporaryRoot != null)
        {
            try (java.util.stream.Stream<Path> paths = Files.walk(temporaryRoot))
            {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try
                    {
                        Files.deleteIfExists(path);
                    }
                    catch (java.io.IOException e)
                    {
                        throw new java.io.UncheckedIOException(e);
                    }
                });
            }
        }
    }

    @Test
    public void refreshAcceptsAValidLocalRepositoryUnknownToBothManagers() throws Exception
    {
        temporaryRoot = Files.createTempDirectory("p2 refresh test with spaces "); //$NON-NLS-1$
        URI repository = temporaryRoot.resolve("local repository").toUri(); //$NON-NLS-1$
        Files.createDirectory(Path.of(repository));
        Path validatorArea = Files.createDirectory(temporaryRoot.resolve("validator agent")); //$NON-NLS-1$
        Path refreshArea = Files.createDirectory(temporaryRoot.resolve("refresh agent")); //$NON-NLS-1$
        IProvisioningAgent validator = null;
        IProvisioningAgent refreshAgent = null;
        try
        {
            validator = createAgent(validatorArea.toUri());
            refreshAgent = createAgent(refreshArea.toUri());
            IMetadataRepositoryManager validatorMetadata = validator.getService(IMetadataRepositoryManager.class);
            IArtifactRepositoryManager validatorArtifacts = validator.getService(IArtifactRepositoryManager.class);
            assertNotNull("metadata manager is unavailable", validatorMetadata); //$NON-NLS-1$
            assertNotNull("artifact manager is unavailable", validatorArtifacts); //$NON-NLS-1$

            IMetadataRepository createdMetadata = validatorMetadata.createRepository(repository,
                "local refresh fixture", IMetadataRepositoryManager.TYPE_SIMPLE_REPOSITORY, Map.of()); //$NON-NLS-1$
            assertNotNull("metadata repository creation failed", createdMetadata); //$NON-NLS-1$
            assertNotNull("artifact repository creation failed", validatorArtifacts.createRepository(repository,
                "local refresh fixture", IArtifactRepositoryManager.TYPE_SIMPLE_REPOSITORY, Map.of())); //$NON-NLS-1$
            assertTrue("could not clear validator metadata registration", //$NON-NLS-1$
                validatorMetadata.removeRepository(repository));
            assertTrue("could not clear validator artifact registration", //$NON-NLS-1$
                validatorArtifacts.removeRepository(repository));
            assertNotNull("metadata descriptor is not readable", //$NON-NLS-1$
                validatorMetadata.loadRepository(repository, new NullProgressMonitor()));
            assertNotNull("artifact descriptor is not readable", //$NON-NLS-1$
                validatorArtifacts.loadRepository(repository, new NullProgressMonitor()));
            validator.stop();
            validator = null;

            IMetadataRepositoryManager refreshMetadata = refreshAgent.getService(IMetadataRepositoryManager.class);
            IArtifactRepositoryManager refreshArtifacts = refreshAgent.getService(IArtifactRepositoryManager.class);
            assertNotNull("metadata manager is unavailable", refreshMetadata); //$NON-NLS-1$
            assertNotNull("artifact manager is unavailable", refreshArtifacts); //$NON-NLS-1$
            assertFalse("metadata repository must be unknown before refresh", //$NON-NLS-1$
                refreshMetadata.contains(repository));
            assertFalse("artifact repository must be unknown before refresh", //$NON-NLS-1$
                refreshArtifacts.contains(repository));

            try
            {
                ReleaseAdoption.refreshRepositories(refreshMetadata, refreshArtifacts, repository,
                    new NullProgressMonitor());
            }
            catch (Exception e)
            {
                org.junit.Assert.fail("A readable local p2 repository unknown to both managers " //$NON-NLS-1$
                    + "must be refreshed successfully; cause: " + e.getMessage()); //$NON-NLS-1$
            }
            assertTrue("metadata manager must register the refreshed repository", //$NON-NLS-1$
                refreshMetadata.contains(repository));
            assertTrue("artifact manager must register the refreshed repository", //$NON-NLS-1$
                refreshArtifacts.contains(repository));
        }
        finally
        {
            if (validator != null)
            {
                validator.stop();
            }
            if (refreshAgent != null)
            {
                refreshAgent.stop();
            }
            deleteTemporaryRoot();
        }
    }

    @Test
    public void refreshLoadsAnUnknownArtifactRepositoryWhenMetadataIsAlreadyKnown() throws Exception
    {
        temporaryRoot = Files.createTempDirectory("p2 mixed refresh test with spaces "); //$NON-NLS-1$
        URI repository = temporaryRoot.resolve("local repository").toUri(); //$NON-NLS-1$
        Files.createDirectory(Path.of(repository));
        IProvisioningAgent agent = null;
        try
        {
            agent = createAgent(temporaryRoot.resolve("agent").toUri()); //$NON-NLS-1$
            IMetadataRepositoryManager metadata = agent.getService(IMetadataRepositoryManager.class);
            IArtifactRepositoryManager artifacts = agent.getService(IArtifactRepositoryManager.class);
            assertNotNull("metadata manager is unavailable", metadata); //$NON-NLS-1$
            assertNotNull("artifact manager is unavailable", artifacts); //$NON-NLS-1$
            assertNotNull("metadata repository creation failed", metadata.createRepository(repository,
                "local mixed refresh fixture", IMetadataRepositoryManager.TYPE_SIMPLE_REPOSITORY, Map.of())); //$NON-NLS-1$
            assertNotNull("artifact repository creation failed", artifacts.createRepository(repository,
                "local mixed refresh fixture", IArtifactRepositoryManager.TYPE_SIMPLE_REPOSITORY, Map.of())); //$NON-NLS-1$
            assertTrue("could not clear artifact registration", artifacts.removeRepository(repository)); //$NON-NLS-1$
            assertTrue("artifact repository must start unknown", !artifacts.contains(repository)); //$NON-NLS-1$

            ReleaseAdoption.refreshRepositories(metadata, artifacts, repository, new NullProgressMonitor());

            assertTrue("metadata repository must remain known after refresh", metadata.contains(repository)); //$NON-NLS-1$
            assertTrue("artifact repository must be loaded", artifacts.contains(repository)); //$NON-NLS-1$
        }
        finally
        {
            if (agent != null)
            {
                agent.stop();
            }
            deleteTemporaryRoot();
        }
    }

    @Test
    public void refreshLoadsAnUnknownMetadataRepositoryWhenArtifactsAreAlreadyKnown() throws Exception
    {
        temporaryRoot = Files.createTempDirectory("p2 mixed metadata refresh test with spaces "); //$NON-NLS-1$
        URI repository = temporaryRoot.resolve("local repository").toUri(); //$NON-NLS-1$
        Files.createDirectory(Path.of(repository));
        IProvisioningAgent agent = null;
        try
        {
            agent = createAgent(temporaryRoot.resolve("agent").toUri()); //$NON-NLS-1$
            IMetadataRepositoryManager metadata = agent.getService(IMetadataRepositoryManager.class);
            IArtifactRepositoryManager artifacts = agent.getService(IArtifactRepositoryManager.class);
            assertNotNull("metadata manager is unavailable", metadata); //$NON-NLS-1$
            assertNotNull("artifact manager is unavailable", artifacts); //$NON-NLS-1$
            assertNotNull("metadata repository creation failed", metadata.createRepository(repository,
                "local mixed refresh fixture", IMetadataRepositoryManager.TYPE_SIMPLE_REPOSITORY, Map.of())); //$NON-NLS-1$
            assertNotNull("artifact repository creation failed", artifacts.createRepository(repository,
                "local mixed refresh fixture", IArtifactRepositoryManager.TYPE_SIMPLE_REPOSITORY, Map.of())); //$NON-NLS-1$
            assertTrue("could not clear metadata registration", metadata.removeRepository(repository)); //$NON-NLS-1$
            assertTrue("metadata repository must start unknown", !metadata.contains(repository)); //$NON-NLS-1$

            ReleaseAdoption.refreshRepositories(metadata, artifacts, repository, new NullProgressMonitor());

            assertTrue("metadata repository must be loaded", metadata.contains(repository)); //$NON-NLS-1$
            assertTrue("artifact repository must remain known after refresh", artifacts.contains(repository)); //$NON-NLS-1$
        }
        finally
        {
            if (agent != null)
            {
                agent.stop();
            }
            deleteTemporaryRoot();
        }
    }

    @Test
    public void refreshesBothKnownRepositoriesOnEveryCall() throws Exception
    {
        temporaryRoot = Files.createTempDirectory("p2 repeat refresh test with spaces "); //$NON-NLS-1$
        URI repository = temporaryRoot.resolve("local repository").toUri(); //$NON-NLS-1$
        Files.createDirectory(Path.of(repository));
        IProvisioningAgent agent = null;
        try
        {
            agent = createAgent(temporaryRoot.resolve("agent").toUri()); //$NON-NLS-1$
            IMetadataRepositoryManager metadata = agent.getService(IMetadataRepositoryManager.class);
            IArtifactRepositoryManager artifacts = agent.getService(IArtifactRepositoryManager.class);
            assertNotNull("metadata manager is unavailable", metadata); //$NON-NLS-1$
            assertNotNull("artifact manager is unavailable", artifacts); //$NON-NLS-1$
            assertNotNull("metadata repository creation failed", metadata.createRepository(repository,
                "local repeat refresh fixture", IMetadataRepositoryManager.TYPE_SIMPLE_REPOSITORY, Map.of())); //$NON-NLS-1$
            assertNotNull("artifact repository creation failed", artifacts.createRepository(repository,
                "local repeat refresh fixture", IArtifactRepositoryManager.TYPE_SIMPLE_REPOSITORY, Map.of())); //$NON-NLS-1$

            ReleaseAdoption.refreshRepositories(metadata, artifacts, repository, new NullProgressMonitor());
            ReleaseAdoption.refreshRepositories(metadata, artifacts, repository, new NullProgressMonitor());

            assertTrue("metadata repository must remain known after repeated refresh", metadata.contains(repository)); //$NON-NLS-1$
            assertTrue("artifact repository must remain known after repeated refresh", artifacts.contains(repository)); //$NON-NLS-1$
        }
        finally
        {
            if (agent != null)
            {
                agent.stop();
            }
            deleteTemporaryRoot();
        }
    }

    private static IProvisioningAgent createAgent(URI location) throws ProvisionException
    {
        Bundle bundle = FrameworkUtil.getBundle(ReleaseAdoptionTest.class);
        assertNotNull("test must run inside OSGi", bundle); //$NON-NLS-1$
        BundleContext context = bundle.getBundleContext();
        assertNotNull("test bundle has no context", context); //$NON-NLS-1$
        org.osgi.framework.ServiceReference<IProvisioningAgentProvider> reference =
            context.getServiceReference(IProvisioningAgentProvider.class);
        assertNotNull("p2 agent provider is unavailable", reference); //$NON-NLS-1$
        try
        {
            IProvisioningAgentProvider provider = context.getService(reference);
            assertNotNull("p2 agent provider service is unavailable", provider); //$NON-NLS-1$
            IProvisioningAgent agent = provider.createAgent(location);
            assertNotNull("the test runtime must provide p2 managers", agent); //$NON-NLS-1$
            return agent;
        }
        finally
        {
            context.ungetService(reference);
        }
    }

    @Test
    public void anUpdateMayTouchTheFeatureItsJarAndAllThreeBundles()
    {
        // Five, not one. Naming only the feature group would refuse the ordinary shape of our own
        // update, because the group requires its jar and all three bundles the feature includes.
        assertTrue(ReleaseAdoption.ALLOWED_UNITS.contains("ru.aiedt.mcp.server.feature.feature.group")); //$NON-NLS-1$
        assertTrue(ReleaseAdoption.ALLOWED_UNITS.contains("ru.aiedt.mcp.server.feature.feature.jar")); //$NON-NLS-1$
        assertTrue(ReleaseAdoption.ALLOWED_UNITS.contains("ru.aiedt.mcp.server")); //$NON-NLS-1$
        assertTrue("the ordinary-forms bundle is listed by its exact id", //$NON-NLS-1$
            ReleaseAdoption.ALLOWED_UNITS.contains("ru.aiedt.mcp.oform")); //$NON-NLS-1$
        assertTrue("the ordinary-forms editor bundle is listed by its exact id", //$NON-NLS-1$
            ReleaseAdoption.ALLOWED_UNITS.contains("ru.aiedt.mcp.oform.editor")); //$NON-NLS-1$
        assertFalse("the allow-list must not grow silently", //$NON-NLS-1$
            ReleaseAdoption.ALLOWED_UNITS.size() != 5);
    }

    @Test
    public void aPlanConfinedToThisPluginRaisesNothing()
    {
        Set<String> strays = new LinkedHashSet<>();
        ReleaseAdoption.collectStrays(
            queryableOf(unit("ru.aiedt.mcp.server.feature.feature.group", "3.2.0"), //$NON-NLS-1$ //$NON-NLS-2$
                unit("ru.aiedt.mcp.server.feature.feature.jar", "3.2.0"), //$NON-NLS-1$ //$NON-NLS-2$
                unit("ru.aiedt.mcp.server", "3.2.0"), //$NON-NLS-1$ //$NON-NLS-2$
                unit("ru.aiedt.mcp.oform", "3.2.0"), //$NON-NLS-1$ //$NON-NLS-2$
                unit("ru.aiedt.mcp.oform.editor", "3.2.0")), //$NON-NLS-1$ //$NON-NLS-2$
            strays);
        assertTrue(strays.toString(), strays.isEmpty());
        assertNull("a plan of exactly the five allowed units is not a refusal", //$NON-NLS-1$
            ReleaseAdoption.refusalOf(strays));
    }

    @Test
    public void theEditorBundleIsAdoptedOnlyUnderItsExactId()
    {
        Set<String> strays = new LinkedHashSet<>();
        ReleaseAdoption.collectStrays(
            queryableOf(unit("ru.aiedt.mcp.oform.editor", "3.2.0")), strays); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(strays.toString(), strays.isEmpty());

        Set<String> lookAlike = new LinkedHashSet<>();
        ReleaseAdoption.collectStrays(
            queryableOf(unit("ru.aiedt.mcp.oform.editor.evil", "3.2.0")), lookAlike); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, lookAlike.size());
        assertTrue(lookAlike.iterator().next().contains("ru.aiedt.mcp.oform.editor.evil")); //$NON-NLS-1$
    }

    @Test
    public void theLegacyPrivateFeatureIsRefusedWithItsRemovalNamed()
    {
        Set<String> strays = new LinkedHashSet<>();
        ReleaseAdoption.collectStrays(
            queryableOf(unit("ru.aiedt.mcp.server", "3.2.0"), //$NON-NLS-1$ //$NON-NLS-2$
                unit("ru.aiedt.mcp.oform.feature.feature.group", "0.1.0")), //$NON-NLS-1$ //$NON-NLS-2$
            strays);
        assertTrue(strays.toString(), strays.size() == 1);

        String refusal = ReleaseAdoption.refusalOf(strays);
        assertTrue("the legacy feature is named: " + refusal, //$NON-NLS-1$
            refusal.contains("ru.aiedt.mcp.oform.feature.feature.group")); //$NON-NLS-1$
        assertTrue("the refusal says what to do with it: " + refusal, //$NON-NLS-1$
            refusal.contains("uninstalled through p2")); //$NON-NLS-1$
        assertTrue("and that this update removes nothing itself: " + refusal, //$NON-NLS-1$
            refusal.contains("removes nothing itself")); //$NON-NLS-1$
    }

    @Test
    public void theLegacyFeatureJarIsTheSameLegacyAndALookAlikeIsOnlyAStray()
    {
        Set<String> strays = new LinkedHashSet<>();
        ReleaseAdoption.collectStrays(
            queryableOf(unit("ru.aiedt.mcp.oform.feature.feature.jar", "0.1.0")), //$NON-NLS-1$ //$NON-NLS-2$
            strays);
        assertTrue(ReleaseAdoption.refusalOf(strays).contains("uninstalled through p2")); //$NON-NLS-1$

        Set<String> lookAlike = new LinkedHashSet<>();
        ReleaseAdoption.collectStrays(
            queryableOf(unit("ru.aiedt.mcp.oform.reporting", "9.9.9")), lookAlike); //$NON-NLS-1$ //$NON-NLS-2$
        String plain = ReleaseAdoption.refusalOf(lookAlike);
        assertTrue("an id merely starting with ours must not pass", plain.contains("ru.aiedt.mcp.oform.reporting")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("and it is not read as the legacy feature", //$NON-NLS-1$
            plain.contains("uninstalled through p2")); //$NON-NLS-1$
    }

    @Test
    public void anythingElseInThePlanIsNamedAndRefused()
    {
        Set<String> strays = new LinkedHashSet<>();
        ReleaseAdoption.collectStrays(
            queryableOf(unit("ru.aiedt.mcp.server", "3.2.0"), //$NON-NLS-1$ //$NON-NLS-2$
                unit("com._1c.g5.v8.dt.feature.feature.group", "2026.1.0")), //$NON-NLS-1$ //$NON-NLS-2$
            strays);

        assertTrue(strays.toString(), strays.size() == 1);
        // Named, not just counted: a refusal that does not say what the plan wanted to change leaves
        // the user with nothing to judge.
        assertTrue(strays.toString(),
            strays.iterator().next().contains("com._1c.g5.v8.dt.feature.feature.group")); //$NON-NLS-1$
    }

    @Test
    public void aLookAlikeIdIsNotMistakenForOurs()
    {
        Set<String> strays = new LinkedHashSet<>();
        ReleaseAdoption.collectStrays(
            queryableOf(unit("ru.aiedt.mcp.server.evil", "9.9.9")), strays); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("an id merely starting with ours must not pass", strays.size() == 1); //$NON-NLS-1$
    }

    @Test
    public void nothingToInstallIsRefusedBeforeAnythingIsTouched()
    {
        assertRefused(ReleaseAdoption.install(null, VERSION, null));
        assertRefused(ReleaseAdoption.install(SITE, null, null));
    }

    @Test
    public void anInstallationP2DoesNotManageIsRefusedWithoutReachingTheSite()
    {
        // In this runtime p2 holds no profile for the code under test, so the refusal must come from
        // the local check. If it ever did reach for the site, this test would be the one that hangs.
        ReleaseAdoption.Outcome outcome = ReleaseAdoption.install(SITE, VERSION, null);
        assertRefused(outcome);
        assertTrue(outcome.problem(), outcome.problem().contains("p2")); //$NON-NLS-1$
    }

    private static void assertRefused(ReleaseAdoption.Outcome outcome)
    {
        assertNotNull(outcome);
        assertFalse(outcome.applied());
        assertNotNull(outcome.problem());
        assertNull(outcome.version());
    }

    private static IInstallableUnit unit(String id, String version)
    {
        InstallableUnitDescription description = new InstallableUnitDescription();
        description.setId(id);
        description.setVersion(Version.create(version));
        return MetadataFactory.createInstallableUnit(description);
    }

    private static IQueryable<IInstallableUnit> queryableOf(IInstallableUnit... units)
    {
        List<IInstallableUnit> all = new ArrayList<>(List.of(units));
        return (query, monitor) -> query.perform(all.iterator());
    }
}
