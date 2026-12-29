package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.Objects;

/**
 * 多方块能源仓（或动力仓）的逐仓视图（P1 预备的纯数据模型，供探针从 GT {@code MTEHatchEnergy} 导出）。
 * {@code voltage} = maxEUInput()，{@code amps} = maxWorkingAmperesIn()；{@code dynamo=true} 表示动力仓（输出用途，
 * 不作 S4 的 sink）。
 */
public final class EnergyPort {
    public final BlockPos3 pos;
    public final int voltage;
    public final int amps;
    public final boolean dynamo;
    /**
     * 该仓可接线的面 bitmask（方向 = 从仓格指向相邻线缆格，与 {@link SourceCandidate#outputMask} 同约定）。
     * 旧构造默认 {@link PowerDirs#ALL}；探针可用 GT {@code isInputFacing} 填上真实输入面（能源仓 = 正面）。
     */
    public final int acceptMask;

    public EnergyPort(BlockPos3 pos, int voltage, int amps, boolean dynamo) {
        this(pos, voltage, amps, dynamo, PowerDirs.ALL);
    }

    public EnergyPort(BlockPos3 pos, int voltage, int amps, boolean dynamo, int acceptMask) {
        this.pos = Objects.requireNonNull(pos, "pos");
        this.voltage = Math.max(0, voltage);
        this.amps = Math.max(0, amps);
        this.dynamo = dynamo;
        int mask = acceptMask & PowerDirs.ALL;
        this.acceptMask = mask == 0 ? PowerDirs.ALL : mask;
    }

    public static EnergyPort input(BlockPos3 pos, int voltage, int amps) {
        return new EnergyPort(pos, voltage, amps, false);
    }

    public static EnergyPort input(BlockPos3 pos, int voltage, int amps, int acceptMask) {
        return new EnergyPort(pos, voltage, amps, false, acceptMask);
    }

    public static EnergyPort dynamo(BlockPos3 pos, int voltage, int amps) {
        return new EnergyPort(pos, voltage, amps, true);
    }

    public EnergyPort withAcceptMask(int mask) {
        return new EnergyPort(pos, voltage, amps, dynamo, mask);
    }

    public boolean isInput() {
        return !dynamo && voltage > 0 && amps > 0;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof EnergyPort)) return false;
        EnergyPort that = (EnergyPort) o;
        return voltage == that.voltage && amps == that.amps && dynamo == that.dynamo
                && acceptMask == that.acceptMask && pos.equals(that.pos);
    }

    @Override
    public int hashCode() {
        return Objects.hash(pos, voltage, amps, dynamo, acceptMask);
    }

    @Override
    public String toString() {
        return "EnergyPort{" + (dynamo ? "dynamo" : "input") + "@" + pos + " " + voltage + "V/" + amps + "A"
                + (acceptMask == PowerDirs.ALL ? "" : " faces=0x" + Integer.toHexString(acceptMask)) + "}";
    }
}
