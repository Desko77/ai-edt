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

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Test;

import ru.aiedt.mcp.oform.OrdinaryFormFile;
import ru.aiedt.mcp.oform.V8Container;

/**
 * The editable module page has no writer of its own. Its document is fixed into the existing
 * guarded session on every real change, while the page's own text history stays outside the
 * session's layout history. These cases pin the shared-session half of that contract.
 */
public class AModulePageEditsThroughTheSessionTest
{
    private static final String CRLF = "\r\n"; //$NON-NLS-1$

    private static final String OPENED = "Процедура ПриОткрытии()" + CRLF + "КонецПроцедуры" + CRLF; //$NON-NLS-1$ //$NON-NLS-2$

    private static final AtomicInteger IDS = new AtomicInteger();

    /** A real module edit is held, saved and reopened without touching any other entry. */
    @Test
    public void aModuleOnlyEditSavesAndReopensWithoutTouchingTheLayout() throws Exception
    {
        SessionProbe probe = probe(OPENED, true);
        try
        {
            FormEditingSession session = OpenFormSessions.open(probe.file());
            try
            {
                assertEquals(OPENED, session.moduleText());
                String edited = OPENED.replace("ПриОткрытии", "ПриОткрытииИзменено"); //$NON-NLS-1$ //$NON-NLS-2$
                FormEditingSession.Edit edit = session.editModule(edited);
                assertTrue(edit.message, edit.done);
                assertEquals(edited, session.moduleText());
                assertTrue(session.moduleChanged());
                assertFalse(session.formChanged());
                assertArrayEquals("editing does not write the container", probe.original(), probe.bytes()); //$NON-NLS-1$

                FormEditingSession.Save save = session.save();
                assertTrue(String.valueOf(save.reconciliation), save.written);
                assertFalse(session.isDirty());
                OrdinaryFormFile written = container(probe);
                assertEquals(layout(), written.formText());
                assertEquals(edited, written.moduleText());
                assertArrayEquals(new byte[] { 0, 1, -1, 42 },
                    written.getContainer().find("unknown").getData()); //$NON-NLS-1$
                byte[] saved = probe.bytes();
                assertFalse("a clean second save writes nothing", session.save().written); //$NON-NLS-1$
                assertArrayEquals(saved, probe.bytes());
            }
            finally
            {
                OpenFormSessions.release(session);
            }
            FormEditingSession reopened = OpenFormSessions.open(probe.file());
            try
            {
                assertEquals(OPENED.replace("ПриОткрытии", "ПриОткрытииИзменено"), reopened.moduleText()); //$NON-NLS-1$ //$NON-NLS-2$
                assertFalse(reopened.isDirty());
            }
            finally
            {
                OpenFormSessions.release(reopened);
            }
        }
        finally
        {
            probe.dispose();
        }
    }

    /** Opening an absent module as an empty document neither creates an entry nor dirties the form. */
    @Test
    public void anAbsentModuleAndAnEmptyDocumentAreNotAnEdit() throws Exception
    {
        SessionProbe probe = modulelessProbe();
        try
        {
            FormEditingSession session = OpenFormSessions.open(probe.file());
            try
            {
                assertNull(session.moduleText());
                FormEditingSession.Edit noop = session.editModule(""); //$NON-NLS-1$
                assertFalse(noop.done);
                assertNull(noop.message);
                assertNull(noop.reconciliation);
                assertFalse(session.isDirty());
                assertFalse(session.save().written);
                assertArrayEquals(probe.original(), probe.bytes());
                assertNull(container(probe).getContainer().find(OrdinaryFormFile.MODULE_ENTRY));

                String source = "Процедура Создана()" + CRLF + "КонецПроцедуры" + CRLF; //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(session.editModule(source).done);
                assertTrue(session.save().written);
                OrdinaryFormFile written = container(probe);
                assertEquals(source, written.moduleText());
                assertEquals(layout(), written.formText());
                assertNotNull(written.getContainer().find("unknown")); //$NON-NLS-1$
            }
            finally
            {
                OpenFormSessions.release(session);
            }
        }
        finally
        {
            probe.dispose();
        }
    }

    /** Emptying an initially absent draft returns to absence instead of creating an empty entry. */
    @Test
    public void undoingTheOnlyTextOfAnAbsentModuleRestoresAbsence() throws Exception
    {
        SessionProbe probe = modulelessProbe();
        try
        {
            FormEditingSession session = OpenFormSessions.open(probe.file());
            try
            {
                assertTrue(session.editModule("temporary").done); //$NON-NLS-1$
                assertTrue(session.editModule("").done); //$NON-NLS-1$
                assertNull(session.moduleText());
                assertFalse(session.moduleChanged());
                assertFalse(session.save().written);
                assertNull(container(probe).getContainer().find(OrdinaryFormFile.MODULE_ENTRY));
            }
            finally
            {
                OpenFormSessions.release(session);
            }
        }
        finally
        {
            probe.dispose();
        }
    }

    /** A present empty module remains distinguishable from an absent one after an edit and save. */
    @Test
    public void anExistingEmptyModuleKeepsItsPresentState() throws Exception
    {
        SessionProbe probe = probe("", false); //$NON-NLS-1$
        try
        {
            FormEditingSession session = OpenFormSessions.open(probe.file());
            try
            {
                assertEquals("", session.moduleText()); //$NON-NLS-1$
                assertFalse(session.editModule("").done); //$NON-NLS-1$
                assertTrue(session.editModule("text").done); //$NON-NLS-1$
                assertTrue(session.save().written);
                assertTrue(session.editModule("").done); //$NON-NLS-1$
                assertTrue(session.save().written);
                OrdinaryFormFile written = container(probe);
                assertEquals("", written.moduleText()); //$NON-NLS-1$
                assertNotNull(written.getContainer().find(OrdinaryFormFile.MODULE_ENTRY));
            }
            finally
            {
                OpenFormSessions.release(session);
            }
        }
        finally
        {
            probe.dispose();
        }
    }

    /** Text editing creates no workspace layout record and cannot consume one through the page. */
    @Test
    public void directModuleEditsDoNotEnterOrConsumeLayoutHistory() throws Exception
    {
        SessionProbe probe = probe(OPENED, false);
        try
        {
            FormEditingSession session = OpenFormSessions.open(probe.file());
            try
            {
                assertTrue(session.edit("set_property", Map.of("property", "title", "value", "Layout draft")).done); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                assertEquals(1, session.undoRecords().length);
                assertTrue(session.editModule(OPENED + "// draft" + CRLF).done); //$NON-NLS-1$
                assertEquals("the module page adds no layout operation", 1, session.undoRecords().length); //$NON-NLS-1$
                assertEquals("Layout draft", session.snapshot().title); //$NON-NLS-1$
                assertEquals(OPENED + "// draft" + CRLF, session.moduleText()); //$NON-NLS-1$

                assertTrue("the form page can still undo its own layout operation", session.undo().done); //$NON-NLS-1$
                assertEquals(OPENED + "// draft" + CRLF, session.moduleText()); //$NON-NLS-1$
            }
            finally
            {
                OpenFormSessions.release(session);
            }
        }
        finally
        {
            probe.dispose();
        }
    }

    /** An external module write is detected by the next edit, before it can replace the draft. */
    @Test
    public void anExternalModuleWriteConflictsAtEditTimeAndAtSave() throws Exception
    {
        SessionProbe probe = probe(OPENED, false);
        try
        {
            FormEditingSession session = OpenFormSessions.open(probe.file());
            try
            {
                String draft = OPENED + "// local draft" + CRLF; //$NON-NLS-1$
                assertTrue(session.editModule(draft).done);
                byte[] foreign = moduleContainer(probe.original(), OPENED + "// foreign" + CRLF); //$NON-NLS-1$
                probe.anotherWriterWrites(foreign);

                FormEditingSession.Edit refused = session.editModule(draft + "// rejected" + CRLF); //$NON-NLS-1$
                assertFalse(refused.done);
                assertEquals(FormEditingSession.Reconciliation.CONFLICT, refused.reconciliation);
                assertTrue(refused.message, refused.message.contains("module changed outside")); //$NON-NLS-1$
                assertEquals("the previous draft survives the refused edit", draft, session.moduleText()); //$NON-NLS-1$
                assertArrayEquals(foreign, probe.bytes());
                FormEditingSession.Save save = session.save();
                assertFalse(save.written);
                assertEquals(FormEditingSession.Reconciliation.CONFLICT, save.reconciliation);
                assertEquals(draft, session.moduleText());
                assertArrayEquals(foreign, probe.bytes());
            }
            finally
            {
                OpenFormSessions.release(session);
            }
        }
        finally
        {
            probe.dispose();
        }
    }

    /** A form-page edit reads and preserves the uncommitted BSL already held by the session. */
    @Test
    public void anIndependentLayoutEditAndTheModuleDraftSaveTogether() throws Exception
    {
        SessionProbe probe = probe(OPENED, true);
        try
        {
            FormEditingSession session = OpenFormSessions.open(probe.file());
            try
            {
                String draft = OPENED + "// local draft" + CRLF; //$NON-NLS-1$
                assertTrue(session.editModule(draft).done);
                FormEditingSession.Edit layout = session.edit("set_property", //$NON-NLS-1$
                    Map.of("property", "title", "value", "Both drafts")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                assertTrue(layout.message, layout.done);
                assertTrue(session.formChanged() && session.moduleChanged());
                FormEditingSession.Save save = session.save();
                assertTrue(String.valueOf(save.reconciliation), save.written);
                OrdinaryFormFile written = container(probe);
                assertEquals(draft, written.moduleText());
                assertTrue(written.formText().contains("Both drafts")); //$NON-NLS-1$
                assertArrayEquals(new byte[] { 0, 1, -1, 42 },
                    written.getContainer().find("unknown").getData()); //$NON-NLS-1$
            }
            finally
            {
                OpenFormSessions.release(session);
            }
        }
        finally
        {
            probe.dispose();
        }
    }

    /** Cancellation leaves a module draft intact and a later save can still write it. */
    @Test
    public void aCancelledModuleSaveKeepsTheDraft() throws Exception
    {
        SessionProbe probe = probe(OPENED, false);
        try
        {
            FormEditingSession session = OpenFormSessions.open(probe.file());
            try
            {
                String draft = OPENED + "// cancelled first" + CRLF; //$NON-NLS-1$
                assertTrue(session.editModule(draft).done);
                NullProgressMonitor cancelled = new NullProgressMonitor();
                cancelled.setCanceled(true);
                FormEditingSession.Save save = session.save(cancelled);
                assertFalse(save.written);
                assertEquals(FormEditingSession.CANCELLED, save.reconciliation);
                assertArrayEquals(probe.original(), probe.bytes());
                assertEquals(draft, session.moduleText());
                assertTrue(session.save().written);
                assertEquals(draft, container(probe).moduleText());
            }
            finally
            {
                OpenFormSessions.release(session);
            }
        }
        finally
        {
            probe.dispose();
        }
    }

    /** A readable module on a read-only form can be shown but cannot be changed or saved. */
    @Test
    public void aReadOnlyFormKeepsItsModuleReadableAndUnchanged() throws Exception
    {
        String unsupported = "{24," + CRLF + "{1,\"ru\"}" + CRLF + "}"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        SessionProbe probe = SessionProbe.with(nextProject(), unsupported, OPENED);
        try
        {
            FormEditingSession session = OpenFormSessions.open(probe.file());
            try
            {
                assertTrue(session.readOnly());
                assertEquals(OPENED, session.moduleText());
                FormEditingSession.Edit refused = session.editModule("not allowed"); //$NON-NLS-1$
                assertFalse(refused.done);
                assertNotNull(refused.message);
                assertEquals(OPENED, session.moduleText());
                assertFalse(session.save().written);
                assertArrayEquals(probe.original(), probe.bytes());
            }
            finally
            {
                OpenFormSessions.release(session);
            }
        }
        finally
        {
            probe.dispose();
        }
    }

    private static SessionProbe probe(String module, boolean opaque) throws Exception
    {
        String name = nextProject();
        return opaque ? SessionProbe.withOpaqueEntry(name, layout(), module) : SessionProbe.with(name, layout(), module);
    }

    private static SessionProbe modulelessProbe() throws Exception
    {
        return SessionProbe.withModuleless(nextProject(), layout());
    }

    private static String nextProject()
    {
        return "AiEdtOformModulePageProbe" + IDS.incrementAndGet(); //$NON-NLS-1$
    }

    private static String layout() throws Exception
    {
        return SessionProbe.fixture("fixtures/panel-table-form-v27.form"); //$NON-NLS-1$
    }

    private static OrdinaryFormFile container(SessionProbe probe) throws Exception
    {
        return OrdinaryFormFile.read(probe.file().getLocation().toFile().toPath());
    }

    private static byte[] moduleContainer(byte[] opened, String module)
    {
        OrdinaryFormFile file = OrdinaryFormFile.of(null, V8Container.read(opened), opened);
        file.setModuleText(module);
        return file.toBytes();
    }
}
