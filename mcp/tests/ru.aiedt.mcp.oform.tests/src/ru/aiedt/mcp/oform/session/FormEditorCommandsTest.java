/**
 * AI-EDT Ordinary Forms - Tests
 * Copyright (C) 2026 Desko77
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.oform.session;

import static org.junit.Assert.*;

import java.util.Map;

import org.junit.Test;

import ru.aiedt.mcp.oform.BraceTree;
import ru.aiedt.mcp.oform.OrdinaryFormFile;
import ru.aiedt.mcp.oform.V8Container;
import ru.aiedt.mcp.oform.layout.LayoutNames;
import ru.aiedt.mcp.oform.layout.LayoutReader;

/** The editor's commands use the same draft, history and container writer as the session. */
public class FormEditorCommandsTest
{
    private static SessionProbe fixture(String name, boolean unread) throws Exception
    {
        String layout = SessionProbe.fixture("fixtures/item-form-v27.form");
        if (unread)
        {
            // Make the first edge of the fixture's panel opaque without breaking the counted slot.
            String prefix = "{8,10,130,400,300,1,";
            String changed = layout.replaceFirst(java.util.regex.Pattern.quote(prefix)
                + "\\R\\{0,\\R\\{2,-1,6,0\\}", prefix + "\n{0,\n{99,0,0,4}");
            assertNotEquals("fixture has the expected top slot", layout, changed);
            layout = changed;
        }
        return SessionProbe.withOpaqueEntry(name, layout, "// The module is not part of this edit.\r\n");
    }

    @Test
    public void aBoundFieldOnTheExplicitPageSurvivesHistoryAndSave() throws Exception
    {
        SessionProbe probe = fixture("AiEdtEditorParity", false);
        FormEditingSession session = OpenFormSessions.open(probe.file());
        try
        {
            FormSnapshot snapshot = session.snapshot();
            String page = snapshot.pages.get(1).name;
            String path = session.dataPathsFor("Field").get(0).path;
            FormEditingSession.Edit added = add(session, snapshot, null, page, "ProbeField", path);
            assertTrue(added.message, added.done);
            FormSnapshot.Element element = named(session.snapshot(), "ProbeField");
            assertEquals(added.elementId, element.id);
            assertEquals(page, element.page);
            assertEquals(path, element.data);
            assertEquals(FormSnapshot.AnchorState.BASE_GEOMETRY, element.anchors.get("right").state());
            assertTrue(FormEditorCommands.geometry(session, session.snapshot(), element.id, "-4", "17", "103", "24").done);
            assertArrayEquals(new int[] {-4, 17, 99, 41}, named(session.snapshot(), element.name).box);
            assertTrue(FormEditorCommands.anchor(session, session.snapshot(), element.id, "top", "form", "6").done);
            assertEquals(FormSnapshot.AnchorState.BOUND, named(session.snapshot(), element.name).anchors.get("top").state());
            assertTrue(session.undo().done);
            assertEquals(FormSnapshot.AnchorState.NONE, named(session.snapshot(), element.name).anchors.get("top").state());
            assertTrue(session.redo().done);
            assertArrayEquals(probe.original(), probe.bytes());
            assertTrue(session.save().written);
            V8Container original = V8Container.read(probe.original());
            V8Container saved = V8Container.read(probe.bytes());
            assertArrayEquals(original.find(OrdinaryFormFile.MODULE_ENTRY).getData(),
                saved.find(OrdinaryFormFile.MODULE_ENTRY).getData());
            assertArrayEquals(original.find("unknown").getData(), saved.find("unknown").getData());
            String savedText = OrdinaryFormFile.of(null, saved, probe.bytes()).formText();
            FormSnapshot reread = FormSnapshot.of(read(savedText), "27", null);
            FormSnapshot.Element after = named(reread, element.name);
            assertEquals(page, after.page);
            assertEquals(path, after.data);
            assertArrayEquals(new int[] {-4, 17, 99, 41}, after.box);
            assertEquals(FormSnapshot.AnchorState.BOUND, after.anchors.get("top").state());
        }
        finally
        {
            OpenFormSessions.release(session);
            probe.dispose();
        }
    }

    @Test
    public void anUnreadAnchorIsNotNoneAndCannotBeOverwritten() throws Exception
    {
        SessionProbe probe = fixture("AiEdtEditorUnreadAnchor", true);
        FormEditingSession session = OpenFormSessions.open(probe.file());
        try
        {
            FormSnapshot snapshot = session.snapshot();
            FormSnapshot.Element panel = named(snapshot, "Панель1");
            String before = session.currentFormText();
            assertEquals(FormSnapshot.AnchorState.UNREAD, panel.anchors.get("top").state());
            FormEditingSession.Edit refused = FormEditorCommands.anchor(session, snapshot, panel.id, "top", "form", "6");
            assertFalse(refused.message, refused.done);
            assertEquals(before, session.currentFormText());
            assertFalse(session.canUndo());
        }
        finally
        {
            OpenFormSessions.release(session);
            probe.dispose();
        }
    }

    @Test
    public void aDialogCannotFollowAReusedIdOrPageEvenAfterUndoAndRedo() throws Exception
    {
        SessionProbe probe = fixture("AiEdtEditorStaleDialog", false);
        FormEditingSession session = OpenFormSessions.open(probe.file());
        try
        {
            assertTrue(session.edit("add_page", Map.of("name", "ProbePage", "title", "Captured page")).done);
            var args = Map.of("type", "Label", "name", "Reused", "page", "ProbePage");
            assertTrue(session.edit("add_element", args).done);
            FormSnapshot opened = session.snapshot();
            FormSnapshot.Element original = named(opened, "Reused");
            String oldText = session.currentFormText();
            assertTrue(session.undo().done);
            assertTrue(session.redo().done);
            assertEquals(oldText, session.currentFormText());
            assertFalse(FormEditorCommands.geometry(session, opened, original.id, "12", "4", "103", "24").done);

            assertTrue(session.edit("remove_element", Map.of("elementName", original.name)).done);
            assertTrue(session.edit("remove_page", Map.of("name", "ProbePage")).done);
            assertTrue(session.edit("add_page", Map.of("name", "ProbePage", "title", "Replacement page")).done);
            assertTrue(session.edit("add_element", args).done);
            assertEquals(original.id, named(session.snapshot(), original.name).id);
            String before = session.currentFormText();
            assertFalse(FormEditorCommands.geometry(session, opened, original.id, "12", "4", "103", "24").done);
            assertFalse(add(session, opened, null, "ProbePage", "Misplaced", null).done);
            assertFalse(add(session, session.snapshot(), null, "MissingPage", "Misplaced", null).done);
            assertFalse(FormEditorCommands.geometry(session, session.snapshot(), named(session.snapshot(), original.name).id,
                "2147483647", "4", "1", "24").done);
            assertEquals(before, session.currentFormText());
            assertTrue(session.save().written);
            FormSnapshot oldSessionSnapshot = session.snapshot();
            OpenFormSessions.release(session);
            session = OpenFormSessions.open(probe.file());
            assertFalse(add(session, oldSessionSnapshot, null, "ProbePage", "Misplaced", null).done);
            assertEquals(before, session.currentFormText());
        }
        finally
        {
            OpenFormSessions.release(session);
            probe.dispose();
        }
    }

    private static FormSnapshot.Element named(FormSnapshot snapshot, String name)
    {
        return snapshot.allElements.stream().filter(element -> name.equals(element.name)).findFirst().orElseThrow();
    }

    private static FormEditingSession.Edit add(FormEditingSession session, FormSnapshot shown, String parentId,
        String page, String name, String path)
    {
        return FormEditorCommands.add(session, shown, parentId, page, path == null ? "Label" : "Field", name,
            null, path, new int[] {12, 14, 108, 36});
    }

    private static ru.aiedt.mcp.oform.layout.FormLayout read(String text)
    {
        var layout = LayoutReader.readForEditor(BraceTree.parse(text), "Catalog");
        layout.resolve(LayoutNames.NONE);
        return layout;
    }
}
