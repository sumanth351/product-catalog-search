package com.catalogsearch;

import com.catalogsearch.model.Product;
import com.catalogsearch.model.SearchQuery;
import com.catalogsearch.model.SearchResult;
import com.catalogsearch.service.CatalogSearchService;
import com.catalogsearch.service.SortBy;
import com.catalogsearch.service.SortOrder;

import java.util.List;

public final class FilterSortPaginationTest {

    private static CatalogSearchService seededService() {
        CatalogSearchService s = new CatalogSearchService();
        s.addProduct(new Product("P1", "Wireless Headphones Pro", "Over-ear audio", "Audio", "SoundWave", 200.0, 4.8));
        s.addProduct(new Product("P2", "Wireless Earbuds Lite", "Compact audio", "Audio", "Nimbus", 50.0, 4.2));
        s.addProduct(new Product("P3", "Wireless Headphones Studio", "Mixing audio", "Audio", "SoundWave", 150.0, 4.6));
        s.addProduct(new Product("P4", "Wireless Mechanical Keyboard", "Tactile switches", "Electronics", "KeyCraft", 150.0, 4.9));
        s.addProduct(new Product("P5", "Wireless Mouse", "Ergonomic", "Electronics", "KeyCraft", 75.0, 4.5));
        return s;
    }

    public static void categoryAndBrandFiltersCaseInsensitive() {
        CatalogSearchService s = seededService();
        SearchResult res = s.search(new SearchQuery("wireless", "audio", "soundwave", null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false));
        List<String> ids = res.hits().stream().map(h -> h.product().id()).toList();
        Assert.assertEquals(2L, res.totalHits(), "Should match 2 SoundWave Audio items");
        Assert.assertTrue(ids.contains("P1") && ids.contains("P3"), "Expected P1 and P3");
    }

    public static void priceRangeInclusiveBounds() {
        CatalogSearchService s = seededService();
        SearchResult res = s.search(new SearchQuery("wireless", null, null, 75.0, 150.0, SortBy.PRICE, SortOrder.ASC, 1, 10, false));
        List<String> ids = res.hits().stream().map(h -> h.product().id()).toList();
        Assert.assertEquals(List.of("P5", "P4", "P3"), ids,
                "Inclusive price range [75, 150] sorted by price ASC, ties broken by rating DESC (P4 4.9 > P3 4.6)");
    }

    public static void sortingByPriceAndRating() {
        CatalogSearchService s = seededService();
        SearchResult byPriceDesc = s.search(new SearchQuery("wireless", null, null, null, null, SortBy.PRICE, SortOrder.DESC, 1, 10, false));
        Assert.assertEquals("P1", byPriceDesc.hits().get(0).product().id(), "Highest price first");
        Assert.assertEquals("P2", byPriceDesc.hits().get(4).product().id(), "Lowest price last");

        SearchResult byRatingDesc = s.search(new SearchQuery("wireless", null, null, null, null, SortBy.RATING, SortOrder.DESC, 1, 10, false));
        Assert.assertEquals("P4", byRatingDesc.hits().get(0).product().id(), "Highest rating (4.9) first");
        Assert.assertEquals("P2", byRatingDesc.hits().get(4).product().id(), "Lowest rating (4.2) last");

        SearchResult byRatingAsc = s.search(new SearchQuery("wireless", null, null, null, null, SortBy.RATING, SortOrder.ASC, 1, 10, false));
        Assert.assertEquals("P2", byRatingAsc.hits().get(0).product().id(), "Lowest rating first for ASC");
    }

    public static void paginationAndOutOfRangePage() {
        CatalogSearchService s = seededService();
        SearchResult page1 = s.search(new SearchQuery("wireless", null, null, null, null, SortBy.PRICE, SortOrder.ASC, 1, 2, false));
        Assert.assertEquals(5L, page1.totalHits(), "totalHits should be full result set");
        Assert.assertEquals(3, page1.totalPages(), "ceil(5/2) == 3 pages");
        Assert.assertEquals(List.of("P2", "P5"), page1.hits().stream().map(h -> h.product().id()).toList(), "Page 1 items");

        SearchResult page3 = s.search(new SearchQuery("wireless", null, null, null, null, SortBy.PRICE, SortOrder.ASC, 3, 2, false));
        Assert.assertEquals(List.of("P1"), page3.hits().stream().map(h -> h.product().id()).toList(), "Last partial page");

        SearchResult page9 = s.search(new SearchQuery("wireless", null, null, null, null, SortBy.PRICE, SortOrder.ASC, 9, 2, false));
        Assert.assertEquals(5L, page9.totalHits(), "totalHits still reported on out-of-range page");
        Assert.assertEquals(List.of(), page9.hits(), "Out-of-range page returns empty hits list");
    }

    public static void emptyQueryBrowseMode() {
        CatalogSearchService s = seededService();
        SearchResult res = s.search(new SearchQuery("", "Electronics", null, null, null, SortBy.PRICE, SortOrder.ASC, 1, 10, false));
        Assert.assertEquals(List.of("P5", "P4"), res.hits().stream().map(h -> h.product().id()).toList(),
                "Empty query should browse filtered catalog deterministically");
    }
}
