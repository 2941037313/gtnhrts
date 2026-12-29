package com.rtsforeman.legacy.building.construction;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 排式布局策略注册表（显式登记，不用反射 / 不扫包）。
 *
 * <p>默认只登记一个：{@link GtSingleBlockRowPolicy}（GT 单方块，每排 8 台）。
 * 熔炉 / 工作台 / 炼药锅 / 其他 mod 的机器 → 现在查不到策略（返回 null），不套 GT 的规则；
 * 以后给它们各自写一个 {@link RowLayoutPolicy} 并 {@link #register(RowLayoutPolicy)} 进来即可。
 * 设置里可以按设备指定策略 id（{@link #byId(String)}）。</p>
 */
public final class RowLayoutPolicies {
    private static final List<RowLayoutPolicy> REGISTRY = new ArrayList<>();

    static {
        resetToDefaults();
    }

    private RowLayoutPolicies() {}

    /** 清空并放回内置默认策略（测试用）。 */
    public static synchronized void resetToDefaults() {
        REGISTRY.clear();
        REGISTRY.add(new GtSingleBlockRowPolicy());
        // 2026-12-24 用户定：熔炉 3 层×8、箱子 3 层×6（箱间 1 格空）；其余没有特殊设定的单方块 = 默认单层 8 台（贴地）。
        REGISTRY.add(new FurnaceStackedRowPolicy());
        REGISTRY.add(new ChestGappedRowPolicy());
        REGISTRY.add(new DefaultSingleBlockRowPolicy());
    }

    /** 登记一个策略（同 id 旧策略被替换；参数校验失败抛 IllegalArgumentException）。 */
    public static synchronized void register(RowLayoutPolicy policy) {
        if (policy == null || policy.id() == null || policy.id().trim().isEmpty()) {
            throw new IllegalArgumentException("policy id must not be empty");
        }
        REGISTRY.removeIf(p -> p.id().equals(policy.id()));
        REGISTRY.add(policy);
    }

    public static synchronized List<RowLayoutPolicy> all() {
        return Collections.unmodifiableList(new ArrayList<>(REGISTRY));
    }

    /** 按 id 查（设置里存的策略 id）。 */
    public static synchronized RowLayoutPolicy byId(String id) {
        if (id == null) return null;
        for (RowLayoutPolicy p : REGISTRY) if (p.id().equals(id)) return p;
        return null;
    }

    /** 给这台设备找策略：先匹配到的专用策略；都不认领 → 默认单方块策略（单层 8 台，贴地）；多方块 → null。 */
    public static synchronized RowLayoutPolicy forDevice(BuildDevice device) {
        if (device == null) return null;
        ensureBuiltInDefaults();
        RowLayoutPolicy fallback = null;
        for (RowLayoutPolicy p : REGISTRY) {
            if (p instanceof DefaultSingleBlockRowPolicy) {
                if (fallback == null) fallback = p;
                continue; // 通用兜底放最后，不能抢在以后新登记的专用策略前面
            }
            try {
                if (p.matches(device)) return p;
            } catch (Throwable ignored) {
            }
        }
        if (fallback != null) {
            try {
                if (fallback.matches(device)) return fallback;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * 保险：内置的默认单方块策略不在登记表里就补回内置默认。
     * 热部署时静态字段不会重跑初始化（REGISTRY 还是旧的只有 gt.singleblock），第一次 forDevice 会走到这里自愈。
     */
    private static void ensureBuiltInDefaults() {
        boolean hasDefault = false;
        for (RowLayoutPolicy p : REGISTRY) if (p instanceof DefaultSingleBlockRowPolicy) hasDefault = true;
        if (!hasDefault) {
            resetToDefaults();
            return;
        }
        // 2026-12-24 修正：熔炉 / 箱子改成从第一层（floorY+1）开始堆。热重载的旧实例的几何字段还是旧值（2），
        // 重新加载类不会重跑构造器 → 这里做签名校验，不匹配就重建一批内置策略。
        for (RowLayoutPolicy p : REGISTRY) {
            if ((p instanceof FurnaceStackedRowPolicy || p instanceof ChestGappedRowPolicy)
                    && p.machineYFromFloor(0) != 1) {
                resetToDefaults();
                return;
            }
        }
    }
}
