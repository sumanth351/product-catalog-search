package com.catalogsearch;

import com.catalogsearch.analysis.StandardTextAnalyzer;
import com.catalogsearch.index.InvertedIndex;
import com.catalogsearch.model.IndexStats;
import com.catalogsearch.model.Product;
import com.catalogsearch.model.SearchQuery;
import com.catalogsearch.model.SearchResult;
import com.catalogsearch.ranking.Bm25FieldRanker;
import com.catalogsearch.service.CatalogSearchService;
import com.catalogsearch.service.SortBy;
import com.catalogsearch.service.SortOrder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Reproducible synthetic benchmark measuring index build time, query latency
 * (avg, p50, p95, p99, min, max), and approximate heap memory footprint.
 */
public final class SearchBenchmark {

    private static final String[] ADJECTIVES = {
            "Wireless", "Portable", "Ergonomic", "Compact", "Pro", "Ultra",
            "Silent", "Smart", "Durable", "Lightweight", "Studio", "Premium"
    };
    private static final String[] NOUNS = {
            "Headphones", "Earbuds", "Speaker", "Keyboard", "Mouse", "Monitor",
            "Laptop", "Charger", "Desk", "Chair", "Lamp", "Kettle", "Grinder",
            "Espresso", "Bottle", "Backpack", "Knife", "Shoes", "Mat", "Cable"
    };
    private static final String[] FEATURES = {
            "bluetooth", "noise", "canceling", "battery", "fast", "charging",
            "usb", "stainless", "steel", "adjustable", "lumbar", "support",
            "waterproof", "mechanical", "tactile", "insulated", "breathable",
            "precision", "temperature", "control", "color", "accuracy", "office",
            "travel", "gaming", "mixing", "hiking", "home", "kitchen", "compact"
    };
    private static final String[] CATEGORIES = {
            "Audio", "Electronics", "Office", "Kitchen", "Sports", "Accessories", "Home"
    };
    private static final String[] BRANDS = {
            "SoundWave", "NimbusAudio", "VergeTech", "KeyCraft", "Voltix",
            "ErgoNest", "BrewMaster", "HearthWare", "TerraRun", "PackRight"
    };

    public static void main(String[] args) throws InterruptedException {
        int docs = 10_000;
        int iterations = 500;
        int warmup = 100;
        long seed = 42L;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--docs" -> docs = Integer.parseInt(args[++i]);
                case "--iterations" -> iterations = Integer.parseInt(args[++i]);
                case "--warmup" -> warmup = Integer.parseInt(args[++i]);
                case "--seed" -> seed = Long.parseLong(args[++i]);
                default -> throw new IllegalArgumentException("Unknown flag: " + args[i]);
            }
        }

        List<Product> corpus = generateCorpus(docs, seed);

        // Approximate memory measurement method: force GC before and after building index.
        long memBefore = settledUsedHeapBytes();

        InvertedIndex index = new InvertedIndex(new StandardTextAnalyzer());
        CatalogSearchService service = new CatalogSearchService(index, new Bm25FieldRanker());

        long buildStart = System.nanoTime();
        index.replaceAll(corpus);
        double buildMs = (System.nanoTime() - buildStart) / 1_000_000.0;

        // Release raw list reference to measure retained index + stored products footprint.
        corpus = null;
        long memAfter = settledUsedHeapBytes();
        long approxDeltaBytes = Math.max(0L, memAfter - memBefore);

        IndexStats stats = service.stats();

        List<SearchQuery> queries = List.of(
                new SearchQuery("wireless headphones", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false),
                new SearchQuery("bluetooth noise canceling", "Audio", null, 2000.0, 30000.0, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false),
                new SearchQuery("ergonomic keyboard", null, "KeyCraft", null, null, SortBy.PRICE, SortOrder.ASC, 1, 10, false),
                new SearchQuery("stainless steel espresso", "Kitchen", null, null, null, SortBy.RATING, SortOrder.DESC, 1, 10, false),
                new SearchQuery("travel", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 20, false)
        );

        // Warmup JVM JIT before timing.
        long sink = 0;
        for (int i = 0; i < warmup; i++) {
            sink += service.search(queries.get(i % queries.size())).totalHits();
        }

        double[] latenciesMs = new double[iterations];
        for (int i = 0; i < iterations; i++) {
            SearchQuery q = queries.get(i % queries.size());
            long t0 = System.nanoTime();
            SearchResult res = service.search(q);
            latenciesMs[i] = (System.nanoTime() - t0) / 1_000_000.0;
            sink += res.totalHits();
        }

        Arrays.sort(latenciesMs);
        double sum = 0.0;
        for (double v : latenciesMs) {
            sum += v;
        }
        double avg = sum / iterations;
        double min = latenciesMs[0];
        double max = latenciesMs[iterations - 1];
        double p50 = percentile(latenciesMs, 50.0);
        double p95 = percentile(latenciesMs, 95.0);
        double p99 = percentile(latenciesMs, 99.0);

        System.out.println("=== Product Catalog Search Benchmark ===");
        System.out.printf("Environment       : Java %s (%s) | %s %s (%s) | %d CPUs%n",
                System.getProperty("java.version"),
                System.getProperty("java.vendor"),
                System.getProperty("os.name"),
                System.getProperty("os.version"),
                System.getProperty("os.arch"),
                Runtime.getRuntime().availableProcessors());
        System.out.printf("Seed              : %d%n", seed);
        System.out.printf("Corpus size       : %d products%n", stats.productCount());
        System.out.printf("Unique terms      : %d%n", stats.uniqueTerms());
        System.out.printf("Total postings    : %d%n", stats.totalPostings());
        System.out.printf("Total tokens      : %d%n", stats.totalIndexedTokens());
        System.out.printf("Index build time  : %.2f ms (%.0f docs/sec)%n", buildMs, stats.productCount() / (buildMs / 1000.0));
        System.out.printf("Approx heap delta : %.2f MB (%.1f KB/doc) [before=%.2f MB, after=%.2f MB]%n",
                toMb(approxDeltaBytes),
                (approxDeltaBytes / 1024.0) / Math.max(1, stats.productCount()),
                toMb(memBefore),
                toMb(memAfter));
        System.out.println("Memory method     : Settled JVM heap delta (System.gc() + sleep, totalMemory() - freeMemory()) after releasing input list");
        System.out.printf("Query mix         : %d distinct queries (%d warmup, %d timed iterations)%n", queries.size(), warmup, iterations);
        System.out.printf("Latency (avg)     : %.3f ms%n", avg);
        System.out.printf("Latency (p50)     : %.3f ms%n", p50);
        System.out.printf("Latency (p95)     : %.3f ms%n", p95);
        System.out.printf("Latency (p99)     : %.3f ms%n", p99);
        System.out.printf("Latency (min/max) : %.3f ms / %.3f ms%n", min, max);
        System.out.printf("Throughput (est.) : %.1f queries/sec%n", 1000.0 / Math.max(0.0001, avg));
        System.out.printf("Total hits check  : %d%n", sink);
    }

    private static List<Product> generateCorpus(int count, long seed) {
        Random rng = new Random(seed);
        List<Product> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String id = "SKU-" + i;
            String adj = ADJECTIVES[rng.nextInt(ADJECTIVES.length)];
            String noun = NOUNS[rng.nextInt(NOUNS.length)];
            String name = adj + " " + noun + " Series " + (1 + rng.nextInt(9));

            StringBuilder desc = new StringBuilder();
            int wordCount = 12 + rng.nextInt(14);
            for (int w = 0; w < wordCount; w++) {
                if (w > 0) {
                    desc.append(' ');
                }
                desc.append(FEATURES[rng.nextInt(FEATURES.length)]);
            }
            desc.append(" with ").append(noun.toLowerCase()).append(" design.");

            String category = CATEGORIES[rng.nextInt(CATEGORIES.length)];
            String brand = BRANDS[rng.nextInt(BRANDS.length)];
            double price = Math.round((299.0 + rng.nextDouble() * 99700.0) * 100.0) / 100.0;
            double rating = Math.round((2.5 + rng.nextDouble() * 2.5) * 10.0) / 10.0;
            list.add(new Product(id, name, desc.toString(), category, brand, price, rating));
        }
        return list;
    }

    private static double percentile(double[] sorted, double p) {
        if (sorted.length == 0) {
            return 0.0;
        }
        int idx = (int) Math.ceil((p / 100.0) * sorted.length) - 1;
        idx = Math.max(0, Math.min(sorted.length - 1, idx));
        return sorted[idx];
    }

    private static long settledUsedHeapBytes() throws InterruptedException {
        Runtime rt = Runtime.getRuntime();
        System.gc();
        Thread.sleep(50);
        System.gc();
        Thread.sleep(50);
        return rt.totalMemory() - rt.freeMemory();
    }

    private static double toMb(long bytes) {
        return bytes / (1024.0 * 1024.0);
    }
}
