/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.toolkit.ops;

import java.util.Arrays;

/** A negative-only filter for an exact, quoted BMP literal. The regex still decides every hit. */
final class LiteralSearchPrefilter
{
    private static final int CLOCK_STRIDE = 1 << 12;

    private final char[] needle;

    private final int[] shifts = new int[256];

    private final boolean caseSensitive;

    private LiteralSearchPrefilter(char[] needle, boolean caseSensitive)
    {
        this.needle = needle;
        this.caseSensitive = caseSensitive;
        Arrays.fill(shifts, needle.length);
        for (int i = 0; i < needle.length - 1; i++)
        {
            // Low-byte collisions only reduce the shift: the rightmost candidate wins.
            shifts[needle[i] & 0xFF] = needle.length - 1 - i;
        }
    }

    /** Returns null for queries whose matching is left entirely to Pattern. */
    static LiteralSearchPrefilter compile(String literal, boolean caseSensitive)
    {
        if (literal.length() < 2)
        {
            return null;
        }
        char[] needle = literal.toCharArray();
        for (int i = 0; i < needle.length; i++)
        {
            char ch = needle[i];
            // Leave pairs and isolated surrogates to the regex's code-point matching.
            if (Character.isSurrogate(ch))
            {
                return null;
            }
            int folded = caseSensitive ? ch : fold(ch);
            if (!Character.isBmpCodePoint(folded) || !caseSensitive && fold(folded) != folded)
            {
                return null;
            }
            needle[i] = (char)folded;
        }
        return new LiteralSearchPrefilter(needle, caseSensitive);
    }

    /**
     * The Java 17 and 25 Pattern Unicode literal slice accepts a raw code unit equal to its compiled fold,
     * or one whose upper-then-lower simple fold equals it. Our needle's folds are fixed points,
     * so either case necessarily appears in the folded view inspected here. Case-sensitive slices
     * need exact code units. A word boundary can only rule out candidates; the matcher still checks
     * it on the original text. Neither text nor offsets are rewritten.
     */
    boolean mayMatch(String text, Runnable checkBudget)
    {
        int last = needle.length - 1;
        int limit = text.length() - 1;
        int untilCheck = 0;
        for (int end = last; end <= limit; )
        {
            if (--untilCheck <= 0)
            {
                checkBudget.run();
                untilCheck = CLOCK_STRIDE;
            }
            int tail = key(text.charAt(end));
            if (tail == needle[last])
            {
                int i = last - 1;
                while (i >= 0 && key(text.charAt(end - last + i)) == needle[i])
                {
                    if (--untilCheck <= 0)
                    {
                        checkBudget.run();
                        untilCheck = CLOCK_STRIDE;
                    }
                    i--;
                }
                if (i < 0)
                {
                    return true;
                }
            }
            int shift = shifts[tail & 0xFF];
            if (shift > limit - end)
            {
                break;
            }
            end += shift;
        }
        return false;
    }

    private int key(char ch)
    {
        return caseSensitive ? ch : fold(ch);
    }

    private static int fold(int ch)
    {
        // Same simple Unicode mapping as Pattern, with the ASCII part inlined.
        if (ch < 128)
        {
            return ch >= 'A' && ch <= 'Z' ? ch + ('a' - 'A') : ch;
        }
        return Character.toLowerCase(Character.toUpperCase(ch));
    }
}
