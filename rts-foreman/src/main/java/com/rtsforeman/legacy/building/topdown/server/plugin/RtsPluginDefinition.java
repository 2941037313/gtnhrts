package com.rtsforeman.legacy.building.topdown.server.plugin;

import com.rtsforeman.legacy.building.topdown.server.progression.RtsFeature;
import com.rtsforeman.legacy.building.topdown.server.service.mining.RangeMiningHarvestTier;
import net.minecraft.util.ResourceLocation;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * 单个可安装 RTS 插件物品的不可变目录定义条目。
 *
 * <p>该定义仅持有面向平衡性的元数据：插件物品 ID、其解锁的功能门控、互斥家族
 * 以及数值半径加成；不负责玩家背包变更、持久化、网络通信或 UI 布局。
 */
public final class RtsPluginDefinition {
    private final ResourceLocation id;
    private final ResourceLocation itemId;
    private final RtsPluginFamily family;
    private final Set<RtsFeature> features;
    private final int radiusBlocks;
    private final boolean fieldDeployment;
    private final RangeMiningHarvestTier harvestTier;

    public RtsPluginDefinition(ResourceLocation id, ResourceLocation itemId, RtsPluginFamily family,
            Set<RtsFeature> features, int radiusBlocks, boolean fieldDeployment) {
        this(id, itemId, family, features, radiusBlocks, fieldDeployment, null);
    }

    public RtsPluginDefinition(ResourceLocation id, ResourceLocation itemId, RtsPluginFamily family,
            Set<RtsFeature> features, int radiusBlocks, boolean fieldDeployment,
            RangeMiningHarvestTier harvestTier) {
        this.id = id;
        this.itemId = itemId;
        this.family = family == null ? RtsPluginFamily.UNIQUE : family;
        this.features = features == null || features.isEmpty()
                ? Collections.emptySet()
                : Collections.unmodifiableSet(EnumSet.copyOf(features));
        this.radiusBlocks = Math.max(0, radiusBlocks);
        this.fieldDeployment = fieldDeployment;
        this.harvestTier = harvestTier;
    }

    public ResourceLocation id() {
        return id;
    }

    public ResourceLocation itemId() {
        return itemId;
    }

    public RtsPluginFamily family() {
        return family;
    }

    public Set<RtsFeature> features() {
        return features;
    }

    public int radiusBlocks() {
        return radiusBlocks;
    }

    public boolean fieldDeployment() {
        return fieldDeployment;
    }

    public RangeMiningHarvestTier harvestTier() {
        return harvestTier;
    }

    public boolean enables(RtsFeature feature) {
        return feature != null && features.contains(feature);
    }
}
