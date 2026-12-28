package com.gtnhrts.production.execution;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.scheduling.DecisionTrace;
import com.gtnhrts.production.scheduling.DispatchIntent;
import com.gtnhrts.production.scheduling.IJobScheduler;
import com.gtnhrts.production.scheduling.SchedulingSnapshot;
import com.gtnhrts.production.scheduling.SupplyBatchPlanner;
import com.gtnhrts.production.scheduling.constraint.ConstraintSpacePlanner;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 本地 OR-Tools CP-SAT 异步桥接调度器（{@link IJobScheduler} 实现）。
 *
 * <p>设计目标：
 * <ol>
 *   <li><b>绝不阻塞 Minecraft 客户端主线程（50ms/tick）</b>：仅在整单开始或执行出现状态偏离时，
 *       于后台守护线程向本机 {@code 127.0.0.1:25576/solve} 发起一次 CP-SAT 整单求解，
 *       求解期间返回短暂 {@link DispatchIntent.WaitIdle}，求得完整动作序列后直接按序在 0.01ms 内步进派发；</li>
 *   <li><b>安全兜底</b>：若本机未启动 {@code ortools_server.py}、连接失败或超时，进入 5 秒冷却并自动平滑回退至
 *       纯 Java {@link ConstraintSpacePlanner}，绝不影响正常游戏与下单执行。</li>
 * </ol>
 */
public final class OrToolsJobScheduler implements IJobScheduler {
    private static final Gson GSON = new Gson();
    private static final long UNAVAILABLE_COOLDOWN_MS = 5000L;
    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 350;
    private static final int DEFAULT_READ_TIMEOUT_MS = 2500;

    private static final ExecutorService SOLVER_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "GTNH-RTS-OrTools-Bridge");
        t.setDaemon(true);
        return t;
    });

    record PlannedOp(
            String type,
            int stageIndex,
            BlockPos3 chestPos,
            Map<ItemKey, Integer> items,
            boolean prepareAhead
    ) {}

    private final String serverUrl;
    private final IJobScheduler fallback;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final boolean synchronousForTest;

    private final AtomicBoolean solving = new AtomicBoolean(false);
    private volatile Deque<PlannedOp> cachedOps = new ArrayDeque<>();
    private volatile ProductionPlan cachedPlanRef;
    private volatile long serverUnavailableUntilMs = 0L;
    private volatile boolean warnedUnavailable = false;
    private volatile int consecutiveDeviations = 0;

    public OrToolsJobScheduler() {
        this(RtsConfig.orToolsServerUrl, new ConstraintSpacePlanner(),
                DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS, false);
    }

    /** 供单元测试注入本地模拟服务器地址与同步/异步模式的构造函数。 */
    public OrToolsJobScheduler(String serverUrl,
                               IJobScheduler fallback,
                               int connectTimeoutMs,
                               int readTimeoutMs,
                               boolean synchronousForTest) {
        this.serverUrl = (serverUrl == null || serverUrl.trim().isEmpty())
                ? RtsConfig.DEFAULT_ORTOOLS_SERVER_URL : serverUrl.trim();
        this.fallback = Objects.requireNonNull(fallback, "fallback");
        this.connectTimeoutMs = Math.max(50, connectTimeoutMs);
        this.readTimeoutMs = Math.max(100, readTimeoutMs);
        this.synchronousForTest = synchronousForTest;
    }

    @Override
    public DispatchIntent decide(SchedulingSnapshot snapshot) {
        if (snapshot == null || snapshot.plan() == null) {
            return fallback.decide(snapshot);
        }

        // 1. 必须立即释放输出或 64 槽预掏空的机器直接响应，不走网络等待
        for (SchedulingSnapshot.RunningMachineView r : snapshot.runningMachines()) {
            if (r.readyForVisit() && r.prioritizeOutputRelease()) {
                boolean preEmpty = r.willSaturateOutputSlot() && !r.complete();
                String rule = preEmpty ? "PRE_EMPTY_OUTPUT" : "RELEASE_OUTPUT";
                DecisionTrace trace = DecisionTrace.simple(r.stageIndex(), rule);
                return new DispatchIntent.VisitMachine(
                        r.stageIndex(), r.station(),
                        preEmpty ? DispatchIntent.VisitMode.PRE_EMPTY : DispatchIntent.VisitMode.COLLECT,
                        null, trace);
            }
        }

        // 2. GTNH 特殊边缘状态（空流体单元自举、粘性多箱锁定、匠魂炉补投）直接由本地调度器处理
        if (shouldDelegateEdgeCase(snapshot)) {
            return fallback.decide(snapshot);
        }

        // 3. 若本地服务处于断联冷却期，零延迟回退至兜底调度器
        long nowMs = System.currentTimeMillis();
        if (nowMs < serverUnavailableUntilMs) {
            return fallback.decide(snapshot);
        }

        if (cachedPlanRef != snapshot.plan()) {
            cachedPlanRef = snapshot.plan();
            cachedOps = new ArrayDeque<>();
            consecutiveDeviations = 0;
        }

        // 4. 尝试从已缓存的 OR-Tools 最优序列中取出下一步合法动作
        DispatchIntent fromCache = pollNextExecutableIntent(snapshot);
        if (fromCache != null) {
            consecutiveDeviations = 0;
            return fromCache;
        }

        // 5. 需要求解或重规划
        if (synchronousForTest) {
            solveAndCache(snapshot);
            if (System.currentTimeMillis() < serverUnavailableUntilMs) {
                return fallback.decide(snapshot);
            }
            DispatchIntent fresh = pollNextExecutableIntent(snapshot);
            return fresh != null ? fresh : fallback.decide(snapshot);
        }

        if (solving.compareAndSet(false, true)) {
            String payloadJson = buildRequestJson(snapshot);
            ProductionPlan targetPlan = snapshot.plan();
            SOLVER_EXECUTOR.execute(() -> {
                try {
                    List<PlannedOp> ops = requestSolve(payloadJson);
                    if (cachedPlanRef == targetPlan && ops != null) {
                        cachedOps = new ArrayDeque<>(ops);
                        warnedUnavailable = false;
                        serverUnavailableUntilMs = 0L;
                    }
                } catch (Exception ex) {
                    markServerUnavailable(ex);
                } finally {
                    solving.set(false);
                }
            });
        }

        // 后台求解进行中（通常 50~150ms = 1~3 tick）：返回短暂 WaitIdle，保证主线程 0 卡顿
        BlockPos3 standby = SupplyBatchPlanner.findNearestRunningMachinePos(
                snapshot.runningMachines(), snapshot.playerFeet());
        return new DispatchIntent.WaitIdle(
                snapshot.jobTick() + 2L, standby, "ORTOOLS_SOLVING",
                DecisionTrace.builder().build("ORTOOLS_SOLVING"));
    }

    private void solveAndCache(SchedulingSnapshot snapshot) {
        try {
            List<PlannedOp> ops = requestSolve(buildRequestJson(snapshot));
            if (ops != null) {
                cachedOps = new ArrayDeque<>(ops);
                warnedUnavailable = false;
                serverUnavailableUntilMs = 0L;
            }
        } catch (Exception ex) {
            markServerUnavailable(ex);
        }
    }

    private void markServerUnavailable(Exception ex) {
        serverUnavailableUntilMs = System.currentTimeMillis() + UNAVAILABLE_COOLDOWN_MS;
        cachedOps = new ArrayDeque<>();
        if (!warnedUnavailable) {
            warnedUnavailable = true;
            GtnhRtsMod.LOG.warn("[OrTools] 本地求解服务不可达（{}），已自动回退至约束规划器：{}",
                    "local", ex.getMessage());
        }
    }

    /** 清理已完成步骤，并尝试从缓存计划头部取出可立即执行或需等待机器到期的工单。 */
    private DispatchIntent pollNextExecutableIntent(SchedulingSnapshot snapshot) {
        Deque<PlannedOp> queue = cachedOps;
        if (queue == null || queue.isEmpty()) return null;

        Set<Integer> runningSet = new HashSet<>();
        Map<Integer, SchedulingSnapshot.RunningMachineView> runningById = new LinkedHashMap<>();
        for (SchedulingSnapshot.RunningMachineView r : snapshot.runningMachines()) {
            runningSet.add(r.stageIndex());
            runningById.put(r.stageIndex(), r);
        }
        Map<Integer, SchedulingSnapshot.PendingStageView> pendingById = new LinkedHashMap<>();
        for (SchedulingSnapshot.PendingStageView p : snapshot.pendingStages()) {
            pendingById.put(p.stageIndex(), p);
        }

        // 裁剪已经完成或已经开跑的旧步骤（使用权威已完成集，绝不把临时 NO_STATION 的未开工工序误裁为已完成）
        Set<Integer> completedSet = snapshot.resolveCompletedStages();
        while (!queue.isEmpty()) {
            PlannedOp head = queue.peekFirst();
            int sid = head.stageIndex();
            boolean stageDone = sid >= 0 && completedSet.contains(sid);
            if (stageDone) {
                queue.pollFirst();
                continue;
            }
            if ("LOAD".equals(head.type()) && runningSet.contains(sid)) {
                queue.pollFirst();
                continue;
            }
            if ("FETCH".equals(head.type()) && isFetchAlreadySatisfied(snapshot, head)) {
                queue.pollFirst();
                continue;
            }
            break;
        }

        if (queue.isEmpty()) return null;

        // 先尝试按顺序找到第一个“此刻立即可执行”的动作（若队头在等某台机器完工，看看后面有没有并行可先做的动作）
        PlannedOp waitingCollectHead = null;
        for (PlannedOp op : queue) {
            DispatchIntent immediate = tryBuildImmediateIntent(op, snapshot, runningById, pendingById);
            if (immediate != null) {
                return immediate;
            }
            if (waitingCollectHead == null && ("COLLECT".equals(op.type()) || "PRE_EMPTY".equals(op.type()))
                    && runningById.containsKey(op.stageIndex())) {
                waitingCollectHead = op;
            }
            // 若队头是本该就绪但当前状态不合法的动作（例如前置或站点偏离），停止向后乱跳
            if (waitingCollectHead == null) break;
        }

        if (waitingCollectHead != null) {
            SchedulingSnapshot.RunningMachineView run = runningById.get(waitingCollectHead.stageIndex());
            if (run != null) {
                long wake = Math.max(snapshot.jobTick() + 1L, run.nextCheckTick());
                return new DispatchIntent.WaitIdle(
                        wake, run.collectPos(), "ORTOOLS_WAIT_MACHINE",
                        DecisionTrace.builder().build("ORTOOLS_WAIT_MACHINE"));
            }
        }

        // 计划与现场状态发生偏离：清空缓存触发重算；连续偏离过多则交给本地兜底
        cachedOps = new ArrayDeque<>();
        consecutiveDeviations++;
        if (consecutiveDeviations >= 3) {
            return fallback.decide(snapshot);
        }
        return null;
    }

    private DispatchIntent tryBuildImmediateIntent(PlannedOp op,
                                                   SchedulingSnapshot snapshot,
                                                   Map<Integer, SchedulingSnapshot.RunningMachineView> runningById,
                                                   Map<Integer, SchedulingSnapshot.PendingStageView> pendingById) {
        int sid = op.stageIndex();
        switch (op.type()) {
            case "COLLECT", "PRE_EMPTY" -> {
                SchedulingSnapshot.RunningMachineView run = runningById.get(sid);
                if (run == null || !run.readyForVisit()) return null;
                boolean preEmpty = "PRE_EMPTY".equals(op.type()) || (run.willSaturateOutputSlot() && !run.complete());
                String rule = preEmpty ? "PRE_EMPTY_OUTPUT" : "ORTOOLS_COLLECT";
                return new DispatchIntent.VisitMachine(
                        sid, run.station(),
                        preEmpty ? DispatchIntent.VisitMode.PRE_EMPTY : DispatchIntent.VisitMode.COLLECT,
                        null, DecisionTrace.simple(sid, rule));
            }
            case "LOAD" -> {
                SchedulingSnapshot.PendingStageView pv = pendingById.get(sid);
                if (pv == null || !pv.dependenciesComplete() || pv.blockedByPowerOrTool()
                        || !pv.inputsPhysicallyAvailable()) return null;
                if (pv.stage().station != null && pv.freeStation() == null) return null;
                if (snapshot.pauseNewDispatches() || snapshot.runningMachineCount() >= snapshot.maxConcurrentMachines()) {
                    return null;
                }
                WorldStation ws = pv.freeStation() != null ? pv.freeStation() : pv.stage().station;
                return new DispatchIntent.VisitMachine(
                        sid, ws, DispatchIntent.VisitMode.LOAD, null, DecisionTrace.simple(sid, "ORTOOLS_LOAD"));
            }
            case "CRAFT" -> {
                SchedulingSnapshot.PendingStageView pv = pendingById.get(sid);
                if (pv == null || !pv.dependenciesComplete() || pv.blockedByPowerOrTool()
                        || !pv.inputsPhysicallyAvailable() || snapshot.pauseNewDispatches()) return null;
                if (pv.stage().station != null && pv.freeStation() == null) return null;
                WorldStation ws = pv.freeStation() != null ? pv.freeStation() : pv.stage().station;
                boolean reuse = snapshot.openCraftingStationPos() != null
                        && ((ws != null && snapshot.openCraftingStationPos().equals(ws.pos))
                                || pv.openCraftingGridCandidate());
                String rule = reuse ? "REUSE_OPEN_GRID" : "ORTOOLS_CRAFT";
                return new DispatchIntent.CraftStage(
                        sid, ws, reuse, null, DecisionTrace.simple(sid, rule));
            }
            case "DEPOSIT" -> {
                BlockPos3 chest = snapshot.depositChestPos();
                if (chest == null || snapshot.depositableBagSlots() <= 0 || snapshot.pauseNewDispatches()
                        || op.chestPos() != null && !chest.equals(op.chestPos())) return null;
                int targetFree = Math.min(12, snapshot.freeBagSlots() + snapshot.depositableBagSlots());
                if (snapshot.freeBagSlots() >= targetFree) return null;
                return new DispatchIntent.DepositBag(
                        chest, Set.of(), targetFree, DispatchIntent.DepositMode.OVERFLOW,
                        DecisionTrace.simple(-1, "ORTOOLS_DEPOSIT"));
            }
            case "FETCH" -> {
                if (snapshot.pauseNewDispatches() || op.prepareAhead() && !snapshot.allowPrepareAhead()) return null;
                if (!op.prepareAhead()) {
                    var pending = pendingById.get(sid);
                    if (pending == null || !pending.dependenciesComplete() || pending.blockedByPowerOrTool()
                            || !pending.inputsPhysicallyAvailable()
                            || pending.stage().station != null && pending.freeStation() == null
                            || !pending.stage().recipe.isCraftingRecipe()
                            && snapshot.runningMachineCount() >= snapshot.maxConcurrentMachines()) return null;
                }
                if (op.chestPos() != null && !op.items().isEmpty()
                        && snapshot.storageSnapshots().containsKey(op.chestPos())) {
                    BlockPos3 hint = op.prepareAhead()
                            ? SupplyBatchPlanner.findSoonestFinishingMachinePos(snapshot.runningMachines())
                            : null;
                    String rule = op.prepareAhead() ? "ORTOOLS_PREPARE_AHEAD" : "ORTOOLS_FETCH";
                    return new DispatchIntent.FetchSupplies(
                            op.chestPos(), op.items(), sid, op.prepareAhead(), hint, DecisionTrace.simple(sid, rule));
                }
                // 运行期快速快照未展开每箱明细时，直接把非提前备料取货转化为该工序启动（由执行层自动开箱取齐）
                if (!op.prepareAhead() && sid >= 0 && pendingById.containsKey(sid)) {
                    SchedulingSnapshot.PendingStageView pv = pendingById.get(sid);
                    if (pv.dependenciesComplete() && !pv.blockedByPowerOrTool() && pv.inputsPhysicallyAvailable()
                            && (pv.stage().station == null || pv.freeStation() != null)
                            && (pv.stage().recipe.isCraftingRecipe()
                                || snapshot.runningMachineCount() < snapshot.maxConcurrentMachines())) {
                        WorldStation ws = pv.freeStation() != null ? pv.freeStation() : pv.stage().station;
                        if (pv.stage().recipe.isCraftingRecipe()) {
                            return new DispatchIntent.CraftStage(
                                    sid, ws, false, null, DecisionTrace.simple(sid, "ORTOOLS_CRAFT"));
                        }
                        return new DispatchIntent.VisitMachine(
                                sid, ws, DispatchIntent.VisitMode.LOAD, null, DecisionTrace.simple(sid, "ORTOOLS_LOAD"));
                    }
                }
                return null;
            }
            default -> {
                return null;
            }
        }
    }

    private static boolean isFetchAlreadySatisfied(SchedulingSnapshot snapshot, PlannedOp op) {
        if (op.items().isEmpty()) return true;
        if (snapshot.playerStock().isEmpty()) return false;
        for (Map.Entry<ItemKey, Integer> e : op.items().entrySet()) {
            int have = 0;
            for (Map.Entry<ItemKey, Integer> bag : snapshot.playerStock().entrySet()) {
                if (bag.getKey().matches(e.getKey())) have += bag.getValue();
            }
            if (have < e.getValue()) return false;
        }
        return true;
    }

    private static boolean shouldDelegateEdgeCase(SchedulingSnapshot snapshot) {
        if (snapshot.cellBootstrapPending()) return true;
        if (snapshot.stickyFetchStageIndex() >= 0) return true;
        if (snapshot.readySmelteryTopUpStageIndex() >= 0) return true;
        return false;
    }

    /** 将只读 {@link SchedulingSnapshot} 序列化为发往本机 OR-Tools 服务的轻量 JSON。 */
    static String buildRequestJson(SchedulingSnapshot snapshot) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("jobTick", snapshot.jobTick());
        root.put("freeBagSlots", snapshot.freeBagSlots());
        root.put("maxConcurrentMachines", snapshot.maxConcurrentMachines());
        if (snapshot.playerFeet() != null) {
            root.put("playerPos", new int[]{snapshot.playerFeet().x, snapshot.playerFeet().y, snapshot.playerFeet().z});
        }
        if (snapshot.openCraftingStationPos() != null) {
            BlockPos3 p = snapshot.openCraftingStationPos();
            root.put("openCraftingStationPos", new int[]{p.x, p.y, p.z});
        }
        if (snapshot.depositChestPos() != null && snapshot.depositableBagSlots() > 0) {
            BlockPos3 p = snapshot.depositChestPos();
            root.put("depositChestPos", new int[]{p.x, p.y, p.z});
            root.put("depositableBagSlots", snapshot.depositableBagSlots());
        }

        List<Map<String, Object>> runningList = new ArrayList<>();
        for (SchedulingSnapshot.RunningMachineView r : snapshot.runningMachines()) {
            Map<String, Object> rm = new LinkedHashMap<>();
            rm.put("stageIndex", r.stageIndex());
            if (r.collectPos() != null) {
                rm.put("stationPos", new int[]{r.collectPos().x, r.collectPos().y, r.collectPos().z});
            }
            rm.put("readyTick", r.readyForVisit() ? snapshot.jobTick() : r.nextCheckTick());
            rm.put("willSaturateOutputSlot", r.willSaturateOutputSlot());
            rm.put("collectedOutput", r.collectedOutput());
            runningList.add(rm);
        }
        List<Integer> completed = new ArrayList<>(snapshot.resolveCompletedStages());
        List<Map<String, Object>> stages = new ArrayList<>();
        for (ProductionPlan.PlannedStage s : snapshot.plan().stages) {
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("stageIndex", s.stageIndex);
            sm.put("kind", s.recipe.kind.name());
            sm.put("machineId", s.recipe.machineId);
            sm.put("runsIndependently", s.runsIndependently());
            sm.put("batches", s.batches);
            sm.put("expectedOutput", s.expectedOutputCount);
            sm.put("primaryOutput", s.recipe.primaryOutput != null ? s.recipe.primaryOutput.canonicalKey() : "");
            sm.put("primaryOutputCount", s.recipe.primaryOutputCount);
            WorldStation ws = s.station;
            for (SchedulingSnapshot.PendingStageView pv : snapshot.pendingStages()) {
                if (pv.stageIndex() == s.stageIndex && pv.freeStation() != null) {
                    ws = pv.freeStation();
                    break;
                }
            }
            if (ws != null) {
                sm.put("stationType", ws.type.name());
                if (ws.pos != null) {
                    sm.put("stationPos", new int[]{ws.pos.x, ws.pos.y, ws.pos.z});
                }
                sm.put("singleblockCap64", ws.type == StationType.GT_SINGLEBLOCK);
                sm.put("durationTicks", WorldStation.estimateDurationTicksOn(ws, s.recipe, s.batches));
            } else {
                sm.put("stationType", "INV");
                sm.put("singleblockCap64", false);
                sm.put("durationTicks", s.estimatedDurationTicks());
            }
            sm.put("dependsOn", new ArrayList<>(s.dependsOn));
            Map<String, Integer> inputs = new LinkedHashMap<>();
            s.consumedInputs.forEach((k, v) -> {
                if (k != null && v != null && v > 0) inputs.put(k.canonicalKey(), v);
            });
            sm.put("inputs", inputs);
            List<String> tools = new ArrayList<>();
            for (ItemKey t : s.requiredTools) {
                if (t != null) tools.add(t.canonicalKey());
            }
            sm.put("tools", tools);
            stages.add(sm);
        }
        root.put("completed", completed);
        root.put("running", runningList);
        root.put("stages", stages);

        Map<String, Integer> bag = new LinkedHashMap<>();
        snapshot.playerStock().forEach((k, v) -> {
            if (k != null && v != null && v > 0) bag.put(k.canonicalKey(), v);
        });
        root.put("bagStock", bag);

        List<Map<String, Object>> chests = new ArrayList<>();
        snapshot.storageSnapshots().forEach((pos, stock) -> {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("pos", new int[]{pos.x, pos.y, pos.z});
            Map<String, Integer> items = new LinkedHashMap<>();
            stock.forEach((k, v) -> {
                if (k != null && v != null && v > 0) items.put(k.canonicalKey(), v);
            });
            cm.put("items", items);
            chests.add(cm);
        });
        root.put("chests", chests);
        return GSON.toJson(root);
    }

    static URL localEndpoint(String value) throws java.net.MalformedURLException {
        URL endpoint = new URL(value);
        String host = endpoint.getHost();
        if (!"http".equals(endpoint.getProtocol()) || endpoint.getUserInfo() != null
                || !("127.0.0.1".equals(host) || "[::1]".equals(host) || "localhost".equalsIgnoreCase(host))) {
            throw new java.net.MalformedURLException("Expected a local HTTP solver");
        }
        return endpoint;
    }

    private List<PlannedOp> requestSolve(String payloadJson) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) localEndpoint(serverUrl).openConnection(java.net.Proxy.NO_PROXY);
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            byte[] body = payloadJson.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body);
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code);
            }
            byte[] respBytes;
            try (InputStream is = conn.getInputStream(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) >= 0) bos.write(buf, 0, n);
                respBytes = bos.toByteArray();
            }
            return parseResponse(new String(respBytes, StandardCharsets.UTF_8));
        } finally {
            conn.disconnect();
        }
    }

    static List<PlannedOp> parseResponse(String json) {
        JsonObject root = new JsonParser().parse(json).getAsJsonObject();
        JsonArray arr = root.getAsJsonArray("actions");
        // In async mode an empty queue requests another solve on every decision.
        // Send unusable responses through the same cooldown as a failed request.
        if (arr == null || arr.size() == 0) throw new IllegalStateException("Solver returned no actions");
        List<PlannedOp> out = new ArrayList<>(arr.size());
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            String type = obj.has("type") ? obj.get("type").getAsString() : "";
            int stageIndex = obj.has("stageIndex") ? obj.get("stageIndex").getAsInt() : -1;
            boolean prepareAhead = obj.has("prepareAhead") && obj.get("prepareAhead").getAsBoolean();
            BlockPos3 chestPos = null;
            if (obj.has("chestPos") && obj.get("chestPos").isJsonArray()) {
                JsonArray p = obj.getAsJsonArray("chestPos");
                if (p.size() >= 3) {
                    chestPos = new BlockPos3(p.get(0).getAsInt(), p.get(1).getAsInt(), p.get(2).getAsInt());
                }
            }
            Map<ItemKey, Integer> items = new LinkedHashMap<>();
            if (obj.has("items") && obj.get("items").isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : obj.getAsJsonObject("items").entrySet()) {
                    ItemKey key = parseCanonicalKey(e.getKey());
                    int qty = e.getValue().getAsInt();
                    if (key != null && qty > 0) items.put(key, qty);
                }
            }
            out.add(new PlannedOp(type, stageIndex, chestPos, items, prepareAhead));
        }
        if (out.isEmpty()) throw new IllegalStateException("Solver returned no usable actions");
        return out;
    }

    private static ItemKey parseCanonicalKey(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        int at = raw.lastIndexOf('@');
        if (at > 0) {
            try {
                int meta = Integer.parseInt(raw.substring(at + 1));
                String reg = raw.substring(0, at);
                return ItemKey.of(reg, meta, reg);
            } catch (NumberFormatException ignored) {}
        }
        return ItemKey.of(raw);
    }
}
