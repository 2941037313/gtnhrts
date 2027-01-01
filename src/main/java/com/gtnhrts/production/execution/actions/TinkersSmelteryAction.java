package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.world.StorageAccessConfig;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.building.projection.GhostProjection;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.GtnhToolMatchLogic;
import com.gtnhrts.production.execution.GtnhToolMatcher;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.FluidCarrierChoice;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.RemoteMteGuiProbe;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.item.EntityItem;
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
        // [FIX-021] 浇筑台/浇筑盆半满死锁残液合法敲除并原地重放自愈阶段
        CAST_CLEAR_CLOGGED_MINE,
        CAST_CLEAR_CLOGGED_REPLACE,
        CAST_POUR_FAUCET,
        CAST_WAIT_COOL,
        CAST_EXTRACT_OUTPUT,
        CAST_SETTLE_PICKUP,
        CAST_RETRIEVE_CAST,
        CAST_SETTLE_CAST_PICKUP,
        // [FIX-032] 冶炼炉不兼容残液（如 48 mB molten.zinc）排液口 + 通用流体单元自动抽空阶段
        DRAIN_CHECK,
        DRAIN_OPEN_SELECT,
        DRAIN_WAIT_REORDER,
        DRAIN_WALK_AND_CLICK,
        DRAIN_VERIFY
    }

    private final ProductionPlan.PlannedStage stage;
    private final WorldStation station;
    private final BlockPos3 smelteryPos;
    /** [FIX-032]：执行不兼容残液定向抽空时关联的冶炼炉排液口（{@code Seared Drain}）坐标。 */
    private final BlockPos3 drainPos;
    private final BlockPos3 castingPos;
    private final BlockPos3 faucetPos;
    /** [FIX-032]：是否为纯残液排空模式（仅将冲突残液切至底层并用空通用流体单元抽空，不执行常规熔炼或浇铸）。 */
    private final boolean residualDrainOnly;

    private final GuiClickDriver clicker = new GuiClickDriver();
    private WalkAndOpenAction walkOpen;
    private BlockPos3 nextTargetHint;
    private String allowedAlloyOutput;
    private SmelteryIngotReceipts ingotReceipts;
    private int pendingMeltPlayerSlot = -1;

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
        /** [FIX-015]：受当前冶炼炉剩余液体总容量约束，本次访问最多允许装入炉格的固体件数上限。 */
        public final int maxItemsThisVisit;
        public int loadedThisVisit;

        public MeltLoadSpec(ProductionPlan.PlannedStage stage, int alreadyLoaded) {
            this(stage, alreadyLoaded, null, Integer.MAX_VALUE);
        }

        public MeltLoadSpec(ProductionPlan.PlannedStage stage, int alreadyLoaded, String allowedAlloyOutput) {
            this(stage, alreadyLoaded, allowedAlloyOutput, Integer.MAX_VALUE);
        }

        public MeltLoadSpec(ProductionPlan.PlannedStage stage,
                            int alreadyLoaded,
                            String allowedAlloyOutput,
                            int maxItemsThisVisit) {
            this.stage = stage;
            this.alreadyLoaded = alreadyLoaded;
            this.allowedAlloyOutput = allowedAlloyOutput;
            this.maxItemsThisVisit = Math.max(0, maxItemsThisVisit);
        }
    }

    private final boolean loadWaveOnly;
    private final List<MeltLoadSpec> batchMeltSpecs;
    /** [FIX-015]：是否为熔化中途为腾空小型冶炼炉容量而插入的流式分批浇铸切片。 */
    private final boolean streamingCastSlice;
    /** 本次动作需要完成的浇铸批次数（常规模式等于 {@code stage.batches}，流式切片模式等于当前可泄放批次数）。 */
    private final int targetCastBatches;
    /** 流式浇铸切片完成时是否取回台面上的非消耗金属铸模（仅最后一批切片结束后取回）。 */
    private final boolean retrieveCastOnSliceEnd;
    private int itemsLoadedTotal = 0;
    private int waveItems = 0;
    private int fluidBeforeWave = 0;
    private int totalLiquidBeforeWave = 0;
    private int lastObservedTotalLiquid = 0;
    private final java.util.Map<String, Integer> fluidsSnapshotBeforeLoad = new java.util.LinkedHashMap<>();
    private ItemStack pendingMeltItem;
    private int lastMeltSlot = -1;
    private boolean recheckedMeltWindow;
    private int meltRetries;
    private MeltLoadSpec pendingMeltSpec;
    private int stockBeforeMelt;
    private int pendingMeltTicks;
    private int noFuelTicks = 0;
    private int emptyFuelSyncTicks;

    // 浇筑进度追踪
    private final String castFluidName;
    private final int castFluidPerBatch;
    private final IngredientSpec castSpec;
    private final boolean consumeCast;
    private int batchesDone = 0;
    private java.util.Set<BlockPos3> reservedPorts = java.util.Set.of();
    private java.util.Map<ItemKey, Integer> reservedItems = java.util.Map.of();
    private boolean keepExistingMold;
    private boolean checkedTables;
    private boolean sharedSmeltery;
    private int emptyPours;
    private final List<TinkersSmelteryAction> tables = new ArrayList<>();
    private TinkersSmelteryAction foreground;
    private boolean sawLiquidInTable = false;
    // [FIX-021]：水龙头熄灭静置计数与台面半满死锁残液拆装自愈状态
    private int faucetIdleSettleTicks = 0;
    private int lastObservedTableFluidMb = 0;
    private int partialClogStagnantTicks = 0;
    private int clearClogAttempts = 0;
    private GhostProjection clogReplaceProjection = null;
    private MineBlockAction clogMineStep = null;
    private BlockPlaceAction clogReplaceStep = null;
    private int invOutputCountBeforeExtract = 0;
    private int invCastCountBeforeRetrieve = 0;
    private int pendingExtractionSlot = -1;
    private CastingPickup pendingPickup;
    private int pickupAttempts;
    private WalkAndOpenAction receiptRefresh;
    private RemoteMteGuiProbe.Read remoteRefresh;
    private final java.util.Set<Integer> ignoredDrops = new java.util.HashSet<>();
    private BlockPos3 pickupFeet;
    private BlockPos3 collectingDrop;
    private int nextDropCheck;
    private final CastingReceipt receipt = new CastingReceipt();
    private boolean waitingForTableUpdate;
    private ItemStack tableSlot0BeforeClick;
    private ItemStack tableSlot1BeforeClick;
    private int tableUpdateTicks;
    private static final int CAST_RECEIPT_TIMEOUT = 100;
    // [FIX-032]：排液口残液抽空前后液量核验与已灌装单元计数
    private int drainBeforeMb = 0;
    private int drainVerifyTicks = 0;
    private int drainCellsFilled = 0;

    /**
     * 纯 Java 无头可测试的匠魂浇筑台 / 浇筑盆防残液卡死策略（FIX-021，零 Minecraft 类引用）：
     * <ul>
     *   <li><b>防浇注龙头余波抢跑（{@link #isReadyToExtractCastedOutput}）</b>：
     *       {@code FaucetLogic} 每波放液在第 0 tick 即调用 {@code CastingBlockLogic.fill} 注入至多 144 mB，
     *       随后保持 {@code active == true}、以 {@code -6 mB/tick} 播放长达 23..24 tick 的水流动画，
     *       并在倒计时归零时再次触发 {@code activateFaucet()}！对于黏性凝胶桶（{@code Glue Bucket}，1000 mB，
     *       仅约 12 tick 即极速冷却进 1 号槽）等快速凝固配方，只要 1 号槽留有成品，{@code CastingBlockLogic.fill}
     *       （{@code if (inventory[1] != null) return 0}）就会拒绝余波并在第 23 tick 迫使水龙头干净停机；
     *       反之若在水龙头尚未熄灭（{@code faucetPouring == true}）前提前抓走 1 号槽成品，水龙头倒计时归零时便会将炉内残余的
     *       {@code 16 mB glue} 泄入空台面匹配 {@code Glue Ball (144 mB)}，永久卡死浇筑台！
     *       因此提取成品前必须严格等待 {@code !hasTableLiquid && !faucetPouring && faucetIdleSettleTicks >= 2}。</li>
     *   <li><b>开闸前核验底层流体名称与第 0 层可用毫升数（{@link #isBottomFluidReadyForFaucetPour}）</b>：
     *       开水龙头前不仅要求底层第 0 号流体名称匹配目标流体，还要求底层该格 {@code FluidStack.amount >= requiredMb}
     *       且水龙头当前处于完全静止（{@code !faucetPouring}），杜绝底层碎液不足或上一批水龙头未停稳时盲目开闸。</li>
     *   <li><b>半满死锁残液秒级识别（{@link #isCastingBlockDeadlockedWithPartialFluid}）</b>：
     *       正常冷却中的浇筑台具有 {@code castingDelay > 0}（或 {@code curFluidMb >= capacityMb > 0}）或水龙头仍在注液
     *       （{@code faucetPouring == true}）；一旦 {@code curFluidMb > 0 && !faucetPouring && castingDelay <= 0}
     *       且 {@code capacityMb <= 0 || curFluidMb < capacityMb} 持续静止 {@code >= 20 tick}（1 秒），
     *       即可 100% 判定为无法自行凝固的半满死锁残液（如 {@code 16 / 144 mB glue}），立即触发合法拆装自愈或秒级报错！</li>
     * </ul>
     */
    public static final class CastingSafetyPolicy {
        private CastingSafetyPolicy() {}

        /** 判断浇筑台/浇筑盆成品是否可以安全提取（台面无残液、水龙头已彻底停止注液且额外静置满 2 tick 以躲过动画归零余波）。 */
        public static boolean isReadyToExtractCastedOutput(boolean hasTableLiquid,
                                                           boolean faucetPouring,
                                                           boolean hasCastedOutput,
                                                           int faucetIdleSettleTicks) {
            return !hasTableLiquid && !faucetPouring && hasCastedOutput && faucetIdleSettleTicks >= 2;
        }

        /** 校验水龙头当前静止且冶炼炉第 0 层底层流体同时满足目标流体名称匹配与单批最低液量要求。 */
        public static boolean isBottomFluidReadyForFaucetPour(String expectedFluid,
                                                              int requiredMb,
                                                              String bottomFluid,
                                                              int bottomFluidMb,
                                                              boolean faucetPouring) {
            if (faucetPouring || expectedFluid == null || bottomFluid == null) {
                return false;
            }
            return expectedFluid.equalsIgnoreCase(bottomFluid) && bottomFluidMb >= Math.max(1, requiredMb);
        }

        /** 判断浇筑台/浇筑盆是否已被无法达到凝固容量的静止半满残液死锁（连续静止 {@code >= 20} tick 且无冷却倒计时）。 */
        public static boolean isCastingBlockDeadlockedWithPartialFluid(int curFluidMb,
                                                                       int capacityMb,
                                                                       int castingDelayTicks,
                                                                       boolean faucetPouring,
                                                                       int stagnantTicks) {
            if (curFluidMb <= 0 || faucetPouring || castingDelayTicks > 0) {
                return false;
            }
            if (capacityMb > 0 && curFluidMb >= capacityMb) {
                return false;
            }
            return stagnantTicks >= 20;
        }
    }

    public TinkersSmelteryAction(ProductionPlan.PlannedStage stage) {
        this(stage, false, null, false, stage != null ? stage.batches : 1, true);
    }

    /**
     * 创建异步 {@code LOAD_WAVE_ONLY} 冶炼炉装料器：只需打开一次冶炼炉，即可将一道或多道
     * {@link RecipeStep.Kind#TIC_SMELTERY_MELT} 工序的原料同时装入各自的空闲炉格，
     * 随即关窗并立即返回 {@link Status#DONE}，让所有金属在炉内并行熔化、玩家转身继续去干别的活！
     */
    public static TinkersSmelteryAction createParallelMeltLoader(ProductionPlan.PlannedStage primaryStage,
                                                                 List<MeltLoadSpec> specs) {
        return new TinkersSmelteryAction(primaryStage, true, specs, false,
                primaryStage != null ? primaryStage.batches : 1, true);
    }

    /**
     * 创建小型冶炼炉流式分批浇铸切片（FIX-015）：当 1x1x1（1440 mB）等小型冶炼炉在熔化中途满缸时，
     * 先将炉内已熔好的 {@code sliceBatches} 批金属/玻璃液放出凝成成品，腾空炉缸以继续熔化剩余批次！
     */
    public static TinkersSmelteryAction createStreamingCastSlice(ProductionPlan.PlannedStage castStage,
                                                                 int sliceBatches,
                                                                 boolean retrieveCastOnSliceEnd) {
        return new TinkersSmelteryAction(castStage, false, null, true,
                Math.max(1, sliceBatches), retrieveCastOnSliceEnd);
    }

    /**
     * [FIX-032]：创建冶炼炉不兼容残液自动抽空动作：
     * 打开 {@code smelteryPos} 通过原生 {@code SmelteryPacket} 将冲突残液 {@code residualFluidName}（如 {@code 48 mB molten.zinc}）
     * 切换至第 0 层底层流体，随后手持空通用流体单元（{@code IC2:itemFluidCell}）右键排液口 {@code drainPos}
     * （{@code SmelteryDrainLogic.drain}）直接抽空该残液，完整保留炉内其余有用流体（如 {@code 1152 mB tin.molten}）！
     */
    public static TinkersSmelteryAction createResidualDrainAction(BlockPos3 smelteryPos,
                                                                  BlockPos3 drainPos,
                                                                  String residualFluidName) {
        return new TinkersSmelteryAction(smelteryPos, drainPos, residualFluidName);
    }

    /** 返回当前动作是否为小型冶炼炉流式分批浇铸切片（FIX-015）。 */
    public boolean isStreamingCastSlice() {
        return streamingCastSlice;
    }

    /** 返回本次动作已完成浇铸并收入背包的成品批次数。 */
    public int getBatchesDone() {
        return batchesDone;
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

    public TinkersSmelteryAction withIngotReceipts(SmelteryIngotReceipts receipts) {
        ingotReceipts = receipts;
        return this;
    }

    public TinkersSmelteryAction withAllowedAlloyOutput(String allowedAlloyOutput) {
        this.allowedAlloyOutput = allowedAlloyOutput;
        return this;
    }

    public String getAllowedAlloyOutput() {
        return allowedAlloyOutput;
    }

    /** 构造专用于通过排液口与空通用流体单元抽空指定冲突残液的独立动作实例（[FIX-032]）。 */
    private TinkersSmelteryAction(BlockPos3 smelteryPos,
                                  BlockPos3 drainPos,
                                  String residualFluidName) {
        this.stage = null;
        this.station = null;
        this.smelteryPos = smelteryPos;
        this.drainPos = drainPos;
        this.castingPos = null;
        this.faucetPos = null;
        this.residualDrainOnly = true;
        this.loadWaveOnly = false;
        this.batchMeltSpecs = null;
        this.streamingCastSlice = false;
        this.targetCastBatches = 1;
        this.retrieveCastOnSliceEnd = false;
        this.castFluidName = TinkersRecipeBridge.normalizeSmelteryFluidName(residualFluidName);
        this.castFluidPerBatch = 1;
        this.castSpec = null;
        this.consumeCast = false;
        this.phase = Phase.DRAIN_CHECK;
    }

    private TinkersSmelteryAction(ProductionPlan.PlannedStage stage,
                                  boolean loadWaveOnly,
                                  List<MeltLoadSpec> batchMeltSpecs,
                                  boolean streamingCastSlice,
                                  int targetCastBatches,
                                  boolean retrieveCastOnSliceEnd) {
        this.stage = stage;
        this.station = stage.station;
        this.drainPos = null;
        this.residualDrainOnly = false;
        this.loadWaveOnly = loadWaveOnly;
        this.batchMeltSpecs = batchMeltSpecs;
        this.streamingCastSlice = streamingCastSlice;
        this.targetCastBatches = Math.max(1, targetCastBatches);
        this.retrieveCastOnSliceEnd = retrieveCastOnSliceEnd;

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
            // 携带清单省去了台面已有的铸模，实际浇筑仍须按原配方核对 0 号槽。
            for (IngredientSpec sp : stage.recipe.physical().inputs) {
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
        if (foreground != null) return foreground.getCurrentHighlightPos();
        // 残液抽空寻路与点击核验期间高亮指向关联的冶炼炉排液口
        if (phase == Phase.DRAIN_WALK_AND_CLICK || phase == Phase.DRAIN_VERIFY) {
            return drainPos != null ? drainPos : smelteryPos;
        }
        if (phase == Phase.MELT_OPEN || phase == Phase.MELT_LOAD || phase == Phase.MELT_WAIT
                || phase == Phase.ALLOY_WAIT || phase == Phase.CAST_OPEN_SMELTERY_SELECT
                || phase == Phase.CAST_WAIT_FLUID_REORDER
                || phase == Phase.DRAIN_CHECK || phase == Phase.DRAIN_OPEN_SELECT
                || phase == Phase.DRAIN_WAIT_REORDER) {
            return smelteryPos != null ? smelteryPos : (station != null ? station.pos : null);
        }
        if (phase == Phase.CAST_POUR_FAUCET && faucetPos != null) {
            return faucetPos;
        }
        return castingPos != null ? castingPos : (station != null ? station.pos : smelteryPos);
    }

    boolean canInteract(StorageAccessConfig access) {
        // 抽残液时没有工序站点，先开控制器调整液层，再去排液口装罐。两处都必须在工作区内。
        if (residualDrainOnly) {
            return access.isStationPermitted(smelteryPos, null) && access.isMachinePartPermitted(drainPos);
        }
        return access.isPublicStationPermitted(station, null);
    }

    @Override
    public Status tick(Minecraft mc) {
        if (!checkedTables && phase == Phase.CAST_CHECK_FLUID && mc != null && mc.theWorld != null && mc.thePlayer != null) {
            checkedTables = true;
            startParallelTables(mc);
        }
        return tables.isEmpty() ? tickOne(mc) : tickTables(mc);
    }

    public void reserveOtherWork(java.util.Set<BlockPos3> ports, java.util.Map<ItemKey, Integer> items) {
        reservedPorts = ports;
        reservedItems = items;
    }

    private void startParallelTables(Minecraft mc) {
        if (consumeCast || smelteryPos == null || castFluidName == null) return;
        var tile = mc.theWorld.getTileEntity(castingPos.x, castingPos.y, castingPos.z);
        boolean equipped = castSpec != null && tile instanceof IInventory inv && matchesSpec(inv.getStackInSlot(0), castSpec);
        keepExistingMold = !streamingCastSlice && equipped;
        if (targetCastBatches < 2 || usingInstalledCast() && !equipped) return;
        int carried = castSpec == null ? 0 : usableCasts(mc);
        var available = CastingTables.find(mc.theWorld, station, castSpec, carried, targetCastBatches,
                InputOverrideHandler.getPlayerFeet(mc.thePlayer), reservedPorts);
        if (available.isEmpty() || available.size() == 1 && available.get(0).station().pos.equals(castingPos)) return;
        for (int i = 0; i < available.size(); i++) {
            var table = available.get(i).liveStation();
            // Keep the primary slice's ownership of a cast left by an earlier wave.
            boolean primary = table.pos.equals(castingPos);
            var recipe = primary && streamingCastSlice ? stage.recipe : stage.recipe.physical().atStation(table);
            int count = CastingTables.share(targetCastBatches, available.size(), i);
            var part = new ProductionPlan.PlannedStage(stage.stageIndex, recipe, table, count,
                    count * recipe.primaryOutputCount, stage.consumedInputs, stage.requiredTools, stage.dependsOn);
            var action = new TinkersSmelteryAction(part, false, null, streamingCastSlice, count,
                    !primary || retrieveCastOnSliceEnd);
            action.sharedSmeltery = true;
            tables.add(action);
        }
        GtnhRtsMod.LOG.info("[SmelteryCast] Sharing {} batches across {} tables at {}",
                targetCastBatches, tables.size(), smelteryPos);
    }

    private int usableCasts(Minecraft mc) {
        // Do not make optional parallelism depend on freeing the player's protected hotbar.
        int reserved = 0;
        for (var entry : reservedItems.entrySet()) {
            if (castSpec.accepts(entry.getKey())) reserved += entry.getValue();
        }
        int inHand = 0;
        for (int slot = 0; slot < 9; slot++) {
            var item = mc.thePlayer.inventory.mainInventory[slot];
            if (item == null || !TaskManager.isReservedProductionHotbarSlot(slot))
                return Math.max(0, countSpecInInventory(mc, castSpec) - reserved);
            if (matchesSpec(item, castSpec)) inHand += item.stackSize;
        }
        return Math.max(0, inHand - reserved);
    }

    /** A player can only walk, pour or collect at one position at a time. A full table
     * cools independently. Never start a second pour while the first is still filling. */
    private Status tickTables(Minecraft mc) {
        for (var table : tables) {
            if (table == foreground || table.phase != Phase.CAST_WAIT_COOL) continue;
            if (table.tickOne(mc) == Status.FAILED) {
                failureReason = table.failureReason;
                return Status.FAILED;
            }
        }
        if (foreground == null) {
            for (var table : tables) {
                if (table.phase != Phase.CAST_WAIT_COOL) {
                    foreground = table;
                    break;
                }
            }
            if (foreground == null) return Status.RUNNING;
        }
        int before = foreground.batchesDone;
        Status result = foreground.tickOne(mc);
        batchesDone += foreground.batchesDone - before;
        if (result == Status.FAILED) {
            failureReason = foreground.failureReason;
            return result;
        }
        if (result == Status.DONE) {
            tables.remove(foreground);
            foreground = null;
            return tables.isEmpty() ? Status.DONE : Status.RUNNING;
        }
        if (foreground.hasFullPour(mc)) {
            tables.remove(foreground);
            tables.add(foreground);
            foreground = null;
        }
        return Status.RUNNING;
    }

    private boolean hasFullPour(Minecraft mc) {
        if (phase != Phase.CAST_WAIT_COOL) return false;
        TileEntity tile = mc.theWorld.getTileEntity(castingPos.x, castingPos.y, castingPos.z);
        var liquid = TinkersRecipeBridge.getCastingLiquid(tile);
        return liquid != null && liquid.amount >= castFluidPerBatch && liquid.getFluid() != null
                && castFluidName.equalsIgnoreCase(liquid.getFluid().getName());
    }

    private Status tickOne(Minecraft mc) {
        if (!canInteract(StorageAccessConfig.get())) {
            failureReason = residualDrainOnly
                    ? RtsI18n.zhEn("冶炼炉或排液口受保护，停止抽取残液", "Smeltery or drain protected, stopped draining")
                            + " @" + smelteryPos + " / " + drainPos
                    : RtsI18n.zhEn("工作站受保护，已停止交互", "Station protected, stopped interaction") + " @" + station.pos;
            return Status.FAILED;
        }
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
            // [FIX-021] 浇筑台半满残液阻塞自动敲除与重放恢复
            case CAST_CLEAR_CLOGGED_MINE:
                return tickCastClearCloggedMine(mc);
            case CAST_CLEAR_CLOGGED_REPLACE:
                return tickCastClearCloggedReplace(mc);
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

            // ======================== 冶炼炉不兼容残液自动排空阶段分发（FIX-032） ========================
            case DRAIN_CHECK:
                return tickDrainCheck(mc);
            case DRAIN_OPEN_SELECT:
                return tickDrainOpenSelect(mc);
            case DRAIN_WAIT_REORDER:
                return tickDrainWaitReorder(mc);
            case DRAIN_WALK_AND_CLICK:
                return tickDrainWalkAndClick(mc);
            case DRAIN_VERIFY:
                return tickDrainVerify(mc);
        }
        return Status.RUNNING;
    }

    // ======================== 冶炼炉金属熔化 ========================

    private String checkResidualReactiveAlloyConflict(java.util.Map<String, Integer> existingTankFluids) {
        if (existingTankFluids == null || existingTankFluids.isEmpty()) return null;
        if (loadWaveOnly && batchMeltSpecs != null && !batchMeltSpecs.isEmpty()) {
            for (MeltLoadSpec spec : batchMeltSpecs) {
                if (spec == null || spec.stage == null) continue;
                int need = Math.max(0, spec.stage.batches - (spec.alreadyLoaded + spec.loadedThisVisit));
                if (need <= 0) continue;
                String fn = spec.stage.recipe.primaryOutput.getSmelteryFluidName();
                String badAlloy = TinkersRecipeBridge.reactionWithTank(existingTankFluids, fn,
                        (long) need * spec.stage.recipe.primaryOutputCount, spec.allowedAlloyOutput);
                if (badAlloy != null) {
                    return "Smeltery @" + smelteryPos + " holds residual fluid " + existingTankFluids
                            + " that would react with " + fn + " into unwanted alloy " + badAlloy
                            + " (drain Smeltery tank first)";
                }
            }
            return null;
        }
        String badAlloy = TinkersRecipeBridge.reactionWithTank(existingTankFluids, castFluidName,
                (long) (stage.batches - itemsLoadedTotal) * stage.recipe.primaryOutputCount, allowedAlloyOutput);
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
            if (pendingMeltItem == null && mc.theWorld.blockExists(smelteryPos.x, smelteryPos.y, smelteryPos.z)) {
                TileEntity preTe = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
                String preConflict = checkResidualReactiveAlloyConflict(TinkersRecipeBridge.smelteryAmounts(preTe));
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
            if (pendingMeltItem != null) {
                // 重新开窗只用于核对上一件，保留本波已投的数量和熔液基线。
                recheckedMeltWindow = true;
                pendingMeltTicks = 0;
                phase = Phase.MELT_LOAD;
                return Status.RUNNING;
            }
            fluidBeforeWave = TinkersRecipeBridge.getSmelteryFluidAmount(te, castFluidName);
            totalLiquidBeforeWave = TinkersRecipeBridge.getSmelteryTotalLiquid(te);
            lastObservedTotalLiquid = totalLiquidBeforeWave;
            fluidsSnapshotBeforeLoad.clear();
            fluidsSnapshotBeforeLoad.putAll(TinkersRecipeBridge.smelteryAmounts(te));
            String liveConflict = checkResidualReactiveAlloyConflict(fluidsSnapshotBeforeLoad);
            if (liveConflict != null) {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                failureReason = liveConflict;
                return Status.FAILED;
            }
            waveItems = 0;
            batchLoadedAny = 0;
            meltRetries = 0;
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
        Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (open == null) {
            failureReason = "Smeltery GUI closed unexpectedly while loading";
            return Status.FAILED;
        }
        if (HeadlessContainerHelper.isPlayerOwnedWindow(mc)) {
            return Status.RUNNING;
        }
        if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
            clicker.tick(mc);
            return Status.RUNNING;
        }

        TileEntity controller = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
        List<Slot> emptySmelterySlots = new ArrayList<>();
        boolean hasControllerSlots = false;
        for (Object obj : open.inventorySlots) {
            Slot slot = (Slot) obj;
            if (controller == null || slot.inventory != controller) continue;
            hasControllerSlots = true;
            if (!slot.getHasStack()) emptySmelterySlots.add(slot);
        }
        if (emptySmelterySlots.stream().anyMatch(slot -> slot.xDisplayPosition >= 0 && slot.yDisplayPosition >= 0)) {
            emptySmelterySlots.removeIf(slot -> slot.xDisplayPosition < 0 || slot.yDisplayPosition < 0);
        }
        if (!hasControllerSlots) {
            failureReason = "当前窗口没有目标冶炼炉的投料槽 @" + smelteryPos;
            return Status.FAILED;
        }

        if (pendingMeltItem != null) {
            // 点击结束后先给服务端几个 tick 回包，忽略鼠标拿起一整组时的暂时减量。
            if (++pendingMeltTicks < 4) return Status.RUNNING;
            int stock = countMeltItem(mc, pendingMeltItem);
            if (stockBeforeMelt - stock == 1) {
                if (ingotReceipts != null) ingotReceipts.consumed(pendingMeltPlayerSlot);
                if (pendingMeltSpec != null) {
                    pendingMeltSpec.loadedThisVisit++;
                    batchLoadedAny++;
                } else {
                    waveItems++;
                }
                itemsLoadedTotal++;
                meltRetries = 0;
                pendingMeltItem = null;
            } else if (!recheckedMeltWindow) {
                if (pendingMeltTicks < 20) return Status.RUNNING;
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                phase = Phase.MELT_OPEN;
                return Status.RUNNING;
            } else {
                Slot dst = lastMeltSlot >= 0 && lastMeltSlot < open.inventorySlots.size()
                        ? open.getSlot(lastMeltSlot) : null;
                boolean sameItemInFurnace = dst != null && dst.inventory == controller
                        && sameMeltItem(dst.getStack(), pendingMeltItem);
                if (stock != stockBeforeMelt || sameItemInFurnace || meltRetries >= 2) {
                    failureReason = "冶炼炉投料未确认：" + pendingMeltItem.getDisplayName() + "，背包 "
                            + stockBeforeMelt + " → " + stock + "，炉槽 " + lastMeltSlot + " @" + smelteryPos;
                    return Status.FAILED;
                }
                // 新窗口确认背包里一件也没少、炉槽也无该原料，才允许再投。
                meltRetries++;
                GtnhRtsMod.LOG.info("[SmelteryMelt] Retrying {} after window resync ({}/2) @{}",
                        pendingMeltItem.getDisplayName(), meltRetries, smelteryPos);
                pendingMeltItem = null;
            }
        }

        if (batchLoadedAny <= 0 && waveItems <= 0 && TinkersRecipeBridge.confirmedEmptyFuel(controller)) {
            if (++emptyFuelSyncTicks < 12) return Status.RUNNING;
            failureReason = "匠魂冶炼炉 @" + smelteryPos + " 燃料槽为空，请补充岩浆，尚未投入本批原料";
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            return Status.FAILED;
        }
        emptyFuelSyncTicks = 0;
        // 并行异步多物品批量装炉模式：按 tick 节拍限流（每 tick 移动 1 格），严防 C0E 点击包刷爆服务端！
        if (loadWaveOnly && batchMeltSpecs != null && !batchMeltSpecs.isEmpty()) {
            if (!emptySmelterySlots.isEmpty()) {
                for (MeltLoadSpec spec : batchMeltSpecs) {
                    if (spec.stage.recipe.inputs.isEmpty()) continue;
                    // [FIX-015]：受本波次炉缸可用液体余量上限（maxItemsThisVisit）约束，防止超塞导致原料卡在 waitingSlots 不熔化
                    int capRemaining = Math.max(0, spec.maxItemsThisVisit - spec.loadedThisVisit);
                    int need = Math.min(capRemaining,
                            Math.max(0, spec.stage.batches - (spec.alreadyLoaded + spec.loadedThisVisit)));
                    if (need <= 0) continue;
                    IngredientSpec inputSpec = spec.stage.recipe.inputs.get(0);
                    Slot src = ingotReceipts == null ? null : ingotReceipts.convertedSlot(mc, open, spec.stage);
                    if (src == null) src = findPlayerSlotMatching(open, inputSpec);
                    if (src == null) continue;
                    enqueueMeltInput(mc, open, src, emptySmelterySlots, spec);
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
            HeadlessContainerHelper.closeServerContainerSafely(mc);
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
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            failureReason = "Malformed Smeltery melt recipe (no input)";
            return Status.FAILED;
        }

        int remainingToLoad = stage.batches - itemsLoadedTotal;
        if (remainingToLoad <= 0) {
            if (waveItems > 0) {
                GtnhRtsMod.LOG.info("[SmelteryMelt] Loaded {}x {} into Smeltery@{} (total {}/{})",
                        waveItems, inputSpec.label, smelteryPos, itemsLoadedTotal, stage.batches);
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                waitTicks = 0;
                noFuelTicks = 0;
                phase = Phase.MELT_WAIT;
                return Status.RUNNING;
            }
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            return Status.DONE;
        }

        if (emptySmelterySlots.isEmpty()) {
            // 若冶炼炉已彻底塞满且既无岩浆燃料又未在加热，立即报错退出，绝不陷入死循环干等！
            if (waveItems <= 0) {
                TileEntity smTe = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
                if (smTe != null && !TinkersRecipeBridge.isSmelteryActive(smTe)
                        && TinkersRecipeBridge.getSmelteryFuelAmount(smTe) <= 0) {
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    failureReason = "Smeltery @" + smelteryPos + " is full and not heating (fuel=0 mB; refill Lava in Seared Tank)";
                    return Status.FAILED;
                }
            }
            // 冶炼炉当前装满了正在熔化的物品——干净地关闭 GUI，在后台等待炉格空出
            if (waveItems > 0) {
                GtnhRtsMod.LOG.info("[SmelteryMelt] Loaded {}x {} into Smeltery@{} (total {}/{})",
                        waveItems, inputSpec.label, smelteryPos, itemsLoadedTotal, stage.batches);
            }
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            waitTicks = 0;
            noFuelTicks = 0;
            phase = Phase.MELT_WAIT;
            return Status.RUNNING;
        }

        Slot src = findPlayerSlotMatching(open, inputSpec);
        if (src == null) {
            if (waveItems > 0) {
                GtnhRtsMod.LOG.info("[SmelteryMelt] Loaded {}x {} into Smeltery@{} (total {}/{})",
                        waveItems, inputSpec.label, smelteryPos, itemsLoadedTotal, stage.batches);
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                waitTicks = 0;
                noFuelTicks = 0;
                phase = Phase.MELT_WAIT;
                return Status.RUNNING;
            }
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            failureReason = "Missing meltable item in inventory: " + inputSpec.label;
            return Status.FAILED;
        }
        // 按 tick 节拍逐件装炉（GuiClickDriver 跨 tick 执行点击，确保调用 closeScreen 前鼠标光标干净无残留）
        enqueueMeltInput(mc, open, src, emptySmelterySlots, null);
        return Status.RUNNING;
    }

    private static boolean sameMeltItem(ItemStack stack, ItemStack sample) {
        return stack != null && stack.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(stack, sample);
    }

    private static int countMeltItem(Minecraft mc, ItemStack sample) {
        int total = 0;
        for (ItemStack stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (sameMeltItem(stack, sample)) {
                total += stack.stackSize;
            }
        }
        return total;
    }

    private void enqueueMeltInput(Minecraft mc, Container open, Slot src, List<Slot> emptySlots, MeltLoadSpec spec) {
        // 轮流使用空槽，避免刚投过的格子在两次同步之间又被当作空格。
        Slot dst = emptySlots.get(0);
        for (Slot slot : emptySlots) {
            if (slot.slotNumber > lastMeltSlot) {
                dst = slot;
                break;
            }
        }
        lastMeltSlot = dst.slotNumber;
        pendingMeltPlayerSlot = src.getSlotIndex();
        pendingMeltItem = src.getStack().copy();
        stockBeforeMelt = countMeltItem(mc, pendingMeltItem);
        recheckedMeltWindow = false;
        pendingMeltSpec = spec;
        pendingMeltTicks = 0;
        clicker.enqueueMoveExact(open, src, dst, 1);
    }

    /** 只认本波目标金属的增量。专供合金的投料可能在同一个 tick 就被炉内反应消耗。 */
    public static boolean isMeltWaveComplete(int before, int now, long pouredMb, long expectedMb,
                                             boolean hasUnmelted, int allowedAlloyGain) {
        return (long) now + pouredMb - before >= expectedMb || (!hasUnmelted && allowedAlloyGain > 0);
    }

    public static int allowedAlloyGain(TileEntity te, String allowedAlloy, java.util.Map<String, Integer> before) {
        if (allowedAlloy == null) return 0;
        return TinkersRecipeBridge.getSmelteryFluidAmount(te, allowedAlloy)
                - before.getOrDefault(allowedAlloy.toLowerCase(java.util.Locale.ROOT), 0);
    }

    public String getCastFluidName() {
        return castFluidName;
    }

    public long getPouredMb() {
        return (long) batchesDone * castFluidPerBatch;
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
        long waveExpectedMb = (long) waveItems * stage.recipe.primaryOutputCount;

        boolean hasUnmelted = TinkersRecipeBridge.hasSmelteryUnmeltedItems(te);
        int alloyGain = allowedAlloyGain(te, allowedAlloyOutput, fluidsSnapshotBeforeLoad);
        if (waitTicks >= 15 && isMeltWaveComplete(fluidBeforeWave, curFluid, 0, waveExpectedMb, hasUnmelted, alloyGain)) {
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

    /** 只允许向同种流体、同一模具、同一容量的未完成浇铸补液。 */
    private int compatibleRemainder(TileEntity table) {
        if (!(table instanceof IInventory inv) || inv.getStackInSlot(1) != null) return 0;
        FluidStack liquid = TinkersRecipeBridge.getCastingLiquid(table);
        if (liquid == null || liquid.getFluid() == null || !castFluidName.equalsIgnoreCase(liquid.getFluid().getName())
                || liquid.amount <= 0 || liquid.amount >= castFluidPerBatch
                || TinkersRecipeBridge.getCastingCapacity(table) != castFluidPerBatch
                || TinkersRecipeBridge.getCastingDelay(table) > 0) return 0;
        ItemStack mold = inv.getStackInSlot(0);
        boolean matches = castSpec == null ? mold == null : mold != null && matchesSpec(mold, castSpec);
        return matches ? liquid.amount : 0;
    }

    private int neededForPour(Minecraft mc) {
        return castFluidPerBatch - compatibleRemainder(mc.theWorld.getTileEntity(castingPos.x, castingPos.y, castingPos.z));
    }

    private boolean usingInstalledCast() {
        return keepExistingMold || castSpec != null && !consumeCast && !stage.recipe.supplied().isEmpty();
    }

    private boolean installedCastStillPresent(TileEntity table) {
        if (!usingInstalledCast() || table instanceof IInventory inv && matchesSpec(inv.getStackInSlot(0), castSpec)) return true;
        failureReason = RtsI18n.zhEn("台上的铸模已变更，需要 ", "Table cast changed, expected ")
                + castSpec.label + " @" + castingPos;
        return false;
    }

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

        // [FIX-021]：准备下一批浇铸前先确认水龙头上一波注液动画已完全静止，再核验底层流体名称与第 0 层可用液量
        TileEntity faucetTe = mc.theWorld.getTileEntity(faucetPos.x, faucetPos.y, faucetPos.z);
        boolean faucetPouring = TinkersRecipeBridge.isFaucetActive(faucetTe);
        if (faucetPouring) {
            waitTicks++;
            if (waitTicks > 60) {
                failureReason = "Faucet @" + faucetPos + " remained active before casting " + castFluidName;
                return Status.FAILED;
            }
            return Status.RUNNING;
        }

        int availMb = TinkersRecipeBridge.getSmelteryFluidAmount(smelteryTe, castFluidName);
        int required = neededForPour(mc);
        if (availMb < required) {
            waitTicks++;
            if (waitTicks > 60) {
                failureReason = "Smeltery @" + smelteryPos + " lacks " + required + " mB of "
                        + castFluidName + " (has " + availMb + " mB)";
                return Status.FAILED;
            }
            return Status.RUNNING;
        }

        String bottomFluid = TinkersRecipeBridge.getSmelteryBottomFluidName(smelteryTe);
        // [FIX-021]：同时核对第 0 层底层流体名称与可用液量：名称不符则开炉切换，名称相符但底层碎液不足则等待或报错
        int bottomMb = TinkersRecipeBridge.getSmelteryBottomFluidAmount(smelteryTe);
        if (CastingSafetyPolicy.isBottomFluidReadyForFaucetPour(
                castFluidName, required, bottomFluid, bottomMb, false)) {
            waitTicks = 0;
            resetWalk();
            phase = Phase.CAST_WALK_TO_TABLE;
        } else if (!castFluidName.equalsIgnoreCase(bottomFluid)) {
            waitTicks = 0;
            walkOpen = new WalkAndOpenAction(smelteryPos,
                    com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.tic_smeltery", "Smeltery"),
                    castingPos);
            phase = Phase.CAST_OPEN_SMELTERY_SELECT;
        } else {
            waitTicks++;
            if (waitTicks > 60) {
                failureReason = "Smeltery @" + smelteryPos + " bottom layer of " + castFluidName
                        + " only has " + bottomMb + "/" + required + " mB";
                return Status.FAILED;
            }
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
                HeadlessContainerHelper.closeServerContainerSafely(mc);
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
        int bottomMb = TinkersRecipeBridge.getSmelteryBottomFluidAmount(smelteryTe);
        // [FIX-021]：准备下一批浇铸前先确认水龙头上一波注液动画已完全静止，再核验底层流体名称与第 0 层可用液量
        TileEntity faucetTe = mc.theWorld.getTileEntity(faucetPos.x, faucetPos.y, faucetPos.z);
        boolean faucetPouring = TinkersRecipeBridge.isFaucetActive(faucetTe);
        if (CastingSafetyPolicy.isBottomFluidReadyForFaucetPour(
                castFluidName, neededForPour(mc), bottom, bottomMb, faucetPouring)) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            GtnhRtsMod.LOG.info("[SmelteryCast] Selected {} ({} mB) as bottom active fluid in Smeltery@{}",
                    castFluidName, bottomMb, smelteryPos);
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
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            failureReason = "Failed to select " + castFluidName + " as bottom fluid in Smeltery @" + smelteryPos
                    + " (bottom is " + bottom + ")";
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    private Status tickCastWalkToTable(Minecraft mc) {
        HeadlessContainerHelper.closeServerContainerSafely(mc);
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
        IInventory inv = (IInventory) te;
        if (waitingForTableUpdate) {
            if (ItemStack.areItemStacksEqual(tableSlot0BeforeClick, inv.getStackInSlot(0))
                    && ItemStack.areItemStacksEqual(tableSlot1BeforeClick, inv.getStackInSlot(1))) {
                if (++tableUpdateTicks > CAST_RECEIPT_TIMEOUT) {
                    failureReason = "浇铸台未确认放入或取出物品 @" + castingPos;
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
            waitingForTableUpdate = false;
        }
        if (!installedCastStillPresent(te)) return Status.FAILED;
        if (sharedSmeltery && !availableForParallelPour(mc, te, false)) return Status.FAILED;
        FluidStack curLiq = TinkersRecipeBridge.getCastingLiquid(te);
        if (curLiq != null && curLiq.amount > 0) {
            TileEntity faucetTe = faucetPos != null
                    ? mc.theWorld.getTileEntity(faucetPos.x, faucetPos.y, faucetPos.z) : null;
            boolean faucetPouring = TinkersRecipeBridge.isFaucetActive(faucetTe);
            int castingDelay = TinkersRecipeBridge.getCastingDelay(te);
            int capacity = TinkersRecipeBridge.getCastingCapacity(te);
            if (curLiq.amount != lastObservedTableFluidMb || faucetPouring || castingDelay > 0) {
                lastObservedTableFluidMb = curLiq.amount;
                partialClogStagnantTicks = 0;
            } else {
                partialClogStagnantTicks++;
            }

            // [FIX-021]：检测台面是否被无法自行冷却凝固的半满残液死锁；若槽内有物品先尝试右键取出，否则启动一次安全拆装自愈清空残液
            String stuckFluidName = curLiq.getFluid() != null ? curLiq.getFluid().getName() : "unknown";
            if (CastingSafetyPolicy.isCastingBlockDeadlockedWithPartialFluid(
                    curLiq.amount, capacity, castingDelay, faucetPouring, partialClogStagnantTicks)) {
                if (compatibleRemainder(te) > 0) {
                    resetWalk();
                    waitTicks = 0;
                    partialClogStagnantTicks = 0;
                    phase = Phase.CAST_POUR_FAUCET;
                    return Status.RUNNING;
                }
                IInventory cloggedInv = (IInventory) te;
                if (cloggedInv.getStackInSlot(1) != null || cloggedInv.getStackInSlot(0) != null) {
                    if (clickTableForPreparation(mc, inv)) {
                        clickCooldown = 5;
                    }
                    return Status.RUNNING;
                }
                if (clearClogAttempts < 1 && tryStartClearCloggedCastingBlock(mc, curLiq.amount, capacity, stuckFluidName)) {
                    return Status.RUNNING;
                }
                failureReason = "Casting block @" + castingPos + " stuck with partial fluid "
                        + stuckFluidName + " (" + curLiq.amount
                        + (capacity > 0 ? "/" + capacity : "") + " mB)";
                return Status.FAILED;
            }

            // 若台面上已有正在注入或正常冷却中的金属液（castingDelay > 0 或满容），先等待其冷却完成
            waitTicks++;
            if (waitTicks > 400) {
                failureReason = "Casting block @" + castingPos + " stuck with fluid " + stuckFluidName;
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
        lastObservedTableFluidMb = 0;
        partialClogStagnantTicks = 0;

        ItemStack slot0 = inv.getStackInSlot(0);
        ItemStack slot1 = inv.getStackInSlot(1);

        // 1. 始终优先取走 1 号槽内残留的已成型旧产物
        if (slot1 != null) {
            if (clickTableForPreparation(mc, inv)) {
                clickCooldown = 5;
            }
            return Status.RUNNING;
        }

        // 2. 无铸模配方（如浇筑盆浇筑金属块）：0 号槽必须保持为空
        if (castSpec == null) {
            if (slot0 != null) {
                if (clickTableForPreparation(mc, inv)) {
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
            if (clickTableForPreparation(mc, inv)) {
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
        if (clickTableForPreparation(mc, inv)) {
            clickCooldown = 6;
            retryCount++;
            if (retryCount > 10) {
                failureReason = "Failed to place cast " + castSpec.label + " onto " + station.displayName + " @" + castingPos;
                return Status.FAILED;
            }
        }
        return Status.RUNNING;
    }

    private boolean clickTableForPreparation(Minecraft mc, IInventory inv) {
        tableSlot0BeforeClick = ItemStack.copyItemStack(inv.getStackInSlot(0));
        tableSlot1BeforeClick = ItemStack.copyItemStack(inv.getStackInSlot(1));
        waitingForTableUpdate = rightClickWorldBlock(mc, castingPos);
        tableUpdateTicks = 0;
        return waitingForTableUpdate;
    }

    /**
     * [FIX-021]：当玩家持有精确匹配的对口镐且浇筑台/浇筑盆被半满死锁残液阻塞时，
     * 记录原方块重放虚影并启动安全挖掘步骤以彻底清除台面残液。
     */
    private boolean tryStartClearCloggedCastingBlock(Minecraft mc, int fluidMb, int capacityMb, String fluidName) {
        net.minecraft.block.Block blk = mc.theWorld.getBlock(castingPos.x, castingPos.y, castingPos.z);
        int meta = mc.theWorld.getBlockMetadata(castingPos.x, castingPos.y, castingPos.z);
        net.minecraft.item.Item blkItem = blk != null ? net.minecraft.item.Item.getItemFromBlock(blk) : null;
        if (blk == null || blkItem == null) {
            return false;
        }
        GtnhToolMatcher.MatchResult match =
                GtnhToolMatcher.selectBestToolFromInventory(
                        mc.thePlayer, mc.theWorld, castingPos, true);
        if (match == null || !match.matchedExactToolAndLevel || match.slot < 0) {
            return false;
        }
        ItemStack proto = new ItemStack(blkItem, 1, meta);
        ItemKey key = ItemKeyAdapter.fromStack(proto);
        if (key == null) {
            return false;
        }
        clearClogAttempts++;
        clogReplaceProjection = new GhostProjection(
                castingPos, key, proto, net.minecraftforge.common.util.ForgeDirection.UNKNOWN, "CastClear");
        clogMineStep = new MineBlockAction(castingPos, true, true);
        clogReplaceStep = null;
        resetWalk();
        waitTicks = 0;
        GtnhRtsMod.LOG.warn("[SmelteryCast] Auto-clearing partial fluid clog ({}/{} mB {}) on {} @{} via safe break & replace",
                fluidMb, capacityMb, fluidName, station.displayName, castingPos);
        phase = Phase.CAST_CLEAR_CLOGGED_MINE;
        return true;
    }

    /** 推进半满残液阻塞浇筑台/浇筑盆的精准挖掘拆除步骤，挖掘完成后转入原地重放阶段。 */
    private Status tickCastClearCloggedMine(Minecraft mc) {
        if (clogMineStep == null) {
            failureReason = "Missing MineBlockAction for clogged casting block @" + castingPos;
            return Status.FAILED;
        }
        Status st = clogMineStep.tick(mc);
        if (st == Status.FAILED) {
            failureReason = "Failed to mine clogged casting block @" + castingPos + ": " + clogMineStep.getFailureReason();
            clogMineStep = null;
            return Status.FAILED;
        }
        if (st == Status.DONE) {
            clogMineStep = null;
            clogReplaceStep = null;
            waitTicks = 0;
            phase = Phase.CAST_CLEAR_CLOGGED_REPLACE;
        }
        return Status.RUNNING;
    }

    /** 等待拾取刚敲下的浇筑台/浇筑盆掉落物并在原坐标重新放置干净方块，随后无缝回到准备台面阶段继续浇铸。 */
    private Status tickCastClearCloggedReplace(Minecraft mc) {
        if (clogReplaceProjection == null) {
            failureReason = "Missing replacement projection for casting block @" + castingPos;
            return Status.FAILED;
        }
        if (clogReplaceStep == null) {
            if (hasItemKeyInInventory(mc, clogReplaceProjection.itemKey)) {
                clogReplaceStep = new BlockPlaceAction(clogReplaceProjection);
            } else {
                waitTicks++;
                if (waitTicks > 40) {
                    failureReason = "Mined clogged casting block @" + castingPos + " but drop was not picked up";
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }
        }
        Status st = clogReplaceStep.tick(mc);
        if (st == Status.FAILED) {
            failureReason = "Failed to re-place casting block @" + castingPos + ": " + clogReplaceStep.getFailureReason();
            clogReplaceStep = null;
            return Status.FAILED;
        }
        if (st == Status.DONE) {
            clogReplaceStep = null;
            lastObservedTableFluidMb = 0;
            partialClogStagnantTicks = 0;
            waitTicks = 0;
            retryCount = 0;
            clickCooldown = 4;
            resetWalk();
            GtnhRtsMod.LOG.info("[SmelteryCast] Re-placed clean {} @{} after clearing partial fluid clog",
                    station.displayName, castingPos);
            phase = Phase.CAST_WALK_TO_TABLE;
        }
        return Status.RUNNING;
    }

    private boolean availableForParallelPour(Minecraft mc, TileEntity tile, boolean pouring) {
        if (tile instanceof IInventory inv && inv.getStackInSlot(1) == null
                && TinkersRecipeBridge.getCastingLiquid(tile) == null
                && TinkersRecipeBridge.feedsFromSmeltery(mc.theWorld, faucetPos, smelteryPos)) {
            var mold = inv.getStackInSlot(0);
            if (mold == null ? !pouring || castSpec == null : castSpec != null && matchesSpec(mold, castSpec))
                return true;
        }
        failureReason = RtsI18n.zhEn("并行浇铸台或模具已变更", "Parallel casting table or mold changed") + " @" + castingPos;
        return false;
    }

    private Status tickCastPourFaucet(Minecraft mc) {
        // 右键打开浇注口放液前，再次核对水龙头完全静止且冶炼炉最底层流体名称与可用量均满足本批浇筑需求！
        // [FIX-021]：准备下一批浇铸前先确认水龙头上一波注液动画已完全静止，再核验底层流体名称与第 0 层可用液量
        TileEntity faucetTe = mc.theWorld.getTileEntity(faucetPos.x, faucetPos.y, faucetPos.z);
        boolean faucetPouring = TinkersRecipeBridge.isFaucetActive(faucetTe);
        if (faucetPouring) {
            waitTicks++;
            if (waitTicks > 60) {
                failureReason = "Faucet @" + faucetPos + " stuck active before pouring " + castFluidName;
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
        TileEntity smelteryTe = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
        String bottom = TinkersRecipeBridge.getSmelteryBottomFluidName(smelteryTe);
        int bottomMb = TinkersRecipeBridge.getSmelteryBottomFluidAmount(smelteryTe);
        if (!CastingSafetyPolicy.isBottomFluidReadyForFaucetPour(
                castFluidName, neededForPour(mc), bottom, bottomMb, false)) {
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
        var table = mc.theWorld.getTileEntity(castingPos.x, castingPos.y, castingPos.z);
        if (!installedCastStillPresent(table) || sharedSmeltery && !availableForParallelPour(mc, table, true))
            return Status.FAILED;
        NavigationEngine.get().input().rightClickBlockNow(mc, hit);
        // 按本次动作目标批次数（兼容小型冶炼炉流式浇铸切片）记录开闸进度，并重置水龙头熄灭静置计时（FIX-015 / FIX-021）
        GtnhRtsMod.LOG.info("[SmelteryCast] Activated faucet@{} to cast {} ({}/{})",
                faucetPos, stage.recipe.primaryOutput.displayName, batchesDone + 1, targetCastBatches);
        clickCooldown = 5;
        waitTicks = 0;
        retryCount = 0;
        sawLiquidInTable = false;
        faucetIdleSettleTicks = 0;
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
        // [FIX-021]：准备下一批浇铸前先确认水龙头上一波注液动画已完全静止，再核验底层流体名称与第 0 层可用液量
        TileEntity faucetTe = mc.theWorld.getTileEntity(faucetPos.x, faucetPos.y, faucetPos.z);
        boolean faucetPouring = TinkersRecipeBridge.isFaucetActive(faucetTe);
        boolean hasTableLiquid = curLiq != null && curLiq.amount > 0;
        if (hasTableLiquid || faucetPouring) {
            sawLiquidInTable = true;
            faucetIdleSettleTicks = 0;
        } else {
            faucetIdleSettleTicks++;
        }

        // 匠魂 CastingBlockLogic.castLiquid() 的关键底层行为（已通过字节码核实）：
        // - 常规浇筑成品（金属工具部件、末影珍珠、金属锭、金属块、黏性凝胶桶）生成在 1 号槽。
        // - 新浇筑出的 IPattern 金属铸模（如镐头铸模、煎锅铸模）始终会被匠魂移入 0 号槽！
        //   且当 consumeCast==false（如 GTNH 2.9.0 制作黄铜铸模！）时，匠魂还会把旧样件（如石镐头）
        //   交换到 1 号槽，即最终 0 号槽 == 新金属铸模，1 号槽 == 旧石头样件！
        // - FIX-021：必须同时等待 !faucetPouring 且稳定静止 >= 2 tick 后再提取 1 号槽成品，
        //   让 1 号槽成品自然阻挡 FaucetLogic 第 23 tick 动画归零时的 activateFaucet() 余波，
        //   彻底根除黏性凝胶桶（12 tick 极速凝固 < 23 tick 水龙头动画）被提前取走后水龙头把残余 16 mB glue 漏进空台面的 Bug！
        boolean outInSlot1 = slot1 != null && matchesExpectedOutput(slot1);
        boolean outInSlot0 = slot0 != null && matchesExpectedOutput(slot0)
                && (castSpec == null || !matchesSpec(slot0, castSpec));

        if (CastingSafetyPolicy.isReadyToExtractCastedOutput(
                hasTableLiquid, faucetPouring, outInSlot1 || outInSlot0, faucetIdleSettleTicks)) {
            resetPickup();
            // 后台冷却时别的台可能正在收同一种成品，轮到本台取件才记背包。
            invOutputCountBeforeExtract = -1;
            if (walkGoalActive) resetWalk();
            emptyPours = 0;
            waitTicks = 0;
            retryCount = 0;
            faucetIdleSettleTicks = 0;
            phase = Phase.CAST_EXTRACT_OUTPUT;
            return Status.RUNNING;
        }

        // 仅当金属液根本未流入浇筑台时才重试点击水龙头（一旦冶炼炉液体已被放出绝不重复点击！）
        if (!sawLiquidInTable && waitTicks > 25 && (curLiq == null || curLiq.amount <= 0)
                && !faucetPouring && !outInSlot1 && !outInSlot0) {
            if (++emptyPours > 4) {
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
        if (invOutputCountBeforeExtract < 0) {
            invOutputCountBeforeExtract = countOutputInInventory(mc);
            if (castSpec != null) invCastCountBeforeRetrieve = countSpecInInventory(mc, castSpec);
            pickupFeet = null;
            ignoredDrops.clear();
        } else if (pendingPickup != null && countOutputInInventory(mc) - invOutputCountBeforeExtract
                >= stage.recipe.primaryOutputCount) {
            if (walkGoalActive) resetWalk();
            // 背包可能早于台面更新。给旧画面短暂的同步时间，不能把刚收的成品再点一次。
            var table = mc.theWorld.getTileEntity(castingPos.x, castingPos.y, castingPos.z);
            if (table instanceof IInventory inv && pendingPickup.awaitingTableUpdate(inv)) return Status.RUNNING;
            phase = Phase.CAST_SETTLE_PICKUP;
            return tickCastSettlePickup(mc);
        }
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
            resetPickup();
            waitTicks = 0;
            phase = Phase.CAST_SETTLE_PICKUP;
            return Status.RUNNING;
        }

        // A new pattern is in slot 0, with its returned template in slot 1. TConstruct
        // always returns slot 1 first. Keep the original counts through both clicks.
        int nextSlot = slot1 != null ? 1 : 0;
        if (pendingExtractionSlot != nextSlot) {
            if (pendingExtractionSlot != -1 && (pendingExtractionSlot != 1 || nextSlot != 0 || !outInSlot0)) {
                failureReason = RtsI18n.zhEn("取件时浇铸台发生变化", "Casting table changed during pickup") + " @" + castingPos;
                return Status.FAILED;
            }
            resetPickup();
        }
        return requestTablePickup(mc, castingTe, inv, nextSlot);
    }

    private void resetPickup() {
        pendingExtractionSlot = -1;
        pendingPickup = null;
        pickupAttempts = 0;
    }

    private Status requestTablePickup(Minecraft mc, TileEntity table, IInventory inv, int slot) {
        ItemStack[] bag = mc.thePlayer.inventory.mainInventory;
        boolean room = CastingPickup.fits(bag, inv.getStackInSlot(slot));
        if (++waitTicks > CAST_RECEIPT_TIMEOUT) {
            failureReason = (room ? RtsI18n.zhEn("浇铸台未确认取件，请核对台面和背包", "Casting pickup not confirmed, check table and inventory")
                    : RtsI18n.zhEn("背包放不下浇铸台物品，请腾出空间", "Make room for the cast item"))
                    + " · " + stage.recipe.primaryOutput.displayName + " @" + castingPos;
            return Status.FAILED;
        }
        boolean idle = TinkersRecipeBridge.getCastingLiquid(table) == null
                && !TinkersRecipeBridge.isFaucetActive(mc.theWorld.getTileEntity(faucetPos.x, faucetPos.y, faucetPos.z));
        if (pendingPickup != null && (!pendingPickup.mayRetry(mc.getNetHandler(), inv, bag, idle)
                || pickupAttempts >= CastingPickup.MAX_ATTEMPTS)) return Status.RUNNING;
        if (!idle || !room || mc.thePlayer.inventory.getItemStack() != null) return Status.RUNNING;
        var hit = InputOverrideHandler.findReachableBlockHit(mc, castingPos);
        if (hit == null) return Status.RUNNING;
        if (pickupFeet == null) {
            pickupFeet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            for (var item : pickupDrops(mc)) ignoredDrops.add(item.getEntityId());
        }
        pendingPickup = new CastingPickup(mc.getNetHandler(), castingPos, hit.hit.sideHit, inv, bag);
        pendingExtractionSlot = slot;
        pickupAttempts++;
        com.gtnhrts.FailureLog.event("浇铸取件 @" + castingPos + " slot=" + slot + " attempt=" + pickupAttempts
                + " stack=" + inv.getStackInSlot(slot) + " before=" + invOutputCountBeforeExtract
                + " moldBefore=" + invCastCountBeforeRetrieve + " feet=" + pickupFeet);
        NavigationEngine.get().input().rightClickBlockNow(mc, hit);
        return Status.RUNNING;
    }

    public boolean awaitingCastingReceipt() {
        if (foreground != null) return foreground.awaitingCastingReceipt();
        return pendingPickup != null || phase == Phase.CAST_SETTLE_PICKUP
                || phase == Phase.CAST_RETRIEVE_CAST || phase == Phase.CAST_SETTLE_CAST_PICKUP;
    }

    // 暂停只释放同步窗口。保留浇铸台、已完成批次、点击状态和取件前的背包数量。
    public void pauseCastingReceipt(Minecraft mc) {
        if (foreground != null) {
            foreground.pauseCastingReceipt(mc);
            return;
        }
        closeReceiptRefresh(mc);
        receipt.restart();
        waitTicks = 0;
        walkGoalActive = false;
    }

    private void closeReceiptRefresh(Minecraft mc) {
        if (remoteRefresh != null) remoteRefresh.cancel();
        remoteRefresh = null;
        if (collectingDrop != null) NavigationEngine.get().cancel();
        collectingDrop = null;
        nextDropCheck = 0;
        if (receiptRefresh == null) return;
        receiptRefresh.cancel(mc);
        receiptRefresh = null;
    }

    @SuppressWarnings("unchecked")
    private List<EntityItem> pickupDrops(Minecraft mc) {
        return mc.theWorld.getEntitiesWithinAABB(EntityItem.class, CastingPickup.dropArea(castingPos, pickupFeet));
    }

    // 只靠近取件后新出现的同种掉落物。实体消失不算收货，仍以背包增量结账。
    private boolean collectTableDrop(Minecraft mc) {
        if (pickupFeet == null) return false;
        if (--nextDropCheck > 0) return collectingDrop != null;
        nextDropCheck = 5;
        for (var item : pickupDrops(mc)) {
            if (item.isDead || ignoredDrops.contains(item.getEntityId())) continue;
            var stack = item.getEntityItem();
            if (phase == Phase.CAST_SETTLE_PICKUP ? !matchesExpectedOutput(stack) : !matchesSpec(stack, castSpec)) continue;
            if (!CastingPickup.fits(mc.thePlayer.inventory.mainInventory, stack)) continue;
            var pos = new BlockPos3((int) Math.floor(item.posX), (int) Math.floor(item.posY), (int) Math.floor(item.posZ));
            var engine = NavigationEngine.get();
            if (mc.thePlayer.boundingBox.expand(1, 0.5, 1).intersectsWith(item.boundingBox)) {
                if (collectingDrop != null && engine.isBusy()) engine.cancel();
                collectingDrop = pos;
                return true;
            }
            if (pos.equals(collectingDrop) && engine.getState() == NavigationEngine.State.FAILED) {
                ignoredDrops.add(item.getEntityId());
                continue;
            }
            if (!pos.equals(collectingDrop) || !engine.isBusy()) {
                com.gtnhrts.FailureLog.event("浇铸取件拾取 " + stack + " @" + pos);
                collectingDrop = pos;
                var goal = Goals.pickup(pos, item.posX, item.posZ);
                if (goal.isInGoal(InputOverrideHandler.getPlayerFeet(mc.thePlayer))) goal = Goals.block(pos);
                engine.approach(goal, false, false);
            }
            return true;
        }
        if (collectingDrop != null) {
            NavigationEngine.get().cancel();
            collectingDrop = null;
        }
        return false;
    }

    // 只读核对，远程窗口未同步背包时才考虑冶炼炉。刷新本身不能证明收货。
    private Status verifyReceipt(Minecraft mc, String name, int before, int now, int expected) {
        boolean collecting = now - before < expected && receiptRefresh == null && remoteRefresh == null
                && collectTableDrop(mc);
        var result = receipt.tick(before, now, expected, !collecting && HeadlessContainerHelper.canReadDuringStep(mc, null));
        if (result == CastingReceipt.Result.RECEIVED || result == CastingReceipt.Result.REVIEW) {
            closeReceiptRefresh(mc);
            if (result == CastingReceipt.Result.RECEIVED) {
                com.gtnhrts.FailureLog.event("浇铸已收 " + name + " @" + castingPos + " bag=" + before + "→" + now);
                receipt.restart();
                resetPickup();
                return Status.DONE;
            }
            failureReason = RtsI18n.zhEn("浇铸取件未确认，请核对背包后继续", "Check casting delivery before resuming")
                    + " · " + name + " (" + before + " → " + now + ", +" + expected + ") @" + castingPos;
            return Status.FAILED;
        }
        if (collecting) return Status.RUNNING;
        boolean fallback = false;
        if (result == CastingReceipt.Result.REFRESH) {
            com.gtnhrts.FailureLog.event("核对浇铸取件 " + name + " @" + castingPos
                    + " before=" + before + " now=" + now + " expected=" + expected);
            remoteRefresh = RemoteMteGuiProbe.Read.forInventory(mc);
            fallback = remoteRefresh == null;
        }
        if (remoteRefresh != null) {
            if (remoteRefresh.pending(mc, null)) return Status.RUNNING;
            fallback = !remoteRefresh.inventorySynced();
            remoteRefresh = null;
        }
        if (fallback && HeadlessContainerHelper.canReadDuringStep(mc, null) && canRefreshReceipt(mc)) {
            receiptRefresh = new WalkAndOpenAction(smelteryPos,
                    RtsI18n.zhEn("核对浇铸取件", "Check casting delivery"), castingPos);
        }
        if (receiptRefresh != null && (!canRefreshReceipt(mc) || receiptRefresh.tick(mc) != Status.RUNNING)) {
            closeReceiptRefresh(mc);
        }
        return Status.RUNNING;
    }

    private boolean canRefreshReceipt(Minecraft mc) {
        if (smelteryPos == null || !StorageAccessConfig.get().isStationPermitted(smelteryPos, null)
                || !mc.theWorld.blockExists(smelteryPos.x, smelteryPos.y, smelteryPos.z)) return false;
        TileEntity controller = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
        return TinkersRecipeBridge.isValidSmeltery(controller);
    }

    private Status tickCastSettlePickup(Minecraft mc) {
        // The inventory and table can sync in either order. Count the entire batch once.
        int nowCount = countOutputInInventory(mc);
        Status verified = verifyReceipt(mc, stage.recipe.primaryOutput.displayName,
                invOutputCountBeforeExtract, nowCount, stage.recipe.primaryOutputCount);
        if (verified == Status.DONE) {
            batchesDone++;
            GtnhRtsMod.LOG.info("[SmelteryCast] Casted batch {}/{} of {} at {}",
                    batchesDone, targetCastBatches, stage.recipe.primaryOutput.displayName, station.displayName);
            if (batchesDone < targetCastBatches) {
                waitTicks = 0;
                phase = Phase.CAST_CHECK_FLUID;
                return Status.RUNNING;
            }
            // [FIX-015]：非最后一批流式浇铸切片保留铸模在台面上供后续波次复用，仅在常规模式或尾批切片结束时取回铸模
            if (castSpec != null && !consumeCast && !usingInstalledCast() && (!streamingCastSlice || retrieveCastOnSliceEnd)) {
                waitTicks = 0;
                retryCount = 0;
                phase = Phase.CAST_RETRIEVE_CAST;
                return Status.RUNNING;
            }
            return Status.DONE;
        }
        return verified;
    }

    private Status tickCastRetrieveCast(Minecraft mc) {
        if (countSpecInInventory(mc, castSpec) > invCastCountBeforeRetrieve) {
            if (walkGoalActive) resetWalk();
            phase = Phase.CAST_SETTLE_CAST_PICKUP;
            return tickCastSettleCastPickup(mc);
        }
        Status ws = walkUntilReachable(mc, castingPos, station.displayName);
        if (ws == Status.FAILED) return Status.FAILED;
        if (ws != Status.DONE) return Status.RUNNING;

        TileEntity castingTe = mc.theWorld.getTileEntity(castingPos.x, castingPos.y, castingPos.z);
        if (!(castingTe instanceof IInventory)) {
            failureReason = "取回铸模时找不到浇铸台 @" + castingPos;
            return Status.FAILED;
        }
        IInventory inv = (IInventory) castingTe;
        ItemStack slot0 = inv.getStackInSlot(0);
        if (slot0 == null || !matchesSpec(slot0, castSpec)) {
            waitTicks = 0;
            phase = Phase.CAST_SETTLE_CAST_PICKUP;
            return Status.RUNNING;
        }
        if (inv.getStackInSlot(1) != null) {
            failureReason = RtsI18n.zhEn("收模前浇铸台出现其他物品", "Table changed before cast retrieval") + " @" + castingPos;
            return Status.FAILED;
        }
        return requestTablePickup(mc, castingTe, inv, 0);
    }

    private Status tickCastSettleCastPickup(Minecraft mc) {
        return verifyReceipt(mc, castSpec.label, invCastCountBeforeRetrieve, countSpecInInventory(mc, castSpec), 1);
    }

    // ======================== 冶炼炉不兼容残液自动排空（FIX-032） ========================

    /** 检查目标冲突残液是否仍存在于冶炼炉中：若已排净则直接完成；若已在第 0 层底层则前往排液口抽取，否则先打开控制器切换底层流体。 */
    private Status tickDrainCheck(Minecraft mc) {
        if (smelteryPos == null || drainPos == null || castFluidName == null || castFluidName.isEmpty()) {
            failureReason = "Invalid Smeltery residual drain target @" + smelteryPos;
            return Status.FAILED;
        }
        TileEntity smelteryTe = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
        if (smelteryTe == null || !TinkersRecipeBridge.isValidSmeltery(smelteryTe)) {
            failureReason = "Smeltery @" + smelteryPos + " is not valid for residual drain";
            return Status.FAILED;
        }
        int availMb = TinkersRecipeBridge.getSmelteryFluidAmount(smelteryTe, castFluidName);
        if (availMb <= 0) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            resetWalk();
            return Status.DONE;
        }
        String bottom = TinkersRecipeBridge.getSmelteryBottomFluidName(smelteryTe);
        if (castFluidName.equalsIgnoreCase(bottom)) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            resetWalk();
            waitTicks = 0;
            phase = Phase.DRAIN_WALK_AND_CLICK;
            return Status.RUNNING;
        }
        waitTicks = 0;
        walkOpen = new WalkAndOpenAction(smelteryPos,
                com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.tic_smeltery", "Smeltery"),
                drainPos);
        phase = Phase.DRAIN_OPEN_SELECT;
        return Status.RUNNING;
    }

    /** 走到并打开冶炼炉控制器界面，发送原生 {@code SmelteryPacket} 将待抽空的冲突残液置顶为第 0 层活跃底层流体。 */
    private Status tickDrainOpenSelect(Minecraft mc) {
        if (walkOpen == null) {
            walkOpen = new WalkAndOpenAction(smelteryPos,
                    com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.tic_smeltery", "Smeltery"),
                    drainPos);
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
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                failureReason = "Unknown Forge fluid for Smeltery residual drain: " + castFluidName;
                return Status.FAILED;
            }
            int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
            TinkersRecipeBridge.sendSmelterySelectFluidPacket(
                    dimId, smelteryPos.x, smelteryPos.y, smelteryPos.z, f.getID());
            waitTicks = 0;
            phase = Phase.DRAIN_WAIT_REORDER;
        }
        return Status.RUNNING;
    }

    /** 等待服务端确认冲突残液已切换至冶炼炉第 0 层底层（15 tick 未生效时自动补发一次选液包）。 */
    private Status tickDrainWaitReorder(Minecraft mc) {
        waitTicks++;
        TileEntity smelteryTe = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
        if (TinkersRecipeBridge.getSmelteryFluidAmount(smelteryTe, castFluidName) <= 0) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            resetWalk();
            return Status.DONE;
        }
        String bottom = TinkersRecipeBridge.getSmelteryBottomFluidName(smelteryTe);
        if (castFluidName.equalsIgnoreCase(bottom)) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            GtnhRtsMod.LOG.info("[SmelteryDrain] Selected residual {} ({} mB) as bottom fluid in Smeltery@{}",
                    castFluidName, TinkersRecipeBridge.getSmelteryBottomFluidAmount(smelteryTe), smelteryPos);
            resetWalk();
            waitTicks = 0;
            phase = Phase.DRAIN_WALK_AND_CLICK;
            return Status.RUNNING;
        }
        if (waitTicks == 15) {
            Fluid f = FluidRegistry.getFluid(castFluidName);
            if (f != null) {
                int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
                TinkersRecipeBridge.sendSmelterySelectFluidPacket(
                        dimId, smelteryPos.x, smelteryPos.y, smelteryPos.z, f.getID());
            }
        }
        if (waitTicks > 50) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            failureReason = "Failed to select residual " + castFluidName + " as bottom fluid in Smeltery @"
                    + smelteryPos + " (bottom is " + bottom + ")";
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    /** 关闭容器界面、导航至关联排液口（{@code Seared Drain}）并切换手持空通用流体单元右键抽取底层残液。 */
    private Status tickDrainWalkAndClick(Minecraft mc) {
        if (HeadlessContainerHelper.isServerContainerOpen(mc)) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            return Status.RUNNING;
        }
        TileEntity smelteryTe = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
        int availMb = TinkersRecipeBridge.getSmelteryFluidAmount(smelteryTe, castFluidName);
        if (availMb <= 0) {
            resetWalk();
            return Status.DONE;
        }
        String bottom = TinkersRecipeBridge.getSmelteryBottomFluidName(smelteryTe);
        if (!castFluidName.equalsIgnoreCase(bottom)) {
            phase = Phase.DRAIN_CHECK;
            return Status.RUNNING;
        }
        int ufcSlot = findEmptyUniversalFluidCellSlot(mc);
        if (ufcSlot < 0) {
            if (drainCellsFilled > 0) {
                resetWalk();
                return Status.DONE;
            }
            failureReason = "No empty Universal Fluid Cell in inventory to drain residual " + castFluidName
                    + " from Smeltery @" + smelteryPos;
            return Status.FAILED;
        }
        ItemStack ufcStack = mc.thePlayer.inventory.mainInventory[ufcSlot];
        if (ufcStack != null && ufcStack.stackSize > 1 && countEmptyMainInventorySlots(mc) <= 0) {
            if (drainCellsFilled > 0) {
                resetWalk();
                return Status.DONE;
            }
            failureReason = "No free inventory slot to separate filled fluid cell while draining Smeltery @" + smelteryPos;
            return Status.FAILED;
        }

        Status ws = walkUntilReachable(mc, drainPos, "Seared Drain");
        if (ws == Status.FAILED) return Status.FAILED;
        if (ws != Status.DONE) return Status.RUNNING;

        if (ufcSlot >= 9) {
            int targetHotbar = 0;
            for (int i = 0; i < 9; i++) {
                if (mc.thePlayer.inventory.mainInventory[i] == null) {
                    targetHotbar = i;
                    break;
                }
            }
            HeadlessContainerHelper.swapMainInventoryToHotbar(mc, ufcSlot, targetHotbar);
            clickCooldown = 2;
            return Status.RUNNING;
        }
        if (mc.thePlayer.inventory.currentItem != ufcSlot) {
            mc.thePlayer.inventory.currentItem = ufcSlot;
            mc.playerController.updateController();
            clickCooldown = 2;
            return Status.RUNNING;
        }
        mc.playerController.updateController();

        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, drainPos);
        if (hit == null) {
            resetWalk();
            return Status.RUNNING;
        }
        drainBeforeMb = availMb;
        NavigationEngine.get().input().rightClickBlockNow(mc, hit);
        drainVerifyTicks = 0;
        phase = Phase.DRAIN_VERIFY;
        return Status.RUNNING;
    }

    /** 核验右键排液口后冶炼炉内目标残液毫桶数是否真实下降，直至残液归零或达到单趟单元抽取上限。 */
    private Status tickDrainVerify(Minecraft mc) {
        drainVerifyTicks++;
        TileEntity smelteryTe = mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z);
        int nowMb = TinkersRecipeBridge.getSmelteryFluidAmount(smelteryTe, castFluidName);
        if (nowMb < drainBeforeMb) {
            drainCellsFilled++;
            retryCount = 0;
            GtnhRtsMod.LOG.info("[SmelteryDrain] Drained {} mB residual {} from Smeltery@{} via Seared Drain@{} (remaining={} mB)",
                    drainBeforeMb - nowMb, castFluidName, smelteryPos, drainPos, nowMb);
            if (nowMb <= 0 || drainCellsFilled >= 4) {
                resetWalk();
                return Status.DONE;
            }
            waitTicks = 0;
            phase = Phase.DRAIN_CHECK;
            return Status.RUNNING;
        }
        if (drainVerifyTicks < 10) {
            return Status.RUNNING;
        }
        retryCount++;
        if (retryCount >= 6) {
            resetWalk();
            failureReason = "Failed to drain residual " + castFluidName + " (" + nowMb
                    + " mB) from Smeltery @" + smelteryPos + " via Seared Drain @" + drainPos;
            return Status.FAILED;
        }
        clickCooldown = 2;
        phase = Phase.DRAIN_CHECK;
        return Status.RUNNING;
    }

    /** 在玩家主背包中查找装液量为 0 的空通用流体单元（或其它可部分装填流体容器）槽位索引。 */
    private static int findEmptyUniversalFluidCellSlot(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return -1;
        ItemStack[] main = mc.thePlayer.inventory.mainInventory;
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(main.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = main[i];
            if (st != null && st.stackSize > 0
                    && FluidCarrierChoice.enabled(st)
                    && !ItemKeyAdapter.isDedicatedFluidComponentStack(st)
                    && ItemKeyAdapter.isPartialFluidContainer(st)) {
                FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
                if (fs == null || fs.amount <= 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** 统计玩家主背包（36 格标准范围）中的空闲槽位数，确保成叠空流体单元灌装分离时有空槽可落。 */
    private static int countEmptyMainInventorySlots(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return 0;
        ItemStack[] main = mc.thePlayer.inventory.mainInventory;
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(main.length);
        int empty = 0;
        for (int i = 0; i < scanLen; i++) {
            if (main[i] == null) empty++;
        }
        return empty;
    }

    // ======================== 寻路导航与合法背包辅助方法 ========================

    private void resetWalk() {
        walkGoalActive = false;
        walkTriedAdjacent = false;
        currentWalkTarget = null;
        NavigationEngine.get().cancel();
    }

    private Status walkUntilReachable(Minecraft mc, BlockPos3 target, String label) {
        if (InputOverrideHandler.findReachableBlockHit(mc, target) != null) {
            if (walkGoalActive) {
                NavigationEngine.get().cancel();
                walkGoalActive = false;
            }
            return Status.DONE;
        }
        if (!walkGoalActive || !target.equals(currentWalkTarget)) {
            currentWalkTarget = target;
            walkGoalActive = true;
            walkTriedAdjacent = false;
            NavigationEngine.get().setGoalAndPath(new Goals.GoalGetToBlock(target));
            return Status.RUNNING;
        }
        NavigationEngine.State st = NavigationEngine.get().getState();
        if (st == NavigationEngine.State.ARRIVED) {
            if (InputOverrideHandler.findReachableBlockHit(mc, target) != null) {
                walkGoalActive = false;
                return Status.DONE;
            }
            if (!walkTriedAdjacent) {
                walkTriedAdjacent = true;
                NavigationEngine.get().setGoalAndPath(new Goals.GoalAdjacentBlock(target));
                return Status.RUNNING;
            }
            failureReason = "Arrived near " + label + " @" + target + " but block face is obstructed";
            return Status.FAILED;
        }
        if (st == NavigationEngine.State.FAILED) {
            failureReason = "Cannot path to " + label + " @" + target + ": "
                    + NavigationEngine.get().getLastFailureReason();
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    private boolean rightClickWorldBlock(Minecraft mc, BlockPos3 target) {
        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, target);
        if (hit == null) {
            resetWalk();
            if (phase == Phase.CAST_PREPARE_TABLE) phase = Phase.CAST_WALK_TO_TABLE;
            return false;
        }
        return NavigationEngine.get().input().rightClickBlockNow(mc, hit);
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
                // Let the inventory transaction settle before using the held item in the world.
                HeadlessContainerHelper.swapMainInventoryToHotbar(mc, i, targetHotbar);
                return false;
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
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (st != null && matchesExpectedOutput(st)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    /** 检查玩家主背包中是否已持有匹配 {@code key} 的物品栈。 */
    private static boolean hasItemKeyInInventory(Minecraft mc, ItemKey key) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null || key == null) return false;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, key)) {
                return true;
            }
        }
        return false;
    }

    private static int countSpecInInventory(Minecraft mc, IngredientSpec spec) {
        int sum = 0;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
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
            if (ProductionInventory.usable(s.getStack()) > 0 && matchesSpec(s.getStack(), spec)) {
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
        if (foreground != null && foreground.awaitingCastingReceipt()) return foreground.getStatusText();
        if (collectingDrop != null) return RtsI18n.zhEn("拾取浇铸掉落物", "Collecting a casting drop");
        if (phase == Phase.CAST_SETTLE_PICKUP || phase == Phase.CAST_SETTLE_CAST_PICKUP)
            return RtsI18n.zhEn("核对浇铸取件", "Checking casting delivery") + " · "
                    + (phase == Phase.CAST_SETTLE_PICKUP ? stage.recipe.primaryOutput.displayName : castSpec.label);
        // [FIX-032]：纯残液自动抽空模式下展示专门的排空状态提示文本
        if (residualDrainOnly) {
            return RtsI18n.zhEn(
                    "抽空冶炼炉不兼容残液 -> " + castFluidName,
                    "Draining Smeltery Residual -> " + castFluidName);
        }
        RecipeStep.Kind k = stage.recipe.kind;
        if (k == RecipeStep.Kind.TIC_SMELTERY_MELT) {
            return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.smeltery_melt",
                    "Smeltery Melt -> %s (%d/%d)", stage.recipe.primaryOutput.displayName, itemsLoadedTotal, stage.batches);
        }
        if (k == RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
            return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.smeltery_alloy",
                    "Smeltery Alloy -> %s", stage.recipe.primaryOutput.displayName);
        }
        String name = tables.size() > 1 ? station.displayName + " ×" + tables.size() : station.displayName;
        return name + " -> " + stage.recipe.primaryOutput.displayName
                + " (" + batchesDone + "/" + targetCastBatches + ")";
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        closeReceiptRefresh(mc);
        if (foreground != null) foreground.cancel(mc);
        if (walkOpen != null) {
            walkOpen.cancel(mc);
            walkOpen = null;
        }
        // 取消动作时同步终止正在进行的阻塞浇筑台拆装自愈子步骤
        if (clogMineStep != null) {
            clogMineStep.cancel(mc);
            clogMineStep = null;
        }
        if (clogReplaceStep != null) {
            clogReplaceStep.cancel(mc);
            clogReplaceStep = null;
        }
        NavigationEngine.get().cancel();
        HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
