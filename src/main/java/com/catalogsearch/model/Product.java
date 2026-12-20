package com.catalogsearch.model;

/**
 * Immutable catalog product record.
 */
public record Product(
        String id,
        String name,
        String description,
        String category,
        String brand,
        double price,
        double rating
) {
}
