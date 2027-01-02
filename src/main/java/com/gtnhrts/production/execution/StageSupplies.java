package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.ProductionJob.FluidContainerReservationPolicy;
import com.gtnhrts.production.execution.actions.CauldronWashAction;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.execution.actions.MultiblockProcessAction;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.FluidCarrierChoice;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;

final class StageSupplies {
    private final JobReservations reservations;

    /**
     * inventory 来自 JobReservations，已扣除用作实物的满容器液量。不要再从容器反推液量。
     * 同一件库存只能填一个需求。先满足具体变体和指定部件，再满足通配材料。
     */
    static Map<ItemKey, Integer> deficits(Map<ItemKey, Integer> inventory, Map<ItemKey, Integer> requirements,
                                           ProductionPlan.PlannedStage stage) {
        int uses = stage.recipe.isCraftingRecipe() || stage.recipe.isTreeFarm() ? stage.batches : 0;
        return deficits(inventory, requirements, stage.requiredTools, uses, stage);
    }

    private record Need(ItemKey key, int amount, boolean tool) {}

    static int rank(ItemKey key) {
        if (key.meta == ItemKey.WILDCARD_META) return 2;
        return key.meta == 0 && !key.registryId.contains("#") ? 1 : 0;
    }

    static Map<ItemKey, Integer> deficits(Map<ItemKey, Integer> inventory, Map<ItemKey, Integer> requirements,
                                           Collection<ItemKey> tools, int uses) {
        return deficits(inventory, requirements, tools, uses, null);
    }

    private static Map<ItemKey, Integer> deficits(Map<ItemKey, Integer> inventory, Map<ItemKey, Integer> requirements,
                                          Collection<ItemKey> tools, int uses, ProductionPlan.PlannedStage stage) {
        var needs = new ArrayList<Need>(requirements.size() + tools.size());
        for (ItemKey tool : tools) if (tool != null) needs.add(new Need(tool, 1, true));
        requirements.forEach((key, amount) -> {
            if (key != null && amount != null && amount > 0) needs.add(new Need(key, amount, false));
        });
        needs.sort(Comparator.comparingInt(need -> rank(need.key)));
        var missing = new LinkedHashMap<ItemKey, Integer>();
        // 只记录已分走的键，避免为每道工序复制所有 ME 库存。
        var spent = new LinkedHashMap<ItemKey, Integer>();
        for (Need need : needs) {
            int left = need.amount;
            boolean reusable = need.tool && stage != null && GtCraftTools.reusableSlot(stage.recipe, need.key);
            int requiredUses = reusable ? 1 : uses;
            for (var entry : inventory.entrySet()) {
                ItemKey actual = entry.getKey();
                if (actual == null || entry.getValue() == null || !actual.matches(need.key)) continue;
                if (need.tool && actual.remainingCraftUses >= 0 && actual.remainingCraftUses < requiredUses)
                    continue;
                int taken = spent.getOrDefault(actual, 0);
                int amount = Math.min(left, entry.getValue() - taken);
                if (amount <= 0) continue;
                spent.put(actual, taken + amount);
                left -= amount;
                if (left == 0) break;
            }
            // 恢复时背包可能换过工具。和工作台使用同一个配方槽，不能仅凭用途相同替代。
            if (left > 0 && reusable) {
                for (var actual : inventory.keySet()) {
                    if (actual == null || actual.remainingCraftUses == 0 || actual.matches(need.key)
                            || inventory.getOrDefault(actual, 0) <= spent.getOrDefault(actual, 0)
                            || requirements.containsKey(actual)) continue;
                    if (stage.recipe.inputs.stream().anyMatch(slot -> GtCraftTools.roleOf(slot) != null
                            && slot.accepts(need.key) && slot.accepts(actual))) {
                        spent.merge(actual, 1, Integer::sum);
                        left--;
                        break;
                    }
                }
            }
            if (left > 0) missing.merge(need.key, left, StageSupplies::add);
        }
        return missing;
    }

    /** 随身扳手可以兜底，但不能抵掉从仓库借一把的请求。已经借到或刚做出的工具优先复用。 */
    static boolean preferBorrowed(ProductionPlan.PlannedStage stage, ItemKey tool, int carried, int personal) {
        return carried > 0 && carried <= personal && !stage.consumedInputs.containsKey(tool)
                && GtCraftTools.reusableSlot(stage.recipe, tool);
    }

    /** 只收窄本次取料的候选副本。单仓耐久都不够时允许按原路线跨仓补齐。 */
    static void preferUsableTools(Map<BlockPos3, Map<ItemKey, Integer>> sources, Map<ItemKey, Integer> missing,
                                  ProductionPlan.PlannedStage stage) {
        if (stage == null || stage.requiredTools.isEmpty()
                || !(stage.recipe.isCraftingRecipe() || stage.recipe.isTreeFarm())) return;
        for (ItemKey tool : stage.requiredTools) {
            if (!missing.containsKey(tool) || stage.consumedInputs.containsKey(tool)) continue;
            if (GtCraftTools.reusableSlot(stage.recipe, tool)) {
                for (var items : sources.values()) items.keySet().removeIf(key ->
                        key.remainingCraftUses == 0 && key.matches(tool) && !stage.consumedInputs.containsKey(key));
                continue;
            }
            boolean knownFit = sources.values().stream().anyMatch(items -> items.entrySet().stream()
                    .anyMatch(entry -> entry.getValue() > 0 && entry.getKey().matches(tool)
                            && entry.getKey().remainingCraftUses >= stage.batches));
            if (!knownFit) continue;
            for (var items : sources.values()) {
                items.keySet().removeIf(key -> key.matches(tool) && key.remainingCraftUses >= 0
                        && key.remainingCraftUses < stage.batches && !stage.consumedInputs.containsKey(key));
            }
        }
    }

    static int add(int first, int second) {
        return (int) Math.min(Integer.MAX_VALUE, (long) first + second);
    }

    StageSupplies(JobReservations reservations) {
        this.reservations = reservations;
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
            if (run.autoFeed != null && k.equals(run.autoFeed.material)) {
                if (!run.refillDue()) continue;
                int slots = com.gtnhrts.world.StationRegistry.get().getKnownFreeSlots(run.autoFeed.feeder.pos());
                if (run.autoFeed.feeder.sourceSlot() >= 0) slots = 1;
                var stack = k.isFluid() ? null : ItemKeyAdapter.toStack(k);
                int capacity = stack == null || slots < 0 ? rem
                        : (int) Math.min(rem, (long) Math.max(1, slots) * Math.max(1, stack.getMaxStackSize()));
                out.put(k, capacity);
            } else if (k.isFluid() || k.isSmelteryFluid()) {
                out.put(k, rem);
            } else {
                int totalForStage = (run.stage != null && run.stage.consumedInputs != null)
                        ? run.stage.consumedInputs.getOrDefault(k, rem) : rem;
                int singleBatchMin = 1 + (Math.max(1, totalForStage) - 1) / batches;
                int capped = MultiblockProcessAction.MultiblockTopUpCollectPolicy
                        .computeMultiblockTopUpTargetCarryPerSolidKey(rem, inputBusCount, singleBatchMin);
                if (capped > 0) {
                    out.put(k, capped);
                }
            }
        }
        return out;
    }

    static Map<ItemKey, Integer> carriedTopUp(ActiveMachineRun run) {
        Map<ItemKey, Integer> pending = new LinkedHashMap<>();
        for (var req : topUpRequirements(run).entrySet()) {
            pending.put(req.getKey(), FluidContainers.waterCarryRequirement(run.stage, req.getKey(), req.getValue(), run));
        }
        return pending;
    }

    static Map<ItemKey, Integer> topUpGaps(ActiveMachineRun run, Map<ItemKey, Integer> inventory,
                                               Map<ItemKey, Integer> pending) {
        return deficits(inventory, pending, run.usesMachineIo() && !run.needsDirectInputs()
                ? Collections.emptyList() : run.catalystsToLoad, run.stage.recipe.isTreeFarm() ? 1 : 0);
    }

    // 空单元不投进反应釜。投齐原料后，取料和腾格仍要按尚未灌装的数量共用同一份需求。
    static Map<ItemKey, Integer> fillContainers(ActiveMachineRun run) {
        int left = run.stage.expectedOutputCount - run.collectedOutput;
        if (left <= 0 || !run.stage.recipe.drainsOutputTank()) return Map.of();
        var required = run.stage.recipe.inventoryOnlyContainer();
        var containers = new LinkedHashMap<ItemKey, Integer>();
        for (var key : run.stage.consumedInputs.keySet()) {
            if (key.isFluid() || key.isSmelteryFluid()) continue;
            if (required != null && !required.accepts(key)) continue;
            var probe = ItemKeyAdapter.toStack(key);
            if (probe != null && ItemKeyAdapter.isEmptyFluidContainer(probe))
                containers.put(key, Math.min(16, left));
        }
        return containers;
    }

    /** 先用手边还装得下的同液罐，实际仓口不可续装时由收料动作按缺口补取。 */
    static boolean canRefillCarriedTank(Minecraft mc, ActiveMachineRun run) {
        if (mc == null || mc.thePlayer == null || !run.isMultiblock()) return false;
        for (var stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (stack == null || !ItemKeyAdapter.isBulkFluidCarrier(stack)
                    || !FluidCarrierChoice.enabled(stack)) continue;
            var held = ItemKeyAdapter.getContainedFluid(stack);
            if (held != null && held.getFluid() != null && held.amount < ItemKeyAdapter.getContainerCapacity(stack)
                    && run.canCycleHatch(held.getFluid().getName())) return true;
        }
        return false;
    }

    Map<ItemKey, Integer> forCollection(Minecraft mc, ActiveMachineRun run, Map<ItemKey, Integer> inventory) {
        var pending = carriedTopUp(run);
        var deficits = topUpGaps(run, inventory, pending);
        // 余液按已经确认的实际多投量准备，恰好投了 18 L 的容器不需要再去找两只空单元。
        // 分仓补氧可重复使用同一只罐，回收时再按实际余量和容器补给。
        boolean needsResidualReclaimCell = run.hasFluidReturns() && !run.canTopUpSplitOxygen("oxygen")
                && !canRefillCarriedTank(mc, run);
        boolean stalledMultiblockWithOutputHatches = !run.usesMachineIo() && run.isMultiblock()
                && run.emptyCollectVisits >= 1
                && run.assignedStation != null
                && !run.assignedStation.outputHatches.isEmpty();
        fillContainers(run).forEach((key, count) -> {
            int missing = count - StorageCapacity.countMatching(inventory, key);
            if (missing > 0) deficits.merge(key, missing, Math::max);
        });
        if (run.stage.recipe.hasTankOutput() || needsResidualReclaimCell || stalledMultiblockWithOutputHatches) {
            int wantCells = run.stage.recipe.hasTankOutput()
                    ? FluidContainers.drainCellTarget(run.stage, run.collectedOutput, true) : 1;
            if (!needsResidualReclaimCell && !stalledMultiblockWithOutputHatches)
                wantCells -= FluidContainers.returningCells(mc, pending);
            boolean allowStandardCells = !needsResidualReclaimCell
                    && run.stage.recipe.hasTankOutput()
                    && (FluidContainers.isStageOutputFluidThousandMultiple(run.stage.recipe)
                    || ("railcraft:coke_oven".equals(run.stage.recipe.machineId) && run.stage.recipe.primaryOutput.isFluid()
                        && run.stage.expectedOutputCount - run.collectedOutput >= 1000));
            boolean allowBuckets = allowStandardCells
                    && !FluidContainers.stageConsumesFluid(run.stage)
                    && FluidContainers.canAnyBucketAcceptStageOutputFluids(run.stage.recipe);
            if (needsResidualReclaimCell || !FluidContainers.planLargeDrain(mc, run.stage, run.collectedOutput,
                    deficits, reservations)) {
                FluidContainers.addEmptyFluidContainerDeficits(mc, deficits, wantCells,
                        allowStandardCells && FluidContainers.acceptsStandardCell(run.stage.recipe), allowBuckets, reservations.reservedSolidItems());
            }
        }
        // 不以熄火推断缺燃料，正常烧完也会熄火。开窗确认后只给本炉尚未烧完的原料备燃料。
        if (run.assignedStation != null && run.assignedStation.type == StationType.VANILLA_FURNACE
                && run.unlitFurnaceInputs > 0) {
            int remItems = run.stage.expectedOutputCount - run.collectedOutput;
            int remBatches = remItems <= 0 ? 0 : 1 + (remItems - 1) / run.stage.recipe.primaryOutputCount;
            addVanillaFurnaceFuelDeficits(mc, deficits, run.assignedStation,
                    Math.min(remBatches, run.unlitFurnaceInputs), run.stage, run.remainingItemsToLoad, true);
        }
        ProductionRecorder.observe(r -> r.supplies(run.stage.stageIndex, deficits));
        return deficits;
    }

    void addStationSupplies(Minecraft mc, ProductionPlan.PlannedStage stage, Map<ItemKey, Integer> deficits) {
        // 只绑出料口时仍然直投机器，要带上它需要的燃料和维护工具。
        var proxy = stage.station == null ? null : ProductionLineStore.get().findSingleMachineProxy(stage.station.pos);
        if (proxy != null && stage.consumedInputs.keySet().stream().allMatch(proxy::routesInput)) return;
        // 派发需要维护检修的 GT 多方块机器时，严格优先提取可重复使用的
        // GT 维护工具箱 / IC2 工具箱；仅当仓储中没有工具箱时才回退提取胶带（Duct Tape）。
        if (stage.station != null && stage.station.type == StationType.GT_MULTIBLOCK && mc.theWorld != null) {
            addMaintenance(mc, stage.station, deficits, null);
            // 若多方块机器处于停机状态（红灯，例如更换仓室/线圈后），且玩家的软锤
            // 被收纳在工具箱内或已卸回仓储，则自动从仓储提取一把软锤（Soft Mallet）。
            if (GtMachineInspector.isMultiblockWorkDisabled(mc.theWorld, stage.station.pos)
                    && MultiblockProcessAction.findSoftMalletSlot(mc) < 0) {
                ItemKey softMallet = ItemKey.of("gregtech:gt.metatool.01", 14, "Soft Mallet");
                if (!StationRegistry.get().findStoragesContaining(softMallet).isEmpty()) {
                    deficits.putIfAbsent(softMallet, 1);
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
                ItemKey waterBucket = ItemKey.of("minecraft:water_bucket", 0, "Water Bucket");
                ItemKey clayWaterBucket = ItemKey.of("IguanaTweaksTConstruct:clayBucketWater", 0, "Clay Water Bucket");
                ItemKey emptyBucket = ItemKey.of("minecraft:bucket", 0, "Bucket");
                ItemKey emptyClayBucket = ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket");
                addFirstAvailable(deficits, waterBucket, clayWaterBucket, emptyBucket, emptyClayBucket);
            }
        }

        // 原版熔炉燃料补充（焦煤 / 煤炭 / 木炭 -> 原木 -> 木板，严格遵循 GTNH 燃烧热值换算）
        if (stage.station != null && stage.station.type == StationType.VANILLA_FURNACE) {
            addVanillaFurnaceFuelDeficits(mc, deficits, stage.station, stage.batches, stage, stage.consumedInputs, false);
        }
    }

    /** 电力高炉尚能工作时只顺路带工具，不让维修材料占用刚需取料名额。 */
    static void addMaintenance(Minecraft mc, WorldStation station, Map<ItemKey, Integer> items,
                               Map<ItemKey, Integer> optionalStock) {
        var hatch = station.getMaintenanceHatchPos();
        if (hatch == null || !GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, station.pos, hatch)
                || MultiblockProcessAction.findDuctTapeOrToolboxSlot(mc) >= 0) return;
        if (station.blast != null) {
            var errors = GtMachineInspector.controllerErrors(mc.theWorld, station.pos, System.nanoTime() - 5_000_000_000L);
            int mask = com.gtnhrts.world.ControllerStatus.MAINTENANCE_ERRORS;
            boolean optional = errors == null || (errors & mask) != mask;
            if (optional != (optionalStock != null)) return;
        } else if (optionalStock != null) return;
        ItemKey[] tools = {ItemKey.of("gregtech:gt.Item_Toolbox", ItemKey.WILDCARD_META, "GT Maintenance Toolbox"),
                ItemKey.of("IC2:itemToolbox", ItemKey.WILDCARD_META, "IC2 Toolbox"),
                ItemKey.of("gregtech:gt.metaitem.01", 32764, "Duct Tape")};
        if (optionalStock == null) addFirstAvailable(items, tools);
        else for (var tool : tools) {
            if (StorageCapacity.countMatching(optionalStock, tool) <= 0) continue;
            items.putIfAbsent(tool, 1);
            break;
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

    private void addVanillaFurnaceFuelDeficits(Minecraft mc, Map<ItemKey, Integer> deficits,
                                               WorldStation furnaceStation, int remainingSmelts,
                                               ProductionPlan.PlannedStage stage, Map<ItemKey, Integer> pendingInputs,
                                               boolean confirmedEmpty) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || furnaceStation == null || remainingSmelts <= 0) {
            return;
        }
        int demand = burnNeeded(mc, furnaceStation, remainingSmelts, stage, confirmedEmpty);
        if (demand > 0) reserveFuel(mc, deficits, new FurnaceDemand(demand), stage, pendingInputs, null);
    }

    private static int burnNeeded(Minecraft mc, WorldStation furnaceStation, int remainingSmelts,
                                  ProductionPlan.PlannedStage stage, boolean confirmedEmpty) {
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
        int observedBurn = activeBurnTicks, observedCount = loadedCount, observedPerItem = loadedBurnPerItem;
        ProductionRecorder.observe(r -> r.fuel(stage.stageIndex, remainingSmelts, observedBurn, observedCount, observedPerItem, deficitBurn));
        return deficitBurn;
    }

    /** An item can only burn in one furnace. Round up each oven independently and spend each stack once. */
    static final class FurnaceDemand {
        private final int[] ticks;
        private int cursor;

        FurnaceDemand(int... burnTicks) { ticks = burnTicks.clone(); }

        boolean supplied() {
            while (cursor < ticks.length && ticks[cursor] <= 0) cursor++;
            return cursor == ticks.length;
        }

        int use(int available, int burnPerItem) {
            if (available <= 0 || burnPerItem <= 0) return 0;
            int left = available;
            while (left > 0 && !supplied()) {
                int count = Math.min(left, 1 + (ticks[cursor] - 1) / burnPerItem);
                ticks[cursor] = (int) Math.max(0L, ticks[cursor] - (long) count * burnPerItem);
                left -= count;
            }
            return available - left;
        }
    }

    record FurnaceFuel(int fromBag, int missing) {
        // The chest trip accounts for carried stock later. The fuel already earmarked for
        // burning cannot also cover an ingredient, even when the chest holds spare stock.
        int shoppingTarget(int carried, int ingredient) {
            return add(Math.max(carried, add(ingredient, fromBag)), missing);
        }
    }

    /** Optional pickup at a chest we already have to open. Never block the first oven on its peers. */
    Map<ItemKey, FurnaceFuel> furnaceGroupFuel(Minecraft mc, java.util.List<ProductionPlan.PlannedStage> wave) {
        if (wave.size() < 2 || mc == null || mc.theWorld == null || mc.thePlayer == null) return Map.of();
        var primary = wave.get(0);
        int[] needs = new int[wave.size()];
        for (int i = 0; i < needs.length; i++) {
            var stage = wave.get(i);
            needs[i] = burnNeeded(mc, stage.station, stage.batches, stage, false);
        }
        var demand = new FurnaceDemand(needs);
        if (demand.supplied()) return Map.of();
        var missing = new LinkedHashMap<ItemKey, Integer>();
        var used = new LinkedHashMap<ItemKey, Integer>();
        reserveFuel(mc, missing, demand, primary, primary.consumedInputs, used);
        var result = new LinkedHashMap<ItemKey, FurnaceFuel>();
        missing.forEach((key, n) -> result.put(key, new FurnaceFuel(used.getOrDefault(key, 0), n)));
        used.forEach((key, n) -> result.putIfAbsent(key, new FurnaceFuel(n, 0)));
        return result;
    }

    private void reserveFuel(Minecraft mc, Map<ItemKey, Integer> deficits, FurnaceDemand demand,
                             ProductionPlan.PlannedStage stage, Map<ItemKey, Integer> pendingInputs,
                             Map<ItemKey, Integer> assignedFromBag) {
        // 和实际投炉使用相同的本地预留口径。箱内已有的原木可以承担后续造纸需求。
        Map<ItemKey, Integer> carryReserve = reservations.playerReservationsExcluding(stage.stageIndex);
        pendingInputs.forEach((key, count) -> carryReserve.merge(key, count, Integer::sum));
        Map<ItemKey, Integer> remainingCarried = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        // Match the real loader: use dedicated fuel before wood, even if the wood is in an earlier slot.
        var fuels = new ArrayList<ItemStack>();
        for (ItemStack stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (stack != null && stack.stackSize > 0 && MachineProcessAction.isSafeFurnaceFuelStack(stack)) fuels.add(stack);
        }
        fuels.sort(Comparator.comparing(stack -> !MachineProcessAction.isDedicatedFuel(stack)));
        for (ItemStack st : fuels) {
            ItemKey key = ItemKeyAdapter.fromStack(st);
            int heldBack = FluidContainerReservationPolicy.consumeMatchingReservation(carryReserve, key, st.stackSize);
            int usable = st.stackSize - heldBack;
            int used = demand.use(usable, TileEntityFurnace.getItemBurnTime(st));
            if (assignedFromBag != null && used > 0) assignedFromBag.merge(key, used, StageSupplies::add);
            remainingCarried.computeIfPresent(key, (k, n) -> Math.max(0, n - used));
            if (demand.supplied()) return;
        }
        ItemKey[] candidates = new ItemKey[]{
                ItemKey.of("Railcraft:fuel.coke", 0, "Coal Coke"),
                ItemKey.of("gregtech:gt.metaitem.01", 32539, "Coal Coke"),
                ItemKey.of("minecraft:coal", ItemKey.WILDCARD_META, "Coal"),
                ItemKey.of("minecraft:log", ItemKey.WILDCARD_META, "Wood"),
                ItemKey.of("minecraft:log2", ItemKey.WILDCARD_META, "Wood"),
                ItemKey.of("minecraft:planks", ItemKey.WILDCARD_META, "Planks")
        };
        Map<ItemKey, Integer> storageStock = FluidContainerReservationPolicy.collectAllOtherStoragesSolidStock(
                StationRegistry.get().getStorageContentsSnapshot(), null);
        Map<ItemKey, Integer> globalReserve = reservations.solidReservationsExcluding(stage.stageIndex);
        pendingInputs.forEach((key, count) -> globalReserve.merge(key, count, Integer::sum));
        Map<ItemKey, Integer> storageReserve = FluidContainerReservationPolicy.computeLocalSolidReservationsAfterElsewhereStock(
                globalReserve, remainingCarried);
        for (ItemKey candidate : candidates) {
            for (Map.Entry<ItemKey, Integer> entry : storageStock.entrySet()) {
                ItemKey key = entry.getKey();
                if (!key.matches(candidate)) continue;
                ItemStack sample = ItemKeyAdapter.toStack(key);
                if (!MachineProcessAction.isSafeFurnaceFuelStack(sample)) continue;
                int burnPer = TileEntityFurnace.getItemBurnTime(sample);
                int reserved = FluidContainerReservationPolicy.consumeMatchingReservation(storageReserve, key, entry.getValue());
                int count = demand.use(entry.getValue() - reserved, burnPer);
                if (count <= 0) continue;
                deficits.merge(key, count, StageSupplies::add);
                if (demand.supplied()) return;
            }
        }
    }
}
