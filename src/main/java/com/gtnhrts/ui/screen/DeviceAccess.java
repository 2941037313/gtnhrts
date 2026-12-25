package com.gtnhrts.ui.screen;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.Access;
import com.gtnhrts.world.StorageAccessConfig.MachineMode;
import com.gtnhrts.world.StorageAccessConfig.MachineRule;
import com.gtnhrts.world.StorageAccessConfig.StorageFilterMode;
import com.gtnhrts.world.WorldStation;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Saved allow lists can be shared. A mode change must name every affected tab and keep all marks. */
enum DeviceAccess {
    NONE, MACHINES, STORAGE, LINKED;

    static DeviceAccess restriction(StorageAccessConfig rules, boolean storage) {
        MachineMode machines = rules.getMachineMode();
        if (!storage && machines != MachineMode.LINKED)
            return machines == MachineMode.WHITELIST ? MACHINES : NONE;
        boolean limited = rules.getFilterMode() == StorageFilterMode.WHITELIST
                || rules.getFilterMode() == StorageFilterMode.HYBRID && !rules.isHybridIncludeInRange()
                && (rules.hasAnyWhitelistEntries() || rules.isWhitelistCovered());
        if (!limited) return NONE;
        return machines == MachineMode.LINKED ? LINKED : STORAGE;
    }

    String reason() {
        return switch (this) {
            case MACHINES -> zhEn("旧存档只允许白名单里的机器", "Only listed machines are allowed");
            case STORAGE -> zhEn("旧存档只允许白名单里的仓储", "Only listed storage is allowed");
            case LINKED -> zhEn("机器和仓储沿用旧存档的同一份白名单", "Machines and storage share an allow list");
            case NONE -> "";
        };
    }

    String change() {
        return switch (this) {
            case MACHINES -> zhEn("允许范围内其他机器", "Allow other machines in range");
            case STORAGE -> zhEn("允许范围内其他仓储", "Allow other storage in range");
            case LINKED -> zhEn("允许范围内其他机器和仓储", "Allow other machines and storage in range");
            case NONE -> "";
        };
    }

    boolean restoreDefault(StorageAccessConfig rules) {
        if (this == NONE || restriction(rules, this != MACHINES) != this) return false;
        if (this == MACHINES) rules.setMachineMode(MachineMode.BLACKLIST);
        else rules.setFilterMode(StorageFilterMode.BLACKLIST);
        return true;
    }

    static DeviceAccess opensOnLastRemoval(StorageAccessConfig rules) {
        if (rules.getFilterMode() != StorageFilterMode.HYBRID || rules.isHybridIncludeInRange()
                || rules.isWhitelistCovered()
                || rules.getWhitelistPositions().size() + rules.getWhitelistRegions().size() != 1) return NONE;
        return restriction(rules, true);
    }

    static boolean allow(StorageAccessConfig rules, WorldStation station, BlockPos3 feet) {
        if (station == null || station.naturalWater || rules.stationAccess(station, feet) != Access.NOT_LISTED)
            return false;
        var pos = station.pos;
        if (station.type == StationType.STORAGE) {
            var partner = rules.chestPartner(pos);
            if (rules.isManuallyBlocked(pos)) return false;
            rules.addWhitelistBlock(pos);
            if (partner != null) rules.addWhitelistBlock(partner);
        } else rules.setMachineRule(pos, MachineRule.WHITELIST);
        return true;
    }

    static boolean toggleRemoved(StorageAccessConfig rules, BlockPos3 pos, boolean storage, boolean removed) {
        if (rules.isRemovedHere(pos, storage) != removed) return false;
        rules.setRemoved(java.util.List.of(pos), storage, !removed);
        return true;
    }
}
