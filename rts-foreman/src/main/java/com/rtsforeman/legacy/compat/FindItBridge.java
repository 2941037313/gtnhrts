package com.rtsforeman.legacy.compat;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.item.ItemStack;
import net.minecraft.world.ChunkPosition;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * 针对 GTNH 2.9.0 内置 {@code FindIt} 模组（默认快捷键：{@code Y}）的纯客户端软反射桥接层。
 *
 * <p>发送标准的 {@code FindItemRequest} 查询请求（严格遵守 FindIt 的服务端冷却时间），并从
 * {@code ClientBlockFindService.blockHighlighter.positions} 读取服务端返回的容器坐标，
 * 使 {@code ChestIndexAction} 能够优先仅打开确实存放了缺失材料的未缓存箱子。</p>
 */
public final class FindItBridge {
    public static final long MIN_COOLDOWN_MS = 650L;

    private static volatile boolean initialized;
    private static volatile boolean available;
    private static Object networkChannel;
    private static Method mSendToServer;
    private static Constructor<?> ctorFindItemRequest;
    private static Method mClientBlockFindGetInstance;
    private static Field fBlockHighlighter;
    private static Field fHighlighterPositions;
    private static Field fHighlighterExpire;
    private static int cachedSearchRadius = 16;

    private static volatile long lastRequestMs;

    private FindItBridge() {}

    /**
     * FindIt 查询专用的纯 Java 元数据清洗器：将通配符损伤值（{@code 32767} / {@code < 0}）钳制为 {@code 0}，
     * 使矿辞（OreDict）/通配符 {@link com.rtsforeman.legacy.production.recipe.ItemKey} 能够正常匹配箱子中的真实物品堆叠。
     */
    public static int normalizeFindItMeta(int rawDamage) {
        return (rawDamage < 0 || rawDamage == Short.MAX_VALUE) ? 0 : rawDamage;
    }

    /** 当处于 FindIt 的客户端/服务端请求冷却窗口期内时返回 true。 */
    public static boolean isOnCooldown() {
        return isOnCooldown(lastRequestMs, System.currentTimeMillis());
    }

    public static boolean isOnCooldown(long lastSentMs, long nowMs) {
        return lastSentMs > 0L && (nowMs - lastSentMs) < MIN_COOLDOWN_MS;
    }

    private static synchronized void init() {
        if (initialized) return;
        try {
            Class<?> clsNet = Class.forName("com.gtnh.findit.FindItNetwork");
            Field fChan = clsNet.getField("CHANNEL");
            networkChannel = fChan.get(null);
            if (networkChannel == null) return;

            Class<?> clsIMessage = Class.forName("cpw.mods.fml.common.network.simpleimpl.IMessage");
            mSendToServer = networkChannel.getClass().getMethod("sendToServer", clsIMessage);

            Class<?> clsReq = Class.forName("com.gtnh.findit.service.itemfinder.FindItemRequest");
            ctorFindItemRequest = clsReq.getConstructor(ItemStack.class);

            Class<?> clsClientBlockSvc = Class.forName("com.gtnh.findit.service.blockfinder.ClientBlockFindService");
            mClientBlockFindGetInstance = clsClientBlockSvc.getMethod("getInstance");
            fBlockHighlighter = clsClientBlockSvc.getDeclaredField("blockHighlighter");
            fBlockHighlighter.setAccessible(true);

            Class<?> clsHighlighter = Class.forName("com.gtnh.findit.fx.BlockHighlighter");
            fHighlighterPositions = clsHighlighter.getDeclaredField("positions");
            fHighlighterPositions.setAccessible(true);
            fHighlighterExpire = clsHighlighter.getDeclaredField("expireHighlight");
            fHighlighterExpire.setAccessible(true);

            try {
                Class<?> clsCfg = Class.forName("com.gtnh.findit.FindItConfig");
                Field fRad = clsCfg.getField("SEARCH_RADIUS");
                int r = fRad.getInt(null);
                if (r > 0 && r <= 64) {
                    cachedSearchRadius = r;
                }
            } catch (Throwable ignored) {}

            available = true;
        } catch (Throwable t) {
            available = false;
            GtnhRtsMod.LOG.debug("[FindItBridge] FindIt mod unavailable: {}", t.toString());
        } finally {
            initialized = true;
        }
    }

    public static boolean isAvailable() {
        if (!initialized) init();
        return available;
    }

    public static int getSearchRadius() {
        if (!initialized) init();
        return cachedSearchRadius;
    }

    /**
     * 清除客户端上先前高亮显示的 FindIt 坐标，确保新一轮探测不会读到过期的旧命中结果。
     */
    public static void clearHighlightedPositions() {
        if (!isAvailable()) return;
        try {
            Object svc = mClientBlockFindGetInstance.invoke(null);
            if (svc == null) return;
            Object hl = fBlockHighlighter.get(svc);
            if (hl == null) return;
            fHighlighterExpire.setLong(hl, 0L);
            Object raw = fHighlighterPositions.get(hl);
            if (raw instanceof Collection) {
                ((Collection<?>) raw).clear();
            }
        } catch (Throwable ignored) {}
    }

    /**
     * 通过 GTNH FindIt 发送一次合法的 {@code FindItemRequest} 请求（与在 NEI 中按下 {@code Y} 键发送的数据包完全一致）。
     * 严格遵守 FindIt 服务端冷却限制，绝不刷包。
     *
     * @return 若请求包已成功发送则返回 {@code true}；若模组不可用、物品无效或处于冷却中则返回 {@code false}。
     */
    public static boolean requestFindItem(ItemStack target) {
        if (!isAvailable() || target == null || target.getItem() == null) return false;
        long now = System.currentTimeMillis();
        if (isOnCooldown(lastRequestMs, now)) return false;
        try {
            ItemStack copy = target.copy();
            copy.stackSize = 1;
            int clampedMeta = normalizeFindItMeta(copy.getItemDamage());
            if (copy.getItemDamage() != clampedMeta) {
                copy.setItemDamage(clampedMeta);
            }
            Object packet = ctorFindItemRequest.newInstance(copy);
            mSendToServer.invoke(networkChannel, packet);
            lastRequestMs = now;
            GtnhRtsMod.LOG.info("[FindItBridge] Sent FindItemRequest for {} (meta={}, radius={})",
                    copy.getDisplayName(), clampedMeta, cachedSearchRadius);
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[FindItBridge] Failed sending FindItemRequest: {}", t.toString());
            return false;
        }
    }

    /**
     * 读取服务端 {@code BlockFoundResponse} 返回的当前高亮容器坐标列表。
     * 通过 {@link Collection#toArray()} 对 {@code positions} 做快照拷贝，防止 Netty 线程并发更新高亮列表时抛出 {@code ConcurrentModificationException}。
     */
    public static List<BlockPos3> getHighlightedPositions() {
        if (!isAvailable()) return Collections.emptyList();
        try {
            Object svc = mClientBlockFindGetInstance.invoke(null);
            if (svc == null) return Collections.emptyList();
            Object hl = fBlockHighlighter.get(svc);
            if (hl == null) return Collections.emptyList();
            long expire = fHighlighterExpire.getLong(hl);
            if (expire <= System.currentTimeMillis()) return Collections.emptyList();
            Object raw = fHighlighterPositions.get(hl);
            if (!(raw instanceof Collection)) return Collections.emptyList();
            Object[] snapshot = ((Collection<?>) raw).toArray();
            if (snapshot.length == 0) return Collections.emptyList();
            List<BlockPos3> out = new ArrayList<>(snapshot.length);
            for (Object o : snapshot) {
                if (o instanceof ChunkPosition) {
                    ChunkPosition cp = (ChunkPosition) o;
                    out.add(new BlockPos3(cp.chunkPosX, cp.chunkPosY, cp.chunkPosZ));
                }
            }
            return out;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[FindItBridge] Failed reading highlighted positions: {}", t.toString());
            return Collections.emptyList();
        }
    }
}
