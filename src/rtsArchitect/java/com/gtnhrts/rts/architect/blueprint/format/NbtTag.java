package com.gtnhrts.rts.architect.blueprint.format;

import java.util.*;

/** Immutable minimal NBT tag tree used only inside the architect format adapters. */
public final class NbtTag {
    public enum Type {
        END(0), BYTE(1), SHORT(2), INT(3), LONG(4), FLOAT(5), DOUBLE(6),
        BYTE_ARRAY(7), STRING(8), LIST(9), COMPOUND(10), INT_ARRAY(11), LONG_ARRAY(12);
        private final int wire;
        Type(int wire) { this.wire = wire; }
        public int wire() { return wire; }
        static Type fromWire(int wire) {
            for (Type type : values()) if (type.wire == wire) return type;
            throw new IllegalArgumentException("unsupported NBT tag type: " + wire);
        }
    }
    private final Type type;
    private final Object value;
    private NbtTag(Type type, Object value) { this.type = type; this.value = value; }

    public Type type() { return type; }
    public Object rawValue() { return value; }
    public static NbtTag ofByte(int value) { return new NbtTag(Type.BYTE, (byte) value); }
    public static NbtTag ofShort(int value) { return new NbtTag(Type.SHORT, (short) value); }
    public static NbtTag ofInt(int value) { return new NbtTag(Type.INT, value); }
    public static NbtTag ofLong(long value) { return new NbtTag(Type.LONG, value); }
    public static NbtTag ofFloat(float value) { return new NbtTag(Type.FLOAT, value); }
    public static NbtTag ofDouble(double value) { return new NbtTag(Type.DOUBLE, value); }
    public static NbtTag ofString(String value) {
        if (value == null) throw new IllegalArgumentException("string value required");
        return new NbtTag(Type.STRING, value);
    }
    public static NbtTag ofByteArray(byte[] value) {
        if (value == null) throw new IllegalArgumentException("byte array required");
        return new NbtTag(Type.BYTE_ARRAY, value.clone());
    }
    public static NbtTag ofIntArray(int[] value) {
        if (value == null) throw new IllegalArgumentException("int array required");
        return new NbtTag(Type.INT_ARRAY, value.clone());
    }
    public static NbtTag ofLongArray(long[] value) {
        if (value == null) throw new IllegalArgumentException("long array required");
        return new NbtTag(Type.LONG_ARRAY, value.clone());
    }
    public static NbtTag ofList(Type elementType, List<NbtTag> elements) {
        if (elementType == null || elementType == Type.END) throw new IllegalArgumentException("list element type required");
        if (elements == null) throw new IllegalArgumentException("list elements required");
        List<NbtTag> copy = new ArrayList<>();
        for (NbtTag tag : elements) {
            if (tag == null || tag.type() != elementType) throw new IllegalArgumentException("list element type mismatch");
            copy.add(tag);
        }
        return new NbtTag(Type.LIST, new ListValue(elementType, List.copyOf(copy)));
    }
    public static NbtTag ofCompound(Map<String, NbtTag> tags) {
        if (tags == null) throw new IllegalArgumentException("compound required");
        LinkedHashMap<String, NbtTag> copy = new LinkedHashMap<>();
        for (Map.Entry<String, NbtTag> entry : tags.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) throw new IllegalArgumentException("null compound entry");
            copy.put(entry.getKey(), entry.getValue());
        }
        return new NbtTag(Type.COMPOUND, Collections.unmodifiableMap(copy));
    }
    public record ListValue(Type elementType, List<NbtTag> elements) { }

    public byte asByte() { require(Type.BYTE); return (Byte) value; }
    public short asShort() { require(Type.SHORT); return (Short) value; }
    public int asInt() { require(Type.INT); return (Integer) value; }
    public long asLong() { require(Type.LONG); return (Long) value; }
    public float asFloat() { require(Type.FLOAT); return (Float) value; }
    public double asDouble() { require(Type.DOUBLE); return (Double) value; }
    public String asString() { require(Type.STRING); return (String) value; }
    public byte[] asByteArray() {
        require(Type.BYTE_ARRAY); return ((byte[]) value).clone();
    }
    public int[] asIntArray() { require(Type.INT_ARRAY); return ((int[]) value).clone(); }
    public long[] asLongArray() { require(Type.LONG_ARRAY); return ((long[]) value).clone(); }
    @SuppressWarnings("unchecked")
    public List<NbtTag> asList() {
        require(Type.LIST); return ((List<NbtTag>) ((ListValue) value).elements());
    }
    public Type listElementType() { require(Type.LIST); return ((ListValue) value).elementType(); }
    @SuppressWarnings("unchecked")
    public Map<String, NbtTag> asCompound() {
        require(Type.COMPOUND); return (Map<String, NbtTag>) value;
    }
    public int numericInt() {
        return switch (type) {
            case BYTE -> asByte();
            case SHORT -> asShort();
            case INT -> asInt();
            case LONG -> Math.toIntExact(asLong());
            default -> throw new IllegalArgumentException("not an integral NBT tag: " + type);
        };
    }
    private void require(Type expected) {
        if (type != expected) throw new IllegalArgumentException("expected " + expected + " but was " + type);
    }
}
