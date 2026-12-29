package com.rtsforeman.compat.gtnhrts;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;

import com.rtsforeman.legacy.compat.StorageDrawerBridge;
import com.rtsforeman.legacy.compat.UnifiedStorageBridge;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import com.rtsforeman.legacy.world.WorldStation;
import com.rtsforeman.RtsForeman;
import com.rtsforeman.mixin.StationRegistryAccess;
import com.rtsforeman.scan.ForemanStations.Entry;
import com.rtsforeman.world.BlockPos3;
import com.rtsforeman.world.DoubleChests;
import com.rtsforeman.world.Station;
import com.rtsforeman.world.StationType;

/**
 * gtnhrts 适配层（2026-12-24 P1a）：把原来散在 {@code ForemanStations} 里的所有 gtnhrts 访问搬到这里。
 * 只有这个包（以及两个 gtnhrts 专用 Mixin）还 import {@code com.rtsforeman.legacy.*}；P2 拆双向注入后整类删除。
 *
 * <p>职责：① 用 gtnhrts 的 TileEntity 分类器识别站点（{@link #inspect}）并转成自有 {@link Station}；
 * ② 把账本站点注入 gtnhrts 的 all/active/storageContents 表（{@link #sync}）同时清掉账本之外的；
 * ③ 绑定/解绑时刷新箱内容（{@link #refreshBoundStorageAt}/{@link #refreshBoundStorageContents}）。</p>
 */
public final class GtnhrtsStationSync {

    /** coordinates previously injected into gtnhrts' registry (gtnhrts BlockPos3), for cleanup */
    private final Map<String, com.rtsforeman.legacy.world.BlockPos3> injected = new LinkedHashMap<>();
    private long lastSyncAtMs = 0L;
    private long lastSyncAttemptAtMs = 0L;
    private String lastSyncError = "";

    // ------------------------------------------------------------------ state accessors

    public long lastSyncAtMs() {
        return lastSyncAtMs;
    }

    public long lastSyncAttemptAtMs() {
        return lastSyncAttemptAtMs;
    }

    public String lastSyncError() {
        return lastSyncError;
    }

    public void clearInjected() {
        injected.clear();
    }

    public void resetState() {
        lastSyncAtMs = 0L;
        lastSyncAttemptAtMs = 0L;
        lastSyncError = "";
    }

    /** Record a sync-related error for telemetry (was ForemanStations.lastSyncError in P0). */
    public void noteError(Throwable t) {
        lastSyncError = String.valueOf(t);
    }

    /** gtnhrts 的 StorageAccessConfig 通常是它的扫描器加载的；扫描被我们拦了，自己确保加载。 */
    public void ensureAccessLoaded(String key, int dim) {
        try {
            StorageAccessConfig.get().ensureLoadedFor(key, dim);
        } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------------ conversions

    static BlockPos3 own(com.rtsforeman.legacy.world.BlockPos3 p) {
        return p == null ? null : new BlockPos3(p.x, p.y, p.z);
    }

    static com.rtsforeman.legacy.world.BlockPos3 nativePos(BlockPos3 p) {
        return p == null ? null : new com.rtsforeman.legacy.world.BlockPos3(p.x, p.y, p.z);
    }

    static List<BlockPos3> ownList(List<com.rtsforeman.legacy.world.BlockPos3> src) {
        List<BlockPos3> out = new ArrayList<>();
        if (src != null) {
            for (com.rtsforeman.legacy.world.BlockPos3 p : src) {
                if (p != null) out.add(new BlockPos3(p.x, p.y, p.z));
            }
        }
        return out;
    }

    /** gtnhrts WorldStation → 自有 Station（把原生对象挂在 nativeStation 上，注入时原样放回）。 */
    public static Station toStation(WorldStation ws) {
        if (ws == null) return null;
        try {
            StationType type = ws.type == null ? null : StationType.valueOf(ws.type.name());
            return new Station(own(ws.pos), type, ws.machineId, ws.displayName, ws.tier, ws.metaTileId,
                    ws.configuredCircuit, ws.heatCapacity, ws.insideCleanroom, ws.isUnderpowered(),
                    ownList(ws.inputBuses), ownList(ws.outputBuses),
                    ownList(ws.inputHatches), ownList(ws.outputHatches), ws);
        } catch (Throwable t) {
            RtsForeman.LOG.warn("Could not convert gtnhrts station: " + t);
            return null;
        }
    }

    // ------------------------------------------------------------------ inspect

    /**
     * Inspect a block using gtnhrts' full TileEntity classifier (P1a; P1b swaps this for our own
     * MachineInspector). Returns a Station that also carries the native WorldStation.
     */
    public static Station inspect(World world, int x, int y, int z) {
        // These vanilla workstations have no TileEntity. Only inspect coordinates selected by the ledger.
        if (world == null || !world.blockExists(x, y, z)) return null;
        var block = world.getBlock(x, y, z);
        var pos = new com.rtsforeman.legacy.world.BlockPos3(x, y, z);
        if (block == Blocks.cauldron) return toStation(WorldStation.cauldron(pos));
        if (block == Blocks.crafting_table) return toStation(WorldStation.craftingStation(pos, block.getLocalizedName()));
        TileEntity te = world.getTileEntity(x, y, z);
        if (te == null || te.isInvalid()) return null;
        try {
            StationRegistryAccess access = (StationRegistryAccess) (Object) StationRegistry.get();
            WorldStation ws = access.rtsforeman$classifyTileEntity(world, te, pos);
            return toStation(ws);
        } catch (Throwable ignored) {}
        return null;
    }

    // ------------------------------------------------------------------ queries

    public boolean isRegistered(BlockPos3 pos) {
        if (pos == null) return false;
        try {
            StationRegistryAccess access = (StationRegistryAccess) (Object) StationRegistry.get();
            Map<com.rtsforeman.legacy.world.BlockPos3, WorldStation> all = access.rtsforeman$allDiscoveredStations();
            return all != null && all.get(nativePos(pos)) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean isActive(BlockPos3 pos) {
        if (pos == null) return false;
        try {
            StationRegistryAccess access = (StationRegistryAccess) (Object) StationRegistry.get();
            Map<com.rtsforeman.legacy.world.BlockPos3, WorldStation> active = access.rtsforeman$activeStations();
            return active != null && active.get(nativePos(pos)) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 该账本条目在 gtnhrts 里实际注入的坐标：先查 {@code injected.get(key)}，没有才退回账本坐标。
     * 必须保留这个查找——有些站点 classify 出来的 {@code WorldStation.pos} 与账本坐标不同
     * （例如铁路焦炉：pos 是计算出的外壁交互点，不是账本登记的那块砖），旧代码就是靠 injected 表对齐的。
     */
    public BlockPos3 injectedPos(String key, int x, int y, int z) {
        com.rtsforeman.legacy.world.BlockPos3 p = injected.get(key);
        return p != null ? own(p) : new BlockPos3(x, y, z);
    }

    /** 解除注入 + 让 gtnhrts 的库存/UI 修订号失效 + 落盘（原 unbindAt 里那段的三连）。 */
    public void forget(BlockPos3 pos) {
        if (pos == null) return;
        if (!isRegistered(pos)) return;
        forgetInRts(nativePos(pos));
        bumpInRts();
        flushRtsStorageCache();
    }

    // ------------------------------------------------------------------ storage contents

    /** Let gtnhrts import client-synced inventory data for a freshly bound container if available. */
    public void refreshBoundStorageAt(Minecraft mc, Entry e) {
        if (!"STORAGE".equals(e.type) || mc == null || mc.theWorld == null) return;
        try {
            com.rtsforeman.legacy.world.BlockPos3 pos = new com.rtsforeman.legacy.world.BlockPos3(e.x, e.y, e.z);
            // Binding publishes a station. Only an observed inventory may populate storageContents.
            StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, pos);
            bumpInRts();
            flushRtsStorageCache();
        } catch (Throwable t) {
            RtsForeman.LOG.warn("Could not refresh bound storage contents at " + e.x + "," + e.y + "," + e.z + ": " + t);
        }
    }

    /**
     * Replaces gtnhrts' cancelled nearby automatic storage refresh for bound containers only:
     * client-synced containers (drawers, JABBA, GT digital/tanks) are read directly, and
     * HoloInventory snapshots are imported into storages currently injected in gtnhrts' map.
     */
    public void refreshBoundStorageContents(Minecraft mc, List<Entry> entries, int dim) {
        World world = mc == null ? null : mc.theWorld;
        if (world == null || entries == null) return;
        StationRegistryAccess access = (StationRegistryAccess) (Object) StationRegistry.get();
        Map<com.rtsforeman.legacy.world.BlockPos3, Map<com.rtsforeman.legacy.production.recipe.ItemKey, Integer>> contents;
        try {
            contents = access.rtsforeman$storageContents();
        } catch (Throwable t) {
            contents = null;
        }
        Map<com.rtsforeman.legacy.world.BlockPos3, Map<com.rtsforeman.legacy.production.recipe.ItemKey, Integer>> before =
                new LinkedHashMap<>();
        boolean hasStorage = false;
        for (Entry e : new ArrayList<>(entries)) {
            if (e.dim != dim || !"STORAGE".equals(e.type)) continue;
            com.rtsforeman.legacy.world.BlockPos3 pos = new com.rtsforeman.legacy.world.BlockPos3(e.x, e.y, e.z);
            if (!world.blockExists(pos.x, pos.y, pos.z)) continue;
            TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
            if (te == null || te.isInvalid()) continue;
            hasStorage = true;
            Map<com.rtsforeman.legacy.production.recipe.ItemKey, Integer> prior = contents == null ? null : contents.get(pos);
            before.put(pos, prior == null ? null
                    : new LinkedHashMap<com.rtsforeman.legacy.production.recipe.ItemKey, Integer>(prior));
            try {
                if (StorageDrawerBridge.isClientSyncedStorage(te)
                    && !UnifiedStorageBridge.isDrawerControllerOrSlave(te)) {
                    StationRegistry.get().ensureStorageRegisteredAt(world, pos);
                }
            } catch (Throwable t) {
                RtsForeman.LOG.warn("Bound storage refresh failed at " + e.x + "," + e.y + "," + e.z + ": " + t);
            }
        }
        if (!hasStorage) return;
        try {
            access.rtsforeman$importHoloInventoryCache(dim);
            if (contents != null) {
                for (Map.Entry<com.rtsforeman.legacy.world.BlockPos3,
                        Map<com.rtsforeman.legacy.production.recipe.ItemKey, Integer>> en : before.entrySet()) {
                    if (!Objects.equals(en.getValue(), contents.get(en.getKey()))) {
                        access.rtsforeman$bumpStorageRevision();
                        break;
                    }
                }
            }
        } catch (Throwable t) {
            RtsForeman.LOG.warn("HoloInventory refresh for bound storages failed: " + t);
        }
    }

    /** Whether the bound entry has an observed stock snapshot, including a known-empty inventory. */
    public boolean hasStorageContentsEntry(Entry e) {
        if (e == null) return false;
        try {
            StationRegistryAccess access = (StationRegistryAccess) (Object) StationRegistry.get();
            Map<com.rtsforeman.legacy.world.BlockPos3, Map<com.rtsforeman.legacy.production.recipe.ItemKey, Integer>> contents =
                    access.rtsforeman$storageContents();
            com.rtsforeman.legacy.world.BlockPos3 pos = injected.get(e.key());
            if (pos == null) pos = new com.rtsforeman.legacy.world.BlockPos3(e.x, e.y, e.z);
            return contents != null && contents.containsKey(pos);
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ------------------------------------------------------------------ sync

    /**
     * Publish the live ledger entries into gtnhrts and remove everything else from gtnhrts' station
     * and storage-content registries. This makes the manual ledger the single source of truth even
     * though several gtnhrts code paths (hovering a chest, opening a container, refreshing synced
     * storages, ...) can add entries on their own.
     */
    public boolean sync(Minecraft mc, int dim, Map<String, Station> live) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return false;
        try {
            lastSyncAttemptAtMs = System.currentTimeMillis();
            EntityPlayerSP p = mc.thePlayer;
            com.rtsforeman.legacy.world.BlockPos3 feet = InputOverrideHandler.getPlayerFeet(p);
            if (feet == null) {
                feet = new com.rtsforeman.legacy.world.BlockPos3(
                        (int) Math.floor(p.posX), (int) Math.floor(p.posY), (int) Math.floor(p.posZ));
            }
            StationRegistryAccess access = (StationRegistryAccess) (Object) StationRegistry.get();
            Map<com.rtsforeman.legacy.world.BlockPos3, WorldStation> all = access.rtsforeman$allDiscoveredStations();
            Map<com.rtsforeman.legacy.world.BlockPos3, WorldStation> active = access.rtsforeman$activeStations();
            if (all == null || active == null) {
                lastSyncError = "gtnhrts station maps unavailable";
                return false;
            }
            boolean changed = false;

            // remove injections whose station no longer exists
            Iterator<Map.Entry<String, com.rtsforeman.legacy.world.BlockPos3>> injectIt = injected.entrySet().iterator();
            while (injectIt.hasNext()) {
                Map.Entry<String, com.rtsforeman.legacy.world.BlockPos3> en = injectIt.next();
                if (!live.containsKey(en.getKey())) {
                    forgetInRts(en.getValue());
                    changed = true;
                    injectIt.remove();
                }
            }

            Set<BlockPos3> allowedAll = new LinkedHashSet<>();
            Set<BlockPos3> allowedStorage = new LinkedHashSet<>();
            Set<BlockPos3> allowedActive = new LinkedHashSet<>();
            StorageAccessConfig storageAccess = StorageAccessConfig.get();
            Map<com.rtsforeman.legacy.world.BlockPos3, Map<com.rtsforeman.legacy.production.recipe.ItemKey, Integer>> storedContents = null;
            try {
                storedContents = access.rtsforeman$storageContents();
            } catch (Throwable ignored) {}
            for (Map.Entry<String, Station> en : live.entrySet()) {
                Station ws = en.getValue();
                if (ws == null || ws.pos == null) continue;
                WorldStation nativeWs = ws.nativeStation instanceof WorldStation ? (WorldStation) ws.nativeStation : null;
                if (nativeWs == null) continue; // P1a: inspect() always carries the native object
                final boolean isStorage = ws.type == StationType.STORAGE;
                com.rtsforeman.legacy.world.BlockPos3 gpos = nativePos(ws.pos);
                BlockPos3 partner = null;
                if (isStorage) {
                    allowedStorage.add(ws.pos);
                    try {
                        partner = DoubleChests.findPairedDoubleChestPos(mc.theWorld, ws.pos);
                    } catch (Throwable ignored) {}
                    if (partner != null) allowedStorage.add(partner);
                    // A hot-loaded session can still contain pre-fix placeholders. Drop their
                    // timestamps too, before publishing the station again below. Real empty
                    // chests and double-chest mirrors have a measured free-slot count.
                    var prior = storedContents == null ? null : storedContents.get(gpos);
                    if (prior != null && prior.isEmpty() && StationRegistry.get().getKnownFreeSlots(gpos) < 0) {
                        forgetInRts(gpos);
                        changed = true;
                    }
                } else if (storedContents != null && storedContents.containsKey(gpos)) {
                    // Same coordinate changed from a storage into a device: stale stock must go.
                    forgetInRts(gpos);
                    changed = true;
                }
                allowedAll.add(ws.pos);
                WorldStation prevAll = all.put(gpos, nativeWs);
                if (prevAll == null) changed = true;
                boolean permitted;
                try {
                    permitted = storageAccess.isPublicStationPermitted(nativeWs, feet);
                } catch (Throwable t) {
                    lastSyncError = "permission check failed: " + t;
                    permitted = false;
                }
                if (permitted) {
                    allowedActive.add(ws.pos);
                    WorldStation prevActive = active.put(gpos, nativeWs);
                    if (prevActive == null) changed = true;
                } else {
                    if (active.remove(gpos) != null) changed = true;
                }
                if (partner != null) {
                    WorldStation partnerStation = WorldStation.storage(nativePos(partner), ws.displayName);
                    allowedAll.add(partner);
                    all.put(nativePos(partner), partnerStation);
                    if (permitted) {
                        allowedActive.add(partner);
                        active.put(nativePos(partner), partnerStation);
                    } else {
                        active.remove(nativePos(partner));
                    }
                }
                injected.put(en.getKey(), gpos);
            }

            // Collect every coordinate gtnhrts currently knows about, including content-only entries
            // left behind by opening containers or by the nearby-synced-storage refresh.
            Set<com.rtsforeman.legacy.world.BlockPos3> present = new LinkedHashSet<>();
            present.addAll(all.keySet());
            present.addAll(active.keySet());
            try {
                if (storedContents != null) present.addAll(storedContents.keySet());
            } catch (Throwable ignored) {}
            for (com.rtsforeman.legacy.world.BlockPos3 pos : present) {
                if (pos != null && !allowedAll.contains(own(pos))) {
                    forgetInRts(pos);
                    changed = true;
                }
            }
            // Storage contents are only valid for currently live STORAGE entries (and the empty
            // mirror of a double chest's other half). Never keep stock for a bound device.
            if (storedContents != null) {
                for (com.rtsforeman.legacy.world.BlockPos3 pos : new ArrayList<>(storedContents.keySet())) {
                    if (!allowedStorage.contains(own(pos))) {
                        forgetInRts(pos);
                        changed = true;
                    }
                }
            }
            // Permission/whitelist changes are applied to active entries every reconciliation.
            for (com.rtsforeman.legacy.world.BlockPos3 pos : new ArrayList<>(active.keySet())) {
                if (!allowedActive.contains(own(pos))) {
                    active.remove(pos);
                    changed = true;
                }
            }
            if (changed) {
                access.rtsforeman$bumpStorageRevision();
                flushRtsStorageCache();
            }
            lastSyncError = "";
            lastSyncAtMs = System.currentTimeMillis();
            return true;
        } catch (Throwable t) {
            lastSyncError = String.valueOf(t);
            RtsForeman.LOG.warn("Could not inject stations into gtnhrts: " + t);
            return false;
        }
    }

    // ------------------------------------------------------------------ private gtnhrts helpers

    private void forgetInRts(com.rtsforeman.legacy.world.BlockPos3 pos) {
        if (pos == null) return;
        try {
            StationRegistryAccess access = (StationRegistryAccess) (Object) StationRegistry.get();
            access.rtsforeman$forgetRemovedStation(pos);
        } catch (Throwable t) {
            RtsForeman.LOG.warn("Could not remove station from gtnhrts: " + t);
        }
    }

    private void bumpInRts() {
        try {
            StationRegistryAccess access = (StationRegistryAccess) (Object) StationRegistry.get();
            access.rtsforeman$bumpStorageRevision();
        } catch (Throwable ignored) {}
    }

    private static void flushRtsStorageCache() {
        try {
            StationRegistry.get().flushStorageCacheIfNeeded(true);
        } catch (Throwable t) {
            RtsForeman.LOG.warn("Could not flush gtnhrts storage cache: " + t);
        }
    }
}
