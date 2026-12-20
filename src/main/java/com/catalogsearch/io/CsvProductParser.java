package com.catalogsearch.io;

import com.catalogsearch.model.Product;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * RFC 4180-compatible CSV parser for product catalogs.
 * Required header columns: {@code id,name,description,category,brand,price,rating}
 * (in any column order; {@code description} is optional and defaults to empty string).
 */
public final class CsvProductParser {

    private static final List<String> REQUIRED_COLUMNS = List.of("id", "name", "category", "brand", "price", "rating");

    private CsvProductParser() {
    }

    public static ProductCodec.ParsedBatch parse(String csvContent) {
        if (csvContent == null || csvContent.isBlank()) {
            throw new IllegalArgumentException("CSV content must not be empty");
        }
        // Strip optional UTF-8 BOM.
        String text = csvContent.startsWith("\uFEFF") ? csvContent.substring(1) : csvContent;
        List<List<String>> rows = parseRows(text);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("CSV content contains no header row");
        }

        List<String> header = rows.get(0);
        Map<String, Integer> colIndex = new HashMap<>();
        for (int i = 0; i < header.size(); i++) {
            String name = header.get(i).trim().toLowerCase(Locale.ROOT);
            if (!name.isEmpty()) {
                colIndex.put(name, i);
            }
        }
        for (String req : REQUIRED_COLUMNS) {
            if (!colIndex.containsKey(req)) {
                throw new IllegalArgumentException(
                        "CSV missing required header column '" + req + "'. Expected: id,name,description,category,brand,price,rating");
            }
        }

        List<Product> products = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        for (int r = 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            if (isBlankRow(row)) {
                continue;
            }
            int lineNum = r + 1;
            try {
                String id = cell(row, colIndex.get("id"));
                String name = cell(row, colIndex.get("name"));
                String description = colIndex.containsKey("description") ? cell(row, colIndex.get("description")) : "";
                String category = cell(row, colIndex.get("category"));
                String brand = cell(row, colIndex.get("brand"));
                double price = parseDouble(cell(row, colIndex.get("price")), "price");
                double rating = parseDouble(cell(row, colIndex.get("rating")), "rating");
                products.add(new Product(id, name, description, category, brand, price, rating));
            } catch (IllegalArgumentException e) {
                errors.add("CSV row " + lineNum + ": " + e.getMessage());
            }
        }
        return new ProductCodec.ParsedBatch(products, errors);
    }

    private static List<List<String>> parseRows(String input) {
        List<List<String>> rows = new ArrayList<>();
        List<String> currentRow = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        int len = input.length();

        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < len && input.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    field.append(c);
                }
            } else {
                if (c == '"') {
                    if (field.length() != 0) {
                        throw new IllegalArgumentException("Unexpected quote inside unquoted CSV field");
                    }
                    inQuotes = true;
                } else if (c == ',') {
                    currentRow.add(field.toString());
                    field.setLength(0);
                } else if (c == '\r' || c == '\n') {
                    if (c == '\r' && i + 1 < len && input.charAt(i + 1) == '\n') {
                        i++;
                    }
                    currentRow.add(field.toString());
                    field.setLength(0);
                    rows.add(currentRow);
                    currentRow = new ArrayList<>();
                } else {
                    field.append(c);
                }
            }
        }
        if (inQuotes) {
            throw new IllegalArgumentException("Unterminated quoted field in CSV input");
        }
        if (field.length() > 0 || !currentRow.isEmpty()) {
            currentRow.add(field.toString());
            rows.add(currentRow);
        }
        return rows;
    }

    private static String cell(List<String> row, int index) {
        if (index < 0 || index >= row.size()) {
            return "";
        }
        return row.get(index);
    }

    private static boolean isBlankRow(List<String> row) {
        for (String s : row) {
            if (s != null && !s.isBlank()) {
                return false;
            }
        }
        return true;
    }

    private static double parseDouble(String raw, String field) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Missing numeric value for '" + field + "'");
        }
        try {
            return Double.parseDouble(trimmed);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid numeric value '" + trimmed + "' for '" + field + "'");
        }
    }
}
