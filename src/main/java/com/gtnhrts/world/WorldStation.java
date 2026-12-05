package com.gtnhrts.world;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Discovered world station (GT singleblock, GT multiblock with hatches, furnace, crafting station, or storage).
 */
public final class WorldStation {
    /** Virtual station coordinates for the player's carried linked AE2 Wireless Terminal (zero walk distance!). */
    public static final BlockPos3 AE2_WIRELESS_POS = new BlockPos3(0, -1000, 0);
    /** Sentinel Y coordinate for virtual carried/worn backpacks (zero walk distance, Bug #14). */
    public static final int VIRTUAL_BACKPACK_Y = -1100;

    /**
     * Pure-Java headless-testable Steam machine usability rule (Bugs #18 &amp; #19):
     * a placed Bronze/Steel Steam Alloy Smelter or Forge Hammer is ONLY disabled when explicitly confirmed
     * unpressurized/paused/vent-blocked — NEVER merely because continuous boiler L/t &lt; 32/64 L/t!
     */
    public static boolean isSteamMachineUnderpoweredPure(WorldStation st, int ratedSteamGenLt,
                                                         java.util.Set<BlockPos3> unpressurizedSteamMachines) {
        if (st == null) return false;
        if (!st.isBronzeSteam() && !st.isHighPressureSteam()) return false;
        return unpressurizedSteamMachines != null && unpressurizedSteamMachines.contains(st.pos);
    }

    public static boolean isVirtualBackpackPos(BlockPos3 pos) {
        return pos != null && pos.y == VIRTUAL_BACKPACK_Y;
    }

    /**
     * True for carried/worn zero-walk virtual storage coordinates: linked AE2 Wireless Terminal ({@code y = -1000})
     * and carried/worn Backpacks ({@code y = -1100}). Pure-Java safe (zero Minecraft class references).
     */
    public static boolean isZeroWalkVirtualStorage(BlockPos3 pos) {
        return AE2_WIRELESS_POS.equals(pos) || (pos != null && pos.y == VIRTUAL_BACKPACK_Y);
    }

    public static double effectiveStorageDistSq(BlockPos3 pos, BlockPos3 origin) {
        if (pos == null) return Double.MAX_VALUE;
        if (isZeroWalkVirtualStorage(pos)) return 0.0;
        if (origin == null) return Double.MAX_VALUE;
        return pos.distSq(origin);
    }

    /** Computes overclock-adjusted processing duration in ticks when running on {@code station}. */
    public static int estimateDurationTicksOn(WorldStation station, int recipeDurationTicks, int recipeMinTier, int batches) {
        int base = Math.max(1, recipeDurationTicks);
        int stationTier = (station != null && station.tier > 0) ? station.tier : recipeMinTier;
        int overclocks = Math.max(0, stationTier - Math.max(1, recipeMinTier));
        int divisor = 1 << Math.min(4, overclocks);
        int perBatch = Math.max(1, base / divisor);
        long total = (long) perBatch * Math.max(1, batches);
        return (int) Math.min(Integer.MAX_VALUE, total);
    }

    public final BlockPos3 pos;
    /** Optional master TileEntity position when {@link #pos} is an exposed exterior brick (e.g. Railcraft Coke Oven). */
    public final BlockPos3 telemetryPos;
    public final StationType type;
    /** Canonical primary machine/recipe-map key: e.g. "vanilla:crafting_table", "gt.recipe.alloysmelter", "gt.recipe.blastfurnace". */
    public final String machineId;
    public final String displayName;
    /** Voltage tier for GT machines (0=ULV, 1=LV/Steam, 2=MV, 3=HV, 4=EV, ...); 0 for vanilla blocks. */
    public final int tier;
    /** GT MetaTileEntity ID, or -1 for non-GT blocks. */
    public final int metaTileId;
    /** Currently configured GT ghost circuit (-1 if none/unknown). */
    public final int configuredCircuit;
    /** EBF coil heat capacity in Kelvin (0 for non-heat machines). */
    public final int heatCapacity;
    /** True if this station is located inside a valid Cleanroom. */
    public final boolean insideCleanroom;
    /** Additional recipe maps supported by this station (e.g., LCR also runs gt.recipe.chemicalreactor). */
    public final List<String> extraMachineIds;
    /** Attached multiblock hatches (empty for singleblocks). */
    public final List<BlockPos3> inputBuses;
    public final List<BlockPos3> outputBuses;
    public final List<BlockPos3> inputHatches;
    public final List<BlockPos3> outputHatches;

    public WorldStation(BlockPos3 pos, StationType type, String machineId, String displayName,
                        int tier, int metaTileId, int configuredCircuit) {
        this(pos, type, machineId, displayName, tier, metaTileId, configuredCircuit,
                0, false, Collections.emptyList(),
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
    }

    public WorldStation(BlockPos3 pos, StationType type, String machineId, String displayName,
                        int tier, int metaTileId, int configuredCircuit,
                        int heatCapacity, boolean insideCleanroom, List<String> extraMachineIds,
                        List<BlockPos3> inputBuses, List<BlockPos3> outputBuses,
                        List<BlockPos3> inputHatches, List<BlockPos3> outputHatches) {
        this(pos, pos, type, machineId, displayName, tier, metaTileId, configuredCircuit,
                heatCapacity, insideCleanroom, extraMachineIds,
                inputBuses, outputBuses, inputHatches, outputHatches);
    }

    public WorldStation(BlockPos3 pos, BlockPos3 telemetryPos, StationType type, String machineId, String displayName,
                        int tier, int metaTileId, int configuredCircuit,
                        int heatCapacity, boolean insideCleanroom, List<String> extraMachineIds,
                        List<BlockPos3> inputBuses, List<BlockPos3> outputBuses,
                        List<BlockPos3> inputHatches, List<BlockPos3> outputHatches) {
        this.pos = Objects.requireNonNull(pos, "pos");
        this.telemetryPos = telemetryPos != null ? telemetryPos : this.pos;
        this.type = Objects.requireNonNull(type, "type");
        this.machineId = machineId == null ? "" : machineId;
        this.displayName = displayName == null ? this.machineId : displayName;
        this.tier = tier;
        this.metaTileId = metaTileId;
        this.configuredCircuit = configuredCircuit;
        this.heatCapacity = Math.max(0, heatCapacity);
        this.insideCleanroom = insideCleanroom;
        this.extraMachineIds = extraMachineIds == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(extraMachineIds));
        this.inputBuses = inputBuses == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(inputBuses));
        this.outputBuses = outputBuses == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(outputBuses));
        this.inputHatches = inputHatches == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(inputHatches));
        this.outputHatches = outputHatches == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(outputHatches));
    }

    public static WorldStation craftingStation(BlockPos3 pos, String name) {
        return new WorldStation(pos, StationType.CRAFTING_STATION, "vanilla:crafting_table", name, 0, -1, -1);
    }

    public static WorldStation productionLine(com.gtnhrts.lines.ProductionLine line) {
        return new WorldStation(line.getAnchorPos(), StationType.PRODUCTION_LINE,
                line.virtualStationMachineId(), line.name, 0, -1, -1);
    }

    public static WorldStation tinkersCraftingStation(BlockPos3 pos) {
        return new WorldStation(pos, StationType.CRAFTING_STATION, "vanilla:crafting_table",
                RtsI18n.tr("gtnhrts.station.tic_crafting_station", "Crafting Station"), 0, -1, -1,
                0, false, Collections.singletonList("tconstruct:crafting_station"),
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
    }

    public boolean isTinkersCraftingStation() {
        return type == StationType.CRAFTING_STATION
                && (extraMachineIds.contains("tconstruct:crafting_station")
                        || "Crafting Station".equalsIgnoreCase(displayName));
    }

    /**
     * Strict machine performance / progression rank so newer, faster machines automatically retire slower older ones:
     * <ul>
     *   <li>100+ : Bulk-parallel multiblocks (Multi-Smelter, Steam Oven, Steam Grinder, Steam Foundry, Processing Array)</li>
     *   <li>30..100 : Electric GT singleblocks &amp; standard multiblocks scaled by voltage tier (LV=30, MV=40, HV=50, EV=60, IV=70...)</li>
     *   <li>15 : High-Pressure Steel Steam singleblocks</li>
     *   <li>10 : Bronze Steam singleblocks</li>
     *   <li>5 : Primitive direct-GUI multiblocks (Coke Oven, Bricked Blast Furnace)</li>
     *   <li>1 : Vanilla Furnace</li>
     * </ul>
     */
    public int getMachineSpeedRank() {
        if (type == StationType.VANILLA_FURNACE) return 1;
        if (type == StationType.CAULDRON) return 2;
        if (type == StationType.RAILCRAFT_COKE_OVEN) return 5;
        if (type == StationType.GT_MULTIBLOCK) {
            String ml = (machineId + " " + displayName).toLowerCase(java.util.Locale.ROOT);
            if (ml.contains("multismelter") || ml.contains("multi smelter") || ml.contains("multifurnace")
                    || ml.contains("steamoven") || ml.contains("steam oven") || ml.contains("蒸汽烤箱")
                    || ml.contains("steamgrinder") || ml.contains("steam grinder") || ml.contains("蒸汽研磨")
                    || ml.contains("steamfoundry") || ml.contains("steam foundry") || ml.contains("蒸汽合金")
                    || ml.contains("steamsquasher") || ml.contains("steam squasher")
                    || ml.contains("steampresser") || ml.contains("steam presser")
                    || ml.contains("steamwasher") || ml.contains("steam washer")
                    || ml.contains("steampurifier") || ml.contains("steam purifier")
                    || ml.contains("steamseparator") || ml.contains("steam separator")
                    || ml.contains("steamblender") || ml.contains("steam blender")
                    || ml.contains("steamfuser") || ml.contains("steam fuser")
                    || ml.contains("steamcompressor") || ml.contains("steamcentrifuge")
                    || ml.contains("steamhearth") || ml.contains("steam hearth") || ml.contains("steamfurnace")
                    || ml.contains("processingarray") || ml.contains("processing array")
                    || ml.contains("mega") || ml.contains("多方块熔炉")) {
                return 100 + Math.max(1, tier);
            }
            return 20 + Math.max(1, tier) * 10;
        }
        if (type == StationType.GT_SINGLEBLOCK) {
            if (machineId.contains("cokeoven") || machineId.contains("primitiveblast")) {
                return 5;
            }
            if (extraMachineIds.contains("gt:steam_hp")) return 15;
            if (extraMachineIds.contains("gt:steam_bronze")) return 10;
            // Fallback heuristic for unit tests or legacy stations without explicit steam tags
            if (tier <= 1) {
                String dl = displayName.toLowerCase(java.util.Locale.ROOT);
                if (dl.contains("high pressure") || dl.contains("高压")
                        || ((dl.contains("steam") || dl.contains("蒸汽")) && (dl.contains("steel") || dl.contains("钢")))) {
                    return 15;
                }
                if (dl.contains("steam") || dl.contains("蒸汽") || dl.contains("bronze") || dl.contains("青铜")) {
                    return 10;
                }
            }
            return 20 + Math.max(1, tier) * 10;
        }
        return 0;
    }

    public static WorldStation vanillaFurnace(BlockPos3 pos) {
        return new WorldStation(pos, StationType.VANILLA_FURNACE, "vanilla:furnace",
                RtsI18n.tr("gtnhrts.station.furnace", "Furnace"), 0, -1, -1);
    }

    public static WorldStation cauldron(BlockPos3 pos) {
        return new WorldStation(pos, StationType.CAULDRON, "gt.recipe.cauldron",
                RtsI18n.tr("gtnhrts.station.cauldron", "Cauldron"), 0, -1, -1);
    }

    public static WorldStation waterSource(BlockPos3 pos) {
        return new WorldStation(pos, StationType.WATER_SOURCE, "gtnhrts:water_source",
                RtsI18n.tr("gtnhrts.station.water_source", "Water Source"), 0, -1, -1);
    }

    public static WorldStation railcraftCokeOven(BlockPos3 interactPos, BlockPos3 masterPos) {
        return new WorldStation(interactPos, masterPos, StationType.RAILCRAFT_COKE_OVEN, "railcraft:coke_oven",
                RtsI18n.tr("gtnhrts.station.railcraft_coke_oven", "Coke Oven"), 0, -1, -1,
                0, false, Collections.emptyList(),
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
    }

    public BlockPos3 getTelemetryPos() {
        return telemetryPos != null ? telemetryPos : pos;
    }

    public static WorldStation gtMachine(BlockPos3 pos, String recipeMapId, String name, int tier, int metaTileId, int circuit) {
        return new WorldStation(pos, StationType.GT_SINGLEBLOCK, recipeMapId, name, tier, metaTileId, circuit);
    }

    public static WorldStation gtMultiblock(BlockPos3 pos, String recipeMapId, String name, int tier, int metaTileId,
                                            int heatCapacity, boolean insideCleanroom, List<String> extraMachineIds,
                                            List<BlockPos3> inputBuses, List<BlockPos3> outputBuses,
                                            List<BlockPos3> inputHatches, List<BlockPos3> outputHatches) {
        return new WorldStation(pos, StationType.GT_MULTIBLOCK, recipeMapId, name, tier, metaTileId, -1,
                heatCapacity, insideCleanroom, extraMachineIds, inputBuses, outputBuses, inputHatches, outputHatches);
    }

    public static WorldStation storage(BlockPos3 pos, String name) {
        return new WorldStation(pos, StationType.STORAGE, "storage:chest", name, 0, -1, -1);
    }

    public static WorldStation fluidTrash(BlockPos3 pos, String name) {
        return new WorldStation(pos, StationType.FLUID_TRASH, "utility:fluid_trash", name, 0, -1, -1);
    }

    public static WorldStation ticStencilTable(BlockPos3 pos) {
        return new WorldStation(pos, StationType.TIC_STENCIL_TABLE, "tconstruct:stencil_table",
                RtsI18n.tr("gtnhrts.station.tic_stencil_table", "Stencil Table"), 0, -1, -1);
    }

    public static WorldStation ticPartBuilder(BlockPos3 pos) {
        return new WorldStation(pos, StationType.TIC_PART_BUILDER, "tconstruct:part_builder",
                RtsI18n.tr("gtnhrts.station.tic_part_builder", "Part Builder"), 0, -1, -1);
    }

    public static WorldStation ticToolStation(BlockPos3 pos) {
        return new WorldStation(pos, StationType.TIC_TOOL_STATION, "tconstruct:tool_station",
                RtsI18n.tr("gtnhrts.station.tic_tool_station", "Tool Station"), 0, -1, -1);
    }

    public static WorldStation ticToolForge(BlockPos3 pos) {
        return new WorldStation(pos, StationType.TIC_TOOL_FORGE, "tconstruct:tool_forge",
                RtsI18n.tr("gtnhrts.station.tic_tool_forge", "Tool Forge"), 0, -1, -1,
                0, false, Collections.singletonList("tconstruct:tool_station"),
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
    }

    public static WorldStation ticSmeltery(BlockPos3 pos) {
        return new WorldStation(pos, StationType.TIC_SMELTERY, "tconstruct:smeltery",
                RtsI18n.tr("gtnhrts.station.tic_smeltery", "Smeltery"), 0, -1, -1);
    }

    public static WorldStation ticCastingTable(BlockPos3 pos, BlockPos3 smelteryPos, BlockPos3 faucetPos) {
        List<BlockPos3> linked = new ArrayList<>(2);
        if (smelteryPos != null) linked.add(smelteryPos);
        if (faucetPos != null) linked.add(faucetPos);
        return new WorldStation(pos, StationType.TIC_CASTING_TABLE, "tconstruct:casting_table",
                RtsI18n.tr("gtnhrts.station.tic_casting_table", "Casting Table"), 0, -1, -1,
                0, false, Collections.emptyList(),
                Collections.emptyList(), Collections.emptyList(), linked, Collections.emptyList());
    }

    public static WorldStation ticCastingBasin(BlockPos3 pos, BlockPos3 smelteryPos, BlockPos3 faucetPos) {
        List<BlockPos3> linked = new ArrayList<>(2);
        if (smelteryPos != null) linked.add(smelteryPos);
        if (faucetPos != null) linked.add(faucetPos);
        return new WorldStation(pos, StationType.TIC_CASTING_BASIN, "tconstruct:casting_basin",
                RtsI18n.tr("gtnhrts.station.tic_casting_basin", "Casting Basin"), 0, -1, -1,
                0, false, Collections.emptyList(),
                Collections.emptyList(), Collections.emptyList(), linked, Collections.emptyList());
    }

    /** For TIC_CASTING_TABLE / TIC_CASTING_BASIN: linked SmelteryLogic controller position. */
    public BlockPos3 getLinkedSmelteryPos() {
        return inputHatches.size() >= 1 ? inputHatches.get(0) : null;
    }

    /** For TIC_CASTING_TABLE / TIC_CASTING_BASIN: linked Seared Faucet position directly above the casting block. */
    public BlockPos3 getLinkedFaucetPos() {
        return inputHatches.size() >= 2 ? inputHatches.get(1) : null;
    }

    public WorldStation withCleanroom(boolean cleanroom) {
        if (this.insideCleanroom == cleanroom) return this;
        return new WorldStation(pos, telemetryPos, type, machineId, displayName, tier, metaTileId, configuredCircuit,
                heatCapacity, cleanroom, extraMachineIds, inputBuses, outputBuses, inputHatches, outputHatches);
    }

    public WorldStation withExtraTag(String tag) {
        if (tag == null || tag.isEmpty() || extraMachineIds.contains(tag)) return this;
        List<String> next = new ArrayList<>(extraMachineIds);
        next.add(tag);
        return new WorldStation(pos, telemetryPos, type, machineId, displayName, tier, metaTileId, configuredCircuit,
                heatCapacity, insideCleanroom, next, inputBuses, outputBuses, inputHatches, outputHatches);
    }

    public boolean isUnderpowered() {
        return extraMachineIds.contains("gt:underpowered");
    }

    public boolean isBronzeSteam() {
        return extraMachineIds.contains("gt:steam_bronze");
    }

    public boolean isHighPressureSteam() {
        return extraMachineIds.contains("gt:steam_hp");
    }

    /** Bug #125: Number of physical item input slots on a GT singleblock (default 99 when unrestricted/multiblock). */
    public int getItemInputSlots() {
        for (String tag : extraMachineIds) {
            if (tag != null && tag.startsWith("gt:in_slots=")) {
                try {
                    return Math.max(1, Integer.parseInt(tag.substring("gt:in_slots=".length())));
                } catch (NumberFormatException ignored) {}
            }
        }
        return 99;
    }

    /** Bug #97b: Number of physical item output slots on a GT singleblock (default 99 when unrestricted/multiblock). */
    public int getItemOutputSlots() {
        for (String tag : extraMachineIds) {
            if (tag != null && tag.startsWith("gt:out_slots=")) {
                try {
                    return Math.max(1, Integer.parseInt(tag.substring("gt:out_slots=".length())));
                } catch (NumberFormatException ignored) {}
            }
        }
        return 99;
    }

    /** Bug #96a: Attached GT5u Maintenance Hatch coordinates for a multiblock, or null if none discovered. */
    public BlockPos3 getMaintenanceHatchPos() {
        for (String tag : extraMachineIds) {
            if (tag != null && tag.startsWith("gt:maint=")) {
                String[] p = tag.substring("gt:maint=".length()).split(",");
                if (p.length == 3) {
                    try {
                        return new BlockPos3(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
                    } catch (NumberFormatException ignored) {}
                }
            }
        }
        return null;
    }

    /**
     * Effective distinct fluid input tank slots on a multiblock (honors GT5u Quadruple 4-slot and Nonuple 9-slot
     * {@code MTEHatchMultiInput} hatches via {@code gt:fl_in_cap=<n>}, falling back to {@code inputHatches.size()}).
     */
    public int getInputFluidTankCapacity() {
        for (String tag : extraMachineIds) {
            if (tag != null && tag.startsWith("gt:fl_in_cap=")) {
                try {
                    return Math.max(inputHatches.size(), Integer.parseInt(tag.substring("gt:fl_in_cap=".length())));
                } catch (NumberFormatException ignored) {}
            }
        }
        return inputHatches.size();
    }

    /**
     * Pure-Java concurrency budget guard (Bug #58): ensures ProductionJob never dispatches extra
     * concurrent Steam or Electric machines past live Boiler L/t or Generator EU/t capacity, preventing
     * brownouts and endless Steam/EU recipe restarts while always permitting at least 1 active machine.
     */
    public static boolean canDispatchWithinPowerBudget(
            int runningSteamLt, int candidateSteamLt, int activeSteamGenLt, int ratedSteamGenLt,
            long runningEuT, long candidateEuT, long electricGenEuT, long electricStoredEu) {
        if (candidateSteamLt > 0 && runningSteamLt > 0 && ratedSteamGenLt > 0) {
            int steamBudget = activeSteamGenLt > 0 ? activeSteamGenLt : ratedSteamGenLt;
            if (runningSteamLt + candidateSteamLt > steamBudget) {
                return false;
            }
        }
        if (candidateEuT > 0 && runningEuT > 0 && electricGenEuT > 0) {
            long euBudget = electricGenEuT + (electricStoredEu >= 32768L ? electricGenEuT / 2L : 0L);
            if (runningEuT + candidateEuT > euBudget) {
                return false;
            }
        }
        return true;
    }

    /** True if this station can execute recipes requiring {@code requiredCircuit} (<= 0 means no circuit needed). */
    public boolean supportsCircuit(int requiredCircuit) {
        if (requiredCircuit <= 0) return true;
        if (extraMachineIds.contains("gt:no_circuit")) return false;
        if (type == StationType.GT_SINGLEBLOCK && (isBronzeSteam() || isHighPressureSteam())) {
            return false;
        }
        return true;
    }

    public boolean supportsMachine(String requiredMachineId, int requiredTier) {
        return supportsMachine(requiredMachineId, requiredTier, 0, false);
    }

    public boolean supportsMachine(String requiredMachineId, int requiredTier, int requiredHeat, boolean requiresCleanroom) {
        if (isUnderpowered()) {
            return false;
        }
        if (type == StationType.GT_SINGLEBLOCK || type == StationType.GT_MULTIBLOCK) {
            boolean mapMatch = machineId.equals(requiredMachineId)
                    || extraMachineIds.contains(requiredMachineId)
                    || ("vanilla:furnace".equals(requiredMachineId) && "gt.recipe.furnace".equals(machineId));
            if (!mapMatch) {
                return false;
            }
            if (tier < requiredTier) {
                return false;
            }
            if (requiredHeat > 0 && heatCapacity < requiredHeat) {
                return false;
            }
            if (requiresCleanroom && !insideCleanroom) {
                return false;
            }
            return true;
        }
        if (type == StationType.VANILLA_FURNACE) {
            return "vanilla:furnace".equals(requiredMachineId) && requiredHeat <= 0 && !requiresCleanroom;
        }
        if (type == StationType.CAULDRON) {
            return "gt.recipe.cauldron".equals(requiredMachineId) && requiredHeat <= 0 && !requiresCleanroom;
        }
        if (type == StationType.WATER_SOURCE) {
            return "gtnhrts:water_source".equals(requiredMachineId) && requiredHeat <= 0 && !requiresCleanroom;
        }
        if (type == StationType.RAILCRAFT_COKE_OVEN) {
            return "railcraft:coke_oven".equals(requiredMachineId) && requiredHeat <= 0 && !requiresCleanroom;
        }
        if (type == StationType.CRAFTING_STATION) {
            return "vanilla:crafting_table".equals(requiredMachineId) && requiredHeat <= 0 && !requiresCleanroom;
        }
        if (type == StationType.PRODUCTION_LINE) {
            return machineId.equals(requiredMachineId);
        }
        if (type == StationType.TIC_STENCIL_TABLE || type == StationType.TIC_PART_BUILDER
                || type == StationType.TIC_TOOL_STATION || type == StationType.TIC_TOOL_FORGE
                || type == StationType.TIC_SMELTERY
                || type == StationType.TIC_CASTING_TABLE || type == StationType.TIC_CASTING_BASIN) {
            return (machineId.equals(requiredMachineId) || extraMachineIds.contains(requiredMachineId))
                    && requiredHeat <= 0 && !requiresCleanroom;
        }
        return false;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder(displayName);
        sb.append("[").append(machineId);
        if (tier > 0) sb.append(" T").append(tier);
        if (heatCapacity > 0) sb.append(" ").append(heatCapacity).append("K");
        if (insideCleanroom) sb.append(" CR");
        if (type == StationType.GT_MULTIBLOCK) {
            sb.append(" MB(").append(inputBuses.size()).append("IB/").append(outputBuses.size()).append("OB/")
                    .append(inputHatches.size()).append("IH/").append(outputHatches.size()).append("OH)");
        }
        sb.append("]@").append(pos);
        return sb.toString();
    }
}
