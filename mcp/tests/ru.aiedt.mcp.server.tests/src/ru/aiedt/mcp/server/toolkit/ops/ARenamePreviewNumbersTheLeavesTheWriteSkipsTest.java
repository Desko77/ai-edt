/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.CompositeChange;
import org.eclipse.text.edits.MultiTextEdit;
import org.eclipse.text.edits.ReplaceEdit;
import org.eclipse.text.edits.TextEdit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.util.tracker.ServiceTracker;

import com._1c.g5.v8.dt.bsl.model.BslFactory;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.md.refactoring.core.IMdRefactoringService;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.INativeChangeRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.RefactoringStatus;
import com._1c.g5.v8.dt.refactoring.core.ltk.BmObjectTextContentChange;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.support.ModelEditabilityGuard;

/**
 * The preview and the write number the same leaves. A number shown in the dry run must switch off
 * exactly the leaf whose rows carry it, whatever number of text edits that leaf holds: one leaf
 * with three edits is one change to the write, so it is one number in the preview, and an empty
 * composite takes no number in either.
 * <p>
 * The native change is a BmObjectTextContentChange over a standalone BSL module, so the three
 * edits are read from the change's own content and the test needs no EDT project or module index.
 * </p>
 */
public class ARenamePreviewNumbersTheLeavesTheWriteSkipsTest
{
    private static final String PROJECT = "AiEdtRenamePreviewNumbers"; //$NON-NLS-1$

    private static final String FORMER = "Order"; //$NON-NLS-1$

    private static final String MANY_EDITS = "ThreeEdits"; //$NON-NLS-1$

    private static final String PLAIN = "Plain"; //$NON-NLS-1$

    private static final String REGULAR = "Rename the object itself"; //$NON-NLS-1$

    private Configuration configuration;

    private Object previousConfigTracker;

    private Object previousServiceTracker;

    private final Map<String, Boolean> enabledAtPerform = new HashMap<>();

    @Before
    public void buildModelAndStandalone() throws Exception
    {
        assertEquals("the fixture carries the former name on lines 4, 7 and 8", List.of(4, 7, 8), //$NON-NLS-1$
            linesOfOccurrence());
        configuration = MdClassFactory.eINSTANCE.createConfiguration();
        configuration.setName("TestConfiguration"); //$NON-NLS-1$
        Document order = MdClassFactory.eINSTANCE.createDocument();
        order.setName(FORMER);
        configuration.getDocuments().add(order);

        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        IProject project = workspace.getRoot().getProject(PROJECT);
        if (project.exists())
        {
            project.delete(true, true, new NullProgressMonitor());
        }
        project.create(workspace.newProjectDescription(PROJECT), new NullProgressMonitor());
        project.open(new NullProgressMonitor());

        IConfigurationProvider configProvider = (IConfigurationProvider)Proxy.newProxyInstance(
            IConfigurationProvider.class.getClassLoader(),
            new Class<?>[] {IConfigurationProvider.class}, (proxy, method, args) -> {
                if ("getConfiguration".equals(method.getName()) && args != null && args.length == 1 //$NON-NLS-1$
                    && args[0] == project)
                {
                    return configuration;
                }
                return objectMethod(proxy, method, args, "synthetic configuration provider"); //$NON-NLS-1$
            });
        IMdRefactoringService refactoringService = (IMdRefactoringService)Proxy.newProxyInstance(
            IMdRefactoringService.class.getClassLoader(),
            new Class<?>[] {IMdRefactoringService.class}, (proxy, method, args) -> {
                if ("createMdObjectRenameRefactoring".equals(method.getName())) //$NON-NLS-1$
                {
                    return List.of(refactoringWithLeaves());
                }
                return objectMethod(proxy, method, args, "synthetic rename refactoring service"); //$NON-NLS-1$
            });

        BundleContext context = FrameworkUtil.getBundle(getClass()).getBundleContext();
        Activator activator = Activator.getDefault();
        Field configTrackerField = Activator.class.getDeclaredField("configurationProviderTracker"); //$NON-NLS-1$
        configTrackerField.setAccessible(true);
        Field serviceTrackerField = Activator.class.getDeclaredField("mdRefactoringServiceTracker"); //$NON-NLS-1$
        serviceTrackerField.setAccessible(true);
        previousConfigTracker = configTrackerField.get(activator);
        previousServiceTracker = serviceTrackerField.get(activator);
        ServiceTracker<IConfigurationProvider, IConfigurationProvider> configTracker =
            new ServiceTracker<IConfigurationProvider, IConfigurationProvider>(
                context, IConfigurationProvider.class, null)
            {
                @Override
                public IConfigurationProvider getService()
                {
                    return configProvider;
                }
            };
        ServiceTracker<IMdRefactoringService, IMdRefactoringService> serviceTracker =
            new ServiceTracker<IMdRefactoringService, IMdRefactoringService>(
                context, IMdRefactoringService.class, null)
            {
                @Override
                public IMdRefactoringService getService()
                {
                    return refactoringService;
                }
            };
        configTrackerField.set(activator, configTracker);
        serviceTrackerField.set(activator, serviceTracker);
        ModelEditabilityGuard.useProbeForTest((p, judged) -> {
            ModelEditabilityGuard.Editability answer = new ModelEditabilityGuard.Editability();
            answer.answered = true;
            answer.canEdit = true;
            answer.userMode = "ChangesAllowed"; //$NON-NLS-1$
            return answer;
        });
    }

    @After
    public void restoreStandalone() throws Exception
    {
        ModelEditabilityGuard.useProbeForTest(null);
        Activator activator = Activator.getDefault();
        Field configTrackerField = Activator.class.getDeclaredField("configurationProviderTracker"); //$NON-NLS-1$
        configTrackerField.setAccessible(true);
        Field serviceTrackerField = Activator.class.getDeclaredField("mdRefactoringServiceTracker"); //$NON-NLS-1$
        serviceTrackerField.setAccessible(true);
        configTrackerField.set(activator, previousConfigTracker);
        serviceTrackerField.set(activator, previousServiceTracker);
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(PROJECT);
        if (project.exists())
        {
            project.delete(true, true, new NullProgressMonitor());
        }
    }

    /**
     * Every leaf's preview number is the number the write uses for that leaf: passing it in
     * disableIndices switches that leaf and no other. The three edits of one leaf share one
     * number, and the regular item is numbered after the leaves of its native neighbour.
     */
    @Test
    public void thePreviewNumberOfALeafIsTheNumberTheWriteUsesForIt() throws Exception
    {
        Map<String, Set<Integer>> previewNumbers = previewNumbersByLeaf();
        assertEquals("the leaf with three edits shows one number on all its rows: " + previewNumbers, //$NON-NLS-1$
            1, previewNumbers.get(MANY_EDITS).size());
        assertEquals("the plain leaf shows one number", 1, previewNumbers.get(PLAIN).size()); //$NON-NLS-1$
        assertEquals("the regular item shows one number", 1, previewNumbers.get(REGULAR).size()); //$NON-NLS-1$

        int many = previewNumbers.get(MANY_EDITS).iterator().next();
        int plain = previewNumbers.get(PLAIN).iterator().next();
        int regular = previewNumbers.get(REGULAR).iterator().next();
        assertEquals("the empty composite takes no number: leaves are numbered 0, 1, then the item 2", //$NON-NLS-1$
            List.of(0, 1, 2), List.of(many, plain, regular));

        for (int index = 0; index <= regular; index++)
        {
            run(Boolean.TRUE, Set.of(index));
            assertEquals("number " + index + " switches off the leaf the preview numbers " + index, //$NON-NLS-1$
                expectedDisabled(index, many, plain), disabledAtPerform());
        }
    }

    /**
     * The rows of the leaf with three edits carry the line numbers of its three edits, so the
     * places of one change stay visible although they share a number.
     */
    @Test
    public void everyPlaceOfANumberedLeafIsListed() throws Exception
    {
        List<String[]> manyRows = rowsWithDescription(tableRows(run(Boolean.FALSE, Set.of())), MANY_EDITS);
        assertEquals("the three edits are three rows", 3, manyRows.size()); //$NON-NLS-1$
        assertEquals(List.of("4", "7", "8"), //$NON-NLS-1$
            List.of(manyRows.get(0)[3], manyRows.get(1)[3], manyRows.get(2)[3]));
    }

    /**
     * The exact text search is driven by reflective EDT calls and its outcome is stated. On this
     * bare project every call resolves on the EDT platform the tests run against and the search
     * stops at the missing text index; a signature the platform does not have would leave the
     * search "not performed" instead. A status other than "searched" is said in the answer, so a
     * short list never reads as a complete one.
     */
    @Test
    public void theExactSearchReachesTheIndexCheckAndItsShortfallIsStated() throws Exception
    {
        String preview = run(Boolean.FALSE, Set.of());
        Matcher status = Pattern.compile("(?m)^exactSearch: (\\w+)").matcher(preview); //$NON-NLS-1$
        assertTrue(preview, status.find());
        assertEquals("every reflective step resolves; the bare project has no text index", //$NON-NLS-1$
            "noModuleIndex", status.group(1));
        assertTrue(preview, preview.contains("> ⚠️ Exact-text search was not run: EDT has no main text search index")); //$NON-NLS-1$
        assertTrue(preview, preview.contains("may be missing from the list")); //$NON-NLS-1$
        assertTrue("a short search is a warning, not a refusal: the preview is still a preview", //$NON-NLS-1$
            preview.contains("action: preview")); //$NON-NLS-1$
        assertTrue("no exact match was found, so nothing is listed as left alone by the rename", //$NON-NLS-1$
            preview.contains("debugExactMatches: 0")); //$NON-NLS-1$
    }

    /**
     * Which leaves number {@code index} must switch off, given the preview's numbering.
     */
    private static Set<String> expectedDisabled(int index, int many, int plain)
    {
        Set<String> expected = new HashSet<>();
        if (index == many)
        {
            expected.add(MANY_EDITS);
        }
        if (index == plain)
        {
            expected.add(PLAIN);
        }
        return expected;
    }

    private Set<String> disabledAtPerform()
    {
        Set<String> disabled = new HashSet<>();
        for (Map.Entry<String, Boolean> entry : enabledAtPerform.entrySet())
        {
            if (!entry.getValue())
            {
                disabled.add(entry.getKey());
            }
        }
        return disabled;
    }

    /**
     * Runs the preview and reads the number of every row, grouped by the leaf it describes.
     */
    private Map<String, Set<Integer>> previewNumbersByLeaf() throws Exception
    {
        Map<String, Set<Integer>> numbers = new HashMap<>();
        for (String[] row : tableRows(run(Boolean.FALSE, Set.of())))
        {
            String description = row[2];
            if (MANY_EDITS.equals(description) || PLAIN.equals(description) || REGULAR.equals(description)) //$NON-NLS-1$
            {
                numbers.computeIfAbsent(description, key -> new HashSet<>())
                    .add(Integer.valueOf(row[0]));
            }
        }
        return numbers;
    }

    /**
     * The data rows of the change table: index, kind, description, line, column, ...
     */
    private static List<String[]> tableRows(String markdown)
    {
        List<String[]> rows = new ArrayList<>();
        for (String line : markdown.split("\n")) //$NON-NLS-1$
        {
            if (!line.startsWith("| ")) //$NON-NLS-1$
            {
                continue;
            }
            String[] cells = line.substring(2, line.length() - 2).split(" \\| "); //$NON-NLS-1$
            if (cells.length >= 4 && cells[0].matches("\\d+")) //$NON-NLS-1$
            {
                rows.add(cells);
            }
        }
        return rows;
    }

    private static List<String[]> rowsWithDescription(List<String[]> rows, String description)
    {
        List<String[]> found = new ArrayList<>();
        for (String[] row : rows)
        {
            if (description.equals(row[2]))
            {
                found.add(row);
            }
        }
        return found;
    }

    private String run(Boolean confirm, Set<Integer> disableIndices) throws Exception
    {
        Method executeInternal = MetadataObjectRenamer.class.getDeclaredMethod("executeInternal", //$NON-NLS-1$
            String.class, String.class, String.class, boolean.class, Set.class, int.class);
        executeInternal.setAccessible(true);
        try
        {
            return (String)executeInternal.invoke(new MetadataObjectRenamer(), PROJECT, "Document.Order", //$NON-NLS-1$
                "Renamed", confirm, disableIndices, Integer.valueOf(0)); //$NON-NLS-1$
        }
        catch (InvocationTargetException failure)
        {
            Throwable cause = failure.getCause();
            if (cause instanceof Exception exception)
            {
                throw exception;
            }
            if (cause instanceof Error error)
            {
                throw error;
            }
            throw failure;
        }
    }

    /**
     * The text the edits point into: the former name on lines 4, 7 and 8.
     */
    private static String moduleText()
    {
        return "// probe module\n\nПроцедура Порядок()\n\tОбъект." + FORMER + " = 1;\nКонецПроцедуры\n\n" //$NON-NLS-1$
            + "// " + FORMER + " in a comment\nФункция " + FORMER + "() Экспорт\n\tВозврат 0;\nКонецФункции\n"; //$NON-NLS-1$
    }

    private static List<Integer> linesOfOccurrence()
    {
        List<Integer> lines = new ArrayList<>();
        String[] rows = moduleText().split("\n", -1); //$NON-NLS-1$
        for (int i = 0; i < rows.length; i++)
        {
            if (rows[i].contains(FORMER))
            {
                lines.add(Integer.valueOf(i + 1));
            }
        }
        return lines;
    }

    /**
     * Three replace edits, one per occurrence of the former name, over the text.
     */
    private static TextEdit threeEdits()
    {
        String text = moduleText();
        MultiTextEdit multi = new MultiTextEdit();
        int at = text.indexOf(FORMER);
        while (at >= 0)
        {
            multi.addChild(new ReplaceEdit(at, FORMER.length(), "Renamed")); //$NON-NLS-1$
            at = text.indexOf(FORMER, at + 1);
        }
        return multi;
    }

    /**
     * A text change over a standalone BSL module whose {@code uniqueName} feature carries the text.
     */
    private static BmObjectTextContentChange<Module> textChange(String name, TextEdit edit)
    {
        Module module = BslFactory.eINSTANCE.createModule();
        EStructuralFeature text = module.eClass().getEStructuralFeature("uniqueName"); //$NON-NLS-1$
        assertNotNull("a BSL module carries a string feature to hold the text in", text); //$NON-NLS-1$
        module.eSet(text, moduleText());
        return new BmObjectTextContentChange<>(name, module, text, edit);
    }

    /**
     * A refactoring whose one native item holds a composite with the three-edit leaf, an empty
     * composite and a plain leaf, followed by a regular item. Its perform records which leaves
     * are switched off at that moment.
     */
    private IRefactoring refactoringWithLeaves()
    {
        Change many = textChange(MANY_EDITS, threeEdits());
        Change plain = textChange(PLAIN, new MultiTextEdit());
        CompositeChange group = new CompositeChange("Group"); //$NON-NLS-1$
        group.add(many);
        group.add(new CompositeChange("Empty")); //$NON-NLS-1$
        group.add(plain);
        INativeChangeRefactoringItem nativeItem = new NativeItem("BSL modules", group, true); //$NON-NLS-1$
        IRefactoringItem regularItem = new RegularItem(REGULAR);
        return new IRefactoring()
        {
            @Override
            public String getTitle()
            {
                return "Rename Document.Order"; //$NON-NLS-1$
            }

            @Override
            public RefactoringStatus getStatus()
            {
                return new RefactoringStatus();
            }

            @Override
            public Collection<IRefactoringItem> getItems()
            {
                return List.of(nativeItem, regularItem);
            }

            @Override
            public void perform()
            {
                enabledAtPerform.put(MANY_EDITS, many.isEnabled());
                enabledAtPerform.put(PLAIN, plain.isEnabled());
            }
        };
    }

    /** A native item carrying the given LTK change. */
    private static final class NativeItem implements INativeChangeRefactoringItem
    {
        private final String name;
        private final Change change;
        private final boolean optional;

        NativeItem(String name, Change change, boolean optional)
        {
            this.name = name;
            this.change = change;
            this.optional = optional;
        }

        @Override
        public String getName()
        {
            return name;
        }

        @Override
        public boolean isOptional()
        {
            return optional;
        }

        @Override
        public Change getNativeChange()
        {
            return change;
        }

        @Override
        public boolean isChecked()
        {
            return true;
        }

        @Override
        public void setChecked(boolean checked)
        {
        }
    }

    /** A non-native item: not skippable, but numbered. */
    private static final class RegularItem implements IRefactoringItem
    {
        private final String name;

        RegularItem(String name)
        {
            this.name = name;
        }

        @Override
        public String getName()
        {
            return name;
        }

        @Override
        public boolean isOptional()
        {
            return false;
        }

        @Override
        public boolean isChecked()
        {
            return true;
        }

        @Override
        public void setChecked(boolean checked)
        {
        }
    }

    /**
     * What a proxy answers for the Object methods, or the default for any other unhandled method.
     */
    private static Object objectMethod(Object proxy, Method method, Object[] args, String description)
    {
        if ("hashCode".equals(method.getName())) //$NON-NLS-1$
        {
            return Integer.valueOf(System.identityHashCode(proxy));
        }
        if ("equals".equals(method.getName())) //$NON-NLS-1$
        {
            return Boolean.valueOf(proxy == (args == null || args.length == 0 ? null : args[0]));
        }
        if ("toString".equals(method.getName())) //$NON-NLS-1$
        {
            return description;
        }
        return defaultValue(method.getReturnType());
    }

    /**
     * The zero or null answer for a proxy method return type.
     */
    private static Object defaultValue(Class<?> type)
    {
        if (!type.isPrimitive())
        {
            return null;
        }
        if (type == boolean.class)
        {
            return Boolean.FALSE;
        }
        if (type == char.class)
        {
            return Character.valueOf('\0');
        }
        if (type == long.class)
        {
            return Long.valueOf(0L);
        }
        if (type == float.class)
        {
            return Float.valueOf(0f);
        }
        if (type == double.class)
        {
            return Double.valueOf(0d);
        }
        return Integer.valueOf(0);
    }
}
