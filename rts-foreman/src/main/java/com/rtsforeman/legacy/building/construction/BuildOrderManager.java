package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.building.maintenance.MaintenanceService;
import com.rtsforeman.legacy.building.projection.DemolitionManager;
import com.rtsforeman.legacy.building.projection.GhostProjection;
import com.rtsforeman.legacy.building.projection.MultiblockStructureExtractor;
import com.rtsforeman.legacy.building.projection.MultiblockStructureExtractor.MultiblockBlueprint;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.building.projection.StructureLibBridge;
import com.rtsforeman.legacy.building.power.PowerTicket;
import com.rtsforeman.legacy.building.power.PowerTicketManager;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.client.lifecycle.ClientWarmupManager;
import com.rtsforeman.legacy.compat.UnifiedStorageBridge;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.GtMachineInspector;
import com.rtsforeman.legacy.world.PassiveBlacklistStore;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import com.rtsforeman.legacy.world.StorageCacheStore;
import com.rtsforeman.legacy.world.WorldStation;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 建设订单运行期调度器（仅客户端主线程，由 {@link TickEvent.ClientTickEvent} 驱动，自动被
 * {@code ClientEventRegistrar} 发现并注册——排在 TaskManager 之后，因此每 tick 看到的是 TaskManager
 * 处理后的投影/拆除状态）。
 *
 * <p><b>不另写取料/放置/挖掘逻辑</b>：</p>
 * <ul>
 *   <li>整平挖掘：{@code DemolitionManager.addTargetsBatch} → 现有 TaskManager 自动拆除链；</li>
 *   <li>整平填充 / 设备放置：{@code GhostProjection} → {@code ProjectionManager} → 现有 TaskManager
 *       投影链（背包→AE2→箱子→自动合成→BlockPlaceAction 玩家右键）；</li>
 *   <li>放后确认：先等 rtsforeman 的 PlaceEvent 自动绑定，再以 {@code requestStationScan} +
 *       {@code StationRegistry.getStationAt(pos)} 兜底轮询；</li>
 *   <li>订单持久化：{@link BuildOrderStore}（投影不持久，重登后按订单重建）。</li>
 * </ul>
 *
 * <p>同一时刻只推进一条订单；其余排队。失败/取消只撤回<b>尚未完成</b>的投影/拆除目标，
 * 已经放下的方块保留（"不丢已放下的方块"）。</p>
 */
public final class BuildOrderManager {
    public static final int MAX_ORDERS = 32;
    public static final int MAX_STORED_ORDERS = 200;
    /** 单批入队拆除目标数（避免一次性把海量目标塞进拆除队列）。 */
    public static final int CUT_BATCH_SIZE = 64;
    /** 单批加入的填充投影数。 */
    public static final int FILL_BATCH_SIZE = 64;
    /** 整平「挖→填→复核」的最大轮数，防世界持续变化导致的死循环。 */
    public static final int MAX_FLATTEN_ROUNDS = 8;
    /** 放后等待站点登记的时长。 */
    public static final long VERIFY_TIMEOUT_MS = 8000L;
    /** 放后请求站点扫描的最小间隔。 */
    public static final long VERIFY_SCAN_INTERVAL_MS = 1500L;
    /** S1：单个建设订单一次最多下多少台（批量上限）。 */
    public static final int MAX_BATCH_COUNT = 64;
    /** S2 顶棚「复核 → 再铺」最大轮数，防世界持续变化导致的死循环。 */
    public static final int MAX_ROOF_ROUNDS = 8;
    /** S3：StructureLib 原生自动搭建的验收超时（比 S1 的 8s 长：开 GUI 同步 + 站点扫描）。 */
    public static final long MULTI_VERIFY_TIMEOUT_MS = 30000L;
    /** S3：整座结构自动搭建的超时（含 AE2 取料/多轮右键）。 */
    public static final long MULTI_CONSTRUCT_TIMEOUT_MS = 15L * 60L * 1000L;
    /** S3：控制器已放下但朝向未 READY 的最长等待（投影链用扳手转向）。 */
    public static final long MULTI_FACING_TIMEOUT_MS = 60000L;
    /** S4 P3：供电阶段补交/重建 ticket 的最小间隔（ticket 丢失或提交失败时）。 */
    public static final long POWER_RESUBMIT_INTERVAL_MS = 10000L;

    private static final BuildOrderManager INSTANCE = new BuildOrderManager();

    private final BuildOrderStore store = BuildOrderStore.get();
    private final List<BuildOrder> orders = new ArrayList<>();
    private String loadedWorldKey;
    private int loadedDim = Integer.MIN_VALUE;
    private boolean ordersLoaded;
    private boolean wasInWorld;
    private boolean dirty;
    private Runtime runtime;

    private BuildOrderManager() {
    }

    public static BuildOrderManager get() {
        return INSTANCE;
    }

    // =====================================================================
    //  Tick 入口
    // =====================================================================

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event == null || event.phase != TickEvent.Phase.START) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return;
        try {
            if (mc.theWorld == null) {
                unloadWorld();
                return;
            }
            if (mc.thePlayer == null) return;
            wasInWorld = true;
            tickInternal(mc);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[Build] tick failed", t);
            try {
                Runtime rt = runtime;
                if (rt != null) {
                    failOrder(rt, RtsI18n.zhEn("内部错误：", "Internal error: ") + t);
                }
                saveIfDirty();
            } catch (Throwable ignored) {
            }
        }
    }

    private void tickInternal(Minecraft mc) {
        // 全局工单执行门控：关档 / 自动档未满足空闲时，建设订单（含排式工序 / 投影 / 整平 / 顶棚）暂停推进。
        if (!com.rtsforeman.legacy.workflow.WorkflowGate.get().allows(System.currentTimeMillis())) return;
        StorageAccessConfig.get().ensureLoadedCurrent();
        // 排式布局：供能设备的临时支撑块撤除 + 工作排状态回写（跟 BuildOrder 对齐）
        RowSupplyScaffolds.tick(mc);
        String worldKey = BuildOrderStore.currentWorldKey(mc);
        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        ensureWorldLoaded(worldKey, dim);
        BuildOrder head = runtime == null ? firstNonTerminal() : runtime.order;
        if (head != null && !head.getState().isTerminal()
                && com.rtsforeman.legacy.craftorder.CraftOrderRuntime.holdBuild(head.id)) return;
        // 排式工序流：当前排当前阶段缺的支撑/供能/线缆投影补上（机器由订单流程放）。
        RowBuildFlow.tick(mc);
        try {
            if (runtime != null && (runtime.order.getState().isTerminal() || !orders.contains(runtime.order))) {
                runtime = null;
            }
            Runtime rt = runtime;
            if (rt == null) {
                BuildOrder next = firstNonTerminal();
                if (next == null) return;
                rt = startRuntime(mc, next);
            }
            if (rt != null) {
                tickOrder(mc, rt);
                // 进度/选址/站点/完成等状态变化不一定走显式 API：以 updatedAt 为指纹标记落盘。
                if (rt.order.getUpdatedAt() != rt.lastSavedUpdatedAt) {
                    rt.lastSavedUpdatedAt = rt.order.getUpdatedAt();
                    dirty = true;
                }
            }
        } finally {
            saveIfDirty();
        }
    }

    private void unloadWorld() {
        if (!wasInWorld) return;
        try {
            saveIfDirty();
        } catch (Throwable ignored) {
        }
        // S3：切维度/退出世界时释放 StructureLib 动作与 claim（运行期状态本来就不持久化）。
        try {
            if (runtime != null) releaseStructureClaim(runtime);
        } catch (Throwable ignored) {
        }
        wasInWorld = false;
        runtime = null;
        orders.clear();
        loadedWorldKey = null;
        loadedDim = Integer.MIN_VALUE;
        ordersLoaded = false;
        dirty = false;
    }

    private void ensureWorldLoaded(String worldKey, int dim) {
        if (loadedWorldKey != null && loadedWorldKey.equals(worldKey) && loadedDim == dim && ordersLoaded) return;
        if (dirty && ordersLoaded && loadedWorldKey != null) {
            store.save(loadedWorldKey, loadedDim, orders);
            dirty = false;
        }
        loadedWorldKey = worldKey;
        loadedDim = dim;
        ordersLoaded = true;
        runtime = null;
        orders.clear();
        try {
            orders.addAll(store.load(worldKey, dim));
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Build] Failed to load build orders for {} dim={}: {}", worldKey, dim, t.toString());
        }
        dirty = false;
        GtnhRtsMod.LOG.info("[Build] Loaded {} build order(s) for {} dim={}", orders.size(), worldKey, dim);
    }

    private void saveIfDirty() {
        if (!dirty || !ordersLoaded || loadedWorldKey == null) return;
        dirty = false;
        boolean ok = store.save(loadedWorldKey, loadedDim, orders);
        if (!ok) {
            GtnhRtsMod.LOG.warn("[Build] Could not persist build orders for {} dim={}", loadedWorldKey, loadedDim);
        }
    }

    private BuildOrder firstNonTerminal() {
        for (BuildOrder order : orders) {
            if (order != null && !order.getState().isTerminal()) return order;
        }
        return null;
    }

    /**
     * S6 闭环：在页面/API 下单（或点重试）是明确的建造意图。急停或手动切换可能把“自动建造投影 /
     * 自动拆除”总开关关掉，旧流程会在订单下一 tick 开始时 failOrder 并停住，必须回游戏里再点一下开关。
     * 这里在成功提交/重试时把两个开关重新打开，使“页面下单 → 斯蒂夫自动开建”不需要任何额外点击。
     * 只在提交/重试这一刻恢复；订单执行中用户再急停仍会停下（之后重试会再次恢复）。
     */
    /**
     * S6：给整平/顶棚规划器用的库存快照。创造模式免材料建造时视为默认填材无限（只影响“填材够不够”
     * 警告与自动选材；不写任何真实物品/库存；放置本身走 {@link CreativeBuildMode} 的临时原型），
     * 其它情况仍是真实的 {@link #collectCurrentStock(Minecraft)}。
     */
    private Map<ItemKey, Integer> stockForPlanning(Minecraft mc) {
        if (CreativeBuildMode.isActive(mc)) {
            Map<ItemKey, Integer> unlimited = new LinkedHashMap<>();
            for (ItemKey key : FlattenPlanner.DEFAULT_FILL_ITEMS) {
                if (key != null) unlimited.put(key, Integer.MAX_VALUE / 4);
            }
            return unlimited;
        }
        return collectCurrentStock(mc);
    }

    private static void rearmAutoLoopsForOrderIntent() {
        try {
            ProjectionManager pm = ProjectionManager.get();
            if (!pm.isAutoBuildEnabled()) {
                pm.setAutoBuildEnabled(true);
                GtnhRtsMod.LOG.info("[Build] Auto-build was paused; re-enabled for a newly submitted/retried build order");
            }
            DemolitionManager dm = DemolitionManager.get();
            if (!dm.isAutoDemolishEnabled()) {
                dm.setAutoDemolishEnabled(true);
                GtnhRtsMod.LOG.info("[Build] Auto-demolish was paused; re-enabled for a newly submitted/retried build order");
            }
        } catch (Throwable ignored) {
        }
    }

    // =====================================================================
    //  公开 API（供 UI 调用）
    // =====================================================================

    /** 当前世界的订单快照（按创建/加载顺序；终态订单保留供 UI 展示）。 */
    public List<BuildOrder> getOrders() {
        return Collections.unmodifiableList(new ArrayList<>(orders));
    }

    public BuildOrder findOrder(String id) {
        if (id == null) return null;
        for (BuildOrder order : orders) {
            if (order != null && order.id.equals(id)) return order;
        }
        return null;
    }

    /** 当前已加载的世界键（可能为 null 表示尚未加载）。 */
    public String getLoadedWorldKey() {
        return loadedWorldKey;
    }

    public int getLoadedDim() {
        return loadedDim;
    }

    public boolean hasActiveRuntime() {
        return runtime != null;
    }

    /** 是否为可执行建设的区（启用 + MACHINES/BOTH）；UI 可直接用于提示。 */
    public static boolean isMachineArea(StorageAccessConfig.WorkArea area) {
        return area != null && area.enabled() && area.scope() != StorageAccessConfig.AreaScope.STORAGE;
    }

    /** 当前是否有订单占用执行器（用于 UI 提示/按钮禁用）。 */
    public boolean isBusy() {
        Runtime rt = runtime;
        return rt != null && !rt.order.getState().isTerminal();
    }

    public BuildOrder submitOrder(StorageAccessConfig.WorkArea area, BuildDevice device) {
        return submitOrder(area, device, null, null);
    }

    /**
     * 下单（单台设备，S0 仅 count=1）：快照选区并保存，随后由 tick 先整平再选址放置。
     * 返回 null 表示当前不在世界、参数无效、超上限或设备被禁用。
     */
    public BuildOrder submitOrder(StorageAccessConfig.WorkArea area, BuildDevice device, Integer targetY, String fillItem) {
        return submitOrder(area, device, Math.max(1, device == null ? 1 : device.defaultCount), BatchSitePlanner.Layout.AUTO,
                targetY, fillItem);
    }

    /**
     * S1 批量下单：一次下 {@code count} 台设备，按 {@code layout}（自动/一行/方阵）成排选址；
     * 整批全部放好（留通道、朝向一致）才算完成。返回 null = 不在世界、参数无效、设备禁用、超上限或数量非法。
     */
    public BuildOrder submitOrder(StorageAccessConfig.WorkArea area, BuildDevice device, int count,
                                  BatchSitePlanner.Layout layout, Integer targetY, String fillItem) {
        return submitOrder(area, device, count, layout, targetY, fillItem, 0, null);
    }

    /** S3：带所需最低等级的多方块下单（非多方块设备时 requiredTier 仅记录在订单里，行为不变）。 */
    public BuildOrder submitOrder(StorageAccessConfig.WorkArea area, BuildDevice device, int count,
                                  BatchSitePlanner.Layout layout, Integer targetY, String fillItem,
                                  int requiredTier) {
        return submitOrder(area, device, count, layout, targetY, fillItem, requiredTier, null);
    }

    /**
     * S3 完整下单入口：多方块设备强制 {@code count=1}、{@code layout=AUTO}，订单带
     * structure/structureId/requiredTier/structureMode（由 device.multiblock 决定）。
     */
    public BuildOrder submitOrder(StorageAccessConfig.WorkArea area, BuildDevice device, int count,
                                  BatchSitePlanner.Layout layout, Integer targetY, String fillItem,
                                  int requiredTier, String structureMode) {
        return submitOrder(area, device, count, layout, targetY, fillItem, requiredTier, structureMode, null);
    }

    /**
     * S3：带显式控制器朝向（{@code facing} = NORTH/EAST/SOUTH/WEST；null/空/UNKNOWN = 不指定）。
     * 不指定时选址用「每个候选控制器正面朝玩家」；指定后只用该朝向，放不下就失败，绝不偷偷换朝向。
     * 非多方块设备忽略 facing。
     */
    public BuildOrder submitOrder(StorageAccessConfig.WorkArea area, BuildDevice device, int count,
                                  BatchSitePlanner.Layout layout, Integer targetY, String fillItem,
                                  int requiredTier, String structureMode, String facing) {
        return submitOrder(area, device, count, layout, targetY, fillItem, requiredTier, structureMode, facing, false);
    }

    /**
     * S4 P3：完整下单入口 + skipPower。skipPower=true 表示设备建成后不自动供电（直接 DONE，
     * detail/powerWarning 记警告）；默认 false = 电力站点自动进入 Stage.POWER 并提交供电工单。
     */
    public BuildOrder submitOrder(StorageAccessConfig.WorkArea area, BuildDevice device, int count,
                                  BatchSitePlanner.Layout layout, Integer targetY, String fillItem,
                                  int requiredTier, String structureMode, String facing, boolean skipPower) {
        if (area == null || device == null || !device.enabled) return null;
        if (count < 1 || count > MAX_BATCH_COUNT) return null;
        if (!ensureWorldLoadedForEdit()) return null;
        if (orders.size() >= MAX_STORED_ORDERS || activeOrderCount() >= MAX_ORDERS) return null;
        AreaBox box = AreaBox.of(area.region());
        BuildOrder order;
        if (device.multiblock) {
            // S3 v1：一次订单 1 台控制器；忽略调用方传来的 count/layout（UI 不限制也兜底）。
            order = BuildOrder.createStructure(loadedWorldKey, loadedDim, box, area.region().label,
                    device.id, targetY, fillItem, device.structureId(), Math.max(0, requiredTier),
                    structureMode, facing);
        } else {
            order = BuildOrder.create(loadedWorldKey, loadedDim, box, area.region().label,
                    device.id, count, targetY, fillItem, layout);
        }
        order.setSkipPower(skipPower);
        orders.add(order);
        rearmAutoLoopsForOrderIntent();
        dirty = true;
        saveIfDirty();
        GtnhRtsMod.LOG.info("[Build] Queued {} order {} x{} layout={}{} for area '{}' {}", device.id, shortId(order),
                order.count, order.layout, order.isStructure() ? " structure" : "", area.region().label, box);
        return order;
    }

    /** 只整平订单（不建设备）：整平完成后直接 DONE。 */
    public BuildOrder submitFlattenOrder(StorageAccessConfig.WorkArea area, Integer targetY, String fillItem) {
        if (area == null) return null;
        if (!ensureWorldLoadedForEdit()) return null;
        if (orders.size() >= MAX_STORED_ORDERS || activeOrderCount() >= MAX_ORDERS) return null;
        AreaBox box = AreaBox.of(area.region());
        BuildOrder order = BuildOrder.createFlattenOnly(loadedWorldKey, loadedDim, box, area.region().label, targetY, fillItem);
        orders.add(order);
        rearmAutoLoopsForOrderIntent();
        dirty = true;
        saveIfDirty();
        GtnhRtsMod.LOG.info("[Build] Queued flatten-only order {} for area '{}' {}", shortId(order),
                area.region().label, box);
        return order;
    }

    /**
     * S2：顶棚订单（不需要设备；不整平）。在选区的 XZ 范围、{@code roofY} 高度铺一层方块；
     * 已有方块的列跳过（绝不替换）。{@code roofItem} 为空 = 自动选材（与整平相同的默认材料顺序）。
     * 返回 null = 不在世界、参数无效（含 roofY 不在选区 Y 范围）、超上限。
     */
    public BuildOrder submitRoofOrder(StorageAccessConfig.WorkArea area, int roofY, String roofItem) {
        if (area == null) return null;
        AreaBox box = AreaBox.of(area.region());
        if (roofY < 0 || roofY > 255 || roofY < box.minY || roofY > box.maxY) return null;
        if (!ensureWorldLoadedForEdit()) return null;
        if (orders.size() >= MAX_STORED_ORDERS || activeOrderCount() >= MAX_ORDERS) return null;
        BuildOrder order = BuildOrder.createRoof(loadedWorldKey, loadedDim, box, area.region().label,
                roofY, roofItem);
        orders.add(order);
        rearmAutoLoopsForOrderIntent();
        dirty = true;
        saveIfDirty();
        GtnhRtsMod.LOG.info("[Build] Queued roof order {} y={} for area '{}' {}", shortId(order), roofY,
                area.region().label, box);
        return order;
    }

    public boolean cancelOrder(String id) {
        BuildOrder order = findOrder(id);
        if (order == null) return false;
        if (order.getState() == BuildOrder.State.DONE || order.getState() == BuildOrder.State.CANCELLED) return false;
        Runtime rt = runtime;
        if (rt != null && rt.order == order) {
            cleanupRuntime(rt);
            runtime = null;
        }
        boolean ok = order.cancel();
        if (ok) {
            // S4 P3：取消订单 → 同步取消其未完成的供电工单（只撤该工单未完成投影，已落地线缆保留）。
            cancelOrderPowerTicket(order);
            dirty = true;
            saveIfDirty();
            GtnhRtsMod.LOG.info("[Build] Order {} cancelled", shortId(order));
        }
        return ok;
    }

    /** 失败/取消订单重试（最多 {@link BuildOrder#MAX_ATTEMPTS} 次）；正在执行的订单不能重试。 */
    public boolean retryOrder(String id) {
        BuildOrder order = findOrder(id);
        if (order == null) return false;
        // S4 P3：供电阶段的重试只重试供电工单（不重建已建成设备）；POWER_BLOCKED 也可显式重试。
        if (order.getStage() == BuildOrder.Stage.POWER) return retryPowerOrder(order);
        Runtime rt = runtime;
        if (rt != null && rt.order == order) return false;
        if (!order.retry()) return false;
        rearmAutoLoopsForOrderIntent();
        dirty = true;
        saveIfDirty();
        GtnhRtsMod.LOG.info("[Build] Order {} requeued (attempt {}/{})", shortId(order),
                order.getAttempts(), BuildOrder.MAX_ATTEMPTS);
        return true;
    }

    /**
     * 整平预览（UI 的「场地整平」块）：采样当前世界 + 当前库存，不创建订单、不改世界。
     * 无世界/区域时返回 null。
     */
    public FlattenPlanner.Plan previewFlatten(StorageAccessConfig.WorkArea area, Integer targetY, String fillItem) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || area == null) return null;
        try {
            StorageAccessConfig.get().ensureLoadedCurrent();
            BuildWorldView view = new MinecraftBuildWorldView(mc.theWorld);
            return FlattenPlanner.plan(view, AreaBox.of(area.region()), targetY, fillItem, stockForPlanning(mc));
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Build] previewFlatten failed: {}", t.toString());
            return null;
        }
    }

    /**
     * S2 顶棚预览：按选区 XZ 范围 + 目标高度采样当前世界与库存，不创建订单、不改世界。
     * 无世界/区域时返回 null。
     */
    public RoofPlanner.Plan previewRoof(StorageAccessConfig.WorkArea area, int roofY, String roofItem) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || area == null) return null;
        try {
            StorageAccessConfig.get().ensureLoadedCurrent();
            BuildWorldView view = new MinecraftBuildWorldView(mc.theWorld);
            return RoofPlanner.plan(view, AreaBox.of(area.region()), roofY, roofItem, stockForPlanning(mc));
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Build] previewRoof failed: {}", t.toString());
            return null;
        }
    }

    private int activeOrderCount() {
        int n = 0;
        for (BuildOrder order : orders) {
            if (order != null && !order.getState().isTerminal()) n++;
        }
        return n;
    }

    private boolean ensureWorldLoadedForEdit() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return false;
        try {
            StorageAccessConfig.get().ensureLoadedCurrent();
            String worldKey = BuildOrderStore.currentWorldKey(mc);
            int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
            ensureWorldLoaded(worldKey, dim);
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Build] ensureWorldLoadedForEdit failed: {}", t.toString());
            return false;
        }
    }

    // =====================================================================
    //  订单启动 / 恢复
    // =====================================================================

    private Runtime startRuntime(Minecraft mc, BuildOrder order) {
        Runtime rt = new Runtime(order);
        runtime = rt;
        if (order.getStage() == BuildOrder.Stage.POWER) {
            // S4 P3：设备已全部建成；重登/重试后只恢复供电工单镜像（不看设备/工作区/整平状态）。
            rt.lastSavedUpdatedAt = order.getUpdatedAt();
            return rt;
        }
        if (!isMachineAreaCovering(order.box)) {
            failOrder(rt, order.isRoof()
                    ? RtsI18n.zhEn("所选工作区已失效或不是启用的 MACHINES/BOTH 机器区（顶棚方块只能铺在允许改动的机器区内）",
                    "Selected work area is missing, disabled, or not a MACHINES/BOTH area (roof blocks can only be placed in a mutable machine area)")
                    : RtsI18n.zhEn("所选工作区已失效或不是启用的 MACHINES/BOTH 机器区（无法登记站点）",
                    "Selected work area is missing, disabled, or not a MACHINES/BOTH area (stations cannot register)"));
            return null;
        }
        if (order.isRoof()) {
            // 顶棚是独立订单：不走整平，不需要设备，也不登记站点。
            rt.roofPlan = null;
            rt.roofRounds = 0;
            order.setStage(BuildOrder.Stage.ROOF);
            order.transition(BuildOrder.State.ROOFING,
                    RtsI18n.zhEn("顶棚：采样选区…", "Roof: sampling the area…"));
            return rt;
        }
        if (order.getStage() == BuildOrder.Stage.FLATTEN) {
            rt.plan = null;
            rt.flattenRounds = 0;
            order.transition(BuildOrder.State.FLATTENING,
                    RtsI18n.zhEn("整平：采样地表…", "Flatten: sampling terrain…"));
            return rt;
        }
        BuildDevice device = BuildDeviceCatalog.get().byId(order.deviceId);
        if (device == null || !device.enabled) {
            failOrder(rt, RtsI18n.zhEn("未知或已禁用的设备：", "Unknown or disabled device: ") + order.deviceId);
            return null;
        }
        if (order.getResolvedY() == BuildOrder.NO_TARGET_Y) {
            order.setStage(BuildOrder.Stage.FLATTEN);
            rt.plan = null;
            rt.flattenRounds = 0;
            order.transition(BuildOrder.State.FLATTENING,
                    RtsI18n.zhEn("缺少整平结果，重新整平…", "No flatten result recorded; re-flattening…"));
            return rt;
        }
        BuildWorldView view = new MinecraftBuildWorldView(mc.theWorld);
        BuildOrder.Site site = order.getSite();
        if (device.multiblock) {
            // S3：多方块恢复分流 —— 绝不能像 S1 单方块那样 worldMatchesDevice → enterVerifying
            // （那会跳过整座结构/直接等不存在的登记）。CONSTRUCTING 续建、VERIFYING 等登记由 tickMultiblock 处理。
            if (site != null && worldMatchesDevice(mc, rt, site)) {
                if (order.getState() != BuildOrder.State.CONSTRUCTING
                        && order.getState() != BuildOrder.State.VERIFYING) {
                    if (!order.transition(BuildOrder.State.CONSTRUCTING,
                            RtsI18n.zhEn("控制器已放置，准备搭建多方块结构…",
                                    "Controller placed; preparing the multiblock structure…"))) {
                        failOrder(rt, RtsI18n.zhEn("状态迁移失败（恢复多方块）", "State transition failed (multiblock resume)"));
                        return null;
                    }
                }
                rt.lastSavedUpdatedAt = order.getUpdatedAt();
                return rt;
            }
            if (site != null && (!view.isReplaceable(site.pos.x, site.pos.y, site.pos.z)
                    || view.isLiquid(site.pos.x, site.pos.y, site.pos.z))) {
                // 原控制器位置被别的方块占了 → 放弃原址重新选址（原台数=1）。
                order.setSite(null);
                site = null;
            }
            if (site == null) {
                order.transition(BuildOrder.State.SITE_SEARCH,
                        RtsI18n.zhEn("正在选址…", "Selecting site…"));
            } else {
                // 原控制器不在了（被拆）但原址可放 → 回到放置链重建控制器。
                order.transition(BuildOrder.State.PLACING,
                        RtsI18n.zhEn("准备放置控制器…", "Preparing controller placement…"));
            }
            rt.lastSavedUpdatedAt = order.getUpdatedAt();
            return rt;
        }
        if (site != null) {
            if (worldMatchesDevice(mc, rt, site)) {
                enterVerifying(rt);
                return rt;
            }
            // 重登/重试时：原址被其它方块占用则放弃原址重新选址；仍是可替换空位则沿用原址重建投影。
            if (!view.isReplaceable(site.pos.x, site.pos.y, site.pos.z)
                    || view.isLiquid(site.pos.x, site.pos.y, site.pos.z)) {
                order.setSite(null);
                // S1：原址被占 → 剩下的待建位置一起作废，按剩余台数重新排布。
                order.setPendingSites(null);
                site = null;
            }
        }
        if (site == null) {
            order.transition(BuildOrder.State.SITE_SEARCH,
                    RtsI18n.zhEn("正在选址…", "Selecting site…"));
        } else {
            order.transition(BuildOrder.State.PLACING,
                    RtsI18n.zhEn("准备放置…", "Preparing placement…"));
        }
        rt.lastSavedUpdatedAt = order.getUpdatedAt();
        return rt;
    }

    private void tickOrder(Minecraft mc, Runtime rt) {
        BuildOrder order = rt.order;
        if (order.getState().isTerminal()) {
            if (runtime == rt) runtime = null;
            return;
        }
        if (order.isRoof()) tickRoof(mc, rt);
        else if (order.getStage() == BuildOrder.Stage.POWER) tickPower(mc, rt);
        else if (order.getStage() == BuildOrder.Stage.FLATTEN) tickFlatten(mc, rt);
        else tickBuild(mc, rt);
    }

    // =====================================================================
    //  FLATTEN：挖掘 → 填充 → 复核
    // =====================================================================

    private void tickFlatten(Minecraft mc, Runtime rt) {
        BuildOrder order = rt.order;
        BuildWorldView view = new MinecraftBuildWorldView(mc.theWorld);
        if (rt.plan == null) {
            FlattenPlanner.Plan plan = computePlan(mc, rt, view);
            if (plan == null) return;
            // A legacy row may have reserved slots using the old fallback height when
            // no surface was visible. Moving only the order would desync the row ledger.
            if (!rt.planRecorded && order.targetY == BuildOrder.NO_TARGET_Y
                    && order.getPlanSkip() == order.box.columnCount()
                    && !order.getPendingSites().isEmpty() && order.getResolvedY() != plan.y0) {
                failOrder(rt, RtsI18n.zhEn("旧工作排高度与地表不符，请取消后重新下单",
                        "Old row height no longer matches the floor. Cancel and submit again."));
                return;
            }
            rt.plan = plan;
            rt.cutIndex = 0;
            rt.cutTracked.clear();
            rt.cutOwned.clear();
            rt.fillPending.clear();
            rt.fillKey = null;
            rt.fillProto = null;
            if (!rt.planRecorded) {
                order.recordPlan(plan.y0, plan.cut.size(), plan.fill.size(), plan.skippedCount());
                rt.planRecorded = true;
            }
            order.setProgress(0, order.getPlanCut() + order.getPlanFill());
            if (plan.validColumnCount == 0) {
                failOrder(rt, RtsI18n.zhEn("选区内没有可整平的有效列（全部被跳过：",
                        "No valid columns to flatten (all skipped: ") + plan.skipSummary() + "）");
                return;
            }
            order.transition(BuildOrder.State.FLATTENING,
                    RtsI18n.zhEn("整平：准备中…", "Flatten: preparing…"));
        }
        FlattenPlanner.Plan plan = rt.plan;
        if (plan.hasCut()) {
            if (!DemolitionManager.get().isAutoDemolishEnabled()) {
                failOrder(rt, RtsI18n.zhEn("自动拆除未开启，无法执行整平挖掘（请先开启自动拆除后重试）",
                        "Auto-demolish is off; enable it and retry the flatten"));
                return;
            }
            tickCut(mc, view, rt, plan);
            return;
        }
        if (plan.hasFill()) {
            if (!ProjectionManager.get().isAutoBuildEnabled()) {
                failOrder(rt, RtsI18n.zhEn("自动建造投影未开启，无法执行整平填充（请开启自动建造后重试）",
                        "Auto-build projection is off; enable it and retry the flatten"));
                return;
            }
            tickFill(mc, view, rt, plan);
            return;
        }
        // 当前世界按该 y0 重新规划后已无需挖/填 → 整平完成。
        finishFlatten(rt, plan);
    }

    private FlattenPlanner.Plan computePlan(Minecraft mc, Runtime rt, BuildWorldView view) {
        BuildOrder order = rt.order;
        // 首次规划用订单的自动/指定 y0；同一订单后续复核沿用已解析 y0，避免玩家移动/世界变化改变众数导致不收敛。
        Integer target;
        if (rt.planRecorded && order.getResolvedY() != BuildOrder.NO_TARGET_Y) {
            target = Integer.valueOf(order.getResolvedY());
        } else {
            target = order.targetY == BuildOrder.NO_TARGET_Y ? null : Integer.valueOf(order.targetY);
        }
        try {
            return FlattenPlanner.plan(view, order.box, target, order.fillItem, stockForPlanning(mc));
        } catch (Throwable t) {
            failOrder(rt, RtsI18n.zhEn("整平规划失败：", "Flatten planning failed: ") + t);
            return null;
        }
    }

    private void tickCut(Minecraft mc, BuildWorldView view, Runtime rt, FlattenPlanner.Plan plan) {
        BuildOrder order = rt.order;
        final int dim = order.dim;
        DemolitionManager dm = DemolitionManager.get();

        // 1) 轮询本批已入队的拆除目标
        Iterator<Map.Entry<BlockPos3, DemolitionManager.DemolitionTarget>> it = rt.cutTracked.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPos3, DemolitionManager.DemolitionTarget> entry = it.next();
            BlockPos3 pos = entry.getKey();
            DemolitionManager.DemolitionTarget dt = entry.getValue();
            if (dt.getStatus() == DemolitionManager.Status.DONE || view.isAir(pos.x, pos.y, pos.z)) {
                it.remove();
                continue;
            }
            if (dm.getTarget(dim, pos) != dt) {
                it.remove();
                if (view.isAir(pos.x, pos.y, pos.z)) continue;
                failOrder(rt, RtsI18n.zhEn("整平挖掘目标被移除或已变化 @", "Flatten dig target was removed or changed @") + pos);
                return;
            }
            if (dt.getStatus() == DemolitionManager.Status.FAILED
                    && dt.getFailCount() >= DemolitionManager.MAX_AUTO_RETRIES) {
                failOrder(rt, RtsI18n.zhEn("整平挖掘失败：", "Flatten dig failed: ")
                        + dt.getStatusDetail() + " @" + pos);
                return;
            }
        }

        // 2) 再入队下一批（同批最多 CUT_BATCH_SIZE 个在途）
        List<BlockPos3> batch = new ArrayList<>();
        while (rt.cutTracked.size() + batch.size() < CUT_BATCH_SIZE && rt.cutIndex < plan.cut.size()) {
            BlockPos3 pos = plan.cut.get(rt.cutIndex++);
            if (rt.cutTracked.containsKey(pos) || batch.contains(pos)) continue;
            if (view.isAir(pos.x, pos.y, pos.z)) continue;
            DemolitionManager.DemolitionTarget existing = dm.getTarget(dim, pos);
            if (existing != null) {
                // 复用用户/其它订单已入队的目标；不归本订单所有，取消时不撤回。
                rt.cutTracked.put(pos, existing);
                continue;
            }
            batch.add(pos);
        }
        if (!batch.isEmpty()) {
            dm.addTargetsBatch(mc.theWorld, batch,
                    RtsI18n.zhEn("建设整平：", "Build flatten: ") + shortId(order), false);
            for (BlockPos3 pos : batch) {
                DemolitionManager.DemolitionTarget dt = dm.getTarget(dim, pos);
                if (dt != null) {
                    rt.cutTracked.put(pos, dt);
                    rt.cutOwned.add(pos);
                }
            }
        }

        // 3) 进度/文案
        int remainingCut = rt.cutTracked.size() + (plan.cut.size() - rt.cutIndex);
        int remaining = remainingCut + plan.fill.size();
        int total = order.getPlanCut() + order.getPlanFill();
        order.setProgress(Math.max(0, total - remaining), total);
        int cutDone = Math.max(0, plan.cut.size() - remainingCut);
        order.setDetail(RtsI18n.zhEnf("整平：挖掘 %d/%d（待填充 %d 格）",
                "Flatten: digging %d/%d (%d fill pending)", cutDone, plan.cut.size(), plan.fill.size()));

        // 4) 本计划全部挖完 → 重新规划（决定是否进入填充/复核）
        if (rt.cutTracked.isEmpty() && rt.cutIndex >= plan.cut.size()) {
            if (replanFlatten(rt)) {
                order.setDetail(RtsI18n.zhEn("整平：挖掘完成，核对剩余工作量…",
                        "Flatten: digging done; checking remaining work…"));
            }
        }
    }

    private void tickFill(Minecraft mc, BuildWorldView view, Runtime rt, FlattenPlanner.Plan plan) {
        BuildOrder order = rt.order;
        final int dim = order.dim;
        ProjectionManager pm = ProjectionManager.get();
        final ItemKey fillKey = plan.fillItem;
        if (rt.fillProto == null || !fillKey.equals(rt.fillKey)) {
            rt.fillProto = ItemKeyAdapter.toStack(fillKey);
            rt.fillKey = fillKey;
            if (rt.fillProto == null) {
                failOrder(rt, RtsI18n.zhEn("无法解析填充材料物品：", "Cannot resolve fill item: ") + fillKey.registryId);
                return;
            }
        }

        // 1) 轮询本批填充投影
        List<BlockPos3> done = new ArrayList<>();
        for (BlockPos3 pos : rt.fillPending) {
            if (matchesFill(mc, rt, pos)) {
                done.add(pos);
                continue;
            }
            GhostProjection gp = pm.getProjection(dim, pos);
            if (gp == null) {
                failOrder(rt, RtsI18n.zhEn("整平填充投影被移除（可能被手动清除）@",
                        "Flatten fill projection was removed @") + pos);
                return;
            }
            if (!gp.itemKey.matches(fillKey) && !fillKey.matches(gp.itemKey)) {
                failOrder(rt, RtsI18n.zhEn("填充位置被其它投影占用 @",
                        "Fill position is occupied by another projection @") + pos);
                return;
            }
            if (gp.getStatus() == GhostProjection.Status.FAILED
                    && gp.getFailCount() >= ProjectionManager.MAX_AUTO_RETRIES) {
                failOrder(rt, RtsI18n.zhEn("整平填充放置失败：", "Flatten fill placement failed: ")
                        + gp.getStatusDetail() + " @" + pos);
                return;
            }
        }
        rt.fillPending.removeAll(done);

        // 2) 本批完成 → 加入下一批；没有剩余则重新规划/复核
        if (rt.fillPending.isEmpty()) {
            List<BlockPos3> need = new ArrayList<>();
            for (BlockPos3 pos : plan.fill) {
                if (!matchesFill(mc, rt, pos)) need.add(pos);
            }
            if (need.isEmpty()) {
                if (replanFlatten(rt)) {
                    order.setDetail(RtsI18n.zhEn("整平：填充完成，核验地表…",
                            "Flatten: fill done; verifying surface…"));
                }
                return;
            }
            int batchSize = Math.min(FILL_BATCH_SIZE, need.size());
            List<BlockPos3> batchPositions = new ArrayList<>(need.subList(0, batchSize));

            int newCount = 0;
            for (BlockPos3 pos : batchPositions) {
                GhostProjection existing = pm.getProjection(dim, pos);
                if (existing == null) {
                    newCount++;
                    continue;
                }
                if (!existing.itemKey.matches(fillKey) && !fillKey.matches(existing.itemKey)) {
                    failOrder(rt, RtsI18n.zhEn("填充位置被其它投影占用 @",
                            "Fill position is occupied by another projection @") + pos);
                    return;
                }
            }
            if (newCount > 0) {
                // S6：创造模式免材料建造时填充不查库存（放置走临时创造原型，不消耗物品）。
                if (!CreativeBuildMode.isActive(mc)) {
                    Map<ItemKey, Integer> stock = collectCurrentStock(mc);
                    int avail = FlattenPlanner.available(stock, fillKey);
                    if (avail < newCount) {
                        failOrder(rt, RtsI18n.zhEnf("填充材料不足：本批需放置 %d 个%s，当前可用 %d 个（补足后重试）",
                                "Not enough fill material: this batch needs %d %s, available %d (restock and retry)",
                                newCount, fillKey.displayName, avail));
                        return;
                    }
                }
                List<GhostProjection> add = new ArrayList<>(newCount);
                for (BlockPos3 pos : batchPositions) {
                    if (pm.getProjection(dim, pos) != null) continue;
                    add.add(new GhostProjection(pos, fillKey, rt.fillProto, ForgeDirection.UNKNOWN,
                            fillGroupLabel(order), dim));
                }
                if (!add.isEmpty()) {
                    pm.addProjectionsBatch(mc.theWorld, add,
                            RtsI18n.zhEn("建设整平填充：", "Build flatten fill: ") + shortId(order));
                }
            }
            for (BlockPos3 pos : batchPositions) {
                GhostProjection gp = pm.getProjection(dim, pos);
                if (gp != null) rt.fillPending.add(pos);
                else if (!matchesFill(mc, rt, pos)) {
                    failOrder(rt, RtsI18n.zhEn("无法添加填充投影 @", "Could not add fill projection @") + pos);
                    return;
                }
            }
            if (rt.fillPending.isEmpty()) {
                if (replanFlatten(rt)) {
                    order.setDetail(RtsI18n.zhEn("整平：填充完成，核验地表…",
                            "Flatten: fill done; verifying surface…"));
                }
                return;
            }
        }

        // 3) 进度/文案
        int remainingFill = 0;
        for (BlockPos3 pos : plan.fill) {
            if (!matchesFill(mc, rt, pos)) remainingFill++;
        }
        int total = order.getPlanCut() + order.getPlanFill();
        int doneCount = Math.max(0, total - (plan.cut.size() + remainingFill));
        order.setProgress(doneCount, total);
        int fillDone = Math.max(0, plan.fill.size() - remainingFill);
        order.setDetail(RtsI18n.zhEnf("整平：填充 %d/%d（放置中 %d）",
                "Flatten: filling %d/%d (in flight %d)", fillDone, plan.fill.size(), rt.fillPending.size()));
    }

    /** 重新采样/规划前的运行时清理；保留 planRecorded 与累计轮数。 */
    private boolean replanFlatten(Runtime rt) {
        rt.flattenRounds++;
        if (rt.flattenRounds > MAX_FLATTEN_ROUNDS) {
            failOrder(rt, RtsI18n.zhEn("整平未收敛（多轮后仍有剩余工作量，可能世界/库存持续变化）",
                    "Flatten did not converge after several rounds (world/stock kept changing)"));
            return false;
        }
        rt.plan = null;
        rt.cutIndex = 0;
        rt.cutTracked.clear();
        rt.cutOwned.clear();
        rt.fillPending.clear();
        rt.fillKey = null;
        rt.fillProto = null;
        return true;
    }

    private void finishFlatten(Runtime rt, FlattenPlanner.Plan plan) {
        BuildOrder order = rt.order;
        rt.plan = null;
        try {
            order.setProgress(order.getProgressTotal(), order.getProgressTotal());
            if (order.isFlattenOnly()) {
                String detail = RtsI18n.zhEnf("场地已整平（y=%d；挖 %d / 填 %d）",
                        "Area flattened (y=%d; cut %d / fill %d)",
                        plan.y0, order.getPlanCut(), order.getPlanFill());
                if (order.markDone(null, detail)) {
                    GtnhRtsMod.LOG.info("[Build] Flatten-only order {} DONE y={} area={}",
                            shortId(order), plan.y0, order.box);
                    ProjectionManager.postHudToast(RtsI18n.zhEn("整平完成：", "Flatten complete: ")
                            + order.areaLabel + " y=" + plan.y0);
                }
                if (runtime == rt) runtime = null;
                return;
            }
            order.enterBuildStage();
            if (!order.transition(BuildOrder.State.SITE_SEARCH,
                    RtsI18n.zhEnf("整平完成（y=%d），正在选址…", "Flatten complete (y=%d); selecting site…", plan.y0))) {
                failOrder(rt, RtsI18n.zhEn("整平完成但状态迁移失败", "Flatten finished but state transition failed"));
                return;
            }
            GtnhRtsMod.LOG.info("[Build] Order {} flatten done y={} cut={} fill={} skip={}",
                    shortId(order), plan.y0, order.getPlanCut(), order.getPlanFill(), order.getPlanSkip());
        } catch (Throwable t) {
            failOrder(rt, RtsI18n.zhEn("整平收尾失败：", "Flatten finalize failed: ") + t);
        }
    }

    // =====================================================================
    //  BUILD：选址 → 投影 → 放后站点确认
    // =====================================================================

    private void tickBuild(Minecraft mc, Runtime rt) {
        BuildOrder order = rt.order;
        BuildDevice device = rt.device;
        if (device == null || !device.enabled) {
            failOrder(rt, RtsI18n.zhEn("未知或已禁用的设备：", "Unknown or disabled device: ") + order.deviceId);
            return;
        }
        BuildWorldView view = new MinecraftBuildWorldView(mc.theWorld);
        BuildOrder.Site site = order.getSite();
        if (device.multiblock) {
            tickMultiblock(mc, rt, device);
            return;
        }

        if (site != null && worldMatchesDevice(mc, rt, site)) {
            if (order.getState() != BuildOrder.State.VERIFYING) enterVerifying(rt);
            tickVerify(mc, rt, view, device);
            return;
        }
        if (order.getState() == BuildOrder.State.VERIFYING) {
            failOrder(rt, RtsI18n.zhEn("已放置的设备方块已消失（可能被拆除），请重试",
                    "The placed device block is gone (maybe broken); retry"));
            return;
        }
        if (order.getResolvedY() == BuildOrder.NO_TARGET_Y) {
            order.setStage(BuildOrder.Stage.FLATTEN);
            rt.plan = null;
            rt.flattenRounds = 0;
            order.transition(BuildOrder.State.FLATTENING,
                    RtsI18n.zhEn("缺少整平结果，重新整平…", "No flatten result recorded; re-flattening…"));
            return;
        }
        int placeY = order.getResolvedY() + 1;
        AreaBox box = order.box;
        if (placeY < 1 || placeY > 255 || placeY < box.minY || placeY > box.maxY) {
            failOrder(rt, RtsI18n.zhEnf("整平高度 y0=%d 上方在选区内没有放置空间（设备需要 y=%d 在选区内；请把选区向上扩 1 格或改 y0 后重试）",
                    "No placement room above flatten height y0=%d inside the area (device needs y=%d inside; extend the area 1 block upward or change y0 and retry)",
                    order.getResolvedY(), placeY));
            return;
        }

        if (site == null) {
            if (!isMachineAreaCovering(box)) {
                failOrder(rt, RtsI18n.zhEn("所选工作区已失效或不是启用的 MACHINES/BOTH 机器区",
                        "Selected work area is missing, disabled, or not a MACHINES/BOTH area"));
                return;
            }
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            List<BlockPos3> obstacles = collectObstacles(order);
            int remaining = Math.max(1, order.count - order.getSitesBuilt());
            if (order.getPendingSites().size() < remaining) {
                if (RowBuildFlow.isRowOrder(mc, order.id)) {
                    // 排式工单的槽位是算好的（work_row_slots）；缺了就是出问题了，绝不能退回 BatchSitePlanner 乱摆。
                    failOrder(rt, RtsI18n.zhEn("排式工单的待建槽缺失（原计划 " + order.count + " 个，剩 "
                                    + order.getPendingSites().size() + " 个）；不退回普通排布，请取消后重新下单",
                            "Row work order lost pending slots (planned " + order.count + ", left "
                                    + order.getPendingSites().size() + "); not falling back to batch layout"));
                    return;
                }
                // S1 批量：一次算出剩余全部位置（成排/方阵 + 通道 + 朝向一致），放不下就整单失败不动手。
                BatchSitePlanner.Selection sel = BatchSitePlanner.plan(box, placeY, device, remaining, feet, view,
                        obstacles, SiteSelector.DEFAULT_SPACING, order.layout);
                if (!sel.success()) {
                    failOrder(rt, sel.failureReason);
                    return;
                }
                order.setPendingSites(sel.sites);
            }
            // 「当前可达的最近方块」：在 pendingSites 里用本地步行 BFS 选 walkCost 最小的（打平按 planner 顺序）。
            BuildOrder.Site chosen = pickReachableSite(mc, order);
            if (chosen == null) {
                // 排式工序：这一排还在支撑/供能/线缆阶段 → 机器先等着，不抢跑。
                order.setDetail(RtsI18n.zhEn("等待本排工序（临时支撑 → 供能设备 → 线缆 → 机器）…",
                        "Waiting for this row's earlier step (scaffold → supply → lines → machines)…"));
                return;
            }
            // 老代码假定 pendingSites.get(0) 就是下一次建的那台（markSiteBuilt 只 remove(0)）。
            // 选了列表中间的一台后要把它挪到第 0 位，否则建好了还留在 pending 里（实测重复选/误跳）。
            java.util.List<BuildOrder.Site> reordered = new java.util.ArrayList<>();
            reordered.add(chosen);
            for (BuildOrder.Site s : order.getPendingSites()) if (!s.equals(chosen)) reordered.add(s);
            order.setPendingSites(reordered);
            order.setSite(chosen);
            if (!order.transition(BuildOrder.State.PLACING,
                    RtsI18n.zhEn("已选址 ", "Site selected ") + chosen.pos
                            + (order.count > 1 ? "（" + (order.getSitesBuilt() + 1) + "/" + order.count + " 台）" : "")
                            + "，准备放置…")) {
                failOrder(rt, RtsI18n.zhEn("状态迁移失败（选址）", "State transition failed (site selection)"));
                return;
            }
            site = chosen;
            GtnhRtsMod.LOG.info("[Build] Order {} site={} facing={} ({}/{})", shortId(order), site.pos, site.facing,
                    order.getSitesBuilt() + 1, order.count);
        }

        // 排式布局：机器抬到第二格（y0+2）、下面留空 → 没有相邻实心支撑。既没有可依附的方块、
        // 也没有相邻待放投影时，先在它正下方垫一块临时支撑块（型号 = 设置 row.supportItem）；
        // 机器放好（进 VERIFYING）后撤掉支撑，机器下面最终还是空的。
        ensureScaffoldForSite(mc, rt, view, site);

        ProjectionManager pm = ProjectionManager.get();
        if (!pm.isAutoBuildEnabled()) {
            failOrder(rt, RtsI18n.zhEn("自动建造投影未开启，请开启自动建造后重试",
                    "Auto-build projection is off; enable it and retry"));
            return;
        }
        if (rt.devicePrototype == null) {
            rt.devicePrototype = ItemKeyAdapter.toStack(device.itemKey);
            if (rt.devicePrototype == null) {
                failOrder(rt, RtsI18n.zhEn("无法解析设备物品：", "Cannot resolve device item: ") + device.itemKey.registryId);
                return;
            }
        }

        GhostProjection gp = rt.projection;
        GhostProjection inMap = pm.getProjection(order.dim, site.pos);
        if (inMap != null && inMap != gp) {
            if (deviceGroupLabel(order).equals(inMap.groupLabel)) {
                gp = inMap;
            } else {
                failOrder(rt, RtsI18n.zhEn("选址位置已有其它投影 @", "Another projection already occupies the site @") + site.pos);
                return;
            }
        }
        if (gp == null || pm.getProjection(order.dim, site.pos) != gp) {
            if (inMap == null) {
                gp = pm.addProjection(mc.theWorld, site.pos, rt.devicePrototype, site.facing,
                        deviceGroupLabel(order), false);
                if (gp == null) {
                    if (worldMatchesDevice(mc, rt, site)) {
                        rt.projection = null;
                        enterVerifying(rt);
                        tickVerify(mc, rt, view, device);
                        return;
                    }
                    failOrder(rt, RtsI18n.zhEn("无法在该位置添加投影 @", "Could not add projection at ") + site.pos);
                    return;
                }
            } else {
                gp = inMap;
            }
        }
        rt.projection = gp;

        if (worldMatchesDevice(mc, rt, site)) {
            rt.projection = null;
            enterVerifying(rt);
            tickVerify(mc, rt, view, device);
            return;
        }
        GhostProjection.Status st = gp.getStatus();
        if (st == GhostProjection.Status.FAILED && gp.getFailCount() >= ProjectionManager.MAX_AUTO_RETRIES) {
            failOrder(rt, RtsI18n.zhEn("设备放置失败：", "Device placement failed: ") + gp.getStatusDetail());
            return;
        }
        String detail = gp.getStatusDetail();
        order.setDetail(RtsI18n.zhEn("等待史蒂夫放置（", "Waiting for Steve to place (") + st
                + (detail == null || detail.isEmpty() ? "" : ": " + detail) + "）");
    }

    // =====================================================================
    //  S3：多方块 —— 控制器单格投影 → StructureLib 原生整座搭建 → 站点验收
    // =====================================================================

    /**
     * 多方块订单主状态机（仅在 controllerPlaced 之后才进 CONSTRUCTING）：
     * <ul>
     *   <li>SITE_SEARCH/PLACING：整机选址（{@link MultiblockSitePlanner}）→ 控制器单格 GhostProjection
     *       （与 S1 同一条链）→ facingState READY → 进 CONSTRUCTING；</li>
     *   <li>CONSTRUCTING：claim 控制器、启动 {@code TaskManager.startStructureLibAutoBuild}
     *       （StructureLib 全息投影仪 + AE2 自动搭建），轮询 {@link StructureBuildCoordinator} 结果；</li>
     *   <li>VERIFYING：等 {@code StationRegistry.getStationAt(site.pos)} 给出 GT_MULTIBLOCK 且
     *       machineId == device.stationType、tier ≥ requiredTier。</li>
     * </ul>
     * 恢复时（startRuntime）CONSTRUCTING 不会被 S1 的「控制器在 → enterVerifying」短路。
     */
    private void tickMultiblock(Minecraft mc, Runtime rt, BuildDevice device) {
        BuildOrder order = rt.order;
        BuildWorldView view = new MinecraftBuildWorldView(mc.theWorld);
        BuildOrder.Site site = order.getSite();
        BuildOrder.State state = order.getState();

        if (state == BuildOrder.State.VERIFYING) {
            tickMultiblockVerify(mc, rt, view, device);
            return;
        }
        if (order.getResolvedY() == BuildOrder.NO_TARGET_Y) {
            order.setStage(BuildOrder.Stage.FLATTEN);
            rt.plan = null;
            rt.flattenRounds = 0;
            order.transition(BuildOrder.State.FLATTENING,
                    RtsI18n.zhEn("缺少整平结果，重新整平…", "No flatten result recorded; re-flattening…"));
            return;
        }
        if (state == BuildOrder.State.CONSTRUCTING) {
            if (site == null) {
                failOrder(rt, RtsI18n.zhEn("多方块订单缺少控制器选址",
                        "Multiblock order has no controller site"));
                return;
            }
            if (!worldMatchesDevice(mc, rt, site)) {
                failOrder(rt, RtsI18n.zhEn("多方块控制器已消失（可能被拆除），请重试",
                        "The multiblock controller is gone (maybe broken); retry"));
                return;
            }
            tickConstructing(mc, rt, view, device);
            return;
        }
        if (BuildOrder.STRUCTURE_MODE_GHOST.equals(order.structureMode)) {
            failOrder(rt, RtsI18n.zhEn(
                    "GHOST 逐格回退搭建尚未实现（S3b）：请改用 AUTO/NATIVE，或先在仓室槽位预放输入/输出总线与能源仓",
                    "GHOST per-block fallback construction is not implemented yet (S3b): use AUTO/NATIVE, or pre-place input/output buses and energy hatches in the hatch slots"));
            return;
        }

        boolean controllerPresent = site != null && worldMatchesDevice(mc, rt, site);
        if (site != null && !controllerPresent
                && (!view.isReplaceable(site.pos.x, site.pos.y, site.pos.z)
                || view.isLiquid(site.pos.x, site.pos.y, site.pos.z))) {
            // 原控制器位置被别的方块占了 → 释放 claim、放弃原址重新选址。
            releaseStructureClaim(rt);
            rt.projection = null;
            order.setSite(null);
            site = null;
            if (!order.transition(BuildOrder.State.SITE_SEARCH,
                    RtsI18n.zhEn("原选址被占用，重新选址…", "Original site is occupied; selecting another…"))) {
                failOrder(rt, RtsI18n.zhEn("重新选址状态迁移失败",
                        "State transition failed while re-selecting a site"));
                return;
            }
        }
        if (site == null) {
            if (!isMachineAreaCovering(order.box)) {
                failOrder(rt, RtsI18n.zhEn("所选工作区已失效或不是启用的 MACHINES/BOTH 机器区",
                        "Selected work area is missing, disabled, or not a MACHINES/BOTH area"));
                return;
            }
            MultiblockBlueprint bp = blueprintFor(mc, rt, device);
            if (bp == null) {
                failOrder(rt, RtsI18n.zhEn(
                        "无法提取该多方块的结构蓝图（控制器不是 StructureLib 可构建类型，或提取失败）；请确认 GT/StructureLib 版本",
                        "Cannot extract this multiblock's structure blueprint (controller not StructureLib-constructable, or extraction failed); check GT/StructureLib"));
                return;
            }
            String bpProblem = structureBlueprintProblem(order, bp);
            if (bpProblem != null) {
                failOrder(rt, bpProblem);
                return;
            }
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            MultiblockSitePlanner.Selection sel = MultiblockSitePlanner.plan(order.box, order.getResolvedY(),
                    bp, device, feet, view, collectObstacles(order), collectReservedBoxes(mc, order),
                    SiteSelector.DEFAULT_SPACING, false, MultiblockWorldMatcher.forWorld(mc.theWorld),
                    MultiblockSitePlanner.DEFAULT_MAX_CANDIDATES, explicitFacingOf(order));
            if (!sel.success()) {
                failOrder(rt, sel.failureReason);
                return;
            }
            order.setSite(sel.site);
            rt.blueprint = bp;
            rt.footprint = sel.footprint;
            if (!order.transition(BuildOrder.State.PLACING,
                    RtsI18n.zhEn("已选址 ", "Site selected ") + sel.site.pos
                            + "（多方块，朝向 " + sel.site.facing + "），准备放置控制器…")) {
                failOrder(rt, RtsI18n.zhEn("状态迁移失败（选址）", "State transition failed (site selection)"));
                return;
            }
            site = sel.site;
            GtnhRtsMod.LOG.info("[Build] Order {} multiblock site={} facing={} footprint={} blocks={}",
                    shortId(order), site.pos, site.facing, sel.footprint, bp.blocks.size());
        }

        // claim 要在控制器投影放好之前就占住：TaskManager 的通用自动触发会在投影完成后 12 tick 抢启动。
        if (!rt.structureClaimed) {
            if (!StructureBuildCoordinator.claim(site.pos, order.id)) {
                failOrder(rt, RtsI18n.zhEn("控制器位置已被其它多方块订单占用 @",
                        "Controller position is already claimed by another multiblock order @") + site.pos);
                return;
            }
            rt.structureClaimed = true;
            rt.claimedPos = site.pos;
        }

        if (controllerPresent) {
            enterConstructing(mc, rt, device, view);
            return;
        }

        // ---- 与 S1 相同的控制器单格投影链（只放控制器；整座结构交给 StructureLib） ----
        ProjectionManager pm = ProjectionManager.get();
        if (!pm.isAutoBuildEnabled()) {
            failOrder(rt, RtsI18n.zhEn("自动建造投影未开启，请开启自动建造后重试",
                    "Auto-build projection is off; enable it and retry"));
            return;
        }
        if (rt.devicePrototype == null) {
            rt.devicePrototype = ItemKeyAdapter.toStack(device.itemKey);
            if (rt.devicePrototype == null) {
                failOrder(rt, RtsI18n.zhEn("无法解析设备物品：", "Cannot resolve device item: ")
                        + device.itemKey.registryId);
                return;
            }
        }

        GhostProjection gp = rt.projection;
        GhostProjection inMap = pm.getProjection(order.dim, site.pos);
        if (inMap != null && inMap != gp) {
            if (deviceGroupLabel(order).equals(inMap.groupLabel)) {
                gp = inMap;
            } else {
                failOrder(rt, RtsI18n.zhEn("选址位置已有其它投影 @",
                        "Another projection already occupies the site @") + site.pos);
                return;
            }
        }
        if (gp == null || pm.getProjection(order.dim, site.pos) != gp) {
            if (inMap == null) {
                gp = pm.addProjection(mc.theWorld, site.pos, rt.devicePrototype, site.facing,
                        deviceGroupLabel(order), false);
                if (gp == null) {
                    if (worldMatchesDevice(mc, rt, site)) {
                        rt.projection = null;
                        enterConstructing(mc, rt, device, view);
                        return;
                    }
                    failOrder(rt, RtsI18n.zhEn("无法在该位置添加投影 @",
                            "Could not add projection at ") + site.pos);
                    return;
                }
            } else {
                gp = inMap;
            }
        }
        rt.projection = gp;

        if (worldMatchesDevice(mc, rt, site)) {
            rt.projection = null;
            enterConstructing(mc, rt, device, view);
            return;
        }
        GhostProjection.Status st = gp.getStatus();
        if (st == GhostProjection.Status.FAILED && gp.getFailCount() >= ProjectionManager.MAX_AUTO_RETRIES) {
            failOrder(rt, RtsI18n.zhEn("控制器放置失败：", "Controller placement failed: ")
                    + gp.getStatusDetail());
            return;
        }
        String detail = gp.getStatusDetail();
        order.setDetail(RtsI18n.zhEn("等待史蒂夫放置控制器（", "Waiting for Steve to place the controller (") + st
                + (detail == null || detail.isEmpty() ? "" : ": " + detail) + "）");
    }

    /**
     * 控制器已放置且朝向 READY：复核整机仍可用（允许半成品/已匹配格/可选仓格已有仓室）→ CONSTRUCTING。
     * 朝向未就绪就继续等（投影链的 facingState TURN 会由扳手修正）；INVALID 才明确失败。
     */
    private void enterConstructing(Minecraft mc, Runtime rt, BuildDevice device, BuildWorldView view) {
        BuildOrder order = rt.order;
        BuildOrder.Site site = order.getSite();
        if (site == null) {
            failOrder(rt, RtsI18n.zhEn("进入结构搭建缺少控制器选址", "Entering CONSTRUCTING without a controller site"));
            return;
        }
        MultiblockBlueprint bp = blueprintFor(mc, rt, device);
        if (bp == null) {
            failOrder(rt, RtsI18n.zhEn("无法提取该多方块的结构蓝图（控制器不是 StructureLib 可构建类型，或提取失败）",
                    "Cannot extract this multiblock's structure blueprint (controller not StructureLib-constructable, or extraction failed)"));
            return;
        }
        String bpProblem = structureBlueprintProblem(order, bp);
        if (bpProblem != null) {
            failOrder(rt, bpProblem);
            return;
        }
        ForgeDirection wantFacing = explicitFacingOf(order);
        if (wantFacing != null && site.facing != wantFacing) {
            failOrder(rt, RtsI18n.zhEn("选址朝向 " + site.facing + " 与订单指定朝向 " + wantFacing + " 不符",
                    "Site facing " + site.facing + " does not match the order's requested facing " + wantFacing));
            return;
        }
        ProjectionManager.FacingState fs;
        try {
            fs = ProjectionManager.facingState(mc.theWorld, site.pos, site.facing);
        } catch (Throwable ignored) {
            fs = ProjectionManager.FacingState.WAIT;
        }
        if (fs != ProjectionManager.FacingState.READY) {
            if (fs == ProjectionManager.FacingState.INVALID) {
                failOrder(rt, RtsI18n.zhEn("无法把控制器转到目标朝向 ", "Cannot turn the controller to the desired facing ")
                        + site.facing);
                return;
            }
            // 投影链用扳手转向：若它已彻底失败就别无限等；否则最多等 MULTI_FACING_TIMEOUT_MS。
            GhostProjection facingProj = null;
            try {
                facingProj = ProjectionManager.get().getProjection(order.dim, site.pos);
            } catch (Throwable ignored) {
            }
            if (facingProj != null && facingProj.getStatus() == GhostProjection.Status.FAILED
                    && facingProj.getFailCount() >= ProjectionManager.MAX_AUTO_RETRIES) {
                failOrder(rt, RtsI18n.zhEn("无法把控制器转到目标朝向 ", "Cannot turn the controller to the desired facing ")
                        + site.facing + "：" + facingProj.getStatusDetail());
                return;
            }
            long now = System.currentTimeMillis();
            if (rt.facingWaitStartMs == 0L) rt.facingWaitStartMs = now;
            if (now - rt.facingWaitStartMs >= MULTI_FACING_TIMEOUT_MS) {
                failOrder(rt, RtsI18n.zhEnf(
                        "等待控制器朝向超时（目标 %s）：请确认有可用 GT 扳手、玩家能走到控制器正面，然后重试",
                        "Timed out waiting for the controller facing (target %s): ensure a GT wrench is available and the player can reach the controller front, then retry",
                        site.facing));
                return;
            }
            order.setDetail(RtsI18n.zhEn("等待控制器朝向就绪（", "Waiting for the controller facing (")
                    + fs + "）");
            return;
        }
        rt.facingWaitStartMs = 0L;
        List<BlockPos3> obstacles = collectObstacles(order);
        obstacles.remove(site.pos); // 自己的站点/控制器投影不算障碍
        String problem = MultiblockSitePlanner.siteProblem(order.box, order.getResolvedY(), bp, device, site,
                view, obstacles, collectReservedBoxes(mc, order), SiteSelector.DEFAULT_SPACING, true,
                MultiblockWorldMatcher.forWorld(mc.theWorld));
        if (problem != null) {
            failOrder(rt, RtsI18n.zhEn("控制器已放置，但结构选址当前不可用：",
                    "The controller is placed, but the structure site is no longer usable: ") + problem);
            return;
        }
        rt.blueprint = bp;
        rt.footprint = MultiblockPlacement.footprintOf(site.pos, bp, site.facing);
        if (!order.transition(BuildOrder.State.CONSTRUCTING,
                RtsI18n.zhEn("控制器已放置，开始搭建多方块结构…",
                        "Controller placed; constructing the multiblock…"))) {
            failOrder(rt, RtsI18n.zhEn("状态迁移失败（进入结构搭建）",
                    "State transition failed (entering CONSTRUCTING)"));
            return;
        }
        rt.constructStartMs = 0L;
        rt.constructStarted = false;
        rt.constructMode = null;
        order.setProgress(0, bp.blocks.size());
        if (!rt.structureClaimed) {
            if (!StructureBuildCoordinator.claim(site.pos, order.id)) {
                failOrder(rt, RtsI18n.zhEn("控制器位置已被其它多方块订单占用 @",
                        "Controller position is already claimed by another multiblock order @") + site.pos);
                return;
            }
            rt.structureClaimed = true;
            rt.claimedPos = site.pos;
        }
    }

    /** CONSTRUCTING：启动并观察 StructureLib 原生自动搭建（唯一 owner；TaskManager 只 tick 它的 action，我们只读结果）。 */
    private void tickConstructing(Minecraft mc, Runtime rt, BuildWorldView view, BuildDevice device) {
        BuildOrder order = rt.order;
        BuildOrder.Site site = order.getSite();
        if (site == null || !worldMatchesDevice(mc, rt, site)) {
            failOrder(rt, RtsI18n.zhEn("多方块控制器已消失（可能被拆除），请重试",
                    "The multiblock controller is gone (maybe broken); retry"));
            return;
        }
        MultiblockBlueprint bp = rt.blueprint;
        if (bp == null) {
            bp = blueprintFor(mc, rt, device);
            if (bp == null) {
                failOrder(rt, RtsI18n.zhEn("无法提取该多方块的结构蓝图（无法确认结构）",
                        "Cannot extract this multiblock's structure blueprint (cannot confirm the structure)"));
                return;
            }
        }
        long now = System.currentTimeMillis();
        if (!rt.constructStarted) {
            if (!rt.structureClaimed) {
                if (!StructureBuildCoordinator.claim(site.pos, order.id)) {
                    failOrder(rt, RtsI18n.zhEn("控制器位置已被其它多方块订单占用 @",
                            "Controller position is already claimed by another multiblock order @") + site.pos);
                    return;
                }
                rt.structureClaimed = true;
                rt.claimedPos = site.pos;
            }
            String missing = nativeStructurePrerequisites(mc, site.pos);
            if (missing != null) {
                failOrder(rt, RtsI18n.zhEn("无法自动搭建该多方块：", "Cannot auto-build this multiblock: ")
                        + missing
                        + RtsI18n.zhEn("（S3 当前仅实现 StructureLib 原生路径；逐格 GHOST 回退未实现）",
                        " (S3 currently only implements the native StructureLib path; the per-block GHOST fallback is not implemented)"));
                return;
            }
            int maxClicks = multiblockMaxClicks(bp);
            boolean started;
            try {
                started = TaskManager.get().startStructureLibAutoBuild(site.pos, maxClicks);
            } catch (Throwable t) {
                started = false;
                GtnhRtsMod.LOG.warn("[Build] Could not start StructureLib auto-build @{}: {}", site.pos, t.toString());
            }
            if (!started) {
                failOrder(rt, RtsI18n.zhEn(
                        "无法启动 StructureLib 自动搭建（TaskManager 未就绪或不在世界）",
                        "Could not start StructureLib auto-build (TaskManager not ready or not in world)"));
                return;
            }
            StructureBuildCoordinator.start(site.pos, order.id);
            rt.constructStarted = true;
            rt.constructStartMs = now;
            rt.constructMode = BuildOrder.STRUCTURE_MODE_NATIVE;
            order.setDetail(RtsI18n.zhEn(
                    "多方块搭建中：已启动 StructureLib 全息投影仪 + AE2 自动建造（最多 " + maxClicks + " 轮）",
                    "Constructing multiblock: StructureLib Hologram Projector + AE2 auto-build started (max "
                            + maxClicks + " passes)"));
            return;
        }
        StructureBuildCoordinator.Claim claim = StructureBuildCoordinator.claimOf(site.pos);
        if (claim == null || !claim.isOwnedBy(order.id)) {
            failOrder(rt, RtsI18n.zhEn(
                    "多方块自动搭建已丢失所有权（可能被其它任务停止/接管），请重试",
                    "Lost ownership of the multiblock auto-build (stopped or taken over); retry"));
            return;
        }
        StructureBuildCoordinator.Phase phase = claim.phase();
        if (phase == StructureBuildCoordinator.Phase.DONE) {
            order.setProgress(bp.blocks.size(), bp.blocks.size());
            if (!order.transition(BuildOrder.State.VERIFYING,
                    RtsI18n.zhEn("结构已确认成型，等待站点登记…",
                            "Structure confirmed formed; waiting for station registration…"))) {
                failOrder(rt, RtsI18n.zhEn("状态迁移失败（结构搭建 → 验收）",
                        "State transition failed (CONSTRUCTING -> VERIFYING)"));
                return;
            }
            rt.verifyStartMs = 0L;
            rt.multiVerifyStartMs = 0L;
            rt.lastScanRequestMs = 0L;
            tickMultiblockVerify(mc, rt, view, device);
            return;
        }
        if (phase == StructureBuildCoordinator.Phase.FAILED) {
            failOrder(rt, RtsI18n.zhEn("StructureLib 自动搭建失败：", "StructureLib auto-build failed: ")
                    + claim.message());
            return;
        }
        // CLAIMED / RUNNING：观察 TaskManager 回报的轮数/文案，超时才失败。
        String msg = claim.message();
        if (msg != null && !msg.isEmpty()) order.setDetail(msg);
        else order.setDetail(RtsI18n.zhEn("多方块搭建中…", "Constructing multiblock…"));
        if (rt.constructStartMs <= 0L) rt.constructStartMs = now;
        if (now - rt.constructStartMs >= MULTI_CONSTRUCT_TIMEOUT_MS) {
            failOrder(rt, RtsI18n.zhEn(
                    "多方块自动搭建超时（15 分钟）：请检查 AE2 是否有整套方块/仓室/线圈、全息投影仪与无线终端，再重试",
                    "Multiblock auto-build timed out (15 min): check AE2 has the blocks/hatches/coils, the Hologram Projector and the wireless terminal, then retry"));
        }
    }

    /**
     * S3 验收：控制器仍在/类型对 → 站点已登记为 GT_MULTIBLOCK 且 machineId == device.stationType
     * →（requiredTier &gt; 0 时）tier ≥ requiredTier。没有站点就每 1.5s 请求扫描并等最多 30s。
     * confirmedStructure 只用于超时原因区分（登记并不要求它：NULL 也会登记）。
     */
    private void tickMultiblockVerify(Minecraft mc, Runtime rt, BuildWorldView view, BuildDevice device) {
        BuildOrder order = rt.order;
        BuildOrder.Site site = order.getSite();
        if (site == null) {
            failOrder(rt, RtsI18n.zhEn("多方块站点确认缺少选址", "Multiblock verification has no site"));
            return;
        }
        if (!worldMatchesDevice(mc, rt, site)) {
            failOrder(rt, RtsI18n.zhEn("已放置的多方块控制器不存在或类型不符（可能被拆除），请重试",
                    "The placed multiblock controller is missing or the wrong type (maybe broken); retry"));
            return;
        }
        WorldStation station = null;
        try {
            station = StationRegistry.get().getStationAt(site.pos);
        } catch (Throwable ignored) {
        }
        if (station != null && station.type == StationType.GT_MULTIBLOCK
                && device.matchesStation(station.type, station.machineId)) {
            if (order.requiredTier > 0 && station.tier < order.requiredTier) {
                failOrder(rt, RtsI18n.zhEnf(
                        "已成型但站点 T%d 低于配方所需 T%d：能源仓等级不足，请升级/增加能源仓后重试",
                        "Formed, but the station tier T%d is below the required T%d: energy hatch tier is too low; upgrade/add energy hatches and retry",
                        station.tier, order.requiredTier));
                return;
            }
            order.setStationPos(site.pos);
            order.markSiteBuilt(site);
            // 用户 2026-12-23：建成不再自动纳入维护监视（否则删掉的维护 watch / 工单会被重新创建）。
            // 需要维护监视时显式用 autobuild_watch_add 纳入。
            order.setProgress(order.getProgressTotal(), order.getProgressTotal());
            String detail = RtsI18n.zhEnf("已建成并登记多方块站点：%s（%s，T%d）@%s",
                    "Built and registered the multiblock station: %s (%s, T%d) @%s",
                    device.displayName, station.machineId, station.tier, site.pos);
            GtnhRtsMod.LOG.info("[Build] Order {} multiblock station verified {} machineId={} tier={} @{}",
                    shortId(order), device.id, station.machineId, station.tier, site.pos);
            // S4 P3：最后一台 → 需要电力则进入 Stage.POWER（自动供电），否则直接 DONE。
            finishDeviceBuild(rt, site, detail, device.displayName);
            return;
        }

        long now = System.currentTimeMillis();
        if (rt.multiVerifyStartMs == 0L) rt.multiVerifyStartMs = now;
        try {
            ClientWarmupManager warmup = ClientWarmupManager.get();
            if (now - rt.lastScanRequestMs >= VERIFY_SCAN_INTERVAL_MS && !warmup.isStationScanPending()) {
                rt.lastScanRequestMs = now;
                warmup.requestStationScan(mc);
            }
        } catch (Throwable ignored) {
        }
        long waited = now - rt.multiVerifyStartMs;
        order.setDetail(RtsI18n.zhEnf("结构已搭建，等待站点登记（%ds/%ds）",
                "Structure built; waiting for station registration (%ds/%ds)",
                (int) (waited / 1000L), (int) (MULTI_VERIFY_TIMEOUT_MS / 1000L)));
        if (waited >= MULTI_VERIFY_TIMEOUT_MS) {
            String reason;
            if (station != null && station.type != StationType.GT_MULTIBLOCK) {
                reason = RtsI18n.zhEnf("已登记站点但类型不是多方块（%s / %s）",
                        "A station is registered but it is not a multiblock (%s / %s)",
                        station.type, station.machineId);
            } else if (station != null) {
                reason = RtsI18n.zhEnf(
                        "已登记站点但 machineId 不符（站点 %s，期望 %s）；可能 GT 的 primary recipeMap 不同，请重试",
                        "A station is registered but the machineId differs (station %s, expected %s); GT's primary recipeMap may differ; retry",
                        station.machineId, device.stationType);
            } else {
                reason = describeMissingStation(mc, rt, site.pos);
            }
            failOrder(rt, reason);
        }
    }

    /** 超时原因区分：未成型 / 已成型但未登记（缺输入输出口/权限/太远）/ 没有同步状态。 */
    private String describeMissingStation(Minecraft mc, Runtime rt, BlockPos3 pos) {
        Boolean formed = null;
        try {
            long since = rt.constructStartMs > 0L ? rt.constructStartMs : rt.multiVerifyStartMs;
            formed = GtMachineInspector.confirmedStructure(mc.theWorld, pos, since);
        } catch (Throwable ignored) {
        }
        if (Boolean.TRUE.equals(formed)) {
            return RtsI18n.zhEn(
                    "结构已成型，但未登记为可用站点：请确认控制器有至少一个输入端口与一个输出端口、工作区为启用的 MACHINES/BOTH、玩家在站点扫描半径内（默认 96，别远离结构），再重试",
                    "Structure is formed but not registered as a usable station: ensure at least one input and one output hatch/bus, the work area is an enabled MACHINES/BOTH area, and the player is within the station scan radius (default 96); then retry");
        }
        if (Boolean.FALSE.equals(formed)) {
            return RtsI18n.zhEn("结构未成型（缺方块/仓室/线圈或朝向不对）：请补料/检查结构后重试",
                    "Structure did not form (missing blocks/hatches/coils or wrong facing): restock/check the structure and retry");
        }
        return RtsI18n.zhEn(
                "结构搭建后未找到已登记的多方块站点：可能未成型（缺方块/仓室/线圈）、缺输入/输出端口、工作区权限不通过，或玩家离控制器超过站点扫描半径（默认 96）。请检查后重试",
                "No registered multiblock station was found after construction: it may not have formed (missing blocks/hatches/coils), lack input/output ports, fail work-area permission, or the player is beyond the station scan radius (default 96). Check and retry");
    }

    /** 取/提取控制器蓝图（extractor 自带缓存；只放控制器时按需提取一次）。 */
    private MultiblockBlueprint blueprintFor(Minecraft mc, Runtime rt, BuildDevice device) {
        if (rt.blueprint != null) return rt.blueprint;
        if (mc == null || mc.theWorld == null || device == null) return null;
        try {
            if (rt.devicePrototype == null) rt.devicePrototype = ItemKeyAdapter.toStack(device.itemKey);
            if (rt.devicePrototype == null) return null;
            rt.blueprint = MultiblockStructureExtractor.extract(rt.devicePrototype, mc.theWorld);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Build] Multiblock blueprint extract failed for {}: {}", device.id, t.toString());
            rt.blueprint = null;
        }
        return rt.blueprint;
    }

    /** 蓝图大小 + structureId 一致性（GT 更新导致蓝图变化就明确失败，不盲建）。 */
    private static String structureBlueprintProblem(BuildOrder order, MultiblockBlueprint bp) {
        String sizeProblem = MultiblockPlacement.sizeProblem(bp);
        if (sizeProblem != null) return sizeProblem;
        if (bp.blocks.size() <= 1) {
            return RtsI18n.zhEn("结构蓝图里只有控制器本体（无法确认整座结构，可能该控制器不支持 StructureLib 提示）",
                    "The structure blueprint only contains the controller (cannot confirm the structure; this controller may not support StructureLib hints)");
        }
        if (order.structureId != null && !order.structureId.isEmpty() && !order.structureId.equals(bp.id)) {
            return RtsI18n.zhEnf("结构蓝图已变化（存档 %s，当前 %s）：GT/StructureLib 可能已更新，请重试或重新下单",
                    "The structure blueprint changed (saved %s, current %s): GT/StructureLib may have updated; retry or re-order",
                    order.structureId, bp.id);
        }
        return null;
    }

    /** S3：订单显式指定的控制器朝向；未指定（空/UNKNOWN）返回 null（= 逐候选「正面朝玩家」）。 */
    private static ForgeDirection explicitFacingOf(BuildOrder order) {
        if (order == null || order.structureFacing == null || order.structureFacing.isEmpty()) return null;
        try {
            ForgeDirection f = ForgeDirection.valueOf(order.structureFacing);
            return MultiblockPlacement.isHorizontal(f) ? f : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    /**
     * StructureLib 原生路径的前置（与 TaskManager.tryAutoTriggerStructureLibBuild 相同的条件）：
     * 可用 + 控制器 survival-constructable + 已连 AE2 无线终端 + 投影仪在背包/AE2 里（或可从 AE2 拉取）。
     * 返回 null = 前置满足；否则是缺项说明。
     */
    private String nativeStructurePrerequisites(Minecraft mc, BlockPos3 pos) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            return RtsI18n.zhEn("不在世界中", "Not in world");
        }
        if (!StructureLibBridge.isAvailable()) {
            return RtsI18n.zhEn("StructureLib 未加载", "StructureLib not loaded");
        }
        if (!UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)) {
            return RtsI18n.zhEn("未连接 AE2 无线终端", "No linked AE2 wireless terminal");
        }
        net.minecraft.tileentity.TileEntity te = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        if (!StructureLibBridge.isSurvivalConstructableController(te)) {
            return RtsI18n.zhEn("该控制器不是 StructureLib 可生存构建控制器",
                    "This controller is not a StructureLib survival-constructable controller");
        }
        if (StructureLibBridge.findHologramProjectorSlot(mc.thePlayer) < 0) {
            boolean inAe2 = false;
            boolean canPick = false;
            try {
                inAe2 = StationRegistry.get().getStoredCountIn(StationRegistry.AE2_WIRELESS_POS,
                        StructureLibBridge.getHologramProjectorKey()) > 0;
                canPick = !StationRegistry.get().hasCachedStorage(StationRegistry.AE2_WIRELESS_POS)
                        && UnifiedStorageBridge.isAe2PickBlockSupported();
            } catch (Throwable ignored) {
            }
            if (!inAe2 && !canPick) {
                return RtsI18n.zhEn("缺少 StructureLib 全息投影仪（背包/AE2 里都没有，且无法从 AE2 拉取）",
                        "Missing StructureLib Hologram Projector (not in inventory/AE2 and cannot be pulled)");
            }
        }
        return null;
    }

    /** maxClicks = clamp(ceil(blocks / autoPlaceBudget) * 4 + 8, 40, 200)。 */
    private static int multiblockMaxClicks(MultiblockBlueprint bp) {
        int budget = 1;
        try {
            budget = Math.max(1, StructureLibBridge.getAutoPlaceBudget());
        } catch (Throwable ignored) {
        }
        int blocks = bp == null || bp.blocks == null ? 1 : Math.max(1, bp.blocks.size());
        int clicks = (int) Math.ceil(blocks / (double) budget) * 4 + 8;
        return Math.max(40, Math.min(200, clicks));
    }

    /**
     * 释放本订单对结构控制器的所有权：如仍是本订单启动的 StructureLib 动作则取消，
     * 然后 release claim。成功/失败/取消/切维度/重建 Runtime 时都调用（可重复调用）。
     */
    private void releaseStructureClaim(Runtime rt) {
        if (rt == null) return;
        BlockPos3 pos = rt.claimedPos;
        if (pos == null && rt.order != null && rt.order.getSite() != null) pos = rt.order.getSite().pos;
        if (pos != null && rt.structureClaimed) {
            if (rt.constructStarted) {
                try {
                    TaskManager.get().cancelStructureLibAutoBuild(pos, rt.order.id);
                } catch (Throwable ignored) {
                }
            }
            try {
                StructureBuildCoordinator.release(pos, rt.order.id);
            } catch (Throwable ignored) {
            }
        }
        rt.structureClaimed = false;
        rt.constructStarted = false;
        rt.claimedPos = null;
    }

    /**
     * 其它多方块订单的整机保留盒（site + device 蓝图按朝向旋转后的 AABB）：
     * 新选址的整机与它们重叠会被拒绝（{@link MultiblockSitePlanner.Reject#RESERVED}）。
     * 没有蓝图（提取失败/非多方块）就跳过。
     */
    private List<AreaBox> collectReservedBoxes(Minecraft mc, BuildOrder order) {
        List<AreaBox> out = new ArrayList<>();
        if (mc == null || mc.theWorld == null) return out;
        for (BuildOrder other : orders) {
            if (other == null || other == order || !other.isStructure()) continue;
            BuildOrder.Site os = other.getSite();
            if (os == null || os.pos == null) continue;
            BuildDevice od = lookupDevice(other.deviceId);
            if (od == null || !od.multiblock) continue;
            MultiblockBlueprint obp = null;
            try {
                ItemStack stack = ItemKeyAdapter.toStack(od.itemKey);
                if (stack != null) obp = MultiblockStructureExtractor.extract(stack, mc.theWorld);
            } catch (Throwable ignored) {
            }
            if (obp == null || obp.blocks == null || obp.blocks.isEmpty()) continue;
            out.add(MultiblockPlacement.footprintOf(os.pos, obp, os.facing));
        }
        return out;
    }

    private void enterVerifying(Runtime rt) {
        rt.order.transition(BuildOrder.State.VERIFYING,
                RtsI18n.zhEn("已放置，等待站点登记…", "Placed; waiting for station registration…"));
        rt.verifyStartMs = 0L;
        rt.lastScanRequestMs = 0L;
    }

    /**
     * 排式布局（机器抬到第二格，y0+2 下面是空气）的「临时支撑块」：
     * 站点周围既没有实心相邻方块、也没有相邻待放投影时，在站点正下方垫一块临时支撑块
     * （型号 = 工作区设置的 row.supportItem，默认圆石）。它落在整平地面上能被放下去，
     * 有了它，机器投影就有依附面。机器放好进 VERIFYING 后由 {@link #releaseScaffold} 撤掉。
     *
     * <p>不是排式布局的普通订单（站点在 y0+1、下面就是地面）本来就有支撑 → 这里什么都不做。</p>
     */
    private void ensureScaffoldForSite(Minecraft mc, Runtime rt, BuildWorldView view, BuildOrder.Site site) {
        if (site == null || site.pos == null || mc == null || mc.theWorld == null) return;
        if (site.pos.equals(rt.scaffoldForSite)) return; // 这个站点已经试过垫块了
        if (ProjectionManager.hasAdjacentSupport(mc.theWorld, site.pos)) return;
        ProjectionManager pm = ProjectionManager.get();
        if (pm.hasAdjacentPendingProjection(rt.order.dim, site.pos)) return;
        BlockPos3 below = new BlockPos3(site.pos.x, site.pos.y - 1, site.pos.z);
        if (!view.isAir(below.x, below.y, below.z) || view.isLiquid(below.x, below.y, below.z)) return;
        if (view.isProtected(below.x, below.y, below.z)) return;
        String itemId = StorageAccessConfig.get().getRowSupportItem();
        ItemKey key = ItemKey.fromCanonicalKey(itemId);
        if (key == null) return;
        ItemStack proto = ItemKeyAdapter.toStack(key);
        if (proto == null) return;
        GhostProjection gp = pm.addProjection(mc.theWorld, below, proto, ForgeDirection.UNKNOWN,
                scaffoldGroupLabel(rt.order), false);
        if (gp == null) return;
        rt.scaffoldForSite = site.pos;
        rt.scaffoldPos = below;
        rt.scaffoldProjection = gp;
        rt.order.setDetail(RtsI18n.zhEn("机器位下面没有支撑，先垫一块临时支撑块 @" + below + "…",
                "No support under the machine slot; placing a temporary scaffold @" + below + "…"));
    }

    /** 机器放好了 → 把临时支撑块交给自动拆除（没开自动拆除就留警告，不挡订单）。 */
    private void releaseScaffold(Minecraft mc, Runtime rt) {
        BlockPos3 pos = rt.scaffoldPos;
        rt.scaffoldForSite = null;
        rt.scaffoldPos = null;
        rt.scaffoldProjection = null;
        if (pos == null || mc == null || mc.theWorld == null) return;
        try {
            DemolitionManager dm = DemolitionManager.get();
            if (dm.isAutoDemolishEnabled()) {
                java.util.List<BlockPos3> one = new java.util.ArrayList<>();
                one.add(pos);
                dm.addTargetsBatch(mc.theWorld, one, RtsI18n.zhEn("建设：撤临时支撑块", "Build: remove scaffold"), false);
            } else {
                rt.order.setDetail(RtsI18n.zhEn("机器已放下，但临时支撑块还在 @" + pos
                                + "（自动拆除没开）——请手动拆掉，机器下面要留空",
                        "Machine placed, but the temporary scaffold is still @" + pos
                                + " (auto-demolish is off); remove it so the space under the machine stays clear"));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 临时支撑块投影的 groupLabel（与设备/整平投影区分开）。 */
    static String scaffoldGroupLabel(BuildOrder order) {
        return "建设支撑:" + shortId(order);
    }

    private void tickVerify(Minecraft mc, Runtime rt, BuildWorldView view, BuildDevice device) {
        BuildOrder order = rt.order;
        BuildOrder.Site site = order.getSite();
        if (site == null) {
            failOrder(rt, RtsI18n.zhEn("站点确认缺少选址", "Station verification has no site"));
            return;
        }
        if (!worldMatchesDevice(mc, rt, site)) {
            failOrder(rt, RtsI18n.zhEn("已放置的设备方块不存在或类型不符",
                    "Placed device block is missing or has the wrong type"));
            return;
        }
        WorldStation station = null;
        try {
            station = StationRegistry.get().getStationAt(site.pos);
        } catch (Throwable ignored) {
        }
        if (station != null && device.matchesStation(station.type, station.machineId)) {
            order.setStationPos(site.pos);
            order.markSiteBuilt(site);
            // 用户 2026-12-23：建成不再自动纳入维护监视（否则删掉的维护 watch / 工单会被重新创建）。
            int built = order.getSitesBuilt();
            GtnhRtsMod.LOG.info("[Build] Order {} {} built ({}/{}) @{}", shortId(order), device.id, built,
                    order.count, site.pos);
            releaseScaffold(mc, rt); // 机器已放下 → 撤掉临时支撑块（下面要留空给漏斗）
            if (built < order.count) {
                advanceToNextSite(mc, rt, view, device);
                return;
            }
            String detail = order.count > 1
                    ? RtsI18n.zhEnf("已建成 %d 台%s并登记为站点（最后一台 @%s）",
                            "Built %d %s and registered them as stations (last @%s)",
                            built, device.displayName, site.pos)
                    : RtsI18n.zhEnf("已建成并登记为站点：%s @%s",
                            "Built and registered as a station: %s @%s", device.displayName, site.pos);
            // S4 P3：最后一台 → 需要电力则进入 Stage.POWER（自动供电），否则直接 DONE。
            finishDeviceBuild(rt, site, detail, device.displayName);
            return;
        }

        long now = System.currentTimeMillis();
        if (rt.verifyStartMs == 0L) {
            rt.verifyStartMs = now;
            // Retry the exact previously placed site when an older ledger missed a block-only workstation.
            if (station == null && order.getAttempts() > 0
                    && ("cauldron".equals(device.id) || "crafting_table".equals(device.id))) {
                com.rtsforeman.scan.ForemanStations.get().onBlockPlaced(
                        mc.theWorld.provider.dimensionId, site.pos.x, site.pos.y, site.pos.z);
            }
        }
        try {
            ClientWarmupManager warmup = ClientWarmupManager.get();
            if (now - rt.lastScanRequestMs >= VERIFY_SCAN_INTERVAL_MS && !warmup.isStationScanPending()) {
                rt.lastScanRequestMs = now;
                warmup.requestStationScan(mc);
            }
        } catch (Throwable ignored) {
        }
        long waited = now - rt.verifyStartMs;
        order.setDetail(RtsI18n.zhEnf("已放置，等待站点登记（%ds/%ds）",
                "Placed; waiting for station registration (%ds/%ds)",
                (int) (waited / 1000L), (int) (VERIFY_TIMEOUT_MS / 1000L)));
        if (waited >= VERIFY_TIMEOUT_MS) {
            failOrder(rt, RtsI18n.zhEn("已放置但未登记为站点（请确认选区是启用的 MACHINES/BOTH 工作区、rtsforeman 正常；可重试补确认）",
                    "Placed but not registered as a station (check the area is an enabled MACHINES/BOTH work area and rtsforeman is running; retry to re-verify)"));
        }
    }

    /**
     * 建设 ↔ 路径规划适配器的本地接线：「当前可达的最近方块」——
     * 在 pendingSites 里用 {@link com.rtsforeman.legacy.building.placement.LocalWalkNavAdapter} 的本地步行 BFS
     * 算 walkCost，选最小的那一台（打平按 planner 顺序）。全都不可达 / 出错 → 退回 pending.get(0)（旧行为）。
     */
    private BuildOrder.Site pickReachableSite(Minecraft mc, BuildOrder order) {
        List<BuildOrder.Site> pending = order.getPendingSites();
        if (pending == null || pending.isEmpty()) return null;
        // 排式工序门控：只有「当前排的 MACHINES 阶段」的槽位才允许选；同一阶段内仍按可达最近排序。
        List<BuildOrder.Site> pool =
                com.rtsforeman.legacy.building.construction.RowBuildFlow.filterSites(mc, pending);
        if (pool == null || pool.isEmpty()) return null;
        if (!com.rtsforeman.legacy.building.placement.PlacementNavConfig.isReachEnabled()) return pool.get(0);
        try {
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            com.rtsforeman.legacy.building.placement.LocalWalkNavAdapter nav =
                    new com.rtsforeman.legacy.building.placement.LocalWalkNavAdapter(mc.theWorld, 6000);
            List<com.rtsforeman.legacy.building.placement.PlacementTarget> targets = new ArrayList<>();
            for (int i = 0; i < pool.size(); i++) {
                targets.add(new com.rtsforeman.legacy.building.placement.PlacementTarget(
                        pool.get(i).pos, "MACHINE", i));
            }
            com.rtsforeman.legacy.building.placement.ReachablePlacementPlanner.Decision d =
                    com.rtsforeman.legacy.building.placement.ReachablePlacementPlanner.next(nav, feet, targets);
            if (d.found() && d.target.hintOrder >= 0 && d.target.hintOrder < pool.size()) {
                return pool.get(d.target.hintOrder);
            }
        } catch (Throwable ignored) {
        }
        return pool.get(0);
    }

    /** 把可达的 pendingSites 按 walkCost 排到前面（其余保持原序）；下一台仍用 get(0) 的逻辑不变。 */
    private List<BuildOrder.Site> reachableFirst(Minecraft mc, List<BuildOrder.Site> pending) {
        if (pending == null || pending.size() <= 1) return pending;
        if (!com.rtsforeman.legacy.building.placement.PlacementNavConfig.isReachEnabled()) return pending;
        try {
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            com.rtsforeman.legacy.building.placement.LocalWalkNavAdapter nav =
                    new com.rtsforeman.legacy.building.placement.LocalWalkNavAdapter(mc.theWorld, 6000);
            List<com.rtsforeman.legacy.building.placement.PlacementTarget> targets = new ArrayList<>();
            for (int i = 0; i < pending.size(); i++) {
                targets.add(new com.rtsforeman.legacy.building.placement.PlacementTarget(
                        pending.get(i).pos, "MACHINE", i));
            }
            // 路线（最近邻）：从当前站位起，选最近 → 站到它的站位 → 再选最近…（不再只是按当前点排序）
            List<com.rtsforeman.legacy.building.placement.ReachablePlacementPlanner.Decision> ordered =
                    com.rtsforeman.legacy.building.placement.ReachablePlacementPlanner.route(nav, feet, targets);
            if (ordered.isEmpty()) return pending;
            List<BuildOrder.Site> out = new ArrayList<>(pending.size());
            java.util.Set<Integer> used = new java.util.HashSet<>();
            for (com.rtsforeman.legacy.building.placement.ReachablePlacementPlanner.Decision d : ordered) {
                int idx = d.target.hintOrder;
                if (idx >= 0 && idx < pending.size() && used.add(idx)) out.add(pending.get(idx));
            }
            for (int i = 0; i < pending.size(); i++) if (!used.contains(i)) out.add(pending.get(i));
            return out;
        } catch (Throwable ignored) {
            return pending;
        }
    }

    /**
     * S1：一台建成后推进到待建列表里的下一台。下一位置若已不可用（被别人占了/支撑没了等）就跳过；
     * 待建列表耗尽则清空当前选址，下一 tick 按剩余台数重新排布（仍满足成排/通道/朝向一致）。
     */
    private void advanceToNextSite(Minecraft mc, Runtime rt, BuildWorldView view, BuildDevice device) {
        BuildOrder order = rt.order;
        int placeY = order.getResolvedY() + 1;
        List<BuildOrder.Site> all = new ArrayList<>(order.getPendingSites());
        // 排式工序门控：先只取当前排 MACHINES 阶段允许的槽位，再在同一阶段内按可达最近排。
        List<BuildOrder.Site> allowed =
                com.rtsforeman.legacy.building.construction.RowBuildFlow.filterSites(mc, all);
        List<BuildOrder.Site> pending = reachableFirst(mc, new ArrayList<>(allowed));
        List<BlockPos3> obstacles = collectObstacles(order);
        while (!pending.isEmpty()) {
            BuildOrder.Site next = pending.get(0);
            // 排式布局的机器在第二格（y0+2）、下面留空、相邻无间隔：不能用普通「着地 + 间距」规则复核，
            // 否则会把它当成不可用而丢掉，退回 AUTO 排布。抬高的用排式布局自己的单格规则。
            boolean nextUsable;
            com.rtsforeman.legacy.building.construction.RowLayoutPolicy rowPolicy = null;
            if (RowBuildFlow.isRowOrder(mc, order.id)) {
                rowPolicy = com.rtsforeman.legacy.building.construction.RowLayoutPolicies.forDevice(device);
            }
            if (rowPolicy != null) {
                // 排式槽位（GT 第二层 / 熔炉·箱子 3 层 / 默认单方块第一层）：按设备族的策略复核。
                // 多层堆叠时上层的下面是下一层的机器、默认单方块第一层贴地 → 都不能套「下面必须空气」。
                boolean scaffoldBelow = RowSupplyScaffolds.isWatched(order.dim,
                        next.pos.x, next.pos.y - 1, next.pos.z);
                nextUsable = rowPolicy.pendingCellUsable(order.box, view, next.pos, scaffoldBelow);
            } else if (next.pos.y == placeY + 1) {
                nextUsable = RowLayoutPlanner.usableCellPending(order.box, next.pos.y, view, next.pos);
                // 排式工序的临时支撑块还垫在下面 → 下面暂时不是空气，但这一格仍是可用的（建完会撤支撑）。
                if (!nextUsable && RowSupplyScaffolds.isWatched(order.dim,
                        next.pos.x, next.pos.y - 1, next.pos.z)) {
                    nextUsable = RowLayoutPlanner.usableCellPending(order.box, next.pos.y, view, next.pos, true);
                }
            } else {
                nextUsable = BatchSitePlanner.isUsable(order.box, placeY, device, view, obstacles,
                        SiteSelector.DEFAULT_SPACING, next.pos);
            }
            if (!nextUsable) {
                pending.remove(0);
                all.remove(next);
                GtnhRtsMod.LOG.info("[Build] Order {} planned site {} is no longer usable; skipped",
                        shortId(order), next.pos);
                continue;
            }
            order.setPendingSites(all);
            order.setSite(next);
            rt.projection = null;
            rt.verifyStartMs = 0L;
            rt.lastScanRequestMs = 0L;
            if (!order.transition(BuildOrder.State.PLACING,
                    RtsI18n.zhEn("已建成 " + order.getSitesBuilt() + "/" + order.count + " 台，准备下一台 "
                                    + next.pos + "…",
                            "Built " + order.getSitesBuilt() + "/" + order.count
                                    + "; preparing the next one at " + next.pos + "…"))) {
                failOrder(rt, RtsI18n.zhEn("状态迁移失败（下一台）", "State transition failed (next device)"));
            }
            return;
        }
        order.setPendingSites(all);
        order.setSite(null);
        rt.projection = null;
        rt.verifyStartMs = 0L;
        rt.lastScanRequestMs = 0L;
        if (!all.isEmpty()) {
            // 还有待建位置，但当前排还没到 MACHINES 阶段 → 回 SITE_SEARCH 等工序推进（不清待建列表）。
            order.transition(BuildOrder.State.SITE_SEARCH,
                    RtsI18n.zhEn("等待本排工序（临时支撑 → 供能设备 → 线缆 → 机器）…",
                            "Waiting for this row's earlier step (scaffold → supply → lines → machines)…"));
            return;
        }
        order.transition(BuildOrder.State.SITE_SEARCH,
                RtsI18n.zhEn("已建成 " + order.getSitesBuilt() + "/" + order.count + " 台，重新选址…",
                        "Built " + order.getSitesBuilt() + "/" + order.count + "; selecting next sites…"));
    }

    // =====================================================================
    //  POWER（S4 P3）：设备建成后自动供电 —— 镜像 PowerTicketManager 的共享工单
    // =====================================================================

    /**
     * S4 P3：最后一台设备建成并登记后的分岔。
     * <ul>
     *   <li>非设备订单 / 非电力站点（原版炉、工作台、炼药锅、蒸汽机…）没有 EU 需求 → 直接 DONE；</li>
     *   <li>用户显式 skipPower → 不供电直接 DONE（detail/powerWarning 记警告）；</li>
     *   <li>有电力需求 → Stage.POWER + POWER_PLANNING，提交一张 ownerOrderId=本单 的共享供电工单
     *       （sinks = 全部已建成站点），之后每 tick 由 {@link #tickPower} 镜像工单状态。</li>
     * </ul>
     */
    private void finishDeviceBuild(Runtime rt, BuildOrder.Site site, String detail, String deviceLabel) {
        BuildOrder order = rt.order;
        boolean electric = false;
        if (!order.isSkipPower() && order.isDeviceBuild()) {
            try {
                electric = PowerTicketManager.get().orderNeedsPower(order);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[Build] orderNeedsPower failed for {}: {}", shortId(order), t.toString());
                electric = false;
            }
        }
        if (!electric) {
            String warning = "";
            if (order.isSkipPower()) {
                warning = RtsI18n.zhEn("已跳过自动供电（用户要求）：设备已建成，请手动接入电源",
                        "Automatic power supply skipped at user request: devices are built; connect power manually");
                order.setPowerWarning(warning);
                order.setPowerTicketState("SKIPPED");
            }
            String doneDetail = warning.isEmpty() ? detail : detail + "；" + warning;
            if (order.markDone(site.pos, doneDetail)) {
                GtnhRtsMod.LOG.info("[Build] Order {} DONE: {} x{} dim={}{}",
                        shortId(order), order.deviceId, order.count, order.dim,
                        warning.isEmpty() ? "" : " (power skipped)");
                ProjectionManager.postHudToast(RtsI18n.zhEn("建设完成：", "Construction complete: ")
                        + deviceLabel + (order.count > 1 ? " ×" + order.count : "") + " @" + site.pos);
                releaseStructureClaim(rt);
                if (runtime == rt) runtime = null;
            } else {
                failOrder(rt, RtsI18n.zhEn("完成状态迁移失败", "Could not transition to DONE"));
            }
            return;
        }
        if (!order.beginPowerStage(RtsI18n.zhEn("设备已全部建成，准备自动供电…",
                "All devices built; preparing automatic power supply…"))) {
            failOrder(rt, RtsI18n.zhEn("供电阶段状态迁移失败", "Could not transition to the power stage"));
            return;
        }
        rt.powerResubmitAtMs = 0L;
        GtnhRtsMod.LOG.info("[Build] Order {} devices built; entering POWER ({} site(s))",
                shortId(order), order.getBuiltSites().size());
        submitPowerTicket(rt);
    }

    /**
     * 提交/复用订单的共享供电工单（ticket 丢失或上次提交失败时也会重试）。
     * 失败（例如工单数上限/站点尚未同步）→ POWER_BLOCKED + 原因；tickPower 每
     * {@link #POWER_RESUBMIT_INTERVAL_MS} 重试一次提交。
     */
    private boolean submitPowerTicket(Runtime rt) {
        BuildOrder order = rt.order;
        rt.powerResubmitAtMs = System.currentTimeMillis() + POWER_RESUBMIT_INTERVAL_MS;
        PowerTicketManager.SubmitResult r;
        try {
            r = PowerTicketManager.get().submitForOrder(order.id, "", 0, -1L);
        } catch (Throwable t) {
            r = null;
            GtnhRtsMod.LOG.warn("[Build] Power ticket submit failed for {}: {}", shortId(order), t.toString());
        }
        if (r != null && r.ok && r.ticket != null) {
            order.setPowerTicketId(r.ticket.id());
            return true;
        }
        String reason = r != null && r.error != null && !r.error.isEmpty() ? r.error
                : RtsI18n.zhEn("供电工单提交失败", "Power ticket submit failed");
        if (order.getState() != BuildOrder.State.POWER_BLOCKED) {
            order.syncPowerState(BuildOrder.State.POWER_BLOCKED, reason);
        } else {
            order.setDetail(reason);
        }
        order.setPowerError(reason);
        return false;
    }

    /**
     * S4 P3：Stage.POWER 每 tick 只做「镜像工单状态 → 订单（+ 按需补交 ticket）」。真正的选源/布线/验证
     * 由 PowerTicketManager 独立推进；订单状态只按合法迁移跟随工单：
     * PLANNING→POWER_PLANNING、PLACING/CONNECTING→POWER_WIRING、VERIFYING→VERIFYING、
     * BLOCKED→POWER_BLOCKED、FAILED→FAILED、CANCELLED→CANCELLED、DONE→DONE。
     */
    private void tickPower(Minecraft mc, Runtime rt) {
        BuildOrder order = rt.order;
        if (order.isSkipPower() && order.getState() != BuildOrder.State.DONE) {
            skipPowerAndComplete(order.id);
            return;
        }
        PowerTicketManager pm = PowerTicketManager.get();
        String ticketId = order.getPowerTicketId();
        PowerTicket ticket = ticketId == null || ticketId.isEmpty() ? null : pm.findTicket(ticketId);
        long now = System.currentTimeMillis();
        if (ticket == null) {
            if (now < rt.powerResubmitAtMs) return;
            if (!submitPowerTicket(rt)) return;
            ticket = pm.findTicket(order.getPowerTicketId());
            if (ticket == null) return;
        }
        mirrorPowerTicket(order, ticket);
        if (order.getState().isTerminal()) {
            if (order.getState() == BuildOrder.State.DONE) {
                GtnhRtsMod.LOG.info("[Build] Order {} DONE (powered): {} x{} dim={} ticket={}",
                        shortId(order), order.deviceId, order.count, order.dim, ticket.id());
                ProjectionManager.postHudToast(RtsI18n.zhEn("建设完成并已供电：", "Construction complete and powered: ")
                        + displayNameOf(order) + (order.count > 1 ? " ×" + order.count : ""));
            } else {
                GtnhRtsMod.LOG.warn("[Build] Order {} ended in {} while mirroring power ticket {} ({})",
                        shortId(order), order.getState(), ticket.id(), ticket.lastError());
                ProjectionManager.postHudToast(RtsI18n.zhEn("供电未完成：", "Power supply did not complete: ")
                        + (order.getLastError().isEmpty() ? ticket.detail() : order.getLastError()));
            }
            if (runtime == rt) runtime = null;
        }
    }

    /** 把工单状态/详情镜像进订单（只走 BuildOrder.syncPowerState 的合法迁移，必要时经过中间状态补齐）。 */
    private static void mirrorPowerTicket(BuildOrder order, PowerTicket ticket) {
        BuildOrder.State target = BuildOrder.powerStateFor(ticket.state());
        if (target == null) return;
        String detail = ticket.detail() == null ? "" : ticket.detail();
        boolean reached = order.syncPowerState(target, detail);
        order.setPowerTicketState(ticket.state().name());
        if (!reached) {
            GtnhRtsMod.LOG.warn("[Build] Order {} could not mirror power ticket state {} -> {} (order state {})",
                    shortId(order), ticket.state(), target, order.getState());
            return;
        }
        if (target == BuildOrder.State.DONE) {
            order.setPowerError("");
            order.setDetail(RtsI18n.zhEnf("已建成并供电（工单 %s）：%s",
                    "Built and powered (ticket %s): %s", ticket.id(), detail));
        } else if (target == BuildOrder.State.POWER_BLOCKED || target == BuildOrder.State.FAILED
                || target == BuildOrder.State.CANCELLED) {
            String reason = detail;
            if (ticket.lastError() != null && !ticket.lastError().isEmpty()) {
                reason = "[" + ticket.lastError() + "] " + reason;
            }
            order.setPowerError(reason);
        }
    }

    private String displayNameOf(BuildOrder order) {
        BuildDevice d = lookupDevice(order.deviceId);
        return d != null && d.displayName != null ? d.displayName : order.deviceId;
    }

    /** 取消订单时同步取消其关联的非终态供电工单（未完成线缆投影移除，已落地线缆保留）。 */
    private void cancelOrderPowerTicket(BuildOrder order) {
        String ticketId = order.getPowerTicketId();
        if (ticketId == null || ticketId.isEmpty()) return;
        try {
            PowerTicketManager pm = PowerTicketManager.get();
            PowerTicket t = pm.findTicket(ticketId);
            if (t != null && !t.state().isTerminal()) {
                PowerTicketManager.ActionResult r = pm.cancel(ticketId);
                if (!r.ok) {
                    GtnhRtsMod.LOG.warn("[Build] Could not cancel power ticket {} for order {}: {}",
                            ticketId, shortId(order), r.error);
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Build] cancel power ticket failed for {}: {}", shortId(order), t.toString());
        }
    }

    /**
     * S4 P3：供电阶段重试 —— 只重试关联的供电工单（BLOCKED/FAILED/CANCELLED → PLANNING），不重建已建成设备；
     * ticket 丢失则回到 POWER_PLANNING 由 tickPower 重新提交。对 POWER_BLOCKED（非终态、占用 runtime）也允许。
     */
    private boolean retryPowerOrder(BuildOrder order) {
        BuildOrder.State st = order.getState();
        if (st != BuildOrder.State.POWER_BLOCKED && st != BuildOrder.State.FAILED
                && st != BuildOrder.State.CANCELLED && st != BuildOrder.State.QUEUED) return false;
        String ticketId = order.getPowerTicketId();
        PowerTicket ticket = ticketId == null || ticketId.isEmpty() ? null
                : PowerTicketManager.get().findTicket(ticketId);
        if (ticket != null) {
            PowerTicket.State ts = ticket.state();
            if (ts == PowerTicket.State.BLOCKED || ts == PowerTicket.State.FAILED
                    || ts == PowerTicket.State.CANCELLED) {
                PowerTicketManager.ActionResult r = PowerTicketManager.get().retry(ticketId);
                if (!r.ok) return false;
            }
        }
        if (!order.retryPower()) return false;
        Runtime rt = runtime;
        if (rt != null && rt.order == order) rt.powerResubmitAtMs = 0L;
        rearmAutoLoopsForOrderIntent();
        dirty = true;
        saveIfDirty();
        GtnhRtsMod.LOG.info("[Build] Order {} power retry requested (ticket {})", shortId(order),
                order.getPowerTicketId());
        return true;
    }

    /**
     * S4 P3：用户显式「跳过供电并完成」——只允许 Stage.POWER 且未 DONE/CANCELLED 的订单。
     * 取消未完成供电工单（已落地线缆保留），订单记「未供电（原因）」→ DONE，并写 powerWarning。
     * 这是唯一允许从供电阶段直接到 DONE 的入口（必须用户显式调用）。
     */
    public boolean skipPowerAndComplete(String id) {
        BuildOrder order = findOrder(id);
        if (order == null) return false;
        if (order.getStage() != BuildOrder.Stage.POWER) return false;
        BuildOrder.State st = order.getState();
        if (st == BuildOrder.State.DONE || st == BuildOrder.State.CANCELLED) return false;
        String reason = order.getLastError() == null ? "" : order.getLastError();
        if (reason.isEmpty()) {
            try {
                String tid = order.getPowerTicketId();
                PowerTicket t = tid == null ? null : PowerTicketManager.get().findTicket(tid);
                if (t != null) reason = t.detail() == null ? "" : t.detail();
            } catch (Throwable ignored) {
            }
        }
        cancelOrderPowerTicket(order);
        Runtime rt = runtime;
        if (rt != null && rt.order == order) {
            try {
                cleanupRuntime(rt);
            } catch (Throwable ignored) {
            }
            runtime = null;
        }
        String warning = reason.isEmpty()
                ? RtsI18n.zhEn("未供电（用户跳过供电）", "Not powered (power skipped by user)")
                : RtsI18n.zhEnf("未供电（用户跳过供电）：%s", "Not powered (power skipped by user): %s", reason);
        String detail = RtsI18n.zhEnf("建设完成：%d 台设备已建成；%s",
                "Construction complete: %d device(s) built; %s", order.getSitesBuilt(), warning);
        if (!order.skipPowerComplete(detail, warning)) return false;
        dirty = true;
        saveIfDirty();
        GtnhRtsMod.LOG.info("[Build] Order {} completed WITHOUT power at user request: {}", shortId(order), warning);
        ProjectionManager.postHudToast(RtsI18n.zhEn("建设完成（未供电）：", "Construction complete (not powered): ")
                + displayNameOf(order));
        return true;
    }

    // =====================================================================
    //  ROOF（S2）：顶棚 —— 独立订单，不需要设备、不整平
    // =====================================================================

    /**
     * 顶棚执行状态机：规划 → 按「当前有相邻实心支撑」的格位分批加 GhostProjection（与整平填充同一条
     * ProjectionManager → TaskManager → BlockPlaceAction 链）→ 轮询投影/世界方块 → 复核 → DONE。
     *
     * <p>只给有相邻实心支撑的格位加投影：右键放置需要点击一个方块面；已有方块（墙、柱子、地形）和
     * 先前铺好的顶棚方块自然成为下一圈的支撑，因此从支撑前沿逐圈向内推进。没有可用前沿时明确失败，
     * 避免把注定无法放置的投影交给 TaskManager 反复重试。</p>
     */
    private void tickRoof(Minecraft mc, Runtime rt) {
        BuildOrder order = rt.order;
        final int dim = order.dim;
        BuildWorldView view = new MinecraftBuildWorldView(mc.theWorld);
        ProjectionManager pm = ProjectionManager.get();

        if (rt.roofPlan == null) {
            RoofPlanner.Plan first = computeRoofPlan(mc, rt, view);
            if (first == null) return;
            rt.roofPlan = first;
            rt.roofRounds = 0;
            if (!first.isValid()) {
                failOrder(rt, first.warnings.isEmpty()
                        ? RtsI18n.zhEn("顶棚高度无效", "Invalid roof height") : first.warnings.get(0));
                return;
            }
            rt.roofTotal = first.needed();
            rt.roofSkippedSummary = first.blockedSummary();
            if (!ensureRoofItem(rt, first)) return;
            order.setProgress(0, rt.roofTotal);
            if (rt.roofTotal == 0) {
                finishRoof(rt, first);
                return;
            }
            order.setDetail(RtsI18n.zhEnf("顶棚：准备铺设 %d 格（y=%d，%s）",
                    "Roof: preparing %d block(s) at y=%d (%s)",
                    rt.roofTotal, order.roofY, rt.roofKey.displayName));
        }
        RoofPlanner.Plan plan = rt.roofPlan;
        final ItemKey roofKey = rt.roofKey;

        // 1) 轮询本批已入队的顶棚投影
        if (!rt.roofPending.isEmpty()) {
            List<BlockPos3> done = new ArrayList<>();
            for (BlockPos3 pos : rt.roofPending) {
                if (matchesRoof(mc, rt, pos)) {
                    done.add(pos);
                    continue;
                }
                GhostProjection gp = pm.getProjection(dim, pos);
                if (gp == null) {
                    failOrder(rt, RtsI18n.zhEn("顶棚投影被移除（可能被手动清除）@",
                            "Roof projection was removed (maybe cleared manually) @") + pos);
                    return;
                }
                if (!sameItem(gp.itemKey, roofKey)) {
                    failOrder(rt, RtsI18n.zhEn("顶棚位置被其它投影占用 @",
                            "Roof position is occupied by another projection @") + pos);
                    return;
                }
                if (gp.getStatus() == GhostProjection.Status.FAILED
                        && gp.getFailCount() >= ProjectionManager.MAX_AUTO_RETRIES) {
                    failOrder(rt, RtsI18n.zhEn("顶棚放置失败：", "Roof placement failed: ")
                            + gp.getStatusDetail() + " @" + pos);
                    return;
                }
            }
            rt.roofPending.removeAll(done);
        }

        // 2) 本批全部完成后：继续下一批（仍在同一份计划内），或复核整层
        if (rt.roofPending.isEmpty()) {
            List<BlockPos3> need = new ArrayList<>();
            for (BlockPos3 pos : plan.place) {
                if (!matchesRoof(mc, rt, pos)) need.add(pos);
            }
            if (need.isEmpty()) {
                // 整份计划的格位都已匹配 → 重新采样（已有方块会被跳过）确认是否整层铺完
                RoofPlanner.Plan fresh = computeRoofPlan(mc, rt, view);
                if (fresh == null) return;
                rt.roofPlan = fresh;
                if (!fresh.isValid()) {
                    failOrder(rt, fresh.warnings.isEmpty()
                            ? RtsI18n.zhEn("顶棚高度无效", "Invalid roof height") : fresh.warnings.get(0));
                    return;
                }
                rt.roofRounds++;
                if (fresh.needed() == 0) {
                    finishRoof(rt, fresh);
                    return;
                }
                if (rt.roofRounds > MAX_ROOF_ROUNDS) {
                    failOrder(rt, RtsI18n.zhEn("顶棚未收敛（多轮后仍有剩余格位，可能世界/库存持续变化）",
                            "Roof did not converge after several rounds (world/stock kept changing)"));
                    return;
                }
                plan = fresh;
                rt.roofSkippedSummary = fresh.blockedSummary();
                for (BlockPos3 pos : plan.place) {
                    if (!matchesRoof(mc, rt, pos)) need.add(pos);
                }
            }
            if (!need.isEmpty()) {
                List<BlockPos3> batch = RoofPlanner.supportedBatch(view, need, FILL_BATCH_SIZE);
                if (batch.isEmpty()) {
                    failOrder(rt, RtsI18n.zhEn("顶棚剩余格位目前没有相邻实心支撑（史蒂夫需要贴着方块面右键放置）：请沿墙/柱子/地形起头，或降低顶棚高度后重试",
                            "Remaining roof cells have no adjacent solid support (Steve places against a block face): start along walls/pillars/terrain, or lower the roof and retry"));
                    return;
                }
                int newCount = 0;
                for (BlockPos3 pos : batch) {
                    GhostProjection existing = pm.getProjection(dim, pos);
                    if (existing == null) {
                        newCount++;
                        continue;
                    }
                    if (!sameItem(existing.itemKey, roofKey)) {
                        failOrder(rt, RtsI18n.zhEn("顶棚位置被其它投影占用 @",
                                "Roof position is occupied by another projection @") + pos);
                        return;
                    }
                }
                if (newCount > 0) {
                    // S6：创造模式免材料建造时顶棚同样不查库存（放置走临时创造原型，不消耗物品）。
                    if (!CreativeBuildMode.isActive(mc)) {
                        Map<ItemKey, Integer> stock = collectCurrentStock(mc);
                        int avail = FlattenPlanner.available(stock, roofKey);
                        if (avail < newCount) {
                            failOrder(rt, RtsI18n.zhEnf("顶棚材料不足：本批需放置 %d 个%s，当前可用 %d 个（补足后重试）",
                                    "Not enough roof material: this batch needs %d %s, available %d (restock and retry)",
                                    newCount, roofKey.displayName, avail));
                            return;
                        }
                    }
                    List<GhostProjection> add = new ArrayList<>(newCount);
                    for (BlockPos3 pos : batch) {
                        if (pm.getProjection(dim, pos) != null) continue;
                        add.add(new GhostProjection(pos, roofKey, rt.roofProto, ForgeDirection.UNKNOWN,
                                roofGroupLabel(order), dim));
                    }
                    if (!add.isEmpty()) {
                        pm.addProjectionsBatch(mc.theWorld, add,
                                RtsI18n.zhEn("建设顶棚：", "Build roof: ") + shortId(order));
                    }
                }
                for (BlockPos3 pos : batch) {
                    GhostProjection gp = pm.getProjection(dim, pos);
                    if (gp != null) rt.roofPending.add(pos);
                    else if (!matchesRoof(mc, rt, pos)) {
                        failOrder(rt, RtsI18n.zhEn("无法添加顶棚投影 @", "Could not add roof projection @") + pos);
                        return;
                    }
                }
            }
        }

        // 3) 进度/文案
        int remaining = 0;
        for (BlockPos3 pos : plan.place) {
            if (!matchesRoof(mc, rt, pos)) remaining++;
        }
        int done = Math.max(0, Math.min(rt.roofTotal, rt.roofTotal - remaining));
        order.setProgress(done, rt.roofTotal);
        order.setDetail(RtsI18n.zhEnf("顶棚：铺设 %d/%d（放置中 %d）",
                "Roof: placing %d/%d (in flight %d)", done, rt.roofTotal, rt.roofPending.size()));
    }

    /** 顶棚规划：首次按订单的 roofItem（空=自动）选材；之后沿用已冻结的 rt.roofKey，避免中途换材料。 */
    private RoofPlanner.Plan computeRoofPlan(Minecraft mc, Runtime rt, BuildWorldView view) {
        BuildOrder order = rt.order;
        try {
            Map<ItemKey, Integer> stock = stockForPlanning(mc);
            if (rt.roofKey != null) {
                return RoofPlanner.plan(view, order.box, order.roofY, rt.roofKey,
                        FlattenPlanner.available(stock, rt.roofKey));
            }
            return RoofPlanner.plan(view, order.box, order.roofY, order.roofItem, stock);
        } catch (Throwable t) {
            failOrder(rt, RtsI18n.zhEn("顶棚规划失败：", "Roof planning failed: ") + t);
            return null;
        }
    }

    /** 首次规划后冻结材料/物品原型；无法解析时失败。 */
    private boolean ensureRoofItem(Runtime rt, RoofPlanner.Plan plan) {
        if (rt.roofKey != null) return true;
        rt.roofKey = plan.item;
        if (rt.roofKey == null) {
            failOrder(rt, RtsI18n.zhEn("未解析出顶棚材料", "No roof material resolved"));
            return false;
        }
        rt.roofProto = ItemKeyAdapter.toStack(rt.roofKey);
        if (rt.roofProto == null) {
            failOrder(rt, RtsI18n.zhEn("无法解析顶棚材料物品：", "Cannot resolve roof item: ") + rt.roofKey.registryId);
            return false;
        }
        return true;
    }

    /** 顶棚收尾：铺完 / 整层本来就被方块覆盖 → DONE；没有可铺列（都被保护/未加载等挡住）→ 失败。 */
    private void finishRoof(Runtime rt, RoofPlanner.Plan plan) {
        BuildOrder order = rt.order;
        try {
            if (rt.roofTotal == 0) {
                if (plan.blockedCount() > 0) {
                    failOrder(rt, RtsI18n.zhEn("顶棚没有可铺设的列（", "No roof columns can be placed (")
                            + plan.blockedSummary() + "）");
                    return;
                }
                String detail = RtsI18n.zhEnf("顶棚已存在：y=%d（该层每列都已有方块，无需铺设）",
                        "Roof already present: y=%d (every column already has a block; nothing to place)",
                        order.roofY);
                if (order.markDone(null, detail)) {
                    GtnhRtsMod.LOG.info("[Build] Roof order {} DONE (already covered) y={} area={}",
                            shortId(order), order.roofY, order.box);
                    ProjectionManager.postHudToast(RtsI18n.zhEn("顶棚已完成：", "Roof complete: ")
                            + order.areaLabel + " y=" + order.roofY);
                } else {
                    failOrder(rt, RtsI18n.zhEn("完成状态迁移失败", "Could not transition to DONE"));
                    return;
                }
                if (runtime == rt) runtime = null;
                return;
            }
            order.setProgress(rt.roofTotal, rt.roofTotal);
            String skipped = rt.roofSkippedSummary == null || rt.roofSkippedSummary.isEmpty()
                    ? "" : RtsI18n.zhEn("；跳过 ", "; skipped ") + rt.roofSkippedSummary;
            String detail = RtsI18n.zhEnf("顶棚已铺好：y=%d，新建 %d 格%s",
                    "Roof complete: y=%d, placed %d block(s)%s", order.roofY, rt.roofTotal, skipped);
            if (order.markDone(null, detail)) {
                GtnhRtsMod.LOG.info("[Build] Roof order {} DONE y={} placed={} area={} skipped={}",
                        shortId(order), order.roofY, rt.roofTotal, order.box, rt.roofSkippedSummary);
                ProjectionManager.postHudToast(RtsI18n.zhEn("顶棚完成：", "Roof complete: ")
                        + order.areaLabel + " y=" + order.roofY);
            } else {
                failOrder(rt, RtsI18n.zhEn("完成状态迁移失败", "Could not transition to DONE"));
                return;
            }
            if (runtime == rt) runtime = null;
        } catch (Throwable t) {
            failOrder(rt, RtsI18n.zhEn("顶棚收尾失败：", "Roof finalize failed: ") + t);
        }
    }

    /** 世界方块是否已与顶棚材料一致（顶棚格位的完成判定以世界方块为准）。 */
    private boolean matchesRoof(Minecraft mc, Runtime rt, BlockPos3 pos) {
        if (mc == null || mc.theWorld == null || rt == null || rt.roofProto == null || pos == null) return false;
        try {
            return ProjectionManager.matchesWorldBlock(mc.theWorld, pos, rt.roofProto);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean sameItem(ItemKey a, ItemKey b) {
        return a != null && b != null && (a.matches(b) || b.matches(a));
    }

    // =====================================================================
    //  失败/取消清理
    // =====================================================================

    private void failOrder(Runtime rt, String reason) {
        if (rt == null) return;
        BuildOrder order = rt.order;
        String msg = reason == null || reason.trim().isEmpty()
                ? RtsI18n.zhEn("未知错误", "Unknown error") : reason.trim();
        try {
            cleanupRuntime(rt);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Build] cleanup after failure threw: {}", t.toString());
        }
        if (order.getState() != BuildOrder.State.DONE && order.getState() != BuildOrder.State.CANCELLED) {
            order.markFailed(msg);
        }
        if (runtime == rt) runtime = null;
        dirty = true;
        GtnhRtsMod.LOG.warn("[Build] Order {} FAILED: {}", shortId(order), msg);
        ProjectionManager.postHudToast(RtsI18n.zhEn("建设失败：", "Construction failed: ") + msg);
    }

    /** 只撤回尚未完成的投影/拆除目标；已放下的方块一律保留。 */
    private void cleanupRuntime(Runtime rt) {
        if (rt == null) return;
        BuildOrder order = rt.order;
        final int dim = order.dim;
        ProjectionManager pm = ProjectionManager.get();

        // S3：先撤 StructureLib 动作（如仍是本订单的）并释放 claim，再清投影。
        try {
            releaseStructureClaim(rt);
        } catch (Throwable ignored) {
        }

        if (rt.projection != null) {
            try {
                GhostProjection cur = pm.getProjection(dim, rt.projection.pos);
                if (cur == rt.projection && deviceGroupLabel(order).equals(cur.groupLabel)) {
                    pm.removeProjection(dim, rt.projection.pos);
                }
            } catch (Throwable ignored) {
            }
            rt.projection = null;
        }
        if (order.getSite() != null && !order.isFlattenOnly()) {
            try {
                GhostProjection cur = pm.getProjection(dim, order.getSite().pos);
                if (cur != null && deviceGroupLabel(order).equals(cur.groupLabel)
                        && cur.getStatus() != GhostProjection.Status.DONE) {
                    pm.removeProjection(dim, order.getSite().pos);
                }
            } catch (Throwable ignored) {
            }
        }
        String fillLabel = fillGroupLabel(order);
        for (BlockPos3 pos : new ArrayList<>(rt.fillPending)) {
            try {
                GhostProjection cur = pm.getProjection(dim, pos);
                if (cur != null && fillLabel.equals(cur.groupLabel)
                        && cur.getStatus() != GhostProjection.Status.DONE) {
                    pm.removeProjection(dim, pos);
                }
            } catch (Throwable ignored) {
            }
        }
        rt.fillPending.clear();

        // S2：撤回尚未完成的顶棚投影（已铺好的方块保留）。
        String roofLabel = roofGroupLabel(order);
        for (BlockPos3 pos : new ArrayList<>(rt.roofPending)) {
            try {
                GhostProjection cur = pm.getProjection(dim, pos);
                if (cur != null && roofLabel.equals(cur.groupLabel)
                        && cur.getStatus() != GhostProjection.Status.DONE) {
                    pm.removeProjection(dim, pos);
                }
            } catch (Throwable ignored) {
            }
        }
        rt.roofPending.clear();
        rt.roofPlan = null;

        DemolitionManager dm = DemolitionManager.get();
        for (BlockPos3 pos : new ArrayList<>(rt.cutOwned)) {
            try {
                DemolitionManager.DemolitionTarget dt = dm.getTarget(dim, pos);
                if (dt != null && dt.getStatus() != DemolitionManager.Status.DONE) {
                    dm.removeTarget(dim, pos);
                }
            } catch (Throwable ignored) {
            }
        }
        rt.cutOwned.clear();
        rt.cutTracked.clear();
        rt.plan = null;
    }

    // =====================================================================
    //  辅助
    // =====================================================================

    /** 至少存在一个启用且机器作用域的 WorkArea 覆盖订单选区中心（站点准入前提）。 */
    private boolean isMachineAreaCovering(AreaBox box) {
        if (box == null) return false;
        int cx = box.centerX();
        int cz = box.centerZ();
        try {
            for (StorageAccessConfig.WorkArea area : StorageAccessConfig.get().getWorkAreas()) {
                if (!area.enabled() || area.scope() == StorageAccessConfig.AreaScope.STORAGE) continue;
                PassiveBlacklistStore.Region r = area.region();
                if (r == null) continue;
                if (cx < r.minX || cx > r.maxX || cz < r.minZ || cz > r.maxZ) continue;
                if (r.maxY < box.minY || r.minY > box.maxY) continue;
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
        return false;
    }

    private List<BlockPos3> collectObstacles(BuildOrder order) {
        LinkedHashSet<BlockPos3> out = new LinkedHashSet<>();
        try {
            for (WorldStation st : StationRegistry.get().getStations()) {
                if (st != null && st.pos != null) out.add(st.pos);
            }
        } catch (Throwable ignored) {
        }
        try {
            for (GhostProjection gp : ProjectionManager.get().getAllProjections(order.dim)) {
                if (gp != null && gp.pos != null && gp.getStatus() != GhostProjection.Status.DONE) out.add(gp.pos);
            }
        } catch (Throwable ignored) {
        }
        for (BuildOrder other : orders) {
            if (other == null || other == order) continue;
            if (other.getSite() != null) out.add(other.getSite().pos);
            if (other.getStationPos() != null) out.add(other.getStationPos());
        }
        return new ArrayList<>(out);
    }

    private Map<ItemKey, Integer> collectCurrentStock(Minecraft mc) {
        Map<ItemKey, Integer> out = new LinkedHashMap<>();
        try {
            if (mc != null && mc.thePlayer != null) {
                mergeStock(out, StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer));
            }
        } catch (Throwable ignored) {
        }
        try {
            Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();
            if (snap != null) {
                for (Map<ItemKey, Integer> m : snap.values()) mergeStock(out, m);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void mergeStock(Map<ItemKey, Integer> out, Map<ItemKey, Integer> src) {
        if (out == null || src == null || src.isEmpty()) return;
        for (Map.Entry<ItemKey, Integer> e : src.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            out.merge(e.getKey(), e.getValue(), Integer::sum);
        }
    }

    private boolean worldMatchesDevice(Minecraft mc, Runtime rt, BuildOrder.Site site) {
        if (mc == null || mc.theWorld == null || site == null || rt == null || rt.device == null) return false;
        if (rt.devicePrototype == null) rt.devicePrototype = ItemKeyAdapter.toStack(rt.device.itemKey);
        if (rt.devicePrototype == null) return false;
        try {
            return ProjectionManager.matchesWorldBlock(mc.theWorld, site.pos, rt.devicePrototype);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean matchesFill(Minecraft mc, Runtime rt, BlockPos3 pos) {
        if (mc == null || mc.theWorld == null || rt == null || rt.fillProto == null || pos == null) return false;
        try {
            return ProjectionManager.matchesWorldBlock(mc.theWorld, pos, rt.fillProto);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String shortId(BuildOrder order) {
        if (order == null || order.id == null) return "?";
        return order.id.length() > 8 ? order.id.substring(0, 8) : order.id;
    }

    /** 设备投影的 groupLabel（用于与 ProjectionManager 中的投影关联/清理，避免误删用户投影）。 */
    static String deviceGroupLabel(BuildOrder order) {
        return "建设:" + order.deviceId + ":" + shortId(order);
    }

    /** 整平填充投影的 groupLabel。 */
    static String fillGroupLabel(BuildOrder order) {
        return "建设整平:" + shortId(order);
    }

    /** S2 顶棚投影的 groupLabel（用于与其它投影区分、取消时只撤回自己的）。 */
    static String roofGroupLabel(BuildOrder order) {
        return "建设顶棚:" + shortId(order);
    }

    // =====================================================================
    //  Runtime
    // =====================================================================

    private static final class Runtime {
        final BuildOrder order;
        final BuildDevice device;

        // ---- flatten ----
        FlattenPlanner.Plan plan;
        boolean planRecorded;
        int flattenRounds;
        int cutIndex;
        final Map<BlockPos3, DemolitionManager.DemolitionTarget> cutTracked = new LinkedHashMap<>();
        final Set<BlockPos3> cutOwned = new LinkedHashSet<>();
        final Set<BlockPos3> fillPending = new LinkedHashSet<>();
        ItemKey fillKey;
        ItemStack fillProto;

        // ---- roof（S2） ----
        RoofPlanner.Plan roofPlan;
        int roofRounds;
        int roofTotal;
        String roofSkippedSummary = "";
        final Set<BlockPos3> roofPending = new LinkedHashSet<>();
        ItemKey roofKey;
        ItemStack roofProto;

        // ---- build ----
        GhostProjection projection;
        ItemStack devicePrototype;
        long verifyStartMs;
        long lastScanRequestMs;
        // ---- row scaffold（第二格机器没有相邻支撑 → 临时垫一块再撤）----
        BlockPos3 scaffoldForSite;
        BlockPos3 scaffoldPos;
        GhostProjection scaffoldProjection;
        // ---- multiblock（S3） ----
        MultiblockStructureExtractor.MultiblockBlueprint blueprint;
        AreaBox footprint;
        boolean structureClaimed;
        BlockPos3 claimedPos;
        boolean constructStarted;
        long constructStartMs;
        long facingWaitStartMs;
        long multiVerifyStartMs;
        String constructMode;
        // ---- power（S4 P3）----
        /** 下一次允许补交/重建供电工单的时间（ticket 丢失/提交失败时节流）。 */
        long powerResubmitAtMs;
        /** 上次落盘时订单的 updatedAt 指纹（用于自动保存运行期状态变化）。 */
        long lastSavedUpdatedAt = -1L;

        Runtime(BuildOrder order) {
            this.order = Objects.requireNonNull(order, "order");
            this.device = BuildOrderManager.get().lookupDevice(order.deviceId);
        }
    }

    private BuildDevice lookupDevice(String deviceId) {
        return deviceId == null || deviceId.trim().isEmpty() ? null : BuildDeviceCatalog.get().byId(deviceId);
    }
}
