package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.TransferBalance;
import com.gtnhrts.production.execution.ItemMovements;
import com.gtnhrts.interaction.window.BinnieSyncPolicy;
import com.gtnhrts.production.execution.ProductionRecorder;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.world.StorageAccessConfig;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.BackpackStorageBridge;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.compat.FunctionalDrawer;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.GtStorageTank;
import com.gtnhrts.compat.GtItemHolder;
import com.gtnhrts.interaction.window.NativeGuiOpenAttempt;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.production.execution.GtnhToolMatchLogic;
import com.gtnhrts.interaction.IInteractionSession;
import com.gtnhrts.interaction.InteractionFailure;
import com.gtnhrts.interaction.InteractionResult;
import com.gtnhrts.interaction.open.IBlockOpener;
import com.gtnhrts.interaction.session.ContainerInteractionScript;
import com.gtnhrts.interaction.session.ContainerInteractionSession;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.execution.TankContainerFill;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.CursorReturn;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.FluidCarrierChoice;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.FluidStack;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 走向已知的储物箱或储物抽屉（Storage Drawer），通过合法的 {@code windowClick}（箱子）
 * 或 Storage Drawers 官方 {@code BlockClickMessage}（抽屉）提取所需物料，并干净地更新 {@link StationRegistry} 缓存。
 */
public final class StorageFetchAction implements IExecutionStep {
    public static final int MAX_WITHDRAW_PACKETS_PER_VISIT = 256;

    /** 可无头测试的纯 Java 取物发包预算与储物抽屉拾取距离/防死循环策略。 */
    public static final class WithdrawCapPolicy {
        private WithdrawCapPolicy() {}

        public static boolean canSendNextWithdraw(int actionsSentSoFar) {
            return actionsSentSoFar >= 0 && actionsSentSoFar < MAX_WITHDRAW_PACKETS_PER_VISIT;
        }
    }

    /** 可无头测试的纯 Java 箱子工具槽择优策略（过滤彻底不可用工具，并在多把同类工具中优先取用耐久最高的一把）。 */
    public static final class ToolSlotPolicy {
        private ToolSlotPolicy() {}

        /** 在候选工具槽保留分数组中选出得分最高（且 {@code >= 0}）的最佳可用工具槽索引；若无可用槽位则返回 {@code -1}。 */
        public static int selectBestToolSlotIndex(long[] slotRetentionScores) {
            if (slotRetentionScores == null || slotRetentionScores.length == 0) return -1;
            int bestIdx = -1;
            long bestScore = -1L;
            for (int i = 0; i < slotRetentionScores.length; i++) {
                if (slotRetentionScores[i] > bestScore) {
                    bestScore = slotRetentionScores[i];
                    bestIdx = i;
                }
            }
            return bestIdx;
        }
    }

    /**
     * 储物抽屉安全取物距离与零增量死循环防护策略（零 Minecraft 依赖）：
     * <ul>
     *   <li>限制玩家必须真正走到抽屉正前方掉落拾取半径内（水平距离 {@code <= 1.35} 格，对应原版 {@code EntityItem} 自动吸附拾取范围），
     *       杜绝站在 3~4.4 格远处远程发包导致溢出物品掉在地上捡不到（Bug #2）；</li>
     *   <li>未收到增量时只调整站位，不补发。超时停止核对，
     *       绝不清空 {@code remainingToTake} 伪造 {@code Status.DONE} 引发外层作业无限循环重派同一抽屉。</li>
     * </ul>
     */
    public static final class DrawerReachPolicy {
        /** 抽屉正面无阻挡时允许的最大水平拾取半径（1.35 格，确保溢出掉落物被玩家自动吸附拾取）。 */
        public static final double MAX_PICKUP_HORIZ_DIST = 1.35D;
        /** 抽屉正前方一格被方块阻挡时的最大回退水平交互半径。 */
        public static final double MAX_BLOCKED_FALLBACK_HORIZ_DIST = 2.35D;
        /** StorageDrawers 服务端 {@code onBlockClicked} 允许的最大点击距离平方上限。 */
        public static final double MAX_SERVER_CLICK_DIST_SQ = 18.0D;

        /** 校验玩家当前位置是否同时满足服务端抽屉点击距离、垂直落脚层高对齐及正面掉落物自动拾取半径。 */
        public static boolean isWithinDrawerPickupReach(double playerX,
                                                        double playerFeetY,
                                                        double playerZ,
                                                        int drawerX,
                                                        int drawerY,
                                                        int drawerZ,
                                                        int frontOffX,
                                                        int frontOffZ,
                                                        int standY,
                                                        boolean frontStandBlocked) {
            // 1. 满足 StorageDrawers 服务端 TileEntityDrawers.onBlockClicked 的距离上限
            double sdx = playerX - (drawerX + 0.5D);
            double sdy = playerFeetY - (drawerY - 1.0D);
            double sdz = playerZ - (drawerZ + 0.5D);
            if (sdx * sdx + sdy * sdy + sdz * sdz > MAX_SERVER_CLICK_DIST_SQ) {
                return false;
            }
            if (sdx * frontOffX + sdz * frontOffZ <= 0.5D) return false;
            // 2. 垂直高度与抽屉前方地面落脚点对齐（兼容 3~4 格高的多层抽屉墙）
            if (Math.abs(playerFeetY - standY) > 0.6D) {
                return false;
            }
            // 3. 水平距离严格控制在抽屉正面掉落中心 (drawerX + frontOffX + 0.5, drawerZ + frontOffZ + 0.5) 的拾取半径内
            double dropX = drawerX + frontOffX + 0.5D;
            double dropZ = drawerZ + frontOffZ + 0.5D;
            double hdx = playerX - dropX;
            double hdz = playerZ - dropZ;
            double maxHoriz = frontStandBlocked ? MAX_BLOCKED_FALLBACK_HORIZ_DIST : MAX_PICKUP_HORIZ_DIST;
            return (hdx * hdx + hdz * hdz) <= (maxHoriz * maxHoriz);
        }

        enum Aim { CLICK, WALK_TO_FRONT, BLOCKED }

        static Aim aim(boolean hitsSlot, boolean approached) {
            return hitsSlot ? Aim.CLICK : approached ? Aim.BLOCKED : Aim.WALK_TO_FRONT;
        }

        /** 只有需求和空间都达到一整组时才可提取整组。 */
        public static boolean shouldTakeFullStack(boolean isFluid, int itemsNeeded, int maxStack, int freeSpace) {
            int safeMax = Math.max(1, maxStack);
            if (freeSpace < safeMax) {
                return false;
            }
            return itemsNeeded >= safeMax;
        }
    }

    /**
     * [FIX-034 / BUG-034]：不可堆叠（{@code maxStackSize == 1}，如 {@code clayBucketWater@0} / {@code water_bucket}）
     * 或大容量分波次取物的背包余量保护与部分提取成功策略（零 Minecraft 类依赖，同时覆盖储物抽屉、普通箱子与 AE2 终端）：
     * <ul>
     *   <li>提取不可堆叠物品/流体桶时，一旦已成功提取 {@code >= 1} 件且玩家背包剩余空槽触及安全底线
     *       （{@code <= 2} 格，预留给倒水后返还的 {@code clayBucketFired@0} 空桶及机器固体产物），立即干净收尾返回 {@link Status#DONE}；</li>
     *   <li>任何存储容器在已提取 {@code >= 1} 件所需物料（{@code fetchedAnything == true}）后若空间耗尽，
     *       一律视为当前波次部分提取完成（{@link Status#DONE}），交由 {@code ProductionJob} 先行装机倾倒腾空背包后再取下一波，绝不误报 {@link Status#FAILED}！</li>
     * </ul>
     */
    public static final class PartialFetchPolicy {
        /** 提取不可堆叠物品（如满水陶桶/铁桶）时必须保留在玩家主背包中的最低周转空闲槽位数。 */
        public static final int MIN_SPARE_SLOTS_FOR_UNSTACKABLE = 2;

        private PartialFetchPolicy() {}

        /** 判断在已成功取出至少 1 件物料后，当前背包空间是否已触及单波次安全上限而应作为流式部分提取成功（{@code DONE}）先行收尾。 */
        public static boolean shouldFinishAsPartialSuccess(int spaceForPrototype,
                                                           int emptyPlayerSlots,
                                                           int itemMaxStackSize,
                                                           boolean fetchedAnything) {
            if (!fetchedAnything) {
                return false;
            }
            if (spaceForPrototype <= 0) {
                return true;
            }
            return Math.max(1, itemMaxStackSize) <= 1
                    && emptyPlayerSlots <= MIN_SPARE_SLOTS_FOR_UNSTACKABLE;
        }
    }

    /** 先筛出本趟仍缺且可另找来源的物品。是否真的取空还需窗口实测。 */
    public static final class ZeroProgressExhaustionPolicy {
        private ZeroProgressExhaustionPolicy() {}

        static boolean shouldRecheckEmptyChest(int nonEmptySlots, boolean anyFetched, boolean pendingMove,
                                                boolean alreadyChecked, boolean expectedItems) {
            return nonEmptySlots == 0 && !anyFetched && !pendingMove && !alreadyChecked && expectedItems;
        }

        /** 排除背包已满、分批上限和仍在操作中的情况。 */
        public static java.util.Set<ItemKey> collectStorageExhaustedKeys(Map<ItemKey, Integer> remainingToTake,
                                                                         boolean stoppedByInventorySpace,
                                                                         boolean hitWithdrawPacketCap,
                                                                         boolean failed) {
            return collectStorageExhaustedKeys(remainingToTake, stoppedByInventorySpace, hitWithdrawPacketCap, failed, null);
        }

        static java.util.Set<ItemKey> collectStorageExhaustedKeys(Map<ItemKey, Integer> remainingToTake,
                boolean stoppedByInventorySpace, boolean hitWithdrawPacketCap, boolean failed, ItemKey waitingForCarriers) {
            if (failed || stoppedByInventorySpace || hitWithdrawPacketCap
                    || remainingToTake == null || remainingToTake.isEmpty()) {
                return java.util.Collections.emptySet();
            }
            java.util.Set<ItemKey> exhausted = new java.util.LinkedHashSet<>();
            for (Map.Entry<ItemKey, Integer> e : remainingToTake.entrySet()) {
                if (e.getKey() != null && !e.getKey().equals(waitingForCarriers) && e.getValue() != null && e.getValue() > 0) {
                    exhausted.add(e.getKey());
                }
            }
            return exhausted;
        }
    }

    private enum Phase {
        INIT,
        CONTAINER_SESSION,
        AE2_RECOVERING,
        DRAWER_WALK,
        DRAWER_FETCHING,
        BARREL_FETCHING,
        FLUID_DRAWER,
        TANK_WORLD_WALK,
        TANK_WORLD_FETCHING
    }

    private enum OpenMode {
        WALK,
        WIRELESS,
        BACKPACK,
        BOUND
    }

    private BlockPos3 chestPos;
    private BlockPos3 proxyStationPos;
    private boolean usingCraftingStationProxy;
    private boolean proxyUnavailable;
    private int binnieSettleTicks;
    private final Map<ItemKey, Integer> remainingToTake;
    private final Map<ItemKey, Integer> requestedUnits;

    public boolean partlyReceived(ItemKey key) {
        int left = remainingToTake.getOrDefault(key, 0);
        return left > 0 && left < requestedUnits.getOrDefault(key, 0) && !hasPendingTransfer();
    }
    private BlockPos3 nextTargetHint;
    private WalkAndOpenAction walkAction;
    private ContainerInteractionSession containerSession;
    private boolean closeRequested;
    private boolean reopenRequested;
    private ForgeDirection holderSide;
    private NativeGuiOpenAttempt<Container> holderWindow;
    private final java.util.Set<Integer> visitedHolders = new java.util.HashSet<>();
    private Container fetchWindow;
    private int reopenAttempts, tankReselections;
    private TileEntity fillingTank;
    private boolean recheckFilling;
    private boolean recheckedEmptyChest;
    // 普通箱子的精确取料可能要点多次。窗口丢失时以重开后的背包增量核对最后一次移动。
    private ItemKey lastSolidKey;
    private int sourceSlotIndex = -1;

    /** Inventory index, never the window's slot number. Valid only during this withdrawal's receipt. */
    public int sourceSlotIndex() { return lastSolidKey == null ? -1 : sourceSlotIndex; }
    private StorageTransferBalance pendingBalance;
    private CursorReturn correctedPickup;
    private Map<ItemKey, Integer> playerReservations = Map.of();
    private int availableEmptyCount;

    public StorageFetchAction withPlayerReservations(Map<ItemKey, Integer> reservations) {
        playerReservations = reservations == null ? Map.of() : new LinkedHashMap<>(reservations);
        return this;
    }
    private int stockBeforeSolidMove;
    private int demandBeforeSolidMove;
    private int lastSolidMoveSize;
    private boolean reconcileSolidMove;
    private int windowSyncTicks;
    private final TransferBalance.Observation observedMove = new TransferBalance.Observation();

    private final GuiClickDriver clicker = new GuiClickDriver();
    private Phase phase = Phase.INIT;
    private boolean checkedRequestTable;
    private RequestTableFetch requestTable;
    private int syncWaitTicks;
    private int postFetchSettleTicks;
    private boolean fetchedAnything;
    private boolean loggedOpen;
    private boolean recordedOpen, withdrewFromWindow;
    private int drawerCooldownTicks;
    private int drawerClicksDone;
    private int drawerWalkRestarts;
    /** 是否已执行过向储物抽屉正前方紧邻格的精准贴近重寻路。 */
    private boolean drawerRepositionedToExactFront;
    private DrawerWithdrawal pendingWithdrawal;
    private com.gtnhrts.world.RemoteMteGuiProbe.Read drawerRefresh;
    private int drawerMisses;
    private DrawerHand borrowedHand;
    private boolean drawerNotSent, releaseHand;
    private Status afterRestore;
    public boolean drawerNotSent() { return drawerNotSent; }
    public java.util.Set<ItemKey> blockedDrawerKeys() {
        return drawerNotSent ? ZeroProgressExhaustionPolicy.collectStorageExhaustedKeys(
                remainingToTake, false, false, false, null) : java.util.Set.of();
    }
    private int drawerReselections, emptyMoves;
    private FunctionalDrawerAction fluidDrawer;

    static boolean reachedDrawerFront(boolean exact, boolean blocked, BlockPos3 feet, BlockPos3 front) {
        return front.equals(feet) || (!exact || blocked) && feet.y == front.y;
    }

    /** 库存先扣减时继续等背包回包，禁止补点或跨箱重复提取。 */
    enum DrawerReceipt { WAIT, RECEIVED, APPROACH, UNCHANGED, UNCERTAIN }

    static final class DrawerWithdrawal {
        private boolean requestedRefresh;
        final ItemKey key;
        final int inventoryBefore;
        private final int slot, storedBefore, expected;
        private int ticks;
        private boolean changed;
        private boolean approaching;
        private FunctionalDrawer.Transfer transfer;
        private TileEntity source;
        private ItemStack prototype;
        private FunctionalDrawer.RepeatGuard sync;
        private boolean synced;
        private boolean sameSlot;
        private int mostRemoved;
        private int packedBefore;
        private String[] slotsBefore;

        private static int packed(Minecraft mc, ItemKey key) {
            if (mc == null || mc.thePlayer == null || key.isFluid()) return 0;
            int amount = 0;
            for (var bag : BackpackStorageBridge.available(mc.thePlayer, com.gtnhrts.world.BackpackRules.CRAFT)) {
                if (!bag.clientNbtReadable || bag.liveContents == null) continue;
                for (var e : bag.liveContents.entrySet()) if (key.matches(e.getKey())) amount += e.getValue();
            }
            return amount;
        }

        private static String[] snapshot(Minecraft mc) {
            var inv = mc.thePlayer.inventory;
            int n = ProductionInventory.limit(inv.mainInventory);
            var result = new String[n + 1];
            for (int i = 0; i <= n; i++) {
                var st = i == n ? inv.getItemStack() : inv.mainInventory[i];
                result[i] = st == null ? "-" : net.minecraft.item.Item.getIdFromItem(st.getItem())
                        + "@" + st.getItemDamage() + "x" + st.stackSize;
            }
            return result;
        }

        String changes(Minecraft mc) {
            if (slotsBefore == null) return "";
            var after = snapshot(mc);
            var diff = new StringBuilder(" packed=").append(packedBefore).append("→").append(packed(mc, key));
            for (int i = 0; i < Math.min(slotsBefore.length, after.length); i++) {
                if (slotsBefore[i].equals(after[i])) continue;
                diff.append(' ').append(i == after.length - 1 ? "cursor" : "#" + i)
                        .append('=').append(slotsBefore[i]).append("→").append(after[i]);
            }
            return diff.toString();
        }

        // 只用同一抽屉的扣减和可用背包的实物净增配对。原来随身的整摞被收纳，不能重复计数。
        int packedGain(int inventory, int packedNow) {
            long gain = (long) inventory - inventoryBefore + packedNow - packedBefore;
            return sameSlot && !key.isFluid() && gain > 0 && gain == mostRemoved
                    && gain <= Math.max(1, expected) ? (int) gain : 0;
        }

        String facts(int inventory, StorageDrawerBridge.SlotMatch current) {
            return (transfer == null ? "StorageDrawers" : "FunctionalStorage") + " slot=" + slot
                    + " bag=" + inventoryBefore + "→" + inventory + " drawer=" + storedBefore + "→"
                    + (current == null || current.slotIndex != slot ? "?" : current.storedCount)
                    + " maxObservedRemoval=" + mostRemoved + " sameSlot=" + sameSlot
                    + " serverTimeAdvanced=" + synced + " waited=" + ticks;
        }

        boolean approaching() { return approaching; }
        void approachingFront() { approaching = true; }

        static DrawerWithdrawal begin(Minecraft mc, TileEntity tile, ItemKey key, int before,
                                      StorageDrawerBridge.SlotMatch match, int items, int units, boolean exact) {
            boolean functional = FunctionalDrawer.isDrawer(tile);
            var pending = new DrawerWithdrawal(key, before, match.slotIndex, match.storedCount,
                    exact || functional || (items > 1 && !key.isFluid()) ? Math.multiplyExact(items, units) : 0);
            pending.source = tile;
            pending.prototype = match.prototype.copy();
            if (!key.isFluid()) {
                pending.packedBefore = packed(mc, key);
                pending.slotsBefore = snapshot(mc);
            }
            pending.sync = new FunctionalDrawer.RepeatGuard(FunctionalDrawer.serverTick(mc));
            if (functional) {
                var view = FunctionalDrawer.read(tile);
                if (view == null || match.slotIndex < 0 || view.slots().size() <= match.slotIndex) return null;
                var slot = view.slots().get(match.slotIndex);
                if (!slot.matches(match.prototype) || slot.count() != match.storedCount || slot.amount() < items) return null;
                pending.transfer = FunctionalDrawer.Transfer.begin(mc, tile, slot, match.prototype, items);
            }
            return pending;
        }

        DrawerReceipt check(Minecraft mc, TileEntity tile, int inventory, StorageDrawerBridge.SlotMatch current) {
            int gain = inventory - inventoryBefore;
            sameSlot = tile == source && tile != null && !tile.isInvalid() && current != null
                    && current.slotIndex == slot && prototype.isItemEqual(current.prototype)
                    && ItemStack.areItemStackTagsEqual(prototype, current.prototype);
            synced = sync.elapsed(FunctionalDrawer.serverTick(mc));
            if (!sameSlot) changed = true;
            DrawerReceipt result;
            if (transfer != null) {
                if (tile != transfer.tile() || tile.isInvalid()) return DrawerReceipt.UNCERTAIN;
                if (gain == expected && transfer.confirmed(mc, tile)) return DrawerReceipt.RECEIVED;
                if (gain > 0 && gain < expected && ticks >= 4) {
                    int unit = expected / transfer.delta();
                    if (gain % unit == 0 && new FunctionalDrawer.Transfer(tile, transfer.frequency(),
                            transfer.before(), transfer.sample(), transfer.held(), gain / unit).confirmed(mc, tile))
                        return DrawerReceipt.RECEIVED;
                }
                if (sameSlot) observe(gain, current.slotIndex, current.storedCount);
                // 管道会补回抽屉。同一实物已进背包即可结算，不要求同一刻两端数量相等。
                if (!key.isFluid() && gain == expected && ticks >= 4
                        && transfer.matchesInventory(mc, tile, gain)) return DrawerReceipt.RECEIVED;
                result = ++ticks < 80 ? DrawerReceipt.WAIT : DrawerReceipt.UNCERTAIN;
                if (result == DrawerReceipt.UNCERTAIN
                        && !transfer.matchesInventory(mc, tile, gain)) return result;
            } else {
                result = check(inventory, current == null ? -1 : current.slotIndex, current == null ? 0 : current.storedCount);
            }
            return settle(result, gain);
        }

        // 客户端超时不代表服务器已处理点击。至少见到两次后续服务器时间同步再判断无变化。
        private DrawerReceipt settle(DrawerReceipt result, int gain) {
            if (result != DrawerReceipt.UNCERTAIN || key.isFluid() || !sameSlot || gain < 0 || gain > expected)
                return result;
            if (!synced) return ticks < 160 ? DrawerReceipt.WAIT : result;
            if (!changed && gain == 0) return DrawerReceipt.UNCHANGED;
            if (gain > 0 && mostRemoved <= gain) return DrawerReceipt.RECEIVED;
            return result;
        }

        private void observe(int gain, int currentSlot, int currentCount) {
            changed |= gain != 0 || currentSlot != slot || currentCount != storedBefore;
            if (currentSlot == slot) mostRemoved = Math.max(mostRemoved, storedBefore - currentCount);
        }

        DrawerWithdrawal(ItemKey key, int inventoryBefore, int slot, int storedBefore) {
            this(key, inventoryBefore, slot, storedBefore, 0);
        }

        DrawerWithdrawal(ItemKey key, int inventoryBefore, int slot, int storedBefore, int expected) {
            this.key = key;
            this.inventoryBefore = inventoryBefore;
            this.slot = slot;
            this.storedBefore = storedBefore;
            this.expected = expected;
        }

        DrawerReceipt check(int inventory, int currentSlot, int currentCount) {
            int gain = inventory - inventoryBefore;
            if (expected > 0 && gain > expected) return DrawerReceipt.UNCERTAIN;
            if (gain > 0 && gain >= expected) return DrawerReceipt.RECEIVED;
            if (ticks >= 4 && !key.isFluid() && currentSlot == slot
                    && new TransferBalance(expected, gain, storedBefore - currentCount).paired() > 0)
                return DrawerReceipt.RECEIVED;
            // 管道可能在下一 tick 补回抽屉，已看到的扣减必须保留。
            observe(gain, currentSlot, currentCount);
            // No update is not a rejection. Approach once without sending another click.
            if (++ticks == 16 && !changed) return DrawerReceipt.APPROACH;
            return ticks < (approaching ? 100 : 40) ? DrawerReceipt.WAIT : DrawerReceipt.UNCERTAIN;
        }
    }

    private Status walkToTank(Minecraft mc) {
        if (!WalkAndOpenAction.walkToVisibleStand(mc, chestPos, nextTargetHint))
            return unavailable("Cannot path to fluid tank @" + chestPos + " (line-of-sight blocked)");
        phase = Phase.TANK_WORLD_WALK;
        return Status.RUNNING;
    }

    Status unavailable(String reason) {
        storageUnavailable = true;
        failureReason = reason;
        return Status.FAILED;
    }
    private int drawerPendingSyncTicks;
    private int drawerLastInvCount = -1;
    private ItemKey drawerLastKey;
    private int lastLoggedDrawerSlot = -2;
    private int wirelessWaitTicks;
    private int wirelessRetries;
    private int ae2CooldownTicks;
    private int ae2LastInvCount = -1;
    private ItemKey ae2LastKey;
    private int ae2ConfirmTicks;
    private int ae2CursorUnits;
    private boolean ae2Returning;
    private UnifiedStorageBridge.Ae2Transfer ae2Transfer;
    private boolean ae2NoSpace;
    private long ae2PriorRevision;
    private UnifiedStorageBridge.Ae2Snapshot withdrawalBefore;
    private boolean trySingleCarrier;
    private boolean unconfirmed;
    private int ae2ReopensWithoutProgress;
    private int ae2WindowWait;
    private static final int AE2_SYNC_TIMEOUT_TICKS = Ae2SyncWindow.MAX_TICKS;
    private final Ae2WindowCache repository = new Ae2WindowCache();
    private Ae2FluidTransfer ae2Fluid;
    private Ae2FluidTransfer.Recheck fluidRecheck;
    private Object wirelessLink;
    private int lastMoveAmount;
    private int ae2PacketsSent;
    // 仅暂存已对账且尚未写入会话结果的实收量。流体按 mB，物品按件计。
    private final Map<ItemKey, Integer> confirmedWithdrawals = new LinkedHashMap<>();

    private int totalFetchedCount;
    private java.util.function.ObjIntConsumer<ItemKey> solidReceipt;
    private java.util.function.ObjIntConsumer<ItemKey> meltReceipt;
    private java.util.function.Consumer<ItemStack> carrierReceipt;

    public void onCarrierReceipt(java.util.function.Consumer<ItemStack> receipt) {
        carrierReceipt = receipt;
    }

    /** Tool loans and metered fluid carriers have separate receipts. */
    public void onSolidReceipt(java.util.function.ObjIntConsumer<ItemKey> observer) {
        solidReceipt = observer;
        if (observer == null) meltReceipt = null;
    }

    void onMeltReceipt(java.util.function.ObjIntConsumer<ItemKey> observer) {
        meltReceipt = observer;
    }

    private void receivedSolid(ItemKey key, int count) {
        if (count <= 0 || key.isFluid() || key.isSmelteryFluid()) return;
        if (solidReceipt != null) solidReceipt.accept(key, count);
        if (meltReceipt != null) meltReceipt.accept(key, count);
    }
    private int digitalTankWaitTicks;
    private int lastFillingCount;
    private Map<ItemKey, Integer> digitalTankInitialInvCounts;
    private ItemStack tankInput, expectedLargeFill;
    private int worldEmptyBefore, directSurplus;
    private ItemStack worldEmpty;

    int directSurplus() { return directSurplus; }

    // Only a verified single fill from the terminal may exceed the requested volume.
    void settleTankFill(ItemKey key, int amount) {
        int left = remainingUnits(key) - amount;
        if (left < 0 && directFetch && lineTank == null) directSurplus = -left;
        remainingToTake.put(key, Math.max(0, left));
    }
    private int tankInputBefore;
    private boolean returningTankInput;
    private boolean surfaceOnly;

    boolean bypassTankOutput(Container open, boolean occupied) {
        if (!occupied || tankInput != null) return false;
        // Once bypassed, still leave the old item alone after the last click empties the tank.
        if (!surfaceOnly) surfaceOnly = remainingToTake.keySet().stream().anyMatch(key -> key.isFluid()
                && GtTankClick.tank(open, key.getFluidName(), false) != null);
        return surfaceOnly;
    }
    private TankPickup tankPickup;
    private GtTankClick tankClick;
    private ItemKey tankClickKey;

    record TankPickup(ItemKey key, int before, int amount, int cells) {
        boolean matches(int now) { return (long) now - before == amount; }

        // 一叠同种、同装量的已灌装单元。只认整件，按实际取走的件数核销投入的空单元。
        int receivedCells(int now, int left) {
            if (cells <= 0 || amount < cells || amount % cells != 0 || left < 0 || left > cells) return -1;
            int unit = amount / cells;
            int moved = new TransferBalance(amount, (long) now - before, (long) (cells - left) * unit).paired();
            return moved < 0 ? -1 : moved / unit;
        }
    }

    private boolean confirmedWorldFill(Minecraft mc, ItemKey key, int gained) {
        var bag = mc.thePlayer.inventory;
        if (worldEmptyBefore - MachineTransfer.carried(bag, worldEmpty) != 1) return false;
        for (ItemStack stack : ProductionInventory.slots(bag.mainInventory)) {
            if (stack == null || !ItemKeyAdapter.stackMatches(stack, key)) continue;
            var actual = ItemKeyAdapter.getContainedFluid(stack);
            if (actual != null && actual.amount == gained && matchesFilledCarrier(worldEmpty, stack, actual)) return true;
        }
        return false;
    }

    static boolean matchesFilledCarrier(ItemStack empty, ItemStack filled, FluidStack content) {
        if (empty == null || filled == null || filled.stackSize != 1 || content == null) return false;
        var actual = FluidGuiHelper.simulatedDrain(empty, content, false);
        return actual != null && actual.unitMb() == content.amount && ClickPrediction.same(actual.filled(), filled);
    }

    static boolean fitsTankRequest(int cells, int volume, int need) {
        // A single carrier may return surplus after the run. Never take extra full carriers as a side effect.
        return cells > 0 && volume > 0 && need > 0 && (long) (cells - 1) * volume < need;
    }

    // GT 每 tick 灌一件。堆叠还在长时拿取会把服务端追加的单元误报为实收不符。
    static boolean waitForTankBatch(int input, int output, int sent, int stackLimit, int unchanged) {
        return sent > 0 && output < sent && output < stackLimit && unchanged < (input > 0 ? 12 : 3);
    }
    /** [FIX-044]：标记本次取物是否因玩家背包容量/预留空槽触顶而作为部分波次提前收尾（提前收尾时容器内仍有余货，不可标记耗尽）。 */
    private boolean stoppedByInventorySpace;
    private ItemKey waitingForCarriers;
    private boolean storageUnavailable;
    /** [FIX-044]：标记本次取物是否因达到单次访问最大发包预算而提前收尾。 */
    private boolean hitWithdrawPacketCap;
    /** [FIX-040 / FIX-044]：当前目标存储容器内仍需作为「实体物品」保留的净定额（已扣除基地其他存储箱中的匹配实体库存）。 */
    private Map<ItemKey, Integer> reservedSolidItems = java.util.Collections.emptyMap();
    private String failureReason = "";
    private java.util.function.Predicate<ItemStack> cellFilter;
    private java.util.function.Predicate<ItemStack> drainCarrier;

    public StorageFetchAction forDrainCarrier(java.util.function.Predicate<ItemStack> filter) {
        drainCarrier = filter;
        checkedRequestTable = true;
        return this;
    }

    public boolean borrowingCarrier() { return drainCarrier != null; }

    public boolean acceptsCarrier(ItemStack stack) { return drainCarrier != null && drainCarrier.test(stack); }
    private final Map<ItemKey, Integer> portions = new LinkedHashMap<>();
    private int hatchCapacity;
    private final Map<ItemKey, com.gtnhrts.production.execution.FluidDelivery> deliveries = new LinkedHashMap<>();
    private final java.util.Set<ItemKey> ordinaryCells = new java.util.HashSet<>();
    private final Map<ItemKey, ProductionLine.PortBinding> externalInputs = new LinkedHashMap<>();
    private boolean rejectedPortion;
    private int splitRetries;
    private int splitReads;
    private CursorReturn splitReturn;
    private int splitCredit;
    private boolean directFetch;
    private BulkStorageReturn bulk;
    private com.gtnhrts.production.lines.ProductionLine lineTank;
    private TileEntity lineTankHost;

    /** 产线只借用取液操作和回执，不开放普通取料权限。 */
    static StorageFetchAction lineTank(com.gtnhrts.production.lines.ProductionLine line, BlockPos3 source,
                                       TileEntity host, ItemKey key, int amount) {
        var step = direct(source, key, amount);
        step.lineTank = line;
        step.lineTankHost = host;
        step.checkedRequestTable = true;
        return step;
    }

    private boolean readable(Minecraft mc, BlockPos3 feet, ItemKey key) {
        var access = StorageAccessConfig.get();
        if (lineTank == null) return access.isStorageReadable(chestPos, feet, key);
        return key.isFluid() && lineTankHost != null && !lineTankHost.isInvalid()
                && mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z) == lineTankHost
                && UnifiedStorageBridge.isDisposalTank(mc.theWorld, chestPos)
                && lineTank.findOutputPortsFor(key).stream().anyMatch(port -> port.tank && port.pos.equals(chestPos))
                && access.isLinePortPermitted(lineTank, chestPos);
    }

    /** 独立取物的数量是实收上限。生产可以在机器处收回余量，独立取物不允许向上取整。 */
    static StorageFetchAction direct(BlockPos3 source, ItemKey target, int remaining) {
        var visit = new StorageFetchAction(source, Map.of(target, remaining));
        visit.directFetch = true;
        return visit;
    }

    private ItemStack outputCell;

    StorageFetchAction exactOutputCell(ItemStack sample) {
        outputCell = sample == null ? null : sample.copy();
        return this;
    }

    private int receivedStock(Minecraft mc, ItemKey key) {
        return outputCell == null ? countInPlayerMainInv(mc, key)
                : MachineTransfer.carried(mc.thePlayer.inventory, outputCell);
    }

    private StorageDrawerBridge.SlotMatch matchingDrawer(TileEntity tile, ItemKey key) {
        if (outputCell == null) return StorageDrawerBridge.findMatchingSlot(tile, key);
        var matches = StorageDrawerBridge.exactCells(tile, outputCell);
        return matches == null || matches.isEmpty() ? null : matches.get(0);
    }

    int remainingUnits(ItemKey target) {
        return remainingToTake.get(target);
    }

    public boolean hasPendingTransfer() {
        return borrowedHand != null || unconfirmed || requestTable != null && requestTable.hasPendingTransfer()
                || pendingWithdrawal != null || bulk != null || drawerLastKey != null || ae2LastKey != null || ae2Fluid != null
                || fluidDrawer != null && fluidDrawer.pending()
                || lastSolidKey != null || tankClick != null || tankPickup != null || tankInput != null || clicker.hasQueuedOps();
    }

    public java.util.Set<ItemKey> pendingKeys() {
        var keys = new java.util.LinkedHashSet<ItemKey>();
        if (lastSolidKey != null) keys.add(lastSolidKey);
        if (pendingWithdrawal != null) keys.add(pendingWithdrawal.key);
        if (drawerLastKey != null) keys.add(drawerLastKey);
        if (ae2LastKey != null) keys.add(ae2LastKey);
        if (tankClickKey != null) keys.add(tankClickKey);
        if (tankPickup != null) keys.add(tankPickup.key());
        if (ae2Fluid != null) keys.add(ae2Fluid.fluid());
        if (bulk != null) keys.add(bulk.key);
        if (fluidDrawer != null && fluidDrawer.pending()) keys.add(fluidDrawer.fluid());
        if (keys.isEmpty() && hasPendingTransfer())
            remainingToTake.forEach((key, left) -> { if (left > 0) keys.add(key); });
        return keys;
    }

    private boolean stopAfterTransfer;

    public void pauseSplit() {
        stopAfterTransfer = requestingStage >= 0;
        if (borrowedHand != null) releaseHand = true;
        if (phase == Phase.CONTAINER_SESSION && fetchWindow != null && !unconfirmed && !reconcileSolidMove
                && pendingBalance != null && clicker.hasQueuedOps()) pendingBalance.pauseSplit();
    }

    @Override public boolean reconcileRejected(Minecraft mc) {
        if (phase != Phase.CONTAINER_SESSION || pendingBalance == null || lastSolidKey == null
                || unconfirmed || reconcileSolidMove || correctedPickup != null
                || HeadlessContainerHelper.shouldYieldContainerActions(mc)) return false;
        var open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (open == null || open != fetchWindow || mc.theWorld == null) return false;
        var host = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
        var move = pendingBalance;
        var held = mc.thePlayer.inventory.getItemStack();
        if (held != null) {
            // 只接管服务器已经放到光标上的实物。取消原来的拆堆序列，绝不再次去点来源。
            if (lastSolidKey.isFluid() || !move.resyncedSourceClick(open, host, mc.getNetHandler())) return false;
            int keep = move.resyncedQuota(open, host, mc.getNetHandler(), held, 0, lastSolidMoveSize);
            if (keep <= 0 || !permittedStack(lastSolidKey, held)) return false;
            boolean returning = held.stackSize > keep;
            var sample = held.copy();
            correctedPickup = move.recoverOutput(mc, open, host, clicker, keep, 0, returning,
                    () -> move.matches(open, mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z), false)
                            && (!usingCraftingStationProxy || verifyProxy(mc, open) != null)
                            && readable(mc, null, lastSolidKey) && permittedStack(lastSolidKey, sample)
                            && (!returning || StorageAccessConfig.get().isStorageWritable(chestPos, null)),
                    this::finishSplit);
            if (correctedPickup != null) ProductionRecorder.transferStep("FETCH_CURSOR_SYNC", chestPos,
                    lastSolidKey, "cursor=" + held.stackSize + " keep=" + keep + " return=" + (held.stackSize - keep));
            return correctedPickup != null;
        }
        int moved = move.resyncedWithdrawal(open, host, mc.getNetHandler(), mc.thePlayer.inventory);
        if (moved < 0 || splitUnits(moved) != receivedStock(mc, lastSolidKey) - stockBeforeSolidMove) return false;
        clicker.clear();
        ProductionRecorder.transferStep("FETCH_WINDOW_SYNC", chestPos, lastSolidKey,
                "bag=" + stockBeforeSolidMove + " moved=" + moved + " planned=" + lastSolidMoveSize);
        finishSplit(moved);
        if (moved > 0) {
            emptyMoves = 0;
            return true;
        }
        if (++emptyMoves > 2) {
            storageUnavailable = true;
            failureReason = "服务器未交付物品，已重新核对来源和背包";
            closeRequested = true;
        }
        return true;
    }

    @Override
    public CursorReturn recoverCursor(Minecraft mc) {
        if (phase != Phase.CONTAINER_SESSION || fetchWindow == null || unconfirmed || reconcileSolidMove
                || pendingBalance == null || lastSolidKey == null || directFetch) return null;
        var open = HeadlessContainerHelper.getOpenServerContainer(mc);
        var host = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
        var held = mc.thePlayer.inventory.getItemStack();
        var move = pendingBalance;
        if (open == null || open != fetchWindow || host == null || host.isInvalid()
                || usingCraftingStationProxy && verifyProxy(mc, open) == null
                || !readable(mc, null, lastSolidKey) || !permittedStack(lastSolidKey, held)) return null;
        ItemStack sample = held.copy();
        boolean writable = StorageAccessConfig.get().isStorageWritable(chestPos, null);
        return move.recoverCursor(mc, open, host, clicker, false, writable,
                () -> move.matches(open, mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z), false)
                        && (!usingCraftingStationProxy || verifyProxy(mc, open) != null)
                        && readable(mc, null, lastSolidKey) && permittedStack(lastSolidKey, sample)
                        && (!writable || StorageAccessConfig.get().isStorageWritable(chestPos, null)),
                moved -> {
                    if (splitUnits(moved) != receivedStock(mc, lastSolidKey) - stockBeforeSolidMove)
                        throw new ClickReceipts.Hold("归位后原箱和背包数量不符，请核对 " + lastSolidKey.displayName);
                    finishSplit(moved);
                    failureReason = "";
                    if (containerSession != null && containerSession.phase() == ContainerInteractionSession.Phase.FINISHED
                            && fetchWindow != null) {
                        startContainerSession(OpenMode.BOUND, fetchWindow);
                    }
                });
    }

    void bindFetchWindow(Container open) {
        fetchWindow = open;
        syncWaitTicks = 0;
        binnieSettleTicks = 0;
        startContainerSession(OpenMode.BOUND, open);
    }

    private void startContainerSession(OpenMode mode, Container boundWindow) {
        closeRequested = false;
        reopenRequested = false;
        containerSession = new ContainerInteractionSession(
                chestPos,
                new FetchContainerOpener(mode, boundWindow),
                new FetchScript(),
                ContainerInteractionSession.RuntimeBridge.LIVE,
                clicker,
                60,
                140).withCoalescedLocalPhases(true);
        phase = Phase.CONTAINER_SESSION;
    }

    private java.util.List<Slot> verifiedProxySlots;
    private String proxyFailure;

    private java.util.List<Slot> verifyProxy(Minecraft mc, Container open) {
        if (!ChestWindowSync.received(open) || !CompartmentProxyHelper.permitsStation(
                StorageAccessConfig.get(), proxyStationPos, InputOverrideHandler.getPlayerFeet(mc.thePlayer))) return null;
        TileEntity proxy = mc.theWorld.getTileEntity(proxyStationPos.x, proxyStationPos.y, proxyStationPos.z);
        TileEntity box = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
        return CompartmentProxyHelper.extractVerifiedProxyStorageSlots(open, proxy, box);
    }

    private Status fallbackToDirectCompartment(Minecraft mc, String reason) {
        com.gtnhrts.FailureLog.event("合成站未取到物品 @" + proxyStationPos + "，改查组合箱 @" + chestPos + " " + reason);
        GtnhRtsMod.LOG.info("[StorageFetch] Crafting Station proxy @{} unavailable for {} ({}); falling back to direct compartment open",
                proxyStationPos, chestPos, reason);
        proxyUnavailable = true;
        proxyStationPos = null;
        usingCraftingStationProxy = false;
        proxyFailure = null;
        verifiedProxySlots = null;
        fetchWindow = null;
        syncWaitTicks = 0;
        binnieSettleTicks = 0;
        walkAction = WalkAndOpenAction.storage(chestPos,
                com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.storage", "Storage"), nextTargetHint);
        phase = Phase.INIT;
        return Status.RUNNING;
    }

    /** 手动暂停只收尾原窗口中已经拿起的物品。不能开窗、取下一组或代玩家清理光标。 */
    public void finishPausedSplit(Minecraft mc) {
        if (pendingBalance == null || !pendingBalance.pausedSplit() || !clicker.hasQueuedOps()
                || unconfirmed || reconcileSolidMove || !ClickReceipts.dispatching() || ClickReceipts.live().unsettled()
                || HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return;
        Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (open == null || open != fetchWindow || !readable(mc, null, lastSolidKey)
                || usingCraftingStationProxy && verifyProxy(mc, open) == null) return;
        TileEntity host = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
        if (host != null && !host.isInvalid() && pendingBalance.canFinishSplit(open, host, mc.thePlayer.inventory.getItemStack()))
            pendingBalance.dispatch(mc, clicker, false);
    }

    boolean atPacketLimit() { return hitWithdrawPacketCap; }

    int carriersNeeded(int need, int volume) {
        if (need <= 0 || volume <= 0) return 0;
        return directFetch ? need / volume : 1 + (need - 1) / volume;
    }

    private int carriersNeeded(ItemKey key, int need, int volume) {
        return externalInputs.containsKey(key) ? need / volume : carriersNeeded(need, volume);
    }

    /** 目录中的通配目标可能涵盖产线端口禁止取出的具体变体。实际发包前按候选物品复核。 */
    private boolean permittedStack(ItemKey key, ItemStack stack) {
        if (outputCell != null && !ClickPrediction.sameKind(outputCell, stack)) return false;
        if (drainCarrier != null && !drainCarrier.test(stack)) return false;
        if (ToolSet1710.isUnusableForCrafting(stack)) {
            if (ToolSet1710.hasGtWear(stack)) unusableTool = key.displayName;
            return false;
        }
        ItemKey actual = ItemKeyAdapter.fromStack(stack);
        if (actual == null) return false;
        if (key.equals(actual) || StorageAccessConfig.get().isStorageReadable(chestPos, null, actual)) return true;
        readDenied = true;
        return false;
    }

    private String thermalWarning = "";
    private String unusableTool;
    private boolean readDenied;
    private int rejectedAmount, rejectedLimit;

    private boolean rejectPortion(int amount, int limit) {
        rejectedPortion = true;
        rejectedAmount = amount;
        rejectedLimit = limit;
        return false;
    }

    public String skipReason() {
        if (!thermalWarning.isEmpty()) return thermalWarning;
        String where = " @" + chestPos;
        if (stoppedByInventorySpace) return RtsI18n.zhEn("背包空位不足", "Insufficient inventory space") + where;
        if (readDenied) return RtsI18n.zhEn("槽位只读或无取出权限", "Read-only slot or withdrawal not permitted") + where;
        if (unusableTool != null) return unusableTool + RtsI18n.zhEn("耐久或电量不足一次合成", " lacks durability or charge for one craft") + where;
        if (rejectedPortion && directFetch) return RtsI18n.zhEnf(
                "只需再取 %s mB，找到的是 %s mB 整罐，箱内无法分装。可选择整罐数量或从储罐取液",
                "Need %s mB more. The chest has a %s mB container that cannot be split here. Request the whole container or use a tank",
                rejectedLimit, rejectedAmount) + where;
        if (rejectedPortion) return RtsI18n.zhEnf("容器装量 %s mB 与目标端口需求 %s mB 不兼容",
                "Container volume %s mB is incompatible with the requested %s mB at the destination",
                rejectedAmount, rejectedLimit) + where;
        if (!failureReason.isEmpty()) return failureReason + (failureReason.contains(chestPos.toString()) ? "" : where);
        return RtsI18n.zhEn("未找到可取的匹配库存", "No matching stock available") + where;
    }

    /** 检查即将进入背包的实物。退回光标物品仍用原权限规则，防止把危险单元困在手上。 */
    private boolean canCarry(Minecraft mc, ItemStack filled) {
        if (!HotItemSafetyHelper.unsafeCarrier(mc.thePlayer, filled)) return true;
        thermalWarning = HotItemSafetyHelper.carrierWarning(filled) + " @" + chestPos;
        return false;
    }

    private Status thermalFailure() {
        storageUnavailable = !directFetch && requestingStage >= 0 && !hasPendingTransfer();
        // ME 同步结束时已经附上了具体的缺料项。
        if (!failureReason.startsWith(thermalWarning)) failureReason = thermalWarning;
        return Status.FAILED;
    }

    private record DrawerChoice(StorageDrawerBridge.SlotMatch match, int available) {}

    /** 同一流体在不同格可能有不同装量。先排除禁用、超量和预留的实物，再选实际点击的格子。 */
    private DrawerChoice chooseDrawerSlot(Minecraft mc, TileEntity tile, ItemKey key, int need) {
        if (!FunctionalDrawer.isDrawer(tile)) {
            var match = matchingDrawer(tile, key);
            if (match == null || match.storedCount <= 0 || !permittedStack(key, match.prototype)
                    || !fitsPortion(key, match.prototype, need) || !canCarry(mc, match.prototype)) return null;
            int reserved = key.isFluid() ? ProductionJob.FluidContainerReservationPolicy.countMatchingSolidReservation(
                    reservedSolidItems, ItemKeyAdapter.fromStack(match.prototype)) : 0;
            return match.storedCount > reserved ? new DrawerChoice(match, match.storedCount - reserved) : null;
        }
        var view = FunctionalDrawer.read(tile);
        if (view == null) return null;
        var pending = new LinkedHashMap<>(reservedSolidItems);
        DrawerChoice best = null;
        long score = -1;
        for (var slot : view.slots()) {
            ItemStack stack = slot.template();
            if (slot.count() <= 0 || !ItemKeyAdapter.stackMatches(stack, key) || !permittedStack(key, stack)) continue;
            int reserved = key.isFluid() ? ProductionJob.FluidContainerReservationPolicy.consumeMatchingReservation(
                    pending, ItemKeyAdapter.fromStack(stack), slot.count()) : 0;
            if (slot.count() <= reserved || !fitsPortion(key, stack, need) || !canCarry(mc, stack)) continue;
            long rank = key.isFluid() ? ItemKeyAdapter.fluidSupplyScore(stack, need) : 0;
            if (rank <= score) continue;
            score = rank;
            best = new DrawerChoice(new StorageDrawerBridge.SlotMatch(slot.index(), stack, slot.count()),
                    slot.count() - reserved);
        }
        return best;
    }

    public boolean hasFluidRequest() {
        return remainingToTake.keySet().stream().anyMatch(ItemKey::isFluid);
    }

    /** 仓库仅检查批量和物理分仓。回抽能力在机器窗口中再次核实。 */
    public void planFluidPortions(com.gtnhrts.production.recipe.ProductionPlan.PlannedStage stage,
                                  com.gtnhrts.production.execution.MultiblockBatch group) {
        if (stage.station == null || !stage.recipe.isMachineRecipe() && !stage.recipe.isProductionLineRecipe()) return;
        var store = ProductionLineStore.get();
        var line = stage.recipe.isProductionLineRecipe()
                ? store.getAllLines().stream().filter(l -> l.enabled && l.virtualStationMachineId().equals(stage.recipe.machineId))
                        .findFirst().orElse(null)
                : store.findSingleMachineProxy(stage.station.pos);
        hatchCapacity = stage.station.inputFluidVolume(0);
        boolean bounded = com.gtnhrts.production.execution.ActiveMachineRun.hasSolidBatchLimit(stage);
        for (var entry : stage.consumedInputs.entrySet()) {
            ItemKey key = entry.getKey();
            if (!key.isFluid() || entry.getValue() <= 0) continue;
            var external = line == null ? null : line.findBestInputPortFor(key);
            if (external != null) {
                externalInputs.put(key, external);
                continue;
            }
            // 有固体限产的共用总线可以整罐供液。取液时也不要按各仓配额把大罐拆成几趟。
            int portion = group == null || bounded && group.canShareFeed(key)
                    ? entry.getValue() : group.portion(key);
            if (group == null && line == null && com.gtnhrts.production.execution.FluidDelivery.controlledInput(stage, key))
                ordinaryCells.add(key);
            if (!bounded || portion < entry.getValue()) portions.put(key, Math.min(portion, entry.getValue()));
            if (portion >= entry.getValue() || group != null && group.canShareFeed(key)) {
                deliveries.put(key, com.gtnhrts.production.execution.FluidDelivery.forInput(stage, key.getFluidName()));
            }
        }
    }

    boolean fitsPortion(ItemKey key, ItemStack stack, int need) {
        if (!key.isFluid() || (!directFetch && !portions.containsKey(key) && !externalInputs.containsKey(key))) return true;
        FluidStack liquid = ItemKeyAdapter.getContainedFluid(stack);
        if (liquid == null || liquid.amount <= 0) return false;
        if (directFetch) return liquid.amount <= need || rejectPortion(liquid.amount, need);
        var external = externalInputs.get(key);
        if (external != null) {
            if (liquid.amount <= need && (!external.tank || ItemKeyAdapter.isPartialFluidContainer(stack))) return true;
            return rejectPortion(liquid.amount, need);
        }
        int limit = Math.min(need, portions.get(key));
        int click = hatchCapacity > 0 ? Math.min(liquid.amount, hatchCapacity) : liquid.amount;
        // 可拆装的罐按仓室一次能接收的量算，余液仍在原罐中。现场另按实时空位、限产和回抽能力复核。
        if (ItemKeyAdapter.isBulkFluidCarrier(stack) && click <= limit) return true;
        var delivery = deliveries.get(key);
        if (delivery != null && ordinaryCells.contains(key) && click > need
                && ItemKeyAdapter.isPartialFluidContainer(stack)
                && ItemKeyAdapter.canSupplyMachineFluid(stack)
                && (click == liquid.amount || ItemKeyAdapter.isBulkFluidCarrier(stack))) return true;
        if (delivery != null && ordinaryCells.contains(key) && !ItemKeyAdapter.isBulkFluidCarrier(stack)
                && liquid.amount == click && delivery.ordinaryTail(need, click)) return true;
        if (delivery != null ? delivery.withinBatch(need, click) : click > 0 && click <= limit && portions.get(key) % click == 0)
            return true;
        return rejectPortion(liquid.amount, limit);
    }

    static int carrierAllowance(long inventoryRevision, long priorRevision, long observed, int held) {
        if (held <= 0) return Integer.MAX_VALUE;
        if (inventoryRevision <= priorRevision || observed <= held) return 0;
        return (int) Math.min(Integer.MAX_VALUE, observed - held);
    }

    private boolean enoughCarriers(UnifiedStorageBridge.Ae2Snapshot snapshot, ItemStack stack, int requested) {
        if (reservedSolidItems.isEmpty()) return true;
        int held = ProductionJob.FluidContainerReservationPolicy.countMatchingSolidReservation(
                reservedSolidItems, ItemKeyAdapter.fromStack(stack));
        if (held <= 0) return true;
        long observed = 0;
        for (var row : snapshot.entries()) {
            if (row.count > 0 && stack.isItemEqual(row.template) && ItemStack.areItemStackTagsEqual(stack, row.template))
                observed += row.count;
        }
        int free = carrierAllowance(snapshot.inventoryRevision(), ae2PriorRevision, observed, held);
        if (free > 0 && free < requested) trySingleCarrier = true;
        return free >= requested;
    }

    /** SHIFT_CLICK 需要一整组的余量，单件包则必须能从光标安全放到主背包。 */
    private boolean ae2Destination(Container open, ItemStack stack, ItemKey key, int need, boolean fullStack,
                                   UnifiedStorageBridge.Ae2Snapshot snapshot) {
        if (!permittedStack(key, stack)) return false;
        FluidStack liquid = key.isFluid() ? ItemKeyAdapter.getContainedFluid(stack) : null;
        int units = key.isFluid() ? (liquid == null ? 0 : liquid.amount) : 1;
        if (units <= 0) return false;
        boolean whole = fullStack && (long) stack.getMaxStackSize() * units <= need;
        if (key.isFluid() && !enoughCarriers(snapshot, stack, whole ? stack.getMaxStackSize() : 1)) return false;
        if (whole) return true;
        if (GuiClickDriver.cursorDestination(open, stack) != null) return true;
        ae2NoSpace = true;
        return false;
    }

    /** 余液整理只允许逐件取出已核对装量的真实物品，不能走请求合成或抽屉整组提取。 */
    public StorageFetchAction forCellReturn(java.util.function.Predicate<ItemStack> filter) {
        this.cellFilter = filter;
        this.checkedRequestTable = true;
        return this;
    }

    public StorageFetchAction(BlockPos3 chestPos, Map<ItemKey, Integer> neededItems) {
        this(chestPos, neededItems, null);
    }

    public StorageFetchAction(BlockPos3 chestPos, Map<ItemKey, Integer> neededItems, BlockPos3 nextTargetHint) {
        this.chestPos = chestPos;
        this.remainingToTake = new LinkedHashMap<>(neededItems);
        this.requestedUnits = new LinkedHashMap<>(neededItems);
        this.nextTargetHint = nextTargetHint;
        this.walkAction = WalkAndOpenAction.storage(chestPos,
                com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.storage", "Storage"),
                nextTargetHint);
    }

    public void describePlannedWithdrawal() {
        com.gtnhrts.world.WorkshopObservations.get().watchStorage(chestPos);
        String detail = com.gtnhrts.client.ObservationText.storage(chestPos);
        remainingToTake.forEach((key, amount) -> {
            if (amount > 0) ItemMovements.record(ItemMovements.Status.PLANNED, ItemMovements.Action.FETCH,
                    key, amount, ItemMovements.at(chestPos, -1), ItemMovements.bag(-1), detail);
        });
    }

    public BlockPos3 getChestPos() {
        return chestPos;
    }

    public BlockPos3 getNextTargetHint() {
        return nextTargetHint;
    }

    /**
     * 注入周边箱子仍需保留的实体固体物品定额（FIX-040），使箱子取通用流体时优先抽取可变容量通用流体单元（UFC）并跳过受保护的实体满单元。
     */
    public StorageFetchAction withReservedSolidItems(Map<ItemKey, Integer> reservedSolidItems) {
        this.reservedSolidItems = reservedSolidItems != null ? reservedSolidItems : java.util.Collections.emptyMap();
        return this;
    }

    public void setNextTargetHint(BlockPos3 nextTargetHint) {
        this.nextTargetHint = nextTargetHint;
        this.walkAction.setNextTargetHint(nextTargetHint);
    }

    public StorageFetchAction withNextTargetHint(BlockPos3 hint) {
        setNextTargetHint(hint);
        return this;
    }

    public int getTotalFetchedCount() {
        return totalFetchedCount;
    }

    private int requestingStage = -1;
    // Keep the original wave size while the player changes the bag or the window closes.
    private Map<ItemKey, Integer> loadRequirements;
    public void setLoadRequirements(Map<ItemKey, Integer> required) {
        loadRequirements = new java.util.LinkedHashMap<>(required);
    }
    public Map<ItemKey, Integer> loadRequirements() { return loadRequirements; }

    public StorageFetchAction forStage(int index) {
        requestingStage = index;
        return this;
    }

    public int getRequestingStage() { return requestingStage; }

    public String requestedMaterial() {
        for (var entry : remainingToTake.entrySet()) {
            if (entry.getValue() > 0) return com.gtnhrts.production.execution.TaskReport.amount(entry.getKey(), entry.getValue());
        }
        return "";
    }
    public boolean stoppedByInventorySpace() { return stoppedByInventorySpace; }

    public boolean canTryOtherStorage() {
        return (drawerNotSent || storageUnavailable) && !hasPendingTransfer();
    }

    private Status unknown(String reason) {
        if (!unconfirmed) ItemMovements.record(ItemMovements.Status.UNKNOWN, ItemMovements.Action.FETCH,
                pendingWithdrawal != null ? pendingWithdrawal.key : lastSolidKey != null ? lastSolidKey : ae2LastKey,
                0, ItemMovements.at(chestPos, pendingWithdrawal == null ? sourceSlotIndex() : pendingWithdrawal.slot),
                ItemMovements.bag(-1), reason);
        unconfirmed = true;
        if (pendingBalance == null && ae2Fluid == null && tankClick == null && tankInput == null
                && tankPickup == null && drawerLastKey == null && pendingWithdrawal == null)
            StationRegistry.get().invalidateStorageSnapshot(chestPos);
        storageUnavailable = false;
        failureReason = reason + " @" + chestPos;
        if (ClickReceipts.dispatching()) throw new ClickReceipts.Hold(failureReason);
        return Status.FAILED;
    }

    // 没走到、权限不足、没有合适容器等都不是库存为零的证据。
    private final java.util.Set<ItemKey> absent = new java.util.LinkedHashSet<>();

    public java.util.Set<ItemKey> getStorageExhaustedKeys() {
        if (drawerNotSent || storageUnavailable || stopAfterTransfer || !failureReason.isEmpty()) return java.util.Set.of();
        var empty = new java.util.LinkedHashSet<>(remainingCandidates());
        empty.retainAll(absent);
        return empty;
    }

    private java.util.Set<ItemKey> remainingCandidates() {
        return ZeroProgressExhaustionPolicy.collectStorageExhaustedKeys(remainingToTake, stoppedByInventorySpace,
                hitWithdrawPacketCap, stopAfterTransfer || hasPendingTransfer(), waitingForCarriers);
    }

    public enum VisitOutcome { DONE, PARTIAL, EMPTY, DEFERRED, WAIT_SPACE, WAIT_CARRIER, BATCH_LIMIT, INTERRUPTED }

    /** 本趟的结果，与整单成功或失败分开。 */
    public VisitOutcome visitOutcome() {
        if (hasPendingTransfer()) return VisitOutcome.INTERRUPTED;
        if (remainingToTake.values().stream().noneMatch(n -> n > 0)) return VisitOutcome.DONE;
        if (stoppedByInventorySpace) return VisitOutcome.WAIT_SPACE;
        if (waitingForCarriers != null) return VisitOutcome.WAIT_CARRIER;
        if (hitWithdrawPacketCap) return VisitOutcome.BATCH_LIMIT;
        if (stopAfterTransfer) return VisitOutcome.INTERRUPTED;
        if (totalFetchedCount > 0) return VisitOutcome.PARTIAL;
        return deferredKeys().isEmpty() && !getStorageExhaustedKeys().isEmpty()
                ? VisitOutcome.EMPTY : VisitOutcome.DEFERRED;
    }

    public String visitDetail(VisitOutcome outcome) {
        if (outcome == VisitOutcome.DONE) return null;
        String why = switch (outcome) {
            case WAIT_CARRIER -> "等待装液容器";
            case BATCH_LIMIT -> "本趟取料已达上限";
            case EMPTY -> "已同步的箱内没有所需物品";
            case INTERRUPTED -> "取料中断，保留本趟进度";
            default -> skipReason();
        };
        return why + " 还需=" + remainingToTake.entrySet().stream()
                .filter(e -> e.getValue() > 0).limit(6)
                .map(e -> e.getKey().canonicalKey() + "×" + e.getValue() + (e.getKey().isFluid() ? "mB" : ""))
                .collect(java.util.stream.Collectors.joining(","));
    }

    public java.util.Set<ItemKey> deferredKeys() {
        var deferred = new java.util.LinkedHashSet<>(remainingCandidates());
        deferred.removeAll(getStorageExhaustedKeys());
        return deferred;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (correctedPickup != null) {
            if (correctedPickup.tick(mc)) {
                correctedPickup = null;
                emptyMoves = 0;
            }
            return Status.RUNNING;
        }
        if (drawerRefresh != null) {
            if (pendingWithdrawal != null && receivedStock(mc, pendingWithdrawal.key) <= pendingWithdrawal.inventoryBefore
                    && drawerRefresh.pending(mc, null)) return Status.RUNNING;
            drawerRefresh.cancel();
            drawerRefresh = null;
        }
        if (borrowedHand != null && pendingWithdrawal == null && bulk == null) {
            if (!borrowedHand.ready(mc, releaseHand)) return Status.RUNNING;
            if (releaseHand) {
                borrowedHand = null;
                releaseHand = false;
                if (afterRestore != null) return afterRestore;
            }
        }
        // The next visit must use the live stage deficit, even if this visit borrowed a hand.
        if (stopAfterTransfer && phase != Phase.CONTAINER_SESSION && !hasPendingTransfer()) return Status.DONE;
        Status result = tickFetch(mc);
        if (borrowedHand != null && result != Status.RUNNING && pendingWithdrawal == null && !unconfirmed) {
            afterRestore = result;
            releaseHand = true;
            return Status.RUNNING;
        }
        return result;
    }

    private Status tickFetch(Minecraft mc) {
        if (unconfirmed) return Status.FAILED;
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }
        if (fluidRecheck != null) return fluidRecheck.tick(mc);
        if (StationRegistry.AE2_WIRELESS_POS.equals(chestPos)) {
            Object selected = UnifiedStorageBridge.wirelessLinkIdentity(
                    UnifiedStorageBridge.findLinkedWirelessTerminalStack(mc.thePlayer));
            if (selected == null || (wirelessLink != null && !wirelessLink.equals(selected))) {
                StationRegistry.get().invalidateAe2Snapshot(chestPos);
                if (hasPendingTransfer()) return unknown("无线终端连接已变化，取物结果待核对");
                return unavailable("无线终端已移除或切换网络，请重新巡查");
            }
            wirelessLink = selected;
        }
        BlockPos3 feet = directFetch ? InputOverrideHandler.getPlayerFeet(mc.thePlayer) : null;
        for (Map.Entry<ItemKey, Integer> request : remainingToTake.entrySet()) {
            if (request.getValue() > 0 && !readable(mc, feet, request.getKey())) {
                if (tankClick != null || ae2Fluid != null || fluidDrawer != null && fluidDrawer.pending())
                    return unknown(RtsI18n.zhEn("流体取料中权限已变化，请核对容器", "Fluid access changed. Check the container"));
                readDenied = true;
                failureReason = skipReason() + " · " + request.getKey().displayName;
                if (requestTable == null && !hasPendingTransfer()) return unavailable(failureReason);
                return Status.FAILED;
            }
        }

        if (bulk != null && pendingWithdrawal == null && drawerLastKey == null) {
            if (!canReturnHere(mc)) return unknown("原仓不再允许退回余量");
            int net = bulk.tick(mc, clicker);
            if (net == 0) return Status.RUNNING;
            var key = bulk.key;
            int source = bulk.sourceSlot();
            bulk = null;
            creditPickup(Source.BULK, key, net, net, source);
            if (releaseHand) return Status.RUNNING;
            if (stopAfterTransfer) return Status.DONE;
        }

        if (!checkedRequestTable && phase == Phase.INIT) {
            checkedRequestTable = true;
            try {
                requestTable = RequestTableFetch.find(mc, chestPos, remainingToTake, nextTargetHint);
            } catch (java.io.IOException ex) {
                failureReason = "LP " + ex.getMessage();
                return Status.FAILED;
            }
        }
        if (requestTable != null) {
            Status status = requestTable.tick(mc);
            int received = requestTable.received();
            if (received > 0) {
                totalFetchedCount += received;
                fetchedAnything = true;
                StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
            }
            stoppedByInventorySpace = requestTable.full();
            // 已经取到部分材料时先送去加工；零进度满包走 ProductionJob 的归仓重试。
            if (stoppedByInventorySpace && RequestTableBatch.partialSuccess(totalFetchedCount, requestingStage)) return Status.DONE;
            if (status == Status.FAILED) failureReason = requestTable.failure();
            return status;
        }

        switch (phase) {
            case INIT: {
                if (StationRegistry.AE2_WIRELESS_POS.equals(chestPos)) {
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    wirelessWaitTicks = 0;
                    wirelessRetries = 0;
                    startContainerSession(OpenMode.WIRELESS, null);
                    return Status.RUNNING;
                }
                if (BackpackStorageBridge.isVirtualBackpackPos(chestPos)) {
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    wirelessWaitTicks = 0;
                    wirelessRetries = 0;
                    startContainerSession(OpenMode.BACKPACK, null);
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
                if (cellFilter != null && (UnifiedStorageBridge.isJabbaBarrel(te)
                        || StorageDrawerBridge.isDrawerTile(te) || FunctionalDrawer.isFluidDrawer(te)
                        || UnifiedStorageBridge.isStandaloneFluidTank(te)
                        || UnifiedStorageBridge.isGtDigitalTank(te))) return Status.DONE;
                if (recheckFilling) {
                    if (te != fillingTank || te == null || te.isInvalid()) return unknown("灌装时原储罐已更换");
                    startContainerSession(OpenMode.WALK, null);
                    return Status.RUNNING;
                }
                if (reconcileSolidMove) {
                    // 这里只能重开原箱核对。坐标已变为抽屉、桶或独立储罐时不能改走别的取物动作。
                    if (pendingBalance == null || !pendingBalance.matches(fetchWindow, te, true))
                        return unknown("重开取料时原仓库已更换");
                    if (holderSide == null) {
                        startContainerSession(OpenMode.WALK, null);
                        return Status.RUNNING;
                    }
                }
                int side = reconcileSolidMove ? holderSide.ordinal()
                        : StationRegistry.get().findHolderSide(chestPos, remainingToTake, visitedHolders);
                if (side >= 0) {
                    holderSide = ForgeDirection.getOrientation(side);
                    holderWindow = new NativeGuiOpenAttempt<>((gui, window) -> GtItemHolder.matches(window, te, holderSide));
                    walkAction = WalkAndOpenAction.forCover(chestPos, holderSide, holderWindow);
                    startContainerSession(OpenMode.WALK, null);
                } else if (holderWindow != null || StationRegistry.get().requiresItemHolderWindow(chestPos)) {
                    // 排队期间或窗口重开前，目标板可能已被拆除、清空或禁用。
                    return Status.DONE;
                } else if (UnifiedStorageBridge.isJabbaBarrel(te)) {
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    phase = Phase.BARREL_FETCHING;
                } else if (StorageDrawerBridge.isDrawerTile(te)) {
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    // 严格按抽屉正面掉落拾取半径判定是否已到位；未到位则直接导航至抽屉正前方落脚格
                    if (isWithinDrawerReach(mc, te)) {
                        phase = Phase.DRAWER_FETCHING;
                    } else {
                        dispatchWalkToDrawerFront(mc, te);
                        phase = Phase.DRAWER_WALK;
                    }
                } else if (FunctionalDrawer.isFluidDrawer(te)) {
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    phase = Phase.FLUID_DRAWER;
                } else if (UnifiedStorageBridge.isStandaloneFluidTank(te)) {
                    // [FIX-069]：铁桶鼓（TileEntityDrum）与 BC 储罐（TileTank）无 GUI 容器，直接走世界右键手持空容器取液通道！
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    if (InputOverrideHandler.findReachableBlockHit(mc, chestPos) != null) {
                        phase = Phase.TANK_WORLD_FETCHING;
                    } else {
                        return walkToTank(mc);
                    }
                } else {
                    if (!proxyUnavailable && holderSide == null && cellFilter == null && lineTank == null
                            && StationRegistry.isBinnieCompartmentTile(te)) {
                        BlockPos3 proxy = CompartmentProxyHelper.findProxyCraftingStation(
                                mc, chestPos, te, InputOverrideHandler.getPlayerFeet(mc.thePlayer));
                        if (proxy != null) {
                            proxyStationPos = proxy;
                            usingCraftingStationProxy = true;
                            walkAction = WalkAndOpenAction.storage(proxy,
                                    RtsI18n.zhEn("从合成站取物", "Withdraw via Crafting Station"),
                                    nextTargetHint);
                            GtnhRtsMod.LOG.info("[StorageFetch] Using adjacent Crafting Station @{} as proxy for Binnie compartment @{}",
                                    proxy, chestPos);
                        } else {
                            proxyStationPos = null;
                            usingCraftingStationProxy = false;
                        }
                    } else {
                        proxyStationPos = null;
                        usingCraftingStationProxy = false;
                    }
                    startContainerSession(OpenMode.WALK, null);
                }
                return Status.RUNNING;
            }

            case AE2_RECOVERING: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                return resumeInterruptedTerminal(ae2LastKey == null ? 0 : countInPlayerMainInv(mc, ae2LastKey),
                        open == null && mc.thePlayer.inventory.getItemStack() == null);
            }

            case CONTAINER_SESSION: {
                return tickContainerSession(mc);
            }

            case DRAWER_WALK: {
                TileEntity te = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
                if (isWithinDrawerReach(mc, te)) {
                    NavigationEngine.get().cancel();
                    phase = Phase.DRAWER_FETCHING;
                    return Status.RUNNING;
                }
                NavigationEngine.State bst = NavigationEngine.get().getState();
                if (bst == NavigationEngine.State.IDLE) {
                    if (++drawerWalkRestarts > 2) return unavailable("前往抽屉的寻路反复中断 @" + chestPos);
                    dispatchWalkToDrawerFront(mc, te);
                    return Status.RUNNING;
                }
                if (bst == NavigationEngine.State.ARRIVED) {
                    // 首次寻路到达后若仍超出抽屉正面拾取半径，执行一次向抽屉正前方落脚格的精准微调；仍不可达则报错终止
                    if (!drawerRepositionedToExactFront) {
                        drawerRepositionedToExactFront = true;
                        dispatchWalkToDrawerFront(mc, te);
                        return Status.RUNNING;
                    }
                    if (FunctionalDrawer.isDrawer(te)) return drawerSkipped(StorageDrawerBridge.TakeResult.MISS);
                    return unavailable("抽屉正面没有可拾取物品的站位 @" + chestPos);
                }
                if (bst == NavigationEngine.State.FAILED) {
                    return unavailable("无法到达抽屉 @" + chestPos + " · " + NavigationEngine.get().getLastFailureReason());
                }
                return Status.RUNNING;
            }

            case DRAWER_FETCHING: {
                TileEntity te = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
                // 先核对上次点击。位移、区块卸载或抽屉被拆除时，也不能跳过确认直接换箱。
                if (pendingWithdrawal != null) {
                    ItemKey key = pendingWithdrawal.key;
                    int inventory = receivedStock(mc, key);
                    var current = matchingDrawer(te, key);
                    DrawerReceipt receipt = pendingWithdrawal.check(mc, te, inventory, current);
                    int packed = 0;
                    if (inventory <= pendingWithdrawal.inventoryBefore && pendingWithdrawal.mostRemoved > 0
                            && (pendingWithdrawal.ticks == 4 || receipt == DrawerReceipt.UNCERTAIN)
                            && bulk == null && outputCell == null && !key.isFluid()
                            && receipt != DrawerReceipt.RECEIVED) {
                        packed = pendingWithdrawal.packedGain(inventory, DrawerWithdrawal.packed(mc, key));
                        if (packed > 0) {
                            ProductionRecorder.transferStep("DRAWER_PACKED", chestPos, key, pendingWithdrawal.changes(mc));
                            receipt = DrawerReceipt.RECEIVED;
                        }
                    }
                    if (receipt == DrawerReceipt.UNCERTAIN && !pendingWithdrawal.requestedRefresh
                            && pendingWithdrawal.mostRemoved > 0 && inventory <= pendingWithdrawal.inventoryBefore) {
                        pendingWithdrawal.requestedRefresh = true;
                        drawerRefresh = com.gtnhrts.world.RemoteMteGuiProbe.Read.forInventory(mc);
                        if (drawerRefresh != null) return Status.RUNNING;
                    }
                    if (receipt == DrawerReceipt.WAIT) return Status.RUNNING;
                    if (receipt == DrawerReceipt.APPROACH) {
                        if (!drawerRepositionedToExactFront && current != null
                                && !computeExactDrawerFrontStandPos(mc, te, chestPos).equals(InputOverrideHandler.getPlayerFeet(mc.thePlayer))) {
                            pendingWithdrawal.approachingFront();
                            drawerRepositionedToExactFront = true;
                            dispatchWalkToDrawerFront(mc, te);
                        }
                        return Status.RUNNING;
                    }
                    if (pendingWithdrawal.approaching) NavigationEngine.get().cancel();
                    ProductionRecorder.transferStep("DRAWER_" + receipt, chestPos, key,
                            pendingWithdrawal.facts(inventory, current) + " needBefore=" + remainingUnits(key)
                            + " retries=" + drawerMisses
                            + (receipt == DrawerReceipt.UNCERTAIN ? pendingWithdrawal.changes(mc) : ""));
                    if (receipt == DrawerReceipt.UNCHANGED) {
                        pendingWithdrawal = null;
                        bulk = null;
                        if (stopAfterTransfer) return Status.DONE;
                        if (++drawerMisses > 1) return unavailable("重新点击后抽屉和背包均无变化 " + key.displayName + " @" + chestPos);
                        StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
                        // 仍在原格，直接用本次核对后的库存重选，不留一刻无回执的空档。
                        if (releaseHand && !borrowedHand.empty(mc)) return Status.RUNNING;
                        releaseHand = false;
                    } else {
                        if (receipt == DrawerReceipt.UNCERTAIN)
                            return unknown("抽屉取料待核对 " + key.displayName + " 背包=" + pendingWithdrawal.inventoryBefore
                                    + "→" + inventory + " 抽屉=" + pendingWithdrawal.storedBefore + "→"
                                    + (current == null || current.slotIndex != pendingWithdrawal.slot ? "?" : current.storedCount)
                                    + " 还需=" + remainingUnits(key));
                        drawerMisses = 0;
                    int gained = packed > 0 ? packed : inventory - pendingWithdrawal.inventoryBefore;
                        if (bulk != null && bulk.needsReturn(gained)) {
                            pendingWithdrawal = null;
                            return Status.RUNNING;
                        }
                        bulk = null;
                        if ((directFetch || !key.isFluid()) && gained > remainingToTake.getOrDefault(key, 0))
                            return unknown("抽屉实收超出请求，请核对 " + key.displayName);
                        int drawerSlot = pendingWithdrawal.slot;
                        pendingWithdrawal = null;
                        creditPickup(Source.DRAWER, key, gained, gained, drawerSlot);
                        if (stopAfterTransfer && !releaseHand) return Status.DONE;
                        if (releaseHand) {
                            if (!stopAfterTransfer && borrowedHand.empty(mc) && remainingUnits(key) > 0) releaseHand = false;
                            return Status.RUNNING;
                        }
                    }
                }

                if (drawerCooldownTicks > 0) {
                    drawerCooldownTicks--;
                    return Status.RUNNING;
                }
                if (!StorageDrawerBridge.isDrawerTile(te)) {
                    StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
                    return Status.DONE;
                }
                if (!isWithinDrawerReach(mc, te) && remainingToTake.values().stream().anyMatch(n -> n > 0)) {
                    dispatchWalkToDrawerFront(mc, te);
                    phase = Phase.DRAWER_WALK;
                    return Status.RUNNING;
                }

                if (!WithdrawCapPolicy.canSendNextWithdraw(drawerClicksDone)) {
                    hitWithdrawPacketCap = true;
                    StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
                    return Status.DONE;
                }

                // 查找当前储物抽屉中存在的下一个待提取 ItemKey
                for (Map.Entry<ItemKey, Integer> req : remainingToTake.entrySet()) {
                    int need = req.getValue();
                    if (need <= 0) continue;
                    ItemKey key = req.getKey();
                    var choice = chooseDrawerSlot(mc, te, key, need);
                    if (choice == null) continue;
                    var match = choice.match();
                    // 重试也从实时库存重新选格、瞄准并计算缺口。
                    var aim = DrawerReachPolicy.aim(StorageDrawerBridge.canAimTake(mc, chestPos, te, match.slotIndex),
                            drawerRepositionedToExactFront);
                    if (aim != DrawerReachPolicy.Aim.CLICK) {
                        if (aim == DrawerReachPolicy.Aim.BLOCKED)
                            return drawerSkipped(StorageDrawerBridge.TakeResult.MISS);
                        drawerRepositionedToExactFront = true;
                        dispatchWalkToDrawerFront(mc, te);
                        phase = Phase.DRAWER_WALK;
                        return Status.RUNNING;
                    }
                    int unreservedDrawerCount = choice.available();

                    int freeSpace = countPlayerMainInvSpaceFor(mc, match.prototype);
                    int maxStack = Math.max(1, match.prototype.getMaxStackSize());
                    int emptySlots = ProductionInventory.freeSlots(mc);
                    // [FIX-034]：不可堆叠陶桶/流体桶或大容量分波次提取触及背包预留空槽底线时，干净收尾先行装机倾倒
                    if (!directFetch && PartialFetchPolicy.shouldFinishAsPartialSuccess(freeSpace, emptySlots, maxStack, fetchedAnything)) {
                        stoppedByInventorySpace = true;
                        StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
                        GtnhRtsMod.LOG.info("[StorageFetch] Partial wave complete from Drawer@{} (fetched={}, emptySlots={}, maxStack={}) -> streaming to machine",
                                chestPos, totalFetchedCount, emptySlots, maxStack);
                        return Status.DONE;
                    }
                    if (freeSpace <= 0) {
                        stoppedByInventorySpace = true;
                        failureReason = "Player inventory full while fetching " + key.displayName + " from Drawer @" + chestPos;
                        return Status.FAILED;
                    }
                    int itemsNeeded;
                    int units = 1;
                    if (key.isFluid()) {
                        net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(match.prototype);
                        units = (fs != null && fs.amount > 0) ? fs.amount : 1000;
                        itemsNeeded = Math.min(unreservedDrawerCount, carriersNeeded(key, need, units));
                    } else {
                        itemsNeeded = Math.min(unreservedDrawerCount, need);
                    }

                    // 由纯逻辑策略统一裁决本次点击是否使用潜行整组提取（确保背包剩余容量足以吃下整组）
                    boolean takeFullStack = DrawerReachPolicy.shouldTakeFullStack(
                            key.isFluid(), itemsNeeded, maxStack, freeSpace);

                    if (itemsNeeded <= 0) continue;
                    int inventory = receivedStock(mc, key);
                    int available = Math.min(match.storedCount, maxStack);
                    if (outputCell == null && drainCarrier == null && !takeFullStack && available <= unreservedDrawerCount && canReturnHere(mc))
                        bulk = BulkStorageReturn.plan(mc, chestPos, te, match.slotIndex, key, match.prototype,
                                itemsNeeded, available, freeSpace);
                    takeFullStack |= bulk != null;
                    var pending = DrawerWithdrawal.begin(mc, te, key, inventory, match, takeFullStack ? available : 1,
                            units, directFetch || bulk != null);
                    if (pending == null) {
                        bulk = null;
                        StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
                        if (++drawerReselections <= 3) return Status.RUNNING;
                        return fetchedAnything ? Status.DONE : unavailable(RtsI18n.zhEn(
                                "抽屉库存持续变化", "Drawer stock keeps changing") + " @" + chestPos);
                    }
                    drawerReselections = 0;
                    var click = StorageDrawerBridge.sendTakeClick(mc, chestPos, te, match.slotIndex, takeFullStack);
                    ProductionRecorder.transferStep("DRAWER_" + click, chestPos, key,
                            (pending.transfer == null ? "StorageDrawers" : "FunctionalStorage") + " slot=" + match.slotIndex
                                    + " bagBefore=" + inventory + " stored=" + match.storedCount + " need=" + need
                                    + " requested=" + (takeFullStack ? available : 1) + " unit=" + units
                                    + " returnExcess=" + (bulk != null));
                    if (click != StorageDrawerBridge.TakeResult.SENT) {
                        bulk = null;
                        if (click == StorageDrawerBridge.TakeResult.NO_HAND && borrowedHand == null
                                && FunctionalDrawer.isDrawer(te)) {
                            borrowedHand = DrawerHand.borrow(mc, match.prototype);
                            if (borrowedHand != null) return Status.RUNNING;
                        }
                        if (click == StorageDrawerBridge.TakeResult.UNKNOWN)
                            return unknown("抽屉点击未确认，请核对 " + key.displayName);
                        if (click == StorageDrawerBridge.TakeResult.MISS && !drawerRepositionedToExactFront) {
                            drawerRepositionedToExactFront = true;
                            dispatchWalkToDrawerFront(mc, te);
                            phase = Phase.DRAWER_WALK;
                            return Status.RUNNING;
                        }
                        return drawerSkipped(click);
                    }
                    pendingWithdrawal = pending;
                    releaseHand = borrowedHand != null;
                    drawerClicksDone++;
                    drawerCooldownTicks = 0; // pendingWithdrawal 已等待背包实收，到账即可继续。
                    if (!loggedOpen || match.slotIndex != lastLoggedDrawerSlot) {
                        loggedOpen = true;
                        lastLoggedDrawerSlot = match.slotIndex;
                        GtnhRtsMod.LOG.info("[StorageFetch] Withdrawing from Storage Drawer@{} slot={} item={} need={} takeStack={}",
                                chestPos, match.slotIndex, key.displayName, need, takeFullStack);
                    }
                    return Status.RUNNING;
                }

                // 当前抽屉中的所有待取物料均已拿齐！
                StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
                if (!fetchedAnything && !thermalWarning.isEmpty()) return thermalFailure();
                return Status.DONE;
            }

            case BARREL_FETCHING:
                return tickBarrel(mc);

            case FLUID_DRAWER: {
                if (fluidDrawer != null) {
                    Status result = fluidDrawer.tick(mc);
                    if (result == Status.RUNNING) return result;
                    if (result == Status.FAILED) return unavailable(fluidDrawer.failure());
                    ItemKey fluid = fluidDrawer.fluid();
                    remainingToTake.put(fluid, Math.max(0, remainingUnits(fluid) - fluidDrawer.amount()));
                    recordReceipt(fluid, fluidDrawer.amount());
                    totalFetchedCount += 1 + (fluidDrawer.amount() - 1) / 1000;
                    fetchedAnything = true;
                    fluidDrawer = null;
                    return Status.RUNNING;
                }
                if (requestedMaterial().isEmpty()) return Status.DONE;
                if (!WithdrawCapPolicy.canSendNextWithdraw(drawerClicksDone)) {
                    hitWithdrawPacketCap = true;
                    return Status.DONE;
                }
                var tile = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
                var tanks = FunctionalDrawer.tanks(tile);
                if (tanks == null || tanks.creative()) return unavailable(RtsI18n.zhEn("无法核实流体抽屉的可取数量",
                        "Cannot verify available fluid in drawer") + " @" + chestPos);
                for (var request : remainingToTake.entrySet()) {
                    ItemKey key = request.getKey();
                    int need = request.getValue();
                    if (need <= 0 || !key.isFluid()) continue;
                    fluidDrawer = FunctionalDrawerAction.fill(mc, chestPos, tile, clicker, tanks, key, Math.min(need, portions.getOrDefault(key, need)), playerReservations,
                            stack -> (directFetch || fitsPortion(key, stack, need)) && canCarry(mc, stack));
                    if (fluidDrawer != null) {
                        if (!WithdrawCapPolicy.canSendNextWithdraw(drawerClicksDone + fluidDrawer.activationCount() - 1)) {
                            fluidDrawer = null;
                            hitWithdrawPacketCap = true;
                            return Status.DONE;
                        }
                        drawerClicksDone += fluidDrawer.activationCount();
                        return Status.RUNNING;
                    }
                }
                StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
                if (!fetchedAnything && !thermalWarning.isEmpty()) return thermalFailure();
                return fetchedAnything ? Status.DONE : unavailable(RtsI18n.zhEn("流体抽屉没有匹配的可取液体或兼容空容器",
                        "No matching fluid or compatible empty container for drawer") + " @" + chestPos);
            }

            case TANK_WORLD_WALK: {
                if (InputOverrideHandler.findReachableBlockHit(mc, chestPos) != null) {
                    NavigationEngine.get().cancel();
                    phase = Phase.TANK_WORLD_FETCHING;
                    return Status.RUNNING;
                }
                NavigationEngine.State bst = NavigationEngine.get().getState();
                if (bst == NavigationEngine.State.ARRIVED) {
                    return unavailable("Arrived near fluid tank @" + chestPos + " but line-of-sight blocked");
                }
                if (bst == NavigationEngine.State.FAILED) {
                    return unavailable("Cannot path to fluid tank @" + chestPos + ": "
                            + NavigationEngine.get().getLastFailureReason());
                }
                return Status.RUNNING;
            }

            case TANK_WORLD_FETCHING: {
                if (drawerCooldownTicks > 0) {
                    drawerCooldownTicks--;
                    return Status.RUNNING;
                }
                // 右键已经发出时，区块卸载、弹窗或储罐消失不能当作拒绝回执。
                if (drawerLastKey != null && drawerLastInvCount >= 0) {
                    int nowCount = receivedStock(mc, drawerLastKey);
                    int gained = Math.max(0, nowCount - drawerLastInvCount);
                    if (gained > 0) {
                        int prevNeed = remainingToTake.getOrDefault(drawerLastKey, 0);
                        if (worldEmpty != null && !confirmedWorldFill(mc, drawerLastKey, gained)) {
                            if (++drawerPendingSyncTicks < 40) return Status.RUNNING;
                            return unknown("储罐实收与容器不符，请核对 " + drawerLastKey.displayName);
                        }
                        if (directFetch && gained > prevNeed) return unknown("储罐实收超出手动取量");
                        worldEmpty = null;
                        settleTankFill(drawerLastKey, gained);
                        recordReceipt(drawerLastKey, gained);
                        totalFetchedCount += 1 + (gained - 1) / 1000;
                        drawerPendingSyncTicks = 0;
                        fetchedAnything = true;
                        drawerLastKey = null;
                        drawerLastInvCount = -1;
                    } else {
                        drawerPendingSyncTicks++;
                        if (drawerPendingSyncTicks < 40) {
                            return Status.RUNNING;
                        }
                        return unknown("储罐取液未确认，请核对容器和液位 " + drawerLastKey.displayName);
                    }
                }
                TileEntity te = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
                if (HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    if (!HeadlessContainerHelper.isPlayerOwnedWindow(mc)) HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return unavailable("储罐打开了界面，无法用当前容器取液 @" + chestPos);
                }
                if (!UnifiedStorageBridge.isStandaloneFluidTank(te) || requestedMaterial().isEmpty()) {
                    StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
                    return Status.DONE;
                }
                InputOverrideHandler.AimHit aim =
                        InputOverrideHandler.findReachableBlockHit(mc, chestPos);
                if (aim == null) return walkToTank(mc);
                net.minecraftforge.fluids.FluidStack tankFs =
                        UnifiedStorageBridge.readStandaloneFluidTank(te);
                for (Map.Entry<ItemKey, Integer> req : remainingToTake.entrySet()) {
                    int need = req.getValue();
                    ItemKey key = req.getKey();
                    if (need <= 0 || key == null || !key.isFluid()) continue;
                    if (tankFs == null || tankFs.getFluid() == null || tankFs.amount <= 0
                            || !tankFs.getFluid().getName().equalsIgnoreCase(key.getFluidName())) {
                        continue;
                    }
                    var source = TankContainerFill.Source.of(te);
                    boolean column = source == TankContainerFill.Source.COLUMN;
                    int emptySlot = findEmptyFluidContainerPlayerInvSlot(mc, tankFs, need, column);
                    if (emptySlot < 0) {
                        // 保留未取得的数量。ProductionJob 会把这个来源标为本轮不可取，并检查其它库存。
                        StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
                        if (fetchedAnything) return Status.DONE;
                        if (!thermalWarning.isEmpty()) return thermalFailure();
                        storageUnavailable = true;
                        failureReason = RtsI18n.zhEn(column ? "没有可安全灌装的空容器，请检查背包空间与防护"
                                : "此独立储罐无法确认大型单元右键取液，请使用匹配的桶或通用单元",
                                column ? "No safe empty container. Check space and protection"
                                        : "Large cell extraction is unverified for this tank. Use a compatible bucket or universal cell") + " @" + chestPos;
                        return Status.FAILED;
                    }
                    ItemStack emptySample = mc.thePlayer.inventory.mainInventory[emptySlot];
                    if (emptySample != null && emptySample.stackSize > 1 && ProductionInventory.freeSlots(mc) <= 0) {
                        stoppedByInventorySpace = true;
                        if (!fetchedAnything) {
                            failureReason = "Player inventory full while fetching " + key.displayName + " from tank @" + chestPos;
                            return Status.FAILED;
                        }
                        StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
                        return Status.DONE;
                    }
                    if (emptySlot >= 9) {
                        HeadlessContainerHelper.swapMainInventoryToHotbar(mc, emptySlot, 8);
                        drawerCooldownTicks = 2;
                        return Status.RUNNING;
                    }
                    if (mc.thePlayer.inventory.currentItem != emptySlot) {
                        mc.thePlayer.inventory.currentItem = emptySlot;
                        mc.playerController.updateController();
                    }
                    drawerLastKey = key;
                    drawerLastInvCount = receivedStock(mc, key);
                    HeadlessContainerHelper.markAutoNonGuiInteraction(800L);
                    boolean large = source.allowsLargeCell(emptySample);
                    worldEmpty = large ? emptySample.copy() : null;
                    if (large) worldEmptyBefore = MachineTransfer.carried(mc.thePlayer.inventory, worldEmpty);
                    boolean sneak = large || TankContainerFill.check(emptySample, tankFs, true) == TankContainerFill.SNEAK;
                    InputOverrideHandler.rightClickBlockWithSneak(mc, emptySample, chestPos.x, chestPos.y,
                            chestPos.z, aim.hit.sideHit, aim.hit.hitVec, sneak);
                    drawerCooldownTicks = 3;
                    return Status.RUNNING;
                }
                StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
                return Status.DONE;
            }
        }
        return Status.RUNNING;
    }

    private void retryWithdrawal(Minecraft mc, Container open, TileEntity host) {
        if (ClickReceipts.live().unsettled()) return;
        var held = mc.thePlayer.inventory.getItemStack();
        if (splitReturn != null) {
            if (!splitReturn.tick(mc)) return;
            splitReturn = null;
        } else {
            splitCredit = pendingBalance.withdrawalPrefix(open, host, held);
            if (splitCredit < 0 && held == null) {
                int arrived = pendingBalance.landedSplit(open, host);
                int actual = receivedStock(mc, lastSolidKey) - stockBeforeSolidMove;
                var balance = new TransferBalance(lastMoveAmount, actual, arrived < 0 ? -1 : splitUnits(arrived));
                int samples = observedMove.observe(balance);
                if (balance.paired() >= 0 && samples >= (arrived == 0 ? 40 : 3)) splitCredit = arrived;
            }
            if (splitCredit < 0) {
                if (++splitReads < 40) return;
                throw new ClickReceipts.Hold("拆分 " + lastSolidKey.displayName + " 需 " + lastMoveAmount
                        + "，背包净增 " + (receivedStock(mc, lastSolidKey) - stockBeforeSolidMove)
                        + "，光标 " + MachineTransfer.count(held, pendingBalance.sample()) + " @" + chestPos);
            }
            if (held != null) {
                if (!canReturnHere(mc)) throw new ClickReceipts.Hold("原仓不允许退回余量 @" + chestPos);
                Slot origin = pendingBalance.returnSlot(held);
                if (origin == null) {
                    if (++splitReads <= 3) return;
                    throw new ClickReceipts.Hold("原仓无法放回拆堆余量 @" + chestPos);
                }
                splitReturn = new CursorReturn(mc, open, 0, origin,
                        () -> canReturnHere(mc) && readable(mc, null, lastSolidKey)
                                && pendingBalance.matches(open, mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z), false),
                        () -> {}).verifyBalance(() -> receivedStock(mc, lastSolidKey) - stockBeforeSolidMove >= splitUnits(splitCredit));
                return;
            }
        }
        int actual = receivedStock(mc, lastSolidKey) - stockBeforeSolidMove;
        clicker.clear();
        splitReads = 0;
        ItemKey key = lastSolidKey;
        finishSplit(splitCredit, actual);
        if (remainingUnits(key) < demandBeforeSolidMove) splitRetries = 0;
        else if (++splitRetries > 3) {
            if (requestingStage < 0) throw new ClickReceipts.Hold("取物落点连续变化，已退回原槽 @" + chestPos);
            failureReason = "取物落点连续变化，已退回原槽 @" + chestPos;
            storageUnavailable = true;
            closeRequested = true;
        }
    }

    private Status tickContainerSession(Minecraft mc) {
        if (containerSession.tick(mc) != IInteractionSession.State.FINISHED) {
            return Status.RUNNING;
        }
        InteractionResult res = containerSession.result();
        if (usingCraftingStationProxy && !fetchedAnything && !hasPendingTransfer() && !reconcileSolidMove
                && mc.thePlayer.inventory.getItemStack() == null && !HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                && (proxyFailure != null && res != null && res.isOk()
                    || containerSession.window() == null && res != null && res.failure() != null
                    && !res.failure().requiresManualCheck())) {
            return fallbackToDirectCompartment(mc, proxyFailure != null ? proxyFailure : res.detail());
        }
        if (res != null && res.isOk()) {
            if (reopenRequested) {
                reopenRequested = false;
                fetchWindow = null;
                syncWaitTicks = windowSyncTicks = postFetchSettleTicks = 0;
                walkAction = WalkAndOpenAction.storage(chestPos,
                        com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.storage", "Storage"), nextTargetHint);
                phase = Phase.INIT;
                return Status.RUNNING;
            }
            if (holderSide != null && failureReason.isEmpty() && !stoppedByInventorySpace) {
                visitedHolders.add(holderSide.ordinal());
                if (StationRegistry.get().findHolderSide(chestPos, remainingToTake, visitedHolders) >= 0) {
                    syncWaitTicks = postFetchSettleTicks = 0;
                    phase = Phase.INIT;
                    return Status.RUNNING;
                }
            }
            if (!fetchedAnything && !thermalWarning.isEmpty() && (failureReason.isEmpty() || storageUnavailable))
                return thermalFailure();
            return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
        }
        if (unconfirmed) {
            if (ClickReceipts.dispatching()) throw new ClickReceipts.Hold(failureReason);
            return Status.FAILED;
        }
        InteractionFailure code = res != null && res.failure() != null ? res.failure() : InteractionFailure.INTERNAL_ERROR;
        String detail = res != null && !res.detail().isEmpty() ? res.detail() : failureReason;
        Container liveOpen = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (containerSession.window() != null && (code == InteractionFailure.WINDOW_CHANGED
                || (code == InteractionFailure.RECEIPT_UNCERTAIN && (liveOpen == null || liveOpen != fetchWindow)))) {
            return handleContainerWindowLoss(mc, liveOpen);
        }
        if (code == InteractionFailure.RECEIPT_UNCERTAIN) {
            throw new ClickReceipts.Hold(detail.isEmpty() ? failureReason : detail);
        }
        if (code == InteractionFailure.APPROACH_UNREACHABLE
                && !fetchedAnything && !reconcileSolidMove && lastSolidKey == null) {
            return unavailable(detail);
        }
        if (containerSession.window() == null
                && UnifiedStorageBridge.isAe2TerminalOrChest(mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z))) {
            storageUnavailable = true;
            if (walkAction != null) walkAction.cancel(mc);
        }
        if (!detail.isEmpty()) failureReason = detail;
        return Status.FAILED;
    }

    public boolean tryAcceptBeforeWindowLoss(Minecraft mc) {
        if (fetchWindow == null || phase != Phase.CONTAINER_SESSION || unconfirmed
                || HeadlessContainerHelper.getOpenServerContainer(mc) != null
                || mc.thePlayer.inventory.getItemStack() != null) return false;
        var receipts = ClickReceipts.live();
        if (receipts.unsettled() && (!receipts.owns(fetchWindow)
                || !receipts.allAcceptedOnSameConnection(mc.getNetHandler()))) return false;
        if (lastSolidKey != null && pendingBalance != null) {
            int moved = pendingBalance.afterClose(mc, false);
            if (moved < 0 || splitUnits(moved) != receivedStock(mc, lastSolidKey) - stockBeforeSolidMove)
                return false;
            clicker.clear();
            finishSplit(moved);
            if (moved > 0) reopenAttempts = 0;
            return true;
        }
        if (tankClick != null) {
            int gained = tankClick.afterClose(mc);
            if (gained <= 0 && tankClick.hasSentFluidClick()) return false;
            if (gained > 0) creditTankClick(gained);
            tankClick = null;
            tankClickKey = null;
        } else if (ae2Fluid != null) {
            int amount = ae2Fluid.afterClose(mc);
            if (amount < 0) return false;
            if (amount > 0) creditNetworkFluid(amount);
            ae2Fluid = null;
        } else if (tankPickup != null && receipts.unsettled()
                && tankPickup.matches(countInPlayerMainInv(mc, tankPickup.key()))) {
            if (tankInput != null && tankPickup.cells() > tankInput.stackSize) return false;
            creditTankPickup();
        } else if (tankInput == null && tankPickup == null && ae2LastKey == null) return false;
        clicker.clear();
        return true;
    }

    private void creditTankPickup() {
        recordWithdrawal(tankPickup.key(), tankPickup.amount());
        totalFetchedCount += tankPickup.cells();
        fetchedAnything = true;
        settleTankFill(tankPickup.key(), tankPickup.amount());
        expectedLargeFill = null;
        if (tankInput != null) {
            tankInput.stackSize -= tankPickup.cells();
            tankInputBefore -= tankPickup.cells();
            if (tankInput.stackSize == 0) tankInput = null;
        }
        tankPickup = null;
        digitalTankWaitTicks = reopenAttempts = tankReselections = 0;
    }

    private void creditNetworkFluid(int amount) {
        ItemKey key = ae2Fluid.fluid();
        creditPickup(Source.AE2, key, amount, amount, sourceSlotIndex());
    }

    private void creditTankClick(int gained) {
        recordWithdrawal(tankClickKey, gained);
        fetchedAnything = true;
        totalFetchedCount += tankClick.cellCount();
        settleTankFill(tankClickKey, gained);
        reopenAttempts = tankReselections = 0;
    }

    private Status handleContainerWindowLoss(Minecraft mc, Container open) {
        if (open == null) tryAcceptBeforeWindowLoss(mc);
        if (!hasPendingTransfer() && remainingToTake.values().stream().noneMatch(n -> n > 0)) return Status.DONE;
        if (ae2Fluid != null && ++ae2ConfirmTicks < AE2_SYNC_TIMEOUT_TICKS) return Status.RUNNING;
        if (ae2Fluid != null) return unknown(RtsI18n.zhEn("ME 流体取料中窗口已变化，请核对容器",
                "ME window changed during withdrawal. Check the container"));
        boolean canReopen = open == null && reopenAttempts < 2 && mc.thePlayer.inventory.getItemStack() == null
                && !HeadlessContainerHelper.isPlayerOwnedWindow(mc);
        if (tankClick != null && tankClick.hasSentFluidClick() && ++digitalTankWaitTicks < 60) return Status.RUNNING;
        if (tankClick != null || (tankPickup != null || tankInput != null) && !canReopen)
            return unknown("储罐操作中窗口改变，请核对容器");
        recheckFilling = tankPickup != null || tankInput != null;
        if (ae2LastKey != null || UnifiedStorageBridge.isAe2MonitorableContainer(fetchWindow)) {
            phase = Phase.AE2_RECOVERING;
            return resumeInterruptedTerminal(ae2LastKey == null ? 0 : countInPlayerMainInv(mc, ae2LastKey),
                    open == null && mc.thePlayer.inventory.getItemStack() == null);
        }
        if (canReopen && !ClickReceipts.live().unsettled()) {
            tankClick = null;
            tankClickKey = null;
            digitalTankWaitTicks = 0;
            reconcileSolidMove = lastSolidKey != null;
            windowSyncTicks = 0;
            observedMove.reset();
            reopenAttempts++;
            binnieSettleTicks = 0;
            proxyStationPos = null;
            usingCraftingStationProxy = false;
            verifiedProxySlots = null;
            clicker.clear();
            syncWaitTicks = 0;
            walkAction = WalkAndOpenAction.storage(chestPos,
                    com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.storage", "Storage"), nextTargetHint);
            phase = Phase.INIT;
            GtnhRtsMod.LOG.info("[StorageFetch] Reopening storage {} after window loss ({}/2)",
                    chestPos, reopenAttempts);
            return Status.RUNNING;
        }
        if (hasPendingTransfer()) return unknown("仓储物品尚未核对，窗口已更换");
        failureReason = "Storage GUI closed unexpectedly";
        return Status.FAILED;
    }

    /** 统一处理四类容器开窗：实体走位开窗、AE2 无线终端、随身/穿戴虚拟背包、以及已绑定窗口（测试/恢复）。 */
    private final class FetchContainerOpener implements IBlockOpener {
        private final OpenMode mode;
        private final Container boundWindow;
        private final WalkAndOpenOpener walkOpener;
        private Container opened;
        private boolean immediate;
        private InteractionFailure failCode;
        private String failDetail = "";

        FetchContainerOpener(OpenMode mode, Container boundWindow) {
            this.mode = mode;
            this.boundWindow = boundWindow;
            this.walkOpener = mode == OpenMode.WALK ? WalkAndOpenOpener.of(walkAction) : null;
        }

        @Override
        public Status tick(Minecraft mc) {
            switch (mode) {
                case BOUND -> {
                    opened = boundWindow;
                    immediate = true;
                    return Status.OPENED;
                }
                case WIRELESS -> {
                    Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                    if (UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                        opened = open;
                        ae2CooldownTicks = 2;
                        return Status.OPENED;
                    }
                    if (wirelessWaitTicks > 0) {
                        wirelessWaitTicks--;
                        return Status.RUNNING;
                    }
                    if (wirelessRetries >= 6) {
                        StationRegistry.get().invalidateAe2Snapshot(chestPos);
                        storageUnavailable = true;
                        HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
                        HeadlessContainerHelper.closeServerContainerSafely(mc);
                        failCode = InteractionFailure.OPEN_TIMEOUT;
                        failDetail = "Failed to open AE2 Wireless Terminal (check power/range/link)";
                        return Status.FAILED;
                    }
                    int res = UnifiedStorageBridge.tryOpenPlayerWirelessTerminal(mc);
                    if (res == UnifiedStorageBridge.WIRELESS_WAIT_SYNC) return Status.RUNNING;
                    if (res < 0) {
                        storageUnavailable = true;
                        failCode = InteractionFailure.OPEN_TIMEOUT;
                        failDetail = "Missing linked AE2 Wireless Terminal in inventory";
                        return Status.FAILED;
                    }
                    if (res > 0) {
                        HeadlessContainerHelper.markAutoContainerOpenRequested();
                    }
                    wirelessRetries++;
                    wirelessWaitTicks = (res == 0) ? 3 : 12;
                    return Status.RUNNING;
                }
                case BACKPACK -> {
                    Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                    if (open != null) {
                        opened = open;
                        return Status.OPENED;
                    }
                    if (wirelessWaitTicks > 0) {
                        wirelessWaitTicks--;
                        return Status.RUNNING;
                    }
                    if (wirelessRetries >= 6) {
                        StationRegistry.get().invalidateBackpack(chestPos);
                        storageUnavailable = true;
                        HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
                        HeadlessContainerHelper.closeServerContainerSafely(mc);
                        failCode = InteractionFailure.OPEN_TIMEOUT;
                        failDetail = "Failed to open carried/worn backpack @" + chestPos;
                        return Status.FAILED;
                    }
                    BlockPos3 actual = BackpackStorageBridge.prepareForOpen(mc, chestPos);
                    if (!actual.equals(chestPos)) {
                        StationRegistry.get().invalidateBackpack(chestPos);
                        chestPos = actual;
                        StationRegistry.get().refreshVirtualCarriedBackpacks(mc.thePlayer);
                        wirelessWaitTicks = 3;
                        return Status.RUNNING;
                    }
                    int res = BackpackStorageBridge.tryOpenVirtualBackpack(mc, chestPos);
                    if (res < 0) {
                        StationRegistry.get().invalidateBackpack(chestPos);
                        StationRegistry.get().refreshVirtualCarriedBackpacks(mc.thePlayer);
                        storageUnavailable = true;
                        failCode = InteractionFailure.OPEN_TIMEOUT;
                        failDetail = "Carried/worn backpack no longer present @" + chestPos;
                        return Status.FAILED;
                    }
                    if (res > 0) {
                        HeadlessContainerHelper.markAutoContainerOpenRequested();
                    }
                    wirelessRetries++;
                    wirelessWaitTicks = (res == 0) ? 3 : 10;
                    return Status.RUNNING;
                }
                case WALK -> {
                    Status st = walkOpener.tick(mc);
                    if (st == Status.RUNNING) return Status.RUNNING;
                    if (st == Status.FAILED) {
                        failCode = walkOpener.failure();
                        failDetail = walkOpener.failureDetail();
                        return Status.FAILED;
                    }
                    opened = HeadlessContainerHelper.getOpenServerContainer(mc);
                    return Status.OPENED;
                }
            }
            return Status.FAILED;
        }

        @Override public Container openedContainer(Minecraft mc) { return opened; }
        @Override public InteractionFailure failure() { return failCode; }
        @Override public String failureDetail() { return failDetail; }
        @Override public boolean openedImmediately() { return immediate; }
        @Override public String statusText() { return walkOpener != null ? walkOpener.statusText() : ""; }
        @Override public void cancel(Minecraft mc) { if (walkOpener != null) walkOpener.cancel(mc); }
    }

    /** 容器取料业务脚本：交由 {@link ContainerInteractionSession} 统一处理开窗、同步、回执屏障与安全关窗。 */
    private final class FetchScript implements ContainerInteractionScript {
        private OpeningInventory opening;

        @Override
        public boolean isTargetStillValid(Minecraft mc, Container window) {
            if (opening == null) return true;
            var live = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
            return usingCraftingStationProxy ? opening.matches(live) : opening.matchesWindow(window, live);
        }

        @Override
        public void onWindowReady(Minecraft mc, Container open, GuiClickDriver clicks) {
            fetchWindow = open;
            if (!WorldStation.isZeroWalkVirtualStorage(chestPos))
                opening = OpeningInventory.capture(mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z), chestPos);
            recordedOpen = withdrewFromWindow = false;
            binnieSettleTicks = 0;
            verifiedProxySlots = null;
            proxyFailure = null;
            syncWaitTicks = 0;
        }

        @Override
        public boolean hasPendingTransfer() {
            return StorageFetchAction.this.hasPendingTransfer();
        }

        @Override
        public ClickDispatch handlePendingClicks(Minecraft mc, Container open, GuiClickDriver clicks) {
            if (usingCraftingStationProxy && !closeRequested) {
                if (!ChestWindowSync.received(open) && ++syncWaitTicks < 40) return ClickDispatch.CONSUMED;
                verifiedProxySlots = verifyProxy(mc, open);
                if (verifiedProxySlots == null) {
                    proxyFailure = "合成站与组合箱的连接、权限或同步状态已变化，请核对取料";
                    if (hasPendingTransfer() || reconcileSolidMove || clicks.hasQueuedOps()) {
                        unknown(proxyFailure);
                        return ClickDispatch.FAILED;
                    }
                    closeRequested = true;
                    return ClickDispatch.UNHANDLED;
                }
            }
            if (pendingBalance != null) {
                TileEntity host = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
                if (!pendingBalance.matches(open, host, reconcileSolidMove) || host != null && host.isInvalid()
                        || UnifiedStorageBridge.isAe2MonitorableContainer(open)
                        || UnifiedStorageBridge.isGtDigitalTank(host)) {
                    StationRegistry.get().invalidateStorageSnapshot(chestPos);
                    unknown("取料未决时仓储已变化");
                    return ClickDispatch.FAILED;
                }
                if (clicks.inputDrift() || pendingBalance.blockedTarget(mc.thePlayer.inventory.getItemStack())) {
                    clicks.cancelInputForRetry();
                    retryWithdrawal(mc, open, host);
                    return ClickDispatch.CONSUMED;
                }
                if (pendingBalance.pausedSplit()) {
                    ItemStack cursor = mc.thePlayer.inventory.getItemStack();
                    if (clicks.hasQueuedOps() && cursor == null) {
                        // 玩家在原窗口已经放下了整组，不再发送原计划中的右键和归还点击。
                        clicks.clear();
                        reconcileSolidMove = true;
                        windowSyncTicks = 0;
                        observedMove.reset();
                    } else if (cursor != null && (!clicks.hasQueuedOps()
                            || !pendingBalance.canFinishSplit(open, host, cursor))) {
                        unknown("暂停后取料槽位或光标变化，请核对 " + lastSolidKey.displayName);
                        return ClickDispatch.FAILED;
                    }
                }
            }
            if (UnifiedStorageBridge.isAe2MonitorableContainer(open) && !repository.matches(mc, open, chestPos)) {
                StationRegistry.get().invalidateAe2Snapshot(chestPos);
                if (StorageFetchAction.this.hasPendingTransfer()) {
                    unknown("AE2 窗口或网络已变化，请核对上次取料");
                    return ClickDispatch.FAILED;
                }
                HeadlessContainerHelper.requestPlayerHandoff(mc);
                failureReason = "AE2 打开的终端与目标不符 @" + chestPos;
                return ClickDispatch.FAILED;
            }
            if (holderWindow != null && (!holderWindow.accepted(open)
                    || !GtItemHolder.matches(open, mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z), holderSide))) {
                failureReason = "槽位扩展窗口与目标机器或朝向不符 @" + chestPos;
                return ClickDispatch.FAILED;
            }
            if (tankClick != null) {
                if (!readable(mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer), tankClickKey)) {
                    unknown("储罐已不可读取，请核对容器");
                    return ClickDispatch.FAILED;
                }
                int gained = tankClick.advance(mc, open,
                        mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z), clicks);
                if (gained == 0) return ClickDispatch.CONSUMED;
                if (gained > 0) {
                    creditTankClick(gained);
                    com.gtnhrts.FailureLog.event("点击储罐液面取出 " + tankClick.cellCount() + " 件 "
                            + tankClickKey.displayName + " " + gained + " L @" + chestPos);
                }
                tankClick = null;
                tankClickKey = null;
                if (gained < 0 && ++tankReselections > 3) {
                    storageUnavailable = true;
                    closeRequested = true;
                }
                digitalTankWaitTicks = 0;
                return ClickDispatch.CONSUMED;
            }
            if (ae2Fluid != null) {
                if (!ae2Fluid.tick(mc, chestPos, repository, clicks)) return ClickDispatch.CONSUMED;
                int amount = ae2Fluid.amount();
                if (amount > 0) creditNetworkFluid(amount);
                failureReason = amount > 0 ? "" : ae2Fluid.failure();
                fluidRecheck = ae2Fluid.recheckAfterRejection(mc, chestPos);
                if (!failureReason.isEmpty()) closeRequested = true;
                ae2Fluid = null;
                ae2ReopensWithoutProgress = syncWaitTicks = 0;
                return ClickDispatch.CONSUMED;
            }
            if (!clicks.isIdle()) {
                if (pendingBalance != null) pendingBalance.dispatch(mc, clicks, false);
                else clicks.tick(mc);
                return ClickDispatch.CONSUMED;
            }
            return ClickDispatch.UNHANDLED;
        }

        @Override
        public StepState tickOpen(Minecraft mc, Container open, GuiClickDriver clicks) {
            if (closeRequested || reopenRequested) return StepState.COMPLETE;
            Status st = tickFetchingBody(mc, open);
            if (reopenRequested || closeRequested) return StepState.COMPLETE;
            if (st == Status.FAILED) return StepState.FAILED;
            return StepState.CONTINUE;
        }

        @Override
        public StepState prepareClose(Minecraft mc, Container open, GuiClickDriver clicks) {
            if (reopenRequested || proxyFailure != null) {
                return StepState.COMPLETE;
            }
            if (!clicks.isIdle() || !clicks.ensureCursorEmpty(mc, open)) {
                return StepState.CONTINUE;
            }
            if (UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                if (!repository.observe(mc, open, chestPos)) return StepState.CONTINUE;
            } else {
                boolean recorded = StationRegistry.get().recordOpenStorageContainer(chestPos, open);
                if (!recorded && withdrewFromWindow && (opening != null || usingCraftingStationProxy)) {
                    GtnhRtsMod.LOG.warn("[StorageFetch] Couldn't verify closing inventory @{} (window {}, slots {}, synced {})",
                            chestPos, open.windowId, open.inventorySlots.size(), ChestWindowSync.received(open));
                }
                withdrewFromWindow = false;
            }
            return StepState.COMPLETE;
        }

        @Override
        public InteractionResult buildSuccessResult(BlockPos3 targetPos) {
            return withWithdrawals(InteractionResult.success(targetPos).detail("fetched=" + totalFetchedCount));
        }

        @Override
        public InteractionResult buildFailureResult(BlockPos3 targetPos, InteractionFailure failure, String detail) {
            return withWithdrawals(InteractionResult.fail(failure, targetPos, detail));
        }

        private InteractionResult withWithdrawals(InteractionResult.Builder result) {
            confirmedWithdrawals.forEach((key, amount) -> {
                if (key.isFluid()) result.drainedFluid(key.getFluidName(), amount);
                else result.took(key, amount);
            });
            // 重新开窗后只计新确认的转移，包括归还光标后才核实的拆分。
            confirmedWithdrawals.clear();
            return result.build();
        }

        @Override
        public InteractionFailure scriptFailure() {
            if (unconfirmed) return InteractionFailure.RECEIPT_UNCERTAIN;
            if (stoppedByInventorySpace) return InteractionFailure.INVENTORY_FULL;
            return InteractionFailure.STOCK_SHORT;
        }

        @Override
        public String scriptFailureDetail() {
            return failureReason;
        }
    }

    private Status tickFetchingBody(Minecraft mc, Container open) {
                ItemStack cursor = mc.thePlayer.inventory.getItemStack();
                if (cursor != null && ae2LastKey != null) {
                    int need = remainingUnits(ae2LastKey);
                    if (ae2Transfer == null || ae2CursorUnits != 0 || !ItemKeyAdapter.stackMatches(cursor, ae2LastKey)
                            || drainCarrier != null && !drainCarrier.test(cursor)
                            || !fitsPortion(ae2LastKey, cursor, need))
                        return unknown("AE2 光标物品与取料不符，请核对 " + ae2LastKey.displayName);
                    if (!ae2Transfer.cursorReady(cursor)) {
                        if (++ae2ConfirmTicks < AE2_SYNC_TIMEOUT_TICKS) return Status.RUNNING;
                        var live = UnifiedStorageBridge.readAe2Snapshot(mc, open);
                        if (ae2LastKey.isFluid() || !matchingAeDebit(live, cursor.stackSize))
                            return unknown("AE2 批量取料未对上 " + ae2LastKey.displayName + " 光标=" + cursor.stackSize);
                        // 批量单取只成交了一部分。先归位，再从新库存补缺，不能重放原点击。
                        ae2ConfirmTicks = 0;
                    }
                    if (!ae2LastKey.isFluid() && cursor.stackSize > need && ae2Transfer.maxItems() > need) {
                        if (!ae2Returning) {
                            if (!canReturnHere(mc)) return unknown("AE2 原终端已不可写，余量留在光标");
                            int extra = cursor.stackSize - need;
                            ae2Returning = true;
                            ae2PacketsSent += extra;
                            UnifiedStorageBridge.returnCursorExcess(mc, open, cursor, extra);
                        }
                        if (++ae2ConfirmTicks < AE2_SYNC_TIMEOUT_TICKS) return Status.RUNNING;
                        return unknown("AE2 退回余量未确认，请核对光标");
                    }
                    FluidStack liquid = ae2LastKey.isFluid() ? ItemKeyAdapter.getContainedFluid(cursor) : null;
                    if (ae2LastKey.isFluid() && (liquid == null || liquid.amount <= 0))
                        return unknown("AE2 光标容器的实际装量不明");
                    ae2CursorUnits = liquid == null ? cursor.stackSize : liquid.amount;
                } else if (directFetch && cursor != null) {
                    return unknown("取料时光标有未核实的物品");
                }
                if (!clicker.ensureCursorEmpty(mc, open, ae2Transfer != null)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }

                // 应用能源 2（AE2）ME 终端与无线终端（ContainerMEMonitorable）专用提取路径（#74/#75）
                if (UnifiedStorageBridge.isAe2MonitorableContainer(open)) {

                    if (ae2CooldownTicks > 0) {
                        ae2CooldownTicks--;
                        return Status.RUNNING;
                    }
                    // 在服务端处理完上一个 AE2 PacketInventoryAction 后，测量玩家背包的真实物品增量！
                    if (ae2LastKey != null) {
                        int now = countInPlayerMainInv(mc, ae2LastKey);
                        boolean excess = !ae2LastKey.isFluid() && ae2CursorUnits == 0
                                && now - ae2LastInvCount > remainingUnits(ae2LastKey);
                        if (!confirmWithdrawal(now, excess ? UnifiedStorageBridge.readAe2Snapshot(mc, open) : null))
                            return Status.RUNNING;
                        if (unconfirmed) return Status.FAILED;
                    }
                    var beforeRead = UnifiedStorageBridge.readAe2Snapshot(mc, open);
                    if (!beforeRead.available()) {
                        if (++syncWaitTicks < AE2_SYNC_TIMEOUT_TICKS) return Status.RUNNING;
                        if (Ae2WindowCache.disconnected(beforeRead.status(), true))
                            StationRegistry.get().invalidateAe2Snapshot(chestPos);
                        HeadlessContainerHelper.closeServerContainerSafely(mc);
                        return unavailable("AE2 库存未同步或终端不可用 " + beforeRead.status() + " @" + chestPos);
                    }
                    if (!WithdrawCapPolicy.canSendNextWithdraw(ae2PacketsSent)) {
                        hitWithdrawPacketCap = true;
                        closeRequested = true;
                        return Status.RUNNING;
                    }
                    for (Map.Entry<ItemKey, Integer> req : remainingToTake.entrySet()) {
                        int need = req.getValue();
                        if (need <= 0) continue;
                        ItemKey key = req.getKey();
                        if (key.isFluid() && cellFilter == null && beforeRead.fluidChannel()) {
                            long available = beforeRead.fluids().getOrDefault(key, 0L);
                            int limit = (int) Math.min(available, Math.min(need, portions.getOrDefault(key, need)));
                            if (limit > 0) {
                                ae2Fluid = Ae2FluidTransfer.fill(mc, open, clicker, key, limit, playerReservations,
                                        stack -> (directFetch || fitsPortion(key, stack, need)) && canCarry(mc, stack));
                                if (ae2Fluid != null) {
                                    ae2PacketsSent++;
                                    ae2PriorRevision = beforeRead.inventoryRevision();
                                    return Status.RUNNING;
                                }
                            }
                        }
                        int itemsNeeded = key.isFluid() ? 1 + (need - 1) / 1000 : need;
                        int before = countInPlayerMainInv(mc, key);
                        // 实物按实际堆叠上限决定整组、半组或精确的一小批。流体容器仍按原规则。
                        boolean fullStack = itemsNeeded >= 16 && ProductionInventory.freeSlots(mc) > 0;
                        ae2NoSpace = false;
                        trySingleCarrier = false;
                        java.util.function.Predicate<ItemStack> filter = stack ->
                                (drainCarrier == null || drainCarrier.test(stack))
                                && (cellFilter != null ? cellFilter.test(stack) : fitsPortion(key, stack, need)) && canCarry(mc, stack);
                        int budget = MAX_WITHDRAW_PACKETS_PER_VISIT - ae2PacketsSent;
                        var transfer = UnifiedStorageBridge.requestAe2Items(mc, open, key,
                                fullStack, need, stack -> filter.test(stack)
                                        && ae2Destination(open, stack, key, need, fullStack, beforeRead), budget,
                                cellFilter == null && drainCarrier == null, canReturnHere(mc));
                        // 只有部分满单元可供液时走单件，不能 Shift 连同其他工序的实物预留一起拿走。
                        if (transfer == null && fullStack && trySingleCarrier) {
                            transfer = UnifiedStorageBridge.requestAe2Items(mc, open, key, false, need,
                                    stack -> filter.test(stack) && ae2Destination(open, stack, key, need, false, beforeRead),
                                    budget, false);
                        }
                        if (transfer == null && ae2NoSpace) {
                            stoppedByInventorySpace = true;
                            if (!fetchedAnything) failureReason = "Player inventory full while fetching " + key.displayName;
                            closeRequested = true;
                            return Status.RUNNING;
                        }
                        if (transfer != null) {
                            if (!loggedOpen) {
                                loggedOpen = true;
                                GtnhRtsMod.LOG.info("[StorageFetch] AE2 Terminal@{} withdrawing {}x {} (allowFullStack={})",
                                        chestPos, itemsNeeded, key.displayName, fullStack);
                            }
                            ae2PriorRevision = beforeRead.inventoryRevision();
                            repository.withdrawing(chestPos, beforeRead, transfer);
                            beginWithdrawal(key, before, beforeRead, transfer);
                            return Status.RUNNING;
                        }
                    }
                    if (cellFilter != null && !fetchedAnything) {
                        if (++syncWaitTicks >= AE2_SYNC_TIMEOUT_TICKS) closeRequested = true;
                        return Status.RUNNING;
                    }
                    for (Map.Entry<ItemKey, Integer> req : remainingToTake.entrySet()) {
                        if (req.getValue() <= 0) continue;
                        // ME 列表可能分多包到达；等到同步窗口结束再报告缺少的实物。
                        if (++syncWaitTicks < AE2_SYNC_TIMEOUT_TICKS) return Status.RUNNING;
                        storageUnavailable = true;
                        if (!thermalWarning.isEmpty() || readDenied || rejectedPortion) {
                            failureReason = skipReason() + " · " + req.getKey().displayName;
                            break;
                        }
                        failureReason = req.getKey().displayName + " · " + (beforeRead.fluids().containsKey(req.getKey())
                                ? RtsI18n.zhEn("ME 内有流体，请检查兼容空容器、背包空间和本批所需装量",
                                        "Fluid in ME. Check empty containers, inventory space and required volume")
                                : req.getKey().isFluid() ? RtsI18n.zhEn("AE2 没有可取的原生流体或已装液容器",
                                        "No available ME fluid or filled containers")
                                : RtsI18n.zhEn("AE2 无法提取", "Cannot extract from ME"));
                        break;
                    }
                    closeRequested = true;
                    return Status.RUNNING;
                }

                TileEntity te = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
                WorldStation station = StationRegistry.get().getStationAt(chestPos);
                ContainerSlotAdapter slots = holderSide == null ? ContainerSlotAdapter.inspect(open, station, te)
                        : ContainerSlotAdapter.inspect(open, null, null);
                if (holderSide != null && !GtItemHolder.matchesSlots(open, slots.storageSlots.size())) {
                    if (++syncWaitTicks < 40) return Status.RUNNING;
                    failureReason = "槽位扩展同步不完整 @" + chestPos;
                    closeRequested = true;
                    return Status.RUNNING;
                }

                if (UnifiedStorageBridge.isGtDigitalTank(te)) {
                    // 储罐槽位未同步时不能退回普通箱子逻辑，否则会拿走输入槽的空单元。
                    if (!GtStorageTank.matchesWindow(open, te)) {
                        failureReason = "打开的窗口与储罐不符 @" + chestPos;
                        return Status.FAILED;
                    }
                    if (slots.storageSlots.size() != 2
                            || slots.storageSlots.get(0).getSlotIndex() != GtStorageTank.INPUT
                            || slots.storageSlots.get(1).getSlotIndex() != GtStorageTank.OUTPUT) {
                        if (++digitalTankWaitTicks < 40) return Status.RUNNING;
                        failureReason = "未识别到储罐的输入和输出槽 @" + chestPos;
                        closeRequested = true;
                        return Status.RUNNING;
                    }
                    if (!directFetch && digitalTankInitialInvCounts == null) {
                        // 记录本次提取完成后玩家背包应达到的目标流体总量（initialHave + initialNeed）
                        digitalTankInitialInvCounts = new LinkedHashMap<>();
                        for (Map.Entry<ItemKey, Integer> req : remainingToTake.entrySet()) {
                            ItemKey k = req.getKey();
                            if (k != null) {
                                digitalTankInitialInvCounts.put(k, (int) Math.min(Integer.MAX_VALUE, (long) countInPlayerMainInv(mc, k) + Math.max(0, req.getValue())));
                            }
                        }
                    }
                    Slot inSlot = slots.storageSlots.get(0);
                    Slot outSlot = slots.storageSlots.get(1);
                    if (recheckFilling) {
                        if (te != fillingTank || te.isInvalid()) return unknown("灌装时原储罐已更换");
                        if (!ChestWindowSync.received(open)) {
                            if (++digitalTankWaitTicks < 40) return Status.RUNNING;
                            return unknown("未能重读原储罐库存");
                        }
                        if (tankPickup != null && tankPickup.before() == countInPlayerMainInv(mc, tankPickup.key())
                                && outSlot.getHasStack() && ItemKeyAdapter.stackMatches(outSlot.getStack(), tankPickup.key())
                                && outSlot.getStack().stackSize >= tankPickup.cells()) tankPickup = null;
                        if (tankPickup == null && tankInput != null && !inSlot.getHasStack() && !outSlot.getHasStack()
                                && tankInputBefore == countInPlayerMainInv(mc, ItemKeyAdapter.fromStack(tankInput))) {
                            tankInput = expectedLargeFill = null;
                            returningTankInput = false;
                        }
                        recheckFilling = false;
                        digitalTankWaitTicks = 0;
                    }
                    if (tankPickup != null) {
                        int now = countInPlayerMainInv(mc, tankPickup.key());
                        if (!tankPickup.matches(now)) {
                            // 输出槽分批返还时，光标上的容器不算入包，也不重投空单元。
                            if (++digitalTankWaitTicks < 3) return Status.RUNNING;
                            ItemStack rest = outSlot.getStack();
                            var contents = rest == null ? null : ItemKeyAdapter.getContainedFluid(rest);
                            int taken = contents != null && ItemKeyAdapter.stackMatches(rest, tankPickup.key())
                                    && (long) contents.amount * tankPickup.cells() == tankPickup.amount()
                                    && mc.thePlayer.inventory.getItemStack() == null
                                    ? tankPickup.receivedCells(now, rest.stackSize) : -1;
                            if (taken == 0 && digitalTankWaitTicks >= 40 && tankReselections < 2) {
                                ++tankReselections;
                                tankPickup = null;
                                return Status.RUNNING;
                            }
                            if (taken <= 0) {
                                if (digitalTankWaitTicks < 40) return Status.RUNNING;
                                return unknown("储罐取液预计 " + tankPickup.amount() + " mB，背包实际增加 "
                                        + (now - tankPickup.before()) + " mB，请核对输出槽");
                            }
                            tankPickup = new TankPickup(tankPickup.key(), tankPickup.before(), now - tankPickup.before(), taken);
                        }
                        if (tankInput != null && tankPickup.cells() > tankInput.stackSize)
                            return unknown("储罐取出件数超过本次投放");
                        creditTankPickup();
                    }
                    if (tankInput != null && !inSlot.getHasStack() && !outSlot.getHasStack()) {
                        // 灌装有延迟。不能把暂时空白的两个槽当作可以再投入一只单元的证据。
                        if (returningTankInput && tankInputBefore == countInPlayerMainInv(mc, ItemKeyAdapter.fromStack(tankInput))) {
                            tankInput = null;
                            closeRequested = true;
                            return Status.RUNNING;
                        }
                        if (++digitalTankWaitTicks < 40) return Status.RUNNING;
                        return unknown("储罐投入后未确认输出或空容器返还");
                    }
                    if (inSlot.getHasStack() && (tankInput == null || !ClickPrediction.sameKind(tankInput, inSlot.getStack())
                            || inSlot.getStack().stackSize > tankInput.stackSize))
                        return unknown("储罐输入槽有非本次投入的物品，请先核对");
                    boolean useSurface = bypassTankOutput(open, outSlot.getHasStack());
                    if (outSlot.getHasStack() && !useSurface) {
                        if (lineTank != null && tankInput == null)
                            return unknown("产线储罐输出槽有旧容器，请核对后继续");
                        ItemStack filled = outSlot.getStack();
                        if (tankInput != null) {
                            if (filled.stackSize != lastFillingCount) {
                                lastFillingCount = filled.stackSize;
                                digitalTankWaitTicks = 0;
                            }
                            if (waitForTankBatch(inSlot.getHasStack() ? inSlot.getStack().stackSize : 0,
                                    filled.stackSize, tankInput.stackSize,
                                    Math.min(outSlot.getSlotStackLimit(), filled.getMaxStackSize()), digitalTankWaitTicks++))
                                return Status.RUNNING;
                        }
                        ItemKey fluid = remainingToTake.keySet().stream().filter(k -> k.isFluid()
                                && ItemKeyAdapter.stackMatches(filled, k)).findFirst().orElse(null);
                        if (fluid == null) {
                            failureReason = "储罐输出槽中有其他物品 @" + chestPos;
                            closeRequested = true;
                            return Status.RUNNING;
                        }
                        int before = countInPlayerMainInv(mc, fluid);
                        int need = directFetch ? remainingUnits(fluid) : digitalTankInitialInvCounts.get(fluid) - before;
                        FluidStack content = ItemKeyAdapter.getContainedFluid(filled);
                        if (need <= 0) {
                            closeRequested = true;
                            return Status.RUNNING;
                        }
                        if (!canCarry(mc, filled)) {
                            failureReason = thermalWarning;
                            closeRequested = true;
                            return Status.RUNNING;
                        }
                        if (expectedLargeFill != null && !matchesFilledCarrier(tankInput, filled, content))
                            return unknown("大型容器灌装结果与预演不符，请核对输出槽");
                        if (directFetch && content != null && (long) content.amount * filled.stackSize > need) {
                            if (tankInput != null) return unknown("储罐灌装量超出本次请求，请核对输出槽");
                            return unavailable("储罐输出整组超过本次需求 @" + chestPos);
                        }
                        if (content == null || !fitsTankRequest(filled.stackSize, content.amount, need)
                                || (long) content.amount * filled.stackSize > Integer.MAX_VALUE)
                            return unknown("储罐输出不能安全整组取出，请核对数量");
                        Slot dest = findPlayerDestinationSlot(slots, filled);
                        if (dest == null || countPlayerSpaceFor(slots, filled) < filled.stackSize) {
                            stoppedByInventorySpace = true;
                            if (!fetchedAnything) {
                                failureReason = "Player inventory full while draining GT tank @" + chestPos;
                            }
                            closeRequested = true;
                            return Status.RUNNING;
                        }
                        fillingTank = te;
                        tankPickup = new TankPickup(fluid, before, content.amount * filled.stackSize, filled.stackSize);
                        // 分级储罐的 Shift 路由可能把容器送回灌装槽。指定实际背包落点，到账后才记为已取。
                        int cells = filled.stackSize;
                        for (var slot : slots.playerSlots) {
                            if (playerSlotRoom(slot, filled) >= cells) {
                                dest = slot;
                                break;
                            }
                        }
                        if (playerSlotRoom(dest, filled) >= cells)
                            clicker.enqueueMoveExact(open, outSlot, dest, cells);
                        else clicker.enqueueStorageShift(open, outSlot.slotNumber);
                        clicker.tick(mc);
                        lastFillingCount = 0;
                        digitalTankWaitTicks = 0;
                        return Status.RUNNING;
                    }
                    // 按玩家背包内已装液容器的真实流体总量与目标总量差额精确冲减 remainingToTake
                    boolean anyFluidStillNeeded = false;
                    ItemKey nextFluidKey = null;
                    int nextFluidNeed = 0;
                    for (Map.Entry<ItemKey, Integer> req : remainingToTake.entrySet()) {
                        ItemKey k = req.getKey();
                        if (k == null || !k.isFluid()) continue;
                        int rem = directFetch ? req.getValue()
                                : Math.max(0, digitalTankInitialInvCounts.get(k) - countInPlayerMainInv(mc, k));
                        req.setValue(rem);
                        if (rem > 0 && nextFluidKey == null) {
                            anyFluidStillNeeded = true;
                            nextFluidKey = k;
                            nextFluidNeed = rem;
                        }
                    }
                    if (!anyFluidStillNeeded) {
                        if (inSlot.getHasStack()) {
                            if (returningTankInput) return unknown("未能确认空容器退回背包，请核对储罐");
                            returningTankInput = true;
                            clicker.enqueueShiftClick(open, inSlot.slotNumber);
                            return Status.RUNNING;
                        }
                        StationRegistry.get().recordOpenStorageContainer(chestPos, open);
                        closeRequested = true;
                        return Status.RUNNING;
                    }
                    var surface = GtTankClick.tank(open, nextFluidKey.getFluidName(), false);
                    FluidStack tankFs = surface == null ? UnifiedStorageBridge.readGtDigitalTank(te) : surface.getValue();
                    boolean wrongFluid = tankFs != null && tankFs.getFluid() != null && tankFs.amount > 0
                            && !tankFs.getFluid().getName().equalsIgnoreCase(nextFluidKey.getFluidName());
                    if (!inSlot.getHasStack() && directFetch && (tankFs == null || tankFs.amount <= 0)
                            && !ChestWindowSync.received(open)
                            && ++digitalTankWaitTicks < 10) {
                        return Status.RUNNING;
                    }
                    if (!inSlot.getHasStack() && (wrongFluid || directFetch && (tankFs == null || tankFs.amount <= 0))) {
                        StationRegistry.get().recordOpenStorageContainer(chestPos, open);
                        closeRequested = true;
                        return Status.RUNNING;
                    }
                    if (inSlot.getHasStack()) {
                        if (returningTankInput) return unknown("未能确认空容器退回背包，请核对储罐");
                        digitalTankWaitTicks++;
                        if (wrongFluid || digitalTankWaitTicks >= 40) {
                            clicker.enqueueShiftClick(open, inSlot.slotNumber);
                            digitalTankWaitTicks = 0;
                            returningTankInput = true;
                        }
                        return Status.RUNNING;
                    }
                    FluidStack available = tankFs != null ? tankFs : ItemKeyAdapter.toFluidStack(nextFluidKey, 1000);
                    Slot emptyContainerSlot = findEmptyFluidContainerGuiSlot(mc, slots, available,
                            Math.min(nextFluidNeed, portions.getOrDefault(nextFluidKey, nextFluidNeed)), surface, te);
                    if (emptyContainerSlot == null) {
                        if (fetchedAnything && !wrongFluid && (tankFs == null || tankFs.amount > 0)) {
                            // 已经装走一部分，罐里还有货。补齐空单元后必须允许再次选中该储罐。
                            waitingForCarriers = nextFluidKey;
                        } else if (!fetchedAnything) {
                            storageUnavailable = true;
                            failureReason = "找不到能从储罐 " + chestPos + " 取出" + nextFluidKey.displayName + "的可用容器";
                        }
                        closeRequested = true;
                        return Status.RUNNING;
                    }
                    int desired = Math.min(nextFluidNeed, portions.getOrDefault(nextFluidKey, nextFluidNeed));
                    boolean exact = directFetch || externalInputs.containsKey(nextFluidKey);
                    var fit = FluidGuiHelper.drainFit(slots, emptyContainerSlot, available, true);
                    boolean large = !directFetch && lineTank == null && externalInputs.isEmpty() && fit.unitMb() > desired
                            && ItemKeyAdapter.isBulkFluidCarrier(emptyContainerSlot.getStack());
                    if (surface != null && tankInput == null) {
                        tankClick = GtTankClick.take(mc, clicker, open, te, slots, emptyContainerSlot, surface,
                                availableEmptyCount, large ? fit.unitMb() : desired, exact);
                        if (tankClick != null) {
                            tankClickKey = nextFluidKey;
                            return Status.RUNNING;
                        }
                    }
                    if (useSurface) {
                        storageUnavailable = true;
                        failureReason = "储罐液面不可用，已保留输出槽物品";
                        closeRequested = true;
                        return Status.RUNNING;
                    }
                    if (!ItemKeyAdapter.isEmptyFluidContainer(emptyContainerSlot.getStack()))
                        return unavailable("储罐液面已变化，不能安全续装");
                    // 旧窗口无可点击液面。按实际单件装量灌装，熔融材料的固定单元可能只装 144 L。
                    if (ItemKeyAdapter.isBulkFluidCarrier(emptyContainerSlot.getStack())) expectedLargeFill = fit.filled();
                    int cellsNeeded = exact || ItemKeyAdapter.isBulkFluidCarrier(emptyContainerSlot.getStack())
                            ? 1 : 1 + (desired - 1) / (fit.unitMb() > 0 ? fit.unitMb() : 1000);
                    if (directFetch && emptyContainerSlot.getStack().stackSize > 1 && countEmptyPlayerSlots(slots) == 0) {
                        stoppedByInventorySpace = true;
                        closeRequested = true;
                        return Status.RUNNING;
                    }
                    int moveCnt = Math.min(availableEmptyCount, cellsNeeded);
                    GtnhRtsMod.LOG.info("[StorageFetch] GT tank@{} inserting {}x empty container to fill {} mB {}",
                            chestPos, moveCnt, nextFluidNeed, nextFluidKey.displayName);
                    fillingTank = te;
                    tankInput = emptyContainerSlot.getStack().copy();
                    tankInput.stackSize = moveCnt;
                    tankInputBefore = countInPlayerMainInv(mc, ItemKeyAdapter.fromStack(tankInput));
                    clicker.enqueueMoveExact(open, emptyContainerSlot, inSlot, moveCnt);
                    digitalTankWaitTicks = 0;
                    return Status.RUNNING;
                }

                if (verifiedProxySlots != null) {
                    slots.storageSlots.clear();
                    slots.storageSlots.addAll(verifiedProxySlots);
                } else if (CompartmentProxyHelper.isBinnieContainer(open)) {
                    if (!CompartmentProxyHelper.matchesBinnieTargetTile(open, te)) {
                        if (hasPendingTransfer() || reconcileSolidMove) {
                            return unknown("组合箱窗口与目标容器不符，请核对取料");
                        }
                        return unavailable(RtsI18n.zhEn("打开的组合箱窗口与目标不符", "Opened compartment window does not match target") + " @" + chestPos);
                    }
                    int expectedSlots = te instanceof net.minecraft.inventory.IInventory inv ? inv.getSizeInventory() : 0;
                    boolean binnieReady = BinnieSyncPolicy.isFullSlotRegistrationComplete(
                            slots.playerSlots.size(), slots.storageSlots.size(), expectedSlots,
                            ChestWindowSync.received(open));
                    if (!binnieReady) {
                        binnieSettleTicks = 0;
                        if (++syncWaitTicks < BinnieSyncPolicy.MAX_BINNIE_FULL_SYNC_WAIT_TICKS) {
                            return Status.RUNNING;
                        }
                        if (hasPendingTransfer() || reconcileSolidMove) {
                            return unknown("组合箱异步槽位同步超时，请核对取料");
                        }
                        return unavailable(RtsI18n.zhEn("组合箱窗口槽位同步超时", "Compartment slot sync timed out") + " @" + chestPos);
                    }
                    // 等待随完整 S30 成对下发的 S2F(-1,-1) 光标同步包落地后再点击，防止迟到光标包覆盖首次拆堆持物。
                    if (binnieSettleTicks < 2) {
                        binnieSettleTicks++;
                        return Status.RUNNING;
                    }
                }

                int nonEmptyStorage = 0;
                for (Slot s : slots.storageSlots) {
                    if (s.getHasStack()) nonEmptyStorage++;
                }
                // 首次空箱仍等同步。仅在本窗口的回执和转移守恒都已核实后，直接对账最后一组。
                if (nonEmptyStorage == 0 && !fetchedAnything && !verifiedStorageMove() && syncWaitTicks < 20) {
                    syncWaitTicks++;
                    return Status.RUNNING;
                }

                // 第一次整箱为空且与计划库存矛盾时，先重开一次确认。已经拿走最后一件时不能重取。
                if (open instanceof ContainerChest && nonEmptyStorage == 0 && !recheckedEmptyChest
                        && clicker.isIdle() && mc.thePlayer.inventory.getItemStack() == null
                        && !HeadlessContainerHelper.isPlayerOwnedWindow(mc)) {
                    boolean expectedItems = remainingToTake.entrySet().stream().anyMatch(e -> e.getValue() > 0
                            && StationRegistry.get().getEffectiveStoredCountInOrPairedChest(
                                    mc.theWorld, chestPos, e.getKey()) > 0);
                    if (ZeroProgressExhaustionPolicy.shouldRecheckEmptyChest(nonEmptyStorage, fetchedAnything,
                            reconcileSolidMove || lastSolidKey != null, recheckedEmptyChest, expectedItems)) {
                        recheckedEmptyChest = true;
                        reopenRequested = true;
                        GtnhRtsMod.LOG.info("[StorageFetch] Checking unexpected empty chest {} once more", chestPos);
                        return Status.RUNNING;
                    }
                }

                if (lastSolidKey != null) {
                    int actual = receivedStock(mc, lastSolidKey) - stockBeforeSolidMove;
                    if (reconcileSolidMove && pendingBalance != null && pendingBalance.pausedSplit()) {
                        int moved = pendingBalance.recoveredSplit(open, te, slots.storageSlots, slots.playerSlots);
                        return reconcilePausedSplit(moved, actual);
                    }
                    if (!reconcileSolidMove && pendingBalance != null && !lastSolidKey.isFluid() && actual > 0 && cursor == null) {
                        int withdrawn = pendingBalance.splitAfterPickup(open, te, actual);
                        if (withdrawn >= 0) {
                            if (++windowSyncTicks < 3) return Status.RUNNING;
                            // 拾取能满足本单的缺口，但不会增加箱子的实取数。
                            finishSplit(withdrawn, actual);
                            return Status.RUNNING;
                        }
                    }
                    int moved = pendingBalance == null ? -1
                            : pendingBalance.moved(open, te, slots.storageSlots, slots.playerSlots, reconcileSolidMove);
                    // 服务器可修正整组预测。按已结算、光标已空的同一笔实际变化续取。
                    boolean corrected = moved < 0 && cursor == null && pendingBalance != null;
                    if (corrected)
                        moved = pendingBalance.corrected(open, te, slots.storageSlots, slots.playerSlots, reconcileSolidMove);
                    int stable = observedMove.observe(new TransferBalance(lastMoveAmount, actual,
                            moved < 0 || lastSolidMoveSize <= 0 ? -1 : splitUnits(moved)));
                    if (moved == 0 && actual == 0 && cursor == null && pendingBalance != null
                            && (reconcileSolidMove && ChestWindowSync.received(open) || pendingBalance.settled())
                            && (pendingBalance.confirmedNoMove() || stable >= 5 && (!corrected || windowSyncTicks >= 39))) {
                        finishSplit(0);
                        if (++emptyMoves > 2) {
                            storageUnavailable = true;
                            closeRequested = true;
                        }
                        return Status.RUNNING;
                    }
                    int available = actual;
                    if (!lastSolidKey.isFluid() && moved > 0 && actual > moved) actual = moved;
                    if (moved <= 0 || lastSolidMoveSize <= 0
                            || (long) moved * lastMoveAmount != (long) actual * lastSolidMoveSize) {
                        if (++windowSyncTicks < 40) return Status.RUNNING;
                        if (actual == 0 && cursor == null && !lastSolidKey.isFluid() && !reconcileSolidMove
                                && pendingBalance != null && pendingBalance.shiftedAway(open, te, mc.getNetHandler())) {
                            com.gtnhrts.FailureLog.event("取料已确认，仓库减少 " + lastSolidMoveSize + " "
                                    + lastSolidKey.displayName + "，背包实收 0，刷新后换源 @" + chestPos);
                            finishSplit(0);
                            StationRegistry.get().recordOpenStorageContainer(chestPos, open);
                            storageUnavailable = true;
                            closeRequested = true;
                            return Status.RUNNING;
                        }
                        return unknown("取料来源、标签或背包增量不符，请核对 " + lastSolidKey.displayName);
                    }
                    splitRetries = 0;
                    if (moved < lastSolidMoveSize) {
                        // 两端同量且点击已结算。仅背包增加时不能据此缩小手动取货的未决请求。
                        if ((corrected || !verifiedStorageMove()) && stable < (reconcileSolidMove ? 5 : 3)) {
                            if (++windowSyncTicks < 40) return Status.RUNNING;
                            return unknown("取料后库存仍在变化，背包增加 " + actual + "，来源减少 " + moved
                                    + "，请核对 " + lastSolidKey.displayName);
                        }
                        finishSplit(moved, available);
                        return Status.RUNNING;
                    }
                    Status receipt = confirmStorageMove(stockBeforeSolidMove + (directFetch ? actual : available));
                    if (receipt != Status.DONE) return receipt;
                    pendingBalance = null;
                }

                if (!recordedOpen) {
                    StationRegistry.get().recordOpenStorageContainer(chestPos, open);
                    recordedOpen = true;
                }
                if (stopAfterTransfer || remainingToTake.values().stream().noneMatch(n -> n > 0)) {
                    closeRequested = true;
                    return Status.RUNNING;
                }
                if (ClickReceipts.live().unsettled() || mc.thePlayer.inventory.getItemStack() != null)
                    return Status.RUNNING;
                if (!loggedOpen) {
                    loggedOpen = true;
                    GtnhRtsMod.LOG.info("[StorageFetch] Chest@{} container={} storageSlots={} (nonEmpty={}) playerSlots={} need={}",
                            chestPos, open.getClass().getSimpleName(), slots.storageSlots.size(), nonEmptyStorage,
                            slots.playerSlots.size(), remainingToTake);
                }

                // 查找当前存储容器中存在的下一个仍需提取的物料
                boolean queuedAny = false;
                absent.clear();
                for (Map.Entry<ItemKey, Integer> req : remainingToTake.entrySet()) {
                    int need = req.getValue();
                    if (need <= 0) continue;
                    ItemKey key = req.getKey();
                    if (open instanceof ContainerChest && !usingCraftingStationProxy && !slots.storageSlots.isEmpty()
                            && ChestWindowSync.received(open)) absent.add(key);
                    // 挑选最匹配的箱子槽位：
                    // 1) 零碎流体需求（如 144L / 432L）优先选用容量精确匹配或最小够用的半满单元；
                    // 2) FIX-010：严格跳过彻底无法合成的残损工具，并在箱内存在多把同类工具时一次性挑出剩余耐久最高的那把！
                    Slot chosenSlot = null;
                    int chosenMaxFluidContainers = Integer.MAX_VALUE;
                    long bestFluidScore = -1L;
                    long bestToolRetentionScore = -1L;
                    Map<ItemKey, Integer> storageSolidTotals = null;
                    if (key.isFluid() && reservedSolidItems != null && !reservedSolidItems.isEmpty()) {
                        storageSolidTotals = new LinkedHashMap<>();
                        for (Slot ss : slots.storageSlots) {
                            ItemStack sst = ss.getStack();
                            if (sst == null || sst.stackSize <= 0) continue;
                            ItemKey sk = ItemKeyAdapter.fromStack(sst);
                            if (sk != null) {
                                storageSolidTotals.merge(sk, sst.stackSize, Integer::sum);
                            }
                        }
                    }
                    for (Slot s : slots.storageSlots) {
                        ItemStack st = s.getStack();
                        if (st == null || st.stackSize <= 0) continue;
                        if (!ItemKeyAdapter.stackMatches(st, key)) continue;
                        absent.remove(key);
                        if (!permittedStack(key, st)) continue;
                        if (!s.canTakeStack(mc.thePlayer)) {
                            readDenied = true;
                            continue;
                        }
                        if (cellFilter != null && !cellFilter.test(st)) continue;
                        if (!fitsPortion(key, st, need) || !canCarry(mc, st)) continue;
                        if (key.isFluid()) {
                            int maxAllowFromSlot = st.stackSize;
                            if (storageSolidTotals != null && !storageSolidTotals.isEmpty()) {
                                ItemKey stKey = ItemKeyAdapter.fromStack(st);
                                int totalMatching = countMatchingKeysInMap(storageSolidTotals, stKey);
                                int reservedCnt = ProductionJob.FluidContainerReservationPolicy
                                        .countMatchingSolidReservation(reservedSolidItems, stKey);
                                maxAllowFromSlot = ProductionJob.FluidContainerReservationPolicy
                                        .computeMaxPourableFromSlot(st.stackSize, totalMatching, reservedCnt);
                            }
                            if (maxAllowFromSlot <= 0) {
                                continue; // FIX-040：该满流体单元已作为实体固体原料被其他工序锁定，禁止作为通用流体搬走
                            }
                            long score = ItemKeyAdapter.fluidSupplyScore(st, need);
                            if (score > bestFluidScore) {
                                bestFluidScore = score;
                                chosenSlot = s;
                                chosenMaxFluidContainers = maxAllowFromSlot;
                            }
                        } else if (st.getMaxStackSize() <= 1 || st.isItemStackDamageable() || st.hasTagCompound()) {
                            // 对单件/带耐久/带 NBT 的工具或特殊组件按保留分择优挑选最佳状态的一件
                            long score = ToolSet1710.getToolRetentionScore(st);
                            if (score > bestToolRetentionScore) {
                                bestToolRetentionScore = score;
                                chosenSlot = s;
                            }
                        } else {
                            chosenSlot = s;
                            break;
                        }
                    }
                    if (chosenSlot != null) {
                        Slot s = chosenSlot;
                        ItemStack st = s.getStack();
                        Slot dest = findPlayerDestinationSlot(slots, st);
                        int stMaxStack = Math.max(1, st.getMaxStackSize());
                        int emptyPlayerSlots = countEmptyPlayerSlots(slots);
                        // [FIX-034]：箱子/AE2 取物期间若已取出部分波次物料且背包触及安全余量底线，立即关窗作为部分波次成功返回
                        if (dest == null || (!directFetch && PartialFetchPolicy.shouldFinishAsPartialSuccess(
                                countPlayerSpaceFor(slots, st), emptyPlayerSlots, stMaxStack, fetchedAnything))) {
                            stoppedByInventorySpace = true;
                            if (dest == null && !fetchedAnything) {
                                failureReason = "Player inventory full while fetching " + key.displayName;
                            }
                            closeRequested = true;
                            return Status.RUNNING;
                        }
                        int dstSpace = playerSlotRoom(dest, st);
                        int maxFit = Math.min(st.stackSize, dstSpace);
                        int takeItems;
                        int satisfiedAmount;
                        if (key.isFluid()) {
                            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
                            int perCellMb = (fs != null && fs.amount > 0) ? fs.amount : 1000;
                            int cellsNeeded = carriersNeeded(key, need, perCellMb);
                            takeItems = Math.min(Math.min(maxFit, chosenMaxFluidContainers), cellsNeeded);
                            satisfiedAmount = (int) Math.min(Integer.MAX_VALUE, (long) takeItems * perCellMb);
                        } else {
                            takeItems = Math.min(need, maxFit);
                            satisfiedAmount = takeItems;
                        }
                        if (takeItems < st.stackSize && !s.isItemValid(st)) {
                            // 精确拆分要把余量放回来源。只出不进的槽位不能用光标代收余量。
                            unavailable("来源槽不能安全放回余量 @" + chestPos);
                            closeRequested = true;
                            return Status.RUNNING;
                        }
                        pendingBalance = new StorageTransferBalance(open, te, st, takeItems, slots.storageSlots, slots.playerSlots);
                        beginStorageMove(key, receivedStock(mc, key), takeItems, satisfiedAmount);
                        if (ContainerSlotAdapter.isOrdinaryStorageSlot(s)) sourceSlotIndex = s.getSlotIndex();
                        // 同一趟可能依次取多种物品。每笔都要隔离，回执后再发布当前整窗。
                        StationRegistry.get().pendingStorageMove(chestPos, st);
                        withdrewFromWindow = true;
                        int totalSpaceForStack = countPlayerSpaceFor(slots, st);
                        // 提取不可堆叠物品且空闲槽位紧俏时禁用整格 Shift，改走精确移动以确保严格留足预留周转空槽；
                        // Binnie ContainerCraftGUI（transferStackInSlot 恒返 null）与匠魂合成站代理同样禁用 Shift。
                        boolean allowFullSlotShift = BinnieSyncPolicy
                                .allowShiftClickWithdraw(open.getClass().getName(), usingCraftingStationProxy)
                                && (stMaxStack > 1
                                        || emptyPlayerSlots > PartialFetchPolicy.MIN_SPARE_SLOTS_FOR_UNSTACKABLE + 1);
                        if (holderSide == null && allowFullSlotShift && takeItems >= st.stackSize && totalSpaceForStack >= st.stackSize) {
                            GtnhRtsMod.LOG.info("[StorageFetch] Shift-taking {}x {} (slot {}, satisfies {})",
                                    takeItems, key.displayName, s.slotNumber, satisfiedAmount);
                            clicker.enqueueStorageShift(open, s.slotNumber);
                        } else {
                            GtnhRtsMod.LOG.info("[StorageFetch] Moving {}x {} (slot {} -> {}, dstSpace={}, satisfies {})",
                                    takeItems, key.displayName, s.slotNumber, dest.slotNumber, dstSpace, satisfiedAmount);
                            if (holderSide == null && st.stackSize <= Math.min(64, stMaxStack)
                                    && (slots.storageSlots.size() > 1 || s.getSlotStackLimit() <= 64)
                                        && (open instanceof ContainerChest || WorldStation.isVirtualBackpackPos(chestPos)
                                        || OpeningInventory.isBarrel(te)
                                            || CompartmentProxyHelper.isBinnieContainer(open)
                                            || usingCraftingStationProxy || ContainerSlotAdapter.isOrdinaryStorageSlot(s))) {
                                pendingBalance.trackSplit(s, dest);
                                clicker.enqueueWithdrawal(mc, open, s, dest, takeItems);
                            } else clicker.enqueueMoveExact(open, s, dest, takeItems);
                        }
                        // Only a confirmed inventory increase consumes this request.
                        postFetchSettleTicks = 0;
                        queuedAny = true;
                    }
                    if (queuedAny) break;
                }

                if (!queuedAny) {
                    postFetchSettleTicks++;
                    if (postFetchSettleTicks >= 2) {
                        if (usingCraftingStationProxy && !fetchedAnything && !hasPendingTransfer()
                                && !readDenied && !stoppedByInventorySpace
                                && thermalWarning.isEmpty() && !rejectedPortion && unusableTool == null
                                && remainingToTake.values().stream().anyMatch(left -> left > 0))
                            proxyFailure = "合成站未显示可取的目标物品";
                        closeRequested = true;
                    }
                }
                return Status.RUNNING;
    }

    void beginStorageMove(ItemKey key, int before, int items, int units) {
        lastSolidKey = key;
        sourceSlotIndex = -1;
        stockBeforeSolidMove = before;
        demandBeforeSolidMove = remainingUnits(key);
        observedMove.reset();
        lastSolidMoveSize = items;
        lastMoveAmount = units;
        windowSyncTicks = 0;
    }

    /** 以原箱净减少量和背包实收量重算缺口。全退时重新选料，超出需求的部分只留在背包。 */
    private Status reconcilePausedSplit(int moved, int actual) {
        // recoveredSplit 已用真正拿起的整叠限制了实收。玩家接手放下整叠时可以超过原计划。
        int taken = moved < 0 ? -1 : splitUnits(moved);
        var balance = new TransferBalance(taken, actual, taken);
        if (observedMove.observe(balance) < 5 || balance.paired() < 0) {
            if (++windowSyncTicks < 40) return Status.RUNNING;
            return unknown("取料来源、标签或背包增量不符，请核对 " + lastSolidKey.displayName);
        }
        finishSplit(moved);
        return Status.RUNNING;
    }

    private enum Source { WINDOW, AE2, DRAWER, BARREL, BULK }

    private void creditPickup(Source source, ItemKey key, int moved, int available, int slot) {
        creditPickup(source, key, moved, available, slot, key.isFluid() ? 1 + (moved - 1) / 1000 : moved);
    }

    // 所有来源在这里一次性扣减需求。单元按升核算、按件占格，玩家额外拾取只抵扣生产缺口。
    private void creditPickup(Source source, ItemKey key, int moved, int available, int slot, int items) {
        int need = remainingUnits(key);
        int usable = directFetch || key.isFluid() || cellFilter != null ? moved : Math.max(moved, available);
        int left = TransferBalance.remaining(need, usable);
        remainingToTake.put(key, left);
        if (moved > 0) {
            if (source == Source.WINDOW) recordWithdrawal(confirmedStorageKey(), moved);
            else if (source == Source.AE2) recordWithdrawal(key, moved);
            else recordReceipt(key, moved, slot);
            totalFetchedCount += items;
            receivedSolid(key, items);
            fetchedAnything = true;
        }
        if (left > 0 || moved != available || reconcileSolidMove)
            ProductionRecorder.transferStep("FETCH_SETTLED", chestPos, key, source + " need=" + need
                    + " received=" + moved + " bagDelta=" + available + " remaining=" + left);
    }

    private void recordWithdrawal(ItemKey key, int amount) {
        if (amount <= 0) return;
        confirmedWithdrawals.merge(key, amount, Integer::sum);
        recordReceipt(key, amount);
    }

    // 共用确认时刻，避免在关窗、恢复和重新开窗时再统计同一笔物品。
    private void recordReceipt(ItemKey key, int amount) {
        recordReceipt(key, amount, sourceSlotIndex());
    }

    private void recordReceipt(ItemKey key, int amount, int slot) {
        StationRegistry.get().rememberMove(chestPos, key, -amount, false);
        ItemMovements.confirmedAt(ItemMovements.Action.FETCH, chestPos, key, amount);
        ItemMovements.move(ItemMovements.Action.FETCH, key, amount,
                ItemMovements.at(chestPos, slot), ItemMovements.bag(-1));
        ProductionRecorder.observe(r -> r.transfer("FETCH", chestPos, key, amount));
    }

    private ItemKey confirmedStorageKey() {
        return lastSolidKey.isFluid() || pendingBalance == null ? lastSolidKey : pendingBalance.itemKey();
    }

    // 拆堆回执按件计，流体需求和背包增量按 mB 计。以点击前同一叠的装量换算。
    private int splitUnits(int items) {
        return (int) Math.min(Integer.MAX_VALUE, (long) items * lastMoveAmount / lastSolidMoveSize);
    }

    private void finishSplit(int moved) {
        finishSplit(moved, splitUnits(moved));
    }

    private void finishSplit(int moved, int available) {
        int units = splitUnits(moved);
        recordStorageReceipt(moved, units, available);
        reconcileSolidMove = false;
        lastSolidKey = null;
        pendingBalance = null;
        observedMove.reset();
        windowSyncTicks = 0;
    }

    private boolean verifiedStorageMove() {
        return !reconcileSolidMove && pendingBalance != null && pendingBalance.verified();
    }

    /** The move is settled only after the click receipts and the actual inventory increase. */
    Status confirmStorageMove(int inventory) {
        if (unconfirmed) return Status.FAILED;
        if (ClickReceipts.live().unsettled()) return Status.RUNNING;
        int gained = Math.max(0, inventory - stockBeforeSolidMove);
        int settle = ++windowSyncTicks;
        if (gained < lastMoveAmount && settle < 40) return Status.RUNNING;
        if (!verifiedStorageMove() && settle < (reconcileSolidMove ? 5 : 3)) return Status.RUNNING;
        if (gained == 0) return unknown("仓储取料未确认到账，请核对 " + lastSolidKey.displayName);
        if (directFetch && (gained != lastMoveAmount || gained > demandBeforeSolidMove))
            return unknown("仓储实收与本次移动不符，请核对 " + lastSolidKey.displayName);
        gained = Math.min(lastMoveAmount, gained);
        int items = (int) Math.min(lastSolidMoveSize,
                ((long) gained * lastSolidMoveSize + lastMoveAmount - 1) / lastMoveAmount);
        recordStorageReceipt(items, gained, inventory - stockBeforeSolidMove);
        reconcileSolidMove = false;
        lastSolidKey = null;
        return Status.DONE;
    }

    private void recordStorageReceipt(int items, int gained, int available) {
        if (items > 0 && pendingBalance != null && fetchWindow != null && !reconcileSolidMove)
            pendingBalance.publishStorage(chestPos, fetchWindow);
        creditPickup(Source.WINDOW, lastSolidKey, gained, available, sourceSlotIndex(), items);
        if (carrierReceipt != null && pendingBalance != null && ordinaryCells.contains(lastSolidKey)
                && items == 1 && gained > demandBeforeSolidMove)
            carrierReceipt.accept(pendingBalance.sample());
    }

    void beginWithdrawal(ItemKey key, int before) {
        beginWithdrawal(key, before, null);
    }

    void beginWithdrawal(ItemKey key, int before, UnifiedStorageBridge.Ae2Snapshot snapshot) {
        beginWithdrawal(key, before, snapshot, null);
    }

    void beginWithdrawal(ItemKey key, int before, UnifiedStorageBridge.Ae2Snapshot snapshot,
                         UnifiedStorageBridge.Ae2Transfer transfer) {
        withdrawalBefore = snapshot;
        ae2Transfer = transfer;
        ae2LastKey = key;
        ae2CursorUnits = 0;
        ae2Returning = false;
        syncWaitTicks = 0;
        ae2ConfirmTicks = 0;
        ae2LastInvCount = before;
        ae2PacketsSent += transfer == null ? 1 : transfer.packets();
        com.gtnhrts.FailureLog.event("AE2_PENDING " + chestPos + " before=" + before + " item=" + key.displayName);
        ae2CooldownTicks = transfer != null && transfer.cursor() && !key.isFluid() ? 0 : 2;
    }

    /** 背包界面会关闭后台终端。旧点击不能重放，也不能把本次没取完的所有物料记成缺货。 */
    Status resumeInterruptedTerminal(int currentCount, boolean safeToOpen) {
        clicker.clear();
        if (unconfirmed) return Status.FAILED;
        if (ae2LastKey != null && !confirmWithdrawal(currentCount, null)) return Status.RUNNING;
        if (unconfirmed) return Status.FAILED;
        if (!safeToOpen) {
            if (++ae2WindowWait < AE2_SYNC_TIMEOUT_TICKS) return Status.RUNNING;
            failureReason = "AE2 取料中断，请放下光标物品并关闭其他窗口后继续 @" + chestPos;
            return Status.FAILED;
        }
        if (remainingToTake.values().stream().noneMatch(n -> n > 0)) return Status.DONE;
        if (ae2ReopensWithoutProgress >= 2) {
            failureReason = "AE2 取料窗口连续中断，请检查终端后继续 @" + chestPos + " " + requestedMaterial();
            return Status.FAILED;
        }
        ae2ReopensWithoutProgress++;
        reopenAttempts++;
        fetchWindow = null;
        ae2WindowWait = ae2CooldownTicks = syncWaitTicks = postFetchSettleTicks = 0;
        repository.reset();
        ae2PriorRevision = 0;
        walkAction = WalkAndOpenAction.storage(chestPos,
                com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.storage", "Storage"), nextTargetHint);
        phase = Phase.INIT;
        com.gtnhrts.FailureLog.event("AE2 窗口中断，回到原终端续取 @" + chestPos + " 剩余=" + remainingToTake);
        return Status.RUNNING;
    }

    /** A closed window does not cancel an already sent packet. Never retransmit while pending. */
    boolean confirmWithdrawal(int currentCount, UnifiedStorageBridge.Ae2Snapshot latest) {
        int gained = currentCount - ae2LastInvCount;
        if (ae2Transfer != null && ae2Transfer.cursor() && ae2CursorUnits == 0) {
            if (++ae2ConfirmTicks < AE2_SYNC_TIMEOUT_TICKS) return false;
            unknown("AE2 取料光标未确认，请核对终端和背包");
            return true;
        }
        if (gained > 0) {
            ae2ReopensWithoutProgress = 0;
            int need = remainingToTake.getOrDefault(ae2LastKey, 0);
            if (!ae2LastKey.isFluid()) {
                if (ae2CursorUnits > 0 && gained >= ae2CursorUnits) {
                    gained = ae2CursorUnits;
                } else if (gained > need && latest != null && withdrawalBefore != null) {
                    // Shift-click skips the cursor. Require a fresh matching network debit
                    // before separating an unrelated pickup from the inventory increase.
                    if (matchingAeDebit(latest, need)) gained = need;
                    else if (++ae2ConfirmTicks < AE2_SYNC_TIMEOUT_TICKS) return false;
                }
            }
            if ((ae2CursorUnits > 0 && ae2CursorUnits != gained)
                    || ((directFetch || !ae2LastKey.isFluid()) && gained > need)) {
                unknown("AE2 背包增量与请求不符，请核对 " + ae2LastKey.displayName);
                return true;
            }
            com.gtnhrts.FailureLog.event("AE2_CONFIRMED " + chestPos + " gained=" + gained + " requested=" + need);
            if (ae2Transfer != null && !ae2LastKey.isFluid()) repository.withdrew(ae2Transfer.sample(), gained);
            creditPickup(Source.AE2, ae2LastKey, gained, currentCount - ae2LastInvCount, sourceSlotIndex());
        } else {
            if (++ae2ConfirmTicks < AE2_SYNC_TIMEOUT_TICKS) return false;
            unknown("AE2 取料后 " + ae2ConfirmTicks + " tick 未确认到账，请核对 " + ae2LastKey.displayName);
            return true;
        }
        ae2LastKey = null;
        ae2Transfer = null;
        withdrawalBefore = null;
        ae2LastInvCount = -1;
        return true;
    }

    private boolean matchingAeDebit(UnifiedStorageBridge.Ae2Snapshot latest, int gain) {
        return latest != null && latest.available() && withdrawalBefore != null
                && latest.inventoryRevision() > withdrawalBefore.inventoryRevision()
                && new TransferBalance(remainingUnits(ae2LastKey), gain,
                        ae2Total(withdrawalBefore) - ae2Total(latest)).paired() > 0;
    }

    private long ae2Total(UnifiedStorageBridge.Ae2Snapshot snapshot) {
        long count = 0;
        for (var row : snapshot.entries())
            if (row.count > 0 && ItemKeyAdapter.stackMatches(row.template, ae2LastKey)) count += row.count;
        return count;
    }

    private static int playerSlotRoom(Slot slot, ItemStack sample) {
        if (!slot.isItemValid(sample)) return 0;
        int limit = Math.min(slot.getSlotStackLimit(), sample.getMaxStackSize());
        ItemStack existing = slot.getStack();
        if (existing == null) return Math.max(0, limit);
        return existing.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(existing, sample)
                ? Math.max(0, limit - existing.stackSize) : 0;
    }

    private static Slot findPlayerDestinationSlot(ContainerSlotAdapter slots, ItemStack sample) {
        Slot empty = null;
        for (Slot s : slots.playerSlots) {
            if (playerSlotRoom(s, sample) <= 0) continue;
            if (s.getHasStack()) return s;
            if (empty == null) empty = s;
        }
        return empty;
    }

    private boolean canReturnHere(Minecraft mc) {
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        return StorageAccessConfig.get().isStorageWritable(chestPos, feet)
                && !StationRegistry.get().isAutomationBufferStorage(mc.theWorld, chestPos);
    }

    /** JABBA 整组点击最多取一组，最后一组可能不足整组。 */
    static boolean takeBarrelStack(int needed, int space, int available, int maxStack) {
        int amount = Math.min(available, maxStack);
        return amount > 0 && needed >= amount && space >= amount;
    }

    private int barrelWalkTicks;
    private int expectedBarrelUnits, barrelBefore, barrelUnit;
    private TileEntity barrelSource;
    private ItemStack barrelSample;
    private FunctionalDrawer.RepeatGuard barrelSync;

    private Status finishBarrel(Minecraft mc) {
        NavigationEngine.get().cancel();
        StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
        if (!fetchedAnything && !thermalWarning.isEmpty()) return thermalFailure();
        return Status.DONE;
    }

    private Status tickBarrel(Minecraft mc) {
        // 左击后先等背包同步，最后一组取完时桶可能已经变空。
        if (drawerLastKey != null) {
            int gain = receivedStock(mc, drawerLastKey) - drawerLastInvCount;
            if (gain < expectedBarrelUnits) {
                var live = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
                var view = live == barrelSource && live != null && !live.isInvalid()
                        ? UnifiedStorageBridge.readJabbaBarrel(live) : null;
                boolean same = view != null && ClickPrediction.sameKind(view.template, barrelSample);
                long debit = same ? (long) (barrelBefore - view.count) * barrelUnit : -1;
                var balance = new TransferBalance(expectedBarrelUnits, gain, debit);
                ++drawerPendingSyncTicks;
                boolean fresh = barrelSync.elapsed(FunctionalDrawer.serverTick(mc));
                if (balance.paired() == 0 && fresh && drawerPendingSyncTicks >= 40) {
                    ProductionRecorder.transferStep("BARREL_UNCHANGED", chestPos, drawerLastKey,
                            "requested=" + expectedBarrelUnits + " stock=" + barrelBefore);
                    drawerLastKey = null;
                    bulk = null;
                    drawerPendingSyncTicks = 0;
                    if (stopAfterTransfer || ++drawerMisses > 1) return finishBarrel(mc);
                    return Status.RUNNING;
                }
                if (balance.paired() <= 0 || gain % barrelUnit != 0 || drawerPendingSyncTicks < 4) {
                    if (drawerPendingSyncTicks < 40) return Status.RUNNING;
                    return unknown("木桶取物未核实 " + drawerLastKey.displayName + " 需=" + expectedBarrelUnits
                            + " 背包增=" + gain + " 桶减少=" + (same ? debit : "?"));
                }
            }
            drawerMisses = 0;
            if (bulk != null && bulk.needsReturn(gain)) {
                drawerLastKey = null;
                drawerPendingSyncTicks = 0;
                return Status.RUNNING;
            }
            bulk = null;
            if (directFetch && gain > remainingUnits(drawerLastKey))
                return unknown("木桶实收超出请求，请核对 " + drawerLastKey.displayName);
            creditPickup(Source.BARREL, drawerLastKey, gain, gain, sourceSlotIndex(), gain / barrelUnit);
            drawerLastKey = null;
            drawerPendingSyncTicks = 0;
        }
        var tile = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
        var stored = UnifiedStorageBridge.readJabbaBarrel(tile);
        if (stored == null || mc.thePlayer.capabilities.isCreativeMode || mc.getNetHandler() == null
                || HeadlessContainerHelper.isServerContainerOpen(mc)) return finishBarrel(mc);
        ItemStack sample = stored.template;
        for (var entry : remainingToTake.entrySet()) {
            ItemKey key = entry.getKey();
            int need = entry.getValue();
            if (need <= 0 || !ItemKeyAdapter.stackMatches(sample, key) || !permittedStack(key, sample)
                    || !canCarry(mc, sample)) continue;
            int units = 1;
            if (key.isFluid()) {
                FluidStack fluid = ItemKeyAdapter.getContainedFluid(sample);
                if (fluid == null || fluid.amount <= 0 || !fitsPortion(key, sample, need)) continue;
                units = fluid.amount;
                need = carriersNeeded(key, need, units);
                if (reservedSolidItems != null) {
                    int hold = ProductionJob.FluidContainerReservationPolicy.countMatchingSolidReservation(
                            reservedSolidItems, ItemKeyAdapter.fromStack(sample));
                    need = Math.min(need, stored.count - hold);
                }
                if (need <= 0) continue;
            }
            int space = countPlayerMainInvSpaceFor(mc, sample);
            if (space <= 0) {
                stoppedByInventorySpace = true;
                if (fetchedAnything) return finishBarrel(mc);
                failureReason = "Player inventory full while fetching from JABBA @" + chestPos;
                return Status.FAILED;
            }
            if (!WithdrawCapPolicy.canSendNextWithdraw(drawerClicksDone)) {
                hitWithdrawPacketCap = true;
                return finishBarrel(mc);
            }
            var aim = InputOverrideHandler.findReachableBlockHit(mc, chestPos);
            if (aim == null) {
                if (++barrelWalkTicks > 300 || (barrelWalkTicks > 1 && !NavigationEngine.get().isBusy()))
                    return finishBarrel(mc);
                if (barrelWalkTicks == 1 && !WalkAndOpenAction.walkToVisibleStand(mc, chestPos, nextTargetHint))
                    return finishBarrel(mc);
                return Status.RUNNING;
            }
            if (barrelWalkTicks > 0) NavigationEngine.get().cancel();
            barrelWalkTicks = 0;
            Boolean reversed = UnifiedStorageBridge.jabbaReverseClick();
            if (reversed == null) return finishBarrel(mc);
            // 避免使用可瞬间破坏桶的工具。只点一下并立即取消挖掘。
            for (int i = 0; i < 9; i++) {
                if (mc.thePlayer.inventory.mainInventory[i] == null
                        && !com.gtnhrts.production.execution.TaskManager.isReservedProductionHotbarSlot(i)) {
                    mc.thePlayer.inventory.currentItem = i;
                    break;
                }
            }
            mc.playerController.updateController();
            if (mc.theWorld.getBlock(chestPos.x, chestPos.y, chestPos.z).getPlayerRelativeBlockHardness(
                    mc.thePlayer, mc.theWorld, chestPos.x, chestPos.y, chestPos.z) >= 1) return finishBarrel(mc);
            // 管道可能在点击生效前补货。独立请求只在整组也不会超量时使用整组点击。
            int maxStack = sample.getMaxStackSize();
            boolean fullStack = takeBarrelStack(need, space, directFetch ? maxStack : stored.count, maxStack);
            if (outputCell == null && drainCarrier == null && !fullStack && canReturnHere(mc))
                bulk = BulkStorageReturn.plan(mc, chestPos, tile, -1, key, sample, need,
                        Math.min(stored.count, maxStack), space);
            fullStack |= bulk != null;
            expectedBarrelUnits = units * (fullStack ? Math.min(stored.count, maxStack) : 1);
            boolean sneak = reversed == fullStack;
            boolean previous = mc.thePlayer.isSneaking();
            barrelSample = sample.copy();
            barrelBefore = stored.count;
            barrelSource = tile;
            barrelUnit = units;
            barrelSync = new FunctionalDrawer.RepeatGuard(FunctionalDrawer.serverTick(mc));
            drawerLastKey = key;
            drawerLastInvCount = receivedStock(mc, key);
            if (sneak != previous) mc.getNetHandler().addToSendQueue(
                    new net.minecraft.network.play.client.C0BPacketEntityAction(mc.thePlayer, sneak ? 1 : 2));
            try {
                mc.playerController.clickBlock(chestPos.x, chestPos.y, chestPos.z, aim.hit.sideHit);
                mc.playerController.resetBlockRemoving();
                drawerClicksDone++;
            } finally {
                if (sneak != previous) mc.getNetHandler().addToSendQueue(
                        new net.minecraft.network.play.client.C0BPacketEntityAction(mc.thePlayer, previous ? 1 : 2));
            }
            return Status.RUNNING;
        }
        return finishBarrel(mc);
    }

    /** 自动灌装不能指定毫桶数。按容器容量或 Forge 的具体配对验证，避免按一桶估算多取。 */
    static boolean fitsAutomaticFill(ItemStack stack, FluidStack liquid, int need) {
        if (liquid == null || stack == null || need <= 0) return false;
        if (ItemKeyAdapter.isPartialFluidContainer(stack))
            return ItemKeyAdapter.getContainerCapacity(stack) <= need;
        ItemStack sample = stack.copy();
        sample.stackSize = 1;
        FluidStack filled = ItemKeyAdapter.getContainedFluid(FluidContainerRegistry.fillFluidContainer(liquid.copy(), sample));
        return filled != null && filled.isFluidEqual(liquid) && filled.amount > 0 && filled.amount <= need;
    }

    private boolean fitsTankFill(ItemStack stack, FluidStack liquid, int need) {
        if (!externalInputs.isEmpty() && liquid != null && liquid.getFluid() != null) {
            var port = externalInputs.get(ItemKey.fluid(liquid.getFluid().getName()));
            if (port != null) {
                if (port.tank && !ItemKeyAdapter.isPartialFluidContainer(stack)) return false;
                return fitsAutomaticFill(stack, liquid, need) || liquid.amount > 0 && liquid.amount <= need
                        && ItemKeyAdapter.isPartialFluidContainer(stack);
            }
        }
        if (!directFetch || fitsAutomaticFill(stack, liquid, need)) return true;
        // 产线小额出液只有在整罐液量不超过本单可取增量时才能直接抽取，原有库存受保护。
        return lineTank != null && liquid != null && liquid.amount > 0 && liquid.amount <= need
                && ItemKeyAdapter.isPartialFluidContainer(stack) && ItemKeyAdapter.isEmptyFluidContainer(stack);
    }

    int findEmptyFluidContainerPlayerInvSlot(Minecraft mc, FluidStack fluid, int need, boolean column) {
        var source = column ? TankContainerFill.Source.COLUMN : TankContainerFill.Source.STANDALONE;
        long bestScore = -1;
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        int fallback = -1;
        int noRoom = -1;
        boolean hasRoom = ProductionInventory.freeSlots(mc) > 0;
        int limit = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(inv.length);
        var pending = new LinkedHashMap<>(playerReservations);
        for (int i = 0; i < limit; i++) {
            ItemStack st = inv[i];
            if (ProductionInventory.availableInStack(st, pending) <= 0 || !FluidCarrierChoice.enabled(st)) continue;
            boolean large = source.allowsLargeCell(st);
            if (large && (lineTank != null || !externalInputs.isEmpty()
                    || directFetch && TankContainerFill.bulkFillAmount(st, fluid, need, source) > need)) continue;
            var mode = TankContainerFill.check(st, fluid, source, filled -> canCarry(mc, filled)
                    && (!large || directFetch || fitsPortion(ItemKeyAdapter.fromFluid(fluid), filled, need)));
            if (mode == TankContainerFill.UNAVAILABLE || !large && !fitsTankFill(st, fluid, need)) continue;
            if (!hasRoom && st.stackSize > 1) {
                if (noRoom < 0) noRoom = i;
                continue;
            }
            int fill = large ? TankContainerFill.bulkFillAmount(st, fluid, need, source)
                    : FluidGuiHelper.simulatedFillMb(st, fluid);
            long score = FluidCarrierChoice.tankScore(st, fill, need, directFetch);
            if (score > bestScore) {
                fallback = i;
                bestScore = score;
            }
        }
        return fallback >= 0 ? fallback : noRoom;
    }

    /** 旧灌装槽只收空容器，双向液面须能完整预演续装。 */
    Slot findEmptyFluidContainerGuiSlot(Minecraft mc, ContainerSlotAdapter slots, FluidStack fluid, int need,
            com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler surface, TileEntity tile) {
        Slot best = null;
        long bestScore = -1;
        boolean bestExactStack = false;
        var pending = new LinkedHashMap<>(playerReservations);
        for (Slot ps : slots.playerSlots) {
            ItemStack st = ps.getStack();
            int available = ProductionInventory.availableInStack(st, pending);
            if (available <= 0 || !ps.canTakeStack(mc.thePlayer) || !FluidCarrierChoice.enabled(st)) continue;
            boolean bulk = ItemKeyAdapter.isBulkFluidCarrier(st);
            boolean refill = !ItemKeyAdapter.isEmptyFluidContainer(st);
            boolean allowSurplus = bulk && !directFetch && lineTank == null && externalInputs.isEmpty();
            if (refill && (!bulk || !GtTankClick.canTake(tile, surface, st, allowSurplus ? Integer.MAX_VALUE : need))) continue;
            var fit = FluidGuiHelper.drainFit(slots, ps, fluid, refill);
            if (fit.room() <= 0 || !canCarry(mc, fit.filled())) continue;
            if (refill && (!externalInputs.isEmpty() || !FluidGuiHelper.canReturnRefill(slots, ps, fit.filled()))) continue;
            if (!allowSurplus && fit.unitMb() > need && (bulk || directFetch || !externalInputs.isEmpty())) continue;
            if ((directFetch || !externalInputs.isEmpty()) && !bulk && !fitsTankFill(st, fluid, need)) continue;
            if (bulk) {
                if (!directFetch && !fitsPortion(ItemKey.fluid(fluid.getFluid().getName()), fit.filled(), need)) continue;
                if (TankContainerFill.bulkFillAmount(st, fluid, need, false) != fit.unitMb()) continue;
            } else if (TankContainerFill.check(st, fluid, false) == TankContainerFill.UNAVAILABLE) continue;
            long score = FluidCarrierChoice.tankScore(st, fit.unitMb(), need, directFetch);
            // 重开时优先复用已经拆好的一叠，不改变容器优先级和预留量。
            int usable = Math.min(available, fit.room());
            boolean exactStack = surface != null && usable == st.stackSize
                    && st.stackSize == carriersNeeded(ItemKey.fluid(fluid.getFluid().getName()), need, fit.unitMb())
                    && (long) st.stackSize * fit.unitMb() <= fluid.amount;
            if (score > bestScore || score == bestScore && exactStack && !bestExactStack) {
                best = ps;
                bestScore = score;
                bestExactStack = exactStack;
                availableEmptyCount = usable;
            }
        }
        if (best == null) availableEmptyCount = 0;
        return best;
    }

    private static int countPlayerSpaceFor(ContainerSlotAdapter slots, ItemStack sample) {
        int space = 0;
        for (Slot s : slots.playerSlots) space += playerSlotRoom(s, sample);
        return space;
    }

    /** 统计当前打开容器视图中玩家背包区域的空白槽位数量。 */
    private static int countEmptyPlayerSlots(ContainerSlotAdapter slots) {
        if (slots == null || slots.playerSlots == null) return 0;
        int empty = 0;
        for (Slot s : slots.playerSlots) {
            if (s != null && !s.getHasStack()) empty++;
        }
        return empty;
    }

    Status drawerSkipped(StorageDrawerBridge.TakeResult click) {
        drawerNotSent = true;
        String reason = click.reason() + " @" + chestPos;
        com.gtnhrts.FailureLog.event("跳过抽屉取料 " + click + " " + reason);
        failureReason = reason;
        return Status.FAILED;
    }

    private int nextDrawerSlot(Minecraft mc, TileEntity te) {
        for (var req : remainingToTake.entrySet()) {
            if (req.getValue() <= 0) continue;
            var choice = chooseDrawerSlot(mc, te, req.getKey(), req.getValue());
            if (choice != null) return choice.match().slotIndex;
        }
        return -1;
    }

    /** 判断玩家当前位置是否处于储物抽屉正面合法点击与掉落物自动吸附拾取范围内。 */
    private boolean isWithinDrawerReach(Minecraft mc, TileEntity te) {
        return withinDrawerReach(mc, chestPos, te, FunctionalDrawer.isDrawer(te) ? nextDrawerSlot(mc, te) : -1,
                drawerRepositionedToExactFront);
    }

    static boolean withinDrawerReach(Minecraft mc, BlockPos3 chestPos, TileEntity te, int slot, boolean exact) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return false;
        if (FunctionalDrawer.isDrawer(te)) {
            if (slot < 0) return true;
            var nav = NavigationEngine.get();
            var player = mc.thePlayer;
            // 降高度途中短暂命中也不能提前取消飞行，否则下一刻可能已滑出目标格。
            return !nav.settlingFlight(mc) && (!nav.isActuallyFlying(mc)
                    || com.gtnhrts.navigation.pathing.FlightMotion.settled(
                    Math.hypot(player.motionX, player.motionZ), player.motionY))
                    && FunctionalDrawer.aim(mc, chestPos, te, slot) != null;
        }
        int side = StorageDrawerBridge.getFrontSide(te);
        ForgeDirection fd = ForgeDirection.getOrientation(side);
        int offX = fd.offsetY == 0 ? fd.offsetX : 0;
        int offZ = fd.offsetY == 0 ? fd.offsetZ : 0;
        BlockPos3 exactFront = computeExactDrawerFrontStandPos(mc, te, chestPos);
        boolean blocked = isStandTileBlocked(mc, exactFront);
        // 始终对齐落脚层。重新瞄准时必须到正前方，不能在斜角提前取消导航。
        if (side < 2 || side > 5 || !reachedDrawerFront(exact, blocked,
                InputOverrideHandler.getPlayerFeet(mc.thePlayer), exactFront))
            return false;
        double feetY = mc.thePlayer.boundingBox != null
                ? mc.thePlayer.boundingBox.minY
                : (mc.thePlayer.posY - mc.thePlayer.yOffset);
        return DrawerReachPolicy.isWithinDrawerPickupReach(
                mc.thePlayer.posX, feetY, mc.thePlayer.posZ,
                chestPos.x, chestPos.y, chestPos.z,
                offX, offZ, exactFront.y, blocked);
    }

    /** 向储物抽屉正前方地面落脚格派发自动寻路目标（若正前方被挡则退化为半径 1 近邻目标）。 */
    private void dispatchWalkToDrawerFront(Minecraft mc, TileEntity te) {
        approachDrawer(mc, chestPos, te, FunctionalDrawer.isDrawer(te) ? nextDrawerSlot(mc, te) : -1);
    }

    static void approachDrawer(Minecraft mc, BlockPos3 chestPos, TileEntity te, int slot) {
        if (FunctionalDrawer.isDrawer(te)) {
            var stand = FunctionalDrawer.standForTake(mc, chestPos, te, slot);
            if (stand != null) {
                NavigationEngine.get().approach(Goals.block(stand), RtsConfig.allowPathBreakBlocks,
                        RtsConfig.allowPathPlaceBlocks, false);
                return;
            }
        }
        BlockPos3 exactFront = computeExactDrawerFrontStandPos(mc, te, chestPos);
        var goal = isStandTileBlocked(mc, exactFront) ? new Goals.GoalNear(exactFront, 1) : Goals.block(exactFront);
        NavigationEngine.get().approach(goal, RtsConfig.allowPathBreakBlocks, RtsConfig.allowPathPlaceBlocks);
    }

    /** 检查候选站位格脚部或头部两格空间是否被阻挡移动的实体方块占据。 */
    private static boolean isStandTileBlocked(Minecraft mc, BlockPos3 stand) {
        if (mc == null || mc.theWorld == null || stand == null) return false;
        net.minecraft.block.Block b0 = mc.theWorld.getBlock(stand.x, stand.y, stand.z);
        net.minecraft.block.Block b1 = mc.theWorld.getBlock(stand.x, stand.y + 1, stand.z);
        boolean block0 = b0 != null && !b0.isAir(mc.theWorld, stand.x, stand.y, stand.z) && b0.getMaterial().blocksMovement();
        boolean block1 = b1 != null && !b1.isAir(mc.theWorld, stand.x, stand.y + 1, stand.z) && b1.getMaterial().blocksMovement();
        return block0 || block1;
    }

    /** 计算储物抽屉正前方一格对应的地面落脚坐标（兼容架设在墙面高处的多层抽屉墙，自动向下寻找实心落脚地板）。 */
    private static BlockPos3 computeExactDrawerFrontStandPos(Minecraft mc, TileEntity te, BlockPos3 chestPos) {
        int side = StorageDrawerBridge.getFrontSide(te);
        ForgeDirection fd = ForgeDirection.getOrientation(side);
        int offX = fd.offsetY == 0 ? fd.offsetX : 0;
        int offZ = fd.offsetY == 0 ? fd.offsetZ : 0;
        int fx = chestPos.x + offX;
        int fz = chestPos.z + offZ;
        int fy = chestPos.y;
        if (mc != null && mc.theWorld != null) {
            int minDrop = Math.max(1, chestPos.y - 4);
            while (fy > minDrop && mc.theWorld.isAirBlock(fx, fy - 1, fz)) {
                fy--;
            }
        }
        return new BlockPos3(fx, fy, fz);
    }

    public static int computeDrawerApproachRadius(BlockPos3 nextTargetHint) {
        return (nextTargetHint != null && !WorldStation.isZeroWalkVirtualStorage(nextTargetHint)) ? 1 : 2;
    }

    /**
     * 面向 {@code DRAWER_WALK} 的纯 Java 落脚点偏移策略：在严格保持处于 {@code TileEntityDrawers.onBlockClicked}
     * 合法触及半径内的前提下，将抽屉正前方的落脚格向 {@code nextTargetHint} 侧向/外侧微调最多 1 格。
     */
    public static BlockPos3 biasDrawerStandGoal(BlockPos3 frontStandPos,
                                                BlockPos3 drawerPos,
                                                int frontOffsetX,
                                                int frontOffsetZ,
                                                BlockPos3 nextTargetHint) {
        if (frontStandPos == null || drawerPos == null
                || nextTargetHint == null || WorldStation.isZeroWalkVirtualStorage(nextTargetHint)) {
            return frontStandPos;
        }
        int hx = nextTargetHint.x - frontStandPos.x;
        int hz = nextTargetHint.z - frontStandPos.z;
        int tx = (frontOffsetX == 0) ? Integer.signum(hx) : 0;
        int tz = (frontOffsetZ == 0) ? Integer.signum(hz) : 0;
        int ox = (hx * frontOffsetX > 1) ? Integer.signum(frontOffsetX) : 0;
        int oz = (hz * frontOffsetZ > 1) ? Integer.signum(frontOffsetZ) : 0;
        if (tx == 0 && tz == 0 && ox == 0 && oz == 0) {
            return frontStandPos;
        }
        BlockPos3 cand = new BlockPos3(frontStandPos.x + tx + ox, frontStandPos.y, frontStandPos.z + tz + oz);
        double dx = (double) cand.x - (double) drawerPos.x;
        double dy = (double) cand.y - ((double) drawerPos.y - 1.0D);
        double dz = (double) cand.z - (double) drawerPos.z;
        if (dx * dx + dy * dy + dz * dz <= 18.0D) {
            return cand;
        }
        return frontStandPos;
    }

    static int countInPlayerMainInv(Minecraft mc, ItemKey key) {
        if (mc == null || mc.thePlayer == null || key == null) return 0;
        int total = 0;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (st == null || st.stackSize <= 0) continue;
            // FIX-010：统计背包已获取数量时忽略已无法用于合成的残损工具，确保真正取出健康的可用工具
            if (ToolSet1710.isUnusableForCrafting(st)) continue;
            if (!ItemKeyAdapter.stackMatches(st, key)) continue;
            if (key.isFluid()) {
                net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
                if (fs != null) total = (int) Math.min(Integer.MAX_VALUE, total + (long) fs.amount * st.stackSize);
            } else {
                total += st.stackSize;
            }
        }
        return total;
    }

    /** 统计箱内固体物品映射中与 {@code target} 匹配的总数量（FIX-040）。 */
    private static int countMatchingKeysInMap(Map<ItemKey, Integer> map, ItemKey target) {
        if (map == null || map.isEmpty() || target == null) return 0;
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            ItemKey k = e.getKey();
            int v = e.getValue() != null ? e.getValue() : 0;
            if (k != null && v > 0 && (k.matches(target) || target.matches(k))) {
                sum += v;
            }
        }
        return sum;
    }

    private static int countPlayerMainInvSpaceFor(Minecraft mc, ItemStack sample) {
        if (mc == null || mc.thePlayer == null || sample == null) return 0;
        int maxStack = Math.max(1, sample.getMaxStackSize());
        int space = 0;
        for (ItemStack cur : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (cur == null) {
                space += maxStack;
            } else if (cur.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(cur, sample)
                    && cur.stackSize < maxStack) {
                space += (maxStack - cur.stackSize);
            }
        }
        return space;
    }

    @Override
    public String diagnosticDetail() {
        return "取物 chest=" + chestPos + " phase=" + phase
                + (containerSession != null ? "(" + containerSession.phase() + ")" : "")
                + (totalFetchedCount == 0 ? " 跳过=" + skipReason() : "")
                + " 实收=" + totalFetchedCount + " 本次点击=" + drawerClicksDone
                + " 待取=" + remainingToTake.entrySet()
                + " last=" + lastSolidKey + " move=" + lastSolidMoveSize + " stockBefore=" + stockBeforeSolidMove
                + " reopen=" + reopenAttempts + " syncWait=" + windowSyncTicks;
    }

    @Override
    public String getStatusText() {
        if (fluidRecheck != null) return fluidRecheck.status();
        if (requestTable != null) return requestTable.status();
        if (ae2ReopensWithoutProgress > 0 && !closeRequested) {
            return com.gtnhrts.client.RtsI18n.zhEn("正在从原 AE2 终端续取 · ", "Resuming AE2 withdrawal · ")
                    + requestedMaterial();
        }
        if (StationRegistry.AE2_WIRELESS_POS.equals(chestPos) || (chestPos != null && chestPos.y < -500)) {
            return com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.fetching_ae2", "Fetching materials from AE2 Wireless Terminal");
        }
        if (phase == Phase.CONTAINER_SESSION && containerSession != null
                && containerSession.phase() == ContainerInteractionSession.Phase.OPENING) {
            String text = containerSession.statusText();
            if (text != null && !text.isEmpty()) return text;
        }
        if (phase == Phase.DRAWER_WALK) {
            return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.walking", "Walking to %s @%s",
                    com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.storage_drawer", "Storage Drawer"), chestPos);
        }
        return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.fetching", "Fetching materials from Storage @%s", chestPos);
    }

    /** 当前容器会话结束后冻结的实移结果，进行中返回 null。 */
    InteractionResult sessionResult() {
        return containerSession == null ? null : containerSession.result();
    }

    @Override
    public String getFailureReason() {
        if (stoppedByInventorySpace && !fetchedAnything && !failureReason.isEmpty()) return skipReason();
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        correctedPickup = null;
        if (drawerRefresh != null) drawerRefresh.cancel();
        drawerRefresh = null;
        if (bulk != null) bulk.restore(mc);
        if (fluidRecheck != null) fluidRecheck.cancel(mc);
        if (fluidDrawer != null) fluidDrawer.cancel(mc);
        if (!withdrewFromWindow && pendingBalance == null && hasPendingTransfer() && ae2LastKey == null && ae2Fluid == null)
            StationRegistry.get().invalidateStorageSnapshot(chestPos);
        if (requestTable != null) requestTable.cancel(mc);
        else if (containerSession != null) containerSession.cancel(mc);
        else if (walkAction != null) walkAction.cancel(mc);
        NavigationEngine.get().cancel();
        clicker.clear();
        HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        if (containerSession == null) HeadlessContainerHelper.closeServerContainerSafely(mc);
    }

    @Override public boolean needsEmptySlotForCover() {
        return walkAction != null && walkAction.needsEmptySlotForCover();
    }
}
