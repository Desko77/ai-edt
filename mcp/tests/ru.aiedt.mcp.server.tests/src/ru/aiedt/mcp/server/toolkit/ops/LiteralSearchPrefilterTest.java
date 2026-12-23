/**
 * AI-EDT - 1C AI tools for EDT - Tests
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.toolkit.ops;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

public class LiteralSearchPrefilterTest
{
    @Test
    public void rejectsAnAbsentLiteralWithoutChangingTheText()
    {
        assertFalse(mayMatch("a long absent literal", false, "a long present literal"));
        assertTrue(mayMatch("a long absent literal", false, "?!A LONG ABSENT LITERAL?!"));
        assertFalse(mayMatch("a long absent literal", true, "?!A LONG ABSENT LITERAL?!"));
    }

    @Test
    public void oldPatternAgreesAcrossCodePoints()
    {
        String[] literals = { "iZ", "İZ", "ıZ", "ßZ", "ẞZ", "kZ", "KZ", "sZ", "ſZ", "ёZ", "ЁZ", "ΣZ", "ςZ",
            "A\u0000Z", "𐐀Z", "\uD801Z", "\uDC00Z" };
        for (String literal : literals)
        {
            for (boolean sensitive : new boolean[] { false, true })
            {
                Pattern old = oldPattern(literal, sensitive, false);
                Matcher matcher = old.matcher("");
                // Every BMP code unit (including unpaired surrogates), plus every supplementary code point.
                StringBuilder candidate = new StringBuilder(3);
                for (int c = Character.MIN_CODE_POINT; c <= Character.MAX_CODE_POINT; c++)
                {
                    candidate.setLength(0);
                    candidate.appendCodePoint(c).append('Z');
                    if (matcher.reset(candidate).find())
                    {
                        assertTrue("false negative for " + literal + " at " + Integer.toHexString(c),
                            mayMatch(literal, sensitive, candidate.toString()));
                    }
                }
            }
        }
    }

    @Test
    public void randomizedMatchesKeepOriginalOffsetsWithOrWithoutBoundaries()
    {
        Random random = new Random(0x82a57162L);
        String[] symbols = { "a", "A", "i", "İ", "ı", "k", "K", "s", "ſ", "ß", "ẞ", "ё", "Ё", "Е", "𐐀", "𐐨",
            "\uD801", "\uDC00", "_", "\\E", "\r", "\n", "\t", "\u00A0", " ", "Σ", "ς", "\u0301" };
        for (int sample = 0; sample < 2000; sample++)
        {
            String literal = randomText(random, symbols, random.nextInt(20) + 1);
            String insert = sample % 2 == 0 ? literal : randomText(random, symbols, 10);
            String text = randomText(random, symbols, 25) + ' ' + insert + ' ' + randomText(random, symbols, 25);
            for (boolean sensitive : new boolean[] { false, true })
            {
                boolean possible = mayMatch(literal, sensitive, text);
                for (boolean wholeWord : new boolean[] { false, true })
                {
                    Pattern old = oldPattern(literal, sensitive, wholeWord);
                    assertEquals(spans(old.matcher(text)), possible ? spans(old.matcher(text)) : List.of());
                }
            }
        }
    }

    private static String randomText(Random random, String[] symbols, int count)
    {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++)
        {
            text.append(symbols[random.nextInt(symbols.length)]);
        }
        return text.toString();
    }

    private static List<String> spans(Matcher matcher)
    {
        List<String> result = new ArrayList<>();
        while (matcher.find())
        {
            result.add(matcher.start() + ":" + matcher.end());
        }
        return result;
    }

    private static Pattern oldPattern(String literal, boolean sensitive, boolean wholeWord)
    {
        String expression = Pattern.quote(literal);
        int flags = Pattern.UNICODE_CHARACTER_CLASS | Pattern.MULTILINE;
        if (!sensitive)
        {
            flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        }
        return Pattern.compile(wholeWord ? "\\b(?:" + expression + ")\\b" : expression, flags);
    }

    private static boolean mayMatch(String literal, boolean sensitive, String text)
    {
        LiteralSearchPrefilter filter = LiteralSearchPrefilter.compile(literal, sensitive);
        return filter == null || filter.mayMatch(text, () -> { });
    }
}
