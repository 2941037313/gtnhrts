package com.gtnhrts.production.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.compat.BackpackStorageBridge;
import com.gtnhrts.compat.FindItBridge;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.interaction.IInteractionSession;
import com.gtnhrts.interaction.InteractionFailure;
import com.gtnhrts.interaction.InteractionResult;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.session.ContainerInteractionScript;
import com.gtnhrts.interaction.session.ContainerInteractionSession;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.client.RtsI18n.zhEn;

/**
 * 带本地持久化磁盘缓存的纯客户端按需仓储索引器：
 * <ul>
 *   <li>显式盘点重查允许访问的实体容器；合成缺料时只补查缺失或过期的库存；</li>
 *   <li>支持零走位原地索引玩家已绑定的 {@code AE2_WIRELESS_POS} 无线终端：
 *       发送合法右键点击并等待 {@code GuiMEMonitorable} 的实时 {@code ItemRepo} 同步完毕；</li>
 *   <li>当提供了缺失物品提示列表时，调用 GTNH 内置的 {@code FindIt}（按 {@code Y} 键搜索）
 *       精准定位存有缺失材料的附近箱子，优先前往这些精确坐标，并在找齐缺失材料后立即提前结束；</li>
 *   <li>每读取完一个容器立即刷盘保存至 {@code config/gtnhrts/storage_cache/}，
 *       确保后续任务与下次启动游戏都无需重复翻箱倒柜。</li>
 * </ul>
 */
public final class ChestIndexAction implements IExecutionStep {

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
    private Map<ItemKey, Integer> requiredStock = Map.of();
    private final Set<BlockPos3> visited = new HashSet<>();
    private final Set<BlockPos3> checked = new HashSet<>();
    private int readBeforeVisit;
    private final boolean findItStaleLookupOnly;

    private WorldStation activeTarget;
    private BlockPos3 scanCenter;
    private InspectionVisit.Session inspection;
    private StockCheckReport stockReport;
    private StationRegistry.StorageEvidence beforeStorage;
    private String inspectionReason;

    public StockCheckReport stockReport() { return stockReport; }
    private final Map<BlockPos3, InspectionVisit> plannedVisits = new HashMap<>();
    private InspectionVisit visit;
    private int readCount;
    private int targetTicks;
    private int nearestDistance;
    private int visitedCount;
    private WalkAndOpenAction currentOpen;
    private ContainerInteractionSession currentSession;
    private boolean wirelessOpening;
    private boolean wirelessRequested;
    private int wirelessRetries;
    private int wirelessCooldownTicks;
    private int holdTicks;
    private boolean retriedInspection;
    private final Ae2WindowCache ae2Sync = new Ae2WindowCache();
    private Container ae2Window;
    private int lookupTicks;
    private boolean done;

    /**
     * 可无头测试的纯 Java 多物品 FindIt 顺序推进策略：
     * 在回退到全基地盲扫未缓存箱子之前，依次针对 {@code missingHints} 中每一个仍缺失的非流体物品执行精准查询。
     */
    public static final class MultiItemFindItPolicy {
        private MultiItemFindItPolicy() {}

        public static boolean hasHintInStock(Map<ItemKey, Integer> stock, ItemKey hint) {
            return stock != null && hint != null && count(stock, hint) > 0;
        }

        public static int selectNextMissingHintIndex(List<ItemKey> missingHints, int startIdx,
                                                     Map<ItemKey, Integer> currentStock) {
            return selectNextMissingHintIndex(missingHints, startIdx, currentStock, Map.of());
        }

        static int selectNextMissingHintIndex(List<ItemKey> missingHints, int startIdx,
                                               Map<ItemKey, Integer> currentStock, Map<ItemKey, Integer> required) {
            if (missingHints == null || missingHints.isEmpty()) return -1;
            for (int i = Math.max(0, startIdx); i < missingHints.size(); i++) {
                ItemKey hint = missingHints.get(i);
                if (hint == null || hint.isFluid() || hint.isSmelteryFluid()) continue;
                if (currentStock != null && count(currentStock, hint) >= required.getOrDefault(hint, 1)) continue;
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

    /** 缺料时只查相关来源。普通盘点仍使用玩家选择的范围。 */
    public static ChestIndexAction recheck(Minecraft mc, Map<ItemKey, Integer> gaps, Set<BlockPos3> sources) {
        return recheck(mc, gaps, sources, gaps.keySet(), Set.of());
    }

    // 开工计划确实用到了上次搬运地的历史库存时，只复查这一处，随后按新读数重算。
    public static ChestIndexAction verifyRecorded(Minecraft mc, Map<ItemKey, Integer> used, Map<ItemKey, Integer> available,
                                                  Set<BlockPos3> excluded) {
        if (used.isEmpty()) return null;
        var registry = StationRegistry.get();
        var places = new HashSet<BlockPos3>();
        for (var pos : registry.priorStorage(used.keySet())) {
            if (excluded.contains(pos)) continue;
            var confidence = registry.storageEvidence(pos).confidence();
            if (confidence == StationRegistry.Confidence.HISTORICAL
                    || confidence == StationRegistry.Confidence.CONFLICT) places.add(pos);
        }
        if (places.isEmpty()) return null;
        var visible = registry.getStorageContentsSnapshot();
        var spare = new HashMap<ItemKey, Integer>();
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        for (var station : registry.inspectionStations(mc.theWorld, feet)) {
            var pos = station.pos;
            if (excluded.contains(pos) || WorldStation.isVirtualBackpackPos(pos)) continue;
            var partner = StorageAccessConfig.get().chestPartner(pos);
            if (partner != null && excluded.contains(partner) || !publicSource(pos, partner)) continue;
            if (!places.contains(pos) && (partner == null || !places.contains(partner))) continue;
            var stock = visible.getOrDefault(pos, Map.of());
            if (stock.isEmpty() && partner != null) stock = visible.getOrDefault(partner, Map.of());
            for (var item : used.keySet()) {
                int n = count(stock, item);
                if (n == 0) continue;
                int extra = spare.computeIfAbsent(item, key -> count(available, key) - used.get(key));
                spare.put(item, extra - n);
                if (extra >= n) continue;
                var check = new ChestIndexAction(List.of(station));
                check.forceRefreshPositions.add(pos);
                check.verifying = true;
                return check;
            }
        }
        return null;
    }

    /** 只复查上一批已投未收的外接箱。即使找不到，也可以沿原计划开工。 */
    public static ChestIndexAction verifyOutput(Minecraft mc, Set<BlockPos3> boxes, Set<BlockPos3> occupied) {
        if (boxes.isEmpty()) return null;
        var registry = StationRegistry.get();
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        for (var station : registry.inspectionStations(mc.theWorld, feet)) {
            var pos = station.pos;
            var other = StorageAccessConfig.get().chestPartner(pos);
            if (occupied.contains(pos) || other != null && occupied.contains(other)
                    || !boxes.contains(pos) && (other == null || !boxes.contains(other))
                    || !publicSource(pos, other)) continue;
            var check = new ChestIndexAction(List.of(station));
            check.forceRefreshPositions.add(pos);
            check.verifying = true;
            check.optionalOutput = true;
            return check;
        }
        return null;
    }

    /** 补取缺口已扣过背包和预留，只用此次实际读到的来源判断能否返回派工。 */
    private boolean stageCheck;
    private final Map<ItemKey, Integer> carriedBefore = new java.util.LinkedHashMap<>();

    public String progressLabel() {
        int total = visitedCount + remainingQueue.size() + (activeTarget == null ? 0 : 1);
        return zhEn("查箱 ", "Search ") + (visitedCount + 1) + (total > visitedCount ? "/" + total : "");
    }
    public static ChestIndexAction recheckStage(Minecraft mc, Map<ItemKey, Integer> gaps,
                                                 Set<BlockPos3> sources, Set<BlockPos3> occupied) {
        var check = recheck(mc, gaps, sources, gaps.keySet(), occupied);
        if (check != null) {
            check.requiredStock = Map.copyOf(gaps);
            check.stageCheck = true;
            gaps.keySet().forEach(key -> check.carriedBefore.put(key,
                    com.gtnhrts.production.execution.JobRecoveryManager.countTargetInInventory(mc, key)));
        }
        return check;
    }

    public static ChestIndexAction verifyIntermediate(Minecraft mc, Map<ItemKey, Integer> wanted,
                                                       Set<BlockPos3> occupied) {
        if (wanted.isEmpty()) return null;
        var registry = StationRegistry.get();
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        var prior = registry.priorStorage(wanted.keySet());
        for (var station : registry.inspectionStations(mc.theWorld, feet)) {
            var pos = station.pos;
            var partner = StorageAccessConfig.get().chestPartner(pos);
            if (occupied.contains(pos) || partner != null && occupied.contains(partner)
                    || !registry.isStorageCacheOlderThan(pos, 10_000)) continue;
            if (!publicSource(pos, partner)) continue;
            if (!prior.contains(pos) && !(partner != null && prior.contains(partner))
                    && wanted.keySet().stream().noneMatch(key -> registry.getStoredCountIn(pos, key) > 0
                        || partner != null && registry.getStoredCountIn(partner, key) > 0)) continue;
            var check = new ChestIndexAction(List.of(station));
            check.forceRefreshPositions.add(pos);
            check.verifying = check.optionalOutput = true;
            return check;
        }
        return null;
    }

    private static boolean publicSource(BlockPos3 pos, BlockPos3 partner) {
        var lines = com.gtnhrts.production.lines.ProductionLineStore.get();
        return !lines.isBlockedFromPublicStorageFetch(pos, partner, null);
    }

    private boolean optionalOutput;
    public boolean optionalOutput() { return optionalOutput; }
    private boolean verifying;
    private final StationRead inquiry = new StationRead();
    private boolean retainedSource;
    private final Set<BlockPos3> unread = new HashSet<>();
    public Set<BlockPos3> unreadSources() { return Set.copyOf(unread); }

    private final Map<ItemKey, Integer> alternativeStock = new java.util.LinkedHashMap<>();
    private boolean foundAlternative;
    public boolean foundAlternative() { return foundAlternative; }
    private String unverified = "";
    public String unverified() { return unverified; }

    public static ChestIndexAction recheck(Minecraft mc, Map<ItemKey, Integer> gaps, Set<BlockPos3> sources,
                                          Set<ItemKey> wanted, Set<BlockPos3> occupied) {
        if (gaps.isEmpty() || mc == null || mc.thePlayer == null || mc.theWorld == null) return null;
        var registry = StationRegistry.get();
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        var stock = registry.collectAvailableStock(mc.thePlayer);
        var goals = new java.util.LinkedHashMap<ItemKey, Integer>();
        gaps.forEach((key, amount) -> {
            if (key != null && amount > 0 && !key.isSmelteryFluid()) {
                // 库存里已有 1 件、还缺 15 件时，达到 16 件才结束复查。
                goals.put(key, (int) Math.min(Integer.MAX_VALUE, (long) count(stock, key) + amount));
            }
        });
        if (goals.isEmpty()) return null;
        var targets = new ArrayList<WorldStation>();
        var priority = new LinkedHashSet<BlockPos3>();
        var hints = new LinkedHashSet<>(registry.priorStorage(wanted));
        hints.addAll(sources);
        var access = StorageAccessConfig.get();
        for (var station : registry.inspectionStations(mc.theWorld, feet)) {
            var pos = station.pos;
            var other = access.chestPartner(pos);
            if (occupied.contains(pos) || other != null && occupied.contains(other)) continue;
            boolean requested = hints.contains(pos) || other != null && hints.contains(other);
            boolean known = wanted.stream().anyMatch(key -> registry.getStoredCountIn(pos, key) > 0
                    || other != null && registry.getStoredCountIn(other, key) > 0);
            if (!requested && !known || !publicSource(pos, other)) continue;
            priority.add(pos);
            targets.add(station);
        }
        var action = new ChestIndexAction(targets, List.copyOf(wanted), false, false);
        action.visited.addAll(occupied);
        action.findItPriorityPositions.addAll(priority);
        // 先复查已知位置，仍有缺口只追加 FindIt 精确命中。
        if (!priority.isEmpty()) action.findItPhaseDone = true;
        for (var key : wanted) if (!goals.containsKey(key)) {
            int before = count(stock, key);
            action.alternativeStock.put(key, before);
            goals.put(key, before == Integer.MAX_VALUE ? before : before + 1);
        }
        if (targets.isEmpty() && action.findItPhaseDone) return null;
        action.requiredStock = goals;
        action.scanCenter = feet;
        for (var station : targets) action.forceRefreshPositions.add(station.pos);
        GtnhRtsMod.LOG.info("[ChestIndex] Rechecking {} before reporting a shortage, known sources={}", gaps, targets.size());
        return action;
    }

    /** 旧版附近容器的盘点建议。不能据此将容器加入生产复查。 */
    @Deprecated
    public static boolean inspectUncertainSource(StationRegistry.Confidence confidence, BlockPos3 feet, BlockPos3 pos) {
        if (confidence == StationRegistry.Confidence.CONFLICT) return true;
        return (confidence == StationRegistry.Confidence.UNKNOWN || confidence == StationRegistry.Confidence.HISTORICAL)
                && !WorldStation.isZeroWalkVirtualStorage(pos) && feet.distSq(pos) <= 25;
    }

    private static int count(Map<ItemKey, Integer> stock, ItemKey hint) {
        long total = 0;
        for (var entry : stock.entrySet())
            if (entry.getValue() > 0 && entry.getKey().matches(hint)) total += entry.getValue();
        return (int) Math.min(Integer.MAX_VALUE, total);
    }

    public Set<BlockPos3> checkedSources() { return Set.copyOf(checked); }

    public ChestIndexAction(List<WorldStation> uncachedChests) {
        this(uncachedChests, Collections.emptyList(), false, false);
    }

    /** 只有玩家明确发起的盘点可以接管、跳过或移除，不能影响合成缺料时的自动查询。 */
    public static ChestIndexAction inspect(Minecraft mc, List<WorldStation> stations) {
        var action = new ChestIndexAction(stations);
        action.inspection = new InspectionVisit.Session(mc);
        action.stockReport = new StockCheckReport(mc);
        // 绑定发现时的方块实例。排队期间若被替换或卸载，不能在同坐标开箱或写入移除标记。
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        action.scanCenter = feet;
        for (WorldStation station : action.remainingQueue) {
            if (WorldStation.isZeroWalkVirtualStorage(station.pos)) continue;
            var visit = InspectionVisit.start(mc.theWorld, station.pos, StorageAccessConfig.get(), feet);
            if (visit != null) action.plannedVisits.put(station.pos, visit);
        }
        return action;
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
        this.missingHints = missingHints != null ? new ArrayList<>(missingHints) : Collections.emptyList();
        this.findItStaleLookupOnly = findItStaleLookupOnly;
        if (refreshWirelessEvenIfCached) {
            this.forceRefreshPositions.add(StationRegistry.AE2_WIRELESS_POS);
        }
        // 仅当至少存在一个非流体缺失提示项且已安装 FindIt 模组时才运行 FindIt 搜索
        this.findItPhaseDone = !shouldRunFindItPhase();
    }

    private boolean shouldRunFindItPhase() {
        if (missingHints.isEmpty() || !FindItBridge.isAvailable()) return false;
        for (ItemKey k : missingHints) {
            if (k != null && !k.isFluid() && !k.isSmelteryFluid()) return true;
        }
        return false;
    }

    // 工序缺口已经扣过随身、预留和已知库存。不能拿同一份旧缓存再抵一次，漏查实际位置。
    private Map<ItemKey, Integer> searchStock(Minecraft mc) {
        if (!stageCheck) return mc != null && mc.thePlayer != null
                ? StationRegistry.get().collectAvailableStock(mc.thePlayer) : Collections.emptyMap();
        var verified = new java.util.LinkedHashMap<ItemKey, Integer>();
        var visible = StationRegistry.get().getStorageContentsSnapshot();
        for (var key : requiredStock.keySet()) {
            long read = (long) com.gtnhrts.production.execution.JobRecoveryManager.countTargetInInventory(mc, key)
                    - carriedBefore.getOrDefault(key, 0);
            for (var pos : checked) read += count(visible.getOrDefault(pos, Map.of()), key);
            verified.put(key, (int) Math.max(0, Math.min(Integer.MAX_VALUE, read)));
        }
        return verified;
    }

    private boolean hasRemainingFindItHints(Minecraft mc) {
        if (nextFindItHintIdx >= missingHints.size() || !FindItBridge.isAvailable()) return false;
        Map<ItemKey, Integer> stock = searchStock(mc);
        return MultiItemFindItPolicy.selectNextMissingHintIndex(missingHints, nextFindItHintIdx, stock, requiredStock) >= 0;
    }

    public int getNextFindItHintIdx() {
        return nextFindItHintIdx;
    }

    public boolean isDone() {
        return done;
    }

    public String getStatusText() {
        if (manual()) return progressText() + zhEn(" · 请手动开箱，", " · Open manually · ") + timeLeft();
        return progressText();
    }

    private String timeLeft() {
        return zhEn(visit.secondsLeft() + " 秒后跳过", "Skipping in " + visit.secondsLeft() + "s");
    }

    private String progressText() {
        if (inspection != null && done) {
            return stockReport.summary();
        }
        if (inspection != null && activeTarget == null) return zhEn("准备检查库存", "Preparing stock check");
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
        String progress = (inspection == null ? zhEn("查找缺料 ", "Finding materials ")
                : zhEn("检查库存 ", "Checking stock ")) + cur + "/" + total;
        if (activeTarget == null) return progress;
        return progress + " · " + activeTarget.displayName
                + (WorldStation.isZeroWalkVirtualStorage(activeTarget.pos) ? "" : " " + activeTarget.pos);
    }

    public TaskReport report() {
        if (inspection == null) return new TaskReport(TaskReport.State.WORKING, zhEn("查找缺料", "Finding materials"),
                getStatusText(), "", "", "");
        String hint = visit == null ? "" : RtsKeyHandler.inspectionKeys();
        String status = progressText();
        if (!manual()) return new TaskReport(TaskReport.State.WORKING, zhEn("检查库存", "Check stock"),
                status, "", hint, "");
        String help = zhEn("请手动走到高亮的容器前打开它", "Walk to the highlighted container and open it");
        return new TaskReport(TaskReport.State.WAITING, zhEn("自动开箱失败", "Could not open storage"),
                status, help, hint, timeLeft());
    }

    public boolean manual() { return visit != null && visit.manual() && !done; }

    public BlockPos3 highlighted(Minecraft mc, boolean partner) {
        return !done && visit != null && inspection.current(mc) ? (partner ? visit.partner : visit.pos) : null;
    }

    public void playerClicked(Minecraft mc, BlockPos3 pos) {
        if (manual() && inspection.current(mc)) visit.playerClicked(pos);
    }

    public void playerOpened(Minecraft mc, Container window) {
        if (manual() && inspection.current(mc)) visit.playerOpened(window);
    }

    public boolean skip(Minecraft mc, boolean exclude) {
        if (done || visit == null || !visit.canSkip() || !inspection.current(mc) || mc.currentScreen != null
                || HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return false;
        if (exclude) {
            StorageAccessConfig access = StorageAccessConfig.get();
            access.ensureLoadedCurrent();
            if (!inspection.current(mc) || !visit.exclude(mc.theWorld, access, scanCenter)) return false;
        }
        inspectionReason = exclude ? "excluded" : "player-skip";
        skipCurrent(mc);
        return true;
    }

    private void cancelCurrentSession(Minecraft mc) {
        if (currentSession != null) {
            boolean inOpening = currentSession.phase() == ContainerInteractionSession.Phase.OPENING;
            currentSession.cancel(mc);
            if (!inOpening && currentOpen != null) currentOpen.cancel(mc);
        } else if (currentOpen != null) {
            currentOpen.cancel(mc);
        }
        currentSession = null;
        currentOpen = null;
    }

    private void skipCurrent(Minecraft mc) {
        if (currentSession != null || currentOpen != null) cancelCurrentSession(mc);
        else if (wirelessOpening) HeadlessContainerHelper.closeServerContainerSafely(mc);
        advanceNext();
    }

    private void handOffOrSkip(Minecraft mc) {
        if (visit == null) {
            skipCurrent(mc);
            return;
        }
        cancelCurrentSession(mc);
        ae2Sync.reset();
        ae2Window = null;
        visit.handOff();
    }

    public void cancel(Minecraft mc) {
        done = true;
        inquiry.reset();
        if (currentSession != null || currentOpen != null) cancelCurrentSession(mc);
        else {
            NavigationEngine.get().cancel();
            if (wirelessOpening) HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
        HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        StationRegistry.get().flushStorageCacheIfNeeded(true);
    }

    @Override
    public Status tick(Minecraft mc) {
        advance(mc);
        return done ? Status.DONE : Status.RUNNING;
    }

    private void advance(Minecraft mc) {
        if (done || mc == null || mc.thePlayer == null || mc.theWorld == null) {
            done = true;
            return;
        }
        if (inspection != null && !inspection.current(mc)) {
            cancel(mc);
            return;
        }
        if (scanCenter == null) scanCenter = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (activeTarget == null && !requiredStock.isEmpty() && shouldExitEarlyAfterCacheUpdate(mc)) {
            done = true;
            return;
        }

        // 阶段 0：针对所有仍缺失的非流体物品执行可选的 GTNH FindIt（Y 键）精准定位查询
        if (!findItPhaseDone) {
            if (++lookupTicks > 120 + missingHints.size() * 25) {
                nextFindItHintIdx = missingHints.size();
                findItPhaseDone = true;
                return;
            }
            tickFindItPhase(mc);
            return;
        }

        // 根据玩家实时脚下坐标动态挑选距离最近的未访问容器！
        if (activeTarget == null) {
            if (inspection == null) pruneAlreadyCachedFromRemaining();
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
            beforeStorage = StationRegistry.get().storageEvidence(activeTarget.pos);
            inspectionReason = null;
            readBeforeVisit = readCount;
            nearestDistance = (int) activeTarget.pos.dist(liveFeet);
            if (inspection != null && !WorldStation.isZeroWalkVirtualStorage(activeTarget.pos)) {
                visit = plannedVisits.remove(activeTarget.pos);
                if (visit == null) {
                    inspectionReason = "unloaded-or-replaced";
                    advanceNext();
                    return;
                }
            }
        }

        WorldStation target = activeTarget;
        StorageAccessConfig access = StorageAccessConfig.get();
        // 只用实时位置排序。走向一端不能把另一端移出本次范围，权限和实体仍须逐刻核对。
        boolean permitted = access.inStorageRange(target.pos, scanCenter) && (visit != null
                ? visit.valid(mc.theWorld, access, scanCenter) : access.isStorageReadable(target.pos, scanCenter)
                && (openedBag == null || access.isStorageReadable(openedBag, scanCenter)));
        if (!permitted) {
            inspectionReason = "range-access-or-changed";
            skipCurrent(mc);
            return;
        }
        boolean approaching = currentOpen != null && currentOpen.approachingStorage();
        if (approaching) {
            // 走到工作范围的另一端可能超过 10 秒。仅在刷新最短距离时续期，原地打转仍会超时。
            int distance = (int) target.pos.dist(InputOverrideHandler.getPlayerFeet(mc.thePlayer));
            if (distance < nearestDistance) {
                nearestDistance = distance;
                targetTicks = 0;
                if (visit != null) visit.recordProgress();
            }
        }
        if (visit != null ? visit.tickExpired() : ++targetTicks > InspectionVisit.AUTO_TICKS) {
            inspectionReason = "visit-timeout";
            if (visit == null || manual() || approaching) skipCurrent(mc);
            else handOffOrSkip(mc);
            return;
        }
        if (manual()) {
            tickManual(mc);
            return;
        }
        boolean forceRefresh = inspection != null || forceRefreshPositions.contains(target.pos);
        if (!forceRefresh && !StationRegistry.get().needsStorageInspection(target.pos)) {
            inspectionReason = "current";
            cancelCurrentSession(mc);
            advanceNext();
            return;
        }
        if (ae2Window != null && currentSession == null) {
            tickAe2Sync(mc, target.pos, HeadlessContainerHelper.getOpenServerContainer(mc));
            return;
        }

        // 特殊极速通道：原地纯客户端同步 AE2 无线终端或随身/穿戴背包（零走位！）
        if (StationRegistry.AE2_WIRELESS_POS.equals(target.pos)) {
            inspectionReason = "AE2";
            tickWirelessTerminalIndex(mc);
            return;
        }
        if (WorldStation.isVirtualBackpackPos(target.pos)) {
            inspectionReason = "backpack";
            tickVirtualBackpackIndex(mc, target.pos);
            return;
        }
        if (visit == null && StationRegistry.loadedStorageChunk(mc.theWorld, target.pos.x, target.pos.y, target.pos.z) == null) {
            inspectionReason = "chunk-unloaded";
            skipCurrent(mc);
            return;
        }
        var liveTe = visit == null ? mc.theWorld.getTileEntity(target.pos.x, target.pos.y, target.pos.z) : visit.tile;
        if (liveTe == null || liveTe.isInvalid()) {
            inspectionReason = "tile-unavailable";
            skipCurrent(mc);
            return;
        }
        if (StorageDrawerBridge.isClientSyncedStorage(liveTe)) {
            inspectionReason = "client-sync";
            StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, target.pos);
            if (!StationRegistry.get().needsStorageInspection(target.pos)) {
                readCount++;
                advanceNext();
                return;
            }
            if (!UnifiedStorageBridge.isGtDigitalChest(liveTe)) {
                advanceNext();
                return;
            }
            inspectionReason = null;
        }

        if (verifying || !missingHints.isEmpty() || !requiredStock.isEmpty()
                || UnifiedStorageBridge.isGtDigitalChest(liveTe)
                || inspection != null && currentSession == null && (UnifiedStorageBridge.isGtDigitalTank(liveTe)
                || target.pos.distSq(InputOverrideHandler.getPlayerFeet(mc.thePlayer)) > 16)) {
            if (inquiry.storage(target.pos)) return;
            var evidence = StationRegistry.get().storageEvidence(target.pos);
            if (evidence.confidence() == StationRegistry.Confidence.CONFIRMED && evidence.complete()
                    && (beforeStorage == null || evidence.observedMs() > beforeStorage.observedMs())) readCount++;
            // 已记录的取料点仍可在真正取料时核对。查询没回不能从计划中凭空扣掉这份库存。
            else retainedSource = evidence.observedMs() > 0 && evidence.confidence() != StationRegistry.Confidence.CONFLICT
                    && evidence.confidence() != StationRegistry.Confidence.UNKNOWN;
            advanceNext();
            return;
        }
        if (currentSession == null) {
            if (StationRegistry.get().skipChestInspection(mc.theWorld, target.pos)) {
                inspectionReason = "not-inspectable";
                advanceNext();
                return;
            }
            BlockPos3 nextHint = peekNextPhysicalTargetPos(target.pos);
            inspectionReason = "local-window";
            currentOpen = WalkAndOpenAction.storage(target.pos, target.displayName, nextHint);
            currentOpen.requireReachableStand();
            holdTicks = 0;
            ae2Sync.reset();
            currentSession = new ContainerInteractionSession(
                    target.pos,
                    WalkAndOpenOpener.of(currentOpen),
                    new InspectContainerScript(target, liveTe),
                    ContainerInteractionSession.RuntimeBridge.LIVE,
                    StationRegistry.isBinnieCompartmentTile(liveTe)
                            || liveTe instanceof net.minecraft.inventory.IInventory inv && inv.getSizeInventory() > 54
                            ? 80 : 38,
                    40);
        }
        if (currentSession.tick(mc) != IInteractionSession.State.FINISHED) {
            return;
        }
        InteractionResult res = currentSession.result();
        if (res != null && res.isOk()) {
            boolean ae2Published = ae2Window == null || ae2Sync.published();
            if (!ae2Published && visit != null) {
                handOffOrSkip(mc);
                return;
            }
            advanceNext();
            if (ae2Published && shouldExitEarlyAfterCacheUpdate(mc)) {
                done = true;
            }
            return;
        }
        InteractionFailure failCode = res != null ? res.failure() : InteractionFailure.INTERNAL_ERROR;
        String failDetail = res != null ? res.detail() : "";
        // This script is read-only. A listing from a different window is discarded,
        // and a missing initial inventory is never published as an empty chest.
        if (!retriedInspection && currentOpen != null && currentOpen.receivedStorageWindow()
                && (failCode == InteractionFailure.WINDOW_CHANGED || failCode == InteractionFailure.OPEN_TIMEOUT)
                && mc.thePlayer.inventory.getItemStack() == null && !HeadlessContainerHelper.shouldYieldContainerActions(mc)
                && !com.gtnhrts.interaction.click.ClickReceipts.live().unsettled()) {
            retriedInspection = true;
            com.gtnhrts.FailureLog.event("盘点窗口未完成同步，重读一次 @" + target.pos + " " + failDetail);
            cancelCurrentSession(mc);
            ae2Window = null;
            ae2Sync.reset();
            targetTicks = 0;
            if (visit != null) visit.recordProgress();
            return;
        }
        if ((verifying || !requiredStock.isEmpty()) && unverified.isEmpty() && failDetail != null && !failDetail.isBlank())
            unverified = zhEn("仓储未能核实 ", "Storage not verified at ") + target.pos + " · " + failDetail;
        if (failCode == InteractionFailure.APPROACH_UNREACHABLE) {
            skipCurrent(mc);
            return;
        }
        if (UnifiedStorageBridge.isAe2TerminalOrChest(liveTe)) {
            StationRegistry.get().invalidateAe2Snapshot(target.pos);
            StationRegistry.get().flushStorageCacheIfNeeded(true);
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        }
        com.gtnhrts.FailureLog.record(mc, "检查库存", "target=" + target.pos, failDetail);
        handOffOrSkip(mc);
    }

    /** 实体容器只读盘点脚本：交由 {@link ContainerInteractionSession} 统一处理开窗、等待 S30 同步与安全关窗。 */
    private final class InspectContainerScript implements ContainerInteractionScript {
        private final WorldStation target;
        private net.minecraft.tileentity.TileEntity liveTe;
        private final OpeningInventory opening;
        private InteractionFailure failCode;
        private String failDetail = "";
        private boolean ae2Mode;
        private boolean recorded;

        InspectContainerScript(WorldStation target, net.minecraft.tileentity.TileEntity liveTe) {
            this.target = target;
            this.liveTe = liveTe;
            opening = OpeningInventory.capture(liveTe, target.pos);
        }

        @Override
        public boolean isTargetStillValid(Minecraft mc, Container window) {
            var current = mc.theWorld.getTileEntity(target.pos.x, target.pos.y, target.pos.z);
            if (opening == null) return current == liveTe && liveTe != null && !liveTe.isInvalid();
            if (!opening.matchesWindow(window, current)) return false;
            liveTe = current;
            return true;
        }

        @Override
        public StepState tickOpen(Minecraft mc, Container open, GuiClickDriver clicks) {
            if (ae2Mode || UnifiedStorageBridge.isAe2MonitorableContainer(open)
                    || UnifiedStorageBridge.isAe2TerminalOrChest(liveTe)) {
                ae2Mode = true;
                if (!ae2Sync.matches(mc, open, target.pos)) {
                    failCode = InteractionFailure.WINDOW_CHANGED;
                    failDetail = "目标终端或窗口已变化";
                    return StepState.FAILED;
                }
                ae2Window = open;
                if (!ae2Sync.observe(mc, open, target.pos)) {
                    return StepState.CONTINUE;
                }
                boolean cached = ae2Sync.published();
                if (cached) {
                    readCount++;
                    recorded = true;
                } else {
                    GtnhRtsMod.LOG.warn("[ChestIndex] AE2 @{} 未发布库存，终端状态 {}",
                            target.pos, UnifiedStorageBridge.readAe2Snapshot(mc, open).status());
                }
                return StepState.COMPLETE;
            }

            if (++holdTicks < 4 || HeadlessContainerHelper.isAsyncSlotSyncPending(open, holdTicks)) {
                return StepState.CONTINUE;
            }
            if ((visit != null && !visit.inventoryReady(open))
                    || !StationRegistry.get().recordInspectedInventory(target.pos, open)) {
                if (holdTicks >= (CompartmentProxyHelper.isBinnieContainer(open) ? 70 : 40)) {
                    failCode = InteractionFailure.OPEN_TIMEOUT;
                    failDetail = "容器内容未同步完成";
                    return StepState.FAILED;
                }
                return StepState.CONTINUE;
            }
            readCount++;
            recorded = true;
            return StepState.COMPLETE;
        }

        @Override
        public StepState prepareClose(Minecraft mc, Container open, GuiClickDriver clicks) {
            StationRegistry.get().flushStorageCacheIfNeeded(true);
            return StepState.COMPLETE;
        }

        @Override
        public InteractionResult buildSuccessResult(BlockPos3 targetPos) {
            return InteractionResult.success(targetPos)
                    .detail(recorded ? "已盘点" : "终端未发布库存")
                    .build();
        }

        @Override
        public InteractionFailure scriptFailure() {
            return failCode != null ? failCode : InteractionFailure.OPEN_TIMEOUT;
        }

        @Override
        public String scriptFailureDetail() {
            return failDetail;
        }
    }

    private void tickManual(Minecraft mc) {
        Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (!HeadlessContainerHelper.isPlayerOwnedWindow(mc) || !visit.owns(open)) return;
        if (UnifiedStorageBridge.isAe2TerminalOrChest(visit.tile)) {
            if (ae2Window != open) ae2Sync.reset();
            ae2Window = open;
            if (!ae2Sync.matches(mc, open, visit.pos) || !ae2Sync.observe(mc, open, visit.pos) || !ae2Sync.published()) return;
        } else if (!visit.inventoryReady(open) || !StationRegistry.get().recordInspectedInventory(visit.pos, open)) return;
        readCount++;
        StationRegistry.get().flushStorageCacheIfNeeded(true);
        // 玩家仍持有窗口。在玩家关窗之前 TaskManager 会让出下一步。
        advanceNext();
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
        remainingQueue.removeIf(ws -> ws == null || visited.contains(ws.pos)
                || (!forceRefreshPositions.contains(ws.pos) && !StationRegistry.get().needsStorageInspection(ws.pos)));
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
            boolean anyNearbyChest = findItStaleLookupOnly || !requiredStock.isEmpty();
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

            Map<ItemKey, Integer> stock = searchStock(mc);
            int hintIdx = MultiItemFindItPolicy.selectNextMissingHintIndex(missingHints, nextFindItHintIdx, stock, requiredStock);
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
            if (mc.theWorld == null || visited.contains(hp)) continue;
            var partner = StorageAccessConfig.get().chestPartner(hp);
            if (!requiredStock.isEmpty() && (!publicSource(hp, partner) || partner != null && visited.contains(partner))) continue;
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
            if (!alreadyCachedWithHint || !requiredStock.isEmpty()) {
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
        GtnhRtsMod.LOG.info("[ChestIndex] FindIt highlighted {} container(s) -> prioritized={}, staleAdded={}, totalQueue={}",
                hits.size(), prioritized.size(), staleAdded, remainingQueue.size());
    }

    private void tickAe2Sync(Minecraft mc, BlockPos3 pos, Container open) {
        if (!ae2Sync.matches(mc, open, pos)) {
            failAe2Sync(mc, pos, "目标终端或窗口已变化");
            return;
        }
        ae2Window = open;
        if (!ae2Sync.observe(mc, open, pos)) return;
        boolean cached = ae2Sync.published();
        if (cached) readCount++;
        if (!cached) GtnhRtsMod.LOG.warn("[ChestIndex] AE2 @{} 未发布库存，终端状态 {}",
                pos, UnifiedStorageBridge.readAe2Snapshot(mc, open).status());
        StationRegistry.get().flushStorageCacheIfNeeded(true);
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        if (!cached && visit != null) {
            handOffOrSkip(mc);
            return;
        }
        advanceNext();
        if (cached && shouldExitEarlyAfterCacheUpdate(mc)) done = true;
    }

    private void failAe2Sync(Minecraft mc, BlockPos3 pos, String reason) {
        GtnhRtsMod.LOG.warn("[ChestIndex] AE2 @{} {}", pos, reason);
        StationRegistry.get().invalidateAe2Snapshot(pos);
        StationRegistry.get().flushStorageCacheIfNeeded(true);
        HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        if (ae2Window == null || mc.thePlayer.openContainer == ae2Window)
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        handOffOrSkip(mc);
    }

    private void tickWirelessTerminalIndex(Minecraft mc) {
        BlockPos3 pos = StationRegistry.AE2_WIRELESS_POS;
        Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (wirelessRequested && open != null) {
            tickAe2Sync(mc, pos, open);
            return;
        }
        if (!wirelessOpening) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            wirelessOpening = true;
        }
        if (HeadlessContainerHelper.getOpenServerContainer(mc) != null) {
            failAe2Sync(mc, pos, "已有其他窗口打开");
            return;
        }
        if (wirelessCooldownTicks > 0) {
            wirelessCooldownTicks--;
            return;
        }
        if (wirelessRetries >= 6) {
            failAe2Sync(mc, pos, "无线终端打开超时");
            return;
        }
        int res = UnifiedStorageBridge.tryOpenPlayerWirelessTerminal(mc);
        if (res == UnifiedStorageBridge.WIRELESS_WAIT_SYNC) return;
        if (res < 0) {
            failAe2Sync(mc, pos, "没有可打开的已绑定无线终端");
            return;
        }
        if (res > 0) {
            wirelessRequested = true;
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
                BlockPos3 bag = openedBag != null ? openedBag : vpos;
                if (!wirelessRequested || !bag.equals(BackpackStorageBridge.identifyOpenBackpackContainer(mc, open))
                        || !StationRegistry.get().recordInspectedInventory(bag, open)) {
                    if (holdTicks >= 40) skipCurrent(mc);
                    return;
                }
                readCount++;
                StationRegistry.get().flushStorageCacheIfNeeded(true);
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                advanceNext();
                if (shouldExitEarlyAfterCacheUpdate(mc)) done = true;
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
            advanceNext();
            return;
        }
        if (openedBag == null) {
            BlockPos3 actual = BackpackStorageBridge.prepareForOpen(mc, vpos);
            if (!actual.equals(vpos)) {
                StationRegistry.get().invalidateBackpack(vpos);
                openedBag = actual;
                StationRegistry.get().refreshVirtualCarriedBackpacks(mc.thePlayer);
                wirelessCooldownTicks = 3;
                return;
            }
        }
        int res = BackpackStorageBridge.tryOpenVirtualBackpack(mc, openedBag != null ? openedBag : vpos);
        if (res < 0) {
            advanceNext();
            return;
        }
        if (res > 0) {
            wirelessRequested = true;
            HeadlessContainerHelper.markAutoContainerOpenRequested();
        }
        wirelessRetries++;
        wirelessCooldownTicks = (res == 0) ? 3 : 12;
    }

    private boolean shouldExitEarlyAfterCacheUpdate(Minecraft mc) {
        if (missingHints.isEmpty() || mc == null || mc.thePlayer == null) return false;
        var stock = searchStock(mc);
        if (stageCheck) return requiredStock.entrySet().stream()
                .allMatch(gap -> stock.getOrDefault(gap.getKey(), 0) >= gap.getValue());
        for (var item : alternativeStock.entrySet())
            if (count(stock, item.getKey()) > item.getValue()) {
                foundAlternative = true;
                return true;
            }
        for (ItemKey hint : missingHints) {
            if (hint == null || alternativeStock.containsKey(hint)) continue;
            if (count(stock, hint) < requiredStock.getOrDefault(hint, 1)) return false;
        }
        GtnhRtsMod.LOG.info("[ChestIndex] All {} missing hint item(s) now found in local cache — stopping early!",
                missingHints.size());
        return true;
    }

    private void advanceNext() {
        var after = StationRegistry.get().storageEvidence(activeTarget.pos);
        var outcome = inspectionReason != null ? inspectionReason : inquiry.outcome();
        boolean read = readCount > readBeforeVisit;
        if (stockReport != null) stockReport.add(activeTarget, beforeStorage, after, read, outcome);
        else StockCheckReport.log(activeTarget, beforeStorage, after,
                StockCheckReport.classify(beforeStorage, after, read, "current".equals(outcome)), outcome);
        visit = null;
        retriedInspection = false;
        targetTicks = 0;
        var partner = StorageAccessConfig.get().chestPartner(activeTarget.pos);
        visited.add(activeTarget.pos);
        if (partner != null) visited.add(partner);
        if (readCount > readBeforeVisit) {
            checked.add(activeTarget.pos);
            StationRegistry.get().inspectedOutput(activeTarget.pos, null);
            if (partner != null) {
                checked.add(partner);
                StationRegistry.get().inspectedOutput(partner, null);
            }
        } else if (retainedSource) {
            checked.add(activeTarget.pos);
            if (partner != null) checked.add(partner);
        } else if (verifying || !requiredStock.isEmpty()) {
            unread.add(activeTarget.pos);
            if (partner != null) unread.add(partner);
            if (unverified.isEmpty())
                unverified = zhEn("仓储未能核实 ", "Storage not verified at ") + activeTarget.pos;
        }
        retainedSource = false;
        inquiry.reset();
        forceRefreshPositions.remove(activeTarget.pos);
        findItPriorityPositions.remove(activeTarget.pos);
        if (partner != null) findItPriorityPositions.remove(partner);
        openedBag = null;
        currentSession = null;
        currentOpen = null;
        wirelessOpening = false;
        wirelessRequested = false;
        wirelessRetries = 0;
        wirelessCooldownTicks = 0;
        holdTicks = 0;
        ae2Window = null;
        ae2Sync.reset();
        activeTarget = null;
        visitedCount++;
    }
}
