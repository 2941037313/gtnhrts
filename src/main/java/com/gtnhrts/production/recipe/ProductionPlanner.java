package com.gtnhrts.production.recipe;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 多阶段生产链求解器：支持类似 NEI-RecipeTree 的分层树状输出、一等公民级流体合成链、
 * 多方块/EBF 炉温/超净间校验、GT 工具自动合成、按物品绑定用户指定配方以及有界搜索开销保证。
 */
public final class ProductionPlanner {
    // 面向 LV->IV 多组件深层机器合成树与多矿辞替代分支扩容的递归深度、节点预算与耗时上界（FIX-026）
    private static final int MAX_DEPTH = 48;
    private static final int MAX_SEARCH_NODES = 120000;
    private static final long MAX_SEARCH_TIME_MS = 6000L;
    private static final int MAX_CRAFT_ALTS_PER_INGREDIENT = 64;
    private static final int MAX_CANDIDATES_PER_NODE = 300;
    /**
     * FIX-026 / BUG-025：合并（{@link #consolidateStages}）之前的原始递归展开阶段（{@link RawStage}）硬上限。
     * 多组件机器（如 LV 基础组装机 = 2x 机械臂 + 2x 电路板 + 2x 传送带 + 机器外壳 + 线缆，展开约 200..260 个原始节点后合并为 ~65 阶段；
     * EV/IV 机器与火箭展开可达 500..1,800 个原始节点）绝不可受旧版 160 原始阶段硬上限截断！
     */
    public static final int MAX_RAW_STAGES = 2048;
    /** 缺料诊断树最大递归展开层数上限，兼顾深层机器组件缺口下钻定位与主线程栈安全。 */
    public static final int MAX_DIAGNOSTIC_DEPTH = 32;

    /**
     * 纯 Java 可无头测试的概率主产配方降权与安全初始批次放大策略（FIX-065 / BUG-065 / BUG-054）：
     * <ul>
     *   <li>在矿辞/替代路线评分 {@code scoreAlternativeCraftPriority} 中对 {@code outputChance < 10000} 的概率副产配方施加高额负向惩罚，
     *       防止因原矿大宗库存（如两百万钻石矿）的就绪奖励反超 {@code 100%} 确定性主产路线；</li>
     *   <li>当确实只能走概率产出配方时，按 {@code outputChance} 期望产率加安全余量放大初始批次数（对 {@code <=25%} 低概率配方抬高保底余量至 {@code +4} 批）。</li>
     * </ul>
     */
    public static final class ChancedRecipePriorityPolicy {
        private ChancedRecipePriorityPolicy() {}

        public static int computeAlternativeChancePenalty(int outputChance) {
            if (outputChance >= 10000) {
                return 0;
            }
            int clamped = Math.max(1, outputChance);
            return 6500 + (10000 - clamped);
        }

        public static int computeInitialChancedBatches(int minBatches, int outputChance) {
            int safeMin = Math.max(1, minBatches);
            if (outputChance >= 10000) {
                return safeMin;
            }
            int effChance = Math.max(1, outputChance);
            int safetyPad = effChance <= 2500 ? 4 : 2;
            return (int) Math.min(Integer.MAX_VALUE, Math.ceil(safeMin * 15000.0 / effChance) + safetyPad);
        }
    }

    /**
     * 纯可测策略（FIX-027 / BUG-026）：严格限制失败方案缺料诊断树（{@code buildDiagnosticTree}）
     * 及二阶祖先环路探测（{@code canSatisfyStepWithoutAncestorCycle}）在客户端主线程上的节点数与耗时上界，
     * 彻底杜绝深层合成树含不可造叶节点（如超平坦无神秘时代下的 {@code minecraft:brewing_stand}）时发生指数级卡顿。
     */
    public static final class DiagnosticBudgetPolicy {
        /** 单次诊断树构建允许展开的最大节点总数。 */
        public static final int MAX_DIAGNOSTIC_NODES = 1024;
        /** 单次诊断树构建在客户端主线程上的最大允许耗时（毫秒）。 */
        public static final long MAX_DIAGNOSTIC_TIME_MS = 120L;
        /** 诊断树单个节点排序后最多执行二阶祖先环路校验的前列候选配方数。 */
        public static final int MAX_DIAGNOSTIC_CYCLE_CHECKS_PER_NODE = 8;
        /** 单次诊断过程中允许执行的二阶环路探测累计操作步数上限。 */
        public static final int MAX_DIAGNOSTIC_CYCLE_OPS = 8192;
        /** 诊断环路校验在单个矿辞槽位最多抽样检查的替代物品数。 */
        public static final int MAX_DIAGNOSTIC_ALTS_CHECKED = 24;
        /** 诊断环路校验对单个替代物品最多检查的上游子配方数。 */
        public static final int MAX_DIAGNOSTIC_SUBRECIPES_CHECKED = 16;

        private DiagnosticBudgetPolicy() {}

        /** 判断诊断树总展开节点数或累计耗时是否已超出主线程安全预算。 */
        public static boolean isDiagnosticBudgetExceeded(int diagNodes, long elapsedMs) {
            return diagNodes > MAX_DIAGNOSTIC_NODES || elapsedMs >= MAX_DIAGNOSTIC_TIME_MS;
        }

        /** 判断诊断模式下的二阶祖先环路探测步数或整体诊断预算是否已耗尽。 */
        public static boolean isDiagnosticCycleBudgetExceeded(int cycleOps, int diagNodes, long elapsedMs) {
            return cycleOps > MAX_DIAGNOSTIC_CYCLE_OPS || isDiagnosticBudgetExceeded(diagNodes, elapsedMs);
        }
    }

    /**
     * 纯可测策略（FIX-028）：按计划实际单阶段峰值流体单元需求与涉液工序数动态计算空通用流体单元（UFC）目标储备量，
     * 修复旧版 {@code Math.max(64, Math.min(64, maxStageCells * 3)) == 64} 恒定强造 64 个 UFC（如仅为 288L 熔融橡胶额外冲压 78 张锡板）的问题。
     */
    public static final class FluidCellBootstrapPolicy {
        private FluidCellBootstrapPolicy() {}

        /** 根据单阶段最大流体单元占用数与涉液阶段总数，计算常规涉液计划所需的空流体单元基准目标（12..64 个）。 */
        public static int computeTargetEmptyFluidCells(int maxStageCells, int fluidStageCount) {
            int safeMax = Math.max(1, maxStageCells);
            int safeStages = Math.max(1, fluidStageCount);
            return Math.min(64, Math.max(12, safeMax * 3 + Math.min(12, safeStages * 2)));
        }

        /**
         * [FIX-029 / BUG-029]：当基地内没有流体垃圾桶（{@code !hasFluidTrash}）且单方块机器存在超出其 16,000L 输出槽容量的
         * 大宗流体/副产物流体（如 {@code 960x 红石 -> 96x 红宝石粉 + 288,000L 水银}）时，
         * 将目标空流体单元储量动态提升至单方块排空所需单元数（上限 {@code 320}），使规划器在原料充足时一次性预造足额单元；
         * 对普通 {@code <= 64kL} 常规涉液计划则维持 {@code 12..64} 的精简区间。
         */
        public static int computeTargetEmptyFluidCells(int maxStageCells,
                                                       int fluidStageCount,
                                                       int singleblockNonTrashDrainCells,
                                                       boolean hasFluidTrash) {
            int baseTarget = computeTargetEmptyFluidCells(maxStageCells, fluidStageCount);
            if (!hasFluidTrash && singleblockNonTrashDrainCells > baseTarget) {
                return Math.min(320, singleblockNonTrashDrainCells);
            }
            return baseTarget;
        }

        /**
         * 计算单个非多方块机器阶段在无流体垃圾桶时需要用空流体单元从机器内部输出储罐抽出的单元数（上限 320）。
         */
        public static int computeSingleblockStageDrainCells(long stageOutputFluidMb,
                                                            int singleblockTankCapacityMb,
                                                            boolean primaryOutputIsFluid) {
            if (stageOutputFluidMb <= 0L) {
                return 0;
            }
            if (primaryOutputIsFluid) {
                return (int) Math.min(320L, (stageOutputFluidMb + 999L) / 1000L);
            }
            int safeCap = Math.max(4000, singleblockTankCapacityMb);
            int retainableInTank = Math.max(0, safeCap - 4000);
            if (stageOutputFluidMb <= safeCap) {
                return 0;
            }
            long mustDrainMb = stageOutputFluidMb - retainableInTank;
            return (int) Math.min(320L, ((mustDrainMb + 999L) / 1000L) + 2L);
        }

        /**
         * [FIX-030 / BUG-030]：严格隔离非 {@code 1000L} 整数倍熔融流体（如 {@code 576L molten.glass}、{@code 144L molten.rubber}）
         * 所需的刚性通用流体单元（{@code IC2:itemFluidCell} UFC）底池与普通空单元（{@code IC2:itemCellEmpty}）：
         * <ul>
         *   <li>{@code IC2:itemCellEmpty} 只能盛装整千毫桶流体，绝不能计入非整千工序（及无流体垃圾桶时被先行机器抽液占用的 UFC）底池 {@code mandatoryUfcBaseline}；</li>
         *   <li>仅在总目标 {@code totalTargetCells} 超出 {@code mandatoryUfcBaseline} 的纯整千大宗排液溢流部分，才允许用库存 {@code IC2:itemCellEmpty} 抵扣。</li>
         * </ul>
         */
        public static final int SINGLEBLOCK_RESIDUAL_TANK_BUFFER_CELLS = 16;

        /** 计算不计入单方块历史残留储罐缓冲时的刚性通用流体单元（UFC）最低储备底线。 */
        public static int computeMandatoryUfcBaseline(int maxNonThousandCells,
                                                      int nonThousandStageCount,
                                                      int unrecycledSubCapByproductCells,
                                                      boolean hasFluidTrash) {
            return computeMandatoryUfcBaseline(
                    maxNonThousandCells, nonThousandStageCount, unrecycledSubCapByproductCells, 0, hasFluidTrash);
        }

        /**
         * 计算必须由真正通用流体单元（UFC）满足的刚性储备底线：
         * 包含非整千流体工序自身周转需求，以及无流体垃圾桶时会被先行单方块副产物与历史残留储罐占用的 UFC 缓冲量。
         */
        public static int computeMandatoryUfcBaseline(int maxNonThousandCells,
                                                      int nonThousandStageCount,
                                                      int unrecycledSubCapByproductCells,
                                                      int preExistingResidualTankBufferCells,
                                                      boolean hasFluidTrash) {
            if (nonThousandStageCount <= 0) {
                return 0;
            }
            int baseUfc = computeTargetEmptyFluidCells(Math.max(1, maxNonThousandCells), nonThousandStageCount);
            int tieUp = !hasFluidTrash
                    ? (Math.max(0, unrecycledSubCapByproductCells)
                            + (unrecycledSubCapByproductCells > 0 ? Math.max(0, preExistingResidualTankBufferCells) : 0))
                    : 0;
            return Math.min(320, baseUfc + tieUp);
        }

        /**
         * 计算当前库存中可有效抵扣目标流体单元数的等价空单元总量：
         * 刚性 {@code mandatoryUfcBaseline} 部分仅能由 UFC 抵扣，超出底线的整千溢流额度才允许计入普通空单元。
         */
        public static int computeEffectiveExistingCells(int existingUfcCount,
                                                        int existingStdEmptyCellCount,
                                                        int totalTargetCells,
                                                        int mandatoryUfcBaseline) {
            int safeUfc = Math.max(0, existingUfcCount);
            int safeStd = Math.max(0, existingStdEmptyCellCount);
            int stdAllowance = Math.max(0, Math.max(0, totalTargetCells) - Math.max(0, mandatoryUfcBaseline));
            return safeUfc + Math.min(safeStd, stdAllowance);
        }

        /**
         * [FIX-028 / BUG-028]：前置插入到索引 {@code 0} 的通用流体单元（UFC）启动工序只能动用 {@code t = 0} 真实尚未被主计划占用的初始库存
         * {@code max(0, initialStock - baseUsed)}，绝不能偷用主计划后续工序才产出的在途盈余或最终产物（如尚未造出的氯单元）！
         * 返回被暂时剥离的在途盈余映射，供 UFC 合成完毕后原样归还至 {@code stateStock}。
         */
        public static Map<ItemKey, Integer> isolateRemainingInitialStock(Map<ItemKey, Integer> stateStock,
                                                                         Map<ItemKey, Integer> initialStock,
                                                                         Map<ItemKey, Integer> baseUsed) {
            Map<ItemKey, Integer> strippedSurplus = new LinkedHashMap<>();
            if (stateStock == null || stateStock.isEmpty()) return strippedSurplus;
            List<ItemKey> keys = new ArrayList<>(stateStock.keySet());
            for (ItemKey k : keys) {
                int cur = stateStock.getOrDefault(k, 0);
                if (cur <= 0) continue;
                int init = initialStock != null ? Math.max(0, initialStock.getOrDefault(k, 0)) : 0;
                int used = baseUsed != null ? Math.max(0, baseUsed.getOrDefault(k, 0)) : 0;
                int allowedAtTimeZero = Math.max(0, init - used);
                if (cur > allowedAtTimeZero) {
                    strippedSurplus.put(k, cur - allowedAtTimeZero);
                    if (allowedAtTimeZero == 0) {
                        stateStock.remove(k);
                    } else {
                        stateStock.put(k, allowedAtTimeZero);
                    }
                }
            }
            return strippedSurplus;
        }
    }

    /**
     * 纯可测策略（FIX-026 / BUG-025）：控制多组件深层机器合成树（LV 组装机 -> IV 机器 / NASA 火箭）
     * 的原始阶段容量、搜索深度以及正向首选分支与回退分支的子树节点预算分配。
     */
    public static final class DeepTreeBudgetPolicy {
        private DeepTreeBudgetPolicy() {}

        /** 判断当前未合并的原始展开阶段数是否已达到全局安全硬上限 {@link #MAX_RAW_STAGES}。 */
        public static boolean isRawStageLimitExceeded(int currentRawStages) {
            return currentRawStages >= MAX_RAW_STAGES;
        }

        /**
         * 为当前节点存在后续备选配方时的子分支分配搜索节点预算：
         * 正向首选分支分配剩余预算的 7/8（既满足深层多组件树展开，又为回退兄弟分支保底预留至少 1/8 预算）。
         */
        public static int computeSubBranchNodeShare(int remGlobal, int candidateIndex, boolean isForwardPrimary) {
            if (remGlobal <= 48) {
                return remGlobal;
            }
            int reserveForSiblings = 16;
            int maxAssignable = Math.max(32, remGlobal - reserveForSiblings);
            if (candidateIndex == 0 && isForwardPrimary) {
                // 正向首选候选（Wave Rank == 0）：分配 7/8 预算（上限 80,000），避免 (2/3)^18 指数衰减在深度 15..25 饿死合法多组件树，
                // 同时在每一层恒留 >= 1/8 余量保障首个候选缺料时仍能干净回溯到第 2 个合成候选（如合金炉 3:1 橡胶回退至化反 9:1 熔融橡胶）！
                int share = Math.max(64, Math.min(80000, (int) ((remGlobal * 7L) / 8L)));
                return Math.min(share, maxAssignable);
            }
            int fallbackShare = Math.max(48, Math.min(24000, remGlobal / 2));
            return Math.min(fallbackShare, maxAssignable);
        }
    }

    /**
     * 纯可测策略（FIX-039 / BUG-039）：机器工序矿辞替代项整批粒度量化与输入槽位预算守卫。
     * <p>防止同一台 GT 机器工序将同一种矿辞原料拆成多个不足单次加工批量的异种变体
     * （例如单次需 {@code 4x} 电阻的优质集成电路板混装 {@code 2x 电阻 (32716) + 14x 贴片电阻 (32011)}），
     * 并防止跨变体拆分突破单方块机器的物理固体输入槽上限（如 6 槽电路组装机挤占第 6 项原料 {@code 银螺栓} 的输入槽引发 {@code 0/4} 永久停机）。</p>
     */
    public static final class OreDictVariantQuantizationPolicy {
        private OreDictVariantQuantizationPolicy() {}

        /**
         * 计算单个实体替代变体允许取用/合成的最小整批粒度单位：
         * 工作台网格或流体储罐输入可按 {@code 1} 自由组合；机器与匠魂工序的固体输入必须按单批消耗量 {@code specPerCraftCount} 的整数倍对齐。
         */
        public static int computeBatchQuantumUnit(boolean isMachineOrTinkersRecipe,
                                                  boolean isFluidInput,
                                                  int specPerCraftCount) {
            if (!isMachineOrTinkersRecipe || isFluidInput) {
                return 1;
            }
            return Math.max(1, specPerCraftCount);
        }

        /**
         * 将候选替代项的可取用数量向下取整为 {@code quantumUnit} 的整数倍，杜绝塞入不足 1 次配方消耗的残余零头。
         */
        public static int quantizeTakeToWholeBatches(int availableCount, int remainingNeeded, int quantumUnit) {
            int capped = Math.min(Math.max(0, availableCount), Math.max(0, remainingNeeded));
            int unit = Math.max(1, quantumUnit);
            if (unit <= 1) {
                return capped;
            }
            return (capped / unit) * unit;
        }

        /**
         * 判断当前机器阶段在已占用 {@code currentDistinctSolidKeys} 种固体物品（含本槽位首个变体）、
         * 尚余 {@code remainingOtherSolidSpecs} 项其他未解析固体配料及 {@code requiredToolsCount} 件非消耗工具/模具的前提下，
         * 是否仍有富余物理输入槽位接纳当前配料的第 2 种矿辞变体。
         */
        public static boolean canFitAdditionalSolidVariantInStage(int currentDistinctSolidKeys,
                                                                  int remainingOtherSolidSpecs,
                                                                  int requiredToolsCount,
                                                                  int stationSolidSlotCap) {
            if (stationSolidSlotCap <= 0 || stationSolidSlotCap >= Integer.MAX_VALUE / 2) {
                return true;
            }
            long projectedDistinctSolids = (long) Math.max(0, currentDistinctSolidKeys)
                    + 1L
                    + Math.max(0, remainingOtherSolidSpecs)
                    + Math.max(0, requiredToolsCount);
            return projectedDistinctSolids <= stationSolidSlotCap;
        }

        /**
         * 当新合成出的替代变体产出量 {@code availableOfCraftedVariant} 本身已足以覆盖整个工序的完整需求 {@code totalRequired}
         * （例如 1 批贴片电阻直接产出 {@code 16x >= 16}）时，退回先前从库存暂扣的异种变体零散批次，合并为单一纯净物品键以节省输入槽位。
         */
        public static boolean shouldCoalesceStockIntoCraftedVariant(int takenFromStock,
                                                                    int totalRequired,
                                                                    int availableOfCraftedVariant,
                                                                    boolean sameVariantKey) {
            return !sameVariantKey
                    && takenFromStock > 0
                    && totalRequired > 0
                    && availableOfCraftedVariant >= totalRequired;
        }
    }

    /**
     * 纯可测策略（FIX-037 / BUG-037）：规划期离散满流体容器（如格雷 {@code 30xxx} 氮/氯/盐酸/氯仿化学单元、
     * {@code IC2:itemCellEmpty@1/@2} 水/岩浆单元、原版铁桶与匠魂陶桶）与虚拟流体库存（{@code fluid:<name>}）的双向守恒镜像策略。
     * <p>{@code StationRegistry.addStackAndContainedFluid} 在汇总初始库存时，会将每个实体满容器同时记入固体物品键与虚拟 {@code fluid:<name>} 键。
     * 本策略在 {@code t=0} 精确识别各离散固定容量容器在虚拟流体池中的镜像份额（自动剥离可变毫桶通用流体单元 UFC 与储罐中的自由流体余量）：
     * <ul>
     *   <li>当某工序按<b>固体物品</b>消耗离散容器时，同步从虚拟 {@code fluid:<name>} 库存中扣减被消耗镜像份额对应的毫桶数；</li>
     *   <li>当某工序按<b>通用流体</b>消耗 {@code fluid:<name>} 时，优先消耗自由流体（UFC / 储罐 / 计划内新产流体），一旦剩余流体低于离散镜像总额，
     *       同步按整单元向上取整扣减对应离散实体容器库存，彻底根除同一只满单元被固体与流体工序重复双花或送入装罐机退罐虚增流体；</li>
     *   <li>当递归祖先栈 {@code visiting} 正在合成某离散满容器本身（如增产 {@code 24x 氯仿单元 30668}）时，锁定该祖先容器对应的镜像流体份额，
     *       严禁规划器将箱内现成目标单元当作虚拟流体电解拆毁自噬。</li>
     * </ul></p>
     */
    public static final class FluidContainerStockMirrorPolicy {
        private FluidContainerStockMirrorPolicy() {}

        /**
         * 扫描初始库存表，计算每种离散固定容量满流体容器实际被镜像计入虚拟 {@code fluid:<name>} 池的初始件数映射表。
         * 若合成单测未向库存注入对应的虚拟 {@code fluid:<name>} 条目，则镜像件数自然为 {@code 0}，绝不误扣。
         */
        public static Map<ItemKey, Integer> initMirroredContainerCounts(Map<ItemKey, Integer> stock) {
            Map<ItemKey, Integer> mirrored = new LinkedHashMap<>();
            if (stock == null || stock.isEmpty()) {
                return mirrored;
            }
            Map<String, Long> remainingFluidBudgets = new LinkedHashMap<>();
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                ItemKey k = e.getKey();
                int amt = e.getValue() != null ? e.getValue() : 0;
                if (k != null && amt > 0 && k.isFluid()) {
                    String fn = ItemKeyAdapter.MatchLogic.normalizeFluidName(k.getFluidName());
                    if (fn != null && !fn.isEmpty()) {
                        remainingFluidBudgets.merge(fn, (long) amt, Long::sum);
                    }
                }
            }
            if (remainingFluidBudgets.isEmpty()) {
                return mirrored;
            }
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                ItemKey ck = e.getKey();
                int cnt = e.getValue() != null ? e.getValue() : 0;
                if (ck == null || cnt <= 0 || ck.isFluid() || ck.isSmelteryFluid()) {
                    continue;
                }
                ItemKeyAdapter.ContainedFluidInfo info = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(ck);
                if (info == null || info.fluidName == null || info.fluidName.isEmpty() || info.amountMb <= 0) {
                    continue;
                }
                long budget = remainingFluidBudgets.getOrDefault(info.fluidName, 0L);
                if (budget < info.amountMb) {
                    continue;
                }
                int mirroredItems = (int) Math.min((long) cnt, budget / (long) info.amountMb);
                if (mirroredItems > 0) {
                    mirrored.put(ck, mirroredItems);
                    remainingFluidBudgets.put(info.fluidName, budget - (long) mirroredItems * (long) info.amountMb);
                }
            }
            return mirrored;
        }

        /**
         * 计算虚拟流体 {@code fluidName} 当前仍寄存在祖先递归栈 {@code visiting} 目标固体单元内的受保护毫桶数，
         * 防止在生产某满流体单元（如 {@code 氯仿单元}）的子树中反向电解箱内已有的同种满单元。
         */
        public static int computeAncestorLockedFluidMb(String fluidName,
                                                       Map<ItemKey, Integer> mirroredContainers,
                                                       Set<ItemKey> visiting) {
            if (fluidName == null || fluidName.isEmpty()
                    || mirroredContainers == null || mirroredContainers.isEmpty()
                    || visiting == null || visiting.isEmpty()) {
                return 0;
            }
            String want = ItemKeyAdapter.MatchLogic.normalizeFluidName(fluidName);
            if (want == null || want.isEmpty()) {
                return 0;
            }
            long lockedMb = 0L;
            for (Map.Entry<ItemKey, Integer> e : mirroredContainers.entrySet()) {
                ItemKey ck = e.getKey();
                int mCnt = e.getValue() != null ? e.getValue() : 0;
                if (ck == null || mCnt <= 0) continue;
                ItemKeyAdapter.ContainedFluidInfo info = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(ck);
                if (info == null || !want.equals(info.fluidName)) continue;
                for (ItemKey anc : visiting) {
                    if (anc != null && !anc.isFluid() && !anc.isSmelteryFluid()
                            && (ck.equals(anc) || (ck.meta != ItemKey.WILDCARD_META && ck.matches(anc)))) {
                        lockedMb += (long) mCnt * (long) Math.max(1, info.amountMb);
                        break;
                    }
                }
            }
            return (int) Math.min((long) Integer.MAX_VALUE, lockedMb);
        }

        /**
         * 在扣减 {@code consumedKey} 库存（扣前数量为 {@code previousHave}，请求扣减量为 {@code amountRequested}）后，
         * 同步执行离散固体容器与虚拟 {@code fluid:<name>} 库存的双向镜像核销。
         */
        public static void applyMirroredConsumption(Map<ItemKey, Integer> stock,
                                                    Map<ItemKey, Integer> mirroredContainers,
                                                    ItemKey consumedKey,
                                                    int previousHave,
                                                    int amountRequested) {
            if (stock == null || mirroredContainers == null || mirroredContainers.isEmpty()
                    || consumedKey == null || previousHave <= 0 || amountRequested <= 0) {
                return;
            }
            int actualTaken = Math.min(previousHave, amountRequested);
            if (actualTaken <= 0) {
                return;
            }
            if (consumedKey.isFluid()) {
                String wantFluid = ItemKeyAdapter.MatchLogic.normalizeFluidName(consumedKey.getFluidName());
                if (wantFluid == null || wantFluid.isEmpty()) {
                    return;
                }
                int remainingFluidAllowedMb = Math.max(0, previousHave - actualTaken);
                long totalMirroredMb = 0L;
                List<ItemKey> matchingContainers = null;
                for (Map.Entry<ItemKey, Integer> e : mirroredContainers.entrySet()) {
                    ItemKey ck = e.getKey();
                    int mCnt = e.getValue() != null ? e.getValue() : 0;
                    if (ck == null || mCnt <= 0) continue;
                    ItemKeyAdapter.ContainedFluidInfo info = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(ck);
                    if (info != null && wantFluid.equals(info.fluidName)) {
                        totalMirroredMb += (long) mCnt * (long) Math.max(1, info.amountMb);
                        if (matchingContainers == null) {
                            matchingContainers = new ArrayList<>(4);
                        }
                        matchingContainers.add(ck);
                    }
                }
                long excessMb = totalMirroredMb - (long) remainingFluidAllowedMb;
                if (excessMb <= 0L || matchingContainers == null) {
                    return;
                }
                for (ItemKey ck : matchingContainers) {
                    if (excessMb <= 0L) break;
                    int mCnt = mirroredContainers.getOrDefault(ck, 0);
                    if (mCnt <= 0) continue;
                    ItemKeyAdapter.ContainedFluidInfo info = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(ck);
                    int unitMb = info != null ? Math.max(1, info.amountMb) : 1000;
                    long neededContainers = (excessMb + (long) unitMb - 1L) / (long) unitMb;
                    int deduct = (int) Math.min((long) mCnt, neededContainers);
                    if (deduct > 0) {
                        mirroredContainers.put(ck, mCnt - deduct);
                        int curStockCnt = stock.getOrDefault(ck, 0);
                        stock.put(ck, Math.max(0, curStockCnt - deduct));
                        excessMb -= (long) deduct * (long) unitMb;
                    }
                }
                return;
            }
            if (!consumedKey.isSmelteryFluid()) {
                int mirroredBefore = mirroredContainers.getOrDefault(consumedKey, 0);
                if (mirroredBefore <= 0) {
                    return;
                }
                int remainingItems = Math.max(0, previousHave - actualTaken);
                if (mirroredBefore <= remainingItems) {
                    return;
                }
                int mirroredConsumed = mirroredBefore - remainingItems;
                mirroredContainers.put(consumedKey, remainingItems);
                ItemKeyAdapter.ContainedFluidInfo info = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(consumedKey);
                if (info == null || info.fluidName == null || info.fluidName.isEmpty()) {
                    return;
                }
                long fluidToDeduct = (long) mirroredConsumed * (long) Math.max(1, info.amountMb);
                for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                    ItemKey fk = e.getKey();
                    int curMb = e.getValue() != null ? e.getValue() : 0;
                    if (fk != null && fk.isFluid() && curMb > 0
                            && info.fluidName.equals(ItemKeyAdapter.MatchLogic.normalizeFluidName(fk.getFluidName()))) {
                        int nextMb = (int) Math.max(0L, (long) curMb - fluidToDeduct);
                        e.setValue(nextMb);
                        fluidToDeduct -= (long) (curMb - nextMb);
                        if (fluidToDeduct <= 0L) {
                            break;
                        }
                    }
                }
            }
        }

        /**
         * 当矿辞单变体归并（FIX-039）将先前从初始库存暂扣的固体物品退回库存时，无损还原其对应的镜像容器份额与虚拟流体毫桶数。
         */
        public static void refundMirroredSolidConsumption(Map<ItemKey, Integer> stock,
                                                          Map<ItemKey, Integer> mirroredContainers,
                                                          ItemKey refundedSolidKey,
                                                          int refundCount,
                                                          int preConsumeMirroredCount) {
            if (stock == null || refundedSolidKey == null || refundCount <= 0) {
                return;
            }
            stock.merge(refundedSolidKey, refundCount, Integer::sum);
            if (mirroredContainers == null || preConsumeMirroredCount <= 0) {
                return;
            }
            int curMirrored = mirroredContainers.getOrDefault(refundedSolidKey, 0);
            int restoredMirrored = Math.min(preConsumeMirroredCount, curMirrored + refundCount);
            int deltaMirrored = restoredMirrored - curMirrored;
            if (deltaMirrored <= 0) {
                return;
            }
            mirroredContainers.put(refundedSolidKey, restoredMirrored);
            ItemKeyAdapter.ContainedFluidInfo info = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(refundedSolidKey);
            if (info == null || info.fluidName == null || info.fluidName.isEmpty()) {
                return;
            }
            int addMb = (int) Math.min(1_000_000_000L, (long) deltaMirrored * (long) Math.max(1, info.amountMb));
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                ItemKey fk = e.getKey();
                if (fk != null && fk.isFluid()
                        && info.fluidName.equals(ItemKeyAdapter.MatchLogic.normalizeFluidName(fk.getFluidName()))) {
                    int cur = e.getValue() != null ? e.getValue() : 0;
                    e.setValue((int) Math.min(1_000_000_000L, (long) cur + (long) addMb));
                    return;
                }
            }
        }
    }
    /** 将消耗单一流体超过 16,000L 的多批次阶段拆分为子块，使约 24 个通用流体单元即可胜任任意规模的生产。 */
    private static final int MAX_FLUID_CHUNK_MB = 16000;
    /** 将重复的固体加工阶段合并为单次批量运行，单阶段最多合并 4 整组（256 个物品）。 */
    private static final int MAX_SOLID_CONSOLIDATED_ITEMS = 256;
    /**
     * Bug #8：单个工作台合成/接水/凿子阶段允许同时占用的最大背包输入槽位数
     * （玩家总共 36 格背包；将单阶段输入占用上限设为 18 格，可为快捷栏工具、随身背包和产物留出充裕空间，
     * 防止 32 个不可堆叠的水桶把箱子取物流程彻底卡死！）。
     */
    public static final int MAX_INVENTORY_SLOTS_PER_STAGE = 18;
    public static final int BUCKETS_PER_WAVE = 4;
    private static final int MAX_REUSABLE_CONTAINER_CHUNKS = 64;

    /**
     * 纯 Java、支持无头测试的工作站距离与并行同级分片策略：
     * <ul>
     *   <li>{@link RecipeStep.Kind#CRAFTING_2X2} 默认采用零走位的 {@code station == null}（{@code INV2X2} 背包合成），
     *       除非在距离 {@code origin} {@code <= 4} 格范围内就存在工作台站点。</li>
     *   <li>{@link RecipeStep.Kind#CRAFTING_3X3} 仅当距离差在 {@code <= 10} 格以内时，才会优先选择
     *       {@link WorldStation#isTinkersCraftingStation()} 而非更近的原版工作台。</li>
     *   <li>并行同级分片会跳过距离 {@code primaryPos} 超过 {@code > 36} 格的同级工作站，除非
     *       {@code estimatedStageDurationTicks >= 1600L}。</li>
     * </ul>
     */
    public static final class StationSelectionPolicy {
        public static final double CRAFTING_2X2_MAX_STATION_DIST = 4.0D;
        public static final double TINKERS_3X3_MAX_EXTRA_DIST = 10.0D;
        public static final double PARALLEL_LOCAL_PEER_MAX_DIST = 36.0D;
        public static final long PARALLEL_DISTANT_MIN_DURATION_TICKS = 1600L;

        private StationSelectionPolicy() {}

        public static WorldStation selectCrafting2x2Station(List<WorldStation> stations, BlockPos3 origin) {
            if (origin == null || stations == null || stations.isEmpty()) {
                return null;
            }
            double maxDistSq = CRAFTING_2X2_MAX_STATION_DIST * CRAFTING_2X2_MAX_STATION_DIST;
            WorldStation best = null;
            double bestDistSq = Double.MAX_VALUE;
            for (WorldStation s : stations) {
                if (s == null || s.type != StationType.CRAFTING_STATION) continue;
                double dSq = s.pos.distSq(origin);
                if (dSq > maxDistSq) continue;
                if (best == null) {
                    best = s;
                    bestDistSq = dSq;
                } else {
                    boolean candTc = s.isTinkersCraftingStation();
                    boolean bestTc = best.isTinkersCraftingStation();
                    if (candTc != bestTc) {
                        if (candTc) {
                            best = s;
                            bestDistSq = dSq;
                        }
                    } else if (dSq < bestDistSq - 1e-6D) {
                        best = s;
                        bestDistSq = dSq;
                    }
                }
            }
            return best;
        }

        public static boolean isBetterCrafting3x3Station(WorldStation cand, WorldStation best, BlockPos3 origin) {
            boolean candTc = cand.isTinkersCraftingStation();
            boolean bestTc = best.isTinkersCraftingStation();
            if (origin != null) {
                double candDist = Math.sqrt(cand.pos.distSq(origin));
                double bestDist = Math.sqrt(best.pos.distSq(origin));
                if (candTc && !bestTc) {
                    return (candDist - bestDist) <= TINKERS_3X3_MAX_EXTRA_DIST;
                }
                if (!candTc && bestTc) {
                    return (bestDist - candDist) > TINKERS_3X3_MAX_EXTRA_DIST;
                }
                return candDist < bestDist - 1e-6D;
            }
            if (candTc && !bestTc) {
                return Math.sqrt(cand.pos.distSq(best.pos)) <= TINKERS_3X3_MAX_EXTRA_DIST;
            }
            return false;
        }

        public static boolean shouldIncludeParallelPeer(BlockPos3 primaryPos, BlockPos3 candidatePos,
                                                        long estimatedStageDurationTicks) {
            if (primaryPos == null || candidatePos == null) return false;
            if (estimatedStageDurationTicks >= PARALLEL_DISTANT_MIN_DURATION_TICKS) {
                return true;
            }
            return candidatePos.distSq(primaryPos) <= PARALLEL_LOCAL_PEER_MAX_DIST * PARALLEL_LOCAL_PEER_MAX_DIST;
        }
    }

    /**
     * 纯可测策略（FIX-024 / BUG-024）：未钉选特定材质的 GT 元工具（剪线钳、螺丝刀、扳手、锉刀、锤子、撬棍等）材质优选规则。
     *
     * <p>修复旧版 {@code reachDepth <= 2 ? 0 : 1} 硬阈值导致所有需要螺丝（{@code 锭[0] -> 杆[1] -> 螺栓[2] -> 螺丝[3] -> 工具[4]}，
     * {@code reachDepth = 4 > 2}）的元工具与需要 10+ 步多金属混料/冶炼炉合金（如未库存的锌曜钢）落入同一优先级桶、
     * 进而按 {@code -toolQualityScore} 盲目触发跨矿石/冶炼炉长链合成的问题。</p>
     */
    public static final class ToolMaterialSelectionPolicy {
        private ToolMaterialSelectionPolicy() {}

        /** 判断物品是否属于尚未冶炼成型的原矿、粉碎矿或矿粉（禁止将其误判为现成可机械冷加工的金属基材）。 */
        public static boolean isRawOreOrDustKey(ItemKey key) {
            if (key == null) return false;
            String reg = key.registryId != null ? key.registryId.toLowerCase(java.util.Locale.ROOT) : "";
            String disp = key.displayName != null ? key.displayName.toLowerCase(java.util.Locale.ROOT) : "";
            if (reg.contains("blockores") || reg.contains(":ore") || reg.contains("rawore")
                    || reg.contains("crushed") || reg.contains("dust") || reg.contains("powder")
                    || reg.contains("dirty") || reg.contains("impure")) {
                return true;
            }
            return disp.contains("矿石") || disp.contains("粉碎") || disp.endsWith("粉")
                    || disp.contains(" ore") || disp.startsWith("ore ")
                    || disp.contains(" dust") || disp.startsWith("dust ")
                    || disp.contains("crushed");
        }

        /**
         * 判断子配方是否属于单一固体成材的纯机械冷加工工序（如卷板、车床、切螺栓/螺丝、挤压、锻造、工作台合成），
         * 排除一切熔炼、高炉、冶炼炉合金、粉碎、洗矿或化学反应工序。
         */
        public static boolean isSingleMaterialMechanicalShapingStep(RecipeStep sub) {
            if (sub == null || sub.isRecycle || sub.primaryOutputCount <= 0) return false;
            switch (sub.kind) {
                case SMELTING:
                case TIC_SMELTERY_MELT:
                case TIC_SMELTERY_ALLOY:
                case TIC_CASTING_TABLE:
                case TIC_CASTING_BASIN:
                case WATER_FILL:
                case CAULDRON_WASH:
                case BLACKBOX_LINE:
                case PASSIVE_LINE:
                    return false;
                default:
                    break;
            }
            String mid = sub.machineId != null ? sub.machineId.toLowerCase(java.util.Locale.ROOT) : "";
            if (mid.contains("blast") || mid.contains("macerator") || mid.contains("pulverizer")
                    || mid.contains("centrifuge") || mid.contains("electrolyzer") || mid.contains("chemical")
                    || mid.contains("mixer") || mid.contains("extractor") || mid.contains("arcfurnace")
                    || mid.contains("orewasher") || mid.contains("sifter") || mid.contains("autoclave")
                    || mid.contains("distill") || mid.contains("pyrolyse") || mid.contains("implosion")
                    || mid.contains("vacuum") || mid.contains("furnace")) {
                return false;
            }
            String singleCanonicalFamily = null;
            int consumedCount = 0;
            for (IngredientSpec sp : sub.inputs) {
                if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed) continue;
                if (sp.alternatives.isEmpty()) return false;
                ItemKey first = sp.alternatives.get(0);
                if (first == null || first.isFluid() || first.isSmelteryFluid() || isRawOreOrDustKey(first)) {
                    return false;
                }
                String ck = first.canonicalKey();
                if (singleCanonicalFamily == null) {
                    singleCanonicalFamily = ck;
                } else if (!singleCanonicalFamily.equals(ck)) {
                    return false;
                }
                consumedCount++;
            }
            return consumedCount >= 1;
        }

        /**
         * 比较两条未钉选材质的 GT 元工具候选配方：
         * 非回收优先 -> 库存现成基材可纯机械直造优先（组内按最高工具品质降序）-> 否则按最短有效合成深度优先。
         */
        public static int compareToolCandidates(boolean recycleA, boolean stockedReadyA, int qualityA,
                                                int effDepthA, int stockReadinessA, int yieldPenA,
                                                boolean recycleB, boolean stockedReadyB, int qualityB,
                                                int effDepthB, int stockReadinessB, int yieldPenB) {
            int cmp = Integer.compare(recycleA ? 1 : 0, recycleB ? 1 : 0);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(stockedReadyA ? 0 : 1, stockedReadyB ? 0 : 1);
            if (cmp != 0) return cmp;
            if (stockedReadyA) {
                cmp = Integer.compare(-qualityA, -qualityB);
                if (cmp != 0) return cmp;
                return Integer.compare(effDepthA * 100 - stockReadinessA + yieldPenA,
                        effDepthB * 100 - stockReadinessB + yieldPenB);
            }
            cmp = Integer.compare(effDepthA, effDepthB);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(-qualityA, -qualityB);
            if (cmp != 0) return cmp;
            return Integer.compare(-stockReadinessA + yieldPenA, -stockReadinessB + yieldPenB);
        }
    }

    private ProductionPlanner() {}

    /** 若 {@code key} 是任意 GT 撬棍或铁路（Railcraft）撬棍，则返回 true（Bug #9 跨模组工具家族）。 */
    public static boolean isCrowbarKey(ItemKey key) {
        if (key == null || key.registryId == null) return false;
        if ("gregtech:gt.metatool.01".equals(key.registryId) && key.meta == 20) return true;
        return key.registryId.startsWith("Railcraft:tool.crowbar");
    }

    /** 若 {@code key} 是应当根据现有库存自动挑选最佳材质的可合成 GT 元工具或撬棍，则返回 true。 */
    public static boolean isBestMaterialToolTarget(ItemKey key) {
        if (key == null || key.registryId == null) return false;
        return isCrowbarKey(key) || key.registryId.contains("gt.metatool.");
    }

    /** 若 {@code recipeOut} 直接满足 {@code target}，或通过统一撬棍家族满足（Bug #9），则返回 true。 */
    static boolean matchesTargetOrToolFamily(ItemKey recipeOut, ItemKey target) {
        if (recipeOut == null || target == null) return false;
        if (recipeOut.matches(target)) return true;
        return isCrowbarKey(recipeOut) && isCrowbarKey(target);
    }

    /**
     * 估算 {@link ItemKey} 在 Minecraft 中的真实最大堆叠数（纯 Java 无头安全！）。
     * 满流体桶与工具的 maxStackSize=1；空桶/末影珍珠=16；普通物品=64。
     */
    public static int estimateMaxStackSize(ItemKey key) {
        if (key == null || key.isFluid() || key.isSmelteryFluid()) return 64;
        try {
            net.minecraft.item.ItemStack st = ItemKeyAdapter.toStack(key);
            if (st != null && st.getItem() != null) {
                return Math.max(1, st.getMaxStackSize());
            }
        } catch (Throwable ignored) {}
        String id = key.registryId != null ? key.registryId.toLowerCase(java.util.Locale.ROOT) : "";
        boolean isChiselTool = id.equals("chisel:chisel") || id.equals("chisel:diamondchisel")
                || id.equals("chisel:obsidianchisel") || id.equals("chisel:netherstarchisel")
                || id.endsWith(":chisel") || id.endsWith("_chisel");
        if (key.isWaterOrConcreteBucket() || id.contains("water_bucket") || id.contains("lava_bucket") || id.contains("milk_bucket")
                || id.contains("claybucketwater") || id.contains("claybucketlava") || id.contains("claybucketmilk")
                || id.contains("bucketwater") || id.contains("bucketlava") || id.contains("bucketmilk")
                || id.contains("bucket_water") || id.contains("bucket_lava")
                || id.contains("gt.metatool") || id.contains("tool.crowbar")
                || id.contains("pickaxe") || id.contains("shovel") || id.contains("sword")
                || isChiselTool || id.contains("wrench")) {
            return 1;
        }
        if (id.equals("minecraft:bucket") || id.contains("claybucketfired") || id.contains("claybucketunfired")
                || id.contains("ender_pearl") || id.contains("snowball") || id.contains("minecraft:egg")) {
            return 16;
        }
        return 64;
    }

    /** 一次配方占用的满桶格数。装水后拌成混凝土会继续占用同一格。 */
    public static int bucketSlotsPerBatch(RecipeStep recipe) {
        int inputs = 0;
        for (IngredientSpec input : recipe.inputs) {
            if (!input.nonConsumed && !input.isProgrammedCircuit
                    && input.alternatives.stream().anyMatch(ItemKey::isWaterOrConcreteBucket)) inputs += input.count;
        }
        int outputs = recipe.primaryOutput.isWaterOrConcreteBucket() ? recipe.primaryOutputCount : 0;
        for (RecipeStep.ItemAmount extra : recipe.extraOutputs) {
            if (extra.item.isWaterOrConcreteBucket()) outputs += extra.count;
        }
        return Math.max(inputs, outputs);
    }

    /** 计算某个阶段同时携带其全部消耗输入与工具所需的背包槽位总数（Bug #8）。 */
    public static int estimateStageInputSlots(RecipeStep recipe, int batches) {
        if (recipe == null) return 0;
        int safeBatches = Math.max(1, batches);
        int slots = 0;
        for (IngredientSpec spec : recipe.inputs) {
            if (spec.isProgrammedCircuit || spec.alternatives.isEmpty()) continue;
            ItemKey rep = spec.alternatives.get(0);
            if (rep.isFluid() || rep.isSmelteryFluid()) continue;
            if (spec.nonConsumed) {
                slots += 1;
            } else {
                int maxStack = Math.max(1, estimateMaxStackSize(rep));
                int req = Math.max(1, spec.count * safeBatches);
                slots += Math.max(1, (req + maxStack - 1) / maxStack);
            }
        }
        int outputSlots = 0;
        if (!recipe.primaryOutput.isFluid() && !recipe.primaryOutput.isSmelteryFluid()) {
            int outMax = Math.max(1, estimateMaxStackSize(recipe.primaryOutput));
            if (outMax <= 1) {
                outputSlots = Math.max(1, recipe.primaryOutputCount * safeBatches);
            }
        }
        return Math.max(slots, outputSlots);
    }

    /**
     * Chisel 2 等价雕琢团（1-hop 完全图 {@code A <-> B <-> C}）防环路与原生合成优先级策略（BUG-016 / FIX-016）：
     * <ol>
     *   <li><b>严禁 {@code CHISEL -> CHISEL} 二跳串联</b>：任意雕琢组内两方块均一步直达，因此 {@code Kind.CHISEL} 的消耗源方块
     *       绝不可再由另一条 {@code Kind.CHISEL} 配方递归生产（仅允许来自现成库存或非 {@code CHISEL} 合成路线），从根源上消灭 2..7 层凿子团组合爆炸与双向死循环。</li>
     *   <li><b>原生/机器合成优先于零库存绕道雕琢</b>：当目标 {@code dst} 自身已有可达的非 {@code CHISEL} 合成路线
     *       （如 {@code 4x 红砖 -> 砖块} 或 {@code 冶炼炉/浇铸盆 -> 透明玻璃}）时，仅当源方块 {@code src} 在库存中已有现成存货（{@code srcInStock > 0}）
     *       才优先尝试 {@code CHISEL(src -> dst)}；若 {@code srcInStock <= 0} 则严格排在 {@code dst} 自身非 {@code CHISEL} 路线之后。
     *       而当 {@code dst} 自身尚无可达非 {@code CHISEL} 路线（如蒸汽期 {@code minecraft:glass} 尚无钢块模具）时，
     *       自动启用具有非 {@code CHISEL} 合成来源的 {@code src}（{@code 玻璃粉 -> 冶炼炉 -> 透明玻璃 -> 凿子 -> 原版玻璃}）一步打通！</li>
     * </ol>
     */
    public static final class ChiselPriorityPolicy {
        private ChiselPriorityPolicy() {}

        /**
         * 判断候选 Chisel 雕琢步骤能否在不发生 {@code CHISEL -> CHISEL} 二跳串联的前提下成立：
         * 父节点禁止凿子时直接拒绝；否则要求源方块现成库存充足或拥有可达的非凿子合成来源。
         */
        public static boolean canChiselCandidateSucceedWithoutChiselChain(boolean parentForbidsChisel,
                                                                          int srcInStock,
                                                                          int requiredSrcCount,
                                                                          boolean srcHasNonChiselProducer) {
            if (parentForbidsChisel) {
                return false;
            }
            if (srcInStock >= Math.max(1, requiredSrcCount)) {
                return true;
            }
            return srcHasNonChiselProducer;
        }

        /**
         * 计算凿子配方与常规合成配方的相对排序等级：
         * 源方块库存充足的直接雕琢排第 0 位，常规非凿子合成（或目标本身无非凿子路线时的绕道雕琢）排第 1 位，
         * 目标已有常规合成路线时的零库存绕道雕琢排第 2 位。
         */
        public static int computeChiselOrderingRank(boolean isChiselRecipe,
                                                    int srcInStock,
                                                    int requiredSrcCount,
                                                    boolean targetHasNonChiselSynthesis) {
            if (!isChiselRecipe) {
                return 1;
            }
            if (srcInStock >= Math.max(1, requiredSrcCount)) {
                return 0;
            }
            return targetHasNonChiselSynthesis ? 2 : 1;
        }
    }

    /**
     * 固有正向合成波次（Intrinsic Horn-SAT Wave）排序策略（FIX-023，零 MC 类依赖）：
     * <ul>
     *   <li>无论箱内是否残留少量高阶成品（如 {@code 1x 玻璃}、{@code 1x 通透玻璃}、{@code 1x 书}），
     *       从原生采集基础物（矿石、沙子、燧石、粘土、原木、水、红石等，{@code wave = 0}）出发的最短 Horn-SAT 发现波次
     *       始终满足正向有向无环层次（如 {@code 沙子[0] + 燧石[0] -> 石英砂[1] -> 玻璃粉[2] -> 玻璃管/熔融玻璃[3] -> 通透玻璃[4] -> 凿子玻璃[5]}）。</li>
     *   <li>对每条候选配方中【当前现成非祖先库存尚不足（{@code haveInStock < reqTotal}）】的待合成输入，计算最大固有波次 {@code maxInWave}：
     *       正向合成（{@code maxInWave < targetWave}）恒得 {@code 0} 分排在 {@code index 0}；
     *       同层横向转化（{@code maxInWave == targetWave}）得 {@code 1} 分；
     *       一切 2-hop / 3-hop / N-hop 反向回磨/拆解/打包绕路（如 {@code 通透玻璃[4] -> 研磨机 -> 玻璃粉[2]}、
     *       {@code 小撮玻璃粉[3] -> 打包 -> 玻璃粉[2]}、{@code 书架[3] -> 提取机 -> 书[2]}）得 {@code 1 + (maxInWave - targetWave) >= 2} 分，
     *       在 O(1) 时间内自动沉底，绝不消耗深层多电路机器树的搜索节点配额！</li>
     * </ul>
     */
    public static final class ForwardWavePolicy {
        /** 即使存在机器副产/转化配方，在自然世界中仍属于波次 0 底层采集起点的原生资源规范键集合。 */
        private static final Set<String> INTRINSIC_RAW_WORLD_KEYS = new HashSet<>(java.util.Arrays.asList(
                "minecraft:cobblestone@0", "minecraft:stone@0", "minecraft:gravel@0",
                "minecraft:sand@0", "minecraft:sand@1", "minecraft:dirt@0",
                "minecraft:clay_ball@0", "minecraft:flint@0",
                "minecraft:netherrack@0", "minecraft:soul_sand@0", "minecraft:end_stone@0", "minecraft:obsidian@0",
                "minecraft:coal@0", "minecraft:redstone@0", "minecraft:glowstone_dust@0", "minecraft:quartz@0",
                "minecraft:dye@4", "minecraft:reeds@0", "minecraft:leather@0", "minecraft:string@0",
                "minecraft:feather@0", "minecraft:bone@0", "minecraft:slime_ball@0",
                "minecraft:ender_pearl@0", "minecraft:blaze_rod@0", "ic2:itemharz@0",
                "fluid:water@0", "fluid:lava@0"
        ));

        private ForwardWavePolicy() {}

        /** 判断规范键是否属于固定锚定在固有波次 0 的世界原生采集物（原石、沙砾、原木、矿石、水、岩浆、树脂等）。 */
        public static boolean isIntrinsicRawBaseCanonicalKey(String canonicalKey) {
            if (canonicalKey == null || canonicalKey.isEmpty()) return false;
            String lower = canonicalKey.toLowerCase(java.util.Locale.ROOT);
            if (lower.endsWith("@" + ItemKey.WILDCARD_META)) return false;
            if (INTRINSIC_RAW_WORLD_KEYS.contains(lower)) return true;
            if (lower.startsWith("minecraft:log@") || lower.startsWith("minecraft:log2@")) return true;
            return lower.contains(":gt.blockores") || lower.contains(":rawore")
                    || lower.contains(":ore_") || lower.contains("_ore@");
        }

        /**
         * 根据产物固有波次与缺库存待合成输入的最大固有波次计算逆向惩罚等级：
         * 正向加工（输入波次 &lt; 产物波次）返回 0，同波次平级转化返回 1，高阶成品逆向回磨/拆解返回 {@code >= 2}。
         */
        public static int computeBackwardWaveRank(int targetIntrinsicWave,
                                                  int maxUnsatisfiedInputIntrinsicWave) {
            if (targetIntrinsicWave <= 0 || maxUnsatisfiedInputIntrinsicWave < 0) {
                return 0;
            }
            if (maxUnsatisfiedInputIntrinsicWave < targetIntrinsicWave) {
                return 0;
            }
            return 1 + (maxUnsatisfiedInputIntrinsicWave - targetIntrinsicWave);
        }
    }

    public static ProductionPlan plan(ItemKey target, int count,
                                      Map<ItemKey, Integer> initialStock,
                                      List<WorldStation> availableStations,
                                      IRecipeSource recipeSource) {
        return plan(target, count, true, initialStock, availableStations, recipeSource, Collections.emptyMap());
    }

    public static ProductionPlan plan(ItemKey target, int count, boolean produceAdditional,
                                      Map<ItemKey, Integer> initialStock,
                                      List<WorldStation> availableStations,
                                      IRecipeSource recipeSource) {
        return plan(target, count, produceAdditional, initialStock, availableStations, recipeSource, Collections.emptyMap());
    }

    public static ProductionPlan plan(ItemKey target, int count, boolean produceAdditional,
                                      Map<ItemKey, Integer> initialStock,
                                      List<WorldStation> availableStations,
                                      IRecipeSource recipeSource,
                                      Map<String, String> pinnedRecipes) {
        return plan(target, count, produceAdditional, initialStock, availableStations, recipeSource, pinnedRecipes, null);
    }

    public static ProductionPlan plan(ItemKey target, int count, boolean produceAdditional,
                                      Map<ItemKey, Integer> initialStock,
                                      List<WorldStation> availableStations,
                                      IRecipeSource recipeSource,
                                      Map<String, String> pinnedRecipes,
                                      ItemKey autoFluidCellKey) {
        return plan(target, count, produceAdditional, initialStock, availableStations, recipeSource,
                pinnedRecipes, autoFluidCellKey, resolveLivePlayerOriginOrNull());
    }

    public static ProductionPlan plan(ItemKey target, int count, boolean produceAdditional,
                                      Map<ItemKey, Integer> initialStock,
                                      List<WorldStation> availableStations,
                                      IRecipeSource recipeSource,
                                      Map<String, String> pinnedRecipes,
                                      ItemKey autoFluidCellKey,
                                      BlockPos3 origin) {
        return planWithPreview(target, count, produceAdditional, initialStock, availableStations, recipeSource,
                pinnedRecipes, autoFluidCellKey, origin, null, () -> false);
    }

    /** 界面可先显示有界诊断的缺口；只有完整搜索成功的计划可用于执行。 */
    public static ProductionPlan planWithPreview(ItemKey target, int count, boolean produceAdditional,
                                      Map<ItemKey, Integer> initialStock, List<WorldStation> availableStations,
                                      IRecipeSource recipeSource, Map<String, String> pinnedRecipes,
                                      ItemKey autoFluidCellKey, BlockPos3 origin,
                                      java.util.function.Consumer<ProductionPlan> onDiagnostic,
                                      java.util.function.BooleanSupplier cancelled) {
        Map<ItemKey, Integer> initialCopy = copyPositiveStock(initialStock);
        if (target == null || count <= 0) {
            ItemKey safeTarget = target != null ? target : ItemKey.of("unknown");
            return ProductionPlan.fail(safeTarget, count, initialCopy,
                    Collections.emptyList(),
                    RecipeTreeNode.missingLeaf(safeTarget, Math.max(1, count), 0, false,
                            RtsI18n.tr("gtnhrts.plan.invalid_target", "Invalid target")),
                    RtsI18n.tr("gtnhrts.plan.invalid_target_desc", "Invalid production target or count"));
        }

        ReachabilityMap reachability = recipeSource.computeReachability(initialCopy, availableStations);
        PlannerState state = new PlannerState(initialCopy, availableStations, recipeSource, pinnedRecipes, reachability, origin);
        int needed = count;
        if (!produceAdditional) {
            int have = state.countMatching(target);
            if (have >= count) {
                return ProductionPlan.ok(target, count, Collections.emptyList(), Collections.emptyMap(),
                        initialCopy, RecipeTreeNode.fromStock(target, count, false));
            }
            needed = count - have;
        }

        state.cancelled = cancelled;
        RecipeTreeNode precomputedDiagTree = null;
        if (onDiagnostic != null) {
            precomputedDiagTree = state.buildDiagnosticTree(target, needed, 0, new HashSet<>());
            onDiagnostic.accept(ProductionPlan.fail(target, count, initialCopy,
                    collectLeafMissingRequirements(precomputedDiagTree), precomputedDiagTree, ""));
            state.deadlineMs = System.currentTimeMillis() + MAX_SEARCH_TIME_MS;
        }
        RecipeTreeNode solvedTree = state.produce(target, needed, 0, new HashSet<>());
        if (solvedTree == null && state.sawBudgetAbort && reachability != null) {
            int depthFromStock = reachability.getDepth(target);
            if (depthFromStock >= 0 && depthFromStock <= 4) {
                // 一条深链耗尽预算后，从原库存重新核对短链；可达性只引导搜索，全部工序仍需实际规划成功。
                PlannerState shortSearch = new PlannerState(initialCopy, availableStations, recipeSource,
                        pinnedRecipes, reachability, origin);
                shortSearch.cancelled = cancelled;
                shortSearch.maxDepth = Math.max(2, depthFromStock);
                shortSearch.deadlineMs = System.currentTimeMillis() + 600;
                RecipeTreeNode shortTree = shortSearch.produce(target, needed, 0, new HashSet<>());
                if (shortTree != null) {
                    state = shortSearch;
                    solvedTree = shortTree;
                }
            }
        }
        if (solvedTree == null) {
            // 诊断引导二次救援求解：若主搜索因局部配额或启发式顺序未能一次命中，先构建诊断树；
            // 一旦诊断树确认全链路原料与机器实际上完备无缺口（!missing），则以诊断树选中的配方为引导钉选重新精确求解
            if (precomputedDiagTree == null) precomputedDiagTree = state.buildDiagnosticTree(target, needed, 0, new HashSet<>());
            if (precomputedDiagTree != null && !precomputedDiagTree.missing) {
                Map<String, String> guidedPins = new LinkedHashMap<>();
                if (pinnedRecipes != null) {
                    guidedPins.putAll(pinnedRecipes);
                }
                collectDiagnosticGuidedPins(precomputedDiagTree, guidedPins);
                PlannerState rescueState = new PlannerState(
                        initialCopy, availableStations, recipeSource, guidedPins, reachability, origin);
                rescueState.cancelled = cancelled;
                RecipeTreeNode rescued = rescueState.produce(target, needed, 0, new HashSet<>());
                if (rescued != null) {
                    state = rescueState;
                    solvedTree = rescued;
                }
            }
        }
        if (solvedTree != null) {
            // 若生产计划确实需要流体收集/转运（主产物为流体、包含流体输入，或副产物流体 >16kL），
            // 且当前手头的空流体单元数量不足，则优先自动合成一批通用流体单元！
            int prependedCellStages = 0;
            if (autoFluidCellKey != null && planRequiresFluidCells(state.stages)) {
                // FIX-028 / FIX-029 / FIX-030：综合非整千流体工序的刚性 UFC 底线与无流体垃圾桶时单方块大宗排液需求计算目标空单元数，
                // 并严格限制普通空单元（IC2:itemCellEmpty）只能抵扣超出刚性 UFC 底线的整千排液部分
                boolean hasFluidTrash = hasStationOfType(availableStations, StationType.FLUID_TRASH);
                int maxStageCells = maxFluidOutputCells(state.stages);
                int fluidStageCount = countFluidBearingStages(state.stages);
                int singleblockDrainCells = computeTotalSingleblockNonTrashDrainCells(state.stages);
                int[] nonThousandStats = inspectNonThousandAndSubCapByproductCells(state.stages);
                int mandatoryUfcBaseline = FluidCellBootstrapPolicy.computeMandatoryUfcBaseline(
                        nonThousandStats[0],
                        nonThousandStats[1],
                        nonThousandStats[2],
                        FluidCellBootstrapPolicy.SINGLEBLOCK_RESIDUAL_TANK_BUFFER_CELLS,
                        hasFluidTrash);
                int targetCells = Math.max(
                        mandatoryUfcBaseline,
                        FluidCellBootstrapPolicy.computeTargetEmptyFluidCells(
                                maxStageCells, fluidStageCount, singleblockDrainCells, hasFluidTrash));
                boolean allowStdCellsCount = areOverflowOutputFluidsThousandMultiple(state.stages)
                        || (targetCells > mandatoryUfcBaseline && mandatoryUfcBaseline > 0);
                int existingUfcOnly = countEmptyCellsInStock(initialCopy, autoFluidCellKey, false);
                int existingStdOnly = allowStdCellsCount
                        ? Math.max(0, countEmptyCellsInStock(initialCopy, autoFluidCellKey, true) - existingUfcOnly)
                        : 0;
                int existingEmptyCells = FluidCellBootstrapPolicy.computeEffectiveExistingCells(
                        existingUfcOnly, existingStdOnly, targetCells, mandatoryUfcBaseline);
                if (existingEmptyCells < targetCells) {
                    int[] rawCaps = {targetCells, 192, 128, 96, 64, 48, 36, 24, 16, 12};
                    List<Integer> attempts = new ArrayList<>(rawCaps.length);
                    for (int cap : rawCaps) {
                        int capped = Math.min(targetCells, cap);
                        int want = capped - existingEmptyCells;
                        if (want > 0 && !attempts.contains(want)) {
                            attempts.add(want);
                        }
                    }
                    for (int wantCells : attempts) {
                        if (wantCells <= 0) break;
                        PlannerState.Snapshot snap = new PlannerState.Snapshot(state);
                        // FIX-028：前置插入到 t=0 的 UFC 合成工序仅允许动用尚未被主计划消耗的真实初始库存，暂时剥离主计划后续在途盈余并屏蔽主目标防自环
                        Map<ItemKey, Integer> inFlightSurplus = FluidCellBootstrapPolicy.isolateRemainingInitialStock(
                                state.stock, initialCopy, state.baseUsed);
                        int beforeStages = state.stages.size();
                        Set<ItemKey> bootstrapVisiting = new HashSet<>();
                        if (target != null) {
                            bootstrapVisiting.add(target);
                        }
                        RecipeTreeNode cellNode = state.produce(autoFluidCellKey, wantCells, 0, bootstrapVisiting);
                        if (cellNode != null && state.stages.size() > beforeStages) {
                            // UFC 前置引导阶段求解成功后，原样归还先前剥离的主计划在途盈余
                            for (Map.Entry<ItemKey, Integer> se : inFlightSurplus.entrySet()) {
                                state.stock.merge(se.getKey(), se.getValue(), Integer::sum);
                            }
                            List<RawStage> cellStages = new ArrayList<>(state.stages.subList(beforeStages, state.stages.size()));
                            state.stages.subList(beforeStages, state.stages.size()).clear();
                            state.stages.addAll(0, cellStages);
                            prependedCellStages = cellStages.size();
                            break;
                        }
                        snap.restore(state);
                    }
                }
            }

            // 传入按物理冶炼炉坐标隔离的初始熔融金属台账，确保多冶炼炉并行工序的 dependsOn 依赖精确归属（FIX-018）
            List<ProductionPlan.PlannedStage> rawPlanned = buildPlannedStagesWithDependencies(
                    state.stages, initialCopy, prependedCellStages,
                    state.initialSmelteryFluidStocks, state.strictPerSmelteryFluidStock);
            boolean[] keepUnmergedFlags = new boolean[state.stages.size()];
            for (int i = 0; i < state.stages.size(); i++) {
                keepUnmergedFlags[i] = state.stages.get(i).keepUnmerged;
            }
            int[] remappedUfcIdx = new int[]{prependedCellStages > 0 ? (prependedCellStages - 1) : -1};
            List<ProductionPlan.PlannedStage> stages = consolidateStages(
                    rawPlanned, prependedCellStages, keepUnmergedFlags, remappedUfcIdx);
            stages = splitSlowStagesAcrossParallelStations(stages, availableStations, remappedUfcIdx);
            return ProductionPlan.ok(target, count, stages, state.baseUsed, initialCopy, solvedTree, remappedUfcIdx[0]);
        }

        // 复用上方已预计算的诊断树（避免重复遍历），并在无叶节点缺口时过滤掉不属于当前诊断树的回溯分支残留缺料项
        RecipeTreeNode diagTree = precomputedDiagTree != null
                ? precomputedDiagTree
                : state.buildDiagnosticTree(target, needed, 0, new HashSet<>());
        if (diagTree != null && unavailablePinReason().equals(diagTree.statusNote)) {
            return ProductionPlan.fail(target, count, initialCopy, Collections.emptyList(), diagTree,
                    target.displayName + " · " + diagTree.statusNote);
        }
        if (produceAdditional && diagTree != null && diagTree.missing && diagTree.recipe == null
                && diagTree.isLeaf() && diagTree.fromStockCount >= needed) {
            String reason = RtsI18n.zhEnf("未找到匹配的制造配方，库存已有 %d", "No matching production recipe; %d in stock",
                    diagTree.fromStockCount);
            RecipeTreeNode root = RecipeTreeNode.missingLeaf(target, needed, diagTree.fromStockCount, false, reason);
            return ProductionPlan.fail(target, count, initialCopy, Collections.emptyList(), root,
                    RtsI18n.zhEnf("无法增产 %d × %s（%s）", "Cannot produce %d additional %s (%s)", count, target.displayName, reason));
        }
        List<ProductionPlan.MissingRequirement> leafMissing = collectLeafMissingRequirements(diagTree);
        List<ProductionPlan.MissingRequirement> missing;
        if (!leafMissing.isEmpty()) {
            missing = leafMissing;
        } else {
            // 仅保留确实出现在当前诊断树中的缺料记录，防止无关回溯死分支的残留失败项污染顶部提示
            missing = filterMissingAgainstDiagnosticTree(diagTree, state, target, needed);
        }
        if (missing.isEmpty()) {
            return ProductionPlan.fail(target, count, initialCopy, missing, diagTree,
                    RtsI18n.zhEnf("%s 的配方链尚未核实，展开诊断查看中间件。", "Unverified recipe chain for %s; inspect its components.", target.displayName));
        }
        StringBuilder sb = new StringBuilder(RtsI18n.trf("gtnhrts.plan.cannot_produce_final",
                "Cannot produce %dx %s — Shortfall for this route:", count, target.displayName)).append(' ');
        for (int i = 0; i < Math.min(5, missing.size()); i++) {
            if (i > 0) sb.append(", ");
            ProductionPlan.MissingRequirement mr = missing.get(i);
            sb.append(formatConciseMissingItem(mr));
        }
        if (missing.size() > 5) {
            sb.append(" (+").append(missing.size() - 5).append(")");
        }
        return ProductionPlan.fail(target, count, initialCopy, missing, diagTree, sb.toString());
    }

    /** 右键菜单与自动规划共用整单成本，耗材与工时相同时优先现货充足的配方。 */
    public static List<RecipeStep> recipeChoiceCandidates(ItemKey item, int quantity,
            Map<ItemKey, Integer> stock, List<WorldStation> stations, IRecipeSource source, BlockPos3 origin) {
        ReachabilityMap reach = source.computeReachability(stock, stations);
        PlannerState state = new PlannerState(stock, stations, source, Collections.emptyMap(), reach, origin);
        Map<RecipeStep, CandidateOption> choices = new LinkedHashMap<>();
        for (RecipeStep step : state.recipesFor(item)) {
            if (choices.containsKey(step) || !matchesTargetOrToolFamily(step.primaryOutput, item)) continue;
            WorldStation station = state.findBestStationFor(step);
            if (step.kind != RecipeStep.Kind.CRAFTING_2X2 && step.kind != RecipeStep.Kind.CHISEL && station == null) continue;
            if (reach != null && step.inputs.stream().anyMatch(input -> input.nonConsumed && !input.isProgrammedCircuit
                    && state.findExistingAlternative(input) == null && reach.getIngredientDepth(input) < 0)) continue;
            int batches = batchesFor(step, quantity);
            CandidateOption candidate = new CandidateOption(step, station, batches, 0);
            candidate.cost = OrderCost.estimate(candidate);
            candidate.stockReadiness = state.scoreDiagnosticStockReadiness(step, batches, state.stock);
            candidate.questScore = state.questHints.score(step);
            choices.put(step, candidate);
        }
        List<CandidateOption> sorted = new ArrayList<>(choices.values());
        sorted.sort(Comparator.comparing((CandidateOption o) -> o.cost)
                .thenComparingInt(o -> -o.stockReadiness)
                .thenComparingInt(o -> -o.questScore));
        List<RecipeStep> ordered = new ArrayList<>(sorted.size());
        for (CandidateOption option : sorted) ordered.add(option.recipe);
        return ordered;
    }

    private static int batchesFor(RecipeStep step, int quantity) {
        return 1 + (Math.max(1, quantity) - 1) / Math.max(1, step.primaryOutputCount);
    }

    public static boolean isMoltenPolyethylene(ItemKey item) {
        return item != null && "molten.plastic".equals(item.getFluidName());
    }

    // 按配方输入识别聚合路线，不能只看化反机器名或本地化的显示文字。
    static boolean usesEthylene(RecipeStep step) {
        if (!isMoltenPolyethylene(step.primaryOutput)) return false;
        if (!"gt.recipe.chemicalreactor".equals(step.machineId)
                && !"gt.recipe.largechemicalreactor".equals(step.machineId)) return false;
        for (IngredientSpec input : step.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit) continue;
            for (ItemKey key : input.alternatives) {
                if ("ethylene".equals(key.getFluidName())) return true;
            }
        }
        return false;
    }

    private static int polymerizationMenuRank(RecipeStep step) {
        if (!usesEthylene(step)) return 2;
        return "gt.recipe.chemicalreactor".equals(step.machineId) ? 0 : 1;
    }

    /** 手动查缺口时也要允许选择尚未备料、尚未建造对应机器的路线。 */
    public static List<RecipeStep> diagnosticRecipeChoices(ItemKey item, IRecipeSource source) {
        Map<String, RecipeStep> choices = new LinkedHashMap<>();
        List<RecipeStep> recipes = source.disabledRecipes().enabled(source.findRecipesProducing(item));
        if (recipes != null) {
            for (RecipeStep step : recipes) {
                if (step != null && matchesTargetOrToolFamily(step.primaryOutput, item)) {
                    choices.putIfAbsent(PinnedRecipeSpec.encodeIndexedChoice(step), step);
                }
            }
        }
        List<RecipeStep> ordered = new ArrayList<>(choices.values());
        QuestRecipeHints hints = QuestRecipeHints.current();
        Comparator<RecipeStep> order = Comparator.comparingInt(hints::score).reversed();
        if (isMoltenPolyethylene(item)) {
            order = Comparator.comparingInt(ProductionPlanner::polymerizationMenuRank)
                    .thenComparingInt(s -> usesEthylene(s) ? s.requiredCircuit : 0)
                    .thenComparing(order);
        }
        ordered.sort(order);
        return ordered;
    }

    private static BlockPos3 resolveLivePlayerOriginOrNull() {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            if (mc != null && mc.thePlayer != null) {
                return new BlockPos3(
                        (int) Math.floor(mc.thePlayer.posX),
                        (int) Math.floor(mc.thePlayer.posY + 0.52D),
                        (int) Math.floor(mc.thePlayer.posZ));
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean planRequiresFluidCells(List<RawStage> stages) {
        long totalByproductFluidMb = 0L;
        for (RawStage s : stages) {
            if (s.recipe.primaryOutput.isFluid() || s.recipe.hasFluidInputs()) {
                return true;
            }
            for (RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                if (ex.item.isFluid() && ex.count > 0) {
                    totalByproductFluidMb += (long) ex.count * Math.max(1, s.batches);
                }
            }
        }
        return totalByproductFluidMb > 16000L;
    }

    /** 统计计划中涉及流体输入、流体主产物或流体副产物的原始阶段数（最少返回 1）。 */
    private static int countFluidBearingStages(List<RawStage> stages) {
        int count = 0;
        for (RawStage s : stages) {
            boolean hasFl = s.recipe.primaryOutput.isFluid() || s.recipe.hasFluidInputs();
            if (!hasFl) {
                for (RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                    if (ex.item.isFluid() && ex.count > 0) {
                        hasFl = true;
                        break;
                    }
                }
            }
            if (hasFl) count++;
        }
        return Math.max(1, count);
    }

    /**
     * FIFO 生产者-消费者台账中的单笔批次记录：除生产者阶段索引与剩余可用量外，
     * 额外记录匠魂熔融流体所属的物理冶炼炉控制器坐标 {@code smelteryOwner}（非冶炼炉物品为 {@code null}，FIX-018）。
     */
    private static final class LotEntry {
        final int producerStageIdx;
        int remaining;
        final BlockPos3 smelteryOwner;

        LotEntry(int producerStageIdx, int remaining, BlockPos3 smelteryOwner) {
            this.producerStageIdx = producerStageIdx;
            this.remaining = remaining;
            this.smelteryOwner = smelteryOwner;
        }
    }

    /**
     * 通过 FIFO 批次台账计算精确的“生产者-消费者”阶段依赖关系（{@code dependsOn}），
     * 使 {@link com.gtnhrts.production.execution.ProductionJob} 能够安全地让所有互不依赖的机器并行运转！
     */
    private static List<ProductionPlan.PlannedStage> buildPlannedStagesWithDependencies(
            List<RawStage> rawStages,
            Map<ItemKey, Integer> initialStock,
            int prependedCellStages,
            Map<BlockPos3, Map<ItemKey, Integer>> initialSmelteryFluidStocks,
            boolean strictPerSmelteryFluidStock) {
        Map<ItemKey, List<LotEntry>> lots = new LinkedHashMap<>();
        Map<ItemKey, Integer> toolProducer = new LinkedHashMap<>();
        // FIX-037：在 FIFO 生产者-消费者台账中同步追踪 t=0 初始库存离散容器与虚拟 fluid:<name> 的耦合镜像份额，
        // 确保前序固体工序占走初始单元后，后序流体工序能精确挂载到新建产液阶段（producerStageIdx >= 0）的 dependsOn 上！
        Map<ItemKey, Integer> initMirroredLots = FluidContainerStockMirrorPolicy.initMirroredContainerCounts(initialStock);
        for (Map.Entry<ItemKey, Integer> e : initialStock.entrySet()) {
            if (e.getValue() <= 0) continue;
            ItemKey k = e.getKey();
            if (k.isSmelteryFluid() && strictPerSmelteryFluidStock && initialSmelteryFluidStocks != null) {
                // 严格单炉隔离模式下，按各座物理冶炼炉控制器的真实初始炉缸存量分别登记带 smelteryOwner 归属的初始批次
                List<LotEntry> list = new ArrayList<>();
                for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> se : initialSmelteryFluidStocks.entrySet()) {
                    int amt = se.getValue() != null ? se.getValue().getOrDefault(k, 0) : 0;
                    if (amt > 0) {
                        list.add(new LotEntry(-1, amt, se.getKey()));
                    }
                }
                if (!list.isEmpty()) {
                    lots.put(k, list);
                    toolProducer.put(k, -1);
                }
                continue;
            }
            List<LotEntry> list = new ArrayList<>();
            list.add(new LotEntry(-1, e.getValue(), null));
            lots.put(k, list);
            toolProducer.put(k, -1);
        }
        // 后序遍历（post-order）生成的 rawStages 中，父阶段（如消耗初始库存 2x 氮单元的化反）排在子阶段（消耗 fluid:nitrogen 的前道化反）之后：
        // 预先将全计划净消耗自 t=0 初始库存的离散固体容器镜像流体从初始虚拟 fluid:<name> 批次（producerStageIdx == -1）中剥离，
        // 确保排在前面的子阶段不会误扣已被父阶段锁定的实体单元镜像流体而漏建对新建产气阶段的 dependsOn 边（FIX-037）！
        preDeductSolidDedicatedInitialMirrors(rawStages, lots, initMirroredLots);

        int ufcFinalStageIdx = prependedCellStages > 0 ? (prependedCellStages - 1) : -1;
        List<ProductionPlan.PlannedStage> stages = new ArrayList<>(rawStages.size());
        // 四个可在不同配方分支之间循环使用的桶位。-1 表示开工前就可用。
        java.util.ArrayDeque<Integer> freeBucketSlots = new java.util.ArrayDeque<>();
        for (int slot = 0; slot < BUCKETS_PER_WAVE; slot++) freeBucketSlots.addLast(-1);

        for (int i = 0; i < rawStages.size(); i++) {
            RawStage r = rawStages.get(i);
            Set<Integer> deps = new java.util.LinkedHashSet<>();

            // 1. 不消耗工具/催化剂的前置依赖
            for (ItemKey tool : r.requiredTools) {
                Integer prod = findToolProducer(toolProducer, tool);
                if (prod != null && prod >= 0 && prod < i) {
                    deps.add(prod);
                }
            }

            // 1b. 显式指定的生产者依赖（例如专为流体固化机拆分出的 <=1000L 精确小批量流体阶段）
            for (int explicitProd : r.explicitDeps) {
                if (explicitProd >= 0 && explicitProd < i) {
                    deps.add(explicitProd);
                }
            }

            // 2. 基于精确 plannerReservedInputs 的消耗物品与流体依赖（采用 FIFO 核算，优先扣减 explicitDeps 专属批次！）
            Map<ItemKey, Integer> reservationMap = (r.plannerReservedInputs != null && !r.plannerReservedInputs.isEmpty())
                    ? r.plannerReservedInputs : r.consumedInputs;
            for (Map.Entry<ItemKey, Integer> req : reservationMap.entrySet()) {
                int need = req.getValue();
                if (need <= 0) continue;
                ItemKey key = req.getKey();
                // 优先从显式拆分的专属批次生产者中扣减，避免动用大宗初始库存
                if (!r.explicitDeps.isEmpty()) {
                    for (Map.Entry<ItemKey, List<LotEntry>> lotEntry : lots.entrySet()) {
                        if (need <= 0) break;
                        if (!lotEntry.getKey().matches(key) && !key.matches(lotEntry.getKey())) continue;
                        for (LotEntry lot : lotEntry.getValue()) {
                            if (need <= 0) break;
                            if (lot.remaining <= 0 || !r.explicitDeps.contains(lot.producerStageIdx)) continue;
                            int take = Math.min(lot.remaining, need);
                            consumeLotWithInitialMirror(lots, initMirroredLots, lotEntry.getKey(), lot, take);
                            need -= take;
                            if (lot.producerStageIdx >= 0 && lot.producerStageIdx < i) {
                                deps.add(lot.producerStageIdx);
                            }
                        }
                    }
                }
                // FIX-018 & FIX-018b：优先从同一座匠魂冶炼炉控制器（linkedSmelteryPos == smeltery.pos）的存量或生产批次中扣减熔融金属，
                // 严防 #2 号炉误扣 #1 号炉的初始存量 {-1, amt} 而丢失对自身新建熔化/合金阶段的 dependsOn 依赖！
                BlockPos3 consumerSmeltery = key.isSmelteryFluid() ? resolveRawStageSmelteryPos(r) : null;
                if (consumerSmeltery != null) {
                    for (Map.Entry<ItemKey, List<LotEntry>> lotEntry : lots.entrySet()) {
                        if (need <= 0) break;
                        if (!lotEntry.getKey().matches(key) && !key.matches(lotEntry.getKey())) continue;
                        for (LotEntry lot : lotEntry.getValue()) {
                            if (need <= 0) break;
                            if (lot.remaining <= 0 || lot.producerStageIdx >= i) continue;
                            if (!consumerSmeltery.equals(lot.smelteryOwner)) continue;
                            int take = Math.min(lot.remaining, need);
                            consumeLotWithInitialMirror(lots, initMirroredLots, lotEntry.getKey(), lot, take);
                            need -= take;
                            if (lot.producerStageIdx >= 0 && lot.producerStageIdx < i) {
                                deps.add(lot.producerStageIdx);
                            }
                        }
                    }
                }
                for (Map.Entry<ItemKey, List<LotEntry>> lotEntry : lots.entrySet()) {
                    if (need <= 0) break;
                    if (!lotEntry.getKey().matches(key) && !key.matches(lotEntry.getKey())) continue;
                    for (LotEntry lot : lotEntry.getValue()) {
                        if (need <= 0) break;
                        if (lot.remaining <= 0) continue;
                        // 严禁跨不同物理冶炼炉扣减归属于其他炉缸的熔融金属批次
                        if (consumerSmeltery != null && lot.smelteryOwner != null
                                && !consumerSmeltery.equals(lot.smelteryOwner)) {
                            continue;
                        }
                        int take = Math.min(lot.remaining, need);
                        consumeLotWithInitialMirror(lots, initMirroredLots, lotEntry.getKey(), lot, take);
                        need -= take;
                        if (lot.producerStageIdx >= 0 && lot.producerStageIdx < i) {
                            deps.add(lot.producerStageIdx);
                        }
                    }
                }
            }

            // 3. 切勿因等待通用流体单元而阻塞产液阶段的【启动】——
            //    在合成通用流体单元的同时，机器可以立即并行开机并将产出的流体暂存在内部输出储罐中；
            //    只需在最终用单元收集流体时等待通用流体单元就绪即可！

            // 4. 将本阶段的主产物与额外副产物注册为可供下游阶段消费的库存批次（匠魂熔融金属同步绑定所属冶炼炉坐标）
            BlockPos3 outSmeltery = r.recipe.primaryOutput.isSmelteryFluid() ? resolveRawStageSmelteryPos(r) : null;
            lots.computeIfAbsent(r.recipe.primaryOutput, k -> new ArrayList<>())
                    .add(new LotEntry(i, Math.max(1, r.expectedOutputCount), outSmeltery));
            toolProducer.putIfAbsent(r.recipe.primaryOutput, i);
            for (RecipeStep.ItemAmount extra : r.recipe.extraOutputs) {
                if (extra.count > 0) {
                    int extraTotal = extra.count * Math.max(1, r.batches);
                    BlockPos3 extraSmeltery = extra.item.isSmelteryFluid() ? resolveRawStageSmelteryPos(r) : null;
                    lots.computeIfAbsent(extra.item, k -> new ArrayList<>())
                            .add(new LotEntry(i, extraTotal, extraSmeltery));
                    toolProducer.putIfAbsent(extra.item, i);
                }
            }

            // 就近调度可能先跑所有就绪的打水工序。凡是重用桶位的生产者，都要等释放该格的消费者完成。
            int addedBuckets = r.recipe.primaryOutput.isWaterOrConcreteBucket() ? r.expectedOutputCount : 0;
            for (RecipeStep.ItemAmount extra : r.recipe.extraOutputs) {
                if (extra.item.isWaterOrConcreteBucket()) addedBuckets += extra.count * r.batches;
            }
            for (Map.Entry<ItemKey, Integer> input : r.consumedInputs.entrySet()) {
                if (input.getKey().isWaterOrConcreteBucket()) addedBuckets -= input.getValue();
            }
            if (addedBuckets > 0) {
                for (int slot = 0; slot < addedBuckets && !freeBucketSlots.isEmpty(); slot++) {
                    int previousConsumer = freeBucketSlots.removeFirst();
                    if (previousConsumer >= 0) deps.add(previousConsumer);
                }
            } else {
                for (int slot = 0; slot < -addedBuckets && freeBucketSlots.size() < BUCKETS_PER_WAVE; slot++) {
                    freeBucketSlots.addLast(i);
                }
            }
            stages.add(new ProductionPlan.PlannedStage(
                    i, r.recipe, r.station, r.batches, r.expectedOutputCount,
                    r.consumedInputs, r.requiredTools, deps));
        }
        return stages;
    }

    /**
     * 扣减单笔 FIFO 批次余量，并在扣减 {@code producerStageIdx == -1}（{@code t=0} 初始库存）批次时，
     * 同步核销离散满流体容器与初始虚拟 {@code fluid:<name>} 批次之间的双向镜像份额（FIX-037）。
     */
    /**
     * 预先从 {@code producerStageIdx == -1} 的初始虚拟 {@code fluid:<name>} 批次中剥离全计划已被净消耗为固体物品的初始离散容器镜像毫桶数（FIX-037），
     * 消除后序遍历中父阶段晚于子阶段结算造成的初始镜像抢扣与 {@code dependsOn} 漏边。
     */
    private static void preDeductSolidDedicatedInitialMirrors(List<RawStage> rawStages,
                                                              Map<ItemKey, List<LotEntry>> lots,
                                                              Map<ItemKey, Integer> initMirroredLots) {
        if (rawStages == null || rawStages.isEmpty() || initMirroredLots == null || initMirroredLots.isEmpty()) {
            return;
        }
        for (Map.Entry<ItemKey, Integer> me : new ArrayList<>(initMirroredLots.entrySet())) {
            ItemKey ck = me.getKey();
            int mCnt = me.getValue() != null ? me.getValue() : 0;
            if (ck == null || mCnt <= 0) continue;
            long totalConsumed = 0L;
            long totalProduced = 0L;
            for (RawStage rs : rawStages) {
                Map<ItemKey, Integer> resMap = (rs.plannerReservedInputs != null && !rs.plannerReservedInputs.isEmpty())
                        ? rs.plannerReservedInputs : rs.consumedInputs;
                for (Map.Entry<ItemKey, Integer> req : resMap.entrySet()) {
                    ItemKey rk = req.getKey();
                    int rv = req.getValue() != null ? req.getValue() : 0;
                    if (rk != null && rv > 0 && !rk.isFluid() && !rk.isSmelteryFluid()
                            && (ck.matches(rk) || rk.matches(ck))) {
                        totalConsumed += rv;
                    }
                }
                ItemKey out = rs.recipe.primaryOutput;
                if (out != null && !out.isFluid() && !out.isSmelteryFluid()
                        && (ck.matches(out) || out.matches(ck))) {
                    totalProduced += Math.max(1, rs.expectedOutputCount);
                }
                for (RecipeStep.ItemAmount ex : rs.recipe.extraOutputs) {
                    if (ex != null && ex.item != null && ex.count > 0
                            && !ex.item.isFluid() && !ex.item.isSmelteryFluid()
                            && (ck.matches(ex.item) || ex.item.matches(ck))) {
                        totalProduced += (long) ex.count * (long) Math.max(1, rs.batches);
                    }
                }
            }
            long netInitialSolidUsed = Math.max(0L, totalConsumed - totalProduced);
            int dedicatedMirrored = (int) Math.min((long) mCnt, netInitialSolidUsed);
            if (dedicatedMirrored <= 0) continue;
            initMirroredLots.put(ck, mCnt - dedicatedMirrored);
            ItemKeyAdapter.ContainedFluidInfo info = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(ck);
            if (info == null || info.fluidName == null || info.fluidName.isEmpty()) continue;
            long fluidToDeduct = (long) dedicatedMirrored * (long) Math.max(1, info.amountMb);
            for (Map.Entry<ItemKey, List<LotEntry>> e : lots.entrySet()) {
                if (fluidToDeduct <= 0L) break;
                ItemKey fk = e.getKey();
                if (fk != null && fk.isFluid()
                        && info.fluidName.equals(ItemKeyAdapter.MatchLogic.normalizeFluidName(fk.getFluidName()))) {
                    for (LotEntry fl : e.getValue()) {
                        if (fluidToDeduct <= 0L) break;
                        if (fl.producerStageIdx == -1 && fl.remaining > 0) {
                            int d = (int) Math.min((long) fl.remaining, fluidToDeduct);
                            fl.remaining -= d;
                            fluidToDeduct -= (long) d;
                        }
                    }
                }
            }
        }
    }

    private static void consumeLotWithInitialMirror(Map<ItemKey, List<LotEntry>> lots,
                                                    Map<ItemKey, Integer> initMirroredLots,
                                                    ItemKey lotKey,
                                                    LotEntry lot,
                                                    int take) {
        if (lot == null || take <= 0) {
            return;
        }
        int prevRem = lot.remaining;
        lot.remaining = Math.max(0, prevRem - take);
        if (lot.producerStageIdx != -1 || lotKey == null || initMirroredLots == null || initMirroredLots.isEmpty()) {
            return;
        }
        if (lotKey.isFluid()) {
            String wantFluid = ItemKeyAdapter.MatchLogic.normalizeFluidName(lotKey.getFluidName());
            if (wantFluid == null || wantFluid.isEmpty()) {
                return;
            }
            int remainingInitFluid = 0;
            for (Map.Entry<ItemKey, List<LotEntry>> e : lots.entrySet()) {
                ItemKey fk = e.getKey();
                if (fk != null && fk.isFluid()
                        && wantFluid.equals(ItemKeyAdapter.MatchLogic.normalizeFluidName(fk.getFluidName()))) {
                    for (LotEntry le : e.getValue()) {
                        if (le.producerStageIdx == -1 && le.remaining > 0) {
                            remainingInitFluid += le.remaining;
                        }
                    }
                }
            }
            long totalMirroredMb = 0L;
            List<ItemKey> matchingContainers = null;
            for (Map.Entry<ItemKey, Integer> e : initMirroredLots.entrySet()) {
                ItemKey ck = e.getKey();
                int mCnt = e.getValue() != null ? e.getValue() : 0;
                if (ck == null || mCnt <= 0) continue;
                ItemKeyAdapter.ContainedFluidInfo info = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(ck);
                if (info != null && wantFluid.equals(info.fluidName)) {
                    totalMirroredMb += (long) mCnt * (long) Math.max(1, info.amountMb);
                    if (matchingContainers == null) matchingContainers = new ArrayList<>(4);
                    matchingContainers.add(ck);
                }
            }
            long excessMb = totalMirroredMb - (long) remainingInitFluid;
            if (excessMb <= 0L || matchingContainers == null) {
                return;
            }
            for (ItemKey ck : matchingContainers) {
                if (excessMb <= 0L) break;
                int mCnt = initMirroredLots.getOrDefault(ck, 0);
                if (mCnt <= 0) continue;
                ItemKeyAdapter.ContainedFluidInfo info = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(ck);
                int unitMb = info != null ? Math.max(1, info.amountMb) : 1000;
                int deduct = (int) Math.min((long) mCnt, (excessMb + (long) unitMb - 1L) / (long) unitMb);
                if (deduct > 0) {
                    initMirroredLots.put(ck, mCnt - deduct);
                    List<LotEntry> cLots = lots.get(ck);
                    if (cLots != null) {
                        int remDeduct = deduct;
                        for (LotEntry cl : cLots) {
                            if (remDeduct <= 0) break;
                            if (cl.producerStageIdx == -1 && cl.remaining > 0) {
                                int d = Math.min(cl.remaining, remDeduct);
                                cl.remaining -= d;
                                remDeduct -= d;
                            }
                        }
                    }
                    excessMb -= (long) deduct * (long) unitMb;
                }
            }
            return;
        }
        if (!lotKey.isSmelteryFluid()) {
            int mirroredBefore = initMirroredLots.getOrDefault(lotKey, 0);
            if (mirroredBefore <= 0 || mirroredBefore <= lot.remaining) {
                return;
            }
            int mirroredConsumed = mirroredBefore - lot.remaining;
            initMirroredLots.put(lotKey, lot.remaining);
            ItemKeyAdapter.ContainedFluidInfo info = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(lotKey);
            if (info == null || info.fluidName == null || info.fluidName.isEmpty()) {
                return;
            }
            long fluidToDeduct = (long) mirroredConsumed * (long) Math.max(1, info.amountMb);
            for (Map.Entry<ItemKey, List<LotEntry>> e : lots.entrySet()) {
                if (fluidToDeduct <= 0L) break;
                ItemKey fk = e.getKey();
                if (fk != null && fk.isFluid()
                        && info.fluidName.equals(ItemKeyAdapter.MatchLogic.normalizeFluidName(fk.getFluidName()))) {
                    for (LotEntry fl : e.getValue()) {
                        if (fluidToDeduct <= 0L) break;
                        if (fl.producerStageIdx == -1 && fl.remaining > 0) {
                            int d = (int) Math.min((long) fl.remaining, fluidToDeduct);
                            fl.remaining -= d;
                            fluidToDeduct -= (long) d;
                        }
                    }
                }
            }
        }
    }

    /** 解析原始阶段所归属的物理匠魂冶炼炉控制器坐标（熔化/炉内合金取站点自身坐标，浇铸台/浇铸盆取关联冶炼炉坐标）。 */
    private static BlockPos3 resolveRawStageSmelteryPos(RawStage r) {
        if (r == null || r.station == null || r.recipe == null) return null;
        RecipeStep.Kind k = r.recipe.kind;
        if (k == RecipeStep.Kind.TIC_CASTING_TABLE || k == RecipeStep.Kind.TIC_CASTING_BASIN) {
            return r.station.getLinkedSmelteryPos();
        }
        if (k == RecipeStep.Kind.TIC_SMELTERY_MELT || k == RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
            return r.station.pos;
        }
        return null;
    }

    private static final class MutableMergedStage {
        final int origId;
        final RecipeStep recipe;
        final WorldStation station;
        final boolean keepUnmerged;
        int batches;
        int expectedOutputCount;
        final Map<ItemKey, Integer> consumedInputs;
        final List<ItemKey> requiredTools;
        final Set<Integer> deps;
        boolean removed;

        MutableMergedStage(ProductionPlan.PlannedStage s, boolean keepUnmerged) {
            this.origId = s.stageIndex;
            this.recipe = s.recipe;
            this.station = s.station;
            this.keepUnmerged = keepUnmerged;
            this.batches = s.batches;
            this.expectedOutputCount = s.expectedOutputCount;
            this.consumedInputs = new LinkedHashMap<>(s.consumedInputs);
            this.requiredTools = new ArrayList<>(s.requiredTools);
            this.deps = new java.util.LinkedHashSet<>(s.dependsOn);
        }

        String mergeKey() {
            String stKey = station != null ? station.pos.toString() : "INV2X2";
            return recipe.recipeId + "@" + stKey;
        }
    }

    /**
     * 严格保持 DAG 拓扑结构的阶段合并（物料需求聚合）：
     * 将互不依赖分支上具有相同（配方, 工作站）的零散阶段合并为单次批量运行
     * （例如：8 个零散的锡板阶段 -> 1 次批量加工 132 个锡板；多个琥珀金锭阶段 -> 1 次批量加工 56 个），
     * 同时严格保证无环性、精确的生产者-消费者依赖、<=1000L 小批量流体隔离以及流体单元容量上限。
     */
    private static List<ProductionPlan.PlannedStage> consolidateStages(List<ProductionPlan.PlannedStage> initialStages,
                                                                       int protectedBootstrapCount,
                                                                       boolean[] keepUnmergedFlags,
                                                                       int[] remappedUfcIdxOut) {
        if (initialStages.size() <= 1) return initialStages;

        int n = initialStages.size();
        MutableMergedStage[] nodes = new MutableMergedStage[n];
        for (int i = 0; i < n; i++) {
            boolean keep = keepUnmergedFlags != null && i < keepUnmergedFlags.length && keepUnmergedFlags[i];
            nodes[i] = new MutableMergedStage(initialStages.get(i), keep);
        }

        // 单轮扫描内连续吸收所有互不依赖的同配方同站点阶段，避免每次仅合并一对就从头重启外层循环造成深层树 O(N^3) 卡顿
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < n; i++) {
                MutableMergedStage a = nodes[i];
                if (a.removed || a.keepUnmerged) continue;
                // 保持快速通道的通用流体单元前置引导阶段足够精简，以便第一时间产出可用单元！
                if (a.origId < protectedBootstrapCount) continue;
                String keyA = a.mergeKey();
                for (int j = i + 1; j < n; j++) {
                    MutableMergedStage b = nodes[j];
                    if (b.removed || b.keepUnmerged) continue;
                    if (b.origId < protectedBootstrapCount) continue;
                    if (!keyA.equals(b.mergeKey())) continue;
                    if (!withinConsolidatedCapacity(a, b)) continue;
                    // 合并 DAG 中不可比的两个节点（既无 a->b 路径也无 b->a 路径）在数学上严格保证不会引入环路！
                    if (dependsTransitively(nodes, b.origId, a.origId) || dependsTransitively(nodes, a.origId, b.origId)) {
                        continue;
                    }
                    // 将节点 b 吸收合并进节点 a
                    a.batches += b.batches;
                    a.expectedOutputCount += b.expectedOutputCount;
                    for (Map.Entry<ItemKey, Integer> e : b.consumedInputs.entrySet()) {
                        a.consumedInputs.merge(e.getKey(), e.getValue(), Integer::sum);
                    }
                    for (ItemKey t : b.requiredTools) {
                        if (!a.requiredTools.contains(t)) a.requiredTools.add(t);
                    }
                    a.deps.addAll(b.deps);
                    a.deps.remove(a.origId);
                    a.deps.remove(b.origId);
                    b.removed = true;
                    // 将所有下游对 b 的依赖引用重定向到 a
                    for (int k = 0; k < n; k++) {
                        if (!nodes[k].removed && nodes[k].deps.remove(b.origId)) {
                            if (k != a.origId) {
                                nodes[k].deps.add(a.origId);
                            }
                        }
                    }
                    changed = true;
                    // 不提前跳出外层循环，继续在本轮扫描中合并后续无依赖冲突的同类阶段以消除 O(N^3) 重启开销
                }
            }
        }

        // 对合并后存活的节点执行 Kahn 拓扑排序（保留原始优先级顺序）
        Map<Integer, Integer> inDegree = new LinkedHashMap<>();
        Map<Integer, List<Integer>> children = new LinkedHashMap<>();
        for (MutableMergedStage m : nodes) {
            if (m.removed) continue;
            inDegree.put(m.origId, m.deps.size());
            children.putIfAbsent(m.origId, new ArrayList<>());
        }
        for (MutableMergedStage m : nodes) {
            if (m.removed) continue;
            for (int dep : m.deps) {
                children.computeIfAbsent(dep, k -> new ArrayList<>()).add(m.origId);
            }
        }

        // 在存活的 DAG 节点上自底向上计算关键路径耗时，使慢速长链路
        // （例如电解水制氧、EBF 高炉烧炼、化学反应器）在拓扑执行序列中优先启动！
        Map<Integer, Long> cpTicks = new LinkedHashMap<>();
        List<Integer> survivingIds = new ArrayList<>(inDegree.keySet());
        // 先通过 Kahn 算法求得拓扑序，再逆序遍历计算精确的关键路径长度
        Map<Integer, Integer> tmpInDeg = new LinkedHashMap<>(inDegree);
        java.util.ArrayDeque<Integer> q = new java.util.ArrayDeque<>();
        for (Map.Entry<Integer, Integer> e : tmpInDeg.entrySet()) {
            if (e.getValue() == 0) q.add(e.getKey());
        }
        List<Integer> topoIds = new ArrayList<>(survivingIds.size());
        while (!q.isEmpty()) {
            int cur = q.poll();
            topoIds.add(cur);
            for (int child : children.getOrDefault(cur, Collections.emptyList())) {
                int nd = tmpInDeg.get(child) - 1;
                tmpInDeg.put(child, nd);
                if (nd == 0) q.add(child);
            }
        }
        for (int idx = topoIds.size() - 1; idx >= 0; idx--) {
            int id = topoIds.get(idx);
            MutableMergedStage m = nodes[id];
            long own = estimateMergedDurationTicks(m);
            long maxChild = 0L;
            for (int child : children.getOrDefault(id, Collections.emptyList())) {
                long c = cpTicks.getOrDefault(child, 0L);
                if (c > maxChild) maxChild = c;
            }
            cpTicks.put(id, own + maxChild);
        }

        // 带优先级的 Kahn 拓扑排序：
        // 1. 通用流体单元前置引导阶段最优先（origId < protectedBootstrapCount）
        // 2. 关键路径最长的阶段次优先（确保慢速的电解制氧 / EBF 高炉在 t=0 时刻立即点火！）
        // 3. 原始阶段顺序作为确定性平局决胜条件
        java.util.PriorityQueue<Integer> ready = new java.util.PriorityQueue<>((aId, bId) -> {
            boolean aBoot = aId < protectedBootstrapCount;
            boolean bBoot = bId < protectedBootstrapCount;
            if (aBoot != bBoot) return aBoot ? -1 : 1;
            long cpA = cpTicks.getOrDefault(aId, 0L);
            long cpB = cpTicks.getOrDefault(bId, 0L);
            int cmp = Long.compare(cpB, cpA);
            return cmp != 0 ? cmp : Integer.compare(aId, bId);
        });
        for (Map.Entry<Integer, Integer> e : inDegree.entrySet()) {
            if (e.getValue() == 0) ready.add(e.getKey());
        }

        List<MutableMergedStage> ordered = new ArrayList<>(inDegree.size());
        while (!ready.isEmpty()) {
            int id = ready.poll();
            ordered.add(nodes[id]);
            for (int child : children.getOrDefault(id, Collections.emptyList())) {
                int nextDeg = inDegree.get(child) - 1;
                inDegree.put(child, nextDeg);
                if (nextDeg == 0) ready.add(child);
            }
        }
        if (ordered.size() != inDegree.size()) {
            // 安全兜底：由无环性数学证明保证正常情况下绝不会触发
            return initialStages;
        }

        Map<Integer, Integer> newIndexMap = new LinkedHashMap<>();
        for (int idx = 0; idx < ordered.size(); idx++) {
            newIndexMap.put(ordered.get(idx).origId, idx);
        }
        if (remappedUfcIdxOut != null && remappedUfcIdxOut.length > 0 && remappedUfcIdxOut[0] >= 0) {
            Integer mapped = newIndexMap.get(remappedUfcIdxOut[0]);
            remappedUfcIdxOut[0] = mapped != null ? mapped : -1;
        }

        List<ProductionPlan.PlannedStage> result = new ArrayList<>(ordered.size());
        for (int idx = 0; idx < ordered.size(); idx++) {
            MutableMergedStage m = ordered.get(idx);
            Set<Integer> remappedDeps = new java.util.LinkedHashSet<>();
            for (int dep : m.deps) {
                Integer mapped = newIndexMap.get(dep);
                if (mapped != null && mapped < idx) {
                    remappedDeps.add(mapped);
                }
            }
            result.add(new ProductionPlan.PlannedStage(
                    idx, m.recipe, m.station, m.batches, m.expectedOutputCount,
                    m.consumedInputs, m.requiredTools, remappedDeps));
        }
        return result;
    }

    /**
     * 将大批量慢速机器/熔炉阶段分片到多台完全对等的同级工作站（同类型、同电压等级、同配方表、同超净间/炉温），
     * 使 {@link com.gtnhrts.production.execution.ProductionJob} 能够让全部 N 台熔炉/机器并行运转，获得 N 倍吞吐量。
     */
    private static List<ProductionPlan.PlannedStage> splitSlowStagesAcrossParallelStations(
            List<ProductionPlan.PlannedStage> stages,
            List<WorldStation> availableStations,
            int[] remappedUfcIdxOut) {
        if (stages == null || stages.isEmpty() || availableStations == null || availableStations.size() < 2) {
            return stages;
        }
        List<ProductionPlan.PlannedStage> out = new ArrayList<>(stages.size());
        Map<Integer, List<Integer>> oldToNew = new LinkedHashMap<>();

        for (ProductionPlan.PlannedStage st : stages) {
            Set<Integer> mappedDeps = new java.util.LinkedHashSet<>();
            for (int dep : st.dependsOn) {
                List<Integer> subs = oldToNew.get(dep);
                if (subs != null) mappedDeps.addAll(subs);
            }

            List<WorldStation> peers = findParallelPeerStations(st, availableStations);
            int k = Math.min(peers.size(), st.batches);
            boolean fluidPrimary = st.recipe.primaryOutput.isFluid();
            boolean evenlyOut = st.batches > 0 && (st.expectedOutputCount % st.batches == 0);
            if (fluidPrimary && evenlyOut && k >= 2) {
                int outPerBatchCheck = st.expectedOutputCount / st.batches;
                int maxFluidShards = Math.min(k, st.expectedOutputCount / 1000);
                while (maxFluidShards >= 2 && (st.batches / maxFluidShards) * outPerBatchCheck < 1000) {
                    maxFluidShards--;
                }
                k = maxFluidShards;
            }
            boolean canSplit = k >= 2
                    && st.station != null
                    && st.batches >= 2
                    && (!fluidPrimary || st.expectedOutputCount >= 2000)
                    && !hasAnyFluidConsumed(st.consumedInputs)
                    && estimateStageDurationTicks(st) >= 400L
                    && isEvenlyDivisibleByBatches(st.consumedInputs, st.batches)
                    && evenlyOut;

            if (!canSplit) {
                int newIdx = out.size();
                out.add(new ProductionPlan.PlannedStage(
                        newIdx, st.recipe, st.station, st.batches, st.expectedOutputCount,
                        st.consumedInputs, st.requiredTools, mappedDeps));
                oldToNew.put(st.stageIndex, Collections.singletonList(newIdx));
                continue;
            }

            int outPerBatch = st.expectedOutputCount / st.batches;
            int[] batchAlloc = allocateSpeedWeightedBatches(peers, k, st.batches);
            List<Integer> siblingIndices = new ArrayList<>(k);
            for (int p = 0; p < k; p++) {
                int subBatches = batchAlloc[p];
                if (subBatches <= 0) continue;
                Map<ItemKey, Integer> subConsumed = new LinkedHashMap<>();
                for (Map.Entry<ItemKey, Integer> e : st.consumedInputs.entrySet()) {
                    int perBatch = e.getValue() / st.batches;
                    if (perBatch > 0) {
                        subConsumed.put(e.getKey(), perBatch * subBatches);
                    }
                }
                int newIdx = out.size();
                out.add(new ProductionPlan.PlannedStage(
                        newIdx, st.recipe, peers.get(p), subBatches, outPerBatch * subBatches,
                        subConsumed, st.requiredTools, mappedDeps));
                siblingIndices.add(newIdx);
            }
            oldToNew.put(st.stageIndex, siblingIndices);
        }

        if (remappedUfcIdxOut != null && remappedUfcIdxOut.length > 0 && remappedUfcIdxOut[0] >= 0) {
            List<Integer> mapped = oldToNew.get(remappedUfcIdxOut[0]);
            remappedUfcIdxOut[0] = (mapped != null && !mapped.isEmpty()) ? mapped.get(mapped.size() - 1) : -1;
        }
        return out;
    }

    /** 当同级最高等级机器达到该数量阈值时，彻底淘汰停用旧的低等级机器。 */
    public static final int ENOUGH_TOP_TIER_PEERS = 4;

    private static int peerRelativeSpeedWeight(WorldStation s, int minTier, int minRank) {
        if (s == null) return 1;
        int rank = s.getMachineSpeedRank();
        if (rank >= 100) return 8;
        if (s.tier > minTier) {
            return 1 << Math.min(4, s.tier - minTier);
        }
        if (rank >= 15 && minRank <= 10) return 2; // 高压蒸汽机器速度 = 2 倍青铜蒸汽机器
        return 1;
    }

    private static int[] allocateSpeedWeightedBatches(List<WorldStation> peers, int k, int totalBatches) {
        int[] alloc = new int[k];
        int minTier = Integer.MAX_VALUE;
        int minRank = Integer.MAX_VALUE;
        for (int i = 0; i < k; i++) {
            WorldStation s = peers.get(i);
            if (s.tier < minTier) minTier = s.tier;
            if (s.getMachineSpeedRank() < minRank) minRank = s.getMachineSpeedRank();
        }
        int[] weights = new int[k];
        int weightSum = 0;
        for (int i = 0; i < k; i++) {
            weights[i] = peerRelativeSpeedWeight(peers.get(i), minTier, minRank);
            weightSum += weights[i];
        }
        int assigned = 0;
        for (int i = 0; i < k; i++) {
            // 当 totalBatches >= k 时，按速度权重分配并确保每台参与分片的同级机器至少分到 1 个批次
            int share = (int) Math.floor((double) totalBatches * weights[i] / Math.max(1, weightSum));
            if (share < 1 && totalBatches >= k) share = 1;
            alloc[i] = share;
            assigned += share;
        }
        // 修正取整误差增量（优先分配给下标靠前的高等级同级机器！）
        while (assigned > totalBatches) {
            boolean reduced = false;
            for (int i = k - 1; i >= 0 && assigned > totalBatches; i--) {
                if (alloc[i] > 1) {
                    alloc[i]--;
                    assigned--;
                    reduced = true;
                }
            }
            if (!reduced) {
                for (int i = k - 1; i >= 0 && assigned > totalBatches; i--) {
                    if (alloc[i] > 0) {
                        alloc[i]--;
                        assigned--;
                    }
                }
            }
        }
        int idx = 0;
        while (assigned < totalBatches) {
            alloc[idx % k]++;
            assigned++;
            idx++;
        }
        return alloc;
    }

    private static List<WorldStation> findParallelPeerStations(ProductionPlan.PlannedStage st,
                                                               List<WorldStation> availableStations) {
        if (st == null || st.station == null || st.recipe == null) return Collections.emptyList();
        RecipeStep.Kind kind = st.recipe.kind;
        if (kind != RecipeStep.Kind.SMELTING && kind != RecipeStep.Kind.GT_MACHINE) {
            return Collections.emptyList();
        }
        long estDurationTicks = estimateStageDurationTicks(st);
        int targetRank = st.station.getMachineSpeedRank();
        int fluidInCount = PlannerState.countDistinctFluidInputs(st.recipe);
        int fluidOutCount = PlannerState.countDistinctFluidOutputs(st.recipe);
        int stageSolidIn = countDistinctSolidKeys(st.consumedInputs);
        if (stageSolidIn > 0 && InGameRecipeSource.CokeOvenBucketPolicy.hasAppendedInventoryOnlyEmptyContainer(st.recipe.recipeId)) {
            stageSolidIn--;
        }
        int itemInCount = Math.max(PlannerState.countDistinctItemInputs(st.recipe), stageSolidIn + st.requiredTools.size());
        int itemOutCount = PlannerState.countDistinctItemOutputs(st.recipe);
        boolean primaryIsFluid = st.recipe.primaryOutput != null && st.recipe.primaryOutput.isFluid();

        List<WorldStation> topPeers = new ArrayList<>();
        topPeers.add(st.station);
        List<WorldStation> lowerAssistPeers = new ArrayList<>();

        for (WorldStation cand : availableStations) {
            if (cand == null || cand.pos.equals(st.station.pos)) continue;
            if (!StationSelectionPolicy.shouldIncludeParallelPeer(st.station.pos, cand.pos, estDurationTicks)) {
                continue;
            }
            if (!cand.supportsMachine(st.recipe.machineId, st.recipe.minTier, st.recipe.requiredHeat, st.recipe.requiresCleanroom)) {
                continue;
            }
            if (!cand.supportsCircuit(st.recipe.requiredCircuit)) continue;
            // FIX-042：强制并行协同机器通过统一的物理输入槽、副产物输出槽位（primaryOutputSlotIndex < getItemOutputSlots）与流体储罐容量校验，
            // 严禁将黄石榴石/荧石等副产物研磨阶段分片到单输出槽 LV/MV 研磨机或蒸汽研磨机多方块！
            if (!cand.supportsPhysicalCapacity(fluidInCount, fluidOutCount, itemInCount, itemOutCount,
                    st.recipe.requiredCircuit, primaryIsFluid, st.recipe.primaryOutputSlotIndex)) {
                continue;
            }
            if (st.recipe.requiredHeat > 0 && cand.heatCapacity < st.station.heatCapacity) continue;

            int candRank = cand.getMachineSpeedRank();
            if (cand.type == st.station.type && cand.tier == st.station.tier && candRank == targetRank) {
                topPeers.add(cand);
            } else if (candRank >= 10 && candRank < targetRank
                    && (cand.type == StationType.GT_SINGLEBLOCK || cand.type == StationType.GT_MULTIBLOCK)) {
                // 在电压升级过渡期允许低等级蒸汽/电力机器协助分担（但跳过已淘汰的原版熔炉 rank=1！）
                lowerAssistPeers.add(cand);
            }
        }

        if (topPeers.size() > 2) {
            topPeers.subList(1, topPeers.size())
                    .sort(Comparator.comparingDouble(s -> s.pos.distSq(st.station.pos)));
        }

        // 优先级原则：始终优先启用最高等级的机器。
        // 一旦高等级机器数量充足（>= 4 台同级机、或是 rank>=100 的 8 倍速多方块、或顶级机器已能覆盖全部批次），
        // 立即彻底停用旧的低等级机器；而在升级过渡期（例如 1 台 MV + 8 台 LV），则让它们并行协作！
        List<WorldStation> result = new ArrayList<>(Math.min(32, topPeers.size() + lowerAssistPeers.size()));
        for (WorldStation tp : topPeers) {
            result.add(tp);
            if (result.size() >= 32) return result;
        }
        boolean enoughTopTier = topPeers.size() >= ENOUGH_TOP_TIER_PEERS
                || targetRank >= 100
                || topPeers.size() >= st.batches;
        if (!enoughTopTier && !lowerAssistPeers.isEmpty()) {
            lowerAssistPeers.sort(Comparator.comparingInt(WorldStation::getMachineSpeedRank).reversed()
                    .thenComparingInt(s -> -s.tier)
                    .thenComparingDouble(s -> s.pos.distSq(st.station.pos)));
            for (WorldStation lp : lowerAssistPeers) {
                result.add(lp);
                if (result.size() >= 32) break;
            }
        }
        return result;
    }

    private static boolean hasAnyFluidConsumed(Map<ItemKey, Integer> consumed) {
        for (ItemKey k : consumed.keySet()) {
            if (k.isFluid() || k.isSmelteryFluid()) return true;
        }
        return false;
    }

    private static boolean isEvenlyDivisibleByBatches(Map<ItemKey, Integer> consumed, int batches) {
        if (batches <= 0) return false;
        for (int v : consumed.values()) {
            if (v % batches != 0) return false;
        }
        return true;
    }

    private static long estimateStageDurationTicks(ProductionPlan.PlannedStage st) {
        if (st == null || st.recipe == null) return 1L;
        int base = Math.max(1, st.recipe.durationTicks);
        int stationTier = st.station != null ? st.station.tier : st.recipe.minTier;
        int overclocks = Math.max(0, stationTier - Math.max(1, st.recipe.minTier));
        int divisor = 1 << Math.min(4, overclocks);
        int perBatch = Math.max(1, base / divisor);
        return (long) perBatch * Math.max(1, st.batches);
    }

    private static long estimateMergedDurationTicks(MutableMergedStage m) {
        if (m == null || m.recipe == null) return 1L;
        int base = Math.max(1, m.recipe.durationTicks);
        int stationTier = m.station != null ? m.station.tier : m.recipe.minTier;
        int overclocks = Math.max(0, stationTier - Math.max(1, m.recipe.minTier));
        int divisor = 1 << Math.min(4, overclocks);
        int perBatch = Math.max(1, base / divisor);
        return (long) perBatch * Math.max(1, m.batches);
    }

    /** 手工合成每趟最多带每种普通材料一组。不可堆叠的桶由专用分波规则处理。 */
    static int handCraftWaveBatches(RecipeStep recipe) {
        if (!recipe.isCraftingRecipe()) return Integer.MAX_VALUE;
        Map<ItemKey, Integer> perBatch = new LinkedHashMap<>();
        for (IngredientSpec input : recipe.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit || input.alternatives.isEmpty()) continue;
            ItemKey key = input.alternatives.get(0);
            if (!key.isFluid() && !key.isSmelteryFluid() && estimateMaxStackSize(key) > 1)
                perBatch.merge(key, Math.max(1, input.count), Integer::sum);
        }
        int limit = Integer.MAX_VALUE;
        for (Map.Entry<ItemKey, Integer> entry : perBatch.entrySet()) {
            limit = Math.min(limit, Math.max(1, estimateMaxStackSize(entry.getKey()) / entry.getValue()));
        }
        return limit;
    }

    private static boolean withinConsolidatedCapacity(MutableMergedStage a, MutableMergedStage b) {
        int mergedBatches = a.batches + b.batches;
        if ((long) bucketSlotsPerBatch(a.recipe) * mergedBatches > BUCKETS_PER_WAVE) return false;
        if (mergedBatches > handCraftWaveBatches(a.recipe)) return false;
        int mergedOut = a.expectedOutputCount + b.expectedOutputCount;
        // 流体产出总量必须控制在 MAX_FLUID_CHUNK_MB 以内，防止可复用的通用流体单元溢出
        if (a.recipe.primaryOutput.isFluid() || a.recipe.primaryOutput.isSmelteryFluid()) {
            if (mergedOut > MAX_FLUID_CHUNK_MB) return false;
        } else {
            if (mergedOut > MAX_SOLID_CONSOLIDATED_ITEMS) return false;
            if (mergedOut > (long) MAX_INVENTORY_SLOTS_PER_STAGE * estimateMaxStackSize(a.recipe.primaryOutput)) {
                return false;
            }
        }
        for (RecipeStep.ItemAmount extra : a.recipe.extraOutputs) {
            if ((extra.item.isFluid() || extra.item.isSmelteryFluid())
                    && (long) extra.count * mergedBatches > MAX_FLUID_CHUNK_MB) {
                return false;
            }
        }
        // 检查消耗输入上限（同时校验流体储罐/单元上限、固体 4 组携带上限、单方块物理输入槽上限以及背包真实槽位占用！）
        Set<ItemKey> allKeys = new HashSet<>(a.consumedInputs.keySet());
        allKeys.addAll(b.consumedInputs.keySet());
        int totalSolidSlots = a.requiredTools.size();
        int mergedDistinctSolidTypes = a.requiredTools.size();
        for (ItemKey k : allKeys) {
            int sum = a.consumedInputs.getOrDefault(k, 0) + b.consumedInputs.getOrDefault(k, 0);
            if (k.isFluid() || k.isSmelteryFluid()) {
                if (sum > MAX_FLUID_CHUNK_MB) return false;
            } else {
                mergedDistinctSolidTypes++;
                if (sum > MAX_SOLID_CONSOLIDATED_ITEMS) return false;
                int maxStack = Math.max(1, estimateMaxStackSize(k));
                totalSolidSlots += Math.max(1, (sum + maxStack - 1) / maxStack);
            }
        }
        // FIX-039：禁止将使用不同矿辞变体的两个同配方阶段合并成超出单方块机器物理输入槽数（如 6 槽电路组装机）的超载阶段
        if (a.station != null && a.station.type == StationType.GT_SINGLEBLOCK) {
            int slotCap = Math.max(1, a.station.getItemInputSlots());
            int distinctA = a.requiredTools.size() + countDistinctSolidKeys(a.consumedInputs);
            int distinctB = b.requiredTools.size() + countDistinctSolidKeys(b.consumedInputs);
            if (mergedDistinctSolidTypes > slotCap && distinctA <= slotCap && distinctB <= slotCap) {
                return false;
            }
        }
        if (totalSolidSlots > MAX_INVENTORY_SLOTS_PER_STAGE) {
            return false;
        }
        return true;
    }

    /** 统计映射表中数值大于 0 的非流体实体物品键种类数（FIX-039）。 */
    private static int countDistinctSolidKeys(Map<ItemKey, Integer> map) {
        if (map == null || map.isEmpty()) return 0;
        int cnt = 0;
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            ItemKey k = e.getKey();
            if (k != null && e.getValue() != null && e.getValue() > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                cnt++;
            }
        }
        return cnt;
    }

    private static boolean dependsTransitively(MutableMergedStage[] nodes, int startId, int targetId) {
        if (startId == targetId) return true;
        boolean[] visited = new boolean[nodes.length];
        java.util.ArrayDeque<Integer> stack = new java.util.ArrayDeque<>();
        stack.push(startId);
        visited[startId] = true;
        while (!stack.isEmpty()) {
            int cur = stack.pop();
            for (int dep : nodes[cur].deps) {
                if (dep == targetId) return true;
                if (dep >= 0 && dep < nodes.length && !nodes[dep].removed && !visited[dep]) {
                    visited[dep] = true;
                    stack.push(dep);
                }
            }
        }
        return false;
    }

    private static Integer findToolProducer(Map<ItemKey, Integer> toolProducer, ItemKey tool) {
        Integer exact = toolProducer.get(tool);
        if (exact != null) return exact;
        for (Map.Entry<ItemKey, Integer> e : toolProducer.entrySet()) {
            if (e.getKey().matches(tool) || tool.matches(e.getKey())) {
                return e.getValue();
            }
        }
        return null;
    }

    /**
     * 统计计划中单个阶段产出流体（含超出单方块 16,000 mB 储罐容量的流体副产物）所需的峰值流体单元数（下限为 1，FIX-028）。
     */
    private static int maxFluidOutputCells(List<RawStage> stages) {
        int max = 1;
        for (RawStage s : stages) {
            if (s.recipe.primaryOutput.isFluid()) {
                int cells = (s.expectedOutputCount + 999) / 1000;
                if (cells > max) max = cells;
            } else {
                long byMb = 0L;
                for (RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                    if (ex.item.isFluid() && ex.count > 0) {
                        byMb += (long) ex.count * Math.max(1, s.batches);
                    }
                }
                if (byMb > 16000L) {
                    int cells = (int) Math.min(320L, (byMb + 999L) / 1000L);
                    if (cells > max) max = cells;
                }
            }
        }
        return max;
    }

    /** 检查可用工作站列表中是否存在指定类型的站点（例如流体垃圾桶 {@link StationType#FLUID_TRASH}）。 */
    private static boolean hasStationOfType(List<WorldStation> stations, StationType type) {
        if (stations == null || type == null) return false;
        for (WorldStation ws : stations) {
            if (ws != null && ws.type == type) return true;
        }
        return false;
    }

    /**
     * 累计所有非多方块单机阶段在基地无流体垃圾桶时为排空超容流体/副产物流体所需的空流体单元总数（上限 320，FIX-029）。
     */
    private static int computeTotalSingleblockNonTrashDrainCells(List<RawStage> stages) {
        int totalCells = 0;
        for (RawStage s : stages) {
            if (s.station != null && s.station.type == StationType.GT_MULTIBLOCK) {
                continue;
            }
            if (s.recipe.primaryOutput.isFluid()) {
                if (s.expectedOutputCount > 16000) {
                    totalCells += FluidCellBootstrapPolicy.computeSingleblockStageDrainCells(
                            s.expectedOutputCount, 16000, true);
                }
            } else {
                long byMb = 0L;
                for (RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                    if (ex.item.isFluid() && ex.count > 0) {
                        byMb += (long) ex.count * Math.max(1, s.batches);
                    }
                }
                totalCells += FluidCellBootstrapPolicy.computeSingleblockStageDrainCells(byMb, 16000, false);
            }
        }
        return Math.min(320, totalCells);
    }

    /**
     * 统计计划中非 {@code 1000L} 整数倍流体工序的峰值单元数、工序数，以及在无流体垃圾桶时会被单方块机器抽空并占用 UFC 的
     * {@code <= 16,000L} 副产物流体单元数（如 {@code 7000L fluorine} 先占走 7 个 UFC 后导致下游 {@code 576L molten.glass} 断单元）。
     */
    private static int[] inspectNonThousandAndSubCapByproductCells(List<RawStage> stages) {
        int maxNonThousandCells = 0;
        int nonThousandStages = 0;
        int subCapByproductCells = 0;
        for (RawStage s : stages) {
            boolean stageNonThousand = false;
            int stageCells = 0;
            if (s.recipe.hasFluidInputs()) {
                for (IngredientSpec in : s.recipe.inputs) {
                    if (!in.alternatives.isEmpty() && in.alternatives.get(0).isFluid() && (in.count % 1000 != 0)) {
                        stageNonThousand = true;
                        stageCells = Math.max(stageCells, (in.count * Math.max(1, s.batches) + 999) / 1000);
                    }
                }
            }
            if (s.recipe.primaryOutput.isFluid()) {
                if (s.recipe.primaryOutputCount % 1000 != 0 || s.expectedOutputCount % 1000 != 0) {
                    stageNonThousand = true;
                    stageCells = Math.max(stageCells, (s.expectedOutputCount + 999) / 1000);
                }
            } else if (s.station == null || s.station.type != StationType.GT_MULTIBLOCK) {
                long byMb = 0L;
                for (RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                    if (ex.item.isFluid() && ex.count > 0) {
                        byMb += (long) ex.count * Math.max(1, s.batches);
                        if (ex.count % 1000 != 0) {
                            stageNonThousand = true;
                        }
                    }
                }
                if (byMb > 0L && byMb <= 16000L) {
                    subCapByproductCells += (int) ((byMb + 999L) / 1000L);
                }
            }
            if (stageNonThousand) {
                nonThousandStages++;
                maxNonThousandCells = Math.max(maxNonThousandCells, Math.max(1, stageCells));
            }
        }
        return new int[]{maxNonThousandCells, nonThousandStages, Math.min(192, subCapByproductCells)};
    }

    /**
     * 判断计划中全部流体输入与流体产出是否均为 1000 mB 的整数倍且存在超 16,000 mB 的溢流排液，
     * 以决定普通 IC2 空单元（{@code IC2:itemCellEmpty}）能否安全参与排液单元库存抵扣（FIX-030）。
     */
    private static boolean areOverflowOutputFluidsThousandMultiple(List<RawStage> stages) {
        boolean sawOverflow = false;
        for (RawStage s : stages) {
            if (s.recipe.hasFluidInputs()) {
                for (IngredientSpec in : s.recipe.inputs) {
                    if (!in.alternatives.isEmpty() && in.alternatives.get(0).isFluid() && (in.count % 1000 != 0)) {
                        return false;
                    }
                }
            }
            if (s.recipe.primaryOutput.isFluid()) {
                if (s.recipe.primaryOutputCount % 1000 != 0) return false;
                if (s.expectedOutputCount > 16000) sawOverflow = true;
            }
            for (RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                if (ex.item.isFluid() && ex.count > 0) {
                    if (ex.count % 1000 != 0) return false;
                    if ((long) ex.count * Math.max(1, s.batches) > 16000L) sawOverflow = true;
                }
            }
        }
        return sawOverflow;
    }

    /**
     * 统计库存中的空流体单元数量；当 {@code includeStandardEmptyCells == true} 时同步计入普通空单元 {@code IC2:itemCellEmpty}。
     */
    private static int countEmptyCellsInStock(Map<ItemKey, Integer> stock, ItemKey cellKey, boolean includeStandardEmptyCells) {
        ItemKey stdCell = includeStandardEmptyCells ? ItemKey.of("IC2:itemCellEmpty", 0, "Empty Cell") : null;
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getValue() <= 0) continue;
            ItemKey k = e.getKey();
            if (k.matches(cellKey) || (stdCell != null && !stdCell.matches(cellKey) && k.matches(stdCell))) {
                sum += e.getValue();
            }
        }
        return sum;
    }

    private static Map<ItemKey, Integer> copyPositiveStock(Map<ItemKey, Integer> initialStock) {
        Map<ItemKey, Integer> copy = new LinkedHashMap<>();
        if (initialStock != null) {
            for (Map.Entry<ItemKey, Integer> e : initialStock.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    copy.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            }
        }
        return copy;
    }

    private static final class RawStage {
        final RecipeStep recipe;
        final WorldStation station;
        final int batches;
        final int expectedOutputCount;
        final Map<ItemKey, Integer> consumedInputs;
        final Map<ItemKey, Integer> plannerReservedInputs;
        final List<ItemKey> requiredTools;
        final Set<Integer> explicitDeps;
        boolean keepUnmerged;

        RawStage(RecipeStep recipe, WorldStation station, int batches, int expectedOutputCount,
                 Map<ItemKey, Integer> consumedInputs, Map<ItemKey, Integer> plannerReservedInputs,
                 List<ItemKey> requiredTools, Set<Integer> explicitDeps) {
            this.recipe = recipe;
            this.station = station;
            this.batches = batches;
            this.expectedOutputCount = expectedOutputCount;
            this.consumedInputs = consumedInputs;
            this.plannerReservedInputs = plannerReservedInputs;
            this.requiredTools = requiredTools;
            this.explicitDeps = explicitDeps != null ? explicitDeps : Collections.emptySet();
        }
    }

    private static final class PlannerState {
        private final QuestRecipeHints questHints = QuestRecipeHints.current();
        /** 规划启动时刻（t=0）的只读初始库存快照，用于前置 UFC 隔离在途盈余与固化器绕路判定。 */
        final Map<ItemKey, Integer> initialStock;
        final Map<ItemKey, Integer> stock;
        /** 记录当前 stock 中仍与虚拟 fluid:<name> 共享镜像额度的 t=0 离散固定容量流体容器数量（FIX-037）。 */
        final Map<ItemKey, Integer> mirroredContainers;
        final Map<ItemKey, Integer> baseUsed;
        final List<WorldStation> stations;
        final IRecipeSource recipeSource;
        final DisabledRecipes disabled;
        final Map<String, String> pinnedRecipes;
        final ReachabilityMap reachability;
        final BlockPos3 origin;
        final List<RawStage> stages;
        final Set<ItemKey> reservedTools = new HashSet<>();
        final Set<String> uncraftableMemo = new HashSet<>();
        /** 按物理冶炼炉控制器坐标隔离的初始与实时炉缸熔融流体库存（FIX-018）。 */
        final Map<BlockPos3, Map<ItemKey, Integer>> initialSmelteryFluidStocks = new LinkedHashMap<>();
        final Map<BlockPos3, Map<ItemKey, Integer>> smelteryFluidStocks = new LinkedHashMap<>();
        final boolean strictPerSmelteryFluidStock;
        /** 当前递归子树强绑定锁定的目标冶炼炉控制器坐标及其允许产出的目标合金流体名。 */
        BlockPos3 activeSmelteryLock = null;
        String activeAllowedSmelteryAlloy = null;
        /** 当外部 ReachabilityMap 未附带全局固有波次时按需惰性构建的局部固有正向波次缓存（FIX-023）。 */
        boolean localIntrinsicInitialized = false;
        Map<String, Integer> localIntrinsicExact = Collections.emptyMap();
        Map<String, Integer> localIntrinsicWild = Collections.emptyMap();
        long deadlineMs;
        int maxDepth = MAX_DEPTH;
        java.util.function.BooleanSupplier cancelled = () -> false;
        final Map<ItemKey, List<RecipeStep>> recipesByTarget = new java.util.HashMap<>();
        final Map<RecipeStep, WorldStation> staticStationChoices = new java.util.IdentityHashMap<>();

        private List<RecipeStep> recipesFor(ItemKey item) {
            checkCancelled();
            return recipesByTarget.computeIfAbsent(item, key -> disabled.enabled(recipeSource.findRecipesProducing(key)));
        }

        private void checkCancelled() {
            if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException();
        }
        int searchNodes;
        /** 当前子分支被分配的局部节点上限，以及是否发生过预算截断的标记（防止截断误写入 uncraftableMemo）。 */
        int activeBranchNodeLimit = MAX_SEARCH_NODES;
        boolean sawBudgetAbort = false;
        /** 缺料诊断树的节点计数、环路探测计数、起始纳秒时间戳与诊断库存流体镜像账本（FIX-027 / FIX-037）。 */
        int diagNodes = 0;
        int diagCycleOps = 0;
        long diagStartNs = 0L;
        Map<ItemKey, Integer> diagMirroredContainers = new LinkedHashMap<>();
        int deepestFailureDepth = -1;
        ProductionPlan.MissingRequirement deepestFailure;
        List<ProductionPlan.MissingRequirement> bestMissing = new ArrayList<>();

        PlannerState(Map<ItemKey, Integer> initialStock, List<WorldStation> stations,
                     IRecipeSource recipeSource, Map<String, String> pinnedRecipes,
                     ReachabilityMap reachability, BlockPos3 origin) {
            // 固化 t=0 只读初始库存快照，防止后续生产盈余混淆初始可用库存核算
            this.initialStock = initialStock == null
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(initialStock));
            this.stock = new LinkedHashMap<>(this.initialStock);
            this.mirroredContainers = FluidContainerStockMirrorPolicy.initMirroredContainerCounts(this.stock);
            this.baseUsed = new LinkedHashMap<>();
            this.stations = stations == null ? Collections.emptyList() : stations;
            this.recipeSource = recipeSource;
            this.disabled = recipeSource.disabledRecipes();
            this.pinnedRecipes = pinnedRecipes == null ? Collections.emptyMap() : disabled.activePins(pinnedRecipes);
            this.reachability = reachability;
            this.origin = origin;
            this.stages = new ArrayList<>();
            this.deadlineMs = System.currentTimeMillis() + MAX_SEARCH_TIME_MS;

            // FIX-018：构建按物理匠魂冶炼炉控制器隔离的炉缸流体台账：
            // 1) 若任一冶炼炉站点已携带精确炉缸流体快照，则启用严格单炉隔离并用各在线炉缸实有流体之和校准全局熔融流体库存；
            // 2) 若仅有唯一一座冶炼炉且无独立快照，则将全局熔融流体全部归入该炉缸；否则回退为非严格共享模式
            List<WorldStation> smelteries = new ArrayList<>();
            boolean anyExplicitTankSnapshot = false;
            for (WorldStation st : this.stations) {
                if (st != null && st.type == StationType.TIC_SMELTERY) {
                    smelteries.add(st);
                    if (st.isSmelteryFluidInventoryKnown()) {
                        anyExplicitTankSnapshot = true;
                    }
                }
            }
            if (anyExplicitTankSnapshot) {
                this.strictPerSmelteryFluidStock = true;
                Map<ItemKey, Integer> activeSmelteryTotals = new LinkedHashMap<>();
                for (WorldStation st : smelteries) {
                    Map<ItemKey, Integer> tank = new LinkedHashMap<>(st.getSmelteryFluids());
                    this.smelteryFluidStocks.put(st.pos, tank);
                    this.initialSmelteryFluidStocks.put(st.pos, Collections.unmodifiableMap(new LinkedHashMap<>(tank)));
                    for (Map.Entry<ItemKey, Integer> fe : tank.entrySet()) {
                        if (fe.getValue() != null && fe.getValue() > 0) {
                            activeSmelteryTotals.merge(fe.getKey(), fe.getValue(), Integer::sum);
                        }
                    }
                }
                this.stock.entrySet().removeIf(e -> e.getKey() != null && e.getKey().isSmelteryFluid());
                this.stock.putAll(activeSmelteryTotals);
            } else if (smelteries.size() == 1) {
                this.strictPerSmelteryFluidStock = true;
                BlockPos3 onlyPos = smelteries.get(0).pos;
                Map<ItemKey, Integer> tank = new LinkedHashMap<>();
                for (Map.Entry<ItemKey, Integer> e : this.stock.entrySet()) {
                    if (e.getKey() != null && e.getKey().isSmelteryFluid() && e.getValue() != null && e.getValue() > 0) {
                        tank.put(e.getKey(), e.getValue());
                    }
                }
                this.smelteryFluidStocks.put(onlyPos, tank);
                this.initialSmelteryFluidStocks.put(onlyPos, Collections.unmodifiableMap(new LinkedHashMap<>(tank)));
            } else {
                this.strictPerSmelteryFluidStock = false;
            }
        }

        private boolean budgetExceeded() {
            checkCancelled();
            searchNodes++;
            boolean exceeded = searchNodes > activeBranchNodeLimit
                    || searchNodes > MAX_SEARCH_NODES
                    || DeepTreeBudgetPolicy.isRawStageLimitExceeded(stages.size())
                    || (System.currentTimeMillis() > deadlineMs);
            if (exceeded) {
                // 标记本轮曾因预算或阶段上限中止，禁止外层将当前未穷尽的物品误缓存进 uncraftableMemo
                sawBudgetAbort = true;
            }
            return exceeded;
        }

        /** 深拷贝各座物理冶炼炉的炉缸流体库存映射，供搜索回溯快照安全保存与还原。 */
        private static Map<BlockPos3, Map<ItemKey, Integer>> deepCopySmelteryFluidStocks(
                Map<BlockPos3, Map<ItemKey, Integer>> src) {
            Map<BlockPos3, Map<ItemKey, Integer>> copy = new LinkedHashMap<>(src.size());
            for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : src.entrySet()) {
                copy.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
            }
            return copy;
        }

        private static final class Snapshot {
            final Map<ItemKey, Integer> stock;
            final Map<ItemKey, Integer> mirroredContainers;
            final Map<ItemKey, Integer> baseUsed;
            final Set<ItemKey> reservedTools;
            final Map<BlockPos3, Map<ItemKey, Integer>> smelteryFluidStocks;
            final BlockPos3 activeSmelteryLock;
            final String activeAllowedSmelteryAlloy;
            final int stageCount;

            Snapshot(PlannerState s) {
                this.stock = new LinkedHashMap<>(s.stock);
                this.mirroredContainers = new LinkedHashMap<>(s.mirroredContainers);
                this.baseUsed = new LinkedHashMap<>(s.baseUsed);
                this.reservedTools = new HashSet<>(s.reservedTools);
                this.smelteryFluidStocks = deepCopySmelteryFluidStocks(s.smelteryFluidStocks);
                this.activeSmelteryLock = s.activeSmelteryLock;
                this.activeAllowedSmelteryAlloy = s.activeAllowedSmelteryAlloy;
                this.stageCount = s.stages.size();
            }

            void restore(PlannerState s) {
                s.stock.clear();
                s.stock.putAll(stock);
                s.mirroredContainers.clear();
                s.mirroredContainers.putAll(mirroredContainers);
                s.baseUsed.clear();
                s.baseUsed.putAll(baseUsed);
                s.reservedTools.clear();
                s.reservedTools.addAll(reservedTools);
                s.smelteryFluidStocks.clear();
                s.smelteryFluidStocks.putAll(deepCopySmelteryFluidStocks(smelteryFluidStocks));
                s.activeSmelteryLock = activeSmelteryLock;
                s.activeAllowedSmelteryAlloy = activeAllowedSmelteryAlloy;
                while (s.stages.size() > stageCount) {
                    s.stages.remove(s.stages.size() - 1);
                }
            }
        }

        /**
         * 查询在当前激活的物理冶炼炉绑定锁（{@code activeSmelteryLock}）与可选祖先递归栈（{@code visiting}）约束下，
         * 物品 {@code concrete} 的真实可用库存量（FIX-018 / FIX-037）。
         */
        int getAvailableStockForCurrentLock(ItemKey concrete) {
            return getAvailableStockForCurrentLock(concrete, null);
        }

        int getAvailableStockForCurrentLock(ItemKey concrete, Set<ItemKey> visiting) {
            if (concrete == null) return 0;
            int globalHave = stock.getOrDefault(concrete, 0);
            if (globalHave <= 0) {
                return 0;
            }
            if (concrete.isFluid()) {
                if (visiting != null && !visiting.isEmpty() && !mirroredContainers.isEmpty()) {
                    int ancestorLockedMb = FluidContainerStockMirrorPolicy.computeAncestorLockedFluidMb(
                            concrete.getFluidName(), mirroredContainers, visiting);
                    if (ancestorLockedMb > 0) {
                        return Math.max(0, globalHave - ancestorLockedMb);
                    }
                }
                return globalHave;
            }
            if (!concrete.isSmelteryFluid() || activeSmelteryLock == null) {
                return globalHave;
            }
            Map<ItemKey, Integer> lockedTank = smelteryFluidStocks.get(activeSmelteryLock);
            int inLockedTank = lockedTank != null ? lockedTank.getOrDefault(concrete, 0) : 0;
            if (strictPerSmelteryFluidStock) {
                return Math.max(0, Math.min(globalHave, inLockedTank));
            }
            int ownedElsewhere = 0;
            for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : smelteryFluidStocks.entrySet()) {
                if (!activeSmelteryLock.equals(e.getKey()) && e.getValue() != null) {
                    ownedElsewhere += Math.max(0, e.getValue().getOrDefault(concrete, 0));
                }
            }
            return Math.max(0, globalHave - ownedElsewhere);
        }

        /** 将新产出的物品或冶炼炉熔融金属记入全局库存，并同步累加至对应产出冶炼炉控制器的专属炉缸台账。 */
        void creditProducedStock(ItemKey key, int amount, WorldStation producerStation) {
            if (key == null || amount <= 0) return;
            stock.merge(key, amount, Integer::sum);
            if (key.isSmelteryFluid() && producerStation != null) {
                smelteryFluidStocks.computeIfAbsent(producerStation.pos, k -> new LinkedHashMap<>())
                        .merge(key, amount, Integer::sum);
            }
        }

        /**
         * 从全局库存中扣减指定数量的物品、流体或熔融金属：
         * 同步核销离散流体容器与虚拟 {@code fluid:<name>} 的双向镜像额度（FIX-037），并在锁定冶炼炉时扣减对应炉缸存量（FIX-018）。
         */
        void consumeStockForCurrentLock(ItemKey key, int amount) {
            if (key == null || amount <= 0) return;
            int globalHave = stock.getOrDefault(key, 0);
            stock.put(key, Math.max(0, globalHave - amount));
            FluidContainerStockMirrorPolicy.applyMirroredConsumption(
                    stock, mirroredContainers, key, globalHave, amount);
            if (!key.isSmelteryFluid()) return;
            if (activeSmelteryLock != null) {
                Map<ItemKey, Integer> tank = smelteryFluidStocks.get(activeSmelteryLock);
                if (tank != null) {
                    int th = tank.getOrDefault(key, 0);
                    if (th > 0) {
                        tank.put(key, Math.max(0, th - amount));
                    }
                }
                return;
            }
            int rem = amount;
            for (Map<ItemKey, Integer> tank : smelteryFluidStocks.values()) {
                if (rem <= 0) break;
                int th = tank.getOrDefault(key, 0);
                if (th > 0) {
                    int take = Math.min(th, rem);
                    tank.put(key, th - take);
                    rem -= take;
                }
            }
        }

        int countMatching(ItemKey pattern) {
            return countMatching(pattern, null);
        }

        int countMatching(ItemKey pattern, Set<ItemKey> visiting) {
            int sum = 0;
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                if (e.getValue() > 0 && e.getKey().matches(pattern)
                        && !matchesAnyVisiting(e.getKey(), visiting)) {
                    int avail = getAvailableStockForCurrentLock(e.getKey(), visiting);
                    if (avail > 0) {
                        sum += avail;
                    }
                }
            }
            return sum;
        }

        RecipeTreeNode produce(ItemKey target, int neededCount, int depth, Set<ItemKey> visiting) {
            return produce(target, neededCount, depth, visiting, false);
        }

        RecipeTreeNode produce(ItemKey target, int neededCount, int depth, Set<ItemKey> visiting,
                               boolean forbidChiselRecipes) {
            if (neededCount <= 0) return RecipeTreeNode.fromStock(target, 0, false);
            if (depth == 0) {
                // 根节点入口：若外部未提供全局固有波次表（如无头单测），惰性构建局部固有正向合成波次表
                ensureLocalIntrinsicWaves(target);
            }
            if (budgetExceeded()) {
                recordFailure(depth, new ProductionPlan.MissingRequirement(target, neededCount,
                        RtsI18n.trf("gtnhrts.plan.budget_exceeded", "Planner search budget exceeded (nodes=%d)", searchNodes)));
                return null;
            }
            if (depth > maxDepth || visiting.contains(target)) {
                recordFailure(depth, new ProductionPlan.MissingRequirement(target, neededCount,
                        RtsI18n.tr("gtnhrts.plan.cycle_depth", "Recipe cycle or max depth exceeded")));
                return null;
            }
            String memoKey = target.canonicalKey();
            if (depth > 0 && uncraftableMemo.contains(memoKey)) {
                return null;
            }

            String pinned = lookupPinned(target);
            List<RecipeStep> rawCandidates = recipesFor(target);
            if (rawCandidates == null || rawCandidates.isEmpty()) {
                uncraftableMemo.add(memoKey);
                recordFailure(depth, new ProductionPlan.MissingRequirement(target, neededCount,
                        pinned == null ? RtsI18n.tr("gtnhrts.plan.base_missing", "Base material missing (no recipe)")
                                : unavailablePinReason()));
                return null;
            }

            List<RecipeStep> targetCandidates = new ArrayList<>(rawCandidates.size());
            for (RecipeStep step : rawCandidates) {
                if (matchesTargetOrToolFamily(step.primaryOutput, target)) {
                    targetCandidates.add(step);
                }
            }
            // 严格钉选执行：当玩家在配方树中显式钉选了该物品的配方或机器时，仅在匹配候选集中求解（诊断树同步遵循同一过滤规则）
            targetCandidates = applyStrictPinFilter(targetCandidates, pinned);
            if (pinned != null && targetCandidates.isEmpty()) {
                recordFailure(depth, new ProductionPlan.MissingRequirement(target, neededCount, unavailablePinReason()));
                return null;
            }

            List<CandidateOption> options = new ArrayList<>();
            boolean sawUnavailableMachine = false;
            String missingStationHint = null;
            List<RecipeStep> unreachableCandidates = null;

            for (RecipeStep step : targetCandidates) {
                // FIX-016：父节点本身已是 Chisel 雕琢时，严禁子层继续走 Chisel（阻断 CHISEL -> CHISEL 二跳团爆炸）
                if (forbidChiselRecipes && step.kind == RecipeStep.Kind.CHISEL) {
                    continue;
                }
                boolean exactPin = pinned != null && PinnedRecipeSpec.matchesExactRecipe(step, pinned);
                // FIX-033a：非用户显式精确钉选时，严禁选用会粉碎或回炉熔毁受保护模具、模头或工具的破坏性配方
                if (!exactPin
                        && consumesOnlyProtectedMoldShapeOrToolInDestructiveStep(step)) {
                    continue;
                }
                WorldStation assigned = findBestStationFor(step);
                if (assigned == null && step.kind != RecipeStep.Kind.CRAFTING_2X2 && step.kind != RecipeStep.Kind.CHISEL) {
                    sawUnavailableMachine = true;
                    if (missingStationHint == null) {
                        StringBuilder hint = new StringBuilder(RtsI18n.machineName(step.machineId));
                        if (step.minTier > 0) hint.append(" (T").append(step.minTier).append("+)");
                        if (step.requiredHeat > 0) hint.append(" (").append(step.requiredHeat).append("K)");
                        if (step.requiresCleanroom) hint.append(" (").append(RtsI18n.tr("gtnhrts.cleanroom", "Cleanroom")).append(")");
                        missingStationHint = hint.toString();
                    }
                    continue;
                }
                int reachDepth = reachability != null ? reachability.getRecipeDepth(step) : 0;
                // O(1) Horn-SAT 剪枝：直接跳过从当前库存出发在数学上不可达的候选配方！
                if (reachability != null && reachDepth < 0) {
                    if (unreachableCandidates == null) unreachableCandidates = new ArrayList<>(4);
                    if (unreachableCandidates.size() < 4) unreachableCandidates.add(step);
                    continue;
                }
                int estBatches = batchesFor(step, neededCount);
                if (hasImmediateCycleInput(step, estBatches, visiting)) {
                    continue;
                }
                // FIX-019：二阶祖先环路预过滤（阻断因箱内少量成品使下游配方在 Horn-SAT 变可达后诱发的「书 -> 书架 -> 书」两跳死循环）
                if (!exactPin
                        && !canSatisfyStepWithoutAncestorCycle(step, estBatches, target, visiting, stock, false)) {
                    continue;
                }
                // FIX-016：Chisel 雕琢候选必须拥有足量现成源方块库存，或源方块本身存在可达的非 Chisel 合成来源
                CandidateOption option = new CandidateOption(step, assigned, estBatches, reachDepth);
                if (step.kind == RecipeStep.Kind.CHISEL && !exactPin) {
                    int reqSrc = requiredChiselSourceCount(step, estBatches);
                    int srcStock = countChiselSourceInStock(step, visiting, stock);
                    option.chiselStock = srcStock;
                    boolean srcSynthesizable = srcStock >= reqSrc || hasReachableNonChiselProducer(step, visiting);
                    if (!ChiselPriorityPolicy.canChiselCandidateSucceedWithoutChiselChain(
                            forbidChiselRecipes, srcStock, reqSrc, srcSynthesizable)) {
                        continue;
                    }
                }
                options.add(option);
            }

            if (options.isEmpty()) {
                // 仅在无祖先访问栈、无凿子禁令且未锁定特定冶炼炉的纯粹上下文中才允许写入全局不可合成记忆集
                if (visiting.isEmpty() && !forbidChiselRecipes && activeSmelteryLock == null) {
                    uncraftableMemo.add(memoKey);
                }
                String reason;
                String detail = describeUnreachableInputs(unreachableCandidates, reachability);
                // Bug #19：当存在不可达的回退候选配方时，切勿丢弃 missingStationHint 缺失机器提示
                // （例如：缺少合金炉，而熔炉烧炼红合金粉的回退路线又缺少红合金粉时，仍应提示缺少合金炉）！
                if (sawUnavailableMachine && missingStationHint != null) {
                    String missSt = RtsI18n.trf("gtnhrts.plan.missing_station",
                            "Missing station: %s and no crafting fallback", missingStationHint);
                    reason = detail.isEmpty() ? missSt : (missSt + " (" + detail + ")");
                } else {
                    String base = RtsI18n.tr("gtnhrts.plan.inputs_unreachable", "Inputs unreachable from current base materials");
                    reason = detail.isEmpty() ? base : (base + " [" + detail + "]");
                }
                recordFailure(depth, new ProductionPlan.MissingRequirement(target, neededCount, reason));
                return null;
            }

            // 只剩一种做法时，无需给它打分或重复扫描整份库存。
            if (options.size() > 1) rankOptions(options, target, neededCount, depth, pinned, visiting);
            List<CandidateOption> diverse = selectDiverseCandidates(options, MAX_CANDIDATES_PER_NODE);

            visiting.add(target);
            boolean hitBranchQuota = false;
            // 直接用现货的候选已经按整单耗材、耗时排好。需要补做中间件时，
            // 在根节点比较实际成功的生产链，防止一个昂贵的中间件被算成“一件原料”。
            boolean compareChains = depth == 0 && pinned == null && diverse.size() > 1
                    && diverse.stream().anyMatch(option -> !option.readyFromStock);
            Snapshot winningState = null;
            List<RawStage> winningStages = null;
            RecipeTreeNode winningTree = null;
            CandidateOption winningOption = null;
            OrderCost bestCost = null;
            int comparisonLimit = Integer.MAX_VALUE;
            try {
                for (int i = 0; i < diverse.size(); i++) {
                    if (System.currentTimeMillis() > deadlineMs) {
                        sawBudgetAbort = true;
                        break;
                    }
                    CandidateOption opt = diverse.get(i);
                    if (winningOption != null) {
                        if (searchNodes >= comparisonLimit || System.currentTimeMillis() >= deadlineMs) break;
                        if (opt.recipe.isRecycle != winningOption.recipe.isRecycle
                                || opt.recipe.outputChance < winningOption.recipe.outputChance
                                || opt.backwardRank > winningOption.backwardRank
                                || opt.recipe.kind == RecipeStep.Kind.CHISEL && winningOption.recipe.kind != RecipeStep.Kind.CHISEL) continue;
                        if (opt.readyFromStock) {
                            int cmp = opt.cost.compareTo(bestCost);
                            if (cmp > 0 || cmp == 0 && opt.questScore <= winningOption.questScore) continue;
                        }
                    }
                    Snapshot snap = new Snapshot(this);
                    int prevBranchLimit = this.activeBranchNodeLimit;
                    // FIX-026：当后面仍有备选路线时，按 DeepTreeBudgetPolicy 为当前子分支划分受控预算，防止首条深层死分支耗光全局配额导致无法回退到次选路线
                    boolean cappedSubBranch = (i + 1 < diverse.size());
                    if (cappedSubBranch) {
                        int remGlobal = Math.max(0, prevBranchLimit - this.searchNodes);
                        if (remGlobal > 48) {
                            boolean isForwardPrimary = !opt.recipe.isRecycle
                                    && opt.recipe.kind != RecipeStep.Kind.CHISEL
                                    && opt.backwardRank == 0;
                            int share = DeepTreeBudgetPolicy.computeSubBranchNodeShare(remGlobal, i, isForwardPrimary);
                            this.activeBranchNodeLimit = this.searchNodes + share;
                        } else {
                            cappedSubBranch = false;
                        }
                    }
                    this.activeBranchNodeLimit = Math.min(this.activeBranchNodeLimit, comparisonLimit);
                    RecipeTreeNode node;
                    try {
                        node = tryExecuteCandidate(opt, neededCount, depth, visiting);
                    } finally {
                        if (cappedSubBranch && this.searchNodes >= this.activeBranchNodeLimit) {
                            hitBranchQuota = true;
                        }
                        this.activeBranchNodeLimit = prevBranchLimit;
                    }
                    if (node != null) {
                        // 已经用现货实际排通这一批，不再为少用一点原矿改走多层补料。
                        if (!compareChains || (winningTree == null && (i + 1 == diverse.size()
                                || (opt.readyFromStock && stages.size() == snap.stageCount + 1)))) return node;
                        double material = 0;
                        for (Map.Entry<ItemKey, Integer> used : baseUsed.entrySet()) {
                            int fromStorage = Math.min(used.getValue(), initialStock.getOrDefault(used.getKey(), 0));
                            material += RecipeStep.materialUnits(used.getKey(), fromStorage);
                        }
                        OrderCost actual = OrderCost.forChain(material, stages);
                        int cmp = bestCost == null ? -1 : actual.compareTo(bestCost);
                        if (cmp < 0 || cmp == 0 && opt.questScore > winningOption.questScore) {
                            if (winningTree == null) comparisonLimit = Math.min(activeBranchNodeLimit, searchNodes + 512);
                            bestCost = actual;
                            winningOption = opt;
                            winningTree = node;
                            winningState = new Snapshot(this);
                            winningStages = new ArrayList<>(stages);
                        }
                    }
                    snap.restore(this);
                    if (searchNodes > activeBranchNodeLimit || searchNodes > MAX_SEARCH_NODES
                            || DeepTreeBudgetPolicy.isRawStageLimitExceeded(stages.size())) {
                        break;
                    }
                }
            } finally {
                visiting.remove(target);
            }

            if (winningState != null) {
                winningState.restore(this);
                stages.clear();
                stages.addAll(winningStages);
                return winningTree;
            }

            // 仅当未受祖先栈、凿子禁令、特定冶炼炉锁、局部子分支配额或全局预算截断影响时，才可安全缓存全局不可合成结论
            if (depth > 0 && visiting.isEmpty() && !forbidChiselRecipes
                    && activeSmelteryLock == null && !hitBranchQuota && !sawBudgetAbort
                    && searchNodes <= MAX_SEARCH_NODES) {
                uncraftableMemo.add(memoKey);
            }
            return null;
        }

        private static String describeUnreachableInputs(List<RecipeStep> candidates, ReachabilityMap reach) {
            if (candidates == null || candidates.isEmpty() || reach == null) return "";
            StringBuilder sb = new StringBuilder();
            Set<String> seen = new java.util.LinkedHashSet<>();
            for (RecipeStep step : candidates) {
                for (IngredientSpec spec : step.inputs) {
                    if (spec.isProgrammedCircuit || spec.alternatives.isEmpty()) continue;
                    boolean anyReach = false;
                    for (ItemKey alt : spec.alternatives) {
                        if (reach.isReachable(alt)) {
                            anyReach = true;
                            break;
                        }
                    }
                    if (!anyReach) {
                        ItemKey rep = spec.alternatives.get(0);
                        String label = (spec.label != null && !spec.label.isEmpty()) ? spec.label : rep.displayName;
                        if (seen.add(label) && seen.size() <= 4) {
                            if (sb.length() > 0) sb.append(", ");
                            sb.append(spec.count).append("x ").append(label);
                        }
                    }
                }
            }
            return sb.toString();
        }

        /** 只缓存当前节点的排序依据，回溯或换库存后会重新生成候选。 */
        private static final Comparator<CandidateOption> BASE_RANK = Comparator
                .comparingInt((CandidateOption o) -> o.pinRank)
                .thenComparingInt(o -> o.recipe.isRecycle ? 1 : 0)
                .thenComparingInt(o -> o.unstockedRemelt ? 1 : 0)
                .thenComparingInt(o -> o.deadEnd ? 1 : 0)
                .thenComparingInt(o -> o.backwardRank)
                .thenComparingInt(o -> o.chiselRank);

        private void prepareRanks(List<CandidateOption> options, ItemKey target, String pinned,
                                  Set<ItemKey> visiting, Map<ItemKey, Integer> pool, boolean diagnostic) {
            int wave = getIntrinsicWave(target);
            // 无现货时回熔 PE 条会继续追溯到塑料燃料罐。保留手选、现货回熔和无化反配方时的回退。
            boolean preferSynthesis = pinned == null && isMoltenPolyethylene(target)
                    && options.stream().anyMatch(o -> usesEthylene(o.recipe));
            boolean hasDirect = false;
            for (CandidateOption o : options) {
                o.pinRank = PinnedRecipeSpec.matchRank(o.recipe, pinned);
                o.readyFromStock = canStartFromStock(o, o.batches, pool, visiting);
                o.unstockedRemelt = preferSynthesis && "gt.recipe.fluidextractor".equals(o.recipe.machineId)
                        && !o.readyFromStock;
                o.backwardRank = computeCandidateBackwardWaveRank(o.recipe, o.batches, wave, visiting, pool);
                if (diagnostic) {
                    o.deadEnd = isDeadEndDiagnosticConversion(o, pool, target);
                    if (pinned == null) o.questScore = questHints.score(o.recipe);
                }
                if (!o.deadEnd && !o.recipe.isRecycle && o.recipe.kind != RecipeStep.Kind.CHISEL) hasDirect = true;
            }
            for (CandidateOption o : options) {
                if (o.recipe.kind != RecipeStep.Kind.CHISEL) continue;
                o.chiselRank = ChiselPriorityPolicy.computeChiselOrderingRank(true,
                        o.chiselStock >= 0 ? o.chiselStock : countChiselSourceInStock(o.recipe, visiting, pool),
                        requiredChiselSourceCount(o.recipe, o.batches), hasDirect);
            }
        }

        private void rankOptions(List<CandidateOption> options, ItemKey target, int neededCount, int depth,
                                 String pinned, Set<ItemKey> visiting) {
            Set<ItemKey> ancestors = new HashSet<>(visiting);
            ancestors.add(target);
            for (CandidateOption o : options) {
                o.stockReadiness = scoreStockReadiness(o.recipe, o.batches, ancestors);
                o.cost = OrderCost.estimate(o);
                if (pinned == null) o.questScore = questHints.score(o.recipe);
            }
            if (isBestMaterialToolTarget(target) && (pinned == null || pinned.isEmpty())) {
                // 同等成本下，优先使用现有材料可加工的工具。
                for (CandidateOption o : options) {
                    o.stockedBaseReady = canMachineToolFromStockedMaterial(o.recipe, o.batches, visiting);
                }
                options.sort((a, b) -> {
                    int cmp = Boolean.compare(a.recipe.isRecycle, b.recipe.isRecycle);
                    if (cmp == 0) cmp = a.cost.compareTo(b.cost);
                    if (cmp != 0) return cmp;
                    cmp = ToolMaterialSelectionPolicy.compareToolCandidates(
                            a.recipe.isRecycle,
                            a.stockedBaseReady,
                            a.recipe.toolQualityScore,
                            effectiveDepth(a),
                            a.stockReadiness,
                            yieldPenalty(a),
                            b.recipe.isRecycle,
                            b.stockedBaseReady,
                            b.recipe.toolQualityScore,
                            effectiveDepth(b),
                            b.stockReadiness,
                            yieldPenalty(b));
                    if (cmp != 0) return cmp;
                    cmp = Integer.compare(kindPriority(a.recipe.kind), kindPriority(b.recipe.kind));
                    if (cmp != 0) return cmp;
                    cmp = Integer.compare(a.recipe.minTier, b.recipe.minTier);
                    if (cmp != 0) return cmp;
                    return Integer.compare(a.recipe.inputs.size(), b.recipe.inputs.size());
                });
            } else {
                boolean rodTarget = RodPriorityPolicy.isRodTypeTarget(target);
                prepareRanks(options, target, pinned, visiting, stock, false);
                options.sort(BASE_RANK
                        .thenComparingInt(o -> o.recipe.outputChance >= 10000 ? 0 : (10001 - o.recipe.outputChance))
                        // 每一层先比较整批现货，再比较还需补做的加工深度。显式钉选仍按原规则。
                        .thenComparingInt(o -> pinned == null ? stockRouteRank(o) : 0)
                        .thenComparing(o -> o.cost)
                        .thenComparingInt(o -> o.readyFromStock ? 0 : 1)
                        .thenComparingInt(o -> -o.questScore)
                        .thenComparingInt(o -> RodPriorityPolicy.extruderPriorityRank(rodTarget, o.recipe.machineId))
                        .thenComparingInt(o -> effectiveDepth(o) * 100 - o.stockReadiness + yieldPenalty(o)
                                + smelteryReactionPenalty(o, neededCount)
                                + fluidSolidifierIngotDetourPenalty(o, neededCount))
                        .thenComparingInt(o -> kindPriority(o.recipe.kind))
                        .thenComparingInt(o -> countCellItemInputs(o.recipe))
                        .thenComparingDouble(o -> o.recipe.consumedInputsPerOutput())
                        .thenComparingInt(o -> o.recipe.minTier)
                        .thenComparingInt(o -> o.recipe.inputs.size()));
            }
        }

        // 仅用于候选排序。用临时账本为每个槽预留数量，避免把一个库存同时算给两个槽。
        private static int stockRouteRank(CandidateOption option) {
            if (option.readyFromStock) return 0;
            // 数量不足的材料在可达性图里也可能仅有一层，不能与整批有料等价。
            return option.reachDepth > 0 ? Math.min(4, option.reachDepth) : 4;
        }

        private boolean canStartFromStock(CandidateOption option, int batches, Map<ItemKey, Integer> pool,
                                          Set<ItemKey> visiting) {
            if (option.recipe.kind == RecipeStep.Kind.PASSIVE_LINE) return true;
            if (option.stockReadiness < 140 || pool.isEmpty()) return false;
            Map<ItemKey, Integer> allocated = new LinkedHashMap<>();
            for (IngredientSpec spec : IngredientSpec.allocationOrder(option.recipe.inputs)) {
                if (spec.isProgrammedCircuit) continue;
                long need = spec.nonConsumed ? 1 : (long) spec.count * batches;
                for (Map.Entry<ItemKey, Integer> entry : pool.entrySet()) {
                    ItemKey key = entry.getKey();
                    if (entry.getValue() <= 0 || !spec.accepts(key) || matchesAnyVisiting(key, visiting)) continue;
                    int used = allocated.getOrDefault(key, 0);
                    if (spec.nonConsumed) {
                        allocated.put(key, Math.max(used, 1));
                        need = 0;
                        break;
                    }
                    int reserved = Math.max(used, isReservedTool(key) ? 1 : 0);
                    int take = (int) Math.min(need, Math.max(0, entry.getValue() - reserved));
                    if (key.isFluid() && take < need) continue;
                    if (take > 0) allocated.put(key, reserved + take);
                    need -= take;
                    if (need == 0) break;
                }
                if (need > 0) return false;
            }
            return true;
        }

        private int scoreStockReadiness(RecipeStep recipe, int batches, Set<ItemKey> visiting) {
            int safeBatches = Math.max(1, batches);
            int totalSpecs = 0;
            int scoreSum = 0;
            int missingTools = 0;
            for (IngredientSpec spec : recipe.inputs) {
                if (spec.isProgrammedCircuit) continue;
                totalSpecs++;
                if (spec.nonConsumed) {
                    if (findExistingAlternative(spec) != null) {
                        scoreSum += 140;
                    } else {
                        missingTools++;
                    }
                } else {
                    int reqTotal = Math.max(1, spec.count * safeBatches);
                    int have = countMatchingAny(spec, reqTotal, visiting);
                    if (have >= reqTotal) {
                        scoreSum += 220;
                    } else if (have >= spec.count) {
                        // Bug #18：按库存覆盖比例线性缩放部分库存就绪度得分，
                        // 使库存已有 10/12 金属锭的路线显著优于仅剩 2/12 残余矿粉的路线（避免无谓地把锭磨成粉）！
                        scoreSum += 40 + (int) (120L * have / reqTotal);
                    } else if (canSatisfyInOneStepFromStock(spec, reqTotal - have, visiting)) {
                        scoreSum += 90;
                    }
                }
            }
            if (recipe.kind == RecipeStep.Kind.PASSIVE_LINE) return 400;
            if (totalSpecs == 0) return 0;
            int bonus = (recipe.kind == RecipeStep.Kind.BLACKBOX_LINE) ? 120 : 0;
            return (scoreSum / totalSpecs) - missingTools * 35 + bonus;
        }

        /**
         * 快速一层前瞻（1-ply lookahead）：跨 {@code spec} 的可达替代项检查是否存在单步直接配方，
         * 其所需配料在当前库存中已全部备齐，可一步直接产出 {@code needed} 数量的 {@code spec}。
         */
        private boolean canSatisfyInOneStepFromStock(IngredientSpec spec, int needed, Set<ItemKey> visiting) {
            if (spec == null || spec.alternatives.isEmpty() || needed <= 0) return false;
            int checkedAlts = 0;
            for (ItemKey target : spec.alternatives) {
                if (target == null || matchesAnyVisiting(target, visiting)) continue;
                if (reachability != null && !reachability.isReachable(target)) continue;
                if (checkedAlts++ >= 24) break;
                List<RecipeStep> subRecipes = recipesFor(target);
                if (subRecipes == null || subRecipes.isEmpty()) continue;
                int checked = 0;
                for (RecipeStep sub : subRecipes) {
                    if (checked >= 8) break;
                    if (sub.isRecycle || !sub.primaryOutput.matches(target)) continue;
                    if (reachability != null && reachability.getRecipeDepth(sub) < 0) continue;
                    if (findBestStationFor(sub) == null
                            && sub.kind != RecipeStep.Kind.CRAFTING_2X2
                            && sub.kind != RecipeStep.Kind.CHISEL) {
                        continue;
                    }
                    checked++;
                    int subBatches = (needed + sub.primaryOutputCount - 1) / sub.primaryOutputCount;
                    boolean allInStock = true;
                    for (IngredientSpec subIn : sub.inputs) {
                        if (subIn.isProgrammedCircuit) continue;
                        if (subIn.nonConsumed) {
                            if (findExistingAlternative(subIn) == null) {
                                allInStock = false;
                                break;
                            }
                        } else {
                            int subReq = Math.max(1, subIn.count * subBatches);
                            if (countMatchingAny(subIn, subReq, visiting) < subReq) {
                                allInStock = false;
                                break;
                            }
                        }
                    }
                    if (allInStock) return true;
                }
            }
            return false;
        }

        private int countMatchingAny(IngredientSpec spec, int cap) {
            return countMatchingAny(spec, cap, null);
        }

        private int countMatchingAny(IngredientSpec spec, int cap, Set<ItemKey> visiting) {
            int sum = 0;
            // 每份库存只计一次。矿辞中同一物品可能同时匹配具体材质和通配项。
            for (Map.Entry<ItemKey, Integer> entry : stock.entrySet()) {
                ItemKey item = entry.getKey();
                if (entry.getValue() <= 0 || !spec.accepts(item) || matchesAnyVisiting(item, visiting)) continue;
                int available = getAvailableStockForCurrentLock(item, visiting);
                if (available >= cap - sum) return cap;
                sum += available;
            }
            return sum;
        }

        private RecipeTreeNode tryExecuteCandidate(CandidateOption opt, int neededCount, int depth, Set<ItemKey> visiting) {
            RecipeStep recipe = opt.recipe;
            int minBatches = (neededCount + recipe.primaryOutputCount - 1) / recipe.primaryOutputCount;
            // 多批次阶段的分块拆分检查：
            // 1. 流体体积分块（单一流体消耗量 > MAX_FLUID_CHUNK_MB）
            // 2. 背包槽位占用分块（Bug #8：例如合成 128 个水泥需要 32 个不可堆叠的粘土水桶，超过 18 格上限！）
            // 3. 可复用返还容器分波次执行（Bug #7：例如仅靠手头 1-4 个可复用空桶 + 水源循环合成 128 个水泥！）
            if (minBatches > 1 && recipe.outputChance >= 10000) {
                int bucketSlots = bucketSlotsPerBatch(recipe);
                int maxChunkBatches = bucketSlots > 0
                        ? Math.min(minBatches, Math.max(1, BUCKETS_PER_WAVE / bucketSlots)) : minBatches;
                maxChunkBatches = Math.min(maxChunkBatches, handCraftWaveBatches(recipe));
                boolean isReusableContainerWave = false;

                // 1) 流体单批体积上限
                int maxFluidInPerBatch = 0;
                for (IngredientSpec spec : recipe.inputs) {
                    if (!spec.isProgrammedCircuit && !spec.nonConsumed && !spec.alternatives.isEmpty()
                            && spec.alternatives.get(0).isFluid()) {
                        if (spec.count > maxFluidInPerBatch) {
                            maxFluidInPerBatch = spec.count;
                        }
                    }
                }
                if (maxFluidInPerBatch > 0 && (long) maxFluidInPerBatch * minBatches > MAX_FLUID_CHUNK_MB) {
                    maxChunkBatches = Math.min(maxChunkBatches, Math.max(1, MAX_FLUID_CHUNK_MB / maxFluidInPerBatch));
                }

                // 2) 背包槽位容量上限（Bug #8）
                int totalSlotsNeeded = estimateStageInputSlots(recipe, minBatches);
                if (totalSlotsNeeded > MAX_INVENTORY_SLOTS_PER_STAGE) {
                    int lo = 1, hi = minBatches;
                    while (lo < hi) {
                        int mid = (lo + hi + 1) >>> 1;
                        if (estimateStageInputSlots(recipe, mid) <= MAX_INVENTORY_SLOTS_PER_STAGE) {
                            lo = mid;
                        } else {
                            hi = mid - 1;
                        }
                    }
                    maxChunkBatches = Math.min(maxChunkBatches, Math.max(1, lo));
                }

                // 3) 可复用返还容器单波次上限（Bug #7）：
                // 若该配方会在 extraOutputs 中返还空容器（如 clayBucketFired / minecraft:bucket），
                // 且消耗可通过 WATER_FILL 水源重灌的盛水容器（如 clayBucketWater / water_bucket），
                // 则将每波次大小限制为当前实际拥有的物理桶数量，使 1-4 个桶即可循环跑完全程！
                if (!recipe.extraOutputs.isEmpty()) {
                    for (RecipeStep.ItemAmount ret : recipe.extraOutputs) {
                        if (ret == null || ret.count <= 0 || ret.item.isFluid()) continue;
                        int ownedEmpty = countMatching(ret.item);
                        if ("minecraft:bucket".equals(ret.item.registryId)
                                || "IguanaTweaksTConstruct:clayBucketFired".equals(ret.item.registryId)) {
                            ownedEmpty = Math.max(ownedEmpty,
                                    countMatching(ItemKey.of("minecraft:bucket", 0, "Bucket"))
                                            + countMatching(ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket")));
                        }
                        for (IngredientSpec spec : recipe.inputs) {
                            if (spec.isProgrammedCircuit || spec.nonConsumed || spec.alternatives.isEmpty()) continue;
                            ItemKey inKey = spec.alternatives.get(0);
                            if (inKey.isFluid() || estimateMaxStackSize(inKey) > 1) continue;
                            int ownedFilled = countMatchingAny(spec, minBatches * spec.count);
                            int reqTotal = spec.count * minBatches;
                            if (ownedFilled < reqTotal) {
                                int physicalPool = ownedFilled + ownedEmpty;
                                int cycleBatches = Math.max(1, physicalPool / Math.max(1, spec.count));
                                if (cycleBatches < maxChunkBatches) {
                                    maxChunkBatches = cycleBatches;
                                    isReusableContainerWave = true;
                                }
                            }
                        }
                    }
                }

                if (maxChunkBatches < minBatches) {
                    int numChunks = (minBatches + maxChunkBatches - 1) / maxChunkBatches;
                    // FIX-026：放宽大宗流体/背包分块数与原始阶段上限至 MAX_RAW_STAGES，交由后续 consolidateStages 归并
                    int maxAllowedChunks = bucketSlots > 0 || recipe.isCraftingRecipe() ? MAX_RAW_STAGES
                            : isReusableContainerWave ? MAX_REUSABLE_CONTAINER_CHUNKS : 64;
                    int maxStageCap = MAX_RAW_STAGES;
                    if (numChunks > maxAllowedChunks || stages.size() + numChunks > maxStageCap) {
                        return null;
                    }
                    int remainingBatches = minBatches;
                    RecipeTreeNode lastChunkNode = null;
                    int totalProduced = 0;
                    int prevWaveStageIdx = -1;
                    while (remainingBatches > 0) {
                        if (searchNodes > MAX_SEARCH_NODES || stages.size() >= maxStageCap) {
                            return null;
                        }
                        int chunkBatches = Math.min(remainingBatches, maxChunkBatches);
                        int chunkNeed = chunkBatches * recipe.primaryOutputCount;
                        int stageBefore = stages.size();
                        RecipeTreeNode chunkNode = executeSingleBatchGroup(
                                opt, chunkNeed, chunkBatches, chunkBatches, depth, visiting);
                        if (chunkNode == null) {
                            return null;
                        }
                        // 将分波次阶段标记为 keepUnmerged 并按序串联到上一波次之后，防止 consolidateStages
                        // 将它们重新合并到超出背包容量，同时确保上一波返还的空桶完成后才开始下一波接水！
                        int waveMainStageIdx = stages.size() - 1;
                        if (waveMainStageIdx >= stageBefore) {
                            RawStage waveMain = stages.get(waveMainStageIdx);
                            waveMain.keepUnmerged = true;
                            if (prevWaveStageIdx >= 0) {
                                // 将当前波次最早的子阶段（例如 WATER_FILL 接水阶段）挂载到 prevWaveStageIdx 之后
                                RawStage firstInWave = stages.get(stageBefore);
                                firstInWave.keepUnmerged = true;
                                if (firstInWave.explicitDeps instanceof java.util.HashSet
                                        || firstInWave.explicitDeps instanceof java.util.LinkedHashSet) {
                                    firstInWave.explicitDeps.add(prevWaveStageIdx);
                                }
                                if (waveMain != firstInWave && (waveMain.explicitDeps instanceof java.util.HashSet
                                        || waveMain.explicitDeps instanceof java.util.LinkedHashSet)) {
                                    waveMain.explicitDeps.add(prevWaveStageIdx);
                                }
                            }
                            prevWaveStageIdx = waveMainStageIdx;
                        }
                        lastChunkNode = chunkNode;
                        totalProduced += chunkNode.craftedCount;
                        remainingBatches -= chunkBatches;
                    }
                    if (lastChunkNode != null) {
                        String note = (opt.station != null ? opt.station.displayName : RtsI18n.tr("gtnhrts.station.inv2x2", "Inventory 2x2"))
                                + " x" + minBatches + " (" + RtsI18n.tr("gtnhrts.plan.chunked", "chunked") + ")"
                                + (recipe.requiredCircuit >= 0 ? " [C#" + recipe.requiredCircuit + "]" : "");
                        return new RecipeTreeNode(
                                recipe.primaryOutput, neededCount, 0, totalProduced,
                                recipe, opt.station, minBatches, false, false, note, lastChunkNode.children);
                    }
                }
            }

            // 对于概率产出配方（如高压釜 80%、化学浸洗机 70%、洗矿机 33%、筛选机 15-50%），
            // 适度超额投料以保证高可靠性，同时保持 expectedOutputCount = neededCount，
            // 使实际执行一旦凑够 neededCount 即可提前完成！
            int batches = ChancedRecipePriorityPolicy.computeInitialChancedBatches(minBatches, recipe.outputChance);
            if (recipe.outputChance < 10000) {
                // 期望用量只是备料建议。已有原料够开工时，可以先跑手上这批，再按实收补缺口。
                int stockedBatches = batches;
                for (IngredientSpec input : recipe.inputs) {
                    if (input.isProgrammedCircuit || input.nonConsumed || input.count <= 0) continue;
                    int available = countMatchingAny(input, Integer.MAX_VALUE, visiting);
                    stockedBatches = Math.min(stockedBatches, available / input.count);
                }
                if (stockedBatches >= minBatches) batches = stockedBatches;
            }
            return executeSingleBatchGroup(opt, neededCount, minBatches, batches, depth, visiting);
        }

        private RecipeTreeNode executeSingleBatchGroup(CandidateOption opt, int neededCount, int minBatches, int batches,
                                                       int depth, Set<ItemKey> visiting) {
            RecipeStep recipe = opt.recipe;

            Map<ItemKey, Integer> consumedForStage = new LinkedHashMap<>();
            Map<ItemKey, Integer> reservedForStage = new LinkedHashMap<>();
            List<ItemKey> toolsForStage = new ArrayList<>();
            Set<Integer> explicitDepsForStage = new java.util.LinkedHashSet<>();
            List<RecipeTreeNode> childNodes = new ArrayList<>();

            // 识别“纯流体输入 + 不消耗催化剂”的机器配方（例如带板模/锭模的流体固化机）：
            // 严格区分 144L 熔融金属单单元精确小批次与 >1000L 大宗整桶流体池：
            // 1) 若 totalRequired <= 1000L 且不存在 >1000L 大宗流体池 -> 按 1:1 精确计量，零浪费（标记为 keepUnmerged）。
            // 2) 若 totalRequired <= 1000L 但已存在 >1000L 大宗流体池 -> 优先尝试拆分出一个专属的 <=1000L
            //    上游小批次（例如单独熔化 1 个铂锭 -> 144L 装入 1 个精确非满单元，实现 0L 贵金属浪费！）。
            // 3) 仅当从 >1000L 大宗流体池取液（或 totalRequired > 1000L）时 -> 按可整除固化的精确余量预留
            //    (maxPoured / batchFluid) * batchFluid（如 2160L -> 2880L，仅多预留 +720L 而非 +840L），并做精确 FIFO 批次追踪！
            boolean hasConsumedSolidInput = false;
            boolean hasNonConsumedCatalyst = false;
            int totalConsumedSolidSpecs = 0;
            for (IngredientSpec sp : recipe.inputs) {
                if (sp.isProgrammedCircuit) continue;
                if (sp.nonConsumed) {
                    hasNonConsumedCatalyst = true;
                } else if (!sp.alternatives.isEmpty() && !sp.alternatives.get(0).isFluid()) {
                    hasConsumedSolidInput = true;
                    totalConsumedSolidSpecs++;
                }
            }
            boolean fluidOnlyWithCatalyst = recipe.isMachineRecipe() && hasNonConsumedCatalyst && !hasConsumedSolidInput;
            // FIX-039：记录目标站点的物理固体输入槽容量与机器/匠魂整批粒度标志，严控单阶段跨矿辞变体混装
            boolean isMachineOrTicRecipe = recipe.isMachineRecipe() || recipe.isTinkersRecipe() || recipe.isTinkersSmelteryRecipe();
            int stationSolidSlotCap = (opt.station != null && opt.station.type == StationType.GT_SINGLEBLOCK)
                    ? Math.max(1, opt.station.getItemInputSlots())
                    : Integer.MAX_VALUE;
            int seenConsumedSolidSpecs = 0;

            // FIX-018：当下游工序为匠魂浇铸台/浇铸盆（携带 linkedSmelteryPos）或炉内合金（携带特定 TIC_SMELTERY 坐标）时，
            // 将其上游所有熔融金属（TIC_SMELTERY_ALLOY / TIC_SMELTERY_MELT）强绑定至同一座物理冶炼炉控制器！
            BlockPos3 prevSmelteryLock = this.activeSmelteryLock;
            String prevAllowedAlloy = this.activeAllowedSmelteryAlloy;
            if ((recipe.kind == RecipeStep.Kind.TIC_CASTING_TABLE || recipe.kind == RecipeStep.Kind.TIC_CASTING_BASIN)
                    && opt.station != null && opt.station.getLinkedSmelteryPos() != null) {
                this.activeSmelteryLock = opt.station.getLinkedSmelteryPos();
                this.activeAllowedSmelteryAlloy = null;
            } else if (recipe.kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY && opt.station != null) {
                this.activeSmelteryLock = opt.station.pos;
                this.activeAllowedSmelteryAlloy = recipe.primaryOutput != null
                        ? recipe.primaryOutput.getSmelteryFluidName()
                        : null;
            } else if (recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT && opt.station != null) {
                this.activeSmelteryLock = opt.station.pos;
            }
            try {
            for (IngredientSpec spec : IngredientSpec.allocationOrder(recipe.inputs)) {
                if (spec.isProgrammedCircuit) {
                    continue;
                }
                if (spec.nonConsumed) {
                    ItemKey matchedTool = findExistingAlternative(spec);
                    if (matchedTool != null) {
                        if (!toolsForStage.contains(matchedTool)) {
                            toolsForStage.add(matchedTool);
                        }
                        reservedTools.add(matchedTool);
                        childNodes.add(RecipeTreeNode.fromStock(matchedTool, 1, true));
                    } else {
                        // 用基础材料自动合成缺失的 GT 工具 / 模具 / 透镜！
                        ProducedAlt craftedTool = tryProduceToolOrCatalyst(spec, depth + 1, visiting);
                        if (craftedTool == null) {
                            recordFailure(depth + 1, new ProductionPlan.MissingRequirement(
                                    firstOrPlaceholder(spec), 1,
                                    RtsI18n.trf("gtnhrts.plan.missing_tool", "Missing tool/catalyst: %s", spec.label)));
                            return null;
                        }
                        if (!toolsForStage.contains(craftedTool.item)) {
                            toolsForStage.add(craftedTool.item);
                        }
                        reservedTools.add(craftedTool.item);
                        childNodes.add(craftedTool.node);
                    }
                    continue;
                }

                if ((long) spec.count * batches > Integer.MAX_VALUE) return null;
                int totalRequired = spec.count * batches;
                if (totalRequired <= 0) continue;

                boolean isFluidInput = !spec.alternatives.isEmpty() && spec.alternatives.get(0).isFluid();
                // FIX-039：递减剩余未解析固体配料数并计算当前配料的单批整倍数粒度单位
                if (!isFluidInput) {
                    seenConsumedSolidSpecs++;
                }
                int remainingOtherSolidSpecs = isFluidInput
                        ? 0
                        : Math.max(0, totalConsumedSolidSpecs - seenConsumedSolidSpecs);
                int quantumUnit = OreDictVariantQuantizationPolicy.computeBatchQuantumUnit(
                        isMachineOrTicRecipe, isFluidInput, spec.count);
                RecipeTreeNode childNode = null;

                if (fluidOnlyWithCatalyst && isFluidInput && (totalRequired % 1000 != 0)) {
                    int batchFluid = Math.max(1, spec.count);
                    int existingFluidPool = countMatchingAny(spec, 1001);

                    if (totalRequired <= 1000) {
                        boolean inPlanProducerExists = hasInPlanFluidProducer(spec);
                        if (existingFluidPool <= 0) {
                            // 精确 1:1 小批次（如 144L 熔融铂或 576L 熔融钢）：直接抽取装入 1 个精确容量的非满单元！
                            int stageStart = stages.size();
                            childNode = satisfyConsumedIngredient(spec, totalRequired, depth + 1, visiting, consumedForStage, reservedForStage);
                            if (childNode != null) {
                                markExactSmallFluidProducers(stageStart, spec);
                                reserveSingleCellOverproductionForSolidifier(stageStart, spec, totalRequired, batchFluid, reservedForStage);
                            }
                        } else if (existingFluidPool <= 1000 && !inPlanProducerExists) {
                            // 纯 t=0 初始库存小量流体（无计划内上游产液阶段）：按实际需求扣减初始库存
                            childNode = satisfyConsumedIngredient(spec, totalRequired, depth + 1, visiting, consumedForStage, reservedForStage);
                        } else {
                            // [FIX-033b]：已存在大宗流体池（>1000L）或计划内其他工序产出的单只 UFC 余量（如 576L/720L 单元剩下的 144L）：
                            // ModularUI2 向流体固化器倾倒单只 576mB UFC 时会一次性倒入整只单元，MV+ 超频固化器 1..8t/锭 瞬间吞光余液！
                            // 因此必须优先单独拆分出一个专属的 <=1000L 精确小批次（独立 144L UFC，keepUnmerged=true），彻底隔离物理单元！
                            childNode = tryProduceDedicatedSmallFluidBatch(
                                    spec, totalRequired, batchFluid, depth + 1, visiting,
                                    consumedForStage, reservedForStage, explicitDepsForStage);
                            if (childNode == null) {
                                // 无可用的小批次上游生产配方：按单只单元可完全固化的整数倍上限整包预留，防止下游工序双花同一只 UFC
                                int maxSolidifiable = Math.max(totalRequired, (1000 / batchFluid) * batchFluid);
                                childNode = satisfyBufferedBulkFluid(
                                        spec, totalRequired, maxSolidifiable, depth + 1, visiting,
                                        consumedForStage, reservedForStage);
                            }
                        }
                    } else {
                        // totalRequired > 1000L（将倾倒 ceil(req/1000) * 1000L 单元）：按 batchFluid 的整数倍预留可完全固化的余量
                        // （例如 2160L @ 144L -> 2880L，+720L 而非 +840L；剩余不足 144L 的 120L 会被自动回收！）。
                        int maxPoured = ((totalRequired + 999) / 1000) * 1000;
                        int maxSolidifiable = Math.max(totalRequired, (maxPoured / batchFluid) * batchFluid);
                        childNode = satisfyBufferedBulkFluid(
                                spec, totalRequired, maxSolidifiable, depth + 1, visiting,
                                consumedForStage, reservedForStage);
                    }
                } else {
                    // 若当前步骤为 Chisel 雕琢，向子配料传递 forbidChiselChild=true 禁止连续二跳凿子雕琢（FIX-016）；
                    // 同时传入 FIX-039 整批粒度单位与剩余机器输入槽预算约束
                    childNode = satisfyConsumedIngredient(spec, totalRequired, depth + 1, visiting,
                            consumedForStage, reservedForStage, recipe.kind == RecipeStep.Kind.CHISEL,
                            quantumUnit, remainingOtherSolidSpecs, toolsForStage.size(), stationSolidSlotCap);
                }

                if (childNode == null) {
                    return null;
                }
                childNodes.add(childNode);
            }
            } finally {
                // 退出当前候选步骤时无条件还原外层冶炼炉绑定锁与允许合金上下文
                this.activeSmelteryLock = prevSmelteryLock;
                this.activeAllowedSmelteryAlloy = prevAllowedAlloy;
            }

            int producedTotal = recipe.outputChance < 10000
                    ? Math.max(neededCount, minBatches * recipe.primaryOutputCount)
                    : batches * recipe.primaryOutputCount;
            creditProducedStock(recipe.primaryOutput, producedTotal, opt.station);
            for (RecipeStep.ItemAmount extra : recipe.extraOutputs) {
                if (extra.count > 0) {
                    ItemKey creditedKey = resolveActualReturnedContainer(extra.item, recipe.kind, consumedForStage);
                    if (creditedKey != null) {
                        creditProducedStock(creditedKey, extra.count * minBatches, opt.station);
                    }
                }
            }

            stages.add(new RawStage(recipe, opt.station, batches, producedTotal,
                    consumedForStage, reservedForStage, toolsForStage, explicitDepsForStage));
            String note = (opt.station != null ? opt.station.displayName : RtsI18n.tr("gtnhrts.station.inv2x2", "Inventory 2x2"))
                    + " x" + batches + (recipe.requiredCircuit >= 0 ? " [C#" + recipe.requiredCircuit + "]" : "");
            return new RecipeTreeNode(
                    recipe.primaryOutput,
                    neededCount,
                    0,
                    producedTotal,
                    recipe,
                    opt.station,
                    batches,
                    false,
                    false,
                    note,
                    childNodes
            );
        }

        private static ItemKey resolveActualReturnedContainer(ItemKey declaredReturn,
                                                              RecipeStep.Kind kind,
                                                              Map<ItemKey, Integer> consumedForStage) {
            if (declaredReturn == null) return null;
            if ((kind != RecipeStep.Kind.CRAFTING_2X2 && kind != RecipeStep.Kind.CRAFTING_3X3)
                    || consumedForStage == null || consumedForStage.isEmpty()) {
                return declaredReturn;
            }
            boolean isBucketReturn = "minecraft:bucket".equals(declaredReturn.registryId)
                    || "IguanaTweaksTConstruct:clayBucketFired".equals(declaredReturn.registryId);
            if (!isBucketReturn) {
                return declaredReturn;
            }
            boolean usedVanillaWaterBucket = false;
            boolean usedClayWaterBucket = false;
            boolean usedNonContainerWater = false;
            for (Map.Entry<ItemKey, Integer> e : consumedForStage.entrySet()) {
                if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
                String reg = e.getKey().registryId;
                if ("minecraft:water_bucket".equals(reg) || "minecraft:milk_bucket".equals(reg) || "minecraft:lava_bucket".equals(reg)) {
                    usedVanillaWaterBucket = true;
                } else if ("IguanaTweaksTConstruct:clayBucketWater".equals(reg) || "IguanaTweaksTConstruct:clayBucketMilk".equals(reg)) {
                    usedClayWaterBucket = true;
                } else if (reg != null && reg.toLowerCase(java.util.Locale.ROOT).contains("freshwater")) {
                    usedNonContainerWater = true;
                }
            }
            if (usedVanillaWaterBucket && !usedClayWaterBucket) {
                return "minecraft:bucket".equals(declaredReturn.registryId)
                        ? declaredReturn
                        : ItemKey.of("minecraft:bucket", 0, "Bucket");
            }
            if (usedClayWaterBucket && !usedVanillaWaterBucket) {
                return "IguanaTweaksTConstruct:clayBucketFired".equals(declaredReturn.registryId)
                        ? declaredReturn
                        : ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket");
            }
            if (usedNonContainerWater && !usedVanillaWaterBucket && !usedClayWaterBucket) {
                return null;
            }
            return declaredReturn;
        }

        /** 检查当前已生成的计划内阶段列表中是否已存在产出匹配 {@code spec} 流体的上游产液阶段（FIX-033b）。 */
        private boolean hasInPlanFluidProducer(IngredientSpec spec) {
            if (spec == null || stages.isEmpty()) return false;
            for (RawStage st : stages) {
                if (st == null || st.recipe == null || st.recipe.primaryOutput == null) continue;
                if (!st.recipe.primaryOutput.isFluid()) continue;
                for (ItemKey alt : spec.alternatives) {
                    if (alt != null && (st.recipe.primaryOutput.matches(alt) || alt.matches(st.recipe.primaryOutput))) {
                        return true;
                    }
                }
            }
            return false;
        }

        /**
         * [FIX-033b]：当新建的 {@code <= 1000 mB} 单单元产液阶段存在配方最小粒度超产（如熔化 1 锭产 144 mB，或产 576 mB 而固化仅需 144 mB）时，
         * 按流体固化机整只 UFC 一次性倾倒会被连续固化的最大整数倍吞吐量预先从虚拟库存锁定超产余液，防止后续工序误将其当作独立可用流体双花。
         */
        private void reserveSingleCellOverproductionForSolidifier(int stageStart,
                                                                  IngredientSpec spec,
                                                                  int totalRequired,
                                                                  int batchFluid,
                                                                  Map<ItemKey, Integer> reservedForStage) {
            if (batchFluid <= 0) return;
            for (int i = stageStart; i < stages.size(); i++) {
                RawStage st = stages.get(i);
                if (!st.recipe.primaryOutput.isFluid()
                        || st.expectedOutputCount <= totalRequired
                        || st.expectedOutputCount > 1000) {
                    continue;
                }
                for (ItemKey alt : spec.alternatives) {
                    if (st.recipe.primaryOutput.matches(alt) || alt.matches(st.recipe.primaryOutput)) {
                        int maxSwallowed = Math.min(st.expectedOutputCount, (1000 / batchFluid) * batchFluid);
                        int extraToReserve = Math.max(0, maxSwallowed - totalRequired);
                        if (extraToReserve > 0) {
                            int avail = getAvailableStockForCurrentLock(st.recipe.primaryOutput);
                            int lockAmt = Math.min(avail, extraToReserve);
                            if (lockAmt > 0) {
                                consumeStockForCurrentLock(st.recipe.primaryOutput, lockAmt);
                                reservedForStage.merge(st.recipe.primaryOutput, lockAmt, Integer::sum);
                            }
                        }
                        break;
                    }
                }
            }
        }

        private void markExactSmallFluidProducers(int stageStart, IngredientSpec spec) {
            for (int i = stageStart; i < stages.size(); i++) {
                RawStage st = stages.get(i);
                if (st.recipe.primaryOutput.isFluid() && st.expectedOutputCount <= 1000) {
                    for (ItemKey alt : spec.alternatives) {
                        if (st.recipe.primaryOutput.matches(alt) || alt.matches(st.recipe.primaryOutput)) {
                            st.keepUnmerged = true;
                            break;
                        }
                    }
                }
            }
        }

        /**
         * 尝试绕过现有的 {@code > 1000L} 大宗流体库存（或其他工序产出的单只 UFC 余量），单独拆分出一个精确的 {@code <= 1000L} 上游小批量流体生产阶段，
         * 使需要例如 144L 珍贵熔融金属的流体固化机能够拿到专属的 144L 通用流体单元，实现零浪费、零抢液、零人工干预。
         */
        private RecipeTreeNode tryProduceDedicatedSmallFluidBatch(IngredientSpec spec, int totalRequired, int batchFluid, int depth,
                                                                  Set<ItemKey> visiting,
                                                                  Map<ItemKey, Integer> consumedForStage,
                                                                  Map<ItemKey, Integer> reservedForStage,
                                                                  Set<Integer> explicitDepsForStage) {
            List<ItemKey> orderedAlts = orderCraftableAlternatives(
                    spec.alternatives, totalRequired, consumedForStage, visiting);
            int triedAlts = 0;
            for (ItemKey alt : orderedAlts) {
                if (triedAlts++ >= MAX_CRAFT_ALTS_PER_INGREDIENT) break;
                Snapshot snap = new Snapshot(this);
                int stageStart = stages.size();
                RecipeTreeNode sub = produce(alt, totalRequired, depth, visiting);
                if (sub != null && stages.size() > stageStart) {
                    ItemKey producedKey = sub.item;
                    int dedicatedStageIdx = -1;
                    for (int i = stages.size() - 1; i >= stageStart; i--) {
                        RawStage candidate = stages.get(i);
                        if ((candidate.recipe.primaryOutput.matches(producedKey) || producedKey.matches(candidate.recipe.primaryOutput))
                                && candidate.expectedOutputCount >= totalRequired
                                && candidate.expectedOutputCount <= 1000) {
                            dedicatedStageIdx = i;
                            break;
                        }
                    }
                    int have = getAvailableStockForCurrentLock(producedKey);
                    if (dedicatedStageIdx >= 0 && have >= totalRequired) {
                        RawStage dedicated = stages.get(dedicatedStageIdx);
                        dedicated.keepUnmerged = true;
                        explicitDepsForStage.add(dedicatedStageIdx);
                        consumeStockForCurrentLock(producedKey, totalRequired);
                        consumedForStage.merge(producedKey, totalRequired, Integer::sum);
                        reservedForStage.merge(producedKey, totalRequired, Integer::sum);
                        // FIX-033b：同步预留单只专属 UFC 中会被高速流体固化机一并吞掉的整数倍超产余液
                        if (batchFluid > 0 && dedicated.expectedOutputCount > totalRequired) {
                            int maxSwallowed = Math.min(dedicated.expectedOutputCount, (1000 / batchFluid) * batchFluid);
                            int extraToReserve = Math.min(getAvailableStockForCurrentLock(producedKey),
                                    Math.max(0, maxSwallowed - totalRequired));
                            if (extraToReserve > 0) {
                                consumeStockForCurrentLock(producedKey, extraToReserve);
                                reservedForStage.merge(producedKey, extraToReserve, Integer::sum);
                            }
                        }
                        return sub;
                    }
                }
                snap.restore(this);
                if (searchNodes > MAX_SEARCH_NODES) break;
            }
            return null;
        }

        private RecipeTreeNode satisfyBufferedBulkFluid(IngredientSpec spec, int totalRequired, int roundedFluidReq,
                                                        int depth, Set<ItemKey> visiting,
                                                        Map<ItemKey, Integer> consumedForStage,
                                                        Map<ItemKey, Integer> reservedForStage) {
            if (roundedFluidReq > totalRequired) {
                Snapshot bufSnap = new Snapshot(this);
                Map<ItemKey, Integer> bufConsumed = new LinkedHashMap<>();
                Map<ItemKey, Integer> bufReserved = new LinkedHashMap<>();
                RecipeTreeNode buffered = satisfyConsumedIngredient(spec, roundedFluidReq, depth, visiting, bufConsumed, bufReserved);
                if (buffered != null) {
                    // 在规划器虚拟库存与 FIFO 批次依赖中预留完整的可固化流体量，
                    // 而机器执行阶段本身仅要求倾倒 totalRequired 的实际需求量！
                    for (Map.Entry<ItemKey, Integer> ce : bufConsumed.entrySet()) {
                        consumedForStage.merge(ce.getKey(), Math.min(ce.getValue(), totalRequired), Integer::sum);
                    }
                    for (Map.Entry<ItemKey, Integer> re : bufReserved.entrySet()) {
                        reservedForStage.merge(re.getKey(), re.getValue(), Integer::sum);
                    }
                    return buffered;
                }
                bufSnap.restore(this);
            }
            return satisfyConsumedIngredient(spec, totalRequired, depth, visiting, consumedForStage, reservedForStage);
        }

        private boolean isReservedTool(ItemKey concrete) {
            // FIX-033a：一切可复用模具、压模机模头、匠魂金属铸模与 AE2 压印模板均强制保底留存 1 件，禁止被消耗性工序吞掉
            if (isProtectedReusableMoldShapeOrTool(concrete)) {
                return true;
            }
            for (ItemKey t : reservedTools) {
                if (concrete.matches(t) || t.matches(concrete)) return true;
            }
            return false;
        }

        /**
         * 对常规非聚合物金属锭通过流体固化器铸锭（当 t=0 初始库存并无现成熔融金属时）施加 +320 绕路惩罚，
         * 确保常规金属优先走熔炉/高炉/合金炉直炼，同时完整保留橡胶/聚乙烯/硅橡胶棒的正统流体固化路线。
         */
        private int fluidSolidifierIngotDetourPenalty(CandidateOption opt, int neededCount) {
            if (opt == null || opt.recipe == null || !"gt.recipe.fluidsolidifier".equals(opt.recipe.machineId)) {
                return 0;
            }
            if (!isStandardMetalIngotKey(opt.recipe.primaryOutput)) {
                return 0;
            }
            int safeBatches = (Math.max(1, neededCount) + Math.max(1, opt.recipe.primaryOutputCount) - 1)
                    / Math.max(1, opt.recipe.primaryOutputCount);
            for (IngredientSpec sp : opt.recipe.inputs) {
                if (sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
                ItemKey first = sp.alternatives.get(0);
                if (first != null && first.isFluid()) {
                    if (InGameRecipeSource.isPolymerOrRubberFluidName(first.getFluidName())) {
                        return 0; // 橡胶棒 / 聚乙烯棒 / 硅橡胶棒的正统生产路线正是流体固化机！
                    }
                    int reqMb = Math.max(1, sp.count * safeBatches);
                    int initHave = 0;
                    for (Map.Entry<ItemKey, Integer> e : initialStock.entrySet()) {
                        if (e.getKey() != null && e.getValue() != null && e.getValue() > 0 && e.getKey().matches(first)) {
                            initHave += e.getValue();
                        }
                    }
                    if (initHave < reqMb) {
                        return 320;
                    }
                }
            }
            return 0;
        }

        private RecipeTreeNode satisfyConsumedIngredient(IngredientSpec spec, int totalRequired, int depth,
                                                         Set<ItemKey> visiting,
                                                         Map<ItemKey, Integer> consumedForStage,
                                                         Map<ItemKey, Integer> reservedForStage) {
            return satisfyConsumedIngredient(spec, totalRequired, depth, visiting, consumedForStage, reservedForStage,
                    false, 1, 0, 0, Integer.MAX_VALUE);
        }

        private RecipeTreeNode satisfyConsumedIngredient(IngredientSpec spec, int totalRequired, int depth,
                                                         Set<ItemKey> visiting,
                                                         Map<ItemKey, Integer> consumedForStage,
                                                         Map<ItemKey, Integer> reservedForStage,
                                                         boolean forbidChiselChild) {
            return satisfyConsumedIngredient(spec, totalRequired, depth, visiting, consumedForStage, reservedForStage,
                    forbidChiselChild, 1, 0, 0, Integer.MAX_VALUE);
        }

        /**
         * 满足消耗性配料需求：支持 {@code forbidChiselChild} 禁止二跳凿子、遵循当前物理冶炼炉库存锁，
         * 并通过 {@link OreDictVariantQuantizationPolicy} 强制机器固体配料按整批消耗量对齐且绝不撑爆单方块物理输入槽（FIX-039）。
         */
        private RecipeTreeNode satisfyConsumedIngredient(IngredientSpec spec, int totalRequired, int depth,
                                                         Set<ItemKey> visiting,
                                                         Map<ItemKey, Integer> consumedForStage,
                                                         Map<ItemKey, Integer> reservedForStage,
                                                         boolean forbidChiselChild,
                                                         int quantumUnit,
                                                         int remainingOtherSolidSpecs,
                                                         int requiredToolsCount,
                                                         int stationSolidSlotCap) {
            boolean isFluidSpec = !spec.alternatives.isEmpty() && spec.alternatives.get(0).isFluid();
            Snapshot preStockSnap = new Snapshot(this);
            Map<ItemKey, Integer> preConsumedCopy = new LinkedHashMap<>(consumedForStage);
            Map<ItemKey, Integer> preReservedCopy = new LinkedHashMap<>(reservedForStage);

            int remaining = totalRequired;
            ItemKey lastUsedKey = null;
            ItemKey singleStockKey = null;
            int stockVariantsUsedForSpec = 0;

            List<ItemKey> stockOrder = orderStockAlternatives(spec.alternatives, totalRequired, visiting);
            if (isFluidSpec && stockOrder.size() > 1) {
                // GT 的同一输入槽可用不同流体，但槽内只能放一种。每次用一种流体满足整单，失败后再换。
                int tried = 0;
                for (ItemKey fluid : stockOrder) {
                    if (!fluid.isFluid() || matchesAnyVisiting(fluid, visiting)) continue;
                    if (++tried > MAX_CRAFT_ALTS_PER_INGREDIENT || searchNodes > MAX_SEARCH_NODES) break;
                    RecipeTreeNode result = satisfyConsumedIngredient(IngredientSpec.consumed(fluid, spec.count),
                            totalRequired, depth, visiting, consumedForStage, reservedForStage, forbidChiselChild);
                    if (result != null) return result;
                    preStockSnap.restore(this);
                    consumedForStage.clear();
                    consumedForStage.putAll(preConsumedCopy);
                    reservedForStage.clear();
                    reservedForStage.putAll(preReservedCopy);
                }
                return null;
            }
            // FIX-039 优先快速路径：在机器配料场景下，若库存中已存在任一单一具体物品变体可独立覆盖完整 totalRequired，直接一次性锁定该变体
            if (!isFluidSpec && (quantumUnit > 1 || stationSolidSlotCap < Integer.MAX_VALUE)) {
                for (ItemKey alt : stockOrder) {
                    for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                        ItemKey concrete = e.getKey();
                        if (e.getValue() <= 0 || !concrete.matches(alt) || matchesAnyVisiting(concrete, visiting)) {
                            continue;
                        }
                        int avail = getAvailableStockForCurrentLock(concrete) - (isReservedTool(concrete) ? 1 : 0);
                        if (avail >= totalRequired) {
                            consumeStockForCurrentLock(concrete, totalRequired);
                            baseUsed.merge(concrete, totalRequired, Integer::sum);
                            consumedForStage.merge(concrete, totalRequired, Integer::sum);
                            reservedForStage.merge(concrete, totalRequired, Integer::sum);
                            return RecipeTreeNode.fromStock(concrete, totalRequired, false);
                        }
                    }
                }
            }

            for (ItemKey alt : stockOrder) {
                if (remaining <= 0) break;
                List<ItemKey> matchingKeys = new ArrayList<>();
                for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                    // Bug #2：严禁直接从现有库存中消耗当前正处于递归栈 `visiting` 中的祖先目标物品
                    // （阻断诸如“圆石 -> 锻造锤敲石头 -> 熔炉烧库存里的圆石”这类库存自循环！）。
                    if (e.getValue() > 0 && e.getKey().matches(alt) && !matchesAnyVisiting(e.getKey(), visiting)) {
                        matchingKeys.add(e.getKey());
                    }
                }
                for (ItemKey concrete : matchingKeys) {
                    // 按当前激活的物理冶炼炉锁与祖先递归防自噬约束查询并扣减库存（FIX-018 / FIX-037）
                    int have = getAvailableStockForCurrentLock(concrete, visiting);
                    int reserve = isReservedTool(concrete) ? 1 : 0;
                    int avail = have - reserve;
                    if (avail <= 0) continue;
                    // FIX-039：按单次配方整批粒度向下取整，严禁混入不足 1 批的残余零头（如单批需 4x 电阻时跳过库存仅剩的 2x 电阻）
                    int take = OreDictVariantQuantizationPolicy.quantizeTakeToWholeBatches(avail, remaining, quantumUnit);
                    if (take <= 0) continue;
                    boolean alreadyInStageMap = consumedForStage.getOrDefault(concrete, 0) > 0;
                    if (!isFluidSpec && stockVariantsUsedForSpec >= 1 && !alreadyInStageMap
                            && !OreDictVariantQuantizationPolicy.canFitAdditionalSolidVariantInStage(
                                    countDistinctSolidKeys(consumedForStage), remainingOtherSolidSpecs,
                                    requiredToolsCount, stationSolidSlotCap)) {
                        continue;
                    }
                    consumeStockForCurrentLock(concrete, take);
                    baseUsed.merge(concrete, take, Integer::sum);
                    consumedForStage.merge(concrete, take, Integer::sum);
                    reservedForStage.merge(concrete, take, Integer::sum);
                    if (!alreadyInStageMap) {
                        stockVariantsUsedForSpec++;
                        singleStockKey = (stockVariantsUsedForSpec == 1) ? concrete : null;
                    }
                    lastUsedKey = concrete;
                    remaining -= take;
                    if (remaining <= 0) break;
                }
            }

            int takenFromStock = totalRequired - remaining;
            if (remaining <= 0) {
                return RecipeTreeNode.fromStock(lastUsedKey != null ? lastUsedKey : firstOrPlaceholder(spec), totalRequired, false);
            }

            // 综合钉选、同阶段兄弟配料子材质亲和度与一步前瞻库存就绪度对可合成矿辞替代项排序，并向下传递凿子禁令
            List<ItemKey> orderedAlts = orderCraftableAlternatives(
                    spec.alternatives, remaining, consumedForStage, visiting);
            int triedAlts = 0;
            for (ItemKey alt : orderedAlts) {
                if (triedAlts++ >= MAX_CRAFT_ALTS_PER_INGREDIENT) break;
                Snapshot snap = new Snapshot(this);
                // FIX-039：若已从库存暂扣了部分旧变体（如 4x 电阻），但当前机器已无多余物理输入槽容纳第 2 种变体（如 6 槽电路组装机），
                // 则在尝试合成异种变体（如贴片电阻）前先回退库存暂扣，改为直接完整合成 totalRequired 的单一变体！
                boolean differentFromSingleStock = takenFromStock > 0
                        && (singleStockKey == null || !alt.equals(singleStockKey));
                boolean noRoomForSecondVariant = !isFluidSpec
                        && differentFromSingleStock
                        && consumedForStage.getOrDefault(alt, 0) <= 0
                        && !OreDictVariantQuantizationPolicy.canFitAdditionalSolidVariantInStage(
                                countDistinctSolidKeys(consumedForStage), remainingOtherSolidSpecs,
                                requiredToolsCount, stationSolidSlotCap);
                if (noRoomForSecondVariant) {
                    preStockSnap.restore(this);
                    consumedForStage.clear();
                    consumedForStage.putAll(preConsumedCopy);
                    reservedForStage.clear();
                    reservedForStage.putAll(preReservedCopy);
                    RecipeTreeNode fullSub = produce(alt, totalRequired, depth, visiting, forbidChiselChild);
                    if (fullSub != null) {
                        ItemKey producedKey = fullSub.item;
                        int have = getAvailableStockForCurrentLock(producedKey);
                        if (have >= totalRequired) {
                            consumeStockForCurrentLock(producedKey, totalRequired);
                            consumedForStage.merge(producedKey, totalRequired, Integer::sum);
                            reservedForStage.merge(producedKey, totalRequired, Integer::sum);
                            return fullSub;
                        }
                    }
                    snap.restore(this);
                    consumedForStage.clear();
                    consumedForStage.putAll(preConsumedCopy);
                    if (singleStockKey != null && takenFromStock > 0) {
                        consumedForStage.merge(singleStockKey, takenFromStock, Integer::sum);
                    }
                    reservedForStage.clear();
                    reservedForStage.putAll(preReservedCopy);
                    if (singleStockKey != null && takenFromStock > 0) {
                        reservedForStage.merge(singleStockKey, takenFromStock, Integer::sum);
                    }
                    if (searchNodes > MAX_SEARCH_NODES) break;
                    continue;
                }

                RecipeTreeNode sub = produce(alt, remaining, depth, visiting, forbidChiselChild);
                if (sub != null) {
                    ItemKey producedKey = sub.item;
                    int have = getAvailableStockForCurrentLock(producedKey);
                    // FIX-039：若新合成批次产出的变体数量本身已 >= totalRequired（如 1 批贴片电阻直接产出 16x），
                    // 自动退回先前从库存暂扣的异种旧变体，统一采用新合成的单一纯净变体以避免无谓占用第 2 个输入槽
                    if (!isFluidSpec
                            && singleStockKey != null
                            && OreDictVariantQuantizationPolicy.shouldCoalesceStockIntoCraftedVariant(
                                    takenFromStock, totalRequired, have, producedKey.equals(singleStockKey))) {
                        FluidContainerStockMirrorPolicy.refundMirroredSolidConsumption(
                                stock, mirroredContainers, singleStockKey, takenFromStock,
                                preStockSnap.mirroredContainers.getOrDefault(singleStockKey, 0));
                        subtractOrRemoveKey(baseUsed, singleStockKey, takenFromStock);
                        subtractOrRemoveKey(consumedForStage, singleStockKey, takenFromStock);
                        subtractOrRemoveKey(reservedForStage, singleStockKey, takenFromStock);
                        consumeStockForCurrentLock(producedKey, totalRequired);
                        consumedForStage.merge(producedKey, totalRequired, Integer::sum);
                        reservedForStage.merge(producedKey, totalRequired, Integer::sum);
                        return sub;
                    }
                    boolean addsExtraSolidSlot = !isFluidSpec
                            && takenFromStock > 0
                            && consumedForStage.getOrDefault(producedKey, 0) <= 0;
                    boolean fitsMachineSlots = !addsExtraSolidSlot
                            || OreDictVariantQuantizationPolicy.canFitAdditionalSolidVariantInStage(
                                    countDistinctSolidKeys(consumedForStage), remainingOtherSolidSpecs,
                                    requiredToolsCount, stationSolidSlotCap);
                    if (have >= remaining && fitsMachineSlots) {
                        consumeStockForCurrentLock(producedKey, remaining);
                        consumedForStage.merge(producedKey, remaining, Integer::sum);
                        reservedForStage.merge(producedKey, remaining, Integer::sum);
                        if (takenFromStock > 0) {
                            return new RecipeTreeNode(
                                    producedKey, totalRequired, takenFromStock, sub.craftedCount,
                                    sub.recipe, sub.station, sub.batches, false, false,
                                    sub.statusNote + " (" + RtsI18n.trf("gtnhrts.plan.plus_stock", "+%d stock", takenFromStock) + ")", sub.children);
                        }
                        return sub;
                    }
                }
                snap.restore(this);
                if (searchNodes > MAX_SEARCH_NODES) break;
            }

            // 跨多种合法替代材料拼凑部分批次（例如：1 个橡木原木 + 1 个白桦原木 -> 合成木板；机器配料按整批 quantumUnit 对齐并受输入槽容量约束）
            if (remaining >= Math.max(1, quantumUnit) && remaining > 1 && orderedAlts.size() > 1 && searchNodes <= MAX_SEARCH_NODES) {
                Snapshot splitOuter = new Snapshot(this);
                Map<ItemKey, Integer> splitConsumedBackup = new LinkedHashMap<>(consumedForStage);
                Map<ItemKey, Integer> splitReservedBackup = new LinkedHashMap<>(reservedForStage);
                int splitRemaining = remaining;
                int splitVariantsUsed = stockVariantsUsedForSpec;
                List<RecipeTreeNode> splitNodes = new ArrayList<>();
                ItemKey firstSplitKey = null;
                int splitTried = 0;
                int minProbeUnit = Math.max(1, quantumUnit);
                for (ItemKey alt : orderedAlts) {
                    if (splitRemaining <= 0 || splitTried++ >= MAX_CRAFT_ALTS_PER_INGREDIENT || searchNodes > MAX_SEARCH_NODES) {
                        break;
                    }
                    // 分批拼凑多替代项时同样遵循当前物理冶炼炉库存锁、禁止二跳凿子约束以及机器物理输入槽容量上限
                    int priorHave = getAvailableStockForCurrentLock(alt);
                    Snapshot minSnap = new Snapshot(this);
                    RecipeTreeNode probeNode = produce(alt, minProbeUnit, depth, visiting, forbidChiselChild);
                    if (probeNode == null) {
                        minSnap.restore(this);
                        continue;
                    }
                    ItemKey producedKey = probeNode.item;
                    boolean alreadyInMap = consumedForStage.getOrDefault(producedKey, 0) > 0;
                    if (!isFluidSpec && splitVariantsUsed >= 1 && !alreadyInMap
                            && !OreDictVariantQuantizationPolicy.canFitAdditionalSolidVariantInStage(
                                    countDistinctSolidKeys(consumedForStage), remainingOtherSolidSpecs,
                                    requiredToolsCount, stationSolidSlotCap)) {
                        minSnap.restore(this);
                        continue;
                    }
                    int availAfterOne = getAvailableStockForCurrentLock(producedKey)
                            - (producedKey.equals(alt) ? priorHave : 0)
                            - (isReservedTool(producedKey) ? 1 : 0);
                    if (availAfterOne <= 0) {
                        availAfterOne = getAvailableStockForCurrentLock(producedKey);
                    }
                    if (availAfterOne < minProbeUnit) {
                        minSnap.restore(this);
                        continue;
                    }
                    RecipeTreeNode chosenNode = probeNode;
                    int want = Math.min(splitRemaining, availAfterOne);
                    if (availAfterOne < splitRemaining) {
                        // 向上指数倍增探测直至 splitRemaining，保留最大的合法 Snapshot 快照
                        int bestStep = Math.max(availAfterOne, minProbeUnit);
                        Snapshot bestSnap = new Snapshot(this);
                        int probeAmt = Math.min(splitRemaining, Math.max(bestStep + minProbeUnit, bestStep * 2));
                        for (int p = 0; p < 5 && probeAmt <= splitRemaining; p++) {
                            minSnap.restore(this);
                            // 指数倍增试探当前替代项在冶炼炉锁与凿子禁令约束下的最大可产出数量
                            RecipeTreeNode cand = produce(alt, probeAmt, depth, visiting, forbidChiselChild);
                            int candHave = cand != null ? getAvailableStockForCurrentLock(cand.item) : 0;
                            if (cand != null && candHave >= probeAmt) {
                                chosenNode = cand;
                                producedKey = cand.item;
                                bestStep = probeAmt;
                                bestSnap = new Snapshot(this);
                                if (probeAmt >= splitRemaining) break;
                                probeAmt = Math.min(splitRemaining, probeAmt * 2);
                            } else {
                                break;
                            }
                        }
                        bestSnap.restore(this);
                        // 按最优倍增快照还原后，在当前冶炼炉锁下核算并扣减实际可取用的产出量
                        want = Math.min(splitRemaining, getAvailableStockForCurrentLock(producedKey));
                    }
                    int curHave = getAvailableStockForCurrentLock(producedKey);
                    int take = OreDictVariantQuantizationPolicy.quantizeTakeToWholeBatches(
                            Math.min(want, curHave), splitRemaining, quantumUnit);
                    if (take <= 0) {
                        minSnap.restore(this);
                        continue;
                    }
                    consumeStockForCurrentLock(producedKey, take);
                    consumedForStage.merge(producedKey, take, Integer::sum);
                    reservedForStage.merge(producedKey, take, Integer::sum);
                    if (!alreadyInMap) {
                        splitVariantsUsed++;
                    }
                    splitNodes.add(chosenNode);
                    if (firstSplitKey == null) firstSplitKey = producedKey;
                    splitRemaining -= take;
                }
                if (splitRemaining <= 0 && !splitNodes.isEmpty()) {
                    return new RecipeTreeNode(
                            firstSplitKey != null ? firstSplitKey : firstOrPlaceholder(spec),
                            totalRequired, takenFromStock, totalRequired - takenFromStock,
                            splitNodes.get(0).recipe, splitNodes.get(0).station,
                            splitNodes.stream().mapToInt(n -> n.batches).sum(),
                            false, false,
                            splitNodes.get(0).statusNote, splitNodes);
                }
                // 多替代项分批拼凑未能凑满总需求时，一并无损回滚本阶段输入与预留快照（FIX-039）
                splitOuter.restore(this);
                consumedForStage.clear();
                consumedForStage.putAll(splitConsumedBackup);
                reservedForStage.clear();
                reservedForStage.putAll(splitReservedBackup);
            }

            recordFailure(depth, new ProductionPlan.MissingRequirement(
                    firstOrPlaceholder(spec), remaining,
                    RtsI18n.tr("gtnhrts.plan.insufficient_material", "Insufficient base material or missing intermediate machine")));
            return null;
        }

        /** 从数量映射表中安全扣减 {@code amount}，若扣减后不大于 0 则直接移除该键以免残留零计数占位（FIX-039）。 */
        private static void subtractOrRemoveKey(Map<ItemKey, Integer> map, ItemKey key, int amount) {
            if (map == null || key == null || amount <= 0) return;
            Integer cur = map.get(key);
            if (cur == null) return;
            int next = cur - amount;
            if (next <= 0) {
                map.remove(key);
            } else {
                map.put(key, next);
            }
        }

        RecipeTreeNode buildDiagnosticTree(ItemKey target, int neededCount, int depth, Set<ItemKey> visiting) {
            return buildDiagnosticTree(target, neededCount, depth, visiting, false, new LinkedHashMap<>(this.stock));
        }

        RecipeTreeNode buildDiagnosticTree(ItemKey target, int neededCount, int depth, Set<ItemKey> visiting,
                                           boolean asCatalyst, Map<ItemKey, Integer> diagStock) {
            return buildDiagnosticTree(target, neededCount, depth, visiting, asCatalyst, diagStock, false);
        }

        RecipeTreeNode buildDiagnosticTree(ItemKey target, int neededCount, int depth, Set<ItemKey> visiting,
                                           boolean asCatalyst, Map<ItemKey, Integer> diagStock,
                                           boolean forbidChiselRecipes) {
            if (depth == 0) {
                // 诊断树根节点初始化：确保局部固有波次就绪，重置本次诊断的节点/环路预算与可达记忆集，并建立诊断库存流体镜像账本（FIX-027 / FIX-037）
                ensureLocalIntrinsicWaves(target);
                this.diagNodes = 0;
                this.diagCycleOps = 0;
                this.diagStartNs = System.nanoTime();
                this.diagMirroredContainers = FluidContainerStockMirrorPolicy.initMirroredContainerCounts(diagStock);
            }
            this.diagNodes++;
            int have = takeOrCountDiagnosticStock(diagStock, target, neededCount, depth > 0 && !asCatalyst, asCatalyst);
            if (depth > 0 && have >= neededCount) {
                return RecipeTreeNode.fromStock(target, neededCount, asCatalyst);
            }
            long diagElapsedMs = (System.nanoTime() - this.diagStartNs) / 1_000_000L;
            if (depth > 0 && DiagnosticBudgetPolicy.isDiagnosticBudgetExceeded(this.diagNodes, diagElapsedMs)) {
                // 索引里没有产出配方的材料可以直接报现货缺口，不必再展开依赖。
                List<RecipeStep> indexed = recipesFor(target);
                if (indexed == null || indexed.isEmpty()) {
                    return RecipeTreeNode.missingLeaf(target, neededCount, have, asCatalyst,
                            RtsI18n.trf("gtnhrts.plan.need_have", "Need %d (have %d)", neededCount, have));
                }
                return RecipeTreeNode.unverifiedLeaf(target, neededCount, have, asCatalyst);
            }
            if (depth >= MAX_DIAGNOSTIC_DEPTH || matchesAnyVisiting(target, visiting)) {
                return RecipeTreeNode.unverifiedLeaf(target, neededCount, have, asCatalyst);
            }
            String pinned = lookupPinned(target);
            List<RecipeStep> candidates = recipesFor(target);
            if (candidates == null || candidates.isEmpty()) {
                if (pinned != null) return RecipeTreeNode.missingLeaf(target, neededCount, have, asCatalyst, unavailablePinReason());
                return RecipeTreeNode.missingLeaf(target, neededCount, have, asCatalyst,
                        asCatalyst
                                ? RtsI18n.tr("gtnhrts.plan.missing_tool_short", "Missing tool/catalyst")
                                : RtsI18n.trf("gtnhrts.plan.need_have", "Need %d (have %d)", neededCount, have));
            }

            int toProduce = depth == 0 ? neededCount : Math.max(1, neededCount - have);
            // 诊断树先过滤二跳凿子配方与不匹配产物，再严格执行用户钉选过滤，最后做 O(1) 直接自环粗筛（二阶环路延迟到排序后按 Top-K 校验）
            List<RecipeStep> targetCandidates = new ArrayList<>(candidates.size());
            for (RecipeStep s : candidates) {
                if (forbidChiselRecipes && s.kind == RecipeStep.Kind.CHISEL) continue;
                if (matchesTargetOrToolFamily(s.primaryOutput, target)) {
                    targetCandidates.add(s);
                }
            }
            targetCandidates = applyStrictPinFilter(targetCandidates, pinned);
            if (pinned != null && targetCandidates.isEmpty()) {
                return RecipeTreeNode.missingLeaf(target, neededCount, have, asCatalyst, unavailablePinReason());
            }

            List<CandidateOption> all = new ArrayList<>(targetCandidates.size());
            Set<ItemKey> ancestors = new HashSet<>(visiting);
            ancestors.add(target);
            for (RecipeStep s : targetCandidates) {
                int rd = reachability != null ? reachability.getRecipeDepth(s) : 0;
                int estBatches = batchesFor(s, toProduce);
                // 诊断和实际取料一样，不能消耗正在制作的祖先物品来补足自身。
                if (hasImmediateCycleInput(s, estBatches, ancestors)) continue;
                CandidateOption opt = new CandidateOption(
                        s, findBestStationFor(s), estBatches, rd >= 0 ? rd : 999);
                opt.stockReadiness = scoreDiagnosticStockReadiness(s, estBatches, diagStock);
                opt.cost = OrderCost.estimate(opt);
                all.add(opt);
            }
            if (all.isEmpty()) {
                return RecipeTreeNode.missingLeaf(target, neededCount, have, asCatalyst,
                        asCatalyst
                                ? RtsI18n.tr("gtnhrts.plan.missing_tool_short", "Missing tool/catalyst")
                                : RtsI18n.trf("gtnhrts.plan.need_have", "Need %d (have %d)", neededCount, have));
            }

            // 当 depth > 0、未被用户显式钉选、且库存中完全没有任何非回收类的上游合成原料时，在规范化基础材料处停止下钻
            // （例如铁锭、黄铜锭、青铜锭、红石、原木、圆石）—— 使板材/导线/外壳的诊断树干净地收敛到“缺失某某金属锭”，
            // 而不是把缺失的黄铜锭进一步拆成“缺失 90 个黄铜粒”或“缺失 1 个黄铜块”！
            if (depth > 0 && !asCatalyst && (pinned == null || pinned.isEmpty()) && isCanonicalBaseMaterial(target)) {
                boolean hasStockBackedSynthesis = false;
                for (CandidateOption o : all) {
                    if (o.recipe.isRecycle || isTrivialStorageUnpackOrNuggetRecipe(o.recipe)) continue;
                    boolean stOk = o.station != null
                            || o.recipe.kind == RecipeStep.Kind.CRAFTING_2X2
                            || o.recipe.kind == RecipeStep.Kind.CHISEL;
                    if (stOk && (o.reachDepth < 999 || o.stockReadiness >= 60)) {
                        hasStockBackedSynthesis = true;
                        break;
                    }
                }
                if (!hasStockBackedSynthesis) {
                    return RecipeTreeNode.missingLeaf(target, neededCount, have, false,
                            RtsI18n.trf("gtnhrts.plan.need_have", "Need %d (have %d)", neededCount, have));
                }
            }

            // Bug #19 & FIX-013 & FIX-027：在诊断树中先以 O(1) 准则完成全候选排序，再仅对排在前列的首选候选做 2-ply 祖先环路检验，
            // 彻底消除对每节点全部 60+ 候选逐一做深层二阶展开造成的指数级卡死（[BUG-026]），
            // 同时在缺机器分支中将单方块可运行的单流体配方排在多流体（需多方块工业机器）配方之前（[BUG-027]）。
            if (all.size() > 1) prepareRanks(all, target, pinned, visiting, diagStock, true);
            Comparator<CandidateOption> availability = BASE_RANK
                    .thenComparingInt(o -> ((o.station != null
                            || o.recipe.kind == RecipeStep.Kind.CRAFTING_2X2
                            || o.recipe.kind == RecipeStep.Kind.CHISEL) && o.reachDepth < 999)
                            ? 0 : ((o.stockReadiness >= 140) ? 1 : 2))
                    .thenComparingInt(o -> (o.station != null || o.recipe.kind == RecipeStep.Kind.CRAFTING_2X2 || o.recipe.kind == RecipeStep.Kind.CHISEL) ? 0 : 1)
                    .thenComparingInt(o -> o.readyFromStock ? 0 : 1)
                    .thenComparingInt(o -> (countDistinctFluidInputs(o.recipe) > 1 || countDistinctFluidOutputs(o.recipe) > 1) ? 1 : 0)
                    .thenComparingInt(o -> o.reachDepth < 999 ? 0 : 1);
            all.sort(availability
                    // 缺料时，优先解释当前机器能走、且与本阶段任务材料吻合的路线。
                    .thenComparingInt(o -> -o.questScore)
                    .thenComparingInt(o -> effectiveDepth(o) * 100 - o.stockReadiness)
                    .thenComparingInt(o -> (o.reachDepth >= 999 && o.stockReadiness == 0 && hasStrippedWoodInput(o.recipe)) ? 1 : 0)
                    .thenComparingInt(o -> kindPriority(o.recipe.kind))
                    .thenComparingInt(o -> o.recipe.requiredHeat > 0 ? 1 : 0)
                    .thenComparingInt(o -> o.recipe.minTier)
                    // 用整单成本打破平局。聚乙烯 1 号和 9 号电路单耗相同，但小单用 9 号会多报 7 份原料。
                    .thenComparing(o -> o.cost));

            int checkLimit = Math.min(all.size(), DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_CYCLE_CHECKS_PER_NODE);
            if (target.isFluid() && pinned == null && checkLimit > 1 && all.get(0).reachDepth >= 999) {
                preferStockedFluidFeed(all, checkLimit, availability, ancestors, diagStock);
            }
            CandidateOption best = all.get(0);
            for (int ci = 0; ci < checkLimit; ci++) {
                CandidateOption cand = all.get(ci);
                // 二阶检查可能因上游未展开而失败。缺料树仍应解释聚合所缺的原料。
                if (cand.unstockedRemelt && !best.unstockedRemelt) continue;
                if (canSatisfyStepWithoutAncestorCycle(cand.recipe, cand.batches, target, visiting, diagStock, true)) {
                    best = cand;
                    break;
                }
            }
            RecipeStep recipe = best.recipe;
            boolean stationMissing = best.station == null && recipe.kind != RecipeStep.Kind.CRAFTING_2X2 && recipe.kind != RecipeStep.Kind.CHISEL;
            int batches = best.batches;

            List<RecipeTreeNode> children = new ArrayList<>();
            // 记录同一父配方内前序槽位已选用的具体子类型物品键，供兄弟矿辞槽位保持同木种/同材质亲和一致
            Set<ItemKey> siblingUsedKeys = new HashSet<>();
            boolean anyChildMissing = false;
            // 诊断树下钻浇铸或炉内合金时同步绑定关联物理冶炼炉锁，防止跨炉误算初始熔融流体存量（FIX-018）
            BlockPos3 prevDiagSmelteryLock = this.activeSmelteryLock;
            if (best.station != null) {
                if ((recipe.kind == RecipeStep.Kind.TIC_CASTING_TABLE
                        || recipe.kind == RecipeStep.Kind.TIC_CASTING_BASIN)
                        && best.station.getLinkedSmelteryPos() != null) {
                    this.activeSmelteryLock = best.station.getLinkedSmelteryPos();
                } else if (recipe.kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
                    this.activeSmelteryLock = best.station.pos;
                }
            }
            visiting.add(target);
            try {
                for (IngredientSpec spec : IngredientSpec.allocationOrder(recipe.inputs)) {
                    if (spec.isProgrammedCircuit) continue;
                    ItemKey rep = firstOrPlaceholder(spec);
                    if (spec.nonConsumed) {
                        ItemKey existing = findExistingAlternativeInMap(spec, diagStock);
                        if (existing != null) {
                            children.add(RecipeTreeNode.fromStock(existing, 1, true));
                        } else {
                            // 递归展开缺失的样板/模具/铸模/工具，以揭示真正缺失的底层基础材料！
                            RecipeTreeNode toolDiag = null;
                            ItemKey bestToolAlt = selectDiagnosticAlternative(
                                    spec, 1, visiting, diagStock, siblingUsedKeys, true);
                            if (bestToolAlt != null) {
                                List<RecipeStep> altRecs = recipesFor(bestToolAlt);
                                if (altRecs != null && !altRecs.isEmpty()) {
                                    toolDiag = buildDiagnosticTree(bestToolAlt, 1, depth + 1, visiting, true, diagStock);
                                }
                            }
                            if (toolDiag == null) {
                                toolDiag = RecipeTreeNode.missingLeaf(rep, 1, 0, true,
                                        RtsI18n.tr("gtnhrts.plan.missing_tool_short", "Missing tool/catalyst"));
                            }
                            if (toolDiag.missing) anyChildMissing = true;
                            children.add(toolDiag);
                        }
                    } else {
                        int req = spec.count * batches;
                        if (rep.isFluid() && spec.alternatives.size() > 1) {
                            // 同一流体槽只扣一种库存，避免 1500 L 蒸汽和 500 L IC2 蒸汽被报成 2000 L。
                            ItemKey choice = null;
                            int most = 0;
                            for (ItemKey fluid : spec.alternatives) {
                                int haveFluid = countAvailableInMap(diagStock, fluid, visiting);
                                if (haveFluid > most) {
                                    most = haveFluid;
                                    choice = fluid;
                                }
                                if (most >= req) break;
                            }
                            if (choice == null) choice = selectDiagnosticAlternative(spec, req, visiting, diagStock, siblingUsedKeys, false);
                            if (choice != null) spec = IngredientSpec.consumed(choice, spec.count);
                        }
                        ConsumedStockMatch matched = consumeAnySpecFromDiagnosticStock(spec, req, visiting, diagStock);
                        // 记录当前槽位已消费或下钻选定的具体子材质，供后续兄弟矿辞槽位保持同材质亲和并阻断二跳凿子
                        if (matched.lastKey != null) {
                            siblingUsedKeys.add(matched.lastKey);
                        }
                        if (matched.taken >= req) {
                            children.add(RecipeTreeNode.fromStock(
                                    matched.lastKey != null ? matched.lastKey : rep, req, false));
                        } else {
                            int remReq = req - matched.taken;
                            ItemKey chosenAlt = selectDiagnosticAlternative(
                                    spec, remReq, visiting, diagStock, siblingUsedKeys, false);
                            RecipeTreeNode child = buildDiagnosticTree(
                                    chosenAlt != null ? chosenAlt : rep, remReq, depth + 1, visiting, false,
                                    diagStock, recipe.kind == RecipeStep.Kind.CHISEL);
                            if (child.item != null) {
                                siblingUsedKeys.add(child.item);
                            }
                            if (matched.taken > 0) {
                                child = new RecipeTreeNode(
                                        child.item, req, matched.taken + child.fromStockCount, child.craftedCount,
                                        child.recipe, child.station, child.batches, child.catalyst, child.missing,
                                        child.statusNote, child.children);
                            }
                            if (child.missing) anyChildMissing = true;
                            children.add(child);
                        }
                    }
                }
            } finally {
                visiting.remove(target);
                this.activeSmelteryLock = prevDiagSmelteryLock;
            }

            // 将多产出批次产生的盈余产物（例如只需 2 块木板但 1 原木产 4 木板）记入 diagStock 诊断库存
            int producedTotal = batches * recipe.primaryOutputCount;
            if (!asCatalyst && !stationMissing && !anyChildMissing && producedTotal > toProduce) {
                diagStock.merge(recipe.primaryOutput, producedTotal - toProduce, Integer::sum);
            }
            boolean multiFluidMultiblockReq = countDistinctFluidInputs(recipe) > 1 || countDistinctFluidOutputs(recipe) > 1;
            String note = stationMissing
                    ? RtsI18n.trf("gtnhrts.plan.missing_station_short", "Missing: %s", RtsI18n.machineName(recipe.machineId))
                            + (recipe.minTier > 0 ? " (T" + recipe.minTier + "+)" : "")
                            + (multiFluidMultiblockReq ? RtsI18n.zhEn(" [多流体/需多方块]", " [2+ fluids / Multiblock]") : "")
                            + (recipe.requiredHeat > 0 ? " (" + recipe.requiredHeat + "K)" : "")
                            + (recipe.requiresCleanroom ? " [" + RtsI18n.tr("gtnhrts.cleanroom_short", "CR") + "]" : "")
                    : ((best.station != null ? best.station.displayName : RtsI18n.tr("gtnhrts.station.inv2x2", "Inventory 2x2")) + " x" + batches);
            return new RecipeTreeNode(
                    recipe.primaryOutput, neededCount, Math.min(have, neededCount), producedTotal,
                    recipe, best.station, batches, asCatalyst, stationMissing || anyChildMissing, note, children);
        }

        private static final class ConsumedStockMatch {
            final int taken;
            final ItemKey lastKey;
            ConsumedStockMatch(int taken, ItemKey lastKey) {
                this.taken = taken;
                this.lastKey = lastKey;
            }
        }

        /** 在严格单炉隔离模式下，将诊断库存中的匠魂熔融金属可用量上限截断至当前锁定冶炼炉的初始炉缸实存量（FIX-018）。 */
        private int capDiagnosticStockBySmelteryLock(ItemKey key, int rawDiagAvail) {
            if (rawDiagAvail <= 0 || key == null || !key.isSmelteryFluid()
                    || activeSmelteryLock == null || !strictPerSmelteryFluidStock) {
                return rawDiagAvail;
            }
            Map<ItemKey, Integer> initTank = initialSmelteryFluidStocks.get(activeSmelteryLock);
            int inLockedTank = initTank != null ? initTank.getOrDefault(key, 0) : 0;
            return Math.max(0, Math.min(rawDiagAvail, inLockedTank));
        }

        private int takeOrCountDiagnosticStock(Map<ItemKey, Integer> diagStock, ItemKey target, int needed,
                                               boolean deduct, boolean asCatalyst) {
            if (diagStock == null || target == null) return 0;
            int rem = Math.max(0, needed);
            int totalAvail = 0;
            for (Map.Entry<ItemKey, Integer> e : diagStock.entrySet()) {
                int v = capDiagnosticStockBySmelteryLock(e.getKey(), e.getValue() != null ? e.getValue() : 0);
                if (v <= 0 || !e.getKey().matches(target)) continue;
                int reserve = (!asCatalyst && isReservedTool(e.getKey())) ? 1 : 0;
                int avail = Math.max(0, v - reserve);
                if (avail <= 0) continue;
                totalAvail += avail;
                if (deduct && rem > 0) {
                    int take = Math.min(avail, rem);
                    // 从原始未截断的全局诊断库存值中扣减，并同步核销离散流体容器与虚拟流体的双向镜像额度（FIX-018 / FIX-037）
                    int curRaw = e.getValue() != null ? e.getValue() : 0;
                    e.setValue(Math.max(0, curRaw - take));
                    FluidContainerStockMirrorPolicy.applyMirroredConsumption(
                            diagStock, diagMirroredContainers, e.getKey(), curRaw, take);
                    rem -= take;
                }
            }
            return totalAvail;
        }

        private ConsumedStockMatch consumeAnySpecFromDiagnosticStock(IngredientSpec spec, int needed,
                                                                     Set<ItemKey> visiting,
                                                                     Map<ItemKey, Integer> diagStock) {
            int rem = needed;
            ItemKey lastKey = null;
            // 按诊断库存充足度排序替代项，并在单炉锁与流体镜像防自噬约束下扣减并同步核销双向镜像额度（FIX-018 / FIX-037）
            List<ItemKey> ordered = orderDiagnosticStockAlternatives(spec.alternatives, needed, visiting, diagStock);
            for (ItemKey alt : ordered) {
                if (rem <= 0) break;
                for (Map.Entry<ItemKey, Integer> e : diagStock.entrySet()) {
                    ItemKey ek = e.getKey();
                    int v = capDiagnosticStockBySmelteryLock(ek, e.getValue() != null ? e.getValue() : 0);
                    if (v <= 0 || !ek.matches(alt) || matchesAnyVisiting(ek, visiting)) continue;
                    if (ek.isFluid() && visiting != null && !visiting.isEmpty() && !diagMirroredContainers.isEmpty()) {
                        v = Math.max(0, v - FluidContainerStockMirrorPolicy.computeAncestorLockedFluidMb(
                                ek.getFluidName(), diagMirroredContainers, visiting));
                        if (v <= 0) continue;
                    }
                    int reserve = isReservedTool(ek) ? 1 : 0;
                    int avail = Math.max(0, v - reserve);
                    if (avail <= 0) continue;
                    int take = Math.min(avail, rem);
                    int curRaw = e.getValue() != null ? e.getValue() : 0;
                    e.setValue(Math.max(0, curRaw - take));
                    FluidContainerStockMirrorPolicy.applyMirroredConsumption(
                            diagStock, diagMirroredContainers, ek, curRaw, take);
                    lastKey = ek;
                    rem -= take;
                    if (rem <= 0) break;
                }
            }
            return new ConsumedStockMatch(needed - rem, lastKey);
        }

        /**
         * 为配料替代项按实时库存充足度排序：用户显式钉选优先 -> 单一子类型库存足以覆盖全额需求优先 -> 有部分库存次之。
         */
        private List<ItemKey> orderStockAlternatives(List<ItemKey> alternatives, int totalRequired, Set<ItemKey> visiting) {
            if (alternatives == null || alternatives.size() <= 1) return alternatives;
            List<ItemKey> ordered = new ArrayList<>(alternatives);
            ordered.sort(Comparator
                    .comparingInt((ItemKey alt) -> hasDirectPin(alt) ? 0 : 1)
                    .thenComparingInt(alt -> {
                        int avail = countAvailableInMap(stock, alt, visiting);
                        if (avail >= totalRequired) return 0;
                        if (avail > 0) return 1;
                        return 2;
                    }));
            return ordered;
        }

        /** 为诊断树配料替代项按诊断库存充足度排序，优先消费已有完整存货的具体子材质（避免多木种零散混扣）。 */
        private List<ItemKey> orderDiagnosticStockAlternatives(List<ItemKey> alternatives, int totalRequired,
                                                               Set<ItemKey> visiting, Map<ItemKey, Integer> diagStock) {
            if (alternatives == null || alternatives.size() <= 1) return alternatives;
            List<ItemKey> ordered = new ArrayList<>(alternatives);
            ordered.sort(Comparator
                    .comparingInt((ItemKey alt) -> hasDirectPin(alt) ? 0 : 1)
                    .thenComparingInt(alt -> {
                        int avail = countAvailableInMap(diagStock, alt, visiting);
                        if (avail >= totalRequired) return 0;
                        if (avail > 0) return 1;
                        return 2;
                    }));
            return ordered;
        }

        /** 统计指定库存表中匹配 {@code alt}、不在当前访问栈 {@code visiting} 中且扣除受保护工具与祖先镜像锁后的可用数量。 */
        private int countAvailableInMap(Map<ItemKey, Integer> map, ItemKey alt, Set<ItemKey> visiting) {
            if (map == null || alt == null) return 0;
            Map<ItemKey, Integer> mirrorMap = (map == this.stock) ? this.mirroredContainers : this.diagMirroredContainers;
            int sum = 0;
            for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
                ItemKey ek = e.getKey();
                int v = e.getValue() != null ? e.getValue() : 0;
                if (v <= 0 || !ek.matches(alt) || matchesAnyVisiting(ek, visiting)) continue;
                if (ek.isFluid() && visiting != null && !visiting.isEmpty() && mirrorMap != null && !mirrorMap.isEmpty()) {
                    v = Math.max(0, v - FluidContainerStockMirrorPolicy.computeAncestorLockedFluidMb(
                            ek.getFluidName(), mirrorMap, visiting));
                    if (v <= 0) continue;
                }
                int avail = v - (isReservedTool(ek) ? 1 : 0);
                if (avail > 0) sum += avail;
            }
            return sum;
        }

        /**
         * 为 OreDict 多替代项槽位（如床的 {@code ore:fenceWood}）对可合成候选子类型排序：
         * 1) 用户显式钉选优先；
         * 2) 与当前阶段/已消耗库存同类型材质（如已用樱花木板，则优先樱花木栅栏）且现有原料数量充足的成品优先；
         * 3) 上游一步原料在现有库存中数量充足的成品优先；
         * 4) 最小可达合成深度兜底。
         */
        private List<ItemKey> orderCraftableAlternatives(List<ItemKey> alternatives,
                                                         int needed,
                                                         Map<ItemKey, Integer> siblingConsumed,
                                                         Set<ItemKey> visiting) {
            List<ItemKey> orderedAlts = new ArrayList<>(alternatives);
            if (reachability != null) {
                orderedAlts.removeIf(alt -> !reachability.isReachable(alt));
            }
            if (orderedAlts.size() <= 1) {
                return orderedAlts;
            }
            final Map<ItemKey, Integer> priorityByAlt = new java.util.HashMap<>(orderedAlts.size() * 2);
            for (ItemKey alt : orderedAlts) {
                priorityByAlt.put(alt, scoreAlternativeCraftPriority(alt, needed, siblingConsumed, visiting));
            }
            orderedAlts.sort(Comparator
                    .comparingInt((ItemKey alt) -> hasDirectPin(alt) ? 0 : 1)
                    .thenComparingInt(alt -> -priorityByAlt.getOrDefault(alt, -10000))
                    .thenComparingInt(alt -> reachability != null ? reachability.getDepth(alt) : 0));
            return orderedAlts;
        }

        /**
         * 评估某个可合成矿辞替代子类型（如特定树种的木栅栏）的综合制造优先级得分：
         * 综合考量同阶段已用子材质亲和度、特定子材质原料现成库存/一步可造就绪度以及最短可达深度惩罚。
         */
        private int scoreAlternativeCraftPriority(ItemKey alt,
                                                  int needed,
                                                  Map<ItemKey, Integer> siblingConsumed,
                                                  Set<ItemKey> visiting) {
            if (alt == null || matchesAnyVisiting(alt, visiting)) return -10000;
            List<RecipeStep> recs = recipesFor(alt);
            if (recs == null || recs.isEmpty()) return -10000;
            String altPin = lookupPinned(alt);
            List<RecipeStep> filtered = applyStrictPinFilter(recs, altPin);
            int bestRecScore = -10000;
            int inspected = 0;
            for (RecipeStep r : filtered) {
                if (r.isRecycle || !matchesTargetOrToolFamily(r.primaryOutput, alt)) continue;
                if (reachability != null && reachability.getRecipeDepth(r) < 0) continue;
                if (findBestStationFor(r) == null
                        && r.kind != RecipeStep.Kind.CRAFTING_2X2
                        && r.kind != RecipeStep.Kind.CHISEL) {
                    continue;
                }
                int estBatches = Math.max(1, (needed + r.primaryOutputCount - 1) / r.primaryOutputCount);
                if (hasImmediateCycleInput(r, estBatches, visiting)) continue;
                if (inspected++ >= 16) break;

                int readiness = scoreStockReadiness(r, estBatches, visiting);
                int specificStockBonus = 0;
                int affinityBonus = 0;
                for (IngredientSpec sp : r.inputs) {
                    if (sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
                    int req = Math.max(1, sp.count * estBatches);
                    int haveNow = countMatchingAny(sp, req, visiting);
                    boolean isSpecificSubtype = sp.alternatives.size() <= 6;
                    if (isSpecificSubtype) {
                        if (haveNow >= req) {
                            specificStockBonus += 2000;
                        } else if (haveNow > 0) {
                            specificStockBonus += 300 + (int) (900L * haveNow / req);
                        } else if (canSatisfyInOneStepFromStock(sp, req, visiting)) {
                            specificStockBonus += 900;
                        }
                        if (matchesAnyUsedKey(sp, siblingConsumed) || matchesAnyUsedKey(sp, baseUsed)) {
                            if (haveNow >= req) {
                                affinityBonus += 4000;
                            } else if (haveNow > 0 || canSatisfyInOneStepFromStock(sp, req - haveNow, visiting)) {
                                affinityBonus += 1800;
                            } else {
                                affinityBonus += 600;
                            }
                        }
                    }
                }
                int depthPenalty = reachability != null ? Math.max(0, reachability.getRecipeDepth(r)) * 50 : 0;
                int chancePenalty = ChancedRecipePriorityPolicy.computeAlternativeChancePenalty(r.outputChance);
                int recScore = affinityBonus + specificStockBonus + readiness * 4 - depthPenalty - chancePenalty;
                if (recScore > bestRecScore) {
                    bestRecScore = recScore;
                }
            }
            return bestRecScore;
        }

        /** 统计 Chisel 雕琢配方所需的消耗源方块在指定库存映射中的非祖先可用数量（FIX-016）。 */
        private int countChiselSourceInStock(RecipeStep step, Set<ItemKey> visiting, Map<ItemKey, Integer> stockMap) {
            if (step == null || stockMap == null || stockMap.isEmpty()) return 0;
            for (IngredientSpec sp : step.inputs) {
                if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
                int sum = 0;
                for (ItemKey alt : sp.alternatives) {
                    sum += countAvailableInMap(stockMap, alt, visiting);
                }
                return sum;
            }
            return 0;
        }

        /** 计算执行 {@code estBatches} 批 Chisel 雕琢所需的源方块总件数。 */
        private static int requiredChiselSourceCount(RecipeStep step, int estBatches) {
            if (step == null) return 1;
            int safeB = Math.max(1, estBatches);
            for (IngredientSpec sp : step.inputs) {
                if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed) continue;
                return Math.max(1, sp.count * safeB);
            }
            return safeB;
        }

        /**
         * 检查 Chisel 雕琢配方的每项消耗源方块是否至少拥有一条当前机器可用且可达的非 Chisel 生产路线（FIX-016）。
         */
        private boolean hasReachableNonChiselProducer(RecipeStep chiselStep, Set<ItemKey> visiting) {
            if (chiselStep == null) return false;
            for (IngredientSpec sp : chiselStep.inputs) {
                if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
                boolean anyOk = false;
                for (ItemKey alt : sp.alternatives) {
                    if (alt == null || matchesAnyVisiting(alt, visiting)) continue;
                    List<RecipeStep> recs = recipesFor(alt);
                    if (recs == null || recs.isEmpty()) continue;
                    for (RecipeStep r : recs) {
                        if (r == null || r.isRecycle || r.kind == RecipeStep.Kind.CHISEL) continue;
                        if (!matchesTargetOrToolFamily(r.primaryOutput, alt)) continue;
                        if (reachability != null && reachability.getRecipeDepth(r) < 0) continue;
                        if (findBestStationFor(r) == null && r.kind != RecipeStep.Kind.CRAFTING_2X2) continue;
                        anyOk = true;
                        break;
                    }
                    if (anyOk) break;
                }
                if (!anyOk) return false;
            }
            return true;
        }

        /** 诊断树专用：检查 Chisel 源方块是否存在非回收、非 Chisel 且非平凡拆包/压粒的正向生产配方。 */
        private boolean hasAnyNonChiselProducerForDiagnostic(RecipeStep chiselStep, ItemKey currentTarget) {
            if (chiselStep == null) return false;
            for (IngredientSpec sp : chiselStep.inputs) {
                if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
                boolean anyOk = false;
                for (ItemKey alt : sp.alternatives) {
                    if (alt == null || (currentTarget != null && alt.matches(currentTarget))) continue;
                    List<RecipeStep> recs = recipesFor(alt);
                    if (recs == null) continue;
                    for (RecipeStep r : recs) {
                        if (r != null && !r.isRecycle && r.kind != RecipeStep.Kind.CHISEL
                                && !isTrivialStorageUnpackOrNuggetRecipe(r)) {
                            anyOk = true;
                            break;
                        }
                    }
                    if (anyOk) break;
                }
                if (!anyOk) return false;
            }
            return true;
        }

        /**
         * 识别诊断树中既无现成输入库存、上游又无任何有效正向合成来源的死胡同凿子雕琢或块/粒拆包重压配方，
         * 将其沉底以避免误导缺料诊断输出。
         */
        private boolean isDeadEndDiagnosticConversion(CandidateOption opt, Map<ItemKey, Integer> diagStock, ItemKey currentTarget) {
            if (opt == null || opt.recipe == null) return false;
            boolean isChisel = opt.recipe.kind == RecipeStep.Kind.CHISEL;
            boolean isRepack = isTrivialStorageUnpackOrNuggetRecipe(opt.recipe);
            if (!isChisel && !isRepack) return false;
            if (hasAnyConsumedInputInMap(opt.recipe, diagStock)) return false;
            if (isChisel && !hasAnyNonChiselProducerForDiagnostic(opt.recipe, currentTarget)) {
                return true;
            }
            if (reachability != null) {
                return opt.reachDepth >= 999;
            }
            for (IngredientSpec sp : opt.recipe.inputs) {
                if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed) continue;
                boolean anyProducable = false;
                for (ItemKey alt : sp.alternatives) {
                    if (alt == null || (currentTarget != null && alt.matches(currentTarget))) continue;
                    List<RecipeStep> recs = recipesFor(alt);
                    if (recs != null) {
                        for (RecipeStep r : recs) {
                            if (r != null && !r.isRecycle && (!isChisel || r.kind != RecipeStep.Kind.CHISEL)) {
                                anyProducable = true;
                                break;
                            }
                        }
                    }
                    if (anyProducable) break;
                }
                if (!anyProducable) return true;
            }
            return false;
        }

        /** 检查配方是否有任一消耗性输入在给定库存映射中拥有正数存货。 */
        private static boolean hasAnyConsumedInputInMap(RecipeStep step, Map<ItemKey, Integer> stockMap) {
            if (step == null || stockMap == null || stockMap.isEmpty()) return false;
            for (IngredientSpec sp : step.inputs) {
                if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed) continue;
                if (matchesAnyUsedKey(sp, stockMap)) {
                    return true;
                }
            }
            return false;
        }

        /** 检查配料规格的任一替代项是否匹配给定数量映射中数值大于 0 的物品键。 */
        private static boolean matchesAnyUsedKey(IngredientSpec sp, Map<ItemKey, Integer> usedMap) {
            if (sp == null || usedMap == null || usedMap.isEmpty()) return false;
            for (ItemKey alt : sp.alternatives) {
                for (Map.Entry<ItemKey, Integer> e : usedMap.entrySet()) {
                    if (e.getValue() != null && e.getValue() > 0 && e.getKey().matches(alt)) {
                        return true;
                    }
                }
            }
            return false;
        }

        /** 检查配料规格的任一替代项是否匹配给定物品键集合中的任意元素。 */
        private static boolean matchesAnyKeyInSet(IngredientSpec sp, Set<ItemKey> keySet) {
            if (sp == null || keySet == null || keySet.isEmpty()) return false;
            for (ItemKey alt : sp.alternatives) {
                for (ItemKey k : keySet) {
                    if (k != null && k.matches(alt)) {
                        return true;
                    }
                }
            }
            return false;
        }

        /**
         * 执行严格配方钉选过滤（FIX-068）：
         * <ul>
         *   <li>当命中精确配方钉选时，同步调用 {@link PinnedRecipeSpec#narrowStepToPinnedInputs} 将矿辞输入锁定为用户钉选的具体物品变体；</li>
         *   <li>若钉选显式携带了具体配方 ID 或输入签名约束（而非仅指定机器类型）却无精确匹配，直接返回空列表，严禁静默滑落至同机器的其它无关配方（如电炉烧黄铁矿）！</li>
         * </ul>
         */
        private static List<RecipeStep> applyStrictPinFilter(List<RecipeStep> candidates, String pinned) {
            if (candidates == null || candidates.isEmpty() || pinned == null || pinned.isEmpty()) {
                return candidates;
            }
            List<RecipeStep> exactMatches = new ArrayList<>();
            List<RecipeStep> machineMatches = new ArrayList<>();
            for (RecipeStep step : candidates) {
                if (PinnedRecipeSpec.matchesExactRecipe(step, pinned)) {
                    exactMatches.add(PinnedRecipeSpec.narrowStepToPinnedInputs(step, pinned));
                } else if (PinnedRecipeSpec.matchesMachine(step, pinned)) {
                    machineMatches.add(step);
                }
            }
            if (!exactMatches.isEmpty()) {
                return exactMatches;
            }
            if (PinnedRecipeSpec.hasExplicitRecipeConstraint(pinned)) {
                return Collections.emptyList();
            }
            return machineMatches;
        }

        /** 检查配方消耗输入中是否包含去皮原木/去皮木材（在零库存不可达诊断时将其排在常规原木配方之后）。 */
        private static boolean hasStrippedWoodInput(RecipeStep step) {
            if (step == null || step.inputs.isEmpty()) return false;
            for (IngredientSpec sp : step.inputs) {
                if (sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
                ItemKey first = sp.alternatives.get(0);
                if (first != null && first.registryId != null
                        && first.registryId.toLowerCase(java.util.Locale.ROOT).contains("stripped")) {
                    return true;
                }
            }
            return false;
        }

        private ItemKey findExistingAlternativeInMap(IngredientSpec spec, Map<ItemKey, Integer> map) {
            for (ItemKey alt : spec.alternatives) {
                for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
                    if (e.getValue() != null && e.getValue() > 0 && e.getKey().matches(alt)) {
                        return e.getKey();
                    }
                }
            }
            return null;
        }

        /**
         * 为诊断树多替代项配料槽挑选最具代表性的下钻目标子类型：
         * 综合考量显式钉选、可达性、可用机器、诊断库存就绪度以及同配方兄弟槽位/初始库存的具体子材质亲和度。
         */
        private ItemKey selectDiagnosticAlternative(IngredientSpec spec, int needed, Set<ItemKey> visiting,
                                                    Map<ItemKey, Integer> diagStock,
                                                    Set<ItemKey> siblingUsedKeys,
                                                    boolean forTool) {
            if (spec == null || spec.alternatives.isEmpty()) return null;
            if (spec.alternatives.size() == 1) return spec.alternatives.get(0);
            ItemKey best = null;
            int bestScore = Integer.MIN_VALUE;
            for (ItemKey alt : spec.alternatives) {
                if (alt == null || matchesAnyVisiting(alt, visiting)) continue;
                int score = hasDirectPin(alt) ? 50000 : 0;
                if (reachability != null && reachability.isReachable(alt)) {
                    score += 10000 - Math.min(500, reachability.getDepth(alt) * 10);
                }
                List<RecipeStep> recs = recipesFor(alt);
                if (recs != null && !recs.isEmpty()) {
                    score += 500;
                    boolean hasAvailableStation = false;
                    int maxReadiness = 0;
                    // 记录该替代子类型在所有可用正向配方中的最高同材质亲和得分
                    int maxAffinity = 0;
                    for (RecipeStep r : recs) {
                        if (r.isRecycle || !matchesTargetOrToolFamily(r.primaryOutput, alt)) continue;
                        int estB = Math.max(1, (needed + r.primaryOutputCount - 1) / r.primaryOutputCount);
                        if (hasImmediateCycleInput(r, estB, visiting)) continue;
                        if (findBestStationFor(r) != null
                                || r.kind == RecipeStep.Kind.CRAFTING_2X2
                                || r.kind == RecipeStep.Kind.CHISEL) {
                            hasAvailableStation = true;
                        }
                        int sr = scoreDiagnosticStockReadiness(r, estB, diagStock);
                        if (sr > maxReadiness) maxReadiness = sr;

                        // 同材质亲和加分：若候选子配方的专有输入与同级槽位已选材质或现有库存同源（如已用樱花木板则选樱花木栅栏），大幅提高优先级
                        int aff = 0;
                        for (IngredientSpec sp : r.inputs) {
                            if (sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
                            if (sp.alternatives.size() <= 6) {
                                if (matchesAnyKeyInSet(sp, siblingUsedKeys)) {
                                    aff += 3500;
                                } else if (matchesAnyUsedKey(sp, diagStock) || matchesAnyUsedKey(sp, initialStock)) {
                                    aff += 2200;
                                }
                            }
                        }
                        if (aff > maxAffinity) maxAffinity = aff;
                    }
                    if (hasAvailableStation) score += 2000;
                    score += maxReadiness * 6 + maxAffinity;
                }
                String reg = alt.registryId != null ? alt.registryId.toLowerCase(java.util.Locale.ROOT) : "";
                if (forTool && reg.contains("metatool")) score += 400;
                else if (reg.startsWith("gregtech:") || reg.startsWith("minecraft:")) score += 150;
                if (score > bestScore) {
                    bestScore = score;
                    best = alt;
                }
            }
            return best != null ? best : spec.alternatives.get(0);
        }

        /**
         * 蒸馏室缺裂化油时，再看一步就能区分家里有轻燃油还是石脑油。
         * 只比较同等可用、均未打通的单流体路线，不递归规划，也不改变库存和收藏。
         */
        private void preferStockedFluidFeed(List<CandidateOption> options, int limit,
                                            Comparator<CandidateOption> availability, Set<ItemKey> ancestors,
                                            Map<ItemKey, Integer> pool) {
            CandidateOption first = options.get(0);
            int end = 1;
            while (end < limit && availability.compare(first, options.get(end)) == 0) end++;
            if (end < 2) return;

            Map<ItemKey, List<CandidateOption>> byFluid = new LinkedHashMap<>();
            for (int i = 0; i < end; i++) {
                CandidateOption option = options.get(i);
                if (countDistinctFluidInputs(option.recipe) != 1) continue;
                for (IngredientSpec input : option.recipe.inputs) {
                    if (input.nonConsumed || input.isProgrammedCircuit || input.alternatives.size() != 1) continue;
                    ItemKey fluid = input.alternatives.get(0);
                    if (fluid.isFluid()) byFluid.computeIfAbsent(fluid, k -> new ArrayList<>()).add(option);
                }
            }
            if (byFluid.size() < 2) return;

            for (Map.Entry<ItemKey, List<CandidateOption>> entry : byFluid.entrySet()) {
                ItemKey fluid = entry.getKey();
                if (DiagnosticBudgetPolicy.isDiagnosticBudgetExceeded(diagNodes, (System.nanoTime() - diagStartNs) / 1_000_000L)) return;
                int readiness = 0;
                int checked = 0;
                Set<ItemKey> blocked = new HashSet<>(ancestors);
                blocked.add(fluid);
                List<RecipeStep> sources = recipesFor(fluid);
                if (sources == null || sources.isEmpty()) continue;
                for (RecipeStep source : applyStrictPinFilter(sources, lookupPinned(fluid))) {
                    if (++checked > DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_SUBRECIPES_CHECKED) break;
                    long elapsed = (System.nanoTime() - diagStartNs) / 1_000_000L;
                    if (DiagnosticBudgetPolicy.isDiagnosticCycleBudgetExceeded(++diagCycleOps, diagNodes, elapsed)) return;
                    if (source == null || source.isRecycle || !fluid.equals(source.primaryOutput)
                            || hasImmediateCycleInput(source, 1, blocked)) continue;
                    int score = scoreDiagnosticStockReadiness(source, 1, pool);
                    if (score <= 0) continue;
                    // 缺机器时也能给出有用的提示，例如有水但缺流体加热器。
                    if (findBestStationFor(source) == null) score /= 2;
                    readiness = Math.max(readiness, score);
                }
                for (CandidateOption option : entry.getValue()) option.feedReadiness = readiness;
            }
            // 稳定排序保留原有的任务提示和成本顺序。直接原料优先于上游原料。
            options.subList(0, end).sort(Comparator.comparingInt((CandidateOption o) -> -o.stockReadiness)
                    .thenComparingInt(o -> -o.feedReadiness));
        }

        private int scoreDiagnosticStockReadiness(RecipeStep recipe, int batches, Map<ItemKey, Integer> diagStock) {
            int safeBatches = Math.max(1, batches);
            int totalSpecs = 0;
            int scoreSum = 0;
            int missingTools = 0;
            for (IngredientSpec spec : recipe.inputs) {
                if (spec.isProgrammedCircuit) continue;
                totalSpecs++;
                if (spec.nonConsumed) {
                    if (findExistingAlternativeInMap(spec, diagStock) != null) {
                        scoreSum += 140;
                    } else {
                        missingTools++;
                    }
                } else {
                    int reqTotal = Math.max(1, spec.count * safeBatches);
                    int have = 0;
                    for (Map.Entry<ItemKey, Integer> entry : diagStock.entrySet()) {
                        if (entry.getValue() <= 0 || !spec.accepts(entry.getKey())) continue;
                        if (entry.getKey().isFluid()) have = Math.max(have, entry.getValue());
                        else have += Math.min(reqTotal - have, entry.getValue());
                        if (have >= reqTotal) break;
                    }
                    if (have >= reqTotal) scoreSum += 220;
                    else if (have > 0) scoreSum += 60 + (int) (100L * Math.min(have, reqTotal) / reqTotal);
                }
            }
            if (recipe.kind == RecipeStep.Kind.PASSIVE_LINE) return 400;
            if (totalSpecs == 0) return 0;
            return (scoreSum / totalSpecs) - missingTools * 35;
        }

        private ItemKey findExistingAlternative(IngredientSpec spec) {
            for (ItemKey alt : spec.alternatives) {
                for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                    if (e.getValue() > 0 && e.getKey().matches(alt)) {
                        return e.getKey();
                    }
                }
            }
            return null;
        }

        /**
         * 尝试利用现有基础原料合成缺失的不消耗 GT 工具、模具或激光透镜。
         * 对相同 ItemKey 去重，并优先尝试 GT 元工具或低成本配方。
         */
        private ProducedAlt tryProduceToolOrCatalyst(IngredientSpec spec, int depth, Set<ItemKey> visiting) {
            List<ItemKey> ordered = new ArrayList<>(spec.alternatives);
            if (reachability != null) {
                ordered.removeIf(alt -> !reachability.isReachable(alt));
            }
            ordered.sort(Comparator
                    .comparingInt((ItemKey k) -> hasDirectPin(k) ? 0 : 1)
                    .thenComparingInt(k -> k.registryId.contains("metatool") ? 0 : 1)
                    .thenComparingInt(k -> reachability != null ? reachability.getDepth(k) : 0));
            int tried = 0;
            for (ItemKey alt : ordered) {
                if (tried++ >= 6) break;
                Snapshot snap = new Snapshot(this);
                RecipeTreeNode node = produce(alt, 1, depth, visiting);
                if (node != null) {
                    return new ProducedAlt(node.item, node);
                }
                snap.restore(this);
                if (searchNodes > MAX_SEARCH_NODES) break;
            }
            return null;
        }

        /**
         * 当外部 {@link ReachabilityMap} 未携带全局预计算的固有正向波次表时（例如自定义单元测试配方源），
         * 从根目标出发有界收集局部可用配方子图，并通过有界松弛迭代构建局部固有正向合成波次表（FIX-023）。
         */
        private void ensureLocalIntrinsicWaves(ItemKey rootTarget) {
            if (localIntrinsicInitialized || rootTarget == null) return;
            localIntrinsicInitialized = true;
            if (reachability != null && reachability.hasIntrinsicDepth()) {
                return;
            }
            List<RecipeStep> collectedSteps = new ArrayList<>();
            Map<String, ItemKey> seenItems = new LinkedHashMap<>();
            java.util.ArrayDeque<ItemKey> q = new java.util.ArrayDeque<>();
            Set<String> expandedTargets = new HashSet<>();
            seenItems.put(rootTarget.canonicalKey(), rootTarget);
            q.add(rootTarget);

            while (!q.isEmpty() && expandedTargets.size() < 512 && collectedSteps.size() < 2048) {
                ItemKey cur = q.poll();
                if (cur == null || !expandedTargets.add(cur.canonicalKey())) continue;
                List<RecipeStep> recs = recipesFor(cur);
                if (recs == null || recs.isEmpty()) continue;
                for (RecipeStep step : recs) {
                    if (step == null || step.isRecycle) continue;
                    if (findBestStationFor(step) == null
                            && step.kind != RecipeStep.Kind.CRAFTING_2X2
                            && step.kind != RecipeStep.Kind.CHISEL) {
                        continue;
                    }
                    collectedSteps.add(step);
                    if (step.primaryOutput != null) {
                        seenItems.putIfAbsent(step.primaryOutput.canonicalKey(), step.primaryOutput);
                    }
                    for (IngredientSpec sp : step.inputs) {
                        if (sp == null || sp.isProgrammedCircuit) continue;
                        for (ItemKey alt : sp.alternatives) {
                            if (alt == null) continue;
                            seenItems.putIfAbsent(alt.canonicalKey(), alt);
                            if (!expandedTargets.contains(alt.canonicalKey()) && expandedTargets.size() + q.size() < 512) {
                                q.add(alt);
                            }
                        }
                    }
                    if (collectedSteps.size() >= 2048) break;
                }
            }
            if (collectedSteps.isEmpty()) return;

            Set<String> hasProducer = new HashSet<>();
            for (RecipeStep st : collectedSteps) {
                if (st.primaryOutput != null) {
                    hasProducer.add(st.primaryOutput.canonicalKey());
                }
            }
            Map<String, Integer> exact = new java.util.HashMap<>(seenItems.size() * 2);
            Map<String, Integer> wild = new java.util.HashMap<>();
            for (Map.Entry<String, ItemKey> e : seenItems.entrySet()) {
                String ck = e.getKey();
                ItemKey ik = e.getValue();
                if (ik == null || ik.meta == ItemKey.WILDCARD_META) continue;
                if (!hasProducer.contains(ck) || ForwardWavePolicy.isIntrinsicRawBaseCanonicalKey(ck)) {
                    exact.put(ck, 0);
                    if (!ik.isFluid() && !ik.isSmelteryFluid() && ik.registryId != null) {
                        wild.put(ik.registryId, 0);
                    }
                }
            }
            for (int iter = 0; iter < 32; iter++) {
                boolean changed = false;
                for (RecipeStep st : collectedSteps) {
                    if (st.primaryOutput == null) continue;
                    int maxIn = 0;
                    boolean allOk = true;
                    for (IngredientSpec sp : st.inputs) {
                        if (sp == null || sp.isProgrammedCircuit) continue;
                        int bestAlt = Integer.MAX_VALUE;
                        for (ItemKey alt : sp.alternatives) {
                            if (alt == null) continue;
                            Integer w = alt.meta == ItemKey.WILDCARD_META
                                    ? wild.get(alt.registryId)
                                    : exact.get(alt.canonicalKey());
                            if (w != null && w >= 0 && w < bestAlt) {
                                bestAlt = w;
                            }
                        }
                        if (bestAlt == Integer.MAX_VALUE) {
                            allOk = false;
                            break;
                        }
                        if (bestAlt > maxIn) maxIn = bestAlt;
                    }
                    if (!allOk) continue;
                    int outWave = maxIn + 1;
                    String outCk = st.primaryOutput.canonicalKey();
                    Integer prev = exact.get(outCk);
                    if (prev == null || outWave < prev) {
                        exact.put(outCk, outWave);
                        changed = true;
                        if (!st.primaryOutput.isFluid() && !st.primaryOutput.isSmelteryFluid()
                                && st.primaryOutput.registryId != null) {
                            Integer prevW = wild.get(st.primaryOutput.registryId);
                            if (prevW == null || outWave < prevW) {
                                wild.put(st.primaryOutput.registryId, outWave);
                            }
                        }
                    }
                }
                if (!changed) break;
            }
            this.localIntrinsicExact = exact;
            this.localIntrinsicWild = wild;
        }

        /** 查询指定物品的固有正向合成波次（优先读取全局 {@link ReachabilityMap}，缺失时回退局部波次缓存；未收录返回 -1）。 */
        private int getIntrinsicWave(ItemKey key) {
            if (key == null) return -1;
            if (reachability != null && reachability.hasIntrinsicDepth()) {
                return reachability.getIntrinsicDepth(key);
            }
            if (localIntrinsicExact.isEmpty()) return -1;
            if (key.meta == ItemKey.WILDCARD_META) {
                Integer w = localIntrinsicWild.get(key.registryId);
                if (w != null) return w;
                Integer ew = localIntrinsicExact.get(key.registryId + "@" + ItemKey.WILDCARD_META);
                return ew != null ? ew : -1;
            }
            Integer d = localIntrinsicExact.get(key.canonicalKey());
            return d != null ? d : -1;
        }

        /**
         * 计算候选配方中所有现成库存尚不足的待合成输入的最大固有波次，并由 {@link ForwardWavePolicy} 给出逆向回磨/拆解惩罚等级（FIX-023）。
         */
        private int computeCandidateBackwardWaveRank(RecipeStep step,
                                                     int estBatches,
                                                     int targetIntrinsicWave,
                                                     Set<ItemKey> visiting,
                                                     Map<ItemKey, Integer> stockMap) {
            if (step == null || targetIntrinsicWave <= 0 || step.kind == RecipeStep.Kind.CHISEL) {
                return 0;
            }
            int safeB = Math.max(1, estBatches);
            int maxUnsatisfiedInWave = -1;
            for (IngredientSpec spec : step.inputs) {
                if (spec == null || spec.isProgrammedCircuit || spec.nonConsumed || spec.alternatives.isEmpty()) {
                    continue;
                }
                int req = Math.max(1, spec.count * safeB);
                int have = countAvailableSpecInMap(stockMap, spec, visiting, req);
                if (have >= req) {
                    continue;
                }
                int bestAltWave = Integer.MAX_VALUE;
                for (ItemKey alt : spec.alternatives) {
                    if (alt == null || matchesAnyVisiting(alt, visiting)) continue;
                    if (reachability != null && !reachability.isReachable(alt)) continue;
                    int w = getIntrinsicWave(alt);
                    if (w >= 0 && w < bestAltWave) {
                        bestAltWave = w;
                    }
                }
                if (bestAltWave != Integer.MAX_VALUE && bestAltWave > maxUnsatisfiedInWave) {
                    maxUnsatisfiedInWave = bestAltWave;
                }
            }
            return ForwardWavePolicy.computeBackwardWaveRank(targetIntrinsicWave, maxUnsatisfiedInWave);
        }

        /**
         * 模拟验证未钉选的 GT 元工具候选配方能否完全依靠当前现成库存零件或现成金属成材经至多 3 层纯机械冷加工（如锭->杆->螺栓->螺丝）直接制成（FIX-024）。
         */
        private boolean canMachineToolFromStockedMaterial(RecipeStep toolStep,
                                                          int estBatches,
                                                          Set<ItemKey> visiting) {
            if (toolStep == null || toolStep.isRecycle) return false;
            Map<ItemKey, Integer> simStock = new java.util.HashMap<>(this.stock);
            int safeB = Math.max(1, estBatches);
            Set<ItemKey> localVisiting = new HashSet<>();
            if (visiting != null) localVisiting.addAll(visiting);
            if (toolStep.primaryOutput != null) localVisiting.add(toolStep.primaryOutput);
            for (IngredientSpec spec : toolStep.inputs) {
                if (spec == null || spec.isProgrammedCircuit || spec.nonConsumed || spec.alternatives.isEmpty()) {
                    continue;
                }
                int req = Math.max(1, spec.count * safeB);
                if (!consumeFromSimStockOrMechanicalShaping(spec, req, 3, localVisiting, simStock)) {
                    return false;
                }
            }
            return true;
        }

        /** 在模拟库存副本上尝试直接扣减配料，或递归展开至多 {@code maxShapingDepth} 层单一材质纯机械冷加工工序（失败时无损回滚）。 */
        private boolean consumeFromSimStockOrMechanicalShaping(IngredientSpec spec,
                                                               int needed,
                                                               int maxShapingDepth,
                                                               Set<ItemKey> visiting,
                                                               Map<ItemKey, Integer> simStock) {
            if (needed <= 0) return true;
            int rem = needed;
            for (ItemKey alt : spec.alternatives) {
                if (alt == null || matchesAnyVisiting(alt, visiting)) continue;
                if (alt.meta != ItemKey.WILDCARD_META) {
                    int have = simStock.getOrDefault(alt, 0);
                    if (have > 0) {
                        int take = Math.min(have, rem);
                        if (have == take) simStock.remove(alt);
                        else simStock.put(alt, have - take);
                        rem -= take;
                        if (rem <= 0) return true;
                    }
                } else {
                    List<ItemKey> matchKeys = null;
                    for (Map.Entry<ItemKey, Integer> e : simStock.entrySet()) {
                        if (e.getValue() > 0 && e.getKey().matches(alt) && !matchesAnyVisiting(e.getKey(), visiting)) {
                            if (matchKeys == null) matchKeys = new ArrayList<>(2);
                            matchKeys.add(e.getKey());
                        }
                    }
                    if (matchKeys != null) {
                        for (ItemKey mk : matchKeys) {
                            int have = simStock.getOrDefault(mk, 0);
                            int take = Math.min(have, rem);
                            if (have == take) simStock.remove(mk);
                            else simStock.put(mk, have - take);
                            rem -= take;
                            if (rem <= 0) return true;
                        }
                    }
                }
            }
            if (maxShapingDepth <= 0) return false;

            for (ItemKey alt : spec.alternatives) {
                if (alt == null || matchesAnyVisiting(alt, visiting)
                        || ToolMaterialSelectionPolicy.isRawOreOrDustKey(alt)) {
                    continue;
                }
                if (reachability != null && !reachability.isReachable(alt)) continue;
                List<RecipeStep> subs = recipesFor(alt);
                if (subs == null || subs.isEmpty()) continue;
                for (RecipeStep sub : subs) {
                    if (!ToolMaterialSelectionPolicy.isSingleMaterialMechanicalShapingStep(sub)) continue;
                    if (!matchesTargetOrToolFamily(sub.primaryOutput, alt)) continue;
                    if (reachability != null && reachability.getRecipeDepth(sub) < 0) continue;
                    if (sub.kind != RecipeStep.Kind.CRAFTING_2X2 && findBestStationFor(sub) == null) continue;

                    int subBatches = (rem + sub.primaryOutputCount - 1) / sub.primaryOutputCount;
                    Map<ItemKey, Integer> backup = new java.util.HashMap<>(simStock);
                    Set<ItemKey> nextVisiting = new HashSet<>(visiting);
                    nextVisiting.add(alt);
                    boolean allOk = true;
                    for (IngredientSpec subSpec : sub.inputs) {
                        if (subSpec == null || subSpec.isProgrammedCircuit || subSpec.nonConsumed
                                || subSpec.alternatives.isEmpty()) {
                            continue;
                        }
                        int subReq = Math.max(1, subSpec.count * subBatches);
                        if (!consumeFromSimStockOrMechanicalShaping(
                                subSpec, subReq, maxShapingDepth - 1, nextVisiting, simStock)) {
                            allOk = false;
                            break;
                        }
                    }
                    if (allOk) {
                        int surplus = subBatches * sub.primaryOutputCount - rem;
                        if (surplus > 0 && sub.primaryOutput != null) {
                            simStock.merge(sub.primaryOutput, surplus, Integer::sum);
                        }
                        return true;
                    }
                    simStock.clear();
                    simStock.putAll(backup);
                }
            }
            return false;
        }

        /** 检查指定世界坐标处是否存在当前在线注册的匠魂冶炼炉控制器站点。 */
        private boolean hasActiveSmelteryAt(BlockPos3 pos) {
            if (pos == null) return false;
            for (WorldStation s : stations) {
                if (s != null && s.type == StationType.TIC_SMELTERY && pos.equals(s.pos)) {
                    return true;
                }
            }
            return false;
        }

        /** 统计指定物理冶炼炉当前炉缸内已存有的、匹配步骤消耗配料的熔融金属毫桶总数。 */
        private int countStepSmelteryFluidInTank(RecipeStep step, BlockPos3 smelteryPos) {
            if (step == null || smelteryPos == null) return 0;
            Map<ItemKey, Integer> tank = smelteryFluidStocks.get(smelteryPos);
            if (tank == null || tank.isEmpty()) return 0;
            int sum = 0;
            for (IngredientSpec sp : step.inputs) {
                if (sp.isProgrammedCircuit) continue;
                for (ItemKey alt : sp.alternatives) {
                    if (alt != null && alt.isSmelteryFluid()) {
                        sum += Math.max(0, tank.getOrDefault(alt, 0));
                    }
                }
            }
            return sum;
        }

        /**
         * 预判在指定冶炼炉控制器上执行熔化、炉内合金或浇铸补液时，新入炉金属液是否会与炉缸现有残留流体发生非预期的意外合金反应（FIX-032）。
         */
        private boolean wouldSmelteryStepReactWithTank(RecipeStep step, BlockPos3 smelteryPos, int estBatches) {
            if (step == null || smelteryPos == null) return false;
            Map<ItemKey, Integer> tank = smelteryFluidStocks.get(smelteryPos);
            if (tank == null || tank.isEmpty()) return false;
            List<String> tankFluids = new ArrayList<>();
            for (Map.Entry<ItemKey, Integer> e : tank.entrySet()) {
                if (e.getKey() != null && e.getKey().isSmelteryFluid() && e.getValue() != null && e.getValue() > 0) {
                    tankFluids.add(e.getKey().getSmelteryFluidName());
                }
            }
            if (tankFluids.isEmpty()) return false;
            int safeBatches = Math.max(1, estBatches);
            if (step.kind == RecipeStep.Kind.TIC_SMELTERY_MELT) {
                String outFl = step.primaryOutput != null ? step.primaryOutput.getSmelteryFluidName() : null;
                return TinkersRecipeBridge.wouldFluidsReactInSmeltery(
                        tankFluids, outFl, activeAllowedSmelteryAlloy);
            }
            if (step.kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
                String alloyOut = step.primaryOutput != null ? step.primaryOutput.getSmelteryFluidName() : null;
                for (IngredientSpec sp : step.inputs) {
                    if (sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
                    ItemKey first = sp.alternatives.get(0);
                    if (!first.isSmelteryFluid()) continue;
                    int req = Math.max(1, sp.count * safeBatches);
                    int have = tank.getOrDefault(first, 0);
                    if (have < req && TinkersRecipeBridge.wouldFluidsReactInSmeltery(
                            tankFluids, first.getSmelteryFluidName(), alloyOut)) {
                        return true;
                    }
                }
                return false;
            }
            if (step.kind == RecipeStep.Kind.TIC_CASTING_TABLE || step.kind == RecipeStep.Kind.TIC_CASTING_BASIN) {
                for (IngredientSpec sp : step.inputs) {
                    if (sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
                    ItemKey first = sp.alternatives.get(0);
                    if (!first.isSmelteryFluid()) continue;
                    int req = Math.max(1, sp.count * safeBatches);
                    int have = tank.getOrDefault(first, 0);
                    if (have >= req) continue;
                    String targetFl = TinkersRecipeBridge.normalizeSmelteryFluidName(
                            first.getSmelteryFluidName());
                    if (TinkersRecipeBridge.wouldFluidsReactInSmeltery(
                            tankFluids, targetFl, targetFl)) {
                        return true;
                    }
                    for (TinkersRecipeBridge.AlloyReactionRule rule
                            : TinkersRecipeBridge.getActiveOrFallbackAlloyRules()) {
                        if (rule != null && targetFl.equals(rule.outputFluid)) {
                            for (String comp : rule.inputFluids) {
                                ItemKey compKey = ItemKey.smelteryFluid(comp, comp);
                                if (tank.getOrDefault(compKey, 0) <= 0
                                        && TinkersRecipeBridge.wouldFluidsReactInSmeltery(
                                                tankFluids, comp, targetFl)) {
                                    return true;
                                }
                            }
                        }
                    }
                }
            }
            return false;
        }

        /** 对会与绑定冶炼炉现有炉缸残液触发非预期合金反应的匠魂候选路线施加 +450 排序惩罚（优先走干净炉缸或非冲突机器，FIX-032）。 */
        private int smelteryReactionPenalty(CandidateOption opt, int neededCount) {
            if (opt == null || opt.recipe == null || opt.station == null || !opt.recipe.isTinkersSmelteryRecipe()) {
                return 0;
            }
            BlockPos3 smPos = (opt.recipe.kind == RecipeStep.Kind.TIC_CASTING_TABLE
                    || opt.recipe.kind == RecipeStep.Kind.TIC_CASTING_BASIN)
                    ? opt.station.getLinkedSmelteryPos()
                    : opt.station.pos;
            int estBatches = (Math.max(1, neededCount) + Math.max(1, opt.recipe.primaryOutputCount) - 1)
                    / Math.max(1, opt.recipe.primaryOutputCount);
            return wouldSmelteryStepReactWithTank(opt.recipe, smPos, estBatches) ? 450 : 0;
        }

        /**
         * 2-ply 祖先环路与布尔 Horn-SAT 数量膨胀预过滤（FIX-019 / BUG-019）：
         * 当库存中已有 {@code >= 1} 个目标物品（例如 {@code 1x 书}）时，布尔 Horn-SAT 会忽略数量约束（{@code 1 < 3}）与自依赖环路，
         * 将依赖该物品的下游产物（如 {@code 书架 = 6 木板 + 3 书}）标记为可达，进而诱导规划器优先选中拆解/提取配方
         * （如 {@code 提取机: 1 书架 -> 3 书}）陷入 {@code 书 -> 书架 -> 书} 死胡同。
         *
         * <p>本检查对每项非祖先现成库存不足（{@code have < req}）的消耗性输入验证：必须存在至少一种非祖先替代项 {@code alt}，
         * 其至少拥有一条无需回退消耗 {@code visiting ∪ {target, alt}}（且在求解模式下具备非空可达上游来源、非零库存死胡同凿子团）的合法生产配方。</p>
         */
        private boolean canSatisfyStepWithoutAncestorCycle(RecipeStep step,
                                                           int estBatches,
                                                           ItemKey currentTarget,
                                                           Set<ItemKey> visiting,
                                                           Map<ItemKey, Integer> stockMap,
                                                           boolean diagnosticMode) {
            if (step == null) return false;
            if (diagnosticMode) {
                this.diagCycleOps++;
                long elapsedMs = (System.nanoTime() - this.diagStartNs) / 1_000_000L;
                if (DiagnosticBudgetPolicy.isDiagnosticCycleBudgetExceeded(this.diagCycleOps, this.diagNodes, elapsedMs)) {
                    return true;
                }
            }
            int safeB = Math.max(1, estBatches);
            Set<ItemKey> ancestors = new HashSet<>();
            if (visiting != null) ancestors.addAll(visiting);
            if (currentTarget != null) ancestors.add(currentTarget);

            for (IngredientSpec spec : step.inputs) {
                if (spec == null || spec.isProgrammedCircuit || spec.nonConsumed || spec.alternatives.isEmpty()) {
                    continue;
                }
                int req = Math.max(1, spec.count * safeB);
                int have = countAvailableSpecInMap(stockMap, spec, ancestors, req);
                if (have >= req) {
                    continue;
                }
                boolean anyAltSynthesizable = false;
                int checkedAlts = 0;
                for (ItemKey alt : spec.alternatives) {
                    if (alt == null || matchesAnyVisiting(alt, ancestors)) continue;
                    if (!diagnosticMode && reachability != null && !reachability.isReachable(alt)) continue;
                    if (diagnosticMode) {
                        if (checkedAlts++ >= DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_ALTS_CHECKED) {
                            anyAltSynthesizable = true;
                            break;
                        }
                        this.diagCycleOps++;
                        long elapsedMs = (System.nanoTime() - this.diagStartNs) / 1_000_000L;
                        if (DiagnosticBudgetPolicy.isDiagnosticCycleBudgetExceeded(this.diagCycleOps, this.diagNodes, elapsedMs)) {
                            return true;
                        }
                    }
                    List<RecipeStep> altRecs = recipesFor(alt);
                    if (altRecs == null || altRecs.isEmpty()) {
                        if (diagnosticMode) {
                            // 诊断模式下：非祖先的纯底层基础原料（无合成配方，如皮革/粘土）不是环路，允许正常展开报缺料！
                            anyAltSynthesizable = true;
                            break;
                        }
                        continue;
                    }
                    String altPin = lookupPinned(alt);
                    List<RecipeStep> filtered = applyStrictPinFilter(altRecs, altPin);
                    Set<ItemKey> ancestorsWithAlt = new HashSet<>(ancestors);
                    ancestorsWithAlt.add(alt);
                    int checkedSubs = 0;
                    for (RecipeStep sub : filtered) {
                        if (sub == null || !matchesTargetOrToolFamily(sub.primaryOutput, alt)) continue;
                        if (step.kind == RecipeStep.Kind.CHISEL && sub.kind == RecipeStep.Kind.CHISEL) {
                            continue;
                        }
                        if (diagnosticMode && checkedSubs++ >= DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_SUBRECIPES_CHECKED) {
                            break;
                        }
                        if (!diagnosticMode) {
                            if (reachability != null && reachability.getRecipeDepth(sub) < 0) continue;
                            if (findBestStationFor(sub) == null
                                    && sub.kind != RecipeStep.Kind.CRAFTING_2X2
                                    && sub.kind != RecipeStep.Kind.CHISEL) {
                                continue;
                            }
                        }
                        if (sub.kind == RecipeStep.Kind.CHISEL) {
                            int subSrcStock = countChiselSourceInStock(sub, ancestorsWithAlt, stockMap);
                            boolean subChiselOk = subSrcStock >= requiredChiselSourceCount(sub, 1)
                                    || (diagnosticMode
                                            ? hasAnyNonChiselProducerForDiagnostic(sub, alt)
                                            : hasReachableNonChiselProducer(sub, ancestorsWithAlt));
                            if (!subChiselOk) continue;
                        }
                        if (isSubRecipeInputsFreeOfAncestorTrap(sub, ancestorsWithAlt, stockMap, diagnosticMode)) {
                            anyAltSynthesizable = true;
                            break;
                        }
                    }
                    if (anyAltSynthesizable) break;
                }
                if (!anyAltSynthesizable) {
                    return false;
                }
            }
            return true;
        }

        /**
         * 校验二阶子配方 {@code sub} 的所有缺库存消耗输入均存在至少一种不回退依赖祖先集合 {@code ancestorsWithAlt} 的合法可达来源（FIX-019）。
         */
        private boolean isSubRecipeInputsFreeOfAncestorTrap(RecipeStep sub,
                                                            Set<ItemKey> ancestorsWithAlt,
                                                            Map<ItemKey, Integer> stockMap,
                                                            boolean diagnosticMode) {
            for (IngredientSpec subSpec : sub.inputs) {
                if (subSpec == null || subSpec.isProgrammedCircuit || subSpec.nonConsumed || subSpec.alternatives.isEmpty()) {
                    continue;
                }
                int minBatchReq = Math.max(1, subSpec.count);
                int subHave = countAvailableSpecInMap(stockMap, subSpec, ancestorsWithAlt, minBatchReq);
                if (subHave >= minBatchReq) {
                    continue;
                }
                boolean anySubAltOk = false;
                for (ItemKey subAlt : subSpec.alternatives) {
                    if (subAlt == null || matchesAnyVisiting(subAlt, ancestorsWithAlt)) continue;
                    if (diagnosticMode) {
                        anySubAltOk = true;
                        break;
                    }
                    if (reachability != null && !reachability.isReachable(subAlt)) continue;
                    List<RecipeStep> leafProducers = recipesFor(subAlt);
                    if (leafProducers != null) {
                        for (RecipeStep lp : leafProducers) {
                            if (lp == null || !matchesTargetOrToolFamily(lp.primaryOutput, subAlt)) continue;
                            if (reachability != null && reachability.getRecipeDepth(lp) < 0) continue;
                            if (findBestStationFor(lp) == null
                                    && lp.kind != RecipeStep.Kind.CRAFTING_2X2
                                    && lp.kind != RecipeStep.Kind.CHISEL) {
                                continue;
                            }
                            if (!hasImmediateCycleInput(lp, 1, ancestorsWithAlt)) {
                                anySubAltOk = true;
                                break;
                            }
                        }
                    }
                    if (anySubAltOk) break;
                }
                if (!anySubAltOk) {
                    return false;
                }
            }
            return true;
        }

        /**
         * 统计给定库存表中匹配配料规格 {@code spec}、不在排除祖先集合 {@code excluded} 中且扣除受保护工具保留额后的总可用数量。
         */
        private int countAvailableSpecInMap(Map<ItemKey, Integer> stockMap, IngredientSpec spec, Set<ItemKey> excluded, int needed) {
            if (stockMap == null || stockMap.isEmpty() || spec == null || spec.alternatives.isEmpty()) return 0;
            Map<ItemKey, Integer> mirrorMap = (stockMap == this.stock) ? this.mirroredContainers : this.diagMirroredContainers;
            // O(1) 快速路径（[FIX-027 / BUG-026]）：当替代项全部为精确具体 meta（不含 WILDCARD_META，也不含裸 meta=0 无 '#' 的匠魂工具通配）
            // 时，直接通过 HashMap.get(alt) 查找而无需在每步环路检测中线性扫描整张 200+ 格仓储库存表。
            boolean canDirectLookup = stockMap.size() > 8 && spec.alternatives.size() <= stockMap.size();
            if (canDirectLookup) {
                for (ItemKey alt : spec.alternatives) {
                    if (alt == null) continue;
                    if (alt.meta == ItemKey.WILDCARD_META
                            || (alt.meta == 0 && alt.registryId.indexOf('#') < 0 && alt.registryId.startsWith("TConstruct:"))) {
                        canDirectLookup = false;
                        break;
                    }
                }
            }
            if (canDirectLookup) {
                int total = 0;
                Set<ItemKey> counted = spec.alternatives.size() > 1 ? new HashSet<>(spec.alternatives.size()) : null;
                for (ItemKey alt : spec.alternatives) {
                    if (alt == null || (counted != null && !counted.add(alt))) continue;
                    Integer raw = stockMap.get(alt);
                    int v = raw != null ? raw : 0;
                    if (v <= 0 || matchesAnyVisiting(alt, excluded)) continue;
                    if (alt.isFluid() && excluded != null && !excluded.isEmpty() && mirrorMap != null && !mirrorMap.isEmpty()) {
                        v = Math.max(0, v - FluidContainerStockMirrorPolicy.computeAncestorLockedFluidMb(
                                alt.getFluidName(), mirrorMap, excluded));
                        if (v <= 0) continue;
                    }
                    int avail = v - (isReservedTool(alt) ? 1 : 0);
                    if (avail >= needed - total) return needed;
                    if (avail > 0) total += avail;
                }
                return total;
            }
            int total = 0;
            for (Map.Entry<ItemKey, Integer> e : stockMap.entrySet()) {
                ItemKey ek = e.getKey();
                int v = e.getValue() != null ? e.getValue() : 0;
                if (v <= 0 || !spec.accepts(ek) || matchesAnyVisiting(ek, excluded)) continue;
                if (ek.isFluid() && excluded != null && !excluded.isEmpty() && mirrorMap != null && !mirrorMap.isEmpty()) {
                    v = Math.max(0, v - FluidContainerStockMirrorPolicy.computeAncestorLockedFluidMb(
                            ek.getFluidName(), mirrorMap, excluded));
                    if (v <= 0) continue;
                }
                int avail = v - (isReservedTool(ek) ? 1 : 0);
                if (avail >= needed - total) return needed;
                if (avail > 0) total += avail;
            }
            return total;
        }

        private WorldStation findBestStationFor(RecipeStep step) {
            // 普通机器只依赖本轮扫描。匠魂炉的余液和控制器锁会在搜索分支中变化。
            if (step.isTinkersSmelteryRecipe()) return selectStation(step);
            if (staticStationChoices.containsKey(step)) return staticStationChoices.get(step);
            WorldStation station = selectStation(step);
            staticStationChoices.put(step, station);
            return station;
        }

        private WorldStation selectStation(RecipeStep step) {
            if (step.kind == RecipeStep.Kind.CRAFTING_2X2) {
                return StationSelectionPolicy.selectCrafting2x2Station(stations, origin);
            }

            int fluidInCount = countDistinctFluidInputs(step);
            int fluidOutCount = countDistinctFluidOutputs(step);
            int itemInCount = countDistinctItemInputs(step);
            int itemOutCount = countDistinctItemOutputs(step);
            // 区分冶炼炉本体工序（熔化/合金）与外接浇铸工序（浇铸台/浇铸盆），供下方 activeSmelteryLock 精确匹配对应坐标（FIX-018）
            boolean isSmelteryCore = (step.kind == RecipeStep.Kind.TIC_SMELTERY_MELT
                    || step.kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY);
            boolean isSmelteryCast = (step.kind == RecipeStep.Kind.TIC_CASTING_TABLE
                    || step.kind == RecipeStep.Kind.TIC_CASTING_BASIN);

            WorldStation best = null;
            for (WorldStation s : stations) {
                if (!s.supportsMachine(step.machineId, step.minTier, step.requiredHeat, step.requiresCleanroom)) {
                    continue;
                }
                if (step.kind == RecipeStep.Kind.WATER_FILL && s.type == StationType.STORAGE
                        && !InGameRecipeSource.WaterContainer.canFillAtTank(step, s)) continue;
                if (!s.supportsCircuit(step.requiredCircuit)) {
                    continue;
                }
                // FIX-018：当下游浇铸台/浇铸盆或合金工序已锁定物理冶炼炉坐标时，严格将熔化/合金路由到该指定冶炼炉！
                if (isSmelteryCore && activeSmelteryLock != null && !activeSmelteryLock.equals(s.pos)) {
                    continue;
                }
                if (isSmelteryCast && activeSmelteryLock != null && s.getLinkedSmelteryPos() != null
                        && !activeSmelteryLock.equals(s.getLinkedSmelteryPos())) {
                    continue;
                }
                // 统一执行物理流体储罐、固体输入槽与副产物输出槽位（如单输出槽 LV/MV/蒸汽研磨机拦截 primaryOutputSlotIndex >= 1）校验（FIX-042）
                if (!s.supportsPhysicalCapacity(fluidInCount, fluidOutCount, itemInCount, itemOutCount,
                        step.requiredCircuit, step.primaryOutput.isFluid(), step.primaryOutputSlotIndex)) {
                    continue;
                }

                if (best == null) {
                    best = s;
                } else if (isBetterStation(s, best, step)) {
                    best = s;
                }
            }
            return best;
        }

        private boolean isBetterStation(WorldStation cand, WorldStation best, RecipeStep step) {
            // 0. 对于工作台站点，仅当距离差 <= 10 格以内时，才允许匠魂工作站优先于更近的原版工作台
            //    避免为了省一点操作而跑远路！
            if (cand.type == StationType.CRAFTING_STATION && best.type == StationType.CRAFTING_STATION) {
                return StationSelectionPolicy.isBetterCrafting3x3Station(cand, best, origin);
            }
            // 0a. 多座匠魂冶炼炉并存时，优先选用当前炉缸残液不会与本步熔化/合金流体发生非预期副反应的冶炼炉（FIX-032）
            if (cand.type == StationType.TIC_SMELTERY && best.type == StationType.TIC_SMELTERY) {
                boolean candReacts = wouldSmelteryStepReactWithTank(step, cand.pos, 1);
                boolean bestReacts = wouldSmelteryStepReactWithTank(step, best.pos, 1);
                if (candReacts != bestReacts) {
                    return !candReacts;
                }
            }
            // 0b. 对于匠魂浇铸台/浇铸盆（FIX-018 & FIX-018b & FIX-032），优先选用其关联冶炼炉控制器（linkedSmelteryPos）当前在线且无冲突反应残液的浇铸站点，
            //     并在多个合法浇铸站点间进一步优先选用关联炉缸内已有现成所需熔融流体的站点！
            if ((cand.type == StationType.TIC_CASTING_TABLE || cand.type == StationType.TIC_CASTING_BASIN)
                    && cand.type == best.type) {
                boolean candSmelteryOk = cand.getLinkedSmelteryPos() == null || hasActiveSmelteryAt(cand.getLinkedSmelteryPos());
                boolean bestSmelteryOk = best.getLinkedSmelteryPos() == null || hasActiveSmelteryAt(best.getLinkedSmelteryPos());
                if (candSmelteryOk != bestSmelteryOk) {
                    return candSmelteryOk;
                }
                boolean candReacts = wouldSmelteryStepReactWithTank(step, cand.getLinkedSmelteryPos(), 1);
                boolean bestReacts = wouldSmelteryStepReactWithTank(step, best.getLinkedSmelteryPos(), 1);
                if (candReacts != bestReacts) {
                    return !candReacts;
                }
                int candFluid = countStepSmelteryFluidInTank(step, cand.getLinkedSmelteryPos());
                int bestFluid = countStepSmelteryFluidInTank(step, best.getLinkedSmelteryPos());
                if (candFluid != bestFluid) {
                    return candFluid > bestFluid;
                }
            }
            // 1. 始终优先选用更新、更快的机器等级/类别（多方块冶炼炉/蒸汽烤箱 > IV > EV > HV > MV > LV
            //    > 高压钢蒸汽 > 青铜蒸汽 > 原版熔炉），让老旧慢速机器立即退居二线！
            int candRank = cand.getMachineSpeedRank();
            int bestRank = best.getMachineSpeedRank();
            if (candRank != bestRank) {
                return candRank > bestRank;
            }
            // 2. 在速度等级相同时，简单配方优先选单方块而非多方块（减少走向各个仓室的跑路开销！）
            boolean candSingle = cand.type == StationType.GT_SINGLEBLOCK;
            boolean bestSingle = best.type == StationType.GT_SINGLEBLOCK;
            if (candSingle != bestSingle) {
                return candSingle;
            }
            // 3. 优先选用已配置好对应编程电路编号的机器
            boolean curCircuitMatch = step.requiredCircuit >= 0 && cand.configuredCircuit == step.requiredCircuit;
            boolean bestCircuitMatch = step.requiredCircuit >= 0 && best.configuredCircuit == step.requiredCircuit;
            if (curCircuitMatch != bestCircuitMatch) {
                return curCircuitMatch;
            }
            // 4. 优先选用更高电压等级的机器（超频速度更快！）
            if (cand.tier != best.tier) {
                return cand.tier > best.tier;
            }
            if (cand.heatCapacity != best.heatCapacity) {
                return cand.heatCapacity > best.heatCapacity;
            }
            return origin != null && cand.pos.distSq(origin) < best.pos.distSq(origin) - 1e-6D;
        }

        private static int effectiveDepth(CandidateOption opt) {
            int rd = opt.reachDepth;
            // Bug #18：ReachabilityMap.getRecipeDepth() 返回值恒 >= 1（绝不为 0！）。
            // 哪怕库存里只剩极少量残余（例如需要 32 个青铜粉时手头有 1 个青铜粉），也会使 Horn-SAT 深度变为 1，
            // 尽管缺口部分仍需磨粉混料 —— 因此当 stockReadiness < 140 时上调惩罚，
            // 确保原料现成的合金炉直炼路线（stockReadiness >= 140）绝对优先于“磨粉 -> 混粉 -> 熔炉”路线！
            if (rd <= 1 && opt.stockReadiness < 140) {
                rd = rd + 1;
            }
            if (opt.recipe.isMachineRecipe()) return rd;
            // Bug #2：凿子雕琢是一键直接转换，不应将其排在“圆石 -> 烧石头 -> 锻造锤”循环之后。
            if (opt.recipe.kind == RecipeStep.Kind.CHISEL) return rd;
            // 优先选用 GT 机器（如 GT 挤压机 / 流体固化机 / 合金炉 / LV 离心机），而非匠魂冶炼炉/浇筑台或炼药锅
            if (opt.recipe.isTinkersSmelteryRecipe()) return rd + 2;
            return rd + 1;
        }

        private static boolean matchesAnyVisiting(ItemKey key, Set<ItemKey> visiting) {
            if (key == null || visiting == null || visiting.isEmpty()) return false;
            for (ItemKey v : visiting) {
                if (v == null) continue;
                if (key.equals(v)) return true;
                // 仅当具体的候选物品键被递归栈 visiting 中的通配/精确目标完全覆盖时才判定为成环拦截；
                // 切勿仅仅因为某个具体子变体（如 TConstruct:pickaxeHead@2）正在 visiting 中，就把通配符原料
                // （如 TConstruct:pickaxeHead@*）误判为环路（此时用石镐头 stoneHead@1 依然合法可用！）。
                if (key.meta != ItemKey.WILDCARD_META && key.matches(v)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * 若 {@code step} 存在某项消耗性配料，其所有可选替代项全部位于当前活动递归栈（{@code visiting}）上，
         * 则返回 true —— 同时剪除直接递归死循环（铁板 -> 铁锭 -> 铁板）与依赖库存的自循环
         * （Bug #2：圆石 -> 锻造锤敲石头 -> 熔炉烧库存圆石）。
         */
        private boolean hasImmediateCycleInput(RecipeStep step, int estBatches, Set<ItemKey> visiting) {
            if (visiting == null || visiting.isEmpty()) return false;
            for (IngredientSpec spec : step.inputs) {
                if (spec.isProgrammedCircuit || spec.nonConsumed || spec.alternatives.isEmpty()) continue;
                boolean allVisiting = true;
                for (ItemKey alt : spec.alternatives) {
                    if (!matchesAnyVisiting(alt, visiting)) {
                        allVisiting = false;
                        break;
                    }
                }
                if (allVisiting) return true;
            }
            return false;
        }

        /**
         * 材料充足时的“收率优先”代价惩罚：
         * 强烈倾向于更高的材料转化率（单位产物的消耗输入更少，外加少量副产物奖励），
         * 例如卷板机 1:1（+90）优于锻造锤 1.5:1（+135）及工作台 2:1（+180），同时设有上限，
         * 绝不会为了省一点点材料而选择不可达或极度繁琐的偏门路线。
         * 对于无现成库存的压缩块/凿子解包配方（1 块 -> 9 锭），绝不给予虚假的高收率奖励，而是排在正常冶炼/合成路线之后。
         */
        private static int yieldPenalty(CandidateOption opt) {
            if (opt == null || opt.recipe == null) return 0;
            double costPerOut = Math.min(8.0, Math.max(0.0, opt.recipe.consumedInputsPerOutput()));
            // 匠魂冶炼炉/浇筑转换（例如 1000mB 熔融玻璃 -> 1 个澄澈玻璃）属于 1:1 等体积浇筑，
            // 并非 1000/144=6.94 倍材料浪费 —— 对 costPerOut 封顶，防止库存有 5000mB 时反而惩罚浇筑路线（#66）！
            if (opt.recipe.isTinkersSmelteryRecipe()) {
                costPerOut = Math.min(1.5, costPerOut);
            }
            // Bug #18 / #19 & [FIX-032]：合金炉的化学计量多输入配方（例如 1 铜 + 4 红石 -> 1 红合金、3 铜 + 1 锡 -> 4 青铜）
            // 属于正常直接合金化，并非材料浪费 —— 对 costPerOut 封顶；
            // 但严禁对零库存的单输入粒压缩配方（9 金属粒 + 锭模 -> 1 金属锭，consumedInputsPerOutput >= 8.0）误加合金保底奖励，
            // 防止规划器放着 3 铜 + 1 锡直炼不走，反而绕去“冶炼炉浇铸匠魂青铜粒 -> 2:1 折损合滚珠 -> 电炉烧粒 -> 合金炉压锭”！
            int alloyBonus = 0;
            if ("gt.recipe.alloysmelter".equals(opt.recipe.machineId)
                    && !isUnstockedNuggetRepackAlloySmelterStep(opt.recipe, opt.stockReadiness)) {
                costPerOut = Math.min(1.5, costPerOut);
                alloyBonus = 30;
            }
            int rodBonus = 0;
            boolean isRodOut = RodPriorityPolicy.isRodTypeTarget(opt.recipe.primaryOutput);
            if (isRodOut && "gt.recipe.extruder".equals(opt.recipe.machineId)) {
                rodBonus = 60;
            }
            int unpackPenalty = 0;
            if (opt.stockReadiness < 200 && isStorageBlockUnpack(opt.recipe)) {
                costPerOut = Math.max(1.0, costPerOut);
                unpackPenalty = 240;
            }
            int byproductBonus = (isRodOut && "gt.recipe.lathe".equals(opt.recipe.machineId))
                    ? 0
                    : Math.min(24, opt.recipe.extraOutputs.size() * 8);
            // 仅在库存充足且属于常规比例配方时施加更强的收率优先权重，
            // 确保更高的 stockReadiness 绝不会导致 (-stockReadiness + yieldPenalty) 综合评分反而变差！
            double weight = (opt.stockReadiness >= 140 && costPerOut <= 2.5) ? 90.0 : 40.0;
            return (int) Math.round(costPerOut * weight) - byproductBonus - alloyBonus - rodBonus + unpackPenalty;
        }

        /** 判断配方是否属于回收、冶炼炉熔化、流体提取、研磨粉碎、电弧炉或锻造锤等会销毁输入物原有工装形态的破坏性工序（FIX-033a）。 */
        static boolean isDestructiveRemeltOrCrushStep(RecipeStep step) {
            if (step == null) return false;
            if (step.isRecycle || step.kind == RecipeStep.Kind.TIC_SMELTERY_MELT) return true;
            String m = step.machineId != null ? step.machineId.toLowerCase(java.util.Locale.ROOT) : "";
            return m.contains("fluidextractor") || m.contains("macerator") || m.contains("arcfurnace")
                    || m.contains("extractor") || m.contains("hammer") || m.contains("pulverizer");
        }

        /**
         * 判断破坏性重熔/粉碎工序是否存在某一消耗性输入槽完全由受保护的可复用模具、模头或工具构成（FIX-033a）：
         * 若是，则严禁规划器自动选用该毁模配方。
         */
        static boolean consumesOnlyProtectedMoldShapeOrToolInDestructiveStep(RecipeStep step) {
            if (!isDestructiveRemeltOrCrushStep(step) || step.inputs == null) return false;
            for (IngredientSpec sp : step.inputs) {
                if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
                boolean allProtected = true;
                for (ItemKey alt : sp.alternatives) {
                    if (!isProtectedReusableMoldShapeOrTool(alt)) {
                        allProtected = false;
                        break;
                    }
                }
                if (allProtected) {
                    return true;
                }
            }
            return false;
        }

        /**
         * 语言无关地判定物品是否为受保护的非消耗可复用工装（GT 元工具、匠魂金属铸模、GT 成品模具与压模机模头 {@code 32301..32399}、
         * AE2 压印模板及 GTNH/GT++ 模具/模头；显式排除一次性空模板与粘土模具，FIX-033a）。
         */
        static boolean isProtectedReusableMoldShapeOrTool(ItemKey key) {
            if (key == null || key.isFluid() || key.isSmelteryFluid()) return false;
            String reg = key.registryId != null ? key.registryId.toLowerCase(java.util.Locale.ROOT) : "";
            int meta = key.meta;
            if ("gregtech:gt.metatool.01".equals(reg) || "tconstruct:metalpattern".equals(reg)) {
                return true;
            }
            // gregtech:gt.metaitem.01 32301..32399 对应全部成品可复用流体固化/合金炉模具与压模机模头（32300 为消耗性空模板除外！）
            if ("gregtech:gt.metaitem.01".equals(reg) && meta >= 32301 && meta < 32400) {
                return true;
            }
            if ("appliedenergistics2:item.itemmultimaterial".equals(reg) && meta >= 13 && meta <= 21) {
                return true;
            }
            String dn = key.displayName != null ? key.displayName.toLowerCase(java.util.Locale.ROOT) : "";
            if (dn.contains("empty") || dn.contains("blank") || dn.contains("clay") || dn.contains("form")
                    || dn.contains("空") || dn.contains("空白") || dn.contains("粘土")
                    || dn.contains("铸形") || dn.contains("铸件")
                    || reg.contains("blank") || reg.contains("clay") || reg.contains("form")) {
                return false;
            }
            if ((reg.startsWith("dreamcraft:") || reg.contains("gtplusplus"))
                    && (reg.contains("mold") || reg.contains("shape"))) {
                return true;
            }
            return (meta >= 32301 && meta < 32400 && (reg.contains("mold") || reg.contains("shape")))
                    || dn.contains("模具（") || dn.contains("模具(")
                    || dn.contains("模头（") || dn.contains("模头(")
                    || dn.startsWith("mold (") || dn.startsWith("shape (");
        }

        /** 判断物品是否属于非聚合物、非高炉热锭的标准常规金属锭（供流体固化器铸锭绕路惩罚判定使用）。 */
        private static boolean isStandardMetalIngotKey(ItemKey key) {
            if (key == null || key.isFluid() || key.isSmelteryFluid()) return false;
            String reg = key.registryId != null ? key.registryId.toLowerCase(java.util.Locale.ROOT) : "";
            if ("gregtech:gt.metaitem.01".equals(reg) && key.meta >= 11000 && key.meta < 12000) {
                // 排除橡胶锭/塑料棒/硅橡胶棒（11880 等聚合物的正统路线正是流体固化机！）
                String dn = key.displayName != null ? key.displayName.toLowerCase(java.util.Locale.ROOT) : "";
                if (dn.contains("rubber") || dn.contains("plastic") || dn.contains("poly")
                        || dn.contains("橡胶") || dn.contains("塑料") || dn.contains("聚")) {
                    return false;
                }
                for (String tag : key.oreTags) {
                    if (tag != null && InGameRecipeSource.isPolymerOrRubberFluidName(tag)) {
                        return false;
                    }
                }
                return true;
            }
            if ("minecraft:iron_ingot".equals(reg) || "minecraft:gold_ingot".equals(reg)) {
                return true;
            }
            for (String tag : key.oreTags) {
                if (tag != null && tag.startsWith("ingot") && !tag.startsWith("ingotHot")
                        && !InGameRecipeSource.isPolymerOrRubberFluidName(tag)) {
                    return true;
                }
            }
            return false;
        }

        /** 识别当前缺乏现成金属粒库存却企图消耗 9 颗同种金属粒在合金炉压制 1 锭的反向拼锭配方（禁止误享直接合金化奖励，FIX-032）。 */
        private static boolean isUnstockedNuggetRepackAlloySmelterStep(RecipeStep recipe, int stockReadiness) {
            if (recipe == null || stockReadiness >= 180 || recipe.consumedInputsPerOutput() < 8.0) {
                return false;
            }
            int consumedSpecs = 0;
            for (IngredientSpec sp : recipe.inputs) {
                if (sp.isProgrammedCircuit || sp.nonConsumed) continue;
                consumedSpecs++;
            }
            return consumedSpecs == 1;
        }

        private static boolean isStorageBlockUnpack(RecipeStep recipe) {
            if (recipe == null || recipe.primaryOutputCount < 4) return false;
            int consumedInputs = 0;
            IngredientSpec single = null;
            for (IngredientSpec sp : recipe.inputs) {
                if (sp.isProgrammedCircuit || sp.nonConsumed) continue;
                consumedInputs += Math.max(1, sp.count);
                single = sp;
            }
            if (consumedInputs != 1 || single == null || single.alternatives.isEmpty()) return false;
            ItemKey in = single.alternatives.get(0);
            if (in.isFluid() || in.isSmelteryFluid()) return false;
            String id = in.registryId != null ? in.registryId.toLowerCase(java.util.Locale.ROOT) : "";
            String dn = in.displayName != null ? in.displayName.toLowerCase(java.util.Locale.ROOT) : "";
            if (id.contains("chisel") || id.contains("block") || id.contains("storage") || id.contains("compressed")
                    || dn.contains("block") || dn.contains("块") || dn.contains("砖块")) {
                return true;
            }
            for (String tag : in.oreTags) {
                if (tag != null && tag.startsWith("block")) return true;
            }
            return false;
        }

        private static List<CandidateOption> selectDiverseCandidates(List<CandidateOption> sorted, int maxTotal) {
            if (sorted.size() <= maxTotal) {
                return sorted;
            }
            // 在不同机器组之间按轮询（Round-Robin）方式抽取候选，确保每种可用机器/工作台都能公平获得早期搜索机会，
            // 同时充分用满整个 maxTotal 预算（例如工作台取完后，电解机可使用全部剩余名额）。
            Map<String, List<CandidateOption>> buckets = new LinkedHashMap<>();
            for (CandidateOption opt : sorted) {
                String mKey = opt.recipe.machineId + ":" + opt.recipe.kind;
                buckets.computeIfAbsent(mKey, k -> new ArrayList<>()).add(opt);
            }
            List<CandidateOption> selected = new ArrayList<>(maxTotal);
            int round = 0;
            while (selected.size() < maxTotal) {
                boolean addedAny = false;
                for (List<CandidateOption> bucket : buckets.values()) {
                    if (round < bucket.size()) {
                        selected.add(bucket.get(round));
                        addedAny = true;
                        if (selected.size() >= maxTotal) break;
                    }
                }
                if (!addedAny) break;
                round++;
            }
            Set<CandidateOption> chosen = new HashSet<>(selected);
            selected.clear();
            for (CandidateOption opt : sorted) if (chosen.contains(opt)) selected.add(opt);
            return selected;
        }

        private static int countCellItemInputs(RecipeStep step) {
            int c = 0;
            for (IngredientSpec in : step.inputs) {
                if (in.isProgrammedCircuit || in.alternatives.isEmpty()) continue;
                ItemKey k = in.alternatives.get(0);
                if (!k.isFluid()) {
                    if (k.registryId != null && k.registryId.contains("#fluid=")) {
                        c++;
                        continue;
                    }
                    boolean hasCellOre = false;
                    for (String tag : k.oreTags) {
                        if (tag != null && tag.startsWith("cell") && !tag.equalsIgnoreCase("cellEmpty")) {
                            hasCellOre = true;
                            break;
                        }
                    }
                    if (hasCellOre) {
                        c++;
                        continue;
                    }
                    String name = k.displayName != null ? k.displayName.toLowerCase() : "";
                    if ((name.endsWith(" cell") || name.contains("cell ")) && !name.contains("empty")) {
                        c++;
                    }
                }
            }
            return c;
        }

        static int countDistinctFluidInputs(RecipeStep step) {
            int c = 0;
            for (IngredientSpec in : step.inputs) {
                if (!in.isProgrammedCircuit && !in.alternatives.isEmpty() && in.alternatives.get(0).isFluid()) {
                    c++;
                }
            }
            return c;
        }

        static int countDistinctFluidOutputs(RecipeStep step) {
            if (step.actualFluidOutputSlots >= 0) {
                return step.actualFluidOutputSlots;
            }
            int c = step.primaryOutput.isFluid() ? 1 : 0;
            for (RecipeStep.ItemAmount ex : step.extraOutputs) {
                if (ex.item.isFluid()) c++;
            }
            return c;
        }

        static int countDistinctItemInputs(RecipeStep step) {
            int c = 0;
            for (IngredientSpec in : step.inputs) {
                if (!in.isProgrammedCircuit && !in.alternatives.isEmpty() && !in.alternatives.get(0).isFluid()) {
                    c++;
                }
            }
            // FIX-007 / FIX-027：焦炉满桶与单流体槽机器直灌配方在末尾额外追加的空桶/空单元仅留存于玩家背包用于点击输出流体槽取液，不占用机器物理固体输入槽位
            if (c > 0 && InGameRecipeSource.CokeOvenBucketPolicy.hasAppendedInventoryOnlyEmptyContainer(step.recipeId)) {
                c--;
            }
            return c;
        }

        static int countDistinctItemOutputs(RecipeStep step) {
            int c = step.primaryOutput.isFluid() ? 0 : 1;
            for (RecipeStep.ItemAmount ex : step.extraOutputs) {
                if (!ex.item.isFluid()) c++;
            }
            return c;
        }

        private void recordFailure(int depth, ProductionPlan.MissingRequirement req) {
            if (depth >= deepestFailureDepth) {
                deepestFailureDepth = depth;
                deepestFailure = req;
            }
            if (bestMissing.isEmpty() || bestMissing.size() > 3) {
                bestMissing = new ArrayList<>();
                bestMissing.add(req);
            } else {
                for (ProductionPlan.MissingRequirement existing : bestMissing) {
                    if (existing.item.equals(req.item)) return;
                }
                bestMissing.add(req);
            }
        }

        private String lookupPinned(ItemKey target) {
            return ProductionQueue.lookupPinnedValue(pinnedRecipes, target);
        }

        private boolean hasDirectPin(ItemKey alt) {
            return ProductionQueue.hasDirectPinForAlternative(pinnedRecipes, alt);
        }

        private static boolean matchesPinned(RecipeStep step, String pinned) {
            return PinnedRecipeSpec.matchesPinned(step, pinned);
        }

        private static int kindPriority(RecipeStep.Kind kind) {
            switch (kind) {
                case GT_MACHINE:
                    return 0;
                case SMELTING:
                    return 1;
                case CRAFTING_2X2:
                    return 2;
                case TIC_STENCIL:
                case TIC_PART_BUILDER:
                case TIC_TOOL_ASSEMBLY:
                case TIC_SMELTERY_MELT:
                case TIC_SMELTERY_ALLOY:
                case TIC_CASTING_TABLE:
                case TIC_CASTING_BASIN:
                case CAULDRON_WASH:
                case WATER_FILL:
                case CHISEL:
                    return 2;
                case CRAFTING_3X3:
                    return 3;
                default:
                    return 4;
            }
        }

        private static ItemKey firstOrPlaceholder(IngredientSpec spec) {
            return spec.alternatives.isEmpty() ? ItemKey.of("unknown:" + spec.label) : spec.alternatives.get(0);
        }
    }

    private static final class ProducedAlt {
        final ItemKey item;
        final RecipeTreeNode node;

        ProducedAlt(ItemKey item, RecipeTreeNode node) {
            this.item = item;
            this.node = node;
        }
    }

    /** 右键菜单、单步排序和整链回溯采用同一套耗材、用水、工时比较规则。 */
    private static final class OrderCost implements Comparable<OrderCost> {
        final double material;
        final int washStages;
        final long ticks;

        private OrderCost(double material, int washStages, long ticks) {
            this.material = material;
            this.washStages = washStages;
            this.ticks = ticks;
        }

        static OrderCost estimate(CandidateOption option) {
            RecipeStep step = option.recipe;
            int runs = ChancedRecipePriorityPolicy.computeInitialChancedBatches(option.batches, step.outputChance);
            return new OrderCost(step.materialCostPerBatch() * runs,
                    step.kind == RecipeStep.Kind.CAULDRON_WASH ? 1 : 0,
                    WorldStation.estimateDurationTicksOn(option.station, step.durationTicks, step.minTier, runs));
        }

        static OrderCost forChain(double material, List<RawStage> stages) {
            int washes = 0;
            long ticks = 0;
            for (RawStage stage : stages) {
                if (stage.recipe.kind == RecipeStep.Kind.CAULDRON_WASH) washes++;
                ticks += WorldStation.estimateDurationTicksOn(
                        stage.station, stage.recipe.durationTicks, stage.recipe.minTier, stage.batches);
            }
            return new OrderCost(material, washes, ticks);
        }

        @Override
        public int compareTo(OrderCost other) {
            int cmp = Double.compare(material, other.material);
            // 炼药锅由执行器另行补水，配方输入未计水。只在已知耗材相同时比较补水工序，
            // 不把一次整组洗矿误算成每份矿粉都要一桶水。
            if (cmp == 0) cmp = Integer.compare(washStages, other.washStages);
            if (cmp == 0) cmp = Long.compare(ticks, other.ticks);
            return cmp;
        }
    }

    private static final class CandidateOption {
        final RecipeStep recipe;
        final WorldStation station;
        final int batches;
        final int reachDepth;
        int stockReadiness;
        int feedReadiness;
        boolean readyFromStock;
        boolean stockedBaseReady;
        boolean deadEnd;
        boolean unstockedRemelt;
        int pinRank;
        int backwardRank;
        int chiselRank = 1;
        int chiselStock = -1;
        int questScore;
        OrderCost cost;

        CandidateOption(RecipeStep recipe, WorldStation station, int batches, int reachDepth) {
            this.recipe = recipe;
            this.station = station;
            this.batches = batches;
            this.reachDepth = reachDepth;
        }
    }

    /** 递归提取无缺口诊断树中各节点选定的配方编码作为引导钉选表，辅助二次救援求解沿完备路径收敛。 */
    private static void collectDiagnosticGuidedPins(RecipeTreeNode node, Map<String, String> outPins) {
        if (node == null || outPins == null) return;
        if (node.item != null && node.recipe != null && ProductionQueue.lookupPinnedValue(outPins, node.item) == null) {
            outPins.put(node.item.canonicalKey(), PinnedRecipeSpec.encode(node.recipe));
        }
        if (node.children != null) {
            for (RecipeTreeNode ch : node.children) {
                collectDiagnosticGuidedPins(ch, outPins);
            }
        }
    }

    /** 递归收集诊断树中实际出现过的所有物品规范键集合，用于过滤无关回溯分支的残留失败记录。 */
    private static void collectTreeCanonicalKeys(RecipeTreeNode node, Set<String> outKeys) {
        if (node == null || outKeys == null) return;
        if (node.item != null) {
            outKeys.add(node.item.canonicalKey());
        }
        if (node.children != null) {
            for (RecipeTreeNode ch : node.children) {
                collectTreeCanonicalKeys(ch, outKeys);
            }
        }
    }

    /**
     * 当诊断树未能提取出叶节点缺口时，严格过滤回溯残留的 {@code bestMissing}，
     * 绝不把不存在于当前诊断树中的无关回溯死分支材料（如柳木、熔融木栅栏）泄漏到顶部缺料横幅中！
     */
    private static List<ProductionPlan.MissingRequirement> filterMissingAgainstDiagnosticTree(
            RecipeTreeNode diagTree, PlannerState state, ItemKey target, int needed) {
        Set<String> treeItems = new HashSet<>();
        collectTreeCanonicalKeys(diagTree, treeItems);
        List<ProductionPlan.MissingRequirement> filtered = new ArrayList<>();
        if (state != null) {
            if (state.deepestFailure != null && state.deepestFailure.item != null
                    && treeItems.contains(state.deepestFailure.item.canonicalKey())) {
                filtered.add(state.deepestFailure);
            }
            for (ProductionPlan.MissingRequirement mr : state.bestMissing) {
                if (mr != null && mr.item != null
                        && treeItems.contains(mr.item.canonicalKey())
                        && !filtered.contains(mr)) {
                    filtered.add(mr);
                }
            }
        }
        if (diagTree != null && diagTree.recipe != null) {
            filtered.removeIf(gap -> target.equals(gap.item));
            return filtered;
        }
        if (!filtered.isEmpty()) {
            return filtered;
        }
        return Collections.singletonList(new ProductionPlan.MissingRequirement(
                target, needed,
                RtsI18n.tr("gtnhrts.plan.no_recipe_or_station",
                        "No satisfiable recipe or missing base resources/stations")));
    }

    /**
     * 从诊断 {@link RecipeTreeNode} 中收集并汇总真正的叶节点瓶颈（缺失的基础材料、无法合成的工具/催化剂
     * 以及缺失的必需机器），跨所有分支累加相同基础材料的总缺口，避免板材/导线等中间产物掩盖真正缺失的金属锭！
     */
    public static List<ProductionPlan.MissingRequirement> collectLeafMissingRequirements(RecipeTreeNode root) {
        if (root == null || !root.missing) {
            return Collections.emptyList();
        }
        Map<String, LeafMissingAcc> aggregated = new LinkedHashMap<>();
        collectLeafMissingRecursive(root, aggregated);
        if (aggregated.isEmpty()) {
            return Collections.emptyList();
        }
        List<ProductionPlan.MissingRequirement> out = new ArrayList<>(aggregated.size());
        for (LeafMissingAcc acc : aggregated.values()) {
            out.add(new ProductionPlan.MissingRequirement(acc.item, acc.missingCount, acc.reason, acc.stationMissing));
        }
        return out;
    }

    private static final class LeafMissingAcc {
        final ItemKey item;
        int missingCount;
        final String reason;
        final boolean isCatalystOrStation;
        final boolean stationMissing;

        LeafMissingAcc(ItemKey item, int missingCount, String reason, boolean catalyst, boolean stationMissing) {
            this.item = item;
            this.missingCount = missingCount;
            this.reason = reason;
            this.isCatalystOrStation = catalyst || stationMissing;
            this.stationMissing = stationMissing;
        }
    }

    private static void collectLeafMissingRecursive(RecipeTreeNode node, Map<String, LeafMissingAcc> out) {
        if (node == null || !node.missing || node.item == null || (node.isLeaf() && node.hasUnverifiedBranch)) return;
        boolean nodeStationMissing = node.recipe != null
                && node.station == null
                && node.recipe.kind != RecipeStep.Kind.CRAFTING_2X2
                && node.recipe.kind != RecipeStep.Kind.CHISEL;
        boolean anyMissingChild = false;
        for (RecipeTreeNode ch : node.children) {
            if (ch != null && ch.missing) {
                anyMissingChild = true;
                break;
            }
        }

        if (nodeStationMissing) {
            String stKey = "station:" + node.item.canonicalKey() + ":" + node.statusNote;
            if (!out.containsKey(stKey)) {
                int shortfall = Math.max(1, node.requiredCount - node.fromStockCount);
                out.put(stKey, new LeafMissingAcc(node.item, shortfall, node.statusNote, false, true));
            }
            if (anyMissingChild) {
                for (RecipeTreeNode ch : node.children) {
                    collectLeafMissingRecursive(ch, out);
                }
            }
            return;
        }

        if (anyMissingChild) {
            for (RecipeTreeNode ch : node.children) {
                collectLeafMissingRecursive(ch, out);
            }
            return;
        }

        int shortfall = node.catalyst ? 1 : Math.max(1, node.requiredCount - node.fromStockCount);
        String key = (node.catalyst ? "cat:" : "mat:") + node.item.canonicalKey();
        LeafMissingAcc prev = out.get(key);
        if (prev == null) {
            String reason = node.statusNote != null && !node.statusNote.isEmpty()
                    ? node.statusNote
                    : RtsI18n.trf("gtnhrts.plan.missing_amt", "Missing %d", shortfall);
            out.put(key, new LeafMissingAcc(node.item, shortfall, reason, node.catalyst, false));
        } else if (!prev.isCatalystOrStation) {
            prev.missingCount += shortfall;
        }
    }

    private static String formatConciseMissingItem(ProductionPlan.MissingRequirement mr) {
        if (mr == null || mr.item == null) return "";
        String r = mr.reason != null ? mr.reason : "";
        boolean isMissingStation = r.startsWith("Missing:") || r.startsWith("缺少:")
                || r.startsWith("Missing station") || r.startsWith("缺少机器");
        if (isMissingStation || r.equals(unavailablePinReason())) {
            return mr.item.displayName + " (" + r + ")";
        }
        return mr.materialLabel();
    }

    private static String unavailablePinReason() {
        return RtsI18n.zhEn("当前配方表找不到已固定的配方，请重新选择",
                "Pinned recipe unavailable in the current recipe list; choose another recipe");
    }

    /**
     * 识别规范化的原生/冶炼基础材料（金属锭、宝石、矿石、原木、红石、煤炭、圆石等），
     * 同时绝不匹配加工中间产物（板材、双倍/三倍/炽热锭、杆、导线、螺栓、环、齿轮、外壳、电路、工具、金属粒、存储块）。
     */
    public static boolean isCanonicalBaseMaterial(ItemKey key) {
        if (key == null || key.isFluid()) return false;
        if (key.oreTags != null && !key.oreTags.isEmpty()) {
            for (String tag : key.oreTags) {
                if (tag == null || tag.isEmpty()) continue;
                if (tag.startsWith("ingot")) {
                    if (tag.startsWith("ingotHot") || tag.startsWith("ingotDouble")
                            || tag.startsWith("ingotTriple") || tag.startsWith("ingotQuadruple")
                            || tag.startsWith("ingotQuintuple")) {
                        return false;
                    }
                    return true;
                }
                if (tag.startsWith("gem") && !tag.startsWith("gemChipped") && !tag.startsWith("gemFlawed")) {
                    return true;
                }
                if (tag.startsWith("ore") || tag.startsWith("crushed")
                        || "logWood".equals(tag) || "cobblestone".equals(tag)
                        || "sand".equals(tag) || "gravel".equals(tag)
                        || "dustRedstone".equals(tag) || "dustGlowstone".equals(tag)) {
                    return true;
                }
            }
        }
        String reg = key.registryId != null ? key.registryId.toLowerCase(java.util.Locale.ROOT) : "";
        int colon = reg.indexOf(':');
        String path = colon >= 0 ? reg.substring(colon + 1) : reg;
        String disp = key.displayName != null ? key.displayName.toLowerCase(java.util.Locale.ROOT) : "";
        String combined = path + " " + disp;

        // 加工成型的零件或炽热锭/多倍锭一律视为中间产物，绝不归为基础材料
        if (combined.contains("plate") || combined.contains("板")
                || combined.contains("hot") || combined.contains("热")
                || combined.contains("double") || combined.contains("双重")
                || combined.contains("triple") || combined.contains("三重")
                || combined.contains("quad") || combined.contains("四重")
                || combined.contains("quint") || combined.contains("五重")
                || combined.contains("rod") || combined.contains("杆") || combined.contains("stick") || combined.contains("木棍")
                || combined.contains("wire") || combined.contains("线") || combined.contains("cable")
                || combined.contains("pipe") || combined.contains("管")
                || combined.contains("bolt") || combined.contains("screw") || combined.contains("ring")
                || combined.contains("gear") || combined.contains("齿轮") || combined.contains("rotor")
                || combined.contains("foil") || combined.contains("spring")
                || combined.contains("casing") || combined.contains("frame") || combined.contains("hull")
                || combined.contains("circuit") || combined.contains("电路")
                || combined.contains("motor") || combined.contains("piston") || combined.contains("pump")
                || combined.contains("tool") || combined.contains("mold") || combined.contains("shape")
                || combined.contains("nugget") || combined.contains("粒")
                || combined.contains("tiny") || combined.contains("small")) {
            return false;
        }
        if (path.contains("ingot") || disp.endsWith(" ingot") || disp.equals("ingot") || disp.endsWith("锭")) {
            return true;
        }
        if ("minecraft:coal".equals(reg) || "minecraft:diamond".equals(reg) || "minecraft:emerald".equals(reg)
                || "minecraft:redstone".equals(reg) || "minecraft:glowstone_dust".equals(reg)
                || "minecraft:quartz".equals(reg) || "minecraft:clay_ball".equals(reg)
                || "minecraft:cobblestone".equals(reg) || "minecraft:sand".equals(reg)
                || "minecraft:gravel".equals(reg) || "minecraft:log".equals(reg) || "minecraft:log2".equals(reg)
                || "minecraft:leather".equals(reg) || "minecraft:slime_ball".equals(reg)
                || "minecraft:ender_pearl".equals(reg) || "minecraft:blaze_rod".equals(reg)
                || "ic2:itemharz".equals(reg)) {
            return true;
        }
        // 同时兼容原版/模组矿石路径命名以及 GT 矿石方块与粗矿前缀
        return path.startsWith("ore_") || path.endsWith("_ore")
                || path.startsWith("gt.blockores") || path.startsWith("rawore");
    }

    private static boolean isTrivialStorageUnpackOrNuggetRecipe(RecipeStep step) {
        if (step == null || step.isMachineRecipe()) return false;
        if (step.kind != RecipeStep.Kind.CRAFTING_2X2 && step.kind != RecipeStep.Kind.CRAFTING_3X3) return false;
        int consumedSpecs = 0;
        int totalConsumedItems = 0;
        for (IngredientSpec sp : step.inputs) {
            if (sp.isProgrammedCircuit || sp.nonConsumed) continue;
            consumedSpecs++;
            totalConsumedItems += sp.count;
        }
        if (consumedSpecs == 1 && totalConsumedItems == 1 && step.primaryOutputCount == 9) {
            return true; // 1 个存储块 -> 9 个锭 / 1 个锭 -> 9 个粒（解包配方）
        }
        if (step.primaryOutputCount == 1 && (totalConsumedItems == 9 || totalConsumedItems == 4) && consumedSpecs == 1) {
            return true; // 9 个粒 -> 1 个锭 / 4 个小撮粉 -> 1 个粉（打包配方）
        }
        if (step.primaryOutputCount == 1 && totalConsumedItems == 2 && consumedSpecs == 1) {
            for (IngredientSpec sp : step.inputs) {
                if (sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
                String inReg = sp.alternatives.get(0).registryId;
                if (inReg != null && inReg.toLowerCase(java.util.Locale.ROOT).contains("slab")) {
                    return true; // 2 个半砖（如 SearedSlab@1）回拼 1 个整砖块（Smeltery@4）
                }
            }
        }
        if (step.primaryOutputCount == 1 && consumedSpecs == 9 && totalConsumedItems == 9) {
                // 9 个相同金属粒/小撮粉摆满 3x3 合成 1 个锭/粉
                ItemKey first = step.inputs.get(0).alternatives.isEmpty() ? null : step.inputs.get(0).alternatives.get(0);
                if (first != null) {
                    boolean allSame = true;
                    for (IngredientSpec sp : step.inputs) {
                        if (sp.alternatives.isEmpty() || !sp.alternatives.get(0).matches(first)) {
                            allSame = false;
                            break;
                        }
                    }
                    if (allSame) return true;
                }
            }
            return false;
        }

    /**
     * 纯无头可测策略：对所有短杆与长杆类物品（{@code stick*}、{@code stickLong*}、{@code rod*}、{@code *杆}），
     * 优先选择挤压机（{@code gt.recipe.extruder}），排在车床（{@code gt.recipe.lathe}）、锻造锤和工作台锉刀之前。
     */
    public static final class RodPriorityPolicy {
        private RodPriorityPolicy() {}

        public static boolean isRodTypeTarget(ItemKey target) {
            if (target == null || target.isFluid() || target.isSmelteryFluid()) return false;
            String id = target.registryId != null ? target.registryId.toLowerCase(java.util.Locale.ROOT) : "";
            if ("minecraft:stick".equals(id) || "minecraft:blaze_rod".equals(id) || "minecraft:fishing_rod".equals(id)) {
                return false;
            }
            // 排除 GT 模具与挤压机模具（gregtech:gt.metaitem.01@32300..32399）
            if (("gregtech:gt.metaitem.01".equals(id) || "gregtech:gt.metaitem.02".equals(id)
                    || "gregtech:gt.metaitem.03".equals(id)) && target.meta >= 32300 && target.meta < 32400) {
                return false;
            }
            for (String tag : target.oreTags) {
                if (tag == null || tag.isEmpty()) continue;
                if ("stickWood".equals(tag) || tag.startsWith("craftingTool")) continue;
                if (tag.startsWith("stick") || tag.startsWith("rod")) {
                    return true;
                }
            }
            String dn = target.displayName != null ? target.displayName.trim().toLowerCase(java.util.Locale.ROOT) : "";
            if (dn.contains("mold") || dn.contains("shape") || dn.contains("模具") || dn.contains("fishing")) {
                return false;
            }
            if (dn.endsWith(" rod") || "rod".equals(dn) || (dn.endsWith("杆") && !dn.contains("活塞") && !dn.contains("拉杆"))) {
                return true;
            }
            return id.endsWith("_rod") || id.contains(":rod_") || id.contains(":stick_");
        }

        public static int extruderPriorityRank(boolean isRodTarget, String machineId) {
            if (!isRodTarget) return 0;
            return "gt.recipe.extruder".equals(machineId) ? 0 : 1;
        }
    }
}
