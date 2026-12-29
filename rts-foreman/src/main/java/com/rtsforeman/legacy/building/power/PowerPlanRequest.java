package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code PowerPlanner.plan(...)} 的输入配置（不可变，Builder 构建）。默认值与设计 5.1 一致：
 * 横向裕量 8、垂直裕量 4、单路最长 48、每 ticket 最多 256 格线缆、节点上限 60_000、安培安全系数 0.8、
 * 允许共享干线、不允许欠压容忍、L 形优先。
 *
 * <p>horizontalMargin/verticalMargin 是给探针（MinecraftPowerGrid）扩充网格边界用的声明值；
 * 纯规划器只信任传入的 {@link PowerGrid} 边界。{@code maxNodes} 是整张 ticket 所有 A* 搜索的
 * 展开节点总预算（L 形枚举不计）；{@code ampSafety} 只作用于电源可分配安培额度（线缆按实际叠加安培选型）；
 * {@code maxCablePerTicket} 按去重后的线缆格数计（共享干线格只算一次）。</p>
 */
public final class PowerPlanRequest {
    public final List<PowerDemand> demands;
    public final int horizontalMargin;
    public final int verticalMargin;
    public final int maxRouteLength;
    public final int maxCablePerTicket;
    public final int maxNodes;
    public final double ampSafety;
    public final boolean allowTrunkShare;
    public final boolean allowBrownout;
    public final boolean preferLShape;
    /** 已经由其它 ticket/外部预占的源安培（sourcePos → amps）。 */
    public final Map<BlockPos3, Integer> alreadyReservedAmps;

    private PowerPlanRequest(Builder b) {
        this.demands = Collections.unmodifiableList(new ArrayList<>(b.demands));
        this.horizontalMargin = Math.max(0, b.horizontalMargin);
        this.verticalMargin = Math.max(0, b.verticalMargin);
        this.maxRouteLength = Math.max(1, b.maxRouteLength);
        this.maxCablePerTicket = Math.max(0, b.maxCablePerTicket);
        this.maxNodes = Math.max(1, b.maxNodes);
        this.ampSafety = b.ampSafety;
        this.allowTrunkShare = b.allowTrunkShare;
        this.allowBrownout = b.allowBrownout;
        this.preferLShape = b.preferLShape;
        Map<BlockPos3, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<BlockPos3, Integer> e : b.alreadyReservedAmps.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) copy.put(e.getKey(), e.getValue());
        }
        this.alreadyReservedAmps = Collections.unmodifiableMap(copy);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static PowerPlanRequest of(List<PowerDemand> demands) {
        return builder().demands(demands).build();
    }

    public static final class Builder {
        private final List<PowerDemand> demands = new ArrayList<>();
        private int horizontalMargin = 8;
        private int verticalMargin = 4;
        private int maxRouteLength = 48;
        private int maxCablePerTicket = 256;
        private int maxNodes = 60_000;
        private double ampSafety = 0.8;
        private boolean allowTrunkShare = true;
        private boolean allowBrownout = false;
        private boolean preferLShape = true;
        private final Map<BlockPos3, Integer> alreadyReservedAmps = new LinkedHashMap<>();

        private Builder() {}

        public Builder demands(List<PowerDemand> list) {
            this.demands.clear();
            if (list != null) for (PowerDemand d : list) if (d != null) this.demands.add(d);
            return this;
        }

        public Builder addDemand(PowerDemand d) {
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

        public Builder maxCablePerTicket(int v) {
            this.maxCablePerTicket = v;
            return this;
        }

        public Builder maxNodes(int v) {
            this.maxNodes = v;
            return this;
        }

        public Builder ampSafety(double v) {
            this.ampSafety = v;
            return this;
        }

        public Builder allowTrunkShare(boolean v) {
            this.allowTrunkShare = v;
            return this;
        }

        public Builder allowBrownout(boolean v) {
            this.allowBrownout = v;
            return this;
        }

        public Builder preferLShape(boolean v) {
            this.preferLShape = v;
            return this;
        }

        /** 外部预占：sourcePos → 已占安培。 */
        public Builder alreadyReservedAmps(Map<BlockPos3, Integer> reserved) {
            this.alreadyReservedAmps.clear();
            if (reserved != null) {
                for (Map.Entry<BlockPos3, Integer> e : reserved.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) this.alreadyReservedAmps.put(e.getKey(), e.getValue());
                }
            }
            return this;
        }

        public PowerPlanRequest build() {
            return new PowerPlanRequest(this);
        }
    }
}
