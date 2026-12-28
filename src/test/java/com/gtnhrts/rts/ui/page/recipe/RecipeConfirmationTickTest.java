package com.gtnhrts.rts.ui.page.recipe;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.ui.commander.CommanderShell;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.core.runtime.UiRuntimeConfig;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.host.HostCommandBridge;
import com.gtnhrts.rts.ui.host.HostServices;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * P110 integration with the real CommanderShell/CommanderDialogs/UiRuntime/host tick. The fixture's
 * fake sinks are rebound by RecipePage.attach; no parallel confirmation framework is introduced.
 */
final class RecipeConfirmationTickTest {
    private static UiInputEvent keyDown(int keyCode, char ch) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, keyCode, ch, 0, 0, 0, 0, 0, false, "");
    }

    private static final class FakeBus implements CommandBus {
        int calls;
        RtsCommand last;
        Map<String, String> lastAttrs = Map.of();

        @Override public CommandResult execute(RtsCommand command) { return execute(command, Map.of()); }

        @Override public CommandResult execute(RtsCommand command, Map<String, String> attrs) {
            calls++;
            last = command;
            lastAttrs = Map.copyOf(attrs);
            return new CommandResult(command.id(), true, "RTS-UI-002", "rts.ui.recipe.state.pending",
                    Map.of(), 1L);
        }

        @Override public Optional<CommandResult> lookup(CommandId id) { return Optional.empty(); }
    }

    private static final class Fx {
        final List<Object> events = new ArrayList<>();
        final FakeBus bus = new FakeBus();
        final UiRuntime runtime;
        final ThemeStyle theme;
        final HostCommandBridge bridge;
        final CommanderShell shell = new CommanderShell();
        final RecipeTestFixture recipe = new RecipeTestFixture();

        Fx() {
            runtime = new UiRuntime(UiRuntimeConfig.standard(), new SessionView("world", 0, true,
                    new UUID(0, 1), "fixture", false, 1L), null, events::add);
            theme = ThemeStyle.of(new com.gtnhrts.rts.api.ui.ThemeTokens("test", true, Map.of(),
                    Map.of(ThemeKeys.FONT_SCALE, 1.0d), false, false));
            TextMeasurer text = new TextMeasurer() {
                @Override public double width(String value, double scale) { return (value == null ? 0 : value.length()) * 6.0d * scale; }
                @Override public double lineHeight(double scale) { return 10.0d * scale; }
                @Override public double charWidth(int codePoint, double scale) { return 6.0d * scale; }
            };
            bridge = new HostCommandBridge(runtime, bus, events::add);
            HostServices services = new HostServices(runtime, bridge, theme, text, events::add);
            shell.attach(services, runtime.state());
            assertTrue(shell.register(recipe.page), "RecipePage attaches to the real shell");
            assertTrue(shell.navigation().open(RecipePage.PAGE));
        }

        void readyPreview() {
            recipe.state.observeRevision("rev1");
            recipe.previewValue = new RecipePreviewView.Preview("plan-1", "recipe-1", "rev1", 1L, true, true,
                    List.of(new RecipePreviewView.Line("gt:iron", "rts.recipe.iron", 5, 10, 5)),
                    List.of(new RecipePreviewView.Step(0, "rts.recipe.step.smelt", "")), List.of("rts.recipe.gap"),
                    "rts.ui.recipe.state.pending", false, false, "");
            recipe.state.setPreviewPlanId("plan-1");
            recipe.previewView.refresh(recipe.state);
        }
    }

    @Test
    void pageOrderDialogIsConfirmedThroughShellAndSubmittedOnceOnHostTick() {
        Fx fx = new Fx();
        fx.readyPreview();
        RecipeActions.Outcome requested = fx.recipe.actions.order(fx.recipe.state, fx.recipe.previewView.preview(),
                "plan-1", "recipe-1");
        assertTrue(requested.awaitingConfirmation());
        String dialog = fx.recipe.actions.pendingOrderDialogId();
        assertFalse(dialog.isEmpty());
        assertTrue(fx.shell.dialogs().isOpen(dialog), "P110 request must reach the real P108 dialog store");
        assertEquals(0, fx.bus.calls);

        UiInputReply enter = fx.runtime.onInput(keyDown(28, '\n'));
        assertTrue(enter.handled());
        assertEquals(InputOwner.MODAL, enter.owner());
        assertTrue(fx.shell.dialogs().isConfirmed(dialog));
        assertEquals(0, fx.bus.calls, "the input layer marks confirmation only");

        assertTrue(fx.shell.tick(31L), "confirmed order submission reports visible change");
        assertEquals(1, fx.bus.calls);
        assertEquals(RecipeActions.ORDER, fx.bus.last.name());
        assertEquals("recipe.order", fx.bus.last.name());
        assertEquals("plan-1", fx.bus.last.args().get("planId"));
        assertEquals("recipe-1", fx.bus.last.args().get("recipeKey"));
        assertEquals(dialog, fx.bus.lastAttrs.get("confirmToken"));
        assertEquals(CommandOrigin.PLAYER_UI, fx.bus.last.origin());
        assertFalse(fx.recipe.actions.awaitingOrderConfirmation());
        assertFalse(fx.shell.tick(32L), "the one-shot order is not reported as changed again");
        assertEquals(1, fx.bus.calls, "the confirmed order is consumed exactly once");
    }

    @Test
    void escapeCancelsOrderDialogAndNextHostTickClearsPendingOrder() {
        Fx fx = new Fx();
        fx.readyPreview();
        assertTrue(fx.recipe.actions.order(fx.recipe.state, fx.recipe.previewView.preview(), "plan-1", "recipe-1")
                .awaitingConfirmation());
        String dialog = fx.recipe.actions.pendingOrderDialogId();
        UiInputReply escape = fx.runtime.onInput(keyDown(1, '\u001b'));
        assertTrue(escape.handled());
        assertTrue(fx.shell.dialogs().isCancelled(dialog));
        assertTrue(fx.shell.tick(41L), "cancel cleanup reports visible change to clear pending order");
        assertEquals(0, fx.bus.calls);
        assertFalse(fx.recipe.actions.awaitingOrderConfirmation());
        assertFalse(fx.shell.tick(42L));
        assertEquals(0, fx.bus.calls);
    }

    @Test
    void hostTickDrivesSearchDebounceInProductionInsteadOfOnlyDirectPageTicks() {
        Fx fx = new Fx();
        List<String> queries = new ArrayList<>();
        fx.recipe.searchHandler = (q, seq, rev) -> {
            queries.add(q);
            return new RecipeSearchView.SearchResult(RecipeSearchView.SourceStatus.READY, List.of(), false,
                    rev, seq, "");
        };
        fx.recipe.page.selectTab(RecipeTabs.SEARCH);
        fx.recipe.searchView.applyDraft("iron", 0L, fx.recipe.state);
        assertFalse(fx.shell.tick(3L));
        assertEquals(List.of(), queries, "still within the 4-tick debounce window");
        assertTrue(fx.shell.tick(4L), "debounced search query reports page-local change");
        assertEquals(List.of("iron"), queries, "the host tick issues one search when due");
        assertFalse(fx.shell.tick(5L));
        assertEquals(List.of("iron"), queries, "later ticks do not reissue the same query");
    }
}
