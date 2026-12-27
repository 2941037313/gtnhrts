package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.ui.screen.DeviceCatalog.Device;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore.Region;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.Access;
import com.gtnhrts.world.StorageAccessConfig.MachineMode;
import com.gtnhrts.world.StorageAccessConfig.StorageFilterMode;
import com.gtnhrts.world.WorldStation;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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

    /** Snapshot only the current operation's kind of device. A virtual line anchor is not a physical machine. */
    static Set<BlockPos3> occupied(StorageAccessConfig rules, boolean storage, WorldStation target,
                                  List<ActiveMachineRun> running) {
        Set<BlockPos3> used = new HashSet<>();
        if (target != null && !target.naturalWater && target.type != StationType.PRODUCTION_LINE
                && storage == (target.type == StationType.STORAGE || target.isAeCraftingStation())) used.add(target.pos);
        for (var run : running) {
            addStation(used, storage, run.assignedStation);
            if (run.parallel != null) {
                for (var member : run.parallel.members) addStation(used, storage, member);
            }
            if (storage) {
                // Dispatch reserves these before the first collection visit records an output baseline.
                used.addAll(run.reservedDestinations);
                used.addAll(run.sharedFurnaceBuses.keySet());
                // Adjacent outputs can be used without an explicit production line. Keep both observed halves.
                run.outputBoxes.forEach((box, info) -> {
                    used.add(box);
                    if (info.partner() != null) used.add(info.partner());
                });
                used.addAll(run.baselineOutputSnapshot.keySet());
                run.baselineChestPartners.forEach((box, partner) -> {
                    used.add(box);
                    if (partner != null) used.add(partner);
                });
            } else used.addAll(run.sharedFurnaceBuses.values());
            var line = run.boundLine;
            if (line == null) continue;
            if (storage) {
                for (var port : line.inputPorts) used.add(port.pos);
                for (var port : line.outputPorts) used.add(port.pos);
            } else if (line.machinePos != null) {
                used.add(line.machinePos);
                used.addAll(line.setup.peers());
            }
            var waste = line.setup.waste();
            if (waste != null && waste.trash() != storage) used.add(waste.destination());
        }
        if (storage) {
            // A region can hit only the opposite half of a chest.
            for (var pos : List.copyOf(used)) {
                var partner = rules.chestPartner(pos);
                if (partner != null) used.add(partner);
            }
        }
        return used;
    }

    private static void addStation(Set<BlockPos3> used, boolean storage, WorldStation station) {
        if (station == null || station.naturalWater || station.type == StationType.PRODUCTION_LINE) return;
        if (station.type == StationType.STORAGE || station.isAeCraftingStation()) {
            if (storage) used.add(station.pos);
        } else if (storage) {
            used.addAll(station.inputBuses);
            used.addAll(station.outputBuses);
            used.addAll(station.inputHatches);
            used.addAll(station.outputHatches);
        } else {
            used.add(station.pos);
            used.add(station.getTelemetryPos());
        }
    }

    static UiActionResult changePicked(StorageAccessConfig rules, RegionAction operation, boolean area,
                                       List<BlockPos3> positions, Function<BlockPos3, WorldStation> lookup,
                                       Set<BlockPos3> occupied) {
        boolean storage = !operation.machines(), remove = operation.removing();
        if (area) {
            var a = positions.get(0);
            var b = positions.get(1);
            var region = new Region(operation.label(), a.x, a.y, a.z, b.x, b.y, b.z);
            // The exclusion also applies to future blocks, so never carve silent exceptions into it.
            if (remove && occupied.stream().anyMatch(region::contains))
                return UiActionResult.fail("DEVICE_BUSY", zhEn("区域内有使用中的设备，未移除任何设备",
                        "Area contains devices in use. Nothing was removed."));
            rules.setRemovedArea(region, storage, remove);
            return UiActionResult.ok(zhEn("区域已更新", "Area updated"));
        }
        var targets = new LinkedHashSet<BlockPos3>();
        for (var pos : positions) {
            var device = lookup.apply(pos);
            if ((device == null || device.naturalWater || (device.type == StationType.STORAGE) != storage)
                    && (remove || !rules.isRemovedHere(pos, storage)))
                return UiActionResult.fail(zhEn("设备类型不符，请重新选择", "Wrong device type. Select again."));
            if (!storage || !targets.contains(rules.chestPartner(pos))) targets.add(pos);
        }
        int selected = targets.size();
        if (remove) targets.removeAll(occupied);
        if (targets.isEmpty())
            return UiActionResult.fail("DEVICE_BUSY", zhEn("设备使用中，未移除", "Devices in use. Nothing was removed."));
        rules.setRemoved(targets, storage, remove);
        String message = operation.label() + " × " + targets.size();
        if (selected > targets.size()) message += zhEn(" · 使用中，已跳过 ", " · In use, skipped ") + (selected - targets.size());
        return UiActionResult.ok(message);
    }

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
