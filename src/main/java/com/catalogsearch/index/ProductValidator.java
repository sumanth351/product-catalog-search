package com.catalogsearch.index;

import com.catalogsearch.model.Product;

import java.util.ArrayList;
import java.util.List;

/**
 * Strict validation rules for incoming catalog products.
 */
public final class ProductValidator {
    public static final int MAX_ID_LENGTH = 100;
    public static final int MAX_NAME_LENGTH = 300;
    public static final int MAX_DESCRIPTION_LENGTH = 5000;
    public static final int MAX_FACET_LENGTH = 120;
    public static final double MAX_PRICE = 1_000_000_000.0;

    private ProductValidator() {
    }

    public static Product validateAndNormalize(Product raw) {
        List<String> errors = new ArrayList<>();
        if (raw == null) {
            throw new IllegalArgumentException("Product payload must not be null");
        }

        String id = clean(raw.id());
        if (id.isEmpty()) {
            errors.add("id must not be blank");
        } else if (id.length() > MAX_ID_LENGTH) {
            errors.add("id exceeds max length of " + MAX_ID_LENGTH);
        }

        String name = clean(raw.name());
        if (name.isEmpty()) {
            errors.add("name must not be blank");
        } else if (name.length() > MAX_NAME_LENGTH) {
            errors.add("name exceeds max length of " + MAX_NAME_LENGTH);
        }

        String description = raw.description() == null ? "" : raw.description().trim();
        if (description.length() > MAX_DESCRIPTION_LENGTH) {
            errors.add("description exceeds max length of " + MAX_DESCRIPTION_LENGTH);
        }

        String category = clean(raw.category());
        if (category.isEmpty()) {
            errors.add("category must not be blank");
        } else if (category.length() > MAX_FACET_LENGTH) {
            errors.add("category exceeds max length of " + MAX_FACET_LENGTH);
        }

        String brand = clean(raw.brand());
        if (brand.isEmpty()) {
            errors.add("brand must not be blank");
        } else if (brand.length() > MAX_FACET_LENGTH) {
            errors.add("brand exceeds max length of " + MAX_FACET_LENGTH);
        }

        double price = raw.price();
        if (!Double.isFinite(price) || price < 0.0) {
            errors.add("price must be a finite number >= 0");
        } else if (price > MAX_PRICE) {
            errors.add("price exceeds maximum allowed value");
        }

        double rating = raw.rating();
        if (!Double.isFinite(rating) || rating < 0.0 || rating > 5.0) {
            errors.add("rating must be a finite number between 0.0 and 5.0");
        }

        if (!errors.isEmpty()) {
            throw new IllegalArgumentException("Invalid product: " + String.join("; ", errors));
        }

        return new Product(id, name, description, category, brand, price, rating);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
