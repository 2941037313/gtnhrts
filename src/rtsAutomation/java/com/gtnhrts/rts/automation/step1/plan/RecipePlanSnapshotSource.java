package com.gtnhrts.rts.automation.step1.plan;

import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.CostTerm;
import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.PlanBudget;
import com.gtnhrts.rts.api.plan.PlanMode;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.automation.plan.PlanSnapshotSource;
import com.gtnhrts.rts.automation.recipe.vanilla.VanillaCraftingIndex;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource;
import com.gtnhrts.rts.automation.step1.contract.Step1StockSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.LongSupplier;

/**
 * Real first-step plan snapshot: player/container confirmed stock (W3), nearby stations/containers
 * observed by W2, the client-thread crafting index (W4) and the host's generation/world revision/
 * tick suppliers. It never invents stock, stations or counts:
 *
 * <ul>
 *   <li>unknown stock stays unknown (the planner returns UNSUPPORTED, never zero stock);</li>
 *   <li>a partial/unavailable station scan marks the observation unknown instead of claiming
 *       "no workbench";</li>
 *   <li>the goal item is excluded from confirmed stock so "craft one more" always produces a stage
 *       even when one sample is already in stock;</li>
 *   <li>a request-scoped catalog contains only the selected real crafting recipe, so a preview can
 *       never silently plan sub-crafts or excluded machines for the single-craft first step.</li>
 * </ul>
 *
 * <p>{@link #capture(RecipeId, int)} returns the immutable snapshot plus a content
 * {@link RecipePlanFingerprint} used by {@code recipe.order} to reject stale previews.
 */
public final class RecipePlanSnapshotSource implements PlanSnapshotSource {

    public static final String OBSERVATION_SOURCE = "step1.plan.snapshot";
    public static final String UNTRUSTED_STATION_PREFIX = "untrusted:";

    private static final List<CostTerm> COST_ORDER = List.of(CostTerm.PIN, CostTerm.RECYCLE,
            CostTerm.TINKERS, CostTerm.MATERIAL, CostTerm.DURATION, CostTerm.MACHINE_TIER,
            CostTerm.RECIPE_ID);

    private final String worldKey;
    private final LongSupplier generation;
    private final LongSupplier worldRevision;
    private final LongSupplier tick;
    private final Step1StationSource stations;
    private final Step1StockSource stock;
    private final VanillaCraftingIndex index;

    public RecipePlanSnapshotSource(String worldKey, LongSupplier generation, LongSupplier worldRevision,
            LongSupplier tick, Step1StationSource stations, Step1StockSource stock,
            VanillaCraftingIndex index) {
        this.worldKey = worldKey == null ? "" : worldKey;
        this.generation = Objects.requireNonNull(generation, "generation");
        this.worldRevision = Objects.requireNonNull(worldRevision, "worldRevision");
        this.tick = Objects.requireNonNull(tick, "tick");
        this.stations = Objects.requireNonNull(stations, "stations");
        this.stock = Objects.requireNonNull(stock, "stock");
        this.index = Objects.requireNonNull(index, "index");
    }

    public String worldKey() {
        return worldKey;
    }

    /** Facts captured once for one preview/order decision. */
    public record Capture(PlanSnapshotSource.Snapshot snapshot, RecipePlanFingerprint fingerprint,
            RecipeId recipeId, ItemKey outputKey, int outputPerCraft, int quantity, int goalAmount,
            long tick, boolean stockKnown, boolean stationsTrusted, String stationId, String storageId,
            String stockUnknownReason, List<String> stationStatusCodes) {
        public Capture {
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(fingerprint, "fingerprint");
            Objects.requireNonNull(outputKey, "outputKey");
            stationId = stationId == null ? "" : stationId;
            storageId = storageId == null ? "" : storageId;
            stockUnknownReason = stockUnknownReason == null ? "" : stockUnknownReason;
            stationStatusCodes = List.copyOf(Objects.requireNonNull(stationStatusCodes, "stationStatusCodes"));
        }
    }

    /**
     * Captures a snapshot for one selected recipe and craft count. Empty when the recipe id is not in
     * the real crafting index or produces no item output.
     */
    public Optional<Capture> capture(RecipeId recipeId, int quantity) {
        if (recipeId == null || quantity < 1 || quantity > 64) return Optional.empty();
        long now = requireTick();
        index.ensureLoaded(now);
        Recipe recipe = index.recipe(recipeId).orElse(null);
        if (recipe == null) return Optional.empty();
        ItemKey output = outputOf(recipe);
        if (output == null) return Optional.empty();
        int outputPerCraft = outputCountOf(recipe, output);
        int goalAmount;
        try {
            goalAmount = Math.multiplyExact(quantity, outputPerCraft);
        } catch (ArithmeticException overflow) {
            return Optional.empty();
        }
        Facts facts = facts();
        return Optional.of(buildCapture(recipe, output, outputPerCraft, quantity, goalAmount, facts));
    }

    /**
     * Goal-aware read for {@link PlanSnapshotSource}. Pins the first real crafting recipe producing
     * the goal and excludes the goal from stock; empty catalog (no recipe) stays a NO_RECIPE plan.
     */
    @Override
    public Optional<Snapshot> read(Goal goal) {
        Objects.requireNonNull(goal, "goal");
        long now = requireTick();
        index.ensureLoaded(now);
        Facts facts = facts();
        Recipe recipe = firstRecipeProducing(goal.key());
        if (recipe == null) {
            return Optional.of(buildRequestlessSnapshot(goal.key(), facts));
        }
        ItemKey output = goal.key() instanceof ItemKey item ? item : outputOf(recipe);
        if (output == null) output = outputOf(recipe);
        if (output == null) return Optional.of(buildRequestlessSnapshot(goal.key(), facts));
        int perCraft = Math.max(1, outputCountOf(recipe, output));
        int quantity = Math.max(1, Math.min(64, (goal.amount() + perCraft - 1) / perCraft));
        int goalAmount = Math.max(goal.amount(), quantity * perCraft);
        Capture capture = buildCapture(recipe, output, perCraft, quantity, goalAmount, facts);
        return Optional.of(capture.snapshot());
    }

    /** Unpinned crafting catalog snapshot; used by callers that build their own goal/policy. */
    @Override
    public Optional<Snapshot> read() {
        long now = requireTick();
        index.ensureLoaded(now);
        Facts facts = facts();
        PlanPolicy policy = policy(Map.of());
        Observation observation = observation(facts, facts.stockKnown && facts.stationsTrusted);
        RecipeCatalog catalog = new RecipeCatalog(index.catalog().catalogId(), index.revision(),
                index.catalog().recipes(), index.catalog().diagnostics());
        Snapshot snapshot = new Snapshot(facts.generation, facts.worldRevision, observation,
                facts.stockKnown, facts.effectiveStock(null), catalog, facts.stations, topology(facts, observation),
                policy, PlanBudget.standard());
        return Optional.of(snapshot);
    }

    /** Current content fingerprint for a selected recipe; used by the order freshness guard. */
    public Optional<RecipePlanFingerprint> fingerprint(RecipeId recipeId, int quantity) {
        return capture(recipeId, quantity).map(Capture::fingerprint);
    }

    private Capture buildCapture(Recipe recipe, ItemKey output, int outputPerCraft, int quantity,
            int goalAmount, Facts facts) {
        Goal goal = new Goal(output, goalAmount);
        Map<ResourceKey, Integer> effective = facts.effectiveStock(output);
        PlanPolicy policy = policy(Map.of(output, recipe.id()));
        Observation observation = observation(facts, facts.stockKnown && facts.stationsTrusted);
        RecipeCatalog catalog = new RecipeCatalog(index.catalog().catalogId(), index.revision(),
                List.of(recipe), index.catalog().diagnostics());
        Map<ResourceKey, Integer> stockForSnapshot = facts.stockKnown ? effective : Map.of();
        Snapshot snapshot = new Snapshot(facts.generation, facts.worldRevision, observation,
                facts.stockKnown, stockForSnapshot, catalog, facts.stations,
                topology(facts, observation), policy, PlanBudget.standard());
        RecipePlanFingerprint fingerprint = new RecipePlanFingerprint(worldKey, facts.generation,
                facts.worldRevision, facts.stockKnown, stockDigest(facts.stockKnown ? effective : Map.of()),
                index.revision(), catalogDigest(recipe), facts.stationDigest, facts.storageDigest);
        return new Capture(snapshot, fingerprint, recipe.id(), output, outputPerCraft, quantity, goalAmount,
                facts.tick, facts.stockKnown, facts.stationsTrusted, facts.stationId, facts.storageId,
                facts.stockUnknownReason, facts.stationStatusCodes);
    }

    private Snapshot buildRequestlessSnapshot(ResourceKey goalKey, Facts facts) {
        Map<ResourceKey, Integer> effective = facts.effectiveStock(goalKey);
        PlanPolicy policy = policy(Map.of());
        Observation observation = observation(facts, facts.stockKnown && facts.stationsTrusted);
        RecipeCatalog catalog = new RecipeCatalog(index.catalog().catalogId(), index.revision(),
                List.of(), index.catalog().diagnostics());
        return new Snapshot(facts.generation, facts.worldRevision, observation, facts.stockKnown,
                facts.stockKnown ? effective : Map.of(), catalog, facts.stations,
                topology(facts, observation), policy, PlanBudget.standard());
    }

    private PlanPolicy policy(Map<ResourceKey, RecipeId> pins) {
        return new PlanPolicy(PlanMode.AUTO, pins, false, false, false, COST_ORDER, "v1");
    }

    private static Observation observation(Facts facts, boolean trusted) {
        Confidence confidence = Confidence.UNKNOWN;
        if (trusted) {
            confidence = facts.stockConfidence == Confidence.CONFIRMED ? Confidence.CONFIRMED
                    : Confidence.OBSERVED;
        }
        return new Observation(facts.tick, facts.worldRevision, OBSERVATION_SOURCE, confidence);
    }

    private static PortTopology topology(Facts facts, Observation observation) {
        return new PortTopology("step1.topology", facts.worldRevision, List.of(), Map.of(), List.of(),
                observation);
    }

    private Recipe firstRecipeProducing(ResourceKey key) {
        List<Recipe> matches = index.recipesProducing(key);
        return matches.isEmpty() ? null : matches.get(0);
    }

    private static ItemKey outputOf(Recipe recipe) {
        for (OutputSpec output : recipe.outputs()) {
            if (output.item() != null) return output.item();
        }
        return null;
    }

    private static int outputCountOf(Recipe recipe, ItemKey output) {
        for (OutputSpec spec : recipe.outputs()) {
            if (output.equals(spec.item())) return Math.max(1, spec.count());
        }
        return 1;
    }

    private long requireTick() {
        long now = tick.getAsLong();
        if (now < 0L) throw new IllegalStateException("negative tick");
        return now;
    }

    private Facts facts() {
        long gen = generation.getAsLong();
        long rev = worldRevision.getAsLong();
        long now = tick.getAsLong();
        if (gen < 0L || rev < 0L || now < 0L) throw new IllegalStateException("negative planning revision");

        boolean stockKnown;
        Map<ResourceKey, Integer> rawStock = Map.of();
        Confidence stockConfidence = Confidence.UNKNOWN;
        String stockUnknownReason = "";
        try {
            stockKnown = stock.known();
            Observation observation = stock.observation();
            if (observation != null) stockConfidence = observation.confidence();
            if (stockKnown) {
                Map<ResourceKey, Integer> confirmed = stock.confirmedStock();
                if (confirmed == null) {
                    stockKnown = false;
                    stockUnknownReason = "null_stock";
                } else {
                    rawStock = confirmed;
                }
            } else {
                String reason = stock.unknownReasonKey();
                stockUnknownReason = reason == null ? "" : reason;
            }
        } catch (RuntimeException unavailable) {
            stockKnown = false;
            rawStock = Map.of();
            stockUnknownReason = "stock_read_failed";
        }

        Step1StationSource.Snapshot stationSnapshot = null;
        boolean stationAvailable = false;
        List<String> statusCodes = List.of();
        try {
            stationSnapshot = stations.snapshot().orElse(null);
            stationAvailable = stations.available();
            statusCodes = stationSnapshot != null ? stationSnapshot.statusCodes() : stations.statusCodes();
            if (statusCodes == null) statusCodes = List.of();
        } catch (RuntimeException unavailable) {
            stationSnapshot = null;
            stationAvailable = false;
            statusCodes = List.of("RTS-WORLD-004");
        }
        boolean stationsTrusted = stationSnapshot != null && stationAvailable && stationSnapshot.complete()
                && stationSnapshot.worldRevision() == rev && !hasUntrustedCode(statusCodes);
        List<Station> stationList = stationsTrusted ? stationSnapshot.stations() : List.of();
        List<Step1StationSource.StorageCatalogEntry> storageEntries = stationSnapshot == null
                ? List.of() : stationSnapshot.storageEntries();
        String stationDigest = stationsTrusted ? stationDigest(stationList, statusCodes)
                : UNTRUSTED_STATION_PREFIX + digest(String.join("|", statusCodes));
        String storageDigest = storageDigest(storageEntries);
        String stationId = firstCraftingTableId(stationList);
        String storageId = firstReachableContainer(storageEntries);
        if (stationSnapshot != null && !stationsTrusted) {
            stationId = firstCraftingTableId(stationSnapshot.stations());
        }
        return new Facts(gen, rev, now, stockKnown, rawStock, stockConfidence, stockUnknownReason,
                stationList, stationsTrusted, statusCodes, stationDigest, storageDigest, stationId,
                storageId);
    }

    private static boolean hasUntrustedCode(List<String> statusCodes) {
        for (String code : statusCodes) {
            if ("RTS-WORLD-001".equals(code) || "RTS-WORLD-002".equals(code)
                    || "RTS-WORLD-004".equals(code)) {
                return true;
            }
        }
        return false;
    }

    private static String firstCraftingTableId(List<Station> stations) {
        for (Station station : stations) {
            if (station.spec() != null
                    && VanillaCraftingIndex.CRAFTING_TABLE_GROUP.equals(station.spec().machineGroup())) {
                return station.id().value();
            }
        }
        return "";
    }

    private static String firstReachableContainer(
            List<Step1StationSource.StorageCatalogEntry> entries) {
        for (Step1StationSource.StorageCatalogEntry entry : entries) {
            if (!entry.reachable()) continue;
            String kind = entry.kind() == null ? "" : entry.kind();
            String provider = entry.providerId() == null ? "" : entry.providerId();
            if ("player".equals(kind) || "player.inventory".equals(provider)) continue;
            return entry.storageId();
        }
        return "";
    }

    private static String stationDigest(List<Station> stations, List<String> statusCodes) {
        List<String> lines = new ArrayList<>();
        for (Station station : stations) {
            lines.add(station.id().value() + "|" + station.pos().dimension() + ","
                    + station.pos().pos().x() + "," + station.pos().pos().y() + ","
                    + station.pos().pos().z() + "|" + station.spec().machineGroup() + "|"
                    + station.capability().evidence() + "|" + station.capability().powered() + "|"
                    + station.structure() + "|" + station.maintenance());
        }
        lines.sort(String::compareTo);
        return digest(String.join(";", lines) + "|codes=" + String.join(",", statusCodes));
    }

    private static String storageDigest(List<Step1StationSource.StorageCatalogEntry> entries) {
        List<String> lines = new ArrayList<>();
        for (Step1StationSource.StorageCatalogEntry entry : entries) {
            lines.add(entry.storageId() + "|" + entry.kind() + "|" + entry.dimKey() + "|"
                    + entry.x() + "," + entry.y() + "," + entry.z() + "|" + entry.reachable());
        }
        lines.sort(String::compareTo);
        return digest(String.join(";", lines));
    }

    /** Digest of the catalog leaf used for one request: index revision plus the exact recipe content. */
    private String catalogDigest(Recipe recipe) {
        StringBuilder out = new StringBuilder();
        out.append(index.revision()).append('|').append(recipe.id().canonical()).append('|')
                .append(recipe.sourceId()).append('|').append(recipe.kind()).append('|')
                .append(recipe.machineGroup());
        for (Ingredient ingredient : recipe.inputs()) {
            out.append("|in:");
            for (ItemKey item : ingredient.anyOfItems()) out.append(item.canonical()).append(',');
            for (com.gtnhrts.rts.api.resource.FluidKey fluid : ingredient.anyOfFluids()) {
                out.append(fluid.canonical()).append(',');
            }
            out.append(':').append(ingredient.count()).append(':').append(ingredient.use()).append(':')
                    .append(ingredient.consumeChanceBp()).append(':').append(ingredient.batchQuantum())
                    .append(':').append(ingredient.toolUsesPerBatch());
        }
        for (OutputSpec output : recipe.outputs()) {
            out.append("|out:");
            if (output.item() != null) out.append(output.item().canonical());
            if (output.fluid() != null) out.append(output.fluid().canonical());
            out.append(':').append(output.count()).append(':').append(output.chanceBp()).append(':')
                    .append(output.role());
        }
        for (com.gtnhrts.rts.api.plan.PlanDiagnostic diagnostic : index.catalog().diagnostics()) {
            out.append("|diag:").append(diagnostic.code()).append(':')
                    .append(diagnostic.messageKey());
        }
        return digest(out.toString());
    }

    private static String stockDigest(Map<ResourceKey, Integer> stock) {
        TreeMap<String, Integer> canonical = new TreeMap<>();
        for (Map.Entry<ResourceKey, Integer> entry : stock.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) continue;
            canonical.put(entry.getKey().canonical(), entry.getValue());
        }
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Integer> entry : canonical.entrySet()) {
            out.append(entry.getKey()).append('=').append(entry.getValue()).append(';');
        }
        return digest(out.toString());
    }

    private static String digest(String text) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 8; i++) hex.append(String.format("%02x", bytes[i]));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static final class Facts {
        final long generation;
        final long worldRevision;
        final long tick;
        final boolean stockKnown;
        final Map<ResourceKey, Integer> rawStock;
        final Confidence stockConfidence;
        final String stockUnknownReason;
        final List<Station> stations;
        final boolean stationsTrusted;
        final List<String> stationStatusCodes;
        final String stationDigest;
        final String storageDigest;
        final String stationId;
        final String storageId;

        Facts(long generation, long worldRevision, long tick, boolean stockKnown,
                Map<ResourceKey, Integer> rawStock, Confidence stockConfidence,
                String stockUnknownReason, List<Station> stations, boolean stationsTrusted,
                List<String> stationStatusCodes, String stationDigest, String storageDigest,
                String stationId, String storageId) {
            this.generation = generation;
            this.worldRevision = worldRevision;
            this.tick = tick;
            this.stockKnown = stockKnown;
            this.rawStock = rawStock;
            this.stockConfidence = stockConfidence == null ? Confidence.UNKNOWN : stockConfidence;
            this.stockUnknownReason = stockUnknownReason;
            this.stations = stations;
            this.stationsTrusted = stationsTrusted;
            this.stationStatusCodes = stationStatusCodes;
            this.stationDigest = stationDigest;
            this.storageDigest = storageDigest;
            this.stationId = stationId;
            this.storageId = storageId;
        }

        /** Positive confirmed amounts with the goal key removed ("craft one more" semantics). */
        Map<ResourceKey, Integer> effectiveStock(ResourceKey goalKey) {
            LinkedHashMap<String, ResourceKey> ordered = new LinkedHashMap<>();
            for (ResourceKey key : rawStock.keySet()) {
                if (key != null && (goalKey == null || !goalKey.equals(key))) {
                    ordered.put(key.canonical(), key);
                }
            }
            List<String> keys = new ArrayList<>(ordered.keySet());
            java.util.Collections.sort(keys);
            LinkedHashMap<ResourceKey, Integer> out = new LinkedHashMap<>();
            for (String canonical : keys) {
                ResourceKey key = ordered.get(canonical);
                Integer amount = rawStock.get(key);
                if (amount != null && amount > 0) out.put(key, amount);
            }
            return out;
        }
    }
}
