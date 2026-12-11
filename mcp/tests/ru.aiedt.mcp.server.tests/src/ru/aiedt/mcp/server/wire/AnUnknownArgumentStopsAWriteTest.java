/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jface.preference.IPreferenceStore;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.labels.MarkerKeys;
import ru.aiedt.mcp.server.labels.MarkerManager;
import ru.aiedt.mcp.server.settings.PrefKeys;
import ru.aiedt.mcp.server.settings.ToolProfile;
import ru.aiedt.mcp.server.toolkit.McpToolCatalog;
import ru.aiedt.mcp.server.toolkit.ops.EditMetadataTool;
import ru.aiedt.mcp.server.toolkit.ops.TagCreateTool;

/**
 * An argument a writing tool does not accept is refused before the tool runs, and the write it
 * would have made does not happen.
 * <p>
 * Driven through a real writing tool rather than a stub: {@code create_tag} writes a tag into the
 * project's marker file, which this test can look for afterwards. That check is the point - a
 * refusal that arrived after the file had been written would still read correctly, and would still
 * have made the change the caller was never told about.
 * </p>
 * <p>
 * The same call without the extra name is made in the same test, so the absence of the file above
 * is the refusal's doing and not the tool's inability to work in this runtime.
 * </p>
 */
public class AnUnknownArgumentStopsAWriteTest
{
    private static final String PROJECT = "AiEdtUnknownArgumentProbe"; //$NON-NLS-1$

    /** The tool whose write this test looks for after a refused call. */
    private static final String TAG = "urgent"; //$NON-NLS-1$

    private static Path root;

    private static IProject project;

    private McpToolCatalog registry;

    private McpRequestRouter router;

    private IPreferenceStore store;

    private String presetBefore;

    private boolean presetWasDefault;

    /**
     * A temporary project the tag tools can write into.
     *
     * @throws Exception when the workspace refuses the project
     */
    @BeforeClass
    public static void aTemporaryProject() throws Exception
    {
        root = Files.createTempDirectory("aiedt-unknown-argument"); //$NON-NLS-1$
        Path projectDir = root.resolve(PROJECT);
        Files.createDirectories(projectDir);
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        IProject existing = workspace.getRoot().getProject(PROJECT);
        if (existing.exists())
        {
            existing.delete(true, true, new NullProgressMonitor());
        }
        project = workspace.getRoot().getProject(PROJECT);
        IProjectDescription description = workspace.newProjectDescription(PROJECT);
        description.setLocation(new org.eclipse.core.runtime.Path(projectDir.toString()));
        project.create(description, new NullProgressMonitor());
        project.open(new NullProgressMonitor());
    }

    /**
     * Removes the project and the directory it was created in.
     *
     * @throws Exception when the project cannot be deleted
     */
    @AfterClass
    public static void theProjectGoes() throws Exception
    {
        MarkerManager.dispose();
        if (project != null && project.exists())
        {
            project.delete(false, true, new NullProgressMonitor());
        }
        if (root != null)
        {
            try (var walk = Files.walk(root))
            {
                walk.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(java.io.File::delete);
            }
        }
    }

    /**
     * Registers the real writer, and gives the call a project with no marker file yet.
     * <p>
     * The preset is pinned to the one that blocks nothing: a test left in force by a neighbour -
     * these tests share one preference store - would have the tag door switched off, and the
     * refusal this test is about would never be reached.
     * </p>
     *
     * @throws Exception when the settings folder cannot be removed
     */
    @Before
    public void onlyTheTagToolIsCallable() throws Exception
    {
        store = Activator.getDefault().getPreferenceStore();
        presetBefore = store.getString(PrefKeys.PREF_TOOL_PRESET);
        presetWasDefault = store.isDefault(PrefKeys.PREF_TOOL_PRESET);
        store.setValue(PrefKeys.PREF_TOOL_PRESET, ToolProfile.ALL_TOOLS.name());
        registry = McpToolCatalog.getInstance();
        registry.clear();
        registry.register(new TagCreateTool());
        router = new McpRequestRouter();
        noMarkerFile();
    }

    /**
     * Leaves the catalogue, the marker service and the preset as they were found.
     */
    @After
    public void theServiceStops()
    {
        MarkerManager.dispose();
        registry.clear();
        if (presetWasDefault)
        {
            store.setToDefault(PrefKeys.PREF_TOOL_PRESET);
        }
        else
        {
            store.setValue(PrefKeys.PREF_TOOL_PRESET, presetBefore);
        }
    }

    /**
     * The refused call answers isError, names the argument and the nearest declared one, says
     * nothing was executed - and the tag file is still absent. The same call without the unknown
     * name then writes the file, which is what makes the absence above evidence.
     */
    @Test
    public void anExtraNameIsRefusedAndTheTagIsNotWritten()
    {
        JsonObject response = send(TagCreateTool.DOOR_CREATE,
            "{\"projectName\":\"" + PROJECT + "\",\"tag\":\"" + TAG + "\",\"colour\":\"#FF0000\"}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertNull("the refusal is a tool result, not a JSON-RPC error: " + response, //$NON-NLS-1$
            response.get("error")); //$NON-NLS-1$
        JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$
        assertTrue("the refusal is not marked isError: " + result, //$NON-NLS-1$
            result.has("isError") && result.get("isError").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$

        String text = result.getAsJsonArray("content").get(0).getAsJsonObject() //$NON-NLS-1$
            .get("text").getAsString(); //$NON-NLS-1$
        assertTrue("the refusal has to name the tool: " + text, text.contains("'create_tag'")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue("the refusal has to name the argument: " + text, text.contains("'colour'")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue("a name nobody knows needs the nearest one that is declared: " + text, //$NON-NLS-1$
            text.contains("did you mean 'color'")); //$NON-NLS-1$
        assertTrue("and it has to say that nothing ran: " + text, //$NON-NLS-1$
            text.contains("Nothing was executed")); //$NON-NLS-1$
        assertFalse("the refused call wrote the tag it was refused for", markerFile().exists()); //$NON-NLS-1$

        JsonObject accepted = send(TagCreateTool.DOOR_CREATE,
            "{\"projectName\":\"" + PROJECT + "\",\"tag\":\"" + TAG + "\"}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        JsonObject answered = accepted.getAsJsonObject("result"); //$NON-NLS-1$
        assertFalse("the call without the extra name must not be refused: " + answered, //$NON-NLS-1$
            answered.has("isError") && answered.get("isError").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the tool this test refuses a call to has to be able to write here, or the " //$NON-NLS-1$
            + "absence above proves nothing", markerFile().exists()); //$NON-NLS-1$
    }

    /**
     * A batch keeps its own answer. The names inside an entry are the batch's business - it refuses
     * one it cannot run before it starts - and the router must not take that refusal over with a
     * different sentence.
     */
    @Test
    public void aBatchStillAnswersForItsOwnEntries()
    {
        registry.clear();
        registry.register(new EditMetadataTool());
        String batch = "create_object projectName=" + PROJECT //$NON-NLS-1$
            + " objectType=Catalog name=Probe noSuchArgument=1"; //$NON-NLS-1$
        JsonObject response = send(EditMetadataTool.NAME,
            "{\"batch\":\"true\",\"operations\":\"" + batch + "\"}"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject result = response.getAsJsonObject("result"); //$NON-NLS-1$

        assertTrue("a batch that cannot run is marked isError: " + result, //$NON-NLS-1$
            result.has("isError") && result.get("isError").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        String text = result.getAsJsonArray("content").get(0).getAsJsonObject() //$NON-NLS-1$
            .get("text").getAsString(); //$NON-NLS-1$
        assertTrue("the batch's own sentence has to be the answer: " + text, //$NON-NLS-1$
            text.contains("This batch was not started")); //$NON-NLS-1$
        assertTrue("the batch has to name the entry's argument: " + text, //$NON-NLS-1$
            text.contains("noSuchArgument")); //$NON-NLS-1$
        assertTrue("and it has to say the project was not touched: " + text, //$NON-NLS-1$
            text.contains("Nothing was changed in the project")); //$NON-NLS-1$
    }

    /**
     * The marker file the tag tool writes, and the one place this test looks for its effect.
     *
     * @return the file resource
     */
    private static IFile markerFile()
    {
        return project.getFolder(MarkerKeys.SETTINGS_FOLDER).getFile(MarkerKeys.MARKERS_FILE);
    }

    /**
     * Gives the call a project whose settings folder holds no marker file yet.
     *
     * @throws Exception when the folder cannot be removed
     */
    private static void noMarkerFile() throws Exception
    {
        MarkerManager.dispose();
        Path settings = project.getLocation().toFile().toPath().resolve(MarkerKeys.SETTINGS_FOLDER);
        if (Files.exists(settings))
        {
            try (var walk = Files.walk(settings))
            {
                walk.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(java.io.File::delete);
            }
        }
        project.refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());
        assertFalse("the project must hold no marker file for these tests to mean anything", //$NON-NLS-1$
            markerFile().exists());
    }

    /**
     * Sends one tools/call through the router.
     *
     * @param tool the tool name
     * @param argumentsJson the arguments object
     * @return the response document
     */
    private JsonObject send(String tool, String argumentsJson)
    {
        String document = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"," //$NON-NLS-1$
            + "\"params\":{\"name\":\"" + tool + "\",\"arguments\":" //$NON-NLS-1$ //$NON-NLS-2$
            + argumentsJson + "}}"; //$NON-NLS-1$
        return JsonParser.parseString(router.processRequest(document)).getAsJsonObject();
    }
}
