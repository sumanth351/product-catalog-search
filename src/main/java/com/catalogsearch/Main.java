package com.catalogsearch;

import com.catalogsearch.analysis.StandardTextAnalyzer;
import com.catalogsearch.http.CatalogHttpServer;
import com.catalogsearch.index.InvertedIndex;
import com.catalogsearch.model.ImportReport;
import com.catalogsearch.ranking.Bm25FieldRanker;
import com.catalogsearch.ranking.Ranker;
import com.catalogsearch.ranking.TfidfRanker;
import com.catalogsearch.service.CatalogSearchService;
import com.catalogsearch.storage.WriteAheadLog;

import java.nio.file.Path;
import java.util.Locale;

/**
 * CLI entry point for the Product Catalog Search and Ranking HTTP service.
 */
public final class Main {

    public static void main(String[] args) throws Exception {
        String host = envOrDefault("HOST", "127.0.0.1");
        int port = parseEnvInt("PORT", 8080);
        int threads = parseEnvInt("THREADS", Math.max(4, Runtime.getRuntime().availableProcessors()));
        String envData = System.getenv("DATA_FILE");
        Path dataFile = (envData != null && !envData.isBlank()) ? Path.of(envData.trim()) : null;
        String envWal = System.getenv("WAL_FILE");
        Path walFile = (envWal != null && !envWal.isBlank()) ? Path.of(envWal.trim()) : null;
        boolean walSync = Boolean.parseBoolean(envOrDefault("WAL_SYNC", "true"));
        String rankerName = envOrDefault("RANKER", "bm25f").toLowerCase(Locale.ROOT);
        double k1 = Bm25FieldRanker.DEFAULT_K1;
        double b = Bm25FieldRanker.DEFAULT_B;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--host" -> host = requireArg(args, ++i, "--host");
                case "--port" -> port = Integer.parseInt(requireArg(args, ++i, "--port"));
                case "--threads" -> threads = Integer.parseInt(requireArg(args, ++i, "--threads"));
                case "--data" -> dataFile = Path.of(requireArg(args, ++i, "--data"));
                case "--wal" -> walFile = Path.of(requireArg(args, ++i, "--wal"));
                case "--wal-sync" -> walSync = Boolean.parseBoolean(requireArg(args, ++i, "--wal-sync"));
                case "--ranker" -> rankerName = requireArg(args, ++i, "--ranker").toLowerCase(Locale.ROOT);
                case "--bm25-k1" -> k1 = Double.parseDouble(requireArg(args, ++i, "--bm25-k1"));
                case "--bm25-b" -> b = Double.parseDouble(requireArg(args, ++i, "--bm25-b"));
                case "--help", "-h" -> {
                    printUsage();
                    return;
                }
                default -> {
                    System.err.println("Unknown option: " + args[i]);
                    printUsage();
                    System.exit(1);
                }
            }
        }

        Ranker ranker = switch (rankerName) {
            case "bm25f", "bm25" -> new Bm25FieldRanker(k1, b, Bm25FieldRanker.defaultWeights());
            case "tfidf", "tf-idf" -> new TfidfRanker();
            default -> throw new IllegalArgumentException(
                    "Unknown --ranker value '" + rankerName + "'. Allowed: bm25f, tfidf");
        };

        InvertedIndex index = new InvertedIndex(new StandardTextAnalyzer());
        WriteAheadLog wal = walFile != null ? new WriteAheadLog(walFile, walSync) : null;

        int replayed = 0;
        if (wal != null) {
            WriteAheadLog.ReplayReport replay = wal.replayInto(index);
            replayed = replay.replayedCount();
            if (replayed > 0 || replay.skippedCorruptCount() > 0) {
                System.out.printf(
                        "Replayed %d WAL entries from %s (restored=%d products, skippedCorrupt=%d)%n",
                        replayed, wal.path(), index.read(index::docCount), replay.skippedCorruptCount()
                );
                for (String w : replay.warnings()) {
                    System.err.println("  WARN: " + w);
                }
            }
        }

        CatalogSearchService service = new CatalogSearchService(index, ranker, wal);

        // Seed from --data only when no WAL entries were replayed (preserving durable state across restarts).
        if (dataFile != null && replayed == 0) {
            ImportReport report = CatalogHttpServer.loadDatasetFromFile(service, dataFile, "replace");
            System.out.printf(
                    "Loaded %d products from %s in %.2f ms (skipped=%d, failed=%d)%n",
                    report.totalProductsAfter(), dataFile, report.durationMs(),
                    report.skippedCount(), report.failedCount()
            );
            for (String err : report.errors()) {
                System.err.println("  WARN: " + err);
            }
        }

        CatalogHttpServer httpServer = new CatalogHttpServer(service, host, port, threads, dataFile);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("Shutting down Catalog Search Server...");
            httpServer.stop();
            if (wal != null) {
                try {
                    wal.close();
                } catch (Exception ignored) {
                }
            }
        }));
        httpServer.start();
        System.out.printf(
                "Catalog Search Server listening on http://%s:%d (ranker=%s, threads=%d, products=%d, wal=%s)%n",
                host, httpServer.port(), ranker.name(), threads, service.productCount(),
                wal == null ? "disabled" : wal.path()
        );
    }

    private static String envOrDefault(String name, String defaultValue) {
        String val = System.getenv(name);
        return (val == null || val.isBlank()) ? defaultValue : val.trim();
    }

    private static int parseEnvInt(String name, int defaultValue) {
        String val = System.getenv(name);
        if (val == null || val.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(val.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Environment variable " + name + " must be an integer, got '" + val + "'");
        }
    }

    private static String requireArg(String[] args, int index, String flag) {
        if (index >= args.length) {
            throw new IllegalArgumentException("Missing value for flag " + flag);
        }
        return args[index];
    }

    private static void printUsage() {
        System.out.println("""
                Usage: java -cp out/main com.catalogsearch.Main [options]

                Options:
                  --host <addr>      Bind address (default: $HOST or 127.0.0.1)
                  --port <num>       HTTP port (default: $PORT or 8080)
                  --threads <num>    Worker thread pool size (default: $THREADS or CPU count, min 4)
                  --data <path>      Initial JSON or CSV catalog file (default: $DATA_FILE)
                  --wal <path>       Append-only Write-Ahead Log file path (default: $WAL_FILE, optional)
                  --wal-sync <bool>  Fsync WAL on every write (default: $WAL_SYNC or true)
                  --ranker <name>    Ranking algorithm: bm25f or tfidf (default: $RANKER or bm25f)
                  --bm25-k1 <val>    BM25F k1 saturation parameter (default: 1.2)
                  --bm25-b <val>     BM25F b length normalization parameter (default: 0.75)
                  --help             Show this message
                """);
    }
}
