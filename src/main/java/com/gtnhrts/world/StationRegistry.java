package com.gtnhrts.world;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import net.minecraft.block.Block;
import net.minecraft.block.BlockWorkbench;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Discovers and caches world machines, crafting stations, and storage chests around the player
 * in 100% pure client-side mode (no server-side mod or custom network channels required).
 *
 * <p>Storage contents are resolved with minimal/zero chest opening:
 * <ol>
 *   <li>Persistent per-world/per-server local client disk cache ({@link StorageCacheStore}) — loaded automatically on join</li>
 *   <li>Direct client-synced containers (Storage Drawers, JABBA Barrels, GT Quantum/Super Chests &amp; Tanks)</li>
 *   <li>Passive import of GTNH {@code HoloInventory} client snapshots &amp; manual container opens</li>
 *   <li>On-demand pure-client {@code ChestIndexAction} (AE2 Wireless Terminal in-place sync + GTNH {@code FindIt} targeted lookup)</li>
 * </ol>
 */
public final class StationRegistry {
    private static final StationRegistry INSTANCE = new StationRegistry();
    /** Virtual station coordinates for the player's carried linked AE2 Wireless Terminal (zero walk distance!). */
    public static final BlockPos3 AE2_WIRELESS_POS = WorldStation.AE2_WIRELESS_POS;

    private final Map<BlockPos3, WorldStation> stations = new LinkedHashMap<>();
    /** All discovered stations INCLUDING passive-line blacklisted ones (for UI toggle management only). */
    private final Map<BlockPos3, WorldStation> allDiscoveredStations = new LinkedHashMap<>();
    /** Known chest/storage contents keyed by storage BlockPos3. */
    private final Map<BlockPos3, Map<ItemKey, Integer>> storageContents = new LinkedHashMap<>();
    /** Exact free slot counts observed per storage container. */
    private final Map<BlockPos3, Integer> storageFreeSlots = new HashMap<>();
    /** Last local client timestamp (ms) when each storage container's contents were freshly observed. */
    private final Map<BlockPos3, Long> storageLastUpdatedMs = new HashMap<>();
    /** Bug #115: Storages (e.g. read-only Creative-Cell AE2 Terminals) that rejected every shift-deposit attempt. */
    private final java.util.Set<BlockPos3> readOnlyDepositStorages = new java.util.HashSet<>();
    private int lastDimension = Integer.MIN_VALUE;
    private String lastWorldKey = "";
    private boolean cacheDirty;
    private long lastCacheSaveMs;
    private GtMachineInspector.PowerBudget lastPowerBudget = GtMachineInspector.PowerBudget.empty();

    // Short-TTL (250ms) stock aggregation cache eliminating repeated O(36 + storages) rebuilds during UI rendering
    private static final long STOCK_CACHE_TTL_MS = 250L;
    private static final long CLIENT_SYNCED_REFRESH_TTL_MS = 500L;
    private int storageRevision = 0;
    private long lastClientSyncedRefreshMs = 0L;
    private Map<ItemKey, Integer> cachedAvailableStock;
    private Map<ItemKey, Integer> cachedAvailableStockReadOnly;
    private long cachedAvailableStockAtMs;
    private int cachedStockStorageRev = -1;
    private int cachedStockInvFingerprint = 0;
    private int cachedStockAccessRev = -1;
    private int cachedStockFeetCellX = Integer.MIN_VALUE;
    private int cachedStockFeetCellZ = Integer.MIN_VALUE;

    private void bumpStorageRevision() {
        storageRevision++;
        cachedAvailableStock = null;
        cachedAvailableStockReadOnly = null;
    }

    public GtMachineInspector.PowerBudget getLastPowerBudget() {
        return lastPowerBudget;
    }

    // Soft reflection caches for client-synced Storage Drawers & HoloInventory
    private static boolean clientCompatReflectInit;
    private static Class<?> iDrawerGroupClass;
    private static Method mGetDrawerCount;
    private static Method mGetDrawer;
    private static Method mIsDrawerEnabled;
    private static Method mGetStoredItemPrototype;
    private static Method mGetStoredItemCount;
    private static Map<?, ?> holoTileInventoryMap;
    private static Field fCoordDim;
    private static Field fCoordX;
    private static Field fCoordY;
    private static Field fCoordZ;
    private static Field fNamedDataData;

    private StationRegistry() {}

    public static StationRegistry get() {
        return INSTANCE;
    }

    public void clear() {
        stations.clear();
        allDiscoveredStations.clear();
        storageContents.clear();
        storageFreeSlots.clear();
        storageLastUpdatedMs.clear();
        readOnlyDepositStorages.clear();
        cacheDirty = false;
        bumpStorageRevision();
    }

    /** Clears ONLY cached storage contents (retaining discovered stations) and persists the empty cache if requested. */
    public void clearStorageCache(boolean deleteDiskFile) {
        storageContents.clear();
        storageFreeSlots.clear();
        storageLastUpdatedMs.clear();
        readOnlyDepositStorages.clear();
        cacheDirty = false;
        bumpStorageRevision();
        if (deleteDiskFile && lastWorldKey != null && !lastWorldKey.isEmpty() && lastDimension != Integer.MIN_VALUE) {
            java.io.File f = StorageCacheStore.cacheFile(lastWorldKey, lastDimension);
            if (f != null && f.isFile()) {
                f.delete();
            }
        }
    }

    /** Ensures the persistent per-world/per-server disk cache is loaded immediately on world join / dimension change. */
    public void ensureDiskCacheLoaded(Minecraft mc) {
        if (mc == null || mc.theWorld == null) return;
        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        String worldKey = StorageCacheStore.resolveCurrentWorldKey(mc);
        if (dim != lastDimension || !worldKey.equals(lastWorldKey)) {
            flushStorageCacheIfNeeded(true);
            clear();
            lastDimension = dim;
            lastWorldKey = worldKey;
            StorageCacheStore.load(worldKey, dim, storageContents, storageFreeSlots, storageLastUpdatedMs);
            PassiveBlacklistStore.get().ensureLoadedFor(worldKey, dim);
            StorageAccessConfig.get().ensureLoadedFor(worldKey, dim);
            com.gtnhrts.lines.ProductionLineStore.get().ensureLoadedFor(worldKey, dim);
            com.gtnhrts.crops.CropsFarmZoneStore.get().loadForWorld(worldKey, dim);
            BlockPos3 feet = currentPlayerFeet();
            // Register virtual station entries for cached positions so stock is immediately usable
            for (BlockPos3 cachedPos : new ArrayList<>(storageContents.keySet())) {
                if (WorldStation.isVirtualBackpackPos(cachedPos)) {
                    // Live carried/worn backpacks are refreshed directly from player slots below
                    continue;
                }
                if (AE2_WIRELESS_POS.equals(cachedPos)) {
                    if (mc.thePlayer != null && com.gtnhrts.compat.UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)) {
                        WorldStation ws = WorldStation.storage(AE2_WIRELESS_POS,
                                RtsI18n.zhEn("AE2 无线终端", "AE2 Wireless Terminal"));
                        allDiscoveredStations.putIfAbsent(AE2_WIRELESS_POS, ws);
                        if (StorageAccessConfig.get().isStorageReadable(AE2_WIRELESS_POS, feet)) {
                            stations.putIfAbsent(AE2_WIRELESS_POS, ws);
                        }
                    }
                } else {
                    WorldStation ws = WorldStation.storage(cachedPos, RtsI18n.tr("gtnhrts.station.storage", "Storage"));
                    allDiscoveredStations.putIfAbsent(cachedPos, ws);
                    if (StorageAccessConfig.get().isStorageReadable(cachedPos, feet)) {
                        stations.putIfAbsent(cachedPos, ws);
                    }
                }
            }
            if (mc.thePlayer != null) {
                refreshVirtualCarriedBackpacks(mc.thePlayer);
            }
            bumpStorageRevision();
        }
    }

    /** Flushes pending storage cache edits immediately when leaving a world or disconnecting from a server. */
    public void onWorldUnloadOrDisconnect() {
        flushStorageCacheIfNeeded(true);
        com.gtnhrts.lines.VirtualMachineShadowManager.get().clearAll();
        com.gtnhrts.crops.CropsFarmZoneStore.get().clearMemory();
        StorageAccessConfig.get().clearMemory();
        com.gtnhrts.execution.JobRecoveryManager.get().clearMemoryCache();
        bumpStorageRevision();
        lastDimension = Integer.MIN_VALUE;
        lastWorldKey = "";
    }

    private static BlockPos3 currentPlayerFeet() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.thePlayer != null) {
                return InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public int getCachedStorageCount() {
        return storageContents.size();
    }

    public boolean isStorageCacheOlderThan(BlockPos3 pos, long maxAgeMs) {
        if (pos == null) return true;
        Long ts = storageLastUpdatedMs.get(pos);
        return ts == null || (System.currentTimeMillis() - ts) >= maxAgeMs;
    }

    public String getCurrentWorldKey() {
        return lastWorldKey;
    }

    public int getCurrentDimension() {
        return lastDimension;
    }

    /** Returns all stations INCLUDING blacklisted passive-line machines so the UI can un-blacklist them. */
    public List<WorldStation> getAllDiscoveredSortedByDistance(BlockPos3 origin) {
        List<WorldStation> list = new ArrayList<>(allDiscoveredStations.values());
        list.sort(Comparator.comparingDouble(s -> effectiveStorageDistSq(s.pos, origin)));
        return list;
    }

    public int getServerScanRevision() {
        return 0;
    }

    public boolean hasCachedStorage(BlockPos3 pos) {
        return pos != null && storageContents.containsKey(pos);
    }

    public List<WorldStation> getUncachedStorageStations(BlockPos3 origin) {
        BlockPos3 feet = origin != null ? origin : currentPlayerFeet();
        List<WorldStation> out = new ArrayList<>();
        for (WorldStation s : allDiscoveredStations.values()) {
            if (s.type == StationType.STORAGE
                    && !storageContents.containsKey(s.pos)
                    && StorageAccessConfig.get().isStorageReadable(s.pos, feet)) {
                out.add(s);
            }
        }
        if (feet != null && out.size() > 1) {
            return com.gtnhrts.execution.actions.ChestIndexAction.Routing
                    .sortNearestNeighborStations(out, feet, null);
        }
        return out;
    }

    public List<WorldStation> getStations() {
        return collectEffectiveStations(currentPlayerFeet());
    }

    public List<WorldStation> getStationsSortedByDistance(BlockPos3 origin) {
        List<WorldStation> list = collectEffectiveStations(origin != null ? origin : currentPlayerFeet());
        list.sort(Comparator.comparingDouble(s -> effectiveStorageDistSq(s.pos, origin)));
        return list;
    }

    /**
     * Collects active non-storage stations PLUS all storage stations currently permitted by
     * {@link StorageAccessConfig} so runtime range/mode/whitelist/blacklist edits take effect immediately!
     */
    private List<WorldStation> collectEffectiveStations(BlockPos3 feet) {
        Map<BlockPos3, WorldStation> merged = new LinkedHashMap<>();
        for (Map.Entry<BlockPos3, WorldStation> e : stations.entrySet()) {
            WorldStation s = e.getValue();
            if (s == null) continue;
            if (s.type == StationType.STORAGE) {
                if (StorageAccessConfig.get().isStorageReadable(s.pos, feet)) {
                    merged.put(e.getKey(), s);
                }
            } else {
                merged.put(e.getKey(), s);
            }
        }
        for (Map.Entry<BlockPos3, WorldStation> e : allDiscoveredStations.entrySet()) {
            WorldStation s = e.getValue();
            if (s != null && s.type == StationType.STORAGE
                    && !merged.containsKey(e.getKey())
                    && StorageAccessConfig.get().isStorageReadable(s.pos, feet)) {
                merged.put(e.getKey(), s);
            }
        }
        return new ArrayList<>(merged.values());
    }

    public static double effectiveStorageDistSq(BlockPos3 pos, BlockPos3 origin) {
        return WorldStation.effectiveStorageDistSq(pos, origin);
    }

    public WorldStation getStationAt(BlockPos3 pos) {
        WorldStation ws = stations.get(pos);
        if (ws != null && ws.type == StationType.STORAGE
                && !StorageAccessConfig.get().isStorageReadable(pos, currentPlayerFeet())) {
            return null;
        }
        if (ws == null) {
            WorldStation disc = allDiscoveredStations.get(pos);
            if (disc != null && disc.type == StationType.STORAGE
                    && StorageAccessConfig.get().isStorageReadable(pos, currentPlayerFeet())) {
                return disc;
            }
        }
        return ws;
    }

    /** O(N) count of effective active stations matching {@code getStations().size()} with zero map/list copy. */
    public int getEffectiveStationCount() {
        BlockPos3 feet = currentPlayerFeet();
        StorageAccessConfig sac = StorageAccessConfig.get();
        int count = 0;
        for (WorldStation s : stations.values()) {
            if (s == null) continue;
            if (s.type == StationType.STORAGE) {
                if (sac.isStorageReadable(s.pos, feet)) {
                    count++;
                }
            } else {
                count++;
            }
        }
        for (Map.Entry<BlockPos3, WorldStation> e : allDiscoveredStations.entrySet()) {
            WorldStation s = e.getValue();
            if (s != null && s.type == StationType.STORAGE
                    && !stations.containsKey(e.getKey())
                    && sac.isStorageReadable(s.pos, feet)) {
                count++;
            }
        }
        return count;
    }

    /** O(N) count of readable cached storages matching {@code getStorageContentsSnapshot().size()} with zero deep copy. */
    public int getReadableStorageCount() {
        BlockPos3 feet = currentPlayerFeet();
        StorageAccessConfig sac = StorageAccessConfig.get();
        int count = 0;
        for (BlockPos3 pos : storageContents.keySet()) {
            if (sac.isStorageReadable(pos, feet)) {
                count++;
            }
        }
        return count;
    }

    public Map<BlockPos3, Map<ItemKey, Integer>> getStorageContentsSnapshot() {
        BlockPos3 feet = currentPlayerFeet();
        Map<BlockPos3, Map<ItemKey, Integer>> copy = new LinkedHashMap<>();
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : storageContents.entrySet()) {
            if (!StorageAccessConfig.get().isStorageReadable(e.getKey(), feet)) continue;
            copy.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
        }
        return copy;
    }

    /**
     * Scans loaded chunks around the player for machines, crafting tables, and storage containers.
     * Automatically requests zero-open server storage sync when supported, and imports any client-synced containers.
     */
    public int scanAroundPlayer() {
        Minecraft mc = Minecraft.getMinecraft();
        EntityPlayerSP player = mc.thePlayer;
        World world = mc.theWorld;
        if (player == null || world == null) return 0;

        int dim = world.provider != null ? world.provider.dimensionId : 0;
        String worldKey = StorageCacheStore.resolveCurrentWorldKey(mc);
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(player);
        int radius = RtsConfig.stationScanRadius;
        int radiusSq = radius * radius;
        StorageAccessConfig.get().ensureLoadedFor(worldKey, dim);
        int storageRadius = StorageAccessConfig.get().getStorageScanRadius();
        int scanRadius = Math.max(radius, storageRadius);
        int scanRadiusSq = scanRadius * scanRadius;
        int chunkRad = (scanRadius >> 4) + 1;
        int pcx = feet.x >> 4;
        int pcz = feet.z >> 4;

        if (dim != lastDimension || !worldKey.equals(lastWorldKey)) {
            flushStorageCacheIfNeeded(true);
            clear();
            lastDimension = dim;
            lastWorldKey = worldKey;
            StorageCacheStore.load(worldKey, dim, storageContents, storageFreeSlots, storageLastUpdatedMs);
            PassiveBlacklistStore.get().ensureLoadedFor(worldKey, dim);
            StorageAccessConfig.get().ensureLoadedFor(worldKey, dim);
        } else {
            // Bug #91: Preserve non-TileEntity stations (Crafting Table, Cauldron, Water Source) that sit
            // between the small block-scan radius (24) and stationScanRadius (96) by O(1) verifying their
            // world block instead of blindly deleting them whenever the player walks 25+ blocks away!
            List<WorldStation> preservedNonTe = new ArrayList<>();
            for (WorldStation existing : allDiscoveredStations.values()) {
                if (existing == null || WorldStation.isZeroWalkVirtualStorage(existing.pos)) continue;
                if (existing.type != StationType.CRAFTING_STATION
                        && existing.type != StationType.CAULDRON
                        && existing.type != StationType.WATER_SOURCE) {
                    continue;
                }
                BlockPos3 p = existing.pos;
                if (p.distSq(feet) <= radiusSq && world.getChunkProvider().chunkExists(p.x >> 4, p.z >> 4)) {
                    Block blk = world.getBlock(p.x, p.y, p.z);
                    boolean stillValid = (existing.type == StationType.CRAFTING_STATION
                            && (blk == Blocks.crafting_table || blk instanceof BlockWorkbench))
                            || (existing.type == StationType.CAULDRON && blk == Blocks.cauldron)
                            || (existing.type == StationType.WATER_SOURCE && isAccessibleWaterTankOrSource(world, blk, p.x, p.y, p.z, feet));
                    if (stillValid) {
                        preservedNonTe.add(existing);
                    }
                }
            }
            // Large-base / multiplayer server persistence (#76):
            // Only prune stations inside currently loaded chunks within scan radius, keeping distant remembered
            // stations across a 200+ block base intact until the player returns to that chunk!
            stations.keySet().removeIf(p -> !WorldStation.isZeroWalkVirtualStorage(p) && p.distSq(feet) <= scanRadiusSq
                    && world.getChunkProvider().chunkExists(p.x >> 4, p.z >> 4));
            allDiscoveredStations.keySet().removeIf(p -> !WorldStation.isZeroWalkVirtualStorage(p) && p.distSq(feet) <= scanRadiusSq
                    && world.getChunkProvider().chunkExists(p.x >> 4, p.z >> 4));
            PassiveBlacklistStore.get().ensureLoadedFor(worldKey, dim);
            StorageAccessConfig.get().ensureLoadedFor(worldKey, dim);
            for (WorldStation kept : preservedNonTe) {
                allDiscoveredStations.putIfAbsent(kept.pos, kept);
                if (!PassiveBlacklistStore.get().isBlacklisted(kept.pos)) {
                    stations.putIfAbsent(kept.pos, kept);
                }
            }
        }

        // Virtual AE2 Wireless Terminal station (distance 0, works anywhere on a multiplayer server!) (#75)
        if (com.gtnhrts.compat.UnifiedStorageBridge.hasLinkedWirelessTerminal(player)) {
            WorldStation wirelessSt = WorldStation.storage(AE2_WIRELESS_POS,
                    RtsI18n.zhEn("AE2 无线终端", "AE2 Wireless Terminal"));
            allDiscoveredStations.put(AE2_WIRELESS_POS, wirelessSt);
            if (StorageAccessConfig.get().isStorageReadable(AE2_WIRELESS_POS, feet)) {
                stations.put(AE2_WIRELESS_POS, wirelessSt);
            } else {
                stations.remove(AE2_WIRELESS_POS);
            }
        } else {
            stations.remove(AE2_WIRELESS_POS);
            allDiscoveredStations.remove(AE2_WIRELESS_POS);
            storageContents.remove(AE2_WIRELESS_POS);
        }

        // Virtual carried & worn backpacks (Adventure Backpack, Forestry, Golden Bag, TConstruct Knapsack, Eydamos, Ender Pouch, Shulker, etc.) (Bug #14)
        refreshVirtualCarriedBackpacks(player);

        // 1. Fast TileEntity scan across loaded chunks (GT machines/multiblocks/cleanrooms, Furnaces, TiC Crafting Stations, Chests)
        List<int[]> cleanroomBoxes = new ArrayList<>();
        for (int dx = -chunkRad; dx <= chunkRad; dx++) {
            for (int dz = -chunkRad; dz <= chunkRad; dz++) {
                int cx = pcx + dx;
                int cz = pcz + dz;
                if (!world.getChunkProvider().chunkExists(cx, cz)) continue;
                Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                if (chunk == null || !chunk.isChunkLoaded) continue;

                @SuppressWarnings("unchecked")
                Collection<TileEntity> tes = chunk.chunkTileEntityMap.values();
                for (TileEntity te : tes) {
                    if (te == null || te.isInvalid()) continue;
                    BlockPos3 pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
                    double dSq = pos.distSq(feet);
                    if (dSq > scanRadiusSq && !StorageAccessConfig.get().isInStorageWhitelist(pos)) continue;

                    if (dSq <= radiusSq) {
                        int[] crBox = GtMachineInspector.inspectCleanroomBounds(world, te, pos);
                        if (crBox != null) {
                            cleanroomBoxes.add(crBox);
                            continue;
                        }
                    }

                    WorldStation discovered = classifyTileEntity(world, te, pos);
                    if (discovered != null) {
                        if (discovered.type != StationType.STORAGE && dSq > radiusSq) {
                            continue;
                        }
                        if (discovered.type == StationType.RAILCRAFT_COKE_OVEN && containsTelemetryStation(discovered)) {
                            continue;
                        }
                        allDiscoveredStations.put(discovered.pos, discovered);
                        if (discovered.type == StationType.STORAGE) {
                            tryImportClientSyncedStorageTile(discovered.pos, te);
                            if (StorageAccessConfig.get().isStorageReadable(discovered.pos, feet)) {
                                stations.put(discovered.pos, discovered);
                            }
                        } else {
                            boolean lockedByLine = com.gtnhrts.lines.ProductionLineStore.get()
                                    .isStationBlockedFromPublicMachine(discovered);
                            if (PassiveBlacklistStore.get().isStationBlacklisted(discovered) || lockedByLine) {
                                continue;
                            }
                            stations.put(discovered.pos, discovered);
                        }
                    }
                }
            }
        }

        // Tag machines inside discovered Cleanroom bounding boxes
        if (!cleanroomBoxes.isEmpty()) {
            for (Map.Entry<BlockPos3, WorldStation> entry : new ArrayList<>(stations.entrySet())) {
                WorldStation st = entry.getValue();
                if ((st.type == StationType.GT_SINGLEBLOCK || st.type == StationType.GT_MULTIBLOCK) && !st.insideCleanroom) {
                    BlockPos3 p = st.pos;
                    for (int[] box : cleanroomBoxes) {
                        if (p.x >= box[0] && p.x <= box[3]
                                && p.y >= box[1] && p.y <= box[4]
                                && p.z >= box[2] && p.z <= box[5]) {
                            stations.put(entry.getKey(), st.withCleanroom(true));
                            break;
                        }
                    }
                }
            }
        }

        // Power & Steam budget guard: tag Steam machines whose continuous L/t demand exceeds installed boiler capacity
        // so ProductionPlanner never dispatches work to an underpowered machine that would starve & restart!
        lastPowerBudget = GtMachineInspector.inspectPowerBudget(world, feet, radius);
        for (Map.Entry<BlockPos3, WorldStation> entry : new ArrayList<>(stations.entrySet())) {
            WorldStation st = entry.getValue();
            if (st.type == StationType.GT_SINGLEBLOCK
                    && GtMachineInspector.isSteamMachineUnderpowered(st, lastPowerBudget)) {
                int reqLt = GtMachineInspector.estimateSteamDemandLt(st);
                GtnhRtsMod.LOG.warn("[PowerBudget] Marking {} @{} underpowered (needs {} L/t, installed boilers={} L/t) — skipping until more boilers are built",
                        st.displayName, st.pos, reqLt, lastPowerBudget.ratedSteamGenLt);
                stations.put(entry.getKey(), st.withExtraTag("gt:underpowered"));
            }
        }

        // 2. Block scan for non-TE Crafting Tables, Cauldrons & accessible Water sources/tanks
        int blockRadXZ = Math.min(radius, 40);
        int blockRadY = 10;
        int minY = Math.max(1, feet.y - blockRadY);
        int maxY = Math.min(254, feet.y + blockRadY);
        for (int x = feet.x - blockRadXZ; x <= feet.x + blockRadXZ; x++) {
            for (int z = feet.z - blockRadXZ; z <= feet.z + blockRadXZ; z++) {
                if ((x - feet.x) * (x - feet.x) + (z - feet.z) * (z - feet.z) > blockRadXZ * blockRadXZ) {
                    continue;
                }
                for (int y = minY; y <= maxY; y++) {
                    Block block = world.getBlock(x, y, z);
                    if (block == Blocks.crafting_table || block instanceof BlockWorkbench) {
                        BlockPos3 pos = new BlockPos3(x, y, z);
                        WorldStation craftSt = WorldStation.craftingStation(pos,
                                RtsI18n.tr("gtnhrts.station.crafting_table", "Crafting Table"));
                        allDiscoveredStations.putIfAbsent(pos, craftSt);
                        if (!PassiveBlacklistStore.get().isBlacklisted(pos)) {
                            stations.putIfAbsent(pos, craftSt);
                        }
                    } else if (block == Blocks.cauldron) {
                        BlockPos3 pos = new BlockPos3(x, y, z);
                        WorldStation cauldronSt = WorldStation.cauldron(pos);
                        allDiscoveredStations.putIfAbsent(pos, cauldronSt);
                        if (!PassiveBlacklistStore.get().isBlacklisted(pos)) {
                            stations.putIfAbsent(pos, cauldronSt);
                        }
                    } else if (isAccessibleWaterTankOrSource(world, block, x, y, z, feet)) {
                        BlockPos3 pos = new BlockPos3(x, y, z);
                        WorldStation ws = WorldStation.waterSource(pos);
                        allDiscoveredStations.putIfAbsent(pos, ws);
                        if (!PassiveBlacklistStore.get().isBlacklisted(pos)) {
                            stations.putIfAbsent(pos, ws);
                        }
                    }
                }
            }
        }

        // 3. Import any already-synced HoloInventory client snapshots (zero chest opening!)
        importHoloInventoryCache(dim);

        // 3b. Deduplicate wired AE2 terminals sharing the same ME network as AE2_WIRELESS_POS
        if (storageContents.containsKey(AE2_WIRELESS_POS)) {
            deduplicateWiredAe2TerminalsAgainstWireless(mc, storageContents.get(AE2_WIRELESS_POS), System.currentTimeMillis());
        }

        // 3c. Inject virtual stations for enabled BLACK_BOX and PASSIVE production lines
        for (WorldStation vLine : com.gtnhrts.lines.ProductionLineRecipeBridge.buildVirtualLineStations(
                com.gtnhrts.lines.ProductionLineStore.get().getAllLines())) {
            // Use a dedicated negative-Y virtual slot key if anchor collides with a physical block
            BlockPos3 vKey = vLine.pos;
            int salt = 0;
            while (stations.containsKey(vKey) && salt < 1000) {
                salt++;
                vKey = new BlockPos3(vLine.pos.x, -2000 - salt, vLine.pos.z);
            }
            stations.put(vKey, vLine);
        }

        // Prune stale storage cache entries ONLY inside currently loaded chunks whose blocks are confirmed gone
        // (keep chests merely outside current radius/whitelist/blacklist so toggling modes is instant!)
        storageContents.keySet().removeIf(p -> !WorldStation.isZeroWalkVirtualStorage(p)
                && p.distSq(feet) <= scanRadiusSq
                && world.getChunkProvider().chunkExists(p.x >> 4, p.z >> 4)
                && !allDiscoveredStations.containsKey(p));

        flushStorageCacheIfNeeded(false);
        bumpStorageRevision();
        return stations.size();
    }

    /**
     * Creates a client-thread time-sliced initial station scan task ({@code <=1.5ms/tick}) driven by
     * {@link com.gtnhrts.core.ClientWarmupManager}, avoiding frame hitches when discovering 200+ stations
     * right after joining a world. Once complete, triggers background Horn-SAT reachability warmup.
     */
    public com.gtnhrts.core.ClientWarmupManager.MainThreadSliceTask createIncrementalScanTask(final Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return null;
        }
        return new com.gtnhrts.core.ClientWarmupManager.MainThreadSliceTask() {
            private int stage = 0;
            private long startNanos;
            private int ticksSpent;
            private int dim;
            private String worldKey;
            private BlockPos3 feet;
            private int radius;
            private int radiusSq;
            private int scanRadiusSq;
            private int[] chunkCoords; // interleaved cx, cz
            private int chunkCursor;
            private int[] blockCols; // interleaved x, z
            private int colCursor;
            private int minY;
            private int maxY;
            private final List<int[]> cleanroomBoxes = new ArrayList<>();

            @Override
            public String name() {
                return "station_initial_scan";
            }

            @Override
            public boolean step(long deadlineNanos) {
                if (mc.thePlayer == null || mc.theWorld == null) {
                    return true;
                }
                World world = mc.theWorld;
                EntityPlayerSP player = mc.thePlayer;
                ticksSpent++;

                if (stage == 0) {
                    startNanos = System.nanoTime();
                    dim = world.provider != null ? world.provider.dimensionId : 0;
                    worldKey = StorageCacheStore.resolveCurrentWorldKey(mc);
                    feet = InputOverrideHandler.getPlayerFeet(player);
                    radius = RtsConfig.stationScanRadius;
                    radiusSq = radius * radius;
                    StorageAccessConfig.get().ensureLoadedFor(worldKey, dim);
                    int storageRadius = StorageAccessConfig.get().getStorageScanRadius();
                    int scanRadius = Math.max(radius, storageRadius);
                    scanRadiusSq = scanRadius * scanRadius;
                    int chunkRad = (scanRadius >> 4) + 1;
                    int pcx = feet.x >> 4;
                    int pcz = feet.z >> 4;

                    if (dim != lastDimension || !worldKey.equals(lastWorldKey)) {
                        flushStorageCacheIfNeeded(true);
                        clear();
                        lastDimension = dim;
                        lastWorldKey = worldKey;
                        StorageCacheStore.load(worldKey, dim, storageContents, storageFreeSlots, storageLastUpdatedMs);
                        PassiveBlacklistStore.get().ensureLoadedFor(worldKey, dim);
                        StorageAccessConfig.get().ensureLoadedFor(worldKey, dim);
                    } else {
                        List<WorldStation> preservedNonTe = new ArrayList<>();
                        for (WorldStation existing : allDiscoveredStations.values()) {
                            if (existing == null || WorldStation.isZeroWalkVirtualStorage(existing.pos)) continue;
                            if (existing.type != StationType.CRAFTING_STATION
                                    && existing.type != StationType.CAULDRON
                                    && existing.type != StationType.WATER_SOURCE) {
                                continue;
                            }
                            BlockPos3 p = existing.pos;
                            if (p.distSq(feet) <= radiusSq && world.getChunkProvider().chunkExists(p.x >> 4, p.z >> 4)) {
                                Block blk = world.getBlock(p.x, p.y, p.z);
                                boolean stillValid = (existing.type == StationType.CRAFTING_STATION
                                        && (blk == Blocks.crafting_table || blk instanceof BlockWorkbench))
                                        || (existing.type == StationType.CAULDRON && blk == Blocks.cauldron)
                                        || (existing.type == StationType.WATER_SOURCE && isAccessibleWaterTankOrSource(world, blk, p.x, p.y, p.z, feet));
                                if (stillValid) {
                                    preservedNonTe.add(existing);
                                }
                            }
                        }
                        stations.keySet().removeIf(p -> !WorldStation.isZeroWalkVirtualStorage(p) && p.distSq(feet) <= scanRadiusSq
                                && world.getChunkProvider().chunkExists(p.x >> 4, p.z >> 4));
                        allDiscoveredStations.keySet().removeIf(p -> !WorldStation.isZeroWalkVirtualStorage(p) && p.distSq(feet) <= scanRadiusSq
                                && world.getChunkProvider().chunkExists(p.x >> 4, p.z >> 4));
                        PassiveBlacklistStore.get().ensureLoadedFor(worldKey, dim);
                        StorageAccessConfig.get().ensureLoadedFor(worldKey, dim);
                        for (WorldStation kept : preservedNonTe) {
                            allDiscoveredStations.putIfAbsent(kept.pos, kept);
                            if (!PassiveBlacklistStore.get().isBlacklisted(kept.pos)) {
                                stations.putIfAbsent(kept.pos, kept);
                            }
                        }
                    }

                    if (com.gtnhrts.compat.UnifiedStorageBridge.hasLinkedWirelessTerminal(player)) {
                        WorldStation wirelessSt = WorldStation.storage(AE2_WIRELESS_POS,
                                RtsI18n.zhEn("AE2 无线终端", "AE2 Wireless Terminal"));
                        allDiscoveredStations.put(AE2_WIRELESS_POS, wirelessSt);
                        if (StorageAccessConfig.get().isStorageReadable(AE2_WIRELESS_POS, feet)) {
                            stations.put(AE2_WIRELESS_POS, wirelessSt);
                        } else {
                            stations.remove(AE2_WIRELESS_POS);
                        }
                    } else {
                        stations.remove(AE2_WIRELESS_POS);
                        allDiscoveredStations.remove(AE2_WIRELESS_POS);
                        storageContents.remove(AE2_WIRELESS_POS);
                    }
                    refreshVirtualCarriedBackpacks(player);

                    int side = chunkRad * 2 + 1;
                    chunkCoords = new int[side * side * 2];
                    int ci = 0;
                    for (int dx = -chunkRad; dx <= chunkRad; dx++) {
                        for (int dz = -chunkRad; dz <= chunkRad; dz++) {
                            chunkCoords[ci++] = pcx + dx;
                            chunkCoords[ci++] = pcz + dz;
                        }
                    }

                    int blockRadXZ = Math.min(radius, 40);
                    int blockRadY = 10;
                    minY = Math.max(1, feet.y - blockRadY);
                    maxY = Math.min(254, feet.y + blockRadY);
                    int maxCols = (blockRadXZ * 2 + 1) * (blockRadXZ * 2 + 1);
                    int[] tempCols = new int[maxCols * 2];
                    int colCount = 0;
                    int rXZSq = blockRadXZ * blockRadXZ;
                    for (int x = feet.x - blockRadXZ; x <= feet.x + blockRadXZ; x++) {
                        int ddx = x - feet.x;
                        int ddxSq = ddx * ddx;
                        for (int z = feet.z - blockRadXZ; z <= feet.z + blockRadXZ; z++) {
                            int ddz = z - feet.z;
                            if (ddxSq + ddz * ddz <= rXZSq) {
                                tempCols[colCount++] = x;
                                tempCols[colCount++] = z;
                            }
                        }
                    }
                    blockCols = java.util.Arrays.copyOf(tempCols, colCount);
                    stage = 1;
                    if (System.nanoTime() >= deadlineNanos) {
                        return false;
                    }
                }

                // Verify dimension didn't change mid-scan
                int curDim = world.provider != null ? world.provider.dimensionId : 0;
                if (curDim != dim) {
                    return true;
                }

                if (stage == 1) {
                    int processed = 0;
                    while (chunkCursor < chunkCoords.length) {
                        int cx = chunkCoords[chunkCursor++];
                        int cz = chunkCoords[chunkCursor++];
                        if (world.getChunkProvider().chunkExists(cx, cz)) {
                            Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                            if (chunk != null && chunk.isChunkLoaded && chunk.chunkTileEntityMap != null) {
                                @SuppressWarnings("unchecked")
                                Collection<TileEntity> tes = chunk.chunkTileEntityMap.values();
                                for (TileEntity te : tes) {
                                    if (te == null || te.isInvalid()) continue;
                                    BlockPos3 pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
                                    double dSq = pos.distSq(feet);
                                    if (dSq > scanRadiusSq && !StorageAccessConfig.get().isInStorageWhitelist(pos)) continue;

                                    if (dSq <= radiusSq) {
                                        int[] crBox = GtMachineInspector.inspectCleanroomBounds(world, te, pos);
                                        if (crBox != null) {
                                            cleanroomBoxes.add(crBox);
                                            continue;
                                        }
                                    }

                                    WorldStation discovered = classifyTileEntity(world, te, pos);
                                    if (discovered != null) {
                                        if (discovered.type != StationType.STORAGE && dSq > radiusSq) {
                                            continue;
                                        }
                                        if (discovered.type == StationType.RAILCRAFT_COKE_OVEN
                                                && containsTelemetryStation(discovered)) {
                                            continue;
                                        }
                                        allDiscoveredStations.put(discovered.pos, discovered);
                                        if (discovered.type == StationType.STORAGE) {
                                            tryImportClientSyncedStorageTile(discovered.pos, te);
                                            if (StorageAccessConfig.get().isStorageReadable(discovered.pos, feet)) {
                                                stations.put(discovered.pos, discovered);
                                            }
                                        } else {
                                            boolean lockedByLine = com.gtnhrts.lines.ProductionLineStore.get()
                                                    .isStationBlockedFromPublicMachine(discovered);
                                            if (PassiveBlacklistStore.get().isStationBlacklisted(discovered) || lockedByLine) {
                                                continue;
                                            }
                                            stations.put(discovered.pos, discovered);
                                        }
                                    }
                                }
                            }
                        }
                        processed++;
                        if (processed >= 2 && System.nanoTime() >= deadlineNanos) {
                            return false;
                        }
                    }
                    stage = 2;
                    if (System.nanoTime() >= deadlineNanos) {
                        return false;
                    }
                }

                if (stage == 2) {
                    int processed = 0;
                    while (colCursor < blockCols.length) {
                        int x = blockCols[colCursor++];
                        int z = blockCols[colCursor++];
                        for (int y = minY; y <= maxY; y++) {
                            Block block = world.getBlock(x, y, z);
                            if (block == Blocks.crafting_table || block instanceof BlockWorkbench) {
                                BlockPos3 pos = new BlockPos3(x, y, z);
                                WorldStation craftSt = WorldStation.craftingStation(pos,
                                        RtsI18n.tr("gtnhrts.station.crafting_table", "Crafting Table"));
                                allDiscoveredStations.putIfAbsent(pos, craftSt);
                                if (!PassiveBlacklistStore.get().isBlacklisted(pos)) {
                                    stations.putIfAbsent(pos, craftSt);
                                }
                            } else if (block == Blocks.cauldron) {
                                BlockPos3 pos = new BlockPos3(x, y, z);
                                WorldStation cauldronSt = WorldStation.cauldron(pos);
                                allDiscoveredStations.putIfAbsent(pos, cauldronSt);
                                if (!PassiveBlacklistStore.get().isBlacklisted(pos)) {
                                    stations.putIfAbsent(pos, cauldronSt);
                                }
                            } else if (isAccessibleWaterTankOrSource(world, block, x, y, z, feet)) {
                                BlockPos3 pos = new BlockPos3(x, y, z);
                                WorldStation ws = WorldStation.waterSource(pos);
                                allDiscoveredStations.putIfAbsent(pos, ws);
                                if (!PassiveBlacklistStore.get().isBlacklisted(pos)) {
                                    stations.putIfAbsent(pos, ws);
                                }
                            }
                        }
                        processed++;
                        if ((processed & 15) == 0 && System.nanoTime() >= deadlineNanos) {
                            return false;
                        }
                    }
                    stage = 3;
                    if (System.nanoTime() >= deadlineNanos) {
                        return false;
                    }
                }

                // Stage 3: Finalize cleanrooms, power budget, HoloInventory, virtual lines, and warm reachability async
                if (!cleanroomBoxes.isEmpty()) {
                    for (Map.Entry<BlockPos3, WorldStation> entry : new ArrayList<>(stations.entrySet())) {
                        WorldStation st = entry.getValue();
                        if ((st.type == StationType.GT_SINGLEBLOCK || st.type == StationType.GT_MULTIBLOCK) && !st.insideCleanroom) {
                            BlockPos3 p = st.pos;
                            for (int[] box : cleanroomBoxes) {
                                if (p.x >= box[0] && p.x <= box[3]
                                        && p.y >= box[1] && p.y <= box[4]
                                        && p.z >= box[2] && p.z <= box[5]) {
                                    stations.put(entry.getKey(), st.withCleanroom(true));
                                    break;
                                }
                            }
                        }
                    }
                }

                lastPowerBudget = GtMachineInspector.inspectPowerBudget(world, feet, radius);
                for (Map.Entry<BlockPos3, WorldStation> entry : new ArrayList<>(stations.entrySet())) {
                    WorldStation st = entry.getValue();
                    if (st.type == StationType.GT_SINGLEBLOCK
                            && GtMachineInspector.isSteamMachineUnderpowered(st, lastPowerBudget)) {
                        stations.put(entry.getKey(), st.withExtraTag("gt:underpowered"));
                    }
                }

                importHoloInventoryCache(dim);

                if (storageContents.containsKey(AE2_WIRELESS_POS)) {
                    deduplicateWiredAe2TerminalsAgainstWireless(mc, storageContents.get(AE2_WIRELESS_POS), System.currentTimeMillis());
                }

                for (WorldStation vLine : com.gtnhrts.lines.ProductionLineRecipeBridge.buildVirtualLineStations(
                        com.gtnhrts.lines.ProductionLineStore.get().getAllLines())) {
                    BlockPos3 vKey = vLine.pos;
                    int salt = 0;
                    while (stations.containsKey(vKey) && salt < 1000) {
                        salt++;
                        vKey = new BlockPos3(vLine.pos.x, -2000 - salt, vLine.pos.z);
                    }
                    stations.put(vKey, vLine);
                }

                storageContents.keySet().removeIf(p -> !AE2_WIRELESS_POS.equals(p)
                        && !com.gtnhrts.compat.BackpackStorageBridge.isVirtualBackpackPos(p)
                        && p.distSq(feet) <= scanRadiusSq
                        && world.getChunkProvider().chunkExists(p.x >> 4, p.z >> 4)
                        && !allDiscoveredStations.containsKey(p));

                flushStorageCacheIfNeeded(false);
                bumpStorageRevision();

                long elapsedMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
                com.gtnhrts.core.ClientWarmupManager.logPerf("station_initial_scan", elapsedMs,
                        "stations=" + stations.size() + " storages=" + storageContents.size() + " ticks=" + ticksSpent);

                // Kick off background Horn-SAT reachability pre-computation on immutable snapshots
                Map<ItemKey, Integer> stockSnap = collectAvailableStock(player);
                List<WorldStation> stationSnap = getStationsSortedByDistance(feet);
                if (!stockSnap.isEmpty()) {
                    com.gtnhrts.recipe.InGameRecipeSource.get().warmReachabilityAsync(stockSnap, stationSnap);
                }
                return true;
            }
        };
    }

    /**
     * Checks whether a world block's TileEntity is a cacheable storage container (even if {@link #scanAroundPlayer()}
     * has not yet run), registering it as a {@link StationType#STORAGE} station if absent.
     */
    public boolean ensureStorageRegisteredAt(World world, BlockPos3 pos) {
        if (world == null || pos == null) return false;
        if (PassiveBlacklistStore.get().isBlacklisted(pos)
                || com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)) return false;
        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        WorldStation existing = stations.get(pos);
        if (existing != null) {
            if (existing.type == StationType.STORAGE && te != null && !te.isInvalid()
                    && com.gtnhrts.compat.StorageDrawerBridge.isClientSyncedStorage(te)
                    && !com.gtnhrts.compat.UnifiedStorageBridge.isDrawerControllerOrSlave(te)) {
                Map<ItemKey, Integer> prev = storageContents.get(pos);
                tryImportClientSyncedStorageTile(pos, te);
                WorldStation updated = classifyTileEntity(world, te, pos);
                if (updated != null && updated.type == StationType.STORAGE) {
                    stations.put(pos, updated);
                    allDiscoveredStations.put(pos, updated);
                }
                Map<ItemKey, Integer> after = storageContents.get(pos);
                if (!java.util.Objects.equals(prev, after)) {
                    bumpStorageRevision();
                }
            }
            return existing.type == StationType.STORAGE;
        }
        if (te == null || te.isInvalid()) return false;
        WorldStation classified = classifyTileEntity(world, te, pos);
        if (classified != null && classified.type == StationType.STORAGE) {
            stations.put(pos, classified);
            allDiscoveredStations.put(pos, classified);
            if (com.gtnhrts.compat.StorageDrawerBridge.isClientSyncedStorage(te)
                    && !com.gtnhrts.compat.UnifiedStorageBridge.isDrawerControllerOrSlave(te)) {
                tryImportClientSyncedStorageTile(pos, te);
                WorldStation refreshed = classifyTileEntity(world, te, pos);
                if (refreshed != null && refreshed.type == StationType.STORAGE) {
                    stations.put(pos, refreshed);
                    allDiscoveredStations.put(pos, refreshed);
                }
            }
            bumpStorageRevision();
            return true;
        }
        return false;
    }

    public void flushStorageCacheIfNeeded(boolean force) {
        if (!cacheDirty || lastWorldKey == null || lastWorldKey.isEmpty() || lastDimension == Integer.MIN_VALUE) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && now - lastCacheSaveMs < 3000L) return;
        lastCacheSaveMs = now;
        cacheDirty = false;
        StorageCacheStore.save(lastWorldKey, lastDimension, storageContents, storageFreeSlots, storageLastUpdatedMs);
    }

    private WorldStation classifyTileEntity(World world, TileEntity te, BlockPos3 pos) {
        // 1. GregTech Super/Quantum Chests & Tanks (Item 3: high-capacity GT digital storage!)
        if (com.gtnhrts.compat.UnifiedStorageBridge.isGtDigitalChest(te)
                || com.gtnhrts.compat.UnifiedStorageBridge.isGtDigitalTank(te)) {
            return WorldStation.storage(pos, com.gtnhrts.compat.UnifiedStorageBridge.getGtDigitalStorageName(te));
        }

        // 1b. GregTech singleblock & multiblock machines
        WorldStation gt = GtMachineInspector.inspectTileEntity(world, te, pos);
        if (gt != null) {
            return gt;
        }

        // 2. Vanilla furnace
        if (te instanceof TileEntityFurnace) {
            return WorldStation.vanillaFurnace(pos);
        }

        // 3. Tinkers' Construct stations (Crafting Station, Stencil Table, Part Builder, Tool Forge, Tool Station)
        String clsName = te.getClass().getName();
        if (clsName.endsWith("CraftingStationLogic") || clsName.contains("CraftingStation")) {
            return WorldStation.tinkersCraftingStation(pos);
        }
        if (clsName.endsWith("StencilTableLogic")) {
            return WorldStation.ticStencilTable(pos);
        }
        if (clsName.endsWith("PartBuilderLogic")) {
            return WorldStation.ticPartBuilder(pos);
        }
        if (clsName.endsWith("ToolForgeLogic")) {
            return WorldStation.ticToolForge(pos);
        }
        if (clsName.endsWith("ToolStationLogic")) {
            return WorldStation.ticToolStation(pos);
        }
        if (clsName.endsWith("SmelteryLogic")) {
            if (com.gtnhrts.tinkers.TinkersRecipeBridge.isValidSmeltery(te)) {
                return WorldStation.ticSmeltery(pos);
            }
            return null;
        }
        if (clsName.endsWith("CastingTableLogic") || clsName.endsWith("CastingBasinLogic")) {
            BlockPos3 faucetPos = pos.up();
            TileEntity faucetTe = world.getTileEntity(faucetPos.x, faucetPos.y, faucetPos.z);
            if (faucetTe != null && faucetTe.getClass().getName().endsWith("FaucetLogic")) {
                BlockPos3 smelteryPos = findLinkedSmelteryForFaucet(world, faucetPos);
                if (smelteryPos != null) {
                    return clsName.endsWith("CastingTableLogic")
                            ? WorldStation.ticCastingTable(pos, smelteryPos, faucetPos)
                            : WorldStation.ticCastingBasin(pos, smelteryPos, faucetPos);
                }
            }
            return null;
        }

        // 3b. Fluid Trash Can (ExtraUtilities TileEntityTrashCanFluids) for safe byproduct cell recycling
        if (clsName.contains("TrashCanFluids")) {
            return WorldStation.fluidTrash(pos, RtsI18n.tr("gtnhrts.station.fluid_trash", "Fluid Trash Can"));
        }

        // 3c. Railcraft Coke Oven (3x3x3 multiblock; master sits at bottom-center underground, so pick exposed masterY+1 brick!)
        if (clsName.endsWith("TileCokeOven")) {
            return inspectRailcraftCokeOven(world, te, pos);
        }

        // 4. Storage Drawers (skip Controller/Slave to prevent double-counting individual drawers!)
        initClientCompatReflection();
        if (iDrawerGroupClass != null && iDrawerGroupClass.isInstance(te)) {
            if (com.gtnhrts.compat.UnifiedStorageBridge.isDrawerControllerOrSlave(te)) {
                return null;
            }
            String base = RtsI18n.tr("gtnhrts.station.storage_drawer", "Storage Drawer");
            String itemLbl = com.gtnhrts.compat.StorageDrawerBridge.getPrimaryItemDisplayName(te);
            return WorldStation.storage(pos, itemLbl.isEmpty() ? base : (base + " [" + itemLbl + "]"));
        }

        // 4b. JABBA Better Barrels
        if (com.gtnhrts.compat.UnifiedStorageBridge.isJabbaBarrel(te)) {
            com.gtnhrts.compat.UnifiedStorageBridge.StoredEntry se =
                    com.gtnhrts.compat.UnifiedStorageBridge.readJabbaBarrel(te);
            String base = RtsI18n.tr("gtnhrts.station.jabba_barrel", "JABBA Barrel");
            return WorldStation.storage(pos, se != null ? (base + " [" + se.template.getDisplayName() + "]") : base);
        }

        // 4c. Applied Energistics 2 (ME Terminal / Crafting Terminal / ME Chest)
        if (com.gtnhrts.compat.UnifiedStorageBridge.isAe2TerminalOrChest(te)) {
            return WorldStation.storage(pos, RtsI18n.tr("gtnhrts.station.ae2_terminal", "AE2 ME Storage"));
        }

        // 4d. Binnie Core Compartments (组合箱 / Copper / Bronze / Iron / Gold / Diamond Compartment, 200-400 tabbed slots)
        if (isBinnieCompartmentTile(te)) {
            return WorldStation.storage(pos, resolveBinnieCompartmentDisplayName(world, pos, te));
        }

        // 5. Generic storage chest/container (excluding machines & Framing Tables) + world-placed backpacks/strongboxes/shulkers (Bug #14)
        if (te instanceof IInventory) {
            if (clsName.contains("FramingTable")) {
                return null;
            }
            if (StorageTilePolicy.isGenericStorageClassName(clsName)) {
                String name = resolveStorageDisplayName(world, pos, (IInventory) te);
                return WorldStation.storage(pos, name);
            }
        }
        return null;
    }

    /**
     * Pure headless-testable storage TileEntity class-name policy.
     */
    public static final class StorageTilePolicy {
        private StorageTilePolicy() {}

        public static boolean isGenericStorageClassName(String clsName) {
            if (clsName == null || clsName.isEmpty() || clsName.contains("FramingTable")) return false;
            String lower = clsName.toLowerCase(java.util.Locale.ROOT);
            return lower.contains("chest") || lower.contains("barrel") || lower.contains("drawer")
                    || lower.contains("crate") || lower.contains("cabinet") || lower.contains("storage")
                    || lower.contains("backpack") || lower.contains("shulker") || lower.contains("strongbox")
                    || lower.contains("locker") || lower.contains("knapsack") || lower.contains("toolbox")
                    || lower.contains("compartment") || lower.contains("naturalist")
                    || lower.contains("apiarist") || lower.contains("arborist") || lower.contains("lepidopterist");
        }
    }

    private static boolean isBinnieCompartmentTile(TileEntity te) {
        if (te == null || !"binnie.core.machines.TileEntityMachine".equals(te.getClass().getName())) {
            return false;
        }
        try {
            Object machine = te.getClass().getMethod("getMachine").invoke(te);
            if (machine == null) return false;
            Object pkg = machine.getClass().getMethod("getPackage").invoke(machine);
            if (pkg == null) return false;
            String pkgCls = pkg.getClass().getName();
            if (pkgCls.startsWith("binnie.core.machines.storage.")) {
                return true;
            }
            Object uid = pkg.getClass().getMethod("getUID").invoke(pkg);
            return uid != null && String.valueOf(uid).toLowerCase(java.util.Locale.ROOT).contains("compartment");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String resolveBinnieCompartmentDisplayName(World world, BlockPos3 pos, TileEntity te) {
        try {
            Object machine = te.getClass().getMethod("getMachine").invoke(te);
            if (machine != null) {
                Object pkg = machine.getClass().getMethod("getPackage").invoke(machine);
                if (pkg != null) {
                    Object guiName = pkg.getClass().getMethod("getGuiDisplayName").invoke(pkg);
                    if (guiName instanceof String) {
                        String s = ((String) guiName).trim();
                        if (!s.isEmpty() && !looksLikeUnlocalizedKey(s)) {
                            return s;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return resolveStorageDisplayName(world, pos, te instanceof IInventory ? (IInventory) te : null);
    }

    /**
     * Pure headless-testable storage name utilities (zero Minecraft runtime dependencies).
     */
    public static final class NamePolicy {
        private NamePolicy() {}

        /**
         * Detects raw dot-separated unlocalized keys such as
         * {@code toolstation.patternholder}, {@code container.chest}, or {@code tile.chest.name}.
         */
        public static boolean looksLikeUnlocalizedKey(String name) {
            if (name == null) return false;
            String trimmed = name.trim();
            if (trimmed.isEmpty() || trimmed.indexOf(' ') >= 0) return false;
            int dot = trimmed.indexOf('.');
            return dot > 0 && dot < trimmed.length() - 1;
        }
    }

    public static boolean looksLikeUnlocalizedKey(String name) {
        return NamePolicy.looksLikeUnlocalizedKey(name);
    }

    private static String resolveStorageDisplayName(World world, BlockPos3 pos, IInventory inv) {
        String raw = inv != null ? inv.getInventoryName() : null;
        if (raw != null && !raw.trim().isEmpty()) {
            String trimmed = raw.trim();
            if (net.minecraft.util.StatCollector.canTranslate(trimmed)) {
                return net.minecraft.util.StatCollector.translateToLocal(trimmed);
            }
            if (!looksLikeUnlocalizedKey(trimmed)) {
                return trimmed;
            }
            String guiKey = "gui." + trimmed;
            if (net.minecraft.util.StatCollector.canTranslate(guiKey)) {
                return net.minecraft.util.StatCollector.translateToLocal(guiKey);
            }
            String invKey = "inventory." + trimmed;
            if (net.minecraft.util.StatCollector.canTranslate(invKey)) {
                return net.minecraft.util.StatCollector.translateToLocal(invKey);
            }
        }
        // Fallback to the actual world block's localized ItemStack display name (e.g. TConstruct Pattern Chest -> 模具箱)
        if (world != null && pos != null) {
            try {
                Block blk = world.getBlock(pos.x, pos.y, pos.z);
                if (blk != null && blk != Blocks.air) {
                    int meta = world.getBlockMetadata(pos.x, pos.y, pos.z);
                    net.minecraft.item.Item item = net.minecraft.item.Item.getItemFromBlock(blk);
                    if (item != null) {
                        String disp = new ItemStack(item, 1, meta).getDisplayName();
                        if (disp != null && !disp.trim().isEmpty() && !looksLikeUnlocalizedKey(disp)) {
                            return disp.trim();
                        }
                    }
                    String loc = blk.getLocalizedName();
                    if (loc != null && !loc.trim().isEmpty() && !looksLikeUnlocalizedKey(loc)) {
                        return loc.trim();
                    }
                }
            } catch (Throwable ignored) {}
        }
        return RtsI18n.tr("gtnhrts.station.storage", "Storage");
    }

    private static BlockPos3 findLinkedSmelteryForFaucet(World world, BlockPos3 faucetPos) {
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        BlockPos3 drainFallback = null;
        for (int[] d : dirs) {
            int dx = faucetPos.x + d[0];
            int dz = faucetPos.z + d[1];
            TileEntity nte = world.getTileEntity(dx, faucetPos.y, dz);
            if (nte == null) continue;
            String nCls = nte.getClass().getName();
            if (nCls.endsWith("SmelteryDrainLogic")) {
                BlockPos3 master = com.gtnhrts.tinkers.TinkersRecipeBridge.getDrainMasterPos(nte);
                if (master != null) {
                    TileEntity mte = world.getTileEntity(master.x, master.y, master.z);
                    if (com.gtnhrts.tinkers.TinkersRecipeBridge.isValidSmeltery(mte)) {
                        return master;
                    }
                }
                drainFallback = new BlockPos3(dx, faucetPos.y, dz);
            }
        }
        // Fallback if client-side SmelteryDrainLogic hasn't synced its master CoordTuple yet
        if (drainFallback != null) {
            BlockPos3 best = null;
            int bestDistSq = Integer.MAX_VALUE;
            for (int ox = -9; ox <= 9; ox++) {
                for (int oy = -4; oy <= 4; oy++) {
                    for (int oz = -9; oz <= 9; oz++) {
                        int tx = drainFallback.x + ox;
                        int ty = drainFallback.y + oy;
                        int tz = drainFallback.z + oz;
                        TileEntity cand = world.getTileEntity(tx, ty, tz);
                        if (com.gtnhrts.tinkers.TinkersRecipeBridge.isValidSmeltery(cand)) {
                            int dSq = ox * ox + oy * oy + oz * oz;
                            if (dSq < bestDistSq) {
                                bestDistSq = dSq;
                                best = new BlockPos3(tx, ty, tz);
                            }
                        }
                    }
                }
            }
            return best;
        }
        return null;
    }

    private boolean containsTelemetryStation(WorldStation candidate) {
        if (candidate == null) return false;
        BlockPos3 tel = candidate.getTelemetryPos();
        for (WorldStation existing : allDiscoveredStations.values()) {
            if (existing != null && existing.type == candidate.type && tel.equals(existing.getTelemetryPos())) {
                return true;
            }
        }
        return false;
    }

    private static WorldStation inspectRailcraftCokeOven(World world, TileEntity te, BlockPos3 pos) {
        try {
            Object valid = te.getClass().getMethod("isStructureValid").invoke(te);
            if (!(valid instanceof Boolean) || !((Boolean) valid)) {
                return null;
            }
            Object masterObj = te.getClass().getMethod("getMasterBlock").invoke(te);
            if (!(masterObj instanceof TileEntity)) {
                return null;
            }
            TileEntity master = (TileEntity) masterObj;
            BlockPos3 masterPos = new BlockPos3(master.xCoord, master.yCoord, master.zCoord);
            BlockPos3 bestInteract = null;
            int[][] sideDirs = {{0, -1}, {0, 1}, {1, 0}, {-1, 0}};
            int midY = masterPos.y + 1;
            for (int[] sd : sideDirs) {
                int bx = masterPos.x + sd[0];
                int bz = masterPos.z + sd[1];
                int ax = bx + sd[0];
                int az = bz + sd[1];
                Block outside = world.getBlock(ax, midY, az);
                if (outside == null || outside == Blocks.air || !outside.getMaterial().blocksMovement()) {
                    bestInteract = new BlockPos3(bx, midY, bz);
                    break;
                }
            }
            if (bestInteract == null) {
                bestInteract = (pos.y >= midY) ? pos : new BlockPos3(masterPos.x, masterPos.y + 2, masterPos.z);
            }
            return WorldStation.railcraftCokeOven(bestInteract, masterPos);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Pure headless-testable water collector / tank station eligibility policy.
     */
    public static final class WaterTankPolicy {
        public static final int MIN_TANK_DY = -8;
        public static final int MAX_TANK_DY = 12;

        private WaterTankPolicy() {}

        /**
         * Returns true for tank/collector blocks that fill a held bucket/clay-bucket/cell directly on right-click
         * without opening a blocking GUI:
         * <ul>
         *   <li>{@code Railcraft:machine.alpha} meta 14 (Railcraft Water Tank Siding / 集水器)</li>
         *   <li>{@code EnderIO:blockReservoir} (EnderIO Reservoir / 蓄水池)</li>
         *   <li>{@code cookingforblockheads:sink} (Sink / 水槽)</li>
         * </ul>
         */
        public static boolean isDirectBucketFillTankBlock(String registryId, int meta) {
            if (registryId == null || registryId.isEmpty()) return false;
            if ("Railcraft:machine.alpha".equals(registryId)) {
                return meta < 0 || meta == 14;
            }
            return "EnderIO:blockReservoir".equals(registryId)
                    || "cookingforblockheads:sink".equals(registryId);
        }

        public static boolean isWithinVerticalRange(int blockY, int playerFeetY) {
            int dy = blockY - playerFeetY;
            return dy >= MIN_TANK_DY && dy <= MAX_TANK_DY;
        }

        public static boolean requiresFormedFluidTankCheck(String registryId) {
            return "Railcraft:machine.alpha".equals(registryId)
                    || "EnderIO:blockReservoir".equals(registryId);
        }
    }

    private static boolean isAccessibleWaterTankOrSource(World world, Block block, int x, int y, int z, BlockPos3 feet) {
        if (block == null || block == Blocks.air) return false;
        if (block == Blocks.water && world.getBlockMetadata(x, y, z) == 0) {
            Block above = world.getBlock(x, y + 1, z);
            boolean topClear = above == null || above == Blocks.air
                    || (above != Blocks.water && above != Blocks.flowing_water && !above.getMaterial().blocksMovement());
            if (!(y >= feet.y - 4 && y <= feet.y + 2 && topClear)) {
                return false;
            }
            // Bug #7: Require at least 2 adjacent horizontal still water source blocks (2x2 or 1x3 infinite pool)
            // so scooping reusable buckets never drains a 1x1 finite puddle and breaks mid-job!
            int adjSources = 0;
            if (world.getBlock(x + 1, y, z) == Blocks.water && world.getBlockMetadata(x + 1, y, z) == 0) adjSources++;
            if (world.getBlock(x - 1, y, z) == Blocks.water && world.getBlockMetadata(x - 1, y, z) == 0) adjSources++;
            if (world.getBlock(x, y, z + 1) == Blocks.water && world.getBlockMetadata(x, y, z + 1) == 0) adjSources++;
            if (world.getBlock(x, y, z - 1) == Blocks.water && world.getBlockMetadata(x, y, z - 1) == 0) adjSources++;
            if (adjSources < 2) {
                return false;
            }
            // Require at least one dry standable shoreline tile within 2 blocks horizontally so deep lake centers
            // and sealed underground pockets are never selected ahead of reachable bank water!
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    for (int dy = 0; dy <= 2; dy++) {
                        if (InputOverrideHandler.isStandableTile(world, x + dx, y + dy, z + dz)) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }
        String reg = String.valueOf(cpw.mods.fml.common.registry.GameData.getBlockRegistry().getNameForObject(block));
        // Note: bartworks:BWHeatedWaterPumpBlock opens a GUI on right-click rather than filling held buckets
        int meta = world.getBlockMetadata(x, y, z);
        if (!WaterTankPolicy.isDirectBucketFillTankBlock(reg, meta)) return false;
        if (!WaterTankPolicy.isWithinVerticalRange(y, feet.y)) return false;
        boolean hasReachableStand = InputOverrideHandler.isPassableStandSpace(world, x + 1, y, z)
                || InputOverrideHandler.isPassableStandSpace(world, x - 1, y, z)
                || InputOverrideHandler.isPassableStandSpace(world, x, y, z + 1)
                || InputOverrideHandler.isPassableStandSpace(world, x, y, z - 1);
        if (!hasReachableStand) {
            // Support Railcraft 3x3x3 Water Tanks / EnderIO Reservoirs placed on plinths, walls, or elevated platforms
            for (int dx = -3; dx <= 3 && !hasReachableStand; dx++) {
                for (int dz = -3; dz <= 3 && !hasReachableStand; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    if (dx * dx + dz * dz > 13) continue;
                    for (int dy = -3; dy <= 2; dy++) {
                        if (InputOverrideHandler.isStandableTile(world, x + dx, y + dy, z + dz)) {
                            hasReachableStand = true;
                            break;
                        }
                    }
                }
            }
        }
        if (!hasReachableStand) return false;
        // Bug #52: Verify Railcraft Water Tank / EnderIO Reservoir multiblock is actually formed AND has >= 1000 mB water
        // before registering as WATER_SOURCE so partial or boiler-drained (0 mB) tanks don't shadow fast crafting recipes.
        if (WaterTankPolicy.requiresFormedFluidTankCheck(reg)) {
            TileEntity te = world.getTileEntity(x, y, z);
            if (!isFormedWaterTankWithFluid(world, te, 1000)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isFormedWaterTankWithFluid(World world, TileEntity te, int minMillibuckets) {
        if (te == null || te.isInvalid()) return false;
        try {
            // Railcraft TileMultiBlock.isStructureValid()
            java.lang.reflect.Method mValid = te.getClass().getMethod("isStructureValid");
            Object valid = mValid.invoke(te);
            if (valid instanceof Boolean && !((Boolean) valid)) {
                return false;
            }
        } catch (Throwable ignored) {}
        try {
            // EnderIO TileReservoir.isMultiblock()
            java.lang.reflect.Method mMb = te.getClass().getMethod("isMultiblock");
            Object formed = mMb.invoke(te);
            if (formed instanceof Boolean && !((Boolean) formed)) {
                return false;
            }
        } catch (Throwable ignored) {}
        if (te instanceof net.minecraftforge.fluids.IFluidHandler) {
            net.minecraftforge.fluids.IFluidHandler fh = (net.minecraftforge.fluids.IFluidHandler) te;
            // 1. Standard Forge IFluidHandler.getTankInfo (works on EnderIO TileReservoir & server-synced tanks)
            for (net.minecraftforge.common.util.ForgeDirection dir : new net.minecraftforge.common.util.ForgeDirection[]{
                    net.minecraftforge.common.util.ForgeDirection.NORTH,
                    net.minecraftforge.common.util.ForgeDirection.SOUTH,
                    net.minecraftforge.common.util.ForgeDirection.WEST,
                    net.minecraftforge.common.util.ForgeDirection.EAST,
                    net.minecraftforge.common.util.ForgeDirection.UNKNOWN
            }) {
                net.minecraftforge.fluids.FluidTankInfo[] infos = fh.getTankInfo(dir);
                if (infos == null) continue;
                for (net.minecraftforge.fluids.FluidTankInfo info : infos) {
                    if (info != null && info.fluid != null && info.fluid.getFluid() != null
                            && info.fluid.amount >= minMillibuckets) {
                        String fname = info.fluid.getFluid().getName();
                        if ("water".equalsIgnoreCase(fname)) {
                            return true;
                        }
                    }
                }
            }
            // 2. Railcraft client sync check: TankManager.readPacketData populates StandardTank.renderData
            //    (NOT FluidTank.fluid, which stays null on pure clients)!
            try {
                java.lang.reflect.Method mGetTank = te.getClass().getMethod("getTank");
                Object stdTank = mGetTank.invoke(te);
                if (stdTank != null) {
                    java.lang.reflect.Field fRender = stdTank.getClass().getField("renderData");
                    Object renderData = fRender.get(stdTank);
                    if (renderData != null) {
                        Object rFluid = renderData.getClass().getField("fluid").get(renderData);
                        int rAmount = renderData.getClass().getField("amount").getInt(renderData);
                        if (rFluid instanceof net.minecraftforge.fluids.Fluid && rAmount >= minMillibuckets) {
                            String fn = ((net.minecraftforge.fluids.Fluid) rFluid).getName();
                            if ("water".equalsIgnoreCase(fn)) {
                                return true;
                            }
                        }
                        // Newly-formed standalone TileTankWater passively generates water on server without
                        // calling sendUpdateToClient(); allow if formed & not hooked to an external fluid drain pipe!
                        if (rAmount == 0 && te.getClass().getName().endsWith("TileTankWater")
                                && !hasExternalFluidDrainNeighbor(world, te)) {
                            return true;
                        }
                    }
                }
            } catch (Throwable ignored) {}
            return false;
        }
        return true;
    }

    private static boolean hasExternalFluidDrainNeighbor(World world, TileEntity tankTile) {
        if (world == null || tankTile == null) return false;
        try {
            Object masterObj = tankTile.getClass().getMethod("getMasterBlock").invoke(tankTile);
            if (!(masterObj instanceof TileEntity)) return false;
            TileEntity m = (TileEntity) masterObj;
            // Railcraft 3x3x3 Water Tank master sits at bottom-center (mx, my, mz); check adjacent faces around the 3x3x3 box
            int mx = m.xCoord, my = m.yCoord, mz = m.zCoord;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    TileEntity below = world.getTileEntity(mx + dx, my - 1, mz + dz);
                    if (below instanceof net.minecraftforge.fluids.IFluidHandler
                            && below.getClass() != tankTile.getClass()) {
                        return true;
                    }
                }
            }
            for (int dy = 0; dy <= 1; dy++) {
                for (int i = -1; i <= 1; i++) {
                    TileEntity[] sides = {
                            world.getTileEntity(mx - 2, my + dy, mz + i),
                            world.getTileEntity(mx + 2, my + dy, mz + i),
                            world.getTileEntity(mx + i, my + dy, mz - 2),
                            world.getTileEntity(mx + i, my + dy, mz + 2)
                    };
                    for (TileEntity s : sides) {
                        if (s instanceof net.minecraftforge.fluids.IFluidHandler
                                && s.getClass() != tankTile.getClass()) {
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** Refreshes a single client-synced storage container (e.g. Storage Drawer after withdrawal). */
    public void refreshClientSyncedStorageAt(World world, BlockPos3 pos) {
        if (world == null || pos == null) return;
        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        if (te != null && !te.isInvalid()) {
            tryImportClientSyncedStorageTile(pos, te);
            WorldStation updated = classifyTileEntity(world, te, pos);
            if (updated != null && updated.type == StationType.STORAGE
                    && !PassiveBlacklistStore.get().isBlacklisted(pos)) {
                allDiscoveredStations.put(pos, updated);
                BlockPos3 feet = currentPlayerFeet();
                if (StorageAccessConfig.get().isStorageReadable(pos, feet)) {
                    stations.put(pos, updated);
                }
            }
            bumpStorageRevision();
        }
    }

    /**
     * Lightweight {@code chunkTileEntityMap} pass over loaded chunks around {@code origin} that discovers
     * newly placed client-synced storages (all Storage Drawers variants: {@code 1x1}, {@code 1x2}, {@code 2x2},
     * {@code 小型抽屉}, {@code 压缩抽屉}, custom/pack drawers, JABBA Barrels, GT Quantum/Super Chests &amp; Tanks)
     * and live-refreshes their exact stored item counts with zero GUI opens.
     */
    public boolean refreshNearbyClientSyncedStorages(World world, BlockPos3 origin) {
        if (world == null || world.getChunkProvider() == null) return false;
        BlockPos3 feet = origin != null ? origin : currentPlayerFeet();
        if (feet == null) return false;

        boolean changed = false;
        StorageAccessConfig sac = StorageAccessConfig.get();
        int storageRadius = Math.max(RtsConfig.stationScanRadius, sac.getStorageScanRadius());
        int scanRadiusSq = storageRadius * storageRadius;
        int chunkRad = (storageRadius >> 4) + 1;
        int pcx = feet.x >> 4;
        int pcz = feet.z >> 4;

        // Prune broken air blocks at previously cached non-virtual storage positions inside loaded chunks
        for (BlockPos3 cachedPos : new ArrayList<>(storageContents.keySet())) {
            if (cachedPos == null || WorldStation.isZeroWalkVirtualStorage(cachedPos)) continue;
            int cx = cachedPos.x >> 4;
            int cz = cachedPos.z >> 4;
            if (Math.abs(cx - pcx) > chunkRad || Math.abs(cz - pcz) > chunkRad) continue;
            if (!world.getChunkProvider().chunkExists(cx, cz)) continue;
            Chunk chk = world.getChunkFromChunkCoords(cx, cz);
            if (chk == null || !chk.isChunkLoaded) continue;
            if (world.isAirBlock(cachedPos.x, cachedPos.y, cachedPos.z)
                    && world.getTileEntity(cachedPos.x, cachedPos.y, cachedPos.z) == null) {
                storageContents.remove(cachedPos);
                storageFreeSlots.remove(cachedPos);
                storageLastUpdatedMs.remove(cachedPos);
                stations.remove(cachedPos);
                allDiscoveredStations.remove(cachedPos);
                cacheDirty = true;
                changed = true;
            }
        }

        for (int dx = -chunkRad; dx <= chunkRad; dx++) {
            for (int dz = -chunkRad; dz <= chunkRad; dz++) {
                int cx = pcx + dx;
                int cz = pcz + dz;
                if (!world.getChunkProvider().chunkExists(cx, cz)) continue;
                Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                if (chunk == null || !chunk.isChunkLoaded) continue;

                @SuppressWarnings("unchecked")
                Collection<TileEntity> tes = chunk.chunkTileEntityMap.values();
                for (TileEntity te : tes) {
                    if (te == null || te.isInvalid()) continue;
                    if (!com.gtnhrts.compat.StorageDrawerBridge.isClientSyncedStorage(te)) continue;
                    if (com.gtnhrts.compat.UnifiedStorageBridge.isDrawerControllerOrSlave(te)) continue;

                    BlockPos3 pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
                    if (PassiveBlacklistStore.get().isBlacklisted(pos)) continue;
                    double dSq = pos.distSq(feet);
                    if (dSq > scanRadiusSq && !sac.isInStorageWhitelist(pos)) continue;

                    Map<ItemKey, Integer> before = storageContents.get(pos);
                    tryImportClientSyncedStorageTile(pos, te);
                    Map<ItemKey, Integer> after = storageContents.get(pos);
                    if (!java.util.Objects.equals(before, after)) {
                        changed = true;
                    }

                    WorldStation ws = classifyTileEntity(world, te, pos);
                    if (ws != null && ws.type == StationType.STORAGE) {
                        WorldStation prevDiscovered = allDiscoveredStations.put(pos, ws);
                        if (prevDiscovered == null || !java.util.Objects.equals(prevDiscovered.displayName, ws.displayName)) {
                            changed = true;
                        }
                        if (sac.isStorageReadable(pos, feet)
                                && !com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)) {
                            WorldStation prevActive = stations.put(pos, ws);
                            if (prevActive == null || !java.util.Objects.equals(prevActive.displayName, ws.displayName)) {
                                changed = true;
                            }
                        }
                    }
                }
            }
        }
        if (changed) {
            bumpStorageRevision();
        }
        return changed;
    }

    /**
     * Reads containers whose client-side TileEntity already synchronizes items (e.g., Storage Drawers,
     * JABBA Barrels, synced chests) with zero GUI opening.
     */
    private void tryImportClientSyncedStorageTile(BlockPos3 pos, TileEntity te) {
        // 0. GT Super Chest / Quantum Chest & Super Tank / Quantum Tank
        if (com.gtnhrts.compat.UnifiedStorageBridge.isGtDigitalChest(te)) {
            List<com.gtnhrts.compat.UnifiedStorageBridge.StoredEntry> entries =
                    com.gtnhrts.compat.UnifiedStorageBridge.readGtDigitalChest(te);
            Map<ItemKey, Integer> counts = new HashMap<>();
            for (com.gtnhrts.compat.UnifiedStorageBridge.StoredEntry se : entries) {
                addStackAndContainedFluid(counts, se.template, se.count);
            }
            // Always reconcile any VirtualMachineShadow bound to this OUTPUT_PORT (even when opened manually by player!)
        com.gtnhrts.lines.VirtualMachineShadowManager.get().onRealOutputContainerObserved(pos, counts, null, 0);
        if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)) {
            return;
        }
        storageContents.put(pos, counts);
            storageFreeSlots.put(pos, counts.isEmpty() ? 1 : 0);
            storageLastUpdatedMs.put(pos, System.currentTimeMillis());
            cacheDirty = true;
            return;
        }
        if (com.gtnhrts.compat.UnifiedStorageBridge.isGtDigitalTank(te)) {
            net.minecraftforge.fluids.FluidStack fs = com.gtnhrts.compat.UnifiedStorageBridge.readGtDigitalTank(te);
            Map<ItemKey, Integer> counts = new HashMap<>();
            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                ItemKey fk = ItemKeyAdapter.fromFluid(fs);
                if (fk != null) counts.put(fk, Math.min(com.gtnhrts.compat.UnifiedStorageBridge.MAX_SAFE_READ_COUNT, fs.amount));
            }
            // Always reconcile any VirtualMachineShadow bound to this OUTPUT_PORT (even when opened manually by player!)
        com.gtnhrts.lines.VirtualMachineShadowManager.get().onRealOutputContainerObserved(pos, counts, null, 0);
        if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)) {
            return;
        }
        storageContents.put(pos, counts);
            storageFreeSlots.put(pos, 0);
            storageLastUpdatedMs.put(pos, System.currentTimeMillis());
            cacheDirty = true;
            return;
        }
        // 0b. JABBA Better Barrel full capacity read
        if (com.gtnhrts.compat.UnifiedStorageBridge.isJabbaBarrel(te)) {
            com.gtnhrts.compat.UnifiedStorageBridge.StoredEntry se =
                    com.gtnhrts.compat.UnifiedStorageBridge.readJabbaBarrel(te);
            Map<ItemKey, Integer> counts = new HashMap<>();
            if (se != null) {
                addStackAndContainedFluid(counts, se.template, se.count);
            }
            // Always reconcile any VirtualMachineShadow bound to this OUTPUT_PORT (even when opened manually by player!)
        com.gtnhrts.lines.VirtualMachineShadowManager.get().onRealOutputContainerObserved(pos, counts, null, 0);
        if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)) {
            return;
        }
        storageContents.put(pos, counts);
            storageFreeSlots.put(pos, se == null ? 1 : 0);
            storageLastUpdatedMs.put(pos, System.currentTimeMillis());
            cacheDirty = true;
            return;
        }

        initClientCompatReflection();
        if (iDrawerGroupClass != null && iDrawerGroupClass.isInstance(te)) {
            if (com.gtnhrts.compat.UnifiedStorageBridge.isDrawerControllerOrSlave(te)) {
                return;
            }
            try {
                int count = (Integer) mGetDrawerCount.invoke(te);
                if (count > 0) {
                    Map<ItemKey, Integer> counts = new HashMap<>();
                    int freeSlots = 0;
                    for (int i = 0; i < count; i++) {
                        if (mIsDrawerEnabled != null && !(Boolean) mIsDrawerEnabled.invoke(te, i)) continue;
                        Object drawer = mGetDrawer.invoke(te, i);
                        if (drawer == null) continue;
                        ItemStack proto = (ItemStack) mGetStoredItemPrototype.invoke(drawer);
                        int stored = com.gtnhrts.compat.StorageDrawerBridge.readSafeCount(drawer);
                        if (proto == null || proto.getItem() == null || stored <= 0) {
                            freeSlots++;
                        } else {
                            addStackAndContainedFluid(counts, proto, stored);
                        }
                    }
                    // Always reconcile any VirtualMachineShadow bound to this OUTPUT_PORT (even when opened manually by player!)
        com.gtnhrts.lines.VirtualMachineShadowManager.get().onRealOutputContainerObserved(pos, counts, null, 0);
        if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)) {
            return;
        }
        storageContents.put(pos, counts);
                    storageFreeSlots.put(pos, freeSlots);
                    storageLastUpdatedMs.put(pos, System.currentTimeMillis());
                    cacheDirty = true;
                    return;
                }
            } catch (Throwable ignored) {}
        }

        // If client IInventory already has synced non-null stacks (e.g., barrels/synced crates), import them
        if (te instanceof IInventory) {
            try {
                IInventory inv = (IInventory) te;
                int sz = inv.getSizeInventory();
                if (sz > 0 && sz <= 256) {
                    boolean anyNonNull = false;
                    for (int i = 0; i < sz; i++) {
                        ItemStack st = inv.getStackInSlot(i);
                        if (st != null && st.getItem() != null && st.stackSize > 0) {
                            anyNonNull = true;
                            break;
                        }
                    }
                    if (anyNonNull) {
                        Map<ItemKey, Integer> counts = new HashMap<>();
                        int freeSlots = 0;
                        for (int i = 0; i < sz; i++) {
                            ItemStack st = inv.getStackInSlot(i);
                            if (st == null || st.getItem() == null || st.stackSize <= 0) {
                                freeSlots++;
                            } else {
                                addStackAndContainedFluid(counts, st, st.stackSize);
                            }
                        }
                        // Always reconcile any VirtualMachineShadow bound to this OUTPUT_PORT (even when opened manually by player!)
        com.gtnhrts.lines.VirtualMachineShadowManager.get().onRealOutputContainerObserved(pos, counts, null, 0);
        if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)) {
            return;
        }
        storageContents.put(pos, counts);
                        storageFreeSlots.put(pos, freeSlots);
                        storageLastUpdatedMs.put(pos, System.currentTimeMillis());
                        cacheDirty = true;
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    /**
     * Pure headless-testable Double Chest canonicalization policy preventing HoloInventory from
     * double-counting 54-slot {@code InventoryLargeChest} snapshots across both adjacent halves.
     */
    public static final class DoubleChestPolicy {
        private DoubleChestPolicy() {}

        public static boolean isCanonicalHalf(BlockPos3 self, BlockPos3 pairedNeighbor) {
            if (self == null || pairedNeighbor == null) return true;
            if (self.x != pairedNeighbor.x) {
                return self.x < pairedNeighbor.x;
            }
            if (self.z != pairedNeighbor.z) {
                return self.z < pairedNeighbor.z;
            }
            return self.y <= pairedNeighbor.y;
        }
    }

    private static BlockPos3 findPairedDoubleChestPos(World world, BlockPos3 pos) {
        if (world == null || pos == null) return null;
        TileEntity selfTe = world.getTileEntity(pos.x, pos.y, pos.z);
        if (!(selfTe instanceof net.minecraft.tileentity.TileEntityChest)) return null;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] d : dirs) {
            BlockPos3 nb = new BlockPos3(pos.x + d[0], pos.y, pos.z + d[1]);
            TileEntity nbTe = world.getTileEntity(nb.x, nb.y, nb.z);
            if (nbTe != null && nbTe.getClass() == selfTe.getClass()) {
                return nb;
            }
        }
        return null;
    }

    /**
     * Passively imports chests already synced to the client by GTNH's HoloInventory mod (zero chest opening).
     */
    private void importHoloInventoryCache(int dim) {
        initClientCompatReflection();
        if (holoTileInventoryMap == null || fCoordX == null || fNamedDataData == null) return;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            World world = mc != null ? mc.theWorld : null;
            long nowMs = System.currentTimeMillis();
            for (Map.Entry<?, ?> entry : holoTileInventoryMap.entrySet()) {
                Object coord = entry.getKey();
                Object namedData = entry.getValue();
                if (coord == null || namedData == null) continue;
                if (fCoordDim != null && fCoordDim.getInt(coord) != dim) continue;
                BlockPos3 pos = new BlockPos3(fCoordX.getInt(coord), fCoordY.getInt(coord), fCoordZ.getInt(coord));
                WorldStation ws = stations.get(pos);
                if (ws == null || ws.type != StationType.STORAGE) continue;
                if (world != null) {
                    TileEntity liveTe = world.getTileEntity(pos.x, pos.y, pos.z);
                    // Never overwrite live client-synced drawers/barrels/digital-chests with HoloInventory's byte-packed snapshot!
                    if (com.gtnhrts.compat.StorageDrawerBridge.isClientSyncedStorage(liveTe)) {
                        continue;
                    }
                }
                Object rawData = fNamedDataData.get(namedData);
                if (!(rawData instanceof ItemStack[])) continue;
                ItemStack[] stacks = (ItemStack[]) rawData;
                Map<ItemKey, Integer> counts = new HashMap<>();
                int freeSlots = 0;
                for (ItemStack st : stacks) {
                    if (st == null || st.getItem() == null || st.stackSize <= 0) {
                        freeSlots++;
                    } else {
                        addStackAndContainedFluid(counts, st, st.stackSize);
                    }
                }
                com.gtnhrts.lines.VirtualMachineShadowManager.get().onRealOutputContainerObserved(pos, counts, null, 0);
                if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)) {
                    continue;
                }
                // Deduplicate 54-slot Vanilla/Modded Double Chests: HoloInventory sends all 54 slots under BOTH coordinates!
                BlockPos3 primaryPos = pos;
                BlockPos3 secondaryPos = null;
                if (stacks.length > 27 && world != null) {
                    BlockPos3 paired = findPairedDoubleChestPos(world, pos);
                    if (paired != null) {
                        WorldStation pairedWs = stations.get(paired);
                        if (pairedWs != null && pairedWs.type == StationType.STORAGE
                                && !PassiveBlacklistStore.get().isBlacklisted(paired)
                                && !com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicStorageFetch(paired)) {
                            if (DoubleChestPolicy.isCanonicalHalf(pos, paired)) {
                                primaryPos = pos;
                                secondaryPos = paired;
                            } else {
                                primaryPos = paired;
                                secondaryPos = pos;
                            }
                        }
                    }
                }
                storageContents.put(primaryPos, counts);
                storageFreeSlots.put(primaryPos, freeSlots);
                storageLastUpdatedMs.put(primaryPos, nowMs);
                if (secondaryPos != null) {
                    storageContents.put(secondaryPos, new LinkedHashMap<>());
                    storageFreeSlots.put(secondaryPos, freeSlots);
                    storageLastUpdatedMs.put(secondaryPos, nowMs);
                }
                cacheDirty = true;
            }
        } catch (Throwable ignored) {}
    }

    private static void initClientCompatReflection() {
        if (clientCompatReflectInit) return;
        clientCompatReflectInit = true;
        try {
            iDrawerGroupClass = Class.forName("com.jaquadro.minecraft.storagedrawers.api.storage.IDrawerGroup");
            Class<?> iDrawerClass = Class.forName("com.jaquadro.minecraft.storagedrawers.api.storage.IDrawer");
            mGetDrawerCount = iDrawerGroupClass.getMethod("getDrawerCount");
            mGetDrawer = iDrawerGroupClass.getMethod("getDrawer", int.class);
            try {
                mIsDrawerEnabled = iDrawerGroupClass.getMethod("isDrawerEnabled", int.class);
            } catch (NoSuchMethodException ignored) {}
            mGetStoredItemPrototype = iDrawerClass.getMethod("getStoredItemPrototype");
            mGetStoredItemCount = iDrawerClass.getMethod("getStoredItemCount");
        } catch (Throwable ignored) {
            iDrawerGroupClass = null;
        }
        try {
            Class<?> rendererCls = Class.forName("net.dries007.holoInventory.client.Renderer");
            Field fMap = rendererCls.getField("tileInventoryMap");
            Object mapObj = fMap.get(null);
            if (mapObj instanceof Map) {
                holoTileInventoryMap = (Map<?, ?>) mapObj;
                Class<?> coordCls = Class.forName("net.dries007.holoInventory.util.Coord");
                fCoordX = coordCls.getField("x");
                fCoordY = coordCls.getField("y");
                fCoordZ = coordCls.getField("z");
                try {
                    fCoordDim = coordCls.getField("dim");
                } catch (NoSuchFieldException ignored) {
                    fCoordDim = null;
                }
                Class<?> namedCls = Class.forName("net.dries007.holoInventory.util.NamedData");
                fNamedDataData = namedCls.getField("data");
            }
        } catch (Throwable ignored) {
            holoTileInventoryMap = null;
        }
    }

    /**
     * Records live contents of a storage container currently open on the client (including fluids inside cells!)
     * and persists them into the local client disk cache ({@link StorageCacheStore}).
     */
    public void recordOpenStorageContainer(BlockPos3 pos, Container container) {
        recordOpenStorageContainer(pos, container, false);
    }

    public void recordOpenStorageContainer(BlockPos3 pos, Container container, boolean allowEmptyAe2) {
        if (pos == null || container == null) return;
        if (PassiveBlacklistStore.get().isBlacklisted(pos)) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.theWorld != null) {
            ensureDiskCacheLoaded(mc);
        }
        // Pure-client AE2 ME Terminal / Wireless Terminal sync via live GuiMEMonitorable ItemRepo (#74c)
        if (com.gtnhrts.compat.UnifiedStorageBridge.isAe2MonitorableContainer(container)) {
            List<com.gtnhrts.compat.UnifiedStorageBridge.StoredEntry> aeEntries =
                    com.gtnhrts.compat.UnifiedStorageBridge.readOpenAe2GuiRepo(mc);
            if (!aeEntries.isEmpty() || allowEmptyAe2) {
                Map<ItemKey, Integer> counts = new LinkedHashMap<>();
                for (com.gtnhrts.compat.UnifiedStorageBridge.StoredEntry se : aeEntries) {
                    addStackAndContainedFluid(counts, se.template, se.count);
                }
                long nowMs = System.currentTimeMillis();
                // Pure-client AE2 same-network deduplication:
                // When the player carries a linked AE2 Wireless Terminal, keep AE2_WIRELESS_POS as the single
                // authoritative ME network stock entry and store an empty cached placeholder on same-network
                // wired terminals so ME items are NEVER double-counted into ghost fetches!
                boolean hasWireless = mc != null && mc.thePlayer != null
                        && com.gtnhrts.compat.UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer);
                if (AE2_WIRELESS_POS.equals(pos)) {
                    storageContents.put(AE2_WIRELESS_POS, counts);
                    storageFreeSlots.put(AE2_WIRELESS_POS, 9999);
                    storageLastUpdatedMs.put(AE2_WIRELESS_POS, nowMs);
                    WorldStation ws = WorldStation.storage(AE2_WIRELESS_POS,
                            RtsI18n.zhEn("AE2 无线终端", "AE2 Wireless Terminal"));
                    stations.putIfAbsent(AE2_WIRELESS_POS, ws);
                    allDiscoveredStations.putIfAbsent(AE2_WIRELESS_POS, ws);
                    deduplicateWiredAe2TerminalsAgainstWireless(mc, counts, nowMs);
                } else if (hasWireless && isSameAe2NetworkSnapshot(storageContents.get(AE2_WIRELESS_POS), counts)) {
                    // Same ME network as Wireless Terminal -> refresh Wireless Terminal and deduplicate this wired terminal
                    storageContents.put(AE2_WIRELESS_POS, counts);
                    storageFreeSlots.put(AE2_WIRELESS_POS, 9999);
                    storageLastUpdatedMs.put(AE2_WIRELESS_POS, nowMs);
                    storageContents.put(pos, new LinkedHashMap<>());
                    storageFreeSlots.put(pos, 0);
                    storageLastUpdatedMs.put(pos, nowMs);
                    WorldStation ws = WorldStation.storage(pos, RtsI18n.tr("gtnhrts.station.ae2_terminal", "AE2 ME Storage"));
                    stations.putIfAbsent(pos, ws);
                    allDiscoveredStations.putIfAbsent(pos, ws);
                } else {
                    // Always reconcile any VirtualMachineShadow bound to this OUTPUT_PORT (even when opened manually by player!)
        com.gtnhrts.lines.VirtualMachineShadowManager.get().onRealOutputContainerObserved(pos, counts, null, 0);
        if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)) {
            return;
        }
        storageContents.put(pos, counts);
                    storageFreeSlots.put(pos, 9999);
                    storageLastUpdatedMs.put(pos, nowMs);
                    WorldStation ws = WorldStation.storage(pos, RtsI18n.tr("gtnhrts.station.ae2_terminal", "AE2 ME Storage"));
                    stations.putIfAbsent(pos, ws);
                    allDiscoveredStations.putIfAbsent(pos, ws);
                }
                cacheDirty = true;
                bumpStorageRevision();
                flushStorageCacheIfNeeded(false);
            }
            // NEVER fall through to vanilla slot scan on an AE2 container (would overwrite ME stock with empty!)
            return;
        }
        // Never overwrite client-synced Storage Drawers / Barrels / GT Digital Chests with GUI container slots
        // (e.g. Shift+Right-Click ContainerDrawers has SlotUpgrade + S30 signed-byte truncated SlotStorage!)
        TileEntity liveStorageTe = (mc != null && mc.theWorld != null)
                ? mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) : null;
        if (com.gtnhrts.compat.StorageDrawerBridge.isClientSyncedStorage(liveStorageTe)
                || container.getClass().getName().startsWith("com.jaquadro.minecraft.storagedrawers.")) {
            if (liveStorageTe != null && !liveStorageTe.isInvalid()) {
                tryImportClientSyncedStorageTile(pos, liveStorageTe);
                bumpStorageRevision();
                flushStorageCacheIfNeeded(false);
            }
            return;
        }
        Map<ItemKey, Integer> counts = new LinkedHashMap<>();
        int freeSlots = 0;
        int totalStorageSlots = 0;
        for (Object obj : container.inventorySlots) {
            if (!(obj instanceof Slot)) continue;
            Slot slot = (Slot) obj;
            if (ContainerSlotAdapter.isPlayerInventorySlot(slot)) {
                continue;
            }
            totalStorageSlots++;
            ItemStack st = slot.getStack();
            if (st == null || st.stackSize <= 0) {
                freeSlots++;
            } else {
                addStackAndContainedFluid(counts, st, st.stackSize);
            }
        }
        // Always reconcile any VirtualMachineShadow bound to this OUTPUT_PORT (even when opened manually by player!)
        com.gtnhrts.lines.VirtualMachineShadowManager.get().onRealOutputContainerObserved(pos, counts, null, 0);
        if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)) {
            return;
        }
        storageContents.put(pos, counts);
        storageFreeSlots.put(pos, freeSlots);
        storageLastUpdatedMs.put(pos, System.currentTimeMillis());
        if (!stations.containsKey(pos)) {
            WorldStation ws = WorldStation.storage(pos, RtsI18n.tr("gtnhrts.station.storage", "Storage"));
            stations.put(pos, ws);
            allDiscoveredStations.putIfAbsent(pos, ws);
        }
        // Prevent Double Chest double-counting WITHOUT leaving the adjacent half "uncached" (which would force re-opening!):
        // store an empty map on the neighbor half so it contributes 0 duplicate items AND counts as already cached!
        if (totalStorageSlots > 27) {
            if (mc != null && mc.theWorld != null) {
                TileEntity selfTe = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
                if (selfTe instanceof net.minecraft.tileentity.TileEntityChest) {
                    int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                    for (int[] d : dirs) {
                        BlockPos3 nb = new BlockPos3(pos.x + d[0], pos.y, pos.z + d[1]);
                        TileEntity nbTe = mc.theWorld.getTileEntity(nb.x, nb.y, nb.z);
                        if (nbTe != null && nbTe.getClass() == selfTe.getClass()) {
                            storageContents.put(nb, new LinkedHashMap<>());
                            storageFreeSlots.put(nb, freeSlots);
                            storageLastUpdatedMs.put(nb, System.currentTimeMillis());
                        }
                    }
                }
            }
        }
        cacheDirty = true;
        bumpStorageRevision();
        flushStorageCacheIfNeeded(false);
    }

    /** Deduplicates cached wired AE2 terminals that mirror the player's Wireless Terminal ME network. */
    private void deduplicateWiredAe2TerminalsAgainstWireless(Minecraft mc, Map<ItemKey, Integer> wirelessCounts, long nowMs) {
        if (mc == null || mc.theWorld == null) return;
        for (Map.Entry<BlockPos3, WorldStation> e : new ArrayList<>(stations.entrySet())) {
            BlockPos3 p = e.getKey();
            if (p == null || AE2_WIRELESS_POS.equals(p)) continue;
            if (e.getValue() == null || e.getValue().type != StationType.STORAGE) continue;
            TileEntity te = mc.theWorld.getTileEntity(p.x, p.y, p.z);
            if (com.gtnhrts.compat.UnifiedStorageBridge.isAe2TerminalOrChest(te)) {
                Map<ItemKey, Integer> existing = storageContents.get(p);
                if (existing == null || existing.isEmpty() || isSameAe2NetworkSnapshot(wirelessCounts, existing)) {
                    storageContents.put(p, new LinkedHashMap<>());
                    storageFreeSlots.put(p, 0);
                    storageLastUpdatedMs.put(p, nowMs);
                }
            }
        }
    }

    /** Returns true when two ME snapshots share >= 50% of their item keys (same ME network in pure-client mode). */
    public static boolean isSameAe2NetworkSnapshot(Map<ItemKey, Integer> a, Map<ItemKey, Integer> b) {
        if (a == null || a.isEmpty() || b == null || b.isEmpty()) return true;
        Map<ItemKey, Integer> smaller = a.size() <= b.size() ? a : b;
        Map<ItemKey, Integer> larger = a.size() <= b.size() ? b : a;
        int checked = 0;
        int matched = 0;
        for (ItemKey k : smaller.keySet()) {
            checked++;
            if (larger.containsKey(k)) matched++;
            if (checked >= 64) break;
        }
        return checked > 0 && (matched * 2 >= checked);
    }

    /** Bug #115: Marks a storage (e.g. read-only Creative-Cell AE2 Terminal) as refusing deposits until reset. */
    public void markStorageReadOnlyForDeposit(BlockPos3 pos) {
        if (pos != null) {
            readOnlyDepositStorages.add(pos);
        }
    }

    /** Returns exact empty slot count observed last time this chest was scanned/opened, or -1 if unknown. */
    public int getKnownFreeSlots(BlockPos3 pos) {
        if (pos != null && readOnlyDepositStorages.contains(pos)) return 0;
        Integer v = storageFreeSlots.get(pos);
        return v != null ? v : -1;
    }

    /**
     * Zero-clone read-only view of player main inventory + all readable cached storage chests (250ms TTL + fingerprint).
     * Ideal for UI/HUD stock queries that never mutate the returned map.
     */
    public Map<ItemKey, Integer> getAvailableStockReadOnly(InventoryPlayer inv, World world) {
        EntityPlayerSP player = (inv != null && inv.player instanceof EntityPlayerSP) ? (EntityPlayerSP) inv.player : null;
        if (player == null) {
            try {
                Minecraft mc = Minecraft.getMinecraft();
                if (mc != null && mc.thePlayer != null && (inv == null || mc.thePlayer.inventory == inv)) {
                    player = mc.thePlayer;
                }
            } catch (Throwable ignored) {}
        }
        ensureAvailableStockCached(player, inv, world);
        return cachedAvailableStockReadOnly != null ? cachedAvailableStockReadOnly : Collections.<ItemKey, Integer>emptyMap();
    }

    public Map<ItemKey, Integer> getAvailableStockReadOnly(EntityPlayerSP player) {
        return getAvailableStockReadOnly(
                player != null ? player.inventory : null,
                player != null ? player.worldObj : null);
    }

    /**
     * Aggregates player main inventory + all cached storage chests into one available stock map (items + fluids in cells).
     * Uses a short-TTL (250ms) + inventory-fingerprint + {@link StorageAccessConfig#getRevision()} cache so repeated
     * queries avoid re-scanning 36 player slots, formatting status strings, or iterating hundreds of containers.
     */
    public Map<ItemKey, Integer> collectAvailableStock(EntityPlayerSP player) {
        ensureAvailableStockCached(
                player,
                player != null ? player.inventory : null,
                player != null ? player.worldObj : null);
        return cachedAvailableStock != null ? new LinkedHashMap<>(cachedAvailableStock) : new LinkedHashMap<ItemKey, Integer>();
    }

    private void ensureAvailableStockCached(EntityPlayerSP player, InventoryPlayer inv, World world) {
        BlockPos3 feet = player != null ? InputOverrideHandler.getPlayerFeet(player) : currentPlayerFeet();
        long now = System.currentTimeMillis();
        int invFp = computeInventoryFingerprint(inv);
        int accessRev = StorageAccessConfig.get().getRevision();
        int cellX = feet != null ? (feet.x >> 2) : 0;
        int cellZ = feet != null ? (feet.z >> 2) : 0;

        World effWorld = world != null ? world : (player != null ? player.worldObj : null);
        if (effWorld != null && (now - lastClientSyncedRefreshMs) >= CLIENT_SYNCED_REFRESH_TTL_MS) {
            lastClientSyncedRefreshMs = now;
            refreshNearbyClientSyncedStorages(effWorld, feet);
        }

        if (cachedAvailableStock != null
                && (now - cachedAvailableStockAtMs) < STOCK_CACHE_TTL_MS
                && cachedStockStorageRev == storageRevision
                && cachedStockInvFingerprint == invFp
                && cachedStockAccessRev == accessRev
                && cachedStockFeetCellX == cellX
                && cachedStockFeetCellZ == cellZ) {
            return;
        }

        // Refresh live client-readable carried/worn backpack contents so stock counts are always current (Bug #14)
        if (player != null) {
            refreshVirtualCarriedBackpacks(player);
        }
        Map<ItemKey, Integer> total = new LinkedHashMap<>();
        if (inv != null && inv.mainInventory != null) {
            for (int i = 0; i < inv.mainInventory.length; i++) {
                ItemStack st = inv.mainInventory[i];
                if (st != null && st.stackSize > 0) {
                    addStackAndContainedFluid(total, st, st.stackSize);
                }
            }
        }
        StorageAccessConfig sac = StorageAccessConfig.get();
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> storageEntry : storageContents.entrySet()) {
            if (!sac.isStorageReadable(storageEntry.getKey(), feet)) continue;
            for (Map.Entry<ItemKey, Integer> e : storageEntry.getValue().entrySet()) {
                total.merge(e.getKey(), e.getValue(), (a, b) -> (int) Math.min(1_000_000_000L, (long) a + b));
            }
        }
        // Include live client-synced molten fluids inside discovered Tinkers' Construct Smelteries
        if (effWorld != null && com.gtnhrts.tinkers.TinkersRecipeBridge.isSmelteryAvailable()) {
            for (WorldStation st : stations.values()) {
                if (st.type != StationType.TIC_SMELTERY) continue;
                TileEntity te = effWorld.getTileEntity(st.pos.x, st.pos.y, st.pos.z);
                for (net.minecraftforge.fluids.FluidStack fs : com.gtnhrts.tinkers.TinkersRecipeBridge.getSmelteryFluids(te)) {
                    if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                        ItemKey fk = ItemKeyAdapter.fromSmelteryFluid(fs);
                        if (fk != null) {
                            total.merge(fk, fs.amount, (a, b) -> (int) Math.min(1_000_000_000L, (long) a + b));
                        }
                    }
                }
            }
        }

        cachedAvailableStock = total;
        cachedAvailableStockReadOnly = Collections.unmodifiableMap(total);
        cachedAvailableStockAtMs = now;
        cachedStockStorageRev = storageRevision;
        cachedStockInvFingerprint = invFp;
        cachedStockAccessRev = accessRev;
        cachedStockFeetCellX = cellX;
        cachedStockFeetCellZ = cellZ;
    }

    private static int computeInventoryFingerprint(InventoryPlayer inventory) {
        if (inventory == null || inventory.mainInventory == null) {
            return 0;
        }
        int h = 1;
        ItemStack[] inv = inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            ItemStack st = inv[i];
            if (st == null || st.getItem() == null || st.stackSize <= 0) {
                h = 31 * h;
            } else {
                int itemHash = System.identityHashCode(st.getItem());
                int tagHash = st.hasTagCompound() ? st.getTagCompound().hashCode() : 0;
                h = 31 * h + (itemHash ^ (st.getItemDamage() * 17) ^ (st.stackSize * 131) ^ tagHash);
            }
        }
        return h;
    }

    /** Scans and updates virtual stations & live NBT contents for all backpacks carried or worn by {@code player} (Bug #14). */
    public synchronized void refreshVirtualCarriedBackpacks(EntityPlayerSP player) {
        if (player == null) return;
        java.util.Set<BlockPos3> activeVirtual = new java.util.HashSet<>();
        java.util.List<com.gtnhrts.compat.BackpackStorageBridge.CarriedBackpack> bags =
                com.gtnhrts.compat.BackpackStorageBridge.scanPlayerBackpacks(player);
        long nowMs = System.currentTimeMillis();
        for (com.gtnhrts.compat.BackpackStorageBridge.CarriedBackpack bag : bags) {
            activeVirtual.add(bag.virtualPos);
            WorldStation st = WorldStation.storage(bag.virtualPos, bag.displayName);
            allDiscoveredStations.put(bag.virtualPos, st);
            stations.put(bag.virtualPos, st);
            if (bag.clientNbtReadable && bag.liveContents != null) {
                storageContents.put(bag.virtualPos, new LinkedHashMap<>(bag.liveContents));
                storageLastUpdatedMs.put(bag.virtualPos, nowMs);
                storageRevision++;
            }
        }
        // Remove stale virtual backpack slots that were moved/dropped
        java.util.Iterator<BlockPos3> it = stations.keySet().iterator();
        while (it.hasNext()) {
            BlockPos3 p = it.next();
            if (com.gtnhrts.compat.BackpackStorageBridge.isVirtualBackpackPos(p) && !activeVirtual.contains(p)) {
                it.remove();
                allDiscoveredStations.remove(p);
                storageContents.remove(p);
                storageLastUpdatedMs.remove(p);
            }
        }
    }

    public Map<ItemKey, Integer> collectPlayerInventoryStock(EntityPlayerSP player) {
        Map<ItemKey, Integer> inv = new LinkedHashMap<>();
        if (player == null) return inv;
        for (int i = 0; i < player.inventory.mainInventory.length; i++) {
            ItemStack st = player.inventory.mainInventory[i];
            if (st != null && st.stackSize > 0) {
                addStackAndContainedFluid(inv, st, st.stackSize);
            }
        }
        return inv;
    }

    private static void addStackAndContainedFluid(Map<ItemKey, Integer> counts, ItemStack stack, int totalCount) {
        if (stack == null || totalCount <= 0) return;
        // Bug #10: Never count broken or near-breaking tools as usable stock so ProductionPlanner and
        // StorageFetchAction automatically fetch a spare or craft a brand-new replacement tool!
        if (com.gtnhrts.baritone.world.ToolSet1710.isBrokenOrNearBreaking(stack)) {
            return;
        }
        ItemKey key = ItemKeyAdapter.fromStack(stack);
        if (key != null) {
            counts.merge(key, totalCount, (a, b) -> (int) Math.min(1_000_000_000L, (long) a + b));
        }
        net.minecraftforge.fluids.FluidStack contained = ItemKeyAdapter.getContainedFluid(stack);
        if (contained != null && contained.getFluid() != null && contained.amount > 0) {
            ItemKey fluidKey = ItemKeyAdapter.fromFluid(contained);
            if (fluidKey != null) {
                int flAmt = (int) Math.min(1_000_000_000L, (long) contained.amount * (long) totalCount);
                counts.merge(fluidKey, flAmt, (a, b) -> (int) Math.min(1_000_000_000L, (long) a + b));
            }
        }
    }

    /**
     * Pure-Java headless-safe storage container selector (zero Minecraft dependencies).
     * Strictly honors player live coordinates (never skipping a near chest to run across the base),
     * treats carried AE2 Wireless Terminal AND carried/worn Backpacks ({@code y = -1100}) as 0-walk Tier 0,
     * breaks local-rack ties ({@value #LOCAL_CLUSTER_TOLERANCE} blocks) by multi-item batching, and widens
     * up to {@value #MULTI_MANDATORY_CLUSTER_TOLERANCE} blocks when a nearby chest satisfies strictly more
     * mandatory items so 1 container open beats 2 container opens!
     */
    public static final class StorageSelector {
        public static final double LOCAL_CLUSTER_TOLERANCE = 3.0D;
        public static final double MULTI_MANDATORY_CLUSTER_TOLERANCE = 8.0D;

        public static final class FetchCandidate {
            public final BlockPos3 pos;
            public final int mandatoryMatches;
            public final int upcomingMatches;
            public final boolean satisfiesFullCount;
            public final int availableQty;

            public FetchCandidate(BlockPos3 pos, int mandatoryMatches, int upcomingMatches,
                                  boolean satisfiesFullCount, int availableQty) {
                this.pos = pos;
                this.mandatoryMatches = mandatoryMatches;
                this.upcomingMatches = upcomingMatches;
                this.satisfiesFullCount = satisfiesFullCount;
                this.availableQty = availableQty;
            }
        }

        public static final class DepositCandidate {
            public final BlockPos3 pos;
            public final int freeSlots;

            public DepositCandidate(BlockPos3 pos, int freeSlots) {
                this.pos = pos;
                this.freeSlots = freeSlots;
            }
        }

        private StorageSelector() {}

        public static BlockPos3 selectBestFetch(List<FetchCandidate> candidates, BlockPos3 playerFeet) {
            if (candidates == null || candidates.isEmpty()) return null;

            // Tier 0: Zero-walk carried virtual storages (AE2 Wireless Terminal + carried/worn Backpacks at y=-1100)
            FetchCandidate bestZeroWalk = null;
            for (FetchCandidate c : candidates) {
                if (c == null || c.pos == null || !WorldStation.isZeroWalkVirtualStorage(c.pos)) continue;
                if (bestZeroWalk == null) {
                    bestZeroWalk = c;
                    continue;
                }
                boolean cIsAe2 = WorldStation.AE2_WIRELESS_POS.equals(c.pos);
                boolean bestIsAe2 = WorldStation.AE2_WIRELESS_POS.equals(bestZeroWalk.pos);
                boolean better = (c.mandatoryMatches > bestZeroWalk.mandatoryMatches)
                        || (c.mandatoryMatches == bestZeroWalk.mandatoryMatches
                                && c.satisfiesFullCount && !bestZeroWalk.satisfiesFullCount)
                        || (c.mandatoryMatches == bestZeroWalk.mandatoryMatches
                                && c.satisfiesFullCount == bestZeroWalk.satisfiesFullCount
                                && c.upcomingMatches > bestZeroWalk.upcomingMatches)
                        || (c.mandatoryMatches == bestZeroWalk.mandatoryMatches
                                && c.satisfiesFullCount == bestZeroWalk.satisfiesFullCount
                                && c.upcomingMatches == bestZeroWalk.upcomingMatches
                                && cIsAe2 && !bestIsAe2)
                        || (c.mandatoryMatches == bestZeroWalk.mandatoryMatches
                                && c.satisfiesFullCount == bestZeroWalk.satisfiesFullCount
                                && c.upcomingMatches == bestZeroWalk.upcomingMatches
                                && cIsAe2 == bestIsAe2
                                && c.availableQty > bestZeroWalk.availableQty);
                if (better) {
                    bestZeroWalk = c;
                }
            }
            if (bestZeroWalk != null) {
                return bestZeroWalk.pos;
            }

            double minDist = Double.MAX_VALUE;
            for (FetchCandidate c : candidates) {
                if (c == null || c.pos == null) continue;
                double d = Math.sqrt(com.gtnhrts.execution.actions.ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
                if (d < minDist) {
                    minDist = d;
                }
            }
            if (minDist == Double.MAX_VALUE) return null;

            double tightCutoff = minDist + LOCAL_CLUSTER_TOLERANCE;
            double multiMandatoryCutoff = minDist + MULTI_MANDATORY_CLUSTER_TOLERANCE;
            FetchCandidate best = null;
            double bestDist = Double.MAX_VALUE;
            for (FetchCandidate c : candidates) {
                if (c == null || c.pos == null) continue;
                double d = Math.sqrt(com.gtnhrts.execution.actions.ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
                if (d > tightCutoff + 1.0E-6D) continue;
                if (isBetterFetchWithinCluster(c, d, best, bestDist)) {
                    best = c;
                    bestDist = d;
                }
            }

            // Smart wider storage-room tolerance (<= minDist + 8.0m): if a slightly further chest in the same
            // storage room satisfies STRICTLY MORE mandatory items than the tight-cluster winner, 1 chest open beats 2!
            int tightMandatory = best != null ? best.mandatoryMatches : 0;
            for (FetchCandidate c : candidates) {
                if (c == null || c.pos == null) continue;
                double d = Math.sqrt(com.gtnhrts.execution.actions.ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
                if (d <= tightCutoff + 1.0E-6D || d > multiMandatoryCutoff + 1.0E-6D) continue;
                if (c.mandatoryMatches <= tightMandatory) continue;
                if (isBetterFetchWithinCluster(c, d, best, bestDist)) {
                    best = c;
                    bestDist = d;
                }
            }
            return best != null ? best.pos : null;
        }

        private static boolean isBetterFetchWithinCluster(FetchCandidate c, double d,
                                                          FetchCandidate best, double bestDist) {
            if (best == null) return true;
            if (c.mandatoryMatches != best.mandatoryMatches) {
                return c.mandatoryMatches > best.mandatoryMatches;
            }
            if (c.satisfiesFullCount != best.satisfiesFullCount) {
                return c.satisfiesFullCount;
            }
            if (c.upcomingMatches != best.upcomingMatches) {
                return c.upcomingMatches > best.upcomingMatches;
            }
            if (Math.abs(d - bestDist) > 1.0E-6D) {
                return d < bestDist;
            }
            return c.availableQty > best.availableQty;
        }

        public static BlockPos3 selectBestDeposit(List<DepositCandidate> candidates,
                                                  BlockPos3 playerFeet,
                                                  int preferredMinFreeSlots) {
            if (candidates == null || candidates.isEmpty()) return null;
            List<DepositCandidate> ample = new ArrayList<>();
            List<DepositCandidate> fallback = new ArrayList<>();
            int minAmple = Math.max(1, preferredMinFreeSlots);
            for (DepositCandidate c : candidates) {
                if (c == null || c.pos == null || c.freeSlots <= 0) continue;
                if (WorldStation.isVirtualBackpackPos(c.pos)) continue;
                if (WorldStation.AE2_WIRELESS_POS.equals(c.pos)) {
                    return c.pos; // Zero walking distance!
                }
                if (c.freeSlots >= minAmple) {
                    ample.add(c);
                } else {
                    fallback.add(c);
                }
            }
            List<DepositCandidate> pool = !ample.isEmpty() ? ample : fallback;
            if (pool.isEmpty()) return null;

            double minDist = Double.MAX_VALUE;
            for (DepositCandidate c : pool) {
                double d = Math.sqrt(com.gtnhrts.execution.actions.ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
                if (d < minDist) minDist = d;
            }
            double clusterCutoff = minDist + 2.0D;
            DepositCandidate best = null;
            double bestDist = Double.MAX_VALUE;
            for (DepositCandidate c : pool) {
                double d = Math.sqrt(com.gtnhrts.execution.actions.ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
                if (d > clusterCutoff + 1.0E-6D) continue;
                boolean better;
                if (!ample.isEmpty()) {
                    // All chests in pool already have ample free space -> strictly pick nearest!
                    better = (best == null)
                            || (d < bestDist - 1.0E-6D)
                            || (Math.abs(d - bestDist) <= 1.0E-6D && c.freeSlots > best.freeSlots);
                } else {
                    // Only tight chests left -> within 2 blocks prefer more free slots, otherwise nearest
                    better = (best == null)
                            || (c.freeSlots > best.freeSlots)
                            || (c.freeSlots == best.freeSlots && d < bestDist - 1.0E-6D);
                }
                if (better) {
                    best = c;
                    bestDist = d;
                }
            }
            return best != null ? best.pos : null;
        }
    }

    public List<BlockPos3> findStoragesContaining(ItemKey wanted) {
        BlockPos3 feet = currentPlayerFeet();
        List<BlockPos3> result = new ArrayList<>();
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry : storageContents.entrySet()) {
            if (!StorageAccessConfig.get().isStorageReadable(entry.getKey(), feet)) continue;
            for (Map.Entry<ItemKey, Integer> itemEntry : entry.getValue().entrySet()) {
                if (itemEntry.getValue() > 0 && itemEntry.getKey().matches(wanted)) {
                    result.add(entry.getKey());
                    break;
                }
            }
        }
        if (feet != null && result.size() > 1) {
            result.sort(Comparator.comparingDouble(
                    p -> com.gtnhrts.execution.actions.ChestIndexAction.Routing.travelScore(feet, p)));
        }
        return result;
    }

    /**
     * Picks the nearest readable storage container holding {@code wanted} relative to {@code origin}
     * (live player feet when {@code origin == null}), breaking local rack ties (&lt;= 3 blocks) by
     * full-count availability and quantity.
     */
    public BlockPos3 findBestStorageFor(ItemKey wanted, int neededCount, BlockPos3 origin) {
        if (wanted == null) return null;
        BlockPos3 feet = origin != null ? origin : currentPlayerFeet();
        List<BlockPos3> candidates = findStoragesContaining(wanted);
        if (candidates.isEmpty()) return null;
        int want = Math.max(1, neededCount);
        List<StorageSelector.FetchCandidate> scored = new ArrayList<>(candidates.size());
        for (BlockPos3 c : candidates) {
            int qty = getStoredCountIn(c, wanted);
            if (qty <= 0) continue;
            scored.add(new StorageSelector.FetchCandidate(c, 1, 0, qty >= want, qty));
        }
        return StorageSelector.selectBestFetch(scored, feet);
    }

    /**
     * Picks the nearest readable storage container for a multi-item batch fetch relative to {@code origin},
     * breaking local rack ties in favor of containers holding more required/upcoming items in one open.
     */
    public BlockPos3 findBestStorageForBatch(Map<ItemKey, Integer> mandatoryDeficits,
                                             java.util.Set<ItemKey> upcomingKeys,
                                             BlockPos3 origin) {
        return findBestStorageForBatch(mandatoryDeficits, upcomingKeys, origin, Collections.emptySet());
    }

    public BlockPos3 findBestStorageForBatch(Map<ItemKey, Integer> mandatoryDeficits,
                                             java.util.Set<ItemKey> upcomingKeys,
                                             BlockPos3 origin,
                                             java.util.Set<BlockPos3> excludedChests) {
        if (mandatoryDeficits == null || mandatoryDeficits.isEmpty()) return null;
        BlockPos3 feet = origin != null ? origin : currentPlayerFeet();
        Map<BlockPos3, Map<ItemKey, Integer>> snap = getStorageContentsSnapshot();
        java.util.Set<BlockPos3> uniquePos = new java.util.LinkedHashSet<>();
        for (ItemKey mk : mandatoryDeficits.keySet()) {
            if (mk == null) continue;
            for (BlockPos3 p : findStoragesContaining(mk)) {
                if (excludedChests == null || !excludedChests.contains(p)) {
                    uniquePos.add(p);
                }
            }
        }
        if (uniquePos.isEmpty()) return null;

        List<StorageSelector.FetchCandidate> scored = new ArrayList<>(uniquePos.size());
        for (BlockPos3 cPos : uniquePos) {
            Map<ItemKey, Integer> cStock = snap.get(cPos);
            if (cStock == null || cStock.isEmpty()) continue;
            int matches = 0;
            boolean satisfiesAllMatched = true;
            int totalQty = 0;
            for (Map.Entry<ItemKey, Integer> req : mandatoryDeficits.entrySet()) {
                int avail = countMatchingInMap(cStock, req.getKey());
                if (avail > 0) {
                    matches++;
                    totalQty += Math.min(avail, Math.max(1, req.getValue()));
                    if (avail < req.getValue()) {
                        satisfiesAllMatched = false;
                    }
                }
            }
            if (matches <= 0) continue;
            int upMatches = 0;
            if (upcomingKeys != null && !upcomingKeys.isEmpty()) {
                for (ItemKey uk : upcomingKeys) {
                    if (countMatchingInMap(cStock, uk) > 0) upMatches++;
                }
            }
            scored.add(new StorageSelector.FetchCandidate(cPos, matches, upMatches, satisfiesAllMatched, totalQty));
        }
        return StorageSelector.selectBestFetch(scored, feet);
    }

    private static int countMatchingInMap(Map<ItemKey, Integer> stock, ItemKey wanted) {
        if (stock == null || wanted == null) return 0;
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getValue() != null && e.getValue() > 0 && e.getKey().matches(wanted)) {
                sum += e.getValue();
            }
        }
        return sum;
    }

    /** Returns how many items matching {@code wanted} are currently cached inside storage container {@code pos}. */
    public int getStoredCountIn(BlockPos3 pos, ItemKey wanted) {
        if (pos == null || wanted == null) return 0;
        if (!StorageAccessConfig.get().isStorageReadable(pos, currentPlayerFeet())) return 0;
        Map<ItemKey, Integer> contents = storageContents.get(pos);
        if (contents == null || contents.isEmpty()) return 0;
        int total = 0;
        for (Map.Entry<ItemKey, Integer> e : contents.entrySet()) {
            if (e.getValue() > 0 && e.getKey().matches(wanted)) {
                total += e.getValue();
            }
        }
        return total;
    }

    /**
     * Returns cached count in {@code pos} OR its adjacent paired Double Chest half (when {@code pos} was deduplicated to {@code {}}).
     */
    public int getEffectiveStoredCountInOrPairedChest(World world, BlockPos3 pos, ItemKey wanted) {
        int direct = getStoredCountIn(pos, wanted);
        if (direct > 0 || world == null || pos == null) return direct;
        BlockPos3 paired = findPairedDoubleChestPos(world, pos);
        return paired != null ? getStoredCountIn(paired, wanted) : 0;
    }

    public List<WorldStation> getStationsOfType(StationType type) {
        List<WorldStation> out = new ArrayList<>();
        for (WorldStation s : collectEffectiveStations(currentPlayerFeet())) {
            if (s.type == type) out.add(s);
        }
        return Collections.unmodifiableList(out);
    }
}
