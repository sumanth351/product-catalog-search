package com.catalogsearch.service;

import com.catalogsearch.analysis.StandardTextAnalyzer;
import com.catalogsearch.index.InvertedIndex;
import com.catalogsearch.index.Posting;
import com.catalogsearch.index.ProductValidator;
import com.catalogsearch.model.ImportReport;
import com.catalogsearch.model.IndexStats;
import com.catalogsearch.model.Product;
import com.catalogsearch.model.SearchHit;
import com.catalogsearch.model.SearchQuery;
import com.catalogsearch.model.SearchResult;
import com.catalogsearch.ranking.Bm25FieldRanker;
import com.catalogsearch.ranking.Ranker;
import com.catalogsearch.ranking.ScoreResult;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;

/**
 * Core search service decoupling index management, query execution, filtering,
 * ranking, sorting, pagination, and dataset import from the HTTP transport layer.
 */
public final class CatalogSearchService {

    public static final int DEFAULT_PAGE = 1;
    public static final int DEFAULT_PAGE_SIZE = 10;
    public static final int MAX_PAGE_SIZE = 100;
    private static final double SCORE_TIE_EPSILON = 1e-9;

    private final InvertedIndex index;
    private final Ranker ranker;
    private final long startedAtMs;
    private final LongAdder totalSearches = new LongAdder();
    private final LongAdder totalMutations = new LongAdder();

    public CatalogSearchService() {
        this(new InvertedIndex(new StandardTextAnalyzer()), new Bm25FieldRanker());
    }

    public CatalogSearchService(InvertedIndex index, Ranker ranker) {
        this.index = index;
        this.ranker = ranker;
        this.startedAtMs = System.currentTimeMillis();
    }

    public InvertedIndex index() {
        return index;
    }

    public Ranker ranker() {
        return ranker;
    }

    // ---- CRUD operations ----

    /**
     * Adds a validated product. Returns {@code false} if a product with the same ID already exists.
     */
    public boolean addProduct(Product raw) {
        Product product = ProductValidator.validateAndNormalize(raw);
        boolean added = index.add(product);
        if (added) {
            totalMutations.increment();
        }
        return added;
    }

    /**
     * Updates an existing validated product. Returns {@code false} if the product ID does not exist.
     */
    public boolean updateProduct(Product raw) {
        Product product = ProductValidator.validateAndNormalize(raw);
        boolean updated = index.update(product);
        if (updated) {
            totalMutations.increment();
        }
        return updated;
    }

    public Optional<Product> getProduct(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return index.get(id.trim());
    }

    public Optional<Product> deleteProduct(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        Optional<Product> removed = index.remove(id.trim());
        if (removed.isPresent()) {
            totalMutations.increment();
        }
        return removed;
    }

    /**
     * Imports a list of parsed products with duplicate and validation tracking.
     *
     * @param sourceFormat "json" or "csv"
     * @param mode         "replace" (default; atomically swaps catalog) or "merge" (upserts by ID)
     * @param rawProducts  products parsed from the source payload
     * @param parseErrors  errors encountered during row/object parsing before validation
     */
    public ImportReport importProducts(
            String sourceFormat,
            String mode,
            List<Product> rawProducts,
            List<String> parseErrors
    ) {
        long startNanos = System.nanoTime();
        String normalizedMode = (mode == null || mode.isBlank()) ? "replace" : mode.trim().toLowerCase();
        if (!normalizedMode.equals("replace") && !normalizedMode.equals("merge")) {
            throw new IllegalArgumentException(
                    "Invalid import mode '" + mode + "'. Allowed values: replace, merge");
        }

        List<String> errors = new ArrayList<>();
        if (parseErrors != null) {
            errors.addAll(parseErrors);
        }

        int received = rawProducts.size() + (parseErrors == null ? 0 : parseErrors.size());
        int failed = parseErrors == null ? 0 : parseErrors.size();
        int added = 0;
        int updated = 0;
        int skipped = 0;

        if (normalizedMode.equals("replace")) {
            Map<String, Product> uniqueValid = new LinkedHashMap<>();
            for (int i = 0; i < rawProducts.size(); i++) {
                try {
                    Product valid = ProductValidator.validateAndNormalize(rawProducts.get(i));
                    if (uniqueValid.containsKey(valid.id())) {
                        skipped++;
                        errors.add("Duplicate product id '" + valid.id() + "' at entry " + (i + 1) + " (skipped; kept first occurrence)");
                    } else {
                        uniqueValid.put(valid.id(), valid);
                        added++;
                    }
                } catch (IllegalArgumentException e) {
                    failed++;
                    errors.add("Entry " + (i + 1) + ": " + e.getMessage());
                }
            }
            index.replaceAll(uniqueValid.values());
            totalMutations.increment();
        } else {
            for (int i = 0; i < rawProducts.size(); i++) {
                try {
                    Product valid = ProductValidator.validateAndNormalize(rawProducts.get(i));
                    boolean isNew = index.upsert(valid);
                    if (isNew) {
                        added++;
                    } else {
                        updated++;
                    }
                    totalMutations.increment();
                } catch (IllegalArgumentException e) {
                    failed++;
                    errors.add("Entry " + (i + 1) + ": " + e.getMessage());
                }
            }
        }

        int totalAfter = index.read(index::docCount);
        double durationMs = round3((System.nanoTime() - startNanos) / 1_000_000.0);
        return new ImportReport(
                sourceFormat,
                normalizedMode,
                received,
                added,
                updated,
                skipped,
                failed,
                totalAfter,
                durationMs,
                errors
        );
    }

    // ---- Search execution ----

    public SearchResult search(SearchQuery rawQuery) {
        long startNanos = System.nanoTime();
        SearchQuery q = validateQuery(rawQuery);
        totalSearches.increment();

        String rawText = q.query() == null ? "" : q.query();
        boolean hasTextQuery = !rawText.isBlank();
        List<String> analyzedTokens = hasTextQuery ? index.analyzer().tokenize(rawText) : List.of();
        List<String> uniqueTerms = deduplicatePreserveOrder(analyzedTokens);

        Map<String, Object> appliedFilters = new LinkedHashMap<>();
        String normCategory = null;
        if (q.category() != null && !q.category().isBlank()) {
            normCategory = StandardTextAnalyzer.normalizeFacet(q.category());
            appliedFilters.put("category", q.category().trim());
        }
        String normBrand = null;
        if (q.brand() != null && !q.brand().isBlank()) {
            normBrand = StandardTextAnalyzer.normalizeFacet(q.brand());
            appliedFilters.put("brand", q.brand().trim());
        }
        if (q.minPrice() != null) {
            appliedFilters.put("minPrice", q.minPrice());
        }
        if (q.maxPrice() != null) {
            appliedFilters.put("maxPrice", q.maxPrice());
        }

        // Query had non-blank text, yet analyzer removed everything (e.g. only stop words / punctuation).
        if (hasTextQuery && uniqueTerms.isEmpty()) {
            double tookMs = round3((System.nanoTime() - startNanos) / 1_000_000.0);
            return new SearchResult(
                    rawText,
                    List.of(),
                    0L,
                    q.page(),
                    q.pageSize(),
                    0,
                    q.sortBy(),
                    q.sortOrder(),
                    tookMs,
                    ranker.name(),
                    appliedFilters,
                    "Query contained only stop words or non-searchable characters.",
                    List.of()
            );
        }

        final String filterCat = normCategory;
        final String filterBrand = normBrand;

        List<SearchHit> ranked = index.read(() -> {
            if (!hasTextQuery) {
                // Browse mode: return all products matching structured filters.
                List<SearchHit> browseHits = new ArrayList<>();
                for (Product product : index.productsUnsafe()) {
                    if (matchesFilters(product, filterCat, filterBrand, q.minPrice(), q.maxPrice())) {
                        browseHits.add(new SearchHit(product, 0.0, List.of(), null));
                    }
                }
                browseHits.sort(buildComparator(q.sortBy(), q.sortOrder()));
                return browseHits;
            }

            // Collect union of postings across unique query terms (OR-semantics ranked by BM25F).
            int termCount = uniqueTerms.size();
            List<Map<String, Posting>> postingsPerTerm = new ArrayList<>(termCount);
            Set<String> candidateIds = new HashSet<>();

            for (String term : uniqueTerms) {
                Map<String, Posting> termMap = index.postingsUnsafe(term);
                postingsPerTerm.add(termMap);
                candidateIds.addAll(termMap.keySet());
            }

            if (candidateIds.isEmpty()) {
                return List.of();
            }

            List<SearchHit> hits = new ArrayList<>(candidateIds.size());
            List<Posting> alignedPostings = new ArrayList<>(termCount);

            for (String docId : candidateIds) {
                Product product = index.getUnsafe(docId);
                if (product == null || !matchesFilters(product, filterCat, filterBrand, q.minPrice(), q.maxPrice())) {
                    continue;
                }

                alignedPostings.clear();
                List<String> matchedTerms = new ArrayList<>(termCount);
                for (int i = 0; i < termCount; i++) {
                    Posting p = postingsPerTerm.get(i).get(docId);
                    alignedPostings.add(p);
                    if (p != null) {
                        matchedTerms.add(uniqueTerms.get(i));
                    }
                }

                ScoreResult scoreResult = ranker.score(docId, uniqueTerms, alignedPostings, index, q.explain());
                hits.add(new SearchHit(
                        product,
                        round6(scoreResult.totalScore()),
                        matchedTerms,
                        q.explain() ? scoreResult : null
                ));
            }

            hits.sort(buildComparator(q.sortBy(), q.sortOrder()));
            return hits;
        });

        long totalHits = ranked.size();
        int totalPages = totalHits == 0 ? 0 : (int) Math.ceil((double) totalHits / q.pageSize());
        int fromIndex = (q.page() - 1) * q.pageSize();
        List<SearchHit> pageHits;
        if (fromIndex >= ranked.size()) {
            pageHits = List.of();
        } else {
            int toIndex = Math.min(fromIndex + q.pageSize(), ranked.size());
            pageHits = new ArrayList<>(ranked.subList(fromIndex, toIndex));
        }

        double tookMs = round3((System.nanoTime() - startNanos) / 1_000_000.0);
        return new SearchResult(
                rawText,
                uniqueTerms,
                totalHits,
                q.page(),
                q.pageSize(),
                totalPages,
                q.sortBy(),
                q.sortOrder(),
                tookMs,
                ranker.name(),
                appliedFilters,
                null,
                pageHits
        );
    }

    // ---- Stats ----

    public IndexStats stats() {
        Runtime rt = Runtime.getRuntime();
        long usedHeap = rt.totalMemory() - rt.freeMemory();
        long maxHeap = rt.maxMemory();
        long uptimeMs = System.currentTimeMillis() - startedAtMs;

        return index.read(() -> new IndexStats(
                index.docCount(),
                index.uniqueTerms(),
                index.totalPostings(),
                index.totalIndexedTokens(),
                index.averageFieldLengthsUnsafe(),
                ranker.fieldWeights(),
                ranker.name(),
                ranker.parameters(),
                index.categoriesUnsafe(),
                totalSearches.sum(),
                totalMutations.sum(),
                uptimeMs,
                usedHeap,
                maxHeap
        ));
    }

    public int productCount() {
        return index.read(index::docCount);
    }

    public long uptimeMs() {
        return System.currentTimeMillis() - startedAtMs;
    }

    // ---- Helpers ----

    private boolean matchesFilters(
            Product product,
            String normCategory,
            String normBrand,
            Double minPrice,
            Double maxPrice
    ) {
        if (normCategory != null && !normCategory.equals(index.normalizedCategoryUnsafe(product.id()))) {
            return false;
        }
        if (normBrand != null && !normBrand.equals(index.normalizedBrandUnsafe(product.id()))) {
            return false;
        }
        if (minPrice != null && product.price() < minPrice) {
            return false;
        }
        if (maxPrice != null && product.price() > maxPrice) {
            return false;
        }
        return true;
    }

    private static SearchQuery validateQuery(SearchQuery q) {
        if (q == null) {
            throw new IllegalArgumentException("SearchQuery must not be null");
        }
        if (q.page() < 1) {
            throw new IllegalArgumentException("page must be >= 1");
        }
        if (q.pageSize() < 1 || q.pageSize() > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("pageSize must be between 1 and " + MAX_PAGE_SIZE);
        }
        if (q.minPrice() != null && (!Double.isFinite(q.minPrice()) || q.minPrice() < 0.0)) {
            throw new IllegalArgumentException("minPrice must be a finite number >= 0");
        }
        if (q.maxPrice() != null && (!Double.isFinite(q.maxPrice()) || q.maxPrice() < 0.0)) {
            throw new IllegalArgumentException("maxPrice must be a finite number >= 0");
        }
        if (q.minPrice() != null && q.maxPrice() != null && q.minPrice() > q.maxPrice()) {
            throw new IllegalArgumentException("minPrice must be <= maxPrice");
        }
        SortBy sortBy = q.sortBy() == null ? SortBy.RELEVANCE : q.sortBy();
        SortOrder sortOrder = q.sortOrder() == null ? sortBy.defaultOrder() : q.sortOrder();
        return new SearchQuery(
                q.query(),
                q.category(),
                q.brand(),
                q.minPrice(),
                q.maxPrice(),
                sortBy,
                sortOrder,
                q.page(),
                q.pageSize(),
                q.explain()
        );
    }

    /**
     * Deterministic comparator for all sort modes. Ties always break cleanly down to {@code id ASC}.
     */
    private static Comparator<SearchHit> buildComparator(SortBy sortBy, SortOrder sortOrder) {
        int dir = sortOrder == SortOrder.ASC ? 1 : -1;
        return switch (sortBy) {
            case RELEVANCE -> (a, b) -> {
                int cmp = compareScore(a.score(), b.score());
                if (cmp != 0) {
                    // compareScore returns negative when a < b; with dir = -1 (DESC), higher score comes first.
                    return dir * cmp;
                }
                return compareTieBreak(a, b, /*includeRating*/ true, /*includePrice*/ true);
            };
            case PRICE -> (a, b) -> {
                int cmp = Double.compare(a.product().price(), b.product().price());
                if (cmp != 0) {
                    return dir * cmp;
                }
                cmp = Double.compare(b.product().rating(), a.product().rating());
                if (cmp != 0) {
                    return cmp;
                }
                cmp = -compareScore(a.score(), b.score());
                if (cmp != 0) {
                    return cmp;
                }
                return a.product().id().compareTo(b.product().id());
            };
            case RATING -> (a, b) -> {
                int cmp = Double.compare(a.product().rating(), b.product().rating());
                if (cmp != 0) {
                    return dir * cmp;
                }
                cmp = -compareScore(a.score(), b.score());
                if (cmp != 0) {
                    return cmp;
                }
                cmp = Double.compare(a.product().price(), b.product().price());
                if (cmp != 0) {
                    return cmp;
                }
                return a.product().id().compareTo(b.product().id());
            };
        };
    }

    private static int compareScore(double a, double b) {
        if (Math.abs(a - b) <= SCORE_TIE_EPSILON) {
            return 0;
        }
        return Double.compare(a, b);
    }

    private static int compareTieBreak(SearchHit a, SearchHit b, boolean includeRating, boolean includePrice) {
        if (includeRating) {
            int cmp = Double.compare(b.product().rating(), a.product().rating());
            if (cmp != 0) {
                return cmp;
            }
        }
        if (includePrice) {
            int cmp = Double.compare(a.product().price(), b.product().price());
            if (cmp != 0) {
                return cmp;
            }
        }
        return a.product().id().compareTo(b.product().id());
    }

    private static List<String> deduplicatePreserveOrder(List<String> tokens) {
        if (tokens.isEmpty()) {
            return List.of();
        }
        Set<String> seen = new LinkedHashSet<>(tokens);
        return new ArrayList<>(seen);
    }

    private static double round6(double v) {
        return Math.round(v * 1_000_000.0) / 1_000_000.0;
    }

    private static double round3(double v) {
        return Math.round(v * 1_000.0) / 1_000.0;
    }
}
