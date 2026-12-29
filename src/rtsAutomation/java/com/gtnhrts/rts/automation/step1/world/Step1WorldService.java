package com.gtnhrts.rts.automation.step1.world;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.interact.ReachPolicy;
import com.gtnhrts.rts.autocore.storage.registry.CatalogPolicy;
import com.gtnhrts.rts.autocore.storage.registry.StorageCatalog;
import com.gtnhrts.rts.autocore.storage.registry.StorageCategory;
import com.gtnhrts.rts.autocore.storage.registry.UnknownStorageAccess;
import com.gtnhrts.rts.automation.interact.target.DefaultTargetResolver;
import com.gtnhrts.rts.automation.interact.target.P029TargetShapeSource;
import com.gtnhrts.rts.automation.interact.target.TargetResolvePolicy;
import com.gtnhrts.rts.automation.interact.window.StorageWindowDirectory;
import com.gtnhrts.rts.automation.machine.MachineCatalogTable;
import com.gtnhrts.rts.automation.machine.MachineProbe;
import com.gtnhrts.rts.automation.machine.ProbeResult;
import com.gtnhrts.rts.automation.machine.StationScanContext;
import com.gtnhrts.rts.automation.machine.StationScanResult;
import com.gtnhrts.rts.automation.machine.StationScanner;
import com.gtnhrts.rts.automation.machine.StationSnapshot;
import com.gtnhrts.rts.automation.machine.StationSnapshotCache;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource;
import com.gtnhrts.rts.automation.storage.registry.DiscoveryResult;
import com.gtnhrts.rts.automation.storage.registry.StorageDiscoveryService;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaKind;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaStorageIds;
import com.gtnhrts.rts.automation.world.BlockStateKeys;
import com.gtnhrts.rts.automation.world.RawBlock;
import com.gtnhrts.rts.automation.world.RawPlayer;
import com.gtnhrts.rts.automation.world.WorldCollisionQueryImpl;
import com.gtnhrts.rts.automation.world.WorldEntityQueryImpl;
import com.gtnhrts.rts.automation.world.WorldQueryPolicy;
import com.gtnhrts.rts.automation.world.WorldReadSource;
import com.gtnhrts.rts.automation.world.WorldRevisionTracker;
import com.gtnhrts.rts.core.runtime.TickListener;
import com.gtnhrts.rts.core.runtime.TickPipeline;
import com.gtnhrts.rts.core.runtime.Ticker;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * W2 world-scoped, main-thread read-only station/storage discovery service.
 *
 * <h2>What it does</h2>
 * On {@link #refresh()} it (1) reads the local player and takes one bounded {@link ViewScope}
 * snapshot around the player's feet (no chunk forcing), (2) runs {@link StorageDiscoveryService}
 * over the same scope/tick to classify nearby vanilla containers and unknown inventory-like tiles,
 * (3) runs a block-station scan ({@link StationScanner} with a probe that never touches tile
 * entities) for {@code crafting.table} and {@code vanilla.furnace}, and (4) publishes a
 * {@link Step1StationSource.Snapshot} with stable {@code StorageRef} mappings, clickable targets,
 * lazily cached standing spots and world revision/tick/observation facts. It never opens a
 * container, reads item counts, clicks, moves or writes the world.
 *
 * <h2>Storage identity</h2>
 * Block containers use {@link VanillaStorageIds#encodeBlock} with {@link #scopeKey()} (a stable
 * per-world-session token derived from {@link WorldReadSource#worldIdentity()}); providerId and
 * contract {@code kind} both equal {@link VanillaKind#containerType()}. A two-block chest /
 * trapped-chest discovery entry is remapped to {@code vanilla.double_chest} (anchor = lowest
 * position); W1's container lookup still verifies DOUBLE_CHEST before any click. The player
 * inventory entry is informational only ({@code providerId=player.inventory}, discovery opaque id,
 * no target). Unsupported/unknown entries keep their discovery id, {@code reachable=false} and a
 * reason key; they are never treated as targetable. {@link #targetFor(StorageRef)} accepts the
 * frozen P043 flow token {@code "container"} as a generic alias for the decoded block kind's
 * {@code vanilla.*} provider; the id, scope, kind, catalog, live-block and standing checks are not
 * relaxed.
 *
 * <h2>Reachability semantics</h2>
 * {@code StorageCatalogEntry.reachable} is only true when a clickable target mapping exists and
 * the block is loaded and matches the expected vanilla block. Local reach is verified eagerly for
 * block stations (stations without a standing spot are not exposed in {@code stations()}) and for
 * the nearest {@link #setMaxReachPrechecks(int) reach prechecks} storage targets; targets beyond the
 * precheck budget stay block-mapped ({@code reachable=true}) and are verified lazily by
 * {@link #targetFor(StorageRef)} / {@link #standingSpots(InteractionTarget)}, which live-check the
 * target block and cache successful standing spots for the current observation. A target that is
 * absent/unloaded/replaced yields a definite empty result and reason; nothing is guessed. No
 * container content is read or cached here (counts remain unknown until W3's real window read).
 *
 * <h2>Status / availability</h2>
 * {@link #available()} is true only after a complete, trusted scan of the current world identity
 * (no unloaded cells, no truncation). {@link #statusCodes()} carries the bounded
 * {@link Step1WorldStatus} codes: unscanned/unloaded/not-reachable/unknown/limit. A failed refresh
 * clears the published snapshot and reports {@link Step1WorldStatus#UNKNOWN} instead of exposing an
 * empty-but-successful catalog. Staleness is visible via the snapshot's {@code worldRevision}
 * versus {@link WorldQuery#revision()}; {@link #onTick(long)} refreshes when the revision or world
 * identity changes or when the refresh interval elapses.
 *
 * <h2>World scope</h2>
 * Everything is single-world and single-thread; {@link #dispose()} clears state and removes the
 * tick listener. A different world identity invalidates old refs, and refresh never reuses facts
 * across worlds.
 */
public final class Step1WorldService implements Step1StationSource, TickListener {

    public static final String LISTENER_NAME = "automation.step1.world";
    public static final int DEFAULT_RADIUS = 8;
    public static final int MAX_RADIUS = 16;
    public static final long TARGET_MAX_REACH_MM = 4500L;
    public static final int DEFAULT_REFRESH_INTERVAL_TICKS = 10;
    public static final int DEFAULT_MAX_STATION_CHECKS = 32;
    public static final int DEFAULT_MAX_REACH_PRECHECKS = 16;
    public static final int MAX_REACH_PRECHECKS = 64;
    public static final int MAX_STATION_CHECKS = 64;
    /** Minimum ticks between two revision-triggered rescans (interval refresh is unaffected). */
    public static final int MIN_REVISION_REFRESH_TICKS = 5;

    private static final String SESSION = "step1-world";
    /**
     * Generic container provider token produced by P043 {@code StorageFlowOrchestrator.ref()} for
     * {@code Source.CONTAINER} snapshots. The flow plan endpoints are passed unchanged to
     * {@code WindowExecutor.openStorage}, so this alias is accepted in addition to the decoded
     * kind's own {@code vanilla.*} provider; the decoded id/scope/kind/catalog checks are unchanged.
     */
    public static final String GENERIC_CONTAINER_PROVIDER = "container";
    private static final String REASON_ABSENT = "RTS-INT-001";
    private static final String REASON_MISMATCH = "RTS-INT-005";
    private static final String REASON_STALE = "RTS-INT-007";
    private static final String REASON_UNKNOWN = "RTS-RES-003";
    private static final int MAX_REFRESH_INTERVAL_TICKS = 200;

    private enum TargetKind {
        CHEST("vanilla.chest", Set.of("minecraft:chest")),
        TRAPPED_CHEST("vanilla.trapped_chest", Set.of("minecraft:trapped_chest")),
        DOUBLE_CHEST("vanilla.double_chest", Set.of("minecraft:chest", "minecraft:trapped_chest")),
        HOPPER("vanilla.hopper", Set.of("minecraft:hopper")),
        FURNACE("vanilla.furnace", Set.of("minecraft:furnace", "minecraft:lit_furnace")),
        CRAFTING_TABLE("vanilla.crafting_table", Set.of("minecraft:crafting_table"));

        final String expectedType;
        final Set<String> blockIds;

        TargetKind(String expectedType, Set<String> blockIds) {
            this.expectedType = expectedType;
            this.blockIds = blockIds;
        }

        boolean matches(String blockId) {
            return blockId != null && blockIds.contains(blockId);
        }
    }

    private enum BlockState {
        MATCH, ABSENT, UNLOADED, MISMATCH, ERROR
    }

    private record StandingKey(WorldPos pos, BlockFace face, String expectedType) {
        static StandingKey of(InteractionTarget target) {
            return new StandingKey(target.pos(), target.face(), target.expectedType());
        }
    }

    private record StationCandidate(Station station, TargetKind kind, long distanceSq) {
    }

    private record StationSlot(Station station, InteractionTarget target, TargetKind kind) {
    }

    private static final class TargetSlot {
        final WorldPos pos;
        final TargetKind kind;
        final String expectedType;
        EntryState storage;
        String stationId;

        TargetSlot(WorldPos pos, TargetKind kind) {
            this.pos = pos;
            this.kind = kind;
            this.expectedType = kind.expectedType;
        }
    }

    private static final class EntryState {
        final String storageId;
        final String providerId;
        final String kindToken;
        final String dimKey;
        final int x;
        final int y;
        final int z;
        final WorldPos pos;
        final TargetKind targetKind;
        final boolean targetable;
        boolean reachable;
        String reasonKey;

        EntryState(String storageId, String providerId, String kindToken, String dimKey, int x, int y, int z,
                WorldPos pos, TargetKind targetKind, boolean targetable, boolean reachable, String reasonKey) {
            this.storageId = storageId;
            this.providerId = providerId;
            this.kindToken = kindToken;
            this.dimKey = dimKey;
            this.x = x;
            this.y = y;
            this.z = z;
            this.pos = pos;
            this.targetKind = targetKind;
            this.targetable = targetable;
            this.reachable = reachable;
            this.reasonKey = reasonKey;
        }
    }

    private static final class State {
        final String scopeToken;
        final long revision;
        final long tick;
        final boolean trusted;
        final boolean catalogPartial;
        final boolean catalogTruncated;
        final boolean stationsTruncated;
        final boolean furnaceStationsTruncated;
        final boolean reachLimited;
        final boolean complete;
        final WorldSnapshot snapshot;
        final List<Station> stations;
        final Map<String, StationSlot> stationById;
        final List<EntryState> entries;
        final Map<String, EntryState> entriesById;
        final Map<WorldPos, TargetSlot> targets;
        final DefaultTargetResolver resolver;
        final Map<StandingKey, List<StandingSpot>> standingCache = new LinkedHashMap<>();
        final Set<String> unreachableStations = new LinkedHashSet<>();
        int rejectedStations;

        State(String scopeToken, WorldSnapshot snapshot, boolean trusted, boolean catalogPartial,
                boolean catalogTruncated, boolean stationsTruncated, boolean furnaceStationsTruncated,
                boolean reachLimited, List<Station> stations, Map<String, StationSlot> stationById,
                List<EntryState> entries, Map<String, EntryState> entriesById,
                Map<WorldPos, TargetSlot> targets, DefaultTargetResolver resolver,
                int rejectedStations) {
            this.scopeToken = scopeToken;
            this.snapshot = snapshot;
            this.revision = snapshot.revision();
            this.tick = snapshot.tick();
            this.trusted = trusted;
            this.catalogPartial = catalogPartial;
            this.catalogTruncated = catalogTruncated;
            this.stationsTruncated = stationsTruncated;
            this.furnaceStationsTruncated = furnaceStationsTruncated;
            this.reachLimited = reachLimited;
            this.complete = trusted && !catalogPartial && !catalogTruncated && !stationsTruncated;
            this.stations = List.copyOf(stations);
            this.stationById = stationById;
            this.entries = entries;
            this.entriesById = entriesById;
            this.targets = targets;
            this.resolver = resolver;
            this.rejectedStations = rejectedStations;
        }

        boolean anyUnreachable() {
            if (rejectedStations > 0 || !unreachableStations.isEmpty()) {
                return true;
            }
            for (EntryState entry : entries) {
                if (entry.targetable && !entry.reachable) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final class ScanAbort extends RuntimeException {
        final String reason;

        ScanAbort(String reason) {
            super(reason, null, false, false);
            this.reason = reason;
        }
    }

    private final WorldQuery world;
    private final WorldReadSource readSource;
    private final StorageDiscoveryService discovery;
    private final Ticker ticker;
    private final DiagnosticSink diagnostics;
    private final int radius;
    private final CatalogPolicy discoveryPolicy;
    private final P029TargetShapeSource shapeSource;
    private final StationScanner scanner;
    private final StorageWindowDirectory directory;
    private final MachineProbe blockOnlyProbe = pos -> ProbeResult.failed(pos, "block_only_scanner");

    private State state;
    private Snapshot published;
    private boolean disposed;
    private boolean lastFailure;
    private long lastAttemptTick = -1L;
    private int refreshIntervalTicks = DEFAULT_REFRESH_INTERVAL_TICKS;
    private int maxReachPrechecks = DEFAULT_MAX_REACH_PRECHECKS;
    private int maxStationChecks = DEFAULT_MAX_STATION_CHECKS;
    private TickPipeline attachedPipeline;

    public Step1WorldService(WorldQuery world, WorldReadSource readSource, StorageDiscoveryService discovery,
            Ticker ticker, DiagnosticSink diagnostics) {
        this(world, readSource, discovery, ticker, diagnostics, DEFAULT_RADIUS);
    }

    /**
     * @param radius bounded scan radius around the player's feet, 0..{@link #MAX_RADIUS}; default 8
     */
    public Step1WorldService(WorldQuery world, WorldReadSource readSource, StorageDiscoveryService discovery,
            Ticker ticker, DiagnosticSink diagnostics, int radius) {
        this.world = Objects.requireNonNull(world, "world");
        this.readSource = Objects.requireNonNull(readSource, "readSource");
        this.discovery = Objects.requireNonNull(discovery, "discovery");
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        if (radius < 0 || radius > MAX_RADIUS) {
            throw new IllegalArgumentException("radius must be in [0," + MAX_RADIUS + "]");
        }
        this.radius = radius;
        this.discoveryPolicy = discoveryPolicy(radius);
        this.shapeSource = new P029TargetShapeSource(
                new WorldCollisionQueryImpl(readSource, new WorldRevisionTracker(), WorldQueryPolicy.standard(),
                        diagnostics),
                new WorldEntityQueryImpl(readSource, new WorldRevisionTracker(), WorldQueryPolicy.standard(),
                        diagnostics));
        this.scanner = new StationScanner(world, blockOnlyProbe, new StationSnapshotCache());
        this.directory = this::targetFor;
    }

    /** Default-radius (8) factory. */
    public static Step1WorldService create(WorldQuery world, WorldReadSource readSource,
            StorageDiscoveryService discovery, Ticker ticker, DiagnosticSink diagnostics) {
        return new Step1WorldService(world, readSource, discovery, ticker, diagnostics, DEFAULT_RADIUS);
    }

    private static CatalogPolicy discoveryPolicy(int radius) {
        CatalogPolicy standard = CatalogPolicy.standard();
        if (radius <= standard.scanRadius()) {
            return standard;
        }
        // Same bounded limits as standard, but the discovery view must equal the service view so the
        // world revision observed by snapshot/discovery/station scan stays consistent.
        return new CatalogPolicy(radius, standard.maxCandidates(), standard.maxEntries(),
                standard.includePlayerInventory(), EnumSet.allOf(StorageCategory.class),
                UnknownStorageAccess.READ_ONLY, Set.of());
    }

    // ------------------------------------------------------------------ lifecycle / W7 wiring

    /**
     * Marks the service active and performs an initial refresh. Idempotent; never throws for world
     * failures (they are recorded as {@link Step1WorldStatus#UNKNOWN}).
     */
    public boolean install() {
        disposed = false;
        lastAttemptTick = -1L;
        return refresh();
    }

    /**
     * Convenience for W7: the service is a {@link TickListener} named {@link #LISTENER_NAME}; this
     * adds it to the pipeline (at most once) and calls {@link #install()}.
     */
    public boolean install(TickPipeline pipeline) {
        Objects.requireNonNull(pipeline, "pipeline");
        if (attachedPipeline != pipeline) {
            pipeline.add(this);
            attachedPipeline = pipeline;
        }
        return install();
    }

    /**
     * Full synchronous rescan on the caller (main) thread. Never throws for world/read failures: a
     * failure clears the published state and reports {@link Step1WorldStatus#UNKNOWN}. Returns
     * whether the resulting observation is complete (same as {@link #available()} right after).
     */
    public boolean refresh() {
        if (disposed) {
            return false;
        }
        lastAttemptTick = safeTick();
        final State next;
        try {
            next = scan();
        } catch (ScanAbort abort) {
            fail(abort.reason);
            return false;
        } catch (RuntimeException failure) {
            fail("exception");
            return false;
        }
        state = next;
        lastFailure = false;
        republish();
        return next.complete;
    }

    /** Clears all world facts and detaches from the tick pipeline; no cross-world cache survives. */
    public void dispose() {
        disposed = true;
        state = null;
        published = null;
        lastFailure = false;
        lastAttemptTick = -1L;
        TickPipeline pipeline = attachedPipeline;
        attachedPipeline = null;
        if (pipeline != null) {
            try {
                pipeline.remove(LISTENER_NAME);
            } catch (RuntimeException ignored) {
                // Pipeline dispatch/reentrancy: the listener is a no-op while disposed anyway.
            }
        }
    }

    /** True after {@link #dispose()} until the next {@link #install()}. */
    public boolean disposed() {
        return disposed;
    }

    public int radius() {
        return radius;
    }

    public int refreshIntervalTicks() {
        return refreshIntervalTicks;
    }

    /** Refresh cadence for {@link #onTick(long)}; 1..200 ticks. */
    public void setRefreshIntervalTicks(int ticks) {
        if (ticks < 1 || ticks > MAX_REFRESH_INTERVAL_TICKS) {
            throw new IllegalArgumentException("refresh interval must be in [1," + MAX_REFRESH_INTERVAL_TICKS + "]");
        }
        this.refreshIntervalTicks = ticks;
    }

    public int maxReachPrechecks() {
        return maxReachPrechecks;
    }

    /** Number of nearest storage targets verified at refresh; 0 disables eager verification. */
    public void setMaxReachPrechecks(int count) {
        if (count < 0 || count > MAX_REACH_PRECHECKS) {
            throw new IllegalArgumentException("reach prechecks must be in [0," + MAX_REACH_PRECHECKS + "]");
        }
        this.maxReachPrechecks = count;
    }

    public int maxStationChecks() {
        return maxStationChecks;
    }

    /** Maximum block-station candidates verified per refresh; 1..{@link #MAX_STATION_CHECKS}. */
    public void setMaxStationChecks(int count) {
        if (count < 1 || count > MAX_STATION_CHECKS) {
            throw new IllegalArgumentException("station checks must be in [1," + MAX_STATION_CHECKS + "]");
        }
        this.maxStationChecks = count;
    }

    // ------------------------------------------------------------------ tick

    @Override
    public String name() {
        return LISTENER_NAME;
    }

    @Override
    public void onTick(long tick) {
        if (disposed) {
            return;
        }
        long now = safeTick();
        State current = state;
        boolean due;
        if (current == null) {
            due = lastAttemptTick < 0L || now - lastAttemptTick >= refreshIntervalTicks;
        } else {
            due = now - lastAttemptTick >= refreshIntervalTicks;
            if (!due) {
                // A foreign-scope snapshot (navigation, tools) can bump the shared revision even
                // without a world change; refresh on a real revision change but not more often
                // than MIN_REVISION_REFRESH_TICKS so revision noise cannot cause a scan per tick.
                due = revisionChanged(current)
                        && now - lastAttemptTick >= MIN_REVISION_REFRESH_TICKS;
            }
            if (!due) {
                try {
                    due = !currentScopeToken().equals(current.scopeToken);
                } catch (RuntimeException unavailable) {
                    due = true;
                }
            }
        }
        if (due) {
            refresh();
        }
    }

    /** Convenience overload using the injected {@link Ticker}. */
    public void onTick() {
        onTick(safeTick());
    }

    private boolean revisionChanged(State current) {
        try {
            return world.revision() != current.revision;
        } catch (RuntimeException unavailable) {
            return true;
        }
    }

    private long safeTick() {
        try {
            return Math.max(0L, ticker.tick());
        } catch (RuntimeException unavailable) {
            return 0L;
        }
    }

    // ------------------------------------------------------------------ Step1StationSource

    @Override
    public Optional<Snapshot> snapshot() {
        return Optional.ofNullable(published);
    }

    @Override
    public Optional<WorldSnapshot> worldSnapshot() {
        State current = state;
        return current == null ? Optional.empty() : Optional.of(current.snapshot);
    }

    @Override
    public Optional<WorldPos> playerFeet() {
        State current = state;
        return current == null ? Optional.empty() : Optional.of(current.snapshot.player().feet());
    }

    @Override
    public boolean available() {
        State current = state;
        if (current == null || !current.complete) {
            return false;
        }
        try {
            String currentScope = currentScopeToken();
            return !currentScope.isEmpty() && currentScope.equals(current.scopeToken);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    @Override
    public List<String> statusCodes() {
        State current = state;
        if (current == null) {
            return List.of(lastFailure ? Step1WorldStatus.UNKNOWN : Step1WorldStatus.NOT_SCANNED);
        }
        return computeStatusCodes(current);
    }

    /**
     * Stable per-world-session token used by {@link VanillaStorageIds}; empty when no world identity
     * is available. W3 uses the same token to encode the real player storage ref.
     */
    public String scopeKey() {
        String current = currentScopeToken();
        if (!current.isEmpty()) {
            return current;
        }
        State snapshot = state;
        return snapshot == null ? "" : snapshot.scopeToken;
    }

    /** Storage directory for W1's {@code WindowExecutor}; delegates to {@link #targetFor(StorageRef)}. */
    public StorageWindowDirectory windowDirectory() {
        return directory;
    }

    /**
     * Usable block stations of the current observation (crafting.table nearest-first, then
     * vanilla.furnace), same list as {@code snapshot().stations()}; empty when unscanned, failed or
     * observed in a different world. Mirrors the {@code stations()} entry from the step-1 design so
     * W5 can resolve a station id without unwrapping the snapshot.
     */
    public List<Station> stations() {
        State current = state;
        if (current == null) {
            return List.of();
        }
        String currentScope = currentScopeToken();
        if (currentScope.isEmpty() || !currentScope.equals(current.scopeToken)) {
            return List.of();
        }
        return current.stations;
    }

    @Override
    public Optional<InteractionTarget> targetFor(StorageRef ref) {
        State current = state;
        if (current == null || ref == null || ref.id() == null) {
            return Optional.empty();
        }
        final Optional<VanillaStorageIds.Decoded> decoded;
        try {
            decoded = VanillaStorageIds.decode(ref.id());
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
        if (decoded == null || decoded.isEmpty()) {
            return Optional.empty();
        }
        if (!(decoded.get() instanceof VanillaStorageIds.BlockKey key)) {
            return Optional.empty(); // player inventory is not a clickable block target
        }
        String currentScope = currentScopeToken();
        if (currentScope.isEmpty() || !currentScope.equals(current.scopeToken)
                || !currentScope.equals(key.scopeKey())) {
            return Optional.empty(); // different world/session or stale scope: never reuse
        }
        VanillaKind kind = key.kind();
        boolean providerAccepted = kind.providerId().equals(ref.providerId())
                || GENERIC_CONTAINER_PROVIDER.equals(ref.providerId());
        if (kind == VanillaKind.PLAYER || !providerAccepted) {
            return Optional.empty();
        }
        WorldPos pos = new WorldPos(key.dimension(), new BlockPos(key.x(), key.y(), key.z()));
        EntryState entry = current.entriesById.get(ref.id().value());
        if (entry == null || !entry.targetable || !entry.pos.equals(pos)) {
            return Optional.empty(); // not in the current catalog: removed, unsupported or wrong kind
        }
        TargetSlot slot = current.targets.get(pos);
        if (slot == null || !slot.expectedType.equals(kind.containerType())) {
            markUnreachable(current, slot, REASON_MISMATCH);
            return Optional.empty();
        }
        InteractionTarget target = targetFor(slot);
        if (!verifyAndReach(current, slot, target)) {
            return Optional.empty();
        }
        return Optional.of(target);
    }

    @Override
    public Optional<InteractionTarget> targetFor(Station station) {
        State current = state;
        if (current == null || station == null || station.spec() == null) {
            return Optional.empty();
        }
        String currentScope = currentScopeToken();
        if (currentScope.isEmpty() || !currentScope.equals(current.scopeToken)) {
            return Optional.empty();
        }
        StationSlot slot = current.stationById.get(station.id().value());
        if (slot == null) {
            return Optional.empty(); // not an exposed usable station in the current observation
        }
        if (!slot.station.pos().equals(station.pos())
                || !slot.station.spec().machineGroup().equals(station.spec().machineGroup())) {
            return Optional.empty();
        }
        TargetKind kind = slot.kind;
        TargetSlot targetSlot = current.targets.get(slot.station.pos());
        if (targetSlot == null || !kind.expectedType.equals(targetSlot.expectedType)) {
            return Optional.empty();
        }
        if (!verifyAndReach(current, targetSlot, slot.target)) {
            return Optional.empty();
        }
        return Optional.of(slot.target);
    }

    @Override
    public List<StandingSpot> standingSpots(InteractionTarget target) {
        State current = state;
        if (current == null || target == null || target.pos() == null) {
            return List.of();
        }
        String currentScope = currentScopeToken();
        if (currentScope.isEmpty() || !currentScope.equals(current.scopeToken)) {
            return List.of();
        }
        TargetSlot slot = current.targets.get(target.pos());
        if (slot == null || !slot.expectedType.equals(target.expectedType())) {
            return List.of(); // unknown/foreign target: never invent a stand
        }
        if (!verifyAndReach(current, slot, target)) {
            return List.of();
        }
        return computeStanding(current, target, null);
    }

    // ------------------------------------------------------------------ scan

    private State scan() {
        String scopeToken = currentScopeToken();
        if (scopeToken.isEmpty()) {
            throw new ScanAbort("no-world");
        }
        RawPlayer raw = readPlayer();
        if (raw == null) {
            throw new ScanAbort("no-player");
        }
        int dimension = raw.feet().dimension();
        if (dimension != raw.eye().dimension()) {
            throw new ScanAbort("dimension-mismatch");
        }
        try {
            if (readSource.dimension() != dimension) {
                throw new ScanAbort("dimension-mismatch");
            }
        } catch (ScanAbort abort) {
            throw abort;
        } catch (RuntimeException unavailable) {
            throw new ScanAbort("dimension-unavailable");
        }
        WorldPos center = raw.feet();
        WorldSnapshot snapshot = null;
        ViewScope scope = null;
        // One retry if the player stepped between readPlayer() and the snapshot: keep the scan
        // centered on the observed feet so targets and coverage describe the same place.
        for (int attempt = 0; attempt < 2; attempt++) {
            scope = new ViewScope(dimension, center, radius);
            snapshot = world.snapshot(scope);
            if (snapshot == null) {
                throw new ScanAbort("snapshot-null");
            }
            if (snapshot.dimension() != dimension || snapshot.player() == null
                    || snapshot.player().feet().dimension() != dimension) {
                throw new ScanAbort("snapshot-mismatch");
            }
            if (snapshot.player().feet().pos().equals(center.pos())) {
                break;
            }
            center = snapshot.player().feet();
        }
        if (snapshot == null || scope == null) {
            throw new ScanAbort("snapshot-null");
        }
        final long revision = snapshot.revision();
        final long tick = snapshot.tick();

        DiscoveryResult discoveryResult = discovery.discover(scope, discoveryPolicy, tick);
        StorageCatalog catalog = discoveryResult == null ? null : discoveryResult.catalog();
        if (catalog == null || catalog.worldRevision() != revision || catalog.dimension() != dimension) {
            throw new ScanAbort("discovery-mismatch");
        }
        StationScanResult scanResult = scanner.scan(new StationScanContext(scope, tick,
                MachineCatalogTable.catalog(), StationScanContext.DEFAULT_MAX_STATIONS));
        StationSnapshot stationSnapshot = scanResult == null ? null : scanResult.snapshot();
        if (stationSnapshot == null || stationSnapshot.worldRevision() != revision) {
            throw new ScanAbort("station-mismatch");
        }

        boolean trusted = snapshot.observation().confidence() == Confidence.OBSERVED
                || snapshot.observation().confidence() == Confidence.CONFIRMED;
        Map<BlockPos, BlockView> blockByPos = new LinkedHashMap<>();
        for (BlockView block : snapshot.blocks()) {
            if (block != null) {
                blockByPos.put(block.pos(), block);
            }
        }

        Map<WorldPos, TargetSlot> targets = new LinkedHashMap<>();
        List<EntryState> entries = new ArrayList<>();
        Map<String, EntryState> entriesById = new LinkedHashMap<>();
        for (com.gtnhrts.rts.autocore.storage.registry.StorageCatalogEntry catalogEntry
                : catalog.entries()) {
            EntryState entry = mapEntry(catalogEntry, dimension, scopeToken, blockByPos, targets);
            entries.add(entry);
            entriesById.put(entry.storageId, entry);
        }

        DefaultTargetResolver resolver = resolverFor(targets);
        Map<StandingKey, List<StandingSpot>> standingCache = new LinkedHashMap<>();
        Set<StandingKey> failedCache = new LinkedHashSet<>();

        // Block stations: only crafting.table + vanilla.furnace are first-step targets; others
        // (cauldron, water.source, nasa.workbench, machines) are out of scope and stay hidden.
        List<StationCandidate> candidates = new ArrayList<>();
        WorldPos feet = snapshot.player().feet();
        for (Station station : stationSnapshot.stations()) {
            TargetKind kind = stationKind(station);
            if (kind == null || station.pos() == null || station.pos().dimension() != dimension) {
                continue;
            }
            candidates.add(new StationCandidate(station, kind,
                    distanceSq(feet.pos(), station.pos().pos())));
        }
        candidates.sort(Comparator
                .comparingInt((StationCandidate c) -> c.kind == TargetKind.CRAFTING_TABLE ? 0 : 1)
                .thenComparingLong(StationCandidate::distanceSq)
                .thenComparingInt(c -> c.station.pos().pos().x())
                .thenComparingInt(c -> c.station.pos().pos().y())
                .thenComparingInt(c -> c.station.pos().pos().z())
                .thenComparing(c -> c.station.id().value()));

        List<Station> exposed = new ArrayList<>();
        Map<String, StationSlot> stationById = new LinkedHashMap<>();
        boolean stationsTruncated = stationSnapshot.truncated();
        boolean furnaceStationsTruncated = false;
        int rejectedStations = 0;
        int checkedStations = 0;
        for (StationCandidate candidate : candidates) {
            if (checkedStations >= maxStationChecks) {
                if (candidate.kind == TargetKind.CRAFTING_TABLE) {
                    stationsTruncated = true;
                } else {
                    furnaceStationsTruncated = true;
                }
                continue;
            }
            checkedStations++;
            WorldPos pos = candidate.station.pos();
            BlockView block = blockByPos.get(pos.pos());
            if (block == null || !block.loaded() || !candidate.kind.matches(block.blockId())) {
                rejectedStations++;
                continue;
            }
            TargetSlot slot = targets.get(pos);
            if (slot != null && !slot.expectedType.equals(candidate.kind.expectedType)) {
                rejectedStations++;
                continue;
            }
            // The P040 type classifier resolves expected types from the live target map, so the
            // candidate slot must be present before standing spots can be computed; a rejected
            // station (no stand) removes the slot it created again.
            boolean created = false;
            if (slot == null) {
                slot = new TargetSlot(pos, candidate.kind);
                targets.put(pos, slot);
                created = true;
            }
            InteractionTarget target = new InteractionTarget(pos, BlockFace.UP,
                    candidate.kind.expectedType, Set.of(), TARGET_MAX_REACH_MM);
            List<StandingSpot> spots = computeStanding(snapshot, resolver, standingCache, failedCache,
                    target);
            if (spots.isEmpty()) {
                rejectedStations++; // blocked/too far: never expose an unusable workbench
                if (created) {
                    targets.remove(pos);
                }
                continue;
            }
            slot.stationId = candidate.station.id().value();
            stationById.put(candidate.station.id().value(),
                    new StationSlot(candidate.station, target, candidate.kind));
            exposed.add(candidate.station);
        }

        // Eager reach prechecks for the nearest storage targets; farther targets are verified lazily.
        boolean reachLimited = false;
        List<EntryState> precheck = new ArrayList<>();
        for (EntryState entry : entries) {
            if (entry.targetable && entry.reachable) {
                precheck.add(entry);
            }
        }
        precheck.sort(Comparator
                .comparingLong((EntryState e) -> distanceSq(feet.pos(), e.pos.pos()))
                .thenComparingInt(e -> e.x)
                .thenComparingInt(e -> e.y)
                .thenComparingInt(e -> e.z)
                .thenComparing(e -> e.storageId));
        int prechecked = 0;
        for (EntryState entry : precheck) {
            if (maxReachPrechecks <= 0) {
                break; // eager reach verification disabled: every target stays lazy
            }
            if (prechecked >= maxReachPrechecks) {
                // Bounded verification: farther targets keep their block-level mapping and are
                // verified lazily by targetFor()/standingSpots(); the limit is reported as an
                // advisory status so a large storage room stays usable (W3 checks every opened
                // container through targetFor(), W5/W4 use targetFor before acting).
                reachLimited = true;
                continue;
            }
            TargetSlot slot = targets.get(entry.pos);
            if (slot == null) {
                continue;
            }
            prechecked++;
            InteractionTarget target = new InteractionTarget(entry.pos, BlockFace.UP,
                    slot.expectedType, Set.of(), TARGET_MAX_REACH_MM);
            List<StandingSpot> spots = computeStanding(snapshot, resolver, standingCache, failedCache,
                    target);
            if (spots.isEmpty()) {
                entry.reachable = false;
                entry.reasonKey = Step1WorldStatus.NOT_REACHABLE;
            } else {
                entry.reachable = true;
                entry.reasonKey = "";
            }
        }

        State next = new State(scopeToken, snapshot, trusted, catalog.partialCoverage(),
                catalog.truncated(), stationsTruncated, furnaceStationsTruncated, reachLimited,
                exposed, stationById, entries, entriesById, targets, resolver, rejectedStations);
        next.standingCache.putAll(standingCache);
        return next;
    }

    private DefaultTargetResolver resolverFor(Map<WorldPos, TargetSlot> targets) {
        return new DefaultTargetResolver(TargetResolvePolicy.of(shapeSource, (view, pos) -> {
            if (view == null || pos == null) {
                return Optional.empty();
            }
            TargetSlot slot = targets.get(new WorldPos(view.dimension(), pos));
            return slot == null ? Optional.empty() : Optional.of(slot.expectedType);
        }, ReachPolicy.defaults()));
    }

    private EntryState mapEntry(com.gtnhrts.rts.autocore.storage.registry.StorageCatalogEntry catalogEntry,
            int dimension, String scopeToken, Map<BlockPos, BlockView> blockByPos,
            Map<WorldPos, TargetSlot> targets) {
        String provider = catalogEntry.providerId() == null ? "" : catalogEntry.providerId();
        BlockPos anchor = catalogEntry.anchor();
        WorldPos pos = new WorldPos(dimension, anchor);
        int x = anchor.x();
        int y = anchor.y();
        int z = anchor.z();
        String dimKey = Integer.toString(dimension);
        if ("player.inventory".equals(provider)) {
            // Informational only: discovery's player key is synthetic, so W3 builds its own ref
            // with the real player UUID. The player inventory is never a block target.
            return new EntryState(catalogEntry.id().value(), provider, "player", dimKey, x, y, z, pos,
                    null, false, true, "");
        }
        VanillaKind kind = storageKind(provider, catalogEntry.blocks().size());
        if (kind != null) {
            TargetKind targetKind = targetKind(kind);
            String storageId = VanillaStorageIds.encodeBlock(scopeToken, kind, dimension, x, y, z).value();
            EntryState entry = new EntryState(storageId, kind.providerId(), kind.containerType(), dimKey,
                    x, y, z, pos, targetKind, true, false, "");
            BlockView block = blockByPos.get(anchor);
            if (block == null || !block.loaded()) {
                entry.reasonKey = REASON_ABSENT;
                return entry;
            }
            if (!targetKind.matches(block.blockId())) {
                entry.reasonKey = REASON_MISMATCH;
                return entry;
            }
            TargetSlot slot = targets.get(pos);
            if (slot != null && slot.kind != targetKind) {
                entry.reasonKey = REASON_MISMATCH;
                return entry;
            }
            if (slot == null) {
                slot = new TargetSlot(pos, targetKind);
                targets.put(pos, slot);
            }
            slot.storage = entry;
            entry.reachable = true;
            entry.reasonKey = "";
            return entry;
        }
        // Unknown/unsupported provider: keep it visible as a non-targetable catalog entry.
        String kindToken = provider.isEmpty() ? "unknown" : provider;
        String reason = catalogEntry.reasonCode() == null || catalogEntry.reasonCode().isEmpty()
                ? REASON_UNKNOWN : catalogEntry.reasonCode();
        return new EntryState(catalogEntry.id().value(), provider, kindToken, dimKey, x, y, z, pos, null,
                false, false, reason);
    }

    private static VanillaKind storageKind(String providerId, int blockCount) {
        return switch (providerId) {
            case "vanilla.chest" -> blockCount >= 2 ? VanillaKind.DOUBLE_CHEST : VanillaKind.CHEST;
            case "vanilla.trapped_chest" -> blockCount >= 2 ? VanillaKind.DOUBLE_CHEST : VanillaKind.TRAPPED_CHEST;
            case "vanilla.double_chest" -> VanillaKind.DOUBLE_CHEST;
            case "vanilla.hopper" -> VanillaKind.HOPPER;
            case "vanilla.furnace" -> VanillaKind.FURNACE;
            default -> null;
        };
    }

    private static TargetKind targetKind(VanillaKind kind) {
        return switch (kind) {
            case CHEST -> TargetKind.CHEST;
            case TRAPPED_CHEST -> TargetKind.TRAPPED_CHEST;
            case DOUBLE_CHEST -> TargetKind.DOUBLE_CHEST;
            case HOPPER -> TargetKind.HOPPER;
            case FURNACE -> TargetKind.FURNACE;
            case CRAFTING_TABLE -> null; // block stations only; never a container target from discovery
            case PLAYER -> null;
        };
    }

    private static TargetKind stationKind(Station station) {
        if (station == null || station.spec() == null) {
            return null;
        }
        return switch (station.spec().machineGroup()) {
            case "crafting.table" -> TargetKind.CRAFTING_TABLE;
            case "vanilla.furnace" -> TargetKind.FURNACE;
            default -> null;
        };
    }

    // ------------------------------------------------------------------ target / standing verification

    private InteractionTarget targetFor(TargetSlot slot) {
        return new InteractionTarget(slot.pos, BlockFace.UP, slot.expectedType, Set.of(),
                TARGET_MAX_REACH_MM);
    }

    /** Live block check + standing reach; updates entry/reason state and republishes on change. */
    private boolean verifyAndReach(State current, TargetSlot slot, InteractionTarget target) {
        BlockState live = liveBlockState(target.pos(), slot.kind);
        if (live != BlockState.MATCH) {
            markUnreachable(current, slot, liveReason(live));
            return false;
        }
        List<StandingSpot> spots = computeStanding(current, target, null);
        if (spots.isEmpty()) {
            markUnreachable(current, slot, Step1WorldStatus.NOT_REACHABLE);
            return false;
        }
        markReachable(current, slot);
        return true;
    }

    /**
     * Standing spots for the current observation, nearest-first (P040 order). Successful results
     * are cached per target for this observation; failures are recomputed so a moved entity can
     * unblock a target without waiting for a rescan.
     */
    private List<StandingSpot> computeStanding(State current, InteractionTarget target,
            Set<StandingKey> failedCache) {
        StandingKey key = StandingKey.of(target);
        if (failedCache != null && failedCache.contains(key)) {
            return List.of();
        }
        List<StandingSpot> cached = current.standingCache.get(key);
        if (cached != null) {
            return cached;
        }
        List<StandingSpot> spots;
        try {
            spots = current.resolver.standingSpots(current.snapshot, target, MovementPolicy.standard());
        } catch (RuntimeException unavailable) {
            spots = null;
        }
        if (spots == null || spots.isEmpty()) {
            if (failedCache != null) {
                failedCache.add(key);
            }
            return List.of();
        }
        List<StandingSpot> copy = List.copyOf(spots);
        current.standingCache.put(key, copy);
        return copy;
    }

    private List<StandingSpot> computeStanding(WorldSnapshot snapshot, DefaultTargetResolver resolver,
            Map<StandingKey, List<StandingSpot>> cache, Set<StandingKey> failedCache,
            InteractionTarget target) {
        StandingKey key = StandingKey.of(target);
        if (failedCache != null && failedCache.contains(key)) {
            return List.of();
        }
        List<StandingSpot> cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        List<StandingSpot> spots;
        try {
            spots = resolver.standingSpots(snapshot, target, MovementPolicy.standard());
        } catch (RuntimeException unavailable) {
            spots = null;
        }
        if (spots == null || spots.isEmpty()) {
            if (failedCache != null) {
                failedCache.add(key);
            }
            return List.of();
        }
        List<StandingSpot> copy = List.copyOf(spots);
        cache.put(key, copy);
        return copy;
    }

    private BlockState liveBlockState(WorldPos pos, TargetKind kind) {
        try {
            BlockPos p = pos.pos();
            if (!readSource.chunkLoaded(p.x() >> 4, p.z() >> 4)) {
                return BlockState.UNLOADED;
            }
            RawBlock raw = readSource.readBlock(p.x(), p.y(), p.z());
            if (raw == null || raw.blockId().isEmpty() || raw.tags().contains(BlockStateKeys.TAG_AIR)) {
                return BlockState.ABSENT;
            }
            return kind.matches(raw.blockId()) ? BlockState.MATCH : BlockState.MISMATCH;
        } catch (RuntimeException unavailable) {
            return BlockState.ERROR;
        }
    }

    private static String liveReason(BlockState live) {
        return switch (live) {
            case ABSENT, UNLOADED -> REASON_ABSENT;
            case MISMATCH -> REASON_MISMATCH;
            case ERROR -> REASON_STALE;
            default -> "";
        };
    }

    private void markUnreachable(State current, TargetSlot slot, String reason) {
        if (slot == null) {
            return;
        }
        boolean changed = false;
        if (slot.storage != null
                && (slot.storage.reachable || !reason.equals(slot.storage.reasonKey))) {
            slot.storage.reachable = false;
            slot.storage.reasonKey = reason;
            changed = true;
        }
        if (slot.stationId != null && current.unreachableStations.add(slot.stationId)) {
            changed = true;
        }
        if (changed) {
            republish();
        }
    }

    private void markReachable(State current, TargetSlot slot) {
        if (slot == null) {
            return;
        }
        boolean changed = false;
        if (slot.storage != null
                && (!slot.storage.reachable || !slot.storage.reasonKey.isEmpty())) {
            slot.storage.reachable = true;
            slot.storage.reasonKey = "";
            changed = true;
        }
        if (slot.stationId != null && current.unreachableStations.remove(slot.stationId)) {
            changed = true;
        }
        if (changed) {
            republish();
        }
    }

    // ------------------------------------------------------------------ publish / diagnostics

    private void republish() {
        State current = state;
        if (current == null) {
            published = null;
            return;
        }
        List<StorageCatalogEntry> entries = new ArrayList<>(current.entries.size());
        for (EntryState entry : current.entries) {
            entries.add(new StorageCatalogEntry(entry.storageId, entry.providerId, entry.kindToken,
                    entry.dimKey, entry.x, entry.y, entry.z, entry.reachable, OptionalInt.empty(),
                    entry.reasonKey));
        }
        published = new Snapshot(current.revision, current.tick, current.snapshot.observation(),
                current.stations, entries, current.complete, computeStatusCodes(current));
    }

    private List<String> computeStatusCodes(State current) {
        List<String> codes = new ArrayList<>(4);
        if (!current.trusted || current.catalogPartial) {
            codes.add(Step1WorldStatus.UNLOADED);
        }
        if (current.anyUnreachable()) {
            codes.add(Step1WorldStatus.NOT_REACHABLE);
        }
        if (current.catalogTruncated || current.stationsTruncated
                || current.furnaceStationsTruncated || current.reachLimited) {
            codes.add(Step1WorldStatus.LIMIT);
        }
        return List.copyOf(codes);
    }

    private void fail(String reason) {
        boolean first = !lastFailure;
        state = null;
        published = null;
        lastFailure = true;
        if (first) {
            emit(Step1WorldStatus.UNKNOWN, Severity.WARN, reason);
        }
    }

    private void emit(String code, Severity severity, String reason) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("reason", reason == null ? "" : reason);
        fields.put("radius", Integer.toString(radius));
        try {
            diagnostics.emit(new DiagnosticEvent(0L, 0L, Step1WorldDiscovery.MODULE_ID, code, severity,
                    null, SESSION, fields, null, null));
        } catch (RuntimeException ignored) {
            // Diagnostics are best-effort and must never break world observation.
        }
    }

    private RawPlayer readPlayer() {
        try {
            Optional<RawPlayer> player = readSource.readPlayer();
            return player == null ? null : player.orElse(null);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private String currentScopeToken() {
        return Step1WorldDiscovery.stableScopeKey(readSource);
    }

    private static long distanceSq(BlockPos a, BlockPos b) {
        long dx = (long) a.x() - b.x();
        long dy = (long) a.y() - b.y();
        long dz = (long) a.z() - b.z();
        return dx * dx + dy * dy + dz * dz;
    }
}
