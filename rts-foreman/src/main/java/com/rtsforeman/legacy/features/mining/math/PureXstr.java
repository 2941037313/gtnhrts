package com.rtsforeman.legacy.features.mining.math;

import java.util.Random;

/**
 * 对照 GT5-Unofficial 5.09.54.265 字节码校验实现的纯 Java 逐位精确版 {@code gregtech.api.objects.XSTR}（xorshift64*）。
 *
 * <p>继承自 {@link Random}，既可直接传入接收 {@code java.util.Random} 参数的 GT5U 方法
 * （如 {@code GTUODimension.getRandomFluid} 与 {@code GTUOFluid.getRandomAmount}），
 * 又能 100% 在无头 JUnit 5 测试中独立运行。
 */
public final class PureXstr extends Random {
    private static final long serialVersionUID = 1L;
    private static final float FLOAT_UNIT = 1.0F / (float) (1 << 24); // 5.9604645E-8F

    private long seed;

    public PureXstr(long seed) {
        this.seed = (seed == 0L) ? 42L : seed;
    }

    @Override
    public synchronized void setSeed(long seed) {
        this.seed = (seed == 0L) ? 42L : seed;
    }

    public long getSeed() {
        return this.seed;
    }

    @Override
    public int next(int bits) {
        long x = this.seed;
        x ^= (x << 21);
        x ^= (x >>> 35);
        x ^= (x << 4);
        this.seed = x;
        return (int) (x & ((1L << bits) - 1L));
    }

    @Override
    public int nextInt(int n) {
        if (n <= 0) {
            throw new IllegalArgumentException("n must be positive: " + n);
        }
        long last = this.seed;
        last ^= (last << 21);
        last ^= (last >>> 35);
        last ^= (last << 4);
        this.seed = last;
        int r = ((int) last) % n;
        return r < 0 ? -r : r;
    }

    @Override
    public int nextInt() {
        return next(32);
    }

    @Override
    public float nextFloat() {
        return next(24) * FLOAT_UNIT;
    }
}
