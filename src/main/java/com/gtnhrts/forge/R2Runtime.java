package com.gtnhrts.forge;

import com.gtnhrts.forge.command.Rts2CommandBridge;
import com.gtnhrts.forge.discover.ForgeOptionalModProbe;
import com.gtnhrts.forge.discover.RtsModuleDiscovery;
import com.gtnhrts.forge.input.ForgeInputConfig;
import com.gtnhrts.forge.input.ForgeInputHost;
import com.gtnhrts.forge.platform.ForgeExecutor;
import com.gtnhrts.forge.platform.ForgeLogSink;
import com.gtnhrts.forge.platform.ForgeMainThread;
import com.gtnhrts.forge.platform.ForgeRtsServices;
import com.gtnhrts.forge.render.ForgeProjectionRenderBridge;
import com.gtnhrts.forge.ui.UiModule;
import com.gtnhrts.rts.architect.projection.ProjectionRenderHost;
import com.gtnhrts.rts.automation.AutomationRuntime;
import com.gtnhrts.rts.api.config.ConfigService;
import com.gtnhrts.rts.api.config.ConfigSnapshot;
import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ext.Contribution;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.api.module.ServiceRegistry;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.SyntheticInputPort;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.automation.input.InputBridgeDiagnostics;
import com.gtnhrts.rts.automation.input.InputOwnerSource;
import com.gtnhrts.rts.automation.input.PhysicalInputPolicy;
import com.gtnhrts.rts.automation.step1.Step1Runtime;
import com.gtnhrts.rts.core.action.InstructionHandlerRegistry;
import com.gtnhrts.rts.core.async.AsyncTaskService;
import com.gtnhrts.rts.core.async.DefaultAsyncTaskService;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.core.command.CommandLog;
import com.gtnhrts.rts.core.command.CommandRegistry;
import com.gtnhrts.rts.core.command.CommandRegistryImpl;
import com.gtnhrts.rts.core.command.BuiltinRts2Commands;
import com.gtnhrts.rts.core.command.CommandBusImpl;
import com.gtnhrts.rts.core.command.JournalCommandLog;
import com.gtnhrts.rts.core.command.StatusSource;
import com.gtnhrts.rts.core.diag.DiagnosticExportService;
import com.gtnhrts.rts.core.diag.DiagnosticExporter;
import com.gtnhrts.rts.core.diag.DiagnosticService;
import com.gtnhrts.rts.core.diag.ExportEnvironment;
import com.gtnhrts.rts.core.diag.ModuleExport;
import com.gtnhrts.rts.core.diag.Redactor;
import com.gtnhrts.rts.core.event.DomainEventBus;
import com.gtnhrts.rts.core.event.InMemoryEventBus;
import com.gtnhrts.rts.core.log.LogService;
import com.gtnhrts.rts.core.log.NioLogFileOps;
import com.gtnhrts.rts.core.log.RtsLog;
import com.gtnhrts.rts.core.module.config.ConfigFileOps;
import com.gtnhrts.rts.core.module.config.ConfigServiceImpl;
import com.gtnhrts.rts.core.module.config.FileSecretStore;
import com.gtnhrts.rts.core.module.config.NioConfigFileOps;
import com.gtnhrts.rts.core.module.config.SecretStore;
import com.gtnhrts.rts.core.module.registry.ModuleCandidate;
import com.gtnhrts.rts.core.module.registry.ModuleRegistry;
import com.gtnhrts.rts.core.module.registry.ModuleStatus;
import com.gtnhrts.rts.core.perm.CapabilityGrant;
import com.gtnhrts.rts.core.perm.DefaultPermissionService;
import com.gtnhrts.rts.core.perm.PermissionAssembly;
import com.gtnhrts.rts.core.perm.PermissionPoints;
import com.gtnhrts.rts.core.perm.PermissionPolicyAssembler;
import com.gtnhrts.rts.core.perm.PermissionService;
import com.gtnhrts.rts.core.runtime.Clock;
import com.gtnhrts.rts.core.runtime.Executor;
import com.gtnhrts.rts.core.runtime.GenerationSource;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.RuntimeCodes;
import com.gtnhrts.rts.core.runtime.SystemClock;
import com.gtnhrts.rts.core.runtime.TickCounter;
import com.gtnhrts.rts.core.runtime.TickPipeline;
import com.gtnhrts.rts.core.runtime.Ticker;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.DataStoreImpl;
import com.gtnhrts.rts.core.store.Journal;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.core.store.NioStoreFileOps;
import com.gtnhrts.rts.core.text.ClasspathTextSource;
import com.gtnhrts.rts.core.text.TextLocale;
import com.gtnhrts.rts.core.text.TextResolver;
import com.gtnhrts.rts.core.text.TextService;
import com.gtnhrts.rts.core.view.InMemoryViewStore;
import com.gtnhrts.rts.core.view.ViewStore;
import cpw.mods.fml.common.discovery.ASMDataTable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.IChatComponent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Single client-side R2 runtime instance owned by the mod entry. Construction is on the client main
 * thread during pre-init; no static mutable state is kept here.
 */
public final class R2Runtime {

    private static final String MOD_ID = "gtnhrts";
    private static final String CORE_ID = "core";
    private static final String GLOBAL_SCOPE = "global";
    private static final int ASYNC_MAX_PENDING = 64;
    private static final Logger FALLBACK_LOG = LogManager.getLogger("gtnhrts.r2");

    private final Path gameDir;
    private final String appVersion;
    private final Redactor redactor;
    private final java.time.Clock wallClock;
    private final DiagnosticService diagnosticService;
    private final LogService logService;
    private final RtsLog bootLog;
    private final TickCounter tickCounter;
    private final TickPipeline tickPipeline;
    private final GenerationSource generationSource;
    private final ForgeMainThread mainThread;
    private final ForgeExecutor executor;
    private final DataStoreImpl dataStore;
    private final ModuleRegistry moduleRegistry;
    private final ConfigServiceImpl config;
    private final TextService textService;
    private final DiagnosticExporter exporter;
    private final ForgeRtsServices rtsServices;
    private final DomainEventBus eventBus;
    private final ViewStore viewStore;
    private final DefaultAsyncTaskService asyncService;
    private final InstructionHandlerRegistry instructionHandlers;
    private final CommandRegistry commandRegistry;
    private final CommandBusImpl globalCommandBus;
    private final CommandBus scopedCommandBus;

    private volatile String activeScopeKey = GLOBAL_SCOPE;
    private volatile long worldRevision;
    private ScopeId activeBaseScope;
    private volatile CommandBusImpl activeCommandBus;
    private boolean playerScopedBus;
    private boolean permissionRegistered;
    private boolean ready;
    private boolean closed;
    private ForgeInputHost inputHost;

    R2Runtime(Path gameDir, String appVersion, ASMDataTable asmData) {
        this.gameDir = Objects.requireNonNull(gameDir, "gameDir").toAbsolutePath().normalize();
        this.appVersion = Objects.requireNonNull(appVersion, "appVersion");
        Objects.requireNonNull(asmData, "asmData");
        this.redactor = new Redactor();
        this.wallClock = java.time.Clock.systemUTC();
        Path logDir = this.gameDir.resolve("logs").resolve("gtnhrts-r2");
        this.diagnosticService = new DiagnosticService(logDir, wallClock, redactor, new NioLogFileOps(), "r2");
        this.logService = new LogService(logDir, wallClock, new NioLogFileOps(), redactor,
                diagnosticService, new ForgeLogSink());
        this.bootLog = logService.forModule("forge.boot");
        this.mainThread = new ForgeMainThread(diagnosticService);
        this.executor = new ForgeExecutor(diagnosticService);
        this.generationSource = new GenerationSource();
        this.tickPipeline = new TickPipeline(this::onTickFailure);
        this.tickCounter = new TickCounter();
        this.dataStore = new DataStoreImpl(DataRoot.of(this.gameDir), new KindRegistry(), new NioStoreFileOps(),
                wallClock, diagnosticService, "r2");
        this.dataStore.recoverJournal();
        ConfigFileOps configOps = new NioConfigFileOps(this.gameDir);
        SecretStore secrets = new FileSecretStore(configOps);
        this.moduleRegistry = new ModuleRegistry(diagnosticService, new ForgeOptionalModProbe(), configOps, secrets);
        this.config = moduleRegistry.config();
        this.textService = new TextService(new ClasspathTextSource(), diagnosticService);
        this.exporter = new DiagnosticExporter(diagnosticService, redactor, wallClock, new NioLogFileOps(),
                DataRoot.of(this.gameDir).directory(), this::exportEnvironment);
        this.rtsServices = new ForgeRtsServices(moduleRegistry.services());
        this.eventBus = new InMemoryEventBus();
        this.viewStore = new InMemoryViewStore();
        this.asyncService = new DefaultAsyncTaskService(executor, mainThread, tickCounter, SystemClock.INSTANCE,
                generationSource, this::currentWorldRevision, () -> 0L, eventBus, ASYNC_MAX_PENDING);
        this.instructionHandlers = new InstructionHandlerRegistry();
        this.commandRegistry = new CommandRegistryImpl(diagnosticService);
        BuiltinRts2Commands.register(commandRegistry, this::statusRows, rtsServices, appVersion);
        this.globalCommandBus = newCommandBus(ScopeId.global());
        this.activeCommandBus = globalCommandBus;
        this.scopedCommandBus = new ScopedCommandBus();
        List<ModuleCandidate> candidates = new RtsModuleDiscovery().discover(asmData, this);
        moduleRegistry.registerDiscovered(candidates);
        moduleRegistry.installAll();
        applyConfiguredLogLevel();
        Rts2CommandBridge.register(scopedCommandBus, commandRegistry, this::sendCommandFeedback,
                () -> new CommandId(UUID.randomUUID()), diagnosticService);
        Optional<ModuleStatus> core = moduleRegistry.status(new ModuleId(CORE_ID));
        if (core.isEmpty() || core.get().state() != ModuleState.ENABLED) {
            emitDiagnostic("forge.boot", "RTS-MOD-012", Severity.ERROR, "rts.core.module.coreNotEnabled",
                    Map.of("phase", "install"));
        }
    }

    private CommandBusImpl newCommandBus(ScopeId scope) {
        CommandLog log = new JournalCommandLog(dataStore.journal());
        return new CommandBusImpl(scope, commandRegistry, log, diagnosticService, mainThread, tickCounter,
                wallClock, "r2");
    }

    private void applyConfiguredLogLevel() {
        try {
            Object raw = config.snapshot().values().get("rts.core.log.level");
            logService.applyLevel(raw == null ? "INFO" : String.valueOf(raw));
        } catch (RuntimeException failure) {
            logService.applyLevel("INFO");
        }
    }

    /** Called by CoreModule.onLoad; registers only platform/runtime services owned by core. */
    public void registerCoreServices(RtsContext context) {
        Objects.requireNonNull(context, "context");
        ModuleId owner = context.moduleId();
        ServiceRegistry services = context.services();
        provide(services, owner, DiagnosticSink.class, diagnosticService);
        provide(services, owner, DiagnosticService.class, diagnosticService);
        provide(services, owner, DiagnosticExportService.class, exporter);
        provide(services, owner, DiagnosticExporter.class, exporter);
        provide(services, owner, TextService.class, textService);
        provide(services, owner, TextResolver.class, textService);
        provide(services, owner, DataStoreImpl.class, dataStore);
        provide(services, owner, DataStore.class, dataStore);
        provide(services, owner, Journal.class, dataStore.journal());
        provide(services, owner, Clock.class, SystemClock.INSTANCE);
        provide(services, owner, Ticker.class, tickCounter);
        provide(services, owner, TickCounter.class, tickCounter);
        provide(services, owner, TickPipeline.class, tickPipeline);
        provide(services, owner, GenerationSource.class, generationSource);
        provide(services, owner, MainThread.class, mainThread);
        provide(services, owner, ForgeMainThread.class, mainThread);
        provide(services, owner, Executor.class, executor);
        provide(services, owner, ForgeExecutor.class, executor);
        provide(services, owner, DomainEventBus.class, eventBus);
        provide(services, owner, InMemoryEventBus.class, (InMemoryEventBus) eventBus);
        provide(services, owner, ViewStore.class, viewStore);
        provide(services, owner, InMemoryViewStore.class, (InMemoryViewStore) viewStore);
        provide(services, owner, AsyncTaskService.class, asyncService);
        provide(services, owner, DefaultAsyncTaskService.class, asyncService);
        provide(services, owner, CommandRegistry.class, commandRegistry);
        provide(services, owner, CommandBus.class, scopedCommandBus);
        provide(services, owner, InstructionHandlerRegistry.class, instructionHandlers);
        provide(services, owner, RtsServices.class, rtsServices);
        provide(services, owner, LogService.class, logService);
        provide(services, owner, ProjectionRenderHost.class, ForgeProjectionRenderBridge::install);
    }

    public ConfigService config() {
        return config;
    }

    private static <T> void provide(ServiceRegistry services, ModuleId owner, Class<T> type, T implementation) {
        services.register(type, type.cast(implementation), owner);
    }

    /** Called only by the P015 bridge from the client chat thread. */
    private void sendCommandFeedback(String messageKey, Map<String, String> data) {
        try {
            Minecraft minecraft = Minecraft.getMinecraft();
            if (minecraft == null || minecraft.thePlayer == null) {
                return;
            }
            String key = messageKey == null || messageKey.isEmpty() ? "rts.core.command.ok" : messageKey;
            Map<String, String> safe = data == null ? Map.of() : data;
            String message;
            if ("rts.core.command.status.ok".equals(key)) {
                message = textService.resolve(key, safe.getOrDefault("modules", safe.getOrDefault("version", "")));
            } else if ("rts.core.command.failed".equals(key)) {
                message = textService.resolve(key, safe.getOrDefault("code", key));
            } else {
                message = textService.resolve(key);
            }
            IChatComponent component = new ChatComponentText(message);
            minecraft.thePlayer.addChatMessage(component);
        } catch (RuntimeException failure) {
            emitDiagnostic("forge.command", "RTS-CMD-001", Severity.ERROR, "rts.core.command.internal_error",
                    Map.of("phase", "feedback"));
        }
    }

    private List<StatusSource.StatusRow> statusRows() {
        List<StatusSource.StatusRow> rows = new ArrayList<>();
        for (ModuleStatus status : moduleRegistry.statuses()) {
            rows.add(new StatusSource.StatusRow(status.id().value(), status.version(), status.state(),
                    status.reasonCode()));
        }
        moduleRegistry.services().find(Step1Runtime.class).ifPresent(step1 -> rows.addAll(step1.statusRows(appVersion)));
        return rows;
    }

    /**
     * W7: installs the live P044 host once after Minecraft's game settings and the R2 services are
     * ready (called from R2Boot.init). Failures are reported as a diagnostic and never break boot.
     */
    public void installInputHost(java.util.Set<Integer> rtsKeyCodes) {
        if (inputHost != null || closed) return;
        try {
            Minecraft minecraft = Minecraft.getMinecraft();
            if (minecraft == null || minecraft.gameSettings == null) {
                emitDiagnostic("forge.input", "RTS-INPUT-001", Severity.WARN,
                        "rts.automation.input.install_unavailable", Map.of("phase", "install"));
                return;
            }
            PhysicalInputPolicy policy = ForgeInputConfig.resolve(minecraft.gameSettings, rtsKeyCodes);
            java.util.function.BooleanSupplier autoWindowProbe = () -> moduleRegistry.services()
                    .find(Step1Runtime.class).map(Step1Runtime::automationWindowActive).orElse(false);
            ForgeInputHost host = ForgeInputHost.install(policy,
                    moduleRegistry.services().require(PlayerControl.class),
                    moduleRegistry.services().require(WorldQuery.class),
                    autoWindowProbe, tickCounter::tick);
            inputHost = host;
            // Owned by core so disabling the automation module does not orphan the host/services;
            // the host is single-use and is disposed with the runtime or reinstalled after recreation.
            ModuleId automation = new ModuleId(CORE_ID);
            ServiceRegistry services = moduleRegistry.services();
            if (services.find(SyntheticInputPort.class).isEmpty()) {
                services.register(SyntheticInputPort.class, host.syntheticInput(), automation);
            }
            if (services.find(InputOwnerSource.class).isEmpty()) {
                services.register(InputOwnerSource.class, host.ownerSource(), automation);
            }
            if (services.find(InputBridgeDiagnostics.class).isEmpty()) {
                services.register(InputBridgeDiagnostics.class, host.diagnostics(), automation);
            }
            bootLog.info("rts.automation.input.installed", Map.of("tick", Long.toString(tickCounter.tick())));
        } catch (RuntimeException | LinkageError failure) {
            emitDiagnostic("forge.input", "RTS-INPUT-001", Severity.WARN,
                    "rts.automation.input.install_failed", Map.of("phase", "install"));
        }
    }

    private ExportEnvironment exportEnvironment() {
        ConfigSnapshot snapshot = config.snapshot();
        List<ModuleExport> modules = new ArrayList<>();
        for (ModuleStatus status : moduleRegistry.statuses()) {
            modules.add(new ModuleExport(status.id().value(), status.version(), status.state(),
                    status.reasonCode(), status.missing()));
        }
        return new ExportEnvironment(appVersion, exportScopes(), snapshot.revision(), snapshot.values(), modules);
    }

    private void onTickFailure(String listenerName, long tick, Throwable failure) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("listener", listenerName);
        fields.put("tick", Long.toString(tick));
        fields.put("exception_class", failure == null ? "unknown" : failure.getClass().getName());
        emitDiagnostic("core.runtime", RuntimeCodes.BACKGROUND_FAILURE, Severity.WARN,
                "rts.core.runtime.tickListenerFailed", fields);
    }

    private void emitDiagnostic(String moduleId, String code, Severity severity, String messageKey,
            Map<String, String> extra) {
        Map<String, String> fields = new LinkedHashMap<>(extra);
        fields.put("message_key", messageKey);
        try {
            diagnosticService.emit(new DiagnosticEvent(0L, wallClock.millis(), moduleId, code, severity,
                    null, "r2", fields, null, null));
        } catch (RuntimeException failure) {
            FALLBACK_LOG.warn("R2 diagnostic sink rejected an event {}", code);
        }
    }

    /** Advances the single tick counter and dispatches ordered, failure-isolated listeners. */
    public void tick() {
        if (closed) {
            return;
        }
        long tick = tickCounter.advance();
        ensurePlayerScopedBus();
        ensurePermissionService();
        tickPipeline.dispatch(tick);
    }

    private void ensurePlayerScopedBus() {
        if (playerScopedBus || closed || activeBaseScope == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft == null || minecraft.thePlayer == null) {
            return;
        }
        ScopeId player = activeBaseScope.player(minecraft.thePlayer.getUniqueID());
        activeCommandBus = newCommandBus(player);
        playerScopedBus = true;
        try {
            moduleRegistry.services().find(AutomationRuntime.class).ifPresent(a -> a.activate(player, worldRevision));
        } catch (RuntimeException failure) {
            moduleRegistry.reportRuntimeFailure(new ModuleId("automation"), "RTS-MOD-004", failure);
        }
        moduleRegistry.services().find(UiModule.class).ifPresent(ui -> ui.enterWorld(activeScopeKey, worldRevision));
    }

    private void ensurePermissionService() {
        if (permissionRegistered || closed || activeBaseScope == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft == null || minecraft.thePlayer == null) {
            return;
        }
        try {
            UUID playerId = minecraft.thePlayer.getUniqueID();
            ScopeId playerScope = activeBaseScope.player(playerId);
            Set<ModuleId> known = new java.util.LinkedHashSet<>();
            for (ModuleStatus status : moduleRegistry.statuses()) {
                known.add(status.id());
            }
            List<Contribution<CapabilityGrant>> declarations =
                    moduleRegistry.extensions().contributions(PermissionPoints.GRANT);
            PermissionAssembly assembly = new PermissionPolicyAssembler().assemble(
                    playerId, playerScope, known, declarations, false);
            moduleRegistry.services().register(PermissionService.class,
                    new DefaultPermissionService(assembly.policy()), new ModuleId(CORE_ID));
            permissionRegistered = true;
        } catch (RuntimeException failure) {
            emitDiagnostic("forge.boot", "RTS-PERM-008", Severity.WARN, "rts.core.perm.issue.008",
                    Map.of("phase", "permissionAssembly"));
        }
    }

    public long currentTick() {
        return tickCounter.tick();
    }

    public ForgeRtsServices services() {
        return rtsServices;
    }

    public ModuleRegistry modules() {
        return moduleRegistry;
    }

    public DiagnosticExportService exportService() {
        return exporter;
    }

    public String appVersion() {
        return appVersion;
    }

    public List<String> exportScopes() {
        return List.of(activeScopeKey);
    }

    private long currentWorldRevision() {
        return worldRevision;
    }

    /** Activates a canonical scope key; failures fall back to global with a sanitized diagnostic. */
    public void activateScope(String scopeKey) {
        activateScope(null, scopeKey);
    }

    void activateScope(ScopeId baseScope, String scopeKey) {
        if (closed) {
            return;
        }
        leavePlayerScope();
        String key = scopeKey == null || scopeKey.trim().isEmpty() ? GLOBAL_SCOPE : scopeKey.trim();
        try {
            config.activateScope(key);
            activeScopeKey = key;
            activeBaseScope = baseScope != null && baseScope.kind() != com.gtnhrts.rts.api.data.ScopeKind.PLAYER
                    && baseScope.kind() != com.gtnhrts.rts.api.data.ScopeKind.GLOBAL ? baseScope : null;
            activeCommandBus = globalCommandBus;
            playerScopedBus = false;
            worldRevision++;
        } catch (RuntimeException failure) {
            activeScopeKey = GLOBAL_SCOPE;
            activeBaseScope = null;
            activeCommandBus = globalCommandBus;
            playerScopedBus = false;
            worldRevision++;
            try {
                config.activateScope(GLOBAL_SCOPE);
            } catch (RuntimeException ignored) {
                // Already in the safe global fallback.
            }
            emitDiagnostic("forge.world", "RTS-DATA-010", Severity.WARN, "rts.core.data.diag.invalidKey",
                    Map.of("phase", "activateScope"));
        }
    }

    private void leavePlayerScope() {
        moduleRegistry.services().find(AutomationRuntime.class).ifPresent(AutomationRuntime::deactivate);
        moduleRegistry.services().find(UiModule.class).ifPresent(UiModule::leaveWorld);
    }

    /** World unload always returns to the global scope. */
    public void onWorldUnload() {
        if (closed) {
            return;
        }
        leavePlayerScope();
        if (inputHost != null) {
            try {
                inputHost.onWorldExit();
            } catch (RuntimeException ignored) {
                // Input release is also driven by the host's own WorldEvent.Unload subscription.
            }
        }
        activeScopeKey = GLOBAL_SCOPE;
        activeBaseScope = null;
        activeCommandBus = globalCommandBus;
        playerScopedBus = false;
        worldRevision++;
        try {
            config.activateScope(GLOBAL_SCOPE);
        } catch (RuntimeException failure) {
            emitDiagnostic("forge.world", "RTS-DATA-010", Severity.WARN, "rts.core.data.diag.invalidKey",
                    Map.of("phase", "deactivateScope"));
        }
    }

    void reportScopeFailure(String reason) {
        emitDiagnostic("forge.world", "RTS-DATA-010", Severity.WARN, "rts.core.data.diag.invalidKey",
                Map.of("phase", reason == null || reason.isEmpty() ? "scope" : reason));
    }

    public void reloadText(TextLocale locale) {
        textService.reload();
        textService.selectLocale(locale == null ? TextLocale.EN_US : locale);
    }

    void markReady() {
        if (ready || closed) {
            return;
        }
        ready = true;
        bootLog.info("rts.forge.boot.completed", Map.of("tick", Long.toString(tickCounter.tick()),
                "scope", activeScopeKey));
    }

    /** Idempotent shutdown: stop producers, close async/event/view services, then release the worker. */
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (inputHost != null) {
            try {
                inputHost.dispose();
            } catch (RuntimeException ignored) {
            }
            inputHost = null;
        }
        moduleRegistry.stopAll();
        try {
            asyncService.close();
        } catch (RuntimeException failure) {
            FALLBACK_LOG.warn("R2 async close failed {}", failure.getClass().getSimpleName());
        }
        try {
            eventBus.close();
        } catch (RuntimeException ignored) {
        }
        try {
            viewStore.close();
        } catch (RuntimeException ignored) {
        }
        try {
            executor.shutdown();
        } catch (RuntimeException ignored) {
        }
        try {
            logService.close();
        } catch (RuntimeException ignored) {
        }
        try {
            diagnosticService.close();
        } catch (RuntimeException ignored) {
        }
    }

    public boolean isClosed() {
        return closed;
    }

    /** Stable bridge-facing bus that routes to the current local player scope once a world is ready. */
    private final class ScopedCommandBus implements CommandBus {
        @Override
        public CommandResult execute(RtsCommand command) {
            return activeCommandBus.execute(command);
        }

        @Override
        public CommandResult execute(RtsCommand command, Map<String, String> attributes) {
            return activeCommandBus.execute(command, attributes);
        }

        @Override
        public Optional<CommandResult> lookup(CommandId id) {
            return activeCommandBus.lookup(id);
        }
    }
}
