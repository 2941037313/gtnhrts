package com.gtnhrts.rts.automation.step1.storage;

import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskFilter;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.interact.CloseReceipt;
import com.gtnhrts.rts.api.interact.CloseStatus;
import com.gtnhrts.rts.api.interact.InteractionSession;
import com.gtnhrts.rts.api.interact.OpenPolicy;
import com.gtnhrts.rts.api.interact.SessionState;
import com.gtnhrts.rts.api.interact.SlotRole;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSlot;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.api.ledger.Reservation;
import com.gtnhrts.rts.api.ledger.ReservationKind;
import com.gtnhrts.rts.api.ledger.ReservationLedger;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageProvider;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageService;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.autocore.storage.flow.FlowKind;
import com.gtnhrts.rts.autocore.storage.registry.ProviderDescriptorRegistry;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessMode;
import com.gtnhrts.rts.autocore.storage.registry.StorageCapability;
import com.gtnhrts.rts.autocore.storage.registry.StorageCatalog;
import com.gtnhrts.rts.autocore.storage.registry.StorageCatalogEntry;
import com.gtnhrts.rts.autocore.storage.registry.StorageCategory;
import com.gtnhrts.rts.autocore.storage.registry.StorageProviderDescriptor;
import com.gtnhrts.rts.automation.interact.window.WindowExecutor;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource;
import com.gtnhrts.rts.automation.step1.contract.Step1StockSource;
import com.gtnhrts.rts.automation.storage.flow.StorageFlowOrchestrator;
import com.gtnhrts.rts.automation.storage.flow.TransferStepRunner;
import com.gtnhrts.rts.automation.storage.registry.DiscoveryResult;
import com.gtnhrts.rts.automation.storage.registry.StorageRegistry;
import com.gtnhrts.rts.automation.storage.transfer.FluidStepBridge;
import com.gtnhrts.rts.automation.storage.transfer.TransferExecutor;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaContainerLookup;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaKind;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaSlotLayouts;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaStorageIds;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaStorageProvider;
import com.gtnhrts.rts.autocore.transfer.exec.TransferExecPolicy;
import com.gtnhrts.rts.core.ledger.LedgerLog;
import com.gtnhrts.rts.core.ledger.LedgerTaskLookup;
import com.gtnhrts.rts.core.ledger.ReservationLedgerImpl;
import com.gtnhrts.rts.core.runtime.Ticker;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * W3 world-scoped storage service. It owns the real storage stack for the first-step loop:
 * {@link StorageRegistry} with vanilla providers (never CRAFTING_TABLE), a
 * {@link ReservationLedgerImpl}, a {@link TransferExecutor}/{@link TransferStepRunner} over the
 * injected W1 {@link WindowExecutor}, and the confirmed {@link Step1StockSource} view.
 *
 * <p>Items only move through {@code automation.fetch}/{@code automation.deposit} instructions and
 * {@link WindowExecutor}; this class never writes an inventory. Container stock is confirmed from
 * real window readback (slot identity + count) during checks and from terminal receipt evidence
 * plus fresh reads after transfers. Unknown is never reported as zero.</p>
 *
 * <p>World-session scope: one instance per world enter; no static stock. Register-once hooks live
 * in {@link Step1StorageWiring} and {@link Step1StorageCommands} so W7 can register drivers,
 * handlers and commands once at module load and rebind each world enter.</p>
 */
public final class Step1StorageService implements Step1StockSource {
    public static final TaskKind INVENTORY_CHECK_KIND = TaskKind.of(Step1StorageCodes.TASK_INVENTORY_CHECK);
    public static final TaskKind STORAGE_TRANSFER_KIND = TaskKind.of(Step1StorageCodes.TASK_STORAGE_TRANSFER);
    /** Providers W3 registers; CRAFTING_TABLE is intentionally absent (W1a fail-closed). */
    public static final List<VanillaKind> PROVIDER_KINDS = List.of(VanillaKind.CHEST,
            VanillaKind.TRAPPED_CHEST, VanillaKind.DOUBLE_CHEST, VanillaKind.HOPPER,
            VanillaKind.FURNACE, VanillaKind.PLAYER);
    private static final String OBSERVATION_SOURCE_CHECK = "step1.storage.check";
    private static final String OBSERVATION_SOURCE_TRANSFER = "step1.storage.transfer";

    /** All collaborators of one world-scoped instance; {@code registry} and {@code scopeKey} may be null. */
    public record Deps(Step1StationSource stations, StorageService storage, ReservationLedger ledger,
            WindowExecutor windows, RtsServices services, PlayerControl control, Ticker ticker,
            DiagnosticSink diagnostics, Clock clock, StorageRef playerRef, StorageRegistry registry,
            String scopeKey) {
        public Deps {
            Objects.requireNonNull(stations, "stations");
            Objects.requireNonNull(storage, "storage");
            Objects.requireNonNull(ledger, "ledger");
            Objects.requireNonNull(windows, "windows");
            Objects.requireNonNull(services, "services");
            Objects.requireNonNull(control, "control");
            Objects.requireNonNull(ticker, "ticker");
            Objects.requireNonNull(diagnostics, "diagnostics");
            Objects.requireNonNull(clock, "clock");
            Objects.requireNonNull(playerRef, "playerRef");
        }
    }

    /** A discovered vanilla block container; unsupported/unknown entries are filtered out by W2. */
    public record DiscoveredStorage(StorageRef ref, VanillaKind kind, boolean supported, boolean reachable,
            String reasonCode) {
    }

    /** Command-side resolution of one storage id against the latest W2 discovery snapshot. */
    public record ResolvedStorage(StorageRef ref, boolean usable, String code, String messageKey) {
    }

    /** Result of preparing a check: either a failure code or the list of containers to open. */
    public record CheckPreparation(String failureCode, String failureMessageKey,
            Map<ResourceKey, Integer> playerCounts, List<StorageRef> containers, long worldRevision) {
        public CheckPreparation {
            playerCounts = Step1StorageKeys.sorted(playerCounts);
            containers = containers == null ? List.of() : List.copyOf(containers);
        }

        public boolean failed() {
            return failureCode != null && !failureCode.isEmpty();
        }

        static CheckPreparation fail(String code, String key) {
            return new CheckPreparation(code, key, Map.of(), List.of(), 0L);
        }
    }

    /** Fresh exact stock read used before/after a transfer for conservation verification. */
    public record StockRead(boolean known, Map<ResourceKey, Integer> playerStock,
            Map<ResourceKey, Integer> storageStock, Map<String, Map<ResourceKey, Integer>> storageByRef,
            String reasonCode, long worldRevision) {
        public StockRead {
            playerStock = Step1StorageKeys.sorted(playerStock);
            storageStock = Step1StorageKeys.sorted(storageStock);
            LinkedHashMap<String, Map<ResourceKey, Integer>> copy = new LinkedHashMap<>();
            if (storageByRef != null) {
                for (Map.Entry<String, Map<ResourceKey, Integer>> entry : storageByRef.entrySet()) {
                    copy.put(entry.getKey(), Step1StorageKeys.sorted(entry.getValue()));
                }
            }
            storageByRef = Collections.unmodifiableMap(copy);
            reasonCode = reasonCode == null ? "" : reasonCode;
        }

        static StockRead unknown(String code, long revision) {
            return new StockRead(false, Map.of(), Map.of(), Map.of(), code == null || code.isBlank()
                    ? Step1StorageCodes.RES_UNKNOWN : code, revision);
        }

        Map<ResourceKey, Integer> confirmed() {
            LinkedHashMap<ResourceKey, Integer> merged = new LinkedHashMap<>();
            Step1StorageKeys.add(merged, playerStock);
            Step1StorageKeys.add(merged, storageStock);
            return Step1StorageKeys.sorted(merged);
        }
    }

    /** Per-storage UI status; counts are empty unless {@code read} is true. */
    public record StorageStatus(String storageId, String providerId, String kind, boolean reachable,
            boolean read, Map<ResourceKey, Integer> stock, String reasonKey) {
        public StorageStatus {
            stock = stock == null ? Map.of() : stock;
            reasonKey = reasonKey == null ? "" : reasonKey;
        }
    }

    /**
     * Read-only world-scoped UI snapshot: confirmed totals, exact per-storage counts (only for
     * storages actually read), discovery availability and unknown reason. Running/terminal task
     * state and failure codes come from {@code TaskService}; this snapshot never invents counts.
     */
    public record UiSnapshot(boolean known, String unknownReasonKey, long stockRevision,
            long observedAtTick, long worldRevision, Map<ResourceKey, Integer> confirmedStock,
            Map<ResourceKey, Integer> playerStock, Map<ResourceKey, Integer> storageStock,
            Map<String, Map<ResourceKey, Integer>> storageStockById, List<StorageStatus> storages,
            List<String> discoveryStatusCodes) {
        public UiSnapshot {
            unknownReasonKey = unknownReasonKey == null ? "" : unknownReasonKey;
            confirmedStock = confirmedStock == null ? Map.of() : confirmedStock;
            playerStock = playerStock == null ? Map.of() : playerStock;
            storageStock = storageStock == null ? Map.of() : storageStock;
            storageStockById = storageStockById == null ? Map.of() : storageStockById;
            storages = storages == null ? List.of() : List.copyOf(storages);
            discoveryStatusCodes = discoveryStatusCodes == null ? List.of() : List.copyOf(discoveryStatusCodes);
        }
    }

    /** Terminal verdict of one transfer task (drives the driver, never a direct inventory write). */
    public record TransferOutcome(boolean success, String code, String messageKey,
            Map<String, String> evidence) {
        public TransferOutcome {
            code = code == null ? "" : code;
            messageKey = messageKey == null ? "" : messageKey;
            evidence = evidence == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(evidence));
        }

        static TransferOutcome ok(Map<String, String> evidence) {
            return new TransferOutcome(true, "", "", evidence);
        }

        static TransferOutcome fail(String code, String messageKey, Map<String, String> evidence) {
            return new TransferOutcome(false, code, messageKey, evidence);
        }
    }

    private final Step1StationSource stations;
    private final StorageService storage;
    private final ReservationLedger ledger;
    private final WindowExecutor windows;
    private final RtsServices services;
    private final PlayerControl control;
    private final Ticker ticker;
    private final DiagnosticSink diagnostics;
    private final Clock clock;
    private final StorageRef playerRef;
    private final StorageRegistry registry;
    private final String scopeKey;

    private final Map<ResourceKey, Integer> playerStock = new LinkedHashMap<>();
    private final Map<ResourceKey, Integer> storageStock = new LinkedHashMap<>();
    private final Map<ResourceKey, Integer> confirmedStock = new LinkedHashMap<>();
    private final Map<String, Map<ResourceKey, Integer>> perStorage = new LinkedHashMap<>();
    private boolean known;
    private String unknownReasonKey = "";
    private long stockRevision;
    private Observation observation = new Observation(0L, 0L, "step1-storage",
            com.gtnhrts.rts.api.world.Confidence.UNKNOWN);

    private boolean installed = true;
    private List<DiscoveredStorage> discovered = List.of();
    private Step1StationSource.Snapshot discoverySnapshot;
    private boolean catalogApplied;
    private long lastTick;

    public Step1StorageService(Deps deps) {
        Objects.requireNonNull(deps, "deps");
        this.stations = deps.stations();
        this.storage = deps.storage();
        this.ledger = deps.ledger();
        this.windows = deps.windows();
        this.services = deps.services();
        this.control = deps.control();
        this.ticker = deps.ticker();
        this.diagnostics = deps.diagnostics();
        this.clock = deps.clock();
        this.playerRef = deps.playerRef();
        this.registry = deps.registry();
        this.scopeKey = deps.scopeKey();
    }

    /**
     * Production factory: registers the six vanilla providers on a fresh {@link StorageRegistry},
     * constructs the ledger over the player scope/journal/task lookup, wraps the registry in a
     * ledger-observing {@link StorageService} and returns the world-scoped service.
     *
     * @param ledgerLog ledger recording port (usually {@code new JournalLedgerLog(journal)}); null
     *                  keeps an in-memory append-only log (no cross-restart ledger replay)
     */
    public static Step1StorageService create(Step1StationSource stations, WindowExecutor windows,
            PlayerControl control, Ticker ticker, RtsServices services, WorldQuery world,
            DiagnosticSink diagnostics, Clock clock, ScopeId scope, TaskService tasks,
            LedgerLog ledgerLog, String storageScopeKey, UUID playerUuid) {
        Objects.requireNonNull(stations, "stations");
        Objects.requireNonNull(windows, "windows");
        Objects.requireNonNull(control, "control");
        Objects.requireNonNull(ticker, "ticker");
        Objects.requireNonNull(services, "services");
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(diagnostics, "diagnostics");
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(tasks, "tasks");
        Objects.requireNonNull(playerUuid, "playerUuid");
        if (storageScopeKey == null || storageScopeKey.isBlank()) {
            throw new IllegalArgumentException("storageScopeKey required");
        }
        StorageRegistry registry = new StorageRegistry(world, diagnostics);
        ProviderDescriptorRegistry descriptors = registry.descriptors();
        VanillaContainerLookup lookup = VanillaContainerLookup.client();
        VanillaStorageProvider.VanillaPlayerSource playerSource = VanillaStorageProvider.clientPlayerSource();
        for (VanillaKind kind : PROVIDER_KINDS) {
            VanillaStorageProvider provider = new VanillaStorageProvider(lookup, playerSource, kind);
            if (!registry.registerProvider(provider, descriptor(kind), Step1StorageCodes.MODULE_ID)
                    || descriptors.find(kind.providerId()).isEmpty()) {
                throw new IllegalStateException("cannot register " + kind.providerId());
            }
        }
        ReservationLedgerImpl ledger = ledger(scope, tasks, ledgerLog, diagnostics, clock);
        StorageRef playerRef = new StorageRef(
                VanillaStorageIds.encodePlayer(storageScopeKey, playerUuid), VanillaKind.PLAYER.providerId());
        StorageService observing = observing(registry, ledger);
        return new Step1StorageService(new Deps(stations, observing, ledger, windows, services, control,
                ticker, diagnostics, clock, playerRef, registry, storageScopeKey));
    }

    /**
     * Builds the real reservation ledger for one player scope over the task service's task lookup.
     * {@code ledgerLog == null} uses an in-memory log (no cross-restart replay); production W7
     * should pass {@code new JournalLedgerLog(journal)}.
     */
    public static ReservationLedgerImpl ledger(ScopeId scope, TaskService tasks, LedgerLog ledgerLog,
            DiagnosticSink diagnostics, Clock clock) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(tasks, "tasks");
        Objects.requireNonNull(diagnostics, "diagnostics");
        Objects.requireNonNull(clock, "clock");
        LedgerLog log = ledgerLog != null ? ledgerLog : new MemoryLedgerLog();
        return new ReservationLedgerImpl(scope, log, taskLookup(scope, tasks), null, diagnostics, clock);
    }

    /**
     * Wraps a {@link StorageService} so every usable fresh snapshot is observed into the ledger
     * before flow planning/reservation. Also used by tests that inject a fake storage double.
     */
    public static StorageService observing(StorageService storage, ReservationLedger ledger) {
        Objects.requireNonNull(storage, "storage");
        Objects.requireNonNull(ledger, "ledger");
        return new ObservingStorage(storage, ledger);
    }

    /** Production descriptor for one vanilla kind; usable as shared discovery descriptors too. */
    public static StorageProviderDescriptor descriptor(VanillaKind kind) {
        Objects.requireNonNull(kind, "kind");
        if (kind == VanillaKind.PLAYER) {
            return new StorageProviderDescriptor(kind.providerId(), StorageCategory.PLAYER_INVENTORY,
                    StorageAccessMode.READ_WRITE,
                    EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW,
                            StorageCapability.DEPOSIT, StorageCapability.PLAYER_SLOTS),
                    Set.of(), Set.of(), false, false, 20);
        }
        Set<StorageCapability> capabilities = EnumSet.of(StorageCapability.READ,
                StorageCapability.WITHDRAW, StorageCapability.DEPOSIT);
        return switch (kind) {
            case CHEST -> new StorageProviderDescriptor(kind.providerId(), StorageCategory.CONTAINER,
                    StorageAccessMode.READ_WRITE, capabilities, Set.of("minecraft:chest"),
                    Set.of("minecraft:chest"), false, false, 10);
            case TRAPPED_CHEST -> new StorageProviderDescriptor(kind.providerId(), StorageCategory.CONTAINER,
                    StorageAccessMode.READ_WRITE, capabilities, Set.of("minecraft:trapped_chest"),
                    Set.of("minecraft:trapped_chest"), false, false, 10);
            case DOUBLE_CHEST -> new StorageProviderDescriptor(kind.providerId(), StorageCategory.CONTAINER,
                    StorageAccessMode.READ_WRITE, capabilities, Set.of(), Set.of(), false, false, 9);
            case HOPPER -> new StorageProviderDescriptor(kind.providerId(), StorageCategory.CONTAINER,
                    StorageAccessMode.READ_WRITE, capabilities, Set.of("minecraft:hopper"),
                    Set.of("minecraft:hopper"), false, false, 10);
            case FURNACE -> new StorageProviderDescriptor(kind.providerId(), StorageCategory.CONTAINER,
                    StorageAccessMode.READ_WRITE, capabilities,
                    Set.of("minecraft:furnace", "minecraft:lit_furnace"),
                    Set.of("minecraft:furnace"), false, false, 10);
            default -> throw new IllegalArgumentException("unsupported vanilla kind: " + kind);
        };
    }

    private static LedgerTaskLookup taskLookup(ScopeId scope, TaskService tasks) {
        return new LedgerTaskLookup() {
            @Override
            public boolean exists(TaskId taskId) {
                return taskId != null && tasks.find(taskId).isPresent();
            }

            @Override
            public Optional<ScopeId> scopeOf(TaskId taskId) {
                return exists(taskId) ? Optional.of(scope) : Optional.empty();
            }

            @Override
            public boolean isDirectParentChild(TaskId parent, TaskId child) {
                if (parent == null || child == null) return false;
                return tasks.find(child).map(view -> parent.equals(view.spec().parent())).orElse(false);
            }

            @Override
            public TaskState state(TaskId taskId) {
                return tasks.find(taskId).map(TaskView::state)
                        .orElseThrow(() -> new IllegalStateException("task missing"));
            }
        };
    }

    // ------------------------------------------------------------------ lifecycle

    /** Idempotent install; a constructed instance is already installed. */
    public synchronized void install() {
        installed = true;
    }

    /** World exit: drop all world-scoped state and unregister owned providers (best effort). */
    public synchronized void dispose() {
        installed = false;
        playerStock.clear();
        storageStock.clear();
        confirmedStock.clear();
        perStorage.clear();
        known = false;
        unknownReasonKey = "";
        observation = new Observation(Math.max(0L, lastTick), 0L, "step1-storage",
                com.gtnhrts.rts.api.world.Confidence.UNKNOWN);
        discovered = List.of();
        discoverySnapshot = null;
        catalogApplied = false;
        if (registry != null) {
            for (VanillaKind kind : PROVIDER_KINDS) {
                try {
                    registry.unregisterProvider(kind.providerId());
                } catch (RuntimeException ignored) {
                    // best effort; the registry is world-scoped and dropped with this instance
                }
            }
        }
    }

    public synchronized boolean installed() {
        return installed;
    }

    /** World tick: refreshes the W2 discovery view/catalog. No clicks/open/close happen here. */
    public synchronized void onTick(long tick) {
        if (!installed) return;
        lastTick = Math.max(0L, tick);
        refresh();
    }

    /**
     * Pulls the latest W2 discovery snapshot, rebuilds the storage catalog for the registry and
     * records discovered containers. Returns true only when the directory is complete and every
     * supported discovered container is reachable. Never opens a container.
     */
    public synchronized boolean refresh() {
        if (!installed) return false;
        final Step1StationSource.Snapshot snapshot;
        try {
            Optional<Step1StationSource.Snapshot> maybe = stations.snapshot();
            if (maybe == null || maybe.isEmpty() || !stations.available()) {
                discovered = List.of();
                discoverySnapshot = null;
                catalogApplied = false;
                return false;
            }
            snapshot = maybe.get();
        } catch (RuntimeException unavailable) {
            discovered = List.of();
            discoverySnapshot = null;
            catalogApplied = false;
            return false;
        }
        discoverySnapshot = snapshot;
        List<DiscoveredStorage> next = new ArrayList<>();
        for (Step1StationSource.StorageCatalogEntry entry : snapshot.storageEntries()) {
            if (isPlayerEntry(entry)) continue;
            VanillaKind kind = kindForProvider(entry.providerId());
            if (kind == null) continue; // only W3-readable vanilla storage is part of confirmed stock
            StorageRef ref = new StorageRef(new StorageId(entry.storageId()), entry.providerId());
            VanillaStorageIds.Decoded decoded = VanillaStorageIds.decode(ref.id()).orElse(null);
            if (!(decoded instanceof VanillaStorageIds.BlockKey block) || block.kind() != kind) {
                next.add(new DiscoveredStorage(ref, kind, true, false,
                        Step1StorageCodes.RES_UNKNOWN));
                continue;
            }
            String reason = entry.reachable() ? "" : safeReason(entry.reasonKey(), Step1StorageCodes.RES_UNKNOWN);
            next.add(new DiscoveredStorage(ref, kind, true, entry.reachable(), reason));
        }
        discovered = List.copyOf(next);
        catalogApplied = false;
        if (registry != null) {
            try {
                catalogApplied = registry.apply(buildDiscovery(snapshot));
            } catch (RuntimeException rejected) {
                catalogApplied = false;
            }
        }
        return discoveryUsable();
    }

    private boolean discoveryUsable() {
        if (!installed || discoverySnapshot == null) return false;
        try {
            if (!stations.available()) return false;
        } catch (RuntimeException unavailable) {
            return false;
        }
        if (discoverySnapshot == null || !discoverySnapshot.complete()) return false;
        for (DiscoveredStorage entry : discovered) {
            if (!entry.supported() || !entry.reachable()) return false;
        }
        return true;
    }

    /** Reason code for a discovery failure, or empty when the current view is complete/usable. */
    public synchronized String discoveryProblem() {
        if (!installed) return Step1StorageCodes.RES_UNKNOWN;
        if (discoverySnapshot == null) return Step1StorageCodes.RES_UNKNOWN;
        if (!discoveryUsable()) {
            for (DiscoveredStorage entry : discovered) {
                if (!entry.reachable() || !entry.supported()) return entry.reasonCode();
            }
            return Step1StorageCodes.RES_UNKNOWN;
        }
        return "";
    }

    private DiscoveryResult buildDiscovery(Step1StationSource.Snapshot snapshot) {
        int dimension = 0;
        String scope = scopeKey;
        List<StorageCatalogEntry> entries = new ArrayList<>();
        long revision = snapshot.worldRevision();
        long observedAt = snapshot.tick();
        for (DiscoveredStorage entry : discovered) {
            if (!entry.supported() || !entry.reachable()) continue;
            VanillaStorageIds.BlockKey block = (VanillaStorageIds.BlockKey) VanillaStorageIds
                    .decode(entry.ref().id()).orElse(null);
            if (block == null) continue;
            dimension = block.dimension();
            if (scope == null || scope.isBlank()) scope = block.scopeKey();
            BlockPos anchor = new BlockPos(block.x(), block.y(), block.z());
            entries.add(new StorageCatalogEntry(entry.ref(), entry.ref().id(), StorageCategory.CONTAINER,
                    anchor, List.of(anchor), Source.CONTAINER, Confidence.OBSERVED,
                    StorageAccessMode.READ_WRITE,
                    EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW,
                            StorageCapability.DEPOSIT),
                    true, false, null, null, observedAt, revision));
        }
        BlockPos playerAnchor = playerAnchor();
        entries.add(new StorageCatalogEntry(playerRef, playerRef.id(), StorageCategory.PLAYER_INVENTORY,
                playerAnchor, List.of(playerAnchor), Source.PLAYER_INVENTORY, Confidence.OBSERVED,
                StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW,
                        StorageCapability.DEPOSIT, StorageCapability.PLAYER_SLOTS),
                true, true, null, null, observedAt, revision));
        if (scope == null || scope.isBlank()) scope = "step1.storage";
        StorageCatalog catalog = new StorageCatalog(scope, dimension, revision, observedAt, 0L, entries,
                snapshot.statusCodes(), !snapshot.complete(), !snapshot.complete());
        return new DiscoveryResult(catalog, List.of());
    }

    private BlockPos playerAnchor() {
        try {
            Optional<com.gtnhrts.rts.api.world.WorldPos> feet = stations.playerFeet();
            if (feet != null && feet.isPresent()) return feet.get().pos();
        } catch (RuntimeException ignored) {
            // fall through to a stable placeholder anchor; the player entry has no block target
        }
        return new BlockPos(0, 0, 0);
    }

    // ------------------------------------------------------------------ discoverable storages

    /** Resolves a command/task storage id against the latest W2 discovery; null when unknown. */
    public synchronized ResolvedStorage resolveStorage(String storageId) {
        if (storageId == null || storageId.isBlank()) return null;
        refresh();
        for (DiscoveredStorage entry : discovered) {
            if (!entry.ref().id().value().equals(storageId)) continue;
            if (!entry.supported()) {
                return new ResolvedStorage(entry.ref(), false, Step1StorageCodes.RES_UNKNOWN,
                        Step1StorageCodes.MSG_UNKNOWN_STORAGE);
            }
            if (!entry.reachable()) {
                return new ResolvedStorage(entry.ref(), false,
                        safeReason(entry.reasonCode(), Step1StorageCodes.INT_TARGET),
                        Step1StorageCodes.MSG_UNREACHABLE_STORAGE);
            }
            boolean target;
            try {
                target = stations.targetFor(entry.ref()).isPresent();
            } catch (RuntimeException unavailable) {
                target = false;
            }
            if (!target) {
                return new ResolvedStorage(entry.ref(), false, Step1StorageCodes.INT_TARGET,
                        Step1StorageCodes.MSG_UNREACHABLE_STORAGE);
            }
            return new ResolvedStorage(entry.ref(), true, "", "");
        }
        return null;
    }

    /** Discovered vanilla containers (supported only), in W2 order. */
    public synchronized List<DiscoveredStorage> discovered() {
        return discovered;
    }

    public StorageRef playerRef() {
        return playerRef;
    }

    public ReservationLedger ledger() {
        return ledger;
    }

    public StorageService storage() {
        return storage;
    }

    public WindowExecutor windows() {
        return windows;
    }

    public RtsServices services() {
        return services;
    }

    public PlayerControl control() {
        return control;
    }

    public Ticker ticker() {
        return ticker;
    }

    public StorageRegistry registry() {
        return registry;
    }

    /** True only when the player control currently allows automation (AUTO with a lease). */
    public boolean automationAllowed() {
        try {
            return control.canAutoRun();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /**
     * Command-side gate for explicit player UI actions. Opening the Commander screen yields control
     * to WAITING_PLAYER (or PLAYER after manual takeover), so a command issued from the page must
     * still be accepted and queued; it runs only after the player closes the screen and an explicit
     * re-arm (see Step1Runtime.startRequested). PAUSED accepts and queues until the explicit
     * resume; STOPPED (emergency stop) rejects new work until the player re-arms.
     */
    public boolean commandAllowed() {
        try {
            ControlOwner owner = control.owner();
            return owner == ControlOwner.AUTO || owner == ControlOwner.PLAYER
                    || owner == ControlOwner.WAITING_PLAYER || owner == ControlOwner.PAUSED;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** True when a task may be created: installed, world/discovery usable and control allows automation. */
    public synchronized boolean readyForCommands() {
        if (!installed) return false;
        refresh();
        return discoveryUsable() && automationAllowed();
    }

    /**
     * True when a world-scoped session exists and W2 observed the player's world. Commands only
     * require this; directory gaps (incomplete/unreachable) are reported by the task itself with
     * their concrete code instead of being hidden behind a generic not-ready rejection.
     */
    public synchronized boolean worldAvailable() {
        if (!installed) return false;
        refresh();
        if (discoverySnapshot == null) return false;
        try {
            return stations.available();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** True while any task is RECOVERING (the scheduler then refuses to run new work). */
    public static boolean hasRecoveringTask(TaskService tasks) {
        if (tasks == null) return true;
        try {
            for (TaskView view : tasks.list(TaskFilter.all())) {
                if (view.state() == TaskState.RECOVERING) return true;
            }
            return false;
        } catch (RuntimeException unavailable) {
            return true;
        }
    }

    /**
     * Mutual exclusion for window-owning work: storage commands are refused while a crafting order
     * is active (READY/RUNNING/WAITING); the order coordinator conversely waits while a storage
     * task is active. Both drive the same single WindowExecutor, so this prevents one driver from
     * opening over the other (fail-closed, no interleaved clicks).
     */
    public static boolean hasActiveCraftOrder(TaskService tasks) {
        if (tasks == null) return false;
        try {
            for (TaskView view : tasks.list(TaskFilter.all())) {
                if (!"step1.craft_order".equals(view.spec().kind().id())) continue;
                TaskState state = view.state();
                if (state == TaskState.READY || state == TaskState.RUNNING
                        || state == TaskState.WAITING) {
                    return true;
                }
            }
        } catch (RuntimeException unavailable) {
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ inventory check

    /**
     * Prepares an inventory check: refreshes discovery, requires a complete reachable directory,
     * reads the player's real inventory via the player provider and lists the containers to open.
     * Any unreadable/unreachable discovered container fails the preparation (unknown, not zero).
     */
    public synchronized CheckPreparation prepareCheck(long tick) {
        refresh();
        if (discoverySnapshot == null || !installed) {
            return CheckPreparation.fail(Step1StorageCodes.RES_UNKNOWN,
                    Step1StorageCodes.REASON_WORLD_UNAVAILABLE);
        }
        if (!stations.available()) {
            return CheckPreparation.fail(Step1StorageCodes.RES_UNKNOWN,
                    Step1StorageCodes.REASON_WORLD_UNAVAILABLE);
        }
        if (!discoverySnapshot.complete()) {
            return CheckPreparation.fail(Step1StorageCodes.RES_UNKNOWN,
                    Step1StorageCodes.REASON_DISCOVERY_INCOMPLETE);
        }
        for (DiscoveredStorage entry : discovered) {
            if (!entry.supported() || !entry.reachable()) {
                return CheckPreparation.fail(safeReason(entry.reasonCode(), Step1StorageCodes.RES_UNKNOWN),
                        Step1StorageCodes.REASON_UNREADABLE_CONTAINER);
            }
        }
        StorageSnapshot playerSnapshot;
        try {
            playerSnapshot = storage.snapshot(playerRef);
        } catch (RuntimeException unavailable) {
            playerSnapshot = null;
        }
        if (!usable(playerSnapshot)) {
            return CheckPreparation.fail(codeOf(playerSnapshot, Step1StorageCodes.RES_UNAVAILABLE),
                    Step1StorageCodes.REASON_PLAYER_UNAVAILABLE);
        }
        List<StorageRef> containers = new ArrayList<>();
        for (DiscoveredStorage entry : discovered) containers.add(entry.ref());
        return new CheckPreparation("", "", counts(playerSnapshot), containers,
                discoverySnapshot.worldRevision());
    }

    /**
     * Confirms one opened container's stock from the real window snapshot: only container slots
     * (before the 36 player slots) are counted, each token must parse as an exact ItemKey, and
     * distinct NBT/meta are never merged. Throws a stable RTS code on any malformed read.
     */
    public static Map<ResourceKey, Integer> containerStock(StorageRef ref, WindowSnapshot snapshot) {
        Objects.requireNonNull(ref, "ref");
        VanillaKind kind = kindForProvider(ref.providerId());
        if (kind == null) throw new IllegalStateException(Step1StorageCodes.RES_UNKNOWN);
        if (snapshot == null || !snapshot.fullySynced()) {
            throw new IllegalStateException(Step1StorageCodes.INT_WINDOW);
        }
        WindowIdentity identity = snapshot.identity();
        if (identity.windowId() <= 0 || !identity.containerType().equals(kind.containerType())
                || identity.slotCount() != kind.windowSlots()
                || snapshot.slots().size() != identity.slotCount()) {
            throw new IllegalStateException(Step1StorageCodes.INT_WINDOW);
        }
        if (snapshot.observation().confidence() != com.gtnhrts.rts.api.world.Confidence.OBSERVED
                && snapshot.observation().confidence() != com.gtnhrts.rts.api.world.Confidence.CONFIRMED) {
            throw new IllegalStateException(Step1StorageCodes.INT_WINDOW);
        }
        int containerSlots = kind.storageSlots();
        if (containerSlots != VanillaSlotLayouts.layout(kind).windowSlotCount() - 36) {
            throw new IllegalStateException(Step1StorageCodes.RES_UNKNOWN);
        }
        LinkedHashMap<ResourceKey, Integer> counts = new LinkedHashMap<>();
        for (WindowSlot slot : snapshot.slots()) {
            if (slot.index() < 0 || slot.index() >= identity.slotCount()) {
                throw new IllegalStateException(Step1StorageCodes.INT_WINDOW);
            }
            if (slot.index() >= containerSlots) continue;
            if (slot.role() == SlotRole.PLAYER || slot.role() == SlotRole.HOTBAR
                    || slot.role() == SlotRole.CRAFT_IN || slot.role() == SlotRole.ARMOR) {
                throw new IllegalStateException(Step1StorageCodes.INT_WINDOW);
            }
            if (slot.count() <= 0) continue;
            String token = slot.itemToken();
            if (token == null || token.isEmpty()
                    || token.length() > Step1StorageKeys.MAX_CANONICAL_LENGTH) {
                throw new IllegalStateException(Step1StorageCodes.RES_UNCERTAIN);
            }
            final ResourceKey key;
            try {
                key = Step1StorageKeys.parse(token);
            } catch (IllegalArgumentException badToken) {
                throw new IllegalStateException(Step1StorageCodes.RES_UNCERTAIN);
            }
            if (!(key instanceof ItemKey)) throw new IllegalStateException(Step1StorageCodes.RES_UNCERTAIN);
            Step1StorageKeys.add(counts, Map.of(key, slot.count()));
        }
        return Step1StorageKeys.sorted(counts);
    }

    /**
     * Applies a fully read check: player provider counts + window-read container counts keyed by
     * storage id. Only called after every discovered container was opened and read back.
     */
    public synchronized void applyCheckResult(Map<ResourceKey, Integer> player,
            Map<String, Map<ResourceKey, Integer>> containerCounts, long tick) {
        if (!installed) return;
        LinkedHashMap<ResourceKey, Integer> nextPlayer = new LinkedHashMap<>();
        Step1StorageKeys.add(nextPlayer, player);
        LinkedHashMap<ResourceKey, Integer> nextStorage = new LinkedHashMap<>();
        perStorage.clear();
        if (containerCounts != null) {
            for (Map.Entry<String, Map<ResourceKey, Integer>> entry : containerCounts.entrySet()) {
                Map<ResourceKey, Integer> sorted = Step1StorageKeys.sorted(entry.getValue());
                perStorage.put(entry.getKey(), sorted);
                Step1StorageKeys.add(nextStorage, sorted);
            }
        }
        playerStock.clear();
        playerStock.putAll(nextPlayer);
        storageStock.clear();
        storageStock.putAll(nextStorage);
        confirmedStock.clear();
        Step1StorageKeys.add(confirmedStock, playerStock);
        Step1StorageKeys.add(confirmedStock, storageStock);
        known = true;
        unknownReasonKey = "";
        stockRevision++;
        observation = new Observation(Math.max(0L, tick), worldRevision(), OBSERVATION_SOURCE_CHECK,
                com.gtnhrts.rts.api.world.Confidence.OBSERVED);
    }

    /** Marks stock unknown after a failed/aborted check; never keeps stale counts as known. */
    public synchronized void applyCheckUnknown(String reasonCode, long tick) {
        if (!installed) return;
        invalidate(reasonCode, tick, OBSERVATION_SOURCE_CHECK);
    }

    // ------------------------------------------------------------------ transfers

    /**
     * Fresh exact read of the player inventory and every discovered reachable container through the
     * injected storage service (ledger-observed). Used before/after a transfer to verify
     * conservation and to refresh {@link Step1StockSource}. Unknown on any unreadable side.
     */
    public synchronized StockRead readStockFresh(long tick) {
        refresh();
        long revision = worldRevision();
        if (discoverySnapshot == null || !installed) {
            return StockRead.unknown(Step1StorageCodes.RES_UNKNOWN, revision);
        }
        if (!stations.available()) {
            return StockRead.unknown(Step1StorageCodes.RES_UNKNOWN, revision);
        }
        if (!discoverySnapshot.complete()) {
            return StockRead.unknown(Step1StorageCodes.RES_UNKNOWN, revision);
        }
        for (DiscoveredStorage entry : discovered) {
            if (!entry.supported() || !entry.reachable()) {
                return StockRead.unknown(safeReason(entry.reasonCode(), Step1StorageCodes.RES_UNKNOWN), revision);
            }
        }
        StorageSnapshot playerSnapshot = safeRead(playerRef);
        if (!usable(playerSnapshot)) {
            return StockRead.unknown(codeOf(playerSnapshot, Step1StorageCodes.RES_UNAVAILABLE), revision);
        }
        LinkedHashMap<ResourceKey, Integer> nextPlayer = new LinkedHashMap<>(counts(playerSnapshot));
        LinkedHashMap<ResourceKey, Integer> nextStorage = new LinkedHashMap<>();
        LinkedHashMap<String, Map<ResourceKey, Integer>> byRef = new LinkedHashMap<>();
        for (DiscoveredStorage entry : discovered) {
            StorageSnapshot snapshot = safeRead(entry.ref());
            if (!usable(snapshot)) {
                return StockRead.unknown(codeOf(snapshot, Step1StorageCodes.RES_UNKNOWN), revision);
            }
            Map<ResourceKey, Integer> entryCounts = Step1StorageKeys.sorted(counts(snapshot));
            byRef.put(entry.ref().id().value(), entryCounts);
            Step1StorageKeys.add(nextStorage, entryCounts);
        }
        return new StockRead(true, Step1StorageKeys.sorted(nextPlayer),
                Step1StorageKeys.sorted(nextStorage), byRef, "", revision);
    }

    /**
     * Capacity precheck before any window is opened: does the destination side (player inventory
     * for FETCH, the target container for DEPOSIT) have room for the full requested amount? Uses
     * the same live storage snapshots the flow plans from; an unreadable side returns "" and lets
     * the normal stock/flow checks fail with their own code. Never moves anything.
     */
    public synchronized String capacityProblem(StorageRef storage, Step1StorageRequests.TransferArgs args) {
        Objects.requireNonNull(storage, "storage");
        Objects.requireNonNull(args, "args");
        refresh();
        if (args.direction() == Step1TransferDirection.FETCH) {
            StorageSnapshot player = safeRead(playerRef);
            if (!usable(player)) return "";
            return freeSpace(player, args.item(), 36) >= args.count() ? "" : Step1StorageCodes.RES_CAPACITY;
        }
        VanillaKind kind = kindForProvider(storage.providerId());
        if (kind == null) return "";
        StorageSnapshot container = safeRead(storage);
        if (!usable(container)) return "";
        return freeSpace(container, args.item(), kind.storageSlots()) >= args.count()
                ? "" : Step1StorageCodes.RES_CAPACITY;
    }

    /** Free room for one exact item over a fixed slot count (empty slot = 64, same key = remainder). */
    private static long freeSpace(StorageSnapshot snapshot, ItemKey item, int slotCount) {
        if (snapshot == null || slotCount <= 0) return 0L;
        long free = 0L;
        boolean[] occupied = new boolean[slotCount];
        long[] remaining = new long[slotCount];
        for (StorageEntry entry : snapshot.entries()) {
            if (entry == null || entry.key() == null) continue;
            int index = entry.slot().index();
            if (index < 0 || index >= slotCount || occupied[index]) continue;
            occupied[index] = true;
            if (entry.confidence() != Confidence.CONFIRMED && entry.confidence() != Confidence.OBSERVED) continue;
            remaining[index] = entry.key().equals(item)
                    ? Math.max(0L, VanillaSlotLayouts.ITEM_CAPACITY - entry.amount()) : 0L;
        }
        for (int i = 0; i < slotCount; i++) {
            free += occupied[i] ? remaining[i] : VanillaSlotLayouts.ITEM_CAPACITY;
        }
        return free;
    }

    /**
     * Terminal verdict for one transfer instruction. Success requires: COMPLETED status, evidence
     * confirmed == requested with zero residual, fresh re-read of player + containers, and exact
     * conservation vs. the pre-transfer read. Anything else is a clear failure; UNCERTAIN always
     * leaves stock unknown and is never replayed.
     */
    public synchronized TransferOutcome finishTransfer(TaskId taskId, Step1StorageRequests.TransferArgs args,
            InstructionResult result, StockRead before, long tick) {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(args, "args");
        Objects.requireNonNull(result, "result");
        if (result.status() == InstructionStatus.UNCERTAIN) {
            String code = safeCode(result.code(), Step1StorageCodes.RES_UNCERTAIN);
            invalidate(code, tick, OBSERVATION_SOURCE_TRANSFER);
            return TransferOutcome.fail(code, Step1StorageCodes.REASON_UNCERTAIN, result.evidence());
        }
        Map<String, String> evidence = new LinkedHashMap<>(result.evidence());
        try {
            if (result.status() == InstructionStatus.COMPLETED) {
                String requested = evidence.get(Step1StorageRequests.evidenceKey("requested", args.item()));
                String confirmed = evidence.get(Step1StorageRequests.evidenceKey("confirmed", args.item()));
                String residual = evidence.get(Step1StorageRequests.evidenceKey("residual", args.item()));
                if (!Integer.toString(args.count()).equals(requested)
                        || !Integer.toString(args.count()).equals(confirmed)
                        || !"0".equals(residual)) {
                    invalidate(Step1StorageCodes.RES_UNCERTAIN, tick, OBSERVATION_SOURCE_TRANSFER);
                    evidence.put("verify", "evidence-mismatch");
                    evidence.put("expected", Integer.toString(args.count()));
                    return TransferOutcome.fail(Step1StorageCodes.RES_UNCERTAIN,
                            Step1StorageCodes.REASON_VERIFY_FAILED, evidence);
                }
                StockRead after = readStockFresh(tick);
                if (!after.known()) {
                    invalidate(after.reasonCode().isBlank() ? Step1StorageCodes.RES_UNKNOWN : after.reasonCode(),
                            tick, OBSERVATION_SOURCE_TRANSFER);
                    evidence.put("verify", "reread-unknown");
                    evidence.put("code", after.reasonCode());
                    return TransferOutcome.fail(Step1StorageCodes.RES_UNCERTAIN,
                            Step1StorageCodes.REASON_VERIFY_FAILED, evidence);
                }
                if (!conserved(args, before, after)) {
                    invalidate(Step1StorageCodes.RES_UNCERTAIN, tick, OBSERVATION_SOURCE_TRANSFER);
                    evidence.put("verify", "conservation-mismatch");
                    evidence.put("before.player", Long.toString(stockOf(before.playerStock(), args.item())));
                    evidence.put("after.player", Long.toString(stockOf(after.playerStock(), args.item())));
                    evidence.put("before.storage", Long.toString(stockOf(before.storageStock(), args.item())));
                    evidence.put("after.storage", Long.toString(stockOf(after.storageStock(), args.item())));
                    return TransferOutcome.fail(Step1StorageCodes.RES_UNCERTAIN,
                            Step1StorageCodes.REASON_VERIFY_FAILED, evidence);
                }
                applyStock(after, tick, OBSERVATION_SOURCE_TRANSFER);
                settleFetchReservations(taskId, tick);
                evidence.put("verify", "confirmed");
                evidence.put("ledger", "settled");
                return TransferOutcome.ok(evidence);
            }
            // Confirmed terminal that is not COMPLETED: partial/failed/cancelled. Re-read the real
            // sides so the published stock reflects reality; never replay or force-close.
            String code = safeCode(result.code(), result.status() == InstructionStatus.PARTIAL
                    ? Step1StorageCodes.RES_PARTIAL : result.status() == InstructionStatus.CANCELLED
                    ? "RTS-INT-017" : Step1StorageCodes.RES_UNCERTAIN);
            StockRead after = readStockFresh(tick);
            if (after.known()) {
                applyStock(after, tick, OBSERVATION_SOURCE_TRANSFER);
            } else {
                invalidate(code, tick, OBSERVATION_SOURCE_TRANSFER);
            }
            // Confirmed-class terminal: settle this task's fetch reservations (loaded = arrived,
            // unused already released by the flow) so fulfilled stock no longer locks availability.
            settleFetchReservations(taskId, tick);
            String messageKey = switch (result.status()) {
                case PARTIAL -> Step1StorageCodes.REASON_PARTIAL;
                case CANCELLED -> Step1StorageCodes.REASON_CANCELLED;
                default -> Step1StorageCodes.reasonKeyFor(code, Step1StorageCodes.REASON_TRANSFER_FAILED);
            };
            evidence.put("verify", "terminal-" + result.status().name().toLowerCase(java.util.Locale.ROOT));
            return TransferOutcome.fail(code, messageKey, evidence);
        } catch (RuntimeException failure) {
            invalidate(Step1StorageCodes.RES_UNCERTAIN, tick, OBSERVATION_SOURCE_TRANSFER);
            evidence.put("verify", "exception");
            return TransferOutcome.fail(Step1StorageCodes.RES_UNCERTAIN,
                    Step1StorageCodes.REASON_VERIFY_FAILED, evidence);
        }
    }

    /**
     * Settles the STOCK reservations of one completed W3 transfer task: the loaded (window-readback
     * confirmed, already in the player inventory) part becomes CONFIRMED ("arrived"), any remaining
     * unconfirmed part is released. Called only for confirmed-class terminals; a UNCERTAIN outcome
     * keeps its loaded reservation for explicit reconciliation instead of confirming or replaying.
     * This is what stops a finished fetch from locking availability for a later deposit of the
     * same items (`available = observed - onHand`), which would otherwise fail as RTS-RES-017.
     */
    private void settleFetchReservations(TaskId taskId, long tick) {
        for (Reservation reservation : ledger.reservations(taskId)) {
            if (reservation.kind() != ReservationKind.STOCK || reservation.remaining() <= 0L) continue;
            long remaining = reservation.remaining();
            long loaded = Math.min(remaining, Math.max(0L, reservation.loadedAmount()));
            long unconfirmed = remaining - loaded;
            if (loaded > 0L) ledger.confirm(reservation.id(), loaded, tick);
            if (unconfirmed > 0L) {
                ledger.release(reservation.id(), unconfirmed, "rts.step1.storage.release.unsettled", tick);
            }
        }
    }

    /**
     * Minimal safe recovery / explicit cancel: settles the STOCK reservations attributable to any
     * settled task (COMPLETED/FAILED/CANCELLED, or a cancelled legacy RECOVERING task). The part
     * already observed as loaded is confirmed as arrived; the still-unconfirmed remainder is
     * released so it no longer locks availability. Reservations that cannot be attributed to this
     * task, or an UNCERTAIN outcome that was never settled, are deliberately left untouched (no
     * double-spend). Idempotent: a reservation with no remaining balance is skipped.
     *
     * @return number of reservations settled
     */
    public synchronized int settleTaskReservations(TaskId taskId, long tick) {
        if (taskId == null || !installed || ledger == null) return 0;
        int settled = 0;
        try {
            for (Reservation reservation : ledger.reservations(taskId)) {
                if (reservation.kind() != ReservationKind.STOCK || reservation.remaining() <= 0L) continue;
                long remaining = reservation.remaining();
                long loaded = Math.min(remaining, Math.max(0L, reservation.loadedAmount()));
                long unconfirmed = remaining - loaded;
                if (loaded > 0L) ledger.confirm(reservation.id(), loaded, tick);
                if (unconfirmed > 0L) {
                    ledger.release(reservation.id(), unconfirmed,
                            "rts.step1.storage.reason.cancelled", tick);
                }
                settled++;
            }
        } catch (RuntimeException unavailable) {
            // Ledger unavailable: attribution cannot be proven; keep occupancy rather than
            // releasing something we cannot verify.
        }
        return settled;
    }

    /**
     * W5/W3 seam: a craft order fetches through the plain {@code automation.fetch} flow
     * instruction, not through a W3 transfer task, so nothing else updates this stock view. On
     * every confirmed-class fetch terminal re-read the real sides and publish them (or unknown);
     * on UNCERTAIN mark unknown and keep the reservation for reconciliation. Confirmed-class
     * terminals also settle the order's STOCK reservations (loaded confirmed, unused released), so
     * the next batch/deposit does not see phantom occupancy.
     */
    public synchronized void syncAfterOrderFetch(TaskId taskId, InstructionStatus status, long tick) {
        if (!installed) return;
        if (status == null || status == InstructionStatus.UNCERTAIN) {
            invalidate(Step1StorageCodes.RES_UNCERTAIN, tick, "step1.order.fetch");
            return;
        }
        try {
            StockRead after = readStockFresh(tick);
            if (after.known()) {
                applyStock(after, tick, "step1.order.fetch");
            } else {
                String code = after.reasonCode().isBlank()
                        ? Step1StorageCodes.RES_UNKNOWN : after.reasonCode();
                invalidate(code, tick, "step1.order.fetch");
            }
        } catch (RuntimeException unavailable) {
            invalidate(Step1StorageCodes.RES_UNCERTAIN, tick, "step1.order.fetch");
        }
        // Confirmed-class terminal (COMPLETED/PARTIAL/CANCELLED/FAILED): settle this task's fetch
        // reservations; loaded stock is confirmed as arrived, the unused remainder is released.
        settleTaskReservations(taskId, tick);
    }

    /** Re-publishes exact live stock after a confirmed craft order terminal; unknown on failure. */
    public synchronized void refreshStockAfterOrder(long tick) {
        if (!installed) return;
        try {
            StockRead after = readStockFresh(tick);
            if (after.known()) {
                applyStock(after, tick, "step1.order.terminal");
            } else {
                String code = after.reasonCode().isBlank()
                        ? Step1StorageCodes.RES_UNKNOWN : after.reasonCode();
                invalidate(code, tick, "step1.order.terminal");
            }
        } catch (RuntimeException unavailable) {
            invalidate(Step1StorageCodes.RES_UNCERTAIN, tick, "step1.order.terminal");
        }
    }

    /** Marks exact stock unknown after a failed/uncertain order; forces a re-check before preview. */
    public synchronized void invalidateStockAfterOrder(long tick) {
        invalidate(Step1StorageCodes.RES_UNCERTAIN, tick, "step1.order.failure");
    }

    /** Marks stock unknown after a transfer was cancelled/aborted before any terminal verdict. */
    public synchronized void applyTransferUnknown(String reasonCode, long tick) {
        if (!installed) return;
        invalidate(reasonCode, tick, OBSERVATION_SOURCE_TRANSFER);
    }

    private boolean conserved(Step1StorageRequests.TransferArgs args, StockRead before, StockRead after) {
        if (before == null || !before.known() || after == null || !after.known()) return false;
        long beforePlayer = stockOf(before.playerStock(), args.item());
        long afterPlayer = stockOf(after.playerStock(), args.item());
        long beforeStorage = stockOf(before.storageStock(), args.item());
        long afterStorage = stockOf(after.storageStock(), args.item());
        if (args.direction() == Step1TransferDirection.FETCH) {
            return afterPlayer - beforePlayer == args.count()
                    && beforeStorage - afterStorage == args.count();
        }
        return beforePlayer - afterPlayer == args.count()
                && afterStorage - beforeStorage == args.count();
    }

    private static long stockOf(Map<ResourceKey, Integer> stock, ResourceKey key) {
        Integer value = stock == null ? null : stock.get(key);
        return value == null ? 0L : value;
    }

    private void applyStock(StockRead after, long tick, String source) {
        playerStock.clear();
        playerStock.putAll(after.playerStock());
        storageStock.clear();
        storageStock.putAll(after.storageStock());
        perStorage.clear();
        perStorage.putAll(after.storageByRef());
        confirmedStock.clear();
        Step1StorageKeys.add(confirmedStock, playerStock);
        Step1StorageKeys.add(confirmedStock, storageStock);
        known = true;
        unknownReasonKey = "";
        stockRevision++;
        observation = new Observation(Math.max(0L, tick), worldRevision(), source,
                com.gtnhrts.rts.api.world.Confidence.OBSERVED);
    }

    private void invalidate(String reasonCode, long tick, String source) {
        playerStock.clear();
        storageStock.clear();
        perStorage.clear();
        confirmedStock.clear();
        known = false;
        unknownReasonKey = safeCode(reasonCode, Step1StorageCodes.RES_UNKNOWN);
        stockRevision++;
        observation = new Observation(Math.max(0L, tick), worldRevision(), source,
                com.gtnhrts.rts.api.world.Confidence.UNKNOWN);
    }

    // ------------------------------------------------------------------ flow/executor wiring

    /**
     * New P043 flow session bound to this world's storage/ledger/control/window executor. The
     * orchestrator issues transfers through {@link TransferExecutor} -> {@link WindowExecutor};
     * the storage adapter observes every fresh snapshot into the ledger before reservation.
     */
    public StorageFlowOrchestrator newFlowOrchestrator() {
        TransferExecutor executor = new TransferExecutor(TransferExecPolicy.defaults(), services, storage,
                windows, control, ticker, new FluidStepBridge());
        TransferStepRunner runner = TransferStepRunner.forExecutor(executor);
        return new StorageFlowOrchestrator(services, storage, ledger, control, ticker, runner);
    }

    // ------------------------------------------------------------------ UI read model

    /**
     * Exact per-container counts from the last successful real read keyed by W2 storageId; absent
     * entry means unknown (never zero), and the whole map is empty while {@link #known()} is false.
     */
    public synchronized Map<String, Map<ResourceKey, Integer>> confirmedByStorage() {
        if (!known) return Map.of();
        LinkedHashMap<String, Map<ResourceKey, Integer>> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Map<ResourceKey, Integer>> entry : perStorage.entrySet()) {
            copy.put(entry.getKey(), entry.getValue());
        }
        return Collections.unmodifiableMap(copy);
    }

    /**
     * Read-only UI view: confirmed totals, per-storage counts only for storages actually read,
     * discovery status and the compact unknown reason. It never reports stale counts as known.
     */
    public synchronized UiSnapshot uiSnapshot() {
        List<StorageStatus> storages = new ArrayList<>();
        for (DiscoveredStorage entry : discovered) {
            String id = entry.ref().id().value();
            boolean read = known && perStorage.containsKey(id);
            Map<ResourceKey, Integer> stock = read ? perStorage.getOrDefault(id, Map.of()) : Map.of();
            String reason = read ? "" : (!entry.reachable() || !entry.supported()
                    ? safeReason(entry.reasonCode(), Step1StorageCodes.RES_UNKNOWN)
                    : (known ? "" : unknownReasonKey));
            storages.add(new StorageStatus(id, entry.ref().providerId(), entry.kind().containerType(),
                    entry.reachable(), read, stock, reason));
        }
        List<String> codes = discoverySnapshot == null ? List.of()
                : discoverySnapshot.statusCodes();
        return new UiSnapshot(known, known ? "" : unknownReasonKey, stockRevision,
                observation.observedAtTick(), observation.worldRevision(),
                known ? confirmedStock : Map.of(), known ? playerStock : Map.of(),
                known ? storageStock : Map.of(),
                known ? Collections.unmodifiableMap(new LinkedHashMap<>(perStorage)) : Map.of(),
                storages, codes);
    }

    // ------------------------------------------------------------------ Step1StockSource

    @Override
    public synchronized boolean known() {
        return known;
    }

    @Override
    public synchronized Map<ResourceKey, Integer> confirmedStock() {
        return known ? confirmedStock : Map.of();
    }

    @Override
    public synchronized Map<ResourceKey, Integer> playerStock() {
        return known ? playerStock : Map.of();
    }

    @Override
    public synchronized Map<ResourceKey, Integer> storageStock() {
        return known ? storageStock : Map.of();
    }

    @Override
    public synchronized long stockRevision() {
        return stockRevision;
    }

    @Override
    public synchronized Observation observation() {
        return observation;
    }

    @Override
    public synchronized String unknownReasonKey() {
        return known ? "" : unknownReasonKey;
    }

    // ------------------------------------------------------------------ helpers

    private long worldRevision() {
        Step1StationSource.Snapshot snapshot = discoverySnapshot;
        return snapshot == null ? 0L : Math.max(0L, snapshot.worldRevision());
    }

    private StorageSnapshot safeRead(StorageRef ref) {
        try {
            return storage.snapshot(ref);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static boolean usable(StorageSnapshot snapshot) {
        return snapshot != null && (snapshot.confidence() == Confidence.CONFIRMED
                || snapshot.confidence() == Confidence.OBSERVED);
    }

    private static Map<ResourceKey, Integer> counts(StorageSnapshot snapshot) {
        LinkedHashMap<ResourceKey, Integer> counts = new LinkedHashMap<>();
        if (snapshot == null) return counts;
        for (StorageEntry entry : snapshot.entries()) {
            if (entry == null || entry.key() == null || entry.amount() <= 0) continue;
            if (entry.confidence() != Confidence.CONFIRMED && entry.confidence() != Confidence.OBSERVED) continue;
            Step1StorageKeys.add(counts, Map.of(entry.key(), (int) Math.min(Integer.MAX_VALUE, entry.amount())));
        }
        return Step1StorageKeys.sorted(counts);
    }

    /** Returns the first diagnostic code of an unusable snapshot or the fallback. */
    private static String codeOf(StorageSnapshot snapshot, String fallback) {
        if (snapshot != null) {
            for (String code : snapshot.diagnosticCodes()) {
                if (code != null && code.matches("RTS-[A-Z][A-Z0-9]*-[0-9]{3}")) return code;
            }
        }
        return fallback;
    }

    private static String safeCode(String code, String fallback) {
        return code != null && code.matches("RTS-[A-Z][A-Z0-9]*-[0-9]{3}") ? code : fallback;
    }

    private static String safeReason(String reason, String fallback) {
        return reason != null && reason.matches("RTS-[A-Z][A-Z0-9]*-[0-9]{3}") ? reason : fallback;
    }

    private static boolean isPlayerEntry(Step1StationSource.StorageCatalogEntry entry) {
        String provider = entry.providerId();
        return "player.inventory".equals(provider) || VanillaKind.PLAYER.providerId().equals(provider)
                || "player".equalsIgnoreCase(entry.kind());
    }

    private static VanillaKind kindForProvider(String providerId) {
        if (providerId == null) return null;
        for (VanillaKind kind : PROVIDER_KINDS) {
            if (kind == VanillaKind.PLAYER) continue;
            if (kind.providerId().equals(providerId)) return kind;
        }
        return null;
    }

    /** StorageService adapter feeding every usable fresh snapshot into the reservation ledger. */
    private static final class ObservingStorage implements StorageService {
        private final StorageService delegate;
        private final ReservationLedger ledger;

        ObservingStorage(StorageService delegate, ReservationLedger ledger) {
            this.delegate = delegate;
            this.ledger = ledger;
        }

        @Override
        public StorageSnapshot snapshot(StorageRef ref) {
            StorageSnapshot snapshot = delegate.snapshot(ref);
            if (snapshot != null && (snapshot.confidence() == Confidence.CONFIRMED
                    || snapshot.confidence() == Confidence.OBSERVED)) {
                ledger.observe(snapshot);
            }
            return snapshot;
        }

        @Override
        public Optional<StorageSnapshot> cached(StorageId id) {
            return delegate.cached(id);
        }

        @Override
        public StorageProvider providerFor(StorageId id) {
            return delegate.providerFor(id);
        }

        @Override
        public List<StorageRef> knownStorages() {
            return delegate.knownStorages();
        }
    }

    /** Append-only in-memory ledger log for journal-less wiring/tests (no cross-restart replay). */
    public static final class MemoryLedgerLog implements LedgerLog {
        private final Map<ScopeId, List<String>> lines = new LinkedHashMap<>();

        @Override
        public void append(ScopeId scope, String line) {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(line, "line");
            lines.computeIfAbsent(scope, key -> new ArrayList<>()).add(line);
        }

        @Override
        public List<String> replay(ScopeId scope) {
            Objects.requireNonNull(scope, "scope");
            return List.copyOf(lines.getOrDefault(scope, List.of()));
        }
    }
}
