/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.InternalEObject;
import org.junit.Test;

import com._1c.g5.v8.dt.form.model.Button;
import com._1c.g5.v8.dt.form.model.Decoration;
import com._1c.g5.v8.dt.form.model.DynamicListExtInfo;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormAttribute;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.FormField;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.PictureRef;
import com._1c.g5.v8.dt.metadata.dbview.DbViewFactory;
import com._1c.g5.v8.dt.metadata.dbview.DbViewTableDef;
import com._1c.g5.v8.dt.metadata.mdclass.CommonPicture;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.DocumentJournal;
import com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.PaletteColor;
import com._1c.g5.v8.dt.metadata.mdclass.SettingsStorage;
import com._1c.g5.v8.dt.metadata.mdclass.StyleItem;

/**
 * What a form refers to, read from a form built the way EDT builds one.
 * <p>
 * The fixtures are the model's own factories, and the references are the shapes the model
 * actually carries: a picture sits in a {@code PictureRef} whose own {@code picture} names the
 * configuration's common picture, a colour is a style reference whose {@code color} names the
 * appearance element contained by the style item, and a dynamic list's main table is a view whose
 * {@code mdObject} is the object shown.
 * </p>
 */
public class FormResourceReaderTest
{
    private static Form form()
    {
        return FormFactory.eINSTANCE.createForm();
    }

    private static void show(Form form, Button button, CommonPicture picture)
    {
        PictureRef reference = McoreFactory.eINSTANCE.createPictureRef();
        reference.setPicture(picture);
        button.setName("Send");
        button.setPicture(reference);
        form.getItems().add(button);
    }

    private static CommonPicture commonPicture(String name)
    {
        CommonPicture picture = MdClassFactory.eINSTANCE.createCommonPicture();
        picture.setName(name);
        return picture;
    }

    private static <T extends org.eclipse.emf.ecore.EObject> T unresolved(T proxy, String uri)
    {
        ((InternalEObject)proxy).eSetProxyURI(URI.createURI(uri));
        return proxy;
    }

    private static Set<String> addresses(FormResourceBorrow.Request request)
    {
        Set<String> found = new LinkedHashSet<>();
        for (FormResourceBorrow.Reference reference : request.references)
        {
            found.add(reference.fqn);
        }
        return found;
    }

    private static List<String> kinds(FormResourceBorrow.Request request, String fqn)
    {
        List<String> found = new ArrayList<>();
        for (FormResourceBorrow.Reference reference : request.references)
        {
            if (reference.fqn.equals(fqn))
            {
                found.add(reference.kind);
            }
        }
        return found;
    }

    /** A picture the form shows is a common picture of the configuration, and is read as one. */
    @Test
    public void aPictureTheFormShowsIsACommonPicture()
    {
        Form form = form();
        show(form, FormFactory.eINSTANCE.createButton(), commonPicture("Logo"));

        FormResourceBorrow.Request request = FormResourceReader.read(form);

        assertEquals(Set.of("CommonPicture.Logo"), addresses(request));
        assertEquals(List.of(FormResourceBorrow.COMMON_PICTURE), kinds(request, "CommonPicture.Logo"));
        assertTrue(request.unresolved.isEmpty());
    }

    /** A colour is a style reference: the object to borrow is the style item that carries it. */
    @Test
    public void aStyleColourIsReadAsItsStyleItem()
    {
        Form form = form();
        StyleItem accent = MdClassFactory.eINSTANCE.createStyleItem();
        accent.setName("Accent");
        com._1c.g5.v8.dt.mcore.StyleColor appearance = McoreFactory.eINSTANCE.createStyleColor();
        appearance.setColor(McoreFactory.eINSTANCE.createColorDef());
        accent.setAppearanceItem(appearance);
        com._1c.g5.v8.dt.mcore.StyleColor used = McoreFactory.eINSTANCE.createStyleColor();
        used.setColor(appearance);
        Decoration title = FormFactory.eINSTANCE.createDecoration();
        title.setName("Title");
        title.setTextColor(used);
        form.getItems().add(title);

        FormResourceBorrow.Request request = FormResourceReader.read(form);

        assertEquals(Set.of("StyleItem.Accent"), addresses(request));
        assertEquals(List.of(FormResourceBorrow.STYLE_ITEM), kinds(request, "StyleItem.Accent"));
    }

    /** A palette colour is read as the palette colour the form draws with. */
    @Test
    public void aPaletteColourIsReadAsItsPaletteColour()
    {
        Form form = form();
        PaletteColor brand = MdClassFactory.eINSTANCE.createPaletteColor();
        brand.setName("Brand");
        com._1c.g5.v8.dt.mcore.PaletteColor appearance = McoreFactory.eINSTANCE.createPaletteColor();
        appearance.setColor(McoreFactory.eINSTANCE.createColorDef());
        brand.setAppearanceItem(appearance);
        com._1c.g5.v8.dt.mcore.PaletteColor used = McoreFactory.eINSTANCE.createPaletteColor();
        used.setColor(appearance);
        Button button = FormFactory.eINSTANCE.createButton();
        button.setName("Save");
        button.setBackColor(used);
        form.getItems().add(button);

        FormResourceBorrow.Request request = FormResourceReader.read(form);

        assertEquals(Set.of("PaletteColor.Brand"), addresses(request));
        assertEquals(List.of(FormResourceBorrow.PALETTE_COLOR), kinds(request, "PaletteColor.Brand"));
    }

    /** The settings storage a form reads is one of its resources. */
    @Test
    public void aSettingsStorageIsRead()
    {
        Form form = form();
        SettingsStorage storage = MdClassFactory.eINSTANCE.createSettingsStorage();
        storage.setName("FormsSettings");
        form.setSettingsStorage(storage);

        FormResourceBorrow.Request request = FormResourceReader.read(form);

        assertEquals(Set.of("SettingsStorage.FormsSettings"), addresses(request));
    }

    /** A command the form's command interface names is read from the interface items. */
    @Test
    public void aCommandOfTheCommandInterfaceIsRead()
    {
        Form form = form();
        com._1c.g5.v8.dt.metadata.mdclass.CommonCommand command =
            MdClassFactory.eINSTANCE.createCommonCommand();
        command.setName("Print");
        com._1c.g5.v8.dt.form.model.FormCommandInterfaceItem item =
            FormFactory.eINSTANCE.createFormCommandInterfaceItem();
        item.setCommand(command);
        com._1c.g5.v8.dt.form.model.FormCommandInterface commandInterface =
            FormFactory.eINSTANCE.createFormCommandInterface();
        commandInterface.setCommandBar(FormFactory.eINSTANCE.createFormCommandInterfaceItems());
        commandInterface.getCommandBar().getCmiFragmentRecord().add(item);
        form.setCommandInterface(commandInterface);

        FormResourceBorrow.Request request = FormResourceReader.read(form);

        assertEquals(Set.of("CommonCommand.Print"), addresses(request));
        assertEquals(List.of(FormResourceBorrow.COMMON_COMMAND), kinds(request, "CommonCommand.Print"));
    }

    /**
     * A journal the list shows is borrowed as one object: the documents it registers are a
     * reference of the journal, and borrowing the journal must not bring them in.
     */
    @Test
    public void aJournalReferenceBringsTheJournalAndNotItsDocuments()
    {
        Form form = form();
        DocumentJournal journal = MdClassFactory.eINSTANCE.createDocumentJournal();
        journal.setName("Sales");
        for (String name : List.of("Order", "Invoice"))
        {
            Document document = MdClassFactory.eINSTANCE.createDocument();
            document.setName(name);
            journal.getRegisteredDocuments().add(document);
        }
        DbViewTableDef view = DbViewFactory.eINSTANCE.createDbViewTableDef();
        view.setMdObject(journal);
        DynamicListExtInfo list = FormFactory.eINSTANCE.createDynamicListExtInfo();
        list.setMainTable(view);
        FormAttribute rows = FormFactory.eINSTANCE.createFormAttribute();
        rows.setName("Rows");
        rows.setExtInfo(list);
        form.getAttributes().add(rows);

        FormResourceBorrow.Request request = FormResourceReader.read(form);

        assertEquals(Set.of("DocumentJournal.Sales"), addresses(request));
        for (String address : addresses(request))
        {
            assertFalse("a document of the journal is a reference of it, not a resource of the " //$NON-NLS-1$
                + "form: " + address, address.startsWith("Document.")); //$NON-NLS-1$
        }
        assertEquals(2, journal.getRegisteredDocuments().size());
    }

    /** A reference that cannot be resolved is named, not left out of the answer. */
    @Test
    public void aReferenceThatNamesNothingIsReported()
    {
        Form form = form();
        Button broken = FormFactory.eINSTANCE.createButton();
        PictureRef reference = McoreFactory.eINSTANCE.createPictureRef();
        reference.setPicture(unresolved(MdClassFactory.eINSTANCE.createCommonPicture(),
            "platform:/resource/Base/src/pictures/1")); //$NON-NLS-1$
        broken.setName("Broken");
        broken.setPicture(reference);
        form.getItems().add(broken);

        FormResourceBorrow.Request request = FormResourceReader.read(form);

        assertTrue(addresses(request).toString(), request.references.isEmpty());
        assertEquals(1, request.unresolved.size());
        assertEquals(FormResourceBorrow.COMMON_PICTURE, request.unresolved.get(0).kind);
        assertTrue(request.unresolved.get(0).reason, request.unresolved.get(0).reason.length() > 0);
    }

    /** A style reference that does not resolve is named as the style item it was meant to be. */
    @Test
    public void anUnresolvedStyleReferenceIsReportedAsItsKind()
    {
        Form form = form();
        com._1c.g5.v8.dt.mcore.StyleColor used = McoreFactory.eINSTANCE.createStyleColor();
        used.setColor(unresolved(McoreFactory.eINSTANCE.createStyleColor(),
            "platform:/resource/Base/src/Styles/1")); //$NON-NLS-1$
        FormField field = FormFactory.eINSTANCE.createFormField();
        field.setName("Amount");
        field.setTitleTextColor(used);
        form.getItems().add(field);

        FormResourceBorrow.Request request = FormResourceReader.read(form);

        assertTrue(addresses(request).toString(), request.references.isEmpty());
        assertEquals(1, request.unresolved.size());
        assertEquals(FormResourceBorrow.STYLE_ITEM, request.unresolved.get(0).kind);
    }

    /** An object a form refers to but does not show is not a resource of the form. */
    @Test
    public void aFunctionalOptionOfAnItemIsNotAResource()
    {
        Form form = form();
        FunctionalOption option = MdClassFactory.eINSTANCE.createFunctionalOption();
        option.setName("OnlyWholesale");
        com._1c.g5.v8.dt.form.model.FormCommand command = FormFactory.eINSTANCE.createFormCommand();
        command.setName("Recalculate");
        command.getFunctionalOptions().add(option);
        form.getFormCommands().add(command);
        show(form, FormFactory.eINSTANCE.createButton(), commonPicture("Logo"));

        FormResourceBorrow.Request request = FormResourceReader.read(form);

        assertEquals(Set.of("CommonPicture.Logo"), addresses(request));
        for (String address : addresses(request))
        {
            assertFalse(address, address.contains("FunctionalOption")); //$NON-NLS-1$
        }
    }

    /** A form nobody handed in is not a form without resources, and the request says which. */
    @Test
    public void aFormThatWasNotReadSaysSo()
    {
        FormResourceBorrow.Request request = FormResourceReader.read(null);

        assertNotNull(request);
        assertNotNull("a form that was not read must say so, not answer with no resources", //$NON-NLS-1$
            request.unread);
        assertTrue(request.references.isEmpty());
    }

    /** The same picture shown twice is one address. */
    @Test
    public void oneResourceReachedTwiceIsOneAddress()
    {
        Form form = form();
        CommonPicture logo = commonPicture("Logo");
        show(form, FormFactory.eINSTANCE.createButton(), logo);
        Button other = FormFactory.eINSTANCE.createButton();
        other.setName("Resend");
        PictureRef reference = McoreFactory.eINSTANCE.createPictureRef();
        reference.setPicture(logo);
        other.setPicture(reference);
        form.getItems().add(other);

        FormResourceBorrow.Request request = FormResourceReader.read(form);

        assertEquals(1, request.references.size());
        assertEquals("CommonPicture.Logo", request.references.get(0).fqn); //$NON-NLS-1$
    }
}
