package com.gtnhrts.production.recipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 涵盖 GT5U 机器、原版熔炉以及 2x2/3x3 工作台合成的统一不可变配方描述符。
 */
public final class RecipeStep {
    public enum Kind {
        GT_MACHINE,
        SMELTING,
        CRAFTING_2X2,
        CRAFTING_3X3,
        TIC_STENCIL,
        TIC_PART_BUILDER,
        TIC_TOOL_ASSEMBLY,
        TIC_SMELTERY_MELT,
        TIC_SMELTERY_ALLOY,
        TIC_CASTING_TABLE,
        TIC_CASTING_BASIN,
        CAULDRON_WASH,
        WATER_FILL,
        CHISEL,
        BLACKBOX_LINE,
        PASSIVE_LINE,
        NASA_T1_WORKBENCH,
        ENDER_IO
    }

    /**
     * 纯 Java 无头可测试的 3x3 &harr; 2x2 合成网格判定与槽位映射策略（零 Minecraft 依赖）。
     * <ul>
     *   <li>无序配方（{@code shaped == false}）：仅当非空配料数 {@code 1 <= count <= 4} 时可走背包 2x2，
     *       并在 2x2 合成格中按顺序紧凑排入 {@code 0..3} 槽（修复形如 3x 沙砾 &rarr; 燧石在 3x3 索引 {@code [0,1,2]} 下丢失第 3 格配料的缺陷）。</li>
     *   <li>有序配方（{@code shaped == true}）：非空包围盒必须满足 {@code bboxWidth <= 2 && bboxHeight <= 2}
     *       （严禁将 3x1 台阶 {@code [0,1,2]} 或 1x3 竖条 {@code [0,3,6]} 误判为 2x2）；若包围盒整体偏移在列 {@code 1..2}
     *       或行 {@code 1..2}，在映射至 2x2 槽位时按 {@code (minRow, minCol)} 平移回 {@code 0..1}。</li>
     * </ul>
     */
    public static final class GridLayoutPolicy {
        /** 2x2 合成格四个槽位在 3x3 网格（行优先索引 0..8）中对应的左上角槽位下标映射。 */
        private static final int[] TOP_LEFT_2X2_IN_3X3 = {0, 1, 3, 4};

        private GridLayoutPolicy() {}

        /**
         * 判断给定网格配料布局的几何包围盒（有序）或非空槽位数（无序）是否可放入 2x2 合成格。
         */
        public static boolean canBoundingBoxFit2x2(List<IngredientSpec> pattern, boolean shaped) {
            if (pattern == null || pattern.isEmpty()) return false;
            int nonEmpty = 0;
            int minR = 3, maxR = -1, minC = 3, maxC = -1;
            // 输入长度 <= 4 时按 2x2 行宽 2 解算行列，否则按 3x3 行宽 3 解算行列
            boolean is2x2Array = pattern.size() <= 4;
            int limit = Math.min(pattern.size(), 9);
            for (int i = 0; i < limit; i++) {
                if (pattern.get(i) == null) continue;
                nonEmpty++;
                int r = is2x2Array ? (i / 2) : (i / 3);
                int c = is2x2Array ? (i % 2) : (i % 3);
                if (r < minR) minR = r;
                if (r > maxR) maxR = r;
                if (c < minC) minC = c;
                if (c > maxC) maxC = c;
            }
            if (nonEmpty == 0) return false;
            if (!shaped) {
                return nonEmpty <= 4;
            }
            int bboxW = maxC - minC + 1;
            int bboxH = maxR - minR + 1;
            return bboxW <= 2 && bboxH <= 2;
        }

        /**
         * 判定实时 MC 1.7.10 {@code IRecipe} 能否在玩家背包 {@code ContainerPlayer} 的 2x2 {@code InventoryCrafting} 中直接合成。
         * 原版 {@code ShapedRecipes} / {@code ShapedOreRecipe} / {@code ShapedUniversalRecipe} 仅对自身声明网格测试非负偏移
         * （{@code dx >= 0, dy >= 0}），因此实机有序配方除满足包围盒 {@code <= 2x2} 外，还须落在左上角 {@code 0..1} 行列内。
         */
        public static boolean canLiveRecipeFit2x2(List<IngredientSpec> grid3x3,
                                                  boolean shaped,
                                                  int declaredWidth,
                                                  int declaredHeight,
                                                  boolean allowTrimmed3x3) {
            if (!canBoundingBoxFit2x2(grid3x3, shaped)) return false;
            if (!shaped) return true;
            int maxR = -1, maxC = -1;
            int limit = Math.min(grid3x3.size(), 9);
            for (int i = 0; i < limit; i++) {
                if (grid3x3.get(i) != null) {
                    int r = i / 3;
                    int c = i % 3;
                    if (r > maxR) maxR = r;
                    if (c > maxC) maxC = c;
                }
            }
            return maxR <= 1 && maxC <= 1 && (allowTrimmed3x3 || (declaredWidth <= 2 && declaredHeight <= 2));
        }

        /**
         * 将无序配方（{@code <= 4} 项配料）在 9 格 3x3 表示中规范化排布至左上角 2x2 子网格 {@code {0, 1, 3, 4}}，
         * 与 NEI {@code ShapelessRecipeHandler} 的 2x2 坐标完全一致；超过 4 项的无序配料按 {@code 0..8} 紧凑排列。
         */
        public static List<IngredientSpec> normalize3x3ShapelessGrid(List<IngredientSpec> grid3x3) {
            List<IngredientSpec> out = new ArrayList<>(Collections.nCopies(9, null));
            if (grid3x3 == null || grid3x3.isEmpty()) return out;
            List<IngredientSpec> nonNull = new ArrayList<>(9);
            for (IngredientSpec sp : grid3x3) {
                if (sp != null) {
                    nonNull.add(sp);
                    if (nonNull.size() >= 9) break;
                }
            }
            if (nonNull.size() <= 4) {
                for (int i = 0; i < nonNull.size(); i++) {
                    out.set(TOP_LEFT_2X2_IN_3X3[i], nonNull.get(i));
                }
            } else {
                for (int i = 0; i < nonNull.size(); i++) {
                    out.set(i, nonNull.get(i));
                }
            }
            return out;
        }

        /** 不使用聚合输入回退，直接将配方网格映射至指定容量的目标容器合成槽数组。 */
        public static IngredientSpec[] resolveTargetPattern(List<IngredientSpec> pattern,
                                                            boolean shaped,
                                                            int targetGridSize) {
            return resolveTargetPattern(pattern, null, shaped, targetGridSize);
        }

        /**
         * 将配方网格（长度 9 的 3x3 或长度 4 的 2x2）精确映射为目标容器合成槽数组（2x2 为长度 4，3x3 为长度 9）。
         * 若该配方无法放入 {@code targetGridSize}（例如 5 项无序配方或 3x1/1x3 有序配方放入 2x2），返回 {@code null}。
         */
        public static IngredientSpec[] resolveTargetPattern(List<IngredientSpec> pattern,
                                                            List<IngredientSpec> fallbackInputs,
                                                            boolean shaped,
                                                            int targetGridSize) {
            if (targetGridSize <= 0) return null;
            IngredientSpec[] out = new IngredientSpec[targetGridSize];

            // 无显式网格布局时，仅允许无序配方从聚合配料列表按单格 1 件展开填入目标槽位
            if (pattern == null || pattern.isEmpty()) {
                if (!shaped && fallbackInputs != null && !fallbackInputs.isEmpty()) {
                    int idx = 0;
                    for (IngredientSpec in : fallbackInputs) {
                        if (in == null || in.isProgrammedCircuit) continue;
                        int copies = in.nonConsumed ? 1 : Math.max(1, in.count);
                        IngredientSpec unit = copies > 1
                                ? new IngredientSpec(in.alternatives, 1, in.nonConsumed, false, in.circuitNumber, in.label)
                                : in;
                        for (int k = 0; k < copies; k++) {
                            if (idx >= targetGridSize) return null;
                            out[idx++] = unit;
                        }
                    }
                }
                return out;
            }

            // 目标合成格为玩家背包 2x2（4 格）
            if (targetGridSize == 4) {
                if (!shaped) {
                    // 无序配方：跳过空槽按顺序紧凑填入 0..3，超过 4 项则无法在 2x2 合成
                    int idx = 0;
                    for (IngredientSpec sp : pattern) {
                        if (sp == null) continue;
                        if (idx >= 4) return null;
                        out[idx++] = sp;
                    }
                    return out;
                }

                if (pattern.size() <= 4) {
                    for (int i = 0; i < pattern.size(); i++) {
                        out[i] = pattern.get(i);
                    }
                    return out;
                }

                // 3x3 有序配方装入 2x2：校验非空包围盒不超过 2x2，并在位于第 2 行/列时按最小偏移平移回 0..1
                int nonEmpty = 0;
                int minR = 3, maxR = -1, minC = 3, maxC = -1;
                int limit = Math.min(pattern.size(), 9);
                for (int i = 0; i < limit; i++) {
                    if (pattern.get(i) == null) continue;
                    nonEmpty++;
                    int r = i / 3;
                    int c = i % 3;
                    if (r < minR) minR = r;
                    if (r > maxR) maxR = r;
                    if (c < minC) minC = c;
                    if (c > maxC) maxC = c;
                }
                if (nonEmpty == 0) return out;
                int bboxW = maxC - minC + 1;
                int bboxH = maxR - minR + 1;
                if (bboxW > 2 || bboxH > 2) {
                    return null;
                }
                int shiftR = maxR > 1 ? minR : 0;
                int shiftC = maxC > 1 ? minC : 0;
                for (int i = 0; i < limit; i++) {
                    IngredientSpec sp = pattern.get(i);
                    if (sp == null) continue;
                    int r = (i / 3) - shiftR;
                    int c = (i % 3) - shiftC;
                    if (r < 0 || r >= 2 || c < 0 || c >= 2) {
                        return null;
                    }
                    out[r * 2 + c] = sp;
                }
                return out;
            }

            // 目标合成格为 3x3 及以上（9 格普通工作台或匠魂工作站）
            if (!shaped) {
                if (pattern.size() <= 4) {
                    // 2x2 形态的无序配方映射至 3x3 左上角 2x2 槽位 {0, 1, 3, 4}
                    for (int i = 0; i < pattern.size(); i++) {
                        IngredientSpec sp = pattern.get(i);
                        if (sp != null) {
                            out[(i / 2) * 3 + (i % 2)] = sp;
                        }
                    }
                    return out;
                }
                int idx = 0;
                for (int i = 0; i < pattern.size(); i++) {
                    IngredientSpec sp = pattern.get(i);
                    if (sp == null) continue;
                    if (i < targetGridSize && out[i] == null) {
                        out[i] = sp;
                    } else {
                        while (idx < targetGridSize && out[idx] != null) idx++;
                        if (idx >= targetGridSize) return null;
                        out[idx++] = sp;
                    }
                }
                return out;
            }

            // 2x2 形态的有序配方保持原有行列结构映射至 3x3 左上角 2x2
            if (pattern.size() <= 4) {
                for (int i = 0; i < pattern.size(); i++) {
                    int r = i / 2;
                    int c = i % 2;
                    out[r * 3 + c] = pattern.get(i);
                }
                return out;
            }

            // 超出目标容量的尾部槽位若仍包含非空配料则拒绝映射
            if (pattern.size() > targetGridSize) {
                for (int i = targetGridSize; i < pattern.size(); i++) {
                    if (pattern.get(i) != null) return null;
                }
            }
            int limit = Math.min(pattern.size(), targetGridSize);
            for (int i = 0; i < limit; i++) {
                out[i] = pattern.get(i);
            }
            return out;
        }
    }

    public static final class ItemAmount {
        public final ItemKey item;
        public final int count;

        public ItemAmount(ItemKey item, int count) {
            this.item = Objects.requireNonNull(item, "item");
            this.count = count;
        }
    }

    public final String recipeId;
    public final Kind kind;
    /** 目标机器 ID：形如 "gt.recipe.*"、"vanilla:furnace" 或 "vanilla:crafting_table"。 */
    public final String machineId;
    public final int minTier;
    public final int requiredCircuit;
    /** 所需的最低 EBF 工业高炉线圈炉温（单位：开尔文 K；不适用时为 0）。 */
    public final int requiredHeat;
    /** 该配方是否要求在超净间（Cleanroom）内运行（常见于 GTNH 电路/晶圆配方）。 */
    public final boolean requiresCleanroom;
    /** GT5U 是否将该配方标记为回收/拆解配方。 */
    public final boolean isRecycle;
    /** 主产物的产出概率基点（万分比：10000 = 100%，8000 = 80%，以此类推）。 */
    public final int outputChance;
    /** 机器实际所需的独立流体输出储罐数量（-1 表示由主产物与额外流体产出自动推断）。 */
    public final int actualFluidOutputSlots;
    /** Bug #97b：在 GT5U mOutputs 中的 0 基物品输出槽位下标（例如 1+ 槽位要求 HV 研磨机或多输出槽机器！）。 */
    public final int primaryOutputSlotIndex;
    private int primarySlots = 1;

    /** Multiple guaranteed GT stacks can represent a single logical yield. */
    RecipeStep withPrimarySlots(int slots) {
        primarySlots = Math.max(1, slots);
        return this;
    }

    int primarySlots() { return primarySlots; }

    public final int durationTicks;
    private EnderIoRecipe.Layout enderIo;

    public EnderIoRecipe.Layout enderIo() { return enderIo; }

    RecipeStep withEnderIo(EnderIoRecipe.Layout layout) {
        enderIo = layout;
        return this;
    }
    public final List<IngredientSpec> inputs;

    public boolean hasChancedInputs() {
        for (IngredientSpec input : inputs) if (input.consumptionChance < 10000) return true;
        return false;
    }

    boolean hasFixedConsumption() {
        for (IngredientSpec input : inputs) {
            if (!input.isProgrammedCircuit && !input.nonConsumed && input.count > 0
                    && input.consumptionChance == 10000) return true;
        }
        return false;
    }
    /** 可选的 9 格工作台合成矩阵布局（固定长度 9，空槽位为 null），用于有序/无序网格合成。 */
    public final List<IngredientSpec> craftingGrid;
    public final boolean shaped;
    public final ItemKey primaryOutput;
    public final int primaryOutputCount;
    public final List<ItemAmount> extraOutputs;

    // 同一张机器配方会按每个可收取的产物分别建索引。序号只在单个产物的查询中有效，
    // 不能靠它或相似的输入反推另一条做法。这个关联只随当前索引存活，存档仍使用各自的配方签名。
    private record Products(Object source, int variant, List<ItemKey> optional) {}
    private transient Products products;

    public RecipeStep withProductsOf(Object source) {
        return withProductsOf(source, 0, List.of());
    }

    RecipeStep withProductsOf(Object source, int variant, List<ItemKey> optional) {
        if (primaryFluidInCells() || !extraOutputs.isEmpty() || !optional.isEmpty() || outputChance < 10000
                || "gt.recipe.blastfurnace".equals(machineId) || "gt.recipe.primitiveblastfurnace".equals(machineId))
            products = new Products(Objects.requireNonNull(source), variant, List.copyOf(optional));
        return this;
    }

    /** 概率产物可以单独作为目标，但绝不能混入规划器按必出入账的 extraOutputs。 */
    public List<ItemKey> otherProducts() {
        if (products == null) return List.of();
        var keys = new java.util.LinkedHashSet<ItemKey>();
        for (var extra : extraOutputs) keys.add(extra.item);
        keys.addAll(products.optional);
        keys.remove(primaryOutput);
        return List.copyOf(keys);
    }

    public List<ItemKey> optionalProducts() { return products == null ? List.of() : products.optional; }

    Object productSource() { return products == null ? null : products.source; }

    public boolean isProductOf(Object source) {
        return products != null && products.source == source;
    }

    public boolean sharesProductsWith(RecipeStep other) {
        return products != null && other != null && other.isProductOf(products.source)
                && products.variant == other.products.variant && kind == other.kind && machineId.equals(other.machineId);
    }

    /** 同一产物的必出槽已合并。只有概率槽时保留一条真实的收取路线，不将多次抽取相加。 */
    public boolean preferredOutputTo(RecipeStep other) {
        if (other == null || outputChance != other.outputChance) return other == null || outputChance > other.outputChance;
        if (primaryOutputCount != other.primaryOutputCount) return primaryOutputCount > other.primaryOutputCount;
        return primaryOutputSlotIndex < other.primaryOutputSlotIndex;
    }

    /** 可选的可合成工具耐久/等级品质评分（例如 GT 元工具 / 铁路撬棍，Bug #9）。 */
    public final int toolQualityScore;
    private volatile String successfulRouteSignature;
    // 执行副本中的流体槽已经收窄为单项，再次校验时需识别同一份局部选材。
    private String appliedSlotSignature;
    boolean hasAppliedSlots(String signature) { return signature.equals(appliedSlotSignature); }
    private RecipeStep beforeToolSplit;
    // 仅在为已选站点创建的副本上记录。全局配方索引、手选签名保留真实的完整输入。
    private java.util.Map<ItemKey, Integer> supplied = java.util.Map.of();
    private RecipeStep physical;
    public java.util.Map<ItemKey, Integer> supplied() { return supplied; }
    public RecipeStep physical() { return physical == null ? this : physical; }

    /** 返回未受站点外部供料或工具拆分改写的原始索引配方，供跨重试分支锁定时还原同一配方身份。 */
    public RecipeStep canonicalIndexedRecipe() {
        RecipeStep base = physical();
        return base.beforeToolSplit != null ? base.beforeToolSplit : base;
    }

    public boolean resident(net.minecraft.item.ItemStack stack) {
        for (var key : supplied.keySet()) if (!key.isFluid() && ItemKeyAdapter.stackMatches(stack, key)) return true;
        return false;
    }

    public boolean piped(String fluidName) {
        for (var key : supplied.keySet()) if (key.isFluid() && key.getFluidName().equalsIgnoreCase(fluidName)) return true;
        return false;
    }

    public RecipeStep atStation(com.gtnhrts.world.WorldStation station) {
        if (station == null || physical != null || isTreeFarm()) return this;
        boolean table = kind == Kind.TIC_CASTING_TABLE && station.type == com.gtnhrts.world.StationType.TIC_CASTING_TABLE;
        if (!isMachineRecipe() && !table) return this;
        var filters = station.setup.filters();
        if (station.setup.supplies().isEmpty() && !filters.restrictsInputs()) return this;
        var external = new java.util.LinkedHashMap<ItemKey, Integer>();
        var carried = new java.util.ArrayList<IngredientSpec>();
        boolean narrowed = false;
        for (var input : inputs) {
            // 浇筑台的 0 号槽只免去携带可复用的铸模。垫模样件和熔液仍按配方逐批扣除。
            var local = table && !input.nonConsumed ? null : station.setup.provides(input);
            if (input == inventoryOnlyContainer()) carried.add(input);
            else if (local != null) external.merge(local, Math.max(1, input.count), Math::addExact);
            else if (!filters.restrictsInputs() || input.nonConsumed || input.isProgrammedCircuit) carried.add(input);
            else {
                var allowed = input.alternatives.stream().filter(filters::acceptsInput).toList();
                if (allowed.isEmpty()) return null;
                if (allowed.size() == input.alternatives.size()) carried.add(input);
                else {
                    narrowed = true;
                    carried.add(IngredientSpec.consumedAny(allowed, input.count, input.label)
                            .withConsumptionChance(input.consumptionChance));
                }
            }
        }
        if (external.isEmpty() && !narrowed) return this;
        // 没有可由订单控制的投入时必须使用持续生产出口，不能构造无限零成本配方。
        if (carried.stream().noneMatch(i -> !i.nonConsumed && !i.isProgrammedCircuit
                && i != inventoryOnlyContainer() && i.count > 0)) return null;
        var copy = withPinnedInputs(carried, craftingGrid);
        copy.physical = this;
        copy.supplied = java.util.Collections.unmodifiableMap(external);
        return copy;
    }
    private volatile Boolean usesDisposable;

    // GT 工具的物品键只表示工作模式，主材来自配方产物的 NBT。仅界面读取图标副本。
    private String toolMaterial;
    private net.minecraft.item.ItemStack toolIcon;

    RecipeStep withToolMaterial(String material, net.minecraft.item.ItemStack output) {
        if (GtCraftTools.valid(material)) {
            toolMaterial = material;
            toolIcon = output == null ? null : output.copy();
        }
        return this;
    }

    public String toolMaterial() { return toolMaterial; }
    public boolean matchesToolMaterial(net.minecraft.item.ItemStack output) {
        return toolMaterial == null || toolMaterial.equals(CraftingRecipeReader.toolMaterial(output));
    }
    public net.minecraft.item.ItemStack toolIcon() { return toolIcon == null ? null : toolIcon.copy(); }

    boolean usesDisposableTool() {
        Boolean cached = usesDisposable;
        if (cached == null) usesDisposable = cached = SingleUseTools.hasDisposableInput(inputs);
        return cached;
    }

    RecipeStep withToolChoice(List<IngredientSpec> resolved, List<IngredientSpec> grid) {
        RecipeStep step = new RecipeStep(recipeId, kind, machineId, minTier, requiredCircuit,
                requiredHeat, requiresCleanroom, isRecycle, outputChance, actualFluidOutputSlots,
                primaryOutputSlotIndex, durationTicks, resolved, grid, shaped, primaryOutput, primaryOutputCount,
                extraOutputs, toolQualityScore);
        step.primarySlots = primarySlots;
        step.products = products;
        step.enderIo = enderIo;
        step.controllerItems = controllerItems;
        step.toolMaterial = toolMaterial;
        step.toolIcon = toolIcon;
        step.beforeToolSplit = this;
        return step;
    }

    boolean matchesIdentity(String identity) {
        return successfulRouteSignature().equals(identity) || legacySignature().equals(identity)
                || beforeToolSplit != null && beforeToolSplit.matchesIdentity(identity);
    }

    // 旧样板和禁用记录未区分工具材质、控制器物品与概率副产物。新选择只写完整签名。
    private volatile String legacySignature;

    String legacySignature() {
        if (toolMaterial == null && controllerItems.isEmpty() && optionalProducts().isEmpty()) return successfulRouteSignature();
        if (legacySignature == null) legacySignature = PinnedRecipeSpec.computeSuccessfulRouteSignature(this, false);
        return legacySignature;
    }

    RecipeStep beforeToolSplit() { return beforeToolSplit; }
    private List<net.minecraft.item.ItemStack> controllerItems = Collections.emptyList();

    public boolean isTreeFarm() {
        return "gt.recipe.treefarm".equals(machineId) && recipeId != null && recipeId.startsWith("tree_growth:");
    }

    public static boolean requiresControllerItem(String map) {
        return "bw.recipe.cal".equalsIgnoreCase(map) || "bw.recipe.BacteriaVat".equalsIgnoreCase(map)
                || "gt.recipe.treefarm".equalsIgnoreCase(map);
    }

    RecipeStep withControllerItems(List<net.minecraft.item.ItemStack> choices) {
        controllerItems = List.copyOf(choices);
        return this;
    }

    public List<net.minecraft.item.ItemStack> controllerItems() {
        return controllerItems;
    }

    List<String> controllerKeys() {
        if (controllerItems.isEmpty()) return List.of();
        return controllerItems.stream().map(stack -> net.minecraft.item.Item.itemRegistry.getNameForObject(stack.getItem())
                + "@" + stack.getItemDamage() + "/" + stack.getTagCompound()).sorted().toList();
    }

    public boolean sameIndexedRecipe(RecipeStep other) {
        return other != null && successfulRouteSignature().equals(other.successfulRouteSignature());
    }

    String successfulRouteSignature() {
        String signature = successfulRouteSignature;
        if (signature == null) {
            signature = PinnedRecipeSpec.computeSuccessfulRouteSignature(this);
            successfulRouteSignature = signature;
        }
        return signature;
    }

    /** 手动指定矿辞材料只收窄本次取料。成功记录仍需能识别配方表里的原始配方。 */
    RecipeStep withPinnedInputs(List<IngredientSpec> narrowedInputs, List<IngredientSpec> narrowedGrid) {
        return withPinnedInputs(narrowedInputs, narrowedGrid, null);
    }

    RecipeStep withPinnedInputs(List<IngredientSpec> narrowedInputs, List<IngredientSpec> narrowedGrid,
                                String slotSignature) {
        RecipeStep copy = new RecipeStep(recipeId, kind, machineId, minTier, requiredCircuit,
                requiredHeat, requiresCleanroom, isRecycle, outputChance, actualFluidOutputSlots,
                primaryOutputSlotIndex, durationTicks, narrowedInputs, narrowedGrid, shaped,
                primaryOutput, primaryOutputCount, extraOutputs, toolQualityScore);
        copy.successfulRouteSignature = successfulRouteSignature();
        copy.legacySignature = legacySignature();
        copy.appliedSlotSignature = slotSignature;
        copy.primarySlots = primarySlots;
        copy.products = products;
        copy.enderIo = enderIo;
        copy.controllerItems = controllerItems;
        copy.toolMaterial = toolMaterial;
        copy.toolIcon = toolIcon;
        copy.beforeToolSplit = beforeToolSplit;
        copy.supplied = supplied;
        copy.physical = physical;
        return copy;
    }

    /** 覆盖样板实际收货的主产物（如 NEI 显示 IC2 铁板但机器实际产出 GT 铁板）。保留原配方身份以便匹配。 */
    RecipeStep withPinnedOutput(ItemKey pinnedOutput) {
        if (pinnedOutput == null || pinnedOutput.equals(primaryOutput)) return this;
        RecipeStep copy = new RecipeStep(recipeId, kind, machineId, minTier, requiredCircuit,
                requiredHeat, requiresCleanroom, isRecycle, outputChance, actualFluidOutputSlots,
                primaryOutputSlotIndex, durationTicks, inputs, craftingGrid, shaped,
                pinnedOutput, primaryOutputCount, extraOutputs, toolQualityScore);
        copy.successfulRouteSignature = successfulRouteSignature();
        copy.legacySignature = legacySignature();
        copy.appliedSlotSignature = appliedSlotSignature;
        copy.primarySlots = primarySlots;
        copy.products = products;
        copy.enderIo = enderIo;
        copy.controllerItems = controllerItems;
        copy.toolMaterial = toolMaterial;
        copy.toolIcon = toolIcon;
        copy.beforeToolSplit = beforeToolSplit;
        copy.supplied = supplied;
        copy.physical = physical;
        return copy;
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, 0, false, false, 10000, -1,
                durationTicks, inputs, craftingGrid, shaped, primaryOutput, primaryOutputCount, extraOutputs);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, requiredHeat, requiresCleanroom, isRecycle, 10000, -1,
                durationTicks, inputs, craftingGrid, shaped, primaryOutput, primaryOutputCount, extraOutputs);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle, int outputChance,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, requiredHeat, requiresCleanroom, isRecycle, outputChance, -1,
                durationTicks, inputs, craftingGrid, shaped, primaryOutput, primaryOutputCount, extraOutputs);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle, int outputChance,
                      int actualFluidOutputSlots,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, requiredHeat, requiresCleanroom, isRecycle,
                outputChance, actualFluidOutputSlots, 0, durationTicks, inputs, craftingGrid,
                shaped, primaryOutput, primaryOutputCount, extraOutputs);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle, int outputChance,
                      int actualFluidOutputSlots, int primaryOutputSlotIndex,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, requiredHeat, requiresCleanroom, isRecycle,
                outputChance, actualFluidOutputSlots, primaryOutputSlotIndex, durationTicks, inputs, craftingGrid,
                shaped, primaryOutput, primaryOutputCount, extraOutputs, 0);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle, int outputChance,
                      int actualFluidOutputSlots, int primaryOutputSlotIndex,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs,
                      int toolQualityScore) {
        this.recipeId = Objects.requireNonNull(recipeId, "recipeId");
        this.kind = Objects.requireNonNull(kind, "kind");
        this.machineId = machineId == null ? "" : machineId;
        this.minTier = Math.max(0, minTier);
        this.requiredCircuit = requiredCircuit;
        this.requiredHeat = Math.max(0, requiredHeat);
        this.requiresCleanroom = requiresCleanroom;
        this.isRecycle = isRecycle;
        this.outputChance = Math.max(1, Math.min(10000, outputChance));
        this.actualFluidOutputSlots = actualFluidOutputSlots;
        this.primaryOutputSlotIndex = Math.max(0, primaryOutputSlotIndex);
        this.durationTicks = Math.max(1, durationTicks);
        this.inputs = inputs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(inputs));
        this.craftingGrid = craftingGrid == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(craftingGrid));
        this.shaped = shaped;
        this.primaryOutput = Objects.requireNonNull(primaryOutput, "primaryOutput");
        this.primaryOutputCount = Math.max(1, primaryOutputCount);
        this.extraOutputs = extraOutputs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(extraOutputs));
        this.toolQualityScore = Math.max(0, toolQualityScore);
    }

    /** 直灌配方末尾追加的空容器由玩家拿去接液，不送入机器。配方本身消耗的空单元仍占槽。 */
    public IngredientSpec inventoryOnlyContainer() {
        if (inputs.isEmpty() || !InGameRecipeSource.CokeOvenBucketPolicy
                .hasAppendedInventoryOnlyEmptyContainer(recipeId)) return null;
        return inputs.get(inputs.size() - 1);
    }

    public boolean drainsOutputTank() {
        return InGameRecipeSource.CokeOvenBucketPolicy.isDirectTankContainerRecipeId(recipeId);
    }

    public boolean isMachineRecipe() {
        return kind == Kind.GT_MACHINE || kind == Kind.SMELTING || kind == Kind.ENDER_IO;
    }

    public boolean isCraftingRecipe() {
        return kind == Kind.CRAFTING_2X2 || kind == Kind.CRAFTING_3X3;
    }

    public boolean isTinkersRecipe() {
        return kind == Kind.TIC_STENCIL || kind == Kind.TIC_PART_BUILDER || kind == Kind.TIC_TOOL_ASSEMBLY;
    }

    public boolean isTinkersSmelteryRecipe() {
        return kind == Kind.TIC_SMELTERY_MELT || kind == Kind.TIC_SMELTERY_ALLOY
                || kind == Kind.TIC_CASTING_TABLE || kind == Kind.TIC_CASTING_BASIN;
    }

    public boolean isProductionLineRecipe() {
        return kind == Kind.BLACKBOX_LINE || kind == Kind.PASSIVE_LINE;
    }

    public boolean hasFluidInputs() {
        for (IngredientSpec in : inputs) {
            if (!in.isProgrammedCircuit && !in.alternatives.isEmpty() && in.alternatives.get(0).isFluid()) {
                return true;
            }
        }
        return false;
    }

    /** GT 的满单元按所含流体参与规划，实物从物品槽收取。 */
    public boolean primaryFluidInCells() {
        return primaryOutput.isFluid() && recipeId.startsWith("gt_cellfl:");
    }

    public boolean primaryFluidInTank() {
        return primaryOutput.isFluid() && !primaryFluidInCells();
    }

    public boolean producesFluid() {
        return primaryFluidInCells() || hasTankOutput();
    }

    /** 只有实际排液才需要另备空容器，满单元配方仍可能有液态副产物。 */
    public boolean hasTankOutput() {
        if (primaryFluidInTank()) return true;
        for (ItemAmount ex : extraOutputs) {
            if (ex.item.isFluid()) return true;
        }
        return false;
    }

    /**
     * 每产出 1 单位主产物所对应的归一化消耗输入成本（数值越低代表材料利用率越高）。
     * 流体数量（mB）按 1/144（约合 1 锭当量）折算，使流体配方与固体配方能够公平比价。
     */
    public double consumedInputsPerOutput() {
        double outNorm = (primaryOutput.isFluid() || primaryOutput.isSmelteryFluid())
                ? (primaryOutputCount / 144.0) : primaryOutputCount;
        return materialCostPerBatch() / Math.max(0.01, outNorm);
    }

    public double materialCostPerBatch() {
        double consumed = 0.0;
        for (IngredientSpec in : inputs) {
            if (!in.nonConsumed && !in.isProgrammedCircuit) {
                ItemKey rep = !in.alternatives.isEmpty() ? in.alternatives.get(0) : null;
                consumed += materialUnits(rep, in.count);
            }
        }
        return consumed;
    }

    static double materialUnits(ItemKey item, int count) {
        if (item == null || (!item.isFluid() && !item.isSmelteryFluid())) return count;
        if (item.isFluid() && "water".equalsIgnoreCase(item.getFluidName())) return count / 10000.0;
        return count / 144.0;
    }

    /** GTValues.V[14] 略低于 2³¹，配方和高炉电压加成均向上取整。 */
    public static final long MAX_TIER_VOLTAGE = 2_147_483_640L;

    public static int euToTier(int euPerTick) {
        return euToTier((long) euPerTick);
    }

    public static int euToTier(long euPerTick) {
        if (euPerTick > MAX_TIER_VOLTAGE) return 15;
        int tier = 0;
        while (euPerTick > (8L << (2 * tier))) tier++;
        return tier;
    }

    @Override
    public String toString() {
        return kind + "(" + machineId + ") -> " + primaryOutputCount + "x " + primaryOutput.displayName;
    }
}
