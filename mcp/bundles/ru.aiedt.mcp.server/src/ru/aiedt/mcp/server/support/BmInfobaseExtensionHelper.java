/*
 * Licensed under AGPL-3.0-or-later.
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 */
package ru.aiedt.mcp.server.support;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.locks.Lock;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.NullProgressMonitor;

import com._1c.g5.designer.ssh.client.IDesignerSession;
import com._1c.g5.designer.ssh.client.operation.IExtensionProperties;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAccessType;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchronizationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseEqualityState;
import com._1c.g5.v8.dt.platform.services.core.runtimes.environments.IResolvableRuntimeInstallation;
import com._1c.g5.v8.dt.platform.services.core.runtimes.environments.IResolvableRuntimeInstallationManager;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IRuntimeComponentTypes;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.IThickClientLauncher;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.RuntimeExecutionArguments;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.impl.RuntimeExecutionCommandBuilder;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.RuntimeInstallation;
import com._1c.g5.wiring.ServiceAccess;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.e1c.g5.dt.applications.infobases.IInfobaseApplication;

import ru.aiedt.mcp.server.Activator;

/**
 * Lists / uninstalls configuration extensions in a CONNECTED infobase via EDT's
 * thick client ({@code IThickClientLauncher}). Both spawn a 1C:Enterprise
 * DESIGNER batch process (like create_infobase / the .epf build), so they need a
 * resolvable platform runtime with a ThickClient component, a connected infobase
 * reachable with valid stored credentials ({@code set_infobase_credentials}),
 * and the secure storage primed. {@code listConfigurationExtensions} is
 * read-only; {@code deleteConfigurationExtension} mutates the infobase.
 * <p>
 * Resolution chain (from EDT's own ExtensionsViewer): project + infobase ->
 * {@code IResolvableRuntimeInstallationManager.resolveByProjectAndInfobase} ->
 * {@code IResolvableRuntimeInstallation.resolve(ThickClient, appArch)} ->
 * {@code IRuntimeComponentManager.resolveExecutor(...)} -> the launcher +
 * component; arguments built from the stored {@code IInfobaseAccessSettings}.
 * Never throws out; failures land in the result holders.
 */
public final class BmInfobaseExtensionHelper
{

    private BmInfobaseExtensionHelper()
    {
    }

    /** Result of listExtensions. */
    public static final class ListResult
    {
        public boolean ok;
        public String error;
        public String failureKind;
        public String infobaseName;
        public List<String> extensions;
    }

    /** Result of uninstallExtension. */
    public static final class DeleteResult
    {
        public boolean ok;
        public String error;
        public String failureKind;
        public String infobaseName;
        public String extensionName;
    }

    /** Result of exportExtension. */
    public static final class ExportResult
    {
        public boolean ok;
        public String error;
        public String failureKind;
        public String infobaseName;
        public String extensionName;
        public String outputPath;
        public long sizeBytes;
        /** Whether this call's write to {@link #outputPath} was proven by comparing before and after. */
        public boolean exportVerified;
        /** {@link ExportVerification#CREATED} or {@link ExportVerification#OVERWRITTEN} when verified. */
        public String exportDisposition;
        /** Modification time of the file after the write, ISO-8601, or <code>null</code>. */
        public String modifiedAt;
        /** True when the platform call returned but this call's write to {@link #outputPath} was not proven. */
        public boolean outputNotProven;
        /** Why the infobase is still disconnected after the run, when it is; <code>null</code> otherwise. */
        public String reconnectError;
    }

    /** Result of installExtension. */
    public static final class InstallResult
    {
        public boolean ok;
        public String error;
        public String failureKind;
        public String infobaseName;
        public String extensionName;
        public String inputPath;
        /** True only when a requested database update is confirmed by the designer log. */
        public boolean databaseUpdated;
        /**
         * Why a requested database update could not be confirmed, when it could not;
         * <code>null</code> otherwise.
         */
        public String databaseUpdateNote;
        public String designerLog;
    }

    /** Lists the configuration extensions installed in the project's infobase (read-only). */
    public static ListResult listExtensions(String projectName, String applicationId)
    {
        ListResult r = new ListResult();
        ThickClientLaunch.LauncherContext ctx = ThickClientLaunch.resolveLauncher(projectName, applicationId);
        if (ctx.error != null)
        {
            r.error = ctx.error;
            r.failureKind = ctx.failureKind;
            r.infobaseName = ctx.infobaseName;
            return r;
        }
        r.infobaseName = ctx.infobaseName;
        try
        {
            // The in-process lock below keeps this EDT's own callers apart. It says nothing
            // about the EDT next door, and a Designer launched against an infobase another
            // instance is already working on fails with a platform error about a locked
            // configuration - or waits out the timeout. Neither names anybody.
            MonopolyLock.Claim claim =
                MonopolyLock.claim(InfobaseIdentity.of(ctx.infobase), "list_extension"); //$NON-NLS-1$
            if (!claim.granted())
            {
                r.error = claim.refusal();
                r.failureKind = ErrorTags.BUSY.wire();
                return r;
            }
            try
            {
                // Same disconnect/reconnect as install/uninstall: the list
                // thick-client also needs EDT's designer agent off the file
                // infobase, or it blocks on the monopoly (row 55). The success is claimed
                // after the reconnection, so a base left disconnected is answered as the
                // failure it is rather than as a listing that went through.
                underThickClientHandshakeThenClaimSuccess(ctx, () -> {
                    List<String> exts = ctx.launcher.listConfigurationExtensions(ctx.component,
                        ctx.infobase, ctx.args);
                    r.extensions = exts != null ? exts : Collections.emptyList();
                }, () -> r.ok = true);
            }
            finally
            {
                claim.close();
            }
        }
        catch (Throwable e)
        {
            ThickClientLaunch.classifyFailure(e, s -> { r.error = s.error; r.failureKind = s.failureKind; });
        }
        return r;
    }

    /**
     * Uninstalls one configuration extension by name (or ALL when name is
     * null/empty) from the project's infobase. Mutates the infobase.
     */
    public static DeleteResult uninstallExtension(String projectName, String applicationId,
        String extensionName)
    {
        DeleteResult r = new DeleteResult();
        r.extensionName = extensionName;
        ThickClientLaunch.LauncherContext ctx = ThickClientLaunch.resolveLauncher(projectName, applicationId);
        if (ctx.error != null)
        {
            r.error = ctx.error;
            r.failureKind = ctx.failureKind;
            r.infobaseName = ctx.infobaseName;
            return r;
        }
        r.infobaseName = ctx.infobaseName;
        try
        {
            String name = (extensionName != null && !extensionName.isEmpty()) ? extensionName : null;
            // The in-process lock below keeps this EDT's own callers apart. It says nothing
            // about the EDT next door, and a Designer launched against an infobase another
            // instance is already working on fails with a platform error about a locked
            // configuration - or waits out the timeout. Neither names anybody.
            MonopolyLock.Claim claim =
                MonopolyLock.claim(InfobaseIdentity.of(ctx.infobase), "uninstall_extension"); //$NON-NLS-1$
            if (!claim.granted())
            {
                r.error = claim.refusal();
                r.failureKind = ErrorTags.BUSY.wire();
                return r;
            }
            try
            {
                // The removal is claimed only once the base is back: an uninstall that ran but
                // left the infobase disconnected is answered as a failure naming the
                // reconnection, not as a removal that went through.
                underThickClientHandshakeThenClaimSuccess(ctx,
                    () -> ctx.launcher.deleteConfigurationExtension(ctx.component, ctx.infobase,
                        ctx.args, name),
                    () -> r.ok = true);
            }
            finally
            {
                claim.close();
            }
        }
        catch (Throwable e)
        {
            ThickClientLaunch.classifyFailure(e, s -> { r.error = s.error; r.failureKind = s.failureKind; });
        }
        return r;
    }

    /**
     * Converts a binary external data processor or report ({@code .epf} / {@code .erf}) into
     * Designer-XML on disk.
     * <p>
     * This is the step that was missing between "a customer sent one file" and an EDT project:
     * {@code import_configuration_from_xml} already turns Designer-XML into a project, but nothing
     * turned a binary into that XML, so the file had to make a detour through the Designer by hand.
     * </p>
     * <p>
     * The infobase is only a host for the Designer process - the conversion reads the source file
     * and writes the target directory, and does not touch the infobase's own configuration. It is
     * still taken through the same disconnect/reconnect as the other thick-client calls, because
     * the spawned Designer needs the platform lock EDT's agent session holds.
     * </p>
     *
     * @param projectName the project whose runtime and infobase host the Designer
     * @param applicationId the application, or <code>null</code> to take the project's
     * @param sourcePath the {@code .epf} / {@code .erf} to read
     * @param targetPath the directory to write the XML into
     * @return the outcome, with {@code error} set when it did not happen
     */
    public static ExportResult convertExternalToXml(String projectName, String applicationId,
        String sourcePath, String targetPath)
    {
        return convertExternalToXml(projectName, applicationId, sourcePath, targetPath, false);
    }

    /**
     * As {@link #convertExternalToXml(String, String, String, String)}, with every step of the
     * infobase handshake reported on its own.
     * <p>
     * A release that fails is a refusal, and the conversion does not start; a reconnection that
     * fails is named in {@link ExportResult#reconnectError} beside whatever the conversion itself
     * reported, so a caller sees both when both went wrong.
     * </p>
     *
     * @param projectName the project whose runtime and infobase host the Designer
     * @param applicationId the application, or <code>null</code> to take the project's
     * @param sourcePath the {@code .epf} / {@code .erf} to read
     * @param targetPath the directory to write the XML into
     * @return the outcome, with {@code error} set when it did not happen
     */
    public static ExportResult convertExternalToXmlStrictly(String projectName, String applicationId,
        String sourcePath, String targetPath)
    {
        return convertExternalToXml(projectName, applicationId, sourcePath, targetPath, true);
    }

    /** The first step of a Designer run: EDT lets go of the infobase. */
    @FunctionalInterface
    public interface Release
    {
        /**
         * @return <code>true</code> when the infobase was connected and is now released; <code>false</code>
         *         when it was not connected to begin with, so there is nothing to reconnect
         * @throws Exception when the release failed
         */
        boolean release() throws Exception;
    }

    /** The Designer run itself. */
    @FunctionalInterface
    public interface Work
    {
        /**
         * @throws Exception when the run failed
         */
        void run() throws Exception;
    }

    /** The last step: EDT takes the infobase back. */
    @FunctionalInterface
    public interface Reconnect
    {
        /**
         * @throws Exception when the reconnection failed
         */
        void reconnect() throws Exception;
    }

    /**
     * What the three steps reported, each on its own.
     */
    public static final class HandshakeOutcome
    {
        /** Whether the release step disconnected the infobase, so a reconnection was owed. */
        public boolean released;

        public Throwable releaseError;

        public Throwable workError;

        public Throwable reconnectError;

        /** The steps that ran, in order: {@code release}, {@code work}, {@code reconnect}. */
        public final List<String> sequence = new ArrayList<>();
    }

    /**
     * Runs the thick-client conversion under the per-infobase lock, and only that call under it.
     * <p>
     * Measured on a stand: holding {@code getLock(infobase)} across {@code connectInfobase} /
     * {@code disconnectInfobase} deadlocks. EDT's own reconnection takes the connection's monitor
     * first and that lock second; a background project-synchronization worker was mid-reconnect,
     * holding the monitor and waiting for the lock, while this thread held the lock and waited for
     * the monitor inside its own reconnection. EDT's UI holds the lock around the thick-client call
     * alone, and the sync manager takes it itself where its own ordering wants it - so the lock
     * wraps the launcher call and nothing else.
     * </p>
     *
     * @param ctx the resolved launcher context
     * @param xmlDir the directory the XML is written to (first launcher argument)
     * @param binary the {@code .epf} / {@code .erf} to read (second launcher argument)
     * @throws Exception when the Designer run fails
     */
    private static void convertUnderInfobaseLock(ThickClientLaunch.LauncherContext ctx, java.nio.file.Path xmlDir,
        java.nio.file.Path binary)
        throws Exception
    {
        if (ctx.lock != null)
        {
            ctx.lock.lock();
        }
        try
        {
            ctx.launcher.convertBinaryExternalToXml(ctx.component, ctx.infobase, ctx.args, xmlDir, binary);
        }
        finally
        {
            if (ctx.lock != null)
            {
                ctx.lock.unlock();
            }
        }
    }

    /**
     * Runs a thick-client call the way EDT's own interface does: the infobase is released, the
     * call runs under the per-infobase lock, and the infobase is taken back.
     * <p>
     * The ORDER is the whole point, and it is why this is one method rather than an idiom repeated
     * at each call site. EDT takes that same lock inside {@code connectInfobase}, AFTER the
     * connection's monitor. A caller that holds the lock across the reconnection therefore asks for
     * the two in the opposite order to EDT's own background synchronization worker, and the two
     * deadlock - measured with a thread dump, with the worker holding the monitor and waiting for
     * the lock while the call held the lock and waited for the monitor.
     * </p>
     *
     * @param ctx the resolved launcher context
     * @param work the launcher call
     * @throws Exception whatever the call throws, or the reconnection failed after it - the
     *             infobase then stays disconnected, which the answer has to say rather than
     *             report the run as an unconditional success
     */
    static void underThickClientHandshake(ThickClientLaunch.LauncherContext ctx, Work work) throws Exception
    {
        handshakeOrder(ctx.lock, () -> disconnectForThickClient(ctx), work, () -> reconnectInfobase(ctx));
    }

    /**
     * The handshake of {@link #underThickClientHandshake(ThickClientLaunch.LauncherContext, Work)}
     * for a call whose success claim is a step of its own.
     * <p>
     * The launcher call returning is not the end of the exchange: the infobase still has to be taken
     * back, and a reconnection that fails leaves it disconnected in EDT. A run that claims success
     * from inside itself therefore reports the operation as done while the workspace is left in a
     * state the caller is never told about. The claim is made here instead, after the reconnection,
     * so a run whose reconnection failed reaches its caller as a failure that names it.
     * </p>
     *
     * @param ctx the resolved launcher context
     * @param work the launcher call, which fills in everything but the success
     * @param claimSuccess marks the operation as done; run only when nothing threw
     * @throws Exception whatever the call throws, or the reconnection failed after it - the claim
     *             does not run then
     */
    static void underThickClientHandshakeThenClaimSuccess(ThickClientLaunch.LauncherContext ctx,
        Work work, Runnable claimSuccess) throws Exception
    {
        handshakeThenClaimSuccess(ctx.lock, () -> disconnectForThickClient(ctx), work,
            () -> reconnectInfobase(ctx), claimSuccess);
    }

    /**
     * The order itself, with every step handed in, so that a test can watch it without EDT.
     *
     * @param lock the per-infobase lock; <code>null</code> when this runtime has none
     * @param release releases the infobase and says whether it had been connected
     * @param work the launcher call, run under the lock and nothing else
     * @param reconnect takes the infobase back, run only when the release reported a connection
     * @throws Exception whatever the work throws, after the infobase has been taken back; a
     *             reconnection that failed is thrown in its place, with the work's own failure
     *             attached to it as a suppressed exception
     */
    static void handshakeOrder(java.util.concurrent.locks.Lock lock,
        java.util.function.BooleanSupplier release, Work work, Reconnect reconnect) throws Exception
    {
        boolean disconnected = release.getAsBoolean();
        Exception workFailure = null;
        try
        {
            if (lock != null)
            {
                lock.lock();
            }
            try
            {
                work.run();
            }
            catch (Exception failed)
            {
                workFailure = failed;
                throw failed;
            }
            finally
            {
                if (lock != null)
                {
                    lock.unlock();
                }
            }
        }
        finally
        {
            if (disconnected)
            {
                try
                {
                    reconnect.reconnect();
                }
                catch (Exception reconnectFailed)
                {
                    if (workFailure != null)
                    {
                        reconnectFailed.addSuppressed(workFailure);
                    }
                    throw reconnectFailed;
                }
            }
        }
    }

    /**
     * The order of {@link #handshakeOrder} with the claim of success made after it, with every step
     * handed in so that a test can watch it without EDT.
     *
     * @param lock the per-infobase lock; <code>null</code> when this runtime has none
     * @param release releases the infobase and says whether it had been connected
     * @param work the launcher call, run under the lock and nothing else
     * @param reconnect takes the infobase back, run only when the release reported a connection
     * @param claimSuccess marks the operation as done; run only when nothing threw
     * @throws Exception whatever the work throws, after the infobase has been taken back; a
     *             reconnection that failed is thrown in its place, with the work's own failure
     *             attached to it as a suppressed exception. The claim does not run in either case
     */
    static void handshakeThenClaimSuccess(java.util.concurrent.locks.Lock lock,
        java.util.function.BooleanSupplier release, Work work, Reconnect reconnect,
        Runnable claimSuccess) throws Exception
    {
        handshakeOrder(lock, release, work, reconnect);
        claimSuccess.run();
    }

    /**
     * The release/lock/reconnect order of
     * {@link #underThickClientHandshake(ThickClientLaunch.LauncherContext, Work)}, with the launch
     * boundary claimed by the worker under the per-infobase lock and before the work runs.
     * <p>
     * The boundary is the one state a bounded run and its abandonment cross: whichever claims it
     * first owns the launch. Claiming it on the worker side is what makes the abandonment's own
     * answer true - an abandonment that claimed the boundary first then finds the worker did not,
     * so the work was never handed to the platform, while a worker that claimed it first is a
     * launcher call the abandonment has to report as still running.
     * </p>
     * <p>
     * The lock wait is interruptible, unlike {@link #handshakeOrder}: the abandonment interrupts a
     * worker that has not crossed yet, and this one leaves the wait instead of taking the lock when
     * the caller that held it lets go.
     * </p>
     *
     * @param ctx the resolved launcher context; its {@code launchClaim} is this call's boundary
     * @param work the launcher call, run under the lock and only once the boundary is this run's
     * @throws InterruptedException when the boundary was claimed before this worker reached it; the
     *             launcher is not called then
     * @throws Exception whatever the call throws, after the infobase has been taken back; a
     *             reconnection that failed is thrown in its place, with the call's own failure
     *             attached to it as a suppressed exception
     */
    static void underThickClientHandshakeWithLaunchClaim(ThickClientLaunch.LauncherContext ctx,
        Work work) throws Exception
    {
        handshakeOrderWithLaunchClaim(ctx.lock, ctx.launchClaim,
            () -> disconnectForThickClient(ctx), work, () -> reconnectInfobase(ctx));
    }

    /**
     * The order itself, as {@link #handshakeOrder} and with the launch boundary claimed between the
     * lock and the work, with every step handed in so that a test can watch it without EDT.
     *
     * @param lock the per-infobase lock; <code>null</code> when this runtime has none
     * @param launchClaim the launch boundary this call claims before the work runs, or
     *            <code>null</code> for a call that has no boundary
     * @param release releases the infobase and says whether it had been connected
     * @param work the launcher call, run under the lock and after the boundary was claimed
     * @param reconnect takes the infobase back, run only when the release reported a connection
     * @throws InterruptedException when the boundary was already claimed; the lock, when it was
     *             taken, is given back and the work does not run
     * @throws Exception whatever the work throws, after the infobase has been taken back; a
     *             reconnection that failed is thrown in its place, with the work's own failure
     *             attached to it as a suppressed exception
     */
    static void handshakeOrderWithLaunchClaim(java.util.concurrent.locks.Lock lock,
        LaunchBoundary launchClaim,
        java.util.function.BooleanSupplier release, Work work, Reconnect reconnect) throws Exception
    {
        boolean disconnected = release.getAsBoolean();
        Exception workFailure = null;
        try
        {
            if (lock != null)
            {
                lock.lockInterruptibly();
            }
            if (launchClaim != null && !launchClaim.claimLaunch())
            {
                if (lock != null)
                {
                    lock.unlock();
                }
                throw new InterruptedException("the launch was abandoned before the launcher call " //$NON-NLS-1$
                    + "started");
            }
            try
            {
                work.run();
            }
            catch (Exception failed)
            {
                workFailure = failed;
                throw failed;
            }
            finally
            {
                if (lock != null)
                {
                    lock.unlock();
                }
            }
        }
        finally
        {
            if (disconnected)
            {
                try
                {
                    reconnect.reconnect();
                }
                catch (Exception reconnectFailed)
                {
                    if (workFailure != null)
                    {
                        reconnectFailed.addSuppressed(workFailure);
                    }
                    throw reconnectFailed;
                }
            }
        }
    }

    /**
     * Runs a Designer step under the handshake, without letting any step hide another.
     * <p>
     * The release goes first; when it throws, nothing else runs. When it released, the reconnection
     * runs whatever the work did, and its failure is reported beside the work's rather than in
     * place of it. When the infobase was not connected, nothing is reconnected.
     * </p>
     *
     * @param release the release step
     * @param work the Designer run
     * @param reconnect the reconnection step
     * @return what each step reported
     */
    public static HandshakeOutcome runUnderHandshake(Release release, Work work, Reconnect reconnect)
    {
        HandshakeOutcome outcome = new HandshakeOutcome();
        outcome.sequence.add("release"); //$NON-NLS-1$
        try
        {
            outcome.released = release.release();
        }
        catch (Throwable failed)
        {
            rethrowIfFatal(failed);
            outcome.releaseError = failed;
            return outcome;
        }
        // Throwable, not Exception: an AssertionError out of the Designer run would otherwise
        // skip the reconnection and hide behind whatever it threw. A fatal error - the VM giving
        // out, the thread being killed - is still rethrown, after the reconnection was attempted.
        try
        {
            outcome.sequence.add("work"); //$NON-NLS-1$
            work.run();
        }
        catch (Throwable failed)
        {
            outcome.workError = failed;
        }
        finally
        {
            if (outcome.released)
            {
                outcome.sequence.add("reconnect"); //$NON-NLS-1$
                try
                {
                    reconnect.reconnect();
                }
                catch (Throwable failed)
                {
                    outcome.reconnectError = failed;
                }
            }
        }
        rethrowIfFatal(outcome.workError);
        rethrowIfFatal(outcome.reconnectError);
        return outcome;
    }

    /**
     * Lets a fatal error through: one the process cannot go on after, which no answer may absorb.
     *
     * @param failure what was caught; <code>null</code> is nothing
     */
    private static void rethrowIfFatal(Throwable failure)
    {
        if (failure instanceof VirtualMachineError)
        {
            throw (VirtualMachineError)failure;
        }
        if (failure instanceof ThreadDeath)
        {
            throw (ThreadDeath)failure;
        }
    }

    private static ExportResult convertExternalToXml(String projectName, String applicationId,
        String sourcePath, String targetPath, boolean strictly)
    {
        ExportResult r = new ExportResult();
        r.outputPath = targetPath;

        java.nio.file.Path source;
        java.nio.file.Path target;
        try
        {
            source = java.nio.file.Paths.get(sourcePath);
            target = java.nio.file.Paths.get(targetPath);
        }
        catch (java.nio.file.InvalidPathException e)
        {
            r.error = "sourcePath or targetPath is not a valid file path: " //$NON-NLS-1$
                + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e));
            r.failureKind = ErrorTags.INVALID_INPUT_PATH.wire();
            return r;
        }
        // A relative path resolves against whatever directory the EDT process happens to be
        // running in, which no caller can rely on and no answer names - so it is refused
        // rather than silently read from or written to an unpredictable place.
        if (!source.isAbsolute() || !target.isAbsolute())
        {
            r.error = "sourcePath and targetPath must be absolute paths: source=" + source //$NON-NLS-1$
                + ", target=" + target //$NON-NLS-1$
                + ". A relative path would resolve against the EDT process's working " //$NON-NLS-1$
                + "directory, which is not where the caller meant."; //$NON-NLS-1$
            r.failureKind = ErrorTags.INVALID_INPUT_PATH.wire();
            return r;
        }
        if (!java.nio.file.Files.isRegularFile(source))
        {
            // Checked before the Designer runs: a missing file otherwise comes back as a runtime
            // failure, which reads as "the platform is broken" rather than "check the path". The tag
            // says input, not output - a caller that repairs the target directory over and over
            // would never find the real problem.
            r.error = "The source file does not exist: " + source; //$NON-NLS-1$
            r.failureKind = ErrorTags.INPUT_MISSING.wire();
            return r;
        }

        ThickClientLaunch.LauncherContext ctx = ThickClientLaunch.resolveLauncher(projectName, applicationId);
        if (ctx.error != null)
        {
            r.error = ctx.error;
            r.failureKind = ctx.failureKind;
            r.infobaseName = ctx.infobaseName;
            return r;
        }
        r.infobaseName = ctx.infobaseName;

        // "Empty before, not empty after" only proves this conversion wrote the
        // output if nobody else can write into the directory in between. Two calls
        // naming the same targetPath would otherwise both find it empty, run one
        // after the other, and the second would accept the first one's files as its
        // own. The infobase lock does not help - the two calls may be aimed at
        // different infobases - so the destination itself is what gets locked, and
        // it stays locked across the check, the conversion and the verification.
        java.util.concurrent.locks.ReentrantLock targetLock = lockForTarget(target);
        targetLock.lock();
        try
        {
        // The destination has to start out empty, and for two reasons. It is what
        // makes "something is here afterwards" mean "this conversion wrote it" -
        // otherwise a silent no-op is indistinguishable from success as long as an
        // earlier attempt left files behind. And a directory holding the output of
        // two different binaries is not a valid import source anyway.
        if (!isEmptyDirectory(target))
        {
            r.error = "The target directory is not empty: " + target //$NON-NLS-1$
                + ". Point targetPath at a new or empty directory - mixing this output with " //$NON-NLS-1$
                + "what is already there would make the result impossible to import and " //$NON-NLS-1$
                + "impossible to tell apart from a conversion that wrote nothing."; //$NON-NLS-1$
            r.failureKind = ErrorTags.OUTPUT_DIRECTORY_ERROR.wire();
            return r;
        }

        try
        {
            java.nio.file.Files.createDirectories(target);
        }
        catch (java.io.IOException | RuntimeException e)
        {
            r.error = "Cannot create the target directory " + target + ": " //$NON-NLS-1$ //$NON-NLS-2$
                + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e));
            r.failureKind = ErrorTags.OUTPUT_DIRECTORY_ERROR.wire();
            return r;
        }

        try
        {
            // The in-process lock below keeps this EDT's own callers apart. It says nothing
            // about the EDT next door, and a Designer launched against an infobase another
            // instance is already working on fails with a platform error about a locked
            // configuration - or waits out the timeout. Neither names anybody.
            MonopolyLock.Claim claim =
                MonopolyLock.claim(InfobaseIdentity.of(ctx.infobase), "unpack_external_binary"); //$NON-NLS-1$
            if (!claim.granted())
            {
                r.error = claim.refusal();
                r.failureKind = ErrorTags.BUSY.wire();
                return r;
            }
            try
            {
                if (strictly)
                {
                    // Measured: the launcher takes the XML directory first and the binary second,
                    // the order of /DumpExternalDataProcessorOrReportToFiles.
                    HandshakeOutcome handshake = runUnderHandshake(
                        () -> releaseForThickClient(ctx),
                        () -> convertUnderInfobaseLock(ctx, target, source),
                        () -> takeInfobaseBack(ctx));
                    if (handshake.reconnectError != null)
                    {
                        r.reconnectError = "EDT could not reconnect the infobase " + ctx.infobaseName //$NON-NLS-1$
                            + " after the Designer run; it shows as disconnected in EDT - reconnect it " //$NON-NLS-1$
                            + "by hand: " + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(handshake.reconnectError)); //$NON-NLS-1$
                    }
                    if (handshake.releaseError != null)
                    {
                        r.error = "EDT could not release the infobase " + ctx.infobaseName //$NON-NLS-1$
                            + " for the Designer, so the conversion did not start: " //$NON-NLS-1$
                            + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(handshake.releaseError));
                        r.failureKind = ErrorTags.INFOBASE_NOT_RELEASED.wire();
                        return r;
                    }
                    if (handshake.workError != null)
                    {
                        ThickClientLaunch.classifyFailure(handshake.workError,
                            s -> { r.error = s.error; r.failureKind = s.failureKind; });
                        return r;
                    }
                }
                else
                {
                    underThickClientHandshake(ctx, () -> convertUnderInfobaseLock(ctx, target, source));
                }
            }
            finally
            {
                claim.close();
            }
            // A conversion that returns without writing anything is a failure that
            // announces itself nowhere else: the Designer is a separate process, and
            // a silent no-op here is indistinguishable from success until the caller
            // hands the empty directory to the import and gets a project with nothing
            // in it. The destination was empty on the way in, so anything found now
            // is this conversion's own output.
            if (isEmptyDirectory(target))
            {
                r.error = "The conversion reported no error but wrote nothing to " + targetPath //$NON-NLS-1$
                    + ". The file may not be an external data processor or report, or the " //$NON-NLS-1$
                    + "Designer may have exited before writing. Check that sourcePath is an " //$NON-NLS-1$
                    + ".epf or .erf built by a platform version this installation has."; //$NON-NLS-1$
                // Same classification the export paths use for "returned, but the
                // output is not there", so a caller branches on one tag either way.
                r.failureKind = ErrorTags.OUTPUT_MISSING.wire();
                return r;
            }
            r.ok = true;
        }
        catch (Throwable e)
        {
            ThickClientLaunch.classifyFailure(e, s -> { r.error = s.error; r.failureKind = s.failureKind; });
        }
        return r;
        }
        finally
        {
            targetLock.unlock();
        }
    }

    /** One lock per conversion destination, so two calls cannot share a directory. */
    private static final java.util.concurrent.ConcurrentHashMap<String,
        java.util.concurrent.locks.ReentrantLock> TARGET_LOCKS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Returns the lock guarding a conversion destination. The key has to identify
     * the directory rather than the spelling of its path: on Windows and macOS the
     * same folder can be written two ways that differ only in case, and either
     * side can be reached through a symbolic link. Two keys for one directory
     * would hand out two locks and leave the race the lock exists to prevent.
     * <p>
     * So the real path is resolved when it exists, and the key is lowercased.
     * Lowercasing can merge two genuinely distinct directories on a case-sensitive
     * filesystem; that costs a little serialization and nothing else, whereas
     * missing a collision costs correctness.
     *
     * @param target the destination directory
     * @return the lock to hold for the whole check-convert-verify sequence
     */
    private static java.util.concurrent.locks.ReentrantLock lockForTarget(java.nio.file.Path target)
    {
        String key;
        try
        {
            key = target.toRealPath().toString();
        }
        catch (java.io.IOException | RuntimeException notThereYet)
        {
            // A destination that does not exist yet has no real path - the
            // normalized absolute one is the best identity available.
            try
            {
                key = target.toAbsolutePath().normalize().toString();
            }
            catch (RuntimeException e)
            {
                key = target.toString();
            }
        }
        return TARGET_LOCKS.computeIfAbsent(key.toLowerCase(java.util.Locale.ROOT),
            k -> new java.util.concurrent.locks.ReentrantLock());
    }

    /**
     * Tells whether a directory holds nothing, treating an unreadable or absent
     * one as empty - both mean the conversion produced no usable output.
     *
     * @param dir the directory to inspect
     * @return true when it contains no entries
     */
    static boolean isEmptyDirectory(java.nio.file.Path dir)
    {
        if (dir == null || !java.nio.file.Files.isDirectory(dir))
        {
            return true;
        }
        try (java.util.stream.Stream<java.nio.file.Path> entries = java.nio.file.Files.list(dir))
        {
            return !entries.findAny().isPresent();
        }
        catch (java.io.IOException e)
        {
            return true;
        }
    }

    /**
     * Exports a named configuration extension from the project's infobase to a
     * {@code .cfe} file on disk (read-only on the infobase - writes only the
     * output file).
     * <p>
     * The dump lands in a temporary sibling file first and is moved over
     * {@code outputPath} only after it proves to be the product of this run, so a
     * file an earlier run left at {@code outputPath} can no longer be reported as
     * this export's result.
     * </p>
     */
    public static ExportResult exportExtension(String projectName, String applicationId,
        String extensionName, String outputPath)
    {
        return exportCfToFile(projectName, applicationId, extensionName, outputPath,
            true, false, false, "export_extension"); //$NON-NLS-1$
    }

    /**
     * The guarded variant of {@link #exportConfigurationCf} behind config_io's
     * {@code export_database_configuration}: refuses an occupied {@code outputPath}
     * unless {@code overwrite}, and refuses to dump while the infobase does not hold
     * the project's current configuration unless {@code allowOutOfSync}.
     *
     * @param projectName the EDT project that owns the infobase
     * @param applicationId the infobase application id (nullable -> the project default)
     * @param outputPath absolute path of the {@code .cf} file to write
     * @param overwrite allow replacing an existing file at {@code outputPath}
     * @param allowOutOfSync allow dumping while the project and the infobase disagree
     * @return the export result (check {@link ExportResult#ok})
     */
    public static ExportResult exportDatabaseConfiguration(String projectName,
        String applicationId, String outputPath, boolean overwrite, boolean allowOutOfSync)
    {
        return exportCfToFile(projectName, applicationId, null, outputPath,
            overwrite, true, allowOutOfSync, "export_database_configuration"); //$NON-NLS-1$
    }

    /**
     * The guarded variant of {@link #exportExtension} behind config_io's
     * {@code export_database_extension}: refuses an occupied {@code outputPath} unless
     * {@code overwrite}, and refuses to dump while the infobase does not hold the
     * project's current configuration unless {@code allowOutOfSync}.
     *
     * @param projectName the EDT project that owns the infobase
     * @param applicationId the infobase application id (nullable -> the project default)
     * @param extensionName the exact extension name to export
     * @param outputPath absolute path of the {@code .cfe} file to write
     * @param overwrite allow replacing an existing file at {@code outputPath}
     * @param allowOutOfSync allow dumping while the project and the infobase disagree
     * @return the export result (check {@link ExportResult#ok})
     */
    public static ExportResult exportDatabaseExtension(String projectName, String applicationId,
        String extensionName, String outputPath, boolean overwrite, boolean allowOutOfSync)
    {
        return exportCfToFile(projectName, applicationId, extensionName, outputPath,
            overwrite, true, allowOutOfSync, "export_database_extension"); //$NON-NLS-1$
    }

    /**
     * The shared .cf/.cfe dump: resolve the launcher, guard the destination, dump to a
     * temporary sibling file, verify the product, move it into place.
     * <p>
     * Success is provable only because of the temp file: it exists solely because this
     * run created it, so a non-empty fresh temp file IS this run's product, and the
     * destination is touched by the move alone - a failed run leaves whatever sat at
     * {@code outputPath} byte-for-byte intact. Judging the destination directly, the way
     * the predecessor of this method did, let a previous run's file pass as the result.
     * </p>
     *
     * @param projectName the EDT project that owns the infobase
     * @param applicationId the infobase application id (nullable -> the project default)
     * @param extensionName the extension to dump, or <code>null</code> for the MAIN configuration
     * @param outputPath absolute path of the file to write
     * @param overwrite allow replacing an existing file at {@code outputPath}
     * @param checkEquality refuse while the infobase may not hold the project's configuration
     * @param allowOutOfSync the caller's opt-out of that refusal
     * @param operation the name the infobase monopoly claim is taken under
     * @return the export result (check {@link ExportResult#ok})
     */
    private static ExportResult exportCfToFile(String projectName, String applicationId,
        String extensionName, String outputPath, boolean overwrite, boolean checkEquality,
        boolean allowOutOfSync, String operation)
    {
        ExportResult r = new ExportResult();
        r.extensionName = extensionName;
        r.outputPath = outputPath;

        // Resolve the output path client-side, before the launcher and everything behind it
        // is touched, so a bad path is reported as such instead of being misclassified as an
        // infobase/runtime failure by classifyThickClientFailure.
        java.nio.file.Path dest;
        try
        {
            dest = java.nio.file.Paths.get(outputPath);
        }
        catch (java.nio.file.InvalidPathException e)
        {
            r.error = "outputPath is not a valid file path: " + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e)); //$NON-NLS-1$
            r.failureKind = ErrorTags.INVALID_OUTPUT_PATH.wire();
            return r;
        }
        // A relative path resolves against whatever directory the EDT process happens to be
        // running in, which no caller can rely on and no answer names - so it is refused
        // rather than written to an unpredictable place.
        if (!dest.isAbsolute())
        {
            r.error = "outputPath must be an absolute path: " + dest //$NON-NLS-1$
                + ". A relative path would resolve against the EDT process's working " //$NON-NLS-1$
                + "directory, which is not where the caller meant."; //$NON-NLS-1$
            r.failureKind = ErrorTags.INVALID_OUTPUT_PATH.wire();
            return r;
        }
        // What stood at the destination before this call: the only honest baseline for proving
        // that the call, rather than an earlier one, produced the file found there afterwards.
        ExportVerification.Before before = ExportVerification.captureFile(dest);
        if (!before.isReadable())
        {
            // Without a baseline there is nothing this call's write could be proven against. The
            // refusal comes before the launcher is resolved and before the platform is called, so
            // an unreadable state starts neither a write nor a long export.
            r.error = "The export was not started: " + before.getReadError(); //$NON-NLS-1$
            r.failureKind = ErrorTags.INVALID_OUTPUT_PATH.wire();
            return r;
        }

        ThickClientLaunch.LauncherContext ctx = ThickClientLaunch.resolveLauncher(projectName, applicationId);
        if (ctx.error != null)
        {
            r.error = ctx.error;
            r.failureKind = ctx.failureKind;
            r.infobaseName = ctx.infobaseName;
            return r;
        }
        r.infobaseName = ctx.infobaseName;

        java.nio.file.Path parent = dest.getParent();
        if (parent != null)
        {
            try
            {
                java.nio.file.Files.createDirectories(parent);
            }
            catch (java.io.IOException | RuntimeException e)
            {
                r.error = "Cannot create the output directory " + parent + ": " //$NON-NLS-1$ //$NON-NLS-2$
                    + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e));
                r.failureKind = ErrorTags.OUTPUT_DIRECTORY_ERROR.wire();
                return r;
            }
        }

        // The guarded operations refuse an occupied destination before anything runs:
        // they exist so a file already sitting there is neither silently replaced nor
        // silently reported as this run's result.
        String occupied = occupiedOutputRefusal(dest, overwrite);
        if (occupied != null)
        {
            r.error = occupied;
            r.failureKind = ErrorTags.ALREADY_EXISTS.wire();
            return r;
        }

        // A dump reads the INFOBASE. When the project carries changes the infobase does
        // not hold, the file would silently miss them, so the guarded operations refuse
        // rather than write a plausible-looking stale dump.
        if (checkEquality && !allowOutOfSync)
        {
            String outOfSync = outOfSyncRefusal(readEqualityState(ctx));
            if (outOfSync != null)
            {
                r.error = outOfSync;
                r.failureKind = ErrorTags.OUT_OF_SYNC.wire();
                return r;
            }
        }

        java.time.Instant startedAt = java.time.Instant.now();
        java.nio.file.Path temp;
        try
        {
            temp = java.nio.file.Files.createTempFile(parent, ".aiedt-export-", ".part"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (java.io.IOException | RuntimeException e)
        {
            r.error = "Cannot create the temporary export file in " + parent + ": " //$NON-NLS-1$ //$NON-NLS-2$
                + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e));
            r.failureKind = ErrorTags.WRITE_FAILED.wire();
            return r;
        }

        try
        {
            // The in-process lock below keeps this EDT's own callers apart. It says nothing
            // about the EDT next door, and a Designer launched against an infobase another
            // instance is already working on fails with a platform error about a locked
            // configuration - or waits out the timeout. Neither names anybody.
            MonopolyLock.Claim claim = MonopolyLock.claim(InfobaseIdentity.of(ctx.infobase),
                operation);
            if (!claim.granted())
            {
                r.error = claim.refusal();
                r.failureKind = ErrorTags.BUSY.wire();
                return r;
            }
            try
            {
                // Mirror installExtension: temporarily disconnect EDT's persistent
                // designer (/AgentMode) session so the spawned thick-client can take
                // the platform config lock. Without this, on a FILE infobase held by
                // EDT's agent the export thick-client blocks on the monopoly and the
                // call hangs until the MCP timeout (row 55). ctx.lock alone does not
                // release that platform lock (live-verified).
                underThickClientHandshake(ctx, () -> {
                    // null extension name = the MAIN configuration (not an extension).
                    ctx.launcher.exportCfFromInfobase(ctx.component, ctx.infobase, ctx.args,
                        extensionName, temp);
                });
            }
            finally
            {
                claim.close();
            }
        }
        catch (Throwable e)
        {
            ThickClientLaunch.classifyFailure(e, s -> { r.error = s.error; r.failureKind = s.failureKind; });
            deleteQuietly(temp);
            return r;
        }

        String problem = freshExportProblem(temp, startedAt);
        if (problem != null)
        {
            r.error = "The export reported success but its output did not materialize at " //$NON-NLS-1$
                + dest + ": " + problem + "."; //$NON-NLS-1$ //$NON-NLS-2$
            r.failureKind = ErrorTags.OUTPUT_MISSING.wire();
            deleteQuietly(temp);
            return r;
        }
        String moveError = moveExportIntoPlace(temp, dest, overwrite);
        if (moveError != null)
        {
            r.error = moveError;
            r.failureKind = !overwrite && java.nio.file.Files.exists(dest)
                ? ErrorTags.ALREADY_EXISTS.wire() : ErrorTags.WRITE_FAILED.wire();
            deleteQuietly(temp);
            return r;
        }
        ExportVerification.Result verified = ExportVerification.verifyFile(dest, before);
        r.sizeBytes = verified.sizeBytes;
        r.modifiedAt = verified.modifiedAt;
        r.exportDisposition = verified.disposition;
        if (!verified.verified)
        {
            r.ok = false;
            r.outputNotProven = true;
            r.exportVerified = false;
            r.error = "The export reported success, but this call's write could not be confirmed at "
                + dest + ": " + verified.reason + "."; //$NON-NLS-1$ //$NON-NLS-2$
            r.failureKind = ErrorTags.OUTPUT_MISSING.wire();
            return r;
        }
        r.ok = true;
        r.exportVerified = true;
        return r;
    }

    /**
     * The refusal a guarded export gives for an occupied destination.
     * <p>
     * Package-visible so the guard is testable without an infobase: it is the branch that
     * keeps a previous file from silently standing in for this run's result - and the
     * branch that leaves that file byte-for-byte intact.
     * </p>
     *
     * @param dest the destination path
     * @param overwrite whether the caller allowed replacing an existing file
     * @return the refusal text, or <code>null</code> when the destination may be written
     */
    static String occupiedOutputRefusal(java.nio.file.Path dest, boolean overwrite)
    {
        if (overwrite || dest == null || !java.nio.file.Files.exists(dest))
        {
            return null;
        }
        return "A file already exists at " + dest //$NON-NLS-1$
            + " and overwrite was not allowed - it was left untouched. Pass overwrite=true " //$NON-NLS-1$
            + "to replace it, or choose another outputPath."; //$NON-NLS-1$
    }

    /**
     * The refusal a guarded export gives when the infobase may not hold what the project
     * holds.
     *
     * @param state the project/infobase equality state; <code>null</code> when unreadable
     * @return the refusal text, or <code>null</code> when the dump reflects the project
     */
    static String outOfSyncRefusal(InfobaseEqualityState state)
    {
        if (state == InfobaseEqualityState.EQUAL)
        {
            return null;
        }
        if (state == null)
        {
            return "The project/infobase synchronization state could not be read, so nothing " //$NON-NLS-1$
                + "vouches for the dump being current. Connect the infobase in EDT and retry, " //$NON-NLS-1$
                + "or pass allowOutOfSync=true to export without the check."; //$NON-NLS-1$
        }
        if (state == InfobaseEqualityState.LOADING)
        {
            return "The infobase is being updated right now (equality state LOADING). Wait " //$NON-NLS-1$
                + "for the synchronization to finish and retry, or pass allowOutOfSync=true " //$NON-NLS-1$
                + "to export anyway."; //$NON-NLS-1$
        }
        return "The infobase does not hold the project's current configuration (equality " //$NON-NLS-1$
            + "state " + state + "): the dump would silently miss changes not yet applied. " //$NON-NLS-1$ //$NON-NLS-2$
            + "Run update_database first, or pass allowOutOfSync=true to export what the " //$NON-NLS-1$
            + "infobase holds now."; //$NON-NLS-1$
    }

    /**
     * Reads the project/infobase equality state for a guarded export.
     *
     * @param ctx the resolved launcher context
     * @return the equality state, or <code>null</code> when it cannot be obtained (no project in
     *         the context, no synchronization manager on this runtime, or the read failed) - the
     *         caller refuses on <code>null</code>, because a guard that could not run cleared
     *         nothing
     */
    private static InfobaseEqualityState readEqualityState(ThickClientLaunch.LauncherContext ctx)
    {
        if (ctx.project == null)
        {
            return null;
        }
        try
        {
            // ServiceAccess.get answers with the service or throws, so a runtime without the
            // manager lands in the catch below.
            return ServiceAccess.get(IInfobaseSynchronizationManager.class)
                .getEqualityState(ctx.project, ctx.infobase);
        }
        catch (Throwable e)
        {
            Activator.logWarning("getEqualityState failed; treating the synchronization state " //$NON-NLS-1$
                + "as unreadable: " + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e))); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * How much earlier than the start of a run the modification time of its product may be.
     */
    static final java.time.Duration FILE_TIME_SLACK = java.time.Duration.ofSeconds(2);

    /**
     * Tells what is wrong with a file an export run claims to have written.
     * <p>
     * Three judgements, in order: the file must exist, it must be non-empty (the platform
     * creates an empty file before writing into one), and it must not predate the run -
     * the check that keeps a previous run's leftover from passing as this one's product.
     * The file system stamps a modification time coarser than the clock the start is read
     * from (a coarse kernel clock on Linux, two seconds on FAT), so a file written right after
     * the start can carry a time slightly before it: the comparison allows
     * {@link #FILE_TIME_SLACK}.
     * Package-visible: the .cf/.cfe export and the .epf/.erf dump both judge their product
     * through it, and a test can exercise it without an infobase.
     * </p>
     *
     * @param file the file the run was pointed at
     * @param notBefore the moment the run started
     * @return the problem, or <code>null</code> when the file is this run's non-empty product
     */
    static String freshExportProblem(java.nio.file.Path file, java.time.Instant notBefore)
    {
        if (file == null || !java.nio.file.Files.isRegularFile(file))
        {
            return "no file was written"; //$NON-NLS-1$
        }
        try
        {
            if (java.nio.file.Files.size(file) == 0L)
            {
                return "the written file is empty"; //$NON-NLS-1$
            }
            if (notBefore != null)
            {
                java.nio.file.attribute.FileTime modified =
                    java.nio.file.Files.getLastModifiedTime(file);
                if (modified.toInstant().isBefore(notBefore.minus(FILE_TIME_SLACK)))
                {
                    return "the written file predates this run (last modified " + modified //$NON-NLS-1$
                        + ", the run started " + notBefore //$NON-NLS-1$
                        + ") - it is what a previous run left"; //$NON-NLS-1$
                }
            }
        }
        catch (java.io.IOException | RuntimeException e)
        {
            return "the written file could not be verified: " + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e)); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Moves a verified export file over its destination.
     *
     * @param temp the verified temporary file
     * @param dest the destination path
     * @param overwrite whether an existing destination may be replaced
     * @return the failure text, or <code>null</code> when the file is in place
     */
    static String moveExportIntoPlace(java.nio.file.Path temp, java.nio.file.Path dest,
        boolean overwrite)
    {
        try
        {
            if (overwrite)
            {
                java.nio.file.Files.move(temp, dest,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            else
            {
                java.nio.file.Files.move(temp, dest);
            }
            return null;
        }
        catch (java.nio.file.FileAlreadyExistsException race)
        {
            // The destination appeared between the occupied guard and this move; the
            // guarded caller refuses rather than replaces it.
            return "A file appeared at " + dest //$NON-NLS-1$
                + " while the export ran - it was left untouched; pass overwrite=true to " //$NON-NLS-1$
                + "replace it."; //$NON-NLS-1$
        }
        catch (java.io.IOException | RuntimeException e)
        {
            return "The export succeeded but the file could not be moved into place at " //$NON-NLS-1$
                + dest + ": " + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e)); //$NON-NLS-1$
        }
    }

    /**
     * Exports the project's infobase MAIN configuration to a {@code .cf} file on disk
     * (read-only on the infobase - writes only the output file). Dumps the infobase's
     * current configuration via the 1C thick client (DESIGNER) - the same path EDT's GUI
     * "Выгрузить файл конфигурации" takes, so a resolvable platform runtime with a
     * ThickClient component and a connected infobase are required.
     * <p>
     * The {@code .cf} holds the INFOBASE's configuration, not the EDT project's directly:
     * run {@code update_database} first to capture the project's latest changes. Run
     * {@code validate_for_export} first to catch export-breakers (e.g. a {@code <help>}
     * page declared in an {@code .mdo} without its {@code Help/<lang>.html} file) that
     * crash the DESIGNER dump.
     * </p>
     * <p>
     * The dump lands in a temporary sibling file first and is moved over
     * {@code outputPath} only after it proves to be the product of this run, so a
     * file an earlier run left at {@code outputPath} can no longer be reported as
     * this export's result.
     * </p>
     *
     * @param projectName the EDT project that owns the infobase
     * @param applicationId the infobase application id (nullable -> the project default)
     * @param outputPath absolute path of the {@code .cf} file to write
     * @return the export result (check {@link ExportResult#ok})
     */
    public static ExportResult exportConfigurationCf(String projectName, String applicationId,
        String outputPath)
    {
        return exportCfToFile(projectName, applicationId, null, outputPath,
            true, false, false, "export_configuration_to_cf"); //$NON-NLS-1$
    }

    /**
     * Installs a {@code .cfe} file into the project's infobase AS a configuration
     * extension (mutates the infobase), optionally applying it to the database.
     * <p>
     * There is no first-class {@code IThickClientLauncher} verb for this:
     * {@code importCfToInfobase} omits {@code -Extension} and would load the file
     * as the MAIN configuration. So the DESIGNER command
     * ({@code importCfToInfobase(file).forExtension(name)} [+ update DB]) is built
     * and run through the same protected {@code executeRuntimeProcessCommand} that
     * every list / uninstall / export call goes through - it appends the infobase
     * access (stored credentials) and captures the designer log.
     */
    public static InstallResult installExtension(String projectName, String applicationId,
        String extensionName, String inputPath, boolean updateDatabase)
    {
        InstallResult r = new InstallResult();
        r.extensionName = extensionName;
        r.inputPath = inputPath;

        if (inputPath == null || inputPath.trim().isEmpty())
        {
            r.error = "inputPath is required (a .cfe path, an http(s):// URL, or a " //$NON-NLS-1$
                + "github:owner/repo source)."; //$NON-NLS-1$
            r.failureKind = ErrorTags.INVALID_INPUT_PATH.wire();
            return r;
        }

        // Resolve the .cfe source: a local path OR an http(s):// URL (downloaded to a
        // temp file, deleted after install). Resolved client-side first so a bad / missing
        // file (or failed download) is reported clearly, not misclassified as a
        // thick-client / infobase failure. downloadedTemp != null marks a URL download the
        // install block deletes in its finally.
        java.nio.file.Path downloadedTemp = null;
        java.nio.file.Path src;
        String scheme = inputPath == null ? "" //$NON-NLS-1$
            : inputPath.trim().toLowerCase(java.util.Locale.ROOT);

        // GitHub-repo source: "github:owner/repo" / "gh:owner/repo" (optionally
        // "#assetNamePrefix") resolves the LATEST release's matching .cfe asset to a
        // direct download URL, then takes the http path below. Lets a caller install the
        // newest engine release without knowing its tag or asset URL.
        String[] repoSource = GitHubReleaseResolver.parseRepoSource(inputPath);
        if (repoSource != null)
        {
            String resolvedUrl;
            try
            {
                GitHubReleaseResolver.Asset asset =
                    GitHubReleaseResolver.resolveLatestCfe(repoSource[0], repoSource[1]);
                if (asset == null)
                {
                    r.error = "No .cfe asset" //$NON-NLS-1$
                        + (repoSource[1] != null ? " with prefix '" + repoSource[1] + "'" //$NON-NLS-1$ //$NON-NLS-2$
                            : "") //$NON-NLS-1$
                        + " found in the latest release of " + repoSource[0] //$NON-NLS-1$
                        + ". Add '#assetNamePrefix' to disambiguate when a release ships several .cfe."; //$NON-NLS-1$
                    r.failureKind = ErrorTags.GITHUB_ASSET_NOT_FOUND.wire();
                    return r;
                }
                resolvedUrl = asset.url;
                r.inputPath = resolvedUrl;
            }
            catch (Exception ghEx)
            {
                r.error = "Failed to resolve the latest release of " + repoSource[0] //$NON-NLS-1$
                    + " from GitHub: " + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(ghEx)); //$NON-NLS-1$
                r.failureKind = ErrorTags.GITHUB_RESOLVE_FAILED.wire();
                return r;
            }
            java.nio.file.Path tmp = null;
            try
            {
                tmp = java.nio.file.Files.createTempFile("installExt-", ".cfe"); //$NON-NLS-1$ //$NON-NLS-2$
                downloadUrlToFile(resolvedUrl, tmp);
                downloadedTemp = tmp;
                src = tmp;
            }
            catch (Exception dlEx)
            {
                // createTempFile may have succeeded before the download threw - clean up
                // the empty/partial temp file so repeated failures do not litter temp.
                deleteQuietly(tmp);
                r.error = "Failed to download extension from " + resolvedUrl + ": " //$NON-NLS-1$ //$NON-NLS-2$
                    + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(dlEx));
                r.failureKind = ErrorTags.INPUT_DOWNLOAD_FAILED.wire();
                return r;
            }
        }
        else if (scheme.startsWith("http://") || scheme.startsWith("https://")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            try
            {
                java.nio.file.Path tmp = java.nio.file.Files.createTempFile("installExt-", ".cfe"); //$NON-NLS-1$ //$NON-NLS-2$
                downloadUrlToFile(inputPath, tmp);
                downloadedTemp = tmp;
                src = tmp;
            }
            catch (Exception dlEx)
            {
                r.error = "Failed to download extension from " + inputPath + ": " //$NON-NLS-1$ //$NON-NLS-2$
                    + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(dlEx));
                r.failureKind = ErrorTags.INPUT_DOWNLOAD_FAILED.wire();
                return r;
            }
        }
        else
        {
            try
            {
                src = java.nio.file.Paths.get(inputPath);
            }
            catch (java.nio.file.InvalidPathException e)
            {
                r.error = "inputPath is not a valid file path: " + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e)); //$NON-NLS-1$
                r.failureKind = ErrorTags.INVALID_INPUT_PATH.wire();
                return r;
            }
            java.io.File cfe = src.toFile();
            if (!cfe.isFile())
            {
                r.error = "The extension file was not found: " + inputPath //$NON-NLS-1$
                    + ". Pass the path to an existing .cfe file or an http(s):// URL."; //$NON-NLS-1$
                r.failureKind = ErrorTags.INPUT_MISSING.wire();
                return r;
            }
        }

        ThickClientLaunch.LauncherContext ctx = ThickClientLaunch.resolveLauncher(projectName, applicationId);
        if (ctx.error != null)
        {
            // A downloaded temp file (URL/GitHub source) has no install try/finally yet -
            // clean it up here so a launcher/credentials failure does not orphan it.
            deleteQuietly(downloadedTemp);
            r.error = ctx.error;
            r.failureKind = ctx.failureKind;
            r.infobaseName = ctx.infobaseName;
            return r;
        }
        r.infobaseName = ctx.infobaseName;

        try
        {
            java.lang.reflect.Method splitM =
                findMethodUp(ctx.launcher.getClass(), "splitInfobaseConnection"); //$NON-NLS-1$
            java.lang.reflect.Method execM = findMethodUp(ctx.launcher.getClass(),
                "executeRuntimeProcessCommand", RuntimeExecutionCommandBuilder.class, //$NON-NLS-1$
                RuntimeInstallation.class, InfobaseReference.class, RuntimeExecutionArguments.class);
            if (splitM == null || execM == null)
            {
                String missing = execM == null && splitM == null
                    ? "executeRuntimeProcessCommand / splitInfobaseConnection" //$NON-NLS-1$
                    : execM == null ? "executeRuntimeProcessCommand" : "splitInfobaseConnection"; //$NON-NLS-1$ //$NON-NLS-2$
                r.error = "This EDT runtime does not expose the thick-client execution " //$NON-NLS-1$
                    + "internals required to install an extension (" + missing + ")."; //$NON-NLS-1$ //$NON-NLS-2$
                r.failureKind = ErrorTags.INSTALL_API_NOT_FOUND.wire();
                return r;
            }
            boolean split = (Boolean)splitM.invoke(ctx.launcher);
            RuntimeExecutionCommandBuilder command = new RuntimeExecutionCommandBuilder(
                ctx.component.getFile(), RuntimeExecutionCommandBuilder.ThickClientMode.DESIGNER);
            command.forInfobase(ctx.infobase, split).importCfToInfobase(src.toString())
                .forExtension(extensionName);
            if (updateDatabase)
            {
                command.updateDatabaseConfiguration();
            }
            // The in-process lock below keeps this EDT's own callers apart. It says nothing
            // about the EDT next door, and a Designer launched against an infobase another
            // instance is already working on fails with a platform error about a locked
            // configuration - or waits out the timeout. Neither names anybody.
            MonopolyLock.Claim claim =
                MonopolyLock.claim(InfobaseIdentity.of(ctx.infobase), "install_extension"); //$NON-NLS-1$
            if (!claim.granted())
            {
                r.error = claim.refusal();
                r.failureKind = ErrorTags.BUSY.wire();
                return r;
            }
            try
            {
                underThickClientHandshake(ctx, () -> {
                    Object out = execM.invoke(ctx.launcher, command,
                        ctx.component.getInstallation(), ctx.infobase, ctx.args);
                    // Defense in depth: strip the infobase password out of the designer log
                    // before it is ever returned, even though the /Out transcript is not the
                    // channel that carries the /P argv token.
                    r.designerLog = trimLog(redactSecret(out == null ? null : (String)out,
                        ctx.args.getPassword()));
                });
            }
            finally
            {
                claim.close();
            }
        }
        catch (java.lang.reflect.InvocationTargetException e)
        {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            ThickClientLaunch.classifyFailure(cause, s -> { r.error = s.error; r.failureKind = s.failureKind; });
            return r;
        }
        catch (Throwable e)
        {
            ThickClientLaunch.classifyFailure(e, s -> { r.error = s.error; r.failureKind = s.failureKind; });
            return r;
        }
        finally
        {
            if (downloadedTemp != null)
            {
                try
                {
                    java.nio.file.Files.deleteIfExists(downloadedTemp);
                }
                catch (Exception ignored)
                {
                    // best-effort cleanup of the downloaded temp .cfe
                }
            }
        }

        r.ok = true;
        if (updateDatabase)
        {
            // databaseUpdated must say the update happened, not that it was asked for:
            // the designer log is the only witness the run leaves, so it is read for
            // what it vouches for, and an unreadable or silent log is answered honestly
            // rather than claimed as success.
            DatabaseUpdateOutcome outcome = databaseUpdateOutcome(r.designerLog);
            if (outcome == DatabaseUpdateOutcome.FAILED)
            {
                r.ok = false;
                r.failureKind = ErrorTags.DATABASE_UPDATE_FAILED.wire();
                r.error = "The extension was loaded, but the database update reported errors " //$NON-NLS-1$
                    + "in the designer log - the extension was NOT applied to the database. " //$NON-NLS-1$
                    + "Fix the cause named in the log and retry."; //$NON-NLS-1$
            }
            else if (outcome == DatabaseUpdateOutcome.CONFIRMED)
            {
                r.databaseUpdated = true;
            }
            else
            {
                r.databaseUpdateNote = "The designer log carries no line that confirms the " //$NON-NLS-1$
                    + "database update, so databaseUpdated stays false rather than being " //$NON-NLS-1$
                    + "claimed: verify the extension in the Configurator (or apply it there) " //$NON-NLS-1$
                    + "before relying on it."; //$NON-NLS-1$
            }
        }
        return r;
    }

    /** What the designer log of an install run vouches for about a requested database update. */
    enum DatabaseUpdateOutcome
    {
        /** A success line about the database update is present and no failure line is. */
        CONFIRMED,
        /** The log says nothing either way (or there is no log). */
        UNVERIFIED,
        /** A failure line is present. */
        FAILED
    }

    /**
     * Reads the designer log of an install run for what it says about the database update
     * the run was asked to perform.
     * <p>
     * The platform speaks the language the IDE runs in, so both English and Russian
     * wordings are matched; a failure line anywhere wins over every success line, and a
     * summary that counts zero errors ("errors: 0" / its Russian twin) is not a failure
     * report. An explicit "not completed" wording counts as a failure even though it
     * carries the word "completed". Only a success line that is about the update of the
     * database - naming the database, the update and a successful completion together -
     * confirms the update: the same run loads the extension first, and its
     * "Загрузка конфигурации успешно завершена" vouches for the load alone. Measured: a
     * load and update run of an unchanged extension leaves that load line as the whole
     * log. Package-visible: the matching turns on prose and is exactly the kind that
     * stops working without anyone noticing, so a test reads it directly.
     * </p>
     *
     * @param designerLog the captured designer log; may be <code>null</code>
     * @return what the log vouches for, never <code>null</code>
     */
    static DatabaseUpdateOutcome databaseUpdateOutcome(String designerLog)
    {
        if (designerLog == null || designerLog.trim().isEmpty())
        {
            return DatabaseUpdateOutcome.UNVERIFIED;
        }
        boolean failed = false;
        boolean confirmed = false;
        for (String raw : designerLog.split("\n")) //$NON-NLS-1$
        {
            String line = raw.trim().toLowerCase(Locale.ROOT);
            if (line.isEmpty())
            {
                continue;
            }
            boolean zeroCount = line.contains("errors: 0") || line.contains("error: 0") //$NON-NLS-1$ //$NON-NLS-2$
                || line.contains("ошибок: 0"); //$NON-NLS-1$
            if (!zeroCount && (line.contains("error") || line.contains("failed") //$NON-NLS-1$ //$NON-NLS-2$
                || line.contains("failure") || line.contains("exception") //$NON-NLS-1$ //$NON-NLS-2$
                || line.contains("not completed") // the "did not finish" wording //$NON-NLS-1$
                || line.contains("не завершено") // its Russian twin //$NON-NLS-1$
                || line.contains("ошибк") // the Russian error word, any case ending //$NON-NLS-1$
                || line.contains("не удалось"))) // the Russian "could not" wording //$NON-NLS-1$
            {
                failed = true;
            }
            boolean success = line.contains("successfully") || line.contains("completed") //$NON-NLS-1$ //$NON-NLS-2$
                || line.contains("успешно") // the Russian "successfully" wording //$NON-NLS-1$
                || line.contains("завершено"); // the Russian "completed" wording //$NON-NLS-1$
            boolean namesTheDatabase = line.contains("database") //$NON-NLS-1$
                || line.contains("базы данных") // the Russian "of the database" wording //$NON-NLS-1$
                || line.contains("информационной базы"); // the Russian "of the infobase" wording //$NON-NLS-1$
            boolean aboutTheUpdate = line.contains("update") //$NON-NLS-1$
                || line.contains("обновлени"); // the Russian "update" word, any ending //$NON-NLS-1$
            if (success && namesTheDatabase && aboutTheUpdate)
            {
                confirmed = true;
            }
        }
        if (failed)
        {
            return DatabaseUpdateOutcome.FAILED;
        }
        return confirmed ? DatabaseUpdateOutcome.CONFIRMED : DatabaseUpdateOutcome.UNVERIFIED;
    }

    /** What one read of an extension's properties says about the two safety flags. */
    public static final class ExtensionFlags
    {
        /** Whether the named extension was in the list the read returned at all. */
        public boolean found;

        /**
         * The extension's name as the infobase spells it; {@code null} while the extension was not
         * found. The list is matched without regard to case, the write is not: the designer answers
         * a name in another case with "extension '' not found", so a write names the extension by
         * this spelling.
         */
        public String name;

        /** The safe-mode flag as last read; {@code null} while the extension was not found. */
        public Boolean safeMode;

        /**
         * The unsafe-action-protection flag as last read; {@code null} while the extension was
         * not found.
         */
        public Boolean unsafeActionProtection;
    }

    /** Result of lowering an extension's safety flags through the designer agent session. */
    public static final class ExtensionFlagsResult
    {
        public boolean ok;
        public String error;
        public String failureKind;
        public String infobaseName;
        public String extensionName;
        /** True when a write ran - the first read found at least one flag still on. */
        public boolean wrote;
        /**
         * The flags as the last successful read saw them: before the write when the write or the
         * control read failed, after it otherwise. {@code null} when no read ever answered.
         */
        public ExtensionFlags flags;
    }

    /**
     * Reads the two safety flags of one extension out of the list the designer agent returns.
     * <p>
     * Pure on purpose: the name matching (trimmed, case-insensitive - the same reading the
     * install probe gives an extension name) is exactly the part a test can hold to without an
     * infobase, so it lives here rather than inline in the session-bound code.
     * </p>
     *
     * @param properties the list of all extensions' properties; may be {@code null}
     * @param extensionName the extension to pick from the list
     * @return the flags, {@link ExtensionFlags#found} false when the list has no such extension
     */
    public static ExtensionFlags flagsOf(List<IExtensionProperties> properties, String extensionName)
    {
        ExtensionFlags flags = new ExtensionFlags();
        if (properties == null || extensionName == null)
        {
            return flags;
        }
        String sought = extensionName.trim();
        for (IExtensionProperties property : properties)
        {
            if (property == null || property.getName() == null)
            {
                continue;
            }
            if (sought.equalsIgnoreCase(property.getName().trim()))
            {
                flags.found = true;
                flags.name = property.getName().trim();
                flags.safeMode = Boolean.valueOf(property.isSafeMode());
                flags.unsafeActionProtection = Boolean.valueOf(property.isUnsafeActionProtected());
                return flags;
            }
        }
        return flags;
    }

    /**
     * One safety flag as the answer words it.
     *
     * @param flag the flag as last read; may be {@code null}
     * @return {@code on}, {@code off} or {@code unknown}
     */
    public static String flagWord(Boolean flag)
    {
        return flag == null ? "unknown" //$NON-NLS-1$
            : flag.booleanValue() ? "on" : "off"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Reads both safety flags of one extension through a live designer session and, when at least
     * one is on, lowers both in a single property-write call, then reads them back.
     * <p>
     * Package-visible and bound to the session interface only, so a stub session can prove the
     * order - read, one write carrying both flags, control read - and every refusal wording
     * without an infobase. The YAxUnit documentation requires both flags off for the engine to
     * run its tests, which is why a read-back that still finds one on is answered as an error
     * naming the actual value of each flag, with no second write attempted: whether the first
     * one landed is exactly what the control read just said, and retrying it blind writes again
     * over a state nobody has looked at.
     * </p>
     *
     * @param session the designer session to read and write through
     * @param extensionName the extension whose flags are lowered
     * @return the outcome; {@link ExtensionFlagsResult#error} is set unless both flags ended up off
     */
    static ExtensionFlagsResult ensureUnsafeFlags(IDesignerSession session, String extensionName)
    {
        ExtensionFlagsResult r = new ExtensionFlagsResult();
        r.extensionName = extensionName;
        ExtensionFlags first = readFlagsThrough(session, extensionName, r);
        if (first == null)
        {
            return r; // the read itself failed; r.error is set
        }
        r.flags = first;
        if (!first.found)
        {
            r.error = "The extension '" + extensionName + "' is not among the infobase's " //$NON-NLS-1$ //$NON-NLS-2$
                + "extensions, so its safe mode and unsafe action protection could not be read."; //$NON-NLS-1$
            r.failureKind = ErrorTags.NOT_FOUND.wire();
            return r;
        }
        if (!first.safeMode.booleanValue() && !first.unsafeActionProtection.booleanValue())
        {
            r.ok = true; // both already off - nothing to write
            return r;
        }
        try
        {
            // One property-write call carrying both flags: two calls would leave the extension
            // half-configured between them, and the designer applies the pair atomically.
            session.extensions().properties().set().extension(first.name)
                .safeMode(false).unsafeActionProtection(false).exec();
            r.wrote = true;
        }
        catch (RuntimeException e)
        {
            // DesignerClientException - what exec() declares - is a RuntimeException, so the one
            // catch reads both the protocol's refusal and anything the plumbing throws.
            r.error = "Lowering the safe mode and the unsafe action protection of '" //$NON-NLS-1$
                + extensionName + "' failed: " //$NON-NLS-1$
                + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e));
            r.failureKind = ErrorTags.WRITE_FAILED.wire();
            return r;
        }
        ExtensionFlags back = readFlagsThrough(session, extensionName, r);
        if (back == null)
        {
            // The write answered success but nothing confirms it; say that rather than claim it.
            r.error = "The flags of '" + extensionName + "' were written but the control read " //$NON-NLS-1$ //$NON-NLS-2$
                + "failed, so whether they landed is unknown. Lower them in the Configurator " //$NON-NLS-1$
                + "by hand and retry."; //$NON-NLS-1$
            r.failureKind = ErrorTags.READBACK_FAILED.wire();
            return r;
        }
        r.flags = back;
        if (back.found && !back.safeMode.booleanValue() && !back.unsafeActionProtection.booleanValue())
        {
            r.ok = true;
            return r;
        }
        r.error = "The flags of '" + extensionName + "' are not confirmed: safe mode " //$NON-NLS-1$ //$NON-NLS-2$
            + flagWord(back.safeMode) + ", unsafe action protection " //$NON-NLS-1$
            + flagWord(back.unsafeActionProtection) + ". A run with them on executes no tests, " //$NON-NLS-1$
            + "so nothing was launched; lower both in the Configurator by hand and retry."; //$NON-NLS-1$
        r.failureKind = ErrorTags.READBACK_FAILED.wire();
        return r;
    }

    /**
     * Reads every extension's properties through the session and picks the named one out.
     *
     * @param session the designer session to read through
     * @param extensionName the extension to pick
     * @param r the result the failure text is written into
     * @return the flags, or {@code null} when the read itself failed ({@code r.error} set)
     */
    private static ExtensionFlags readFlagsThrough(IDesignerSession session, String extensionName,
        ExtensionFlagsResult r)
    {
        List<IExtensionProperties> listed;
        try
        {
            listed = session.extensions().properties().get().allExtensions().exec();
        }
        catch (RuntimeException e)
        {
            // DesignerClientException - what exec() declares - is a RuntimeException, so the one
            // catch reads the protocol's refusal and anything the plumbing throws alike.
            r.error = "Reading the extension properties of the infobase failed: " //$NON-NLS-1$
                + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e));
            r.failureKind = ErrorTags.THICK_CLIENT_FAILED.wire();
            return null;
        }
        return flagsOf(listed, extensionName);
    }

    /**
     * Lowers the safe mode and the unsafe action protection of an installed extension through
     * EDT's own designer agent session - the persistent {@code /AgentMode} designer EDT keeps for
     * a connected infobase.
     * <p>
     * This is the step the batch install cannot do: the DESIGNER command set has no switch for
     * either flag, so an installed extension carries the platform defaults (both on) until
     * someone turns them off by hand. The agent session speaks the other protocol, the one EDT's
     * own extension viewer reads through, and its {@code config extensions properties set}
     * command writes both flags in one call. The step is NOT run under the thick-client
     * handshake - the handshake tears the agent session down to let a batch designer take the
     * platform lock, while this step needs the agent alive. Call it after the batch install has
     * finished and the infobase is reconnected.
     * </p>
     * <p>
     * Idempotent: the flags are read first and written only when at least one differs, so an
     * extension that already has both off is answered without a write. After a write the flags
     * are read again, and a read-back that disagrees is an error carrying the actual values
     * rather than a success.
     * </p>
     *
     * @param projectName the EDT project that owns the infobase
     * @param applicationId the infobase application id (nullable -> the project default)
     * @param extensionName the extension whose flags are lowered
     * @return the outcome (check {@link ExtensionFlagsResult#ok})
     */
    public static ExtensionFlagsResult ensureExtensionUnsafeFlags(String projectName,
        String applicationId, String extensionName)
    {
        ExtensionFlagsResult r = new ExtensionFlagsResult();
        r.extensionName = extensionName;
        ThickClientLaunch.LauncherContext ctx = ThickClientLaunch.resolveLauncher(projectName, applicationId);
        if (ctx.error != null)
        {
            r.error = ctx.error;
            r.failureKind = ctx.failureKind;
            r.infobaseName = ctx.infobaseName;
            return r;
        }
        r.infobaseName = ctx.infobaseName;

        // Same in-process lock as the batch calls: it keeps this EDT's own callers apart, so a
        // flags write cannot land in the middle of an install or an update of the same infobase.
        MonopolyLock.Claim claim =
            MonopolyLock.claim(InfobaseIdentity.of(ctx.infobase), "set_extension_flags"); //$NON-NLS-1$
        if (!claim.granted())
        {
            r.error = claim.refusal();
            r.failureKind = ErrorTags.BUSY.wire();
            return r;
        }
        try
        {
            IDesignerSession session = designerSessionOf(ctx, r);
            if (session == null)
            {
                return r; // r.error says why the agent is unavailable
            }
            ExtensionFlagsResult done = ensureUnsafeFlags(session, extensionName);
            done.infobaseName = ctx.infobaseName;
            return done;
        }
        finally
        {
            claim.close();
        }
    }

    /**
     * The designer agent session EDT keeps for the infobase, or an explanation of why there is
     * none to have.
     * <p>
     * The session pool is an internal class of the platform-services bundle, reached the same way
     * the batch install reaches {@code executeRuntimeProcessCommand}: by name, up the launcher's
     * class hierarchy, so this bundle needs no compile dependency on the internal package. The
     * pool answers with the live connection when EDT has one and raises the agent when it does
     * not; the flag operations themselves go through the exported {@link IDesignerSession}, so
     * only the plumbing is reflective.
     * </p>
     *
     * @param ctx the resolved launcher context
     * @param r the result the failure text is written into
     * @return the session, or {@code null} with {@code r.error} set
     */
    private static IDesignerSession designerSessionOf(ThickClientLaunch.LauncherContext ctx,
        ExtensionFlagsResult r)
    {
        Object pool = findFieldUp(ctx.launcher, "designerSessionPool"); //$NON-NLS-1$
        if (pool == null)
        {
            r.error = "This EDT runtime exposes no designer session pool on its thick-client " //$NON-NLS-1$
                + "launcher, so the extension flags cannot be read or written through the " //$NON-NLS-1$
                + "designer agent. Lower them in the Configurator by hand."; //$NON-NLS-1$
            r.failureKind = ErrorTags.INSTALL_API_NOT_FOUND.wire();
            return null;
        }
        java.lang.reflect.Method get = findMethodUp(pool.getClass(), "get", //$NON-NLS-1$
            RuntimeInstallation.class, InfobaseReference.class, RuntimeExecutionArguments.class);
        java.lang.reflect.Method acquire = findMethodUp(pool.getClass(), "acquire", //$NON-NLS-1$
            RuntimeInstallation.class, InfobaseReference.class, RuntimeExecutionArguments.class);
        if (get == null || acquire == null)
        {
            r.error = "This EDT runtime does not expose the designer session internals required " //$NON-NLS-1$
                + "to change extension flags."; //$NON-NLS-1$
            r.failureKind = ErrorTags.INSTALL_API_NOT_FOUND.wire();
            return null;
        }
        Object connection = null;
        try
        {
            Object maybe = get.invoke(pool, ctx.component.getInstallation(), ctx.infobase, ctx.args);
            if (maybe instanceof Optional<?> present && present.isPresent())
            {
                connection = present.get();
            }
            if (connection == null)
            {
                // No live session yet: acquire raises the agent, which the platform below 8.3.14
                // cannot offer - that refusal names itself and reaches the caller as-is.
                connection = acquire.invoke(pool, ctx.component.getInstallation(), ctx.infobase, ctx.args);
            }
            java.lang.reflect.Method getSession = findMethodUp(connection.getClass(), "getSession"); //$NON-NLS-1$
            if (getSession == null)
            {
                r.error = "This EDT runtime's designer connection carries no session."; //$NON-NLS-1$
                r.failureKind = ErrorTags.INSTALL_API_NOT_FOUND.wire();
                return null;
            }
            Object session = getSession.invoke(connection);
            if (!(session instanceof IDesignerSession typed))
            {
                r.error = "The designer session this EDT runtime hands out is not the session " //$NON-NLS-1$
                    + "interface the flag operations are written against."; //$NON-NLS-1$
                r.failureKind = ErrorTags.INSTALL_API_NOT_FOUND.wire();
                return null;
            }
            return typed;
        }
        catch (java.lang.reflect.InvocationTargetException e)
        {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            r.error = "The designer agent session could not be established: " //$NON-NLS-1$
                + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(cause))
                + ". Lower the extension flags in the Configurator by hand."; //$NON-NLS-1$
            r.failureKind = ErrorTags.THICK_CLIENT_FAILED.wire();
            return null;
        }
        catch (RuntimeException | IllegalAccessException e)
        {
            r.error = "The designer session pool refused the call: " //$NON-NLS-1$
                + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e));
            r.failureKind = ErrorTags.INSTALL_API_NOT_FOUND.wire();
            return null;
        }
    }

    /**
     * Finds a (possibly private / inherited) field by walking up the class hierarchy of the
     * object that holds it.
     *
     * @param holder the object whose class hierarchy is walked
     * @param name the field name
     * @return the field's value, or {@code null} when no class of the hierarchy declares it
     */
    private static Object findFieldUp(Object holder, String name)
    {
        if (holder == null)
        {
            return null;
        }
        for (Class<?> k = holder.getClass(); k != null; k = k.getSuperclass())
        {
            try
            {
                java.lang.reflect.Field field = k.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(holder);
            }
            catch (NoSuchFieldException ignore)
            {
                // not declared here; walk up to the superclass
            }
            catch (IllegalAccessException | RuntimeException e)
            {
                // Present but unreachable - reported, not swallowed: the caller must not read
                // "this EDT offers no pool" over a pool it merely refused to hand out.
                Activator.logWarning("reading the field '" + name + "' failed: " //$NON-NLS-1$ //$NON-NLS-2$
                    + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e)));
                return null;
            }
        }
        return null;
    }

    /**
     * Downloads {@code url} into {@code dest} via the JDK HTTP client (no external deps), following
     * redirects. Throws on transport failure or an HTTP 4xx/5xx status.
     */
    private static void downloadUrlToFile(String url, java.nio.file.Path dest) throws Exception
    {
        java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
            .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
            .connectTimeout(java.time.Duration.ofSeconds(20))
            .build();
        java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder()
            .uri(java.net.URI.create(url))
            .timeout(java.time.Duration.ofSeconds(120))
            .GET()
            .build();
        java.net.http.HttpResponse<java.nio.file.Path> response =
            client.send(request, java.net.http.HttpResponse.BodyHandlers.ofFile(dest));
        if (response.statusCode() >= 400)
        {
            try
            {
                java.nio.file.Files.deleteIfExists(dest);
            }
            catch (Exception ignored)
            {
                // partial body written to temp; best-effort delete
            }
            throw new RuntimeException("HTTP " + response.statusCode() + " for " + url); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Best-effort delete of a path (a temporary export or dump file, a downloaded temp
     * file); swallows errors. Package-visible: every export path in this package cleans
     * its temporary product up through it.
     */
    static void deleteQuietly(java.nio.file.Path path)
    {
        if (path == null)
        {
            return;
        }
        try
        {
            java.nio.file.Files.deleteIfExists(path);
        }
        catch (Exception ignored)
        {
            // best-effort cleanup
        }
    }

    /** Finds a (possibly protected / inherited) method by walking up the class hierarchy. */
    private static java.lang.reflect.Method findMethodUp(Class<?> start, String name,
        Class<?>... params)
    {
        for (Class<?> k = start; k != null; k = k.getSuperclass())
        {
            try
            {
                java.lang.reflect.Method m = k.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            }
            catch (NoSuchMethodException ignore)
            {
                // not declared here; walk up to the superclass
            }
        }
        return null;
    }

    private static String trimLog(String s)
    {
        if (s == null)
        {
            return null;
        }
        String t = s.trim();
        if (t.isEmpty())
        {
            return null;
        }
        final int max = 4000;
        return t.length() > max ? t.substring(0, max) + " ...[truncated]" : t; //$NON-NLS-1$
    }

    /** Removes the literal password value from a string before it is returned/logged. */
    private static String redactSecret(String s, String secret)
    {
        if (s == null || secret == null || secret.isEmpty())
        {
            return s;
        }
        return s.replace(secret, "***"); //$NON-NLS-1$
    }

    // --- shared resolution ---

    /**
     * Temporarily disconnects EDT's agent session for the infobase so a spawned
     * thick-client can take the platform config lock that EDT otherwise holds
     * continuously via its persistent {@code /AgentMode} designer session.
     * {@code IInfobaseManager.getLock} does NOT release that platform lock (live-verified); only
     * tearing the agent session down does.
     * <p>
     * Returns {@code true} when the infobase WAS connected before this call - the caller then MUST
     * call {@link #reconnectInfobase} to restore that connection. Returns {@code false} when it was
     * already disconnected (a deliberate user state for a read-only export/list), so the caller must
     * NOT reconnect - reconnecting an infobase the user had torn down would silently alter connection
     * state for a nominally read-only operation. {@code disconnectInfobase} on an already-disconnected
     * infobase is a successful no-op, so it cannot tell the two apart on its own.
     * </p>
     * <p>
     * A context carrying no project names no connection to ask about, so the synchronization
     * service is not requested for it: {@code ServiceAccess.get} answers with a service or throws,
     * and on a runtime where the platform services are not registered yet it throws, which would
     * end a call that had nothing to release in the first place.
     * </p>
     */
    private static boolean disconnectForThickClient(ThickClientLaunch.LauncherContext ctx)
    {
        if (ctx.project == null)
        {
            return false;
        }
        IInfobaseSynchronizationManager mgr = ServiceAccess.get(IInfobaseSynchronizationManager.class);
        boolean wasConnected = mgr.isConnected(ctx.project, ctx.infobase);
        try
        {
            mgr.disconnectInfobase(ctx.project, ctx.infobase, false, true, new NullProgressMonitor());
            return wasConnected;
        }
        catch (Throwable e)
        {
            Activator.logWarning("disconnectInfobase failed; running thick-client without it: " //$NON-NLS-1$
                + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e)));
            return false;
        }
    }

    /**
     * The release step that says when it failed. Same first half as {@link #disconnectForThickClient},
     * without the second half that goes on regardless. Package-visible: the dump-info rebuild runs
     * its Designer step under the same strict handshake as the strict conversion.
     *
     * @param ctx the resolved launcher context
     * @return <code>true</code> when the infobase was connected and is now released
     * @throws Exception when the release failed
     */
    static boolean releaseForThickClient(ThickClientLaunch.LauncherContext ctx) throws Exception
    {
        IInfobaseSynchronizationManager mgr = ServiceAccess.get(IInfobaseSynchronizationManager.class);
        if (ctx.project == null)
        {
            throw new IllegalStateException("the launcher context carries no project"); //$NON-NLS-1$
        }
        boolean wasConnected = mgr.isConnected(ctx.project, ctx.infobase);
        try
        {
            mgr.disconnectInfobase(ctx.project, ctx.infobase, false, true, new NullProgressMonitor());
        }
        catch (Throwable failed)
        {
            rethrowIfFatal(failed);
            if (wasConnected)
            {
                // The release may have gone through before it threw; put the infobase back rather
                // than leave it in a state nobody reported. When that fails too, both are in the
                // message: a suppressed exception is not shown by the text the caller gets.
                try
                {
                    mgr.connectInfobase(ctx.project, ctx.infobase, new NullProgressMonitor());
                }
                catch (Throwable alsoFailed)
                {
                    rethrowIfFatal(alsoFailed);
                    throw new IllegalStateException(ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(failed))
                        + "; the infobase could not be reconnected either and stays disconnected - " //$NON-NLS-1$
                        + "reconnect it by hand: " + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(alsoFailed)), failed); //$NON-NLS-1$
                }
            }
            if (failed instanceof Exception)
            {
                throw (Exception)failed;
            }
            if (failed instanceof Error)
            {
                throw (Error)failed;
            }
            throw new IllegalStateException(failed);
        }
        return wasConnected;
    }

    /**
     * The reconnection step that says when it failed. Package-visible for the dump-info rebuild's
     * strict handshake.
     *
     * @param ctx the resolved launcher context
     * @throws Exception when the reconnection failed
     */
    static void takeInfobaseBack(ThickClientLaunch.LauncherContext ctx) throws Exception
    {
        IInfobaseSynchronizationManager mgr = ServiceAccess.get(IInfobaseSynchronizationManager.class);
        mgr.connectInfobase(ctx.project, ctx.infobase, new NullProgressMonitor());
    }

    /**
     * Asks the platform for the dump-info file alone: the {@code -configDumpInfoOnly} dump, which
     * writes one {@code ConfigDumpInfo.xml} instead of the whole configuration tree.
     * <p>
     * There is no first-class launcher verb for it - the format is a builder call and the flag is
     * not - so the DESIGNER command
     * ({@code exportXmlFromInfobase(dir).withFormat(HIERARCHICAL)} plus {@code -configDumpInfoOnly})
     * is built and run through the same protected {@code executeRuntimeProcessCommand} the extension
     * install uses, which appends the infobase access and captures the designer log.
     * {@code additionalParameters} places its tokens after the export verb and its {@code -format}
     * value and before the access settings, which is where a command line carries them
     * (bytecode-verified on the EDT 2026.1 target).
     * </p>
     * <p>
     * Runs inside the caller's handshake: the caller has released the infobase and holds the claim.
     * This method takes the per-infobase lock around the Designer call alone, through
     * {@link #invokeUnderRebuildLock}, and does not reconnect.
     * </p>
     *
     * @param ctx the resolved launcher context
     * @param tempDir the directory the dump-info file is written into
     * @throws Exception when EDT does not expose the execution internals, or the Designer failed
     */
    static void runDesignerDumpInfoOnly(ThickClientLaunch.LauncherContext ctx, java.nio.file.Path tempDir)
        throws Exception
    {
        java.lang.reflect.Method splitM =
            findMethodUp(ctx.launcher.getClass(), "splitInfobaseConnection"); //$NON-NLS-1$
        java.lang.reflect.Method execM = findMethodUp(ctx.launcher.getClass(),
            "executeRuntimeProcessCommand", RuntimeExecutionCommandBuilder.class, //$NON-NLS-1$
            RuntimeInstallation.class, InfobaseReference.class, RuntimeExecutionArguments.class);
        if (execM == null)
        {
            throw new IllegalStateException("This EDT runtime does not expose the thick-client " //$NON-NLS-1$
                + "execution internals required to dump the configuration (" //$NON-NLS-1$
                + (splitM == null ? "executeRuntimeProcessCommand / splitInfobaseConnection" //$NON-NLS-1$
                    : "executeRuntimeProcessCommand") + ")."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        boolean split = splitM != null
            && (Boolean)invokeUnderInfobaseLock(null, splitM, ctx.launcher);
        RuntimeExecutionCommandBuilder command = new RuntimeExecutionCommandBuilder(
            ctx.component.getFile(), RuntimeExecutionCommandBuilder.ThickClientMode.DESIGNER);
        command.forInfobase(ctx.infobase, split).exportXmlFromInfobase(tempDir)
            .withFormat(com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ConfigurationFilesFormat.HIERARCHICAL)
            .additionalParameters("-configDumpInfoOnly"); //$NON-NLS-1$
        // The same per-infobase lock the strict conversion holds around its launcher call.
        // Without it this EDT's own thick-client callers run the Designer side by side.
        invokeUnderRebuildLock(ctx, execM, ctx.launcher, command,
            ctx.component.getInstallation(), ctx.infobase, ctx.args);
    }

    /**
     * Asks the platform for the objects a list file names: the partial
     * {@code DumpConfigToFiles} with {@code -listFile}, which writes only those objects into the
     * target directory in the hierarchical format.
     * <p>
     * There is no first-class launcher verb for the pair, so the DESIGNER command
     * ({@code exportXmlFromInfobase(dir).withFormat(HIERARCHICAL)} plus the list file) is built
     * and run through the same protected {@code executeRuntimeProcessCommand} the dump-info-only
     * run uses. The list file reaches the command line through the builder's own
     * {@code fileList(Path)} verb - bytecode-verified on the EDT 2026.1 target: the verb appends
     * {@code -listFile} and the absolutized path as two separate command tokens, which is exactly
     * the form {@code additionalParameters} would have to split a quoted string to produce.
     * </p>
     * <p>
     * Runs inside the caller's handshake: the caller has released the infobase and holds the claim,
     * and this method neither takes the lock nor reconnects.
     * </p>
     *
     * @param ctx the resolved launcher context
     * @param targetDir the directory the objects are written into
     * @param listFile the UTF-8-with-BOM list file of Russian full names
     * @return the Designer's log, or {@code null} when it left none
     * @throws Exception when EDT does not expose the execution internals, or the Designer failed
     */
    static String runDesignerExportList(
        ThickClientLaunch.LauncherContext ctx, java.nio.file.Path targetDir,
        java.nio.file.Path listFile) throws Exception
    {
        java.lang.reflect.Method splitM =
            findMethodUp(ctx.launcher.getClass(), "splitInfobaseConnection"); //$NON-NLS-1$
        java.lang.reflect.Method execM = findMethodUp(ctx.launcher.getClass(),
            "executeRuntimeProcessCommand", RuntimeExecutionCommandBuilder.class, //$NON-NLS-1$
            RuntimeInstallation.class, InfobaseReference.class, RuntimeExecutionArguments.class);
        if (execM == null)
        {
            throw new IllegalStateException("This EDT runtime does not expose the thick-client " //$NON-NLS-1$
                + "execution internals required to export the objects (" //$NON-NLS-1$
                + (splitM == null ? "executeRuntimeProcessCommand / splitInfobaseConnection" //$NON-NLS-1$
                    : "executeRuntimeProcessCommand") + ")."); //$NON-NLS-1$
        }
        boolean split = splitM != null
            && (Boolean)invokeUnderInfobaseLock(null, splitM, ctx.launcher);
        RuntimeExecutionCommandBuilder command = new RuntimeExecutionCommandBuilder(
            ctx.component.getFile(), RuntimeExecutionCommandBuilder.ThickClientMode.DESIGNER);
        command.forInfobase(ctx.infobase, split).exportXmlFromInfobase(targetDir)
            .withFormat(com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ConfigurationFilesFormat.HIERARCHICAL)
            .fileList(listFile);
        // The same per-infobase lock and launch boundary the dump-info-only run holds: without it
        // this EDT's own thick-client callers run the Designer side by side with the export.
        Object out = invokeUnderRebuildLock(ctx, execM, ctx.launcher, command,
            ctx.component.getInstallation(), ctx.infobase, ctx.args);
        return out == null ? null : (String)out;
    }

    /**
     * The full hierarchical dump of the infobase - the rebuild's fallback for a quick
     * dump-info-only run that left no file. Holds the same per-infobase lock around the launcher
     * call as the dump-info-only run: without it this EDT's own thick-client callers run their
     * Designer side by side with the dump. The lock wraps the call and nothing else - holding it
     * across a reconnection deadlocks with EDT's own synchronization worker.
     *
     * @param ctx the resolved launcher context
     * @param tempDir the directory the dump is written into
     * @return the fresh dump-info file, or {@code null} for the conventional name
     * @throws Exception when the Designer run failed
     */
    static java.nio.file.Path runFullDumpUnderInfobaseLock(ThickClientLaunch.LauncherContext ctx,
        java.nio.file.Path tempDir) throws Exception
    {
        lockForRebuild(ctx);
        try
        {
            return ctx.launcher.exportFullXmlFromInfobase(ctx.component, ctx.infobase,
                com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ConfigurationFilesFormat.HIERARCHICAL,
                com._1c.g5.v8.dt.platform.services.core.runtimes.execution.ConfigurationFilesKind.PLAIN_FILES,
                ctx.args, tempDir);
        }
        finally
        {
            if (ctx.lock != null)
            {
                ctx.lock.unlock();
            }
        }
    }

    /**
     * Invokes a thick-client method under the per-infobase lock, and unwraps
     * {@link java.lang.reflect.InvocationTargetException} to the cause the way the extension
     * install does. The lock wraps the call and nothing else: holding it across a reconnect
     * deadlocks with EDT's own synchronization worker.
     *
     * @param lock the per-infobase lock, or {@code null} when this runtime has none or the call is
     *            not the Designer run
     * @param method the method to invoke
     * @param target the launcher
     * @param args the method arguments
     * @return whatever the method returned
     * @throws Exception the cause of an {@link java.lang.reflect.InvocationTargetException}, or the
     *             failure itself when it is already an exception
     */
    static Object invokeUnderInfobaseLock(java.util.concurrent.locks.Lock lock,
        java.lang.reflect.Method method, Object target, Object... args) throws Exception
    {
        if (lock != null)
        {
            lock.lock();
        }
        return invokeAndRelease(lock, method, target, args);
    }

    /**
     * Invokes a Designer run of the dump-info rebuild under the per-infobase lock. Differs from
     * {@link #invokeUnderInfobaseLock} only in how the run is entered: see
     * {@link #lockForRebuild(ThickClientLaunch.LauncherContext)}.
     *
     * @param ctx the launcher context of the rebuild's current run
     * @param method the method to invoke
     * @param target the launcher
     * @param args the method arguments
     * @return whatever the method returned
     * @throws InterruptedException when the rebuild was abandoned before the run started
     * @throws Exception the cause of an {@link java.lang.reflect.InvocationTargetException}
     */
    static Object invokeUnderRebuildLock(ThickClientLaunch.LauncherContext ctx,
        java.lang.reflect.Method method, Object target, Object... args) throws Exception
    {
        lockForRebuild(ctx);
        return invokeAndRelease(ctx.lock, method, target, args);
    }

    /**
     * Takes the per-infobase lock and claims the launch boundary for a Designer run of the
     * dump-info rebuild. The boundary is the one coordinated state the run and its abandonment
     * cross: whichever side claims it first owns the launch. A worker that finds it claimed -
     * abandoned while it waited for this lock, or in the gap between the lock and the launcher
     * call - starts no Designer run at all, and a worker that claims it is a launch the
     * abandonment waits out, so the lock wait itself is interruptible.
     *
     * @param ctx the launcher context of the rebuild's current run
     * @throws InterruptedException when the run was abandoned before the boundary was claimed;
     *             the lock is not held then
     */
    static void lockForRebuild(ThickClientLaunch.LauncherContext ctx) throws InterruptedException
    {
        if (ctx.lock != null)
        {
            ctx.lock.lockInterruptibly();
        }
        if (!ctx.launchClaim.claimLaunch())
        {
            if (ctx.lock != null)
            {
                ctx.lock.unlock();
            }
            throw new InterruptedException("the rebuild was abandoned before its Designer run " //$NON-NLS-1$
                + "started"); //$NON-NLS-1$
        }
    }

    /**
     * Runs the method with the lock already held, unwraps
     * {@link java.lang.reflect.InvocationTargetException} to its cause, and releases the lock.
     *
     * @param lock the held per-infobase lock, or {@code null}
     * @param method the method to invoke
     * @param target the launcher
     * @param args the method arguments
     * @return whatever the method returned
     * @throws Exception the cause of an {@link java.lang.reflect.InvocationTargetException}, or the
     *             failure itself when it is already an exception
     */
    private static Object invokeAndRelease(java.util.concurrent.locks.Lock lock,
        java.lang.reflect.Method method, Object target, Object... args) throws Exception
    {
        try
        {
            try
            {
                return method.invoke(target, args);
            }
            catch (java.lang.reflect.InvocationTargetException wrapped)
            {
                Throwable cause = wrapped.getCause() != null ? wrapped.getCause() : wrapped;
                if (cause instanceof Exception)
                {
                    throw (Exception)cause;
                }
                if (cause instanceof Error)
                {
                    throw (Error)cause;
                }
                throw new IllegalStateException(cause);
            }
        }
        finally
        {
            if (lock != null)
            {
                lock.unlock();
            }
        }
    }

    /**
     * Takes the infobase back after a thick-client run. Package-visible: the handshake tests
     * watch a reconnection that cannot run.
     *
     * @param ctx the resolved launcher context
     * @throws Exception when the reconnection failed; the infobase then shows as disconnected
     *             in EDT until somebody reconnects it by hand
     */
    static void reconnectInfobase(ThickClientLaunch.LauncherContext ctx) throws Exception
    {
        if (ctx.project == null)
        {
            return;
        }
        try
        {
            // ServiceAccess.get answers with the service or throws; a runtime without the manager
            // is reported below like any other failed reconnect.
            ServiceAccess.get(IInfobaseSynchronizationManager.class)
                .connectInfobase(ctx.project, ctx.infobase, new NullProgressMonitor());
        }
        catch (Throwable e)
        {
            rethrowIfFatal(e);
            Activator.logWarning("connectInfobase failed; the infobase may show as " //$NON-NLS-1$
                + "disconnected in EDT - reconnect it manually: " + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e))); //$NON-NLS-1$
            throw new IllegalStateException("EDT could not reconnect the infobase " //$NON-NLS-1$
                + ctx.infobaseName + " after the Designer run; it shows as disconnected in EDT " //$NON-NLS-1$
                + "- reconnect it by hand: " //$NON-NLS-1$
                + ThickClientLaunch.oneLine(ThickClientLaunch.causeChainText(e)), e);
        }
    }

    /**
     * The platform version EDT's own update path runs against this infobase with - the version whose
     * Designer reads and writes the stored {@code ConfigDumpInfo.xml} on every {@code dump-files}.
     * Resolves the same runtime the update itself resolves, without reading credentials and without
     * launching anything.
     *
     * @param project the project that owns the infobase
     * @param infobase the infobase
     * @return the version with build (for example {@code 8.3.27.2214}), or {@code null} when no
     *         runtime resolves for it
     */
    public static String thickClientPlatformVersion(org.eclipse.core.resources.IProject project,
        InfobaseReference infobase)
    {
        try
        {
            Activator a = Activator.getDefault();
            IResolvableRuntimeInstallationManager riMgr =
                a != null ? a.getResolvableRuntimeInstallationManager() : null;
            if (riMgr == null)
            {
                return null;
            }
            IResolvableRuntimeInstallation resolvable = riMgr.resolveByProjectAndInfobase(
                ThickClientLaunch.RUNTIME_TYPE_ENTERPRISE, project, infobase, InfobaseAccessType.UPDATE);
            RuntimeInstallation installation = resolvable.resolve(
                Collections.singletonList(IRuntimeComponentTypes.THICK_CLIENT), infobase.getAppArch());
            return installation.getVersionWithBuild();
        }
        catch (Throwable noRuntime)
        {
            return null;
        }
    }

}
