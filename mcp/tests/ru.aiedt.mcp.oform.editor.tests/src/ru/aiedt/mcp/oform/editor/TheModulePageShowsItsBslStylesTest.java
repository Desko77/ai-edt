/**
 * AI-EDT Ordinary Form Editor - Tests
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * The module tab as the reader meets it: the four styles on the widget itself, refreshed by a key,
 * by undo and redo, by a text replaced from outside and by a read-only page - while the text, the
 * selection, the undo history and the form's draft stay exactly what they were.
 *
 * <p>The page lives on a shell no one opens; the keys are the widget's own text edits and the
 * buttons are the page's own, so what is measured is what the editor would do.</p>
 */
public class TheModulePageShowsItsBslStylesTest
{
    private static final String CRLF = "\r\n"; //$NON-NLS-1$

    private static final String SOURCE = String.join(CRLF, //$NON-NLS-1$
        "&НаКлиенте", //$NON-NLS-1$
        "Процедура Тест()", //$NON-NLS-1$
        "\t// note", //$NON-NLS-1$
        "\tА = \"строка с // не комментарием\";", //$NON-NLS-1$
        "КонецПроцедуры", //$NON-NLS-1$
        ""); //$NON-NLS-1$

    private Display display;

    private Shell shell;

    private FormModulePage page;

    @Before
    public void aHiddenModulePage()
    {
        display = Display.getDefault();
        shell = new Shell(display, SWT.NONE);
        page = new FormModulePage(shell);
        shell.setSize(640, 480);
        shell.layout();
    }

    @After
    public void thePageGoes()
    {
        if (shell != null && !shell.isDisposed())
        {
            shell.dispose();
        }
        if (display != null && !display.isDisposed())
        {
            pump();
        }
    }

    /** The four styles are on the widget, are four, and the plain text between them is left alone. */
    @Test
    public void theModuleShowsFourDistinctStyles()
    {
        RGB background = text().getBackground().getRGB();
        page.setText(SOURCE);
        pump();

        RGB directive = inkAt(text(), SOURCE.indexOf("&НаКлиенте")); //$NON-NLS-1$
        RGB keyword = inkAt(text(), SOURCE.indexOf("Процедура")); //$NON-NLS-1$
        RGB comment = inkAt(text(), SOURCE.indexOf("// note")); //$NON-NLS-1$
        RGB literal = inkAt(text(), SOURCE.indexOf("строка")); //$NON-NLS-1$

        assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.DIRECTIVE, background), directive);
        assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.KEYWORD, background), keyword);
        assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.COMMENT, background), comment);
        assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.STRING, background), literal);
        assertTrue("four styles, four inks", //$NON-NLS-1$
            distinct(Arrays.asList(directive, keyword, comment, literal)));
        assertNull("the procedure name keeps the widget's own color", //$NON-NLS-1$
            inkAt(text(), SOURCE.indexOf("Тест"))); //$NON-NLS-1$
        assertEquals("the comment marker inside the literal is part of the literal", literal, //$NON-NLS-1$
            inkAt(text(), SOURCE.indexOf("// не комментарием"))); //$NON-NLS-1$
        assertEquals(SOURCE, page.getText());
    }

    /** A key colors what it typed, and the retyping costs no step in the form's draft or history. */
    @Test
    public void typingRecolorsTheTextWithoutTouchingTheDraft()
    {
        AtomicInteger edits = new AtomicInteger();
        page.onEdit(edits::incrementAndGet);
        page.setText(SOURCE);
        pump();
        assertEquals("showing a text is not an edit", 0, edits.get()); //$NON-NLS-1$

        String typed = "// fresh"; //$NON-NLS-1$
        text().replaceTextRange(text().getCharCount(), 0, typed);
        pump();

        assertEquals(SOURCE + typed, page.getText());
        assertEquals("one key, one edit", 1, edits.get()); //$NON-NLS-1$
        assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.COMMENT,
            text().getBackground().getRGB()), inkAt(text(), SOURCE.length()));
        assertEquals("the repaint added no edit of its own", 1, edits.get()); //$NON-NLS-1$
    }

    /** Undo takes the color with the text, and redo brings both back. */
    @Test
    public void undoAndRedoTakeTheColorsWithTheText()
    {
        page.setText(SOURCE);
        pump();
        RGB comment = BslPresentation.colorFor(BslLexicalScanner.Kind.COMMENT,
            text().getBackground().getRGB());

        text().replaceTextRange(text().getCharCount(), 0, "// fresh"); //$NON-NLS-1$
        pump();

        press('z');
        pump();
        assertEquals(SOURCE, page.getText());
        assertEquals(comment, inkAt(text(), SOURCE.indexOf("// note"))); //$NON-NLS-1$

        press('y');
        pump();
        assertEquals(SOURCE + "// fresh", page.getText()); //$NON-NLS-1$
        assertEquals(comment, inkAt(text(), SOURCE.length()));
    }

    /** A text replaced from outside repaints from the new text and keeps the caret where it was. */
    @Test
    public void aTextReplacedFromOutsideRepaintsIt()
    {
        page.setText(SOURCE);
        pump();
        text().setCaretOffset(3);

        String replaced = "Функция Итог()" + CRLF + "\tВозврат 1;" + CRLF + "КонецФункции" + CRLF; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        page.setText(replaced);
        pump();

        assertEquals(replaced, page.getText());
        assertEquals("the caret stays where the reader left it", 3, text().getCaretOffset()); //$NON-NLS-1$
        RGB keyword = BslPresentation.colorFor(BslLexicalScanner.Kind.KEYWORD,
            text().getBackground().getRGB());
        assertEquals(keyword, inkAt(text(), replaced.indexOf("Функция"))); //$NON-NLS-1$
        assertEquals(keyword, inkAt(text(), replaced.indexOf("КонецФункции"))); //$NON-NLS-1$
        assertFalse("the old comment is gone with the old text", //$NON-NLS-1$
            hasInk(text(), BslPresentation.colorFor(BslLexicalScanner.Kind.COMMENT,
                text().getBackground().getRGB())));
    }

    /** A read-only module is still colored; the presentation does not pretend the text is editable. */
    @Test
    public void aReadOnlyPageKeepsItsStylesAndItsText()
    {
        page.setText(SOURCE);
        page.setEditable(false);
        pump();

        assertFalse(text().getEditable());
        assertEquals(SOURCE, page.getText());
        assertNotNull(inkAt(text(), SOURCE.indexOf("Процедура"))); //$NON-NLS-1$
        assertNotNull(inkAt(text(), SOURCE.indexOf("// note"))); //$NON-NLS-1$
    }

    /** A dark panel gets the dark palette, and the page does not repaint the reader's background. */
    @Test
    public void aDarkPanelGetsTheDarkPalette()
    {
        RGB dark = new RGB(0x1E, 0x1E, 0x1E); //$NON-NLS-1$
        Color darkColor = new Color(display, dark);
        try
        {
            text().setBackground(darkColor);
            page.setText(SOURCE);
            pump();

            RGB keyword = inkAt(text(), SOURCE.indexOf("Процедура")); //$NON-NLS-1$
            assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.KEYWORD, dark), keyword);
            assertTrue(BslPresentation.contrast(keyword, dark) >= BslPresentation.MINIMUM_CONTRAST);
            assertEquals("the pane keeps the color the reader's theme gave it", dark, //$NON-NLS-1$
                text().getBackground().getRGB());
        }
        finally
        {
            darkColor.dispose();
        }
    }

    /** A repaint refreshes no selection: what the reader selected stays selected. */
    @Test
    public void aRepaintKeepsTheSelection()
    {
        page.setText(SOURCE);
        pump();
        text().setSelectionRange(2, 3);

        text().replaceTextRange(text().getCharCount(), 0, "// far away"); //$NON-NLS-1$
        pump();

        assertEquals(2, text().getSelectionRange().x);
        assertEquals(3, text().getSelectionRange().y);
        assertEquals(SOURCE + "// far away", page.getText()); //$NON-NLS-1$
    }

    /** A repaint is not an edit: it adds no step the reader could undo. */
    @Test
    public void aRepaintAddsNoHistoryStep()
    {
        page.setText(SOURCE);
        pump();

        press('z');
        pump();
        assertEquals("a shown text has nothing to undo", SOURCE, page.getText()); //$NON-NLS-1$

        text().replaceTextRange(text().getCharCount(), 0, "// typed"); //$NON-NLS-1$
        pump();
        press('z');
        pump();
        assertEquals(SOURCE, page.getText());

        press('z');
        pump();
        assertEquals("only the typed edit was undone", SOURCE, page.getText()); //$NON-NLS-1$
    }

    /** Closing a literal repaints the lines it swallowed: the style of a line depends on the ones above it. */
    @Test
    public void closingAMultilineLiteralRecolorsTheLinesAfterIt()
    {
        RGB background = text().getBackground().getRGB();
        String open = "А = \"первая" + CRLF + "|вторая"; //$NON-NLS-1$ //$NON-NLS-2$
        page.setText(open);
        pump();
        assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.STRING, background),
            inkAt(text(), open.indexOf("|вторая"))); //$NON-NLS-1$

        String closed = open + "\";" + CRLF + "Если Истина Тогда"; //$NON-NLS-1$ //$NON-NLS-2$
        page.setText(closed);
        pump();

        assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.STRING, background),
            inkAt(text(), closed.indexOf("|вторая"))); //$NON-NLS-1$
        assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.KEYWORD, background),
            inkAt(text(), closed.indexOf("Если"))); //$NON-NLS-1$
        assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.KEYWORD, background),
            inkAt(text(), closed.indexOf("Тогда"))); //$NON-NLS-1$
    }

    /** A comment line between the parts of a multiline literal is painted as a comment. */
    @Test
    public void aCommentBetweenThePartsIsPaintedAsAComment()
    {
        RGB background = text().getBackground().getRGB();
        String source = "А = \"первая" + CRLF + "// между строками" + CRLF + "|вторая\";"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        page.setText(source);
        pump();

        assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.STRING, background),
            inkAt(text(), source.indexOf("первая"))); //$NON-NLS-1$
        assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.COMMENT, background),
            inkAt(text(), source.indexOf("//"))); //$NON-NLS-1$
        assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.STRING, background),
            inkAt(text(), source.indexOf("|вторая"))); //$NON-NLS-1$
    }

    /** An unfinished quote leaves the code below it in the code color. */
    @Test
    public void anUnfinishedQuotePaintsOnlyItsOwnLine()
    {
        RGB background = text().getBackground().getRGB();
        String source = "А = \"первая" + CRLF + "Процедура Тест()"; //$NON-NLS-1$ //$NON-NLS-2$
        page.setText(source);
        pump();

        assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.STRING, background),
            inkAt(text(), source.indexOf("первая"))); //$NON-NLS-1$
        assertEquals(BslPresentation.colorFor(BslLexicalScanner.Kind.KEYWORD, background),
            inkAt(text(), source.indexOf("Процедура"))); //$NON-NLS-1$
        assertNull(inkAt(text(), source.indexOf("Тест"))); //$NON-NLS-1$
    }

    /** The widget the page shows: the viewer's own text control, found through the page's control. */
    private StyledText text()
    {
        return find(page.control(), StyledText.class);
    }

    /**
     * The color of the character at an offset, or {@code null} when the widget leaves it in its own
     * text color.
     */
    private static RGB inkAt(StyledText text, int offset)
    {
        for (org.eclipse.swt.custom.StyleRange range : text.getStyleRanges())
        {
            if (offset >= range.start && offset < range.start + range.length)
            {
                return range.foreground == null ? null : range.foreground.getRGB();
            }
        }
        return null;
    }

    /** @return whether any styled range of the widget carries this ink */
    private static boolean hasInk(StyledText text, RGB ink)
    {
        for (org.eclipse.swt.custom.StyleRange range : text.getStyleRanges())
        {
            if (range.foreground != null && ink.equals(range.foreground.getRGB()))
            {
                return true;
            }
        }
        return false;
    }

    /** Presses Ctrl and the given key on the page's own text widget, as the page expects it. */
    private void press(char key)
    {
        Event event = new Event();
        event.widget = text();
        event.keyCode = key;
        event.stateMask = SWT.MOD1;
        text().notifyListeners(SWT.KeyDown, event);
    }

    /** @return whether every color of the list is present and no two are equal */
    private static boolean distinct(List<RGB> colors)
    {
        for (int index = 0; index < colors.size(); index++)
        {
            if (colors.get(index) == null)
            {
                return false;
            }
            for (int other = index + 1; other < colors.size(); other++)
            {
                if (colors.get(index).equals(colors.get(other)))
                {
                    return false;
                }
            }
        }
        return true;
    }

    private static <T extends Control> T find(Control root, Class<T> type)
    {
        List<T> matches = all(root, type);
        if (matches.isEmpty())
        {
            throw new AssertionError("no " + type.getSimpleName() + " under " + root); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return matches.get(0);
    }

    private static <T extends Control> List<T> all(Control root, Class<T> type)
    {
        List<T> matches = new ArrayList<>();
        collect(root, type, matches);
        return matches;
    }

    private static <T extends Control> void collect(Control control, Class<T> type, List<T> matches)
    {
        if (type.isInstance(control))
        {
            matches.add(type.cast(control));
        }
        if (control instanceof Composite composite)
        {
            for (Control child : composite.getChildren())
            {
                collect(child, type, matches);
            }
        }
    }

    /** Runs what the page's widget has posted, so a repaint that arrives later has arrived. */
    private void pump()
    {
        while (display.readAndDispatch())
        {
            // the display has more work: keep dispatching while it has
        }
    }
}
