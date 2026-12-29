package com.rtsforeman.legacy.api.ui;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.PassiveBlacklistStore;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;

import java.util.List;
import java.util.Set;

/**
 * 涵盖运行时动态可调箱子/容器读取范围、黑名单 / 白名单 / 混合过滤模式
 * 以及被动产线黑名单保护的完整 UI API。
 */
public final class StorageUiApi {
    private static final StorageUiApi INSTANCE = new StorageUiApi();

    public static final class StorageConfigSnapshot {
        public final StorageAccessConfig.StorageFilterMode mode;
        public final int horizontalRadius;
        public final int verticalRadius;
        public final boolean whitelistRespectsRange;
        public final boolean hybridIncludeInRange;
        public final boolean allowAe2InWhitelistMode;
        public final Set<BlockPos3> whitelistBlocks;
        public final List<PassiveBlacklistStore.Region> whitelistRegions;
        public final Set<BlockPos3> blacklistBlocks;
        public final List<PassiveBlacklistStore.Region> blacklistRegions;
        public final int readableStorageCount;
        public final String summary;

        public StorageConfigSnapshot(StorageAccessConfig.StorageFilterMode mode,
                                     int horizontalRadius,
                                     int verticalRadius,
                                     boolean whitelistRespectsRange,
                                     boolean hybridIncludeInRange,
                                     boolean allowAe2InWhitelistMode,
                                     Set<BlockPos3> whitelistBlocks,
                                     List<PassiveBlacklistStore.Region> whitelistRegions,
                                     Set<BlockPos3> blacklistBlocks,
                                     List<PassiveBlacklistStore.Region> blacklistRegions,
                                     int readableStorageCount,
                                     String summary) {
            this.mode = mode;
            this.horizontalRadius = horizontalRadius;
            this.verticalRadius = verticalRadius;
            this.whitelistRespectsRange = whitelistRespectsRange;
            this.hybridIncludeInRange = hybridIncludeInRange;
            this.allowAe2InWhitelistMode = allowAe2InWhitelistMode;
            this.whitelistBlocks = whitelistBlocks;
            this.whitelistRegions = whitelistRegions;
            this.blacklistBlocks = blacklistBlocks;
            this.blacklistRegions = blacklistRegions;
            this.readableStorageCount = readableStorageCount;
            this.summary = summary != null ? summary : "";
        }
    }

    private StorageUiApi() {}

    public static StorageUiApi get() {
        return INSTANCE;
    }

    public StorageConfigSnapshot getConfig() {
        StorageAccessConfig cfg = StorageAccessConfig.get();
        cfg.ensureLoadedCurrent();
        return new StorageConfigSnapshot(
                cfg.getFilterMode(),
                cfg.getStorageScanRadius(),
                cfg.getStorageScanVerticalRadius(),
                cfg.isWhitelistRespectsRange(),
                cfg.isHybridIncludeInRange(),
                cfg.isAllowAe2WirelessInWhitelistMode(),
                cfg.getWhitelistPositions(),
                cfg.getWhitelistRegions(),
                cfg.getBlacklistPositions(),
                cfg.getBlacklistRegions(),
                StationRegistry.get().getReadableStorageCount(),
                cfg.getStatusSummary());
    }

    public void setFilterMode(StorageAccessConfig.StorageFilterMode mode) {
        StorageAccessConfig.get().setFilterMode(mode);
    }

    public StorageAccessConfig.StorageFilterMode cycleFilterMode() {
        return StorageAccessConfig.get().cycleFilterMode();
    }

    public void setHorizontalRadius(int radius) {
        StorageAccessConfig.get().setStorageScanRadius(radius);
    }

    public int adjustHorizontalRadius(int delta) {
        StorageAccessConfig cfg = StorageAccessConfig.get();
        cfg.setStorageScanRadius(cfg.getStorageScanRadius() + delta);
        return cfg.getStorageScanRadius();
    }

    public void setVerticalRadius(int verticalRadius) {
        StorageAccessConfig.get().setStorageScanVerticalRadius(verticalRadius);
    }

    public int adjustVerticalRadius(int delta) {
        StorageAccessConfig cfg = StorageAccessConfig.get();
        cfg.setStorageScanVerticalRadius(cfg.getStorageScanVerticalRadius() + delta);
        return cfg.getStorageScanVerticalRadius();
    }

    public void setWhitelistRespectsRange(boolean respectsRange) {
        StorageAccessConfig.get().setWhitelistRespectsRange(respectsRange);
    }

    public void setHybridIncludeInRange(boolean includeInRange) {
        StorageAccessConfig.get().setHybridIncludeInRange(includeInRange);
    }

    public void setAllowAe2InWhitelistMode(boolean allow) {
        StorageAccessConfig.get().setAllowAe2WirelessInWhitelistMode(allow);
    }

    // -------------------------------------------------------------------------
    // 仓储白名单与黑名单条目
    // -------------------------------------------------------------------------

    public StorageAccessConfig.TransferMode transferMode(BlockPos3 pos) {
        return StorageAccessConfig.get().transferMode(pos);
    }

    public void setTransferMode(BlockPos3 pos, StorageAccessConfig.TransferMode mode) {
        StorageAccessConfig.get().setTransferMode(pos, mode);
    }

    public boolean toggleWhitelistBlock(BlockPos3 pos) {
        return StorageAccessConfig.get().toggleWhitelistBlock(pos);
    }

    public void addWhitelistBlock(BlockPos3 pos) {
        StorageAccessConfig.get().addWhitelistBlock(pos);
    }

    public void removeWhitelistBlock(BlockPos3 pos) {
        StorageAccessConfig.get().removeWhitelistBlock(pos);
    }

    public void addWhitelistRegion(String label, BlockPos3 corner1, BlockPos3 corner2) {
        if (corner1 == null || corner2 == null) return;
        String lbl = (label == null || label.trim().isEmpty())
                ? RtsI18n.zhEn("白名单仓储区", "Whitelist Storage Zone") : label.trim();
        StorageAccessConfig.get().addWhitelistRegion(new PassiveBlacklistStore.Region(
                lbl, corner1.x, corner1.y, corner1.z, corner2.x, corner2.y, corner2.z));
    }

    public boolean removeWhitelistRegionAt(BlockPos3 pos) {
        return StorageAccessConfig.get().removeWhitelistRegionAt(pos);
    }

    public boolean removeWhitelistRegion(int index) {
        return StorageAccessConfig.get().removeWhitelistRegion(index);
    }

    public void clearWhitelist() {
        StorageAccessConfig.get().clearWhitelist();
    }

    public boolean toggleBlacklistBlock(BlockPos3 pos) {
        return StorageAccessConfig.get().toggleBlacklistBlock(pos);
    }

    public void addBlacklistBlock(BlockPos3 pos) {
        StorageAccessConfig.get().addBlacklistBlock(pos);
    }

    public void removeBlacklistBlock(BlockPos3 pos) {
        StorageAccessConfig.get().removeBlacklistBlock(pos);
    }

    public void addBlacklistRegion(String label, BlockPos3 corner1, BlockPos3 corner2) {
        if (corner1 == null || corner2 == null) return;
        String lbl = (label == null || label.trim().isEmpty())
                ? RtsI18n.zhEn("黑名单仓储区", "Blacklist Storage Zone") : label.trim();
        StorageAccessConfig.get().addBlacklistRegion(new PassiveBlacklistStore.Region(
                lbl, corner1.x, corner1.y, corner1.z, corner2.x, corner2.y, corner2.z));
    }

    public boolean removeBlacklistRegionAt(BlockPos3 pos) {
        return StorageAccessConfig.get().removeBlacklistRegionAt(pos);
    }

    public boolean removeBlacklistRegion(int index) {
        return StorageAccessConfig.get().removeBlacklistRegion(index);
    }

    public void clearBlacklist() {
        StorageAccessConfig.get().clearBlacklist();
    }

    public boolean isStorageReadable(BlockPos3 pos) {
        Minecraft mc = Minecraft.getMinecraft();
        BlockPos3 feet = (mc != null && mc.thePlayer != null)
                ? InputOverrideHandler.getPlayerFeet(mc.thePlayer) : null;
        return StorageAccessConfig.get().isStorageReadable(pos, feet);
    }

    public boolean isInWhitelist(BlockPos3 pos) {
        return StorageAccessConfig.get().isInStorageWhitelist(pos);
    }

    public boolean isInBlacklist(BlockPos3 pos) {
        return StorageAccessConfig.get().isInStorageBlacklist(pos);
    }

    public boolean isWhitelistCovered() {
        return StorageAccessConfig.get().isWhitelistCovered();
    }

    public UiActionResult clearStorageBlock(BlockPos3 pos) {
        if (pos == null) {
            return UiActionResult.fail("NO_TARGET", RtsI18n.zhEn("准星未指向任何方块。", "Aim at a block first."));
        }
        if (!StorageAccessConfig.get().clearStorageBlock(pos)) {
            return UiActionResult.fail("NOT_MARKED", RtsI18n.zhEn("这格没有仓储黑白名单标记 ", "No storage mark at ") + pos);
        }
        return UiActionResult.ok(RtsI18n.zhEn("已清除这格的仓储黑白名单标记 ", "Cleared storage mark at ") + pos);
    }

    public UiActionResult clearLookedBlockLists() {
        return clearStorageBlock(WorldNavUiApi.get().getLookedBlockPos());
    }

    public UiActionResult toggleLookedBlockWhitelist() {
        BlockPos3 pos = WorldNavUiApi.get().getLookedBlockPos();
        if (pos == null) return UiActionResult.fail("NO_TARGET", RtsI18n.zhEn("准星未指向任何方块。", "Crosshair is not pointing at any block."));
        boolean added = toggleWhitelistBlock(pos);
        return UiActionResult.ok((added
                ? RtsI18n.zhEn("已加入存储白名单: ", "Added to storage whitelist: ")
                : RtsI18n.zhEn("已移出存储白名单: ", "Removed from storage whitelist: ")) + pos);
    }

    public UiActionResult toggleLookedBlockBlacklist() {
        BlockPos3 pos = WorldNavUiApi.get().getLookedBlockPos();
        if (pos == null) return UiActionResult.fail("NO_TARGET", RtsI18n.zhEn("准星未指向任何方块。", "Crosshair is not pointing at any block."));
        boolean added = toggleBlacklistBlock(pos);
        return UiActionResult.ok((added
                ? RtsI18n.zhEn("已加入存储黑名单: ", "Added to storage blacklist: ")
                : RtsI18n.zhEn("已移出存储黑名单: ", "Removed from storage blacklist: ")) + pos);
    }

    // -------------------------------------------------------------------------
    // 被动产线保护黑名单
    // -------------------------------------------------------------------------

    public Set<BlockPos3> getPassiveBlockedBlocks() {
        PassiveBlacklistStore.get().ensureLoadedCurrent();
        return PassiveBlacklistStore.get().getBlockedPositions();
    }

    public List<PassiveBlacklistStore.Region> getPassiveBlockedRegions() {
        PassiveBlacklistStore.get().ensureLoadedCurrent();
        return PassiveBlacklistStore.get().getBlockedRegions();
    }

    public boolean togglePassiveBlock(BlockPos3 pos) {
        return PassiveBlacklistStore.get().toggleBlock(pos);
    }

    public void addPassiveBlock(BlockPos3 pos) {
        PassiveBlacklistStore.get().addBlock(pos);
    }

    public void removePassiveBlock(BlockPos3 pos) {
        PassiveBlacklistStore.get().removeBlock(pos);
    }

    public void addPassiveRegion(String label, BlockPos3 corner1, BlockPos3 corner2) {
        if (corner1 == null || corner2 == null) return;
        String lbl = (label == null || label.trim().isEmpty())
                ? RtsI18n.zhEn("被动产线保护区", "Passive Line Protection Zone") : label.trim();
        PassiveBlacklistStore.get().addRegion(new PassiveBlacklistStore.Region(
                lbl, corner1.x, corner1.y, corner1.z, corner2.x, corner2.y, corner2.z));
    }

    public boolean removePassiveRegionAt(BlockPos3 pos) {
        return PassiveBlacklistStore.get().removeRegionAt(pos);
    }

    public boolean removePassiveRegion(int index) {
        return PassiveBlacklistStore.get().removeRegion(index);
    }

    public void clearPassiveRegions() {
        PassiveBlacklistStore.get().clearRegions();
    }
}
