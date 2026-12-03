package com.gtnhrts.oresim.math;

/**
 * Pure-Java bit-exact implementation of {@code com.gtnewhorizon.gtnhlib.hash.Fnv1a64}
 * verified directly against GTNHLib 0.11.54 bytecode.
 *
 * <p>CRITICAL BYTECODE DETAIL: GTNHLib's {@code hashStep(long state, byte b)} performs
 * signed widening {@code i2l} on {@code b} before XORing with {@code state} (NOT {@code b & 0xFFL}).
 * Preserving that exact signed extension is essential for bit-exact GTNH 2.9.0 ore vein seeds.
 */
public final class PureFnv1a64 {
    public static final long INITIAL_STATE = -3750763034362895579L; // 0xcbf29ce484222325L
    public static final long PRIME64 = 1099511628211L;             // 0x100000001b3L

    private PureFnv1a64() {}

    public static long initialState() {
        return INITIAL_STATE;
    }

    public static long hashStep(long state, byte b) {
        // Matches GTNHLib bytecode: iload_2; i2l; lxor; ldc2_w 1099511628211l; lmul
        return (state ^ (long) b) * PRIME64;
    }

    public static long hashStep(long state, int value) {
        state = hashStep(state, (byte) ((value >>> 24) & 0xFF));
        state = hashStep(state, (byte) ((value >>> 16) & 0xFF));
        state = hashStep(state, (byte) ((value >>> 8) & 0xFF));
        state = hashStep(state, (byte) (value & 0xFF));
        return state;
    }

    public static long hashStep(long state, long value) {
        state = hashStep(state, (byte) ((value >>> 56) & 0xFF));
        state = hashStep(state, (byte) ((value >>> 48) & 0xFF));
        state = hashStep(state, (byte) ((value >>> 40) & 0xFF));
        state = hashStep(state, (byte) ((value >>> 32) & 0xFF));
        state = hashStep(state, (byte) ((value >>> 24) & 0xFF));
        state = hashStep(state, (byte) ((value >>> 16) & 0xFF));
        state = hashStep(state, (byte) ((value >>> 8) & 0xFF));
        state = hashStep(state, (byte) (value & 0xFF));
        return state;
    }
}
