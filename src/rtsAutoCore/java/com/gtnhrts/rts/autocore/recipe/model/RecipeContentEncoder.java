package com.gtnhrts.rts.autocore.recipe.model;

import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Deterministic, length-prefixed, UTF-8 canonical encoding used by content/catalog keys. */
public final class RecipeContentEncoder {
    private RecipeContentEncoder() { }

    public static String encode(Recipe recipe) {
        requireShape(recipe);
        StringBuilder out = new StringBuilder("recipe-v1;");
        field(out, "sourceId", str(recipe.sourceId()));
        field(out, "id", str(recipe.id().canonical()));
        field(out, "kind", str(recipe.kind().name()));
        field(out, "machineGroup", str(recipe.machineGroup()));
        field(out, "inputs", list(recipe.inputs(), RecipeContentEncoder::ingredient));
        field(out, "outputs", list(recipe.outputs(), RecipeContentEncoder::output));
        field(out, "conditions", conditions(recipe.conditions()));
        field(out, "fuel", recipe.fuel() == null ? "~" : fuel(recipe.fuel()));
        field(out, "durationTicks", Long.toString(recipe.durationTicks()));
        field(out, "flags", flags(recipe.flags()));
        return out.toString();
    }

    static void requireShape(Recipe recipe) {
        if (recipe == null || recipe.id() == null || recipe.sourceId() == null || recipe.kind() == null
                || recipe.machineGroup() == null || recipe.inputs() == null || recipe.outputs() == null
                || recipe.conditions() == null || recipe.flags() == null) {
            throw new IllegalArgumentException("invalid recipe shape");
        }
        if (recipe.sourceId().isEmpty() || recipe.machineGroup().isEmpty()
                || recipe.inputs().isEmpty() || recipe.outputs().isEmpty()) {
            throw new IllegalArgumentException("invalid recipe shape");
        }
        if (hasNull(recipe.flags())) throw new IllegalArgumentException("null recipe flag");
        for (Ingredient in : recipe.inputs()) requireIngredient(in);
        for (OutputSpec out : recipe.outputs()) requireOutput(out);
        requireConditions(recipe.conditions());
        if (recipe.fuel() != null) requireFuel(recipe.fuel());
    }

    private static void requireIngredient(Ingredient in) {
        if (in == null || in.anyOfItems() == null || in.anyOfFluids() == null || in.use() == null) {
            throw new IllegalArgumentException("invalid ingredient shape");
        }
        if (hasNull(in.anyOfItems()) || hasNull(in.anyOfFluids())
                || (in.anyOfItems().isEmpty() && in.anyOfFluids().isEmpty())) {
            throw new IllegalArgumentException("invalid ingredient alternatives");
        }
    }

    private static void requireOutput(OutputSpec out) {
        if (out == null || (out.item() == null) == (out.fluid() == null) || out.role() == null) {
            throw new IllegalArgumentException("invalid output shape");
        }
    }

    private static void requireConditions(RecipeConditions c) {
        if (c.controllerAnyOf() == null || c.allowedMachineIds() == null
                || hasNull(c.controllerAnyOf()) || hasNull(c.allowedMachineIds())) {
            throw new IllegalArgumentException("invalid conditions shape");
        }
    }

    private static void requireFuel(FuelSpec f) {
        if (f.anyOfItems() == null || f.anyOfFluids() == null
                || hasNull(f.anyOfItems()) || hasNull(f.anyOfFluids())
                || (f.anyOfItems().isEmpty() && f.anyOfFluids().isEmpty())) {
            throw new IllegalArgumentException("invalid fuel shape");
        }
    }

    private static String ingredient(Ingredient in) {
        StringBuilder out = new StringBuilder("in(");
        out.append("items=").append(items(in.anyOfItems())).append(";");
        out.append("fluids=").append(fluids(in.anyOfFluids())).append(";");
        out.append("count=").append(in.count()).append(";");
        out.append("use=").append(str(in.use().name())).append(";");
        out.append("consumeChanceBp=").append(in.consumeChanceBp()).append(";");
        out.append("batchQuantum=").append(in.batchQuantum()).append(";");
        out.append("toolUsesPerBatch=").append(in.toolUsesPerBatch()).append(")");
        return out.toString();
    }

    private static String output(OutputSpec output) {
        StringBuilder out = new StringBuilder("out(");
        out.append("item=").append(key(output.item())).append(";");
        out.append("fluid=").append(key(output.fluid())).append(";");
        out.append("count=").append(output.count()).append(";");
        out.append("chanceBp=").append(output.chanceBp()).append(";");
        out.append("role=").append(str(output.role().name())).append(")");
        return out.toString();
    }

    private static String conditions(RecipeConditions c) {
        StringBuilder out = new StringBuilder("cond(");
        out.append("minTier=").append(c.minTier()).append(";");
        out.append("requiredHeatK=").append(c.requiredHeatK()).append(";");
        out.append("cleanroom=").append(c.cleanroom() ? "1" : "0").append(";");
        out.append("requiredCircuit=").append(c.requiredCircuit()).append(";");
        out.append("controllerAnyOf=").append(items(c.controllerAnyOf())).append(";");
        out.append("allowedMachineIds=").append(strings(c.allowedMachineIds())).append(";");
        out.append("formed=").append(c.requireFormedStructure() ? "1" : "0").append(";");
        out.append("maintenance=").append(c.requireMaintenance() ? "1" : "0").append(")");
        return out.toString();
    }

    private static String fuel(FuelSpec f) {
        StringBuilder out = new StringBuilder("fuel(");
        out.append("items=").append(items(f.anyOfItems())).append(";");
        out.append("fluids=").append(fluids(f.anyOfFluids())).append(";");
        out.append("minUnits=").append(f.minUnitsPerBatch()).append(";");
        out.append("burnTicks=").append(f.burnTicksPerUnit()).append(";");
        out.append("residual=").append(f.residualAllowed() ? "1" : "0").append(")");
        return out.toString();
    }

    private static String items(List<ItemKey> source) {
        LinkedHashSet<String> canonical = new LinkedHashSet<>();
        java.util.Map<String, ItemKey> byCanonical = new java.util.HashMap<>();
        for (ItemKey key : source) {
            if (key == null) throw new IllegalArgumentException("null item key");
            canonical.add(key.canonical());
            byCanonical.put(key.canonical(), key);
        }
        List<String> sorted = new ArrayList<>(canonical);
        Collections.sort(sorted);
        StringBuilder out = new StringBuilder("I").append(sorted.size()).append("[");
        for (String c : sorted) out.append(key(byCanonical.get(c)));
        out.append("]");
        return out.toString();
    }

    private static String fluids(List<FluidKey> source) {
        LinkedHashSet<String> canonical = new LinkedHashSet<>();
        java.util.Map<String, FluidKey> byCanonical = new java.util.HashMap<>();
        for (FluidKey key : source) {
            if (key == null) throw new IllegalArgumentException("null fluid key");
            canonical.add(key.canonical());
            byCanonical.put(key.canonical(), key);
        }
        List<String> sorted = new ArrayList<>(canonical);
        Collections.sort(sorted);
        StringBuilder out = new StringBuilder("F").append(sorted.size()).append("[");
        for (String c : sorted) out.append(key(byCanonical.get(c)));
        out.append("]");
        return out.toString();
    }

    private static String strings(Set<String> source) {
        List<String> sorted = new ArrayList<>(); // RecipeConditions uses Set; classifier order is not semantic.
        for (String value : source) {
            if (value == null) throw new IllegalArgumentException("null machine id");
            sorted.add(value);
        }
        Collections.sort(sorted);
        List<String> unique = new ArrayList<>();
        for (String value : sorted) if (unique.isEmpty() || !unique.get(unique.size() - 1).equals(value)) unique.add(value);
        StringBuilder out = new StringBuilder("S").append(unique.size()).append("[");
        for (String value : unique) out.append(str(value));
        out.append("]");
        return out.toString();
    }

    private static String flags(Set<RecipeFlag> source) {
        List<String> names = new ArrayList<>();
        for (RecipeFlag flag : source) {
            if (flag == null) throw new IllegalArgumentException("null flag");
            names.add(flag.name());
        }
        Collections.sort(names);
        StringBuilder out = new StringBuilder("S").append(names.size()).append("[");
        for (String name : names) out.append(str(name));
        out.append("]");
        return out.toString();
    }

    private static <T> String list(List<T> source, java.util.function.Function<T, String> encoder) {
        StringBuilder out = new StringBuilder("L").append(source.size()).append("[");
        for (T element : source) out.append(str(encoder.apply(element)));
        out.append("]");
        return out.toString();
    }

    private static String key(ItemKey key) {
        return key == null ? "~" : str(key.canonical());
    }

    private static String key(FluidKey key) {
        return key == null ? "~" : str(key.canonical());
    }

    private static void field(StringBuilder out, String name, String encoded) {
        out.append(name).append('=').append(encoded).append(';');
    }

    private static String str(String value) {
        if (value == null) return "~";
        return value.getBytes(StandardCharsets.UTF_8).length + ":" + value + ";";
    }

    private static boolean hasNull(Iterable<?> values) {
        if (values == null) return true;
        for (Object value : values) if (value == null) return true;
        return false;
    }
}
