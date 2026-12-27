/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.Locale;
import java.util.Map;

import org.eclipse.equinox.p2.metadata.Version;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

import ru.aiedt.mcp.server.toolkit.IMcpTool;
import ru.aiedt.mcp.server.upkeep.ReleaseJobs;
import ru.aiedt.mcp.server.upkeep.ReleaseOffer;
import ru.aiedt.mcp.server.upkeep.ReleaseSweep;
import ru.aiedt.mcp.server.upkeep.UpdateStatus;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.SchemaComposer;
import ru.aiedt.mcp.server.wire.ToolResult;

/**
 * Reports whether a newer build of this plugin is published on the configured update site, and asks
 * the site on demand.
 * <p>
 * Companion to {@code self_status}, which describes the running server; this one describes where
 * that server stands against its source of updates. Both are about the plugin itself rather than
 * about any project, which is why neither takes one.
 * </p>
 * <p>
 * <b>Installing needs an explicit confirmation and replaces the running IDE's own code.</b> It
 * installs the version already reported, not whatever the site holds at that moment, and refuses if
 * the address was edited in between. A restart is what completes it.
 * </p>
 * <p>
 * <b>Trust is the IDE's business, not this tool's.</b> Until releases are signed by a key this
 * plugin vouches for, p2 cannot verify what it downloads and asks through EDT's own trust prompt -
 * so an install may sit waiting for a person at the keyboard. Answering that prompt on their behalf
 * would mean silencing it for every other provisioning operation in the IDE, which is not a trade
 * this tool makes.
 * </p>
 * <p>
 * <b>The parameter is {@code action}, not {@code operation}</b>, following {@code restart_edt}. A
 * facade consumes {@code operation} as the name of the operation it is dispatching and passes the
 * rest through untouched, so a tool keyed on {@code operation} would receive the facade's own
 * routing token instead of its action and could not be reached through a facade at all.
 * </p>
 */
public class SelfUpkeepTool
    implements IMcpTool
{
    public static final String NAME = "self_upkeep"; //$NON-NLS-1$

    private static final String ACTION_STATUS = "status"; //$NON-NLS-1$

    private static final String ACTION_CHECK = "check"; //$NON-NLS-1$

    private static final String ACTION_INSTALL = "install"; //$NON-NLS-1$

    private static final String ACTION_CHECK_LOCAL = "check_local"; //$NON-NLS-1$

    private static final String ACTION_INSTALL_LOCAL = "install_local"; //$NON-NLS-1$

    private static final String ACTION_HELP = "help"; //$NON-NLS-1$

    private final ReleaseSweep sweep;

    private final ReleaseJobs jobs;

    /**
     * Uses the shared sweep and the shared background-job runner.
     */
    public SelfUpkeepTool()
    {
        this(ReleaseSweep.get(), ReleaseJobs.get());
    }

    /**
     * Seam for tests that drive a sweep and a job runner of their own.
     *
     * @param sweep the upkeep state to read and update
     * @param jobs the background runner the install starts through
     */
    SelfUpkeepTool(ReleaseSweep sweep, ReleaseJobs jobs)
    {
        this.sweep = sweep;
        this.jobs = jobs;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Whether a newer build of the AI-EDT plugin is published on the update site " //$NON-NLS-1$
            + "configured in EDT Preferences > AI-EDT > Workbench > Updates. " //$NON-NLS-1$
            + "action=status (default) reports what is already known without touching the network; " //$NON-NLS-1$
            + "action=check asks the saved site now, ignoring the daily throttle and the background " //$NON-NLS-1$
            + "lookup switch. It runs only when the saved address is accepted and no restart is " //$NON-NLS-1$
            + "pending: then it BLOCKS until the site answers or its 60-second network deadline " //$NON-NLS-1$
            + "expires. Otherwise it returns the current snapshot immediately without touching the " //$NON-NLS-1$
            + "network. " //$NON-NLS-1$
            + "action=install needs confirm=true and version=<the exact offered version>, starts a " //$NON-NLS-1$
            + "background job for that named version and returns at once with state installing - " //$NON-NLS-1$
            + "poll action=status for the outcome. " //$NON-NLS-1$
            + "The job has a 15-minute deadline that also includes any wait on EDT's own trust prompt; " //$NON-NLS-1$
            + "a deadline expiry ends in state timed_out, while a user cancel ends in state cancelled. " //$NON-NLS-1$
            + "Unless restart=false, EDT restarts when the install finishes; restart=false leaves the " //$NON-NLS-1$
            + "profile updated and the old code running until the next start. " //$NON-NLS-1$
            + "action=check_local reads only the operator-selected local p2 directory; " //$NON-NLS-1$
            + "action=install_local needs confirm=true, exact source, exact version and one-shot " //$NON-NLS-1$
            + "offerId from that local check. A new check or changed selection revokes the offer. " //$NON-NLS-1$
            + "action=help explains the settings. " //$NON-NLS-1$
            + "Until releases are signed, an install may wait on EDT's own trust prompt, which " //$NON-NLS-1$
            + "only a person at the keyboard can answer. " //$NON-NLS-1$
            + "The background lookup ships switched off, with the update site already set to " //$NON-NLS-1$
            + "https://desko77.github.io/ai-edt/: status stays dormant until a check runs, nothing is " //$NON-NLS-1$
            + "scheduled in the background, and action=check asks that saved site now."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return SchemaComposer.object()
            .stringProperty("action", //$NON-NLS-1$
                "status (default) - report what is known, no network; " //$NON-NLS-1$
                    + "check - ask the saved site now and wait for the answer, when its address is " //$NON-NLS-1$
                    + "accepted and no restart is pending; " //$NON-NLS-1$
                    + "install - start a background install of version=<the exact offered version>, " //$NON-NLS-1$
                    + "returning at once; poll status for the outcome; " //$NON-NLS-1$
                    + "check_local - read the operator-selected local directory; " //$NON-NLS-1$
                    + "install_local - confirm exact source, version and offerId; " //$NON-NLS-1$
                    + "help - what the settings mean and how to point this at a site.") //$NON-NLS-1$
            .booleanProperty("confirm", //$NON-NLS-1$
                "install only, and required: this replaces the running IDE's plugin code. " //$NON-NLS-1$
                    + "Anything but true refuses. Pair it with version=<the exact offered version>.") //$NON-NLS-1$
            .booleanProperty("restart", //$NON-NLS-1$
                "install only: restart EDT when the install finishes to activate the new " //$NON-NLS-1$
                    + "version (default true). false leaves the profile updated and the old code " //$NON-NLS-1$
                    + "running until EDT is restarted.") //$NON-NLS-1$
            .stringProperty("version", //$NON-NLS-1$
                "install only, and required there: the exact offeredVersion shown to the user. " //$NON-NLS-1$
                    + "A missing, malformed or no-longer-offered value is refused before anything " //$NON-NLS-1$
                    + "is queued.") //$NON-NLS-1$
            .stringProperty("source", //$NON-NLS-1$
                "install_local only: exact normalized local source returned by check_local; it does " //$NON-NLS-1$
                    + "not select a source.") //$NON-NLS-1$
            .stringProperty("offerId", //$NON-NLS-1$
                "install_local only: one-shot identifier returned by the latest check_local.") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String action = JsonUtils.extractStringArgument(params, "action"); //$NON-NLS-1$
        action = action == null || action.trim().isEmpty() ? ACTION_STATUS
            : action.trim().toLowerCase(Locale.ROOT);

        if (ACTION_HELP.equals(action))
        {
            return ToolResult.success().put("action", action).put("help", help()).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (ACTION_STATUS.equals(action))
        {
            return report(action, visibleOffer(), sweep.isRunning());
        }
        if (ACTION_CHECK.equals(action))
        {
            return report(action, sweep.checkNow(null), sweep.isRunning());
        }
        if (ACTION_CHECK_LOCAL.equals(action))
        {
            return localReport(action, sweep.localUpkeep().check());
        }
        if (ACTION_INSTALL.equals(action))
        {
            return install(params);
        }
        if (ACTION_INSTALL_LOCAL.equals(action))
        {
            Boolean confirmed = JsonUtils.extractBooleanArgumentNullable(params, "confirm"); //$NON-NLS-1$
            Boolean restartArg = JsonUtils.extractBooleanArgumentNullable(params, "restart"); //$NON-NLS-1$
            String source = JsonUtils.extractStringArgument(params, "source"); //$NON-NLS-1$
            String version = JsonUtils.extractStringArgument(params, "version"); //$NON-NLS-1$
            String offerId = JsonUtils.extractStringArgument(params, "offerId"); //$NON-NLS-1$
            String answer = localReport(action, sweep.localUpkeep().install(
                confirmed != null && confirmed, source, version, offerId));
            if ((restartArg == null || restartArg.booleanValue())
                && answer.contains("\"success\":true") //$NON-NLS-1$
                && answer.contains("restart required")) //$NON-NLS-1$
            {
                new RestartEdtTool().execute(Map.of("action", "restart")); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return answer;
        }
        return ToolResult.error("Unknown action '" + action //$NON-NLS-1$
            + "' - use status, check, install, check_local, install_local or help.").toJson(); //$NON-NLS-1$
    }

    private static String localReport(String action, ru.aiedt.mcp.server.upkeep.LocalUpkeepService.Result result)
    {
        ToolResult answer = result.success() ? ToolResult.success() : ToolResult.error(result.message());
        answer.put("action", action).put("source", result.source()) //$NON-NLS-1$
            .put("installedVersion", result.installedVersion()) //$NON-NLS-1$
            .put("offeredVersion", result.offeredVersion()) //$NON-NLS-1$
            .put("offerId", result.offerId()).put("message", result.message()); //$NON-NLS-1$ //$NON-NLS-2$
        String running = runningVersion();
        if (running != null)
        {
            answer.put("runningVersion", running); //$NON-NLS-1$
        }
        return answer.toJson();
    }

    /**
     * Installs the offer that is already on the table, then optionally restarts.
     * <p>
     * Confirmation is a boolean and it is required. Anything else - missing, false, or a string that
     * is not a boolean at all - is a refusal, because this replaces the running IDE's own code and a
     * caller that did not clearly say yes has not said yes. The confirmation must also name the
     * exact offered version the user saw: a missing, malformed or no-longer-offered version is
     * refused before any job is queued, and the parsed named version is what the job is asked to
     * install. {@code ReleaseSweep.installNow} keeps its own check that the approved version is still
     * the offered one.
     * </p>
     *
     * @param params the call parameters
     * @return the JSON response
     */
    private String install(Map<String, String> params)
    {
        Boolean confirmed = JsonUtils.extractBooleanArgumentNullable(params, "confirm"); //$NON-NLS-1$
        if (confirmed == null || !confirmed.booleanValue())
        {
            return ToolResult.error("Installing replaces the running IDE's own plugin code, so it " //$NON-NLS-1$
                + "needs confirm=true and version=<the exact offered version>. Call action=check " //$NON-NLS-1$
                + "first and show the user which version would be installed.").toJson(); //$NON-NLS-1$
        }
        // Read with confirm, before installNow: a value the argument cannot take must be refused
        // before the profile is changed, not after the installation has already happened.
        Boolean restartArg = JsonUtils.extractBooleanArgumentNullable(params, "restart"); //$NON-NLS-1$
        boolean restart = restartArg == null || restartArg.booleanValue();
        if (jobs.isBusy())
        {
            return ToolResult.error(UpdateStatus.launchProblem(ReleaseJobs.Launch.BUSY)).toJson();
        }
        ReleaseOffer before = sweep.ledger().current();
        if (!before.hasUpdate())
        {
            return ToolResult.error("There is nothing to install: the current state is " //$NON-NLS-1$
                + before.state().name().toLowerCase(Locale.ROOT)
                + ". Use action=check first.").toJson(); //$NON-NLS-1$
        }

        String namedVersion = JsonUtils.extractStringArgument(params, "version"); //$NON-NLS-1$
        if (namedVersion == null || namedVersion.trim().isEmpty())
        {
            return ToolResult.error("Installing needs the exact version shown to the user: pass " //$NON-NLS-1$
                + "version=<offered version> with confirm=true. Call action=status or action=check " //$NON-NLS-1$
                + "first; nothing was queued.").toJson(); //$NON-NLS-1$
        }
        String trimmedVersion = namedVersion.trim();
        Version named;
        try
        {
            named = Version.create(trimmedVersion);
        }
        catch (RuntimeException invalid)
        {
            named = null;
        }
        if (named == null)
        {
            return ToolResult.error("The version '" + trimmedVersion + "' is not a valid version " //$NON-NLS-1$
                + "string; nothing was queued. Pass the exact offered version as " //$NON-NLS-1$
                + "version=<offered version>.").toJson(); //$NON-NLS-1$
        }
        if (!named.equals(before.offered()))
        {
            return ToolResult.error("The offered version is " + before.offered() //$NON-NLS-1$
                + "; version=" + namedVersion + " is not the version shown to the user, so nothing " //$NON-NLS-1$ //$NON-NLS-2$
                + "was queued. Call action=status or action=check and confirm the exact offered version.") //$NON-NLS-1$
                .toJson();
        }

        // The install is a background job, so this call waits neither for p2 nor for the person
        // answering EDT's trust prompt: the job's own 15-minute deadline covers both. The named
        // version is passed as the approved one; ReleaseSweep.installNow keeps its own check that
        // the offer on the table still equals it when the job actually starts.
        Version approved = named;
        ReleaseJobs.Launch launch = jobs.install(approved,
            restart ? SelfUpkeepTool::restartAfterInstall : null);
        if (launch != ReleaseJobs.Launch.STARTED)
        {
            String reason = UpdateStatus.launchProblem(launch);
            return ToolResult.error(reason != null ? reason
                : "The AI-EDT update could not be started.").toJson(); //$NON-NLS-1$
        }
        return report(ACTION_INSTALL, before.installing(), sweep.isRunning());
    }

    /**
     * Restarts EDT once the background install leaves the profile waiting for a restart.
     *
     * @param result the outcome the job published
     */
    private static void restartAfterInstall(ReleaseOffer result)
    {
        if (result != null && result.state() == ReleaseOffer.State.RESTART_PENDING)
        {
            new RestartEdtTool().execute(Map.of("action", "restart")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * The state the caller should see: a job accepted a moment ago may not have reached the
     * ledger yet, and reporting the previous offer as still installable would invite a second
     * attempt.
     *
     * @return the visible snapshot, never <code>null</code>
     */
    private ReleaseOffer visibleOffer()
    {
        ReleaseOffer current = sweep.ledger().current();
        if (!jobs.isBusy())
        {
            return current;
        }
        ReleaseJobs.Kind kind = jobs.activeKind();
        if (kind == ReleaseJobs.Kind.INSTALL
            && current.state() != ReleaseOffer.State.INSTALLING)
        {
            return current.installing();
        }
        if (kind == ReleaseJobs.Kind.CHECK && current.state() != ReleaseOffer.State.CHECKING)
        {
            return current.checking();
        }
        return current;
    }

    /**
     * Renders a snapshot.
     * <p>
     * A snapshot in {@link ReleaseOffer.State#CHECK_FAILED} is answered as an error, not as a
     * success that carries the word "failed" in a field: the last attempt produced nothing to act
     * on, and a caller reading only the outcome flag must see that. This holds for every action
     * that lands here - a failed install and a failed check are both attempts that did not produce
     * an answer. Package-private so a test can hand a snapshot in without driving the sweep.
     * </p>
     *
     * @param action the action that produced it
     * @param offer the snapshot, never <code>null</code>
     * @return the JSON response
     */
    static String report(String action, ReleaseOffer offer)
    {
        return report(action, offer, ReleaseSweep.get().isRunning());
    }

    private static String report(String action, ReleaseOffer offer, boolean watcherRunning)
    {
        ToolResult result = offer.state() == ReleaseOffer.State.CHECK_FAILED
            || offer.state() == ReleaseOffer.State.CANCELLED
            || offer.state() == ReleaseOffer.State.TIMED_OUT
            ? ToolResult.error(offer.note() != null ? offer.note()
                : "The last attempt did not produce an answer.") //$NON-NLS-1$
            : ToolResult.success();
        result.put("action", action) //$NON-NLS-1$
            .put("state", offer.state().name().toLowerCase(Locale.ROOT)) //$NON-NLS-1$
            .put("updateAvailable", offer.hasUpdate()) //$NON-NLS-1$
            .put("managed", offer.managed()) //$NON-NLS-1$
            .put("watcherRunning", watcherRunning) //$NON-NLS-1$
            .put("canInstall", offer.hasUpdate()); //$NON-NLS-1$
        String runningVersion = runningVersion();
        if (runningVersion != null)
        {
            result.put("runningVersion", runningVersion); //$NON-NLS-1$
        }
        if (offer.site() != null)
        {
            result.put("site", offer.site().toString()); //$NON-NLS-1$
        }
        if (offer.installed() != null)
        {
            result.put("installedVersion", offer.installed().toString()); //$NON-NLS-1$
        }
        if (offer.offered() != null)
        {
            // Two meanings, one field in the snapshot, so they are told apart here: awaiting a
            // restart, the second version is already in the profile rather than merely on offer.
            result.put(offer.state() == ReleaseOffer.State.RESTART_PENDING ? "pendingVersion" //$NON-NLS-1$
                : "offeredVersion", offer.offered().toString()); //$NON-NLS-1$
        }
        if (offer.checkedAtMillis() > 0L)
        {
            result.put("checkedAtMillis", offer.checkedAtMillis()); //$NON-NLS-1$
        }
        if (offer.note() != null)
        {
            result.put("note", offer.note()); //$NON-NLS-1$
        }
        return result.put("nextStep", nextStep(offer.state(), offer.managed())).toJson(); //$NON-NLS-1$
    }

    /**
     * The version of the bundle this class was loaded from, qualifier included.
     * <p>
     * This is the code answering the call, not the version p2 records in the profile. A profile can
     * already hold a newer build while this process still runs the old one, and the handshake drops
     * the qualifier on purpose. Neither source is substituted here. With no bundle or no version
     * there is nothing honest to publish, so the field stays absent.
     * </p>
     *
     * @return the loaded bundle version, or <code>null</code> when it cannot be read
     */
    static String runningVersion()
    {
        Bundle bundle = FrameworkUtil.getBundle(SelfUpkeepTool.class);
        if (bundle == null || bundle.getVersion() == null)
        {
            return null;
        }
        return bundle.getVersion().toString();
    }

    /**
     * What the caller can usefully do about this state.
     * <p>
     * Keyed on the state alone so a test can walk every one of them: a state added later without a
     * hint here would otherwise answer with the fallback text and nobody would notice.
     * </p>
     *
     * @param state the state to advise on
     * @param managed whether p2 manages this installation at all
     * @return one sentence, never <code>null</code>
     */
    static String nextStep(ReleaseOffer.State state, boolean managed)
    {
        if (!managed)
        {
            return "Nothing. This copy of the plugin was not installed through p2 - a PDE launch, " //$NON-NLS-1$
                + "a dropins folder or another profile - so it cannot be updated from a site."; //$NON-NLS-1$
        }
        switch (state)
        {
            case DORMANT:
                return "The background lookup is off or no update site is set. In the shipped state " //$NON-NLS-1$
                    + "the lookup is off and the saved site is https://desko77.github.io/ai-edt/. Turn " //$NON-NLS-1$
                    + "the lookup on in EDT Preferences > AI-EDT > Workbench > Updates for scheduled " //$NON-NLS-1$
                    + "checks, or use Check for Updates there or action=check to ask the saved site now " //$NON-NLS-1$
                    + "when its address is accepted and no restart is pending. If no site is set, enter " //$NON-NLS-1$
                    + "one on that page. Whoever controls that address controls what the IDE would " //$NON-NLS-1$
                    + "install, so it should be one the user chose deliberately."; //$NON-NLS-1$
            case NO_DATA:
                return "The site has not been asked yet. Use action=check."; //$NON-NLS-1$
            case CHECKING:
                return "A check is in flight. Ask again with action=status."; //$NON-NLS-1$
            case INSTALLING:
                return "An install is in flight. Ask again with action=status."; //$NON-NLS-1$
            case UP_TO_DATE:
                return "Nothing to do - the site offers nothing newer than what is installed."; //$NON-NLS-1$
            case UPDATE_AVAILABLE:
                return "A newer build is published. Show the user which version, then call " //$NON-NLS-1$
                    + "action=install with confirm=true and version=<that exact version>. Until " //$NON-NLS-1$
                    + "releases are signed, EDT may ask the user to trust the artifacts before it " //$NON-NLS-1$
                    + "proceeds."; //$NON-NLS-1$
            case RESTART_PENDING:
                return "Restart EDT to finish an update that is already in the profile. Until " //$NON-NLS-1$
                    + "then the running code and the profile disagree, and no further check runs."; //$NON-NLS-1$
            case CHECK_FAILED:
                return "The last attempt did not produce an answer - see note. A failure is " //$NON-NLS-1$
                    + "retried sooner than the configured interval."; //$NON-NLS-1$
            case CANCELLED:
                return "The last attempt was cancelled by the user - see note. Nothing was changed. " //$NON-NLS-1$
                    + "Run action=check first; when it offers a version again, call action=install " //$NON-NLS-1$
                    + "with confirm=true and version=<that exact version>."; //$NON-NLS-1$
            case TIMED_OUT:
                return "The last attempt reached its deadline - see note. Nothing was changed. Run " //$NON-NLS-1$
                    + "action=check first; when it offers a version again, call action=install with " //$NON-NLS-1$
                    + "confirm=true and version=<that exact version>."; //$NON-NLS-1$
            default:
                return "No action defined for this state."; //$NON-NLS-1$
        }
    }

    private static String help()
    {
        return "# self_upkeep\n\n" //$NON-NLS-1$
            + "Reports this plugin against its update site. Actions: `status` (default, no " //$NON-NLS-1$
            + "network), `check` (ask the saved site now, blocking; only when its address is " //$NON-NLS-1$
            + "accepted and no restart is pending), `help`.\n\n" //$NON-NLS-1$
            + "## Settings\n\n" //$NON-NLS-1$
            + "EDT Preferences > AI-EDT > Workbench > Updates.\n\n" //$NON-NLS-1$
            + "- **Look for a newer AI-EDT on the update site** - off when shipped. While off, " //$NON-NLS-1$
            + "nothing is scheduled in the background; the Check for Updates button on that page, " //$NON-NLS-1$
            + "or action=check, still asks the saved site when its address is accepted and no " //$NON-NLS-1$
            + "restart is pending.\n" //$NON-NLS-1$
            + "- **Update site** - set when shipped to `https://desko77.github.io/ai-edt/`. Must be " //$NON-NLS-1$
            + "`https`; plain `http` is refused because the payload is executable code. A local " //$NON-NLS-1$
            + "`file:` directory is accepted only with the option below. Empty disables checks.\n" //$NON-NLS-1$
            + "- **Check every (hours)** - the wait counts from the last answer, not from IDE " //$NON-NLS-1$
            + "startup, so restarting does not produce a check each time.\n" //$NON-NLS-1$
            + "- **Accept a local directory (file:) as the update site** - off when shipped. " //$NON-NLS-1$
            + "Permits a `file:` directory for testing. A `file:` URL with a host is a network " //$NON-NLS-1$
            + "path and stays refused.\n\n" //$NON-NLS-1$
            + "## Trust\n\n" //$NON-NLS-1$
            + "Whoever controls the configured address decides what would be installed into the " //$NON-NLS-1$
            + "IDE. That is the whole security boundary; nothing else here substitutes for " //$NON-NLS-1$
            + "choosing an address you trust.\n\n" //$NON-NLS-1$
            + "## Installing\n\n" //$NON-NLS-1$
            + "`action=install` needs `confirm=true` and `version=<the exact offered version>`; a " //$NON-NLS-1$
            + "missing, malformed or no-longer-offered version is refused before anything is queued. " //$NON-NLS-1$
            + "It starts a background job for that named version - not whatever the site holds at " //$NON-NLS-1$
            + "that moment - and returns at once with state `installing`; poll `action=status` for " //$NON-NLS-1$
            + "the outcome. EDT restarts " //$NON-NLS-1$
            + "`action=check_local` reads only the operator-selected local p2 directory. `action=install_local` " //$NON-NLS-1$
            + "needs `confirm=true`, exact normalized `source`, exact `version` and one-shot `offerId` " //$NON-NLS-1$
            + "from the latest local check. A new check or changing/clearing the local selection revokes " //$NON-NLS-1$
            + "the offer. The local selection is configured separately as `mcpUpkeepLocalSource`; it " //$NON-NLS-1$
            + "does not modify the saved update site or p2 trust.\n\n" //$NON-NLS-1$
            + "when the install finishes unless `restart=false`. A check has a 60-second network " //$NON-NLS-1$
            + "deadline and the install job has a 15-minute deadline that also covers waiting on " //$NON-NLS-1$
            + "EDT's trust prompt. Until releases are signed, p2 cannot verify what it downloads " //$NON-NLS-1$
            + "and asks through EDT's own trust prompt, so an install may wait for a person.\n\n" //$NON-NLS-1$
            + "The Updates section on the Workbench tab has the same manual route: **Check for Updates** asks " //$NON-NLS-1$
            + "the saved site without the background switch when its address is accepted and no " //$NON-NLS-1$
            + "restart is pending, and **Update Now** confirms the " //$NON-NLS-1$
            + "reported version and installs it with the same deadline. A timeout ends in state " //$NON-NLS-1$
            + "`timed_out`; only a user cancel ends in `cancelled`. That prompt is why installing " //$NON-NLS-1$
            + "where somebody is looking - the status bar or Update Now - is the reliable route " //$NON-NLS-1$
            + "today; an install requested through this tool runs in the background and can still " //$NON-NLS-1$
            + "wait on a trust prompt if nobody is at the keyboard.\n\n" //$NON-NLS-1$
            + "An IDE owner who wants installs to proceed unattended can add " //$NON-NLS-1$
            + "`-Declipse.p2.unsignedPolicy=allow` to `eclipse.ini`. Note what that costs: it " //$NON-NLS-1$
            + "stops that EDT installation checking signatures on ANY provisioning operation, not " //$NON-NLS-1$
            + "just ours. It is their decision to make in their own configuration, and this " //$NON-NLS-1$
            + "plugin neither sets it nor asks for it.\n"; //$NON-NLS-1$
    }
}
