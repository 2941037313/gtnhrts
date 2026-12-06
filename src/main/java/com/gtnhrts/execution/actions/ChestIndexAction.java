package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.compat.FindItBridge;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.execution.HeadlessContainerHelper;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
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
 * Pure-client on-demand storage indexer with persistent local disk caching:
 * <ul>
 *   <li>Only opens storage containers that are NOT already in {@link StationRegistry}'s local cache
 *       (or explicitly flagged stale via {@link FindItBridge} / AE2 Wireless Terminal refresh);</li>
 *   <li>Supports zero-walk in-place indexing of the player's linked {@code AE2_WIRELESS_POS} terminal
 *       by sending a legit right-click and waiting for {@code GuiMEMonitorable}'s live {@code ItemRepo};</li>
 *   <li>When missing item hints are provided, calls GTNH's built-in {@code FindIt} ({@code Y}-key search)
 *       to pinpoint which nearby chest(s) hold the missing material, prioritizes those exact coordinates,
 *       and exits early once the missing material is cached;</li>
 *   <li>Flushes every read container immediately to {@code config/gtnhrts/storage_cache/} so subsequent
 *       tasks and future sessions never re-open already-read chests.</li>
 * </ul>
 */
public final class ChestIndexAction {

    /**
     * Pure-Java headless-safe dynamic greedy nearest-neighbor routing helpers (zero Minecraft dependencies).
     *
     * <p>Priority tiers:
     * <ol>
     *   <li>{@link WorldStation#AE2_WIRELESS_POS} (zero walking!)</li>
     *   <li>FindIt-highlighted priority containers (nearest-neighbor within tier)</li>
     *   <li>Remaining uncached containers (nearest-neighbor within tier)</li>
     * </ol>
     */
    public static final class Routing {
        private Routing() {}

        /**
         * Squared Euclidean travel cost with mild floor-change penalty when {@code |dy| > 2}
         * so stacked chests/drawers on the same floor ({@code |dy| <= 2}) are visited immediately
         * before climbing stairs to another floor.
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
     * Pure-Java headless-testable multi-item FindIt progression policy:
     * sequentially selects every still-missing non-fluid item in {@code missingHints} before falling back
     * to a blind base-wide chest sweep.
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

    // GTNH FindIt (Y-key) targeted search phase across ALL missing non-fluid hints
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
        // Only run FindIt if we have at least one non-fluid missing hint and FindIt mod is present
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
        BaritoneEngine.get().cancel();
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

        // Phase 0: Optional GTNH FindIt (Y-key) pinpoint query across ALL still-missing non-fluid items
        if (!findItPhaseDone) {
            tickFindItPhase(mc);
            return;
        }

        // Dynamically pick the nearest unvisited container from the player's LIVE current feet!
        if (activeTarget == null) {
            pruneAlreadyCachedFromRemaining();
            // Before falling back to any blind non-priority chest, query FindIt for the next still-missing hint!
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
        boolean forceRefresh = forceRefreshPositions.contains(target.pos);
        if (!forceRefresh && StationRegistry.get().hasCachedStorage(target.pos)) {
            advanceNext();
            return;
        }

        // Special fast path: in-place pure-client AE2 Wireless Terminal or carried/worn Backpack sync (ZERO walking!)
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
        if (com.gtnhrts.compat.StorageDrawerBridge.isClientSyncedStorage(liveTe)) {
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
                // Wait until AE2 PacketMEInventoryUpdate stabilizes (or max 25 ticks if empty)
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
            // Skip unreachable chest and dynamically pick the next nearest chest from live feet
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
            // Check whether any physical chest exists nearby or we are doing stale-cache lookup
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

            // Respect FindIt's 650ms request cooldown cleanly before sending the next sequential item query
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
            // Visit newly highlighted priority chest(s) now; if later hints are still missing after priority chests
            // are read, tick() automatically resumes FindIt for nextFindItHintIdx before any blind chest sweep!
            findItPhaseDone = true;
            return;
        }

        // Zero hits for this hint -> stay in FindIt phase to query the next missing hint sequentially!
        if (!hasRemainingFindItHints(mc)) {
            if (findItStaleLookupOnly && !anyFindItHitFound && findItPriorityPositions.isEmpty()) {
                // Targeted FindIt lookup across ALL missing hints returned zero hits -> do NOT wander to uncached chests!
                remainingQueue.clear();
            }
            findItPhaseDone = true;
        }
    }

    private void applyFindItPrioritization(Minecraft mc, List<BlockPos3> hits) {
        Set<BlockPos3> hitSet = new LinkedHashSet<>(hits);
        List<WorldStation> prioritized = new ArrayList<>();
        List<WorldStation> remaining = new ArrayList<>();

        // Keep zero-walk virtual storages + previously found priority chests + new FindIt hits prioritized!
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

        // Also include any already-cached chest that FindIt says NOW contains our missing item (stale cache refresh!)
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

    private void tickVirtualBackpackIndex(Minecraft mc, BlockPos3 vpos) {
        Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (open != null) {
            holdTicks++;
            if (holdTicks >= 4) {
                StationRegistry.get().recordOpenStorageContainer(vpos, open);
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
        int res = com.gtnhrts.compat.BackpackStorageBridge.tryOpenVirtualBackpack(mc, vpos);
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
