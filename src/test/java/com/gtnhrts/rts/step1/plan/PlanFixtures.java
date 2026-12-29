package com.gtnhrts.rts.step1.plan;

import com.gtnhrts.rts.api.core.CommandContext;
import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.MachineCapability;
import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.automation.recipe.vanilla.RawCraftingEntry;
import com.gtnhrts.rts.automation.recipe.vanilla.VanillaCraftingIndex;
import com.gtnhrts.rts.automation.recipe.vanilla.VanillaRecipeSnapshot;
import com.gtnhrts.rts.automation.step1.contract.Step1OrderIntake;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource;
import com.gtnhrts.rts.automation.step1.contract.Step1StockSource;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanCodes;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanCommands;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanSession;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Shared headless fixtures for W4 tests: real mapper/index pipeline over fake stock/station/intake. */
final class PlanFixtures {
    static final ItemKey COBBLE = new ItemKey("minecraft:cobblestone", 0, "");
    static final ItemKey COBBLE_NBT = new ItemKey("minecraft:cobblestone", 0, "nbt:variant");
    static final ItemKey FURNACE = new ItemKey("minecraft:furnace", 0, "");
    static final ItemKey STICK = new ItemKey("minecraft:stick", 0, "");
    static final ItemKey PLANKS = new ItemKey("minecraft:planks", 2, "");
    static final String TABLE_ID = "crafting.table@0:2,64,4";
    static final String CHEST_ID = "st1:chest";
    static final WorldPos TABLE_POS = new WorldPos(0, new BlockPos(2, 64, 4));

    private PlanFixtures() {
    }

    static Observation observation(long tick, long revision) {
        return new Observation(tick, revision, "test.stock", Confidence.OBSERVED);
    }

    static VanillaRecipeSnapshot furnaceSnapshot() {
        List<List<ItemKey>> slots = List.of(
                List.of(COBBLE), List.of(COBBLE), List.of(COBBLE),
                List.of(COBBLE), List.of(), List.of(COBBLE),
                List.of(COBBLE), List.of(COBBLE), List.of(COBBLE));
        RawCraftingEntry raw = new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, 3, 3, slots,
                FURNACE, 1);
        return new VanillaRecipeSnapshot(100L, List.of(raw), List.of(), List.of(), List.of(),
                List.of(), List.of());
    }

    static RecipeId furnaceRecipeId(VanillaCraftingIndex index) {
        index.ensureLoaded(0L);
        List<com.gtnhrts.rts.api.recipe.Recipe> matches = index.recipesProducing(FURNACE);
        if (matches.isEmpty()) throw new IllegalStateException("fixture furnace recipe missing");
        return matches.get(0).id();
    }

    static Station craftingStation(long tick, long revision) {
        MachineSpec spec = new MachineSpec("crafting.table", "crafting.table",
                java.util.Set.of(RecipeKind.CRAFTING), 0, 0, false, false, 9, 1, 0, 0, 0, 0);
        MachineCapability capability = new MachineCapability(0, 0, false, java.util.Set.of(), 9, 1,
                0, 0, 0, true, java.util.Set.of("crafting.table"), Evidence.CONFIRMED);
        return new Station(new StationId(TABLE_ID), TABLE_POS, spec, capability, TriState.YES,
                TriState.YES, false, java.util.Set.of(), observation(tick, revision));
    }

    static List<Step1StationSource.StorageCatalogEntry> defaultStorage(long revision) {
        return List.of(
                new Step1StationSource.StorageCatalogEntry(CHEST_ID, "vanilla.chest", "vanilla.chest",
                        "0", 3, 64, 5, true, OptionalInt.empty(), ""),
                new Step1StationSource.StorageCatalogEntry("st1:player", "player.inventory", "player",
                        "0", 0, 64, 0, true, OptionalInt.empty(), ""));
    }

    static Step1StationSource.Snapshot stationSnapshot(long revision, long tick, List<Station> stations,
            List<Step1StationSource.StorageCatalogEntry> storage, boolean complete, List<String> codes) {
        return new Step1StationSource.Snapshot(revision, tick, observation(tick, revision),
                stations, storage, complete, codes);
    }

    static Step1StationSource.Snapshot defaultStations(long revision, long tick) {
        return stationSnapshot(revision, tick, List.of(craftingStation(tick, revision)),
                defaultStorage(revision), true, List.of());
    }

    static final class FakeClock implements Clock {
        @Override public long epochMillis() {
            return 1_000L;
        }

        @Override public long monotonicNanos() {
            return 0L;
        }
    }

    static final class FakeStock implements Step1StockSource {
        boolean known = true;
        final Map<ResourceKey, Integer> stock = new LinkedHashMap<>();
        long revision = 1L;
        Observation observation = PlanFixtures.observation(0L, 0L);
        String unknownReason = "";
        int reads;

        FakeStock with(ResourceKey key, int amount) {
            stock.put(key, amount);
            revision++;
            return this;
        }

        void replace(ResourceKey key, int amount) {
            stock.clear();
            if (amount > 0) stock.put(key, amount);
            revision++;
        }

        @Override public boolean known() {
            return known;
        }

        @Override public Map<ResourceKey, Integer> confirmedStock() {
            reads++;
            return new LinkedHashMap<>(stock);
        }

        @Override public Map<ResourceKey, Integer> playerStock() {
            return new LinkedHashMap<>(stock);
        }

        @Override public Map<ResourceKey, Integer> storageStock() {
            return Map.of();
        }

        @Override public long stockRevision() {
            return revision;
        }

        @Override public Observation observation() {
            return observation;
        }

        @Override public String unknownReasonKey() {
            return unknownReason;
        }
    }

    static final class FakeStations implements Step1StationSource {
        Step1StationSource.Snapshot snapshot;
        boolean available = true;
        List<String> fallbackCodes = List.of();

        @Override public Optional<Snapshot> snapshot() {
            return Optional.ofNullable(snapshot);
        }

        @Override public Optional<InteractionTarget> targetFor(StorageRef ref) {
            return Optional.empty();
        }

        @Override public Optional<InteractionTarget> targetFor(Station station) {
            return Optional.empty();
        }

        @Override public List<StandingSpot> standingSpots(InteractionTarget target) {
            return List.of();
        }

        @Override public Optional<com.gtnhrts.rts.api.world.WorldSnapshot> worldSnapshot() {
            return Optional.empty();
        }

        @Override public Optional<com.gtnhrts.rts.api.world.WorldPos> playerFeet() {
            return Optional.empty();
        }

        @Override public boolean available() {
            return available;
        }

        @Override public List<String> statusCodes() {
            return snapshot != null ? snapshot.statusCodes() : fallbackCodes;
        }
    }

    static final class FakeIntake implements Step1OrderIntake {
        final List<Request> requests = new ArrayList<>();
        final Map<String, Result> byKey = new LinkedHashMap<>();
        final AtomicInteger acceptCalls = new AtomicInteger();
        final AtomicInteger created = new AtomicInteger();
        volatile Result forced;
        volatile boolean explode;

        @Override public Result accept(Request request, long tick) {
            acceptCalls.incrementAndGet();
            requests.add(request);
            if (explode) throw new IllegalStateException("fake intake unavailable");
            Result override = forced;
            if (override != null) return override;
            Result existing = byKey.get(request.idempotencyKey());
            if (existing != null) return existing;
            Result result = Result.ok("task-" + (created.incrementAndGet()), tick);
            byKey.put(request.idempotencyKey(), result);
            return result;
        }
    }

    /** Mutable per-test world harness: one session, one command handler, fake world facts. */
    static final class Harness {
        final AtomicLong generation = new AtomicLong(1L);
        final AtomicLong revision = new AtomicLong(7L);
        final AtomicLong tick = new AtomicLong(100L);
        final FakeStock stock = new FakeStock();
        final FakeStations stations = new FakeStations();
        final FakeIntake intake = new FakeIntake();
        final AtomicReference<VanillaRecipeSnapshot> scannerSnapshot =
                new AtomicReference<>(furnaceSnapshot());
        final AtomicReference<RecipePlanSession> current = new AtomicReference<>();
        final RecipePlanCommands commands;
        final RecipeId furnaceId;
        final RecipePlanSession firstSession;
        private final AtomicInteger ids = new AtomicInteger();

        Harness() {
            this(true, 200);
        }

        Harness(boolean withIntake, int maxPreviewAgeTicks) {
            stock.replace(COBBLE, 8);
            stock.observation = observation(100L, 7L);
            stations.snapshot = defaultStations(7L, 100L);
            RecipePlanSession session = new RecipePlanSession("world:test", generation::get,
                    revision::get, tick::get, new FakeClock(), stations, stock,
                    withIntake ? intake : null,
                    ctx -> scannerSnapshot.get(), null, null, maxPreviewAgeTicks);
            firstSession = session;
            current.set(session);
            commands = new RecipePlanCommands(current::get);
            furnaceId = furnaceRecipeId(session.recipeIndex());
        }

        RecipePlanSession session() {
            return current.get();
        }

        void refreshStations() {
            stations.snapshot = stationSnapshot(revision.get(), tick.get(),
                    List.of(craftingStation(tick.get(), revision.get())), defaultStorage(revision.get()),
                    true, List.of());
        }

        CommandId newId() {
            return CommandId.of(new UUID(0L, ids.incrementAndGet()));
        }

        CommandResult preview(Map<String, String> args, Map<String, String> attrs) {
            CommandId id = newId();
            return commands.execute(new CommandContext(id, CommandOrigin.PLAYER_UI, "ui", tick.get(),
                    attrs), new RtsCommand(id, RecipePlanCodes.COMMAND_PREVIEW, args,
                    CommandOrigin.PLAYER_UI, "ui"));
        }

        CommandResult previewReady() {
            return preview(Map.of(RecipePlanCodes.ARG_RECIPE_KEY, furnaceId.canonical()),
                    Map.of(RecipePlanCodes.ATTR_DRY_RUN, "true"));
        }

        CommandResult order(String planId, Map<String, String> extraArgs, Map<String, String> attrs,
                CommandOrigin origin) {
            Map<String, String> args = new LinkedHashMap<>();
            args.put(RecipePlanCodes.ARG_PLAN_ID, planId);
            args.put(RecipePlanCodes.ARG_RECIPE_KEY, furnaceId.canonical());
            args.putAll(extraArgs);
            CommandId id = newId();
            return commands.execute(new CommandContext(id, origin, "ui", tick.get(), attrs),
                    new RtsCommand(id, RecipePlanCodes.COMMAND_ORDER, args, origin, "ui"));
        }

        CommandResult order(String planId, String... extra) {
            Map<String, String> extraArgs = new LinkedHashMap<>();
            for (int i = 0; i + 1 < extra.length; i += 2) extraArgs.put(extra[i], extra[i + 1]);
            return order(planId, extraArgs, Map.of(RecipePlanCodes.ATTR_CONFIRM_TOKEN, "token-1"),
                    CommandOrigin.PLAYER_UI);
        }

        static String planId(CommandResult result) {
            return result.data().get(RecipePlanCodes.DATA_PLAN_ID);
        }

        static PlanId planIdValue(CommandResult result) {
            return new PlanId(planId(result));
        }
    }
}
