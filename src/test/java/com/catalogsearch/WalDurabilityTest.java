package com.catalogsearch;

import com.catalogsearch.analysis.StandardTextAnalyzer;
import com.catalogsearch.http.CatalogHttpServer;
import com.catalogsearch.index.InvertedIndex;
import com.catalogsearch.io.Json;
import com.catalogsearch.model.Product;
import com.catalogsearch.model.SearchQuery;
import com.catalogsearch.model.SearchResult;
import com.catalogsearch.ranking.Bm25FieldRanker;
import com.catalogsearch.service.CatalogSearchService;
import com.catalogsearch.service.SortBy;
import com.catalogsearch.service.SortOrder;
import com.catalogsearch.storage.WriteAheadLog;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;

public final class WalDurabilityTest {

    public static void addUpdateDeleteReplayAcrossRestart() throws Exception {
        Path walPath = Files.createTempFile("catalog-wal-crud-", ".ndjson");
        try {
            // Session 1: write mutations through WAL-backed service
            try (WriteAheadLog wal1 = new WriteAheadLog(walPath, true)) {
                CatalogSearchService s1 = new CatalogSearchService(
                        new InvertedIndex(new StandardTextAnalyzer()),
                        new Bm25FieldRanker(),
                        wal1
                );
                Assert.assertTrue(s1.addProduct(new Product("W-1", "Alpha Headphones", "Noise canceling", "Audio", "SoundWave", 14999.0, 4.7)), "Add W-1");
                Assert.assertTrue(s1.addProduct(new Product("W-2", "Beta Keyboard", "Mechanical switches", "Electronics", "KeyCraft", 7999.0, 4.8)), "Add W-2");
                Assert.assertTrue(s1.updateProduct(new Product("W-1", "Alpha Pro Headphones", "Updated ANC", "Audio", "SoundWave", 17999.0, 4.9)), "Update W-1");
                Assert.assertTrue(s1.deleteProduct("W-2").isPresent(), "Delete W-2");
                Assert.assertEquals(4L, s1.stats().wal().entryCount(), "WAL recorded 4 mutation entries");
            }

            // Session 2: simulated process restart — fresh empty index replays WAL
            try (WriteAheadLog wal2 = new WriteAheadLog(walPath, true)) {
                InvertedIndex idx2 = new InvertedIndex(new StandardTextAnalyzer());
                WriteAheadLog.ReplayReport replay = wal2.replayInto(idx2);
                Assert.assertEquals(4, replay.replayedCount(), "4 WAL entries replayed");
                Assert.assertEquals(0, replay.skippedCorruptCount(), "No corrupt entries");

                CatalogSearchService s2 = new CatalogSearchService(idx2, new Bm25FieldRanker(), wal2);
                Assert.assertEquals(1, s2.productCount(), "Only W-1 survives restart");
                Assert.assertEquals("Alpha Pro Headphones", s2.getProduct("W-1").orElseThrow().name(), "Updated name restored");
                Assert.assertNear(17999.0, s2.getProduct("W-1").orElseThrow().price(), 0.001, "Updated price restored");
                Assert.assertTrue(s2.getProduct("W-2").isEmpty(), "Deleted product stays deleted after restart");

                SearchResult oldSearch = s2.search(new SearchQuery("keyboard", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false));
                Assert.assertEquals(0L, oldSearch.totalHits(), "Deleted terms must not reappear after replay");
            }
        } finally {
            Files.deleteIfExists(walPath);
        }
    }

    public static void corruptTailRecordIsSkippedSafely() throws Exception {
        Path walPath = Files.createTempFile("catalog-wal-corrupt-", ".ndjson");
        try {
            try (WriteAheadLog wal1 = new WriteAheadLog(walPath, false)) {
                CatalogSearchService s1 = new CatalogSearchService(new InvertedIndex(new StandardTextAnalyzer()), new Bm25FieldRanker(), wal1);
                s1.addProduct(new Product("C-1", "Stable Lamp", "Warm LED", "Home", "Voltix", 1499.0, 4.4));
            }
            // Simulate crash mid-write leaving a truncated JSON line at EOF
            Files.writeString(walPath, "{\"op\":\"ADD\",\"product\":{\"id\":\"HALF-", StandardOpenOption.APPEND);

            try (WriteAheadLog wal2 = new WriteAheadLog(walPath, false)) {
                InvertedIndex idx2 = new InvertedIndex(new StandardTextAnalyzer());
                WriteAheadLog.ReplayReport replay = wal2.replayInto(idx2);
                Assert.assertEquals(1, replay.replayedCount(), "Valid entry replayed");
                Assert.assertEquals(1, replay.skippedCorruptCount(), "Truncated tail skipped gracefully");
                Assert.assertEquals(1, idx2.allProducts().size(), "Healthy product recovered despite corrupt tail");
            }
        } finally {
            Files.deleteIfExists(walPath);
        }
    }

    @SuppressWarnings("unchecked")
    public static void compactionShrinksLogAndPreservesState() throws Exception {
        Path walPath = Files.createTempFile("catalog-wal-compact-", ".ndjson");
        try {
            try (WriteAheadLog wal = new WriteAheadLog(walPath, true)) {
                CatalogSearchService service = new CatalogSearchService(new InvertedIndex(new StandardTextAnalyzer()), new Bm25FieldRanker(), wal);
                service.addProduct(new Product("K-1", "Kettle", "Stainless", "Kitchen", "Brew", 2499.0, 4.5));
                for (int i = 0; i < 15; i++) {
                    service.updateProduct(new Product("K-1", "Kettle v" + i, "Stainless steel", "Kitchen", "Brew", 2500.0 + i, 4.6));
                }

                CatalogHttpServer server = new CatalogHttpServer(service, "127.0.0.1", 0, 2, null);
                server.start();
                try {
                    HttpClient client = HttpClient.newHttpClient();
                    HttpResponse<String> resp = client.send(
                            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/v1/wal/compact"))
                                    .POST(HttpRequest.BodyPublishers.noBody()).build(),
                            HttpResponse.BodyHandlers.ofString());
                    Assert.assertEquals(200, resp.statusCode(), "WAL compact endpoint returns 200");
                    Map<String, Object> body = (Map<String, Object>) Json.parse(resp.body());
                    Assert.assertEquals(true, body.get("compacted"), "compacted=true");
                    Assert.assertEquals(16L, body.get("previousEntries"), "Had 16 entries before compaction");
                    Assert.assertTrue(((Number) body.get("newSizeBytes")).longValue() < ((Number) body.get("previousSizeBytes")).longValue(),
                            "Compacted snapshot must be smaller than repeated updates");
                } finally {
                    server.stop();
                }
            }

            // Confirm compacted snapshot replays cleanly to exact latest state
            try (WriteAheadLog walReload = new WriteAheadLog(walPath, true)) {
                InvertedIndex idx = new InvertedIndex(new StandardTextAnalyzer());
                WriteAheadLog.ReplayReport replay = walReload.replayInto(idx);
                Assert.assertEquals(1, replay.replayedCount(), "Compacted WAL contains 1 REPLACE snapshot");
                Assert.assertEquals("Kettle v14", idx.get("K-1").orElseThrow().name(), "Latest version preserved");
            }
        } finally {
            Files.deleteIfExists(walPath);
        }
    }

    public static void topKMatchesFullSortTieBreaking() {
        CatalogSearchService service = new CatalogSearchService();
        List<Product> all = new java.util.ArrayList<>();
        for (int i = 0; i < 60; i++) {
            double rating = 3.0 + ((i % 5) * 0.4);
            double price = 1000.0 + ((i * 37) % 10) * 100.0;
            Product p = new Product(String.format("ID-%02d", i), "Widget Item", "Standard gadget", "Tools", "Acme", price, rating);
            all.add(p);
            service.addProduct(p);
        }

        // All items have identical text fields (exact same BM25F score), so expected order is:
        // rating DESC -> price ASC -> id ASC
        List<String> expectedIds = all.stream()
                .sorted(java.util.Comparator
                        .comparingDouble(Product::rating).reversed()
                        .thenComparingDouble(Product::price)
                        .thenComparing(Product::id))
                .map(Product::id)
                .toList();

        SearchResult page1 = service.search(new SearchQuery("widget", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 5, false));
        SearchResult page2 = service.search(new SearchQuery("widget", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 2, 5, false));
        Assert.assertEquals(60L, page1.totalHits(), "totalHits reflects all 60 matching candidates");
        Assert.assertEquals(12, page1.totalPages(), "60 / 5 = 12 pages");
        Assert.assertEquals(expectedIds.subList(0, 5), page1.hits().stream().map(h -> h.product().id()).toList(),
                "Top-K page 1 must match full sort exactly");
        Assert.assertEquals(expectedIds.subList(5, 10), page2.hits().stream().map(h -> h.product().id()).toList(),
                "Top-K page 2 must match full sort exactly");

        // Out-of-range page must not allocate huge heap and still return exact totalHits
        SearchResult farPage = service.search(new SearchQuery("widget", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 99999, 10, false));
        Assert.assertEquals(60L, farPage.totalHits(), "totalHits accurate on far out-of-range page");
        Assert.assertEquals(List.of(), farPage.hits(), "Empty hits on out-of-range page");
    }
}
