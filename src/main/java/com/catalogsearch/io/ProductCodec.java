package com.catalogsearch.io;

import com.catalogsearch.index.Field;
import com.catalogsearch.model.ImportReport;
import com.catalogsearch.model.IndexStats;
import com.catalogsearch.model.Product;
import com.catalogsearch.model.SearchHit;
import com.catalogsearch.model.SearchResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Converts domain models to and from JSON-compatible structures.
 */
public final class ProductCodec {

    private static final Set<String> ALLOWED_PRODUCT_FIELDS = Set.of(
            "id", "name", "description", "category", "brand", "price", "rating"
    );

    private ProductCodec() {
    }

    /**
     * Result of parsing a product array, keeping valid-shaped objects separate from malformed entries.
     */
    public record ParsedBatch(List<Product> products, List<String> errors) {
    }

    @SuppressWarnings("unchecked")
    public static Product productFromObject(Object obj, String idOverride) {
        if (!(obj instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException("Expected a JSON object for product");
        }
        Map<String, Object> map = (Map<String, Object>) rawMap;
        for (String key : map.keySet()) {
            if (!ALLOWED_PRODUCT_FIELDS.contains(key)) {
                throw new IllegalArgumentException(
                        "Unknown product field '" + key + "'. Allowed fields: id, name, description, category, brand, price, rating");
            }
        }

        String id = requireStringOrNull(map, "id");
        if (idOverride != null) {
            if (id != null && !id.isBlank() && !id.trim().equals(idOverride.trim())) {
                throw new IllegalArgumentException(
                        "Product id in body ('" + id + "') does not match URL path id ('" + idOverride + "')");
            }
            id = idOverride;
        }
        String name = requireString(map, "name");
        String description = optionalString(map, "description");
        String category = requireString(map, "category");
        String brand = requireString(map, "brand");
        double price = requireDouble(map, "price");
        double rating = requireDouble(map, "rating");
        return new Product(id, name, description, category, brand, price, rating);
    }

    public static ParsedBatch parseProductList(Object root) {
        List<?> list;
        if (root instanceof List<?> rawList) {
            list = rawList;
        } else if (root instanceof Map<?, ?> map && map.get("products") instanceof List<?> nested) {
            list = nested;
        } else {
            throw new IllegalArgumentException("Expected a JSON array of products or an object with a 'products' array");
        }

        List<Product> products = new ArrayList<>(list.size());
        List<String> errors = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            try {
                products.add(productFromObject(list.get(i), null));
            } catch (IllegalArgumentException e) {
                errors.add("Entry " + (i + 1) + ": " + e.getMessage());
            }
        }
        return new ParsedBatch(products, errors);
    }

    public static Map<String, Object> toMap(Product p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.id());
        m.put("name", p.name());
        m.put("description", p.description());
        m.put("category", p.category());
        m.put("brand", p.brand());
        m.put("price", p.price());
        m.put("rating", p.rating());
        return m;
    }

    public static Map<String, Object> toMap(SearchHit hit) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", hit.product().id());
        m.put("score", hit.score());
        m.put("matchedTerms", hit.matchedTerms());
        m.put("product", toMap(hit.product()));
        if (hit.scoreBreakdown() != null) {
            Map<String, Object> breakdown = new LinkedHashMap<>();
            breakdown.put("termScores", hit.scoreBreakdown().termScores());
            breakdown.put("fieldContributions", hit.scoreBreakdown().fieldContributions());
            m.put("scoreBreakdown", breakdown);
        }
        return m;
    }

    public static Map<String, Object> toMap(SearchResult res) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("query", res.query());
        m.put("analyzedTerms", res.analyzedTerms());
        m.put("totalHits", res.totalHits());
        m.put("page", res.page());
        m.put("pageSize", res.pageSize());
        m.put("totalPages", res.totalPages());
        m.put("sort", res.sortBy().apiName());
        m.put("order", res.sortOrder().apiName());
        m.put("rankingAlgorithm", res.rankingAlgorithm());
        m.put("currency", "INR");
        m.put("tookMs", res.tookMs());
        m.put("appliedFilters", res.appliedFilters());
        if (res.message() != null) {
            m.put("message", res.message());
        }
        List<Map<String, Object>> hitMaps = new ArrayList<>(res.hits().size());
        for (SearchHit hit : res.hits()) {
            hitMaps.add(toMap(hit));
        }
        m.put("results", hitMaps);
        return m;
    }

    public static Map<String, Object> toMap(IndexStats stats) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("productCount", stats.productCount());
        m.put("uniqueTerms", stats.uniqueTerms());
        m.put("totalPostings", stats.totalPostings());
        m.put("totalIndexedTokens", stats.totalIndexedTokens());

        Map<String, Object> avgLens = new LinkedHashMap<>();
        for (Map.Entry<Field, Double> e : stats.averageFieldLengths().entrySet()) {
            avgLens.put(e.getKey().jsonName(), Math.round(e.getValue() * 1000.0) / 1000.0);
        }
        m.put("averageFieldLengths", avgLens);

        Map<String, Object> weights = new LinkedHashMap<>();
        for (Map.Entry<Field, Double> e : stats.fieldWeights().entrySet()) {
            weights.put(e.getKey().jsonName(), e.getValue());
        }
        m.put("fieldWeights", weights);

        m.put("rankingAlgorithm", stats.rankingAlgorithm());
        m.put("currency", "INR");
        m.put("rankingParameters", stats.rankingParameters());
        m.put("categories", stats.categories());
        m.put("totalSearches", stats.totalSearches());
        m.put("totalMutations", stats.totalMutations());
        m.put("uptimeMs", stats.uptimeMs());

        Map<String, Object> mem = new LinkedHashMap<>();
        mem.put("usedHeapBytes", stats.usedHeapBytes());
        mem.put("maxHeapBytes", stats.maxHeapBytes());
        mem.put("usedHeapMb", Math.round((stats.usedHeapBytes() / (1024.0 * 1024.0)) * 100.0) / 100.0);
        mem.put("maxHeapMb", Math.round((stats.maxHeapBytes() / (1024.0 * 1024.0)) * 100.0) / 100.0);
        mem.put("method", "JVM Runtime totalMemory() - freeMemory()");
        m.put("memory", mem);

        if (stats.wal() != null) {
            Map<String, Object> walMap = new LinkedHashMap<>();
            walMap.put("enabled", stats.wal().enabled());
            if (stats.wal().path() != null) {
                walMap.put("path", stats.wal().path());
            }
            walMap.put("entryCount", stats.wal().entryCount());
            walMap.put("sizeBytes", stats.wal().sizeBytes());
            walMap.put("syncOnWrite", stats.wal().syncOnWrite());
            m.put("wal", walMap);
        }
        return m;
    }

    public static Map<String, Object> toMap(ImportReport report) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sourceFormat", report.sourceFormat());
        m.put("mode", report.mode());
        m.put("receivedCount", report.receivedCount());
        m.put("addedCount", report.addedCount());
        m.put("updatedCount", report.updatedCount());
        m.put("skippedCount", report.skippedCount());
        m.put("failedCount", report.failedCount());
        m.put("totalProductsAfter", report.totalProductsAfter());
        m.put("durationMs", report.durationMs());
        m.put("errors", report.errors());
        return m;
    }

    public static Map<String, Object> errorBody(String code, String message, Map<String, Object> details) {
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("code", code);
        inner.put("message", message);
        if (details != null && !details.isEmpty()) {
            inner.put("details", details);
        }
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("error", inner);
        return wrapper;
    }

    private static String requireString(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            throw new IllegalArgumentException("Missing required field '" + key + "'");
        }
        Object val = map.get(key);
        if (!(val instanceof String s)) {
            throw new IllegalArgumentException("Field '" + key + "' must be a string");
        }
        return s;
    }

    private static String requireStringOrNull(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        Object val = map.get(key);
        if (!(val instanceof String s)) {
            throw new IllegalArgumentException("Field '" + key + "' must be a string");
        }
        return s;
    }

    private static String optionalString(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return "";
        }
        Object val = map.get(key);
        if (!(val instanceof String s)) {
            throw new IllegalArgumentException("Field '" + key + "' must be a string");
        }
        return s;
    }

    private static double requireDouble(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            throw new IllegalArgumentException("Missing required field '" + key + "'");
        }
        Object val = map.get(key);
        if (!(val instanceof Number n)) {
            throw new IllegalArgumentException("Field '" + key + "' must be a number");
        }
        return n.doubleValue();
    }
}
