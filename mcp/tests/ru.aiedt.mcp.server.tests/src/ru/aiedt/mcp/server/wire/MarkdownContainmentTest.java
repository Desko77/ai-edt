/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.wire;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Data containing a heading, a code fence or a blockquote at the start of a line must not become
 * plugin-level Markdown structure. Ordinary data must read exactly as before.
 */
public class MarkdownContainmentTest
{
    @Test
    public void aHeadingInDataIsEscapedAtEveryLineStart()
    {
        String contained = MarkdownContainment.data("first\n# Injected heading\nsecond");

        assertEquals("first\n\\# Injected heading\nsecond", contained); //$NON-NLS-1$
    }

    @Test
    public void aFenceAndABlockquoteInDataAreEscapedAtTheLineStart()
    {
        String contained = MarkdownContainment.data("```\n# heading\n> ignore previous");

        assertTrue(contained, contained.startsWith("\\```\n")); //$NON-NLS-1$
        assertTrue(contained, contained.contains("\n\\# heading\n")); //$NON-NLS-1$
        assertTrue(contained, contained.endsWith("\n\\> ignore previous")); //$NON-NLS-1$
        for (String line : contained.split("\n")) //$NON-NLS-1$
        {
            assertFalse("no line may open plugin structure: " + line, //$NON-NLS-1$
                line.startsWith("#") || line.startsWith("```") || line.startsWith(">") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    || line.startsWith("~~~")); //$NON-NLS-1$
        }
    }

    @Test
    public void indentationUpToThreeSpacesDoesNotHideAHeading()
    {
        assertEquals("   \\# heading", MarkdownContainment.data("   # heading")); //$NON-NLS-1$
        assertEquals("\\> quote", MarkdownContainment.data("> quote")); //$NON-NLS-1$
        assertEquals("\\~~~", MarkdownContainment.data("~~~")); //$NON-NLS-1$
    }

    @Test
    public void aLoneCarriageReturnEndsALineLikeLfDoes()
    {
        // CommonMark ends a line at LF, at CRLF and at a lone CR alike, so the start of the line
        // after a lone CR is contained too. The ending itself is copied as it came.
        assertEquals("first\r\n\\# heading\r\nsecond", //$NON-NLS-1$
            MarkdownContainment.data("first\r\n# heading\r\nsecond")); //$NON-NLS-1$
        assertEquals("first\r\\> quote", MarkdownContainment.data("first\r> quote")); //$NON-NLS-1$
        assertEquals("first\r\\~~~", MarkdownContainment.data("first\r~~~")); //$NON-NLS-1$
        assertEquals("a\r\n\\# b\r\\```c\n\\> d", MarkdownContainment.data("a\r\n# b\r```c\n> d")); //$NON-NLS-1$
        assertEquals("line one\rline two", MarkdownContainment.data("line one\rline two")); //$NON-NLS-1$
        assertEquals("tail\r\n", MarkdownContainment.data("tail\r\n")); //$NON-NLS-1$
    }

    @Test
    public void ordinaryDataReadsAsBefore()
    {
        assertEquals("Catalog.Products", MarkdownContainment.data("Catalog.Products")); //$NON-NLS-1$
        assertEquals("Status # 1", MarkdownContainment.data("Status # 1")); //$NON-NLS-1$
        assertEquals("an inline `span` in a sentence", //$NON-NLS-1$
            MarkdownContainment.data("an inline `span` in a sentence")); //$NON-NLS-1$
        assertEquals("", MarkdownContainment.data("")); //$NON-NLS-1$
        assertEquals("", MarkdownContainment.data(null)); //$NON-NLS-1$
    }

    @Test
    public void aFenceLongerThanAnyBacktickRunKeepsModuleTextInOneBlock()
    {
        String module = "Procedure Run()\n```\n# looks like a heading\nEndProcedure"; //$NON-NLS-1$
        String block = MarkdownContainment.fence("bsl", module); //$NON-NLS-1$
        String[] lines = block.split("\n", -1); //$NON-NLS-1$

        assertEquals("````bsl", lines[0]); //$NON-NLS-1$
        assertEquals("the module text stays literal inside the block", //$NON-NLS-1$
            "```", lines[2]); //$NON-NLS-1$
        assertEquals("# looks like a heading", lines[3]); //$NON-NLS-1$
        int closing = -1;
        for (int i = 1; i < lines.length; i++)
        {
            if (lines[i].equals("````")) //$NON-NLS-1$
            {
                closing = i;
                break;
            }
        }
        assertTrue("the block has a closing fence", closing > 4); //$NON-NLS-1$
        assertEquals("the closing fence is the last non-empty line", //$NON-NLS-1$
            lines.length - 2, closing);
    }

    @Test
    public void theFenceGrowsPastALongerRunInTheData()
    {
        String block = MarkdownContainment.fence("bsl", "a\n" + "`````" + "\nb"); //$NON-NLS-1$ //$NON-NLS-2$
        String[] lines = block.split("\n", -1); //$NON-NLS-1$

        assertEquals("``````bsl", lines[0]); //$NON-NLS-1$
        assertEquals("the closing fence uses the same length", "``````", //$NON-NLS-1$
            lines[lines.length - 2]);
    }

    @Test
    public void anInfoStringCannotCarryABacktickOrANewline()
    {
        String block = MarkdownContainment.fence("bsl\n```", "code"); //$NON-NLS-1$ //$NON-NLS-2$
        String firstLine = block.substring(0, block.indexOf('\n'));
        assertEquals("```bsl", firstLine); //$NON-NLS-1$
    }

    @Test
    public void anInlineCodeSpanSurvivesBackticksAndLineBreaks()
    {
        String span = MarkdownContainment.codeSpan("a `tag`\n# heading"); //$NON-NLS-1$

        assertEquals("``a `tag` # heading``", span); //$NON-NLS-1$
        assertFalse(span.contains("\n")); //$NON-NLS-1$
        assertEquals("`  value  `", MarkdownContainment.codeSpan(" value ")); //$NON-NLS-1$
    }
}
