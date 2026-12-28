package com.gtnhrts.rts.ui.page.recipe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.SearchItem;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.ui.commander.CommanderPage;
import com.gtnhrts.rts.ui.core.theme.DefaultThemes;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.canvas.DrawOp;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.lwjgl.input.Keyboard;

final class RecipeSearchTest {
    @Test
    void forgeTerminalUsesLiveSearchAndNeverActivatesUnavailableActions() {
        List<String> calls = new ArrayList<>();
        var page = new RecipePage((query, seq, revision) -> {
            calls.add(query);
            return RecipeSearchView.result(RecipeSearchView.SourceStatus.READY, List.of(
                    new SearchItem("item:iron", "item", List.of("Iron"), "base", "", "", 1),
                    new SearchItem("fluid:iron", "fluid", List.of("Molten iron"), "base", "", "", 0)), false, revision, seq);
        });
        var input = page.input();
        input.handle(InputOwner.PAGE, RecipeTestFixture.key(Keyboard.KEY_ESCAPE, 0), null);
        assertFalse(page.searchView().input().focused());
        var narrow = new Rect(61, 42, 408, 198);
        var canvas = terminal(page, narrow);
        assertTrue(input.handle(InputOwner.PAGE, click(canvas, RecipeSearchInput.PLACEHOLDER_KEY), null).handled());
        assertTrue(page.searchView().input().focused());
        input.handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.TEXT, 0, '\0', 0, 0, 0, 0, 0, false, "iron"), null);
        input.handle(InputOwner.PAGE, click(canvas, "rts.ui.recipe.tab.search"), null);
        assertEquals(List.of("iron"), calls);
        for (var bounds : List.of(narrow, new Rect(86, 44, 552, 270), new Rect(98, 46, 804, 460), new Rect(155, 60, 1116, 600))) {
            canvas = terminal(page, bounds);
            for (var op : canvas.ops()) if (op.text().startsWith("rts.ui.recipe.locked.")) {
                assertFalse(input.handle(InputOwner.PAGE, click(canvas, op.text()), null).handled());
            }
            assertEquals(RecipeTabs.SEARCH, page.state().activeTab());
        }
        input.handle(InputOwner.PAGE, click(canvas, "rts.ui.recipe.search.fluid"), null);
        canvas = terminal(page, narrow);
        assertTrue(canvas.ops().stream().anyMatch(op -> op.text().equals("Molten iron")));
        assertFalse(canvas.ops().stream().anyMatch(op -> op.text().equals("Iron")));
        input.handle(InputOwner.PAGE, click(canvas, "rts.ui.recipe.search.clear"), null);
        assertEquals("", page.state().queryDraft());
        assertTrue(page.searchView().items().isEmpty());
        assertEquals(List.of("iron"), calls);
    }

    private static UiInputEvent click(Canvas2D canvas, String key) {
        Rect r = canvas.ops().stream().filter(o -> key.equals(o.text())).findFirst().orElseThrow().rect();
        return new UiInputEvent(UiInputKind.MOUSE_DOWN, 0, '\0', (int) (r.x() + r.w()/2), (int) (r.y() + r.h()/2), 0, 0, 0, false, "");
    }

    private static Canvas2D terminal(RecipePage page, Rect b) {
        var canvas = new Canvas2D();
        var text = new TextMeasurer() {
            @Override public double width(String value, double scale) { return value.length() * 6 * scale; }
            @Override public double lineHeight(double scale) { return 10 * scale; }
            @Override public double charWidth(int codePoint, double scale) { return 6 * scale; }
        };
        page.render(canvas, new CommanderPage.PageFrame(b, ThemeStyle.of(DefaultThemes.defaultTokens()), text, 1));
        assertTrue(canvas.invalidOps().isEmpty());
        for (var op : canvas.ops()) {
            var r = op.rect();
            assertTrue(r.x() >= b.x() && r.y() >= b.y() && r.x() + r.w() <= b.x() + b.w() + 1e-6
                    && r.y() + r.h() <= b.y() + b.h() + 1e-6, op.toString());
            if (op.kind() == DrawOp.DrawOpKind.FILL_ROUND_RECT) assertTrue(op.radius() == 5 || op.radius() == 8);
        }
        return canvas;
    }

    @Test
    void debounceUsesInjectedTicksOnlyAndPlainEnterIssuesExactlyOneQuery() {
        RecipeTestFixture f = new RecipeTestFixture();
        List<String> calls = new ArrayList<>();
        f.searchHandler = (q, seq, rev) -> {
            calls.add(q + "#" + seq + "@" + rev);
            return new RecipeSearchView.SearchResult(RecipeSearchView.SourceStatus.READY, List.of(), false, rev, seq, "");
        };
        f.page.selectTab(RecipeTabs.SEARCH);
        f.state.observeRevision("rev1");
        f.loadTree();
        var input = f.page.input();
        assertTrue(input.handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.CHAR, 0, 'b', 0, 0, 0, 0, 0, false, "b"), null).handled());
        assertTrue(input.handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.KEY_DOWN, 0, '\0', 0, 0, 0, 0, 0, false, ""), null).handled());
        assertEquals("b", f.searchView.input().text(), "keyCode=0 KEY_DOWN inserts nothing; CHAR inserts once");
        assertEquals("b", f.state.queryDraft());
        assertTrue(calls.isEmpty(), "no query before the four-tick debounce");
        assertFalse(f.page.tick(3), "tick 3 is still debounced");
        assertTrue(calls.isEmpty());
        assertTrue(f.page.tick(4), "tick 4 issues one query");
        assertEquals(List.of("b#1@rev1"), calls);
        assertEquals(RecipeSearchView.Status.EMPTY, f.searchView.status());
        assertTrue(f.searchView.isEmptyOnlyAfterSuccessfulEmptyResult());
        assertFalse(f.page.tick(5), "no repeated ticks after due consumed");
        // Composing Enter commits preedit only; following plain Enter triggers once.
        assertTrue(input.handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.TEXT, 0, '\0', 0, 0, 0, 0, 0, true, "bei"), null).handled());
        assertEquals("b", f.searchView.input().text());
        assertEquals("bei", f.searchView.input().model().preedit());
        assertTrue(input.handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.KEY_DOWN, Keyboard.KEY_RETURN, '\0', 0, 0, 0, 0, 0, true, ""), null).handled());
        assertEquals("bbei", f.searchView.input().text());
        assertFalse(f.page.tick(50), "committing composition does not auto-submit");
        assertTrue(calls.size() == 1);
        assertTrue(input.handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.KEY_DOWN, Keyboard.KEY_RETURN, '\0', 0, 0, 0, 0, 0, false, ""), null).handled());
        assertEquals(List.of("b#1@rev1", "bbei#2@rev1"), calls, "next non-composing Enter submits current query once");
        // Focused text consumes B/P/K as characters rather than page shortcuts.
        int commandCount = f.commands.size();
        assertTrue(input.handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.CHAR, 0, 'k', 0, 0, 0, 0, 0, false, "k"), null).handled());
        assertEquals("bbeik", f.searchView.input().text());
        assertEquals(commandCount, f.commands.size());
        assertTrue(input.handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.CHAR, 0, 'x', 0, 0, 0, 0, 0, false, "x"), null).handled());
    }

    @Test
    void composingEscapeCancelsPreeditAndEscWithoutCompositionReleasesFocusOrPage() {
        RecipeTestFixture f = new RecipeTestFixture();
        f.page.selectTab(RecipeTabs.SEARCH);
        f.searchHandler = (q, s, r) -> new RecipeSearchView.SearchResult(RecipeSearchView.SourceStatus.READY, List.of(),
                false, r, s, "");
        UiInputEvent composingEscape = new UiInputEvent(UiInputKind.KEY_DOWN, Keyboard.KEY_ESCAPE, '\0', 0, 0, 0, 0, 0, true, "");
        assertTrue(f.page.input().handle(InputOwner.PAGE, composingEscape, null).handled());
        assertFalse(f.searchView.input().composing());
        assertTrue(f.searchView.input().focused(), "IME escape does not clear search focus");
        UiInputEvent plainEsc = new UiInputEvent(UiInputKind.KEY_DOWN, Keyboard.KEY_ESCAPE, '\0', 0, 0, 0, 0, 0, false, "");
        assertTrue(f.page.input().handle(InputOwner.PAGE, plainEsc, null).handled());
        assertFalse(f.searchView.input().focused());
        assertFalse(f.page.input().handle(InputOwner.PAGE, plainEsc, null).handled(),
                "next Escape is handed to page/host layer, never stolen as a global key");
        assertEquals(0, f.commands.size());
    }

    @Test
    void portOrderScoresNamesArePreservedAndDuplicateKeysDroppedWithoutSorting() {
        RecipeTestFixture f = new RecipeTestFixture();
        List<SearchItem> raw = List.of(
                item("zzz", 9.75, "Zed"),
                item("aaa", 3.25, "Alpha"),
                item("zzz", 1.0, "Duplicate zzz"),
                item("mmm", 8.5, "Mid"));
        f.searchHandler = (q, seq, rev) -> new RecipeSearchView.SearchResult(
                RecipeSearchView.SourceStatus.READY, raw, true, rev, seq, "");
        f.page.selectTab(RecipeTabs.SEARCH);
        assertTrue(f.searchView.submitNow(0, f.state));
        assertEquals(List.of("zzz", "aaa", "mmm"), f.searchView.items().stream().map(SearchItem::key).toList());
        assertEquals(List.of(9.75d, 3.25d, 8.5d), f.searchView.items().stream().map(SearchItem::score).toList(),
                "P076 score/order preserved exactly; no re-sort, rounding or recomputation");
        assertEquals(List.of("Zed"), f.searchView.items().get(0).names(), "first duplicate wins, names untouched");
        assertTrue(f.searchView.truncated());
        assertEquals(RecipeSearchView.Status.READY, f.searchView.status());
        f.searchHandler = (q, seq, rev) -> new RecipeSearchView.SearchResult(RecipeSearchView.SourceStatus.READY,
                List.of(), true, rev, seq, "");
        assertTrue(f.searchView.submitNow(1, f.state));
        assertEquals(RecipeSearchView.Status.READY, f.searchView.status());
        assertTrue(f.searchView.items().isEmpty());
        assertFalse(f.searchView.isEmptyOnlyAfterSuccessfulEmptyResult(), "truncated READY empty is not a confirmed no-match");
    }

    @Test
    void failedBuildingUnavailableAreNotEmptyKeepPreviousItemsAndRetryIsExplicitNewSequence() {
        RecipeTestFixture f = new RecipeTestFixture();
        List<Long> seqs = new ArrayList<>();
        SearchItem original = item("kept", 2.0, "Kept");
        f.searchHandler = (q, seq, rev) -> {
            seqs.add(seq);
            return new RecipeSearchView.SearchResult(RecipeSearchView.SourceStatus.READY, List.of(original), false, rev, seq, "");
        };
        f.page.selectTab(RecipeTabs.SEARCH);
        f.searchView.submitNow(0, f.state);
        assertEquals(List.of("kept"), f.searchView.items().stream().map(SearchItem::key).toList());
        for (RecipeSearchView.SourceStatus status : List.of(RecipeSearchView.SourceStatus.FAILED,
                RecipeSearchView.SourceStatus.BUILDING, RecipeSearchView.SourceStatus.UNAVAILABLE)) {
            long before = seqs.size();
            f.searchHandler = (q, seq, rev) -> {
                seqs.add(seq);
                return new RecipeSearchView.SearchResult(status, List.of(), false, rev, seq, "");
            };
            assertTrue(f.searchView.submitNow(1, f.state));
            assertEquals(before + 1, seqs.size());
            assertEquals(switch (status) {
                case FAILED -> RecipeSearchView.Status.FAILED;
                case BUILDING -> RecipeSearchView.Status.BUILDING;
                default -> RecipeSearchView.Status.UNAVAILABLE;
            }, f.searchView.status());
            assertFalse(f.searchView.isEmptyOnlyAfterSuccessfulEmptyResult());
            assertEquals(List.of("kept"), f.searchView.items().stream().map(SearchItem::key).toList(),
                    "previous results retained but marked stale, never displayed as no-match");
            assertTrue(f.searchView.showingPreviousResults());
            assertEquals("", f.searchView.truncated() ? "bad" : "");
        }
        int calls = seqs.size();
        f.searchView.requestRetry(10);
        assertFalse(f.page.tick(9), "no automatic retry before scheduled injected tick");
        assertEquals(calls, seqs.size());
        f.searchView.requestRetry(10);
        f.searchHandler = (q, seq, rev) -> {
            seqs.add(seq);
            return new RecipeSearchView.SearchResult(RecipeSearchView.SourceStatus.READY,
                    List.of(), false, rev, seq, "");
        };
        assertTrue(f.page.tick(10), "explicit retry issues a new sequence once");
        assertEquals(calls + 1, seqs.size());
        assertEquals(RecipeSearchView.Status.EMPTY, f.searchView.status());
        assertTrue(f.searchView.isEmptyOnlyAfterSuccessfulEmptyResult());
    }

    @Test
    void oldQuerySequenceOrRevisionIsDiscardedAndLeavingPageClearsQuery() {
        RecipeTestFixture f = new RecipeTestFixture();
        f.state.observeRevision("rev5");
        f.page.selectTab(RecipeTabs.SEARCH);
        f.searchHandler = (q, seq, rev) -> new RecipeSearchView.SearchResult(RecipeSearchView.SourceStatus.READY,
                List.of(item("old", 5.0, "Old")), false, rev, seq - 1, "");
        assertTrue(f.searchView.submitNow(1, f.state));
        assertEquals(RecipeSearchView.Status.IDLE, f.searchView.status(), "late seq cannot overwrite");
        assertTrue(f.searchView.items().isEmpty());
        f.searchHandler = (q, seq, rev) -> new RecipeSearchView.SearchResult(RecipeSearchView.SourceStatus.READY,
                List.of(item("older-rev", 5.0, "Old")), false, "rev4", seq, "");
        assertTrue(f.searchView.submitNow(2, f.state));
        assertEquals(RecipeSearchView.Status.IDLE, f.searchView.status(), "older revision cannot overwrite newer");
        f.searchHandler = (q, seq, rev) -> new RecipeSearchView.SearchResult(RecipeSearchView.SourceStatus.READY,
                List.of(item("good", 1.0, "Good")), false, "rev5", seq, "");
        f.searchView.onTextInput("x", 2, f.state);
        assertTrue(f.searchView.submitNow(3, f.state));
        assertEquals(RecipeSearchView.Status.READY, f.searchView.status());
        assertEquals(List.of("good"), f.searchView.items().stream().map(SearchItem::key).toList());
        f.page.dispose();
        assertEquals("", f.searchView.input().text());
        assertEquals("", f.state.queryDraft());
        assertEquals(RecipeSearchView.Status.IDLE, f.searchView.status());
        assertTrue(f.searchView.items().isEmpty());
        assertFalse(f.searchView.input().focused());
        assertFalse(f.searchView.onTick(100, f.state), "disposed/left page retains no pending search");
    }

    @Test
    void realLwjglKeyDownTextInsertsIntoFocusedSearchAndSchedulesDebounce() {
        RecipeTestFixture f = new RecipeTestFixture();
        List<String> calls = new ArrayList<>();
        f.searchHandler = (q, seq, rev) -> {
            calls.add(q + "#" + seq + "@" + rev);
            return new RecipeSearchView.SearchResult(RecipeSearchView.SourceStatus.READY,
                    List.of(item("bd-hit", 1.0d, "BD Hit")), false, rev, seq, "");
        };
        f.state.observeRevision("rev1");
        f.page.selectTab(RecipeTabs.SEARCH);
        var input = f.page.input();
        // Real host contract: McUiScreen sends KEY_DOWN (LWJGL code + ch/text); no CHAR is emitted.
        assertTrue(input.handle(InputOwner.PAGE, keyDown(Keyboard.KEY_B, 'b', "b"), null).handled());
        assertTrue(input.handle(InputOwner.PAGE, keyDown(Keyboard.KEY_D, 'd', "d"), null).handled());
        assertEquals("bd", f.searchView.input().text());
        assertEquals("bd", f.state.queryDraft());
        assertTrue(calls.isEmpty(), "typing alone never issues a query before the four-tick debounce");
        assertFalse(f.page.tick(3));
        assertTrue(f.page.tick(4));
        assertEquals(List.of("bd#1@rev1"), calls);
        assertEquals(RecipeSearchView.Status.READY, f.searchView.status());
        assertEquals(List.of("bd-hit"), f.searchView.items().stream().map(SearchItem::key).toList(),
                "real-key typed query renders the port result");
        assertEquals(0, f.commands.size(), "KEY_D (LWJGL 32) is text here, never a tree select/Space shortcut");
        UiInputEvent ctrlC = new UiInputEvent(UiInputKind.KEY_DOWN, Keyboard.KEY_C, 'c', 0, 0, 0, 0, 2, false, "c");
        assertTrue(input.handle(InputOwner.PAGE, ctrlC, null).handled());
        assertEquals("bd", f.searchView.input().text(), "Ctrl-modified printable keys do not insert text");
    }

    private static UiInputEvent keyDown(int code, char ch, String text) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, code, ch, 0, 0, 0, 0, 0, false, text);
    }

    private static SearchItem item(String key, double score, String name) {
        return new SearchItem(key, "item", List.of(name), "gt", "icon:" + key, "badge:" + key, score);
    }
}
