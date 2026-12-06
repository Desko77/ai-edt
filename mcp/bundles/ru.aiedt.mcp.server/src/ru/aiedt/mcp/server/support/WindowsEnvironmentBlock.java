/*
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.support;

import java.util.Map;
import java.util.TreeMap;

/**
 * The explicit environment block the owned spawn can hand to {@code CreateProcessW}.
 * <p>
 * A {@code null} map is not this class: it is the legacy inheritance, and the spawn keeps passing
 * no block for it. A non-null map is an explicit block, and an empty map is an explicit empty
 * environment - one UTF-16 NUL - rather than inheritance.
 * </p>
 * <p>
 * The block is serialized as UTF-16LE the way {@code CREATE_UNICODE_ENVIRONMENT} reads it: one
 * {@code NAME=VALUE} string per variable, each closed by a NUL, and the block closed by one more
 * NUL - four zero bytes at the end, as the Unicode documentation states. The order is
 * case-insensitive by name and does not follow the caller's insertion order, so the same map always
 * gives the same bytes. Names that differ only in case are refused: Windows names are
 * case-insensitive, and two entries would make one of them unreachable.
 * </p>
 */
final class WindowsEnvironmentBlock
{
    /**
     * The largest block this product will build, in UTF-16 characters, the terminator included.
     * <p>
     * This is a defensive cap of this code, not a documented {@code CreateProcessW} limit: the
     * 32,767-character limit in the Windows documentation belongs to {@code CreateProcessA}. The
     * Unicode block has no comparable documented character limit here.
     * </p>
     */
    static final int MAX_BLOCK_CHARS = 32767;

    private WindowsEnvironmentBlock()
    {
    }

    /**
     * Serializes an explicit environment for {@code CreateProcessW}.
     *
     * @param environment the variables; never {@code null}
     * @return the UTF-16LE block, final NUL included
     * @throws IllegalArgumentException when a name or a value cannot be written, two names differ
     *             only in case, or the block would pass this product's cap
     */
    static byte[] toBytes(Map<String, String> environment)
    {
        if (environment == null)
        {
            throw new IllegalArgumentException(
                "No environment was given: null means inheritance, not an explicit block."); //$NON-NLS-1$
        }
        // Windows names are case-insensitive, and the order has to be fixed here rather than taken
        // from the caller's map: the same variables must give the same block every time.
        TreeMap<String, String> ordered = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        long characters = 1L; // one NUL terminates the block
        for (Map.Entry<String, String> entry : environment.entrySet())
        {
            String name = entry.getKey();
            String value = entry.getValue();
            requireName(name);
            if (value == null)
            {
                throw new IllegalArgumentException("An environment variable has a null value; " //$NON-NLS-1$
                    + "an empty string is a value, null is not."); //$NON-NLS-1$
            }
            if (value.indexOf('\0') >= 0)
            {
                throw new IllegalArgumentException("An environment variable value contains a NUL " //$NON-NLS-1$
                    + "character, which would end the string early."); //$NON-NLS-1$
            }
            if (ordered.put(name, value) != null)
            {
                throw new IllegalArgumentException("Two environment variable names differ only in " //$NON-NLS-1$
                    + "case; Windows names are case-insensitive, so one of them would be lost."); //$NON-NLS-1$
            }
            // NAME '=' VALUE NUL, and the block's final NUL is already counted.
            characters += name.length() + 1L + value.length() + 1L;
            if (characters > MAX_BLOCK_CHARS)
            {
                throw new IllegalArgumentException("The environment block would need " + characters //$NON-NLS-1$
                    + " characters; this product caps it at " + MAX_BLOCK_CHARS + "."); //$NON-NLS-1$
            }
        }
        if (ordered.isEmpty())
        {
            // A Unicode block ends with four zero bytes: two for the last string and two more for
            // the block. With no strings, the whole terminator is the block.
            characters++;
        }
        byte[] block = new byte[(int)(characters * 2L)];
        int offset = 0;
        for (Map.Entry<String, String> entry : ordered.entrySet())
        {
            offset = write(block, offset, entry.getKey());
            offset = write(block, offset, "="); //$NON-NLS-1$
            offset = write(block, offset, entry.getValue());
            offset = writeNul(block, offset);
        }
        // The remaining bytes are the terminator and the array is zero-initialized: a non-empty
        // block already ended its last string, an empty block has all four zero bytes ahead of it.
        return block;
    }

    private static void requireName(String name)
    {
        if (name == null || name.isEmpty())
        {
            throw new IllegalArgumentException("An environment variable name is empty."); //$NON-NLS-1$
        }
        if (name.indexOf('=') >= 0)
        {
            throw new IllegalArgumentException("An environment variable name contains '=', which " //$NON-NLS-1$
                + "Windows does not allow in a name."); //$NON-NLS-1$
        }
        if (name.indexOf('\0') >= 0)
        {
            throw new IllegalArgumentException("An environment variable name contains a NUL " //$NON-NLS-1$
                + "character, which would end the name early."); //$NON-NLS-1$
        }
    }

    private static int write(byte[] block, int offset, String text)
    {
        for (int index = 0; index < text.length(); index++)
        {
            char unit = text.charAt(index);
            block[offset++] = (byte)unit;
            block[offset++] = (byte)(unit >>> 8);
        }
        return offset;
    }

    private static int writeNul(byte[] block, int offset)
    {
        block[offset++] = 0;
        block[offset++] = 0;
        return offset;
    }
}
