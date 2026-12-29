package com.rtsforeman.legacy.building.power;

import java.util.Objects;

/**
 * S4 蒸汽：一条 GT 流体管道的蒸汽规格（不可变）。真实实现由 {@link SteamPipeCatalog#fromOreDictionary()}
 * 从 OreDictionary 的 {@code pipe*} 物品映射到 GT {@code MTEFluidPipe} 并读取字段；测试用注入的假表。
 *
 * <p>字段含义（GT5-Unofficial 5.09.54.265 字节码实测）：{@code MTEFluidPipe.mCapacity} 是中型管道的
 * 基础吞吐，{@code getCapacity() = mCapacity × 20 × mPipeAmount} L/s，所以名义稳态吞吐
 * {@code throughputLt = mCapacity × mPipeAmount} L/t（单通道即 mCapacity）。{@code mHeatResistance}
 * 是耐热上限 K；{@code mGasProof} 为 false（木头等）时输送气体会漏气，不能用于蒸汽。</p>
 *
 * <p>id 约定为 OreDictionary 注册名（如 {@code pipeMediumBronze}，同 ore 多个物品时带 {@code #meta}）。</p>
 */
public final class SteamPipeSpec {
    public final String id;
    /** Materials 名（Bronze/Steel/…），仅展示/排序用。 */
    public final String material;
    /** tiny/small/medium/large/huge/quadruple/nonuple；未知为空串。 */
    public final String size;
    /** 名义稳态吞吐 L/t（mCapacity × 通量通道数）。 */
    public final int throughputLt;
    /** 耐热上限 K（mHeatResistance）。 */
    public final int heatResistance;
    /** 并行流体通道数（mPipeAmount）；1 = 普通单通道管道。 */
    public final int channels;
    /** 是否气密（mGasProof）；非气密管道不能用于蒸汽。 */
    public final boolean gasProof;
    /** 规格来源（"oredict:pipeMediumBronze" / "injected" 等）。 */
    public final String source;

    public SteamPipeSpec(String id, String material, String size, int throughputLt, int heatResistance,
                         int channels, boolean gasProof, String source) {
        if (id == null || id.isEmpty()) throw new IllegalArgumentException("pipe id must not be empty");
        this.id = id;
        this.material = material == null ? "" : material;
        this.size = size == null ? "" : size;
        this.throughputLt = Math.max(0, throughputLt);
        this.heatResistance = Math.max(0, heatResistance);
        this.channels = Math.max(1, channels);
        this.gasProof = gasProof;
        this.source = source == null ? "" : source;
    }

    /** 普通单通道管道（构造测试用）。 */
    public SteamPipeSpec(String id, int throughputLt, int heatResistance, boolean gasProof) {
        this(id, "", "", throughputLt, heatResistance, 1, gasProof, "injected");
    }

    /**
     * 能否输送温度 {@code steamTemperature} K、流量 {@code requiredLt} L/t 的蒸汽：
     * 单通道（多通道需要染色/通道配置，本版不自动规划）、气密、耐热 ≥ 蒸汽温度、吞吐量 ≥ 需求。
     */
    public boolean adequateFor(long requiredLt, int steamTemperature) {
        return channels == 1 && gasProof && heatResistance >= steamTemperature && throughputLt >= requiredLt;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof SteamPipeSpec)) return false;
        SteamPipeSpec that = (SteamPipeSpec) o;
        return throughputLt == that.throughputLt && heatResistance == that.heatResistance
                && channels == that.channels && gasProof == that.gasProof && id.equals(that.id)
                && material.equals(that.material) && size.equals(that.size) && source.equals(that.source);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, material, size, throughputLt, heatResistance, channels, gasProof, source);
    }

    @Override
    public String toString() {
        return "SteamPipeSpec{" + id + " " + throughputLt + "L/t heat<=" + heatResistance + "K"
                + (gasProof ? " gas-tight" : " NOT-GAS-TIGHT") + " channels=" + channels + "}";
    }
}
