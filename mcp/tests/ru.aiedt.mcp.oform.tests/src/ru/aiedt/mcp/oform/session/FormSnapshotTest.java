/**
 * AI-EDT Ordinary Forms - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.oform.session;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import ru.aiedt.mcp.oform.BraceTree;
import ru.aiedt.mcp.oform.layout.FormLayout;
import ru.aiedt.mcp.oform.layout.LayoutNames;
import ru.aiedt.mcp.oform.layout.LayoutReader;

/**
 * The public reading of a layout text, {@link FormSnapshot#read}: the one the editing session
 * goes by itself, so a consumer that may reach the session package only - the editor bundle and
 * its tests - reads a form exactly as the editor will show it.
 */
public class FormSnapshotTest
{
    private static final String ITEM = "fixtures/item-form-v27.form"; //$NON-NLS-1$

    /** What the public reading answers is what the session's own reading answers. */
    @Test
    public void aTextIsReadAsTheSessionReadsIt() throws Exception
    {
        String text = SessionProbe.fixture(ITEM);
        FormLayout layout = LayoutReader.readForEditor(BraceTree.parse(text), "Catalog"); //$NON-NLS-1$
        layout.resolve(LayoutNames.NONE);
        FormSnapshot expected = FormSnapshot.of(layout, layout.version, null);

        FormSnapshot read = FormSnapshot.read(text, "Catalog"); //$NON-NLS-1$
        assertNull(read.problem);
        assertEquals(expected.version, read.version);
        assertEquals(expected.ownerKind, read.ownerKind);
        assertEquals(expected.allElements.size(), read.allElements.size());
        for (int i = 0; i < expected.allElements.size(); i++)
        {
            FormSnapshot.Element one = expected.allElements.get(i);
            FormSnapshot.Element other = read.allElements.get(i);
            assertEquals(other.name, one.name);
            assertEquals(one.kind, other.kind);
            assertEquals(one.data, other.data);
            assertEquals(one.bindingResolved, other.bindingResolved);
            assertArrayEquals(one.box, other.box);
            assertEquals("the editor's edge readings come with the reading", one.anchors.keySet(), other.anchors.keySet()); //$NON-NLS-1$
            assertEquals(one.buttons.size(), other.buttons.size());
        }
        FormSnapshot.Element name = named(read, "Наименование"); //$NON-NLS-1$
        assertEquals("Объект.Наименование", name.data); //$NON-NLS-1$
        assertTrue(name.bindingResolved);
        assertFalse("a member by uuid is not named", named(read, "Артикул").bindingResolved); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(FormSnapshot.Button.SEPARATOR, named(read, "ОсновныеДействияФормы").buttons.get(0).kind); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull("a reading outside a session carries no revision", read.revision); //$NON-NLS-1$
    }

    /** A text that will not read answers its problem and no element; a common form reads without an owner kind. */
    @Test
    public void anUnreadableTextAnswersItsProblem() throws Exception
    {
        FormSnapshot broken = FormSnapshot.read("not a layout", "Catalog"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(broken.problem);
        assertTrue(broken.allElements.isEmpty());
        assertFalse(broken.versionSupported);
        assertNull(broken.version);

        FormSnapshot common = FormSnapshot.read(SessionProbe.fixture(ITEM), null);
        assertEquals("27", common.version); //$NON-NLS-1$
        assertEquals("the owner kind is the caller's word, not the text's", null, common.ownerKind); //$NON-NLS-1$
        assertEquals(8, common.allElements.size());
    }

    private static FormSnapshot.Element named(FormSnapshot snapshot, String name)
    {
        for (FormSnapshot.Element element : snapshot.allElements)
        {
            if (element.name != null && element.name.equalsIgnoreCase(name))
            {
                return element;
            }
        }
        throw new AssertionError("no element named " + name); //$NON-NLS-1$
    }
}
