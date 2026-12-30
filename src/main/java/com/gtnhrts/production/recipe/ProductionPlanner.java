package com.gtnhrts.production.recipe;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 多阶段生产链求解器：支持类似 NEI-RecipeTree 的分层树状输出、一等公民级流体合成链、
 * 多方块/EBF 炉温/超净间校验、GT 工具自动合成、按物品绑定用户指定配方以及有界搜索开销保证。
 */
public final class ProductionPlanner {
    /** 合并前的工序数量上限，需要容纳复杂机器和火箭的完整配方树。 */
    public static final int MAX_RAW_STAGES = 2048;
    /** 缺料诊断树最大递归展开层数上限，兼顾深层机器组件缺口下钻定位与主线程栈安全。 */
    public static final int MAX_DIAGNOSTIC_DEPTH = 32;

    /** 为工具、产物和背包中的其他物品预留一半空间。 */
    public static final int MAX_INVENTORY_SLOTS_PER_STAGE = 18;
    public static final int BUCKETS_PER_WAVE = 4;
    /** 同等级的最高级机器达到这个数量后，分工时只考虑这一级。 */
    public static final int ENOUGH_TOP_TIER_PEERS = 4;

    private ProductionPlanner() {}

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
                                      Consumer<ProductionPlan> onDiagnostic,
                                      BooleanSupplier cancelled) {
        return planWithPreview(target, count, produceAdditional, initialStock, availableStations, recipeSource,
                pinnedRecipes, autoFluidCellKey, origin, onDiagnostic, cancelled, Map.of());
    }

    public static ProductionPlan planWithPreview(ItemKey target, int count, boolean produceAdditional,
                                      Map<ItemKey, Integer> initialStock, List<WorldStation> availableStations,
                                      IRecipeSource recipeSource, Map<String, String> pinnedRecipes,
                                      ItemKey autoFluidCellKey, BlockPos3 origin,
                                      Consumer<ProductionPlan> onDiagnostic,
                                      BooleanSupplier cancelled, Map<ItemKey, Integer> recovered) {
        Map<ItemKey, Integer> initialCopy = copyPositiveStock(initialStock);
        if (target == null || count <= 0) {
            ItemKey safeTarget = target != null ? target : ItemKey.of("unknown");
            return ProductionPlan.fail(safeTarget, count, initialCopy,
                    Collections.emptyList(),
                    RecipeTreeNode.missingLeaf(safeTarget, Math.max(1, count), 0, false,
                            RtsI18n.tr("gtnhrts.plan.invalid_target", "Invalid target")),
                    RtsI18n.tr("gtnhrts.plan.invalid_target_desc", "Invalid production target or count"));
        }

        // 只隔离本单明确要求重做的初始现货。保留真实快照供界面显示，后续工序仍能用本单产物。
        var fresh = ProductionQueue.freshInputs(pinnedRecipes);
        Map<ItemKey, Integer> usable = initialCopy;
        if (!fresh.isEmpty()) {
            usable = new LinkedHashMap<>(initialCopy);
            usable.replaceAll((item, countInStock) -> {
                for (var key : fresh) if (item.matches(key))
                    return Math.min(countInStock, recovered.getOrDefault(item, 0));
                return countInStock;
            });
            usable.values().removeIf(n -> n <= 0);
        }
        var kit = ProductionQueue.kitTargets(pinnedRecipes);
        var needs = new LinkedHashMap<ItemKey, Integer>();
        if (!kit.isEmpty()) {
            usable = new LinkedHashMap<>(usable);
            // Confirmed receipts are already finished products. Keep them out of the ingredient pool.
            for (var part : kit.entrySet()) {
                var item = part.getKey();
                int total = Math.multiplyExact(part.getValue(), count);
                int done = Math.min(total, recovered.getOrDefault(item, 0));
                if (done > 0) usable.computeIfPresent(item, (k, n) -> Math.max(0, n - done));
                if (done < total) needs.put(item, total - done);
            }
        }
        recipeSource = ToolReplacement.forOrder(target, count, pinnedRecipes, recipeSource, usable);
        boolean manualTree = pinnedRecipes != null && pinnedRecipes.containsKey(ProductionQueue.MANUAL_TREE_KEY);
        if (manualTree) recipeSource = manualTreeSource(recipeSource, pinnedRecipes);
        ReachabilityMap reachability = recipeSource.computeReachability(usable, availableStations);
        RecipeSearch state = new RecipeSearch(usable, availableStations, recipeSource,
                pinnedRecipes, reachability, origin, cancelled);
        if (!kit.isEmpty()) {
            // A diagnostic and a real search each get one inventory for the entire kit.
            RecipeTreeNode diagnostic = null;
            if (onDiagnostic != null) {
                diagnostic = state.diagnoseKit(target, count, needs);
                onDiagnostic.accept(PlanDiagnostics.failure(target, count, count, true, initialCopy, diagnostic));
                state.restartSearchTimer();
            }
            var root = state.solveKit(target, count, needs);
            if (root == null && diagnostic == null) {
                var clean = new RecipeSearch(usable, availableStations, recipeSource, pinnedRecipes,
                        reachability, origin, cancelled);
                diagnostic = clean.diagnoseKit(target, count, needs);
            }
            if (root == null && !diagnostic.missing) {
                // A later part may require the only stock used by an earlier alternative. Replay the
                // joint diagnostic choice before giving up, without relaxing any manual constraints.
                state = state.forReplay(PlanDiagnostics.replaySource(diagnostic));
                root = state.solveKit(target, count, needs);
            }
            if (root != null) {
                if (!recovered.isEmpty()) {
                    var remaining = root.children.iterator();
                    var all = new ArrayList<RecipeTreeNode>();
                    for (var part : kit.entrySet()) {
                        int total = part.getValue() * count;
                        int n = needs.getOrDefault(part.getKey(), 0);
                        all.add(n == 0 ? RecipeTreeNode.fromStock(part.getKey(), total, false)
                                : remaining.next().withDelivered(total - n));
                    }
                    root = RecipeTreeNode.kit(target, count, all);
                }
                return state.finishPlan(target, count, root, autoFluidCellKey, initialCopy, availableStations, recipeSource);
            }
            return PlanDiagnostics.failure(target, count, count, true, initialCopy, diagnostic);
        }
        int needed = count;
        if (!produceAdditional) {
            int have = state.countMatching(target);
            if (have >= count) {
                return ProductionPlan.ok(target, count, Collections.emptyList(), Collections.emptyMap(),
                        initialCopy, RecipeTreeNode.fromStock(target, count, false));
            }
            needed = count - have;
        }

        if (manualTree && ProductionQueue.lookupPinnedValue(pinnedRecipes, target) == null) {
            if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException();
            ProductionPlan waiting = waitingForSelection(target, count, needed, initialCopy);
            if (onDiagnostic != null) onDiagnostic.accept(waiting);
            return waiting;
        }

        // 刚按清单补过料时，先用现在的机器、真实库存和最新配方复核原路线。失效就继续正常求解。
        RefillRoutes refills = recipeSource.refillRoutes();
        RefillRoutes.Hint hint = refills == null ? null
                : refills.lookup(target, needed, pinnedRecipes, usable, availableStations);
        if (hint != null && hint.replay.stillAvailable(recipeSource)) {
            RecipeSearch guided = state.forReplay(hint.replay);
            RecipeTreeNode filled = guided.solveSelectedRoute(target, needed, hint.choices);
            if (filled != null) {
                // 补料后可能已有普通炉或耐用工具，限时复查自动选中的备用路线。
                // 仍不可行时保留原来通过验证的方案。
                if (state.hasCostRoute(target) || guided.usedAutomaticFallback(pinnedRecipes)) {
                    RecipeTreeNode alternative = state.solveShortRoute(target, needed);
                    if (alternative != null) {
                        return state.finishPlan(target, count, alternative, autoFluidCellKey, initialCopy,
                                availableStations, recipeSource);
                    }
                }
                return guided.finishPlan(target, count, filled, autoFluidCellKey, initialCopy, availableStations, recipeSource);
            }
        }

        RecipeTreeNode precomputedDiagTree = null;
        if (onDiagnostic != null) {
            precomputedDiagTree = state.buildDiagnosticTree(target, needed, count);
            onDiagnostic.accept(ProductionPlan.fail(target, count, initialCopy,
                    collectLeafMissingRequirements(precomputedDiagTree), precomputedDiagTree, ""));
            state.restartSearchTimer();
        }
        RecipeTreeNode solvedTree = state.solve(target, needed);
        if (solvedTree == null && state.wasTruncated() && reachability != null) {
            int depthFromStock = reachability.getDepth(target);
            if (depthFromStock >= 0 && depthFromStock <= 4) {
                // 一条深链耗尽预算后，从原库存重新核对短链；可达性只引导搜索，全部工序仍需实际规划成功。
                RecipeSearch shortSearch = new RecipeSearch(usable, availableStations, recipeSource,
                        pinnedRecipes, reachability, origin, cancelled);
                RecipeTreeNode shortTree = shortSearch.solveShortRoute(target, needed, depthFromStock);
                if (shortTree != null) {
                    state = shortSearch;
                    solvedTree = shortTree;
                }
            }
        }
        if (solvedTree == null) {
            // 诊断树可能找到首次搜索遗漏的路线。沿这条路线重新核算真实用量，成功后才交给执行器。
            if (precomputedDiagTree == null) {
                precomputedDiagTree = state.buildDiagnosticTree(target, needed, count);
            } else if (precomputedDiagTree.hasUnverifiedBranch && reachability != null) {
                // 快速预览和完整求解都失败后，只复查一次未完成的树。完全缺料时还要展开模具和工具。
                RecipeTreeNode retry = state.retryDiagnosticTree(target, needed, count);
                if (!retry.hasUnverifiedBranch) precomputedDiagTree = retry;
            }
            if (precomputedDiagTree != null && !precomputedDiagTree.missing) {
                Map<String, String> guidedPins = new LinkedHashMap<>();
                if (pinnedRecipes != null) {
                    guidedPins.putAll(pinnedRecipes);
                }
                PlanDiagnostics.collectDiagnosticGuidedPins(precomputedDiagTree, guidedPins);
                RecipeSearch rescueState = state.forReplay(PlanDiagnostics.replaySource(precomputedDiagTree));
                RecipeTreeNode rescued = rescueState.solveSelectedRoute(target, needed, guidedPins);
                if (rescued != null) {
                    state = rescueState;
                    solvedTree = rescued;
                }
            }
        }
        if (solvedTree != null) {
            return state.finishPlan(target, count, solvedTree, autoFluidCellKey, initialCopy, availableStations, recipeSource);
        }

        String limit = state.limitReason();
        if (!limit.isEmpty() && (precomputedDiagTree == null || !precomputedDiagTree.missing || precomputedDiagTree.hasUnverifiedBranch)) {
            return ProductionPlan.fail(target, count, initialCopy, List.of(),
                    precomputedDiagTree == null ? null : precomputedDiagTree.unverifiedRoute(), limit);
        }
        return PlanDiagnostics.failure(target, count, needed, produceAdditional, initialCopy, precomputedDiagTree);
    }

    /**
     * 整单缺料时按同一份库存、做法和设备重新试算。不能拿某一项原料的比例去缩放整棵树，
     * 多道工序可能共用材料或整批产出。只提供已完整通过规划的数量，开工时照常复核。
     */
    public static int smallerOrder(ProductionPlan failed, List<WorldStation> stations, IRecipeSource recipes,
                                   Map<String, String> pins, ItemKey cell, BlockPos3 feet,
                                   Map<ItemKey, Integer> recovered, BooleanSupplier cancelled) {
        if (!failed.materialShortage()) return 0;
        return smallerOrder(failed.targetCount, quantity ->
                planWithPreview(failed.target, quantity, true, failed.initialStockSnapshot, stations,
                        recipes, pins, cell, feet, null, cancelled, recovered).success, cancelled);
    }

    public static int smallerOrder(int requested, java.util.function.IntPredicate canMake, BooleanSupplier cancelled) {
        if (requested <= 1 || cancelled.getAsBoolean() || !canMake.test(1)) return 0;
        int possible = 1, upper = requested;
        while (possible + 1 < upper) {
            if (cancelled.getAsBoolean()) return 0;
            int middle = possible + (upper - possible) / 2;
            if (canMake.test(middle)) possible = middle;
            else upper = middle;
        }
        return cancelled.getAsBoolean() ? 0 : possible;
    }

    /** 空白树只提供选配方的入口。未选成品时没有实际用料，不把成品本身列为缺料。 */
    static ProductionPlan waitingForSelection(ItemKey target, int count, int needed, Map<ItemKey, Integer> stock) {
        String reason = PlanDiagnostics.missingPatternReason();
        return ProductionPlan.fail(target, count, stock, List.of(),
                RecipeTreeNode.missingLeaf(target, needed, 0, false, reason), target.displayName + " · " + reason);
    }

    /**
     * 只向求解和缺料诊断开放本单选中的工序。沿用原有的扣库存、工具预留、机器检查与回收保护。
     * 未选的物品连配方索引都不查，也不借用自动模式的全图可达性或补料路线缓存。
     */
    private static IRecipeSource manualTreeSource(IRecipeSource source, Map<String, String> pins) {
        return key -> {
            String pin = ProductionQueue.lookupPinnedValue(pins, key);
            if (pin == null) return List.of();
            List<RecipeStep> matches = new ArrayList<>();
            for (RecipeStep step : source.enabledProductionRecipes(key)) {
                if (matchesTargetOrToolFamily(step.primaryOutput, key) && PinnedRecipeSpec.matchesPinned(step, pin)) {
                    matches.add(step);
                }
            }
            // 旧入口有时只带机器名，同一台机器有多张配方时不能替玩家挑一张。
            if (matches.size() > 1 && !PinnedRecipeSpec.hasExplicitRecipeConstraint(pin)) {
                // 同一张旧卡拆出的耐久和一次性工具分支仍是同一配方，保留原有机器名固定。
                var original = matches.get(0).beforeToolSplit();
                if (original == null || matches.stream().anyMatch(step -> step.beforeToolSplit() != original))
                    return List.of();
            }
            return matches;
        };
    }

    /** 右键菜单先排除不能使用的机器，按整单耗材、工时和库存逐项试算，匠魂冶炼炉路线排在最后。 */
    public static List<RecipeStep> recipeChoiceCandidates(ItemKey item, int quantity,
            Map<ItemKey, Integer> stock, List<WorldStation> stations, IRecipeSource source, BlockPos3 origin) {
        ReachabilityMap reach = source.computeReachability(stock, stations);
        RecipeSearch state = new RecipeSearch(stock, stations, source, Collections.emptyMap(), reach, origin, () -> false);
        return state.recipeChoiceCandidates(item, quantity);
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

    // 注册顺序只用于回查原配方。保留首项，避免重复项占用搜索预算。
    static List<RecipeStep> uniqueRecipes(List<RecipeStep> recipes) {
        if (recipes == null || recipes.isEmpty()) return List.of();
        if (recipes.size() == 1 && recipes.get(0) != null) return recipes;
        Map<String, RecipeStep> choices = new LinkedHashMap<>();
        for (var step : recipes) if (step != null) choices.putIfAbsent(step.successfulRouteSignature(), step);
        return choices.size() == recipes.size() ? recipes : List.copyOf(choices.values());
    }

    /** 手动查缺口时也允许选择尚未备料、尚未建造对应机器的路线。 */
    public static List<RecipeStep> diagnosticRecipeChoices(ItemKey item, IRecipeSource source) {
        List<RecipeStep> ordered = new ArrayList<>(uniqueRecipes(source.enabledProductionRecipes(item)));
        ordered.removeIf(step -> !matchesTargetOrToolFamily(step.primaryOutput, item));
        QuestRecipeHints hints = QuestRecipeHints.current();
        Comparator<RecipeStep> order = Comparator.comparingInt(hints::score).reversed();
        if (isMoltenPolyethylene(item)) {
            order = Comparator.comparingInt(ProductionPlanner::polymerizationMenuRank)
                    .thenComparingInt(s -> usesEthylene(s) ? s.requiredCircuit : 0)
                    .thenComparing(order);
        }
        ordered.sort(Comparator.comparing(RecipeStep::isTinkersSmelteryRecipe).thenComparing(order));
        return ordered;
    }

    /** 分组内保留原有推荐顺序和每一条可手选路线。 */
    public record StationChoices(List<RecipeStep> recipes, int matchingCount, Map<RecipeStep, WorldStation> stations) {
        public StationChoices {
            recipes = List.copyOf(recipes);
            stations = Map.copyOf(stations);
        }

        public RecipeStep selected(RecipeStep current, String pin) {
            RecipeStep match = null;
            boolean ambiguous = false;
            for (var step : recipes) {
                if (pin != null && !PinnedRecipeSpec.matchesExactRecipe(step, pin)) continue;
                if (step.sameIndexedRecipe(current)) return step;
                if (pin == null) continue;
                if (match != null) ambiguous = true;
                match = step;
            }
            return ambiguous ? null : match;
        }

        public StationChoices(List<RecipeStep> recipes, int matchingCount) {
            this(recipes, matchingCount, Map.of());
        }

        public List<RecipeStep> matching() { return recipes.subList(0, matchingCount); }
        public WorldStation station(RecipeStep step) { return step == null ? null : stations.get(step); }
    }

    /** 随身操作不需要世界中的设备。凿子等工具仍由整单规划检查。 */
    public static boolean canRunByHand(RecipeStep.Kind kind) {
        return kind == RecipeStep.Kind.CRAFTING_2X2 || kind == RecipeStep.Kind.CHISEL;
    }

    public static StationChoices treeRecipeChoices(ItemKey item, IRecipeSource source, List<WorldStation> stations) {
        List<RecipeStep> matching = new ArrayList<>(), missing = new ArrayList<>();
        Map<RecipeStep, WorldStation> installed = new LinkedHashMap<>();
        for (var recipe : diagnosticRecipeChoices(item, source)) {
            if (canRunByHand(recipe.kind)) {
                matching.add(recipe);
                continue;
            }
            var slots = StageMetrics.machineSlots(recipe);
            for (WorldStation station : stations) {
                if (slots.matchStation(station, recipe) == null) continue;
                installed.put(recipe, station);
                break;
            }
            (installed.containsKey(recipe) ? matching : missing).add(recipe);
        }
        int count = matching.size();
        matching.addAll(missing);
        return new StationChoices(matching, count, installed);
    }

    private static BlockPos3 resolveLivePlayerOriginOrNull() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.thePlayer != null) {
                return new BlockPos3(
                        (int) Math.floor(mc.thePlayer.posX),
                        (int) Math.floor(mc.thePlayer.posY + 0.52D),
                        (int) Math.floor(mc.thePlayer.posZ));
            }
        } catch (Throwable ignored) {}
        return null;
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

    public static List<ProductionPlan.MissingRequirement> collectLeafMissingRequirements(RecipeTreeNode root) {
        return PlanDiagnostics.collectLeafMissingRequirements(root);
    }

    /** 判断常见基础材料，用于矿辞选择和拆包识别。是否能直接采集由 RawMaterials 单独判断。 */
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
                if (tag.startsWith("ore") || tag.startsWith("rawOre") || tag.startsWith("crushed")
                        || "logWood".equals(tag) || "cobblestone".equals(tag)
                        || "sand".equals(tag) || "gravel".equals(tag)
                        || "dustRedstone".equals(tag) || "dustGlowstone".equals(tag)) {
                    return true;
                }
            }
        }
        String reg = key.registryId != null ? key.registryId.toLowerCase(Locale.ROOT) : "";
        int colon = reg.indexOf(':');
        String path = colon >= 0 ? reg.substring(colon + 1) : reg;
        String disp = key.displayName != null ? key.displayName.toLowerCase(Locale.ROOT) : "";
        String combined = path + " " + disp;

        // 加工零件、炽热锭和多倍锭需要继续向上游展开。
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

    /** 若 {@code key} 是任意 GT 撬棍或铁路（Railcraft）撬棍，则返回 true。 */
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

    /** 若 {@code recipeOut} 直接满足 {@code target}，或通过统一撬棍家族满足，则返回 true。 */
    static boolean matchesTargetOrToolFamily(ItemKey recipeOut, ItemKey target) {
        if (recipeOut == null || target == null) return false;
        if (recipeOut.matches(target)) return true;
        return isCrowbarKey(recipeOut) && isCrowbarKey(target);
    }

    /**
     * 估算 {@link ItemKey} 在 Minecraft 中的真实最大堆叠数（纯 Java 无头安全）。
     * 满流体桶与工具的 maxStackSize=1；空桶/末影珍珠=16；普通物品=64。
     */
    public static int estimateMaxStackSize(ItemKey key) {
        if (key == null || key.isFluid() || key.isSmelteryFluid()) return 64;
        try {
            ItemStack st = ItemKeyAdapter.toStack(key);
            if (st != null && st.getItem() != null) {
                return Math.max(1, st.getMaxStackSize());
            }
        } catch (Throwable ignored) {}
        String id = key.registryId != null ? key.registryId.toLowerCase(Locale.ROOT) : "";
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

    /** 计算某个阶段同时携带其全部消耗输入与工具所需的背包槽位总数。 */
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
     * 概率主产配方降权与安全初始批次放大策略：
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

    /** 缺料诊断和环路检查共用有限的计算时间，避免大型配方树长时间占用客户端线程。 */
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

    /** 根据单个工序的峰值需求和涉液工序数量，估算需要提前准备的通用流体单元。 */
    public static final class FluidCellBootstrapPolicy {
        private FluidCellBootstrapPolicy() {}

        /** 根据单阶段最大流体单元占用数与涉液阶段总数，计算常规涉液计划所需的空流体单元基准目标（12..64 个）。 */
        public static int computeTargetEmptyFluidCells(int maxStageCells, int fluidStageCount) {
            int safeMax = Math.max(1, maxStageCells);
            int safeStages = Math.max(1, fluidStageCount);
            return Math.min(64, Math.max(12, safeMax * 3 + Math.min(12, safeStages * 2)));
        }

        /**
         * 当基地内没有流体垃圾桶（{@code !hasFluidTrash}）且单方块机器存在超出其 16,000L 输出槽容量的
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

        /** 普通空单元只能盛装整桶流体。处理非整桶余量、等待机器排空时要单独留出通用单元。 */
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

        /** 前置工序只能使用主计划没有占用的初始库存。主计划稍后才会产出的物品暂时移出库存。 */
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
     * 控制多组件深层机器合成树（LV 组装机 -> IV 机器 / NASA 火箭）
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
                // 同时在每一层恒留 >= 1/8 余量保障首个候选缺料时仍能干净回溯到第 2 个合成候选（如合金炉 3:1 橡胶回退至化反 9:1 熔融橡胶）。
                int share = Math.max(64, Math.min(80000, (int) ((remGlobal * 7L) / 8L)));
                return Math.min(share, maxAssignable);
            }
            int fallbackShare = Math.max(48, Math.min(24000, remGlobal / 2));
            return Math.min(fallbackShare, maxAssignable);
        }
    }

    /**
     * 机器工序矿辞替代项整批粒度量化与输入槽位预算守卫。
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
     * 满容器和对应流体可能同时出现在库存快照中。用掉其中一项时，应同步减少另一项的可用量。
     * 例如合成用掉一个水单元后，不能再把它对应的 1,000 mB 水计入机器供液。
     */
    public static final class FluidContainerStockMirrorPolicy {
        private FluidContainerStockMirrorPolicy() {}

        /** 只记录已计入虚拟流体库存的满容器。单独出现的实物不需要同步扣减。 */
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
                if (ancestorContainer(ck, visiting)) {
                    lockedMb += (long) mCnt * (long) Math.max(1, info.amountMb);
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
            applyMirroredConsumption(stock, mirroredContainers, consumedKey, previousHave, amountRequested, null);
        }

        private static boolean ancestorContainer(ItemKey container, Set<ItemKey> visiting) {
            if (visiting == null) return false;
            for (ItemKey ancestor : visiting) {
                if (ancestor != null && !ancestor.isFluid() && !ancestor.isSmelteryFluid()
                        && (container.equals(ancestor) || (container.meta != ItemKey.WILDCARD_META
                        && container.matches(ancestor)))) return true;
            }
            return false;
        }

        static void applyMirroredConsumption(Map<ItemKey, Integer> stock,
                                             Map<ItemKey, Integer> mirroredContainers,
                                             ItemKey consumedKey, int previousHave,
                                             int amountRequested, Set<ItemKey> visiting) {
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
                        // 祖先容器仍占用剩余液量，但本次只能从已计入可用量的其他容器中扣除。
                        if (ancestorContainer(ck, visiting)) continue;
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
         * 当矿辞单变体归并将先前从初始库存暂扣的固体物品退回库存时，无损还原其对应的镜像容器份额与虚拟流体毫桶数。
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

    /**
     * 工作站距离与并行同级分片策略：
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
                if (s.isWirelessCraftingStation()) return s;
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
            if (cand.craftingPriority() != best.craftingPriority())
                return cand.craftingPriority() < best.craftingPriority();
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
     * 未指定 GT 工具材质时，先考虑能用现有材料做出的工具，再比较品质。
     * 从现有锭加工到螺丝虽然有好几步，通常仍比从头冶炼新合金更合适。
     */
    public static final class ToolMaterialSelectionPolicy {
        private ToolMaterialSelectionPolicy() {}

        /** 判断物品是否属于尚未冶炼成型的原矿、粉碎矿或矿粉（禁止将其误判为现成可机械冷加工的金属基材）。 */
        public static boolean isRawOreOrDustKey(ItemKey key) {
            if (key == null) return false;
            String reg = key.registryId != null ? key.registryId.toLowerCase(Locale.ROOT) : "";
            String disp = key.displayName != null ? key.displayName.toLowerCase(Locale.ROOT) : "";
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
                case ENDER_IO:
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
            String mid = sub.machineId != null ? sub.machineId.toLowerCase(Locale.ROOT) : "";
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

    /**
     * 同组 Chisel 方块之间可以直接转换。连续雕刻只会扩大搜索范围，还可能绕回原方块。
     * 存在直接合成路线时，优先比较这些路线。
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
     * 用从基础原料出发的合成深度给候选配方排序，防止少量现成成品把回收路线推到前面。
     * 只比较仍然缺少的原料。正向合成排在同层转换之前，反向拆解排在后面。
     */
    public static final class ForwardWavePolicy {
        /** 即使存在机器副产/转化配方，在自然世界中仍属于波次 0 底层采集起点的原生资源规范键集合。 */
        private static final Set<String> INTRINSIC_RAW_WORLD_KEYS = new HashSet<>(Arrays.asList(
                "minecraft:cobblestone@0", "minecraft:stone@0", "minecraft:gravel@0",
                "minecraft:sand@0", "minecraft:sand@1", "minecraft:dirt@0",
                "minecraft:clay_ball@0", "minecraft:flint@0",
                "minecraft:netherrack@0", "minecraft:soul_sand@0", "minecraft:end_stone@0", "minecraft:obsidian@0",
                "minecraft:coal@0", "minecraft:redstone@0", "minecraft:glowstone_dust@0", "minecraft:quartz@0",
                "minecraft:dye@4", "minecraft:reeds@0", "minecraft:leather@0", "minecraft:string@0",
                "minecraft:feather@0", "minecraft:bone@0", "minecraft:slime_ball@0",
                "minecraft:ender_pearl@0", "minecraft:blaze_rod@0", "ic2:itemharz@0",
                "fluid:water@0", "fluid:lava@0", "fluid:air@0", "fluid:oil@0", "fluid:naturalgas@0",
                "fluid:oilheavy@0", "fluid:oilmedium@0", "fluid:oillight@0", "fluid:saltwater@0",
                // GTNH 2.9.0 主世界地下流体的注册名。轻燃油、重燃油和裂化产物仍要沿炼油工序追溯。
                "fluid:gas_natural_gas@0", "fluid:liquid_light_oil@0", "fluid:liquid_medium_oil@0",
                "fluid:liquid_heavy_oil@0"
        ));

        private ForwardWavePolicy() {}

        static void addWorldMaterials(Map<ItemKey, Integer> materials) {
            for (String id : INTRINSIC_RAW_WORLD_KEYS) materials.put(ItemKey.fromCanonicalKey(id), 1);
            materials.put(ItemKey.of("IC2:itemHarz"), 1);
            materials.put(ItemKey.of("minecraft:iron_ore"), 1);
            materials.put(ItemKey.of("minecraft:gold_ore"), 1);
            materials.put(ItemKey.of("minecraft:diamond"), 1);
            materials.put(ItemKey.of("minecraft:emerald"), 1);
            for (int meta = 0; meta < 4; meta++) materials.put(ItemKey.of("minecraft:log", meta), 1);
            for (int meta = 0; meta < 2; meta++) materials.put(ItemKey.of("minecraft:log2", meta), 1);
        }

        /** 判断规范键是否属于固定锚定在固有波次 0 的世界原生采集物（原石、沙砾、原木、矿石、水、岩浆、树脂等）。 */
        public static boolean isIntrinsicRawBaseCanonicalKey(String canonicalKey) {
            if (canonicalKey == null || canonicalKey.isEmpty()) return false;
            String lower = canonicalKey.toLowerCase(Locale.ROOT);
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

    /**
     * 纯无头可测策略：对所有短杆与长杆类物品（{@code stick*}、{@code stickLong*}、{@code rod*}、{@code *杆}），
     * 优先选择挤压机（{@code gt.recipe.extruder}），排在车床（{@code gt.recipe.lathe}）、锻造锤和工作台锉刀之前。
     */
    public static final class RodPriorityPolicy {
        private RodPriorityPolicy() {}

        public static boolean isRodTypeTarget(ItemKey target) {
            if (target == null || target.isFluid() || target.isSmelteryFluid()) return false;
            String id = target.registryId != null ? target.registryId.toLowerCase(Locale.ROOT) : "";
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
            String dn = target.displayName != null ? target.displayName.trim().toLowerCase(Locale.ROOT) : "";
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
