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
import com.catalogsearch.storage.WriteAheadLog;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;

/**
 * Core search service decoupling index management, query execution, filtering,
 * ranking, bounded Top-K min-heap selection, pagination, dataset import,
 * optional write-ahead log (WAL) durability, and metrics from the HTTP layer.
 */
public final class CatalogSearchService {

    public static final int DEFAULT_PAGE = 1;
    public static final int DEFAULT_PAGE_SIZE = 10;
    public static final int MAX_PAGE_SIZE = 100;
    private static final double SCORE_TIE_EPSILON = 1e-9;

    private final InvertedIndex index;
    private final Ranker ranker;
    private final WriteAheadLog wal;
    private final Object walLock = new Object();
    private final long startedAtMs;
    private final LongAdder totalSearches = new LongAdder();
    private final LongAdder totalMutations = new LongAdder();

    public CatalogSearchService() {
        this(new InvertedIndex(new StandardTextAnalyzer()), new Bm25FieldRanker(), null);
    }

    public CatalogSearchService(InvertedIndex index, Ranker ranker) {
        this(index, ranker, null);
    }

    public CatalogSearchService(InvertedIndex index, Ranker ranker, WriteAheadLog wal) {
        this.index = index;
        this.ranker = ranker;
        this.wal = wal;
        this.startedAtMs = System.currentTimeMillis();
    }

    public InvertedIndex index() {
        return index;
    }

    public Ranker ranker() {
        return ranker;
    }

    public WriteAheadLog wal() {
        return wal;
    }

    // ---- CRUD operations (write-ahead logged when WAL is configured) ----

    /**
     * Adds a validated product. Returns {@code false} if a product with the same ID already exists.
     */
    public boolean addProduct(Product raw) {
        Product product = ProductValidator.validateAndNormalize(raw);
        synchronized (walLock) {
            if (index.get(product.id()).isPresent()) {
                return false;
            }
            if (wal != null) {
                appendToWal(() -> wal.appendAdd(product));
            }
            boolean added = index.add(product);
            if (added) {
                totalMutations.increment();
            }
            return added;
        }
    }

    /**
     * Updates an existing validated product. Returns {@code false} if the product ID does not exist.
     */
    public boolean updateProduct(Product raw) {
        Product product = ProductValidator.validateAndNormalize(raw);
        synchronized (walLock) {
            if (index.get(product.id()).isEmpty()) {
                return false;
            }
            if (wal != null) {
                appendToWal(() -> wal.appendUpdate(product));
            }
            boolean updated = index.update(product);
            if (updated) {
                totalMutations.increment();
            }
            return updated;
        }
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
        String trimmed = id.trim();
        synchronized (walLock) {
            if (index.get(trimmed).isEmpty()) {
                return Optional.empty();
            }
            if (wal != null) {
                appendToWal(() -> wal.appendDelete(trimmed));
            }
            Optional<Product> removed = index.remove(trimmed);
            if (removed.isPresent()) {
                totalMutations.increment();
            }
            return removed;
        }
    }

    /**
     * Atomically compacts the WAL to a single snapshot of the currently indexed products.
     */
    public WriteAheadLog.CompactionReport compactWal() {
        if (wal == null) {
            throw new IllegalStateException("Write-Ahead Log (WAL) is not enabled on this server.");
        }
        synchronized (walLock) {
            try {
                return wal.compact(index.allProducts());
            } catch (IOException e) {
                throw new UncheckedIOException("Failed to compact Write-Ahead Log", e);
            }
        }
    }

    /**
     * Imports a list of parsed products with duplicate and validation tracking.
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

        synchronized (walLock) {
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
                if (wal != null) {
                    appendToWal(() -> wal.appendReplace(uniqueValid.values()));
                }
                index.replaceAll(uniqueValid.values());
                totalMutations.increment();
            } else {
                for (int i = 0; i < rawProducts.size(); i++) {
                    try {
                        Product valid = ProductValidator.validateAndNormalize(rawProducts.get(i));
                        boolean existed = index.get(valid.id()).isPresent();
                        if (wal != null) {
                            if (existed) {
                                appendToWal(() -> wal.appendUpdate(valid));
                            } else {
                                appendToWal(() -> wal.appendAdd(valid));
                            }
                        }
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

    // ---- Search execution with bounded Top-K min-heap selection (O(M log K) time, O(K) space) ----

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
        final long fromIndexLong = (long) (q.page() - 1) * q.pageSize();
        final Comparator<SearchHit> comparator = buildComparator(q.sortBy(), q.sortOrder());

        record PageOutcome(long totalHits, List<SearchHit> pageHits) {
        }

        PageOutcome outcome = index.read(() -> {
            if (!hasTextQuery) {
                int maxPossible = index.docCount();
                if (fromIndexLong >= maxPossible) {
                    long total = 0L;
                    for (Product product : index.productsUnsafe()) {
                        if (matchesFilters(product, filterCat, filterBrand, q.minPrice(), q.maxPrice())) {
                            total++;
                        }
                    }
                    return new PageOutcome(total, List.of());
                }
                int heapLimit = (int) Math.min(fromIndexLong + q.pageSize(), maxPossible);
                TopKCollector collector = new TopKCollector(heapLimit, comparator);
                for (Product product : index.productsUnsafe()) {
                    if (matchesFilters(product, filterCat, filterBrand, q.minPrice(), q.maxPrice())) {
                        collector.accept(new SearchHit(product, 0.0, List.of(), null));
                    }
                }
                return new PageOutcome(collector.totalSeen(), collector.drainPage((int) fromIndexLong, q.pageSize()));
            }

            int termCount = uniqueTerms.size();
            List<Map<String, Posting>> postingsPerTerm = new ArrayList<>(termCount);
            Set<String> candidateIds = new HashSet<>();

            for (String term : uniqueTerms) {
                Map<String, Posting> termMap = index.postingsUnsafe(term);
                postingsPerTerm.add(termMap);
                candidateIds.addAll(termMap.keySet());
            }

            if (candidateIds.isEmpty()) {
                return new PageOutcome(0L, List.of());
            }

            int maxPossible = candidateIds.size();
            if (fromIndexLong >= maxPossible) {
                long total = 0L;
                for (String docId : candidateIds) {
                    Product product = index.getUnsafe(docId);
                    if (product != null && matchesFilters(product, filterCat, filterBrand, q.minPrice(), q.maxPrice())) {
                        total++;
                    }
                }
                return new PageOutcome(total, List.of());
            }

            int heapLimit = (int) Math.min(fromIndexLong + q.pageSize(), maxPossible);
            TopKCollector collector = new TopKCollector(heapLimit, comparator);
            List<Posting> alignedPostings = new ArrayList<>(termCount);

            for (String docId : candidateIds) {
                Product product = index.getUnsafe(docId);
                if (product == null || !matchesFilters(product, filterCat, filterBrand, q.minPrice(), q.maxPrice())) {
                    continue;
                }

                alignedPostings.clear();
                for (int i = 0; i < termCount; i++) {
                    alignedPostings.add(postingsPerTerm.get(i).get(docId));
                }

                ScoreResult scoreResult = ranker.score(docId, uniqueTerms, alignedPostings, index, q.explain());
                double roundedScore = round6(scoreResult.totalScore());

                // Build matchedTerms lazily only when the candidate actually enters the Top-K heap.
                if (collector.wouldAccept(roundedScore, product)) {
                    List<String> matchedTerms = new ArrayList<>(termCount);
                    for (int i = 0; i < termCount; i++) {
                        if (alignedPostings.get(i) != null) {
                            matchedTerms.add(uniqueTerms.get(i));
                        }
                    }
                    collector.accept(new SearchHit(
                            product,
                            roundedScore,
                            matchedTerms,
                            q.explain() ? scoreResult : null
                    ));
                } else {
                    collector.countSkipped();
                }
            }

            return new PageOutcome(collector.totalSeen(), collector.drainPage((int) fromIndexLong, q.pageSize()));
        });

        long totalHits = outcome.totalHits();
        int totalPages = totalHits == 0 ? 0 : (int) Math.ceil((double) totalHits / q.pageSize());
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
                outcome.pageHits()
        );
    }

    // ---- Stats ----

    public IndexStats stats() {
        Runtime rt = Runtime.getRuntime();
        long usedHeap = rt.totalMemory() - rt.freeMemory();
        long maxHeap = rt.maxMemory();
        long uptimeMs = System.currentTimeMillis() - startedAtMs;
        WriteAheadLog.WalStatus walStatus = wal == null
                ? new WriteAheadLog.WalStatus(false, null, 0L, 0L, false)
                : wal.status();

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
                maxHeap,
                walStatus
        ));
    }

    public int productCount() {
        return index.read(index::docCount);
    }

    public long uptimeMs() {
        return System.currentTimeMillis() - startedAtMs;
    }

    // ---- Bounded Top-K min-heap helper ----

    private static final class TopKCollector {
        private final int limit;
        private final Comparator<SearchHit> comparator;
        private final PriorityQueue<SearchHit> minHeap; // peek() returns WORST hit currently in top-K
        private long totalSeen = 0L;

        TopKCollector(int limit, Comparator<SearchHit> comparator) {
            this.limit = limit;
            this.comparator = comparator;
            int initialCap = Math.max(1, Math.min(limit, 1024));
            this.minHeap = new PriorityQueue<>(initialCap, comparator.reversed());
        }

        boolean wouldAccept(double score, Product product) {
            if (limit <= 0) {
                return false;
            }
            if (minHeap.size() < limit) {
                return true;
            }
            SearchHit probe = new SearchHit(product, score, List.of(), null);
            return comparator.compare(probe, minHeap.peek()) < 0;
        }

        void countSkipped() {
            totalSeen++;
        }

        void accept(SearchHit hit) {
            totalSeen++;
            if (limit <= 0) {
                return;
            }
            if (minHeap.size() < limit) {
                minHeap.offer(hit);
            } else if (comparator.compare(hit, minHeap.peek()) < 0) {
                minHeap.poll();
                minHeap.offer(hit);
            }
        }

        long totalSeen() {
            return totalSeen;
        }

        List<SearchHit> drainPage(int fromIndex, int pageSize) {
            int size = minHeap.size();
            if (fromIndex >= size) {
                return List.of();
            }
            SearchHit[] ordered = new SearchHit[size];
            for (int i = size - 1; i >= 0; i--) {
                ordered[i] = minHeap.poll();
            }
            int toIndex = Math.min(fromIndex + pageSize, size);
            return new ArrayList<>(Arrays.asList(ordered).subList(fromIndex, toIndex));
        }
    }

    // ---- Internal helpers ----

    @FunctionalInterface
    private interface IoAction {
        void run() throws IOException;
    }

    private static void appendToWal(IoAction action) {
        try {
            action.run();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to append mutation to Write-Ahead Log", e);
        }
    }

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
