package com.catalogsearch;

import com.catalogsearch.analysis.StandardTextAnalyzer;

import java.util.List;

public final class AnalyzerTest {

    private static final StandardTextAnalyzer ANALYZER = new StandardTextAnalyzer();

    public static void caseInsensitiveAndPunctuation() {
        List<String> tokens = ANALYZER.tokenize("Wireless, Noise-Canceling HEADPHONES! (USB-C)");
        Assert.assertEquals(
                List.of("wireless", "noise", "canceling", "headphones", "usb", "c"),
                tokens,
                "Expected lowercased tokens split on punctuation"
        );
    }

    public static void stopWordRemoval() {
        List<String> tokens = ANALYZER.tokenize("The best case for your headphones in the office");
        Assert.assertEquals(
                List.of("best", "case", "headphones", "office"),
                tokens,
                "Common stop words must be removed"
        );
    }

    public static void diacriticFoldingAndNumbers() {
        List<String> tokens = ANALYZER.tokenize("Café Espresso 4K Pro-XM5 100W");
        Assert.assertEquals(
                List.of("cafe", "espresso", "4k", "pro", "xm5", "100w"),
                tokens,
                "Diacritics should fold to ASCII and alphanumeric model numbers should stay intact"
        );
    }

    public static void emptyAndBlankInputs() {
        Assert.assertEquals(List.of(), ANALYZER.tokenize(null), "Null should tokenize to empty list");
        Assert.assertEquals(List.of(), ANALYZER.tokenize(""), "Empty should tokenize to empty list");
        Assert.assertEquals(List.of(), ANALYZER.tokenize("   !!! ---   "), "Punctuation-only should tokenize to empty list");
        Assert.assertEquals(List.of(), ANALYZER.tokenize("the and of to"), "Stop-words-only should tokenize to empty list");
    }

    public static void facetNormalization() {
        Assert.assertEquals("home & garden", StandardTextAnalyzer.normalizeFacet("  Home  &  Garden "), "Whitespace and case normalized");
        Assert.assertEquals("cafe", StandardTextAnalyzer.normalizeFacet("Café"), "Diacritic folded for facet");
    }
}
