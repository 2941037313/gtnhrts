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
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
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
 * 匠魂（Tinkers' Construct）冶炼炉熔化、炉内合金、浇筑台与浇筑盆的合法生存执行步骤：
 * <ul>
 *   <li>{@link RecipeStep.Kind#TIC_SMELTERY_MELT}：走向冶炼炉控制器，打开 {@code SmelteryContainer}，
 *       装入固体金属原料（每个空槽放 1 个，超出冶炼炉总格数时自动分波次装填），关闭 GUI 并等待金属熔入炉缸。</li>
 *   <li>{@link RecipeStep.Kind#TIC_SMELTERY_ALLOY}：监控并核验匠魂炉缸内的自动合金混合过程，直至目标合金液体达到计划容量。</li>
 *   <li>{@link RecipeStep.Kind#TIC_CASTING_TABLE} 与 {@link RecipeStep.Kind#TIC_CASTING_BASIN}：
 *       通过原生 {@code SmelteryPacket} 将目标熔融金属切换至底部 0 号流体位，手持所需铸模/样件右键放上浇筑台/盆，
 *       右键焦黑浇注口（Seared Faucet）放液浇筑，等待冷却成型（同时兼容常规 1 号槽产物与匠魂移入 0 号槽的 {@code IPattern} 金属铸模！），
 *       取出成品并在全部批次结束后收回可复用的金属铸模。</li>
 * </ul>
 */
public final class TinkersSmelteryAction implements IExecutionStep {
    private enum Phase {
        // 冶炼炉熔化阶段
        MELT_OPEN,
        MELT_LOAD,
        MELT_WAIT,
        // 炉内合金阶段
        ALLOY_WAIT,
        // 浇筑台 / 浇筑盆冷却成型阶段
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

    // 熔化进度追踪（支持一次打开冶炼炉同时混装多道不同的 TIC_SMELTERY_MELT 工序！）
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

    // 浇筑进度追踪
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
     * 创建异步 {@code LOAD_WAVE_ONLY} 冶炼炉装料器：只需打开一次冶炼炉，即可将一道或多道
     * {@link RecipeStep.Kind#TIC_SMELTERY_MELT} 工序的原料同时装入各自的空闲炉格，
     * 随即关窗并立即返回 {@link Status#DONE}，让所有金属在炉内并行熔化、玩家转身继续去干别的活！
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

    // ======================== 冶炼炉金属熔化 ========================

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

        // 查找所有可见的空闲冶炼炉槽位（被滚动条隐藏的槽位 yDisplayPosition < 0）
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
            // 兜底回退：若遇到自定义 GUI 布局，检查所有非玩家区域的空槽位
            for (Object obj : open.inventorySlots) {
                if (!(obj instanceof Slot)) continue;
                Slot s = (Slot) obj;
                if (!ContainerSlotAdapter.isPlayerInventorySlot(s) && !s.getHasStack()) {
                    emptySmelterySlots.add(s);
                }
            }
        }

        // 并行异步多物品批量装炉模式：按 tick 节拍限流（每 tick 移动 1 格），严防 C0E 点击包刷爆服务端！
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
                // 冶炼炉当前已塞满；待现有物品熔化腾出格子后由 ProductionJob 自动重试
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
            // 若冶炼炉已彻底塞满且既无岩浆燃料又未在加热，立即报错退出，绝不陷入死循环干等！
            if (waveItems <= 0) {
                TileEntity smTe = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
                if (smTe != null && !TinkersRecipeBridge.isSmelteryActive(smTe)
                        && TinkersRecipeBridge.getSmelteryFuelAmount(smTe) <= 0) {
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    failureReason = "Smeltery @" + smelteryPos + " is full and not heating (fuel=0 mB; refill Lava in Seared Tank)";
                    return Status.FAILED;
                }
            }
            // 冶炼炉当前装满了正在熔化的物品——干净地关闭 GUI，在后台等待炉格空出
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
        // 按 tick 节拍逐件装炉（GuiClickDriver 跨 tick 执行点击，确保调用 closeScreen 前鼠标光标干净无残留）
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
            // 此前正等待冶炼炉内原有的旧物品熔化腾出槽位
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

        // 当目标流体增量达到预期 mB 数，或本波装入的所有物品均已熔化完毕时即告完成（完美兼容 铝+铜->铝黄铜 等瞬时合金反应！）
        if (waitTicks >= 15 && (fluidReached || (!hasUnmelted && liquidChanged))) {
            GtnhRtsMod.LOG.info("[SmelteryMelt] Wave melted ({}x -> {} mB {}, totalLiquid={} mB) [{}/{}]",
                    waveItems, curFluid, castFluidName, curTotal, itemsLoadedTotal, stage.batches);
            if (itemsLoadedTotal >= stage.batches) {
                return Status.DONE;
            }
            phase = Phase.MELT_OPEN;
            return Status.RUNNING;
        }

        // Bug #87：逐 tick 追踪液体增长与实时岩浆燃料量 fuelAmount，一旦波次中途燃料耗尽立即快速报错！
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

    // ======================== 冶炼炉合金混合 ========================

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

    // ======================== 浇筑台 / 浇筑盆浇筑 ========================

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
            // 补发一次选液包，以防首个包与容器打开事件发生竞态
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
            // 若台面上已有正在注入或冷却中的金属液，先等待其冷却完成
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

        // 1. 始终优先取走 1 号槽内残留的已成型旧产物
        if (slot1 != null) {
            if (rightClickWorldBlock(mc, castingPos)) {
                clickCooldown = 5;
            }
            return Status.RUNNING;
        }

        // 2. 无铸模配方（如浇筑盆浇筑金属块）：0 号槽必须保持为空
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

        // 3. 需要铸模/样件的配方：检查目标铸模是否已经放在浇筑台上
        if (slot0 != null && matchesSpec(slot0, castSpec)) {
            resetWalk();
            waitTicks = 0;
            retryCount = 0;
            phase = Phase.CAST_POUR_FAUCET;
            return Status.RUNNING;
        }

        // 4. 取下 0 号槽上不匹配的错误物品/旧铸模
        if (slot0 != null) {
            if (rightClickWorldBlock(mc, castingPos)) {
                clickCooldown = 5;
            }
            return Status.RUNNING;
        }

        // 5. 将所需铸模/样件换至玩家快捷栏，并右键放置到浇筑台/浇筑盆上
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
        // 右键打开浇注口放液前，再次核对冶炼炉最底层流体是否为目标金属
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

        // 匠魂 CastingBlockLogic.castLiquid() 的关键底层行为（已通过字节码核实）：
        // - 常规浇筑成品（金属工具部件、末影珍珠、金属锭、金属块）生成在 1 号槽。
        // - 新浇筑出的 IPattern 金属铸模（如镐头铸模、煎锅铸模）始终会被匠魂移入 0 号槽！
        //   且当 consumeCast==false（如 GTNH 2.9.0 制作黄铜铸模！）时，匠魂还会把旧样件（如石镐头）
        //   交换到 1 号槽，即最终 0 号槽 == 新金属铸模，1 号槽 == 旧石头样件！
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

        // 仅当金属液根本未流入浇筑台时才重试点击水龙头（一旦冶炼炉液体已被放出绝不重复点击！）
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

        // 对于 consumeCast==false 的 IPattern 铸模制作：第 1 下右键弹出 1 号槽的旧样件，第 2 下右键弹出 0 号槽的新金属铸模！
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
        // 等待 AbilityHelper.spawnItemAtPlayer 生成的掉落物实体干净地飞入 player.inventory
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
                return Status.DONE; // 即便铸模留在浇筑台上未能取回也视为非致命情况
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

    // ======================== 寻路导航与合法背包辅助方法 ========================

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
     * 合法地将匹配 {@code spec} 的物品放入玩家当前选中的快捷栏槽位；
     * 若物品位于主背包中，则在 {@code inventoryContainer} 上调用原版 {@code MODE_HOTBAR_SWAP} 完成交换。
     */
    private boolean equipItemMatching(Minecraft mc, IngredientSpec spec) {
        ItemStack[] main = mc.thePlayer.inventory.mainInventory;
        // 1. 已经在快捷栏（0..8）中了？
        for (int i = 0; i < 9; i++) {
            if (main[i] != null && matchesSpec(main[i], spec)) {
                mc.thePlayer.inventory.currentItem = i;
                return true;
            }
        }
        // 2. 在主背包（9..35）中？通过 inventoryContainer 合法交换至空闲快捷栏槽位（或 8 号槽）！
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
