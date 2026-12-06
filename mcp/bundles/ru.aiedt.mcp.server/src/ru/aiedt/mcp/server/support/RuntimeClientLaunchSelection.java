/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchManager;

/**
 * The one runtime-client launch configuration the named-profile launch starts the manager from.
 * <p>
 * Unlike {@link LaunchConfigAccess#findLaunchConfigByName(ILaunchManager, String)}, which answers
 * the first configuration of any EDT debug type that carries a name, this selection enumerates the
 * runtime-client type only, requires exactly one configuration with the exact name, and then reads
 * the three settings the design relies on: the project, the application and
 * {@link LaunchConfigAccess#ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS}. There is no fallback to another
 * configuration, to another type or to a default project: a name that answers nothing, answers
 * twice, or answers a configuration that is not bound the way the route needs is a refusal.
 * </p>
 * <p>
 * Every refusal is a fixed sentence that names the argument to fix and nothing the caller gave:
 * no configuration name, no attribute value and no exception text is repeated. A listing failure,
 * an unavailable launch manager, an unknown runtime-client type and an unreadable configuration
 * are separate answers, so a caller can tell "your name is wrong" from "this workspace cannot
 * answer yet".
 * </p>
 */
public final class RuntimeClientLaunchSelection
{
    /**
     * Why a selection could not be made.
     */
    public enum Refusal
    {
        /** A configuration was selected. */
        NONE,

        /** The call gives no name to select by. */
        NAME_EMPTY,

        /** The launch manager cannot be reached on this runtime. */
        MANAGER_UNAVAILABLE,

        /** This EDT build does not know the runtime-client launch type. */
        TYPE_UNAVAILABLE,

        /** The runtime-client configurations could not be listed. */
        LISTING_FAILED,

        /** The matched configuration could not be read. */
        UNREADABLE,

        /** No runtime-client configuration carries the exact name. */
        NOT_FOUND,

        /** More than one runtime-client configuration carries the exact name. */
        DUPLICATE,

        /** The matched configuration names no project. */
        PROJECT_MISSING,

        /** The matched configuration names no application. */
        APPLICATION_MISSING,

        /** The matched configuration does not use the infobase access stored in the project. */
        STORED_ACCESS_NOT_SET,

        /** The request project is not the project of the matched configuration. */
        PROJECT_MISMATCH
    }

    /**
     * The configuration the route would start the manager from, or the reason it cannot.
     */
    public static final class Selection
    {
        private final ILaunchConfiguration configuration;
        private final String projectName;
        private final String applicationId;
        private final Refusal refusal;
        private final String reason;

        private Selection(ILaunchConfiguration configuration, String projectName,
            String applicationId, Refusal refusal, String reason)
        {
            this.configuration = configuration;
            this.projectName = projectName;
            this.applicationId = applicationId;
            this.refusal = refusal;
            this.reason = reason;
        }

        /**
         * @return true when exactly one configuration was selected
         */
        public boolean selected()
        {
            return refusal == Refusal.NONE;
        }

        /**
         * @return the selected configuration, or {@code null} when nothing was selected
         */
        public ILaunchConfiguration configuration()
        {
            return configuration;
        }

        /**
         * @return the project of the selected configuration, or {@code null} when nothing was
         *         selected
         */
        public String projectName()
        {
            return projectName;
        }

        /**
         * @return the application of the selected configuration, or {@code null} when nothing was
         *         selected
         */
        public String applicationId()
        {
            return applicationId;
        }

        /**
         * @return what the selection answered
         */
        public Refusal refusal()
        {
            return refusal;
        }

        /**
         * @return the fixed refusal sentence, or {@code null} when a configuration was selected
         */
        public String reason()
        {
            return reason;
        }
    }

    private RuntimeClientLaunchSelection()
    {
        // utility
    }

    /**
     * Selects the configuration a named-profile call starts the manager from.
     *
     * @param launchManager the launch manager; {@code null} is a refusal of its own
     * @param launchConfigurationName the exact name under the argument of the same name
     * @param requestedProjectName the project the call named, if any; accepted only when it is
     *            exactly the project of the selected configuration
     * @return the selection, or the fixed reason it cannot be made
     */
    public static Selection select(ILaunchManager launchManager, String launchConfigurationName,
        String requestedProjectName)
    {
        return select(launchManager, launchConfigurationName, requestedProjectName, true);
    }

    /** Selects the launch identity without reading authentication settings. */
    public static Selection selectIdentity(ILaunchManager launchManager, String launchConfigurationName,
        String requestedProjectName)
    {
        return select(launchManager, launchConfigurationName, requestedProjectName, false);
    }

    private static Selection select(ILaunchManager launchManager, String launchConfigurationName,
        String requestedProjectName, boolean requireStoredAccess)
    {
        if (launchConfigurationName == null || launchConfigurationName.trim().isEmpty())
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
            if (configuration == null || !launchConfigurationName.equals(configuration.getName()))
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

        String projectName;
        String applicationId;
        boolean usesStoredAccess;
        try
        {
            projectName = match.getAttribute(LaunchConfigAccess.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
            applicationId = match.getAttribute(LaunchConfigAccess.ATTR_APPLICATION_ID, ""); //$NON-NLS-1$
            usesStoredAccess = !requireStoredAccess || match.getAttribute(
                LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS, false);
        }
        catch (CoreException unreadable)
        {
            return refused(Refusal.UNREADABLE);
        }
        catch (RuntimeException unreadable)
        {
            return refused(Refusal.UNREADABLE);
        }
        if (projectName == null || projectName.trim().isEmpty())
        {
            return refused(Refusal.PROJECT_MISSING);
        }
        if (applicationId == null || applicationId.trim().isEmpty())
        {
            return refused(Refusal.APPLICATION_MISSING);
        }
        if (!usesStoredAccess)
        {
            return refused(Refusal.STORED_ACCESS_NOT_SET);
        }
        if (requestedProjectName != null && !requestedProjectName.isEmpty()
            && !requestedProjectName.equals(projectName))
        {
            return refused(Refusal.PROJECT_MISMATCH);
        }
        return new Selection(match, projectName, applicationId, Refusal.NONE, null);
    }

    /**
     * @param launchManager the launch manager
     * @param launchConfigurationName the exact name under the argument of the same name
     * @return the selection, or the fixed reason it cannot be made
     */
    public static Selection select(ILaunchManager launchManager, String launchConfigurationName)
    {
        return select(launchManager, launchConfigurationName, null);
    }

    /**
     * The fixed sentence of a refusal.
     *
     * @param refusal the refusal
     * @return the sentence, which names the argument and repeats nothing the caller gave
     */
    private static Selection refused(Refusal refusal)
    {
        String reason;
        switch (refusal)
        {
        case NAME_EMPTY:
            reason = "The named-profile launch needs launchConfigurationName: no runtime-client " //$NON-NLS-1$
                + "launch configuration can be chosen without it. Nothing was started."; //$NON-NLS-1$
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
        case UNREADABLE:
            reason = "The launch configuration named by launchConfigurationName could not be " //$NON-NLS-1$
                + "read, so its project, application and stored infobase access cannot be " //$NON-NLS-1$
                + "checked. Nothing was started."; //$NON-NLS-1$
            break;
        case DUPLICATE:
            reason = "More than one runtime-client launch configuration carries the name given " //$NON-NLS-1$
                + "in launchConfigurationName; the name has to be unique. Nothing was started."; //$NON-NLS-1$
            break;
        case PROJECT_MISSING:
            reason = "The launch configuration named by launchConfigurationName names no project. " //$NON-NLS-1$
                + "The manager starts in that configuration's project. Nothing was started."; //$NON-NLS-1$
            break;
        case APPLICATION_MISSING:
            reason = "The launch configuration named by launchConfigurationName names no " //$NON-NLS-1$
                + "application. The manager starts that configuration's infobase. Nothing was " //$NON-NLS-1$
                + "started."; //$NON-NLS-1$
            break;
        case STORED_ACCESS_NOT_SET:
            reason = "The launch configuration named by launchConfigurationName does not use the " //$NON-NLS-1$
                + "infobase access stored in the project, which is the only access this route " //$NON-NLS-1$
                + "takes. Nothing was started."; //$NON-NLS-1$
            break;
        case PROJECT_MISMATCH:
            reason = "projectName does not name the project of the launch configuration given in " //$NON-NLS-1$
                + "launchConfigurationName. The manager starts in that configuration's project. " //$NON-NLS-1$
                + "Nothing was started."; //$NON-NLS-1$
            break;
        case NOT_FOUND:
        default:
            reason = "No runtime-client launch configuration carries exactly the name given in " //$NON-NLS-1$
                + "launchConfigurationName. A configuration of another launch type with that name " //$NON-NLS-1$
                + "does not count. Nothing was started."; //$NON-NLS-1$
            break;
        }
        return new Selection(null, null, null, refusal, reason);
    }
}
