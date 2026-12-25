package com.gtnhrts.ui.screen;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.ui.screen.DeviceCatalog.Device;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.Access;
import com.gtnhrts.world.StorageAccessConfig.MachineMode;
import com.gtnhrts.world.StorageAccessConfig.StorageFilterMode;
import com.gtnhrts.world.WorldStation;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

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
            case MACHINES -> zhEn("仅允许使用指定的机器", "Only listed machines are allowed");
            case STORAGE -> zhEn("仅允许使用指定的仓储", "Only listed storage is allowed");
            case LINKED -> zhEn("仅允许使用指定的机器和仓储", "Only selected machines and storage are allowed");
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
        return station != null && rules.allowUnlisted(List.of(station), feet) == 1;
    }

    static boolean candidate(Device row) {
        return !row.removed() && !row.station().naturalWater && row.reason() == Access.NOT_LISTED;
    }

    static int allowSelected(StorageAccessConfig rules, List<Device> rows, BlockPos3 feet,
                             Function<BlockPos3, WorldStation> lookup) {
        var stations = new java.util.ArrayList<WorldStation>();
        for (var row : rows) {
            if (!candidate(row)) continue;
            var st = row.station();
            var current = lookup.apply(st.pos);
            if (current != null && st.pos.equals(current.pos) && current.type == st.type
                    && current.metaTileId == st.metaTileId && current.machineId.equals(st.machineId)
                    && Objects.equals(row.partner(), rules.chestPartner(st.pos))) stations.add(current);
        }
        if (stations.size() == 1) return allow(rules, stations.get(0), feet) ? 1 : 0;
        return rules.allowUnlisted(stations, feet);
    }

    static boolean toggleRemoved(StorageAccessConfig rules, BlockPos3 pos, boolean storage, boolean removed) {
        if (rules.isRemovedHere(pos, storage) != removed) return false;
        rules.setRemoved(java.util.List.of(pos), storage, !removed);
        return true;
    }
}
