/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationTargetException;

import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.DocumentAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.DocumentCommand;
import com._1c.g5.v8.dt.metadata.mdclass.DocumentForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.Template;

/**
 * A delete address that stops before the child name names no object at all: the owner behind the
 * address must never be removed in its place.
 * <p>
 * The delete resolver walks child pairs after the first two segments and used to return whatever it
 * had reached when a trailing type token carried no name. Document.Order.Form therefore resolved to
 * the document and an apply would have deleted the whole document instead of one form. The address
 * shape check refuses such an address before the refactoring is built, while a complete child
 * address for a form, a template or a command resolves to that child and keeps the owner intact.
 * </p>
 */
public class ANestedDeleteAddressNeverRemovesTheOwnerTest
{
    private Configuration configuration;

    private Document order;

    private DocumentForm orderForm;

    private Template printForm;

    private DocumentCommand doSomething;

    private DocumentAttribute amount;

    /**
     * Builds an in-memory configuration with a document and children of the addressable kinds.
     */
    @Before
    public void buildModel()
    {
        configuration = MdClassFactory.eINSTANCE.createConfiguration();
        configuration.setName("TestConfiguration"); //$NON-NLS-1$

        order = MdClassFactory.eINSTANCE.createDocument();
        order.setName("Order"); //$NON-NLS-1$
        configuration.getDocuments().add(order);

        orderForm = MdClassFactory.eINSTANCE.createDocumentForm();
        orderForm.setName("OrderForm"); //$NON-NLS-1$
        order.getForms().add(orderForm);

        printForm = MdClassFactory.eINSTANCE.createTemplate();
        printForm.setName("PrintForm"); //$NON-NLS-1$
        order.getTemplates().add(printForm);

        doSomething = MdClassFactory.eINSTANCE.createDocumentCommand();
        doSomething.setName("DoSomething"); //$NON-NLS-1$
        order.getCommands().add(doSomething);

        amount = MdClassFactory.eINSTANCE.createDocumentAttribute();
        amount.setName("Amount"); //$NON-NLS-1$
        order.getAttributes().add(amount);
    }

    /**
     * A full child address resolves to the child, including a form, a template and a command.
     */
    @Test
    public void aCompleteChildAddressResolvesTheChild()
    {
        assertSame(orderForm,
            MetadataObjectDeleter.resolveObject(configuration, "Document.Order.Form.OrderForm")); //$NON-NLS-1$
        assertSame(printForm,
            MetadataObjectDeleter.resolveObject(configuration, "Document.Order.Template.PrintForm")); //$NON-NLS-1$
        assertSame(doSomething,
            MetadataObjectDeleter.resolveObject(configuration, "Document.Order.Command.DoSomething")); //$NON-NLS-1$
        assertSame(amount,
            MetadataObjectDeleter.resolveObject(configuration, "Document.Order.Attribute.Amount")); //$NON-NLS-1$
        assertSame(order, MetadataObjectDeleter.resolveObject(configuration, "Document.Order")); //$NON-NLS-1$
        assertSame("the English plural names the same form collection", orderForm, //$NON-NLS-1$
            MetadataObjectDeleter.resolveObject(configuration, "Document.Order.forms.OrderForm")); //$NON-NLS-1$
        assertSame("the Russian singular names the same form collection", orderForm, //$NON-NLS-1$
            MetadataObjectDeleter.resolveObject(configuration, "Document.Order.Форма.OrderForm")); //$NON-NLS-1$
    }

    /**
     * An address that names a child type without its child name resolves to nothing, not to the
     * owner; an extra trailing segment is refused the same way.
     */
    @Test
    public void anAddressWithoutTheChildNameDoesNotResolveTheOwner()
    {
        assertNull("Document.Order.Form must not fall back to Document.Order", //$NON-NLS-1$
            MetadataObjectDeleter.resolveObject(configuration, "Document.Order.Form")); //$NON-NLS-1$
        assertNull("a child type without a name is not the owner's form", //$NON-NLS-1$
            MetadataObjectDeleter.resolveObject(configuration, "Document.Order.OrderForm")); //$NON-NLS-1$
        assertNull("an extra trailing segment is incomplete, not the form", //$NON-NLS-1$
            MetadataObjectDeleter.resolveObject(configuration, "Document.Order.Form.OrderForm.Extra")); //$NON-NLS-1$
        assertNull("an extra trailing pair is incomplete too", //$NON-NLS-1$
            MetadataObjectDeleter.resolveObject(configuration, "Document.Order.Attribute.Amount.Extra")); //$NON-NLS-1$
    }

    /**
     * The refusal names the expected address shape, says the owner is not removed through a child
     * address and states that nothing was deleted.
     */
    @Test
    public void anIncompleteAddressIsRefusedWithTheExpectedShape()
    {
        String[] incomplete = {
            "Document.Order.Form", //$NON-NLS-1$
            "Document.Order.OrderForm", //$NON-NLS-1$
            "Document.Order.Form.OrderForm.Extra", //$NON-NLS-1$
            "Document.Order.Attribute.Amount.Extra", //$NON-NLS-1$
            "Document.Order..OrderForm", //$NON-NLS-1$
            "Document.Order.", //$NON-NLS-1$
        };
        for (String address : incomplete)
        {
            String refusal = MetadataObjectDeleter.addressRefusal(address);
            assertNotNull(address, refusal);
            assertTrue(address + ": " + refusal, refusal.contains("Incomplete address")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(address + ": " + refusal,
                refusal.contains("Type.Name.ChildType.ChildName")); //$NON-NLS-1$
            assertTrue(address + ": " + refusal, refusal.contains("Nothing was deleted")); //$NON-NLS-1$
        }
        String ownerAttempt = MetadataObjectDeleter.addressRefusal("Document.Order.Form"); //$NON-NLS-1$
        assertTrue(String.valueOf(ownerAttempt),
            ownerAttempt.contains("not removed through a child address")); //$NON-NLS-1$

        assertNull("a whole object is a valid address", //$NON-NLS-1$
            MetadataObjectDeleter.addressRefusal("Document.Order")); //$NON-NLS-1$
        assertNull("a complete form address is valid", //$NON-NLS-1$
            MetadataObjectDeleter.addressRefusal("Document.Order.Form.OrderForm")); //$NON-NLS-1$
        assertNull("a complete template address is valid", //$NON-NLS-1$
            MetadataObjectDeleter.addressRefusal("Document.Order.Template.PrintForm")); //$NON-NLS-1$
        assertNull("a complete command address is valid", //$NON-NLS-1$
            MetadataObjectDeleter.addressRefusal("Document.Order.Command.DoSomething")); //$NON-NLS-1$
        assertNull("a complete attribute address is valid", //$NON-NLS-1$
            MetadataObjectDeleter.addressRefusal("Document.Order.Attribute.Amount")); //$NON-NLS-1$
    }

    /**
     * A service failure is reported as a service failure; only a missing EDT API is called
     * unsupported. Both refusals say that nothing was changed.
     */
    @Test
    public void aServiceFailureIsNotReportedAsAnUnsupportedChildType()
    {
        String failed = MetadataObjectDeleter.deleteRefactoringFailure("Document.Order.Form.OrderForm", //$NON-NLS-1$
            new IllegalStateException("the model is busy")); //$NON-NLS-1$
        assertTrue(failed, failed.contains("EDT refactoring service failed to build the delete")); //$NON-NLS-1$
        assertTrue(failed, failed.contains("the model is busy")); //$NON-NLS-1$
        assertTrue(failed, failed.endsWith("Nothing was changed.")); //$NON-NLS-1$
        assertFalse(failed, failed.contains("Unsupported")); //$NON-NLS-1$

        String wrapped = MetadataObjectDeleter.deleteRefactoringFailure(
            "Document.Order.Form.OrderForm", //$NON-NLS-1$
            new InvocationTargetException(new IllegalStateException("the model is busy"))); //$NON-NLS-1$
        assertTrue("the reason behind a wrapper is kept: " + wrapped, //$NON-NLS-1$
            wrapped.contains("EDT refactoring service failed to build the delete")); //$NON-NLS-1$
        assertTrue("the cause message is named: " + wrapped, //$NON-NLS-1$
            wrapped.contains("IllegalStateException: the model is busy")); //$NON-NLS-1$
        assertFalse(wrapped, wrapped.contains("Unsupported")); //$NON-NLS-1$

        String unavailable = MetadataObjectDeleter.deleteRefactoringFailure(
            "Document.Order.Form.OrderForm", //$NON-NLS-1$
            new NoSuchMethodError("createMdObjectDeleteRefactoring")); //$NON-NLS-1$
        assertTrue(unavailable, unavailable.startsWith("Unsupported delete for")); //$NON-NLS-1$
        assertTrue(unavailable,
            unavailable.contains("did not provide a delete refactoring for this child type")); //$NON-NLS-1$
        assertTrue(unavailable, unavailable.contains("createMdObjectDeleteRefactoring")); //$NON-NLS-1$
        assertTrue(unavailable, unavailable.contains("Nothing was changed.")); //$NON-NLS-1$
    }
}
