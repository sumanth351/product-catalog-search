# Product Catalog Search and Ranking

[![CI](https://github.com/sumanth351/product-catalog-search/actions/workflows/ci.yml/badge.svg)](https://github.com/sumanth351/product-catalog-search/actions/workflows/ci.yml)
[![Live Demo](https://img.shields.io/badge/Live%20Demo-Render-46E3B7?style=flat&logo=render&logoColor=white)](https://product-catalog-search.onrender.com)
[![GitHub](https://img.shields.io/badge/Source-GitHub-181717?style=flat&logo=github)](https://github.com/sumanth351/product-catalog-search)

- **Live Demo (Web UI + REST API):** https://product-catalog-search.onrender.com *(Render free tier; first load after idle may take ~50s to wake)*
- **Health Endpoint:** https://product-catalog-search.onrender.com/health
- **Stats Endpoint:** https://product-catalog-search.onrender.com/api/v1/stats

A complete, zero-dependency **Java 17+** product catalog search service (with **INR / ₹** pricing) featuring an in-memory inverted index, incremental CRUD updates, weighted-field **BM25F** ranking (with a swappable **TF-IDF** ranker), structured filtering/sorting/pagination, JSON & CSV import, thread-safe concurrent access, a REST API built on the JDK's `HttpServer`, and a built-in interactive web demo UI.

> **Scope note:** This engine implements **lexical** full-text search only. It does **not** perform semantic/vector search, synonym expansion, stemming, spell correction, or user personalization. The `Ranker` and `TextAnalyzer` interfaces keep the ranking and analysis pipeline modular so those capabilities can be added later without modifying the HTTP layer or inverted index.

---

## Architecture

```text
product-catalog-search/
├── data/
│   ├── sample_catalog.json     # 48 realistic products across 8 categories (6 per category, INR / ₹)
│   └── sample_catalog.csv      # 5-product CSV example (quotes + Unicode, INR pricing)
├── web/
│   └── index.html              # Interactive single-page demo UI served at GET /
├── scripts/
│   ├── build.ps1 / build.sh    # Compiles main, test, and bench sources (--release 17)
│   ├── test.ps1  / test.sh     # Runs the automated test suite
│   ├── run.ps1   / run.sh      # Starts the REST API with sample_catalog.json
│   └── bench.ps1 / bench.sh    # Runs the reproducible latency & memory benchmark
├── src/
│   ├── main/java/com/catalogsearch/
│   │   ├── Main.java                       # CLI entry point & flags
│   │   ├── model/                          # Immutable records (Product, SearchQuery, SearchResult, IndexStats, ImportReport)
│   │   ├── analysis/                       # TextAnalyzer interface & StandardTextAnalyzer
│   │   ├── index/                          # Field enum, Posting, InvertedIndex, ProductValidator
│   │   ├── ranking/                        # Ranker interface, ScoreResult, Bm25FieldRanker, TfidfRanker
│   │   ├── service/                        # CatalogSearchService (bounded Top-K min-heap), SortBy, SortOrder
│   │   ├── storage/                        # Append-only NDJSON WriteAheadLog (replay + compaction)
│   │   ├── io/                             # Strict RFC 8259 Json codec, ProductCodec, RFC 4180 CsvProductParser
│   │   └── http/                           # CatalogHttpServer (com.sun.net.httpserver.HttpServer) & ApiException
│   ├── test/java/com/catalogsearch/        # 35 zero-dependency unit, WAL, concurrency, and HTTP tests
│   └── bench/java/com/catalogsearch/       # Dense (10k) + Zipfian (50k / 25k+ terms) benchmark utility
├── .github/workflows/ci.yml                # Automated build & test workflow on every push/PR
└── README.md
```

### Separation of Concerns

- **Analysis (`com.catalogsearch.analysis`)**: Normalizes text identically at index time and query time via Unicode NFKD decomposition, diacritic stripping, locale-independent lowercasing (`Locale.ROOT`), splitting on non-ASCII-alphanumeric characters (preserving model numbers such as `4k`, `xm5`, `100w`), and stop-word removal.
- **Inverted Index (`com.catalogsearch.index`)**: Maps each normalized term to a posting map (`docId -> Posting`) storing per-field term frequencies (`name`, `brand`, `category`, `description`). Maintains a reverse document-to-terms map (`docTerms`) and per-field token length totals so `add`, `update`, and `remove` run incrementally in O(terms in document) and prune empty term entries — never rebuilding the full index per query.
- **Ranking (`com.catalogsearch.ranking`)**: Scores candidate documents returned from the inverted index using the pluggable `Ranker` strategy (`Bm25FieldRanker` by default, or `TfidfRanker` via `--ranker tfidf`).
- **Service (`com.catalogsearch.service`)**: Coordinates validation, candidate gathering, structured filtering, ranking, **bounded Top-K min-heap selection** (`O(M log K)` time, `O(K)` memory instead of sorting all `M` candidates), deterministic tie-breaking, pagination, bulk import reporting, and runtime metrics.
- **Durability (`com.catalogsearch.storage`)**: Optional append-only NDJSON **Write-Ahead Log (WAL)** recording `ADD`, `UPDATE`, `DELETE`, and `REPLACE` mutations *before* updating memory (with configurable `fsync`). Replays cleanly on startup, skips truncated/corrupt tail records left by mid-write crashes, and supports atomic log compaction via `POST /api/v1/wal/compact`.
- **HTTP Layer (`com.catalogsearch.http`)**: Thin REST adapter over `CatalogSearchService` using the JDK's `HttpServer` with a bounded worker thread pool, `X-Request-Id` headers, strict parameter validation, and structured JSON error responses.

### Concurrency Model

- `InvertedIndex` guards all reads and writes with a `ReentrantReadWriteLock`:
  - **Searches, product lookups, and stats** acquire the **shared read lock**, allowing multiple queries to execute concurrently against a consistent snapshot.
  - **Adds, updates, deletes, and bulk replaces** acquire the **exclusive write lock**, updating postings, reverse term sets, facet keys, and running field-length sums atomically.
- Service counters (`totalSearches`, `totalMutations`) use `LongAdder` to minimize contention.
- `CatalogHttpServer` serves requests using `Executors.newFixedThreadPool(threads)` (default: CPU count, minimum 4).

---

## Ranking Method

### Default: Weighted-Field BM25F (`Bm25FieldRanker`)

Searchable text fields and default weights:

| Field         | Default Weight (`w_f`) | Rationale |
|---------------|------------------------|-----------|
| `name`        | `3.0`                  | Strongest signal of product identity |
| `brand`       | `2.0`                  | Exact brand intent (e.g. `soundwave`) |
| `category`    | `1.5`                  | Product type grouping (e.g. `audio`) |
| `description` | `1.0`                  | Supporting detail and attributes |

Default parameters: `k1 = 1.2`, `b = 0.75`.

For each unique analyzed query term `t` and candidate document `d`:

```text
B_f(d)       = (1 - b) + b * (|f_d| / avgdl_f)     (1.0 if avgdl_f == 0)
tf_hat(t, d) = sum_f ( w_f * tf(t, f_d) / B_f(d) )
IDF(t)       = ln( 1 + (N - df(t) + 0.5) / (df(t) + 0.5) )
score(t, d)  = IDF(t) * ( tf_hat(t, d) * (k1 + 1) ) / ( tf_hat(t, d) + k1 )
score(q, d)  = sum_{t in unique(q)} score(t, d)
```

Key properties:
- **BM25F field saturation**: Weighted normalized frequencies are summed *before* saturation, preventing repeated mentions in a long description from overwhelming a single match in the product name.
- **Non-negative IDF**: The Lucene-style `ln(1 + ...)` formulation ensures very common terms never produce negative scores.
- **Unique query terms**: Repeated words in a query are deduplicated in first-seen order.
- **OR semantics**: Any product matching at least one non-stop-word query term is a candidate; products matching multiple high-IDF terms naturally score higher.
- **Stop-word-only queries**: Queries such as `q=the and of` return `0` hits with an explanatory `message` instead of dumping the full catalog. An *empty* query (`q=` or omitted) enters browse mode and returns filtered products with `score: 0.0`.
- **Explainability**: Pass `explain=true` on `/api/v1/search` to receive per-term and per-field score breakdowns.

### Alternative: Sublinear TF-IDF (`TfidfRanker`)

Start the server with `--ranker tfidf` to switch to a classic sublinear TF-IDF baseline:

```text
IDF(t)   = ln((N + 1) / (df(t) + 1)) + 1
tf_w     = sum_f ( w_f * (1 + ln(tf(t, f_d))) )    for tf(t, f_d) > 0
score(d) = sum_t ( tf_w(t, d) * IDF(t) )
```

### Deterministic Tie-Breaking

Scores equal within `1e-9` (after 6-decimal rounding for response consistency) are broken deterministically:

- `sort=relevance` (default `order=desc`): `score`, then `rating DESC`, then `price ASC`, then `id ASC`.
- `sort=price` (default `order=asc`): `price`, then `rating DESC`, then `score DESC`, then `id ASC`.
- `sort=rating` (default `order=desc`): `rating`, then `score DESC`, then `price ASC`, then `id ASC`.

---

## Dataset Format

### JSON Format (`.json`)

A JSON array of product objects (or `{ "products": [...] }`):

```json
[
  {
    "id": "P-1001",
    "name": "Apex Pro Wireless Noise-Canceling Headphones",
    "description": "Over-ear Bluetooth 5.3 wireless headphones with adaptive active noise canceling.",
    "category": "Audio",
    "brand": "SoundWave",
    "price": 19999.00,
    "rating": 4.8
  }
]
```

All prices are denominated in **Indian Rupees (INR / ₹)** and reported with `"currency": "INR"` in `/health`, `/api/v1/stats`, and `/api/v1/search`.

### CSV Format (`.csv`)

RFC 4180 CSV with header row (columns may appear in any order; `description` is optional):

```csv
id,name,description,category,brand,price,rating
P-2001,"Café Pour-Over Coffee Set","Ceramic dripper, glass carafe, and paper filters.","Kitchen","BrewMaster",2499.00,4.6
```

### Validation Rules

- `id`: required non-blank string (max 100 chars)
- `name`: required non-blank string (max 300 chars)
- `description`: optional string (max 5,000 chars, defaults to `""`)
- `category`, `brand`: required non-blank strings (max 120 chars)
- `price`: required finite number `>= 0` and `<= 1,000,000,000`
- `rating`: required finite number in `[0.0, 5.0]`
- Unknown JSON fields are rejected with `400 Bad Request`.
- In `replace` import mode, duplicate IDs keep the first occurrence and are logged in `errors` / `skippedCount`. In `merge` mode, existing IDs are updated in place.

---

## Build, Run, Test, and Benchmark

**Prerequisites:** JDK 17 or newer (`javac` and `java` on `PATH`). No Maven, Gradle, or third-party JARs required.

### Windows (PowerShell)

```powershell
cd product-catalog-search

# Build main, test, and benchmark classes
.\scripts\build.ps1

# Run automated test suite
.\scripts\test.ps1

# Run HTTP server on http://127.0.0.1:8080 with sample_catalog.json
.\scripts\run.ps1

# Optional flags: custom port, CSV dataset, or TF-IDF ranker
.\scripts\run.ps1 -Port 9090 -Data data/sample_catalog.csv -Ranker tfidf

# Run reproducible benchmark (default: 10,000 docs, 500 iterations, 100 warmup)
.\scripts\bench.ps1 -Docs 10000 -Iterations 500 -Warmup 100
```

### Linux / macOS (Bash)

```bash
cd product-catalog-search
./scripts/build.sh
./scripts/test.sh
./scripts/run.sh 8080 data/sample_catalog.json bm25f
./scripts/bench.sh 10000 500 100
```

### Direct CLI Options (`com.catalogsearch.Main`)

All options fall back to environment variables so containers (Render, Railway, Fly.io, Koyeb) configure cleanly:

```text
--host <addr>      Bind address (default: $HOST or 127.0.0.1)
--port <num>       HTTP port (default: $PORT or 8080)
--threads <num>    Worker thread pool size (default: $THREADS or CPU count, min 4)
--data <path>      Initial JSON or CSV catalog file (default: $DATA_FILE)
--wal <path>       Append-only Write-Ahead Log file path (default: $WAL_FILE, optional)
--wal-sync <bool>  Fsync WAL on every write (default: $WAL_SYNC or true)
--ranker <name>    Ranking algorithm: bm25f or tfidf (default: $RANKER or bm25f)
--bm25-k1 <val>    BM25F k1 saturation parameter (default: 1.2)
--bm25-b <val>     BM25F b length normalization parameter (default: 0.75)
```

---

## Deploy Online (Docker: Render / Railway / Fly.io / Koyeb)

Netlify only hosts static frontends and short-lived serverless functions, so it cannot run this persistent Java server. Use the included multi-stage [Dockerfile](Dockerfile) (`eclipse-temurin:21-jdk-alpine` builder → `eclipse-temurin:21-jre-alpine` non-root runtime) to deploy **both the REST API and the interactive web UI at one public URL**.

### Local Docker Test

```bash
cd product-catalog-search
docker build -t product-catalog-search .
docker run --rm -p 8080:8080 product-catalog-search
# Open http://localhost:8080
```

### Render (Free Tier)

1. Push the contents of `product-catalog-search/` to a GitHub repository (if it sits inside a larger repo, set **Root Directory** to `product-catalog-search`).
2. On [Render](https://render.com), choose **New → Web Service** (or **New → Blueprint** to auto-read [render.yaml](render.yaml)).
3. Select **Runtime: Docker**, **Plan: Free**, and set **Health Check Path** to `/health`.
4. Render automatically injects `PORT`; the container binds `HOST=0.0.0.0` and loads `data/sample_catalog.json` with `RANKER=bm25f`.
5. Once live, open `https://<your-service>.onrender.com/` for the demo UI and `/api/v1/*` for the REST API. *(Free tier spins down when idle; first request after idle takes a few seconds to wake up.)*

### Railway / Fly.io / Koyeb

- **Railway:** Create a project from your GitHub repo — it auto-detects `Dockerfile`, injects `PORT`, and exposes a public HTTPS URL.
- **Fly.io:** Run `fly launch` inside `product-catalog-search/` (set internal port to `8080`), then `fly deploy`.
- **Koyeb:** Create a Web Service from GitHub, select **Docker**, expose port `8080`, and configure health check path `/health`.

---

## REST API Reference

All endpoints accept and return UTF-8 JSON (except `POST /api/v1/import`, which also accepts raw `text/csv`). Errors share a consistent structure:

```json
{
  "error": {
    "code": "INVALID_ARGUMENT",
    "message": "minPrice must be <= maxPrice",
    "details": {}
  }
}
```

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/` | Interactive live web demo UI (INR `₹` formatting) |
| `GET` | `/health` | Health status, product count, ranker, currency (`INR`), uptime |
| `GET` | `/api/v1/stats` | Index statistics, field weights, search/mutation counts, JVM heap snapshot |
| `GET` | `/api/v1/search` | Search/browse with `q`, `category`, `brand`, `minPrice`, `maxPrice`, `sort`, `order`, `page`, `pageSize`, `explain` |
| `GET` | `/api/v1/products` | Alias for browse/search with the same query parameters |
| `GET` | `/api/v1/products/{id}` | Fetch a single product (`404` if missing) |
| `POST` | `/api/v1/products` | Add a product (`201 Created`, `409` on duplicate ID) |
| `PUT` | `/api/v1/products/{id}` | Update an existing product and reindex (`200 OK`, `404` if missing) |
| `DELETE` | `/api/v1/products/{id}` | Remove a product and prune index postings (`200 OK`, `404` if missing) |
| `POST` | `/api/v1/import?mode=replace\|merge` | Import JSON array, `{mode, products}`, `{mode, csv}`, or raw `text/csv` |
| `POST` | `/api/v1/reload?mode=replace\|merge` | Reload the dataset file passed via `--data` |
| `POST` | `/api/v1/wal/compact` | Atomically compact the Write-Ahead Log to a single live snapshot (`400` if WAL disabled) |

### Example `curl` Commands

```bash
# Health check
curl http://127.0.0.1:8080/health

# Ranked search with score explanation
curl "http://127.0.0.1:8080/api/v1/search?q=wireless+headphones&explain=true"

# Filtered and sorted search with pagination (prices in INR ₹)
curl "http://127.0.0.1:8080/api/v1/search?q=coffee&category=Kitchen&minPrice=5000&maxPrice=50000&sort=price&order=asc&page=1&pageSize=5"

# Add a product
curl -X POST http://127.0.0.1:8080/api/v1/products \
  -H "Content-Type: application/json" \
  -d '{"id":"P-3001","name":"Studio Condenser Microphone","description":"USB-C podcast microphone","category":"Audio","brand":"SoundWave","price":8999.00,"rating":4.7}'

# Update a product
curl -X PUT http://127.0.0.1:8080/api/v1/products/P-3001 \
  -H "Content-Type: application/json" \
  -d '{"id":"P-3001","name":"Studio Dynamic Microphone","description":"XLR broadcast mic","category":"Audio","brand":"SoundWave","price":12499.00,"rating":4.8}'

# Delete a product
curl -X DELETE http://127.0.0.1:8080/api/v1/products/P-3001

# Import CSV (merge mode)
curl -X POST "http://127.0.0.1:8080/api/v1/import?mode=merge" \
  -H "Content-Type: text/csv" \
  --data-binary @data/sample_catalog.csv

# Index & service stats
curl http://127.0.0.1:8080/api/v1/stats

# Reload startup dataset
curl -X POST http://127.0.0.1:8080/api/v1/reload
```

---

## Measured Benchmark Results (Before vs. After Top-K Min-Heap)

Measured on **Java 21.0.13.1 (Microsoft) | Windows 11 10.0 (`amd64`) | 16 CPUs | seed `42` | 100 warmup, 500 timed iterations**.
Memory method: settled JVM heap delta (`System.gc()` + sleep, `totalMemory() - freeMemory()`) after releasing raw input list.

Both runs produced identical candidate counts (`Total hits check`: `876,000` dense, `11,256,880` Zipfian).

### 1. Dense Synthetic Corpus (10,000 products, 90 unique terms, 206,199 postings)

| Metric | BEFORE (Full Sort `O(M log M)`) | AFTER (Top-K Min-Heap `O(M log K)`) | Change |
|---|---:|---:|---:|
| Index build time | `793.88 ms` (`12,596 docs/s`) | `855.66 ms` (`11,687 docs/s`) | — |
| Approx. heap delta | `40.63 MB` (`4.2 KB/doc`) | `40.72 MB` (`4.2 KB/doc`) | — |
| Latency (avg) | `5.922 ms` | **`3.984 ms`** | **−32.7% (`1.49×`)** |
| Latency (p50) | `6.439 ms` | **`4.072 ms`** | **−36.8%** |
| Latency (p95) | `11.061 ms` | **`7.679 ms`** | **−30.6%** |
| Latency (p99) | `13.399 ms` | **`8.747 ms`** | **−34.7%** |
| Latency (min / max) | `1.011 / 16.507 ms` | **`0.799 / 10.503 ms`** | — |
| Throughput (est.) | `168.9 qps` | **`251.0 qps`** | **+48.6%** |

### 2. High-Vocabulary Zipfian Corpus (50,000 products, 25,021 unique terms, 1,151,298 postings, `s = 1.07`)

| Metric | BEFORE (Full Sort `O(M log M)`) | AFTER (Top-K Min-Heap `O(M log K)`) | Change |
|---|---:|---:|---:|
| Index build time | `2,744.33 ms` (`18,219 docs/s`) | `2,566.45 ms` (`19,482 docs/s`) | — |
| Approx. heap delta | `228.70 MB` (`4.7 KB/doc`) | `229.08 MB` (`4.7 KB/doc`) | — |
| Latency (avg) | `55.729 ms` | **`28.838 ms`** | **−48.3% (`1.93×`)** |
| Latency (p50) | `30.536 ms` | **`23.181 ms`** | **−24.1%** |
| Latency (p95) | `150.905 ms` | **`67.309 ms`** | **−55.4% (`2.24×`)** |
| Latency (p99) | `167.036 ms` | **`81.057 ms`** | **−51.5% (`2.06×`)** |
| Latency (min / max) | `0.089 / 207.919 ms` | **`0.096 / 97.845 ms`** | — |
| Throughput (est.) | `17.9 qps` | **`34.7 qps`** | **+93.9%** |

Reproduce anytime with:
```powershell
.\scripts\bench.ps1 -Mode both -Docs 10000 -ZipfDocs 50000 -Vocab 25000 -Iterations 500 -Warmup 100
```

---

## Verified Example API Session

Captured against the live Render deployment (`https://product-catalog-search.onrender.com`, 48-product INR catalog, BM25F + WAL enabled):

```text
GET /health -> HTTP 200
{"status":"ok","productCount":48,"rankingAlgorithm":"BM25F","currency":"INR","uptimeMs":8115}

GET /api/v1/stats -> HTTP 200
productCount=48, uniqueTerms=753, totalPostings=1087, totalIndexedTokens=1184
categories=["Accessories","Audio","Books","Electronics","Home","Kitchen","Office","Sports"]
memory: usedHeapMb=3.16, maxHeapMb=371.25
wal: {"enabled":true,"path":"/tmp/catalog.wal","entryCount":1,"sizeBytes":13746,"syncOnWrite":true}

GET /api/v1/search?q=wireless+headphones&explain=true&pageSize=2 -> HTTP 200
9 hits in 0.973 ms, currency="INR", #1 P-1001 ("Apex Pro Wireless Noise-Canceling Headphones", price=19999.0, score=6.681272)
  termScores:         {"wireless": 2.827384, "headphones": 3.853889}
  fieldContributions: {"name": 4.79719, "description": 1.884082}
#2 P-1004 ("Travel Hard Case for Headphones", price=1299.0, score=5.959302)

GET /api/v1/search?q=coffee&category=Kitchen&minPrice=5000&maxPrice=50000&sort=price&order=asc -> HTTP 200
2 hits: P-1016 (₹5,499, score=2.990911) -> P-1015 (₹11,999, score=5.314538)
```

---

## Limitations

- **Single-node architecture:** Not distributed/sharded across multiple nodes (uses a single `ReentrantReadWriteLock` for thread safety). Multi-million-SKU scale would require document sharding, scatter-gather query aggregation, and WAND/Block-Max posting skipping.
- **Ephemeral cloud disk:** The Write-Ahead Log (`--wal` / `WAL_FILE`) provides crash durability on persistent disks; on Render's free tier, `/tmp/catalog.wal` resets when the container spins down or redeploys.
- **Lexical matching only:** No stemming (e.g., `running` vs `run`), synonym graphs, fuzzy/typo tolerance, phrase proximity, or semantic embeddings.
- **Built-in JDK `HttpServer`:** Suited for local/modest production loads without external dependencies; no TLS termination, rate limiting, or authentication built in.
