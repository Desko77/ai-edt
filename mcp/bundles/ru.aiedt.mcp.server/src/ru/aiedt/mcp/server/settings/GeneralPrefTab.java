/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.settings;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.equinox.p2.metadata.Version;
import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.DirectoryDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.plugin.AbstractUIPlugin;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.McpHttpEndpoint;
import ru.aiedt.mcp.server.upkeep.ReleaseJobs;
import ru.aiedt.mcp.server.upkeep.ReleaseOffer;
import ru.aiedt.mcp.server.upkeep.ReleaseSweep;
import ru.aiedt.mcp.server.upkeep.UpdateStatus;
import ru.aiedt.mcp.server.upkeep.UpkeepPolicy;
import ru.aiedt.mcp.server.workbench.UpdateRestart;

/**
 * The General tab: the port, what starts the server, where the auxiliary tools live, who may reach
 * the socket, how markers are shown, and buttons to run the server by hand.
 * <p>
 * Not a JFace page of its own - the {@link McpSettingsPage} owns it and drives its OK,
 * Restore Defaults and disposal. The fields are grouped into titled {@link Group} sections rather
 * than a flat composite divided by separator lines. Two deliberate quirks worth not "tidying":
 * Start and Restart save the whole tab before they act, because you cannot bind a port you have not
 * committed; and a plain port change does not restart a running server - only a change on the Tools
 * tab does that. The tooltips tell the user as much.
 * </p>
 */
public class GeneralPrefTab
{
    private static final int MIN_UPKEEP_INTERVAL_HOURS = 1;

    private static final int MAX_UPKEEP_INTERVAL_HOURS = 24 * 30;

    private static final int MIN_PORT = 1024;

    private static final int MAX_PORT = 65535;

    /**
     * The widest span the page offers. Fifty is far past what a machine full of EDT instances
     * needs, and small enough that a mistyped value cannot have the server walking off into ports
     * that belong to something else entirely.
     */
    private static final int MAX_PORT_SPAN = 50;

    /** How often the Updates section rereads the shared state while its page is open. */
    private static final int UPKEEP_REFRESH_MILLIS = 500;

    private static final String[] MARKER_STYLE_LABELS =
        {"All (suffix)", "First only", "Count"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private static final String[] MARKER_STYLE_VALUES = {PrefKeys.MARKERS_STYLE_SUFFIX,
        PrefKeys.MARKERS_STYLE_FIRST_MARKER, PrefKeys.MARKERS_STYLE_COUNT};

    private final IPreferenceStore store;

    /** The display this tab was built on, kept for marshalling background results back to it. */
    private final Display display;

    /** Told when a button of this tab starts (true) or stops (false) the server. */
    private java.util.function.Consumer<Boolean> serverActedOnByHand = started -> { };

    /** Server, tools, network and control sections. */
    private final Composite controlServer;

    /** Call history in memory and on disk. */
    private final Composite controlData;

    /** Navigator markers and updates. */
    private final Composite controlWorkbench;

    private final List<Image> images = new ArrayList<>();

    private Color headerGrey;

    private Font sectionFont;

    private Spinner portSpinner;

    private Spinner portSpanSpinner;

    private Button autoStartCheck;

    private Text checksFolderText;

    private Text bslLsJarText;

    private Text bslLsJavaText;

    private Text vanessaEpfText;

    private Text vanessa1cExeText;

    private Button naparnikBridgeCheck;

    private Button naparnikAllToolsCheck;

    private Button plainTextCheck;

    private Button bindAllCheck;

    private Button allowNullOriginCheck;

    private Button requireTokenCheck;

    private Text authTokenText;

    private Button showMarkersCheck;

    private Combo markerStyleCombo;

    private Button historyEnabledCheck;

    private Spinner historyDepthSpinner;

    private Spinner historyArgSpinner;

    private Spinner historyResultSpinner;

    private Button historyFileCheck;

    private Button historyRedactCheck;

    private Button historyDiskCheck;

    private Spinner historyDiskDaysSpinner;

    private Text historyDiskPathField;

    private Button upkeepEnabledCheck;

    private Text upkeepSiteText;

    private Text upkeepLocalSourceText;

    private Spinner upkeepIntervalSpinner;

    private Button upkeepNotifyCheck;

    private Button upkeepAllowLocalCheck;

    private Label upkeepStatusLabel;

    private Label upkeepSiteNoticeLabel;

    private Button checkUpdatesButton;

    private Button updateNowButton;

    private Runnable validationListener;

    private Label statusLabel;

    private Button startButton;

    private Button stopButton;

    private Button restartButton;

    /**
     * Builds the tab.
     * <p>
     * Seven sections stacked to a page the dialog had to scroll, and the page grew past the point
     * where scrolling finds anything. The tab folder above this page now names them in three
     * groups, so this builds its sections into the parent it is given - one of three composites
     * the page hands it, each its own section of the folder.
     * </p>
     *
     * @param parent the tab folder to build into
     */
    public GeneralPrefTab(Composite parent)
    {
        this.store = Activator.getDefault().getPreferenceStore();
        this.display = parent.getDisplay();

        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 5;
        layout.marginHeight = 5;
        layout.verticalSpacing = 8;

        headerGrey = new Color(parent.getDisplay(), 230, 230, 230);
        FontData baseFont = parent.getFont().getFontData()[0];
        sectionFont = new Font(parent.getDisplay(),
            new FontData(baseFont.getName(), baseFont.getHeight(), SWT.BOLD));

        controlServer = new Composite(parent, SWT.NONE);
        controlServer.setLayout(layout);
        createConnectionSection(controlServer);
        createExternalToolsSection(controlServer);
        createNetworkAndSecuritySection(controlServer);
        createServerControlSection(controlServer);

        controlData = new Composite(parent, SWT.NONE);
        controlData.setLayout(layout);
        createCallHistorySection(controlData);

        controlWorkbench = new Composite(parent, SWT.NONE);
        controlWorkbench.setLayout(layout);
        createNavigatorMarkersSection(controlWorkbench);
        createUpdatesSection(controlWorkbench);

        refreshServerStatus();
        refreshUpkeepStatus();
        scheduleUpkeepRefresh();
    }

    /**
     * Returns the tab's control.
     *
     * @return the composite
     */
    public Composite getControl()
    {
        return controlServer;
    }

    /**
     * The data section - call history in memory and on disk.
     *
     * @return the composite
     */
    public Composite getDataControl()
    {
        return controlData;
    }

    /**
     * The workbench section - markers and updates.
     *
     * @return the composite
     */
    public Composite getWorkbenchControl()
    {
        return controlWorkbench;
    }

    /**
     * Returns the port shown in the spinner, whether or not it is saved.
     *
     * @return the port
     */
    public int getPort()
    {
        return portSpinner.getSelection();
    }

    /**
     * Registers a callback fired whenever a field that can be invalid changes, so the enclosing
     * page can recheck itself as the user types instead of only when they press OK.
     *
     * @param listener the callback, or <code>null</code> to stop being told
     */
    public void setValidationListener(Runnable listener)
    {
        this.validationListener = listener;
    }

    /**
     * Checks the update site as it is currently typed, so a mistake is caught while the page is
     * open rather than at the next background check, where nobody is watching.
     * <p>
     * An empty address is not a mistake: it means no site is configured, which puts checking to
     * sleep.
     * </p>
     *
     * @return the message to show, or <code>null</code> when the address is usable
     */
    public String validateUpkeepSite()
    {
        UpkeepPolicy.SiteVerdict verdict = UpkeepPolicy.examineSite(upkeepSiteText.getText(),
            upkeepAllowLocalCheck.getSelection());
        if (!verdict.configured() || verdict.accepted())
        {
            return null;
        }
        return "Update site: " + verdict.reason(); //$NON-NLS-1$
    }

    /**
     * Writes every field to the store and publishes the token.
     * <p>
     * The checks folder is written as typed, spaces and all - unlike the five other paths, which are
     * trimmed. The marker style is written only when the combo has a selection. The token is the
     * one field that has to reach the disk before it counts, which is why this can fail.
     * </p>
     * <p>
     * An update address the policy refuses stops the save before its first write, so a caller that
     * is told what to fix finds the tab exactly as it was and not half written.
     * </p>
     *
     * @return <code>null</code> when everything was saved, otherwise what was not and why
     */
    public String performOk()
    {
        // The update address is refused before a single value is written, and not after. A refusal
        // that arrived later would already have changed the tab: the token below starts answering on
        // the socket the moment it is published, so a save told afterwards not to keep the address
        // would have put a new token in force and left every field above it rewritten.
        String upkeepRefused = validateUpkeepSite();
        if (upkeepRefused != null)
        {
            return upkeepRefused;
        }
        // The token next: it is the one field that has to reach the disk before it counts, and
        // a save that fails must leave the other fields as they were, not half applied.
        String notSaved = publishToken();
        if (notSaved != null)
        {
            return notSaved;
        }
        store.setValue(PrefKeys.PREF_PORT, portSpinner.getSelection());
        store.setValue(PrefKeys.PREF_PORT_SPAN, portSpanSpinner.getSelection());
        store.setValue(PrefKeys.PREF_AUTO_START, autoStartCheck.getSelection());
        store.setValue(PrefKeys.PREF_CHECKS_FOLDER, checksFolderText.getText());
        store.setValue(PrefKeys.PREF_BSL_LS_JAR, bslLsJarText.getText().trim());
        store.setValue(PrefKeys.PREF_BSL_LS_JAVA, bslLsJavaText.getText().trim());
        store.setValue(PrefKeys.PREF_VANESSA_EPF, vanessaEpfText.getText().trim());
        store.setValue(PrefKeys.PREF_VANESSA_1C_EXE, vanessa1cExeText.getText().trim());
        store.setValue(PrefKeys.PREF_NAPARNIK_BRIDGE_ENABLED, naparnikBridgeCheck.getSelection());
        store.setValue(PrefKeys.PREF_NAPARNIK_ALL_TOOLS_ENABLED, naparnikAllToolsCheck.getSelection());
        store.setValue(PrefKeys.PREF_PLAIN_TEXT_MODE, plainTextCheck.getSelection());
        store.setValue(PrefKeys.PREF_BIND_ALL_INTERFACES, bindAllCheck.getSelection());
        store.setValue(PrefKeys.PREF_ALLOW_NULL_ORIGIN, allowNullOriginCheck.getSelection());
        store.setValue(PrefKeys.PREF_AUTH_ENABLED, requireTokenCheck.getSelection());
        store.setValue(PrefKeys.PREF_HISTORY_ENABLED, historyEnabledCheck.getSelection());
        store.setValue(PrefKeys.PREF_HISTORY_DEPTH, historyDepthSpinner.getSelection());
        store.setValue(PrefKeys.PREF_HISTORY_ARG_CHARS, historyArgSpinner.getSelection());
        store.setValue(PrefKeys.PREF_HISTORY_RESULT_CHARS, historyResultSpinner.getSelection());
        store.setValue(PrefKeys.PREF_HISTORY_FILE_ENABLED, historyFileCheck.getSelection());
        store.setValue(PrefKeys.PREF_HISTORY_FILE_REDACT, historyRedactCheck.getSelection());
        store.setValue(PrefKeys.PREF_HISTORY_DISK_ENABLED, historyDiskCheck.getSelection());
        store.setValue(PrefKeys.PREF_HISTORY_DISK_DAYS, historyDiskDaysSpinner.getSelection());
        store.setValue(PrefKeys.PREF_HISTORY_DISK_PATH, historyDiskPathField.getText().trim());
        writeUpkeep();
        store.setValue(PrefKeys.PREF_MARKERS_SHOW_IN_NAVIGATOR, showMarkersCheck.getSelection());
        MarkerSettingsMigration.mirrorToLegacyKey(PrefKeys.PREF_MARKERS_SHOW_IN_NAVIGATOR,
            Boolean.toString(showMarkersCheck.getSelection()));

        int styleIndex = markerStyleCombo.getSelectionIndex();
        if (styleIndex >= 0 && styleIndex < MARKER_STYLE_VALUES.length)
        {
            store.setValue(PrefKeys.PREF_MARKERS_DECORATION_STYLE, MARKER_STYLE_VALUES[styleIndex]);
            MarkerSettingsMigration.mirrorToLegacyKey(PrefKeys.PREF_MARKERS_DECORATION_STYLE,
                MARKER_STYLE_VALUES[styleIndex]);
        }
        refreshUpkeepStatus();
        return null;
    }

    /**
     * Writes the five update keys.
     * <p>
     * All five move together because they are only meaningful together: writing the local-source
     * flag on its own would combine a new flag with a previously stored address and produce a
     * pairing the user never chose.
     * </p>
     * <p>
     * The address is not checked here. {@link #performOk()} refuses it at the top, before anything
     * is written, because the Start and Restart buttons on this tab call that method directly - they
     * have to commit the port before opening the socket - and reach it without passing the page's
     * own refusal. Checking in this method instead would have left everything written before it in
     * the store, which is the half-applied save the refusal exists to prevent.
     * </p>
     */
    private void writeUpkeep()
    {
        store.setValue(PrefKeys.PREF_UPKEEP_ENABLED, upkeepEnabledCheck.getSelection());
        store.setValue(PrefKeys.PREF_UPKEEP_SITE_URL, upkeepSiteText.getText().trim());
        store.setValue(PrefKeys.PREF_UPKEEP_LOCAL_SOURCE, upkeepLocalSourceText.getText().trim());
        store.setValue(PrefKeys.PREF_UPKEEP_INTERVAL_HOURS, upkeepIntervalSpinner.getSelection());
        store.setValue(PrefKeys.PREF_UPKEEP_NOTIFY_POPUP, upkeepNotifyCheck.getSelection());
        store.setValue(PrefKeys.PREF_UPKEEP_ALLOW_LOCAL_SITE, upkeepAllowLocalCheck.getSelection());
    }

    /**
     * Puts the widgets back to the shipped values. Nothing is saved until OK.
     * <p>
     * The token field is left holding what it held. It is not a setting with a shipped value: it is
     * the credential in force, and the shipped value is the empty string, which a save reads as
     * "make me a new one". Restoring it would rotate the token of every client on the next OK, with
     * nothing on the page saying so.
     * </p>
     */
    public void performDefaults()
    {
        portSpinner.setSelection(store.getDefaultInt(PrefKeys.PREF_PORT));
        portSpanSpinner.setSelection(store.getDefaultInt(PrefKeys.PREF_PORT_SPAN));
        autoStartCheck.setSelection(store.getDefaultBoolean(PrefKeys.PREF_AUTO_START));
        checksFolderText.setText(store.getDefaultString(PrefKeys.PREF_CHECKS_FOLDER));
        bslLsJarText.setText(store.getDefaultString(PrefKeys.PREF_BSL_LS_JAR));
        bslLsJavaText.setText(store.getDefaultString(PrefKeys.PREF_BSL_LS_JAVA));
        vanessaEpfText.setText(store.getDefaultString(PrefKeys.PREF_VANESSA_EPF));
        vanessa1cExeText.setText(store.getDefaultString(PrefKeys.PREF_VANESSA_1C_EXE));
        naparnikBridgeCheck.setSelection(
            store.getDefaultBoolean(PrefKeys.PREF_NAPARNIK_BRIDGE_ENABLED));
        naparnikAllToolsCheck.setSelection(
            store.getDefaultBoolean(PrefKeys.PREF_NAPARNIK_ALL_TOOLS_ENABLED));
        plainTextCheck.setSelection(store.getDefaultBoolean(PrefKeys.PREF_PLAIN_TEXT_MODE));
        bindAllCheck.setSelection(store.getDefaultBoolean(PrefKeys.PREF_BIND_ALL_INTERFACES));
        allowNullOriginCheck.setSelection(store.getDefaultBoolean(PrefKeys.PREF_ALLOW_NULL_ORIGIN));
        requireTokenCheck.setSelection(store.getDefaultBoolean(PrefKeys.PREF_AUTH_ENABLED));
        upkeepEnabledCheck.setSelection(store.getDefaultBoolean(PrefKeys.PREF_UPKEEP_ENABLED));
        upkeepSiteText.setText(store.getDefaultString(PrefKeys.PREF_UPKEEP_SITE_URL));
        upkeepLocalSourceText.setText(store.getDefaultString(PrefKeys.PREF_UPKEEP_LOCAL_SOURCE));
        upkeepIntervalSpinner.setSelection(
            store.getDefaultInt(PrefKeys.PREF_UPKEEP_INTERVAL_HOURS));
        upkeepNotifyCheck.setSelection(store.getDefaultBoolean(PrefKeys.PREF_UPKEEP_NOTIFY_POPUP));
        upkeepAllowLocalCheck.setSelection(
            store.getDefaultBoolean(PrefKeys.PREF_UPKEEP_ALLOW_LOCAL_SITE));
        historyEnabledCheck.setSelection(store.getDefaultBoolean(PrefKeys.PREF_HISTORY_ENABLED));
        historyDepthSpinner.setSelection(store.getDefaultInt(PrefKeys.PREF_HISTORY_DEPTH));
        historyArgSpinner.setSelection(store.getDefaultInt(PrefKeys.PREF_HISTORY_ARG_CHARS));
        historyResultSpinner.setSelection(store.getDefaultInt(PrefKeys.PREF_HISTORY_RESULT_CHARS));
        historyFileCheck.setSelection(store.getDefaultBoolean(PrefKeys.PREF_HISTORY_FILE_ENABLED));
        historyRedactCheck.setSelection(store.getDefaultBoolean(PrefKeys.PREF_HISTORY_FILE_REDACT));
        historyDiskCheck.setSelection(store.getDefaultBoolean(PrefKeys.PREF_HISTORY_DISK_ENABLED));
        historyDiskDaysSpinner.setSelection(store.getDefaultInt(PrefKeys.PREF_HISTORY_DISK_DAYS));
        historyDiskPathField.setText(store.getDefaultString(PrefKeys.PREF_HISTORY_DISK_PATH));
        showMarkersCheck.setSelection(
            store.getDefaultBoolean(PrefKeys.PREF_MARKERS_SHOW_IN_NAVIGATOR));
        selectMarkerStyle(store.getDefaultString(PrefKeys.PREF_MARKERS_DECORATION_STYLE));
        refreshUpkeepStatus();
    }

    /**
     * Frees the three button images. {@code Button.setImage} does not take ownership, so nothing else
     * will.
     */
    public void dispose()
    {
        for (Image image : images)
        {
            if (image != null && !image.isDisposed())
            {
                image.dispose();
            }
        }
        images.clear();
        if (headerGrey != null && !headerGrey.isDisposed())
        {
            headerGrey.dispose();
        }
        if (sectionFont != null && !sectionFont.isDisposed())
        {
            sectionFont.dispose();
        }
    }

    private void createConnectionSection(Composite parent)
    {
        Composite section = section(parent, "Connection"); //$NON-NLS-1$

        Label portLabel = new Label(section, SWT.NONE);
        portLabel.setText("MCP port:"); //$NON-NLS-1$

        portSpinner = new Spinner(section, SWT.BORDER);
        portSpinner.setMinimum(MIN_PORT);
        portSpinner.setMaximum(MAX_PORT);
        portSpinner.setSelection(store.getInt(PrefKeys.PREF_PORT));
        portSpinner.setToolTipText("The port the server listens on. A change here applies when the " //$NON-NLS-1$
            + "server next starts: it does not move a server that is already running, and it does " //$NON-NLS-1$
            + "not restart one either. A change on the Tools tab restarts a running server, and so " //$NON-NLS-1$
            + "does the Restart button below."); //$NON-NLS-1$
        spacer(section);

        Label spanLabel = new Label(section, SWT.NONE);
        spanLabel.setText("Ports to try:"); //$NON-NLS-1$

        portSpanSpinner = new Spinner(section, SWT.BORDER);
        portSpanSpinner.setMinimum(1);
        portSpanSpinner.setMaximum(MAX_PORT_SPAN);
        portSpanSpinner.setSelection(store.getInt(PrefKeys.PREF_PORT_SPAN));
        portSpanSpinner.setToolTipText("Consecutive ports from the one above. The server takes the " //$NON-NLS-1$
            + "first free one, so a second EDT on this machine starts without anybody editing a " //$NON-NLS-1$
            + "port. Set it to 1 to use only the port above - which is what you want if a client " //$NON-NLS-1$
            + "config has the port written into it."); //$NON-NLS-1$
        spacer(section);

        autoStartCheck = new Button(section, SWT.CHECK);
        autoStartCheck.setText("Start the server when EDT opens"); //$NON-NLS-1$
        autoStartCheck.setLayoutData(span(section, 3));
        autoStartCheck.setSelection(store.getBoolean(PrefKeys.PREF_AUTO_START));
    }

    /**
     * How much of each tool call is remembered.
     * <p>
     * The two character counts are worth spelling out on the page rather than leaving to a tooltip:
     * they are the difference between a history that says which tools ran and one that shows what
     * they answered, and the shipped values are set for the first of those.
     * </p>
     */
    private void createCallHistorySection(Composite parent)
    {
        Composite section = section(parent, "Call history"); //$NON-NLS-1$

        historyEnabledCheck = new Button(section, SWT.CHECK);
        historyEnabledCheck.setText("Record tool calls"); //$NON-NLS-1$
        historyEnabledCheck.setLayoutData(span(section, 3));
        historyEnabledCheck.setSelection(store.getBoolean(PrefKeys.PREF_HISTORY_ENABLED));

        historyDepthSpinner = historyRow(section, "Calls kept:", PrefKeys.PREF_HISTORY_DEPTH, //$NON-NLS-1$
            1, PrefKeys.MAX_HISTORY_DEPTH);
        historyArgSpinner = historyRow(section, "Characters of the request kept:", //$NON-NLS-1$
            PrefKeys.PREF_HISTORY_ARG_CHARS, 0, PrefKeys.MAX_HISTORY_CHARS);
        historyResultSpinner = historyRow(section, "Characters of the response kept:", //$NON-NLS-1$
            PrefKeys.PREF_HISTORY_RESULT_CHARS, 0, PrefKeys.MAX_HISTORY_CHARS);

        // Said here rather than left to be discovered in the history window: the three numbers above
        // are bounded by their product, so a deep buffer with long extents gets less than it asked.
        Label budgetNote = new Label(section, SWT.WRAP);
        budgetNote.setText("The buffer as a whole is bounded: character counts that do not fit " //$NON-NLS-1$
            + "alongside the chosen number of calls are scaled down. The counts in force are shown " //$NON-NLS-1$
            + "in the Call history window."); //$NON-NLS-1$
        budgetNote.setLayoutData(span(section, 3));

        createHistoryOnDiskGroup(parent);
    }

    /**
     * What the history keeps on disk, in one group of its own.
     * <p>
     * Read top to bottom the page now says how much is held in memory and then what is held on disk
     * and for how long, which is the order the two questions are actually asked in. The masking
     * switch belongs here rather than among the buffer settings: it is about what reaches a file.
     * </p>
     */
    private void createHistoryOnDiskGroup(Composite parent)
    {
        Composite section = section(parent, "Call history on disk"); //$NON-NLS-1$

        historyDiskCheck = new Button(section, SWT.CHECK);
        historyDiskCheck.setText("Keep the full text of each call, so the window can show it whole"); //$NON-NLS-1$
        historyDiskCheck.setLayoutData(span(section, 3));
        historyDiskCheck.setSelection(store.getBoolean(PrefKeys.PREF_HISTORY_DISK_ENABLED));

        historyDiskDaysSpinner = historyRow(section, "Days to keep (0: until the size limit):", //$NON-NLS-1$
            PrefKeys.PREF_HISTORY_DISK_DAYS, 0, PrefKeys.MAX_HISTORY_DISK_DAYS);

        Label pathLabel = new Label(section, SWT.NONE);
        pathLabel.setText("Folder:"); //$NON-NLS-1$
        historyDiskPathField = new Text(section, SWT.BORDER);
        historyDiskPathField.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        historyDiskPathField.setText(store.getString(PrefKeys.PREF_HISTORY_DISK_PATH));
        historyDiskPathField.setToolTipText("An absolute path. Empty: the plugin's own folder. " //$NON-NLS-1$
            + "A folder that cannot be written to is refused and the previous one keeps being used."); //$NON-NLS-1$
        Button browse = new Button(section, SWT.PUSH);
        browse.setText("Browse..."); //$NON-NLS-1$
        browse.addListener(SWT.Selection, event -> {
            DirectoryDialog chooser = new DirectoryDialog(historyDiskPathField.getShell());
            chooser.setText("Call history folder"); //$NON-NLS-1$
            String chosen = chooser.open();
            if (chosen != null)
            {
                historyDiskPathField.setText(chosen);
            }
        });

        historyFileCheck = new Button(section, SWT.CHECK);
        historyFileCheck.setText("Also append every call to a journal file"); //$NON-NLS-1$
        historyFileCheck.setLayoutData(span(section, 3));
        historyFileCheck.setSelection(store.getBoolean(PrefKeys.PREF_HISTORY_FILE_ENABLED));

        historyRedactCheck = new Button(section, SWT.CHECK);
        historyRedactCheck.setText("Mask personal data in what is written to disk"); //$NON-NLS-1$
        historyRedactCheck.setLayoutData(span(section, 3));
        historyRedactCheck.setSelection(store.getBoolean(PrefKeys.PREF_HISTORY_FILE_REDACT));

        Label note = new Label(section, SWT.WRAP);
        note.setText("Nothing is written here while \"Record tool calls\" is off. Changing the " //$NON-NLS-1$
            + "folder does not move what was already written: calls recorded before the change keep " //$NON-NLS-1$
            + "only their shortened copy in the window."); //$NON-NLS-1$
        note.setLayoutData(span(section, 3));
    }

    /**
     * One labelled number in the history section.
     *
     * @param section the section body
     * @param label what the number means
     * @param key the preference to read
     * @param min lowest offered
     * @param max highest offered
     * @return the spinner, so it can be written back and reset
     */
    private Spinner historyRow(Composite section, String label, String key, int min, int max)
    {
        Label caption = new Label(section, SWT.NONE);
        caption.setText(label);

        Spinner spinner = new Spinner(section, SWT.BORDER);
        spinner.setMinimum(min);
        spinner.setMaximum(max);
        spinner.setSelection(store.getInt(key));
        spacer(section);
        return spinner;
    }

    private void createExternalToolsSection(Composite parent)
    {
        Composite section = section(parent, "External tools"); //$NON-NLS-1$

        checksFolderText = pathRow(section, "Check docs folder:", null, PrefKeys.PREF_CHECKS_FOLDER); //$NON-NLS-1$
        addFolderBrowse(section, checksFolderText, "Select check descriptions folder"); //$NON-NLS-1$

        bslLsJarText = pathRow(section, "BSL Language Server jar (code_review):", //$NON-NLS-1$
            "Path to bsl-language-server-<ver>-exec.jar " //$NON-NLS-1$
                + "(github.com/1c-syntax/bsl-language-server). Empty = code_review disabled.", //$NON-NLS-1$
            PrefKeys.PREF_BSL_LS_JAR);
        addFileBrowse(section, bslLsJarText, "Select bsl-language-server -exec.jar", //$NON-NLS-1$
            new String[]{"*.jar"}); //$NON-NLS-1$

        bslLsJavaText = pathRow(section, "BSL Language Server Java (optional):", //$NON-NLS-1$
            "Path to a java(.exe) for BSL-LS. Empty = EDT's JRE (Java 17). Set a Java 21+ here if you " //$NON-NLS-1$
                + "use BSL-LS 1.0.0+ (which requires Java 21).", //$NON-NLS-1$
            PrefKeys.PREF_BSL_LS_JAVA);
        addFileBrowse(section, bslLsJavaText, "Select java executable (Java 21+ for BSL-LS 1.0.0+)", null); //$NON-NLS-1$

        vanessaEpfText = pathRow(section, "Vanessa Automation .epf (vanessa):", //$NON-NLS-1$
            "Path to vanessa-automation.epf (github.com/Pr-Mex/vanessa-automation). " //$NON-NLS-1$
                + "Empty = vanessa disabled.", //$NON-NLS-1$
            PrefKeys.PREF_VANESSA_EPF);
        addFileBrowse(section, vanessaEpfText, "Select vanessa-automation.epf", new String[]{"*.epf"}); //$NON-NLS-1$ //$NON-NLS-2$

        vanessa1cExeText = pathRow(section, "1C thick client for vanessa (1cv8.exe):", //$NON-NLS-1$
            "Path to the 1C thick client 1cv8.exe used to play Vanessa scenarios (the THICK client, " //$NON-NLS-1$
                + "not the thin 1cv8c.exe). Empty = vanessa disabled.", //$NON-NLS-1$
            PrefKeys.PREF_VANESSA_1C_EXE);
        addFileBrowse(section, vanessa1cExeText, "Select 1cv8.exe (thick client)", new String[]{"*.exe"}); //$NON-NLS-1$ //$NON-NLS-2$

        naparnikBridgeCheck = new Button(section, SWT.CHECK);
        naparnikBridgeCheck.setText("Enable the 1C:Naparnik bridge (naparnik)"); //$NON-NLS-1$
        naparnikBridgeCheck.setLayoutData(span(section, 3));
        naparnikBridgeCheck.setToolTipText("Off by default. status still reports whether 1C:Naparnik " //$NON-NLS-1$
            + "is installed. probe=true starts the Naparnik UI bundle and creates its injector. " //$NON-NLS-1$
            + "A question sent through the bridge, and whatever Naparnik's tools read, leaves the " //$NON-NLS-1$
            + "IDE for the 1C:Naparnik service. Read-only presets disable the tool."); //$NON-NLS-1$
        naparnikBridgeCheck.setSelection(store.getBoolean(PrefKeys.PREF_NAPARNIK_BRIDGE_ENABLED));

        naparnikAllToolsCheck = new Button(section, SWT.CHECK);
        naparnikAllToolsCheck.setText(
            "1C:Naparnik may change metadata, write files and execute code in EDT"); //$NON-NLS-1$
        naparnikAllToolsCheck.setLayoutData(span(section, 3));
        naparnikAllToolsCheck.setToolTipText("Off by default (mcpNaparnikAllToolsEnabled). Off, a " //$NON-NLS-1$
            + "question allows only Naparnik's read tools. On, the question is sent with no tool " //$NON-NLS-1$
            + "filter, so Naparnik may change metadata, write files and execute code in EDT. " //$NON-NLS-1$
            + "Read-only presets disable naparnik either way. The bridge switch above has to be " //$NON-NLS-1$
            + "on as well."); //$NON-NLS-1$
        naparnikAllToolsCheck.setSelection(
            store.getBoolean(PrefKeys.PREF_NAPARNIK_ALL_TOOLS_ENABLED));
    }

    private void createUpdatesSection(Composite parent)
    {
        Composite section = section(parent, "Updates"); //$NON-NLS-1$

        upkeepEnabledCheck = new Button(section, SWT.CHECK);
        upkeepEnabledCheck.setText("Look for a newer AI-EDT on the update site"); //$NON-NLS-1$
        upkeepEnabledCheck.setLayoutData(span(section, 3));
        upkeepEnabledCheck.setToolTipText("On by default. Checks for new versions using the interval below. " //$NON-NLS-1$
            + "Turning this off does not disable manual checks. Installation requires confirmation."); //$NON-NLS-1$
        upkeepEnabledCheck.setSelection(store.getBoolean(PrefKeys.PREF_UPKEEP_ENABLED));

        // The two inputs that can be wrong together tell the page to recheck as they change: an
        // address is refused or accepted depending on the checkbox below, so either one moving has
        // to re-run the same verdict.
        upkeepSiteText = pathRow(section, "Update site:", //$NON-NLS-1$
            "A p2 update site, the same kind of address you would paste into Help > Install New " //$NON-NLS-1$
                + "Software. Empty = no checks can run. Whoever controls this address runs code " //$NON-NLS-1$
                + "in your IDE, so https is required; a local file: directory is accepted only " //$NON-NLS-1$
                + "with the option below.", //$NON-NLS-1$
            PrefKeys.PREF_UPKEEP_SITE_URL);
        upkeepSiteText.addModifyListener(e -> {
            fireValidation();
            refreshUpkeepStatus();
        });
        spacer(section);
        upkeepLocalSourceText = pathRow(section, "Local update source:", //$NON-NLS-1$
            "One absolute local p2 repository directory used only by action=check_local and " //$NON-NLS-1$
                + "action=install_local. Empty disables this route. This is separate from the saved site.", //$NON-NLS-1$
            PrefKeys.PREF_UPKEEP_LOCAL_SOURCE);
        spacer(section);

        Label intervalLabel = new Label(section, SWT.NONE);
        intervalLabel.setText("Check every (hours):"); //$NON-NLS-1$

        upkeepIntervalSpinner = new Spinner(section, SWT.BORDER);
        upkeepIntervalSpinner.setMinimum(MIN_UPKEEP_INTERVAL_HOURS);
        upkeepIntervalSpinner.setMaximum(MAX_UPKEEP_INTERVAL_HOURS);
        upkeepIntervalSpinner.setSelection(store.getInt(PrefKeys.PREF_UPKEEP_INTERVAL_HOURS));
        spacer(section);

        upkeepNotifyCheck = new Button(section, SWT.CHECK);
        upkeepNotifyCheck.setText("Show a notice when a newer version is found"); //$NON-NLS-1$
        upkeepNotifyCheck.setLayoutData(span(section, 3));
        upkeepNotifyCheck.setToolTipText("A small notice that does not take focus and disappears by " //$NON-NLS-1$
            + "itself, shown once per version. Turn it off to keep checking quietly."); //$NON-NLS-1$
        upkeepNotifyCheck.setSelection(store.getBoolean(PrefKeys.PREF_UPKEEP_NOTIFY_POPUP));

        upkeepAllowLocalCheck = new Button(section, SWT.CHECK);
        upkeepAllowLocalCheck.setText("Accept a local directory (file:) as the update site"); //$NON-NLS-1$
        upkeepAllowLocalCheck.setLayoutData(span(section, 3));
        upkeepAllowLocalCheck.setToolTipText("For testing against a locally built repository. A file " //$NON-NLS-1$
            + "URL naming a host is a network share, not a local directory, and stays refused."); //$NON-NLS-1$
        upkeepAllowLocalCheck.setSelection(store.getBoolean(PrefKeys.PREF_UPKEEP_ALLOW_LOCAL_SITE));
        upkeepAllowLocalCheck.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> {
            fireValidation();
            refreshUpkeepStatus();
        }));

        upkeepSiteNoticeLabel = new Label(section, SWT.WRAP);
        upkeepSiteNoticeLabel.setLayoutData(span(section, 3));
        upkeepSiteNoticeLabel.setText(""); //$NON-NLS-1$

        upkeepStatusLabel = new Label(section, SWT.WRAP);
        upkeepStatusLabel.setLayoutData(span(section, 3));
        upkeepStatusLabel.setText(""); //$NON-NLS-1$

        Composite upkeepButtons = new Composite(section, SWT.NONE);
        GridLayout upkeepButtonsLayout = new GridLayout(2, false);
        upkeepButtonsLayout.marginWidth = 0;
        upkeepButtonsLayout.marginHeight = 0;
        upkeepButtons.setLayout(upkeepButtonsLayout);
        upkeepButtons.setLayoutData(span(section, 3));

        checkUpdatesButton = new Button(upkeepButtons, SWT.PUSH);
        checkUpdatesButton.setText("Check for Updates"); //$NON-NLS-1$
        checkUpdatesButton.setToolTipText("Ask the saved update site now, when its saved address " //$NON-NLS-1$
            + "is accepted and no restart is pending. This works whether or not the background " //$NON-NLS-1$
            + "lookup above is on. Uses the saved address, not text typed in the field until Apply."); //$NON-NLS-1$
        checkUpdatesButton.addSelectionListener(
            SelectionListener.widgetSelectedAdapter(e -> checkForUpdates()));

        updateNowButton = new Button(upkeepButtons, SWT.PUSH);
        updateNowButton.setText("Update Now"); //$NON-NLS-1$
        updateNowButton.setToolTipText("Install the version the last check found, after you " //$NON-NLS-1$
            + "confirm its exact version. Uses the saved update site."); //$NON-NLS-1$
        updateNowButton.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> updateNow()));
    }

    /**
     * Starts a manual check as a background job. The saved address is used, never the possibly
     * unsaved text in the field; the notice line says so when they differ.
     */
    private void checkForUpdates()
    {
        ReleaseJobs.Launch launch = ReleaseJobs.get().check(this::afterCheck);
        refreshUpkeepStatus();
        reportLaunchRefusal("Check for Updates", launch); //$NON-NLS-1$
    }

    private void afterCheck(ReleaseOffer result)
    {
        runOnUi(this::refreshUpkeepStatus);
    }

    /**
     * Confirms the exact version with the user, then installs it as a background job.
     */
    private void updateNow()
    {
        ReleaseOffer offer = ReleaseSweep.get().ledger().current();
        if (offer == null || !offer.hasUpdate() || offer.offered() == null)
        {
            refreshUpkeepStatus();
            return;
        }
        final Version approved = offer.offered();
        String savedSite = store.getString(PrefKeys.PREF_UPKEEP_SITE_URL);
        String site = offer.site() != null ? offer.site().toString() : savedSite;
        String message = "Install AI-EDT " + approved + " from " + site + "?\n\n" //$NON-NLS-1$ //$NON-NLS-2$
            + "This replaces the plugin code in the current EDT profile. EDT may ask you to " //$NON-NLS-1$
            + "trust the update. You will be offered a restart afterwards."; //$NON-NLS-1$
        String notice = UpdateStatus.unsavedSiteNotice(upkeepSiteText.getText(), savedSite);
        if (notice != null)
        {
            message += "\n\n" + notice; //$NON-NLS-1$
        }
        boolean confirmed = MessageDialog.openConfirm(controlWorkbench.getShell(),
            "Install AI-EDT " + approved, message); //$NON-NLS-1$
        if (!confirmed)
        {
            // Nothing was started and nothing changes; the offer stays on the table.
            refreshUpkeepStatus();
            return;
        }
        ReleaseJobs.Launch launch = ReleaseJobs.get().install(approved, this::afterInstall);
        refreshUpkeepStatus();
        reportLaunchRefusal("AI-EDT update not started", launch); //$NON-NLS-1$
    }

    private void reportLaunchRefusal(String title, ReleaseJobs.Launch launch)
    {
        String reason = UpdateStatus.launchProblem(launch);
        if (reason == null)
        {
            return;
        }
        if (display != null && !display.isDisposed())
        {
            MessageDialog.openWarning(controlWorkbench.getShell(), title, reason);
        }
    }

    private void afterInstall(ReleaseOffer result)
    {
        runOnUi(() -> {
            refreshUpkeepStatus();
            if (result != null && result.state() == ReleaseOffer.State.RESTART_PENDING)
            {
                UpdateRestart.offerRestart(controlWorkbench.getShell(), result);
            }
        });
    }

    private void runOnUi(Runnable action)
    {
        if (display == null)
        {
            return;
        }
        try
        {
            display.asyncExec(() -> {
                if (controlWorkbench != null && !controlWorkbench.isDisposed())
                {
                    action.run();
                }
            });
        }
        catch (SWTException e)
        {
            // The page's display went away between the job finishing and this dispatch.
            Activator.logDebug("upkeep: result could not be delivered because the display is gone"); //$NON-NLS-1$
        }
    }

    /**
     * Repaints the Updates status line, unsaved-address notice and button enablement from the
     * shared ledger.
     */
    private void refreshUpkeepStatus()
    {
        if (upkeepStatusLabel == null || upkeepStatusLabel.isDisposed()
            || upkeepSiteNoticeLabel == null || upkeepSiteNoticeLabel.isDisposed()
            || checkUpdatesButton == null || checkUpdatesButton.isDisposed()
            || updateNowButton == null || updateNowButton.isDisposed())
        {
            return;
        }
        String savedSite = store.getString(PrefKeys.PREF_UPKEEP_SITE_URL);
        boolean allowLocal = store.getBoolean(PrefKeys.PREF_UPKEEP_ALLOW_LOCAL_SITE);
        ReleaseOffer offer = ReleaseSweep.get().ledger().current();
        boolean busy = ReleaseJobs.get().isBusy() || ReleaseSweep.get().ledger().busy();
        upkeepStatusLabel.setText(UpdateStatus.describe(offer, savedSite, allowLocal,
            ReleaseJobs.get().activeKind()));
        String notice = UpdateStatus.unsavedSiteNotice(upkeepSiteText.getText(), savedSite);
        upkeepSiteNoticeLabel.setText(notice == null ? "" : notice); //$NON-NLS-1$
        upkeepSiteNoticeLabel.setVisible(notice != null);
        checkUpdatesButton.setEnabled(
            UpdateStatus.canCheck(offer, savedSite, allowLocal, busy));
        updateNowButton.setEnabled(
            UpdateStatus.canInstall(offer, savedSite, allowLocal, busy));
    }

    private void scheduleUpkeepRefresh()
    {
        if (controlWorkbench == null || controlWorkbench.isDisposed() || display == null
            || display.isDisposed())
        {
            return;
        }
        display.timerExec(UPKEEP_REFRESH_MILLIS, () -> {
            if (controlWorkbench == null || controlWorkbench.isDisposed())
            {
                return;
            }
            refreshUpkeepStatus();
            scheduleUpkeepRefresh();
        });
    }

    private void fireValidation()
    {
        if (validationListener != null)
        {
            validationListener.run();
        }
    }

    private void createNetworkAndSecuritySection(Composite parent)
    {
        Composite section = section(parent, "Network & security"); //$NON-NLS-1$

        plainTextCheck = new Button(section, SWT.CHECK);
        plainTextCheck.setText("Plain-text responses (for Cursor)"); //$NON-NLS-1$
        plainTextCheck.setLayoutData(span(section, 3));
        plainTextCheck.setToolTipText("When enabled, returns results as plain text instead of embedded " //$NON-NLS-1$
            + "resources. Enable this if your AI client (e.g., Cursor) doesn't support MCP resources."); //$NON-NLS-1$
        plainTextCheck.setSelection(store.getBoolean(PrefKeys.PREF_PLAIN_TEXT_MODE));

        bindAllCheck = new Button(section, SWT.CHECK);
        bindAllCheck.setText("Listen on all network interfaces (not only localhost)"); //$NON-NLS-1$
        bindAllCheck.setLayoutData(span(section, 3));
        bindAllCheck.setToolTipText("OFF by default: the server listens on 127.0.0.1 and is reachable " //$NON-NLS-1$
            + "only from this machine. Turn this on and any host that can route here can call the tools " //$NON-NLS-1$
            + "- which read and write the infobase and the sources. Only do it together with a bearer " //$NON-NLS-1$
            + "token below. Restart the server after changing."); //$NON-NLS-1$
        bindAllCheck.setSelection(store.getBoolean(PrefKeys.PREF_BIND_ALL_INTERFACES));

        allowNullOriginCheck = new Button(section, SWT.CHECK);
        allowNullOriginCheck.setText("Accept browser pages without an origin (Origin: null)"); //$NON-NLS-1$
        allowNullOriginCheck.setLayoutData(span(section, 3));
        allowNullOriginCheck.setToolTipText("OFF by default. A page opened from a local file sends " //$NON-NLS-1$
            + "'Origin: null' - and so does a sandboxed frame that any web site can create. Turn this " //$NON-NLS-1$
            + "on only while using a page from a file. Pages served from localhost, 127.0.0.1, [::1] " //$NON-NLS-1$
            + "and VS Code webviews are accepted without it."); //$NON-NLS-1$
        allowNullOriginCheck.setSelection(store.getBoolean(PrefKeys.PREF_ALLOW_NULL_ORIGIN));

        requireTokenCheck = new Button(section, SWT.CHECK);
        requireTokenCheck.setText("Require bearer token"); //$NON-NLS-1$
        requireTokenCheck.setLayoutData(span(section, 3));
        requireTokenCheck.setToolTipText("OFF by default: a server listening on localhost only answers " //$NON-NLS-1$
            + "requests without a token. On, every request to /mcp carries the token below and " //$NON-NLS-1$
            + "a request without it gets 401. A server listening on all interfaces demands the token " //$NON-NLS-1$
            + "whatever this says. Takes effect on Apply, on the next request."); //$NON-NLS-1$
        requireTokenCheck.setSelection(store.getBoolean(PrefKeys.PREF_AUTH_ENABLED));

        Label tokenNote = new Label(section, SWT.WRAP);
        tokenNote.setText("With the token required, every MCP client sends 'Authorization: Bearer <token>'. " //$NON-NLS-1$
            + "The token below is the only place it is shown: copy it into each client's configuration. " //$NON-NLS-1$
            + "Apply with the field empty and a new token is generated. A changed token takes effect " //$NON-NLS-1$
            + "on the next request."); //$NON-NLS-1$
        tokenNote.setLayoutData(span(section, 3));

        Label tokenLabel = new Label(section, SWT.NONE);
        tokenLabel.setText("Bearer token:"); //$NON-NLS-1$

        authTokenText = new Text(section, SWT.BORDER);
        authTokenText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        authTokenText.setText(store.getString(PrefKeys.PREF_AUTH_TOKEN));

        Button generateButton = new Button(section, SWT.PUSH);
        generateButton.setText("Generate"); //$NON-NLS-1$
        generateButton.setToolTipText("Put a fresh random 256-bit token into the field. It takes effect on Apply."); //$NON-NLS-1$
        generateButton.addSelectionListener(SelectionListener.widgetSelectedAdapter(
            e -> authTokenText.setText(McpAuth.generateToken())));
    }

    /**
     * Saves the token and makes it the active one.
     * <p>
     * An empty field means a new token. The field shows what is in force afterwards: the new
     * token when it was saved, the previous one when it was not.
     * </p>
     *
     * @return <code>null</code> when the token in the field is active, otherwise why the previous
     *         one still is
     */
    private String publishToken()
    {
        String refusal = McpAuth.publish(authTokenText.getText());
        authTokenText.setText(store.getString(PrefKeys.PREF_AUTH_TOKEN));
        return refusal;
    }

    private void createNavigatorMarkersSection(Composite parent)
    {
        Composite section = section(parent, "Navigator markers"); //$NON-NLS-1$

        showMarkersCheck = new Button(section, SWT.CHECK);
        showMarkersCheck.setText("Decorate Navigator items with markers"); //$NON-NLS-1$
        showMarkersCheck.setLayoutData(span(section, 3));
        showMarkersCheck.setSelection(store.getBoolean(PrefKeys.PREF_MARKERS_SHOW_IN_NAVIGATOR));

        Label styleLabel = new Label(section, SWT.NONE);
        styleLabel.setText("Decoration style:"); //$NON-NLS-1$

        markerStyleCombo = new Combo(section, SWT.READ_ONLY);
        markerStyleCombo.setItems(MARKER_STYLE_LABELS);
        selectMarkerStyle(store.getString(PrefKeys.PREF_MARKERS_DECORATION_STYLE));
        spacer(section);
    }

    private void createServerControlSection(Composite parent)
    {
        Composite section = section(parent, "Server control"); //$NON-NLS-1$

        Composite panel = new Composite(section, SWT.NONE);
        GridLayout panelLayout = new GridLayout(4, false);
        panelLayout.marginWidth = 0;
        panelLayout.marginHeight = 0;
        panel.setLayout(panelLayout);
        panel.setLayoutData(span(section, 3));

        Label statusCaption = new Label(panel, SWT.NONE);
        statusCaption.setText("State:"); //$NON-NLS-1$
        statusLabel = new Label(panel, SWT.NONE);
        statusLabel.setLayoutData(span(panel, 3));

        startButton = controlButton(panel, "Start", "icons/server_start.png"); //$NON-NLS-1$ //$NON-NLS-2$
        startButton.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> startServer()));
        stopButton = controlButton(panel, "Stop", "icons/server_stop.png"); //$NON-NLS-1$ //$NON-NLS-2$
        stopButton.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> stopServer()));
        restartButton = controlButton(panel, "Restart", "icons/server_restart.png"); //$NON-NLS-1$ //$NON-NLS-2$
        restartButton.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> restartServer()));

        new Label(panel, SWT.NONE);

        Label endpointLabel = new Label(panel, SWT.NONE);
        endpointLabel.setText("Address: http://localhost:<port>/mcp"); //$NON-NLS-1$
        GridData endpointData = new GridData();
        endpointData.horizontalSpan = 4;
        endpointLabel.setLayoutData(endpointData);
    }

    private void startServer()
    {
        McpHttpEndpoint server = Activator.getDefault().getMcpServer();
        if (server == null)
        {
            return;
        }
        // Save first: the socket cannot open on a port that has not been committed.
        String notSaved = performOk();
        if (notSaved != null)
        {
            // The token in the field is not the one in force; starting now would let the user
            // believe it is.
            MessageDialog.openError(controlServer.getShell(), "Start Failed", notSaved); //$NON-NLS-1$
            return;
        }
        try
        {
            server.start(portSpinner.getSelection());
            serverActedOnByHand.accept(Boolean.TRUE);
        }
        catch (IOException e)
        {
            Activator.logError("The endpoint could not be started", e); //$NON-NLS-1$
            MessageDialog.openError(controlServer.getShell(), "Start Failed", //$NON-NLS-1$
                "Failed to start MCP Server: " + e.getMessage()); //$NON-NLS-1$
        }
        refreshServerStatus();
    }

    /**
     * Names who is told when a button of this tab starts or stops the server.
     *
     * @param listener receives <code>true</code> after a start or restart that succeeded and
     *     <code>false</code> after a stop
     */
    void whenServerIsActedOnByHand(java.util.function.Consumer<Boolean> listener)
    {
        serverActedOnByHand = listener == null ? started -> { } : listener;
    }

    private void stopServer()
    {
        McpHttpEndpoint server = Activator.getDefault().getMcpServer();
        if (server == null)
        {
            return;
        }
        server.stop();
        serverActedOnByHand.accept(Boolean.FALSE);
        refreshServerStatus();
    }

    private void restartServer()
    {
        McpHttpEndpoint server = Activator.getDefault().getMcpServer();
        if (server == null)
        {
            return;
        }
        String notSaved = performOk();
        if (notSaved != null)
        {
            MessageDialog.openError(controlServer.getShell(), "Restart Failed", notSaved); //$NON-NLS-1$
            return;
        }
        try
        {
            server.restart(portSpinner.getSelection());
            serverActedOnByHand.accept(Boolean.TRUE);
        }
        catch (IOException e)
        {
            Activator.logError("The endpoint could not be restarted", e); //$NON-NLS-1$
            MessageDialog.openError(controlServer.getShell(), "Restart Failed", //$NON-NLS-1$
                "Failed to restart MCP Server: " + e.getMessage()); //$NON-NLS-1$
        }
        refreshServerStatus();
    }

    /**
     * Repaints the status line and re-enables the buttons for the current server state. Called after
     * every click; not on a timer, so a server started elsewhere leaves this stale until the next
     * click - which is the intended behaviour.
     */
    private void refreshServerStatus()
    {
        McpHttpEndpoint server = Activator.getDefault().getMcpServer();
        boolean running = server != null && server.isRunning();

        if (running)
        {
            statusLabel.setText("Listening on :" + server.getPort()); //$NON-NLS-1$
            statusLabel.setForeground(controlServer.getDisplay().getSystemColor(SWT.COLOR_DARK_GREEN));
        }
        else
        {
            statusLabel.setText("Not running"); //$NON-NLS-1$
            statusLabel.setForeground(controlServer.getDisplay().getSystemColor(SWT.COLOR_DARK_RED));
        }

        startButton.setEnabled(!running);
        stopButton.setEnabled(running);
        restartButton.setEnabled(running);
    }

    /**
     * Builds a titled section the fields are laid out inside. Uses an SWT forms {@link Section} with an
     * emerald title bar - the AI-EDT accent - instead of a beveled group box, so the page reads as a
     * stack of flat cards rather than etched panels.
     *
     * @param title the section label
     * @return the section body, a 3-column grid
     */
    private Composite section(Composite parent, String title)
    {
        Composite card = new Composite(parent, SWT.BORDER);
        GridLayout cardLayout = new GridLayout(1, false);
        cardLayout.marginWidth = 0;
        cardLayout.marginHeight = 0;
        cardLayout.verticalSpacing = 0;
        card.setLayout(cardLayout);
        card.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        Label header = new Label(card, SWT.NONE);
        header.setText(" " + title); //$NON-NLS-1$
        header.setBackground(headerGrey);
        header.setFont(sectionFont);
        GridData headerData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        headerData.heightHint = 22;
        header.setLayoutData(headerData);

        Composite body = new Composite(card, SWT.NONE);
        GridLayout bodyLayout = new GridLayout(3, false);
        bodyLayout.marginWidth = 8;
        bodyLayout.marginHeight = 8;
        bodyLayout.verticalSpacing = 6;
        body.setLayout(bodyLayout);
        body.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        return body;
    }

    private Text pathRow(Composite parent, String labelText, String tooltip, String prefKey)
    {
        Label label = new Label(parent, SWT.NONE);
        label.setText(labelText);

        Text text = new Text(parent, SWT.BORDER);
        text.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        text.setText(store.getString(prefKey));
        if (tooltip != null)
        {
            text.setToolTipText(tooltip);
        }
        return text;
    }

    private void addFolderBrowse(Composite parent, Text target, String message)
    {
        Button browse = new Button(parent, SWT.PUSH);
        browse.setText("Browse..."); //$NON-NLS-1$
        browse.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> {
            DirectoryDialog dialog = new DirectoryDialog(controlServer.getShell());
            dialog.setMessage(message);
            String result = dialog.open();
            if (result != null)
            {
                target.setText(result);
            }
        }));
    }

    private void addFileBrowse(Composite parent, Text target, String title, String[] filter)
    {
        Button browse = new Button(parent, SWT.PUSH);
        browse.setText("Browse..."); //$NON-NLS-1$
        browse.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> {
            FileDialog dialog = new FileDialog(controlServer.getShell(), SWT.OPEN);
            dialog.setText(title);
            if (filter != null)
            {
                dialog.setFilterExtensions(filter);
            }
            String result = dialog.open();
            if (result != null)
            {
                target.setText(result);
            }
        }));
    }

    private Button controlButton(Composite parent, String text, String iconPath)
    {
        Button button = new Button(parent, SWT.PUSH);
        button.setText(text);
        ImageDescriptor descriptor = AbstractUIPlugin.imageDescriptorFromPlugin(Activator.PLUGIN_ID, iconPath);
        if (descriptor != null)
        {
            Image image = descriptor.createImage();
            images.add(image);
            button.setImage(image);
        }
        return button;
    }

    /**
     * Selects the combo item for a stored style value; falls back to the first item when the value is
     * one the combo does not offer.
     *
     * @param value the stored style value
     */
    private void selectMarkerStyle(String value)
    {
        for (int i = 0; i < MARKER_STYLE_VALUES.length; i++)
        {
            if (MARKER_STYLE_VALUES[i].equals(value))
            {
                markerStyleCombo.select(i);
                return;
            }
        }
        markerStyleCombo.select(0);
    }

    private void spacer(Composite parent)
    {
        new Label(parent, SWT.NONE);
    }

    private static GridData span(Composite parent, int columns)
    {
        GridData data = new GridData(SWT.FILL, SWT.CENTER, true, false);
        data.horizontalSpan = columns;
        return data;
    }
}
