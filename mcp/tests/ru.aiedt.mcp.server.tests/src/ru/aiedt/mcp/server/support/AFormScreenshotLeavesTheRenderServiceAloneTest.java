/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

/**
 * A form picture must not switch EDT's form render mode.
 * <p>
 * EDT reads the buffered-render flag once, when its render service class is initialised, into a
 * {@code static final boolean}; the tool used to overwrite that field in place, which flipped the
 * mode for the whole IDE session - every form, every open editor - to take one screenshot. The mode
 * is now only read, and the code that wrote it is gone.
 * </p>
 * <p>
 * This is the strongest proof the headless harness allows: the service class is resolvable here, so
 * its real flags and its real static final field can be checked around the production mode read. A
 * full capture cannot run without a form editor, so the absence of the writing path is proved on the
 * classes themselves.
 * </p>
 */
public class AFormScreenshotLeavesTheRenderServiceAloneTest
{
    /** The render service whose static final flag decided the session's form rendering. */
    private static final String NATIVE_RENDER_SERVICE =
        "com._1c.g5.v8.dt.form.layout.service.NativeRenderService"; //$NON-NLS-1$

    /** The flag the tool used to overwrite; it is read once when the service class loads. */
    private static final String BUFFERED_RENDER_FLAG = "NATIVE_FORM_BUFFERED_LAYOUT_RENDER"; //$NON-NLS-1$

    /**
     * Reading the mode is read-only: after several queries the service's two public flags and its
     * private static final field hold exactly what they held before.
     *
     * @throws Exception if the service or its flags have moved out of reach
     */
    @Test
    public void readingTheModeChangesNothingInTheRenderService() throws Exception
    {
        Class<?> service = Class.forName(NATIVE_RENDER_SERVICE);
        Method nativeRender = service.getMethod("isNativeRender"); //$NON-NLS-1$
        Method bufferedRender = service.getMethod("isBufferedRender"); //$NON-NLS-1$
        Field flag = service.getDeclaredField(BUFFERED_RENDER_FLAG);
        flag.setAccessible(true);

        Object nativeBefore = nativeRender.invoke(null);
        Object bufferedBefore = bufferedRender.invoke(null);
        boolean flagBefore = flag.getBoolean(null);

        for (int call = 0; call < 5; call++)
        {
            assertNotNull("the mode query has to answer", EditorImageCapture.currentRenderMode()); //$NON-NLS-1$
        }

        assertEquals("NativeRenderService.isNativeRender() changed", nativeBefore, nativeRender.invoke(null)); //$NON-NLS-1$
        assertEquals("NativeRenderService.isBufferedRender() changed", bufferedBefore, //$NON-NLS-1$
            bufferedRender.invoke(null));
        assertEquals("the static final buffered render flag was overwritten", flagBefore, flag.getBoolean(null)); //$NON-NLS-1$
    }

    /**
     * The write itself is gone: there is no method that switched buffering on, no constant naming the
     * field it wrote, and no helper that forced a static final. With all three absent, no call of this
     * tool can reach the old write.
     */
    @Test
    public void theCodeThatOverwroteTheFlagIsNoLongerThere()
    {
        assertNull("EditorImageCapture still offers a render-mode switch", //$NON-NLS-1$
            declaredMethod(EditorImageCapture.class, "ensureBufferedNativeRenderMode")); //$NON-NLS-1$
        assertNull("EditorImageCapture still names the field it would overwrite", //$NON-NLS-1$
            declaredField(EditorImageCapture.class, "BUFFERED_RENDER_FIELD")); //$NON-NLS-1$
        assertNull("ReflectionAccess still forces a static final", //$NON-NLS-1$
            declaredMethod(ReflectionAccess.class, "forceStaticFinalBoolean")); //$NON-NLS-1$
    }

    /**
     * The reflection helper offers exactly the three read primitives the plugin needs. A write of a
     * field this plugin does not own would have to be a method here to be callable at all, so the set
     * itself is the contract.
     */
    @Test
    public void theReflectionHelperOffersOnlyReads()
    {
        List<String> methods = new ArrayList<>();
        for (Method method : ReflectionAccess.class.getDeclaredMethods())
        {
            if (Modifier.isPublic(method.getModifiers()))
            {
                methods.add(method.getName());
            }
        }
        Collections.sort(methods);
        assertEquals(Arrays.asList("findMethod", "getFieldValue", "invokeMethod"), methods); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * @param type the class to look in
     * @param name the method name
     * @return the declared method, or {@code null} when the class does not declare one by that name
     */
    private static Method declaredMethod(Class<?> type, String name)
    {
        for (Method method : type.getDeclaredMethods())
        {
            if (method.getName().equals(name))
            {
                return method;
            }
        }
        return null;
    }

    /**
     * @param type the class to look in
     * @param name the field name
     * @return the declared field, or {@code null} when the class does not declare one by that name
     */
    private static Field declaredField(Class<?> type, String name)
    {
        for (Field field : type.getDeclaredFields())
        {
            if (field.getName().equals(name))
            {
                return field;
            }
        }
        return null;
    }
}
