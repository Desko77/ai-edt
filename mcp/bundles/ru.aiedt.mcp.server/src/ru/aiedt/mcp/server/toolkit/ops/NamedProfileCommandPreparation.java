/**
 * AI-EDT - 1C AI tools for EDT - Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.impl.RuntimeExecutionCommandBuilder;

/**
 * The manager command of the named-profile launch, prepared through the pinned EDT SDK builder.
 * <p>
 * This is preparation only. The builder's own {@code toProcessBuilder} exposes the argument list;
 * {@code start()} is never called, no infobase is read, no stored setting is read and no secure
 * storage is touched. The inputs are the ones this run owns: the resolved thick-client executable,
 * the startup string the run composed from its own settings file, and the access branch the design
 * requires.
 * </p>
 * <p>
 * The pinned SDK has two authentication branches. Operating-system authentication must not carry
 * a user or a password at all, so the identity is not handed to the builder on that branch whatever
 * the caller resolved. Infobase authentication needs an explicit identity: a missing user is a
 * refusal, never an anonymous or interactive retry. The password may be empty - an infobase can
 * accept that - and then no password option is written.
 * </p>
 * <p>
 * A refusal is one fixed sentence that names the missing input and repeats neither an identity nor
 * an exception message, and it prepares no arguments. The connection argument itself is added by
 * the caller from the resolved infobase reference, which this class deliberately does not hold:
 * adding it here would mean reading the model before the route is admitted.
 * </p>
 */
final class NamedProfileCommandPreparation
{
    /**
     * The access branch the SDK builder applies.
     */
    enum Access
    {
        /** The platform signs in with the operating-system identity; no /N and no /P. */
        OPERATING_SYSTEM,

        /** The platform signs in with the stored infobase identity; /N and, when present, /P. */
        INFOBASE
    }

    /**
     * The prepared argument list, or the fixed reason it cannot be prepared.
     */
    static final class Prepared
    {
        private final List<String> arguments;
        private final String refusal;

        private Prepared(List<String> arguments, String refusal)
        {
            this.arguments = arguments;
            this.refusal = refusal;
        }

        /**
         * @return true when the argument list was prepared
         */
        boolean prepared()
        {
            return refusal == null;
        }

        /**
         * @return the argument list, unmodifiable and empty when the preparation was refused
         */
        List<String> arguments()
        {
            return arguments;
        }

        /**
         * @return the fixed refusal sentence, or {@code null} when the preparation succeeded
         */
        String refusal()
        {
            return refusal;
        }
    }

    private NamedProfileCommandPreparation()
    {
        // utility
    }

    /**
     * Builds the manager argument list from the inputs this run owns.
     *
     * @param executable the resolved thick-client executable
     * @param startupOption the startup string carrying the run's own settings file
     * @param access the authentication branch; {@code null} when the stored access is unavailable
     * @param userName the stored infobase user, ignored on the operating-system branch
     * @param userPassword the stored infobase password, ignored on the operating-system branch
     * @return the prepared arguments, or the fixed reason no command can be prepared
     */
    static Prepared prepare(File executable, String startupOption, Access access, String userName,
        String userPassword)
    {
        if (executable == null || executable.getPath().trim().isEmpty())
        {
            return refused("The thick-client executable of the manager is not resolved, so no " //$NON-NLS-1$
                + "manager command can be prepared. Nothing was started."); //$NON-NLS-1$
        }
        if (startupOption == null || startupOption.trim().isEmpty())
        {
            return refused("The startup string of the manager is not prepared from this run's " //$NON-NLS-1$
                + "own inputs, so no manager command can be prepared. Nothing was started."); //$NON-NLS-1$
        }
        if (access == null)
        {
            return refused("The infobase access settings of the manager are not available, so no " //$NON-NLS-1$
                + "manager command can be prepared. Nothing was started."); //$NON-NLS-1$
        }
        boolean hasUser = userName != null && !userName.trim().isEmpty();
        if (access == Access.INFOBASE && !hasUser)
        {
            return refused("The stored infobase access of the manager names no user; an anonymous " //$NON-NLS-1$
                + "or interactive sign-in is not attempted. Nothing was started."); //$NON-NLS-1$
        }

        try
        {
            RuntimeExecutionCommandBuilder builder = new RuntimeExecutionCommandBuilder(executable,
                RuntimeExecutionCommandBuilder.ThickClientMode.ENTERPRISE);
            builder.testManagerMode();
            builder.startupOption(startupOption);
            if (access == Access.INFOBASE)
            {
                builder.osAuthentication(false);
                builder.userName(userName);
                builder.userPassword(
                    userPassword == null || userPassword.isEmpty() ? null : userPassword);
            }
            else
            {
                // The operating-system branch is not given the identity at all: the SDK writes
                // /WA+ and no /N or /P, whatever the stored access happens to carry.
                builder.osAuthentication(true);
            }
            List<String> arguments = new ArrayList<>(builder.toProcessBuilder().command());
            return new Prepared(Collections.unmodifiableList(arguments), null);
        }
        catch (RuntimeException unbuildable)
        {
            // A builder failure is answered in the route's own words: its message can carry an
            // input, and an input is not something a refusal repeats.
            return refused("The manager command could not be prepared from the inputs this run " //$NON-NLS-1$
                + "owns. Nothing was started."); //$NON-NLS-1$
        }
    }

    /**
     * A refusal that prepares no arguments.
     *
     * @param reason the fixed sentence
     * @return the refusal
     */
    private static Prepared refused(String reason)
    {
        return new Prepared(Collections.emptyList(), reason);
    }
}
