package com.rtsforeman.legacy.production.execution;

import com.rtsforeman.legacy.production.execution.ProductionJob.FluidContainerReservationPolicy;
import com.rtsforeman.legacy.production.execution.actions.CauldronWashAction;
import com.rtsforeman.legacy.production.execution.actions.MachineProcessAction;
import com.rtsforeman.legacy.production.execution.actions.MultiblockProcessAction;
import com.rtsforeman.legacy.production.lines.ProductionLineStore;
import com.rtsforeman.legacy.production.recipe.InGameRecipeSource.CokeOvenBucketPolicy;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.RecipeStep;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.GtMachineInspector;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class StageSupplies {
    private static final ItemKey GT_MAINTENANCE_TOOLBOX =
            ItemKey.of("gregtech:gt.Item_Toolbox", ItemKey.WILDCARD_META, "GT Maintenance Toolbox");
    private static final ItemKey IC2_TOOLBOX = ItemKey.of("IC2:itemToolbox", ItemKey.WILDCARD_META, "IC2 Toolbox");
    private static final ItemKey DUCT_TAPE = ItemKey.of("gregtech:gt.metaitem.01", 32764, "Duct Tape");
    private static final ItemKey SOFT_MALLET = ItemKey.of("gregtech:gt.metatool.01", 14, "Soft Mallet");
    private static final ItemKey WATER_BUCKET = ItemKey.of("minecraft:water_bucket", 0, "Water Bucket");
    private static final ItemKey CLAY_WATER_BUCKET =
            ItemKey.of("IguanaTweaksTConstruct:clayBucketWater", 0, "Clay Water Bucket");
    private static final ItemKey EMPTY_BUCKET = ItemKey.of("minecraft:bucket", 0, "Bucket");
    private static final ItemKey EMPTY_CLAY_BUCKET =
            ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket");

    /** 原版熔炉燃料候选优先级（焦煤 → 煤炭 → 烈焰棒 → 原木 → 木板），与运行期取燃料顺序一致。 */
    static final ItemKey[] VANILLA_FURNACE_FUEL_CANDIDATES = new ItemKey[]{
            ItemKey.of("Railcraft:fuel.coke", 0, "Coal Coke"),
            ItemKey.of("gregtech:gt.metaitem.01", 32539, "Coal Coke"),
            ItemKey.of("minecraft:coal", ItemKey.WILDCARD_META, "Coal"),
            ItemKey.of("minecraft:blaze_rod", 0, "Blaze Rod"),
            ItemKey.of("minecraft:log", ItemKey.WILDCARD_META, "Wood"),
            ItemKey.of("minecraft:log2", ItemKey.WILDCARD_META, "Wood"),
            ItemKey.of("minecraft:planks", ItemKey.WILDCARD_META, "Planks")
    };

    private final JobReservations reservations;

    StageSupplies(JobReservations reservations) {
        this.reservations = reservations;
    }

    /** 一种可作原版熔炉燃料的实物：key、可用件数、单件燃烧 tick。 */
    static final class FuelStack {
        final ItemKey key;
        final int count;
        final int burnTicksPerItem;

        FuelStack(ItemKey key, int count, int burnTicksPerItem) {
            this.key = key;
            this.count = Math.max(0, count);
            this.burnTicksPerItem = Math.max(0, burnTicksPerItem);
        }
    }

    /** 未启动原版熔炉的燃料规划结果：每 stage 需求（用于预留）与总预取需求（已按随身燃料调整）。 */
    static final class UpcomingFuelPlan {
        /** 与输入 stage 顺序一一对应；每项为该 stage 预计消耗的燃料（随身已带 + 需从仓储取）。 */
        final List<Map<ItemKey, Integer>> perStage = new ArrayList<>();
        /** 预取总额：仓储需取 + 本计划实际会用到的随身燃料（供 alreadyHave 抵扣）。 */
        final Map<ItemKey, Integer> prefetchDemand = new LinkedHashMap<>();
    }

    /**
     * 为运行中工序构建单趟流式补料的目标携带量清单：
     * 对多方块大批量固体输入按输入总线数量限流为每轮 2 组/总线（128 件），避免一次性拉取 7~10 组矿粉挤占收锭与装排液空单元的背包空位。
     */
    static Map<ItemKey, Integer> topUpRequirements(ActiveMachineRun run) {
        if (run == null) return Collections.emptyMap();
        Map<ItemKey, Integer> raw = run.getRemainingTopUpDeficits();
        if (raw.isEmpty() || (!run.isMultiblock() && !run.usesMachineIo())) {
            return raw;
        }
        int inputBusCount = run.parallel != null ? Math.max(1, run.parallel.buses.size())
                : (run.assignedStation != null && run.assignedStation.inputBuses != null)
                ? Math.max(1, run.assignedStation.inputBuses.size()) : 1;
        int batches = (run.stage != null) ? Math.max(1, run.stage.batches) : 1;
        Map<ItemKey, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : raw.entrySet()) {
            ItemKey k = e.getKey();
            int rem = e.getValue() != null ? e.getValue() : 0;
            if (k == null || rem <= 0) continue;
            if (k.isFluid() || k.isSmelteryFluid()) {
                out.put(k, rem);
            } else {
                int totalForStage = (run.stage != null && run.stage.consumedInputs != null)
                        ? run.stage.consumedInputs.getOrDefault(k, rem) : rem;
                int singleBatchMin = Math.max(1, (totalForStage + batches - 1) / batches);
                int capped = MultiblockProcessAction.MultiblockTopUpCollectPolicy
                        .computeMultiblockTopUpTargetCarryPerSolidKey(rem, inputBusCount, singleBatchMin);
                if (capped > 0) {
                    out.put(k, capped);
                }
            }
        }
        return out;
    }

    Map<ItemKey, Integer> forCollection(Minecraft mc, ActiveMachineRun run, Map<ItemKey, Integer> inventory) {
        Map<ItemKey, Integer> deficits = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> req : topUpRequirements(run).entrySet()) {
            int have = StorageCapacity.countMatching(inventory, req.getKey());
            int needed = FluidContainers.waterCarryRequirement(run.stage, req.getKey(), req.getValue(), run);
            if (have < needed) {
                deficits.put(req.getKey(), needed - have);
            }
        }
        boolean needsResidualReclaimCell = false;
        for (Map.Entry<ItemKey, Integer> e : run.stage.consumedInputs.entrySet()) {
            if (e.getKey().isFluid() && e.getValue() > 0 && (e.getValue() % 1000 != 0)) {
                String fn = e.getKey().getFluidName();
                if (!"water".equalsIgnoreCase(fn) && !"oil".equalsIgnoreCase(fn) && !"oil_heavy".equalsIgnoreCase(fn)) {
                    needsResidualReclaimCell = true;
                    break;
                }
            }
        }
        boolean stalledMultiblockWithOutputHatches = !run.usesMachineIo() && run.isMultiblock()
                && run.emptyCollectVisits >= 1
                && run.assignedStation != null
                && !run.assignedStation.outputHatches.isEmpty();
        // 若为焦炉桶装杂酚油配方，在前往收取焦炭/杂酚油前自动按剩余桶数补取空铁桶或粘土桶
        if (CokeOvenBucketPolicy.isCokeOvenBucketRecipeId(run.stage.recipe.recipeId)) {
            int remBuckets = Math.max(0, run.stage.expectedOutputCount - run.collectedOutput);
            if (remBuckets > 0) {
                for (Map.Entry<ItemKey, Integer> e : run.stage.consumedInputs.entrySet()) {
                    ItemStack probe = ItemKeyAdapter.toStack(e.getKey());
                    if (probe != null && ItemKeyAdapter.isEmptyFluidContainer(probe)) {
                        int wantEmpty = Math.min(16, remBuckets);
                        int haveEmpty = StorageCapacity.countMatching(inventory, e.getKey());
                        if (haveEmpty < wantEmpty) {
                            deficits.putIfAbsent(e.getKey(), wantEmpty - haveEmpty);
                        }
                    }
                }
            }
        }
        if (run.stage.recipe.producesFluid() || needsResidualReclaimCell || stalledMultiblockWithOutputHatches) {
            int wantCells = FluidContainers.drainCellTarget(run.stage, run.collectedOutput, true);
            boolean allowStandardCells = !needsResidualReclaimCell
                    && run.stage.recipe.producesFluid()
                    && (FluidContainers.isStageOutputFluidThousandMultiple(run.stage.recipe)
                    || ("railcraft:coke_oven".equals(run.stage.recipe.machineId) && run.stage.recipe.primaryOutput.isFluid()
                        && run.stage.expectedOutputCount - run.collectedOutput >= 1000));
            boolean allowBuckets = allowStandardCells
                    && !FluidContainers.stageConsumesFluid(run.stage)
                    && FluidContainers.canAnyBucketAcceptStageOutputFluids(run.stage.recipe);
            FluidContainers.addEmptyFluidContainerDeficits(mc, deficits, wantCells,
                    allowStandardCells && FluidContainers.acceptsStandardCell(run.stage.recipe), allowBuckets);
        }
        // 不以熄火推断缺燃料，正常烧完也会熄火。开窗确认后只给本炉尚未烧完的原料备燃料。
        if (run.assignedStation != null && run.assignedStation.type == StationType.VANILLA_FURNACE
                && run.unlitFurnaceInputs > 0) {
            int remItems = run.stage.expectedOutputCount - run.collectedOutput;
            int remBatches = remItems <= 0 ? 0 : 1 + (remItems - 1) / run.stage.recipe.primaryOutputCount;
            addVanillaFurnaceFuelDeficits(mc, deficits, run.assignedStation,
                    Math.min(remBatches, run.unlitFurnaceInputs), run.stage, run.remainingItemsToLoad, true);
        }
        return deficits;
    }

    /**
     * P0 纯燃料规划（零 Minecraft 依赖，便于单测）：
     * 按 stage 启动顺序逐个模拟“先用随身安全燃料、不足再从仓储按候选优先级补”，
     * 每个 stage 的燃料件数按 MachineProcessAction 实际逐炉装载口径
     * {@code ceil(剩余燃烧 tick / 单件燃烧 tick)} 计算。
     * 未来阶段尚未投料，等价于 confirmedEmpty=true：不抵扣炉内余燃/已装燃料，按完整 batches 估算。
     *
     * @param stageBurnTicks 未启动原版熔炉 stage 的完整燃烧 tick 需求（batches * durationTicks），按 stageIndex 升序
     * @param carriedFuel    玩家随身安全燃料（按背包槽位顺序）
     * @param storageOptions 从全局仓储可用燃料按候选优先级展开的选项（含库存件数与单件燃烧 tick）
     */
    static UpcomingFuelPlan planUpcomingFurnaceFuel(List<Integer> stageBurnTicks,
                                                    List<FuelStack> carriedFuel,
                                                    List<FuelStack> storageOptions) {
        UpcomingFuelPlan plan = new UpcomingFuelPlan();
        Map<ItemKey, Integer> carriedRemaining = new LinkedHashMap<>();
        Map<ItemKey, Integer> carriedBurnPer = new LinkedHashMap<>();
        if (carriedFuel != null) {
            for (FuelStack stack : carriedFuel) {
                if (stack == null || stack.key == null || stack.count <= 0 || stack.burnTicksPerItem <= 0) continue;
                carriedRemaining.merge(stack.key, stack.count, Integer::sum);
                carriedBurnPer.putIfAbsent(stack.key, stack.burnTicksPerItem);
            }
        }
        List<FuelStack> options = new ArrayList<>();
        Map<ItemKey, Integer> optionRemaining = new LinkedHashMap<>();
        if (storageOptions != null) {
            for (FuelStack option : storageOptions) {
                if (option == null || option.key == null || option.count <= 0 || option.burnTicksPerItem <= 0) continue;
                options.add(option);
                optionRemaining.merge(option.key, option.count, Integer::sum);
            }
        }
        if (stageBurnTicks == null) return plan;
        for (Integer burnBoxed : stageBurnTicks) {
            int burn = burnBoxed != null ? Math.max(0, burnBoxed) : 0;
            Map<ItemKey, Integer> stageNeed = new LinkedHashMap<>();
            long rem = burn;
            // 1) 随身安全燃料优先（与 addVanillaFurnaceFuelDeficits 的读取顺序一致），按实际可装炉件数消耗。
            for (Map.Entry<ItemKey, Integer> e : carriedRemaining.entrySet()) {
                if (rem <= 0) break;
                int per = carriedBurnPer.getOrDefault(e.getKey(), 0);
                int have = e.getValue() != null ? e.getValue() : 0;
                if (per <= 0 || have <= 0) continue;
                int use = (int) Math.min((long) have, 1L + (rem - 1L) / per);
                if (use <= 0) continue;
                e.setValue(have - use);
                stageNeed.merge(e.getKey(), use, Integer::sum);
                rem -= (long) use * per;
            }
            // 2) 仓储燃料按候选优先级补足；同一 key 的不同候选合并计数。
            if (rem > 0) {
                for (FuelStack option : options) {
                    if (rem <= 0) break;
                    int have = optionRemaining.getOrDefault(option.key, 0);
                    if (have <= 0 || option.burnTicksPerItem <= 0) continue;
                    int take = (int) Math.min((long) have, 1L + (rem - 1L) / option.burnTicksPerItem);
                    if (take <= 0) continue;
                    optionRemaining.put(option.key, have - take);
                    stageNeed.merge(option.key, take, Integer::sum);
                    rem -= (long) take * option.burnTicksPerItem;
                }
            }
            plan.perStage.add(stageNeed);
            for (Map.Entry<ItemKey, Integer> e : stageNeed.entrySet()) {
                int amount = e.getValue() != null ? e.getValue() : 0;
                if (e.getKey() != null && amount > 0) {
                    plan.prefetchDemand.merge(e.getKey(), amount, Integer::sum);
                }
            }
        }
        return plan;
    }

    /** 全局仓储固体库存 → 按候选优先级展开的原版熔炉燃料选项（与运行期 addVanillaFurnaceFuelDeficits 的候选顺序一致）。 */
    static List<FuelStack> buildFurnaceFuelOptions(Map<ItemKey, Integer> globalSolidStock) {
        List<FuelStack> out = new ArrayList<>();
        if (globalSolidStock == null || globalSolidStock.isEmpty()) return out;
        Set<ItemKey> seen = new LinkedHashSet<>();
        for (ItemKey candidate : VANILLA_FURNACE_FUEL_CANDIDATES) {
            for (Map.Entry<ItemKey, Integer> entry : globalSolidStock.entrySet()) {
                ItemKey key = entry.getKey();
                int count = entry.getValue() != null ? entry.getValue() : 0;
                if (key == null || count <= 0 || seen.contains(key) || !key.matches(candidate)) continue;
                ItemStack sample = ItemKeyAdapter.toStack(key);
                if (sample == null || !MachineProcessAction.isSafeFurnaceFuelStack(sample)) continue;
                int burnPer = TileEntityFurnace.getItemBurnTime(sample);
                if (burnPer <= 0) continue;
                seen.add(key);
                out.add(new FuelStack(key, count, burnPer));
            }
        }
        return out;
    }

    /** 采集玩家主背包里可安全投入原版熔炉的燃料（按槽位顺序，单位：件数 + 单件燃烧 tick）。 */
    static List<FuelStack> collectCarriedSafeFurnaceFuel(Minecraft mc) {
        List<FuelStack> out = new ArrayList<>();
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return out;
        Map<ItemKey, Integer> counts = new LinkedHashMap<>();
        Map<ItemKey, Integer> burnPer = new LinkedHashMap<>();
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (st == null || st.stackSize <= 0 || !MachineProcessAction.isSafeFurnaceFuelStack(st)) continue;
            ItemKey key = ItemKeyAdapter.fromStack(st);
            int burn = TileEntityFurnace.getItemBurnTime(st);
            if (key == null || burn <= 0) continue;
            counts.merge(key, st.stackSize, Integer::sum);
            burnPer.putIfAbsent(key, burn);
        }
        for (Map.Entry<ItemKey, Integer> e : counts.entrySet()) {
            out.add(new FuelStack(e.getKey(), e.getValue(), burnPer.getOrDefault(e.getKey(), 0)));
        }
        return out;
    }

    /** 未启动 stage 的完整燃烧 tick 需求（confirmedEmpty=true：不抵扣炉内余燃/已装燃料）。 */
    static int upcomingFurnaceBurnTicks(ProductionPlan.PlannedStage stage) {
        if (stage == null || stage.recipe == null || stage.batches <= 0) return 0;
        return MachineProcessAction.FurnaceFuelLogic.computeDeficitBurnTicks(
                stage.batches, stage.recipe.durationTicks, 0, 0, 0);
    }

    /**
     * 未启动 stage 的可复用站点耗材估算（未来需求口径，不改变当前 stage 的 addStationSupplies 行为）：
     * GT 维护工具箱/软锤、炼药锅水桶。原版熔炉燃料由 {@link #planUpcomingFurnaceFuel} 整体估算。
     * 只按全局仓储库存选择候选（与运行期优先级一致）；调用方还需用当前选中箱库存过滤后才会真正预取。
     */
    Map<ItemKey, Integer> planUpcomingSharedSupplies(Minecraft mc, ProductionPlan.PlannedStage stage,
                                                     Map<ItemKey, Integer> globalSolidStock) {
        Map<ItemKey, Integer> out = new LinkedHashMap<>();
        if (stage == null || stage.recipe == null) return out;
        if (stage.station != null && ProductionLineStore.get().findSingleMachineProxy(stage.station.pos) != null) {
            return out;
        }
        if (stage.station != null && stage.station.type == StationType.GT_MULTIBLOCK
                && mc != null && mc.theWorld != null) {
            BlockPos3 maintPos = stage.station.getMaintenanceHatchPos();
            if (maintPos != null
                    && GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, stage.station.pos, maintPos)
                    && MultiblockProcessAction.findDuctTapeOrToolboxSlot(mc) < 0) {
                addFirstAvailableFromStock(out, globalSolidStock,
                        GT_MAINTENANCE_TOOLBOX, IC2_TOOLBOX, DUCT_TAPE);
            }
            if (GtMachineInspector.isMultiblockWorkDisabled(mc.theWorld, stage.station.pos)
                    && MultiblockProcessAction.findSoftMalletSlot(mc) < 0
                    && globalSolidStock != null
                    && StorageCapacity.countMatching(globalSolidStock, SOFT_MALLET) > 0) {
                out.putIfAbsent(SOFT_MALLET, 1);
            }
        }
        if (stage.recipe.kind == RecipeStep.Kind.CAULDRON_WASH
                && stage.station != null && mc != null && mc.theWorld != null) {
            int waterLvl = mc.theWorld.getBlockMetadata(stage.station.pos.x, stage.station.pos.y, stage.station.pos.z);
            int neededWaterLevels = ProductionJob.computeNeededCauldronWaterLevels(stage.batches);
            if ((waterLvl <= 0 || neededWaterLevels > waterLvl)
                    && !CauldronWashAction.hasAnyBucketInInv(mc)) {
                addFirstAvailableFromStock(out, globalSolidStock,
                        WATER_BUCKET, CLAY_WATER_BUCKET, EMPTY_BUCKET, EMPTY_CLAY_BUCKET);
            }
        }
        return out;
    }

    void addStationSupplies(Minecraft mc, ProductionPlan.PlannedStage stage, Map<ItemKey, Integer> deficits) {
        // 外置 IO 不会打开机器，燃料和维护工具不能和配方原料一起塞进输入箱。
        if (stage.station != null && ProductionLineStore.get().findSingleMachineProxy(stage.station.pos) != null) return;
        // 派发需要维护检修的 GT 多方块机器时，严格优先提取可重复使用的
        // GT 维护工具箱 / IC2 工具箱；仅当仓储中没有工具箱时才回退提取胶带（Duct Tape）。
        if (stage.station != null && stage.station.type == StationType.GT_MULTIBLOCK && mc.theWorld != null) {
            BlockPos3 maintPos = stage.station.getMaintenanceHatchPos();
            if (maintPos != null
                    && GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, stage.station.pos, maintPos)
                    && MultiblockProcessAction.findDuctTapeOrToolboxSlot(mc) < 0) {
                addFirstAvailable(deficits, GT_MAINTENANCE_TOOLBOX, IC2_TOOLBOX, DUCT_TAPE);
            }
            // 若多方块机器处于停机状态（红灯，例如更换仓室/线圈后），且玩家的软锤
            // 被收纳在工具箱内或已卸回仓储，则自动从仓储提取一把软锤（Soft Mallet）。
            if (GtMachineInspector.isMultiblockWorkDisabled(mc.theWorld, stage.station.pos)
                    && MultiblockProcessAction.findSoftMalletSlot(mc) < 0) {
                if (!StationRegistry.get().findStoragesContaining(SOFT_MALLET).isEmpty()) {
                    deficits.putIfAbsent(SOFT_MALLET, 1);
                }
            }
        }

        // 炼药锅洗矿每格水位最多可清洗 64 个物品（需水量按 (stage.batches + 63) / 64 计算）。
        if (stage.recipe.kind == RecipeStep.Kind.CAULDRON_WASH
                && stage.station != null && mc.theWorld != null) {
            int waterLvl = mc.theWorld.getBlockMetadata(stage.station.pos.x, stage.station.pos.y, stage.station.pos.z);
            int neededWaterLevels = ProductionJob.computeNeededCauldronWaterLevels(stage.batches);
            if ((waterLvl <= 0 || neededWaterLevels > waterLvl)
                    && !CauldronWashAction.hasAnyBucketInInv(mc)) {
                addFirstAvailable(deficits, WATER_BUCKET, CLAY_WATER_BUCKET, EMPTY_BUCKET, EMPTY_CLAY_BUCKET);
            }
        }

        // 原版熔炉燃料补充（焦煤 / 煤炭 / 烈焰棒 -> 原木 -> 木板，严格遵循 GTNH 燃烧热值换算）
        if (stage.station != null && stage.station.type == StationType.VANILLA_FURNACE) {
            addVanillaFurnaceFuelDeficits(mc, deficits, stage.station, stage.batches, stage, stage.consumedInputs, false);
        }
    }

    private static void addFirstAvailable(Map<ItemKey, Integer> deficits, ItemKey... candidates) {
        for (ItemKey candidate : candidates) {
            if (!StationRegistry.get().findStoragesContaining(candidate).isEmpty()) {
                deficits.putIfAbsent(candidate, 1);
                return;
            }
        }
    }

    /** 未来需求估算专用：从聚合后的全局固体库存里找第一个可用候选（不触碰运行期行为）。 */
    private static void addFirstAvailableFromStock(Map<ItemKey, Integer> target, Map<ItemKey, Integer> stock,
                                                   ItemKey... candidates) {
        if (target == null || stock == null || stock.isEmpty()) return;
        for (ItemKey candidate : candidates) {
            if (StorageCapacity.countMatching(stock, candidate) > 0) {
                target.putIfAbsent(candidate, 1);
                return;
            }
        }
    }

    private void addVanillaFurnaceFuelDeficits(Minecraft mc, Map<ItemKey, Integer> deficits,
                                               WorldStation furnaceStation, int remainingSmelts,
                                               ProductionPlan.PlannedStage stage, Map<ItemKey, Integer> pendingInputs,
                                               boolean confirmedEmpty) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || furnaceStation == null || remainingSmelts <= 0) {
            return;
        }
        int activeBurnTicks = 0;
        int loadedCount = 0;
        int loadedBurnPerItem = 0;
        TileEntity te = mc.theWorld.getTileEntity(furnaceStation.pos.x, furnaceStation.pos.y, furnaceStation.pos.z);
        if (!confirmedEmpty && te instanceof TileEntityFurnace) {
            TileEntityFurnace fur = (TileEntityFurnace) te;
            activeBurnTicks = fur.furnaceBurnTime;
            ItemStack slot1 = fur.getStackInSlot(1);
            if (slot1 != null && slot1.stackSize > 0) {
                loadedCount = slot1.stackSize;
                loadedBurnPerItem = TileEntityFurnace.getItemBurnTime(slot1);
            }
        }
        int deficitBurn = MachineProcessAction.FurnaceFuelLogic.computeDeficitBurnTicks(
                remainingSmelts, stage.recipe.durationTicks, activeBurnTicks, loadedCount, loadedBurnPerItem);
        if (deficitBurn <= 0) {
            return;
        }
        // 和实际投炉使用相同的本地预留口径。箱内已有的原木可以承担后续造纸需求。
        Map<ItemKey, Integer> carryReserve = reservations.playerReservationsExcluding(stage.stageIndex);
        pendingInputs.forEach((key, count) -> carryReserve.merge(key, count, Integer::sum));
        Map<ItemKey, Integer> remainingCarried = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        int remBurn = deficitBurn;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (st == null || st.stackSize <= 0 || !MachineProcessAction.isSafeFurnaceFuelStack(st)) continue;
            ItemKey key = ItemKeyAdapter.fromStack(st);
            int heldBack = FluidContainerReservationPolicy.consumeMatchingReservation(carryReserve, key, st.stackSize);
            int usable = st.stackSize - heldBack;
            remainingCarried.computeIfPresent(key, (k, n) -> Math.max(0, n - usable));
            long usableTicks = (long) usable * TileEntityFurnace.getItemBurnTime(st);
            remBurn = (int) Math.max(0L, remBurn - usableTicks);
            if (remBurn == 0) return;
        }
        Map<ItemKey, Integer> storageStock = FluidContainerReservationPolicy.collectAllOtherStoragesSolidStock(
                StationRegistry.get().getStorageContentsSnapshot(), null);
        Map<ItemKey, Integer> globalReserve = reservations.solidReservationsExcluding(stage.stageIndex);
        pendingInputs.forEach((key, count) -> globalReserve.merge(key, count, Integer::sum));
        Map<ItemKey, Integer> storageReserve = FluidContainerReservationPolicy.computeLocalSolidReservationsAfterElsewhereStock(
                globalReserve, remainingCarried);
        for (ItemKey candidate : VANILLA_FURNACE_FUEL_CANDIDATES) {
            for (Map.Entry<ItemKey, Integer> entry : storageStock.entrySet()) {
                ItemKey key = entry.getKey();
                if (!key.matches(candidate)) continue;
                ItemStack sample = ItemKeyAdapter.toStack(key);
                if (!MachineProcessAction.isSafeFurnaceFuelStack(sample)) continue;
                int burnPer = TileEntityFurnace.getItemBurnTime(sample);
                int reserved = FluidContainerReservationPolicy.consumeMatchingReservation(storageReserve, key, entry.getValue());
                int count = Math.min(entry.getValue() - reserved, 1 + (remBurn - 1) / burnPer);
                if (count <= 0) continue;
                deficits.merge(key, count, Integer::sum);
                remBurn = (int) Math.max(0L, remBurn - (long) count * burnPer);
                if (remBurn == 0) return;
            }
        }
    }
}
