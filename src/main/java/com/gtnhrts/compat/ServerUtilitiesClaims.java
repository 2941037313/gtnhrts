package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorkChunks;
import net.minecraft.client.Minecraft;

import java.util.Set;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 仅消费当前连接的客户端领地同步。同步前没有可派工的实体区块。 */
public final class ServerUtilitiesClaims {
    /** 只有请求和答复都已接入时，才能安全使用 ServerUtilities 的查询通道。 */
    public interface Hooked {}

    private static final ClaimSync sync = new ClaimSync();
    private static ClaimSync.Snapshot latest;
    private static WorkChunks current;
    private static long started, retryAfter;
    private static boolean editing, failed;

    private ServerUtilitiesClaims() {}

    private static long nowMs() { return System.nanoTime() / 1_000_000L; }

    /** 仅在玩家发起需要实体设备的操作时显示。背包内操作无需领地。 */
    public static synchronized String blockedReason() {
        var area = StorageAccessConfig.get().workChunks();
        if (!area.usesClaims() || area.size() > 0) return "";
        if (latest != null) return zhEn("当前范围内没有可用的本队区块", "No loaded team claims nearby");
        if (failed || current != null && nowMs() - started >= ClaimSync.MAX_AGE_MS)
            return zhEn("无法同步本队领地，请检查服务器的领地设置", "Team claims unavailable. Check server claim settings.");
        return zhEn("正在等待本队领地同步", "Waiting for team claims");
    }

    public static synchronized void reset() {
        if (current != null) StorageAccessConfig.get().updateClaims(current, Set.of());
        current = null;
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
        started = nowMs();
        if (current != null) {
            var rules = StorageAccessConfig.get();
            if (rules.updateClaims(current, Set.of())) current = rules.workChunks();
        }
    }

    public static synchronized void received(Object message) {
        var reply = sync.receive(nowMs());
        if (current == null || reply == null || reply.source != current) return;
        try {
            ServerUtilitiesClient.read(message, reply);
            latest = reply;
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
        }

        try {
            if (retryAfter != 0 && now < retryAfter) return;
            var view = new ClaimSync.Window(mc.thePlayer.dimension, (int) Math.floor(mc.thePlayer.posX) >> 4,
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
            if (sync.waitingForMarker() || latest != null && latest.expired(now)) latest = null;
            var cells = latest == null ? Set.<WorkChunks.Cell>of() : latest.changedCells(view,
                    cell -> StationRegistry.loadedStorageChunk(mc.theWorld, cell.blockX(), 64, cell.blockZ()) != null);
            if (cells != null && rules.updateClaims(range, cells)) {
                current = rules.workChunks();
                if (!cells.isEmpty()) ClientWarmupManager.get().requestStationScan(mc);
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
        sync.invalidate();
        retryAfter = nowMs() + ClaimSync.MAX_AGE_MS;
        var rules = StorageAccessConfig.get();
        if (rules.updateClaims(current, Set.of())) current = rules.workChunks();
        if (!failed) GtnhRtsMod.LOG.warn("无法读取 ServerUtilities 本队认领区块", ex);
        failed = true;
    }
}
