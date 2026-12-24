package com.gtnhrts.rts.core.store;

import com.gtnhrts.rts.api.data.Json;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Hand-written strict canonical JSON: sorted keys, no insignificant whitespace, UTF-8 bytes. */
public final class CanonicalJson {

    private CanonicalJson() {}

    public static String stringify(Json value) {
        StringBuilder out = new StringBuilder();
        write(out, value);
        return out.toString();
    }

    public static byte[] bytes(Json value) {
        return stringify(value).getBytes(StandardCharsets.UTF_8);
    }

    private static void write(StringBuilder out, Json value) {
        if (value instanceof Json.Obj object) {
            out.append('{');
            List<String> keys = new ArrayList<>(object.fields().keySet());
            keys.sort(String::compareTo);
            boolean first = true;
            for (String key : keys) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                quote(out, key);
                out.append(':');
                write(out, object.fields().get(key));
            }
            out.append('}');
        } else if (value instanceof Json.Arr array) {
            out.append('[');
            for (int i = 0; i < array.items().size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                write(out, array.items().get(i));
            }
            out.append(']');
        } else if (value instanceof Json.Str string) {
            quote(out, string.value());
        } else if (value instanceof Json.Num number) {
            BigDecimal normalized = number.value().stripTrailingZeros();
            if (normalized.scale() <= 0) {
                out.append(normalized.toBigIntegerExact().toString());
            } else {
                out.append(normalized.toPlainString());
            }
        } else if (value instanceof Json.Bool bool) {
            out.append(bool.value());
        } else if (value instanceof Json.Nil) {
            out.append("null");
        } else {
            throw new IllegalArgumentException("unsupported JSON value");
        }
    }

    private static void quote(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    public static Json parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("null JSON text");
        }
        if (text.startsWith("\uFEFF")) {
            throw new IllegalArgumentException("BOM is forbidden");
        }
        Parser parser = new Parser(text);
        Json value = parser.value();
        parser.ws();
        if (parser.index != text.length()) {
            throw new IllegalArgumentException("trailing JSON content");
        }
        return value;
    }

    private static final class Parser {
        private final String text;
        private int index;

        Parser(String text) {
            this.text = text;
        }

        void ws() {
            while (index < text.length()) {
                char c = text.charAt(index);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                    index++;
                } else {
                    break;
                }
            }
        }

        Json value() {
            ws();
            if (index >= text.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = text.charAt(index);
            return switch (c) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> new Json.Str(string());
                case 't' -> literal("true", new Json.Bool(true));
                case 'f' -> literal("false", new Json.Bool(false));
                case 'n' -> literal("null", new Json.Nil());
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield number();
                    }
                    throw new IllegalArgumentException("unexpected JSON token");
                }
            };
        }

        private Json literal(String word, Json result) {
            if (!text.startsWith(word, index)) {
                throw new IllegalArgumentException("invalid JSON literal");
            }
            index += word.length();
            return result;
        }

        private Json.Obj object() {
            index++;
            Map<String, Json> fields = new java.util.LinkedHashMap<>();
            ws();
            if (peek('}')) {
                index++;
                return new Json.Obj(fields);
            }
            while (true) {
                ws();
                if (!peek('"')) {
                    throw new IllegalArgumentException("object key must be a string");
                }
                String key = string();
                if (fields.containsKey(key)) {
                    throw new IllegalArgumentException("duplicate JSON key: " + key);
                }
                ws();
                if (!peek(':')) {
                    throw new IllegalArgumentException("missing colon");
                }
                index++;
                fields.put(key, value());
                ws();
                if (peek('}')) {
                    index++;
                    return new Json.Obj(fields);
                }
                if (!peek(',')) {
                    throw new IllegalArgumentException("missing comma in object");
                }
                index++;
            }
        }

        private Json.Arr array() {
            index++;
            List<Json> items = new ArrayList<>();
            ws();
            if (peek(']')) {
                index++;
                return new Json.Arr(items);
            }
            while (true) {
                items.add(value());
                ws();
                if (peek(']')) {
                    index++;
                    return new Json.Arr(items);
                }
                if (!peek(',')) {
                    throw new IllegalArgumentException("missing comma in array");
                }
                index++;
            }
        }

        private boolean peek(char c) {
            return index < text.length() && text.charAt(index) == c;
        }

        private String string() {
            index++;
            StringBuilder out = new StringBuilder();
            while (index < text.length()) {
                char c = text.charAt(index++);
                if (c == '"') {
                    return out.toString();
                }
                if (c < 0x20) {
                    throw new IllegalArgumentException("unescaped control character");
                }
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (index >= text.length()) {
                    throw new IllegalArgumentException("unterminated escape");
                }
                char esc = text.charAt(index++);
                switch (esc) {
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case '/' -> out.append('/');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (index + 4 > text.length()) {
                            throw new IllegalArgumentException("short unicode escape");
                        }
                        try {
                            out.append((char) Integer.parseInt(text.substring(index, index + 4), 16));
                        } catch (NumberFormatException invalid) {
                            throw new IllegalArgumentException("invalid unicode escape");
                        }
                        index += 4;
                    }
                    default -> throw new IllegalArgumentException("invalid escape");
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private Json.Num number() {
            int start = index;
            if (peek('-')) {
                index++;
            }
            if (index >= text.length()) {
                throw new IllegalArgumentException("invalid number");
            }
            if (peek('0')) {
                index++;
                if (index < text.length() && Character.isDigit(text.charAt(index))) {
                    throw new IllegalArgumentException("leading zero");
                }
            } else {
                int digits = 0;
                while (index < text.length() && Character.isDigit(text.charAt(index))) {
                    index++;
                    digits++;
                }
                if (digits == 0) {
                    throw new IllegalArgumentException("invalid number");
                }
            }
            if (peek('.')) {
                index++;
                int digits = 0;
                while (index < text.length() && Character.isDigit(text.charAt(index))) {
                    index++;
                    digits++;
                }
                if (digits == 0) {
                    throw new IllegalArgumentException("invalid fraction");
                }
            }
            if (peek('e') || peek('E')) {
                index++;
                if (peek('+') || peek('-')) {
                    index++;
                }
                int digits = 0;
                while (index < text.length() && Character.isDigit(text.charAt(index))) {
                    index++;
                    digits++;
                }
                if (digits == 0) {
                    throw new IllegalArgumentException("invalid exponent");
                }
            }
            try {
                return new Json.Num(new BigDecimal(text.substring(start, index)));
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("invalid number");
            }
        }
    }
}
