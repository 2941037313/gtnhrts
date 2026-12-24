package com.gtnhrts.rts.autocore.item;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Frozen unambiguous canonical NBT text format; read accepts only exact canonical output. */
public final class CanonicalNbtText {

    public String write(CanonicalNbt value) {
        if (value == null) {
            throw new ItemIdentityException(ItemIdentityException.INVALID_NBT, "non-canonical-nbt");
        }
        if (value == CanonicalNbt.EMPTY) {
            return "";
        }
        return switch (value.kind()) {
            case LONG -> "L" + value.longValue() + ";";
            case DOUBLE -> "D" + doubleText(value.doubleValue()) + ";";
            case STRING -> {
                String text = value.stringValue();
                yield "S" + text.length() + ":" + text;
            }
            case LONG_ARRAY -> {
                long[] numbers = value.longArrayValue();
                StringBuilder out = new StringBuilder().append('A').append(numbers.length).append(':');
                for (long number : numbers) {
                    out.append('L').append(number).append(';');
                }
                yield out.append(';').toString();
            }
            case LIST -> {
                List<CanonicalNbt> list = value.listValue();
                StringBuilder out = new StringBuilder().append('X').append(list.size()).append(":[");
                for (CanonicalNbt element : list) {
                    out.append(write(element));
                }
                yield out.append(']').toString();
            }
            case COMPOUND -> {
                Map<String, CanonicalNbt> compound = value.compoundValue();
                StringBuilder out = new StringBuilder().append('C').append(compound.size()).append(":{");
                for (Map.Entry<String, CanonicalNbt> entry : compound.entrySet()) {
                    String key = entry.getKey();
                    out.append(key.length()).append(':').append(key).append(write(entry.getValue()));
                }
                yield out.append('}').toString();
            }
            default -> throw new ItemIdentityException(ItemIdentityException.INVALID_NBT, "non-canonical-nbt");
        };
    }

    public CanonicalNbt read(String text) {
        if (text == null) {
            throw invalid();
        }
        if (text.isEmpty()) {
            return CanonicalNbt.EMPTY;
        }
        if (text.length() > NbtNormalizer.MAX_CHARS) {
            throw invalid();
        }
        try {
            Parser parser = new Parser(text);
            CanonicalNbt value = parser.value();
            if (parser.position != text.length() || !write(value).equals(text)) {
                throw invalid();
            }
            return value;
        } catch (ItemIdentityException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw invalid();
        }
    }

    private static String doubleText(double value) {
        if (Double.isNaN(value)) {
            return "NaN";
        }
        if (value == Double.POSITIVE_INFINITY) {
            return "Infinity";
        }
        if (value == Double.NEGATIVE_INFINITY) {
            return "-Infinity";
        }
        return Double.toString(value == 0.0d ? 0.0d : value);
    }

    private static ItemIdentityException invalid() {
        return new ItemIdentityException(ItemIdentityException.INVALID_NBT, "non-canonical-nbt");
    }

    private static final class Parser {
        private final String text;
        private int position;

        private Parser(String text) {
            this.text = text;
        }

        private CanonicalNbt value() {
            char tag = take();
            return switch (tag) {
                case 'L' -> {
                    long number = parseLongUntil(';');
                    yield CanonicalNbt.ofLong(number);
                }
                case 'D' -> {
                    String raw = until(';');
                    yield CanonicalNbt.ofDouble(Double.parseDouble(raw));
                }
                case 'S' -> {
                    int length = length(':');
                    yield CanonicalNbt.ofString(chars(length));
                }
                case 'A' -> {
                    int count = count(':');
                    long[] numbers = new long[count];
                    for (int i = 0; i < count; i++) {
                        if (take() != 'L') {
                            throw invalid();
                        }
                        numbers[i] = parseLongUntil(';');
                    }
                    if (take() != ';') {
                        throw invalid();
                    }
                    yield CanonicalNbt.ofLongArray(numbers);
                }
                case 'X' -> {
                    int count = count(':');
                    if (take() != '[') {
                        throw invalid();
                    }
                    List<CanonicalNbt> values = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        values.add(value());
                    }
                    if (take() != ']') {
                        throw invalid();
                    }
                    yield CanonicalNbt.ofList(values);
                }
                case 'C' -> {
                    int count = count(':');
                    if (take() != '{') {
                        throw invalid();
                    }
                    if (count == 0) {
                        throw invalid();
                    }
                    java.util.TreeMap<String, CanonicalNbt> values = new java.util.TreeMap<>();
                    for (int i = 0; i < count; i++) {
                        int keyLength = length(':');
                        String key = chars(keyLength);
                        if (values.put(key, value()) != null) {
                            throw invalid();
                        }
                    }
                    if (take() != '}') {
                        throw invalid();
                    }
                    yield CanonicalNbt.ofCompound(values);
                }
                default -> throw invalid();
            };
        }

        private int count(char terminator) {
            String raw = until(terminator);
            if (raw.isEmpty() || raw.charAt(0) == '-' || raw.charAt(0) == '+') {
                throw invalid();
            }
            return Integer.parseInt(raw);
        }

        private int length(char terminator) {
            int length = count(terminator);
            if (length < 0 || length > text.length() - position) {
                throw invalid();
            }
            return length;
        }

        private long parseLongUntil(char terminator) {
            String raw = until(terminator);
            if (raw.isEmpty() || raw.charAt(0) == '+') {
                throw invalid();
            }
            return Long.parseLong(raw);
        }

        private String until(char terminator) {
            int end = text.indexOf(terminator, position);
            if (end < 0) {
                throw invalid();
            }
            String result = text.substring(position, end);
            position = end + 1;
            return result;
        }

        private String chars(int length) {
            if (length < 0 || length > text.length() - position) {
                throw invalid();
            }
            String result = text.substring(position, position + length);
            position += length;
            return result;
        }

        private char take() {
            if (position >= text.length()) {
                throw invalid();
            }
            return text.charAt(position++);
        }
    }
}
