package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.RecipeStep;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 样板输入草稿。切换不同用量的流体时选中完整的索引做法，不手动拼装配方。 */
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

    PatternInputs(RecipeStep step, List<RecipeStep> recipes, String pin) {
        this(step, recipes, pin, null, -1, null, null);
    }

    private PatternInputs(RecipeStep step, List<RecipeStep> recipes, String pin,
                          PatternInputs previous, int slot, ItemKey chosen, ItemKey chosenOutput) {
        this.step = step;
        original = pin;
        RecipeStep focused = PinnedRecipeSpec.narrowStepToPinnedInputs(step, pin);
        ItemKey resolvedOutput = chosenOutput != null ? chosenOutput
                : previous != null ? previous.output
                : focused.primaryOutput;
        if (resolvedOutput == null || resolvedOutput.isFluid() != step.primaryOutput.isFluid()
                || resolvedOutput.isSmelteryFluid() != step.primaryOutput.isSmelteryFluid()) {
            resolvedOutput = step.primaryOutput;
        }
        output = resolvedOutput;
        boolean hasOres = false, lockedOres = false;
        selected = new LinkedHashMap<>();
        options = new ArrayList<>(step.inputs.size());
        for (int i = 0; i < step.inputs.size(); i++) {
            IngredientSpec input = focused.inputs.get(i);
            List<Choice> choices = choices(step, recipes, i);
            options.add(choices);
            if (input == null || input.alternatives.isEmpty()) continue;
            ItemKey item = i == slot ? chosen : previous == null ? null : previous.get(i);
            if (item == null || !input.accepts(item)) item = PinnedRecipeSpec.patternDisplay(input, pin, i);
            if ((item == null || item.meta == ItemKey.WILDCARD_META) && !choices.isEmpty()) item = choices.get(0).item;
            if (item == null) continue;
            selected.put(i, item);
            if (editable(i) && !TerminalCatalog.fluid(item)) {
                hasOres = true;
                if (input.alternatives.size() == 1 && input.alternatives.get(0).meta != ItemKey.WILDCARD_META)
                    lockedOres = true;
            }
        }
        hasOreChoices = hasOres;
        // 手选物品表示只用该物品。改流体或改输出不影响矿辞开关。
        allowOres = previous == null ? !lockedOres
                : (slot < 0 ? previous.allowOres : previous.allowOres && TerminalCatalog.fluid(chosen));
    }

    private PatternInputs(PatternInputs source, boolean allowOres, ItemKey output) {
        step = source.step;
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
                .anyMatch(item -> item != null && item.meta == ItemKey.WILDCARD_META);
    }

    // 从树上点击子材料时，优先命中已指定的槽，避免一个更宽的矿辞槽抢走它。
    int editableInputFor(ItemKey material) {
        if (material == null) return -1;
        int matching = -1;
        for (int i = 0; i < options.size(); i++) {
            if (!editable(i)) continue;
            if (material.equals(get(i))) return i;
            if (matching < 0 && step.inputs.get(i).accepts(material)) matching = i;
        }
        return matching;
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
                .anyMatch(k -> k != null && k.meta == ItemKey.WILDCARD_META && item.matches(k));
    }
    boolean selected(int input, Choice choice) { return choice.step == step && choice.item.equals(get(input)); }

    PatternInputs choose(int slot, Choice choice, List<RecipeStep> recipes) {
        if (!choices(slot).contains(choice) && (choice.step != step || !hasWildcard(slot)
                || step.inputs.get(slot).count != choice.count || !matchesWildcard(slot, choice.item)))
            throw new IllegalArgumentException("Invalid input choice");
        return new PatternInputs(choice.step, recipes, null, this, slot, choice.item, output);
    }

    /** 直接用背包/手持物品指定输入槽：匹配候选列表中的对应项，并自动锁定为绝对匹配。 */
    PatternInputs chooseItemDirect(int slot, ItemKey direct, List<RecipeStep> recipes) {
        if (direct == null || !editable(slot)) return null;
        for (Choice c : options.get(slot)) {
            if (direct.equals(c.item)) return choose(slot, c, recipes);
        }
        if (matchesWildcard(slot, direct)) return new PatternInputs(step, recipes, null, this, slot, direct, output);
        return null;
    }

    /** 指定样板的实际产出物品（例如将 NEI 显示的 IC2 铁板改为机器实际吐出的 GT 铁板）。 */
    PatternInputs chooseOutput(ItemKey nextOutput) {
        if (!PinnedRecipeSpec.canSpecifyOutput(step.primaryOutput, nextOutput)) return null;
        return new PatternInputs(this, allowOres, nextOutput);
    }

    PatternInputs toggleOres() { return new PatternInputs(this, !allowOres, output); }

    String pin() {
        ItemKey outOverride = output.equals(step.primaryOutput) ? null : output;
        return original != null ? original : PinnedRecipeSpec.encodePatternChoice(step, selected, allowOres, outOverride);
    }

    private static List<Choice> choices(RecipeStep step, List<RecipeStep> recipes, int slot) {
        IngredientSpec input = step.inputs.get(slot);
        if (input == null || input.isProgrammedCircuit || input.alternatives.isEmpty()) return List.of();
        Map<Amount, Choice> values = new LinkedHashMap<>();
        add(values, step, input);
        if (!values.isEmpty() && TerminalCatalog.fluid(values.values().iterator().next().item)) {
            for (var other : recipes) {
                if (other == step || !fluidVariant(step, other, slot)) continue;
                add(values, other, other.inputs.get(slot));
            }
        }
        return List.copyOf(values.values());
    }

    private static void add(Map<Amount, Choice> options, RecipeStep step, IngredientSpec input) {
        for (ItemKey item : input.alternatives) {
            if (item == null || item.meta == ItemKey.WILDCARD_META) continue;
            options.putIfAbsent(new Amount(item, input.count), new Choice(step, item, input.count));
        }
    }

    // GT 的等量流体在同一槽，异量流体可能在 :flalt 或独立注册的同机做法中。
    // 不把不相关的工序、不同电路或同时更换其他流体的路线当作单槽替代。
    private static boolean fluidVariant(RecipeStep step, RecipeStep other, int slot) {
        if (step.kind != other.kind || !step.machineId.equals(other.machineId)
                || !step.primaryOutput.equals(other.primaryOutput) || step.primaryOutputCount != other.primaryOutputCount
                || step.requiredCircuit != other.requiredCircuit || step.inputs.size() != other.inputs.size()) return false;
        for (int i = 0; i < step.inputs.size(); i++) {
            IngredientSpec a = step.inputs.get(i), b = other.inputs.get(i);
            if (a == b) continue;
            if (a == null || b == null || a.nonConsumed != b.nonConsumed
                    || a.isProgrammedCircuit != b.isProgrammedCircuit || a.circuitNumber != b.circuitNumber) return false;
            if (i == slot) {
                if (b.alternatives.isEmpty() || b.alternatives.stream().anyMatch(k -> k == null || !TerminalCatalog.fluid(k)))
                    return false;
            } else if (a.count != b.count || !a.alternatives.equals(b.alternatives)) {
                return false;
            }
        }
        return true;
    }
}
