package com.catalogsearch;

import java.util.List;

/**
 * Automated test suite runner. Exits with code 0 if all tests pass, 1 otherwise.
 */
public final class TestRunner {

    @FunctionalInterface
    public interface TestCase {
        void run() throws Exception;
    }

    public record NamedTest(String name, TestCase body) {
    }

    public static void main(String[] args) {
        List<NamedTest> tests = List.of(
                // Analyzer & tokenization
                new NamedTest("AnalyzerTest.caseInsensitiveAndPunctuation", AnalyzerTest::caseInsensitiveAndPunctuation),
                new NamedTest("AnalyzerTest.stopWordRemoval", AnalyzerTest::stopWordRemoval),
                new NamedTest("AnalyzerTest.diacriticFoldingAndNumbers", AnalyzerTest::diacriticFoldingAndNumbers),
                new NamedTest("AnalyzerTest.emptyAndBlankInputs", AnalyzerTest::emptyAndBlankInputs),
                new NamedTest("AnalyzerTest.facetNormalization", AnalyzerTest::facetNormalization),

                // Index construction & ranking
                new NamedTest("IndexAndRankingTest.indexConstructionStats", IndexAndRankingTest::indexConstructionStats),
                new NamedTest("IndexAndRankingTest.fieldWeightPrefersNameOverDescription", IndexAndRankingTest::fieldWeightPrefersNameOverDescription),
                new NamedTest("IndexAndRankingTest.rareTermIdfBeatsCommonTerm", IndexAndRankingTest::rareTermIdfBeatsCommonTerm),
                new NamedTest("IndexAndRankingTest.termFrequencyIncreasesScoreWithSaturation", IndexAndRankingTest::termFrequencyIncreasesScoreWithSaturation),
                new NamedTest("IndexAndRankingTest.deterministicTieBreaking", IndexAndRankingTest::deterministicTieBreaking),
                new NamedTest("IndexAndRankingTest.stopWordsOnlyQueryReturnsNoHits", IndexAndRankingTest::stopWordsOnlyQueryReturnsNoHits),
                new NamedTest("IndexAndRankingTest.explainIncludesScoreBreakdown", IndexAndRankingTest::explainIncludesScoreBreakdown),
                new NamedTest("IndexAndRankingTest.modularTfidfRankerSwap", IndexAndRankingTest::modularTfidfRankerSwap),

                // Filters, sorting, pagination
                new NamedTest("FilterSortPaginationTest.categoryAndBrandFiltersCaseInsensitive", FilterSortPaginationTest::categoryAndBrandFiltersCaseInsensitive),
                new NamedTest("FilterSortPaginationTest.priceRangeInclusiveBounds", FilterSortPaginationTest::priceRangeInclusiveBounds),
                new NamedTest("FilterSortPaginationTest.sortingByPriceAndRating", FilterSortPaginationTest::sortingByPriceAndRating),
                new NamedTest("FilterSortPaginationTest.paginationAndOutOfRangePage", FilterSortPaginationTest::paginationAndOutOfRangePage),
                new NamedTest("FilterSortPaginationTest.emptyQueryBrowseMode", FilterSortPaginationTest::emptyQueryBrowseMode),

                // CRUD lifecycle
                new NamedTest("CrudLifecycleTest.addDuplicateRejected", CrudLifecycleTest::addDuplicateRejected),
                new NamedTest("CrudLifecycleTest.updateReindexesChangedFieldsAndRemovesOldTerms", CrudLifecycleTest::updateReindexesChangedFieldsAndRemovesOldTerms),
                new NamedTest("CrudLifecycleTest.deleteRemovesFromSearchAndPrunesStats", CrudLifecycleTest::deleteRemovesFromSearchAndPrunesStats),
                new NamedTest("CrudLifecycleTest.updateAndDeleteMissingReturnFalseOrEmpty", CrudLifecycleTest::updateAndDeleteMissingReturnFalseOrEmpty),

                // Import & validation
                new NamedTest("ImportAndValidationTest.jsonImportReplaceAndMergeModes", ImportAndValidationTest::jsonImportReplaceAndMergeModes),
                new NamedTest("ImportAndValidationTest.csvImportWithQuotesAndUnicode", ImportAndValidationTest::csvImportWithQuotesAndUnicode),
                new NamedTest("ImportAndValidationTest.malformedJsonAndCsvReported", ImportAndValidationTest::malformedJsonAndCsvReported),
                new NamedTest("ImportAndValidationTest.invalidProductFieldsRejected", ImportAndValidationTest::invalidProductFieldsRejected),
                new NamedTest("ImportAndValidationTest.invalidQueryRangesRejected", ImportAndValidationTest::invalidQueryRangesRejected),

                // Concurrency
                new NamedTest("ConcurrencyTest.concurrentReadsAndWritesStayConsistent", ConcurrencyTest::concurrentReadsAndWritesStayConsistent),

                // WAL durability & Top-K tie-breaking
                new NamedTest("WalDurabilityTest.addUpdateDeleteReplayAcrossRestart", WalDurabilityTest::addUpdateDeleteReplayAcrossRestart),
                new NamedTest("WalDurabilityTest.corruptTailRecordIsSkippedSafely", WalDurabilityTest::corruptTailRecordIsSkippedSafely),
                new NamedTest("WalDurabilityTest.compactionShrinksLogAndPreservesState", WalDurabilityTest::compactionShrinksLogAndPreservesState),
                new NamedTest("WalDurabilityTest.topKMatchesFullSortTieBreaking", WalDurabilityTest::topKMatchesFullSortTieBreaking),

                // End-to-end HTTP REST API
                new NamedTest("HttpApiTest.healthStatsAndSearchLifecycle", HttpApiTest::healthStatsAndSearchLifecycle),
                new NamedTest("HttpApiTest.crudEndpointsAndErrorStatuses", HttpApiTest::crudEndpointsAndErrorStatuses),
                new NamedTest("HttpApiTest.importJsonAndCsvEndpointsAndReload", HttpApiTest::importJsonAndCsvEndpointsAndReload)
        );

        int passed = 0;
        int failed = 0;
        long startAll = System.nanoTime();

        for (NamedTest test : tests) {
            long start = System.nanoTime();
            try {
                test.body().run();
                double ms = (System.nanoTime() - start) / 1_000_000.0;
                System.out.printf("PASS  %-65s (%.2f ms)%n", test.name(), ms);
                passed++;
            } catch (Throwable t) {
                double ms = (System.nanoTime() - start) / 1_000_000.0;
                System.out.printf("FAIL  %-65s (%.2f ms)%n", test.name(), ms);
                System.out.println("      -> " + t.getMessage());
                t.printStackTrace(System.out);
                failed++;
            }
        }

        double totalMs = (System.nanoTime() - startAll) / 1_000_000.0;
        System.out.printf("%nTest summary: %d passed, %d failed, %d total (%.2f ms)%n",
                passed, failed, tests.size(), totalMs);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
