/**
 * AI-EDT Ordinary Forms - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.oform.session;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.Test;

import ru.aiedt.mcp.oform.BraceTree;
import ru.aiedt.mcp.oform.layout.FormLayout;
import ru.aiedt.mcp.oform.layout.LayoutNames;
import ru.aiedt.mcp.oform.layout.LayoutReader;

/**
 * What the snapshot says about a binding and about a command bar's items, so the schematic can
 * draw a field by its resolved name and a bar by the kind each record carries.
 * <p>
 * A binding is resolved only when every segment of its path became a name: an attribute of the
 * form, a standard attribute of the main one, a member the configuration names. A member the
 * layout records by uuid and nothing names stays {@code uuid:<id>} - that is the reader's own
 * wording of an unresolved path, recorded as such, not something guessed from the text. The
 * answer the layout tool gives keeps its shape: the resolution is a flag of the read model and
 * does not reach the wire.
 * </p>
 */
public class ABindingIsMarkedResolvedOnlyWhenEverySegmentHasANameTest
{
    private static final String ARTICLE = "7a1f0c2e-5b6d-4e8f-9a0b-1c2d3e4f5a6b"; //$NON-NLS-1$

    private static final List<String> MENU_KINDS = List.of(FormSnapshot.Button.SUBMENU, FormSnapshot.Button.SEPARATOR, //$NON-NLS-1$
        FormSnapshot.Button.BUTTON, FormSnapshot.Button.SEPARATOR, FormSnapshot.Button.BUTTON, FormSnapshot.Button.BUTTON, //$NON-NLS-1$
        FormSnapshot.Button.SEPARATOR, FormSnapshot.Button.SUBMENU, FormSnapshot.Button.SEPARATOR, FormSnapshot.Button.BUTTON); //$NON-NLS-1$

    private static FormLayout read(String fixture) throws Exception
    {
        return LayoutReader.readForEditor(BraceTree.parse(SessionProbe.fixture("fixtures/" + fixture)), "Catalog"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The editor resolves names from the layout alone: attributes name themselves, a member by uuid does not. */
    @Test
    public void aMemberTheLayoutNamesByUuidStaysUnresolvedWhileNamesResolve() throws Exception
    {
        FormLayout layout = read("item-form-v27.form"); //$NON-NLS-1$
        layout.resolve(LayoutNames.NONE);
        FormSnapshot snapshot = FormSnapshot.of(layout, "27", null); //$NON-NLS-1$

        FormSnapshot.Element name = named(snapshot, "Наименование"); //$NON-NLS-1$
        assertEquals("Объект.Наименование", name.data); //$NON-NLS-1$
        assertTrue("a standard attribute of the main attribute is named", name.bindingResolved); //$NON-NLS-1$
        FormSnapshot.Element article = named(snapshot, "Артикул"); //$NON-NLS-1$
        assertEquals("Объект.uuid:" + ARTICLE, article.data); //$NON-NLS-1$
        assertFalse("the uuid is kept as recorded and marked unresolved", article.bindingResolved); //$NON-NLS-1$
        FormSnapshot.Element flag = named(snapshot, "ФлагАктивен"); //$NON-NLS-1$
        assertEquals("Активен", flag.data); //$NON-NLS-1$
        assertTrue("a form attribute alone is a resolved binding", flag.bindingResolved); //$NON-NLS-1$
        FormSnapshot.Element label = named(snapshot, "НадписьНаименование"); //$NON-NLS-1$
        assertNull("an element that shows no data has no binding", label.data); //$NON-NLS-1$
        assertFalse(label.bindingResolved);
    }

    /** Once the configuration names the member, the same path reads as a name and is resolved. */
    @Test
    public void theSamePathResolvesOnceTheConfigurationNamesItsMember() throws Exception
    {
        FormLayout layout = read("item-form-v27.form"); //$NON-NLS-1$
        layout.resolve(new LayoutNames()
        {
            @Override public String memberName(String producedTypeUuid, String memberUuid)
            {
                return ARTICLE.equals(memberUuid) ? "Артикул" : null; //$NON-NLS-1$
            }

            @Override public String typeName(String producedTypeUuid) { return null; }
            @Override public String ownerKind(String producedTypeUuid) { return null; }
            @Override public String referencedKind(String producedTypeUuid, String memberUuid) { return null; }
            @Override public String memberTypeUuid(String producedTypeUuid, String memberUuid) { return null; }
            @Override public String memberUuid(String producedTypeUuid, String memberName) { return null; }
            @Override public ru.aiedt.mcp.oform.BraceTree.ListNode memberPattern(String producedTypeUuid, String memberUuid) { return null; }
        });
        FormSnapshot snapshot = FormSnapshot.of(layout, "27", null); //$NON-NLS-1$
        FormSnapshot.Element article = named(snapshot, "Артикул"); //$NON-NLS-1$
        assertEquals("Объект.Артикул", article.data); //$NON-NLS-1$
        assertTrue(article.bindingResolved);
    }

    /** The flag lives on the read model; the layout's answer keeps exactly the keys it had. */
    @Test
    public void theResolutionStaysOffTheWire() throws Exception
    {
        FormLayout layout = read("item-form-v27.form"); //$NON-NLS-1$
        layout.resolve(LayoutNames.NONE);
        FormLayout.Element article = layout.elementNamed("Артикул"); //$NON-NLS-1$
        assertEquals("Объект.uuid:" + ARTICLE, article.data); //$NON-NLS-1$
        assertFalse(article.dataResolved);
        assertTrue("Наименование resolves", layout.elementNamed("Наименование").dataResolved); //$NON-NLS-1$ //$NON-NLS-2$
        Map<String, Object> answer = layout.toMap();
        assertEquals(List.of("layoutVersion", "title", "attributes", "pages", "formHandlers", "elements",
            "elementCount", "unread"), List.copyOf(answer.keySet()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> elements = (List<Map<String, Object>>) answer.get("elements");
        Map<String, Object> element = elements.stream()
            .filter(map -> "Артикул".equals(map.get("name"))).findFirst().orElseThrow();
        assertEquals("Объект.uuid:" + ARTICLE, element.get("data"));
        assertFalse(element.containsKey("bindingResolved"));
        assertFalse(element.containsKey("dataResolved"));
    }

    /**
     * The editor's own edit path has no way to write a binding: the text edit answers its
     * refusal for {@code data} before it would reach a session at all - the probe passes none.
     */
    @Test
    public void aBindingIsNotATextPropertyTheEditorWrites() throws Exception
    {
        FormLayout layout = read("item-form-v27.form"); //$NON-NLS-1$
        layout.resolve(LayoutNames.NONE);
        FormSnapshot snapshot = FormSnapshot.of(layout, "27", null); //$NON-NLS-1$
        FormSnapshot.Element article = named(snapshot, "Артикул"); //$NON-NLS-1$
        FormEditingSession.Edit refused = FormEditorCommands.text(null, snapshot, article.id, "data", "Объект.Наименование"); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("nothing but caption and tooltip go through the text edit", refused.done); //$NON-NLS-1$
    }

    /**
     * An item of a command bar carries the kind its record was typed with: the fixture's first
     * item is named {@code КнопкаОК} and captioned {@code ОК}, and is a separator all the same.
     * The kind is the reader's reading of the record and of the action's type, never a guess
     * from a name or a caption.
     */
    @Test
    public void anItemsKindIsTheOneItsRecordCarriesNotTheOneItsNameSuggests() throws Exception
    {
        FormLayout layout = read("item-form-v27.form"); //$NON-NLS-1$
        layout.resolve(LayoutNames.NONE);
        FormSnapshot.Element bar = named(FormSnapshot.of(layout, "27", null), "ОсновныеДействияФормы"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(2, bar.buttons.size());
        FormSnapshot.Button first = bar.buttons.get(0);
        assertEquals("КнопкаОК", first.name); //$NON-NLS-1$
        assertEquals("ОК", first.title); //$NON-NLS-1$
        assertEquals(FormSnapshot.Button.SEPARATOR, first.kind);
        FormSnapshot.Button second = bar.buttons.get(1);
        assertEquals("КнопкаЗакрыть", second.name); //$NON-NLS-1$
        assertEquals(FormSnapshot.Button.BUTTON, second.kind);

        FormLayout menus = read("panel-submenu-form-v27.form"); //$NON-NLS-1$
        menus.resolve(LayoutNames.NONE);
        FormSnapshot.Element menu = named(FormSnapshot.of(menus, "27", null), "Text24"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the order of the items is the recorded one", MENU_KINDS, //$NON-NLS-1$
            menu.buttons.stream().map(button -> button.kind).toList());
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
