package com.rtsforeman.legacy.features.mining.math;

/**
 * 直接对照 GTNHLib 0.11.54 字节码逐位校验实现的纯 Java 版 {@code com.gtnewhorizon.gtnhlib.hash.Fnv1a64}。
 *
 * <p>关键字节码细节：GTNHLib 的 {@code hashStep(long state, byte b)} 在与 {@code state} 异或之前，
 * 对 {@code b} 执行的是有符号宽化转换 {@code i2l}（而非无符号 {@code b & 0xFFL}）。
 * 严格保留这一有符号符号位扩展是逐位精确复现 GTNH 2.9.0 矿脉种子的关键前提。
 */
public final class PureFnv1a64 {
    public static final long INITIAL_STATE = -3750763034362895579L; // 0xcbf29ce484222325L
    public static final long PRIME64 = 1099511628211L;             // 0x100000001b3L

    private PureFnv1a64() {}

    public static long initialState() {
        return INITIAL_STATE;
    }

    public static long hashStep(long state, byte b) {
        // 严格匹配 GTNHLib 字节码指令：iload_2; i2l; lxor; ldc2_w 1099511628211l; lmul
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
