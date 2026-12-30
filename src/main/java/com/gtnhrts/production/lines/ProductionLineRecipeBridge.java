package com.gtnhrts.production.lines;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.world.StorageAccessConfig;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 将 {@link ProductionLine} 条目（{@link ProductionLine.Mode#BLACK_BOX} 与 {@link ProductionLine.Mode#PASSIVE}）
 * 转换为标准 {@link RecipeStep} 与 {@link WorldStation} 供 {@code ProductionPlanner} 使用的纯 Java 配方与虚拟站点桥接器。
 *
 * <p>注意：{@link ProductionLine.Mode#SINGLE_MACHINE_PROXY} 无需在此生成自定义配方 ——
 * 其绑定的机器站点照常被扫描发现并自动继承 100% 原生 GT/原版配方，而 {@code ProductionJob} 在执行阶段会将其路由至
 * {@code ProductionLineAction} + {@link VirtualMachineShadow}。</p>
 */
public final class ProductionLineRecipeBridge {
    private ProductionLineRecipeBridge() {}

    /**
     * 面向产线端口路由、AE2 无线输出端口、BLACK_BOX 基线取物钳制以及部分投料影子批次核算的纯 Java 无头可测策略集。
     */
    public static final class LineExecutionPolicy {
        private LineExecutionPolicy() {}

        /** 当 {@code portPos} 是零走位虚拟端口 {@link WorldStation#AE2_WIRELESS_POS} 时返回 true（切勿寻路走到 y=-1000！）。 */
        public static boolean isWirelessAe2Port(BlockPos3 portPos) {
            return WorldStation.AE2_WIRELESS_POS.equals(portPos);
        }

        /** 只有被动产线可以直接取旧库存。主动投料的产线只取本轮新增的部分。 */
        public static int computeClampableHarvest(ProductionLine.Mode mode, int remainingNeed, int liveCount, int baseline) {
            if (remainingNeed <= 0 || liveCount <= 0) return 0;
            int avail = (mode == ProductionLine.Mode.BLACK_BOX || mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY)
                    ? Math.max(0, liveCount - Math.max(0, baseline))
                    : liveCount;
            return Math.min(remainingNeed, avail);
        }

        /**
         * 计算目前已有多少个完整配方批次所需的 100% 原料被成功投入到 {@code INPUT_PORT} 中，
         * 防止输入端口满载阻塞时向 {@link VirtualMachineShadow} 注入虚幻批次。
         */
        public static int computeFullyFedBatches(int totalBatches,
                                                 Map<ItemKey, Integer> totalConsumedInputs,
                                                 Map<ItemKey, Integer> remainingItems,
                                                 Map<ItemKey, Integer> remainingFluids) {
            return computeFullyFedBatches(totalBatches, totalConsumedInputs, remainingItems, remainingFluids, key -> true);
        }

        public static int computeFullyFedBatches(int totalBatches, Map<ItemKey, Integer> totalConsumedInputs,
                                                 Map<ItemKey, Integer> remainingItems, Map<ItemKey, Integer> remainingFluids,
                                                 java.util.function.Predicate<ItemKey> include) {
            if (totalBatches <= 0) return 0;
            if (totalConsumedInputs == null || totalConsumedInputs.isEmpty()) return totalBatches;
            int minComplete = totalBatches;
            for (Map.Entry<ItemKey, Integer> e : totalConsumedInputs.entrySet()) {
                ItemKey key = e.getKey();
                int totalReq = e.getValue() != null ? e.getValue() : 0;
                if (key == null || totalReq <= 0 || !include.test(key)) continue;
                int rem = lookupRemaining(key.isFluid() ? remainingFluids : remainingItems, key);
                int fed = Math.max(0, totalReq - Math.max(0, rem));
                // 拆分的替代材料或概率耗材总量可能不能整除批次，不能向下取整每批用量。
                int batchesForInput = (int) ((long) fed * totalBatches / totalReq);
                if (batchesForInput < minComplete) {
                    minComplete = batchesForInput;
                }
            }
            return Math.max(0, minComplete);
        }

        /** 多种料共用一个箱子时，先投配方中完成比例最低的原料，避免第一种料占满所有空位。 */
        public static Iterable<Map.Entry<ItemKey, Integer>> feedOrder(
                Map<ItemKey, Integer> needs, Map<ItemKey, Integer> totals) {
            if (needs.size() < 2) return needs.entrySet();
            List<Map.Entry<ItemKey, Integer>> order = new ArrayList<>(needs.entrySet());
            order.sort((a, b) -> {
                long totalA = Math.max(1, totals.getOrDefault(a.getKey(), a.getValue()));
                long totalB = Math.max(1, totals.getOrDefault(b.getKey(), b.getValue()));
                return Long.compare(b.getValue() * totalA, a.getValue() * totalB);
            });
            return order;
        }

        private static int lookupRemaining(Map<ItemKey, Integer> remMap, ItemKey key) {
            if (remMap == null || remMap.isEmpty() || key == null) return 0;
            Integer exact = remMap.get(key);
            if (exact != null) return Math.max(0, exact);
            int sum = 0;
            for (Map.Entry<ItemKey, Integer> re : remMap.entrySet()) {
                if (re.getKey() != null && re.getValue() != null && re.getValue() > 0 && re.getKey().matches(key)) {
                    sum += re.getValue();
                }
            }
            return sum;
        }
    }

    /**
     * 从桥接生成的 {@code RecipeStep.recipeId} 中提取底层学习周期键（BLACK_BOX 模式为 {@link ProductionLine.LineRecipe#recipeId}，
     * PASSIVE 模式为 {@code "passive:" + pout.canonicalKey()}）。
     */
    public static String extractLineRecipeId(String stepRecipeId) {
        return extractLineRecipeId(stepRecipeId, null);
    }

    public static String extractLineRecipeId(String stepRecipeId, String lineId) {
        if (stepRecipeId == null || stepRecipeId.isEmpty()) return "";
        if (stepRecipeId.startsWith("blackbox:")) {
            // 格式："blackbox:<lineId>:<lineRecipeId>:<primaryCanonicalKey>"
            int afterPrefix;
            if (lineId != null && !lineId.isEmpty() && stepRecipeId.startsWith("blackbox:" + lineId + ":")) {
                afterPrefix = ("blackbox:" + lineId + ":").length();
            } else {
                int firstColon = stepRecipeId.indexOf(':');
                int secondColon = stepRecipeId.indexOf(':', firstColon + 1);
                if (secondColon < 0) return stepRecipeId;
                afterPrefix = secondColon + 1;
            }
            int lastAt = stepRecipeId.lastIndexOf('@');
            int searchEnd = lastAt > afterPrefix ? lastAt : stepRecipeId.length();
            int lastColon = stepRecipeId.lastIndexOf(':', searchEnd - 1);
            if (lastColon < afterPrefix) {
                return stepRecipeId.substring(afterPrefix);
            }
            // <primaryCanonicalKey> 通常形如 "<namespace>:<path>@<meta>"（内部含 1 个冒号）；
            // 若在 >= afterPrefix 处存在更早的冒号，则该冒号用于分隔 <lineRecipeId> 与 <namespace>。
            int prevColon = stepRecipeId.lastIndexOf(':', lastColon - 1);
            int cutAt = prevColon >= afterPrefix ? prevColon : lastColon;
            return stepRecipeId.substring(afterPrefix, cutAt);
        }
        if (stepRecipeId.startsWith("passive:")) {
            // 桥接器生成的格式："passive:<lineId>:<pout.canonicalKey()>" -> 统一归一化为 "passive:<pout.canonicalKey()>"
            if (lineId != null && !lineId.isEmpty() && stepRecipeId.startsWith("passive:" + lineId + ":")) {
                return "passive:" + stepRecipeId.substring(("passive:" + lineId + ":").length());
            }
            int firstColon = stepRecipeId.indexOf(':');
            int secondColon = stepRecipeId.indexOf(':', firstColon + 1);
            if (secondColon > firstColon) {
                int thirdColon = stepRecipeId.indexOf(':', secondColon + 1);
                if (thirdColon > secondColon) {
                    return "passive:" + stepRecipeId.substring(secondColon + 1);
                }
            }
            return stepRecipeId;
        }
        return stepRecipeId;
    }

    /** 每次按当前权限生成虚拟站点和配方，不在实际机器坐标下保留过期的虚拟站点。 */
    public static List<ProductionLine> activeLines() {
        List<ProductionLine> lines = ProductionLineStore.get().getAllLines();
        lines.removeIf(line -> line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY
                || !StorageAccessConfig.get().isLinePermitted(line));
        return lines;
    }

    public static boolean routedExtra(ProductionLine line, ItemKey primary, ItemKey extra) {
        return line != null && line.mode != ProductionLine.Mode.PASSIVE && !primary.equals(extra)
                && line.routesOutput(primary) && line.routesOutput(extra) && !line.findOutputPortsFor(extra).isEmpty();
    }

    public static boolean canDeliver(ProductionLine line, ItemKey target) {
        for (ProductionLine.PortBinding port : line.findOutputPortsFor(target)) {
            if (StorageAccessConfig.get().isLinePortPermitted(line, port.pos)) return true;
        }
        return false;
    }

    /** 为所有已启用的 BLACK_BOX 与 PASSIVE 产线构建虚拟 {@link WorldStation} 站点条目。 */
    public static List<WorldStation> buildVirtualLineStations(List<ProductionLine> lines) {
        if (lines == null || lines.isEmpty()) return Collections.emptyList();
        List<WorldStation> out = new ArrayList<>();
        for (ProductionLine line : lines) {
            if (line == null || !line.enabled) continue;
            if (line.mode == ProductionLine.Mode.BLACK_BOX || line.mode == ProductionLine.Mode.PASSIVE) {
                if (!line.outputPorts.isEmpty()) {
                    out.add(WorldStation.productionLine(line));
                }
            }
        }
        return out;
    }

    /**
     * 查找所有已启用的 {@link ProductionLine.Mode#BLACK_BOX} 与 {@link ProductionLine.Mode#PASSIVE} 产线中
     * 能够产出目标物品 {@code target} 的全部 {@link RecipeStep}。
     */
    public static List<RecipeStep> findRecipesProducing(ItemKey target) {
        List<ProductionLine> lines = activeLines();
        lines.removeIf(line -> !canDeliver(line, target));
        return findRecipesProducing(target, lines, ProductionLineStore.get());
    }

    public static List<RecipeStep> findRecipesProducing(ItemKey target, List<ProductionLine> lines, ProductionLineStore store) {
        if (target == null || lines == null || lines.isEmpty()) return Collections.emptyList();
        List<RecipeStep> out = new ArrayList<>();
        for (ProductionLine line : lines) {
            if (line == null || !line.enabled || line.outputPorts.isEmpty()) continue;
            if (line.mode == ProductionLine.Mode.BLACK_BOX && !line.inputPorts.isEmpty()) {
                for (ProductionLine.LineRecipe r : line.blackBoxRecipes) {
                    if (r == null || r.outputs.isEmpty()) continue;
                    int matchIdx = -1;
                    for (int i = 0; i < r.outputs.size(); i++) {
                        RecipeStep.ItemAmount oa = r.outputs.get(i);
                        if (oa != null && oa.item != null && oa.count > 0 && oa.item.matches(target)) {
                            matchIdx = i;
                            break;
                        }
                    }
                    if (matchIdx < 0) continue;

                    RecipeStep.ItemAmount primary = r.outputs.get(matchIdx);
                    List<IngredientSpec> inputs = new ArrayList<>();
                    for (RecipeStep.ItemAmount ia : r.inputs) {
                        if (ia != null && ia.item != null && ia.count > 0) {
                            inputs.add(IngredientSpec.consumed(ia.item, ia.count));
                        }
                    }
                    List<RecipeStep.ItemAmount> extras = new ArrayList<>();
                    for (int i = 0; i < r.outputs.size(); i++) {
                        if (i == matchIdx) continue;
                        RecipeStep.ItemAmount ex = r.outputs.get(i);
                        if (ex != null && ex.item != null && ex.count > 0) {
                            // Draft validation has no live world. Runtime recipes also require a permitted port.
                            if (routedExtra(line, primary.item, ex.item) && (store == null || canDeliver(line, ex.item)))
                                extras.add(ex);
                        }
                    }
                    int estTicks = store != null
                            ? (int) Math.round(store.getLearnedCycleTicks(line.id, r.recipeId, 80.0D))
                            : 80;
                    out.add(new RecipeStep(
                            "blackbox:" + line.id + ":" + r.recipeId + ":" + primary.item.canonicalKey(),
                            RecipeStep.Kind.BLACKBOX_LINE,
                            line.virtualStationMachineId(),
                            0, -1, 0, false, false, 10000, -1, 0,
                            Math.max(20, estTicks),
                            inputs,
                            Collections.emptyList(),
                            false,
                            primary.item,
                            primary.count,
                            extras
                    ).withProductsOf(r));
                }
            } else if (line.mode == ProductionLine.Mode.PASSIVE) {
                for (ItemKey pout : line.passiveOutputs) {
                    if (pout != null && pout.matches(target)) {
                        int perBatch = pout.isFluid() ? 1000 : 1;
                        int estTicks = store != null
                                ? (int) Math.round(store.getLearnedCycleTicks(line.id, "passive:" + pout.canonicalKey(), 60.0D))
                                : 60;
                        out.add(new RecipeStep(
                                "passive:" + line.id + ":" + pout.canonicalKey(),
                                RecipeStep.Kind.PASSIVE_LINE,
                                line.virtualStationMachineId(),
                                0, -1, 0, false, false, 10000, -1, 0,
                                Math.max(20, estTicks),
                                Collections.emptyList(),
                                Collections.emptyList(),
                                false,
                                pout,
                                perBatch,
                                Collections.emptyList()
                        ));
                    }
                }
            }
        }
        return out;
    }
}
