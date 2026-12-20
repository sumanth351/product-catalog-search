package com.catalogsearch.storage;

import com.catalogsearch.index.InvertedIndex;
import com.catalogsearch.index.ProductValidator;
import com.catalogsearch.io.Json;
import com.catalogsearch.io.ProductCodec;
import com.catalogsearch.model.Product;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Append-only newline-delimited JSON (NDJSON) Write-Ahead Log providing crash durability
 * for catalog mutations without needing an external database.
 *
 * <p>Supported record operations:
 * <ul>
 *   <li>{@code {"op":"ADD","ts":...,"product":{...}}}</li>
 *   <li>{@code {"op":"UPDATE","ts":...,"product":{...}}}</li>
 *   <li>{@code {"op":"DELETE","ts":...,"id":"..."}}</li>
 *   <li>{@code {"op":"REPLACE","ts":...,"products":[...]}}</li>
 * </ul>
 *
 * <p>Thread safety: all disk writes, replays, and compactions synchronize on this instance's lock.
 * Tail corruption (e.g. a half-written final line from a crash mid-append) is tolerated safely
 * during replay and reported in {@link ReplayReport}.
 */
public final class WriteAheadLog implements AutoCloseable {

    private final Path path;
    private final boolean syncOnWrite;
    private final Object ioLock = new Object();

    private FileChannel channel;
    private long entryCount = 0L;
    private long sizeBytes = 0L;

    public record ReplayReport(int replayedCount, int skippedCorruptCount, List<String> warnings) {
    }

    public record CompactionReport(long previousEntries, long previousSizeBytes, long newSizeBytes, int snapshotProducts) {
    }

    public record WalStatus(boolean enabled, String path, long entryCount, long sizeBytes, boolean syncOnWrite) {
    }

    public WriteAheadLog(Path path) throws IOException {
        this(path, true);
    }

    public WriteAheadLog(Path path, boolean syncOnWrite) throws IOException {
        this.path = path.toAbsolutePath().normalize();
        this.syncOnWrite = syncOnWrite;
        Path parent = this.path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        openChannel();
    }

    public Path path() {
        return path;
    }

    /**
     * Replays all persisted records in order into the target {@link InvertedIndex}.
     * Corrupt tail records are skipped with a warning so recovery survives partial writes.
     */
    public ReplayReport replayInto(InvertedIndex index) throws IOException {
        synchronized (ioLock) {
            if (!Files.exists(path)) {
                return new ReplayReport(0, 0, List.of());
            }
            int replayed = 0;
            int corrupt = 0;
            List<String> warnings = new ArrayList<>();

            try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                String line;
                int lineNumber = 0;
                while ((line = reader.readLine()) != null) {
                    lineNumber++;
                    if (line.isBlank()) {
                        continue;
                    }
                    try {
                        applyRecord(line, index);
                        replayed++;
                    } catch (RuntimeException e) {
                        corrupt++;
                        warnings.add("WAL line " + lineNumber + " skipped (corrupt/invalid): " + e.getMessage());
                    }
                }
            }
            this.entryCount = replayed;
            this.sizeBytes = Files.size(path);
            return new ReplayReport(replayed, corrupt, warnings);
        }
    }

    public void appendAdd(Product product) throws IOException {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("op", "ADD");
        rec.put("ts", System.currentTimeMillis());
        rec.put("product", ProductCodec.toMap(product));
        appendRecord(rec);
    }

    public void appendUpdate(Product product) throws IOException {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("op", "UPDATE");
        rec.put("ts", System.currentTimeMillis());
        rec.put("product", ProductCodec.toMap(product));
        appendRecord(rec);
    }

    public void appendDelete(String id) throws IOException {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("op", "DELETE");
        rec.put("ts", System.currentTimeMillis());
        rec.put("id", id);
        appendRecord(rec);
    }

    public void appendReplace(Collection<Product> products) throws IOException {
        List<Map<String, Object>> serialized = new ArrayList<>(products.size());
        for (Product p : products) {
            serialized.add(ProductCodec.toMap(p));
        }
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("op", "REPLACE");
        rec.put("ts", System.currentTimeMillis());
        rec.put("products", serialized);
        appendRecord(rec);
    }

    /**
     * Atomically compacts the WAL to a single {@code REPLACE} snapshot containing the current live products.
     */
    public CompactionReport compact(Collection<Product> liveProducts) throws IOException {
        synchronized (ioLock) {
            long prevEntries = entryCount;
            long prevBytes = sizeBytes;

            Path tmpPath = path.resolveSibling(path.getFileName().toString() + ".compact.tmp");
            List<Map<String, Object>> serialized = new ArrayList<>(liveProducts.size());
            for (Product p : liveProducts) {
                serialized.add(ProductCodec.toMap(p));
            }
            Map<String, Object> snapshot = new LinkedHashMap<>();
            snapshot.put("op", "REPLACE");
            snapshot.put("ts", System.currentTimeMillis());
            snapshot.put("products", serialized);
            byte[] bytes = (Json.stringify(snapshot) + "\n").getBytes(StandardCharsets.UTF_8);

            try (FileChannel tmpChannel = FileChannel.open(
                    tmpPath,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
            )) {
                writeFully(tmpChannel, bytes);
                tmpChannel.force(true);
            }

            closeChannelQuietly();
            try {
                Files.move(tmpPath, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmpPath, path, StandardCopyOption.REPLACE_EXISTING);
            }
            openChannel();
            this.entryCount = 1L;
            this.sizeBytes = bytes.length;
            return new CompactionReport(prevEntries, prevBytes, bytes.length, liveProducts.size());
        }
    }

    public WalStatus status() {
        synchronized (ioLock) {
            return new WalStatus(true, path.toString(), entryCount, sizeBytes, syncOnWrite);
        }
    }

    @Override
    public void close() throws IOException {
        synchronized (ioLock) {
            if (channel != null && channel.isOpen()) {
                channel.close();
            }
        }
    }

    // ---- Internal helpers ----

    private void appendRecord(Map<String, Object> record) throws IOException {
        byte[] bytes = (Json.stringify(record) + "\n").getBytes(StandardCharsets.UTF_8);
        synchronized (ioLock) {
            if (channel == null || !channel.isOpen()) {
                openChannel();
            }
            writeFully(channel, bytes);
            if (syncOnWrite) {
                channel.force(false);
            }
            entryCount++;
            sizeBytes += bytes.length;
        }
    }

    @SuppressWarnings("unchecked")
    private static void applyRecord(String jsonLine, InvertedIndex index) {
        Object parsed = Json.parse(jsonLine);
        if (!(parsed instanceof Map<?, ?> raw)) {
            throw new IllegalArgumentException("Expected JSON object");
        }
        Map<String, Object> map = (Map<String, Object>) raw;
        Object opObj = map.get("op");
        if (!(opObj instanceof String op)) {
            throw new IllegalArgumentException("Missing string field 'op'");
        }
        switch (op) {
            case "ADD", "UPDATE" -> {
                Product p = ProductValidator.validateAndNormalize(ProductCodec.productFromObject(map.get("product"), null));
                index.upsert(p);
            }
            case "DELETE" -> {
                Object idObj = map.get("id");
                if (!(idObj instanceof String id) || id.isBlank()) {
                    throw new IllegalArgumentException("DELETE record missing non-blank 'id'");
                }
                index.remove(id.trim());
            }
            case "REPLACE" -> {
                ProductCodec.ParsedBatch batch = ProductCodec.parseProductList(Map.of("products", map.get("products")));
                List<Product> valid = new ArrayList<>(batch.products().size());
                for (Product p : batch.products()) {
                    valid.add(ProductValidator.validateAndNormalize(p));
                }
                index.replaceAll(valid);
            }
            default -> throw new IllegalArgumentException("Unknown WAL op '" + op + "'");
        }
    }

    private void openChannel() throws IOException {
        this.channel = FileChannel.open(
                path,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.APPEND
        );
        this.sizeBytes = Files.exists(path) ? Files.size(path) : 0L;
    }

    private void closeChannelQuietly() {
        if (channel != null && channel.isOpen()) {
            try {
                channel.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void writeFully(FileChannel ch, byte[] bytes) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        while (buf.hasRemaining()) {
            ch.write(buf);
        }
    }
}
