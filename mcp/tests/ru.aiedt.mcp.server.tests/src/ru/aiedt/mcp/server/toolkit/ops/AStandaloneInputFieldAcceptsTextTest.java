/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Method;

import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormAttribute;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.FormField;
import com._1c.g5.v8.dt.form.model.InputFieldExtInfo;
import com._1c.g5.v8.dt.form.model.LabelFieldExtInfo;
import com._1c.g5.v8.dt.form.model.ManagedFormFieldType;
import com._1c.g5.v8.dt.form.model.Table;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;

import ru.aiedt.mcp.server.support.BmFormHelper;

/** Exercises the add-field route on detached EDT form objects. */
public class AStandaloneInputFieldAcceptsTextTest
{
    private static final String FIELD = "TextField"; //$NON-NLS-1$
    private static final String ATTRIBUTE = "TextValue"; //$NON-NLS-1$
    private static final String INPUT_FIELD = "InputField"; //$NON-NLS-1$

    private BmFormHelper helper;
    private Form form;

    @Before
    public void createFormWithStringAttribute()
    {
        helper = new BmFormHelper();
        assertTrue("the form model classes must be available", helper.init()); //$NON-NLS-1$
        form = FormFactory.eINSTANCE.createForm();
        FormAttribute attribute = FormFactory.eINSTANCE.createFormAttribute();
        attribute.setName(ATTRIBUTE);
        Type string = McoreFactory.eINSTANCE.createType();
        string.setName("String"); //$NON-NLS-1$
        TypeDescription type = McoreFactory.eINSTANCE.createTypeDescription();
        type.getTypes().add(string);
        attribute.setValueType(type);
        form.getAttributes().add(attribute);
    }

    @Test
    public void aNewStringInputFieldAcceptsTextByDefault() throws Exception
    {
        addField(null, ATTRIBUTE, null);

        FormField field = (FormField)form.getItems().get(0);
        assertEquals(ManagedFormFieldType.INPUT_FIELD, field.getType());
        InputFieldExtInfo input = (InputFieldExtInfo)field.getExtInfo();
        assertFalse(input.isChooseType());
        assertFalse(input.isTypeDomainEnabled());
        assertTrue("a new standalone input field must accept typed text", //$NON-NLS-1$
            input.isTextEdit());
    }

    @Test
    public void anExplicitPropertyEditCanTurnTextInputOff() throws Exception
    {
        addField(INPUT_FIELD, ATTRIBUTE, null);
        InputFieldExtInfo input = (InputFieldExtInfo)((FormField)form.getItems().get(0)).getExtInfo();

        assertTrue(input.isTextEdit());
        assertNull(helper.setItemProperty(form, FIELD, "textEdit", "false")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(input.isTextEdit());
    }

    @Test
    public void aLabelStillHasLabelExtInfo() throws Exception
    {
        addField("Label", ATTRIBUTE, null); //$NON-NLS-1$

        FormField field = (FormField)form.getItems().get(0);
        assertEquals(ManagedFormFieldType.LABEL_FIELD, field.getType());
        assertTrue(field.getExtInfo() instanceof LabelFieldExtInfo);
    }

    @Test
    public void anInputColumnKeepsItsColumnDefaults() throws Exception
    {
        Table table = FormFactory.eINSTANCE.createTable();
        table.setName("Rows"); //$NON-NLS-1$
        form.getItems().add(table);

        addField(INPUT_FIELD, null, table.getName());

        FormField column = (FormField)table.getItems().get(0);
        InputFieldExtInfo input = (InputFieldExtInfo)column.getExtInfo();
        assertTrue(column.isShowInHeader());
        assertTrue(input.isChooseType());
        assertTrue(input.isTypeDomainEnabled());
        assertTrue(input.isTextEdit());
    }

    private void addField(String fieldType, String dataPath, String parentName) throws Exception
    {
        Method add = EditFormTool.class.getDeclaredMethod("executeAddField", //$NON-NLS-1$
            BmFormHelper.class, Object.class, Object.class, String.class, String.class,
            String.class, String.class, String.class, String.class, boolean.class);
        add.setAccessible(true);
        String answer = (String)add.invoke(new EditFormTool(), helper, form, null, FIELD, null,
            fieldType, dataPath, parentName, null, false);
        assertTrue(answer, answer.contains("status: success")); //$NON-NLS-1$
    }
}
