package com.gtnhrts.rts.architect.blueprint.format;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Strict dependency-free NBT binary codec; limits depth, byte size and node count. */
public final class NbtCodec {
    public record Root(String name, Map<String, NbtTag> tags) {
        public Root {
            if (name == null) throw new IllegalArgumentException("root name required");
            if (tags == null) throw new IllegalArgumentException("root tags required");
            tags = Collections.unmodifiableMap(new LinkedHashMap<>(tags));
        }
        public NbtTag get(String key) { return tags.get(key); }
        public boolean has(String key) { return tags.containsKey(key); }
    }
    public static final class NbtException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final boolean limit;
        NbtException(String message, boolean limit) { super(message); this.limit = limit; }
        public boolean limit() { return limit; }
    }
    private NbtCodec() { }

    public static Root decode(byte[] data, int maxDepth, int maxBytes, int maxNodes) {
        if (data == null) throw new NbtException("NBT bytes required", false);
        if (data.length > maxBytes) throw new NbtException("NBT payload exceeds max bytes", true);
        if (maxDepth < 0 || maxNodes < 0) throw new NbtException("invalid NBT limits", true);
        try {
            Parser parser = new Parser(data, maxDepth, maxNodes);
            int first = parser.u8();
            if (first == 0) throw new NbtException("root tag must be compound", false);
            NbtTag.Type type = NbtTag.Type.fromWire(first);
            if (type != NbtTag.Type.COMPOUND) throw new NbtException("root tag must be compound", false);
            String name = parser.readUtf();
            Map<String, NbtTag> tags = parser.compoundBody(0);
            if (parser.remaining() != 0) throw new NbtException("trailing bytes after NBT root", false);
            return new Root(name, tags);
        } catch (NbtException failure) {
            throw failure;
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            if (failure instanceof OutOfMemoryError oom) throw oom;
            throw new NbtException("malformed NBT: " + failure.getClass().getSimpleName(), false);
        }
    }
    public static byte[] encode(String rootName, Map<String, NbtTag> tags) {
        if (rootName == null || tags == null) throw new IllegalArgumentException("rootName/tags required");
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeByte(NbtTag.Type.COMPOUND.wire());
            writeUtf(out, rootName);
            writeCompoundBody(out, tags);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException failure) {
            throw new IllegalStateException("NBT encode failed", failure);
        }
    }
    private static void writeTag(DataOutputStream out, NbtTag tag) throws IOException {
        out.writeByte(tag.type().wire());
        switch (tag.type()) {
            case END -> { }
            case BYTE -> out.writeByte(tag.asByte());
            case SHORT -> out.writeShort(tag.asShort());
            case INT -> out.writeInt(tag.asInt());
            case LONG -> out.writeLong(tag.asLong());
            case FLOAT -> out.writeFloat(tag.asFloat());
            case DOUBLE -> out.writeDouble(tag.asDouble());
            case BYTE_ARRAY -> {
                byte[] value = tag.asByteArray(); out.writeInt(value.length); out.write(value);
            }
            case STRING -> writeUtf(out, tag.asString());
            case LIST -> {
                NbtTag.Type elementType = tag.listElementType();
                List<NbtTag> elements = tag.asList();
                out.writeByte(elements.isEmpty() ? NbtTag.Type.BYTE.wire() : elementType.wire());
                out.writeInt(elements.size());
                for (NbtTag element : elements) {
                    out.writeByte(element.type().wire()); writePayload(out, element);
                }
            }
            case COMPOUND -> writeCompoundBody(out, tag.asCompound());
            case INT_ARRAY -> {
                int[] value = tag.asIntArray(); out.writeInt(value.length);
                for (int v : value) out.writeInt(v);
            }
            case LONG_ARRAY -> {
                long[] value = tag.asLongArray(); out.writeInt(value.length);
                for (long v : value) out.writeLong(v);
            }
        }
    }
    private static void writePayload(DataOutputStream out, NbtTag tag) throws IOException {
        switch (tag.type()) {
            case END -> { }
            case BYTE -> out.writeByte(tag.asByte());
            case SHORT -> out.writeShort(tag.asShort());
            case INT -> out.writeInt(tag.asInt());
            case LONG -> out.writeLong(tag.asLong());
            case FLOAT -> out.writeFloat(tag.asFloat());
            case DOUBLE -> out.writeDouble(tag.asDouble());
            case BYTE_ARRAY -> { byte[] v = tag.asByteArray(); out.writeInt(v.length); out.write(v); }
            case STRING -> writeUtf(out, tag.asString());
            case LIST -> {
                NbtTag.Type et = tag.listElementType(); List<NbtTag> es = tag.asList();
                out.writeByte(es.isEmpty() ? NbtTag.Type.BYTE.wire() : et.wire()); out.writeInt(es.size());
                for (NbtTag element : es) writePayload(out, element);
            }
            case COMPOUND -> writeCompoundBody(out, tag.asCompound());
            case INT_ARRAY -> { int[] v = tag.asIntArray(); out.writeInt(v.length); for (int x : v) out.writeInt(x); }
            case LONG_ARRAY -> { long[] v = tag.asLongArray(); out.writeInt(v.length); for (long x : v) out.writeLong(x); }
        }
    }
    private static void writeCompoundBody(DataOutputStream out, Map<String, NbtTag> tags) throws IOException {
        for (Map.Entry<String, NbtTag> entry : tags.entrySet()) {
            NbtTag tag = entry.getValue();
            if (tag == null) continue;
            out.writeByte(tag.type().wire());
            writeUtf(out, entry.getKey());
            writePayload(out, tag);
        }
        out.writeByte(0);
    }
    private static void writeUtf(DataOutputStream out, String text) throws IOException {
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        // DataOutput.writeUTF supports modified UTF-8; atlas strings in blueprint NBT stay within BMP.
        if (raw.length > 65535) throw new IllegalArgumentException("NBT string too long");
        out.writeUTF(text);
    }
    private static final class Parser {
        final byte[] data; int pos; final int maxDepth; final int maxNodes; int nodes;
        Parser(byte[] data, int maxDepth, int maxNodes) { this.data = data; this.maxDepth = maxDepth; this.maxNodes = maxNodes; }
        int remaining() { return data.length - pos; }
        int u8() {
            if (pos >= data.length) throw new NbtException("truncated NBT", false);
            return data[pos++] & 0xff;
        }
        void requireBytes(long count) {
            if (count < 0 || count > remaining()) throw new NbtException("truncated NBT payload", false);
        }
        String readUtf() {
            int length = u16();
            requireBytes(length);
            try {
                String value = new String(data, pos, length, StandardCharsets.UTF_8);
                pos += length;
                return value;
            } catch (RuntimeException failure) {
                throw new NbtException("invalid NBT string", false);
            }
        }
        int u16() { int a = u8(); int b = u8(); return (a << 8) | b; }
        int i32() {
            int a = u8(), b = u8(), c = u8(), d = u8();
            return (a << 24) | (b << 16) | (c << 8) | d;
        }
        long i64() {
            long hi = i32() & 0xffffffffL;
            long lo = i32() & 0xffffffffL;
            return (hi << 32) | lo;
        }
        NbtTag.Type readType() {
            try { return NbtTag.Type.fromWire(u8()); }
            catch (IllegalArgumentException failure) { throw new NbtException("unknown NBT tag type", false); }
        }
        void countNode() {
            nodes++;
            if (nodes > maxNodes) throw new NbtException("NBT node limit exceeded", true);
        }
        Map<String, NbtTag> compoundBody(int depth) {
            if (depth > maxDepth) throw new NbtException("NBT depth limit exceeded", true);
            countNode();
            LinkedHashMap<String, NbtTag> tags = new LinkedHashMap<>();
            while (true) {
                NbtTag.Type type = readType();
                if (type == NbtTag.Type.END) break;
                String name = readUtf();
                NbtTag tag = payload(type, depth + 1);
                tags.put(name, tag);
            }
            return tags;
        }
        NbtTag payload(NbtTag.Type type, int depth) {
            countNode();
            if (depth > maxDepth) throw new NbtException("NBT depth limit exceeded", true);
            return switch (type) {
                case BYTE -> { int v = u8(); yield NbtTag.ofByte(v > 127 ? v - 256 : v); }
                case SHORT -> { int v = u16(); yield NbtTag.ofShort(v > 32767 ? v - 65536 : v); }
                case INT -> NbtTag.ofInt(i32());
                case LONG -> NbtTag.ofLong(i64());
                case FLOAT -> NbtTag.ofFloat(Float.intBitsToFloat(i32()));
                case DOUBLE -> NbtTag.ofDouble(Double.longBitsToDouble(i64()));
                case BYTE_ARRAY -> {
                    int length = i32(); requireBytes(length);
                    byte[] value = Arrays.copyOfRange(data, pos, pos + length); pos += length;
                    yield NbtTag.ofByteArray(value);
                }
                case STRING -> NbtTag.ofString(readUtf());
                case LIST -> {
                    NbtTag.Type elementType = readType();
                    if (elementType == NbtTag.Type.END) throw new NbtException("END list element type", false);
                    int length = i32();
                    if (length < 0 || length > maxNodes - nodes) throw new NbtException("NBT list limit exceeded", true);
                    List<NbtTag> elements = new ArrayList<>();
                    for (int i = 0; i < length; i++) {
                        elements.add(payload(elementType, depth + 1));
                    }
                    yield NbtTag.ofList(elementType, elements);
                }
                case COMPOUND -> NbtTag.ofCompound(compoundBody(depth));
                case INT_ARRAY -> {
                    int length = i32();
                    if (length < 0 || length > maxNodes - nodes || (long) length * 4L > remaining())
                        throw new NbtException("NBT int array limit exceeded", length < 0 || length > maxNodes - nodes);
                    countNode();
                    int[] values = new int[length];
                    for (int i = 0; i < length; i++) values[i] = i32();
                    yield NbtTag.ofIntArray(values);
                }
                case LONG_ARRAY -> {
                    int length = i32();
                    if (length < 0 || length > maxNodes - nodes || (long) length * 8L > remaining())
                        throw new NbtException("NBT long array limit exceeded", length < 0 || length > maxNodes - nodes);
                    countNode();
                    long[] values = new long[length];
                    for (int i = 0; i < length; i++) values[i] = i64();
                    yield NbtTag.ofLongArray(values);
                }
                default -> throw new NbtException("unsupported NBT payload", false);
            };
        }
    }
}
