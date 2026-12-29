package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.RecipeStep;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 样板输入草稿。跨配方换料必须切换到完整的索引做法，不能拼装配方。 */
final class PatternInputs {
    record Choice(RecipeStep step, ItemKey item, int count) {
        RecipeStock.Material supply(int slot, int bag, int stored) {
            int available = (int) Math.min(Integer.MAX_VALUE, (long) bag + stored);
            return new RecipeStock.Material(step.inputs.get(slot), item, available, Math.max(1, count));
        }
    }
    private record Amount(ItemKey item, int count) {}

    /** 格子、自动进入唯一可选槽和材料列表使用相同的实物候选。 */
    record Choices(List<List<Choice>> inputs, Map<ItemKey, RecipeStep> outputs, boolean oreAlternatives) {
        boolean editable(int slot) {
            return slot >= 0 && slot < inputs.size() && inputs.get(slot).size() > 1;
        }
        int onlyEditableInput() {
            int result = -1;
            for (int i = 0; i < inputs.size(); i++) {
                if (!editable(i)) continue;
                if (result >= 0) return -1;
                result = i;
            }
            return result;
        }
        boolean editableOutput() { return outputs.size() > 1; }
    }

    final RecipeStep step;
    final List<RecipeStep> recipes;
    // 合成树中的节点必须满足父节点的需求，只有独立样板编辑器传入跨产物的查询源。
    private final IRecipeSource productsFrom;
    private final List<ItemKey> otherProducts;
    private List<RecipeStep> products;
    final boolean allowOres;
    final boolean hasOreChoices;
    final ItemKey output;
    private final Map<Integer, ItemKey> selected;
    private final List<List<Choice>> options;
    private final String original;
    private final java.util.Set<String> stockOnly;

    PatternInputs(RecipeStep step, List<RecipeStep> recipes, String pin) {
        this(step, recipes, pin, null);
    }

    PatternInputs(RecipeStep step, List<RecipeStep> recipes, String pin, IRecipeSource productsFrom) {
        this(step, recipes, pin, productsFrom, Map.of());
    }

    PatternInputs(RecipeStep step, List<RecipeStep> recipes, String pin, IRecipeSource productsFrom,
                  Map<ItemKey, Integer> stock) {
        this(step, recipes, pin, productsFrom, null, -1, null, null, stock);
    }

    private PatternInputs(RecipeStep step, List<RecipeStep> recipes, String pin, IRecipeSource productsFrom,
                          PatternInputs previous, int slot, ItemKey chosen, ItemKey chosenOutput,
                          Map<ItemKey, Integer> stock) {
        this.step = step;
        this.recipes = recipes;
        this.productsFrom = productsFrom;
        otherProducts = productsFrom == null ? List.of() : step.otherProducts();
        stockOnly = previous == null ? PinnedRecipeSpec.stockOnlyInputs(pin) : previous.stockOnly;
        RecipeStep focused = PinnedRecipeSpec.narrowStepToPinnedInputs(step, pin);
        ItemKey resolvedOutput = chosenOutput != null ? chosenOutput
                : previous != null ? previous.output
                : focused.primaryOutput;
        if (resolvedOutput == null || resolvedOutput.isFluid() != step.primaryOutput.isFluid()
                || resolvedOutput.isSmelteryFluid() != step.primaryOutput.isSmelteryFluid()) {
            resolvedOutput = step.primaryOutput;
        }
        output = resolvedOutput;
        boolean hasOres = false, needsLock = false;
        selected = new LinkedHashMap<>();
        options = choices(step, recipes);
        for (int i = 0; i < step.inputs.size(); i++) {
            IngredientSpec input = focused.inputs.get(i);
            if (input == null || input.alternatives.isEmpty()) continue;
            ItemKey item = i == slot ? chosen : previous == null ? null : previous.get(i);
            if (item == null || !input.accepts(item)) {
                item = PinnedRecipeSpec.patternDisplay(input, pin, i, stock);
            }
            if (item == null) continue;
            selected.put(i, item);
            // 另一条机器配方可以手选，但不能借矿辞开关自动换成它。
            if (!TerminalCatalog.fluid(item) && substitutable(step.inputs.get(i))) {
                hasOres = true;
                needsLock |= substitutable(input);
            }
        }
        hasOreChoices = hasOres;
        // 手选物品表示只用该物品。改流体或改输出不影响矿辞开关。
        allowOres = previous == null ? PinnedRecipeSpec.allowsOreSubstitution(pin)
                : previous.allowOres && (slot < 0 || TerminalCatalog.fluid(chosen));
        // 菜单或老样板可能只给出了工序。保存时将画面上的材料写进去，不能直接复用宽泛的工序编号。
        original = needsLock && !allowOres ? null : pin;
    }

    private static boolean substitutable(IngredientSpec input) {
        return !input.isProgrammedCircuit && (input.alternatives.size() > 1
                || input.alternatives.size() == 1 && input.alternatives.get(0).hasVariantWildcard());
    }

    private PatternInputs(PatternInputs source, boolean allowOres, ItemKey output) {
        step = source.step;
        recipes = source.recipes;
        productsFrom = source.productsFrom;
        otherProducts = source.otherProducts;
        products = source.products;
        stockOnly = source.stockOnly;
        selected = source.selected;
        options = source.options;
        hasOreChoices = source.hasOreChoices;
        this.allowOres = allowOres;
        this.output = output;
        original = null;
    }

    ItemKey get(int input) { return selected.get(input); }
    ItemKey output() { return output; }
    List<Choice> choices(int input) { return options.get(input); }
    boolean editable(int input) {
        return input >= 0 && input < options.size() && (choices(input).size() > 1 || hasWildcard(input));
    }

    boolean hasWildcard(int slot) {
        IngredientSpec source = step.inputs.get(slot);
        return source != null && !source.isProgrammedCircuit && source.alternatives.stream()
                .anyMatch(item -> item != null && item.hasVariantWildcard());
    }

    boolean hasEditableInput(Iterable<ItemKey> available) {
        for (int i = 0; i < options.size(); i++) if (choices(i, available).size() > 1) return true;
        return false;
    }

    Choices resolve(Iterable<ItemKey> available) {
        List<List<Choice>> inputs = new ArrayList<>();
        boolean ores = false;
        for (int i = 0; i < options.size(); i++) {
            var actual = choices(i, available);
            inputs.add(actual);
            if (hasOreChoices && actual.size() > 1 && actual.stream()
                    .filter(c -> c.step == step && !TerminalCatalog.fluid(c.item))
                    .map(Choice::item).distinct().limit(2).count() > 1) ores = true;
        }
        Map<ItemKey, RecipeStep> outputs = new LinkedHashMap<>();
        for (var product : products()) outputs.put(product.primaryOutput, product);
        outputs.putIfAbsent(output, step);
        if (!step.primaryOutput.oreTags.isEmpty()) {
            for (var item : available) {
                if (PinnedRecipeSpec.canSpecifyOutput(step.primaryOutput, item)) outputs.putIfAbsent(item, step);
            }
        }
        return new Choices(inputs, outputs, ores);
    }

    // 通配损伤值代表多个真实品种，只有物品种类相同且配方实际接受的品种才可选。
    List<Choice> choices(int slot, Iterable<ItemKey> available) {
        if (!hasWildcard(slot)) return choices(slot);
        Map<ItemKey, Choice> variants = new LinkedHashMap<>();
        for (Choice choice : choices(slot)) variants.put(choice.item, choice);
        addVariant(variants, slot, get(slot));
        for (ItemKey item : available) addVariant(variants, slot, item);
        return List.copyOf(variants.values());
    }

    private void addVariant(Map<ItemKey, Choice> variants, int slot, ItemKey item) {
        if (matchesWildcard(slot, item)) variants.putIfAbsent(item, new Choice(step, item, step.inputs.get(slot).count));
    }

    private boolean matchesWildcard(int slot, ItemKey item) {
        return item != null && item.meta != ItemKey.WILDCARD_META && !TerminalCatalog.fluid(item)
                && step.inputs.get(slot).alternatives.stream()
                .anyMatch(k -> k != null && k.hasVariantWildcard() && item.matches(k));
    }
    boolean selected(int input, Choice choice) { return choice.step == step && choice.item.equals(get(input)); }

    PatternInputs choose(int slot, Choice choice, List<RecipeStep> recipes) {
        if (!choices(slot).contains(choice) && (choice.step != step || !hasWildcard(slot)
                || step.inputs.get(slot).count != choice.count || !matchesWildcard(slot, choice.item)))
            throw new IllegalArgumentException("Invalid input choice");
        return new PatternInputs(choice.step, recipes, null, productsFrom, this, slot, choice.item, output, Map.of());
    }

    /** 背包里是实物，GT 的冷却单元等配方条目可能带通配耐久。只允许切换到实际存在的做法。 */
    private Choice directChoice(int slot, ItemKey direct) {
        if (direct == null || !editable(slot)) return null;
        for (Choice c : options.get(slot)) {
            if (direct.equals(c.item) || c.item.meta == ItemKey.WILDCARD_META
                    && c.item.registryId.equals(direct.registryId)) return c;
        }
        return matchesWildcard(slot, direct) ? new Choice(step, direct, step.inputs.get(slot).count) : null;
    }

    PatternInputs chooseItemDirect(int slot, ItemKey direct, List<RecipeStep> recipes) {
        Choice choice = directChoice(slot, direct);
        return choice == null ? null : choose(slot, choice, recipes);
    }

    boolean changesInput(int slot, ItemKey direct) {
        Choice choice = directChoice(slot, direct);
        return choice != null && !choice.item.equals(get(slot));
    }

    /** 只查本配方列出的产物。每个候选必须确实存在于该产物的可用索引中。 */
    List<RecipeStep> products() {
        if (products != null) return products;
        List<RecipeStep> result = new ArrayList<>();
        result.add(step);
        for (var key : otherProducts) {
            RecipeStep best = null;
            for (var candidate : productsFrom.enabledProductionRecipes(key)) {
                if (!step.sharesProductsWith(candidate) || !key.equals(candidate.primaryOutput)) continue;
                if (candidate.preferredOutputTo(best)) best = candidate;
            }
            if (best != null) result.add(best);
        }
        return products = List.copyOf(result);
    }

    private RecipeStep product(ItemKey item) {
        if (item == null || !otherProducts.contains(item)) return null;
        for (var candidate : products()) if (candidate.primaryOutput.equals(item)) return candidate;
        return null;
    }

    boolean changesOutput(ItemKey direct) {
        return !output.equals(direct) && (product(direct) != null
                || PinnedRecipeSpec.canSpecifyOutput(step.primaryOutput, direct));
    }

    boolean canReplace(ItemKey direct) {
        for (int slot = 0; slot < options.size(); slot++) if (changesInput(slot, direct)) return true;
        return changesOutput(direct);
    }

    /** 换主产物使用完整索引做法。只有纠正同矿辞成品才保留原目标并只改收货物品。 */
    PatternInputs chooseOutput(ItemKey nextOutput) {
        RecipeStep product = product(nextOutput);
        if (product != null) {
            return new PatternInputs(product, productsFrom.enabledProductionRecipes(nextOutput), null,
                    productsFrom, this, -1, null, product.primaryOutput, Map.of());
        }
        if (!PinnedRecipeSpec.canSpecifyOutput(step.primaryOutput, nextOutput)) return null;
        return new PatternInputs(this, allowOres, nextOutput);
    }

    PatternInputs toggleOres() { return new PatternInputs(this, !allowOres, output); }

    String pin() {
        ItemKey outOverride = output.equals(step.primaryOutput) ? null : output;
        return original != null ? original : PinnedRecipeSpec.withStockOnlyInputs(
                PinnedRecipeSpec.encodePatternChoice(step, selected, allowOres, outOverride), stockOnly);
    }

    private static List<List<Choice>> choices(RecipeStep step, List<RecipeStep> recipes) {
        List<Map<Amount, Choice>> slots = new ArrayList<>();
        for (var input : step.inputs) {
            Map<Amount, Choice> items = new LinkedHashMap<>();
            if (input != null && !input.isProgrammedCircuit) add(items, step, input);
            slots.add(items);
        }
        for (var other : recipes) {
            if (other == step) continue;
            int slot = variantSlot(step, other);
            if (slot >= 0) add(slots.get(slot), other, other.inputs.get(slot));
        }
        return slots.stream().map(s -> List.copyOf(s.values())).toList();
    }

    private static void add(Map<Amount, Choice> options, RecipeStep step, IngredientSpec input) {
        for (ItemKey item : input.alternatives) {
            if (item == null || item.hasVariantWildcard()) continue;
            options.putIfAbsent(new Amount(item, input.count), new Choice(step, item, input.count));
        }
    }

    // GT 可能将同一工序的不同用料分成多条配方，例如能源仓的氦和钠钾冷却单元。
    // 只展示单槽变化。其他槽、机器条件、产物均需一致，原有流体做法可改变用量。
    private static int variantSlot(RecipeStep step, RecipeStep other) {
        if (step.kind != other.kind || !step.machineId.equals(other.machineId)
                || !step.primaryOutput.equals(other.primaryOutput) || step.primaryOutputCount != other.primaryOutputCount
                || step.requiredCircuit != other.requiredCircuit || step.inputs.size() != other.inputs.size()
                || step.minTier != other.minTier || step.requiredHeat != other.requiredHeat
                || step.requiresCleanroom != other.requiresCleanroom || step.isRecycle != other.isRecycle
                || step.outputChance != other.outputChance || step.extraOutputs.size() != other.extraOutputs.size())
            return -1;
        for (int i = 0; i < step.extraOutputs.size(); i++) {
            var a = step.extraOutputs.get(i);
            var b = other.extraOutputs.get(i);
            if (!a.item.equals(b.item) || a.count != b.count) return -1;
        }
        int slot = -1;
        for (int i = 0; i < step.inputs.size(); i++) {
            IngredientSpec a = step.inputs.get(i), b = other.inputs.get(i);
            if (a == b) continue;
            if (a == null || b == null || a.nonConsumed != b.nonConsumed
                    || a.isProgrammedCircuit != b.isProgrammedCircuit || a.circuitNumber != b.circuitNumber
                    || a.consumptionChance != b.consumptionChance) return -1;
            if (a.count == b.count && a.alternatives.equals(b.alternatives)) continue;
            if (slot >= 0 || a.isProgrammedCircuit || a.alternatives.isEmpty() || b.alternatives.isEmpty()) return -1;
            boolean fluid = TerminalCatalog.fluid(a.alternatives.get(0));
            if (!fluid && (step.kind != RecipeStep.Kind.GT_MACHINE || a.nonConsumed || a.count != b.count
                    || step.durationTicks != other.durationTicks || step.shaped || other.shaped)) return -1;
            if (a.alternatives.stream().anyMatch(k -> k == null || TerminalCatalog.fluid(k) != fluid)
                    || b.alternatives.stream().anyMatch(k -> k == null || TerminalCatalog.fluid(k) != fluid))
                return -1;
            slot = i;
        }
        return slot;
    }
}
