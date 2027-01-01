package com.gtnhrts.production.execution;

import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.world.World;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Physical resources of one live dispatch. Casing, coils and power hatches are not material paths. */
final class MachinePorts {
    private MachinePorts() {}

    static List<WorldStation> controllers(ActiveMachineRun run) {
        if (run.parallel != null) return run.parallel.members;
        return run.assignedStation == null ? List.of() : List.of(run.assignedStation);
    }

    /** At most one controller per physical batch can be consuming energy at the same time. */
    record Demand(int steam, long electric) {}

    static Demand demand(WorldStation station, MultiblockBatch batch, int batches, int tier) {
        return demand(station, batch, batches, tier, null);
    }

    // 只对暂停或受阻订单核实停机。其他工序可能正在投料，尚无运行信号也要预留功率。
    static Demand demand(WorldStation station, MultiblockBatch batch, int batches, int tier, World heldWorld) {
        var members = batch != null ? batch.members : List.of(station);
        int count = Math.min(Math.max(1, batches), members.size());
        int tierEu = tier > 0 ? 8 << (2 * Math.min(tier, 6)) : 0;
        int steam = 0;
        long eu = 0;
        for (WorldStation machine : members) {
            if (heldWorld != null) {
                var p = machine.getTelemetryPos();
                if (heldWorld.blockExists(p.x, p.y, p.z) && Boolean.FALSE.equals(GtMachineInspector.observedActivity(
                        heldWorld.getTileEntity(p.x, p.y, p.z), machine.metaTileId))) continue;
            }
            steam += GtMachineInspector.estimateSteamDemandLt(machine);
            eu += GtMachineInspector.estimateElectricDemandEuT(machine, tierEu);
            if (--count == 0) break;
        }
        return new Demand(steam, eu);
    }

    static void reserve(ActiveMachineRun run, Set<BlockPos3> reserved) {
        reserveExclusive(run, reserved);
        reserved.addAll(run.reservedDestinations);
        if (run.boundLine != null) addLine(null, run.boundLine, reserved);
    }

    /** 控制器、仓室和自动发现的相邻箱不能参与显式输出箱共享。 */
    static void reserveExclusive(ActiveMachineRun run, Set<BlockPos3> reserved) {
        for (WorldStation machine : controllers(run)) {
            reserved.add(machine.pos);
            reserved.add(machine.getTelemetryPos());
            MachineDispatch.reservePorts(machine, reserved);
        }
        reserved.addAll(run.outputTanks.keySet());
        reserved.addAll(run.sharedFurnaceBuses.keySet());
        reserved.addAll(run.sharedFurnaceBuses.values());
        run.outputBoxes.forEach((box, data) -> {
            reserved.add(box);
            if (data.partner() != null) reserved.add(data.partner());
        });
    }

    private static void addBox(World world, BlockPos3 pos, Set<BlockPos3> ports) {
        if (pos == null || !ports.add(pos) || WorldStation.isZeroWalkVirtualStorage(pos)) return;
        BlockPos3 other = world != null && world.blockExists(pos.x, pos.y, pos.z)
                ? StationRegistry.findPairedDoubleChestPos(world, pos) : StorageAccessConfig.get().chestPartner(pos);
        if (other != null) ports.add(other);
    }

    private static void addLine(World world, ProductionLine line, Set<BlockPos3> ports) {
        for (var port : line.inputPorts) addBox(world, port.pos, ports);
        for (var port : line.outputPorts) addBox(world, port.pos, ports);
    }

    static void addDestinations(World world, WorldStation station, Set<BlockPos3> ports) {
        if (station.type == StationType.GT_SINGLEBLOCK || station.type == StationType.GT_MULTIBLOCK
                || station.type == StationType.VANILLA_FURNACE) {
            ProductionLine proxy = ProductionLineStore.get().findSingleMachineProxy(station.pos);
            if (proxy != null) {
                addLine(world, proxy, ports);
                if (!proxy.outputPorts.isEmpty()) return;
            }
            if (world == null || station.type == StationType.VANILLA_FURNACE) return;
            var sources = station.type == StationType.GT_SINGLEBLOCK
                    ? List.of(station.getTelemetryPos()) : station.outputBuses;
            for (var source : sources) {
                for (var box : GtMachineInspector.candidateOutputBoxes(world, source)) addBox(world, box, ports);
            }
        } else if (station.type == StationType.PRODUCTION_LINE) {
            for (var line : ProductionLineStore.get().getAllLines()) {
                if (line.enabled && station.machineId.equals(line.virtualStationMachineId())) addLine(world, line, ports);
            }
        }
    }

    static void bind(ActiveMachineRun run, World world, Collection<WorldStation> stations) {
        var members = controllers(run);
        Set<BlockPos3> group = new HashSet<>();
        Set<BlockPos3> ownOutputs = new HashSet<>();
        Set<BlockPos3> inputs = new HashSet<>();
        for (var controller : members) {
            group.add(controller.pos);
            inputs.addAll(controller.inputBuses);
            inputs.addAll(controller.inputHatches);
            addDestinations(world, controller, run.reservedDestinations);
            for (var bus : controller.outputBuses) if (!ownOutputs.add(bus)) run.sharedOutputPorts.add(bus);
            for (var hatch : controller.outputHatches) if (!ownOutputs.add(hatch)) run.sharedOutputPorts.add(hatch);
        }
        if (run.boundLine != null) addLine(world, run.boundLine, run.reservedDestinations);
        if (ownOutputs.isEmpty() && inputs.isEmpty()) return;
        for (var other : stations) {
            if (group.contains(other.pos) || other.type != StationType.GT_MULTIBLOCK) continue;
            boolean shared = !java.util.Collections.disjoint(inputs, other.inputBuses)
                    || !java.util.Collections.disjoint(inputs, other.inputHatches);
            for (var list : List.of(other.outputBuses, other.outputHatches)) {
                for (var output : list) if (ownOutputs.contains(output)) {
                    run.externalOutputPorts.add(output);
                    shared = true;
                }
            }
            if (shared) run.externalControllers.put(other.pos, other.metaTileId);
        }
        run.sharedOutputPorts.addAll(run.externalOutputPorts);
    }

    /** A reopened scan must not reinterpret a bus as the opposite direction or another medium. */
    static Set<BlockPos3> conflictingRoles(Collection<WorldStation> stations) {
        Map<BlockPos3, Integer> roles = new HashMap<>();
        Set<BlockPos3> conflicts = new HashSet<>();
        for (var station : stations) {
            if (station.type != StationType.GT_MULTIBLOCK) continue;
            int role = 0;
            for (var list : List.of(station.inputBuses, station.outputBuses, station.inputHatches, station.outputHatches)) {
                for (var pos : list) {
                    Integer prior = roles.putIfAbsent(pos, role);
                    if (prior != null && prior != role) conflicts.add(pos);
                }
                role++;
            }
        }
        return conflicts;
    }
}
