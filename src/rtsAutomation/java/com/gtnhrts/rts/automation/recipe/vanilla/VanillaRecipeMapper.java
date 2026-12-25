package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.recipe.model.RecipeCatalogBuilder;
import com.gtnhrts.rts.autocore.recipe.model.RecipeModelDiagnostics;
import com.gtnhrts.rts.autocore.recipe.model.RecipeModelResult;
import com.gtnhrts.rts.autocore.recipe.model.RecipeStableKeys;
import java.util.*;

/** Pure read-only mapper from raw recorded recipes to P050-normalized recipes and layouts. */
public final class VanillaRecipeMapper {
    private static final Set<String> IC2_MACHINES = Set.of("macerator", "compressor", "extractor",
            "ore_washer", "centrifuge", "metal_former", "block_cutter");
    private static final RecipeConditions CRAFTING_CONDITIONS = new RecipeConditions(
            0, 0, false, -1, List.of(), Set.of(), false, false);
    private VanillaRecipeMapper() { }

    public static VanillaRecipeReadResult map(RecipeReadContext ctx, VanillaRecipeSnapshot snapshot) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(snapshot, "snapshot");
        Issues issues = new Issues();
        for (VanillaScanIssue issue : snapshot.issues()) issues.add(issue);
        List<Mapped> mapped = new ArrayList<>();
        mapCrafting(ctx, snapshot, mapped, issues);
        mapCustom(ctx, snapshot, mapped, issues);
        mapFurnace(ctx, snapshot, mapped, issues);
        boolean ic2Unavailable = false;
        for (VanillaScanIssue issue : snapshot.issues()) {
            if ("ic2".equals(issue.args().get("provider"))
                    && issue.messageKey().endsWith(".provider_unavailable")) {
                ic2Unavailable = true;
                break;
            }
        }
        if (!ic2Unavailable) mapIc2(ctx, snapshot, mapped, issues);
        mapped.sort(Comparator.comparing(m -> m.recipe.id().canonical()));
        int received = mapped.size();
        if (mapped.size() > ctx.limits().maxRecipes()) {
            mapped = new ArrayList<>(mapped.subList(0, ctx.limits().maxRecipes()));
            issues.add(VanillaRecipeDiagnostics.issue(PlanSeverity.ERROR, "limit_exceeded", "vanilla",
                    Map.of("count", received, "limit", ctx.limits().maxRecipes())));
        }
        RecipeCatalogBuilder builder = new RecipeCatalogBuilder(ctx.catalogId(), ctx.revision(), ctx.modelLimits());
        for (Mapped entry : mapped) builder.add(entry.recipe);
        RecipeCatalog built = builder.build();
        Set<RecipeId> finalIds = new LinkedHashSet<>();
        for (Recipe recipe : built.recipes()) finalIds.add(recipe.id());
        List<CraftingGridLayout> layouts = new ArrayList<>();
        for (Mapped entry : mapped) {
            if (entry.layout != null && finalIds.contains(entry.recipe.id())) layouts.add(entry.layout);
        }
        List<PlanDiagnostic> allDiagnostics = new ArrayList<>(built.diagnostics());
        allDiagnostics.addAll(issues.toDiagnostics());
        allDiagnostics = RecipeModelDiagnostics.sorted(allDiagnostics);
        int maxIssues = ctx.limits().maxIssues();
        if (allDiagnostics.size() > maxIssues) {
            List<PlanDiagnostic> limited = new ArrayList<>(allDiagnostics.subList(0, Math.max(0, maxIssues - 1)));
            limited.add(VanillaRecipeDiagnostics.diagnostic(VanillaRecipeDiagnostics.INVALID, PlanSeverity.ERROR,
                    "limit_exceeded", "vanilla", Map.of("count", allDiagnostics.size(), "limit", maxIssues)));
            allDiagnostics = RecipeModelDiagnostics.sorted(limited);
        }
        RecipeCatalog catalog = new RecipeCatalog(built.catalogId(), built.revision(), built.recipes(), allDiagnostics);
        return new VanillaRecipeReadResult(catalog, new CraftingGridLayoutIndex(layouts));
    }

    private static void mapCrafting(RecipeReadContext ctx, VanillaRecipeSnapshot snapshot,
            List<Mapped> mapped, Issues issues) {
        for (RawCraftingEntry raw : snapshot.crafting()) {
            Mapped out = mapGrid(raw.shape(), raw.width(), raw.height(), raw.slots(), raw.output(),
                    raw.outputCount(), VanillaRecipeDiagnostics.VANILLA_CRAFTING,
                    "vanilla:crafting/shaped/", "vanilla:crafting/shapeless/", true, issues);
            if (out != null) mapped.add(out);
        }
    }

    private static void mapCustom(RecipeReadContext ctx, VanillaRecipeSnapshot snapshot,
            List<Mapped> mapped, Issues issues) {
        for (RawCustomEntry raw : snapshot.custom()) {
            String base = "custom_workbench:" + raw.ownerId() + "/";
            Mapped out = mapGrid(raw.shape(), raw.width(), raw.height(), raw.slots(), raw.output(),
                    raw.outputCount(), VanillaRecipeDiagnostics.CUSTOM_WORKBENCH, base, base, false, issues);
            if (out != null) mapped.add(out);
        }
    }

    private static Mapped mapGrid(RawCraftingEntry.Shape shape, int width, int height,
            List<List<ItemKey>> slots, ItemKey output, int outputCount, String sourceId,
            String shapedPrefix, String shapelessPrefix, boolean includeShapeDims, Issues issues) {
        List<Ingredient> inputs = new ArrayList<>();
        List<Integer> slotToInput = new ArrayList<>();
        if (shape == RawCraftingEntry.Shape.SHAPED) {
            boolean occupied = false;
            for (int i = 0; i < slots.size(); i++) {
                List<ItemKey> alternatives = normalizedAlternatives(slots.get(i));
                if (alternatives.isEmpty()) {
                    slotToInput.add(-1);
                    continue;
                }
                occupied = true;
                slotToInput.add(inputs.size());
                inputs.add(new Ingredient(alternatives, List.of(), 1, IngredientUse.CONSUME, 10_000, 1, 0));
            }
            if (!occupied) {
                issues.add(VanillaRecipeDiagnostics.issue(PlanSeverity.WARN, "invalid_grid", sourceId,
                        Map.of("sample", width + "x" + height)));
                return null;
            }
            String shapedBase = shapedPrefix + (includeShapeDims ? width + "x" + height + "/" : "");
            String placeholder = shapedBase + "_";
            Recipe base = new Recipe(RecipeId.parse(placeholder), sourceId, RecipeKind.CRAFTING,
                    "crafting.table", inputs, List.of(primary(output, outputCount)), CRAFTING_CONDITIONS,
                    null, 0, Set.of());
            String hex = RecipeStableKeys.contentKey(base).substring(0, 16);
            RecipeId id = RecipeId.parse(shapedBase + hex);
            Recipe recipe = new Recipe(id, sourceId, RecipeKind.CRAFTING, "crafting.table", inputs,
                    List.of(primary(output, outputCount)), CRAFTING_CONDITIONS, null, 0, Set.of());
            return new Mapped(recipe, new CraftingGridLayout(id, width, height, slotToInput));
        }
        if (slots.isEmpty()) {
            issues.add(VanillaRecipeDiagnostics.issue(PlanSeverity.WARN, "invalid_grid", sourceId,
                    Map.of("sample", "shapeless-empty")));
            return null;
        }
        for (List<ItemKey> slot : slots) {
            List<ItemKey> alternatives = normalizedAlternatives(slot);
            if (alternatives.isEmpty()) {
                issues.add(VanillaRecipeDiagnostics.issue(PlanSeverity.WARN, "unreadable_input", sourceId,
                        Map.of("sample", "shapeless-slot")));
                return null;
            }
            inputs.add(new Ingredient(alternatives, List.of(), 1, IngredientUse.CONSUME, 10_000, 1, 0));
        }
        String placeholder = shapelessPrefix + "_";
        Recipe base = new Recipe(RecipeId.parse(placeholder), sourceId, RecipeKind.CRAFTING,
                "crafting.table", inputs, List.of(primary(output, outputCount)), CRAFTING_CONDITIONS,
                null, 0, Set.of());
        String hex = RecipeStableKeys.contentKey(base).substring(0, 16);
        RecipeId id = RecipeId.parse(shapelessPrefix + hex);
        Recipe recipe = new Recipe(id, sourceId, RecipeKind.CRAFTING, "crafting.table", inputs,
                List.of(primary(output, outputCount)), CRAFTING_CONDITIONS, null, 0, Set.of());
        return new Mapped(recipe, null);
    }

    private static void mapFurnace(RecipeReadContext ctx, VanillaRecipeSnapshot snapshot,
            List<Mapped> mapped, Issues issues) {
        if (snapshot.furnace().isEmpty()) return;
        Map<String, FuelCandidate> unique = new LinkedHashMap<>();
        for (FuelCandidate fuel : snapshot.furnaceFuels()) {
            FuelCandidate existing = unique.get(fuel.fuel().canonical());
            if (existing == null || fuel.burnTicks() > existing.burnTicks()) unique.put(fuel.fuel().canonical(), fuel);
        }
        List<FuelCandidate> sorted = new ArrayList<>(unique.values());
        sorted.sort(Comparator.comparing(f -> f.fuel().canonical()));
        if (sorted.size() > ctx.limits().maxFuelCandidates()) {
            int received = sorted.size();
            sorted = new ArrayList<>(sorted.subList(0, ctx.limits().maxFuelCandidates()));
            issues.add(VanillaRecipeDiagnostics.issue(PlanSeverity.WARN, "fuel_truncated",
                    VanillaRecipeDiagnostics.VANILLA_FURNACE,
                    Map.of("count", received, "limit", ctx.limits().maxFuelCandidates())));
        }
        List<FuelCandidate> qualified = new ArrayList<>();
        for (FuelCandidate fuel : sorted) if (fuel.burnTicks() >= 200) qualified.add(fuel);
        if (qualified.isEmpty()) {
            issues.add(VanillaRecipeDiagnostics.issue(PlanSeverity.WARN, "fuel_unavailable",
                    VanillaRecipeDiagnostics.VANILLA_FURNACE, Map.of("count", 1)));
            return;
        }
        int minBurn = Integer.MAX_VALUE;
        List<ItemKey> fuelItems = new ArrayList<>();
        for (FuelCandidate fuel : qualified) {
            minBurn = Math.min(minBurn, fuel.burnTicks());
            fuelItems.add(fuel.fuel());
        }
        FuelSpec fuelSpec = new FuelSpec(fuelItems, List.of(), 1, minBurn, false);
        RecipeConditions conditions = new RecipeConditions(0, 0, false, -1, List.of(),
                Set.of("vanilla.furnace"), false, false);
        for (RawFurnaceEntry raw : snapshot.furnace()) {
            Ingredient input = new Ingredient(List.of(raw.input()), List.of(), 1, IngredientUse.CONSUME,
                    10_000, 1, 0);
            OutputSpec output = primary(raw.output(), raw.outputCount());
            String placeholder = "vanilla:furnace/smelting/_";
            Recipe base = new Recipe(RecipeId.parse(placeholder), VanillaRecipeDiagnostics.VANILLA_FURNACE,
                    RecipeKind.SMELTING, "vanilla.furnace", List.of(input), List.of(output), conditions,
                    fuelSpec, 200, Set.of());
            String hex = RecipeStableKeys.contentKey(base).substring(0, 16);
            RecipeId id = RecipeId.parse("vanilla:furnace/smelting/" + hex);
            Recipe recipe = new Recipe(id, VanillaRecipeDiagnostics.VANILLA_FURNACE, RecipeKind.SMELTING,
                    "vanilla.furnace", List.of(input), List.of(output), conditions, fuelSpec, 200, Set.of());
            mapped.add(new Mapped(recipe, null));
        }
    }

    private static void mapIc2(RecipeReadContext ctx, VanillaRecipeSnapshot snapshot,
            List<Mapped> mapped, Issues issues) {
        for (RawIc2Entry raw : snapshot.ic2()) {
            if (!IC2_MACHINES.contains(raw.machineId())) {
                issues.add(VanillaRecipeDiagnostics.issue(PlanSeverity.INFO, "provider_unavailable",
                        VanillaRecipeDiagnostics.IC2, Map.of("sample", raw.machineId())));
                continue;
            }
            List<ItemKey> alternatives = normalizedAlternatives(raw.inputAlternatives());
            if (alternatives.isEmpty() || raw.inputCount() <= 0) {
                issues.add(VanillaRecipeDiagnostics.issue(PlanSeverity.WARN, "unreadable_input",
                        VanillaRecipeDiagnostics.IC2, Map.of("sample", raw.machineId())));
                continue;
            }
            if (raw.outputs().isEmpty()) {
                issues.add(VanillaRecipeDiagnostics.issue(PlanSeverity.WARN, "empty_output",
                        VanillaRecipeDiagnostics.IC2, Map.of("sample", raw.machineId())));
                continue;
            }
            if (raw.durationTicks() <= 0) {
                issues.add(VanillaRecipeDiagnostics.issue(PlanSeverity.WARN, "missing_duration",
                        VanillaRecipeDiagnostics.IC2, Map.of("sample", raw.machineId())));
                continue;
            }
            int primaryIndex = -1;
            for (int i = 0; i < raw.outputs().size(); i++) {
                if (raw.outputs().get(i).chanceBp() == 10_000) { primaryIndex = i; break; }
            }
            if (primaryIndex < 0) primaryIndex = 0;
            List<OutputSpec> outputs = new ArrayList<>();
            for (int i = 0; i < raw.outputs().size(); i++) {
                RawIc2Output out = raw.outputs().get(i);
                outputs.add(new OutputSpec(out.item(), null, out.count(), out.chanceBp(),
                        i == primaryIndex ? OutputRole.PRIMARY : OutputRole.EXTRA));
            }
            Ingredient input = new Ingredient(alternatives, List.of(), raw.inputCount(),
                    IngredientUse.CONSUME, 10_000, 0, 0);
            RecipeConditions conditions = new RecipeConditions(1, 0, false, -1, List.of(),
                    Set.of("ic2." + raw.machineId()), false, false);
            String placeholder = "ic2:" + raw.machineId() + "/_";
            Recipe base = new Recipe(RecipeId.parse(placeholder), VanillaRecipeDiagnostics.IC2,
                    RecipeKind.MACHINE, "ic2." + raw.machineId(), List.of(input), outputs, conditions,
                    null, raw.durationTicks(), Set.of());
            String hex = RecipeStableKeys.contentKey(base).substring(0, 16);
            RecipeId id = RecipeId.parse("ic2:" + raw.machineId() + "/" + hex);
            Recipe recipe = new Recipe(id, VanillaRecipeDiagnostics.IC2, RecipeKind.MACHINE,
                    "ic2." + raw.machineId(), List.of(input), outputs, conditions, null,
                    raw.durationTicks(), Set.of());
            mapped.add(new Mapped(recipe, null));
        }
    }

    private static List<ItemKey> normalizedAlternatives(List<ItemKey> source) {
        if (source == null || source.isEmpty()) return List.of();
        Map<String, ItemKey> unique = new LinkedHashMap<>();
        for (ItemKey key : source) {
            if (key == null) return List.of();
            unique.put(key.canonical(), key);
        }
        List<String> canonical = new ArrayList<>(unique.keySet());
        Collections.sort(canonical);
        List<ItemKey> out = new ArrayList<>();
        for (String key : canonical) out.add(unique.get(key));
        return List.copyOf(out);
    }

    private static OutputSpec primary(ItemKey item, int count) {
        return new OutputSpec(item, null, count, 10_000, OutputRole.PRIMARY);
    }

    private record Mapped(Recipe recipe, CraftingGridLayout layout) { }

    private static final class Issues {
        private final Map<String, Agg> groups = new LinkedHashMap<>();

        void add(VanillaScanIssue issue) {
            Object providerObj = issue.args().get("provider");
            String provider = providerObj instanceof String s ? s : "vanilla";
            String key = provider + "\u0000" + issue.messageKey();
            Agg agg = groups.get(key);
            if (agg == null) {
                agg = new Agg(provider, issue.messageKey(), issue.severity());
                groups.put(key, agg);
            } else if (issue.severity().ordinal() > agg.severity.ordinal()) {
                agg.severity = issue.severity();
            }
            Object count = issue.args().get("count");
            agg.count += count instanceof Integer i ? i : 1;
            Object sample = issue.args().get("sample");
            if (sample instanceof String s && !s.isEmpty()) agg.samples.add(s);
            Object limit = issue.args().get("limit");
            if (limit instanceof Integer i) agg.limit = i;
        }

        void add(PlanSeverity severity, String reason, String provider, Map<String, Object> args) {
            add(VanillaRecipeDiagnostics.issue(severity, reason, provider, args));
        }

        List<PlanDiagnostic> toDiagnostics() {
            List<PlanDiagnostic> out = new ArrayList<>();
            List<Agg> sorted = new ArrayList<>(groups.values());
            sorted.sort(Comparator.comparing((Agg a) -> a.provider).thenComparing(a -> a.messageKey));
            for (Agg agg : sorted) {
                Map<String, Object> args = new LinkedHashMap<>();
                args.put("count", agg.count);
                if (agg.limit != null) args.put("limit", agg.limit);
                if (!agg.samples.isEmpty()) {
                    List<String> samples = new ArrayList<>(agg.samples);
                    Collections.sort(samples);
                    List<String> top = samples.subList(0, Math.min(3, samples.size()));
                    args.put("sample", String.join(",", top));
                }
                out.add(new PlanDiagnostic(VanillaRecipeDiagnostics.INVALID, agg.severity,
                        agg.messageKey, args, -1, agg.provider));
            }
            return out;
        }

        private static final class Agg {
            final String provider;
            final String messageKey;
            PlanSeverity severity;
            int count;
            Integer limit;
            final Set<String> samples = new TreeSet<>();
            Agg(String provider, String messageKey, PlanSeverity severity) {
                this.provider = provider;
                this.messageKey = messageKey;
                this.severity = severity;
            }
        }
    }
}
