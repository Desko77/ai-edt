/**
 * AI-EDT Ordinary Form Editor - Tests
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Path;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.ScrollBar;
import org.eclipse.swt.widgets.Scrollable;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.part.EditorPart;
import org.eclipse.ui.part.FileEditorInput;
import org.junit.After;
import org.junit.Test;

import ru.aiedt.mcp.oform.session.FormEditingSession;

/** Checks real editor chrome using an unopened shell and synthetic ordinary-form data. */
public class OrdinaryFormEditorNarrowChromeTest
{
    // Physical pixels on the reference display at 120 DPI, not SWT layout units.
    private static final int REFERENCE_DPI = 120;
    private static final int NARROW = 554;
    private static final int WIDE = 1350;
    private static final String FIRST = "Страница1"; //$NON-NLS-1$
    private static final String SECOND = "Second page"; //$NON-NLS-1$
    private static final String LONG = "Second page with a substantially longer caption"; //$NON-NLS-1$
    private static final String DEFAULT_ZOOM = "100%"; //$NON-NLS-1$
    private static final String OPENED = "// opened"; //$NON-NLS-1$
    private static final String DRAFT = "// local draft"; //$NON-NLS-1$
    private static final String FOREIGN = "// external version"; //$NON-NLS-1$

    private Display display;
    private Shell shell;
    private OrdinaryFormEditor editor;
    private FormEditingSession session;
    private CaseFile form;
    private List<Control> controls;
    private Combo pages;
    private Combo zoom;

    @After
    public void disposeEditor() throws Exception
    {
        try
        {
            if (editor != null) { editor.dispose(); }
            // No registry entry owns the detached session, so it cannot clear its undo context.
            if (session != null)
            {
                Method clearHistory = FormEditingSession.class.getDeclaredMethod("disposeHistory"); //$NON-NLS-1$
                clearHistory.setAccessible(true);
                clearHistory.invoke(session);
            }
        }
        finally
        {
            if (shell != null) { shell.dispose(); }
        }
    }

    @Test
    public void theWholeZoomComboFitsThroughRepeatedResize() throws Exception
    {
        openForm(SECOND);
        assertArrayEquals(new String[] {FIRST, SECOND}, pages.getItems());
        int step = 0;
        List<String> clipped = new ArrayList<>();
        for (int width : new int[] {WIDE, NARROW, WIDE, NARROW})
        {
            resize(width);
            recordZoomClipping(clipped, "resize " + ++step + " at reference width " + width); //$NON-NLS-1$ //$NON-NLS-2$
        }
        assertTrue("whole Zoom combo (including its arrow) clipped on " + clipped, clipped.isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void aLongUnselectedPageTitleDoesNotCrowdOutZoom() throws Exception
    {
        openForm(LONG);
        assertArrayEquals(new String[] {FIRST, LONG}, pages.getItems());
        List<String> clipped = new ArrayList<>();
        for (int width : new int[] {900, NARROW})
        {
            resize(width);
            assertEquals("the long caption is not selected", FIRST, pages.getText()); //$NON-NLS-1$
            recordZoomClipping(clipped, "reference width " + width); //$NON-NLS-1$
        }
        assertTrue("whole Zoom combo (including its arrow) clipped with a long unselected caption: " + clipped, //$NON-NLS-1$
            clipped.isEmpty());
    }

    @Test
    public void discardFitsWhenAConflictEnablesIt() throws Exception
    {
        openForm(SECOND);
        Button discard = find(Button.class, b -> b.getText().equals("Discard my changes")); //$NON-NLS-1$
        assertFalse("Discard is disabled before a conflict", discard.isEnabled()); //$NON-NLS-1$
        FormEditingSession.Edit edit = session.editModule(DRAFT);
        assertTrue(edit.message, edit.done);
        form.bytes = container(SECOND, FOREIGN);
        assertTrue("external bytes conflict with the held draft", session.hasConflict()); //$NON-NLS-1$
        pump(); // the real session listener refreshes the editor against the changed bytes

        resize(NARROW);
        assertEquals(DRAFT, session.moduleText());
        assertTrue("Discard is enabled in conflict chrome", discard.isEnabled()); //$NON-NLS-1$
        assertInsidePane("Discard my changes in conflict chrome", discard); //$NON-NLS-1$
        assertTrue("Discard has room for its whole caption and border: " + geometry(discard), //$NON-NLS-1$
            discard.getSize().x >= discard.computeSize(SWT.DEFAULT, SWT.DEFAULT, true).x);
    }

    @Test
    public void navigationShowsTheFullSearchInstruction() throws Exception
    {
        openForm(SECOND);
        resize(NARROW);
        Text search = search();
        Label instruction = find(Label.class,
            l -> l.getText().contains("name or caption") && paneOf(l) == paneOf(search)); //$NON-NLS-1$
        assertInsidePane("navigation search instruction", instruction); //$NON-NLS-1$
        Point size = instruction.getSize();
        int widthHint = (instruction.getStyle() & SWT.WRAP) != 0 ? size.x : SWT.DEFAULT;
        Point required = instruction.computeSize(widthHint, SWT.DEFAULT, true);
        assertTrue("navigation search instruction needs " + required + " but has " + size, //$NON-NLS-1$ //$NON-NLS-2$
            size.x >= required.x && size.y >= required.y);
    }

    @Test
    public void theSearchPromptFitsBetweenTheSearchFieldAffordances() throws Exception
    {
        openForm(SECOND);
        resize(NARROW);
        Text search = search();
        assertTrue("a blank search has a nonempty prompt", search.getText().isEmpty() && !search.getMessage().isBlank()); //$NON-NLS-1$
        GC gc = new GC(search);
        try
        {
            Point glyphs = gc.textExtent(search.getMessage());
            // Measure the required outer width of the actual cue (including native trim), not
            // computeSize's preferred width for the field, which may reserve extra editing room.
            Rectangle required = search.computeTrim(0, 0, glyphs.x, glyphs.y);
            Rectangle visible = visibleInPane(search);
            assertTrue("navigation prompt needs " + required.width + " SWT units with search trim, but only " //$NON-NLS-1$ //$NON-NLS-2$
                + visible.width + " are visible: " + geometry(search), visible.width >= required.width); //$NON-NLS-1$
        }
        finally
        {
            gc.dispose();
        }
        assertInsidePane("navigation search field", search); //$NON-NLS-1$
    }

    @Test
    public void changingOnlyTheSashReflowsEachCenterGroupAtItsOwnFit() throws Exception
    {
        openForm(SECOND);
        resize(WIDE);
        Label pageLabel = label("Root page:"); //$NON-NLS-1$
        Label zoomLabel = label("Zoom:"); //$NON-NLS-1$
        Button undo = button("Undo"); //$NON-NLS-1$
        Button discard = button("Discard my changes"); //$NON-NLS-1$
        int selectorFit = boundsInPane(zoom).x + zoom.getSize().x;
        int actionFit = boundsInPane(discard).x + discard.getSize().x;
        assertTrue("fixture separates the two breakpoints", actionFit < selectorFit); //$NON-NLS-1$
        int editorWidth = shell.getClientArea().width;
        int navWidth = paneOf(search()).getClientArea().width;

        // Leave two units on each side so SashForm's fractional rounding cannot cross the boundary.
        setPaneWidths(navWidth, selectorFit + 2);
        assertSameRow(pageLabel, zoomLabel);
        assertInsidePane("Zoom at its wide fit", zoom); //$NON-NLS-1$
        setPaneWidths(navWidth, selectorFit - 2);
        assertBelow(pageLabel, zoomLabel);
        assertSameRow(undo, discard);
        assertInsidePane("Zoom after selector reflow", zoom); //$NON-NLS-1$
        setPaneWidths(navWidth, actionFit - 2);
        assertBelow(undo, discard);
        assertInsidePane("Discard after action reflow", discard); //$NON-NLS-1$
        setPaneWidths(navWidth, selectorFit + 2);
        assertSameRow(pageLabel, zoomLabel);
        assertSameRow(undo, discard);
        assertEquals(editorWidth, shell.getClientArea().width);
    }

    @Test
    public void aLongSelectedTitleRemainsAvailableWithoutChangingTheNativeItems() throws Exception
    {
        openForm(LONG);
        resize(NARROW);
        pages.select(1);
        pages.notifyListeners(SWT.Selection, new Event());
        assertArrayEquals(new String[] {FIRST, LONG}, pages.getItems());
        assertEquals(1, pages.getSelectionIndex());
        assertEquals(LONG, pages.getToolTipText());
        assertTrue((pages.getStyle() & SWT.READ_ONLY) != 0);
        assertTrue("long selected title is contained, not hidden", fullyInsidePane(pages)); //$NON-NLS-1$
        assertTrue("native display width is capped", pages.getSize().x < pages.computeSize(SWT.DEFAULT, SWT.DEFAULT, true).x); //$NON-NLS-1$
        pages.select(0);
        pages.notifyListeners(SWT.Selection, new Event());
        assertEquals(FIRST, pages.getToolTipText());
    }

    @Test
    public void belowMinimumChromeScrollsLocallyAndRecovers() throws Exception
    {
        openForm(SECOND);
        resize(WIDE);
        Button discard = button("Discard my changes"); //$NON-NLS-1$
        Text search = search();
        int wideCenter = paneOf(zoom).getClientArea().width;
        int wideNav = paneOf(search).getClientArea().width;
        int actionMinimum = discard.computeSize(SWT.DEFAULT, SWT.DEFAULT, true).x;
        setPaneWidths(wideNav, actionMinimum - 2);
        assertNotNull("below a single action's width, center chrome needs local overflow", overflowOf(discard)); //$NON-NLS-1$
        assertTrue("the center does not widen over its sash", paneOf(zoom).getClientArea().width < actionMinimum); //$NON-NLS-1$
        assertTrue(discard.getSize().x >= actionMinimum);
        assertEquals(null, overflowOf(search));
        setPaneWidths(40, wideCenter);
        assertEquals(null, overflowOf(discard));
        ScrollBar filterBar = overflowOf(search);
        assertNotNull("the filter, not the navigation pane or tree, scrolls", filterBar); //$NON-NLS-1$
        Rectangle before = boundsInPane(search);
        filterBar.setSelection(filterBar.getMaximum() - filterBar.getThumb());
        filterBar.notifyListeners(SWT.Selection, new Event());
        assertTrue(boundsInPane(search).x < before.x);
        setPaneWidths(wideNav, wideCenter);
        assertEquals(null, overflowOf(search));
        assertEquals(0, filterBar.getSelection());
        assertInsidePane("restored search", search); //$NON-NLS-1$
    }

    @Test
    public void referenceWidthFitsAtOnePointLargerWithoutResettingState() throws Exception
    {
        openForm(SECOND);
        resize(WIDE);
        Text search = search();
        Label instruction = label("&Find element by name or caption:"); //$NON-NLS-1$
        Control[] chrome = { search, instruction, pages, zoom, label("Root page:"), label("Zoom:"), //$NON-NLS-1$ //$NON-NLS-2$
            button("Undo"), button("Redo"), button("Save"), button("Discard my changes") }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        var fontData = pages.getFont().getFontData()[0];
        fontData.setHeight(fontData.getHeight() + 1);
        Font font = new Font(display, fontData);
        shell.addListener(SWT.Dispose, e -> font.dispose());
        for (Control control : chrome) { control.setFont(font); }
        search.setText("filter query"); //$NON-NLS-1$
        search.setSelection(2, 6);
        pages.select(1);
        pages.notifyListeners(SWT.Selection, new Event());
        zoom.select(3);
        zoom.notifyListeners(SWT.Selection, new Event());
        FormEditingSession.Edit edit = session.editModule(DRAFT);
        assertTrue(edit.message, edit.done);
        pump();
        List<Boolean> enablement = Arrays.stream(chrome).map(Control::isEnabled).toList();
        int[] events = {0};
        for (Control control : chrome) { control.addListener(SWT.Selection, e -> events[0]++); }
        search.addListener(SWT.Modify, e -> events[0]++);
        for (int width : new int[] {NARROW, WIDE, NARROW})
        {
            resize(width);
            List<Rectangle> positions = Arrays.stream(chrome).map(this::boundsInPane).toList();
            resize(width);
            assertEquals("unchanged inputs settle to the same bounds", positions, //$NON-NLS-1$
                Arrays.stream(chrome).map(this::boundsInPane).toList());
            for (Control control : chrome)
            {
                assertInsidePane("larger-font chrome", control); //$NON-NLS-1$
                assertEquals(null, overflowOf(control));
            }
            for (int i = 0; i < chrome.length; i++)
            {
                for (int j = i + 1; j < chrome.length; j++)
                {
                    if (paneOf(chrome[i]) == paneOf(chrome[j]))
                    {
                        assertFalse("chrome must not overlap", positions.get(i).intersects(positions.get(j))); //$NON-NLS-1$
                    }
                }
            }
            assertTrue("both reference titles have native preferred space", //$NON-NLS-1$
                pages.getSize().x >= pages.computeSize(SWT.DEFAULT, SWT.DEFAULT, true).x);
            assertTrue(zoomHasRoomForItems());
            assertEquals(width == WIDE ? "Name or caption" : "Find", search.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
            Point glyphs = textExtent(search, search.getMessage());
            assertTrue("cue fits even with a nonempty search and cancel affordance", //$NON-NLS-1$
                search.getSize().x >= search.computeTrim(0, 0, glyphs.x, glyphs.y).width);
            assertTrue(instruction.getSize().y >= instruction.computeSize(instruction.getSize().x, SWT.DEFAULT, true).y);
            assertSame(search, findCurrentSearch());
        }
        assertEquals("filter query", search.getText()); //$NON-NLS-1$
        assertEquals(new Point(2, 6), search.getSelection());
        assertArrayEquals(new String[] {FIRST, SECOND}, pages.getItems());
        assertEquals(1, pages.getSelectionIndex());
        assertEquals("125%", zoom.getText()); //$NON-NLS-1$
        assertEquals(enablement, Arrays.stream(chrome).map(Control::isEnabled).toList());
        assertEquals(0, events[0]);
        assertTrue(session.isDirty());
        assertEquals(DRAFT, session.moduleText());
    }

    private void setPaneWidths(int navigation, int center)
    {
        SashForm sash = (SashForm)paneOf(zoom).getParent();
        int inspector = sash.getClientArea().width - 2 * sash.getSashWidth() - navigation - center;
        sash.setWeights(navigation, center, inspector);
        pump();
        assertTrue(Math.abs(navigation - paneOf(search()).getClientArea().width) <= 1);
        assertTrue(Math.abs(center - paneOf(zoom).getClientArea().width) <= 1);
    }

    private void assertSameRow(Control first, Control second)
    {
        Rectangle a = boundsInPane(first);
        Rectangle b = boundsInPane(second);
        assertTrue("same row, in order: " + a + " then " + b, //$NON-NLS-1$ //$NON-NLS-2$
            b.x >= a.x + a.width && a.y < b.y + b.height && b.y < a.y + a.height);
    }

    private void assertBelow(Control first, Control second)
    {
        Rectangle a = boundsInPane(first);
        Rectangle b = boundsInPane(second);
        assertTrue("next row: " + a + " then " + b, b.y >= a.y + a.height); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static ScrollBar overflowOf(Control child)
    {
        Composite pane = paneOf(child);
        for (Scrollable parent = child.getParent(); parent != pane; parent = parent.getParent())
        {
            ScrollBar bar = parent.getHorizontalBar();
            if (bar != null && bar.getVisible()) { return bar; }
        }
        return null;
    }

    private static Point textExtent(Control control, String text)
    {
        GC gc = new GC(control);
        try { return gc.textExtent(text); }
        finally { gc.dispose(); }
    }

    private Label label(String text) { return find(Label.class, l -> l.getText().equals(text)); }

    private Button button(String text) { return find(Button.class, b -> b.getText().equals(text)); }

    private Text findCurrentSearch()
    {
        controls.clear();
        collect(shell, controls);
        return search();
    }

    private Text search()
    {
        return find(Text.class, t -> (t.getStyle() & SWT.SEARCH) != 0);
    }

    private void recordZoomClipping(List<String> clipped, String context)
    {
        assertZoomSelection();
        if (!fullyInsidePane(zoom) || !zoomHasRoomForItems())
        {
            clipped.add(context + ": " + geometry(zoom)); //$NON-NLS-1$
        }
    }

    private void assertZoomSelection()
    {
        assertEquals(DEFAULT_ZOOM, zoom.getText());
        assertTrue("Zoom is enabled", zoom.isEnabled()); //$NON-NLS-1$
    }

    private boolean zoomHasRoomForItems()
    {
        // Unlike the page combo, Zoom has a fixed, short item list. A box squeezed below
        // its native preferred width does not count as a fully usable selector.
        return zoom.getSize().x >= zoom.computeSize(SWT.DEFAULT, SWT.DEFAULT, true).x;
    }

    private void openForm(String second) throws Exception
    {
        display = Display.getDefault();
        shell = new Shell(display, SWT.NO_TRIM);
        shell.setLayout(new FillLayout());
        form = new CaseFile(container(second, OPENED));
        IFile input = form.file();

        // The public editor init registers a workspace resource listener. This detached real
        // session exercises the editor refresh without starting Eclipse Resources or a workbench.
        var ctor = FormEditingSession.class.getDeclaredConstructor(IFile.class);
        ctor.setAccessible(true);
        session = ctor.newInstance(input);
        editor = new OrdinaryFormEditor();
        Method setInput = EditorPart.class.getDeclaredMethod("setInput", IEditorInput.class); //$NON-NLS-1$
        setInput.setAccessible(true);
        setInput.invoke(editor, new FileEditorInput(input));
        var sessionField = OrdinaryFormEditor.class.getDeclaredField("session"); //$NON-NLS-1$
        sessionField.setAccessible(true);
        sessionField.set(editor, session);
        editor.createPartControl(shell);
        controls = new ArrayList<>();
        collect(shell, controls);
        pages = find(Combo.class, c -> Arrays.asList(c.getItems()).contains(FIRST));
        zoom = find(Combo.class, c -> DEFAULT_ZOOM.equals(c.getText()));
        assertTrue("the fixture was read", pages.isEnabled()); //$NON-NLS-1$
    }

    private void resize(int referenceWidth)
    {
        // Display.getDPI() is the density expressed in SWT coordinates. Where SWT scales in
        // points, it already accounts for that conversion; do not divide by monitor zoom again.
        Point dpi = display.getDPI();
        int width = Math.round(referenceWidth * dpi.x / (float)REFERENCE_DPI);
        shell.setSize(width, Math.round(786 * dpi.y / (float)REFERENCE_DPI));
        shell.layout(true, true);
        pump();
        assertEquals("editor client width in SWT units", width, shell.getClientArea().width); //$NON-NLS-1$
        assertFalse("the test shell never becomes visible", shell.getVisible()); //$NON-NLS-1$
    }

    private void pump()
    {
        while (display.readAndDispatch())
        {
            // Dispatch the editor's queued refreshes in the unopened shell.
        }
    }

    private void assertInsidePane(String name, Control child)
    {
        assertTrue(name + " must be shown and wholly inside its pane: " + geometry(child), fullyInsidePane(child)); //$NON-NLS-1$
    }

    private boolean fullyInsidePane(Control child)
    {
        Rectangle bounds = boundsInPane(child);
        return child.getVisible() && bounds.width > 0 && bounds.height > 0 && bounds.equals(visibleInPane(child));
    }

    private String geometry(Control child)
    {
        return "bounds=" + boundsInPane(child) + ", visible=" + visibleInPane(child) //$NON-NLS-1$ //$NON-NLS-2$
            + ", pane=" + paneOf(child).getClientArea() + ", editor=" + shell.getClientArea() //$NON-NLS-1$ //$NON-NLS-2$
            + ", SWT DPI=" + display.getDPI(); //$NON-NLS-1$
    }

    private Rectangle boundsInPane(Control child)
    {
        return display.map(child.getParent(), paneOf(child), child.getBounds());
    }

    private Rectangle visibleInPane(Control child)
    {
        Composite pane = paneOf(child);
        Rectangle visible = boundsInPane(child);
        for (Composite parent = child.getParent(); parent != pane; parent = parent.getParent())
        {
            if (!parent.getVisible()) { return new Rectangle(0, 0, 0, 0); }
            visible = visible.intersection(display.map(parent, pane, parent.getClientArea()));
        }
        return visible.intersection(pane.getClientArea());
    }

    private static Composite paneOf(Control child)
    {
        for (Composite parent = child.getParent(); parent != null; parent = parent.getParent())
        {
            if (parent.getParent() instanceof SashForm) { return parent; }
        }
        return null;
    }

    private <T extends Control> T find(Class<T> type, Predicate<T> matches)
    {
        List<T> found = controls.stream().filter(type::isInstance).map(type::cast)
            .filter(child -> paneOf(child) != null).filter(matches).toList();
        assertEquals("find exactly one matching " + type.getSimpleName(), 1, found.size()); //$NON-NLS-1$
        return found.get(0);
    }

    private static void collect(Composite parent, List<Control> children)
    {
        for (Control child : parent.getChildren())
        {
            children.add(child);
            if (child instanceof Composite composite) { collect(composite, children); }
        }
    }

    private static byte[] container(String second, String module) throws Exception
    {
        // The ordinary-forms bundle exports its session API only. Use its actual container writer
        // through that bundle's class loader, without adding a production export for a test.
        ClassLoader loader = FormEditingSession.class.getClassLoader();
        Class<?> v8 = loader.loadClass("ru.aiedt.mcp.oform.V8Container"); //$NON-NLS-1$
        Class<?> ordinary = loader.loadClass("ru.aiedt.mcp.oform.OrdinaryFormFile"); //$NON-NLS-1$
        Object file = ordinary.getMethod("of", java.nio.file.Path.class, v8, byte[].class) //$NON-NLS-1$
            .invoke(null, null, v8.getMethod("empty").invoke(null), null); //$NON-NLS-1$
        // Minimal version-27 layout: the root panel with two named pages and no elements.
        String layout = """
            {27,{16,{{1,1,{"en","Test form"}}},
            {09ccdc77-ea1a-4a6d-ab1c-3435eada2433,{1,2,
            {3,{1,1,{"en","%s"}},{3,0},-1,1,1,"PageOne",1},
            {3,{1,1,{"en","%s"}},{3,0},-1,1,1,"PageTwo",1}}, {0}},400,300}}
            """.formatted(FIRST, second); //$NON-NLS-1$
        ordinary.getMethod("setFormText", String.class).invoke(file, layout); //$NON-NLS-1$
        ordinary.getMethod("setModuleText", String.class).invoke(file, module); //$NON-NLS-1$
        return (byte[])ordinary.getMethod("toBytes").invoke(file); //$NON-NLS-1$
    }

    /** In-memory bytes at the resource boundary; no real project, file, or resource registration. */
    private static final class CaseFile
    {
        private byte[] bytes;

        CaseFile(byte[] bytes) { this.bytes = bytes; }

        IFile file()
        {
            // At the project root there is no sibling module to resolve. The in-memory project
            // also serves as the file's parent; neither resource points to anything on disk.
            ClassLoader loader = IFile.class.getClassLoader();
            Path path = new Path("/OrdinaryFormEditorNarrowChromeTest/Form.oform"); //$NON-NLS-1$
            IProject project = (IProject)Proxy.newProxyInstance(loader, new Class<?>[] {IProject.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getLocation" -> null; //$NON-NLS-1$
                    case "getName" -> path.segment(0); //$NON-NLS-1$
                    default -> throw new UnsupportedOperationException(method.getName());
                });
            return (IFile)Proxy.newProxyInstance(loader, new Class<?>[] {IFile.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getProject", "getParent" -> project; //$NON-NLS-1$ //$NON-NLS-2$
                    case "getLocation" -> null; //$NON-NLS-1$
                    case "getProjectRelativePath" -> path.removeFirstSegments(1).makeRelative(); //$NON-NLS-1$
                    case "getFullPath" -> path; //$NON-NLS-1$
                    case "getModificationStamp" -> 1L; //$NON-NLS-1$
                    case "getContents" -> new ByteArrayInputStream(bytes); //$NON-NLS-1$
                    case "exists" -> true; //$NON-NLS-1$
                    case "equals" -> proxy == args[0]; //$NON-NLS-1$
                    case "hashCode" -> System.identityHashCode(proxy); //$NON-NLS-1$
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        }
    }
}
