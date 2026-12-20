package com.catalogsearch.model;

import com.catalogsearch.service.SortBy;
import com.catalogsearch.service.SortOrder;

import java.util.List;
import java.util.Map;

/**
 * Structured paginated search response.
 */
public record SearchResult(
        String query,
        List<String> analyzedTerms,
        long totalHits,
        int page,
        int pageSize,
        int totalPages,
        SortBy sortBy,
        SortOrder sortOrder,
        double tookMs,
        String rankingAlgorithm,
        Map<String, Object> appliedFilters,
        String message,
        List<SearchHit> hits
) {
}
