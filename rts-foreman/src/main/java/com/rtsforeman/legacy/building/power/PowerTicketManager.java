package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.building.construction.AreaBox;
import com.rtsforeman.legacy.building.construction.BuildOrder;
import com.rtsforeman.legacy.building.construction.BuildOrderManager;
import com.rtsforeman.legacy.building.construction.BuildOrderStore;
import com.rtsforeman.legacy.building.projection.GhostProjection;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.building.power.PowerTicketVerifier.ObservedCable;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.WorldStation;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.metatileentity.BaseMetaPipeEntity;
import gregtech.api.metatileentity.implementations.MTECable;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * S4 P2：供电工单执行管理器（客户端主线程单例，{@code @SubscribeEvent onClientTick}，
 * 由 {@code ClientEventRegistrar} 自动发现并注册，与 {@code BuildOrderManager}/{@code MaintenanceService} 同一机制）。
 *
 * <p>职责严格限定为「把 {@link PowerPlan} 变成世界里的投影/右键，并核对世界 = 计划」：</p>
 * <ul>
 *   <li>{@code PLANNING}：{@link GtPowerProbe#probeNear} 找源 → {@link MinecraftPowerGrid#build} 建网格 →
 *       {@link PowerPlanner#plan} 选源/选线/算损耗；有阻塞 shortage → {@code BLOCKED}（保存 shortage 与原因），
 *       不进入放置；成功后预占电源安培并进入 {@code PLACING}。</li>
 *   <li>{@code PLACING}：按「源 → 汇」顺序（route.cells 顺序）用
 *       {@link ProjectionManager#addProjection} 逐格投影（每 tick ≤ {@link #PLACE_BATCH_SIZE}），
 *       等待投影链完成；已落地 = 世界方块匹配线缆原型（或同规格线缆）；投影 FAILED 超过
 *       {@link #MAX_PROJECTION_RETRIES} 次 → {@code BLOCKED}。计划格被别的方块占用 → {@code BLOCKED} 并等待重规划。</li>
 *   <li>{@code VERIFYING}：从真实 GT tile 读取线缆规格/连接位，交 {@link PowerTicketVerifier}
 *       做「落地+规格+连接纯净+BFS 连通+压降复算」；全过才 {@code DONE}，否则 {@code BLOCKED}（原因写入 detail）。</li>
 *   <li>{@code BLOCKED} 非终态：默认 10 秒后自动回到 {@code PLANNING}（重试预算用尽 → {@code FAILED}，
 *       可由 {@code autobuild_power_retry} 重置重试）；重规划时本 ticket 已放下的线缆视为可复用格
 *       （仅当新计划经过的规格一致），已放下的线缆永不主动拆除。</li>
 *   <li>{@code CONNECTING}：状态与流转保留；<b>本阶段没有实现连接面自动校正</b>
 *       （未改 {@code WrenchConnectAction}），恢复出来的 CONNECTING 直接进入 VERIFYING，
 *       缺面/偷接由验证报 {@code BLOCKED}。</li>
 * </ul>
 *
 * <p><b>S4 P3</b>：{@code BuildOrder} 在全部设备建成后以 {@link #submitForOrder} 提交/复用一张共享工单
 * （ownerOrderId = 订单 id，sinks = 全部 builtSites 的电力需求），由 BuildOrderManager 的 Stage.POWER 镜像状态。
 * 本类仍可独立使用（autobuild_power_submit 的 x/y/z 或 orderId）。</p>
 *
 * <p><b>未做（后续）</b>：连接面自动断开/补接；运行期欠压巡检；取消只移除本 ticket 尚未完成的投影，已落地线缆保留。</p>
 */
public final class PowerTicketManager {
    public static final int MAX_TICKETS = 64;
    /** 每 tick 最多新建的线缆投影数。 */
    public static final int PLACE_BATCH_SIZE = 64;
    /** 单个线缆投影允许自动 FAILED 的次数，超过 → 工单 BLOCKED。 */
    public static final int MAX_PROJECTION_RETRIES = 3;
    public static final double AMP_SAFETY = 0.8;

    private static final long SAVE_DEBOUNCE_MS = 1500L;
    private static final long CATALOG_TTL_MS = 5L * 60_000L;
    private static final int PROBE_MARGIN = 16;
    private static final int PROBE_MIN_RADIUS = 24;
    private static final int PROBE_MAX_RADIUS = 48;
    private static final int GRID_H_MARGIN = 8;
    private static final int GRID_V_MARGIN = 4;
    /** 网格体积上限（超过就按距离贪心丢远源，避免 A* 分配过大数组）。 */
    private static final long MAX_GRID_VOLUME = 160_000L;

    private static final PowerTicketManager INSTANCE = new PowerTicketManager();

    private final PowerTicketStore store = PowerTicketStore.get();
    private final PowerReservationRegistry registry = new PowerReservationRegistry();
    private final List<PowerTicket> tickets = new ArrayList<>();
    private final Map<String, Long> savedUpdatedAt = new HashMap<>();
    private final Map<String, ItemStack> prototypeCache = new HashMap<>();

    private boolean loaded;
    private String loadedWorldKey = "";
    private int loadedDim = Integer.MIN_VALUE;
    private boolean dirty;
    private long lastSaveAt;
    private int cursor;
    private int idSeq;
    private CableCatalog catalogCache;
    private long catalogLoadedAt;

    private PowerTicketManager() {
    }

    public static PowerTicketManager get() {
        return INSTANCE;
    }

    // =====================================================================
    //  Tick 入口 / 世界生命周期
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
            tickInternal(mc);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[Power] tick failed", t);
            try {
                saveNow();
            } catch (Throwable ignored) {
            }
        }
    }

    private void tickInternal(Minecraft mc) {
        // 全局工单执行门控：关档 / 自动档未满足空闲时，供电工单暂停推进。
        if (!com.rtsforeman.legacy.workflow.WorkflowGate.get().allows(System.currentTimeMillis())) return;
        String worldKey = BuildOrderStore.currentWorldKey(mc);
        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        ensureWorldLoaded(worldKey, dim);
        World world = mc.theWorld;
        long now = System.currentTimeMillis();
        registry.expire(now);

        // BLOCKED 定时自动重试（仅非终态）；活跃工单的预占续期。
        for (PowerTicket t : tickets) {
            if (t.state().isTerminal()) continue;
            registry.refresh(t.id(), now + PowerTicket.RESERVATION_TTL_MS);
            if (t.state() == PowerTicket.State.BLOCKED && now >= t.nextRetryAt()) {
                if (t.attempts() >= PowerTicket.MAX_PLAN_ATTEMPTS) {
                    if (t.fail("ATTEMPTS_EXHAUSTED", t.detail(), now)) {
                        registry.release(t.id());
                        markDirty(t);
                    }
                } else if (t.transition(PowerTicket.State.PLANNING, "定时重试供电规划（第 "
                        + (t.attempts() + 1) + " 次尝试）", now)) {
                    t.setNextRetryAt(0L, now);
                    markDirty(t);
                }
            }
        }

        // 每 tick 只真正推进一张工单的一步；等待投影的 PLACING 不算一步，继续找下一张。
        int n = tickets.size();
        for (int i = 0; i < n && tickets.size() == n; i++) {
            PowerTicket t = tickets.get((cursor + i) % n);
            if (!isAdvanceable(t)) continue;
            boolean worked;
            try {
                worked = advance(mc, world, t, now);
            } catch (Throwable ex) {
                GtnhRtsMod.LOG.error("[Power] ticket {} tick failed", t.id(), ex);
                blockOrFail(t, "INTERNAL_ERROR", "供电执行内部错误: "
                        + ex.getClass().getSimpleName() + ": " + ex.getMessage(), now);
                worked = true;
            }
            markDirty(t);
            if (worked) {
                cursor = (cursor + i + 1) % Math.max(1, n);
                break;
            }
        }
        if (dirty && now - lastSaveAt >= SAVE_DEBOUNCE_MS) saveNow();
    }

    private boolean isAdvanceable(PowerTicket t) {
        PowerTicket.State s = t.state();
        return s == PowerTicket.State.PLANNING || s == PowerTicket.State.PLACING
                || s == PowerTicket.State.CONNECTING || s == PowerTicket.State.VERIFYING;
    }

    private boolean advance(Minecraft mc, World world, PowerTicket t, long now) {
        switch (t.state()) {
            case PLANNING:
                planTicket(world, t, now);
                return true;
            case PLACING:
                return tickPlacing(world, t, now);
            case CONNECTING:
                // P2 不自动操作剪线钳/扳手：恢复出来的 CONNECTING 直接进入验证，缺面/偷接会被判 BLOCKED。
                if (t.transition(PowerTicket.State.VERIFYING,
                        "连接面自动校正未启用；直接进入结构验证（缺面/多接会在验证中报告）", now)) dirty = true;
                return true;
            case VERIFYING:
                tickVerifying(world, t, now);
                return true;
            default:
                return false;
        }
    }

    private void unloadWorld() {
        if (!loaded) return;
        try {
            if (dirty) saveNow();
        } catch (Throwable ignored) {
        }
        tickets.clear();
        savedUpdatedAt.clear();
        registry.clear();
        loaded = false;
        loadedWorldKey = "";
        loadedDim = Integer.MIN_VALUE;
        cursor = 0;
    }

    private void ensureWorldLoaded(String worldKey, int dim) {
        String key = worldKey == null ? "" : worldKey;
        if (loaded && key.equals(loadedWorldKey) && loadedDim == dim) return;
        if (loaded && dirty) saveNow();
        tickets.clear();
        savedUpdatedAt.clear();
        registry.clear();
        loaded = true;
        loadedWorldKey = key;
        loadedDim = dim;
        cursor = 0;
        List<PowerTicket> fromDisk = store.load(key, dim);
        for (PowerTicket t : fromDisk) {
            if (t == null || t.id() == null) continue;
            tickets.add(t);
            savedUpdatedAt.put(t.id(), t.updatedAt());
        }
        restoreReservations();
    }

    /** 载入后重建活跃工单（含 BLOCKED）的安培预占；DONE 的「已用电网」额度不跨会话恢复。 */
    private void restoreReservations() {
        long now = System.currentTimeMillis();
        for (PowerTicket t : tickets) {
            if (t.state().isTerminal()) continue;
            PowerPlan plan = t.plan();
            if (plan == null || plan.ampReservations.isEmpty()) continue;
            for (Map.Entry<BlockPos3, Integer> e : plan.ampReservations.entrySet()) {
                registry.reserve(t.worldKey(), t.dim(), t.id(), e.getKey(), e.getValue(),
                        now + PowerTicket.RESERVATION_TTL_MS, now);
            }
        }
    }

    private void markDirty(PowerTicket t) {
        if (t == null) return;
        Long stamp = savedUpdatedAt.get(t.id());
        if (stamp == null || stamp.longValue() != t.updatedAt()) dirty = true;
    }

    private void saveNow() {
        if (!loaded || loadedWorldKey == null) return;
        if (store.save(loadedWorldKey, loadedDim, tickets)) {
            dirty = false;
            lastSaveAt = System.currentTimeMillis();
            for (PowerTicket t : tickets) savedUpdatedAt.put(t.id(), t.updatedAt());
        }
    }

    private CableCatalog catalog() {
        long now = System.currentTimeMillis();
        if (catalogCache == null || now - catalogLoadedAt > CATALOG_TTL_MS) {
            catalogCache = CableCatalog.fromOreDictionary();
            catalogLoadedAt = catalogCache.isEmpty() ? 0L : now;
        }
        return catalogCache;
    }

    // =====================================================================
    //  PLANNING
    // =====================================================================

    private void planTicket(World world, PowerTicket t, long now) {
        // 进入新一轮规划：先清掉本 ticket 遗留的未完成投影（不动世界方块），避免旧计划的投影在重规划后继续放线。
        removeOwnProjections(t);
        t.incrementAttempts(now);

        List<PowerDemand> demands = t.sinks();
        if (demands.isEmpty()) {
            blockOrFail(t, "NO_DEMAND", "工单没有用电需求（sinks 为空）", now);
            return;
        }
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (PowerDemand d : demands) {
            BlockPos3 p = d.sinkPos;
            minX = Math.min(minX, p.x); minY = Math.min(minY, p.y); minZ = Math.min(minZ, p.z);
            maxX = Math.max(maxX, p.x); maxY = Math.max(maxY, p.y); maxZ = Math.max(maxZ, p.z);
        }
        BlockPos3 center = new BlockPos3((minX + maxX) / 2, (minY + maxY) / 2, (minZ + maxZ) / 2);
        int extent = 0;
        for (PowerDemand d : demands) {
            extent = Math.max(extent, Math.abs(d.sinkPos.x - center.x));
            extent = Math.max(extent, Math.abs(d.sinkPos.y - center.y));
            extent = Math.max(extent, Math.abs(d.sinkPos.z - center.z));
        }
        int radius = Math.max(PROBE_MIN_RADIUS, Math.min(PROBE_MAX_RADIUS, extent + PROBE_MARGIN));

        List<SourceCandidate> probed;
        try {
            probed = GtPowerProbe.probeNear(world, center, radius);
        } catch (Throwable ex) {
            probed = Collections.emptyList();
        }
        AreaBox box = new AreaBox(minX, minY, minZ, maxX, maxY, maxZ);
        List<SourceCandidate> sources = boundedSources(probed, box);
        Set<BlockPos3> srcPos = new LinkedHashSet<>();
        for (SourceCandidate s : sources) srcPos.add(s.pos);
        Set<BlockPos3> sinkPos = new LinkedHashSet<>();
        for (PowerDemand d : demands) sinkPos.add(d.sinkPos);

        PowerGridView base = new MinecraftPowerGridView(world);
        PowerGridView view = t.placedCables().isEmpty() ? base
                : new OwnedCableView(base, t.placedCables());
        PowerGrid grid = MinecraftPowerGrid.build(view, box, GRID_H_MARGIN, GRID_V_MARGIN,
                srcPos, sinkPos, Collections.<BlockPos3>emptyList());

        Map<BlockPos3, Integer> alreadyReserved = registry.reservedMap(t.worldKey(), t.dim(), t.id(), now);
        PowerPlanRequest req = PowerPlanRequest.builder().demands(demands)
                .horizontalMargin(GRID_H_MARGIN).verticalMargin(GRID_V_MARGIN)
                .ampSafety(AMP_SAFETY).alreadyReservedAmps(alreadyReserved).build();
        CableCatalog cat = catalog();
        PowerPlan plan = PowerPlanner.plan(req, grid, sources, cat);

        if (plan.feasible() && !plan.routes.isEmpty()) {
            String conflict = validateReuse(t, plan, world, cat);
            if (conflict != null) {
                t.setPlan(plan, now);
                registry.release(t.id());
                blockOrFail(t, "REUSE_CONFLICT", conflict, now);
                return;
            }
            registry.release(t.id());
            if (!reservePlan(t, plan, sources, now)) {
                t.setPlan(plan, now);
                registry.release(t.id());
                blockOrFail(t, "SOURCE_AMPS", "电源安培预占冲突：其它供电工单同时占用了同一电源的额度（可重试）", now);
                return;
            }
            t.setPlan(plan, now);
            t.retainPlacedCables(plan.cellCableIds.keySet(), now);
            StringBuilder det = new StringBuilder("规划成功: ").append(plan.routes.size()).append(" 条线路, ")
                    .append(plan.cellAmps.size()).append(" 格线缆, 需求 ").append(plan.demandEuT)
                    .append(" EU/t, 预占 ").append(plan.reservedEuT).append(" EU/t");
            for (Shortage w : plan.warnings()) {
                det.append("; 警告: ").append(w.code).append(' ').append(w.detail);
            }
            if (t.transition(PowerTicket.State.PLACING, det.toString(), now)) {
                t.setNextRetryAt(0L, now);
                dirty = true;
            }
            return;
        }

        registry.release(t.id());
        t.setPlan(plan, now);
        Shortage primary = plan.primaryShortage();
        String code;
        String msg;
        if (primary == null) {
            code = "NO_PLAN";
            msg = "供电规划没有生成可行线路（没有需求或线路数为 0）";
        } else {
            code = primary.code.name();
            msg = primary.summary();
        }
        blockOrFail(t, code, msg, now);
    }

    /** 只接收能让网格体积 ≤ {@link #MAX_GRID_VOLUME} 的源（按到 sink 包围盒的距离贪心）。 */
    private List<SourceCandidate> boundedSources(List<SourceCandidate> probed, AreaBox box) {
        if (probed == null || probed.isEmpty()) return Collections.emptyList();
        final int sx = box.minX;
        final int ex = box.maxX;
        final int sy = box.minY, ey = box.maxY, sz = box.minZ, ez = box.maxZ;
        List<SourceCandidate> sorted = new ArrayList<>(probed);
        Collections.sort(sorted, new Comparator<SourceCandidate>() {
            @Override
            public int compare(SourceCandidate a, SourceCandidate b) {
                long da = boxDistance(a.pos, sx, ex, sy, ey, sz, ez);
                long db = boxDistance(b.pos, sx, ex, sy, ey, sz, ez);
                int c = Long.compare(da, db);
                if (c != 0) return c;
                return PowerPlan.POS_ORDER.compare(a.pos, b.pos);
            }
        });
        List<SourceCandidate> out = new ArrayList<>();
        for (SourceCandidate s : sorted) {
            out.add(s);
            if (gridVolume(box, out) > MAX_GRID_VOLUME) out.remove(out.size() - 1);
        }
        return out;
    }

    /** 阻塞（非终态，定时自动重试）或自动重试用尽后失败；失败时释放该 ticket 的预占。 */
    private void blockOrFail(PowerTicket t, String code, String message, long now) {
        if (t.attempts() >= PowerTicket.MAX_PLAN_ATTEMPTS) {
            if (t.fail(code, message, now)) {
                registry.release(t.id());
                dirty = true;
            }
        } else if (t.block(code, message, now + PowerTicket.DEFAULT_RETRY_DELAY_MS, now)) {
            dirty = true;
        }
    }

    private static long boxDistance(BlockPos3 p, int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        long dx = p.x < minX ? minX - p.x : (p.x > maxX ? p.x - maxX : 0);
        long dy = p.y < minY ? minY - p.y : (p.y > maxY ? p.y - maxY : 0);
        long dz = p.z < minZ ? minZ - p.z : (p.z > maxZ ? p.z - maxZ : 0);
        return dx + dy + dz;
    }

    /** 与 {@link MinecraftPowerGrid#build} 相同的包围盒口径（sources + sinks，sources 来自 out）。 */
    private static long gridVolume(AreaBox box, List<SourceCandidate> sources) {
        long minX = (long) box.minX - GRID_H_MARGIN, maxX = (long) box.maxX + GRID_H_MARGIN;
        long minY = (long) box.minY - GRID_V_MARGIN, maxY = (long) box.maxY + GRID_V_MARGIN;
        long minZ = (long) box.minZ - GRID_H_MARGIN, maxZ = (long) box.maxZ + GRID_H_MARGIN;
        for (SourceCandidate s : sources) {
            minX = Math.min(minX, (long) s.pos.x - 1L); maxX = Math.max(maxX, (long) s.pos.x + 1L);
            minY = Math.min(minY, (long) s.pos.y - 1L); maxY = Math.max(maxY, (long) s.pos.y + 1L);
            minZ = Math.min(minZ, (long) s.pos.z - 1L); maxZ = Math.max(maxZ, (long) s.pos.z + 1L);
        }
        long vx = maxX - minX + 1L, vy = maxY - minY + 1L, vz = maxZ - minZ + 1L;
        if (vx <= 0 || vy <= 0 || vz <= 0) return Long.MAX_VALUE;
        if (vx > Long.MAX_VALUE / vy || vx * vy > Long.MAX_VALUE / vz) return Long.MAX_VALUE;
        return vx * vy * vz;
    }

    /**
     * 已放线缆重规划时的安全校验：
     * (a) 新计划经过的旧线缆格规格必须与新计划一致；(b) 新计划格不得邻接计划外的既有线缆（会自动并网）。
     * 返回 null = 可执行；否则是给用户看的原因。
     */
    private String validateReuse(PowerTicket t, PowerPlan plan, World world, CableCatalog cat) {
        Set<BlockPos3> owned = t.placedCables();
        if (owned.isEmpty()) return null;
        Set<BlockPos3> cells = plan.cellCableIds.keySet();
        for (BlockPos3 p : owned) {
            if (!cells.contains(p)) continue;
            ObservedCable obs = observe(world, p);
            if (obs == null || !obs.cable) continue; // 已被拆/为空：之后会重新放置
            String expectedId = plan.cellCableIds.get(p);
            if (!PowerTicketVerifier.matchesExpected(obs, expectedId, cat)) {
                return "已放置的线缆 @" + p + " 规格与新计划不符（新计划需要 " + expectedId + "，实际 "
                        + obs.describe() + "）；已放置的线缆不自动拆除，需手动处理后再重试";
            }
        }
        for (BlockPos3 p : cells) {
            for (int dir = 0; dir < PowerDirs.COUNT; dir++) {
                BlockPos3 nb = PowerDirs.offset(p, dir);
                if (cells.contains(nb)) continue;
                ObservedCable obs = observe(world, nb);
                if (obs != null && obs.cable) {
                    return "新线路格 @" + p + " 邻接计划外线缆 @" + nb + "，放下后会自动并网；需手动拆除相邻线缆后再重试";
                }
            }
        }
        return null;
    }

    private boolean reservePlan(PowerTicket t, PowerPlan plan, List<SourceCandidate> sources, long now) {
        Map<BlockPos3, Integer> capBySource = new HashMap<>();
        for (SourceCandidate s : sources) {
            Integer old = capBySource.get(s.pos);
            if (old == null || s.amps > old) capBySource.put(s.pos, s.amps);
        }
        for (Map.Entry<BlockPos3, Integer> e : plan.ampReservations.entrySet()) {
            int cap = capBySource.containsKey(e.getKey()) ? capBySource.get(e.getKey()) : 0;
            if (!registry.reserve(t.worldKey(), t.dim(), t.id(), e.getKey(), e.getValue(),
                    now + PowerTicket.RESERVATION_TTL_MS, cap, now)) {
                return false;
            }
        }
        return true;
    }

    // =====================================================================
    //  PLACING
    // =====================================================================

    private List<BlockPos3> orderedCells(PowerPlan plan) {
        LinkedHashSet<BlockPos3> ordered = new LinkedHashSet<>();
        for (PowerRoute r : plan.routes) {
            for (BlockPos3 c : r.cells) ordered.add(c);
        }
        ordered.addAll(plan.cellCableIds.keySet());
        return new ArrayList<>(ordered);
    }

    private static String groupLabel(PowerTicket t) {
        return "power:" + t.id();
    }

    private boolean tickPlacing(World world, PowerTicket t, long now) {
        PowerPlan plan = t.plan();
        if (plan == null || !plan.feasible() || plan.cellCableIds.isEmpty()) {
            blockOrFail(t, "NO_PLAN", "供电工单缺少可执行的布线计划（PLACING 但计划为空/不可行）", now);
            return true;
        }
        List<BlockPos3> ordered = orderedCells(plan);
        ProjectionManager pm = ProjectionManager.get();
        String group = groupLabel(t);
        Set<BlockPos3> still = new LinkedHashSet<>();
        boolean changed = false;
        int added = 0;
        for (BlockPos3 cell : ordered) {
            if (!world.blockExists(cell.x, cell.y, cell.z)) {
                blockOrFail(t, "UNLOADED", "线缆格 @" + cell + " 所在区块未加载，无法放置/确认线缆", now);
                return true;
            }
            String cableId = plan.cellCableIds.get(cell);
            ItemStack proto = prototypeFor(cableId);
            if (proto == null) {
                blockOrFail(t, "NO_CABLE_ITEM", "找不到线缆 " + cableId + " 的物品原型（OreDictionary/物品注册缺失）", now);
                return true;
            }
            if (ProjectionManager.matchesWorldBlock(world, cell, proto)) {
                still.add(cell);
                continue;
            }
            ObservedCable obs = observe(world, cell);
            if (obs != null && obs.cable && PowerTicketVerifier.matchesExpected(obs, cableId, catalog())) {
                still.add(cell);
                GhostProjection own = pm.getProjection(t.dim(), cell);
                if (own != null && group.equals(own.groupLabel)) pm.removeProjection(t.dim(), cell);
                continue;
            }
            GhostProjection existing = pm.getProjection(t.dim(), cell);
            if (existing != null && !group.equals(existing.groupLabel)) {
                blockOrFail(t, "CELL_OCCUPIED", "线缆格 @" + cell + " 上已有其它投影（group='"
                        + existing.groupLabel + "'）", now);
                return true;
            }
            if (!isAir(world, cell)) {
                blockOrFail(t, "CELL_OCCUPIED", "线缆格 @" + cell + " 已被其它方块占用（" + describeWorldBlock(world, cell)
                        + "）；不拆别人的方块，需重规划/手动清理后再重试", now);
                return true;
            }
            if (existing != null) {
                GhostProjection.Status status = existing.getStatus();
                if (status == GhostProjection.Status.FAILED) {
                    if (existing.getFailCount() >= MAX_PROJECTION_RETRIES) {
                        blockOrFail(t, "PROJECTION_FAILED", "线缆投影 @" + cell + " 自动放置失败 "
                                + existing.getFailCount() + " 次: " + existing.getStatusDetail(), now);
                        return true;
                    }
                    if (existing.isAutoRetryDue(now, MAX_PROJECTION_RETRIES)) existing.resetForRetry();
                    continue;
                }
                if (status != GhostProjection.Status.DONE) continue; // PENDING / CRAFTING / FETCHING / PLACING：等待投影链
                // DONE 但世界格已不匹配（例如被拆后变成空气）：替换旧投影，重新排队。
            }
            if (added >= PLACE_BATCH_SIZE) continue;
            GhostProjection created = pm.addProjection(world, cell, proto, ForgeDirection.UNKNOWN, group, false);
            added++;
            if (created == null) {
                if (ProjectionManager.matchesWorldBlock(world, cell, proto)) {
                    still.add(cell);
                    continue;
                }
                blockOrFail(t, "PROJECTION_CREATE_FAILED", "无法为线缆格 @" + cell + " 创建投影（物品原型/投影链拒绝了 "
                        + cableId + "）", now);
                return true;
            }
            changed = true;
        }
        if (t.retainPlacedCables(still, now)) {
            changed = true;
            dirty = true;
        }
        if (still.size() == plan.cellCableIds.size()) {
            if (t.transition(PowerTicket.State.VERIFYING, "已落地 " + still.size() + "/"
                    + plan.cellCableIds.size() + " 格线缆，开始结构验证", now)) {
                dirty = true;
                changed = true;
            }
        } else if (added > 0) {
            t.setDetail("布线中: 已落地 " + still.size() + "/" + plan.cellCableIds.size()
                    + "，本 tick 排队 " + added + " 个线缆投影", now);
            changed = true;
            dirty = true;
        }
        return changed;
    }

    private static boolean isAir(World world, BlockPos3 p) {
        try {
            if (!world.blockExists(p.x, p.y, p.z)) return false;
            if (world.isAirBlock(p.x, p.y, p.z)) return true;
            Block b = world.getBlock(p.x, p.y, p.z);
            return b != null && b.isAir(world, p.x, p.y, p.z);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String describeWorldBlock(World world, BlockPos3 p) {
        try {
            TileEntity te = world.getTileEntity(p.x, p.y, p.z);
            if (te != null) return te.getClass().getSimpleName();
            Block b = world.getBlock(p.x, p.y, p.z);
            return b == null ? "unknown" : String.valueOf(b.getUnlocalizedName());
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    // =====================================================================
    //  VERIFYING
    // =====================================================================

    private boolean tickVerifying(World world, PowerTicket t, long now) {
        PowerPlan plan = t.plan();
        if (plan == null || plan.routes.isEmpty() || plan.cellCableIds.isEmpty()) {
            blockOrFail(t, "NO_PLAN", "供电工单缺少可验证的布线计划（VERIFYING 但计划为空）", now);
            return true;
        }
        Map<BlockPos3, ObservedCable> observed = new LinkedHashMap<>();
        for (BlockPos3 cell : plan.cellCableIds.keySet()) {
            if (!world.blockExists(cell.x, cell.y, cell.z)) {
                blockOrFail(t, "UNLOADED", "验证时线缆格 @" + cell + " 所在区块未加载", now);
                return true;
            }
            ObservedCable obs = observe(world, cell);
            if (obs != null) observed.put(cell, obs); // null = 该格没有任何 tile/方块（缺失线缆）
        }
        PowerVerification v = PowerTicketVerifier.verify(plan, observed, catalog());
        if (v.verdict == PowerVerification.Verdict.STRUCTURAL_OK) {
            long activeAt = sourceActiveAt(world, plan, now);
            if (activeAt > 0L) v = v.withSourceActiveAt(activeAt);
            t.setVerification(v, now);
            if (t.markDone("供电验证通过: " + v.summary(), now)) {
                registry.commit(t.id());
                dirty = true;
                return true;
            }
            return false;
        }
        t.setVerification(v, now);
        blockOrFail(t, v.verdict.name(), "供电验证未通过: " + v.summary(), now);
        return true;
    }

    /** advisory：所有路线源都还在 producing 时返回 now，否则 0（未知/不阻塞）。 */
    private long sourceActiveAt(World world, PowerPlan plan, long now) {
        Set<BlockPos3> sources = plan.ampReservations.keySet();
        if (sources.isEmpty()) return 0L;
        for (BlockPos3 sp : sources) {
            boolean active = false;
            try {
                for (SourceCandidate c : GtPowerProbe.probeNear(world, sp, 0)) {
                    if (c.pos.equals(sp)) {
                        active = c.producing;
                        break;
                    }
                }
            } catch (Throwable ignored) {
                active = false;
            }
            if (!active) return 0L;
        }
        return now;
    }

    /**
     * 从真实世界读一格：GT cable tile → {@link ObservedCable}（电压/安培/线损/绝缘/连接位）；
     * 非线缆 tile/方块 → nonCable；空气/未加载 → null。
     */
    private static ObservedCable observe(World world, BlockPos3 p) {
        if (world == null || p == null) return null;
        try {
            if (!world.blockExists(p.x, p.y, p.z)) return null;
            TileEntity te = world.getTileEntity(p.x, p.y, p.z);
            if (te instanceof BaseMetaPipeEntity) {
                BaseMetaPipeEntity pipe = (BaseMetaPipeEntity) te;
                IMetaTileEntity mte = pipe.getMetaTileEntity();
                if (mte instanceof MTECable) {
                    MTECable c = (MTECable) mte;
                    long v = c.mVoltage;
                    long a = c.mAmperage;
                    long l = c.mCableLossPerMeter;
                    int mask = pipe.mConnections & PowerDirs.ALL;
                    return new ObservedCable("",
                            (int) Math.min(Integer.MAX_VALUE, Math.max(0L, v)),
                            (int) Math.min(Integer.MAX_VALUE, Math.max(1L, a)),
                            (int) Math.min(Integer.MAX_VALUE, Math.max(0L, l)),
                            c.mInsulated, mask);
                }
                return ObservedCable.nonCable(mte == null ? "pipe" : mte.getClass().getSimpleName());
            }
            if (te != null) return ObservedCable.nonCable(te.getClass().getSimpleName());
            if (isAir(world, p)) return null;
            return ObservedCable.nonCable(describeWorldBlock(world, p));
        } catch (Throwable ignored) {
            return null;
        }
    }

    // =====================================================================
    //  线缆原型（CableSpec id → ItemStack）
    // =====================================================================

    private ItemStack prototypeFor(String cableId) {
        if (cableId == null) return null;
        if (prototypeCache.containsKey(cableId)) return prototypeCache.get(cableId);
        ItemStack proto = resolveCablePrototype(cableId);
        prototypeCache.put(cableId, proto);
        return proto;
    }

    /**
     * CableSpec.id 是 OreDict 名（可能带 {@code #<damage>} 后缀，多 MTE 共用一个 ore name 时）。
     * 从 OreDictionary 取对应物品栈 → ItemKey → ItemKeyAdapter.toStack 得到规范原型（投影链需要 ItemStack）。
     */
    static ItemStack resolveCablePrototype(String cableId) {
        if (cableId == null || cableId.isEmpty()) return null;
        String name = cableId;
        int dmg = -1;
        int hash = cableId.lastIndexOf('#');
        if (hash > 0) {
            try {
                dmg = Integer.parseInt(cableId.substring(hash + 1));
                name = cableId.substring(0, hash);
            } catch (RuntimeException ignored) {
                name = cableId;
                dmg = -1;
            }
        }
        try {
            @SuppressWarnings("unchecked")
            List<ItemStack> ores = OreDictionary.getOres(name);
            for (ItemStack stack : ores) {
                if (stack == null || stack.getItem() == null) continue;
                if (dmg >= 0 && stack.getItemDamage() != dmg) continue;
                ItemStack copy = stack.copy();
                copy.stackSize = 1;
                try {
                    ItemKey key = ItemKeyAdapter.fromStack(copy);
                    if (key != null) {
                        ItemStack canonical = ItemKeyAdapter.toStack(key, 1);
                        if (canonical != null && canonical.getItem() != null) {
                            canonical.stackSize = 1;
                            return canonical;
                        }
                    }
                } catch (Throwable ignored) {
                }
                return copy;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // =====================================================================
    //  外部 API：submit / cancel / retry / 查询
    // =====================================================================

    /** submit 结果（created=true 新工单；created=false = 复用同一 sink 集的活跃工单）。 */
    public static final class SubmitResult {
        public final boolean ok;
        public final boolean created;
        public final String error;
        public final PowerTicket ticket;

        private SubmitResult(boolean ok, boolean created, String error, PowerTicket ticket) {
            this.ok = ok;
            this.created = created;
            this.error = error;
            this.ticket = ticket;
        }

        static SubmitResult created(PowerTicket t) { return new SubmitResult(true, true, "", t); }
        static SubmitResult existing(PowerTicket t) { return new SubmitResult(true, false, "", t); }
        static SubmitResult error(String msg) { return new SubmitResult(false, false, msg == null ? "error" : msg, null); }
    }

    public static final class ActionResult {
        public final boolean ok;
        public final String error;
        public final PowerTicket ticket;

        private ActionResult(boolean ok, String error, PowerTicket ticket) {
            this.ok = ok;
            this.error = error;
            this.ticket = ticket;
        }

        static ActionResult ok(PowerTicket t) { return new ActionResult(true, "", t); }
        static ActionResult error(String msg) { return new ActionResult(false, msg == null ? "error" : msg, null); }
    }

    public List<PowerTicket> tickets() {
        return Collections.unmodifiableList(new ArrayList<>(tickets));
    }

    public boolean isWorldLoaded() {
        return loaded;
    }

    public PowerTicket findTicket(String ticketId) {
        if (ticketId == null) return null;
        for (PowerTicket t : tickets) if (ticketId.equals(t.id())) return t;
        return null;
    }

    /** 按工单 id、站点/控制器坐标或任一 sink 坐标找最近的一张工单。 */
    public PowerTicket findLatestAt(BlockPos3 pos) {
        if (pos == null) return null;
        for (int i = tickets.size() - 1; i >= 0; i--) {
            PowerTicket t = tickets.get(i);
            if (pos.equals(t.stationPos())) return t;
            for (PowerDemand d : t.sinks()) if (pos.equals(d.sinkPos)) return t;
        }
        return null;
    }

    public List<PowerReservationRegistry.Entry> reservationsFor(String ticketId) {
        return registry.entriesFor(ticketId, System.currentTimeMillis());
    }

    /**
     * 为一个已登记的电力站点（x/y/z 给出控制器或能源输入仓）提交供电工单。
     * {@code minTier}/{@code recipeEut} 仅用于显式的单方块配方 EU/t 提示（recipeEut>0 时生效）；否则按
     * {@link PowerDemandEstimator} 的保守口径（tier×1A 上限 / 多方块能源仓）估算。
     */
    public SubmitResult submitAt(BlockPos3 pos, String ownerOrderId, String recipeHint, int minTier,
                                 long recipeEut, String label) {
        if (pos == null) return SubmitResult.error("缺少站点坐标 x / y / z");
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return SubmitResult.error("当前不在客户端世界中");
        String worldKey = BuildOrderStore.currentWorldKey(mc);
        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        ensureWorldLoaded(worldKey, dim);
        WorldStation station = null;
        BlockPos3 specificSink = null;
        try {
            station = StationRegistry.get().getStationAt(pos);
        } catch (Throwable ignored) {
        }
        if (station == null) {
            try {
                for (WorldStation s : StationRegistry.get().getStations()) {
                    if (s == null || s.energyPorts == null) continue;
                    for (EnergyPort p : s.energyPorts) {
                        if (p != null && pos.equals(p.pos) && p.isInput()) {
                            station = s;
                            specificSink = pos;
                            break;
                        }
                    }
                    if (station != null) break;
                }
            } catch (Throwable ignored) {
            }
        }
        if (station == null) {
            return SubmitResult.error("在 " + pos + " 没有已登记的电力站点/能源输入仓（需要区块已加载且已被 rts 扫描登记）");
        }
        return submitStation(mc, station, specificSink, ownerOrderId, recipeHint, minTier, recipeEut, label);
    }

    /**
     * S4 P3：按建设订单 id 提交供电工单。读取订单的全部 {@code builtSites}（老订单回退到 stationPos），
     * 汇总其中的电力站点需求 → 一张共享工单（ownerOrderId = orderId）。没有可规划需求（未建成/蒸汽/原版/ULV…）
     * 时明确报错，不编造 sink。已有关联的活跃工单（同 owner 或同 sink 集）直接复用（幂等）。
     */
    public SubmitResult submitForOrder(String orderId, String recipeHint, int minTier, long recipeEut) {
        if (orderId == null || orderId.trim().isEmpty()) return SubmitResult.error("缺少 orderId");
        BuildOrder order = null;
        try {
            for (BuildOrder o : BuildOrderManager.get().getOrders()) {
                if (o != null && orderId.trim().equals(o.id)) {
                    order = o;
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        if (order == null) return SubmitResult.error("找不到建设订单: " + orderId);
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) return SubmitResult.error("当前不在客户端世界中");
        String worldKey = BuildOrderStore.currentWorldKey(mc);
        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        ensureWorldLoaded(worldKey, dim);
        List<PowerDemand> demands = orderDemands(order, recipeHint, minTier, recipeEut);
        if (demands.isEmpty()) {
            return SubmitResult.error("建设订单 " + orderId + " 已建成的站点没有可规划的电力需求"
                    + "（未建成 / 蒸汽机 / 原版站 / ULV / 能源仓未同步等不自动供电）");
        }
        BlockPos3 stationPos = order.getStationPos();
        if (stationPos == null && !order.getBuiltSites().isEmpty()) stationPos = order.getBuiltSites().get(0).pos;
        SubmitResult r = submitDemands(orderId, stationPos, demands, recipeHint, minTier, recipeEut);
        // 只把工单关联回订单：供电阶段重载/恢复用；建设中的订单（手动提前提交了部分站点）不关联，
        // 避免全部建成后误把「只覆盖部分站点」的工单当成整单的供电工单。
        if (r.ok && r.ticket != null
                && (order.getStage() == BuildOrder.Stage.POWER || order.getState().isTerminal())) {
            order.setPowerTicketId(r.ticket.id());
        }
        return r;
    }

    /**
     * S4 P3：订单所有已建成站点的电力需求（只读；蒸汽/原版/ULV → 不计）。批量订单逐站点累加；
     * 单方块带 recipeEut&gt;0 时按该配方口径（与 {@link #submitStation} 一致）。
     */
    private List<PowerDemand> orderDemands(BuildOrder order, String recipeHint, int minTier, long recipeEut) {
        if (order == null) return Collections.emptyList();
        List<BlockPos3> positions = new ArrayList<>();
        for (BuildOrder.Site s : order.getBuiltSites()) {
            if (s != null && s.pos != null) positions.add(s.pos);
        }
        if (positions.isEmpty() && order.getStationPos() != null) positions.add(order.getStationPos());
        List<PowerDemand> demands = new ArrayList<>();
        for (BlockPos3 pos : positions) {
            WorldStation st = null;
            try {
                st = StationRegistry.get().getStationAt(pos);
            } catch (Throwable ignored) {
            }
            if (st == null || !PowerDemandEstimator.isElectricStation(st)) continue;
            String name = st.displayName != null && !st.displayName.isEmpty() ? st.displayName : st.machineId;
            List<PowerDemand> d = new ArrayList<>(PowerDemandEstimator.estimate(st, null, name));
            if (st.type == StationType.GT_SINGLEBLOCK && recipeEut > 0L && st.tier >= 1) {
                int recipeTier = minTier > 0 ? minTier : 1;
                d = new ArrayList<>(Collections.singletonList(PowerDemand.fromRecipe(st.pos, name, st.tier,
                        recipeTier, recipeEut, recipeHint == null ? "" : recipeHint)));
            }
            demands.addAll(d);
        }
        return demands;
    }

    /** S4 P3：订单已建成站点是否需要自动供电（有任一可规划 EU 需求 → true；蒸汽/原版/ULV → false）。 */
    public boolean orderNeedsPower(BuildOrder order) {
        return !orderDemands(order, "", 0, -1L).isEmpty();
    }

    private SubmitResult submitStation(Minecraft mc, WorldStation station, BlockPos3 specificSink,
                                       String ownerOrderId, String recipeHint, int minTier, long recipeEut,
                                       String label) {
        if (station == null) return SubmitResult.error("未找到站点");
        if (!PowerDemandEstimator.isElectricStation(station)) {
            return SubmitResult.error("站点 @" + station.pos + " 不是 S4 的电力用电端（蒸汽机/锅炉/原版站不在自动供电范围）");
        }
        String name = label != null && !label.trim().isEmpty() ? label.trim()
                : (station.displayName != null && !station.displayName.isEmpty() ? station.displayName : station.machineId);
        List<PowerDemand> demands = new ArrayList<>(PowerDemandEstimator.estimate(station, null, name));
        if (specificSink != null) {
            List<PowerDemand> filtered = new ArrayList<>();
            for (PowerDemand d : demands) if (specificSink.equals(d.sinkPos)) filtered.add(d);
            demands = filtered;
        }
        if (demands.isEmpty()) {
            return SubmitResult.error("站点 @" + station.pos + " 没有可规划的电力需求（能源仓未同步/不是能源输入仓/ULV 等）");
        }
        if (station.type == StationType.GT_SINGLEBLOCK && recipeEut > 0L && station.tier >= 1) {
            int recipeTier = minTier > 0 ? minTier : 1;
            demands = new ArrayList<>(Collections.singletonList(PowerDemand.fromRecipe(station.pos, name,
                    station.tier, recipeTier, recipeEut, recipeHint == null ? "" : recipeHint)));
        }
        return submitDemands(ownerOrderId, station.pos, demands, recipeHint, minTier, recipeEut);
    }

    /**
     * 按需求列表创建/复用供电工单。幂等规则：
     * 1) S4 P3：同一 ownerOrderId 且覆盖当前全部 sinks 的活跃（非终态）工单复用；
     * 2) P2：同一 sink 集的活跃工单（PLANNING/PLACING/CONNECTING/VERIFYING/BLOCKED）直接复用。
     */
    private SubmitResult submitDemands(String ownerOrderId, BlockPos3 stationPos, List<PowerDemand> demands,
                                       String recipeHint, int minTier, long recipeEut) {
        if (demands == null || demands.isEmpty()) {
            return SubmitResult.error("没有可规划的电力需求（能源仓未同步/不是能源输入仓/ULV 等）");
        }
        if (ownerOrderId != null && !ownerOrderId.trim().isEmpty()) {
            for (PowerTicket t : tickets) {
                if (t.state().isTerminal()) continue;
                if (!ownerOrderId.trim().equals(t.ownerOrderId())) continue;
                // 同一订单的活跃工单必须覆盖当前全部 sinks 才复用（手动提前提交的「部分站点」工单不算）。
                if (covers(t, demands)) return SubmitResult.existing(t);
            }
        }
        // 幂等：同一 sink 集的活跃工单（PLANNING/PLACING/CONNECTING/VERIFYING/BLOCKED）直接复用。
        for (PowerTicket t : tickets) {
            if (t.state().isTerminal()) continue;
            if (!sameSinkSet(t, demands)) continue;
            if (stationPos != null && t.stationPos() != null && !t.stationPos().equals(stationPos)) continue;
            return SubmitResult.existing(t);
        }
        if (tickets.size() >= MAX_TICKETS) {
            return SubmitResult.error("供电工单数已达上限 " + MAX_TICKETS + "；请取消/完成旧工单后再提交");
        }
        long now = System.currentTimeMillis();
        String id = nextTicketId(now);
        PowerTicket t = new PowerTicket(id, loadedWorldKey, loadedDim, ownerOrderId, demands, stationPos, now);
        t.setHints(recipeHint, minTier, recipeEut);
        tickets.add(t);
        dirty = true;
        saveNow();
        return SubmitResult.created(t);
    }

    private static boolean sameSinkSet(PowerTicket t, List<PowerDemand> demands) {
        Set<BlockPos3> a = new HashSet<>();
        for (PowerDemand d : t.sinks()) a.add(d.sinkPos);
        Set<BlockPos3> b = new HashSet<>();
        for (PowerDemand d : demands) b.add(d.sinkPos);
        return a.equals(b);
    }

    /** 工单的 sinks 是否覆盖给定全部需求（按 sinkPos 集合）。 */
    private static boolean covers(PowerTicket t, List<PowerDemand> demands) {
        Set<BlockPos3> have = new HashSet<>();
        for (PowerDemand d : t.sinks()) have.add(d.sinkPos);
        for (PowerDemand d : demands) {
            if (!have.contains(d.sinkPos)) return false;
        }
        return true;
    }

    private String nextTicketId(long now) {
        String base = "pw-" + Long.toString(now, 36) + "-";
        for (int i = 0; i < 1000; i++) {
            String id = base + (++idSeq);
            if (findTicket(id) == null) return id;
        }
        return "pw-" + java.util.UUID.randomUUID().toString().substring(0, 12);
    }

    /** 取消非终态工单：移除本 ticket 尚未完成的投影，释放预占，已落地线缆保留；可重试（CANCELLED → PLANNING）。 */
    public ActionResult cancel(String ticketId) {
        PowerTicket t = findTicket(ticketId);
        if (t == null) return ActionResult.error("找不到供电工单: " + ticketId);
        if (t.state() == PowerTicket.State.CANCELLED) return ActionResult.ok(t);
        if (t.state().isTerminal()) {
            return ActionResult.error("工单已是终态 " + t.state() + "，不能取消");
        }
        long now = System.currentTimeMillis();
        removeOwnProjections(t);
        if (!t.cancel("用户取消供电工单（未完成投影已移除；已落地线缆保留）", now)) {
            return ActionResult.error("工单状态 " + t.state() + " 不能取消");
        }
        registry.release(t.id());
        dirty = true;
        saveNow();
        return ActionResult.ok(t);
    }

    /** 显式重试 BLOCKED/FAILED/CANCELLED 工单：重置尝试计数并回到 PLANNING；已落地线缆由重规划复用。 */
    public ActionResult retry(String ticketId) {
        PowerTicket t = findTicket(ticketId);
        if (t == null) return ActionResult.error("找不到供电工单: " + ticketId);
        long now = System.currentTimeMillis();
        if (!t.retry("用户请求重试供电（重新规划）", now)) {
            return ActionResult.error("工单状态 " + t.state() + " 不能重试（仅 BLOCKED/FAILED/CANCELLED 可重试；DONE 不可重试）");
        }
        dirty = true;
        saveNow();
        return ActionResult.ok(t);
    }

    /** 移除本 ticket 尚未完成的投影（仅 groupLabel = "power:<id>" 的；不撤任何已落地方块）。 */
    private void removeOwnProjections(PowerTicket t) {
        String group = groupLabel(t);
        ProjectionManager pm;
        try {
            pm = ProjectionManager.get();
        } catch (Throwable ignored) {
            return;
        }
        Set<BlockPos3> seen = new HashSet<>();
        PowerPlan plan = t.plan();
        if (plan != null) {
            for (BlockPos3 cell : plan.allCableCells()) {
                GhostProjection p = pm.getProjection(t.dim(), cell);
                if (p != null && group.equals(p.groupLabel)) {
                    pm.removeProjection(t.dim(), cell);
                    seen.add(cell);
                }
            }
        }
        List<GhostProjection> all;
        try {
            all = pm.getAllProjections();
        } catch (Throwable ignored) {
            return;
        }
        for (GhostProjection p : all) {
            if (p == null || p.dimensionId != t.dim() || p.pos == null) continue;
            if (seen.contains(p.pos)) continue;
            if (group.equals(p.groupLabel)) {
                pm.removeProjection(p.dimensionId, p.pos);
            }
        }
    }

    // =====================================================================
    //  重规划用的只读视图：本 ticket 已落地的线缆视为空地（允许新计划复用/替代）
    // =====================================================================

    private static final class OwnedCableView implements PowerGridView {
        private final PowerGridView delegate;
        private final Set<BlockPos3> owned;

        OwnedCableView(PowerGridView delegate, Set<BlockPos3> owned) {
            this.delegate = delegate;
            this.owned = owned == null ? Collections.<BlockPos3>emptySet() : new HashSet<>(owned);
        }

        @Override
        public Cell cellAt(int x, int y, int z) {
            BlockPos3 p = new BlockPos3(x, y, z);
            Cell base = delegate.cellAt(x, y, z);
            if (owned.contains(p) && (base == Cell.AIR || base == Cell.OUR_CABLE || base == Cell.OTHER_CABLE)) {
                return Cell.AIR;
            }
            return base;
        }

        @Override
        public int frontFacing(int x, int y, int z) {
            return delegate.frontFacing(x, y, z);
        }
    }
}
