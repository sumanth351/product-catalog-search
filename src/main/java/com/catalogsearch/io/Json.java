package com.catalogsearch.io;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal, strict RFC 8259 JSON parser and serializer with zero external dependencies.
 */
public final class Json {

    private Json() {
    }

    public static Object parse(String json) {
        if (json == null || json.isBlank()) {
            throw new JsonParseException("JSON input must not be empty");
        }
        Parser parser = new Parser(json);
        Object value = parser.parseValue();
        parser.skipWhitespace();
        if (!parser.eof()) {
            throw parser.error("Unexpected trailing characters after JSON value");
        }
        return value;
    }

    public static String stringify(Object value) {
        StringBuilder sb = new StringBuilder();
        writeValue(value, sb);
        return sb.toString();
    }

    public static String stringifyPretty(Object value) {
        StringBuilder sb = new StringBuilder();
        writePretty(value, sb, 0);
        return sb.toString();
    }

    // ---- Serialization ----

    @SuppressWarnings("unchecked")
    private static void writeValue(Object value, StringBuilder sb) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof String s) {
            writeString(s, sb);
        } else if (value instanceof Boolean b) {
            sb.append(b ? "true" : "false");
        } else if (value instanceof Number n) {
            writeNumber(n, sb);
        } else if (value instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                writeString(String.valueOf(e.getKey()), sb);
                sb.append(':');
                writeValue(e.getValue(), sb);
            }
            sb.append('}');
        } else if (value instanceof Iterable<?> list) {
            sb.append('[');
            boolean first = true;
            for (Object item : list) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                writeValue(item, sb);
            }
            sb.append(']');
        } else {
            writeString(String.valueOf(value), sb);
        }
    }

    private static void writePretty(Object value, StringBuilder sb, int indent) {
        if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                sb.append("{}");
                return;
            }
            sb.append("{\n");
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!first) {
                    sb.append(",\n");
                }
                first = false;
                appendIndent(sb, indent + 2);
                writeString(String.valueOf(e.getKey()), sb);
                sb.append(": ");
                writePretty(e.getValue(), sb, indent + 2);
            }
            sb.append('\n');
            appendIndent(sb, indent);
            sb.append('}');
        } else if (value instanceof List<?> list) {
            if (list.isEmpty()) {
                sb.append("[]");
                return;
            }
            boolean allSimple = true;
            for (Object item : list) {
                if (item instanceof Map<?, ?> || item instanceof List<?>) {
                    allSimple = false;
                    break;
                }
            }
            if (allSimple && list.size() <= 8) {
                writeValue(list, sb);
                return;
            }
            sb.append("[\n");
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(",\n");
                }
                appendIndent(sb, indent + 2);
                writePretty(list.get(i), sb, indent + 2);
            }
            sb.append('\n');
            appendIndent(sb, indent);
            sb.append(']');
        } else {
            writeValue(value, sb);
        }
    }

    private static void appendIndent(StringBuilder sb, int spaces) {
        sb.append(" ".repeat(Math.max(0, spaces)));
    }

    private static void writeNumber(Number n, StringBuilder sb) {
        if (n instanceof Double d) {
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("Cannot serialize non-finite double: " + d);
            }
            sb.append(d == 0.0 ? "0.0" : Double.toString(d));
        } else if (n instanceof Float f) {
            if (!Float.isFinite(f)) {
                throw new IllegalArgumentException("Cannot serialize non-finite float: " + f);
            }
            sb.append(Float.toString(f));
        } else {
            sb.append(n);
        }
    }

    private static void writeString(String s, StringBuilder sb) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    // ---- Recursive-descent parser ----

    private static final class Parser {
        private static final int MAX_DEPTH = 64;
        private final String input;
        private int pos = 0;
        private int depth = 0;

        Parser(String input) {
            this.input = input;
        }

        boolean eof() {
            return pos >= input.length();
        }

        void skipWhitespace() {
            while (pos < input.length()) {
                char c = input.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        Object parseValue() {
            skipWhitespace();
            if (eof()) {
                throw error("Unexpected end of JSON input");
            }
            char c = input.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw error("Unexpected character '" + c + "'");
                }
            };
        }

        private Map<String, Object> parseObject() {
            enterDepth();
            pos++; // '{'
            skipWhitespace();
            Map<String, Object> map = new LinkedHashMap<>();
            if (!eof() && input.charAt(pos) == '}') {
                pos++;
                depth--;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (eof() || input.charAt(pos) != '"') {
                    throw error("Expected quoted object key");
                }
                String key = parseString();
                skipWhitespace();
                if (eof() || input.charAt(pos) != ':') {
                    throw error("Expected ':' after object key '" + key + "'");
                }
                pos++;
                Object val = parseValue();
                map.put(key, val);
                skipWhitespace();
                if (eof()) {
                    throw error("Unterminated JSON object");
                }
                char c = input.charAt(pos++);
                if (c == '}') {
                    depth--;
                    return map;
                }
                if (c != ',') {
                    throw error("Expected ',' or '}' in JSON object");
                }
            }
        }

        private List<Object> parseArray() {
            enterDepth();
            pos++; // '['
            skipWhitespace();
            List<Object> list = new ArrayList<>();
            if (!eof() && input.charAt(pos) == ']') {
                pos++;
                depth--;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWhitespace();
                if (eof()) {
                    throw error("Unterminated JSON array");
                }
                char c = input.charAt(pos++);
                if (c == ']') {
                    depth--;
                    return list;
                }
                if (c != ',') {
                    throw error("Expected ',' or ']' in JSON array");
                }
            }
        }

        private String parseString() {
            pos++; // '"'
            StringBuilder sb = new StringBuilder();
            while (!eof()) {
                char c = input.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (eof()) {
                        throw error("Unterminated escape sequence");
                    }
                    char esc = input.charAt(pos++);
                    switch (esc) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > input.length()) {
                                throw error("Incomplete \\u escape sequence");
                            }
                            String hex = input.substring(pos, pos + 4);
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                            } catch (NumberFormatException e) {
                                throw error("Invalid \\u escape sequence: \\u" + hex);
                            }
                            pos += 4;
                        }
                        default -> throw error("Invalid escape character '\\" + esc + "'");
                    }
                } else if (c < 0x20) {
                    throw error("Unescaped control character in JSON string");
                } else {
                    sb.append(c);
                }
            }
            throw error("Unterminated JSON string");
        }

        private Number parseNumber() {
            int start = pos;
            if (input.charAt(pos) == '-') {
                pos++;
            }
            if (eof()) {
                throw error("Incomplete number");
            }
            if (input.charAt(pos) == '0') {
                pos++;
                if (!eof() && isDigit(input.charAt(pos))) {
                    throw error("Leading zeros are not allowed in JSON numbers");
                }
            } else if (isDigit(input.charAt(pos))) {
                while (!eof() && isDigit(input.charAt(pos))) {
                    pos++;
                }
            } else {
                throw error("Invalid number");
            }

            boolean isFloat = false;
            if (!eof() && input.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                if (eof() || !isDigit(input.charAt(pos))) {
                    throw error("Expected digit after decimal point");
                }
                while (!eof() && isDigit(input.charAt(pos))) {
                    pos++;
                }
            }
            if (!eof() && (input.charAt(pos) == 'e' || input.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (!eof() && (input.charAt(pos) == '+' || input.charAt(pos) == '-')) {
                    pos++;
                }
                if (eof() || !isDigit(input.charAt(pos))) {
                    throw error("Expected digit in exponent");
                }
                while (!eof() && isDigit(input.charAt(pos))) {
                    pos++;
                }
            }

            String token = input.substring(start, pos);
            try {
                if (!isFloat) {
                    return Long.parseLong(token);
                }
                return Double.parseDouble(token);
            } catch (NumberFormatException e) {
                try {
                    return Double.parseDouble(token);
                } catch (NumberFormatException ex) {
                    throw error("Number out of range: " + token);
                }
            }
        }

        private Object parseLiteral(String literal, Object value) {
            if (!input.startsWith(literal, pos)) {
                throw error("Expected literal '" + literal + "'");
            }
            pos += literal.length();
            return value;
        }

        private void enterDepth() {
            if (++depth > MAX_DEPTH) {
                throw error("JSON nesting exceeds maximum depth of " + MAX_DEPTH);
            }
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }

        private JsonParseException error(String message) {
            return new JsonParseException(message + " at index " + pos);
        }
    }

    public static final class JsonParseException extends RuntimeException {
        public JsonParseException(String message) {
            super(message);
        }
    }
}
