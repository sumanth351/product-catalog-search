package com.catalogsearch;

import com.catalogsearch.model.Product;
import com.catalogsearch.model.SearchQuery;
import com.catalogsearch.model.SearchResult;
import com.catalogsearch.service.CatalogSearchService;
import com.catalogsearch.service.SortBy;
import com.catalogsearch.service.SortOrder;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

public final class ConcurrencyTest {

    public static void concurrentReadsAndWritesStayConsistent() throws Exception {
        CatalogSearchService service = new CatalogSearchService();
        for (int i = 0; i < 50; i++) {
            service.addProduct(new Product("BASE-" + i, "Wireless Gadget " + i, "Portable audio device", "Audio", "BrandA", 50.0 + i, 4.2));
        }

        int workers = 8;
        int opsPerWorker = 100;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<Future<?>> futures = new ArrayList<>();

        for (int w = 0; w < workers; w++) {
            final int workerId = w;
            futures.add(pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < opsPerWorker; i++) {
                        if (workerId % 2 == 0) {
                            SearchResult res = service.search(new SearchQuery(
                                    "wireless audio", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false));
                            Assert.assertTrue(res.totalHits() >= 50, "Base 50 products must always be visible");
                        } else {
                            String id = "TMP-" + workerId + "-" + i;
                            service.addProduct(new Product(id, "Dynamic Headphones " + i, "Limited wireless item", "Audio", "BrandB", 100.0, 4.5));
                            service.updateProduct(new Product(id, "Updated Speaker " + i, "Renamed audio item", "Audio", "BrandB", 110.0, 4.7));
                            service.deleteProduct(id);
                        }
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            }));
        }

        start.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdownNow();

        if (failure.get() != null) {
            throw new AssertionError("Concurrent execution failed: " + failure.get().getMessage(), failure.get());
        }

        Assert.assertEquals(50, service.productCount(), "After all temp adds/deletes, exactly 50 base products remain");
        SearchResult checkTmp = service.search(new SearchQuery("renamed speaker", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false));
        Assert.assertEquals(0L, checkTmp.totalHits(), "No deleted temporary product terms may linger in the index");
    }
}
