package com.catalogsearch.ranking;

import com.catalogsearch.index.Field;
import com.catalogsearch.index.InvertedIndex;
import com.catalogsearch.index.Posting;

import java.util.List;
import java.util.Map;

/**
 * Modular ranking strategy interface.
 * Alternative lexical rankers, semantic/vector rerankers, or personalization layers
 * can implement this interface without changing the HTTP layer or inverted index.
 */
public interface Ranker {

    /**
     * Human-readable name reported in stats and search metadata.
     */
    String name();

    /**
     * Configuration parameters reported in stats.
     */
    Map<String, Object> parameters();

    /**
     * Field weights used by this ranker.
     */
    Map<Field, Double> fieldWeights();

    /**
     * Computes relevance score for a candidate document matching one or more query terms.
     * Caller must hold the index read lock.
     *
     * @param docId            document identifier
     * @param uniqueQueryTerms deduplicated normalized query terms
     * @param termPostings     aligned list where {@code termPostings.get(i)} is the posting for
     *                         {@code uniqueQueryTerms.get(i)} (or {@code null} if term not present in doc)
     * @param index            read-locked inverted index snapshot
     * @param includeBreakdown whether to allocate detailed per-term / per-field maps
     */
    ScoreResult score(
            String docId,
            List<String> uniqueQueryTerms,
            List<Posting> termPostings,
            InvertedIndex index,
            boolean includeBreakdown
    );
}
