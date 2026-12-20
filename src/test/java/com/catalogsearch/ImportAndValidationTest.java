package com.catalogsearch;

import com.catalogsearch.io.CsvProductParser;
import com.catalogsearch.io.Json;
import com.catalogsearch.io.ProductCodec;
import com.catalogsearch.model.ImportReport;
import com.catalogsearch.model.Product;
import com.catalogsearch.model.SearchQuery;
import com.catalogsearch.service.CatalogSearchService;
import com.catalogsearch.service.SortBy;
import com.catalogsearch.service.SortOrder;

public final class ImportAndValidationTest {

    public static void jsonImportReplaceAndMergeModes() {
        CatalogSearchService s = new CatalogSearchService();
        String json1 = """
                [
                  {"id":"1","name":"Alpha Laptop","description":"Fast","category":"Electronics","brand":"Acme","price":999,"rating":4.5},
                  {"id":"1","name":"Duplicate Alpha","description":"Dup","category":"Electronics","brand":"Acme","price":888,"rating":4.0},
                  {"id":"2","name":"Beta Monitor","description":"4K IPS","category":"Electronics","brand":"Acme","price":399,"rating":4.7}
                ]
                """;
        ProductCodec.ParsedBatch batch1 = ProductCodec.parseProductList(Json.parse(json1));
        ImportReport r1 = s.importProducts("json", "replace", batch1.products(), batch1.errors());
        Assert.assertEquals(2, r1.addedCount(), "Two unique products added");
        Assert.assertEquals(1, r1.skippedCount(), "Duplicate ID skipped in replace mode");
        Assert.assertEquals(2, r1.totalProductsAfter(), "Total products after replace");
        Assert.assertEquals("Alpha Laptop", s.getProduct("1").orElseThrow().name(), "First occurrence kept on duplicate");

        String json2 = """
                [
                  {"id":"2","name":"Beta Monitor Pro","description":"OLED","category":"Electronics","brand":"Acme","price":599,"rating":4.9},
                  {"id":"3","name":"Gamma Mouse","description":"Wireless","category":"Electronics","brand":"Acme","price":49,"rating":4.4}
                ]
                """;
        ProductCodec.ParsedBatch batch2 = ProductCodec.parseProductList(Json.parse(json2));
        ImportReport r2 = s.importProducts("json", "merge", batch2.products(), batch2.errors());
        Assert.assertEquals(1, r2.addedCount(), "One new product added in merge mode");
        Assert.assertEquals(1, r2.updatedCount(), "One existing product updated in merge mode");
        Assert.assertEquals(3, r2.totalProductsAfter(), "Total products after merge");
        Assert.assertEquals("Beta Monitor Pro", s.getProduct("2").orElseThrow().name(), "Merged product updated");
    }

    public static void csvImportWithQuotesAndUnicode() {
        String csv = """
                id,name,description,category,brand,price,rating
                C-1,"Café ""Roast"" Brewer","Smooth, rich drip coffee",Kitchen,BrewMaster,79.95,4.6
                C-2,"Bad Price Item","Oops",Kitchen,BrewMaster,not-a-number,4.0
                C-3,"Steel Kettle","Fast boil",Kitchen,BrewMaster,45,4.3
                """;
        ProductCodec.ParsedBatch batch = CsvProductParser.parse(csv);
        Assert.assertEquals(2, batch.products().size(), "Two valid rows parsed");
        Assert.assertEquals(1, batch.errors().size(), "One malformed CSV row reported");
        Assert.assertEquals("Café \"Roast\" Brewer", batch.products().get(0).name(), "Escaped quotes decoded properly");

        CatalogSearchService s = new CatalogSearchService();
        ImportReport report = s.importProducts("csv", "replace", batch.products(), batch.errors());
        Assert.assertEquals(2, report.addedCount(), "Valid CSV rows imported");
        Assert.assertEquals(1, report.failedCount(), "Malformed row counted as failed");
        Assert.assertEquals(1L, s.search(new SearchQuery("cafe", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false)).totalHits(),
                "Diacritic-folded café should match 'cafe'");
    }

    public static void malformedJsonAndCsvReported() {
        Assert.assertThrows(Json.JsonParseException.class, () -> Json.parse("{broken json"), "Malformed JSON must fail");
        Assert.assertThrows(IllegalArgumentException.class, () -> CsvProductParser.parse("id,name\n1,OnlyTwoCols"), "Missing required CSV headers must fail");
        Assert.assertThrows(IllegalArgumentException.class, () -> CsvProductParser.parse("id,name,category,brand,price,rating\n1,\"unterminated"), "Unterminated quote must fail");
    }

    public static void invalidProductFieldsRejected() {
        CatalogSearchService s = new CatalogSearchService();
        Assert.assertThrows(IllegalArgumentException.class,
                () -> s.addProduct(new Product("", "Name", "Desc", "Cat", "Brand", 10.0, 4.0)),
                "Blank ID rejected");
        Assert.assertThrows(IllegalArgumentException.class,
                () -> s.addProduct(new Product("X1", "Name", "Desc", "Cat", "Brand", -5.0, 4.0)),
                "Negative price rejected");
        Assert.assertThrows(IllegalArgumentException.class,
                () -> s.addProduct(new Product("X2", "Name", "Desc", "Cat", "Brand", 10.0, 5.5)),
                "Rating > 5 rejected");
        Assert.assertThrows(IllegalArgumentException.class,
                () -> s.addProduct(new Product("X3", "Name", "Desc", "Cat", "Brand", Double.NaN, 4.0)),
                "NaN price rejected");
    }

    public static void invalidQueryRangesRejected() {
        CatalogSearchService s = new CatalogSearchService();
        Assert.assertThrows(IllegalArgumentException.class,
                () -> s.search(new SearchQuery("a", null, null, 200.0, 100.0, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false)),
                "minPrice > maxPrice rejected");
        Assert.assertThrows(IllegalArgumentException.class,
                () -> s.search(new SearchQuery("a", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 0, 10, false)),
                "page < 1 rejected");
        Assert.assertThrows(IllegalArgumentException.class,
                () -> s.search(new SearchQuery("a", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 101, false)),
                "pageSize > 100 rejected");
        Assert.assertThrows(IllegalArgumentException.class,
                () -> SortBy.parse("popularity"),
                "Unknown sort rejected");
    }
}
