package com.rtsforeman.legacy.compat;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.ProductionQueue;
import cpw.mods.fml.common.Loader;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 与 {@code gtnhplanner}（GTNH Planner 0.2.0-beta.3+）的软兼容反射桥接层。
 *
 * <p>在零编译期依赖的前提下，通过受保护反射读取玩家设计的产线（流程图、配平后的机器数量、精确的 GregTech
 * 各电压等级 {@link ItemStack}、编程电路编号以及 2D 流程图节点坐标），同时提供给 RTS 建造器的虚影投影工作流
 * 与自动合成生产队列使用。</p>
 */
public final class GtnhPlannerCompat {
    private static final long PLAN_NAMES_CACHE_TTL_MS = 2000L;
    private static final long LINE_SNAPSHOT_CACHE_TTL_MS = 2500L;

    private static volatile Boolean loadedOverride;
    private static volatile boolean reflectInit;
    private static Class<?> clsPlan;
    private static Method mPlanLoaded;
    private static Method mPlanGetInstance;
    private static Class<?> clsPlanApi;
    private static Method mPlanApiGetActiveGraph;
    private static Class<?> clsPlanSnapshot;
    private static Method mPlanSnapshotLatest;
    private static Method mCardModelOf;
    private static Object dummyWiredProxy;
    private static final Map<String, Method> NO_ARG_METHOD_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Field> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final Object MISSING_MEMBER = new Object();
    private static final Map<String, Object> MISSING_CACHE = new ConcurrentHashMap<>();

    private static volatile List<String> cachedPlanNames;
    private static volatile long cachedPlanNamesAtMs;
    private static volatile String cachedLangCode = "";
    private static final Map<Integer, CachedLineEntry> CACHED_LINES = new ConcurrentHashMap<>();

    private static final class CachedLineEntry {
        final int graphIdentity;
        final String planName;
        final int nodeCount;
        final int edgeCount;
        final long cachedAtMs;
        final PlannerLineSnapshot snapshot;

        CachedLineEntry(int graphIdentity, String planName, int nodeCount, int edgeCount,
                        long cachedAtMs, PlannerLineSnapshot snapshot) {
            this.graphIdentity = graphIdentity;
            this.planName = planName;
            this.nodeCount = nodeCount;
            this.edgeCount = edgeCount;
            this.cachedAtMs = cachedAtMs;
            this.snapshot = snapshot;
        }
    }

    private GtnhPlannerCompat() {}

    /** 清除已缓存的方案名称与配平产线快照（在切换世界或手动点击刷新时调用）。 */
    public static void invalidateCache() {
        cachedPlanNames = null;
        cachedPlanNamesAtMs = 0L;
        cachedLangCode = "";
        CACHED_LINES.clear();
    }

    /**
     * 在 Minecraft 客户端主线程上预热反射句柄并读取一次当前激活的 GTNH Planner 流程图。
     * 切勿在非客户端线程调用，因为 GTNH Planner 内存中的流程图归客户端主线程所有。
     */
    public static int warmUpOnClientThread() {
        if (!isLoaded()) return 0;
        ensureReflectInit();
        List<String> names = listPlanNames();
        if (!names.isEmpty()) {
            readProductionLine(-1);
        }
        return names.size();
    }

    private static void ensureReflectInit() {
        if (reflectInit) return;
        reflectInit = true;
        try {
            clsPlan = Class.forName("com.gtnhplanner.data.flowchart.Plan");
            try {
                mPlanLoaded = clsPlan.getMethod("loaded");
            } catch (NoSuchMethodException ignored) {}
            try {
                mPlanGetInstance = clsPlan.getMethod("getInstance");
            } catch (NoSuchMethodException ignored) {}
        } catch (Throwable ignored) {}
        try {
            clsPlanApi = Class.forName("com.gtnhplanner.api.PlanAPI");
            mPlanApiGetActiveGraph = clsPlanApi.getMethod("getActiveGraph");
        } catch (Throwable ignored) {}
        try {
            clsPlanSnapshot = Class.forName("com.gtnhplanner.ui.world.PlanSnapshot");
            mPlanSnapshotLatest = clsPlanSnapshot.getMethod("latest");
        } catch (Throwable ignored) {}
        try {
            Class<?> nodeCls = Class.forName("com.gtnhplanner.data.flowchart.Node");
            Class<?> balanceCls = Class.forName("com.gtnhplanner.data.flowchart.balancer.Balancer$NodeBalance");
            Class<?> wiredCls = Class.forName("com.gtnhplanner.ui.card.CardModel$Wired");
            Class<?> cardModelCls = Class.forName("com.gtnhplanner.ui.card.CardModel");
            mCardModelOf = cardModelCls.getMethod("of", nodeCls, balanceCls, wiredCls);
            dummyWiredProxy = Proxy.newProxyInstance(
                    wiredCls.getClassLoader(),
                    new Class<?>[]{ wiredCls },
                    (proxy, method, args) -> Boolean.FALSE);
        } catch (Throwable ignored) {}
    }

    public static boolean isLoaded() {
        if (loadedOverride != null) return loadedOverride;
        try {
            return Loader.isModLoaded("gtnhplanner");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 表示从 GTNH Planner 流程图节点（或聚合分组）中提取出的单条机器记录。 */
    public static final class PlannedMachine {
        public final ItemKey itemKey;
        public final ItemStack machineStack;
        public final String displayName;
        public final String tier;
        public final int requiredCount;
        public final boolean multiblock;
        public final int circuitNumber;
        public final int layoutX;
        public final int layoutY;

        public PlannedMachine(ItemKey itemKey, ItemStack machineStack, String displayName,
                              String tier, int requiredCount, boolean multiblock,
                              int circuitNumber, int layoutX, int layoutY) {
            this.itemKey = itemKey;
            this.machineStack = machineStack != null ? copySingle(machineStack) : null;
            this.displayName = displayName != null ? displayName : (itemKey != null ? itemKey.displayName : "");
            this.tier = tier != null ? tier : "";
            this.requiredCount = Math.max(1, requiredCount);
            this.multiblock = multiblock;
            this.circuitNumber = circuitNumber;
            this.layoutX = layoutX;
            this.layoutY = layoutY;
        }

        private static ItemStack copySingle(ItemStack st) {
            ItemStack copy = st.copy();
            copy.stackSize = 1;
            return copy;
        }
    }

    /** 单条 GTNH Planner 产线的完整快照，用于在 RTS 建造器中选取机器。 */
    public static final class PlannerLineSnapshot {
        public final int graphIndex;
        public final String planName;
        /** 按 ItemKey 去重（并累加 requiredCount）后的机器列表，用于按单台机器拣选。 */
        public final List<PlannedMachine> aggregatedMachines;
        public final int totalMachineCount;

        public PlannerLineSnapshot(int graphIndex, String planName,
                                   List<PlannedMachine> aggregatedMachines) {
            this.graphIndex = graphIndex;
            this.planName = (planName == null || planName.trim().isEmpty()) ? ("Plan #" + (graphIndex + 1)) : planName;
            this.aggregatedMachines = Collections.unmodifiableList(new ArrayList<>(aggregatedMachines));
            int total = 0;
            for (PlannedMachine m : aggregatedMachines) {
                total += m.requiredCount;
            }
            this.totalMachineCount = total;
        }

        public boolean isEmpty() {
            return aggregatedMachines.isEmpty();
        }
    }

    /** 列出当前在 GTNH Planner 中打开的所有流程图/标签页名称（带短 TTL 缓存）。 */
    public static List<String> listPlanNames() {
        if (!isLoaded()) return Collections.emptyList();
        String lang = RtsI18n.activeLanguageCode();
        if (!lang.equals(cachedLangCode)) {
            invalidateCache();
            cachedLangCode = lang;
        }
        long now = System.currentTimeMillis();
        if (cachedPlanNames != null && (now - cachedPlanNamesAtMs) < PLAN_NAMES_CACHE_TTL_MS) {
            return cachedPlanNames;
        }
        try {
            Object plan = getPlanInstance();
            if (plan == null) return Collections.emptyList();
            List<?> graphs = (List<?>) invokeNoArg(plan, "getGraphs");
            if (graphs == null || graphs.isEmpty()) {
                cachedPlanNames = Collections.emptyList();
                cachedPlanNamesAtMs = now;
                return cachedPlanNames;
            }
            List<String> names = new ArrayList<>(graphs.size());
            for (int i = 0; i < graphs.size(); i++) {
                Object g = graphs.get(i);
                String name = g != null ? (String) invokeNoArg(g, "getName") : null;
                names.add((name == null || name.trim().isEmpty())
                        ? (RtsI18n.zhEn("产线 #", "Line #") + (i + 1)) : name);
            }
            cachedPlanNames = Collections.unmodifiableList(names);
            cachedPlanNamesAtMs = now;
            return cachedPlanNames;
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    /** 返回 GTNH Planner 中当前激活的方案索引；若不可用则返回 0。 */
    public static int getActivePlanIndex() {
        if (!isLoaded()) return 0;
        try {
            Object plan = getPlanInstance();
            Object idx = invokeNoArg(plan, "getActiveIndex");
            return idx instanceof Number ? Math.max(0, ((Number) idx).intValue()) : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 将当前激活的 GTNH Planner 流程图读取为 {@link PlannerLineSnapshot} 快照。 */
    public static PlannerLineSnapshot readActiveProductionLine() {
        return readProductionLine(-1);
    }

    /**
     * 读取指定的 GTNH Planner 流程图（{@code graphIndex < 0} 表示当前激活的流程图），
     * 提取其中所有可放置机器及其电压等级、精确数量、编程电路与流程图拓扑顺序。
     */
    @SuppressWarnings("unchecked")
    public static PlannerLineSnapshot readProductionLine(int requestedIndex) {
        if (!isLoaded()) return null;
        try {
            Object plan = getPlanInstance();
            if (plan == null) return null;
            List<?> graphs = (List<?>) invokeNoArg(plan, "getGraphs");
            Object graph = null;
            int resolvedIndex = 0;

            if (requestedIndex >= 0 && graphs != null && requestedIndex < graphs.size()) {
                graph = graphs.get(requestedIndex);
                resolvedIndex = requestedIndex;
            } else {
                graph = invokeNoArg(plan, "getActiveGraph");
                if (graph == null) {
                    ensureReflectInit();
                    if (mPlanApiGetActiveGraph != null) {
                        graph = mPlanApiGetActiveGraph.invoke(null);
                    }
                }
                Object idxObj = invokeNoArg(plan, "getActiveIndex");
                resolvedIndex = idxObj instanceof Number ? Math.max(0, ((Number) idxObj).intValue()) : 0;
            }
            if (graph == null) return null;

            String planName = (String) invokeNoArg(graph, "getName");
            String normName = planName != null ? planName : "";
            int graphIdentity = System.identityHashCode(graph);
            Collection<?> nodes = (Collection<?>) invokeNoArg(graph, "getNodes");
            Collection<?> edges = (Collection<?>) invokeNoArg(graph, "getEdges");
            int nodeCount = nodes != null ? nodes.size() : 0;
            int edgeCount = edges != null ? edges.size() : 0;
            long now = System.currentTimeMillis();

            CachedLineEntry cached = CACHED_LINES.get(resolvedIndex);
            if (cached != null
                    && cached.graphIdentity == graphIdentity
                    && cached.nodeCount == nodeCount
                    && cached.edgeCount == edgeCount
                    && cached.planName.equals(normName)
                    && (now - cached.cachedAtMs) < LINE_SNAPSHOT_CACHE_TTL_MS) {
                return cached.snapshot;
            }

            List<PlannedMachine> rawNodes = extractFromPlanSnapshotIfMatching(graph);
            if (rawNodes == null || rawNodes.isEmpty()) {
                rawNodes = extractFromGraphViaCardModel(graph);
            }
            if (rawNodes == null) {
                rawNodes = Collections.emptyList();
            }

            // 按流程图拓扑位置（先从左到右按 X，再从上到下按 Y）对 nodeSequence 进行确定性排序
            List<PlannedMachine> ordered = new ArrayList<>(rawNodes);
            ordered.sort(Comparator.comparingInt((PlannedMachine m) -> m.layoutX)
                    .thenComparingInt(m -> m.layoutY)
                    .thenComparing(m -> m.displayName));

            List<PlannedMachine> aggregated = aggregateMachines(ordered);
            PlannerLineSnapshot snap = new PlannerLineSnapshot(resolvedIndex, planName, aggregated);
            CACHED_LINES.put(resolvedIndex, new CachedLineEntry(graphIdentity, normName, nodeCount, edgeCount, now, snap));
            return snap;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[GtnhPlannerCompat] Failed to read GTNH Planner production line: {}", t.toString());
            return null;
        }
    }

    /**
     * 纯数据聚合辅助方法：合并相同类型的机器（相同 ItemKey）并累加所需数量。
     * 暴露为包级/公开静态方法，供无头 JUnit 5 单元测试直接调用。
     */
    public static List<PlannedMachine> aggregateMachines(List<PlannedMachine> orderedNodes) {
        if (orderedNodes == null || orderedNodes.isEmpty()) return Collections.emptyList();
        Map<String, PlannedMachine> byKey = new LinkedHashMap<>();
        for (PlannedMachine m : orderedNodes) {
            if (m == null || m.itemKey == null) continue;
            String k = m.itemKey.registryId + "@" + m.itemKey.meta;
            PlannedMachine existing = byKey.get(k);
            if (existing == null) {
                byKey.put(k, m);
            } else {
                byKey.put(k, new PlannedMachine(
                        existing.itemKey, existing.machineStack, existing.displayName,
                        existing.tier, existing.requiredCount + m.requiredCount,
                        existing.multiblock || m.multiblock,
                        existing.circuitNumber >= 0 ? existing.circuitNumber : m.circuitNumber,
                        existing.layoutX, existing.layoutY));
            }
        }
        return new ArrayList<>(byKey.values());
    }

    /** 快速路径：若 GTNH Planner 已发布的 {@code PlanSnapshot} 与 {@code targetGraph} 一致，则直接复用。 */
    private static List<PlannedMachine> extractFromPlanSnapshotIfMatching(Object targetGraph) {
        try {
            ensureReflectInit();
            if (mPlanSnapshotLatest == null) return null;
            Object latest = mPlanSnapshotLatest.invoke(null);
            if (latest == null) return null;
            Object snapGraph = invokeNoArg(latest, "graph");
            if (snapGraph != targetGraph) return null;
            Object cardsObj = invokeNoArg(latest, "cards");
            if (!(cardsObj instanceof Collection)) return null;

            List<PlannedMachine> list = new ArrayList<>();
            for (Object card : (Collection<?>) cardsObj) {
                if (card == null) continue;
                Object machineObj = invokeNoArg(card, "machine");
                if (!(machineObj instanceof ItemStack)) continue;
                ItemStack stack = (ItemStack) machineObj;
                if (stack.getItem() == null || !(stack.getItem() instanceof ItemBlock)) continue;

                ItemKey key = ItemKeyAdapter.fromStack(stack);
                if (key == null) continue;
                String name = (String) invokeNoArg(card, "name");
                if (name == null || name.isEmpty()) name = stack.getDisplayName();
                String tier = (String) invokeNoArg(card, "tier");
                Object countObj = invokeNoArg(card, "machines");
                double rawCount = countObj instanceof Number ? ((Number) countObj).doubleValue() : 1.0;
                int count = Math.max(1, (int) Math.ceil(rawCount - 1e-6));
                int circuitNum = extractCircuitNumber(invokeNoArg(card, "circuit"));
                Object xObj = invokeNoArg(card, "x");
                Object yObj = invokeNoArg(card, "y");
                int lx = xObj instanceof Number ? Math.round(((Number) xObj).floatValue()) : 0;
                int ly = yObj instanceof Number ? Math.round(((Number) yObj).floatValue()) : 0;
                boolean multi = invokeNoArg(card, "needs") != null;

                list.add(new PlannedMachine(key, stack, name, tier, count, multi, circuitNum, lx, ly));
            }
            return list;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 直接回退路径：手动运行 {@code Graph.balance()} 并构建 {@code CardModel.of(node, balance, wired)}。 */
    @SuppressWarnings("unchecked")
    private static List<PlannedMachine> extractFromGraphViaCardModel(Object graph) {
        try {
            Collection<?> nodes = (Collection<?>) invokeNoArg(graph, "getNodes");
            if (nodes == null || nodes.isEmpty()) return Collections.emptyList();

            Map<UUID, ?> nodeBalances = Collections.emptyMap();
            try {
                Object balanceResult = invokeNoArg(graph, "balance");
                if (balanceResult != null) {
                    Object mapObj = invokeNoArg(balanceResult, "nodeBalances");
                    if (mapObj instanceof Map) {
                        nodeBalances = (Map<UUID, ?>) mapObj;
                    }
                }
            } catch (Throwable ignored) {}

            ensureReflectInit();
            Method cardOf = mCardModelOf;
            Object dummyWired = dummyWiredProxy;
            if (cardOf == null || dummyWired == null) return Collections.emptyList();

            List<PlannedMachine> result = new ArrayList<>();
            for (Object node : nodes) {
                if (node == null) continue;
                Object nodeId = readField(node, "id");
                Object nodeBal = (nodeId instanceof UUID) ? nodeBalances.get(nodeId) : null;
                Object cardModel = null;
                try {
                    cardModel = cardOf.invoke(null, node, nodeBal, dummyWired);
                } catch (Throwable ignored) {}
                if (cardModel == null) continue;

                Object stackObj = readField(cardModel, "machineStack");
                if (!(stackObj instanceof ItemStack)) continue;
                ItemStack stack = (ItemStack) stackObj;
                if (stack.getItem() == null || !(stack.getItem() instanceof ItemBlock)) continue;

                ItemKey key = ItemKeyAdapter.fromStack(stack);
                if (key == null) continue;
                String name = (String) readField(cardModel, "machineName");
                if (name == null || name.isEmpty()) name = stack.getDisplayName();
                String tier = (String) readField(cardModel, "tier");
                Object countObj = readField(cardModel, "machines");
                double rawCount = countObj instanceof Number ? ((Number) countObj).doubleValue() : 1.0;
                int count = Math.max(1, (int) Math.ceil(rawCount - 1e-6));
                Object multiObj = readField(cardModel, "multiblock");
                boolean multi = Boolean.TRUE.equals(multiObj);
                int circuitNum = extractCircuitNumber(readField(cardModel, "circuit"));
                Object xObj = readField(node, "x");
                Object yObj = readField(node, "y");
                int lx = xObj instanceof Number ? ((Number) xObj).intValue() : 0;
                int ly = yObj instanceof Number ? ((Number) yObj).intValue() : 0;

                result.add(new PlannedMachine(key, stack, name, tier, count, multi, circuitNum, lx, ly));
            }
            return result;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[GtnhPlannerCompat] CardModel extraction failed: {}", t.toString());
            return Collections.emptyList();
        }
    }

    private static int extractCircuitNumber(Object circuitStackObj) {
        if (!(circuitStackObj instanceof ItemStack)) return -1;
        ItemStack st = (ItemStack) circuitStackObj;
        int dmg = st.getItemDamage();
        return (dmg >= 1 && dmg <= 24) ? dmg : -1;
    }

    /**
     * 将当前激活的 GTNH Planner 流程图中的目标最终产物（未连线的输出端口）导入到
     * {@link ProductionQueue} 中。已适配 GTNH Planner 0.2.0-beta.3 的 {@code Port} 与 {@code Edge} API。
     */
    @SuppressWarnings("unchecked")
    public static int importActiveGraphToQueue() {
        if (!isLoaded()) return 0;
        try {
            Object plan = getPlanInstance();
            Object graph = plan != null ? invokeNoArg(plan, "getActiveGraph") : null;
            if (graph == null) {
                ensureReflectInit();
                if (mPlanApiGetActiveGraph != null) {
                    graph = mPlanApiGetActiveGraph.invoke(null);
                }
            }
            if (graph == null) return 0;

            Set<String> wiredOutputs = new HashSet<>();
            Collection<?> edges = (Collection<?>) invokeNoArg(graph, "getEdges");
            if (edges != null) {
                for (Object edge : edges) {
                    if (edge == null) continue;
                    Object rawSrc = firstNonNull(readField(edge, "sourceNodeId"), readField(edge, "fromNode"), readField(edge, "source"));
                    Object srcId = unwrapEndpointNodeId(rawSrc);
                    Object rawPort = firstNonNull(readField(edge, "sourceOutputIndex"), readField(edge, "fromPort"), readField(edge, "sourcePort"));
                    Object srcPort = unwrapEndpointPortIndex(rawPort);
                    if (srcId != null && srcPort != null) {
                        wiredOutputs.add(srcId + ":" + srcPort);
                    }
                }
            }

            Collection<?> nodes = (Collection<?>) invokeNoArg(graph, "getNodes");
            if (nodes == null || nodes.isEmpty()) return 0;

            int imported = 0;
            for (Object node : nodes) {
                if (node == null) continue;
                Object nodeId = unwrapEndpointNodeId(firstNonNull(readField(node, "id"), invokeNoArg(node, "id"), invokeNoArg(node, "getId")));
                Object outputsObj = readField(node, "outputs");
                if (!(outputsObj instanceof Collection)) continue;

                int portIdx = 0;
                for (Object port : (Collection<?>) outputsObj) {
                    ItemKey key = extractPortKey(port);
                    ItemStack icon = extractPortStack(port);
                    if (key != null && nodeId != null && !wiredOutputs.contains(nodeId + ":" + portIdx) && !key.isFluid()) {
                        int qty = Math.max(1, extractPortAmount(port));
                        ProductionQueue.get().addOrIncrement(key, icon, qty);
                        imported++;
                    }
                    portIdx++;
                }
            }
            // 回退逻辑：若所有端口均已连入抽屉/循环回路或设置了目标速率，则导入显式配置了 targetOutputRates 的节点
            if (imported == 0) {
                for (Object node : nodes) {
                    if (node == null) continue;
                    Object targetRatesObj = readField(node, "targetOutputRates");
                    Object outputsObj = readField(node, "outputs");
                    if (!(targetRatesObj instanceof Map) || !(outputsObj instanceof List)) continue;
                    Map<?, ?> rates = (Map<?, ?>) targetRatesObj;
                    List<?> outputs = (List<?>) outputsObj;
                    for (Map.Entry<?, ?> e : rates.entrySet()) {
                        if (!(e.getKey() instanceof Number)) continue;
                        int pIdx = ((Number) e.getKey()).intValue();
                        if (pIdx < 0 || pIdx >= outputs.size()) continue;
                        Object port = outputs.get(pIdx);
                        ItemKey key = extractPortKey(port);
                        ItemStack icon = extractPortStack(port);
                        if (key != null && !key.isFluid()) {
                            int qty = Math.max(1, extractPortAmount(port));
                            ProductionQueue.get().addOrIncrement(key, icon, qty);
                            imported++;
                        }
                    }
                }
            }
            GtnhRtsMod.LOG.info("[GtnhPlannerCompat] Imported {} final product(s) from active GTNH Planner graph (nodes={}, edges={})",
                    imported, nodes.size(), edges != null ? edges.size() : 0);
            return imported;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[GtnhPlannerCompat] Failed to import active GTNH Planner graph: {}", t.toString());
            return 0;
        }
    }

    private static Object getPlanInstance() throws Exception {
        ensureReflectInit();
        Object loaded = null;
        if (mPlanLoaded != null) {
            try {
                loaded = mPlanLoaded.invoke(null);
            } catch (Throwable ignored) {}
        }
        if (loaded == null && mPlanGetInstance != null) {
            loaded = mPlanGetInstance.invoke(null);
        }
        return loaded;
    }

    private static ItemKey extractPortKey(Object port) {
        if (port == null) return null;
        try {
            Object val = firstNonNull(invokeNoArg(port, "getValue"), readField(port, "value"), readField(port, "resource"));
            if (val instanceof ItemStack) {
                return ItemKeyAdapter.fromStack((ItemStack) val);
            }
            if (val instanceof FluidStack) {
                return ItemKeyAdapter.fromFluid((FluidStack) val);
            }
            Object display = invokeNoArg(port, "getDisplayStack");
            if (display instanceof ItemStack) {
                return ItemKeyAdapter.fromStack((ItemStack) display);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static ItemStack extractPortStack(Object port) {
        if (port == null) return null;
        try {
            Object display = invokeNoArg(port, "getDisplayStack");
            if (display instanceof ItemStack) return (ItemStack) display;
            Object val = firstNonNull(invokeNoArg(port, "getValue"), readField(port, "value"));
            if (val instanceof ItemStack) return (ItemStack) val;
        } catch (Throwable ignored) {}
        return null;
    }

    private static int extractPortAmount(Object port) {
        try {
            Object amt = invokeNoArg(port, "getAmount");
            if (amt instanceof Number) return Math.max(1, ((Number) amt).intValue());
            amt = invokeNoArg(port, "amount");
            if (amt instanceof Number) return Math.max(1, (int) Math.ceil(((Number) amt).doubleValue()));
        } catch (Throwable ignored) {}
        return 1;
    }

    /**
     * 纯 Java 反射辅助方法：将 GTNH Planner 的 {@code Node} 端点（来自 {@code edge.fromNode} /
     * {@code edge.source}）解包为其 {@link UUID} 类型的 {@code id}，确保 {@code wiredOutputs} 的键与 {@code node.id} 一致。
     */
    public static Object unwrapEndpointNodeId(Object rawEndpoint) {
        if (rawEndpoint == null) return null;
        if (rawEndpoint instanceof UUID || rawEndpoint instanceof CharSequence || rawEndpoint instanceof Number) {
            return rawEndpoint;
        }
        Object innerId = firstNonNull(
                readField(rawEndpoint, "id"),
                invokeNoArg(rawEndpoint, "id"),
                invokeNoArg(rawEndpoint, "getId"));
        return innerId != null ? innerId : rawEndpoint;
    }

    public static Object unwrapEndpointPortIndex(Object rawPort) {
        if (rawPort == null) return null;
        if (rawPort instanceof Number || rawPort instanceof CharSequence) {
            return rawPort;
        }
        Object innerIdx = firstNonNull(
                readField(rawPort, "index"),
                invokeNoArg(rawPort, "index"),
                invokeNoArg(rawPort, "getIndex"));
        return innerIdx != null ? innerIdx : rawPort;
    }

    private static Object firstNonNull(Object... vals) {
        for (Object v : vals) {
            if (v != null) return v;
        }
        return null;
    }

    private static Object readField(Object target, String name) {
        if (target == null) return null;
        Class<?> cls = target.getClass();
        String cacheKey = cls.getName() + "#" + name;
        Field f = FIELD_CACHE.get(cacheKey);
        if (f == null) {
            if (MISSING_CACHE.containsKey("F:" + cacheKey)) return null;
            Class<?> c = cls;
            while (c != null) {
                try {
                    f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    FIELD_CACHE.put(cacheKey, f);
                    break;
                } catch (NoSuchFieldException ignored) {
                    c = c.getSuperclass();
                } catch (Throwable t) {
                    return null;
                }
            }
            if (f == null) {
                MISSING_CACHE.put("F:" + cacheKey, MISSING_MEMBER);
                return null;
            }
        }
        try {
            return f.get(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object invokeNoArg(Object target, String method) {
        if (target == null) return null;
        Class<?> cls = target.getClass();
        String cacheKey = cls.getName() + "#" + method;
        Method m = NO_ARG_METHOD_CACHE.get(cacheKey);
        if (m == null) {
            if (MISSING_CACHE.containsKey("M:" + cacheKey)) return null;
            try {
                m = cls.getMethod(method);
                m.setAccessible(true);
                NO_ARG_METHOD_CACHE.put(cacheKey, m);
            } catch (Throwable ignored) {
                MISSING_CACHE.put("M:" + cacheKey, MISSING_MEMBER);
                return null;
            }
        }
        try {
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
