/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.lang.reflect.Constructor;
import java.util.Arrays;

/** Exact constructor descriptors for EDT's optional TextSearcher (12.3, 13 and 14). */
public final class TextSearcherCompatibility
{
    private TextSearcherCompatibility() { }

    @FunctionalInterface
    public interface Lookup<T>
    {
        T get() throws ReflectiveOperationException;
    }

    /** The common types start with scope and collector; the query type is supplied here. */
    public static Constructor<?> select(Class<?> searcher, Class<?>[] common, Lookup<Class<?>> derived)
        throws ReflectiveOperationException
    {
        Class<?>[] standard = new Class<?>[common.length + 1];
        standard[0] = String.class;
        System.arraycopy(common, 0, standard, 1, common.length);
        try
        {
            return searcher.getConstructor(standard);
        }
        catch (NoSuchMethodException absent13)
        {
            // EDT 13's descriptor is not present; try the supported descriptors on either side.
        }
        Class<?>[] legacy = new Class<?>[standard.length + 1];
        legacy[0] = String.class;
        legacy[1] = boolean.class;
        System.arraycopy(common, 0, legacy, 2, common.length);
        try
        {
            return searcher.getConstructor(legacy);
        }
        catch (NoSuchMethodException absent12)
        {
            // EDT 14 drops the boolean and appends the derived-data provider.
        }
        Class<?>[] modern = Arrays.copyOf(standard, standard.length + 1);
        modern[standard.length] = derived.get();
        return searcher.getConstructor(modern);
    }

    /** Forms the arguments for the selected constructor without resolving unused dependencies. */
    public static Object[] arguments(Constructor<?> constructor, Object[] standard, Lookup<?> derived)
        throws ReflectiveOperationException
    {
        if (constructor.getParameterCount() == standard.length)
        {
            return standard;
        }
        if (constructor.getParameterTypes()[1] != boolean.class)
        {
            Object[] args = Arrays.copyOf(standard, standard.length + 1);
            args[standard.length] = derived.get();
            return args;
        }
        Object[] args = new Object[standard.length + 1];
        args[0] = standard[0];
        args[1] = Boolean.FALSE;
        System.arraycopy(standard, 1, args, 2, standard.length - 1);
        return args;
    }
}
