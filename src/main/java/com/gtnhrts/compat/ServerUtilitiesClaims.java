package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageCacheStore;
import com.gtnhrts.world.WorkChunks;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

import java.util.Collection;
import java.util.List;
import java.util.Set;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 仅消费当前连接的客户端领地同步。同步前没有可派工的实体区块。 */
public final class ServerUtilitiesClaims {
    /** 只有请求和答复都已接入时，才能安全使用 ServerUtilities 的查询通道。 */
    public interface Hooked {}

    private static final ClaimSync sync = new ClaimSync();
    private static ClaimSync.Snapshot latest;
    private static WorkChunks current;
    private static ClaimedWorkspaceCache cache;
    private static ClaimSync.Window view;
    private static boolean recordReply;
    private static long loadingSince, rescanAt;
    private static long started, retryAfter;
    private static boolean editing, failed;

    private ServerUtilitiesClaims() {}

    private static long nowMs() { return System.nanoTime() / 1_000_000L; }

    /** 同步中可以展示上次记录。严禁把记录写入工作范围或派工、库存索引。 */
    public static synchronized List<WorldStation> lastDevices() {
        return cache == null || view == null || !waitingForSync() ? List.of() : cache.display(view);
    }

    /** 仅供展示和估算。在领地答复抵达后立即按本次确认范围筛选，绝不作为执行授权。 */
    public static synchronized WorkChunks previewArea() {
        if (cache == null || view == null || current == null || !checkingStations()) return null;
        var cells = latest == null ? cache.visibleCells(view) : latest.cells;
        return cells.isEmpty() ? null : current.withClaims(cells);
    }

    public static synchronized List<WorldStation> previewDevices() {
        return cache != null && view != null && checkingStations() ? cache.display(view) : List.of();
    }

    public static synchronized WorldStation lastDeviceAt(BlockPos3 pos) {
        return cache != null && waitingForSync() ? cache.displayAt(pos) : null;
    }

    public static synchronized void scanned(WorkChunks area, Collection<WorldStation> stations) {
        if (cache != null && latest != null && !recordReply && area == current && rescanAt == 0)
            cache.scanned(area, stations);
    }

    /** 至少收到一次当前连接的确认，且已认领区块实际加载后，才能尝试实体操作。 */
    public static synchronized boolean waitingForSync() {
        var area = StorageAccessConfig.get().workChunks();
        return area.usesClaims() && area.size() == 0
                && (area != current || latest == null || recordReply || !latest.cells.isEmpty());
    }

    /** 刚进入世界时，区块可见不等于 GT 机器和仓室数据包已送达。 */
    public static synchronized boolean checkingStations() {
        return waitingForSync() || loadingChunks() || rescanAt != 0;
    }

    /** 首批区块分次抵达时，短暂等其余区块，避免把边缘未加载的设备直接判为缺失。 */
    public static synchronized boolean loadingChunks() {
        return loadingSince != 0 && nowMs() - loadingSince < ClaimSync.MAX_AGE_MS;
    }

    public static synchronized String workspaceStatus() {
        var area = StorageAccessConfig.get().workChunks();
        if (!area.usesClaims()) return "";
        if (area.size() > 0) return loadingChunks() ? zhEn("等待区块加载", "Loading chunks") : "";
        if (!waitingForSync()) return zhEn("附近没有本队领地", "No team claims nearby");
        if (latest != null && !latest.cells.isEmpty()) return zhEn("等待区块加载", "Loading chunks");
        return zhEn("等待领地同步", "Syncing claims");
    }

    /** 仅在玩家发起需要实体设备的操作时显示。背包内操作无需领地。 */
    public static synchronized String blockedReason() {
        var area = StorageAccessConfig.get().workChunks();
        if (!area.usesClaims() || area.size() > 0) return "";
        if (!waitingForSync()) return zhEn("当前范围内没有可用的本队区块", "No loaded team claims nearby");
        if (latest != null && !latest.cells.isEmpty()) return zhEn("正在等待本队区块加载", "Waiting for team chunks to load");
        if (failed || current != null && nowMs() - started >= ClaimSync.REQUEST_TIMEOUT_MS)
            return zhEn("领地同步较慢，正在自动重试", "Team claims delayed. Retrying automatically");
        return zhEn("正在等待本队领地同步", "Waiting for team claims");
    }

    public static synchronized void newConnection() {
        reset();
        sync.newConnection();
    }

    public static synchronized void reset() {
        if (current != null) StorageAccessConfig.get().updateClaims(current, Set.of());
        current = null;
        cache = null;
        view = null;
        recordReply = false;
        loadingSince = rescanAt = 0;
        latest = null;
        editing = failed = false;
        started = retryAfter = 0;
        sync.reset();
    }

    public static synchronized void requested(int minX, int maxX, int minZ, int maxZ) {
        // 地图可能先于本模组的首次客户端 tick 发起查询。
        sync.requested(minX, maxX, minZ, maxZ, nowMs());
    }

    public static synchronized boolean confirmMarker(int x, int z) {
        return sync.confirmMarker(x, z);
    }

    /** 也覆盖原生领地窗口以外的本地认领操作。 */
    public static synchronized void claimsChanging() {
        sync.invalidate();
        latest = null;
        loadingSince = rescanAt = 0;
        started = nowMs();
        if (current != null) {
            var rules = StorageAccessConfig.get();
            if (rules.updateClaims(current, Set.of())) current = rules.workChunks();
        }
    }

    public static synchronized void received(Object message) {
        var reply = sync.receive(nowMs());
        if (current == null || reply == null || reply.source() != current) return;
        try {
            ServerUtilitiesClient.read(message, reply);
            latest = reply;
            recordReply = true;
            failed = false;
        } catch (LinkageError | RuntimeException ex) {
            warn(ex);
        }
    }

    public static synchronized void tick(Minecraft mc) {
        var rules = StorageAccessConfig.get();
        WorkChunks range = rules.workChunks();
        if (!range.usesClaims()) {
            if (current != null) reset();
            return;
        }
        long now = nowMs();
        if (current != range) {
            reset();
            started = now;
            current = range;
            cache = new ClaimedWorkspaceCache(mc.mcDataDir.toPath(), StorageCacheStore.resolveCurrentWorldKey(mc),
                    mc.thePlayer.dimension, mc.thePlayer.getUniqueID());
        }

        try {
            if (retryAfter != 0 && now < retryAfter) return;
            view = new ClaimSync.Window(mc.thePlayer.dimension, (int) Math.floor(mc.thePlayer.posX) >> 4,
                    (int) Math.floor(mc.thePlayer.posZ) >> 4, mc.gameSettings.renderDistanceChunks + 1);
            boolean open = ServerUtilitiesClient.editing(mc);
            // 编辑期间可能随时取消认领。进图就撤销旧授权，关图后只接受重新发起的查询。
            if (editing != open) {
                sync.invalidate();
                latest = null;
                started = now;
            }
            editing = open;
            boolean due = sync.due(view, now);
            if (latest != null && (sync.waitingForMarker() || latest.expired(now))) {
                latest = null;
                started = now;
            }
            if (recordReply && latest != null) {
                cache.confirm(latest);
                recordReply = false;
            }
            var cells = latest == null ? Set.<WorkChunks.Cell>of() : latest.changedCells(view,
                    cell -> StationRegistry.loadedStorageChunk(mc.theWorld, cell.blockX(), 64, cell.blockZ()) != null);
            if (cells != null && rules.updateClaims(range, cells)) {
                current = rules.workChunks();
                sync.advanceRange(range, current);
                if (cells.isEmpty()) rescanAt = 0;
                else {
                    ClientWarmupManager.get().requestStationScan(mc);
                    if (range.size() == 0) rescanAt = now + 1_500L;
                }
            }
            if (latest == null || current.size() == latest.cells.size()) loadingSince = 0;
            else if (loadingSince == 0) loadingSince = now;
            if (rescanAt != 0 && now >= rescanAt) {
                rescanAt = 0;
                if (current.size() > 0) ClientWarmupManager.get().requestStationScan(mc);
            }
            if (open) return;
            int marker = sync.nextMarker(now);
            if (marker != 0) ServerUtilitiesClient.requestMarker(marker);
            if (due) {
                sync.start(current, view);
                try {
                    ServerUtilitiesClient.refresh(view);
                } finally {
                    sync.end();
                }
            }
        } catch (LinkageError | RuntimeException ex) {
            warn(ex);
        }
    }

    private static void warn(Throwable ex) {
        latest = null;
        loadingSince = rescanAt = 0;
        sync.invalidate();
        retryAfter = nowMs() + ClaimSync.MAX_AGE_MS;
        var rules = StorageAccessConfig.get();
        if (rules.updateClaims(current, Set.of())) current = rules.workChunks();
        if (!failed) GtnhRtsMod.LOG.warn("无法读取 ServerUtilities 本队认领区块", ex);
        failed = true;
    }
}
