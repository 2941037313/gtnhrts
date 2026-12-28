package com.gtnhrts.rts.ui.commander;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.ui.ThemeTokens;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.core.text.ClasspathTextSource;
import com.gtnhrts.rts.core.text.TextLocale;
import com.gtnhrts.rts.core.text.TextService;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.core.runtime.UiRuntimeConfig;
import com.gtnhrts.rts.ui.core.runtime.UiStateRepository;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.host.HostCommandBridge;
import com.gtnhrts.rts.ui.host.HostSceneBuilder;
import com.gtnhrts.rts.ui.host.HostServices;
import com.gtnhrts.rts.ui.host.McUiBackend;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.canvas.DrawList;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.UUID;
import java.lang.reflect.Field;
import net.minecraft.client.gui.FontRenderer;
import sun.misc.Unsafe;
import org.junit.jupiter.api.Test;

final class CommanderShellTest {
    static final TextMeasurer TEXT = new TextMeasurer() {
        public double width(String text, double scale) { return (text == null ? 0 : text.length()) * 6.0d * scale; }
        public double lineHeight(double scale) { return 9.0d * scale; }
        public double charWidth(int cp, double scale) { return 6.0d * scale; }
    };
    static final class FakeBus implements CommandBus {
        int calls; boolean accepted = true; RtsCommand last; Map<String,String> lastAttrs = Map.of(); UiCommand lastUi;
        public CommandResult execute(RtsCommand c) { return execute(c, Map.of()); }
        public CommandResult execute(RtsCommand c, Map<String,String> attrs) { calls++; last = c; lastAttrs = Map.copyOf(attrs); return new CommandResult(c.id(), accepted, accepted ? "RTS-UI-002" : "RTS-UI-003", accepted ? "" : "rts.ui.commander.command.rejected", Map.of("k", "v"), 1L); }
        public Optional<CommandResult> lookup(CommandId id) { return Optional.empty(); }
    }
    static final class Fx {
        final List<DiagnosticEvent> events = new ArrayList<>(); final FakeBus bus = new FakeBus();
        final UiRuntime runtime; final ThemeStyle theme; final HostServices services; final CommanderShell shell = new CommanderShell();
        Fx() { this(null); }
        Fx(UiStateRepository repository) {
            runtime = new UiRuntime(UiRuntimeConfig.standard(), new SessionView("world", 0, true, new UUID(0, 1), "fixture", false, 1L), repository, events::add);
            theme = ThemeStyle.of(new ThemeTokens("test", true, Map.of(), Map.of(ThemeKeys.FONT_SCALE, 1.0d), false, false));
            HostCommandBridge commands = new HostCommandBridge(runtime, bus, events::add);
            services = new HostServices(runtime, commands, theme, TEXT, events::add);
            shell.attach(services, runtime.state());
        }
        DrawList frame(double w, double h) { return shell.buildScene(new HostSceneBuilder.RenderFrame(Viewport.of(w, h, 1, 1), services.theme(), TEXT, runtime.revisionNumber())); }
    }
    static final class Dummy implements CommanderPage {
        final PageId id; final int order; boolean throwRender; boolean disposed; CommanderPageContext attached; int renders;
        Dummy(String id, int order) { this.id = new PageId(id); this.order = order; }
        public PageId page() { return id; }
        public String titleKey() { return "rts.ui.commander." + (id.value().contains(".") ? "home" : id.value()); }
        public int order() { return order; }
        public void attach(CommanderPageContext context) { attached = context; }
        public void render(Canvas2D canvas, PageFrame frame) { renders++; if (throwRender) throw new IllegalStateException("synthetic"); }
        public void dispose() { disposed = true; }
    }
    @Test
    void serviceLoaderDiscoversExactlyTheSingleCommanderShellProvider() {
        List<HostSceneBuilder> found = new ArrayList<>(); for (HostSceneBuilder b : ServiceLoader.load(HostSceneBuilder.class)) found.add(b);
        assertEquals(1, found.size()); assertInstanceOf(CommanderShell.class, found.get(0));
    }
    @Test
    void realServiceLoaderProviderAttachesThroughP107BackendAndBuildsNonEmptyHomeFrame() throws Exception {
        List<DiagnosticEvent> events = new ArrayList<>(); FakeBus bus = new FakeBus();
        UiRuntime runtime = new UiRuntime(UiRuntimeConfig.standard(), new SessionView("world", 0, true, new UUID(0, 1), "fixture", false, 1L), null, events::add);
        ThemeStyle theme = ThemeStyle.of(new ThemeTokens("test", true, Map.of(), Map.of(ThemeKeys.FONT_SCALE, 1.0d), false, false));
        HostServices services = new HostServices(runtime, new HostCommandBridge(runtime, bus, events::add), theme, TEXT, events::add);
        HostSceneBuilder provider = ServiceLoader.load(HostSceneBuilder.class).findFirst().orElseThrow(); assertInstanceOf(CommanderShell.class, provider);
        Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe"); unsafeField.setAccessible(true);
        FontRenderer font = (FontRenderer) ((Unsafe) unsafeField.get(null)).allocateInstance(FontRenderer.class);
        McUiBackend backend = new McUiBackend(services, provider, font, events::add);
        CommanderShell shell = (CommanderShell) provider;
        assertTrue(backend.available()); assertTrue(shell.attached()); assertEquals(new PageId("home"), shell.navigation().current());
        DrawList scene = shell.buildScene(new HostSceneBuilder.RenderFrame(Viewport.of(1280, 720, 1, 1), theme, TEXT, runtime.revisionNumber()));
        assertFalse(scene.isEmpty()); assertFalse(scene.ops().isEmpty());
    }
    @Test
    void shellAttachesRealPagesOrdersThemRendersAndFallsBackFromMissingOrRemovedPages() {
        Fx fx = new Fx(); assertTrue(fx.shell.attached()); assertEquals(new PageId("home"), fx.shell.navigation().current());
        Dummy tasks = new Dummy("tasks", 0), recipe = new Dummy("recipe", 0), storage = new Dummy("storage", 0), build = new Dummy("build", 0), settings = new Dummy("settings", 0);
        for (Dummy d : new Dummy[]{tasks, recipe, storage, build, settings}) assertTrue(fx.shell.register(d));
        assertEquals(List.of("home", "tasks", "recipe", "storage", "build", "settings"), fx.shell.registry().visiblePages().stream().map(p -> p.page().value()).toList());
        assertNotNull(tasks.attached);
        fx.shell.navigation().open(new PageId("recipe")); DrawList list = fx.frame(1280, 720);
        assertFalse(list.isEmpty()); assertEquals(1, recipe.renders); assertEquals(0, tasks.renders);
        Dummy extra = new Dummy("rts.demo.extra", 1); assertTrue(fx.shell.register(extra)); assertTrue(fx.shell.register(extra) == false);
        assertTrue(fx.events.stream().anyMatch(e -> e.reasonCode().equals("RTS-MOD-010")));
        assertEquals("rts.demo.extra", fx.shell.registry().visiblePages().get(6).page().value());
        fx.shell.navigation().open(new PageId("rts.missing.page")); assertEquals(new PageId("home"), fx.shell.navigation().current());
        assertTrue(fx.events.stream().anyMatch(e -> e.reasonCode().equals("RTS-UI-002")));
        fx.shell.navigation().open(new PageId("tasks")); fx.shell.registry().unregister(new PageId("tasks"));
        fx.shell.navigation().open(new PageId("tasks")); assertEquals(new PageId("home"), fx.shell.navigation().current());
        fx.shell.register(new Dummy("rts.demo.bad", 2)); assertTrue(fx.shell.registry().unregister(new PageId("rts.demo.bad")));
        fx.shell.dispose(); assertFalse(fx.shell.attached()); assertTrue(recipe.disposed);
    }
    @Test
    void pageRenderExceptionIsContainedWithDiagnosticAndStillProducesFrame() {
        Fx fx = new Fx(); Dummy bad = new Dummy("tasks", 0); bad.throwRender = true; fx.shell.register(bad); fx.shell.navigation().open(new PageId("tasks"));
        DrawList list = fx.frame(1280, 720); assertFalse(list.isEmpty()); assertEquals(1, bad.renders);
        assertTrue(fx.events.stream().anyMatch(e -> e.moduleId().equals("ui.commander") && e.reasonCode().equals("RTS-UI-002")));
    }
    @Test
    void p106HitTesterDrivesTabPagerAndCommandBarFocusWithTabCycling() {
        Fx fx = new Fx();
        for (String id : new String[]{"tasks", "recipe", "storage", "build"}) assertTrue(fx.shell.register(new Dummy(id, 0)));
        fx.frame(1280, 720);
        var barHit = fx.shell.lastHits().hit(100, 100).orElse(null);
        var commandRegion = fx.shell.lastHits().regions().stream().filter(r -> r.id().equals("commandBar")).findFirst().orElseThrow();
        int cx = (int) (commandRegion.bounds().x() + commandRegion.bounds().w() / 2), cy = (int) (commandRegion.bounds().y() + commandRegion.bounds().h() / 2);
        assertTrue(fx.shell.hitRegionAt(cx, cy).orElse("").equals("commandBar"));
        click(fx, cx, cy); assertTrue(fx.shell.commandBar().focused());
        var tab = fx.shell.lastHits().regions().stream().filter(r -> r.id().equals("tab:recipe")).findFirst().orElseThrow();
        int tx = (int) (tab.bounds().x() + tab.bounds().w() / 2), ty = (int) (tab.bounds().y() + tab.bounds().h() / 2);
        fx.shell.handlePageInput(com.gtnhrts.rts.api.nav.InputOwner.PAGE, new com.gtnhrts.rts.api.ui.UiInputEvent(com.gtnhrts.rts.api.ui.UiInputKind.MOUSE_MOVE, 0, '\0', tx, ty, -1, 0, 0, false, ""), null);
        assertEquals("tab:recipe", fx.shell.hoverRegion());
        click(fx, tx, ty); assertEquals(new PageId("recipe"), fx.shell.navigation().current()); assertEquals("recipe", fx.shell.view().focusedTab()); assertFalse(fx.shell.commandBar().focused());
        assertTrue(fx.shell.cycleTabFocus(true)); assertEquals("storage", fx.shell.view().focusedTab());
        assertTrue(fx.shell.cycleTabFocus(false)); assertEquals("recipe", fx.shell.view().focusedTab());
        assertTrue(fx.shell.cycleTabFocus(false)); assertEquals("tasks", fx.shell.view().focusedTab());
        fx.frame(480, 270);
        var next = fx.shell.lastHits().regions().stream().filter(r -> r.id().equals("pager:next")).findFirst().orElseThrow();
        click(fx, (int) (next.bounds().x() + next.bounds().w() / 2), (int) (next.bounds().y() + next.bounds().h() / 2));
        assertEquals(new PageId("storage"), fx.shell.navigation().current()); assertEquals(1, fx.shell.view().pagerIndex());
        fx.frame(480, 270);
        var prev = fx.shell.lastHits().regions().stream().filter(r -> r.id().equals("pager:prev")).findFirst().orElseThrow();
        click(fx, (int) (prev.bounds().x() + prev.bounds().w() / 2), (int) (prev.bounds().y() + prev.bounds().h() / 2));
        assertEquals(new PageId("home"), fx.shell.navigation().current()); assertEquals(0, fx.shell.view().pagerIndex());
    }
    @Test void originalShelfUsesTheRealRouterAndNeverDispatchesLockedActions() {
        Fx fx = new Fx();
        for (String id : List.of("tasks", "recipe", "storage", "build", "settings")) fx.shell.register(new Dummy(id, 0));
        fx.shell.register(new ToolsPage());
        var strings = new TextService(new ClasspathTextSource(), fx.events::add);
        strings.reload();
        strings.selectLocale(TextLocale.ZH_CN);
        for (int width : new int[]{480, 640, 1280, 1920}) {
            var frame = fx.frame(width, width * 9d / 16);
            assertTrue(frame.ops().stream().anyMatch(op -> op.text().equals("rts.ui.commander.quick")));
            var blocked = frame.ops().stream().filter(op -> op.iconKey().equals("TREE")).findFirst().orElseThrow().rect();
            int x = (int) (blocked.x() + blocked.w() / 2), y = (int) (blocked.y() + blocked.h() / 2);
            assertTrue(fx.shell.hitRegionAt(x, y).isEmpty());
            fx.runtime.onInput(new UiInputEvent(UiInputKind.MOUSE_MOVE, 0, '\0', x, y, -1, 0, 0, false, ""));
            assertTrue(fx.frame(width, width * 9d / 16).ops().stream().anyMatch(op -> op.text().equals("rts.ui.commander.tree")));
            assertEquals("合成树（未开放）", strings.resolve("rts.ui.commander.tree"));
            click(fx, x, y);
            assertEquals(CommanderNavigation.HOME, fx.shell.navigation().current());
        }
        activate(fx, "menu");
        var expanded = fx.frame(1280, 720);
        assertTrue(expanded.ops().stream().anyMatch(o -> o.text().equals("rts.ui.commander.patterns")));
        activate(fx, "commandBar");
        assertTrue(fx.shell.commandBar().focused());
        activate(fx, "tab:rts.ui.tools");
        assertFalse(fx.shell.commandBar().focused());
        assertEquals(ToolsPage.ID, fx.shell.navigation().current());
        var tools = fx.frame(1280, 720);
        assertTrue(tools.ops().stream().anyMatch(op -> op.text().equals("rts.ui.commander.exploration")));
        assertEquals("世界探索（未开放）", strings.resolve("rts.ui.commander.exploration"));
        activate(fx, "blueprints");
        assertEquals(new PageId("build"), fx.shell.navigation().current());
        activate(fx, "back");
        assertEquals(ToolsPage.ID, fx.shell.navigation().current());
        activate(fx, "forward");
        assertEquals(new PageId("build"), fx.shell.navigation().current());
        activate(fx, "theme");
        assertFalse(fx.services.theme().dark());
        for (String id : List.of("classic", "stoneborn", "cozy", "clear")) {
            fx.shell.currentContext().cycleTheme();
            assertEquals(id, fx.services.theme().id());
        }
        assertEquals(0, fx.bus.calls);
    }
    private static void activate(Fx fx, String id) {
        fx.frame(1280, 720);
        var r = fx.shell.lastHits().regions().stream().filter(v -> v.id().equals(id)).findFirst().orElseThrow().bounds();
        int x = (int) (r.x() + r.w() / 2), y = (int) (r.y() + r.h() / 2);
        for (var kind : List.of(UiInputKind.MOUSE_DOWN, UiInputKind.MOUSE_UP)) {
            assertTrue(fx.runtime.onInput(new UiInputEvent(kind, 0, '\0', x, y, 0, 0, 0, false, "")).handled(), id);
        }
    }
    private static void click(Fx fx, int x, int y) {
        var owner = com.gtnhrts.rts.api.nav.InputOwner.PAGE;
        fx.shell.handlePageInput(owner, new com.gtnhrts.rts.api.ui.UiInputEvent(com.gtnhrts.rts.api.ui.UiInputKind.MOUSE_DOWN, 0, '\0', x, y, 0, 0, 0, false, ""), null);
        fx.shell.handlePageInput(owner, new com.gtnhrts.rts.api.ui.UiInputEvent(com.gtnhrts.rts.api.ui.UiInputKind.MOUSE_UP, 0, '\0', x, y, 0, 0, 0, false, ""), null);
    }
}
