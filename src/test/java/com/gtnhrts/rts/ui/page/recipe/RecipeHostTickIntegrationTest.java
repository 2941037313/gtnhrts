package com.gtnhrts.rts.ui.page.recipe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.ui.SearchItem;
import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.ui.ThemeTokens;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.ui.commander.CommanderShell;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.core.runtime.UiRuntimeConfig;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.host.HostCommandBridge;
import com.gtnhrts.rts.ui.host.HostServices;
import com.gtnhrts.rts.ui.host.McUiBackend;
import com.gtnhrts.rts.ui.host.McUiHost;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.gui.FontRenderer;
import org.junit.jupiter.api.Test;
import org.lwjgl.input.Keyboard;
import sun.misc.Unsafe;

/** Real P107 host + P108 shell + P110 recipe search: key input debounce reaches a dirty frame through host tick. */
final class RecipeHostTickIntegrationTest {
    private static final TextMeasurer TEXT = new TextMeasurer() {
        @Override public double width(String value, double scale) { return (value == null ? 0 : value.length()) * 6.0d * scale; }
        @Override public double lineHeight(double scale) { return 10.0d * scale; }
        @Override public double charWidth(int codePoint, double scale) { return 6.0d * scale; }
    };

    private static final class FakeBus implements CommandBus {
        @Override public CommandResult execute(RtsCommand command) { return execute(command, Map.of()); }
        @Override public CommandResult execute(RtsCommand command, Map<String, String> attrs) {
            return new CommandResult(command.id(), true, "RTS-UI-002", "rts.ui.fixture.pending", Map.of(), 1L);
        }
        @Override public Optional<CommandResult> lookup(CommandId id) { return Optional.empty(); }
    }

    private static FontRenderer font() {
        try {
            Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (FontRenderer) ((Unsafe) field.get(null)).allocateInstance(FontRenderer.class);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("cannot allocate test font shim", failure);
        }
    }

    @Test
    void realKeyDownTypingDebouncesSearchResultIntoHostTickDirtyBuild() {
        List<DiagnosticEvent> events = new ArrayList<>();
        UiRuntime runtime = new UiRuntime(UiRuntimeConfig.standard(), new SessionView("world", 0, true,
                new UUID(0, 1), "fixture", false, 1L), null, events::add);
        ThemeStyle theme = ThemeStyle.of(new ThemeTokens("test", true, Map.of(),
                Map.of(ThemeKeys.FONT_SCALE, 1.0d), false, false));
        HostCommandBridge bridge = new HostCommandBridge(runtime, new FakeBus(), events::add);
        HostServices services = new HostServices(runtime, bridge, theme, TEXT, events::add);
        RecipeTestFixture recipe = new RecipeTestFixture();
        recipe.state.observeRevision("rev1");
        List<String> calls = new ArrayList<>();
        recipe.searchHandler = (query, sequence, revision) -> {
            calls.add(query + "#" + sequence + "@" + revision);
            return new RecipeSearchView.SearchResult(RecipeSearchView.SourceStatus.READY,
                    List.of(new SearchItem("bd-hit", "item", List.of("BD Hit"), "gt", "icon:bd-hit", "badge:bd-hit", 1.0d)),
                    false, revision, sequence, "");
        };
        CommanderShell shell = new CommanderShell();
        McUiBackend backend = new McUiBackend(services, shell, font(), events::add);
        assertTrue(backend.available());
        assertTrue(shell.register(recipe.page));
        recipe.page.selectTab(RecipeTabs.SEARCH);
        assertTrue(shell.navigation().open(RecipePage.PAGE));
        shell.view().current(RecipePage.PAGE);
        McUiHost host = backend.host();
        assertTrue(host.available());
        host.onScreenOpened(null);

        backend.tick(10L);
        assertTrue(host.throttle().beginFrame(host.tick()));
        assertFalse(host.throttle().dirty());

        // Real host KEY_DOWN events (LWJGL code + ch/text); no CHAR event is synthesized by the host.
        // Drive the same P104 router from HostInputBridge directly: McUiHost.routeInput also touches
        // the real GL pointer helper, which is unavailable on the headless test classpath.
        var typedB = runtime.onInput(host.input().keyDown(Keyboard.KEY_B, 'b', false, "b", 0));
        assertTrue(typedB.handled(), () -> "B key must reach focused Recipe search, got owner=" + typedB.owner()
                + " stop=" + typedB.stopPropagation() + " events=" + events);
        var typedD = runtime.onInput(host.input().keyDown(Keyboard.KEY_D, 'd', false, "d", 0));
        assertTrue(typedD.handled(), () -> "D key must reach focused Recipe search, got owner=" + typedD.owner()
                + " stop=" + typedD.stopPropagation() + " events=" + events);
        assertEquals("bd", recipe.searchView.input().text());
        assertEquals("bd", recipe.state.queryDraft());
        assertTrue(calls.isEmpty(), "typing alone must not query before the host ticks four more times");

        // The draft edit bumped the runtime revision; consume that frame before the debounce expires.
        backend.tick(11L);
        assertTrue(host.throttle().dirty());
        assertTrue(host.throttle().beginFrame(host.tick()));
        backend.tick(12L);
        backend.tick(13L);
        assertTrue(calls.isEmpty());
        assertFalse(host.throttle().dirty(), "ticks before the debounce have no page-local change to paint");

        long revisionBefore = runtime.revisionNumber();
        long buildsBefore = host.throttle().builds();
        backend.tick(14L);
        assertEquals(List.of("bd#1@rev1"), calls, "four-tick host tick issues exactly one debounced search");
        assertEquals(revisionBefore, runtime.revisionNumber(), "search result updates page-local state without bumping revision");
        assertEquals(RecipeSearchView.Status.READY, recipe.searchView.status());
        assertEquals(List.of("bd-hit"), recipe.searchView.items().stream().map(SearchItem::key).toList());
        assertTrue(host.throttle().dirty(), "page.tick changed must request a redraw even when revision is unchanged");
        assertTrue(host.throttle().beginFrame(host.tick()), "dirty frame is built by the throttle");
        assertEquals(buildsBefore + 1L, host.throttle().builds());

        backend.tick(15L);
        assertEquals(1, calls.size(), "later host ticks never duplicate the debounced query");
        assertFalse(host.throttle().dirty(), "no repeated redraw once the result has been painted");

        // Type one more char to arm the debounce, close the screen, and prove no background query occurs.
        assertTrue(runtime.onInput(host.input().keyDown(Keyboard.KEY_X, 'x', false, "x", 0)).handled());
        assertEquals("bdx", recipe.searchView.input().text());
        assertEquals("bdx", recipe.state.queryDraft());
        host.onScreenClosed();
        backend.tick(16L);
        backend.tick(17L);
        backend.tick(18L);
        backend.tick(19L);
        backend.tick(100L);
        assertEquals(1, calls.size(), "no debounced search query may issue while the screen is closed");
        assertEquals("bdx", recipe.searchView.input().text(), "draft state survives screen close");
        assertEquals("bdx", recipe.state.queryDraft());
        host.onScreenOpened(null);
        assertEquals("bdx", recipe.searchView.input().text(), "reopen restores the search draft");
        assertEquals("bdx", recipe.state.queryDraft());
        assertEquals(1, calls.size(), "reopen itself performs no query");
    }
}
