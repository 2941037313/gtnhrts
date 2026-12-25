package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.RegionDrawDraft.TargetKind;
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

/** 名单页的单格或区域。只列出显式单格，不把大框展开为逐格列表。 */
record StorageListRow(Kind kind, BlockPos3 block, Region region) {
    Region highlightBounds() {
        return region != null ? region : new Region("", block.x, block.y, block.z, block.x, block.y, block.z);
    }

    enum Kind {
        MACHINE_ALLOW(MarkList.MACHINE_ALLOW, TargetKind.MACHINE_WHITELIST),
        MACHINE_DENY(MarkList.MACHINE_DENY, TargetKind.MACHINE_BLACKLIST),
        WHITELIST(MarkList.STORAGE_ALLOW, TargetKind.STORAGE_WHITELIST),
        BLACKLIST(MarkList.STORAGE_DENY, TargetKind.STORAGE_BLACKLIST),
        PASSIVE(null, TargetKind.PASSIVE_PROTECTION);

        final MarkList list;
        final TargetKind target;

        Kind(MarkList list, TargetKind target) {
            this.list = list;
            this.target = target;
        }

        String title() {
            return switch (this) {
                case MACHINE_ALLOW -> RtsI18n.zhEn("允许使用的机器", "Allow machines");
                case MACHINE_DENY -> RtsI18n.zhEn("已移除的机器", "Block machines");
                case WHITELIST -> RtsI18n.zhEn("允许使用的仓储", "Allow storage");
                case BLACKLIST -> RtsI18n.zhEn("已移除的仓储", "Block storage");
                case PASSIVE -> RtsI18n.zhEn("产线保护", "Protect line");
            };
        }

        boolean machines() {
            return this == MACHINE_ALLOW || this == MACHINE_DENY;
        }

        /** 3D 单格操作只修改当前选中的名单，右键也不能清掉另一套规则。 */
        String editBlock(BlockPos3 pos, boolean clear) {
            StorageAccessConfig rules = StorageAccessConfig.get();
            rules.ensureLoadedCurrent();
            StorageUiApi storage = StorageUiApi.get();
            if (machines()) {
                MachineRule rule = this == MACHINE_ALLOW ? MachineRule.WHITELIST : MachineRule.BLACKLIST;
                boolean add = !clear && rules.machineRule(pos) != rule;
                rules.setMachineRule(pos, add ? rule : MachineRule.DEFAULT);
                return (add ? title() : RtsI18n.zhEn("已清除机器标记", "Machine mark cleared")) + " " + pos;
            }
            if (clear && this != PASSIVE) return storage.clearStorageBlock(pos).message;
            boolean added = switch (this) {
                case PASSIVE -> storage.togglePassiveBlock(pos);
                case WHITELIST -> storage.toggleWhitelistBlock(pos);
                case BLACKLIST -> storage.toggleBlacklistBlock(pos);
                default -> throw new IllegalStateException(name());
            };
            return (added ? RtsI18n.zhEn("已加入", "Added to ") : RtsI18n.zhEn("已移出", "Removed from ")) + title() + " " + pos;
        }

        int category() {
            return switch (this) {
                case MACHINE_ALLOW, MACHINE_DENY -> 1;
                case WHITELIST, BLACKLIST -> 2;
                case PASSIVE -> 3;
            };
        }
    }

    String customName(StorageAccessConfig rules) {
        if (region != null) return region.label;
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
        if (kind.list != null) {
            if (!StorageAccessConfig.get().removeMark(kind.list, block, region)) return stale();
        } else if (block != null) {
            if (!storage.getPassiveBlockedBlocks().contains(block)) return stale();
            storage.removePassiveBlock(block);
        } else if (!storage.removePassiveRegion(storage.getPassiveBlockedRegions().indexOf(region))) {
            return stale();
        }
        if (block != null) return UiActionResult.ok(RtsI18n.zhEn("已移除标记 ", "Mark cleared ") + block);
        return UiActionResult.ok(RtsI18n.zhEn("已删除 3D 区域 ", "Deleted 3D region ") + region.label);
    }

    private static UiActionResult stale() {
        return UiActionResult.fail("LIST_CHANGED", RtsI18n.zhEn("名单已更新，请重新选择", "List updated. Select the entry again."));
    }
}
