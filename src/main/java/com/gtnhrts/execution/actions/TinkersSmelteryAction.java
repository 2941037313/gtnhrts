package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.execution.gui.GuiClickDriver;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.RecipeStep;
import com.gtnhrts.tinkers.TinkersRecipeBridge;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Legit Survival execution step for Tinkers' Construct Smeltery, Alloying, Casting Table, and Casting Basin:
 * <ul>
 *   <li>{@link RecipeStep.Kind#TIC_SMELTERY_MELT}: Walks to Smeltery Controller, opens {@code SmelteryContainer},
 *       loads solid items (1 per empty slot, chunked in waves if larger than smeltery capacity), closes GUI, and waits
 *       until melted into the Smeltery tank.</li>
 *   <li>{@link RecipeStep.Kind#TIC_SMELTERY_ALLOY}: Verifies/monitors TConstruct's automatic in-tank alloying until
 *       the alloy liquid reaches the planned volume.</li>
 *   <li>{@link RecipeStep.Kind#TIC_CASTING_TABLE} &amp; {@link RecipeStep.Kind#TIC_CASTING_BASIN}:
 *       Selects the exact molten fluid to index 0 via native {@code SmelteryPacket}, equips &amp; right-clicks any required
 *       cast/template onto the Casting Table/Basin, right-clicks the Seared Faucet to pour, waits for cooling
 *       (handling both normal slot-1 outputs AND {@code IPattern} Metal Casts that TConstruct moves to slot 0!),
 *       extracts the finished product, and retrieves reusable Metal Casts when done.</li>
 * </ul>
 */
public final class TinkersSmelteryAction implements IExecutionStep {
    private enum Phase {
        // Melt phases
        MELT_OPEN,
        MELT_LOAD,
        MELT_WAIT,
        // Alloy phase
        ALLOY_WAIT,
        // Casting phases
        CAST_CHECK_FLUID,
        CAST_OPEN_SMELTERY_SELECT,
        CAST_WAIT_FLUID_REORDER,
        CAST_WALK_TO_TABLE,
        CAST_PREPARE_TABLE,
        CAST_POUR_FAUCET,
        CAST_WAIT_COOL,
        CAST_EXTRACT_OUTPUT,
        CAST_SETTLE_PICKUP,
        CAST_RETRIEVE_CAST,
        CAST_SETTLE_CAST_PICKUP
    }

    private final ProductionPlan.PlannedStage stage;
    private final WorldStation station;
    private final BlockPos3 smelteryPos;
    private final BlockPos3 castingPos;
    private final BlockPos3 faucetPos;

    private final GuiClickDriver clicker = new GuiClickDriver();
    private WalkAndOpenAction walkOpen;
    private BlockPos3 nextTargetHint;
    private String allowedAlloyOutput;

    private Phase phase;
    private int waitTicks = 0;
    private int clickCooldown = 0;
    private int retryCount = 0;
    private boolean walkGoalActive = false;
    private boolean walkTriedAdjacent = false;
    private BlockPos3 currentWalkTarget = null;
    private String failureReason = "";

    // Melt tracking (supports batching multiple different TIC_SMELTERY_MELT stages into one Smeltery visit!)
    public static final class MeltLoadSpec {
        public final ProductionPlan.PlannedStage stage;
        public final int alreadyLoaded;
        public final String allowedAlloyOutput;
        public int loadedThisVisit;

        public MeltLoadSpec(ProductionPlan.PlannedStage stage, int alreadyLoaded) {
            this(stage, alreadyLoaded, null);
        }

        public MeltLoadSpec(ProductionPlan.PlannedStage stage, int alreadyLoaded, String allowedAlloyOutput) {
            this.stage = stage;
            this.alreadyLoaded = alreadyLoaded;
            this.allowedAlloyOutput = allowedAlloyOutput;
        }
    }

    private final boolean loadWaveOnly;
    private final List<MeltLoadSpec> batchMeltSpecs;
    private int itemsLoadedTotal = 0;
    private int waveItems = 0;
    private int fluidBeforeWave = 0;
    private int totalLiquidBeforeWave = 0;
    private int lastObservedTotalLiquid = 0;
    private final java.util.Map<String, Integer> fluidsSnapshotBeforeLoad = new java.util.LinkedHashMap<>();
    private final List<Integer> waveSmelterySlots = new ArrayList<>();
    private int noFuelTicks = 0;

    // Casting tracking
    private final String castFluidName;
    private final int castFluidPerBatch;
    private final IngredientSpec castSpec;
    private final boolean consumeCast;
    private int batchesDone = 0;
    private boolean sawLiquidInTable = false;
    private int invOutputCountBeforeExtract = 0;
    private int invCastCountBeforeRetrieve = 0;

    public TinkersSmelteryAction(ProductionPlan.PlannedStage stage) {
        this(stage, false, null);
    }

    /**
     * Creates an async {@code LOAD_WAVE_ONLY} Smeltery loader that opens the Smeltery ONCE, loads items from
     * one or more {@link RecipeStep.Kind#TIC_SMELTERY_MELT} stages into separate empty Smeltery slots simultaneously,
     * closes the GUI, and returns {@link Status#DONE} immediately so all items melt in parallel while the player
     * continues crafting elsewhere!
     */
    public static TinkersSmelteryAction createParallelMeltLoader(ProductionPlan.PlannedStage primaryStage,
                                                                 List<MeltLoadSpec> specs) {
        return new TinkersSmelteryAction(primaryStage, true, specs);
    }

    public TinkersSmelteryAction withNextTargetHint(BlockPos3 hint) {
        this.nextTargetHint = hint;
        if (this.walkOpen != null && this.phase == Phase.MELT_OPEN) {
            this.walkOpen.setNextTargetHint(hint);
        }
        return this;
    }

    public BlockPos3 getNextTargetHint() {
        return nextTargetHint;
    }

    public TinkersSmelteryAction withAllowedAlloyOutput(String allowedAlloyOutput) {
        this.allowedAlloyOutput = allowedAlloyOutput;
        return this;
    }

    public String getAllowedAlloyOutput() {
        return allowedAlloyOutput;
    }

    private TinkersSmelteryAction(ProductionPlan.PlannedStage stage, boolean loadWaveOnly, List<MeltLoadSpec> batchMeltSpecs) {
        this.stage = stage;
        this.station = stage.station;
        this.loadWaveOnly = loadWaveOnly;
        this.batchMeltSpecs = batchMeltSpecs;

        RecipeStep.Kind kind = stage.recipe.kind;
        if (kind == RecipeStep.Kind.TIC_SMELTERY_MELT || kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
            this.smelteryPos = station.pos;
            this.castingPos = null;
            this.faucetPos = null;
            this.castFluidName = stage.recipe.primaryOutput.getSmelteryFluidName();
            this.castFluidPerBatch = stage.recipe.primaryOutputCount;
            this.castSpec = null;
            this.consumeCast = false;
            this.phase = (kind == RecipeStep.Kind.TIC_SMELTERY_MELT) ? Phase.MELT_OPEN : Phase.ALLOY_WAIT;
        } else {
            this.castingPos = station.pos;
            this.smelteryPos = station.getLinkedSmelteryPos();
            this.faucetPos = station.getLinkedFaucetPos() != null ? station.getLinkedFaucetPos() : castingPos.up();
            String flName = null;
            int flAmt = 0;
            IngredientSpec cSpec = null;
            for (IngredientSpec sp : stage.recipe.inputs) {
                if (sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
                if (sp.alternatives.get(0).isSmelteryFluid()) {
                    flName = sp.alternatives.get(0).getSmelteryFluidName();
                    flAmt = sp.count;
                } else {
                    cSpec = sp;
                }
            }
            this.castFluidName = flName;
            this.castFluidPerBatch = Math.max(1, flAmt);
            this.castSpec = cSpec;
            boolean iguanaBurn = false;
            try {
                if (cpw.mods.fml.common.Loader.isModLoaded("IguanaTweaksTConstruct")) {
                    net.minecraft.item.ItemStack outSt = ItemKeyAdapter.toStack(stage.recipe.primaryOutput);
                    net.minecraft.item.Item outItem = outSt != null ? outSt.getItem() : null;
                    Class<?> ipat = Class.forName("tconstruct.library.util.IPattern");
                    if (outItem != null && ipat.isInstance(outItem)) {
                        iguanaBurn = true;
                    }
                }
            } catch (Throwable ignored) {}
            this.consumeCast = (cSpec != null && !cSpec.nonConsumed) || iguanaBurn;
            this.phase = Phase.CAST_CHECK_FLUID;
        }
    }

    public BlockPos3 getCurrentHighlightPos() {
        if (phase == Phase.MELT_OPEN || phase == Phase.MELT_LOAD || phase == Phase.MELT_WAIT
                || phase == Phase.ALLOY_WAIT || phase == Phase.CAST_OPEN_SMELTERY_SELECT
                || phase == Phase.CAST_WAIT_FLUID_REORDER) {
            return smelteryPos != null ? smelteryPos : station.pos;
        }
        if (phase == Phase.CAST_POUR_FAUCET && faucetPos != null) {
            return faucetPos;
        }
        return castingPos != null ? castingPos : station.pos;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }
        if (clickCooldown > 0) {
            clickCooldown--;
            return Status.RUNNING;
        }

        switch (phase) {
            // ======================== MELT ========================
            case MELT_OPEN:
                return tickMeltOpen(mc);
            case MELT_LOAD:
                return tickMeltLoad(mc);
            case MELT_WAIT:
                return tickMeltWait(mc);

            // ======================== ALLOY ========================
            case ALLOY_WAIT:
                return tickAlloyWait(mc);

            // ======================== CASTING ========================
            case CAST_CHECK_FLUID:
                return tickCastCheckFluid(mc);
            case CAST_OPEN_SMELTERY_SELECT:
                return tickCastOpenSmelterySelect(mc);
            case CAST_WAIT_FLUID_REORDER:
                return tickCastWaitFluidReorder(mc);
            case CAST_WALK_TO_TABLE:
                return tickCastWalkToTable(mc);
            case CAST_PREPARE_TABLE:
                return tickCastPrepareTable(mc);
            case CAST_POUR_FAUCET:
                return tickCastPourFaucet(mc);
            case CAST_WAIT_COOL:
                return tickCastWaitCool(mc);
            case CAST_EXTRACT_OUTPUT:
                return tickCastExtractOutput(mc);
            case CAST_SETTLE_PICKUP:
                return tickCastSettlePickup(mc);
            case CAST_RETRIEVE_CAST:
                return tickCastRetrieveCast(mc);
            case CAST_SETTLE_CAST_PICKUP:
                return tickCastSettleCastPickup(mc);
        }
        return Status.RUNNING;
    }

    // ======================== Smeltery Melting ========================

    private String checkResidualReactiveAlloyConflict(java.util.Collection<String> existingTankFluids) {
        if (existingTankFluids == null || existingTankFluids.isEmpty()) return null;
        if (loadWaveOnly && batchMeltSpecs != null && !batchMeltSpecs.isEmpty()) {
            for (MeltLoadSpec spec : batchMeltSpecs) {
                if (spec == null || spec.stage == null) continue;
                int need = Math.max(0, spec.stage.batches - (spec.alreadyLoaded + spec.loadedThisVisit));
                if (need <= 0) continue;
                String fn = spec.stage.recipe.primaryOutput.getSmelteryFluidName();
                String badAlloy = TinkersRecipeBridge.findReactingAlloyInSmeltery(
                        existingTankFluids, fn, spec.allowedAlloyOutput);
                if (badAlloy != null) {
                    return "Smeltery @" + smelteryPos + " holds residual fluid " + existingTankFluids
                            + " that would react with " + fn + " into unwanted alloy " + badAlloy
                            + " (drain Smeltery tank first)";
                }
            }
            return null;
        }
        String badAlloy = TinkersRecipeBridge.findReactingAlloyInSmeltery(
                existingTankFluids, castFluidName, allowedAlloyOutput);
        if (badAlloy != null) {
            return "Smeltery @" + smelteryPos + " holds residual fluid " + existingTankFluids
                    + " that would react with " + castFluidName + " into unwanted alloy " + badAlloy
                    + " (drain Smeltery tank first)";
        }
        return null;
    }

    private Status tickMeltOpen(Minecraft mc) {
        if (smelteryPos == null) {
            failureReason = "Missing Smeltery controller position";
            return Status.FAILED;
        }
        if (walkOpen == null) {
            if (mc.theWorld.blockExists(smelteryPos.x, smelteryPos.y, smelteryPos.z)) {
                TileEntity preTe = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
                List<String> preFluids = new ArrayList<>();
                for (FluidStack fs : TinkersRecipeBridge.getSmelteryFluids(preTe)) {
                    if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                        preFluids.add(fs.getFluid().getName().toLowerCase(java.util.Locale.ROOT));
                    }
                }
                String preConflict = checkResidualReactiveAlloyConflict(preFluids);
                if (preConflict != null) {
                    failureReason = preConflict;
                    return Status.FAILED;
                }
            }
            walkOpen = new WalkAndOpenAction(smelteryPos,
                    com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.tic_smeltery", "Smeltery"),
                    nextTargetHint);
        }
        Status st = walkOpen.tick(mc);
        if (st == Status.FAILED) {
            failureReason = walkOpen.getFailureReason();
            return Status.FAILED;
        }
        if (st == Status.DONE) {
            walkOpen = null;
            TileEntity te = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
            fluidBeforeWave = TinkersRecipeBridge.getSmelteryFluidAmount(te, castFluidName);
            totalLiquidBeforeWave = TinkersRecipeBridge.getSmelteryTotalLiquid(te);
            lastObservedTotalLiquid = totalLiquidBeforeWave;
            fluidsSnapshotBeforeLoad.clear();
            for (FluidStack fs : TinkersRecipeBridge.getSmelteryFluids(te)) {
                if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                    fluidsSnapshotBeforeLoad.merge(fs.getFluid().getName().toLowerCase(java.util.Locale.ROOT), fs.amount, Integer::sum);
                }
            }
            String liveConflict = checkResidualReactiveAlloyConflict(fluidsSnapshotBeforeLoad.keySet());
            if (liveConflict != null) {
                com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                failureReason = liveConflict;
                return Status.FAILED;
            }
            waveItems = 0;
            batchLoadedAny = 0;
            waveSmelterySlots.clear();
            noFuelTicks = 0;
            waitTicks = 0;
            phase = Phase.MELT_LOAD;
        }
        return Status.RUNNING;
    }

    private int batchLoadedAny;

    public java.util.Map<String, Integer> getFluidsSnapshotBeforeLoad() {
        return fluidsSnapshotBeforeLoad;
    }

    public int getTotalLiquidBeforeWave() {
        return totalLiquidBeforeWave;
    }

    public List<MeltLoadSpec> getBatchMeltSpecs() {
        return batchMeltSpecs;
    }

    public boolean isLoadWaveOnly() {
        return loadWaveOnly;
    }

    public BlockPos3 getSmelteryPos() {
        return smelteryPos;
    }

    private Status tickMeltLoad(Minecraft mc) {
        Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
        if (open == null) {
            failureReason = "Smeltery GUI closed unexpectedly while loading";
            return Status.FAILED;
        }
        if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
            clicker.tick(mc);
            return Status.RUNNING;
        }

        // Find all empty visible smeltery slots (hidden scrolled slots have yDisplayPosition < 0)
        List<Slot> emptySmelterySlots = new ArrayList<>();
        for (Object obj : open.inventorySlots) {
            if (!(obj instanceof Slot)) continue;
            Slot s = (Slot) obj;
            if (ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
            if (!s.getHasStack() && s.xDisplayPosition >= 0 && s.yDisplayPosition >= 0) {
                emptySmelterySlots.add(s);
            }
        }
        if (emptySmelterySlots.isEmpty()) {
            // Fallback: check any non-player empty slot in case of custom GUI layout
            for (Object obj : open.inventorySlots) {
                if (!(obj instanceof Slot)) continue;
                Slot s = (Slot) obj;
                if (!ContainerSlotAdapter.isPlayerInventorySlot(s) && !s.getHasStack()) {
                    emptySmelterySlots.add(s);
                }
            }
        }

        // Parallel async multi-item batch loading mode: tick-paced (1 move per tick) so C0E clicks never flood server!
        if (loadWaveOnly && batchMeltSpecs != null && !batchMeltSpecs.isEmpty()) {
            if (!emptySmelterySlots.isEmpty()) {
                Slot dst = emptySmelterySlots.get(0);
                for (MeltLoadSpec spec : batchMeltSpecs) {
                    if (spec.stage.recipe.inputs.isEmpty()) continue;
                    int need = Math.max(0, spec.stage.batches - (spec.alreadyLoaded + spec.loadedThisVisit));
                    if (need <= 0) continue;
                    IngredientSpec inputSpec = spec.stage.recipe.inputs.get(0);
                    Slot src = findPlayerSlotMatching(open, inputSpec);
                    if (src == null) continue;
                    clicker.enqueueMoveExact(open, src, dst, 1);
                    spec.loadedThisVisit++;
                    batchLoadedAny++;
                    itemsLoadedTotal++;
                    return Status.RUNNING;
                }
            }
            for (MeltLoadSpec spec : batchMeltSpecs) {
                if (spec.loadedThisVisit > 0 && !spec.stage.recipe.inputs.isEmpty()) {
                    GtnhRtsMod.LOG.info("[SmelteryMelt] Parallel-loaded {}x {} into Smeltery@{} ({}/{})",
                            spec.loadedThisVisit, spec.stage.recipe.inputs.get(0).label, smelteryPos,
                            spec.alreadyLoaded + spec.loadedThisVisit, spec.stage.batches);
                }
            }
            com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
            if (batchLoadedAny <= 0 && emptySmelterySlots.isEmpty()) {
                // Smeltery currently full; ProductionJob will retry once existing items melt
                return Status.DONE;
            }
            if (batchLoadedAny <= 0) {
                failureReason = "Missing meltable item(s) in inventory for Smeltery @" + smelteryPos;
                return Status.FAILED;
            }
            return Status.DONE;
        }

        IngredientSpec inputSpec = stage.recipe.inputs.isEmpty() ? null : stage.recipe.inputs.get(0);
        if (inputSpec == null) {
            com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
            failureReason = "Malformed Smeltery melt recipe (no input)";
            return Status.FAILED;
        }

        int remainingToLoad = stage.batches - itemsLoadedTotal;
        if (remainingToLoad <= 0) {
            if (waveItems > 0) {
                GtnhRtsMod.LOG.info("[SmelteryMelt] Loaded {}x {} into Smeltery@{} (total {}/{})",
                        waveItems, inputSpec.label, smelteryPos, itemsLoadedTotal, stage.batches);
                com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                waitTicks = 0;
                noFuelTicks = 0;
                phase = Phase.MELT_WAIT;
                return Status.RUNNING;
            }
            com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
            return Status.DONE;
        }

        if (emptySmelterySlots.isEmpty()) {
            // If smeltery is completely full AND has no fuel / isn't heating, fail immediately instead of looping forever!
            if (waveItems <= 0) {
                TileEntity smTe = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
                if (smTe != null && !TinkersRecipeBridge.isSmelteryActive(smTe)
                        && TinkersRecipeBridge.getSmelteryFuelAmount(smTe) <= 0) {
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    failureReason = "Smeltery @" + smelteryPos + " is full and not heating (fuel=0 mB; refill Lava in Seared Tank)";
                    return Status.FAILED;
                }
            }
            // Smeltery is currently full of melting items — close GUI cleanly and wait for slots to free up
            if (waveItems > 0) {
                GtnhRtsMod.LOG.info("[SmelteryMelt] Loaded {}x {} into Smeltery@{} (total {}/{})",
                        waveItems, inputSpec.label, smelteryPos, itemsLoadedTotal, stage.batches);
            }
            com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
            waitTicks = 0;
            noFuelTicks = 0;
            phase = Phase.MELT_WAIT;
            return Status.RUNNING;
        }

        Slot dst = emptySmelterySlots.get(0);
        Slot src = findPlayerSlotMatching(open, inputSpec);
        if (src == null) {
            if (waveItems > 0) {
                GtnhRtsMod.LOG.info("[SmelteryMelt] Loaded {}x {} into Smeltery@{} (total {}/{})",
                        waveItems, inputSpec.label, smelteryPos, itemsLoadedTotal, stage.batches);
                com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                waitTicks = 0;
                noFuelTicks = 0;
                phase = Phase.MELT_WAIT;
                return Status.RUNNING;
            }
            com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
            failureReason = "Missing meltable item in inventory: " + inputSpec.label;
            return Status.FAILED;
        }
        // Tick-paced single-item load (GuiClickDriver executes clicks across ticks, cursor stays clean before closeScreen)
        clicker.enqueueMoveExact(open, src, dst, 1);
        waveItems++;
        itemsLoadedTotal++;
        waveSmelterySlots.add(dst.getSlotIndex());
        return Status.RUNNING;
    }

    private Status tickMeltWait(Minecraft mc) {
        waitTicks++;
        TileEntity te = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
        if (te == null || !TinkersRecipeBridge.isValidSmeltery(te)) {
            failureReason = "Smeltery at " + smelteryPos + " is no longer valid";
            return Status.FAILED;
        }

        if (waveItems <= 0) {
            // Was waiting for pre-existing smeltery slots to free up
            if (waitTicks >= 40) {
                phase = Phase.MELT_OPEN;
            }
            return Status.RUNNING;
        }

        int curFluid = TinkersRecipeBridge.getSmelteryFluidAmount(te, castFluidName);
        int curTotal = TinkersRecipeBridge.getSmelteryTotalLiquid(te);
        int waveExpectedMb = waveItems * stage.recipe.primaryOutputCount;

        boolean fluidReached = curFluid >= fluidBeforeWave + waveExpectedMb;
        boolean hasUnmelted = TinkersRecipeBridge.hasSmelteryUnmeltedItems(te);
        boolean liquidChanged = (curFluid != fluidBeforeWave) || (curTotal != totalLiquidBeforeWave);

        // Done when target fluid rose by expected mB, OR all loaded items finished melting (handles instant alloying like Al+Cu->AlBrass!)
        if (waitTicks >= 15 && (fluidReached || (!hasUnmelted && liquidChanged))) {
            GtnhRtsMod.LOG.info("[SmelteryMelt] Wave melted ({}x -> {} mB {}, totalLiquid={} mB) [{}/{}]",
                    waveItems, curFluid, castFluidName, curTotal, itemsLoadedTotal, stage.batches);
            if (itemsLoadedTotal >= stage.batches) {
                return Status.DONE;
            }
            phase = Phase.MELT_OPEN;
            return Status.RUNNING;
        }

        // Bug #87: Track per-tick liquid growth plus live fuelAmount so mid-wave lava exhaustion fails fast & cleanly!
        if (curTotal > lastObservedTotalLiquid) {
            lastObservedTotalLiquid = curTotal;
            noFuelTicks = 0;
        } else if (hasUnmelted && (!TinkersRecipeBridge.isSmelteryActive(te)
                || TinkersRecipeBridge.getSmelteryFuelAmount(te) <= 0)) {
            noFuelTicks++;
            if (noFuelTicks > 200) {
                int fuel = TinkersRecipeBridge.getSmelteryFuelAmount(te);
                failureReason = "Smeltery @" + smelteryPos + " is not heating (fuel=" + fuel
                        + " mB; refill Lava in Seared Tank)";
                return Status.FAILED;
            }
        } else {
            noFuelTicks = 0;
        }

        if (waitTicks > 6000) {
            failureReason = "Timed out melting " + stage.recipe.primaryOutput.displayName + " in Smeltery @" + smelteryPos;
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    // ======================== Smeltery Alloying ========================

    private Status tickAlloyWait(Minecraft mc) {
        waitTicks++;
        TileEntity te = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
        if (te == null || !TinkersRecipeBridge.isValidSmeltery(te)) {
            failureReason = "Smeltery at " + smelteryPos + " is not valid";
            return Status.FAILED;
        }
        int curMb = TinkersRecipeBridge.getSmelteryFluidAmount(te, castFluidName);
        if (curMb >= stage.expectedOutputCount) {
            GtnhRtsMod.LOG.info("[SmelteryAlloy] Alloy ready in Smeltery@{}: {} mB {} (needed {} mB)",
                    smelteryPos, curMb, castFluidName, stage.expectedOutputCount);
            return Status.DONE;
        }
        if (waitTicks > 200) {
            failureReason = "Smeltery alloy timed out: have " + curMb + " mB " + castFluidName
                    + ", needed " + stage.expectedOutputCount + " mB";
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    // ======================== Casting Table / Basin ========================

    private Status tickCastCheckFluid(Minecraft mc) {
        if (smelteryPos == null || castingPos == null || faucetPos == null || castFluidName == null) {
            failureReason = "Invalid casting station linkage @" + station.pos;
            return Status.FAILED;
        }
        TileEntity smelteryTe = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
        if (smelteryTe == null || !TinkersRecipeBridge.isValidSmeltery(smelteryTe)) {
            failureReason = "Linked Smeltery @" + smelteryPos + " is not valid";
            return Status.FAILED;
        }

        int availMb = TinkersRecipeBridge.getSmelteryFluidAmount(smelteryTe, castFluidName);
        if (availMb < castFluidPerBatch) {
            waitTicks++;
            if (waitTicks > 60) {
                failureReason = "Smeltery @" + smelteryPos + " lacks " + castFluidPerBatch + " mB of "
                        + castFluidName + " (has " + availMb + " mB)";
                return Status.FAILED;
            }
            return Status.RUNNING;
        }

        String bottomFluid = TinkersRecipeBridge.getSmelteryBottomFluidName(smelteryTe);
        waitTicks = 0;
        if (castFluidName.equalsIgnoreCase(bottomFluid)) {
            resetWalk();
            phase = Phase.CAST_WALK_TO_TABLE;
        } else {
            walkOpen = new WalkAndOpenAction(smelteryPos,
                    com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.tic_smeltery", "Smeltery"),
                    castingPos);
            phase = Phase.CAST_OPEN_SMELTERY_SELECT;
        }
        return Status.RUNNING;
    }

    private Status tickCastOpenSmelterySelect(Minecraft mc) {
        if (walkOpen == null) {
            walkOpen = new WalkAndOpenAction(smelteryPos,
                    com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.tic_smeltery", "Smeltery"),
                    castingPos);
        }
        Status st = walkOpen.tick(mc);
        if (st == Status.FAILED) {
            failureReason = walkOpen.getFailureReason();
            return Status.FAILED;
        }
        if (st == Status.DONE) {
            walkOpen = null;
            Fluid f = FluidRegistry.getFluid(castFluidName);
            if (f == null) {
                com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                failureReason = "Unknown Forge fluid: " + castFluidName;
                return Status.FAILED;
            }
            int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
            TinkersRecipeBridge.sendSmelterySelectFluidPacket(
                    dimId, smelteryPos.x, smelteryPos.y, smelteryPos.z, f.getID());
            waitTicks = 0;
            phase = Phase.CAST_WAIT_FLUID_REORDER;
        }
        return Status.RUNNING;
    }

    private Status tickCastWaitFluidReorder(Minecraft mc) {
        waitTicks++;
        TileEntity smelteryTe = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
        String bottom = TinkersRecipeBridge.getSmelteryBottomFluidName(smelteryTe);
        if (castFluidName.equalsIgnoreCase(bottom)) {
            com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
            GtnhRtsMod.LOG.info("[SmelteryCast] Selected {} as bottom active fluid in Smeltery@{}",
                    castFluidName, smelteryPos);
            resetWalk();
            waitTicks = 0;
            phase = Phase.CAST_WALK_TO_TABLE;
            return Status.RUNNING;
        }
        if (waitTicks == 15) {
            // Resend once in case first packet raced container open
            Fluid f = FluidRegistry.getFluid(castFluidName);
            if (f != null) {
                int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
                TinkersRecipeBridge.sendSmelterySelectFluidPacket(
                        dimId, smelteryPos.x, smelteryPos.y, smelteryPos.z, f.getID());
            }
        }
        if (waitTicks > 50) {
            com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
            failureReason = "Failed to select " + castFluidName + " as bottom fluid in Smeltery @" + smelteryPos
                    + " (bottom is " + bottom + ")";
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    private Status tickCastWalkToTable(Minecraft mc) {
        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
        Status ws = walkUntilReachable(mc, castingPos, station.displayName);
        if (ws == Status.FAILED) return Status.FAILED;
        if (ws == Status.DONE) {
            waitTicks = 0;
            retryCount = 0;
            phase = Phase.CAST_PREPARE_TABLE;
        }
        return Status.RUNNING;
    }

    private Status tickCastPrepareTable(Minecraft mc) {
        TileEntity te = mc.theWorld.getTileEntity(castingPos.x, castingPos.y, castingPos.z);
        if (!(te instanceof IInventory)) {
            failureReason = "Casting block missing at " + castingPos;
            return Status.FAILED;
        }
        FluidStack curLiq = TinkersRecipeBridge.getCastingLiquid(te);
        if (curLiq != null && curLiq.amount > 0) {
            // Wait for any in-progress pour/cool to finish first
            waitTicks++;
            if (waitTicks > 400) {
                failureReason = "Casting block @" + castingPos + " stuck with fluid " + curLiq.getFluid().getName();
                return Status.FAILED;
            }
            return Status.RUNNING;
        }

        IInventory inv = (IInventory) te;
        ItemStack slot0 = inv.getStackInSlot(0);
        ItemStack slot1 = inv.getStackInSlot(1);

        // 1. Always clear any stale finished output in slot 1 first
        if (slot1 != null) {
            if (rightClickWorldBlock(mc, castingPos)) {
                clickCooldown = 5;
            }
            return Status.RUNNING;
        }

        // 2. No-cast recipe (e.g. Casting Basin Metal Block): slot 0 must be empty
        if (castSpec == null) {
            if (slot0 != null) {
                if (rightClickWorldBlock(mc, castingPos)) {
                    clickCooldown = 5;
                }
                return Status.RUNNING;
            }
            resetWalk();
            waitTicks = 0;
            retryCount = 0;
            phase = Phase.CAST_POUR_FAUCET;
            return Status.RUNNING;
        }

        // 3. Cast/template required: check if already on table
        if (slot0 != null && matchesSpec(slot0, castSpec)) {
            resetWalk();
            waitTicks = 0;
            retryCount = 0;
            phase = Phase.CAST_POUR_FAUCET;
            return Status.RUNNING;
        }

        // 4. Remove mismatched item from slot 0
        if (slot0 != null) {
            if (rightClickWorldBlock(mc, castingPos)) {
                clickCooldown = 5;
            }
            return Status.RUNNING;
        }

        // 5. Equip required cast/template into player's hotbar and right-click onto Casting Table/Basin
        if (!equipItemMatching(mc, castSpec)) {
            waitTicks++;
            if (waitTicks > 20) {
                failureReason = "Missing cast/template item in inventory: " + castSpec.label;
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
        if (rightClickWorldBlock(mc, castingPos)) {
            clickCooldown = 6;
            retryCount++;
            if (retryCount > 10) {
                failureReason = "Failed to place cast " + castSpec.label + " onto " + station.displayName + " @" + castingPos;
                return Status.FAILED;
            }
        }
        return Status.RUNNING;
    }

    private Status tickCastPourFaucet(Minecraft mc) {
        // Double-check bottom fluid right before pouring
        TileEntity smelteryTe = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
        String bottom = TinkersRecipeBridge.getSmelteryBottomFluidName(smelteryTe);
        if (!castFluidName.equalsIgnoreCase(bottom)) {
            phase = Phase.CAST_CHECK_FLUID;
            waitTicks = 0;
            return Status.RUNNING;
        }

        Status ws = walkUntilReachable(mc, faucetPos,
                com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.tic_faucet", "Seared Faucet"));
        if (ws == Status.FAILED) return Status.FAILED;
        if (ws != Status.DONE) return Status.RUNNING;

        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, faucetPos);
        if (hit == null) {
            resetWalk();
            return Status.RUNNING;
        }
        BaritoneEngine.get().input().rightClickBlockNow(mc, hit);
        GtnhRtsMod.LOG.info("[SmelteryCast] Activated faucet@{} to cast {} ({}/{})",
                faucetPos, stage.recipe.primaryOutput.displayName, batchesDone + 1, stage.batches);
        clickCooldown = 5;
        waitTicks = 0;
        retryCount = 0;
        sawLiquidInTable = false;
        phase = Phase.CAST_WAIT_COOL;
        return Status.RUNNING;
    }

    private Status tickCastWaitCool(Minecraft mc) {
        waitTicks++;
        TileEntity castingTe = mc.theWorld.getTileEntity(castingPos.x, castingPos.y, castingPos.z);
        if (!(castingTe instanceof IInventory)) {
            failureReason = "Casting block vanished at " + castingPos;
            return Status.FAILED;
        }
        IInventory inv = (IInventory) castingTe;
        ItemStack slot0 = inv.getStackInSlot(0);
        ItemStack slot1 = inv.getStackInSlot(1);
        FluidStack curLiq = TinkersRecipeBridge.getCastingLiquid(castingTe);
        TileEntity faucetTe = mc.theWorld.getTileEntity(faucetPos.x, faucetPos.y, faucetPos.z);
        boolean faucetPouring = TinkersRecipeBridge.isFaucetActive(faucetTe);
        if ((curLiq != null && curLiq.amount > 0) || faucetPouring) {
            sawLiquidInTable = true;
        }

        // CRITICAL TConstruct CastingBlockLogic.castLiquid() behavior (verified via bytecode):
        // - Normal casted outputs (metal tool parts, Ender Pearls, ingots, blocks) appear in slot 1.
        // - Newly cast IPattern Metal Casts (e.g., Pickaxe Head Cast, Pan Cast) are ALWAYS moved into slot 0!
        //   When consumeCast==false (GTNH 2.9.0 Brass Casts!), TConstruct ALSO swaps the old template (e.g. Stone Head)
        //   into slot 1, so slot 0 == new Metal Cast AND slot 1 == old Stone template!
        boolean outInSlot1 = slot1 != null && matchesExpectedOutput(slot1);
        boolean outInSlot0 = slot0 != null && matchesExpectedOutput(slot0)
                && (castSpec == null || !matchesSpec(slot0, castSpec));

        if ((curLiq == null || curLiq.amount <= 0) && (outInSlot1 || outInSlot0)) {
            invOutputCountBeforeExtract = countOutputInInventory(mc);
            resetWalk();
            waitTicks = 0;
            retryCount = 0;
            phase = Phase.CAST_EXTRACT_OUTPUT;
            return Status.RUNNING;
        }

        // Only retry clicking the faucet if liquid NEVER entered the table (don't retry after Smeltery already drained!)
        if (!sawLiquidInTable && waitTicks > 25 && (curLiq == null || curLiq.amount <= 0)
                && !faucetPouring && !outInSlot1 && !outInSlot0) {
            retryCount++;
            if (retryCount > 4) {
                failureReason = "Faucet @" + faucetPos + " failed to pour " + castFluidName
                        + " onto " + station.displayName + " @" + castingPos;
                return Status.FAILED;
            }
            waitTicks = 0;
            phase = Phase.CAST_CHECK_FLUID;
            return Status.RUNNING;
        }

        if (waitTicks > 800) {
            failureReason = "Timed out waiting for " + stage.recipe.primaryOutput.displayName + " to cool @" + castingPos
                    + " (slot0=" + slot0 + ", slot1=" + slot1 + ", liq=" + curLiq + ")";
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    private Status tickCastExtractOutput(Minecraft mc) {
        Status ws = walkUntilReachable(mc, castingPos, station.displayName);
        if (ws == Status.FAILED) return Status.FAILED;
        if (ws != Status.DONE) return Status.RUNNING;

        TileEntity castingTe = mc.theWorld.getTileEntity(castingPos.x, castingPos.y, castingPos.z);
        if (!(castingTe instanceof IInventory)) {
            failureReason = "Casting block vanished at " + castingPos;
            return Status.FAILED;
        }
        IInventory inv = (IInventory) castingTe;
        ItemStack slot0 = inv.getStackInSlot(0);
        ItemStack slot1 = inv.getStackInSlot(1);
        boolean outInSlot1 = slot1 != null && matchesExpectedOutput(slot1);
        boolean outInSlot0 = slot0 != null && matchesExpectedOutput(slot0)
                && (castSpec == null || !matchesSpec(slot0, castSpec));

        if (!outInSlot1 && !outInSlot0) {
            waitTicks = 0;
            phase = Phase.CAST_SETTLE_PICKUP;
            return Status.RUNNING;
        }

        // For IPattern casts when consumeCast==false: click 1 pops old template from slot 1, click 2 pops new Metal Cast from slot 0!
        if (rightClickWorldBlock(mc, castingPos)) {
            clickCooldown = 5;
            retryCount++;
            if (retryCount > 10) {
                failureReason = "Failed to extract casted output from " + station.displayName + " @" + castingPos;
                return Status.FAILED;
            }
        }
        return Status.RUNNING;
    }

    private Status tickCastSettlePickup(Minecraft mc) {
        waitTicks++;
        // Wait for AbilityHelper.spawnItemAtPlayer's EntityItem to enter player.inventory cleanly
        int nowCount = countOutputInInventory(mc);
        if (nowCount > invOutputCountBeforeExtract || waitTicks >= 12) {
            batchesDone++;
            GtnhRtsMod.LOG.info("[SmelteryCast] Casted batch {}/{} of {} at {}",
                    batchesDone, stage.batches, stage.recipe.primaryOutput.displayName, station.displayName);
            if (batchesDone < stage.batches) {
                waitTicks = 0;
                phase = Phase.CAST_CHECK_FLUID;
                return Status.RUNNING;
            }
            if (castSpec != null && !consumeCast) {
                invCastCountBeforeRetrieve = countSpecInInventory(mc, castSpec);
                waitTicks = 0;
                retryCount = 0;
                phase = Phase.CAST_RETRIEVE_CAST;
                return Status.RUNNING;
            }
            return Status.DONE;
        }
        return Status.RUNNING;
    }

    private Status tickCastRetrieveCast(Minecraft mc) {
        Status ws = walkUntilReachable(mc, castingPos, station.displayName);
        if (ws == Status.FAILED) return Status.FAILED;
        if (ws != Status.DONE) return Status.RUNNING;

        TileEntity castingTe = mc.theWorld.getTileEntity(castingPos.x, castingPos.y, castingPos.z);
        if (!(castingTe instanceof IInventory)) {
            return Status.DONE;
        }
        IInventory inv = (IInventory) castingTe;
        ItemStack slot0 = inv.getStackInSlot(0);
        if (slot0 == null || !matchesSpec(slot0, castSpec)) {
            waitTicks = 0;
            phase = Phase.CAST_SETTLE_CAST_PICKUP;
            return Status.RUNNING;
        }
        if (rightClickWorldBlock(mc, castingPos)) {
            clickCooldown = 5;
            retryCount++;
            if (retryCount > 8) {
                return Status.DONE; // Non-fatal if cast stays on table
            }
        }
        return Status.RUNNING;
    }

    private Status tickCastSettleCastPickup(Minecraft mc) {
        waitTicks++;
        if (countSpecInInventory(mc, castSpec) > invCastCountBeforeRetrieve || waitTicks >= 10) {
            return Status.DONE;
        }
        return Status.RUNNING;
    }

    // ======================== Navigation & Legit Inventory Helpers ========================

    private void resetWalk() {
        walkGoalActive = false;
        walkTriedAdjacent = false;
        currentWalkTarget = null;
        BaritoneEngine.get().cancel();
    }

    private Status walkUntilReachable(Minecraft mc, BlockPos3 target, String label) {
        if (InputOverrideHandler.findReachableBlockHit(mc, target) != null) {
            if (walkGoalActive) {
                BaritoneEngine.get().cancel();
                walkGoalActive = false;
            }
            return Status.DONE;
        }
        if (!walkGoalActive || !target.equals(currentWalkTarget)) {
            currentWalkTarget = target;
            walkGoalActive = true;
            walkTriedAdjacent = false;
            BaritoneEngine.get().setGoalAndPath(new Goals.GoalGetToBlock(target));
            return Status.RUNNING;
        }
        BaritoneEngine.State st = BaritoneEngine.get().getState();
        if (st == BaritoneEngine.State.ARRIVED) {
            if (InputOverrideHandler.findReachableBlockHit(mc, target) != null) {
                walkGoalActive = false;
                return Status.DONE;
            }
            if (!walkTriedAdjacent) {
                walkTriedAdjacent = true;
                BaritoneEngine.get().setGoalAndPath(new Goals.GoalAdjacentBlock(target));
                return Status.RUNNING;
            }
            failureReason = "Arrived near " + label + " @" + target + " but block face is obstructed";
            return Status.FAILED;
        }
        if (st == BaritoneEngine.State.FAILED) {
            failureReason = "Cannot path to " + label + " @" + target + ": "
                    + BaritoneEngine.get().getLastFailureReason();
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    private boolean rightClickWorldBlock(Minecraft mc, BlockPos3 target) {
        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, target);
        if (hit == null) {
            resetWalk();
            phase = Phase.CAST_WALK_TO_TABLE;
            return false;
        }
        return BaritoneEngine.get().input().rightClickBlockNow(mc, hit);
    }

    /**
     * Legitimately puts an item matching {@code spec} into the player's active hotbar slot,
     * using vanilla {@code MODE_HOTBAR_SWAP} windowClick on {@code inventoryContainer} if the item is in the backpack.
     */
    private boolean equipItemMatching(Minecraft mc, IngredientSpec spec) {
        ItemStack[] main = mc.thePlayer.inventory.mainInventory;
        // 1. Already in hotbar (0..8)?
        for (int i = 0; i < 9; i++) {
            if (main[i] != null && matchesSpec(main[i], spec)) {
                mc.thePlayer.inventory.currentItem = i;
                return true;
            }
        }
        // 2. In backpack (9..35)? Swap legitimately into an empty hotbar slot (or slot 8) via inventoryContainer!
        int targetHotbar = 8;
        for (int i = 0; i < 9; i++) {
            if (main[i] == null) {
                targetHotbar = i;
                break;
            }
        }
        for (int i = 9; i < 36; i++) {
            if (main[i] != null && matchesSpec(main[i], spec)) {
                com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, i, targetHotbar);
                return true;
            }
        }
        return false;
    }

    private boolean matchesExpectedOutput(ItemStack stack) {
        return stack != null && stack.getItem() != null
                && ItemKeyAdapter.stackMatches(stack, stage.recipe.primaryOutput);
    }

    private int countOutputInInventory(Minecraft mc) {
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && matchesExpectedOutput(st)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    private static int countSpecInInventory(Minecraft mc, IngredientSpec spec) {
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && matchesSpec(st, spec)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    private static Slot findPlayerSlotMatching(Container open, IngredientSpec spec) {
        for (Object obj : open.inventorySlots) {
            if (!(obj instanceof Slot)) continue;
            Slot s = (Slot) obj;
            if (!ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
            if (s.getHasStack() && matchesSpec(s.getStack(), spec)) {
                return s;
            }
        }
        return null;
    }

    private static boolean matchesSpec(ItemStack stack, IngredientSpec spec) {
        if (stack == null || spec == null) return false;
        for (ItemKey alt : spec.alternatives) {
            if (ItemKeyAdapter.stackMatches(stack, alt)) return true;
        }
        return false;
    }

    @Override
    public String getStatusText() {
        RecipeStep.Kind k = stage.recipe.kind;
        if (k == RecipeStep.Kind.TIC_SMELTERY_MELT) {
            return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.smeltery_melt",
                    "Smeltery Melt -> %s (%d/%d)", stage.recipe.primaryOutput.displayName, itemsLoadedTotal, stage.batches);
        }
        if (k == RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
            return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.smeltery_alloy",
                    "Smeltery Alloy -> %s", stage.recipe.primaryOutput.displayName);
        }
        return station.displayName + " -> " + stage.recipe.primaryOutput.displayName
                + " (" + batchesDone + "/" + stage.batches + ")";
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (walkOpen != null) {
            walkOpen.cancel(mc);
            walkOpen = null;
        }
        BaritoneEngine.get().cancel();
        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
