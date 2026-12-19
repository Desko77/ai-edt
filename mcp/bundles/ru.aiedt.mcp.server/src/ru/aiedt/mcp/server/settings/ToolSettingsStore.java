/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.eclipse.jface.preference.IPreferenceStore;

import ru.aiedt.mcp.server.Activator;

/**
 * Which tools the user has switched off - the one gate between the preference page and the wire.
 * <p>
 * The registry asks this on every <code>tools/list</code> and on every <code>tools/call</code>, and
 * this reads the preference store afresh each time. That is the point: a tool ticked off in the
 * preferences is gone from the next request, with nothing restarted and no cache to go stale. A lock
 * or a listener here would buy nothing and would change when a toggle takes effect, so there is
 * neither. The class keeps no mutable state: the only fields are the immutable session preset and
 * its raw value, read once at creation, which is what makes it safe on the server's worker threads
 * while the page writes from the UI thread; the worst a request in flight can see is the set from
 * just before the save, or the one from just after.
 * </p>
 * <p>
 * {@code AIEDT_TOOL_PRESET} names a preset for this EDT run only. The value is read once when the
 * service is created and is never written to the preference store: reads of the effective disabled
 * and unlisted sets use the session preset, while the page edits the saved selection through
 * {@link #getSavedDisabledTools()} and {@link #getSavedUnlistedTools()}. A blank or unknown value
 * leaves the saved selection in effect; an unknown value logs one warning naming the accepted IDs.
 * </p>
 * <p>
 * With no plugin - a headless workspace, or one being shut down - nothing is disabled and nothing
 * can be saved. Both are quiet: a tool that cannot read the preferences should run, not fail. A
 * session preset still applies because it needs no preference store.
 * </p>
 */
public final class ToolSettingsStore
{
    /** Environment variable that selects a tool preset for this EDT run. */
    public static final String TOOL_PRESET_ENVIRONMENT_VARIABLE = "AIEDT_TOOL_PRESET"; //$NON-NLS-1$

    private static final ToolSettingsStore INSTANCE = new ToolSettingsStore();

    private static final String SEPARATOR = ","; //$NON-NLS-1$

    private static final String EMPTY = ""; //$NON-NLS-1$

    private final String sessionPresetValue;

    private final ToolProfile sessionPreset;

    private ToolSettingsStore()
    {
        this(environmentPresetValue(() -> System.getenv(TOOL_PRESET_ENVIRONMENT_VARIABLE)),
            Activator::logWarning);
    }

    /**
     * Reads the session preset variable, treating a denied environment read as no variable. A
     * SecurityException here must not take the whole plugin activation down: the saved preset
     * simply applies.
     *
     * @param reader supplies the variable value
     * @return the raw value, or <code>null</code> when the environment cannot be read
     */
    static String environmentPresetValue(Supplier<String> reader)
    {
        if (reader == null)
        {
            return null;
        }
        try
        {
            return reader.get();
        }
        catch (SecurityException denied)
        {
            return null;
        }
    }

    /**
     * Builds a store for an explicit environment value. The value is trimmed and resolved once;
     * an unknown non-blank value is reported once to the given sink and leaves the session preset
     * unset, so the saved selection applies.
     *
     * @param environmentValue the value of the session preset variable, or <code>null</code>
     * @param warningLog where an ignored value is reported; may be <code>null</code>
     */
    ToolSettingsStore(String environmentValue, Consumer<String> warningLog)
    {
        String value = ToolProfile.stripWhitespace(environmentValue);
        if (value == null || value.isEmpty())
        {
            sessionPresetValue = null;
            sessionPreset = null;
            return;
        }
        sessionPresetValue = value;
        sessionPreset = ToolProfile.fromId(value);
        if (sessionPreset == null && warningLog != null)
        {
            warningLog.accept(unknownPresetWarning(value));
        }
    }

    /**
     * Returns the service.
     *
     * @return the single instance, never <code>null</code>
     */
    public static ToolSettingsStore getInstance()
    {
        return INSTANCE;
    }

    /**
     * Returns the names the user has switched off as they apply to this run. A valid session
     * preset from the environment supplies its own disabled set; otherwise the saved selection is
     * read from the store as it stands now.
     *
     * @return the disabled names, never <code>null</code>; empty when there is nothing to read them
     *         from
     */
    public Set<String> getDisabledTools()
    {
        if (sessionPreset != null)
        {
            return sessionPreset.getDisabledTools();
        }
        IPreferenceStore store = store();
        if (store == null)
        {
            return Collections.emptySet();
        }
        ToolProfile preset = storedPreset(store);
        if (preset != null && preset.getDisabledTools() != null)
        {
            return preset.getDisabledTools();
        }
        return parseDisabledTools(store.getString(PrefKeys.PREF_DISABLED_TOOLS));
    }

    /**
     * Tells whether a preset is in force for this process from the environment, rather than from
     * the saved selection.
     *
     * @return {@code true} when the variable named a valid preset for this run
     */
    public boolean isSessionPresetActive()
    {
        return sessionPreset != null;
    }

    /**
     * Returns the preset requested for this run through the environment.
     *
     * @return the session preset, or <code>null</code> when the saved selection is in force
     */
    public ToolProfile getSessionPreset()
    {
        return sessionPreset;
    }

    /**
     * Explains, for the Tools tab, which preset is in force and why. When the variable holds an
     * unknown value the notice says it was ignored and names the accepted IDs. Without a value in
     * the variable the notice is empty because the saved selection is in effect.
     *
     * @return the notice, never <code>null</code>; empty when the saved selection applies
     */
    public String getSessionPresetNotice()
    {
        if (sessionPreset != null)
        {
            return "Session preset in effect: " + sessionPreset.getDisplayName() + " ["
                + sessionPreset.name() + "], set by " + TOOL_PRESET_ENVIRONMENT_VARIABLE + "="
                + sessionPresetValue
                + ". The saved selection below is not in effect in this session; edits are saved for the next EDT start.";
        }
        if (sessionPresetValue != null)
        {
            return TOOL_PRESET_ENVIRONMENT_VARIABLE + "=" + sessionPresetValue
                + " is not a selectable tool preset and is ignored. The saved selection is in effect. Allowed values: "
                + String.join(", ", ToolProfile.selectableIds()) + ".";
        }
        return EMPTY;
    }

    /**
     * Whether the preset in force blocks writes: Read-only, Code Review and Debug &amp; Test name
     * every writer of this server, and a tool from another bundle that writes is switched off with
     * them.
     *
     * @return {@code true} under a write-blocking preset
     */
    public boolean presetBlocksWrites()
    {
        ToolProfile preset = activePreset();
        return preset == ToolProfile.READ_ONLY || preset == ToolProfile.CODE_REVIEW
            || preset == ToolProfile.DEBUG_AND_TEST;
    }

    /**
     * Returns the preset in force, or <code>null</code> when the selection is hand-picked.
     * <p>
     * The session preset, when the environment named one, wins without consulting the store. Without
     * it the stored name is read on every call, for the same reason the name sets are: the preference
     * page has to take effect on the next request without anything being told to refresh.
     * </p>
     * <p>
     * A stored name this version does not know - a preset removed since it was chosen - is treated as
     * hand-picked, which falls back to the names that were written down when it was applied. That is
     * the closest thing to what the user asked for that this version can still honour.
     * </p>
     *
     * @return the active preset, or <code>null</code> for a hand-picked selection
     */
    private ToolProfile activePreset()
    {
        if (sessionPreset != null)
        {
            return sessionPreset;
        }
        IPreferenceStore store = store();
        return store == null ? null : storedPreset(store);
    }

    /**
     * Reads the recorded preset name without the session override.
     *
     * @param store the preference store, not <code>null</code>
     * @return the stored preset, or <code>null</code> for a hand-picked selection
     */
    private static ToolProfile storedPreset(IPreferenceStore store)
    {
        String stored = store.getString(PrefKeys.PREF_TOOL_PRESET);
        if (stored == null || stored.trim().isEmpty())
        {
            return null;
        }
        try
        {
            ToolProfile preset = ToolProfile.valueOf(stored.trim());
            return preset == ToolProfile.CUSTOM ? null : preset;
        }
        catch (IllegalArgumentException unknownPreset)
        {
            return null;
        }
    }

    /**
     * Builds the one warning for an unknown environment value. Package-visible so the wording with
     * the rejected value and the accepted IDs can be asserted without a platform log.
     *
     * @param value the rejected, trimmed value
     * @return the warning message
     */
    static String unknownPresetWarning(String value)
    {
        return TOOL_PRESET_ENVIRONMENT_VARIABLE + "=\"" + value
            + "\" is not a selectable tool preset; the saved preset is used. Allowed values: "
            + String.join(", ", ToolProfile.selectableIds()) + ".";
    }

    /**
     * Records which tools are switched off. Does nothing when there is no store to record it in.
     *
     * @param disabledTools the names to switch off; may be <code>null</code> or empty, which
     *                      switches everything back on
     */
    public void setDisabledTools(Set<String> disabledTools)
    {
        IPreferenceStore store = store();
        if (store == null)
        {
            return;
        }
        store.setValue(PrefKeys.PREF_DISABLED_TOOLS, serializeDisabledTools(disabledTools));
        // Naming the tools directly is what makes a selection hand-picked. applyPreset writes the
        // preset back afterwards; every other caller here is a checkbox, and a ticked checkbox must
        // not be overruled by a preset that would work its answer out from the groups.
        store.setValue(PrefKeys.PREF_TOOL_PRESET, ""); //$NON-NLS-1$
    }

    /**
     * Returns the names hidden from <code>tools/list</code> but still callable as they apply to
     * this run. A valid session preset from the environment supplies its own unlisted set;
     * otherwise the saved selection is read from the store as it stands now.
     * <p>
     * This is the third visibility state: {@code getEnabledTools} on the registry subtracts these from
     * the advertised catalogue, while the call gate does not consult them, so an unlisted tool answers
     * a {@code tools/call} normally. Same wire format as the disabled set - comma-separated, sorted.
     * </p>
     *
     * @return the unlisted names, never <code>null</code>; empty when there is nothing to read them
     *         from
     */
    public Set<String> getUnlistedTools()
    {
        if (sessionPreset != null)
        {
            return sessionPreset.getUnlistedTools();
        }
        IPreferenceStore store = store();
        if (store == null)
        {
            return Collections.emptySet();
        }
        ToolProfile preset = storedPreset(store);
        if (preset != null && preset.getUnlistedTools() != null)
        {
            return preset.getUnlistedTools();
        }
        return parseDisabledTools(store.getString(PrefKeys.PREF_UNLISTED_TOOLS));
    }

    /**
     * Returns the tools the user's saved selection switches off, ignoring any session preset. This
     * is the baseline the preference page edits and saves; readings the server uses go through
     * {@link #getDisabledTools()}.
     *
     * @return the saved switched-off names, never <code>null</code>
     */
    public Set<String> getSavedDisabledTools()
    {
        IPreferenceStore store = store();
        if (store == null)
        {
            return Collections.emptySet();
        }
        ToolProfile preset = storedPreset(store);
        if (preset != null && preset.getDisabledTools() != null)
        {
            return preset.getDisabledTools();
        }
        return parseDisabledTools(store.getString(PrefKeys.PREF_DISABLED_TOOLS));
    }

    /**
     * Returns the tools the user's saved selection hides from <code>tools/list</code>, ignoring any
     * session preset. This is the baseline the preference page edits and saves.
     *
     * @return the saved unlisted names, never <code>null</code>
     */
    public Set<String> getSavedUnlistedTools()
    {
        IPreferenceStore store = store();
        if (store == null)
        {
            return Collections.emptySet();
        }
        ToolProfile preset = storedPreset(store);
        if (preset != null && preset.getUnlistedTools() != null)
        {
            return preset.getUnlistedTools();
        }
        return parseDisabledTools(store.getString(PrefKeys.PREF_UNLISTED_TOOLS));
    }

    /**
     * Records which tools are hidden from <code>tools/list</code> yet still callable. Does nothing
     * when there is no store to record it in.
     *
     * @param unlistedTools the names to hide from the list; may be <code>null</code> or empty, which
     *                      advertises everything again
     */
    public void setUnlistedTools(Set<String> unlistedTools)
    {
        IPreferenceStore store = store();
        if (store == null)
        {
            return;
        }
        store.setValue(PrefKeys.PREF_UNLISTED_TOOLS, serializeDisabledTools(unlistedTools));
        store.setValue(PrefKeys.PREF_TOOL_PRESET, ""); //$NON-NLS-1$
    }

    /**
     * Tells whether a tool is switched on.
     * <p>
     * Note what this does not ask: whether the tool exists. An unknown name is not disabled, so it
     * answers <code>true</code>. The registry has its own check that also demands the tool be
     * registered, and that is the one the protocol goes through.
     * </p>
     *
     * @param toolName the tool name
     * @return <code>true</code> unless the user has switched it off
     */
    public boolean isToolEnabled(String toolName)
    {
        return !getDisabledTools().contains(toolName);
    }

    /**
     * Switches one tool on or off.
     *
     * @param toolName the tool name
     * @param enabled  <code>true</code> to switch it on
     */
    public void setToolEnabled(String toolName, boolean enabled)
    {
        // The saved selection is the baseline even while a session preset rules this run: a
        // checkbox edit made now is saved for the next start, not built on the session preset's
        // set. Writing the session set would turn the user's stored choice into preset-minor-edit.
        Set<String> disabled = new HashSet<>(getSavedDisabledTools());
        if (enabled)
        {
            disabled.remove(toolName);
        }
        else
        {
            disabled.add(toolName);
        }
        setDisabledTools(disabled);
    }

    /**
     * Tells whether every tool in a group is switched on.
     *
     * @param group the group
     * @return <code>true</code> when not one of its members is disabled
     */
    public boolean isGroupFullyEnabled(ToolCategory group)
    {
        Set<String> disabled = getDisabledTools();
        for (String toolName : group.getToolNames())
        {
            if (disabled.contains(toolName))
            {
                return false;
            }
        }
        return true;
    }

    /**
     * Tells whether a group is half on - which is what the tree paints grey.
     *
     * @param group the group
     * @return <code>true</code> when at least one member is on and at least one is off
     */
    public boolean isGroupPartiallyEnabled(ToolCategory group)
    {
        Set<String> disabled = getDisabledTools();
        boolean anyEnabled = false;
        boolean anyDisabled = false;
        for (String toolName : group.getToolNames())
        {
            if (disabled.contains(toolName))
            {
                anyDisabled = true;
            }
            else
            {
                anyEnabled = true;
            }
        }
        return anyEnabled && anyDisabled;
    }

    /**
     * Switches a whole group on or off.
     *
     * @param group   the group
     * @param enabled <code>true</code> to switch every member on
     */
    public void setGroupEnabled(ToolCategory group, boolean enabled)
    {
        // Same baseline as setToolEnabled: the edit belongs to the saved selection, never to the
        // session preset's set.
        Set<String> disabled = new HashSet<>(getSavedDisabledTools());
        if (enabled)
        {
            disabled.removeAll(group.getToolNames());
        }
        else
        {
            disabled.addAll(group.getToolNames());
        }
        setDisabledTools(disabled);
    }

    /**
     * Applies a preset, replacing both the switched-off set and the unlisted set with the preset's.
     * <p>
     * {@link ToolProfile#CUSTOM} means "whatever the user chose" and has no sets of its own, so it is
     * quietly ignored rather than read as "switch everything on". Every other preset carries both a
     * disabled set and an unlisted set (empty for all but "Canonical"), so applying one clears
     * whichever the previous preset had left behind.
     * </p>
     *
     * @param preset the preset to apply; may be <code>null</code>
     */
    public void applyPreset(ToolProfile preset)
    {
        if (preset == null || preset.getDisabledTools() == null)
        {
            return;
        }
        setDisabledTools(preset.getDisabledTools());
        setUnlistedTools(preset.getUnlistedTools());
        // Written last, because both setters above clear it: the choice outlives the names it
        // resolves to today, so a tool that only exists in a later version still lands on the side of
        // the choice the user made rather than defaulting to on.
        IPreferenceStore store = store();
        if (store != null)
        {
            store.setValue(PrefKeys.PREF_TOOL_PRESET, preset.name());
        }
    }

    /**
     * Returns the preset in force, or {@link ToolProfile#CUSTOM} for a hand-picked selection.
     * <p>
     * A session preset named by the environment wins over everything stored. Without one, answers
     * from the recorded choice when there is one. Where there is not - a selection made before the
     * choice was recorded, or ticked by hand - the sets themselves are matched against the presets,
     * which is how the preference page has always worked out what to show.
     * </p>
     *
     * @return the active preset, never <code>null</code>
     */
    public ToolProfile getActivePreset()
    {
        if (sessionPreset != null)
        {
            return sessionPreset;
        }
        IPreferenceStore store = store();
        if (store == null)
        {
            return ToolProfile.CUSTOM;
        }
        ToolProfile recorded = storedPreset(store);
        return recorded != null ? recorded
            : ToolProfile.matchPreset(getDisabledTools(), getUnlistedTools());
    }

    /**
     * Returns the preset the user's saved selection amounts to, ignoring any session preset.
     *
     * @return the saved preset, or {@link ToolProfile#CUSTOM} for a hand-picked saved selection
     */
    public ToolProfile getSavedPreset()
    {
        IPreferenceStore store = store();
        if (store == null)
        {
            return ToolProfile.CUSTOM;
        }
        ToolProfile recorded = storedPreset(store);
        return recorded != null ? recorded
            : ToolProfile.matchPreset(getSavedDisabledTools(), getSavedUnlistedTools());
    }

    /**
     * Counts the tools that are switched on.
     * <p>
     * Grouped tools only - a tool in no group has no checkbox and cannot be switched off, so it has
     * nothing to say about how many are on. As long as every registered tool is in a group, which is
     * what <code>ToolCategoryCoverageTest</code> is there to make sure of, this is also the number of
     * tools an agent will be shown.
     * </p>
     *
     * @return how many grouped tools are enabled
     */
    public int getEnabledToolCount()
    {
        Set<String> disabled = getDisabledTools();
        int enabled = 0;
        for (ToolCategory group : ToolCategory.values())
        {
            for (String toolName : group.getToolNames())
            {
                if (!disabled.contains(toolName))
                {
                    enabled++;
                }
            }
        }
        return enabled;
    }

    /**
     * Reads the stored form: names separated by commas.
     *
     * @param value what the store holds; may be <code>null</code>, empty or all spaces
     * @return an unmodifiable set of names, never <code>null</code>. Blanks around a name are
     *         dropped, and so are empty entries - a trailing comma is not a tool
     */
    static Set<String> parseDisabledTools(String value)
    {
        if (value == null || value.trim().isEmpty())
        {
            return Collections.emptySet();
        }

        Set<String> names = new LinkedHashSet<>();
        for (String part : value.split(SEPARATOR))
        {
            String name = part.trim();
            if (!name.isEmpty())
            {
                names.add(name);
            }
        }
        return Collections.unmodifiableSet(names);
    }

    /**
     * Writes the stored form.
     * <p>
     * Sorted, so that saving the same choice twice produces the same line and a workspace file does
     * not churn on every OK.
     * </p>
     *
     * @param disabledTools the names; may be <code>null</code> or empty
     * @return the names in ascending order joined by commas, or an empty string
     */
    static String serializeDisabledTools(Set<String> disabledTools)
    {
        if (disabledTools == null || disabledTools.isEmpty())
        {
            return EMPTY;
        }
        List<String> sorted = new ArrayList<>(disabledTools);
        Collections.sort(sorted);
        return String.join(SEPARATOR, sorted);
    }

    /**
     * Returns the plugin's preference store.
     *
     * @return the store, or <code>null</code> when there is no plugin to ask
     */
    private static IPreferenceStore store()
    {
        Activator activator = Activator.getDefault();
        return activator != null ? activator.getPreferenceStore() : null;
    }
}
