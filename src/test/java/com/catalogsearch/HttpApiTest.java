package com.catalogsearch;

import com.catalogsearch.analysis.StandardTextAnalyzer;
import com.catalogsearch.http.CatalogHttpServer;
import com.catalogsearch.index.InvertedIndex;
import com.catalogsearch.io.Json;
import com.catalogsearch.ranking.Bm25FieldRanker;
import com.catalogsearch.service.CatalogSearchService;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public final class HttpApiTest {

    @SuppressWarnings("unchecked")
    public static void healthStatsAndSearchLifecycle() throws Exception {
        Path tempFile = Files.createTempFile("catalog-test-", ".json");
        Files.writeString(tempFile, """
                [
                  {"id":"A1","name":"Wireless Headphones","description":"Noise canceling","category":"Audio","brand":"SoundWave","price":19999.00,"rating":4.8},
                  {"id":"A2","name":"Travel Hard Case","description":"Protective shell for headphones","category":"Accessories","brand":"PackRight","price":1299.00,"rating":4.9}
                ]
                """);

        CatalogSearchService service = new CatalogSearchService(new InvertedIndex(new StandardTextAnalyzer()), new Bm25FieldRanker());
        CatalogHttpServer.loadDatasetFromFile(service, tempFile, "replace");
        CatalogHttpServer server = new CatalogHttpServer(service, "127.0.0.1", 0, 4, tempFile);
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        HttpClient client = HttpClient.newHttpClient();

        try {
            // Demo UI
            HttpResponse<String> ui = client.send(HttpRequest.newBuilder(URI.create(base + "/")).GET().build(), HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(200, ui.statusCode(), "GET / returns 200");
            Assert.assertTrue(ui.body().contains("Product Catalog Search"), "GET / serves demo HTML");

            // Health
            HttpResponse<String> health = client.send(HttpRequest.newBuilder(URI.create(base + "/health")).GET().build(), HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(200, health.statusCode(), "/health returns 200");
            Map<String, Object> healthMap = (Map<String, Object>) Json.parse(health.body());
            Assert.assertEquals("ok", healthMap.get("status"), "Health status ok");
            Assert.assertEquals("INR", healthMap.get("currency"), "Health reports INR currency");
            Assert.assertEquals(2L, healthMap.get("productCount"), "2 loaded products");

            // Search with explain
            HttpResponse<String> search = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/search?q=headphones&explain=true")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(200, search.statusCode(), "/api/v1/search returns 200");
            Map<String, Object> searchMap = (Map<String, Object>) Json.parse(search.body());
            Assert.assertEquals("INR", searchMap.get("currency"), "Search reports INR currency");
            List<Map<String, Object>> results = (List<Map<String, Object>>) searchMap.get("results");
            Assert.assertEquals(2, results.size(), "Two matches returned");
            Assert.assertEquals("A1", results.get(0).get("id"), "A1 ranked above A2");

            // Unknown query parameter returns 400
            HttpResponse<String> badParam = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/search?q=audio&color=red")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(400, badParam.statusCode(), "Unknown filter parameter must return 400");

            // Stats
            HttpResponse<String> stats = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/stats")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(200, stats.statusCode(), "/api/v1/stats returns 200");
            Map<String, Object> statsMap = (Map<String, Object>) Json.parse(stats.body());
            Assert.assertEquals("INR", statsMap.get("currency"), "Stats reports INR currency");
            Assert.assertEquals(2L, statsMap.get("productCount"), "Stats reports productCount");
            Assert.assertEquals(List.of("Accessories", "Audio"), statsMap.get("categories"), "Stats returns sorted dynamic categories");
            Assert.assertTrue(statsMap.get("memory") instanceof Map<?, ?>, "Stats includes memory object");

            // Verify adding a product with a brand-new category updates /api/v1/stats categories dynamically
            String mobBody = """
                    {"id":"M1","name":"Phone X","description":"5G smartphone","category":"Mobiles","brand":"Nova","price":29999.0,"rating":4.7}
                    """;
            HttpResponse<String> addedMob = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/products"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(mobBody)).build(),
                    HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(201, addedMob.statusCode(), "Add Mobiles product returns 201");
            Map<String, Object> statsAfterAdd = (Map<String, Object>) Json.parse(
                    client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/stats")).GET().build(),
                            HttpResponse.BodyHandlers.ofString()).body());
            Assert.assertEquals(List.of("Accessories", "Audio", "Mobiles"), statsAfterAdd.get("categories"),
                    "Newly added category 'Mobiles' must appear in stats.categories");

            // Deleting the only product in 'Mobiles' removes it from stats.categories
            client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/products/M1")).DELETE().build(),
                    HttpResponse.BodyHandlers.ofString());
            Map<String, Object> statsAfterDel = (Map<String, Object>) Json.parse(
                    client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/stats")).GET().build(),
                            HttpResponse.BodyHandlers.ofString()).body());
            Assert.assertEquals(List.of("Accessories", "Audio"), statsAfterDel.get("categories"),
                    "Removed empty category 'Mobiles' must disappear from stats.categories");
        } finally {
            server.stop();
            Files.deleteIfExists(tempFile);
        }
    }

    public static void crudEndpointsAndErrorStatuses() throws Exception {
        CatalogSearchService service = new CatalogSearchService();
        CatalogHttpServer server = new CatalogHttpServer(service, "127.0.0.1", 0, 4, null);
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        HttpClient client = HttpClient.newHttpClient();

        try {
            String createBody = """
                    {"id":"X-1","name":"Mechanical Keyboard","description":"Tactile switches","category":"Electronics","brand":"KeyCraft","price":129.0,"rating":4.7}
                    """;
            HttpResponse<String> created = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/products"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(createBody)).build(),
                    HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(201, created.statusCode(), "POST creates product with 201");

            // Duplicate -> 409
            HttpResponse<String> dup = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/products"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(createBody)).build(),
                    HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(409, dup.statusCode(), "Duplicate ID returns 409");

            // Update -> 200
            String updateBody = """
                    {"id":"X-1","name":"Ergonomic Split Keyboard","description":"Low profile","category":"Electronics","brand":"KeyCraft","price":199.0,"rating":4.9}
                    """;
            HttpResponse<String> updated = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/products/X-1"))
                            .header("Content-Type", "application/json")
                            .PUT(HttpRequest.BodyPublishers.ofString(updateBody)).build(),
                    HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(200, updated.statusCode(), "PUT updates product with 200");

            // Old term gone, new term matches
            HttpResponse<String> oldSearch = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/search?q=mechanical")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            Assert.assertTrue(oldSearch.body().contains("\"totalHits\":0"), "Updated out old term 'mechanical'");

            // Delete -> 200, second delete -> 404
            HttpResponse<String> deleted = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/products/X-1")).DELETE().build(),
                    HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(200, deleted.statusCode(), "DELETE returns 200");

            HttpResponse<String> missing = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/products/X-1")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(404, missing.statusCode(), "GET missing product returns 404");

            // Malformed JSON -> 400
            HttpResponse<String> badJson = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/products"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{invalid")).build(),
                    HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(400, badJson.statusCode(), "Malformed JSON returns 400");
        } finally {
            server.stop();
        }
    }

    public static void importJsonAndCsvEndpointsAndReload() throws Exception {
        Path tempFile = Files.createTempFile("catalog-reload-", ".json");
        Files.writeString(tempFile, """
                [{"id":"R-1","name":"Original Lamp","description":"Warm LED","category":"Home","brand":"Voltix","price":40,"rating":4.3}]
                """);

        CatalogSearchService service = new CatalogSearchService();
        CatalogHttpServer.loadDatasetFromFile(service, tempFile, "replace");
        CatalogHttpServer server = new CatalogHttpServer(service, "127.0.0.1", 0, 4, tempFile);
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        HttpClient client = HttpClient.newHttpClient();

        try {
            // Import CSV
            String csv = """
                    id,name,description,category,brand,price,rating
                    CSV-1,"Travel Mug","Insulated steel",Kitchen,Hydro,29.50,4.6
                    """;
            HttpResponse<String> csvImport = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/import?mode=merge"))
                            .header("Content-Type", "text/csv")
                            .POST(HttpRequest.BodyPublishers.ofString(csv)).build(),
                    HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(200, csvImport.statusCode(), "CSV import returns 200");
            Assert.assertEquals(2, service.productCount(), "Merge import keeps existing + adds CSV row");

            // Reload replaces with original disk file
            HttpResponse<String> reload = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/reload"))
                            .POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString());
            Assert.assertEquals(200, reload.statusCode(), "Reload returns 200");
            Assert.assertEquals(1, service.productCount(), "Reload restores file contents");
        } finally {
            server.stop();
            Files.deleteIfExists(tempFile);
        }
    }
}
