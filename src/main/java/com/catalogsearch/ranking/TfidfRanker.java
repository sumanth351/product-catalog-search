package com.catalogsearch.ranking;

import com.catalogsearch.index.Field;
import com.catalogsearch.index.InvertedIndex;
import com.catalogsearch.index.Posting;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Alternative weighted sublinear TF-IDF lexical ranker demonstrating modular {@link Ranker} swapping.
 *
 * <pre>
 *   IDF(t)   = ln((N + 1) / (df(t) + 1)) + 1
 *   tf_w     = sum_f ( w_f * (1 + ln(tf(t, f_d))) )    for tf(t, f_d) &gt; 0
 *   score(d) = sum_t ( tf_w(t, d) * IDF(t) )
 * </pre>
 */
public final class TfidfRanker implements Ranker {

    private final Map<Field, Double> weights;
    private final double[] weightArray;

    public TfidfRanker() {
        this(Bm25FieldRanker.defaultWeights());
    }

    public TfidfRanker(Map<Field, Double> fieldWeights) {
        this.weights = new EnumMap<>(Field.class);
        this.weightArray = new double[Field.COUNT];
        for (Field field : Field.ALL) {
            double w = fieldWeights != null && fieldWeights.containsKey(field)
                    ? fieldWeights.get(field)
                    : field.defaultWeight();
            this.weights.put(field, w);
            this.weightArray[field.ordinal()] = w;
        }
    }

    @Override
    public String name() {
        return "TF-IDF";
    }

    @Override
    public Map<String, Object> parameters() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("tfVariant", "sublinear-1+ln(tf)");
        params.put("idfVariant", "smoothed-ln((N+1)/(df+1))+1");
        return params;
    }

    @Override
    public Map<Field, Double> fieldWeights() {
        return Collections.unmodifiableMap(weights);
    }

    @Override
    public ScoreResult score(
            String docId,
            List<String> uniqueQueryTerms,
            List<Posting> termPostings,
            InvertedIndex index,
            boolean includeBreakdown
    ) {
        int n = index.docCount();
        if (n == 0 || uniqueQueryTerms.isEmpty()) {
            return new ScoreResult(0.0, Map.of(), Map.of());
        }

        double total = 0.0;
        Map<String, Double> termScores = includeBreakdown ? new LinkedHashMap<>() : Map.of();
        double[] fieldContribs = includeBreakdown ? new double[Field.COUNT] : null;

        for (int i = 0; i < uniqueQueryTerms.size(); i++) {
            Posting posting = termPostings.get(i);
            if (posting == null) {
                continue;
            }
            String term = uniqueQueryTerms.get(i);
            int df = index.documentFrequencyUnsafe(term);
            if (df <= 0) {
                continue;
            }

            double idf = Math.log((n + 1.0) / (df + 1.0)) + 1.0;
            double weightedTf = 0.0;
            for (Field field : Field.ALL) {
                int tf = posting.frequency(field);
                if (tf > 0) {
                    int fIdx = field.ordinal();
                    double part = weightArray[fIdx] * (1.0 + Math.log(tf));
                    weightedTf += part;
                    if (includeBreakdown) {
                        fieldContribs[fIdx] += part * idf;
                    }
                }
            }
            double termScore = weightedTf * idf;
            total += termScore;
            if (includeBreakdown) {
                termScores.put(term, Math.round(termScore * 1_000_000.0) / 1_000_000.0);
            }
        }

        Map<String, Double> fieldMap = Map.of();
        if (includeBreakdown) {
            fieldMap = new LinkedHashMap<>();
            for (Field field : Field.ALL) {
                double val = fieldContribs[field.ordinal()];
                if (val > 0.0) {
                    fieldMap.put(field.jsonName(), Math.round(val * 1_000_000.0) / 1_000_000.0);
                }
            }
        }
        return new ScoreResult(total, termScores, fieldMap);
    }
}
