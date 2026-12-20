package com.catalogsearch.analysis;

import java.util.List;

/**
 * Modular text analysis contract for indexing and query normalization.
 */
public interface TextAnalyzer {
    /**
     * Converts raw input text into normalized, searchable tokens.
     */
    List<String> tokenize(String text);
}
