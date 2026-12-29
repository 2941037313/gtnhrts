package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.building.construction.BuildDevice;
import com.rtsforeman.legacy.building.construction.BuildDeviceCatalog;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * 自动合成的独立「仿真求解器」v1。
 *
 * <p>定位：以「当前库存 + 已绑定站点 + 全部可用生产配方 + 可获取资源回调」为输入，做有界
 * DFS + 回溯，输出三态结论（FEASIBLE / INFEASIBLE / UNKNOWN）、可回放的见证树、缺口、拒绝原因与统计。
 * 它使用调用方提供的路线与工具约束，不修改 {@link RecipeSearch} 或 {@link ProductionPlanner} 的既有行为。</p>
 *
 * <h2>语义约定</h2>
 * <ul>
 *   <li><b>可满足叶子</b>：库存够扣 → 普通库存叶；不够的部分若 {@link GatherProvider} 认为可获取且
 *       维度门通过（或该资源不限维度）→「需采集缺口」叶（{@code recipe == null && missing == true}，
 *       statusNote 写明需采集 + 维度 + tier），同时列入 {@link SimulationResult#gaps}（kind=GATHER）。</li>
 *   <li><b>FEASIBLE</b>：找到一棵完整树，所有叶子都可满足（库存 / 可采集）。允许带 GATHER 缺口；
 *       {@link SimulationResult#replayable()} 当且仅当 FEASIBLE、没有任何缺口（全部来自库存/生产）、
 *       且工具、机器非消耗材料和站点均已核实。</li>
 *   <li><b>不可满足叶子</b>：在配置里但勾选维度不含 → DIMENSION_UNAVAILABLE；不在配置 / 无可用配方 /
 *       站点与电压条件不满足 → MISSING 或 STATION。它们不会使分支变成 FEASIBLE。</li>
 *   <li><b>INFEASIBLE</b>：仅在未触发任何预算截断、未取消且所有候选/替代都已穷尽时返回。
 *       节点 / 时间 / 深度 / 候选数 / 替代数上限触发或取消 → <b>UNKNOWN</b>（不得当成缺料）。</li>
 *   <li><b>残缺树</b>：{@link Options#allowPartialTree} 为 true 时，非 FEASIBLE 结果会带
 *       {@link SimulationResult#partialTree}（缺口叶 missing=true；预算截断分支用「未核实」叶）。</li>
 *   <li><b>排序</b>：优先整批现货，金属锭优先基础原料正向加工，工具优先能起步的材质。
 *       普通路线再按可达性、采集等级、数量、步数及工时估计排序。</li>
 *   <li><b>环</b>：进入物品时先查祖先（精确 key / 通配 key，以及 {@link RecipeDirection#repeatsMaterial}
 *       的同矿辞材料等价）；候选展开前对所有消耗槽做「全部替代都被祖先挡住且无库存可用」的立即成环检查。
 *       命中立即换配方并记录 CYCLE / MATERIAL_CYCLE。合法拆粒 / 拆块（锭→粒、块→锭）不会误杀，因为
 *       ingot 与 nugget/block 的矿辞不同名。</li>
 *   <li><b>条件</b>：{@code minTier <= maxVoltageTier}；站点复用 {@link WorldStation#supportsMachine}、
 *       {@link WorldStation#supportsCircuit}、{@link StageMetrics#machineSlots} 的全部规划期条件
 *       （机器、电压、炉温、超净间、欠压、电路、物理槽位/仓室）。不满足即跳过候选并记录具体原因。</li>
 *   <li><b>批次</b>：{@code batches = ceil(need / primaryOutputCount)}；逐消耗槽扣库存（跳过电路；不消耗
 *       材料先核实机内或库存现货）。普通材料不够时按替代项
 *       递归补足；每个消耗槽 v1 只采用「一种替代来源」补足（同一替代可混合多种具体库存 key），
 *       不做跨替代的零头拼批。副产物按批次计入账本。</li>
 *   <li>工具按件分配安全次数，缺口递归尝试制造；不可核实的工具保留缺口。</li>
 *   <li><b>ghost（待建机器）</b>：有配方、但没有任何站点通过 stationCheck（tier / 炉温 / 超净间 / 电路 /
 *       槽位 / 欠压 / 权限）时，不再停在 STATION 缺口：在 {@link Options#allowGhostStations} 为 true
 *       （默认）时假设将来有一台合格机器，继续按原配方解原料子树。对应节点 {@code ghost=true}、
 *       {@code station=null}，配方仍保留；机器元数据（machineId / machineName / minTier / deviceId /
 *       itemKey）取自 {@link BuildDeviceCatalog#forMachineCandidates(String, int)} 的第一个候选。求解结束后
 *       再给每个 ghost 节点挂上「机器物品 ×1」的生产子树 {@code machineTree}（同一套求解器递归求解，
 *       用 visiting 栈防止机器→机器自环；保留缺料配方与未核实叶）。ghost 用到的机器汇总到
 *       {@link SimulationResult#ghostMachines}（按 machineId + minTier + deviceId + itemKey 去重，
 *       count = 结果树里该机器的 ghost 步骤数）。{@link SimulationResult#ghostCount()} > 0 时
 *       {@link SimulationResult#replayable()} 恒为 false，{@link #replayWitness} 也直接返回 null
 *       （ghost 结果只能预览 / 生成工单，不能被 replay / 采纳为可执行 plan）。</li>
 *   <li><b>ghost 的边界</b>：手工合成（CRAFTING_2X2 / CRAFTING_3X3）与凿子（CHISEL）不算缺机器，不会 ghost；
 *       缺工作台只做带缺口的预览。金属锭跨站点比较，其他产品先尝试现有站点。
 *       {@code minTier > maxVoltageTier} 的配方仍按 {@code VOLTAGE_TOO_LOW} 过滤，不会 ghost
 *       （maxVoltageTier 是用户/自动推断的当前电压上限，不因 ghost 放松）。</li>
 * </ul>
 *
 * <h2>见证树与现有 replay</h2>
 * <p>FEASIBLE 的 {@link SimulationResult#witness} 是标准 {@link RecipeTreeNode}：children 与
 * {@code IngredientSpec.allocationOrder(recipe.inputs)} 的槽位一一对应（含 nonConsumed 占位，
 * 跳过电路与 count&lt;=0），fromStockCount / craftedCount / batches 与 recipe 都是真实值。
 * 根节点的 requiredCount 是 {@link SimulationResult#needed()}：旧口径下已扣掉根目标被库存直接覆盖的部分；
 * craftGoal=true 时不抵扣根库存，needed == targetCount（目标 N 全部新做）。
 * 可直接用现有链路消费：</p>
 * <pre>
 *   RecipeTreeNode w = result.witness;
 *   RecipeTreeNode solved = new RecipeSearch(initialCopy, stations,
 *           PlanDiagnostics.replaySource(w), guidedPins, null, origin, cancelled)
 *           .solveSelectedRoute(target, result.needed());
 *   ProductionPlan plan = replay.finishPlan(target, count, solved, autoFluidCellKey, initialCopy, stations, source);
 * </pre>
 * <p>更省事的方式是调用 {@link #replayWitness}（同包，公开 static；内部走上述 replay 链路，返回
 * ProductionPlan，失败返回 null；replay 是权威校验）。GATHER 缺口默认不注入库存（严格 replay 会失败）；
 * 传入 {@code injectGatherGapsIntoStock=true} 会把 GATHER 缺口数量并入初始库存后再 replay
 * （供「先采集 / 外部采集会补齐」的预览；integration 必须明确标注需先采集）。</p>
 *
 * <p>线程安全：无全局可变状态；每个实例只服务一次 simulate 调用（不缓存跨调用）。调用方应在 worker 中
 * 运行并传 {@code cancelled}；{@code Options} 在调用期间不应被其他线程修改。</p>
 */
public final class FeasibilitySimulator {
    private FeasibilitySimulator() {}

    // ------------------------------------------------------------------
    // 公共枚举 / 数据结构
    // ------------------------------------------------------------------

    public enum Status { FEASIBLE, INFEASIBLE, UNKNOWN }

    /**
     * 可获取资源回调（integration 用 {@code GatherableResources} 包一层）。
     * <ul>
     *   <li>返回 {@code null}：该物品不在可获取配置里 / 已禁用（不可采）。</li>
     *   <li>返回空集合：可获取且<b>不限维度</b>（作物、怪物掉落等）。</li>
     *   <li>返回非空集合：仅这些维度可获取（与 {@link Options#accessibleDimensions} 求交，
     *       名称忽略大小写/空白/下划线/连字符）。</li>
     * </ul>
     */
    @FunctionalInterface
    public interface GatherProvider {
        Set<String> gatherDimensions(ItemKey item);

        /** 排序提示用的采集 tier（默认 0）。不影响可获取性判定。 */
        default int gatherTier(ItemKey item) {
            return 0;
        }

        default List<GatherableResources.Entry> enabledEntries() { return List.of(); }

        /** 默认实现：没有任何可采集资源（仅库存可用）。 */
        GatherProvider NONE = item -> null;
    }

    public enum Truncation { NONE, NODES, TIME, DEPTH, CANDIDATES, ALTERNATIVES, CANCELLED }

    /** 模拟参数。字段公开、可直接赋值；默认值见各字段注释。 */
    public static final class Options {
        /** 当前达到的电压等级（含）；{@code recipe.minTier > maxVoltageTier} 的候选被跳过。默认 8（UV）。 */
        public int maxVoltageTier = 8;
        /** 维度复选：勾选的维度名集合（忽略大小写/空白/下划线/连字符）。空集合 = 未勾选任何维度（仅不限维度条目可用）。默认只勾主世界。 */
        public Set<String> accessibleDimensions = new LinkedHashSet<>(Collections.singletonList("overworld"));
        /** 可获取资源回调；默认没有任何可采集资源。 */
        public GatherProvider gatherProvider = GatherProvider.NONE;
        /** 搜索节点上限（每次 produce 调用计 1 个节点）。默认 4000。 */
        public int maxNodes = 4000;
        /** 墙钟时间上限（毫秒）。默认 1500。 */
        public long maxTimeMs = 1500L;
        /** 递归深度上限（根 = 0）。默认 32。 */
        public int maxDepth = 32;
        /** 每个物品节点最多尝试的候选配方数（按乐观下界排序后取前 N；超出会标 truncated）。默认 64。 */
        public int maxCandidatesPerNode = 64;
        /** 每个输入槽最多尝试的替代项数（按乐观下界排序后取前 N；超出会标 truncated）。默认 16。 */
        public int maxAlternativesPerIngredient = 16;
        /** 乐观下界探测的独立节点预算（只影响排序/剪枝，不影响三态；耗尽后按中性下界处理）。默认 4096。 */
        public int maxProbeNodes = 4096;
        /** 非 FEASIBLE 时是否构建残缺树（partialTree）。默认 true。 */
        public boolean allowPartialTree = true;
        public ToolPolicy policy = new ToolPolicy();
        public ToolLedger toolLedger;
        /** 拒绝原因列表最多保留条数（去重后）。默认 200。 */
        public int maxRejections = 200;
        /** 2x2 合成找站点用的参考坐标（可空；为空时 2x2 走背包合成，与现有 selectStation 一致）。 */
        public BlockPos3 origin = null;
        /**
         * 是否允许 ghost（待建机器）假设：有配方但没有站点通过 stationCheck 时，假设将来有一台合格机器并继续
         * 解原料子树。默认 true。设为 false 可回到旧行为（STATION 缺口、INFEASIBLE）。手工合成 / 凿子始终不 ghost。
         */
        public boolean allowGhostStations = true;
        /**
         * 目标语义（2026-12-24 用户口径「目标是合成，不是合成到」）：
         * true  = 根目标 ×N 全部要**新做**（根目标库存不抵扣，stockCovered 恒 0、needed == targetCount）；
         *         中间原料照旧可以吃库存。
         * false = 旧口径：目标 N 含库存已有部分（根库存先抵扣，need = targetCount - stockCovered）。
         * 默认 false 以保持既有测试/旧调用方的语义；生产调用方（SimulationUiApi / CraftOrderRuntime）显式设 true。
         */
        public boolean craftGoal = false;

        public static Options defaults() {
            return new Options();
        }
    }

    /** 缺口种类。 */
    public static final class Gap {
        public enum Kind {
            /** 可获取且维度门通过：需采集（FEASIBLE 允许的缺口）。 */
            GATHER,
            /** 在可获取配置里，但勾选维度不包含其可采维度（未勾选维度）。 */
            DIMENSION_UNAVAILABLE,
            /** 不在库存、也不在可获取配置 / 没有可用生产配方。 */
            MISSING,
            /** 配方存在但站点/电压/炉温/超净间/电路/槽位等条件不满足。 */
            STATION,
            /** 陷入祖先环（精确 key 或材料等价）。 */
            CYCLE,
            /** 预算截断 / 取消导致未核实（不是缺料）。 */
            BUDGET
        }

        public final Kind kind;
        public final ItemKey item;
        public final int missingCount;
        public final String detail;
        /** 可获取条目的 tier（排序/提示；非可获取物品为 0）。 */
        public final int tier;
        /** 可获取条目的维度（空 = 不限维度）；非可获取物品为空。 */
        public final List<String> dimensions;
        /** GATHER 时实际命中的已勾选维度（不限维度/未命中为 null）。 */
        public final String matchedDimension;

        Gap(Kind kind, ItemKey item, int missingCount, String detail, int tier,
            List<String> dimensions, String matchedDimension) {
            this.kind = kind;
            this.item = item;
            this.missingCount = Math.max(1, missingCount);
            this.detail = detail == null ? "" : detail;
            this.tier = Math.max(0, tier);
            this.dimensions = dimensions == null || dimensions.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(dimensions));
            this.matchedDimension = matchedDimension;
        }

        @Override
        public String toString() {
            return kind + " " + (item == null ? "?" : item.displayName) + " x" + missingCount + " — " + detail;
        }
    }

    /** 候选/替代/叶子被拒绝的原因（去重后最多 {@link Options#maxRejections} 条）。 */
    public static final class Rejection {
        public enum Reason {
            CYCLE,
            MATERIAL_CYCLE,
            TOOL_UNVERIFIED,
            STATION_MISSING,
            STATION_UNPOWERED,
            STATION_TIER_TOO_LOW,
            HEAT_TOO_LOW,
            NO_CLEANROOM,
            NO_CIRCUIT,
            SLOT_LIMIT,
            VOLTAGE_TOO_LOW,
            NO_RECIPE,
            INACCESSIBLE_DIMENSION,
            BUDGET_NODES,
            BUDGET_TIME,
            BUDGET_DEPTH,
            BUDGET_CANDIDATES,
            BUDGET_ALTERNATIVES,
            CANCELLED,
            INVALID_INPUT
        }

        /** 正在求产的物品（节点 target）。 */
        public final ItemKey item;
        /** 被拒绝的候选配方；叶子/无配方时为 null。 */
        public final RecipeStep recipe;
        /** 涉及的具体替代项 / 汇入的叶子物品；可空。 */
        public final ItemKey alt;
        public final Reason reason;
        public final int needed;
        public final String detail;
        public final int depth;

        Rejection(Reason reason, ItemKey item, int needed, RecipeStep recipe, ItemKey alt, String detail, int depth) {
            this.reason = reason;
            this.item = item;
            this.needed = needed;
            this.recipe = recipe;
            this.alt = alt;
            this.detail = detail == null ? "" : detail;
            this.depth = depth;
        }

        @Override
        public String toString() {
            return reason + " [" + (item == null ? "?" : item.canonicalKey()) + "]"
                    + (recipe == null ? "" : " recipe=" + recipe.recipeId)
                    + (alt == null ? "" : " alt=" + alt.canonicalKey())
                    + (detail.isEmpty() ? "" : " — " + detail);
        }
    }

    /** 运行统计。 */
    public static final class Stats {
        /** produce() 调用次数（根也算 1）。 */
        public final int nodes;
        public final long elapsedMs;
        /** 是否触发预算截断或取消（即使已有 FEASIBLE 见证也可能为 true）。 */
        public final boolean truncated;
        public final Truncation truncation;
        public boolean toolTruncated;
        public final boolean cancelled;
        public final int candidatesTried;
        /** 乐观下界探测消耗的节点数。 */
        public final int probeNodes;
        /** 乐观下界探测预算是否耗尽（只影响排序/剪枝，不影响 status）。 */
        public final boolean probeTruncated;
        public final int gatherLeaves;
        /** 见证中「库存没有匹配项」的不消耗工具/催化剂槽数（v1 不校验其可制作性；>0 时 replayable()=false）。 */
        public final int unverifiedToolSlots;
        /** 已记录的拒绝原因条数（去重后）。 */
        public final int rejectionCount;
        /** 因 maxRejections 上限被丢弃的拒绝原因条数。 */
        public final int rejectionsDropped;

        Stats(int nodes, long elapsedMs, boolean truncated, Truncation truncation, boolean cancelled,
              int candidatesTried, int probeNodes, boolean probeTruncated, int gatherLeaves,
              int unverifiedToolSlots, int rejectionCount, int rejectionsDropped) {
            this.nodes = nodes;
            this.elapsedMs = elapsedMs;
            this.truncated = truncated;
            this.truncation = truncation == null ? Truncation.NONE : truncation;
            this.cancelled = cancelled;
            this.candidatesTried = candidatesTried;
            this.probeNodes = probeNodes;
            this.probeTruncated = probeTruncated;
            this.gatherLeaves = gatherLeaves;
            this.unverifiedToolSlots = Math.max(0, unverifiedToolSlots);
            this.rejectionCount = rejectionCount;
            this.rejectionsDropped = rejectionsDropped;
        }

        @Override
        public String toString() {
            return "nodes=" + nodes + ", ms=" + elapsedMs + ", truncated=" + truncated
                    + (truncation == Truncation.NONE ? "" : "(" + truncation + ")")
                    + ", candidatesTried=" + candidatesTried + ", probeNodes=" + probeNodes
                    + (probeTruncated ? "(probe truncated)" : "");
        }
    }

    /**
     * 本次结果树中用到的 ghost（待建机器）。按 machineId + minTier + deviceId + itemKey 去重；
     * {@link #count} = 结果树（含 machineTree 嵌套子树，共享子树只计一次）里该机器承担的 ghost 配方步骤数。
     */
    public static final class GhostMachine {
        public final String machineId;
        public final String machineName;
        public final int minTier;
        /** BuildDeviceCatalog 候选的 deviceId；没有候选为 ""。 */
        public final String deviceId;
        /** 机器物品 canonical key；没有候选为 ""。 */
        public final String itemKey;
        /** 该机器在结果树里承担的 ghost 配方步骤数（>=1）。 */
        public final int count;

        GhostMachine(String machineId, String machineName, int minTier, String deviceId, String itemKey, int count) {
            this.machineId = machineId == null ? "" : machineId;
            this.machineName = machineName == null ? "" : machineName;
            this.minTier = Math.max(0, minTier);
            this.deviceId = deviceId == null ? "" : deviceId;
            this.itemKey = itemKey == null ? "" : itemKey;
            this.count = Math.max(1, count);
        }

        @Override
        public String toString() {
            return machineName + " (" + machineId + " T" + minTier + ") x" + count;
        }
    }

    /** simulate 的返回值。 */
    public static final class SimulationResult {
        public final Status status;
        public final ItemKey target;
        public final int targetCount;
        /** 根目标被库存直接覆盖的数量（0..targetCount）；craftGoal=true 时恒 0（不抵扣根目标库存）。 */
        public final int stockCovered;
        /** 需要实际生产/采集的数量 = targetCount - stockCovered；craftGoal=true 时 == targetCount。 */
        public final int needed;
        /**
         * FEASIBLE 时的完整见证树；否则为 null。树中可采集叶为 {@code recipe == null && missing == true}，
         * 其 statusNote 写明「需采集 …」。根 requiredCount == {@link #needed()}。
         */
        public final RecipeTreeNode witness;
        /** 非 FEASIBLE 且 allowPartialTree 时的最佳残缺尝试（含缺口叶 / 未核实叶）；否则为 null。 */
        public final RecipeTreeNode partialTree;
        /**
         * FEASIBLE 时 = witness 中的 GATHER 缺口（全部可满足的“需采集”）；非 FEASIBLE 时 = partialTree 的缺口
         * （DIMENSION_UNAVAILABLE / MISSING / STATION / CYCLE / BUDGET 等）。
         */
        public final List<Gap> gaps;
        /** 拒绝原因（去重、有界）。 */
        public final List<Rejection> rejections;
        /**
         * 本次结果树（witness；无 witness 时为 partialTree）里的 ghost（待建）机器，按 machineId + minTier +
         * deviceId + itemKey 去重（count = 该机器承担的 ghost 步骤数）。非 ghost 结果为空列表。
         * 给 autobuild_tree_sim_status / 前端 / 工单用；不参与 replay。
         */
        public final List<GhostMachine> ghostMachines;
        public final Stats stats;
        public final String summary;
        /** true = 本次仿真按 craftGoal 口径（根目标 N 全部新做，未抵扣根库存）。 */
        public final boolean craftGoal;
        public final ToolPolicy toolPolicy;

        SimulationResult(Status status, ItemKey target, int targetCount, int stockCovered, int needed,
                         RecipeTreeNode witness, RecipeTreeNode partialTree, List<Gap> gaps,
                         List<Rejection> rejections, List<GhostMachine> ghostMachines, Stats stats, String summary,
                         boolean craftGoal, ToolPolicy toolPolicy) {
            this.toolPolicy = toolPolicy;
            this.status = status;
            this.target = target;
            this.targetCount = targetCount;
            this.stockCovered = stockCovered;
            this.needed = needed;
            this.witness = witness;
            this.partialTree = partialTree;
            this.gaps = gaps == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(gaps));
            this.rejections = rejections == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(rejections));
            this.ghostMachines = ghostMachines == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(ghostMachines));
            this.stats = stats;
            this.summary = summary == null ? "" : summary;
            this.craftGoal = craftGoal;
        }

        public boolean feasible() {
            return status == Status.FEASIBLE;
        }

        /**
         * FEASIBLE 且没有任何缺口、且没有未核实工具/催化剂、且没有 ghost（待建）机器：全部叶子来自库存/生产，
         * 可直接交给现有 replay 生成 stages。注意 replay 仍是权威复核（概率产出、容器/流体镜像、工具耐久等
         * 细节由 replay 决定）。带 ghost 的 FEASIBLE 结果只能预览 / 生成工单，不能 replay / 采纳。
         */
        public boolean replayable() {
            return status == Status.FEASIBLE && gaps.isEmpty() && !hasUnverifiedTools() && ghostCount() == 0;
        }

        /** 是否用了 ghost（待建机器）假设。 */
        public boolean hasGhosts() {
            return ghostCount() > 0;
        }

        /** 待建机器数量（去重后的 ghostMachines 条数）；0 表示没有 ghost。 */
        public int ghostCount() {
            return ghostMachines == null ? 0 : ghostMachines.size();
        }

        /** 是否存在「需采集」缺口（仅 FEASIBLE 时有意义）。 */
        public boolean hasGatherGaps() {
            for (Gap g : gaps) if (g.kind == Gap.Kind.GATHER) return true;
            return false;
        }

        /** 是否存在不可满足的缺口（DIMENSION / MISSING / STATION / CYCLE / BUDGET）。 */
        public boolean hasHardGaps() {
            for (Gap g : gaps) if (g.kind != Gap.Kind.GATHER) return true;
            return false;
        }

        /** 见证中存在库存未覆盖的不消耗工具/催化剂槽（v1 未校验其可制作性，需 replay 复核）。 */
        public boolean hasUnverifiedTools() {
            return stats != null && stats.unverifiedToolSlots > 0;
        }

        /** witness（FEASIBLE）或 partialTree（否则）；都没有时为 null。 */
        public RecipeTreeNode tree() {
            return witness != null ? witness : partialTree;
        }

        public int needed() {
            return needed;
        }

        public int stockCovered() {
            return stockCovered;
        }

        /** 仅 GATHER 缺口（可按物品汇总的需采集量）。 */
        public List<Gap> gatherGaps() {
            if (!hasGatherGaps()) return Collections.emptyList();
            List<Gap> out = new ArrayList<>();
            for (Gap g : gaps) if (g.kind == Gap.Kind.GATHER) out.add(g);
            return Collections.unmodifiableList(out);
        }

        @Override
        public String toString() {
            return status + ": " + summary + " [" + stats + "]";
        }
    }

    // ------------------------------------------------------------------
    // 公共入口
    // ------------------------------------------------------------------

    /** 默认参数（overworld-only、无采集回调、1500ms/4000 节点）。 */
    public static SimulationResult simulate(ItemKey target, int count, Map<ItemKey, Integer> stock,
                                            List<WorldStation> stations, IRecipeSource source) {
        return simulate(target, count, stock, stations, source, new Options(), () -> false);
    }

    public static SimulationResult simulate(ItemKey target, int count, Map<ItemKey, Integer> stock,
                                            List<WorldStation> stations, IRecipeSource source, Options options) {
        return simulate(target, count, stock, stations, source, options, () -> false);
    }

    /**
     * 仿真求解入口。
     *
     * @param target    目标物品
     * @param count     目标数量：旧口径是总需求量（含库存已有部分，根库存先抵扣）；craftGoal=true 时是「新做 count 个」
     * @param stock     只读库存快照（仅正数生效；不会修改入参）
     * @param stations  已绑定/可用工作站
     * @param source    配方源（用 {@link IRecipeSource#enabledProductionRecipes} 的候选范围；不读 pin/历史）
     * @param options   参数（可空 = 默认）
     * @param cancelled 取消回调（可空）；取消 → UNKNOWN
     */
    public static SimulationResult simulate(ItemKey target, int count, Map<ItemKey, Integer> stock,
                                            List<WorldStation> stations, IRecipeSource source,
                                            Options options, BooleanSupplier cancelled) {
        long started = System.nanoTime();
        Options opts = options == null ? new Options() : options;
        BooleanSupplier cancel = cancelled == null ? () -> false : cancelled;
        if (target == null || count <= 0 || source == null) {
            ItemKey safe = target == null ? ItemKey.of("unknown") : target;
            String detail = target == null ? "目标为空" : (count <= 0 ? "目标数量必须 > 0" : "配方源为空");
            List<Rejection> rs = new ArrayList<>();
            rs.add(new Rejection(Rejection.Reason.INVALID_INPUT, safe, Math.max(1, count), null, null, detail, 0));
            Stats st = new Stats(0, (System.nanoTime() - started) / 1_000_000L, false, Truncation.NONE,
                    false, 0, 0, false, 0, 0, rs.size(), 0);
            return new SimulationResult(Status.INFEASIBLE, safe, Math.max(0, count), 0, Math.max(0, count),
                    null, null, Collections.emptyList(), rs, Collections.emptyList(), st, "无效的仿真输入：" + detail,
                    false, opts.policy);
        }
        Engine engine = new Engine(target, count, stock, stations, source, opts, cancel);
        SimulationResult result = engine.run();
        long elapsed = (System.nanoTime() - started) / 1_000_000L;
        return engine.withElapsed(result, elapsed);
    }

    /**
     * 把 FEASIBLE 见证交给现有 replay 链路生成真实 stages（严格按原库存，不注入缺口）。
     *
     * @return 成功 replay 的 {@link ProductionPlan}；不可 replay（非 FEASIBLE / 缺口未被库存覆盖 / 现有求解器复核失败）返回 null。
     */
    public static ProductionPlan replayWitness(SimulationResult result, Map<ItemKey, Integer> stock,
                                               List<WorldStation> stations, IRecipeSource source,
                                               ItemKey autoFluidCellKey, BlockPos3 origin,
                                               BooleanSupplier cancelled) {
        return replayWitness(result, stock, stations, source, autoFluidCellKey, origin, cancelled, false);
    }

    /**
     * 把 FEASIBLE 见证交给现有 replay 链路。
     *
     * @param injectGatherGapsIntoStock true 时把 result.gaps 中 kind=GATHER 的数量并入初始库存后再 replay
     *                                  （用于「已假设采到缺口」的预览/生成 stages；调用方必须标注需先采集）。
     *                                  默认 false：严格按原库存，GATHER 缺口会导致 replay 返回 null。
     */
    public static ProductionPlan replayWitness(SimulationResult result, Map<ItemKey, Integer> stock,
                                               List<WorldStation> stations, IRecipeSource source,
                                               ItemKey autoFluidCellKey, BlockPos3 origin,
                                               BooleanSupplier cancelled, boolean injectGatherGapsIntoStock) {
        if (result == null || result.status != Status.FEASIBLE || result.witness == null || source == null || result.target == null) {
            return null;
        }
        // ghost（待建机器）结果只能预览 / 生成工单：不允许 replay 成可执行 plan（replayable() 也会返回 false）。
        if (result.ghostCount() > 0) return null;
        BooleanSupplier cancel = cancelled == null ? () -> false : cancelled;
        Map<ItemKey, Integer> initial = copyPositiveStock(stock);
        if (injectGatherGapsIntoStock) {
            for (Gap g : result.gaps) {
                if (g.kind == Gap.Kind.GATHER && g.item != null && g.missingCount > 0) {
                    ItemKey.mergeStock(initial, g.item, g.missingCount);
                }
            }
        }
        // 根目标完全由库存覆盖（旧口径）/ 根本身是可采集叶且不按 craftGoal：交给现有 planner 直接出纯库存计划。
        // craftGoal 下根目标要全部新做：无 recipe 的见证只可能是 GATHER 叶（不可 replay），不走进度兜底。
        if (result.needed <= 0 || (!result.craftGoal && result.witness.recipe == null)) {
            try {
                ProductionPlan plan = ProductionPlanner.planWithPreview(result.target, result.targetCount, false,
                        initial, stations, source, Collections.emptyMap(), autoFluidCellKey, origin, null, cancel);
                return plan != null && plan.success ? plan : null;
            } catch (CancellationException e) {
                throw e;
            } catch (RuntimeException e) {
                return null;
            }
        }
        try {
            PlanDiagnostics.Replay selected = PlanDiagnostics.replaySource(result.witness);
            if (!selected.stillAvailable(source)) return null;
            Map<String, String> guidedPins = new LinkedHashMap<>();
            PlanDiagnostics.collectDiagnosticGuidedPins(result.witness, guidedPins);
            RecipeSearch replay = new RecipeSearch(initial, stations, selected, guidedPins, null, origin, cancel);
            RecipeTreeNode solved = replay.solveSelectedRoute(result.target, result.needed);
            if (solved == null) return null;
            return replay.finishPlan(result.target, result.targetCount, solved, autoFluidCellKey,
                    new LinkedHashMap<>(initial), stations, source);
        } catch (CancellationException e) {
            throw e;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 把可获取资源配置绑定成 {@link GatherProvider}（integration 用）。
     *
     * <p>语义对齐：{@code isObtainable=false/disabled → null（不可采）}；enabled 条目的维度并集为空 →
     * 空集合（不限维度）；否则返回维度名集合（与 {@link Options#accessibleDimensions} 求交）。
     * tier 取 enabled 条目中的最小非空 tier（{@link GatherableResources#minTier}）。</p>
     */
    public static GatherProvider gatherProvider(final GatherableResources resources) {
        if (resources == null) return GatherProvider.NONE;
        return new GatherProvider() {
            @Override
            public List<GatherableResources.Entry> enabledEntries() { return resources.enabledEntries(); }

            @Override
            public Set<String> gatherDimensions(ItemKey item) {
                if (item == null) return null;
                // GatherableResources 语义与本接口一致：null=不可获取；空集=不限维度；非空=enabled 并集。
                Set<String> dims = resources.gatherDimensions(item);
                return dims == null ? null : new LinkedHashSet<>(dims);
            }

            @Override
            public int gatherTier(ItemKey item) {
                if (item == null) return 0;
                return Math.max(0, resources.minTier(item));
            }
        };
    }

    /** 把任意库存映射复制成正数账本（null 安全）。 */
    public static Map<ItemKey, Integer> copyPositiveStock(Map<ItemKey, Integer> stock) {
        Map<ItemKey, Integer> copy = new LinkedHashMap<>();
        if (stock != null) {
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    copy.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            }
        }
        return copy;
    }

    // ------------------------------------------------------------------
    // 内部类型
    // ------------------------------------------------------------------

    /** 路线质量元组：cls（0=可满足；1=仅未勾选维度；2=不可得/缺站点）、tier、kinds、qty、steps、cost。 */
    private static final class Quality {
        static final Quality ZERO = new Quality(0, 0, 0, 0, 0, 0);
        static final Quality INF = new Quality(9, 1_000_000, 1_000_000, 1_000_000_000L, 1_000_000, 1_000_000_000_000L);

        final int cls;
        final int tier;
        final int kinds;
        final long qty;
        final int steps;
        final long cost;

        Quality(int cls, int tier, int kinds, long qty, int steps, long cost) {
            this.cls = cls;
            this.tier = tier;
            this.kinds = kinds;
            this.qty = qty;
            this.steps = steps;
            this.cost = cost;
        }

        int compareTo(Quality o) {
            if (o == null) return -1;
            int c = Integer.compare(cls, o.cls);
            if (c != 0) return c;
            c = Integer.compare(tier, o.tier);
            if (c != 0) return c;
            c = Integer.compare(kinds, o.kinds);
            if (c != 0) return c;
            c = Long.compare(qty, o.qty);
            if (c != 0) return c;
            c = Integer.compare(steps, o.steps);
            if (c != 0) return c;
            return Long.compare(cost, o.cost);
        }

        /** 只抬高可达类（用于把 ghost 路线排到真实站点路线之后）；其余分量不变。 */
        Quality withMinCls(int minCls) {
            if (cls >= minCls) return this;
            return new Quality(minCls, tier, kinds, qty, steps, cost);
        }

        boolean isZero() {
            return cls == 0 && tier == 0 && kinds == 0 && qty == 0 && steps == 0 && cost == 0;
        }

        @Override
        public String toString() {
            return "(cls=" + cls + ",tier=" + tier + ",kinds=" + kinds + ",qty=" + qty + ",steps=" + steps + ",cost=" + cost + ")";
        }
    }

    static final class GatherInfo {
        final boolean accessible;
        final int tier;
        final List<String> dimensions;
        final String matchedDimension;

        GatherInfo(boolean accessible, int tier, List<String> dimensions, String matchedDimension) {
            this.accessible = accessible;
            this.tier = tier;
            this.dimensions = dimensions;
            this.matchedDimension = matchedDimension;
        }

        String dimLabel() {
            if (dimensions.isEmpty()) return "不限维度";
            if (matchedDimension != null) return matchedDimension;
            return String.join("/", dimensions);
        }
    }

    static final class StationCheck {
        final boolean ok;
        final WorldStation station;
        final Rejection.Reason reason;
        final String detail;

        private StationCheck(boolean ok, WorldStation station, Rejection.Reason reason, String detail) {
            this.ok = ok;
            this.station = station;
            this.reason = reason;
            this.detail = detail;
        }

        static StationCheck ok(WorldStation station) {
            return new StationCheck(true, station, null, "");
        }

        static StationCheck fail(Rejection.Reason reason, String detail) {
            return new StationCheck(false, null, reason, detail);
        }
    }

    private static final class Outcome {
        final boolean success;
        final boolean gathered;
        final RecipeTreeNode node;
        final List<Gap> gaps;
        final Quality quality;

        private Outcome(boolean success, boolean gathered, RecipeTreeNode node, List<Gap> gaps, Quality quality) {
            this.success = success;
            this.gathered = gathered;
            this.node = node;
            this.gaps = gaps == null ? new ArrayList<>() : gaps;
            this.quality = quality;
        }

        static Outcome success(RecipeTreeNode node, List<Gap> gaps, Quality quality, boolean gathered) {
            return new Outcome(true, gathered, node, gaps, quality);
        }

        static Outcome failure(RecipeTreeNode node, List<Gap> gaps) {
            return new Outcome(false, false, node, gaps, null);
        }
    }

    private static final class SlotOutcome {
        final boolean ok;
        final RecipeTreeNode node;
        final List<Gap> gaps;
        final int tier;
        final int kinds;
        final long qty;
        final int steps;
        final long cost;

        private SlotOutcome(boolean ok, RecipeTreeNode node, List<Gap> gaps,
                            int tier, int kinds, long qty, int steps, long cost) {
            this.ok = ok;
            this.node = node;
            this.gaps = gaps;
            this.tier = tier;
            this.kinds = kinds;
            this.qty = qty;
            this.steps = steps;
            this.cost = cost;
        }

        static SlotOutcome success(RecipeTreeNode node, List<Gap> gaps, int tier, int kinds, long qty, int steps, long cost) {
            return new SlotOutcome(true, node, gaps, tier, kinds, qty, steps, cost);
        }

        static SlotOutcome failure(Outcome failure) {
            return new SlotOutcome(false, failure.node, failure.gaps, 0, 0, 0, 0, 0);
        }
    }

    // ------------------------------------------------------------------
    // 引擎：一次 simulate 的全部可变状态
    // ------------------------------------------------------------------

    static final class Engine {
        final ItemKey target;
        final int targetCount;
        final IRecipeSource source;
        final List<WorldStation> stations;
        final Options options;
        final BooleanSupplier cancelled;
        final long startNanos;
        final long deadlineNanos;
        /** ghost 机器物品 ×1 的嵌套求解器（顶层 Engine 创建；嵌套 Engine 共享同一个实例做缓存与递归保护）。 */
        final MachineTreeSolver machineTrees;
        final ToolLedger tools;
        final ToolPolicy policy;
        final Map<ItemKey,Integer> toolDemand = new HashMap<>();

        /** 工作账本（回溯：ledgerMark / ledgerRollback）。 */
        final Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        /** 初始库存快照（乐观下界只看“有没有”，不看消耗）。 */
        final Map<ItemKey, Integer> initialStock = new LinkedHashMap<>();
        /** 当前祖先集（精确/通配 key）与祖先列表（材料等价）。 */
        final LinkedHashSet<ItemKey> ancestors = new LinkedHashSet<>();
        final ArrayList<ItemKey> ancestorList = new ArrayList<>();

        final List<Rejection> rejections = new ArrayList<>();
        final Set<String> rejectionKeys = new HashSet<>();
        int rejectionsDropped;

        int nodes;
        // 当前递归栈中各工序依次执行，同一份可重复使用，但不能被任何消耗槽扣走。
        Map<ItemKey, Integer> reservedInputs = Map.of();
        int toolNodeLimit = Integer.MAX_VALUE;
        long toolDeadline = Long.MAX_VALUE;
        int toolPoolLimit;
        long toolPoolDeadline;
        int toolNodesUsed;
        long toolNanosUsed;
        boolean toolTruncated;
        boolean previewWithoutBench;
        boolean previewAllocated;
        int candidatesTried;
        int probeNodes;
        int gatherLeaves;
        int unverifiedToolSlots;
        boolean cancelledFlag;
        boolean probeTruncated;
        Truncation truncation = Truncation.NONE;

        final Map<String, List<RecipeStep>> recipeCache = new HashMap<>();
        final IdentityHashMap<RecipeStep, StationCheck> stationCache = new IdentityHashMap<>();
        final IdentityHashMap<RecipeStep, GhostInfo> ghostInfoCache = new IdentityHashMap<>();
        final Map<String, GatherInfo> gatherCache = new HashMap<>();
        final Map<String, Quality> estimateCache = new HashMap<>();
        final Set<String> estimateVisiting = new HashSet<>();
        final Set<String> accessibleDimsNormalized = new HashSet<>();

        // 账本 undo log
        final ArrayList<ItemKey> logKeys = new ArrayList<>();
        final ArrayList<Integer> logDeltas = new ArrayList<>();

        Engine(ItemKey target, int targetCount, Map<ItemKey, Integer> stock, List<WorldStation> stations,
               IRecipeSource source, Options options, BooleanSupplier cancelled) {
            this(target, targetCount, stock, stations, source, options, cancelled, null);
        }

        Engine(ItemKey target, int targetCount, Map<ItemKey, Integer> stock, List<WorldStation> stations,
               IRecipeSource source, Options options, BooleanSupplier cancelled, MachineTreeSolver machineTrees) {
            this.target = target;
            this.targetCount = targetCount;
            this.source = source;
            this.stations = stations == null ? Collections.emptyList() : stations;
            this.options = options;
            this.cancelled = cancelled;
            this.startNanos = System.nanoTime();
            long ms = Math.max(0L, options.maxTimeMs);
            long budgetNanos = ms > 1_000_000_000L ? Long.MAX_VALUE / 4 : ms * 1_000_000L;
            this.deadlineNanos = startNanos + budgetNanos;
            copyPositiveStock(stock, this.stock);
            this.initialStock.putAll(this.stock);
            this.tools = options.toolLedger != null ? options.toolLedger : new ToolLedger(this.stock);
            this.policy = options.policy == null ? new ToolPolicy() : options.policy;
            if (options.accessibleDimensions != null) {
                for (String d : options.accessibleDimensions) {
                    if (d != null) accessibleDimsNormalized.add(normalizeDim(d));
                }
            }
            // 顶层 Engine 建一个 ghost 机器子树求解器；嵌套（machineTree）Engine 复用同一个实例。
            this.machineTrees = machineTrees != null ? machineTrees
                    : new MachineTreeSolver(this.initialStock, this.stations, this.source, this.options,
                    this.cancelled, target);
        }

        // ------------------------- 公共结果构造 -------------------------

        SimulationResult run() {
            // craftGoal：根目标 N = 新做 N 个，不用库存抵扣（库存只作为中间原料/工具在子节点消耗）。
            int covered = options.craftGoal ? 0 : takeRootStock(target, targetCount);
            int need = targetCount - covered;
            RecipeTreeNode witness = null;
            RecipeTreeNode partialTree = null;
            List<Gap> gaps = new ArrayList<>();
            Outcome out = null;
            if (need <= 0) {
                witness = RecipeTreeNode.fromStock(target, targetCount, false);
            } else {
                if (!machinePreview() && !isCancelledNow()) machineTrees.initializeRoutes(this);
                out = produce(target, need, 0);
                if (out != null && out.success) {
                    gaps = new ArrayList<>(out.gaps);
                    previewAllocated = machinePreview();
                    if (previewAllocated && gaps.stream().anyMatch(g -> g.kind == Gap.Kind.STATION))
                        partialTree = out.node;
                    else witness = out.node;
                } else {
                    if (options.allowPartialTree && out != null) partialTree = out.node;
                    if (out != null) gaps = new ArrayList<>(out.gaps);
                    if (cancelledFlag) partialTree = null;
                }
            }
            if (truncation != Truncation.NONE) recordBudgetRejection();

            // ghost 机器子树：只对最终保留的树（witness / partialTree）挂 machineTree，避免给失败分支浪费预算。
            RecipeTreeNode finalTree = witness != null ? witness : partialTree;
            if (finalTree != null && !machinePreview()) {
                // 主树直接依赖的设备先平分预算，余量再用于更深的机器依赖。
                List<RecipeTreeNode> direct = new ArrayList<>();
                collectGhostNodes(finalTree, new IdentityHashMap<>(), direct);
                if (!direct.isEmpty()) {
                    machineTrees.previewTools = tools.copy();
                    if (witness != null) machineTrees.reserveInputs(witness);
                    machineTrees.prepare(direct);
                }
                RecipeTreeNode attached = attachGhostMachineTrees(finalTree);
                if (witness != null) witness = attached;
                else partialTree = attached;
                finalTree = attached;
            }
            List<GhostMachine> ghosts = collectGhostMachines(finalTree);

            Status status;
            if (witness != null) status = Status.FEASIBLE;
            else if (cancelledFlag || toolTruncated || truncation != Truncation.NONE) status = Status.UNKNOWN;
            else status = Status.INFEASIBLE;
            List<Rejection> rej = new ArrayList<>(rejections);
            String summary = buildSummary(status, covered, need, witness, partialTree, gaps, ghosts);
            Stats stats = new Stats(nodes, 0L, cancelledFlag || toolTruncated || truncation != Truncation.NONE, truncation,
                    cancelledFlag, candidatesTried, probeNodes, probeTruncated, gatherLeaves,
                    unverifiedToolSlots, rej.size(), rejectionsDropped);
            stats.toolTruncated = toolTruncated;
            return new SimulationResult(status, target, targetCount, covered, need, witness, partialTree,
                    gaps, rej, ghosts, stats, summary, options.craftGoal, policy);
        }

        SimulationResult withElapsed(SimulationResult r, long elapsedMs) {
            Stats s = r.stats;
            Stats ns = new Stats(s.nodes, elapsedMs, s.truncated, s.truncation, s.cancelled,
                    s.candidatesTried, s.probeNodes, s.probeTruncated, s.gatherLeaves,
                    s.unverifiedToolSlots, s.rejectionCount, s.rejectionsDropped);
            ns.toolTruncated = s.toolTruncated;
            return new SimulationResult(r.status, r.target, r.targetCount, r.stockCovered, r.needed,
                    r.witness, r.partialTree, r.gaps, r.rejections, r.ghostMachines, ns, r.summary, r.craftGoal, r.toolPolicy);
        }

        private boolean machinePreview() {
            // 只有机器子树的 Engine 使用独立的搜索参数。
            return machineTrees.options != options;
        }

        /**
         * 给最终树里的每个 ghost 节点挂上「机器物品 ×1」的生产子树（machineTree）。用共享的
         * {@link MachineTreeSolver}（缓存 + visiting 递归保护 + 独立预算）。
         */
        private RecipeTreeNode attachGhostMachineTrees(RecipeTreeNode n) {
            if (n == null) return null;
            RecipeTreeNode cur = n;
            List<RecipeTreeNode> kids = cur.children;
            List<RecipeTreeNode> newKids = null;
            if (kids != null) {
                for (int i = 0; i < kids.size(); i++) {
                    RecipeTreeNode c = kids.get(i);
                    if (c == null) continue;
                    RecipeTreeNode cc = attachGhostMachineTrees(c);
                    if (cc != c) {
                        if (newKids == null) newKids = new ArrayList<>(kids);
                        newKids.set(i, cc);
                    }
                }
            }
            if (newKids != null) cur = cur.withChildren(newKids);
            if (cur.isGhost() && cur.machineTree == null && cur.ghostMachineItem != null) {
                RecipeTreeNode mt = machineTrees.machineTreeFor(cur.ghostMachineItem, this);
                if (mt != null) cur = cur.withMachineTree(mt);
            }
            return cur;
        }

        /**
         * 汇总结果树（含 children 与 machineTree 嵌套；同一个 machineTree 实例只遍历一次）里的 ghost 节点，
         * 按 machineId + minTier + deviceId + itemKey 去重，count = ghost 步骤数。
         */
        private List<GhostMachine> collectGhostMachines(RecipeTreeNode root) {
            if (root == null) return Collections.emptyList();
            List<RecipeTreeNode> ghostNodes = new ArrayList<>();
            collectGhostNodes(root, new IdentityHashMap<RecipeTreeNode, Boolean>(), ghostNodes);
            if (ghostNodes.isEmpty()) return Collections.emptyList();
            Map<String, GhostMachine> byKey = new LinkedHashMap<>();
            for (RecipeTreeNode g : ghostNodes) {
                String key = g.ghostMachineId + "|" + g.ghostMinTier + "|" + g.ghostDeviceId + "|" + g.ghostItemKey;
                GhostMachine prev = byKey.get(key);
                if (prev == null) {
                    byKey.put(key, new GhostMachine(g.ghostMachineId, g.ghostMachineName, g.ghostMinTier,
                            g.ghostDeviceId, g.ghostItemKey, 1));
                } else {
                    byKey.put(key, new GhostMachine(prev.machineId, prev.machineName, prev.minTier,
                            prev.deviceId, prev.itemKey, prev.count + 1));
                }
            }
            return new ArrayList<>(byKey.values());
        }

        private void collectGhostNodes(RecipeTreeNode n, IdentityHashMap<RecipeTreeNode, Boolean> seenTrees,
                                       List<RecipeTreeNode> out) {
            if (n == null) return;
            if (n.isGhost()) out.add(n);
            if (n.children != null) {
                for (RecipeTreeNode c : n.children) collectGhostNodes(c, seenTrees, out);
            }
            if (n.machineTree != null && seenTrees.put(n.machineTree, Boolean.TRUE) == null) {
                collectGhostNodes(n.machineTree, seenTrees, out);
            }
        }

        private String buildSummary(Status status, int covered, int need, RecipeTreeNode witness,
                                    RecipeTreeNode partialTree, List<Gap> gaps, List<GhostMachine> ghosts) {
            String head = target.displayName + " ×" + targetCount;
            if (status == Status.FEASIBLE) {
                if (unverifiedToolSlots > 0)
                    return head + " 的工具或催化剂有 " + unverifiedToolSlots + " 处未核实，请先核对库存";
                if (need == 0) return head + " 已由库存满足";
                StringBuilder sb = new StringBuilder(ghosts != null && !ghosts.isEmpty()
                        ? "主配方可行 " : "可生产 ").append(head);
                if (covered > 0) sb.append("（库存已有 ").append(covered).append("）");
                List<Gap> gather = new ArrayList<>();
                for (Gap g : gaps) if (g.kind == Gap.Kind.GATHER) gather.add(g);
                if (ghosts != null && !ghosts.isEmpty()) {
                    sb.append("；需待建机器 ").append(ghosts.size()).append(" 台：");
                    int shown = 0;
                    for (GhostMachine gm : ghosts) {
                        if (shown >= 5) {
                            sb.append(" …(共 ").append(ghosts.size()).append(" 台)");
                            break;
                        }
                        if (shown > 0) sb.append("；");
                        sb.append(gm.machineName == null || gm.machineName.isEmpty() ? gm.machineId : gm.machineName);
                        if (gm.minTier > 0) sb.append(" T").append(gm.minTier);
                        sb.append(" ×").append(gm.count);
                        shown++;
                    }
                    if (!gather.isEmpty()) sb.append("；另需采集：").append(summarizeGaps(gather));
                    sb.append("（下单时合并相同设备并核算建设材料）");
                    return sb.toString();
                }
                if (gather.isEmpty()) {
                    sb.append("，无需采集");
                } else {
                    sb.append("；需采集：").append(summarizeGaps(gather));
                }
                return sb.toString();
            }
            if (status == Status.UNKNOWN) {
                StringBuilder sb = new StringBuilder("未能在预算内判定 ").append(head)
                        .append("（").append(truncationLabel(truncation)).append("）")
                        .append("；不代表缺料/不可行，请放宽预算或重试");
                if (!gaps.isEmpty()) sb.append("；已探索缺口：").append(summarizeGaps(gaps));
                return sb.toString();
            }
            StringBuilder sb = new StringBuilder("无法生产 ").append(head).append("（已穷尽当前配方/站点/库存）");
            if (!gaps.isEmpty()) {
                sb.append("：").append(summarizeGaps(gaps));
            } else if (!rejections.isEmpty()) {
                sb.append("：").append(rejections.get(0).detail);
            }
            return sb.toString();
        }

        private String truncationLabel(Truncation t) {
            switch (t) {
                case NODES: return "达到节点上限 " + options.maxNodes;
                case TIME: return "超过时间上限 " + options.maxTimeMs + "ms";
                case DEPTH: return "达到深度上限 " + options.maxDepth;
                case CANDIDATES: return "达到每节点候选上限 " + options.maxCandidatesPerNode;
                case ALTERNATIVES: return "达到每槽替代上限 " + options.maxAlternativesPerIngredient;
                case CANCELLED: return "已取消";
                default: return toolTruncated ? "工具制造搜索预算耗尽" : "无";
            }
        }

        private String summarizeGaps(List<Gap> gaps) {
            if (gaps == null || gaps.isEmpty()) return "无";
            Map<String, long[]> byItem = new LinkedHashMap<>();
            for (Gap g : gaps) {
                if (g.item == null) continue;
                String key = g.kind + "|" + g.item.canonicalKey() + "|" + g.detail;
                long[] acc = byItem.computeIfAbsent(key, k -> new long[]{0L});
                acc[0] += g.missingCount;
            }
            StringBuilder sb = new StringBuilder();
            int shown = 0;
            for (Map.Entry<String, long[]> e : byItem.entrySet()) {
                if (shown >= 5) {
                    sb.append(" …(共 ").append(byItem.size()).append(" 项)");
                    break;
                }
                if (shown > 0) sb.append("；");
                String[] parts = e.getKey().split("\\|", 3);
                sb.append(parts[2]).append(" [").append(parts[0]).append(" ×").append(e.getValue()[0]).append("]");
                shown++;
            }
            return sb.toString();
        }

        // ------------------------- 账本 -------------------------

        private int ledgerMark() {
            return logKeys.size();
        }

        private void ledgerAdd(ItemKey key, int delta) {
            if (key == null || delta == 0) return;
            int before = stock.getOrDefault(key, 0);
            int after = (int) Math.max(0L, Math.min(1_000_000_000L, (long) before + delta));
            if (after <= 0) stock.remove(key);
            else stock.put(key, after);
            logKeys.add(key);
            logDeltas.add(after - before);
        }

        private void ledgerRollback(int mark) {
            if (mark < 0 || mark > logKeys.size()) return;
            for (int i = logKeys.size() - 1; i >= mark; i--) {
                ItemKey key = logKeys.get(i);
                int delta = logDeltas.get(i);
                if (key == null) {
                    tools.rollback(delta);
                    continue;
                }
                int cur = stock.getOrDefault(key, 0);
                int restored = cur - delta;
                if (restored <= 0) stock.remove(key);
                else stock.put(key, restored);
            }
            while (logKeys.size() > mark) {
                logKeys.remove(logKeys.size() - 1);
                logDeltas.remove(logDeltas.size() - 1);
            }
        }

        private void restoreStock(Map<ItemKey, Integer> snapshot) {
            stock.clear();
            stock.putAll(snapshot);
        }

        int takeRootStock(ItemKey item, int want) {
            List<ItemKey> keys = new ArrayList<>();
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                if (e.getValue() != null && e.getValue() > 0 && matchesKey(e.getKey(), item)) keys.add(e.getKey());
            }
            keys.sort((a, b) -> Boolean.compare(!a.equals(item), !b.equals(item)));
            int remaining = want;
            for (ItemKey key : keys) {
                if (remaining <= 0) break;
                int avail = stock.getOrDefault(key, 0);
                int take = Math.min(avail, remaining);
                if (take <= 0) continue;
                ledgerAdd(key, -take);
                remaining -= take;
            }
            return want - remaining;
        }

        /** 库存具体 key 与模式 key 的双向匹配（优先 concrete.matches(pattern)，兼容通配库存）。 */
        private static boolean matchesKey(ItemKey concrete, ItemKey pattern) {
            if (concrete == null || pattern == null) return false;
            return concrete.matches(pattern) || pattern.matches(concrete);
        }

        // ------------------------- 预算 / 取消 -------------------------

        private void markTruncation(Truncation t) {
            if (truncation == Truncation.NONE || (truncation != Truncation.CANCELLED
                    && (t == Truncation.TIME || t == Truncation.NODES))) truncation = t;
        }

        private boolean isCancelledNow() {
            if (cancelledFlag) return true;
            if (cancelled != null && cancelled.getAsBoolean()) {
                cancelledFlag = true;
                truncation = Truncation.CANCELLED;
                return true;
            }
            return false;
        }

        /** 深度 / 时间 / 取消检查（节点数在 produce 入口单独计）。 */
        private boolean toolLimitReached() {
            if (toolDeadline == Long.MAX_VALUE || nodes < toolNodeLimit && System.nanoTime() < toolDeadline)
                return false;
            toolTruncated = true;
            return true;
        }

        private boolean aborted(int depth) {
            if (isCancelledNow()) return true;
            if (System.nanoTime() > deadlineNanos) {
                markTruncation(Truncation.TIME);
                return true;
            }
            // 当前节点仍可直接用库存完成，只有进入下一层才需要新的节点额度。
            if (nodes >= options.maxNodes && (depth >= ancestorList.size() || truncation == Truncation.NODES)) {
                markTruncation(Truncation.NODES);
                return true;
            }
            if (toolLimitReached()) return true;
            if (depth > options.maxDepth) {
                markTruncation(Truncation.DEPTH);
                return true;
            }
            return false;
        }

        private void recordBudgetRejection() {
            Rejection.Reason reason = truncation == Truncation.CANCELLED ? Rejection.Reason.CANCELLED
                    : truncation == Truncation.NODES ? Rejection.Reason.BUDGET_NODES
                    : truncation == Truncation.TIME ? Rejection.Reason.BUDGET_TIME
                    : truncation == Truncation.DEPTH ? Rejection.Reason.BUDGET_DEPTH
                    : truncation == Truncation.CANDIDATES ? Rejection.Reason.BUDGET_CANDIDATES
                    : Rejection.Reason.BUDGET_ALTERNATIVES;
            reject(reason, target, Math.max(1, targetCount), null, null, truncationLabel(truncation), 0);
        }

        // ------------------------- 拒绝原因 -------------------------

        private void reject(Rejection.Reason reason, ItemKey item, int needed, RecipeStep recipe,
                            ItemKey alt, String detail, int depth) {
            String key = reason + "|" + (item == null ? "" : item.canonicalKey()) + "|"
                    + (recipe == null ? "" : recipe.recipeId) + "|" + (alt == null ? "" : alt.canonicalKey());
            if (!rejectionKeys.add(key)) return;
            if (rejections.size() >= Math.max(0, options.maxRejections)) {
                rejectionsDropped++;
                return;
            }
            rejections.add(new Rejection(reason, item, Math.max(0, needed), recipe, alt, detail, depth));
        }

        private void recordCycle(ItemKey item, int needed, RecipeStep recipe, ItemKey alt, int depth, boolean exact) {
            String detail;
            if (exact) {
                detail = "祖先环（精确 key）：" + (alt != null ? alt.canonicalKey() : item.canonicalKey());
            } else {
                detail = "祖先环（同矿辞材料等价）：" + (alt != null ? alt.canonicalKey() : item.canonicalKey());
            }
            reject(exact ? Rejection.Reason.CYCLE : Rejection.Reason.MATERIAL_CYCLE, item, needed, recipe, alt, detail, depth);
        }

        // ------------------------- 祖先 / 环 -------------------------

        private boolean blockedByAncestor(ItemKey key) {
            if (key == null) return true;
            if (RecipeSelection.matchesAnyVisiting(key, ancestors)) return true;
            return RecipeDirection.repeatsMaterial(key, ancestorList);
        }

        // ------------------------- 可获取资源 -------------------------

        private static String normalizeDim(String d) {
            StringBuilder sb = new StringBuilder(d.length());
            for (int i = 0; i < d.length(); i++) {
                char c = d.charAt(i);
                if (c == ' ' || c == '_' || c == '-') continue;
                sb.append(Character.toLowerCase(c));
            }
            return sb.toString();
        }

        GatherInfo gatherInfo(ItemKey item) {
            if (item == null) return null;
            String key = item.canonicalKey();
            if (gatherCache.containsKey(key)) return gatherCache.get(key);
            GatherInfo info = null;
            GatherProvider provider = options.gatherProvider;
            if (provider != null) {
                Set<String> rawDims = provider.gatherDimensions(item);
                if (rawDims != null) {
                    LinkedHashSet<String> dims = new LinkedHashSet<>();
                    for (String d : rawDims) if (d != null) dims.add(d);
                    List<String> list = new ArrayList<>(dims);
                    int tier = Math.max(0, provider.gatherTier(item));
                    boolean accessible;
                    String matched = null;
                    if (list.isEmpty()) {
                        accessible = true;
                    } else {
                        accessible = false;
                        for (String d : list) {
                            if (accessibleDimsNormalized.contains(normalizeDim(d))) {
                                accessible = true;
                                matched = d;
                                break;
                            }
                        }
                    }
                    info = new GatherInfo(accessible, tier, Collections.unmodifiableList(list), matched);
                }
            }
            gatherCache.put(key, info);
            return info;
        }

        private int gatherTierOf(ItemKey item) {
            GatherInfo gi = gatherInfo(item);
            return gi == null ? 0 : gi.tier;
        }

        private List<String> dimsOf(ItemKey item) {
            GatherInfo gi = gatherInfo(item);
            return gi == null ? Collections.emptyList() : gi.dimensions;
        }

        String gatherReason(ItemKey item, int need, GatherInfo gi) {
            return "需采集 " + item.displayName + " ×" + need + "（" + gi.dimLabel() + "，T" + gi.tier + "）";
        }

        private String dimensionReason(ItemKey item, int need, GatherInfo gi) {
            return "维度未勾选：需 " + item.displayName + " ×" + need
                    + "（可采维度：" + (gi.dimensions.isEmpty() ? "不限" : String.join("/", gi.dimensions))
                    + "，T" + gi.tier + "）";
        }

        private String missingReason(ItemKey item, int need) {
            return "缺少 " + item.displayName + " ×" + need + "（不在库存，也不在可获取配置 / 无可用配方）";
        }

        Gap makeGap(Gap.Kind kind, ItemKey item, int missing, String detail) {
            GatherInfo gi = gatherInfo(item);
            int tier = gi == null ? 0 : gi.tier;
            List<String> dims = gi == null ? Collections.emptyList() : gi.dimensions;
            String matched = gi == null ? null : (kind == Gap.Kind.GATHER ? gi.matchedDimension : null);
            return new Gap(kind, item, Math.max(1, missing), detail, tier, dims, matched);
        }

        // ------------------------- 结果叶子 / 缺口 -------------------------

        private Outcome leafOutcome(ItemKey item, int required, int have, Gap.Kind kind, String detail) {
            return leafOutcome(item, required, have, kind, detail, gatherTierOf(item), dimsOf(item), null);
        }

        private Outcome leafOutcome(ItemKey item, int required, int have, Gap.Kind kind, String detail,
                                    int tier, List<String> dims, String matchedDim) {
            int req = Math.max(1, required);
            int h = Math.max(0, Math.min(have, req));
            int missing = Math.max(1, req - h);
            RecipeTreeNode node = RecipeTreeNode.missingLeaf(item, req, h, false, detail);
            Gap gap = new Gap(kind, item, missing, detail, tier, dims, matchedDim);
            List<Gap> gaps = new ArrayList<>(1);
            gaps.add(gap);
            return Outcome.failure(node, gaps);
        }

        private Outcome gatherOutcome(ItemKey item, int need, GatherInfo gi) {
            gatherLeaves++;
            String detail = gatherReason(item, need, gi);
            RecipeTreeNode node = RecipeTreeNode.missingLeaf(item, need, 0, false, detail);
            Gap gap = new Gap(Gap.Kind.GATHER, item, Math.max(1, need), detail, gi.tier, gi.dimensions, gi.matchedDimension);
            List<Gap> gaps = new ArrayList<>(1);
            gaps.add(gap);
            return Outcome.success(node, gaps, new Quality(0, gi.tier, 1, Math.max(1, need), 0, 0), true);
        }

        private Outcome budgetFailure(ItemKey item, int need, String detail, String reason) {
            int req = Math.max(1, need);
            RecipeTreeNode node = RecipeTreeNode.unverifiedLeaf(item, req, 0, false);
            Gap gap = new Gap(Gap.Kind.BUDGET, item, req, reason + "：" + detail, gatherTierOf(item), dimsOf(item), null);
            List<Gap> gaps = new ArrayList<>(1);
            gaps.add(gap);
            return Outcome.failure(node, gaps);
        }

        // ------------------------- 缺口比较（选 partialTree） -------------------------

        private static int gapKindRank(Gap.Kind kind) {
            switch (kind) {
                case DIMENSION_UNAVAILABLE: return 0;
                case STATION: return 1;
                case MISSING: return 2;
                case CYCLE: return 3;
                case BUDGET: return 4;
                default: return 5;
            }
        }

        /** 残缺树偏好键：硬缺口越“可修复”越好（维度<站点<缺料<成环<预算），其次采集 tier/种类/数量越少越好。 */
        private static boolean supportedMaterial(RecipeTreeNode node) {
            if (node == null || node.catalyst) return false;
            if (node.fromStockCount > 0) return true;
            for (RecipeTreeNode child : node.children) if (supportedMaterial(child)) return true;
            return false;
        }

        private static int[] partialKey(Outcome outcome) {
            List<Gap> gaps = outcome.gaps;
            int hardRank = -1;
            int hardCount = 0;
            int gatherTier = 0;
            int gatherKinds = 0;
            long gatherQty = 0L;
            if (gaps != null) {
                for (Gap g : gaps) {
                    if (g.kind == Gap.Kind.GATHER) {
                        gatherKinds++;
                        gatherQty += g.missingCount;
                        gatherTier = Math.max(gatherTier, g.tier);
                    } else {
                        hardCount++;
                        hardRank = Math.max(hardRank, gapKindRank(g.kind));
                    }
                }
            }
            if (hardRank < 0) hardRank = 9;
            // 单个未展开的预算叶不能挤掉已有原料依据的主链。环路不会因深度获奖。
            int unexplored = hardRank == gapKindRank(Gap.Kind.BUDGET)
                    && gatherKinds == 0 && !supportedMaterial(outcome.node) ? 1 : 0;
            return new int[]{unexplored, hardRank, hardCount, gatherTier, gatherKinds,
                    (int) Math.min(Integer.MAX_VALUE, gatherQty)};
        }

        private static Outcome betterPartial(Outcome a, Outcome b) {
            if (a == null) return b;
            if (b == null) return a;
            int[] ka = partialKey(a);
            int[] kb = partialKey(b);
            for (int i = 0; i < ka.length; i++) {
                if (ka[i] != kb[i]) return ka[i] < kb[i] ? a : b;
            }
            return a;
        }

        private static int comparePartial(Outcome a, Outcome b) {
            int[] ka = partialKey(a);
            int[] kb = partialKey(b);
            for (int i = 0; i < ka.length; i++) {
                if (ka[i] != kb[i]) return Integer.compare(ka[i], kb[i]);
            }
            return 0;
        }

        // ------------------------- 候选 / 条件 -------------------------

        private List<RecipeStep> enabledCandidates(ItemKey item) {
            String key = item.canonicalKey();
            List<RecipeStep> cached = recipeCache.get(key);
            if (cached != null) return cached;
            List<RecipeStep> out = new ArrayList<>();
            List<RecipeStep> raw;
            try {
                raw = source.enabledProductionRecipes(item);
            } catch (RuntimeException e) {
                raw = null;
            }
            if (raw != null) {
                for (RecipeStep step : raw) {
                    if (step == null || step.primaryOutput == null) continue;
                    if (!ProductionPlanner.matchesTargetOrToolFamily(step.primaryOutput, item)) continue;
                    out.add(step);
                }
            }
            recipeCache.put(key, out);
            return out;
        }

        StationCheck stationCheck(RecipeStep step) {
            if (step.usesReusableInputs()) return computeStationCheck(step);
            StationCheck cached = stationCache.get(step);
            if (cached != null) return cached;
            StationCheck result = computeStationCheck(step);
            stationCache.put(step, result);
            return result;
        }

        private StationCheck computeStationCheck(RecipeStep step) {
            if (step.kind == RecipeStep.Kind.CRAFTING_2X2) {
                WorldStation chosen = options.origin == null ? null
                        : ProductionPlanner.StationSelectionPolicy.selectCrafting2x2Station(stations, options.origin);
                return StationCheck.ok(chosen);
            }
            StageMetrics.MachineSlots slots = StageMetrics.machineSlots(step);
            WorldStation bestStation = null;
            int bestInstalled = -1;
            int bestScore = Integer.MIN_VALUE;
            Rejection.Reason bestReason = null;
            String bestDetail = null;
            int bestProgress = -1;
            boolean anyRecognized = false;
            int highestTier = -1;
            for (WorldStation s : stations) {
                if (s == null) continue;
                boolean gt = s.type == StationType.GT_SINGLEBLOCK || s.type == StationType.GT_MULTIBLOCK;
                boolean recognized;
                if (gt) {
                    recognized = s.matchesGtMap(step.machineId) || s.extraMachineIds.contains(step.machineId);
                } else {
                    recognized = s.supportsMachine(step.machineId, 0, 0, false)
                            || s.supportsMachine(step.machineId, step.minTier, 0, false)
                            || s.supportsMachine(step.machineId, step.minTier, step.requiredHeat, step.requiresCleanroom);
                }
                if (!recognized) continue;
                anyRecognized = true;
                highestTier = Math.max(highestTier, s.tier);

                // 逐项条件检查，progress 越大越接近可用（用于挑选最有信息量的失败原因）。
                Rejection.Reason reason = null;
                String detail = null;
                int progress;
                boolean tierApplies = gt || s.type == StationType.NASA_T1_WORKBENCH;
                if (s.isUnderpowered()) {
                    progress = 1;
                    reason = Rejection.Reason.STATION_UNPOWERED;
                    detail = "站点欠压（蒸汽/供电不足）：" + s.displayName;
                } else if (tierApplies && s.tier < step.minTier) {
                    progress = 2;
                    reason = Rejection.Reason.STATION_TIER_TOO_LOW;
                    detail = "站点电压不足：配方需要 T" + step.minTier + "，已绑定同类站点最高 T" + highestTier
                            + "（" + s.displayName + " 为 T" + s.tier + "）";
                } else if (step.requiredHeat > 0 && s.heatCapacity < step.requiredHeat) {
                    progress = 3;
                    reason = Rejection.Reason.HEAT_TOO_LOW;
                    detail = "炉温不足：需要 " + step.requiredHeat + " K，站点 " + s.displayName
                            + " 仅 " + s.heatCapacity + " K";
                } else if (step.requiresCleanroom && !s.insideCleanroom) {
                    progress = 4;
                    reason = Rejection.Reason.NO_CLEANROOM;
                    detail = "需要超净间：" + s.displayName + " 不在超净间内";
                } else if (!s.supportsMachine(step.machineId, step.minTier, step.requiredHeat, step.requiresCleanroom)) {
                    progress = 2;
                    reason = Rejection.Reason.STATION_MISSING;
                    detail = "站点不满足配方条件：" + s.displayName;
                } else if (!s.supportsCircuit(step.requiredCircuit)) {
                    progress = 5;
                    reason = Rejection.Reason.NO_CIRCUIT;
                    detail = "站点不支持编程电路 #" + step.requiredCircuit + "：" + s.displayName;
                } else if (!slots.fits(s, step)) {
                    progress = 6;
                    reason = Rejection.Reason.SLOT_LIMIT;
                    detail = "输入输出槽/仓室不足：" + s.displayName;
                } else {
                    progress = 7;
                }

                if (progress == 7) {
                    int score = (step.requiredCircuit >= 0 && s.configuredCircuit == step.requiredCircuit ? 100000 : 0)
                            + Math.max(0, s.tier) * 1000 + Math.min(999, Math.max(0, s.getMachineSpeedRank()));
                    int installed = step.installedCount(s, stock);
                    if (installed < 0) continue;
                    if (installed > bestInstalled || installed == bestInstalled && score > bestScore) {
                        bestInstalled = installed;
                        bestScore = score;
                        bestStation = s;
                    }
                } else if (progress > bestProgress) {
                    bestProgress = progress;
                    bestReason = reason;
                    bestDetail = detail;
                }
            }
            if (bestStation != null) return StationCheck.ok(bestStation);
            if (step.kind == RecipeStep.Kind.CHISEL) return StationCheck.ok(null);
            if (step.reusableInputs(null, stock) == null)
                return StationCheck.fail(Rejection.Reason.TOOL_UNVERIFIED, "机内及库存缺少配方必需的非消耗材料");
            if (!anyRecognized) {
                StringBuilder need = new StringBuilder("未绑定可执行 ").append(step.machineId).append(" 的站点（需要 T")
                        .append(step.minTier);
                if (step.requiredHeat > 0) need.append("，").append(step.requiredHeat).append(" K");
                if (step.requiresCleanroom) need.append("，超净间");
                if (step.requiredCircuit > 0) need.append("，电路 #").append(step.requiredCircuit);
                need.append("）");
                return StationCheck.fail(Rejection.Reason.STATION_MISSING, need.toString());
            }
            if (bestReason == null) {
                return StationCheck.fail(Rejection.Reason.STATION_MISSING, "没有可用站点：" + step.machineId);
            }
            return StationCheck.fail(bestReason, bestDetail);
        }

        // ------------------------- 数量感知的乐观排序估计（可达性优先；仅排序，不用于剪枝） -------------------------

        /** 初始库存里能匹配 item 的总数量（只用于排序估计；不考虑祖先/共享消耗）。 */
        private int initialAvailability(ItemKey item) {
            int sum = 0;
            for (Map.Entry<ItemKey, Integer> e : initialStock.entrySet()) {
                if (e.getValue() != null && e.getValue() > 0 && matchesKey(e.getKey(), item)) {
                    sum = capAdd(sum, e.getValue());
                }
            }
            return sum;
        }

        /**
         * 数量感知的乐观路线估计：先扣初始库存（可见部分），剩余量取「直接可采集」与「递归配方」中最好的估计。
         * 仅用于候选/替代排序（可达性优先于深度）：不参与可行性判定、也不做剪枝；预算耗尽或成环时返回
         * {@link Quality#INF}（排最后，实际仍会被探索）。库存覆盖则返回 ZERO（视为 tier 0，可压过需要采集的路线）。
         */
        private Quality est(ItemKey item, int need) {
            if (need <= 0) return Quality.ZERO;
            String key = item.canonicalKey() + "|" + need;
            Quality memo = estimateCache.get(key);
            if (memo != null) return memo;
            if (estimateVisiting.contains(item.canonicalKey())) return Quality.INF;
            int avail = initialAvailability(item);
            if (avail >= need) {
                estimateCache.put(key, Quality.ZERO);
                return Quality.ZERO;
            }
            // 矿辞替代排序不能为每种金属、木材先走一遍完整生产链。
            if (!toolDemand.isEmpty() || machinePreview() || previewWithoutBench
                    || RecipeSelection.isStandardMetalIngotKey(item))
                return new Quality(0, 0, 1, need - avail, 1, 1);
            if (probeNodes >= Math.max(1, options.maxProbeNodes) || System.nanoTime() > deadlineNanos || cancelledFlag || toolLimitReached()) {
                probeTruncated = true;
                if (cancelledFlag) return Quality.INF;
                // probe 预算只服务于排序：耗尽后退化为「浅层估计」，绝不能返回 INF 把后续候选整体垫底，
                // 否则候选截断（maxCandidatesPerNode）会优先丢掉排在后面的库存/可采路线。
                int shallowRemaining = need - Math.max(0, avail);
                GatherInfo shallowGather = gatherInfo(item);
                if (shallowGather != null && shallowGather.accessible) {
                    return new Quality(0, shallowGather.tier, 1, shallowRemaining, 0, 0);
                }
                return new Quality(0, 0, 1, shallowRemaining, 1, 1);
            }
            probeNodes++;
            estimateVisiting.add(item.canonicalKey());
            try {
                int remaining = need - Math.max(0, avail);
                Quality best = Quality.INF;
                GatherInfo gi = gatherInfo(item);
                if (gi != null) {
                    Quality g = gi.accessible ? new Quality(0, gi.tier, 1, remaining, 0, 0)
                            : new Quality(1, gi.tier, 1, remaining, 0, 0);
                    if (g.compareTo(best) < 0) best = g;
                }
                // 只有「没有真实可用配方」的物品才把 ghost 路线计入估计：有真实站点 / 手工路线时
                // 估计与旧行为完全一致（不改变既有路线的排序 / 截断）；没有真实路线时 ghost 路线才可达。
                List<RecipeStep> steps = enabledCandidates(item);
                boolean anyUsable = false;
                for (RecipeStep step : steps) {
                    if (step.minTier > options.maxVoltageTier) continue;
                    if (stationCheck(step).ok) {
                        anyUsable = true;
                        break;
                    }
                }
                for (RecipeStep step : steps) {
                    if (step.minTier > options.maxVoltageTier) continue;
                    if (stationCheck(step).ok) {
                        Quality e = estRecipe(step, remaining);
                        if (e.compareTo(best) < 0) best = e;
                    } else if (!anyUsable && ghostAllowed(step)) {
                        Quality ge = estRecipe(step, remaining).withMinCls(2);
                        if (ge.compareTo(best) < 0) best = ge;
                    }
                }
                estimateCache.put(key, best);
                return best;
            } finally {
                estimateVisiting.remove(item.canonicalKey());
            }
        }

        /** 单个候选配方的乐观估计：批次 -> 逐消耗槽取替代项估计的最小值 -> AND 合并。 */
        private Quality estRecipe(RecipeStep step, int need) {
            if (need <= 0) return Quality.ZERO;
            int batches = batchesFor(step, need);
            Quality q = new Quality(0, 0, 0, 0, 1, Math.max(1, step.durationTicks));
            for (IngredientSpec spec : IngredientSpec.allocationOrder(step.inputs)) {
                if (spec.isProgrammedCircuit || spec.nonConsumed || spec.count <= 0) continue;
                if (spec.alternatives.isEmpty()) return Quality.INF;
                int slotNeed = safeMul(spec.count, batches);
                Quality slotMin = Quality.INF;
                for (ItemKey alt : spec.alternatives) {
                    if (alt == null) continue;
                    Quality e = est(alt, slotNeed);
                    if (e.compareTo(slotMin) < 0) slotMin = e;
                }
                int cls = Math.max(q.cls, slotMin.cls);
                int tier = Math.max(q.tier, slotMin.tier);
                int kinds = capAdd(q.kinds, slotMin.kinds);
                long qty = capAdd(q.qty, slotMin.qty);
                int steps = capAdd(q.steps, slotMin.steps);
                long cost = capAdd(q.cost, slotMin.cost);
                q = new Quality(cls, tier, kinds, qty, steps, cost);
            }
            return q;
        }

        private static int capAdd(int a, int b) {
            long s = (long) a + b;
            return s >= 1_000_000_000L ? 1_000_000_000 : (int) s;
        }

        private static long capAdd(long a, long b) {
            if (a >= 1_000_000_000_000L || b >= 1_000_000_000_000L) return 1_000_000_000_000L;
            long s = a + b;
            return Math.min(s, 1_000_000_000_000L);
        }

        // ------------------------- 核心：produce -------------------------

        private Outcome produce(ItemKey item, int need, int depth) {
            if (nodes >= Math.max(0, options.maxNodes)) {
                markTruncation(Truncation.NODES);
                return budgetFailure(item, need, "搜索节点上限 " + options.maxNodes + " 已用尽", "预算截断");
            }
            if (aborted(depth)) {
                String why = toolLimitReached() ? "工具制造搜索预算耗尽" : truncationLabel(truncation);
                return budgetFailure(item, need, why, "预算截断");
            }
            nodes++;
            if (need <= 0) {
                return Outcome.success(RecipeTreeNode.fromStock(item, 0, false), new ArrayList<>(),
                        Quality.ZERO, false);
            }
            boolean exactAncestor = RecipeSelection.matchesAnyVisiting(item, ancestors);
            boolean materialAncestor = !exactAncestor && RecipeDirection.repeatsMaterial(item, ancestorList);
            if (exactAncestor || materialAncestor) {
                recordCycle(item, need, null, item, depth, exactAncestor);
                String why = exactAncestor
                        ? "成环（祖先已包含 " + item.canonicalKey() + "）"
                        : "材料环（与祖先同矿辞等价）：" + item.canonicalKey();
                return leafOutcome(item, need, 0, Gap.Kind.CYCLE, why);
            }
            ancestors.add(item);
            ancestorList.add(item);
            try {
                return produceInner(item, need, depth);
            } finally {
                ancestors.remove(item);
                if (!ancestorList.isEmpty()) ancestorList.remove(ancestorList.size() - 1);
            }
        }

        /** 候选展开（祖先已包含 item）。按数量感知估计排序后 DFS：返回第一条可满足路线（不保证全局最优）。 */
        private Outcome produceInner(ItemKey item, int need, int depth) {
            List<RecipeStep> raw = enabledCandidates(item);
            String key = item.canonicalKey();
            String lockedPin = policy.pins.get(key);
            String softPin = policy.preferred.get(key);
            if (lockedPin != null) {
                List<RecipeStep> selected = new ArrayList<>();
                for (RecipeStep r : raw) if (PinnedRecipeSpec.matchesPinned(r,lockedPin))
                    selected.add(PinnedRecipeSpec.narrowStepToPinnedInputs(r,lockedPin));
                if (selected.isEmpty()) return leafOutcome(item,need,0,Gap.Kind.MISSING,"锁定配方不可用 " + item.displayName);
                raw = selected;
            }
            int demand = toolDemand.getOrDefault(item,0);
            if (demand > 0 || ProductionPlanner.isBestMaterialToolTarget(item)) {
                List<RecipeStep> tools = new ArrayList<>();
                for (RecipeStep r : raw) {
                    ItemKey out = r.primaryOutput;
                    int capacity = ToolLedger.capacity(out);
                    if (demand > 0 && (capacity <= 0 || ToolLedger.copies(demand,capacity) > 4096)
                            || !policy.accepts(out, ToolFacts.first(out))) continue;
                    tools.add(r);
                }
                if (tools.isEmpty() && !raw.isEmpty()) {
                    Integer grade = policy.exact(item);
                    String gradeText = grade == null ? "" : "（指定等级 " + grade + "）";
                    return leafOutcome(item,need,0,Gap.Kind.MISSING,"无符合等级、材质和耐久要求的工具配方" + gradeText);
                }
                raw = tools;
            }
            GatherInfo gi = demand > 0 || lockedPin != null ? null : gatherInfo(item);

            // 1) 先按电压/站点条件过滤候选，并记录拒绝原因。
            //    站点条件不满足（且不是手工合成/凿子）的配方在允许 ghost 时作为「待建机器」候选留用。
            List<RecipeStep> usable = new ArrayList<>();
            List<RecipeStep> ghostUsable = new ArrayList<>();
            List<RecipeStep> missingBench = new ArrayList<>();
            for (RecipeStep step : raw) {
                if (step.minTier > options.maxVoltageTier) {
                    reject(Rejection.Reason.VOLTAGE_TOO_LOW, item, need, step, null,
                            "配方需要 T" + step.minTier + "，当前最高电压 T" + options.maxVoltageTier, depth);
                    continue;
                }
                StationCheck sc = stationCheck(step);
                if (!sc.ok) {
                    reject(sc.reason, item, need, step, null, sc.detail, depth);
                    if (step.kind == RecipeStep.Kind.CRAFTING_3X3 && sc.reason == Rejection.Reason.STATION_MISSING)
                        missingBench.add(step);
                    // An existing machine with missing power, circuit, heat, or cleanroom needs attention, not a duplicate.
                    if ((sc.reason == Rejection.Reason.STATION_MISSING || sc.reason == Rejection.Reason.STATION_TIER_TOO_LOW)
                            && ghostAllowed(step)) ghostUsable.add(step);
                    continue;
                }
                usable.add(step);
            }

            // 只允许在独立设备预览或隔离的工作台预览中假设工作台存在。
            // 保留工作台缺口，同时让先做的锤子能继续用于扳手、管道等后续槽位。
            // 工具还可能同时有背包装配与工作台直合。后者须参与排序，但缺台时只能作隔离预览。
            if ((machinePreview() || previewWithoutBench || demand > 0 || ProductionPlanner.isBestMaterialToolTarget(item))
                    && (gi == null || !gi.accessible)) usable.addAll(missingBench);

            // 2) 既没有可用配方也没有 ghost 候选：可采集 → 需采集缺口；否则维度未勾选 / 站点条件 / 缺料。
            if (usable.isEmpty() && ghostUsable.isEmpty()) {
                if (!missingBench.isEmpty() && (gi == null || !gi.accessible)) {
                    // 普通求解与预览隔离，预览的物品、耐久和工序一律不能作为真实可执行计划。
                    int mark = ledgerMark();
                    int before = unverifiedToolSlots;
                    previewWithoutBench = true;
                    try {
                        Outcome preview = tryRecipes(missingBench, List.of(), item, need, depth, demand, softPin);
                        if (preview != null) {
                            List<Gap> pending = new ArrayList<>(preview.gaps);
                            if (!preview.success) pending.add(makeGap(Gap.Kind.STATION, item, need, "缺少 3×3 工作台"));
                            return Outcome.failure(preview.node, pending);
                        }
                        return budgetFailure(item, need, "工作台配方尚未展开", "预算截断");
                    } finally {
                        previewWithoutBench = false;
                        ledgerRollback(mark);
                        unverifiedToolSlots = before;
                    }
                }
                if (gi != null && gi.accessible) {
                    return gatherOutcome(item, need, gi);
                }
                Outcome dimLeaf = null;
                if (gi != null) {
                    reject(Rejection.Reason.INACCESSIBLE_DIMENSION, item, need, null, null,
                            "可采维度 " + String.join("/", gi.dimensions) + " 未被勾选", depth);
                    dimLeaf = leafOutcome(item, need, 0, Gap.Kind.DIMENSION_UNAVAILABLE,
                            dimensionReason(item, need, gi), gi.tier, gi.dimensions, null);
                }
                Outcome stationLeaf = null;
                if (!raw.isEmpty()) {
                    String detail = stationDetailFor(raw);
                    boolean missingInput = raw.stream().allMatch(step ->
                            stationCheck(step).reason == Rejection.Reason.TOOL_UNVERIFIED);
                    stationLeaf = missingInput ? leafOutcome(item, need, 0, Gap.Kind.MISSING, detail)
                            : leafOutcome(item, need, 0, Gap.Kind.STATION, "配方暂不可用（站点/电压/条件不满足）：" + detail);
                }
                if (raw.isEmpty() && gi == null) {
                    reject(Rejection.Reason.NO_RECIPE, item, need, null, null,
                            "没有可用的生产配方，且不在可获取配置", depth);
                    return leafOutcome(item, need, 0, Gap.Kind.MISSING, missingReason(item, need));
                }
                if (dimLeaf != null && stationLeaf != null) {
                    return comparePartial(dimLeaf, stationLeaf) <= 0 ? dimLeaf : stationLeaf;
                }
                if (dimLeaf != null) return dimLeaf;
                if (stationLeaf != null) return stationLeaf;
                return leafOutcome(item, need, 0, Gap.Kind.MISSING, missingReason(item, need));
            }

            Outcome attempted = tryRecipes(usable, ghostUsable, item, need, depth, demand, softPin);
            if (attempted != null && attempted.success) return attempted;
            if (gi != null) {
                if (gi.accessible) return gatherOutcome(item, need, gi);
                Outcome dim = leafOutcome(item, need, 0, Gap.Kind.DIMENSION_UNAVAILABLE,
                        dimensionReason(item, need, gi), gi.tier, gi.dimensions, null);
                attempted = betterPartial(attempted, dim);
            }
            if (attempted != null) return attempted;
            if (cancelledFlag || truncation != Truncation.NONE || toolLimitReached())
                return budgetFailure(item, need, toolLimitReached() ? "工具制造搜索预算耗尽"
                        : truncationLabel(truncation), "预算截断");
            return leafOutcome(item, need, 0, Gap.Kind.MISSING, missingReason(item, need));
        }

        private Outcome tryRecipes(List<RecipeStep> usable, List<RecipeStep> ghostUsable, ItemKey item,
                                    int need, int depth, int demand, String pin) {
            boolean metal = RecipeSelection.isStandardMetalIngotKey(item);
            boolean tool = demand > 0 || ProductionPlanner.isBestMaterialToolTarget(item);
            // 设备及其前置工具在同一个候选集比较。主链仍优先现有站点。
            boolean combine = metal || tool || machinePreview() || previewWithoutBench || !toolDemand.isEmpty();
            List<Option> choices = new ArrayList<>();
            addChoices(choices, usable, false, need, demand, metal, tool);
            if (combine) addChoices(choices, ghostUsable, true, need, demand, metal, tool);
            Outcome best = tryChoices(choices, item, need, depth, pin, tool);
            if (combine || ghostUsable.isEmpty() || best != null && best.success || aborted(depth)) return best;
            choices.clear();
            addChoices(choices, ghostUsable, true, need, demand, false, tool);
            Outcome next = tryChoices(choices, item, need, depth, pin, tool);
            return next != null && next.success ? next : betterPartial(best, next);
        }

        Routes routes() {
            return machineTrees.routes(toolDemand.keySet());
        }

        // 输入深度取最慢槽，槽内取最佳替代。已计划的工具从逐件账本读取，不靠初始库存猜测。
        private int inputRank(RecipeStep step, int batches, long shortage, Routes routes) {
            boolean reusable = step.usesReusableInputs();
            boolean wears = step.isCraftingRecipe() || step.isTreeFarm();
            int rank = 0;
            int unknown = 0;
            Routes unrestricted = toolDemand.isEmpty() ? routes : machineTrees.routes(Set.of());
            for (IngredientSpec spec : step.inputs) {
                if (spec.isProgrammedCircuit || (!spec.nonConsumed && spec.count <= 0)) continue;
                if (spec.nonConsumed) {
                    if (reusable || tools.covers(spec, stock, policy, wears ? batches : 1, wears)) continue;
                } else if (shortage == 0) continue;
                int best = Routes.UNKNOWN;
                for (ItemKey alt : spec.alternatives) {
                    if (alt == null || blockedByAncestor(alt)
                            || spec.nonConsumed && !policy.allowsAlternative(spec, alt)) continue;
                    int wave = routes.rank(alt);
                    if (wave == 0 && (spec.nonConsumed || availableStockForAlt(alt) < safeMul(spec.count, batches)))
                        wave = 1;
                    best = Math.min(best, wave);
                    if (best == 0) break;
                }
                if (best == Routes.UNKNOWN) {
                    unknown++;
                    // 若切断在制工具后此槽才失去来源，先搜不依赖该工具的路线。
                    // 图外还有动态配方，不能仅凭这一点判死。
                    if (routes != unrestricted && spec.alternatives.stream()
                            .anyMatch(k -> k != null && unrestricted.rank(k) < Routes.UNKNOWN))
                        unknown += Routes.UNKNOWN;
                }
                rank = Math.max(rank, best);
            }
            // 直接用库存时，整批数量也要够，避免多个槽重复借同一份现货。
            return Math.max(shortage > 0 ? 1 : 0, rank) + unknown;
        }

        private void addChoices(List<Option> out, List<RecipeStep> recipes, boolean ghost, int need,
                                int demand, boolean metal, boolean tool) {
            if (recipes.isEmpty()) return;
            Routes routes = routes();
            for (RecipeStep step : recipes) {
                if (isCancelledNow()) break;
                int copies = demand > 0 ? ToolLedger.copies(demand, ToolLedger.capacity(step.primaryOutput)) : need;
                int batches = batchesFor(step, copies);
                long shortage = RecipeDirection.inputShortage(step, batches, stock, reservedInputs);
                int wave = inputRank(step, batches, shortage, routes);
                int rank = metal ? RecipeDirection.ingotRank(step, shortage == 0)
                        : tool ? ToolLedger.starterRank(step, wave == 0, stock) : 0;
                // 不为数百种工具材质、铸锭变体预先递归搜完整棵树。实际扣料仍由 allocateCandidate 做。
                Quality estimate = wave < Routes.UNKNOWN || shortage == 0 || metal || tool || !toolDemand.isEmpty() || machinePreview() || previewWithoutBench
                        ? new Quality(0, step.minTier, 0, shortage, batches, Math.max(1, step.durationTicks))
                        : estRecipe(step, need);
                out.add(new Option(step, ghost ? null : stationCheck(step).station, ghost, estimate, shortage, rank, wave,
                        tool ? ToolLedger.assemblyRank(step, batches, stock, reservedInputs) : 0));
            }
        }

        private Outcome tryChoices(List<Option> choices, ItemKey item, int need, int depth, String pin, boolean tool) {
            // 同一套排序同时决定截断和尝试顺序，不能二次按乐观估计打乱现货优先级。
            choices.sort(Comparator.comparingInt((Option o) -> tool && o.wave >= Routes.UNKNOWN ? 1 : 0)
                    .thenComparingInt(o -> o.assembly)
                    .thenComparingInt(o -> Math.min(2, o.wave / Routes.GATHER))
                    .thenComparingInt(o -> tool ? policy.preference(o.step.primaryOutput, ToolFacts.first(o.step.primaryOutput)) : 0)
                    .thenComparingInt(o -> tool ? ToolLedger.gradeRank(o.step.primaryOutput) : 0)
                    .thenComparingInt(o -> pin != null && PinnedRecipeSpec.matchesPinned(o.step, pin) ? 0 : 1)
                    .thenComparingInt(o -> o.wave)
                    .thenComparingInt(o -> o.rank)
                    .thenComparing(o -> o.shortage > 0)
                    .thenComparing(o -> o.ghost)
                    .thenComparing(o -> o.rank <= 1 && RecipeSelection.isStandardMetalIngotKey(o.step.primaryOutput)
                            && o.step.kind != RecipeStep.Kind.SMELTING)
                    .thenComparing(o -> o.station == null && o.step.kind == RecipeStep.Kind.CRAFTING_3X3)
                    .thenComparing((a, b) -> a.est.compareTo(b.est))
                    .thenComparingLong(o -> o.shortage));
            int limit = Math.max(1, options.maxCandidatesPerNode);
            Outcome best = null;
            Outcome benchPreview = null;
            int tried = 0;
            boolean limited = false;
            for (Option opt : choices) {
                if (aborted(depth)) break;
                boolean isolate = !machinePreview() && !previewWithoutBench && opt.station == null
                        && opt.step.kind == RecipeStep.Kind.CRAFTING_3X3;
                if (isolate && benchPreview != null) continue;
                if (tried++ >= limit) {
                    markTruncation(Truncation.CANDIDATES);
                    limited = true;
                    break;
                }
                int mark = ledgerMark();
                int before = unverifiedToolSlots;
                Outcome candidate;
                if (isolate) {
                    previewWithoutBench = true;
                    try {
                        candidate = attemptCandidate(opt.step, null, item, need, depth, false);
                    } finally {
                        previewWithoutBench = false;
                        ledgerRollback(mark);
                        unverifiedToolSlots = before;
                    }
                    if (candidate.success) {
                        benchPreview = Outcome.failure(candidate.node, candidate.gaps);
                        continue;
                    }
                } else {
                    candidate = attemptCandidate(opt.step, opt.station, item, need, depth, opt.ghost);
                    if (candidate.success) return candidate;
                    unverifiedToolSlots = before;
                    ledgerRollback(mark);
                }
                // 已按来源与波次排序，工具失败时不要用后面的高阶材质覆盖已展开的起步路线。
                if (!tool || best == null || best.node.recipe == null) best = betterPartial(best, candidate);
            }
            if (benchPreview != null) return benchPreview;
            if (best != null && (limited || aborted(depth))) {
                List<Gap> pending = new ArrayList<>(best.gaps);
                pending.add(makeGap(Gap.Kind.BUDGET, item, need, "未核实全部候选配方"));
                return Outcome.failure(best.node.unverifiedRoute(), pending);
            }
            return best;
        }

        /** 该配方在站点条件不满足时能否按 ghost（待建机器）假设继续求解；手工合成（2x2/3x3）与凿子不算缺机器。 */
        private boolean ghostAllowed(RecipeStep step) {
            if (!options.allowGhostStations || step == null || step.reusableInputs(null, stock) == null) return false;
            RecipeStep.Kind k = step.kind;
            return k != RecipeStep.Kind.CRAFTING_2X2 && k != RecipeStep.Kind.CRAFTING_3X3
                    && k != RecipeStep.Kind.CHISEL;
        }

        /** 给“候选全部被条件过滤”的叶子挑一条具体说明（与 rejections 一致、与全局列表无关）。 */
        private String stationDetailFor(List<RecipeStep> raw) {
            for (RecipeStep step : raw) {
                if (step.minTier > options.maxVoltageTier) {
                    return "配方需要 T" + step.minTier + "，当前最高电压 T" + options.maxVoltageTier;
                }
                StationCheck sc = stationCheck(step);
                if (!sc.ok && sc.detail != null && !sc.detail.isEmpty()) return sc.detail;
            }
            return "候选配方均被过滤";
        }

        /** 单个生产候选及其在当前库存下的排序依据。 */
        private static final class Option {
            final RecipeStep step;
            final WorldStation station;
            final boolean ghost;
            final Quality est;
            final long shortage;
            final int rank;
            final int wave;
            final int assembly;

            Option(RecipeStep step, WorldStation station, boolean ghost, Quality est, long shortage, int rank, int wave,
                   int assembly) {
                this.assembly = assembly;
                this.step = step;
                this.station = station;
                this.ghost = ghost;
                this.est = est;
                this.shortage = shortage;
                this.rank = rank;
                this.wave = wave;
            }
        }

        // ------------------------- 核心：尝试一个候选配方 -------------------------

        private int batchesFor(RecipeStep step, int need) {
            int out = Math.max(1, step.primaryOutputCount);
            return 1 + (Math.max(1, need) - 1) / out;
        }

        private RecipeTreeNode partialRecipeNode(RecipeStep step, WorldStation station, int needed, int batches,
                                                 List<RecipeTreeNode> children) {
            return partialRecipeNode(step, station, needed, batches, children, false);
        }

        private RecipeTreeNode partialRecipeNode(RecipeStep step, WorldStation station, int needed, int batches,
                                                 List<RecipeTreeNode> children, boolean ghost) {
            int b = Math.max(1, batches);
            int produced = (int) Math.min(Integer.MAX_VALUE, (long) step.primaryOutputCount * b);
            if (ghost) {
                GhostInfo info = ghostInfo(step);
                String ghostNote = info.note(b) + " · 部分材料未满足";
                return new RecipeTreeNode(step.primaryOutput, Math.max(1, needed), 0, produced, step, b,
                        false, true, ghostNote, children,
                        info.machineId, info.machineName, info.minTier, info.deviceId, info.itemKey,
                        info.machineItem);
            }
            String note = station == null && step.kind == RecipeStep.Kind.CRAFTING_3X3
                    ? "缺少 3×3 工作台 · 部分材料未满足"
                    : RecipeTreeNode.productionNote(step, station, b, false) + " · 部分材料未满足";
            return new RecipeTreeNode(step.primaryOutput, Math.max(1, needed), 0, produced, step, station, b,
                    false, true, note, children);
        }

        /**
         * 尝试按 step 生产 need 个 item。成功时账本保留“已扣输入 + 已入产出/副产物”的状态（调用方随后消费 need 个）；
         * 失败时由调用者按入口标记回滚。
         * @param ghost true = 该配方没有可用站点，按 ghost（待建机器）假设继续解原料子树；节点 station=null，
         *              带 ghost 机器元数据（machineTree 由 Engine.run 统一挂上）。
         */
        private Outcome attemptCandidate(RecipeStep step, WorldStation station, ItemKey item, int need, int depth,
                                         boolean ghost) {
            candidatesTried++;
            List<RecipeTreeNode> reusable = step.reusableInputs(station, stock);
            if (reusable == null) return leafOutcome(item, need, 0, Gap.Kind.MISSING, "缺少非消耗材料");
            if (reusable.isEmpty()) return allocateCandidate(step, station, item, need, depth, ghost, reusable);
            Map<ItemKey, Integer> previous = reservedInputs;
            Map<ItemKey, Integer> current = new HashMap<>();
            for (RecipeTreeNode n : reusable) if (n.fromStockCount > 0) current.merge(n.item, 1, Integer::sum);
            previous.forEach((key, count) -> current.merge(key, count, Math::max));
            reservedInputs = current;
            try {
                return allocateCandidate(step, station, item, need, depth, ghost, reusable);
            } finally {
                reservedInputs = previous;
            }
        }

        private Outcome allocateCandidate(RecipeStep step, WorldStation station, ItemKey item, int need, int depth,
                                          boolean ghost, List<RecipeTreeNode> reusable) {
            int usesNeeded = toolDemand.getOrDefault(item,0);
            if (usesNeeded > 0) need = ToolLedger.copies(usesNeeded,ToolLedger.capacity(step.primaryOutput));
            int batches = batchesFor(step, need);
            List<IngredientSpec> allocationOrder = IngredientSpec.allocationOrder(step.inputs);

            // 立即成环预检：某消耗槽的全部替代都被祖先挡住（且没有可用库存）→ 立即换配方。
            for (IngredientSpec spec : allocationOrder) {
                if (spec.isProgrammedCircuit || spec.nonConsumed || spec.count <= 0 || spec.alternatives.isEmpty()) continue;
                boolean anyViable = false;
                for (ItemKey alt : spec.alternatives) {
                    if (alt == null) continue;
                    if (!blockedByAncestor(alt) || availableStockForAlt(alt) > 0) {
                        anyViable = true;
                        break;
                    }
                }
                if (!anyViable) {
                    ItemKey alt = firstAlt(spec);
                    boolean exact = RecipeSelection.matchesAnyVisiting(alt, ancestors);
                    recordCycle(item, need, step, alt, depth, exact);
                    int total = safeMul(spec.count, batches);
                    String why = exact
                            ? "成环（祖先已包含 " + alt.canonicalKey() + "）"
                            : "材料环（与祖先同矿辞等价）：" + alt.canonicalKey();
                    RecipeTreeNode leaf = RecipeTreeNode.missingLeaf(alt, total, 0, false, why);
                    List<RecipeTreeNode> children = new ArrayList<>(1);
                    children.add(leaf);
                    RecipeTreeNode partial = partialRecipeNode(step, station, need, batches, children, ghost);
                    List<Gap> gaps = new ArrayList<>(1);
                    gaps.add(makeGap(Gap.Kind.CYCLE, alt, total, why));
                    return Outcome.failure(partial, gaps);
                }
            }

            List<RecipeTreeNode> children = new ArrayList<>();
            List<Gap> gaps = new ArrayList<>();
            int tier = 0;
            int kinds = 0;
            long qty = 0L;
            int steps = 0;
            long cost = Math.max(1, step.durationTicks);
            boolean incomplete = false;
            Set<String> occupied = new HashSet<>();
            int nextReusable = 0;

            for (IngredientSpec spec : allocationOrder) {
                if (spec.isProgrammedCircuit) continue;
                if (spec.nonConsumed) {
                    if (nextReusable < reusable.size()) {
                        children.add(reusable.get(nextReusable++));
                        continue;
                    }
                    RecipeTreeNode tool = takeTool(spec, step, batches, depth, occupied, gaps);
                    children.add(tool);
                    if (tool.missing) {
                        incomplete = true;
                        reject(Rejection.Reason.TOOL_UNVERIFIED,item,need,step,tool.item,tool.statusNote,depth);
                        // 此工具路线已经失败，先回退试其他材质，别继续为它展开其余零件。
                        if (!toolDemand.isEmpty()) break;
                    }
                    continue;
                }
                if (spec.count <= 0) continue;
                long totalL = (long) spec.count * batches;
                if (totalL > Integer.MAX_VALUE) {
                    reject(Rejection.Reason.NO_RECIPE, item, need, step, null,
                            "单槽需求量溢出 int：" + spec.label + " ×" + batches, depth);
                    RecipeTreeNode partial = partialRecipeNode(step, station, need, batches, children, ghost);
                    return Outcome.failure(partial, gaps);
                }
                int total = (int) totalL;
                if (machinePreview() && aborted(depth)) {
                    children.add(RecipeTreeNode.unverifiedLeaf(firstAlt(spec), total, 0, false));
                    gaps.add(makeGap(Gap.Kind.BUDGET, firstAlt(spec), total, "设备配方尚未展开"));
                    incomplete = true;
                    continue;
                }
                SlotOutcome so = allocateSlot(step, spec, total, depth, item);
                children.add(so.node);
                gaps.addAll(so.gaps);
                if (!so.ok) {
                    incomplete = true;
                    if (!machinePreview() && !previewWithoutBench) break;
                    // 设备预览保留其余配方槽，即使第一项零件已经缺料。
                    continue;
                }
                tier = Math.max(tier, so.tier);
                kinds = capAdd(kinds, so.kinds);
                qty = capAdd(qty, so.qty);
                steps = capAdd(steps, so.steps);
                cost = capAdd(cost, so.cost);
            }

            if (incomplete)
                return Outcome.failure(partialRecipeNode(step, station, need, batches, children, ghost), gaps);

            // 全部槽位满足：入产出 + 副产物（真实账本；父槽会消费 need 个，剩余留作后续兄弟的余量）。
            long producedL = (long) batches * Math.max(1, step.primaryOutputCount);
            int produced = (int) Math.min(Integer.MAX_VALUE, producedL);
            ledgerAdd(step.primaryOutput, produced);
            for (RecipeStep.ItemAmount extra : step.extraOutputs) {
                if (extra == null || extra.item == null || extra.count <= 0) continue;
                long amt = (long) extra.count * batches;
                if (amt > 0) ledgerAdd(extra.item, (int) Math.min(Integer.MAX_VALUE, amt));
            }
            if (ghost) {
                GhostInfo info = ghostInfo(step);
                String note = info.note(batches)
                        + (gaps.stream().anyMatch(g -> g.kind == Gap.Kind.GATHER) ? " · 含需采集缺口" : "");
                RecipeTreeNode node = new RecipeTreeNode(step.primaryOutput, Math.max(1, need), 0, produced, step,
                        batches, false, false, note, children,
                        info.machineId, info.machineName, info.minTier, info.deviceId, info.itemKey,
                        info.machineItem);
                Quality q = new Quality(0, tier, kinds, qty, capAdd(steps, 1), cost);
                return Outcome.success(node, gaps, q, false);
            }
            boolean noBench = station == null && step.kind == RecipeStep.Kind.CRAFTING_3X3;
            if (noBench) gaps.add(makeGap(Gap.Kind.STATION, item, need, "缺少 3×3 工作台"));
            String note = noBench ? "缺少 3×3 工作台 · 按配方预览"
                    : RecipeTreeNode.productionNote(step, station, batches, false)
                    + (gaps.stream().anyMatch(g -> g.kind == Gap.Kind.GATHER) ? " · 含需采集缺口" : "");
            RecipeTreeNode node = new RecipeTreeNode(step.primaryOutput, Math.max(1, need), 0, produced, step,
                    station, batches, false, noBench, note, children);
            Quality q = new Quality(0, tier, kinds, qty, capAdd(steps, 1), cost);
            return Outcome.success(node, gaps, q, false);
        }

        private RecipeTreeNode takeTool(IngredientSpec spec, RecipeStep step, int batches, int depth,
                                        Set<String> occupied, List<Gap> gaps) {
            boolean wears = step.isCraftingRecipe() || step.isTreeFarm();
            ToolLedger.Need use = new ToolLedger.Need(wears ? batches : 1);
            // A sentinel puts tool wear and stock changes on the same rollback timeline.
            logKeys.add(null);
            logDeltas.add(tools.mark());
            tools.take(spec,stock,policy,occupied,use,wears);
            ItemKey chosen = firstAlt(spec);
            if (!use.pieces.isEmpty()) {
                String key = use.pieces.get(0).key;
                for (ItemKey a : stock.keySet()) if (a.canonicalKey().equals(key)) { chosen=a; break; }
            }
            List<RecipeTreeNode> children = new ArrayList<>();
            Gap.Kind failureKind = Gap.Kind.MISSING;
            if (use.shortage > 0 && policy.manufacture) {
                // 外层保留一部分额度给前置工具。嵌套调用不受父工具的局部截止点限制，
                // 但仍共用整单的工具总额。只在最外层结算，避免同一批节点重复扣费。
                int parentLimit = toolNodeLimit;
                long parentDeadline = toolDeadline;
                boolean outer = parentDeadline == Long.MAX_VALUE;
                int before = nodes;
                long start = System.nanoTime();
                if (outer) {
                    int totalNodes = options.maxNodes / 2;
                    long totalTime = (deadlineNanos - startNanos) / 2;
                    toolPoolLimit = before + Math.min(options.maxNodes - before, Math.max(0, totalNodes - toolNodesUsed));
                    toolPoolDeadline = Math.min(deadlineNanos, start + Math.max(0L, totalTime - toolNanosUsed));
                }
                int remaining = Math.max(0, toolPoolLimit - before);
                long nanos = Math.max(0L, toolPoolDeadline - start);
                toolNodeLimit = before + (outer ? remaining - remaining / 3 : remaining);
                toolDeadline = start + (outer ? nanos - nanos / 3 : nanos);
                try {
                    Outcome partial = null;
                    int tried = 0;
                    // GT 的不同材质经常共用同一物品键。按键只搜索一次，内部比较真实材质配方。
                    List<ItemKey> alternatives = new ArrayList<>(new LinkedHashSet<>(spec.alternatives));
                    alternatives.removeIf(alt -> alt == null || !policy.allowsAlternative(spec, alt));
                    Routes routes = routes();
                    alternatives.sort(Comparator.comparingInt((ItemKey k) -> policy.pins.containsKey(k.canonicalKey()) ? 0 : 1)
                            .thenComparingInt(routes::rank));
                    ItemKey cycle = null;
                    boolean limited = false;
                    for (ItemKey alt : alternatives) {
                        if (toolDemand.containsKey(alt) || blockedByAncestor(alt)) {
                            if (cycle == null) cycle = alt;
                            continue;
                        }
                        if (tried++ >= Math.max(1, options.maxAlternativesPerIngredient)) {
                            markTruncation(Truncation.ALTERNATIVES);
                            limited = true;
                            break;
                        }
                        if (aborted(depth+1)) {
                            limited = true;
                            break;
                        }
                        int mark = ledgerMark();
                        toolDemand.put(alt,use.shortage);
                        Outcome made;
                        try { made = produce(alt,1,depth+1); }
                        finally { toolDemand.remove(alt); }
                        if (made.success && made.node.recipe != null && spec.accepts(made.node.item)
                                && policy.allowsAlternative(spec, made.node.item)) {
                            chosen = made.node.item;
                            use.made = made.node.craftedCount;
                            // Tool output is owned by the per-piece ledger, never spend it as extra material.
                            ledgerAdd(chosen,-use.made);
                            tools.credit(chosen,use.made);
                            tools.take(spec,stock,policy,occupied,use,wears);
                            children.add(made.node);
                            gaps.addAll(made.gaps);
                            break;
                        }
                        ledgerRollback(mark);
                        if (!made.success && (partial == null || partial.node.recipe == null
                                && made.node.recipe != null)) partial = made;
                    }
                    if (use.shortage > 0 && children.isEmpty()) {
                        // 原因和子节点必须来自同一候选。不要把无可用配方的电动替代品挂到成环的手工具下。
                        boolean showRoute = partial != null && partial.node.recipe != null;
                        if (limited || toolLimitReached() || partial != null && partial.node.hasUnverifiedBranch) {
                            failureKind = Gap.Kind.BUDGET;
                            use.reason = "工具制造搜索预算耗尽";
                        } else if (cycle != null && !showRoute) {
                            chosen = cycle;
                            failureKind = Gap.Kind.CYCLE;
                            use.reason = "工具制造依赖循环 " + cycle.displayName;
                        } else if (partial != null) {
                            chosen = partial.node.item;
                            use.reason = partial.node.statusNote;
                        }
                        if (showRoute) {
                            chosen = partial.node.item;
                            children.add(partial.node);
                            gaps.addAll(partial.gaps);
                        }
                    }
                } finally {
                    long elapsed = System.nanoTime() - start;
                    if (outer) {
                        toolNodesUsed += nodes - before;
                        toolNanosUsed += elapsed;
                        toolDeadline = Long.MAX_VALUE;
                        toolNodeLimit = Integer.MAX_VALUE;
                    } else {
                        toolDeadline = Math.min(toolPoolDeadline, parentDeadline + elapsed);
                        toolNodeLimit = Math.min(toolPoolLimit, parentLimit + nodes - before);
                    }
                }
            }
            boolean missing = use.shortage > 0;
            if (missing) {
                if (!policy.manufacture) use.reason = use.reason.isEmpty() ? "本单禁止制造工具"
                        : use.reason + "，本单禁止制造工具";
                if (use.reason.isEmpty()) use.reason = "缺少可用工具或工装";
                if (failureKind == Gap.Kind.BUDGET) toolTruncated = true;
                gaps.add(makeGap(failureKind,chosen,use.shortage,use.reason));
            }
            String note = missing ? use.reason : use.made > 0 ? "制造 " + use.made + " 件" : "复用";
            RecipeTreeNode node = new RecipeTreeNode(chosen,1,0,0,null,null,0,true,missing,note,children);
            return (failureKind == Gap.Kind.BUDGET ? node.unverifiedRoute() : node).toolUse(use);
        }

        // ------------------------- ghost（待建机器）元数据 -------------------------

        /**
         * ghost 步骤的机器元数据：候选来自 {@link BuildDeviceCatalog#forMachineCandidates(String, int)} 的第一个
         * 设备（机器物品 / deviceId / 显示名）；没有候选时 machineName 退回 recipe.machineName、deviceId/itemKey 为空。
         */
        private GhostInfo ghostInfo(RecipeStep step) {
            GhostInfo cached = ghostInfoCache.get(step);
            if (cached != null) return cached;
            String machineId = step.machineId == null ? "" : step.machineId;
            BuildDevice first = null;
            try {
                List<BuildDevice> candidates = BuildDeviceCatalog.get()
                        .forMachineCandidates(step.machineId, step.minTier);
                if (candidates != null && !candidates.isEmpty()) {
                    first = candidates.get(0);
                }
            } catch (Throwable ignored) {
            }
            String machineName;
            String deviceId;
            String itemKey = "";
            ItemKey machineItem = null;
            if (first != null) {
                machineName = first.displayName == null || first.displayName.trim().isEmpty()
                        ? RtsI18n.machineName(machineId) : first.displayName;
                deviceId = first.id == null ? "" : first.id;
                machineItem = first.itemKey;
                itemKey = machineItem == null ? "" : machineItem.canonicalKey();
            } else {
                machineName = RtsI18n.machineName(machineId);
                deviceId = "";
            }
            GhostInfo info = new GhostInfo(machineId, machineName, step.minTier, deviceId, itemKey, machineItem);
            ghostInfoCache.put(step, info);
            return info;
        }

        /** ghost 节点的 statusNote：`待建 · <机器名> · T<minTier> x<batches>`。 */
        private static String ghostNote(String machineName, int minTier, int batches) {
            String name = machineName == null || machineName.trim().isEmpty() ? "机器" : machineName;
            String suffix = (minTier > 0 ? " · T" + minTier : "") + " x" + Math.max(1, batches);
            return RtsI18n.zhEn("待建 · " + name + suffix, "To build · " + name + suffix);
        }

        private static final class GhostInfo {
            final String machineId;
            final String machineName;
            final int minTier;
            final String deviceId;
            final String itemKey;
            final ItemKey machineItem;

            GhostInfo(String machineId, String machineName, int minTier, String deviceId, String itemKey,
                      ItemKey machineItem) {
                this.machineId = machineId == null ? "" : machineId;
                this.machineName = machineName == null ? "" : machineName;
                this.minTier = Math.max(0, minTier);
                this.deviceId = deviceId == null ? "" : deviceId;
                this.itemKey = itemKey == null ? "" : itemKey;
                this.machineItem = machineItem;
            }

            String note(int batches) {
                return ghostNote(machineName, minTier, batches);
            }
        }

        private static int safeMul(int a, int b) {
            long v = (long) a * b;
            return (int) Math.min(Integer.MAX_VALUE, Math.max(1L, v));
        }

        private static ItemKey firstAlt(IngredientSpec spec) {
            for (ItemKey alt : spec.alternatives) if (alt != null) return alt;
            return ItemKey.of("unknown:" + spec.label);
        }

        private int availableStockForAlt(ItemKey alt) {
            int sum = 0;
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                ItemKey concrete = e.getKey();
                if (e.getValue() == null || e.getValue() <= 0) continue;
                if (!matchesKey(concrete, alt)) continue;
                if (RecipeSelection.matchesAnyVisiting(concrete, ancestors)) continue; // 祖先的库存不能自噬
                sum = capAdd(sum, Math.max(0, e.getValue() - reservedInputs.getOrDefault(concrete, 0)));
            }
            return sum;
        }

        // ------------------------- 核心：分配一个输入槽 -------------------------

        /**
         * 满足一个消耗槽：先按替代项顺序从库存扣（同一替代可混合多个具体 key），不足部分再选一个替代项递归补足。
         * 成功时账本保留变化；失败时恢复到入口状态。
         */
        private SlotOutcome allocateSlot(RecipeStep parentRecipe, IngredientSpec spec, int totalRequired,
                                         int depth, ItemKey parentTarget) {
            List<ItemKey> alts = new ArrayList<>();
            for (ItemKey alt : spec.alternatives) if (alt != null) alts.add(alt);
            if (alts.isEmpty()) {
                Outcome f = leafOutcome(ItemKey.of("unknown:" + spec.label), totalRequired, 0,
                        Gap.Kind.MISSING, "输入槽没有可用替代项：" + spec.label);
                return SlotOutcome.failure(f);
            }
            // 替代项按数量感知估计排序（库存已有 / 可采集 / tier 低优先；同估计保持原顺序）。
            // 先比较当前账本，避免排序探测把已在前一个槽用完的库存继续当作现货。
            Map<ItemKey, Integer> coverage = new HashMap<>();
            Routes routes = routes();
            Comparator<ItemKey> bySource = Comparator.comparingInt((ItemKey k) ->
                    blockedByAncestor(k) ? Integer.MAX_VALUE : routes.rank(k));
            if (alts.size() > 1) {
                for (ItemKey alt : alts) coverage.put(alt, Math.min(totalRequired, availableStockForAlt(alt)));
                alts.sort(Comparator.comparingInt((ItemKey k) -> -coverage.get(k))
                        .thenComparing(bySource)
                        .thenComparing((a, b) -> est(a, totalRequired).compareTo(est(b, totalRequired))));
            }
            int altLimit = Math.max(1, options.maxAlternativesPerIngredient);
            boolean alternativesLimited = alts.size() > altLimit;
            if (alternativesLimited) {
                markTruncation(Truncation.ALTERNATIVES);
                alts = new ArrayList<>(alts.subList(0, altLimit));
            }

            int mark = ledgerMark();
            int remaining = totalRequired;
            Map<ItemKey, Integer> taken = new LinkedHashMap<>();

            // 1) 先扣库存：按替代项顺序，每个替代匹配到的具体 key 精确优先；祖先 key 不可用。
            for (ItemKey alt : alts) {
                if (remaining <= 0) break;
                List<ItemKey> concreteKeys = matchingStockKeys(alt);
                for (ItemKey concrete : concreteKeys) {
                    if (remaining <= 0) break;
                    int avail = stock.getOrDefault(concrete, 0) - reservedInputs.getOrDefault(concrete, 0);
                    if (avail <= 0) continue;
                    int take = Math.min(avail, remaining);
                    if (take <= 0) continue;
                    ledgerAdd(concrete, -take);
                    taken.merge(concrete, take, Integer::sum);
                    remaining -= take;
                }
            }
            int takenCount = totalRequired - remaining;

            // 2) 库存已覆盖整槽 → 单叶节点（具体 key 取扣得最多的那个，保证 replay guidedChoice 可用）。
            if (remaining <= 0) {
                ItemKey dominant = dominantKey(taken);
                RecipeTreeNode node = RecipeTreeNode.fromStock(dominant, totalRequired, false);
                return SlotOutcome.success(node, new ArrayList<>(), 0, 0, 0L, 0, 0L);
            }

            // 3) 剩余部分：按替代项顺序递归补足（每次只用一个替代来源）。
            final int remainingForOrder = remaining;
            List<ItemKey> produceOrder = new ArrayList<>(alts);
            produceOrder.sort(bySource.thenComparing((a, b) ->
                    est(a, remainingForOrder).compareTo(est(b, remainingForOrder))));
            Outcome bestFailure = null;
            for (ItemKey alt : produceOrder) {
                if (aborted(depth + 1)) break;
                int altMark = ledgerMark();
                if (blockedByAncestor(alt)) {
                    boolean exact = RecipeSelection.matchesAnyVisiting(alt, ancestors);
                    recordCycle(parentTarget, totalRequired, parentRecipe, alt, depth, exact);
                    String why = exact
                            ? "成环（祖先已包含 " + alt.canonicalKey() + "）"
                            : "材料环（与祖先同矿辞等价）：" + alt.canonicalKey();
                    Outcome f = leafOutcome(alt, totalRequired, takenCount, Gap.Kind.CYCLE, why);
                    bestFailure = betterPartial(bestFailure, f);
                    ledgerRollback(altMark);
                    continue;
                }
                Outcome sub = produce(alt, remaining, depth + 1);
                if (sub.success) {
                    ItemKey producedKey = sub.node.item;
                    if (sub.gathered) {
                        RecipeTreeNode child;
                        if (takenCount == 0 && sub.node.requiredCount == totalRequired) {
                            child = sub.node;
                        } else {
                            GatherInfo gi = gatherInfo(producedKey);
                            String reason = gi != null ? gatherReason(producedKey, remaining, gi)
                                    : "需采集 " + producedKey.displayName + " ×" + remaining;
                            child = RecipeTreeNode.missingLeaf(producedKey, totalRequired, takenCount, false, reason);
                        }
                        return SlotOutcome.success(child, new ArrayList<>(sub.gaps), sub.quality.tier,
                                sub.quality.kinds, sub.quality.qty, sub.quality.steps, sub.quality.cost);
                    }
                    int have = stock.getOrDefault(producedKey, 0) - reservedInputs.getOrDefault(producedKey, 0);
                    if (have >= remaining) {
                        ledgerAdd(producedKey, -remaining);
                        RecipeTreeNode child = takenCount == 0 ? sub.node
                                : sub.node.withAllocatedInputs(totalRequired, takenCount, 0);
                        return SlotOutcome.success(child, new ArrayList<>(sub.gaps), sub.quality.tier,
                                sub.quality.kinds, sub.quality.qty, sub.quality.steps, sub.quality.cost);
                    }
                    // 产出被凭证不足（理论上不应发生）：退回本替代再试下一个。
                    ledgerRollback(altMark);
                    continue;
                }
                // 失败：把“已从库存扣的 takenCount”并入残缺树，显示真实还缺量。
                Outcome adjusted = sub;
                if (takenCount > 0 && sub.node != null) {
                    RecipeTreeNode adjustedNode = withStockTaken(sub.node, totalRequired, takenCount);
                    adjusted = Outcome.failure(adjustedNode, sub.gaps);
                }
                bestFailure = betterPartial(bestFailure, adjusted);
                ledgerRollback(altMark);
            }

            // 设备预览还要解析其他槽，已扣库存保留到整个失败候选回滚。
            if (!machinePreview() && !previewWithoutBench) ledgerRollback(mark);
            if (bestFailure == null) {
                if (cancelledFlag || truncation != Truncation.NONE || toolLimitReached()) {
                    Outcome b = budgetFailure(firstAlt(spec), totalRequired,
                            toolLimitReached() ? "工具制造搜索预算耗尽" : truncationLabel(truncation), "预算截断");
                    return SlotOutcome.failure(b);
                }
                Outcome f = leafOutcome(firstAlt(spec), totalRequired, takenCount, Gap.Kind.MISSING,
                        missingReason(firstAlt(spec), totalRequired));
                return SlotOutcome.failure(f);
            }
            if (alternativesLimited || aborted(depth + 1)) {
                List<Gap> pending = new ArrayList<>(bestFailure.gaps);
                pending.add(makeGap(Gap.Kind.BUDGET, bestFailure.node.item, remaining, "未核实全部替代材料"));
                bestFailure = Outcome.failure(bestFailure.node.unverifiedRoute(), pending);
            }
            return SlotOutcome.failure(bestFailure);
        }

        /** 当前账本里能被 alt 匹配、且不是祖先 key 的具体库存 key；与 alt 完全相等的排最前。 */
        private List<ItemKey> matchingStockKeys(ItemKey alt) {
            List<ItemKey> out = new ArrayList<>();
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                if (e.getValue() == null || e.getValue() <= 0) continue;
                ItemKey concrete = e.getKey();
                if (!matchesKey(concrete, alt)) continue;
                if (RecipeSelection.matchesAnyVisiting(concrete, ancestors)) continue;
                out.add(concrete);
            }
            out.sort((a, b) -> Boolean.compare(!a.equals(alt), !b.equals(alt)));
            return out;
        }

        private static ItemKey dominantKey(Map<ItemKey, Integer> taken) {
            ItemKey best = null;
            int bestCount = -1;
            for (Map.Entry<ItemKey, Integer> e : taken.entrySet()) {
                if (e.getValue() != null && e.getValue() > bestCount) {
                    bestCount = e.getValue();
                    best = e.getKey();
                }
            }
            return best;
        }

        /** 把「本槽已从库存扣的 taken」并入残缺子树；缺料/维度/成环叶保留原缺口说明。 */
        private static RecipeTreeNode withStockTaken(RecipeTreeNode node, int totalRequired, int takenCount) {
            if (takenCount <= 0 || node == null) return node;
            if (node.recipe == null && node.missing && !node.hasUnverifiedBranch && !node.catalyst) {
                return RecipeTreeNode.missingLeaf(node.item, totalRequired, takenCount, false, node.statusNote);
            }
            return node.withAllocatedInputs(totalRequired, takenCount, 0);
        }
    }

    /** 越小越优先。图外动态配方、尚未建造的机器仍须允许反向求解。 */
    record Routes(ReachabilityMap local, ReachabilityMap gathered) {
        static final int GATHER = 1000;
        static final int UNKNOWN = 2000;
        int rank(ItemKey item) {
            int d = local == null ? -1 : local.getDepth(item);
            if (d >= 0) return Math.min(GATHER - 1, d);
            d = gathered == null ? -1 : gathered.getDepth(item);
            return d < 0 ? UNKNOWN : GATHER + Math.min(GATHER - 1, d);
        }
    }

    /** 设备预览独立计时。先缓存每台设备自身的配方，再递归连接设备依赖。 */
    static final class MachineTreeSolver {
        private static final int MAX_NODES_PER_TREE = 4500;
        private static final long MAX_TOTAL_TIME_MS = 1000L;
        private static final int MAX_NESTING_DEPTH = 10;

        private final Map<ItemKey, Integer> stock;
        private final List<WorldStation> stations;
        private final IRecipeSource source;
        private final Options options;
        private final BooleanSupplier cancelled;
        private final Map<String, RecipeTreeNode> recipes = new HashMap<>();
        private final Map<String, RecipeTreeNode> expanded = new HashMap<>();
        private final Set<String> visiting = new LinkedHashSet<>();
        private ToolLedger previewTools;
        private final List<WorldStation> previewStations = new ArrayList<>();
        private final Map<ItemKey, Integer> localSeeds = new LinkedHashMap<>();
        private final Map<ItemKey, Integer> gatherSeeds = new LinkedHashMap<>();
        private final Map<Set<ItemKey>, Routes> routeCache = new HashMap<>();

        // 同一快照只计算一次。临时站点仅供排序，不能通过 stationCheck 或参与执行。
        void initializeRoutes(Engine owner) {
            previewStations.addAll(stations);
            BlockPos3 origin = options.origin == null ? new BlockPos3(0,0,0) : options.origin;
            previewStations.add(WorldStation.craftingStation(origin, "预览"));
            if (options.allowGhostStations) previewStations.add(WorldStation.vanillaFurnace(origin));
            for (var entry : stock.entrySet()) {
                ItemKey key = entry.getKey();
                if (ToolFacts.requiresObservation(key) && key.tools().stream().noneMatch(
                        t -> t.uses > 0 && owner.policy.accepts(key, t))) continue;
                localSeeds.put(key, entry.getValue());
            }
            gatherSeeds.putAll(localSeeds);
            if (options.gatherProvider != null) {
                for (var entry : options.gatherProvider.enabledEntries()) {
                    GatherInfo info = owner.gatherInfo(entry.key());
                    if (info != null && info.accessible) gatherSeeds.putIfAbsent(entry.key(), 1);
                }
            }
            routes(Set.of());
        }

        Routes routes(Set<ItemKey> pending) {
            Routes prior = routeCache.get(pending);
            if (prior != null) return prior;
            // 限制同一单的不同工具组合数。回退只影响顺序，实际递归栈仍拦截环路。
            if (!pending.isEmpty() && (!(source instanceof InGameRecipeSource) || routeCache.size() >= 12))
                return routes(Set.of());
            Set<ItemKey> blocked = Set.copyOf(pending);
            ReachabilityMap local = closure(localSeeds, blocked);
            ReachabilityMap gathered = gatherSeeds.size() == localSeeds.size() ? local : closure(gatherSeeds, blocked);
            Routes result = new Routes(local, gathered);
            routeCache.put(blocked, result);
            return result;
        }

        private ReachabilityMap closure(Map<ItemKey, Integer> seeds, Set<ItemKey> pending) {
            if (cancelled != null && cancelled.getAsBoolean()) return null;
            if (source instanceof InGameRecipeSource game)
                return game.previewReachability(seeds, previewStations, pending);
            return source.computeReachability(seeds, previewStations);
        }

        private long deadlineNanos;
        private final int nodeBudget;
        private int nodesUsed;

        MachineTreeSolver(Map<ItemKey, Integer> stock, List<WorldStation> stations, IRecipeSource source,
                          Options options, BooleanSupplier cancelled, ItemKey rootTarget) {
            this.stock = copyPositiveStock(stock);
            this.stations = stations == null ? Collections.emptyList() : stations;
            this.source = source;
            this.options = options;
            this.cancelled = cancelled;
            this.nodeBudget = Math.max(100, Math.min(8000, options.maxNodes));
            if (rootTarget != null) visiting.add(rootTarget.canonicalKey());
        }

        private void reserveInputs(RecipeTreeNode node) {
            if (!node.catalyst && node.fromStockCount > 0)
                stock.computeIfPresent(node.item,(k,v) -> Math.max(0,v-node.fromStockCount));
            for (RecipeTreeNode c : node.children) reserveInputs(c);
        }

        void prepare(List<RecipeTreeNode> direct) {
            long totalMs = Math.max(0L, Math.min(MAX_TOTAL_TIME_MS, options.maxTimeMs));
            deadlineNanos = System.nanoTime() + totalMs * 1_000_000L;
            Map<String, ItemKey> unique = new LinkedHashMap<>();
            for (RecipeTreeNode n : direct) {
                if (n.ghostMachineItem != null) unique.put(n.ghostItemKey, n.ghostMachineItem);
            }
            int remaining = unique.size();
            for (ItemKey item : unique.values()) {
                if (!visiting.contains(item.canonicalKey())) solve(item, remaining);
                remaining--;
            }
        }

        private RecipeTreeNode solve(ItemKey item, int remaining) {
            String key = item.canonicalKey();
            RecipeTreeNode prior = recipes.get(key);
            if (prior != null) return prior;
            if (cancelled != null && cancelled.getAsBoolean()) throw new CancellationException();
            RecipeTreeNode tree;
            long ms = (deadlineNanos - System.nanoTime()) / 1_000_000L;
            if (stock.getOrDefault(item, 0) > 0) {
                tree = RecipeTreeNode.fromStock(item, 1, false);
            } else if (nodesUsed >= nodeBudget || ms <= 0) {
                tree = RecipeTreeNode.unverifiedLeaf(item, 1, 0, false);
            } else {
                Options nested = nestedOptions();
                nested.maxNodes = Math.min(nested.maxNodes, Math.max(1, (nodeBudget - nodesUsed) / remaining));
                nested.maxTimeMs = Math.min(nested.maxTimeMs, Math.max(1L, ms / remaining));
                Engine engine = new Engine(item, 1, stock, stations, source, nested, cancelled, this);
                int checkpoint = engine.tools.mark();
                try {
                    tree = engine.run().tree();
                } catch (CancellationException ce) {
                    throw ce;
                } catch (StackOverflowError | RuntimeException failure) {
                    tree = null;
                } finally {
                    nodesUsed += Math.max(1, engine.nodes);
                }
                if (tree == null || !engine.previewAllocated) engine.tools.rollback(checkpoint);
                else {
                    // 下一台设备继承实际逐槽分配的结果，包括同批余料。展示节点可能合并了多种木材，
                    // 用它重新扣账会重复扣主替代品，并遗漏其他已用掉的物品。
                    stock.clear();
                    stock.putAll(engine.stock);
                    stock.computeIfPresent(tree.item, (k, v) -> Math.max(0, v - 1));
                }
                if (tree == null) tree = RecipeTreeNode.unverifiedLeaf(item, 1, 0, false);
            }
            if (tree.recipe == null && !tree.missing) reserveInputs(tree);
            recipes.put(key, tree);
            return tree;
        }

        RecipeTreeNode machineTreeFor(ItemKey item, Engine owner) {
            String key = item.canonicalKey();
            if (expanded.containsKey(key)) return expanded.get(key);
            if (visiting.contains(key))
                return RecipeTreeNode.missingLeaf(item, 1, 0, false, "设备制造依赖循环");
            if (visiting.size() >= MAX_NESTING_DEPTH)
                return RecipeTreeNode.unverifiedLeaf(item, 1, 0, false);
            visiting.add(key);
            try {
                RecipeTreeNode tree = owner.attachGhostMachineTrees(solve(item, 1));
                expanded.put(key, tree);
                return tree;
            } finally {
                visiting.remove(key);
            }
        }

        private Options nestedOptions() {
            Options o = new Options();
            o.policy = options.policy;
            o.toolLedger = previewTools;
            o.maxVoltageTier = options.maxVoltageTier;
            o.accessibleDimensions = options.accessibleDimensions;
            o.gatherProvider = options.gatherProvider;
            o.maxNodes = Math.max(50, Math.min(MAX_NODES_PER_TREE, Math.max(50, options.maxNodes)));
            o.maxTimeMs = Math.max(1L, Math.min(600L, options.maxTimeMs));
            o.maxDepth = options.maxDepth;
            o.maxCandidatesPerNode = options.maxCandidatesPerNode;
            o.maxAlternativesPerIngredient = options.maxAlternativesPerIngredient;
            o.maxProbeNodes = Math.max(100, Math.min(800, options.maxProbeNodes));
            o.allowPartialTree = true;
            o.maxRejections = Math.min(40, options.maxRejections);
            o.origin = options.origin;
            o.allowGhostStations = options.allowGhostStations;
            return o;
        }
    }

    private static void copyPositiveStock(Map<ItemKey, Integer> stock, Map<ItemKey, Integer> out) {
        if (stock == null) return;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                out.merge(e.getKey(), e.getValue(), Integer::sum);
            }
        }
    }
}
