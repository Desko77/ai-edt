/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */

package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** A bounded lexical query. Native patterns are candidate generators, never the final match. */
final class MetadataSearchQuery
{
    private static final int SHORT_WORD = 3;
    private static final int MAX_QUERY = 1024;
    private static final int MAX_ALTERNATIVES = 16;
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+"); //$NON-NLS-1$
    private static final Pattern IDENTIFIER_PART = Pattern.compile("\\p{Lu}+(?=\\p{Lu}\\p{Ll})|\\p{Lu}?\\p{Ll}+|" //$NON-NLS-1$
        + "\\p{L}(?:(?!\\p{Lu}\\p{Ll})\\p{L})*|\\p{N}+"); //$NON-NLS-1$
    private static final Pattern RUSSIAN = Pattern.compile("[а-я]+"); //$NON-NLS-1$
    // Longest first. Case/number endings only, not a lexicon or a full morphological analyzer.
    private static final List<String> ENDINGS = List.of("иями", "ями", "ами", "ого", "ому", "ему", "ыми", "ими", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
        "ией", "иях", "иям", "ую", "юю", "ая", "яя", "ое", "ее", "ые", "ие", "ый", "ий", "ой", "ых", "их", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$ //$NON-NLS-10$ //$NON-NLS-11$ //$NON-NLS-12$ //$NON-NLS-13$ //$NON-NLS-14$ //$NON-NLS-15$ //$NON-NLS-16$
        "ом", "ем", "ам", "ям", "ах", "ях", "ов", "ев", "ей", "ия", "ию", "ии", "а", "я", "ы", "и", "у", "ю", "е", "о"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$ //$NON-NLS-10$ //$NON-NLS-11$ //$NON-NLS-12$ //$NON-NLS-13$ //$NON-NLS-14$ //$NON-NLS-15$ //$NON-NLS-16$ //$NON-NLS-17$ //$NON-NLS-18$ //$NON-NLS-19$ //$NON-NLS-20$

    enum Rank { EXACT_NAME, EXACT_SYNONYM, PHRASE, WORDS, FORMS, COMMENT }

    record Match(Rank rank, String field, String synonym) { }

    private record Token(String word, int start, int end) { }

    private record Variant(String phrase, List<Token> tokens, List<String> terms, List<String> stems,
        List<Token> shortWords, boolean literalOnly, String nativePattern) { }

    private final List<Variant> variants;

    private MetadataSearchQuery(List<Variant> variants)
    {
        this.variants = variants;
    }

    static MetadataSearchQuery parse(String query)
    {
        if (query == null || query.length() > MAX_QUERY)
        {
            throw new IllegalArgumentException("query must contain 1 to 1024 characters."); //$NON-NLS-1$
        }
        Set<String> alternatives = new LinkedHashSet<>();
        for (String part : query.split("\\|", -1)) //$NON-NLS-1$
        {
            if (!part.isBlank())
            {
                alternatives.add(part.strip());
            }
        }
        if (alternatives.isEmpty() || alternatives.size() > MAX_ALTERNATIVES)
        {
            throw new IllegalArgumentException("query must contain 1 to 16 non-empty alternatives."); //$NON-NLS-1$
        }
        return new MetadataSearchQuery(alternatives.stream().map(MetadataSearchQuery::variant).toList());
    }

    private static Variant variant(String text)
    {
        List<Token> tokens = tokens(text, false);
        List<String> terms = tokens.stream().map(Token::word).distinct().toList();
        List<String> stems = terms.stream().map(MetadataSearchQuery::stem).toList();
        String phrase = fold(text);
        String seed = stems.stream().max(Comparator.comparingLong(MetadataSearchQuery::fixedLetters)).orElse(""); //$NON-NLS-1$
        // The entire stem is a substring of the original term. EDT uses substring search, so
        // the native probe cannot discard an old literal hit, even one starting mid-word.
        String pattern = fixedLetters(seed) > 0 ? seed.replace('е', '?') : weakPattern(phrase, terms);
        List<Token> shortWords = tokens.stream().filter(t -> t.word().length() <= SHORT_WORD).toList();
        boolean literalOnly = terms.isEmpty() || text.indexOf('*') >= 0 || text.indexOf('?') >= 0 || text.indexOf('\\') >= 0;
        return new Variant(phrase, tokens, terms, stems, shortWords, literalOnly, pattern);
    }

    private static long fixedLetters(String seed)
    {
        return seed.codePoints().filter(c -> c != 'е' && Character.isLetterOrDigit(c)).count();
    }

    private static String weakPattern(String phrase, List<String> terms)
    {
        // With only е/ё there is no selective native letter. One '?' is also a necessary
        // condition for punctuation-only input whose characters are EDT operators. The final
        // check still requires the user's literal text; no user character becomes an operator.
        if (!terms.isEmpty() || phrase.chars().allMatch(c -> c == '*' || c == '?' || c == '\\'
            || Character.isWhitespace(c)))
        {
            return "?"; //$NON-NLS-1$
        }
        return phrase.replace('*', '?').replace('\\', '?');
    }

    List<String> nativePatterns()
    {
        return variants.stream().map(Variant::nativePattern).distinct().toList();
    }

    static String stem(String folded)
    {
        if (folded.length() < 5 || !RUSSIAN.matcher(folded).matches())
        {
            return folded;
        }
        for (String ending : ENDINGS)
        {
            if (folded.endsWith(ending) && folded.length() - ending.length() >= 4)
            {
                return folded.substring(0, folded.length() - ending.length());
            }
        }
        return folded;
    }

    static String fold(String text)
    {
        StringBuilder folded = new StringBuilder(text.length());
        text.codePoints().forEach(cp -> folded.appendCodePoint(cp == 'ё' || cp == 'Ё' ? 'е' : Character.toLowerCase(cp)));
        return folded.toString();
    }

    private static List<Token> tokens(String text, boolean identifier)
    {
        List<Token> words = new ArrayList<>();
        var matcher = (identifier ? IDENTIFIER_PART : WORD).matcher(text);
        while (matcher.find())
        {
            words.add(new Token(fold(matcher.group()), matcher.start(), matcher.end()));
        }
        return words;
    }

    private static boolean phraseIn(Variant variant, String original, boolean identifier)
    {
        String text = fold(original);
        int offset = text.indexOf(variant.phrase());
        if (offset < 0 || variant.shortWords().isEmpty())
        {
            return offset >= 0;
        }
        List<Token> target = tokens(original, identifier);
        while (offset >= 0)
        {
            int start = offset;
            if (variant.shortWords().stream().allMatch(shortWord -> target.stream().anyMatch(word ->
                start + shortWord.start() == word.start() && start + shortWord.end() == word.end())))
            {
                return true;
            }
            offset = text.indexOf(variant.phrase(), offset + 1);
        }
        return false;
    }

    Match match(String name, List<String> synonyms, String comment)
    {
        Match best = null;
        for (Variant variant : variants)
        {
            Match hit = matchVariant(variant, name, synonyms, comment);
            if (hit != null && (best == null || hit.rank().compareTo(best.rank()) < 0))
            {
                best = hit;
                if (best.rank() == Rank.EXACT_NAME)
                {
                    break;
                }
            }
        }
        return best;
    }

    private static Match matchVariant(Variant variant, String name, List<String> synonyms, String comment)
    {
        String preferred = synonyms.isEmpty() ? null : synonyms.get(0);
        if (fold(name).equals(variant.phrase()))
        {
            return new Match(Rank.EXACT_NAME, "name", preferred); //$NON-NLS-1$
        }
        for (String synonym : synonyms)
        {
            if (fold(synonym).equals(variant.phrase()))
            {
                return new Match(Rank.EXACT_SYNONYM, "synonym", synonym); //$NON-NLS-1$
            }
        }
        if (phraseIn(variant, name, true))
        {
            return new Match(Rank.PHRASE, "name", preferred); //$NON-NLS-1$
        }
        for (String synonym : synonyms)
        {
            if (phraseIn(variant, synonym, false))
            {
                return new Match(Rank.PHRASE, "synonym", synonym); //$NON-NLS-1$
            }
        }
        if (!variant.literalOnly())
        {
            List<String> nameTerms = tokens(name, true).stream().map(Token::word).toList();
            List<List<String>> translated = synonyms.stream()
                .map(s -> tokens(s, false).stream().map(Token::word).toList()).toList();
            for (Rank rank : List.of(Rank.WORDS, Rank.FORMS))
            {
                if (covers(variant, nameTerms, List.of(), rank))
                {
                    return new Match(rank, "name", preferred); //$NON-NLS-1$
                }
                for (int i = 0; i < translated.size(); i++)
                {
                    List<String> synonym = translated.get(i);
                    if (covers(variant, synonym, List.of(), rank))
                    {
                        return new Match(rank, "synonym", synonyms.get(i)); //$NON-NLS-1$
                    }
                    if (covers(variant, nameTerms, synonym, rank))
                    {
                        return new Match(rank, "name+synonym", synonyms.get(i)); //$NON-NLS-1$
                    }
                }
            }
        }
        if (comment != null && (phraseIn(variant, comment, false)
            || (!variant.literalOnly() && covers(variant, tokens(comment, false).stream().map(Token::word).toList(),
                List.of(), Rank.FORMS))))
        {
            return new Match(Rank.COMMENT, "comment", preferred); //$NON-NLS-1$
        }
        return null;
    }

    private static boolean covers(Variant variant, List<String> first, List<String> second, Rank rank)
    {
        for (int i = 0; i < variant.terms().size(); i++)
        {
            String term = variant.terms().get(i);
            if (first.contains(term) || second.contains(term))
            {
                continue;
            }
            String stem = variant.stems().get(i);
            if (rank != Rank.FORMS || term.length() <= SHORT_WORD || !RUSSIAN.matcher(term).matches()
                || !(hasStem(first, stem) || hasStem(second, stem)))
            {
                return false;
            }
        }
        return true;
    }

    private static boolean hasStem(List<String> terms, String stem)
    {
        return terms.stream().anyMatch(word -> word.length() > SHORT_WORD && stem(word).equals(stem));
    }
}
