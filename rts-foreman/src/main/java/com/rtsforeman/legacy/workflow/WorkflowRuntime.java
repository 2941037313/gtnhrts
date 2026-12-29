package com.rtsforeman.legacy.workflow;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.building.construction.BuildOrderStore;
import com.rtsforeman.legacy.production.execution.JobRecoveryManager;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.execution.TaskReport;
import com.rtsforeman.legacy.production.recipe.InGameRecipeSource;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.ProductionQueue;
import com.rtsforeman.legacy.workflow.spec.WorkflowDefaults;
import com.rtsforeman.legacy.workflow.spec.WorkflowMeta;
import com.rtsforeman.legacy.workflow.spec.WorkflowParseResult;
import com.rtsforeman.legacy.workflow.spec.WorkflowSpec;
import com.rtsforeman.legacy.workflow.spec.WorkflowSpecParser;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.event.world.BlockEvent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 工作流运行时 v2（2026-12-24）：<b>图编排定义 → 解析 → 监控机器 → 条件命中 → 任务列表 → 工单 → 自动执行</b>。
 *
 * <p>与 v1 的根本区别：</p>
 * <ul>
 *   <li>工作流定义是<b>图 JSON</b>（nodes / edges / input），由 {@link WorkflowSpecParser} 解析校验，不写死在 Java 里；</li>
 *   <li>工作流本身<b>不是工单</b>（不再 implements WorkOrderSource、不再产出常驻 flow:* 记录）；
 *       每次条件命中按当前读数汇总出任务列表，生成一张真正的工单 {@link WorkflowRun}（wfrun:…，
 *       source=workflow），由 {@link WorkflowRunSource} 进工单页 / 归档，<b>自动开始、无需确认</b>；</li>
 *   <li><b>入参 = 目标选择器</b>：设备列表 + 正则 / 单一坐标；配了这条工作流就自动匹配世界里的机器，
 *       一台机器一个 watcher，一个工作流管多台机器；不需要另建规则；</li>
 *   <li>条件求值用字段表（water.mb / fuel.count / ash.count / temperature / dryBoil …）；
 *       任务 kind = FILL_WATER / CLEAR_ASH / REFUEL（文字，不走 TaskKind 枚举）。</li>
 * </ul>
 */
public final class WorkflowRuntime {
    public static final String SOURCE_ID = "workflow";

    private static final WorkflowRuntime INSTANCE = new WorkflowRuntime();
    /** 热部署后静态字段可能保留旧值：代号变了就丢弃旧内存态、重新从 DB 加载。 */
    private static int activeCodeRevision;
    private static final int CODE_REVISION = 6;
    private static boolean registered;

    private static final long SCAN_INTERVAL_MS = 1000L;
    private static final long EVAL_TICK_MS = 200L;
    private static final int MAX_RUNS = 60;
    private static final long FETCH_TIMEOUT_MS = 120000L;
    private static final long TASK_TIMEOUT_MS = 180000L;
    /** B2 自动做桶（craft_empty）超时：仅在 TaskManager 未等待玩家容器界面时累计。 */
    private static final long CRAFT_EMPTY_TIMEOUT_MS = 180000L;
    /** 做桶条目消失后、去仓储取空桶前的宽限期（等 TaskManager 收尾/产物入包）。 */
    private static final long CRAFT_EMPTY_GRACE_MS = 1500L;
    /** 目前只对原版铁桶（WaterContainer.BUCKET 的空桶）自动做桶；其它容器保持原 BLOCKED 文案。 */
    private static final ItemKey CRAFT_EMPTY_KEY = ItemKey.of("minecraft:bucket");

    public static WorkflowRuntime get() {
        return INSTANCE;
    }

    /** 在 TaskManager.onClientTick 最前面调一次；不依赖启动扫描，热部署后也能注册。 */
    public static synchronized void ensureRegistered() {
        if (!registered) {
            registered = true;
            MinecraftForge.EVENT_BUS.register(INSTANCE);
            FMLCommonHandler.instance().bus().register(INSTANCE);
            GtnhRtsMod.LOG.info("[Workflow] 工作流运行时 v2 监听器已注册");
        }
        if (activeCodeRevision != CODE_REVISION) {
            activeCodeRevision = CODE_REVISION;
            INSTANCE.resetTransientStateForCodeUpdate();
        }
    }

    private WorkflowRuntime() {}

    // ------------------------------------------------------------------ 状态

    private Map<String, WorkflowSpec> specs = new LinkedHashMap<>();
    private Map<String, List<String>> specErrors = new LinkedHashMap<>();
    private Map<String, String> specRaw = new LinkedHashMap<>();
    private Map<String, Boolean> specEnabled = new LinkedHashMap<>();
    private Map<String, Watcher> watchers = new LinkedHashMap<>();
    private List<WorkflowRun> runs = new ArrayList<>();

    private boolean loaded;
    private String loadedWorldKey = "";
    private int loadedDim = Integer.MIN_VALUE;
    private long lastScanAtMs;
    private long lastEvalAtMs;
    private boolean candidateLogged;

    /** 一台匹配到的机器的监控绑定（不是工单）。 */
    public static final class Watcher {
        public String key = "";
        public String workflowId = "";
        public String targetName = "";
        public int dim;
        public int x, y, z;
        public long lastCheckAtMs;
        public long lastRunAtMs;
        public String lastError = "";
        public String activeRunId = "";
        public int failStreak;
        public boolean suspended;
        /** 最近一次评估读到的字段值（排障 / 页面显示）。 */
        public Map<String, Double> lastFields;
    }

    /** 热部署后新增的实例字段可能是 null（JVM 不会重跑字段初始化）：所有入口先兜底。 */
    private void ensureInit() {
        if (specs == null) specs = new LinkedHashMap<>();
        if (specErrors == null) specErrors = new LinkedHashMap<>();
        if (specRaw == null) specRaw = new LinkedHashMap<>();
        if (specEnabled == null) specEnabled = new LinkedHashMap<>();
        if (watchers == null) watchers = new LinkedHashMap<>();
        if (runs == null) runs = new ArrayList<>();
    }

    private void resetTransientStateForCodeUpdate() {
        ensureInit();
        specs.clear();
        specErrors.clear();
        specRaw.clear();
        specEnabled.clear();
        watchers.clear();
        runs.clear();
        loaded = false;
        loadedWorldKey = "";
        loadedDim = Integer.MIN_VALUE;
        lastScanAtMs = 0L;
        lastEvalAtMs = 0L;
        candidateLogged = false;
        WorkflowSpecStore.invalidate();
        WorkflowRunStore.invalidate();
        GtnhRtsMod.LOG.info("[Workflow] 检测到工作流 v2 代码更新，已清空旧内存态，等待重新加载");
    }

    private static WorkflowGate gate() {
        return WorkflowGate.get();
    }

    // ------------------------------------------------------------------ event

    @SubscribeEvent
    public void onBlockPlace(BlockEvent.PlaceEvent event) {
        try {
            if (event != null && event.world != null) lastScanAtMs = 0L; // 下一 tick 重扫新放下的机器
        } catch (Throwable ignored) {
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event == null || event.phase != TickEvent.Phase.START) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return;
        try {
            if (mc.theWorld == null || mc.thePlayer == null) {
                leaveWorld();
                return;
            }
            tick(mc);
            // 合成树工单运行时（原有接线，必须保留；不能只是放进 TaskManager 末尾）
            try {
                com.rtsforeman.legacy.craftorder.CraftOrderRuntime.tick(mc);
            } catch (Throwable ignored) {
            }
            // 排式机器 / 锅炉朝向修正（2 秒节流，不受工单门控影响）
            try {
                com.rtsforeman.legacy.building.construction.RowBuildFlow.ensureRowFacings(mc);
            } catch (Throwable ignored) {
            }
            // 槽位状态监测（2 秒节流；失效槽 → 清空回 FREE + 管道状态重置）
            try {
                com.rtsforeman.legacy.building.construction.RowSupplyScaffolds.reconcileInvalidSlots(mc, false);
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[Workflow] tick failed", t);
        }
    }

    private void leaveWorld() {
        if (watchers.isEmpty() && loadedWorldKey.isEmpty()) return;
        watchers.clear();
        loaded = false;
        loadedWorldKey = "";
        loadedDim = Integer.MIN_VALUE;
        lastScanAtMs = 0L;
    }

    // ------------------------------------------------------------------ tick

    private void tick(Minecraft mc) {
        ensureInit();
        long now = System.currentTimeMillis();
        String worldKey = safeWorldKey(mc);
        int dim = mc.theWorld.provider.dimensionId;
        if (!worldKey.equals(loadedWorldKey) || dim != loadedDim) {
            loadedWorldKey = worldKey;
            loadedDim = dim;
            watchers.clear();
            lastScanAtMs = 0L;
            try {
                gate().enterWorld(now);
            } catch (Throwable ignored) {
            }
        }
        ensureLoaded();
        if (now - lastScanAtMs >= SCAN_INTERVAL_MS) {
            lastScanAtMs = now;
            try {
                scanTargets(mc);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[Workflow] scan failed: {}", String.valueOf(t));
            }
        }
        if (now - lastEvalAtMs >= EVAL_TICK_MS) {
            lastEvalAtMs = now;
            try {
                evaluate(mc, now);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[Workflow] evaluate failed: {}", String.valueOf(t));
            }
        }
        try {
            tickRun(mc, now);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Workflow] tickRun failed: {}", String.valueOf(t));
        }
    }

    private static String safeWorldKey(Minecraft mc) {
        try {
            return BuildOrderStore.currentWorldKey(mc);
        } catch (Throwable t) {
            return "unknown";
        }
    }

    // ------------------------------------------------------------------ load

    private void ensureLoaded() {
        if (loaded) return;
        if (!reloadSpecs()) return;
        loaded = true;
        try {
            runs.clear();
            for (WorkflowRun r : WorkflowRunStore.listAll()) {
                if (r == null || r.id == null || r.id.isEmpty()) continue;
                if (!r.closed()) r.mesVersion = 1;
                if (WorkflowRun.STATE_RUNNING.equals(r.state)) {
                    r.state = WorkflowRun.STATE_PAUSED;
                    r.lastError = "重进游戏，等待手动继续";
                    r.updatedAt = System.currentTimeMillis();
                    WorkflowRunStore.save(r);
                }
                runs.add(r);
            }
            runs.sort(Comparator.comparingLong(a -> a.createdAt));

            if (!runs.isEmpty()) {
                GtnhRtsMod.LOG.info("[Workflow] loaded {} workflow run(s) from DB", runs.size());
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Workflow] load runs failed: {}", String.valueOf(t));
        }
    }

    /** 重新读 workflow_specs → 解析编译；返回 false 表示 DB 还没就绪（下次 tick 再试）。 */
    private boolean reloadSpecs() {
        List<WorkflowSpecStore.Row> rows = WorkflowSpecStore.listAll();
        boolean dbReady = com.rtsforeman.legacy.storage.RtsDatabase.get() != null;
        if (rows.isEmpty() && dbReady) {
            try {
                JsonObject def = defaultSpecJson();
                WorkflowParseResult pr = WorkflowSpecParser.parse(def);
                if (pr != null && pr.ok() && pr.spec != null) {
                    WorkflowSpecStore.save(pr.spec.id, pr.spec.toJson().toString(), true);
                    rows = WorkflowSpecStore.listAll();
                    GtnhRtsMod.LOG.info("[Workflow] 已种子默认工作流 {}《{}》", pr.spec.id, pr.spec.name);
                } else {
                    GtnhRtsMod.LOG.warn("[Workflow] 默认图解析失败: {}",
                            pr == null ? "null" : String.valueOf(pr.errors));
                }
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[Workflow] seed default failed: {}", String.valueOf(t));
            }
        }
        specs.clear();
        specErrors.clear();
        specRaw.clear();
        specEnabled.clear();
        for (WorkflowSpecStore.Row row : rows) {
            if (row == null || row.id == null || row.id.isEmpty()) continue;
            specRaw.put(row.id, row.json == null ? "{}" : row.json);
            specEnabled.put(row.id, row.enabled);
            JsonObject raw = null;
            try {
                JsonElement el = new JsonParser().parse(row.json == null ? "{}" : row.json);
                if (el != null && el.isJsonObject()) raw = el.getAsJsonObject();
            } catch (Throwable ignored) {
            }
            WorkflowParseResult pr = raw == null ? null : WorkflowSpecParser.parse(raw);
            if (pr != null && pr.ok() && pr.spec != null) {
                pr.spec.enabled = row.enabled;
                specs.put(row.id, pr.spec);
            } else {
                List<String> errs = new ArrayList<>();
                if (pr != null && pr.errors != null) errs.addAll(pr.errors);
                if (errs.isEmpty()) errs.add("定义 JSON 无法解析");
                specErrors.put(row.id, errs);
                GtnhRtsMod.LOG.warn("[Workflow] 定义 {} 解析失败: {}", row.id, errs);
            }
        }
        return true;
    }

    private static JsonObject defaultSpecJson() {
        try {
            return WorkflowDefaults.defaultSpec();
        } catch (Throwable t) {
            return new JsonObject();
        }
    }

    // ------------------------------------------------------------------ target scan / matcher

    private void scanTargets(Minecraft mc) {
        Map<String, Watcher> next = new LinkedHashMap<>();
        List<TileEntity> tiles = new ArrayList<>();
        try {
            // 不用 mc.theWorld.loadedTileEntityList：实测（GT5U 客户端）它不含 GT 的 BaseMetaTileEntity
            // （只扫到 156 个 Railcraft 水罐）；按区块 chunkTileEntityMap 遍历才拿得到锅炉（StationRegistry 同法）。
            int radius = 96;
            try {
                radius = Math.max(com.rtsforeman.legacy.RtsConfig.stationScanRadius,
                        StorageAccessConfig.get().getStorageScanRadius());
            } catch (Throwable ignored) {
            }
            int chunkRad = (radius >> 4) + 1;
            int pcx = mc.thePlayer.chunkCoordX;
            int pcz = mc.thePlayer.chunkCoordZ;
            for (int dx = -chunkRad; dx <= chunkRad; dx++) {
                for (int dz = -chunkRad; dz <= chunkRad; dz++) {
                    int cx = pcx + dx;
                    int cz = pcz + dz;
                    if (!mc.theWorld.getChunkProvider().chunkExists(cx, cz)) continue;
                    net.minecraft.world.chunk.Chunk chunk = mc.theWorld.getChunkFromChunkCoords(cx, cz);
                    if (chunk == null || !chunk.isChunkLoaded || chunk.chunkTileEntityMap == null) continue;
                    for (Object v : new ArrayList<>(chunk.chunkTileEntityMap.values())) {
                        if (v instanceof TileEntity) tiles.add((TileEntity) v);
                    }
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Workflow] scan: 区块 TileEntity 遍历失败: {}", String.valueOf(t));
            return;
        }
        int dim = mc.theWorld.provider.dimensionId;
        boolean loggedCandidate = false;
        int gtCount = 0;
        StringBuilder sample = new StringBuilder();
        for (Object o : tiles) {
            if (!(o instanceof TileEntity)) continue;
            TileEntity te = (TileEntity) o;
            if (te.isInvalid()) continue;
            if (!(te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity)) continue;
            gtCount++;
            String name = nameOf(te);
            if (gtCount <= 4 && sample.length() < 420) {
                String c = "";
                try {
                    Object mte = ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) te).getMetaTileEntity();
                    c = mte == null ? "" : mte.getClass().getSimpleName();
                } catch (Throwable ignored) {
                }
                sample.append("[").append(name).append(" class=").append(c)
                        .append(" cands=").append(deviceCandidates(te)).append("] ");
            }
            for (WorkflowSpec sp : specs.values()) {
                if (!sp.enabled) continue;
                if (!matches(sp.input, te, name)) continue;
                String key = sp.id + "|" + dim + "|" + te.xCoord + "," + te.yCoord + "," + te.zCoord;
                Watcher w = watchers.get(key);
                if (w == null) {
                    w = new Watcher();
                    w.key = key;
                    w.workflowId = sp.id;
                    w.dim = dim;
                    w.x = te.xCoord;
                    w.y = te.yCoord;
                    w.z = te.zCoord;
                    w.lastCheckAtMs = 0L;
                    GtnhRtsMod.LOG.info("[Workflow] {} 匹配到机器 {}（{}）@({},{},{}) → watcher 建立",
                            sp.id, name, deviceCandidates(te), te.xCoord, te.yCoord, te.zCoord);
                }
                w.targetName = name;
                next.put(key, w);
            }
            if (!candidateLogged && !loggedCandidate) {
                String cls = "";
                try {
                    Object mte = ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) te).getMetaTileEntity();
                    cls = mte == null ? "" : mte.getClass().getSimpleName();
                } catch (Throwable ignored) {
                }
                if (cls.startsWith("MTEBoiler")) {
                    loggedCandidate = true;
                    GtnhRtsMod.LOG.info("[Workflow] 候选设备: name={} class={} cands={}",
                            name, cls, deviceCandidates(te));
                }
            }
        }
        if (loggedCandidate) candidateLogged = true;
        watchers.clear();
        watchers.putAll(next);
    }

    private static boolean matches(WorkflowSpec.Input in, TileEntity te, String name) {
        if (in == null) return false;
        if ("single".equals(in.type)) {
            return te.xCoord == in.x && te.yCoord == in.y && te.zCoord == in.z;
        }
        List<String> ids = in.deviceIds == null ? new ArrayList<>() : in.deviceIds;
        String regex = in.nameRegex == null ? "" : in.nameRegex;
        if (ids.isEmpty() && regex.isEmpty()) return false;
        if (!ids.isEmpty()) {
            boolean hit = false;
            for (String c : deviceCandidates(te)) {
                for (String want : ids) {
                    if (want != null && !want.trim().isEmpty() && c.equalsIgnoreCase(want.trim())) {
                        hit = true;
                        break;
                    }
                }
                if (hit) break;
            }
            if (!hit) return false;
        }
        if (!regex.isEmpty()) {
            try {
                Pattern p = Pattern.compile(regex);
                boolean nm = p.matcher(name == null ? "" : name).find();
                boolean rm = p.matcher(registryOf(te)).find();
                if (!nm && !rm) return false;
            } catch (Throwable t) {
                return false;
            }
        }
        return true;
    }

    private static List<String> deviceCandidates(TileEntity te) {
        List<String> out = new ArrayList<>();
        try {
            String reg = registryOf(te);
            if (!reg.isEmpty()) {
                out.add(reg);
                out.add(reg + "@" + te.getBlockMetadata());
            }
            if (te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                gregtech.api.interfaces.tileentity.IGregTechTileEntity g =
                        (gregtech.api.interfaces.tileentity.IGregTechTileEntity) te;
                try {
                    int id = g.getMetaTileID();
                    if (!reg.isEmpty()) out.add(reg + "@" + id);
                    out.add("mte:" + id);
                } catch (Throwable ignored) {
                }
                try {
                    Object mte = g.getMetaTileEntity();
                    if (mte != null) out.add("class:" + mte.getClass().getSimpleName());
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String registryOf(TileEntity te) {
        try {
            Object n = Block.blockRegistry.getNameForObject(te.getBlockType());
            return n == null ? "" : String.valueOf(n);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String nameOf(TileEntity te) {
        try {
            CoalBoilerAccess.Inspection ins = CoalBoilerAccess.inspectTile(te);
            if (ins.ready() && ins.targetName != null && !ins.targetName.isEmpty()) return ins.targetName;
        } catch (Throwable ignored) {
        }
        try {
            Object mte = ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) te).getMetaTileEntity();
            if (mte != null) {
                java.lang.reflect.Method m = mte.getClass().getMethod("getLocalName");
                Object v = m.invoke(mte);
                if (v != null && !String.valueOf(v).isEmpty()) return String.valueOf(v);
            }
        } catch (Throwable ignored) {
        }
        return "机器";
    }

    // ------------------------------------------------------------------ evaluate: conditions → task list → work order

    private void evaluate(Minecraft mc, long nowMs) {
        if (specs.isEmpty()) return;
        for (Watcher w : new ArrayList<>(watchers.values())) {
            try {
                WorkflowSpec sp = specs.get(w.workflowId);
                if (sp == null || !sp.enabled) continue;
                long intervalMs = Math.max(250L, sp.intervalTicks * 50L);
                if (nowMs - w.lastCheckAtMs < intervalMs) continue;
                w.lastCheckAtMs = nowMs;
                evaluateWatcher(mc, w, sp, nowMs);
            } catch (Throwable t) {
                w.lastError = "评估异常: " + t.getClass().getSimpleName() + ": " + t.getMessage();
            }
        }
    }

    private void evaluateWatcher(Minecraft mc, Watcher w, WorkflowSpec sp, long nowMs) {
        // 有同目标的在制工单 → 不重复开单
        WorkflowRun active = activeRunFor(w.workflowId, w.dim, w.x, w.y, w.z);
        if (active != null) {
            w.activeRunId = w.workflowId.equals(active.workflowId) ? active.id : "";
            return;
        }
        w.activeRunId = "";
        CoalBoilerAccess.Inspection ins = CoalBoilerAccess.inspect(mc.theWorld, w.x, w.y, w.z);
        if (ins.status == CoalBoilerAccess.Status.NOT_LOADED) return;
        if (!ins.ready()) {
            w.lastError = "目标不是可监控的燃煤锅炉";
            return;
        }
        Map<String, Double> fields = fieldsOf(ins);
        w.lastFields = fields;
        List<WorkflowSpec.TaskDef> tasks = tasksToRun(sp, fields);
        if (tasks.isEmpty()) {
            // W5：条件恢复（tasks 为空）就解除挂起并清零失败计数，failStreak 才是「连续 3 次」而不是累计 3 次。
            w.suspended = false;
            w.failStreak = 0;
            w.lastError = "";
            return;
        }
        if (w.suspended) return; // 连续失败挂起：等条件恢复（上面 tasks.isEmpty）才解除
        if (!gate().allows(nowMs)) {
            w.lastError = "工单执行门控未放行：" + gate().describe(nowMs);
            return;
        }
        WorkflowRun run = buildRun(sp, w, tasks, ins, nowMs);
        run.mesVersion = 1;
        runs.add(run);

        try {
            WorkflowRunStore.save(run);
        } catch (Throwable ignored) {
        }
        w.activeRunId = run.id;
        w.lastRunAtMs = nowMs;
        w.lastError = "";
        StringBuilder sb = new StringBuilder();
        for (WorkflowRun.Task t : run.tasks) sb.append(sb.length() == 0 ? "" : ", ").append(t.title);
        GtnhRtsMod.LOG.info("[Workflow] {} 条件命中 → 生成工单 {}（{} 条任务：{}），自动开始",
                sp.id, run.id, run.tasks.size(), sb);
    }

    private static Map<String, Double> fieldsOf(CoalBoilerAccess.Inspection ins) {
        Map<String, Double> m = new HashMap<>();
        m.put("water.mb", (double) ins.waterAmount);
        m.put("water.capacityMb", (double) ins.waterCapacity);
        m.put("fuel.count", (double) (ins.fuelStack == null ? 0 : ins.fuelStack.stackSize));
        m.put("ash.count", (double) (ins.ashStack == null ? 0 : ins.ashStack.stackSize));
        m.put("temperature", (double) ins.temperature);
        m.put("dryBoil", ins.hadNoWater ? 1.0 : 0.0);
        return m;
    }

    private static List<WorkflowSpec.TaskDef> tasksToRun(WorkflowSpec sp, Map<String, Double> fields) {
        if (sp == null || sp.conditions == null || sp.tasks == null || sp.edges == null) return new ArrayList<>();
        Set<String> fired = new HashSet<>();
        for (WorkflowSpec.Cond c : sp.conditions) {
            if (c == null) continue;
            Double v = fields.get(c.field);
            if (v == null) continue;
            if (compare(v, c.op, c.value)) fired.add(c.id);
        }
        Set<String> taskIds = new LinkedHashSet<>();
        for (WorkflowSpec.Edge e : sp.edges) {
            if (e != null && fired.contains(e.from)) taskIds.add(e.to);
        }
        List<WorkflowSpec.TaskDef> out = new ArrayList<>();
        Set<String> used = new HashSet<>();
        if (sp.order != null) {
            for (String tid : sp.order) {
                if (taskIds.contains(tid) && used.add(tid)) {
                    WorkflowSpec.TaskDef d = taskDef(sp, tid);
                    if (d != null) out.add(d);
                }
            }
        }
        for (String tid : taskIds) {
            if (used.add(tid)) {
                WorkflowSpec.TaskDef d = taskDef(sp, tid);
                if (d != null) out.add(d);
            }
        }
        return out;
    }

    private static boolean compare(double a, String op, double b) {
        if (op == null) return false;
        switch (op) {
            case "==": return Math.abs(a - b) < 1e-9;
            case "!=": return Math.abs(a - b) >= 1e-9;
            case "<": return a < b;
            case "<=": return a <= b;
            case ">": return a > b;
            case ">=": return a >= b;
            default: return false;
        }
    }

    private static WorkflowSpec.TaskDef taskDef(WorkflowSpec sp, String nodeId) {
        if (sp == null || sp.tasks == null || nodeId == null) return null;
        for (WorkflowSpec.TaskDef d : sp.tasks) if (d != null && nodeId.equals(d.id)) return d;
        return null;
    }

    private WorkflowRun buildRun(WorkflowSpec sp, Watcher w, List<WorkflowSpec.TaskDef> defs,
                                 CoalBoilerAccess.Inspection ins, long nowMs) {
        WorkflowRun r = new WorkflowRun();
        r.id = "wfrun:" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        r.workflowId = sp.id;
        r.workflowName = sp.name == null ? sp.id : sp.name;
        r.worldKey = loadedWorldKey;
        r.dim = w.dim;
        r.x = w.x;
        r.y = w.y;
        r.z = w.z;
        r.targetName = w.targetName == null ? "" : w.targetName;
        r.state = WorkflowRun.STATE_QUEUED;
        r.createdAt = nowMs;
        r.updatedAt = nowMs;
        int n = 0;
        for (WorkflowSpec.TaskDef d : defs) {
            if (d == null) continue;
            n++;
            WorkflowRun.Task t = new WorkflowRun.Task();
            t.id = r.id + ":t" + n;
            t.kind = d.kind == null ? "" : d.kind;
            t.nodeId = d.id == null ? "" : d.id;
            t.state = "QUEUED";
            fillTaskTitle(t, d, ins);
            r.tasks.add(t);
        }
        return r;
    }

    private static void fillTaskTitle(WorkflowRun.Task t, WorkflowSpec.TaskDef d, CoalBoilerAccess.Inspection ins) {
        try {
            if ("FILL_WATER".equals(d.kind)) {
                int toMb = paramInt(d, "toMb", 8000);
                int need = Math.max(0, toMb - ins.waterAmount);
                int buckets = Math.max(1, (int) Math.ceil(need / 1000.0));
                t.title = "补水至 " + toMb + " mB（约 " + buckets + " 桶）";
                t.progressUnit = "桶";
                t.progressTotal = buckets;
            } else if ("CLEAR_ASH".equals(d.kind)) {
                int ash = ins.ashStack == null ? 0 : ins.ashStack.stackSize;
                t.title = "清空灰烬（3 号槽，当前 " + ash + " 个）";
                t.progressUnit = "个";
                t.progressTotal = Math.max(1, ash);
            } else if ("REFUEL".equals(d.kind)) {
                String item = paramString(d, "item", "minecraft:coal");
                int fillTo = paramInt(d, "fillTo", 64);
                int cur = ins.fuelStack == null ? 0 : ins.fuelStack.stackSize;
                int gap = Math.max(0, fillTo - cur);
                t.title = "补" + fuelLabel(item) + "至 " + fillTo + " 个（缺 " + gap + "）";
                t.progressUnit = "个";
                t.progressTotal = Math.max(1, gap);
            } else {
                t.title = d.kind == null ? "任务" : d.kind;
            }
        } catch (Throwable ignored) {
            t.title = d.kind == null ? "任务" : d.kind;
        }
    }

    private static String fuelLabel(String item) {
        if (item == null) return "燃料";
        String s = item.toLowerCase();
        if (s.contains("coal")) return "煤";
        return "燃料";
    }

    private static String paramString(WorkflowSpec.TaskDef d, String key, String def) {
        try {
            if (d != null && d.params != null && d.params.has(key) && d.params.get(key).isJsonPrimitive())
                return d.params.get(key).getAsString();
        } catch (Throwable ignored) {
        }
        return def;
    }

    private static int paramInt(WorkflowSpec.TaskDef d, String key, int def) {
        try {
            if (d != null && d.params != null && d.params.has(key) && d.params.get(key).isJsonPrimitive())
                return d.params.get(key).getAsInt();
        } catch (Throwable ignored) {
        }
        return def;
    }

    private WorkflowRun activeRunFor(String workflowId, int dim, int x, int y, int z) {
        for (WorkflowRun r : runs) {
            if (r == null || r.closed() || !loadedWorldKey.equals(r.worldKey)) continue;
            if (r.dim == dim && r.x == x && r.y == y && r.z == z) return r;
        }
        return null;
    }

    private WorkflowRun findRun(String id) {
        if (id == null) return null;
        for (WorkflowRun r : runs) if (r != null && id.equals(r.id)) return r;
        return null;
    }

    private Watcher watcherFor(WorkflowRun r) {
        if (r == null) return null;
        return watchers.get(r.workflowId + "|" + r.dim + "|" + r.x + "," + r.y + "," + r.z);
    }

    // ------------------------------------------------------------------ run execution

    private void tickRun(Minecraft mc, long nowMs) {
        WorkflowRun run = null;
        // A due retry on another device must not take ownership of an in-flight action.
        for (WorkflowRun r : runs) {
            if (r != null && r.dim == loadedDim && loadedWorldKey.equals(r.worldKey)
                    && WorkflowRun.STATE_RUNNING.equals(r.state)) { run = r; break; }
        }
        if (run == null) for (WorkflowRun r : runs) {
            if (r == null || r.closed() || WorkflowRun.STATE_PAUSED.equals(r.state)
                    || WorkflowRun.STATE_FAILED.equals(r.state)) continue;
            if (r.dim != loadedDim || !loadedWorldKey.equals(r.worldKey)) continue;
            if (WorkflowRun.STATE_BLOCKED.equals(r.state)) {
                if (r.recheckAt == 0 || !gate().allows(nowMs)) continue;
                if (nowMs < r.recheckAt) {
                    if (nowMs < r.nextSnapshotAt || r.tasks.stream().anyMatch(t -> "RETRY".equals(t.phase))) continue;
                    r.nextSnapshotAt = nowMs + 1500;
                    if (r.blockedSnapshot == conditions(mc,r)) continue;
                }
                resetRun(r, false);
            }
            run = r;
            break;
        }
        if (run == null) return;
        WorkflowRun.Task task = run.currentTask();
        if (task == null) {
            completeRun(run, nowMs);
            return;
        }
        if (!gate().allows(nowMs)) return;
        if (WorkflowRun.STATE_QUEUED.equals(run.state)) {
            if (mc.currentScreen != null || TaskManager.get().isAutoControlActive()) return;
            run.state = WorkflowRun.STATE_RUNNING;
            run.updatedAt = nowMs;
            WorkflowRunStore.save(run);
        }
        TaskManager tm = TaskManager.get();
        // B2：craft_empty 期间 TaskManager 在制（activeJob/pendingPlan），下面会提前 return 而进不到 monitorTask；
        // 超时必须在门控放行之后、屏幕/自动控制 return 之前兜底检查（玩家开容器界面时由 checkCraftEmptyTimeout 顺延）。
        if (checkCraftEmptyTimeout(run, task, tm, nowMs)) return;
        if (mc.currentScreen != null || tm.isAutoControlActive()) return;
        if ("QUEUED".equals(task.state)) {
            startTask(mc, run, task, nowMs);
        } else if ("RUNNING".equals(task.state)) {
            monitorTask(mc, run, task, nowMs);
        }
    }

    private void startTask(Minecraft mc, WorkflowRun run, WorkflowRun.Task task, long nowMs) {
        WorkflowSpec sp = specs.get(run.workflowId);
        if (sp == null) {
            blockRun(run, task, "工作流定义不存在（可能已删除）", nowMs);
            return;
        }
        WorkflowSpec.TaskDef def = taskDef(sp, task.nodeId);
        if (def == null) {
            blockRun(run, task, "找不到任务节点 " + task.nodeId, nowMs);
            return;
        }
        CoalBoilerAccess.Inspection ins = CoalBoilerAccess.inspect(mc.theWorld, run.x, run.y, run.z);
        if (ins.status == CoalBoilerAccess.Status.NOT_LOADED) return; // 等区块加载
        if (!ins.ready()) {
            blockRun(run, task, "目标不可读（不是燃煤锅炉）", nowMs);
            return;
        }
        BlockPos3 pos = new BlockPos3(run.x, run.y, run.z);
        TaskManager tm = TaskManager.get();
        if ("FILL_WATER".equals(task.kind)) {
            int toMb = paramInt(def, "toMb", 8000);
            if (ins.waterAmount >= toMb) {
                doneTask(run, task, "水位已达 " + ins.waterAmount + " mB（目标 " + toMb + "），无需补水", nowMs);
                return;
            }
            if (ins.hadNoWater && ins.temperature > 100) {
                blockRun(run, task, "干烧中（温度 " + ins.temperature
                        + "°C、已干烧过），禁止加水；等降温到 ≤100°C 再补", nowMs);
                return;
            }
            String container = paramString(def, "container", "minecraft:water_bucket");
            ItemKey key = ItemKey.fromCanonicalKey(container);
            if (key == null) {
                blockRun(run, task, "水容器物品无法解析: " + container, nowMs);
                return;
            }
            int buckets = Math.max(1, (int) Math.ceil((toMb - ins.waterAmount) / 1000.0));
            task.before = ins.waterAmount;
            task.progressTotal = buckets;
            task.progressUnit = "桶";
            int have = countPlayerItem(mc.thePlayer, key);
            if (have <= 0) {
                boolean started = false;
                try {
                    started = tm.startFetchFromStorage(key, buckets);
                } catch (Throwable t) {
                    started = false;
                }
                if (started) {
                    task.state = "RUNNING";
                    task.phase = "fetch";
                    task.detail = "背包没水容器，正在从附近仓储取 " + buckets + " 个 " + container;
                    run.state = WorkflowRun.STATE_RUNNING;
                    run.updatedAt = nowMs;
                    WorkflowRunStore.save(run);
                    return;
                }
                // 2026-12-24 17:0x：库存没有现成水桶 → 复用 RTS 合成里的 WATER_FILL 路径：
                // 空桶 → 水源（蓄水池 / 水罐 / 无限水池）接满水 → 再倒进锅炉。
                ItemKey emptyKey = emptyContainerFor(key);
                int haveEmpty = emptyKey == null ? 0 : countPlayerItem(mc.thePlayer, emptyKey);
                if (haveEmpty <= 0 && emptyKey != null) {
                    boolean fetchingEmpty = false;
                    try {
                        fetchingEmpty = tm.startFetchFromStorage(emptyKey, buckets);
                    } catch (Throwable ignored) {
                    }
                    if (fetchingEmpty) {
                        task.state = "RUNNING";
                        task.phase = "fetch_empty";
                        task.detail = "背包没水桶，正在从附近仓储取 " + buckets + " 个空桶用于接水…";
                        run.state = WorkflowRun.STATE_RUNNING;
                        run.updatedAt = nowMs;
                        WorkflowRunStore.save(run);
                        return;
                    }
                    // B2：仓储也没有空桶 → 尝试自动做桶（仅 minecraft:bucket、同一任务只试 1 次、且当前无其它自动化/生产）。
                    // 返回 true = 已进入 craft_empty 或已带原因 BLOCKED；false = 不适用/已尝试过 → 走下面原 block 文案。
                    if (tryStartCraftEmpty(mc, run, task, emptyKey, buckets, nowMs,
                            "背包里没有水容器 " + container + "，附近仓储也没取到，也没有可用的空桶 + 水源（"
                                    + safeNotice() + "）")) {
                        return;
                    }
                } else if (emptyKey != null) {
                    int fillCount = Math.min(buckets, haveEmpty);
                    boolean wf = false;
                    try {
                        wf = tm.startWaterFillBuckets(emptyKey, key, fillCount);
                    } catch (Throwable ignored) {
                    }
                    if (wf) {
                        task.state = "RUNNING";
                        task.phase = "waterfill";
                        task.detail = "背包没水桶：正在用空桶从水源接 " + fillCount + " 桶水…";
                        run.state = WorkflowRun.STATE_RUNNING;
                        run.updatedAt = nowMs;
                        WorkflowRunStore.save(run);
                        return;
                    }
                }
                blockRun(run, task, "背包里没有水容器 " + container + "，附近仓储也没取到，也没有可用的空桶 + 水源（"
                        + safeNotice() + "）", nowMs);
                return;
            }
            int take = Math.min(buckets, have);
            // W6：本单实际最多倒 take 桶 → 进度总量按 take（不是缺口 buckets）；否则只有 1 桶时也显示 8/8。
            task.progressTotal = Math.max(1, take);
            boolean ok = false;
            try {
                ok = tm.startPutItemIntoContainer(pos, key, take);
            } catch (Throwable ignored) {
            }
            if (!ok) {
                blockRun(run, task, "无法开始倒水: " + safeNotice(), nowMs);
                return;
            }
            task.state = "RUNNING";
            task.phase = "put";
            task.detail = "正在把 " + take + " 桶水倒入锅炉…";
            run.state = WorkflowRun.STATE_RUNNING;
            run.updatedAt = nowMs;
            WorkflowRunStore.save(run);
            return;
        }
        if ("CLEAR_ASH".equals(task.kind)) {
            int slot = paramInt(def, "slot", 3);
            int ash = ins.ashStack == null ? 0 : ins.ashStack.stackSize;
            if (ash <= 0) {
                doneTask(run, task, "灰槽已空（无需清灰）", nowMs);
                return;
            }
            task.before = ash;
            task.progressTotal = ash;
            task.progressUnit = "个";
            boolean ok = false;
            try {
                ok = tm.startClearContainerSlot(pos, slot);
            } catch (Throwable ignored) {
            }
            if (!ok) {
                blockRun(run, task, "无法开始清灰: " + safeNotice(), nowMs);
                return;
            }
            task.state = "RUNNING";
            task.phase = "clear";
            task.detail = "正在打开锅炉 GUI，把 " + slot + " 号槽的灰烬取出…";
            run.state = WorkflowRun.STATE_RUNNING;
            run.updatedAt = nowMs;
            WorkflowRunStore.save(run);
            return;
        }
        if ("REFUEL".equals(task.kind)) {
            String item = paramString(def, "item", "minecraft:coal");
            int meta = paramInt(def, "meta", 0);
            int fillTo = paramInt(def, "fillTo", 64);
            ItemKey key = ItemKey.of(item, meta);
            int count = countFuel(ins.fuelStack, key);
            boolean otherFuel = ins.fuelStack != null && ins.fuelStack.stackSize > 0 && count == 0;
            if (otherFuel) {
                blockRun(run, task, "燃料槽里是其它物品（不是配置的 " + item + "），不覆盖", nowMs);
                return;
            }
            int gap = fillTo - count;
            if (gap <= 0) {
                doneTask(run, task, "燃料已满（" + count + "/" + fillTo + "），无需补料", nowMs);
                return;
            }
            if (ins.waterAmount < 500) {
                blockRun(run, task, "水位 " + ins.waterAmount + " mB < 500，暂不补燃料（防干烧爆炸）", nowMs);
                return;
            }
            task.before = count;
            task.progressTotal = gap;
            task.progressUnit = "个";
            int have = countPlayerItem(mc.thePlayer, key);
            if (have <= 0) {
                boolean started = false;
                try {
                    started = tm.startFetchFromStorage(key, gap);
                } catch (Throwable t) {
                    started = false;
                }
                if (!started) {
                    blockRun(run, task, "背包里没有 " + item + "，附近仓储也没取到（" + safeNotice() + "）", nowMs);
                    return;
                }
                task.state = "RUNNING";
                task.phase = "fetch";
                task.detail = "背包没料，正在从附近仓储取 " + gap + " 个 " + item;
                run.state = WorkflowRun.STATE_RUNNING;
                run.updatedAt = nowMs;
                WorkflowRunStore.save(run);
                return;
            }
            int take = Math.min(gap, have);
            boolean ok = false;
            try {
                ok = tm.startPutItemIntoContainer(pos, key, take);
            } catch (Throwable ignored) {
            }
            if (!ok) {
                blockRun(run, task, "无法开始补煤: " + safeNotice(), nowMs);
                return;
            }
            task.state = "RUNNING";
            task.phase = "put";
            task.detail = "正在把 " + take + " 个 " + item + " 放进锅炉燃料槽…";
            run.state = WorkflowRun.STATE_RUNNING;
            run.updatedAt = nowMs;
            WorkflowRunStore.save(run);
            return;
        }
        blockRun(run, task, "未知任务 kind: " + task.kind, nowMs);
    }

    private void monitorTask(Minecraft mc, WorkflowRun run, WorkflowRun.Task task, long nowMs) {
        WorkflowSpec sp = specs.get(run.workflowId);
        WorkflowSpec.TaskDef def = sp == null ? null : taskDef(sp, task.nodeId);
        if (def == null) def = new WorkflowSpec.TaskDef();
        TaskManager tm = TaskManager.get();
        if ("FILL_WATER".equals(task.kind)) {
            int toMb = paramInt(def, "toMb", 8000);
            String container = paramString(def, "container", "minecraft:water_bucket");
            ItemKey key = ItemKey.fromCanonicalKey(container);
            if ("craft_empty".equals(task.phase)) {
                // B2 自动做桶：等 TaskManager 用生产队列把空桶做出来；做桶期间不派发任何直接动作。
                int wb = Math.max(1, (int) Math.ceil((toMb - task.before) / 1000.0));
                String craftId = task.craftEntryId == null ? "" : task.craftEntryId;
                ProductionQueue.QueueEntry craftEntry = null;
                if (!craftId.isEmpty()) {
                    try {
                        craftEntry = ProductionQueue.get().findByEntryId(craftId);
                    } catch (Throwable ignored) {
                    }
                }
                // 规划/执行/等熔炉挂起/等玩家容器界面：TaskManager 仍在做桶（或暂停等玩家）→ 继续等；
                // 卡太久由 tickRun 的 checkCraftEmptyTimeout 兜底（超时前会清理我们自己的队列条目）。
                if (tm.isAutoControlActive() || tm.isExecutingEntry(craftEntry)) return;
                int haveWater = key == null ? 0 : countPlayerItem(mc.thePlayer, key);
                ItemKey ek = emptyContainerFor(key);
                int haveEmpty = ek == null ? 0 : countPlayerItem(mc.thePlayer, ek);
                if (haveWater > 0 || haveEmpty > 0) {
                    // 做桶已产出空桶（或已有水桶）：清掉可能残留的本工单条目，再交给下面既有的
                    // fetch_empty/waterfill 共用逻辑（有满桶 → 倒水；只有空桶 → 接水）。
                    discardCraftEntry(task);
                    task.phase = "fetch_empty";
                    // 不 return：落入下方 fetch_empty 分支（detail / run.updatedAt / save 由它负责）。
                } else if (craftEntry != null) {
                    // 条目还在、却没在执行、也没有自动任务在跑 → 生产失败/被暂停：先读原因（discard 会清空报告记忆），
                    // 再只清理我们自己记录的这条队列条目，绝不碰其它生产。
                    String reason = craftReportReason();
                    discardCraftEntry(task);
                    String notice = safeNotice();
                    StringBuilder msg = new StringBuilder("自动做桶失败：");
                    msg.append(reason.isEmpty() ? "生产未产出空桶" : reason);
                    if (!notice.isEmpty() && !reason.contains(notice)) msg.append("；").append(notice);
                    blockRun(run, task, msg.toString(), nowMs);
                    return;
                } else {
                    // 条目已消失（生产完成/被移除）但背包仍没有空桶：先给短宽限等 TaskManager 收尾，
                    // 再尝试从仓储取空桶（复用 fetch_empty 流程）兜底；仍没有 → BLOCKED。
                    if (!craftId.isEmpty()) {
                        task.craftEntryId = "";
                        task.craftStartedAtMs = nowMs; // 宽限起点（craftEntryId 已空 = 已进入宽限期）
                        task.detail = "自动做桶已结束，正在核对背包与仓储里的空桶…";
                        run.updatedAt = nowMs;
                        WorkflowRunStore.save(run);
                        return;
                    }
                    if (nowMs - task.craftStartedAtMs < CRAFT_EMPTY_GRACE_MS) return;
                    boolean fetchingEmpty = false;
                    if (ek != null) {
                        try {
                            fetchingEmpty = tm.startFetchFromStorage(ek, wb);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (fetchingEmpty) {
                        task.phase = "fetch_empty";
                        task.detail = "自动做桶结束但背包没有空桶，正在从附近仓储取 " + wb + " 个空桶…";
                        run.updatedAt = nowMs;
                        WorkflowRunStore.save(run);
                        return;
                    }
                    blockRun(run, task, "做桶结束但背包/仓储没有空桶，无法接水（" + safeNotice() + "）", nowMs);
                    return;
                }
            }
            if ("fetch".equals(task.phase)) {
                if (tm.isDirectFetchActive()) return;
                int have = key == null ? 0 : countPlayerItem(mc.thePlayer, key);
                if (have <= 0) {
                    blockRun(run, task, "从仓储取水容器结束，但背包里仍没有 " + container, nowMs);
                    return;
                }
                int buckets = Math.max(1, (int) Math.ceil((toMb - task.before) / 1000.0));
                int take = Math.min(buckets, have);
                // W6：fetch 后倒水同口径 —— 本单最多倒 take 桶，进度总量按 take。
                task.progressTotal = Math.max(1, take);
                boolean ok = false;
                try {
                    ok = tm.startPutItemIntoContainer(new BlockPos3(run.x, run.y, run.z), key, take);
                } catch (Throwable ignored) {
                }
                if (!ok) {
                    blockRun(run, task, "无法开始倒水: " + safeNotice(), nowMs);
                    return;
                }
                task.phase = "put";
                task.detail = "正在把 " + take + " 桶水倒入锅炉…";
                run.updatedAt = nowMs;
                WorkflowRunStore.save(run);
                return;
            }
            if ("fetch_empty".equals(task.phase) || "waterfill".equals(task.phase)) {
                if (tm.isDirectFetchActive() || tm.isDirectWaterFillActive()) return;
                int haveWater = key == null ? 0 : countPlayerItem(mc.thePlayer, key);
                if (haveWater <= 0 && "fetch_empty".equals(task.phase)) {
                    // 空桶取到了 → 走 WATER_FILL：空桶去水源接满水。
                    ItemKey ek = emptyContainerFor(key);
                    int haveEmpty = ek == null ? 0 : countPlayerItem(mc.thePlayer, ek);
                    if (haveEmpty > 0) {
                        int wb = Math.max(1, (int) Math.ceil((toMb - task.before) / 1000.0));
                        int fillCount = Math.min(wb, haveEmpty);
                        boolean wf = false;
                        try {
                            wf = tm.startWaterFillBuckets(ek, key, fillCount);
                        } catch (Throwable ignored) {
                        }
                        if (wf) {
                            task.phase = "waterfill";
                            task.detail = "正在用空桶从水源接 " + fillCount + " 桶水…";
                            run.updatedAt = nowMs;
                            WorkflowRunStore.save(run);
                            return;
                        }
                    } else {
                        // B2：fetch_empty 结束仍没有空桶 → 尝试自动做桶（同一任务已试过则返回 false，走下面原 block）。
                        int wb = Math.max(1, (int) Math.ceil((toMb - task.before) / 1000.0));
                        if (tryStartCraftEmpty(mc, run, task, ek, wb, nowMs,
                                "接水未成功：背包里仍没有 " + container + "（" + safeNotice() + "）")) {
                            return;
                        }
                    }
                }
                if (haveWater <= 0) {
                    blockRun(run, task, "接水未成功：背包里仍没有 " + container + "（" + safeNotice() + "）", nowMs);
                    return;
                }
                int wb = Math.max(1, (int) Math.ceil((toMb - task.before) / 1000.0));
                int take = Math.min(wb, haveWater);
                // W6：同口径（map 里的水位/煤/灰进度按本单请求量，不再按缺口总量）。
                task.progressTotal = Math.max(1, take);
                boolean ok = false;
                try {
                    ok = tm.startPutItemIntoContainer(new BlockPos3(run.x, run.y, run.z), key, take);
                } catch (Throwable ignored) {
                }
                if (!ok) {
                    blockRun(run, task, "无法开始倒水: " + safeNotice(), nowMs);
                    return;
                }
                task.phase = "put";
                task.detail = "正在把 " + take + " 桶水倒入锅炉…";
                run.updatedAt = nowMs;
                WorkflowRunStore.save(run);
                return;
            }
            if (tm.isDirectPutActive()) return;
            CoalBoilerAccess.Inspection ins = CoalBoilerAccess.inspect(mc.theWorld, run.x, run.y, run.z);
            if (ins.ready() && (ins.waterAmount > task.before || ins.waterAmount >= toMb)) {
                doneTask(run, task, "水位 " + task.before + " → " + ins.waterAmount + " mB（目标 " + toMb + "）", nowMs);
            } else {
                blockRun(run, task, "倒水未生效：水位仍 "
                        + (ins.ready() ? String.valueOf(ins.waterAmount) : "?") + " mB；" + safeNotice(), nowMs);
            }
            return;
        }
        if ("CLEAR_ASH".equals(task.kind)) {
            if (tm.isDirectClearActive()) return;
            CoalBoilerAccess.Inspection ins = CoalBoilerAccess.inspect(mc.theWorld, run.x, run.y, run.z);
            int ash = ins.ready() ? (ins.ashStack == null ? 0 : ins.ashStack.stackSize) : -1;
            if (ash >= 0 && ash < task.before) {
                doneTask(run, task, "灰烬 " + task.before + " → " + ash + " 个", nowMs);
            } else if (ash == task.before) {
                blockRun(run, task, "清灰未生效：灰烬仍 " + ash + " 个；" + safeNotice(), nowMs);
            } else {
                blockRun(run, task, "清灰后读数异常；" + safeNotice(), nowMs);
            }
            return;
        }
        if ("REFUEL".equals(task.kind)) {
            String item = paramString(def, "item", "minecraft:coal");
            int meta = paramInt(def, "meta", 0);
            int fillTo = paramInt(def, "fillTo", 64);
            ItemKey key = ItemKey.of(item, meta);
            if ("fetch".equals(task.phase)) {
                if (tm.isDirectFetchActive()) return;
                int have = countPlayerItem(mc.thePlayer, key);
                if (have <= 0) {
                    blockRun(run, task, "从仓储取料结束，但背包里仍没有 " + item, nowMs);
                    return;
                }
                int gap = Math.max(1, fillTo - task.before);
                int take = Math.min(gap, have);
                boolean ok = false;
                try {
                    ok = tm.startPutItemIntoContainer(new BlockPos3(run.x, run.y, run.z), key, take);
                } catch (Throwable ignored) {
                }
                if (!ok) {
                    blockRun(run, task, "无法开始补煤: " + safeNotice(), nowMs);
                    return;
                }
                task.phase = "put";
                task.detail = "正在把 " + take + " 个 " + item + " 放进锅炉燃料槽…";
                run.updatedAt = nowMs;
                WorkflowRunStore.save(run);
                return;
            }
            if (tm.isDirectPutActive()) return;
            CoalBoilerAccess.Inspection ins = CoalBoilerAccess.inspect(mc.theWorld, run.x, run.y, run.z);
            int now = ins.ready() ? countFuel(ins.fuelStack, key) : -1;
            if (now > task.before) {
                doneTask(run, task, "燃料 " + task.before + " → " + now + " 个（目标 " + fillTo + "）", nowMs);
            } else {
                blockRun(run, task, "补煤未生效：槽内仍 " + (now < 0 ? "?" : String.valueOf(now))
                        + " 个；" + safeNotice(), nowMs);
            }
            return;
        }
        blockRun(run, task, "未知任务 kind: " + task.kind, nowMs);
    }

    // ---- B2 自动做桶（FILL_WATER 的 craft_empty 阶段）----

    /**
     * 缺空桶时尝试复用生产队列自动做桶（仅 minecraft:bucket、同一任务最多 1 次、且当前无其它自动化/生产/恢复任务）。
     *
     * <p>只做本工单自己的事：队列条目用 {@code addNewEntryWithPinnedRecipe} 新建（不合并/不改写用户订单），
     * 启动后把 entryId 记在 {@code task.craftEntryId}，后续清理只按这个 id，绝不误停用户自己的生产。</p>
     *
     * @param fallbackMessage 不自动做桶/启动失败时要保留的原 BLOCKED 文案（会与原因拼接）
     * @return true = 已处理（已进入 craft_empty，或已带原因 blockRun），调用方直接 return；
     *         false = 不适用（不是铁桶 / 本任务已尝试过），调用方走原有 block 文案。
     */
    private boolean tryStartCraftEmpty(Minecraft mc, WorkflowRun run, WorkflowRun.Task task,
                                       ItemKey emptyKey, int buckets, long nowMs, String fallbackMessage) {
        if (emptyKey == null || !CRAFT_EMPTY_KEY.equals(emptyKey)) return false;
        if (task.craftAttempts >= 1) return false; // 防重入：同一任务只自动做桶一次
        String fallback = fallbackMessage == null ? "" : fallbackMessage;
        TaskManager tm = TaskManager.get();
        String busy = "";
        try {
            if (mc == null || mc.thePlayer == null || mc.theWorld == null) busy = "当前不在可操作的世界状态";
            else if (mc.currentScreen != null) busy = "当前打开了界面";
            else if (tm.isAutoControlActive()) busy = "当前有其它自动化动作在运行";
            else if (tm.isRunningQueue()) busy = "生产队列正在运行";
            else if (tm.hasPausedOrSuspendedJob()) busy = "有暂停/挂起的生产任务";
            else if (JobRecoveryManager.get().hasRecoverable(mc)) busy = "有可恢复的中断生产任务";
        } catch (Throwable t) {
            busy = "无法确认生产队列是否空闲";
        }
        if (!busy.isEmpty()) {
            // 不抢跑：带原因落 BLOCKED；等条件恢复/资源空闲后由 watcher 重新开单（W5 连续 3 次挂起仍生效）。
            blockRun(run, task, (fallback.isEmpty() ? "" : fallback + "；") + busy + "，暂不自动做桶", nowMs);
            return true;
        }
        int count = Math.max(1, buckets);
        String entryId = "";
        int index = -1;
        try {
            ItemStack icon = null;
            try {
                icon = ItemKeyAdapter.toStack(CRAFT_EMPTY_KEY);
            } catch (Throwable ignored) {
            }
            ProductionQueue queue = ProductionQueue.get();
            index = queue.addNewEntryWithPinnedRecipe(CRAFT_EMPTY_KEY, icon, count, null);
            if (index >= 0 && index < queue.size()) {
                ProductionQueue.QueueEntry entry = queue.getEntries().get(index);
                entryId = entry == null || entry.entryId == null ? "" : entry.entryId;
            }
        } catch (Throwable t) {
            index = -1;
            entryId = "";
            GtnhRtsMod.LOG.warn("[Workflow] 自动做桶：创建生产队列条目失败: {}", String.valueOf(t));
        }
        if (index < 0 || entryId.isEmpty()) {
            blockRun(run, task, (fallback.isEmpty() ? "" : fallback + "；")
                    + "自动做桶启动失败：无法创建空桶生产队列条目", nowMs);
            return true;
        }
        boolean started = false;
        String why = "";
        try {
            ProductionQueue.get().setSelectedIndex(index);
            started = tm.startQueueEntry(index);
        } catch (Throwable t) {
            started = false;
            why = t.getClass().getSimpleName()
                    + (t.getMessage() == null || t.getMessage().isEmpty() ? "" : "：" + t.getMessage());
        }
        if (started) {
            // 启动自检：当前若有「备妥的投影/拆除」等繁忙态，startQueueEntry 会走 APPEND_TO_RUNNING_QUEUE（只追加、不启动，
            // 且把 runningQueue 置 true）。本工单要做桶必须立刻开跑：未真正启动时只回滚我们刚做的
            //（stopAll(false) 复位 runningQueue，再删自己刚建的 entryId），不抢跑、也不留垃圾条目。
            boolean launched = false;
            try {
                launched = tm.isAutoControlActive() || tm.isExecutingEntry(ProductionQueue.get().findByEntryId(entryId));
            } catch (Throwable ignored) {
            }
            if (!launched) {
                try {
                    tm.stopAll(false);
                } catch (Throwable ignored) {
                }
                try {
                    if (ProductionQueue.get().findByEntryId(entryId) != null) tm.discardProductionEntry(entryId);
                } catch (Throwable ignored) {
                }
                blockRun(run, task, (fallback.isEmpty() ? "" : fallback + "；")
                        + "自动做桶启动失败：生产队列被其它自动化占用，未能立即启动（已清理本次条目）", nowMs);
                return true;
            }
        }
        if (!started) {
            // 启动失败：把刚建的条目清掉，别留垃圾条目/误跑订单（只删我们自己记录的 entryId）。
            try {
                if (ProductionQueue.get().findByEntryId(entryId) != null) tm.discardProductionEntry(entryId);
            } catch (Throwable ignored) {
            }
            blockRun(run, task, (fallback.isEmpty() ? "" : fallback + "；") + "自动做桶启动失败"
                    + (why.isEmpty() ? "" : "：" + why), nowMs);
            return true;
        }
        task.state = "RUNNING";
        task.phase = "craft_empty";
        task.craftEntryId = entryId;
        task.craftStartedAtMs = nowMs;
        task.craftAttempts = task.craftAttempts + 1;
        task.detail = "背包没有水桶/空桶：正在自动合成 " + count + " 个空桶（3 铁锭/个）…";
        run.state = WorkflowRun.STATE_RUNNING;
        run.updatedAt = nowMs;
        WorkflowRunStore.save(run);
        try {
            GtnhRtsMod.LOG.info("[Workflow] 工单 {} 任务 [{}] 进入 craft_empty：生产队列条目 {}（minecraft:bucket ×{}）",
                    run.id, task.kind, entryId, count);
        } catch (Throwable ignored) {
        }
        return true;
    }

    /**
     * craft_empty 超时前置检查：做桶期间 TaskManager 在制（activeJob/pendingPlan），tickRun 原逻辑会提前 return
     * 而进不到 monitorTask，所以必须在 WorkflowGate 放行之后、屏幕/自动控制 return 之前兜底。
     * 玩家开着容器界面（TaskManager.isWaitingForPlayerContainer）时不计时：把 craftStartedAtMs 顺延到当前。
     *
     * @return true = 已超时并 blockRun（调用方 return）
     */
    private boolean checkCraftEmptyTimeout(WorkflowRun run, WorkflowRun.Task task, TaskManager tm, long nowMs) {
        if (run == null || task == null) return false;
        if (!"FILL_WATER".equals(task.kind) || !"RUNNING".equals(task.state)
                || !"craft_empty".equals(task.phase)) return false;
        if (task.craftStartedAtMs <= 0L) {
            task.craftStartedAtMs = nowMs; // 旧/异常数据兜底：从现在开始计时，不立即超时
            return false;
        }
        try {
            if (tm.isWaitingForPlayerContainer()) {
                // 仅内存顺延（不每 tick 写库）；重载后旧 run 会被标 CANCELLED，不需要持久化计时。
                task.craftStartedAtMs = nowMs;
                return false;
            }
        } catch (Throwable ignored) {
        }
        if (nowMs - task.craftStartedAtMs <= CRAFT_EMPTY_TIMEOUT_MS) return false;
        // 超时：先释放本工单自己建的队列条目（还在才删；执行中则由 TaskManager 取消 activeJob），再 BLOCKED。
        discardCraftEntry(task);
        String msg = "自动做桶超时（" + (CRAFT_EMPTY_TIMEOUT_MS / 1000L)
                + "s）：生产队列未能在限时内产出空桶，已取消本次自动做桶并清理其队列条目";
        String notice = safeNotice();
        if (!notice.isEmpty()) msg += "；" + notice;
        blockRun(run, task, msg, nowMs);
        return true;
    }

    /**
     * 只清理本工单自己在 craft_empty 阶段创建的队列条目：按 task.craftEntryId，空 id / 条目已不存在 → no-op。
     * 绝不按目标/数量/队列下标去删，避免误停用户自己的生产订单。
     */
    private static void discardCraftEntry(WorkflowRun.Task task) {
        if (task == null) return;
        String id = task.craftEntryId == null ? "" : task.craftEntryId;
        task.craftEntryId = "";
        if (id.isEmpty()) return;
        try {
            if (ProductionQueue.get().findByEntryId(id) == null) return;
            TaskManager.get().discardProductionEntry(id);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Workflow] 清理自动做桶队列条目 {} 失败: {}", id, String.valueOf(t));
        }
    }

    /** 读做桶失败原因（必须在 discardProductionEntry 之前调用：TaskReportMemory 会随条目清理而清空）。 */
    private static String craftReportReason() {
        try {
            TaskReport r = TaskManager.get().taskReport();
            if (r == null) return "";
            String reason = nz(r.reason());
            // TaskReport.problem 在没拿到原因时会填通用占位句（中/英）：此时优先用 detail/step/task 里的具体信息。
            if (!reason.isEmpty() && !"没有收到具体失败原因".equals(reason)
                    && !"No failure reason was reported".equals(reason)) return reason;
            String detail = nz(r.detail());
            if (!detail.isEmpty()) return detail;
            String step = nz(r.step());
            if (!step.isEmpty()) return step;
            String taskName = nz(r.task());
            if (!taskName.isEmpty()) return taskName;
            return reason;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }

    // ---- task/run 状态推进

    private void doneTask(WorkflowRun run, WorkflowRun.Task task, String detail, long nowMs) {
        task.state = "DONE";
        task.detail = detail == null ? "" : detail;
        task.phase = "";
        task.progressDone = task.progressTotal;
        run.updatedAt = nowMs;
        try {
            GtnhRtsMod.LOG.info("[Workflow] 工单 {} 任务 [{}] {} DONE: {}", run.id, task.kind, task.title, detail);
        } catch (Throwable ignored) {
        }
        if (run.currentTask() == null) {
            completeRun(run, nowMs);
        } else {
            WorkflowRunStore.save(run);
        }
    }

    private void completeRun(WorkflowRun run, long nowMs) {
        run.state = WorkflowRun.STATE_DONE;
        run.updatedAt = nowMs;
        run.lastError = "";
        Watcher w = watcherFor(run);
        if (w != null) {
            w.activeRunId = "";
            w.failStreak = 0;
            w.lastCheckAtMs = nowMs;
        }
        WorkflowRunStore.save(run);
        try {
            GtnhRtsMod.LOG.info("[Workflow] 工单 {} DONE（{}）", run.id, run.title());
        } catch (Throwable ignored) {
        }
    }

    private int conditions(Minecraft mc, WorkflowRun run) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return 0;
        CoalBoilerAccess.Inspection ins = CoalBoilerAccess.inspect(mc.theWorld,run.x,run.y,run.z);
        int stock = com.rtsforeman.legacy.world.StationRegistry.get().collectAvailableStock(mc.thePlayer).hashCode();
        return java.util.Objects.hash(stock,ins.status,ins.waterAmount,
                ins.fuelStack == null ? 0 : ins.fuelStack.stackSize,
                ins.ashStack == null ? 0 : ins.ashStack.stackSize);
    }

    private void blockRun(WorkflowRun run, WorkflowRun.Task task, String msg, long nowMs) {
        boolean stop = msg != null && msg.startsWith("用户急停");
        boolean actionFailed = !stop && "RUNNING".equals(task.state);
        String reason = msg == null ? "" : msg;
        run.state = WorkflowRun.STATE_BLOCKED;
        task.phase = "";
        run.recheckAt = 0;
        if (actionFailed) {
            if (task.retries >= 3) {
                run.state = WorkflowRun.STATE_FAILED;
            } else {
                int delay = new int[]{1,3,5}[task.retries++];
                task.phase = "RETRY";
                run.recheckAt = nowMs + delay * 1000L;
                reason += "，" + delay + " 秒后第 " + task.retries + " 次重试";
            }
        } else if (!stop) {
            run.recheckAt = nowMs + 30000L;
            run.blockedSnapshot = conditions(Minecraft.getMinecraft(),run);
        }
        task.state = run.state;
        task.detail = run.lastError = reason;
        run.updatedAt = nowMs;
        Watcher w = watcherFor(run);
        if (w != null) {
            w.activeRunId = run.id;
            w.lastError = reason;
        }
        WorkflowRunStore.save(run);
        GtnhRtsMod.LOG.warn("[Workflow] {} [{}] {} {}",run.id,task.kind,run.state,reason);
    }

    private static String safeNotice() {
        try {
            String n = TaskManager.get().getLastNotice();
            return n == null ? "" : n;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static int countPlayerItem(EntityPlayer player, ItemKey key) {
        if (player == null || player.inventory == null || player.inventory.mainInventory == null || key == null) return 0;
        int total = 0;
        for (ItemStack s : player.inventory.mainInventory) {
            if (s != null && ItemKeyAdapter.stackMatches(s, key)) total += s.stackSize;
        }
        return total;
    }

    /** 水桶 / 陶桶 / 水单元 → 对应的空容器（复用 {@link InGameRecipeSource.WaterContainer} 的表）。 */
    private static ItemKey emptyContainerFor(ItemKey filled) {
        if (filled == null) return null;
        try {
            for (InGameRecipeSource.WaterContainer c : InGameRecipeSource.WaterContainer.values()) {
                if (c != null && c.filled != null && c.filled.matches(filled)) return c.empty;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int countFuel(ItemStack stack, ItemKey key) {
        if (stack == null || stack.stackSize <= 0 || key == null) return 0;
        return ItemKeyAdapter.stackMatches(stack, key) ? stack.stackSize : 0;
    }

    // ------------------------------------------------------------------ gate（原有全局门控，照旧）

    public JsonObject gateSnapshot() {
        ensureInit();
        long now = System.currentTimeMillis();
        int inFlight = 0;
        for (WorkflowRun r : runs) {
            if (r != null && !r.closed()) {
                WorkflowRun.Task t = r.currentTask();
                if (t != null && "RUNNING".equals(t.state)) inFlight++;
            }
        }
        try {
            return gate().snapshotJson(now, inFlight);
        } catch (Throwable t) {
            return new JsonObject();
        }
    }

    public void applyMode(WorkflowGate.Mode mode, long nowMs) {
        if (mode == null) return;
        gate().syncMode(mode, nowMs);
        GtnhRtsMod.LOG.info("[Workflow] 工单执行档位 → {}（{}）", mode.wire, mode.label);
    }

    /** 旧 jobs_status 的 workflowConfig 兼容：返回工作流定义/错误摘要（新页面用 autobuild_workflow_* 工具）。 */
    public JsonObject configSnapshot() {
        ensureInit();
        JsonObject out = new JsonObject();
        JsonArray arr = new JsonArray();
        for (Map.Entry<String, String> e : specRaw.entrySet()) {
            JsonObject o = new JsonObject();
            o.addProperty("id", e.getKey());
            WorkflowSpec sp = specs.get(e.getKey());
            o.addProperty("name", sp != null ? sp.name : "");
            o.addProperty("valid", sp != null);
            o.addProperty("enabled", specEnabled.getOrDefault(e.getKey(), true));
            if (!specErrors.isEmpty() && specErrors.containsKey(e.getKey())) {
                JsonArray errs = new JsonArray();
                for (String s : specErrors.get(e.getKey())) errs.add(new JsonPrimitive(s));
                o.add("errors", errs);
            }
            arr.add(o);
        }
        out.add("workflows", arr);
        return out;
    }

    // ------------------------------------------------------------------ 工具用 API

    public JsonObject listJson() {
        ensureInit();
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        JsonArray arr = new JsonArray();
        Set<String> ids = new LinkedHashSet<>();
        ids.addAll(specs.keySet());
        ids.addAll(specErrors.keySet());
        for (String id : ids) {
            WorkflowSpec sp = specs.get(id);
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("enabled", specEnabled.getOrDefault(id, true));
            if (sp != null) {
                o.addProperty("name", sp.name == null ? "" : sp.name);
                o.addProperty("valid", true);
                o.addProperty("inputSummary", inputSummary(sp.input));
                o.addProperty("intervalTicks", sp.intervalTicks);
                o.addProperty("conditionCount", sp.conditions == null ? 0 : sp.conditions.size());
                o.addProperty("taskCount", sp.tasks == null ? 0 : sp.tasks.size());
                int matched = 0;
                String lastErr = "";
                for (Watcher w : watchers.values()) {
                    if (id.equals(w.workflowId)) {
                        matched++;
                        if (w.lastError != null && !w.lastError.isEmpty()) lastErr = w.lastError;
                    }
                }
                int active = 0;
                String runErr = "";
                for (WorkflowRun r : runs) {
                    if (r != null && id.equals(r.workflowId)) {
                        if (!r.closed()) active++;
                        if (r.lastError != null && !r.lastError.isEmpty()) runErr = r.lastError;
                    }
                }
                o.addProperty("matchedCount", matched);
                o.addProperty("activeRuns", active);
                o.addProperty("lastError", !lastErr.isEmpty() ? lastErr : runErr);
                o.addProperty("updatedAt", lastUpdatedFor(id));
                if (sp.input != null) o.add("input", inputJson(sp.input));
            } else {
                String nm = "";
                try {
                    JsonObject raw = new JsonParser().parse(specRaw.get(id)).getAsJsonObject();
                    if (raw.has("name")) nm = raw.get("name").getAsString();
                } catch (Throwable ignored) {
                }
                o.addProperty("name", nm);
                o.addProperty("valid", false);
                o.addProperty("inputSummary", "");
                o.addProperty("intervalTicks", 0);
                o.addProperty("conditionCount", 0);
                o.addProperty("taskCount", 0);
                o.addProperty("matchedCount", 0);
                o.addProperty("activeRuns", 0);
                List<String> errs = specErrors.get(id);
                o.addProperty("lastError", errs != null && !errs.isEmpty() ? errs.get(0) : "定义解析失败");
                JsonArray ea = errorsJson(errs);
                o.add("errors", ea);
            }
            arr.add(o);
        }
        out.add("workflows", arr);
        out.addProperty("total", arr.size());
        return out;
    }

    private long lastUpdatedFor(String id) {
        try {
            long t = 0L;
            for (Watcher w : watchers.values()) if (id.equals(w.workflowId)) t = Math.max(t, w.lastRunAtMs);
            for (WorkflowRun r : runs) if (r != null && id.equals(r.workflowId)) t = Math.max(t, r.updatedAt);
            return t;
        } catch (Throwable e) {
            return 0L;
        }
    }

    public JsonObject getJson(String id) {
        ensureInit();
        JsonObject out = new JsonObject();
        if (id == null || id.isEmpty()) {
            out.addProperty("ok", false);
            out.addProperty("error", "缺少工作流 id");
            return out;
        }
        WorkflowSpec sp = specs.get(id);
        if (sp != null) {
            out.addProperty("ok", true);
            JsonObject wf = sp.toJson();
            wf.addProperty("enabled", specEnabled.getOrDefault(id, true));
            out.add("workflow", wf);
            out.add("errors", new JsonArray());
            out.addProperty("valid", true);
            return out;
        }
        if (specRaw.containsKey(id)) {
            out.addProperty("ok", true);
            out.addProperty("valid", false);
            try {
                out.add("workflow", new JsonParser().parse(specRaw.get(id)).getAsJsonObject());
            } catch (Throwable t) {
                out.add("workflow", new JsonObject());
            }
            out.add("errors", errorsJson(specErrors.get(id)));
            return out;
        }
        out.addProperty("ok", false);
        out.addProperty("error", "找不到工作流: " + id);
        return out;
    }

    private static JsonArray errorsJson(List<String> errors) {
        JsonArray arr = new JsonArray();
        if (errors != null) for (String s : errors) {
            if (s == null) continue;
            JsonObject e = new JsonObject();
            int idx = s.indexOf(": ");
            if (idx > 0) {
                e.addProperty("path", s.substring(0, idx));
                e.addProperty("message", s.substring(idx + 2));
            } else {
                e.addProperty("path", "");
                e.addProperty("message", s);
            }
            arr.add(e);
        }
        return arr;
    }

    private static JsonObject inputJson(WorkflowSpec.Input in) {
        JsonObject o = new JsonObject();
        o.addProperty("type", in.type == null ? "devices" : in.type);
        JsonArray ids = new JsonArray();
        if (in.deviceIds != null) for (String s : in.deviceIds) ids.add(new JsonPrimitive(s == null ? "" : s));
        o.add("deviceIds", ids);
        o.addProperty("nameRegex", in.nameRegex == null ? "" : in.nameRegex);
        if ("single".equals(in.type)) {
            o.addProperty("dim", in.dim);
            o.addProperty("x", in.x);
            o.addProperty("y", in.y);
            o.addProperty("z", in.z);
        }
        return o;
    }

    private static String inputSummary(WorkflowSpec.Input in) {
        if (in == null) return "";
        if ("single".equals(in.type)) return "单机 (" + in.x + "," + in.y + "," + in.z + ")";
        String ids = "";
        if (in.deviceIds != null && !in.deviceIds.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (String s : in.deviceIds) {
                if (s == null || s.trim().isEmpty()) continue;
                if (sb.length() > 0) sb.append("、");
                sb.append(s.trim());
            }
            ids = sb.toString();
        }
        String rg = in.nameRegex == null ? "" : in.nameRegex;
        if (!ids.isEmpty() && !rg.isEmpty()) return "设备 " + ids + " + 正则 " + rg;
        if (!ids.isEmpty()) return "设备 " + ids;
        if (!rg.isEmpty()) return "正则 " + rg;
        return "";
    }

    /** autobuild_workflow_validate：永不抛错；ok:true + valid + errors[]。 */
    public JsonObject validateJson(JsonElement specEl) {
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        WorkflowParseResult pr = parseSpecElement(specEl);
        boolean valid = pr != null && pr.ok();
        out.addProperty("valid", valid);
        out.add("errors", errorsJson(pr == null ? java.util.Collections.singletonList("spec 为空") : pr.errors));
        return out;
    }

    private static WorkflowParseResult parseSpecElement(JsonElement specEl) {
        try {
            if (specEl == null || specEl.isJsonNull()) return null;
            if (specEl.isJsonPrimitive()) return WorkflowSpecParser.parseText(specEl.getAsString());
            if (specEl.isJsonObject()) return WorkflowSpecParser.parse(specEl.getAsJsonObject());
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** autobuild_workflow_save：校验失败也返 ok:true + valid:false + errors[]（前端好高亮）。 */
    public JsonObject saveJson(JsonElement specEl) {
        ensureInit();
        JsonObject out = new JsonObject();
        WorkflowParseResult pr = parseSpecElement(specEl);
        if (pr == null || !pr.ok() || pr.spec == null) {
            out.addProperty("ok", true);
            out.addProperty("valid", false);
            out.add("errors", errorsJson(pr == null
                    ? java.util.Collections.singletonList("spec 为空或不是 JSON 对象") : pr.errors));
            return out;
        }
        WorkflowSpec sp = pr.spec;
        if (sp.id == null || sp.id.trim().isEmpty()) sp.id = "wf.custom." + System.currentTimeMillis();
        sp.id = sp.id.trim();
        if (!sp.id.matches("[A-Za-z0-9_.\\-]{1,80}")) {
            out.addProperty("ok", true);
            out.addProperty("valid", false);
            JsonArray errs = new JsonArray();
            JsonObject e = new JsonObject();
            e.addProperty("path", "id");
            e.addProperty("message", "id 只能包含字母数字 _ . -（≤80）");
            errs.add(e);
            out.add("errors", errs);
            return out;
        }
        boolean ok = WorkflowSpecStore.save(sp.id, sp.toJson().toString(), sp.enabled);
        if (!ok) {
            out.addProperty("ok", false);
            out.addProperty("valid", false);
            out.addProperty("error", "写入 workflow_specs 失败（SQLite 未就绪？）");
            return out;
        }
        reloadSpecs();
        watchers.clear();
        lastScanAtMs = 0L;
        out.addProperty("ok", true);
        out.addProperty("valid", true);
        out.addProperty("id", sp.id);
        out.add("errors", new JsonArray());
        GtnhRtsMod.LOG.info("[Workflow] 保存工作流定义 {}《{}》", sp.id, sp.name);
        return out;
    }

    public JsonObject enableJson(String id, boolean enabled) {
        ensureInit();
        JsonObject out = new JsonObject();
        if (id == null || id.isEmpty()) {
            out.addProperty("ok", false);
            out.addProperty("error", "缺少工作流 id");
            return out;
        }
        boolean ok = WorkflowSpecStore.setEnabled(id, enabled);
        if (!ok) {
            out.addProperty("ok", false);
            out.addProperty("error", "找不到工作流: " + id);
            return out;
        }
        WorkflowSpec sp = specs.get(id);
        if (sp != null) sp.enabled = enabled;
        specEnabled.put(id, enabled);
        if (!enabled) {
            for (Watcher w : watchers.values()) {
                if (id.equals(w.workflowId)) w.lastError = "工作流已停用";
            }
        }
        out.addProperty("ok", true);
        out.addProperty("id", id);
        out.addProperty("enabled", enabled);
        return out;
    }

    public JsonObject deleteJson(String id) {
        ensureInit();
        JsonObject out = new JsonObject();
        if (id == null || id.isEmpty()) {
            out.addProperty("ok", false);
            out.addProperty("error", "缺少工作流 id");
            return out;
        }
        boolean ok = WorkflowSpecStore.delete(id);
        long now = System.currentTimeMillis();
        for (WorkflowRun r : runs) {
            if (r != null && id.equals(r.workflowId) && !r.closed()) {
                // B2：若正在自动做桶，先清掉本工单自己建的队列条目，避免工作流删了、做桶生产还在后台跑。
                if (r.tasks != null) for (WorkflowRun.Task t : r.tasks) {
                    if (t != null && "craft_empty".equals(t.phase)) discardCraftEntry(t);
                }
                r.state = WorkflowRun.STATE_CANCELLED;
                r.lastError = "工作流已删除，工单取消";
                r.updatedAt = now;
                WorkflowRunStore.save(r);
            }
        }
        specs.remove(id);
        specErrors.remove(id);
        specRaw.remove(id);
        specEnabled.remove(id);
        watchers.entrySet().removeIf(e -> id.equals(e.getValue().workflowId));
        out.addProperty("ok", true);
        out.addProperty("deleted", ok);
        out.addProperty("id", id);
        return out;
    }

    /**
     * 取消一张工作流工单（工具 autobuild_workflow_cancel / 工作流页「取消」按钮）。
     * → 工单与未完成任务 CANCELLED；若它确实有 RUNNING 任务（可能正让 TaskManager 执行直接动作），只停这些直接动作；
     *   取消 QUEUED 单 / 已 BLOCKED·FAILED 的单绝不动直接动作（W2）；
     * → 若当前任务处于 craft_empty，只按记录的 craftEntryId 清理本工单自己建的做桶队列条目（B2）；
     * → 清该 watcher 的 activeRunId 并 suspended=true（条件恢复前不再自动开新单，避免「取消 → 马上又开」）。
     */
    public JsonObject cancelRun(String runId) {
        ensureInit();
        JsonObject out = new JsonObject();
        String id = runId == null ? "" : runId.trim();
        WorkflowRun run = findRun(id);
        if (run == null || run.archived()) {
            out.addProperty("ok", false);
            out.addProperty("error", "找不到工单: " + id);
            return out;
        }
        long now = System.currentTimeMillis();
        // W4：只有 DONE/CANCELLED 才算「已取消/已完成」早退；BLOCKED/FAILED 也允许取消（前端对 BLOCKED 仍显示取消按钮）。
        if (WorkflowRun.STATE_DONE.equals(run.state) || WorkflowRun.STATE_CANCELLED.equals(run.state)) {
            out.addProperty("ok", true);
            out.addProperty("alreadyTerminal", true);
            out.addProperty("state", run.state);
            return out;
        }
        // B2：处于 craft_empty 的任务先取消本工单自己建的做桶队列条目（只按记录的 entryId，绝不碰用户其它生产）。
        if (run.tasks != null) for (WorkflowRun.Task t : run.tasks) {
            if (t != null && "craft_empty".equals(t.phase)) discardCraftEntry(t);
        }
        // W2：仅当该 run 确实有 RUNNING 任务（即它正是当前在制 run 且已有动作在跑）时才停直接动作；
        // 取消 QUEUED 单只改状态，不能打掉另一张 RUNNING 工单/别的直接动作。
        boolean hasRunningTask = false;
        if (run.tasks != null) for (WorkflowRun.Task t : run.tasks) {
            if (t != null && "RUNNING".equals(t.state)) {
                hasRunningTask = true;
                break;
            }
        }
        if (hasRunningTask) {
            try {
                TaskManager.get().stopWorkflowDirectActions();
            } catch (Throwable ignored) {
            }
        }
        if (run.tasks != null) for (WorkflowRun.Task t : run.tasks) {
            if (t == null) continue;
            // 未完成任务（含当前 BLOCKED/FAILED/PENDING/QUEUED/RUNNING）→ CANCELLED；DONE/SKIPPED/CANCELLED 保持。
            if (!"DONE".equals(t.state) && !"SKIPPED".equals(t.state) && !"CANCELLED".equals(t.state)) {
                t.state = "CANCELLED";
                t.phase = "";
            }
        }
        run.state = WorkflowRun.STATE_CANCELLED;
        run.lastError = "用户取消";
        run.updatedAt = now;
        WorkflowRunStore.save(run);
        Watcher w = watcherFor(run);
        if (w != null) {
            w.activeRunId = "";
            w.suspended = true;
            w.failStreak = 0;
            w.lastError = "已取消当前工单；等水位/煤/灰条件恢复后才会再自动开单";
            w.lastCheckAtMs = now;
        }
        try {
            GtnhRtsMod.LOG.info("[Workflow] 工单 {} 被用户取消", run.id);
        } catch (Throwable ignored) {
        }
        out.addProperty("ok", true);
        out.addProperty("runId", run.id);
        out.addProperty("state", run.state);
        return out;
    }

    /**
     * 用户急停（P / 停止按钮 → {@code TaskManager.stopAll(true)}）：
     * 遍历全部非终态工单：当前 RUNNING 任务走原 blockRun；尚未开跑的 QUEUED 工单/当前任务同样落 BLOCKED（W3），
     * 避免另一张排队工单下一 tick 继续开跑；全部 watcher 挂起（suspended=true、failStreak=0、activeRunId 清空）。
     * 若正在 craft_empty：stopAll(true) 通常已移除 activeJob/pendingPlan 的条目，仍挂着时只按记录的 craftEntryId 兜底清理。
     */
    public void onUserStop(long nowMs) {
        ensureInit();
        for (WorkflowRun r : runs) {
            if (r == null || r.closed() || WorkflowRun.STATE_PAUSED.equals(r.state) || WorkflowRun.STATE_FAILED.equals(r.state) || WorkflowRun.STATE_BLOCKED.equals(r.state)) continue;
            // B2：只清本工单自己在 craft_empty 阶段创建的队列条目（空 id/已不存在 → no-op），绝不误停用户自己的生产。
            if (r.tasks != null) for (WorkflowRun.Task ct : r.tasks) {
                if (ct != null && "craft_empty".equals(ct.phase)) discardCraftEntry(ct);
            }
            WorkflowRun.Task t = r.currentTask();
            Watcher w = watcherFor(r);
            if (t != null && "RUNNING".equals(t.state)) {
                blockRun(r, t, "用户急停：已停止当前动作（条件恢复后会再自动开单）", nowMs);
            } else if (t != null) {
                // QUEUED / PENDING 的当前任务：急停也要落 BLOCKED，不能留到下一 tick 继续开跑。
                blockRun(r, t, "用户急停：工单尚未开始，已暂停（条件恢复后会再自动开单）", nowMs);
            } else {
                // 极端情况：非终态工单却没有未完成任务（例如刚完成最后一步还没归档）→ 整单落 BLOCKED。
                r.state = WorkflowRun.STATE_BLOCKED;
                r.lastError = "用户急停：已停止自动化（条件恢复后会再自动开单）";
                r.updatedAt = nowMs;
                WorkflowRunStore.save(r);
            }
            if (w != null) {
                w.suspended = true;
                w.failStreak = 0;
                w.activeRunId = "";
                if (t == null) w.lastError = r.lastError == null ? "" : r.lastError;
            }
        }
        // 全部 watcher 挂起（含当前没有在制工单的），避免急停后立刻又自动开单；activeRunId 一律清空。
        for (Watcher w : watchers.values()) {
            if (w == null) continue;
            w.suspended = true;
            w.failStreak = 0;
            w.activeRunId = "";
        }
    }

    public JsonObject metaJson() {
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        JsonArray fields = new JsonArray();
        try {
            for (WorkflowMeta.Field f : WorkflowMeta.fields()) {
                JsonObject o = new JsonObject();
                o.addProperty("key", f.key);
                o.addProperty("label", f.label == null ? f.key : f.label);
                o.addProperty("unit", f.unit == null ? "" : f.unit);
                o.addProperty("type", f.type == null ? "number" : f.type);
                fields.add(o);
            }
        } catch (Throwable ignored) {
        }
        out.add("fields", fields);
        JsonArray ops = new JsonArray();
        try {
            for (WorkflowMeta.Op op : WorkflowMeta.ops()) {
                JsonObject o = new JsonObject();
                o.addProperty("op", op.op);
                o.addProperty("label", op.label == null ? op.op : op.label);
                ops.add(o);
            }
        } catch (Throwable ignored) {
        }
        out.add("ops", ops);
        JsonArray tasks = new JsonArray();
        try {
            for (WorkflowMeta.TaskDefMeta td : WorkflowMeta.tasks()) {
                JsonObject o = new JsonObject();
                o.addProperty("kind", td.kind);
                o.addProperty("label", td.label == null ? td.kind : td.label);
                JsonArray ps = new JsonArray();
                if (td.params != null) for (WorkflowMeta.Param p : td.params) {
                    if (p == null) continue;
                    JsonObject po = new JsonObject();
                    po.addProperty("key", p.key);
                    po.addProperty("label", p.label == null ? p.key : p.label);
                    po.addProperty("type", p.type == null ? "string" : p.type);
                    if (p.defaultValue != null) {
                        try {
                            if (p.defaultValue instanceof Number) po.addProperty("default", (Number) p.defaultValue);
                            else if (p.defaultValue instanceof Boolean) po.addProperty("default", (Boolean) p.defaultValue);
                            else po.addProperty("default", String.valueOf(p.defaultValue));
                        } catch (Throwable ignored) {
                        }
                    }
                    ps.add(po);
                }
                o.add("params", ps);
                tasks.add(o);
            }
        } catch (Throwable ignored) {
        }
        out.add("tasks", tasks);
        return out;
    }

    public JsonObject instancesJson(String workflowId) {
        ensureInit();
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        JsonArray ws = new JsonArray();
        for (Watcher w : watchers.values()) {
            if (workflowId != null && !workflowId.isEmpty() && !workflowId.equals(w.workflowId)) continue;
            JsonObject o = new JsonObject();
            o.addProperty("workflowId", w.workflowId);
            o.addProperty("targetName", w.targetName == null ? "" : w.targetName);
            o.addProperty("dim", w.dim);
            o.addProperty("x", w.x);
            o.addProperty("y", w.y);
            o.addProperty("z", w.z);
            WorkflowSpec sp = specs.get(w.workflowId);
            o.addProperty("state", sp != null && !sp.enabled ? "DISABLED" : (w.suspended ? "SUSPENDED" : "WATCHING"));
            o.addProperty("lastError", w.lastError == null ? "" : w.lastError);
            o.addProperty("lastCheckAt", w.lastCheckAtMs);
            o.addProperty("activeRunId", w.activeRunId == null ? "" : w.activeRunId);
            JsonObject fj = new JsonObject();
            if (w.lastFields != null) for (Map.Entry<String, Double> fe : w.lastFields.entrySet()) {
                if (fe.getValue() != null) fj.addProperty(fe.getKey(), fe.getValue());
            }
            o.add("fields", fj);
            ws.add(o);
        }
        out.add("watchers", ws);
        JsonArray rs = new JsonArray();
        for (int i = runs.size() - 1; i >= 0; i--) {
            WorkflowRun r = runs.get(i);
            if (r == null) continue;
            if (workflowId != null && !workflowId.isEmpty() && !workflowId.equals(r.workflowId)) continue;
            rs.add(runJson(r));
        }
        out.add("runs", rs);
        return out;
    }

    public JsonArray mesOrders() {
        ensureInit();
        JsonArray out = new JsonArray();
        for (WorkflowRun run : runs) {
            if (run.dim != loadedDim || !loadedWorldKey.equals(run.worldKey)) continue;
            JsonObject item = runJson(run);
            item.addProperty("source","WORKFLOW");
            item.addProperty("phase",run.archived() ? "ARCHIVED" : run.state);
            item.addProperty("archived",run.archived());
            item.addProperty("retryAt",run.recheckAt);
            item.addProperty("total",run.tasks.size());
            item.addProperty("done",run.tasks.stream().filter(t -> "DONE".equals(t.state) || "SKIPPED".equals(t.state)).count());
            item.add("events",new com.google.gson.Gson().toJsonTree(run.history));
            out.add(item);
        }
        return out;
    }

    private void resetRun(WorkflowRun r, boolean manualRetry) {
        for (WorkflowRun.Task t : r.tasks) {
            if ("DONE".equals(t.state) || "SKIPPED".equals(t.state)) continue;
            if ("craft_empty".equals(t.phase)) discardCraftEntry(t);
            t.state = "QUEUED";
            t.phase = "";
            t.craftAttempts = 0;
            if (manualRetry) t.retries = 0;
            t.detail = "";
        }
        r.state = WorkflowRun.STATE_QUEUED;
        r.lastError = "";
        r.recheckAt = 0;
        r.updatedAt = System.currentTimeMillis();
        WorkflowRunStore.save(r);
    }

    public JsonObject control(String id, String action) {
        ensureInit();
        WorkflowRun r = findRun(id);
        JsonObject out = new JsonObject();
        out.addProperty("ok",false);
        if (r == null || r.dim != loadedDim || !loadedWorldKey.equals(r.worldKey)) {
            out.addProperty("error","当前世界无此工单");
            return out;
        }
        if (r.archived() && !"delete".equals(action)) {
            out.addProperty("error","旧版终态只读");
            return out;
        }
        if ("cancel".equals(action)) return cancelRun(id);
        if ("delete".equals(action) && r.closed()) {
            WorkflowRunStore.delete(id);
            runs.remove(r);
        } else if ("pause".equals(action) && ("QUEUED".equals(r.state) || "RUNNING".equals(r.state))) {
            WorkflowRun.Task t = r.currentTask();
            if (t != null && "RUNNING".equals(t.state)) {
                if ("craft_empty".equals(t.phase)) discardCraftEntry(t);
                else TaskManager.get().stopWorkflowDirectActions();
                t.state = "QUEUED";
            }
            r.state = WorkflowRun.STATE_PAUSED;
            r.updatedAt = System.currentTimeMillis();
            WorkflowRunStore.save(r);
        } else if (("resume".equals(action) && "PAUSED".equals(r.state)) ||
                   ("retry".equals(action) && ("FAILED".equals(r.state) || "BLOCKED".equals(r.state)))) {
            resetRun(r, "retry".equals(action));
        } else {
            out.addProperty("error","当前工单状态不允许此操作");
            return out;
        }
        out.addProperty("ok",true);
        return out;
    }

    private static JsonObject runJson(WorkflowRun r) {
        JsonObject o = new JsonObject();
        o.addProperty("id", r.id);
        o.addProperty("workflowId", r.workflowId);
        o.addProperty("workflowName", r.workflowName == null ? "" : r.workflowName);
        o.addProperty("title", r.title());
        o.addProperty("state", r.state == null ? "QUEUED" : r.state);
        o.addProperty("dim", r.dim);
        o.addProperty("x", r.x);
        o.addProperty("y", r.y);
        o.addProperty("z", r.z);
        o.addProperty("targetName", r.targetName == null ? "" : r.targetName);
        o.addProperty("lastError", r.lastError == null ? "" : r.lastError);
        o.addProperty("createdAt", r.createdAt);
        o.addProperty("updatedAt", r.updatedAt);
        JsonArray ts = new JsonArray();
        if (r.tasks != null) for (WorkflowRun.Task t : r.tasks) {
            if (t == null) continue;
            JsonObject to = new JsonObject();
            to.addProperty("id", t.id);
            to.addProperty("kind", t.kind == null ? "" : t.kind);
            to.addProperty("title", t.title == null ? "" : t.title);
            to.addProperty("state", t.state == null ? "" : t.state);
            to.addProperty("detail", t.detail == null ? "" : t.detail);
            to.addProperty("progressDone", t.progressDone);
            to.addProperty("progressTotal", t.progressTotal);
            to.addProperty("progressUnit", t.progressUnit == null ? "" : t.progressUnit);
            ts.add(to);
        }
        o.add("tasks", ts);
        return o;
    }

    /** 当前内存里的 run 列表（给 WorkflowRunSource 快照用），新→旧。 */
    public List<WorkflowRun> snapshotRuns() {
        List<WorkflowRun> out = new ArrayList<>(runs);
        out.sort((a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        return out;
    }
}
