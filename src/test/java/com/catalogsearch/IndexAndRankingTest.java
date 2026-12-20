package com.catalogsearch;

import com.catalogsearch.analysis.StandardTextAnalyzer;
import com.catalogsearch.index.InvertedIndex;
import com.catalogsearch.model.IndexStats;
import com.catalogsearch.model.Product;
import com.catalogsearch.model.SearchQuery;
import com.catalogsearch.model.SearchResult;
import com.catalogsearch.ranking.Bm25FieldRanker;
import com.catalogsearch.ranking.TfidfRanker;
import com.catalogsearch.service.CatalogSearchService;
import com.catalogsearch.service.SortBy;
import com.catalogsearch.service.SortOrder;

import java.util.List;

public final class IndexAndRankingTest {

    public static void indexConstructionStats() {
        CatalogSearchService service = new CatalogSearchService();
        service.addProduct(new Product("1", "Wireless Headphones", "Bluetooth audio", "Audio", "SoundWave", 100.0, 4.5));
        service.addProduct(new Product("2", "Gaming Keyboard", "Mechanical RGB wireless keyboard", "Electronics", "KeyCraft", 120.0, 4.7));

        IndexStats stats = service.stats();
        Assert.assertEquals(2, stats.productCount(), "Doc count should be 2");
        Assert.assertTrue(stats.uniqueTerms() >= 8, "Should index unique normalized terms");
        Assert.assertTrue(stats.totalPostings() >= stats.uniqueTerms(), "Total postings >= unique terms");
        Assert.assertEquals("BM25F", stats.rankingAlgorithm(), "Default ranker should be BM25F");
    }

    public static void fieldWeightPrefersNameOverDescription() {
        CatalogSearchService service = new CatalogSearchService();
        service.addProduct(new Product(
                "desc-only",
                "Travel Hard Case",
                "Protective EVA shell made for headphones and cables.",
                "Accessories",
                "PackRight",
                25.0,
                4.9
        ));
        service.addProduct(new Product(
                "name-match",
                "Studio Monitor Headphones",
                "Closed-back acoustic shell with detachable cable.",
                "Audio",
                "SoundWave",
                129.0,
                4.5
        ));

        SearchResult res = service.search(defaultQuery("headphones"));
        Assert.assertEquals(2L, res.totalHits(), "Both docs match 'headphones'");
        Assert.assertEquals("name-match", res.hits().get(0).product().id(),
                "Name match (weight 3.0) must outrank description-only match (weight 1.0) despite lower rating");
        Assert.assertGreater(res.hits().get(0).score(), res.hits().get(1).score(),
                "Name match score must exceed description match score");
    }

    public static void rareTermIdfBeatsCommonTerm() {
        CatalogSearchService service = new CatalogSearchService();
        service.addProduct(new Product("d1", "Wireless Device Alpha", "Standard gadget", "Tech", "Acme", 50.0, 4.0));
        service.addProduct(new Product("d2", "Wireless Device Beta", "Standard gadget", "Tech", "Acme", 50.0, 4.0));
        service.addProduct(new Product("d3", "Wireless Device Gamma", "Standard gadget", "Tech", "Acme", 50.0, 4.0));
        service.addProduct(new Product("d4", "Titanium Tourbillon Watch", "Rare collectible", "Tech", "Acme", 500.0, 4.0));

        SearchResult res = service.search(defaultQuery("wireless tourbillon"));
        Assert.assertEquals(4L, res.totalHits(), "All 4 docs match OR query");
        Assert.assertEquals("d4", res.hits().get(0).product().id(),
                "Document matching rare term 'tourbillon' (high IDF) must outrank common term 'wireless'");
    }

    public static void termFrequencyIncreasesScoreWithSaturation() {
        // Set b=0.0 to isolate pure TF saturation without document-length normalization confounding TF.
        CatalogSearchService noLenNorm = new CatalogSearchService(
                new InvertedIndex(new StandardTextAnalyzer()),
                new Bm25FieldRanker(1.2, 0.0, Bm25FieldRanker.defaultWeights())
        );
        noLenNorm.addProduct(new Product("tf1", "Item One", "ceramic alpha beta gamma delta epsilon zeta eta theta iota", "Kitchen", "HomeCo", 10.0, 4.0));
        noLenNorm.addProduct(new Product("tf2", "Item Two", "ceramic ceramic alpha beta gamma delta epsilon zeta eta theta", "Kitchen", "HomeCo", 10.0, 4.0));
        noLenNorm.addProduct(new Product("tf5", "Item Five", "ceramic ceramic ceramic ceramic ceramic alpha beta gamma delta epsilon", "Kitchen", "HomeCo", 10.0, 4.0));

        SearchResult pureTf = noLenNorm.search(defaultQuery("ceramic"));
        double p1 = scoreOf(pureTf, "tf1");
        double p2 = scoreOf(pureTf, "tf2");
        double p5 = scoreOf(pureTf, "tf5");
        Assert.assertGreater(p2, p1, "TF=2 must score higher than TF=1");
        Assert.assertGreater(p5, p2, "TF=5 must score higher than TF=2");
        // Verify saturation: jump from 1->2 is greater than average jump per term from 2->5.
        Assert.assertGreater(p2 - p1, (p5 - p2) / 3.0, "BM25 saturation must show diminishing returns for repeated terms");
    }

    public static void deterministicTieBreaking() {
        CatalogSearchService service = new CatalogSearchService();
        // Identical text fields -> exact same BM25F score.
        service.addProduct(new Product("B", "Blue Widget", "Simple widget", "Tools", "Maker", 20.0, 4.5));
        service.addProduct(new Product("A", "Blue Widget", "Simple widget", "Tools", "Maker", 20.0, 4.5));
        service.addProduct(new Product("C", "Blue Widget", "Simple widget", "Tools", "Maker", 15.0, 4.5));
        service.addProduct(new Product("D", "Blue Widget", "Simple widget", "Tools", "Maker", 30.0, 4.9));

        SearchResult res = service.search(defaultQuery("widget"));
        List<String> order = res.hits().stream().map(h -> h.product().id()).toList();
        // Ties break by: rating DESC -> price ASC -> id ASC
        Assert.assertEquals(List.of("D", "C", "A", "B"), order,
                "Tied scores must break deterministically by rating DESC, price ASC, id ASC");
    }

    public static void stopWordsOnlyQueryReturnsNoHits() {
        CatalogSearchService service = new CatalogSearchService();
        service.addProduct(new Product("1", "The Desk Lamp", "Light for the office", "Office", "Voltix", 40.0, 4.5));

        SearchResult res = service.search(defaultQuery("the and for of"));
        Assert.assertEquals(0L, res.totalHits(), "Stop-word-only query must return 0 hits");
        Assert.assertEquals(List.of(), res.analyzedTerms(), "Analyzed terms should be empty");
        Assert.assertTrue(res.message() != null && !res.message().isBlank(), "Helpful message expected");
    }

    public static void explainIncludesScoreBreakdown() {
        CatalogSearchService service = new CatalogSearchService();
        service.addProduct(new Product("1", "Wireless Headphones", "Noise canceling wireless audio", "Audio", "SoundWave", 199.0, 4.8));

        SearchResult res = service.search(new SearchQuery("wireless headphones", null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, true));
        Assert.assertEquals(1L, res.totalHits(), "Should match 1 hit");
        Assert.assertTrue(res.hits().get(0).scoreBreakdown() != null, "Breakdown should be present when explain=true");
        Assert.assertTrue(res.hits().get(0).scoreBreakdown().termScores().containsKey("wireless"), "Term breakdown should include 'wireless'");
        Assert.assertTrue(res.hits().get(0).scoreBreakdown().fieldContributions().containsKey("name"), "Field breakdown should include 'name'");
    }

    public static void modularTfidfRankerSwap() {
        CatalogSearchService tfidfService = new CatalogSearchService(
                new InvertedIndex(new StandardTextAnalyzer()),
                new TfidfRanker()
        );
        tfidfService.addProduct(new Product("1", "Espresso Machine", "Stainless steel espresso maker", "Kitchen", "BrewMaster", 500.0, 4.8));
        tfidfService.addProduct(new Product("2", "Gooseneck Kettle", "Variable temp pour-over kettle", "Kitchen", "BrewMaster", 89.0, 4.7));

        SearchResult res = tfidfService.search(defaultQuery("espresso"));
        Assert.assertEquals("TF-IDF", res.rankingAlgorithm(), "Should report swapped ranker name");
        Assert.assertEquals(1L, res.totalHits(), "Only espresso machine should match");
        Assert.assertEquals("1", res.hits().get(0).product().id(), "Correct top hit with TF-IDF");
    }

    private static SearchQuery defaultQuery(String q) {
        return new SearchQuery(q, null, null, null, null, SortBy.RELEVANCE, SortOrder.DESC, 1, 10, false);
    }

    private static double scoreOf(SearchResult res, String id) {
        return res.hits().stream()
                .filter(h -> h.product().id().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing doc " + id))
                .score();
    }
}
