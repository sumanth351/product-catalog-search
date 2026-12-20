package com.catalogsearch.index;

import com.catalogsearch.model.Product;

/**
 * Searchable text fields indexed by the inverted index and their default ranking weights.
 */
public enum Field {
    NAME("name", 3.0),
    BRAND("brand", 2.0),
    CATEGORY("category", 1.5),
    DESCRIPTION("description", 1.0);

    public static final Field[] ALL = values();
    public static final int COUNT = ALL.length;

    private final String jsonName;
    private final double defaultWeight;

    Field(String jsonName, double defaultWeight) {
        this.jsonName = jsonName;
        this.defaultWeight = defaultWeight;
    }

    public String jsonName() {
        return jsonName;
    }

    public double defaultWeight() {
        return defaultWeight;
    }

    public String extract(Product product) {
        return switch (this) {
            case NAME -> product.name();
            case BRAND -> product.brand();
            case CATEGORY -> product.category();
            case DESCRIPTION -> product.description();
        };
    }
}
