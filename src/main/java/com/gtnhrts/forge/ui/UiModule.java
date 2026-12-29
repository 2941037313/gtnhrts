package com.gtnhrts.forge.ui;

import com.gtnhrts.rts.api.core.TaskFilter;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.diag.DiagnosticView;
import com.gtnhrts.rts.api.module.*;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.autocore.search.*;
import com.gtnhrts.rts.automation.AutomationRuntime;
import com.gtnhrts.rts.automation.search.MinecraftRegistrySearchSource;
import com.gtnhrts.rts.automation.search.SearchIndexRuntime;
import com.gtnhrts.rts.automation.step1.Step1Runtime;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.core.diag.DiagnosticService;
import com.gtnhrts.rts.core.diag.Redactor;
import com.gtnhrts.rts.core.module.registry.ModuleApi;
import com.gtnhrts.rts.core.module.registry.ModuleRegistry;
import com.gtnhrts.rts.core.runtime.Executor;
import com.gtnhrts.rts.core.runtime.Ticker;
import com.gtnhrts.rts.core.text.TextService;
import com.gtnhrts.rts.ui.commander.*;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.core.runtime.UiRuntimeConfig;
import com.gtnhrts.rts.ui.core.theme.DefaultThemes;
import com.gtnhrts.rts.ui.host.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import com.gtnhrts.rts.ui.page.build.BuildPage;
import com.gtnhrts.rts.ui.page.build.BuildTabs;
import com.gtnhrts.rts.ui.page.recipe.*;
import com.gtnhrts.rts.ui.page.settings.*;
import com.gtnhrts.rts.ui.page.storage.*;
import com.gtnhrts.rts.ui.page.tasks.TasksPage;
import cpw.mods.fml.client.registry.ClientRegistry;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.ChatComponentTranslation;
import org.lwjgl.input.Keyboard;

/** Register during discovery, attach after Minecraft's font and the module status table are ready. */
@RtsModuleType(id = "ui", version = UiModule.VERSION, defaultEnabled = true, requires = {"core"})
public final class UiModule implements RtsModule {
    public static final String VERSION = "0.2.0.4";
    private static final SessionView MENU = new SessionView("global", 0, false, new UUID(0, 0), "", false, 0);
    private RtsContext context;
    private UiRuntime runtime;
    private CommanderShell shell;
    private McUiBackend backend;
    private ForgeUiBootstrap bootstrap;
    private KeyBinding commander, build, pause;
    private SearchIndexRuntime search;
    private boolean indexed;
    private BlueprintUiBridge library;

    @Override public ModuleDescriptor descriptor() {
        return new ModuleDescriptor(new ModuleId("ui"), VERSION, ModuleSide.CLIENT, false, true,
                Set.of(new ModuleId("core")), Set.of(), ModuleApi.CURRENT, ModuleApi.CURRENT);
    }

    @Override public void onLoad(RtsContext ctx) {
        context = ctx;
        ctx.services().register(UiModule.class, this, ctx.moduleId());
    }

    public void initialize(ModuleRegistry modules) {
        if (bootstrap != null) return;
        var font = Minecraft.getMinecraft().fontRenderer;
        var services = context.services();
        var diagnostics = context.diagnostics();
        var text = services.require(TextService.class);
        runtime = new UiRuntime(UiRuntimeConfig.standard(), MENU, null, diagnostics);
        var synchronous = new java.util.LinkedHashSet<>(Set.of("rts2.stop", "rts2.status", "rts2.survey",
                "task.pause", "task.resume", "task.cancel", "build.project"));
        synchronous.addAll(Step1UiWiring.SYNCHRONOUS_COMMANDS);
        var commands = new HostCommandBridge(runtime, services.require(CommandBus.class), diagnostics,
                synchronous);
        var host = new HostServices(runtime, commands, ThemeStyle.of(DefaultThemes.commander(true)),
                new McTextMeasurer(font), diagnostics, label -> translate(text, label));
        if (!(HostSceneBuilder.loadUnique(UiModule.class.getClassLoader(), diagnostics) instanceof CommanderShell provider)) {
            throw new IllegalStateException("Expected a unique Commander scene");
        }
        shell = provider;
        library = new BlueprintUiBridge(services);
        var step1Bridge = step1Bridge(services);
        registerPages(shell, modules, this::search, library, step1Bridge);
        if (cpw.mods.fml.common.Loader.isModLoaded("NotEnoughItems")) {
            shell.neiToggle(NeiDock::toggle);
            shell.registry().find(SettingsPage.PAGE).map(SettingsPage.class::cast).orElseThrow()
                    .neiControls(NeiDock::visible, NeiDock::toggle);
        }
        backend = new McUiBackend(host, shell, font, diagnostics);
        if (!backend.available()) throw new IllegalStateException("Commander backend unavailable");
        shell.registry().find(RecipePage.PAGE).map(RecipePage.class::cast).orElseThrow().selectTab(RecipeTabs.SEARCH);
        var next = new ForgeUiBootstrap(backend, new UiScreenHooks(backend, this::onKey));
        if (!next.register()) throw new IllegalStateException("Commander host unavailable");
        try {
            commander = binding("commander", Keyboard.KEY_B);
            build = binding("build", Keyboard.KEY_G);
            pause = binding("pause", Keyboard.KEY_P);
            services.register(UiBackend.class, backend, context.moduleId());
            services.register(UiHost.class, backend.host(), context.moduleId());
            services.register(UiRuntime.class, runtime, context.moduleId());
            bootstrap = next;
        } catch (RuntimeException | LinkageError failure) {
            next.dispose();
            throw failure;
        }
    }

    static String translate(TextService text, String label) {
        if (label.equals("rts.automation.survey")) return text.resolve("rts.ui.commander.survey");
        if (!label.startsWith("rts.")) return label;
        int end = label.indexOf(' ');
        String key = end < 0 ? label : label.substring(0, end);
        return text.hasKey(key) ? text.resolve(key) + label.substring(key.length()) : label;
    }

    static void registerPages(CommanderShell shell, ModuleRegistry modules, RecipeSearchView.SearchPort search,
            BuildPage.BuildSource library) {
        registerPages(shell, modules, search, library, null);
    }

    private static Step1UiBridge step1Bridge(com.gtnhrts.rts.api.module.ServiceRegistry services) {
        java.util.function.Supplier<Step1Runtime> rt = () -> {
            try {
                return services.find(Step1Runtime.class).orElse(null);
            } catch (RuntimeException unavailable) {
                return null;
            }
        };
        RtsServices rts = services.find(RtsServices.class).orElse(null);
        return Step1UiBridge.of(
                () -> { Step1Runtime r = rt.get(); return r == null ? null : r.currentWorld(); },
                () -> { Step1Runtime r = rt.get(); return r == null ? null : r.storageSnapshot().orElse(null); },
                () -> { Step1Runtime r = rt.get(); return r == null ? null : r.queueView(); },
                () -> { Step1Runtime r = rt.get(); return r == null ? null : r.currentPlanSession(); },
                rts);
    }

    static void registerPages(CommanderShell shell, ModuleRegistry modules, RecipeSearchView.SearchPort search,
            BuildPage.BuildSource library, Step1UiBridge step1Bridge) {
        var services = modules.services();
        RtsServices rtsServices = services.find(RtsServices.class).orElse(null);
        var tasks = step1Bridge != null
                ? new TasksPage(Step1UiWiring.tasksSource(rtsServices, step1Bridge), false)
                : new TasksPage(() -> {
                    var views = services.find(TaskService.class).map(s -> s.list(TaskFilter.all())).orElse(List.of());
                    var events = services.find(DiagnosticService.class).map(DiagnosticService::events).orElse(List.of());
                    var messages = events.stream().skip(Math.max(0, events.size() - 100)).map(e -> new DiagnosticView(
                            Long.toString(e.seq()), e.reasonCode(), null, e.severity(),
                            e.fields().getOrDefault("message_key", e.reasonCode()), List.of(), List.of(), true, null)).toList();
                    return new TasksPage.TasksData(views, List.of(), List.of(), messages);
                }, false);
        var catalog = new StorageCatalogView(() -> services.find(AutomationRuntime.class)
                .flatMap(AutomationRuntime::catalog).map(c -> new StorageCatalogView.Snapshot(
                        Long.toString(c.revision()), c.entries().stream().map(e -> new StorageCatalogView.Entry(
                                e.id().value(), e.providerId(), c.scopeKey(), StorageCatalogView.Availability.UNKNOWN,
                                e.confidence().name(), true, e.messageKey())).toList(), true, ""))
                .orElseGet(() -> new StorageCatalogView.Snapshot("", List.of(), false, "rts.ui.storage.catalog.unavailable")));
        var settings = new SettingsPage(new ConfigEditorModel(modules.config(), modules.schemaRegistry().schemas()),
                new ModuleListView(modules.descriptors(), modules.statuses(), id -> services.find(TaskService.class)
                        .map(s -> !s.list(TaskFilter.all()).isEmpty()).orElse(false), Set.of()),
                new DiagnosticsExportView(new Redactor()));
        var recipes = step1Bridge != null
                ? Step1UiWiring.recipePage(search, new RecipeUiBridge(() -> {
                    Step1Runtime rt = services.find(Step1Runtime.class).orElse(null);
                    return rt == null ? null : rt.currentPlanSession();
                }), step1Bridge)
                : new RecipePage(search, new RecipeUiBridge());
        var patterns = recipes.patternsPage();
        tasks.recipeShortcuts(() -> shell.navigation().open(patterns.page()), () -> {
            recipes.selectTab(RecipeTabs.SEARCH);
            shell.navigation().open(RecipePage.PAGE);
        });
        var build = new BuildPage(library, false);
        shell.shortcuts(() -> recipes.selectTab(RecipeTabs.SEARCH), () -> build.activate("build:tab:" + BuildTabs.BLUEPRINTS.id),
                (history, id) -> {
                    tasks.closeDetail();
                    tasks.activate(history ? "tasks:filter:HISTORY" : "tasks:filter:");
                    if (!id.isEmpty()) { tasks.activate("tasks:row:" + id); tasks.openSelected(); }
                }, () -> services.find(TaskService.class).map(s -> s.list(TaskFilter.all())).orElse(List.of()));
        CommanderPage storagePage = step1Bridge != null
                ? Step1UiWiring.storagePage(step1Bridge) : new StoragePage(catalog);
        for (CommanderPage page : List.of(tasks, recipes, patterns, recipes.treePage(),
                new InventoryPage(new InventoryUiBridge()), storagePage, build, settings, ToolsUiBridge.create(modules))) {
            if (!shell.register(page)) throw new IllegalStateException("Duplicate page " + page.page().value());
        }
        for (String verb : List.of("status", "stop", "survey")) {
            shell.contributeCommand(verb, new CommandBar.CommandSpec("rts2." + verb, false, false, null), true);
        }
    }

    private static KeyBinding binding(String name, int code) {
        var key = new KeyBinding("key.gtnhrts." + name, code, "key.categories.gtnhrts");
        ClientRegistry.registerKeyBinding(key);
        return key;
    }

    /** W7: live RTS binding codes so the physical-input host never forwards them as takeover input. */
    public Set<Integer> rtsKeyCodes() {
        Set<Integer> codes = new java.util.LinkedHashSet<>();
        if (commander != null) codes.add(commander.getKeyCode());
        if (build != null) codes.add(build.getKeyCode());
        if (pause != null) codes.add(pause.getKeyCode());
        codes.remove(0);
        return Set.copyOf(codes);
    }

    private void onKey(int code) {
        if (!backend.available() || backend.host().isScreenOpen()) return;
        boolean shift = Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT);
        if (code == pause.getKeyCode()) {
            context.services().find(PlayerControl.class).ifPresent(control -> {
                long tick = context.services().require(Ticker.class).tick();
                if (shift) control.requestEmergencyStop(tick);
                else if (control.owner() == ControlOwner.AUTO) control.requestPause(PlayerControl.Reason.USER_PAUSE, tick);
                else if (control.owner() == ControlOwner.PLAYER || control.owner() == ControlOwner.WAITING_PLAYER)
                    control.requestAutoAfterPlayer(tick);
                else control.requestResume(tick);
                Minecraft.getMinecraft().thePlayer.addChatMessage(new ChatComponentTranslation("gtnhrts.control." + control.owner()));
            });
            return;
        }
        if (code == commander.getKeyCode()) {
            var event = backend.host().input().keyDown(CommanderEntry.ENTRY_KEY, '\0', false, "", shift ? 1 : 0);
            if (!shell.offerScreenEntry(event)) return;
        } else if (code == build.getKeyCode() && !shift) {
            shell.navigation().open(BuildPage.PAGE);
        } else return;
        var session = runtime.snapshot().session();
        boolean auto = context.services().find(PlayerControl.class).map(PlayerControl::canAutoRun).orElse(false);
        runtime.updateSession(new SessionView(session.worldKey(), session.dimension(), session.inWorld(),
                session.playerId(), session.playerName(), auto, session.sessionGeneration()));
        if (!indexed) indexRegistries();
        library.refresh();
        backend.host().openScreen(shell.navigation().current());
    }

    private void indexRegistries() {
        // MC registry reads stay on the client thread. Only index immutable records in the worker.
        var source = new MinecraftRegistrySearchSource();
        var items = source.items();
        var fluids = source.fluids();
        var worker = context.services().require(Executor.class);
        search = new SearchIndexRuntime(job -> worker.execute("ui.search", job), () -> new SearchIndexSource() {
            @Override public List<SearchRecord> items() { return items; }
            @Override public List<SearchRecord> fluids() { return fluids; }
        });
        indexed = search.requestRebuild(1);
    }

    private RecipeSearchView.SearchResult search(String query, long seq, String revision) {
        if (search == null) return null;
        var index = search.snapshot();
        var status = RecipeSearchView.SourceStatus.valueOf(index.status().name());
        var results = index.search(SearchQuery.of(query));
        return new RecipeSearchView.SearchResult(status, results, results.size() == SearchQuery.DEFAULT_LIMIT,
                revision, seq, "");
    }

    public void enterWorld(String key, long revision) {
        if (bootstrap == null) return;
        var player = Minecraft.getMinecraft().thePlayer;
        runtime.updateSession(new SessionView(key, player.dimension, true, player.getUniqueID(),
                player.getCommandSenderName(), false, revision));
    }

    public void leaveWorld() {
        if (bootstrap == null) return;
        backend.host().closeScreen();
        runtime.updateSession(MENU);
        library.reset();
        shell.dialogs().closeAll();
        shell.entry().remember(CommanderNavigation.HOME);
    }

    @Override public void onDisable(RtsContext ctx) {
        if (bootstrap != null) bootstrap.dispose();
        if (shell != null) shell.dispose();
        if (search != null) search.close();
        bootstrap = null;
    }
}
