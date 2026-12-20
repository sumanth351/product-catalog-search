package com.catalogsearch.service;

import java.util.Locale;

/**
 * Supported result sort fields.
 */
public enum SortBy {
    RELEVANCE("relevance", SortOrder.DESC),
    PRICE("price", SortOrder.ASC),
    RATING("rating", SortOrder.DESC);

    private final String apiName;
    private final SortOrder defaultOrder;

    SortBy(String apiName, SortOrder defaultOrder) {
        this.apiName = apiName;
        this.defaultOrder = defaultOrder;
    }

    public String apiName() {
        return apiName;
    }

    public SortOrder defaultOrder() {
        return defaultOrder;
    }

    public static SortBy parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return RELEVANCE;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "relevance", "score" -> RELEVANCE;
            case "price" -> PRICE;
            case "rating" -> RATING;
            default -> throw new IllegalArgumentException(
                    "Invalid sort value '" + raw + "'. Allowed values: relevance, price, rating");
        };
    }
}
