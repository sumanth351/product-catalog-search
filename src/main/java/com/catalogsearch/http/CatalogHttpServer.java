package com.catalogsearch.http;

import com.catalogsearch.io.CsvProductParser;
import com.catalogsearch.io.Json;
import com.catalogsearch.io.ProductCodec;
import com.catalogsearch.model.ImportReport;
import com.catalogsearch.model.Product;
import com.catalogsearch.model.SearchQuery;
import com.catalogsearch.model.SearchResult;
import com.catalogsearch.service.CatalogSearchService;
import com.catalogsearch.service.SortBy;
import com.catalogsearch.service.SortOrder;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight HTTP/REST layer built on the JDK's {@link HttpServer}.
 *
 * <p>Endpoints:
 * <ul>
 *   <li>{@code GET    /health}</li>
 *   <li>{@code GET    /api/v1/stats}</li>
 *   <li>{@code GET    /api/v1/search}</li>
 *   <li>{@code POST   /api/v1/import}</li>
 *   <li>{@code POST   /api/v1/reload}</li>
 *   <li>{@code GET    /api/v1/products/{id}}</li>
 *   <li>{@code POST   /api/v1/products}</li>
 *   <li>{@code PUT    /api/v1/products/{id}}</li>
 *   <li>{@code DELETE /api/v1/products/{id}}</li>
 * </ul>
 */
public final class CatalogHttpServer {

    private static final int MAX_BODY_BYTES = 20 * 1024 * 1024; // 20 MB
    private static final Set<String> ALLOWED_SEARCH_PARAMS = Set.of(
            "q", "category", "brand", "minPrice", "maxPrice", "sort", "order", "page", "pageSize", "explain"
    );
    private static final Set<String> ALLOWED_IMPORT_PARAMS = Set.of("mode", "format");

    private final CatalogSearchService service;
    private final Path configuredDataFile;
    private final HttpServer server;
    private final ExecutorService executor;

    public CatalogHttpServer(
            CatalogSearchService service,
            String host,
            int port,
            int workerThreads,
            Path configuredDataFile
    ) throws IOException {
        this.service = service;
        this.configuredDataFile = configuredDataFile;
        this.server = HttpServer.create(new InetSocketAddress(host, port), 0);
        int threads = Math.max(2, workerThreads);
        this.executor = Executors.newFixedThreadPool(threads);
        this.server.setExecutor(executor);
        this.server.createContext("/", this::handleRequest);
    }

    public void start() {
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public void stop() {
        server.stop(1);
        executor.shutdown();
        try {
            if (!executor.awaitTermination(3, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private void handleRequest(HttpExchange exchange) throws IOException {
        String requestId = UUID.randomUUID().toString();
        exchange.getResponseHeaders().set("X-Request-Id", requestId);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");

        try {
            String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
            String rawPath = exchange.getRequestURI().getRawPath();
            String path = normalizePath(rawPath);
            Map<String, String> query = parseQueryParams(exchange.getRequestURI().getRawQuery());

            route(exchange, method, path, query);
        } catch (ApiException e) {
            sendJson(exchange, e.status(), ProductCodec.errorBody(e.code(), e.getMessage(), e.details()));
        } catch (Json.JsonParseException e) {
            sendJson(exchange, 400, ProductCodec.errorBody("MALFORMED_JSON", e.getMessage(), Map.of()));
        } catch (IllegalArgumentException e) {
            sendJson(exchange, 400, ProductCodec.errorBody("INVALID_ARGUMENT", e.getMessage(), Map.of()));
        } catch (Exception e) {
            sendJson(exchange, 500, ProductCodec.errorBody(
                    "INTERNAL_ERROR",
                    "An unexpected server error occurred.",
                    Map.of("requestId", requestId)
            ));
        }
    }

    private void route(HttpExchange exchange, String method, String path, Map<String, String> query) throws IOException {
        if (path.equals("/") || path.equals("/index.html")) {
            requireMethod(method, "GET");
            serveDemoUi(exchange);
            return;
        }

        if (path.equals("/health")) {
            requireMethod(method, "GET");
            Map<String, Object> health = new LinkedHashMap<>();
            health.put("status", "ok");
            health.put("productCount", service.productCount());
            health.put("rankingAlgorithm", service.ranker().name());
            health.put("currency", "INR");
            health.put("uptimeMs", service.uptimeMs());
            sendJson(exchange, 200, health);
            return;
        }

        if (path.equals("/api/v1/stats")) {
            requireMethod(method, "GET");
            sendJson(exchange, 200, ProductCodec.toMap(service.stats()));
            return;
        }

        if (path.equals("/api/v1/search")) {
            requireMethod(method, "GET");
            handleSearch(exchange, query);
            return;
        }

        if (path.equals("/api/v1/import")) {
            requireMethod(method, "POST");
            handleImport(exchange, query);
            return;
        }

        if (path.equals("/api/v1/reload")) {
            requireMethod(method, "POST");
            handleReload(exchange, query);
            return;
        }

        if (path.equals("/api/v1/wal/compact")) {
            requireMethod(method, "POST");
            handleWalCompact(exchange);
            return;
        }

        if (path.equals("/api/v1/products")) {
            if (method.equals("POST")) {
                handleAddProduct(exchange);
                return;
            }
            if (method.equals("GET")) {
                // Delegate list browsing to the search engine in browse mode with empty query.
                handleSearch(exchange, query);
                return;
            }
            throw new ApiException(405, "METHOD_NOT_ALLOWED",
                    "Method " + method + " is not allowed on /api/v1/products. Allowed: GET, POST");
        }

        if (path.startsWith("/api/v1/products/")) {
            String encodedId = path.substring("/api/v1/products/".length());
            if (encodedId.isEmpty() || encodedId.contains("/")) {
                throw new ApiException(400, "INVALID_PRODUCT_ID", "Product ID must be a single non-empty path segment.");
            }
            String id = urlDecode(encodedId);
            switch (method) {
                case "GET" -> handleGetProduct(exchange, id);
                case "PUT" -> handleUpdateProduct(exchange, id);
                case "DELETE" -> handleDeleteProduct(exchange, id);
                default -> throw new ApiException(405, "METHOD_NOT_ALLOWED",
                        "Method " + method + " is not allowed on /api/v1/products/{id}. Allowed: GET, PUT, DELETE");
            }
            return;
        }

        throw new ApiException(404, "NOT_FOUND", "Unknown endpoint: " + method + " " + path);
    }

    private void handleSearch(HttpExchange exchange, Map<String, String> params) throws IOException {
        for (String key : params.keySet()) {
            if (!ALLOWED_SEARCH_PARAMS.contains(key)) {
                throw new ApiException(400, "UNKNOWN_PARAMETER",
                        "Unknown query parameter '" + key + "'.",
                        Map.of("allowedParameters", List.copyOf(ALLOWED_SEARCH_PARAMS)));
            }
        }

        String q = params.getOrDefault("q", "");
        String category = params.get("category");
        String brand = params.get("brand");
        Double minPrice = parseOptionalDouble(params.get("minPrice"), "minPrice");
        Double maxPrice = parseOptionalDouble(params.get("maxPrice"), "maxPrice");
        SortBy sortBy = SortBy.parse(params.get("sort"));
        SortOrder sortOrder = SortOrder.parse(params.get("order"), sortBy.defaultOrder());
        int page = parseOptionalInt(params.get("page"), "page", CatalogSearchService.DEFAULT_PAGE);
        int pageSize = parseOptionalInt(params.get("pageSize"), "pageSize", CatalogSearchService.DEFAULT_PAGE_SIZE);
        boolean explain = parseOptionalBoolean(params.get("explain"), "explain", false);

        SearchQuery query = new SearchQuery(q, category, brand, minPrice, maxPrice, sortBy, sortOrder, page, pageSize, explain);
        SearchResult result = service.search(query);
        sendJson(exchange, 200, ProductCodec.toMap(result));
    }

    private void handleAddProduct(HttpExchange exchange) throws IOException {
        String body = readBody(exchange);
        Object parsed = Json.parse(body);
        Product product = ProductCodec.productFromObject(parsed, null);
        boolean added = service.addProduct(product);
        if (!added) {
            throw new ApiException(409, "DUPLICATE_PRODUCT_ID",
                    "A product with id '" + product.id().trim() + "' already exists.",
                    Map.of("id", product.id().trim()));
        }
        Product stored = service.getProduct(product.id()).orElse(product);
        exchange.getResponseHeaders().set("Location", "/api/v1/products/" + stored.id());
        sendJson(exchange, 201, ProductCodec.toMap(stored));
    }

    private void handleGetProduct(HttpExchange exchange, String id) throws IOException {
        Optional<Product> found = service.getProduct(id);
        if (found.isEmpty()) {
            throw new ApiException(404, "PRODUCT_NOT_FOUND", "Product not found: '" + id + "'.");
        }
        sendJson(exchange, 200, ProductCodec.toMap(found.get()));
    }

    private void handleUpdateProduct(HttpExchange exchange, String id) throws IOException {
        String body = readBody(exchange);
        Object parsed = Json.parse(body);
        Product product = ProductCodec.productFromObject(parsed, id);
        boolean updated = service.updateProduct(product);
        if (!updated) {
            throw new ApiException(404, "PRODUCT_NOT_FOUND", "Product not found: '" + id + "'.");
        }
        Product stored = service.getProduct(id).orElse(product);
        sendJson(exchange, 200, ProductCodec.toMap(stored));
    }

    private void handleDeleteProduct(HttpExchange exchange, String id) throws IOException {
        Optional<Product> removed = service.deleteProduct(id);
        if (removed.isEmpty()) {
            throw new ApiException(404, "PRODUCT_NOT_FOUND", "Product not found: '" + id + "'.");
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("deleted", true);
        response.put("id", removed.get().id());
        sendJson(exchange, 200, response);
    }

    @SuppressWarnings("unchecked")
    private void handleImport(HttpExchange exchange, Map<String, String> params) throws IOException {
        for (String key : params.keySet()) {
            if (!ALLOWED_IMPORT_PARAMS.contains(key)) {
                throw new ApiException(400, "UNKNOWN_PARAMETER",
                        "Unknown query parameter '" + key + "' for import. Allowed: mode, format");
            }
        }
        String mode = params.getOrDefault("mode", "replace");
        String formatParam = params.get("format");
        String contentType = Optional.ofNullable(exchange.getRequestHeaders().getFirst("Content-Type"))
                .orElse("")
                .toLowerCase(Locale.ROOT);
        String body = readBody(exchange);

        ImportReport report;
        boolean treatAsCsv = "csv".equalsIgnoreCase(formatParam) || contentType.contains("text/csv");

        if (treatAsCsv) {
            ProductCodec.ParsedBatch batch = CsvProductParser.parse(body);
            report = service.importProducts("csv", mode, batch.products(), batch.errors());
        } else {
            Object parsed = Json.parse(body);
            if (parsed instanceof Map<?, ?> rawObj) {
                Map<String, Object> obj = (Map<String, Object>) rawObj;
                if (obj.containsKey("mode") && obj.get("mode") instanceof String m && !params.containsKey("mode")) {
                    mode = m;
                }
                if (obj.containsKey("csv")) {
                    Object csvVal = obj.get("csv");
                    if (!(csvVal instanceof String csvText)) {
                        throw new IllegalArgumentException("Field 'csv' must be a string");
                    }
                    ProductCodec.ParsedBatch batch = CsvProductParser.parse(csvText);
                    report = service.importProducts("csv", mode, batch.products(), batch.errors());
                } else {
                    ProductCodec.ParsedBatch batch = ProductCodec.parseProductList(obj);
                    report = service.importProducts("json", mode, batch.products(), batch.errors());
                }
            } else {
                ProductCodec.ParsedBatch batch = ProductCodec.parseProductList(parsed);
                report = service.importProducts("json", mode, batch.products(), batch.errors());
            }
        }

        int status = (report.addedCount() == 0 && report.updatedCount() == 0 && report.failedCount() > 0) ? 400 : 200;
        sendJson(exchange, status, ProductCodec.toMap(report));
    }

    private void handleReload(HttpExchange exchange, Map<String, String> params) throws IOException {
        if (configuredDataFile == null) {
            throw new ApiException(400, "NO_DATA_FILE_CONFIGURED",
                    "Server was started without a --data file path; use POST /api/v1/import instead.");
        }
        String mode = params.getOrDefault("mode", "replace");
        ImportReport report = loadDatasetFromFile(service, configuredDataFile, mode);
        sendJson(exchange, 200, ProductCodec.toMap(report));
    }

    private void handleWalCompact(HttpExchange exchange) throws IOException {
        try {
            var report = service.compactWal();
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("compacted", true);
            resp.put("previousEntries", report.previousEntries());
            resp.put("previousSizeBytes", report.previousSizeBytes());
            resp.put("newSizeBytes", report.newSizeBytes());
            resp.put("snapshotProducts", report.snapshotProducts());
            sendJson(exchange, 200, resp);
        } catch (IllegalStateException e) {
            throw new ApiException(400, "WAL_DISABLED", e.getMessage());
        }
    }

    /**
     * Shared file loader used both by CLI startup and {@code POST /api/v1/reload}.
     */
    public static ImportReport loadDatasetFromFile(CatalogSearchService service, Path filePath, String mode) throws IOException {
        if (!Files.exists(filePath) || !Files.isRegularFile(filePath)) {
            throw new IllegalArgumentException("Dataset file not found: " + filePath);
        }
        String content = Files.readString(filePath, StandardCharsets.UTF_8);
        String name = filePath.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".csv")) {
            ProductCodec.ParsedBatch batch = CsvProductParser.parse(content);
            return service.importProducts("csv", mode, batch.products(), batch.errors());
        } else if (name.endsWith(".json")) {
            Object parsed = Json.parse(content);
            ProductCodec.ParsedBatch batch = ProductCodec.parseProductList(parsed);
            return service.importProducts("json", mode, batch.products(), batch.errors());
        } else {
            throw new IllegalArgumentException("Unsupported dataset extension for '" + name + "'. Use .json or .csv");
        }
    }

    // ---- Low-level HTTP helpers ----

    private static void requireMethod(String actual, String expected) {
        if (!actual.equals(expected)) {
            throw new ApiException(405, "METHOD_NOT_ALLOWED",
                    "Method " + actual + " is not allowed here. Allowed: " + expected);
        }
    }

    private static String normalizePath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "/";
        }
        if (rawPath.length() > 1 && rawPath.endsWith("/")) {
            return rawPath.substring(0, rawPath.length() - 1);
        }
        return rawPath;
    }

    private static String readBody(HttpExchange exchange) throws IOException {
        try (InputStream is = exchange.getRequestBody()) {
            byte[] bytes = is.readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                throw new ApiException(413, "PAYLOAD_TOO_LARGE",
                        "Request body exceeds maximum allowed size of " + MAX_BODY_BYTES + " bytes.");
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static void sendJson(HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] bytes = Json.stringify(payload).getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void serveDemoUi(HttpExchange exchange) throws IOException {
        Path uiPath = Path.of("web", "index.html");
        if (!Files.exists(uiPath) || !Files.isRegularFile(uiPath)) {
            throw new ApiException(404, "DEMO_UI_NOT_FOUND",
                    "Demo UI file not found at " + uiPath.toAbsolutePath() + ". Start the server from the project root.");
        }
        byte[] html = Files.readAllBytes(uiPath);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.sendResponseHeaders(200, html.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(html);
        }
    }

    private static Map<String, String> parseQueryParams(String rawQuery) {
        Map<String, String> params = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return params;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key;
            String val;
            if (eq < 0) {
                key = urlDecode(pair);
                val = "";
            } else {
                key = urlDecode(pair.substring(0, eq));
                val = urlDecode(pair.substring(eq + 1));
            }
            if (params.containsKey(key)) {
                throw new ApiException(400, "DUPLICATE_PARAMETER",
                        "Query parameter '" + key + "' was specified more than once.");
            }
            params.put(key, val);
        }
        return params;
    }

    private static String urlDecode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static Double parseOptionalDouble(String raw, String name) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            double val = Double.parseDouble(raw.trim());
            if (!Double.isFinite(val)) {
                throw new IllegalArgumentException("Parameter '" + name + "' must be a finite number");
            }
            return val;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Parameter '" + name + "' must be a valid number, got '" + raw + "'");
        }
    }

    private static int parseOptionalInt(String raw, String name, int defaultValue) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Parameter '" + name + "' must be a valid integer, got '" + raw + "'");
        }
    }

    private static boolean parseOptionalBoolean(String raw, String name, boolean defaultValue) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "true", "1", "yes" -> true;
            case "false", "0", "no" -> false;
            default -> throw new IllegalArgumentException(
                    "Parameter '" + name + "' must be 'true' or 'false', got '" + raw + "'");
        };
    }
}
