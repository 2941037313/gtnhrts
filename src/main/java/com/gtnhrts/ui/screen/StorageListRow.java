package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.StorageUiApi;
import com.gtnhrts.api.ui.StorageUiApi.StorageConfigSnapshot;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.MachineRule;
import com.gtnhrts.world.PassiveBlacklistStore.Region;

import java.util.ArrayList;
import java.util.List;

/** 名单页的单格或区域。只列出显式单格，不把大框展开为逐格列表。 */
record StorageListRow(Kind kind, BlockPos3 block, Region region) {
    enum Kind { WHITELIST, BLACKLIST, PASSIVE, MACHINE_ALLOW, MACHINE_DENY }

    static List<StorageListRow> all(StorageUiApi storage, StorageAccessConfig rules) {
        List<StorageListRow> rows = from(storage.getConfig(), storage.getPassiveBlockedRegions());
        for (BlockPos3 p : storage.getPassiveBlockedBlocks()) rows.add(new StorageListRow(Kind.PASSIVE, p, null));
        for (BlockPos3 p : rules.machineMarks(MachineRule.WHITELIST)) rows.add(new StorageListRow(Kind.MACHINE_ALLOW, p, null));
        for (BlockPos3 p : rules.machineMarks(MachineRule.BLACKLIST)) rows.add(new StorageListRow(Kind.MACHINE_DENY, p, null));
        return rows;
    }

    static List<StorageListRow> from(StorageConfigSnapshot cfg, List<Region> passive) {
        List<StorageListRow> rows = new ArrayList<>();
        for (BlockPos3 pos : cfg.whitelistBlocks) rows.add(new StorageListRow(Kind.WHITELIST, pos, null));
        for (Region r : cfg.whitelistRegions) rows.add(new StorageListRow(Kind.WHITELIST, null, r));
        for (BlockPos3 pos : cfg.blacklistBlocks) rows.add(new StorageListRow(Kind.BLACKLIST, pos, null));
        for (Region r : cfg.blacklistRegions) rows.add(new StorageListRow(Kind.BLACKLIST, null, r));
        for (Region r : passive) rows.add(new StorageListRow(Kind.PASSIVE, null, r));
        return rows;
    }

    String label() {
        return block == null ? region.label : RtsI18n.zhEn("单格标记", "Single block");
    }

    String coordinates() {
        return block != null ? block.toString() : bounds(region);
    }

    static String bounds(Region region) {
        long width = (long) region.maxX - region.minX + 1;
        long height = (long) region.maxY - region.minY + 1;
        long depth = (long) region.maxZ - region.minZ + 1;
        return "[" + region.minX + "," + region.minY + "," + region.minZ
                + " → " + region.maxX + "," + region.maxY + "," + region.maxZ
                + "] · " + width + "×" + height + "×" + depth;
    }

    UiActionResult remove(StorageUiApi storage) {
        // 快照更新前可能发生了换色或切框。按原对象重新定位，不能沿用之前的行号。
        boolean removed;
        if (kind == Kind.MACHINE_ALLOW || kind == Kind.MACHINE_DENY) {
            StorageAccessConfig rules = StorageAccessConfig.get();
            MachineRule old = kind == Kind.MACHINE_ALLOW ? MachineRule.WHITELIST : MachineRule.BLACKLIST;
            if (rules.machineRule(block) != old) return stale();
            rules.setMachineRule(block, MachineRule.DEFAULT);
            return UiActionResult.ok(RtsI18n.zhEn("已移除机器标记 ", "Machine mark cleared ") + block);
        }
        if (kind == Kind.PASSIVE && block != null) {
            if (!storage.getPassiveBlockedBlocks().contains(block)) return stale();
            storage.removePassiveBlock(block);
            return UiActionResult.ok(RtsI18n.zhEn("已移除单格保护 ", "Protection cleared ") + block);
        }
        if (kind == Kind.PASSIVE) {
            removed = storage.removePassiveRegion(storage.getPassiveBlockedRegions().indexOf(region));
        } else {
            StorageConfigSnapshot current = storage.getConfig();
            boolean white = kind == Kind.WHITELIST;
            if (block != null) {
                if ((white ? current.whitelistBlocks : current.blacklistBlocks).contains(block)) {
                    return storage.clearStorageBlock(block);
                }
                return stale();
            }
            removed = white ? storage.removeWhitelistRegion(current.whitelistRegions.indexOf(region))
                    : storage.removeBlacklistRegion(current.blacklistRegions.indexOf(region));
        }
        if (!removed) return stale();
        return UiActionResult.ok(RtsI18n.zhEn("已删除 3D 区域 ", "Deleted 3D region ") + region.label);
    }

    private static UiActionResult stale() {
        return UiActionResult.fail("LIST_CHANGED", RtsI18n.zhEn("名单已更新，请重新选择", "List updated. Select the entry again."));
    }
}
