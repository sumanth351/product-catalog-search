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
 * Reproducible benchmark reporting index build time, query latency
 * (avg, p50, p95, p99, min, max), and approximate heap memory footprint
 * across both:
 * <ul>
 *   <li>{@code dense}: 10k docs with a small 86-term vocabulary (heavy posting lists)</li>
 *   <li>{@code zipfian}: 50k docs with a 25k+ unique-term Zipfian vocabulary (realistic skew)</li>
 * </ul>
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
            "Audio", "Electronics", "Office", "Kitchen", "Sports", "Accessories", "Home", "Books"
    };
    private static final String[] BRANDS = {
            "SoundWave", "NimbusAudio", "VergeTech", "KeyCraft", "Voltix",
            "ErgoNest", "BrewMaster", "HearthWare", "TerraRun", "PackRight",
            "AuraHome", "IronPulse", "PressForge"
    };

    private static final String[] ZIPF_HEAD_WORDS = {
            "wireless", "pro", "portable", "compact", "bluetooth", "usb", "smart",
            "steel", "ergonomic", "fast", "studio", "premium", "battery", "display",
            "audio", "gaming", "office", "home", "kitchen", "travel"
    };

    public static void main(String[] args) throws InterruptedException {
        int denseDocs = 10_000;
        int zipfDocs = 50_000;
        int vocabSize = 25_000;
        int iterations = 500;
        int warmup = 100;
        long seed = 42L;
        String mode = "both";
        String label = System.getProperty("bench.label", "");

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--docs" -> denseDocs = Integer.parseInt(args[++i]);
                case "--zipf-docs" -> zipfDocs = Integer.parseInt(args[++i]);
                case "--vocab" -> vocabSize = Integer.parseInt(args[++i]);
                case "--iterations" -> iterations = Integer.parseInt(args[++i]);
                case "--warmup" -> warmup = Integer.parseInt(args[++i]);
                case "--seed" -> seed = Long.parseLong(args[++i]);
                case "--mode" -> mode = args[++i].trim().toLowerCase();
                case "--label" -> label = args[++i];
                default -> throw new IllegalArgumentException("Unknown flag: " + args[i]);
            }
        }

        System.out.printf("Environment       : Java %s (%s) | %s %s (%s) | %d CPUs%n",
                System.getProperty("java.version"),
                System.getProperty("java.vendor"),
                System.getProperty("os.name"),
                System.getProperty("os.version"),
                System.getProperty("os.arch"),
                Runtime.getRuntime().availableProcessors());
        if (!label.isBlank()) {
            System.out.printf("Run Label         : %s%n", label);
        }
        System.out.printf("Seed              : %d%n", seed);
        System.out.println("Memory method     : Settled JVM heap delta (System.gc() + sleep, totalMemory() - freeMemory()) after releasing input list");

        if (mode.equals("dense") || mode.equals("both")) {
            List<Product> corpus = generateDenseCorpus(denseDocs, seed);
            List<SearchQuery> queries = List.of(
                    new SearchQuery("wireless headphones", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false),
                    new SearchQuery("bluetooth noise canceling", "Audio", null, 2000.0, 30000.0, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false),
                    new SearchQuery("ergonomic keyboard", null, "KeyCraft", null, null, SortBy.PRICE, SortOrder.ASC, 1, 10, false),
                    new SearchQuery("stainless steel espresso", "Kitchen", null, null, null, SortBy.RATING, SortOrder.DESC, 1, 10, false),
                    new SearchQuery("travel", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 20, false)
            );
            runSuite("Dense Synthetic Corpus (86-term vocab)", corpus, queries, warmup, iterations);
        }

        if (mode.equals("zipfian") || mode.equals("both")) {
            String[] vocab = buildVocabulary(vocabSize);
            double[] cdf = buildZipfCdf(vocab.length, 1.07);
            List<Product> corpus = generateZipfianCorpus(zipfDocs, vocab, cdf, seed + 100);
            List<SearchQuery> queries = List.of(
                    new SearchQuery("wireless headphones", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false),
                    new SearchQuery("wireless " + vocab[120], null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false),
                    new SearchQuery(vocab[35] + " " + vocab[250] + " " + vocab[900], null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false),
                    new SearchQuery("portable " + vocab[45], "Electronics", null, 1000.0, 50000.0, SortBy.PRICE, SortOrder.ASC, 1, 10, false),
                    new SearchQuery(vocab[4500] + " " + vocab[12000], null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false),
                    new SearchQuery("studio", null, null, null, null, SortBy.RATING, SortOrder.DESC, 1, 10, false)
            );
            runSuite("High-Vocabulary Zipfian Corpus (" + vocabSize + " target vocab, s=1.07)", corpus, queries, warmup, iterations);
        }
    }

    private static void runSuite(
            String title,
            List<Product> corpus,
            List<SearchQuery> queries,
            int warmup,
            int iterations
    ) throws InterruptedException {
        System.out.println();
        System.out.println("=== " + title + " ===");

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
        System.out.printf("Query mix         : %d distinct queries (%d warmup, %d timed iterations)%n", queries.size(), warmup, iterations);
        System.out.printf("Latency (avg)     : %.3f ms%n", avg);
        System.out.printf("Latency (p50)     : %.3f ms%n", p50);
        System.out.printf("Latency (p95)     : %.3f ms%n", p95);
        System.out.printf("Latency (p99)     : %.3f ms%n", p99);
        System.out.printf("Latency (min/max) : %.3f ms / %.3f ms%n", min, max);
        System.out.printf("Throughput (est.) : %.1f queries/sec%n", 1000.0 / Math.max(0.0001, avg));
        System.out.printf("Total hits check  : %d%n", sink);
    }

    private static List<Product> generateDenseCorpus(int count, long seed) {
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

    private static String[] buildVocabulary(int vocabSize) {
        String[] vocab = new String[vocabSize];
        int idx = 0;
        for (String w : ZIPF_HEAD_WORDS) {
            if (idx < vocabSize) {
                vocab[idx++] = w;
            }
        }
        for (String w : FEATURES) {
            if (idx < vocabSize && !Arrays.asList(ZIPF_HEAD_WORDS).contains(w)) {
                vocab[idx++] = w;
            }
        }
        for (String w : NOUNS) {
            String lower = w.toLowerCase();
            if (idx < vocabSize && !Arrays.asList(vocab).subList(0, idx).contains(lower)) {
                vocab[idx++] = lower;
            }
        }
        // Deterministic realistic-looking catalog tokens (spec codes, model tokens, attributes).
        String[] prefixes = {"spec", "core", "lite", "max", "flex", "aero", "nova", "eco", "volt", "sync"};
        for (; idx < vocabSize; idx++) {
            vocab[idx] = prefixes[idx % prefixes.length] + "t" + idx;
        }
        return vocab;
    }

    private static double[] buildZipfCdf(int vocabSize, double exponent) {
        double[] cdf = new double[vocabSize];
        double total = 0.0;
        for (int i = 0; i < vocabSize; i++) {
            total += 1.0 / Math.pow(i + 1.0, exponent);
            cdf[i] = total;
        }
        for (int i = 0; i < vocabSize; i++) {
            cdf[i] /= total;
        }
        return cdf;
    }

    private static String sampleZipf(Random rng, String[] vocab, double[] cdf) {
        double r = rng.nextDouble();
        int idx = Arrays.binarySearch(cdf, r);
        if (idx < 0) {
            idx = -idx - 1;
        }
        if (idx >= vocab.length) {
            idx = vocab.length - 1;
        }
        return vocab[idx];
    }

    private static List<Product> generateZipfianCorpus(int count, String[] vocab, double[] cdf, long seed) {
        Random rng = new Random(seed);
        List<Product> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String id = "ZSKU-" + i;
            String adj = ADJECTIVES[rng.nextInt(ADJECTIVES.length)];
            String noun = NOUNS[rng.nextInt(NOUNS.length)];
            String rareToken = vocab[i % vocab.length];
            String name = adj + " " + noun + " " + sampleZipf(rng, vocab, cdf) + " " + rareToken;

            StringBuilder desc = new StringBuilder();
            int wordCount = 14 + rng.nextInt(12);
            for (int w = 0; w < wordCount; w++) {
                if (w > 0) {
                    desc.append(' ');
                }
                desc.append(sampleZipf(rng, vocab, cdf));
            }
            desc.append(" ").append(noun.toLowerCase()).append(" ").append(vocab[(i * 7 + 13) % vocab.length]);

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
