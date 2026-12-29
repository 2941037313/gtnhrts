package com.gtnhrts.production.recipe;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

/**
 * 面向用户钉选 NEI 配方的纯 Java 编码、解析、精确配方卡片匹配与具体输入变体收窄工具（零 Minecraft/LWJGL 依赖）。
 *
 * <p>格式：{@code machineId||recipeId||summaryHint||inputSignature}（向后兼容旧版纯 {@code machineId} 或纯 {@code recipeId} 钉选）。</p>
 */
public final class PinnedRecipeSpec {
    public static final String SEP = "||";
    private static final String SUCCESSFUL_SIGNATURE = "route-v1:";
    private static final String SELECTED_INPUTS = "slots-v1:";
    private static final String DISPLAY_INPUT = SEP + "display-v1:";
    private static final String ALLOW_ORES = SEP + "ores=1";
    private static final String STOCK_INPUTS = SEP + "stock-v1:";

    /** 只用库存是这张成品样板的用料选择。独立字段不参与配方匹配，最后一段仍是原配方身份。 */
    public static java.util.Set<String> stockOnlyInputs(String pin) {
        int start = pin == null ? -1 : pin.indexOf(STOCK_INPUTS);
        if (start < 0) return java.util.Set.of();
        start += STOCK_INPUTS.length();
        int end = pin.indexOf(SEP, start);
        if (end <= start) return java.util.Set.of();
        var result = new java.util.LinkedHashSet<String>();
        for (String token : pin.substring(start, end).split(",")) {
            try {
                String value = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
                var item = ItemKey.fromCanonicalKey(value);
                if (item != null && value.equals(item.canonicalKey())) result.add(value);
            } catch (IllegalArgumentException ignored) {
                // A bad entry cannot turn into a different material or a recipe.
            }
        }
        return Collections.unmodifiableSet(result);
    }

    public static String withStockOnlyInputs(String pin, java.util.Set<String> keys) {
        if (pin == null || stockOnlyInputs(pin).equals(keys)) return pin;
        int old = pin.indexOf(STOCK_INPUTS);
        if (old >= 0) {
            int end = pin.indexOf(SEP, old + STOCK_INPUTS.length());
            if (end < 0) return null;
            pin = pin.substring(0, old) + pin.substring(end);
        }
        if (keys.isEmpty()) return pin;
        int tail = pin.lastIndexOf(SEP);
        if (tail < 0 || recipeIdentityOf(pin).isEmpty()) return null;
        String encoded = keys.stream().sorted()
                .map(s -> Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8)))
                .collect(java.util.stream.Collectors.joining(","));
        // 仅指定做法时，第四段同时是原料签名，保留它的位置。
        String head = pin.split("\\|\\|", 5).length == 4 ? pin : pin.substring(0, tail);
        return head + STOCK_INPUTS + encoded + pin.substring(tail);
    }

    /** 默认锁定。旧样板只有在主动允许替代时才会另存显示用料。 */
    public static boolean allowsOreSubstitution(String pin) {
        return pin != null && (pin.contains(ALLOW_ORES + SEP) || pin.contains(DISPLAY_INPUT));
    }

    /** 从 NEI 配方卡片单个输入槽提取出的无头槽位表示（第 0 项为玩家当前聚焦展示的具体物品变体）。 */
    public static final class SlotInput {
        public final List<ItemKey> alternatives;
        public final int count;

        public SlotInput(List<ItemKey> alternatives, int count) {
            this.alternatives = alternatives == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(alternatives));
            this.count = Math.max(1, count);
        }

        public static SlotInput single(ItemKey key, int count) {
            if (key == null) return new SlotInput(Collections.emptyList(), count);
            return new SlotInput(Collections.singletonList(key), count);
        }
    }

    private PinnedRecipeSpec() {}

    /**
     * 纯 Java 过滤器：拒绝不可合成的 NEI 展示/掉落/商店/假预览处理器，使 {@code [R]} 与 {@code [S]} 按钮不出现在刷怪掉落或假预览页上。
     */
    public static boolean isUnsupportedNonCraftingHandler(String handlerClassName, String overlayId, String machineId) {
        String cls = handlerClassName != null ? handlerClassName.toLowerCase(java.util.Locale.ROOT) : "";
        String ov = overlayId != null ? overlayId.toLowerCase(java.util.Locale.ROOT) : "";
        String mid = machineId != null ? machineId.toLowerCase(java.util.Locale.ROOT) : "";

        if (cls.contains("blockrenderer6343") && cls.contains("multiblockhandler")) return true;
        if (ov.contains("blockrenderer6343")) return true;
        if (cls.contains(".mobsinfo.") || cls.contains("mobhandler")) return true;
        if (cls.contains("lootbag") || ov.contains("lootbag") || mid.contains("lootbag")) return true;
        if (cls.contains("vendingmachine") || ov.contains("vendingmachine") || mid.contains("vendingmachine")) return true;
        if (cls.contains("neiinfusedseed")) return true;
        if (cls.contains("orevein") || cls.contains("gtneioreplugin")) return true;

        if (unsupportedDisplayMap(mid) || unsupportedDisplayMap(ov)) return true;
        return "gt.recipe.scanner".equals(mid)
                || "gt.recipe.replicator".equals(mid)
                || "gt.recipe.massfab".equals(mid)
                || "gt.recipe.uuamplifier".equals(mid);
    }

    static boolean unsupportedDisplayMap(String id) {
        return RecipeDirection.isRecoveryMap(id)
                || "gt.recipe.fakeassemblylineprocess".equalsIgnoreCase(id)
                || "gt.recipe.fakeassemblyline".equalsIgnoreCase(id)
                || "gt.recipe.researchstation".equalsIgnoreCase(id)
                // HTGR 这一页列出从燃料制备到后处理的整套工序，实际做法在各自的机器表中。
                || "kubatech.htgrrecipes".equalsIgnoreCase(id)
                || "gt.recipe.treefarm".equalsIgnoreCase(id)
                || "gt.recipe.rockbreaker".equalsIgnoreCase(id);
    }

    /** NEI 将切割机的多种切削液合成一张展示卡，执行和钉选仍用真实配方表。 */
    public static String executableMap(String map) {
        return "gt.recipe.fakecuttingsaw".equals(map) ? "gt.recipe.cuttingsaw" : map;
    }

    public static String resolveMachineIdFromNames(String handlerClassName, String overlayId, String fallbackHandlerId) {
        String cls = handlerClassName != null ? handlerClassName.toLowerCase(java.util.Locale.ROOT) : "";
        String ov = overlayId != null ? overlayId.toLowerCase(java.util.Locale.ROOT) : "";

        if ("gt.recipe.blastfurnace".equals(ov) || "gt.recipe.primitiveblastfurnace".equals(ov)) return ov;
        if (cls.contains("infernalfurnace") || cls.contains("infernalblastfurnace")
                || ov.equals("wginfernalblastfurnace")) return "unsupported:infernal_furnace";
        if (cls.contains("railcraft") && cls.contains("blastfurnace")) return "unsupported:railcraft_blast";
        if (ov.equals("etfuturum.blastfurnace") || ov.equals("blastfurnace") && cls.startsWith("ic2."))
            return "unsupported:blast_furnace";
        var enderIo = com.gtnhrts.world.EnderIoMachine.forNei(cls, ov);
        if (enderIo != null) return enderIo.id;
        if (cls.contains("recipehandlerchisel") || cls.contains(".chisel.") || "chisel".equals(ov)) {
            return "chisel:chisel";
        }
        if (cls.contains("castingtable") || ov.contains("tablecasting") || ov.endsWith("casting.table")) {
            return "tconstruct:casting_table";
        }
        if (cls.contains("castingbasin") || ov.contains("basincasting") || ov.endsWith("casting.basin")) {
            return "tconstruct:casting_basin";
        }
        if ((cls.contains("tconstruct") || ov.contains("tconstruct") || ov.contains("smeltery"))
                && (cls.contains("melting") || cls.contains("alloying") || cls.contains("smeltery")
                || ov.contains("smeltery") || ov.contains("alloy"))) {
            return "tconstruct:smeltery";
        }
        if (cls.contains("partbuilder") || ov.contains("partbuilder")) {
            return "tconstruct:part_builder";
        }
        if (cls.contains("stenciltable") || ov.contains("stenciltable")) {
            return "tconstruct:stencil_table";
        }
        if (cls.contains("toolforge") || ov.contains("toolforge")) {
            return "tconstruct:tool_forge";
        }
        if (cls.contains("toolstation") || cls.contains("toolbuild") || ov.contains("toolstation")) {
            return "tconstruct:tool_station";
        }
        if ("crafting".equals(ov) || "crafting2x2".equals(ov)) {
            return "vanilla:crafting_table";
        }
        if ("smelting".equals(ov) || "furnace".equals(ov)) {
            return "vanilla:furnace";
        }
        if (ov.contains("cokeoven") || cls.contains("cokeoven")) {
            return "railcraft:coke_oven";
        }
        if (ov.contains("cauldron") || cls.contains("cauldron")) {
            return "gt.recipe.cauldron";
        }
        return executableMap(fallbackHandlerId != null ? fallbackHandlerId : "");
    }

    /** 在已索引的配方中明确选择一条，矿辞槽仍交给规划器按库存选材。 */
    public static String encodeIndexedChoice(RecipeStep step) {
        return encodeSuccessfulChoice(step);
    }

    public static String encodePatternChoice(RecipeStep step, Map<Integer, ItemKey> selected, boolean allowOres) {
        return encodePatternChoice(step, selected, allowOres, null);
    }

    private static final String OUTPUT_OVERRIDE = SEP + "out=";
    private static final String OUTPUT_ORE = SEP + "outOre=";

    /** 产物纠正只允许同一种具体材料。通用的木板、任意金属等矿辞只能用于配料。 */
    public static boolean canSpecifyOutput(ItemKey indexed, ItemKey actual) {
        return indexed != null && actual != null && actual.meta != ItemKey.WILDCARD_META
                && (indexed.equals(actual) || sharedOutputOre(indexed, actual) != null);
    }

    private static String sharedOutputOre(ItemKey indexed, ItemKey actual) {
        if (indexed.isFluid() || indexed.isSmelteryFluid() || actual.isFluid() || actual.isSmelteryFluid()) return null;
        for (String tag : indexed.oreTags) {
            if (ItemKeyAdapter.MatchLogic.isSpecificMaterialOreTag(tag) && actual.oreTags.contains(tag)) return tag;
        }
        return null;
    }

    /**
     * 样板编辑器已知原始槽位。放开矿辞替代时仅锁定流体，不能连同玩家指定的流体一起放开。
     * 支持可选的主产物覆盖（如 NEI 显示 IC2 铁板但机器实际吐 GT 铁板）。
     */
    public static String encodePatternChoice(RecipeStep step, Map<Integer, ItemKey> selected, boolean allowOres,
                                             ItemKey outputOverride) {
        List<IngredientSpec> inputs = new ArrayList<>(step.inputs);
        List<String> locks = new ArrayList<>();
        // 原料签名只负责约束配方。即使所选项是第一项，也要独立记住玩家开启过替代。
        StringBuilder display = new StringBuilder(allowOres ? ALLOW_ORES : "");
        for (int i = 0; i < inputs.size(); i++) {
            IngredientSpec source = inputs.get(i);
            if (!selectable(source) || source.isProgrammedCircuit) continue;
            ItemKey item = selected.get(i);
            if (item == null || item.hasVariantWildcard()) continue;
            if (!source.accepts(item)) return null;
            if (source.alternatives.size() == 1 && item.equals(source.alternatives.get(0))) continue;
            if (allowOres && !item.isFluid() && !item.isSmelteryFluid()) {
                // 玩家仍能在重开样板后取消勾选，恢复之前指定过的物品。显示信息不参与规划约束或去重。
                if (!item.equals(source.displayAlternative()))
                    display.append(DISPLAY_INPUT).append(i).append('=').append(sanitizePart(item.canonicalKey()));
                continue;
            }
            inputs.set(i, lockMaterial(source, item));
            locks.add((source.nonConsumed ? "NC:" : "") + item.canonicalKey() + "x" + source.count);
        }
        if (outputOverride != null && !outputOverride.equals(step.primaryOutput)) {
            String ore = sharedOutputOre(step.primaryOutput, outputOverride);
            if (outputOverride.meta == ItemKey.WILDCARD_META || ore == null) return null;
            // 规范键不含矿辞。复开后即使玩家只改输入，也要能验证并保留已指定的实际产物。
            display.append(OUTPUT_OVERRIDE).append(sanitizePart(outputOverride.canonicalKey()))
                    .append(OUTPUT_ORE).append(sanitizePart(ore));
        }
        String meta = display.toString();
        if (locks.isEmpty()) {
            String indexed = encodeIndexedChoice(step);
            return meta.isEmpty() ? indexed : indexed + meta + SEP + step.successfulRouteSignature();
        }
        RecipeStep focused = step.withPinnedInputs(inputs, step.craftingGrid);
        String pin = allowOres ? encodeLocks(step, focused, locks) : encodeFocused(step, focused);
        // 同名、同量、重叠矿辞的多个槽位必须能够还原，不能悄悄保存为另一种材料。
        if (!restoresInputs(step, inputs, pin)) {
            if (allowOres) return null;
            // 无序做法会排序全部原料。相同的两个可选流体槽改用按槽记录，避免互换。
            pin = encodeLocks(step, focused, locks);
            if (!restoresInputs(step, inputs, pin)) return null;
        }
        if (meta.isEmpty()) return pin;
        int tail = pin.lastIndexOf(SEP);
        return pin.substring(0, tail) + meta + pin.substring(tail);
    }

    /** 解析样板中显式指定的输出物品（如将 IC2 铁板改指定为 GT 铁板）。未指定时返回 null。 */
    public static ItemKey pinnedOutputOverride(String pin) {
        if (pin == null || pin.isEmpty()) return null;
        int start = pin.indexOf(OUTPUT_OVERRIDE);
        if (start < 0) return null;
        start += OUTPUT_OVERRIDE.length();
        int end = pin.indexOf(SEP, start);
        if (end <= start) return null;
        ItemKey key = parsePinnedItem(pin.substring(start, end).trim());
        if (key == null || key.meta == ItemKey.WILDCARD_META || key.isFluid() || key.isSmelteryFluid()) return null;
        if (!pin.startsWith(OUTPUT_ORE, end)) return key;
        int oreStart = end + OUTPUT_ORE.length();
        int oreEnd = pin.indexOf(SEP, oreStart);
        if (oreEnd <= oreStart) return null;
        String tag = pin.substring(oreStart, oreEnd);
        return ItemKeyAdapter.MatchLogic.isSpecificMaterialOreTag(tag)
                ? new ItemKey(key.registryId, key.meta, key.displayName, java.util.Set.of(tag)) : null;
    }

    private static boolean restoresInputs(RecipeStep step, List<IngredientSpec> inputs, String pin) {
        RecipeStep restored = narrowStepToPinnedInputs(step, pin);
        for (int i = 0; i < inputs.size(); i++) {
            if (inputs.get(i) != step.inputs.get(i)
                    && !inputs.get(i).alternatives.equals(restored.inputs.get(i).alternatives)) return false;
        }
        return true;
    }

    /** 可替代的物品只在编辑器记住显示项。重新校验候选，避免索引更新后复用失效物品。 */
    public static ItemKey patternDisplay(IngredientSpec input, String pin, int slot) {
        return patternDisplay(input, pin, slot, Map.of());
    }

    public static ItemKey patternDisplay(IngredientSpec input, String pin, int slot, Map<ItemKey, Integer> stock) {
        if (pin != null && selectable(input)) {
            String marker = DISPLAY_INPUT + slot + "=";
            int start = pin.indexOf(marker);
            if (start >= 0) {
                start += marker.length();
                int end = pin.indexOf(SEP, start);
                if (end > start) {
                    String saved = pin.substring(start, end);
                    for (var item : input.alternatives)
                        if (item != null && !item.isFluid() && !item.isSmelteryFluid()
                                && item.canonicalKey().equals(saved))
                            return CircuitIngredient.generic(item) ? input.preferredStock(stock, item) : item;
                    ItemKey actual = parsePinnedItem(saved);
                    if (actual != null && actual.meta != ItemKey.WILDCARD_META && !actual.isFluid()
                            && !actual.isSmelteryFluid() && input.accepts(actual)) return actual;
                }
            }
        }
        return input.preferredStock(stock, defaultPatternItem(input));
    }

    // 遵循编辑器实际展示的物品。纯通配品种显示的是 meta 0，耐久物品则按注册名固定型号。
    static ItemKey defaultPatternItem(IngredientSpec input) {
        ItemKey item = input.displayAlternative();
        if (item == null || !item.hasVariantWildcard()) return item;
        for (ItemKey other : input.alternatives) {
            if (other != null && !other.hasVariantWildcard()) return other;
        }
        return new ItemKey(item.registryId, 0, item.displayName, item.oreTags);
    }

    /** Keep the grade shown in the menu without fixing unrelated ore-dictionary inputs or tools. */
    public static String encodeMenuChoice(RecipeStep step, ProductionPlan.PlannedStage stage) {
        return encodeMenuChoice(step, stage, Map.of());
    }

    public static String encodeMenuChoice(RecipeStep step, ProductionPlan.PlannedStage stage,
                                          Map<ItemKey, Integer> stock) {
        List<String> locks = new ArrayList<>();
        for (IngredientSpec in : step.inputs) {
            if (in == null) continue;
            ItemKey shown = in.plainIronAlternative();
            if (shown == null) continue;
            shown = in.preferredStock(stock, shown);
            if (stage != null) {
                shown = null;
                for (ItemKey actual : stage.consumedInputs.keySet()) {
                    if (!in.accepts(actual)) continue;
                    if (shown != null) {
                        shown = null; // The displayed batch uses a mixture.
                        break;
                    }
                    shown = actual;
                }
            }
            if (shown != null && shown.meta != ItemKey.WILDCARD_META) {
                locks.add(shown.canonicalKey() + "x" + in.count);
            }
        }
        if (locks.isEmpty()) return encodeIndexedChoice(step);
        Collections.sort(locks);
        return encodeLocks(step, step, locks);
    }

    /** Tree shortcut: lock one indexed slot and preserve the other slots, including open ones. */
    public static String switchInput(RecipeStep step, String pin, int slot, ItemKey item) {
        if (slot < 0 || slot >= step.inputs.size() || item == null || item.hasVariantWildcard()) return null;
        IngredientSpec source = step.inputs.get(slot);
        if (!selectable(source) || source.isProgrammedCircuit || !source.accepts(item)) return null;
        RecipeStep prior = narrowStepToPinnedInputs(step, pin);
        List<IngredientSpec> inputs = new ArrayList<>(prior.inputs);
        inputs.set(slot, lockMaterial(source, item));
        List<String> locks = new ArrayList<>();
        for (int i = 0; i < inputs.size(); i++) {
            IngredientSpec input = inputs.get(i);
            if (input == step.inputs.get(i)) continue;
            ItemKey actual = i == slot ? item : input.alternatives.get(0);
            locks.add("#" + i + ":" + (input.nonConsumed ? "NC:" : "")
                    + actual.canonicalKey() + "x" + input.count);
        }
        String next = encodeLocks(step, step.withPinnedInputs(inputs, step.craftingGrid), locks);
        ItemKey output = pinnedOutputOverride(pin);
        if (output != null) {
            String ore = sharedOutputOre(step.primaryOutput, output);
            if (ore == null) return null;
            int tail = next.lastIndexOf(SEP);
            next = next.substring(0, tail) + OUTPUT_OVERRIDE + sanitizePart(output.canonicalKey())
                    + OUTPUT_ORE + sanitizePart(ore) + next.substring(tail);
        }
        next = withStockOnlyInputs(next, stockOnlyInputs(pin));
        return next != null && matchesExactRecipe(step, next) && restoresInputs(step, inputs, next) ? next : null;
    }

    private static String encodeLocks(RecipeStep step, RecipeStep focused, List<String> locks) {
        // 保留原槽位顺序。等量流体槽可能有完全相同的候选集合。
        String sig = SELECTED_INPUTS + "C" + step.requiredCircuit + ";" + String.join(";", locks);
        return encode(step.machineId, step.recipeId, buildSummaryHint(focused), sig)
                + SEP + step.successfulRouteSignature() + "/" + step.primaryOutputCount;
    }

    /** 树上直接保存时按实际分配顺序还原槽位。已锁定的样板或明确放开的样板原样保留。 */
    public static String patternFromTree(RecipeTreeNode node, String pin) {
        if (node.recipe == null || allowsOreSubstitution(pin)) return pin;
        RecipeStep step = node.recipe.physical();
        List<Integer> slots = new ArrayList<>();
        boolean flexible = false;
        for (int i = 0; i < node.recipe.inputs.size(); i++) {
            IngredientSpec input = node.recipe.inputs.get(i);
            if (input == null || input.isProgrammedCircuit || !input.nonConsumed && input.count <= 0) continue;
            slots.add(i);
            flexible |= input.alternatives.size() > 1 || input.alternatives.size() == 1
                    && input.alternatives.get(0).hasVariantWildcard();
        }
        if (!flexible) return pin;
        // 分波混用了几种材料时，没有一个单一的指定值。不能悄悄放开替代，也不能覆盖原样板。
        if (slots.size() != node.children.size()) return null;
        slots.sort(java.util.Comparator.comparingInt(i -> node.recipe.inputs.get(i).allocationPriority()));
        var chosen = new LinkedHashMap<Integer, ItemKey>();
        for (int i = 0; i < slots.size(); i++) {
            int slot = slots.get(i);
            IngredientSpec input = node.recipe.inputs.get(slot);
            if (!selectable(input)) continue;
            ItemKey item = node.children.get(i).item;
            if (!input.accepts(item)) return null;
            if (step != node.recipe) slot = step.inputs.indexOf(input);
            if (slot < 0) return null;
            chosen.put(slot, item.hasVariantWildcard() ? defaultPatternItem(input) : item);
        }
        return encodePatternChoice(step, chosen, false, pinnedOutputOverride(pin));
    }

    /** 编号随配方表的加载顺序而变。记录编号方便显示，重新匹配时只认可配方内容。 */
    public static String encodeSuccessfulChoice(RecipeStep step) {
        return encode(step.machineId, step.recipeId, buildSummaryHint(step), step.successfulRouteSignature());
    }

    public static boolean sameSuccessfulRecipe(String first, String second) {
        if (first == null || second == null) return false;
        if (first.equals(second)) return true;
        String signature = recipeIdentityOf(first);
        return !signature.isEmpty() && signature.equals(recipeIdentityOf(second));
    }

    public static boolean sameSavedChoice(String first, String second) {
        if (!sameSuccessfulRecipe(first, second)) return false;
        if (!java.util.Objects.equals(pinnedOutputOverride(first), pinnedOutputOverride(second))) return false;
        String a = inputSignatureOf(first);
        String b = inputSignatureOf(second);
        // 从索引钉选的卡片只记录配方身份。两边都锁定了具体用料时，选材也要一致。
        return a.startsWith(SUCCESSFUL_SIGNATURE) || b.startsWith(SUCCESSFUL_SIGNATURE) || a.equals(b);
    }

    public static String recipeIdentityOf(String pin) {
        int last = pin.lastIndexOf(SEP);
        if (last < 0) return "";
        String tail = pin.substring(last + SEP.length());
        if (!tail.startsWith(SUCCESSFUL_SIGNATURE)) return "";
        int slash = tail.indexOf('/');
        return slash < 0 ? tail : tail.substring(0, slash);
    }

    static String computeSuccessfulRouteSignature(RecipeStep step) {
        return computeSuccessfulRouteSignature(step, true);
    }

    static String computeSuccessfulRouteSignature(RecipeStep step, boolean specialized) {
        List<String> parts = new ArrayList<>(Arrays.asList(stableRecipeId(step.recipeId), step.machineId, step.kind.name(),
                step.primaryOutput.canonicalKey(), Integer.toString(step.primaryOutputCount),
                Integer.toString(step.requiredCircuit), Integer.toString(step.minTier), Integer.toString(step.requiredHeat),
                Boolean.toString(step.requiresCleanroom), Boolean.toString(step.isRecycle), Integer.toString(step.outputChance),
                Integer.toString(step.actualFluidOutputSlots), Integer.toString(step.primaryOutputSlotIndex),
                Boolean.toString(step.shaped), Integer.toString(step.isProductionLineRecipe() ? 0 : step.durationTicks)));
        List<String> inputs = new ArrayList<>();
        for (IngredientSpec ingredient : step.inputs) inputs.add(ingredientSignature(ingredient));
        Collections.sort(inputs);
        parts.add(joinSignatureParts(inputs));
        if (step.shaped) {
            for (IngredientSpec slot : step.craftingGrid) parts.add(ingredientSignature(slot));
        }
        if (specialized) {
            if (step.toolMaterial() != null) parts.add("material=" + step.toolMaterial());
            if (!step.controllerItems().isEmpty()) parts.add("controllers=" + joinSignatureParts(step.controllerKeys()));
            if (!step.optionalProducts().isEmpty()) parts.add("optional=" + joinSignatureParts(
                    step.optionalProducts().stream().map(ItemKey::canonicalKey).sorted().toList()));
        }
        if (step.primarySlots() > 1) parts.add("primary-slots=" + step.primarySlots());
        List<String> outputs = new ArrayList<>();
        for (RecipeStep.ItemAmount extra : step.extraOutputs) outputs.add(extra.item.canonicalKey() + "=" + extra.count);
        Collections.sort(outputs);
        parts.add(joinSignatureParts(outputs));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(joinSignatureParts(parts).getBytes(StandardCharsets.UTF_8));
            return SUCCESSFUL_SIGNATURE + Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 只对实际按枚举顺序生成编号的来源去掉编号。产线、熔炉等有稳定业务含义的 ID 完整保留。 */
    static String stableRecipeId(String id) {
        int split = id.indexOf(':');
        String source = split < 0 ? id : id.substring(0, split);
        switch (source) {
            case "craft":
            case "gt":
            case "gt_cellfl":
            case "railcraft_coke_oven":
            case "coke_bucket":
            case "tic_alloy":
            case "tic_cast_tbl":
            case "tic_cast_bsn":
                return source;
            case "gt_tank_fill":
                // 只去掉最后的序号，保留每次灌装的数量及空容器处理方式。
                return split < 0 ? id : id.substring(0, id.lastIndexOf(':'));
            default:
                return id;
        }
    }

    private static String ingredientSignature(IngredientSpec ingredient) {
        if (ingredient == null) return "-";
        List<String> choices = new ArrayList<>();
        for (ItemKey key : ingredient.alternatives) {
            if (key != null) choices.add(key.canonicalKey());
        }
        Collections.sort(choices);
        return ingredient.count + "/" + ingredient.nonConsumed + "/" + ingredient.isProgrammedCircuit + "/"
                + ingredient.circuitNumber + "/" + joinSignatureParts(choices)
                + (ingredient.consumptionChance < 10000 ? "/chance=" + ingredient.consumptionChance : "");
    }

    private static String joinSignatureParts(List<String> parts) {
        StringBuilder result = new StringBuilder();
        for (String part : parts) result.append(part.length()).append(':').append(part);
        return result.toString();
    }

    public static String encode(RecipeStep step) {
        if (step == null) return "";
        for (IngredientSpec in : step.inputs) {
            if (selectable(in)) return encodeIndexedChoice(step);
        }
        return encodeWithFocusedInputs(step, Collections.emptyList());
    }

    /**
     * 结合玩家在 NEI 配方卡片上实际聚焦展示的槽位物品（如在矿辞轮播中锁定展示 {@code GT 铁粉} 而非首项 {@code EIO 铁粉}）
     * 生成精确钉选规格，确保后续规划与缺料检测严格锁定玩家选中的具体输入变体（FIX-068）。
     */
    public static String encodeWithFocusedInputs(RecipeStep step, List<SlotInput> cardSlots) {
        if (step == null) return "";
        RecipeStep focused = narrowStepToCardSlots(step, recipeInputsForCard(step.machineId, cardSlots));
        if (focused == null) return null; // 一条聚合输入无法表达混合用料，交给界面明确提示。
        return encodeFocused(step, focused);
    }

    private static String encodeFocused(RecipeStep step, RecipeStep focused) {
        // 保留具体选材，另存原配方身份。同机有多张同原料、不同摆法或产量的卡片时也能区分。
        // 有序配方的多个可替换格可能都接受相同的两种物品，按物品名排序会对调玩家选定的格子。
        boolean ordered = step.shaped && step.inputs.stream().filter(PinnedRecipeSpec::selectable).limit(2).count() == 2;
        return encode(step.machineId, step.recipeId, buildSummaryHint(focused), inputSignature(focused, ordered))
                + SEP + step.successfulRouteSignature() + "/" + step.primaryOutputCount;
    }

    private static RecipeStep narrowStepToCardSlots(RecipeStep step, List<SlotInput> cardSlots) {
        if (step == null || cardSlots == null || cardSlots.isEmpty() || step.inputs.isEmpty()) {
            return step;
        }
        List<SlotInput> slots = cardSlots;
        int[] assignment = alignInputs(step, slots, PinnedRecipeSpec::acceptsFocus, false);
        if (assignment == null) {
            // NEI 的工作台逐格列出原料，索引里相同配料可能合成一项。
            slots = aggregateSlots(cardSlots);
            assignment = alignInputs(step, slots, PinnedRecipeSpec::acceptsFocus, false);
        }
        if (assignment == null && step.isCraftingRecipe() && !step.craftingGrid.isEmpty()
                && cardSlots.size() > step.inputs.size() && cardSlots.size() <= 9) {
            // 固定槽和矿辞槽展示了同种材料时，按展示物聚合的数量还需拆回各个原始输入。
            int[] left = slots.stream().mapToInt(slot -> slot.count).toArray();
            assignment = new int[step.inputs.size()];
            if (!assignGridGroups(step.inputs, 0, slots, left, assignment)) return null;
        }
        if (assignment == null) {
            // 诊断树回放只传入有替代项的槽，不能让固定槽抢走它的选材。
            slots = cardSlots;
            assignment = alignInputs(step, slots, PinnedRecipeSpec::acceptsFocus, true);
        }
        if (assignment == null) return null;
        List<IngredientSpec> inputs = new ArrayList<>(step.inputs);
        for (int i = 0; i < assignment.length; i++) {
            if (assignment[i] < 0) continue;
            ItemKey key = slots.get(assignment[i]).alternatives.get(0);
            inputs.set(i, lockMaterial(inputs.get(i), key));
        }
        return inputs.equals(step.inputs) ? step : step.withPinnedInputs(inputs, step.craftingGrid);
    }

    // 仅处理最多九格的工作台。每个聚合输入必须能完全使用一种展示材料。
    private static boolean assignGridGroups(List<IngredientSpec> inputs, int i, List<SlotInput> slots,
                                            int[] left, int[] assignment) {
        if (i == inputs.size()) {
            for (int count : left) if (count != 0) return false;
            return true;
        }
        IngredientSpec input = inputs.get(i);
        int needed = Math.max(1, input.count);
        for (int j = 0; j < slots.size(); j++) {
            if (left[j] < needed || !input.accepts(slots.get(j).alternatives.get(0))) continue;
            assignment[i] = j;
            left[j] -= needed;
            if (assignGridGroups(inputs, i + 1, slots, left, assignment)) return true;
            left[j] += needed;
        }
        return false;
    }

    private static boolean acceptsFocus(IngredientSpec input, SlotInput slot) {
        if (slot == null || slot.alternatives.isEmpty() || (!input.nonConsumed && input.count != slot.count)) return false;
        ItemKey key = slot.alternatives.get(0);
        return input.accepts(key) || fluidChoice(input, ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key)) != null;
    }

    /** 同量可替换流体共用一个槽。用配方原键保留流体与匠魂熔液的区别，不能把展示容器当作原料。 */
    private static ItemKey fluidChoice(IngredientSpec input, String fluid) {
        if (fluid == null) return null;
        for (ItemKey alt : input.alternatives) {
            if (alt != null && (alt.isFluid() || alt.isSmelteryFluid())
                    && fluid.equalsIgnoreCase(ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(alt))) return alt;
        }
        return null;
    }

    private static boolean selectable(IngredientSpec input) {
        return input != null && (input.alternatives.size() > 1 || input.alternatives.size() == 1
                && input.alternatives.get(0) != null && input.alternatives.get(0).meta == ItemKey.WILDCARD_META);
    }

    private static IngredientSpec lockMaterial(IngredientSpec input, ItemKey key) {
        if (!selectable(input) || key == null) return input;
        if (!input.accepts(key)) {
            key = fluidChoice(input, ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key));
            if (key == null) return input;
        }
        for (ItemKey alt : input.alternatives) {
            if (key.equals(alt)) {
                key = alt; // 保留索引中的显示名和矿辞标签。
                break;
            }
        }
        // 反序列化的键没有耐久信息。先匹配回索引原物品，才能区分同型号耐久和任意子类型。
        if (key.hasVariantWildcard() || input.alternatives.size() == 1 && key.equals(input.alternatives.get(0)))
            return input;
        String ore = CircuitIngredient.ore(key);
        if (ore != null && !input.nonConsumed) {
            var sameTier = new ArrayList<ItemKey>();
            sameTier.add(key);
            for (ItemKey alt : input.alternatives)
                if (alt != null && !alt.equals(key) && alt.oreTags.contains(ore)) sameTier.add(alt);
            return IngredientSpec.consumedAny(sameTier, input.count, key.displayName)
                    .withConsumptionChance(input.consumptionChance);
        }
        return new IngredientSpec(List.of(key), input.count, input.nonConsumed,
                input.isProgrammedCircuit, input.circuitNumber, key.displayName).withConsumptionChance(input.consumptionChance);
    }

    /** 输入槽到卡片槽（或已排序签名）的对应关系。先占的槽可以让位给只能用这一项的槽。 */
    private static <T> int[] alignInputs(RecipeStep step, List<T> slots, BiPredicate<IngredientSpec,T> accepts,
                                         boolean partial) {
        int size = step.inputs.size();
        if (slots.isEmpty() || slots.size() > size) return null;
        int[][] scores = new int[slots.size()][size];
        int count = 0;
        for (int i = 0; i < size; i++) {
            IngredientSpec spec = step.inputs.get(i);
            if (spec == null || spec.isProgrammedCircuit || (partial && !selectable(spec))) continue;
            count++;
            for (int j = 0; j < slots.size(); j++) {
                if (slots.get(j) instanceof ParsedSigToken token && token.slot >= 0 && token.slot != i) continue;
                if (accepts.test(spec, slots.get(j))) scores[j][i] = 1;
            }
        }
        if (!partial && slots.size() != count) return null;
        int[] owner = new int[size];
        Arrays.fill(owner, -1);
        if (!partial && step.shaped) {
            int next = 0;
            for (int i = 0; i < size; i++) {
                IngredientSpec item = step.inputs.get(i);
                if (item == null || item.isProgrammedCircuit) continue;
                if (scores[next][i] == 0) break;
                owner[i] = next++;
            }
            if (next == slots.size()) return owner;
            Arrays.fill(owner, -1);
        }
        for (int j = slots.size() - 1; j >= 0; j--) {
            if (!assignCardSlot(j, scores, owner, new boolean[size])) return null;
        }
        return owner;
    }

    public static String encode(String machineId, String recipeId, String summaryHint, String inputSignature) {
        String m = sanitizePart(machineId);
        String r = sanitizePart(recipeId);
        String s = sanitizePart(summaryHint);
        String sig = sanitizePart(inputSignature);
        if (r.isEmpty() && s.isEmpty() && sig.isEmpty()) {
            return m;
        }
        if (sig.isEmpty()) {
            return s.isEmpty() ? (m + SEP + r) : (m + SEP + r + SEP + s);
        }
        return m + SEP + r + SEP + s + SEP + sig;
    }

    private static String sanitizePart(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.isEmpty()) return "";
        return t.contains(SEP) ? t.replace(SEP, "|") : t;
    }

    public static String machineIdOf(String pin) {
        if (pin == null || pin.isEmpty()) return "";
        int i0 = pin.indexOf(SEP);
        return (i0 < 0 ? pin : pin.substring(0, i0)).trim();
    }

    public static String recipeIdOf(String pin) {
        if (pin == null || pin.isEmpty()) return "";
        int i0 = pin.indexOf(SEP);
        if (i0 < 0) return "";
        int i1 = pin.indexOf(SEP, i0 + 2);
        return (i1 < 0 ? pin.substring(i0 + 2) : pin.substring(i0 + 2, i1)).trim();
    }

    public static String summaryHintOf(String pin) {
        if (pin == null || pin.isEmpty()) return "";
        int i0 = pin.indexOf(SEP);
        if (i0 < 0) return "";
        int i1 = pin.indexOf(SEP, i0 + 2);
        if (i1 < 0) return "";
        int i2 = pin.indexOf(SEP, i1 + 2);
        return (i2 < 0 ? pin.substring(i1 + 2) : pin.substring(i1 + 2, i2)).trim();
    }

    public static String inputSignatureOf(String pin) {
        if (pin == null || pin.isEmpty()) return "";
        int i0 = pin.indexOf(SEP);
        if (i0 < 0) return "";
        int i1 = pin.indexOf(SEP, i0 + 2);
        if (i1 < 0) return "";
        int i2 = pin.indexOf(SEP, i1 + 2);
        if (i2 < 0) return "";
        int i3 = pin.indexOf(SEP, i2 + 2);
        return (i3 < 0 ? pin.substring(i2 + 2) : pin.substring(i2 + 2, i3)).trim();
    }

    public static String stripFlAlt(String recipeId) {
        if (recipeId == null || recipeId.isEmpty()) return "";
        int idx = recipeId.indexOf(":flalt");
        return idx >= 0 ? recipeId.substring(0, idx) : recipeId;
    }

    /**
     * 计算与输入顺序及索引无关的规范化电路号与输入签名，使钉选在通配与具体查询之间保持精确一致。
     */
    public static String computeInputSignature(RecipeStep step) {
        return inputSignature(step, false);
    }

    private static String inputSignature(RecipeStep step, boolean ordered) {
        if (step == null) return "";
        List<String> tokens = new ArrayList<>(step.inputs.size());
        for (IngredientSpec in : step.inputs) {
            if (in == null || in.isProgrammedCircuit) continue;
            String tok = (in.nonConsumed ? "NC:" : "") + canonicalSpecToken(in) + "x" + in.count;
            tokens.add(tok);
        }
        if (!ordered) Collections.sort(tokens);
        StringBuilder sb = new StringBuilder();
        sb.append('C').append(step.requiredCircuit);
        for (String t : tokens) {
            sb.append(';').append(t);
        }
        return sb.toString();
    }

    private static String canonicalSpecToken(IngredientSpec spec) {
        if (spec == null || spec.alternatives.isEmpty() || spec.alternatives.get(0) == null) {
            return spec != null && spec.label != null ? spec.label : "?";
        }
        ItemKey first = spec.alternatives.get(0);
        if (first.isFluid() || first.isSmelteryFluid()) {
            String fl = ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(first);
            if (fl != null && !fl.isEmpty()) return "fl:" + fl;
        }
        return first.canonicalKey();
    }

    /** 判断钉选机器 ID 与候选配方机器 ID 是否一致或同属原版熔炉 / GT 电炉烧炼体系（FIX-068）。 */
    public static boolean areCompatiblePinMachines(String pinMachineId, String stepMachineId) {
        if (pinMachineId == null || pinMachineId.isEmpty()) return true;
        if (pinMachineId.equals(stepMachineId)) return true;
        return ("vanilla:furnace".equals(pinMachineId) && "gt.recipe.furnace".equals(stepMachineId))
                || ("gt.recipe.furnace".equals(pinMachineId) && "vanilla:furnace".equals(stepMachineId));
    }

    /** 判断 {@code pin} 是否显式携带了具体配方 ID 或输入签名约束（而非仅指定机器类型）。 */
    public static boolean hasExplicitRecipeConstraint(String pin) {
        if (pin == null || pin.trim().isEmpty()) return false;
        String trimmed = pin.trim();
        if (!trimmed.contains(SEP)) {
            return trimmed.indexOf(':') >= 0 && !trimmed.startsWith("gt.recipe.")
                    && !"vanilla:furnace".equals(trimmed)
                    && !"vanilla:crafting_table".equals(trimmed)
                    && !trimmed.startsWith("tconstruct:")
                    && !"chisel:chisel".equals(trimmed)
                    && !"railcraft:coke_oven".equals(trimmed)
                    && com.gtnhrts.world.EnderIoMachine.forId(trimmed) == null
                    && !NasaTier1Layout.MACHINE_ID.equals(trimmed)
                    && !"gtnhrts:water_source".equals(trimmed)
                    && !trimmed.startsWith("gtnhrts:blackbox:")
                    && !trimmed.startsWith("gtnhrts:passive:")
                    && !trimmed.startsWith("gtnhrts:proxy:");
        }
        return !recipeIdOf(trimmed).isEmpty() || !inputSignatureOf(trimmed).isEmpty();
    }

    private static final class ParsedSigToken {
        final ItemKey key;
        final String fluidName;
        final int count;
        final boolean nonConsumed;

        int slot = -1;

        ParsedSigToken(ItemKey key, String fluidName, int count, boolean nonConsumed) {
            this.key = key;
            this.fluidName = fluidName;
            this.count = count;
            this.nonConsumed = nonConsumed;
        }
    }

    private static ItemKey parsePinnedItem(String value) {
        int at = value.lastIndexOf('@');
        if (at == 0) return null;
        if (at > 0) {
            try {
                Integer.parseInt(value.substring(at + 1));
            } catch (NumberFormatException invalidMeta) {
                return null; // 通用存档读取会把损坏的元数据回退到 0，显式选材不能这样恢复。
            }
        }
        return ItemKey.fromCanonicalKey(value);
    }

    private static List<ParsedSigToken> parseSignatureTokens(String sig, int[] circuitOut) {
        if (sig == null || sig.isEmpty()) return Collections.emptyList();
        if (sig.startsWith(SELECTED_INPUTS)) sig = sig.substring(SELECTED_INPUTS.length());
        String[] parts = sig.split(";");
        List<ParsedSigToken> out = new ArrayList<>(parts.length);
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            if (p.isEmpty()) continue;
            if (i == 0 && p.charAt(0) == 'C') {
                try {
                    int circuit = Integer.parseInt(p.substring(1));
                    if (circuit < -1) return Collections.emptyList();
                    if (circuitOut != null && circuitOut.length > 0) circuitOut[0] = circuit;
                } catch (NumberFormatException invalidCircuit) {
                    return Collections.emptyList();
                }
                continue;
            }
            int slot = -1;
            if (p.startsWith("#")) {
                int end = p.indexOf(':');
                if (end < 2) return Collections.emptyList();
                try { slot = Integer.parseInt(p.substring(1, end)); }
                catch (NumberFormatException invalid) { return Collections.emptyList(); }
                if (slot < 0) return Collections.emptyList();
                p = p.substring(end + 1);
            }
            boolean nc = p.startsWith("NC:");
            String body = nc ? p.substring(3) : p;
            int xIdx = body.lastIndexOf('x');
            if (xIdx <= 0 || xIdx >= body.length() - 1) return Collections.emptyList();
            int cnt;
            try {
                cnt = Integer.parseInt(body.substring(xIdx + 1));
            } catch (NumberFormatException e) {
                return Collections.emptyList();
            }
            if (cnt < 0) return Collections.emptyList();
            String itemPart = body.substring(0, xIdx);
            if (itemPart.startsWith("fl:")) {
                out.add(new ParsedSigToken(null, itemPart.substring(3), cnt, nc));
            } else {
                ItemKey ik = parsePinnedItem(itemPart);
                if (ik == null) return Collections.emptyList();
                out.add(new ParsedSigToken(ik, null, cnt, nc));
            }
            out.get(out.size() - 1).slot = slot;
        }
        return out;
    }

    private static boolean specAcceptsSigToken(IngredientSpec sp, ParsedSigToken tok) {
        if (sp == null || tok == null || sp.isProgrammedCircuit) return false;
        // 旧 NEI 卡片可能将一次性工具保存在 NC 格中，仍要精确匹配所选的那一件工具。
        if (sp.nonConsumed != tok.nonConsumed && !(tok.nonConsumed && SingleUseTools.isSingleUse(tok.key)))
            return false;
        if (!sp.nonConsumed && sp.count != tok.count) return false;
        if (tok.fluidName != null) return fluidChoice(sp, tok.fluidName) != null;
        return tok.key != null && sp.accepts(tok.key);
    }

    private static boolean matchesSignatureAgainstAlternatives(RecipeStep step, String sig) {
        if (step == null || sig == null || sig.isEmpty()) return false;
        int[] reqCircuit = new int[]{Integer.MIN_VALUE};
        List<ParsedSigToken> tokens = parseSignatureTokens(sig, reqCircuit);
        if (reqCircuit[0] != Integer.MIN_VALUE && reqCircuit[0] >= 0 && step.requiredCircuit != reqCircuit[0]) {
            return false;
        }
        if (reqCircuit[0] == -1 && step.requiredCircuit >= 0) {
            return false;
        }
        return alignInputs(step, tokens, PinnedRecipeSpec::specAcceptsSigToken, sig.startsWith(SELECTED_INPUTS)) != null;
    }

    private static ItemKey extractFurnaceInputFromRecipeId(String rid) {
        if (rid == null || !rid.startsWith("furnace:")) return null;
        int arrow = rid.indexOf("->");
        if (arrow <= "furnace:".length()) return null;
        return parsePinnedItem(rid.substring("furnace:".length(), arrow).trim());
    }

    private static boolean matchesFurnaceOutput(RecipeStep step, String recipeId) {
        if (!recipeId.startsWith("furnace:")) return true;
        int arrow = recipeId.indexOf("->");
        if (arrow < 0) return true;
        ItemKey output = parsePinnedItem(recipeId.substring(arrow + 2).trim());
        return step.primaryOutput.equals(output);
    }

    /** 判断 {@code pin} 是否精确命中该 {@link RecipeStep}（支持矿辞替代变体与熔炉/电炉互通匹配，FIX-068）。 */
    public static boolean matchesExactRecipe(RecipeStep step, String pin) {
        if (step == null || pin == null || pin.isEmpty()) return false;
        String trimmed = pin.trim();
        if (trimmed.isEmpty()) return false;
        // 索引更新后不能悄悄按原产物收货，避免样板显示的物品与执行步骤不一致。
        if (trimmed.contains(OUTPUT_OVERRIDE)
                && !canSpecifyOutput(step.primaryOutput, pinnedOutputOverride(trimmed))) return false;
        if (!trimmed.contains(SEP)) {
            if (!matchesFurnaceOutput(step, trimmed)) return false;
            if (stableRecipeId(trimmed).equals(trimmed) && (trimmed.equals(step.recipeId)
                    || (!step.recipeId.isEmpty() && stripFlAlt(step.recipeId).equals(trimmed)))) {
                return true;
            }
            ItemKey fIn = extractFurnaceInputFromRecipeId(trimmed);
            return fIn != null && areCompatiblePinMachines("vanilla:furnace", step.machineId)
                    && step.inputs.size() == 1 && step.inputs.get(0).accepts(fIn);
        }
        String mid = machineIdOf(trimmed);
        if (!mid.isEmpty() && !areCompatiblePinMachines(mid, step.machineId)) {
            return false;
        }
        String rid = recipeIdOf(trimmed);
        if (!matchesFurnaceOutput(step, rid)) return false;
        String sig = inputSignatureOf(trimmed);
        if (sig.startsWith(SELECTED_INPUTS) && (!mid.equals(step.machineId)
                || !step.matchesIdentity(recipeIdentityOf(trimmed)))) return false;
        if (sig.startsWith(SUCCESSFUL_SIGNATURE)) {
            return mid.equals(step.machineId) && step.matchesIdentity(sig);
        }
        if ("exact-id".equals(sig)) {
            // 老菜单只保存编号；注册顺序相关的编号在换包后可能指向另一张卡，需要重新选择。
            return stableRecipeId(rid).equals(rid) && mid.equals(step.machineId) && rid.equals(step.recipeId);
        }
        if (!sig.isEmpty()) {
            if (!step.hasAppliedSlots(sig) && !sig.equals(computeInputSignature(step))
                    && !matchesSignatureAgainstAlternatives(step, sig)) {
                return false;
            }
            int identityStart = trimmed.lastIndexOf(SEP);
            String identity = trimmed.substring(identityStart + SEP.length());
            if (!identity.startsWith(SUCCESSFUL_SIGNATURE)) return true; // 带原料签名的旧钉选
            if (mid.equals(step.machineId)) {
                String suffix = "/" + step.primaryOutputCount;
                return identity.endsWith(suffix) && step.matchesIdentity(identity.substring(0, identity.length() - suffix.length()));
            }
            // 原版熔炉和 GT 电炉允许执行相同输入、相同产量的烧炼配方。
            return identity.endsWith("/" + step.primaryOutputCount);
        }
        if (!rid.isEmpty()) {
            if (stableRecipeId(rid).equals(rid)
                    && (rid.equals(step.recipeId) || stripFlAlt(rid).equals(stripFlAlt(step.recipeId)))) {
                return true;
            }
            ItemKey fIn = extractFurnaceInputFromRecipeId(rid);
            if (fIn != null && areCompatiblePinMachines("vanilla:furnace", step.machineId)) {
                List<IngredientSpec> nonCircuit = new ArrayList<>(2);
                for (IngredientSpec in : step.inputs) {
                    if (in != null && !in.isProgrammedCircuit) nonCircuit.add(in);
                }
                if (nonCircuit.size() == 1 && nonCircuit.get(0).accepts(fIn)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static RecipeStep applyOutputOverride(RecipeStep step, String pin) {
        ItemKey override = pinnedOutputOverride(pin);
        if (override == null || step == null || override.equals(step.primaryOutput)) return step;
        if (!canSpecifyOutput(step.primaryOutput, override)) return step;
        return step.withPinnedOutput(override);
    }

    /**
     * 当用户钉选携带具体非通配输入物品（如在矿辞熔炉配方中钉选 {@code gregtech:gt.metaitem.01@2032} GT 铁粉）时，
     * 将该步骤对应的多替代项 {@link IngredientSpec} 收窄锁定为用户指定的具体物品，确保缺料检测树与取料均严格只认该物品（FIX-068）。
     * 同时应用样板显式指定的输出物品覆盖。
     */
    public static RecipeStep narrowStepToPinnedInputs(RecipeStep step, String pin) {
        if (step == null || pin == null || pin.isEmpty()) return step;
        if (step.inputs.isEmpty()) return applyOutputOverride(step, pin);
        String trimmed = pin.trim();
        String sig = trimmed.contains(SEP) ? inputSignatureOf(trimmed) : "";
        String rid = trimmed.contains(SEP) ? recipeIdOf(trimmed) : trimmed;
        if ("exact-id".equals(sig) || sig.startsWith(SUCCESSFUL_SIGNATURE) || step.hasAppliedSlots(sig)) {
            return applyOutputOverride(step, pin);
        }
        List<ParsedSigToken> tokens = parseSignatureTokens(sig, null);
        if (tokens.isEmpty()) {
            ItemKey fIn = extractFurnaceInputFromRecipeId(rid);
            if (fIn != null) {
                tokens = Collections.singletonList(new ParsedSigToken(fIn, null, 1, false));
            }
        }
        if (tokens.isEmpty()) return applyOutputOverride(step, pin);

        int[] assignment = alignInputs(step, tokens, PinnedRecipeSpec::specAcceptsSigToken, sig.startsWith(SELECTED_INPUTS));
        if (assignment == null) return applyOutputOverride(step, pin);
        List<IngredientSpec> narrowedInputs = new ArrayList<>(step.inputs);
        boolean changed = false;
        for (int i = 0; i < assignment.length; i++) {
            if (assignment[i] < 0) continue;
            IngredientSpec original = step.inputs.get(i);
            ParsedSigToken token = tokens.get(assignment[i]);
            ItemKey key = token.fluidName == null ? token.key : fluidChoice(original, token.fluidName);
            IngredientSpec selected = lockMaterial(original, key);
            if (selected == original) continue;
            narrowedInputs.set(i, selected);
            changed = true;
        }
        if (!changed) return applyOutputOverride(step, pin);
        List<IngredientSpec> grid = new ArrayList<>(step.craftingGrid);
        if (step.isCraftingRecipe() && !grid.isEmpty()) {
            // 按索引聚合时的原始替代项和数量回填格子。只看能否接受物品会让两个重叠的矿辞槽串料。
            int[] remaining = new int[step.inputs.size()];
            for (int i = 0; i < remaining.length; i++) {
                IngredientSpec original = step.inputs.get(i);
                if (original != null) remaining[i] = Math.max(1, original.count);
            }
            for (int slot = 0; slot < grid.size(); slot++) {
                IngredientSpec cell = grid.get(slot);
                if (cell == null || !selectable(cell)) continue;
                for (int i = 0; i < remaining.length; i++) {
                    IngredientSpec original = step.inputs.get(i);
                    if (remaining[i] <= 0 || cell.nonConsumed != original.nonConsumed
                            || !cell.alternatives.equals(original.alternatives)) continue;
                    remaining[i] -= Math.max(1, cell.count);
                    if (original != narrowedInputs.get(i)) {
                        grid.set(slot, lockMaterial(cell, narrowedInputs.get(i).alternatives.get(0)));
                    }
                    break;
                }
            }
        }
        return applyOutputOverride(step.withPinnedInputs(narrowedInputs, grid, sig.startsWith(SELECTED_INPUTS) ? sig : null), pin);
    }

    /** 判断 {@code pin} 的机器部分是否与 {@code step.machineId} 匹配或兼容。 */
    public static boolean matchesMachine(RecipeStep step, String pin) {
        if (step == null || pin == null || pin.isEmpty()) return false;
        String mid = machineIdOf(pin);
        return !mid.isEmpty() && areCompatiblePinMachines(mid, step.machineId);
    }

    /** 判断 {@code step} 是否通过精确配方或机器类型匹配 {@code pin}。 */
    public static boolean matchesPinned(RecipeStep step, String pin) {
        return matchesExactRecipe(step, pin) || (!hasExplicitRecipeConstraint(pin) && matchesMachine(step, pin));
    }

    /**
     * 针对 {@code pin} 对候选配方排序的优先级等级（0=精确主配方匹配，1=同卡流体替代，2=仅机器匹配，3=未匹配）。
     */
    public static int matchRank(RecipeStep step, String pin) {
        if (step == null || pin == null || pin.isEmpty()) return 3;
        if (matchesExactRecipe(step, pin)) {
            String rid = pin.contains(SEP) ? recipeIdOf(pin) : pin.trim();
            if (!rid.isEmpty() && rid.equals(step.recipeId)) {
                return 0;
            }
            String sig = inputSignatureOf(pin);
            if (sig.startsWith(SUCCESSFUL_SIGNATURE) || (!sig.isEmpty() && sig.equals(computeInputSignature(step)))) {
                return 0;
            }
            return 1;
        }
        if (matchesMachine(step, pin)) {
            return 2;
        }
        return 3;
    }

    /** 构建配方步骤的编程电路与关键区分原料简短可读摘要。 */
    public static String buildSummaryHint(RecipeStep step) {
        if (step == null) return "";
        StringBuilder sb = new StringBuilder();
        if (step.requiredCircuit >= 0) {
            sb.append("[C#").append(step.requiredCircuit).append("] ");
        }
        List<IngredientSpec> nonCircuit = new ArrayList<>(step.inputs.size());
        for (IngredientSpec in : step.inputs) {
            if (in != null && !in.isProgrammedCircuit && !in.alternatives.isEmpty()) {
                nonCircuit.add(in);
            }
        }
        if (nonCircuit.isEmpty()) {
            return sb.toString().trim();
        }
        List<IngredientSpec> picked = new ArrayList<>(3);
        if (nonCircuit.size() <= 3) {
            picked.addAll(nonCircuit);
        } else {
            // 保留前 2 项固体输入 + 末尾输入（在 GT 配方中通常为焊料或关键反应流体）
            picked.add(nonCircuit.get(0));
            picked.add(nonCircuit.get(1));
            picked.add(nonCircuit.get(nonCircuit.size() - 1));
        }
        for (int i = 0; i < picked.size(); i++) {
            if (i > 0) sb.append(" + ");
            IngredientSpec sp = picked.get(i);
            ItemKey rep = pickDisplayRepresentative(sp);
            String name = rep != null && rep.displayName != null && !rep.displayName.isEmpty()
                    ? rep.displayName
                    : (sp.label != null ? sp.label : "?");
            sb.append(name);
            if (!sp.nonConsumed && sp.count > 0) {
                boolean isFl = rep != null && (rep.isFluid() || rep.isSmelteryFluid());
                sb.append(isFl ? (" " + sp.count + "mB") : (" ×" + sp.count));
            }
        }
        return sb.toString().trim();
    }

    private static ItemKey pickDisplayRepresentative(IngredientSpec sp) {
        if (sp == null || sp.alternatives.isEmpty()) return null;
        if (sp.acceptsCircuitStock()) return sp.displayAlternative();
        if (sp.alternatives.size() == 1) return sp.alternatives.get(0);
        for (ItemKey alt : sp.alternatives) {
            if (alt != null && alt.registryId != null && alt.registryId.startsWith("gregtech:")) {
                return alt;
            }
        }
        for (ItemKey alt : sp.alternatives) {
            if (alt != null && alt.registryId != null && alt.registryId.startsWith("minecraft:")) {
                return alt;
            }
        }
        return sp.alternatives.get(0);
    }

    // GT 2.9.0 的炼药锅展示配方多列一槽水（333 mB）。CauldronWashAction 负责补水，
    // InGameRecipeSource 的手洗步骤只收矿粉。GT 原始配方和 NEI 展示槽两条读取路径都在此对齐。
    private static List<SlotInput> recipeInputsForCard(String machineId, List<SlotInput> slots) {
        if (slots == null) return Collections.emptyList();
        if (!"gt.recipe.cauldron".equals(machineId) || slots.size() != 2) return slots;
        for (int i = 0; i < slots.size(); i++) {
            SlotInput slot = slots.get(i);
            if (slot == null || slot.alternatives.size() != 1) continue;
            ItemKey key = slot.alternatives.get(0);
            if (key != null && "water".equals(key.getFluidName())) {
                return Collections.singletonList(slots.get(1 - i));
            }
        }
        return slots;
    }

    /**
     * 将玩家点击的 NEI 配方卡片（机器 ID + 可选编程电路 + 槽位输入）匹配至候选集中最精确对应的 {@link RecipeStep}。
     */
    public static RecipeStep findBestMatchingStep(List<RecipeStep> candidates,
                                                  String expectedMachineId,
                                                  int neiCircuit,
                                                  List<SlotInput> neiInputs) {
        if (candidates == null || candidates.isEmpty()) return null;
        List<RecipeStep> pool = new ArrayList<>(candidates.size());
        if (expectedMachineId != null && !expectedMachineId.isEmpty()) {
            for (RecipeStep s : candidates) {
                if (s != null && expectedMachineId.equals(s.machineId)) {
                    pool.add(s);
                }
            }
        }
        if (pool.isEmpty()) {
            if (expectedMachineId != null && !expectedMachineId.isEmpty()) {
                return null;
            }
            for (RecipeStep s : candidates) {
                if (s != null) pool.add(s);
            }
        }
        List<SlotInput> safeSlots = recipeInputsForCard(expectedMachineId, neiInputs);
        for (SlotInput slot : safeSlots) {
            if (slot == null || slot.alternatives.isEmpty() || slot.alternatives.get(0) == null) return null;
        }
        List<SlotInput> aggregatedSlots = aggregateSlots(safeSlots);

        RecipeStep best = null;
        int bestScore = Integer.MIN_VALUE;
        boolean ambiguous = false;
        for (RecipeStep step : pool) {
            int score = scoreCandidate(step, neiCircuit, safeSlots, aggregatedSlots);
            if (score < 0) continue;
            // Ore expansion may give two furnace entries exactly the same alternatives.
            // Prefer the registered input shown on the card, after validating the full slot and yield.
            if ("vanilla:furnace".equals(step.machineId) && safeSlots.size() == 1
                    && safeSlots.get(0).alternatives.get(0).equals(extractFurnaceInputFromRecipeId(step.recipeId))) {
                score += 100;
            }
            if (score > bestScore) {
                bestScore = score;
                best = step;
                ambiguous = false;
            } else if (score == bestScore && !best.successfulRouteSignature().equals(step.successfulRouteSignature())) {
                ambiguous = true;
            }
        }
        return ambiguous ? null : best;
    }

    private static int scoreCandidate(RecipeStep step,
                                      int neiCircuit,
                                      List<SlotInput> rawSlots,
                                      List<SlotInput> aggregatedSlots) {
        if (step.requiredCircuit != neiCircuit) return -1;

        List<IngredientSpec> nonCircuitInputs = new ArrayList<>(step.inputs.size());
        for (IngredientSpec in : step.inputs) {
            if (in != null && !in.isProgrammedCircuit) {
                nonCircuitInputs.add(in);
            }
        }

        int inputScore = Math.max(
                scoreSlotAlignment(nonCircuitInputs, rawSlots),
                scoreSlotAlignment(nonCircuitInputs, aggregatedSlots));

        if (step.isCraftingRecipe() && !step.craftingGrid.isEmpty()) {
            List<IngredientSpec> gridSpecs = new ArrayList<>(9);
            for (IngredientSpec cell : step.craftingGrid) {
                if (cell != null && !cell.isProgrammedCircuit) {
                    gridSpecs.add(cell);
                }
            }
            if (!gridSpecs.isEmpty()) {
                inputScore = Math.max(inputScore, scoreSlotAlignment(gridSpecs, rawSlots));
            }
        }

        return inputScore;
    }

    private static List<SlotInput> aggregateSlots(List<SlotInput> rawSlots) {
        if (rawSlots == null || rawSlots.size() <= 1) {
            return rawSlots != null ? rawSlots : Collections.emptyList();
        }
        Map<String, List<ItemKey>> altsByKey = new LinkedHashMap<>();
        Map<String, Integer> countsByKey = new LinkedHashMap<>();
        int anonIdx = 0;
        for (SlotInput slot : rawSlots) {
            if (slot == null || slot.alternatives.isEmpty() || slot.alternatives.get(0) == null) continue;
            ItemKey first = slot.alternatives.get(0);
            String k = (first.isFluid() || first.isSmelteryFluid())
                    ? ("fl:" + ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(first) + "#" + (anonIdx++))
                    : first.canonicalKey();
            altsByKey.putIfAbsent(k, slot.alternatives);
            countsByKey.merge(k, slot.count, Integer::sum);
        }
        List<SlotInput> out = new ArrayList<>(altsByKey.size());
        for (Map.Entry<String, List<ItemKey>> e : altsByKey.entrySet()) {
            out.add(new SlotInput(e.getValue(), countsByKey.getOrDefault(e.getKey(), 1)));
        }
        return out;
    }

    private static int scoreSlotAlignment(List<IngredientSpec> stepSpecs, List<SlotInput> cardSlots) {
        int size = stepSpecs.size();
        if (size != cardSlots.size()) return -1;
        if (size == 0) return 0;
        int[][] scores = new int[size][size];
        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) scores[i][j] = pairMatchScore(stepSpecs.get(i), cardSlots.get(j));
        }
        return bestAlignmentScore(scores);
    }

    /** 匈牙利算法求所有输入的一一匹配最高分。零分表示不能匹配，缺一格就拒绝整张卡。 */
    private static int bestAlignmentScore(int[][] scores) {
        int n = scores.length;
        int[] owner = new int[n + 1], from = new int[n + 1];
        int[] rowCost = new int[n + 1], colCost = new int[n + 1];
        for (int row = 1; row <= n; row++) {
            owner[0] = row;
            int col = 0;
            int[] distance = new int[n + 1];
            Arrays.fill(distance, Integer.MAX_VALUE);
            boolean[] used = new boolean[n + 1];
            do {
                used[col] = true;
                int current = owner[col], next = 0;
                for (int j = 1; j <= n; j++) {
                    if (used[j]) continue;
                    int score = scores[current - 1][j - 1];
                    int cost = -score - rowCost[current] - colCost[j];
                    if (score > 0 && cost < distance[j]) {
                        distance[j] = cost;
                        from[j] = col;
                    }
                    if (distance[j] < distance[next]) next = j;
                }
                if (next == 0) return -1;
                int delta = distance[next];
                for (int j = 0; j <= n; j++) {
                    if (used[j]) {
                        rowCost[owner[j]] += delta;
                        colCost[j] -= delta;
                    } else if (distance[j] != Integer.MAX_VALUE) distance[j] -= delta;
                }
                col = next;
            } while (owner[col] != 0);
            do {
                owner[col] = owner[from[col]];
                col = from[col];
            } while (col != 0);
        }
        return colCost[0];
    }

    /** 两个矿辞槽可能都接受同一件物品；允许给已占用的槽换一个匹配项。 */
    private static boolean assignCardSlot(int spec, int[][] scores, int[] owner, boolean[] tried) {
        for (int slot = 0; slot < owner.length; slot++) {
            if (tried[slot] || scores[spec][slot] <= 0) continue;
            tried[slot] = true;
            if (owner[slot] < 0 || assignCardSlot(owner[slot], scores, owner, tried)) {
                owner[slot] = spec;
                return true;
            }
        }
        return false;
    }

    private static int pairMatchScore(IngredientSpec spec, SlotInput slot) {
        if (spec == null || slot == null || slot.alternatives.isEmpty()) return 0;
        if (!spec.nonConsumed && spec.count != slot.count) return 0;
        // 第一项是当前显示的材料。轮播列表的其他项只能佐证配方身份，不能代替玩家选中的变体。
        ItemKey focus = slot.alternatives.get(0);
        if (focus == null || !acceptsFocus(spec, slot)) return 0;
        if (spec.alternatives.equals(slot.alternatives)) return 160;
        if (spec.alternatives.size() == slot.alternatives.size() && spec.alternatives.size() > 1
                && new java.util.HashSet<>(spec.alternatives).equals(new java.util.HashSet<>(slot.alternatives))) return 160;
        if (spec.alternatives.contains(focus)) return 145;
        return 120;
    }
}
