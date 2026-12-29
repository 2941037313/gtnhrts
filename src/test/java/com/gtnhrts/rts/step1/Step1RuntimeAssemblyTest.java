package com.gtnhrts.rts.step1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.module.ModuleDescriptor;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleSide;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.api.module.RtsModule;
import com.gtnhrts.rts.api.module.ServiceRegistry;
import com.gtnhrts.rts.api.plan.PlanService;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.automation.AutomationModule;
import com.gtnhrts.rts.automation.AutomationRuntime;
import com.gtnhrts.rts.automation.step1.Step1Runtime;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanService;
import com.gtnhrts.rts.core.action.InstructionHandlerRegistry;
import com.gtnhrts.rts.core.command.CommandBusImpl;
import com.gtnhrts.rts.core.command.CommandRegistry;
import com.gtnhrts.rts.core.command.CommandRegistryImpl;
import com.gtnhrts.rts.core.command.JournalCommandLog;
import com.gtnhrts.rts.core.command.StatusSource;
import com.gtnhrts.rts.core.module.config.FileSecretStore;
import com.gtnhrts.rts.core.module.config.NioConfigFileOps;
import com.gtnhrts.rts.core.module.registry.ModuleCandidate;
import com.gtnhrts.rts.core.module.registry.ModuleRegistry;
import com.gtnhrts.rts.core.module.registry.OptionalModProbe;
import com.gtnhrts.rts.core.runtime.GenerationSource;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.SystemClock;
import com.gtnhrts.rts.core.runtime.TickCounter;
import com.gtnhrts.rts.core.runtime.TickPipeline;
import com.gtnhrts.rts.core.runtime.Ticker;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.store.DataStoreImpl;
import com.gtnhrts.rts.core.store.Journal;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.core.store.NioStoreFileOps;
import com.gtnhrts.rts.core.task.store.TaskKindRegistry;
import com.gtnhrts.rts.core.view.InMemoryViewStore;
import com.gtnhrts.rts.core.view.ViewStore;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * W7 headless assembly contract: the first-step composition registers every hook exactly once,
 * activates/deactivates the world session cleanly, fails closed without a world, and exposes
 * capabilities through status rows. No Minecraft client, no live world and no fake success.
 */
final class Step1RuntimeAssemblyTest {

    /** Test-local neutral RtsServices view; src/test/rts must not import the forge shell. */
    private static final class TestRtsServices implements RtsServices {
        private final ServiceRegistry registry;

        TestRtsServices(ServiceRegistry registry) {
            this.registry = registry;
        }

        @Override public <T> Optional<T> find(Class<T> type) {
            return registry.find(type);
        }

        @Override public <T> T require(Class<T> type) {
            return registry.require(type);
        }

        @Override public boolean has(Class<?> type) {
            return registry.find(type).isPresent();
        }
    }

    private record Env(ModuleRegistry registry, CommandRegistry commands, RtsServices services,
            AutomationModule automationModule, Step1Runtime step1, AutomationRuntime automation,
            ModuleId automationOwner, TickCounter tick, DataStoreImpl store, MainThread main, ScopeId scope) {
    }

    private Env env(Path dir) {
        var files = new NioConfigFileOps(dir);
        var registry = new ModuleRegistry(e -> {}, OptionalModProbe.ProbeResult::absent, files,
                new FileSecretStore(files));
        var services = registry.services();
        var owner = new ModuleId("core");
        var tick = new TickCounter();
        var pipeline = new TickPipeline((name, t, failure) -> {
            throw new AssertionError("tick listener failed: " + name, failure);
        });
        var commands = new CommandRegistryImpl(e -> {});
        var store = new DataStoreImpl(DataRoot.of(dir), new KindRegistry(), new NioStoreFileOps(),
                java.time.Clock.systemUTC(), e -> {}, "test");
        MainThread main = new MainThread() {
            public boolean isMainThread() { return true; }
            public void execute(Runnable work) { work.run(); }
        };
        var core = new RtsModule() {
            public ModuleDescriptor descriptor() {
                return new ModuleDescriptor(owner, "0.2.0.2", ModuleSide.CLIENT, true, true, Set.of(),
                        Set.of(), 1, 1);
            }
            public void onLoad(RtsContext ctx) {
                services.register(TickPipeline.class, pipeline, owner);
                services.register(Ticker.class, tick, owner);
                services.register(com.gtnhrts.rts.core.runtime.Clock.class, SystemClock.INSTANCE, owner);
                services.register(GenerationSource.class, new GenerationSource(), owner);
                services.register(MainThread.class, main, owner);
                services.register(InstructionHandlerRegistry.class, new InstructionHandlerRegistry(), owner);
                services.register(ViewStore.class, new InMemoryViewStore(), owner);
                services.register(CommandRegistry.class, commands, owner);
                services.register(RtsServices.class, new TestRtsServices(services), owner);
                services.register(com.gtnhrts.rts.core.store.DataStore.class, store, owner);
                services.register(Journal.class, store.journal(), owner);
            }
        };
        var automationModule = new AutomationModule();
        var candidates = new ArrayList<ModuleCandidate>();
        candidates.add(new ModuleCandidate(automationModule.descriptor(), () -> automationModule,
                AutomationModule.class.getName()));
        candidates.add(new ModuleCandidate(core.descriptor(), () -> core, core.getClass().getName()));
        registry.registerDiscovered(candidates);
        registry.installAll();
        var step1 = services.require(Step1Runtime.class);
        var automation = services.require(AutomationRuntime.class);
        var scope = ScopeId.solo("test").player(UUID.randomUUID());
        return new Env(registry, commands, new TestRtsServices(services), automationModule, step1,
                automation, automationModule.descriptor().id(), tick, store, main, scope);
    }

    @Test
    void registersEveryFirstStepHookOnceWithOwnedCommands(@TempDir Path dir) {
        Env e = env(dir);
        assertEquals(ModuleState.ENABLED, e.registry().status(new ModuleId("automation")).orElseThrow().state());
        assertTrue(e.services().require(PlanService.class) instanceof RecipePlanService,
                "PlanService must be the real session facade, not the bare engine");
        Set<String> names = e.commands().names();
        for (String name : List.of("recipe.preview", "recipe.order", "step1.storage.check",
                "step1.storage.fetch", "step1.storage.deposit", "task.pause", "task.resume",
                "task.cancel", "rts2.survey")) {
            assertTrue(names.contains(name), "missing command " + name);
        }
        InstructionHandlerRegistry handlers = e.services().require(InstructionHandlerRegistry.class);
        for (String kind : List.of("automation.fetch", "automation.deposit", "automation.stash",
                "automation.return", "automation.surplus")) {
            assertTrue(handlers.find(kind).isPresent(), "missing flow handler " + kind);
        }
        TaskKindRegistry kinds = e.services().require(TaskKindRegistry.class);
        for (String kind : List.of("automation.survey", "step1.craft_order", "step1.inventory_check",
                "step1.storage_transfer")) {
            assertTrue(kinds.find(com.gtnhrts.rts.api.core.TaskKind.of(kind)).isPresent(),
                    "missing task driver " + kind);
        }
        assertNotNull(e.services().require(WorldQuery.class));
        e.registry().stopAll();
    }

    @Test
    void activatesDeactivatesAndRebindsWorldSessionCleanly(@TempDir Path dir) {
        Env e = env(dir);
        Step1Runtime step1 = e.step1();
        assertFalse(step1.active(), "session must not exist before world activation");
        assertNull(step1.currentStorage());
        List<StatusSource.StatusRow> before = step1.statusRows("0.2.0.4");
        assertTrue(before.stream().allMatch(row -> row.id().startsWith("step1.")));
        assertTrue(before.stream().filter(row -> !row.id().equals("step1.input"))
                .allMatch(row -> row.state() == ModuleState.DISABLED && "no-world".equals(row.reasonCode())),
                "without a world every world-scoped capability reports disabled/no-world: " + before);

        e.automation().activate(e.scope(), 1L);
        assertTrue(step1.active(), "world activation must create the step1 session");
        assertNotNull(step1.currentWorld());
        assertFalse(step1.automationWindowActive(), "no automation window is open on activation");
        // Headless JUnit has no Minecraft/LWJGL client, so the live window/host chain cannot be
        // built here. The session must degrade honestly instead of inventing targets/stock: either
        // the whole live chain is present (real client) or every dependent capability is absent and
        // its status row says so.
        boolean liveChain = step1.currentWindows() != null;
        if (liveChain) {
            assertNotNull(step1.currentStorage());
            assertNotNull(step1.currentOrderQueue());
            assertNotNull(step1.currentPlanSession());
            assertNotNull(step1.currentOrderQueue().view());
        } else {
            assertNull(step1.currentStorage());
            assertNull(step1.currentOrderQueue());
            assertNull(step1.currentPlanSession());
        }
        List<StatusSource.StatusRow> active = step1.statusRows("0.2.0.4");
        Map<String, StatusSource.StatusRow> byId = new java.util.LinkedHashMap<>();
        for (StatusSource.StatusRow row : active) byId.put(row.id(), row);
        assertEquals(ModuleState.ENABLED, byId.get("step1.world").state(),
                "the world session object exists even when the client host is unavailable");
        for (String id : List.of("step1.window", "step1.storage", "step1.recipe", "step1.order")) {
            if (liveChain) assertEquals(ModuleState.ENABLED, byId.get(id).state(), id);
            else {
                assertEquals(ModuleState.DISABLED, byId.get(id).state(), id);
                assertTrue(byId.get(id).reasonCode().length() > 0, "degraded capability must explain " + id);
            }
        }
        assertEquals(ModuleState.DISABLED, byId.get("step1.nav").state(),
                "headless assembly has no synthetic input port, so navigation must stay disabled");
        assertTrue(byId.get("step1.input").reasonCode().contains("input"),
                "input capability must explain its absence");

        e.automation().deactivate();
        assertFalse(step1.active(), "world exit must clear the session");
        assertNull(step1.currentWorld());
        assertNull(step1.currentStorage());
        assertNull(step1.currentOrderQueue());
        assertNull(step1.currentPlanSession());
        assertNull(step1.currentWindows());
        assertTrue(step1.statusRows("0.2.0.4").stream()
                .filter(row -> row.id().startsWith("step1.") && !row.id().equals("step1.input"))
                .allMatch(row -> row.state() == ModuleState.DISABLED && "no-world".equals(row.reasonCode())));

        e.automation().activate(e.scope(), 2L);
        assertTrue(step1.active(), "re-entering a world must build a fresh session");
        assertNotNull(step1.currentWorld());
        e.automation().deactivate();
        e.registry().stopAll();
    }

    @Test
    void commandsFailClosedWhenNoWorldSessionIsActive(@TempDir Path dir) {
        Env e = env(dir);
        e.automation().activate(e.scope(), 1L);
        e.automation().deactivate();
        CommandBusImpl bus = new CommandBusImpl(e.scope(), e.commands(),
                new JournalCommandLog(e.store().journal()), event -> {}, e.main(), e.tick(),
                java.time.Clock.systemUTC(), "test");
        CommandResult check = bus.execute(new RtsCommand(new CommandId(UUID.randomUUID()),
                "step1.storage.check", Map.of(), CommandOrigin.PLAYER_UI, "ui"));
        assertFalse(check.accepted(), "storage check must fail closed without a world session: " + check);
        CommandResult preview = bus.execute(new RtsCommand(new CommandId(UUID.randomUUID()),
                "recipe.preview", Map.of("recipeKey", "vanilla:crafting/shaped/3x3/deadbeefdeadbeef",
                        "quantity", "1"), CommandOrigin.PLAYER_UI, "ui"));
        assertFalse(preview.accepted(), "recipe preview must fail closed without a world session: " + preview);
        e.registry().stopAll();
    }
}
