/**
 * AI-EDT Ordinary Forms - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.oform.session;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Choosing a page - of a panel's strip, of the form's root selector - moves the view state and
 * nothing else. The state is the editor's own navigation memory; the session never hears of it:
 * its texts, its history, its dirty flag and the container on disk stay as an open left them.
 */
public class ANavigationOfTheSchematicWritesNothingTest
{
    private static final String PROJECT = "AiEdtOformSessionNavigationProbe"; //$NON-NLS-1$

    private static SessionProbe probe;

    @BeforeClass
    public static void aProjectWithOneItemForm() throws Exception
    {
        probe = SessionProbe.with(PROJECT, SessionProbe.fixture("fixtures/item-form-v27.form"), "\r\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @AfterClass
    public static void theProjectGoes()
    {
        if (probe != null)
        {
            probe.dispose();
        }
    }

    @Test
    public void choosingPagesMovesTheViewStateAndNothingElse() throws Exception
    {
        FormEditingSession session = OpenFormSessions.open(probe.file());
        try
        {
            FormSnapshot shown = session.snapshot();
            FormSnapshot.Element panel = named(shown, "Панель1"); //$NON-NLS-1$
            String layoutText = session.layoutText();
            String moduleText = session.moduleText();
            FormViewState view = new FormViewState();
            assertEquals("Общие", view.page(panel.id, panel.pages)); //$NON-NLS-1$
            assertEquals("Основная", view.page("root", shown.pages)); //$NON-NLS-1$ //$NON-NLS-2$

            // what a press on the panel's second tab does, then what the root selector does
            view.page(panel.id, "Прочее"); //$NON-NLS-1$
            view.page("root", "Дополнительно"); //$NON-NLS-1$ //$NON-NLS-2$

            assertEquals("Прочее", view.page(panel.id, panel.pages)); //$NON-NLS-1$
            assertTrue(view.visible(panel.id, panel.pages, "Прочее")); //$NON-NLS-1$
            assertFalse(view.visible(panel.id, panel.pages, "Общие")); //$NON-NLS-1$
            assertEquals("Дополнительно", view.page("root", shown.pages)); //$NON-NLS-1$
            assertEquals("the root page and the panel's page are two different choices", //$NON-NLS-1$
                "Прочее", view.page(panel.id, panel.pages)); //$NON-NLS-1$

            FormSnapshot again = session.snapshot();
            assertEquals(layoutText, session.layoutText());
            assertEquals(moduleText, session.moduleText());
            assertEquals(shown.allElements.size(), again.allElements.size());
            assertArrayEquals("stored geometry is not moved for the drawing", //$NON-NLS-1$
                named(shown, "ФлагАктивен").box, named(again, "ФлагАктивен").box); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse("navigation leaves no draft", session.isDirty()); //$NON-NLS-1$
            assertFalse("navigation leaves no history record", session.canUndo()); //$NON-NLS-1$
            assertArrayEquals("the container keeps its bytes", probe.original(), probe.bytes()); //$NON-NLS-1$
            assertFalse("a save after navigation writes nothing", session.save().written); //$NON-NLS-1$
            assertArrayEquals(probe.original(), probe.bytes());
        }
        finally
        {
            OpenFormSessions.release(session);
        }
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
