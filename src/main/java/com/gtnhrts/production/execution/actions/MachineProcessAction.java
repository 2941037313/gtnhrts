package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.TransferBalance;
import com.gtnhrts.production.execution.ItemMovements;
import com.gtnhrts.production.execution.ProductionRecorder;
import com.gtnhrts.production.execution.ProductionInventory;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.CutCornersFurnaceTiming;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.execution.MachineCleanupHelper;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.SolidifierCycle;
import com.gtnhrts.production.recipe.RockBreakerRecipes;
import com.gtnhrts.world.BlockPos3;

import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.value.sync.BooleanSyncValue;
import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.DrainResupply;
import com.gtnhrts.production.execution.actions.MachineTransfer.Kind;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.CursorReturn;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.interaction.click.GtCircuitHelper;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.window.IntegratedMachineSync;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.EnderIoMachine;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * 按以下三种模式之一执行单方块机器工序（GT5u 单方块机器或原版熔炉）：
 * <ul>
 *   <li>{@link Mode#LOAD_ONLY}：走过去 -> 打开界面 -> 配置虚拟编程电路 -> 装入模具/催化剂/物品/流体/燃料 -> 立即关窗离开，以便玩家并行操作其他机器！</li>
 *   <li>{@link Mode#COLLECT_OR_TOPUP}：折返走回 -> 打开界面 -> 收取已加工产物 -> 必要时补投剩余输入 -> 工序彻底完成后收回模具并清理残留流体槽 -> 关窗！</li>
 *   <li>{@link Mode#FULL}：面向极快配方（&lt;= 40 tick）的单次原地等待直通模式。</li>
 * </ul>
 */
public final class MachineProcessAction implements IExecutionStep.FluidCollector {
    public enum Mode {
        FULL,
        LOAD_ONLY,
        COLLECT_OR_TOPUP,
        RECLAIM_REMAINDER,
        RESTORE_TOOL, RESTORE_INPUT
    }

    /**
     * 可无头测试的纯 Java 原版熔炉燃料热值计算器（零 Minecraft 导入）。
     * 精确适配 GTNH 削弱后的木板/木制品燃烧时间（例如木板仅烧 75 tick，绝不强行按 >= 100 截断），
     * 并综合扣除炉内当前剩余燃烧 tick 数与燃料槽中已有燃料量。
     */
    public static final class FurnaceFuelLogic {
        private FurnaceFuelLogic() {}

        public static boolean coalFuel(ItemKey key) {
            if (key == null) return false;
            return switch (key.registryId.toLowerCase(java.util.Locale.ROOT)) {
                case "minecraft:coal" -> key.meta == 0 || key.meta == 1;
                case "railcraft:fuel.coke" -> key.meta == 0;
                case "gregtech:gt.metaitem.01" -> key.meta == 32539;
                default -> key.oreTags.contains("fuelCoke") || key.oreTags.contains("itemCoalCoke");
            };
        }

        public static int startingShortage(int need, boolean untouched, boolean attempted, int syncTicks) {
            return untouched && !attempted && syncTicks >= 10 ? Math.max(0, need) : 0;
        }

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

        static boolean blocksNextBatch(int stored, int capacity, int perBatch) {
            return stored > 0 && capacity > 0 && perBatch > 0 && (long) stored + perBatch > capacity;
        }

        /** 先补下一批原料，留在槽中的零头可以与下一批合装。不能因此堵住小槽或最后一批。 */
        static boolean keepPartialCell(int tankMb, int capacity, int perBatch, int neededMb, int cellMb,
                                       boolean moreInputOrActive, int idleTicks) {
            return tankMb > 0 && tankMb < cellMb && tankMb < neededMb
                    && perBatch > 0 && capacity - tankMb >= perBatch
                    && (moreInputOrActive || idleTicks < FLUID_SYNC_TICKS);
        }

        /** 生产中的液槽会一边排液一边补液。只认背包和光标收到的量，给分批同步留出时间。 */
        static int confirmedDrain(int expected, int before, int after, int ticksLeft) {
            int received = Math.max(0, after - before);
            return received < expected && ticksLeft > 0 ? -1 : received;
        }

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
                                                                   boolean primaryFluidInTank,
                                                                   boolean machineCurrentlyActive,
                                                                   int collectedSoFar,
                                                                   int expectedTotal,
                                                                   boolean anyOutputInMachineSlots,
                                                                   boolean loadedOnce,
                                                                   boolean alreadyTriedThisVisit) {
            return hasAdjacentAutoOutputChest
                    && !primaryFluidInTank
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
    private int machineWindowId;
    private Object machineConnection;
    private TileEntity machineTile;
    private Phase resumePhase;
    private final WindowRecovery windowRecovery = new WindowRecovery();
    private int windowChangeTicks;
    private int reopenedSyncTicks;
    private int rolledBackOutputTicks;
    private IntegratedMachineSync.Request localRefresh;
    private CursorReturn refreshedCursor;
    private boolean freshInventory, refreshingRemote;
    private boolean openedMachine;
    private MachineTransfer.Solid solid;
    private int inputRetries;
    private Slot rejectedInput;

    private void reselectSlot() {
        if (++inputRetries > 3) {
            inputRejected = true;
            failureReason = RtsI18n.zhEn("当前机器没有可用槽位", "No usable slot at this machine");
            phase = Phase.CLOSING;
        }
    }

    private static boolean takeable(Slot slot) {
        return !(slot.inventory instanceof net.minecraft.entity.player.InventoryPlayer bag)
                || slot.canTakeStack(bag.player);
    }
    private MachineTransfer.Fluid fluid;
    private FluidSlotSyncHandler fluidTank;
    private RefillSwitch refillSwitch;
    private WalkAndOpenAction refillReadback;
    private ClickReceipts.Hold refillFailure;
    private boolean cancelRefill;
    private int refillSlot, refillNet;
    private int visitCollected;
    private boolean loadedAnythingThisVisit;
    /** [FIX-029]：本次访问中是否已成功从机器输出流体槽抽出过任意流体（用于区分有效排液进展与空单元缺失停滞）。 */
    private boolean drainedAnyFluidThisVisit;
    private final Map<String, Integer> drainedMb = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private boolean triedTopUpThisVisit;
    private boolean triedFuelThisVisit;
    private final FurnaceWindow.Refresh furnaceRefresh = new FurnaceWindow.Refresh();
    private int collectSettleTicks;
    private int inlineWaitTicks;
    private int idleGraceTicks;
    private int totalWaitTicks;
    private int ticksSinceProgress;
    private int circuitSettleTicks, missingCircuitTicks;

    static boolean waitCircuitSlot(int ticks) { return ticks <= RECEIPT_TIMEOUT; }

    private Status retryCircuit(Minecraft mc, int required, int current) {
        if (circuitReopenRetries < 2 && !hasPendingTransfer() && clicker.isIdle()
                && !ClickReceipts.live().unsettled() && mc.thePlayer.inventory.getItemStack() == null) {
            circuitReopenRetries++;
            circuitAttempts = missingCircuitTicks = 0;
            circuitSettleTicks = FLUID_SYNC_TICKS;
            loggedOpen = false;
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            walkAction = machineOpen();
            resumePhase = Phase.CONFIGURE_CIRCUIT;
            phase = Phase.WALK_AND_OPEN;
            com.gtnhrts.FailureLog.event("电路 #" + required + " 尚未同步，重开原机 " + station.pos + " ×" + circuitReopenRetries);
            return Status.RUNNING;
        }
        failureReason = station.displayName + " @" + station.pos + " 电路 #" + required
                + " 未确认，读数=" + current + "，重开=" + circuitReopenRetries;
        if (mayHaveInputsInMachine() || !run.hasUntouchedInputs()) throw unresolved(failureReason);
        inputRejected = true;
        phase = Phase.CLOSING;
        return Status.RUNNING;
    }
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
    private int collectedBeforeChest;
    private AdjacentOutput adjacentOutput = new AdjacentOutput();
    private int cleanupDrainAttempts;
    private int catalystPickupAttempts;
    private int dieSyncTicks;
    private final SolidifierFinish solidifierFinish = new SolidifierFinish();
    private int missingInputSyncTicks;
    private static final int INPUT_SLOT_SYNC_TICKS = 20;
    private int blockedInputTicks;
    private boolean inputRejected;
    private static final int FLUID_SYNC_TICKS = 12;
    private static final int RECEIPT_TIMEOUT = 40;
    private String fluidSupplyDetail = "";
    private int returnSyncWait;
    private int missingFluidSyncTicks;
    private boolean checkingPreviousDrain;
    private int partialCellIdleTicks;
    private int drainZeroAttempts;
    private boolean sawOutputFluidWaitingForCells;
    private boolean fluidTankFullThisPass;
    private int fluidRetries;
    private ItemKey reselectInput;
    private final java.util.Set<String> creditedInitialTankFluids = new java.util.HashSet<>();
    /** [FIX-034]：本轮流式装填访问中手头已投完的固体原料键集合（跳过已投完项以继续装填同一配方的其他输入）。 */
    private final java.util.Set<ItemKey> exhaustedSolidInputsThisVisit = new java.util.HashSet<>();
    private String failureReason = "";
    private boolean revisitLoadedMachine;
    private int permissionCheckTicks;

    public boolean revisitLoadedMachine() { return revisitLoadedMachine; }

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
        this.walkAction = machineOpen();
        // 复机回访可能停在固体入机之后、首次投液之前。跳过旧货核算，仍按原 run 的余量补投。
        if (run.restartVisits > 0 && !restoring()) {
            loadedAnythingThisVisit = true;
            resumePhase = Phase.INSERT_INPUTS;
        }
    }

    private com.gtnhrts.world.RemoteMteGuiProbe.Read pickupRead;
    private boolean checkedPickup, stillProcessing;

    /** A timer can be early. Check the assigned machine before leaving for an empty output. */
    private Status checkPickup(Minecraft mc) {
        if (checkedPickup || mode != Mode.COLLECT_OR_TOPUP || phase != Phase.WALK_AND_OPEN || !run.loadedOnce
                || station.type != StationType.GT_SINGLEBLOCK || run.boundLine != null || run.isComplete()
                || run.hasRemainingInputsToLoad() || run.interruptedTransfer != null || run.outputDrainReceipt != null
                || !run.outputBoxes.isEmpty() || !run.outputTanks.isEmpty() || run.outputBlockedByInventory
                || run.checkingOldOutputs || hasPendingTransfer() || restarting || resumePhase != null) return null;
        if (pickupRead == null) {
            var live = GtWindowStatus.live(station);
            if (live != null && (live.interrupted() || !live.outputs().isEmpty())) {
                checkedPickup = true;
                return null;
            }
            if (live != null && run.progressing() && run.waitingForFirstOutput()) return Status.DONE;
            pickupRead = new com.gtnhrts.world.RemoteMteGuiProbe.Read(station.getTelemetryPos(),
                    "machineActive", "powerSwitch", "progressTime", "maxProgressTime", "itemAutoOutput", "fluidAutoOutput");
        }
        if (pickupRead.pending(mc, (sync, window) -> {
            if (!Boolean.TRUE.equals(sync.received(window, "machineActive"))
                    || Boolean.FALSE.equals(sync.received(window, "powerSwitch"))
                    || Boolean.TRUE.equals(sync.received(window, "itemAutoOutput"))
                    || Boolean.TRUE.equals(sync.received(window, "fluidAutoOutput"))
                    || !(sync.received(window, "progressTime") instanceof Number progress)
                    || !(sync.received(window, "maxProgressTime") instanceof Number total)
                    || progress.intValue() < 0 || progress.intValue() >= total.intValue()) return;
            var p = station.getTelemetryPos();
            var slots = ContainerSlotAdapter.inspect(window, station, mc.theWorld.getTileEntity(p.x, p.y, p.z));
            if (stage.recipe.primaryFluidInTank()) {
                var tanks = FluidGuiHelper.findFluidHandlers(window);
                stillProcessing = tanks.stream().anyMatch(h -> h.canDrainSlot())
                        && tanks.stream().noneMatch(h -> h.canDrainSlot() && h.getValue() != null && h.getValue().amount > 0);
            } else {
                stillProcessing = !slots.machineOutputSlots.isEmpty() && !slots.machineOutputSlots.stream().anyMatch(Slot::getHasStack)
                        && com.gtnhrts.interaction.window.ChestWindowSync.received(window);
            }
        })) return Status.RUNNING;
        checkedPickup = true;
        if (!stillProcessing) return null;
        run.everSawActivity = run.sawActive = true;
        return Status.DONE;
    }

    private WalkAndOpenAction machineOpen() {
        return station.type == StationType.GT_SINGLEBLOCK && (run.boundLine == null || run.usesMachineIo()) && !restoring()
                ? WalkAndOpenAction.powerMachine(station.pos, station.displayName, nextTargetHint, false)
                : new WalkAndOpenAction(station.pos, station.displayName, nextTargetHint);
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

    /** Client-side observations only. Do not infer power loss from a missing active bit. */
    public boolean waitingWithoutProgress() {
        return phase == Phase.WAIT_AND_COLLECT && !lastObservedMachineActive && ticksSinceProgress >= 100;
    }

    public boolean hasObservedInputs() { return lastObservedInputSlotsNonEmpty; }

    private String machineProblem(Container open, boolean previous) {
        if (!previous && run.boundLine == null && stage.recipe.primaryFluidInTank() && !run.isComplete()) {
            com.gtnhrts.FailureLog.event(com.gtnhrts.FailureLog.describe(
                    () -> AdjacentOutput.fluidTrace(Minecraft.getMinecraft(), run, open)));
        } else if (!previous && run.boundLine == null && !stage.recipe.primaryOutput.isFluid() && !run.isComplete()) {
            com.gtnhrts.FailureLog.event(com.gtnhrts.FailureLog.describe(
                    () -> AdjacentOutput.itemTrace(Minecraft.getMinecraft(), run, open)));
        }
        if (!previous && !run.isComplete()) for (var entry : stage.consumedInputs.entrySet()) {
            if (!entry.getKey().isFluid()) continue;
            com.gtnhrts.FailureLog.event(com.gtnhrts.FailureLog.describe(() -> {
                String name = entry.getKey().getFluidName();
                var tank = FluidGuiHelper.findInputTankFor(open, name);
                return "输入液 " + name + " 计划=" + entry.getValue() + " 原有=" + run.getInitialStandingInputFluidMb(name)
                        + " 实投=" + run.getPouredInputFluidMb(name) + " 槽内="
                        + (tank == null ? "未读到" : FluidGuiHelper.getFluidAmountInTank(tank, name))
                        + " 待投=" + run.remainingFluidsToLoad.getOrDefault(entry.getKey(), 0);
            }));
        }
        String reason = GtWindowStatus.single(walkAction.readings(), open, run, previous,
                ownsStop || run.castingSwitch != null && run.castingSwitch.stopped);
        return previous || run.outputReceiver == null || run.isComplete() ? reason
                : reason + AdjacentOutput.receiverHint(Minecraft.getMinecraft(), run, open);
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
    private boolean isExtruder() {
        return station.type == StationType.GT_SINGLEBLOCK && "gt.recipe.extruder".equals(stage.recipe.machineId);
    }

    private int missingForFirstExtruderBatch() {
        if (!isExtruder() || run.loadedOnce || run.remainingItemsToLoad.size() != 1) return 0;
        Map.Entry<ItemKey, Integer> input = run.remainingItemsToLoad.entrySet().iterator().next();
        int total = stage.consumedInputs.get(input.getKey());
        int batch = 1 + (total - 1) / Math.max(1, stage.batches);
        return Math.max(0, batch - (total - input.getValue()));
    }

    private record ShortInput(ItemKey key, int loaded, int required, boolean onHand) {}

    /** 看本单已确认的投料，不用会被机器随时消耗的当前槽量。可替代的矿辞材料合算一批。 */
    private ShortInput shortInput(ContainerSlotAdapter slots) {
        if (station.type != StationType.GT_SINGLEBLOCK || run.isComplete() || run.usesExternalInput()) return null;
        int batches = Math.max(1, stage.batches);
        int next = Math.min(batches, 1 + run.collectedOutput / Math.max(1, run.primaryPerBatch()));
        var held = stage.recipe.inventoryOnlyContainer();
        ShortInput missing = null;
        for (var entry : run.remainingItemsToLoad.entrySet()) {
            ItemKey key = entry.getKey();
            if (entry.getValue() <= 0 || !run.directInput(key) || key.isSmelteryFluid()) continue;
            if (held != null && held.accepts(key)) continue;
            int spec = findConsumedSolidSpecIndex(key);
            long total = 0, loaded = 0;
            for (var other : run.remainingItemsToLoad.entrySet()) {
                ItemKey material = other.getKey();
                if (!key.equals(material) && (spec < 0 || findConsumedSolidSpecIndex(material) != spec)) continue;
                int planned = stage.consumedInputs.getOrDefault(material, 0);
                total += planned;
                loaded += planned - other.getValue();
            }
            // 概率消耗原料可以连续用多批，不能按已收的产量反推其消耗量。
            if (spec >= 0 && stage.recipe.inputs.get(spec).consumptionChance < 10000) {
                if (loaded >= stage.recipe.inputs.get(spec).count) continue;
            } else if (loaded * batches >= total * next) continue;
            int planned = stage.consumedInputs.getOrDefault(key, entry.getValue());
            var shortage = new ShortInput(key, planned - entry.getValue(), planned,
                    findMatchingPlayerSlot(slots, key) != null);
            if (shortage.onHand) return shortage;
            if (missing == null) missing = shortage;
        }
        return missing;
    }

    /** 原地等候与回访都沿用原工序，只补足开下一批仍缺且身上没有的材料。 */
    private boolean returnForMissingInput(Minecraft mc, ShortInput shortage) {
        if (run.boundLine != null || run.usesExternalInput() || station.type != StationType.GT_SINGLEBLOCK
                || run.isComplete() || sawOutputFluidWaitingForCells || run.outputDrainReceipt != null) return false;
        if (shortage != null) {
            if (shortage.onHand) return false;
            run.missingCarriedInput = shortage.key;
        } else {
            for (var input : run.remainingFluidsToLoad.entrySet()) {
                var key = input.getKey();
                if (input.getValue() <= 0 || FluidGuiHelper.countFluidInPlayerInventory(mc, key.getFluidName()) > 0)
                    continue;
                run.requestFluidIfShort(key, false);
                if (run.waitingForInput()) break;
            }
        }
        if (!run.waitingForInput()) return false;
        run.emptyCollectVisits = 0;
        phase = Phase.CLOSING;
        return true;
    }

    private String inputProblem(ShortInput input) {
        String why = input.onHand ? RtsI18n.zhEn("输入槽无法接收 ", "Input slot cannot accept ")
                : RtsI18n.zhEn("待补原料未到背包 ", "Missing top-up in inventory ");
        return why + input.key.displayName + RtsI18n.zhEn("，已投 ", ", loaded ")
                + input.loaded + "/" + input.required + " @" + station.pos;
    }

    private MachineToolLoans toolLoans;
    private boolean reinstalled;

    public MachineProcessAction withToolLoans(MachineToolLoans tools) {
        toolLoans = tools;
        return this;
    }

    private boolean interchangeable(Minecraft mc, ContainerSlotAdapter slots, Slot slot) {
        if (toolLoans == null || toolLoans.has(run) || station.type != StationType.GT_SINGLEBLOCK
                || !initialVisit() || mayHaveInputsInMachine() || stage.requiredTools.size() != 1
                || slot == null || slot == slots.circuitSlot || slot == slots.fuelSlot || !slot.getHasStack()
                || !slot.canTakeStack(mc.thePlayer) || stage.recipe.resident(slot.getStack())
                || matchingInput(slot.getStack()) != null || isInstalledTool(slot.getStack())) return false;
        var needed = stage.requiredTools.get(0);
        var replacement = findMatchingPlayerSlot(slots, needed);
        if (replacement == null || !replacement.canTakeStack(mc.thePlayer)) return false;
        String machine = stage.recipe.machineId;
        var sample = replacement.getStack().copy();
        sample.stackSize = 1;
        return MachineToolLoans.toolFor(machine, needed, sample)
                && MachineToolLoans.toolFor(machine, ItemKeyAdapter.fromStack(slot.getStack()), slot.getStack());
    }

    private Status removeInstalledTool(Minecraft mc, Container open, ContainerSlotAdapter slots) {
        if (toolLoans == null || station.type != StationType.GT_SINGLEBLOCK || !initialVisit()
                || mayHaveInputsInMachine() || stage.requiredTools.size() != 1) return Status.DONE;
        Slot old = null;
        for (var slot : slots.machineInputSlots) {
            if (interchangeable(mc, slots, slot)) {
                old = slot;
                break;
            }
        }
        if (old == null && interchangeable(mc, slots, slots.specialSlot)) old = slots.specialSlot;
        if (old == null) return Status.DONE;
        if (!sameMachine(mc) || isStationWorking(machineTile) || run.isDirectSolidifier() && !emptyMoldTank(open)) {
            occupiedBeforeLoad = true;
            failureReason = RtsI18n.zhEn("原工具还在使用 · ", "Installed tool in use · ") + station.pos;
            return Status.FAILED;
        }
        if (!MachineCleanupHelper.canPlayerReceive(slots, old.getStack())) return closeForOffload();
        beginTake(mc, open, old, Kind.UNMOUNT, ItemKeyAdapter.fromStack(old.getStack()));
        return Status.RUNNING;
    }

    private boolean isInstalledTool(ItemStack stack) {
        if (stack == null || stack.stackSize != 1) return false;
        if (!isExtruder() && !("gt.recipe.laserengraver".equals(stage.recipe.machineId)
                && MachineToolLoans.lens(ItemKeyAdapter.fromStack(stack))) && !(run.isDirectSolidifier() && stage.requiredTools.size() == 1
                && stage.consumedInputs.size() == 1 && stage.consumedInputs.keySet().iterator().next().isFluid()))
            return false;
        for (ItemKey input : stage.consumedInputs.keySet()) {
            if (ItemKeyAdapter.stackMatches(stack, input)) return false;
        }
        for (ItemKey die : stage.requiredTools) {
            if (die.meta != ItemKey.WILDCARD_META && ItemKeyAdapter.stackMatches(stack, die)) return true;
        }
        return false;
    }

    // 只承认当前工序已选定的消耗品。模具、容器和同矿辞的其他变体不能抵扣配方用量。
    ItemKey matchingInput(ItemStack stack) {
        if (stack == null || !simpleMachine()) return null;
        var heldContainer = stage.recipe.inventoryOnlyContainer();
        for (ItemKey key : run.remainingItemsToLoad.keySet()) {
            if (key.isSmelteryFluid() || (heldContainer != null && heldContainer.accepts(key))) continue;
            if (ItemKeyAdapter.stackMatches(stack, key)) return key;
        }
        return null;
    }

    private boolean initialVisit() {
        // 暂停可能发生在清旧料时。调度器以回访模式恢复，仍须先清完旧货再进入本单投料。
        return mode != Mode.COLLECT_OR_TOPUP || run.checkingOldOutputs;
    }

    private Map<ItemKey, Integer> liveInputs(ContainerSlotAdapter slots) {
        Map<ItemKey, Integer> present = new LinkedHashMap<>();
        for (Slot slot : slots.machineInputSlots) {
            if (slot == slots.circuitSlot || slot == slots.fuelSlot || !slot.getHasStack()) continue;
            ItemKey material = matchingInput(slot.getStack());
            if (material != null) present.merge(material, slot.getStack().stackSize, Integer::sum);
        }
        return present;
    }

    private void creditExistingInputs(ContainerSlotAdapter slots) {
        if (!simpleMachine() || run.boundLine != null || !initialVisit()
                || run.loadedOnce || loadedAnythingThisVisit) return;
        var present = liveInputs(slots);
        if (run.creditInitialSolids(present)) {
            com.gtnhrts.FailureLog.event("复用机器已有原料 @" + station.pos + " 现有=" + present
                    + " 还需投料=" + run.remainingItemsToLoad);
        }
    }

    private MachineInputLoans inputLoans;
    private java.util.function.BiConsumer<ItemStack, ItemStack> carrierChanged;

    public void onCarrierChange(java.util.function.BiConsumer<ItemStack, ItemStack> observer) {
        carrierChanged = observer;
    }
    private java.util.function.BooleanSupplier spare;
    private java.util.function.Supplier<Map<ItemKey, Integer>> demand;
    private boolean inputRestored, checkedCustody;

    public boolean restoring() { return mode == Mode.RESTORE_INPUT || mode == Mode.RESTORE_TOOL; }
    public boolean inputRestored() { return inputRestored; }

    public void withInputLoans(MachineInputLoans loans, java.util.function.BooleanSupplier spare,
                               java.util.function.Supplier<Map<ItemKey, Integer>> demand) {
        this.inputLoans = loans;
        this.spare = spare;
        this.demand = demand;
    }

    private boolean working(Minecraft mc, ContainerSlotAdapter slots, TileEntity tile) {
        if (station.type == StationType.VANILLA_FURNACE) {
            var furnace = FurnaceWindow.read(slots, tile, isLitFurnace(mc, station.getTelemetryPos()));
            // 火焰可持续到下一份原料入炉。只保护正在推进的这一份。
            return furnace.cooking() && furnace.cookTicks() > 0;
        }
        return isStationWorking(tile) || run.isWorkingInWorld(mc);
    }

    private boolean simpleMachine() {
        return station.type == StationType.GT_SINGLEBLOCK || station.type == StationType.VANILLA_FURNACE
                || station.type == StationType.ENDER_IO;
    }

    static boolean allowDisplacement(boolean working, boolean bound, boolean loaded, boolean spare) {
        return !working && !bound && !loaded && !spare;
    }

    private boolean yieldingOldBatch, powerChecked, ownsStop, restarting;
    private int retryStartTicks, restartAttempts, oldIdleTicks, oldVisitTicks;
    private boolean yieldingRestart;

    public boolean yieldingRestart() { return yieldingRestart; }

    private void parkRestart(boolean closed, boolean absent) {
        String detail = closed ? RtsI18n.zhEn("复机后回读仍为关闭，请检查工作开关和控制覆盖板",
                "Still switched off after restart. Check the switch and control covers")
                : absent ? RtsI18n.zhEn("本次界面未找到工作开关，请核对机型和开关",
                "No switch found in this GUI. Check machine type and switch")
                : RtsI18n.zhEn("多次开窗未收到工作开关读数，请打开原机核对",
                "No switch reading after reopening. Check the original machine");
        ownsStop = restarting = false;
        phase = Phase.CLOSING;
        String reason = station.displayName + " @" + station.pos + " · " + detail;
        com.gtnhrts.FailureLog.event(reason + " window=" + machineWindowId + " phase=" + mode);
        if (!mayHaveInputsInMachine() && run.hasUntouchedInputs()) {
            inputRejected = true;
            failureReason = reason;
        } else if (++run.restartVisits <= 2 && failureReason.isEmpty()) {
            yieldingRestart = true;
        } else {
            failureReason = reason + RtsI18n.zhEn("，已保留原机投料记录", ". Input receipts retained");
        }
    }
    private TileEntity stoppedTile;

    public boolean yieldingOldBatch() { return yieldingOldBatch; }
    /** 暂停时只交回无在途交互的原窗口。保留动作与投料回执，继续时重新读取开关。 */
    public void releaseSwitchWindow(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || stoppedTile == null
                || hasPendingTransfer() || solid != null || fluid != null || !clicker.isIdle()
                || ClickReceipts.live().unsettled() || mc.thePlayer.inventory.getItemStack() != null
                || HeadlessContainerHelper.isPlayerOwnedWindow(mc) || !sameMachine(mc)) return;
        readBackPower(mc);
        ownsStop = restarting = false;
    }

    public boolean takingOver() { return run.waitingOldBatch || stoppedTile != null; }

    private Status deferBeforeLoad(String reason) {
        occupiedBeforeLoad = true;
        failureReason = reason + " @" + station.pos;
        return Status.FAILED;
    }

    private void readBackPower(Minecraft mc) {
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        reopenMachine();
        powerChecked = false;
    }

    // 只在新开且核实过归属的窗口读取。按钮写入时会乐观地改客户端缓存。
    private boolean verifyPower(Minecraft mc, Container open) {
        if (powerChecked || station.type != StationType.GT_SINGLEBLOCK || run.boundLine != null
                || restoring() || run.castingSwitch != null || refillSwitch != null) return true;
        var state = MachinePower.pending(mc, station, machineTile);
        var power = powerSwitch(open);
        boolean beforeLoad = initialVisit() && !mayHaveInputsInMachine() && inputLoans != null;
        if (state == null && (!beforeLoad || power == null)) {
            run.restartVisits = 0;
            ownsStop = restarting = false;
            stoppedTile = null;
            return true;
        }

        // 物品槽和工作开关分别同步。已投批次退避时仍保留原机和原回执。
        if (power == null || !walkAction.powerSynced(open)) {
            if (!hasPendingTransfer() && recheckInputWindow(mc)) return false;
            if (!beforeLoad && !hasPendingTransfer() && clicker.isIdle()
                    && !ClickReceipts.live().unsettled() && mc.thePlayer.inventory.getItemStack() == null) {
                if (++retryStartTicks >= 20) parkRestart(false, power == null);
            } else if (beforeLoad && !hasPendingTransfer()) {
                switchUnread = true;
                failureReason = station.displayName + " @" + station.pos + RtsI18n.zhEn(
                        " · 重开窗口后仍未收到工作开关读数", " · No switch reading after reopening");
                phase = Phase.CLOSING;
                ownsStop = restarting = false;
            }
            return false;
        }
        blockedInputTicks = 0;
        if (power.getBoolValue()) {
            if (state != null) MachinePower.done(station.pos);
            run.restartVisits = 0;
            ownsStop = restarting = false;
            stoppedTile = null;
            if (state == MachinePower.State.STOPPING) {
                run.waitingOldBatch = false;
                occupiedBeforeLoad = true;
                failureReason = RtsI18n.zhEn("停机未生效，等待原机空闲 ", "Stop not applied, waiting for idle ") + station.pos;
                phase = Phase.CLOSING;
                return false;
            }
        } else if (state == null || state == MachinePower.State.UNVERIFIED || state == MachinePower.State.CHECK_FLUID) {
            // 首次同步可能正好撞上开关更新。只在没投过料的原窗复读，不动玩家的开关。
            if (state == null && ++retryStartTicks < 5) return false;
            inputRejected = true;
            ownsStop = restarting = false;
            failureReason = (state == null ? station.displayName + RtsI18n.zhEn(
                    " 工作开关已关闭，尚未投料，请开启或换机 ", " Switch off. No inputs loaded. Enable or use another machine ")
                    : state == MachinePower.State.CHECK_FLUID
                    ? RtsI18n.zhEn("续装余液未核实，请检查液位后手动复机 ", "Check remaining fluid before restarting manually ")
                    : RtsI18n.zhEn("无法确认原机或停机回执，请手动核对开关 ", "Check machine identity and switch manually "))
                    + station.pos;
            phase = Phase.CLOSING;
            return false;
        } else {
            stoppedTile = machineTile;
            ownsStop = true;
            if (state == MachinePower.State.STARTING) {
                // 一次新窗口只发一次复机。再次关闭回读时退避，不能重放已投物料。
                if (++retryStartTicks < 10) return false;
                if (++restartAttempts > 1) {
                    parkRestart(true, false);
                    return false;
                }
                retryStartTicks = 0;
                restarting = false;
                restart(mc, open);
                return false;
            }
            if (state == MachinePower.State.STOPPING)
                MachinePower.record(mc, station, machineTile, MachinePower.State.STOPPED);
        }
        powerChecked = true;
        return true;
    }

    private boolean restart(Minecraft mc, Container open) {
        if (!ownsStop || restarting) return false;
        var power = powerSwitch(open);
        if (power == null || stoppedTile != machineTile || !sameMachine(mc))
            throw unresolved("无法核对接手前的工作开关");
        restarting = true;
        MachinePower.record(mc, station, machineTile, MachinePower.State.STARTING);
        if (!power.getBoolValue()) power.setBoolValue(true);
        readBackPower(mc);
        return true;
    }

    private Status waitForOldBatch(Minecraft mc, Container open, ContainerSlotAdapter slots, TileEntity te) {
        run.waitingOldBatch = true;
        var gt = te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity machine ? machine : null;
        int progress = gt != null ? gt.getProgress() : station.type == StationType.VANILLA_FURNACE
                ? FurnaceWindow.read(slots, te, isLitFurnace(mc, station.getTelemetryPos())).cookTicks() : 0;
        if (gt != null) {
            var observations = com.gtnhrts.world.WorkshopObservations.get();
            observations.watch(station);
            var sample = observations.sample(station);
            if (sample != null && !sample.conflict() && sample.current().work().progress() != null)
                progress = sample.current().work().progress();
        }
        if (gt == null && progress >= 0 && progress < run.oldProgress && ++run.oldCycles >= 3) {
            failureReason = "旧料连续开工，请检查外接漏斗或管道 @" + station.pos;
            inputRejected = true;
            phase = Phase.CLOSING;
            return Status.RUNNING;
        }
        if (progress > 0 && progress > run.oldProgress) run.oldStalledTicks = 0;
        else run.oldStalledTicks++;
        run.oldProgress = progress;

        var power = gt == null || station.type != StationType.GT_SINGLEBLOCK ? null : powerSwitch(open);
        // GT 在供能断续时将进度置为 -100，关闭工作开关后不会恢复这段倒计时。
        boolean recovering = gt != null && (progress < 0 || GtWindowStatus.stuttering(walkAction.readings(), open, station));
        if (recovering && ownsStop && restart(mc, open)) return Status.RUNNING;
        if (!recovering && !ownsStop && power != null && power.getBoolValue() && sameMachine(mc)
                && run.castingSwitch == null && refillSwitch == null) {
            if (!MachinePower.record(mc, station, te, MachinePower.State.STOPPING))
                return deferBeforeLoad("无法保存工作开关状态");
            stoppedTile = te;
            power.setBoolValue(false);
            MachinePower.sentStop(station.pos, te);
            readBackPower(mc);
            return Status.RUNNING;
        }
        Status cleanup = clearOldOutputs(mc, open, slots);
        if (cleanup != Status.DONE) return cleanup;
        if (!ownsStop && power == null && (gt != null && progress == 0 && run.oldStalledTicks >= 40
                || gt == null && run.oldStalledTicks >= 100))
            return deferBeforeLoad("等待原机完成现有加工");
        if (gt != null && run.oldStalledTicks >= Math.max(200, run.waitLimit(true))) {
            failureReason = machineProblem(open, true);
            inputRejected = true;
            phase = Phase.CLOSING;
            return Status.RUNNING;
        }
        if (++oldVisitTicks >= 40 && (gt != null || mode == Mode.LOAD_ONLY && allowLeaveEarly && progress > 0
                && run.oldStalledTicks < 40)) {
            yieldingOldBatch = true;
            phase = Phase.CLOSING;
        }
        return Status.RUNNING;
    }

    private Status checkOccupancy(Minecraft mc, Container open, ContainerSlotAdapter slots, TileEntity te) {
        if (oldOutputs.hasPendingTransfer()) {
            var status = clearOldOutputs(mc, open, slots);
            return status == Status.DONE ? Status.RUNNING : status;
        }
        if (mayHaveInputsInMachine() || !initialVisit() || !simpleMachine()
                && (station.type != StationType.RAILCRAFT_COKE_OVEN || !RtsConfig.avoidBusyMachines)) return Status.DONE;
        if (station.type == StationType.GT_SINGLEBLOCK && inputLoans != null && run.boundLine == null) {
            var layout = GtMachineInspector.inspectSlotLayout(te);
            if (layout == null || layout.outputCount > 0 && slots.machineOutputSlots.isEmpty()
                    || layout.inputCount > 0 && slots.machineInputSlots.isEmpty()) {
                if (recheckInputWindow(mc)) return Status.RUNNING;
                inputRejected = true;
                failureReason = "重开后仍无法识别机器的实际输入输出槽 @" + station.pos;
                phase = Phase.CLOSING;
                return Status.RUNNING;
            }
        }
        if (!checkedCustody && simpleMachine() && inputLoans != null && run.boundLine == null && sameMachine(mc)) {
            MachineCustody.recover(mc, inputLoans, run, te, demand);
            checkedCustody = true;
        }
        boolean active = working(mc, slots, te)
                || station.type == StationType.GT_SINGLEBLOCK
                && te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt
                && (gt.getProgress() < 0 || GtWindowStatus.stuttering(walkAction.readings(), open, station));
        var tank = station.type == StationType.GT_SINGLEBLOCK ? conflictingInputTank(open) : null;
        boolean liquid = tank != null && !MachineTransfer.leftByUs(te, open, tank);
        var candidates = slots.machineInputSlots.stream().filter(s -> s != slots.fuelSlot && s != slots.circuitSlot
                && s.getHasStack() && !stage.recipe.resident(s.getStack()) && !isInstalledTool(s.getStack())
                && !interchangeable(mc, slots, s)).toList();
        Slot item = MachineCleanupHelper.findConflictingInputSlot(candidates, stage.consumedInputs,
                stage.requiredTools, slots.circuitSlot);
        if (!active && run.waitingOldBatch && !(station.type == StationType.VANILLA_FURNACE && item != null)) {
            // 结束标志、机器输出槽和自动输出箱可能分帧到达。
            if (++oldIdleTicks < 6) return Status.RUNNING;
            run.waitingOldBatch = false;
            run.oldStalledTicks = 0;
            run.oldProgress = -1;
            if (!run.outputBoxes.isEmpty()) {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                run.outputBoxesChecked = false;
                adjacentOutput = new AdjacentOutput();
                reopenMachine();
                return Status.RUNNING;
            }
        }
        if (!active && !liquid && item == null) return Status.DONE;
        boolean alternative = inputLoans != null && !ownsStop && !run.waitingOldBatch && spare.getAsBoolean();
        boolean allowed = active ? !alternative && run.boundLine == null
                : allowDisplacement(active, run.boundLine != null, mayHaveInputsInMachine(), alternative);
        if (!simpleMachine() || inputLoans == null || !allowed) {
            return deferBeforeLoad(active ? "机器仍在加工，等待空闲"
                    : liquid ? "输入槽内有其他流体" : "输入槽内有其他物品");
        }
        if (active) {
            oldIdleTicks = 0;
            return waitForOldBatch(mc, open, slots, te);
        }
        if (!sameMachine(mc) || te != machineTile || station.type == StationType.VANILLA_FURNACE
                && !(te instanceof TileEntityFurnace) || working(mc, slots, te)) return Status.RUNNING;
        Status cleanup = clearOldOutputs(mc, open, slots);
        if (cleanup != Status.DONE) return cleanup;
        if (item != null) {
            if (run.displacedSlots.getOrDefault(item.getSlotIndex(), 0) >= 2) {
                inputRejected = true;
                failureReason = "原输入槽反复被外部补满，请检查漏斗或管道 @" + station.pos;
                phase = Phase.CLOSING;
                return Status.RUNNING;
            }
            var stack = item.getStack();
            var key = ItemKeyAdapter.fromStack(stack);
            if (key == null || !item.canTakeStack(mc.thePlayer) || !item.isItemValid(stack)) {
                if (recheckInputWindow(mc)) return Status.RUNNING;
                inputRejected = true;
                failureReason = "原输入槽不可安全取放，已保留原物品 @" + station.pos;
                phase = Phase.CLOSING;
                return Status.RUNNING;
            }
            if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, stack))
                throw unresolved(HotItemSafetyHelper.carrierWarning(stack));
            if (!CraftGridBatch.canReclaim(List.of(item), slots.playerSlots)) {
                oldOutputs.needsSpace = true;
                failureReason = RtsI18n.zhEn("暂挪物品需要背包空间", "Free inventory space for displaced inputs");
                return closeForOffload();
            }
            run.beforePreviousOutput(mc);
            beginTake(mc, open, item, Kind.STORE_INPUT, key);
            return Status.RUNNING;
        }
        var cur = tank.getValue();
        if (tank.isPhantom() || tank.getFluidTank() == null || !canClearInput(run, tank.canDrainSlot(), drainZeroAttempts)) {
            if (recheckInputWindow(mc)) return Status.RUNNING;
            inputRejected = true;
            failureReason = "无法安全抽取原输入槽流体 " + cur.getFluid().getName() + " @" + station.pos;
            phase = Phase.CLOSING;
            return Status.RUNNING;
        }
        int tankIndex = FluidGuiHelper.findFluidHandlers(open).indexOf(tank);
        if (cur.amount > run.displacedLevel.getOrDefault(tankIndex, Integer.MAX_VALUE)
                && run.displacedSlots.merge(-1 - tankIndex, 1, Integer::sum) >= 2) {
            inputRejected = true;
            failureReason = "输入罐反复被外部补满，请检查供液管道 @" + station.pos;
            phase = Phase.CLOSING;
            return Status.RUNNING;
        }
        run.displacedLevel.put(tankIndex, cur.amount);
        if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, ItemKey.fluid(cur.getFluid().getName())))
            throw unresolved(RtsI18n.zhEn("暂存流体需要防热或防寒装备 · ", "Heat or frost protection required · ")
                    + cur.getFluid().getName());
        var fit = run.drainSupply.selectInput(mc, station.pos, slots, tank, powerSwitch(open) != null,
                buildLiveReservedSolidItems(), demand.get(), inputLoans);
        if (fit == null) {
            run.drainSupply.requestInput(station.pos, cur);
            phase = Phase.CLOSING;
            return Status.RUNNING;
        }
        if (ItemKeyAdapter.isEmptyFluidContainer(fit.source().getStack())) {
            var stored = ItemKeyAdapter.getContainedFluid(fit.filled());
            var empty = stored == null ? null : MachineTransfer.Fluid.returnEmpty(fit.filled(), stored);
            if (empty == null || !ClickPrediction.sameKind(empty, fit.source().getStack()))
                throw unresolved("无法确认暂存容器能原样倒空，请更换容器");
        }
        // 每次只装一个容器，避免把不同装量或不同来源的容器混成同一笔借件。
        int baseline = MachineTransfer.carried(mc.thePlayer.inventory, fit.filled());
        if (!beginFluidDrainClick(mc, open, fit, tank, cur, fit.unitMb(), true)) return closeForOffload();
        fluid.displaced = true;
        fluid.resultBefore = baseline;
        run.beforePreviousOutput(mc);
        return Status.RUNNING;
    }

    private boolean occupiedBeforeLoad;
    private boolean switchUnread;
    private final IdleOutputCleanup oldOutputs = new IdleOutputCleanup();
    private int furnaceSyncTicks;
    private int startingFuelTicks;
    private boolean fetchedStartingFuel;

    public int needsStartingFuelTicks() { return startingFuelTicks; }

    public MachineProcessAction afterFuelFetch(Map<ItemKey, Integer> reserved) {
        var next = new MachineProcessAction(run, mode, allowLeaveEarly, reserved).withNextTargetHint(nextTargetHint);
        next.fetchedStartingFuel = true;
        return next;
    }
    private int enderIoSyncTicks;

    private Status checkEnderIo(Container open, TileEntity tile, ContainerSlotAdapter slots) {
        if (station.type != StationType.ENDER_IO || !run.hasRemainingInputsToLoad()) return Status.DONE;
        var window = ContainerSlotAdapter.enderIoWindow(open, station, tile);
        String reason = EnderIoFeed.check(stage, tile, window, slots.playerSlots);
        if (reason == null) {
            enderIoSyncTicks = 0;
            return Status.DONE;
        }
        if (++enderIoSyncTicks < 10) return Status.RUNNING;
        failureReason = reason + " @" + station.pos;
        phase = Phase.CLOSING;
        return Status.RUNNING;
    }

    public boolean needsOldOutputSpace() {
        return oldOutputs.needsSpace;
    }

    private Status clearOldOutputs(Minecraft mc, Container open, ContainerSlotAdapter slots) {
        if (!initialVisit() || mayHaveInputsInMachine() || run.boundLine != null) return Status.DONE;
        Status status = oldOutputs.tick(mc, open, slots, clicker, station.getTelemetryPos(), run);
        if (status == Status.FAILED) {
            if (oldOutputs.hasPendingTransfer()) throw unresolved(oldOutputs.failure);
            if (oldOutputs.unavailableSlot && recheckInputWindow(mc)) return Status.RUNNING;
            inputRejected = oldOutputs.unavailableSlot;
            failureReason = oldOutputs.failure;
        }
        return status;
    }

    /** 世界缓存不一定有服务器的炉内燃料，必须等开窗后核对。至少能烧完一份才放入第一件原料。 */
    private Status checkStartingFuel(Minecraft mc, ContainerSlotAdapter slots, TileEntity te) {
        if (station.type != StationType.VANILLA_FURNACE || mayHaveInputsInMachine()
                || !initialVisit() || run.boundLine != null) return Status.DONE;
        FurnaceWindow furnace = FurnaceWindow.read(slots, te, isLitFurnace(mc, station.getTelemetryPos()));
        ItemStack fuel = slots.fuelSlot == null ? null : slots.fuelSlot.getStack();
        int rate = fuel == null ? 0 : TileEntityFurnace.getItemBurnTime(fuel);
        int need = furnace.fuelDeficit(1, stage.recipe.durationTicks, rate);
        if (need <= 0) return Status.DONE;
        var reserve = buildLiveReservedSolidItems();
        for (Slot slot : slots.playerSlots) {
            ItemStack st = slot.getStack();
            if (!isSafeFurnaceFuelStack(st) || fuel != null && !canStacksMerge(fuel, st)) continue;
            int keep = ProductionJob.FluidContainerReservationPolicy.consumeMatchingReservation(
                    reserve, ItemKeyAdapter.fromStack(st), st.stackSize);
            need = (int) Math.max(0L, need - (long) (st.stackSize - keep) * TileEntityFurnace.getItemBurnTime(st));
            if (need == 0) return Status.DONE;
        }
        if (++furnaceSyncTicks < 10) return Status.RUNNING;
        startingFuelTicks = FurnaceFuelLogic.startingShortage(need,
                fuel == null && slots.fuelSlot != null && run.hasUntouchedInputs() && !hasPendingTransfer(),
                fetchedStartingFuel, furnaceSyncTicks);
        failureReason = "熔炉 @" + station.pos + " 首次投料前还缺 " + need + " tick 可用燃料，已保留原料";
        return Status.FAILED;
    }

    /** 首次接近失败或空机持续拒收时才能换机。已有抵扣、在途转移和绑定产线都不能改派。 */
    public boolean canReassignBeforeLoad() {
        return preLoadFailure() != null;
    }

    @Override public PreLoadFailure preLoadFailure() {
        boolean unreachable = phase == Phase.WALK_AND_OPEN && !openedMachine && walkAction.failedBeforeOpen();
        if (run.boundLine != null || hasPendingTransfer() || mode == Mode.COLLECT_OR_TOPUP || resumePhase != null
                || mayHaveInputsInMachine() || !run.hasUntouchedInputs() || toolLoans != null && toolLoans.has(run)) return null;
        return unreachable ? PreLoadFailure.NO_PATH : switchUnread ? PreLoadFailure.UNREAD
                : inputRejected ? PreLoadFailure.MACHINE : null;
    }

    public boolean occupiedBeforeLoad() {
        return occupiedBeforeLoad;
    }

    /** 等待槽位同步，仍不齐就走现有的原机重开流程，保留已经确认的投料。 */
    private boolean recheckInputWindow(Minecraft mc) {
        if (++blockedInputTicks <= INPUT_SLOT_SYNC_TICKS) return true;
        if (windowRecovery.attempts != 0 || hasPendingTransfer() || !clicker.isIdle()
                || ClickReceipts.live().unsettled() || mc.thePlayer.inventory.getItemStack() != null) return false;
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        if (HeadlessContainerHelper.getOpenServerContainer(mc) == machineWindow) return false;
        blockedInputTicks = 0;
        return true;
    }

    /** 整机同步执行或首次投料时，这台机器还可能没有登记到并行队列。 */
    public boolean mayHaveInputsInMachine() {
        return loadedAnythingThisVisit || run.restartVisits > 0 || run.creditedInputs || run.loadedOnce || !run.catalystsLoaded.isEmpty()
                || run.interruptedTransfer != null || solid != null && solid.kind.loading
                || fluid != null && fluid.input != null;
    }

    /** 留足整批成品的空间。只有确实会从机器取出的模具才需要背包格。 */
    static boolean roomForCasting(int free, int count, int maxStackSize, boolean moldStays) {
        if (count <= 0 || maxStackSize <= 0 || free <= 0) return false;
        int outputSlots = moldStays ? free : free - 1;
        return (long) outputSlots * Math.min(64, maxStackSize) >= count;
    }

    private boolean roomForCasting(ContainerSlotAdapter slots, boolean cellOnCursor, boolean moldStays) {
        ItemStack output = ItemKeyAdapter.toStack(stage.recipe.primaryOutput);
        // The slot just vacated by the full cell is already reserved for the empty one.
        int free = FluidGuiHelper.countFreePlayerSlots(slots) - (cellOnCursor ? 1 : 0);
        return output != null && roomForCasting(free, stage.expectedOutputCount, output.getMaxStackSize(), moldStays);
    }

    /** 仅跟踪本单亲自操作的工作开关，不能把别人的停机当成自己的。 */
    public static final class CastingSwitch {
        private final TileEntity tile;
        private final String name;
        private final int surplus;
        private boolean stopped;
        private boolean ordinary;

        private CastingSwitch(TileEntity tile, String name, int surplus) {
            this.tile = tile;
            this.name = name;
            this.surplus = surplus;
        }
    }

    static BooleanSyncValue powerSwitch(Container open) {
        if (!(open instanceof ModularContainer gui) || gui.getSyncManager() == null) return null;
        var panel = gui.getSyncManager().getMainPSM();
        return panel == null ? null : panel.findSyncHandlerNullable("powerSwitch", BooleanSyncValue.class);
    }

    /** 只有本操作关过的开关才允许恢复。setBoolValue 会立即改本地缓存，确认必须来自新窗口。 */
    static final class RefillSwitch {
        private boolean owned, restoring, sent;
        private int ticks;

        private boolean send(BooleanSyncValue power, boolean on) {
            sent = true;
            power.setBoolValue(on);
            return false;
        }

        boolean stop(BooleanSyncValue power) {
            sent = false;
            if (!power.getBoolValue()) return true;
            if (!owned) {
                owned = true;
                return send(power, false);
            }
            if (++ticks >= 20) throw new ClickReceipts.Hold("未确认机器停机，已停止续装");
            if (ticks == 10) send(power, false);
            return false;
        }

        boolean restore(BooleanSyncValue power) {
            sent = false;
            if (!owned) return true;
            if (!restoring) {
                restoring = true;
                ticks = 0;
                return send(power, true);
            }
            if (power.getBoolValue()) {
                owned = false;
                return true;
            }
            if (++ticks >= 20) throw new ClickReceipts.Hold("未确认恢复开机，请核对原机工作开关");
            if (ticks == 10) send(power, true);
            return false;
        }
    }

    private boolean waitingForStop = true;

    private void reopenForPower(Minecraft mc) {
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        refillReadback = WalkAndOpenAction.blueprintMachine(station.pos, station.displayName, "powerSwitch");
    }

    /** 重新开窗只核对同一方块、同一连接、同一物理槽。中间两拍始终在同一窗口。 */
    private Status advanceRefill(Minecraft mc) {
        var pos = station.getTelemetryPos();
        if (machineConnection != mc.getNetHandler() || machineTile == null || machineTile.isInvalid()
                || machineTile != mc.theWorld.getTileEntity(pos.x, pos.y, pos.z))
            throw unresolved("续装原机或连接已更换，请核对工作开关");
        if (refillReadback != null) {
            Status status = refillReadback.tick(mc);
            if (status == Status.RUNNING) return status;
            if (status != Status.DONE) throw unresolved("无法重开原机确认工作开关 " + refillReadback.getFailureReason());
            refillReadback = null;
            machineWindow = HeadlessContainerHelper.getOpenServerContainer(mc);
            machineWindowId = machineWindow == null ? -1 : machineWindow.windowId;
        }
        if (!sameMachine(mc) || HeadlessContainerHelper.isPlayerOwnedWindow(mc))
            throw unresolved("续装窗口已变化，请核对工作开关");
        var power = powerSwitch(machineWindow);
        if (power == null) throw unresolved("无法读取原机工作开关");
        if (!cancelRefill && refillFailure == null && refillNet == 0) {
            try {
                if (waitingForStop) {
                    fluidTank = fluid.reopen(machineWindow);
                    Slot slot = ContainerSlotAdapter.inspect(machineWindow, station, machineTile).playerSlots.stream()
                            .filter(candidate -> candidate.getSlotIndex() == refillSlot).findFirst().orElse(null);
                    if (fluidTank == null || !fluid.sameFluid(fluidTank) || isStationWorking(machineTile)
                            || FluidGuiHelper.getFluidAmountInTank(fluidTank, fluid.name) != fluid.tankBefore
                            || slot == null || !slot.canTakeStack(mc.thePlayer) || !ClickPrediction.same(slot.getStack(), fluid.source)
                            || !fluid.before.equals(fluid.read(mc)) || mc.thePlayer.inventory.getItemStack() != null) {
                        cancelRefill = true;
                        return Status.RUNNING;
                    }
                    if (refillSwitch.stop(power)) {
                        waitingForStop = false;
                        beginFluidSlotClick(mc, machineWindow, slot, fluidTank);
                    } else if (refillSwitch.sent) reopenForPower(mc);
                    return Status.RUNNING;
                }
                if (fluid.sent == 0 && (power.getBoolValue() || isStationWorking(machineTile)
                        || clicker.hasQueuedOps() && (!fluid.origin.canTakeStack(mc.thePlayer)
                        || !ClickPrediction.same(fluid.origin.getStack(), fluid.source)))) {
                    cancelRefill = true;
                    return Status.RUNNING;
                }
                if (power.getBoolValue() || isStationWorking(machineTile)) throw unresolved("续装期间机器已启动");
                if (fluid.displaced && (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, fluid.result)
                        || !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, ItemKey.fluid(fluid.name))))
                    throw unresolved("续装期间防热或防寒状态已变化");
                if (!clicker.isIdle()) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                if (ownsStop && fluid.sent == 0 && !fluid.returningCursor
                        && MachinePower.pending(mc, station, machineTile) != MachinePower.State.CHECK_FLUID)
                    MachinePower.record(mc, station, machineTile, MachinePower.State.CHECK_FLUID);
                refillNet = fluid.advanceRefill(mc, machineWindow, fluidTank, clicker);
                if (refillNet < 0 && fluid.sent == 0) {
                    cancelRefill = true;
                    refillNet = 0;
                }
                if (refillNet == 0) return Status.RUNNING;
            } catch (ClickReceipts.Hold failure) {
                refillFailure = failure;
            }
        }
        if (cancelRefill || refillFailure != null) {
            if (fluid.sent == 0 && !fluid.returningCursor) {
                clicker.clear();
                fluid.returningCursor = true;
            }
            // 未抽回的额外液体可能触发下一炉。只有确认无额外投料时才允许自动复机。
            if (fluid.sent > 0 && (!safeToRestart() || clicker.hasQueuedOps()))
                throw unresolved(refillFailure.getMessage() + "，请核对液位和工作开关");
            if (!clicker.isIdle()) {
                clicker.tick(mc);
                return Status.RUNNING;
            }
            var cursor = mc.thePlayer.inventory.getItemStack();
            if (cursor != null && !ClickPrediction.same(cursor, fluid.source)
                    && !ClickPrediction.same(cursor, fluid.refill.intermediate()) && !ClickPrediction.same(cursor, fluid.result))
                throw unresolved("续装中止，光标已变化，请核对工作开关");
            if (!clicker.ensureCursorEmpty(mc, machineWindow)) {
                clicker.tick(mc);
                return Status.RUNNING;
            }
        }
        if (!refillSwitch.restore(power)) {
            if (refillSwitch.sent) reopenForPower(mc);
            return Status.RUNNING;
        }
        refillSwitch = null;
        if (ownsStop) MachinePower.record(mc, station, machineTile, MachinePower.State.STOPPED);
        if ((cancelRefill || refillFailure != null) && fluid.sent == 0) {
            cancelRefill = false;
            refillFailure = null;
            waitingForStop = false;
            discardUnsentFluid();
            return Status.RUNNING;
        }
        if (refillFailure != null) throw refillFailure;
        settleFluid(mc, refillNet);
        refillNet = 0;
        return Status.RUNNING;
    }

    private boolean safeToRestart() {
        return fluid.sent == 0 || refillNet > 0 || fluidTank != null && fluid.sameFluid(fluidTank)
                && FluidGuiHelper.getFluidAmountInTank(fluidTank, fluid.name) <= fluid.tankBefore;
    }

    private boolean switchNeeded() {
        return SolidifierCycle.needsSwitch(station, stage.recipe);
    }

    private static int serverPing(Minecraft mc) {
        if (mc.isIntegratedServerRunning()) return 0;
        var net = mc.getNetHandler();
        if (net == null || net.playerInfoList == null) return -1;
        String self = mc.thePlayer.getCommandSenderName();
        for (Object entry : net.playerInfoList) {
            if (entry instanceof net.minecraft.client.gui.GuiPlayerInfo info && self.equals(info.name))
                return info.responseTime > 0 ? info.responseTime : -1;
        }
        return -1;
    }

    private boolean controlReady(BooleanSyncValue power) {
        return power == null ? !switchNeeded() : power.getBoolValue();
    }

    /** 与开窗时的模具、输入槽和实际累积扣液量绑定。先关工作开关，然后才处理光标和成品。 */
    private void watchCastingSwitch(Container open) {
        var control = run.castingSwitch;
        // 归还借用工具/原料时，沿用的是借出记录，不能拿旧的投液控制去操作归还窗口。
        if (control == null || restoring() || control.stopped) return;
        if (control.ordinary) {
            // 不能用投液前的低液位关机。先等整只单元的空满转换与背包回执。
            if (run.borrowedMb <= 0) return;
            var tank = FluidGuiHelper.findInputTankFor(open, control.name);
            if (tank == null || tank.getFluidTank() == null) return;
            int left = FluidGuiHelper.getFluidAmountInTank(tank, control.name);
            if (left == 0 && (!run.isComplete() || !emptyMoldTank(open))) return;
            if (!run.finishCellAt(left) || left == 0) return;
            stopCasting(open, control, left);
            return;
        }
        var input = FluidGuiHelper.findInputTankFor(open, control.name);
        int left = input == null ? 0 : FluidGuiHelper.getFluidAmountInTank(input, control.name);
        if (left > control.surplus) return;
        // 开窗的旧液位不能当作末批已扣液。若延迟后只剩零头，等实际收货再认这一读数。
        if (left <= run.getInitialStandingInputFluidMb(control.name) && !run.isComplete()) return;
        if (input == null && !emptyMoldTank(open)) return;
        stopCasting(open, control, left);
    }

    private void stopCasting(Container open, CastingSwitch control, int left) {
        if (machineTile != control.tile) throw unresolved("控量停机前原机器已更换");
        var power = powerSwitch(open);
        if (power == null) throw unresolved("控量停机时未找到工作开关，余液 " + left + " L");
        if (!power.getBoolValue()) throw unresolved("机器已被外部关闭，请核对开关和余液");
        com.gtnhrts.FailureLog.event("本单控量停机 @" + station.pos + " 余液=" + left + " L 目标=" + control.surplus
                + " L 实收=" + run.collectedOutput + "/" + run.expectedHarvest());
        power.setBoolValue(false);
        control.stopped = true;
        GtnhRtsMod.LOG.info("[CastingSwitch] Stopped {} with {} L, expected {} L", station.pos, left, control.surplus);
    }

    private void restoreCastingSwitch(Minecraft mc, Container open, ContainerSlotAdapter slots) {
        var control = run.castingSwitch;
        var power = powerSwitch(open);
        if (power == null || control.tile != machineTile || !sameMachine(mc)
                || !control.stopped && !(control.ordinary && power.getBoolValue())
                || !control.ordinary && !run.solidifierSettled || !run.isComplete() || run.hasFluidReturns()
                || !emptyMoldTank(open) || isStationWorking(machineTile))
            throw unresolved("未核实余液，不恢复机器开关");
        if (run.mountedMold != null && !removableMold(mc, slots))
            throw unresolved("原机模具已变化，不恢复固化器开关");
        if (control.stopped && !power.getBoolValue()) power.setBoolValue(true);
        run.castingSwitch = null;
        com.gtnhrts.FailureLog.event("本单控量结束 @" + station.pos + " 已收=" + run.collectedOutput
                + " 已清余液，开关=" + power.getBoolValue());
        GtnhRtsMod.LOG.info("[CastingSwitch] Restored {} after collecting output and draining fluid", station.pos);
    }

    public boolean meteringCell() {
        return refillSwitch != null || run.castingSwitch != null || run.watchingMold() || fluid != null && fluid.watchMold && fluid.sent > 0;
    }

    public boolean canFinishLoading() {
        return phase == Phase.INSERT_INPUTS && run.boundLine == null && !meteringCell() && !hasPendingTransfer()
                && solid == null && fluid == null && clicker.isIdle() && run.hasRemainingInputsToLoad();
    }

    public boolean hasPendingTransfer() {
        return refillSwitch != null || localRefresh != null || refreshedCursor != null || run.interruptedTransfer != null || run.outputDrainReceipt != null
                || solid != null && solid.attempted || fluid != null && fluid.sent > 0
                || adjacentOutput.hasPendingTransfer() || oldOutputs.hasPendingTransfer();
    }

    /** 保留发出时的证据，不在 cancel 中对预测状态记账，也不带回旧点击。 */
    public static final class InterruptedTransfer {
        private final MachineTransfer.Solid solid;
        private final MachineTransfer.Fluid fluid;
        private final Phase phase;
        private final boolean previousDrain, loaded, checkingOldOutputs, verifyPower;
        private boolean restartRequested;
        private final TileEntity tile;
        private final Object connection;
        private final java.util.Set<String> credited;

        private InterruptedTransfer(MachineProcessAction action) {
            tile = action.machineTile;
            connection = action.machineConnection;
            solid = action.solid;
            fluid = action.fluid;
            verifyPower = action.refillSwitch != null && action.refillSwitch.owned;
            phase = action.resumePhase != null ? action.resumePhase : action.phase;
            previousDrain = action.checkingPreviousDrain;
            loaded = action.loadedAnythingThisVisit;
            checkingOldOutputs = action.run.checkingOldOutputs;
            credited = java.util.Set.copyOf(action.creditedInitialTankFluids);
        }

        private void restore(MachineProcessAction action) {
            action.machineTile = tile;
            action.machineConnection = connection;
            action.solid = solid;
            action.fluid = fluid;
            action.resumePhase = phase;
            if (verifyPower)
                action.walkAction = WalkAndOpenAction.blueprintMachine(action.station.pos, action.station.displayName, "powerSwitch");
            action.checkingPreviousDrain = previousDrain;
            action.loadedAnythingThisVisit = loaded;
            action.run.checkingOldOutputs = checkingOldOutputs;
            action.creditedInitialTankFluids.addAll(credited);
        }
    }

    @Override
    public int drainedFluidMb(String fluidName) {
        return drainedMb.getOrDefault(fluidName, 0);
    }

    public ActiveMachineRun getRun() {
        return run;
    }

    private Phase finishStalledVisit(ContainerSlotAdapter slots) {
        if (!canRevisit()) return Phase.RETRIEVE_AND_CLEANUP;
        var left = liveInputs(slots);
        var sample = GtWindowStatus.live(station);
        String contents = left.isEmpty() ? RtsI18n.zhEn("输入槽已无本单原料", "No order inputs left")
                : RtsI18n.zhEn("机内剩余 ", "Still in machine ") + left.entrySet().stream()
                .map(entry -> entry.getKey().displayName + " ×" + entry.getValue())
                .collect(java.util.stream.Collectors.joining(", "));
        for (ItemKey tool : stage.requiredTools) {
            var installed = findLoadedCatalystSlot(slots, tool);
            contents += " · " + tool.displayName + (installed != null ? RtsI18n.zhEn("已装入", " installed")
                    : findMatchingPlayerSlot(slots, tool) != null ? RtsI18n.zhEn("仍在背包", " still in inventory")
                    : RtsI18n.zhEn("未在机器或背包找到", " missing from machine and inventory"));
        }
        if (!station.isBronzeSteam() && !station.isHighPressureSteam()
                && sample != null && sample.power() != null && sample.power().stored() != null
                && (sample.power().capacity() == null || sample.power().capacity() > 0))
            contents += RtsI18n.zhEn(" · 储能 ", " · Stored energy ") + sample.power().stored()
                    + (sample.power().capacity() == null ? "" : "/" + sample.power().capacity()) + " EU";
        failureReason += " · " + contents;
        com.gtnhrts.FailureLog.event("原机待收 " + station.pos + " " + contents + " 待投=" + run.remainingItemsToLoad);
        // Keep tooling in the machine. Resume this run, including any earlier delivery.
        revisitLoadedMachine = true;
        return Phase.CLOSING;
    }

    private boolean canRevisit() {
        return station.type == StationType.GT_SINGLEBLOCK && run.boundLine == null && run.loadedOnce
                && !run.isComplete() && !run.checkingOldOutputs && !run.hasRemainingInputsToLoad()
                && !run.isDirectSolidifier() && !run.watchingMold() && run.castingSwitch == null
                && stage.recipe.outputChance >= 10000 && !stage.recipe.hasChancedInputs();
    }

    public Mode getMode() {
        return mode;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (station != null && !run.directOperationPermitted()) {
            if (hasPendingTransfer()) throw unresolved("工作站权限已变化");
            var rules = com.gtnhrts.world.StorageAccessConfig.get();
            var access = rules.stationAccess(station, null);
            if ((access == com.gtnhrts.world.StorageAccessConfig.Access.UNKNOWN
                    || access == com.gtnhrts.world.StorageAccessConfig.Access.OUT_OF_RANGE
                    || access == com.gtnhrts.world.StorageAccessConfig.Access.NOT_LISTED)
                    && ++permissionCheckTicks <= 20) return Status.RUNNING;
            String reason = com.gtnhrts.production.recipe.StationDiagnostics.restriction(station, rules, null);
            if (reason.isEmpty()) reason = RtsI18n.zhEn("产线已接管或端口绑定已变化，请检查产线设置",
                    "Line ownership or ports changed. Check line settings");
            failureReason = station.displayName + " · " + reason + " @" + station.pos;
            revisitLoadedMachine = canRevisit();
            return Status.FAILED;
        }
        permissionCheckTicks = 0;
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }

        if (mode == Mode.RESTORE_INPUT && !inputRestored && !hasPendingTransfer() && solid == null && fluid == null) {
            var pos = station.getTelemetryPos();
            if (mc.theWorld.blockExists(pos.x, pos.y, pos.z)
                    && !inputLoans.rebind(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z))) {
                failureReason = RtsI18n.zhEn("原机器已更换或拆除", "Machine replaced or removed");
                return Status.FAILED;
            }
        }
        if (refillSwitch != null) return advanceRefill(mc);
        if (!openedMachine && run.interruptedTransfer != null && resumePhase == null) {
            run.interruptedTransfer.restore(this);
        }
        if (!openedMachine && run.interruptedTransfer == null && run.outputDrainReceipt != null) {
            return pollOutputDrain();
        }
        var pickupStatus = checkPickup(mc);
        if (pickupStatus != null) return pickupStatus;
        if (mode != Mode.RECLAIM_REMAINDER && !restoring() && !run.outputBoxesChecked) {
            Status status = adjacentOutput.prepare(mc, run);
            if (status == Status.FAILED) failureReason = adjacentOutput.failure;
            if (status != Status.DONE) return status;
        }
        // 仅在真正操作机器自身容器的阶段校验 machineWindow；前往/读取相邻自动输出箱期间严禁误判机器关窗重开（FIX-070）
        if (AutoOutputHarvestPolicy.requiresOpenMachineWindow(phase.name()) || restarting && phase == Phase.CLOSING) {
            Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
            if (open != machineWindow || open == null || open.windowId != machineWindowId) {
                if (localRefresh != null || refreshedCursor != null) throw unresolved("核对投料时机器窗口已变化");
                boolean trackedTransfer = solid != null || fluid != null;
                if (!trackedTransfer && !hasPendingTransfer() && open != null) return Status.RUNNING;
                boolean busyWindow = open != null || mc.thePlayer.inventory.getItemStack() != null;
                // 关窗回包期间光标物品可能还没归位。等待时完全不点击，也不接管别的窗口。
                if (busyWindow && ++windowChangeTicks <= 12) return Status.RUNNING;
                boolean canDiscard = InputTopUpLogic.canDiscardWindowClicks(
                        clicker.hasQueuedOps(), trackedTransfer, false);
                if (oldOutputs.hasPendingTransfer() || !canDiscard || (trackedTransfer && busyWindow)) {
                    throw unresolved("核对物料时机器窗口已变化");
                }
                if (busyWindow || !windowRecovery.tryReopen()) {
                    if (hasPendingTransfer()) throw unresolved("无法重开原机器窗口");
                    failureReason = station.displayName + " GUI closed during " + phase
                            + " (otherWindow=" + (open != null) + ", cursorOccupied="
                            + (mc.thePlayer.inventory.getItemStack() != null) + ", queued="
                            + clicker.hasQueuedOps() + ", reopens=" + windowRecovery.attempts + ")";
                    return Status.FAILED;
                }
                reopenMachine();
                return Status.RUNNING;
            }
            windowChangeTicks = 0;
            if (station.type == StationType.ENDER_IO) {
                var pos = station.getTelemetryPos();
                if (machineTile == null || mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != machineTile
                        || ContainerSlotAdapter.enderIoWindow(open, station, machineTile) == null) {
                    String reason = RtsI18n.zhEn("Ender IO 窗口、槽位或机器已变化",
                            "Ender IO window, slots or machine changed");
                    if (!hasPendingTransfer() && recheckInputWindow(mc)) return Status.RUNNING;
                    if (hasPendingTransfer() || mayHaveInputsInMachine()) throw unresolved(reason);
                    inputRejected = true;
                    failureReason = reason;
                    return Status.FAILED;
                }
            }
            if (station.type == StationType.GT_SINGLEBLOCK) {
                BlockPos3 p = station.getTelemetryPos();
                if (!(machineTile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt)
                        || machineTile.isInvalid() || mc.theWorld.getTileEntity(p.x, p.y, p.z) != machineTile
                        || gt.getMetaTileID() != station.metaTileId) throw unresolved("窗口所属机器已更换");
            }
            if (mc.getNetHandler() != machineConnection || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                    || !IdleOutputCleanup.matchesWindow(mc, open, station.getTelemetryPos())) {
                throw unresolved("窗口与原机器不符");
            }
            if (reopenedSyncTicks > 0) {
                // 强制取消不能在旧窗口等待回包。恢复订单后先核对自己关过的开关，再结算，绝不重发液槽点击。
                var interrupted = run.interruptedTransfer;
                if (interrupted != null && interrupted.verifyPower) {
                    var power = powerSwitch(open);
                    if (power == null) throw unresolved("重开后无法读取工作开关");
                    if (!power.getBoolValue()) {
                        fluidTank = fluid.reopen(open);
                        if (interrupted.restartRequested || !safeToRestart()
                                || MachinePower.pending(mc, station, machineTile) == MachinePower.State.CHECK_FLUID)
                            throw unresolved("续装中断后未确认复机，请核对余液和工作开关");
                        interrupted.restartRequested = true;
                        power.setBoolValue(true);
                        HeadlessContainerHelper.closeServerContainerSafely(mc);
                        walkAction = WalkAndOpenAction.blueprintMachine(station.pos, station.displayName, "powerSwitch");
                        resumePhase = phase;
                        phase = Phase.WALK_AND_OPEN;
                        return Status.RUNNING;
                    }
                }
                boolean checkingPickup = solid != null && solid.kind == Kind.OUTPUT;
                if (!reconcileReopened(mc, open)) {
                    if (--reopenedSyncTicks > 0) return Status.RUNNING;
                    throw unresolved(solid != null && solid.kind == Kind.OUTPUT
                            ? outputMismatch(mc, "重开后仍未核实收货") : "重开时无法确认上次物料转移");
                }
                reopenedSyncTicks = 0;
                run.interruptedTransfer = null;
                if (checkingPickup) return Status.RUNNING;
            }
            // 换窗后先结算已发出的点击。工作开关回包晚到不能让上一笔回执永远等在这里。
            if (!verifyPower(mc, open)) return Status.RUNNING;
            watchCastingSwitch(open);
            if (solid != null && advanceSolid(mc, open)) return Status.RUNNING;
            if (fluid != null && advanceFluid(mc, open)) return Status.RUNNING;
            windowRecovery.onSyncedTick();
        }
        switch (phase) {
            case WALK_AND_OPEN: {
                Status st = walkAction.tick(mc);
                if (st == Status.FAILED) {
                    if (hasPendingTransfer()) throw unresolved(walkAction.getFailureReason());
                    failureReason = walkAction.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    machineWindow = HeadlessContainerHelper.getOpenServerContainer(mc);
                    machineWindowId = machineWindow == null ? -1 : machineWindow.windowId;
                    BlockPos3 openedAt = station.getTelemetryPos();
                    TileEntity currentTile = mc.theWorld.getTileEntity(openedAt.x, openedAt.y, openedAt.z);
                    if ((refreshingRemote || solid != null && solid.attempted || fluid != null && fluid.sent > 0
                            || run.interruptedTransfer != null && run.interruptedTransfer.verifyPower)
                            && (machineConnection != mc.getNetHandler()
                            || (refreshingRemote || solid != null && solid.kind == Kind.OUTPUT
                                    || station.type == StationType.GT_SINGLEBLOCK || station.type == StationType.ENDER_IO)
                                    && currentTile != machineTile
                                    && !(station.type == StationType.VANILLA_FURNACE && !refreshingRemote
                                            && solid != null && solid.kind == Kind.OUTPUT && fluid == null
                                            && FurnaceWindow.reopenedAtSameFurnace(machineTile, currentTile, machineWindow)))) {
                        throw unresolved("重开时原机器或连接已更换，无法核对上次物料转移");
                    }
                    if (stoppedTile != null && currentTile != stoppedTile) {
                        ownsStop = false;
                        stoppedTile = null; // 重载后由原机身份和本次开窗首包重新确认。
                    }
                    machineConnection = mc.getNetHandler();
                    machineTile = currentTile;
                    powerChecked = false;
                    retryStartTicks = 0;
                    openedMachine = true;
                    if (resumePhase != null) {
                        // 机器槽位与玩家背包分别同步。核对成功前不得重投旧窗口里尚未确认的原料。
                        reopenedSyncTicks = RECEIPT_TIMEOUT;
                        rolledBackOutputTicks = 0;
                        phase = resumePhase;
                        resumePhase = null;
                        return Status.RUNNING;
                    }
                    phase = switch (mode) {
                        case RECLAIM_REMAINDER, RESTORE_TOOL, RESTORE_INPUT -> Phase.RETRIEVE_AND_CLEANUP;
                        case COLLECT_OR_TOPUP -> run.checkingOldOutputs ? Phase.CONFIGURE_CIRCUIT : Phase.WAIT_AND_COLLECT;
                        default -> Phase.CONFIGURE_CIRCUIT;
                    };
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
                if (initialVisit() && !mayHaveInputsInMachine() && adjacentOutput.sampleOnArrival(mc, run, open)) {
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    reopenMachine();
                    return Status.RUNNING;
                }
                if (RockBreakerRecipes.MACHINE.equals(stage.recipe.machineId)
                        && !RockBreakerRecipes.matchesWorld(mc.theWorld, tpos, stage.recipe)) {
                    failureReason = "岩破机周围方块不符合配方 @" + tpos + " " + stage.recipe.recipeId;
                    return Status.FAILED;
                }
                Status occupancy = checkOccupancy(mc, open, slots, te);
                if (occupancy != Status.DONE) return occupancy;
                Status enderIo = checkEnderIo(open, te, slots);
                if (enderIo != Status.DONE) return enderIo;
                Status cleanup = clearOldOutputs(mc, open, slots);
                if (cleanup != Status.DONE) return cleanup;
                if (!run.loadedOnce && AdjacentOutput.hasDirectOutput(station.type)
                        && (!stage.recipe.primaryOutput.isFluid() || stage.recipe.primaryFluidInTank())) {
                    run.rememberOutputBag(com.gtnhrts.production.execution.JobRecoveryManager.countTargetInInventory(
                            mc, stage.recipe.primaryOutput));
                }
                if (!loggedOpen) {
                    AdjacentOutput.sampleTank(mc, run, open);
            run.observeReceiver(mc, AdjacentOutput.receiver(mc, run, open));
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
                        if (station.setup.circuit() >= 0) throw unresolved("预设电路已变化，请核对 #" + reqCircInit);
                        if (circuitSettleTicks > 0) {
                            circuitSettleTicks--;
                            return Status.RUNNING;
                        }
                        if (circuitAttempts == 0) {
                            circuitAttempts++;
                            GtCircuitHelper.trySetCircuit(open, slots.circuitSlot, reqCircInit);
                            circuitSettleTicks = RECEIPT_TIMEOUT;
                            return Status.RUNNING;
                        }
                        return retryCircuit(mc, reqCircInit, cur);
                    } else if (circuitAttempts > 0) {
                        circuitAttempts = circuitSettleTicks = circuitReopenRetries = 0;
                        GtnhRtsMod.LOG.info("[MachineProcess] Server confirmed ghost circuit #{} on {}",
                                cur, station.displayName);
                    }
                } else if (station.type == StationType.GT_SINGLEBLOCK && reqCircInit > 0) {
                    if (waitCircuitSlot(++missingCircuitTicks)) return Status.RUNNING;
                    return retryCircuit(mc, reqCircInit, -1);
                }
                phase = Phase.INSERT_INPUTS;
                return Status.RUNNING;
            }

            case INSERT_INPUTS: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    failureReason = station.displayName + " GUI closed during input loading";
                    return Status.FAILED;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }

                BlockPos3 tpos = station.getTelemetryPos();
                TileEntity te = mc.theWorld.getTileEntity(tpos.x, tpos.y, tpos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                if (slots.machineInputSlots.isEmpty() && slots.specialSlot == null && run.remainingFluidsToLoad.isEmpty()) {
                    if (recheckInputWindow(mc)) return Status.RUNNING;
                    inputRejected = true;
                    failureReason = RtsI18n.zhEn("未找到可投料的输入槽 ", "No input slots found on ") + station.displayName;
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }

                Status occupancy = checkOccupancy(mc, open, slots, te);
                if (occupancy != Status.DONE) return occupancy;
                Status enderIo = checkEnderIo(open, te, slots);
                if (enderIo != Status.DONE) return enderIo;
                Status cleanup = clearOldOutputs(mc, open, slots);
                if (cleanup != Status.DONE) return cleanup;
                if (station.type == StationType.GT_SINGLEBLOCK && (GtCircuitHelper.hasGhostCircuit(open, slots.circuitSlot)
                        ? GtCircuitHelper.normalizeRequiredCircuit(GtCircuitHelper.readCurrentCircuit(open, te, slots.circuitSlot))
                        != GtCircuitHelper.normalizeRequiredCircuit(stage.recipe.requiredCircuit)
                        : GtCircuitHelper.normalizeRequiredCircuit(stage.recipe.requiredCircuit) > 0)) {
                    // 回访补投与重开窗口必须再次核对电路，不能沿用初次装料前的状态。
                    phase = Phase.CONFIGURE_CIRCUIT;
                    return Status.RUNNING;
                }
                if (RockBreakerRecipes.MACHINE.equals(stage.recipe.machineId)
                        && (!RockBreakerRecipes.matchesWorld(mc.theWorld, tpos, stage.recipe)
                            || GtCircuitHelper.readCurrentCircuit(open, te, slots.circuitSlot) != stage.recipe.requiredCircuit)) {
                    failureReason = "投料前岩破机环境或电路不匹配 @" + tpos + " " + stage.recipe.recipeId;
                    return Status.FAILED;
                }
                Status fuelCheck = checkStartingFuel(mc, slots, te);
                if (fuelCheck != Status.DONE) return fuelCheck;

                // 0a. [FIX-007] & [FIX-027]：若为直取满桶/满单元配方（coke_bucket:* / gt_tank_fill:*），
                //     且机器输出流体槽内已有足量目标流体，直接跳转至抽取阶段灌装完工，免于多余投料重跑！
                if (isCokeOvenBucketRecipe()) {
                    int remBuckets = Math.max(0, stage.expectedOutputCount - run.collectedOutput);
                    int unitMb = resolveTargetFilledContainerFluidMb();
                    FluidSlotSyncHandler readyTank = FluidGuiHelper.findSingleblockOutputTankWith(
                            open, resolveCokeOvenBucketFluidName());
                    FluidStack ready = station.type == StationType.RAILCRAFT_COKE_OVEN
                            ? railcraftCreosote(te) : readyTank == null ? null : readyTank.getValue();
                    if (remBuckets > 0 && ready != null && ready.amount >= (long) remBuckets * unitMb
                            && findEmptyContainerForFilledOutput(slots, ready, stage.recipe.primaryOutput) != null) {
                        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
                            e.setValue(0);
                        }
                        run.checkingOldOutputs = false;
                        run.loadedOnce = true;
                        totalWaitTicks = 0;
                        ticksSinceProgress = 0;
                        phase = Phase.WAIT_AND_COLLECT;
                        return Status.RUNNING;
                    }
                }

                if (readyToPullCatalyst(open, slots)) {
                    phase = Phase.WAIT_AND_COLLECT;
                    return retrieveCatalyst(mc, open, slots);
                }

                Status exchange = removeInstalledTool(mc, open, slots);
                if (exchange != Status.DONE) return exchange;

                // 首次投料前清理旧输入，单独核对，不能记作本工序产物。
                if (!simpleMachine() && initialVisit() && !loadedAnythingThisVisit) {
                    Slot residualIn = MachineCleanupHelper.findConflictingInputSlot(
                            slots.machineInputSlots, stage.consumedInputs, stage.requiredTools, slots.circuitSlot);
                    if (residualIn != null && !stage.recipe.resident(residualIn.getStack())
                            && MachineCleanupHelper.canPlayerReceive(slots, residualIn.getStack())) {
                        GtnhRtsMod.LOG.info("[MachineProcess] Clearing leftover input {}x {} from {} before next craft",
                                residualIn.getStack().stackSize, residualIn.getStack().getDisplayName(), station.displayName);
                        beginTake(mc, open, residualIn, Kind.RESIDUE, null);
                        return Status.RUNNING;
                    }
                }

                // 已投完的另一种原料仍可能在机器内等待本批其余输入，不能当作残液回收。
                if (initialVisit() && !loadedAnythingThisVisit || hasRemainingFluids()) {
                    var conflict = unrelatedInputTank(open);
                    if (conflict != null) {
                        FluidStack cur = conflict.getValue();
                        // 重试用尽或只能注入的槽也会挡住下一种原料，不能跳过检查先塞入固体。
                        if (!canClearInput(run, conflict.canDrainSlot(), drainZeroAttempts)
                                || isStationWorking(te) || !MachineTransfer.leftByUs(te, open, conflict)) {
                            failureReason = "输入槽内有其他流体 " + cur.getFluid().getName()
                                    + " " + cur.amount + " L，请先腾出输入槽 @" + station.pos;
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        var empty = drainContainer(mc, slots, conflict, cur, true);
                        if (empty == null) return requestDrainSupplies(cur, true, 0);
                        if (!beginFluidDrainClick(mc, open, empty, conflict, cur, cur.amount)) return closeForOffload();
                        fluid.reclaimingRemainder = true;
                        checkingPreviousDrain = true;
                        run.beforePreviousOutput(mc);
                        return Status.RUNNING;
                    }
                }
                // 1b. 仅在启动新的产流体工序前清理输出流体槽中冲突的残留流体
                //     （能够准确识别如 水 + 空单元 -> 氧气单元 + 氢气 这类副产物进入输出流体槽的配方！）
                if (initialVisit() && !mayHaveInputsInMachine() && run.boundLine == null) {
                    String wantTankFluid = getActualOutputTankFluid(stage.recipe);
                    int expectedTankFluidMb = getExpectedOutputTankFluidMb(stage.recipe, stage.batches);
                    if (wantTankFluid != null && expectedTankFluidMb > 0) {
                        FluidSlotSyncHandler conflictingOut = FluidGuiHelper.findSingleblockOutputTankWith(open, null);
                        if (conflictingOut != null && conflictingOut.getValue() != null && conflictingOut.getValue().amount > 0) {
                            FluidStack curOut = conflictingOut.getValue();
                            boolean differentFluid = !curOut.getFluid().getName().equalsIgnoreCase(wantTankFluid);
                            boolean isByproductTankFluid = !stage.recipe.primaryFluidInTank()
                                    || !wantTankFluid.equalsIgnoreCase(stage.recipe.primaryOutput.getFluidName());
                            int tankCap = 32000;
                            try {
                                if (conflictingOut.getFluidTank() != null && conflictingOut.getFluidTank().getCapacity() > 0) {
                                    tankCap = conflictingOut.getFluidTank().getCapacity();
                                }
                            } catch (Throwable ignored) {}
                            boolean wouldOverflowByproduct = !differentFluid && isByproductTankFluid
                                    && OutputFluidWaitPolicy.blocksNextBatch(curOut.amount, tankCap,
                                            getExpectedOutputTankFluidMb(stage.recipe, 1));
                            boolean previousProduct = !isByproductTankFluid && !isCokeOvenBucketRecipe();
                            if (differentFluid || wouldOverflowByproduct || previousProduct) {
                                FluidGuiHelper.DrainFit emptyCell = drainContainer(mc, slots, conflictingOut, curOut, true);
                                if (emptyCell != null && drainZeroAttempts < 3) {
                                    GtnhRtsMod.LOG.info("[MachineProcess] Clearing {} {}L {} from {} output tank (want={} +{}L, cap={}L)",
                                            differentFluid ? "conflicting" : "overflowing",
                                            curOut.amount, curOut.getFluid().getName(), station.displayName,
                                            wantTankFluid, expectedTankFluidMb, tankCap);
                                    if (beginFluidDrainClick(mc, open, emptyCell, conflictingOut, curOut, curOut.amount)) {
                                        checkingPreviousDrain = true;
                                        run.beforePreviousOutput(mc);
                                        return Status.RUNNING;
                                    }
                                }
                                if (emptyCell == null && drainZeroAttempts == 0 && conflictingOut.canDrainSlot())
                                    return requestDrainSupplies(curOut, true, differentFluid ? 0 : expectedTankFluidMb);
                                failureReason = "旧产液尚未收取 @" + station.pos + "，请检查可用容器和输出槽 "
                                        + curOut.amount + " L " + curOut.getFluid().getName();
                                return Status.FAILED;
                            }
                        }
                    }
                }

                creditExistingInputs(slots);
                run.checkingOldOutputs = false;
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
                // Do not insert a die on a trip that cannot start even one batch.
                int firstBatchMissing = missingForFirstExtruderBatch();
                if (firstBatchMissing > 0) {
                    ItemKey material = run.remainingItemsToLoad.keySet().iterator().next();
                    if (ProductionInventory.countSolidIncludingCursor(mc, material) < firstBatchMissing) {
                        if (missingInputSyncTicks++ < 6) return Status.RUNNING;
                        failureReason = RtsI18n.zhEn("压模机无法投入首批原料 ", "Cannot load first extruder batch ")
                                + firstBatchMissing + "x " + material.displayName + " @" + station.pos;
                        phase = Phase.RETRIEVE_AND_CLEANUP;
                        return Status.RUNNING;
                    }
                }
                for (ItemKey cat : new ArrayList<>(run.catalystsToLoad)) {
                    Slot existing = findLoadedCatalystSlot(slots, cat);
                    if (existing != null) {
                        com.gtnhrts.FailureLog.event("复用机内工具 @" + station.pos + " " + cat + " slot=" + existing.slotNumber);
                        run.catalystsToLoad.remove(cat);
                        // Leave installed tooling alone unless a whole cell actually needs metering.
                        if (isInstalledTool(existing.getStack())) {
                            if (run.isDirectSolidifier() && run.mountedMold == null
                                    && run.catalystsLoaded.isEmpty() && existing.canTakeStack(mc.thePlayer)) {
                                run.mountedMold = new MountedMold(machineTile, existing);
                            }
                        } else if (!run.catalystsLoaded.contains(cat)) {
                            run.catalystsLoaded.add(cat);
                        }
                        continue;
                    }
                    Slot src = findMatchingPlayerSlot(slots, cat);
                    Slot dst = findCatalystDestinationSlot(slots, cat, src != null ? src.getStack() : null);
                    if (src != null && dst != null) {
                        beginLoad(mc, open, src, dst, Kind.TOOL_IN, cat, 1, 0);
                        return Status.RUNNING;
                    }
                    if (station.type == StationType.GT_SINGLEBLOCK && !run.loadedOnce && !isStationWorking(te)
                            && src != null && recheckInputWindow(mc)) return Status.RUNNING;
                }

                if (isExtruder()) {
                    for (ItemKey die : stage.requiredTools) {
                        if (findLoadedCatalystSlot(slots, die) != null) continue;
                        if (dieSyncTicks++ < 10) return Status.RUNNING;
                        failureReason = RtsI18n.zhEn("压模机缺少模具 ", "Missing extruder die ")
                                + die.displayName + " @" + station.pos;
                        phase = Phase.RETRIEVE_AND_CLEANUP;
                        return Status.RUNNING;
                    }
                }

                // 3. 精确放入需要消耗的固体输入物品
                var feed = station.type == StationType.ENDER_IO
                        ? EnderIoFeed.next(stage.recipe, slots, run.remainingItemsToLoad) : null;
                if (station.type == StationType.ENDER_IO && feed == null && !mayHaveInputsInMachine()
                        && run.hasRemainingInputsToLoad()) {
                    if (++missingInputSyncTicks < 10) return Status.RUNNING;
                    failureReason = RtsI18n.zhEn("无法凑齐一批 Ender IO 原料，请核对配方和背包物品 ",
                            "Cannot fill one Ender IO batch. Check the recipe and inventory ") + station.pos;
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                for (Map.Entry<ItemKey, Integer> entry : run.remainingItemsToLoad.entrySet()) {
                    if (!run.directInput(entry.getKey())) continue;
                    int need = entry.getValue();
                    if (need <= 0) continue;
                    ItemKey key = entry.getKey();
                    if (station.type == StationType.ENDER_IO && (feed == null || !feed.key().equals(key))) continue;
                    Slot src = findMatchingPlayerSlot(slots, key);
                    if (src == null && exhaustedSolidInputsThisVisit.contains(key)) continue;
                    if (src != null) exhaustedSolidInputsThisVisit.remove(key);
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
                        boolean partialDirectLoad = station.type == StationType.GT_SINGLEBLOCK
                                && run.boundLine == null && !run.hasUntouchedInputs();
                        if (mode == Mode.COLLECT_OR_TOPUP || partialDirectLoad
                                || mode == Mode.LOAD_ONLY && (loadedAnythingThisVisit || loadedAtLeastOneBatch)) {
                            // 装不下的剩余补料物品将在机器运行期间于下次折返访问时提取并补投；continue 确保同次访问内其他不同输入继续装填！
                            missingInputSyncTicks = 0;
                            exhaustedSolidInputsThisVisit.add(key);
                            continue;
                        }
                        if (run.boundLine == null) {
                            run.missingCarriedInput = key;
                        } else {
                            failureReason = inputProblem(new ShortInput(key, initialSolidNeed - need, initialSolidNeed, false));
                        }
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    int loadLimit = Math.max(1, need - holdBackForTankDrain);
                    // [FIX-028 / FIX-039]：高速运转机器优先挑选富余空输入槽，同时若同一矿辞配料槽已有另一变体进机，禁止挤占其余未进机配料的保底空槽
                    boolean workingNow = station.type == StationType.VANILLA_FURNACE
                            ? run.isWorkingInWorld(mc) : isStationWorking(te);
                    if (feed != null) loadLimit = Math.min(loadLimit, feed.amount());
                    InputSlots pair = feed != null ? new InputSlots(src, slots.machineInputSlots.get(feed.slot()))
                            : inputSlots(slots, key, src, workingNow, loadLimit);
                    if (pair == null) {
                        continue; // 当前物品对应的输入槽已满；继续尝试装填配方所需的其他不同输入原料！
                    }
                    src = pair.source;
                    Slot dst = pair.target;
                    int curInDst = dst.getHasStack() ? dst.getStack().stackSize : 0;
                    int maxInDst = Math.min(dst.getSlotStackLimit(), src.getStack().getMaxStackSize());
                    int toMove = InputTopUpLogic.computeActivePartialTopUpAmount(
                            workingNow, curInDst, maxInDst, loadLimit, ProductionInventory.usable(src.getStack()));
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
                    missingInputSyncTicks = blockedInputTicks = 0;
                    int before = (station.type == StationType.GT_SINGLEBLOCK || station.type == StationType.VANILLA_FURNACE)
                            && !stage.recipe.primaryOutput.isFluid()
                            && stage.recipe.outputChance == 10000 && !stage.recipe.hasChancedInputs()
                            ? currentProductCount(slots) : -1;
                    beginLoad(mc, open, src, dst, Kind.INPUT, key, toMove, holdBackForTankDrain);
                    if (solid != null) solid.productBefore = before;
                    return Status.RUNNING;
                }

                // 先确认固体已经入机，再交回开关。计量投液和末批停机各自管理后续开关。
                if (restart(mc, open)) return Status.RUNNING;
                // 4. 通过 MUI2 的 FluidSlotSyncHandler 倒入消耗性流体输入，并严格核验流体槽增量
                if (!fluidTankFullThisPass) {
                    for (Map.Entry<ItemKey, Integer> entry : run.remainingFluidsToLoad.entrySet()) {
                        if (!run.directInput(entry.getKey())) continue;
                        int needMb = entry.getValue();
                        if (needMb <= 0) continue;
                        ItemKey fluidKey = entry.getKey();
                        FluidSlotSyncHandler tank = FluidGuiHelper.findInputTankFor(open, fluidKey.getFluidName());
                        if (tank == null) {
                            if (recheckInputWindow(mc)) return Status.RUNNING;
                            failureReason = RtsI18n.zhEn("未找到可接收该流体的输入槽 ", "No compatible input tank on ")
                                    + station.displayName + " · " + fluidKey.displayName;
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        // 在开始倾倒我们自己的流体单元之前，仅对槽内原本已有的同种流体抵扣一次需求量！
                        String fnLower = fluidKey.getFluidName().toLowerCase(java.util.Locale.ROOT);
                        if ((!run.loadedOnce || run.usesExternalInput()) && run.getPouredInputFluidMb(fnLower) == 0
                                && stage.consumedInputs.getOrDefault(fluidKey, 0) == needMb
                                && creditedInitialTankFluids.add(fnLower)) {
                            // 高速机可能在固体刚放入时就耗掉原有流体。两个读数属于同一份库存，不能相加。
                            int alreadyInTank = Math.max(run.getInitialStandingInputFluidMb(fnLower),
                                    FluidGuiHelper.getFluidAmountInTank(tank, fluidKey.getFluidName()));
                            if (alreadyInTank > 0) {
                                run.recordInitialStandingInputFluid(fluidKey.getFluidName(), alreadyInTank);
                                MachineTransfer.reuseInput(run, te, open, tank, alreadyInTank, Math.min(alreadyInTank, needMb));
                            }
                            needMb = run.creditStandingInput(fluidKey, alreadyInTank);
                            if (needMb == 0) continue;
                        }
                        var reserved = buildLiveReservedSolidItems();
                        Predicate<Slot> eligible = fluidKey.equals(reselectInput)
                                ? safeReplacement(mc, tank, fluidKey.getFluidName())
                                : slot -> slot.canTakeStack(mc.thePlayer)
                                && HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, slot.getStack());
                        boolean single = station.type == StationType.GT_SINGLEBLOCK;
                        var selectedCell = FluidGuiHelper.selectPlayerSlotWithFluid(slots, fluidKey.getFluidName(),
                                needMb, reserved, run, tank, single, single && powerSwitch(open) != null, eligible);
                        boolean preserveStanding = false;
                        if (run.isDirectSolidifier() && run.getInitialStandingInputFluidMb(fnLower) > 0
                                && !isStationWorking(te)) {
                            var selected = selectedCell == null ? null
                                    : ItemKeyAdapter.getContainedFluid(selectedCell.slot.getStack());
                            if (selected == null || selectedCell.watchMold || selected.amount < needMb) {
                                var exact = exactSolidifierCell(run, slots, fluidKey, reserved, tank, eligible);
                                if (exact != null) {
                                    selectedCell = exact;
                                    needMb = run.remainingFluidsToLoad.get(fluidKey);
                                    preserveStanding = true;
                                }
                            }
                        }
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
                            // 大罐定量倒入需要槽内实量。旧画面尚未追上液位时，先重读原机再选罐。
                            if (single && tank.getFluidTank() != null
                                    && tank.getFluidTank().getFluidAmount() != FluidGuiHelper.getFluidAmountInTank(tank, null)
                                    && recheckInputWindow(mc)) return Status.RUNNING;
                            fluidSupplyDetail = com.gtnhrts.FailureLog.describe(() -> supplyDetail(slots, fluidKey.getFluidName()));
                            if (FluidGuiHelper.onlyOversized(slots, fluidKey.getFluidName(), needMb, tank)) {
                                if (station.type == StationType.GT_SINGLEBLOCK) {
                                    var supply = FluidGuiHelper.sharedSupplyForWholePour(
                                            slots, fluidKey, needMb, reserved, run, tank);
                                    if (supply != null) {
                                        if (hasPendingTransfer() || !clicker.isIdle())
                                            throw unresolved("投料尚未确认，不能离开机器补取流体");
                                        run.loadedOnce |= loadedAnythingThisVisit;
                                        run.sharedInputSupply = supply;
                                        phase = Phase.CLOSING;
                                        return Status.RUNNING;
                                    }
                                }
                                failureReason = FluidGuiHelper.excessMessage(fluidKey, needMb, stage, station.pos);
                                phase = rejectedPour(te, fnLower);
                                return Status.RUNNING;
                            }
                            // [FIX-034]：多波次流式补液模式下，只要本轮已有装填进展或该流体已至少倒入 1 批，即放行继续尝试其余流体并于下波续取
                            int initialFluidNeed = stage.consumedInputs.getOrDefault(fluidKey, needMb);
                            int singleBatchFluid = Math.max(1, initialFluidNeed / Math.max(1, stage.batches));
                            boolean pouredAtLeastOneBatch = (initialFluidNeed - needMb) >= singleBatchFluid;
                            if (mode == Mode.COLLECT_OR_TOPUP
                                    || (mode == Mode.LOAD_ONLY && (loadedAnythingThisVisit || pouredAtLeastOneBatch))) {
                                if (mode == Mode.COLLECT_OR_TOPUP && !loadedAnythingThisVisit) {
                                    run.lastFluidLoadStoppedByTankFull = FluidGuiHelper.tankFull(tank);
                                    run.requestFluidIfShort(fluidKey, isStationWorking(te) || run.progressing());
                                }
                                continue;
                            }
                            if (run.boundLine == null && !FluidGuiHelper.tankFull(tank)) {
                                run.missingCarriedInput = fluidKey;
                                run.loadedOnce |= loadedAnythingThisVisit;
                            } else if (FluidGuiHelper.tankFull(tank)) {
                                run.lastFluidLoadStoppedByTankFull = true;
                                phase = Phase.WAIT_AND_COLLECT;
                                return Status.RUNNING;
                            } else {
                                failureReason = "Missing fluid in inventory: " + needMb + "L " + fluidKey.displayName;
                            }
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        missingFluidSyncTicks = 0;
                        FluidStack fs = ItemKeyAdapter.getContainedFluid(cellSlot.getStack());
                        if (fs == null || fs.amount <= 0) throw unresolved("投料前容器内液体已变化");
                        int cellMb = fs.amount;
                        int stackCount = cellSlot.getStack().stackSize;
                        if (selectedCell.finishCell) {
                            var power = powerSwitch(open);
                            if (power != null && !power.getBoolValue()) {
                                failureReason = "机器已停机，未投最后一个单元 @" + station.pos;
                                phase = Phase.CLOSING;
                                return Status.RUNNING;
                            }
                            // 数千升仍在加工时让出角色，等回访时再投入需要盯开关的末只单元。
                            if (selectedCell.canReturnCell && power != null && mode != Mode.FULL
                                    && run.getPouredInputFluidMb(fnLower) > 0 && isStationWorking(te)
                                    && FluidGuiHelper.getFluidAmountInTank(tank, fnLower) > cellMb) {
                                run.loadedOnce = true;
                                run.lastFluidLoadStoppedByTankFull = true;
                                phase = Phase.CLOSING;
                                return Status.RUNNING;
                            }
                        }
                        if (selectedCell.watchMold) {
                            var power = powerSwitch(open);
                            if (!controlReady(power)) {
                                failureReason = RtsI18n.zhEn("固化器已停机或开关未同步，未投液 ",
                                        "Solidifier disabled or switch unavailable, no fluid transferred ") + station.pos;
                                phase = rejectedPour(te, fnLower);
                                return Status.RUNNING;
                            }
                            if (isStationWorking(te)
                                    || !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, cellSlot.getStack())
                                    || !roomForCasting(slots, false, run.mountedMold != null && power != null)) {
                                failureReason = RtsI18n.zhEn("请确认固化器空闲、防烫有效，并为收货留出背包空间",
                                        "Large-cell casting needs an idle machine, heat protection and space for collection");
                                phase = rejectedPour(te, fnLower);
                                return Status.RUNNING;
                            }
                        }
                        // FIX-040：当槽位混有受实体预留保护的满流体单元时，禁用整叠 batchAll 并截断连续点击上限，严防偷倒下游实体水单元
                        int[] clickPlan = ProductionJob.FluidContainerReservationPolicy.computePourClickPlan(
                                stackCount, selectedCell.maxPourableCount, cellMb, needMb);
                        boolean batchAll = clickPlan[0] != 0;
                        int burstClicks = clickPlan[1];
                        if (burstClicks == 0) continue;
                        long estMb = (long) cellMb * (batchAll ? stackCount : burstClicks);
                        GtnhRtsMod.LOG.info("[MachineProcess] Pouring up to {}L {} into {} (need {}L, batch={}, burst={})",
                                estMb, fluidKey.displayName, station.displayName, needMb, batchAll, burstClicks);
                        fluid = new MachineTransfer.Fluid(mc, open, tank, cellSlot.getStack(), fs, fluidKey,
                                null, cellMb, batchAll ? stackCount : burstClicks, batchAll, false,
                                cellMb > needMb || preserveStanding);
                        fluid.standingSupply = run.getInitialStandingInputFluidMb(fnLower) > 0;
                        fluid.watchMold = selectedCell.watchMold;
                        fluid.finishCell = selectedCell.finishCell;
                        fluid.canReturnCell = selectedCell.canReturnCell;
                        fluid.keepSharedRemainder = selectedCell.keepSharedRemainder;
                        fluidSupplyDetail = com.gtnhrts.FailureLog.describe(() -> "容器=" + ItemKeyAdapter.fromStack(cellSlot.getStack())
                                + " slot=" + cellSlot.slotNumber + " amount=" + cellMb + "L ×" + stackCount
                                + " capacity=" + ItemKeyAdapter.getContainerCapacity(cellSlot.getStack()) + "L");
                        com.gtnhrts.FailureLog.event("准备注入 " + fluid + " need=" + needMb + "L " + fluidSupplyDetail
                                + " tankCapacity=" + fluid.tankCapacity + " finishCell=" + fluid.finishCell
                                + " returnExcess=" + fluid.returnExcess + " window=" + open.windowId);
                        beginFluidSlotClick(mc, open, cellSlot, tank);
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
                                beginLoad(mc, open, fuelSrc, slots.fuelSlot, Kind.FUEL, null, moveCount, 0);
                                return Status.RUNNING;
                            }
                        }
                    }
                }

                // 短单出发时料齐，抵达时可能只剩一部分。交回同一个 run，调度器只补缺额。
                boolean needsResupply = mode == Mode.FULL && !exhaustedSolidInputsThisVisit.isEmpty();
                ShortInput shortage = shortInput(slots);
                if (shortage != null && (!isStationWorking(te) || run.hasUntouchedInputs())) {
                    if (shortage.onHand) {
                        // 槽位可能比窗口晚同步。只重读、重选，不重发已经执行的点击。
                        if (recheckInputWindow(mc)) return Status.RUNNING;
                        inputRejected = true;
                        failureReason = inputProblem(shortage);
                    } else if (mode == Mode.FULL && !needsResupply) {
                        if (run.boundLine == null) run.missingCarriedInput = shortage.key;
                        else failureReason = inputProblem(shortage);
                    } else if (mode == Mode.COLLECT_OR_TOPUP && !loadedAnythingThisVisit) {
                        // 回访没有进展时仍走原来的收料、取料和超时逻辑，避免无货时无限往返。
                        phase = Phase.WAIT_AND_COLLECT;
                        return Status.RUNNING;
                    }
                    // 缺货时保留既有投料，让并行调度器按剩余数取料；不记成已经开工。
                    phase = inputRejected && isExtruder() ? Phase.RETRIEVE_AND_CLEANUP : Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (missingForFirstExtruderBatch() > 0) {
                    failureReason = RtsI18n.zhEn("压模机未收到首批原料 ", "Extruder did not receive first batch ")
                            + run.remainingItemsToLoad.keySet().iterator().next().displayName + " @" + station.pos;
                    phase = Phase.RETRIEVE_AND_CLEANUP;
                    return Status.RUNNING;
                }
                run.loadedOnce = true;

                // 并行装填即走模式（LOAD-AND-LEAVE）：立即关闭 GUI，让机器在后台异步运转！
                if (run.watchingMold() || run.castingSwitch != null) {
                    // Stay in this window until the last cycle has drawn its input. A normal async visit is too late.
                    phase = Phase.WAIT_AND_COLLECT;
                    return Status.RUNNING;
                }
                if (mode == Mode.LOAD_ONLY || needsResupply) {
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
                    failureReason = station.displayName + " GUI closed while waiting for processing";
                    return Status.FAILED;
                }
                if (pollMachineRefresh(mc, open)) return Status.RUNNING;
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                // 槽位和背包分开同步。等光标归位后核账，不能带着未确认的产出离开或再抽一次。
                if (run.outputDrainReceipt != null) return pollOutputDrain();

                BlockPos3 tpos = station.getTelemetryPos();
                TileEntity te = mc.theWorld.getTileEntity(tpos.x, tpos.y, tpos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);

                if (readyToPullCatalyst(open, slots)) return retrieveCatalyst(mc, open, slots);

                // 1. 收取已完工的固体产物（若玩家背包已彻底塞满，则干净地关窗先去卸货腾空间！）
                for (Slot outSlot : slots.machineOutputSlots) {
                    if (outSlot.getHasStack() && outSlot.canTakeStack(mc.thePlayer)) {
                        ItemStack outSt = outSlot.getStack();
                        boolean surplus = !stage.recipe.primaryOutput.isFluid()
                                && ItemKeyAdapter.stackMatches(outSt, stage.recipe.primaryOutput)
                                && run.exceedsPhysicalYield(outSt.stackSize);
                        if (surplus && run.isComplete()) continue;
                        if (run.isDirectSolidifier()) {
                            boolean target = ItemKeyAdapter.stackMatches(outSt, stage.recipe.primaryOutput);
                            if (!target && run.isComplete()) continue;
                            if (target && !run.catalystsLoaded.isEmpty() && !run.hasRemainingInputsToLoad()
                                    && solidifierFinish.waitForLastItems(run.expectedHarvest() - run.collectedOutput,
                                    outSt.stackSize, Math.min(outSt.getMaxStackSize(), outSlot.getSlotStackLimit()))) {
                                return Status.RUNNING;
                            }
                        }
                        Slot dst = findPlayerDestinationSlot(slots, outSt);
                        if (dst == null) {
                            return closeForOffload();
                        }
                        int nextAttempts = OutputCollectionPolicy.updatePerSlotShiftAttempts(
                                lastOutputShiftSlotNumber, outSlot.slotNumber, outputShiftAttempts);
                        lastOutputShiftSlotNumber = outSlot.slotNumber;
                        if (surplus) {
                            int remaining = Math.max(0, run.maximumOutput(run.primaryPerBatch()) - run.collectedOutput);
                            int take = OutputPickup.amount(outSlot, dst, remaining);
                            if (take == 0) continue;
                            if (!trackTake(mc, outSlot, Kind.OUTPUT, null, take)) return Status.RUNNING;
                            OutputPickup.enqueue(clicker, open, outSlot, dst, take, false);
                            solid.dispatch(mc, open, clicker);
                        } else if (nextAttempts <= 2) {
                            outputShiftAttempts = nextAttempts;
                            beginTake(mc, open, outSlot, Kind.OUTPUT, null);
                        } else {
                            ItemStack dstSt = dst.getStack();
                            int dstCap = Math.min(dst.getSlotStackLimit(), outSt.getMaxStackSize());
                            int safeMove = OutputCollectionPolicy.computeSafeExactMoveAmount(
                                    outSt.stackSize, dstSt != null, dstSt != null ? dstSt.stackSize : 0, dstCap);
                            if (safeMove <= 0 || safeMove < outSt.stackSize && !outSlot.isItemValid(outSt)) {
                                // 纯输出槽不允许放回拆分余量。先腾出背包空间，避免整组停在光标上。
                                return closeForOffload();
                            }
                            outputShiftAttempts = nextAttempts;
                            if (!trackTake(mc, outSlot, Kind.OUTPUT, null, safeMove)) return Status.RUNNING;
                            clicker.enqueueMoveExact(open, outSlot, dst, safeMove);
                            solid.dispatch(mc, open, clicker);
                        }
                        collectSettleTicks = 3;
                        ticksSinceProgress = 0;
                        idleGraceTicks = 0;
                        return Status.RUNNING;
                    }
                }
                outputShiftAttempts = 0;
                lastOutputShiftSlotNumber = -1;

                if (run.isComplete()) {
                    if (run.castingSwitch != null && run.castingSwitch.ordinary
                            && (isStationWorking(te) || !run.castingSwitch.stopped
                            && (run.hasFluidReturns() || !emptyMoldTank(open)))) {
                        if (++returnSyncWait <= FLUID_SYNC_TICKS * 4) return Status.RUNNING;
                        throw unresolved("等待末批加工停止超时，请核对输入槽余液");
                    }
                    reportExtraBatches();
                    if (EnderIoMachine.SAG.id.equals(stage.recipe.machineId)) {
                        Status settled = settleSagMill(mc, open, te, slots);
                        if (settled != Status.DONE) return settled;
                    }
                    GtnhRtsMod.LOG.info("[MachineProcess] Completed {} ({}/{} {})",
                            station.displayName, run.collectedOutput, stage.expectedOutputCount,
                            stage.recipe.primaryOutput.displayName);
                    phase = Phase.RETRIEVE_AND_CLEANUP;
                    return Status.RUNNING;
                }

                // 2b. 纯输出槽按真实容器收货。整桶可以多于订单尾数，到账只抵扣剩余需求。
                if (drainZeroAttempts >= 3 && station.type == StationType.GT_SINGLEBLOCK
                        && stage.recipe.primaryFluidInTank()) {
                    failureReason = RtsI18n.zhEn("连续三次未收到流体，请检查容器和输出槽 ",
                            "Three drain attempts returned no fluid. Check containers and output tank ")
                            + stage.recipe.primaryOutput.displayName + " @" + station.pos;
                    phase = Phase.RETRIEVE_AND_CLEANUP;
                    return Status.RUNNING;
                }
                sawOutputFluidWaitingForCells = false;
                if ((stage.recipe.hasTankOutput() || isCokeOvenBucketRecipe())
                        && station.type == StationType.RAILCRAFT_COKE_OVEN) {
                    if (slots.fluidContainerOutSlot != null && slots.fluidContainerOutSlot.getHasStack()) {
                        if (isCokeOvenBucketRecipe() && !ItemKeyAdapter.stackMatches(
                                slots.fluidContainerOutSlot.getStack(), stage.recipe.primaryOutput)) {
                            failureReason = "铁路焦炉灌装结果与所选容器不符 @" + station.pos;
                            return Status.FAILED;
                        }
                        if (findPlayerDestinationSlot(slots, slots.fluidContainerOutSlot.getStack()) == null) {
                            return closeForOffload();
                        }
                        beginTake(mc, open, slots.fluidContainerOutSlot, Kind.OVEN_FILLED, null);
                        collectSettleTicks = 3;
                        ticksSinceProgress = 0;
                        idleGraceTicks = 0;
                        return Status.RUNNING;
                    }
                    FluidStack creosote = railcraftCreosote(te);
                    boolean moreCreosote = stage.recipe.primaryOutput.isFluid()
                            && stage.expectedOutputCount - run.collectedOutput >= 1000
                            && (isRailcraftCokeOvenCooking(te) || run.hasRemainingInputsToLoad());
                    if (slots.fluidContainerInSlot != null && !slots.fluidContainerInSlot.getHasStack()
                            && collectSettleTicks <= 0 && creosote != null
                            && creosote.amount >= (isCokeOvenBucketRecipe()
                                    ? resolveTargetFilledContainerFluidMb() : stage.recipe.primaryOutput.isFluid() && !moreCreosote ? 1 : 1000)) {
                        FluidGuiHelper.DrainFit emptyCell = isCokeOvenBucketRecipe()
                                ? findEmptyContainerForFilledOutput(slots, creosote, stage.recipe.primaryOutput)
                                : FluidGuiHelper.findOvenContainer(slots, creosote, buildLiveReservedSolidItems());
                        if (emptyCell != null && slots.fluidContainerInSlot.isItemValid(emptyCell.source().getStack())) {
                            beginLoad(mc, open, emptyCell.source(), slots.fluidContainerInSlot,
                                    Kind.OVEN_EMPTY, null, 1, 0);
                            collectSettleTicks = 4;
                            ticksSinceProgress = 0;
                            idleGraceTicks = 0;
                            return Status.RUNNING;
                        } else {
                            if (emptyCell == null && stage.recipe.primaryOutput.isFluid() && !run.isComplete())
                                return requestDrainSupplies(creosote, false, stage.expectedOutputCount - run.collectedOutput);
                            sawOutputFluidWaitingForCells = emptyCell == null && !isCokeOvenBucketRecipe();
                            run.waitingOutputFluidName = "creosote";
                        }
                    }
                } else if ((stage.recipe.hasTankOutput() || isCokeOvenBucketRecipe()) && drainZeroAttempts < 3) {
                    // [FIX-007 / FIX-027]：兼容常规流体产出抽取与焦炉/储罐直出满桶配方的定向容器灌装
                    boolean cokeBucketStage = isCokeOvenBucketRecipe();
                    String wantOutFluid = cokeBucketStage
                            ? resolveCokeOvenBucketFluidName()
                            : (stage.recipe.primaryFluidInTank() ? stage.recipe.primaryOutput.getFluidName() : null);
                    FluidSlotSyncHandler outTank = wantOutFluid != null
                            ? FluidGuiHelper.findSingleblockOutputTankWith(open, wantOutFluid)
                            : null;
                    if (outTank == null && !cokeBucketStage && !run.isComplete()) {
                        FluidSlotSyncHandler byTank = FluidGuiHelper.findSingleblockOutputTankWith(open, null);
                        if (byTank != null && byTank.getValue() != null && byTank.getFluidTank() != null
                                && (conflictsWithOutput(byTank.getValue(), wantOutFluid)
                                || OutputFluidWaitPolicy.blocksNextBatch(byTank.getValue().amount,
                                        byTank.getFluidTank().getCapacity(), getExpectedOutputTankFluidMb(stage.recipe, 1)))) {
                            outTank = byTank;
                        }
                    }
                    if (outTank != null) {
                        FluidStack curOut = outTank.getValue();
                        int minDrainMb = cokeBucketStage ? resolveTargetFilledContainerFluidMb() : 1;
                        int remaining = run.expectedHarvest() - run.collectedOutput;
                        boolean target = curOut != null && curOut.getFluid() != null && wantOutFluid != null
                                && wantOutFluid.equalsIgnoreCase(curOut.getFluid().getName());
                        if (curOut != null && curOut.amount >= minDrainMb && (!target || remaining > 0)) {
                            FluidGuiHelper.DrainFit emptyCell = cokeBucketStage
                                    ? findEmptyContainerForFilledOutput(slots, curOut, stage.recipe.primaryOutput)
                                    : drainContainer(mc, slots, outTank, curOut, false);
                            if (emptyCell != null
                                    && !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, emptyCell.filled())) {
                                failureReason = HotItemSafetyHelper.carrierWarning(emptyCell.filled()) + " @" + station.pos;
                                return Status.FAILED;
                            }
                            long neededMb = cokeBucketStage ? (long) remaining * minDrainMb
                                    : target ? remaining : curOut.amount;
                            int capacity = outTank.getFluidTank() == null ? 0 : outTank.getFluidTank().getCapacity();
                            boolean working = isStationWorking(te);
                            if (working) partialCellIdleTicks = 0;
                            boolean waitForBatch = target && !cokeBucketStage
                                    && (postponeDrain(curOut.amount, capacity, run.primaryPerBatch(), remaining, working)
                                    || emptyCell != null && OutputFluidWaitPolicy.keepPartialCell(curOut.amount,
                                            capacity, run.primaryPerBatch(), remaining,
                                            ItemKeyAdapter.getContainerCapacity(emptyCell.source().getStack()),
                                            run.hasRemainingInputsToLoad(), partialCellIdleTicks++));
                            if (!waitForBatch && emptyCell != null
                                    && beginFluidDrainClick(mc, open, emptyCell, outTank, curOut, neededMb)) {
                                if (conflictsWithOutput(curOut, wantOutFluid)) {
                                    checkingPreviousDrain = true;
                                    run.beforePreviousOutput(mc);
                                }
                                collectSettleTicks = 2;
                                ticksSinceProgress = 0;
                                idleGraceTicks = 0;
                                return Status.RUNNING;
                            } else if (!waitForBatch) {
                                if (emptyCell != null && emptyCell.room() == 0) return closeForOffload();
                                // 有合适容器但点击受限、仅等下一批凑整桶或要求专用桶，都不是缺通用单元。
                                sawOutputFluidWaitingForCells = !cokeBucketStage && emptyCell == null
                                        && outTank.canDrainSlot() && curOut.getFluid() != null
                                        && !DrainResupply.waitForFullCell(curOut.amount, remaining, working, capacity);
                                if (sawOutputFluidWaitingForCells && station.type == StationType.GT_SINGLEBLOCK)
                                    return requestDrainSupplies(curOut, false, target ? remaining : 0);
                                run.waitingOutputFluidName = curOut.getFluid() != null
                                        ? curOut.getFluid().getName()
                                        : "fluid";
                            }
                        }
                    }
                }

                // 每笔实收已入账，空间不足时先归仓，调度器回来只收余量。
                if (sawOutputFluidWaitingForCells && FluidGuiHelper.countFreePlayerSlots(slots) == 0) {
                    return closeForOffload();
                }

                // 最后一次提取动作后短暂等待，确保玩家背包物品数量完成同步
                if (collectSettleTicks > 0) {
                    collectSettleTicks--;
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
                    walkAction = machineOpen();
                    phase = Phase.WALK_AND_OPEN;
                    return Status.RUNNING;
                }
                boolean active = furnace != null ? furnace.cooking() : run.progressing() || ActiveMachineRun.processing(station, isStationWorking(te))
                        && (station.type != StationType.GT_SINGLEBLOCK
                        || !GtWindowStatus.stuttering(walkAction.readings(), open, station));
                if (furnace != null) run.unlitFurnaceInputs = furnace.needsFuel() ? furnace.inputs() : 0;
                lastObservedMachineActive = active;
                lastObservedInputSlotsNonEmpty = hasAnyNonCatalystInputInSlots(slots.machineInputSlots);
                if (checkIdleMachine(mc, open, slots, active)) return Status.RUNNING;
                // 两种收货模式共用同一份投料前背包基数。先核对已到账的成品，再决定是否要出门取货。
                if (!active && (mode == Mode.FULL || mode == Mode.COLLECT_OR_TOPUP)
                        && !run.isComplete() && !run.watchingMold() && run.castingSwitch == null
                        && (ticksSinceProgress == 10 || ticksSinceProgress % 20 == 19 || idleGraceTicks == 19)
                        && receivedAutoOutput(mc, open, slots)) {
                    phase = run.isComplete() ? Phase.RETRIEVE_AND_CLEANUP : Phase.CLOSING;
                    return Status.RUNNING;
                }

                // 4. 若机器腾出了输入空间（包括满足安全余量阈值的半满同种堆叠槽位！），顺手补投剩余输入原料
                if (run.hasRemainingInputsToLoad() && !triedTopUpThisVisit
                        && (shouldTrySolidTopUp(slots, active) || hasRemainingFluids())) {
                    triedTopUpThisVisit = true;
                    fluidTankFullThisPass = false;
                    phase = Phase.INSERT_INPUTS;
                    return Status.RUNNING;
                }

                if (active) {
                    triedAdjacentAutoOutputThisVisit = false;
                    run.sawActive = true;
                    run.everSawActivity = true;
                    run.emptyCollectVisits = 0;
                    ticksSinceProgress = 0;
                } else {
                    ticksSinceProgress++;
                    if (mode == Mode.FULL && ticksSinceProgress % 60 == 0)
                        triedAdjacentAutoOutputThisVisit = false;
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
                    if (curCirc != reqCirc) {
                        phase = Phase.CONFIGURE_CIRCUIT;
                        idleGraceTicks = 0;
                        run.emptyCollectVisits = 0;
                        return Status.RUNNING;
                    }
                }

                // 异步 COLLECT_OR_TOPUP 退出策略：机器仍在忙碌加工或其他站点有活可干时，绝不把玩家拴在原地干等！
                if (mode == Mode.COLLECT_OR_TOPUP && !run.watchingMold() && run.castingSwitch == null) {
                    boolean slowMachine = station.isBronzeSteam()
                            || station.type == StationType.RAILCRAFT_COKE_OVEN
                            || station.machineId.contains("cokeoven")
                            || station.machineId.contains("coke_oven")
                            || station.machineId.contains("primitiveblast");
                    int maxInlineWait = slowMachine ? 120 : 60;
                    int maxEmptyVisits = slowMachine ? 8 : 4;
                    if (active) {
                        if (sawOutputFluidWaitingForCells && visitCollected == 0 && !drainedAnyFluidThisVisit
                                && !loadedAnythingThisVisit && stage.recipe.primaryFluidInTank()) {
                            run.waitingForCellsVisits++;
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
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
                    // 原料仍在机内时利用已有的等待时间刷新一次读数，不额外开窗或移动。
                    if (idleGraceTicks == 1 && run.emptyCollectVisits + 1 >= maxEmptyVisits
                            && canRevisit()) {
                        com.gtnhrts.world.WorkshopObservations.get().beforePickup(station,
                                stage.recipe.primaryFluidInTank(), System.currentTimeMillis());
                    }
                    if (idleGraceTicks >= 10
                            && tryBeginAdjacentAutoOutputHarvest(mc, active, slots)) {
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
                    if (run.awaitingDelivery() || run.waitingForFirstOutput() || run.progressing() || canRevisit()
                            && run.waitingForSingleBatch(liveInputs(slots).values().stream().mapToInt(Integer::intValue).sum())) {
                        run.emptyCollectVisits = 0;
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    ShortInput shortage = shortInput(slots);
                    if (returnForMissingInput(mc, shortage)) return Status.RUNNING;
                    run.emptyCollectVisits++;
                    if (run.inaccessibleOutputBox != null && run.emptyCollectVisits >= 2) {
                        failureReason = AdjacentOutput.denied(run.inaccessibleOutputBox);
                        phase = Phase.RETRIEVE_AND_CLEANUP;
                        return Status.RUNNING;
                    }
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
                        failureReason = shortage != null ? inputProblem(shortage) : stage.recipe.hasChancedInputs()
                                ? station.displayName + " 未收齐产物，请核对概率消耗的原料 " + stage.recipe.inputs
                                        + " (" + run.collectedOutput + "/" + stage.expectedOutputCount + ")"
                                : furnace != null ? furnaceStallReason(furnace)
                                : station.type == StationType.ENDER_IO ? enderIoStallReason()
                                : station.type == StationType.GT_SINGLEBLOCK ? machineProblem(open, false)
                                : station.displayName + " stalled (" + run.collectedOutput + "/"
                                + stage.expectedOutputCount + ", check EU/steam/cleanroom/fluid/circuit #"
                                + reqCirc + ")";
                        failureReason += run.transitDetail();
                        phase = finishStalledVisit(slots);
                        return Status.RUNNING;
                    }
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }

                // 传统 Mode.FULL 原地等待循环
                if (run.hasRemainingInputsToLoad() && (shouldTrySolidTopUp(slots, active)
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
                int dynamicWaitLimit = run.waitLimit(false);
                if (totalWaitTicks > dynamicWaitLimit && !run.progressing()) {
                    if (!active && returnForMissingInput(mc, shortInput(slots))) return Status.RUNNING;
                    failureReason = station.type == StationType.GT_SINGLEBLOCK ? machineProblem(open, false)
                            : "Timed out waiting for " + station.displayName + " (" + run.collectedOutput
                            + "/" + stage.expectedOutputCount + " produced)";
                    phase = finishStalledVisit(slots);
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
                        && tryBeginAdjacentAutoOutputHarvest(mc, active, slots)) {
                    return Status.RUNNING;
                }
                if (ticksSinceProgress > run.waitLimit(true)) {
                    ShortInput shortage = shortInput(slots);
                    if (!active && returnForMissingInput(mc, shortage)) return Status.RUNNING;
                    failureReason = run.inaccessibleOutputBox != null ? AdjacentOutput.denied(run.inaccessibleOutputBox)
                            : shortage != null ? inputProblem(shortage)
                            : furnace != null ? furnaceStallReason(furnace)
                            : station.type == StationType.ENDER_IO ? enderIoStallReason()
                            : station.type == StationType.GT_SINGLEBLOCK ? machineProblem(open, false)
                            : station.displayName + " stalled (check EU/steam, cleanroom, fluid, or circuit #"
                            + reqCirc + ")";
                    phase = finishStalledVisit(slots);
                    return Status.RUNNING;
                }
                return Status.RUNNING;
            }

            case AUTO_OUTPUT_CHEST_COLLECT: {
                Status status = adjacentOutput.visit(mc, run, this::recordCollection);
                if (status == Status.FAILED) failureReason = adjacentOutput.failure;
                if (status != Status.DONE) return status;
                if (run.outputBlockedByInventory) return closeForOffload();
                // 空箱时回到原有的停机、概率配方和超时判断，不能每次开箱都重置等待时间。
                boolean empty = run.collectedOutput == collectedBeforeChest;
                // 成品进了相邻箱子，输入槽里的本单余液仍需回原机核对并回收。
                if (run.isComplete()) reportExtraBatches();
                boolean recoverFluid = run.borrowedMb > 0 || run.castingSwitch != null
                        || run.isDirectSolidifier() || MachineTransfer.hasFinishedRemainder(run, machineTile);
                if (empty || recoverFluid || AutoOutputHarvestPolicy.shouldReopenMachineAfterAutoOutputHarvest(
                        run.isComplete(),
                        mode == Mode.FULL,
                        run.hasRemainingInputsToLoad(),
                        lastObservedInputSlotsNonEmpty,
                        !run.catalystsLoaded.isEmpty())) {
                    walkAction = machineOpen();
                    resumePhase = Phase.valueOf(
                            AutoOutputHarvestPolicy.resolveResumePhaseAfterAutoOutputHarvest(run.isComplete()));
                    if (!empty) {
                        triedAdjacentAutoOutputThisVisit = false;
                        ticksSinceProgress = 0;
                    }
                    phase = Phase.WALK_AND_OPEN;
                    return Status.RUNNING;
                }
                phase = Phase.CLOSING;
                return Status.RUNNING;
            }

            case RETRIEVE_AND_CLEANUP: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                BlockPos3 tpos = station.getTelemetryPos();
                TileEntity te = mc.theWorld.getTileEntity(tpos.x, tpos.y, tpos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);

                if (mode == Mode.RESTORE_INPUT) return restoreInput(mc, open, slots);
                if (mode == Mode.RESTORE_TOOL) return reinstallTool(mc, open, slots);
                if (mode == Mode.RECLAIM_REMAINDER) {
                    // 回访只认本单留在原槽的余液，不碰电路、模具、产物和其他物品。
                    if (sameMachine(mc) && tryReclaimInput(mc, te, open, slots)) return Status.RUNNING;
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (!run.catalystsLoaded.isEmpty()) return retrieveCatalyst(mc, open, slots);

                if (run.isDirectSolidifier() && run.isComplete()) {
                    // 拔模时已经开始的那一炉仍会出粒。保持本工序占用，等服务端停机、输出槽稳定清空。
                    boolean hasOutput = slots.machineOutputSlots.stream().anyMatch(s -> s.getHasStack()
                            && ItemKeyAdapter.stackMatches(s.getStack(), stage.recipe.primaryOutput));
                    switch (solidifierFinish.check(hasOutput, isStationWorking(te))) {
                        case COLLECT:
                            phase = Phase.WAIT_AND_COLLECT;
                            return Status.RUNNING;
                        case WAIT:
                            return Status.RUNNING;
                        case TIMEOUT:
                            failureReason = RtsI18n.zhEn("固化器仍在加工，请检查机器 ",
                                    "Solidifier still running at ") + station.pos;
                            return Status.FAILED;
                        case CLEAR:
                            run.solidifierSettled = true;
                            break;
                    }
                }

                // 独立单机把同种底液和余液一起回收。管道和外部端口仍按原配额校验。
                if (run.borrowedMb > 0 && !run.isComplete()) {
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (run.borrowedMb > 0) {
                    var input = FluidGuiHelper.findInputTankFor(open, run.borrowedFluid);
                    int current = input == null ? 0 : FluidGuiHelper.getFluidAmountInTank(input, run.borrowedFluid);
                    if (current < run.borrowedMb && input != null && (current > 0 || emptyMoldTank(open))
                            && sameMachine(mc) && isStationWorking(te) && run.accountRunningBatch(current)) {
                        returnSyncWait = 0;
                        return Status.RUNNING;
                    }
                    if (current != run.borrowedMb && (current > 0 || emptyMoldTank(open))
                            && sameMachine(mc) && !isStationWorking(te)
                            && (run.castingSwitch == null || run.castingSwitch.stopped
                                || run.castingSwitch.ordinary && current == 0)
                            && run.reconcileExtraCast(current)) {
                        String product = stage.recipe.primaryOutput.displayName;
                        int extra = run.extraCastItems();
                        String unit = stage.recipe.primaryOutput.isFluid() ? " L" : " 件";
                        TaskManager.sendChat(RtsI18n.zhEn("「" + product + "」多做了 " + extra + unit + "，已收下",
                                "Collected " + extra + " extra " + product + "."));
                        returnSyncWait = 0;
                        return Status.RUNNING;
                    }
                    if (!run.matchesReturnLevel(current) && ++returnSyncWait <= FLUID_SYNC_TICKS) return Status.RUNNING;
                    if (current == 0 && emptyMoldTank(open) && sameMachine(mc) && !isStationWorking(te)
                            && fluid == null && mc.thePlayer.inventory.getItemStack() == null
                            && !ClickReceipts.live().unsettled()) {
                        String empty = run.borrowedFluid + " " + run.borrowedMb + " L";
                        if (run.retireEmptyInputRemainder()) {
                            com.gtnhrts.FailureLog.event("产物已收齐，原机输入槽为空，取消待回收 " + empty + " @" + station.pos);
                            returnSyncWait = 0;
                            return Status.RUNNING;
                        }
                    }
                    if (input == null || !input.canDrainSlot() || !run.matchesReturnLevel(current) || drainZeroAttempts >= 3) {
                        failureReason = "无法确认输入槽余液 " + run.borrowedFluid + "，预计 " + run.borrowedMb
                                + " L，实际 " + current + " L @" + station.pos;
                        return Status.FAILED;
                    }
                    var fit = run.drainSupply.usable(mc, FluidGuiHelper.returnContainer(mc, slots, input,
                            buildLiveReservedSolidItems(), station.type == StationType.GT_SINGLEBLOCK
                            && powerSwitch(machineWindow) != null && !isStationWorking(machineTile),
                            run.lastPourCarriers.get(run.borrowedFluid)));
                    if (fit == null) {
                        Status next = requestDrainSupplies(input.getValue(), false, 0);
                        if (inputLoans != null && demand != null && station.type == StationType.GT_SINGLEBLOCK
                                && !isStationWorking(te))
                            run.drainSupply.planReturnCarrier(mc, input, powerSwitch(open) != null, demand.get(), inputLoans);
                        return next;
                    }
                    if (!beginFluidDrainClick(mc, open, fit, input, input.getValue(), current)) {
                        if (ProductionInventory.freeSlots(mc) == 0) return closeForOffload();
                        failureReason = "缺少可回收余液的空容器 " + run.borrowedFluid + " " + current + " L @" + station.pos;
                        return Status.FAILED;
                    }
                    returnSyncWait = 0;
                    return Status.RUNNING;
                }
                if (run.castingSwitch != null) restoreCastingSwitch(mc, open, slots);
                if (run.mountedMold != null && run.mountedMold.held()) {
                    return restoreMountedMold(mc, open, slots);
                }
                if (tryReclaimInput(mc, te, open, slots)) return Status.RUNNING;
                // 只顺带收配方明确列出的副产液。主产物已够量时不为清空液槽再拆一只容器。
                if (cleanupDrainAttempts < 8 && drainZeroAttempts < 3 && !stage.recipe.extraOutputs.isEmpty()) {
                    var out = FluidGuiHelper.findSingleblockOutputTankWith(open, null);
                    FluidStack extra = out == null ? null : out.getValue();
                    if (extra != null && extra.getFluid() != null && extra.amount > 0) {
                        String name = extra.getFluid().getName();
                        boolean primary = stage.recipe.primaryFluidInTank()
                                && name.equalsIgnoreCase(stage.recipe.primaryOutput.getFluidName());
                        if (!primary && stage.recipe.extraOutputs.stream().anyMatch(ex -> ex.item != null
                                && ex.item.isFluid() && name.equalsIgnoreCase(ex.item.getFluidName()))) {
                            var fit = drainContainer(mc, slots, out, extra, false);
                            if (fit != null) {
                                cleanupDrainAttempts++;
                                if (beginFluidDrainClick(mc, open, fit, out, extra, extra.amount)) return Status.RUNNING;
                            }
                        }
                    }
                }

                phase = Phase.CLOSING;
                return Status.RUNNING;
            }

            case CLOSING: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null && open == machineWindow && open.windowId == machineWindowId) {
                    if (!yieldingOldBatch && ownsStop && restart(mc, open)) return Status.RUNNING;
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    if (station.type == StationType.GT_SINGLEBLOCK && stage.recipe.hasTankOutput()) {
                        var outputs = FluidGuiHelper.findFluidHandlers(open).stream()
                                .filter(h -> !h.isPhantom() && !h.canFillSlot() && h.canDrainSlot() && h.getFluidTank() != null)
                                .toList();
                        if (outputs.size() == 1) {
                            var h = outputs.get(0);
                            int stored = Math.max(h.getFluidTank().getFluidAmount(), h.getValue() == null ? 0 : h.getValue().amount);
                            run.observeOutputTank(h.getFluidTank().getCapacity(), stored);
                        }
                    }
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    machineWindow = null;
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

    /** While the two halves of a local refresh arrive, leave the container completely alone. */
    private boolean pollMachineRefresh(Minecraft mc, Container open) {
        if (localRefresh != null) {
            var status = localRefresh.poll(mc);
            if (status == IntegratedMachineSync.Status.WAITING) return true;
            localRefresh = null;
            if (!sameMachine(mc)) throw unresolved("核对投料时原机器或权限已变化");
            freshInventory = status == IntegratedMachineSync.Status.APPLIED;
            if (solid != null) {
                // Still settling the original transfer. Its own receipt and cursor recovery
                // have the pre-click baseline, so never add a second credit in the idle path.
                if (!freshInventory) throw unresolved("上次投料未收到完整的机器和光标同步");
                freshInventory = false;
                if (mc.thePlayer.inventory.getItemStack() != null)
                    throw new ClickReceipts.Hold("重新核对本次投料的光标余量");
                return false;
            }
            if (mc.thePlayer.inventory.getItemStack() != null) {
                if (!freshInventory || !run.inputCheck.ownsCursor(run, mc.thePlayer.inventory, open,
                        ContainerSlotAdapter.inspect(open, station, machineTile), machineConnection, machineTile))
                    throw unresolved("核对投料时无法确认光标物品来源");
                refreshedCursor = CursorReturn.backpack(mc, open, () -> sameMachine(mc), () -> {});
            }
        }
        if (refreshedCursor == null) return false;
        if (refreshedCursor.tick(mc)) refreshedCursor = null;
        return true;
    }

    // 已投的晶圆等还在原机时，按刚读到的槽位补装工具，不重投原料。
    private boolean restoreIdleTool(ContainerSlotAdapter slots) {
        if (station.type != StationType.GT_SINGLEBLOCK || stage.requiredTools.isEmpty()
                || run.isDirectSolidifier() || run.usesMachineIo() || liveInputs(slots).isEmpty()) return false;
        for (ItemKey tool : stage.requiredTools) {
            if (findLoadedCatalystSlot(slots, tool) != null || stage.consumedInputs.containsKey(tool)) continue;
            Slot source = findMatchingPlayerSlot(slots, tool);
            if (source == null || findCatalystDestinationSlot(slots, tool, source.getStack()) == null) continue;
            if (!run.catalystsToLoad.contains(tool)) run.catalystsToLoad.add(tool);
            return true;
        }
        return false;
    }

    /** Only idle visits need a second look. Give configured outputs and active machines priority.
     * A normal asynchronous return already has a new window. Never reopen on every poll. */
    private boolean checkIdleMachine(Minecraft mc, Container open, ContainerSlotAdapter slots, boolean active) {
        if (!active && run.loadedOnce && ticksSinceProgress == 1 && mode == Mode.FULL && canRevisit()) {
            com.gtnhrts.world.WorkshopObservations.get().beforePickup(station,
                    stage.recipe.primaryFluidInTank(), System.currentTimeMillis());
        }
        boolean refreshed = freshInventory;
        freshInventory = false;
        if (active || run.watchingMold() || run.isComplete() || !run.loadedOnce || run.boundLine != null
                || run.parallel != null || sawOutputFluidWaitingForCells || run.outputDrainReceipt != null) {
            refreshingRemote = false;
            return false;
        }
        if (refreshingRemote) {
            // Wait for the new inventory, not the empty placeholders constructed by the GUI.
            if (!ChestWindowSync.received(open) && ++ticksSinceProgress < RECEIPT_TIMEOUT) return true;
            refreshingRemote = false;
            refreshed = true;
        }
        if (!refreshed && ticksSinceProgress < (mode == Mode.COLLECT_OR_TOPUP ? 10 : 40)) return false;
        if (ClickReceipts.live().unsettled() || mc.thePlayer.inventory.getItemStack() != null || !clicker.isIdle())
            return true;
        if (!sameMachine(mc) || !refreshed && !run.inputCheck.beginRefresh(run.collectedOutput)) return false;
        if (!refreshed) {
            localRefresh = IntegratedMachineSync.request(mc, open);
            if (localRefresh != null) return true;
        }
        int missing = run.inputCheck.reconcile(run, mc.thePlayer.inventory, open, slots, machineConnection, machineTile);
        boolean toolMissing = (refreshed || ChestWindowSync.received(open)) && restoreIdleTool(slots);
        if (missing > 0 || toolMissing) {
            com.gtnhrts.FailureLog.event("核对机器短投 @" + station.pos + " 补投=" + missing
                    + " 待投=" + run.remainingItemsToLoad + " 待装工具=" + run.catalystsToLoad);
            run.emptyCollectVisits = 0;
            ticksSinceProgress = idleGraceTicks = blockedInputTicks = missingInputSyncTicks = 0;
            triedTopUpThisVisit = false;
            phase = Phase.INSERT_INPUTS;
            return true;
        }
        // Multiplayer servers don't need to install RTS. Only a foreground visit can be
        // holding a stale window indefinitely; a furnace already has its own refresh policy.
        if (!refreshed && mode == Mode.FULL && station.type != StationType.VANILLA_FURNACE
                && mc.getNetHandler() != null && !hasPendingTransfer() && windowRecovery.tryReopen()) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            if (HeadlessContainerHelper.getOpenServerContainer(mc) == open) return false;
            refreshingRemote = true;
            ticksSinceProgress = 0;
            resumePhase = Phase.WAIT_AND_COLLECT;
            walkAction = machineOpen();
            phase = Phase.WALK_AND_OPEN;
            return true;
        }
        return false;
    }

    /** 只返回携带容器的依据。实际抽取须等原窗口同步并核对槽位、流体和液位。 */
    public static FluidStack retainedInput(Minecraft mc, ActiveMachineRun run) {
        if (mc == null || mc.theWorld == null || run == null
                || run.pouredByRunInputFluidMb.isEmpty() && run.reusedRemainders.isEmpty()) return null;
        var station = run.assignedStation;
        if (station == null || station.type != StationType.GT_SINGLEBLOCK || !run.directOperationPermitted()) return null;
        var pos = station.getTelemetryPos();
        var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        var rest = MachineTransfer.retainedInput(run, tile);
        return rest == null ? null : rest.copy();
    }

    public static boolean hasReturnTank(Minecraft mc, ActiveMachineRun run, FluidStack rest, Map<ItemKey, Integer> reserved) {
        var pos = run.assignedStation.getTelemetryPos();
        return MachineTransfer.returnTank(mc, mc.theWorld.getTileEntity(pos.x, pos.y, pos.z), rest, reserved) != null;
    }

    private boolean tryReclaimInput(Minecraft mc, TileEntity te, Container open, ContainerSlotAdapter slots) {
        if (station.type != StationType.GT_SINGLEBLOCK || drainZeroAttempts != 0
                || !MachineTransfer.hasFinishedRemainder(run, te)) return false;
        // 开窗、产物、停机和输入槽更新不一定在同一刻抵达。工作中不得抽取。
        var input = isStationWorking(te) ? null : MachineTransfer.finishedRemainder(run, te, open);
        if (input == null) return ++returnSyncWait <= FLUID_SYNC_TICKS;
        FluidStack rest = input.getValue();
        var refill = MachineTransfer.returnTank(mc, te, rest, buildLiveReservedSolidItems());
        if (refill != null && powerSwitch(open) != null) {
            for (Slot slot : slots.playerSlots) {
                if (slot.getSlotIndex() != refill.inventoryIndex() || !slot.canTakeStack(mc.thePlayer)) continue;
                var plan = FluidGuiHelper.refillPlan(input, slot.getStack(), rest.amount);
                if (plan == null || plan.gain() != rest.amount) break;
                var original = new FluidGuiHelper.DrainFit(slot, plan.result(), plan.gain(), 1);
                if (!beginFluidDrainClick(mc, open, original, input, rest, rest.amount)) break;
                fluid.reclaimingRemainder = true;
                return true;
            }
        }
        var fit = drainContainer(mc, slots, input, rest, true);
        if (fit == null || fit.unitMb() <= 0 || fit.unitMb() > rest.amount
                || !FluidGuiHelper.canReturnRefill(slots, fit.source(), fit.filled())
                || !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, fit.filled())
                || !beginFluidDrainClick(mc, open, fit, input, rest, rest.amount)) return false;
        fluid.reclaimingRemainder = true;
        return true;
    }

    private Phase rejectedPour(TileEntity tile, String fluidName) {
        return run.isDirectSolidifier() && !run.catalystsLoaded.isEmpty() && !isStationWorking(tile)
                && run.getPouredInputFluidMb(fluidName) == 0 && run.collectedOutput == 0
                ? Phase.RETRIEVE_AND_CLEANUP : Phase.CLOSING;
    }

    /** 异步回访也要在凑够目标时拔模。大单元按最后一批已扣的液量提前拔模，收货仍以实收为准。 */
    private boolean readyToPullCatalyst(Container open, ContainerSlotAdapter slots) {
        if (run.catalystsLoaded.isEmpty() || stage.recipe.primaryOutput.isFluid()
                || !stage.recipe.hasFluidInputs() || (mode != Mode.FULL && !run.isDirectSolidifier())) return false;
        if (run.castingSwitch != null) return false;
        if (run.watchingMold()) {
            var input = FluidGuiHelper.findInputTankFor(open, run.borrowedFluid);
            int remaining = input == null ? 0 : FluidGuiHelper.getFluidAmountInTank(input, run.borrowedFluid);
            if (remaining > 0 && remaining <= run.borrowedMb) return true;
        }
        long produced = run.collectedOutput;
        for (Slot slot : slots.machineOutputSlots) {
            if (slot.getHasStack() && ItemKeyAdapter.stackMatches(slot.getStack(), stage.recipe.primaryOutput)) {
                produced += slot.getStack().stackSize;
            }
        }
        return produced >= run.expectedHarvest();
    }

    /** A permanently mounted mold is on loan only between an acknowledged removal and its return. */
    public static final class MountedMold {
        private final TileEntity tile;
        private final int slotNumber, index;
        private final ItemStack sample;
        private int carriedBefore = -1;

        private MountedMold(TileEntity tile, Slot slot) {
            this.tile = tile;
            slotNumber = slot.slotNumber;
            index = slot.getSlotIndex();
            sample = slot.getStack().copy();
        }

        public boolean held() { return carriedBefore >= 0; }

        private boolean originalSlot(TileEntity current, Slot slot) {
            return current == tile && slot != null && slot.slotNumber == slotNumber && slot.getSlotIndex() == index;
        }

        private boolean installed(TileEntity current, Slot slot) {
            return !held() && originalSlot(current, slot) && MachineInputCheck.sameStack(sample, slot.getStack())
                    && slot.getStack().stackSize == 1;
        }
    }

    private boolean removableMold(Minecraft mc, ContainerSlotAdapter slots) {
        var origin = run.mountedMold;
        if (stage.requiredTools.size() != 1) return false;
        Slot slot = findLoadedCatalystSlot(slots, stage.requiredTools.get(0));
        if (slot == null || !slot.canTakeStack(mc.thePlayer) || slot.getStack().stackSize != 1) return false;
        return origin == null ? run.catalystsLoaded.equals(stage.requiredTools)
                : run.catalystsLoaded.isEmpty() && origin.installed(machineTile, slot);
    }

    static boolean emptyMoldTank(Container open) {
        var tanks = FluidGuiHelper.findFluidHandlers(open).stream().filter(t -> t.canFillSlot()).toList();
        return tanks.size() == 1 && tanks.get(0).getFluidTank() != null
                && tanks.get(0).getFluidTank().getFluidAmount() == 0;
    }

    private boolean canReinstall(Minecraft mc, Container open, ContainerSlotAdapter slots, Slot dst) {
        var original = toolLoans.latest();
        return original.run() == run && original.original(machineTile, dst) && sameMachine(mc)
                && !isStationWorking(machineTile) && (!run.isDirectSolidifier() || emptyMoldTank(open))
                && (slots.machineInputSlots.contains(dst) || dst == slots.specialSlot)
                && !dst.getHasStack() && dst.isItemValid(original.sample())
                && slots.machineInputSlots.stream().noneMatch(s -> s != slots.circuitSlot && s.getHasStack());
    }

    private boolean returnSlot(Minecraft mc, ContainerSlotAdapter slots, Slot dst, int remaining) {
        var loan = inputLoans.latest();
        return loan.original(machineTile, dst) && sameMachine(mc) && !working(mc, slots, machineTile)
                && slots.machineInputSlots.contains(dst) && dst != slots.circuitSlot && dst != slots.fuelSlot
                && loan.fits(dst, remaining);
    }

    private boolean returnTank(FluidSlotSyncHandler tank) {
        var loan = inputLoans.latest();
        var liquid = loan.liquid();
        if (tank == null || tank.isPhantom() || !tank.canFillSlot() || !tank.canDrainSlot()
                || tank.getFluidTank() == null || tank.getFluidTank().getCapacity() != loan.capacity()
                || !tank.getFilter().test(liquid) || tank.getValue() != null && tank.getValue().amount > 0
                && !liquid.isFluidEqual(tank.getValue())) return false;
        try {
            int level = tank.getFluidTank().getFluidAmount();
            return level == (tank.getValue() == null ? 0 : tank.getValue().amount)
                    && level >= 0 && liquid.amount <= loan.capacity() - level
                    && tank.getFluidTank().fill(liquid.copy(), false) == liquid.amount;
        } catch (RuntimeException | LinkageError unsupported) {
            return false;
        }
    }

    private Status restoreInput(Minecraft mc, Container open, ContainerSlotAdapter slots) {
        if (inputRestored) {
            phase = Phase.CLOSING;
            return Status.RUNNING;
        }
        var loan = inputLoans.latest();
        var sample = loan.sample();
        if (loan.run() == run && loan.tile() == machineTile && sameMachine(mc) && !working(mc, slots, machineTile)
                && MachineTransfer.carried(mc.thePlayer.inventory, sample) >= Math.max(
                        (long) loan.baseline() + sample.stackSize,
                        (long) inputLoans.held(sample) + MachineCustody.reserved(sample, demand.get()))) {
            for (var src : slots.playerSlots) {
                if (!ClickPrediction.sameKind(sample, src.getStack()) || !src.canTakeStack(mc.thePlayer)) continue;
                if (loan.liquid() == null) {
                    Slot dst = loan.number() < open.inventorySlots.size() ? open.getSlot(loan.number()) : null;
                    if (!returnSlot(mc, slots, dst, sample.stackSize)) break;
                    beginLoad(mc, open, src, dst, Kind.RETURN_INPUT, loan.key(),
                            Math.min(sample.stackSize, src.getStack().stackSize), 0);
                } else {
                    var tanks = FluidGuiHelper.findFluidHandlers(open);
                    if (loan.number() >= tanks.size()) break;
                    var tank = tanks.get(loan.number());
                    var empty = MachineTransfer.Fluid.returnEmpty(sample, loan.liquid());
                    if (!returnTank(tank) || empty == null || !ItemKeyAdapter.isEmptyFluidContainer(empty)
                            || !FluidGuiHelper.canReturnRefill(slots, src, empty)) continue;
                    fluid = new MachineTransfer.Fluid(mc, open, tank, src.getStack(), loan.liquid(),
                            ItemKey.fluid(loan.liquid().getFluid().getName()), empty, loan.liquid().amount,
                            1, false, true, false);
                    fluid.restoring = true;
                    fluid.resultBefore = MachineTransfer.carried(mc.thePlayer.inventory, empty);
                    beginFluidSlotClick(mc, open, src, tank);
                }
                return Status.RUNNING;
            }
        }
        if (++returnSyncWait < FLUID_SYNC_TICKS) return Status.RUNNING;
        failureReason = RtsI18n.zhEn("原机、原槽、容量或背包已变化", "Machine, slot, capacity or inventory changed");
        phase = Phase.CLOSING;
        return Status.RUNNING;
    }

    private Status reinstallTool(Minecraft mc, Container open, ContainerSlotAdapter slots) {
        if (reinstalled) {
            phase = Phase.CLOSING;
            return Status.RUNNING;
        }
        var original = toolLoans.latest();
        Slot dst = original.number() < open.inventorySlots.size() ? open.getSlot(original.number()) : null;
        if (canReinstall(mc, open, slots, dst)
                && MachineTransfer.carried(mc.thePlayer.inventory, original.sample()) > original.carriedBefore()) {
            for (var src : slots.playerSlots) {
                if (!ClickPrediction.sameKind(original.sample(), src.getStack()) || !src.canTakeStack(mc.thePlayer)) continue;
                beginLoad(mc, open, src, dst, Kind.REINSTALL, original.key(), 1, 0);
                return Status.RUNNING;
            }
        }
        if (++returnSyncWait < FLUID_SYNC_TICKS) return Status.RUNNING;
        failureReason = RtsI18n.zhEn("原机、输入槽或背包已变化", "Machine, input or inventory changed");
        phase = Phase.CLOSING;
        return Status.RUNNING;
    }

    private Status restoreMountedMold(Minecraft mc, Container open, ContainerSlotAdapter slots) {
        MountedMold origin = run.mountedMold;
        if (!run.isComplete() || !run.solidifierSettled || run.hasFluidReturns() || !sameMachine(mc)
                || machineTile != origin.tile || isStationWorking(machineTile)) {
            throw unresolved("原机状态已变化，模具暂留背包，请核对原机");
        }
        // Reinstalling into a refilled tank could trigger an unsolicited third cast.
        if (!emptyMoldTank(open)) {
            if (++returnSyncWait <= FLUID_SYNC_TICKS) return Status.RUNNING;
            throw unresolved("原机液槽未确认清空，模具暂留背包");
        }
        Slot dst = origin.slotNumber < open.inventorySlots.size() ? open.getSlot(origin.slotNumber) : null;
        if (!origin.originalSlot(machineTile, dst) || (!slots.machineInputSlots.contains(dst) && dst != slots.specialSlot)
                || dst.getHasStack() || !dst.isItemValid(origin.sample)) {
            throw unresolved("原模具槽已占用或不可写，模具暂留背包");
        }
        if (MachineTransfer.carried(mc.thePlayer.inventory, origin.sample) != origin.carriedBefore + 1) {
            throw unresolved("背包模具数量已变化，请核对原机和背包");
        }
        for (Slot src : slots.playerSlots) {
            if (!MachineInputCheck.sameStack(origin.sample, src.getStack()) || !src.canTakeStack(mc.thePlayer)) continue;
            beginLoad(mc, open, src, dst, Kind.RESTORE_MOLD, stage.requiredTools.get(0), 1, 0);
            return Status.RUNNING;
        }
        throw unresolved("无法确认原机的模具，请核对背包");
    }

    /** Only take our own tool or the verified mold temporarily needed to stop this cast. */
    private Status retrieveCatalyst(Minecraft mc, Container open, ContainerSlotAdapter slots) {
        ItemKey catalyst = run.catalystsLoaded.get(0);
        Slot slot = findLoadedCatalystSlot(slots, catalyst);
        if (slot == null) {
            if (++catalystPickupAttempts < FLUID_SYNC_TICKS) return Status.RUNNING;
            throw unresolved("原工具已不在机器中，未确认回收 " + catalyst.displayName);
        }
        if (run.mountedMold != null && !run.mountedMold.installed(machineTile, slot)) {
            throw unresolved("原机的模具已变化，请核对输入槽");
        }
        if (!MachineCleanupHelper.canPlayerReceive(slots, slot.getStack())) return closeForOffload();
        beginTake(mc, open, slot, Kind.TOOL_OUT, catalyst);
        ticksSinceProgress = 0;
        return Status.RUNNING;
    }

    static final class SolidifierFinish {
        enum Result { COLLECT, WAIT, CLEAR, TIMEOUT }
        private int emptyTicks;
        private int busyTicks;
        private int lastStack;
        private int unchangedTicks;

        /** 剩下少量粒时逐刻看输出槽，够数就拔模。此时反复搬运会错过停机时机。 */
        boolean waitForLastItems(int remaining, int inSlot, int capacity) {
            if (inSlot <= 0 || inSlot >= remaining || remaining > capacity || remaining - inSlot > 16) {
                lastStack = unchangedTicks = 0;
                return false;
            }
            if (inSlot != lastStack) {
                lastStack = inSlot;
                unchangedTicks = 0;
            }
            // 机器停电或需要补料时仍要走常规收取、补料和超时判断。
            return ++unchangedTicks <= 8;
        }

        Result check(boolean hasOutput, boolean working) {
            if (hasOutput) {
                emptyTicks = busyTicks = 0;
                return Result.COLLECT;
            }
            if (working) {
                emptyTicks = 0;
                return ++busyTicks >= 200 ? Result.TIMEOUT : Result.WAIT;
            }
            return ++emptyTicks >= 8 ? Result.CLEAR : Result.WAIT;
        }
    }

    static boolean needsInputSpace(ActiveMachineRun run, java.util.function.Predicate<String> hasCompatibleTank) {
        return run.remainingFluidsToLoad.entrySet().stream().anyMatch(e -> e.getValue() > 0
                && run.directInput(e.getKey()) && !hasCompatibleTank.test(e.getKey().getFluidName()));
    }

    static boolean canClearInput(ActiveMachineRun run, boolean drainable, int failedAttempts) {
        return run.boundLine == null && drainable && failedAttempts < 3;
    }

    private FluidSlotSyncHandler unrelatedInputTank(Container open) {
        if (!needsInputSpace(run, name -> FluidGuiHelper.findInputTankFor(open, name) != null)) return null;
        return conflictingInputTank(open);
    }

    private FluidSlotSyncHandler conflictingInputTank(Container open) {
        FluidSlotSyncHandler locked = null;
        for (var tank : FluidGuiHelper.findFluidHandlers(open)) {
            if (!tank.canFillSlot()) continue;
            FluidStack current = tank.getValue();
            if (current == null || current.getFluid() == null || current.amount <= 0) continue;
            String name = current.getFluid().getName();
            if (isCokeOvenBucketRecipe() && name.equalsIgnoreCase(resolveCokeOvenBucketFluidName())) continue;
            if (stage.recipe.piped(name) || stage.consumedInputs.keySet().stream().filter(ItemKey::isFluid)
                    .anyMatch(input -> name.equalsIgnoreCase(input.getFluidName()))) continue;
            if (tank.canDrainSlot()) return tank;
            locked = tank;
        }
        return locked;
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
            if (isInstalledTool(st)) continue;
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

    private void reportExtraBatches() {
        if (run.extraFluidBatches() <= 0 || run.extraFluidReported || !run.isComplete()) return;
        int extra = run.expectedHarvest() - stage.expectedOutputCount;
        var product = stage.recipe.primaryOutput;
        String quantity = product.isFluid() ? extra + " L " + product.displayName : product.displayName + " ×" + extra;
        TaskManager.sendChat(RtsI18n.zhEn("末只单元多加工 " + run.extraFluidBatches() + " 批，已多收 " + quantity,
                "Collected extra " + quantity + " from the last cell (" + run.extraFluidBatches() + " extra batches)."));
        run.extraFluidReported = true;
    }

    static int receivedCellUnits(ActiveMachineRun run, ItemStack stack, int received) {
        int units = computeTargetUnitsContainedInInputStack(stack, run.stage.recipe.primaryOutput, received);
        return Math.min(units, Math.max(0, run.expectedHarvest() - run.collectedOutput));
    }

    private boolean receivedAutoOutput(Minecraft mc, Container open, ContainerSlotAdapter slots) {
        if (lastObservedInputSlotsNonEmpty || !AdjacentOutput.hasDirectOutput(station.type)
                || run.boundLine != null || run.parallel != null || hasPendingTransfer() || !clicker.isIdle()
                || mc.thePlayer.inventory.getItemStack() != null || ClickReceipts.live().unsettled()) return false;
        var key = stage.recipe.primaryOutput;
        if (key.isFluid()) {
            // 单元产物由原有的单元回执核对。槽内仍有目标液体时先正常排液。
            if (!stage.recipe.primaryFluidInTank() || run.outputDrainReceipt != null
                    || FluidGuiHelper.findSingleblockOutputTankWith(open, key.getFluidName()) != null
                    || !AdjacentOutput.exports(mc, station.getTelemetryPos(), open, "fluidAutoOutput")) return false;
        } else if (currentProductCount(slots) > 0 || !triedAdjacentAutoOutputThisVisit && !run.outputBoxes.isEmpty()) {
            return false;
        }
        int bag = com.gtnhrts.production.execution.JobRecoveryManager.countTargetInInventory(mc, key);
        int gained = run.unrecordedOutput(bag);
        if (gained <= 0) return false;
        // 玩家也可能在暂停时帮忙收完。开关不代表背包实物，净增已扣除旧库存及其他取料。
        if (!key.isFluid() && gained < run.expectedHarvest() - run.collectedOutput && !triedAdjacentAutoOutputThisVisit
                && !AdjacentOutput.exports(mc, station.getTelemetryPos(), open, "itemAutoOutput")) return false;
        recordCollection(gained);
        ItemMovements.confirmedAt(ItemMovements.Action.RECEIVE, station.pos, key, gained);
        ItemMovements.move(ItemMovements.Action.RECEIVE, key, gained, station.displayName,
                RtsI18n.zhEn("背包", "Inventory"));
        com.gtnhrts.FailureLog.event("机器产物已入包 @" + station.pos + " " + key + " 新增=" + gained
                + " 还需=" + (run.expectedHarvest() - run.collectedOutput));
        return true;
    }

    private void recordCollection(int amount) {
        if (amount <= 0) return;
        windowRecovery.onProgress();
        run.collectedOutput = (int) Math.min(Integer.MAX_VALUE, (long) run.collectedOutput + amount);
        visitCollected = (int) Math.min(Integer.MAX_VALUE, (long) visitCollected + amount);
        run.everSawActivity = true;
        ticksSinceProgress = 0;
        run.emptyCollectVisits = 0;
        run.waitingForCellsVisits = 0;
        triedTopUpThisVisit = false;
    }


    private Status requestDrainSupplies(FluidStack liquid, boolean previous, int plannedMb) {
        if (hasPendingTransfer() || !clicker.isIdle()) throw unresolved("排液尚未确认，不能离开机器补取容器");
        if (phase == Phase.RETRIEVE_AND_CLEANUP) run.drainSupply.requestReturn(station.pos, liquid);
        else run.drainSupply.request(station.pos, liquid, previous, plannedMb);
        phase = Phase.CLOSING;
        return Status.RUNNING;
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

    private void beginFluidSlotClick(Minecraft mc, Container open, Slot cellSlot, FluidSlotSyncHandler targetTank) {
        if (!cellSlot.canTakeStack(mc.thePlayer) || !ClickPrediction.same(fluid.source, cellSlot.getStack())) {
            if (refillSwitch != null) cancelRefill = true;
            else discardUnsentFluid();
            return;
        }
        fluid.origin = cellSlot;
        clicker.enqueueLeftClick(open, cellSlot.slotNumber);
        fluidTank = targetTank;
        fluid.cooldown = 1;
    }

    // 只追踪本次排出的主产物。旧库存、前一批收料和槽位下降本身均不能确认本次到账。
    public static final class OutputDrainReceipt {
        enum State { WAITING, RECEIVED, TIMEOUT }

        private final int collectedBefore;
        private final int inventoryBefore;
        private final int drainedMb;
        private final int expectedMb;
        // 原本要关窗的那一 tick 再查一次，确认到账和判定失败在同一 tick 完成。
        private int ticksLeft = FLUID_SYNC_TICKS + 1;

        OutputDrainReceipt(int collectedBefore, int drainedMb, int targetMb, int inventoryBefore) {
            this.collectedBefore = collectedBefore;
            this.inventoryBefore = inventoryBefore;
            this.drainedMb = drainedMb;
            this.expectedMb = Math.min(drainedMb, Math.max(0, targetMb - collectedBefore));
        }

        // 暂停期间可能取放物品。增量超过该槽实际减少量时来源不明，不能擅自归给原工序。
        void reconcileInterrupted(ActiveMachineRun run, int inventoryNow) {
            int gain = inventoryNow - inventoryBefore;
            if (run.outputDrainReceipt != this || gain <= 0 || gain > drainedMb) return;
            int newlyReceived = Math.min(expectedMb, gain) - received(run.collectedOutput);
            if (newlyReceived <= 0) return;
            run.collectedOutput += newlyReceived;
            run.everSawActivity = true;
            run.emptyCollectVisits = 0;
            run.waitingForCellsVisits = 0;
        }

        int received(int collectedNow) {
            return Math.max(0, collectedNow - collectedBefore);
        }

        State check(int collectedNow) {
            if (received(collectedNow) >= expectedMb) return State.RECEIVED;
            return ticksLeft-- > 0 ? State.WAITING : State.TIMEOUT;
        }
    }

    private Status pollOutputDrain() {
        OutputDrainReceipt receipt = run.outputDrainReceipt;
        // 新排液必须由对应的完整容器回执结算。孤立的回执不能凭恢复后同名库存变化补账。
        switch (receipt.check(run.collectedOutput)) {
            case WAITING: return Status.RUNNING;
            case RECEIVED:
                run.outputDrainReceipt = null;
                return Status.RUNNING;
            default:
                String fluid = stage.recipe.primaryOutput.displayName;
                String amounts = receipt.received(run.collectedOutput) + "/" + receipt.expectedMb + " mB";
                failureReason = station.displayName + " " + RtsI18n.zhEn(
                        fluid + " 已排出，背包仅确认 " + amounts,
                        fluid + " drained, inventory confirmed only " + amounts);
                throw unresolved(failureReason);
        }
    }

    record DrainBatch(boolean wholeStack, int clicks) {
        // 左键会处理光标上的整组，还可能再灌一个零头。不同装量不能叠放，零头留到下一轮核对。
        static DrainBatch plan(int tankMb, int unitMb, long neededMb, int stack, int room, boolean allowBatch) {
            if (neededMb <= 0 || unitMb <= 0) return new DrainBatch(false, 0);
            // 最后一只容器可以多装。按实际装量验收，按剩余需求记进度。
            int wanted = (int) Math.min(Integer.MAX_VALUE, 1 + (neededMb - 1) / unitMb);
            int count = directFillCount(tankMb, unitMb, wanted, Math.min(stack, room));
            boolean all = allowBatch && count > 1 && (count == stack || (long) count * unitMb == tankMb);
            return new DrainBatch(all, all ? 1 : Math.min(count, 16));
        }
    }

    static boolean postponeDrain(int stored, int capacity, int perBatch, int remaining, boolean working) {
        // 加工时不为零头反复开槽。若再产一批会堵住输出，先收货腾空间。
        return working && stored > 0 && stored < remaining && perBatch > 0 && (long) stored + perBatch <= capacity;
    }

    private FluidGuiHelper.DrainFit drainContainer(Minecraft mc, ContainerSlotAdapter slots,
                                                     FluidSlotSyncHandler tank, FluidStack liquid, boolean preferBulk) {
        return run.drainSupply.usable(mc, FluidGuiHelper.preferSafeContainer(mc, slots, liquid, buildLiveReservedSolidItems(),
                tank, preferBulk, Integer.MAX_VALUE, station.type == StationType.GT_SINGLEBLOCK
                        && powerSwitch(machineWindow) != null && !isStationWorking(machineTile)));
    }

    private boolean beginFluidDrainClick(Minecraft mc, Container open, FluidGuiHelper.DrainFit fit,
                                         FluidSlotSyncHandler targetTank,
                                         FluidStack fluid, long neededMb) {
        return beginFluidDrainClick(mc, open, fit, targetTank, fluid, neededMb, false);
    }

    private boolean beginFluidDrainClick(Minecraft mc, Container open, FluidGuiHelper.DrainFit fit,
                                         FluidSlotSyncHandler targetTank, FluidStack fluid, long neededMb,
                                         boolean single) {
        ItemStack empty = fit.source().getStack();
        if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, fit.filled())) {
            throw unresolved(HotItemSafetyHelper.carrierWarning(fit.filled()));
        }
        int room = fit.room();
        // 点击送达时液槽可能已补满。若并非整组可用，不能越过余量或占用后续工序预留的空单元。
        boolean canUseStack = (room >= empty.stackSize && (long) empty.stackSize * fit.unitMb() <= neededMb)
                || (targetTank.getFluidTank() != null && targetTank.getFluidTank().getCapacity() == fluid.amount);
        DrainBatch batch = single ? new DrainBatch(false, 1) : DrainBatch.plan(fluid.amount, fit.unitMb(), neededMb, empty.stackSize, room,
                canUseStack && drainZeroAttempts == 0);
        if (batch.clicks() == 0) return false;
        // 批量只发一个包，液槽在途中还能继续补液。上限取可用且未预留的容器数。
        int fills = batch.wholeStack() ? Math.min(room, empty.stackSize) : batch.clicks();
        this.fluid = new MachineTransfer.Fluid(mc, open, targetTank, empty, fluid, null, fit.filled(),
                fit.unitMb(), fills, batch.wholeStack(),
                single || phase == Phase.INSERT_INPUTS || phase == Phase.RETRIEVE_AND_CLEANUP && targetTank.canFillSlot(), false);
        partialCellIdleTicks = 0;
        GtnhRtsMod.LOG.info("[MachineProcess] Draining {}L {} from {} (need={}L, batch={}, burst={}, cell={}x{}, room={})",
                fluid.amount, this.fluid.name, station.displayName, neededMb,
                batch.wholeStack(), batch.clicks(), empty.copy().getDisplayName(), empty.stackSize, room);
        if (this.fluid.refill != null) {
            if (station.type != StationType.GT_SINGLEBLOCK || powerSwitch(open) == null
                    || fit.unitMb() > neededMb || !sameMachine(mc) || !clicker.isIdle()
                    || mc.thePlayer.inventory.getItemStack() != null) {
                discardUnsentFluid();
                return true;
            }
            refillSlot = fit.source().getSlotIndex();
            waitingForStop = true;
            refillSwitch = new RefillSwitch();
            reopenForPower(mc);
        } else beginFluidSlotClick(mc, open, fit.source(), targetTank);
        return true;
    }

    private ClickReceipts.Hold unresolved(String message) {
        com.gtnhrts.FailureLog.event("机器操作待核对 " + message + " " + diagnosticDetail());
        return new ClickReceipts.Hold(message + " @" + station.pos);
    }

    private int currentProductCount(ContainerSlotAdapter slots) {
        int total = 0;
        for (Slot slot : slots.machineOutputSlots) {
            if (slot != null && slot.getHasStack() && ItemKeyAdapter.stackMatches(slot.getStack(), stage.recipe.primaryOutput))
                total += slot.getStack().stackSize;
        }
        return total;
    }

    private void beginLoad(Minecraft mc, Container open, Slot src, Slot dst, Kind kind, ItemKey key,
                           int amount, int reserved) {
        if (!src.canTakeStack(mc.thePlayer) || !src.getHasStack() || src.getStack().stackSize < amount
                || !dst.isItemValid(src.getStack()) || dst.getHasStack() && !canStacksMerge(src.getStack(), dst.getStack())
                || Math.min(dst.getSlotStackLimit(), src.getStack().getMaxStackSize())
                        - (dst.getHasStack() ? dst.getStack().stackSize : 0) < amount) {
            reselectSlot();
            return;
        }
        solid = new MachineTransfer.Solid(mc.thePlayer.inventory, kind, dst, src.getStack(), key, amount, reserved);
        if (kind == Kind.INPUT || kind == Kind.FUEL) {
            if (kind == Kind.INPUT) {
                solid.inputSource = src;
                clicker.enqueueMachineInput(open, src, dst, amount);
            }
            else clicker.enqueueDeposit(open, src, dst, amount);
            solid.dispatch(mc, open, clicker);
        } else clicker.enqueueMoveExact(open, src, dst, amount);
    }

    private boolean trackTake(Minecraft mc, Slot src, Kind kind, ItemKey key, int requested) {
        if (!src.canTakeStack(mc.thePlayer) || !src.getHasStack() || src.getStack().stackSize < requested) {
            reselectSlot();
            return false;
        }
        if (HotItemSafetyHelper.unsafeCarrier(mc.thePlayer, src.getStack())) {
            throw unresolved(HotItemSafetyHelper.carrierWarning(src.getStack()));
        }
        if (kind == Kind.RESIDUE && !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, src.getStack())) {
            throw unresolved("收取原有物品需要防热或防寒装备");
        }
        solid = new MachineTransfer.Solid(mc.thePlayer.inventory, kind, src, src.getStack(), key, requested, 0);
        return true;
    }

    private void beginTake(Minecraft mc, Container open, Slot src, Kind kind, ItemKey key) {
        if (!trackTake(mc, src, kind, key, src.getStack().stackSize)) return;
        if (kind == Kind.OUTPUT || kind == Kind.OVEN_FILLED) {
            solid.output = OutputPickup.shiftPrivate(clicker, open, src);
        } else if (kind == Kind.RESIDUE) {
            solid.output = OutputPickup.shiftPrivateInput(clicker, open, src);
        } else {
            clicker.enqueueShiftClick(open, src.slotNumber);
        }
        // 快机可能下一刻就补上一批，读取来源和派发必须在同一刻。
        solid.dispatch(mc, open, clicker);
    }

    private void reopenMachine() {
        // 旧窗口的点击和流体控件不能在新窗口上重放。保留点击前的数量，等新窗口同步后核账。
        clicker.clear();
        outputShiftAttempts = 0;
        lastOutputShiftSlotNumber = -1;
        windowChangeTicks = 0;
        fluidTank = null;
        resumePhase = phase;
        walkAction = machineOpen();
        phase = Phase.WALK_AND_OPEN;
        GtnhRtsMod.LOG.info("[MachineProcess] Reopening {} to resume {} (consecutive={}, visit={}/{}, collected={}/{})",
                station.displayName, resumePhase, windowRecovery.consecutive, windowRecovery.attempts,
                WindowRecovery.MAX_PER_VISIT, run.collectedOutput, stage.expectedOutputCount);
    }

    public boolean reopenLostOutput(Minecraft mc) {
        var player = mc.thePlayer;
        if (station.type != StationType.GT_SINGLEBLOCK || player.openContainer == null
                || player.openContainer != player.inventoryContainer || player.openContainer.windowId != 0
                || player.inventory.getItemStack() != null || HeadlessContainerHelper.shouldYieldContainerActions(mc)
                || solid == null || !solid.pendingOutputShift() || fluid != null || clicker.hasQueuedOps()
                || !ClickReceipts.live().lostShift(mc.getNetHandler(), machineWindow, machineWindowId, solid.machineSlot)
                || !originalMachine(mc) || !windowRecovery.tryReopen()) return false;
        reopenMachine();
        return true;
    }

    private boolean sameMachine(Minecraft mc) {
        return HeadlessContainerHelper.getOpenServerContainer(mc) == machineWindow && originalMachine(mc);
    }

    private boolean originalMachine(Minecraft mc) {
        if (machineWindow == null || machineWindow.windowId != machineWindowId || mc.getNetHandler() != machineConnection
                || !run.directOperationPermitted() || machineTile == null || machineTile.isInvalid()) return false;
        var pos = station.getTelemetryPos();
        if (mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != machineTile
                || !IdleOutputCleanup.matchesWindow(mc, machineWindow, pos)) return false;
        if (station.type == StationType.GT_SINGLEBLOCK)
            return machineTile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt
                    && gt.getMetaTileID() == station.metaTileId;
        return station.type != StationType.ENDER_IO
                || ContainerSlotAdapter.enderIoWindow(machineWindow, station, machineTile) != null;
    }

    @Override
    public CursorReturn recoverCursor(Minecraft mc) {
        if (phase == Phase.AUTO_OUTPUT_CHEST_COLLECT) return adjacentOutput.recoverCursor(mc, run, this::recordCollection);
        if (refillSwitch != null || !sameMachine(mc)) return null;
        if (solid != null) {
            var move = solid;
            return move.recoverCursor(mc, machineWindow, clicker, () -> sameMachine(mc) && solid == move
                            && move.matches(ContainerSlotAdapter.inspect(machineWindow, station, machineTile),
                            machineWindow.getSlot(move.machineSlot)),
                    amount -> {
                        if (amount > 0) settleSolid(mc, amount);
                        else solid = null; // All unspent input was returned. The original demand remains.
                    });
        }
        var move = fluid;
        if (move == null || fluidTank == null || move.reopen(machineWindow) != fluidTank) return null;
        ItemStack held = mc.thePlayer.inventory.getItemStack();
        int amount = 0;
        if (move.sent == 0) {
            if (MachineTransfer.count(held, move.source) <= 0 || !move.before.equals(move.read(mc))) return null;
        } else {
            var content = ItemKeyAdapter.getContainedFluid(held);
            if (MachineTransfer.count(held, move.source) <= 0
                    && !move.converted(held, content == null ? 0 : content.amount)) return null;
            amount = move.received(mc, fluidTank, !move.returningCursor);
            if (amount <= 0 || amount != move.witnessed) return null;
        }
        int confirmed = amount;
        clicker.clear();
        return CursorReturn.backpack(mc, machineWindow, () -> sameMachine(mc) && fluid == move
                && move.reopen(machineWindow) == fluidTank, () -> {
            if (confirmed > 0) {
                if (move.received(mc, fluidTank, false) != confirmed) throw unresolved("容器归位后液量变化");
                settleFluid(mc, confirmed);
            } else {
                if (!move.before.equals(move.read(mc))) throw unresolved("原容器归位后数量不符");
                fluid = null;
                fluidTank = null;
            }
        });
    }

    /** A rejected, resynced shift can race a hopper. Drop the prediction, never the order. */
    @Override public boolean reconcileRejected(Minecraft mc) { return reselectEmptyOutput(mc); }

    public boolean reselectEmptyOutput(Minecraft mc) {
        if (mc.thePlayer.inventory.getItemStack() != null) return false;
        if (phase == Phase.AUTO_OUTPUT_CHEST_COLLECT) {
            return adjacentOutput.reconcileRejected(mc);
        }
        if (phase != Phase.WAIT_AND_COLLECT || solid == null || solid.kind != Kind.OUTPUT
                || !sameMachine(mc) || !OutputPickup.emptyShift(mc, machineWindow, machineWindowId, solid.machineSlot,
                        solid.gain(mc.thePlayer.inventory))) return false;
        clicker.clear();
        solid = null;
        collectSettleTicks = 0;
        return true;
    }

    private boolean advanceSolid(Minecraft mc, Container open) {
        solid.accepted();
        Slot current = solid.currentSlot(open);
        if (current == null) {
            if (solid.kind != Kind.INPUT || solid.attempted && !solid.witnessedTransfer(solid.witnessed()))
                throw unresolved("机器收发槽位已变化");
            clicker.cancelInputForRetry();
        }
        if (solid.kind == Kind.INPUT && clicker.inputDrift()) {
            if (!sameMachine(mc)) throw unresolved("投料归位时机器已变化");
            if (ClickReceipts.live().unsettled() || !clicker.returnInput(mc, open, solid.inputSource)) return true;
            // Only an accepted prefix belongs to this order. A pipe's deposits never count.
            int moved = solid.witnessed();
            if (current != null && moved > 0 && -solid.gain(mc.thePlayer.inventory) > moved) {
                int actual = solid.received(mc.thePlayer.inventory, open.getSlot(solid.machineSlot));
                if (actual > moved) {
                    clicker.clear();
                    settleSolid(mc, actual);
                    return true;
                }
            }
            if (moved == 0 && solid.attempted && (current == null || !solid.confirmedNoOp(mc, current))
                    || moved != 0 && (!solid.witnessedTransfer(moved) || -solid.gain(mc.thePlayer.inventory) != moved)) {
                if (++solid.wait <= 3) return true;
                throw unresolved("投料归位后背包与已确认数量不符");
            }
            clicker.clear();
            if (moved > 0) settleSolid(mc, moved);
            else {
                rejectedInput = current;
                solid = null;
                reselectSlot();
            }
            // Re-enter the normal slot selection on the next tick with fresh window contents.
            return true;
        }
        // A fast machine can start and stop in the confirmation delay, before the first
        // WAIT_AND_COLLECT tick. Keep that observation attached to the accepted deposit.
        if (solid.kind == Kind.INPUT && !solid.startedDuringDeposit && solid.witnessedTransfer(solid.requested)
                && MachineInputCheck.eligible(run, solid) && isStationWorking(machineTile)) {
            solid.startedDuringDeposit = true;
            run.sawActive = true;
            run.everSawActivity = true;
        }
        if (localRefresh != null && pollMachineRefresh(mc, open)) return true;
        if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
            // Recheck between picking the tool up and placing it. A pipe or another player may have refilled the tank.
            if (solid.kind == Kind.STORE_INPUT && !solid.attempted
                    && (!sameMachine(mc) || working(mc, ContainerSlotAdapter.inspect(open, station, machineTile), machineTile)
                    || !ClickPrediction.same(solid.sample, open.getSlot(solid.machineSlot).getStack()))) {
                clicker.clear();
                solid = null;
                return true;
            }
            if (solid.kind == Kind.RETURN_INPUT && clicker.hasQueuedOps()
                    && !returnSlot(mc, ContainerSlotAdapter.inspect(open, station, machineTile),
                            open.getSlot(solid.machineSlot), inputLoans.latest().sample().stackSize - solid.witnessed()))
                throw unresolved("原机状态已变化，停止归还暂挪物品");
            if (solid.kind == Kind.REINSTALL && !solid.attempted && !canReinstall(mc, open,
                    ContainerSlotAdapter.inspect(open, station, machineTile), open.getSlot(solid.machineSlot)))
                throw unresolved("原机状态已变化，停止装回工具");
            if (solid.kind == Kind.RESTORE_MOLD && !solid.attempted) {
                var mounted = run.mountedMold;
                Slot target = open.getSlot(solid.machineSlot);
                if (mounted == null || !mounted.held() || !mounted.originalSlot(machineTile, target)
                        || !sameMachine(mc) || isStationWorking(machineTile) || !emptyMoldTank(open)
                        || target.getHasStack() || !target.isItemValid(mounted.sample)) {
                    throw unresolved("原机状态已变化，停止归还模具，请核对背包和原机");
                }
            }
            solid.dispatch(mc, open, clicker);
            return true;
        }
        if (!solid.attempted && solid.kind == Kind.INPUT) {
            solid = null;
            reselectSlot();
            return true;
        }
        if (!solid.attempted) throw unresolved("未能确认机器点击已发送");
        Slot slot = open.getSlot(solid.machineSlot);
        // 已核对两端的普通投料无需继续等固定帧数。模具更换还依赖液槽同步。
        int delay = switch (solid.kind) {
            case INPUT, FUEL -> solid.witnessedTransfer(solid.requested) ? 0 : 3;
            case TOOL_OUT -> 5;
            default -> 0;
        };
        if (solid.wait++ < delay) return true;
        int amount = solid.received(mc.thePlayer.inventory, slot);
        if (amount == 0 && solid.productBefore >= 0 && solid.wait >= 3)
            amount = processedInput(mc, open, slot, ContainerSlotAdapter.inspect(open, station, machineTile));
        if (amount > 0 || solid.consumedResidue(mc.thePlayer.inventory, slot)) {
            settleSolid(mc, amount);
            return false;
        }
        if (solid.wait >= 8 && solid.inputUnmoved(mc, slot)) {
            rejectedInput = slot;
            solid = null;
            reselectSlot();
            return true;
        }
        // A smaller real pickup can be reflected before the predicted move settles.
        // Require both ends of the same accepted click, never retry a missing acknowledgement.
        if (solid.wait >= 8 && MachineInputCheck.eligible(run, solid)
                && run.inputCheck.allowCorrection(solid.key, run.collectedOutput) && sameMachine(mc)) {
            var slots = ContainerSlotAdapter.inspect(open, station, machineTile);
            int actual = solid.matches(slots, slot) ? MachineInputCheck.verifiedInput(
                    run, solid, run.collectedOutput, mc.thePlayer.inventory, slot, slots) : -1;
            if (actual == solid.requested) {
                settleSolid(mc, actual);
                return false;
            }
            if (actual > 0 && !isStationWorking(machineTile)
                    && MachineInputCheck.canReplace(solid, slots, mc.thePlayer.inventory, solid.requested - actual)) {
                run.inputCheck.corrected(solid, run.collectedOutput, run.remainingItemsToLoad.get(solid.key) - solid.requested);
                settleSolid(mc, actual);
                return false;
            }
            if (solid.wait == 8 && !isStationWorking(machineTile)) {
                // The bag can have received its correction while the machine still displays
                // the predicted count. Ask once before declaring this transfer unresolved.
                localRefresh = IntegratedMachineSync.request(mc, open);
                if (localRefresh != null) return true;
            }
        }
        if (solid.kind == Kind.OUTPUT && station.type == StationType.VANILLA_FURNACE
                && solid.needsOutputSnapshot(mc.thePlayer.inventory, slot)
                && sameMachine(mc) && !ClickReceipts.live().unsettled() && windowRecovery.tryReopen()) {
            // 保留本次取货前的背包基线。丢弃旧窗口点击，只请求一次新的 S30。
            com.gtnhrts.FailureLog.event(outputMismatch(mc, "重新读取熔炉与背包") + " @" + station.pos);
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            if (HeadlessContainerHelper.getOpenServerContainer(mc) == null) {
                solid.awaitingOutputSnapshot = true;
                clicker.clear();
                resumePhase = phase;
                walkAction = machineOpen();
                phase = Phase.WALK_AND_OPEN;
                return true;
            }
        }
        // 只有原版整笔接受、派发当刻与同步后两端均未移动的 Shift 才允许走原精确回退。
        if (solid.kind == Kind.OUTPUT && solid.wait > FLUID_SYNC_TICKS && outputShiftAttempts <= 2
                && solid.confirmedNoOp(mc, slot)) {
            solid = null;
            return false;
        }
        if (solid.wait <= RECEIPT_TIMEOUT) return true;
        if (solid.kind == Kind.OUTPUT) throw unresolved(outputMismatch(mc, "收货核对超时，已停止点击"));
        throw unresolved("机器槽和背包未确认同一笔移动，已停止点击");
    }

    private String outputMismatch(Minecraft mc, String reason) {
        int gain = solid.gain(mc.thePlayer.inventory);
        return reason + "：" + solid.sample.getDisplayName() + "，背包预期增加 " + solid.requested
                + "，实际增加 " + gain + "（原有 " + solid.playerBefore + "，当前 " + (solid.playerBefore + gain) + "）";
    }

    private void settleSolid(Minecraft mc, int amount) {
        var move = solid;
        if (move.kind.loading) loadedAnythingThisVisit = true;
        windowRecovery.onProgress();
        switch (move.kind) {
            case INPUT -> {
                inputRetries = 0;
                rejectedInput = null;
                int remaining = TransferBalance.remaining(run.remainingItemsToLoad.get(move.key), amount);
                run.remainingItemsToLoad.put(move.key, remaining <= move.reserved ? 0 : remaining);
                if (amount > 0) run.creditedInputs = true;
                run.inputCheck.remember(run, move, amount, machineConnection, machineTile);
            }
            case TOOL_IN -> {
                run.catalystsToLoad.remove(move.key);
                if (!run.catalystsLoaded.contains(move.key)) run.catalystsLoaded.add(move.key);
            }
            case TOOL_OUT -> {
                if (run.mountedMold != null) {
                    if (amount != 1 || move.machineBefore != 1 || run.mountedMold.tile != machineTile
                            || move.machineSlot != run.mountedMold.slotNumber || move.index != run.mountedMold.index)
                        throw unresolved("原模具取回回执不符，请核对背包和原机");
                    run.mountedMold.carriedBefore = move.playerBefore;
                }
                if (amount == move.machineBefore && run.catalystsLoaded.remove(move.key)
                        && run.isDirectSolidifier() && !failureReason.isEmpty() && run.hasRemainingInputsToLoad()
                        && !run.catalystsToLoad.contains(move.key)) run.catalystsToLoad.add(move.key);
                catalystPickupAttempts = 0;
            }
            case STORE_INPUT -> {
                if (inputLoans == null || move.key == null || amount > move.machineBefore)
                    throw unresolved("暂挪物品回执不符");
                inputLoans.take(run, machineTile, move, amount);
                MachineCustody.remember(mc, inputLoans, inputLoans.latest());
                run.displacedSlots.merge(move.index, 1, Integer::sum);
                run.confirmPreviousOutput(mc);
            }
            case RETURN_INPUT -> {
                var loan = inputLoans.latest();
                if (loan.tile() != machineTile || loan.number() != move.machineSlot || loan.index() != move.index
                        || !ClickPrediction.sameKind(loan.sample(), move.sample) || amount > loan.sample().stackSize)
                    throw unresolved("归还暂挪物品回执不符");
                loan.sample().stackSize -= amount;
                inputRestored = loan.sample().stackSize == 0;
                MachineCustody.returned(loan, inputRestored);
            }
            case UNMOUNT -> {
                if (amount != 1 || move.machineBefore != 1 || toolLoans == null || toolLoans.has(run))
                    throw unresolved("换下原工具时数量不符");
                toolLoans.remember(run, machineTile, move);
            }
            case REINSTALL -> {
                if (amount != 1 || !toolLoans.latest().matches(move, machineTile))
                    throw unresolved("原工具装回回执不符");
                reinstalled = true;
            }
            case RESTORE_MOLD -> {
                var origin = run.mountedMold;
                if (origin == null || !origin.held() || origin.tile != machineTile || move.machineSlot != origin.slotNumber
                        || move.index != origin.index || move.machineBefore != 0 || amount != 1
                        || move.playerBefore != origin.carriedBefore + 1 || !MachineInputCheck.sameStack(origin.sample, move.sample))
                    throw unresolved("原模具归还回执不符，请核对背包和原机");
                run.mountedMold = null;
            }
            case OUTPUT, OVEN_FILLED -> {
                outputShiftAttempts = 0;
                lastOutputShiftSlotNumber = -1;
                if (move.kind == Kind.OVEN_FILLED) {
                    FluidStack held = ItemKeyAdapter.getContainedFluid(move.sample);
                    if (held != null && held.getFluid() != null && held.amount > 0) {
                        run.drainSupply.resetAttempts();
                        rememberDrained(held.getFluid().getName(),
                                (int) Math.min(Integer.MAX_VALUE, (long) amount * held.amount));
                    }
                }
                // 所有收货路径在这里核销同一笔实收。满单元只折算本次到账件数，不从背包总量推算产量。
                if (move.kind == Kind.OVEN_FILLED || !stage.recipe.primaryFluidInTank()) {
                    recordCollection(stage.recipe.primaryFluidInCells()
                            ? receivedCellUnits(run, move.sample, amount)
                            : computeTargetUnitsContainedInInputStack(move.sample, stage.recipe.primaryOutput, amount));
                }
                if (move.kind == Kind.OUTPUT && !stage.recipe.extraOutputs.isEmpty()
                        && !ItemKeyAdapter.stackMatches(move.sample, stage.recipe.primaryOutput)) {
                    var item = ItemKeyAdapter.fromStack(move.sample);
                    if (item != null && !item.matches(stage.recipe.primaryOutput))
                        run.creditCleanup(item, amount);
                }
            }
            default -> { }
        }
        solid = null;
        var item = ItemKeyAdapter.fromStack(move.sample);
        var action = switch (move.kind) {
            case RETURN_INPUT, RESTORE_MOLD, REINSTALL -> ItemMovements.Action.RESTORE;
            case UNMOUNT, STORE_INPUT -> ItemMovements.Action.BORROW;
            case TOOL_IN -> ItemMovements.Action.USE;
            default -> move.kind.loading ? ItemMovements.Action.LOAD : ItemMovements.Action.RECEIVE;
        };
        ItemMovements.machine(action, item, amount, move.kind.loading, station.pos, move.index,
                move.inputSource == null ? -1 : move.inputSource.getSlotIndex());
        ProductionRecorder.observe(r -> r.machineTransfer(run, move.kind.name(), item, amount));
        com.gtnhrts.FailureLog.event("机器已核对 @" + station.pos + " " + move + " count=" + amount);
    }

    /**
     * 当本次批次全部点击均已收到服务端 {@code S32(accepted=true)} 确认、仅因随后窗口被意外关闭导致
     * {@link ClickReceipts#poll} 报窗口变化时，可直接核销已实收的产物。其余转移仍需重开原机对账。
     */
    public boolean tryAcceptBeforeWindowLoss(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return false;
        if (mc.thePlayer.inventory.getItemStack() != null) return false;
        if (phase == Phase.AUTO_OUTPUT_CHEST_COLLECT)
            return adjacentOutput.settleClosedPickup(mc, run, this::recordCollection);
        if (fluid != null && solid == null && refillSwitch == null && ClickReceipts.live().owns(machineWindow)
                && !oldOutputs.hasPendingTransfer()) {
            int actual = fluid.afterClose(mc);
            if (fluid.sent > 0 && actual == 0) return false;
            clicker.clear();
            if (actual > 0) settleFluid(mc, actual);
            else discardUnsentFluid();
            return true;
        }
        if (solid != null && !solid.attempted && solid.kind == Kind.INPUT && fluid == null
                && ClickReceipts.live().owns(machineWindow) && solid.gain(mc.thePlayer.inventory) == 0
                && localRefresh == null && refreshedCursor == null && !oldOutputs.hasPendingTransfer()) {
            clicker.clear();
            solid = null;
            reselectSlot();
            return true;
        }
        if (solid == null || !solid.attempted || clicker.hasQueuedOps() && !solid.partialInput()
                && !solid.onlyTopUpReturnPending()) return false;
        if (localRefresh != null || refreshedCursor != null || oldOutputs.hasPendingTransfer()) return false;
        solid.accepted();
        clicker.clear(); // Only the acknowledged prefix belongs to this window.
        if (solid.kind == Kind.INPUT && solid.witnessedTransfer(-solid.gain(mc.thePlayer.inventory))) {
            settleSolid(mc, -solid.gain(mc.thePlayer.inventory));
        } else if (solid.kind == Kind.OUTPUT && solid.output != null) {
            int gained = solid.gain(mc.thePlayer.inventory);
            if (solid.witnessedTransfer(gained)) settleSolid(mc, gained);
        }
        return true;
    }

    // 只读重开后的原槽，不继续旧窗口中的拆分、整组或右键序列。
    // 同窗和重开都能以本次新增产物解释消失的原料。不要求机器此刻仍在运行。
    private int processedInput(Minecraft mc, Container open, Slot slot, ContainerSlotAdapter slots) {
        if (stage.batches <= 0 || !ChestWindowSync.received(open) || ClickReceipts.live().unsettled()
                || !sameMachine(mc) || !solid.matches(slots, slot)) return 0;
        int required = stage.consumedInputs.getOrDefault(solid.key, 0);
        if (required <= 0 || required % stage.batches != 0) return 0;
        int amount = solid.processedOnReopen(mc.thePlayer.inventory, slot, currentProductCount(slots),
                required / stage.batches, stage.recipe.primaryOutputCount);
        if (amount > 0) {
            run.everSawActivity = true;
            ProductionRecorder.transferStep("INPUT_PROCESSED", station.pos, solid.key,
                    "requested=" + solid.requested + " loaded=" + amount + " oldOutput=" + solid.productBefore
                            + " output=" + currentProductCount(slots));
        }
        return amount;
    }

    private boolean reconcileReopened(Minecraft mc, Container open) {
        if (solid == null && fluid == null) return true;
        int previousRollbackTicks = rolledBackOutputTicks;
        rolledBackOutputTicks = 0;
        if (mc.thePlayer.inventory.getItemStack() != null) return false;
        if (solid != null) {
            if (!solid.attempted) {
                solid = null;
                return true;
            }
            // 新窗口尚未收到整窗库存时，背包里仍可能是旧窗口预测的产量。
            if (solid.kind == Kind.OUTPUT && !ChestWindowSync.received(open)) return false;
            BlockPos3 pos = station.getTelemetryPos();
            var slots = ContainerSlotAdapter.inspect(open, station, mc.theWorld.getTileEntity(pos.x, pos.y, pos.z));
            if (solid.machineSlot < 0 || solid.machineSlot >= open.inventorySlots.size()) return false;
            Slot slot = open.getSlot(solid.machineSlot);
            if (!solid.matches(slots, slot)) return false;
            int amount = solid.receivedOnReopen(mc.thePlayer.inventory, slot);
            if (amount == 0 && solid.productBefore >= 0) amount = processedInput(mc, open, slot, slots);
            if (amount == 0 && ChestWindowSync.received(open) && solid.inputUnmoved(mc, slot)) {
                if (reopenedSyncTicks != 1) return false;
                rejectedInput = slot;
                solid = null;
                reselectSlot();
                return true;
            }
            if (amount == 0 && solid.rolledBackOutput(mc.thePlayer.inventory, slot)
                    && slots.playerSlots.size() == 36 && slot.canTakeStack(mc.thePlayer) && sameMachine(mc)
                    && !ClickReceipts.live().unsettled() && clicker.isIdle() && fluid == null) {
                // 给迟到的背包更新留足原有核对期。原槽可继续产出，只撤销旧挂单，重新按实时库存选槽。
                rolledBackOutputTicks = previousRollbackTicks + 1;
                if (reopenedSyncTicks != 1 || rolledBackOutputTicks < 4) return false;
                com.gtnhrts.FailureLog.event("重开确认收货未成交 @" + station.pos + " " + solid);
                solid = null;
                return true;
            }
            if (amount == 0 && !solid.consumedResidue(mc.thePlayer.inventory, slot)) return false;
            settleSolid(mc, amount);
        }
        if (fluid != null) {
            if (fluid.sent == 0) {
                fluid = null;
                checkingPreviousDrain = false;
                return true;
            }
            var tank = fluid.reopen(open);
            int amount = fluid.received(mc, tank, false);
            if (amount == 0 && station.type == StationType.GT_SINGLEBLOCK && ChestWindowSync.received(open)
                    && !ClickReceipts.live().unsettled()) {
                amount = fluid.reopenedPour(mc, tank);
                if (amount > 0) com.gtnhrts.FailureLog.event("重开按换罐确认投料 " + fluid.name + " " + amount + "L");
                else if (phase == Phase.INSERT_INPUTS && fluid.input != null && canRecheckPour(mc, tank)
                        && reopenedSyncTicks <= RECEIPT_TIMEOUT - FLUID_SYNC_TICKS) {
                    // 整窗库存和液位均已重读。原缸没少、原槽没涨，才允许按缺口重新选罐。
                    reselectIgnoredPour();
                    return true;
                }
            }
            if (amount == 0) return false;
            settleFluid(mc, amount);
        }
        return true;
    }

    private boolean returnUnsentCell(String reason) {
        fluid.stopAfterCursorReturn = reason;
        fluid.returningCursor = true;
        return true;
    }

    private void describeFluidChange(Minecraft mc) {
        fluidSupplyDetail = com.gtnhrts.FailureLog.describe(() -> fluid.diagnostic(mc)
                + " tank=" + fluid.tankIndex + " before=" + fluid.tankBefore + " now="
                + (fluidTank == null ? "?" : FluidGuiHelper.getFluidAmountInTank(fluidTank, fluid.name))
                + " witnessed=" + fluid.witnessed + " window=" + machineWindowId);
        com.gtnhrts.FailureLog.event("流体容器核对 @" + station.pos + " " + fluidSupplyDetail);
    }

    private boolean canRecheckPour(Minecraft mc, FluidSlotSyncHandler tank) {
        if (fluid.watchMold || !fluid.unchangedClick(mc, tank)) return false;
        if (fluid.input == null) return true;
        if (tank.getFluidTank().getFluidAmount() != fluid.tankBefore) return false;
        var control = run.castingSwitch;
        return control == null || fluid.finishCell && control.ordinary && !control.stopped
                && control.tile == machineTile && control.name.equals(fluid.name) && run.borrowedMb == 0;
    }

    private void reselectIgnoredPour() {
        if (fluid.finishCell) run.castingSwitch = null;
        com.gtnhrts.FailureLog.event("原容器及液槽均未变化，按剩余需求重选 " + fluid.name + " @" + station.pos);
        discardUnsentFluid();
    }

    private static Predicate<Slot> safeReplacement(Minecraft mc, FluidSlotSyncHandler tank, String name) {
        return slot -> slot.canTakeStack(mc.thePlayer) && FluidGuiHelper.canPourFrom(tank, slot.getStack(), name)
                && HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, slot.getStack());
    }

    /** 仅重选尚未投液的普通输入。重新走选罐流程，保留实体预留、余液和开关控量规则。 */
    private boolean canReselectCell(Minecraft mc, Container open) {
        if (phase != Phase.INSERT_INPUTS || fluid.input == null || fluid.restoring || fluid.sent != 0
                || ClickReceipts.live().unsettled()) return false;
        int need = run.remainingFluidsToLoad.getOrDefault(fluid.input, 0);
        if (need <= 0) return false;
        var slots = ContainerSlotAdapter.inspect(open, station, machineTile);
        boolean single = station.type == StationType.GT_SINGLEBLOCK;
        return FluidGuiHelper.selectPlayerSlotWithFluid(slots, fluid.name, need, buildLiveReservedSolidItems(), run,
                fluidTank, single, single && powerSwitch(open) != null, safeReplacement(mc, fluidTank, fluid.name)) != null;
    }

    private void discardUnsentFluid() {
        reselectInput = fluid.input;
        checkingPreviousDrain = false;
        fluid = null;
        fluidTank = null;
        if (++fluidRetries > 3) {
            failureReason = RtsI18n.zhEn("当前液槽或容器不可用", "Tank or container unavailable");
            phase = Phase.CLOSING;
        }
    }

    private boolean advanceFluid(Minecraft mc, Container open) {
        if (fluid.sent == 0 && !fluid.returningCursor && !ClickReceipts.live().unsettled()
                && (fluidTank == null || fluid.slotIn(open) != fluidTank
                || clicker.hasQueuedOps() && (!fluid.origin.canTakeStack(mc.thePlayer)
                || !ClickPrediction.same(fluid.source, fluid.origin.getStack())
                || mc.thePlayer.inventory.getItemStack() != null))) {
            clicker.clear();
            if (mc.thePlayer.inventory.getItemStack() == null) discardUnsentFluid();
            else fluid.returningCursor = true;
            return true;
        }
        boolean changed = !fluid.sameCapacity(fluidTank);
        if (fluid.sent != 0 && (fluidTank == null || fluid.slotIn(open) != fluidTank || changed)) {
            describeFluidChange(mc);
            throw unresolved("机器流体槽已变化");
        }
        if (!clicker.isIdle()) {
            clicker.tick(mc);
            return true;
        }
        if (fluid.cooldown > 0) {
            fluid.cooldown--;
            return true;
        }
        ItemStack cursor = mc.thePlayer.inventory.getItemStack();
        if (fluid.returningCursor) {
            if (!fluid.returnCursor(mc, open, clicker)) {
                clicker.tick(mc);
                return true;
            }
            if (fluid.sent == 0) {
                // 已明确未发出液槽点击。必须先把原容器放回背包。
                if (fluidTank == null || !fluid.before.equals(fluid.read(mc))) {
                    discardUnsentFluid();
                    return true;
                }
                if (fluid.restoring) {
                    failureReason = RtsI18n.zhEn("回倒前机器或液槽已变化", "Machine or tank changed before return");
                    phase = Phase.CLOSING;
                } else if (fluid.input != null) {
                    fluidTankFullThisPass = FluidGuiHelper.tankFull(fluidTank);
                    run.lastFluidLoadStoppedByTankFull = fluidTankFullThisPass;
                    if (fluid.stopAfterCursorReturn != null) {
                        failureReason = fluid.stopAfterCursorReturn + " @" + station.pos;
                        phase = rejectedPour(machineTile, fluid.name);
                    } else if (!fluidTankFullThisPass) {
                        discardUnsentFluid();
                        return true;
                    }
                } else {
                    drainZeroAttempts++;
                    checkingPreviousDrain = false;
                }
                fluid = null;
                fluidTank = null;
                return true;
            }
            int confirmed = fluid.received(mc, fluidTank, false);
            if (confirmed <= 0 || confirmed != fluid.witnessed) {
                if (fluid.wait++ < RECEIPT_TIMEOUT) return true;
                describeFluidChange(mc);
                throw unresolved("容器归位后未确认流体到账 " + fluid.name);
            }
            settleFluid(mc, confirmed);
            return false;
        }

        if (fluid.sent > 0) {
            int mb = fluid.received(mc, fluidTank, true);
            // 每次右键必须独立改变光标上的原容器数量；前一笔的回执不能放行后一笔。
            if (mb <= 0) {
                if (fluid.wait++ < RECEIPT_TIMEOUT) return true;
                // 有延迟时先把手上余下的原容器放回。此后只看实物变化，不再追加液槽点击。
                boolean untouchedPour = phase == Phase.INSERT_INPUTS && fluid.input != null
                        && ClickPrediction.same(cursor, fluid.source) && canRecheckPour(mc, fluidTank);
                if (!ClickReceipts.live().unsettled() && MachineTransfer.count(cursor, fluid.source) > 0
                        && fluid.refill == null && !fluid.restoring && !fluid.displaced && fluid.returnUsage == null
                        && (untouchedPour || !fluid.watchMold && !fluid.finishCell && !fluid.returnExcess)) {
                    fluid.finishingClicks = true;
                    fluid.wait = 0;
                    fluid.returningCursor = true;
                    com.gtnhrts.FailureLog.event("液槽连续点击结束，归位后按实物核对 " + fluid);
                    return true;
                }
                describeFluidChange(mc);
                throw unresolved("流体点击未确认，请核对液槽和容器 " + fluid.name);
            }
            fluid.wait = 0;
            if (fluid.batch || fluid.sent >= fluid.limit
                    || MachineTransfer.count(cursor, fluid.source) != fluid.source.stackSize - fluid.sent) {
                if (phase == Phase.WAIT_AND_COLLECT && fluid.input == null && stage.recipe.primaryFluidInTank()
                        && stage.recipe.primaryOutput.getFluidName().equalsIgnoreCase(fluid.name)) {
                    run.outputDrainReceipt = new OutputDrainReceipt(run.collectedOutput, mb, fluidHarvestLimit(),
                            (int) Math.min(Integer.MAX_VALUE, fluid.before.fluidMb()));
                }
                fluid.returningCursor = true;
                return true;
            }
        } else if (MachineTransfer.count(cursor, fluid.source) != fluid.source.stackSize
                || !fluid.before.equals(fluid.read(mc))) {
            // 拿取已确认后，槽位和光标同步仍可能错开一两刻。未点液槽，不记投料也不重放原点击。
            if (++fluid.wait <= 2) return true;
            if (cursor == null && canReselectCell(mc, open)) {
                describeFluidChange(mc);
                discardUnsentFluid();
                return phase == Phase.CLOSING;
            }
            if (cursor == null) discardUnsentFluid();
            else fluid.returningCursor = true;
            return true;
        }

        CastingSwitch control = null;
        if (changed) return returnUnsentCell(null);
        if (fluid.sent == 0 && (fluid.finishCell || fluid.watchMold || fluid.returnExcess)
                && !fluid.readyToPour(fluidTank, run.getPouredInputFluidMb(fluid.name) > 0))
            return returnUnsentCell(null);
        if (fluid.finishCell && fluid.sent == 0) {
            var power = powerSwitch(open);
            int remaining = run.remainingFluidsToLoad.getOrDefault(fluid.input, 0);
            if (power != null && !power.getBoolValue()) return returnUnsentCell("机器开关已关闭，停止投液");
            if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, cursor))
                return returnUnsentCell(HotItemSafetyHelper.carrierWarning(cursor));
            int transfer = Math.min(fluid.sourceMb, fluid.tankCapacity - fluid.tankBefore);
            if (remaining <= 0 || transfer <= remaining || fluid.sourceMb > 1000
                    && (power == null || !fluid.canReturnCell || !fluidTank.canDrainSlot()))
                return returnUnsentCell(null);
            if (power != null && fluid.canReturnCell && fluidTank.canDrainSlot()) {
                control = new CastingSwitch(machineTile, fluid.name, transfer - remaining);
                control.ordinary = true;
            }
        }
        if (fluid.watchMold && fluid.sent == 0) {
            var power = powerSwitch(open);
            if (!controlReady(power)) return returnUnsentCell("固化器开关状态已变化，停止投液");
            if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, cursor))
                return returnUnsentCell("固化器防护已变化，停止投液");
            int cycle = WorldStation.estimateDurationTicksOn(station, stage.recipe, 1);
            if (power != null && (run.mountedMold != null || SolidifierCycle.preferSwitch(cycle, serverPing(mc)))) {
                int remaining = run.remainingFluidsToLoad.getOrDefault(fluid.input, 0);
                control = new CastingSwitch(machineTile, fluid.name,
                        Math.min(fluid.sourceMb, fluid.tankCapacity - fluid.tankBefore) - remaining);
            }
            var slots = ContainerSlotAdapter.inspect(open, station, machineTile);
            if (!roomForCasting(slots, true, run.mountedMold != null && control != null)
                    || !removableMold(mc, slots)
                    || isStationWorking(machineTile) || !fluidTank.canDrainSlot()
                    || fluid.tankBefore != run.getInitialStandingInputFluidMb(fluid.name))
                return returnUnsentCell(null);
        }
        // 拿起空容器后设备可能已开始下一批。还没点击过液槽，可以原样放回容器结束清理。
        if (fluid.sent == 0 && (fluid.displaced || fluid.restoring)
                && (!sameMachine(mc) || isStationWorking(machineTile)
                || FluidGuiHelper.getFluidAmountInTank(fluidTank, fluid.name) != fluid.tankBefore
                || fluid.restoring && !returnTank(fluidTank)
                || fluid.displaced && (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, fluid.result)
                    || !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, ItemKey.fluid(fluid.name))))) {
            fluid.returningCursor = true;
            return true;
        }
        if (fluid.sent == 0 && fluid.reclaimingRemainder && (isStationWorking(machineTile)
                || !MachineTransfer.leftByUs(machineTile, open, fluidTank))) {
            fluid.returningCursor = true;
            return true;
        }
        boolean valid = fluid.sameFluid(fluidTank) && (fluid.input != null
                ? FluidGuiHelper.canPourFrom(fluidTank, cursor, fluid.name)
                : FluidGuiHelper.canDrainInto(fluidTank, cursor));
        if (!valid) {
            fluid.returningCursor = true;
            return true;
        }
        int previous = fluid.sent;
        // 发送本身抛异常时也可能已生效，cancel 必须能保存这笔操作。
        fluid.sent = fluid.batch ? fluid.limit : previous + 1;
        if (!FluidGuiHelper.clickFluidSlot(fluidTank, fluid.batch)) {
            fluid.sent = previous;
            fluid.returningCursor = true;
        } else if (control != null) {
            run.castingSwitch = control;
        }
        fluid.wait = 0;
        fluid.cooldown = fluid.batch || fluid.sent >= fluid.limit ? 2 : 1;
        return true;
    }

    // 控量开关可能晚于最后一次取液同步，先保留实收数量，最多计入实投能支持的整批。
    private int fluidHarvestLimit() {
        return run.castingSwitch != null && run.castingSwitch.ordinary
                ? (int) Math.min(Integer.MAX_VALUE, (long) run.collectedOutput + run.pickupLimit())
                : run.expectedHarvest();
    }

    private void rememberDrained(String name, int amount) {
        drainedAnyFluidThisVisit = true;
        drainedMb.merge(name, amount, (a, b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + b));
        run.waitingForCellsVisits = 0;
    }

    static boolean conflictsWithOutput(FluidStack actual, String expected) {
        return expected != null && actual != null && actual.amount > 0 && actual.getFluid() != null
                && !expected.equalsIgnoreCase(actual.getFluid().getName());
    }

    private void recordFluidTransfer(MachineTransfer.Fluid move, int amount, boolean previous) {
        boolean loading = move.restoring || move.input != null && !move.reclaimingRemainder;
        ItemMovements.machine(move.restoring ? ItemMovements.Action.RESTORE
                        : loading ? ItemMovements.Action.LOAD
                        : previous ? ItemMovements.Action.PREVIOUS : ItemMovements.Action.RECEIVE,
                ItemKey.fluid(move.name), amount, loading, station.pos, -1, -1);
        ProductionRecorder.observe(r -> r.machineTransfer(run, move.transferKind(), ItemKey.fluid(move.name), amount));
    }

    private void settleFluid(Minecraft mc, int amount) {
        var move = fluid;
        boolean previous = checkingPreviousDrain || move.displaced;
        if (run.outputDrainReceipt != null && run.outputDrainReceipt.drainedMb != amount) {
            throw unresolved("重开后排液量变化");
        }
        windowRecovery.onProgress();
        fluidRetries = 0;
        reselectInput = null;
        if (move.restoring || move.displaced) {
            if (MachineTransfer.carried(mc.thePlayer.inventory, move.result) != move.resultBefore + 1)
                throw unresolved("暂挪容器实物变化与回执不符");
            if (move.restoring) {
                if (amount != inputLoans.latest().liquid().amount || inputLoans.latest().tile() != machineTile)
                    throw unresolved("归还暂存液回执不符");
                inputLoans.returnedContainer(move.result);
                MachineCustody.returned(inputLoans.latest(), true);
                inputRestored = true;
            } else {
                inputLoans.drain(run, machineTile, move, amount, move.resultBefore);
                if (move.sourceMb == 0) MachineCustody.remember(mc, inputLoans, inputLoans.latest());
                run.displacedLevel.put(move.tankIndex, Math.max(0, move.tankBefore - amount));
                run.drainSupply.resetAttempts();
                drainZeroAttempts = 0;
                run.confirmPreviousOutput(mc);
            }
        } else if (move.input != null) {
            var empty = move.returnExcess && amount == move.sourceMb && ItemKeyAdapter.isEmptyFluidContainer(move.result)
                    ? ItemKeyAdapter.fromStack(move.result) : null;
            long remainingFluidMb = move.keepSharedRemainder
                    ? FluidGuiHelper.countUnreservedFluidMb(mc, move.name, buildLiveReservedSolidItems())
                    : -1L;
            move.confirmInput(run, station.pos, machineTile, amount, empty,
                    station.type == StationType.GT_SINGLEBLOCK, remainingFluidMb);
            if (carrierChanged != null && move.source.stackSize == 1)
                carrierChanged.accept(move.source, amount == move.sourceMb ? move.result : move.carrierAfterPour(amount));
            if (move.watchMold) run.meteredCast = true;
            if (move.watchMold && run.castingSwitch == null && run.mountedMold != null && run.catalystsLoaded.isEmpty()) {
                run.catalystsLoaded.add(stage.requiredTools.get(0));
            }
            loadedAnythingThisVisit = true;
        } else {
            drainZeroAttempts = 0;
            run.drainSupply.resetAttempts();
            drainedAnyFluidThisVisit = true;
            run.waitingForCellsVisits = 0;
            if (checkingPreviousDrain) {
                move.confirmDrain(machineTile, amount);
                run.confirmPreviousOutput(mc);
                checkingPreviousDrain = false;
            } else if (phase == Phase.RETRIEVE_AND_CLEANUP && move.fillable) {
                if (carrierChanged != null && move.source.stackSize == 1) carrierChanged.accept(move.source, move.result);
                if (run.borrowedMb > 0 && move.name.equalsIgnoreCase(run.borrowedFluid)) run.confirmReturn(amount, move.tankBefore);
                else move.confirmDrain(machineTile, amount);
            } else if (phase == Phase.WAIT_AND_COLLECT) {
                rememberDrained(move.name, amount);
                ItemKey target = stage.recipe.primaryOutput;
                if (stage.recipe.primaryFluidInTank() && target.getFluidName().equalsIgnoreCase(move.name)) {
                    OutputDrainReceipt receipt = run.outputDrainReceipt;
                    int outstanding = receipt == null ? fluidHarvestLimit() - run.collectedOutput
                            : receipt.expectedMb - receipt.received(run.collectedOutput);
                    recordCollection(Math.min(amount, Math.max(0, outstanding)));
                    run.outputDrainReceipt = null;
                } else if (isCokeOvenBucketRecipe() && ItemKeyAdapter.stackMatches(move.result, target)) {
                    recordCollection(amount / resolveTargetFilledContainerFluidMb());
                }
            }
        }
        fluid = null;
        fluidTank = null;
        recordFluidTransfer(move, amount, previous);
        com.gtnhrts.FailureLog.event("机器流体已核对 @" + station.pos + " " + move + " mb=" + amount);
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
            int usable = ProductionInventory.usable(st);
            if (usable <= 0) continue;
            FluidGuiHelper.DrainFit fit = FluidGuiHelper.drainFit(slots, s, targetFluid);
            if (fit.room() <= 0 || !ItemKeyAdapter.stackMatches(fit.filled(), desiredFilledKey)) continue;
            // 本工序留在背包内的桶正是灌装材料，只有其他工序预留的桶必须扣除。
            ItemKey emptyKey = ItemKeyAdapter.fromStack(st);
            int reserved = ProductionJob.FluidContainerReservationPolicy.countMatchingSolidReservation(
                    protectedIngredients, emptyKey);
            if (reserved <= 0 && usable >= fit.room()) return fit;
            int total = 0;
            for (Slot slot : slots.playerSlots) {
                if (slot.getHasStack() && ItemKeyAdapter.stackMatches(slot.getStack(), emptyKey)) {
                    total += ProductionInventory.usable(slot.getStack());
                }
            }
            int room = ProductionJob.FluidContainerReservationPolicy.computeMaxPourableFromSlot(
                    Math.min(usable, fit.room()), total, reserved);
            if (room > 0) return new FluidGuiHelper.DrainFit(s, fit.filled(), fit.unitMb(), room);
        }
        return null;
    }

    private FluidGuiHelper.DrainFit findSafeEmptyContainer(ContainerSlotAdapter slots, FluidStack targetFluid) {
        if (targetFluid == null || targetFluid.getFluid() == null || targetFluid.amount <= 0) return null;
        // 没有液槽读数时只用空容器，仍核对专用组件和实体预留。
        return FluidGuiHelper.findDrainContainer(slots, targetFluid, buildLiveReservedSolidItems());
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
                : run.outputBoxes.isEmpty()
                ? RtsI18n.zhEn("炉内已空，未找到下方漏斗出料口", "furnace empty, no hopper outlet found below")
                : RtsI18n.zhEn("炉内已空，出料处未收齐本单新增成品 ", "furnace empty, missing new output at ")
                        + run.outputBoxes.keySet();
        return station.displayName + " " + reason + " (" + run.collectedOutput + "/" + stage.expectedOutputCount + ")";
    }

    /** Bonus rolls can satisfy the target before the mill consumes the whole stack.
     * Return the unused feed, then drain the batch already under way before releasing the mill. */
    private Status settleSagMill(Minecraft mc, Container open, TileEntity tile, ContainerSlotAdapter slots) {
        var input = slots.machineInputSlots.get(0);
        if (input.getHasStack()) {
            ItemKey key = matchingInput(input.getStack());
            if (key == null || input.getStack().stackSize > stage.consumedInputs.getOrDefault(key, 0)
                    - run.remainingItemsToLoad.getOrDefault(key, 0)) {
                failureReason = RtsI18n.zhEn("SAG 磨粉机的余料与本单不符", "Unexpected feed in the SAG Mill");
                phase = Phase.CLOSING;
                return Status.RUNNING;
            }
            if (findPlayerDestinationSlot(slots, input.getStack()) == null) return closeForOffload();
            beginTake(mc, open, input, Kind.RESIDUE, null);
            collectSettleTicks = 4;
            return Status.RUNNING;
        }
        if (EnderIoMachine.active(tile)) {
            if (++totalWaitTicks > 600L + 3L * WorldStation.estimateDurationTicksOn(station, stage.recipe, 1)) {
                failureReason = enderIoStallReason();
                phase = Phase.CLOSING;
            }
            collectSettleTicks = 4;
            return Status.RUNNING;
        }
        if (collectSettleTicks > 0) {
            collectSettleTicks--;
            return Status.RUNNING;
        }
        run.sagSettled = true;
        return Status.DONE;
    }

    private String enderIoStallReason() {
        return station.displayName + " (" + run.collectedOutput + "/" + stage.expectedOutputCount + ") "
                + RtsI18n.zhEn("请核对 RF 供电、红石控制、原料与工具", "Check RF power, redstone mode, inputs and tools");
    }

    private boolean isStationWorking(TileEntity te) {
        if (station.type == StationType.ENDER_IO) return EnderIoMachine.active(te);
        if (station.type == StationType.RAILCRAFT_COKE_OVEN && te != null) {
            return isRailcraftCokeOvenCooking(te);
        }
        return GtMachineInspector.isMachineActive(te);
    }

    private static FluidStack railcraftCreosote(TileEntity te) {
        if (!(te instanceof net.minecraftforge.fluids.IFluidHandler source)) return null;
        try {
            var infos = source.getTankInfo(net.minecraftforge.common.util.ForgeDirection.UNKNOWN);
            if (infos == null) return null;
            for (var info : infos) {
                if (info != null && info.fluid != null && info.fluid.getFluid() != null
                        && "creosote".equalsIgnoreCase(info.fluid.getFluid().getName())) return info.fluid.copy();
            }
        } catch (RuntimeException | LinkageError ignored) {}
        return null;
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

    private record InputSlots(Slot source, Slot target) {}

    /** 同一计划物品的第一叠可能有不同标签，不能与机器内的原料合并。继续找可用的背包格。 */
    private InputSlots inputSlots(ContainerSlotAdapter slots, ItemKey key, Slot first, boolean active, int need) {
        int reserve = countOtherUnloadedItemTypes(slots, key);
        boolean present = isSameRecipeSpecAlreadyPresent(slots.machineInputSlots, key);
        Slot target = findFreeMachineInputSlot(slots, key, first == null ? null : first.getStack(),
                reserve, active, need, present, rejectedInput);
        if (target != null) return new InputSlots(first, target);
        if (first == null) return null;
        for (Slot other : slots.playerSlots) {
            if (other == first || !takeable(other) || ProductionInventory.usable(other.getStack()) <= 0 || !ItemKeyAdapter.stackMatches(other.getStack(), key)
                    || !run.inputCheck.canUse(key, run.remainingItemsToLoad.getOrDefault(key, 0), other.getStack())) continue;
            target = findFreeMachineInputSlot(slots, key, other.getStack(), reserve, active, need, present, rejectedInput);
            if (target != null) return new InputSlots(other, target);
        }
        if (rejectedInput != null) {
            rejectedInput = null;
            return inputSlots(slots, key, first, active, need);
        }
        return null;
    }

    /** 有可用槽就补料。停机且缺开工原料时，每次回访也给输入槽一次同步重试的机会。 */
    private boolean shouldTrySolidTopUp(ContainerSlotAdapter slots, boolean machineActivelyWorking) {
        if (station.type == StationType.ENDER_IO)
            return EnderIoFeed.next(stage.recipe, slots, run.remainingItemsToLoad) != null;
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
        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
            int need = e.getValue();
            if (need <= 0 || !run.directInput(e.getKey())) continue;
            ItemKey key = e.getKey();
            // COLLECT_OR_TOPUP 模式下若玩家手头根本未携带该原料则直接跳过；同时仅在半满槽满足安全补投批量阈值时才判为可补投（FIX-028）
            Slot src = findMatchingPlayerSlot(slots, key);
            if (mode == Mode.FULL && src == null && triedTopUpThisVisit) {
                continue;
            }
            if (mode == Mode.COLLECT_OR_TOPUP && src == null) {
                continue;
            }
            if (inputSlots(slots, key, src, machineActivelyWorking, need) != null) return true;
        }
        ShortInput shortage = !machineActivelyWorking && !triedTopUpThisVisit ? shortInput(slots) : null;
        return shortage != null && shortage.onHand;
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
        Slot inDst = findFreeMachineInputSlot(slots, cat, srcStack, reserve, false, 1, false);
        if (inDst != null) return inDst;
        if (canPlaceInSpecialSlot(slots.specialSlot, srcStack)) {
            return slots.specialSlot;
        }
        return findFreeMachineInputSlot(slots, cat, srcStack, 0, false, 1, false);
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

    private static boolean containsInSlots(List<Slot> slots, ItemKey key) {
        for (Slot s : slots) {
            if (s.getHasStack() && ItemKeyAdapter.stackMatches(s.getStack(), key)) {
                return true;
            }
        }
        return false;
    }

    private Slot findMatchingPlayerSlot(ContainerSlotAdapter slots, ItemKey key) {
        for (Slot s : slots.playerSlots) {
            if (s.getHasStack() && takeable(s) && ItemKeyAdapter.stackMatches(s.getStack(), key)
                    && ProductionInventory.usable(s.getStack()) > 0
                    && run.inputCheck.canUse(key, run.remainingItemsToLoad.getOrDefault(key, 0), s.getStack())) {
                return s;
            }
        }
        return null;
    }

    static Slot findPlayerDestinationSlot(ContainerSlotAdapter slots, ItemStack sample) {
        if (slots == null || sample == null) return null;
        Slot empty = null;
        Slot partialAny = null;
        for (Slot s : slots.playerSlots) {
            if (!s.isItemValid(sample) || s.getSlotStackLimit() <= 0) continue;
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
     * 查找可装填 {@code key} 的机器固体输入槽（[FIX-028 / FIX-039]）：
     * 当机器正高速运转且半满槽已接近满组时，若存在无需预留给其他原料种类的富余空输入槽，则优先返回全新空槽以规避满叠同步回退；
     * 若同一配方配料槽的其他矿辞变体已进机（{@code sameSpecAlreadyPresent}），在空槽紧缺时严禁抢占其余未进机配料的保底空槽。
     */
    static Slot findFreeMachineInputSlot(ContainerSlotAdapter slots, ItemKey key, ItemStack source,
                                         int reserveEmptyForOtherTypes, boolean machineActivelyWorking,
                                         int neededCount, boolean sameSpecAlreadyPresent) {
        return findFreeMachineInputSlot(slots, key, source, reserveEmptyForOtherTypes, machineActivelyWorking,
                neededCount, sameSpecAlreadyPresent, null);
    }

    private static Slot findFreeMachineInputSlot(ContainerSlotAdapter slots, ItemKey key, ItemStack source,
            int reserveEmptyForOtherTypes, boolean machineActivelyWorking, int neededCount,
            boolean sameSpecAlreadyPresent, Slot rejected) {
        boolean alreadyPresent = sameSpecAlreadyPresent || containsInSlots(slots.machineInputSlots, key);
        int emptyCount = 0;
        Slot firstEmpty = null;
        for (Slot s : slots.machineInputSlots) {
            if (!s.getHasStack() && s.getSlotStackLimit() > 0) {
                emptyCount++;
                if (s != rejected && firstEmpty == null && (source == null || s.isItemValid(source))) firstEmpty = s;
            }
        }
        Slot firstPartial = null;
        for (Slot s : slots.machineInputSlots) {
            ItemStack st = s.getStack();
            if (s == rejected) continue;
            // 配方允许的替代品不一定能叠在一起。MUI2 可能把不同标签的物品直接对调。
            if (st == null || !ItemKeyAdapter.stackMatches(st, key)
                    || source != null && (!MachineInputCheck.sameStack(st, source) || !s.isItemValid(source))) continue;
            int limit = Math.min(st.getMaxStackSize(), s.getSlotStackLimit());
            if (InputTopUpLogic.computeActivePartialTopUpAmount(machineActivelyWorking,
                    st.stackSize, limit, neededCount, source == null ? 64 : source.stackSize) > 0) {
                if (firstEmpty != null && InputTopUpLogic.shouldPreferEmptySlotOverActivePartial(
                        machineActivelyWorking, st.stackSize, limit,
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
        // 优先级 1：专用高效燃料（煤炭、木炭、焦煤）
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || !s.canTakeStack(mc.thePlayer) || !TileEntityFurnace.isItemFuel(st)) continue;
            if (existingFuel != null && !canStacksMerge(existingFuel, st)) continue;
            if (isDedicatedFuel(st) && availableUnprotectedCount(mc, st) > 0) {
                return s;
            }
        }
        // 优先级 2：仅限普通大宗原木/木板（严禁烧掉梯子、工具、木楼梯、树苗、木门、盾牌、箱子！）
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || !s.canTakeStack(mc.thePlayer) || !TileEntityFurnace.isItemFuel(st)) continue;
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

    /** 抵扣初始液量后没有可投的单元时，只尝试实装量正好覆盖整单的一只，仍遵守实体预留。 */
    static FluidGuiHelper.SelectedFluidSlot exactSolidifierCell(ActiveMachineRun run, ContainerSlotAdapter slots,
            ItemKey key, Map<ItemKey, Integer> reserved, FluidSlotSyncHandler tank) {
        return exactSolidifierCell(run, slots, key, reserved, tank, slot -> true);
    }

    private static FluidGuiHelper.SelectedFluidSlot exactSolidifierCell(ActiveMachineRun run, ContainerSlotAdapter slots,
            ItemKey key, Map<ItemKey, Integer> reserved, FluidSlotSyncHandler tank, Predicate<Slot> eligible) {
        int total = run.stage.consumedInputs.getOrDefault(key, 0);
        FluidStack initial = tank.getValue();
        if (initial == null || initial.amount <= 0 || tank.getFluidTank() == null
                || tank.getFluidTank().getFluidAmount() != initial.amount
                || tank.getFluidTank().getCapacity() - initial.amount < total
                || total <= run.remainingFluidsToLoad.getOrDefault(key, 0)) return null;
        var cell = FluidGuiHelper.selectPlayerSlotWithFluid(slots, key.getFluidName(), total, reserved, run, tank,
                true, false, eligible);
        if (cell == null) return null;
        FluidStack held = ItemKeyAdapter.getContainedFluid(cell.slot.getStack());
        return held != null && held.isFluidEqual(initial) && run.preserveStandingInput(key, initial.amount, held.amount)
                ? cell : null;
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
        for (ItemKey catalyst : run.catalystsToLoad) live.merge(catalyst, 1, Integer::sum);
        return live;
    }

    private int availableUnprotectedCount(Minecraft mc, ItemStack sample) {
        ItemKey key = ItemKeyAdapter.fromStack(sample);
        if (key == null) return 0;
        int total = 0;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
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
        return Math.min(ProductionInventory.usable(sample), Math.max(0, total - reserved));
    }

    /** Tie-break among accepted fuels only. A positive match does not by itself permit burning an item. */
    public static boolean isDedicatedFuel(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        return !stack.hasDisplayName() && FurnaceFuelLogic.coalFuel(ItemKeyAdapter.fromStack(stack));
    }

    /**
     * [FIX-070]：当未绑定自动化产线的独立 GT 单方块机器开启了物品自动输出（{@code mItemTransfer}）并将成品弹入紧贴的相邻箱子时，
     * 在机器空闲且内部输出槽为空、工序尚未收齐目标产物的条件下，安全关闭当前机器容器并衔接打开该相邻缓存箱提取已弹出的成品。
     */
    private boolean tryBeginAdjacentAutoOutputHarvest(Minecraft mc,
                                                      boolean active,
                                                      ContainerSlotAdapter slots) {
        if (mc == null || mc.theWorld == null || !AdjacentOutput.hasDirectOutput(station.type)) return false;
        if (run.watchingMold()) {
            // 本单已关机且末炉已停，成品可能已全部进了外接箱。取回后仍要回原机清余液、恢复开关。
            var control = run.castingSwitch;
            var power = powerSwitch(machineWindow);
            if (active || control == null || !control.stopped || control.tile != machineTile
                    || power == null || power.getBoolValue() || !sameMachine(mc)) return false;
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
        boolean liquid = stage.recipe.primaryFluidInTank();
        if (!AutoOutputHarvestPolicy.shouldHarvestAdjacentAutoOutputChest(
                liquid ? !run.outputTanks.isEmpty() : !run.outputBoxes.isEmpty(),
                false,
                active,
                run.collectedOutput,
                run.expectedHarvest(),
                anyOutInMachine,
                run.loadedOnce,
                triedAdjacentAutoOutputThisVisit)) {
            return false;
        }
        triedAdjacentAutoOutputThisVisit = true;
        if (liquid ? !adjacentOutput.collectTank(mc, run, machineWindow)
                : !adjacentOutput.collectMachine(mc, run, machineWindow)) return false;
        collectedBeforeChest = run.collectedOutput;
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        machineWindow = null;
        phase = Phase.AUTO_OUTPUT_CHEST_COLLECT;
        return true;
    }

    private static String supplyDetail(ContainerSlotAdapter slots, String name) {
        var matching = new java.util.StringJoiner(", ", "同种流体容器=[", "]");
        for (Slot slot : slots.playerSlots) {
            ItemStack stack = slot.getStack();
            if (stack == null || stack.stackSize <= 0) continue;
            FluidStack fluid = ItemKeyAdapter.getContainedFluid(stack);
            if (fluid == null || fluid.getFluid() == null || !name.equalsIgnoreCase(fluid.getFluid().getName())) continue;
            matching.add("slot=" + slot.slotNumber + " " + ItemKeyAdapter.fromStack(stack) + " "
                    + fluid.amount + "/" + ItemKeyAdapter.getContainerCapacity(stack) + "L ×" + stack.stackSize);
        }
        return name + " " + matching;
    }

    @Override
    public String diagnosticDetail() {
        return "普通机器 " + station.displayName + "@" + station.pos + " recipe=" + stage.recipe.recipeId
                + " mode=" + mode + " phase=" + phase + " " + run.shortLabel()
                + " wait=" + totalWaitTicks + " noProgress=" + ticksSinceProgress
                + " solid=" + solid + " fluid=" + fluid
                + " drained=" + drainedMb + " collected=" + visitCollected + " shiftAttempts=" + outputShiftAttempts
                + " " + fluidSupplyDetail
                + (phase == Phase.WALK_AND_OPEN && walkAction != null ? " " + walkAction.diagnosticDetail() : "");
    }

    @Override
    public String getStatusText() {
        if (adjacentOutput.status() != null) return adjacentOutput.status();
        if (phase == Phase.WALK_AND_OPEN) return walkAction.getStatusText();
        if (run.waitingOldBatch) return RtsI18n.zhEn("等待原批次完成 · ", "Finishing previous batch · ") + station.displayName;
        if (mode == Mode.RESTORE_INPUT)
            return RtsI18n.zhEn("归还暂挪物料 · ", "Restoring inputs · ") + station.displayName;
        if (mode == Mode.RESTORE_TOOL)
            return RtsI18n.zhEn("装回原工具 · ", "Restoring tooling · ") + station.displayName;
        if (mode == Mode.RECLAIM_REMAINDER)
            return RtsI18n.zhEn("回收余液 · ", "Recovering remaining fluid · ") + station.displayName;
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
        if (pickupRead != null) pickupRead.cancel();
        if (ownsStop && powerChecked && !restarting && mc != null && mc.thePlayer != null && mc.theWorld != null
                && sameMachine(mc) && stoppedTile == machineTile && !HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                && !hasPendingTransfer() && mc.thePlayer.inventory.getItemStack() == null
                && MachinePower.pending(mc, station, machineTile) == MachinePower.State.STOPPED) {
            var power = powerSwitch(machineWindow);
            if (power != null && !power.getBoolValue()) {
                MachinePower.record(mc, station, machineTile, MachinePower.State.STARTING);
                power.setBoolValue(true);
            }
        }
        if (refillSwitch != null && refillSwitch.owned && !refillSwitch.restoring && mc != null
                && mc.thePlayer != null && mc.theWorld != null && sameMachine(mc)
                && !HeadlessContainerHelper.isPlayerOwnedWindow(mc) && safeToRestart()) {
            var power = powerSwitch(machineWindow);
            if (power != null) refillSwitch.restore(power);
        }
        if (refillReadback != null) refillReadback.cancel(mc);
        if (localRefresh != null) localRefresh.cancel();
        localRefresh = null;
        refreshedCursor = null;
        if (run.interruptedTransfer == null && (solid != null && solid.attempted || fluid != null && fluid.sent > 0
                || refillSwitch != null && refillSwitch.owned)) {
            run.interruptedTransfer = new InterruptedTransfer(this);
        }
        walkAction.cancel(mc);
        adjacentOutput.cancel(mc);
        clicker.clear();
        solid = null;
        fluid = null;
        fluidTank = null;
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
        if (recipe.primaryFluidInTank()) {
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
        if (recipe.primaryFluidInTank() && tankFluid.equalsIgnoreCase(recipe.primaryOutput.getFluidName())) {
            return recipe.primaryOutputCount * batches;
        }
        for (RecipeStep.ItemAmount ex : recipe.extraOutputs) {
            if (ex.item.isFluid() && tankFluid.equalsIgnoreCase(ex.item.getFluidName())) {
                return ex.count * batches;
            }
        }
        return 0;
    }

    @Override public boolean needsEmptySlotForCover() {
        return walkAction != null && walkAction.needsEmptySlotForCover();
    }
}
