/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.upkeep;

/**
 * The wording of the Updates section, kept out of the SWT widget so the rules can be tested without
 * a display: which saved address the buttons will use, whether an unsaved field differs from it,
 * and what every state means to the person looking at the page.
 * <p>
 * All of it is derived from the saved preference, never from the text currently in the field. An
 * unsaved field is announced separately, while the action itself keeps using the saved address and
 * says so instead of silently substituting anything.
 * </p>
 */
public final class UpdateStatus
{
    private UpdateStatus()
    {
    }

    /**
     * Explains that the field holds an address that has not been saved, and names the saved one the
     * buttons will actually use.
     *
     * @param typedSite text currently in the Update site field, may be <code>null</code>
     * @param savedSite the saved update-site preference, may be <code>null</code>
     * @return the notice, or <code>null</code> when the field matches the saved address
     */
    public static String unsavedSiteNotice(String typedSite, String savedSite)
    {
        String typed = typedSite == null ? "" : typedSite.trim(); //$NON-NLS-1$
        String saved = savedSite == null ? "" : savedSite.trim(); //$NON-NLS-1$
        if (typed.equals(saved))
        {
            return null;
        }
        if (saved.isEmpty())
        {
            return "The address in the Update site field is not saved. These buttons use the saved " //$NON-NLS-1$
                + "update site, which is empty, so they are unavailable."; //$NON-NLS-1$
        }
        return "The address in the Update site field is not saved. These buttons use the saved " //$NON-NLS-1$
            + "update site: " + saved; //$NON-NLS-1$
    }

    /**
     * @param savedSite the saved update-site preference
     * @param allowLocalSite the saved local-site permission
     * @return <code>true</code> when the saved address may be consulted
     */
    public static boolean siteUsable(String savedSite, boolean allowLocalSite)
    {
        return UpkeepPolicy.examineSite(savedSite, allowLocalSite).accepted();
    }

    /**
     * Whether a manual check may start now.
     *
     * @param offer current snapshot
     * @param savedSite the saved update-site preference
     * @param allowLocalSite the saved local-site permission
     * @param busy whether an update operation is already running
     * @return <code>true</code> when the check button should be enabled
     */
    public static boolean canCheck(ReleaseOffer offer, String savedSite, boolean allowLocalSite,
        boolean busy)
    {
        if (busy || offer == null || !siteUsable(savedSite, allowLocalSite))
        {
            return false;
        }
        ReleaseOffer.State state = offer.state();
        if (state == ReleaseOffer.State.CHECKING || state == ReleaseOffer.State.INSTALLING)
        {
            return false;
        }
        return UpkeepPolicy.mayStartWork(state);
    }

    /**
     * Whether Update Now may start now: the same requirements as a check, plus a known newer version
     * to install.
     *
     * @param offer current snapshot
     * @param savedSite the saved update-site preference
     * @param allowLocalSite the saved local-site permission
     * @param busy whether an update operation is already running
     * @return <code>true</code> when the update button should be enabled
     */
    public static boolean canInstall(ReleaseOffer offer, String savedSite, boolean allowLocalSite,
        boolean busy)
    {
        return canCheck(offer, savedSite, allowLocalSite, busy) && offer.hasUpdate();
    }

    /**
     * Explains why a manual operation could not be started, or <code>null</code> when it started.
     *
     * @param launch outcome of {@link ReleaseJobs#check} or {@link ReleaseJobs#install}
     * @return the reason to show, or <code>null</code> for a started job
     */
    public static String launchProblem(ReleaseJobs.Launch launch)
    {
        if (launch == null)
        {
            return null;
        }
        if (launch == ReleaseJobs.Launch.BUSY)
        {
            return "Another AI-EDT update operation is already running. Nothing was started; " //$NON-NLS-1$
                + "wait for it to finish and try again."; //$NON-NLS-1$
        }
        if (launch == ReleaseJobs.Launch.UNAVAILABLE)
        {
            return "The AI-EDT update operation was not started: no installable update is " //$NON-NLS-1$
                + "available now or a restart is pending. Check the current state and try again."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Describes the state of the Updates section in one line.
     *
     * @param offer current snapshot
     * @param savedSite the saved update-site preference
     * @param allowLocalSite the saved local-site permission
     * @param activeKind the manual job in flight, may be <code>null</code>
     * @return text to show, never <code>null</code>
     */
    public static String describe(ReleaseOffer offer, String savedSite, boolean allowLocalSite,
        ReleaseJobs.Kind activeKind)
    {
        ReleaseOffer current = offer == null ? ReleaseOffer.dormant() : offer;

        if (activeKind == ReleaseJobs.Kind.INSTALL
            || current.state() == ReleaseOffer.State.INSTALLING)
        {
            return current.offered() == null ? "Installing the AI-EDT update..." //$NON-NLS-1$
                : "Installing AI-EDT " + current.offered() + "..."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (activeKind == ReleaseJobs.Kind.CHECK
            || current.state() == ReleaseOffer.State.CHECKING)
        {
            return "Checking for updates..."; //$NON-NLS-1$
        }
        if (current.state() == ReleaseOffer.State.RESTART_PENDING)
        {
            return "Restart required to finish installing AI-EDT " //$NON-NLS-1$
                + (current.offered() == null ? "update" : current.offered().toString()) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }

        UpkeepPolicy.SiteVerdict site = UpkeepPolicy.examineSite(savedSite, allowLocalSite);
        if (!site.configured())
        {
            return "Unavailable: no update site is saved. Enter an address and click Apply first."; //$NON-NLS-1$
        }
        if (!site.accepted())
        {
            return "Unavailable: " + site.reason(); //$NON-NLS-1$
        }
        if (!current.managed())
        {
            return "Unavailable: " //$NON-NLS-1$
                + (current.note() != null ? current.note()
                    : "this installation is not managed by p2, so it cannot be updated from a site"); //$NON-NLS-1$
        }

        switch (current.state())
        {
            case DORMANT:
            case NO_DATA:
                return "Not checked yet."; //$NON-NLS-1$
            case UP_TO_DATE:
                return "No updates are available."; //$NON-NLS-1$
            case UPDATE_AVAILABLE:
                return current.offered() == null ? "An update is available." //$NON-NLS-1$
                    : "Version " + current.offered() + " is available."; //$NON-NLS-1$ //$NON-NLS-2$
            case CANCELLED:
                return current.note() != null ? current.note() : "The update was cancelled."; //$NON-NLS-1$
            case TIMED_OUT:
                return current.note() != null ? current.note()
                    : "The update timed out."; //$NON-NLS-1$
            case CHECK_FAILED:
                return "Update failed: " //$NON-NLS-1$
                    + (current.note() != null ? current.note()
                        : "the last attempt did not produce an answer"); //$NON-NLS-1$
            case CHECKING:
            case INSTALLING:
            case RESTART_PENDING:
            default:
                return "Not checked yet."; //$NON-NLS-1$
        }
    }
}
