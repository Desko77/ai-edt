/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.osgi.framework.FrameworkUtil;
import org.osgi.util.tracker.ServiceTracker;

import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;

import ru.aiedt.mcp.server.Activator;

/**
 * Four answers quote a value the caller passed, and a line break inside the value must not turn
 * its next line into a heading of the plugin's answer. The plugin's own headings stay, and the
 * value stays readable.
 * <ul>
 * <li>{@code go_to_definition} names the symbol it could not resolve in its heading;</li>
 * <li>{@code impact_analysis} names the object in its heading and the planned action below;</li>
 * <li>{@code ai_context} names the target in its heading and the method it could not find;</li>
 * <li>{@code get_metadata_objects} without a project names the name filter.</li>
 * </ul>
 * <p>
 * Each answer is built by the renderer its {@code execute} runs, against a scratch project of
 * this run that carries one common module. {@code impact_analysis} answers on the calling thread
 * and is reached through {@code execute}. The other three hand their work to {@code UiSync.call},
 * and the first use of it in a fresh runtime is not answered for the whole of its timeout; rather
 * than warm it up or touch the timeout, the test calls the same methods {@code execute} hands to
 * it - {@code executeInternal}, {@code resolveDefinition} and {@code collectAcrossWorkspace} - the
 * way other tests call private methods. {@code go_to_definition} asks for the configuration
 * provider before it reads a symbol; the headless runtime has none, so the provider is handed in
 * the way three other tests do it: the tracker the activator reads is replaced for the length of
 * the test and put back after it.
 * </p>
 * <p>
 * The project carries a name of this run alone and stands in a temporary directory of this run
 * alone. It is claimed as this run's only after it was created, and it is taken out of the
 * workspace only while it still stands where this run put it. Files are removed only under the
 * temporary root of this run, a symbolic link is never followed, and a failure to clean up is
 * reported rather than swallowed.
 * </p>
 */
public class AModelAnswerKeepsCallerValuesAsDataTest
{
    /** A name of this run alone: a fixed name would meet a project another run left behind. */
    private static final String PROJECT = "AiEdtModelValues-" + UUID.randomUUID(); //$NON-NLS-1$

    /** Every line ending CommonMark reads as one. */
    private static final String[] LINE_ENDINGS = {"\n", "\r\n", "\r"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private static final String INJECTED_HEADING = "# Sample heading"; //$NON-NLS-1$

    private static final String INJECTED_ACTION = "# Action heading"; //$NON-NLS-1$

    /** The temporary root of this run; {@code null} until it was created. */
    private static Path root;

    /** The directory the project of this run was placed in; {@code null} until it was created. */
    private static Path createdDirectory;

    /** The project of this run; {@code null} until this run created it, which is what makes it ours. */
    private static IProject project;

    /**
     * A temporary project with one common module, so {@code ai_context} has a module to read.
     *
     * @throws Exception when the workspace refuses the project
     */
    @BeforeClass
    public static void aTemporaryProject() throws Exception
    {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        IProject handle = workspace.getRoot().getProject(PROJECT);
        if (handle.exists())
        {
            // The name is taken, so what stands under it belongs to someone else: it is left alone.
            throw new IllegalStateException("a project named " + PROJECT //$NON-NLS-1$
                + " already exists in the workspace; this test leaves it alone"); //$NON-NLS-1$
        }
        root = Files.createTempDirectory("aiedt-model-values"); //$NON-NLS-1$
        createdDirectory = root.resolve(PROJECT);
        Path module = createdDirectory.resolve("src/CommonModules/Real/Module.bsl"); //$NON-NLS-1$
        Files.createDirectories(module.getParent());
        Files.write(module, "Procedure Run()\nEndProcedure\n" //$NON-NLS-1$
            .getBytes(StandardCharsets.UTF_8));
        IProjectDescription description = workspace.newProjectDescription(PROJECT);
        description.setLocation(new org.eclipse.core.runtime.Path(createdDirectory.toString()));
        handle.create(description, new NullProgressMonitor());
        // Claimed only now: the project stands in the workspace because this run created it.
        project = handle;
        project.open(new NullProgressMonitor());
    }

    /**
     * Takes the project of this run out of the workspace and removes the temporary root, each
     * only for what this run made.
     *
     * @throws Exception when the workspace or the file system refuses
     */
    @AfterClass
    public static void theProjectAndTheRootGo() throws Exception
    {
        if (project != null && project.exists())
        {
            // By its location, not its name: a project that no longer stands where this run put
            // it is not deleted. The temporary root stays too in that case, so a project left in
            // the workspace does not end up pointing at a directory that is gone.
            IPath location = project.getLocation();
            if (location == null || !createdDirectory.equals(
                location.toFile().toPath().toAbsolutePath().normalize()))
            {
                throw new IllegalStateException("project " + PROJECT + " stands in " + location //$NON-NLS-1$
                    + " and not in " + createdDirectory + "; it is left in the workspace"); //$NON-NLS-1$
            }
            // The content stays for the file cleanup below; only the workspace entry goes here.
            project.delete(false, true, new NullProgressMonitor());
        }
        dropTempRoot();
    }

    /**
     * Removes the temporary root of this run: its files, then its directories. A symbolic link
     * is removed as itself and never followed, and the first failure ends the walk with its
     * exception. Nothing outside the root is touched.
     *
     * @throws IOException when a file or directory cannot be removed
     */
    private static void dropTempRoot() throws IOException
    {
        if (root == null || !Files.exists(root))
        {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<Path>()
        {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                throws IOException
            {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException failure)
                throws IOException
            {
                if (failure != null)
                {
                    throw failure;
                }
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** The symbol go_to_definition could not resolve is quoted in its heading; its next line must stay data. */
    @Test
    public void aNotFoundSymbolStaysDataInGoToDefinition() throws Exception
    {
        IConfigurationProvider provider = providerOf(MdClassFactory.eINSTANCE.createConfiguration());
        Activator activator = Activator.getDefault();
        Field trackerField = Activator.class.getDeclaredField("configurationProviderTracker"); //$NON-NLS-1$
        trackerField.setAccessible(true);
        Object previous = trackerField.get(activator);
        trackerField.set(activator, trackerOf(provider));
        try
        {
            assertSame("the handed-in provider is the one the activator returns", provider, //$NON-NLS-1$
                activator.getConfigurationProvider());
            for (String lineEnding : LINE_ENDINGS)
            {
                String answer = definitionAnswer( //$NON-NLS-1$
                    "NoSuchModule" + lineEnding + INJECTED_HEADING + ".NoSuchMethod"); //$NON-NLS-1$
                assertStaysData(answer, List.of("## No such symbol: NoSuchModule"), //$NON-NLS-1$
                    INJECTED_HEADING + ".NoSuchMethod"); //$NON-NLS-1$
            }
            // A value without a line break is quoted exactly as it was before.
            String ordinary = definitionAnswer("NoSuchModule.NoSuchMethod"); //$NON-NLS-1$
            assertTrue(ordinary, ordinary.contains("## No such symbol: NoSuchModule.NoSuchMethod")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            trackerField.set(activator, previous);
        }
    }

    /** The object and the planned action impact_analysis could not grade are quoted; their next lines must stay data. */
    @Test
    public void anUnknownObjectAndItsActionStayDataInImpactAnalysis()
    {
        for (String lineEnding : LINE_ENDINGS)
        {
            String answer = new ImpactAnalysisTool().execute(Map.of(
                "projectName", PROJECT, //$NON-NLS-1$
                "objectFqn", "Catalog.NoSuch" + lineEnding + INJECTED_HEADING, //$NON-NLS-1$ //$NON-NLS-2$
                "action", "line" + lineEnding + INJECTED_ACTION)); //$NON-NLS-1$ //$NON-NLS-2$

            assertStaysData(answer, List.of("# Impact Analysis: `Catalog.NoSuch"), //$NON-NLS-1$
                INJECTED_HEADING, INJECTED_ACTION);
        }
    }

    /** The target ai_context was asked about is quoted in its heading; its next line must stay data. */
    @Test
    public void aTargetStaysDataInAiContext() throws Exception
    {
        // An unknown type with a dot: the heading is written before anything is looked up, and no
        // module path is built from a name the type does not name.
        for (String lineEnding : LINE_ENDINGS)
        {
            String answer = aiContextAnswer("Zzz.NoSuch" + lineEnding + INJECTED_HEADING, null, //$NON-NLS-1$
                false);

            assertStaysData(answer, List.of("# Context: Zzz.NoSuch"), INJECTED_HEADING); //$NON-NLS-1$
        }
    }

    /** The method ai_context could not find in a module it did read is quoted; its next line must stay data. */
    @Test
    public void aFocusMethodStaysDataInAiContext() throws Exception
    {
        // The source section is asked for by itself: with depth=minimal the structure section is
        // skipped, and only the structure section loads the module through the model, which the
        // headless runtime has none of.
        for (String lineEnding : LINE_ENDINGS)
        {
            String answer = aiContextAnswer("CommonModule.Real", //$NON-NLS-1$
                "NoSuchMethod" + lineEnding + INJECTED_HEADING, true);

            assertStaysData(answer, List.of("## Source: Module (method 'NoSuchMethod"), //$NON-NLS-1$
                INJECTED_HEADING);
        }
    }

    /** The name filter get_metadata_objects was given is quoted; its next line must stay data. */
    @Test
    public void aNameFilterStaysDataInMetadataObjectsAcrossTheWorkspace() throws Exception
    {
        for (String lineEnding : LINE_ENDINGS)
        {
            String answer = metadataObjectsAcrossWorkspace("x" + lineEnding + INJECTED_HEADING); //$NON-NLS-1$

            assertStaysData(answer, List.of("# Metadata objects across ", "Name filter: `x"), //$NON-NLS-1$ //$NON-NLS-2$
                INJECTED_HEADING);
        }
    }

    /** A value without a line break is quoted exactly as it was before, in the three other answers. */
    @Test
    public void ordinaryValuesReadAsBefore() throws Exception
    {
        String impact = new ImpactAnalysisTool().execute(Map.of(
            "projectName", PROJECT, "objectFqn", "Catalog.Products", "action", "line")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(impact, impact.contains("# Impact Analysis: `Catalog.Products`")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(impact, impact.contains("**Planned action:** line\n")); //$NON-NLS-1$ //$NON-NLS-2$

        String context = aiContextAnswer("Zzz.NoSuch", null, false);
        assertTrue(context, context.contains("# Context: Zzz.NoSuch\n")); //$NON-NLS-1$ //$NON-NLS-2$

        String focused = aiContextAnswer("CommonModule.Real", "NoSuchMethod", true);
        assertTrue(focused, focused.contains("## Source: Module (method 'NoSuchMethod' not found)\n")); //$NON-NLS-1$ //$NON-NLS-2$

        String listed = metadataObjectsAcrossWorkspace("Products");
        assertTrue(listed, listed.contains("Name filter: `Products`\n")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The answer {@code go_to_definition} builds, by the method its {@code execute} hands to the
     * UI thread: the symbol is read against the project of this run, without a module path and
     * without source.
     *
     * @param symbol the symbol asked for
     * @return the answer
     * @throws Exception when the renderer itself fails
     */
    private static String definitionAnswer(String symbol) throws Exception
    {
        DefinitionNavigator tool = new DefinitionNavigator();
        Method render = DefinitionNavigator.class.getDeclaredMethod("resolveDefinition", //$NON-NLS-1$
            IProject.class, String.class, String.class, String.class, boolean.class);
        render.setAccessible(true);
        return (String)invoke(render, tool, project, PROJECT, symbol, null, false);
    }

    /**
     * The answer {@code ai_context} builds, by the method its {@code execute} hands to the UI
     * thread, at the minimal depth.
     *
     * @param target the target asked for
     * @param focusMethod the method to focus the source on, or {@code null} for every method
     * @param includeSource whether the source section is written
     * @return the answer
     * @throws Exception when the renderer itself fails
     */
    private static String aiContextAnswer(String target, String focusMethod, boolean includeSource)
        throws Exception
    {
        AiContextTool tool = new AiContextTool();
        Method render = AiContextTool.class.getDeclaredMethod("executeInternal", //$NON-NLS-1$
            String.class, String.class, AiContextTool.TargetType.class, String.class, String.class,
            boolean.class, int.class);
        render.setAccessible(true);
        return (String)invoke(render, tool, PROJECT, target, tool.classifyTarget(target), "minimal", //$NON-NLS-1$
            focusMethod, includeSource, Integer.valueOf(50));
    }

    /**
     * The answer {@code get_metadata_objects} builds over every open project, by the method its
     * {@code execute} hands to the UI thread.
     *
     * @param nameFilter the name filter asked for
     * @return the answer
     * @throws Exception when the renderer itself fails
     */
    private static String metadataObjectsAcrossWorkspace(String nameFilter) throws Exception
    {
        Method render = MetadataObjectsReader.class.getDeclaredMethod("collectAcrossWorkspace", //$NON-NLS-1$
            String.class, String.class, int.class, String.class);
        render.setAccessible(true);
        return (String)invoke(render, null, "all", nameFilter, Integer.valueOf(100), null); //$NON-NLS-1$
    }

    /**
     * Calls a renderer and answers what it returned, with its own failure raised as is rather than
     * wrapped in the reflection's.
     *
     * @param method the renderer
     * @param target the instance, or {@code null} for a static method
     * @param args the arguments
     * @return what the renderer returned
     * @throws Exception the renderer's own failure, or the reflection's
     */
    private static Object invoke(Method method, Object target, Object... args) throws Exception
    {
        try
        {
            return method.invoke(target, args);
        }
        catch (InvocationTargetException wrapped)
        {
            Throwable cause = wrapped.getCause();
            if (cause instanceof Exception failure)
            {
                throw failure;
            }
            if (cause instanceof Error failure)
            {
                throw failure;
            }
            throw wrapped;
        }
    }

    private static void assertStaysData(String answer, List<String> ownLines, String... injected)
    {
        String[] lines = answer.split("\\r\\n|\\r|\\n", -1); //$NON-NLS-1$
        for (String own : ownLines)
        {
            assertTrue("the plugin's own heading stays: " + own + " in " + answer, //$NON-NLS-1$ //$NON-NLS-2$
                startsWithAny(lines, own));
        }
        for (String start : injected)
        {
            assertTrue("the value stays readable: " + answer, answer.contains(start.substring(2))); //$NON-NLS-1$ //$NON-NLS-2$
        }
        for (String line : lines)
        {
            for (String start : injected)
            {
                assertFalse("a line of the value opened plugin structure: " + line + " in " + answer, //$NON-NLS-1$ //$NON-NLS-2$
                    line.startsWith(start));
            }
        }
    }

    private static boolean startsWithAny(String[] lines, String prefix)
    {
        for (String line : lines)
        {
            if (line.startsWith(prefix))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * A configuration provider that answers every project with the given configuration.
     *
     * @param configuration the configuration to answer with
     * @return the stand-in provider
     */
    private static IConfigurationProvider providerOf(Configuration configuration)
    {
        return (IConfigurationProvider)Proxy.newProxyInstance(
            IConfigurationProvider.class.getClassLoader(),
            new Class<?>[] {IConfigurationProvider.class}, (proxy, method, args) -> {
                if ("getConfiguration".equals(method.getName())) //$NON-NLS-1$
                {
                    return configuration;
                }
                if (method.getDeclaringClass() == Object.class)
                {
                    switch (method.getName())
                    {
                    case "toString": //$NON-NLS-1$
                        return "configuration provider of the test"; //$NON-NLS-1$
                    case "hashCode": //$NON-NLS-1$
                        return Integer.valueOf(System.identityHashCode(proxy));
                    default:
                        return Boolean.valueOf(proxy == args[0]);
                    }
                }
                throw new UnsupportedOperationException(method.getName());
            });
    }

    /**
     * A tracker that hands out the given provider, the way the activator's own tracker hands out
     * the EDT service.
     *
     * @param provider the provider to hand out
     * @return the tracker
     */
    private static ServiceTracker<IConfigurationProvider, IConfigurationProvider> trackerOf(
        IConfigurationProvider provider)
    {
        return new ServiceTracker<IConfigurationProvider, IConfigurationProvider>(
            FrameworkUtil.getBundle(AModelAnswerKeepsCallerValuesAsDataTest.class).getBundleContext(),
            IConfigurationProvider.class, null)
        {
            @Override
            public IConfigurationProvider getService()
            {
                return provider;
            }
        };
    }
}
