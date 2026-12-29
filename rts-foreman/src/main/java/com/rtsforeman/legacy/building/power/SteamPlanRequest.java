package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code SteamPlanner.plan(...)} 的输入配置（不可变，Builder 构建）。
 *
 * <p>默认值与 {@link PowerPlanRequest} 对齐（横 8/竖 4 边距、单路最长 48、每 ticket 最多 256 格管道、
 * 节点上限 60_000、允许共享干线、L 形优先），另有蒸汽专用的：{@code capacitySafety}（源额定 L/t 的
 * 可分配比例，默认 1.0——锅炉额定值本身就是持续产能、管道的实测吞吐是硬上限，因此不像供电那样默认打 8 折）、
 * {@code steamTemperature}（默认 400 K，来自 GTNH 蒸汽温度）与 {@code alreadyReservedLt}
 * （其它 ticket 已预占的源 L/t）。</p>
 */
public final class SteamPlanRequest {
    public final List<SteamDemand> demands;
    public final int horizontalMargin;
    public final int verticalMargin;
    public final int maxRouteLength;
    public final int maxPipePerTicket;
    public final int maxNodes;
    public final double capacitySafety;
    public final boolean allowTrunkShare;
    public final boolean preferLShape;
    /** 要求的蒸汽温度（K）；管道的 heatResistance 必须 ≥ 它。 */
    public final int steamTemperature;
    /** 外部已预占的源 L/t（sourcePos → L/t）。 */
    public final Map<BlockPos3, Long> alreadyReservedLt;

    private SteamPlanRequest(Builder b) {
        this.demands = Collections.unmodifiableList(new ArrayList<>(b.demands));
        this.horizontalMargin = Math.max(0, b.horizontalMargin);
        this.verticalMargin = Math.max(0, b.verticalMargin);
        this.maxRouteLength = Math.max(1, b.maxRouteLength);
        this.maxPipePerTicket = Math.max(0, b.maxPipePerTicket);
        this.maxNodes = Math.max(1, b.maxNodes);
        this.capacitySafety = b.capacitySafety;
        this.allowTrunkShare = b.allowTrunkShare;
        this.preferLShape = b.preferLShape;
        this.steamTemperature = Math.max(0, b.steamTemperature);
        Map<BlockPos3, Long> copy = new LinkedHashMap<>();
        for (Map.Entry<BlockPos3, Long> e : b.alreadyReservedLt.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0L) copy.put(e.getKey(), e.getValue());
        }
        this.alreadyReservedLt = Collections.unmodifiableMap(copy);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static SteamPlanRequest of(List<SteamDemand> demands) {
        return builder().demands(demands).build();
    }

    public static final class Builder {
        private final List<SteamDemand> demands = new ArrayList<>();
        private int horizontalMargin = 8;
        private int verticalMargin = 4;
        private int maxRouteLength = 48;
        private int maxPipePerTicket = 256;
        private int maxNodes = 60_000;
        private double capacitySafety = 1.0;
        private boolean allowTrunkShare = true;
        private boolean preferLShape = true;
        private int steamTemperature = SteamMath.DEFAULT_STEAM_TEMPERATURE;
        private final Map<BlockPos3, Long> alreadyReservedLt = new LinkedHashMap<>();

        private Builder() {}

        public Builder demands(List<SteamDemand> list) {
            this.demands.clear();
            if (list != null) for (SteamDemand d : list) if (d != null) this.demands.add(d);
            return this;
        }

        public Builder addDemand(SteamDemand d) {
            if (d != null) this.demands.add(d);
            return this;
        }

        public Builder horizontalMargin(int v) {
            this.horizontalMargin = v;
            return this;
        }

        public Builder verticalMargin(int v) {
            this.verticalMargin = v;
            return this;
        }

        public Builder maxRouteLength(int v) {
            this.maxRouteLength = v;
            return this;
        }

        public Builder maxPipePerTicket(int v) {
            this.maxPipePerTicket = v;
            return this;
        }

        public Builder maxNodes(int v) {
            this.maxNodes = v;
            return this;
        }

        public Builder capacitySafety(double v) {
            this.capacitySafety = v;
            return this;
        }

        public Builder allowTrunkShare(boolean v) {
            this.allowTrunkShare = v;
            return this;
        }

        public Builder preferLShape(boolean v) {
            this.preferLShape = v;
            return this;
        }

        public Builder steamTemperature(int v) {
            this.steamTemperature = v;
            return this;
        }

        /** 外部预占：sourcePos → 已占 L/t。 */
        public Builder alreadyReservedLt(Map<BlockPos3, Long> reserved) {
            this.alreadyReservedLt.clear();
            if (reserved != null) {
                for (Map.Entry<BlockPos3, Long> e : reserved.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) this.alreadyReservedLt.put(e.getKey(), e.getValue());
                }
            }
            return this;
        }

        public SteamPlanRequest build() {
            return new SteamPlanRequest(this);
        }
    }
}
