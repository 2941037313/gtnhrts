package com.gtnhrts.world;

import com.gtnhrts.production.execution.actions.CompartmentProxyHelper;
import com.gtnhrts.production.execution.actions.OpeningInventory;
import com.gtnhrts.interaction.window.ChestWindowSync;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.building.topdown.platform.server.LocalWorkshop;
import com.gtnhrts.compat.BackpackStorageBridge;
import com.gtnhrts.compat.ServerUtilitiesClaims;
import com.gtnhrts.compat.GtItemHolder;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.compat.FunctionalDrawer;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.features.crops.CropsFarmZoneStore;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.production.execution.JobRecoveryManager;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.TankContainerFill;
import com.gtnhrts.production.execution.actions.ChestIndexAction;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.lines.VirtualMachineShadowManager;
import com.gtnhrts.production.recipe.InGameRecipeSource.WaterContainer;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.world.StorageObservation.Source;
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

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 在 100% 纯客户端模式下（无需服务端安装模组或自定义网络通道），自动发现并缓存玩家周围的世界机器、工作台站点与存储箱子。
 *
 * <p>通过以下四层机制以最少甚至零次开箱解析存储内容：
 * <ol>
 *   <li>按存档/服务器隔离的本地客户端磁盘持久化缓存（{@link StorageCacheStore}）—— 进入世界时自动加载</li>
 *   <li>客户端原生同步容器直读（StorageDrawers、JABBA 木桶、GT 量子箱/超级箱与储罐）</li>
 *   <li>被动导入 GTNH {@code HoloInventory} 全息物品栏客户端快照与玩家手动开箱记录</li>
 *   <li>按需触发纯客户端 {@code ChestIndexAction}（AE2 无线终端原地同步 + GTNH {@code FindIt} 定向寻物开箱）</li>
 * </ol>
 */
public final class StationRegistry {
    private static final StationRegistry INSTANCE = new StationRegistry();
    /** 玩家随身携带并已绑定的 AE2 无线终端虚拟工作站坐标（零寻路走位距离！）。 */
    public static final BlockPos3 AE2_WIRELESS_POS = WorldStation.AE2_WIRELESS_POS;

    private final Map<BlockPos3, WorldStation> stations = new LinkedHashMap<>();
    /** 所有已发现的工作站（包含被列入被动产线黑名单的站点，仅供 UI 开关管理展示使用）。 */
    private final Map<BlockPos3, WorldStation> allDiscoveredStations = new LinkedHashMap<>();
    // 搬运记录仅用于选址，不参加库存汇总。
    private MaterialLocations locations = new MaterialLocations();

    public void rememberStorage(BlockPos3 pos, Set<ItemKey> keys) {
        for (var key : keys) cacheDirty |= locations.note(pos, key, "", 0);
    }

    public void rememberMove(BlockPos3 pos, ItemKey key, int moved, boolean machine) {
        var station = machine ? getStationAt(pos) : null;
        String id = station == null || station.type == StationType.STORAGE ? "" : MaterialLocations.identity(station);
        cacheDirty |= locations.note(pos, key, id, moved);
        if (!machine && pos != null && key != null && !key.isFluid() && moved != 0 && !WorldStation.isZeroWalkVirtualStorage(pos)) {
            var partner = StorageAccessConfig.get().chestPartner(pos);
            com.gtnhrts.production.execution.TaskManager.get().outputChestTransfer(pos, partner, key, moved);
        }
    }

    public void rememberMachine(WorldStation station, Set<ItemKey> keys) {
        for (var key : keys) cacheDirty |= locations.note(station.pos, key, MaterialLocations.identity(station), 0);
    }

    public void recordPendingOutput(WorldStation station, ItemKey item, Set<BlockPos3> boxes, boolean outstanding) {
        cacheDirty |= locations.output(station, item, boxes, outstanding);
    }

    public Set<BlockPos3> pendingOutputs(Set<ItemKey> keys, Set<BlockPos3> occupied, boolean machines) {
        return locations.pending(keys, occupied, machines);
    }

    public boolean pendingOutput(WorldStation station, ItemKey key) { return locations.pending(station, key); }

    public void inspectedOutput(BlockPos3 pos, ItemKey item) { cacheDirty |= locations.inspected(pos, item); }

    public Set<BlockPos3> priorStorage(Set<ItemKey> keys) { return locations.storage(keys); }

    public Set<ItemKey> priorMaterials(WorldStation station, Set<ItemKey> keys) {
        return locations.wanted(station, keys);
    }

    public boolean previouslyLoaded(WorldStation station, Set<ItemKey> keys) {
        return locations.loaded(station, keys);
    }

    private final ItemHolderStock itemHolders = new ItemHolderStock();
    private final Map<BlockPos3, Map<ItemKey, Integer>> storageContents = new LinkedHashMap<>();
    // 仅本次会话中亲自读到过相同快照的有线入口，不能将落盘的空快照当作同网证据。
    private final Map<BlockPos3, Object> observedAe2Grids = new LinkedHashMap<>();
    // 仅保留本次会话已同步的原生流体通道。合并展示时不能把已装液的实物再当作原生库存。
    private final Map<BlockPos3, Map<ItemKey, Long>> ae2Fluids = new LinkedHashMap<>();
    private final Map<BlockPos3, java.lang.ref.WeakReference<TileEntity>> wiredHosts = new HashMap<>();
    private volatile List<WorldStation> portableGrids = List.of();
    private Object wirelessLink;
    private int wirelessCheckTick = Integer.MIN_VALUE;
    // 库存键只记录流体名称。保留界面实际见过的半满单元，防止仅凭名称取到满单元。
    private final Map<BlockPos3, Map<ItemKey, ItemStack>> partialCells = new LinkedHashMap<>();

    public Map<ItemKey, ItemStack> partialCellsAt(BlockPos3 pos) {
        return partialCells.getOrDefault(pos, java.util.Collections.emptyMap());
    }

    private static void rememberPartial(Map<ItemKey, ItemStack> samples, ItemStack stack) {
        if (stack == null || stack.getItem() == null
                || !"IC2:itemFluidCell".equals(ItemKeyAdapter.getCachedRegistryId(stack.getItem()))) return;
        var liquid = ItemKeyAdapter.getContainedFluid(stack);
        if (liquid == null || liquid.amount <= 0 || liquid.amount >= ItemKeyAdapter.getContainerCapacity(stack)) return;
        ItemKey key = ItemKeyAdapter.fromStack(stack);
        if (key != null && !samples.containsKey(key)) samples.put(key, stack.copy());
    }
    /** 各存储容器最近一次观测到的精确空闲槽位数量。 */
    private final Map<BlockPos3, Integer> storageFreeSlots = new HashMap<>();
    /** 各存储容器内容最近一次刷新观测到的本地客户端时间戳（毫秒）。 */
    private final Map<BlockPos3, Long> storageLastUpdatedMs = new HashMap<>();
    private final Map<BlockPos3, StorageObservation> observations = new HashMap<>();
    // 清缓存、切世界后不能从 Renderer 里尚未淘汰的同一包重新导入。
    private final Set<Object> ignoredHoloPackets = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<BlockPos3> storageConflicts = new HashSet<>();
    /** Bug #115：拒绝了所有 Shift 快速存入尝试的只读存储（例如仅插有创造模式存储元件的 AE2 终端）。 */
    private final java.util.Set<BlockPos3> readOnlyDepositStorages = new java.util.HashSet<>();
    private int lastDimension = Integer.MIN_VALUE;
    private String lastWorldKey = "";
    private boolean cacheDirty;
    private File playerCache;
    private StorageCacheStore.Networks networks = new StorageCacheStore.Networks(observedAe2Grids, ae2Fluids);
    private long lastCacheSaveMs;
    private GtMachineInspector.PowerBudget lastPowerBudget = GtMachineInspector.PowerBudget.empty();

    // 短 TTL（250ms）总库存聚合缓存，消除 UI 渲染期间重复执行的 O(36 + 容器数) 全量重建开销
    private static final long STOCK_CACHE_TTL_MS = 250L;
    private static final long CLIENT_SYNCED_REFRESH_TTL_MS = 500L;
    private int storageRevision = 0;
    private final ReadableStorageCache fetchCache = new ReadableStorageCache();
    private long lastStationScanNanos;
    private long lastMachineCheckNanos;
    private int controllerCursor;
    private BlockPos3 lastStationScanFeet;
    private int lastStationScanAccessRev;

    public boolean hasRecentStationScan(BlockPos3 feet) {
        return feet.equals(lastStationScanFeet) && lastStationScanAccessRev == StorageAccessConfig.get().getRevision()
                && System.nanoTime() - lastStationScanNanos < 2_000_000_000L;
    }

    private void recordStationScan(BlockPos3 feet, WorkChunks range) {
        if (range.usesClaims() && range.size() > 0)
            ServerUtilitiesClaims.scanned(range, allDiscoveredStations.values());
        lastStationScanFeet = feet;
        lastStationScanNanos = System.nanoTime();
        lastStationScanAccessRev = StorageAccessConfig.get().getRevision();
    }
    private long lastClientSyncedRefreshMs = 0L;
    private Map<ItemKey, Integer> cachedAvailableStock;
    private Map<ItemKey, Integer> cachedAvailableStockReadOnly;
    private long cachedAvailableStockAtMs;
    private int cachedStockStorageRev = -1;
    private ItemStack[] inventorySlotsSnapshot = new ItemStack[0];
    private Map<ItemKey, Integer> inventoryCounts = Collections.emptyMap();
    private int cachedStockAccessRev = -1;
    private BlockPos3 cachedStockFeet;

    private void bumpStorageRevision() {
        storageRevision++;
        fetchCache.clear();
        cachedAvailableStock = null;
        cachedAvailableStockReadOnly = null;
    }

    public GtMachineInspector.PowerBudget getLastPowerBudget() {
        return lastPowerBudget;
    }

    // 面向客户端同步 StorageDrawers 与 HoloInventory 的软反射句柄缓存
    private static boolean clientCompatReflectInit;
    private static Class<?> iDrawerGroupClass;
    private static Method mGetDrawerCount;
    private static Method mGetDrawer;
    private static Method mIsDrawerEnabled;
    private static Method mGetStoredItemPrototype;
    private static Method mGetStoredItemCount;
    private static HoloInventoryCache holoInventory;

    private StationRegistry() {}

    public static StationRegistry get() {
        return INSTANCE;
    }

    public void clear() {
        BackpackStorageBridge.index(List.of());
        playerCache = null;
        locations = new MaterialLocations();
        networks = new StorageCacheStore.Networks(observedAe2Grids, ae2Fluids);
        lastStationScanFeet = null;
        lastMachineCheckNanos = 0;
        controllerCursor = 0;
        portableGrids = List.of();
        stations.clear();
        allDiscoveredStations.clear();
        itemHolders.clear();
        storageContents.clear();
        observedAe2Grids.clear();
        ae2Fluids.clear();
        wiredHosts.clear();
        wirelessLink = null;
        wirelessCheckTick = Integer.MIN_VALUE;
        partialCells.clear();
        storageFreeSlots.clear();
        storageLastUpdatedMs.clear();
        observations.clear();
        resetObservations();
        lastClientSyncedRefreshMs = 0;
        readOnlyDepositStorages.clear();
        cacheDirty = false;
        bumpStorageRevision();
    }

    /** 仅清空已缓存的存储内容（保留已发现的工作站列表），并按需将空缓存持久化落盘。 */
    public void clearStorageCache(boolean deleteDiskFile) {
        locations = new MaterialLocations();
        networks = new StorageCacheStore.Networks(observedAe2Grids, ae2Fluids);
        itemHolders.clear();
        storageContents.clear();
        observedAe2Grids.clear();
        ae2Fluids.clear();
        wiredHosts.clear();
        wirelessLink = null;
        wirelessCheckTick = Integer.MIN_VALUE;
        partialCells.clear();
        storageFreeSlots.clear();
        storageLastUpdatedMs.clear();
        observations.clear();
        resetObservations();
        lastClientSyncedRefreshMs = 0;
        readOnlyDepositStorages.clear();
        cacheDirty = false;
        bumpStorageRevision();
        if (deleteDiskFile && lastWorldKey != null && !lastWorldKey.isEmpty() && lastDimension != Integer.MIN_VALUE) {
            // 空记录也要覆盖新版文件，避免下次登录又从旧版共享文件导入。
            cacheDirty = true;
            flushStorageCacheIfNeeded(true);
        }
    }

    /** 确保在进入世界或切换维度时立即加载对应存档/服务器的本地磁盘持久化缓存。 */
    public void ensureDiskCacheLoaded(Minecraft mc) {
        if (mc == null || mc.theWorld == null) return;
        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        String worldKey = StorageCacheStore.resolveCurrentWorldKey(mc);
        ensureAccessLoaded(worldKey, dim);
        if (mc.thePlayer == null) return;
        if (dim != lastDimension || !worldKey.equals(lastWorldKey)
                || playerCache == null && !worldKey.contains("gtnhrts-e2e-")) {
            flushStorageCacheIfNeeded(true);
            clear();
            loadWorldStorageAndRoutes(mc, worldKey, dim);
            CropsFarmZoneStore.get().loadForWorld(worldKey, dim);
            BlockPos3 feet = currentPlayerFeet();
            // 为磁盘缓存中的坐标预先注册虚拟存储站点条目，使缓存库存立即可供规划使用
            for (BlockPos3 cachedPos : new ArrayList<>(storageContents.keySet())) {
                if (WorldStation.isVirtualBackpackPos(cachedPos)) {
                    // 实时随身携带/穿戴的背包会在下方直接从玩家槽位动态刷新
                    continue;
                }
                if (AE2_WIRELESS_POS.equals(cachedPos)) {
                    if (mc.thePlayer != null && UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)) {
                        WorldStation ws = wirelessStorage(mc.thePlayer);
                        allDiscoveredStations.putIfAbsent(AE2_WIRELESS_POS, ws);
                        if (StorageAccessConfig.get().isStorageReadable(AE2_WIRELESS_POS, feet)) {
                            stations.putIfAbsent(AE2_WIRELESS_POS, ws);
                        }
                    }
                } else {
                    WorldStation ws = storageFreeSlots.getOrDefault(cachedPos, -1) == 9999
                            ? WorldStation.aeTerminal(cachedPos, RtsI18n.zhEn("AE2 终端", "AE2 Terminal"), false)
                            : WorldStation.storage(cachedPos, RtsI18n.tr("gtnhrts.station.storage", "Storage"));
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
        if (mc.thePlayer.ticksExisted != wirelessCheckTick
                && (networks.waitingForTerminal() || storageContents.containsKey(AE2_WIRELESS_POS))) {
            wirelessCheckTick = mc.thePlayer.ticksExisted;
            if (networks.waitingForTerminal()) refreshWireless(mc.thePlayer, currentPlayerFeet());
            else checkWirelessLink(UnifiedStorageBridge.wirelessLinkIdentity(
                    UnifiedStorageBridge.findLinkedWirelessTerminalStack(mc.thePlayer)));
        }
    }

    private static void ensureAccessLoaded(String worldKey, int dim) {
        StorageAccessConfig.get().ensureLoadedFor(worldKey, dim);
        PassiveBlacklistStore.get().ensureLoadedFor(worldKey, dim);
        ProductionLineStore.get().ensureLoadedFor(worldKey, dim);
    }

    private void loadWorldStorageAndRoutes(Minecraft mc, String worldKey, int dim) {
        lastDimension = dim;
        lastWorldKey = worldKey;
        ItemKeyAdapter.prepareRecipeIdentities();
        if (!worldKey.contains("gtnhrts-e2e-") && mc.thePlayer != null) {
            playerCache = StorageCacheStore.playerFile(worldKey, dim, mc.thePlayer.getUniqueID());
            if (playerCache.isFile()) {
                StorageCacheStore.loadFromFile(playerCache, storageContents, storageFreeSlots, storageLastUpdatedMs,
                        observations, networks, locations);
            } else {
                cacheDirty = StorageCacheStore.load(worldKey, dim, storageContents, storageFreeSlots, storageLastUpdatedMs,
                        observations) > 0;
            }
        }
        observations.forEach((pos, state) -> {
            if (state.partner() != null) StorageAccessConfig.get().rememberChestPartner(pos, state.partner());
        });
        File routesDir = new File(mc.mcDataDir, "config/gtnhrts/successful_routes");
        ProductionQueue.get().useSuccessfulRecipeWorld(new File(routesDir, worldKey + ".json"));
        ProductionQueue.get().useQueueWorld(new File(mc.mcDataDir, "config/gtnhrts/queues/" + worldKey + ".json"));
    }

    /** 在退出存档或断开服务器连接时，立即将待写入的存储缓存变更刷入磁盘。 */
    public void onWorldUnloadOrDisconnect() {
        flushStorageCacheIfNeeded(true);
        PassiveBlacklistStore.get().clearAllInMemory();
        ProductionLineStore.get().clearAllInMemory();
        clear();
        CropsFarmZoneStore.get().clearMemory();
        StorageAccessConfig.get().clearMemory();
        JobRecoveryManager.get().clearMemoryCache();
        ProductionQueue.get().useQueueWorld(null);
        ProductionQueue.get().useSuccessfulRecipeWorld(null);
        lastDimension = Integer.MIN_VALUE;
        lastWorldKey = "";
    }

    /** 1.7.10 的 ChunkProviderClient 对未加载区块也会报告存在，并返回 EmptyChunk。 */
    public static Chunk loadedStorageChunk(World world, int x, int y, int z) {
        if (!world.blockExists(x, y, z)) return null;
        Chunk chunk = world.getChunkFromChunkCoords(x >> 4, z >> 4);
        return chunk != null && chunk.isChunkLoaded && !(chunk instanceof net.minecraft.world.chunk.EmptyChunk)
                ? chunk : null;
    }

    /** 由客户端在 ensureDiskCacheLoaded 后调用，同时覆盖手动拆除和 RTS 拆除。 */
    public void reconcileWhitelist(World world) {
        if (world == null || world.provider == null || world.provider.dimensionId != lastDimension) return;
        Set<BlockPos3> removed = StorageAccessConfig.get().reconcileWhitelist(pos -> {
            Chunk chunk = loadedStorageChunk(world, pos.x, pos.y, pos.z);
            if (chunk == null) return StorageMarks.Presence.UNLOADED;
            Block block = chunk.getBlock(pos.x & 15, pos.y, pos.z & 15);
            if (block == null) return StorageMarks.Presence.UNLOADED;
            return block.isAir(world, pos.x, pos.y, pos.z) || block.getMaterial().isLiquid()
                    ? StorageMarks.Presence.EMPTY : StorageMarks.Presence.PRESENT;
        });
        if (removed.isEmpty()) return;
        for (BlockPos3 pos : removed) forgetRemovedStation(pos);
        bumpStorageRevision();
    }

    /** 取放回执存疑或真实容器已更换。保留站点供下次巡查，整箱的主记录和占位同时失效。 */
    public void invalidateStorageSnapshot(BlockPos3 pos) {
        if (pos == null) return;
        StorageObservation state = observations.get(pos);
        boolean changed = removeStorageEntry(pos);
        changed |= itemHolders.update(pos, Map.of());
        if (state != null && state.partner() != null) changed |= removeStorageEntry(state.partner());
        if (changed) bumpStorageRevision();
    }

    /** 尚未对账的点击只隔离相关物品及其装液量。配对、网络和方块更换仍由完整失效路径处理。 */
    public void pendingStorageMove(BlockPos3 pos, ItemStack sample) {
        var touched = new LinkedHashMap<ItemKey, Integer>();
        addStackAndContainedFluid(touched, sample, 1);
        var key = ItemKeyAdapter.fromStack(sample);
        if (key != null) touched.putIfAbsent(key, 1);
        rememberStorage(pos, touched.keySet());
        quarantine(pos, touched.keySet());
    }

    void quarantine(BlockPos3 pos, Set<ItemKey> touched) {
        var state = observations.get(pos);
        if (storageFreeSlots.getOrDefault(pos, -1) == 9999) {
            invalidateAe2Transfer(pos);
            return;
        }
        if (state == null || touched.isEmpty() || state.tankAmount() != null) {
            invalidateStorageSnapshot(pos);
            return;
        }
        if (FunctionalDrawer.shared(state.tile())) {
            // 同频入口可能轮流成为可读代表，不能借另一个入口读到点击前的旧数。
            for (var entry : observations.entrySet())
                if (state.tile().equals(entry.getValue().tile())) quarantineEntry(entry.getKey(), touched);
        } else {
            quarantineEntry(pos, touched);
            if (state.partner() != null) quarantineEntry(state.partner(), touched);
        }
        bumpStorageRevision();
    }

    private void quarantineEntry(BlockPos3 pos, Set<ItemKey> touched) {
        var old = observations.get(pos);
        if (old == null) return;
        var remaining = new LinkedHashMap<>(storageContents.getOrDefault(pos, Map.of()));
        remaining.keySet().removeAll(touched);
        var partial = new LinkedHashMap<>(partialCells.getOrDefault(pos, Map.of()));
        partial.keySet().removeAll(touched);
        ignoreCurrentHoloPacket(pos);
        putStorageEntry(pos, remaining, -1, storageLastUpdatedMs.getOrDefault(pos, 0L),
                new StorageObservation(old.source(), old.tile(), old.partner(), old.restored(), false, null), partial);
    }

    private boolean removeStorageEntry(BlockPos3 pos) {
        observedAe2Grids.remove(pos);
        ae2Fluids.remove(pos);
        wiredHosts.remove(pos);
        observations.remove(pos);
        storageConflicts.remove(pos);
        partialCells.remove(pos);
        storageFreeSlots.remove(pos);
        storageLastUpdatedMs.remove(pos);
        readOnlyDepositStorages.remove(pos);
        ignoreCurrentHoloPacket(pos);
        boolean removed = storageContents.remove(pos) != null;
        if (removed && !WorldStation.isVirtualBackpackPos(pos)) cacheDirty = true;
        return removed;
    }

    private void forgetRemovedStation(BlockPos3 pos) {
        invalidateStorageSnapshot(pos);
        StorageAccessConfig.get().rememberChestPartner(pos, null);
        stations.remove(pos);
        allDiscoveredStations.remove(pos);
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

    public enum Confidence { CONFIRMED, RECENT, HISTORICAL, CONFLICT, UNKNOWN }

    public record StorageEvidence(Confidence confidence, String source, long observedMs, boolean complete) {}

    /** 用于本地盘点记录。物品件数和流体升数分开，避免把两个量相加。 */
    public String stockDigest(BlockPos3 pos) {
        var state = observations.get(pos);
        if (state == null) return "无记录";
        var entries = storageContents.get(pos);
        if ((entries == null || entries.isEmpty()) && state.partner() != null) entries = storageContents.get(state.partner());
        if (entries == null) return "无记录";
        long items = 0, fluid = 0;
        for (var entry : entries.entrySet()) {
            if (entry.getKey().isFluid()) fluid += entry.getValue();
            else items += entry.getValue();
        }
        if (state.tankAmount() != null) fluid = state.tankAmount().amount();
        return "种类=" + entries.size() + " 件=" + items + " L=" + fluid + " 完整=" + state.complete();
    }

    public StorageEvidence storageEvidence(BlockPos3 pos) {
        var state = observations.get(pos);
        var access = StorageAccessConfig.get();
        var feet = currentPlayerFeet();
        if (state == null || !access.isStorageReadable(pos, feet)
                || state.partner() != null && !access.isStorageReadable(state.partner(), feet))
            return new StorageEvidence(Confidence.UNKNOWN, "", 0, false);
        long time = storageLastUpdatedMs.getOrDefault(pos, 0L);
        long now = System.currentTimeMillis();
        Confidence confidence = storageConflicts.contains(pos) ? Confidence.CONFLICT
                : state.expired(time, now) ? Confidence.HISTORICAL
                : !state.complete() || state.needsInspection(time, now) ? Confidence.RECENT : Confidence.CONFIRMED;
        return new StorageEvidence(confidence, state.source().name(), time, state.complete());
    }

    public boolean isStorageCacheOlderThan(BlockPos3 pos, long maxAgeMs) {
        if (pos == null || storageConflicts.contains(pos)) return true;
        var state = observations.get(pos);
        if (state != null && (state.restored() || !state.complete())) return true;
        if (state != null && state.source() == Source.LOCAL)
            maxAgeMs = Math.min(maxAgeMs, StorageObservation.LOCAL_INTERVAL_MS);
        return StorageObservation.stale(storageLastUpdatedMs.getOrDefault(pos, 0L), System.currentTimeMillis(), maxAgeMs);
    }

    public String getCurrentWorldKey() {
        return lastWorldKey;
    }

    public int getCurrentDimension() {
        return lastDimension;
    }

    /** 返回全部工作站（包含被拉黑的被动产线机器），以便玩家在 UI 中解除黑名单。 */
    public List<WorldStation> getAllDiscoveredSortedByDistance(BlockPos3 origin) {
        List<WorldStation> list = new ArrayList<>(allDiscoveredStations.values());
        list.sort(Comparator.comparingDouble(s -> effectiveStorageDistSq(s.pos, origin)));
        return list;
    }

    /**
     * 权限页专用。被禁用或暂时超出取料半径的实体站点也要能找到，方便解除限制。
     * 只读已有记录，不扫描世界、不改库存。生产仍须用 getPlanningStations 核对权限和水量。
     */
    public List<WorldStation> getDiscoveredStationsForManagement(BlockPos3 feet) {
        return discoveredStations(feet, true).stream().map(StationRegistry::withLineSetup).toList();
    }

    /** Filter before sorting. Planning and diagnostics still see every usable bucket-fill location. */
    public List<WorldStation> getWorkspaceDevices(BlockPos3 feet) {
        return discoveredStations(feet, false);
    }

    private List<WorldStation> discoveredStations(BlockPos3 feet, boolean includeTerrain) {
        List<WorldStation> visible = new ArrayList<>(allDiscoveredStations.size());
        for (WorldStation found : allDiscoveredStations.values()) {
            if (!isPhysicalStation(found) || !includeTerrain && found.naturalWater) continue;
            // 扫描结束时会给有效机器补充超净间、蒸汽等信息。箱子的最新名称以发现记录为准。
            WorldStation active = stations.get(found.pos);
            visible.add(active != null && active.type == found.type && found.type != StationType.STORAGE
                    ? active : found);
        }
        for (WorldStation active : stations.values()) {
            if (isPhysicalStation(active) && (includeTerrain || !active.naturalWater)
                    && !isPhysicalStation(allDiscoveredStations.get(active.pos))) {
                visible.add(active);
            }
        }
        visible.sort(Comparator.comparingDouble((WorldStation st) -> effectiveStorageDistSq(st.pos, feet))
                .thenComparingInt(st -> st.pos.x).thenComparingInt(st -> st.pos.y).thenComparingInt(st -> st.pos.z));
        return Collections.unmodifiableList(visible);
    }

    private static boolean isPhysicalStation(WorldStation station) {
        return station != null && station.pos != null && station.type != StationType.PRODUCTION_LINE
                && !WorldStation.isZeroWalkVirtualStorage(station.pos);
    }

    public int getServerScanRevision() {
        return 0;
    }

    /** Includes client storage snapshots and local reservations, not just server scans. */
    public int getStorageRevision() {
        return storageRevision;
    }

    public boolean hasCachedStorage(BlockPos3 pos) {
        return pos != null && storageContents.containsKey(pos);
    }

    /** 单个入口可见的最近一次观测。空集合本身不说明容器为空。 */
    public record StorageDetails(Map<ItemKey, Integer> contents, boolean confirmedEmpty, boolean restricted,
                                 boolean partial, boolean historical, boolean lowerBound) {
        public StorageDetails(Map<ItemKey, Integer> contents, boolean confirmedEmpty, boolean restricted,
                              boolean partial, boolean historical) {
            this(contents, confirmedEmpty, restricted, partial, historical, false);
        }

        private static final StorageDetails UNKNOWN = new StorageDetails(Map.of(), false, false, false, false);
        private static final StorageDetails BLOCKED = new StorageDetails(Map.of(), false, true, false, false);
    }

    /** 网格只提示独立的单种流体仓储。先排除箱子与网络大库存，再沿用详情页的权限与观测校验。 */
    public StorageDetails singleFluidDetails(BlockPos3 pos, BlockPos3 feet) {
        if (pos == null || WorldStation.isZeroWalkVirtualStorage(pos) || storageFreeSlots.getOrDefault(pos, -1) == 9999)
            return StorageDetails.UNKNOWN;
        var contents = storageContents.get(pos);
        if (contents == null || contents.size() != 1) return StorageDetails.UNKNOWN;
        var key = contents.keySet().iterator().next();
        if (key == null || !key.isFluid() && !key.isSmelteryFluid()) return StorageDetails.UNKNOWN;
        return storageDetails(pos, feet);
    }

    /** 只读现有缓存。取料快照会折叠网络入口，双箱也有空占位，均不能直接用来判空。 */
    public StorageDetails storageDetails(BlockPos3 pos, BlockPos3 feet) {
        var access = StorageAccessConfig.get();
        String cachedWorld = lastWorldKey.isEmpty() ? "" : lastWorldKey + "#d" + lastDimension;
        if (pos == null || !cachedWorld.equals(access.worldId())) return StorageDetails.UNKNOWN;
        if (!access.isStorageReadable(pos, feet)) return StorageDetails.BLOCKED;
        var state = observations.get(pos);
        // 随身背包的实时 NBT 只维护内容和时间。保留已读的正数，缺失标签不能证明背包为空。
        if (state == null && WorldStation.isVirtualBackpackPos(pos)
                && !storageContents.getOrDefault(pos, Map.of()).isEmpty())
            state = new StorageObservation(Source.SYNCED, "", null, false);
        var pair = access.chestPartner(pos);
        if (pair != null && !access.isStorageReadable(pair, feet)) return StorageDetails.BLOCKED;
        if (state == null || !storageContents.containsKey(pos) || !Objects.equals(pair, state.partner()))
            return StorageDetails.UNKNOWN;

        BlockPos3 source = pos;
        if (pair != null) {
            var other = observations.get(pair);
            if (other == null || !pos.equals(other.partner()) || other.source() != state.source()
                    || !other.tile().equals(state.tile()) || other.restored() != state.restored()
                    || other.complete() != state.complete()
                    || !Objects.equals(storageLastUpdatedMs.get(pos), storageLastUpdatedMs.get(pair))
                    || !storageContents.containsKey(pair)) return StorageDetails.UNKNOWN;
            if (!storageContents.get(pair).isEmpty()) {
                if (!storageContents.get(pos).isEmpty()) return StorageDetails.UNKNOWN;
                source = pair;
            }
        } else if (FunctionalDrawer.shared(state.tile())) {
            // 末影抽屉按真实频率共用库存，不能按物品种类或数量猜测。
            boolean conflict = false;
            for (var peer : observations.entrySet()) {
                var candidate = peer.getKey();
                if (candidate.equals(source) || !state.tile().equals(peer.getValue().tile())) continue;
                if (newerStorage(candidate, source)) {
                    source = candidate;
                    conflict = false;
                } else if (!newerStorage(source, candidate)
                        && !ItemKey.sameObservedStock(storageContents.get(source), storageContents.get(candidate))) {
                    conflict = true;
                }
            }
            if (conflict) return StorageDetails.UNKNOWN;
        } else if (observedAe2Grids.get(pos) != null) {
            Object grid = observedAe2Grids.get(pos);
            boolean restrictedTie = false;
            for (var peer : observedAe2Grids.entrySet()) {
                var candidate = peer.getKey();
                if (peer.getValue() != grid || candidate.equals(pos)) continue;
                if (newerStorage(candidate, source)) {
                    source = candidate;
                    restrictedTie = false;
                } else if (!newerStorage(source, candidate)
                        && (!access.isStorageReadable(candidate, feet) || access.hasRestrictedOutput(candidate))) {
                    // 同一毫秒的发布会覆盖各入口的内容，单凭时间无法排除受限入口是实际来源。
                    restrictedTie = true;
                }
            }
            if (restrictedTie) return StorageDetails.BLOCKED;
        }
        if (!source.equals(pos) && !access.isStorageReadable(source, feet)) return StorageDetails.BLOCKED;
        var counts = storageContents.get(source);
        var observation = source.equals(pos) ? state : observations.get(source);
        if (counts == null || observation == null || !observation.complete() && counts.isEmpty())
            return StorageDetails.UNKNOWN;
        boolean historical = storageConflicts.contains(source) || observation.needsInspection(storageLastUpdatedMs.getOrDefault(source, 0L),
                System.currentTimeMillis());
        boolean filter = access.hasRestrictedOutput(pos) || access.hasRestrictedOutput(source);
        boolean partial = filter || !observation.complete();
        var visible = new LinkedHashMap<ItemKey, Integer>();
        for (var entry : counts.entrySet()) {
            var key = entry.getKey();
            if (key == null || entry.getValue() == null || entry.getValue() <= 0) {
                partial = true;
                continue;
            }
            if (filter && (!access.isStorageReadable(pos, feet, key)
                    || !source.equals(pos) && !access.isStorageReadable(source, feet, key))) continue;
            visible.put(key, entry.getValue());
        }
        boolean unknownGrid = storageFreeSlots.getOrDefault(source, -1) == 9999 && observedAe2Grids.get(source) == null;
        boolean empty = counts.isEmpty() && !partial && !historical && !unknownGrid;
        boolean lowerBound = false;
        if (visible.size() == 1) {
            var entry = visible.entrySet().iterator().next();
            var key = entry.getKey();
            int cached = entry.getValue();
            var measured = observation.tankAmount();
            if (key.isFluid() && cached == UnifiedStorageBridge.MAX_SAFE_READ_COUNT
                    && storageFreeSlots.getOrDefault(source, -1) != 9999) {
                if (measured != null && counts.size() == 1 && key.equals(measured.fluid()))
                    entry.setValue(measured.amount());
                else lowerBound = true;
            } else if (key.isFluid() && cached == 1_000_000_000) {
                lowerBound = true; // 网络和混合流体汇总的上限，不能反推实际总量。
            }
        }
        return new StorageDetails(Collections.unmodifiableMap(visible), empty, false, partial, historical, lowerBound);
    }

    private boolean newerStorage(BlockPos3 candidate, BlockPos3 current) {
        return storageLastUpdatedMs.getOrDefault(candidate, 0L) > storageLastUpdatedMs.getOrDefault(current, 0L);
    }

    /** 只影响自动开箱。本次跳过的坐标仍可手动打开、绑定或在环境改变后重新核对。 */
    public boolean skipChestInspection(World world, BlockPos3 pos) {
        if (world == null || WorldStation.isZeroWalkVirtualStorage(pos)) return false;
        if (loadedStorageChunk(world, pos.x, pos.y, pos.z) == null) return true;
        var tile = world.getTileEntity(pos.x, pos.y, pos.z);
        if (tile != null && StorageTilePolicy.excluded(tile.getClass().getName())
                || GtMachineInspector.transitHopper(world, pos, tile)) return true;
        Block block = world.getBlock(pos.x, pos.y, pos.z);
        if (block == null || block != Blocks.chest && block != Blocks.trapped_chest) return false;
        StorageAccessConfig access = StorageAccessConfig.get();
        BlockPos3 partner = access.chestPartner(pos);
        if (blockedLid(world, pos) || partner != null && blockedLid(world, partner)) return true;
        // 1.7.10 的箱子没有生成来源字段。用刷怪笼和地牢地板识别可能的战利品单箱，本队领地内也要检查。
        if (partner != null || block != Blocks.chest || pos.y < 1) return false;
        Block floor = world.getBlock(pos.x, pos.y - 1, pos.z);
        if (floor != Blocks.mossy_cobblestone && floor != Blocks.cobblestone) return false;
        StorageObservation state = observations.get(pos);
        if (state != null && state.source() == Source.WINDOW || access.isInStorageWhitelist(pos)
                || access.hasRestrictedOutput(pos) || access.inDesignatedStorageArea(pos)
                || world.getTileEntity(pos.x, pos.y, pos.z) instanceof IInventory inv && inv.hasCustomInventoryName())
            return false;
        for (int x = pos.x - 3; x <= pos.x + 3; x++) {
            for (int z = pos.z - 3; z <= pos.z + 3; z++) {
                if (loadedStorageChunk(world, x, pos.y, z) != null && world.getBlock(x, pos.y, z) == Blocks.mob_spawner
                        && (floor == Blocks.mossy_cobblestone || world.getBlock(x, pos.y - 1, z) == Blocks.mossy_cobblestone))
                    return true;
            }
        }
        return false;
    }

    private static boolean blockedLid(World world, BlockPos3 pos) {
        return pos.y < 255 && (loadedStorageChunk(world, pos.x, pos.y + 1, pos.z) == null
                || world.isSideSolid(pos.x, pos.y + 1, pos.z, net.minecraftforge.common.util.ForgeDirection.DOWN));
    }

    /** 仅用于显式巡查。保留已缓存的历史库存，不影响常规自动化的选料与选路。 */
    public boolean needsStorageInspection(BlockPos3 pos) {
        if (!hasCachedStorage(pos) || storageConflicts.contains(pos)) return true;
        if (WorldStation.isVirtualBackpackPos(pos)) return false;
        if (AE2_WIRELESS_POS.equals(pos) || storageFreeSlots.getOrDefault(pos, -1) == 9999) return true;
        StorageObservation state = observations.get(pos);
        return state == null || state.needsInspection(storageLastUpdatedMs.getOrDefault(pos, 0L), System.currentTimeMillis());
    }

    public List<WorldStation> getUncachedStorageStations(World world, BlockPos3 origin) {
        BlockPos3 feet = origin != null ? origin : currentPlayerFeet();
        List<WorldStation> out = inspectionTargets(world, feet, false).targets();
        return feet != null && out.size() > 1 ? ChestIndexAction.Routing.sortNearestNeighborStations(out, feet, null) : out;
    }

    /** 选料时仍枚举所有允许使用的来源，包括刚确认的库存。 */
    public List<WorldStation> inspectionStations(World world, BlockPos3 feet) {
        return inspectionTargets(world, feet, true).targets();
    }

    public record StorageInspection(List<WorldStation> targets, List<WorldStation> current) {
        public boolean hasSyncedStorage() { return !current.isEmpty(); }
    }

    public StorageInspection planStorageInspection(World world, BlockPos3 feet) {
        return inspectionTargets(world, feet, false);
    }

    private StorageInspection inspectionTargets(World world, BlockPos3 feet, boolean refreshPhysical) {
        List<WorldStation> out = new ArrayList<>();
        List<WorldStation> current = new ArrayList<>();
        Set<BlockPos3> seen = new HashSet<>();
        StorageAccessConfig access = StorageAccessConfig.get();
        for (WorldStation s : allDiscoveredStations.values()) {
            if (s.type != StationType.STORAGE || seen.contains(s.pos) || !access.inStorageRange(s.pos, feet)
                    || !access.isStorageReadable(s.pos, feet)) continue;
            BlockPos3 partner = access.chestPartner(s.pos);
            if (partner != null && !access.isStorageReadable(partner, feet)) continue;
            // 排序和统计之前去掉本次不能开的箱子，实际到访时还会重新检查。
            if (skipChestInspection(world, s.pos)) continue;
            if (!refreshPhysical && !needsStorageInspection(s.pos)) current.add(s);
            else out.add(s);
            if (partner != null) seen.add(partner);
        }
        return new StorageInspection(out, current);
    }

    public List<WorldStation> getStations() {
        return collectEffectiveStations(currentPlayerFeet());
    }

    public List<WorldStation> getStationsSortedByDistance(BlockPos3 origin) {
        List<WorldStation> list = collectEffectiveStations(origin != null ? origin : currentPlayerFeet());
        list.sort(Comparator.comparingDouble(s -> effectiveStorageDistSq(s.pos, origin)));
        return list;
    }

    /** 工作区和规划器共用主线程补扫，处理服务器稍后同步的主机和仓室。 */
    public void refreshSyncedMachines(World world, BlockPos3 feet) {
        refreshSyncedMachines(world, feet, false);
    }

    private void refreshSyncedMachines(World world, BlockPos3 feet, boolean planning) {
        if (world == null || feet == null || world.provider == null || world.provider.dimensionId != lastDimension) return;
        boolean due = !ClientWarmupManager.get().isStationScanPending()
                && (lastMachineCheckNanos == 0 || System.nanoTime() - lastMachineCheckNanos >= 1_000_000_000L);
        // 加载列表不包含刚卸载或已拆除的主机。按旧坐标核对，避免保留拆改前的仓室、供电或炉温。
        if (due || planning) {
            var furnaces = allDiscoveredStations.values().stream().filter(st -> st.blast != null).toList();
            for (var furnace : furnaces) reinspectMachine(world, furnace.pos, feet);
        }
        if (due) refreshLoadedMachines(world, feet, true);
    }

    /** 给合成树估算设备。不写回 stations，执行前仍用当前连接的真实站点重新规划。 */
    public List<WorldStation> previewStations(World world, BlockPos3 feet) {
        List<WorldStation> live = getPlanningStations(world, feet);
        var estimate = ServerUtilitiesClaims.previewArea();
        if (estimate == null) return live;
        var seen = new HashSet<BlockPos3>();
        for (WorldStation station : live) seen.add(station.pos);
        var rules = StorageAccessConfig.get();
        for (var old : ServerUtilitiesClaims.previewDevices()) {
            if (seen.contains(old.pos)) continue;
            if (old.type == StationType.STORAGE) {
                if (!rules.previewReadable(old.pos, feet, null, estimate)) continue;
                WorldStation crafting = old.craftingView();
                if (crafting != null) live.add(crafting);
            } else if (rules.previewMachine(old.pos, feet, estimate)) live.add(old);
        }
        return live;
    }

    /** 主线程创建合成快照时剔除已卸载、失效或放不出一桶水的旧记录。 */
    public List<WorldStation> getPlanningStations(World world, BlockPos3 feet) {
        refreshSyncedMachines(world, feet, true);
        Minecraft mc = world == null ? null : Minecraft.getMinecraft();
        if (mc != null && mc.theWorld == world) {
            refreshWireless(mc.thePlayer, feet);
            portableGrids = BackpackStorageBridge.portableGrids(mc.thePlayer);
        }
        List<WorldStation> snapshot = getStationsSortedByDistance(feet);
        if (world == null || feet == null) return snapshot;
        for (java.util.ListIterator<WorldStation> it = snapshot.listIterator(); it.hasNext();) {
            WorldStation station = it.next();
            if (station.type == StationType.TIC_SMELTERY) {
                // 先取站点、再合计库存的调用也必须看到同一座炉子的当前余量。
                it.set(refreshSmelteryStock(world, station));
                continue;
            }
            if (station.type == StationType.TIC_CASTING_TABLE) {
                // 玩家可以在两次扫描之间换模。每次下单在客户端线程读取，不把模具并入公共库存。
                BlockPos3 p = station.pos;
                TileEntity tile = world.blockExists(p.x, p.y, p.z) ? world.getTileEntity(p.x, p.y, p.z) : null;
                if (tile == null || tile.isInvalid() || !tile.getClass().getName().endsWith("CastingTableLogic")) it.remove();
                else it.set(withTableCast(station, tile));
                continue;
            }
            if (station.type == StationType.GT_MULTIBLOCK && (!GtMachineInspector.bindingLive(world, station.pos)
                    || Boolean.FALSE.equals(GtMachineInspector.confirmedStructure(world, station.pos,
                            System.nanoTime() - 5_000_000_000L)))) {
                it.remove();
                continue;
            }
            if (!station.supportsMachine("gtnhrts:water_source", 0)
                    || station.type == StationType.PRODUCTION_LINE) continue;
            if (availableWaterBuckets(world, station, feet, java.util.Collections.emptySet(), null) >= 0) continue;
            if (station.type == StationType.STORAGE) {
                it.set(station.withoutWaterSource());
            } else {
                it.remove();
            }
        }
        return snapshot;
    }

    private static WorldStation withTableCast(WorldStation table, TileEntity tile) {
        ItemStack stack = tile instanceof IInventory inv && inv.getSizeInventory() > 0 ? inv.getStackInSlot(0) : null;
        ItemKey cast = stack == null || stack.stackSize <= 0 ? null : ItemKeyAdapter.fromStack(stack);
        return table.withSetup(cast == null ? ProductionLine.Setup.AUTO
                : new ProductionLine.Setup(List.of(cast), List.of(), -1));
    }

    private static WorldStation wirelessStorage(net.minecraft.entity.player.EntityPlayer player) {
        return wirelessStorage(UnifiedStorageBridge.findLinkedWirelessTerminalStack(player));
    }

    private static WorldStation wirelessStorage(ItemStack terminal) {
        boolean crafting = UnifiedStorageBridge.isWirelessCraftingTerminal(terminal);
        return WorldStation.aeTerminal(AE2_WIRELESS_POS, crafting
                ? RtsI18n.zhEn("AE2 无线合成终端", "AE2 Wireless Crafting Terminal")
                : RtsI18n.zhEn("AE2 无线终端", "AE2 Wireless Terminal"), crafting);
    }

    /** A terminal can be equipped after the last scan, including on a network with no cached items. */
    public void refreshWireless(net.minecraft.entity.player.EntityPlayer player, BlockPos3 feet) {
        if (player == null) return;
        ItemStack terminal = UnifiedStorageBridge.findLinkedWirelessTerminalStack(player);
        checkWirelessLink(UnifiedStorageBridge.wirelessLinkIdentity(terminal));
        if (terminal != null) {
            registerScannedTile(wirelessStorage(terminal), null, feet);
            return;
        }
        stations.remove(AE2_WIRELESS_POS);
        allDiscoveredStations.remove(AE2_WIRELESS_POS);
        invalidateStorageSnapshot(AE2_WIRELESS_POS);
    }

    /** The coordinate is not a network identity. Compare the binding before publishing restored counts. */
    void checkWirelessLink(Object selected) {
        if (Objects.equals(wirelessLink, selected)) return;
        wirelessLink = selected;
        invalidateStorageSnapshot(AE2_WIRELESS_POS);
        stations.remove(AE2_WIRELESS_POS);
        allDiscoveredStations.remove(AE2_WIRELESS_POS);
        if (networks.attach(UnifiedStorageBridge.wirelessCacheTag(selected), storageContents, storageFreeSlots,
                storageLastUpdatedMs, observations)) bumpStorageRevision();
    }

    public void invalidateAe2Snapshot(BlockPos3 pos) {
        if (pos == null) return;
        if (AE2_WIRELESS_POS.equals(pos) || storageFreeSlots.getOrDefault(pos, -1) == 9999) {
            invalidateStorageSnapshot(pos);
        }
    }

    public Map<ItemKey, Long> ae2Fluids(BlockPos3 pos) {
        return ae2Fluids.getOrDefault(pos, Map.of());
    }

    /** 取料在途只扣本次可能转出的物品和随附流体。完整的新清单到达时一次替换。 */
    public void reserveAe2Withdrawal(BlockPos3 pos, ItemStack stack, int amount) {
        var debit = new LinkedHashMap<ItemKey, Integer>();
        addStackAndContainedFluid(debit, stack, amount);
        reserveAe2(pos, debit, false);
    }

    public void reserveAe2Withdrawal(BlockPos3 pos, Map<ItemKey, Integer> items) {
        reserveAe2(pos, items, false);
    }

    public void reserveAe2Fluid(BlockPos3 pos, ItemKey fluid, int amount) {
        if (fluid != null && fluid.isFluid() && amount > 0) reserveAe2(pos, Map.of(fluid, amount), true);
    }

    void reserveAe2(BlockPos3 pos, Map<ItemKey, Integer> debit, boolean nativeFluid) {
        if (pos == null || debit.isEmpty() || storageFreeSlots.getOrDefault(pos, -1) != 9999) return;
        var stock = storageContents.get(pos);
        if (stock == null) return;
        Object grid = observedAe2Grids.get(pos);
        var remaining = new LinkedHashMap<>(stock);
        var fluids = new LinkedHashMap<>(ae2Fluids(pos));
        var partial = new LinkedHashMap<>(partialCells.getOrDefault(pos, Map.of()));
        for (var row : debit.entrySet()) {
            var key = row.getKey();
            int amount = row.getValue();
            if (amount <= 0) continue;
            // 工具耐久与存量同时变化。无法分辨的是哪一把时，等回包再提供该工具。
            remaining.computeIfPresent(key, (k, n) -> n <= amount || key.remainingCraftUses >= 0 ? null : n - amount);
            partial.remove(key);
            if (nativeFluid) fluids.computeIfPresent(key, (k, n) -> n <= amount ? null : n - amount);
        }
        for (BlockPos3 peer : storageContents.keySet()) {
            if (!pos.equals(peer) && (grid == null || observedAe2Grids.get(peer) != grid)) continue;
            storageContents.put(peer, remaining);
            ae2Fluids.put(peer, fluids);
            if (partial.isEmpty()) partialCells.remove(peer);
            else partialCells.put(peer, partial);
        }
        cacheDirty = true;
        bumpStorageRevision();
    }

    /** An uncertain transfer must not bring back an older view through a proven alias. */
    public void invalidateAe2Transfer(BlockPos3 pos) {
        Object grid = observedAe2Grids.get(pos);
        if (grid != null) {
            for (var peer : new ArrayList<>(observedAe2Grids.keySet())) {
                if (observedAe2Grids.get(peer) == grid) invalidateAe2Snapshot(peer);
            }
        }
        invalidateAe2Snapshot(pos);
    }

    private List<WorldStation> collectEffectiveStations(BlockPos3 feet) {
        List<WorldStation> result = new ArrayList<>(stations.size());
        visitEffectiveStations(feet, result);
        return result;
    }

    /** 站点缓存保存发现结果。查看、统计和规划均按实时权限筛选，不能靠管理列表绕过保护。 */
    public int getEffectiveDeviceCount() {
        return visitEffectiveStations(currentPlayerFeet(), null, false);
    }

    private int visitEffectiveStations(BlockPos3 feet, List<WorldStation> result) {
        return visitEffectiveStations(feet, result, true);
    }

    private int visitEffectiveStations(BlockPos3 feet, List<WorldStation> result, boolean includeTerrain) {
        StorageAccessConfig access = StorageAccessConfig.get();
        int count = 0;
        for (WorldStation station : stations.values()) {
            if (includeTerrain || !station.naturalWater) count += addPermittedViews(access, station, feet, result);
        }
        for (Map.Entry<BlockPos3, WorldStation> entry : allDiscoveredStations.entrySet()) {
            if (!stations.containsKey(entry.getKey()) && (includeTerrain || !entry.getValue().naturalWater))
                count += addPermittedViews(access, entry.getValue(), feet, result);
        }
        for (var portable : portableGrids) count += addPermittedViews(access, portable, feet, result);
        // 产线和实体输出箱可以是同一坐标。虚拟站点只供规划，不覆盖真实箱子，也不跨重划保留。
        var candidates = ProductionLineRecipeBridge.activeLines();
        candidates.removeIf(line -> !access.inLineRange(line, feet));
        List<WorldStation> lines = ProductionLineRecipeBridge.buildVirtualLineStations(candidates);
        if (result != null) result.addAll(lines);
        return count + lines.size();
    }

    private static int addPermittedViews(StorageAccessConfig access, WorldStation station,
                                         BlockPos3 feet, List<WorldStation> result) {
        if (!access.isPublicStationPermitted(station, feet)) return 0;
        if (result != null) result.add(withLineSetup(station));
        WorldStation grid = station.craftingView();
        if (grid == null || !access.isPublicStationPermitted(grid, feet)) return 1;
        if (result != null) result.add(grid);
        return 2;
    }

    private static WorldStation withLineSetup(WorldStation station) {
        var line = station.type == StationType.GT_SINGLEBLOCK || station.type == StationType.GT_MULTIBLOCK
                || station.type == StationType.VANILLA_FURNACE ? ProductionLineStore.get().machineLine(station.pos) : null;
        return line == null ? station : station.withMachineLine(line);
    }

    /** 只读客户端已经加载的实体，不遍历白名单框中的空气，也不向服务器请求区块。 */
    private void refreshLoadedMachines(World world, BlockPos3 feet, boolean afterScan) {
        if (world.provider == null || world.provider.dimensionId != lastDimension) return;
        lastMachineCheckNanos = System.nanoTime();
        StorageAccessConfig access = StorageAccessConfig.get();
        WorkChunks range = access.workChunks();
        List<TileEntity> controllers = new ArrayList<>();
        for (TileEntity te : loadedGtTiles(world, feet)) {
            int id = GtMachineInspector.processMachineId(te);
            if (id < 0) continue;
            BlockPos3 pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
            WorldStation current = allDiscoveredStations.get(pos);
            if (afterScan && current != null && current.blast != null) continue;
            if ((!requiresMachineCheck(current, id) && (afterScan || current.type != StationType.GT_MULTIBLOCK))
                    || !range.contains(feet, pos)
                    || !world.blockExists(pos.x, pos.y, pos.z) || world.getTileEntity(pos.x, pos.y, pos.z) != te) continue;
            if (GtMachineInspector.isProcessController(te) && !GtMachineInspector.isBlastController(te)) {
                controllers.add(te);
                continue;
            }
            refreshMachine(world, te, pos, feet, afterScan);
        }
        // 不完整的结构也可能长期留在区块里。周期补扫轮流检查，不能每秒对整座基地重跑结构搜索。
        if (controllers.isEmpty()) return;
        int count = afterScan ? Math.min(2, controllers.size()) : controllers.size();
        for (int i = 0; i < count; i++) {
            TileEntity te = controllers.get((controllerCursor + i) % controllers.size());
            refreshMachine(world, te, new BlockPos3(te.xCoord, te.yCoord, te.zCoord), feet, afterScan);
        }
        controllerCursor = (controllerCursor + count) % controllers.size();
    }

    /** 未通过整机识别的高炉只作诊断，不能写入可用站点。 */
    public BlockPos3 pendingBlastController(World world, BlockPos3 feet) {
        if (world == null || feet == null || world.provider == null || world.provider.dimensionId != lastDimension) return null;
        BlockPos3 nearest = null;
        for (TileEntity te : loadedGtTiles(world, feet)) {
            if (!GtMachineInspector.isBlastController(te)) continue;
            BlockPos3 pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
            double distance = pos.distSq(feet);
            if ((nearest == null || distance < nearest.distSq(feet))
                    && world.blockExists(pos.x, pos.y, pos.z) && world.getTileEntity(pos.x, pos.y, pos.z) == te) {
                nearest = pos;
            }
        }
        return nearest;
    }

    static boolean requiresMachineCheck(WorldStation current, int id) {
        if (current == null || current.metaTileId != id || current.blast != null) return true;
        if (current.type == StationType.GT_SINGLEBLOCK) return false;
        if (current.type != StationType.GT_MULTIBLOCK) return true;
        // 工业高炉最先同步的可能只有气体仓，等物品总线同步后再核对主机能力。
        return current.matchesGtMap("gt.recipe.blastfurnace")
                && (current.inputBuses.isEmpty() || current.outputBuses.isEmpty()
                || current.inputHatches.isEmpty() || current.tier < 3);
    }

    public void refreshController(World world, BlockPos3 pos, BlockPos3 feet) {
        reinspectMachine(world, pos, feet);
    }

    /** 点选和重扫共用。只刷新本坐标，既不改白名单也不把未加载的旧记录当成真机。 */
    public WorldStation reinspectMachine(World world, BlockPos3 pos, BlockPos3 feet) {
        if (world == null || feet == null || pos == null || world.provider == null
                || world.provider.dimensionId != lastDimension) return null;
        boolean loaded = world.blockExists(pos.x, pos.y, pos.z);
        TileEntity tile = loaded ? world.getTileEntity(pos.x, pos.y, pos.z) : null;
        var previous = discoveredAt(pos);
        if (previous != null && previous.blast != null && (!loaded || tile == null || tile.isInvalid()
                || GtMachineInspector.isPendingMachine(tile))) {
            if (!loaded || GtMachineInspector.isMachineBlock(world, pos)) {
                var pending = BlastFurnaceScan.unavailable(previous, loaded
                        ? BlastFurnaceScan.Issue.UNSYNCED : BlastFurnaceScan.Issue.UNLOADED);
                return updateMachine(pending, tile, pos, feet, true);
            }
        }
        if (tile == null || tile.isInvalid()) return updateMachine(null, tile, pos, feet, true);
        if (!StorageAccessConfig.get().inMachineRange(pos, feet)) {
            if (previous != null && previous.blast != null)
                return updateMachine(BlastFurnaceScan.unavailable(previous, BlastFurnaceScan.Issue.OUT_OF_RANGE),
                        tile, pos, feet, true);
            return null;
        }
        return refreshMachine(world, tile, pos, feet, true);
    }

    private WorldStation refreshMachine(World world, TileEntity te, BlockPos3 pos, BlockPos3 feet, boolean afterScan) {
        WorldStation machine = te instanceof TileEntityFurnace ? WorldStation.vanillaFurnace(pos)
                : EnderIoMachine.inspect(pos, te);
        if (machine == null) machine = GtMachineInspector.inspectTileEntity(world, te, pos);
        return updateMachine(machine, te, pos, feet, afterScan);
    }

    WorldStation updateMachine(WorldStation machine, TileEntity te, BlockPos3 pos, BlockPos3 feet, boolean afterScan) {
        WorldStation previous = discoveredAt(pos);
        if (machine == null) {
            if (previous != null && (previous.type == StationType.GT_MULTIBLOCK
                    || previous.type == StationType.GT_SINGLEBLOCK || previous.type == StationType.VANILLA_FURNACE
                    || previous.type == StationType.ENDER_IO)) {
                allDiscoveredStations.remove(pos);
                stations.remove(pos);
                bumpStorageRevision();
            }
            return null;
        }
        if (afterScan && (machine.isBronzeSteam() || machine.isHighPressureSteam())
                && GtMachineInspector.isSteamMachineUnderpowered(machine, lastPowerBudget)) {
            machine = machine.withExtraTag("gt:underpowered");
        }
        if (afterScan && previous != null) {
            if (previous.insideCleanroom && previous.metaTileId == machine.metaTileId) machine = machine.withCleanroom(true);
            if (previous.planningProperties().equals(machine.planningProperties())) return previous;
        }
        registerScannedTile(machine, te, feet);
        if (afterScan) bumpStorageRevision();
        return machine;
    }

    void registerScannedTile(WorldStation station, TileEntity te, BlockPos3 feet) {
        if (station.type != StationType.STORAGE && storageContents.containsKey(station.pos)) {
            // 此坐标原来是箱子。不能继续把旧库存算进合成，或让旧仓储快照覆盖新机型。
            forgetRemovedStation(station.pos);
        }
        allDiscoveredStations.put(station.pos, station);
        if (station.type == StationType.STORAGE && te != null) {
            tryImportClientSyncedStorageTile(station.pos, te);
        }
        if (StorageAccessConfig.get().isPublicStationPermitted(station, feet)) {
            stations.put(station.pos, station);
            if (station.type == StationType.STORAGE && feet != null && station.pos.distSq(feet) <= 100)
                WorkshopObservations.get().checkStorage(station.pos);
            if (ItemHolderStock.requiresCoverWindow(station)) refreshHolders(station.pos, te);
        } else {
            stations.remove(station.pos);
        }
    }

    public static double effectiveStorageDistSq(BlockPos3 pos, BlockPos3 origin) {
        return WorldStation.effectiveStorageDistSq(pos, origin);
    }

    /** 只在客户端确认同一网络对象时折叠终端。未知网络不按内容或显示名合并。 */
    public Map<BlockPos3, BlockPos3> networkEntrances() {
        var representatives = new java.util.IdentityHashMap<Object, BlockPos3>();
        Map<BlockPos3, BlockPos3> groups = new LinkedHashMap<>();
        observedAe2Grids.forEach((pos, grid) -> {
            if (grid != null) groups.put(pos, representatives.computeIfAbsent(grid, ignored -> pos));
        });
        return groups;
    }

    /** 管理列表可查看受限位置，生产权限仍通过 getStationAt 核对。 */
    public WorldStation discoveredAt(BlockPos3 pos) {
        return allDiscoveredStations.getOrDefault(pos, stations.get(pos));
    }

    public WorldStation getStationAt(BlockPos3 pos) {
        if (PortableGrid.at(pos) != null) {
            for (var portable : portableGrids)
                if (portable.pos.equals(pos) && StorageAccessConfig.get().isPublicStationPermitted(portable, null))
                    return portable;
            return null;
        }
        WorldStation station = stations.get(pos);
        if (station == null) station = allDiscoveredStations.get(pos);
        return StorageAccessConfig.get().isPublicStationPermitted(station, currentPlayerFeet()) ? station : null;
    }

    /** 编辑专用端口时允许识别已被该产线隔离的箱子，不授予公共取料权限。 */
    public WorldStation inspectMachineIo(World world, BlockPos3 pos) {
        if (world == null || pos == null || !world.blockExists(pos.x, pos.y, pos.z)) return null;
        TileEntity tile = world.getTileEntity(pos.x, pos.y, pos.z);
        if (tile == null || tile.isInvalid()) return null;
        WorldStation station = classifyTileEntity(world, tile, pos);
        if (station != null && station.type == StationType.STORAGE
                && (!(tile instanceof IInventory) || UnifiedStorageBridge.isAe2TerminalOrChest(tile)
                || StorageDrawerBridge.isStorageDrawer(tile) || FunctionalDrawer.isFluidDrawer(tile)
                || UnifiedStorageBridge.isStandaloneFluidTank(tile)
                || UnifiedStorageBridge.isGtDigitalTank(tile))) return null;
        return station;
    }

    /** 断点恢复只有坐标，必须重新找到可直接操作的机器。专属产线端口不能当普通箱子清空。 */
    public WorldStation getRecoveryStation(BlockPos3 pos) {
        WorldStation station = stations.get(pos);
        if (station == null) station = allDiscoveredStations.get(pos);
        if (station == null || station.type == StationType.STORAGE || station.type == StationType.PRODUCTION_LINE
                || ProductionLineStore.get().findSingleMachineProxy(pos) != null
                || !StorageAccessConfig.get().isPublicStationPermitted(station, null)) return null;
        var line = ProductionLineStore.get().machineLine(pos);
        return line == null ? station : station.withSetup(line.setup);
    }

    public int getEffectiveStationCount() {
        return visitEffectiveStations(currentPlayerFeet(), null);
    }

    /** 统计可读的普通缓存容器。槽位扩展属于机器，不计入箱子数量。 */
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

    public boolean requiresItemHolderWindow(BlockPos3 pos) {
        WorldStation station = stations.get(pos);
        return ItemHolderStock.requiresCoverWindow(station != null ? station : allDiscoveredStations.get(pos));
    }

    private void refreshHolders(BlockPos3 pos, TileEntity tile) {
        Map<Integer, Map<ItemKey, Integer>> bySide;
        try {
            bySide = GtItemHolder.contents(tile);
        } catch (LinkageError | RuntimeException unavailable) {
            // 兼容没有槽位扩展接口的 GT 版本，不能让单块覆盖板中断整片基地的扫描。
            bySide = Collections.emptyMap();
        }
        if (itemHolders.update(pos, bySide)) bumpStorageRevision();
    }

    /** 打开覆盖板后客户端才可能收到槽位同步。单独记账，避免把机器位置写入磁盘箱子缓存。 */
    public boolean recordOpenItemHolder(Container window) {
        TileEntity tile = GtItemHolder.openMachine(window);
        if (tile == null) return false;
        BlockPos3 pos = new BlockPos3(tile.xCoord, tile.yCoord, tile.zCoord);
        if (ItemHolderStock.requiresCoverWindow(stations.get(pos))) {
            refreshHolders(pos, tile);
        } else if (!stations.containsKey(pos) && tile.getWorldObj() != null) {
            WorldStation station = classifyTileEntity(tile.getWorldObj(), tile, pos);
            if (ItemHolderStock.requiresCoverWindow(station)) registerScannedTile(station, tile, currentPlayerFeet());
        }
        return true;
    }

    public int findHolderSide(BlockPos3 pos, Map<ItemKey, Integer> wanted, Set<Integer> visited) {
        if (!ItemHolderStock.requiresCoverWindow(getStationAt(pos)) || storageContents.containsKey(pos)) return -1;
        return itemHolders.findSide(pos, wanted, visited);
    }

    private void forEachReadableHolder(BlockPos3 feet, java.util.function.BiConsumer<BlockPos3, Map<ItemKey, Integer>> visitor) {
        StorageAccessConfig access = StorageAccessConfig.get();
        itemHolders.forEach((pos, stock) -> {
            WorldStation station = stations.get(pos);
            if (!ItemHolderStock.requiresCoverWindow(station) || storageContents.containsKey(pos)
                    || !access.isPublicStationPermitted(station, feet) || !access.isStorageReadable(pos, feet)) return;
            stock.keySet().removeIf(key -> !access.isStorageReadable(pos, feet, key));
            if (!stock.isEmpty()) visitor.accept(pos, stock);
        });
    }

    /** Read-only for the duration of the callback. Recording an order must not clone a cold ME cache. */
    public void visitReadableStock(java.util.function.BiConsumer<BlockPos3, Map<ItemKey, Integer>> visitor) {
        visitReadableStorage(currentPlayerFeet(), null, Map.of(),
                (pos, items) -> visitor.accept(pos, Collections.unmodifiableMap(items)));
    }

    /** Immutable at both levels, including the empty-exclusion form of getFetchSnapshot. */
    public Map<BlockPos3, Map<ItemKey, Integer>> getStorageContentsSnapshot() {
        return getFetchSnapshot(Collections.emptyMap());
    }

    /** The terminal, order planner and fetcher consume the same physical/network projection. */
    public Map<BlockPos3, Map<ItemKey, Integer>> getFetchSnapshot(Map<ItemKey, Set<BlockPos3>> exhausted) {
        BlockPos3 feet = currentPlayerFeet();
        if (exhausted == null || exhausted.isEmpty()) {
            return fetchCache.snapshot(storageRevision, StorageAccessConfig.get().getRevision(), feet,
                    visitor -> visitReadableStorage(feet, null, Map.of(), visitor));
        }
        // Exclusions can change which terminal represents a network. Never filter the cached winner.
        Map<BlockPos3, Map<ItemKey, Integer>> copy = new LinkedHashMap<>();
        visitReadableStorage(feet, null, exhausted, (pos, items) -> copy.put(pos, new LinkedHashMap<>(items)));
        return copy;
    }

    private void visitReadableStorage(BlockPos3 feet, WorkChunks estimate, Map<ItemKey, Set<BlockPos3>> exhausted,
                                      java.util.function.BiConsumer<BlockPos3, Map<ItemKey, Integer>> visitor) {
        var access = StorageAccessConfig.get();
        var terminals = new ArrayList<Ae2MirrorPolicy.View>();
        var ender = new ArrayList<Ae2MirrorPolicy.View>();
        var frequencies = new HashMap<String, Object>();
        var restricted = new HashSet<BlockPos3>();
        for (var e : storageContents.entrySet()) {
            BlockPos3 pos = e.getKey();
            if (!access.previewReadable(pos, feet, null, estimate)) continue;
            boolean filter = access.hasRestrictedOutput(pos);
            StorageObservation observation = observations.get(pos);
            if (observation != null && FunctionalDrawer.shared(observation.tile())) {
                Object group = frequencies.computeIfAbsent(observation.tile(), ignored -> new Object());
                ender.add(new Ae2MirrorPolicy.View(pos, group, storageLastUpdatedMs.getOrDefault(pos, 0L), e.getValue()));
            } else if (storageFreeSlots.getOrDefault(pos, -1) == 9999) {
                if (filter) restricted.add(pos);
                terminals.add(new Ae2MirrorPolicy.View(pos, observedAe2Grids.get(pos),
                        storageLastUpdatedMs.getOrDefault(pos, 0L), e.getValue()));
            } else if (filter) {
                var visible = new LinkedHashMap<>(e.getValue());
                visible.keySet().removeIf(k -> !access.previewReadable(pos, feet, k, estimate));
                visitor.accept(pos, visible);
            } else {
                visitor.accept(pos, e.getValue());
            }
        }
        // One physical Ender inventory per frequency. An exhausted access point can still have a reachable peer.
        if (!ender.isEmpty()) Ae2MirrorPolicy.select(ender, exhausted == null ? Map.of() : exhausted,
                (p,k) -> access.previewReadable(p, feet, k, estimate)).forEach(visitor);
        if (terminals.size() == 1 && restricted.isEmpty() && (exhausted == null || exhausted.isEmpty())) {
            var only = terminals.get(0);
            visitor.accept(only.pos(), only.items());
        } else if (!terminals.isEmpty()) {
            Ae2MirrorPolicy.select(terminals, exhausted == null ? Map.of() : exhausted,
                    (p,k) -> !restricted.contains(p) || access.previewReadable(p, feet, k, estimate)).forEach(visitor);
        }
        forEachReadableHolder(feet, visitor);
    }

    /** 查询仓室时世界可能顺带清除失效的方块实体。先复制本区块的引用，避免扫描中修改正在遍历的表。 */
    @SuppressWarnings("unchecked")
    private static List<TileEntity> tileSnapshot(Chunk chunk) {
        if (chunk.chunkTileEntityMap == null || chunk.chunkTileEntityMap.isEmpty()) return List.of();
        return new ArrayList<>(chunk.chunkTileEntityMap.values());
    }

    /** GT 客户端的控制器和仓室可能不在世界的 tick 列表里。只取工作范围内已加载区块的快照。 */
    static List<TileEntity> loadedGtTiles(World world, BlockPos3 feet) {
        if (world == null || feet == null) return List.of();
        var range = StorageAccessConfig.get().workChunks();
        var result = new ArrayList<TileEntity>();
        for (var cell : range.cells(feet)) {
            var chunk = loadedStorageChunk(world, cell.blockX(), feet.y, cell.blockZ());
            if (chunk == null) continue;
            for (var te : tileSnapshot(chunk)) {
                if (GtMachineInspector.isGregTechTileEntity(te) && !te.isInvalid() && te.getWorldObj() == world
                        && (te.xCoord >> 4) == cell.x() && (te.zCoord >> 4) == cell.z()) result.add(te);
            }
        }
        return result;
    }

    private WorkChunks prepareScan(Minecraft mc, World world, BlockPos3 feet, String worldKey, int dim) {
        ensureAccessLoaded(worldKey, dim);
        WorkChunks range = StorageAccessConfig.get().workChunks();
        if (dim != lastDimension || !worldKey.equals(lastWorldKey)) {
            flushStorageCacheIfNeeded(true);
            clear();
            loadWorldStorageAndRoutes(mc, worldKey, dim);
        } else {
            // 纯方块工作站只重新扫工作中心上下 10 格，保留更高或更低、原坐标仍有效的记录。
            List<WorldStation> preservedNonTe = new ArrayList<>();
            for (WorldStation existing : allDiscoveredStations.values()) {
                if (existing == null || WorldStation.isZeroWalkVirtualStorage(existing.pos)) continue;
                if (existing.type != StationType.CRAFTING_STATION
                        && existing.type != StationType.CAULDRON
                        && existing.type != StationType.WATER_SOURCE) {
                    continue;
                }
                BlockPos3 p = existing.pos;
                if (range.contains(feet, p) && loadedStorageChunk(world, p.x, p.y, p.z) != null) {
                    Block blk = world.getBlock(p.x, p.y, p.z);
                    boolean stillValid = (existing.type == StationType.CRAFTING_STATION
                            && (blk == Blocks.crafting_table || blk instanceof BlockWorkbench))
                            || (existing.type == StationType.CAULDRON && blk == Blocks.cauldron)
                            || (existing.type == StationType.WATER_SOURCE && existing.naturalWater == (blk == Blocks.water)
                                    && isAccessibleWaterTankOrSource(world, blk, p.x, p.y, p.z, feet));
                    if (stillValid) {
                        preservedNonTe.add(existing);
                    }
                }
            }
            // 只刷新本次覆盖且已加载的区块，保留其余基地的历史记录。
            stations.keySet().removeIf(p -> !WorldStation.isZeroWalkVirtualStorage(p) && range.contains(feet, p)
                    && loadedStorageChunk(world, p.x, p.y, p.z) != null);
            allDiscoveredStations.keySet().removeIf(p -> !WorldStation.isZeroWalkVirtualStorage(p) && range.contains(feet, p)
                    && loadedStorageChunk(world, p.x, p.y, p.z) != null);
            for (WorldStation kept : preservedNonTe) {
                allDiscoveredStations.putIfAbsent(kept.pos, kept);
                if (StorageAccessConfig.get().isStationPermitted(kept.pos, feet)) {
                    stations.putIfAbsent(kept.pos, kept);
                }
            }
        }
        return range;
    }

    /** 同步盘点和分帧预热共用同一个区块边界和登记入口。 */
    private void scanChunk(World world, BlockPos3 feet, int cx, int cz, List<int[]> cleanroomBoxes) {
        Chunk chunk = loadedStorageChunk(world, cx << 4, feet.y, cz << 4);
        if (chunk == null) return;
        for (TileEntity te : tileSnapshot(chunk)) {
            if (te == null || te.isInvalid() || (te.xCoord >> 4) != cx || (te.zCoord >> 4) != cz) continue;
            BlockPos3 pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
            int[] box = GtMachineInspector.inspectCleanroomBounds(world, te, pos);
            if (box != null) {
                cleanroomBoxes.add(box);
                continue;
            }
            WorldStation station = classifyTileEntity(world, te, pos);
            if (station == null || station.type == StationType.RAILCRAFT_COKE_OVEN && containsTelemetryStation(station)) continue;
            registerScannedTile(station, te, feet);
        }
    }

    private void scanColumn(World world, BlockPos3 feet, WorkChunks.Cell cell, int column, int minY, int maxY) {
        int x = cell.blockX() + (column >> 4);
        int z = cell.blockZ() + (column & 15);
        for (int y = minY; y <= maxY; y++) {
            Block block = world.getBlock(x, y, z);
            if (block == Blocks.chest || block == Blocks.trapped_chest) {
                // 区块已同步但尚未渲染时，原版箱子的实体可能要到第一次读取方块才创建。
                BlockPos3 pos = new BlockPos3(x, y, z);
                if (allDiscoveredStations.containsKey(pos)) continue;
                TileEntity tile = world.getTileEntity(x, y, z);
                if (tile == null || tile.isInvalid()) continue;
                WorldStation station = classifyTileEntity(world, tile, pos);
                if (station != null) registerScannedTile(station, tile, feet);
            } else if (block == Blocks.crafting_table || block instanceof BlockWorkbench) {
                BlockPos3 pos = new BlockPos3(x, y, z);
                WorldStation craftSt = WorldStation.craftingStation(pos,
                        RtsI18n.tr("gtnhrts.station.crafting_table", "Crafting Table"));
                allDiscoveredStations.putIfAbsent(pos, craftSt);
                if (StorageAccessConfig.get().isStationPermitted(pos, feet)) {
                    stations.putIfAbsent(pos, craftSt);
                }
            } else if (block == Blocks.cauldron) {
                BlockPos3 pos = new BlockPos3(x, y, z);
                WorldStation cauldronSt = WorldStation.cauldron(pos);
                allDiscoveredStations.putIfAbsent(pos, cauldronSt);
                if (StorageAccessConfig.get().isStationPermitted(pos, feet)) {
                    stations.putIfAbsent(pos, cauldronSt);
                }
            } else if (isAccessibleWaterTankOrSource(world, block, x, y, z, feet)) {
                BlockPos3 pos = new BlockPos3(x, y, z);
                WorldStation ws = waterStation(world, block, pos);
                allDiscoveredStations.putIfAbsent(pos, ws);
                if (StorageAccessConfig.get().isStationPermitted(pos, feet)) {
                    stations.putIfAbsent(pos, ws);
                }
            }
        }
    }

    /**
     * 扫描玩家周围已加载区块中的机器、工作台与存储容器。
     * 在受支持时自动请求零开箱服务端存储同步，并导入所有客户端已同步容器的数据。
     */
    public int scanAroundPlayer() {
        Minecraft mc = Minecraft.getMinecraft();
        EntityPlayerSP player = mc.thePlayer;
        World world = mc.theWorld;
        if (player == null || world == null) return 0;

        int dim = world.provider != null ? world.provider.dimensionId : 0;
        String worldKey = StorageCacheStore.resolveCurrentWorldKey(mc);
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(player);
        WorkChunks range = prepareScan(mc, world, feet, worldKey, dim);
        var cells = range.cells(feet);

        // 虚拟 AE2 无线终端站点（寻路距离为 0，在多人服务器任意位置均可原地访问！）（#75）
        refreshWireless(player, feet);

        // 虚拟随身携带与穿戴背包（冒险背包、林业背包、金袋子、匠魂背包、Eydamos、末影袋、潜影盒等）（Bug #14）
        refreshVirtualCarriedBackpacks(player);

        // 1. 快速遍历已加载区块中的 TileEntity（GT 单方块/多方块/超净间、熔炉、匠魂工作站、各类箱子）
        List<int[]> cleanroomBoxes = new ArrayList<>();
        for (var cell : cells) scanChunk(world, feet, cell.x(), cell.z(), cleanroomBoxes);

        refreshLoadedMachines(world, feet, false);
        // 为位于已发现超净间包围盒内部的机器打上超净间标记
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

        // 电力与蒸汽功率预算守卫：标记那些持续蒸汽需求（L/t）超出当前已安装锅炉总产能的蒸汽机器，
        // 防止 ProductionPlanner 将任务派发给供气不足的机器而导致断气死循环重启！
        lastPowerBudget = GtMachineInspector.inspectPowerBudget(world, feet, range);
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

        // 2. 方块扫描：发现无 TileEntity 的原版工作台、炼药锅以及可交互的无限水源/蓄水池
        int y = range.center(feet).y;
        int minY = Math.max(1, y - 10), maxY = Math.min(254, y + 10);
        for (var cell : cells) {
            if (loadedStorageChunk(world, cell.blockX(), minY, cell.blockZ()) == null) continue;
            for (int column = 0; column < 256; column++) scanColumn(world, feet, cell, column, minY, maxY);
        }

        reconcileStorageSnapshots(world, feet, range);
        importHoloInventoryCache(dim);

        flushStorageCacheIfNeeded(false);
        bumpStorageRevision();
        recordStationScan(feet, range);
        return getEffectiveStationCount();
    }

    /**
     * 创建由 {@link com.gtnhrts.client.lifecycle.ClientWarmupManager} 驱动的客户端主线程时间片初始站点扫描任务（{@code <=1.5ms/tick}），
     * 避免刚进入存档发现 200+ 台机器时产生掉帧卡顿；扫描完成后自动触发后台 Horn-SAT 可达性预热。
     */
    public ClientWarmupManager.MainThreadSliceTask createIncrementalScanTask(final Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return null;
        }
        return new ClientWarmupManager.MainThreadSliceTask() {
            private int stage = 0;
            private long startNanos;
            private int ticksSpent;
            private int dim;
            private String worldKey;
            private BlockPos3 feet;
            private WorkChunks range;
            private List<WorkChunks.Cell> cells;
            private int chunkCursor, colCursor;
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

                // 领地变化时队列里可能已有同名任务。重启当前任务，不混用新旧边界。
                if (stage != 0 && range != StorageAccessConfig.get().workChunks()) {
                    stage = chunkCursor = colCursor = 0;
                    cleanroomBoxes.clear();
                }
                if (stage == 0) {
                    startNanos = System.nanoTime();
                    dim = world.provider != null ? world.provider.dimensionId : 0;
                    worldKey = StorageCacheStore.resolveCurrentWorldKey(mc);
                    feet = InputOverrideHandler.getPlayerFeet(player);
                    range = prepareScan(mc, world, feet, worldKey, dim);
                    cells = range.cells(feet);

                    refreshWireless(player, feet);
                    refreshVirtualCarriedBackpacks(player);

                    int y = range.center(feet).y;
                    minY = Math.max(1, y - 10);
                    maxY = Math.min(254, y + 10);
                    stage = 1;
                    if (System.nanoTime() >= deadlineNanos) {
                        return false;
                    }
                }

                // 校验分片扫描中途玩家是否切换了维度
                int curDim = world.provider != null ? world.provider.dimensionId : 0;
                if (curDim != dim || !worldKey.equals(lastWorldKey) || dim != lastDimension) {
                    return true;
                }

                if (stage == 1) {
                    int processed = 0;
                    while (chunkCursor < cells.size()) {
                        var cell = cells.get(chunkCursor++);
                        scanChunk(world, feet, cell.x(), cell.z(), cleanroomBoxes);
                        processed++;
                        if (processed >= 2 && System.nanoTime() >= deadlineNanos) {
                            return false;
                        }
                    }
                    chunkCursor = 0;
                    stage = 2;
                    if (System.nanoTime() >= deadlineNanos) {
                        return false;
                    }
                }

                if (stage == 2) {
                    while (chunkCursor < cells.size()) {
                        var cell = cells.get(chunkCursor);
                        if (loadedStorageChunk(world, cell.blockX(), minY, cell.blockZ()) != null) {
                            while (colCursor < 256) {
                                scanColumn(world, feet, cell, colCursor++, minY, maxY);
                                if ((colCursor & 15) == 0 && System.nanoTime() >= deadlineNanos) return false;
                            }
                        }
                        chunkCursor++;
                        colCursor = 0;
                        if (System.nanoTime() >= deadlineNanos) return false;
                    }
                    stage = 3;
                    if (System.nanoTime() >= deadlineNanos) {
                        return false;
                    }
                }

                // 第 3 阶段：收尾汇总超净间、供能预算、HoloInventory 快照与虚拟产线，并异步预热可达性图
                refreshLoadedMachines(world, feet, false);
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

                lastPowerBudget = GtMachineInspector.inspectPowerBudget(world, feet, range);
                for (Map.Entry<BlockPos3, WorldStation> entry : new ArrayList<>(stations.entrySet())) {
                    WorldStation st = entry.getValue();
                    if (st.type == StationType.GT_SINGLEBLOCK
                            && GtMachineInspector.isSteamMachineUnderpowered(st, lastPowerBudget)) {
                        stations.put(entry.getKey(), st.withExtraTag("gt:underpowered"));
                    }
                }

                reconcileStorageSnapshots(world, feet, range);
                importHoloInventoryCache(dim);

                flushStorageCacheIfNeeded(false);
                bumpStorageRevision();

                recordStationScan(feet, range);
                long elapsedMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
                com.gtnhrts.client.lifecycle.ClientWarmupManager.logPerf("station_initial_scan", elapsedMs,
                        "stations=" + stations.size() + " storages=" + storageContents.size() + " ticks=" + ticksSpent);

                // 基于不可变快照在后台启动 Horn-SAT 可达性闭包预计算
                Map<ItemKey, Integer> stockSnap = collectAvailableStock(player);
                List<WorldStation> stationSnap = getStationsSortedByDistance(feet);
                InGameRecipeSource.get().costGraph(stationSnap);
                if (!stockSnap.isEmpty()) {
                    InGameRecipeSource.get().warmReachabilityAsync(stockSnap, stationSnap);
                }
                return true;
            }
        };
    }

    /**
     * 检查世界中指定方块的 TileEntity 是否属于可缓存的存储容器（即使 {@link #scanAroundPlayer()} 尚未运行），
     * 若尚未注册则立即将其注册为 {@link StationType#STORAGE} 存储站点。
     */
    public boolean ensureStorageRegisteredAt(World world, BlockPos3 pos) {
        if (world == null || pos == null) return false;
        if (!world.blockExists(pos.x, pos.y, pos.z)) return false;
        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        if (te == null || te.isInvalid()) return false;
        reconcileStorageTile(world, pos, te);
        if (!StorageAccessConfig.get().isStorageReadable(pos, currentPlayerFeet())) return false;
        WorldStation existing = stations.get(pos);
        if (existing != null) {
            if (existing.type == StationType.STORAGE && te != null && !te.isInvalid()
                    && StorageDrawerBridge.isClientSyncedStorage(te)
                    && !UnifiedStorageBridge.isDrawerControllerOrSlave(te)) {
                boolean changed = tryImportClientSyncedStorageTile(pos, te);
                WorldStation updated = classifyTileEntity(world, te, pos);
                if (updated != null && updated.type == StationType.STORAGE) {
                    stations.put(pos, updated);
                    allDiscoveredStations.put(pos, updated);
                }
                if (changed) bumpStorageRevision();
            }
            return existing.type == StationType.STORAGE;
        }
        WorldStation classified = classifyTileEntity(world, te, pos);
        if (classified != null && classified.type == StationType.STORAGE) {
            stations.put(pos, classified);
            allDiscoveredStations.put(pos, classified);
            if (StorageDrawerBridge.isClientSyncedStorage(te)
                    && !UnifiedStorageBridge.isDrawerControllerOrSlave(te)) {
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
        if (!force && now >= lastCacheSaveMs && now - lastCacheSaveMs < 3000L) return;
        lastCacheSaveMs = now;
        if (playerCache != null) cacheDirty = !StorageCacheStore.saveToFile(playerCache, storageContents,
                storageFreeSlots, storageLastUpdatedMs, observations, networks, locations);
    }

    private WorldStation classifyTileEntity(World world, TileEntity te, BlockPos3 pos) {
        reconcileStorageTile(world, pos, te);
        if (te != null && te.getClass() == net.minecraft.tileentity.TileEntityHopper.class)
            return GtMachineInspector.transitHopper(world, pos, te) ? null
                    : WorldStation.storage(pos, RtsI18n.zhEn("漏斗", "Hopper"));
        // 1. GregTech 超级箱/量子箱与超级缸/量子缸（第 3 项：大容量 GT 数字存储！）
        if (UnifiedStorageBridge.isGtDigitalChest(te)
                || UnifiedStorageBridge.isGtDigitalTank(te)) {
            return WorldStation.storage(pos, UnifiedStorageBridge.getGtDigitalStorageName(te));
        }

        // 1a. [FIX-069]：纯独立流体储罐（ExtraUtilities 铁桶鼓 TileEntityDrum 与 BuildCraft 储罐 TileTank）
        if (UnifiedStorageBridge.isStandaloneFluidTank(te)) {
            WorldStation storage = WorldStation.storage(pos, resolveStorageDisplayName(world, pos, null));
            net.minecraftforge.fluids.FluidStack water = UnifiedStorageBridge.readStandaloneFluidTank(te);
            if (water == null || water.getFluid() != net.minecraftforge.fluids.FluidRegistry.WATER
                    || water.amount < 1000) return storage;
            for (WaterContainer container : WaterContainer.values()) {
                ItemStack empty = ItemKeyAdapter.toStack(container.empty);
                if (TankContainerFill.check(empty, water, true, container.filled)
                        != TankContainerFill.UNAVAILABLE) {
                    storage = storage.withExtraTag("gtnhrts:water_source").withExtraTag(container.tankCapability);
                }
            }
            return storage;
        }

        // 蓄水仓有专用的灌桶界面。它和普通流体输入仓共用 GT 方块 ID。
        if (GtMachineInspector.isWaterReservoir(te)) {
            return new WorldStation(pos, StationType.WATER_SOURCE, "gtnhrts:water_source",
                    RtsI18n.zhEn("蓄水仓", "Reservoir Hatch"), 0, -1, -1);
        }

        // Recognize these inventories before the generic storage path. Ender IO also exposes upgrade/tool slots.
        WorldStation enderIo = EnderIoMachine.inspect(pos, te);
        if (enderIo != null) return enderIo;

        // 1b. GregTech 单方块与多方块机器
        WorldStation gt = GtMachineInspector.inspectTileEntity(world, te, pos);
        if (gt != null) {
            return gt;
        }

        // 2. 原版熔炉
        if (te instanceof TileEntityFurnace) {
            return WorldStation.vanillaFurnace(pos);
        }

        // 3. 匠魂工作站点（合成站、模具桌、部件加工台、工具锻造台、工具站）
        String clsName = te.getClass().getName();
        if ("micdoodle8.mods.galacticraft.core.tile.TileEntityNasaWorkbench".equals(clsName)) {
            return WorldStation.nasaT1Workbench(pos);
        }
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
            if (TinkersRecipeBridge.isValidSmeltery(te)) {
                // 首次发现有效匠魂冶炼炉时即同步读取该炉缸独立的实时熔融金属余量快照（FIX-018b）
                return WorldStation.ticSmeltery(pos, readLiveSmelteryFluidStock(te));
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
                            ? withTableCast(WorldStation.ticCastingTable(pos, smelteryPos, faucetPos), te)
                            : WorldStation.ticCastingBasin(pos, smelteryPos, faucetPos);
                }
            }
            return null;
        }

        // 3b. 流体垃圾桶（ExtraUtilities TileEntityTrashCanFluids），用于安全倾倒副产物流体单元以回收空单元
        if (clsName.contains("TrashCanFluids")) {
            return WorldStation.fluidTrash(pos, RtsI18n.tr("gtnhrts.station.fluid_trash", "Fluid Trash Can"));
        }

        // 3c. 铁路（Railcraft）焦炉（3x3x3 多方块；主控制器位于底部中心埋在地下，因此选取裸露在外的 masterY+1 砖块作为交互点！）
        if (clsName.endsWith("TileCokeOven")) {
            return inspectRailcraftCokeOven(world, te, pos);
        }

        // 4. StorageDrawers 储物抽屉（跳过抽屉控制器/从机，防止与单个抽屉重复统计库存！）
        initClientCompatReflection();
        if (UnifiedStorageBridge.isDrawerControllerOrSlave(te)) return null;
        if (FunctionalDrawer.isFluidDrawer(te))
            return WorldStation.storage(pos, RtsI18n.zhEn("流体抽屉", "Fluid Drawer"));
        if (StorageDrawerBridge.isDrawerGroup(te)) {
            String base = RtsI18n.tr("gtnhrts.station.storage_drawer", "Storage Drawer");
            String itemLbl = StorageDrawerBridge.getPrimaryItemDisplayName(te);
            return WorldStation.storage(pos, itemLbl.isEmpty() ? base : (base + " [" + itemLbl + "]"));
        }

        // 4b. JABBA 更好的木桶
        if (UnifiedStorageBridge.isJabbaBarrel(te)) {
            UnifiedStorageBridge.StoredEntry se =
                    UnifiedStorageBridge.readJabbaBarrel(te);
            String base = RtsI18n.tr("gtnhrts.station.jabba_barrel", "JABBA Barrel");
            return WorldStation.storage(pos, se != null ? (base + " [" + se.template.getDisplayName() + "]") : base);
        }

        // 4c. 应用能源 2 AE2（ME 终端 / 合成终端 / ME 箱子）
        if (UnifiedStorageBridge.isAe2TerminalOrChest(te)) {
            boolean crafting = UnifiedStorageBridge.isAe2CraftingTerminal(te);
            return WorldStation.aeTerminal(pos, crafting ? RtsI18n.zhEn("AE2 合成终端", "AE2 Crafting Terminal")
                    : RtsI18n.tr("gtnhrts.station.ae2_terminal", "AE2 ME Storage"), crafting);
        }

        // 4d. Binnie Core Compartments (组合箱 / Copper / Bronze / Iron / Gold / Diamond Compartment, 200-400 tabbed slots)
        if (isBinnieCompartmentTile(te)) {
            return WorldStation.storage(pos, resolveBinnieCompartmentDisplayName(world, pos, te));
        }

        // 5. 通用存储箱/容器（排除机器与镶框台）+ 放置在世界中的背包/保险箱/潜影盒（Bug #14）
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
     * 纯无头可测的存储类 TileEntity 类名白/黑名单判定策略。
     */
    public static final class StorageTilePolicy {
        private StorageTilePolicy() {}

        // 包名中的 storage 会命中通用箱子规则。驱动器里的元件是网络硬件，不能当作可取库存。
        private static final String ME_DRIVE = "appeng.tile.storage.TileDrive";
        // Railcraft removes one item from every occupied slot every eight ticks.
        private static final String VOID_CHEST = "mods.railcraft.common.blocks.machine.beta.TileChestVoid";

        public static boolean excluded(String type) {
            return isMeDrive(type) || VOID_CHEST.equals(type) || type != null && type.startsWith(VOID_CHEST + "/");
        }

        static boolean isMeDrive(String classOrTileKey) {
            return ME_DRIVE.equals(classOrTileKey) || classOrTileKey != null && classOrTileKey.startsWith(ME_DRIVE + "/");
        }

        public static boolean isGenericStorageClassName(String clsName) {
            if (clsName == null || clsName.isEmpty() || clsName.contains("FramingTable") || excluded(clsName)) return false;
            String lower = clsName.toLowerCase(java.util.Locale.ROOT);
            return lower.contains("chest") || lower.contains("barrel") || lower.contains("drawer")
                    || lower.contains("crate") || lower.contains("cabinet") || lower.contains("storage")
                    || lower.contains("backpack") || lower.contains("shulker") || lower.contains("strongbox")
                    || lower.contains("locker") || lower.contains("knapsack") || lower.contains("toolbox")
                    || lower.contains("compartment") || lower.contains("naturalist")
                    || lower.contains("apiarist") || lower.contains("arborist") || lower.contains("lepidopterist");
        }
    }

    public static boolean isBinnieCompartmentTile(TileEntity te) {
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
     * 纯无头可测的存储容器名称清洗工具（零 Minecraft 运行时依赖）。
     */
    public static final class NamePolicy {
        private NamePolicy() {}

        /**
         * 识别未翻译的原始点分本地化键名，例如
         * {@code toolstation.patternholder}、{@code container.chest} 或 {@code tile.chest.name}。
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
        // 回退采用世界中该方块对应的本地化 ItemStack 显示名称（例如 TConstruct Pattern Chest -> 模具箱）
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
                BlockPos3 master = TinkersRecipeBridge.getDrainMasterPos(nte);
                if (master != null) {
                    TileEntity mte = world.getTileEntity(master.x, master.y, master.z);
                    if (TinkersRecipeBridge.isValidSmeltery(mte)) {
                        return master;
                    }
                }
                drainFallback = new BlockPos3(dx, faucetPos.y, dz);
            }
        }
        // 当客户端 SmelteryDrainLogic 尚未同步主控制器 CoordTuple 时的回退查找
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
                        if (TinkersRecipeBridge.isValidSmeltery(cand)) {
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
     * 纯无头可测的集水器 / 蓄水池工作站准入判定策略。
     */
    public static final class WaterTankPolicy {
        public static final int MIN_TANK_DY = -8;
        public static final int MAX_TANK_DY = 12;

        private WaterTankPolicy() {}

        /**
         * 对手持空桶/粘土桶/流体单元右键即可直接装满水、且不会弹出阻塞式 GUI 的蓄水方块返回 true：
         * <ul>
         *   <li>{@code Railcraft:machine.alpha} meta 14（铁路水箱外壁 / 集水器）</li>
         *   <li>{@code EnderIO:blockReservoir}（EnderIO 蓄水池）</li>
         *   <li>{@code cookingforblockheads:sink}（懒人厨房水槽）</li>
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

    /** 同一座蓄水池或铁路集水器的各方块共享水量，换源时按控制器去重。 */
    public static BlockPos3 waterTankIdentity(World world, BlockPos3 pos) {
        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        if (te == null) return pos;
        boolean enderReservoir = "crazypants.enderio.machine.reservoir.TileReservoir".equals(te.getClass().getName());
        if (enderReservoir || te.getClass().getName().endsWith(".TileTankWater")) {
            try {
                java.lang.reflect.Method getController;
                if (enderReservoir) {
                    getController = te.getClass().getDeclaredMethod("getController");
                    getController.setAccessible(true);
                } else {
                    getController = te.getClass().getMethod("getMasterBlock");
                }
                Object master = getController.invoke(te);
                if (master instanceof TileEntity) {
                    TileEntity tank = (TileEntity) master;
                    return new BlockPos3(tank.xCoord, tank.yCoord, tank.zCoord);
                }
            } catch (ReflectiveOperationException ignored) {}
        }
        return pos;
    }

    public WorldStation nextWaterSource(World world, BlockPos3 feet, Set<BlockPos3> tried, Set<BlockPos3> dryTanks) {
        return nextWaterSource(world, feet, tried, dryTanks, 1);
    }

    /** 优先找能灌完整批的最近水源。已知水量都不够时，先用能多装几桶的，最后才试未同步的罐。 */
    public WorldStation nextWaterSource(World world, BlockPos3 feet, Set<BlockPos3> tried,
                                        Set<BlockPos3> dryTanks, int remainingBuckets) {
        return nextWaterSource(world, feet, tried, dryTanks, remainingBuckets, null);
    }

    public WorldStation nextWaterSource(World world, BlockPos3 feet, Set<BlockPos3> tried,
                                        Set<BlockPos3> dryTanks, int remainingBuckets,
                                        java.util.function.Predicate<net.minecraftforge.fluids.FluidStack> canFillAtStandaloneTank) {
        return nextWaterSource(world, feet, tried, dryTanks, remainingBuckets, canFillAtStandaloneTank, null);
    }

    public WorldStation nextWaterSource(World world, BlockPos3 feet, Set<BlockPos3> tried,
                                        Set<BlockPos3> dryTanks, int remainingBuckets,
                                        java.util.function.Predicate<net.minecraftforge.fluids.FluidStack> canFillAtTank,
                                        WorldStation planned) {
        return WaterSourceSelection.choose(planned, () -> getStationsSortedByDistance(feet), tried,
                remainingBuckets, station -> availableWaterBuckets(world, station, feet, dryTanks, canFillAtTank));
    }

    /** 规划和执行共用实时水量校验。-1 为不可用，0 只留给客户端还没同步水量的水箱。 */
    private static int availableWaterBuckets(World world, WorldStation station, BlockPos3 feet,
                                             Set<BlockPos3> dryTanks,
                                             java.util.function.Predicate<net.minecraftforge.fluids.FluidStack> canFill) {
        BlockPos3 p = station.pos;
        if ((station.type != StationType.WATER_SOURCE && station.type != StationType.STORAGE)
                || dryTanks.contains(p) || !world.blockExists(p.x, p.y, p.z)
                || !StorageAccessConfig.get().isPublicStationPermitted(station, feet)) {
            return WaterSourceSelection.UNAVAILABLE;
        }
        if (station.type == StationType.STORAGE) {
            if (!StorageAccessConfig.get().isStorageReadable(p, feet, ItemKey.fluid("water"))) {
                return WaterSourceSelection.UNAVAILABLE;
            }
            net.minecraftforge.fluids.FluidStack water = UnifiedStorageBridge
                    .readStandaloneFluidTank(world.getTileEntity(p.x, p.y, p.z));
            if (water == null || water.getFluid() != net.minecraftforge.fluids.FluidRegistry.WATER
                    || water.amount < 1000 || (canFill != null && !canFill.test(water))) {
                return WaterSourceSelection.UNAVAILABLE;
            }
            return water.amount / 1000;
        }

        Block block = world.getBlock(p.x, p.y, p.z);
        int meta = world.getBlockMetadata(p.x, p.y, p.z);
        if (block == Blocks.water && meta == 0) return Integer.MAX_VALUE;
        TileEntity te = world.getTileEntity(p.x, p.y, p.z);
        if (GtMachineInspector.isWaterReservoir(te)) {
            if (GtMachineInspector.isMachineActive(te)) return Integer.MAX_VALUE;
            int amount = waterTankAmount(world, te);
            if (amount == 0 && world.isRemote && p.distSq(feet) <= 16) return WaterSourceSelection.UNKNOWN;
            return amount >= 1000 ? amount / 1000 : WaterSourceSelection.UNAVAILABLE;
        }
        String reg = String.valueOf(cpw.mods.fml.common.registry.GameData.getBlockRegistry().getNameForObject(block));
        if (!WaterTankPolicy.isDirectBucketFillTankBlock(reg, meta)
                || (!dryTanks.isEmpty() && dryTanks.contains(waterTankIdentity(world, p)))) {
            return WaterSourceSelection.UNAVAILABLE;
        }
        if (!WaterTankPolicy.requiresFormedFluidTankCheck(reg)) return Integer.MAX_VALUE;
        int amount = waterTankAmount(world, te);
        if (amount == UNCONFIRMED_WATER) return WaterSourceSelection.UNKNOWN;
        return amount >= 1000 ? amount / 1000 : WaterSourceSelection.UNAVAILABLE;
    }

    private static WorldStation waterStation(World world, Block block, BlockPos3 pos) {
        if (block == Blocks.water) return WorldStation.waterSource(pos);
        return new WorldStation(pos, StationType.WATER_SOURCE, "gtnhrts:water_source",
                resolveStorageDisplayName(world, pos, null), 0, -1, -1);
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
            // Bug #7：要求水平方向至少相邻 2 个静态水源方块（构成 2x2 或 1x3 无限水池），
            // 确保循环舀水复用水桶时绝不会把 1x1 有限水坑舀干而导致任务中途卡死！
            int adjSources = 0;
            if (world.getBlock(x + 1, y, z) == Blocks.water && world.getBlockMetadata(x + 1, y, z) == 0) adjSources++;
            if (world.getBlock(x - 1, y, z) == Blocks.water && world.getBlockMetadata(x - 1, y, z) == 0) adjSources++;
            if (world.getBlock(x, y, z + 1) == Blocks.water && world.getBlockMetadata(x, y, z + 1) == 0) adjSources++;
            if (world.getBlock(x, y, z - 1) == Blocks.water && world.getBlockMetadata(x, y, z - 1) == 0) adjSources++;
            if (adjSources < 2) {
                return false;
            }
            // 要求水平 2 格范围内至少存在一格干燥可站立的岸边方块，
            // 避免将深湖中央或封闭的地下水袋选在岸边浅水之前！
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
        // 注意：bartworks:BWHeatedWaterPumpBlock 右键会打开 GUI 界面，无法直接给手持空桶接水
        int meta = world.getBlockMetadata(x, y, z);
        if (!WaterTankPolicy.isDirectBucketFillTankBlock(reg, meta)) return false;
        if (!WaterTankPolicy.isWithinVerticalRange(y, feet.y)) return false;
        boolean hasReachableStand = InputOverrideHandler.isPassableStandSpace(world, x + 1, y, z)
                || InputOverrideHandler.isPassableStandSpace(world, x - 1, y, z)
                || InputOverrideHandler.isPassableStandSpace(world, x, y, z + 1)
                || InputOverrideHandler.isPassableStandSpace(world, x, y, z - 1);
        if (!hasReachableStand) {
            // 支持放置在底座、墙面或高架平台上的铁路 3x3x3 水箱 / EnderIO 蓄水池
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
        // Bug #52：注册为 WATER_SOURCE 前先校验铁路水箱 / EnderIO 蓄水池多方块确实已成型且存水量 >= 1000 mB，
        // 防止半成品或已被锅炉抽干（0 mB）的水箱遮蔽掉快速接水合成路线。
        if (WaterTankPolicy.requiresFormedFluidTankCheck(reg)) {
            TileEntity te = world.getTileEntity(x, y, z);
            int amount = waterTankAmount(world, te);
            if (amount != UNCONFIRMED_WATER && amount < 1000) {
                return false;
            }
        }
        return true;
    }

    private static final int UNCONFIRMED_WATER = -1;

    private static int waterTankAmount(World world, TileEntity te) {
        if (te == null || te.isInvalid()) return 0;
        try {
            // 检查铁路多方块结构成型状态：Railcraft TileMultiBlock.isStructureValid()
            java.lang.reflect.Method mValid = te.getClass().getMethod("isStructureValid");
            Object valid = mValid.invoke(te);
            if (valid instanceof Boolean && !((Boolean) valid)) {
                return 0;
            }
        } catch (Throwable ignored) {}
        try {
            // 检查末影接口蓄水池多方块成型状态：EnderIO TileReservoir.isMultiblock()
            java.lang.reflect.Method mMb = te.getClass().getMethod("isMultiblock");
            Object formed = mMb.invoke(te);
            if (formed instanceof Boolean && !((Boolean) formed)) {
                return 0;
            }
        } catch (Throwable ignored) {}
        if (te instanceof net.minecraftforge.fluids.IFluidHandler) {
            net.minecraftforge.fluids.IFluidHandler fh = (net.minecraftforge.fluids.IFluidHandler) te;
            // 1. 标准 Forge IFluidHandler.getTankInfo 检查（适用于 EnderIO 蓄水池及服务端同步储罐）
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
                            && info.fluid.amount > 0) {
                        String fname = info.fluid.getFluid().getName();
                        if ("water".equalsIgnoreCase(fname)) {
                            return info.fluid.amount;
                        }
                    }
                }
            }
            // 2. 铁路（Railcraft）客户端同步检查：TankManager.readPacketData 会填充 StandardTank.renderData
            //    （注意纯客户端下 FluidTank.fluid 恒为 null）！
            try {
                java.lang.reflect.Method mGetTank = te.getClass().getMethod("getTank");
                Object stdTank = mGetTank.invoke(te);
                if (stdTank != null) {
                    java.lang.reflect.Field fRender = stdTank.getClass().getField("renderData");
                    Object renderData = fRender.get(stdTank);
                    if (renderData != null) {
                        Object rFluid = renderData.getClass().getField("fluid").get(renderData);
                        int rAmount = renderData.getClass().getField("amount").getInt(renderData);
                        if (rFluid instanceof net.minecraftforge.fluids.Fluid && rAmount > 0) {
                            String fn = ((net.minecraftforge.fluids.Fluid) rFluid).getName();
                            if ("water".equalsIgnoreCase(fn)) {
                                return rAmount;
                            }
                        }
                        // 刚成型且独立放置的 TileTankWater 会在服务端被动产水，但不会主动调用 sendUpdateToClient()；
                        // 只要结构已成型且四周未连接外部抽液管道，即可视为可用水源放行！
                        if (rAmount == 0 && te.getClass().getName().endsWith("TileTankWater")
                                && !hasExternalFluidDrainNeighbor(world, te)) {
                            return UNCONFIRMED_WATER;
                        }
                    }
                }
            } catch (Throwable ignored) {}
            return 0;
        }
        return 0;
    }

    private static boolean hasExternalFluidDrainNeighbor(World world, TileEntity tankTile) {
        if (world == null || tankTile == null) return false;
        try {
            Object masterObj = tankTile.getClass().getMethod("getMasterBlock").invoke(tankTile);
            if (!(masterObj instanceof TileEntity)) return false;
            TileEntity m = (TileEntity) masterObj;
            // 铁路 3x3x3 水箱主控制器位于底部中心 (mx, my, mz)；检查整个 3x3x3 外表面相邻方块是否接有抽水管道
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

    void refreshWatchedStorage(World world, BlockPos3 pos, TileEntity tile) {
        if (tile == null || !StorageDrawerBridge.isClientSyncedStorage(tile)
                || !allowsLocalStorage(world, pos, null)) return;
        if (tryImportClientSyncedStorageTile(pos, tile)) bumpStorageRevision();
    }

    /** 刷新单个客户端同步存储容器的库存缓存（例如从储物抽屉取物后立即刷新）。 */
    public void refreshClientSyncedStorageAt(World world, BlockPos3 pos) {
        if (world == null || pos == null) return;
        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        if (te != null && !te.isInvalid()) {
            tryImportClientSyncedStorageTile(pos, te);
            WorldStation updated = classifyTileEntity(world, te, pos);
            if (updated != null && updated.type == StationType.STORAGE) {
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
     * 遍历 {@code origin} 周围已加载区块的轻量级 {@code chunkTileEntityMap} 通道，自动发现新放置的客户端同步存储
     * （涵盖全部 StorageDrawers 变体：{@code 1x1}、{@code 1x2}、{@code 2x2}、{@code 小型抽屉}、{@code 压缩抽屉}、
     * 自定义抽屉、JABBA 木桶、GT 量子箱/超级箱与储罐），并在零开 GUI 的情况下实时刷新其精确库存数量。
     */
    public boolean refreshNearbyClientSyncedStorages(World world, BlockPos3 origin) {
        if (world == null || world.getChunkProvider() == null) return false;
        BlockPos3 feet = origin != null ? origin : currentPlayerFeet();
        if (feet == null) return false;

        StorageAccessConfig sac = StorageAccessConfig.get();
        WorkChunks range = sac.workChunks();
        var cells = range.cells(feet);

        boolean changed = reconcileStorageSnapshots(world, feet, range);

        for (var cell : cells) {
            Chunk chunk = loadedStorageChunk(world, cell.blockX(), feet.y, cell.blockZ());
            if (chunk == null) continue;

            for (TileEntity te : tileSnapshot(chunk)) {
                if (te == null || te.isInvalid()) continue;
                boolean gtDigitalTank = UnifiedStorageBridge.isGtDigitalTank(te);
                if (!StorageDrawerBridge.isClientSyncedStorage(te) && !gtDigitalTank) continue;
                if (UnifiedStorageBridge.isDrawerControllerOrSlave(te)) continue;

                BlockPos3 pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
                if (!range.contains(feet, pos)) continue;
                if (sac.isManuallyBlocked(pos)) {
                    // 新放进禁区的容器也能在管理页找到。只登记方块名称，不读取或导入其中的库存。
                    if (!allDiscoveredStations.containsKey(pos)) {
                        allDiscoveredStations.put(pos, WorldStation.storage(pos, resolveStorageDisplayName(world, pos, null)));
                        changed = true;
                    }
                    continue;
                }

                if (!gtDigitalTank) {
                    changed |= tryImportClientSyncedStorageTile(pos, te);
                }

                WorldStation ws = classifyTileEntity(world, te, pos);
                if (ws != null && ws.type == StationType.STORAGE) {
                    WorldStation prevDiscovered = allDiscoveredStations.put(pos, ws);
                    if (prevDiscovered == null || !java.util.Objects.equals(prevDiscovered.displayName, ws.displayName)) {
                        changed = true;
                    }
                    if (sac.isStorageReadable(pos, feet)) {
                        WorldStation prevActive = stations.put(pos, ws);
                        if (prevActive == null || !java.util.Objects.equals(prevActive.displayName, ws.displayName)) {
                            changed = true;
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

    private static String storageTileKey(TileEntity te) {
        if (te == null) return "";
        String frequency = FunctionalDrawer.sharedKey(te);
        if (frequency != null) return frequency;
        // 普通箱和陷阱箱共用 TileEntityChest。朝向、开合状态等 metadata 变化不算替换。
        return te.getClass().getName() + "/" + Block.blockRegistry.getNameForObject(te.getBlockType());
    }

    private BlockPos3 currentPartner(World world, BlockPos3 pos, TileEntity te) {
        if (!(te instanceof net.minecraft.tileentity.TileEntityChest)) return null;
        BlockPos3 paired = findPairedDoubleChestPos(world, pos);
        StorageObservation old = observations.get(pos);
        if (paired == null) {
            BlockPos3 other = old != null ? old.partner() : StorageAccessConfig.get().chestPartner(pos);
            if (other != null && loadedStorageChunk(world, other.x, other.y, other.z) == null) return other;
        }
        return paired;
    }

    private void reconcileStorageTile(World world, BlockPos3 pos, TileEntity te) {
        if (UnifiedStorageBridge.isDrawerControllerOrSlave(te)
                || GtMachineInspector.transitHopper(world, pos, te)
                || te != null && StorageTilePolicy.excluded(te.getClass().getName())) {
            if (observations.containsKey(pos) || stations.containsKey(pos)) forgetRemovedStation(pos);
            return;
        }
        BlockPos3 paired = currentPartner(world, pos, te);
        StorageObservation old = observations.get(pos);
        if (old != null && (old.replaced(storageTileKey(te), paired)
                || (storageFreeSlots.getOrDefault(pos, -1) == 9999 && (!UnifiedStorageBridge.isAe2TerminalOrChest(te)
                    || (wiredHosts.containsKey(pos) && wiredHosts.get(pos).get() != te))))) {
            forgetRemovedStation(pos);
        }
        StorageAccessConfig.get().rememberChestPartner(pos, paired);
    }

    /** 只依据已加载的真实方块判定拆除和替换。扫描遗漏、区块未到及临时权限变化不删除历史库存。 */
    private boolean reconcileStorageSnapshots(World world, BlockPos3 feet, WorkChunks range) {
        int before = storageRevision;
        for (BlockPos3 pos : new ArrayList<>(storageContents.keySet())) {
            if (WorldStation.isZeroWalkVirtualStorage(pos) || !storageContents.containsKey(pos)) continue;
            if (!range.contains(feet, pos)) continue;
            Chunk chunk = loadedStorageChunk(world, pos.x, pos.y, pos.z);
            if (chunk == null) continue;
            Block block = world.getBlock(pos.x, pos.y, pos.z);
            if (block == null) continue;
            if (block.isAir(world, pos.x, pos.y, pos.z) || !block.hasTileEntity(world.getBlockMetadata(pos.x, pos.y, pos.z))) {
                forgetRemovedStation(pos);
                continue;
            }
            TileEntity tile = world.getTileEntity(pos.x, pos.y, pos.z);
            if (tile == null || tile.isInvalid()) continue;
            reconcileStorageTile(world, pos, tile);
        }
        return storageRevision != before;
    }

    /** 原生同步容器可报告空库存。其余 IInventory 仅作被动预填，不能把未同步的半箱或占位槽当作完整库存。 */
    private boolean tryImportClientSyncedStorageTile(BlockPos3 pos, TileEntity te) {
        if (StorageAccessConfig.get().isManuallyBlocked(pos) || UnifiedStorageBridge.isDrawerControllerOrSlave(te)
                || UnifiedStorageBridge.isAe2TerminalOrChest(te)) return false;
        Map<ItemKey, Integer> counts = new LinkedHashMap<>();
        Map<ItemKey, ItemStack> samples = new LinkedHashMap<>();
        int freeSlots = 0;
        Source source = Source.SYNCED;
        boolean complete = true;
        int tankAmount = 0;
        if (FunctionalDrawer.isFluidDrawer(te)) {
            var tanks = FunctionalDrawer.tanks(te);
            if (tanks == null) return false;
            complete = !tanks.creative();
            tanks.addStock(counts);
        } else if (FunctionalDrawer.isDrawer(te)) {
            var view = FunctionalDrawer.read(te);
            if (view == null) return false;
            freeSlots = view.freeSlots();
            for (var slot : view.slots()) {
                if (slot.amount() <= 0) continue;
                addStackAndContainedFluid(counts, slot.template(), slot.count());
                rememberPartial(samples, slot.template());
            }
        } else if (UnifiedStorageBridge.isGtDigitalChest(te)) {
            List<UnifiedStorageBridge.StoredEntry> entries = UnifiedStorageBridge.readGtDigitalChest(te);
            if (entries.isEmpty()) {
                // 这里的空列表也可能表示 GT 尚未同步。撤销已失去依据的原生计数，允许独立的 Holo 预填。
                StorageObservation previous = observations.get(pos);
                if (previous != null && (previous.restored() || previous.source() == Source.HOLO)) return false;
                if (previous != null && !previous.restored() && previous.source() == Source.SYNCED) {
                    // 同一会话刚从非空变为零，不能让取出前留下的渲染快照又把物品补回去。
                    ignoreCurrentHoloPacket(pos);
                }
                source = Source.TILE;
                freeSlots = 1;
            }
            for (UnifiedStorageBridge.StoredEntry entry : entries) {
                addStackAndContainedFluid(counts, entry.template, entry.count);
                rememberPartial(samples, entry.template);
            }
        } else if (UnifiedStorageBridge.isGtDigitalTank(te)) {
            UnifiedStorageBridge.TankReading reading = UnifiedStorageBridge.readTank(te);
            if (!reading.known()) return false;
            net.minecraftforge.fluids.FluidStack fs = reading.contents();
            boolean hasFluid = fs != null && fs.getFluid() != null && fs.amount > 0;
            Minecraft mc = Minecraft.getMinecraft();
            Container open = mc != null && mc.thePlayer != null ? mc.thePlayer.openContainer : null;
            boolean tankOpen = open != null && open.windowId > 0
                    && com.gtnhrts.compat.GtStorageTank.matchesWindow(open, te)
                    && (com.gtnhrts.compat.GtStorageTank.openedTank(open) == te
                    || !(open instanceof com.cleanroommc.modularui.screen.ModularContainer));
            boolean synced = tankOpen && ChestWindowSync.received(open);
            if (!com.gtnhrts.compat.GtStorageTank.canAcceptSnapshot(tankOpen, synced, hasFluid)) return false;
            if (hasFluid) {
                tankAmount = fs.amount;
                ItemKey fk = ItemKeyAdapter.fromFluid(fs);
                if (fk != null) counts.put(fk, Math.min(UnifiedStorageBridge.MAX_SAFE_READ_COUNT, fs.amount));
                else complete = false;
            }
            source = tankOpen ? Source.WINDOW : Source.TILE;
        } else if (UnifiedStorageBridge.isStandaloneFluidTank(te)) {
            // null 同时可能是确实空罐和读取失败。保留原数量，只有前者能作为已检查的空罐。
            var reading = UnifiedStorageBridge.readTank(te);
            complete = reading.known();
            net.minecraftforge.fluids.FluidStack fs = reading.contents();
            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                tankAmount = fs.amount;
                ItemKey fk = ItemKeyAdapter.fromFluid(fs);
                if (fk != null) counts.put(fk, Math.min(UnifiedStorageBridge.MAX_SAFE_READ_COUNT, fs.amount));
                else complete = false;
            }
        } else if (UnifiedStorageBridge.isJabbaBarrel(te)) {
            UnifiedStorageBridge.StoredEntry entry = UnifiedStorageBridge.readJabbaBarrel(te);
            if (entry == null) {
                freeSlots = 1;
                complete = false; // JABBA 读数失败与空桶均返回 null。
            } else {
                addStackAndContainedFluid(counts, entry.template, entry.count);
                rememberPartial(samples, entry.template);
            }
        } else {
            initClientCompatReflection();
            try {
                if (iDrawerGroupClass != null && iDrawerGroupClass.isInstance(te)) {
                    int count = (Integer) mGetDrawerCount.invoke(te);
                    if (count <= 0) return false;
                    for (int i = 0; i < count; i++) {
                        if (mIsDrawerEnabled != null && !(Boolean) mIsDrawerEnabled.invoke(te, i)) continue;
                        Object drawer = mGetDrawer.invoke(te, i);
                        if (drawer == null) {
                            complete = false;
                            continue;
                        }
                        ItemStack proto = (ItemStack) mGetStoredItemPrototype.invoke(drawer);
                        int stored = StorageDrawerBridge.readSafeCount(drawer);
                        if (stored > 0 && (proto == null || proto.getItem() == null)) complete = false;
                        if (proto == null || proto.getItem() == null || stored <= 0) freeSlots++;
                        else {
                            addStackAndContainedFluid(counts, proto, stored);
                            rememberPartial(samples, proto);
                        }
                    }
                } else if (te instanceof IInventory inv && !(te instanceof net.minecraft.tileentity.TileEntityChest)) {
                    if (!acceptsPassive(pos, Source.TILE)) return false;
                    int size = inv.getSizeInventory();
                    if (size <= 0 || size > 256) return false;
                    for (int i = 0; i < size; i++) {
                        ItemStack st = inv.getStackInSlot(i);
                        if (st == null || st.getItem() == null || st.stackSize <= 0) freeSlots++;
                        else {
                            addStackAndContainedFluid(counts, st, st.stackSize);
                            rememberPartial(samples, st);
                        }
                    }
                    if (counts.isEmpty() && !storageContents.containsKey(pos)) return false;
                    source = Source.TILE;
                } else return false;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return false;
            }
        }
        // 抽屉和木桶可能先同步一个空外壳，读取不完整时保留上次已知数量。
        if ((!complete || source == Source.TILE) && counts.isEmpty() && observations.containsKey(pos)
                && observations.get(pos).restored()) return false;
        if ((source == Source.TILE || !complete) && !acceptsPassive(pos, source)) return false;
        if (source != Source.TILE && complete)
            VirtualMachineShadowManager.get().onRealOutputContainerObserved(pos, counts, null, 0);
        if (ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)) return false;
        return cacheStorageSnapshot(pos, null, counts, freeSlots,
                (source == Source.SYNCED || source == Source.WINDOW) ? System.currentTimeMillis() : 0L,
                source, storageTileKey(te), samples, complete, tankAmount);
    }

    /**
     * 纯无头可测的大箱子（Double Chest）坐标规范化策略，防止 HoloInventory 在相邻两半方块坐标下
     * 将同一个 54 格 {@code InventoryLargeChest} 快照重复统计两遍。
     */
    public static final class DoubleChestPolicy {
        private DoubleChestPolicy() {}

        private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

        // 普通箱和陷阱箱共用 TileEntityChest。只配对水平相邻、方块类型相同的那一半。
        static <B> BlockPos3 partner(BlockPos3 pos, B chestBlock,
                                     java.util.function.Function<BlockPos3, B> neighborBlock) {
            if (chestBlock == null) return null;
            for (int[] side : SIDES) {
                BlockPos3 neighbor = pos.offset(side[0], 0, side[1]);
                if (neighborBlock.apply(neighbor) == chestBlock) return neighbor;
            }
            return null;
        }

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

    public static BlockPos3 findPairedDoubleChestPos(World world, BlockPos3 pos) {
        if (world == null || pos == null) return null;
        TileEntity selfTe = world.getTileEntity(pos.x, pos.y, pos.z);
        if (!(selfTe instanceof net.minecraft.tileentity.TileEntityChest)) return null;
        return DoubleChestPolicy.partner(pos, world.getBlock(pos.x, pos.y, pos.z), nb -> {
            if (!world.blockExists(nb.x, nb.y, nb.z)) return null;
            TileEntity other = world.getTileEntity(nb.x, nb.y, nb.z);
            if (other == null || other.isInvalid() || other.getClass() != selfTe.getClass()) return null;
            return world.getBlock(nb.x, nb.y, nb.z);
        });
    }

    /** 大箱另一半仅作占位。无论通过哪一半刷新，两半都必须同时更换来源、时间、空位和半满单元样本。 */
    boolean cacheStorageSnapshot(BlockPos3 pos, BlockPos3 paired, Map<ItemKey, Integer> counts,
                                 int freeSlots, long nowMs) {
        return cacheStorageSnapshot(pos, paired, counts, freeSlots, nowMs, Source.WINDOW, "", Collections.emptyMap());
    }

    boolean cacheStorageSnapshot(BlockPos3 pos, BlockPos3 paired, Map<ItemKey, Integer> counts, int freeSlots,
                                 long nowMs, Source source, String tile, Map<ItemKey, ItemStack> samples) {
        return cacheStorageSnapshot(pos, paired, counts, freeSlots, nowMs, source, tile, samples, true);
    }

    boolean cacheStorageSnapshot(BlockPos3 pos, BlockPos3 paired, Map<ItemKey, Integer> counts, int freeSlots,
                                 long nowMs, Source source, String tile, Map<ItemKey, ItemStack> samples, boolean complete) {
        return cacheStorageSnapshot(pos, paired, counts, freeSlots, nowMs, source, tile, samples, complete, 0);
    }

    boolean cacheStorageSnapshot(BlockPos3 pos, BlockPos3 paired, Map<ItemKey, Integer> counts, int freeSlots,
                                 long nowMs, Source source, String tile, Map<ItemKey, ItemStack> samples,
                                 boolean complete, int tankAmount) {
        if (StorageTilePolicy.excluded(tile)) return false;
        boolean remoteStock = source == Source.HOLO || source == Source.WAILA;
        if (remoteStock && (!acceptsReading(pos, source, nowMs) || !acceptsReading(paired, source, nowMs))) return false;
        StorageObservation old = observations.get(pos);
        if (remoteStock && !complete && old != null && !old.replaced(tile, paired)) {
            // 摘要只替换它确实包含的物品，不用缺失字段清空其他物品，也不累加同一堆。
            var known = storageContents.getOrDefault(pos, Map.of());
            if (paired != null && known.isEmpty()) known = storageContents.getOrDefault(paired, Map.of());
            var merged = new LinkedHashMap<>(known);
            merged.putAll(counts);
            counts = merged;
            var saved = new LinkedHashMap<>(partialCells.getOrDefault(pos, Map.of()));
            saved.putAll(samples);
            samples = saved;
        }
        if (old != null && !Objects.equals(old.partner(), paired)) invalidateStorageSnapshot(pos);
        if (paired != null) {
            StorageObservation other = observations.get(paired);
            if (other != null && !Objects.equals(other.partner(), pos)) invalidateStorageSnapshot(paired);
        }
        // 仅保留本次实测触及截断值的单罐原数。每次覆盖、放空或换液都生成独立的新观测。
        StorageObservation.TankAmount exact = null;
        if (complete && paired == null && tankAmount >= UnifiedStorageBridge.MAX_SAFE_READ_COUNT && counts.size() == 1) {
            var entry = counts.entrySet().iterator().next();
            if (entry.getKey().isFluid() && entry.getValue() == UnifiedStorageBridge.MAX_SAFE_READ_COUNT)
                exact = new StorageObservation.TankAmount(entry.getKey(), tankAmount);
        }
        boolean changed = putStorageEntry(pos, counts, freeSlots, nowMs,
                new StorageObservation(source, tile, paired, false, complete, exact), samples);
        if (paired != null) {
            changed |= putStorageEntry(paired, Collections.emptyMap(), freeSlots, nowMs,
                    new StorageObservation(source, tile, pos, false, complete, null), Collections.emptyMap());
        }
        if (changed) bumpStorageRevision();
        return changed;
    }

    private boolean putStorageEntry(BlockPos3 pos, Map<ItemKey, Integer> counts, int freeSlots, long observedMs,
                                    StorageObservation state, Map<ItemKey, ItemStack> samples) {
        boolean changed = !ItemKey.sameObservedStock(counts, storageContents.put(pos, counts));
        changed |= !Objects.equals(freeSlots, storageFreeSlots.put(pos, freeSlots));
        StorageObservation previous = observations.put(pos, state);
        if (state.complete() && state.source() != Source.TILE)
            changed |= storageConflicts.remove(pos);
        changed |= !state.sameCacheSource(previous);
        boolean detailsChanged = previous != null && (previous.complete() != state.complete()
                || !Objects.equals(previous.tankAmount(), state.tankAmount()));
        storageLastUpdatedMs.put(pos, observedMs);
        if (samples.isEmpty()) partialCells.remove(pos);
        else partialCells.put(pos, samples);
        // 直接同步源每半秒轮询一次。相同库存无需反复压缩整份缓存。
        if (!WorldStation.isVirtualBackpackPos(pos) && (changed || detailsChanged || state.source() == Source.WINDOW))
            cacheDirty = true;
        if (freeSlots != 9999) {
            observedAe2Grids.remove(pos);
            ae2Fluids.remove(pos);
            wiredHosts.remove(pos);
        }
        return changed;
    }

    private boolean acceptsPassive(BlockPos3 pos, Source incoming) {
        if (pos == null || !storageContents.containsKey(pos)) return true;
        StorageObservation state = observations.get(pos);
        return state != null && state.acceptsPassive(incoming);
    }

    private boolean acceptsReading(BlockPos3 pos, Source source, long observed) {
        if (pos == null) return true;
        var old = observations.get(pos);
        return old == null || old.acceptsReading(source, storageLastUpdatedMs.getOrDefault(pos, 0L), observed);
    }

    /** 缓存的对象身份也是本地请求的读数版本。收到窗口回执后，即使物品数量相同也要丢弃在途旧响应。 */
    StorageObservation observation(BlockPos3 pos) { return observations.get(pos); }

    boolean allowsLocalStorage(World world, BlockPos3 pos, BlockPos3 paired) {
        WorldStation station = stations.get(pos);
        if (station == null || station.type != StationType.STORAGE || WorldStation.isZeroWalkVirtualStorage(pos)) return false;
        var access = StorageAccessConfig.get();
        var feet = currentPlayerFeet();
        return access.isStorageReadable(pos, feet) && !access.hasRestrictedOutput(pos)
                && (paired == null || access.isStorageReadable(paired, feet) && !access.hasRestrictedOutput(paired))
                && !ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos, paired, null)
                && !skipChestInspection(world, pos);
    }

    /** 缺字段和明确为空分开处理。仅单仓液体或已识别的实体箱完整列表能清除旧货。 */
    void acceptWailaStorage(BlockPos3 pos, TileEntity tile, List<ItemStack> items,
                            List<MachineReading.Content> tanks, long observed, boolean complete) {
        var counts = new LinkedHashMap<ItemKey, Integer>();
        var samples = new LinkedHashMap<ItemKey, ItemStack>();
        for (var stack : items) {
            addStackAndContainedFluid(counts, stack, stack.stackSize);
            rememberPartial(samples, stack);
        }
        if (tanks.size() == 1) {
            var tank = tanks.get(0);
            counts.put(tank.key(), Math.min(tank.amount(), UnifiedStorageBridge.MAX_SAFE_READ_COUNT));
        }
        if (complete || !counts.isEmpty())
            cacheStorageSnapshot(pos, null, counts,
                    complete && tanks.isEmpty() && tile instanceof IInventory inv && !UnifiedStorageBridge.isGtDigitalTank(tile)
                            ? Math.max(0, inv.getSizeInventory() - items.size()) : -1,
                    observed, Source.WAILA, storageTileKey(tile), samples, complete,
                    tanks.size() == 1 ? tanks.get(0).amount() : 0);
    }

    void acceptDigitalChest(BlockPos3 pos, TileEntity tile, List<ItemStack> stock, long observed, Source source) {
        if (stock == null || stock.size() > 1 || observed < storageLastUpdatedMs.getOrDefault(pos, 0L)) return;
        var counts = new LinkedHashMap<ItemKey, Integer>();
        for (var stack : stock) addStackAndContainedFluid(counts, stack, stack.stackSize);
        if (!stock.isEmpty() && counts.isEmpty()) return;
        cacheStorageSnapshot(pos, null, counts, stock.isEmpty() ? 1 : 0, observed, source, storageTileKey(tile), Map.of());
    }

    void acceptRemoteTank(BlockPos3 pos, TileEntity tile, List<MachineReading.Content> tanks, long observed) {
        if (tanks.size() > 1 || observed < storageLastUpdatedMs.getOrDefault(pos, 0L)) return;
        int amount = tanks.isEmpty() ? 0 : tanks.get(0).amount();
        cacheStorageSnapshot(pos, null, tanks.isEmpty() ? Map.of() :
                        Map.of(tanks.get(0).key(), Math.min(amount, UnifiedStorageBridge.MAX_SAFE_READ_COUNT)),
                0, observed, Source.MTEGUI, storageTileKey(tile), Map.of(), true, amount);
    }

    void acceptLocalStorage(TileEntity tile, LocalWorkshop.Result result, long observed) {
        var target = result.target();
        var pos = target.pos();
        var paired = target.partner();
        var counts = new LinkedHashMap<ItemKey, Integer>();
        var samples = new LinkedHashMap<ItemKey, ItemStack>();
        int free = 0;
        int amount = 0;
        if (target.kind() == LocalWorkshop.Kind.CHEST) {
            int slots = paired != null ? 54 : LocalWorkshop.standaloneChest(tile)
                    ? ((net.minecraft.inventory.IInventory) tile).getSizeInventory() : 27;
            if (result.slots() != slots || result.items().size() > slots) return;
            free = result.slots() - result.items().size();
            for (var stack : result.items()) {
                if (stack.stackSize <= 0 || ItemKeyAdapter.fromStack(stack) == null) return;
                addStackAndContainedFluid(counts, stack, stack.stackSize);
                rememberPartial(samples, stack);
            }
        } else if (target.kind() == LocalWorkshop.Kind.TANK && result.tanks().size() == 1) {
            var fluid = result.tanks().get(0).fluid;
            if (fluid != null && fluid.amount != 0) {
                var key = ItemKeyAdapter.fromFluid(fluid);
                if (key == null || fluid.amount < 0) return;
                amount = fluid.amount;
                counts.put(key, Math.min(amount, UnifiedStorageBridge.MAX_SAFE_READ_COUNT));
            }
        } else return;
        cacheStorageSnapshot(pos, paired, counts, free, observed, Source.LOCAL, storageTileKey(tile), samples, true, amount);
    }

    /** 本地服务器不再允许读取时，只降级该请求发出时的快照，不能把之后的开窗回执一并作废。 */
    void localUnavailable(BlockPos3 pos, StorageObservation before) {
        if (before == null || before.source() != Source.LOCAL || before.restored() || observations.get(pos) != before)
            return;
        observations.put(pos, before.historical());
        var partner = before.partner() == null ? null : observations.get(before.partner());
        if (partner != null && partner.source() == Source.LOCAL && pos.equals(partner.partner()))
            observations.put(before.partner(), partner.historical());
        bumpStorageRevision();
    }

    /** 保留最后已知数量供选路，失效后不能证明箱子为空，也不能跳过复核。 */
    void expireReadings(java.util.function.Predicate<BlockPos3> expired) {
        boolean changed = false;
        for (var entry : observations.entrySet()) {
            var pos = entry.getKey();
            var old = entry.getValue();
            if (old.restored() || WorldStation.isZeroWalkVirtualStorage(pos)) continue;
            if (!expired.test(pos) && (old.partner() == null || !expired.test(old.partner()))) continue;
            entry.setValue(old.historical());
            changed = true;
        }
        if (changed) bumpStorageRevision();
        if (holoInventory != null) {
            holoInventory.read(lastDimension, (pos, packet, slots) -> {
                if (expired.test(pos)) ignoredHoloPackets.add(packet);
            });
            holoInventory.readFluids(lastDimension, (pos, packet) -> {
                if (expired.test(pos)) ignoredHoloPackets.add(packet);
            });
        }
    }

    /** 仅在移动或重新扫描后为集成服收集附近已登记的物理仓储。 */
    void nearbyStorage(BlockPos3 feet, Set<BlockPos3> targets) {
        for (var station : stations.values()) {
            if (station.type == StationType.STORAGE && !WorldStation.isZeroWalkVirtualStorage(station.pos)
                    && station.pos.distSq(feet) <= 100) targets.add(station.pos);
        }
    }

    private void resetObservations() {
        storageConflicts.clear();
        ignoredHoloPackets.clear();
        if (holoInventory != null) holoInventory.ignoreCurrent(ignoredHoloPackets);
        WorkshopObservations.get().clear();
    }

    private void ignoreCurrentHoloPacket(BlockPos3 pos) {
        if (holoInventory == null || WorldStation.isZeroWalkVirtualStorage(pos)) return;
        holoInventory.read(lastDimension, (location, packet, stacks) -> {
            if (location.equals(pos)) ignoredHoloPackets.add(packet);
        });
        holoInventory.readFluids(lastDimension, (location, packet) -> {
            if (location.equals(pos)) ignoredHoloPackets.add(packet);
        });
    }

    private record HoloSnapshot(BlockPos3 paired, String tile, Map<ItemKey, Integer> counts,
                                Map<ItemKey, ItemStack> samples, int free, boolean complete, ItemStack[] stacks,
                                int tankAmount) {}

    /** 一份 Renderer 缓存只导入一次。客户端首次见到包的时间不能充当开箱确认时间。 */
    void importHoloInventoryCache(int dim) {
        initClientCompatReflection();
        if (holoInventory == null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || dim != lastDimension) return;
        importHoloInventoryCache(dim, mc.theWorld, holoInventory);
    }

    void importHoloInventoryCache(int dim, World world, HoloInventoryCache cache) {
        Map<BlockPos3, HoloSnapshot> pending = new LinkedHashMap<>();
        Set<BlockPos3> disputed = new HashSet<>();
        var access = StorageAccessConfig.get();
        var feet = currentPlayerFeet();
        cache.retainCurrent(ignoredHoloPackets);
        cache.read(dim, (location, packet, stacks) -> {
            if (ignoredHoloPackets.contains(packet) || stacks.length == 0) return;
            BlockPos3 pos = location;
            WorldStation ws = stations.get(pos);
            if (ws == null || ws.type != StationType.STORAGE) {
                if (WorkshopObservations.get().portItems(world, pos, stacks)) ignoredHoloPackets.add(packet);
                return;
            }
            ignoredHoloPackets.add(packet);
            if (!access.isStorageReadable(pos, feet)) return;
            TileEntity te = null;
            if (world != null) {
                if (!world.blockExists(pos.x, pos.y, pos.z)) return;
                te = world.getTileEntity(pos.x, pos.y, pos.z);
                if (te == null || te.isInvalid() || GtMachineInspector.transitHopper(world, pos, te)
                        || UnifiedStorageBridge.isAe2TerminalOrChest(te)
                        || UnifiedStorageBridge.isDrawerControllerOrSlave(te)
                        || UnifiedStorageBridge.isStandaloneFluidTank(te) || UnifiedStorageBridge.isGtDigitalTank(te)) return;
                if (StorageDrawerBridge.isClientSyncedStorage(te) && (!UnifiedStorageBridge.isGtDigitalChest(te)
                        || !UnifiedStorageBridge.readGtDigitalChest(te).isEmpty())) return;
            }
            BlockPos3 paired = currentPartner(world, pos, te);
            if (paired != null && (!world.blockExists(paired.x, paired.y, paired.z)
                    || !access.isStorageReadable(paired, feet))) return;
            if (ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos, paired, null)) return;

            boolean hopper = te != null && te.getClass() == net.minecraft.tileentity.TileEntityHopper.class;
            boolean vanilla = hopper || te != null && te.getClass() == net.minecraft.tileentity.TileEntityChest.class;
            int size = hopper ? 5 : paired == null ? 27 : 54;
            boolean padded = false;
            for (var stack : stacks) if (stack == null) { padded = true; break; }
            // GTNH 会合并同物品并去掉空槽。已知单页的木桶、铁箱也能补充数量，分页容器仍要求全页。
            if (vanilla) {
                if (stacks.length > size || padded && stacks.length != size) return;
            } else if (LocalWorkshop.standaloneChest(te)) {
                int capacity = ((IInventory) te).getSizeInventory();
                if (stacks.length > capacity || padded && stacks.length != capacity) return;
            } else if (te instanceof IInventory inventory && !UnifiedStorageBridge.isGtDigitalChest(te)
                    && stacks.length < inventory.getSizeInventory()) return;
            if (paired != null && !DoubleChestPolicy.isCanonicalHalf(pos, paired) && stations.containsKey(paired)) {
                pos = paired;
                paired = location;
            }
            Map<ItemKey, Integer> counts = new LinkedHashMap<>();
            Map<ItemKey, ItemStack> samples = new LinkedHashMap<>();
            int free = 0;
            for (ItemStack stack : stacks) {
                if (stack == null) free++;
                else if (stack.getItem() == null || stack.stackSize <= 0) disputed.add(pos);
                else {
                    addStackAndContainedFluid(counts, stack, stack.stackSize);
                    rememberPartial(samples, stack);
                }
            }
            if (!padded && counts.isEmpty()) return;
            HoloSnapshot snapshot = new HoloSnapshot(paired, storageTileKey(te), counts, samples, padded ? free : -1, padded, stacks, 0);
            HoloSnapshot previous = pending.putIfAbsent(pos, snapshot);
            if (previous != null && (snapshot.free() != previous.free() || !ItemKey.sameObservedStock(counts, previous.counts())))
                disputed.add(pos);
        });
        cache.readFluids(dim, (pos, packet) -> {
            if (world == null || ignoredHoloPackets.contains(packet)) return;
            var station = stations.get(pos);
            if (station == null || station.type != StationType.STORAGE) {
                if (WorkshopObservations.get().portFluids(world, pos, packet)) ignoredHoloPackets.add(packet);
                return;
            }
            ignoredHoloPackets.add(packet);
            if (!access.isStorageReadable(pos, feet) || ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)
                    || !world.blockExists(pos.x, pos.y, pos.z)) return;
            var tile = world.getTileEntity(pos.x, pos.y, pos.z);
            if (tile == null || tile.isInvalid()) return;
            var tanks = GtObservation.tanks(packet);
            // 叠放的 BC 罐可能把整列报在每一格。机器、混合仓室和空列表也不能折算为公共库存。
            if (!UnifiedStorageBridge.isGtDigitalTank(tile) && !UnifiedStorageBridge.isStandaloneFluidTank(tile)) return;
            WorkshopObservations.get().rememberTanks(pos, tile, tanks);
            if (!UnifiedStorageBridge.isGtDigitalTank(tile) || packet.size() != 1 || tanks.size() != 1) return;
            var liquid = tanks.get(0);
            var counts = Map.of(liquid.key(), Math.min(liquid.amount(), UnifiedStorageBridge.MAX_SAFE_READ_COUNT));
            if (pending.putIfAbsent(pos, new HoloSnapshot(null, storageTileKey(tile), counts, Map.of(), 0, true, null, liquid.amount())) != null)
                disputed.add(pos);
        });
        pending.forEach((pos, snapshot) -> {
            if (disputed.contains(pos)) {
                dispute(pos, snapshot.paired());
                return;
            }
            long now = System.currentTimeMillis();
            if (!acceptsReading(pos, Source.HOLO, now) || !acceptsReading(snapshot.paired(), Source.HOLO, now)) {
                var existing = storageContents.get(pos);
                if (existing == null || existing.isEmpty() && snapshot.paired() != null)
                    existing = storageContents.get(snapshot.paired());
                var verified = existing;
                if (verified != null && snapshot.counts().entrySet().stream()
                        .anyMatch(e -> !e.getValue().equals(verified.get(e.getKey())))) dispute(pos, snapshot.paired());
                return;
            }
            if (snapshot.stacks() != null)
                WorkshopObservations.get().observeCells(pos, java.util.Arrays.asList(snapshot.stacks()), now, snapshot.complete());
            // 液体渲染包已限定为单个 GT 储罐。换液时必须一起替换旧液体。
            cacheStorageSnapshot(pos, snapshot.paired(), snapshot.counts(), snapshot.free(), now,
                    Source.HOLO, snapshot.tile(), snapshot.samples(), snapshot.complete(), snapshot.tankAmount());
        });
    }

    private void dispute(BlockPos3 pos, BlockPos3 paired) {
        if (!observations.containsKey(pos)) return;
        if (storageConflicts.add(pos)) bumpStorageRevision();
        if (paired != null) storageConflicts.add(paired);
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
        holoInventory = HoloInventoryCache.connect();
    }

    /**
     * 记录客户端当前打开的存储容器的实时内容（包含流体单元内的流体！），
     * 并将其持久化写入本地客户端磁盘缓存（{@link StorageCacheStore}）。
     */
    public boolean recordOpenStorageContainer(BlockPos3 pos, Container container) {
        return recordWindow(pos, container, false);
    }

    public void recordOpenStorageContainer(BlockPos3 pos, Container container, boolean allowEmptyAe2) {
        recordWindow(pos, container, allowEmptyAe2);
    }

    /** 只有本次开窗实际写入快照才算完成。已有缓存、部分同步和无有效储物格都不能代替本次盘点。 */
    public boolean recordInspectedInventory(BlockPos3 pos, Container container) {
        return ChestWindowSync.received(container)
                && recordWindow(pos, container, false);
    }

    private boolean recordWindow(BlockPos3 pos, Container container, boolean allowEmptyAe2) {
        if (pos == null || container == null) return false;
        if (WorldStation.isVirtualBackpackPos(pos) && !BackpackStorageBridge.crafting(pos)) return false;
        if (StorageAccessConfig.get().isManuallyBlocked(pos)) return false;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.theWorld != null) {
            ensureDiskCacheLoaded(mc);
        }
        if (recordOpenItemHolder(container)) return false;
        if (UnifiedStorageBridge.isAe2MonitorableContainer(container)) {
            // A single peek cannot establish a complete ME listing. Only callers that have
            // settled the current packet stream may publish a network view.
            if (allowEmptyAe2) recordSyncedAe2(pos, container, UnifiedStorageBridge.readAe2Snapshot(mc, container));
            return false;
        }
        // 严禁用 GUI 容器槽位覆盖客户端原生同步的 StorageDrawers / 木桶 / GT 数字箱
        // （例如 Shift+右键打开的 ContainerDrawers 含有升级槽，且 SlotStorage 数量会被 S30 数据包有符号字节截断！）
        TileEntity liveStorageTe = (mc != null && mc.theWorld != null)
                ? mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) : null;
        if (UnifiedStorageBridge.isDrawerControllerOrSlave(liveStorageTe)
                || liveStorageTe != null && (StorageTilePolicy.excluded(liveStorageTe.getClass().getName())
                || GtMachineInspector.transitHopper(mc.theWorld, pos, liveStorageTe))) return false;
        if (UnifiedStorageBridge.isGtDigitalTank(liveStorageTe)) {
            if (!com.gtnhrts.compat.GtStorageTank.matchesWindow(container, liveStorageTe)) return false;
            UnifiedStorageBridge.TankReading reading = UnifiedStorageBridge.readTank(liveStorageTe);
            if (!reading.known()) return false;
            net.minecraftforge.fluids.FluidStack fs = reading.contents();
            boolean hasFluid = fs != null && fs.getFluid() != null && fs.amount > 0;
            boolean synced = ChestWindowSync.received(container);
            if (!com.gtnhrts.compat.GtStorageTank.canAcceptSnapshot(true, synced, hasFluid)) return false;
            Map<ItemKey, Integer> tankCounts = new LinkedHashMap<>();
            if (hasFluid) {
                ItemKey fk = ItemKeyAdapter.fromFluid(fs);
                if (fk != null) tankCounts.put(fk, Math.min(UnifiedStorageBridge.MAX_SAFE_READ_COUNT, fs.amount));
            }
            VirtualMachineShadowManager.get().onRealOutputContainerObserved(pos, tankCounts, null, 0);
            if (ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)) return false;
            cacheStorageSnapshot(pos, null, tankCounts, 0, System.currentTimeMillis(),
                    Source.WINDOW, storageTileKey(liveStorageTe), Collections.emptyMap(),
                    !hasFluid || !tankCounts.isEmpty(), hasFluid ? fs.amount : 0);
            if (!stations.containsKey(pos) && !allDiscoveredStations.containsKey(pos)) {
                WorldStation ws = WorldStation.storage(pos, UnifiedStorageBridge.getGtDigitalStorageName(liveStorageTe));
                stations.put(pos, ws);
                allDiscoveredStations.putIfAbsent(pos, ws);
            }
            flushStorageCacheIfNeeded(false);
            return true;
        }
        if (UnifiedStorageBridge.isGtDigitalChest(liveStorageTe) && liveStorageTe == RemoteMteGuiProbe.actionTile(container)) {
            if (!allowsLocalStorage(mc.theWorld, pos, null)) return false;
            var stock = RemoteMteGuiProbe.digitalStock(container);
            if (stock == null) return false;
            acceptDigitalChest(pos, liveStorageTe, stock, System.currentTimeMillis(), Source.MTEGUI);
            flushStorageCacheIfNeeded(false);
            return true;
        }
        if (StorageDrawerBridge.isClientSyncedStorage(liveStorageTe)
                || container.getClass().getName().startsWith("com.jaquadro.minecraft.storagedrawers.")) {
            if (liveStorageTe != null && !liveStorageTe.isInvalid()) {
                tryImportClientSyncedStorageTile(pos, liveStorageTe);
                bumpStorageRevision();
                flushStorageCacheIfNeeded(false);
            }
            return false;
        }
        if (!OpeningInventory.validBarrelWindow(container, liveStorageTe, pos)) return false;
        List<Slot> verifiedSlots = null;
        if (CompartmentProxyHelper.isBinnieContainer(container)) {
            if (!CompartmentProxyHelper.matchesBinnieTargetTile(container, liveStorageTe)
                    || !(liveStorageTe instanceof IInventory inventory)) return false;
            // Count the same full set used for withdrawal, including slots on inactive tabs.
            var slots = ContainerSlotAdapter.inspect(container, null, liveStorageTe);
            if (!com.gtnhrts.interaction.window.BinnieSyncPolicy.isFullSlotRegistrationComplete(
                    slots.playerSlots.size(), slots.storageSlots.size(), inventory.getSizeInventory(),
                    ChestWindowSync.received(container))) return false;
            verifiedSlots = slots.storageSlots;
        } else if (CompartmentProxyHelper.isCraftingStationContainer(container)) {
            verifiedSlots = CompartmentProxyHelper.verifyProxyWindowForRecord(container, liveStorageTe);
            if (verifiedSlots == null) return false;
        }
        Map<ItemKey, Integer> counts = new LinkedHashMap<>();
        int freeSlots = 0;
        int totalStorageSlots = 0;
        Map<ItemKey, ItemStack> partial = new LinkedHashMap<>();
        Iterable<?> slotSource = verifiedSlots != null ? verifiedSlots : container.inventorySlots;
        for (Object obj : slotSource) {
            if (!(obj instanceof Slot)) continue;
            Slot slot = (Slot) obj;
            if (verifiedSlots == null && !ContainerSlotAdapter.isCountableStorageSlot(slot)) {
                continue;
            }
            totalStorageSlots++;
            ItemStack st = slot.getStack();
            if (st == null || st.stackSize <= 0) {
                freeSlots++;
            } else {
                addStackAndContainedFluid(counts, st, st.stackSize);
                rememberPartial(partial, st);
            }
        }
        if (totalStorageSlots == 0) return false;
        // 单槽更新可能先到。有一叠可见也不能证明整箱已经同步。
        if (ChestWindowSync.waiting(container)) return false;
        BlockPos3 paired = liveStorageTe == null ? null : currentPartner(mc.theWorld, pos, liveStorageTe);
        if (paired != null && totalStorageSlots <= 27) return false;
        if (liveStorageTe != null && liveStorageTe.getClass() == net.minecraft.tileentity.TileEntityChest.class
                && totalStorageSlots != (paired == null ? 27 : 54)) return false;
        StorageAccessConfig.get().rememberChestPartner(pos, paired);
        if (StorageAccessConfig.get().isManuallyBlocked(pos)) return false;
        VirtualMachineShadowManager.get().onRealOutputContainerObserved(pos, counts, null, 0);
        if (ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos, paired, null)) return false;
        cacheStorageSnapshot(pos, paired, counts, freeSlots, System.currentTimeMillis(),
                Source.WINDOW, storageTileKey(liveStorageTe), partial, !counts.isEmpty() || freeSlots == totalStorageSlots);
        if (!stations.containsKey(pos) && !allDiscoveredStations.containsKey(pos)) {
            WorldStation ws = WorldStation.storage(pos, RtsI18n.tr("gtnhrts.station.storage", "Storage"));
            stations.put(pos, ws);
            allDiscoveredStations.putIfAbsent(pos, ws);
        }
        flushStorageCacheIfNeeded(false);
        return true;
    }

    /** 手动短暂打开同一个终端时，只验证原记录，不能用尚未收齐的库存分包发布新库存。 */
    public boolean matchesObservedAe2(BlockPos3 pos, Container open, UnifiedStorageBridge.Ae2Snapshot snapshot) {
        if (pos == null || storageFreeSlots.getOrDefault(pos, -1) != 9999 || !storageContents.containsKey(pos))
            return false;
        return readNetwork(pos, open, snapshot, true);
    }

    /** Revalidate ownership at publication. The revision is tied to this particular GUI update. */
    public boolean recordSyncedAe2(BlockPos3 pos, Container open, UnifiedStorageBridge.Ae2Snapshot snapshot) {
        return readNetwork(pos, open, snapshot, false);
    }

    private boolean readNetwork(BlockPos3 pos, Container open, UnifiedStorageBridge.Ae2Snapshot snapshot,
                                boolean compareOnly) {
        Minecraft mc = Minecraft.getMinecraft();
        if (pos == null || snapshot == null || !snapshot.available()
                || !pos.equals(UnifiedStorageBridge.openedTerminal(mc, open, null))
                || StorageAccessConfig.get().isManuallyBlocked(pos)) return false;
        ensureDiskCacheLoaded(mc);
        var live = UnifiedStorageBridge.readAe2Snapshot(mc, open);
        if (!live.available() || live.inventoryRevision() != snapshot.inventoryRevision()) return false;
        boolean wireless = AE2_WIRELESS_POS.equals(pos);
        TileEntity tile = wireless ? null : mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        if (wireless) {
            Object link = UnifiedStorageBridge.openedWirelessLink(open);
            if (link == null || compareOnly && !Objects.equals(wirelessLink, link)) return false;
            if (!compareOnly) checkWirelessLink(link);
        } else if (!UnifiedStorageBridge.isAe2TerminalOrChest(tile)) return false;
        if (compareOnly) {
            if (!wireless && (!wiredHosts.containsKey(pos) || wiredHosts.get(pos).get() != tile
                    || ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos))) return false;
            if (observedAe2Grids.get(pos) != UnifiedStorageBridge.clientGrid(open)
                    || !ae2Fluids(pos).equals(live.fluids())) return false;
        }

        Map<ItemKey, Integer> counts = new LinkedHashMap<>();
        Map<ItemKey, ItemStack> partial = new LinkedHashMap<>();
        for (var entry : live.entries()) {
            addStackAndContainedFluid(counts, entry.template, entry.count);
            if (!compareOnly && entry.count > 0) rememberPartial(partial, entry.template);
        }
        mergeNetworkFluids(counts, live.fluids());
        if (compareOnly) return ItemKey.sameObservedStock(counts, storageContents.get(pos));
        if (!wireless) {
            VirtualMachineShadowManager.get().onRealOutputContainerObserved(pos, counts, null, 0);
            if (ProductionLineStore.get().isBlockedFromPublicStorageFetch(pos)) {
                invalidateAe2Snapshot(pos);
                return true;
            }
        }
        publishNetwork(pos, UnifiedStorageBridge.clientGrid(open), counts, partial, live.fluids(),
                storageTileKey(tile), System.currentTimeMillis());
        if (tile != null) wiredHosts.put(pos, new java.lang.ref.WeakReference<>(tile));
        WorldStation ws = wireless ? wirelessStorage(mc.thePlayer) : WorldStation.aeTerminal(pos,
                RtsI18n.tr("gtnhrts.station.ae2_terminal", "AE2 ME Storage"),
                UnifiedStorageBridge.isAe2CraftingTerminal(tile));
        allDiscoveredStations.put(pos, ws);
        if (StorageAccessConfig.get().isPublicStationPermitted(ws, currentPlayerFeet())) stations.put(pos, ws);
        else stations.remove(pos);
        return true;
    }

    static void mergeNetworkFluids(Map<ItemKey, Integer> counts, Map<ItemKey, Long> nativeFluids) {
        nativeFluids.forEach((key, amount) -> {
            if (key.isFluid() && amount > 0) counts.merge(key, (int) Math.min(1_000_000_000L, amount),
                    (a, b) -> (int) Math.min(1_000_000_000L, (long) a + b));
        });
    }

    void publishNetwork(BlockPos3 pos, Object grid, Map<ItemKey, Integer> counts, Map<ItemKey, ItemStack> partial,
                        String tile, long sampled) {
        publishNetwork(pos, grid, counts, partial, Map.of(), tile, sampled);
    }

    void publishNetwork(BlockPos3 pos, Object grid, Map<ItemKey, Integer> counts, Map<ItemKey, ItemStack> partial,
                        Map<ItemKey, Long> fluids, String tile, long sampled) {
        // 旧分组不能证明当前连线。第一个实时读数取代旧组，避免旧入口把已耗尽的材料再算一次。
        Object oldGrid = observedAe2Grids.get(pos);
        if (oldGrid instanceof StorageCacheStore.RememberedGrid) {
            for (var peer : new ArrayList<>(observedAe2Grids.keySet()))
                if (!pos.equals(peer) && observedAe2Grids.get(peer) == oldGrid) invalidateAe2Snapshot(peer);
        }
        // 保留每个入口自己的巡查时间和权限，但同一已知网络只保留一份最新的内容。
        // 最新入口失电、越界或被移除后，旧入口也不能把已经取空的材料重新交给规划器。
        if (grid != null) {
            long newest = sampled;
            for (var peer : observedAe2Grids.entrySet()) {
                if (peer.getValue() != grid) continue;
                long seen = storageLastUpdatedMs.getOrDefault(peer.getKey(), 0L);
                if (seen > newest) {
                    newest = seen;
                    counts = storageContents.get(peer.getKey());
                    partial = partialCells.getOrDefault(peer.getKey(), Map.of());
                    fluids = ae2Fluids(peer.getKey());
                }
            }
        }
        cacheStorageSnapshot(pos, null, counts, 9999, sampled, Source.WINDOW, tile, partial);
        ae2Fluids.put(pos, fluids);
        if (grid == null) observedAe2Grids.remove(pos);
        else {
            observedAe2Grids.put(pos, grid);
            for (var peer : observedAe2Grids.entrySet()) {
                if (peer.getValue() != grid || peer.getKey().equals(pos)) continue;
                storageContents.put(peer.getKey(), counts);
                ae2Fluids.put(peer.getKey(), fluids);
                if (partial.isEmpty()) partialCells.remove(peer.getKey());
                else partialCells.put(peer.getKey(), partial);
            }
        }
        // A newly read endpoint can change which copy contributes even if its own quantity is unchanged.
        bumpStorageRevision();
    }

    /** Legacy content comparison only. Matching quantities never prove network identity. */
    public static boolean isSameAe2NetworkSnapshot(Map<ItemKey, Integer> a, Map<ItemKey, Integer> b) {
        return a != null && !a.isEmpty() && ItemKey.sameObservedStock(a, b);
    }

    /** Bug #115：将某个存储容器（例如插有只读创造元件的 AE2 终端）标记为拒绝存入，直至重置。 */
    public void markStorageReadOnlyForDeposit(BlockPos3 pos) {
        if (pos != null) {
            readOnlyDepositStorages.add(pos);
        }
    }

    /** 拒存的是已打开的整箱。只记录实际点击的一半，另一半拆开后不再继承这次拒存。 */
    private boolean readOnlyForDeposit(BlockPos3 pos) {
        if (readOnlyDepositStorages.isEmpty()) return false;
        if (readOnlyDepositStorages.contains(pos)) return true;
        var partner = StorageAccessConfig.get().chestPartner(pos);
        return partner != null && readOnlyDepositStorages.contains(partner);
    }

    /** 零空槽也可能有半组可合并，但只读、产线专属和越界仓库不能参与。 */
    public boolean acceptsTerminalDeposit(BlockPos3 pos, BlockPos3 feet) {
        boolean openable = !AE2_WIRELESS_POS.equals(pos) || (Minecraft.getMinecraft() != null
                && UnifiedStorageBridge.canOpenWirelessStorage(Minecraft.getMinecraft().thePlayer));
        return acceptsTerminalDeposit(pos, feet, openable);
    }

    boolean acceptsTerminalDeposit(BlockPos3 pos, BlockPos3 feet, boolean openable) {
        StorageAccessConfig access = StorageAccessConfig.get();
        return pos != null && !readOnlyForDeposit(pos)
                && !WorldStation.isVirtualBackpackPos(pos)
                && (!AE2_WIRELESS_POS.equals(pos) || openable)
                && access.isStorageWritable(pos, feet) && access.canPutDirectly(pos);
    }

    /** 返回上次扫描/打开该箱子时观测到的精确空槽位数量；若未知则返回 -1。 */
    public int getKnownFreeSlots(BlockPos3 pos) {
        if (pos == null || readOnlyForDeposit(pos)
                || !StorageAccessConfig.get().isStorageWritable(pos, currentPlayerFeet())) return 0;
        Integer v = storageFreeSlots.get(pos);
        return v != null ? v : -1;
    }

    /**
     * 玩家主物品栏 + 所有可读已缓存存储箱的零克隆只读聚合视图（250ms TTL + 背包槽位快照校验）。
     * 非常适合绝不修改返回 Map 的 UI / HUD 高频库存查询。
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
     * 将玩家主物品栏与所有已缓存存储箱汇总为统一的可用库存映射表（包含固体物品及流体单元内的流体）。
     * 采用短 TTL（250ms）+ 背包槽位快照 + {@link StorageAccessConfig#getRevision()} 版本缓存，
     * 避免高频查询时反复扫描 36 个玩家槽位、格式化状态字符串或遍历数百个容器。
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
        boolean inventoryChanged = updateInventorySnapshot(inv);
        int accessRev = StorageAccessConfig.get().getRevision();
        // 工作区边缘相差一格或上下楼层都会改变可取范围。

        World effWorld = world != null ? world : (player != null ? player.worldObj : null);
        refreshSyncedStockIfDue(effWorld, feet, now);

        if (cachedAvailableStock != null
                && (now - cachedAvailableStockAtMs) < STOCK_CACHE_TTL_MS
                && cachedStockStorageRev == storageRevision
                && !inventoryChanged
                && cachedStockAccessRev == accessRev
                && Objects.equals(cachedStockFeet, feet)) {
            return;
        }

        // 实时刷新客户端可直接读取的随身/穿戴背包 NBT 内容，确保库存计数始终最新（Bug #14）
        if (player != null) {
            refreshVirtualCarriedBackpacks(player);
        }
        Map<ItemKey, Integer> total = new LinkedHashMap<>(inventoryCounts);
        addReadableStorage(total, feet);
        StorageAccessConfig sac = StorageAccessConfig.get();
        // 将已发现且未拉黑的匠魂冶炼炉内部同步到客户端的熔融金属流体计入可用库存，并同步刷新各座冶炼炉的独立炉缸余量快照（FIX-018b）
        if (effWorld != null && TinkersRecipeBridge.isSmelteryAvailable()) {
            for (Map.Entry<BlockPos3, WorldStation> entry : new ArrayList<>(stations.entrySet())) {
                WorldStation st = entry.getValue();
                if (st == null || st.type != StationType.TIC_SMELTERY || !sac.isPublicStationPermitted(st, feet)) continue;
                Map<ItemKey, Integer> tankFluids = refreshSmelteryStock(effWorld, st).getSmelteryFluids();
                for (Map.Entry<ItemKey, Integer> fe : tankFluids.entrySet()) {
                    total.merge(fe.getKey(), fe.getValue(), (a, b) -> (int) Math.min(1_000_000_000L, (long) a + b));
                }
            }
        }

        cachedAvailableStock = total;
        cachedAvailableStockReadOnly = Collections.unmodifiableMap(total);
        cachedAvailableStockAtMs = now;
        cachedStockStorageRev = storageRevision;
        cachedStockAccessRev = accessRev;
        cachedStockFeet = feet;
    }

    /**
     * 只用于判断走回开工地点能否补齐材料。读取现有缓存，按当前名单重新过滤，
     * 不写入玩家当前位置的库存缓存，也不把仓库中的物品当作已经取到手。
     */
    public Map<ItemKey, Integer> estimateStockAt(EntityPlayerSP player, BlockPos3 origin) {
        Map<ItemKey, Integer> stock = collectPlayerInventoryStock(player);
        if (origin != null) addReadableStorage(stock, origin);
        return stock;
    }

    /** 自动化管道和木桶的同步包可能晚于背包到账。终端与合成共用原来的刷新间隔。 */
    private void refreshSyncedStockIfDue(World world, BlockPos3 feet, long now) {
        if (world == null || feet == null || now - lastClientSyncedRefreshMs < CLIENT_SYNCED_REFRESH_TTL_MS) return;
        lastClientSyncedRefreshMs = now;
        refreshNearbyClientSyncedStorages(world, feet);
    }

    /** 终端与下方背包分开计数，只列出当前工作区允许取出的仓储。 */
    public Map<ItemKey, Integer> terminalStock() {
        BlockPos3 feet = currentPlayerFeet();
        if (feet != null) refreshSyncedStockIfDue(Minecraft.getMinecraft().theWorld, feet, System.currentTimeMillis());
        Map<ItemKey, Integer> result = new LinkedHashMap<>();
        addReadableStorage(result, feet, ServerUtilitiesClaims.previewArea());
        return result;
    }

    /** 只供界面显示。仍然经过双箱、名单、产线、存取开关和网络去重，与实时库存二选一。 */
    public Map<ItemKey, Integer> previewStock(EntityPlayerSP player) {
        var live = getAvailableStockReadOnly(player);
        var estimate = ServerUtilitiesClaims.previewArea();
        if (estimate == null || player == null) return live;
        Map<ItemKey, Integer> total = new LinkedHashMap<>(inventoryCounts);
        addReadableStorage(total, InputOverrideHandler.getPlayerFeet(player), estimate);
        return Collections.unmodifiableMap(total);
    }

    private void addReadableStorage(Map<ItemKey, Integer> total, BlockPos3 feet) {
        addReadableStorage(total, feet, null);
    }

    private void addReadableStorage(Map<ItemKey, Integer> total, BlockPos3 feet, WorkChunks estimate) {
        visitReadableStorage(feet, estimate, Map.of(), (pos, items) ->
                items.forEach((key, count) -> ItemKey.mergeStock(total, key, count)));
    }

    /**
     * 读取指定匠魂冶炼炉控制器当前同步到客户端的炉缸熔融金属列表，
     * 映射为统一的冶炼炉流体 {@link ItemKey} -> 毫桶（mB）余量表（带 10 亿上界防溢出保护）。
     */
    /** Molten targets are delivered to the smeltery. Recovery uses the same location as planning. */
    public int countAccessibleMelt(Minecraft mc, ItemKey target) {
        if (mc.theWorld == null || !TinkersRecipeBridge.isSmelteryAvailable()) return 0;
        BlockPos3 feet = new BlockPos3((int) Math.floor(mc.thePlayer.posX), (int) Math.floor(mc.thePlayer.posY),
                (int) Math.floor(mc.thePlayer.posZ));
        long amount = 0;
        for (var st : stations.values()) {
            if (st.type != StationType.TIC_SMELTERY || !StorageAccessConfig.get().isPublicStationPermitted(st, feet)
                    || !mc.theWorld.blockExists(st.pos.x, st.pos.y, st.pos.z)) continue;
            amount += readLiveSmelteryFluidStock(mc.theWorld.getTileEntity(st.pos.x, st.pos.y, st.pos.z))
                    .getOrDefault(target, 0);
        }
        return (int) Math.min(Integer.MAX_VALUE, amount);
    }

    private WorldStation refreshSmelteryStock(World world, WorldStation station) {
        BlockPos3 p = station.pos;
        TileEntity te = world.blockExists(p.x, p.y, p.z) ? world.getTileEntity(p.x, p.y, p.z) : null;
        var fluids = readLiveSmelteryFluidStock(te);
        if (station.isSmelteryFluidInventoryKnown() && station.getSmelteryFluids().equals(fluids)) return station;
        WorldStation refreshed = WorldStation.ticSmeltery(p, fluids);
        stations.replace(p, refreshed);
        allDiscoveredStations.replace(p, refreshed);
        cachedAvailableStock = null;
        return refreshed;
    }

    private static Map<ItemKey, Integer> readLiveSmelteryFluidStock(TileEntity te) {
        if (te == null) return Collections.emptyMap();
        Map<ItemKey, Integer> tankFluids = new LinkedHashMap<>();
        for (net.minecraftforge.fluids.FluidStack fs : TinkersRecipeBridge.getSmelteryFluids(te)) {
            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                ItemKey fk = ItemKeyAdapter.fromSmelteryFluid(fs);
                if (fk != null) {
                    tankFluids.merge(fk, fs.amount, (a, b) -> (int) Math.min(1_000_000_000L, (long) a + b));
                }
            }
        }
        return tankFluids;
    }

    private boolean updateInventorySnapshot(InventoryPlayer inventory) {
        ItemStack[] slots = inventory == null ? null : inventory.mainInventory;
        int size = ProductionInventory.limit(slots);
        boolean changed = inventorySlotsSnapshot.length != size;
        if (changed) inventorySlotsSnapshot = new ItemStack[size];
        for (int i = 0; i < size; i++) {
            if (!ItemStack.areItemStacksEqual(inventorySlotsSnapshot[i], slots[i])) {
                inventorySlotsSnapshot[i] = ItemStack.copyItemStack(slots[i]);
                changed = true;
            }
        }
        if (!changed) return false;
        // 即使物品种类和数量不变，背包换槽或内容 NBT 变化也要刷新虚拟仓库。
        inventoryCounts = carriedStock(inventorySlotsSnapshot);
        return true;
    }

    /** 扫描并更新 {@code player} 随身携带或穿戴的所有背包的虚拟站点及实时 NBT 库存内容（Bug #14）。 */
    public synchronized void refreshVirtualCarriedBackpacks(EntityPlayerSP player) {
        if (player == null) return;
        portableGrids = BackpackStorageBridge.portableGrids(player);
        java.util.Set<BlockPos3> activeVirtual = new java.util.HashSet<>();
        var carried = BackpackStorageBridge.scanPlayerBackpacks(player);
        var bags = BackpackStorageBridge.available(carried, BackpackRules.CRAFT);
        for (var bag : carried) {
            if (!bag.model.equals(BackpackStorageBridge.at(bag.virtualPos))) invalidateBackpack(bag.virtualPos);
        }
        BackpackStorageBridge.index(carried);
        long nowMs = System.currentTimeMillis();
        for (BackpackStorageBridge.CarriedBackpack bag : bags) {
            activeVirtual.add(bag.virtualPos);
            WorldStation st = WorldStation.storage(bag.virtualPos, bag.displayName);
            allDiscoveredStations.put(bag.virtualPos, st);
            stations.put(bag.virtualPos, st);
            int free = BackpackStorageBridge.freeSlots(bag);
            if (free >= 0 && !Objects.equals(storageFreeSlots.put(bag.virtualPos, free), free)) bumpStorageRevision();
            if (bag.clientNbtReadable && bag.liveContents != null) {
                if (!ItemKey.sameObservedStock(bag.liveContents, storageContents.get(bag.virtualPos))) {
                    partialCells.remove(bag.virtualPos);
                    storageContents.put(bag.virtualPos, new LinkedHashMap<>(bag.liveContents));
                    bumpStorageRevision();
                }
                storageLastUpdatedMs.put(bag.virtualPos, nowMs);
            }
        }
        // 站点在重扫前会被清空，旧槽位可能只留在库存或容量缓存里。
        boolean removed = pruneBackpacks(activeVirtual, stations, allDiscoveredStations, storageContents,
                storageFreeSlots, storageLastUpdatedMs, partialCells, observations);
        if (removed) bumpStorageRevision();
    }

    @SafeVarargs
    static boolean pruneBackpacks(Set<BlockPos3> active, Map<BlockPos3, ?>... indexes) {
        boolean changed = false;
        for (Map<BlockPos3, ?> index : indexes) {
            changed |= index.keySet().removeIf(pos -> WorldStation.isVirtualBackpackPos(pos) && !active.contains(pos));
        }
        return changed;
    }

    public synchronized void invalidateBackpack(BlockPos3 pos) {
        if (!WorldStation.isVirtualBackpackPos(pos)) return;
        stations.remove(pos);
        allDiscoveredStations.remove(pos);
        invalidateStorageSnapshot(pos);
    }

    public int freeCraftingBagSlots() {
        int slots = 0;
        for (var pos : BackpackStorageBridge.positions()) {
            int free = storageFreeSlots.getOrDefault(pos, 0);
            if (free <= 0 || !BackpackStorageBridge.crafting(pos) || readOnlyForDeposit(pos)) continue;
            var access = StorageAccessConfig.get();
            if (access.isStorageReadable(pos, null) && access.isStorageWritable(pos, null))
                slots += free;
        }
        return slots;
    }

    public Map<ItemKey, Integer> collectPlayerInventoryStock(EntityPlayerSP player) {
        return carriedStock(player == null ? null : player.inventory.mainInventory);
    }

    private static Map<ItemKey, Integer> carriedStock(ItemStack[] slots) {
        int end = ProductionInventory.limit(slots);
        // 普通库存无需分装信息。仅在背包里有实装 GT 大单元时，连同同液的普通单元一起记录。
        Set<String> largeFluids = null;
        for (int i = 0; i < end; i++) {
            ItemStack stack = slots[i];
            if (stack == null || stack.stackSize != 1 || !ItemKeyAdapter.isGtLargeFluidCell(stack)) continue;
            var fluid = ItemKeyAdapter.getContainedFluid(stack);
            if (fluid == null || fluid.getFluid() == null || fluid.amount <= 0
                    || fluid.amount > ItemKeyAdapter.getContainerCapacity(stack)) continue;
            if (largeFluids == null) largeFluids = new HashSet<>();
            largeFluids.add(fluid.getFluid().getName());
        }
        Map<ItemKey, Integer> inv = new LinkedHashMap<>();
        for (int i = 0; i < end; i++) {
            ItemStack st = slots[i];
            if (st != null) addStackAndContainedFluid(inv, st, st.stackSize, largeFluids);
        }
        return inv;
    }

    public static void addStackAndContainedFluid(Map<ItemKey, Integer> counts, ItemStack stack, int totalCount) {
        addStackAndContainedFluid(counts, stack, totalCount, null);
    }

    private static void addStackAndContainedFluid(Map<ItemKey, Integer> counts, ItemStack stack, int totalCount,
                                                 Set<String> largeFluids) {
        if (stack == null || totalCount <= 0) return;
        // Bug #10 & FIX-010：绝不将彻底无法完成 1 次合成的损坏工具（或濒临损坏的匠魂工具）计入可用库存，
        // 同时允许剩余 1..4 次单格合成寿命的普通 GT 元工具在单批保护下自然用尽，杜绝残血工具堆满背包！
        if (ToolSet1710.isUnusableForCrafting(stack)) {
            return;
        }
        ItemKey key = ItemKeyAdapter.fromStack(stack);
        if (key != null) {
            if (stack.getMaxStackSize() == 1) {
                int uses = ToolSet1710.remainingCraftUses(stack);
                if (uses == 0 && ToolSet1710.canCompleteSingleGtContainerCraft(stack)) uses = 1;
                if (uses >= 0) key = key.withCraftUses((int) Math.min(Integer.MAX_VALUE, (long) uses * totalCount));
            }
            if (key.registryId.contains("#fluid=") && ItemKeyAdapter.isBulkFluidCarrier(stack)) {
                var held = ItemKeyAdapter.getContainedFluid(stack);
                if (held != null && held.tag == null) {
                    key = key.withBulkContents(ItemKeyAdapter.getContainerCapacity(stack), held.amount, totalCount);
                }
            }
            ItemKey.mergeStock(counts, key, totalCount);
        }
        // 便携 GT 储罐计入可用流体，不抵扣空通用单元。专用设备组件仍只按物品计数。
        if (ItemKeyAdapter.canSupplyMachineFluid(stack)) {
            net.minecraftforge.fluids.FluidStack contained = ItemKeyAdapter.getContainedFluid(stack);
            if (contained != null && contained.getFluid() != null && contained.amount > 0) {
                ItemKey fluidKey = ItemKeyAdapter.fromFluid(contained);
                if (fluidKey != null) {
                    int flAmt = (int) Math.min(1_000_000_000L, (long) contained.amount * (long) totalCount);
                    if (largeFluids != null && largeFluids.contains(contained.getFluid().getName())) {
                        if (totalCount == 1 && ItemKeyAdapter.isGtLargeFluidCell(stack)
                                && contained.amount <= ItemKeyAdapter.getContainerCapacity(stack)) {
                            fluidKey = fluidKey.withCarriedGtCell(contained.amount);
                        } else if (contained.amount <= 1000 && !ItemKeyAdapter.isDedicatedFluidComponentStack(stack)) {
                            fluidKey = fluidKey.withCarriedCell(contained.amount, totalCount, false);
                        }
                    }
                    ItemKey.mergeStock(counts, fluidKey, flAmt);
                }
            }
        }
    }

    /**
     * 纯 Java、无头安全的存储容器择优选择器（零 Minecraft 类依赖）。
     * 严格尊重玩家实时坐标（绝不舍近求远穿过整个基地去开远箱子），
     * 将随身 AE2 无线终端与随身/穿戴背包（{@code y = -1100}）视为零走位的 Tier 0 最高优存储，
     * 在局部箱阵容差范围（{@value #LOCAL_CLUSTER_TOLERANCE} 格）内按单次开箱可凑齐的多物品种数择优，
     * 并在附近箱子能严格满足更多必需物品时将容差放宽至 {@value #MULTI_MANDATORY_CLUSTER_TOLERANCE} 格，实现“开 1 个箱子胜过开 2 个箱子”！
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
            public final int matchingItemTypes;

            public DepositCandidate(BlockPos3 pos, int freeSlots) {
                this(pos, freeSlots, 0);
            }

            public DepositCandidate(BlockPos3 pos, int freeSlots, int matchingItemTypes) {
                this.pos = pos;
                this.freeSlots = freeSlots;
                this.matchingItemTypes = Math.max(0, matchingItemTypes);
            }
        }

        private StorageSelector() {}

        public static BlockPos3 selectBestFetch(List<FetchCandidate> candidates, BlockPos3 playerFeet) {
            if (candidates == null || candidates.isEmpty()) return null;

            // Tier 0：零走位随身虚拟存储（AE2 无线终端 + 位于 y=-1100 的随身/穿戴背包）
            FetchCandidate bestZeroWalk = null;
            for (FetchCandidate c : candidates) {
                if (c == null || c.pos == null || !WorldStation.isZeroWalkVirtualStorage(c.pos)) continue;
                if (bestZeroWalk == null) {
                    bestZeroWalk = c;
                    continue;
                }
                boolean cIsAe2 = WorldStation.AE2_WIRELESS_POS.equals(c.pos);
                boolean bestIsAe2 = WorldStation.AE2_WIRELESS_POS.equals(bestZeroWalk.pos);
                if (WorldStation.isVirtualBackpackPos(c.pos) && WorldStation.isVirtualBackpackPos(bestZeroWalk.pos)) {
                    int order = BackpackStorageBridge.compare(c.pos, bestZeroWalk.pos);
                    if (order < 0) bestZeroWalk = c;
                    if (order != 0) continue;
                }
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
                double d = Math.sqrt(ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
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
                double d = Math.sqrt(ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
                if (d > tightCutoff + 1.0E-6D) continue;
                if (isBetterFetchWithinCluster(c, d, best, bestDist)) {
                    best = c;
                    bestDist = d;
                }
            }

            // 智能同仓房宽容度（<= minDist + 8.0m）：若同一储物间内稍远几步的箱子能够比最近箱子
            // 严格满足更多种类的必需材料，则优先走几步一次拿齐（开 1 次箱子远快于开 2 次箱子）！
            int tightMandatory = best != null ? best.mandatoryMatches : 0;
            for (FetchCandidate c : candidates) {
                if (c == null || c.pos == null) continue;
                double d = Math.sqrt(ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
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
            return selectBestDeposit(candidates, playerFeet, preferredMinFreeSlots, StorageAccessConfig.get());
        }

        /** A merge-only chest can outrank a chest with open slots only with a higher explicit priority. */
        public static BlockPos3 considerMergeOnly(BlockPos3 open, List<DepositCandidate> mergeOnly,
                                                   BlockPos3 feet, StorageAccessConfig access) {
            BlockPos3 merge = selectBestDeposit(mergeOnly, feet, 1, access);
            return access.compareDepositPriority(merge, open) < 0 ? merge : open;
        }

        /** Only compare available destinations. Keep the existing routing/merge heuristic within one priority. */
        static BlockPos3 selectBestDeposit(List<DepositCandidate> candidates, BlockPos3 playerFeet,
                                           int preferredMinFreeSlots, StorageAccessConfig access) {
            return selectBestDeposit(candidates, playerFeet, preferredMinFreeSlots, access, false);
        }

        public static BlockPos3 selectByproductDeposit(List<DepositCandidate> candidates, BlockPos3 playerFeet,
                                                      StorageAccessConfig access) {
            return selectBestDeposit(candidates, playerFeet, 1, access, true);
        }

        private static BlockPos3 selectBestDeposit(List<DepositCandidate> candidates, BlockPos3 playerFeet,
                                                    int preferredMinFreeSlots, StorageAccessConfig access,
                                                    boolean byproduct) {
            if (candidates == null || candidates.isEmpty()) return null;
            List<DepositCandidate> ample = new ArrayList<>();
            List<DepositCandidate> fallback = new ArrayList<>();
            int minAmple = Math.max(1, preferredMinFreeSlots);
            int bestPriority = Integer.MIN_VALUE;
            boolean matching = false;
            BlockPos3 wireless = null;
            for (DepositCandidate c : candidates) {
                if (c == null || c.pos == null || c.freeSlots <= 0) continue;
                if (WorldStation.isVirtualBackpackPos(c.pos)) continue;
                int priority = access.depositPriority(c.pos);
                // A single byproduct belongs with its kind even outside the nearest room.
                boolean sameKind = byproduct && c.matchingItemTypes > 0;
                if (priority < bestPriority || priority == bestPriority && matching && !sameKind) continue;
                if (priority != bestPriority || matching != sameKind) {
                    bestPriority = priority;
                    matching = sameKind;
                    ample.clear();
                    fallback.clear();
                    wireless = null;
                }
                if (WorldStation.AE2_WIRELESS_POS.equals(c.pos)) {
                    wireless = c.pos;
                    continue;
                }
                if (c.freeSlots >= minAmple) {
                    ample.add(c);
                } else {
                    fallback.add(c);
                }
            }
            if (wireless != null) return wireless;
            List<DepositCandidate> pool = !ample.isEmpty() ? ample : fallback;
            if (pool.isEmpty()) return null;

            double minDist = Double.MAX_VALUE;
            int maxAffinityInRoom = 0;
            for (DepositCandidate c : pool) {
                double d = Math.sqrt(ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
                if (d < minDist) minDist = d;
            }
            double affinityCutoff = minDist + 6.0D;
            for (DepositCandidate c : pool) {
                double d = Math.sqrt(ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
                if (d <= affinityCutoff + 1.0E-6D && c.matchingItemTypes > maxAffinityInRoom) {
                    maxAffinityInRoom = c.matchingItemTypes;
                }
            }
            double clusterCutoff = maxAffinityInRoom > 0 ? affinityCutoff : (minDist + 2.0D);
            DepositCandidate best = null;
            double bestDist = Double.MAX_VALUE;
            for (DepositCandidate c : pool) {
                double d = Math.sqrt(ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
                if (d > clusterCutoff + 1.0E-6D) continue;
                boolean better;
                if (best == null) {
                    better = true;
                } else if (!byproduct && c.matchingItemTypes != best.matchingItemTypes) {
                    // [FIX-074]：同仓房范围内优先存入已包含同类物品的箱子，实现自动归类堆叠
                    better = c.matchingItemTypes > best.matchingItemTypes;
                } else if (!ample.isEmpty()) {
                    better = (d < bestDist - 1.0E-6D)
                            || (Math.abs(d - bestDist) <= 1.0E-6D && c.freeSlots > best.freeSlots);
                } else {
                    better = (c.freeSlots > best.freeSlots)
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

    /** 仅保护明确绑定的缓冲箱和仍在转运的漏斗。邻接管道或机器不影响普通箱的取存。 */
    public boolean isAutomationBufferStorage(World world, BlockPos3 pos) {
        if (pos == null || WorldStation.isZeroWalkVirtualStorage(pos)) return false;
        var paired = world == null ? StorageAccessConfig.get().chestPartner(pos) : findPairedDoubleChestPos(world, pos);
        return ProductionLineStore.get().isBufferChest(pos, paired)
                || world != null && world.blockExists(pos.x, pos.y, pos.z)
                && GtMachineInspector.transitHopper(world, pos, world.getTileEntity(pos.x, pos.y, pos.z));
    }

    /** 统计给定存储快照中已包含多少种玩家当前待卸载的非保护背包物品，供自动归类存箱优先匹配（FIX-074）。 */
    public static int countMatchingDepositableTypes(InventoryPlayer inv,
                                                    Map<ItemKey, Integer> chestStock,
                                                    Set<ItemKey> keepKeys) {
        if (inv == null || inv.mainInventory == null || chestStock == null || chestStock.isEmpty()) return 0;
        Set<ItemKey> matchedTypes = new HashSet<>();
        for (ItemStack st : ProductionInventory.slots(inv.mainInventory)) {
            if (st == null || st.getItem() == null || st.stackSize <= 0) continue;
            if (UnifiedStorageBridge.isKeepUtilityItem(st)) continue;
            ItemKey ik = ItemKeyAdapter.fromStack(st);
            if (ik == null || matchedTypes.contains(ik)) continue;
            if (keepKeys != null && !keepKeys.isEmpty()) {
                boolean kept = false;
                for (ItemKey kk : keepKeys) {
                    if (ItemKeyAdapter.stackMatches(st, kk)) {
                        kept = true;
                        break;
                    }
                }
                if (kept) continue;
            }
            if (countMatchingInMap(chestStock, ik) > 0) {
                matchedTypes.add(ik);
            }
        }
        return matchedTypes.size();
    }

    public List<BlockPos3> findStoragesContaining(ItemKey wanted) {
        BlockPos3 feet = currentPlayerFeet();
        List<BlockPos3> result = new ArrayList<>();
        visitReadableStorage(feet, null, Map.of(), (pos, items) -> {
            if (countMatchingInMap(items, wanted) > 0) result.add(pos);
        });
        if (feet != null && result.size() > 1) {
            result.sort(Comparator.comparingDouble(
                    p -> ChestIndexAction.Routing.travelScore(feet, p)));
        }
        return result;
    }

    /**
     * 相对于 {@code origin}（{@code origin == null} 时取玩家实时脚部坐标）挑选存有 {@code wanted} 的最近可读存储容器；
     * 在局部箱架距离容差（&lt;= 3 格）内优先选择能一次性拿够数量或存量更多的箱子。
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
     * 相对于 {@code origin} 为多物品批量取物挑选最近的可读存储容器；
     * 在局部箱架距离容差内优先选择开一次箱就能同时拿到更多当前/后续所需物品的容器。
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
        Map<ItemKey, Set<BlockPos3>> exhausted = new LinkedHashMap<>();
        if (excludedChests != null && !excludedChests.isEmpty()) {
            for (ItemKey key : mandatoryDeficits.keySet()) exhausted.put(key, excludedChests);
        }
        // 先排除已尝试的入口再选同网备用终端。去重后再排除会漏掉仍可访问的入口。
        Map<BlockPos3, Map<ItemKey, Integer>> snap = getFetchSnapshot(exhausted);
        List<StorageSelector.FetchCandidate> scored = new ArrayList<>();
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry : snap.entrySet()) {
            BlockPos3 cPos = entry.getKey();
            if (excludedChests != null && excludedChests.contains(cPos)) continue;
            Map<ItemKey, Integer> cStock = entry.getValue();
            if (cStock == null || cStock.isEmpty()) continue;
            int matches = 0;
            boolean satisfiesAllMatched = true;
            int totalQty = 0;
            for (Map.Entry<ItemKey, Integer> req : mandatoryDeficits.entrySet()) {
                int avail = countMatchingInMap(cStock, req.getKey());
                if (avail > 0) {
                    matches++;
                    totalQty = (int) Math.min(Integer.MAX_VALUE, (long) totalQty + Math.min(avail, Math.max(1, req.getValue())));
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
            scored.add(new StorageSelector.FetchCandidate(cPos, matches, upMatches,
                    matches == mandatoryDeficits.size() && satisfiesAllMatched, totalQty));
        }
        return StorageSelector.selectBestFetch(scored, feet);
    }

    private static int countMatchingInMap(Map<ItemKey, Integer> stock, ItemKey wanted) {
        if (stock == null || wanted == null) return 0;
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getValue() != null && e.getValue() > 0 && e.getKey().matches(wanted)) {
                sum = (int) Math.min(Integer.MAX_VALUE, (long) sum + e.getValue());
            }
        }
        return sum;
    }

    /** 返回存储容器 {@code pos} 当前缓存中匹配 {@code wanted} 的物品总数量。 */
    public int getStoredCountIn(BlockPos3 pos, ItemKey wanted) {
        if (pos == null || wanted == null) return 0;
        BlockPos3 feet = currentPlayerFeet();
        if (!StorageAccessConfig.get().isStorageReadable(pos, feet)) return 0;
        Map<ItemKey, Integer> contents = storageContents.get(pos);
        if (contents == null && ItemHolderStock.requiresCoverWindow(stations.get(pos))
                && StorageAccessConfig.get().isPublicStationPermitted(stations.get(pos), feet)) {
            contents = itemHolders.snapshot(pos);
        }
        if (contents == null || contents.isEmpty()) return 0;
        int total = 0;
        for (Map.Entry<ItemKey, Integer> e : contents.entrySet()) {
            if (e.getValue() > 0 && e.getKey().matches(wanted)
                    && StorageAccessConfig.get().isStorageReadable(pos, feet, e.getKey())) {
                total = (int) Math.min(Integer.MAX_VALUE, (long) total + e.getValue());
            }
        }
        return total;
    }

    /**
     * 返回 {@code pos} 或其配对的相邻大箱子另一半（当 {@code pos} 被去重为空表 {@code {}} 时）中的缓存物品数量。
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
