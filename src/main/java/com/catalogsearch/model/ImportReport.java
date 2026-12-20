package com.catalogsearch.model;

import java.util.List;

/**
 * Summary of a bulk dataset import or reload operation.
 */
public record ImportReport(
        String sourceFormat,
        String mode,
        int receivedCount,
        int addedCount,
        int updatedCount,
        int skippedCount,
        int failedCount,
        int totalProductsAfter,
        double durationMs,
        List<String> errors
) {
}
