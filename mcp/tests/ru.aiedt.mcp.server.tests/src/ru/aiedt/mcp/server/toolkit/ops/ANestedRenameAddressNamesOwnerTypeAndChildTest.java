/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogCommand;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogForm;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.DocumentAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.DocumentCommand;
import com._1c.g5.v8.dt.metadata.mdclass.DocumentForm;
import com._1c.g5.v8.dt.metadata.mdclass.DocumentTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.InformationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.InformationRegisterDimension;
import com._1c.g5.v8.dt.metadata.mdclass.InformationRegisterResource;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.Template;
import ru.aiedt.mcp.server.support.MetadataTypeCatalog;

/**
 * A rename address that reaches a nested form, template or command names the owner, the child
 * type and the child name.
 * <p>
 * The address walker is pinned on an in-memory configuration: same-named children of different
 * owners or kinds stay apart, an incomplete or ambiguous address and an unsupported child type are
 * refused before anything could be written, and the four older child kinds and top-level objects
 * resolve exactly as before. The dry-run decision is pinned separately because the write path
 * itself runs on the EDT UI thread, which the headless runtime does not provide.
 * </p>
 */
public class ANestedRenameAddressNamesOwnerTypeAndChildTest
{
    private Configuration configuration;

    private Document order;

    private Document other;

    private DocumentForm orderForm;

    private DocumentForm sameNameForm;

    private DocumentForm otherSameNameForm;

    private DocumentCommand sameNameCommand;

    private DocumentCommand commandOnlyName;

    private Template printForm;

    private DocumentCommand doSomething;

    private Catalog nomenclature;

    private CatalogForm itemForm;

    private Template catalogTemplate;

    private CatalogCommand catalogCommand;

    private DocumentAttribute amount;

    private DocumentTabularSection lines;

    private InformationRegisterDimension key;

    private InformationRegisterResource value;

    /**
     * Builds a configuration holding documents, a catalog and a register with children of every
     * supported kind.
     */
    @Before
    public void buildModel()
    {
        configuration = MdClassFactory.eINSTANCE.createConfiguration();
        configuration.setName("TestConfiguration"); //$NON-NLS-1$

        order = MdClassFactory.eINSTANCE.createDocument();
        order.setName("Order"); //$NON-NLS-1$
        configuration.getDocuments().add(order);

        other = MdClassFactory.eINSTANCE.createDocument();
        other.setName("Other"); //$NON-NLS-1$
        configuration.getDocuments().add(other);

        orderForm = MdClassFactory.eINSTANCE.createDocumentForm();
        orderForm.setName("OrderForm"); //$NON-NLS-1$
        order.getForms().add(orderForm);

        sameNameForm = MdClassFactory.eINSTANCE.createDocumentForm();
        sameNameForm.setName("SameName"); //$NON-NLS-1$
        order.getForms().add(sameNameForm);

        otherSameNameForm = MdClassFactory.eINSTANCE.createDocumentForm();
        otherSameNameForm.setName("SameName"); //$NON-NLS-1$
        other.getForms().add(otherSameNameForm);

        sameNameCommand = MdClassFactory.eINSTANCE.createDocumentCommand();
        sameNameCommand.setName("SameName"); //$NON-NLS-1$
        order.getCommands().add(sameNameCommand);

        commandOnlyName = MdClassFactory.eINSTANCE.createDocumentCommand();
        commandOnlyName.setName("CommandOnlyName"); //$NON-NLS-1$
        order.getCommands().add(commandOnlyName);

        printForm = MdClassFactory.eINSTANCE.createTemplate();
        printForm.setName("PrintForm"); //$NON-NLS-1$
        order.getTemplates().add(printForm);

        doSomething = MdClassFactory.eINSTANCE.createDocumentCommand();
        doSomething.setName("DoSomething"); //$NON-NLS-1$
        order.getCommands().add(doSomething);

        nomenclature = MdClassFactory.eINSTANCE.createCatalog();
        nomenclature.setName("Nomenclature"); //$NON-NLS-1$
        configuration.getCatalogs().add(nomenclature);

        itemForm = MdClassFactory.eINSTANCE.createCatalogForm();
        itemForm.setName("ItemForm"); //$NON-NLS-1$
        nomenclature.getForms().add(itemForm);

        catalogTemplate = MdClassFactory.eINSTANCE.createTemplate();
        catalogTemplate.setName("PrintForm"); //$NON-NLS-1$
        nomenclature.getTemplates().add(catalogTemplate);

        catalogCommand = MdClassFactory.eINSTANCE.createCatalogCommand();
        catalogCommand.setName("DoSomething"); //$NON-NLS-1$
        nomenclature.getCommands().add(catalogCommand);

        amount = MdClassFactory.eINSTANCE.createDocumentAttribute();
        amount.setName("Amount"); //$NON-NLS-1$
        order.getAttributes().add(amount);

        lines = MdClassFactory.eINSTANCE.createDocumentTabularSection();
        lines.setName("Lines"); //$NON-NLS-1$
        order.getTabularSections().add(lines);

        InformationRegister settings = MdClassFactory.eINSTANCE.createInformationRegister();
        settings.setName("Settings"); //$NON-NLS-1$
        configuration.getInformationRegisters().add(settings);

        key = MdClassFactory.eINSTANCE.createInformationRegisterDimension();
        key.setName("Key"); //$NON-NLS-1$
        settings.getDimensions().add(key);

        value = MdClassFactory.eINSTANCE.createInformationRegisterResource();
        value.setName("Value"); //$NON-NLS-1$
        settings.getResources().add(value);
    }

    /**
     * A document form is resolved by the owner it belongs to and its own type.
     */
    @Test
    public void aFormIsFoundByOwnerAndType()
    {
        MetadataObjectRenamer.Resolution form =
            MetadataObjectRenamer.resolveObject(configuration, "Document.Order.Form.OrderForm"); //$NON-NLS-1$
        assertNull(form.error, form.error);
        assertSame(orderForm, form.object);
        assertEquals("Form", form.kind); //$NON-NLS-1$
    }

    /**
     * A catalog template is resolved by the owner it belongs to and its own type.
     */
    @Test
    public void aTemplateIsFoundByOwnerAndType()
    {
        MetadataObjectRenamer.Resolution template =
            MetadataObjectRenamer.resolveObject(configuration, "Catalog.Nomenclature.Template.PrintForm"); //$NON-NLS-1$
        assertNull(template.error, template.error);
        assertSame(catalogTemplate, template.object);
        assertEquals("Template", template.kind); //$NON-NLS-1$
    }

    /**
     * A document command is resolved by the owner it belongs to and its own type.
     */
    @Test
    public void aCommandIsFoundByOwnerAndType()
    {
        MetadataObjectRenamer.Resolution command =
            MetadataObjectRenamer.resolveObject(configuration, "Document.Order.Command.DoSomething"); //$NON-NLS-1$
        assertNull(command.error, command.error);
        assertSame(doSomething, command.object);
        assertEquals("Command", command.kind); //$NON-NLS-1$
    }

    /**
     * The three child types accept the singular and plural English spellings and both Russian
     * numbers, in any case, just as the older child kinds do.
     */
    @Test
    public void theTypeTokenAcceptsEnglishAndRussianSingularAndPlural()
    {
        String[] formTokens = {"Form", "Forms", "Форма", "Формы", "form", "ФОРМЫ"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        for (String token : formTokens)
        {
            MetadataObjectRenamer.Resolution form =
                MetadataObjectRenamer.resolveObject(configuration, "Document.Order." + token + ".OrderForm"); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(token + ": " + form.error, form.error); //$NON-NLS-1$
            assertSame(token, orderForm, form.object);
        }
        String[] templateTokens = {"Template", "Templates", "Макет", "Макеты"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        for (String token : templateTokens)
        {
            MetadataObjectRenamer.Resolution template =
                MetadataObjectRenamer.resolveObject(configuration, "Catalog.Nomenclature." + token + ".PrintForm"); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(token + ": " + template.error, template.error); //$NON-NLS-1$
            assertSame(token, catalogTemplate, template.object);
        }
        String[] commandTokens = {"Command", "Commands", "Команда", "Команды"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        for (String token : commandTokens)
        {
            MetadataObjectRenamer.Resolution command =
                MetadataObjectRenamer.resolveObject(configuration, "Document.Order." + token + ".DoSomething"); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(token + ": " + command.error, command.error); //$NON-NLS-1$
            assertSame(token, doSomething, command.object);
        }
    }

    /**
     * Same-named children of different owners do not mix, and a child type is part of the identity:
     * the form and the command both called SameName under the same document are different objects.
     */
    @Test
    public void sameNamedChildrenOfDifferentOwnersAndTypesStayApart()
    {
        MetadataObjectRenamer.Resolution orderResolution =
            MetadataObjectRenamer.resolveObject(configuration, "Document.Order.Form.SameName"); //$NON-NLS-1$
        MetadataObjectRenamer.Resolution otherResolution =
            MetadataObjectRenamer.resolveObject(configuration, "Document.Other.Form.SameName"); //$NON-NLS-1$
        MetadataObjectRenamer.Resolution commandResolution =
            MetadataObjectRenamer.resolveObject(configuration, "Document.Order.Command.SameName"); //$NON-NLS-1$

        assertNull(orderResolution.error, orderResolution.error);
        assertNull(otherResolution.error, otherResolution.error);
        assertNull(commandResolution.error, commandResolution.error);
        assertSame(sameNameForm, orderResolution.object);
        assertSame(otherSameNameForm, otherResolution.object);
        assertSame(sameNameCommand, commandResolution.object);
    }

    /**
     * An address that stops at the child type, carries no child type at all or has an extra
     * trailing segment is refused; it must never fall back to and rename the owner object.
     */
    @Test
    public void anIncompleteAddressIsRefusedInsteadOfRenamingTheOwner()
    {
        String[] incomplete = {
            "Document", //$NON-NLS-1$
            "Document.Order.Form", //$NON-NLS-1$
            "Document.Order.OrderForm", //$NON-NLS-1$
            "Document.Order.Form.OrderForm.Extra", //$NON-NLS-1$
            "Document.Order..OrderForm", //$NON-NLS-1$
        };
        for (String address : incomplete)
        {
            MetadataObjectRenamer.Resolution resolution =
                MetadataObjectRenamer.resolveObject(configuration, address);
            assertNull(address, resolution.object);
            assertNotNull(address, resolution.error);
            assertTrue(address + ": " + resolution.error, resolution.error.contains("Incomplete address")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(address + ": " + resolution.error,
                resolution.error.contains("Type.Name.ChildType.ChildName") //$NON-NLS-1$
                    || resolution.error.contains("every segment")); //$NON-NLS-1$
        }
        MetadataObjectRenamer.Resolution ownerFalling =
            MetadataObjectRenamer.resolveObject(configuration, "Document.Order.Form"); //$NON-NLS-1$
        assertTrue(ownerFalling.error, ownerFalling.error.contains("not renamed through a child address")); //$NON-NLS-1$
    }

    /**
     * A child type this tool does not rename is refused with the supported list, not treated as a
     * missing child and not resolved as its owner.
     */
    @Test
    public void anUnsupportedChildTypeIsRefusedWithTheAcceptedTypes()
    {
        MetadataObjectRenamer.Resolution typo =
            MetadataObjectRenamer.resolveObject(configuration, "Document.Order.Atribute.Amount"); //$NON-NLS-1$
        assertNull(typo.object);
        assertNotNull(typo.error);
        assertTrue(typo.error, typo.error.contains("Unsupported child type 'Atribute'")); //$NON-NLS-1$
        assertTrue(typo.error, typo.error.contains(
            "Attribute, TabularSection, Dimension, Resource, Form, Template and Command")); //$NON-NLS-1$

        MetadataObjectRenamer.Resolution otherKind =
            MetadataObjectRenamer.resolveObject(configuration, "Document.Order.StandardAttribute.Code"); //$NON-NLS-1$
        assertNull(otherKind.object);
        assertNotNull(otherKind.error);
        assertTrue(otherKind.error, otherKind.error.contains("Unsupported child type")); //$NON-NLS-1$
    }

    /**
     * A valid child type that has no object by that name under the owner is a plain missing object.
     */
    @Test
    public void aMissingChildIsReportedAsNoSuchObject()
    {
        MetadataObjectRenamer.Resolution missing =
            MetadataObjectRenamer.resolveObject(configuration, "Document.Order.Form.Missing"); //$NON-NLS-1$
        assertNull(missing.object);
        assertNotNull(missing.error);
        assertTrue(missing.error, missing.error.startsWith("No such object")); //$NON-NLS-1$
        assertTrue(missing.error, missing.error.contains("Template, Command")); //$NON-NLS-1$
    }

    /**
     * Two children of one owner and kind carrying the same name make the address ambiguous; the
     * resolver refuses instead of picking one.
     */
    @Test
    public void aDuplicateChildNameInOneOwnerIsAmbiguous()
    {
        DocumentForm duplicate = MdClassFactory.eINSTANCE.createDocumentForm();
        duplicate.setName("OrderForm"); //$NON-NLS-1$
        order.getForms().add(duplicate);

        MetadataObjectRenamer.Resolution resolution =
            MetadataObjectRenamer.resolveObject(configuration, "Document.Order.Form.OrderForm"); //$NON-NLS-1$
        assertNull(resolution.object);
        assertNotNull(resolution.error);
        assertTrue(resolution.error, resolution.error.contains("Ambiguous address")); //$NON-NLS-1$
        assertTrue(resolution.error, resolution.error.contains("nothing was renamed")); //$NON-NLS-1$
    }

    /**
     * A name already carried by another object of the target's own collection is refused, ignoring
     * case; the object's own name and names in other collections or under other owners are free.
     */
    @Test
    public void aNameConflictIsRefusedBeforeAnyWrite()
    {
        String conflict = MetadataObjectRenamer.nameConflict(configuration, orderForm, "samename", //$NON-NLS-1$
            "Document.Order.Form.OrderForm"); //$NON-NLS-1$
        assertNotNull(conflict);
        assertTrue(conflict, conflict.contains("Rename conflict")); //$NON-NLS-1$
        assertTrue(conflict, conflict.contains("already exists in the same collection")); //$NON-NLS-1$
        assertTrue(conflict, conflict.contains("Nothing was changed")); //$NON-NLS-1$

        assertNotNull("a top-level conflict in the configuration list", //$NON-NLS-1$
            MetadataObjectRenamer.nameConflict(configuration, order, "other", "Document.Order")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull("the object's own name is not a conflict", //$NON-NLS-1$
            MetadataObjectRenamer.nameConflict(configuration, orderForm, "orderform", //$NON-NLS-1$ //$NON-NLS-2$
                "Document.Order.Form.OrderForm")); //$NON-NLS-1$
        assertNull("a free name", //$NON-NLS-1$
            MetadataObjectRenamer.nameConflict(configuration, orderForm, "Renamed", //$NON-NLS-1$ //$NON-NLS-2$
                "Document.Order.Form.OrderForm")); //$NON-NLS-1$
        assertNull("a command name is not in the form collection", //$NON-NLS-1$
            MetadataObjectRenamer.nameConflict(configuration, orderForm, "CommandOnlyName", //$NON-NLS-1$ //$NON-NLS-2$
                "Document.Order.Form.OrderForm")); //$NON-NLS-1$
        assertNull("another owner's form does not take this name", //$NON-NLS-1$
            MetadataObjectRenamer.nameConflict(configuration, otherSameNameForm, "OrderForm", //$NON-NLS-1$ //$NON-NLS-2$
                "Document.Other.Form.SameName")); //$NON-NLS-1$
    }

    /**
     * A borrowed object cannot be renamed in an extension; a native one passes this check.
     */
    @Test
    public void aBorrowedObjectIsRefusedBeforeAnyWrite()
    {
        assertFalse(MetadataObjectRenamer.isBorrowed(orderForm));
        assertNull(MetadataObjectRenamer.borrowedRefusal(orderForm, "Document.Order.Form.OrderForm")); //$NON-NLS-1$

        orderForm.setObjectBelonging(ObjectBelonging.ADOPTED);
        assertTrue(MetadataObjectRenamer.isBorrowed(orderForm));
        String refusal = MetadataObjectRenamer.borrowedRefusal(orderForm,
            "Document.Order.Form.OrderForm"); //$NON-NLS-1$
        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("adopted (borrowed)")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("Nothing was changed")); //$NON-NLS-1$
    }

    /**
     * An explicit dryRun=true wins over confirm=true, so the preview never writes; the standalone
     * schema advertises the argument and the facade already declares it.
     */
    @Test
    public void theDryRunNeverAppliesTheRename()
    {
        assertFalse(MetadataObjectRenamer.appliesRename(true, true));
        assertFalse(MetadataObjectRenamer.appliesRename(false, true));
        assertFalse(MetadataObjectRenamer.appliesRename(false, false));
        assertTrue(MetadataObjectRenamer.appliesRename(true, false));

        String schema = new MetadataObjectRenamer().getInputSchema();
        assertTrue(schema, schema.contains("\"dryRun\"")); //$NON-NLS-1$
    }

    /**
     * The top-level objects and the four older child kinds resolve exactly as before, including
     * the Russian top-level type and the Russian plural child types.
     */
    @Test
    public void theOlderAddressesStillResolve()
    {
        MetadataObjectRenamer.Resolution top =
            MetadataObjectRenamer.resolveObject(configuration, "Document.Order"); //$NON-NLS-1$
        assertNull(top.error, top.error);
        assertSame(order, top.object);
        assertNull(top.kind);

        MetadataObjectRenamer.Resolution russianTop = MetadataObjectRenamer.resolveObject(configuration,
            MetadataTypeCatalog.normalizeFqn("Справочник.Nomenclature")); //$NON-NLS-1$
        assertNull(russianTop.error, russianTop.error);
        assertSame(nomenclature, russianTop.object);

        assertSame(amount, resolved("Document.Order.Attribute.Amount").object); //$NON-NLS-1$
        assertSame(lines, resolved("Document.Order.TabularSection.Lines").object); //$NON-NLS-1$
        assertSame(key, resolved("InformationRegister.Settings.Dimension.Key").object); //$NON-NLS-1$
        assertSame(value, resolved("InformationRegister.Settings.Resource.Value").object); //$NON-NLS-1$
        assertSame(amount, resolved("Document.Order.Реквизиты.Amount").object); //$NON-NLS-1$
        assertSame(lines, resolved("Document.Order.ТабличныеЧасти.Lines").object); //$NON-NLS-1$
        assertSame(key, resolved("InformationRegister.Settings.Измерения.Key").object); //$NON-NLS-1$
        assertSame(value, resolved("InformationRegister.Settings.Ресурсы.Value").object); //$NON-NLS-1$
    }

    /**
     * Resolves one address and fails when it was refused.
     *
     * @param address the address
     * @return the resolved object
     */
    private MetadataObjectRenamer.Resolution resolved(String address)
    {
        MetadataObjectRenamer.Resolution resolution =
            MetadataObjectRenamer.resolveObject(configuration, address);
        assertNull(address + ": " + resolution.error, resolution.error); //$NON-NLS-1$
        return resolution;
    }
}
