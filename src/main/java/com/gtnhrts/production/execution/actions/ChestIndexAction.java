package com.gtnhrts.production.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.compat.BackpackStorageBridge;
import com.gtnhrts.compat.FindItBridge;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 带本地持久化磁盘缓存的纯客户端按需仓储索引器：
 * <ul>
 *   <li>仅打开尚未收录进 {@link StationRegistry} 本地缓存的存储容器
 *       （或通过 {@link FindItBridge} / AE2 无线终端刷新被显式标记为缓存过期的容器）；</li>
 *   <li>支持零走位原地索引玩家已绑定的 {@code AE2_WIRELESS_POS} 无线终端：
 *       发送合法右键点击并等待 {@code GuiMEMonitorable} 的实时 {@code ItemRepo} 同步完毕；</li>
 *   <li>当提供了缺失物品提示列表时，调用 GTNH 内置的 {@code FindIt}（按 {@code Y} 键搜索）
 *       精准定位存有缺失材料的附近箱子，优先前往这些精确坐标，并在找齐缺失材料后立即提前结束；</li>
 *   <li>每读取完一个容器立即刷盘保存至 {@code config/gtnhrts/storage_cache/}，
 *       确保后续任务与下次启动游戏都无需重复翻箱倒柜。</li>
 * </ul>
 */
public final class ChestIndexAction {

    /**
     * 可无头测试的纯 Java 动态贪心最近邻寻路辅助类（零 Minecraft 运行时依赖）。
     *
     * <p>优先级分层：
     * <ol>
     *   <li>{@link WorldStation#AE2_WIRELESS_POS}（零走位原地读取！）</li>
     *   <li>FindIt 高亮命中的优先容器（同层内按最近邻排序）</li>
     *   <li>其余尚未缓存的容器（同层内按最近邻排序）</li>
     * </ol>
     */
    public static final class Routing {
        private Routing() {}

        /**
         * 带温和跨层惩罚的欧氏距离平方代价函数：当高差 {@code |dy| > 2} 时施加额外惩罚，
         * 确保先顺手开完同一楼层（{@code |dy| <= 2}）叠放的所有箱子/抽屉，再爬楼梯去其他楼层。
         */
        public static double travelScore(BlockPos3 from, BlockPos3 to) {
            if (to == null) return Double.MAX_VALUE;
            if (WorldStation.isZeroWalkVirtualStorage(to)) return 0.0D;
            if (from == null || WorldStation.isZeroWalkVirtualStorage(from)) return 0.0D;
            double dx = (double) to.x - (double) from.x;
            double dy = (double) to.y - (double) from.y;
            double dz = (double) to.z - (double) from.z;
            double absDy = Math.abs(dy);
            double floorPenalty = absDy > 2.0D ? (absDy - 2.0D) * (absDy - 2.0D) * 3.0D : 0.0D;
            return dx * dx + dy * dy + dz * dz + floorPenalty;
        }

        private static int compareCoords(BlockPos3 a, BlockPos3 b) {
            if (a == b) return 0;
            if (a == null) return 1;
            if (b == null) return -1;
            int cmp = Integer.compare(a.x, b.x);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(a.y, b.y);
            if (cmp != 0) return cmp;
            return Integer.compare(a.z, b.z);
        }

        public static int pickNearestIndex(List<BlockPos3> candidates, BlockPos3 currentPos) {
            return pickNearestIndex(candidates, currentPos, null);
        }

        public static int pickNearestIndex(List<BlockPos3> candidates,
                                           BlockPos3 currentPos,
                                           Set<BlockPos3> priorityPositions) {
            if (candidates == null || candidates.isEmpty()) return -1;
            int bestIdx = -1;
            int bestTier = Integer.MAX_VALUE;
            double bestScore = Double.MAX_VALUE;
            BlockPos3 bestPos = null;
            boolean hasPriority = priorityPositions != null && !priorityPositions.isEmpty();

            for (int i = 0; i < candidates.size(); i++) {
                BlockPos3 pos = candidates.get(i);
                if (pos == null) continue;
                int tier;
                if (WorldStation.isZeroWalkVirtualStorage(pos)) {
                    tier = 0;
                } else if (hasPriority && priorityPositions.contains(pos)) {
                    tier = 1;
                } else {
                    tier = 2;
                }
                if (tier > bestTier) continue;
                double score = (tier == 0)
                        ? (WorldStation.AE2_WIRELESS_POS.equals(pos) ? -1.0D : 0.0D)
                        : travelScore(currentPos, pos);
                if (tier < bestTier
                        || score < bestScore - 1.0E-9D
                        || (Math.abs(score - bestScore) <= 1.0E-9D && compareCoords(pos, bestPos) < 0)) {
                    bestIdx = i;
                    bestTier = tier;
                    bestScore = score;
                    bestPos = pos;
                }
            }
            return bestIdx;
        }

        public static List<BlockPos3> sortNearestNeighbor(List<BlockPos3> positions, BlockPos3 startPos) {
            return sortNearestNeighbor(positions, startPos, null);
        }

        public static List<BlockPos3> sortNearestNeighbor(List<BlockPos3> positions,
                                                          BlockPos3 startPos,
                                                          Set<BlockPos3> priorityPositions) {
            if (positions == null || positions.isEmpty()) return Collections.emptyList();
            List<BlockPos3> remaining = new ArrayList<>(positions.size());
            Set<BlockPos3> seen = new HashSet<>();
            for (BlockPos3 p : positions) {
                if (p != null && seen.add(p)) {
                    remaining.add(p);
                }
            }
            List<BlockPos3> ordered = new ArrayList<>(remaining.size());
            BlockPos3 cur = startPos;
            while (!remaining.isEmpty()) {
                int idx = pickNearestIndex(remaining, cur, priorityPositions);
                if (idx < 0) break;
                BlockPos3 next = remaining.remove(idx);
                ordered.add(next);
                if (!WorldStation.isZeroWalkVirtualStorage(next)) {
                    cur = next;
                }
            }
            return ordered;
        }

        public static int pickNearestStationIndex(List<WorldStation> candidates,
                                                  BlockPos3 currentPos,
                                                  Set<BlockPos3> priorityPositions) {
            if (candidates == null || candidates.isEmpty()) return -1;
            List<BlockPos3> positions = new ArrayList<>(candidates.size());
            for (WorldStation ws : candidates) {
                positions.add(ws != null ? ws.pos : null);
            }
            return pickNearestIndex(positions, currentPos, priorityPositions);
        }

        public static List<WorldStation> sortNearestNeighborStations(List<WorldStation> stations,
                                                                     BlockPos3 startPos,
                                                                     Set<BlockPos3> priorityPositions) {
            if (stations == null || stations.isEmpty()) return new ArrayList<>();
            List<WorldStation> remaining = new ArrayList<>(stations.size());
            Set<BlockPos3> seen = new HashSet<>();
            for (WorldStation ws : stations) {
                if (ws != null && ws.pos != null && seen.add(ws.pos)) {
                    remaining.add(ws);
                }
            }
            List<WorldStation> ordered = new ArrayList<>(remaining.size());
            BlockPos3 cur = startPos;
            while (!remaining.isEmpty()) {
                int idx = pickNearestStationIndex(remaining, cur, priorityPositions);
                if (idx < 0) break;
                WorldStation next = remaining.remove(idx);
                ordered.add(next);
                if (!WorldStation.isZeroWalkVirtualStorage(next.pos)) {
                    cur = next.pos;
                }
            }
            return ordered;
        }
    }

    public static int pickNearestIndex(List<BlockPos3> candidates, BlockPos3 currentPos) {
        return Routing.pickNearestIndex(candidates, currentPos);
    }

    public static List<BlockPos3> sortNearestNeighbor(List<BlockPos3> positions, BlockPos3 startPos) {
        return Routing.sortNearestNeighbor(positions, startPos);
    }

    public static List<BlockPos3> sortNearestNeighbor(List<BlockPos3> positions,
                                                      BlockPos3 startPos,
                                                      Set<BlockPos3> priorityPositions) {
        return Routing.sortNearestNeighbor(positions, startPos, priorityPositions);
    }

    private final List<WorldStation> remainingQueue;
    private final List<ItemKey> missingHints;
    private final boolean refreshWirelessEvenIfCached;
    private final boolean findItStaleLookupOnly;

    private WorldStation activeTarget;
    private int visitedCount;
    private int initialTotalCount;
    private WalkAndOpenAction currentOpen;
    private boolean wirelessOpening;
    private int wirelessRetries;
    private int wirelessCooldownTicks;
    private int holdTicks;
    private int ae2RepoStableTicks;
    private int ae2LastRepoSize = -1;
    private int totalTicks;
    private boolean done;

    /**
     * 可无头测试的纯 Java 多物品 FindIt 顺序推进策略：
     * 在回退到全基地盲扫未缓存箱子之前，依次针对 {@code missingHints} 中每一个仍缺失的非流体物品执行精准查询。
     */
    public static final class MultiItemFindItPolicy {
        private MultiItemFindItPolicy() {}

        public static boolean hasHintInStock(Map<ItemKey, Integer> stock, ItemKey hint) {
            if (stock == null || stock.isEmpty() || hint == null) return false;
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0
                        && e.getKey().matches(hint)) {
                    return true;
                }
            }
            return false;
        }

        public static int selectNextMissingHintIndex(List<ItemKey> missingHints,
                                                     int startIdx,
                                                     Map<ItemKey, Integer> currentStock) {
            if (missingHints == null || missingHints.isEmpty()) return -1;
            for (int i = Math.max(0, startIdx); i < missingHints.size(); i++) {
                ItemKey hint = missingHints.get(i);
                if (hint == null || hint.isFluid() || hint.isSmelteryFluid()) continue;
                if (hasHintInStock(currentStock, hint)) continue;
                return i;
            }
            return -1;
        }
    }

    // 针对所有缺失非流体提示物品的 GTNH FindIt（Y 键）定向搜索阶段
    private boolean findItPhaseDone;
    private boolean findItRequestSent;
    private int findItWaitTicks;
    private int nextFindItHintIdx;
    private boolean anyFindItHitFound;
    private final Set<BlockPos3> forceRefreshPositions = new HashSet<>();
    private final Set<BlockPos3> findItPriorityPositions = new HashSet<>();

    public ChestIndexAction(List<WorldStation> uncachedChests) {
        this(uncachedChests, Collections.emptyList(), false, false);
    }

    public ChestIndexAction(List<WorldStation> uncachedChests,
                            List<ItemKey> missingHints,
                            boolean refreshWirelessEvenIfCached,
                            boolean findItStaleLookupOnly) {
        this.remainingQueue = new ArrayList<>();
        if (uncachedChests != null) {
            Set<BlockPos3> seen = new HashSet<>();
            for (WorldStation ws : uncachedChests) {
                if (ws != null && ws.pos != null && seen.add(ws.pos)) {
                    this.remainingQueue.add(ws);
                }
            }
        }
        this.initialTotalCount = this.remainingQueue.size();
        this.missingHints = missingHints != null ? new ArrayList<>(missingHints) : Collections.emptyList();
        this.refreshWirelessEvenIfCached = refreshWirelessEvenIfCached;
        this.findItStaleLookupOnly = findItStaleLookupOnly;
        if (refreshWirelessEvenIfCached) {
            this.forceRefreshPositions.add(StationRegistry.AE2_WIRELESS_POS);
        }
        // 仅当至少存在一个非流体缺失提示项且已安装 FindIt 模组时才运行 FindIt 搜索
        this.findItPhaseDone = !shouldRunFindItPhase();
    }

    private boolean shouldRunFindItPhase() {
        if (!FindItBridge.isAvailable() || missingHints.isEmpty()) return false;
        for (ItemKey k : missingHints) {
            if (k != null && !k.isFluid() && !k.isSmelteryFluid()) return true;
        }
        return false;
    }

    private boolean hasRemainingFindItHints(Minecraft mc) {
        if (!FindItBridge.isAvailable() || nextFindItHintIdx >= missingHints.size()) return false;
        Map<ItemKey, Integer> stock = (mc != null && mc.thePlayer != null)
                ? StationRegistry.get().collectAvailableStock(mc.thePlayer)
                : Collections.emptyMap();
        return MultiItemFindItPolicy.selectNextMissingHintIndex(missingHints, nextFindItHintIdx, stock) >= 0;
    }

    public int getNextFindItHintIdx() {
        return nextFindItHintIdx;
    }

    public boolean isDone() {
        return done;
    }

    public String getStatusText() {
        if (!findItPhaseDone) {
            return com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.findit_scan",
                    "Locating missing item via FindIt (Y)...");
        }
        int total = visitedCount + remainingQueue.size() + (activeTarget != null ? 1 : 0);
        if (total <= 0) {
            return com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.findit_done",
                    "FindIt chest lookup complete");
        }
        int cur = Math.min(visitedCount + 1, total);
        return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.indexing_chest",
                "Auto-indexing uncached chest %d/%d", cur, total);
    }

    public void cancel(Minecraft mc) {
        done = true;
        NavigationEngine.get().cancel();
        HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        StationRegistry.get().flushStorageCacheIfNeeded(true);
    }

    public void tick(Minecraft mc) {
        if (done || mc == null || mc.thePlayer == null || mc.theWorld == null) {
            done = true;
            return;
        }
        totalTicks++;
        int maxTicks = Math.max(400,
                Math.max(initialTotalCount, visitedCount + remainingQueue.size() + 1) * 140
                        + 120 + missingHints.size() * 25);
        if (totalTicks > maxTicks) {
            cancel(mc);
            return;
        }

        // 阶段 0：针对所有仍缺失的非流体物品执行可选的 GTNH FindIt（Y 键）精准定位查询
        if (!findItPhaseDone) {
            tickFindItPhase(mc);
            return;
        }

        // 根据玩家实时脚下坐标动态挑选距离最近的未访问容器！
        if (activeTarget == null) {
            pruneAlreadyCachedFromRemaining();
            // 在回退去盲开任何非优先箱子之前，先对下一个仍缺失的提示物品发起 FindIt 查询！
            if (findItPriorityPositions.isEmpty() && !hasZeroWalkInRemainingQueue() && hasRemainingFindItHints(mc)) {
                findItPhaseDone = false;
                tickFindItPhase(mc);
                return;
            }
            if (remainingQueue.isEmpty()) {
                StationRegistry.get().flushStorageCacheIfNeeded(true);
                done = true;
                return;
            }
            BlockPos3 liveFeet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            int nextIdx = Routing.pickNearestStationIndex(remainingQueue, liveFeet, findItPriorityPositions);
            if (nextIdx < 0) {
                StationRegistry.get().flushStorageCacheIfNeeded(true);
                done = true;
                return;
            }
            activeTarget = remainingQueue.remove(nextIdx);
        }

        WorldStation target = activeTarget;
        if (!com.gtnhrts.world.StorageAccessConfig.get().isStorageReadable(target.pos, null)) {
            if (currentOpen != null) currentOpen.cancel(mc);
            advanceNext();
            return;
        }
        boolean forceRefresh = forceRefreshPositions.contains(target.pos);
        if (!forceRefresh && StationRegistry.get().hasCachedStorage(target.pos)) {
            advanceNext();
            return;
        }

        // 特殊极速通道：原地纯客户端同步 AE2 无线终端或随身/穿戴背包（零走位！）
        if (StationRegistry.AE2_WIRELESS_POS.equals(target.pos)) {
            tickWirelessTerminalIndex(mc);
            return;
        }
        if (WorldStation.isVirtualBackpackPos(target.pos)) {
            tickVirtualBackpackIndex(mc, target.pos);
            return;
        }
        net.minecraft.tileentity.TileEntity liveTe =
                mc.theWorld.getTileEntity(target.pos.x, target.pos.y, target.pos.z);
        if (StorageDrawerBridge.isClientSyncedStorage(liveTe)) {
            StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, target.pos);
            advanceNext();
            return;
        }

        if (currentOpen == null) {
            BlockPos3 nextHint = peekNextPhysicalTargetPos(target.pos);
            currentOpen = new WalkAndOpenAction(target.pos, target.displayName, nextHint);
            holdTicks = 0;
            ae2RepoStableTicks = 0;
            ae2LastRepoSize = -1;
        }
        IExecutionStep.Status st = currentOpen.tick(mc);
        if (st == IExecutionStep.Status.DONE) {
            holdTicks++;
            Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
            boolean isAe2 = UnifiedStorageBridge.isAe2MonitorableContainer(open);
            if (isAe2) {
                int repoSize = UnifiedStorageBridge.readOpenAe2GuiRepo(mc).size();
                if (repoSize > 0 && repoSize == ae2LastRepoSize) {
                    ae2RepoStableTicks++;
                } else {
                    ae2LastRepoSize = repoSize;
                    ae2RepoStableTicks = 0;
                }
                // 等待 AE2 的 PacketMEInventoryUpdate 物品列表传输稳定（若为空网络则最多等待 25 tick）
                if ((repoSize > 0 && ae2RepoStableTicks >= 3) || holdTicks >= 25) {
                    if (open != null) {
                        StationRegistry.get().recordOpenStorageContainer(target.pos, open, holdTicks >= 25);
                        HeadlessContainerHelper.closeServerContainerSafely(mc);
                    }
                    StationRegistry.get().flushStorageCacheIfNeeded(true);
                    forceRefreshPositions.remove(target.pos);
                    findItPriorityPositions.remove(target.pos);
                    if (shouldExitEarlyAfterCacheUpdate(mc)) {
                        done = true;
                        return;
                    }
                    advanceNext();
                }
            } else if (holdTicks >= 4 && !HeadlessContainerHelper.isAsyncSlotSyncPending(open, holdTicks)) {
                if (open != null) {
                    StationRegistry.get().recordOpenStorageContainer(target.pos, open);
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                StationRegistry.get().flushStorageCacheIfNeeded(true);
                forceRefreshPositions.remove(target.pos);
                findItPriorityPositions.remove(target.pos);
                if (shouldExitEarlyAfterCacheUpdate(mc)) {
                    done = true;
                    return;
                }
                advanceNext();
            }
        } else if (st == IExecutionStep.Status.FAILED) {
            com.gtnhrts.FailureLog.record(mc, "仓储扫描", "target=" + target.pos, currentOpen.getFailureReason());
            // 跳过无法到达的箱子，并从玩家实时脚下位置动态改选下一个最近的箱子
            forceRefreshPositions.remove(target.pos);
            findItPriorityPositions.remove(target.pos);
            advanceNext();
        }
    }

    private boolean hasZeroWalkInRemainingQueue() {
        for (WorldStation ws : remainingQueue) {
            if (ws != null && WorldStation.isZeroWalkVirtualStorage(ws.pos)) {
                return true;
            }
        }
        return false;
    }

    private void pruneAlreadyCachedFromRemaining() {
        remainingQueue.removeIf(ws -> ws == null
                || (!forceRefreshPositions.contains(ws.pos) && StationRegistry.get().hasCachedStorage(ws.pos)));
    }

    private BlockPos3 peekNextPhysicalTargetPos(BlockPos3 afterPos) {
        if (remainingQueue.isEmpty()) return null;
        int nextIdx = Routing.pickNearestStationIndex(remainingQueue, afterPos, findItPriorityPositions);
        if (nextIdx < 0 || nextIdx >= remainingQueue.size()) return null;
        WorldStation ws = remainingQueue.get(nextIdx);
        return (ws != null && !WorldStation.isZeroWalkVirtualStorage(ws.pos)) ? ws.pos : null;
    }

    private void tickFindItPhase(Minecraft mc) {
        if (!findItRequestSent) {
            // 检查附近是否存在实体箱子，或当前是否处于过期缓存定向刷新模式
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            int rad = FindItBridge.getSearchRadius();
            double radSq = (double) (rad + 2) * (rad + 2);
            boolean anyNearbyChest = findItStaleLookupOnly;
            if (!anyNearbyChest) {
                for (WorldStation ws : remainingQueue) {
                    if (!WorldStation.isZeroWalkVirtualStorage(ws.pos) && ws.pos.distSq(feet) <= radSq) {
                        anyNearbyChest = true;
                        break;
                    }
                }
            }
            if (!anyNearbyChest) {
                nextFindItHintIdx = missingHints.size();
                findItPhaseDone = true;
                return;
            }

            Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
            int hintIdx = MultiItemFindItPolicy.selectNextMissingHintIndex(missingHints, nextFindItHintIdx, stock);
            if (hintIdx < 0) {
                nextFindItHintIdx = missingHints.size();
                if (findItStaleLookupOnly && !anyFindItHitFound && findItPriorityPositions.isEmpty()) {
                    remainingQueue.clear();
                }
                findItPhaseDone = true;
                return;
            }
            nextFindItHintIdx = hintIdx;

            // 严格遵守 FindIt 650ms 的请求冷却间隔，再依次发送下一个物品查询包
            if (FindItBridge.isOnCooldown()) {
                return;
            }

            ItemStack queryStack = ItemKeyAdapter.toStack(missingHints.get(hintIdx));
            nextFindItHintIdx = hintIdx + 1;
            if (queryStack == null || queryStack.getItem() == null) {
                return;
            }
            FindItBridge.clearHighlightedPositions();
            if (!FindItBridge.requestFindItem(queryStack)) {
                return;
            }
            findItRequestSent = true;
            findItWaitTicks = 0;
            return;
        }

        findItWaitTicks++;
        List<BlockPos3> hits = FindItBridge.getHighlightedPositions();
        if (findItWaitTicks < 8 && hits.isEmpty()) {
            return;
        }

        findItRequestSent = false;
        findItWaitTicks = 0;
        if (!hits.isEmpty()) {
            anyFindItHitFound = true;
            applyFindItPrioritization(mc, hits);
            // 立即前往访问新近高亮命中的优先箱子；若读完这些优先箱子后仍有后续提示物品缺失，
            // tick() 会在盲扫普通箱子前自动恢复 FindIt 阶段继续查询 nextFindItHintIdx！
            findItPhaseDone = true;
            return;
        }

        // 当前提示物品零命中 -> 保持在 FindIt 阶段，继续顺序查询下一个缺失提示物品！
        if (!hasRemainingFindItHints(mc)) {
            if (findItStaleLookupOnly && !anyFindItHitFound && findItPriorityPositions.isEmpty()) {
                // 所有缺失提示物品经 FindIt 定向查询均返回零命中 -> 绝不盲目乱逛去翻未缓存箱子！
                remainingQueue.clear();
            }
            findItPhaseDone = true;
        }
    }

    private void applyFindItPrioritization(Minecraft mc, List<BlockPos3> hits) {
        Set<BlockPos3> hitSet = new LinkedHashSet<>(hits);
        List<WorldStation> prioritized = new ArrayList<>();
        List<WorldStation> remaining = new ArrayList<>();

        // 始终保持零走位虚拟存储 + 此前命中的优先箱子 + 新一轮 FindIt 命中箱子的高优先级！
        for (WorldStation ws : remainingQueue) {
            if (WorldStation.isZeroWalkVirtualStorage(ws.pos)) {
                prioritized.add(ws);
            } else if (hitSet.contains(ws.pos)) {
                prioritized.add(ws);
                findItPriorityPositions.add(ws.pos);
                forceRefreshPositions.add(ws.pos);
                hitSet.remove(ws.pos);
            } else if (findItPriorityPositions.contains(ws.pos)) {
                prioritized.add(ws);
            } else {
                remaining.add(ws);
            }
        }

        // 同时纳入 FindIt 指示如今已存入缺失物品的已缓存旧箱子（精准刷新过期缓存！）
        int staleAdded = 0;
        for (BlockPos3 hp : hitSet) {
            if (mc.theWorld == null) continue;
            if (!StationRegistry.get().ensureStorageRegisteredAt(mc.theWorld, hp)) continue;
            WorldStation ws = StationRegistry.get().getStationAt(hp);
            if (ws == null) continue;
            boolean alreadyCachedWithHint = false;
            for (ItemKey hint : missingHints) {
                if (hint != null
                        && StationRegistry.get().getEffectiveStoredCountInOrPairedChest(mc.theWorld, hp, hint) > 0) {
                    alreadyCachedWithHint = true;
                    break;
                }
            }
            if (!alreadyCachedWithHint) {
                prioritized.add(ws);
                findItPriorityPositions.add(hp);
                forceRefreshPositions.add(hp);
                staleAdded++;
            }
        }

        List<WorldStation> combined = new ArrayList<>(prioritized.size() + remaining.size());
        combined.addAll(prioritized);
        if (!findItStaleLookupOnly) {
            combined.addAll(remaining);
        }
        BlockPos3 feet = mc != null && mc.thePlayer != null ? InputOverrideHandler.getPlayerFeet(mc.thePlayer) : null;
        remainingQueue.clear();
        remainingQueue.addAll(Routing.sortNearestNeighborStations(combined, feet, findItPriorityPositions));
        initialTotalCount = Math.max(initialTotalCount, visitedCount + remainingQueue.size());
        GtnhRtsMod.LOG.info("[ChestIndex] FindIt highlighted {} container(s) -> prioritized={}, staleAdded={}, totalQueue={}",
                hits.size(), prioritized.size(), staleAdded, remainingQueue.size());
    }

    private void tickWirelessTerminalIndex(Minecraft mc) {
        Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
            holdTicks++;
            int repoSize = UnifiedStorageBridge.readOpenAe2GuiRepo(mc).size();
            if (repoSize > 0 && repoSize == ae2LastRepoSize) {
                ae2RepoStableTicks++;
            } else {
                ae2LastRepoSize = repoSize;
                ae2RepoStableTicks = 0;
            }
            if ((repoSize > 0 && ae2RepoStableTicks >= 3) || holdTicks >= 25) {
                StationRegistry.get().recordOpenStorageContainer(StationRegistry.AE2_WIRELESS_POS, open, holdTicks >= 25);
                StationRegistry.get().flushStorageCacheIfNeeded(true);
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                forceRefreshPositions.remove(StationRegistry.AE2_WIRELESS_POS);
                GtnhRtsMod.LOG.info("[ChestIndex] Pure-client AE2 Wireless Terminal cached ({} stack types, ticks={})",
                        repoSize, holdTicks);
                if (shouldExitEarlyAfterCacheUpdate(mc)) {
                    done = true;
                    return;
                }
                advanceNext();
            }
            return;
        }

        if (!wirelessOpening) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            wirelessOpening = true;
            wirelessRetries = 0;
            wirelessCooldownTicks = 0;
            holdTicks = 0;
            ae2RepoStableTicks = 0;
            ae2LastRepoSize = -1;
        }
        if (wirelessCooldownTicks > 0) {
            wirelessCooldownTicks--;
            return;
        }
        if (wirelessRetries >= 6) {
            GtnhRtsMod.LOG.warn("[ChestIndex] Could not open AE2 Wireless Terminal after {} attempts", wirelessRetries);
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            forceRefreshPositions.remove(StationRegistry.AE2_WIRELESS_POS);
            advanceNext();
            return;
        }
        int res = UnifiedStorageBridge.tryOpenPlayerWirelessTerminal(mc);
        if (res < 0) {
            forceRefreshPositions.remove(StationRegistry.AE2_WIRELESS_POS);
            advanceNext();
            return;
        }
        if (res > 0) {
            HeadlessContainerHelper.markAutoContainerOpenRequested();
        }
        wirelessRetries++;
        wirelessCooldownTicks = (res == 0) ? 3 : 12;
    }

    private BlockPos3 openedBag;

    private void tickVirtualBackpackIndex(Minecraft mc, BlockPos3 vpos) {
        Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (open != null) {
            holdTicks++;
            if (holdTicks >= 4) {
                StationRegistry.get().recordOpenStorageContainer(openedBag != null ? openedBag : vpos, open);
                StationRegistry.get().flushStorageCacheIfNeeded(true);
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                forceRefreshPositions.remove(vpos);
                if (shouldExitEarlyAfterCacheUpdate(mc)) {
                    done = true;
                    return;
                }
                advanceNext();
            }
            return;
        }
        if (!wirelessOpening) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            wirelessOpening = true;
            wirelessRetries = 0;
            wirelessCooldownTicks = 0;
            holdTicks = 0;
        }
        if (wirelessCooldownTicks > 0) {
            wirelessCooldownTicks--;
            return;
        }
        if (wirelessRetries >= 6) {
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            forceRefreshPositions.remove(vpos);
            advanceNext();
            return;
        }
        if (openedBag == null) {
            BlockPos3 actual = BackpackStorageBridge.prepareForOpen(mc, vpos);
            if (!actual.equals(vpos)) {
                StationRegistry.get().invalidateBackpack(vpos);
                openedBag = actual;
                wirelessCooldownTicks = 3;
                return;
            }
        }
        int res = BackpackStorageBridge.tryOpenVirtualBackpack(mc, openedBag != null ? openedBag : vpos);
        if (res < 0) {
            forceRefreshPositions.remove(vpos);
            advanceNext();
            return;
        }
        if (res > 0) {
            HeadlessContainerHelper.markAutoContainerOpenRequested();
        }
        wirelessRetries++;
        wirelessCooldownTicks = (res == 0) ? 3 : 12;
    }

    private boolean shouldExitEarlyAfterCacheUpdate(Minecraft mc) {
        if (missingHints.isEmpty() || mc == null || mc.thePlayer == null) return false;
        Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        for (ItemKey hint : missingHints) {
            if (hint == null) continue;
            int have = 0;
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                if (e.getValue() > 0 && e.getKey().matches(hint)) {
                    have += e.getValue();
                    break;
                }
            }
            if (have <= 0) {
                return false;
            }
        }
        GtnhRtsMod.LOG.info("[ChestIndex] All {} missing hint item(s) now found in local cache — stopping early!",
                missingHints.size());
        return true;
    }

    private void advanceNext() {
        openedBag = null;
        currentOpen = null;
        wirelessOpening = false;
        wirelessRetries = 0;
        wirelessCooldownTicks = 0;
        holdTicks = 0;
        ae2RepoStableTicks = 0;
        ae2LastRepoSize = -1;
        activeTarget = null;
        visitedCount++;
    }
}
