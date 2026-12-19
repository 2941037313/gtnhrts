package com.gtnhrts.production.execution.actions;

import com.gtnhrts.world.StorageAccessConfig;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.CutCornersFurnaceTiming;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.MachineCleanupHelper;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.execution.gui.GtCircuitHelper;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 按以下三种模式之一执行单方块机器工序（GT5u 单方块机器或原版熔炉）：
 * <ul>
 *   <li>{@link Mode#LOAD_ONLY}：走过去 -> 打开界面 -> 配置虚拟编程电路 -> 装入模具/催化剂/物品/流体/燃料 -> 立即关窗离开，以便玩家并行操作其他机器！</li>
 *   <li>{@link Mode#COLLECT_OR_TOPUP}：折返走回 -> 打开界面 -> 收取已加工产物 -> 必要时补投剩余输入 -> 工序彻底完成后收回模具并清理残留流体槽 -> 关窗！</li>
 *   <li>{@link Mode#FULL}：面向极快配方（&lt;= 40 tick）的单次原地等待直通模式。</li>
 * </ul>
 */
public final class MachineProcessAction implements IExecutionStep {
    public enum Mode {
        FULL,
        LOAD_ONLY,
        COLLECT_OR_TOPUP
    }

    /**
     * 可无头测试的纯 Java 原版熔炉燃料热值计算器（零 Minecraft 导入）。
     * 精确适配 GTNH 削弱后的木板/木制品燃烧时间（例如木板仅烧 75 tick，绝不强行按 >= 100 截断），
     * 并综合扣除炉内当前剩余燃烧 tick 数与燃料槽中已有燃料量。
     */
    public static final class FurnaceFuelLogic {
        private FurnaceFuelLogic() {}

        public static int computeNeededBurnTicks(int remainingItems) {
            return computeDeficitBurnTicks(remainingItems, 0, 0, 0);
        }

        public static int computeDeficitBurnTicks(int remainingItems,
                                                  int activeBurnTicks,
                                                  int loadedFuelCount,
                                                  int loadedFuelBurnPerItem) {
            return computeDeficitBurnTicks(remainingItems, CutCornersFurnaceTiming.VANILLA_TICKS,
                    activeBurnTicks, loadedFuelCount, loadedFuelBurnPerItem);
        }

        public static int computeDeficitBurnTicks(int batches, int ticksPerBatch, int activeBurnTicks,
                                                  int loadedFuelCount, int loadedFuelBurnPerItem) {
            long needed = (long) Math.max(0, batches) * Math.max(1, ticksPerBatch);
            long covered = Math.max(0L, activeBurnTicks)
                    + (long) Math.max(0, loadedFuelCount) * Math.max(0, loadedFuelBurnPerItem);
            return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, needed - covered));
        }

        public static int computeFuelItemsToLoad(int deficitBurnTicks,
                                                 int burnPerItem,
                                                 int maxAvailableInSlot,
                                                 int maxFitInFuelSlot) {
            if (deficitBurnTicks <= 0 || burnPerItem <= 0 || maxAvailableInSlot <= 0 || maxFitInFuelSlot <= 0) {
                return 0;
            }
            int itemsNeeded = 1 + (deficitBurnTicks - 1) / burnPerItem;
            return Math.min(itemsNeeded, Math.min(maxAvailableInSlot, maxFitInFuelSlot));
        }
    }

    /**
     * 可无头测试的纯 Java 固体输入补料计算辅助类（零 Minecraft 导入）。
     * 即便机器已无空闲输入槽，也允许向未满的同种物品组（{@code stackSize < maxStackSize}）补齐堆叠
     * （例如向压缩机或合金炉装填 72 个金属锭时，可在剩余 1 个锭的半满槽上继续补满）！
     */
    public static final class InputTopUpLogic {
        public static boolean canDiscardWindowClicks(boolean queued, boolean trackedInputOrDrain,
                                                     boolean collectingSolidOutput) {
            return !queued || trackedInputOrDrain || collectingSolidOutput;
        }

        public static boolean matchesReopenedTransfer(int spent, int gained, int available) {
            return spent >= 0 && spent <= available && gained == spent;
        }

        // 同一批的容器和背包可能分几次同步。-1 表示继续等，0 才表示没有观察到投料。
        public static int confirmedPour(int sentMb, int carriedBefore, int carriedNow, int ticksLeft) {
            int spent = Math.min(sentMb, Math.max(0, carriedBefore - carriedNow));
            return spent < sentMb && ticksLeft > 0 ? -1 : spent;
        }

        private InputTopUpLogic() {}

        public static boolean hasPartialStackSpace(int currentStackSize, int maxStackSize) {
            return currentStackSize > 0 && maxStackSize > 1 && currentStackSize < maxStackSize;
        }

        public static boolean canUseEmptyInputSlot(int emptySlotCount,
                                                   boolean alreadyPresentInMachine,
                                                   int reserveEmptyForOtherTypes) {
            if (emptySlotCount <= 0) return false;
            if (alreadyPresentInMachine && emptySlotCount <= Math.max(0, reserveEmptyForOtherTypes)) {
                return false;
            }
            return true;
        }

        public static boolean canInsertSolidInput(int remainingNeed,
                                                  boolean hasMatchingPartialSlot,
                                                  int emptySlotCount,
                                                  boolean alreadyPresentInMachine,
                                                  int reserveEmptyForOtherTypes) {
            if (remainingNeed <= 0) return false;
            if (hasMatchingPartialSlot) return true;
            return canUseEmptyInputSlot(emptySlotCount, alreadyPresentInMachine, reserveEmptyForOtherTypes);
        }

        /**
         * [FIX-028]：当单方块/多方块机器正处于高速加工运行态（第 0 号半满输入槽数量随服务端 tick 实时扣减跳变），
         * 且机器尚有富余空闲输入槽（如 2 槽基础卷板机/线材轧机、6 槽组装机或输入总线）时：
         * 若半满槽剩余空间不足以留出 2 个安全余量容纳本轮移动（或已接近满叠 {@code >= maxStackSize - 4}），
         * 优先将第 2 组原料直接放入全新的空闲输入槽，从根源上消除客户端/服务端 64 满叠槽位竞态导致的光标尾数回退！
         */
        public static boolean shouldPreferEmptySlotOverActivePartial(boolean machineActivelyWorking,
                                                                     int partialStackSize,
                                                                     int maxStackSize,
                                                                     int neededCount,
                                                                     int emptySlotCount,
                                                                     boolean alreadyPresentInMachine,
                                                                     int reserveEmptyForOtherTypes) {
            if (!machineActivelyWorking || maxStackSize <= 1) return false;
            if (!canUseEmptyInputSlot(emptySlotCount, alreadyPresentInMachine, reserveEmptyForOtherTypes)) {
                return false;
            }
            int freeInPartial = Math.max(0, maxStackSize - partialStackSize);
            int singleSlotWant = Math.min(Math.max(1, neededCount), maxStackSize);
            return partialStackSize >= maxStackSize - 4 || freeInPartial < singleSlotWant + 2;
        }

        /**
         * [FIX-028]：单槽/运行中半满槽安全补投批量控制策略：
         * <ul>
         *   <li>空闲机器或空输入槽（{@code currentSlotCount <= 0}）：允许直接装满至 {@code maxStackSize}；</li>
         *   <li>机器高速运转且目标槽已有半满堆叠（如 1 槽基础研磨机连跑 15 组 {@code 960x 粉碎的红石矿石}）：
         *       预留 2 个反溢出安全缓冲（装填上限 {@code 62/64}），彻底消除客户端/服务端 1-tick {@code S2F} 同步偏差触顶 {@code 64/64}
         *       触发 {@code S32(accepted=false)} 容器锁死与碎包回滚；并且仅在单次可补投 {@code >= 16} 个、
         *       或可一次性投完剩余总需求（{@code candidate == loadLimit}）、或可整格清空玩家零头槽（{@code candidate == srcStackSize && safeSpace >= 8}）
         *       时才执行补投，杜绝每 0.2 秒 {@code 1x/2x/5x} 高频右键碎包轰炸。</li>
         * </ul>
         */
        public static int computeActivePartialTopUpAmount(boolean machineActivelyWorking,
                                                          int currentSlotCount,
                                                          int maxStackSize,
                                                          int loadLimit,
                                                          int srcStackSize) {
            if (loadLimit <= 0 || srcStackSize <= 0 || maxStackSize <= 0) {
                return 0;
            }
            int rawSpace = maxStackSize - Math.max(0, currentSlotCount);
            if (rawSpace <= 0) {
                return 0;
            }
            if (!machineActivelyWorking || currentSlotCount <= 0 || maxStackSize < 16) {
                return Math.min(loadLimit, Math.min(srcStackSize, rawSpace));
            }
            int safeSpace = rawSpace - 2;
            if (safeSpace <= 0) {
                return 0;
            }
            int candidate = Math.min(loadLimit, Math.min(srcStackSize, safeSpace));
            if (candidate <= 0) {
                return 0;
            }
            if (candidate >= 16 || candidate == loadLimit || (candidate == srcStackSize && safeSpace >= 8)) {
                return candidate;
            }
            return 0;
        }

        /**
         * [FIX-028]：在 {@code GuiClickDriver} 点击序列、{@code ensureCursorEmpty} 以及 3-tick Netty 服务端同步完全落定后，
         * 根据「玩家背包 + 鼠标光标」真实减少量核算实际进入机器输入槽的数量（替代原先未等点击完成便乐观预扣 {@code toMove} 的脆弱假设）。
         */
        public static int computeVerifiedSolidLoadedDelta(int playerInvPlusCursorBefore,
                                                          int playerInvPlusCursorAfter,
                                                          int requestedMoveCount) {
            if (requestedMoveCount <= 0) return 0;
            int delta = playerInvPlusCursorBefore - playerInvPlusCursorAfter;
            if (delta <= 0) return 0;
            return Math.min(requestedMoveCount, delta);
        }
    }

    /**
     * [FIX-029 / BUG-029]：零 Minecraft 依赖的输出流体槽满且缺乏空流体单元时的防死循环门限与剩余流体核算策略。
     */
    public static final class OutputFluidWaitPolicy {
        /** 输出流体槽已满但无可用空单元时允许连续零进展重试访问的最大次数。 */
        public static final int MAX_WAITING_FOR_CELLS_VISITS = 3;

        private OutputFluidWaitPolicy() {}

        /** 判断停机且输出流体槽待排空的机器是否已达到空流体单元缺失快速失败阈值（触发上层自动重规划补做空单元）。 */
        public static boolean shouldFailWaitingForEmptyCells(boolean sawOutputFluidWaitingForCells,
                                                             boolean machineActive,
                                                             int visitCollected,
                                                             boolean loadedAnythingThisVisit,
                                                             boolean drainedAnyFluidThisVisit,
                                                             int consecutiveWaitingForCellsVisits) {
            if (!sawOutputFluidWaitingForCells || machineActive) {
                return false;
            }
            if (visitCollected > 0 || loadedAnythingThisVisit || drainedAnyFluidThisVisit) {
                return false;
            }
            return consecutiveWaitingForCellsVisits >= MAX_WAITING_FOR_CELLS_VISITS;
        }

        /** 计算当前工序尚未产出的主流体或剩余批次副产物流体总毫桶数，以精确预备排液所需的空单元数量。 */
        public static long computeRemainingStageOutputFluidMb(boolean primaryIsFluid,
                                                              int expectedPrimaryCount,
                                                              int collectedPrimaryCount,
                                                              int totalBatches,
                                                              int byproductFluidPerBatchMb) {
            if (primaryIsFluid) {
                return Math.max(0L, (long) expectedPrimaryCount - Math.max(0, collectedPrimaryCount));
            }
            if (byproductFluidPerBatchMb <= 0 || totalBatches <= 0) {
                return 0L;
            }
            int perBatchPrimary = expectedPrimaryCount > 0
                    ? Math.max(1, expectedPrimaryCount / totalBatches)
                    : 1;
            int doneBatches = Math.min(totalBatches, Math.max(0, collectedPrimaryCount) / perBatchPrimary);
            int remBatches = Math.max(1, totalBatches - doneBatches);
            return (long) remBatches * byproductFluidPerBatchMb;
        }
    }

    /**
     * [FIX-035 / BUG-036]：机器/多方块工序输入与主产物重合时的净产出增量守恒策略（零 Minecraft 类依赖）：
     * <ul>
     *   <li>当主产物为流体（如流体装罐机退罐 {@code 3x 氢氯酸单元 -> 3000L hydrochloricacid_gt5u + 3x 空单元}）时，
     *       {@code countTargetInPlayerInv} 会把玩家背包内尚未装机的满流体单元一并计入 {@code initialTargetCount}（{@code 3000L}）；</li>
     *   <li>一旦将这 {@code 3x 氢氯酸单元} 移入机器输入槽（或倒入同种流体 / 投入与主产物同键的固体原料），
     *       它们贡献的 {@code targetUnitsLoadedAsInputThisVisit}（{@code 3000L}）属于被消耗的配方输入而非产物损耗，
     *       因此真实净基准必须修正为 {@code effectiveBaseline = initialTargetCount - targetUnitsLoadedAsInputThisVisit}，
     *       从而在抽出 {@code 3000L} 至通用流体单元后精确测得 {@code visitDelta = 3000 - (3000 - 3000) = 3000L}，彻底根除退罐 0 增量卡死！</li>
     * </ul>
     */
    public static final class TargetDeltaPolicy {
        private TargetDeltaPolicy() {}

        /** 计算扣除本次作为输入装入机器的同目标单位后的有效初始背包基准量。 */
        public static int computeEffectiveInitialBaseline(int initialTargetCount, int targetUnitsLoadedAsInputThisVisit) {
            return initialTargetCount - Math.max(0, targetUnitsLoadedAsInputThisVisit);
        }

        /** 根据当前背包目标总量、初始基准量与本次作为输入消耗掉的同目标单位量，核算本次访问的真实净收集增量。 */
        public static int computeVisitCollectedDelta(int currentTargetInInv,
                                                     int initialTargetCount,
                                                     int targetUnitsLoadedAsInputThisVisit) {
            if (initialTargetCount < 0) {
                return 0;
            }
            long effectiveBaseline = (long) initialTargetCount - Math.max(0L, (long) targetUnitsLoadedAsInputThisVisit);
            long delta = (long) currentTargetInInv - effectiveBaseline;
            if (delta <= 0L) {
                return 0;
            }
            return (int) Math.min((long) Integer.MAX_VALUE, delta);
        }

        /** 计算装入机器固体输入槽的一批原料栈中包含多少与主产物等价的目标单位（如退罐工序装入的满流体单元所含目标流体毫桶数）。 */
        public static int computeTargetUnitsInLoadedSolidInput(boolean targetIsFluid,
                                                               String targetFluidName,
                                                               String inputContainedFluidName,
                                                               int inputPerItemFluidMb,
                                                               boolean inputMatchesSolidTarget,
                                                               int loadedItemCount) {
            if (loadedItemCount <= 0) {
                return 0;
            }
            if (targetIsFluid) {
                if (targetFluidName != null && inputContainedFluidName != null
                        && inputPerItemFluidMb > 0
                        && targetFluidName.equalsIgnoreCase(inputContainedFluidName)) {
                    long total = (long) loadedItemCount * (long) inputPerItemFluidMb;
                    return (int) Math.min((long) Integer.MAX_VALUE, total);
                }
                return 0;
            }
            return inputMatchesSolidTarget ? loadedItemCount : 0;
        }

        /**
         * [FIX-060 / DOT-CANNER-ETHANOL]：当工序主产物为固体满流体容器（如 {@code 乙醇单元 @30706}、{@code 二氧化硫单元 @30651}），
         * 且倾倒流体输入时恰好消耗了玩家背包内前道排液生成的同款满流体单元时，计算本次倾倒减少的同目标固体件数并补入基准偏移。
         */
        public static int computeConsumedSolidTargetOnFluidPour(boolean targetIsSolid,
                                                                int solidTargetBeforePour,
                                                                int solidTargetAfterPour) {
            if (!targetIsSolid || solidTargetBeforePour < 0 || solidTargetAfterPour < 0) {
                return 0;
            }
            return Math.max(0, solidTargetBeforePour - solidTargetAfterPour);
        }
    }

    /**
     * [FIX-035 / BUG-036]：核算装入机器输入槽的实体物品栈 {@code inputStack}（共 {@code loadedItemCount} 件）中
     * 含有的主产物 {@code primaryOutput} 等价数量（流体毫桶数或同名固体件数），用于修正退罐/循环配方的净产出基准。
     */
    public static int computeTargetUnitsContainedInInputStack(ItemStack inputStack,
                                                              ItemKey primaryOutput,
                                                              int loadedItemCount) {
        if (inputStack == null || primaryOutput == null || loadedItemCount <= 0) {
            return 0;
        }
        if (primaryOutput.isFluid()) {
            FluidStack fs = ItemKeyAdapter.getContainedFluid(inputStack);
            String containedName = (fs != null && fs.getFluid() != null) ? fs.getFluid().getName() : null;
            int perItemMb = (fs != null && fs.amount > 0) ? fs.amount : 0;
            return TargetDeltaPolicy.computeTargetUnitsInLoadedSolidInput(
                    true, primaryOutput.getFluidName(), containedName, perItemMb, false, loadedItemCount);
        }
        if (primaryOutput.isSmelteryFluid()) {
            return 0;
        }
        boolean matchesSolid = ItemKeyAdapter.stackMatches(inputStack, primaryOutput);
        return TargetDeltaPolicy.computeTargetUnitsInLoadedSolidInput(
                false, null, null, 0, matchesSolid, loadedItemCount);
    }

    /**
     * 纯 Java 无头可测的未注册产线普通 GT 单方块开启物品自动输出（{@code mItemTransfer}）时的相邻输出箱衔接提取与窗口守卫策略（FIX-070）。
     */
    public static final class AutoOutputHarvestPolicy {
        private AutoOutputHarvestPolicy() {}

        /**
         * 判断给定状态机阶段是否要求当前打开的服务端窗口必须为机器自身的 {@code machineWindow}（如 GT {@code ModularContainer}）。
         * {@code WALK_AND_OPEN}、{@code AUTO_OUTPUT_CHEST_OPEN}、{@code AUTO_OUTPUT_CHEST_COLLECT}（打开的是相邻 {@code ContainerChest} 等箱子容器）
         * 与 {@code CLOSING} 阶段严禁触发机器窗口丢失重开拦截！
         */
        public static boolean requiresOpenMachineWindow(String phaseName) {
            if (phaseName == null || phaseName.isEmpty()) return false;
            return !"WALK_AND_OPEN".equals(phaseName)
                    && !"AUTO_OUTPUT_CHEST_OPEN".equals(phaseName)
                    && !"AUTO_OUTPUT_CHEST_COLLECT".equals(phaseName)
                    && !"CLOSING".equals(phaseName);
        }

        public static boolean shouldHarvestAdjacentAutoOutputChest(boolean hasAdjacentAutoOutputChest,
                                                                   boolean primaryOutputIsFluid,
                                                                   boolean machineCurrentlyActive,
                                                                   int collectedSoFar,
                                                                   int expectedTotal,
                                                                   boolean anyOutputInMachineSlots,
                                                                   boolean loadedOnce,
                                                                   boolean alreadyTriedThisVisit) {
            return hasAdjacentAutoOutputChest
                    && !primaryOutputIsFluid
                    && !machineCurrentlyActive
                    && collectedSoFar < expectedTotal
                    && !anyOutputInMachineSlots
                    && loadedOnce
                    && !alreadyTriedThisVisit;
        }

        /**
         * 判断从紧贴输出缓存箱收完产物关闭箱子后，是否需要重新打开原机器容器：
         * <ul>
         *   <li>若工序已达标完工且机器内仍留有本次装入的非消耗透镜/模具/催化剂（如电子激发处理器内的透镜），必须重开机器转入 {@code RETRIEVE_AND_CLEANUP} 取回模具；</li>
         *   <li>若处于 {@code Mode.FULL} 原地直通模式且尚未完工，但仍有待补投原料、机内残余输入或已装催化剂，则重开机器回到 {@code WAIT_AND_COLLECT}；</li>
         *   <li>其余情形（无催化剂且已完工，或异步 {@code Mode.COLLECT_OR_TOPUP} 未完工轮询）直接进入 {@code CLOSING} 干净收尾。</li>
         * </ul>
         */
        public static boolean shouldReopenMachineAfterAutoOutputHarvest(boolean isComplete,
                                                                        boolean isFullMode,
                                                                        boolean hasRemainingInputs,
                                                                        boolean lastInputSlotsNonEmpty,
                                                                        boolean hasLoadedCatalysts) {
            if (isComplete) {
                return hasLoadedCatalysts;
            }
            return isFullMode && (hasRemainingInputs || lastInputSlotsNonEmpty || hasLoadedCatalysts);
        }

        /** 计算从自动输出箱折返重开机器后应恢复进入的目标阶段名。 */
        public static String resolveResumePhaseAfterAutoOutputHarvest(boolean isComplete) {
            return isComplete ? "RETRIEVE_AND_CLEANUP" : "WAIT_AND_COLLECT";
        }
    }

    private enum Phase {
        WALK_AND_OPEN,
        CONFIGURE_CIRCUIT,
        INSERT_INPUTS,
        WAIT_AND_COLLECT,
        AUTO_OUTPUT_CHEST_OPEN,
        AUTO_OUTPUT_CHEST_COLLECT,
        RETRIEVE_AND_CLEANUP,
        CLOSING
    }

    private final ActiveMachineRun run;
    private final ProductionPlan.PlannedStage stage;
    private final WorldStation station;
    private final Mode mode;
    private final boolean allowLeaveEarly;
    private final Map<ItemKey, Integer> protectedIngredients;
    private BlockPos3 nextTargetHint;
    private WalkAndOpenAction walkAction;
    private final GuiClickDriver clicker = new GuiClickDriver();

    private Phase phase = Phase.WALK_AND_OPEN;
    private Container machineWindow;
    private Phase resumePhase;
    private final WindowRecovery windowRecovery = new WindowRecovery();
    private int windowChangeTicks;
    private int reopenedInputSyncTicks;
    private boolean collectingSolidOutput;
    private int initialTargetCount = -1;
    /** [FIX-035]：本次访问中作为配方输入装入机器的、与主产物同流体或同物品键的等效目标单位数。 */
    private int targetUnitsLoadedAsInputThisVisit;
    private int visitCollected;
    private boolean loadedAnythingThisVisit;
    /** [FIX-029]：本次访问中是否已成功从机器输出流体槽抽出过任意流体（用于区分有效排液进展与空单元缺失停滞）。 */
    private boolean drainedAnyFluidThisVisit;
    private boolean triedTopUpThisVisit;
    private boolean triedFuelThisVisit;
    private final FurnaceWindow.Refresh furnaceRefresh = new FurnaceWindow.Refresh();
    private int collectSettleTicks;
    private int inlineWaitTicks;
    private int idleGraceTicks;
    private int totalWaitTicks;
    private int ticksSinceProgress;
    private int circuitSettleTicks;
    private int circuitAttempts;
    private int circuitReopenRetries;
    private boolean loggedOpen;
    private int outputShiftAttempts;
    /** [FIX-065]：上一次执行 Shift 收取的机器输出槽编号，确保不同输出槽独立计数而不跨槽误触发精确搬移。 */
    private int lastOutputShiftSlotNumber = -1;
    /** [FIX-065]：最近一次开窗检查时机器固体输入槽是否仍存有非催化剂原料。 */
    private boolean lastObservedInputSlotsNonEmpty;
    /** [FIX-065]：最近一次开窗检查时机器是否仍处于加工激活态。 */
    private boolean lastObservedMachineActive;
    /** [FIX-070]：本次访问是否已衔接检查过机器自动输出紧贴的输出缓存箱。 */
    private boolean triedAdjacentAutoOutputThisVisit;
    private BlockPos3 autoOutputChestPos;
    private WalkAndOpenAction autoOutputWalkAction;
    private Container autoOutputChestWindow;
    private int autoOutputSyncTicks;
    private int cleanupDrainAttempts;
    private int missingInputSyncTicks;
    // [FIX-028]：固体原料装机后的 3-tick 服务端同步核验事务状态（按真实减少量扣减 remainingItemsToLoad，杜绝乐观预扣丢料）
    private Map.Entry<ItemKey, Integer> pendingSolidInputEntry;
    private ItemKey pendingSolidInputKey;
    private ItemStack pendingSolidSampleStack;
    private int pendingSolidRequested;
    private int pendingSolidHoldBack;
    private int pendingSolidInvBefore;
    private int pendingSolidSlot, pendingSolidSlotBefore;
    private int pendingFluidTankBefore;
    private int pendingSolidSettleTicks;
    private int solidZeroMoveAttempts;

    // 带精确增量核验的挂起流体槽点击事务（同时覆盖倾倒输入与抽取输出）
    private FluidSlotSyncHandler pendingFluidTank;
    private boolean pendingFluidBatch;
    private int pendingFluidBurstClicks = 1;
    private int fluidStepDelay;
    private int fluidCursorWait;
    private Map.Entry<ItemKey, Integer> pendingFluidInputEntry;
    private String pendingFluidInputName;
    private int pendingFluidInvBefore;
    private static final int FLUID_SYNC_TICKS = 12;
    private int pendingPourSentMb;
    private int pendingPourSyncTicks;
    private long lastPourCursorMb;
    private int missingFluidSyncTicks;
    /** [FIX-060]：开始流体输入倾倒前玩家背包（含光标）持有的固体主产物总件数，用于核算倾倒消耗的同目标满单元。 */
    private int pendingFluidTargetSolidBefore = -1;
    private FluidSlotSyncHandler pendingDrainTank;
    private String pendingDrainFluidName;
    private int pendingDrainBeforeMb;
    private int drainZeroAttempts;
    private boolean sawOutputFluidWaitingForCells;
    private boolean fluidTankFullThisPass;
    private final java.util.Set<String> creditedInitialTankFluids = new java.util.HashSet<>();
    /** [FIX-034]：本轮流式装填访问中手头已投完的固体原料键集合（跳过已投完项以继续装填同一配方的其他输入）。 */
    private final java.util.Set<ItemKey> exhaustedSolidInputsThisVisit = new java.util.HashSet<>();
    private String failureReason = "";

    /**
     * 纯 Java 可无头测试的多输出槽产物安全收取策略（FIX-065 / BUG-065 / BUG-055）：
     * <ul>
     *   <li>按具体输出槽编号独立统计连续 Shift 点击次数，彻底根除 6 槽离心机/3 槽热力离心机因前两个副产槽累加满 2 次
     *       而导致主产物槽首次收取就被迫走左键拿起整叠 {@code enqueueMoveExact} 的跨槽串扰；</li>
     *   <li>回退走 {@code enqueueMoveExact} 时严格按目标玩家槽的真实剩余堆叠空间截断搬移件数，绝不把整叠产物砸向仅剩 2 格余量的半满槽，
     *       从而彻底杜绝溢出余量滞留在鼠标光标上在关窗瞬间漏计（如方钠石粉 {@code 6/24} 漏记 18 个、冰晶石 {@code 711/720} 漏记 9 个）！</li>
     * </ul>
     */
    public static final class OutputCollectionPolicy {
        private OutputCollectionPolicy() {}

        public static int updatePerSlotShiftAttempts(int previousSlotNumber,
                                                     int currentSlotNumber,
                                                     int previousAttempts) {
            return previousSlotNumber == currentSlotNumber ? (previousAttempts + 1) : 1;
        }

        public static int computeSafeExactMoveAmount(int outputStackSize,
                                                     boolean dstHasStack,
                                                     int dstStackSize,
                                                     int dstMaxCapacity) {
            if (outputStackSize <= 0) return 0;
            int safeCap = Math.max(1, dstMaxCapacity);
            if (!dstHasStack) {
                return Math.min(outputStackSize, safeCap);
            }
            return Math.max(0, Math.min(outputStackSize, safeCap - Math.max(0, dstStackSize)));
        }
    }

    public MachineProcessAction(ProductionPlan.PlannedStage stage) {
        this(new ActiveMachineRun(stage, 0L), Mode.FULL, false, Collections.emptyMap());
    }

    public MachineProcessAction(ProductionPlan.PlannedStage stage, Map<ItemKey, Integer> protectedIngredients) {
        this(new ActiveMachineRun(stage, 0L), Mode.FULL, false, protectedIngredients);
    }

    public MachineProcessAction(ActiveMachineRun run, Mode mode, boolean allowLeaveEarly,
                                Map<ItemKey, Integer> protectedIngredients) {
        this.run = run;
        this.stage = run.stage;
        this.station = run.assignedStation;
        this.mode = mode;
        this.allowLeaveEarly = allowLeaveEarly;
        this.protectedIngredients = protectedIngredients != null ? protectedIngredients : Collections.emptyMap();
        this.walkAction = new WalkAndOpenAction(station.pos, station.displayName, nextTargetHint);
    }

    public MachineProcessAction withNextTargetHint(BlockPos3 hint) {
        this.nextTargetHint = hint;
        if (this.walkAction != null) {
            this.walkAction.setNextTargetHint(hint);
        }
        return this;
    }

    public BlockPos3 getNextTargetHint() {
        return nextTargetHint;
    }

    public WorldStation getStation() {
        return station;
    }

    // 同一次到访可能先投料再分几次收料。只把短时间内连续丢失窗口算作同一轮故障。
    static final class WindowRecovery {
        static final int MAX_CONSECUTIVE = 2;
        static final int MAX_PER_VISIT = 8;
        static final int STABLE_TICKS = 40;
        private int syncedTicks;
        private int consecutive;
        private int attempts;

        boolean tryReopen() {
            if (consecutive >= MAX_CONSECUTIVE || attempts >= MAX_PER_VISIT) return false;
            syncedTicks = 0;
            consecutive++;
            attempts++;
            return true;
        }

        void onSyncedTick() {
            if (consecutive > 0 && ++syncedTicks >= STABLE_TICKS) onProgress();
        }

        void onProgress() {
            consecutive = 0;
            syncedTicks = 0;
        }
    }

    // 若其它玩家在走路、开窗或配置电路期间开始投料，必须在清理槽位前重新判断。
    private boolean deferOccupiedMachine(Minecraft mc, Container open, ContainerSlotAdapter slots, TileEntity te) {
        if (!com.gtnhrts.RtsConfig.avoidBusyMachines || mayHaveInputsInMachine() || mode == Mode.COLLECT_OR_TOPUP
                || (station.type != StationType.GT_SINGLEBLOCK && station.type != StationType.VANILLA_FURNACE)) return false;
        boolean working = te instanceof net.minecraft.tileentity.TileEntityFurnace furnace
                ? furnace.furnaceCookTime > 0 : run.isWorkingInWorld(mc);
        ItemKey wanted = firstRemainingFluid();
        boolean fluidConflict = station.type == StationType.GT_SINGLEBLOCK
                && MachineCleanupHelper.findConflictingInputFluidTank(open, wanted == null ? null : wanted.getFluidName()) != null;
        occupiedBeforeLoad = working || fluidConflict
                || slots.machineInputSlots.stream().anyMatch(s -> s != slots.circuitSlot && s != slots.fuelSlot && s.getHasStack())
                || slots.machineOutputSlots.stream().anyMatch(Slot::getHasStack);
        if (occupiedBeforeLoad) failureReason = "Machine occupied before loading";
        return occupiedBeforeLoad;
    }

    private boolean occupiedBeforeLoad;

    public boolean occupiedBeforeLoad() {
        return occupiedBeforeLoad;
    }

    /** 整机同步执行或首次投料时，这台机器还可能没有登记到并行队列。 */
    public boolean mayHaveInputsInMachine() {
        return loadedAnythingThisVisit || run.loadedOnce || !run.catalystsLoaded.isEmpty()
                || pendingSolidInputEntry != null || pendingFluidInputEntry != null;
    }

    public ActiveMachineRun getRun() {
        return run;
    }

    public Mode getMode() {
        return mode;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (station != null && !StorageAccessConfig.get().canOperateDirectly(station)) {
            failureReason = "工作站受保护，已停止交互 @" + station.pos;
            return Status.FAILED;
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }

        if ((phase == Phase.AUTO_OUTPUT_CHEST_OPEN || phase == Phase.AUTO_OUTPUT_CHEST_COLLECT)
                && !StorageAccessConfig.get().isStorageReadable(autoOutputChestPos, null, stage.recipe.primaryOutput)) {
            failureReason = "机器自动输出箱已受保护 @" + autoOutputChestPos;
            return Status.FAILED;
        }
        // 仅在真正操作机器自身容器的阶段校验 machineWindow；前往/读取相邻自动输出箱期间严禁误判机器关窗重开（FIX-070）
        if (AutoOutputHarvestPolicy.requiresOpenMachineWindow(phase.name())) {
            Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
            if (open != machineWindow || open == null) {
                boolean trackedTransfer = pendingSolidInputEntry != null || pendingFluidInputEntry != null
                        || pendingDrainTank != null;
                boolean busyWindow = open != null || mc.thePlayer.inventory.getItemStack() != null;
                // 关窗回包期间光标物品可能还没归位。等待时完全不点击，也不接管别的窗口。
                if (busyWindow && ++windowChangeTicks <= 12) return Status.RUNNING;
                boolean canDiscard = InputTopUpLogic.canDiscardWindowClicks(
                        clicker.hasQueuedOps(), trackedTransfer, phase == Phase.WAIT_AND_COLLECT && collectingSolidOutput);
                if (busyWindow || !canDiscard || !windowRecovery.tryReopen()) {
                    failureReason = station.displayName + " GUI closed during " + phase
                            + " (otherWindow=" + (open != null) + ", cursorOccupied="
                            + (mc.thePlayer.inventory.getItemStack() != null) + ", queued="
                            + clicker.hasQueuedOps() + ", reopens=" + windowRecovery.attempts + ")";
                    return Status.FAILED;
                }
                // 旧窗口的点击和流体控件不能在新窗口上重放。保留投料前的数量，等新窗口同步后核账。
                clicker.clear();
                collectingSolidOutput = false;
                outputShiftAttempts = 0;
                lastOutputShiftSlotNumber = -1;
                windowChangeTicks = 0;
                pendingFluidTank = null;
                pendingDrainTank = null;
                pendingDrainFluidName = null;
                pendingFluidBurstClicks = 0;
                fluidStepDelay = 0;
                resumePhase = phase;
                walkAction = new WalkAndOpenAction(station.pos, station.displayName, nextTargetHint);
                phase = Phase.WALK_AND_OPEN;
                GtnhRtsMod.LOG.info("[MachineProcess] Reopening {} to resume {} (consecutive={}, visit={}/{}, collected={}/{})",
                        station.displayName, resumePhase, windowRecovery.consecutive, windowRecovery.attempts,
                        WindowRecovery.MAX_PER_VISIT, run.collectedOutput, stage.expectedOutputCount);
                return Status.RUNNING;
            }
            windowChangeTicks = 0;
            if (reopenedInputSyncTicks > 0) {
                if (!reconcileReopenedInputs(mc, open)) {
                    if (--reopenedInputSyncTicks > 0) return Status.RUNNING;
                    failureReason = station.displayName + " GUI closed during " + phase
                            + ": inventory and machine input changes do not match";
                    return Status.FAILED;
                }
                reopenedInputSyncTicks = 0;
            }
            windowRecovery.onSyncedTick();
        }
        switch (phase) {
            case WALK_AND_OPEN: {
                Status st = walkAction.tick(mc);
                if (st == Status.FAILED) {
                    failureReason = walkAction.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    machineWindow = HeadlessContainerHelper.getOpenServerContainer(mc);
                    if (resumePhase != null) {
                        // 机器槽位与玩家背包分别同步。核对成功前不得重投旧窗口里尚未确认的原料。
                        reopenedInputSyncTicks = 6;
                        phase = resumePhase;
                        resumePhase = null;
                        return Status.RUNNING;
                    }
                    initialTargetCount = countTargetInPlayerInv(mc);
                    // 打开容器建立初始库存基准时同步清零本次装机同目标输入偏移量（FIX-035）
                    targetUnitsLoadedAsInputThisVisit = 0;
                    visitCollected = 0;
                    phase = (mode == Mode.COLLECT_OR_TOPUP) ? Phase.WAIT_AND_COLLECT : Phase.CONFIGURE_CIRCUIT;
                }
                return Status.RUNNING;
            }

            case CONFIGURE_CIRCUIT: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    failureReason = station.displayName + " GUI closed during circuit setup";
                    return Status.FAILED;
                }
                BlockPos3 tpos = station.getTelemetryPos();
                TileEntity te = mc.theWorld.getTileEntity(tpos.x, tpos.y, tpos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                if (deferOccupiedMachine(mc, open, slots, te)) return Status.FAILED;
                if (!loggedOpen) {
                    loggedOpen = true;
                    int curCirc = GtCircuitHelper.readCurrentCircuit(open, te, slots.circuitSlot);
                    GtnhRtsMod.LOG.info("[MachineProcess] Opened {} ({}) container={} inputs={} outputs={} fluids={} playerSlots={} hasGhost={} curCircuit={} reqCircuit={}",
                            station.displayName, mode, open.getClass().getSimpleName(),
                            slots.machineInputSlots.size(), slots.machineOutputSlots.size(),
                            FluidGuiHelper.findFluidHandlers(open).size(), slots.playerSlots.size(),
                            GtCircuitHelper.hasGhostCircuit(open, slots.circuitSlot), curCirc, stage.recipe.requiredCircuit);
                }

                int reqCircInit = GtCircuitHelper.normalizeRequiredCircuit(stage.recipe.requiredCircuit);
                if (station.type == StationType.GT_SINGLEBLOCK && GtCircuitHelper.hasGhostCircuit(open, slots.circuitSlot)) {
                    int cur = GtCircuitHelper.normalizeRequiredCircuit(GtCircuitHelper.readCurrentCircuit(open, te, slots.circuitSlot));
                    if (cur != reqCircInit) {
                        if (circuitSettleTicks > 0) {
                            circuitSettleTicks--;
                            return Status.RUNNING;
                        }
                        if (circuitAttempts < 5) {
                            circuitAttempts++;
                            if (GtCircuitHelper.trySetCircuit(open, slots.circuitSlot, reqCircInit)) {
                                circuitSettleTicks = 8;
                                return Status.RUNNING;
                            }
                        }
                        // 若服务端维度卸载导致当前打开的 MUI2 容器失效，
                        // 干净地关闭并重新打开机器界面，以获取全新的有效 ModularContainer！
                        if (circuitReopenRetries < 2) {
                            circuitReopenRetries++;
                            circuitAttempts = 0;
                            circuitSettleTicks = 0;
                            loggedOpen = false;
                            GtnhRtsMod.LOG.warn("[MachineProcess] Circuit #{} not confirmed on {} (reopen retry {}/2) — closing & reopening GUI",
                                    reqCircInit, station.displayName, circuitReopenRetries);
                            HeadlessContainerHelper.closeServerContainerSafely(mc);
                            walkAction = new WalkAndOpenAction(station.pos, station.displayName, nextTargetHint);
                            phase = Phase.WALK_AND_OPEN;
                            return Status.RUNNING;
                        }
                        if (reqCircInit >= 0 && !GtCircuitHelper.isCircuitSatisfied(station, te, slots.circuitSlot, reqCircInit)) {
                            failureReason = station.displayName + " requires Programmed Circuit #" + reqCircInit
                                    + " (currently " + (cur >= 0 ? "#" + cur : "unset") + ")";
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                    } else if (circuitAttempts > 0) {
                        GtnhRtsMod.LOG.info("[MachineProcess] Server confirmed ghost circuit #{} on {}",
                                cur, station.displayName);
                    }
                } else if (station.type == StationType.GT_SINGLEBLOCK && reqCircInit > 0) {
                    failureReason = station.displayName + " does not support Programmed Circuit #" + reqCircInit;
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                phase = Phase.INSERT_INPUTS;
                return Status.RUNNING;
            }

            case INSERT_INPUTS: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    // 容器意外关闭前先结清挂起的固体装填实测减少量，避免已入槽原料漏记（FIX-028）
                    settlePendingSolidInputMove(mc);
                    failureReason = station.displayName + " GUI closed during input loading";
                    return Status.FAILED;
                }
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                // [FIX-028]：等待上一笔固体输入移动点击的服务端槽位同步完成并按实测减少量落账
                if (awaitOrSettlePendingSolidInputMove(mc)) {
                    return Status.RUNNING;
                }

                BlockPos3 tpos = station.getTelemetryPos();
                TileEntity te = mc.theWorld.getTileEntity(tpos.x, tpos.y, tpos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                if (slots.machineInputSlots.isEmpty() && slots.specialSlot == null && run.remainingFluidsToLoad.isEmpty()) {
                    failureReason = "Could not detect input slots on " + station.displayName;
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }

                if (deferOccupiedMachine(mc, open, slots, te)) return Status.FAILED;

                // 0a. [FIX-007] & [FIX-027]：若为直取满桶/满单元配方（coke_bucket:* / gt_tank_fill:*），
                //     且机器输出流体槽内已有足量目标流体，直接跳转至抽取阶段灌装完工，免于多余投料重跑！
                if (isCokeOvenBucketRecipe()) {
                    int remBuckets = Math.max(0, stage.expectedOutputCount - run.collectedOutput);
                    int unitMb = resolveTargetFilledContainerFluidMb();
                    FluidSlotSyncHandler readyTank = FluidGuiHelper.findSingleblockOutputTankWith(
                            open, resolveCokeOvenBucketFluidName());
                    if (remBuckets > 0 && readyTank != null && readyTank.getValue() != null
                            && readyTank.getValue().amount >= remBuckets * unitMb
                            && findEmptyContainerForFilledOutput(slots, readyTank.getValue(), stage.recipe.primaryOutput) != null) {
                        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
                            e.setValue(0);
                        }
                        run.loadedOnce = true;
                        totalWaitTicks = 0;
                        ticksSinceProgress = 0;
                        phase = Phase.WAIT_AND_COLLECT;
                        return Status.RUNNING;
                    }
                }

                // 0a. [FIX-033b & FIX-053]：仅对消耗流体的催化机器（如流体固化机 Fluid Solidifier，1..8t/锭）在达标当刻抢先拔出模具以防多耗残留流体；
                //     纯固体加工机器（如压模机 Extruder、合金炉、冲压机床）不消耗流体，严禁在输入槽尚有余锭时提前拔走模头（模头（杆）32351）！
                if (mode == Mode.FULL && stage.recipe.hasFluidInputs()
                        && !run.catalystsLoaded.isEmpty() && !stage.recipe.primaryOutput.isFluid()) {
                    int outInMachine = 0;
                    for (Slot os : slots.machineOutputSlots) {
                        if (os.getHasStack() && ItemKeyAdapter.stackMatches(os.getStack(), stage.recipe.primaryOutput)) {
                            outInMachine += os.getStack().stackSize;
                        }
                    }
                    int invNow = countTargetInPlayerInv(mc);
                    // 扣除本次作为输入装入机器的同目标单位后再判断是否已凑满期望产量以提前拔出模具（FIX-035）
                    int invDelta = TargetDeltaPolicy.computeVisitCollectedDelta(
                            invNow, initialTargetCount, targetUnitsLoadedAsInputThisVisit);
                    int totalProducedNow = run.collectedOutput + Math.max(0, invDelta - visitCollected) + outInMachine;
                    if (totalProducedNow >= stage.expectedOutputCount) {
                        for (ItemKey cat : new ArrayList<>(run.catalystsLoaded)) {
                            Slot catSlot = findLoadedCatalystSlot(slots, cat);
                            if (catSlot != null && MachineCleanupHelper.canPlayerReceive(slots, catSlot.getStack())) {
                                GtnhRtsMod.LOG.info("[MachineProcess] Early precision-pulling {} from {} at {}/{} to prevent excess fluid consumption",
                                        cat.displayName, station.displayName, totalProducedNow, stage.expectedOutputCount);
                                clicker.enqueueShiftClick(open, catSlot.slotNumber);
                                run.catalystsLoaded.remove(cat);
                                ticksSinceProgress = 0;
                                phase = Phase.WAIT_AND_COLLECT;
                                return Status.RUNNING;
                            }
                        }
                    }
                }

                // 0. 在装填首个新输入原料前，先清空机器内残留的固体产物以及冲突的旧配方输入物品！
                if (mode != Mode.COLLECT_OR_TOPUP && !loadedAnythingThisVisit) {
                    for (Slot outSlot : slots.machineOutputSlots) {
                        if (outSlot.getHasStack() && MachineCleanupHelper.canPlayerReceive(slots, outSlot.getStack())) {
                            clicker.enqueueShiftClick(open, outSlot.slotNumber);
                            return Status.RUNNING;
                        }
                    }
                    Slot residualIn = MachineCleanupHelper.findConflictingInputSlot(
                            slots.machineInputSlots, stage.consumedInputs, stage.requiredTools, slots.circuitSlot);
                    if (residualIn != null && MachineCleanupHelper.canPlayerReceive(slots, residualIn.getStack())) {
                        GtnhRtsMod.LOG.info("[MachineProcess] Clearing leftover input {}x {} from {} before next craft",
                                residualIn.getStack().stackSize, residualIn.getStack().getDisplayName(), station.displayName);
                        clicker.enqueueShiftClick(open, residualIn.slotNumber);
                        return Status.RUNNING;
                    }
                }

                // 1. 装料前先排空输入流体槽中任何冲突的残留流体（即便新配方完全不需要流体输入也要清理！）
                ItemKey firstWantFluid = firstRemainingFluid();
                if (mode != Mode.COLLECT_OR_TOPUP && !loadedAnythingThisVisit && drainZeroAttempts < 3) {
                    String wantInName = firstWantFluid != null ? firstWantFluid.getFluidName() : null;
                    FluidSlotSyncHandler conflictIn = MachineCleanupHelper.findConflictingInputFluidTank(open, wantInName);
                    if (conflictIn != null && conflictIn.getValue() != null && conflictIn.getValue().amount > 0) {
                        FluidStack cur = conflictIn.getValue();
                        FluidGuiHelper.DrainFit emptyCell = findSafeEmptyContainer(slots, cur);
                        if (emptyCell != null) {
                            GtnhRtsMod.LOG.info("[MachineProcess] Clearing leftover input fluid {}L {} from {} before next craft",
                                    cur.amount, cur.getFluid().getName(), station.displayName);
                            if (beginFluidDrainClick(open, emptyCell, conflictIn, cur, cur.amount)) {
                                return Status.RUNNING;
                            }
                        }
                    }
                } else if (firstWantFluid != null && drainZeroAttempts < 3) {
                    for (FluidSlotSyncHandler fh : FluidGuiHelper.findFluidHandlers(open)) {
                        if (!fh.canFillSlot() || !fh.canDrainSlot()) continue;
                        FluidStack cur = fh.getValue();
                        if (cur != null && cur.getFluid() != null && cur.amount > 0
                                && !cur.getFluid().getName().equalsIgnoreCase(firstWantFluid.getFluidName())) {
                            FluidGuiHelper.DrainFit emptyCell = findSafeEmptyContainer(slots, cur);
                            if (emptyCell != null) {
                                if (beginFluidDrainClick(open, emptyCell, fh, cur, cur.amount)) {
                                    return Status.RUNNING;
                                }
                            }
                        }
                    }
                }
                // 1b. 仅在启动新的产流体工序前清理输出流体槽中冲突的残留流体
                //     （能够准确识别如 水 + 空单元 -> 氧气单元 + 氢气 这类副产物进入输出流体槽的配方！）
                if (mode != Mode.COLLECT_OR_TOPUP && !loadedAnythingThisVisit && drainZeroAttempts < 3) {
                    String wantTankFluid = getActualOutputTankFluid(stage.recipe);
                    int expectedTankFluidMb = getExpectedOutputTankFluidMb(stage.recipe, stage.batches);
                    if (wantTankFluid != null && expectedTankFluidMb > 0) {
                        FluidSlotSyncHandler conflictingOut = FluidGuiHelper.findSingleblockOutputTankWith(open, null);
                        if (conflictingOut != null && conflictingOut.getValue() != null && conflictingOut.getValue().amount > 0) {
                            FluidStack curOut = conflictingOut.getValue();
                            boolean differentFluid = !curOut.getFluid().getName().equalsIgnoreCase(wantTankFluid);
                            boolean isByproductTankFluid = !stage.recipe.primaryOutput.isFluid()
                                    || !wantTankFluid.equalsIgnoreCase(stage.recipe.primaryOutput.getFluidName());
                            int tankCap = 32000;
                            try {
                                if (conflictingOut.getFluidTank() != null && conflictingOut.getFluidTank().getCapacity() > 0) {
                                    tankCap = conflictingOut.getFluidTank().getCapacity();
                                }
                            } catch (Throwable ignored) {}
                            boolean wouldOverflowByproduct = !differentFluid && isByproductTankFluid
                                    && (curOut.amount + expectedTankFluidMb > tankCap);
                            if (differentFluid || wouldOverflowByproduct) {
                                FluidGuiHelper.DrainFit emptyCell = findSafeEmptyContainer(slots, curOut);
                                if (emptyCell != null) {
                                    GtnhRtsMod.LOG.info("[MachineProcess] Clearing {} {}L {} from {} output tank (want={} +{}L, cap={}L)",
                                            differentFluid ? "conflicting" : "overflowing",
                                            curOut.amount, curOut.getFluid().getName(), station.displayName,
                                            wantTankFluid, expectedTankFluidMb, tankCap);
                                    if (beginFluidDrainClick(open, emptyCell, conflictingOut, curOut, curOut.amount)) {
                                        return Status.RUNNING;
                                    }
                                }
                            }
                        }
                    }
                }

                // [FIX-059]：在清理完任何冲突异种流体后、首次倒入本工序流体前，采样记录输入流体槽原本已有的常备/管道流体基线
                if (!run.recordedInitialInputTanks) {
                    run.recordedInitialInputTanks = true;
                    for (FluidSlotSyncHandler inTank : FluidGuiHelper.findAllNonEmptyInputTanks(open)) {
                        FluidStack curIn = inTank.getValue();
                        if (curIn != null && curIn.getFluid() != null && curIn.amount > 0) {
                            run.recordInitialStandingInputFluid(curIn.getFluid().getName(), curIn.amount);
                        }
                    }
                }

                // 2. 放入尚未存在于机器输入槽或专用槽（specialSlot）中的非消耗模具 / 催化剂 / 透镜 / 数据棒
                for (ItemKey cat : new ArrayList<>(run.catalystsToLoad)) {
                    if (findLoadedCatalystSlot(slots, cat) != null) {
                        run.catalystsToLoad.remove(cat);
                        if (!run.catalystsLoaded.contains(cat)) run.catalystsLoaded.add(cat);
                        continue;
                    }
                    Slot src = findMatchingPlayerSlot(slots, cat);
                    Slot dst = findCatalystDestinationSlot(slots, cat, src != null ? src.getStack() : null);
                    if (src != null && dst != null) {
                        clicker.enqueueMoveExact(open, src, dst, 1);
                        run.catalystsToLoad.remove(cat);
                        if (!run.catalystsLoaded.contains(cat)) run.catalystsLoaded.add(cat);
                        loadedAnythingThisVisit = true;
                        return Status.RUNNING;
                    }
                }

                // 3. 精确放入需要消耗的固体输入物品
                for (Map.Entry<ItemKey, Integer> entry : run.remainingItemsToLoad.entrySet()) {
                    int need = entry.getValue();
                    if (need <= 0) continue;
                    ItemKey key = entry.getKey();
                    if (exhaustedSolidInputsThisVisit.contains(key)) continue;
                    Slot src = findMatchingPlayerSlot(slots, key);
                    // [FIX-007 / FIX-027]：焦炉桶装杂酚油或储罐灌装配方中，将专供输出流体槽灌装的空桶/空单元预留在玩家背包内
                    int holdBackForTankDrain = 0;
                    if (isCokeOvenBucketRecipe()) {
                        ItemStack probeEmpty = (src != null && src.getStack() != null)
                                ? src.getStack()
                                : ItemKeyAdapter.toStack(key);
                        if (probeEmpty != null && ItemKeyAdapter.isEmptyFluidContainer(probeEmpty)
                                && matchesEmptyContainerForTargetFilledOutput(probeEmpty, stage.recipe.primaryOutput)) {
                            int drainPerBatch = InGameRecipeSource.CokeOvenBucketPolicy
                                    .extractDrainContainersPerBatch(stage.recipe.recipeId, stage.recipe.primaryOutputCount);
                            holdBackForTankDrain = Math.max(0, drainPerBatch * Math.max(1, stage.batches));
                            if (need <= holdBackForTankDrain) {
                                // 空单元 / 空粘土桶 / 空铁桶留在玩家背包内供 FluidSlotSyncHandler 抽液灌装，严禁误塞入机器固体输入槽！
                                entry.setValue(0);
                                continue;
                            }
                        }
                    }
                    if (src == null || src.getStack() == null) {
                        if (missingInputSyncTicks < 6) {
                            missingInputSyncTicks++;
                            return Status.RUNNING;
                        }
                        int initialSolidNeed = stage.consumedInputs.getOrDefault(key, need);
                        int singleBatchSolid = Math.max(1, initialSolidNeed / Math.max(1, stage.batches));
                        boolean loadedAtLeastOneBatch = (initialSolidNeed - need) >= singleBatchSolid;
                        if (mode == Mode.COLLECT_OR_TOPUP
                                || (mode == Mode.LOAD_ONLY && (loadedAnythingThisVisit || loadedAtLeastOneBatch))) {
                            // 装不下的剩余补料物品将在机器运行期间于下次折返访问时提取并补投；continue 确保同次访问内其他不同输入继续装填！
                            missingInputSyncTicks = 0;
                            exhaustedSolidInputsThisVisit.add(key);
                            continue;
                        }
                        failureReason = "Missing input in inventory: " + need + "x " + key.displayName;
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    missingInputSyncTicks = 0;
                    int loadLimit = Math.max(1, need - holdBackForTankDrain);
                    if (solidZeroMoveAttempts >= 3) {
                        if (mode == Mode.COLLECT_OR_TOPUP || (mode == Mode.LOAD_ONLY && loadedAnythingThisVisit)) {
                            solidZeroMoveAttempts = 0;
                            break;
                        }
                    }
                    // [FIX-028 / FIX-039]：高速运转机器优先挑选富余空输入槽，同时若同一矿辞配料槽已有另一变体进机，禁止挤占其余未进机配料的保底空槽
                    boolean workingNow = station.type == StationType.VANILLA_FURNACE
                            ? run.isWorkingInWorld(mc) : isStationWorking(te);
                    boolean specAlreadyLoaded = isSameRecipeSpecAlreadyPresent(slots.machineInputSlots, key);
                    Slot dst = findFreeMachineInputSlot(
                            slots, key, countOtherUnloadedItemTypes(slots, key), workingNow, loadLimit, specAlreadyLoaded);
                    if (dst == null) {
                        continue; // 当前物品对应的输入槽已满；继续尝试装填配方所需的其他不同输入原料！
                    }
                    int curInDst = dst.getHasStack() ? dst.getStack().stackSize : 0;
                    int maxInDst = dst.getHasStack() ? dst.getStack().getMaxStackSize() : src.getStack().getMaxStackSize();
                    int toMove = InputTopUpLogic.computeActivePartialTopUpAmount(
                            workingNow, curInDst, maxInDst, loadLimit, src.getStack().stackSize);
                    if (toMove <= 0) {
                        continue;
                    }
                    String mismatch = run.smeltingMismatch(src.getStack());
                    if (mismatch != null) {
                        failureReason = mismatch;
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    GtnhRtsMod.LOG.info("[MachineProcess] Loading {}x {} into {} (slot {} -> {})",
                            toMove, key.displayName, station.displayName, src.slotNumber, dst.slotNumber);
                    pendingSolidInputEntry = entry;
                    pendingSolidInputKey = key;
                    pendingSolidSampleStack = src.getStack() != null ? src.getStack().copy() : null;
                    pendingSolidRequested = toMove;
                    pendingSolidHoldBack = holdBackForTankDrain;
                    pendingSolidSlot = dst.slotNumber;
                    pendingSolidSlotBefore = curInDst;
                    pendingSolidInvBefore = countSolidInPlayerIncludingCursor(mc, key);
                    pendingSolidSettleTicks = 3;
                    clicker.enqueueMoveExact(open, src, dst, toMove);
                    loadedAnythingThisVisit = true;
                    return Status.RUNNING;
                }

                // 4. 通过 MUI2 的 FluidSlotSyncHandler 倒入消耗性流体输入，并严格核验流体槽增量
                if (!fluidTankFullThisPass) {
                    for (Map.Entry<ItemKey, Integer> entry : run.remainingFluidsToLoad.entrySet()) {
                        int needMb = entry.getValue();
                        if (needMb <= 0) continue;
                        ItemKey fluidKey = entry.getKey();
                        FluidSlotSyncHandler tank = FluidGuiHelper.findInputTankFor(open, fluidKey.getFluidName());
                        if (tank == null) {
                            failureReason = "No compatible input fluid tank on " + station.displayName + " for " + fluidKey.displayName;
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        // 在开始倾倒我们自己的流体单元之前，仅对槽内原本已有的同种流体抵扣一次需求量！
                        String fnLower = fluidKey.getFluidName().toLowerCase();
                        if (!run.loadedOnce && creditedInitialTankFluids.add(fnLower)) {
                            int alreadyInTank = FluidGuiHelper.getFluidAmountInTank(tank, fluidKey.getFluidName());
                            if (alreadyInTank > 0) {
                                run.recordInitialStandingInputFluid(fluidKey.getFluidName(), alreadyInTank);
                            }
                            if (alreadyInTank >= needMb) {
                                entry.setValue(0);
                                continue;
                            }
                            if (alreadyInTank > 0) {
                                needMb -= alreadyInTank;
                                entry.setValue(needMb);
                            }
                        }
                        FluidGuiHelper.SelectedFluidSlot selectedCell = FluidGuiHelper.selectPlayerSlotWithFluid(
                                slots, fluidKey.getFluidName(), needMb, buildLiveReservedSolidItems());
                        Slot cellSlot = selectedCell != null ? selectedCell.slot : null;
                        if (cellSlot == null || cellSlot.getStack() == null) {
                            // 高速装罐时机器可能已经产出了整批满单元，先走正常收料核验。
                            if (loadedAnythingThisVisit && !stage.recipe.primaryOutput.isFluid()) {
                                int ready = 0;
                                for (Slot output : slots.machineOutputSlots) {
                                    if (output.getHasStack() && ItemKeyAdapter.stackMatches(output.getStack(), stage.recipe.primaryOutput)) {
                                        ready += output.getStack().stackSize;
                                    }
                                }
                                if (ready > 0 && ready + run.collectedOutput >= stage.expectedOutputCount) {
                                    phase = Phase.WAIT_AND_COLLECT;
                                    return Status.RUNNING;
                                }
                            }
                            if (missingFluidSyncTicks++ < FLUID_SYNC_TICKS) return Status.RUNNING;
                            // [FIX-034]：多波次流式补液模式下，只要本轮已有装填进展或该流体已至少倒入 1 批，即放行继续尝试其余流体并于下波续取
                            int initialFluidNeed = stage.consumedInputs.getOrDefault(fluidKey, needMb);
                            int singleBatchFluid = Math.max(1, initialFluidNeed / Math.max(1, stage.batches));
                            boolean pouredAtLeastOneBatch = (initialFluidNeed - needMb) >= singleBatchFluid;
                            if (mode == Mode.COLLECT_OR_TOPUP
                                    || (mode == Mode.LOAD_ONLY && (loadedAnythingThisVisit || pouredAtLeastOneBatch))) {
                                if (mode == Mode.COLLECT_OR_TOPUP && !loadedAnythingThisVisit) {
                                    run.lastFluidLoadStoppedByTankFull = true;
                                }
                                continue;
                            }
                            failureReason = "Missing fluid in inventory: " + needMb + "L " + fluidKey.displayName;
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        missingFluidSyncTicks = 0;
                        pendingPourSentMb = 0;
                        lastPourCursorMb = 0;
                        pendingPourSyncTicks = FLUID_SYNC_TICKS;
                        FluidStack fs = ItemKeyAdapter.getContainedFluid(cellSlot.getStack());
                        int cellMb = (fs != null && fs.amount > 0) ? fs.amount : 1000;
                        int stackCount = cellSlot.getStack().stackSize;
                        // FIX-040：当槽位混有受实体预留保护的满流体单元时，禁用整叠 batchAll 并截断连续点击上限，严防偷倒下游实体水单元
                        int[] clickPlan = ProductionJob.FluidContainerReservationPolicy.computePourClickPlan(
                                stackCount, selectedCell.maxPourableCount, cellMb, needMb);
                        boolean batchAll = clickPlan[0] != 0;
                        int burstClicks = Math.max(1, clickPlan[1]);
                        int estMb = batchAll ? cellMb * stackCount : cellMb * burstClicks;
                        GtnhRtsMod.LOG.info("[MachineProcess] Pouring up to {}L {} into {} (need {}L, batch={}, burst={})",
                                estMb, fluidKey.displayName, station.displayName, needMb, batchAll, burstClicks);
                        pendingFluidInputEntry = entry;
                        pendingFluidInputName = fluidKey.getFluidName();
                        pendingFluidTankBefore = FluidGuiHelper.getFluidAmountInTank(tank, pendingFluidInputName);
                        pendingFluidInvBefore = countFluidInPlayerIncludingCursor(mc, pendingFluidInputName);
                        pendingFluidTargetSolidBefore = (stage.recipe.primaryOutput != null && !stage.recipe.primaryOutput.isFluid())
                                ? countSolidInPlayerIncludingCursor(mc, stage.recipe.primaryOutput)
                                : -1;
                        beginFluidSlotClick(open, cellSlot, tank, batchAll, burstClicks);
                        loadedAnythingThisVisit = true;
                        return Status.RUNNING;
                    }
                }
                fluidTankFullThisPass = false;

                // 5. 按窗口里的实际进度、已有燃料和待收产物计算缺口。
                if (station.type == StationType.VANILLA_FURNACE && slots.fuelSlot != null) {
                    int remainingItems = stage.expectedOutputCount - run.collectedOutput;
                    for (Slot output : slots.machineOutputSlots) {
                        if (output.getHasStack() && ItemKeyAdapter.stackMatches(output.getStack(), stage.recipe.primaryOutput)) {
                            remainingItems -= output.getStack().stackSize;
                        }
                    }
                    int remainingBatches = remainingItems <= 0 ? 0 : 1 + (remainingItems - 1) / stage.recipe.primaryOutputCount;
                    FurnaceWindow furnace = FurnaceWindow.read(slots, te, isLitFurnace(mc, tpos));
                    run.unlitFurnaceInputs = furnace.needsFuel() ? furnace.inputs() : 0;
                    ItemStack curFuel = slots.fuelSlot.getStack();
                    int burnPerFuel = curFuel == null ? 0 : TileEntityFurnace.getItemBurnTime(curFuel);
                    int deficitBurn = furnace.fuelDeficit(remainingBatches, stage.recipe.durationTicks, burnPerFuel);
                    if (deficitBurn > 0) {
                        Slot fuelSrc = findSafeFuelInPlayerSlots(mc, slots, curFuel);
                        if (fuelSrc != null) {
                            int burnPerItem = TileEntityFurnace.getItemBurnTime(fuelSrc.getStack());
                            int safeAvail = Math.min(fuelSrc.getStack().stackSize,
                                    availableUnprotectedCount(mc, fuelSrc.getStack()));
                            int maxFit = (curFuel == null)
                                    ? fuelSrc.getStack().getMaxStackSize()
                                    : Math.max(0, curFuel.getMaxStackSize() - curFuel.stackSize);
                            int moveCount = FurnaceFuelLogic.computeFuelItemsToLoad(
                                    deficitBurn, burnPerItem, safeAvail, maxFit);
                            if (moveCount > 0) {
                                clicker.enqueueMoveExact(open, fuelSrc, slots.fuelSlot, moveCount);
                                loadedAnythingThisVisit = true;
                                return Status.RUNNING;
                            }
                        }
                    }
                }

                run.loadedOnce = true;

                // 并行装填即走模式（LOAD-AND-LEAVE）：立即关闭 GUI，让机器在后台异步运转！
                if (mode == Mode.LOAD_ONLY) {
                    GtnhRtsMod.LOG.info("[MachineProcess] Loaded {} -> leaving to run asynchronously ({})",
                            station.displayName, stage);
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (mode == Mode.COLLECT_OR_TOPUP && allowLeaveEarly) {
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }

                totalWaitTicks = 0;
                ticksSinceProgress = 0;
                phase = Phase.WAIT_AND_COLLECT;
                return Status.RUNNING;
            }

            case WAIT_AND_COLLECT: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    // 等待收料期间若窗口意外关闭，先结清尚未落账的固体装填差额
                    settlePendingSolidInputMove(mc);
                    failureReason = station.displayName + " GUI closed while waiting for processing";
                    return Status.FAILED;
                }
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                // [FIX-028]：等待上一笔固体输入移动点击的服务端槽位同步完成并按实测减少量落账
                if (awaitOrSettlePendingSolidInputMove(mc)) {
                    return Status.RUNNING;
                }

                BlockPos3 tpos = station.getTelemetryPos();
                TileEntity te = mc.theWorld.getTileEntity(tpos.x, tpos.y, tpos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);

                collectingSolidOutput = false;
                // 0b. [FIX-053]：仅针对消耗流体的催化机器（如流体固化机 Fluid Solidifier）启用精准提前拔模具守卫，
                //     杜绝压模机等纯固体模头机器在包内已有历史同种产物时提前拔出模头导致剩余固体输入停机卡死！
                if (mode == Mode.FULL && stage.recipe.hasFluidInputs()
                        && !run.catalystsLoaded.isEmpty() && !stage.recipe.primaryOutput.isFluid()) {
                    int outInMachine = 0;
                    for (Slot os : slots.machineOutputSlots) {
                        if (os.getHasStack() && ItemKeyAdapter.stackMatches(os.getStack(), stage.recipe.primaryOutput)) {
                            outInMachine += os.getStack().stackSize;
                        }
                    }
                    int invNow = countTargetInPlayerInv(mc);
                    // 扣除本次作为输入装入机器的同目标单位后再判断是否已凑满期望产量以提前拔出模具（FIX-035）
                    int invDelta = TargetDeltaPolicy.computeVisitCollectedDelta(
                            invNow, initialTargetCount, targetUnitsLoadedAsInputThisVisit);
                    int totalProducedNow = run.collectedOutput + Math.max(0, invDelta - visitCollected) + outInMachine;
                    if (totalProducedNow >= stage.expectedOutputCount) {
                        for (ItemKey cat : new ArrayList<>(run.catalystsLoaded)) {
                            Slot catSlot = findLoadedCatalystSlot(slots, cat);
                            if (catSlot != null && MachineCleanupHelper.canPlayerReceive(slots, catSlot.getStack())) {
                                GtnhRtsMod.LOG.info("[MachineProcess] Precision-pulling {} from {} at {}/{} to prevent excess fluid consumption",
                                        cat.displayName, station.displayName, totalProducedNow, stage.expectedOutputCount);
                                clicker.enqueueShiftClick(open, catSlot.slotNumber);
                                run.catalystsLoaded.remove(cat);
                                ticksSinceProgress = 0;
                                return Status.RUNNING;
                            }
                        }
                    }
                }

                // 1. 收取已完工的固体产物（若玩家背包已彻底塞满，则干净地关窗先去卸货腾空间！）
                for (Slot outSlot : slots.machineOutputSlots) {
                    if (outSlot.getHasStack()) {
                        ItemStack outSt = outSlot.getStack();
                        Slot dst = findPlayerDestinationSlot(slots, outSt);
                        if (dst == null) {
                            return closeForOffload();
                        }
                        int nextAttempts = OutputCollectionPolicy.updatePerSlotShiftAttempts(
                                lastOutputShiftSlotNumber, outSlot.slotNumber, outputShiftAttempts);
                        // 输出槽只按实时余量拿取。断线式关窗后丢弃旧点击，保留本次背包增量基准。
                        collectingSolidOutput = true;
                        lastOutputShiftSlotNumber = outSlot.slotNumber;
                        if (nextAttempts <= 2) {
                            outputShiftAttempts = nextAttempts;
                            clicker.enqueueShiftClick(open, outSlot.slotNumber);
                        } else {
                            ItemStack dstSt = dst.getStack();
                            int dstCap = Math.min(dst.getSlotStackLimit(), outSt.getMaxStackSize());
                            int safeMove = OutputCollectionPolicy.computeSafeExactMoveAmount(
                                    outSt.stackSize, dstSt != null, dstSt != null ? dstSt.stackSize : 0, dstCap);
                            if (safeMove > 0) {
                                clicker.enqueueMoveExact(open, outSlot, dst, safeMove);
                            } else {
                                clicker.enqueueShiftClick(open, outSlot.slotNumber);
                            }
                            outputShiftAttempts = 0;
                            lastOutputShiftSlotNumber = -1;
                        }
                        collectSettleTicks = 3;
                        ticksSinceProgress = 0;
                        idleGraceTicks = 0;
                        return Status.RUNNING;
                    }
                }
                outputShiftAttempts = 0;
                lastOutputShiftSlotNumber = -1;

                // 2. 在抽取流体产物前先更新累计已收取数量（同步纳入本次倾倒/投料消耗的同目标基准偏移，FIX-060），防止工序已达标后误判未完工
                int preInv = countTargetInPlayerInv(mc);
                int preDelta = TargetDeltaPolicy.computeVisitCollectedDelta(
                        preInv, initialTargetCount, targetUnitsLoadedAsInputThisVisit);
                if (preDelta > visitCollected) {
                    windowRecovery.onProgress();
                    run.collectedOutput += (preDelta - visitCollected);
                    run.everSawActivity = true;
                    visitCollected = preDelta;
                    ticksSinceProgress = 0;
                    run.emptyCollectVisits = 0;
                    // 一旦取得净产出进展，立即清零空单元等待计数并允许本趟顺手二次补投腾出的输入槽
                    run.waitingForCellsVisits = 0;
                    triedTopUpThisVisit = false;
                }
                if (run.isComplete()) {
                    GtnhRtsMod.LOG.info("[MachineProcess] Completed {} ({}/{} {})",
                            station.displayName, run.collectedOutput, stage.expectedOutputCount,
                            stage.recipe.primaryOutput.displayName);
                    phase = Phase.RETRIEVE_AND_CLEANUP;
                    return Status.RUNNING;
                }

                // 2b. 仅从专用的纯输出流体槽抽取已完工的流体产物（严禁超额多抽多余流体！）
                sawOutputFluidWaitingForCells = false;
                if (stage.recipe.producesFluid() && station.type == StationType.RAILCRAFT_COKE_OVEN) {
                    if (slots.fluidContainerOutSlot != null && slots.fluidContainerOutSlot.getHasStack()) {
                        if (findPlayerDestinationSlot(slots, slots.fluidContainerOutSlot.getStack()) == null) {
                            return closeForOffload();
                        }
                        clicker.enqueueShiftClick(open, slots.fluidContainerOutSlot.slotNumber);
                        // 标记铁路焦炉已成功取出灌满的杂酚油容器并复位空单元等待计数
                        drainedAnyFluidThisVisit = true;
                        run.waitingForCellsVisits = 0;
                        collectSettleTicks = 3;
                        ticksSinceProgress = 0;
                        idleGraceTicks = 0;
                        return Status.RUNNING;
                    }
                    if (slots.fluidContainerInSlot != null && !slots.fluidContainerInSlot.getHasStack()) {
                        FluidGuiHelper.DrainFit emptyCell = findSafeEmptyContainer(slots,
                                net.minecraftforge.fluids.FluidRegistry.getFluidStack("creosote", 1000));
                        if (emptyCell != null) {
                            clicker.enqueueMoveExact(open, emptyCell.source(), slots.fluidContainerInSlot, 1);
                            collectSettleTicks = 4;
                            ticksSinceProgress = 0;
                            idleGraceTicks = 0;
                            return Status.RUNNING;
                        } else {
                            sawOutputFluidWaitingForCells = true;
                            run.waitingOutputFluidName = "creosote";
                        }
                    }
                } else if ((stage.recipe.producesFluid() || isCokeOvenBucketRecipe()) && drainZeroAttempts < 3) {
                    // [FIX-007 / FIX-027]：兼容常规流体产出抽取与焦炉/储罐直出满桶配方的定向容器灌装
                    boolean cokeBucketStage = isCokeOvenBucketRecipe();
                    String wantOutFluid = cokeBucketStage
                            ? resolveCokeOvenBucketFluidName()
                            : (stage.recipe.primaryOutput.isFluid() ? stage.recipe.primaryOutput.getFluidName() : null);
                    FluidSlotSyncHandler outTank = wantOutFluid != null
                            ? FluidGuiHelper.findSingleblockOutputTankWith(open, wantOutFluid)
                            : null;
                    if (outTank == null && !cokeBucketStage) {
                        FluidSlotSyncHandler byTank = FluidGuiHelper.findSingleblockOutputTankWith(open, null);
                        if (byTank != null && byTank.getValue() != null && byTank.getValue().amount >= 4000) {
                            outTank = byTank;
                        }
                    }
                    if (outTank != null) {
                        FluidStack curOut = outTank.getValue();
                        int minDrainMb = cokeBucketStage ? resolveTargetFilledContainerFluidMb() : 1;
                        if (curOut != null && curOut.amount >= minDrainMb) {
                            FluidGuiHelper.DrainFit emptyCell = cokeBucketStage
                                    ? findEmptyContainerForFilledOutput(slots, curOut, stage.recipe.primaryOutput)
                                    : findSafeEmptyContainer(slots, curOut);
                            int remaining = stage.expectedOutputCount - run.collectedOutput;
                            long neededMb = cokeBucketStage ? (long) remaining * minDrainMb
                                    : stage.recipe.primaryOutput.isFluid() ? remaining : curOut.amount;
                            if (emptyCell != null && beginFluidDrainClick(open, emptyCell, outTank,
                                    curOut, neededMb)) {
                                collectSettleTicks = 2;
                                ticksSinceProgress = 0;
                                idleGraceTicks = 0;
                                return Status.RUNNING;
                            } else {
                                // 机器输出流体槽内已产出目标或副产物流体，当前在等待空通用流体单元/空单元或背包腾出槽位！
                                sawOutputFluidWaitingForCells = true;
                                run.waitingOutputFluidName = curOut.getFluid() != null
                                        ? curOut.getFluid().getName()
                                        : "fluid";
                            }
                        }
                    }
                }

                // 没有放成品的空位时先归仓。CLOSING 会结算这趟已收数量，调度器回来只收余量。
                if (sawOutputFluidWaitingForCells && FluidGuiHelper.countFreePlayerSlots(slots) == 0) {
                    return closeForOffload();
                }

                // 最后一次提取动作后短暂等待，确保玩家背包物品数量完成同步
                if (collectSettleTicks > 0) {
                    collectSettleTicks--;
                    return Status.RUNNING;
                }

                // 3. 更新精确的累计已收取总数量（[FIX-035 / BUG-036]：扣除本次装机消耗掉的同流体满单元/同键输入，确保退罐净产出精准计量！）
                int currentInv = countTargetInPlayerInv(mc);
                int visitDelta = TargetDeltaPolicy.computeVisitCollectedDelta(
                        currentInv, initialTargetCount, targetUnitsLoadedAsInputThisVisit);
                if (visitDelta > visitCollected) {
                    windowRecovery.onProgress();
                    run.collectedOutput += (visitDelta - visitCollected);
                    run.everSawActivity = true;
                    visitCollected = visitDelta;
                    ticksSinceProgress = 0;
                    run.emptyCollectVisits = 0;
                    run.waitingForCellsVisits = 0;
                    triedTopUpThisVisit = false;
                }
                if (run.isComplete()) {
                    GtnhRtsMod.LOG.info("[MachineProcess] Completed {} ({}/{} {})",
                            station.displayName, run.collectedOutput, stage.expectedOutputCount,
                            stage.recipe.primaryOutput.displayName);
                    phase = Phase.RETRIEVE_AND_CLEANUP;
                    return Status.RUNNING;
                }

                FurnaceWindow furnace = station.type == StationType.VANILLA_FURNACE
                        ? FurnaceWindow.read(slots, te, isLitFurnace(mc, tpos)) : null;
                if (furnace != null && mode == Mode.FULL && furnaceRefresh.needed(furnace, run.collectedOutput)) {
                    // 此时鼠标和点击队列都已清空，保留收料基准，重读窗口后只继续收料。
                    GtnhRtsMod.LOG.info("[MachineProcess] Refreshing stalled furnace {} at {}/{} with {}",
                            station.pos, run.collectedOutput, stage.expectedOutputCount, furnace);
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    resumePhase = Phase.WAIT_AND_COLLECT;
                    walkAction = new WalkAndOpenAction(station.pos, station.displayName, nextTargetHint);
                    phase = Phase.WALK_AND_OPEN;
                    return Status.RUNNING;
                }
                boolean active = furnace != null ? furnace.cooking() : isStationWorking(te);
                if (furnace != null) run.unlitFurnaceInputs = furnace.needsFuel() ? furnace.inputs() : 0;
                lastObservedMachineActive = active;
                lastObservedInputSlotsNonEmpty = hasAnyNonCatalystInputInSlots(slots.machineInputSlots);

                // 4. 若机器腾出了输入空间（包括满足安全余量阈值的半满同种堆叠槽位！），顺手补投剩余输入原料
                if (run.hasRemainingInputsToLoad() && !triedTopUpThisVisit
                        && (canInsertAnyRemainingSolid(slots, active) || hasRemainingFluids())) {
                    triedTopUpThisVisit = true;
                    fluidTankFullThisPass = false;
                    phase = Phase.INSERT_INPUTS;
                    return Status.RUNNING;
                }

                if (active) {
                    run.sawActive = true;
                    run.everSawActivity = true;
                    run.emptyCollectVisits = 0;
                    ticksSinceProgress = 0;
                } else {
                    ticksSinceProgress++;
                    if (furnace != null && furnace.needsFuel() && slots.fuelSlot != null
                            && ticksSinceProgress >= 4 && !triedFuelThisVisit
                            && findSafeFuelInPlayerSlots(mc, slots, null) != null) {
                        // 窗口同步后仍断火才补燃。一次访问只重进一次投料阶段，防止反复点击。
                        triedFuelThisVisit = true;
                        phase = Phase.INSERT_INPUTS;
                        return Status.RUNNING;
                    }
                    if (mode == Mode.FULL && run.unlitFurnaceInputs > 0 && ticksSinceProgress >= 20) {
                        // 原地等待时背包没燃料，转交调度器按剩余原料取燃料。未收够产物不能记完工。
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                }

                // 若打开空闲机器时发现虚拟编程电路不匹配或残留旧电路，自动自愈重设电路号
                // （将原始 0 归一化为 -1 以防误触 0 号电路，并在 requiredCircuit == -1 时清除残留的 #24 电路！）
                int reqCirc = GtCircuitHelper.normalizeRequiredCircuit(stage.recipe.requiredCircuit);
                if (!active && station.type == StationType.GT_SINGLEBLOCK
                        && GtCircuitHelper.hasGhostCircuit(open, slots.circuitSlot)) {
                    int curCirc = GtCircuitHelper.normalizeRequiredCircuit(
                            GtCircuitHelper.readCurrentCircuit(open, te, slots.circuitSlot));
                    if (curCirc != reqCirc && circuitAttempts < 4) {
                        if (circuitSettleTicks > 0) {
                            circuitSettleTicks--;
                            return Status.RUNNING;
                        }
                        circuitAttempts++;
                        GtCircuitHelper.trySetCircuit(open, slots.circuitSlot, reqCirc);
                        circuitSettleTicks = 6;
                        idleGraceTicks = 0;
                        run.emptyCollectVisits = 0;
                        return Status.RUNNING;
                    }
                }

                // 异步 COLLECT_OR_TOPUP 退出策略：机器仍在忙碌加工或其他站点有活可干时，绝不把玩家拴在原地干等！
                if (mode == Mode.COLLECT_OR_TOPUP) {
                    boolean slowMachine = station.isBronzeSteam()
                            || station.type == StationType.RAILCRAFT_COKE_OVEN
                            || station.machineId.contains("cokeoven")
                            || station.machineId.contains("coke_oven")
                            || station.machineId.contains("primitiveblast");
                    int maxInlineWait = slowMachine ? 120 : 60;
                    int maxEmptyVisits = slowMachine ? 8 : 4;
                    if (active) {
                        if (allowLeaveEarly) {
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        inlineWaitTicks++;
                        if (inlineWaitTicks >= maxInlineWait) {
                            phase = Phase.CLOSING;
                        }
                        return Status.RUNNING;
                    }
                    // 若本次已收满一整组产物或已完成补料，且基地内有其他机器急需处理 -> 立即关窗离开！
                    if (allowLeaveEarly && (visitCollected > 0 || loadedAnythingThisVisit || drainedAnyFluidThisVisit)) {
                        run.emptyCollectVisits = 0;
                        run.waitingForCellsVisits = 0;
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    // 机器当前未处于激活状态：留出 20 tick 宽限期，以防恰好卡在两批次切换间隙
                    idleGraceTicks++;
                    if (idleGraceTicks >= 10
                            && tryBeginAdjacentAutoOutputHarvest(mc, tpos, active, slots)) {
                        return Status.RUNNING;
                    }
                    if (idleGraceTicks < 20) {
                        return Status.RUNNING;
                    }
                    if (visitCollected > 0 || loadedAnythingThisVisit || drainedAnyFluidThisVisit) {
                        run.emptyCollectVisits = 0;
                        run.waitingForCellsVisits = 0;
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    if (sawOutputFluidWaitingForCells) {
                        // [FIX-029]：机器已停机且输出流体槽待排空但缺少空单元时，累计受限等待次数；超限后快速报错以便上层重规划自动合成空单元
                        run.waitingForCellsVisits++;
                        String flDesc = (run.waitingOutputFluidName != null && !run.waitingOutputFluidName.isEmpty())
                                ? run.waitingOutputFluidName
                                : "output fluid";
                        if (OutputFluidWaitPolicy.shouldFailWaitingForEmptyCells(
                                true, false, visitCollected, loadedAnythingThisVisit,
                                drainedAnyFluidThisVisit, run.waitingForCellsVisits)) {
                            failureReason = station.displayName + " output tank full of " + flDesc + " ("
                                    + run.collectedOutput + "/" + stage.expectedOutputCount
                                    + "); out of empty Fluid Cells (craft Empty Cells/UFCs or place a Fluid Trash Can)";
                            phase = Phase.RETRIEVE_AND_CLEANUP;
                            return Status.RUNNING;
                        }
                        GtnhRtsMod.LOG.info("[MachineProcess] {} output tank has {} waiting for empty Fluid Cells (attempt {}/{})",
                                station.displayName, flDesc, run.waitingForCellsVisits,
                                OutputFluidWaitPolicy.MAX_WAITING_FOR_CELLS_VISITS);
                        run.emptyCollectVisits = 0;
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    run.emptyCollectVisits++;
                    // Bug #107 + [FIX-065]：若概率产出配方（<100%）已跑完全部装填批次（输入槽已空），
                    // 即使此前部分收料曾重置过短轮询 sawActive 或高速机器瞬间跑完，也必须干净上报 chancedShortfall 自动补跑/重规划！
                    if (ActiveMachineRun.ChancedRunPolicy.isChancedBatchWaveExhausted(
                            stage.recipe.outputChance,
                            run.loadedOnce,
                            run.sawActive || run.everSawActivity || run.collectedOutput > 0,
                            run.hasRemainingInputsToLoad(),
                            lastObservedInputSlotsNonEmpty,
                            active)
                            && run.emptyCollectVisits >= 1) {
                        run.chancedShortfall = true;
                        GtnhRtsMod.LOG.info("[MachineProcess] Chanced stage {} finished batches with {}/{} ({}%) -> requesting auto-retry/replan",
                                station.displayName, run.collectedOutput, stage.expectedOutputCount, stage.recipe.outputChance / 100.0);
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    if (run.emptyCollectVisits >= maxEmptyVisits) {
                        failureReason = furnace != null ? furnaceStallReason(furnace)
                                : station.displayName + " stalled (" + run.collectedOutput + "/"
                                + stage.expectedOutputCount + ", check EU/steam/cleanroom/fluid/circuit #"
                                + reqCirc + ")";
                        phase = Phase.RETRIEVE_AND_CLEANUP;
                        return Status.RUNNING;
                    }
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }

                // 传统 Mode.FULL 原地等待循环
                if (run.hasRemainingInputsToLoad() && (canInsertAnyRemainingSolid(slots, active)
                        || (hasRemainingFluids() && totalWaitTicks % 20 == 0))) {
                    triedTopUpThisVisit = true;
                    fluidTankFullThisPass = false;
                    phase = Phase.INSERT_INPUTS;
                    return Status.RUNNING;
                }

                if (ActiveMachineRun.ChancedRunPolicy.isChancedBatchWaveExhausted(
                        stage.recipe.outputChance,
                        run.loadedOnce,
                        run.sawActive || run.everSawActivity || run.collectedOutput > 0,
                        run.hasRemainingInputsToLoad(),
                        lastObservedInputSlotsNonEmpty,
                        active)
                        && ticksSinceProgress >= 40) {
                    run.chancedShortfall = true;
                    failureReason = "CHANCED_SHORTFALL[" + stage.recipe.primaryOutput.displayName
                            + " " + run.collectedOutput + "/" + stage.expectedOutputCount + "]";
                    phase = Phase.RETRIEVE_AND_CLEANUP;
                    return Status.RUNNING;
                }

                totalWaitTicks++;
                int dynamicWaitLimit = Math.max(RtsConfig.machineWaitTimeoutTicks,
                        stage.recipe.durationTicks * Math.max(1, stage.batches) + 1200);
                if (totalWaitTicks > dynamicWaitLimit) {
                    failureReason = "Timed out waiting for " + station.displayName + " (" + run.collectedOutput
                            + "/" + stage.expectedOutputCount + " produced)";
                    phase = Phase.RETRIEVE_AND_CLEANUP;
                    return Status.RUNNING;
                }
                // [FIX-029]：Mode.FULL 原地等待期间若机器已停机且输出流体槽持续 60 tick 因缺空单元无法排空，立即报错交由上层重规划补做空单元
                if (!active && sawOutputFluidWaitingForCells && ticksSinceProgress > 60) {
                    String flDesc = (run.waitingOutputFluidName != null && !run.waitingOutputFluidName.isEmpty())
                            ? run.waitingOutputFluidName
                            : "output fluid";
                    failureReason = station.displayName + " output tank full of " + flDesc + " ("
                            + run.collectedOutput + "/" + stage.expectedOutputCount
                            + "); out of empty Fluid Cells (craft Empty Cells/UFCs or place a Fluid Trash Can)";
                    phase = Phase.RETRIEVE_AND_CLEANUP;
                    return Status.RUNNING;
                }
                if (!active && ticksSinceProgress >= 15
                        && tryBeginAdjacentAutoOutputHarvest(mc, tpos, active, slots)) {
                    return Status.RUNNING;
                }
                if (ticksSinceProgress > RtsConfig.machineStallTimeoutTicks) {
                    failureReason = furnace != null ? furnaceStallReason(furnace)
                            : station.displayName + " stalled (check EU/steam, cleanroom, fluid, or circuit #"
                            + reqCirc + ")";
                    phase = Phase.RETRIEVE_AND_CLEANUP;
                    return Status.RUNNING;
                }
                return Status.RUNNING;
            }

            case AUTO_OUTPUT_CHEST_OPEN: {
                if (autoOutputWalkAction == null) {
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                Status wst = autoOutputWalkAction.tick(mc);
                if (wst == Status.FAILED) {
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (wst == Status.DONE) {
                    autoOutputChestWindow = HeadlessContainerHelper.getOpenServerContainer(mc);
                    autoOutputSyncTicks = 0;
                    collectSettleTicks = 0;
                    outputShiftAttempts = 0;
                    phase = Phase.AUTO_OUTPUT_CHEST_COLLECT;
                }
                return Status.RUNNING;
            }

            case AUTO_OUTPUT_CHEST_COLLECT: {
                Container openChest = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (openChest == null || openChest != autoOutputChestWindow) {
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, openChest)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                if (HeadlessContainerHelper.isAsyncSlotSyncPending(openChest, autoOutputSyncTicks)) {
                    autoOutputSyncTicks++;
                    return Status.RUNNING;
                }
                if (collectSettleTicks > 0) {
                    collectSettleTicks--;
                    return Status.RUNNING;
                }
                TileEntity chestTe = mc.theWorld.getTileEntity(
                        autoOutputChestPos.x, autoOutputChestPos.y, autoOutputChestPos.z);
                ContainerSlotAdapter chestSlots = ContainerSlotAdapter.inspect(openChest, null, chestTe);
                int nonEmpty = 0;
                for (Slot cs : chestSlots.storageSlots) {
                    if (cs.getHasStack()) nonEmpty++;
                }
                if (nonEmpty == 0 && autoOutputSyncTicks < 10) {
                    autoOutputSyncTicks++;
                    return Status.RUNNING;
                }
                int nowInv = countTargetInPlayerInv(mc);
                int nowDelta = TargetDeltaPolicy.computeVisitCollectedDelta(
                        nowInv, initialTargetCount, targetUnitsLoadedAsInputThisVisit);
                if (nowDelta > visitCollected) {
                    run.collectedOutput += (nowDelta - visitCollected);
                    run.everSawActivity = true;
                    visitCollected = nowDelta;
                    ticksSinceProgress = 0;
                    run.emptyCollectVisits = 0;
                    outputShiftAttempts = 0;
                }
                int stillNeed = Math.max(0, stage.expectedOutputCount - run.collectedOutput);
                if (stillNeed > 0) {
                    for (Slot cs : chestSlots.storageSlots) {
                        ItemStack cst = cs.getStack();
                        if (cst == null || cst.stackSize <= 0
                                || !ItemKeyAdapter.stackMatches(cst, stage.recipe.primaryOutput)) {
                            continue;
                        }
                        Slot dst = findPlayerDestinationSlot(chestSlots, cst);
                        if (dst == null) break;
                        int dstCap = Math.min(dst.getSlotStackLimit(), cst.getMaxStackSize());
                        int dstSpace = dst.getHasStack() ? Math.max(0, dstCap - dst.getStack().stackSize) : dstCap;
                        int take = Math.min(stillNeed, Math.min(cst.stackSize, dstSpace));
                        if (take <= 0) continue;
                        GtnhRtsMod.LOG.info("[MachineProcess] Harvesting {}x {} auto-ejected by {} from chest@{}",
                                take, cst.getDisplayName(), station.displayName, autoOutputChestPos);
                        if (take >= cst.stackSize && outputShiftAttempts < 2) {
                            outputShiftAttempts++;
                            clicker.enqueueShiftClick(openChest, cs.slotNumber);
                        } else {
                            outputShiftAttempts = 0;
                            clicker.enqueueMoveExact(openChest, cs, dst, take);
                        }
                        collectSettleTicks = 2;
                        return Status.RUNNING;
                    }
                }
                StationRegistry.get().recordOpenStorageContainer(autoOutputChestPos, openChest);
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                autoOutputChestWindow = null;
                if (AutoOutputHarvestPolicy.shouldReopenMachineAfterAutoOutputHarvest(
                        run.isComplete(),
                        mode == Mode.FULL,
                        run.hasRemainingInputsToLoad(),
                        lastObservedInputSlotsNonEmpty,
                        !run.catalystsLoaded.isEmpty())) {
                    walkAction = new WalkAndOpenAction(station.pos, station.displayName, nextTargetHint);
                    resumePhase = Phase.valueOf(
                            AutoOutputHarvestPolicy.resolveResumePhaseAfterAutoOutputHarvest(run.isComplete()));
                    if (!run.isComplete()) {
                        triedAdjacentAutoOutputThisVisit = false;
                    }
                    ticksSinceProgress = 0;
                    phase = Phase.WALK_AND_OPEN;
                    return Status.RUNNING;
                }
                phase = Phase.CLOSING;
                return Status.RUNNING;
            }

            case RETRIEVE_AND_CLEANUP: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    // 进入清理阶段发现窗口已关时先落账挂起的固体输入事务再转入收尾
                    settlePendingSolidInputMove(mc);
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                // [FIX-028]：等待上一笔固体输入移动点击的服务端槽位同步完成并按实测减少量落账
                if (awaitOrSettlePendingSolidInputMove(mc)) {
                    return Status.RUNNING;
                }
                BlockPos3 tpos = station.getTelemetryPos();
                TileEntity te = mc.theWorld.getTileEntity(tpos.x, tpos.y, tpos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);

                // 工序结束收回此前放入的非消耗模具 / 透镜 / 催化剂（来自 machineInputSlots 或 specialSlot），
                // 且必须在移出 run.catalystsLoaded 之前严格通过 MachineCleanupHelper.canPlayerReceive 校验背包可接收！
                if (!run.catalystsLoaded.isEmpty()) {
                    for (int i = 0; i < run.catalystsLoaded.size(); i++) {
                        ItemKey cat = run.catalystsLoaded.get(i);
                        Slot foundSlot = findLoadedCatalystSlot(slots, cat);
                        if (foundSlot == null) {
                            run.catalystsLoaded.remove(i);
                            return Status.RUNNING;
                        }
                        if (MachineCleanupHelper.canPlayerReceive(slots, foundSlot.getStack())) {
                            run.catalystsLoaded.remove(i);
                            clicker.enqueueShiftClick(open, foundSlot.slotNumber);
                            return Status.RUNNING;
                        }
                    }
                    GtnhRtsMod.LOG.info("[MachineProcess] Player inventory full while retrieving catalyst(s) {} from {} — retaining in catalystsLoaded",
                            run.catalystsLoaded, station.displayName);
                }

                // 回收本轮超额倒入的输入槽残液（保留开局前常备及外部管道注入的工艺槽流体，FIX-059）、必得副产物流体（Bug #119），
                // 以及 <=4000L 的小额残留输出流体：
                if (cleanupDrainAttempts < 8 && drainZeroAttempts < 3) {
                    int invEmptyCells = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
                    FluidSlotSyncHandler leftover = null;
                    for (FluidSlotSyncHandler candIn : FluidGuiHelper.findAllNonEmptyInputTanks(open)) {
                        FluidStack curIn = candIn.getValue();
                        if (curIn == null || curIn.getFluid() == null || curIn.amount <= 0) continue;
                        String inFn = curIn.getFluid().getName();
                        if (ProductionJob.PipedInputFluidPolicy.shouldRetainInputTankFluidOnCleanup(
                                curIn.amount,
                                run.getInitialStandingInputFluidMb(inFn),
                                run.getPouredInputFluidMb(inFn))) {
                            continue;
                        }
                        leftover = candIn;
                        break;
                    }
                    boolean mustCollectExtraFluid = false;
                    if (leftover == null) {
                        FluidSlotSyncHandler outLeft = FluidGuiHelper.findSingleblockOutputTankWith(open, null);
                        if (outLeft != null && outLeft.getValue() != null && outLeft.getValue().amount > 0) {
                            String outFn = outLeft.getValue().getFluid() != null ? outLeft.getValue().getFluid().getName() : "";
                            for (RecipeStep.ItemAmount ex : stage.recipe.extraOutputs) {
                                if (ex.item != null && ex.item.isFluid()
                                        && ex.item.getFluidName() != null
                                        && ex.item.getFluidName().equalsIgnoreCase(outFn)) {
                                    mustCollectExtraFluid = true;
                                    break;
                                }
                            }
                            if (mustCollectExtraFluid || outLeft.getValue().amount <= 4000) {
                                leftover = outLeft;
                            }
                        }
                    }
                    if (leftover != null && leftover.getValue() != null && leftover.getValue().amount > 0) {
                        FluidStack lf = leftover.getValue();
                        String fName = lf.getFluid() != null ? lf.getFluid().getName() : "";
                        boolean isRawAbundant = !mustCollectExtraFluid && ("water".equalsIgnoreCase(fName)
                                || "oil".equalsIgnoreCase(fName)
                                || "oil_heavy".equalsIgnoreCase(fName));
                        if (invEmptyCells >= 12 || (invEmptyCells >= 1 && !isRawAbundant)) {
                            FluidGuiHelper.DrainFit emptyCell = findSafeEmptyContainer(slots, lf);
                            // Bug #117：当玩家背包空闲槽位为 0 时，绝不拆分多个叠放的流体单元栈！
                            boolean hasFreeInv = false;
                            for (Slot ps : slots.playerSlots) {
                                if (!ps.getHasStack()) { hasFreeInv = true; break; }
                            }
                            if (emptyCell != null && (hasFreeInv || emptyCell.source().getStack().stackSize == 1)) {
                                cleanupDrainAttempts++;
                                if (beginFluidDrainClick(open, emptyCell, leftover, lf, lf.amount)) {
                                    return Status.RUNNING;
                                }
                            }
                        }
                    }
                }

                phase = Phase.CLOSING;
                return Status.RUNNING;
            }

            case CLOSING: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null && (open == machineWindow || open == autoOutputChestWindow)) {
                    if (open == machineWindow && advancePendingFluidClick(mc, open)) {
                        return Status.RUNNING;
                    }
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    if (open == machineWindow && awaitOrSettlePendingSolidInputMove(mc)) {
                        return Status.RUNNING;
                    }
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    machineWindow = null;
                    autoOutputChestWindow = null;
                } else {
                    settlePendingSolidInputMove(mc);
                }
                if (initialTargetCount >= 0) {
                    int currentInv = countTargetInPlayerInv(mc);
                    int visitDelta = TargetDeltaPolicy.computeVisitCollectedDelta(
                            currentInv, initialTargetCount, targetUnitsLoadedAsInputThisVisit);
                    if (visitDelta > visitCollected) {
                        run.collectedOutput += (visitDelta - visitCollected);
                        run.everSawActivity = true;
                        visitCollected = visitDelta;
                    }
                }
                if (mode == Mode.COLLECT_OR_TOPUP && !run.isComplete()
                        && (visitCollected > 0 || loadedAnythingThisVisit || drainedAnyFluidThisVisit)) {
                    // [FIX-065]：仅在机器仍在运行或仍有未耗尽输入时重置短轮询 sawActive；输入已全部耗尽停机时绝不洗掉活跃历史
                    if (ActiveMachineRun.ChancedRunPolicy.shouldResetPollSawActive(
                            run.hasRemainingInputsToLoad(), lastObservedInputSlotsNonEmpty, lastObservedMachineActive)) {
                        run.sawActive = false;
                    }
                }
                if (mode == Mode.COLLECT_OR_TOPUP && visitCollected > 0 && !run.isComplete()) {
                    GtnhRtsMod.LOG.info("[MachineProcess] Partial collect from {} (+{}, total {}/{})",
                            station.displayName, visitCollected, run.collectedOutput, stage.expectedOutputCount);
                }
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
            }
        }
        return Status.RUNNING;
    }

    private ItemKey firstRemainingFluid() {
        for (Map.Entry<ItemKey, Integer> e : run.remainingFluidsToLoad.entrySet()) {
            if (e.getValue() > 0) return e.getKey();
        }
        return null;
    }

    private boolean hasAnyNonCatalystInputInSlots(List<Slot> inputSlots) {
        if (inputSlots == null) return false;
        for (Slot s : inputSlots) {
            if (s == null || !s.getHasStack()) continue;
            ItemStack st = s.getStack();
            if (st == null || st.getItem() == null || st.stackSize <= 0) continue;
            ItemKey k = ItemKeyAdapter.fromStack(st);
            if (k == null) continue;
            if (k.registryId != null && k.registryId.contains("integrated_circuit")) continue;
            boolean isCatalyst = false;
            for (ItemKey cat : run.catalystsLoaded) {
                if (cat != null && (cat.matches(k) || k.matches(cat))) {
                    isCatalyst = true;
                    break;
                }
            }
            if (!isCatalyst) return true;
        }
        return false;
    }

    private Status closeForOffload() {
        run.outputBlockedByInventory = true;
        GtnhRtsMod.LOG.info("[MachineProcess] Inventory full at {} ({}/{}) -> closing to offload",
                station.displayName, run.collectedOutput, stage.expectedOutputCount);
        phase = Phase.CLOSING;
        return Status.RUNNING;
    }

    private boolean hasRemainingFluids() {
        return firstRemainingFluid() != null;
    }

    private void beginFluidSlotClick(Container open, Slot cellSlot, FluidSlotSyncHandler targetTank, boolean batchFullStack) {
        beginFluidSlotClick(open, cellSlot, targetTank, batchFullStack, 1);
    }

    private void beginFluidSlotClick(Container open, Slot cellSlot, FluidSlotSyncHandler targetTank, boolean batchFullStack, int burstClicks) {
        clicker.enqueueLeftClick(open, cellSlot.slotNumber);
        pendingFluidTank = targetTank;
        pendingFluidBatch = batchFullStack;
        pendingFluidBurstClicks = Math.max(1, burstClicks);
        fluidStepDelay = 1;
        fluidCursorWait = 0;
    }

    record DrainBatch(boolean wholeStack, int clicks) {
        // 左键会处理光标上的整组，还可能再灌一个零头。不同装量不能叠放，零头留到下一轮核对。
        static DrainBatch plan(int tankMb, int unitMb, long neededMb, int stack, int room, boolean allowBatch) {
            if (neededMb <= 0 || unitMb <= 0) return new DrainBatch(false, 0);
            int wanted = (int) Math.min(Integer.MAX_VALUE, 1 + (neededMb - 1) / unitMb);
            int count = directFillCount(tankMb, unitMb, wanted, Math.min(stack, room));
            boolean all = allowBatch && count > 1 && (count == stack || (long) count * unitMb == tankMb);
            return new DrainBatch(all, all ? 1 : Math.min(count, 16));
        }
    }

    private boolean beginFluidDrainClick(Container open, FluidGuiHelper.DrainFit fit, FluidSlotSyncHandler targetTank,
                                         FluidStack fluid, long neededMb) {
        ItemStack empty = fit.source().getStack();
        int room = fit.room();
        DrainBatch batch = DrainBatch.plan(fluid.amount, fit.unitMb(), neededMb, empty.stackSize, room, drainZeroAttempts == 0);
        if (batch.clicks() == 0) return false;
        pendingDrainTank = targetTank;
        pendingDrainFluidName = fluid.getFluid().getName();
        pendingDrainBeforeMb = fluid.amount;
        GtnhRtsMod.LOG.info("[MachineProcess] Draining {}L {} from {} (need={}L, batch={}, burst={}, cell={}x{}, room={})",
                fluid.amount, pendingDrainFluidName, station.displayName, neededMb,
                batch.wholeStack(), batch.clicks(), empty.getDisplayName(), empty.stackSize, room);
        beginFluidSlotClick(open, fit.source(), targetTank, batch.wholeStack(), batch.clicks());
        return true;
    }

    // 一笔未确认的投料只按背包减少、机器增加且两边相符的数量结算。
    // 极速机器可能已经吃掉了输入；此时无法核实数量，交给上层回收并重规划。
    private boolean reconcileReopenedInputs(Minecraft mc, Container open) {
        if (open == null) return false;
        if (pendingSolidInputEntry != null) {
            if (pendingSolidSlot < 0 || pendingSolidSlot >= open.inventorySlots.size()) return false;
            ItemStack stack = open.getSlot(pendingSolidSlot).getStack();
            if (stack != null && !ItemKeyAdapter.stackMatches(stack, pendingSolidInputKey)) return false;
            int gained = (stack == null ? 0 : stack.stackSize) - pendingSolidSlotBefore;
            int spent = pendingSolidInvBefore - countSolidInPlayerIncludingCursor(mc, pendingSolidInputKey);
            if (!InputTopUpLogic.matchesReopenedTransfer(spent, gained, pendingSolidRequested)) return false;
            settlePendingSolidInputMove(mc);
        }
        if (pendingFluidInputEntry != null) {
            FluidSlotSyncHandler tank = FluidGuiHelper.findInputTankFor(open, pendingFluidInputName);
            if (tank == null) return false;
            int gained = FluidGuiHelper.getFluidAmountInTank(tank, pendingFluidInputName) - pendingFluidTankBefore;
            int spent = pendingFluidInvBefore - countFluidInPlayerIncludingCursor(mc, pendingFluidInputName);
            if (!InputTopUpLogic.matchesReopenedTransfer(spent, gained, pendingPourSentMb)) return false;
            pendingPourSyncTicks = 0;
            if (spent > 0) {
                // 使用正常投料的结算逻辑，同时更新同名产物的进出账。
                fluidStepDelay = 1;
                advancePendingFluidClick(mc, open);
            } else {
                pendingFluidInputEntry = null;
                pendingFluidInputName = null;
                pendingFluidTargetSolidBefore = -1;
            }
        }
        return true;
    }

    private boolean advancePendingFluidClick(Minecraft mc, Container open) {
        if (pendingFluidTank != null) {
            if (!clicker.isIdle()) {
                clicker.tick(mc);
                return true;
            }
            if (fluidStepDelay > 0) {
                fluidStepDelay--;
                return true;
            }
            ItemStack cursor = mc.thePlayer.inventory.getItemStack();
            if (cursor == null && fluidCursorWait < 4) {
                fluidCursorWait++;
                return true;
            }
            if (pendingFluidInputEntry != null) {
                FluidStack held = cursor == null ? null : ItemKeyAdapter.getContainedFluid(cursor);
                boolean matching = held != null && held.getFluid() != null && held.amount > 0
                        && held.getFluid().getName().equalsIgnoreCase(pendingFluidInputName);
                long cursorMb = matching ? (long) held.amount * cursor.stackSize : 0;
                // 上一次右键尚未改变光标时不连点。空单元右键反而会把槽里的油取回来。
                if (lastPourCursorMb > 0 && cursorMb >= lastPourCursorMb && pendingPourSyncTicks-- > 0) return true;
                boolean hasRoom = pendingFluidTank.getFluidTank().getFluidAmount() < pendingFluidTank.getFluidTank().getCapacity();
                if (cursorMb > 0 && hasRoom && (lastPourCursorMb == 0 || cursorMb < lastPourCursorMb)
                        && FluidGuiHelper.clickFluidSlot(pendingFluidTank, pendingFluidBatch)) {
                    long sent = pendingFluidBatch ? cursorMb : held.amount;
                    pendingPourSentMb = (int) Math.min(Integer.MAX_VALUE, pendingPourSentMb + sent);
                    lastPourCursorMb = cursorMb;
                    pendingPourSyncTicks = FLUID_SYNC_TICKS;
                    if (!pendingFluidBatch && --pendingFluidBurstClicks > 0 && cursor.stackSize > 1) {
                        fluidStepDelay = 1;
                        return true;
                    }
                }
                pendingFluidTank = null;
                fluidStepDelay = 3;
                return true;
            }
            if (cursor != null) {
                if (pendingFluidBatch) {
                    FluidGuiHelper.clickFluidSlot(pendingFluidTank, true);
                    pendingFluidTank = null;
                    pendingFluidBurstClicks = 0;
                    fluidStepDelay = 3;
                } else {
                    // 按 tick 节拍限流：每 tick 最多发送 1 个 SYNC_CLICK，确保服务端干净地同步鼠标光标与流体槽状态
                    FluidGuiHelper.clickFluidSlot(pendingFluidTank, false);
                    pendingFluidBurstClicks--;
                    if (pendingFluidBurstClicks <= 0 || cursor.stackSize <= 1) {
                        pendingFluidTank = null;
                        pendingFluidBurstClicks = 0;
                        fluidStepDelay = 3;
                    } else {
                        fluidStepDelay = 1;
                    }
                }
            } else {
                GtnhRtsMod.LOG.warn("[MachineProcess] Cursor stayed empty before clicking fluid slot on {}",
                        station.displayName);
                if (pendingDrainTank != null) {
                    drainZeroAttempts++;
                    pendingDrainTank = null;
                    pendingDrainFluidName = null;
                }
                pendingFluidTank = null;
                pendingFluidBurstClicks = 0;
                fluidStepDelay = 3;
            }
            return true;
        }
        if (fluidStepDelay > 0) {
            fluidStepDelay--;
            if (fluidStepDelay == 0) {
                if (pendingFluidInputEntry != null) {
                    int after = countFluidInPlayerIncludingCursor(mc, pendingFluidInputName);
                    int actualPoured = InputTopUpLogic.confirmedPour(
                            pendingPourSentMb, pendingFluidInvBefore, after, pendingPourSyncTicks--);
                    if (actualPoured < 0) {
                        fluidStepDelay = 1;
                        return true;
                    }
                    if (actualPoured > 0) {
                        windowRecovery.onProgress();
                        int rem = Math.max(0, pendingFluidInputEntry.getValue() - actualPoured);
                        pendingFluidInputEntry.setValue(rem);
                        // [FIX-034 / FIX-035 / FIX-059 / FIX-060]：记录本轮真实倒入量，并在流体产物同名或固体满单元产物被倾倒消耗时累加基准偏移
                        run.lastFluidLoadStoppedByTankFull = false;
                        run.recordPouredInputFluid(pendingFluidInputName, actualPoured);
                        if (stage.recipe.primaryOutput != null && stage.recipe.primaryOutput.isFluid()
                                && stage.recipe.primaryOutput.getFluidName().equalsIgnoreCase(pendingFluidInputName)) {
                            targetUnitsLoadedAsInputThisVisit += actualPoured;
                        } else if (pendingFluidTargetSolidBefore >= 0
                                && stage.recipe.primaryOutput != null
                                && !stage.recipe.primaryOutput.isFluid()) {
                            int afterSolidTarget = countSolidInPlayerIncludingCursor(mc, stage.recipe.primaryOutput);
                            targetUnitsLoadedAsInputThisVisit += TargetDeltaPolicy.computeConsumedSolidTargetOnFluidPour(
                                    true, pendingFluidTargetSolidBefore, afterSolidTarget);
                        }
                        GtnhRtsMod.LOG.info("[MachineProcess] Verified {}L {} poured (remaining {}L)",
                                actualPoured, pendingFluidInputName, rem);
                    } else {
                        fluidTankFullThisPass = true;
                        FluidSlotSyncHandler tank = FluidGuiHelper.findInputTankFor(open, pendingFluidInputName);
                        run.lastFluidLoadStoppedByTankFull = tank != null
                                && tank.getFluidTank().getFluidAmount() >= tank.getFluidTank().getCapacity();
                        GtnhRtsMod.LOG.info("[MachineProcess] No confirmed pour for {} (sent={}L, tankFull={})",
                                pendingFluidInputName, pendingPourSentMb, run.lastFluidLoadStoppedByTankFull);
                    }
                    pendingFluidTargetSolidBefore = -1;
                    pendingFluidInputEntry = null;
                    pendingFluidInputName = null;
                }
                if (pendingDrainTank != null) {
                    int afterMb = FluidGuiHelper.getFluidAmountInTank(pendingDrainTank, pendingDrainFluidName);
                    int actualDrained = Math.max(0, pendingDrainBeforeMb - afterMb);
                    if (actualDrained > 0) {
                        windowRecovery.onProgress();
                        drainZeroAttempts = 0;
                        // 实测输出流体槽液量下降，确认排液有效并清零缺空单元停滞计数（FIX-029）
                        drainedAnyFluidThisVisit = true;
                        run.waitingForCellsVisits = 0;
                        GtnhRtsMod.LOG.info("[MachineProcess] Verified drained {}L {} from {} ({} -> {})",
                                actualDrained, pendingDrainFluidName, station.displayName, pendingDrainBeforeMb, afterMb);
                    } else {
                        drainZeroAttempts++;
                        ItemStack cur = mc.thePlayer.inventory.getItemStack();
                        GtnhRtsMod.LOG.warn("[MachineProcess] Fluid drain yielded 0L for {} on {} (attempt {}/3, batch={}, cursor={})",
                                pendingDrainFluidName, station.displayName, drainZeroAttempts, pendingFluidBatch,
                                cur != null ? (cur.getDisplayName() + "x" + cur.stackSize) : "null");
                    }
                    pendingDrainTank = null;
                    pendingDrainFluidName = null;
                }
            }
            return true;
        }
        return false;
    }

    private static int countFluidInPlayerIncludingCursor(Minecraft mc, String fluidName) {
        int sum = FluidGuiHelper.countFluidInPlayerInventory(mc, fluidName);
        ItemStack cursor = mc.thePlayer != null ? mc.thePlayer.inventory.getItemStack() : null;
        if (cursor != null && cursor.stackSize > 0) {
            FluidStack fs = ItemKeyAdapter.getContainedFluid(cursor);
            if (fs != null && fs.getFluid() != null && fs.amount > 0
                    && fs.getFluid().getName().equalsIgnoreCase(fluidName)) {
                sum += fs.amount * cursor.stackSize;
            }
        }
        return sum;
    }

    /** 判断当前工序是否为通过空桶/空单元从焦炉或储罐输出流体槽直接灌装满容器的特殊配方（[FIX-007 / FIX-027]）。 */
    private boolean isCokeOvenBucketRecipe() {
        return stage != null && stage.recipe != null
                && InGameRecipeSource.CokeOvenBucketPolicy.isCokeOvenBucketRecipeId(stage.recipe.recipeId);
    }

    /** 解析直出满桶/满单元配方在输出流体槽中需要抽取的目标流体注册名（默认回退为 {@code creosote}）。 */
    private String resolveCokeOvenBucketFluidName() {
        if (stage != null && stage.recipe != null && stage.recipe.primaryOutput != null) {
            ItemStack filled = ItemKeyAdapter.toStack(stage.recipe.primaryOutput);
            FluidStack fs = filled != null ? ItemKeyAdapter.getContainedFluid(filled) : null;
            if (fs != null && fs.getFluid() != null && fs.getFluid().getName() != null) {
                return fs.getFluid().getName();
            }
        }
        return "creosote";
    }

    /** 固定单元只能整件灌装，不多拿背包里给下一道配方预留的空单元。 */
    static int directFillCount(int tankMb, int unitMb, int remaining, int emptyCount) {
        if (tankMb <= 0 || unitMb <= 0 || remaining <= 0 || emptyCount <= 0) return 0;
        return Math.min(tankMb / unitMb, Math.min(remaining, emptyCount));
    }

    private int resolveTargetFilledContainerFluidMb() {
        return ItemKeyAdapter.getContainedFluidAmountSafe(stage.recipe.primaryOutput, 1000);
    }

    /** 模拟灌装校验：判断空流体容器 {@code emptyStack} 灌入目标流体后是否与期望产出的满容器键 {@code desiredFilledKey} 精确匹配。 */
    private boolean matchesEmptyContainerForTargetFilledOutput(ItemStack emptyStack, ItemKey desiredFilledKey) {
        if (emptyStack == null || emptyStack.getItem() == null) return false;
        if (desiredFilledKey == null) return true;
        try {
            ItemStack targetFilled = ItemKeyAdapter.toStack(desiredFilledKey);
            FluidStack fs = targetFilled != null ? ItemKeyAdapter.getContainedFluid(targetFilled) : null;
            if (fs == null || fs.getFluid() == null || fs.amount <= 0) return true;
            ItemStack single = emptyStack.copy();
            single.stackSize = 1;
            ItemStack simFilled = null;
            if (single.getItem() instanceof net.minecraftforge.fluids.IFluidContainerItem) {
                ItemStack copy = single.copy();
                int acc = ((net.minecraftforge.fluids.IFluidContainerItem) copy.getItem())
                        .fill(copy, new FluidStack(fs.getFluid(), fs.amount), true);
                if (acc > 0) simFilled = copy;
            } else {
                simFilled = net.minecraftforge.fluids.FluidContainerRegistry
                        .fillFluidContainer(new FluidStack(fs.getFluid(), fs.amount), single);
            }
            return simFilled != null && ItemKeyAdapter.stackMatches(simFilled, desiredFilledKey);
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 在玩家背包槽位中查找有槽位空间存放灌装结果、且灌满 {@code targetFluid} 后恰好产出 {@code desiredFilledKey} 的空容器槽位。 */
    private FluidGuiHelper.DrainFit findEmptyContainerForFilledOutput(ContainerSlotAdapter slots,
                                                   FluidStack targetFluid,
                                                   ItemKey desiredFilledKey) {
        if (targetFluid == null || targetFluid.getFluid() == null || targetFluid.amount <= 0) return null;
        if (desiredFilledKey == null) {
            return findSafeEmptyContainer(slots, targetFluid);
        }
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            FluidGuiHelper.DrainFit fit = FluidGuiHelper.drainFit(slots, s, targetFluid);
            if (fit.room() > 0 && ItemKeyAdapter.stackMatches(fit.filled(), desiredFilledKey)) return fit;
        }
        return null;
    }

    private FluidGuiHelper.DrainFit findSafeEmptyContainer(ContainerSlotAdapter slots, FluidStack targetFluid) {
        if (targetFluid == null || targetFluid.getFluid() == null || targetFluid.amount <= 0) return null;
        // FIX-052：统一委托 FluidGuiHelper 排除 GT 大型流体单元（32405..32420）、容量烧瓶、星系专用罐及所有被当前/后道工序预留的实体空容器！
        return FluidGuiHelper.findDrainContainer(slots, targetFluid, buildLiveReservedSolidItems());
    }

    private int countTargetInPlayerInv(Minecraft mc) {
        ItemKey out = stage.recipe.primaryOutput;
        if (out.isFluid()) {
            return countFluidInPlayerIncludingCursor(mc, out.getFluidName());
        }
        return countSolidInPlayerIncludingCursor(mc, out);
    }

    private static boolean isLitFurnace(Minecraft mc, BlockPos3 pos) {
        return mc.theWorld.getBlock(pos.x, pos.y, pos.z) == net.minecraft.init.Blocks.lit_furnace;
    }

    private String furnaceStallReason(FurnaceWindow furnace) {
        GtnhRtsMod.LOG.warn("[MachineProcess] Furnace {} stopped at {}/{} with {}",
                station.pos, run.collectedOutput, stage.expectedOutputCount, furnace);
        String reason = furnace.needsFuel()
                ? RtsI18n.zhEn("缺少可用燃料", "no usable fuel")
                : furnace.inputs() > 0
                ? RtsI18n.zhEn("仍有原料但烧制未启动", "input present but smelting did not start")
                : RtsI18n.zhEn("炉内无剩余原料，未收齐成品", "no input left and output incomplete");
        return station.displayName + " " + reason + " (" + run.collectedOutput + "/" + stage.expectedOutputCount + ")";
    }

    private boolean isStationWorking(TileEntity te) {
        if (station.type == StationType.RAILCRAFT_COKE_OVEN && te != null) {
            return isRailcraftCokeOvenCooking(te);
        }
        return GtMachineInspector.isMachineActive(te);
    }

    public static boolean isRailcraftCokeOvenCooking(TileEntity te) {
        if (te == null) return false;
        try {
            Object cooking = te.getClass().getMethod("isCooking").invoke(te);
            if (cooking instanceof Boolean) {
                return (Boolean) cooking;
            }
        } catch (Throwable ignored) {}
        try {
            Object ct = te.getClass().getMethod("getCookTime").invoke(te);
            if (ct instanceof Number) {
                return ((Number) ct).intValue() > 0;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** 检查当前机器是否存在可安全补投的空槽或满足 {@link InputTopUpLogic#computeActivePartialTopUpAmount} 阈值的半满输入槽（[FIX-028]）。 */
    private boolean canInsertAnyRemainingSolid(ContainerSlotAdapter slots, boolean machineActivelyWorking) {
        if (slots == null) return false;
        for (ItemKey cat : run.catalystsToLoad) {
            if (findLoadedCatalystSlot(slots, cat) != null) {
                return true;
            }
            Slot src = findMatchingPlayerSlot(slots, cat);
            if ((mode != Mode.FULL || src != null || !triedTopUpThisVisit)
                    && findCatalystDestinationSlot(slots, cat, src != null ? src.getStack() : null) != null) {
                return true;
            }
        }
        int emptyCount = countEmptySlots(slots.machineInputSlots);
        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
            int need = e.getValue();
            if (need <= 0) continue;
            ItemKey key = e.getKey();
            // COLLECT_OR_TOPUP 模式下若玩家手头根本未携带该原料则直接跳过；同时仅在半满槽满足安全补投批量阈值时才判为可补投（FIX-028）
            Slot src = findMatchingPlayerSlot(slots, key);
            if (mode == Mode.FULL && src == null && triedTopUpThisVisit) {
                continue;
            }
            if (mode == Mode.COLLECT_OR_TOPUP && src == null) {
                continue;
            }
            int srcAvail = (src != null && src.getStack() != null) ? src.getStack().stackSize : 64;
            boolean hasPartial = false;
            for (Slot s : slots.machineInputSlots) {
                ItemStack st = s.getStack();
                if (st != null && ItemKeyAdapter.stackMatches(st, key)
                        && InputTopUpLogic.computeActivePartialTopUpAmount(
                                machineActivelyWorking, st.stackSize, st.getMaxStackSize(), need, srcAvail) > 0) {
                    hasPartial = true;
                    break;
                }
            }
            boolean alreadyPresent = containsInSlots(slots.machineInputSlots, key);
            int reserve = countOtherUnloadedItemTypes(slots, key);
            if (InputTopUpLogic.canInsertSolidInput(need, hasPartial, emptyCount, alreadyPresent, reserve)) {
                return true;
            }
        }
        return false;
    }

    private static Slot findLoadedCatalystSlot(ContainerSlotAdapter slots, ItemKey cat) {
        if (slots == null || cat == null) return null;
        for (Slot inSlot : slots.machineInputSlots) {
            if (inSlot != null && inSlot.getHasStack() && ItemKeyAdapter.stackMatches(inSlot.getStack(), cat)) {
                return inSlot;
            }
        }
        if (slots.specialSlot != null && slots.specialSlot.getHasStack()
                && ItemKeyAdapter.stackMatches(slots.specialSlot.getStack(), cat)) {
            return slots.specialSlot;
        }
        return null;
    }

    private Slot findCatalystDestinationSlot(ContainerSlotAdapter slots, ItemKey cat, ItemStack srcStack) {
        if (slots == null || cat == null) return null;
        if (prefersSpecialSlotForCatalyst(cat) && canPlaceInSpecialSlot(slots.specialSlot, srcStack)) {
            return slots.specialSlot;
        }
        int unloadedConsumedTypes = countUnloadedConsumedItemTypes(slots);
        int reserve = slots.specialSlot != null ? unloadedConsumedTypes : 0;
        Slot inDst = findFreeMachineInputSlot(slots, cat, reserve);
        if (inDst != null && (srcStack == null || inDst.isItemValid(srcStack))) {
            return inDst;
        }
        if (canPlaceInSpecialSlot(slots.specialSlot, srcStack)) {
            return slots.specialSlot;
        }
        Slot fallbackIn = findFreeMachineInputSlot(slots, cat, 0);
        if (fallbackIn != null && (srcStack == null || fallbackIn.isItemValid(srcStack))) {
            return fallbackIn;
        }
        return null;
    }

    private static boolean prefersSpecialSlotForCatalyst(ItemKey cat) {
        if (cat == null) return false;
        String reg = cat.registryId != null ? cat.registryId.toLowerCase() : "";
        String disp = cat.displayName != null ? cat.displayName.toLowerCase() : "";
        if (reg.contains("gt.metaitem.01") && (cat.meta == 32707 || cat.meta == 32708)) {
            return true;
        }
        for (String tag : cat.oreTags) {
            if ("toolDataStick".equals(tag) || "toolDataOrb".equals(tag)) return true;
        }
        return disp.contains("data stick") || disp.contains("data orb") || disp.contains("闪存") || disp.contains("数据球");
    }

    private static boolean canPlaceInSpecialSlot(Slot specialSlot, ItemStack srcStack) {
        if (specialSlot == null || specialSlot.getHasStack()) return false;
        return srcStack == null || specialSlot.isItemValid(srcStack);
    }

    private int countUnloadedConsumedItemTypes(ContainerSlotAdapter slots) {
        int unloaded = 0;
        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
            if (e.getValue() <= 0) continue;
            if (!containsInSlots(slots.machineInputSlots, e.getKey())) {
                unloaded++;
            }
        }
        return unloaded;
    }

    private static int countEmptySlots(List<Slot> slots) {
        int empty = 0;
        for (Slot s : slots) {
            if (!s.getHasStack()) empty++;
        }
        return empty;
    }

    private static boolean containsInSlots(List<Slot> slots, ItemKey key) {
        for (Slot s : slots) {
            if (s.getHasStack() && ItemKeyAdapter.stackMatches(s.getStack(), key)) {
                return true;
            }
        }
        return false;
    }

    private static Slot findMatchingPlayerSlot(ContainerSlotAdapter slots, ItemKey key) {
        for (Slot s : slots.playerSlots) {
            if (s.getHasStack() && ItemKeyAdapter.stackMatches(s.getStack(), key)) {
                return s;
            }
        }
        return null;
    }

    private static Slot findPlayerDestinationSlot(ContainerSlotAdapter slots, ItemStack sample) {
        if (slots == null || sample == null) return null;
        Slot empty = null;
        Slot partialAny = null;
        for (Slot s : slots.playerSlots) {
            ItemStack cur = s.getStack();
            if (cur == null) {
                if (empty == null) empty = s;
            } else if (cur.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(cur, sample)) {
                int cap = Math.min(s.getSlotStackLimit(), cur.getMaxStackSize());
                if (cur.stackSize + sample.stackSize <= cap) {
                    return s;
                }
                if (partialAny == null && cur.stackSize < cap) {
                    partialAny = s;
                }
            }
        }
        return empty != null ? empty : partialAny;
    }

    /**
     * 统计除当前待投物品所属配方配料槽位外，尚有多少种不同的必需固体配料与催化剂完全未进入机器输入槽（FIX-039）：
     * 按配方 {@code IngredientSpec} 槽位去重计数，防止同槽位第 2 种矿辞变体挤占其余未进机配料（如银螺栓）的最后空槽。
     */
    private int countOtherUnloadedItemTypes(ContainerSlotAdapter slots, ItemKey currentKey) {
        int currentSpecIdx = findConsumedSolidSpecIndex(currentKey);
        java.util.Set<Integer> countedSpecIdxs = new java.util.HashSet<>();
        int other = 0;
        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
            if (e.getValue() <= 0) continue;
            if (e.getKey().equals(currentKey)) continue;
            int specIdx = findConsumedSolidSpecIndex(e.getKey());
            if (specIdx >= 0) {
                if (specIdx == currentSpecIdx || !countedSpecIdxs.add(specIdx)) {
                    continue;
                }
                if (!isRecipeSpecPresentInSlots(slots.machineInputSlots, stage.recipe.inputs.get(specIdx))) {
                    other++;
                }
            } else if (!containsInSlots(slots.machineInputSlots, e.getKey())) {
                other++;
            }
        }
        int inputCatalysts = 0;
        for (ItemKey cat : run.catalystsToLoad) {
            if (!prefersSpecialSlotForCatalyst(cat)) {
                inputCatalysts++;
            }
        }
        return other + inputCatalysts;
    }

    /** 查找固体物品 {@code key} 在当前工序配方 {@code inputs} 中归属的消耗性固体配料下标（未命中返回 {@code -1}，FIX-039）。 */
    private int findConsumedSolidSpecIndex(ItemKey key) {
        if (key == null || stage == null || stage.recipe == null || stage.recipe.inputs == null) return -1;
        java.util.List<IngredientSpec> ins = stage.recipe.inputs;
        for (int i = 0; i < ins.size(); i++) {
            IngredientSpec sp = ins.get(i);
            if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
            if (sp.alternatives.get(0).isFluid()) continue;
            if (sp.accepts(key)) return i;
        }
        return -1;
    }

    /** 判断机器输入槽内是否已装有满足指定消耗性固体配料 {@code spec} 的任意矿辞变体（FIX-039）。 */
    private static boolean isRecipeSpecPresentInSlots(java.util.List<Slot> machineInputSlots,
                                                      IngredientSpec spec) {
        if (machineInputSlots == null || spec == null) return false;
        for (Slot s : machineInputSlots) {
            if (s == null || !s.getHasStack()) continue;
            ItemKey sk = ItemKeyAdapter.fromStack(s.getStack());
            if (sk != null && spec.accepts(sk)) {
                return true;
            }
        }
        return false;
    }

    /** 判断机器输入槽内是否已装有 {@code key} 本身或与 {@code key} 归属同一配方配料槽的其他矿辞变体（FIX-039）。 */
    private boolean isSameRecipeSpecAlreadyPresent(java.util.List<Slot> machineInputSlots, ItemKey key) {
        if (containsInSlots(machineInputSlots, key)) return true;
        int specIdx = findConsumedSolidSpecIndex(key);
        return specIdx >= 0 && isRecipeSpecPresentInSlots(machineInputSlots, stage.recipe.inputs.get(specIdx));
    }

    /**
     * [FIX-028]：若存在挂起的固体输入移动事务，先递减等待服务端槽位同步；倒计时结束后执行实测差额落账。
     *
     * @return {@code true} 表示仍在同步等待期内，调用方本 tick 应保持等待
     */
    private boolean awaitOrSettlePendingSolidInputMove(Minecraft mc) {
        if (pendingSolidInputEntry == null || pendingSolidInputKey == null) {
            return false;
        }
        if (pendingSolidSettleTicks > 0) {
            pendingSolidSettleTicks--;
            return true;
        }
        settlePendingSolidInputMove(mc);
        return false;
    }

    /** [FIX-028]：对比移动前后「玩家主背包 + 鼠标光标」中的同名固体总数，按实际进入机器的净减少量精确扣减待装填余量。 */
    private void settlePendingSolidInputMove(Minecraft mc) {
        pendingSolidSettleTicks = 0;
        if (pendingSolidInputEntry == null || pendingSolidInputKey == null) {
            return;
        }
        int after = countSolidInPlayerIncludingCursor(mc, pendingSolidInputKey);
        int actualLoaded = InputTopUpLogic.computeVerifiedSolidLoadedDelta(
                pendingSolidInvBefore, after, pendingSolidRequested);
        int prevNeed = pendingSolidInputEntry.getValue();
        if (actualLoaded > 0) {
            windowRecovery.onProgress();
            solidZeroMoveAttempts = 0;
            targetUnitsLoadedAsInputThisVisit += computeTargetUnitsContainedInInputStack(
                    pendingSolidSampleStack, stage.recipe.primaryOutput, actualLoaded);
            int remAfterMove = Math.max(0, prevNeed - actualLoaded);
            int nextVal = remAfterMove <= pendingSolidHoldBack ? 0 : remAfterMove;
            pendingSolidInputEntry.setValue(nextVal);
            if (actualLoaded < pendingSolidRequested) {
                GtnhRtsMod.LOG.info("[MachineProcess] Partial solid insert verified: {}x/{}x {} entered {} (remaining {})",
                        actualLoaded, pendingSolidRequested, pendingSolidInputKey.displayName, station.displayName, nextVal);
            }
        } else {
            solidZeroMoveAttempts++;
            GtnhRtsMod.LOG.debug("[MachineProcess] Solid insert yielded 0 delta for {} on {} (attempt {}/3)",
                    pendingSolidInputKey.displayName, station.displayName, solidZeroMoveAttempts);
        }
        pendingSolidInputEntry = null;
        pendingSolidInputKey = null;
        pendingSolidSampleStack = null;
        pendingSolidRequested = 0;
        pendingSolidHoldBack = 0;
    }

    /** 统计玩家主背包与当前鼠标光标所持物品栈中匹配 {@code key} 的固体物品总件数。 */
    private static int countSolidInPlayerIncludingCursor(Minecraft mc, ItemKey key) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null || key == null) return 0;
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, key)) {
                sum += st.stackSize;
            }
        }
        ItemStack cursor = mc.thePlayer.inventory.getItemStack();
        if (cursor != null && cursor.stackSize > 0 && ItemKeyAdapter.stackMatches(cursor, key)) {
            sum += cursor.stackSize;
        }
        return sum;
    }

    /**
     * 为待装填固体原料查找目标机器输入槽：当机器正在运行吞料且剩余空闲输入槽充足（{@code FIX-028}）时，
     * 优先投向空闲输入槽以避免部分堆叠槽同步竞态漏计；同时保留其他异种原料所需的保底空槽。
     */
    private static Slot findFreeMachineInputSlot(ContainerSlotAdapter slots, ItemKey key, int reserveEmptyForOtherTypes) {
        return findFreeMachineInputSlot(slots, key, reserveEmptyForOtherTypes, false, 1,
                containsInSlots(slots.machineInputSlots, key));
    }

    /**
     * 查找可装填 {@code key} 的机器固体输入槽（[FIX-028 / FIX-039]）：
     * 当机器正高速运转且半满槽已接近满组时，若存在无需预留给其他原料种类的富余空输入槽，则优先返回全新空槽以规避满叠同步回退；
     * 若同一配方配料槽的其他矿辞变体已进机（{@code sameSpecAlreadyPresent}），在空槽紧缺时严禁抢占其余未进机配料的保底空槽。
     */
    private static Slot findFreeMachineInputSlot(ContainerSlotAdapter slots,
                                                 ItemKey key,
                                                 int reserveEmptyForOtherTypes,
                                                 boolean machineActivelyWorking,
                                                 int neededCount,
                                                 boolean sameSpecAlreadyPresent) {
        boolean alreadyPresent = sameSpecAlreadyPresent || containsInSlots(slots.machineInputSlots, key);
        int emptyCount = 0;
        Slot firstEmpty = null;
        for (Slot s : slots.machineInputSlots) {
            if (!s.getHasStack()) {
                emptyCount++;
                if (firstEmpty == null) firstEmpty = s;
            }
        }
        Slot firstPartial = null;
        for (Slot s : slots.machineInputSlots) {
            ItemStack st = s.getStack();
            if (st != null && ItemKeyAdapter.stackMatches(st, key)
                    && InputTopUpLogic.hasPartialStackSpace(st.stackSize, st.getMaxStackSize())) {
                if (firstEmpty != null && InputTopUpLogic.shouldPreferEmptySlotOverActivePartial(
                        machineActivelyWorking, st.stackSize, st.getMaxStackSize(),
                        neededCount, emptyCount, alreadyPresent, reserveEmptyForOtherTypes)) {
                    return firstEmpty;
                }
                firstPartial = s;
                break;
            }
        }
        if (firstPartial != null) {
            return firstPartial;
        }
        if (firstEmpty == null) return null;
        // 当配方中还有其他不同种类的输入原料尚未分到空槽时，
        // 绝不允许机器内已有的同种物品抢占最后仅剩的空输入槽去放第 2 组！
        if (!InputTopUpLogic.canUseEmptyInputSlot(emptyCount, alreadyPresent, reserveEmptyForOtherTypes)) {
            return null;
        }
        return firstEmpty;
    }

    private Slot findSafeFuelInPlayerSlots(Minecraft mc, ContainerSlotAdapter slots) {
        return findSafeFuelInPlayerSlots(mc, slots, null);
    }

    private Slot findSafeFuelInPlayerSlots(Minecraft mc, ContainerSlotAdapter slots, ItemStack existingFuel) {
        if (existingFuel != null && existingFuel.stackSize >= existingFuel.getMaxStackSize()) {
            return null;
        }
        // 优先级 1：专用高效燃料（煤炭、木炭、焦煤、烈焰棒、岩浆桶）
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || !TileEntityFurnace.isItemFuel(st)) continue;
            if (existingFuel != null && !canStacksMerge(existingFuel, st)) continue;
            if (isDedicatedFuel(st) && availableUnprotectedCount(mc, st) > 0) {
                return s;
            }
        }
        // 优先级 2：仅限普通大宗原木/木板（严禁烧掉梯子、工具、木楼梯、树苗、木门、盾牌、箱子！）
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || !TileEntityFurnace.isItemFuel(st)) continue;
            if (existingFuel != null && !canStacksMerge(existingFuel, st)) continue;
            if (isSafeFallbackWoodFuel(st) && availableUnprotectedCount(mc, st) > 0) {
                return s;
            }
        }
        return null;
    }

    private static boolean canStacksMerge(ItemStack a, ItemStack b) {
        return a != null && b != null && a.getItem() == b.getItem()
                && (!a.getHasSubtypes() || a.getItemDamage() == b.getItemDamage())
                && ItemStack.areItemStackTagsEqual(a, b);
    }

    public static boolean isSafeFurnaceFuelStack(ItemStack stack) {
        return stack != null && TileEntityFurnace.isItemFuel(stack)
                && (isDedicatedFuel(stack) || isSafeFallbackWoodFuel(stack));
    }

    private static boolean isSafeFallbackWoodFuel(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String reg = String.valueOf(net.minecraft.item.Item.itemRegistry.getNameForObject(stack.getItem())).toLowerCase();
        return "minecraft:log".equals(reg) || "minecraft:log2".equals(reg) || "minecraft:planks".equals(reg);
    }

    /**
     * 汇总其余未完成阶段的实体原料预留表与当前机器阶段尚未装入固体输入槽的待投余量，生成实时受保护实体物品映射（FIX-040）。
     */
    private Map<ItemKey, Integer> buildLiveReservedSolidItems() {
        Map<ItemKey, Integer> live = new java.util.LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : protectedIngredients.entrySet()) {
            ItemKey k = e.getKey();
            int v = e.getValue() != null ? e.getValue() : 0;
            if (k != null && v > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                live.merge(k, v, Integer::sum);
            }
        }
        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
            ItemKey k = e.getKey();
            int v = e.getValue() != null ? e.getValue() : 0;
            if (k != null && v > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                live.merge(k, v, Integer::sum);
            }
        }
        return live;
    }

    private int availableUnprotectedCount(Minecraft mc, ItemStack sample) {
        ItemKey key = ItemKeyAdapter.fromStack(sample);
        if (key == null) return 0;
        int total = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && ItemKeyAdapter.stackMatches(st, key)) {
                total += st.stackSize;
            }
        }
        int reserved = 0;
        for (Map.Entry<ItemKey, Integer> e : buildLiveReservedSolidItems().entrySet()) {
            if (key.matches(e.getKey()) || e.getKey().matches(key)) {
                reserved += e.getValue();
            }
        }
        return Math.max(0, total - reserved);
    }

    private static boolean isDedicatedFuel(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String unloc = stack.getItem().getUnlocalizedName(stack);
        if (unloc == null) return false;
        String lower = unloc.toLowerCase();
        return lower.contains("coal") || lower.contains("charcoal") || lower.contains("coke")
                || lower.contains("blaze") || lower.contains("lava");
    }

    /**
     * [FIX-070]：当未绑定自动化产线的独立 GT 单方块机器开启了物品自动输出（{@code mItemTransfer}）并将成品弹入紧贴的相邻箱子时，
     * 在机器空闲且内部输出槽为空、工序尚未收齐目标产物的条件下，安全关闭当前机器容器并衔接打开该相邻缓存箱提取已弹出的成品。
     */
    private boolean tryBeginAdjacentAutoOutputHarvest(Minecraft mc,
                                                      BlockPos3 tpos,
                                                      boolean active,
                                                      ContainerSlotAdapter slots) {
        if (mc == null || mc.theWorld == null || station.type != StationType.GT_SINGLEBLOCK) {
            return false;
        }
        boolean anyOutInMachine = false;
        if (slots != null && slots.machineOutputSlots != null) {
            for (Slot os : slots.machineOutputSlots) {
                if (os != null && os.getHasStack()
                        && ItemKeyAdapter.stackMatches(os.getStack(), stage.recipe.primaryOutput)) {
                    anyOutInMachine = true;
                    break;
                }
            }
        }
        BlockPos3 adjChest =
                GtMachineInspector.getAutoOutputAdjacentInventoryPos(mc.theWorld, tpos);
        if (!AutoOutputHarvestPolicy.shouldHarvestAdjacentAutoOutputChest(
                adjChest != null && StorageAccessConfig.get().isStorageReadable(adjChest, null, stage.recipe.primaryOutput),
                stage.recipe.primaryOutput.isFluid(),
                active,
                run.collectedOutput,
                stage.expectedOutputCount,
                anyOutInMachine,
                run.loadedOnce,
                triedAdjacentAutoOutputThisVisit)) {
            return false;
        }
        settlePendingSolidInputMove(mc);
        triedAdjacentAutoOutputThisVisit = true;
        autoOutputChestPos = adjChest;
        autoOutputWalkAction = new WalkAndOpenAction(
                adjChest, station.displayName + " 自动输出缓存箱", nextTargetHint);
        autoOutputChestWindow = null;
        autoOutputSyncTicks = 0;
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        machineWindow = null;
        phase = Phase.AUTO_OUTPUT_CHEST_OPEN;
        return true;
    }

    @Override
    public String getStatusText() {
        if (phase == Phase.WALK_AND_OPEN) return walkAction.getStatusText();
        if (phase == Phase.AUTO_OUTPUT_CHEST_OPEN && autoOutputWalkAction != null) {
            return autoOutputWalkAction.getStatusText();
        }
        String verb = mode == Mode.LOAD_ONLY
                ? com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.loading", "Loading ")
                : (mode == Mode.COLLECT_OR_TOPUP
                        ? com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.collecting", "Collecting from ")
                        : com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.processing", "Processing in "));
        String unit = stage.recipe.primaryOutput.isFluid() ? "L " : "x ";
        return verb + station.displayName + " (" + run.collectedOutput + "/"
                + stage.expectedOutputCount + unit + stage.recipe.primaryOutput.displayName + ")";
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        walkAction.cancel(mc);
        if (autoOutputWalkAction != null) {
            autoOutputWalkAction.cancel(mc);
        }
        clicker.clear();
        // 取消动作时同步清理挂起的固体输入同步核验状态
        pendingSolidInputEntry = null;
        pendingSolidInputKey = null;
        pendingSolidSampleStack = null;
        pendingSolidRequested = 0;
        pendingSolidHoldBack = 0;
        pendingFluidTank = null;
        pendingFluidInputEntry = null;
        pendingFluidInputName = null;
        HeadlessContainerHelper.closeServerContainerSafely(mc);
    }

    /**
     * 返回给定 {@code recipe} 在单方块机器中实际进入流体输出槽的流体注册名。
     * 准确区分单元装流体配方（如 水 + 空单元 -> 氧气单元 [物品槽] + 2000L 氢气 [流体槽]）
     * 与直接流体输出配方（如 盐 -> 钠 + 氯气 [流体槽]）。
     */
    public static String getActualOutputTankFluid(RecipeStep recipe) {
        if (recipe == null) return null;
        // 直灌的主产物是满单元，但机器先把液体送进输出槽。提前检查异种残液，避免机器无法启动。
        if (recipe.recipeId.startsWith(InGameRecipeSource.CokeOvenBucketPolicy.GT_TANK_FILL_PREFIX)) {
            ItemKeyAdapter.ContainedFluidInfo fluid = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(recipe.primaryOutput);
            return fluid != null ? fluid.fluidName : ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(recipe.primaryOutput);
        }
        boolean consumesEmptyCell = false;
        for (IngredientSpec spec : recipe.inputs) {
            if (spec.isProgrammedCircuit || spec.nonConsumed) continue;
            for (ItemKey alt : spec.alternatives) {
                if (!alt.isFluid() && !ItemKeyAdapter.isDedicatedFluidComponentKey(alt.registryId, alt.meta, 1000)) {
                    String id = alt.registryId.toLowerCase();
                    String dn = alt.displayName.toLowerCase();
                    if (id.contains("itemfluidcell") || (id.contains("gt.metaitem.01") && alt.meta == 30000)
                            || dn.contains("empty cell") || dn.contains("fluid cell")) {
                        consumesEmptyCell = true;
                        break;
                    }
                }
            }
            if (consumesEmptyCell) break;
        }
        if (consumesEmptyCell) {
            for (RecipeStep.ItemAmount ex : recipe.extraOutputs) {
                if (ex.item.isFluid() && ex.count > 0) {
                    return ex.item.getFluidName();
                }
            }
        }
        if (recipe.primaryOutput.isFluid()) {
            return recipe.primaryOutput.getFluidName();
        }
        for (RecipeStep.ItemAmount ex : recipe.extraOutputs) {
            if (ex.item.isFluid() && ex.count > 0) {
                return ex.item.getFluidName();
            }
        }
        return null;
    }

    /** 返回运行 {@code batches} 批后进入单方块机器输出流体槽的总毫桶数（mB）。 */
    public static int getExpectedOutputTankFluidMb(RecipeStep recipe, int batches) {
        if (recipe == null || batches <= 0) return 0;
        if (recipe.recipeId.startsWith(InGameRecipeSource.CokeOvenBucketPolicy.GT_TANK_FILL_PREFIX)) {
            int unitMb = ItemKeyAdapter.getContainedFluidAmountSafe(recipe.primaryOutput, 1000);
            return (int) Math.min(Integer.MAX_VALUE, (long) unitMb * recipe.primaryOutputCount * batches);
        }
        String tankFluid = getActualOutputTankFluid(recipe);
        if (tankFluid == null) return 0;
        if (recipe.primaryOutput.isFluid() && tankFluid.equalsIgnoreCase(recipe.primaryOutput.getFluidName())) {
            return recipe.primaryOutputCount * batches;
        }
        for (RecipeStep.ItemAmount ex : recipe.extraOutputs) {
            if (ex.item.isFluid() && tankFluid.equalsIgnoreCase(ex.item.getFluidName())) {
                return ex.count * batches;
            }
        }
        return 0;
    }
}
