package com.catalogsearch.ranking;

import java.util.Map;

/**
 * Detailed breakdown of a document's relevance score for transparency and debugging.
 */
public record ScoreResult(
        double totalScore,
        Map<String, Double> termScores,
        Map<String, Double> fieldContributions
) {
}
