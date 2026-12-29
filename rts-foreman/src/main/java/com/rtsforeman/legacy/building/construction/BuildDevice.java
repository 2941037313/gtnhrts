package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.world.StationType;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.Objects;

/**
 * 建设 Tab 的设备目录条目：把「要造什么」映射到物品、放置规则与建成后的站点类型。
 *
 * <p>S0 只有熔炉；后续阶段（S1 起）可在 {@link BuildDeviceCatalog} 中继续登记单方块/多方块设备。</p>
 */
public final class BuildDevice {
    /** 放置朝向策略：面向玩家、固定方向、或无朝向要求。 */
    public enum FacingPolicy {
        /** 机器正面朝向玩家（放置时由站址指向玩家水平方向）。 */
        PLAYER,
        /** 使用 {@link #fixedFacing}。 */
        FIXED,
        /** 无朝向要求（UNKNOWN）。 */
        NONE
    }

    /** 稳定设备 ID（订单持久化用），如 {@code furnace}。 */
    public final String id;
    public final String displayName;
    /** 需要备料/合成/放置的物品键（如 {@code minecraft:furnace@0}）。 */
    public final ItemKey itemKey;
    /** 站点/配方机器 ID（如 {@code vanilla:furnace}）。 */
    public final String stationType;
    /** {@link StationType} 枚举名（如 {@code VANILLA_FURNACE}），用于放后确认；可空。 */
    public final String stationKind;
    public final int sizeX, sizeY, sizeZ;
    /** S0 始终要求目标位置下方一格为实心支撑。 */
    public final boolean requiresSupportBelow;
    public final FacingPolicy facingPolicy;
    /** {@link FacingPolicy#FIXED} 时的朝向；其余情况为 UNKNOWN。 */
    public final ForgeDirection fixedFacing;
    public final boolean enabled;
    /** 展示用配方/材料概要。 */
    public final String buildHint;
    /** 单次下单默认数量（S0 固定 1）。 */
    public final int defaultCount;
    /** 机器等级（1=LV…；0=不适用/未知，例如原版熔炉）。用于「缺机器 → 选一台够级的」（S1）。 */
    public final int tier;
    /** S3：是否为 GT 多方块控制器（结构由 StructureLib 蓝图读取，站点 kind = GT_MULTIBLOCK）。 */
    public final boolean multiblock;
    /**
     * S3：等级是否由运行期能源仓决定（多方块控制器没有固定 tier）。
     * true 时 {@code forMachine(machineId, minTier)} 不做静态 tier 比较。
     */
    public final boolean tierFlexible;

    public BuildDevice(String id, String displayName, ItemKey itemKey,
                       String stationType, String stationKind,
                       int sizeX, int sizeY, int sizeZ,
                       boolean requiresSupportBelow,
                       FacingPolicy facingPolicy, ForgeDirection fixedFacing,
                       boolean enabled, String buildHint, int defaultCount) {
        this(id, displayName, itemKey, stationType, stationKind, sizeX, sizeY, sizeZ, requiresSupportBelow,
                facingPolicy, fixedFacing, enabled, buildHint, defaultCount, 0);
    }

    public BuildDevice(String id, String displayName, ItemKey itemKey,
                       String stationType, String stationKind,
                       int sizeX, int sizeY, int sizeZ,
                       boolean requiresSupportBelow,
                       FacingPolicy facingPolicy, ForgeDirection fixedFacing,
                       boolean enabled, String buildHint, int defaultCount, int tier) {
        this(id, displayName, itemKey, stationType, stationKind, sizeX, sizeY, sizeZ, requiresSupportBelow,
                facingPolicy, fixedFacing, enabled, buildHint, defaultCount, tier, false, false);
    }

    /** S3 完整构造：在 S1 构造之后追加 {@code multiblock} / {@code tierFlexible}（旧调用保持兼容）。 */
    public BuildDevice(String id, String displayName, ItemKey itemKey,
                       String stationType, String stationKind,
                       int sizeX, int sizeY, int sizeZ,
                       boolean requiresSupportBelow,
                       FacingPolicy facingPolicy, ForgeDirection fixedFacing,
                       boolean enabled, String buildHint, int defaultCount, int tier,
                       boolean multiblock, boolean tierFlexible) {
        if (id == null || id.trim().isEmpty()) throw new IllegalArgumentException("device id is required");
        this.id = id.trim();
        this.displayName = displayName == null || displayName.trim().isEmpty() ? this.id : displayName.trim();
        this.itemKey = Objects.requireNonNull(itemKey, "itemKey");
        this.stationType = stationType == null ? "" : stationType.trim();
        this.stationKind = stationKind == null || stationKind.trim().isEmpty() ? null : stationKind.trim();
        this.sizeX = Math.max(1, sizeX);
        this.sizeY = Math.max(1, sizeY);
        this.sizeZ = Math.max(1, sizeZ);
        this.requiresSupportBelow = requiresSupportBelow;
        this.facingPolicy = facingPolicy == null ? FacingPolicy.NONE : facingPolicy;
        this.fixedFacing = fixedFacing == null ? ForgeDirection.UNKNOWN : fixedFacing;
        this.enabled = enabled;
        this.buildHint = buildHint == null ? "" : buildHint;
        this.defaultCount = Math.max(1, defaultCount);
        this.tier = Math.max(0, tier);
        this.multiblock = multiblock;
        this.tierFlexible = tierFlexible || multiblock;
    }

    public boolean isMultiblock() {
        return multiblock;
    }

    /**
     * S3：持久化后校验 GT 版本变化导致蓝图变化的稳定结构 id（与 extractor 的 blueprint.id 一致：
     * {@code "gt5u:" + itemKey.canonicalKey()}）。非多方块/无 key 时返回空串。
     */
    public String structureId() {
        return multiblock && itemKey != null ? "gt5u:" + itemKey.canonicalKey() : "";
    }

    public boolean isSingleBlock() {
        return sizeX == 1 && sizeY == 1 && sizeZ == 1;
    }

    public boolean requiresFacing() {
        return facingPolicy != FacingPolicy.NONE;
    }

    /**
     * 判断已登记的站点是否就是本设备。优先比对 {@link StationType} 枚举名，其次比对机器/配方 ID。
     */
    public boolean matchesStation(StationType type, String machineId) {
        if (stationKind != null && type != null && stationKind.equalsIgnoreCase(type.name())) {
            // 所有 GT 单方块共用 GT_SINGLEBLOCK 这个 StationType：必须再核对 recipe map（machineId），
            // 否则放一台研磨机也能被当成「电解机已登记」。多方块同理（S3）。
            if (type == StationType.GT_SINGLEBLOCK || type == StationType.GT_MULTIBLOCK) {
                return !stationType.isEmpty() && stationType.equals(machineId);
            }
            return true;
        }
        return !stationType.isEmpty() && machineId != null && stationType.equals(machineId);
    }

    @Override
    public String toString() {
        return "BuildDevice{" + id + " -> " + itemKey.canonicalKey() + " station=" + stationType
                + " kind=" + stationKind + " size=" + sizeX + "x" + sizeY + "x" + sizeZ
                + " support=" + requiresSupportBelow + " facing=" + facingPolicy + "}";
    }
}
