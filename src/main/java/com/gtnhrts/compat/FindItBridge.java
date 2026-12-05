package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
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
 * Pure-client soft-reflection bridge for GTNH 2.9.0's built-in {@code FindIt} mod (default key: {@code Y}).
 *
 * <p>Sends standard {@code FindItemRequest} queries (respecting FindIt's server cooldown) and reads the
 * server-returned container coordinates from {@code ClientBlockFindService.blockHighlighter.positions}
 * so {@code ChestIndexAction} can prioritize opening only the exact uncached chests holding a missing material.</p>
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
     * Pure-Java metadata sanitizer for FindIt queries: clamps wildcard metadata ({@code 32767} / {@code < 0})
     * to {@code 0} so OreDictionary/wildcard {@link com.gtnhrts.recipe.ItemKey}s match real chest stacks.
     */
    public static int normalizeFindItMeta(int rawDamage) {
        return (rawDamage < 0 || rawDamage == Short.MAX_VALUE) ? 0 : rawDamage;
    }

    /** Returns true while within FindIt's client/server request cooldown window. */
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
     * Clears any previously highlighted FindIt positions on the client so a new probe never sees stale hits.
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
     * Sends a single legit {@code FindItemRequest} via GTNH FindIt (same packet as pressing {@code Y} in NEI).
     * Respects FindIt's server-side cooldown so requests are never spammed.
     *
     * @return {@code true} if the request packet was sent; {@code false} if unavailable, invalid stack, or on cooldown.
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
     * Reads the currently active highlighted container coordinates returned by the server's {@code BlockFoundResponse}.
     * Snapshots {@code positions} via {@link Collection#toArray()} to avoid {@code ConcurrentModificationException}
     * if Netty updates the highlight list concurrently.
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
