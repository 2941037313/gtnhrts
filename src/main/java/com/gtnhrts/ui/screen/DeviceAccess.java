package com.gtnhrts.ui.screen;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.ui.screen.DeviceCatalog.Device;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.Access;
import com.gtnhrts.world.StorageAccessConfig.MachineMode;
import com.gtnhrts.world.StorageAccessConfig.StorageFilterMode;
import com.gtnhrts.world.WorldStation;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;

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

    static boolean sameDevice(Device row, WorldStation current, BlockPos3 partner, BlockPos3 network) {
        var old = row.station();
        return current != null && !current.naturalWater && old.pos.equals(current.pos) && old.type == current.type
                && old.metaTileId == current.metaTileId && old.machineId.equals(current.machineId)
                // Storage kinds all use storage:chest, including tanks, drawers and terminals.
                && (!row.storage() || old.displayName.equals(current.displayName)
                        && old.extraMachineIds.equals(current.extraMachineIds))
                && old.tier == current.tier && Objects.equals(row.partner(), partner)
                && Objects.equals(row.network(), network);
    }

    record Changes(int changed, int stale, int busy, int restricted) {}

    /** Validate again when confirming. Both halves of a chest count as one, each ME entrance has its own rules. */
    static Changes changeRemoved(StorageAccessConfig rules, List<Device> rows, boolean storage, boolean remove, BlockPos3 feet,
                                 Function<BlockPos3, WorldStation> lookup, Map<BlockPos3, BlockPos3> networks,
                                 Predicate<BlockPos3> inUse) {
        var seen = new java.util.HashSet<BlockPos3>();
        var changed = new java.util.ArrayList<BlockPos3>();
        int stale = 0, busy = 0;
        for (var row : rows) {
            var pos = row.station().pos;
            if (seen.contains(pos)) continue;
            var partner = storage ? rules.chestPartner(pos) : null;
            var current = lookup.apply(pos);
            // An unloaded placeholder can clear its own saved exclusion, never a newly placed device.
            boolean placeholder = !remove && current == null && !row.identified() && rules.removed(pos, storage)
                    && Objects.equals(row.partner(), partner);
            if (row.storage() != storage || row.removed() == remove || WorldStation.isVirtualBackpackPos(pos)
                    || rules.isRemovedHere(pos, storage) == remove || !placeholder
                    && !sameDevice(row, current, partner, storage ? networks.get(pos) : null)) {
                stale++;
                continue;
            }
            seen.add(pos);
            if (partner != null) seen.add(partner);
            if (inUse.test(pos) || partner != null && inUse.test(partner)) {
                busy++;
                continue;
            }
            changed.add(pos);
        }
        if (!changed.isEmpty()) rules.setRemoved(changed, storage, remove);
        int restricted = 0;
        if (!remove) for (var pos : changed) {
            // Removing an exclusion and granting permission are separate operations.
            var station = lookup.apply(pos);
            if (rules.isRemovedHere(pos, storage) || station != null && (rules.stationAccess(station, feet) != Access.ALLOWED
                    || storage && !rules.isStorageReadable(pos, feet) && !rules.isStorageWritable(pos, feet))) restricted++;
        }
        return new Changes(changed.size(), stale, busy, restricted);
    }
}
