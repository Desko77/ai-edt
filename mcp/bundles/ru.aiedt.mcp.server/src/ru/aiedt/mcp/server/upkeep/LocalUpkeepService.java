/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.upkeep;

import java.io.IOException;
import java.net.URI;
import java.nio.file.LinkOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Objects;
import java.util.UUID;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.equinox.p2.metadata.Version;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;

import ru.aiedt.mcp.server.wire.ArgumentValueRefusedException;

/** Local update route isolated from saved-site offers and preferences. */
public final class LocalUpkeepService
{
    @FunctionalInterface
    interface SnapshotFactory
    {
        LocalP2Snapshot create(URI selectedSource) throws Exception;
    }

    /** Reads versions from the selected local repository. */
    @FunctionalInterface
    public interface RepositoryReader
    {
        RepositoryVersions read(URI source, IProgressMonitor monitor) throws Exception;
    }

    /** Installs only the exact version already offered, using the current p2 agent. */
    @FunctionalInterface
    public interface Installer
    {
        boolean install(URI source, Version version,
            org.eclipse.core.runtime.IProgressMonitor monitor) throws Exception;
    }

    /** The installed and offered feature versions read from one repository snapshot. */
    public static final class RepositoryVersions
    {
        private final Version installed;
        private final Version offered;

        public RepositoryVersions(Version installed, Version offered)
        {
            this.installed = installed;
            this.offered = offered;
        }

        public Version installed()
        {
            return installed;
        }

        public Version offered()
        {
            return offered;
        }
    }

    /** Compact operation result for the MCP layer and focused tests. */
    public static final class Result
    {
        private final boolean success;
        private final String source;
        private final String installedVersion;
        private final String offeredVersion;
        private final String offerId;
        private final String message;

        private Result(boolean success, String source, String installedVersion,
            String offeredVersion, String offerId, String message)
        {
            this.success = success;
            this.source = source;
            this.installedVersion = installedVersion;
            this.offeredVersion = offeredVersion;
            this.offerId = offerId;
            this.message = message;
        }

        public boolean success()
        {
            return success;
        }

        public String source()
        {
            return source;
        }

        public String installedVersion()
        {
            return installedVersion;
        }

        public String offeredVersion()
        {
            return offeredVersion;
        }

        public String offerId()
        {
            return offerId;
        }

        public String message()
        {
            return message;
        }
    }

    private static final class Offer
    {
        private final String id;
        private final URI source;
        private final Version installed;
        private final Version offered;
        private final long generation;
        private final String snapshotDigest;

        Offer(String id, URI source, Version installed, Version offered, long generation,
            String snapshotDigest)
        {
            this.id = id;
            this.source = source;
            this.installed = installed;
            this.offered = offered;
            this.generation = generation;
            this.snapshotDigest = snapshotDigest;
        }
    }

    private final UpkeepLedger ledger;
    private final Supplier<String> selection;
    private final RepositoryReader reader;
    private final Installer installer;
    private final SnapshotFactory snapshots;
    private final java.util.concurrent.ConcurrentMap<String, Offer> offersById =
        new java.util.concurrent.ConcurrentHashMap<>();
    private final AtomicReference<Offer> offer = new AtomicReference<>();
    private final Object selectionMonitor = new Object();
    private volatile long knownGeneration;

    /** Creates the production service with a local-only private-agent reader and p2 installer. */
    static LocalUpkeepService production(UpkeepLedger ledger, Supplier<String> selection)
    {
        return new LocalUpkeepService(ledger, selection,
            (source, monitor) -> {
                    org.eclipse.equinox.p2.core.IProvisioningAgent agent = ReleaseFeed.createPrivateAgent();
                    if (agent == null)
                    {
                        return null;
                    }
                    try
                    {
                        org.eclipse.equinox.p2.core.IProvisioningAgent current = ReleaseFeed.currentAgent();
                        org.eclipse.equinox.p2.engine.IProfileRegistry profiles = current == null ? null
                            : current.getService(org.eclipse.equinox.p2.engine.IProfileRegistry.class);
                        org.eclipse.equinox.p2.engine.IProfile profile = profiles == null ? null
                            : profiles.getProfile(org.eclipse.equinox.p2.engine.IProfileRegistry.SELF);
                        java.util.Iterator<org.eclipse.equinox.p2.metadata.IInstallableUnit> units =
                            profile == null ? java.util.Collections.<org.eclipse.equinox.p2.metadata.IInstallableUnit>
                                emptyList().iterator()
                                : profile.query(org.eclipse.equinox.p2.query.QueryUtil.createIUQuery(
                                    ReleaseFeed.FEATURE_IU), null).iterator();
                        Version installed = units.hasNext() ? units.next().getVersion() : null;
                        if (installed == null)
                        {
                            return null;
                        }
                        return new RepositoryVersions(installed,
                            ReleaseFeed.offeredVersionVia(agent, source, monitor));
                    }
                    finally
                    {
                        agent.stop();
                    }
                }, (source, version, monitor) -> {
                    ReleaseAdoption.Outcome outcome = ReleaseAdoption.installLocal(source, version,
                        monitor);
                    if (outcome.cancelled())
                    {
                        throw new OperationCanceledException();
                    }
                    return outcome.applied();
                });
    }

    public LocalUpkeepService(UpkeepLedger ledger, Supplier<String> selection,
        RepositoryReader reader, Installer installer)
    {
        this(ledger, selection, reader, installer, LocalP2Snapshot::create);
    }

    LocalUpkeepService(UpkeepLedger ledger, Supplier<String> selection,
        RepositoryReader reader, Installer installer, SnapshotFactory snapshots)
    {
        this.ledger = Objects.requireNonNull(ledger);
        this.selection = Objects.requireNonNull(selection);
        this.reader = Objects.requireNonNull(reader);
        this.installer = Objects.requireNonNull(installer);
        this.snapshots = Objects.requireNonNull(snapshots);
        this.knownGeneration = ledger.localGeneration();
    }

    /** Invalidates the one-shot offer when the operator changes or clears the selection. */
    public void selectionChanged()
    {
        synchronized (selectionMonitor)
        {
            offer.set(null);
            offersById.clear();
            ledger.localSourceChanged();
            knownGeneration = ledger.localGeneration();
        }
    }

    private void refreshSelectionGeneration()
    {
        long current = ledger.localGeneration();
        synchronized (selectionMonitor)
        {
            if (knownGeneration != current)
            {
                offer.set(null);
                offersById.clear();
                knownGeneration = current;
            }
        }
    }

    /** Reads only the operator-selected local directory. */
    public Result check()
    {
        return check(null);
    }

    Result check(IProgressMonitor suppliedMonitor)
    {
        refreshSelectionGeneration();
        java.util.Optional<UpkeepLedger.Lease> claim = ledger.beginLocal(UpkeepLedger.Work.CHECK);
        if (claim.isEmpty())
        {
            return failure("another update operation is active or a restart is pending"); //$NON-NLS-1$
        }
        offer.set(null);
        offersById.clear();
        UpkeepLedger.Lease lease = claim.get();
        long generation = ledger.localGeneration();
        UpdateDeadline deadline = UpdateDeadline.wrapIfNeeded(suppliedMonitor,
            ReleaseSweep.CHECK_TIMEOUT_MILLIS);
        try
        {
            if (deadline.isCanceled())
            {
                throw new OperationCanceledException();
            }
            URI source = selectedSource();
            if (source == null)
            {
                return failure("no valid operator-selected local source is configured"); //$NON-NLS-1$
            }
            try (LocalP2Snapshot snapshot = snapshots.create(source))
            {
                if (!snapshot.stillMatches(snapshot.digest()))
                {
                    return failure("the isolated local snapshot changed before check"); //$NON-NLS-1$
                }
                RepositoryVersions versions = reader.read(snapshot.uri(), deadline);
                if (deadline.isCanceled())
                {
                    throw new OperationCanceledException();
                }
                if (!snapshot.stillMatches(snapshot.digest()))
                {
                    return failure("the isolated local snapshot changed during check"); //$NON-NLS-1$
                }
                if (!ledger.localLeaseCurrent(lease, generation) || !source.equals(selectedSource()))
                {
                    return failure("the local source selection changed during the check"); //$NON-NLS-1$
                }
                if (versions == null || versions.offered() == null || versions.installed() == null
                    || !UpkeepPolicy.isNewer(versions.installed(), versions.offered()))
                {
                    return failure("the local repository offers no newer managed feature version"); //$NON-NLS-1$
                }
                synchronized (selectionMonitor)
                {
                    offer.set(null);
                    offersById.clear();
                    if (!ledger.localLeaseCurrent(lease, generation) || !source.equals(selectedSource()))
                    {
                        return failure("the local source selection changed during the check"); //$NON-NLS-1$
                    }
                    String id = UUID.randomUUID().toString();
                    Offer current = new Offer(id, source, versions.installed(), versions.offered(),
                        generation, snapshot.digest());
                    offer.set(current);
                    offersById.clear();
                    offersById.put(id, current);
                    return new Result(true, source.toString(), versions.installed().toString(),
                        versions.offered().toString(), id, "local update offered"); //$NON-NLS-1$
                }
            }
        }
        catch (OperationCanceledException e)
        {
            return failure(deadline.timedOut() ? "the local check timed out" : "the local check was cancelled"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (Exception e)
        {
            return failure("the local repository could not be read: " + safeMessage(e)); //$NON-NLS-1$
        }
        finally
        {
            ledger.release(lease);
        }
    }

    /** Confirms and installs one exact local offer after taking the shared upkeep slot. */
    public Result install(boolean confirmed, String sourceText, String versionText, String offerId)
    {
        return install(confirmed, sourceText, versionText, offerId, null);
    }

    Result install(boolean confirmed, String sourceText, String versionText, String offerId,
        IProgressMonitor suppliedMonitor)
    {
        refreshSelectionGeneration();
        if (!confirmed)
        {
            return failure("install_local needs confirm=true"); //$NON-NLS-1$
        }
        Version approved;
        try
        {
            approved = Version.create(versionText);
        }
        catch (RuntimeException e)
        {
            throw new ArgumentValueRefusedException("version", versionText, "is malformed", //$NON-NLS-1$ //$NON-NLS-2$
                "an exact p2 version string"); //$NON-NLS-1$
        }
        Offer expected = offerId == null ? null : offersById.get(offerId);
        URI source = selectedSource();
        if (expected == null || source == null || offerId == null || !expected.id.equals(offerId))
        {
            return failure("the local offer is absent, expired, or already used"); //$NON-NLS-1$
        }
        if (sourceText == null || !expected.source.toString().equals(sourceText)
            || !expected.source.equals(source))
        {
            return failure("source does not exactly match the local offer"); //$NON-NLS-1$
        }
        if (approved == null || !expected.offered.equals(approved))
        {
            return failure("version does not exactly match the local offer"); //$NON-NLS-1$
        }
        java.util.Optional<UpkeepLedger.Lease> claim = ledger.beginLocal(UpkeepLedger.Work.INSTALL);
        if (claim.isEmpty())
        {
            return failure("another update operation is active or a restart is pending"); //$NON-NLS-1$
        }
        UpkeepLedger.Lease lease = claim.get();
        UpdateDeadline deadline = UpdateDeadline.wrapIfNeeded(suppliedMonitor,
            ReleaseSweep.INSTALL_TIMEOUT_MILLIS);
        try
        {
            if (deadline.isCanceled())
            {
                throw new OperationCanceledException();
            }
            synchronized (selectionMonitor)
            {
                if (!ledger.localLeaseCurrent(lease, expected.generation)
                    || !expected.source.equals(selectedSource()) || offersById.get(offerId) != expected)
                {
                    return failure("the local offer or operator selection changed before install"); //$NON-NLS-1$
                }
            }
            try (LocalP2Snapshot snapshot = snapshots.create(expected.source))
            {
                if (!snapshot.stillMatches(snapshot.digest())
                    || !expected.snapshotDigest.equals(snapshot.digest()))
                {
                    return failure("the local repository snapshot differs from the checked offer"); //$NON-NLS-1$
                }
                RepositoryVersions current = reader.read(snapshot.uri(), deadline);
                if (deadline.isCanceled())
                {
                    throw new OperationCanceledException();
                }
                synchronized (selectionMonitor)
                {
                    if (!ledger.localLeaseCurrent(lease, expected.generation)
                    || !expected.source.equals(selectedSource()) || offersById.get(offerId) != expected)
                    {
                        return failure("the local offer or operator selection changed during recheck"); //$NON-NLS-1$
                    }
                }
                if (current == null || current.offered() == null
                    || !approved.equals(current.offered())
                    || !expected.installed.equals(current.installed()))
                {
                    return failure("the local repository changed after the offer; run check_local again"); //$NON-NLS-1$
                }
                if (!snapshot.stillMatches(expected.snapshotDigest))
                {
                    return failure("the isolated local snapshot changed during install recheck"); //$NON-NLS-1$
                }
                synchronized (selectionMonitor)
                {
                    if (!ledger.localLeaseCurrent(lease, expected.generation)
                        || !expected.source.equals(selectedSource())
                        || !offersById.remove(offerId, expected))
                    {
                        return failure("the local offer was revoked before install"); //$NON-NLS-1$
                    }
                }
                boolean installed = installer.install(snapshot.uri(), approved, deadline);
                if (!installed)
                {
                    return failure("p2 refused the local installation"); //$NON-NLS-1$
                }
                ledger.completeLocal(lease, ReleaseOffer.restartPending(expected.source,
                    expected.installed, approved, System.currentTimeMillis()));
                ledger.release(lease);
                return new Result(true, expected.source.toString(), expected.installed.toString(),
                    approved.toString(), null, "installation applied; restart required"); //$NON-NLS-1$
            }
        }
        catch (OperationCanceledException e)
        {
            return failure(deadline.timedOut() ? "the local install timed out" : "the local install was cancelled"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (Exception e)
        {
            return failure("local installation refused: " + safeMessage(e)); //$NON-NLS-1$
        }
        finally
        {
            ledger.release(lease);
        }
    }

    private URI selectedSource()
    {
        String raw = selection.get();
        if (raw == null || raw.trim().isEmpty())
        {
            return null;
        }
        try
        {
            String trimmed = raw.trim();
            Path requested = Paths.get(trimmed);
            if (trimmed.startsWith("\\\\") || trimmed.startsWith("//") //$NON-NLS-1$
                || !requested.isAbsolute() || hasSymbolicLink(requested))
            {
                return null;
            }
            if (!Files.isDirectory(requested, LinkOption.NOFOLLOW_LINKS))
            {
                return null;
            }
            int depth = 0;
            for (Path segment : requested)
            {
                if ("..".equals(segment.toString())) //$NON-NLS-1$
                {
                    if (depth == 0)
                    {
                        return null;
                    }
                    depth--;
                }
                else if (!".".equals(segment.toString())) //$NON-NLS-1$
                {
                    depth++;
                }
            }
            URI normalized = requested.toRealPath(LinkOption.NOFOLLOW_LINKS).toUri().normalize();
            if (!"file".equalsIgnoreCase(normalized.getScheme()) //$NON-NLS-1$
                || (normalized.getAuthority() != null && !normalized.getAuthority().isEmpty()))
            {
                return null;
            }
            return normalized;
        }
        catch (IOException | RuntimeException e)
        {
            return null;
        }
    }

    private static boolean hasSymbolicLink(Path path)
    {
        Path absolute = path.toAbsolutePath().normalize();
        Path current = absolute.getRoot();
        if (current == null)
        {
            return true;
        }
        if (Files.isSymbolicLink(current))
        {
            return true;
        }
        for (Path segment : absolute)
        {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current))
            {
                return true;
            }
        }
        return false;
    }

    /** Clears any outstanding local proposal after an operator preference change. */
    void invalidateSelection()
    {
        selectionChanged();
    }

    private static Result failure(String message)
    {
        return new Result(false, null, null, null, null, message);
    }

    private static String safeMessage(Exception exception)
    {
        String message = exception.getMessage();
        return message == null || message.isBlank() ? exception.getClass().getSimpleName() : message;
    }
}
