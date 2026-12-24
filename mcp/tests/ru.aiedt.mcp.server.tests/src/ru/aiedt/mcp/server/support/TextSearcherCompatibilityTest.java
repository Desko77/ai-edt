/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class TextSearcherCompatibilityTest
{
    private static final Class<?>[] COMMON = {String.class, Integer.class, Long.class, Double.class,
        Character.class, Object.class};
    private static final Object[] VALUES = {"query", "scope", 1, 2L, 3D, 'a', "host"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    public static final class V12
    {
        public V12(String query, boolean regex, String scope, Integer c, Long m, Double i, Character r, Object h) { }
    }
    public static final class V13
    {
        public V13(String query, String scope, Integer c, Long m, Double i, Character r, Object h) { }
    }
    public static final class V14
    {
        public V14(String query, String scope, Integer c, Long m, Double i, Character r, Object h, Runnable derived) { }
    }
    public static final class Unknown
    {
        public Unknown(String query, String scope, Integer c, Long m, Double i, Character r, Object h, String extra) { }
    }

    @Test
    public void selectsByExactSignatureAndDoesNotAskOlderVersionsForTheProvider() throws Exception
    {
        var old = TextSearcherCompatibility.select(V12.class, COMMON, () -> { throw new AssertionError(); });
        var middle = TextSearcherCompatibility.select(V13.class, COMMON, () -> { throw new AssertionError(); });
        var modern = TextSearcherCompatibility.select(V14.class, COMMON, () -> Runnable.class);
        assertEquals(boolean.class, old.getParameterTypes()[1]);
        assertEquals(7, middle.getParameterCount());
        assertEquals(Runnable.class, modern.getParameterTypes()[7]);
    }

    @Test(expected = NoSuchMethodException.class)
    public void rejectsAnUnknownDescriptorOfTheSameArity() throws Exception
    {
        TextSearcherCompatibility.select(Unknown.class, COMMON, () -> Runnable.class);
    }

    @Test
    public void addsOnlyTheArgumentForTheSelectedSignature() throws Exception
    {
        var old = TextSearcherCompatibility.select(V12.class, COMMON, () -> { throw new AssertionError(); });
        var middle = TextSearcherCompatibility.select(V13.class, COMMON, () -> { throw new AssertionError(); });
        var modern = TextSearcherCompatibility.select(V14.class, COMMON, () -> Runnable.class);
        assertArrayEquals(new Object[] {VALUES[0], false, VALUES[1], 1, 2L, 3D, 'a', VALUES[6]},
            TextSearcherCompatibility.arguments(old, VALUES, () -> { throw new AssertionError(); }));
        assertArrayEquals(VALUES, TextSearcherCompatibility.arguments(middle, VALUES, () -> { throw new AssertionError(); }));
        Runnable provider = () -> { };
        assertArrayEquals(new Object[] {VALUES[0], VALUES[1], 1, 2L, 3D, 'a', VALUES[6], provider},
            TextSearcherCompatibility.arguments(modern, VALUES, () -> provider));
    }
}
