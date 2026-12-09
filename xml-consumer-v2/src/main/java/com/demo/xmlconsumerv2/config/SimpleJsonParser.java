package com.demo.xmlconsumerv2.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hardened zero-dependency JSON parser supporting RFC-8259, {@code //} line comments,
 * {@code /* ... * /} block comments, and exact {@code line:column} error diagnostics.
 *
 * <p>In Maven/Spring environments, {@link ConfigLoader} can delegate directly to Jackson's
 * {@code ObjectMapper} for YAML/JSON without touching any planner or engine classes.</p>
 */
public final class SimpleJsonParser {

    private final String src;
    private int pos = 0;
    private int line = 1;
    private int col = 1;

    private SimpleJsonParser(String src) {
        this.src = src;
    }

    public static Object parse(String json) {
        SimpleJsonParser parser = new SimpleJsonParser(json);
        parser.skipWhitespaceAndComments();
        Object value = parser.parseValue();
        parser.skipWhitespaceAndComments();
        if (parser.pos < parser.src.length()) {
            throw parser.error("Unexpected trailing characters");
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String json) {
        Object val = parse(json);
        if (!(val instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected JSON object at root");
        }
        return (Map<String, Object>) map;
    }

    private Object parseValue() {
        skipWhitespaceAndComments();
        if (pos >= src.length()) {
            throw error("Unexpected end of JSON");
        }
        char c = src.charAt(pos);
        return switch (c) {
            case '{' -> parseObjectInternal();
            case '[' -> parseArrayInternal();
            case '"' -> parseString();
            case 't' -> parseLiteral("true", Boolean.TRUE);
            case 'f' -> parseLiteral("false", Boolean.FALSE);
            case 'n' -> parseLiteral("null", null);
            default -> {
                if (c == '-' || (c >= '0' && c <= '9')) {
                    yield parseNumber();
                }
                throw error("Unexpected character: '" + c + "'");
            }
        };
    }

    private Map<String, Object> parseObjectInternal() {
        expect('{');
        Map<String, Object> map = new LinkedHashMap<>();
        skipWhitespaceAndComments();
        if (peek('}')) {
            advance();
            return map;
        }
        while (true) {
            skipWhitespaceAndComments();
            String key = parseString();
            skipWhitespaceAndComments();
            expect(':');
            Object val = parseValue();
            if (map.containsKey(key)) {
                throw error("Duplicate JSON key '" + key + "'");
            }
            map.put(key, val);
            skipWhitespaceAndComments();
            if (peek(',')) {
                advance();
            } else if (peek('}')) {
                advance();
                return map;
            } else {
                throw error("Expected ',' or '}' in object");
            }
        }
    }

    private List<Object> parseArrayInternal() {
        expect('[');
        List<Object> list = new ArrayList<>();
        skipWhitespaceAndComments();
        if (peek(']')) {
            advance();
            return list;
        }
        while (true) {
            list.add(parseValue());
            skipWhitespaceAndComments();
            if (peek(',')) {
                advance();
            } else if (peek(']')) {
                advance();
                return list;
            } else {
                throw error("Expected ',' or ']' in array");
            }
        }
    }

    private String parseString() {
        expect('"');
        StringBuilder sb = new StringBuilder();
        while (pos < src.length()) {
            char c = advance();
            if (c == '"') {
                return sb.toString();
            }
            if (c < 0x20) {
                throw error("Unescaped control character in JSON string");
            }
            if (c == '\\') {
                if (pos >= src.length()) {
                    throw error("Unterminated escape sequence");
                }
                char esc = advance();
                switch (esc) {
                    case '"', '\\', '/' -> sb.append(esc);
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (pos + 4 > src.length()) {
                            throw error("Invalid unicode escape");
                        }
                        String hex = src.substring(pos, pos + 4);
                        sb.append((char) Integer.parseInt(hex, 16));
                        for (int k = 0; k < 4; k++) {
                            advance();
                        }
                    }
                    default -> throw error("Invalid escape char: \\" + esc);
                }
            } else {
                sb.append(c);
            }
        }
        throw error("Unterminated string literal");
    }

    private Number parseNumber() {
        int start = pos;
        if (peek('-')) advance();
        if (pos >= src.length() || !Character.isDigit(src.charAt(pos))) {
            throw error("Invalid number");
        }
        while (pos < src.length() && Character.isDigit(src.charAt(pos))) advance();
        boolean isFloat = false;
        if (peek('.')) {
            isFloat = true;
            advance();
            if (pos >= src.length() || !Character.isDigit(src.charAt(pos))) {
                throw error("Invalid fractional number");
            }
            while (pos < src.length() && Character.isDigit(src.charAt(pos))) advance();
        }
        if (peek('e') || peek('E')) {
            isFloat = true;
            advance();
            if (peek('+') || peek('-')) advance();
            if (pos >= src.length() || !Character.isDigit(src.charAt(pos))) {
                throw error("Invalid exponent in number");
            }
            while (pos < src.length() && Character.isDigit(src.charAt(pos))) advance();
        }
        String token = src.substring(start, pos);
        if (isFloat) {
            return Double.parseDouble(token);
        }
        long val = Long.parseLong(token);
        if (val >= Integer.MIN_VALUE && val <= Integer.MAX_VALUE) {
            return (int) val;
        }
        return val;
    }

    private Object parseLiteral(String expected, Object value) {
        if (src.startsWith(expected, pos)) {
            for (int i = 0; i < expected.length(); i++) {
                advance();
            }
            return value;
        }
        throw error("Expected literal '" + expected + "'");
    }

    private void skipWhitespaceAndComments() {
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                advance();
            } else if (c == '/' && pos + 1 < src.length() && src.charAt(pos + 1) == '/') {
                advance();
                advance();
                while (pos < src.length() && src.charAt(pos) != '\n') {
                    advance();
                }
            } else if (c == '/' && pos + 1 < src.length() && src.charAt(pos + 1) == '*') {
                advance();
                advance();
                boolean closed = false;
                while (pos + 1 < src.length()) {
                    if (src.charAt(pos) == '*' && src.charAt(pos + 1) == '/') {
                        advance();
                        advance();
                        closed = true;
                        break;
                    }
                    advance();
                }
                if (!closed) {
                    throw error("Unterminated /* ... */ block comment");
                }
            } else {
                break;
            }
        }
    }

    private char advance() {
        char c = src.charAt(pos++);
        if (c == '\n') {
            line++;
            col = 1;
        } else {
            col++;
        }
        return c;
    }

    private boolean peek(char expected) {
        return pos < src.length() && src.charAt(pos) == expected;
    }

    private void expect(char expected) {
        if (pos >= src.length() || src.charAt(pos) != expected) {
            throw error("Expected '" + expected + "'");
        }
        advance();
    }

    private IllegalArgumentException error(String message) {
        return new IllegalArgumentException(message + " at line " + line + ", col " + col);
    }
}
