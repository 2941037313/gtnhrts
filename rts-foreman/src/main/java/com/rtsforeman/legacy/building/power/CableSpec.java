package com.rtsforeman.legacy.building.power;

import java.util.Objects;

/**
 * 线缆规格（不可变）。真实实现由 {@link CableCatalog#fromOreDictionary()} 从 OreDictionary 的
 * {@code cableGt*}/{@code wireGt*} 物品读取 GT {@code MTECable} 的字段；测试用注入的假表。
 *
 * <p>id 约定为 OreDict 注册名（如 {@code cableGt01Tin}）；纯逻辑不关心 id 的具体形状，只用于 tie-break 和库存映射。</p>
 */
public final class CableSpec {
    public final String id;
    /** 额定电压。 */
    public final int voltage;
    /** 额定安培（cableGt01=1A、02=2A …）。 */
    public final int maxAmps;
    /** 每米每安培压降。 */
    public final int lossPerMeter;
    /** 是否绝缘；规划只使用绝缘线缆。 */
    public final boolean insulated;
    /** 规格来源（"oredict:cableGt01Tin" / "injected" 等）。 */
    public final String source;

    public CableSpec(String id, int voltage, int maxAmps, int lossPerMeter, boolean insulated) {
        this(id, voltage, maxAmps, lossPerMeter, insulated, "injected");
    }

    public CableSpec(String id, int voltage, int maxAmps, int lossPerMeter, boolean insulated, String source) {
        if (id == null || id.isEmpty()) throw new IllegalArgumentException("cable id must not be empty");
        this.id = id;
        this.voltage = Math.max(0, voltage);
        this.maxAmps = Math.max(1, maxAmps);
        this.lossPerMeter = Math.max(0, lossPerMeter);
        this.insulated = insulated;
        this.source = source == null ? "" : source;
    }

    /** 是否绝缘且电压/电流额定都不低于要求。 */
    public boolean adequateFor(int requiredVoltage, int requiredAmps) {
        return insulated && voltage >= requiredVoltage && maxAmps >= requiredAmps;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CableSpec)) return false;
        CableSpec that = (CableSpec) o;
        return voltage == that.voltage && maxAmps == that.maxAmps && lossPerMeter == that.lossPerMeter
                && insulated == that.insulated && id.equals(that.id) && source.equals(that.source);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, voltage, maxAmps, lossPerMeter, insulated, source);
    }

    @Override
    public String toString() {
        return "CableSpec{" + id + " " + voltage + "V/" + maxAmps + "A loss=" + lossPerMeter
                + (insulated ? " insulated" : " BARE") + "}";
    }
}
