package com.gtnhrts.world;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.NasaTier1Layout;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 已发现的世界工作站描述符（涵盖 GT 单方块、带仓室的 GT 多方块、熔炉、工作台站点或存储容器）。
 */
public final class WorldStation {
    /** 玩家随身携带并已绑定的 AE2 无线终端虚拟工作站坐标（零寻路距离！）。 */
    public static final BlockPos3 AE2_WIRELESS_POS = new BlockPos3(0, -1000, 0);
    /** 虚拟随身/穿戴背包所使用的哨兵 Y 坐标（零寻路距离，Bug #14）。 */
    public static final int VIRTUAL_BACKPACK_Y = -1100;

    /**
     * 纯 Java、支持无头测试的蒸汽机器可用性判定规则（Bug #18 &amp; #19）：
     * 已放置的青铜/钢制蒸汽合金炉或锻造锤仅在明确证实未增压/已暂停/排气口堵塞时才会被禁用 ——
     * 绝不会仅仅因为锅炉持续产气率 &lt; 32/64 L/t 就将其禁用！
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
     * 零走位的虚拟坐标包括已绑定的 AE2 无线终端（{@code y = -1000}）、
     * 随身或穿戴的背包（{@code y = -1100}）和随身工作台（{@code y = -1200}）。
     */
    public static boolean isZeroWalkVirtualStorage(BlockPos3 pos) {
        return AE2_WIRELESS_POS.equals(pos) || isVirtualBackpackPos(pos) || PortableGrid.at(pos) != null;
    }

    public static double effectiveStorageDistSq(BlockPos3 pos, BlockPos3 origin) {
        if (pos == null) return Double.MAX_VALUE;
        if (isZeroWalkVirtualStorage(pos)) return 0.0;
        if (origin == null) return Double.MAX_VALUE;
        return pos.distSq(origin);
    }

    /** 计算在指定工作站 {@code station} 上运行配方时经超频折算后的加工耗时（单位：tick）。 */
    public static int estimateDurationTicksOn(WorldStation station, int recipeDurationTicks, int recipeMinTier, int batches) {
        return estimateDurationTicksOn(station, recipeDurationTicks, recipeMinTier, batches, 0);
    }

    public static int estimateDurationTicksOn(WorldStation station, RecipeStep recipe, int batches) {
        if (recipe.enderIo() != null) {
            long ticks = recipe.enderIo().ticks(station);
            return (int) Math.min(Integer.MAX_VALUE, ticks * Math.max(1, batches));
        }
        // GT5U 工业高炉每多 1800 K 可将一次已有的普通超频转为完美超频。温度本身不能增加电压档位。
        int heatOverclocks = 0;
        if (station != null && station.isBlastFurnace() && "gt.recipe.blastfurnace".equals(recipe.machineId)
                && recipe.requiredHeat > 0) {
            heatOverclocks = Math.max(0, station.heatCapacity - recipe.requiredHeat) / 1800;
        }
        return estimateDurationTicksOn(station, recipe.durationTicks, recipe.minTier, batches, heatOverclocks);
    }

    private static int estimateDurationTicksOn(WorldStation station, int recipeDurationTicks, int recipeMinTier,
                                                int batches, int heatOverclocks) {
        int base = Math.max(1, recipeDurationTicks);
        int stationTier = (station != null && station.tier > 0) ? station.tier : recipeMinTier;
        int overclocks = Math.min(4, Math.max(0, stationTier - Math.max(1, recipeMinTier)));
        int divisor = 1 << (overclocks + Math.min(heatOverclocks, overclocks));
        int perBatch = Math.max(1, base / divisor);
        // GT5U 青铜蒸汽单方块的配方耗时为基础值的两倍，高压钢制机使用基础值。
        long total = (long) perBatch * Math.max(1, batches);
        if (station != null && station.isBronzeSteam()) total *= 2L;
        return (int) Math.min(Integer.MAX_VALUE, total);
    }

    public final com.gtnhrts.production.lines.ProductionLine.Setup setup;
    /** 有外置输入或输出口的单机固化器不能依赖持续开窗取模。即使 setup 为 AUTO 也可能有端口。 */
    public final boolean solidifierProxy;
    public final BlockPos3 pos;
    /** 当 {@link #pos} 是暴露在外壁的砖块（例如铁路焦炉）时，可选记录主控制器 TileEntity 的真实坐标。 */
    public final BlockPos3 telemetryPos;
    public final StationType type;
    /** A block of still water is a place to fill buckets, not a machine or a tank. */
    public final boolean naturalWater;
    /** 规范化的主机器/配方表键名：例如 "vanilla:crafting_table"、"gt.recipe.alloysmelter"、"gt.recipe.blastfurnace"。 */
    public final String machineId;
    public final String displayName;
    /** GT 机器的电压等级（0=ULV，1=LV/蒸汽，2=MV，3=HV，4=EV，...）；原版方块为 0。 */
    public final int tier;
    /** GT MetaTileEntity ID；非 GT 方块为 -1。 */
    public final int metaTileId;
    /** 当前配置的 GT 编程电路编号（无电路或未知时为 -1）。 */
    public final int configuredCircuit;
    /** 仅工业高炉的逐格检查结果。未通过检查的控制器保留在管理列表供诊断。 */
    public final BlastFurnaceScan.Report blast;
    /** 工业高炉有效炉温（K），未知或不可用时为 0。 */
    public final int heatCapacity;
    /** 若该工作站位于合法成型的超净间（Cleanroom）内部，则返回 true。 */
    public final boolean insideCleanroom;
    /** 该工作站额外兼容的配方表集合（例如历史版本兼容或复合机器）。 */
    public final List<String> extraMachineIds;
    /** 挂载的多方块仓室/总线列表（单方块机器为空列表）。 */
    public final List<BlockPos3> inputBuses;
    public final List<BlockPos3> outputBuses;
    public final List<BlockPos3> inputHatches;
    public final List<BlockPos3> outputHatches;
    /** FIX-018b：针对匠魂冶炼炉（{@link StationType#TIC_SMELTERY}），是否已采集该炉缸独立的实时熔融金属快照。 */
    private final boolean smelteryFluidInventoryKnown;
    /** 该座匠魂冶炼炉独立持有的不可变熔融流体余量映射（{@link ItemKey} -> mB），防止多炉并存时跨炉混算库存。 */
    private final Map<ItemKey, Integer> smelteryFluids;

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
        // 非匠魂冶炼炉或尚未读取炉缸流体的常规站点默认置 smelteryFluidInventoryKnown = false
        this(pos, telemetryPos, type, machineId, displayName, tier, metaTileId, configuredCircuit,
                heatCapacity, insideCleanroom, extraMachineIds,
                inputBuses, outputBuses, inputHatches, outputHatches, false, Collections.emptyMap());
    }

    private WorldStation(BlockPos3 pos, BlockPos3 telemetryPos, StationType type, String machineId, String displayName,
                         int tier, int metaTileId, int configuredCircuit,
                         int heatCapacity, boolean insideCleanroom, List<String> extraMachineIds,
                         List<BlockPos3> inputBuses, List<BlockPos3> outputBuses,
                         List<BlockPos3> inputHatches, List<BlockPos3> outputHatches,
                         boolean smelteryFluidInventoryKnown, Map<ItemKey, Integer> smelteryFluids) {
        this(pos, telemetryPos, type, machineId, displayName, tier, metaTileId, configuredCircuit,
                heatCapacity, insideCleanroom, extraMachineIds, inputBuses, outputBuses, inputHatches, outputHatches,
                smelteryFluidInventoryKnown, smelteryFluids, ProductionLine.Setup.AUTO, false, null, false);
    }

    private WorldStation(BlockPos3 pos, BlockPos3 telemetryPos, StationType type, String machineId, String displayName,
                         int tier, int metaTileId, int configuredCircuit,
                         int heatCapacity, boolean insideCleanroom, List<String> extraMachineIds,
                         List<BlockPos3> inputBuses, List<BlockPos3> outputBuses,
                         List<BlockPos3> inputHatches, List<BlockPos3> outputHatches,
                         boolean smelteryFluidInventoryKnown, Map<ItemKey, Integer> smelteryFluids,
                         com.gtnhrts.production.lines.ProductionLine.Setup setup, boolean naturalWater,
                         BlastFurnaceScan.Report blast, boolean solidifierProxy) {
        this.blast = blast;
        this.setup = setup;
        this.solidifierProxy = solidifierProxy;
        this.naturalWater = naturalWater;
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
        this.smelteryFluidInventoryKnown = smelteryFluidInventoryKnown;
        // 防御性深拷贝且仅保留正数毫桶的有效流体条目，确保 WorldStation 实例完全不可变
        if (smelteryFluids == null || smelteryFluids.isEmpty()) {
            this.smelteryFluids = Collections.emptyMap();
        } else {
            Map<ItemKey, Integer> copy = new LinkedHashMap<>();
            for (Map.Entry<ItemKey, Integer> e : smelteryFluids.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    copy.put(e.getKey(), e.getValue());
                }
            }
            this.smelteryFluids = copy.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(copy);
        }
    }

    public static WorldStation craftingStation(BlockPos3 pos, String name) {
        return new WorldStation(pos, StationType.CRAFTING_STATION, "vanilla:crafting_table", name, 0, -1, -1);
    }

    private static final String AE_GRID = "ae2:crafting_terminal";

    public static WorldStation aeTerminal(BlockPos3 pos, String name, boolean crafting) {
        WorldStation storage = storage(pos, name);
        return crafting ? storage.withExtraTag(AE_GRID) : storage;
    }

    /** Only the storage view owns a stock snapshot. */
    public WorldStation craftingView() {
        return type == StationType.STORAGE && extraMachineIds.contains(AE_GRID)
                ? craftingStation(pos, displayName).withExtraTag(AE_GRID) : null;
    }

    public boolean isAeCraftingStation() {
        return type == StationType.CRAFTING_STATION && extraMachineIds.contains(AE_GRID);
    }

    public boolean isPortableGrid() {
        return type == StationType.CRAFTING_STATION && PortableGrid.at(pos) != null;
    }

    /** Wireless first, then worn, halo, automatic halo and held backpack, then placed stations. */
    public int craftingPriority() {
        if (isWirelessCraftingStation()) return 0;
        return isPortableGrid() ? PortableGrid.at(pos).ordinal() + 1 : 10;
    }

    public boolean isWirelessCraftingStation() {
        return AE2_WIRELESS_POS.equals(pos) && isAeCraftingStation();
    }

    public static WorldStation productionLine(ProductionLine line) {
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
     * 严格的机器性能/时代进阶等级评分，使更新、更快的机器自动取代老旧慢速机器：
     * <ul>
     *   <li>100+ ：大批量并行多方块（多方块冶炼炉、蒸汽烤箱、蒸汽研磨机、蒸汽铸造厂、处理阵列）</li>
     *   <li>30..100 ：按电压等级缩放的电力 GT 单方块与标准多方块（LV=30, MV=40, HV=50, EV=60, IV=70...）</li>
     *   <li>15 ：高压钢制蒸汽单方块</li>
     *   <li>10 ：青铜蒸汽单方块</li>
     *   <li>5 ：原始直开 GUI 多方块（焦炉、砖高炉）</li>
     *   <li>1 ：原版熔炉</li>
     * </ul>
     */
    public int getMachineSpeedRank() {
        if (type == StationType.ENDER_IO) {
            var machine = EnderIoMachine.forId(machineId);
            return machine == null ? 0 : machine.power(this);
        }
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
            // 面向未携带显式蒸汽标签的单元测试桩或旧版工作站的回退启发式判定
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
        return new WorldStation(pos, pos, StationType.WATER_SOURCE, "gtnhrts:water_source",
                RtsI18n.tr("gtnhrts.station.water_source", "Water Source"), 0, -1, -1,
                0, false, null, null, null, null, null, false, Map.of(),
                ProductionLine.Setup.AUTO, true, null, false);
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

    public static WorldStation nasaT1Workbench(BlockPos3 pos) {
        return new WorldStation(pos, StationType.NASA_T1_WORKBENCH, NasaTier1Layout.MACHINE_ID,
                RtsI18n.zhEn("NASA 工作台", "NASA Workbench"), 0, -1, -1);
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

    /** 构造携带当前炉缸独立熔融金属快照的匠魂冶炼炉站点实例（FIX-018b）。 */
    public static WorldStation ticSmeltery(BlockPos3 pos, Map<ItemKey, Integer> tankFluids) {
        return new WorldStation(pos, pos, StationType.TIC_SMELTERY, "tconstruct:smeltery",
                RtsI18n.tr("gtnhrts.station.tic_smeltery", "Smeltery"), 0, -1, -1,
                0, false, Collections.emptyList(),
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                true, tankFluids);
    }

    /** 返回该匠魂冶炼炉是否已采集过实时炉缸流体快照。 */
    public boolean isSmelteryFluidInventoryKnown() {
        return smelteryFluidInventoryKnown;
    }

    /** 返回该匠魂冶炼炉当前缓存的不可变炉缸熔融流体余量表（mB）。 */
    public Map<ItemKey, Integer> getSmelteryFluids() {
        return smelteryFluids;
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

    /** 针对匠魂浇筑台 / 浇筑盆（TIC_CASTING_TABLE / TIC_CASTING_BASIN）：关联的冶炼炉控制器坐标。 */
    public BlockPos3 getLinkedSmelteryPos() {
        return inputHatches.size() >= 1 ? inputHatches.get(0) : null;
    }

    /** 针对匠魂浇筑台 / 浇筑盆（TIC_CASTING_TABLE / TIC_CASTING_BASIN）：浇筑方块正上方关联的焦黑浇注口坐标。 */
    public BlockPos3 getLinkedFaucetPos() {
        return inputHatches.size() >= 2 ? inputHatches.get(1) : null;
    }

    public WorldStation withSetup(com.gtnhrts.production.lines.ProductionLine.Setup value) {
        return withSetup(value, solidifierProxy);
    }

    public WorldStation withMachineLine(ProductionLine line) {
        boolean proxy = type == StationType.GT_SINGLEBLOCK && matchesGtMap("gt.recipe.fluidsolidifier")
                && (!line.inputPorts.isEmpty() || !line.outputPorts.isEmpty());
        return withSetup(line.setup, proxy);
    }

    private WorldStation withSetup(ProductionLine.Setup value, boolean proxy) {
        if (solidifierProxy == proxy && setup.equals(value)) return this;
        return new WorldStation(pos, telemetryPos, type, machineId, displayName, tier, metaTileId, configuredCircuit,
                heatCapacity, insideCleanroom, extraMachineIds, inputBuses, outputBuses, inputHatches, outputHatches,
                smelteryFluidInventoryKnown, smelteryFluids, value, naturalWater, blast, proxy);
    }

    public WorldStation withCleanroom(boolean cleanroom) {
        if (this.insideCleanroom == cleanroom) return this;
        // 派生带超净间状态的新不可变实例时无损保留冶炼炉独立流体快照
        return new WorldStation(pos, telemetryPos, type, machineId, displayName, tier, metaTileId, configuredCircuit,
                heatCapacity, cleanroom, extraMachineIds, inputBuses, outputBuses, inputHatches, outputHatches,
                smelteryFluidInventoryKnown, smelteryFluids, setup, naturalWater, blast, solidifierProxy);
    }

    public WorldStation withExtraTag(String tag) {
        if (tag == null || tag.isEmpty() || extraMachineIds.contains(tag)) return this;
        List<String> next = new ArrayList<>(extraMachineIds);
        next.add(tag);
        return withMachineTags(next);
    }

    WorldStation withoutWaterSource() {
        List<String> next = new ArrayList<>(extraMachineIds);
        next.removeIf(tag -> "gtnhrts:water_source".equals(tag) || tag.startsWith("gtnhrts:fill_water_with/"));
        return withMachineTags(next);
    }

    private WorldStation withMachineTags(List<String> next) {
        return new WorldStation(pos, telemetryPos, type, machineId, displayName, tier, metaTileId, configuredCircuit,
                heatCapacity, insideCleanroom, next, inputBuses, outputBuses, inputHatches, outputHatches,
                smelteryFluidInventoryKnown, smelteryFluids, setup, naturalWater, blast, solidifierProxy);
    }

    /** 机器实例在重扫后会重新创建。缓存比较规划所读取的实际属性。 */
    public List<?> planningProperties() {
        return java.util.Arrays.asList(pos, telemetryPos, type, machineId, displayName, tier, metaTileId,
                configuredCircuit, heatCapacity, insideCleanroom, extraMachineIds, inputBuses, outputBuses,
                inputHatches, outputHatches, smelteryFluidInventoryKnown, smelteryFluids, setup, naturalWater, blast, solidifierProxy);
    }

    public boolean isUnderpowered() {
        return extraMachineIds.contains("gt:underpowered");
    }

    public boolean isSteamMultiblock() {
        if (type != StationType.GT_MULTIBLOCK) return false;
        // The GT++ range also contains the electric forge hammer, fluid heater and replicator.
        if (switch (metaTileId) {
            case 31041, 31078, 31080, 31082, 31083, 31084, 31085, 31086, 31087 -> true;
            default -> false;
        }) return true;
        String name = displayName == null ? "" : displayName.toLowerCase(java.util.Locale.ROOT);
        return name.contains("steam ") || name.contains("蒸汽");
    }

    public boolean isBronzeSteam() {
        return extraMachineIds.contains("gt:steam_bronze");
    }

    public boolean isHighPressureSteam() {
        return extraMachineIds.contains("gt:steam_hp");
    }

    /** Bug #125：GT 单方块机器的物理物品输入槽位数（无限制或多方块时默认为 99）。 */
    public int getItemInputSlots() {
        if (type == StationType.ENDER_IO) {
            var machine = EnderIoMachine.forId(machineId);
            return machine == null ? 0 : machine.inputs;
        }
        for (String tag : extraMachineIds) {
            if (tag != null && tag.startsWith("gt:in_slots=")) {
                try {
                    return Math.max(1, Integer.parseInt(tag.substring("gt:in_slots=".length())));
                } catch (NumberFormatException ignored) {}
            }
        }
        return 99;
    }

    /**
     * Bug #97b + FIX-042：工作站可产出的最大物理物品输出槽位数（优先读取显式 {@code gt:out_slots=<N>} 标签，
     * 同时覆盖单方块机器与覆写了 {@code getItemOutputLimit() == 1} 的蒸汽研磨机多方块；未带标签的单元测试单方块研磨机按 GT5u 等级回退）。
     */
    public int getItemOutputSlots() {
        if (type == StationType.ENDER_IO) {
            var machine = EnderIoMachine.forId(machineId);
            return machine == null ? 0 : machine.outputs;
        }
        for (String tag : extraMachineIds) {
            if (tag != null && tag.startsWith("gt:out_slots=")) {
                try {
                    return Math.max(1, Integer.parseInt(tag.substring("gt:out_slots=".length())));
                } catch (NumberFormatException ignored) {}
            }
        }
        if (type == StationType.GT_SINGLEBLOCK && "gt.recipe.macerator".equals(machineId)) {
            if (tier <= 2) return 1;
            if (tier == 3) return 2;
            if (tier == 4) return 3;
            return 4;
        }
        return 99;
    }

    /**
     * 校验当前工作站的物理固体输入槽数、固体副产物输出槽位上限（如单输出槽 LV/MV 研磨机与蒸汽研磨机多方块禁止承接
     * {@code primaryOutputSlotIndex >= 1} 的石榴石/荧石等副产物配方）、流体输入/输出储罐数及多方块输入/输出总线配置
     * 是否足以完整执行指定配方的物理 I/O 需求（零 Minecraft 类依赖，FIX-042）。
     */
    public boolean supportsPhysicalCapacity(int fluidInCount,
                                            int fluidOutCount,
                                            int itemInCount,
                                            int itemOutCount,
                                            int requiredCircuit,
                                            boolean primaryOutputIsFluid,
                                            int primaryOutputSlotIndex) {
        if (type == StationType.ENDER_IO) {
            return fluidInCount == 0 && fluidOutCount == 0 && !primaryOutputIsFluid && requiredCircuit <= 0
                    && itemInCount <= getItemInputSlots() && itemOutCount <= getItemOutputSlots()
                    && primaryOutputSlotIndex < getItemOutputSlots();
        }
        if (!primaryOutputIsFluid && primaryOutputSlotIndex >= getItemOutputSlots()) {
            return false;
        }
        if (type == StationType.GT_SINGLEBLOCK) {
            if (fluidInCount > 1 || fluidOutCount > 1) {
                return false;
            }
            if (itemInCount > getItemInputSlots()) {
                return false;
            }
            return true;
        }
        if (type == StationType.GT_MULTIBLOCK) {
            if (fluidInCount > getInputFluidTankCapacity() || fluidOutCount > outputHatches.size()) {
                return false;
            }
            if ((itemInCount > 0 || requiredCircuit >= 0) && inputBuses.isEmpty()) {
                return false;
            }
            if (itemOutCount > 0 && outputBuses.isEmpty()) {
                return false;
            }
            return true;
        }
        return true;
    }

    /** Bug #96a：多方块结构所挂载的 GT5U 维护仓坐标；若未发现则为 null。 */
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
     * 多方块结构实际可用的独立流体输入储罐总槽位数（通过 {@code gt:fl_in_cap=<n>} 识别 GT5U 四仓 4 槽与九仓 9 槽
     * {@code MTEHatchMultiInput} 多重输入仓，否则回退为 {@code inputHatches.size()}）。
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
     * 纯 Java 并发功率预算守卫（Bug #58）：确保 ProductionJob 并发派发的蒸汽或电力机器数量
     * 绝不超出当前活跃锅炉 L/t 或发电机 EU/t 上限，防止欠压断电与配方无限重启，同时始终允许至少 1 台机器运行。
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

    /** 若该工作站可执行要求 {@code requiredCircuit} 编程电路的配方（<= 0 表示无需编程电路），则返回 true。 */
    public boolean supportsCircuit(int requiredCircuit) {
        if (requiredCircuit <= 0) return true;
        if (type == StationType.ENDER_IO || extraMachineIds.contains("gt:no_circuit")) return false;
        if (type == StationType.GT_SINGLEBLOCK && (isBronzeSteam() || isHighPressureSteam())) {
            return false;
        }
        return true;
    }

    /** 实际每槽毫桶容量，和可同时容纳的流体种类数分开。 */
    public int inputFluidVolume(int fallback) {
        for (String tag : extraMachineIds) {
            if (!tag.startsWith("gt:fl_in_mb=")) continue;
            try {
                int amount = Integer.parseInt(tag.substring("gt:fl_in_mb=".length()));
                if (amount > 0) return amount;
            } catch (NumberFormatException ignored) {}
        }
        return fallback;
    }

    public boolean sharesMaterialPortWith(WorldStation other) {
        return other != null && type == StationType.GT_MULTIBLOCK && other.type == type
                && !pos.equals(other.pos) && machineId.equals(other.machineId)
                && (!Collections.disjoint(inputBuses, other.inputBuses)
                    || !Collections.disjoint(inputHatches, other.inputHatches)
                || !Collections.disjoint(outputBuses, other.outputBuses)
                || !Collections.disjoint(outputHatches, other.outputHatches));
    }

    WorldStation withBlastReport(BlastFurnaceScan.Report report) {
        return new WorldStation(pos, telemetryPos, type, machineId, displayName, tier, metaTileId, configuredCircuit,
                heatCapacity, insideCleanroom, extraMachineIds, inputBuses, outputBuses, inputHatches, outputHatches,
                smelteryFluidInventoryKnown, smelteryFluids, setup, naturalWater, report, solidifierProxy);
    }

    public boolean inspectionFailed() {
        return blast != null && blast.blocked();
    }

    /** 控制器窗口同步时，再核实规划后是否换过线圈、能源仓或进出料位置。 */
    public boolean sameBlastHardware(WorldStation other) {
        return blast != null && !inspectionFailed() && other != null && other.blast != null && !other.inspectionFailed()
                && pos.equals(other.pos) && metaTileId == other.metaTileId && machineId.equals(other.machineId)
                && tier == other.tier && heatCapacity == other.heatCapacity && blast.baseHeat() == other.blast.baseHeat()
                && blast.coilTier() == other.blast.coilTier() && blast.voltage() == other.blast.voltage()
                && blast.ports().equals(other.blast.ports()) && extraMachineIds.equals(other.extraMachineIds);
    }

    public boolean isBlastFurnace() {
        return type == StationType.GT_MULTIBLOCK && matchesGtMap("gt.recipe.blastfurnace");
    }

    public boolean sharesBlastInputWith(WorldStation peer) {
        return peer != null && !pos.equals(peer.pos) && isBlastFurnace() && peer.isBlastFurnace()
                && !Collections.disjoint(inputBuses, peer.inputBuses);
    }

    public boolean matchesGtMap(String requiredMachineId) {
        return (type == StationType.GT_SINGLEBLOCK || type == StationType.GT_MULTIBLOCK)
                && (machineId.equals(requiredMachineId) || extraMachineIds.contains(requiredMachineId)
                || ("vanilla:furnace".equals(requiredMachineId) && "gt.recipe.furnace".equals(machineId)));
    }

    public boolean supportsMachine(String requiredMachineId, int requiredTier) {
        return supportsMachine(requiredMachineId, requiredTier, 0, false);
    }

    public boolean supportsMachine(String requiredMachineId, int requiredTier, int requiredHeat, boolean requiresCleanroom) {
        if (inspectionFailed() || isUnderpowered()) {
            return false;
        }
        if (type == StationType.GT_SINGLEBLOCK || type == StationType.GT_MULTIBLOCK) {
            if (!matchesGtMap(requiredMachineId)) {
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
        if (type == StationType.ENDER_IO) {
            return machineId.equals(requiredMachineId) && EnderIoMachine.forId(machineId) != null
                    && requiredTier <= 0 && requiredHeat <= 0 && !requiresCleanroom
                    && !extraMachineIds.contains("enderio:furnace_only");
        }
        if (type == StationType.VANILLA_FURNACE) {
            return "vanilla:furnace".equals(requiredMachineId) && requiredHeat <= 0 && !requiresCleanroom;
        }
        if (type == StationType.CAULDRON) {
            return "gt.recipe.cauldron".equals(requiredMachineId) && requiredHeat <= 0 && !requiresCleanroom;
        }
        if (type == StationType.WATER_SOURCE || (type == StationType.STORAGE && extraMachineIds.contains("gtnhrts:water_source"))) {
            return "gtnhrts:water_source".equals(requiredMachineId) && requiredHeat <= 0 && !requiresCleanroom;
        }
        if (type == StationType.RAILCRAFT_COKE_OVEN) {
            return "railcraft:coke_oven".equals(requiredMachineId) && requiredHeat <= 0 && !requiresCleanroom;
        }
        if (type == StationType.CRAFTING_STATION) {
            return "vanilla:crafting_table".equals(requiredMachineId) && requiredHeat <= 0 && !requiresCleanroom;
        }
        if (type == StationType.NASA_T1_WORKBENCH) {
            return machineId.equals(requiredMachineId) && requiredTier <= 0 && requiredHeat <= 0 && !requiresCleanroom;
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
