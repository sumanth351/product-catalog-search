package com.catalogsearch.analysis;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic lexical analyzer:
 * <ol>
 *   <li>Unicode NFKD normalization + combining diacritic stripping.</li>
 *   <li>Locale-independent lowercase folding ({@link Locale#ROOT}).</li>
 *   <li>Splitting on any non-ASCII-alphanumeric character (keeps words and model numbers like "4k", "xm5").</li>
 *   <li>Removing common English stop words.</li>
 * </ol>
 */
public final class StandardTextAnalyzer implements TextAnalyzer {

    public static final Set<String> DEFAULT_STOP_WORDS = Set.of(
            "a", "an", "and", "are", "as", "at", "be", "but", "by",
            "can", "do", "for", "from", "has", "have", "if", "in", "into",
            "is", "it", "its", "just", "may", "more", "most", "no", "not",
            "of", "on", "or", "our", "out", "over", "per", "so", "some",
            "such", "than", "that", "the", "their", "them", "then", "there",
            "these", "they", "this", "to", "too", "up", "use", "very", "was",
            "we", "were", "what", "when", "which", "who", "will", "with", "you", "your"
    );

    private final Set<String> stopWords;
    private final int minTokenLength;

    public StandardTextAnalyzer() {
        this(DEFAULT_STOP_WORDS, 1);
    }

    public StandardTextAnalyzer(Set<String> stopWords, int minTokenLength) {
        this.stopWords = Set.copyOf(stopWords);
        this.minTokenLength = Math.max(1, minTokenLength);
    }

    @Override
    public List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String normalized = stripDiacritics(text).toLowerCase(Locale.ROOT);
        List<String> tokens = new ArrayList<>();
        int len = normalized.length();
        int i = 0;
        while (i < len) {
            while (i < len && !isTokenChar(normalized.charAt(i))) {
                i++;
            }
            int start = i;
            while (i < len && isTokenChar(normalized.charAt(i))) {
                i++;
            }
            if (i > start) {
                String token = normalized.substring(start, i);
                if (token.length() >= minTokenLength && !stopWords.contains(token)) {
                    tokens.add(token);
                }
            }
        }
        return tokens;
    }

    /**
     * Convenience helper returning term frequencies while preserving first-seen order.
     */
    public Map<String, Integer> termFrequencies(String text) {
        List<String> tokens = tokenize(text);
        if (tokens.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String token : tokens) {
            counts.merge(token, 1, Integer::sum);
        }
        return counts;
    }

    /**
     * Normalizes a filter key (category/brand) for exact case-insensitive comparison
     * without stripping stop words or splitting internal punctuation.
     */
    public static String normalizeFacet(String value) {
        if (value == null) {
            return "";
        }
        return stripDiacritics(value).trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    public Set<String> getStopWords() {
        return stopWords;
    }

    private static boolean isTokenChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
    }

    private static String stripDiacritics(String input) {
        String decomposed = Normalizer.normalize(input, Normalizer.Form.NFKD);
        StringBuilder sb = new StringBuilder(decomposed.length());
        for (int i = 0; i < decomposed.length(); i++) {
            char c = decomposed.charAt(i);
            int type = Character.getType(c);
            if (type != Character.NON_SPACING_MARK
                    && type != Character.COMBINING_SPACING_MARK
                    && type != Character.ENCLOSING_MARK) {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
