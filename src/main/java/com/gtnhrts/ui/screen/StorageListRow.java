package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.StorageUiApi;
import com.gtnhrts.api.ui.StorageUiApi.StorageConfigSnapshot;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.MachineRule;
import com.gtnhrts.world.StorageAccessConfig.MarkList;
import com.gtnhrts.world.PassiveBlacklistStore.Region;

import java.util.ArrayList;
import java.util.List;

/** 已保存的单格或区域。只列出显式单格，不把大框展开为逐格列表。 */
record StorageListRow(Kind kind, BlockPos3 block, Region region) {
    Region highlightBounds() {
        return region != null ? region : new Region("", block.x, block.y, block.z, block.x, block.y, block.z);
    }

    enum Kind {
        MACHINE_ALLOW(MarkList.MACHINE_ALLOW),
        MACHINE_DENY(MarkList.MACHINE_DENY),
        WHITELIST(MarkList.STORAGE_ALLOW),
        BLACKLIST(MarkList.STORAGE_DENY),
        PASSIVE(null);

        final MarkList list;

        Kind(MarkList list) {
            this.list = list;
        }

        String title() {
            return switch (this) {
                case MACHINE_ALLOW -> RtsI18n.zhEn("允许使用的机器", "Allowed machines");
                case MACHINE_DENY -> RtsI18n.zhEn("已移除的机器", "Removed machines");
                case WHITELIST -> RtsI18n.zhEn("允许使用的仓储", "Allowed storage");
                case BLACKLIST -> RtsI18n.zhEn("已移除的仓储", "Removed storage");
                case PASSIVE -> RtsI18n.zhEn("产线保护", "Line protection");
            };
        }
    }

    String customName(StorageAccessConfig rules) {
        if (region != null) return label();
        return kind.list == null ? "" : rules.blockLabel(kind.list, block);
    }

    boolean rename(StorageAccessConfig rules, String name) {
        return kind.list != null && rules.renameMark(kind.list, block, region, name);
    }

    static List<StorageListRow> all(StorageUiApi storage, StorageAccessConfig rules) {
        List<StorageListRow> rows = from(storage.getConfig(), storage.getPassiveBlockedRegions());
        for (BlockPos3 p : storage.getPassiveBlockedBlocks()) rows.add(new StorageListRow(Kind.PASSIVE, p, null));
        for (BlockPos3 p : rules.machineMarks(MachineRule.WHITELIST)) rows.add(new StorageListRow(Kind.MACHINE_ALLOW, p, null));
        for (BlockPos3 p : rules.machineMarks(MachineRule.BLACKLIST)) rows.add(new StorageListRow(Kind.MACHINE_DENY, p, null));
        for (Region r : rules.machineRegions(MachineRule.WHITELIST)) rows.add(new StorageListRow(Kind.MACHINE_ALLOW, null, r));
        for (Region r : rules.machineRegions(MachineRule.BLACKLIST)) rows.add(new StorageListRow(Kind.MACHINE_DENY, null, r));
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
        if (block != null) return RtsI18n.zhEn("单格标记", "Single block");
        // Recognise only the exact default captions written by earlier versions. Never rename saved regions.
        boolean generated = switch (kind) {
            case MACHINE_ALLOW -> matches(region, "机器白名单", "机器白名单区", "Allowed machines", "Allow Machines");
            case MACHINE_DENY -> matches(region, "机器黑名单", "机器黑名单区", "Blocked machines", "Deny Machines");
            case WHITELIST -> matches(region, "白名单仓储区", "仓储白名单区", "Whitelist Storage Zone", "Allow Storage");
            case BLACKLIST -> matches(region, "黑名单仓储区", "仓储黑名单区", "Blacklist Storage Zone", "Deny Storage");
            case PASSIVE -> false;
        };
        return generated ? kind.title() : region.label;
    }

    static String areaName(Region region, int index) {
        return matches(region, "综合工作区", "机器工作区", "仓储工作区", "工作区域",
                "Full Area", "Machine Area", "Storage Area", "Work area")
                ? RtsI18n.zhEn("基地 ", "Base ") + (index + 1) : region.label;
    }

    private static boolean matches(Region region, String... defaults) {
        for (String name : defaults) if (name.equals(region.label)) return true;
        return false;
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
        if (kind.list != null) {
            if (!StorageAccessConfig.get().removeMark(kind.list, block, region)) return stale();
        } else if (block != null) {
            if (!storage.getPassiveBlockedBlocks().contains(block)) return stale();
            storage.removePassiveBlock(block);
        } else if (!storage.removePassiveRegion(storage.getPassiveBlockedRegions().indexOf(region))) {
            return stale();
        }
        if (block != null) return UiActionResult.ok(RtsI18n.zhEn("已移除标记 ", "Mark cleared ") + block);
        return UiActionResult.ok(RtsI18n.zhEn("已删除区域 ", "Area removed · ") + label());
    }

    private static UiActionResult stale() {
        return UiActionResult.fail("LIST_CHANGED", RtsI18n.zhEn("设备限制已更新，请重新选择", "Restrictions changed. Select the entry again."));
    }
}
