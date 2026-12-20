package com.catalogsearch.index;

import com.catalogsearch.analysis.StandardTextAnalyzer;
import com.catalogsearch.analysis.TextAnalyzer;
import com.catalogsearch.model.Product;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/**
 * Thread-safe, in-memory inverted index supporting incremental add, update, and delete
 * without rebuilding the full index on query.
 *
 * <p>Concurrency model: guarded by a {@link ReentrantReadWriteLock} so concurrent searches
 * execute in parallel while mutations acquire an exclusive write lock to keep postings,
 * document metadata, and field-length totals strictly consistent.
 */
public final class InvertedIndex {

    private final TextAnalyzer analyzer;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    // Primary product store by exact product ID.
    private final Map<String, Product> products = new LinkedHashMap<>();

    // Normalized facet keys stored per doc for fast exact case-insensitive filtering.
    private final Map<String, String> docCategories = new HashMap<>();
    private final Map<String, String> docBrands = new HashMap<>();

    // Inverted index: normalized term -> (docId -> Posting).
    private final Map<String, Map<String, Posting>> postings = new HashMap<>();

    // Reverse index for O(terms-in-doc) incremental delete/update: docId -> unique indexed terms.
    private final Map<String, Set<String>> docTerms = new HashMap<>();

    // Token lengths per document per field (indexed by Field.ordinal()).
    private final Map<String, int[]> docFieldLengths = new HashMap<>();

    // Running sums of field token counts across all indexed documents.
    private final long[] totalFieldLengths = new long[Field.COUNT];
    private long totalPostings = 0L;

    public InvertedIndex(TextAnalyzer analyzer) {
        this.analyzer = analyzer;
    }

    public TextAnalyzer analyzer() {
        return analyzer;
    }

    /**
     * Executes a read operation while holding a consistent shared snapshot lock.
     */
    public <T> T read(Supplier<T> operation) {
        lock.readLock().lock();
        try {
            return operation.get();
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Inserts a brand new product. Returns {@code false} if a product with the same ID already exists.
     */
    public boolean add(Product product) {
        lock.writeLock().lock();
        try {
            if (products.containsKey(product.id())) {
                return false;
            }
            indexInternal(product);
            return true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Replaces an existing product and updates its postings incrementally.
     * Returns {@code false} if the product ID does not exist.
     */
    public boolean update(Product product) {
        lock.writeLock().lock();
        try {
            if (!products.containsKey(product.id())) {
                return false;
            }
            removeInternal(product.id());
            indexInternal(product);
            return true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Inserts or updates a product. Returns {@code true} if newly added, {@code false} if updated.
     */
    public boolean upsert(Product product) {
        lock.writeLock().lock();
        try {
            boolean existed = products.containsKey(product.id());
            if (existed) {
                removeInternal(product.id());
            }
            indexInternal(product);
            return !existed;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Removes a product and cleans up all postings (pruning empty term lists).
     * Returns the removed product if present.
     */
    public Optional<Product> remove(String id) {
        lock.writeLock().lock();
        try {
            return Optional.ofNullable(removeInternal(id));
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Atomically replaces the entire index contents with the provided collection.
     */
    public void replaceAll(Collection<Product> newProducts) {
        lock.writeLock().lock();
        try {
            products.clear();
            docCategories.clear();
            docBrands.clear();
            postings.clear();
            docTerms.clear();
            docFieldLengths.clear();
            for (int i = 0; i < Field.COUNT; i++) {
                totalFieldLengths[i] = 0L;
            }
            totalPostings = 0L;
            for (Product product : newProducts) {
                if (products.containsKey(product.id())) {
                    removeInternal(product.id());
                }
                indexInternal(product);
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    public Optional<Product> get(String id) {
        lock.readLock().lock();
        try {
            return Optional.ofNullable(products.get(id));
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Snapshot of all products (caller must hold read lock when using {@link #read(Supplier)},
     * or call this directly for an immutable snapshot copy).
     */
    public List<Product> allProducts() {
        lock.readLock().lock();
        try {
            return new ArrayList<>(products.values());
        } finally {
            lock.readLock().unlock();
        }
    }

    // ---- Read-lock-scoped accessors used by SearchService / Rankers ----

    public int docCount() {
        return products.size();
    }

    public int uniqueTerms() {
        return postings.size();
    }

    public long totalPostings() {
        return totalPostings;
    }

    public long totalIndexedTokens() {
        long sum = 0L;
        for (long len : totalFieldLengths) {
            sum += len;
        }
        return sum;
    }

    public Product getUnsafe(String docId) {
        return products.get(docId);
    }

    public Collection<Product> productsUnsafe() {
        return products.values();
    }

    public String normalizedCategoryUnsafe(String docId) {
        return docCategories.get(docId);
    }

    public String normalizedBrandUnsafe(String docId) {
        return docBrands.get(docId);
    }

    /**
     * Returns sorted unique category display names currently indexed (case-insensitively deduplicated).
     */
    public List<String> categoriesUnsafe() {
        Map<String, String> byNormalized = new TreeMap<>();
        for (Product product : products.values()) {
            String norm = docCategories.get(product.id());
            if (norm != null && !norm.isEmpty()) {
                byNormalized.putIfAbsent(norm, product.category());
            }
        }
        return new ArrayList<>(byNormalized.values());
    }

    public Map<String, Posting> postingsUnsafe(String term) {
        Map<String, Posting> map = postings.get(term);
        return map == null ? Collections.emptyMap() : map;
    }

    public int documentFrequencyUnsafe(String term) {
        Map<String, Posting> map = postings.get(term);
        return map == null ? 0 : map.size();
    }

    public int fieldLengthUnsafe(String docId, Field field) {
        int[] lens = docFieldLengths.get(docId);
        return lens == null ? 0 : lens[field.ordinal()];
    }

    public double averageFieldLengthUnsafe(Field field) {
        int n = products.size();
        if (n == 0) {
            return 0.0;
        }
        return (double) totalFieldLengths[field.ordinal()] / n;
    }

    public Map<Field, Double> averageFieldLengthsUnsafe() {
        Map<Field, Double> avgs = new EnumMap<>(Field.class);
        for (Field field : Field.ALL) {
            avgs.put(field, averageFieldLengthUnsafe(field));
        }
        return avgs;
    }

    // ---- Private mutation helpers (caller holds write lock) ----

    private void indexInternal(Product product) {
        String id = product.id();
        products.put(id, product);
        docCategories.put(id, StandardTextAnalyzer.normalizeFacet(product.category()));
        docBrands.put(id, StandardTextAnalyzer.normalizeFacet(product.brand()));

        int[] fieldLengths = new int[Field.COUNT];
        Map<String, int[]> termFreqsByField = new HashMap<>();

        for (Field field : Field.ALL) {
            List<String> tokens = analyzer.tokenize(field.extract(product));
            int fIdx = field.ordinal();
            fieldLengths[fIdx] = tokens.size();
            totalFieldLengths[fIdx] += tokens.size();

            for (String token : tokens) {
                int[] counts = termFreqsByField.computeIfAbsent(token, k -> new int[Field.COUNT]);
                counts[fIdx]++;
            }
        }

        docFieldLengths.put(id, fieldLengths);
        Set<String> termsForDoc = new HashSet<>(termFreqsByField.size());

        for (Map.Entry<String, int[]> entry : termFreqsByField.entrySet()) {
            String term = entry.getKey();
            int[] freqs = entry.getValue();
            Map<String, Posting> termMap = postings.computeIfAbsent(term, k -> new HashMap<>());
            termMap.put(id, new Posting(id, freqs));
            termsForDoc.add(term);
            totalPostings++;
        }
        docTerms.put(id, termsForDoc);
    }

    private Product removeInternal(String id) {
        Product removed = products.remove(id);
        if (removed == null) {
            return null;
        }
        docCategories.remove(id);
        docBrands.remove(id);

        int[] fieldLengths = docFieldLengths.remove(id);
        if (fieldLengths != null) {
            for (int i = 0; i < Field.COUNT; i++) {
                totalFieldLengths[i] -= fieldLengths[i];
            }
        }

        Set<String> terms = docTerms.remove(id);
        if (terms != null) {
            for (String term : terms) {
                Map<String, Posting> termMap = postings.get(term);
                if (termMap != null && termMap.remove(id) != null) {
                    totalPostings--;
                    if (termMap.isEmpty()) {
                        postings.remove(term);
                    }
                }
            }
        }
        return removed;
    }
}
