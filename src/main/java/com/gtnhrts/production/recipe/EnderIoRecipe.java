package com.gtnhrts.production.recipe;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.world.EnderIoMachine;
import com.gtnhrts.world.WorldStation;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Snapshot the live Ender IO managers, including pack overrides, without linking Ender IO on other clients. */
public final class EnderIoRecipe {
    private EnderIoRecipe() {}

    public record Layout(EnderIoMachine machine, int energy, List<Integer> slots) {
        public Layout { slots = List.copyOf(slots); }

        public int ticks(WorldStation station) {
            return 1 + (Math.max(1, energy) - 1) / machine.power(station);
        }
    }

    private record Output(ItemKey item, int count, int chance) {}

    static Map<String, List<RecipeStep>> index() {
        var byItem = new LinkedHashMap<String, List<RecipeStep>>();
        for (var machine : EnderIoMachine.values()) {
            try {
                var type = Class.forName(machine.managerClass);
                var manager = type.getMethod("getInstance").invoke(null);
                var recipes = (List<?>) call(manager, "getRecipes");
                int count = 0, skipped = 0;
                for (var recipe : recipes.toArray()) {
                    try {
                        var steps = read(machine, recipe, ItemKeyAdapter::fromStack);
                        for (var step : steps) {
                            byItem.computeIfAbsent(step.primaryOutput.registryId, k -> new ArrayList<>()).add(step);
                        }
                        if (!steps.isEmpty()) count++;
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                        if (skipped++ == 0) GtnhRtsMod.LOG.warn("[EnderIO] Cannot read a recipe in " + machine.id, e);
                    }
                }
                GtnhRtsMod.LOG.info("[EnderIO] {}: indexed {} recipes, {} read failures", machine.id, count, skipped);
            } catch (ClassNotFoundException ignored) {
                // Optional mod absent.
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                GtnhRtsMod.LOG.warn("[EnderIO] Cannot read " + machine.id, e);
            }
        }
        byItem.replaceAll((key, value) -> List.copyOf(value));
        return Collections.unmodifiableMap(byItem);
    }

    static List<RecipeStep> read(EnderIoMachine machine, Object recipe, Function<ItemStack, ItemKey> keys)
            throws ReflectiveOperationException {
        if (recipe == null || !Boolean.TRUE.equals(call(recipe, "isValid"))) return List.of();
        Object[] inputs = (Object[]) call(recipe, "getInputs");
        Object[] outputs = (Object[]) call(recipe, "getOutputs");
        if (inputs.length == 0 || inputs.length > machine.inputs || outputs.length == 0
                || outputs.length > machine.outputs) return List.of();

        // Explicit positions take priority. -1 means any free material slot. The two tools and
        // the optional grinding ball are installed equipment and are not recipe ingredients.
        IngredientSpec[] grid = new IngredientSpec[machine.inputs];
        List<IngredientSpec> loose = new ArrayList<>();
        for (var input : inputs) {
            if (input == null || Boolean.TRUE.equals(call(input, "isFluid"))) return List.of();
            int slot = (int) call(input, "getSlotNumber");
            var stack = (ItemStack) call(input, "getInput");
            if (stack == null || stack.stackSize < 1 || stack.stackSize > stack.getMaxStackSize()
                    || machine == EnderIoMachine.SLICE && stack.stackSize != 1) return List.of();
            var alternatives = choices(input, stack, keys);
            if (alternatives.isEmpty()) return List.of();
            var spec = IngredientSpec.consumedAny(alternatives, stack.stackSize, alternatives.get(0).displayName);
            if (slot == -1) loose.add(spec);
            else if (slot >= 0 && slot < grid.length && grid[slot] == null) grid[slot] = spec;
            else return List.of();
        }
        var slots = new ArrayList<Integer>();
        var items = new ArrayList<IngredientSpec>();
        StringBuilder identity = new StringBuilder(machine.id);
        int free = 0;
        for (int i = 0; i < grid.length; i++) {
            var spec = grid[i] == null && free < loose.size() ? loose.get(free++) : grid[i];
            if (spec == null) continue;
            slots.add(i);
            items.add(spec);
            identity.append(':').append(i).append('=').append(spec.count).append('x')
                    .append(spec.alternatives.get(0).canonicalKey());
        }

        var layout = new Layout(machine, (int) call(recipe, "getEnergyRequired"), slots);
        List<Output> results = new ArrayList<>();
        for (var output : outputs) {
            if (output == null || Boolean.TRUE.equals(call(output, "isFluid"))) return List.of();
            var stack = (ItemStack) call(output, "getOutput");
            if (stack == null || stack.stackSize < 1) return List.of();
            var key = keys.apply(stack);
            if (key == null || key.isFluid()) return List.of();
            float chance = (float) call(output, "getChance");
            if (!Float.isFinite(chance) || chance <= 0) return List.of();
            int basisPoints = chance >= 1 ? 10000 : Math.max(1, Math.min(9999, Math.round(chance * 10000)));
            results.add(new Output(key, stack.stackSize, basisPoints));
        }

        // An optional output can itself be requested. Never promise it as a guaranteed
        // byproduct of another step. Duplicate SAG bonus rolls must not replace a certain yield.
        var steps = new ArrayList<RecipeStep>();
        var optional = results.stream().filter(o -> o.chance < 10000).map(Output::item).toList();
        for (int i = 0; i < results.size(); i++) {
            var target = results.get(i);
            if (target.chance < 10000 && results.stream().anyMatch(o -> o.item.equals(target.item) && o.chance == 10000))
                continue;
            var extras = new ArrayList<RecipeStep.ItemAmount>();
            for (int j = 0; j < results.size(); j++) {
                var extra = results.get(j);
                if (i != j && extra.chance == 10000) extras.add(new RecipeStep.ItemAmount(extra.item, extra.count));
            }
            String id = identity + "->" + i + "=" + target.count + "x" + target.item.canonicalKey();
            steps.add(new RecipeStep(id, RecipeStep.Kind.ENDER_IO, machine.id, 0, -1, 0, false, false,
                    target.chance, 0, i, layout.ticks(null), items, List.of(), false, target.item, target.count, extras)
                    .withEnderIo(layout).withProductsOf(recipe, 0, optional));
        }
        return steps;
    }

    private static List<ItemKey> choices(Object input, ItemStack stack, Function<ItemStack, ItemKey> keys)
            throws ReflectiveOperationException {
        // The spelling of getEquivelentInputs is part of the actual 1.7.10 API.
        var equivalents = (ItemStack[]) call(input, "getEquivelentInputs");
        var valid = input.getClass().getMethod("isInput", ItemStack.class);
        if (equivalents != null && equivalents.length > 0) {
            var alternatives = new LinkedHashSet<ItemKey>();
            for (var choice : equivalents) {
                if (choice == null || !Boolean.TRUE.equals(valid.invoke(input, choice))) continue;
                var key = keys.apply(choice);
                if (key != null && !key.isFluid()) alternatives.add(key);
            }
            return List.copyOf(alternatives);
        }
        var key = keys.apply(stack);
        if (key == null || key.isFluid()) return List.of();
        // Some pack recipes ignore damage even though the example stack has a concrete metadata value.
        if (key.meta != ItemKey.WILDCARD_META && !key.registryId.contains("#")) {
            var probe = stack.copy();
            probe.setItemDamage(stack.getItemDamage() == 0 ? 1 : 0);
            if (probe.getItemDamage() != stack.getItemDamage() && Boolean.TRUE.equals(valid.invoke(input, probe)))
                key = new ItemKey(key.registryId, ItemKey.WILDCARD_META, key.displayName, key.oreTags);
        }
        return List.of(key);
    }

    private static Object call(Object obj, String name) throws ReflectiveOperationException {
        return obj.getClass().getMethod(name).invoke(obj);
    }
}
