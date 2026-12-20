package com.catalogsearch.service;

import java.util.Locale;

/**
 * Sort direction.
 */
public enum SortOrder {
    ASC("asc"),
    DESC("desc");

    private final String apiName;

    SortOrder(String apiName) {
        this.apiName = apiName;
    }

    public String apiName() {
        return apiName;
    }

    public static SortOrder parse(String raw, SortOrder fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "asc", "ascending" -> ASC;
            case "desc", "descending" -> DESC;
            default -> throw new IllegalArgumentException(
                    "Invalid order value '" + raw + "'. Allowed values: asc, desc");
        };
    }
}
