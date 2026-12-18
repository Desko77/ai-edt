/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.workbench;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.PlatformUI;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.upkeep.ReleaseOffer;

/**
 * Asks the workbench to restart to activate an update that is already in the profile, and offers
 * that choice to the user of the Updates section.
 * <p>
 * Declining the offer does not roll anything back: the profile has already been updated and the
 * running process keeps its old code until the next start. A vetoed restart - an unsaved editor,
 * most likely - leaves the same pending state.
 * </p>
 */
public final class UpdateRestart
{
    private UpdateRestart()
    {
    }

    /**
     * Restarts the workbench, on the UI thread and without waiting for it.
     */
    public static void requestRestart()
    {
        Display.getDefault().asyncExec(() -> {
            try
            {
                if (PlatformUI.isWorkbenchRunning() && !PlatformUI.getWorkbench().restart())
                {
                    // Vetoed - an unsaved editor, most likely. The profile is already updated, so
                    // the state keeps saying a restart is outstanding until one happens.
                    Activator.logWarning(
                        "The restart that would finish the AI-EDT update was refused"); //$NON-NLS-1$
                }
            }
            catch (RuntimeException e)
            {
                Activator.logError("The AI-EDT update could not restart the workbench", e); //$NON-NLS-1$
            }
        });
    }

    /**
     * Offers a restart after an install has been applied. Choosing No leaves the update installed
     * and the pending-restart state visible.
     *
     * @param shell the parent window for the question
     * @param offer the snapshot carrying the installed version awaiting a restart
     */
    public static void offerRestart(Shell shell, ReleaseOffer offer)
    {
        if (shell == null || shell.isDisposed() || offer == null)
        {
            return;
        }
        String version = offer.offered() == null ? "the new version" : offer.offered().toString(); //$NON-NLS-1$
        boolean restart = MessageDialog.openQuestion(shell, "AI-EDT update installed", //$NON-NLS-1$
            "AI-EDT " + version + " has been installed in the current EDT profile.\n\n" //$NON-NLS-1$ //$NON-NLS-2$
                + "Restart EDT now to start using it?\n\n" //$NON-NLS-1$
                + "If you choose No, the update stays installed and EDT keeps running the " //$NON-NLS-1$
                + "current version until its next start."); //$NON-NLS-1$
        if (restart)
        {
            requestRestart();
        }
    }
}
