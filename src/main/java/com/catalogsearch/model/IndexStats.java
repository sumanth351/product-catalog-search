package com.catalogsearch.model;

import com.catalogsearch.index.Field;
import com.catalogsearch.storage.WriteAheadLog;

import java.util.List;
import java.util.Map;

/**
 * Snapshot of service and inverted index statistics.
 */
public record IndexStats(
        int productCount,
        int uniqueTerms,
        long totalPostings,
        long totalIndexedTokens,
        Map<Field, Double> averageFieldLengths,
        Map<Field, Double> fieldWeights,
        String rankingAlgorithm,
        Map<String, Object> rankingParameters,
        List<String> categories,
        long totalSearches,
        long totalMutations,
        long uptimeMs,
        long usedHeapBytes,
        long maxHeapBytes,
        WriteAheadLog.WalStatus wal
) {
}
