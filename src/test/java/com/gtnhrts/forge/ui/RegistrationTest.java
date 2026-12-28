package com.gtnhrts.forge.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.forge.platform.ForgeRtsServices;
import com.gtnhrts.rts.addons.exploration.mining.MiningModule;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.module.*;
import com.gtnhrts.rts.api.nav.*;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.architect.ArchitectModule;
import com.gtnhrts.rts.architect.blueprint.library.BlueprintLibraryService;
import com.gtnhrts.rts.automation.AutomationModule;
import com.gtnhrts.rts.automation.AutomationRuntime;
import com.gtnhrts.rts.core.action.InstructionHandlerRegistry;
import com.gtnhrts.rts.core.command.*;
import com.gtnhrts.rts.core.module.config.*;
import com.gtnhrts.rts.core.module.registry.*;
import com.gtnhrts.rts.core.runtime.*;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.core.view.*;
import com.gtnhrts.rts.ui.commander.*;
import com.gtnhrts.rts.ui.core.runtime.*;
import com.gtnhrts.rts.ui.core.theme.DefaultThemes;
import com.gtnhrts.rts.ui.host.*;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import com.gtnhrts.rts.ui.page.build.BuildPage;
import com.gtnhrts.rts.ui.page.tasks.TasksPage;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RegistrationTest {
    @Test void realModulesAndCommanderUseSameScopedServices(@TempDir Path dir) {
        var files = new NioConfigFileOps(dir);
        var registry = new ModuleRegistry(e -> {}, OptionalModProbe.ProbeResult::absent, files, new FileSecretStore(files));
        var services = registry.services();
        var owner = new ModuleId("core");
        var tick = new TickCounter();
        var pipeline = new TickPipeline((name, t, failure) -> fail(failure));
        var commands = new CommandRegistryImpl(e -> {});
        var store = new DataStoreImpl(DataRoot.of(dir), new KindRegistry(), new NioStoreFileOps(),
                java.time.Clock.systemUTC(), e -> {}, "test");
        MainThread main = new MainThread() {
            public boolean isMainThread() { return true; }
            public void execute(Runnable work) { work.run(); }
        };
        var core = new RtsModule() {
            public ModuleDescriptor descriptor() {
                return new ModuleDescriptor(owner, "0.2.0.2", ModuleSide.CLIENT, true, true, Set.of(), Set.of(), 1, 1);
            }
            public void onLoad(RtsContext ctx) {
                services.register(TickPipeline.class, pipeline, owner);
                services.register(Ticker.class, tick, owner);
                services.register(Clock.class, SystemClock.INSTANCE, owner);
                services.register(GenerationSource.class, new GenerationSource(), owner);
                services.register(MainThread.class, main, owner);
                services.register(InstructionHandlerRegistry.class, new InstructionHandlerRegistry(), owner);
                services.register(ViewStore.class, new InMemoryViewStore(), owner);
                services.register(CommandRegistry.class, commands, owner);
                services.register(RtsServices.class, new ForgeRtsServices(services), owner);
                services.register(DataStore.class, store, owner);
                services.register(Journal.class, store.journal(), owner);
            }
        };
        var candidates = new ArrayList<ModuleCandidate>();
        for (RtsModule m : List.of(new AutomationModule(), new ArchitectModule(), new UiModule(), new MiningModule(), core)) {
            if (m != core) assertEquals(m.descriptor().id().value(), m.getClass().getAnnotation(RtsModuleType.class).id());
            candidates.add(new ModuleCandidate(m.descriptor(), () -> m, m.getClass().getName()));
        }
        registry.registerDiscovered(candidates);
        registry.installAll();
        assertEquals(5, registry.statuses().size());
        for (var s : registry.statuses()) assertEquals(s.id().value().equals(MiningModule.ID)
                ? ModuleState.DISABLED : ModuleState.ENABLED, s.state(), s.toString());
        assertNotNull(services.require(BlueprintLibraryService.class));
        assertNotNull(services.require(UiModule.class));
        var automation = services.require(AutomationRuntime.class);
        var player = UUID.randomUUID();
        var scope = ScopeId.solo("test").player(player);
        automation.activate(scope, 1);
        BuiltinRts2Commands.register(commands, List::of, services.require(RtsServices.class), "0.2.0.2");
        var bus = new CommandBusImpl(scope, commands, new JournalCommandLog(store.journal()), e -> {}, main,
                tick, java.time.Clock.systemUTC(), "test");
        var ui = new UiRuntime(UiRuntimeConfig.standard(), new SessionView("test", 0, true, player, "test", false, 1), null, e -> {});
        var bridge = new HostCommandBridge(ui, bus, e -> {}, Set.of("rts2.survey", "rts2.stop"));
        var shell = assertInstanceOf(CommanderShell.class,
                HostSceneBuilder.loadUnique(UiModule.class.getClassLoader(), e -> {}));
        UiModule.registerPages(shell, registry, (q, seq, rev) -> null, BuildPage.BuildData::empty);
        var theme = ThemeStyle.of(DefaultThemes.defaultTokens());
        var metrics = new TextMeasurer() {
            public double width(String s, double scale) { return s.length() * 6 * scale; }
            public double lineHeight(double scale) { return 10 * scale; }
            public double charWidth(int c, double scale) { return 6 * scale; }
        };
        shell.attach(new HostServices(ui, bridge, theme, metrics, e -> {}), ui.state());
        assertTrue(shell.offerScreenEntry(new UiInputEvent(UiInputKind.KEY_DOWN, 48, 'b', 0, 0, -1, 0, 0, false, "")));
        assertEquals(List.of("home", "tasks", "recipe", "storage", "build", "settings", "rts.ui.inventory",
                        "rts.ui.tools", "rts.recipe.patterns", "rts.recipe.tree"),
                shell.registry().visiblePages().stream().map(p -> p.page().value()).toList());
        var viewport = Viewport.of(1920, 1080, 3, .5);
        var dock = ContainerBounds.fit(viewport, 640, 360, true);
        for (String route : List.of("rts.ui.inventory", "rts.recipe.patterns", "rts.recipe.tree", "rts.ui.tools", "home")) {
            assertFalse(shell.buildScene(new HostSceneBuilder.RenderFrame(viewport, theme, metrics, ui.revisionNumber(), dock.window())).isEmpty());
            click(shell, ui, "tab:" + route);
            assertEquals(route, shell.navigation().current().value());
            assertFalse(ui.inputRouter().pointerCaptured());
        }
        for (var page : shell.registry().visiblePages()) {
            shell.navigation().open(page.page());
            assertEquals(page.page(), shell.navigation().current());
            assertFalse(shell.buildScene(new HostSceneBuilder.RenderFrame(Viewport.of(1280, 720, 1, 1),
                    theme, metrics, ui.revisionNumber())).isEmpty());
        }
        shell.navigation().open(CommanderNavigation.HOME);
        shell.commandBar().focus();
        shell.commandBar().handleEvent(new UiInputEvent(UiInputKind.TEXT, 0, '\0', 0, 0, -1, 0, 0, false, "stat"));
        shell.commandBar().blur();
        shell.buildScene(new HostSceneBuilder.RenderFrame(Viewport.of(1280, 720, 1, 1), theme, metrics, ui.revisionNumber()));
        var survey = shell.lastHits().regions().stream().filter(r -> r.id().equals("survey")).findFirst().orElseThrow().bounds();
        for (var kind : List.of(UiInputKind.MOUSE_DOWN, UiInputKind.MOUSE_UP)) {
            assertTrue(ui.onInput(new UiInputEvent(kind, 0, '\0', (int) survey.x() + 4, (int) survey.y() + 4,
                    0, 0, 0, false, "")).handled());
        }
        assertEquals(TasksPage.PAGE, shell.navigation().current(), shell.commandBar().feedbackKey());
        assertEquals("stat", shell.commandBar().text());
        var tasks = (TasksPage) shell.registry().find(TasksPage.PAGE).orElseThrow();
        assertEquals(1, tasks.currentData().tasks().size());
        var taskId = tasks.currentData().tasks().get(0).id();
        shell.navigation().open(CommanderNavigation.HOME);
        shell.buildScene(new HostSceneBuilder.RenderFrame(viewport, theme, metrics, ui.revisionNumber(), dock.window()));
        click(shell, ui, "task:" + taskId.canonical());
        assertEquals(TasksPage.PAGE, shell.navigation().current());
        assertEquals(taskId.canonical(), tasks.viewState().selectedTaskId());
        var args = Map.of("taskId", taskId.canonical());
        assertFalse(bus.execute(new RtsCommand(new CommandId(UUID.randomUUID()), "task.cancel", args,
                CommandOrigin.PLAYER_UI, "ui")).accepted());
        for (String action : List.of("task.pause", "task.resume")) {
            var result = bus.execute(new RtsCommand(new CommandId(UUID.randomUUID()), action, args,
                    CommandOrigin.PLAYER_UI, "ui"));
            assertTrue(result.accepted(), result.toString());
        }
        shell.navigation().open(TasksPage.PAGE);
        tasks.activate("tasks:action:cancel:" + taskId.canonical());
        assertTrue(shell.dialogs().confirm(tasks.lastConfirmationId()));
        assertTrue(shell.tick(1));
        assertEquals(TaskState.CANCELLED, automation.find(taskId).orElseThrow().state());
        shell.navigation().open(CommanderNavigation.HOME);
        shell.buildScene(new HostSceneBuilder.RenderFrame(viewport, theme, metrics, ui.revisionNumber(), dock.window()));
        click(shell, ui, "past:" + taskId.canonical());
        assertEquals("HISTORY", tasks.viewState().filter("status"));
        assertTrue(shell.commandBar().submitText("stop"));
        assertEquals(ControlOwner.STOPPED, services.require(PlayerControl.class).owner());
        automation.deactivate();
        assertTrue(tasks.currentData().tasks().isEmpty());
        shell.dispose();
        registry.stopAll();
        assertTrue(services.find(TaskService.class).isEmpty());
    }

    private static void click(CommanderShell shell, UiRuntime ui, String id) {
        var rect = shell.lastHits().regions().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow().bounds();
        for (var kind : List.of(UiInputKind.MOUSE_DOWN, UiInputKind.MOUSE_UP)) {
            assertTrue(ui.onInput(new UiInputEvent(kind, 0, '\0', (int) (rect.x() + rect.w() / 2),
                    (int) (rect.y() + rect.h() / 2), 0, 0, 0, false, "")).handled(), id);
        }
    }
}
