package com.catalogsearch.model;

import com.catalogsearch.ranking.ScoreResult;

import java.util.List;

/**
 * A single ranked product hit returned from search.
 */
public record SearchHit(
        Product product,
        double score,
        List<String> matchedTerms,
        ScoreResult scoreBreakdown
) {
}
