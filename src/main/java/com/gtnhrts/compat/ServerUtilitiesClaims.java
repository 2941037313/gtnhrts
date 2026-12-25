package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorkChunks;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;

import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 仅消费当前连接的客户端领地同步。同步前没有可派工的实体区块。 */
public final class ServerUtilitiesClaims {
    private static final ClaimSync sync = new ClaimSync();
    private static final AtomicReference<ClaimSync.Snapshot> response = new AtomicReference<>();
    private static volatile boolean tracking;
    private static WorkChunks current;
    private static ClaimSync.Window lastView;
    private static long nextRequest, lastReply, started;
    private static boolean editing, failed;

    private ServerUtilitiesClaims() {}

    public static boolean available() {
        return Loader.isModLoaded("serverutilities") && Loader.isModLoaded("navigator");
    }

    public static boolean openMap() {
        if (!available()) return false;
        try {
            ServerUtilitiesClient.open();
            return true;
        } catch (LinkageError | RuntimeException ex) {
            warn(ex);
            return false;
        }
    }

    public static String status(WorkChunks area) {
        if (!available()) return zhEn("缺少 ServerUtilities 或 Navigator，已停止扫描", "Claims unavailable. Scanning suspended.");
        if (area.size() > 0) return zhEn("仅使用当前维度已加载的本队领地，仍遵守设备和基地限制",
                "Only loaded team claims in this dimension. Device and base limits still apply.");
        if (lastReply == 0) {
            if (started != 0 && Minecraft.getSystemTime() - started > 10_000)
                return zhEn("服务器未同步领地，请检查认领功能或切回跟随玩家",
                        "No claim data. Check server claims or switch to Follow.");
            return zhEn("等待 ServerUtilities 同步本队领地", "Waiting for ServerUtilities to sync team claims");
        }
        return zhEn("附近没有本队领地，请在 ServerUtilities 地图中认领", "No team claims nearby. Claim chunks in ServerUtilities.");
    }

    public static synchronized void reset() {
        tracking = editing = failed = false;
        current = null;
        response.set(null);
        lastView = null;
        nextRequest = lastReply = started = 0;
        sync.reset();
    }

    public static synchronized void requested(int minX, int maxX, int minZ, int maxZ) {
        if (!tracking) return;
        long now = Minecraft.getSystemTime();
        if (sync.requested(minX, maxX, minZ, maxZ, now)) nextRequest = now + 5_000;
    }

    public static synchronized void received(Object message) {
        if (!tracking) return;
        var reply = sync.receive(Minecraft.getSystemTime());
        if (reply == null) return;
        try {
            ServerUtilitiesClient.read(message, reply);
            response.set(reply);
        } catch (LinkageError | RuntimeException ex) {
            warn(ex);
        }
    }

    public static void tick(Minecraft mc) {
        var rules = StorageAccessConfig.get();
        WorkChunks range = rules.workChunks();
        if (!range.usesClaims()) {
            if (tracking) reset();
            return;
        }
        if (!available()) return;
        long now = Minecraft.getSystemTime();
        if (current != range) {
            reset();
            started = now;
            current = range;
            tracking = true;
        }

        var reply = response.getAndSet(null);
        Set<WorkChunks.Cell> cells = null;
        if (reply != null && reply.source == range && reply.window.dimension() == mc.thePlayer.dimension) {
            lastReply = now;
            cells = reply.cells;
        } else if (lastReply > 0 && now - lastReply > 30_000) {
            lastReply = 0;
            cells = Set.of();
        }
        if (cells != null && rules.updateClaims(range, cells)) {
            range = current = rules.workChunks();
            ClientWarmupManager.get().requestStationScan(mc);
        }

        try {
            boolean open = ServerUtilitiesClient.editing(mc);
            if (editing && !open) nextRequest = 0;
            editing = open;
            int x = (int) Math.floor(mc.thePlayer.posX) >> 4;
            int z = (int) Math.floor(mc.thePlayer.posZ) >> 4;
            int radius = mc.gameSettings.renderDistanceChunks + 1;
            var view = new ClaimSync.Window(mc.thePlayer.dimension, x, z, radius);
            if (!view.equals(lastView)) nextRequest = 0;
            if (now < nextRequest) return;
            lastView = view;
            nextRequest = now + 500; // 原生地图刚发过请求时，由 ServerUtilities 自己限频。
            synchronized (ServerUtilitiesClaims.class) {
                sync.start(range, view);
                try {
                    ServerUtilitiesClient.refresh(view);
                } finally {
                    sync.end();
                }
            }
        } catch (LinkageError | RuntimeException ex) {
            nextRequest = now + 10_000;
            warn(ex);
        }
    }

    private static void warn(Throwable ex) {
        if (!failed) GtnhRtsMod.LOG.warn("无法读取 ServerUtilities 本队认领区块", ex);
        failed = true;
    }
}
