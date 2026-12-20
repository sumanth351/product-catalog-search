package com.catalogsearch.model;

import com.catalogsearch.service.SortBy;
import com.catalogsearch.service.SortOrder;

/**
 * Validated search request parameters.
 */
public record SearchQuery(
        String query,
        String category,
        String brand,
        Double minPrice,
        Double maxPrice,
        SortBy sortBy,
        SortOrder sortOrder,
        int page,
        int pageSize,
        boolean explain
) {
}
