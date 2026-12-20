package com.catalogsearch;

import com.catalogsearch.model.Product;
import com.catalogsearch.model.SearchQuery;
import com.catalogsearch.model.SearchResult;
import com.catalogsearch.service.CatalogSearchService;
import com.catalogsearch.service.SortBy;
import com.catalogsearch.service.SortOrder;

public final class CrudLifecycleTest {

    public static void addDuplicateRejected() {
        CatalogSearchService s = new CatalogSearchService();
        Assert.assertTrue(s.addProduct(new Product("DUP-1", "Kettle", "Steel kettle", "Kitchen", "Brew", 50.0, 4.5)), "First add succeeds");
        Assert.assertFalse(s.addProduct(new Product("DUP-1", "Other Kettle", "Glass", "Kitchen", "Brew", 70.0, 4.0)), "Duplicate ID rejected");
        Assert.assertEquals(1, s.productCount(), "Catalog still has 1 product");
        Assert.assertEquals("Kettle", s.getProduct("DUP-1").orElseThrow().name(), "Original product untouched");
    }

    public static void updateReindexesChangedFieldsAndRemovesOldTerms() {
        CatalogSearchService s = new CatalogSearchService();
        s.addProduct(new Product("U-1", "Copper Teapot", "Whistling stovetop kettle", "Kitchen", "OldBrand", 45.0, 4.2));

        Assert.assertEquals(1L, query(s, "teapot").totalHits(), "Initially matches 'teapot'");
        Assert.assertEquals(1L, query(s, "oldbrand").totalHits(), "Initially matches 'oldbrand'");

        boolean updated = s.updateProduct(new Product("U-1", "Titanium Espresso Brewer", "Portable camp coffee maker", "Outdoor", "NewBrand", 95.0, 4.8));
        Assert.assertTrue(updated, "Update should succeed");

        Assert.assertEquals(0L, query(s, "teapot").totalHits(), "Old term 'teapot' must no longer match");
        Assert.assertEquals(0L, query(s, "oldbrand").totalHits(), "Old brand term must no longer match");
        Assert.assertEquals(1L, query(s, "espresso").totalHits(), "New term 'espresso' must match");
        Assert.assertEquals(1L, query(s, "newbrand").totalHits(), "New brand term must match");

        // Old category filter must not match; new category filter must match.
        SearchResult oldCat = s.search(new SearchQuery("", "Kitchen", null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false));
        SearchResult newCat = s.search(new SearchQuery("", "Outdoor", null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false));
        Assert.assertEquals(0L, oldCat.totalHits(), "Old category facet removed");
        Assert.assertEquals(1L, newCat.totalHits(), "New category facet active");
    }

    public static void deleteRemovesFromSearchAndPrunesStats() {
        CatalogSearchService s = new CatalogSearchService();
        s.addProduct(new Product("D-1", "Rare Accordion", "Unique bellows instrument", "Music", "ReedCo", 400.0, 4.6));
        s.addProduct(new Product("D-2", "Electric Guitar", "Solid body guitar", "Music", "StringCo", 600.0, 4.8));

        int termsBefore = s.stats().uniqueTerms();
        Assert.assertEquals(1L, query(s, "accordion").totalHits(), "Accordion found before delete");

        Assert.assertTrue(s.deleteProduct("D-1").isPresent(), "Delete should return removed product");
        Assert.assertEquals(0L, query(s, "accordion").totalHits(), "Deleted product must no longer appear in search");
        Assert.assertTrue(s.getProduct("D-1").isEmpty(), "Deleted product absent from getProduct");
        Assert.assertEquals(1, s.productCount(), "Product count decremented");
        Assert.assertTrue(s.stats().uniqueTerms() < termsBefore, "Orphaned term postings must be pruned");
    }

    public static void updateAndDeleteMissingReturnFalseOrEmpty() {
        CatalogSearchService s = new CatalogSearchService();
        Assert.assertFalse(s.updateProduct(new Product("NOPE", "Ghost", "", "Misc", "None", 1.0, 1.0)), "Update missing returns false");
        Assert.assertTrue(s.deleteProduct("NOPE").isEmpty(), "Delete missing returns empty");
    }

    private static SearchResult query(CatalogSearchService s, String q) {
        return s.search(new SearchQuery(q, null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false));
    }
}
