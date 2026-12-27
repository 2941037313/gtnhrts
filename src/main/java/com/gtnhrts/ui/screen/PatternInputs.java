package com.gtnhrts.ui.screen;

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
    record Choice(RecipeStep step, ItemKey item, int count) {}
    private record Amount(ItemKey item, int count) {}

    final RecipeStep step;
    final boolean allowOres;
    final boolean hasOreChoices;
    final ItemKey output;
    private final Map<Integer, ItemKey> selected;
    private final List<List<Choice>> options;
    private final String original;
    private final java.util.Set<String> stockOnly;

    PatternInputs(RecipeStep step, List<RecipeStep> recipes, String pin) {
        this(step, recipes, pin, null, -1, null, null);
    }

    private PatternInputs(RecipeStep step, List<RecipeStep> recipes, String pin,
                          PatternInputs previous, int slot, ItemKey chosen, ItemKey chosenOutput) {
        this.step = step;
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
            if (item == null || !input.accepts(item)) item = PinnedRecipeSpec.patternDisplay(input, pin, i);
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

    boolean hasEditableInput() {
        for (int i = 0; i < options.size(); i++) if (editable(i)) return true;
        return false;
    }

    /** 只有一种材料可以更换时直接列出候选，多个槽可调时先让玩家点槽。 */
    int onlyEditableInput() {
        int result = -1;
        for (int i = 0; i < options.size(); i++) {
            if (!editable(i)) continue;
            if (result >= 0) return -1;
            result = i;
        }
        return result;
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
        return new PatternInputs(choice.step, recipes, null, this, slot, choice.item, output);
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

    boolean changesOutput(ItemKey direct) {
        return !output.equals(direct) && PinnedRecipeSpec.canSpecifyOutput(step.primaryOutput, direct);
    }

    boolean canReplace(ItemKey direct) {
        for (int slot = 0; slot < options.size(); slot++) if (changesInput(slot, direct)) return true;
        return changesOutput(direct);
    }

    /** 指定样板的实际产出物品（例如将 NEI 显示的 IC2 铁板改为机器实际吐出的 GT 铁板）。 */
    PatternInputs chooseOutput(ItemKey nextOutput) {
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
