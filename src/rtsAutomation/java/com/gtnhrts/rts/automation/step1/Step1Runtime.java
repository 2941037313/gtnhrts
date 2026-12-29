package com.gtnhrts.rts.automation.step1;

import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskAction;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.api.nav.NavigationService;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.SyntheticInputPort;
import com.gtnhrts.rts.automation.input.InputOwnerSource;
import com.gtnhrts.rts.api.plan.PlanService;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.automation.interact.window.McWindowGameBridge;
import com.gtnhrts.rts.automation.interact.window.WindowExecutor;
import com.gtnhrts.rts.automation.interact.window.WindowExecutorPolicy;
import com.gtnhrts.rts.automation.nav.exec.PathExecutionConfig;
import com.gtnhrts.rts.automation.nav.exec.PathExecutionDiagnostics;
import com.gtnhrts.rts.automation.nav.exec.PathExecutionService;
import com.gtnhrts.rts.automation.nav.world.DefaultNavigationService;
import com.gtnhrts.rts.automation.nav.world.NavPlanningFacade;
import com.gtnhrts.rts.automation.recipe.vanilla.McVanillaRecipeScanner;
import com.gtnhrts.rts.automation.recipe.vanilla.VanillaCraftingIndex;
import com.gtnhrts.rts.automation.step1.order.CraftOrderDriver;
import com.gtnhrts.rts.automation.step1.order.OrderQueueAction;
import com.gtnhrts.rts.automation.step1.order.OrderQueueResult;
import com.gtnhrts.rts.automation.step1.order.OrderQueueRuntime;
import com.gtnhrts.rts.automation.step1.order.OrderQueueView;
import com.gtnhrts.rts.automation.step1.order.WindowCraftWorkbenchPort;
import com.gtnhrts.rts.automation.step1.contract.Step1OrderIntake;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanCommands;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanPreview;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanService;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanSession;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageCommands;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageService;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageWiring;
import com.gtnhrts.rts.automation.step1.world.Step1WorldDiscovery;
import com.gtnhrts.rts.automation.step1.world.Step1WorldService;
import com.gtnhrts.rts.automation.storage.registry.StorageDiscoveryService;
import com.gtnhrts.rts.automation.world.WorldRevisionTracker;
import com.gtnhrts.rts.automation.world.WorldTileEntityQuery;
import com.gtnhrts.rts.core.command.CommandRegistry;
import com.gtnhrts.rts.core.command.StatusSource;
import com.gtnhrts.rts.core.event.DomainEventBus;
import com.gtnhrts.rts.core.ledger.JournalLedgerLog;
import com.gtnhrts.rts.core.runtime.Clock;
import com.gtnhrts.rts.core.runtime.GenerationSource;
import com.gtnhrts.rts.core.runtime.Ticker;
import com.gtnhrts.rts.core.store.Journal;
import com.gtnhrts.rts.core.task.store.TaskKindRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.GameSettings;

/**
 * W7 world-scoped composition root for the first-step catch-up loop. It owns one session per world
 * and registers nothing per world: drivers, flow handlers, commands and the plan facade are
 * register-once at module load and resolve the current session through this object's suppliers.
 *
 * <p>The session is best-effort: when the live world/host is unavailable (headless tests, no
 * client player) {@link #activate} still succeeds with capability rows reported as unavailable and
 * no fake targets, stock or receipts are produced.
 */
public final class Step1Runtime {
    public static final String VERSION = "0.2.0.4";
    private static final String MODULE = "automation.step1";
    private static final String DIAG_PREFIX = "RTS-STEP1";

    private final RtsContext ctx;
    private final DiagnosticSink diagnostics;
    private final TaskService tasks;
    private final WorldQuery world;
    private final com.gtnhrts.rts.automation.world.WorldReadSource readSource;
    private final WorldTileEntityQuery tiles;
    private final WorldRevisionTracker revisions;
    private final GenerationSource generations;
    private final Clock clock;
    private final Ticker ticker;
    private final PlayerControl control;
    private final TaskKindRegistry drivers;
    private final CommandRegistry commands;
    private final RtsServices rtsServices;
    private final Journal journal;
    private final RecipePlanService planService;

    private volatile Session session;
    private volatile boolean enabled = true;
    private volatile boolean closed;
    private long sessionSeq;

    public Step1Runtime(RtsContext ctx, TaskService tasks, WorldQuery world,
            com.gtnhrts.rts.automation.world.WorldReadSource readSource,
            WorldTileEntityQuery tiles, WorldRevisionTracker revisions,
            GenerationSource generations, Clock clock, Ticker ticker, PlayerControl control,
            TaskKindRegistry drivers, CommandRegistry commands, Journal journal) {
        this.ctx = Objects.requireNonNull(ctx, "ctx");
        this.diagnostics = ctx.diagnostics();
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.world = Objects.requireNonNull(world, "world");
        this.readSource = Objects.requireNonNull(readSource, "readSource");
        this.tiles = Objects.requireNonNull(tiles, "tiles");
        this.revisions = Objects.requireNonNull(revisions, "revisions");
        this.generations = Objects.requireNonNull(generations, "generations");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.control = Objects.requireNonNull(control, "control");
        this.drivers = Objects.requireNonNull(drivers, "drivers");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.rtsServices = ctx.services().require(RtsServices.class);
        this.journal = Objects.requireNonNull(journal, "journal");
        this.planService = new RecipePlanService(this::currentPlanSession);
    }

    public ModuleId owner() {
        return new ModuleId(MODULE);
    }

    /** The register-once PlanService facade; W7 registers this once instead of a bare engine. */
    public PlanService planService() {
        return planService;
    }

    /**
     * Registers every register-once hook owned by the first-step composition. Returns the number
     * of commands registered for diagnostics; duplicate registration fails loudly.
     */
    public int registerOnce() {
        Step1StorageWiring.registerDrivers(drivers, this::currentStorage);
        drivers.register(new CraftOrderDriver(this::currentOrderQueue));
        Step1StorageWiring.registerFlowHandlers(
                ctx.services().require(com.gtnhrts.rts.core.action.InstructionHandlerRegistry.class),
                this::currentStorage);
        Step1StorageCommands.register(commands, owner(), this::currentStorage, tasks,
                this::markExplicitStart);
        int commandsRegistered = Step1StorageCommands.COMMANDS.size();
        commandsRegistered += new RecipePlanCommands(this::currentPlanSession).register(commands, owner());
        return commandsRegistered;
    }

    public boolean enabled() {
        return enabled && !closed;
    }

    public void setEnabled(boolean next) {
        enabled = next;
        if (!next) {
            deactivate();
        }
    }

    // ------------------------------------------------------------------ session accessors

    public boolean active() {
        return session != null;
    }

    public Step1StorageService currentStorage() {
        Session s = session;
        return s == null ? null : s.storage;
    }

    public OrderQueueRuntime currentOrderQueue() {
        Session s = session;
        return s == null ? null : s.orderQueue;
    }

    public RecipePlanSession currentPlanSession() {
        Session s = session;
        return s == null ? null : s.planSession;
    }

    public Step1WorldService currentWorld() {
        Session s = session;
        return s == null ? null : s.worldService;
    }

    public WindowExecutor currentWindows() {
        Session s = session;
        return s == null ? null : s.windows;
    }

    public OrderQueueView queueView() {
        OrderQueueRuntime queue = currentOrderQueue();
        return queue == null ? null : queue.view();
    }

    public RecipePlanPreview preview(String planId) {
        RecipePlanSession plan = currentPlanSession();
        if (plan == null || planId == null || planId.isBlank()) return null;
        return plan.findPreview(new com.gtnhrts.rts.api.plan.PlanId(planId)).orElse(null);
    }

    public Optional<Step1StorageService.UiSnapshot> storageSnapshot() {
        Step1StorageService storage = currentStorage();
        return storage == null ? Optional.empty() : Optional.of(storage.uiSnapshot());
    }

    public boolean automationWindowActive() {
        Session s = session;
        if (s == null || s.windows == null) return false;
        try {
            return s.windows.automationOwnsOrOpeningWindow();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    public boolean isOrderTask(TaskId id) {
        if (id == null) return false;
        try {
            Optional<TaskView> view = tasks.find(id);
            return view.isPresent() && OrderQueueRuntime.TASK_KIND.equals(view.get().spec().kind());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** Maps one UI task action for a craft order onto the order queue coordinator. */
    public OrderQueueResult orderAction(TaskAction action, TaskId id, long tick) {
        Session s = session;
        if (s == null || s.orderQueue == null) {
            return OrderQueueResult.rejected(id == null ? "" : id.canonical(), "RTS-STEP1-035",
                    "rts.automation.step1.order.not_available", com.gtnhrts.rts.api.core.TaskState.DRAFT, 0L);
        }
        OrderQueueAction mapped;
        try {
            mapped = switch (action) {
                case PAUSE -> OrderQueueAction.PAUSE;
                case RESUME -> OrderQueueAction.RESUME;
                case CANCEL -> OrderQueueAction.CANCEL;
                case ACKNOWLEDGE -> OrderQueueAction.ACKNOWLEDGE;
                default -> null;
            };
        } catch (RuntimeException unavailable) {
            mapped = null;
        }
        if (mapped == null) {
            return OrderQueueResult.rejected(id == null ? "" : id.canonical(), "RTS-STEP1-031",
                    "rts.automation.step1.order.bad_state", com.gtnhrts.rts.api.core.TaskState.DRAFT, 0L);
        }
        try {
            OrderQueueResult result = s.orderQueue.action(tick, id, mapped);
            return result;
        } catch (RuntimeException failure) {
            emit("RTS-STEP1-031", Severity.WARN, "rts.automation.step1.order.bad_state", "phase", "action");
            return OrderQueueResult.rejected(id == null ? "" : id.canonical(), "RTS-STEP1-031",
                    "rts.automation.step1.order.bad_state", com.gtnhrts.rts.api.core.TaskState.DRAFT, 0L);
        }
    }

    // ------------------------------------------------------------------ world lifecycle

    /**
     * Creates the world-scoped session. Never throws for a missing live world or optional host
     * adapter: the session stays "not ready" and capability rows report why. W7 calls this after
     * {@code AutomationRuntime} created the current TaskService.
     */
    public boolean activate(ScopeId playerScope, long worldRevision) {
        if (closed || !enabled) return false;
        if (playerScope == null) return false;
        deactivate();
        long seq = ++sessionSeq;
        Step1WorldService worldService = null;
        McWindowGameBridge bridge = null;
        WindowExecutor windows = null;
        Step1StorageService storage = null;
        NavigationService navigation = null;
        OrderQueueRuntime orderQueue = null;
        RecipePlanSession planSession = null;
        String degraded = "";
        try {
            StorageDiscoveryService discovery = Step1WorldDiscovery.newDiscovery(world, tiles, readSource,
                    diagnostics);
            worldService = Step1WorldService.create(world, readSource, discovery, ticker, diagnostics);
        } catch (RuntimeException | LinkageError failure) {
            degraded = "world-unavailable";
            debugFailure(failure);
        }
        if (worldService != null) {
            try {
                worldService.install();
            } catch (RuntimeException | LinkageError failure) {
                degraded = "world-unavailable";
                debugFailure(failure);
            }
            try {
                bridge = new McWindowGameBridge();
                bridge.installReceiptHook();
                windows = new WindowExecutor(WindowExecutorPolicy.defaults(), bridge,
                        worldService.windowDirectory(), control, ticker, world);
            } catch (RuntimeException | LinkageError failure) {
                degraded = degraded.isEmpty() ? "window-unavailable" : degraded;
                debugFailure(failure);
                if (bridge != null) {
                    try { bridge.uninstallReceiptHook(); } catch (RuntimeException ignored) { }
                    bridge = null;
                }
                windows = null;
            }
        }
        if (windows != null) {
            try {
                UUID playerUuid = playerScope.playerId();
                if (playerUuid == null) throw new IllegalStateException("player scope required");
                storage = Step1StorageService.create(worldService, windows, control, ticker, rtsServices,
                        world, diagnostics, java.time.Clock.systemUTC(), playerScope, tasks,
                        new JournalLedgerLog(journal), worldService.scopeKey(), playerUuid);
            } catch (RuntimeException | LinkageError failure) {
                degraded = degraded.isEmpty() ? "storage-unavailable" : degraded;
                debugFailure(failure);
                storage = null;
            }
        }
        if (storage != null) {
            try {
                navigation = createNavigation();
                VanillaCraftingIndex index = new VanillaCraftingIndex(new McVanillaRecipeScanner());
                WindowCraftWorkbenchPort workbench = new WindowCraftWorkbenchPort(windows);
                orderQueue = new OrderQueueRuntime(tasks, control, control::canAutoRun, worldService,
                        storage, index, navigation, workbench,
                        (taskId, status, t) -> {
                            Step1StorageService live = currentStorage();
                            if (live != null) live.syncAfterOrderFetch(taskId, status, t);
                        });
                DomainEventBus events = ctx.services().find(DomainEventBus.class).orElse(null);
                planSession = new RecipePlanSession(playerScope.toString(),
                        () -> generations.current().value(), this::planWorldRevision, ticker::tick, clock,
                        worldService, storage, this::acceptOrder, index, events, diagnostics,
                        RecipePlanSession.DEFAULT_MAX_PREVIEW_AGE_TICKS);
            } catch (RuntimeException | LinkageError failure) {
                degraded = degraded.isEmpty() ? "plan-unavailable" : degraded;
                debugFailure(failure);
                planSession = null;
                orderQueue = null;
            }
        }
        Session created = new Session(seq, worldService, bridge, windows, storage, navigation,
                orderQueue, planSession, playerScope, worldRevision, degraded);
        this.session = created;
        emit("RTS-STEP1-000", Severity.INFO, degraded.isEmpty()
                        ? "rts.automation.step1.runtime.ready" : "rts.automation.step1.runtime.degraded",
                "world", degraded.isEmpty() ? "active" : degraded);
        return true;
    }

    private static void debugFailure(Throwable failure) {
        if (Boolean.getBoolean("gtnhrts.step1.debug")) {
            failure.printStackTrace();
        }
    }

    /**
     * World revision used by the plan session. It follows the W2 scan revision instead of the
     * shared tracker's latest value: navigation/tool snapshots with a different scan scope bump the
     * shared tracker without changing the directory revision, and using that value would make
     * every preview/order look stale while the station snapshot is still the current one. W2
     * refreshes its directory on real world changes; the stock/catalog/station digests still guard
     * freshness.
     */
    private long planWorldRevision() {
        Session s = session;
        if (s != null && s.worldService != null) {
            try {
                Step1StationSource.Snapshot snapshot = s.worldService.snapshot().orElse(null);
                if (snapshot != null) return snapshot.worldRevision();
            } catch (RuntimeException unavailable) {
                // Fall through to the shared tracker.
            }
        }
        return revisions.current();
    }

    /** Stops the session; never throws and never resumes work. Safe to call repeatedly. */
    public void deactivate() {
        Session current = session;
        if (current == null) return;
        session = null;
        safeShutdown(current.worldService, current.bridge, current.windows, current.storage,
                current.orderQueue, current.planSession);
    }

    private void safeShutdown(Step1WorldService worldService, McWindowGameBridge bridge,
            WindowExecutor windows, Step1StorageService storage, OrderQueueRuntime orderQueue,
            RecipePlanSession planSession) {
        if (orderQueue != null) {
            try { orderQueue.shutdown("world-exit"); } catch (RuntimeException ignored) { }
        }
        if (windows != null) {
            try {
                windows.activeSession().ifPresent(rec -> windows.abortPending(rec, "world_exit"));
            } catch (RuntimeException ignored) { }
        }
        if (bridge != null) {
            try { bridge.uninstallReceiptHook(); } catch (RuntimeException ignored) { }
            try { bridge.receiptObserver().invalidate(); } catch (RuntimeException ignored) { }
        }
        if (planSession != null) {
            try { planSession.close(); } catch (RuntimeException ignored) { }
        }
        if (storage != null) {
            try { storage.dispose(); } catch (RuntimeException ignored) { }
        }
        if (worldService != null) {
            try { worldService.dispose(); } catch (RuntimeException ignored) { }
        }
    }

    /** Per-tick pre-scheduler hook: refresh world facts, then promote the next order if allowed. */
    public void beforeSchedulerTick(long tick) {
        Session s = session;
        if (s == null || closed) return;
        rearmAfterExplicitOrder(s, tick);
        if (s.worldService != null) {
            try { s.worldService.onTick(tick); } catch (RuntimeException failure) { tickFailure("world"); }
        }
        if (s.storage != null) {
            try { s.storage.onTick(tick); } catch (RuntimeException failure) { tickFailure("storage"); }
        }
        if (s.orderQueue != null) {
            try { s.orderQueue.tick(tick); } catch (RuntimeException failure) { tickFailure("order"); }
        }
    }

    /**
     * Post-scheduler settlement: once a step-1 task is terminal, confirm the part of its STOCK
     * reservations already observed as loaded and release the unconfirmed remainder, so a finished
     * or cancelled task (including a legacy RECOVERING order cancelled after restart) never leaks
     * availability. Tasks in NEEDS_ATTENTION/RECOVERING are deliberately left untouched until an
     * explicit cancel settles them (no double-spend on an unknown scene).
     */
    public void afterSchedulerTick(long tick) {
        Session s = session;
        if (s == null || closed || s.storage == null) return;
        try {
            for (TaskView view : tasks.list(com.gtnhrts.rts.api.core.TaskFilter.all())) {
                String kind = view.spec().kind().id();
                boolean craft = "step1.craft_order".equals(kind);
                if (craft) {
                    TaskState state = view.state();
                    if (state == TaskState.NEEDS_ATTENTION || state == TaskState.FAILED) {
                        // A failed/uncertain order may have moved items part-way; exact stock is no
                        // longer trustworthy until a real check. Reserved STOCK stays held.
                        if (s.invalidatedOrders.add(view.id())) {
                            try { s.storage.invalidateStockAfterOrder(tick); } catch (RuntimeException ignored) { }
                        }
                    } else if (state == TaskState.COMPLETED || state == TaskState.CANCELLED) {
                        if (s.refreshedOrders.add(view.id())) {
                            try { s.storage.refreshStockAfterOrder(tick); } catch (RuntimeException ignored) {
                                s.refreshedOrders.remove(view.id());
                            }
                        }
                    }
                }
                if (!view.state().isTerminal()) continue;
                if (!craft && !"step1.inventory_check".equals(kind)
                        && !"step1.storage_transfer".equals(kind)) continue;
                if (s.settledReservations.add(view.id())) {
                    try {
                        s.storage.settleTaskReservations(view.id(), tick);
                    } catch (RuntimeException ignored) {
                        s.settledReservations.remove(view.id());
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Settlement is retried on the next tick.
        }
    }

    /**
     * Explicit order confirmation is a user start intent: if opening the Commander UI already
     * yielded control to the player, re-arm only after the player-owned screen is closed. Manual
     * movement/takeover without a new order never re-arms, and no running order auto-resumes.
     */
    private void rearmAfterExplicitOrder(Session s, long tick) {
        if (!s.startRequested) return;
        ControlOwner owner = control.owner();
        if (owner == ControlOwner.AUTO) {
            s.startRequested = false;
            return;
        }
        // Only the GUI-open yield is auto-rearmed for an explicit order/storage command. A manual
        // takeover (physical input -> PLAYER/MANUAL_INPUT) in the same tick after closing the
        // screen must win and is never overridden by the pending start intent.
        if (owner != ControlOwner.WAITING_PLAYER) return;
        if (control.reason() != PlayerControl.Reason.GUI_OPEN) return;
        if (!worldLayerActive()) return;
        try {
            control.requestAutoAfterPlayer(tick);
        } catch (RuntimeException unavailable) {
            return;
        }
        if (control.owner() == ControlOwner.AUTO) s.startRequested = false;
    }

    /** Records explicit user intent from an accepted order or storage command. */
    private void markExplicitStart() {
        Session s = session;
        if (s != null) s.startRequested = true;
    }

    private static boolean worldLayerActive() {
        try {
            Minecraft minecraft = Minecraft.getMinecraft();
            return minecraft != null && minecraft.currentScreen == null && minecraft.thePlayer != null
                    && minecraft.theWorld != null;
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    /** Wrapper around the order queue intake that records the explicit start intent. */
    private Step1OrderIntake.Result acceptOrder(Step1OrderIntake.Request request, long tick) {
        OrderQueueRuntime queue = currentOrderQueue();
        if (queue == null) {
            return Step1OrderIntake.Result.rejected("RTS-STEP1-035", "rts.automation.step1.order.not_available", 0L);
        }
        Step1OrderIntake.Result result = queue.accept(request, tick);
        if (result.accepted()) {
            Session s = session;
            if (s != null) s.startRequested = true;
        }
        return result;
    }

    private void tickFailure(String phase) {
        emit("RTS-STEP1-051", Severity.WARN, "rts.automation.step1.runtime.tick_failed", "phase", phase);
    }

    private NavigationService createNavigation() {
        if (!ctx.services().find(InputOwnerSource.class).isPresent()
                || !ctx.services().find(SyntheticInputPort.class).isPresent()) {
            return null;
        }
        GameSettings settings;
        try {
            Minecraft minecraft = Minecraft.getMinecraft();
            settings = minecraft == null ? null : minecraft.gameSettings;
        } catch (RuntimeException | LinkageError unavailable) {
            settings = null;
        }
        if (settings == null || settings.keyBindForward == null || settings.keyBindJump == null
                || settings.keyBindSneak == null) {
            return null;
        }
        int forward;
        int jump;
        int sneak;
        try {
            forward = settings.keyBindForward.getKeyCode();
            jump = settings.keyBindJump.getKeyCode();
            sneak = settings.keyBindSneak.getKeyCode();
        } catch (RuntimeException unavailable) {
            return null;
        }
        if (forward <= 0 || jump <= 0 || sneak <= 0 || forward == jump || forward == sneak || jump == sneak) {
            return null;
        }
        try {
            PathExecutionConfig config = PathExecutionConfig.standard(forward, jump, sneak,
                    () -> Minecraft.getMinecraft() == null || Minecraft.getMinecraft().func_152345_ab());
            InputOwnerSource ownerSource = ctx.services().require(InputOwnerSource.class);
            SyntheticInputPort input = ctx.services().require(SyntheticInputPort.class);
            NavPlanningFacade planning = ctx.services().find(NavPlanningFacade.class)
                    .orElseGet(() -> NavPlanningFacade.live(clock));
            return new DefaultNavigationService(planning,
                    planner -> new PathExecutionService(config, control, world, ownerSource, input,
                            planner, new PathExecutionDiagnostics()));
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    // ------------------------------------------------------------------ status / diagnostics

    /** Live capability rows for {@code /rts2 status}; never contains secrets or raw paths. */
    public List<StatusSource.StatusRow> statusRows(String version) {
        String v = version == null || version.isEmpty() ? VERSION : version;
        Session s = session;
        List<StatusSource.StatusRow> rows = new ArrayList<>();
        boolean running = s != null && !closed && enabled;
        String degraded = running ? s.degradedReason : "";
        String noWorld = unavailableReason();
        rows.add(row("step1.world", v, running && s.worldService != null,
                running ? (degraded.isEmpty() ? "no-world-service" : degraded) : noWorld));
        rows.add(row("step1.window", v, running && s.windows != null,
                running ? (degraded.isEmpty() ? "no-window" : degraded) : noWorld));
        rows.add(row("step1.storage", v, running && s.storage != null,
                running ? (degraded.isEmpty() ? "no-storage" : degraded) : noWorld));
        rows.add(row("step1.recipe", v, running && s.planSession != null,
                running ? (degraded.isEmpty() ? "no-recipe" : degraded) : noWorld));
        rows.add(row("step1.order", v, running && s.orderQueue != null,
                running ? (degraded.isEmpty() ? "no-order-queue" : degraded) : noWorld));
        rows.add(row("step1.nav", v, running && s.navigation != null,
                running ? (degraded.isEmpty() ? "nav-unavailable" : degraded) : noWorld));
        boolean input = ctx.services().find(SyntheticInputPort.class).isPresent()
                && ctx.services().find(InputOwnerSource.class).isPresent();
        rows.add(new StatusSource.StatusRow("step1.input", v,
                input ? ModuleState.ENABLED : ModuleState.DISABLED, input ? "" : "input-unavailable"));
        return rows;
    }

    private String unavailableReason() {
        if (closed) return "runtime-closed";
        if (!enabled) return "module-disabled";
        return "no-world";
    }

    private static StatusSource.StatusRow row(String id, String version, boolean enabled, String reason) {
        return new StatusSource.StatusRow(id, version, enabled ? ModuleState.ENABLED : ModuleState.DISABLED,
                enabled ? "" : reason);
    }

    private void emit(String code, Severity severity, String messageKey, String phase, String detail) {
        try {
            Map<String, String> fields = Map.of("message_key", messageKey, "phase", phase,
                    "detail", detail == null ? "" : detail);
            diagnostics.emit(new DiagnosticEvent(0L, clock.epochMillis(), MODULE, code, severity, null,
                    "step1", fields, null, null));
        } catch (RuntimeException ignored) {
            // Diagnostics are observational.
        }
    }

    /** Releases the runtime for module disable/unload; no further activation is allowed. */
    public void close() {
        if (closed) return;
        closed = true;
        deactivate();
    }

    private static final class Session {
        final long sequence;
        final Step1WorldService worldService;
        final McWindowGameBridge bridge;
        final WindowExecutor windows;
        final Step1StorageService storage;
        final NavigationService navigation;
        final OrderQueueRuntime orderQueue;
        final RecipePlanSession planSession;
        final ScopeId scope;
        final long worldRevision;
        final String degradedReason;
        final java.util.Set<TaskId> settledReservations = new java.util.LinkedHashSet<>();
        final java.util.Set<TaskId> refreshedOrders = new java.util.LinkedHashSet<>();
        final java.util.Set<TaskId> invalidatedOrders = new java.util.LinkedHashSet<>();
        volatile boolean startRequested;

        Session(long sequence, Step1WorldService worldService, McWindowGameBridge bridge,
                WindowExecutor windows, Step1StorageService storage, NavigationService navigation,
                OrderQueueRuntime orderQueue, RecipePlanSession planSession, ScopeId scope,
                long worldRevision, String degradedReason) {
            this.sequence = sequence;
            this.worldService = worldService;
            this.bridge = bridge;
            this.windows = windows;
            this.storage = storage;
            this.navigation = navigation;
            this.orderQueue = orderQueue;
            this.planSession = planSession;
            this.scope = scope;
            this.worldRevision = worldRevision;
            this.degradedReason = degradedReason == null ? "" : degradedReason;
        }
    }
}
