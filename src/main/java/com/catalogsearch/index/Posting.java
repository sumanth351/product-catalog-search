package com.catalogsearch.index;

/**
 * Per-document posting entry storing exact term frequencies across each indexed {@link Field}.
 * Indexed by {@link Field#ordinal()}.
 */
public final class Posting {
    private final String docId;
    private final int[] fieldFrequencies;

    public Posting(String docId, int[] fieldFrequencies) {
        this.docId = docId;
        this.fieldFrequencies = fieldFrequencies;
    }

    public String docId() {
        return docId;
    }

    public int frequency(Field field) {
        return fieldFrequencies[field.ordinal()];
    }

    public int totalFrequency() {
        int sum = 0;
        for (int f : fieldFrequencies) {
            sum += f;
        }
        return sum;
    }
}
