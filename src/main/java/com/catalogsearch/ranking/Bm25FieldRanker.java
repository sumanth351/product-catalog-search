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
 * Weighted-field BM25F-style lexical ranker.
 *
 * <p>For each unique query term {@code t} and document {@code d}:
 * <pre>
 *   B_f(d)    = (1 - b) + b * (|f_d| / avgdl_f)     (1.0 if avgdl_f == 0)
 *   tf_hat    = sum_f ( w_f * tf(t, f_d) / B_f(d) )
 *   IDF(t)    = ln(1 + (N - df(t) + 0.5) / (df(t) + 0.5))
 *   score(t)  = IDF(t) * (tf_hat * (k1 + 1)) / (tf_hat + k1)
 * </pre>
 *
 * <p>Summing weighted normalized term frequencies across fields before applying BM25 saturation
 * prevents repeated mentions in a long description from overwhelming a match in the product name.
 */
public final class Bm25FieldRanker implements Ranker {

    public static final double DEFAULT_K1 = 1.2;
    public static final double DEFAULT_B = 0.75;

    private final double k1;
    private final double b;
    private final Map<Field, Double> weights;
    private final double[] weightArray;

    public Bm25FieldRanker() {
        this(DEFAULT_K1, DEFAULT_B, defaultWeights());
    }

    public Bm25FieldRanker(double k1, double b, Map<Field, Double> fieldWeights) {
        if (!Double.isFinite(k1) || k1 < 0.0) {
            throw new IllegalArgumentException("k1 must be a finite number >= 0");
        }
        if (!Double.isFinite(b) || b < 0.0 || b > 1.0) {
            throw new IllegalArgumentException("b must be a finite number between 0 and 1");
        }
        this.k1 = k1;
        this.b = b;
        this.weights = new EnumMap<>(Field.class);
        this.weightArray = new double[Field.COUNT];
        for (Field field : Field.ALL) {
            double w = fieldWeights != null && fieldWeights.containsKey(field)
                    ? fieldWeights.get(field)
                    : field.defaultWeight();
            if (!Double.isFinite(w) || w < 0.0) {
                throw new IllegalArgumentException("Weight for field " + field.jsonName() + " must be >= 0");
            }
            this.weights.put(field, w);
            this.weightArray[field.ordinal()] = w;
        }
    }

    public static Map<Field, Double> defaultWeights() {
        Map<Field, Double> map = new EnumMap<>(Field.class);
        for (Field field : Field.ALL) {
            map.put(field, field.defaultWeight());
        }
        return map;
    }

    @Override
    public String name() {
        return "BM25F";
    }

    @Override
    public Map<String, Object> parameters() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("k1", k1);
        params.put("b", b);
        params.put("idfVariant", "lucene-nonnegative-robertson-sparck-jones");
        params.put("queryTermAggregation", "unique-terms");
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

        // Precompute length normalization factor B_f(d) once per document.
        double[] normFactors = new double[Field.COUNT];
        for (Field field : Field.ALL) {
            int idx = field.ordinal();
            double avgLen = index.averageFieldLengthUnsafe(field);
            if (avgLen <= 0.0) {
                normFactors[idx] = 1.0;
            } else {
                int fieldLen = index.fieldLengthUnsafe(docId, field);
                normFactors[idx] = (1.0 - b) + b * (fieldLen / avgLen);
            }
        }

        double totalScore = 0.0;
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

            double idf = Math.log(1.0 + (n - df + 0.5) / (df + 0.5));
            double weightedTf = 0.0;
            for (Field field : Field.ALL) {
                int tf = posting.frequency(field);
                if (tf > 0) {
                    int fIdx = field.ordinal();
                    weightedTf += weightArray[fIdx] * (tf / normFactors[fIdx]);
                }
            }
            if (weightedTf <= 0.0) {
                continue;
            }

            double termScore = idf * ((weightedTf * (k1 + 1.0)) / (weightedTf + k1));
            totalScore += termScore;

            if (includeBreakdown) {
                termScores.put(term, round6(termScore));
                for (Field field : Field.ALL) {
                    int tf = posting.frequency(field);
                    if (tf > 0) {
                        int fIdx = field.ordinal();
                        double share = (weightArray[fIdx] * (tf / normFactors[fIdx])) / weightedTf;
                        fieldContribs[fIdx] += termScore * share;
                    }
                }
            }
        }

        Map<String, Double> fieldMap = Map.of();
        if (includeBreakdown) {
            fieldMap = new LinkedHashMap<>();
            for (Field field : Field.ALL) {
                double val = fieldContribs[field.ordinal()];
                if (val > 0.0) {
                    fieldMap.put(field.jsonName(), round6(val));
                }
            }
        }

        return new ScoreResult(totalScore, termScores, fieldMap);
    }

    private static double round6(double v) {
        return Math.round(v * 1_000_000.0) / 1_000_000.0;
    }
}
