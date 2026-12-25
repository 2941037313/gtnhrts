package com.gtnhrts.rts.automation.recipe.gt;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.recipe.model.RecipeCatalogBuilder;
import com.gtnhrts.rts.autocore.recipe.model.RecipeModelDiagnostics;
import com.gtnhrts.rts.autocore.recipe.model.RecipeStableKeys;
import java.util.*;

/** Pure deterministic mapper from GT raw snapshots to P050 recipes, groups and machine layouts. */
public final class GtRecipeMapper {
    private static final String SOURCE_ID = "gt.recipe";
    private GtRecipeMapper() { }

    public static String mapKeyOf(String registeredName) {
        if (registeredName == null || registeredName.isBlank()) {
            throw new IllegalArgumentException("registeredName required");
        }
        String value = registeredName.trim();
        for (String prefix : List.of("gt.recipe.", "bw.recipe.", "gtnhlanth.recipe.")) {
            if (value.startsWith(prefix)) { value = value.substring(prefix.length()); break; }
        }
        value = value.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder();
        boolean previousUnderscore = false;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            boolean allowed = (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9');
            if (allowed) {
                out.append(ch);
                previousUnderscore = false;
            } else if (!previousUnderscore) {
                out.append('_');
                previousUnderscore = true;
            }
        }
        String result = out.toString();
        return result.isEmpty() || result.equals("_") ? "_" : result;
    }

    public static GtRecipeReadResult map(GtReadContext ctx, GtRecipeSnapshot snapshot) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(snapshot, "snapshot");
        Issues issues = new Issues();
        for (GtScanIssue issue : snapshot.issues()) issues.add(issue);
        boolean globalUnavailable = !snapshot.circuitTable().available();
        boolean apiIncompatible = false;
        for (GtScanIssue issue : snapshot.issues()) {
            if (issue.messageKey().endsWith(".gt_api_incompatible")) apiIncompatible = true;
        }
        if (globalUnavailable) {
            boolean already = false;
            for (GtScanIssue issue : snapshot.issues()) {
                if (issue.messageKey().endsWith(".circuit_table_unavailable")) already = true;
            }
            if (!already) {
                issues.add(GtRecipeDiagnostics.issue(PlanSeverity.ERROR, "circuit_table_unavailable",
                        "gt.recipe", Map.of("sample", "circuitTable")));
            }
        }
        if (apiIncompatible) {
            return finish(ctx, snapshot, issues, List.of());
        }
        if (globalUnavailable) {
            return finish(ctx, snapshot, issues, List.of());
        }
        TreeMap<String, List<GtMapScan>> grouped = new TreeMap<>();
        for (GtMapScan scan : snapshot.maps()) {
            grouped.computeIfAbsent(mapKeyOf(scan.registeredName()), k -> new ArrayList<>()).add(scan);
        }
        TreeMap<String, GtMapScan> unique = new TreeMap<>();
        for (Map.Entry<String, List<GtMapScan>> entry : grouped.entrySet()) {
            if (entry.getValue().size() > 1) {
                for (GtMapScan scan : entry.getValue()) {
                    issues.add(GtRecipeDiagnostics.issue(PlanSeverity.ERROR, "map_key_collision",
                            entry.getKey(), Map.of("sample", scan.registeredName())));
                }
            } else {
                unique.put(entry.getKey(), entry.getValue().get(0));
            }
        }
        List<Map.Entry<String, GtMapScan>> entries = new ArrayList<>(unique.entrySet());
        int maxMaps = ctx.limits().maxMaps();
        if (entries.size() > maxMaps) {
            String firstOmitted = entries.get(maxMaps).getKey();
            issues.add(GtRecipeDiagnostics.issue(PlanSeverity.ERROR, "limit_exceeded", firstOmitted,
                    Map.of("count", entries.size(), "limit", maxMaps, "sample", firstOmitted)));
            entries = new ArrayList<>(entries.subList(0, maxMaps));
        }
        List<Mapped> published = new ArrayList<>();
        int total = 0;
        for (Map.Entry<String, GtMapScan> entry : entries) {
            String mapKey = entry.getKey();
            GtMapPolicy.Action action = GtMapPolicy.action(mapKey);
            if (action == GtMapPolicy.Action.SKIP || action == GtMapPolicy.Action.EXCLUDED_TO_OTHER) continue;
            List<Mapped> local = new ArrayList<>();
            for (GtRawRecipe raw : entry.getValue().recipes()) {
                Mapped mapped = mapRecipe(ctx, snapshot.circuitTable(), mapKey, action, raw, issues);
                if (mapped != null) local.add(mapped);
            }
            if (local.size() > ctx.limits().maxRecipesPerMap()) {
                issues.add(GtRecipeDiagnostics.issue(PlanSeverity.ERROR, "limit_exceeded", mapKey,
                        Map.of("count", local.size(), "limit", ctx.limits().maxRecipesPerMap(),
                                "sample", mapKey)));
                continue;
            }
            if (total + local.size() > ctx.limits().maxRecipesTotal()) {
                issues.add(GtRecipeDiagnostics.issue(PlanSeverity.ERROR, "limit_exceeded", mapKey,
                        Map.of("count", total + local.size(), "limit", ctx.limits().maxRecipesTotal(),
                                "sample", mapKey)));
                break;
            }
            total += local.size();
            published.addAll(local);
        }
        return finish(ctx, snapshot, issues, published);
    }

    private static GtRecipeReadResult finish(GtReadContext ctx, GtRecipeSnapshot snapshot, Issues issues,
            List<Mapped> published) {
        List<Mapped> sorted = new ArrayList<>(published);
        sorted.sort(Comparator.comparing(m -> m.recipe.id().canonical()));
        RecipeCatalogBuilder builder = new RecipeCatalogBuilder(ctx.catalogId(), ctx.revision(), ctx.modelLimits());
        for (Mapped item : sorted) builder.add(item.recipe);
        RecipeCatalog built = builder.build();
        Map<String, Recipe> finalById = new LinkedHashMap<>();
        LinkedHashSet<String> finalGroups = new LinkedHashSet<>();
        for (Recipe recipe : built.recipes()) {
            finalById.put(recipe.id().canonical(), recipe);
            finalGroups.add(recipe.machineGroup());
        }
        Map<String, GtRecipeLayout> layouts = new LinkedHashMap<>();
        for (Mapped item : sorted) {
            String id = item.recipe.id().canonical();
            if (item.layout != null && finalById.containsKey(id)) layouts.putIfAbsent(id, item.layout);
        }
        List<GtScanIssue> finalIssues = issues.cappedIssues(ctx.limits().maxIssues());
        List<PlanDiagnostic> diagnostics = new ArrayList<>(built.diagnostics());
        diagnostics.addAll(issues.toDiagnostics(finalIssues));
        diagnostics = RecipeModelDiagnostics.sorted(diagnostics);
        if (diagnostics.size() > ctx.limits().maxIssues()) {
            List<PlanDiagnostic> limited = new ArrayList<>(diagnostics.subList(0, Math.max(0, ctx.limits().maxIssues() - 1)));
            limited.add(GtRecipeDiagnostics.diagnostic(GtRecipeDiagnostics.INVALID, PlanSeverity.ERROR,
                    "limit_exceeded", "gt.recipe", Map.of("count", diagnostics.size(),
                            "limit", ctx.limits().maxIssues())));
            diagnostics = RecipeModelDiagnostics.sorted(limited);
        }
        RecipeCatalog catalog = new RecipeCatalog(built.catalogId(), built.revision(), built.recipes(), diagnostics);
        return new GtRecipeReadResult(catalog, List.copyOf(finalGroups),
                new GtRecipeLayoutIndex(new ArrayList<>(layouts.values())), finalIssues);
    }

    private static Mapped mapRecipe(GtReadContext ctx, GtCircuitTable circuits, String mapKey,
            GtMapPolicy.Action action, GtRawRecipe raw, Issues issues) {
        String sample = raw.recipeKey();
        if (!raw.enabled() || raw.hidden()) {
            issues.add(GtRecipeDiagnostics.issue(PlanSeverity.WARN, "disabled_or_hidden", mapKey,
                    Map.of("sample", sample)));
            return null;
        }
        if (raw.nbtSensitive()) {
            issues.add(GtRecipeDiagnostics.issue(PlanSeverity.WARN, "unreadable_nbt", mapKey,
                    Map.of("sample", sample)));
            return null;
        }
        if (raw.fakeRecipe() && action != GtMapPolicy.Action.FAKE_ALLOWED) {
            issues.add(GtRecipeDiagnostics.issue(PlanSeverity.WARN, "fake_recipe", mapKey,
                    Map.of("sample", sample)));
            return null;
        }
        boolean passiveCandidate = raw.fakeRecipe() && action == GtMapPolicy.Action.FAKE_ALLOWED;
        GtMachineGroupTable.Entry entry = GtMachineGroupTable.find(mapKey).orElse(null);
        int heatK = 0;
        if (raw.specialValue() != 0L) {
            if (entry == null || entry.specialValueRule() != GtMachineGroupTable.SpecialValueRule.HEAT_K
                    || raw.specialValue() < 0L || raw.specialValue() > Integer.MAX_VALUE) {
                issues.add(GtRecipeDiagnostics.issue(PlanSeverity.WARN, "special_value_unverified", mapKey,
                        Map.of("sample", sample)));
                return null;
            }
            heatK = (int) raw.specialValue();
        }
        if (entry != null && entry.fuelMode() != GtMachineGroupTable.FuelMode.ELECTRIC) {
            issues.add(GtRecipeDiagnostics.issue(PlanSeverity.WARN, "fuel_unverified", mapKey,
                    Map.of("sample", sample)));
            return null;
        }
        List<Ingredient> ingredients = new ArrayList<>();
        List<ItemKey> controllerSlot = new ArrayList<>();
        if (!raw.inputChances().isEmpty() && raw.inputChances().size() != raw.itemInputs().size()) {
            return mismatch(issues, mapKey, sample, "chance_mismatch");
        }
        if (!raw.fluidInputChances().isEmpty() && raw.fluidInputChances().size() != raw.fluidInputs().size()) {
            return mismatch(issues, mapKey, sample, "chance_mismatch");
        }
        if (!raw.altFluidInputs().isEmpty() && raw.altFluidInputs().size() != raw.fluidInputs().size()) {
            return mismatch(issues, mapKey, sample, "unreadable_input");
        }
        int circuitConfig = 0;
        for (int i = 0; i < raw.itemInputs().size(); i++) {
            GtRawItemStack stack = raw.itemInputs().get(i);
            ItemKey key = stack.item();
            if (key.meta() == 32767) return invalid(issues, mapKey, sample, "unreadable_input");
            OptionalInt config = circuits.configOf(key);
            if (config.isPresent()) {
                int c = config.getAsInt();
                if (c <= 0 || c > ctx.limits().maxCircuitConfig()) {
                    return invalid(issues, mapKey, sample, "unknown_circuit");
                }
                if (circuitConfig != 0 && circuitConfig != c) {
                    return invalid(issues, mapKey, sample, "multiple_circuits");
                }
                circuitConfig = c;
                ingredients.add(new Ingredient(List.of(key), List.of(), 0, IngredientUse.CIRCUIT, 0, 0, 0));
                continue;
            }
            if (stack.stackSize() <= 0) return invalid(issues, mapKey, sample, "unreadable_input");
            int chance;
            try {
                chance = GtChanceCodec.decode(chanceAt(raw.inputChances(), i));
            } catch (IllegalArgumentException bad) {
                return invalid(issues, mapKey, sample, "invalid_chance");
            }
            ingredients.add(new Ingredient(List.of(key), List.of(), stack.stackSize(),
                    IngredientUse.CONSUME, chance, 0, 0));
        }
        for (int i = 0; i < raw.fluidInputs().size(); i++) {
            GtRawFluidStack base = raw.fluidInputs().get(i);
            if (base.amountMb() <= 0) return invalid(issues, mapKey, sample, "unreadable_input");
            LinkedHashMap<String, FluidKey> uniqueFluids = new LinkedHashMap<>();
            uniqueFluids.put(base.fluid().canonical(), base.fluid());
            if (!raw.altFluidInputs().isEmpty()) {
                for (GtRawFluidStack alt : raw.altFluidInputs().get(i)) {
                    uniqueFluids.put(alt.fluid().canonical(), alt.fluid());
                }
            }
            if (uniqueFluids.size() > ctx.limits().maxSpecialAlternatives()) {
                return invalid(issues, mapKey, sample, "unreadable_input");
            }
            List<String> canon = new ArrayList<>(uniqueFluids.keySet());
            Collections.sort(canon);
            List<FluidKey> fluids = new ArrayList<>();
            for (String c : canon) fluids.add(uniqueFluids.get(c));
            int chance;
            try {
                chance = GtChanceCodec.decode(chanceAt(raw.fluidInputChances(), i));
            } catch (IllegalArgumentException bad) {
                return invalid(issues, mapKey, sample, "invalid_chance");
            }
            ingredients.add(new Ingredient(List.of(), fluids, base.amountMb(), IngredientUse.CONSUME,
                    chance, 0, 0));
        }
        if (!raw.specialItems().isEmpty()) {
            if (entry == null || entry.specialSlot() == GtSpecialSlotRule.NONE) {
                issues.add(GtRecipeDiagnostics.issue(PlanSeverity.WARN, "special_slot_unverified", mapKey,
                        Map.of("sample", sample)));
                return null;
            }
            for (GtRawSpecialSlot slot : raw.specialItems()) {
                List<ItemKey> alternatives = sortedItems(slot.alternatives());
                if (alternatives.isEmpty() || alternatives.size() > ctx.limits().maxSpecialAlternatives()) {
                    issues.add(GtRecipeDiagnostics.issue(PlanSeverity.WARN, "unreadable_input", mapKey,
                            Map.of("sample", sample)));
                    return null;
                }
                switch (entry.specialSlot()) {
                    case CATALYST_ALTERNATIVES -> ingredients.add(new Ingredient(alternatives, List.of(), 0,
                            IngredientUse.CATALYST, 0, 0, 0));
                    case TOOL_USE -> ingredients.add(new Ingredient(alternatives, List.of(), 0,
                            IngredientUse.TOOL, 0, 0, Math.max(1, entry.toolUses())));
                    case CONTROLLER_SLOT -> {
                        for (ItemKey key : alternatives) if (!controllerSlot.contains(key)) controllerSlot.add(key);
                    }
                    default -> { }
                }
            }
            if (entry.specialSlot() == GtSpecialSlotRule.CONTROLLER_SLOT) {
                if (controllerSlot.isEmpty() || controllerSlot.size() > ctx.limits().maxSpecialAlternatives()) {
                    issues.add(GtRecipeDiagnostics.issue(PlanSeverity.WARN, "unreadable_input", mapKey,
                            Map.of("sample", sample)));
                    return null;
                }
                controllerSlot.sort(Comparator.comparing(ItemKey::canonical));
            }
        }
        if (passiveCandidate && raw.itemInputs().isEmpty() && raw.fluidInputs().isEmpty()
                && raw.specialItems().isEmpty()) {
            return invalid(issues, mapKey, sample, "passive_output_unsupported");
        }
        if (ingredients.isEmpty()) return invalid(issues, mapKey, sample, "no_input");
        if (!raw.outputChances().isEmpty() && raw.outputChances().size() != raw.itemOutputs().size()) {
            return invalid(issues, mapKey, sample, "chance_mismatch");
        }
        if (!raw.fluidOutputChances().isEmpty() && raw.fluidOutputChances().size() != raw.fluidOutputs().size()) {
            return invalid(issues, mapKey, sample, "chance_mismatch");
        }
        List<RawOutput> rawOutputs = new ArrayList<>();
        for (int i = 0; i < raw.itemOutputs().size(); i++) {
            GtRawItemStack out = raw.itemOutputs().get(i);
            if (out.stackSize() <= 0) return invalid(issues, mapKey, sample, "empty_output");
            int chance;
            try { chance = GtChanceCodec.decode(chanceAt(raw.outputChances(), i)); }
            catch (IllegalArgumentException bad) { return invalid(issues, mapKey, sample, "invalid_chance"); }
            rawOutputs.add(new RawOutput(out.item(), null, out.stackSize(), chance));
        }
        for (int i = 0; i < raw.fluidOutputs().size(); i++) {
            GtRawFluidStack out = raw.fluidOutputs().get(i);
            if (out.amountMb() <= 0) return invalid(issues, mapKey, sample, "empty_output");
            int chance;
            try { chance = GtChanceCodec.decode(chanceAt(raw.fluidOutputChances(), i)); }
            catch (IllegalArgumentException bad) { return invalid(issues, mapKey, sample, "invalid_chance"); }
            rawOutputs.add(new RawOutput(null, out.fluid(), out.amountMb(), chance));
        }
        if (rawOutputs.isEmpty()) return invalid(issues, mapKey, sample, "empty_output");
        int primary = -1;
        for (int i = 0; i < rawOutputs.size(); i++) if (rawOutputs.get(i).chance == 10_000) { primary = i; break; }
        if (primary < 0) primary = 0;
        List<OutputSpec> outputs = new ArrayList<>();
        for (int i = 0; i < rawOutputs.size(); i++) {
            RawOutput out = rawOutputs.get(i);
            outputs.add(new OutputSpec(out.item, out.fluid, out.count, out.chance,
                    i == primary ? OutputRole.PRIMARY : OutputRole.EXTRA));
        }
        if (raw.durationTicks() <= 0) return invalid(issues, mapKey, sample, "missing_duration");
        OptionalInt voltageTier = GtVoltageTierTable.tierFor(raw.euT());
        if (voltageTier.isEmpty()) return invalid(issues, mapKey, sample, "tier_out_of_range");
        int minTier = Math.max(entry == null ? 0 : entry.minTier(), voltageTier.getAsInt());
        String machineGroup = entry == null ? GtMachineGroupTable.defaultMachineGroup(mapKey) : entry.machineGroup();
        RecipeKind kind = entry == null ? RecipeKind.MACHINE : entry.kind();
        List<String> machineIds = entry == null ? GtMachineGroupTable.defaultMachineIds(mapKey) : entry.machineIds();
        RecipeConditions conditions = new RecipeConditions(minTier, heatK,
                entry != null && entry.cleanroom(), circuitConfig == 0 ? -1 : circuitConfig, List.of(),
                Set.copyOf(machineIds), entry != null && entry.multiblock(),
                entry != null && entry.requireMaintenance());
        Set<RecipeFlag> flags = GtMapPolicy.flagsFor(mapKey);
        String placeholder = "gt:" + mapKey + "/_";
        Recipe base = new Recipe(RecipeId.parse(placeholder), SOURCE_ID, kind, machineGroup, ingredients,
                outputs, conditions, null, raw.durationTicks(), flags);
        String hex = RecipeStableKeys.contentKey(base).substring(0, 16);
        RecipeId finalId = RecipeId.parse("gt:" + mapKey + "/" + hex);
        Recipe recipe = new Recipe(finalId, SOURCE_ID, kind, machineGroup, ingredients, outputs,
                conditions, null, raw.durationTicks(), flags);
        List<ItemKey> layoutItemInputs = new ArrayList<>();
        for (GtRawItemStack in : raw.itemInputs()) layoutItemInputs.add(in.item());
        List<FluidKey> layoutFluidInputs = new ArrayList<>();
        for (GtRawFluidStack in : raw.fluidInputs()) layoutFluidInputs.add(in.fluid());
        List<ItemKey> layoutOutputs = new ArrayList<>();
        for (GtRawItemStack out : raw.itemOutputs()) layoutOutputs.add(out.item());
        GtRecipeLayout layout = new GtRecipeLayout(finalId, mapKey, machineGroup, kind, layoutItemInputs,
                layoutFluidInputs, circuitConfig, entry == null ? GtSpecialSlotRule.NONE : entry.specialSlot(),
                controllerSlot, layoutOutputs, raw.euT(), raw.durationTicks());
        return new Mapped(recipe, layout);
    }

    private static int chanceAt(List<Integer> chances, int index) {
        if (chances.isEmpty()) return 0;
        return chances.get(index);
    }

    private static List<ItemKey> sortedItems(List<ItemKey> keys) {
        LinkedHashMap<String, ItemKey> unique = new LinkedHashMap<>();
        for (ItemKey key : keys) if (key != null) unique.put(key.canonical(), key);
        List<String> sorted = new ArrayList<>(unique.keySet());
        Collections.sort(sorted);
        List<ItemKey> out = new ArrayList<>();
        for (String c : sorted) out.add(unique.get(c));
        return List.copyOf(out);
    }

    private static Mapped mismatch(Issues issues, String mapKey, String sample, String reason) {
        issues.add(GtRecipeDiagnostics.issue(PlanSeverity.WARN, reason, mapKey, Map.of("sample", sample)));
        return null;
    }
    private static Mapped invalid(Issues issues, String mapKey, String sample, String reason) {
        return mismatch(issues, mapKey, sample, reason);
    }

    private record Mapped(Recipe recipe, GtRecipeLayout layout) { }
    private record RawOutput(ItemKey item, FluidKey fluid, int count, int chance) { }

    private static final class Issues {
        private final Map<String, Agg> groups = new LinkedHashMap<>();
        void add(GtScanIssue issue) {
            Object mapKeyObj = issue.args().get("mapKey");
            String mapKey = mapKeyObj instanceof String s ? s : "gt.recipe";
            String key = mapKey + "\u0000" + issue.messageKey();
            Agg agg = groups.get(key);
            if (agg == null) {
                agg = new Agg(mapKey, issue.messageKey(), issue.severity());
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
        List<GtScanIssue> cappedIssues(int maxIssues) {
            List<GtScanIssue> all = aggregated();
            if (all.size() <= maxIssues) return all;
            List<GtScanIssue> limited = new ArrayList<>(all.subList(0, Math.max(0, maxIssues - 1)));
            limited.add(GtRecipeDiagnostics.issue(PlanSeverity.ERROR, "limit_exceeded", "gt.recipe",
                    Map.of("count", all.size(), "limit", maxIssues)));
            return sortedIssues(limited);
        }
        private List<GtScanIssue> aggregated() {
            List<Agg> sorted = new ArrayList<>(groups.values());
            sorted.sort(Comparator.comparing((Agg a) -> a.mapKey).thenComparing(a -> a.messageKey));
            List<GtScanIssue> out = new ArrayList<>();
            for (Agg agg : sorted) {
                Map<String, Object> args = new LinkedHashMap<>();
                args.put("mapKey", agg.mapKey);
                args.put("count", agg.count);
                if (agg.limit != null) args.put("limit", agg.limit);
                if (!agg.samples.isEmpty()) {
                    List<String> samples = new ArrayList<>(agg.samples);
                    Collections.sort(samples);
                    args.put("sample", String.join(",", samples.subList(0, Math.min(3, samples.size()))));
                }
                out.add(new GtScanIssue(agg.severity, agg.messageKey, args));
            }
            return sortedIssues(out);
        }
        List<PlanDiagnostic> toDiagnostics(List<GtScanIssue> currentIssues) {
            List<PlanDiagnostic> out = new ArrayList<>();
            for (GtScanIssue issue : currentIssues) {
                String mapKey = (String) issue.args().getOrDefault("mapKey", "gt.recipe");
                Map<String, Object> args = new LinkedHashMap<>();
                Object count = issue.args().get("count");
                if (count != null) args.put("count", count);
                Object limit = issue.args().get("limit");
                if (limit != null) args.put("limit", limit);
                Object sample = issue.args().get("sample");
                if (sample != null) args.put("sample", sample);
                out.add(new PlanDiagnostic(GtRecipeDiagnostics.INVALID, issue.severity(),
                        issue.messageKey(), args, -1, mapKey));
            }
            return out;
        }
        private static final class Agg {
            final String mapKey;
            final String messageKey;
            PlanSeverity severity;
            int count;
            Integer limit;
            final Set<String> samples = new TreeSet<>();
            Agg(String mapKey, String messageKey, PlanSeverity severity) {
                this.mapKey = mapKey;
                this.messageKey = messageKey;
                this.severity = severity;
            }
        }
    }

    private static List<GtScanIssue> sortedIssues(List<GtScanIssue> issues) {
        List<GtScanIssue> sorted = new ArrayList<>(issues);
        sorted.sort(Comparator.comparing(GtScanIssue::messageKey)
                .thenComparing(i -> GtRecipeDiagnostics.argsCanonical(i.args())));
        return List.copyOf(sorted);
    }
}
