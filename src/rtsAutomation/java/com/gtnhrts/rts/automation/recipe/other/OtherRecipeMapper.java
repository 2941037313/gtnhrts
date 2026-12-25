package com.gtnhrts.rts.automation.recipe.other;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.recipe.model.*;
import java.util.*;

/** Pure deterministic mapper from optional-mod snapshots to P050 recipes, layouts and explicit limits. */
public final class OtherRecipeMapper {
    private static final Set<String> HINT_KEYS = Set.of("gridWidth", "gridHeight", "slotToInput",
            "toolInput", "castInput", "controllerSlot", "emptyContainer", "filledContainer", "containedFluidMb");
    private OtherRecipeMapper() { }

    public static OtherRecipeReadResult map(OtherReadContext ctx, OtherRecipeSnapshot snapshot) {
        if (ctx == null) throw new IllegalArgumentException("ctx must not be null");
        if (snapshot == null) throw new IllegalArgumentException("snapshot must not be null");
        Issues issues = new Issues();
        for (OtherScanIssue issue : snapshot.issues()) issues.add(issue);
        TreeMap<String, List<IndexedRaw>> grouped = new TreeMap<>();
        for (OtherRawRecipe raw : snapshot.sources()) {
            List<IndexedRaw> list = grouped.computeIfAbsent(raw.sourceId(), k -> new ArrayList<>());
            list.add(new IndexedRaw(list.size(), raw));
        }
        LinkedHashMap<String, OtherSourceStatus> statusMap = new LinkedHashMap<>();
        for (OtherSourceStatus status : snapshot.statuses()) statusMap.putIfAbsent(status.sourceId(), status);
        TreeSet<String> activeSources = new TreeSet<>(grouped.keySet());
        activeSources.addAll(statusMap.keySet());
        for (Map.Entry<String, List<IndexedRaw>> entry : grouped.entrySet()) {
            if (!statusMap.containsKey(entry.getKey())) {
                OtherSourceTable.find(entry.getKey()).ifPresent(table ->
                        statusMap.put(entry.getKey(), OtherSourceStatus.available(entry.getKey(),
                                table.apiMode(), "unverified")));
            }
        }
        List<Mapped> published = new ArrayList<>();
        int total = 0;
        for (String sourceId : activeSources) {
            OtherSourceTable.Entry table = OtherSourceTable.find(sourceId).orElse(null);
            OtherSourceStatus status = statusMap.get(sourceId);
            if (table == null) {
                issues.add(OtherRecipeDiagnostics.issue(PlanSeverity.ERROR, "source_unavailable", sourceId,
                        Map.of("sample", sourceId)));
                continue;
            }
            if (status != null && !status.available()) {
                String reason = status.reason().isBlank() ? "provider_unavailable" : status.reason();
                addStatusIssue(issues, snapshot, sourceId, reason);
                continue;
            }
            List<Mapped> local = new ArrayList<>();
            for (IndexedRaw indexed : grouped.getOrDefault(sourceId, List.of())) {
                Mapped mapped = mapRaw(ctx, sourceId, indexed.raw, indexed.index, issues);
                if (mapped != null) local.add(mapped);
            }
            if (local.size() > ctx.limits().maxRecipesPerSource()) {
                issues.add(OtherRecipeDiagnostics.issue(PlanSeverity.ERROR, "limit_exceeded", sourceId,
                        Map.of("count", local.size(), "limit", ctx.limits().maxRecipesPerSource(), "sample", sourceId)));
                continue;
            }
            if (total + local.size() > ctx.limits().maxRecipesTotal()) {
                issues.add(OtherRecipeDiagnostics.issue(PlanSeverity.ERROR, "limit_exceeded", sourceId,
                        Map.of("count", total + local.size(), "limit", ctx.limits().maxRecipesTotal(), "sample", sourceId)));
                break;
            }
            total += local.size();
            published.addAll(local);
        }
        return finish(ctx, snapshot, issues, published, activeSources, statusMap);
    }

    private static OtherRecipeReadResult finish(OtherReadContext ctx, OtherRecipeSnapshot snapshot,
            Issues issues, List<Mapped> published, Set<String> activeSources,
            Map<String, OtherSourceStatus> statusMap) {
        List<Mapped> sorted = new ArrayList<>(published);
        sorted.sort(Comparator.comparing(m -> m.recipe.id().canonical()));
        RecipeCatalogBuilder builder = new RecipeCatalogBuilder(ctx.catalogId(), ctx.revision(), ctx.modelLimits());
        for (Mapped mapped : sorted) builder.add(mapped.recipe);
        RecipeCatalog built = builder.build();
        Map<String, Recipe> finalById = new LinkedHashMap<>();
        for (Recipe recipe : built.recipes()) finalById.put(recipe.id().canonical(), recipe);
        LinkedHashMap<String, OtherRecipeLayout> layouts = new LinkedHashMap<>();
        for (Mapped mapped : sorted) {
            String id = mapped.recipe.id().canonical();
            if (mapped.layout != null && finalById.containsKey(id)) layouts.putIfAbsent(id, mapped.layout);
        }
        List<OtherScanIssue> finalIssues = issues.cappedIssues(ctx.limits().maxIssues());
        List<PlanDiagnostic> diagnostics = new ArrayList<>(built.diagnostics());
        diagnostics.addAll(issues.toDiagnostics(finalIssues));
        TreeSet<String> limSources = new TreeSet<>(activeSources);
        for (String sourceId : limSources) {
            List<OtherLimitation> ofSource = OtherRecipeLimitations.of(sourceId);
            if (!ofSource.isEmpty()) {
                diagnostics.add(OtherRecipeDiagnostics.diagnostic(PlanSeverity.INFO, "limitations", sourceId,
                        Map.of("count", ofSource.size())));
            }
        }
        diagnostics = sortDiagnostics(diagnostics);
        if (diagnostics.size() > ctx.limits().maxIssues()) {
            List<PlanDiagnostic> limited = new ArrayList<>(diagnostics.subList(0, Math.max(0, ctx.limits().maxIssues() - 1)));
            limited.add(OtherRecipeDiagnostics.diagnostic(PlanSeverity.ERROR, "limit_exceeded", "other",
                    Map.of("count", diagnostics.size(), "limit", ctx.limits().maxIssues())));
            diagnostics = sortDiagnostics(limited);
        }
        RecipeCatalog catalog = new RecipeCatalog(built.catalogId(), built.revision(), built.recipes(), diagnostics);
        List<OtherSourceStatus> statuses = new ArrayList<>(statusMap.values());
        statuses.sort(Comparator.comparing(OtherSourceStatus::sourceId));
        return new OtherRecipeReadResult(catalog, new OtherRecipeLayoutIndex(new ArrayList<>(layouts.values())),
                OtherRecipeLimitations.all(), statuses, finalIssues);
    }

    private static void addStatusIssue(Issues issues, OtherRecipeSnapshot snapshot, String sourceId, String reason) {
        for (OtherScanIssue issue : snapshot.issues()) {
            if (issue.sourceId().equals(sourceId) && issue.messageKey().endsWith("." + reason)) return;
        }
        PlanSeverity severity = ("source_failed".equals(reason) || "api_mismatch".equals(reason)
                || "source_unavailable".equals(reason)) ? PlanSeverity.ERROR : PlanSeverity.WARN;
        issues.add(OtherRecipeDiagnostics.issue(severity, reason, sourceId, Map.of("sample", sourceId)));
    }

    private static String idPrefix(String sourceId) {
        return switch (sourceId) {
            case "tinkers.smeltery" -> "tinkers:smeltery";
            case "railcraft.coke_oven" -> "railcraft:coke_oven";
            case "gt.cokeoven" -> "gt:cokeoven";
            case "gt.industrialcokeoven" -> "gt:industrialcokeoven";
            case "nasa.workbench" -> "nasa:workbench";
            case "chisel" -> "chisel:industrial";
            case "cauldron" -> "cauldron:wash";
            case "water.fill" -> "water:fill";
            default -> null;
        };
    }

    private static Mapped mapRaw(OtherReadContext ctx, String sourceId, OtherRawRecipe raw,
            int index, Issues issues) {
        String sample = sourceId + "#" + index;
        if (!OtherRawRecipe.VERIFIED.equals(raw.verification())) {
            return reject(issues, sourceId, sample, "unverified");
        }
        if (raw.conditions() == null || raw.conditions().minTier() < 0
                || raw.conditions().requiredHeatK() < 0 || raw.conditions().requiredCircuit() < -1
                || raw.conditions().controllerAnyOf() == null || raw.conditions().allowedMachineIds() == null) {
            return reject(issues, sourceId, sample, "invalid_recipe");
        }
        for (RecipeFlag flag : raw.flags()) {
            if (flag == null) return reject(issues, sourceId, sample, "invalid_recipe");
        }
        if (raw.inputs().isEmpty()) return reject(issues, sourceId, sample, "no_input");
        if (raw.inputs().size() > ctx.limits().maxInputs()) {
            issues.add(OtherRecipeDiagnostics.issue(PlanSeverity.WARN, "limit_exceeded", sourceId,
                    Map.of("count", raw.inputs().size(), "limit", ctx.limits().maxInputs(), "sample", sample)));
            return null;
        }
        List<Ingredient> ingredients = new ArrayList<>();
        List<ItemKey> allItemKeys = new ArrayList<>();
        for (OtherRawInput input : raw.inputs()) {
            if (input == null) return reject(issues, sourceId, sample, "invalid_input");
            List<ItemKey> items = uniqueItems(input.anyOfItems());
            List<FluidKey> fluids = uniqueFluids(input.anyOfFluids());
            if (items.isEmpty() && fluids.isEmpty()) return reject(issues, sourceId, sample, "invalid_input");
            if (items.size() + fluids.size() > ctx.limits().maxAlternatives()) {
                issues.add(OtherRecipeDiagnostics.issue(PlanSeverity.WARN, "limit_exceeded", sourceId,
                        Map.of("count", items.size() + fluids.size(), "limit", ctx.limits().maxAlternatives(),
                                "sample", sample)));
                return null;
            }
            allItemKeys.addAll(items);
            int chance;
            if (input.use() == IngredientUse.CONSUME) {
                try {
                    chance = OtherChanceCodec.decode(input.chanceCode());
                } catch (IllegalArgumentException bad) {
                    return reject(issues, sourceId, sample, "invalid_chance");
                }
            } else {
                if (input.chanceCode() != 0) return reject(issues, sourceId, sample, "invalid_input");
                chance = 0;
            }
            if (input.use() == null || input.count() < 0 || input.toolUsesPerBatch() < 0
                    || input.batchQuantum() < 0 || chance < 0 || chance > 10_000) {
                return reject(issues, sourceId, sample, "invalid_input");
            }
            switch (input.use()) {
                case CONSUME -> {
                    if (input.count() <= 0 || input.toolUsesPerBatch() != 0) return reject(issues, sourceId, sample, "invalid_input");
                }
                case CIRCUIT -> {
                    if (input.count() != 0 || input.toolUsesPerBatch() != 0 || chance != 0) return reject(issues, sourceId, sample, "invalid_input");
                }
                case TOOL, CATALYST -> {
                    if (chance != 0) return reject(issues, sourceId, sample, "invalid_input");
                }
            }
            if (input.batchQuantum() > 0 && (input.count() <= 0 || input.count() % input.batchQuantum() != 0)) {
                return reject(issues, sourceId, sample, "invalid_input");
            }
            ingredients.add(new Ingredient(items, fluids, input.count(), input.use(), chance,
                    input.batchQuantum(), input.toolUsesPerBatch()));
        }
        if (raw.outputs().isEmpty()) return reject(issues, sourceId, sample, "empty_output");
        List<OutputSpec> outputs = new ArrayList<>();
        int primary = 0;
        for (OtherRawOutput output : raw.outputs()) {
            if (output == null) return reject(issues, sourceId, sample, "invalid_output");
            if ((output.item() == null) == (output.fluid() == null) || output.count() <= 0 || output.role() == null) {
                return reject(issues, sourceId, sample, "invalid_output");
            }
            int chance;
            try {
                chance = OtherChanceCodec.decode(output.chanceCode());
            } catch (IllegalArgumentException bad) {
                return reject(issues, sourceId, sample, "invalid_chance");
            }
            if (output.role() == OutputRole.PRIMARY) primary++;
            if (output.item() != null) allItemKeys.add(output.item());
            outputs.add(new OutputSpec(output.item(), output.fluid(), output.count(), chance, output.role()));
        }
        if (primary > 1) return reject(issues, sourceId, sample, "invalid_output");
        if (raw.durationTicks() < 0) return reject(issues, sourceId, sample, "invalid_duration");
        if (((sourceId.startsWith("gt.") && !"cauldron".equals(sourceId))
                || "railcraft.coke_oven".equals(sourceId)) && raw.durationTicks() <= 0) {
            return reject(issues, sourceId, sample, "missing_duration");
        }
        String prefix = idPrefix(sourceId);
        if (prefix == null) return reject(issues, sourceId, sample, "source_unavailable");
        Recipe base = new Recipe(RecipeId.parse(prefix + "/_"), sourceId, raw.kind(), raw.machineGroup(),
                ingredients, outputs, raw.conditions(), raw.fuel(), raw.durationTicks(), raw.flags());
        String hex = RecipeStableKeys.contentKey(base).substring(0, 16);
        RecipeId finalId = RecipeId.parse(prefix + "/" + hex);
        ParsedLayout parsed = parseLayout(raw.layoutHints(), ingredients, outputs, allItemKeys);
        if (parsed == null) return reject(issues, sourceId, sample, "unverified");
        OtherRecipeLayout layout = new OtherRecipeLayout(finalId, sourceId, parsed.width, parsed.height,
                parsed.slotToInput, parsed.toolInput, parsed.castInput, parsed.controllerSlot,
                parsed.emptyContainer, parsed.filledContainer, parsed.containedFluidMb);
        Recipe recipe = new Recipe(finalId, sourceId, raw.kind(), raw.machineGroup(), ingredients, outputs,
                raw.conditions(), raw.fuel(), raw.durationTicks(), raw.flags());
        return new Mapped(recipe, layout);
    }

    private static Mapped reject(Issues issues, String sourceId, String sample, String reason) {
        issues.add(OtherRecipeDiagnostics.issue(PlanSeverity.WARN, reason, sourceId, Map.of("sample", sample)));
        return null;
    }

    private static List<ItemKey> uniqueItems(List<ItemKey> source) {
        LinkedHashMap<String, ItemKey> unique = new LinkedHashMap<>();
        for (ItemKey key : source) {
            if (key != null) unique.put(key.canonical(), key);
        }
        List<String> keys = new ArrayList<>(unique.keySet());
        Collections.sort(keys);
        List<ItemKey> out = new ArrayList<>();
        for (String key : keys) out.add(unique.get(key));
        return out;
    }
    private static List<FluidKey> uniqueFluids(List<FluidKey> source) {
        LinkedHashMap<String, FluidKey> unique = new LinkedHashMap<>();
        for (FluidKey key : source) {
            if (key != null) unique.put(key.canonical(), key);
        }
        List<String> keys = new ArrayList<>(unique.keySet());
        Collections.sort(keys);
        List<FluidKey> out = new ArrayList<>();
        for (String key : keys) out.add(unique.get(key));
        return out;
    }

    private record ParsedLayout(int width, int height, List<Integer> slotToInput, ItemKey toolInput,
            ItemKey castInput, ItemKey controllerSlot, ItemKey emptyContainer, ItemKey filledContainer,
            int containedFluidMb) { }

    private static ParsedLayout parseLayout(Map<String, String> hints, List<Ingredient> ingredients,
            List<OutputSpec> outputs, List<ItemKey> knownKeys) {
        for (String key : hints.keySet()) if (!HINT_KEYS.contains(key)) return null;
        try {
            int width = parseInt(hints, "gridWidth", 0);
            int height = parseInt(hints, "gridHeight", 0);
            int mb = parseInt(hints, "containedFluidMb", 0);
            if (width < 0 || height < 0 || mb < 0 || (width == 0) != (height == 0)) return null;
            List<Integer> slots = new ArrayList<>();
            if (hints.containsKey("slotToInput")) {
                String rawSlots = hints.get("slotToInput").trim();
                if (!rawSlots.isEmpty()) {
                    for (String part : rawSlots.split(",")) {
                        int value = Integer.parseInt(part.trim());
                        if (value < -1) return null;
                        if (value >= 0 && value >= ingredients.size()) return null;
                        slots.add(value);
                    }
                }
            }
            if (width > 0 && slots.size() != width * height) return null;
            if (width == 0 && !slots.isEmpty()) return null;
            ItemKey tool = resolveItem(hints, "toolInput", knownKeys);
            ItemKey cast = resolveItem(hints, "castInput", knownKeys);
            ItemKey controller = resolveItem(hints, "controllerSlot", knownKeys);
            ItemKey empty = resolveItem(hints, "emptyContainer", knownKeys);
            ItemKey filled = resolveItem(hints, "filledContainer", knownKeys);
            return new ParsedLayout(width, height, List.copyOf(slots), tool, cast, controller, empty, filled, mb);
        } catch (IllegalArgumentException bad) {
            return null;
        }
    }
    private static int parseInt(Map<String, String> hints, String key, int fallback) {
        if (!hints.containsKey(key)) return fallback;
        return Integer.parseInt(hints.get(key).trim());
    }
    private static ItemKey resolveItem(Map<String, String> hints, String key, List<ItemKey> knownKeys) {
        if (!hints.containsKey(key)) return null;
        String canonical = hints.get(key);
        for (ItemKey candidate : knownKeys) {
            if (candidate.canonical().equals(canonical)) return candidate;
        }
        throw new IllegalArgumentException("unresolved item hint " + key);
    }

    private record IndexedRaw(int index, OtherRawRecipe raw) { }
    private record Mapped(Recipe recipe, OtherRecipeLayout layout) { }

    private static List<PlanDiagnostic> sortDiagnostics(List<PlanDiagnostic> source) {
        List<PlanDiagnostic> sorted = new ArrayList<>(source);
        sorted.sort(Comparator.comparing(PlanDiagnostic::code).thenComparing(PlanDiagnostic::nodeKey)
                .thenComparing(PlanDiagnostic::messageKey)
                .thenComparing(d -> OtherRecipeDiagnostics.argsCanonical(d.args())));
        return sorted;
    }

    private static final class Issues {
        private final Map<String, Agg> groups = new LinkedHashMap<>();
        void add(OtherScanIssue issue) {
            String key = issue.sourceId() + "\u0000" + issue.messageKey();
            Agg agg = groups.get(key);
            if (agg == null) {
                agg = new Agg(issue.sourceId(), issue.messageKey(), issue.severity());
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
        List<OtherScanIssue> cappedIssues(int maxIssues) {
            List<OtherScanIssue> all = aggregated();
            if (all.size() <= maxIssues) return all;
            List<OtherScanIssue> limited = new ArrayList<>(all.subList(0, Math.max(0, maxIssues - 1)));
            limited.add(OtherRecipeDiagnostics.issue(PlanSeverity.ERROR, "limit_exceeded", "other",
                    Map.of("count", all.size(), "limit", maxIssues)));
            return sorted(limited);
        }
        private List<OtherScanIssue> aggregated() {
            List<Agg> sorted = new ArrayList<>(groups.values());
            sorted.sort(Comparator.comparing((Agg a) -> a.sourceId).thenComparing(a -> a.messageKey));
            List<OtherScanIssue> out = new ArrayList<>();
            for (Agg agg : sorted) {
                Map<String, Object> args = new LinkedHashMap<>();
                args.put("count", agg.count);
                if (agg.limit != null) args.put("limit", agg.limit);
                if (!agg.samples.isEmpty()) {
                    List<String> samples = new ArrayList<>(agg.samples);
                    Collections.sort(samples);
                    args.put("sample", String.join(",", samples.subList(0, Math.min(3, samples.size()))));
                }
                out.add(new OtherScanIssue(agg.sourceId, agg.severity, agg.messageKey, args));
            }
            return sorted(out);
        }
        List<PlanDiagnostic> toDiagnostics(List<OtherScanIssue> current) {
            List<PlanDiagnostic> out = new ArrayList<>();
            for (OtherScanIssue issue : current) {
                Map<String, Object> args = new LinkedHashMap<>();
                for (Map.Entry<String, Object> entry : issue.args().entrySet()) {
                    if (entry.getKey().equals("sample") || entry.getKey().equals("count") || entry.getKey().equals("limit")) {
                        args.put(entry.getKey(), entry.getValue());
                    }
                }
                out.add(new PlanDiagnostic(OtherRecipeDiagnostics.INVALID, issue.severity(),
                        issue.messageKey(), args, -1, issue.sourceId()));
            }
            return out;
        }
        private static List<OtherScanIssue> sorted(List<OtherScanIssue> issues) {
            List<OtherScanIssue> sorted = new ArrayList<>(issues);
            sorted.sort(Comparator.comparing(OtherScanIssue::sourceId)
                    .thenComparing(OtherScanIssue::messageKey)
                    .thenComparing(i -> OtherRecipeDiagnostics.argsCanonical(i.args())));
            return List.copyOf(sorted);
        }
        private static final class Agg {
            final String sourceId;
            final String messageKey;
            PlanSeverity severity;
            int count;
            Integer limit;
            final Set<String> samples = new TreeSet<>();
            Agg(String sourceId, String messageKey, PlanSeverity severity) {
                this.sourceId = sourceId;
                this.messageKey = messageKey;
                this.severity = severity;
            }
        }
    }
}
