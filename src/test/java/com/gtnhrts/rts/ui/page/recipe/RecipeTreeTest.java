package com.gtnhrts.rts.ui.page.recipe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import com.gtnhrts.rts.api.ui.ThemeTokens;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lwjgl.input.Keyboard;

final class RecipeTreeTest {
    @Test
    void refreshKeepsPreviousTreeOnLoadingFailureAndRetainsKeysAcrossRevisions() {
        RecipeTestFixture f = new RecipeTestFixture();
        RecipeViewState view = f.state;
        RecipeTreeState first = f.treeView.refresh(view);
        assertEquals("rev1", first.revision());
        assertFalse(first.loading());
        List<String> initialRows = f.treeView.rows(view).stream().map(RecipeTreeView.Row::nodeKey).toList();
        assertEquals(List.of("root", "child"), initialRows, "root defaults open, child collapsed, source order kept");
        view.focusNode("child");
        view.confirmSelection("child");
        view.setExpanded("child", true, true);
        view.setScrollAnchor("child");
        List<String> expandedRows = f.treeView.rows(view).stream().map(RecipeTreeView.Row::nodeKey).toList();
        assertEquals(List.of("root", "child", "grand"), expandedRows);

        f.treeSnapshot = new RecipeTreeState.Snapshot(true, false, "rev1", List.of(), List.of());
        RecipeTreeState loading = f.treeView.refresh(view);
        assertTrue(loading.loading() && loading.stale());
        assertEquals(List.of("root", "child", "grand"),
                f.treeView.rows(view).stream().map(RecipeTreeView.Row::nodeKey).toList(),
                "loading refresh keeps old rows and never flashes empty");
        assertEquals("child", view.selectedNodeKey());
        assertEquals("child", view.scrollAnchor());

        f.treeSnapshot = new RecipeTreeState.Snapshot(false, true, "rev2", List.of(), List.of("index-unavailable"));
        RecipeTreeState unavailable = f.treeView.refresh(view);
        assertTrue(unavailable.unavailable() && unavailable.stale());
        assertEquals(3, f.treeView.rows(view).size(), "unavailable source retains last view with stale marker");
        assertEquals("child", view.selectedNodeKey());

        RecipeTreeState.Node renamed = new RecipeTreeState.Node("child", "root", "rts.recipe.child.v2", "item:c",
                "recipe-child-v2", List.of("recipe-child-v2"), List.of(), List.of(), List.of(),
                List.of(), RecipeTreeState.Availability.AVAILABLE, List.of("grand"), false);
        RecipeTreeState.Node root = f.root("rev2");
        f.treeSnapshot = new RecipeTreeState.Snapshot(false, false, "rev2", List.of(root, renamed, f.grand()),
                List.of());
        RecipeTreeState changed = f.treeView.refresh(view);
        assertEquals("rev2", changed.revision());
        assertFalse(changed.stale());
        assertFalse(changed.loading());
        assertEquals(3, f.treeView.rows(view).size(), "same stable keys keep expansion, no reset/flash");
        assertEquals("child", view.selectedNodeKey(), "stable key keeps confirmed selection");
        assertEquals("child", view.scrollAnchor());
        assertEquals("rts.recipe.child.v2",
                f.treeView.rows(view).stream().filter(r -> r.nodeKey().equals("child")).findFirst().orElseThrow().labelKey());
        assertEquals("recipe-child-v2", changed.find("child").orElseThrow().recipeKey());

        RecipeTreeState.Node rootOnly = new RecipeTreeState.Node("root", "", "root", "item:root", "recipe-root",
                List.of("recipe-root"), List.of(), List.of(), List.of(), List.of(),
                RecipeTreeState.Availability.AVAILABLE, List.of(), false);
        f.treeSnapshot = new RecipeTreeState.Snapshot(false, false, "rev3", List.of(rootOnly), List.of());
        f.treeView.refresh(view);
        assertEquals("", view.selectedNodeKey(), "missing node key clears selection");
        assertEquals("", view.scrollAnchor());
        assertTrue(view.explicitlyExpandedKeys().isEmpty());
        assertEquals(List.of("root"), f.treeView.rows(view).stream().map(RecipeTreeView.Row::nodeKey).toList());
        f.treeView.refresh(view);
        assertEquals("rev3", f.treeView.state().revision());
    }

    @Test
    void keyboardExpandCollapseAndFocusStayLocalWhileEnterSendsOneSelectCommand() {
        RecipeTestFixture f = new RecipeTestFixture();
        f.loadTree();
        f.actions.observeRevision(f.state, f.state.revision());
        f.state.focusNode("root");
        RecipeInputConsumer input = f.page.input();
        assertTrue(input.handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, key(Keyboard.KEY_DOWN, 0), null).handled());
        assertEquals("child", f.state.focusedNodeKey(), "Down moves local focus to next visible row");
        assertTrue(input.handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, key(Keyboard.KEY_UP, 0), null).handled());
        assertEquals("root", f.state.focusedNodeKey());
        int before = f.commands.size();
        assertTrue(input.handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, key(Keyboard.KEY_LEFT, 0), null).handled());
        assertTrue(f.state.collapsedKeys().contains("root"));
        assertEquals(List.of("root"), f.treeView.rows(f.state).stream().map(RecipeTreeView.Row::nodeKey).toList());
        assertTrue(input.handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, key(Keyboard.KEY_RIGHT, 0), null).handled());
        assertFalse(f.state.collapsedKeys().contains("root"));
        assertEquals(before, f.commands.size(), "expand/collapse/focus never submits business commands");
        assertEquals("", f.state.selectedNodeKey(), "local focus is not optimistic confirmed selection");
        assertTrue(input.handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, key(Keyboard.KEY_RETURN, 0), null).handled());
        assertEquals(before + 1, f.commands.size());
        assertEquals(RecipeActions.SELECT, f.commands.get(0).type());
        assertEquals("root", f.commands.get(0).args().get("nodeKey"));
        assertEquals("recipe-root", f.commands.get(0).args().get("recipeKey"));
        f.treeView.confirmSelected(f.state, "root");
        assertEquals("root", f.state.selectedNodeKey());
        assertTrue(input.handle(com.gtnhrts.rts.api.nav.InputOwner.WORLD, key(Keyboard.KEY_RETURN, 0), null).handled() == false);
    }

    @Test
    void realLwjglHomeEndPageAndSpaceCodesDriveTreeWithoutLetterDShortcut() {
        RecipeTestFixture f = new RecipeTestFixture();
        f.loadTree();
        f.actions.observeRevision(f.state, f.state.revision());
        f.state.setExpanded("child", true, true);
        f.state.focusNode("root");
        RecipeInputConsumer input = f.page.input();
        assertEquals(List.of("root", "child", "grand"),
                f.treeView.rows(f.state).stream().map(RecipeTreeView.Row::nodeKey).toList());
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_END, 0), null).handled());
        assertEquals("grand", f.state.focusedNodeKey());
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_HOME, 0), null).handled());
        assertEquals("root", f.state.focusedNodeKey());
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_NEXT, 0), null).handled());
        assertEquals("child", f.state.focusedNodeKey(), "PageDown uses the real LWJGL KEY_NEXT code");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_PRIOR, 0), null).handled());
        assertEquals("root", f.state.focusedNodeKey(), "PageUp uses the real LWJGL KEY_PRIOR code");
        int before = f.commands.size();
        assertFalse(input.handle(InputOwner.PAGE, key(Keyboard.KEY_D, 'd'), null).handled(),
                "LWJGL KEY_D (32) is a letter, not an AWT Space shortcut");
        assertEquals(before, f.commands.size());
        assertEquals("root", f.state.focusedNodeKey());
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_SPACE, ' '), null).handled());
        assertEquals(before + 1, f.commands.size(), "real LWJGL KEY_SPACE still activates the focused tree node");
        assertEquals(RecipeActions.SELECT, f.commands.get(before).type());
        assertEquals("root", f.commands.get(before).args().get("nodeKey"));
    }

    @Test
    void layoutHasThreeBreakpointsAnd480By270NeverOverflowsOrInvalidatesCanvas() {
        assertEquals(RecipeLayout.Mode.WIDE_DUAL, RecipeLayout.mode(1080.0d));
        assertEquals(RecipeLayout.Mode.WIDE_DUAL, RecipeLayout.mode(1200.0d));
        assertEquals(RecipeLayout.Mode.MEDIUM_SINGLE, RecipeLayout.mode(720.0d));
        assertEquals(RecipeLayout.Mode.MEDIUM_SINGLE, RecipeLayout.mode(900.0d));
        assertEquals(RecipeLayout.Mode.NARROW_PAGED, RecipeLayout.mode(480.0d));
        assertEquals(RecipeLayout.Mode.NARROW_PAGED, RecipeLayout.mode(719.9d));
        for (Rect bounds : List.of(new Rect(0, 0, 1200, 600), new Rect(0, 0, 800, 480), new Rect(0, 0, 480, 270))) {
            RecipeLayout.Geometry g = RecipeLayout.compute(bounds);
            assertFalse(g.horizontalOverflow(), bounds.toString());
            for (Rect r : List.of(g.tabs(), g.primary(), g.detail())) {
                assertTrue(r.x() >= bounds.x() - 1e-9 && r.x() + r.w() <= bounds.x() + bounds.w() + 1e-9, r.toString());
                assertTrue(r.y() >= bounds.y() - 1e-9 && r.y() + r.h() <= bounds.y() + bounds.h() + 1e-9, r.toString());
                assertTrue(r.w() > 0 && r.h() > 0);
            }
        }
        RecipeTestFixture f = new RecipeTestFixture();
        f.loadTree();
        ThemeStyle theme = ThemeStyle.of(new ThemeTokens("recipe-test", true, Map.of(),
                Map.of(ThemeKeys.FONT_SCALE, 1.0d), false, false));
        TextMeasurer text = new TextMeasurer() {
            @Override public double width(String value, double scale) { return value.length() * 6.0d * scale; }
            @Override public double lineHeight(double scale) { return 10.0d * scale; }
            @Override public double charWidth(int codepoint, double scale) { return 6.0d * scale; }
        };
        for (Rect bounds : List.of(new Rect(0, 0, 1200, 600), new Rect(0, 0, 480, 270))) {
            Canvas2D canvas = new Canvas2D(bounds.w(), bounds.h());
            f.page.render(canvas, new com.gtnhrts.rts.ui.commander.CommanderPage.PageFrame(bounds, theme, text, 1L));
            assertTrue(canvas.invalidOps().isEmpty(), canvas.invalidOps().toString());
            assertFalse(canvas.ops().isEmpty());
        }
    }

    private static UiInputEvent key(int code, int ch) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, code, (char) ch, 0, 0, 0, 0, 0, false, "");
    }
}

/** Test-only fixture; no production static state. */
final class RecipeTestFixture {
    final RecipeViewState state = new RecipeViewState();
    RecipeTreeState.Snapshot treeSnapshot = treeState("rev1");
    RecipeTreeView treeView = new RecipeTreeView(() -> treeSnapshot);
    RecipeSearchView.SearchPort searchHandler = (q, seq, rev) ->
            new RecipeSearchView.SearchResult(RecipeSearchView.SourceStatus.READY, List.of(), false, rev, seq, "");
    final List<com.gtnhrts.rts.api.ui.UiCommand> commands = new ArrayList<>();
    java.util.function.Function<com.gtnhrts.rts.api.ui.UiCommand, com.gtnhrts.rts.api.ui.UiResult> commandHandler =
            cmd -> new com.gtnhrts.rts.api.ui.UiResult(cmd.requestId(), true, "ACCEPTED", "rts.ui.recipe.state.pending",
                    true, "rev2", null);
    final FakeConfirmSink confirmSink = new FakeConfirmSink();
    RecipeActions actions;
    RecipeSearchView searchView;
    RecipePreviewView previewView;
    RecipeFavoritesView favoritesView;
    RecipePage page;
    RecipePreviewView.Preview previewValue;
    RecipeFavoritesView.Snapshot favoriteSnapshot = new RecipeFavoritesView.Snapshot("fav1", List.of(), "");

    RecipeTestFixture() {
        RecipeActions.CommandSink sink = command -> {
            commands.add(command);
            return commandHandler.apply(command);
        };
        actions = new RecipeActions(sink, confirmSink);
        searchView = new RecipeSearchView((q, s, r) -> searchHandler.search(q, s, r));
        previewView = new RecipePreviewView(planId -> previewValue);
        favoritesView = new RecipeFavoritesView(() -> favoriteSnapshot);
        page = new RecipePage(state, actions, treeView, searchView, previewView, favoritesView);
    }

    void loadTree() {
        treeView.refresh(state);
    }

    static UiInputEvent key(int code, int ch) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, code, (char) ch, 0, 0, 0, 0, 0, false, "");
    }

    static RecipeTreeState.Snapshot treeState(String revision) {
        RecipeTestFixtureSupport util = new RecipeTestFixtureSupport();
        return new RecipeTreeState.Snapshot(false, false, revision,
                List.of(RecipeTestFixtureSupport.rootNode(revision), RecipeTestFixtureSupport.childNode(revision),
                        RecipeTestFixtureSupport.grandNode()), List.of());
    }

    RecipeTreeState.Node root(String rev) { return RecipeTestFixtureSupport.rootNode(rev); }
    RecipeTreeState.Node child(String rev) { return RecipeTestFixtureSupport.childNode(rev); }
    RecipeTreeState.Node grand() { return RecipeTestFixtureSupport.grandNode(); }

    static final class FakeConfirmSink implements RecipeActions.ConfirmSink {
        final List<com.gtnhrts.rts.ui.commander.CommanderDialogs.ConfirmRequest> requests = new ArrayList<>();
        final java.util.Map<String, com.gtnhrts.rts.ui.commander.CommanderDialogs.ConfirmRequest> approved =
                new java.util.LinkedHashMap<>();

        @Override
        public String requestConfirm(com.gtnhrts.rts.ui.commander.CommanderDialogs.ConfirmRequest request) {
            requests.add(request);
            return request.id();
        }

        @Override
        public java.util.Optional<com.gtnhrts.rts.ui.commander.CommanderDialogs.ConfirmRequest> takeConfirmed(String id) {
            return java.util.Optional.ofNullable(approved.remove(id));
        }
    }
}

final class RecipeTestFixtureSupport {
    static RecipeTreeState.Node rootNode(String rev) { return new RecipeTreeState.Node("root", "", "rts.recipe.root", "item:root",
            "recipe-root", List.of("recipe-root", "recipe-root-alt", "recipe-root-alt2"), List.of(),
            List.of(), List.of(), List.of(), RecipeTreeState.Availability.AVAILABLE, List.of("child"), false); }
    static RecipeTreeState.Node childNode(String rev) { return new RecipeTreeState.Node("child", "root", "rts.recipe.child", "item:c",
            "recipe-child", List.of("recipe-child", "recipe-child-alt"), List.of(), List.of(), List.of(),
            List.of(), RecipeTreeState.Availability.AVAILABLE, List.of("grand"), false); }
    static RecipeTreeState.Node grandNode() { return new RecipeTreeState.Node("grand", "child", "rts.recipe.grand", "item:g",
            "recipe-grand", List.of("recipe-grand"), List.of(), List.of(), List.of(), List.of(),
            RecipeTreeState.Availability.AVAILABLE, List.of(), false); }
}
