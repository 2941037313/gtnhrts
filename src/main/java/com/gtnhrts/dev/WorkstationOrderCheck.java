package com.gtnhrts.dev;

import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import gregtech.api.enums.ItemList;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEBasicMachine;
import gregtech.api.util.GTOreDictUnificator;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 隔离开发场景：复现并验收 #77 普通工作站（Circuit_Data）×4 整单。
 *
 * <p>组装机内已有熔融聚乙烯使二极管工序恰好还差 52 L，同时同一订单内另有工序（塑料基板链的聚乙烯板）
 * 同样消耗熔融聚乙烯。分别验证背包定量单元、仓储分开存放和共用大型罐这三种供料方式。
 * 核对整单产出 4 个工作站、无多开工、客户端与服务端光标清空且熔融聚乙烯总量严格守恒。
 */
final class WorkstationOrderCheck {
    private static final int WORKSTATIONS = 4;
    private static final int MISSING_PLASTIC = 52;
    private final int initialCells;
    private static final int INITIAL_EMPTY_CELLS = 20;
    private static final String PLASTIC = "molten.plastic";
    private static final String SOLDER = "molten.solderingalloy";
    private static final String ASSEMBLER = "gt.recipe.assembler";
    private static final String SOLIDIFIER = "gt.recipe.fluidsolidifier";
    private static final String CHEM_REACTOR = "gt.recipe.chemicalreactor";
    private static final String CIRCUIT_ASSEMBLER = "gt.recipe.circuitassembler";

    private record Receipt(int workstations, int diodes, int playerPlastic, int machinesPlastic, int chestPlastic,
                           boolean allIdle, boolean cursorClear) {}

    private final boolean fromChest, bulk;
    private volatile boolean sawFullSurplus, stoppedDuringBatch, restoredEarly, restoredEmpty;
    private boolean indexed;
    private BlockPos3 assemblerPos, solidifierPos, chemReactorPos, circuitAssemblerPos, chestPos;
    private ItemKey workstationKey, diodeKey, advCircuitKey, advBoardKey, plasticBoardKey, plasticPlateKey, ramKey;
    private RecipeStep workstationRecipe, diodeRecipe, advBoardRecipe, plasticBoardRecipe, plasticPlateRecipe;
    private int cellVolume, initialTankPlastic, plannedPlasticConsumed;
    private int readyAt, startedAt, finishedAt;
    private boolean machinesPlaced, indexRequested, suppliesSeeded;
    private boolean sawPlan, sawTwoPlasticStages, sawFinalWorkstationStage, sawSharedPlasticDemand;
    private boolean receiptRequested;
    private volatile String setup;
    private volatile Receipt measured;

    WorkstationOrderCheck(String scenario) {
        fromChest = "workstation_stock_e2e".equalsIgnoreCase(scenario);
        bulk = "workstation_bulk_e2e".equalsIgnoreCase(scenario);
        initialCells = bulk ? 1 : 23;
        WorkstationTestRecipes.prepare();
    }

    boolean tick(Minecraft mc, int tick, Consumer<Runnable> server, BiConsumer<Boolean, String> check) {
        if (readyAt == 0) {
            var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            assemblerPos = feet.offset(2, 0, 0);
            circuitAssemblerPos = feet.offset(0, 0, -2);
            chemReactorPos = feet.offset(0, 0, 2);
            solidifierPos = feet.offset(-4, 0, 0);
            chestPos = feet.offset(0, 0, 4);
            server.accept(this::placeMachines);
            readyAt = tick + 40;
            return false;
        }
        if (machinesPlaced && (bulk || tick % 20 == 0)) {
            server.accept(this::topUpEnergy);
        }
        if (tick < readyAt) return false;
        if (!"machines".equals(setup) && !"ready".equals(setup)) {
            check.accept(false, "Workstation E2E setup failed: " + setup);
            return true;
        }
        var index = InGameRecipeSource.get();
        if (!indexRequested) {
            indexRequested = true;
            index.clearCache();
            index.triggerAsyncWarmup();
            return false;
        }
        if (!index.isIndexed()) {
            if (tick < readyAt + 600) return false;
            check.accept(false, "Recipe index did not warm up in time");
            return true;
        }

        if (!suppliesSeeded) {
            if (!resolveRecipes(index, check)) return true;
            suppliesSeeded = true;
            setup = null;
            readyAt = tick + 15;
            server.accept(this::seedInventoryAndTank);
            return false;
        }
        if (!"ready".equals(setup)) {
            check.accept(false, "Workstation supply seeding failed: " + setup);
            return true;
        }

        var tasks = TaskManager.get();
        if (startedAt == 0) {
            var registry = StationRegistry.get();
            if (fromChest) {
                if (!indexed) {
                    registry.scanAroundPlayer();
                    indexed = tasks.startStorageIndex(false);
                    check.accept(indexed, "Index the supply chest before ordering");
                    readyAt = tick + 6;
                    return !indexed;
                }
                if (tasks.terminalBusy()) return false;
                int stored = registry.getStoredCountIn(chestPos, ItemKey.fluid(PLASTIC));
                boolean counted = stored == (initialCells - 1) * cellVolume;
                check.accept(counted, "Polyethylene in supply chest: " + stored + " L");
                if (!counted) return true;
            } else registry.scanAroundPlayer();
            int heldPlastic = heldFluid(mc.thePlayer, PLASTIC);
            int bagCells = fromChest ? 1 : initialCells;
            int expectedHeld = bagCells * cellVolume;
            boolean okInv = heldPlastic == expectedHeld && mc.thePlayer.inventory.getItemStack() == null
                    && initialTankPlastic == 524 && cellVolume == (bulk ? 32_000 : 144) && countItem(mc.thePlayer, diodeKey) == 0;
            check.accept(okInv, "Seeded workstation x4 inputs with " + bagCells + (bulk ? " large GT " : " fixed ")
                    + cellVolume + " L molten.plastic cells (" + heldPlastic + "/" + expectedHeld + " L), "
                    + INITIAL_EMPTY_CELLS + " empty cells, and " + initialTankPlastic
                    + " L pre-filled in assembler (shortfall " + MISSING_PLASTIC + " L)");
            if (!okInv) return true;

            var queue = ProductionQueue.get();
            var product = ItemList.Circuit_Data.get(1);
            Map<Integer, ItemKey> locks = new LinkedHashMap<>();
            for (int i = 0; i < workstationRecipe.inputs.size(); i++) {
                var input = workstationRecipe.inputs.get(i);
                if (input.count == 4 && input.accepts(diodeKey)) locks.put(i, diodeKey);
                if (input.count == 1 && input.accepts(advBoardKey)) locks.put(i, advBoardKey);
            }
            String choice = PinnedRecipeSpec.encodePatternChoice(workstationRecipe, locks, false);
            if (choice == null || locks.size() != 2) {
                check.accept(false, "Missing pins for through-hole diodes or plastic boards");
                return true;
            }
            int row = queue.addWithPinnedRecipe(workstationKey, product, WORKSTATIONS, choice);
            var entry = queue.getEntries().get(row);
            entry.setRoutePin(diodeKey, PinnedRecipeSpec.encodeIndexedChoice(diodeRecipe));
            entry.setRoutePin(advBoardKey, PinnedRecipeSpec.encodeIndexedChoice(advBoardRecipe));
            entry.setRoutePin(plasticBoardKey, PinnedRecipeSpec.encodeIndexedChoice(plasticBoardRecipe));
            entry.setRoutePin(plasticPlateKey, PinnedRecipeSpec.encodeIndexedChoice(plasticPlateRecipe));
            startedAt = tick;
            boolean started = tasks.startQueueEntry(row);
            check.accept(started, "Start full Circuit_Data x" + WORKSTATIONS + " order");
            return !started;
        }

        var job = tasks.getActiveJob();
        if (job != null) {
            inspectPlan(job.getPlan());
            for (var run : job.getRunningRunsSnapshot()) {
                if (diodeKey.equals(run.stage.recipe.primaryOutput)
                        && run.sharedFluidDemandMb.getOrDefault(PLASTIC, 0) > 0) {
                    sawSharedPlasticDemand = true;
                }
            }
        }
        if (finishedAt == 0) {
            if (tasks.terminalBusy() && tick < startedAt + 3600) return false;
            finishedAt = tick;
        }
        if (!receiptRequested && tick >= finishedAt + 8) {
            receiptRequested = true;
            server.accept(this::measure);
        }
        if (measured == null && tick < finishedAt + 120) return false;

        var result = measured;
        int clientWorkstations = countItem(mc.thePlayer, workstationKey);
        int clientDiodes = countItem(mc.thePlayer, diodeKey);
        int clientPlastic = heldFluid(mc.thePlayer, PLASTIC);
        boolean planOk = sawPlan && sawTwoPlasticStages && sawFinalWorkstationStage && sawSharedPlasticDemand
                && plannedPlasticConsumed == 1152;
        check.accept(planOk, "Full workstation x4 plan included >=2 molten.plastic stages and final Circuit_Data stage: "
                + "sawPlan=" + sawPlan + ", twoPlasticStages=" + sawTwoPlasticStages
                + ", finalWorkstation=" + sawFinalWorkstationStage + ", diodeSawSharedDemand=" + sawSharedPlasticDemand);
        boolean delivered = !tasks.terminalBusy() && ProductionQueue.get().isEmpty()
                && result != null && result.workstations == WORKSTATIONS && clientWorkstations == WORKSTATIONS
                && result.diodes == 0 && clientDiodes == 0
                && result.allIdle && result.cursorClear && mc.thePlayer.inventory.getItemStack() == null;
        if (bulk) {
            check.accept(sawFullSurplus, "Assembler short by 52 L had 31,948 L after the last batch started");
            check.accept(stoppedDuringBatch && !restoredEarly && restoredEmpty,
                    "Solidifier disabled during the last cast, restored after reclaim: stopped="
                            + stoppedDuringBatch + ", early=" + restoredEarly + ", restored=" + restoredEmpty);
        }
        check.accept(delivered, "Delivered exact " + WORKSTATIONS + " workstations with 0 spare diodes, idle machines and clear cursors: "
                + "clientWorkstations=" + clientWorkstations + ", clientDiodes=" + clientDiodes
                + ", server=" + result + ", notice=" + tasks.getLastNotice());
        if (result != null) {
            int expectedTotalPlastic = initialTankPlastic + initialCells * cellVolume - plannedPlasticConsumed;
            int actualTotalPlastic = result.playerPlastic + result.machinesPlastic + result.chestPlastic;
            boolean conserved = actualTotalPlastic == expectedTotalPlastic && clientPlastic == result.playerPlastic
                    && (bulk ? result.machinesPlastic == 0 && result.playerPlastic == 31_372
                        : fromChest ? result.machinesPlastic == 0 && result.playerPlastic % cellVolume == 92
                        : result.machinesPlastic == 92 && result.playerPlastic == 18 * 144);
            check.accept(conserved, "Molten polyethylene conserved: expected=" + expectedTotalPlastic
                    + " L (initTank=" + initialTankPlastic + " + cells=" + (initialCells * cellVolume)
                    + " - consumed=" + plannedPlasticConsumed + "), actual=" + actualTotalPlastic
                    + " L (bag=" + result.playerPlastic + " L, machines=" + result.machinesPlastic
                    + " L, chest=" + result.chestPlastic + " L, clientBag=" + clientPlastic + " L)");
        }
        return true;
    }

    private void inspectPlan(ProductionPlan plan) {
        if (plan == null || sawPlan) return;
        sawPlan = true;
        int plasticStages = 0;
        int totalPlastic = 0;
        for (var stage : plan.stages) {
            for (var e : stage.consumedInputs.entrySet()) {
                if (e.getKey() != null && e.getKey().isFluid() && PLASTIC.equalsIgnoreCase(e.getKey().getFluidName())
                        && e.getValue() != null && e.getValue() > 0) {
                    plasticStages++;
                    totalPlastic += e.getValue();
                }
            }
            if (CIRCUIT_ASSEMBLER.equals(stage.recipe.machineId)
                    && workstationKey.equals(stage.recipe.primaryOutput)
                    && stage.expectedOutputCount == WORKSTATIONS) {
                sawFinalWorkstationStage = true;
            }
        }
        sawTwoPlasticStages = plasticStages >= 2;
        plannedPlasticConsumed = totalPlastic;
    }

    private boolean resolveRecipes(InGameRecipeSource index, BiConsumer<Boolean, String> check) {
        workstationKey = ItemKeyAdapter.fromStack(ItemList.Circuit_Data.get(1));
        diodeKey = ItemKeyAdapter.fromStack(ItemList.Circuit_Parts_Diode.get(1));
        advCircuitKey = ItemKeyAdapter.fromStack(ItemList.Circuit_Advanced.get(1));
        advBoardKey = ItemKeyAdapter.fromStack(ItemList.Circuit_Board_Plastic_Advanced.get(1));
        plasticBoardKey = ItemKeyAdapter.fromStack(ItemList.Circuit_Board_Plastic.get(1));
        plasticPlateKey = ItemKeyAdapter.fromStack(GTOreDictUnificator.get(OrePrefixes.plate, Materials.Polyethylene, 1));
        ramKey = ItemKeyAdapter.fromStack(ItemList.Circuit_Chip_Ram.get(1));

        workstationRecipe = index.enabledProductionRecipes(workstationKey).stream()
                .filter(r -> !r.requiresCleanroom && CIRCUIT_ASSEMBLER.equals(r.machineId) && r.primaryOutputCount == 1
                        && hasInput(r, diodeKey, 4)
                        && hasInput(r, advCircuitKey, 2)
                        && hasInput(r, advBoardKey, 1)
                        && hasInput(r, ramKey, 8)
                        && hasFluidInput(r, SOLDER, 144))
                .findFirst().orElse(null);

        diodeRecipe = index.enabledProductionRecipes(diodeKey).stream()
                .filter(r -> !r.requiresCleanroom && ASSEMBLER.equals(r.machineId) && r.primaryOutputCount == 4
                        && hasFluidInput(r, PLASTIC, 144)).findFirst().orElse(null);
        plasticPlateRecipe = index.enabledProductionRecipes(plasticPlateKey).stream()
                .filter(r -> !r.requiresCleanroom && SOLIDIFIER.equals(r.machineId) && r.primaryOutputCount == 1
                        && hasFluidInput(r, PLASTIC, 144)).findFirst().orElse(null);
        advBoardRecipe = index.enabledProductionRecipes(advBoardKey).stream()
                .filter(r -> !r.requiresCleanroom && CHEM_REACTOR.equals(r.machineId)
                        && hasInput(r, plasticBoardKey, 1) && hasFluidInput(r, Materials.IronIIIChloride.getFluid(1).getFluid().getName(), 250))
                .findFirst().orElse(null);
        plasticBoardRecipe = index.enabledProductionRecipes(plasticBoardKey).stream()
                .filter(r -> !r.requiresCleanroom && CHEM_REACTOR.equals(r.machineId)
                        && hasInput(r, plasticPlateKey, 1) && hasFluidInput(r, Materials.SulfuricAcid.getFluid(1).getFluid().getName(), 500))
                .findFirst().orElse(null);
        boolean ok = workstationRecipe != null && diodeRecipe != null && plasticPlateRecipe != null
                && advBoardRecipe != null && plasticBoardRecipe != null;
        check.accept(ok, "Resolved Circuit_Data x4 recipes: workstation=" + (workstationRecipe != null)
                + ", diode=" + (diodeRecipe != null) + ", advBoard=" + (advBoardRecipe != null)
                + ", plasticBoard=" + (plasticBoardRecipe != null) + ", plasticPlate=" + (plasticPlateRecipe != null));
        return ok;
    }

    private void placeMachines() {
        var world = DimensionManager.getWorld(0);
        var player = (EntityPlayerMP) world.playerEntities.get(0);
        // 让普通二极管成为耗时最长的分支，先给组装机投料，板材工序仍保有未投的聚乙烯需求。
        var assembler = bulk ? ItemList.Machine_HV_Assembler : ItemList.Machine_MV_Assembler;
        if (!GtE2EScenario.placeGtMachine(world, player, assemblerPos, assembler.get(1))
                || !GtE2EScenario.placeGtMachine(world, player, circuitAssemblerPos, ItemList.Machine_EV_CircuitAssembler.get(1))
                || !GtE2EScenario.placeGtMachine(world, player, chemReactorPos, ItemList.Machine_IV_ChemicalReactor.get(1))
                || !GtE2EScenario.placeGtMachine(world, player, solidifierPos, ItemList.Machine_HV_FluidSolidifier.get(1))) {
            setup = "Could not place GT workstation machines";
            return;
        }
        machinesPlaced = true;
        setup = "machines";
    }

    private void seedInventoryAndTank() {
        var world = DimensionManager.getWorld(0);
        var player = (EntityPlayerMP) world.playerEntities.get(0);
        initialTankPlastic = WORKSTATIONS * 144 - MISSING_PLASTIC;
        var asmTile = (IGregTechTileEntity) world.getTileEntity(assemblerPos.x, assemblerPos.y, assemblerPos.z);
        var asmMachine = (MTEBasicMachine) asmTile.getMetaTileEntity();
        asmMachine.setFillableStack(FluidRegistry.getFluidStack(PLASTIC, initialTankPlastic));
        world.markBlockForUpdate(assemblerPos.x, assemblerPos.y, assemblerPos.z);

        ItemStack filledPlasticCell;
        if (bulk) {
            filledPlasticCell = ItemList.Large_Fluid_Cell_Aluminium.get(1);
            if (filledPlasticCell == null || !(filledPlasticCell.getItem() instanceof net.minecraftforge.fluids.IFluidContainerItem carrier)
                    || carrier.fill(filledPlasticCell, FluidRegistry.getFluidStack(PLASTIC, 32_000), true) != 32_000) {
                setup = "Cannot fill the 32,000 L aluminium cell";
                return;
            }
        } else {
            filledPlasticCell = FluidContainerRegistry.fillFluidContainer(
                    FluidRegistry.getFluidStack(PLASTIC, 1000), ItemList.Cell_Empty.get(1));
        }
        var plasticContents = ItemKeyAdapter.getContainedFluid(filledPlasticCell);
        if (filledPlasticCell == null || plasticContents == null || plasticContents.amount <= MISSING_PLASTIC) {
            setup = "No molten.plastic cell";
            return;
        }
        cellVolume = plasticContents.amount;
        filledPlasticCell.stackSize = fromChest ? 1 : initialCells;
        if (fromChest) {
            var chest = GtE2EScenario.resetTestChest(world, chestPos);
            var spare = filledPlasticCell.copy();
            spare.stackSize = initialCells - 1;
            chest.setInventorySlotContents(7, spare);
            chest.setInventorySlotContents(18, ItemList.Large_Fluid_Cell_Steel.get(1));
            chest.markDirty();
        }

        // 只给叶节点原料。不给贴片二极管或可分装容器，避免旁路补液判断。
        Map<ItemKey, Integer> solids = new LinkedHashMap<>();
        Map<String, Integer> fluids = new LinkedHashMap<>();
        for (var recipe : List.of(workstationRecipe, diodeRecipe, advBoardRecipe, plasticBoardRecipe, plasticPlateRecipe)) {
            for (var spec : recipe.inputs) {
                if (spec.isProgrammedCircuit || spec.alternatives.isEmpty() || spec.count <= 0) continue;
                if (recipe == workstationRecipe && (spec.accepts(diodeKey) || spec.accepts(advBoardKey))
                        || recipe == advBoardRecipe && spec.accepts(plasticBoardKey)
                        || recipe == plasticBoardRecipe && spec.accepts(plasticPlateKey)) continue;
                ItemKey first = spec.alternatives.get(0);
                if (first.isFluid()) {
                    if (!PLASTIC.equalsIgnoreCase(first.getFluidName())) {
                        fluids.merge(first.getFluidName(), spec.count * WORKSTATIONS, Integer::sum);
                    }
                } else if (spec.nonConsumed) {
                    solids.putIfAbsent(first, 1);
                } else {
                    solids.merge(first, spec.count * WORKSTATIONS, Integer::sum);
                }
            }
        }
        Arrays.fill(player.inventory.mainInventory, null);
        List<ItemStack> stacks = new ArrayList<>();
        // 大罐场景只给一只铝单元，必须先从组装机回收 31,948 L 才能做后续板材。
        stacks.add(filledPlasticCell);
        stacks.add(ItemList.Cell_Empty.get(INITIAL_EMPTY_CELLS));
        for (var e : fluids.entrySet()) {
            ItemStack tank = fixedCells(e.getKey(), e.getValue());
            if (tank == null) {
                setup = "Cannot create fluid carrier for " + e.getKey() + " " + e.getValue() + " L";
                return;
            }
            stacks.add(tank);
        }
        for (var e : solids.entrySet()) {
            ItemStack proto = ItemKeyAdapter.toStack(e.getKey());
            if (proto == null) {
                setup = "Cannot materialize solid input " + e.getKey();
                return;
            }
            int remaining = e.getValue();
            int maxStack = Math.max(1, proto.getMaxStackSize());
            while (remaining > 0) {
                ItemStack part = proto.copy();
                part.stackSize = Math.min(remaining, maxStack);
                stacks.add(part);
                remaining -= part.stackSize;
            }
        }
        if (stacks.size() > 30) {
            setup = "Too many seed stacks (" + stacks.size() + ") for player inventory";
            return;
        }
        for (int i = 0; i < stacks.size(); i++) {
            player.inventory.setInventorySlotContents(i, stacks.get(i));
        }
        player.inventory.markDirty();
        player.inventoryContainer.detectAndSendChanges();
        setup = "ready";
    }

    private static ItemStack fixedCells(String name, int amount) {
        ItemStack fixed = FluidContainerRegistry.fillFluidContainer(
                FluidRegistry.getFluidStack(name, amount), ItemList.Cell_Empty.get(1));
        if (fixed == null || ItemKeyAdapter.isPartialFluidContainer(fixed)) return null;
        FluidStack held = ItemKeyAdapter.getContainedFluid(fixed);
        if (held == null || held.amount <= 0 || amount % held.amount != 0) return null;
        fixed.stackSize = amount / held.amount;
        return fixed.stackSize <= fixed.getMaxStackSize() ? fixed : null;
    }

    private void topUpEnergy() {
        var world = DimensionManager.getWorld(0);
        for (BlockPos3 pos : Arrays.asList(assemblerPos, circuitAssemblerPos, chemReactorPos, solidifierPos)) {
            if (pos != null && world.getTileEntity(pos.x, pos.y, pos.z) instanceof IGregTechTileEntity tile) {
                tile.increaseStoredEnergyUnits(tile.getEUCapacity(), true);
                if (bulk && (pos.equals(assemblerPos) || pos.equals(solidifierPos))) {
                    var remaining = ((MTEBasicMachine) tile.getMetaTileEntity()).getFillableStack();
                    int amount = remaining == null ? 0 : remaining.amount;
                    if (pos.equals(assemblerPos)) {
                        sawFullSurplus |= tile.isActive() && amount == 32_000 - MISSING_PLASTIC;
                    } else if (!tile.isAllowedToWork() && tile.isActive() && amount == 31_372) {
                        stoppedDuringBatch = true;
                    } else if (stoppedDuringBatch && tile.isAllowedToWork()) {
                        if (tile.isActive() || amount != 0) restoredEarly = true;
                        else restoredEmpty = true;
                    }
                }
            }
        }
    }

    private void measure() {
        var world = DimensionManager.getWorld(0);
        var player = (EntityPlayerMP) world.playerEntities.get(0);
        int machinesPlastic = 0;
        boolean allIdle = true;
        for (BlockPos3 pos : Arrays.asList(assemblerPos, circuitAssemblerPos, chemReactorPos, solidifierPos)) {
            if (!(world.getTileEntity(pos.x, pos.y, pos.z) instanceof IGregTechTileEntity tile)) continue;
            if (tile.isActive()) allIdle = false;
            var mte = (MTEBasicMachine) tile.getMetaTileEntity();
            FluidStack in = mte.getFillableStack();
            if (in != null && in.getFluid() == FluidRegistry.getFluid(PLASTIC)) machinesPlastic += in.amount;
        }
        int chestPlastic = 0;
        if (fromChest && world.getTileEntity(chestPos.x, chestPos.y, chestPos.z) instanceof net.minecraft.inventory.IInventory chest) {
            for (int i = 0; i < chest.getSizeInventory(); i++) {
                var stack = chest.getStackInSlot(i);
                FluidStack held = stack == null ? null : ItemKeyAdapter.getContainedFluid(stack);
                if (held != null && held.getFluid() == FluidRegistry.getFluid(PLASTIC)) chestPlastic += held.amount * stack.stackSize;
            }
        }
        measured = new Receipt(
                countItem(player, workstationKey),
                countItem(player, diodeKey),
                heldFluid(player, PLASTIC),
                machinesPlastic, chestPlastic,
                allIdle,
                player.inventory.getItemStack() == null);
    }

    private static int countItem(EntityPlayer player, ItemKey key) {
        if (player == null || key == null) return 0;
        int total = 0;
        for (ItemStack st : player.inventory.mainInventory) {
            if (st != null && ItemKeyAdapter.stackMatches(st, key)) total += st.stackSize;
        }
        return total;
    }

    private static int heldFluid(EntityPlayer player, String fluidName) {
        int amount = 0;
        var target = FluidRegistry.getFluid(fluidName);
        if (player == null || target == null) return 0;
        for (ItemStack st : player.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) continue;
            var held = ItemKeyAdapter.getContainedFluid(st);
            if (held != null && held.getFluid() == target) amount += held.amount * st.stackSize;
        }
        return amount;
    }

    private static boolean hasInput(RecipeStep recipe, ItemKey key, int count) {
        return recipe.inputs.stream().anyMatch(i -> !i.nonConsumed && i.count == count && i.accepts(key));
    }

    private static boolean hasFluidInput(RecipeStep recipe, String fluidName, int amount) {
        return recipe.inputs.stream().anyMatch(i -> !i.nonConsumed && i.count == amount
                && i.alternatives.stream().anyMatch(k -> k.isFluid() && fluidName.equalsIgnoreCase(k.getFluidName())));
    }
}
