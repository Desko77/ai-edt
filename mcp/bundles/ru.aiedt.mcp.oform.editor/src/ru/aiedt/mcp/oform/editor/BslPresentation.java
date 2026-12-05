/**
 * AI-EDT Ordinary Form Editor
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.editor;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.ITypedRegion;
import org.eclipse.jface.text.Region;
import org.eclipse.jface.text.TextPresentation;
import org.eclipse.jface.text.presentation.IPresentationDamager;
import org.eclipse.jface.text.presentation.IPresentationReconciler;
import org.eclipse.jface.text.presentation.IPresentationRepairer;
import org.eclipse.jface.text.presentation.PresentationReconciler;
import org.eclipse.jface.text.source.ISourceViewer;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.RGB;

/**
 * The presentation of the module page: the four styles of {@link BslLexicalScanner} painted over
 * the text the page already shows, and nothing else. The presentation is added to the viewer the
 * module tab already owns; no second editor, no file and no writer is involved, so coloring cannot
 * reach the container, the draft or the save.
 *
 * <p>What is painted is derived from the two things the widget has: the text, and the color it is
 * drawn on. Every change - a key, an undo, a replacement from outside - damages the whole document
 * and the scan runs again, because a literal or a comment opened on one line decides the style of
 * the lines after it; a repair limited to the edited line would leave the rest of a multi-line
 * literal in the color it no longer has. The module is a form's module, not a library, so the
 * whole-document rescan is the simple correct answer.</p>
 *
 * <p>The colors are the panel's function, not a preference: the text the reader sees keeps the
 * contrast the reader's own theme gives it, and no global color or font setting is read or
 * written.</p>
 */
final class BslPresentation
{
    /** The contrast a style needs against the panel to stay readable (WCAG AA for body text). */
    static final double MINIMUM_CONTRAST = 4.5;

    private static final RGB WHITE = new RGB(0xFF, 0xFF, 0xFF);

    private static final RGB BLACK = new RGB(0x00, 0x00, 0x00);

    /**
     * The inks used on a bright panel: a dark blue for keywords, a dark green for comments, a dark
     * red for literals and a dark purple for directives.
     */
    private static final Map<BslLexicalScanner.Kind, RGB> BRIGHT_PANEL = Map.of(
        BslLexicalScanner.Kind.KEYWORD, new RGB(0x00, 0x33, 0xB3),
        BslLexicalScanner.Kind.COMMENT, new RGB(0x1B, 0x5E, 0x20),
        BslLexicalScanner.Kind.STRING, new RGB(0xA3, 0x15, 0x15),
        BslLexicalScanner.Kind.DIRECTIVE, new RGB(0x7A, 0x3E, 0x9D));

    /** The inks used on a dark panel: the same four families, lifted until the panel lets them read. */
    private static final Map<BslLexicalScanner.Kind, RGB> DARK_PANEL = Map.of(
        BslLexicalScanner.Kind.KEYWORD, new RGB(0x56, 0x9C, 0xD6),
        BslLexicalScanner.Kind.COMMENT, new RGB(0x6A, 0x99, 0x55),
        BslLexicalScanner.Kind.STRING, new RGB(0xCE, 0x91, 0x78),
        BslLexicalScanner.Kind.DIRECTIVE, new RGB(0xC5, 0x86, 0xC0));

    /** How many steps the ink may be moved toward the panel's opposite before it is given up on. */
    private static final int BLEND_STEPS = 20;

    private BslPresentation()
    {
    }

    /**
     * The presentation reconciler of a module viewer: colors the four styles and repaints them
     * after every change of the text.
     *
     * @param viewer the viewer the page owns
     * @return the reconciler to hand back from the viewer's configuration
     */
    static IPresentationReconciler reconciler(ISourceViewer viewer)
    {
        PresentationReconciler reconciler = new PresentationReconciler();
        Painter painter = new Painter(viewer);
        reconciler.setDamager(painter, IDocument.DEFAULT_CONTENT_TYPE);
        reconciler.setRepairer(painter, IDocument.DEFAULT_CONTENT_TYPE);
        return reconciler;
    }

    /**
     * The color of one style on one panel.
     *
     * @param kind what the run is
     * @param background the color the text is drawn on
     * @return the ink, readable against that background where any ink can be
     */
    static RGB colorFor(BslLexicalScanner.Kind kind, RGB background)
    {
        boolean lightInk = contrast(WHITE, background) > contrast(BLACK, background);
        RGB ink = (lightInk ? DARK_PANEL : BRIGHT_PANEL).get(kind);
        return readable(ink, background, lightInk ? WHITE : BLACK);
    }

    /**
     * The contrast ratio of two colors, the WCAG definition: relative luminance, the lighter over
     * the darker, each offset by the standard 0.05.
     *
     * @param first one color
     * @param second the other color
     * @return the ratio, from 1.0 for two equal colors upward
     */
    static double contrast(RGB first, RGB second)
    {
        double brighter = Math.max(luminance(first), luminance(second));
        double darker = Math.min(luminance(first), luminance(second));
        return (brighter + 0.05) / (darker + 0.05);
    }

    /** @param color the color @return its WCAG relative luminance, 0 for black and 1 for white */
    private static double luminance(RGB color)
    {
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green)
            + 0.0722 * channel(color.blue);
    }

    /** @param value one 8-bit channel @return the channel's linearized share */
    private static double channel(int value)
    {
        double part = value / 255.0;
        return part <= 0.03928 ? part / 12.92 : Math.pow((part + 0.055) / 1.055, 2.4);
    }

    /**
     * The ink moved toward the panel's opposite until it reaches the readable minimum, so a theme
     * whose panel is neither white nor black still gets colors that can be read on it.
     */
    private static RGB readable(RGB ink, RGB background, RGB target)
    {
        if (contrast(ink, background) >= MINIMUM_CONTRAST)
        {
            return ink;
        }
        for (int step = 1; step <= BLEND_STEPS; step++)
        {
            RGB candidate = blend(ink, target, step / (double)BLEND_STEPS);
            if (contrast(candidate, background) >= MINIMUM_CONTRAST)
            {
                return candidate;
            }
        }
        return target;
    }

    /** @param first one color @param second the color it moves toward @param part how far, 0 to 1 */
    private static RGB blend(RGB first, RGB second, double part)
    {
        return new RGB(mix(first.red, second.red, part), mix(first.green, second.green, part),
            mix(first.blue, second.blue, part));
    }

    /** @param from one channel @param to the other channel @param part how far, 0 to 1 */
    private static int mix(int from, int to, double part)
    {
        return (int)Math.round(from + (to - from) * part);
    }

    /**
     * The damager and repairer of the module viewer. It damages the whole document and paints the
     * whole document: the scan is cheap over a form's module, and no line's style can be trusted
     * from the line before it without knowing what a literal or a comment did there.
     */
    private static final class Painter implements IPresentationDamager, IPresentationRepairer
    {
        private final ISourceViewer viewer;

        /** The colors handed to the widget, kept so the same panel is not given a new object a key. */
        private final Map<Long, Color> colors = new HashMap<>();

        Painter(ISourceViewer viewer)
        {
            this.viewer = viewer;
            StyledText text = viewer.getTextWidget();
            if (text != null && !text.isDisposed())
            {
                text.addDisposeListener(event -> disposeColors());
            }
        }

        @Override
        public IRegion getDamageRegion(ITypedRegion partition, DocumentEvent event,
            boolean documentPartitioningChanged)
        {
            // the whole document: a literal or a comment opened on one line decides the style of
            // the lines after it, so no line can be repainted on its own without the scan
            IDocument document = viewer.getDocument();
            return new Region(0, document == null ? 0 : document.getLength());
        }

        @Override
        public void setDocument(IDocument document)
        {
            // the painter reads the viewer's document when it paints: the page replaces the text
            // of one document, so a document captured here would be the paragraph of yesterday
        }

        @Override
        public void createPresentation(TextPresentation presentation, ITypedRegion damage)
        {
            IDocument document = viewer.getDocument();
            StyledText text = viewer.getTextWidget();
            if (document == null || text == null || text.isDisposed())
            {
                return;
            }
            RGB background = text.getBackground().getRGB();
            for (BslLexicalScanner.Lexeme lexeme : BslLexicalScanner.scan(document.get()))
            {
                presentation.addStyleRange(new StyleRange(lexeme.start(),
                    lexeme.end() - lexeme.start(), color(lexeme.kind(), background, text), null));
            }
        }

        /** The color of one style on this panel, created once per panel and style. */
        private Color color(BslLexicalScanner.Kind kind, RGB background, StyledText text)
        {
            long key = ((long)kind.ordinal() << 24) | ((long)background.red << 16)
                | ((long)background.green << 8) | background.blue;
            Color color = colors.get(key);
            if (color == null || color.isDisposed())
            {
                color = new Color(text.getDisplay(), colorFor(kind, background));
                colors.put(key, color);
            }
            return color;
        }

        /** Gives the colors back when the widget that used them goes. */
        private void disposeColors()
        {
            for (Color color : colors.values())
            {
                if (color != null && !color.isDisposed())
                {
                    color.dispose();
                }
            }
            colors.clear();
        }
    }
}
