package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.window.BinnieSyncPolicy;
import com.gtnhrts.interaction.IInteractionSession;
import com.gtnhrts.interaction.InteractionFailure;
import com.gtnhrts.interaction.InteractionResult;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.PortClickReceipt;
import com.gtnhrts.interaction.open.IBlockOpener;
import com.gtnhrts.interaction.session.ContainerInteractionScript;
import com.gtnhrts.interaction.session.ContainerInteractionSession;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.execution.ProductionRecorder;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.world.StorageAccessConfig;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.CursorReturn;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 在多级长合成链执行期间，每当玩家背包空闲槽位吃紧时，走向基地储物箱并卸下紧邻下一道工序暂不需要的物品。
 * 关窗时同步更新 {@link StationRegistry} 仓储缓存，以便后续下游工序无缝将其重新取出。
 */
public final class StorageDepositAction implements IExecutionStep {
    /**
     * 可无头测试的纯 Java 背包槽位淘汰优先级策略（分数越低越优先卸入箱子）：
     * <ul>
     *   <li>第 0 档（0..5）：不受保护的可堆叠普通固体杂物（{@code maxStackSize > 1}、无耐久条、非流体容器）</li>
     *   <li>第 1 档（100..105）：不受保护的可堆叠流体单元 / 多余空流体容器</li>
     *   <li>第 2 档（200..205）：不受保护的单格满流体容器（如水桶 / 岩浆桶）</li>
     *   <li>第 3 档（300..305）：不受保护的单件工具 / 带耐久物品 / 不可堆叠物品（最后才淘汰！）</li>
     * </ul>
     * 同一档位内，主背包槽位（+0）优先于快捷栏槽位（+5）被卸出。
     */
    public static final class EvictionPolicy {
        private EvictionPolicy() {}

        /** 玩家背包内参与同类工具去重评选的单件可复用工具槽位描述符（FIX-010）。 */
        public static final class ToolSlotCandidate {
            public final int slotNumber;
            public final String canonicalToolKey;
            public final long retentionScore;
            public final boolean unusableForCrafting;
            public final boolean hotbarSlot;

            public ToolSlotCandidate(int slotNumber,
                                     String canonicalToolKey,
                                     long retentionScore,
                                     boolean unusableForCrafting,
                                     boolean hotbarSlot) {
                this.slotNumber = slotNumber;
                this.canonicalToolKey = canonicalToolKey != null ? canonicalToolKey : "";
                this.retentionScore = retentionScore;
                this.unusableForCrafting = unusableForCrafting;
                this.hotbarSlot = hotbarSlot;
            }
        }

        /**
         * 判断给定物品是否属于不可堆叠的可复用单件工具（涵盖带耐久工具、GT 元工具、撬棍、木砖模、凿子及匠魂工具，
         * 严格排除流体容器以及星系液体罐、氧气罐、IC2 能量/兰波顿水晶与电池等常需多件同时投入合成的非碎裂标尺组件，FIX-049）。
         */
        public static boolean isReusableSingleToolId(String registryId,
                                                     int maxStackSize,
                                                     boolean isDamageable,
                                                     boolean isFluidContainer) {
            if (isFluidContainer || maxStackSize > 1) return false;
            if (ToolSet1710.DurabilityPolicy.isNonShatteringGaugeRegistryId(registryId)) {
                return false;
            }
            if (isDamageable) return true;
            if (registryId == null || registryId.isEmpty()) return false;
            String lower = registryId.toLowerCase(java.util.Locale.ROOT);
            return lower.contains("gt.metatool")
                    || lower.contains("tool.crowbar")
                    || lower.contains("woodenbrickform")
                    || lower.contains("chisel")
                    || lower.contains("#tic=");
        }

        /**
         * FIX-010：对背包内需要保留的可复用单件工具按规范键（如 {@code gregtech:gt.metatool.01:24} 研钵、{@code @12} 锻造锤）去重，
         * 每种工具最多仅保护 1 把剩余耐久最高（同分优先快捷栏）的可用副本，其余第 2..N 把重复副本及残损不可用工具全部卸入箱子！
         */
        public static java.util.Set<Integer> selectSingleBestProtectedToolSlots(java.util.List<ToolSlotCandidate> candidates) {
            if (candidates == null || candidates.isEmpty()) {
                return java.util.Collections.emptySet();
            }
            java.util.Map<String, ToolSlotCandidate> bestByKey = new java.util.LinkedHashMap<>();
            for (ToolSlotCandidate c : candidates) {
                if (c == null || c.unusableForCrafting || c.retentionScore < 0L || c.canonicalToolKey.isEmpty()) {
                    continue;
                }
                ToolSlotCandidate prev = bestByKey.get(c.canonicalToolKey);
                if (prev == null
                        || c.retentionScore > prev.retentionScore
                        || (c.retentionScore == prev.retentionScore && c.hotbarSlot && !prev.hotbarSlot)) {
                    bestByKey.put(c.canonicalToolKey, c);
                }
            }
            java.util.Set<Integer> keptSlots = new java.util.HashSet<>(bestByKey.size() * 2);
            for (ToolSlotCandidate winner : bestByKey.values()) {
                keptSlots.add(winner.slotNumber);
            }
            return keptSlots;
        }

        public static int scoreCandidate(boolean isProtectedOrUtility,
                                         boolean isRejectedSlot,
                                         boolean hasStorageSpace,
                                         int maxStackSize,
                                         boolean isDamageable,
                                         boolean isFluidContainer,
                                         boolean isHotbarSlot) {
            return scoreCandidate(isProtectedOrUtility, isRejectedSlot, hasStorageSpace,
                    maxStackSize, isDamageable, isFluidContainer, isHotbarSlot, false);
        }

        /**
         * 为候选玩家槽位计算卸载优先级评分（分值越低越优先卸入箱子；{@link Integer#MAX_VALUE} 表示受保护不可卸载）：
         * 可堆叠普通杂物（0） -> 重复或残损不可用工具（50，FIX-010） -> 可堆叠流体单元（100） -> 单件流体桶/其他单件工具（叠加快捷栏保护惩罚）。
         */
        public static int scoreCandidate(boolean isProtectedOrUtility,
                                         boolean isRejectedSlot,
                                         boolean hasStorageSpace,
                                         int maxStackSize,
                                         boolean isDamageable,
                                         boolean isFluidContainer,
                                         boolean isHotbarSlot,
                                         boolean isDuplicateOrWornTool) {
            if (isProtectedOrUtility || isRejectedSlot || !hasStorageSpace) {
                return Integer.MAX_VALUE;
            }
            int hotbarPenalty = isHotbarSlot ? 5 : 0;
            if (maxStackSize > 1 && !isDamageable && !isFluidContainer) {
                return hotbarPenalty;
            }
            // FIX-010：重复的第 2..N 把同类可复用工具或残损报废工具紧随普通杂物之后优先卸入箱子
            if (isDuplicateOrWornTool) {
                return 50 + hotbarPenalty;
            }
            if (maxStackSize > 1 && !isDamageable) {
                return 100 + hotbarPenalty;
            }
            if (isFluidContainer && !isDamageable) {
                return 200 + hotbarPenalty;
            }
            return 300 + hotbarPenalty;
        }
    }

    /**
     * 纯 Java 无头可测的多页组合箱（如林业/Binnie {@code ContainerCraftGUI} 8 页 400 格钻石组合箱）跨页直存策略（FIX-071）：
     * Binnie {@code WindowCompartment.alterRequest} 会将 Shift 点击（{@code clickType=1}）严格限制在当前激活页的 50 格内，
     * 而普通槽位直搬（{@code clickType=0}）可无视页签直接写入全部 {@code 0..399} 号已注册槽位！
     */
    public static final class TabbedDepositPolicy {
        private TabbedDepositPolicy() {}

        public static boolean isBinnieTabbedContainer(String containerClassName) {
            return BinnieSyncPolicy.isBinnieContainerClass(containerClassName);
        }

        public static boolean shouldUseDirectSlotMoveForDeposit(String containerClassName,
                                                                boolean shiftPreviouslyRejectedOrTabbed,
                                                                boolean hasValidStorageDest) {
            if (!hasValidStorageDest) return false;
            return isBinnieTabbedContainer(containerClassName) || shiftPreviouslyRejectedOrTabbed;
        }

        public static int computeDirectDepositMoveCount(int playerStackSize, int destExistingSize, int destCapacity) {
            if (playerStackSize <= 0 || destCapacity <= 0) return 0;
            int space = Math.max(0, destCapacity - Math.max(0, destExistingSize));
            return Math.min(playerStackSize, space);
        }

        public static boolean confirmed(int playerDecrease, int destinationIncrease, int requested) {
            return playerDecrease > 0 && playerDecrease <= requested && playerDecrease == destinationIncrease;
        }

        public static int registeredTicks(int playerSlots, int storageSlots, int expectedSlots, int previousTicks) {
            return playerSlots == 36 && storageSlots >= Math.max(1, expectedSlots) ? previousTicks + 1 : 0;
        }
    }

    private final BlockPos3 chestPos;
    private final Set<ItemKey> keepForNextStage;
    private java.util.function.Predicate<ItemStack> protectedLoan;
    private java.util.function.Function<Minecraft, Set<Integer>> drainSlots;

    public void protectDrainSlots(java.util.function.Function<Minecraft, Set<Integer>> slots) {
        if (drainSlots == null) drainSlots = slots;
    }

    /** Never evict either a borrowed tool or a matching personal tool as a duplicate. */
    public void protectBorrowedTools(java.util.function.Predicate<ItemStack> predicate) {
        protectedLoan = predicate;
    }
    /** Even duplicate-tool eviction must respect pending inputs. Explicit emergency heat removal wins. */
    public void protectLoadingInputs(Set<ItemKey> inputs) {
        if (hotOffload || inputs.isEmpty()) return;
        java.util.function.Predicate<ItemStack> held = stack ->
                inputs.stream().anyMatch(key -> ItemKeyAdapter.stackMatches(stack, key));
        protectedLoan = protectedLoan == null ? held : protectedLoan.or(held);
    }

    private boolean coverSpace;

    public static boolean coverJunk(int slot, boolean needed, boolean utility, boolean container,
                                    boolean tool, boolean fuel) {
        return slot >= 9 && slot < 36 && !needed && !utility && !container && !tool && !fuel;
    }

    public StorageDepositAction forCoverSpace() {
        coverSpace = true;
        deduplicateKeptTools = false;
        return this;
    }

    private final int targetFreeSlots;
    private boolean waterFill;
    private boolean recovery;
    private BlockPos3 nextTargetHint;
    private final WalkAndOpenAction walkAction;
    private final WalkAndOpenOpener opener;
    private final ContainerInteractionSession session;
    private final Map<ItemKey, Integer> confirmedDeposits = new LinkedHashMap<>();
    private int depositedCount;
    // depositedCount 是操作次数。成品提示按回执里真正移走的件数统计，包括分组入箱。
    private ItemKey orderOutput;
    private int confirmedOutputStored;
    private boolean movingOutput;

    public void trackOrderOutput(ItemKey target) {
        if (target != null && !target.isFluid()) orderOutput = target;
    }

    public int confirmedOutputStored() { return confirmedOutputStored; }

    private boolean isOrderOutput(ItemStack stack) {
        return orderOutput != null && ItemKeyAdapter.stackMatches(stack, orderOutput);
    }
    private int depositAttempts;
    private int syncWaitTicks;
    private int registeredTicks;
    private boolean syncedContainer;
    private boolean hadItemWithNoStorageSpace;
    private int lastClickedPlayerSlot = -1;
    private record DirectMove(Container window, Slot source, Slot destination, ItemStack sample,
                              int playerBefore, int destinationBefore, int requested) {}
    private DirectMove pendingMove;
    private final Set<Integer> refusedDestinations = new java.util.HashSet<>();
    private int moveWait, cursorReturns;
    private PortClickReceipt receipt;
    private int receiptWait;
    private int postClickSyncWaitTicks;
    private Container aeWindow;
    private Container depositWindow;
    private int depositWindowId;
    private TileEntity depositHost;
    private OpeningInventory depositInventory;
    private StorageTransferBalance depositBalance;
    private boolean barrelPending;
    private boolean networkPending;
    private InteractionFailure scriptFailCode;
    private String scriptFailDetail = "";

    public boolean hasPendingTransfer() {
        return barrelPending || networkPending || pendingMove != null || lastClickedPlayerSlot >= 0
                || receipt != null || session.hasActiveClicks();
    }
    private final Ae2WindowCache network = new Ae2WindowCache();
    private final java.util.Set<Integer> rejectedPlayerSlots = new java.util.HashSet<>();
    private final java.util.Set<Integer> directMoveRejectedPlayerSlots = new java.util.HashSet<>();
    /** 是否对 {@code keepForNextStage} 保护集中的同类单件工具去重（默认开启，仅保留耐久最高的 1 把；紧急防烫伤卸载时关闭）。 */
    private boolean deduplicateKeptTools = true;
    private java.util.Map<Integer, ItemKey> allowedPlayerSlots;
    private boolean hotOffload;
    private java.util.Map<ItemKey, Integer> surplusSolidInputs;
    private String depositContext = "";
    private String lastContainerDesc = "-";
    private String lastTileDesc = "-";
    private int lastStorageSlots = -1;
    private int lastFreePlayerSlots = -1;
    private int lastNonEmptyPlayerSlots = -1;
    private String currentItemLabel = "";
    private String lastClickedItemDesc = "";
    private String exitReason = "";
    private String lastSkipSummary = "";
    private boolean loggedOpenedSnapshot;
    private final java.util.List<String> attemptedItems = new java.util.ArrayList<>();
    private final java.util.List<String> depositedItems = new java.util.ArrayList<>();
    private final java.util.List<String> rejectedItems = new java.util.ArrayList<>();
    private final java.util.List<String> noSpaceItems = new java.util.ArrayList<>();
    private String failureReason = "";

    public StorageDepositAction(BlockPos3 chestPos, Set<ItemKey> keepForNextStage, int targetFreeSlots) {
        this(chestPos, keepForNextStage, targetFreeSlots, null);
    }

    public StorageDepositAction(BlockPos3 chestPos, Set<ItemKey> keepForNextStage, int targetFreeSlots, BlockPos3 nextTargetHint) {
        this.chestPos = chestPos;
        this.keepForNextStage = keepForNextStage;
        this.targetFreeSlots = targetFreeSlots;
        this.nextTargetHint = nextTargetHint;
        this.walkAction = WalkAndOpenAction.storage(chestPos,
                com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.storage", "Storage"),
                nextTargetHint);
        this.opener = WalkAndOpenOpener.of(this.walkAction);
        this.session = new ContainerInteractionSession(chestPos, this.opener, new DepositScript());
    }

    /** 供无头测试注入自定义开窗器与运行桥，验证统一会话驱动的存仓全流程。 */
    StorageDepositAction(BlockPos3 chestPos, Set<ItemKey> keepForNextStage, int targetFreeSlots,
                         IBlockOpener customOpener, ContainerInteractionSession.RuntimeBridge runtime) {
        this.chestPos = chestPos;
        this.keepForNextStage = keepForNextStage;
        this.targetFreeSlots = targetFreeSlots;
        this.walkAction = null;
        this.opener = null;
        this.session = new ContainerInteractionSession(chestPos, customOpener, new DepositScript(), runtime, 60, 140);
    }

    public ContainerInteractionSession.Phase sessionPhase() {
        return session.phase();
    }

    public StorageDepositAction withNextTargetHint(BlockPos3 hint) {
        this.nextTargetHint = hint;
        if (this.walkAction != null) this.walkAction.setNextTargetHint(hint);
        return this;
    }

    /** 配置在本次卸货期间是否启用保留工具的同类去重清理（FIX-010）。 */
    public StorageDepositAction withDeduplicateKeptTools(boolean enabled) {
        this.deduplicateKeptTools = enabled;
        return this;
    }

    /** 此趟只收回已标记的水桶和混凝土桶，开箱后再核对槽位和物品。 */
    public StorageDepositAction onlySurplusBucketSlots(java.util.Map<Integer, ItemKey> slots) {
        allowedPlayerSlots = new java.util.HashMap<>(slots);
        deduplicateKeptTools = false;
        return this;
    }

    /** 途中换槽、穿上防护服或物品已冷却时，不能顺带把其他物品存进箱子。 */
    public StorageDepositAction onlyHotSlots(java.util.Map<Integer, ItemKey> slots) {
        hotOffload = true;
        allowedPlayerSlots = java.util.Map.copyOf(slots);
        deduplicateKeptTools = false;
        return this;
    }

    public java.util.Map<Integer, ItemKey> hotOffloadSlots() {
        return hotOffload ? allowedPlayerSlots : java.util.Map.of();
    }

    boolean matchesSelectedSlot(Slot slot, Function<ItemStack, ItemKey> unprotectedHotKey) {
        ItemKey expected = allowedPlayerSlots.get(slot.getSlotIndex());
        if (expected == null) return false;
        if (hotOffload) return expected.equals(unprotectedHotKey.apply(slot.getStack()));
        return ItemKeyAdapter.stackMatches(slot.getStack(), expected)
                && (!recovery || StorageAccessConfig.get().isStorageReadable(chestPos, null, expected));
    }

    /** 续单临时卸货时按出发前的物品和槽位逐一核对，不能拿走成品或把材料存进禁取箱。 */
    public StorageDepositAction onlyRecoverySlots(java.util.Map<Integer, ItemKey> slots) {
        recovery = true;
        allowedPlayerSlots = java.util.Map.copyOf(slots);
        deduplicateKeptTools = false;
        return this;
    }

    /** 给取水动作腾出主背包格，后续工序还要能把水取回来。 */
    public StorageDepositAction forWaterFill() {
        waterFill = true;
        deduplicateKeptTools = false;
        return this;
    }

    public StorageDepositAction onlySurplusSolidInputs(java.util.Map<ItemKey, Integer> inputs) {
        surplusSolidInputs = new java.util.LinkedHashMap<>(inputs);
        deduplicateKeptTools = false;
        return this;
    }

    /** 附加本次存仓的调度触发上下文与候选物品预览，写入操作日志与故障快照。 */
    public StorageDepositAction withDiagnosticContext(String context) {
        this.depositContext = context == null ? "" : context;
        return this;
    }

    public String depositModeLabel() {
        if (barrelItem != null) return "JABBA桶(" + formatStack(barrelItem) + ")";
        if (hotOffload) return "防烫暂存";
        if (recovery) return "续单暂存";
        if (waterFill) return "取水腾槽";
        if (surplusSolidInputs != null) return "多余固体原料";
        if (allowedPlayerSlots != null) return "多余水桶/指定槽";
        return "背包溢出腾槽";
    }

    public String getDepositContext() {
        return depositContext;
    }

    private static String formatStack(ItemStack st) {
        if (st == null || st.stackSize <= 0) return "-";
        try {
            return st.getDisplayName() + "×" + st.stackSize;
        } catch (Throwable ignored) {
            return String.valueOf(st.getItem()) + "×" + st.stackSize;
        }
    }

    private static void addBounded(java.util.List<String> list, String entry, int limit) {
        if (entry == null || entry.isEmpty()) return;
        if (list.size() < limit) {
            list.add(entry);
        } else if (list.size() == limit) {
            list.add("...");
        }
    }

    /** 每次点击前重数背包，只存整格移走后仍能凑齐本批用量的同种原料。 */
    public static boolean isSurplusSolidSlot(ItemStack[] inventory, int slot, java.util.Map<ItemKey, Integer> inputs) {
        if (slot < 9 || slot >= inventory.length) return false;
        ItemStack stack = inventory[slot];
        if (stack == null || stack.stackSize <= 0 || stack.getMaxStackSize() <= 1
                || UnifiedStorageBridge.isKeepUtilityItem(stack)
                || ItemKeyAdapter.isEmptyFluidContainer(stack) || ItemKeyAdapter.getContainedFluid(stack) != null) return false;
        ItemKey exact = ItemKeyAdapter.fromStack(stack);
        if (!inputs.containsKey(exact)) return false;
        long needed = 0;
        for (java.util.Map.Entry<ItemKey, Integer> e : inputs.entrySet()) {
            if (ItemKeyAdapter.stackMatches(stack, e.getKey())) needed += Math.max(0, e.getValue());
        }
        long elsewhere = 0;
        for (int i = 9; i < ProductionInventory.limit(inventory); i++) {
            ItemStack other = inventory[i];
            if (i != slot && other != null && other.isItemEqual(stack) && ItemStack.areItemStackTagsEqual(other, stack))
                elsewhere += other.stackSize;
        }
        return needed > 0 && elsewhere >= needed;
    }

    public BlockPos3 getNextTargetHint() {
        return nextTargetHint;
    }

    public BlockPos3 getChestPos() {
        return chestPos;
    }

    public int getTargetFreeSlots() {
        return targetFreeSlots;
    }

    public int getDepositedCount() {
        return depositedCount;
    }

    /** 有可卸物品，但箱子没有合适的槽位，连第一次点击都无法发出。 */
    public boolean hadNoFittingSlot() { return hadItemWithNoStorageSpace; }

    public int getDepositAttempts() {
        return depositAttempts;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (!StorageAccessConfig.get().isStorageWritable(chestPos, null)
                || ((waterFill || recovery) && !StorageAccessConfig.get().isStorageReadable(chestPos, null))) {
            failureReason = "禁止向受保护的容器归仓 @" + chestPos;
            return Status.FAILED;
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }
        if (barrelItem != null) return tickBarrel(mc);

        if (session.tick(mc) != IInteractionSession.State.FINISHED) {
            return Status.RUNNING;
        }
        InteractionResult res = session.result();
        if (res != null && res.isOk()) {
            return Status.DONE;
        }
        clearReceipt();
        failureReason = (res != null && !res.detail().isEmpty())
                ? res.detail()
                : (res != null && res.failure() != null ? res.failure().name() : "存仓失败 @" + chestPos);
        if (res != null && res.failure() == InteractionFailure.RECEIPT_UNCERTAIN) {
            StationRegistry.get().invalidateStorageSnapshot(chestPos);
            throw new ClickReceipts.Hold(failureReason);
        }
        return Status.FAILED;
    }

    private ContainerInteractionScript.StepState failScript(InteractionFailure code, String detail) {
        scriptFailCode = code;
        scriptFailDetail = detail;
        return ContainerInteractionScript.StepState.FAILED;
    }

    private ContainerInteractionScript.ClickDispatch failClick(InteractionFailure code, String detail) {
        scriptFailCode = code;
        scriptFailDetail = detail;
        return ContainerInteractionScript.ClickDispatch.FAILED;
    }

    private boolean isAe2WindowMismatch(Minecraft mc, Container open) {
        return (aeWindow != null && (aeWindow != open || !network.matches(mc, open, chestPos)))
                || (StationRegistry.AE2_WIRELESS_POS.equals(chestPos)
                && !UnifiedStorageBridge.isAe2MonitorableContainer(open));
    }

    /** 存仓业务脚本：走位、开窗、S30 同步、回执屏障与安全关窗均交由 {@link ContainerInteractionSession} 统一管理。 */
    private final class DepositScript implements ContainerInteractionScript {
        @Override
        public void onWindowReady(Minecraft mc, Container window, GuiClickDriver clicks) {
            depositWindow = window;
            depositWindowId = window.windowId;
            depositHost = liveHost(mc);
            depositInventory = OpeningInventory.capture(depositHost, chestPos);
            if (UnifiedStorageBridge.isAe2MonitorableContainer(window)) aeWindow = window;
        }

        @Override
        public boolean isTargetStillValid(Minecraft mc, Container window) {
            if (window == null || window != depositWindow || window.windowId != depositWindowId) return false;
            return refreshDepositHost(mc, window);
        }

        @Override
        public boolean hasPendingTransfer() {
            return StorageDepositAction.this.hasPendingTransfer();
        }

        @Override
        public ClickDispatch handlePendingClicks(Minecraft mc, Container open, GuiClickDriver clicks) {
            if (isAe2WindowMismatch(mc, open)) {
                StationRegistry.get().invalidateAe2Snapshot(chestPos);
                return failClick(InteractionFailure.WINDOW_CHANGED,
                        com.gtnhrts.client.RtsI18n.zhEn("存入时 AE2 窗口已变化", "AE2 window changed during deposit"));
            }
            if (pendingMove != null && TabbedDepositPolicy.isBinnieTabbedContainer(open.getClass().getName())) {
                if (receipt != null && receipt.rejected()) {
                    clicks.clear();
                    clearReceipt();
                    moveWait = 0; // 等服务端覆盖本地预测，再核对光标和目标格。
                }
                if (receipt != null && receipt.waiting()) {
                    if (++receiptWait < 100) return ClickDispatch.CONSUMED;
                    clearReceipt();
                    return failClick(InteractionFailure.INTERNAL_ERROR, "未收到组合箱的存入确认 @" + chestPos);
                }
                if (!clicks.isIdle()) {
                    if (receipt == null) receipt = PortClickReceipt.begin(mc.getNetHandler(), open.windowId);
                    receiptWait = 0;
                    receipt.capture(() -> clicks.tick(mc));
                    return ClickDispatch.CONSUMED;
                }
                clearReceipt();
            }
            if (!clicks.isIdle() || (pendingMove == null && !clicks.ensureCursorEmpty(mc, open))) {
                if (depositBalance != null) depositBalance.dispatch(mc, clicks, true);
                else clicks.tick(mc);
                return ClickDispatch.CONSUMED;
            }
            return ClickDispatch.UNHANDLED;
        }

        @Override
        public StepState tickOpen(Minecraft mc, Container open, GuiClickDriver clicks) {
            if (isAe2WindowMismatch(mc, open)) {
                StationRegistry.get().invalidateAe2Snapshot(chestPos);
                return failScript(InteractionFailure.WINDOW_CHANGED,
                        com.gtnhrts.client.RtsI18n.zhEn("存入时 AE2 窗口已变化", "AE2 window changed during deposit"));
            }
            // [FIX-071]：等待林业/Binnie 钻石组合箱（ContainerCraftGUI 8 页 400 格）完成异步 SLOT_REG 槽位注册后再扫描存入！
            if (HeadlessContainerHelper.isAsyncSlotSyncPending(open, syncWaitTicks)) {
                syncWaitTicks++;
                return StepState.CONTINUE;
            }
            TileEntity te = StationRegistry.AE2_WIRELESS_POS.equals(chestPos) ? null
                    : mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
            WorldStation station = StationRegistry.get().getStationAt(chestPos);
            ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
            lastContainerDesc = open.getClass().getSimpleName() + "#" + open.windowId;
            lastTileDesc = te == null ? "null" : te.getClass().getSimpleName();
            lastStorageSlots = slots.storageSlots.size();
            boolean isBinnieTabbed = TabbedDepositPolicy.isBinnieTabbedContainer(open.getClass().getName());
            if (isBinnieTabbed && !syncedContainer) {
                // 分页容器的客户端槽位可早于完整 S30 到达，等待完整库存再连续核对。
                int expected = te instanceof net.minecraft.inventory.IInventory inv ? inv.getSizeInventory() : 0;
                boolean fullSynced = com.gtnhrts.interaction.window.ChestWindowSync.received(open);
                registeredTicks = fullSynced ? TabbedDepositPolicy.registeredTicks(slots.playerSlots.size(),
                        slots.storageSlots.size(), expected, registeredTicks) : 0;
                if (!fullSynced || registeredTicks < 5) {
                    if (++syncWaitTicks >= BinnieSyncPolicy.MAX_BINNIE_FULL_SYNC_WAIT_TICKS) {
                        hadItemWithNoStorageSpace = true;
                        exitReason = "分页容器异步槽同步超时(storage=" + slots.storageSlots.size() + "/" + expected
                                + ", synced=" + fullSynced + ")";
                        return StepState.COMPLETE;
                    }
                    return StepState.CONTINUE;
                }
            }
            if (pendingMove != null) return confirmDirectMove(mc, slots, clicks);

            int nonEmptyPlayer = 0;
            for (Slot ps : slots.playerSlots) if (ps.getHasStack()) nonEmptyPlayer++;
            int freePlayer = ProductionInventory.freeSlots(mc, waterFill);
            lastFreePlayerSlots = freePlayer;
            lastNonEmptyPlayerSlots = nonEmptyPlayer;
            // 等待 S30PacketWindowItems 填满容器槽位后，再检查背包空槽数 freePlayer 或覆写箱子缓存！
            if (nonEmptyPlayer == 0 && depositedCount == 0 && syncWaitTicks < 20) {
                syncWaitTicks++;
                return StepState.CONTINUE;
            }
            syncedContainer = true;
            if (!loggedOpenedSnapshot) {
                loggedOpenedSnapshot = true;
                com.gtnhrts.FailureLog.event("存仓就绪 @" + chestPos + " 模式=" + depositModeLabel()
                        + " 容器=" + lastContainerDesc + "(" + lastTileDesc + ")"
                        + " 仓格=" + lastStorageSlots + " 玩家格=" + slots.playerSlots.size()
                        + " 空槽=" + freePlayer + "/" + targetFreeSlots
                        + (depositContext.isEmpty() ? "" : " " + depositContext));
            }
            if (lastClickedPlayerSlot >= 0) {
                int moved = depositBalance.moved(open, te, slots.playerSlots,
                        aeWindow == null ? slots.storageSlots : null, false);
                // 只在目标与源侧均未变化时才认定拒收并尝试其他槽位。
                if (moved <= 0 && postClickSyncWaitTicks-- > 0) return StepState.CONTINUE;
                if (moved < 0) {
                    return failScript(InteractionFailure.RECEIPT_UNCERTAIN,
                            "存仓后背包与目标库存增量不符 @" + chestPos);
                }
                if (aeWindow != null) network.deposited(moved);
                if (moved == 0) {
                    rejectedPlayerSlots.add(lastClickedPlayerSlot);
                    addBounded(rejectedItems, lastClickedItemDesc + "(Shift被拒)", 10);
                    com.gtnhrts.FailureLog.event("存仓Shift被拒 @" + chestPos + " " + lastClickedItemDesc);
                } else {
                    depositedCount++;
                    if (movingOutput) confirmedOutputStored += moved;
                    recordDeposit(depositBalance.itemKey(), moved);
                    addBounded(depositedItems, lastClickedItemDesc + "(-" + moved + ")", 10);
                }
                depositBalance = null;
                lastClickedPlayerSlot = -1;
            }
            if (depositAttempts >= 40
                    || (depositedCount == 0 && rejectedPlayerSlots.size() >= 3)) {
                exitReason = depositAttempts >= 40
                        ? "尝试次数达上限(40)"
                        : "连续拒收" + rejectedPlayerSlots.size() + "格(0存入)";
                return StepState.COMPLETE;
            }

            // FIX-010：对 keepForNextStage 中的单件可复用工具按 ItemKey 去重，仅保护每种工具耐久最高的那 1 个槽位！
            boolean isAe2Term = UnifiedStorageBridge.isAe2MonitorableContainer(open);
            java.util.Set<Integer> bestSingleKeptToolSlots = java.util.Collections.emptySet();
            if (deduplicateKeptTools) {
                java.util.List<EvictionPolicy.ToolSlotCandidate> toolCandidates = new java.util.ArrayList<>();
                for (Slot ps : slots.playerSlots) {
                    ItemStack st = ps.getStack();
                    if (st == null || st.stackSize <= 0) continue;
                    if (UnifiedStorageBridge.isKeepUtilityItem(st)) continue;
                    boolean emptyFluidCont = !(st.getItem() instanceof net.minecraft.item.ItemBlock)
                            && !ItemKeyAdapter.isDedicatedFluidComponentStack(st)
                            && ItemKeyAdapter.isEmptyFluidContainer(st);
                    boolean isFluidCont = emptyFluidCont || ItemKeyAdapter.getContainedFluid(st) != null;
                    ItemKey itemKey = ItemKeyAdapter.fromStack(st);
                    if (itemKey == null || !shouldKeep(st)) continue;
                    if (!EvictionPolicy.isReusableSingleToolId(
                            itemKey.registryId, st.getMaxStackSize(),
                            st.isItemStackDamageable() && !ToolSet1710.isNonShatteringGaugeItem(st),
                            isFluidCont)) {
                        continue;
                    }
                    boolean isHotbar = (ps.inventory instanceof net.minecraft.entity.player.InventoryPlayer)
                            && ps.getSlotIndex() >= 0 && ps.getSlotIndex() < 9;
                    toolCandidates.add(new EvictionPolicy.ToolSlotCandidate(
                            ps.slotNumber,
                            itemKey.canonicalKey(),
                            ToolSet1710.getToolRetentionScore(st),
                            ToolSet1710.isUnusableForCrafting(st),
                            isHotbar));
                }
                bestSingleKeptToolSlots = EvictionPolicy.selectSingleBestProtectedToolSlots(toolCandidates);
            }

            // 按分层 EvictionPolicy 挑选最佳卸货槽位：可堆叠杂物 -> 重复/残损工具 -> 流体单元 -> 单件流体桶 -> 其他单件工具！
            boolean keptOneEmptyFluidStack = false;
            boolean hasDepositableDuplicateOrWornTool = false;
            Slot bestSlot = null;
            int bestScore = Integer.MAX_VALUE;
            int skipFiltered = 0, skipUtility = 0, skipProtected = 0, skipNoSpace = 0, skipRejected = 0;
            var draining = drainSlots == null ? Set.<Integer>of() : drainSlots.apply(mc);
            for (Slot ps : slots.playerSlots) {
                if (TaskManager.isReservedProductionHotbarSlot(ps.getSlotIndex())) { skipFiltered++; continue; }
                if (waterFill && (ps.getSlotIndex() < 9 || ps.getSlotIndex() >= 36)) { skipFiltered++; continue; }
                boolean shiftRejected = rejectedPlayerSlots.contains(ps.slotNumber);
                boolean directRejected = directMoveRejectedPlayerSlots.contains(ps.slotNumber);
                ItemStack st = ps.getStack();
                if (st == null || st.stackSize <= 0) continue;

                if (draining.contains(ps.getSlotIndex()) || protectedLoan != null && protectedLoan.test(st)) {
                    skipProtected++;
                    continue;
                }
                if (surplusSolidInputs != null && !isSurplusSolidSlot(mc.thePlayer.inventory.mainInventory,
                        ps.getSlotIndex(), surplusSolidInputs)) { skipFiltered++; continue; }
                if (allowedPlayerSlots != null && !matchesSelectedSlot(ps,
                        stack -> HotItemSafetyHelper.unprotectedHotKey(mc.thePlayer, stack))) {
                    skipFiltered++;
                    continue;
                }

                boolean emptyFluidCont = !(st.getItem() instanceof net.minecraft.item.ItemBlock)
                        && !ItemKeyAdapter.isDedicatedFluidComponentStack(st)
                        && ItemKeyAdapter.isEmptyFluidContainer(st);
                boolean isFluidCont = emptyFluidCont || ItemKeyAdapter.getContainedFluid(st) != null;
                boolean utilityItem = UnifiedStorageBridge.isKeepUtilityItem(st);
                boolean matchesKeep = shouldKeep(st);
                if (coverSpace && !coverJunk(ps.getSlotIndex(), matchesKeep, utilityItem,
                        isFluidCont || ItemKeyAdapter.isEmptyFluidContainer(st),
                        st.isItemStackDamageable(), MachineProcessAction.isSafeFurnaceFuelStack(st))) {
                    skipProtected++;
                    continue;
                }
                if (recovery && matchesKeep) { skipProtected++; continue; }
                ItemKey itemKey = (deduplicateKeptTools && !utilityItem && matchesKeep)
                        ? ItemKeyAdapter.fromStack(st) : null;
                boolean deduplicatedTool = itemKey != null
                        && EvictionPolicy.isReusableSingleToolId(
                                itemKey.registryId, st.getMaxStackSize(),
                                st.isItemStackDamageable() && !ToolSet1710.isNonShatteringGaugeItem(st),
                                isFluidCont);

                // FIX-010：除常驻实用工具外，对重复的第 2..N 把同类可复用工具以及已无法用于合成的残损工具解除保护并优先卸载
                boolean duplicateOrWornTool = false;
                boolean protectedItem;
                if (utilityItem) {
                    protectedItem = true;
                    skipUtility++;
                } else if (deduplicatedTool) {
                    if (bestSingleKeptToolSlots.contains(ps.slotNumber)) {
                        protectedItem = true;
                        skipProtected++;
                    } else {
                        protectedItem = false;
                        duplicateOrWornTool = true;
                    }
                } else if (!isFluidCont && ToolSet1710.isUnusableForCrafting(st)) {
                    protectedItem = false;
                    duplicateOrWornTool = true;
                } else {
                    protectedItem = matchesKeep;
                    if (protectedItem) skipProtected++;
                }

                if (!protectedItem && emptyFluidCont && ItemKeyAdapter.isPartialFluidContainer(st)) {
                    if (!keptOneEmptyFluidStack) {
                        keptOneEmptyFluidStack = true;
                        protectedItem = true;
                        skipProtected++;
                    }
                }
                boolean hasSpace = true;
                Slot candidateDest = null;
                if (!protectedItem && !directRejected && !isAe2Term) {
                    candidateDest = findStorageDest(slots, st);
                    hasSpace = candidateDest != null;
                    if (!hasSpace) {
                        hadItemWithNoStorageSpace = true;
                        skipNoSpace++;
                        String label = formatStack(st);
                        if (!noSpaceItems.contains(label)) addBounded(noSpaceItems, label, 8);
                    }
                }
                boolean effectivelyRejected = directRejected
                        || (shiftRejected && !TabbedDepositPolicy.shouldUseDirectSlotMoveForDeposit(
                                open.getClass().getName(), true, candidateDest != null));
                if (!protectedItem && hasSpace && effectivelyRejected) skipRejected++;
                if (duplicateOrWornTool && !protectedItem && !effectivelyRejected && hasSpace) {
                    hasDepositableDuplicateOrWornTool = true;
                }
                boolean isHotbar = (ps.inventory instanceof net.minecraft.entity.player.InventoryPlayer)
                        && ps.getSlotIndex() >= 0 && ps.getSlotIndex() < 9;
                int score = EvictionPolicy.scoreCandidate(
                        protectedItem, effectivelyRejected, hasSpace,
                        st.getMaxStackSize(), st.isItemStackDamageable(),
                        isFluidCont, isHotbar, duplicateOrWornTool);
                // 同样能腾出一格时，散放的水单元优先于整组材料。
                if (waterFill && score < Integer.MAX_VALUE && isFluidCont && !emptyFluidCont) {
                    var fluid = ItemKeyAdapter.getContainedFluid(st);
                    if (fluid != null && fluid.getFluid() != null && "water".equals(fluid.getFluid().getName())) {
                        score = st.stackSize - st.getMaxStackSize() - 1;
                    }
                }
                if (score < Integer.MAX_VALUE && isOrderOutput(st)) score = -1;
                if (score < bestScore) {
                    bestScore = score;
                    bestSlot = ps;
                }
            }
            lastSkipSummary = "保留=" + skipProtected + " 实用=" + skipUtility
                    + " 槽过滤=" + skipFiltered + " 无空间=" + skipNoSpace + " 已拒=" + skipRejected;
            // 即便空闲槽位已达 targetFreeSlots，只要箱子仍可收纳多余的重复/残损工具，就顺手在同一趟开箱内一并清理干净
            if (freePlayer >= targetFreeSlots && (coverSpace || !hasDepositableDuplicateOrWornTool)) {
                exitReason = "已达目标空槽(" + freePlayer + "/" + targetFreeSlots + ")";
                return StepState.COMPLETE;
            }
            if (bestSlot != null && bestScore < Integer.MAX_VALUE) {
                ItemStack st = bestSlot.getStack();
                if (isAe2Term && !UnifiedStorageBridge.canShiftToMeNetwork(open, st)) {
                    hadItemWithNoStorageSpace = true;
                    directMoveRejectedPlayerSlots.add(bestSlot.slotNumber);
                    return StepState.CONTINUE;
                }
                if (isAe2Term && !network.prepareDeposit(mc, open, chestPos, st)) return StepState.CONTINUE;
                Slot directDest = isAe2Term ? null : findStorageDest(slots, st);
                boolean useDirectMove = !isAe2Term && directDest != null
                        && TabbedDepositPolicy.shouldUseDirectSlotMoveForDeposit(
                                open.getClass().getName(),
                                isBinnieTabbed || rejectedPlayerSlots.contains(bestSlot.slotNumber),
                                true);
                movingOutput = isOrderOutput(st);
                lastClickedPlayerSlot = bestSlot.slotNumber;
                postClickSyncWaitTicks = isAe2Term ? 20 : 12;
                if (isAe2Term) networkPending = true;
                else StationRegistry.get().invalidateStorageSnapshot(chestPos);
                depositAttempts++;
                currentItemLabel = formatStack(st);
                lastClickedItemDesc = currentItemLabel + "[槽" + bestSlot.getSlotIndex() + "]";
                if (useDirectMove) {
                    int dstCap = Math.min(directDest.getSlotStackLimit(), st.getMaxStackSize());
                    int curDst = directDest.getHasStack() ? directDest.getStack().stackSize : 0;
                    int moveCount = TabbedDepositPolicy.computeDirectDepositMoveCount(st.stackSize, curDst, dstCap);
                    pendingMove = new DirectMove(open, bestSlot, directDest, st.copy(),
                            countMatching(slots.playerSlots, st), curDst, moveCount);
                    if (!isBinnieTabbed) {
                        depositBalance = new StorageTransferBalance(open, te, st, moveCount,
                                slots.playerSlots, java.util.List.of(directDest));
                        depositBalance.trackSplit(bestSlot, directDest);
                    }
                    moveWait = 0;
                    cursorReturns = 0;
                    lastClickedPlayerSlot = -1;
                    addBounded(attemptedItems, lastClickedItemDesc + "(直搬" + moveCount + "->仓" + directDest.slotNumber + ")", 10);
                    com.gtnhrts.FailureLog.event("存仓尝试 @" + chestPos + " [" + depositModeLabel() + "] 直搬 "
                            + lastClickedItemDesc + " qty=" + moveCount + " -> 仓槽" + directDest.slotNumber);
                    GtnhRtsMod.LOG.info("[StorageDeposit] Direct-moving {}x {} -> slot {} in storage@{}",
                            moveCount, st.getDisplayName(), directDest.slotNumber, chestPos);
                    clicks.enqueueDeposit(open, bestSlot, directDest, moveCount);
                } else {
                    addBounded(attemptedItems, lastClickedItemDesc + "(Shift,s=" + bestScore + ")", 10);
                    com.gtnhrts.FailureLog.event("存仓尝试 @" + chestPos + " [" + depositModeLabel() + "] Shift "
                            + lastClickedItemDesc + " score=" + bestScore);
                    GtnhRtsMod.LOG.info("[StorageDeposit] Shift-offloading {}x {} (priority={}) to chest@{}",
                            st.stackSize, st.getDisplayName(), bestScore, chestPos);
                    depositBalance = new StorageTransferBalance(open, te, st, st.stackSize,
                            slots.playerSlots, isAe2Term ? null : slots.storageSlots);
                    if (isAe2Term) clicks.enqueueShiftClick(open, bestSlot.slotNumber);
                    else clicks.enqueueStorageShift(open, bestSlot.slotNumber);
                }
                return StepState.CONTINUE;
            }
            exitReason = "无匹配可存槽位(空槽=" + freePlayer + "/" + targetFreeSlots + ", " + lastSkipSummary + ")";
            return StepState.COMPLETE;
        }

        @Override
        public StepState prepareClose(Minecraft mc, Container open, GuiClickDriver clicks) {
            if (aeWindow != null && (open != aeWindow || !network.matches(mc, open, chestPos))) {
                StationRegistry.get().invalidateAe2Snapshot(chestPos);
                return failScript(InteractionFailure.WINDOW_CHANGED,
                        com.gtnhrts.client.RtsI18n.zhEn("存仓结束前终端发生变化", "Terminal changed before deposit settled"));
            }
            if (!clicks.isIdle() || !clicks.ensureCursorEmpty(mc, open)) {
                return StepState.CONTINUE;
            }
            if (aeWindow != null) {
                if (!network.observe(mc, open, chestPos)) return StepState.CONTINUE;
                networkPending = false;
            } else if (syncedContainer) {
                if (!StationRegistry.get().recordOpenStorageContainer(chestPos, open) && depositedCount > 0)
                    StationRegistry.get().invalidateStorageSnapshot(chestPos);
            }
            if (depositedCount == 0 && !TabbedDepositPolicy.isBinnieTabbedContainer(open.getClass().getName())
                    && ((aeWindow == null && directMoveRejectedPlayerSlots.size() >= 3) || rejectedPlayerSlots.size() >= 3)) {
                StationRegistry.get().markStorageReadOnlyForDeposit(chestPos);
                GtnhRtsMod.LOG.info("[StorageDeposit] Marked storage@{} read-only/full for deposits (rejections={}, noSpace={})",
                        chestPos, rejectedPlayerSlots.size(), hadItemWithNoStorageSpace);
            }
            return StepState.COMPLETE;
        }

        @Override
        public void onCancel(Minecraft mc) {
            if (StorageDepositAction.this.hasPendingTransfer()) {
                StationRegistry.get().invalidateStorageSnapshot(chestPos);
            }
            clearReceipt();
        }

        @Override
        public InteractionResult buildSuccessResult(BlockPos3 targetPos) {
            return withDeposits(InteractionResult.success(targetPos)
                    .detail(exitReason.isEmpty() ? "存入完成(" + depositedCount + ")" : exitReason));
        }

        @Override
        public InteractionResult buildFailureResult(BlockPos3 targetPos, InteractionFailure failure, String detail) {
            return withDeposits(InteractionResult.fail(failure, targetPos, detail));
        }

        private InteractionResult withDeposits(InteractionResult.Builder result) {
            confirmedDeposits.forEach(result::put);
            return result.build();
        }

        @Override
        public InteractionFailure scriptFailure() {
            return scriptFailCode != null ? scriptFailCode : InteractionFailure.INTERNAL_ERROR;
        }

        @Override
        public String scriptFailureDetail() {
            return scriptFailDetail;
        }

        @Override
        public String statusText() {
            String base = com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.offloading",
                    "Offloading overflow items (%d) to Storage @%s", depositedCount, chestPos);
            if (!currentItemLabel.isEmpty()) return base + " · " + currentItemLabel;
            return base + " · " + depositModeLabel();
        }
    }

    private boolean refreshDepositHost(Minecraft mc, Container window) {
        TileEntity live = liveHost(mc);
        if (depositInventory == null) return live == depositHost && (live == null || !live.isInvalid())
                && !CompartmentProxyHelper.isBinnieContainer(window);
        if (!depositInventory.matchesWindow(window, live)) return false;
        depositHost = live;
        return true;
    }

    private TileEntity liveHost(Minecraft mc) {
        return WorldStation.isZeroWalkVirtualStorage(chestPos) ? null
                : mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
    }

    private ItemStack barrelItem;
    private int barrelTicks;
    private boolean walkingToBarrel;
    private int barrelBefore;
    private int barrelHotbar = -1;

    /** 只把主背包内普通、未预留的整组物品放回已有同物的桶。 */
    public static StorageDepositAction forBarrel(BlockPos3 pos, TileEntity tile, ItemStack[] inv, Set<ItemKey> keep) {
        var stored = UnifiedStorageBridge.readJabbaBarrel(tile);
        if (stored == null || stored.template.getMaxStackSize() <= 1
                || ItemKeyAdapter.getCachedRegistryId(stored.template.getItem()).regionMatches(true, 0, "JABBA:", 0, 6)
                || UnifiedStorageBridge.isKeepUtilityItem(stored.template)
                || ItemKeyAdapter.getContainedFluid(stored.template) != null
                || ItemKeyAdapter.isBulkFluidCarrier(stored.template)
                || ItemKeyAdapter.isEmptyFluidContainer(stored.template)) return null;
        int space = UnifiedStorageBridge.jabbaSpace(tile);
        if (space <= 0) return null;
        for (ItemKey key : keep) if (ItemKeyAdapter.stackMatches(stored.template, key)) return null;
        for (int i = 9; i < Math.min(36, inv.length); i++) {
            ItemStack stack = inv[i];
            if (!TaskManager.isReservedProductionHotbarSlot(i)
                    && sameStack(stack, stored.template) && stack.stackSize <= space) {
                StorageDepositAction action = new StorageDepositAction(pos, keep, 36);
                action.barrelItem = stack.copy();
                return action;
            }
        }
        return null;
    }

    private static boolean sameStack(ItemStack a, ItemStack b) {
        return a != null && b != null && a.stackSize > 0 && a.isItemEqual(b) && ItemStack.areItemStackTagsEqual(a, b);
    }

    private Status finishBarrel(Minecraft mc) {
        NavigationEngine.get().cancel();
        barrelPending = false;
        hadItemWithNoStorageSpace = depositedCount == 0;
        StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
        return Status.DONE;
    }

    private Status tickBarrel(Minecraft mc) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        if (depositAttempts > 0) {
            int current = 0;
            for (ItemStack stack : ProductionInventory.slots(inv)) if (sameStack(stack, barrelItem)) current += stack.stackSize;
            if (current >= barrelBefore && ++barrelTicks < 40) return Status.RUNNING;
            depositedCount = Math.max(0, barrelBefore - current);
            if (depositedCount > 0) {
                if (isOrderOutput(barrelItem)) confirmedOutputStored = depositedCount;
                ProductionRecorder.observe(r -> r.transfer("DEPOSIT", chestPos, ItemKeyAdapter.fromStack(barrelItem), depositedCount));
                addBounded(depositedItems, formatStack(barrelItem) + "(桶-" + depositedCount + ")", 10);
                exitReason = "JABBA桶已存入";
            } else {
                exitReason = "JABBA桶右击后背包数量未减(" + current + "/" + barrelBefore + ")";
            }
            return finishBarrel(mc);
        }
        if (++barrelTicks > 300 || mc.thePlayer.capabilities.isCreativeMode || mc.thePlayer.isSneaking()
                || !StorageAccessConfig.get().isStorageReadable(chestPos, null)
                || StationRegistry.get().isAutomationBufferStorage(mc.theWorld, chestPos)) return finishBarrel(mc);
        if (HeadlessContainerHelper.isServerContainerOpen(mc)) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            return Status.RUNNING;
        }
        var aim = InputOverrideHandler.findReachableBlockHit(mc, chestPos);
        if (aim == null) {
            if (NavigationEngine.get().isBusy()) return Status.RUNNING;
            if (walkingToBarrel || !WalkAndOpenAction.walkToVisibleStand(mc, chestPos, nextTargetHint))
                return finishBarrel(mc);
            walkingToBarrel = true;
            return Status.RUNNING;
        }
        walkingToBarrel = false;
        NavigationEngine.get().cancel();
        // JABBA 在十 tick 内第二次右击会吸走背包中所有同类物品。
        if (!com.gtnhrts.compat.FunctionalDrawer.canActivate(mc, chestPos, barrelTicks)) return Status.RUNNING;
        if (syncWaitTicks > 0) {
            syncWaitTicks--;
            return Status.RUNNING;
        }
        TileEntity tile = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
        var stored = UnifiedStorageBridge.readJabbaBarrel(tile);
        if (stored == null || !sameStack(stored.template, barrelItem) || shouldKeep(barrelItem)
                || UnifiedStorageBridge.jabbaSpace(tile) < barrelItem.stackSize) return finishBarrel(mc);
        // 只操作刚刚换入的那一格，避免误存玩家原有的同种快捷栏物品。
        if (barrelHotbar < 0) {
            for (int i = 9; i < Math.min(36, inv.length); i++) {
                if (TaskManager.isReservedProductionHotbarSlot(i)
                        || !sameStack(inv[i], barrelItem) || inv[i].stackSize != barrelItem.stackSize) continue;
                if (!HeadlessContainerHelper.swapMainInventoryToHotbar(mc, i, 8)) return finishBarrel(mc);
                barrelHotbar = mc.thePlayer.inventory.currentItem;
                syncWaitTicks = 2;
                return Status.RUNNING;
            }
            return finishBarrel(mc);
        }
        ItemStack held = inv[barrelHotbar];
        if (!sameStack(held, barrelItem) || held.stackSize != barrelItem.stackSize
                || TaskManager.isReservedProductionHotbarSlot(barrelHotbar)) return finishBarrel(mc);
        mc.thePlayer.inventory.currentItem = barrelHotbar;
        mc.playerController.updateController();
        for (ItemStack stack : ProductionInventory.slots(inv)) if (sameStack(stack, barrelItem)) barrelBefore += stack.stackSize;
        depositAttempts++;
        currentItemLabel = formatStack(barrelItem);
        addBounded(attemptedItems, currentItemLabel + "(JABBA桶)", 10);
        com.gtnhrts.FailureLog.event("存仓尝试JABBA桶 @" + chestPos + " " + currentItemLabel + " before=" + barrelBefore);
        barrelTicks = 0;
        barrelPending = true;
        StationRegistry.get().invalidateStorageSnapshot(chestPos);
        HeadlessContainerHelper.markAutoNonGuiInteraction(800L);
        InputOverrideHandler.rightClickBlockWithSneak(mc, held, chestPos.x, chestPos.y,
                chestPos.z, aim.hit.sideHit, aim.hit.hitVec, false);
        return Status.RUNNING;
    }

    private boolean shouldKeep(ItemStack st) {
        if (protectedLoan != null && protectedLoan.test(st)) return true;
        for (ItemKey k : keepForNextStage) {
            if (ItemKeyAdapter.stackMatches(st, k)) {
                return true;
            }
        }
        return false;
    }

    private void clearReceipt() {
        if (receipt != null) receipt.clear();
        receipt = null;
    }

    private static int countMatching(java.util.List<Slot> slots, ItemStack sample) {
        int total = 0;
        for (Slot slot : slots) if (sameStack(slot.getStack(), sample)) total += slot.getStack().stackSize;
        return total;
    }

    private void recordDeposit(ItemKey key, int amount) {
        confirmedDeposits.merge(key, amount, Integer::sum);
        ProductionRecorder.observe(r -> r.transfer("DEPOSIT", chestPos, key, amount));
    }

    private boolean sameDirectMove(Minecraft mc, DirectMove move) {
        var open = HeadlessContainerHelper.getOpenServerContainer(mc);
        return pendingMove == move && move.window() == open && open == depositWindow && open.windowId == depositWindowId
                && depositHost != null && refreshDepositHost(mc, open)
                && StorageAccessConfig.get().isStorageWritable(chestPos, null)
                && (!(waterFill || recovery) || StorageAccessConfig.get().isStorageReadable(chestPos, null))
                && open.getSlot(move.source().slotNumber) == move.source()
                && open.getSlot(move.destination().slotNumber) == move.destination();
    }

    @Override
    public CursorReturn recoverCursor(Minecraft mc) {
        var move = pendingMove;
        if (move == null || depositBalance == null || !sameDirectMove(mc, move)) return null;
        // confirmDirectMove still checks both sides before counting the deposit.
        return depositBalance.recoverCursor(mc, move.window(), depositHost, session.clicks(), true, false,
                () -> sameDirectMove(mc, move), deposited -> moveWait = 0);
    }

    private ContainerInteractionScript.StepState confirmDirectMove(Minecraft mc, ContainerSlotAdapter slots,
                                                                   GuiClickDriver clicks) {
        DirectMove move = pendingMove;
        if (++moveWait < 5 && (depositBalance == null || !depositBalance.verified()))
            return ContainerInteractionScript.StepState.CONTINUE;
        ItemStack held = mc.thePlayer.inventory.getItemStack();
        if (held != null) {
            // 目标格拒收时只放回原格，避免挪到另一背包格被误计成成功，或满包时丢到地上。
            Slot source = move.source();
            ItemStack rest = source.getStack();
            if (++cursorReturns <= 2 && sameStack(held, move.sample()) && source.isItemValid(held)
                    && (rest == null || (sameStack(rest, held)
                    && rest.stackSize + held.stackSize <= Math.min(source.getSlotStackLimit(), held.getMaxStackSize())))) {
                clicks.enqueueLeftClick(move.window(), source.slotNumber);
                return ContainerInteractionScript.StepState.CONTINUE;
            }
            return failScript(InteractionFailure.CURSOR_STUCK, "存入被拒，物品未能放回背包原格 @" + chestPos);
        }
        int decrease = move.playerBefore() - countMatching(slots.playerSlots, move.sample());
        ItemStack dest = move.destination().getStack();
        int increase = (sameStack(dest, move.sample()) ? dest.stackSize : 0) - move.destinationBefore();
        int confirmed = depositBalance == null ? -1 : depositBalance.moved(move.window(),
                depositHost, slots.playerSlots, java.util.List.of(move.destination()), false);
        if (confirmed > 0 || TabbedDepositPolicy.confirmed(decrease, increase, move.requested())) {
            int stored = confirmed > 0 ? confirmed : decrease;
            depositedCount++;
            if (isOrderOutput(move.sample())) confirmedOutputStored += stored;
            recordDeposit(ItemKeyAdapter.fromStack(move.sample()), stored);
            addBounded(depositedItems, formatStack(move.sample()) + "(直搬-" + stored + ")", 10);
        } else {
            if (moveWait < 12) return ContainerInteractionScript.StepState.CONTINUE;
            if (decrease != 0 || increase > 0) {
                return failScript(InteractionFailure.INTERNAL_ERROR, "背包与目标格数量不符，无法确认入库 @" + chestPos);
            }
            refusedDestinations.add(move.destination().slotNumber);
            addBounded(rejectedItems, formatStack(move.sample()) + "(直搬仓" + move.destination().slotNumber + "被拒)", 10);
            com.gtnhrts.FailureLog.event("存仓直搬被拒 @" + chestPos + " " + formatStack(move.sample())
                    + " destSlot=" + move.destination().slotNumber + " refused=" + refusedDestinations.size());
            if (!TabbedDepositPolicy.isBinnieTabbedContainer(move.window().getClass().getName())) {
                directMoveRejectedPlayerSlots.add(move.source().slotNumber);
            }
            if (refusedDestinations.size() >= 8) {
                exitReason = "直搬连续拒收8个目标格";
                pendingMove = null;
                depositBalance = null;
                return ContainerInteractionScript.StepState.COMPLETE;
            }
        }
        pendingMove = null;
        depositBalance = null;
        return ContainerInteractionScript.StepState.CONTINUE;
    }

    private Slot findStorageDest(ContainerSlotAdapter slots, ItemStack sample) {
        Slot empty = null;
        Slot partial = null;
        // 首端拒收后从末端重选。真实槽号由容器提供，不假设页大小或玩家格所在的偏移。
        int size = slots.storageSlots.size();
        for (int i = 0; i < size; i++) {
            Slot s = slots.storageSlots.get(refusedDestinations.size() % 2 == 0 ? i : size - 1 - i);
            if (refusedDestinations.contains(s.slotNumber) || !s.isItemValid(sample)) continue;
            ItemStack cur = s.getStack();
            if (cur != null && !sameStack(cur, sample)) continue;
            int capacity = Math.min(s.getSlotStackLimit(), sample.getMaxStackSize());
            int room = capacity - (cur == null ? 0 : cur.stackSize);
            if (room >= sample.stackSize) {
                if (cur != null) return s;
                if (empty == null) empty = s;
            } else if (room > 0 && partial == null) {
                partial = s;
            }
        }
        return empty != null ? empty : partial;
    }

    @Override
    public String diagnosticDetail() {
        StringBuilder sb = new StringBuilder("存仓 chest=").append(chestPos)
                .append(" 模式=").append(depositModeLabel())
                .append(" phase=").append(session.phase())
                .append(" 容器=").append(lastContainerDesc).append('(').append(lastTileDesc).append(')')
                .append(" 仓格=").append(lastStorageSlots)
                .append(" 空槽=").append(lastFreePlayerSlots).append('/').append(targetFreeSlots)
                .append(" 非空=").append(lastNonEmptyPlayerSlots)
                .append(" attempts=").append(depositAttempts)
                .append(" deposited=").append(depositedCount)
                .append(" 已存=").append(depositedItems)
                .append(" 尝试=").append(attemptedItems)
                .append(" 被拒=").append(rejectedItems)
                .append(" 无空间=").append(noSpaceItems);
        if (!lastSkipSummary.isEmpty()) sb.append(" 跳过=[").append(lastSkipSummary).append(']');
        if (!exitReason.isEmpty()) sb.append(" 原因=").append(exitReason);
        if (!depositContext.isEmpty()) sb.append(" 上下文=").append(depositContext);
        sb.append(" refusedSlots=").append(refusedDestinations)
                .append(" syncWait=").append(syncWaitTicks);
        if (session.phase() == ContainerInteractionSession.Phase.OPENING && barrelItem == null && opener != null) {
            sb.append(' ').append(opener.diagnosticDetail());
        }
        return sb.toString();
    }

    @Override
    public String getStatusText() {
        if (StationRegistry.AE2_WIRELESS_POS.equals(chestPos)) {
            return com.gtnhrts.client.RtsI18n.zhEn("AE2 无线归仓 · 已存 ", "AE2 wireless deposit · Stored ") + depositedCount;
        }
        if (barrelItem != null) {
            String base = com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.offloading",
                    "Offloading overflow items (%d) to Storage @%s", depositedCount, chestPos);
            return currentItemLabel.isEmpty() ? base + " · " + depositModeLabel() : base + " · " + currentItemLabel;
        }
        return session.statusText();
    }

    /** 当前容器会话结束后冻结的实移结果，进行中返回 null。 */
    InteractionResult sessionResult() {
        return session.result();
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (barrelItem != null) {
            NavigationEngine.get().cancel();
            if (hasPendingTransfer()) StationRegistry.get().invalidateStorageSnapshot(chestPos);
            clearReceipt();
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            return;
        }
        HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        session.cancel(mc);
    }
}
