/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.util.Map;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchManager;

import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.impl.RuntimeExecutionCommandBuilder;

/**
 * The saved account of one local runtime-client launch configuration, prepared for the manager.
 * <p>
 * This is a preparation only. It selects the one local runtime-client configuration with the exact
 * requested name, requires the project, the application, both authentication switches stored as
 * explicit booleans false, and a saved user name and password of its own, and hands those two
 * strings to the public SDK command builder in memory. The builder writes the native user and
 * password options; the resulting command is returned to the caller and never started, cached,
 * logged or included in a report.
 * </p>
 * <p>
 * The account is read from the typed attribute map, so a value stored as anything but text is not
 * a saved account, and a switch stored as anything but a boolean is not an explicit mode. The
 * validation view trims the two strings; the strings handed to the builder are the ones the launch
 * stores. Every refusal is a fixed sentence that names the argument to fix and repeats nothing the
 * caller saved: no configuration name, project, application, user name, password or exception
 * text. A failure inside the SDK is answered with one fixed nonsecret diagnostic.
 * </p>
 */
public final class RuntimeClientAccountPreparation
{
    /**
     * Why a preparation could not be made.
     */
    public enum Refusal
    {
        /** The account was prepared. */
        NONE,

        /** The call gives no name to select by. */
        NAME_EMPTY,

        /** The launch manager cannot be reached on this runtime. */
        MANAGER_UNAVAILABLE,

        /** This EDT build does not know the runtime-client launch type. */
        TYPE_UNAVAILABLE,

        /** The runtime-client configurations could not be listed. */
        LISTING_FAILED,

        /** No runtime-client configuration carries the exact name. */
        NOT_FOUND,

        /** More than one runtime-client configuration carries the exact name. */
        DUPLICATE,

        /** The selected configuration could not be read. */
        CONFIGURATION_UNREADABLE,

        /** The selected configuration is shared rather than stored locally. */
        SHARED,

        /** The selected configuration names no project. */
        PROJECT_MISSING,

        /** The selected configuration names no application. */
        APPLICATION_MISSING,

        /** The request project is not the project of the selected configuration. */
        PROJECT_MISMATCH,

        /** The request application is not the application of the selected configuration. */
        APPLICATION_MISMATCH,

        /** The two authentication switches are not stored as explicit booleans false. */
        AUTHENTICATION_NOT_EXPLICIT,

        /** The launch stores no user name and password of its own. */
        ACCOUNT_NOT_SAVED,

        /** The stored user name is empty, or the stored password is blank without being exactly empty. */
        ACCOUNT_INCOMPLETE,

        /** The SDK command builder did not accept the account and the mode. */
        SDK_PREPARATION_FAILED
    }

    /**
     * The prepared command, or the fixed reason it cannot be prepared.
     */
    public static final class Preparation
    {
        private final ProcessBuilder command;
        private final String projectName;
        private final String applicationId;
        private final Refusal refusal;
        private final String reason;

        private Preparation(ProcessBuilder command, String projectName, String applicationId,
            Refusal refusal, String reason)
        {
            this.command = command;
            this.projectName = projectName;
            this.applicationId = applicationId;
            this.refusal = refusal;
            this.reason = reason;
        }

        /**
         * @return true when the command was prepared
         */
        public boolean prepared()
        {
            return refusal == Refusal.NONE;
        }

        /**
         * The prepared command, held in memory only.
         * <p>
         * The caller is the handoff to the future spawn step; this class never starts it, and the
         * command carries the saved account, so it must not be logged or reported.
         * </p>
         *
         * @return the prepared command, or {@code null} when nothing was prepared
         */
        public ProcessBuilder command()
        {
            return command;
        }

        /**
         * @return the project of the selected configuration, or {@code null} when nothing was
         *         prepared
         */
        public String projectName()
        {
            return projectName;
        }

        /**
         * @return the application of the selected configuration, or {@code null} when nothing was
         *         prepared
         */
        public String applicationId()
        {
            return applicationId;
        }

        /**
         * @return what the preparation answered
         */
        public Refusal refusal()
        {
            return refusal;
        }

        /**
         * @return the fixed refusal sentence, or {@code null} when a command was prepared
         */
        public String reason()
        {
            return reason;
        }
    }

    private RuntimeClientAccountPreparation()
    {
        // utility
    }

    /**
     * Prepares the saved account of the configuration with this exact name.
     *
     * @param launchManager the launch manager; {@code null} is a refusal of its own
     * @param launchConfigurationName the exact name under the argument of the same name
     * @return the preparation, or the fixed reason it cannot be made
     */
    public static Preparation prepare(ILaunchManager launchManager, String launchConfigurationName)
    {
        return prepare(launchManager, launchConfigurationName, null, null);
    }

    /**
     * Prepares the saved account of the configuration with this exact name.
     *
     * @param launchManager the launch manager; {@code null} is a refusal of its own
     * @param launchConfigurationName the exact name under the argument of the same name
     * @param requestedProjectName the project the call named, if any; accepted only when it is
     *            exactly the project of the selected configuration
     * @param requestedApplicationId the application the call named, if any; accepted only when it
     *            is exactly the application of the selected configuration
     * @return the preparation, or the fixed reason it cannot be made
     */
    public static Preparation prepare(ILaunchManager launchManager, String launchConfigurationName,
        String requestedProjectName, String requestedApplicationId)
    {
        if (blank(launchConfigurationName))
        {
            return refused(Refusal.NAME_EMPTY);
        }
        if (launchManager == null)
        {
            return refused(Refusal.MANAGER_UNAVAILABLE);
        }
        ILaunchConfigurationType runtimeClientType;
        try
        {
            runtimeClientType =
                launchManager.getLaunchConfigurationType(LaunchConfigAccess.LAUNCH_CONFIG_TYPE_ID);
        }
        catch (RuntimeException unreadable)
        {
            return refused(Refusal.MANAGER_UNAVAILABLE);
        }
        if (runtimeClientType == null)
        {
            return refused(Refusal.TYPE_UNAVAILABLE);
        }

        ILaunchConfiguration[] configurations;
        try
        {
            configurations = launchManager.getLaunchConfigurations(runtimeClientType);
        }
        catch (CoreException unlistable)
        {
            return refused(Refusal.LISTING_FAILED);
        }
        catch (RuntimeException unlistable)
        {
            return refused(Refusal.LISTING_FAILED);
        }
        if (configurations == null)
        {
            return refused(Refusal.LISTING_FAILED);
        }

        ILaunchConfiguration match = null;
        for (ILaunchConfiguration configuration : configurations)
        {
            if (configuration == null)
            {
                continue;
            }
            String name;
            try
            {
                name = configuration.getName();
            }
            catch (RuntimeException unreadable)
            {
                return refused(Refusal.CONFIGURATION_UNREADABLE);
            }
            if (!launchConfigurationName.equals(name))
            {
                continue;
            }
            if (match != null)
            {
                return refused(Refusal.DUPLICATE);
            }
            match = configuration;
        }
        if (match == null)
        {
            return refused(Refusal.NOT_FOUND);
        }

        return prepare(match, requestedProjectName, requestedApplicationId,
            () -> new RuntimeExecutionCommandBuilder(RuntimeExecutionCommandBuilder.ThickClientMode.ENTERPRISE));
    }

    /** Applies the explicit saved account to the SDK builder for the already bound manager. */
    public static Preparation prepareManager(RuntimeClientLaunchSelection.Selection selection,
        RuntimeClientInfobaseBinding.Binding binding, java.io.File executable, java.io.File epf,
        String startupOption)
    {
        if (!selection.selected() || !binding.bound()
            || binding.access() != RuntimeClientInfobaseBinding.Access.INFOBASE
            || !selection.projectName().equals(binding.projectName())
            || !selection.applicationId().equals(binding.applicationId()))
        {
            return refused(Refusal.AUTHENTICATION_NOT_EXPLICIT);
        }
        return prepare(selection.configuration(), binding.projectName(), binding.applicationId(),
            () -> new RuntimeExecutionCommandBuilder(executable,
                RuntimeExecutionCommandBuilder.ThickClientMode.ENTERPRISE)
                    .forInfobase(binding.infobase(), true)
                    .disableStartupMessages()
                    .testManagerMode()
                    .execute(epf.getAbsolutePath())
                    .startupOption(startupOption));
    }

    private static Preparation prepare(ILaunchConfiguration match, String requestedProjectName,
        String requestedApplicationId, java.util.function.Supplier<RuntimeExecutionCommandBuilder> builder)
    {
        boolean local;
        try
        {
            local = match.isLocal();
        }
        catch (RuntimeException unreadable)
        {
            return refused(Refusal.CONFIGURATION_UNREADABLE);
        }
        if (!local)
        {
            return refused(Refusal.SHARED);
        }

        Map<String, Object> attributes;
        try
        {
            attributes = match.getAttributes();
        }
        catch (CoreException unreadable)
        {
            return refused(Refusal.CONFIGURATION_UNREADABLE);
        }
        catch (RuntimeException unreadable)
        {
            return refused(Refusal.CONFIGURATION_UNREADABLE);
        }
        if (attributes == null)
        {
            return refused(Refusal.CONFIGURATION_UNREADABLE);
        }
        String projectName = text(attributes.get(LaunchConfigAccess.ATTR_PROJECT_NAME));
        String applicationId = text(attributes.get(LaunchConfigAccess.ATTR_APPLICATION_ID));
        if (blank(projectName))
        {
            return refused(Refusal.PROJECT_MISSING);
        }
        if (blank(applicationId))
        {
            return refused(Refusal.APPLICATION_MISSING);
        }
        if (!blank(requestedProjectName) && !requestedProjectName.equals(projectName))
        {
            return refused(Refusal.PROJECT_MISMATCH);
        }
        if (!blank(requestedApplicationId) && !requestedApplicationId.equals(applicationId))
        {
            return refused(Refusal.APPLICATION_MISMATCH);
        }

        // Both switches have to be stored, and stored as explicit booleans: an absent switch reads
        // as its default, and a stored-access launch keeps its effective mode in secured storage.
        if (!Boolean.FALSE.equals(
            attributes.get(LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS))
            || !Boolean.FALSE.equals(
                attributes.get(LaunchConfigAccess.ATTR_LAUNCH_OS_INFOBASE_ACCESS)))
        {
            return refused(Refusal.AUTHENTICATION_NOT_EXPLICIT);
        }
        String userName = text(attributes.get(LaunchConfigAccess.ATTR_LAUNCH_USER_NAME));
        String userPassword = text(attributes.get(LaunchConfigAccess.ATTR_LAUNCH_USER_PASSWORD));
        if (userName == null || userPassword == null)
        {
            return refused(Refusal.ACCOUNT_NOT_SAVED);
        }
        // A 1C user may legitimately have no password, and EDT stores that as an explicit empty
        // string: exactly "" is passed on as stored. A blank user name, or a password that is
        // non-empty but whitespace only, is not a saved account.
        if (blank(userName) || (blank(userPassword) && !userPassword.isEmpty()))
        {
            return refused(Refusal.ACCOUNT_INCOMPLETE);
        }

        ProcessBuilder command;
        try
        {
            command = builder.get().osAuthentication(false)
                    .userName(userName)
                    .userPassword(userPassword)
                    .toProcessBuilder();
        }
        catch (RuntimeException unbuildable)
        {
            // The builder's message can carry an input; a refusal repeats none of it.
            return refused(Refusal.SDK_PREPARATION_FAILED);
        }
        if (command == null)
        {
            return refused(Refusal.SDK_PREPARATION_FAILED);
        }
        return new Preparation(command, projectName, applicationId, Refusal.NONE, null);
    }

    /**
     * @param value an attribute value; may be {@code null}
     * @return the text the launch stores, or {@code null} when the value is not text
     */
    private static String text(Object value)
    {
        return value instanceof String ? (String)value : null;
    }

    /**
     * @param value a text; may be {@code null}
     * @return true when it is absent or whitespace
     */
    private static boolean blank(String value)
    {
        return value == null || value.trim().isEmpty();
    }

    /**
     * The fixed sentence of a refusal; it names nothing the caller saved.
     *
     * @param refusal the refusal
     * @return the sentence
     */
    private static Preparation refused(Refusal refusal)
    {
        String reason;
        switch (refusal)
        {
        case NAME_EMPTY:
            reason = "The named-profile launch needs launchConfigurationName: no local " //$NON-NLS-1$
                + "runtime-client launch configuration can be chosen without it. Nothing was " //$NON-NLS-1$
                + "started."; //$NON-NLS-1$
            break;
        case MANAGER_UNAVAILABLE:
            reason = "The launch configurations cannot be read on this EDT runtime, so " //$NON-NLS-1$
                + "launchConfigurationName cannot be matched. Nothing was started."; //$NON-NLS-1$
            break;
        case TYPE_UNAVAILABLE:
            reason = "This EDT runtime does not know the runtime-client launch type, so " //$NON-NLS-1$
                + "launchConfigurationName cannot be matched. Nothing was started."; //$NON-NLS-1$
            break;
        case LISTING_FAILED:
            reason = "The runtime-client launch configurations could not be listed, so " //$NON-NLS-1$
                + "launchConfigurationName cannot be matched. Nothing was started."; //$NON-NLS-1$
            break;
        case NOT_FOUND:
            reason = "No local runtime-client launch configuration carries the exact name given in " //$NON-NLS-1$
                + "launchConfigurationName. A configuration of another launch type with that name " //$NON-NLS-1$
                + "does not count. Nothing was started."; //$NON-NLS-1$
            break;
        case DUPLICATE:
            reason = "More than one runtime-client launch configuration carries the name given " //$NON-NLS-1$
                + "in launchConfigurationName; the name has to be unique. Nothing was started."; //$NON-NLS-1$
            break;
        case CONFIGURATION_UNREADABLE:
            reason = "The runtime-client launch configuration named by launchConfigurationName " //$NON-NLS-1$
                + "could not be read, so its local status, project, application and saved account " //$NON-NLS-1$
                + "cannot be checked. Nothing was started."; //$NON-NLS-1$
            break;
        case SHARED:
            reason = "The runtime-client launch configuration named by launchConfigurationName " //$NON-NLS-1$
                + "is shared, and this route takes only a configuration stored locally in the " //$NON-NLS-1$
                + "workspace. Nothing was started."; //$NON-NLS-1$
            break;
        case PROJECT_MISSING:
            reason = "The launch configuration named by launchConfigurationName names no project, " //$NON-NLS-1$
                + "so its saved account cannot be bound to one. Nothing was started."; //$NON-NLS-1$
            break;
        case APPLICATION_MISSING:
            reason = "The launch configuration named by launchConfigurationName names no " //$NON-NLS-1$
                + "application, so its saved account cannot be bound to one. Nothing was started."; //$NON-NLS-1$
            break;
        case PROJECT_MISMATCH:
            reason = "projectName does not name the project of the launch configuration given in " //$NON-NLS-1$
                + "launchConfigurationName. The manager starts in that configuration's project. " //$NON-NLS-1$
                + "Nothing was started."; //$NON-NLS-1$
            break;
        case APPLICATION_MISMATCH:
            reason = "applicationId does not name the application of the launch configuration " //$NON-NLS-1$
                + "given in launchConfigurationName. The manager starts that configuration's " //$NON-NLS-1$
                + "infobase. Nothing was started."; //$NON-NLS-1$
            break;
        case AUTHENTICATION_NOT_EXPLICIT:
            reason = "The launch configuration named by launchConfigurationName does not store both " //$NON-NLS-1$
                + "authentication switches as explicit false values, so its saved account is not " //$NON-NLS-1$
                + "the only authentication mode. Nothing was started."; //$NON-NLS-1$
            break;
        case ACCOUNT_NOT_SAVED:
            reason = "The launch configuration named by launchConfigurationName stores no user " //$NON-NLS-1$
                + "name and password of its own. This route takes one existing local saved " //$NON-NLS-1$
                + "account. Nothing was started."; //$NON-NLS-1$
            break;
        case ACCOUNT_INCOMPLETE:
            reason = "The saved account of the launch configuration named by " //$NON-NLS-1$
                + "launchConfigurationName has an empty user name, or a password that is blank " //$NON-NLS-1$
                + "without being exactly empty. This route takes a saved account with a user " //$NON-NLS-1$
                + "name; an exactly empty password names a user with no password. Nothing was " //$NON-NLS-1$
                + "started."; //$NON-NLS-1$
            break;
        case SDK_PREPARATION_FAILED:
        default:
            reason = "The SDK command builder did not accept the saved account and the explicit " //$NON-NLS-1$
                + "infobase authentication mode, so no preparation could be made. Nothing was " //$NON-NLS-1$
                + "started."; //$NON-NLS-1$
            break;
        }
        return new Preparation(null, null, null, refusal, reason);
    }
}
