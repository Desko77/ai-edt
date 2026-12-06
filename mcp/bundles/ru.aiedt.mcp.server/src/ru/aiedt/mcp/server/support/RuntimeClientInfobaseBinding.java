/**
 * AI-EDT - 1C AI tools for EDT - Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.ILaunchConfiguration;

import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.impl.RuntimeExecutionCommandBuilder;
import com._1c.g5.v8.dt.platform.services.model.IConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseAccess;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.e1c.g5.dt.applications.infobases.IInfobaseApplication;

/**
 * The runtime-client launch configuration bound to the infobase reference of its saved
 * application, with the explicit authentication mode of that launch.
 * <p>
 * The binding is strict. The selected configuration has to be the runtime-client type, name one
 * project and one application, and that application has to exist exactly once in the project it
 * names, has to be an infobase application of the same project, and has to carry an infobase
 * reference with a usable connection string. A missing, ambiguous or mismatched part is a fixed
 * refusal that repeats no name, id, connection string or exception text and prepares nothing.
 * </p>
 * <p>
 * The mode is the one the pinned EDT launch delegate derives, applied through the SDK's own
 * {@link InfobaseAccess} value and {@link RuntimeExecutionCommandBuilder#osAuthentication(boolean)}:
 * the stored-access flag first, then the operating-system-access flag (default on). The first
 * branch puts the effective mode in the project's secured infobase access settings; this class
 * does not prompt for, read or prime secured storage, so that branch is refused as unproven rather
 * than guessed. The second branch is explicit and needs neither a stored credential nor a
 * password from the launch. Nothing is started, saved or made current by a binding.
 * </p>
 * <p>
 * Design {@code 2261ba76} admits only a configuration marked to use the stored infobase access, so
 * the branch this class can prove is not the branch that design admits today: the stored mode
 * stays a separate prerequisite. The binding refuses it in its own words instead of reporting a
 * mode it has not proven.
 * </p>
 */
public final class RuntimeClientInfobaseBinding
{
    /**
     * The explicit authentication mode of the launch.
     */
    public enum Access
    {
        /** The platform signs in with the operating-system identity. */
        OPERATING_SYSTEM,

        /** The platform signs in with a user named by the launch. */
        INFOBASE
    }

    /**
     * Why a binding was refused.
     */
    public enum Refusal
    {
        /** A binding was made. */
        NONE,

        /** No launch configuration was given. */
        CONFIGURATION_MISSING,

        /** The configuration is not a runtime-client configuration. */
        CONFIGURATION_NOT_RUNTIME_CLIENT,

        /** The configuration could not be read. */
        CONFIGURATION_UNREADABLE,

        /** The configuration names no project. */
        PROJECT_MISSING,

        /** The project of the configuration is not open. */
        PROJECT_NOT_OPEN,

        /** The project given is not the project of the configuration. */
        PROJECT_MISMATCH,

        /** The configuration names no application. */
        APPLICATION_MISSING,

        /** The application manager is unavailable. */
        APPLICATION_MANAGER_UNAVAILABLE,

        /** No saved application answers the configuration's application id. */
        APPLICATION_NOT_FOUND,

        /** More than one saved application answers the application id. */
        APPLICATION_AMBIGUOUS,

        /** The saved application is not an infobase application. */
        APPLICATION_NOT_INFOBASE,

        /** The saved application belongs to another project. */
        APPLICATION_MISMATCH,

        /** The saved application could not be read. */
        APPLICATION_UNREADABLE,

        /** The application has no infobase reference. */
        INFOBASE_MISSING,

        /** The infobase reference has no usable connection string. */
        INFOBASE_UNBOUND,

        /** The stored-access branch needs the secured settings this preparation does not read. */
        STORED_ACCESS_MODE_UNPROVEN,

        /** The SDK builder did not accept the reference and the mode. */
        SDK_PREPARATION_FAILED
    }

    /**
     * The binding, or the fixed reason it cannot be made.
     */
    public static final class Binding
    {
        private final InfobaseReference infobase;
        private final Access access;
        private final String projectName;
        private final String applicationId;
        private final Refusal refusal;
        private final String reason;

        private Binding(InfobaseReference infobase, Access access, String projectName,
            String applicationId, Refusal refusal, String reason)
        {
            this.infobase = infobase;
            this.access = access;
            this.projectName = projectName;
            this.applicationId = applicationId;
            this.refusal = refusal;
            this.reason = reason;
        }

        /**
         * @return true when the binding was made
         */
        public boolean bound()
        {
            return refusal == Refusal.NONE;
        }

        /**
         * @return the explicit authentication mode, or {@code null} when no binding was made
         */
        public Access access()
        {
            return access;
        }

        /**
         * @return the project of the binding, or {@code null} when no binding was made
         */
        public String projectName()
        {
            return projectName;
        }

        /**
         * @return the application of the binding, or {@code null} when no binding was made
         */
        public String applicationId()
        {
            return applicationId;
        }

        /**
         * @return the infobase reference, or {@code null} when no binding was made
         */
        public InfobaseReference infobase()
        {
            return infobase;
        }

        /**
         * @return what the binding answered
         */
        public Refusal refusal()
        {
            return refusal;
        }

        /**
         * @return the fixed refusal sentence, or {@code null} when a binding was made
         */
        public String reason()
        {
            return reason;
        }
    }

    private RuntimeClientInfobaseBinding()
    {
        // utility
    }

    /**
     * Binds the selected runtime-client configuration to the infobase of its saved application.
     *
     * @param configuration the selected runtime-client configuration; may be {@code null}
     * @param project the open project of that configuration; {@code null} when it is not open
     * @param applications the application manager; {@code null} when it is unavailable
     * @return the binding, or the fixed reason it cannot be made
     */
    public static Binding bind(ILaunchConfiguration configuration, IProject project,
        IApplicationManager applications)
    {
        if (configuration == null)
        {
            return refused(Refusal.CONFIGURATION_MISSING);
        }
        if (!LaunchConfigAccess.LAUNCH_CONFIG_TYPE_ID
            .equals(LaunchConfigAccess.getConfigTypeId(configuration)))
        {
            return refused(Refusal.CONFIGURATION_NOT_RUNTIME_CLIENT);
        }
        String projectName;
        String applicationId;
        boolean usesStoredAccess;
        try
        {
            projectName = configuration.getAttribute(LaunchConfigAccess.ATTR_PROJECT_NAME, ""); //$NON-NLS-1$
            applicationId = configuration.getAttribute(LaunchConfigAccess.ATTR_APPLICATION_ID, ""); //$NON-NLS-1$
            usesStoredAccess = configuration.getAttribute(
                LaunchConfigAccess.ATTR_LAUNCH_USER_USE_INFOBASE_ACCESS, false);
        }
        catch (CoreException unreadable)
        {
            return refused(Refusal.CONFIGURATION_UNREADABLE);
        }
        catch (RuntimeException unreadable)
        {
            return refused(Refusal.CONFIGURATION_UNREADABLE);
        }
        if (blank(projectName))
        {
            return refused(Refusal.PROJECT_MISSING);
        }
        if (project == null)
        {
            return refused(Refusal.PROJECT_NOT_OPEN);
        }
        if (!projectName.equals(project.getName()))
        {
            return refused(Refusal.PROJECT_MISMATCH);
        }
        if (blank(applicationId))
        {
            return refused(Refusal.APPLICATION_MISSING);
        }
        if (applications == null)
        {
            return refused(Refusal.APPLICATION_MANAGER_UNAVAILABLE);
        }
        List<IApplication> savedApplications;
        try
        {
            savedApplications = applications.getApplications(project);
        }
        catch (RuntimeException unreadable)
        {
            return refused(Refusal.APPLICATION_UNREADABLE);
        }
        if (savedApplications == null)
        {
            return refused(Refusal.APPLICATION_UNREADABLE);
        }
        IApplication application = null;
        int matches = 0;
        try
        {
            for (IApplication candidate : savedApplications)
            {
                if (candidate != null && applicationId.equals(candidate.getId()))
                {
                    matches++;
                    application = candidate;
                }
            }
        }
        catch (RuntimeException unreadable)
        {
            return refused(Refusal.APPLICATION_UNREADABLE);
        }
        if (matches == 0)
        {
            return refused(Refusal.APPLICATION_NOT_FOUND);
        }
        if (matches > 1)
        {
            return refused(Refusal.APPLICATION_AMBIGUOUS);
        }
        if (!(application instanceof IInfobaseApplication))
        {
            return refused(Refusal.APPLICATION_NOT_INFOBASE);
        }
        IProject applicationProject;
        try
        {
            applicationProject = application.getProject();
        }
        catch (RuntimeException unreadable)
        {
            return refused(Refusal.APPLICATION_UNREADABLE);
        }
        if (applicationProject == null || !projectName.equals(applicationProject.getName()))
        {
            return refused(Refusal.APPLICATION_MISMATCH);
        }
        InfobaseReference infobase;
        try
        {
            infobase = ((IInfobaseApplication)application).getInfobase();
        }
        catch (RuntimeException unreadable)
        {
            return refused(Refusal.INFOBASE_MISSING);
        }
        if (infobase == null)
        {
            return refused(Refusal.INFOBASE_MISSING);
        }
        if (!carriesAConnectionString(infobase))
        {
            return refused(Refusal.INFOBASE_UNBOUND);
        }
        if (usesStoredAccess)
        {
            return refused(Refusal.STORED_ACCESS_MODE_UNPROVEN);
        }
        boolean operatingSystem;
        try
        {
            operatingSystem = configuration.getAttribute(
                LaunchConfigAccess.ATTR_LAUNCH_OS_INFOBASE_ACCESS, true);
        }
        catch (CoreException unreadable)
        {
            return refused(Refusal.CONFIGURATION_UNREADABLE);
        }
        catch (RuntimeException unreadable)
        {
            return refused(Refusal.CONFIGURATION_UNREADABLE);
        }
        InfobaseAccess sdkAccess = operatingSystem ? InfobaseAccess.OS : InfobaseAccess.INFOBASE;
        try
        {
            new RuntimeExecutionCommandBuilder(
                RuntimeExecutionCommandBuilder.ThickClientMode.ENTERPRISE)
                .osAuthentication(sdkAccess == InfobaseAccess.OS);
        }
        catch (RuntimeException unbuildable)
        {
            // The builder's message can carry an input; a refusal repeats none of it.
            return refused(Refusal.SDK_PREPARATION_FAILED);
        }
        Access access =
            sdkAccess == InfobaseAccess.OS ? Access.OPERATING_SYSTEM : Access.INFOBASE;
        return new Binding(infobase, access, projectName, applicationId, Refusal.NONE, null);
    }

    /**
     * Whether the reference can supply the connection option and its value.
     *
     * @param infobase the reference.
     * @return true when all three parts the SDK builder reads are present
     */
    private static boolean carriesAConnectionString(InfobaseReference infobase)
    {
        try
        {
            IConnectionString connection = infobase.getConnectionString();
            if (connection == null)
            {
                return false;
            }
            return !blank(connection.asConnectionString()) && !blank(connection.asCommandOption())
                && !blank(connection.getCommandParameter());
        }
        catch (RuntimeException unreadable)
        {
            return false;
        }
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
     * The fixed sentence of a refusal; it names nothing the caller gave.
     *
     * @param refusal the refusal.
     * @return the sentence
     */
    private static Binding refused(Refusal refusal)
    {
        String reason;
        switch (refusal)
        {
        case CONFIGURATION_MISSING:
            reason = "The named-profile launch has no runtime-client launch configuration to " //$NON-NLS-1$
                + "bind, so the manager's infobase cannot be established. Nothing was started."; //$NON-NLS-1$
            break;
        case CONFIGURATION_NOT_RUNTIME_CLIENT:
            reason = "The selected launch configuration is not a runtime-client configuration, " //$NON-NLS-1$
                + "so its application and infobase cannot be bound. Nothing was started."; //$NON-NLS-1$
            break;
        case CONFIGURATION_UNREADABLE:
            reason = "The selected runtime-client launch configuration could not be read, so " //$NON-NLS-1$
                + "its project, application and access mode cannot be established. Nothing was " //$NON-NLS-1$
                + "started."; //$NON-NLS-1$
            break;
        case PROJECT_MISSING:
            reason = "The selected runtime-client launch configuration names no project, so its " //$NON-NLS-1$
                + "saved application cannot be resolved. Nothing was started."; //$NON-NLS-1$
            break;
        case PROJECT_NOT_OPEN:
            reason = "The project named by the selected runtime-client launch configuration is " //$NON-NLS-1$
                + "not open, so its saved application cannot be resolved. Nothing was started."; //$NON-NLS-1$
            break;
        case PROJECT_MISMATCH:
            reason = "The project given is not the project of the selected runtime-client launch " //$NON-NLS-1$
                + "configuration, so the application cannot be bound. Nothing was started."; //$NON-NLS-1$
            break;
        case APPLICATION_MISSING:
            reason = "The selected runtime-client launch configuration names no application, so " //$NON-NLS-1$
                + "no saved infobase can be bound. Nothing was started."; //$NON-NLS-1$
            break;
        case APPLICATION_MANAGER_UNAVAILABLE:
            reason = "The saved applications cannot be read on this EDT runtime, so the " //$NON-NLS-1$
                + "application of the selected launch configuration cannot be bound. Nothing " //$NON-NLS-1$
                + "was started."; //$NON-NLS-1$
            break;
        case APPLICATION_NOT_FOUND:
            reason = "No saved application of the project answers the application id of the " //$NON-NLS-1$
                + "selected runtime-client launch configuration. Nothing was started."; //$NON-NLS-1$
            break;
        case APPLICATION_AMBIGUOUS:
            reason = "More than one saved application of the project answers the application id " //$NON-NLS-1$
                + "of the selected runtime-client launch configuration; the binding is not " //$NON-NLS-1$
                + "unambiguous. Nothing was started."; //$NON-NLS-1$
            break;
        case APPLICATION_NOT_INFOBASE:
            reason = "The saved application of the selected runtime-client launch configuration " //$NON-NLS-1$
                + "is not an infobase application, so it carries no infobase to bind. Nothing was " //$NON-NLS-1$
                + "started."; //$NON-NLS-1$
            break;
        case APPLICATION_MISMATCH:
            reason = "The saved application of the selected runtime-client launch configuration " //$NON-NLS-1$
                + "belongs to another project. Nothing was started."; //$NON-NLS-1$
            break;
        case APPLICATION_UNREADABLE:
            reason = "The saved applications of the project could not be read, so the application " //$NON-NLS-1$
                + "of the selected launch configuration cannot be bound. Nothing was started."; //$NON-NLS-1$
            break;
        case INFOBASE_MISSING:
            reason = "The saved application of the selected runtime-client launch configuration " //$NON-NLS-1$
                + "holds no infobase reference. Nothing was started."; //$NON-NLS-1$
            break;
        case INFOBASE_UNBOUND:
            reason = "The infobase reference of the saved application carries no usable connection " //$NON-NLS-1$
                + "string, so no manager command can be prepared from it. Nothing was started."; //$NON-NLS-1$
            break;
        case STORED_ACCESS_MODE_UNPROVEN:
            reason = "The selected runtime-client launch configuration takes the infobase access " //$NON-NLS-1$
                + "stored in the project, and the effective authentication mode of that access " //$NON-NLS-1$
                + "lives in the secured settings. This preparation does not prompt for, read or " //$NON-NLS-1$
                + "prime secured storage, so the explicit mode cannot be derived. Nothing was " //$NON-NLS-1$
                + "started."; //$NON-NLS-1$
            break;
        case SDK_PREPARATION_FAILED:
        default:
            reason = "The SDK command builder did not accept the bound infobase reference and the " //$NON-NLS-1$
                + "explicit authentication mode, so no preparation could be made. Nothing was " //$NON-NLS-1$
                + "started."; //$NON-NLS-1$
            break;
        }
        return new Binding(null, null, null, null, refusal, reason);
    }
}
