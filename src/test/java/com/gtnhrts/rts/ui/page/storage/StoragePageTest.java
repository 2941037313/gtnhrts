package com.gtnhrts.rts.ui.page.storage;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.commander.CommanderDialogs;
import com.gtnhrts.rts.ui.commander.CommanderPage;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.canvas.DrawOp;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.*;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.lwjgl.input.Keyboard;

final class StoragePageTest {
    private static UiInputEvent key(int code) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, code, (char) 0, 0, 0, 0, 0, 0, false, "");
    }
    private static UiInputEvent keyChar(int code, char ch) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, code, ch, 0, 0, 0, 0, 0, false, "");
    }
    private static UiInputEvent text(String value, boolean composing) {
        return new UiInputEvent(UiInputKind.TEXT, 0, (char) 0, 0, 0, 0, 0, 0, composing, value);
    }
    private static ThemeStyle theme() {
        return ThemeStyle.of(new ThemeTokens("storage-test", false, Map.of(), Map.of(), false, false));
    }
    private static TextMeasurer text() {
        return new TextMeasurer() {
            @Override public double width(String value, double scale) { return (value == null ? 0 : value.length()) * 6.0d * scale; }
            @Override public double lineHeight(double scale) { return 10.0d * scale; }
            @Override public double charWidth(int codePoint, double scale) { return 6.0d * scale; }
        };
    }

    @Test
    void pageIdentityAndThreeBreakpointsNeverOverflow() {
        StorageTestFixture f = new StorageTestFixture();
        assertEquals("storage", f.page.page().value());
        assertEquals("rts.ui.storage.title", f.page.titleKey());
        assertEquals(StorageTabs.CATALOG, f.page.state().activeTab());
        assertEquals(StorageLayout.Mode.WIDE_DUAL, StorageLayout.mode(1080.0d));
        assertEquals(StorageLayout.Mode.MEDIUM_SINGLE, StorageLayout.mode(720.0d));
        assertEquals(StorageLayout.Mode.NARROW_PAGED, StorageLayout.mode(480.0d));
        for (Rect bounds : List.of(new Rect(0, 0, 1200, 600), new Rect(0, 0, 800, 480),
                new Rect(0, 0, 480, 270))) {
            StorageLayout.Geometry g = StorageLayout.compute(bounds);
            assertFalse(g.horizontalOverflow());
            assertInside(bounds, g.tabs());
            assertInside(bounds, g.primary());
            assertInside(bounds, g.actions());
            if (g.mode() == StorageLayout.Mode.WIDE_DUAL) {
                assertInside(bounds, g.detail());
                assertTrue(g.primary().w() > 0 && g.detail().w() > 0);
            }
        }
        StorageLayout.Geometry zero = StorageLayout.compute(new Rect(0, 0, 0, 0));
        assertEquals(StorageLayout.Mode.NARROW_PAGED, zero.mode());
        assertFalse(zero.horizontalOverflow());
    }
    private static void assertInside(Rect bounds, Rect inner) {
        assertTrue(inner.x() >= bounds.x() - 1e-6 && inner.y() >= bounds.y() - 1e-6);
        assertTrue(inner.x() + inner.w() <= bounds.x() + bounds.w() + 1e-6);
        assertTrue(inner.y() + inner.h() <= bounds.y() + bounds.h() + 1e-6);
        assertTrue(inner.w() > 0 && inner.h() > 0);
    }

    @Test
    void forgeCatalogKeepsLockedControlsInertAndFiltersRealRowsBeforeOpeningDetails() {
        var fixture = new StorageTestFixture();
        var page = new StoragePage(fixture.catalogView);
        var input = page.input();
        assertFalse(input.focusRenameWorkspace());
        assertFalse(input.focusListTarget());
        assertFalse(input.focusPriority());
        for (Rect b : List.of(new Rect(61, 42, 408, 198), new Rect(86, 44, 552, 270),
                new Rect(98, 46, 804, 460), new Rect(155, 60, 1116, 600))) {
            var canvas = browser(page, b);
            for (var op : canvas.ops()) if (op.text().startsWith("rts.ui.storage.locked."))
                assertFalse(input.handle(InputOwner.PAGE, click(canvas, op.text()), null).handled());
            assertEquals(StorageTabs.CATALOG, page.state().activeTab());
            assertTrue(input.handle(InputOwner.PAGE, click(canvas, "rts.ui.storage.catalog.search"), null).handled());
            input.handle(InputOwner.PAGE, text("chest", false), null);
            canvas = browser(page, b);
            assertFalse(canvas.ops().stream().anyMatch(op -> op.text().equals("storage:drawer")));
            assertTrue(input.handle(InputOwner.PAGE, click(canvas, "storage:chest"), null).handled());
            assertTrue(page.state().detailOpen());
            assertFalse(input.focused());
            canvas = browser(page, b);
            assertTrue(canvas.ops().stream().anyMatch(op -> op.text().equals("warehouse")));
            assertTrue(canvas.ops().stream().anyMatch(op -> op.text().equals("rts.ui.storage.catalog.unknown")));
            assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_ESCAPE), null).handled());
            assertFalse(page.state().detailOpen());
            input.handle(InputOwner.PAGE, click(browser(page, b), "rts.ui.storage.catalog.clear"), null);
            assertEquals("", page.state().filter(StorageViewState.FILTER_QUERY));
            assertFalse(page.actions().anyPending());
        }
    }

    private static UiInputEvent click(Canvas2D canvas, String key) {
        Rect r = canvas.ops().stream().filter(o -> key.equals(o.text())).findFirst().orElseThrow().rect();
        return new UiInputEvent(UiInputKind.MOUSE_DOWN, 0, '\0', (int) (r.x() + r.w()/2), (int) (r.y() + r.h()/2), 0, 0, 0, false, "");
    }

    private static Canvas2D browser(StoragePage page, Rect bounds) {
        var canvas = new Canvas2D();
        page.render(canvas, new CommanderPage.PageFrame(bounds, theme(), text(), 1));
        assertTrue(canvas.invalidOps().isEmpty());
        for (var op : canvas.ops()) {
            assertInside(bounds, op.rect());
            if (op.kind() == DrawOp.DrawOpKind.FILL_ROUND_RECT) assertTrue(op.radius() == 5 || op.radius() == 8);
        }
        return canvas;
    }

    @Test
    void renderAllTabsAtNarrowAndWideUsesOnlyThemeTokensAndNeverInvalidatesCanvas() {
        StorageTestFixture f = new StorageTestFixture();
        f.refresh();
        ThemeStyle theme = theme();
        TextMeasurer text = text();
        for (StorageTabs tab : StorageTabs.values()) {
            f.page.selectTab(tab);
            for (Rect bounds : List.of(new Rect(0, 0, 480, 270), new Rect(0, 0, 1200, 600))) {
                Canvas2D canvas = new Canvas2D(bounds.w(), bounds.h());
                f.page.render(canvas, new CommanderPage.PageFrame(bounds, theme, text, 1L));
                assertTrue(canvas.invalidOps().isEmpty(), "invalid canvas ops on " + tab + " " + canvas.invalidOps());
                assertFalse(canvas.ops().isEmpty());
                for (DrawOp op : canvas.ops()) {
                    assertInside(bounds, op.rect());
                    if (op.kind() == DrawOp.DrawOpKind.TEXT) {
                        assertNotNull(op.style());
                        assertTrue(op.style().colorArgb() == theme.argb(com.gtnhrts.rts.ui.core.theme.ThemeKeys.TEXT)
                                || op.style().colorArgb() == theme.argb(com.gtnhrts.rts.ui.core.theme.ThemeKeys.TEXT_MUTED)
                                || op.style().colorArgb() == theme.argb(com.gtnhrts.rts.ui.core.theme.ThemeKeys.ACCENT));
                    }
                }
                List<String> texts = canvas.ops().stream().filter(o -> o.kind() == DrawOp.DrawOpKind.TEXT)
                        .map(DrawOp::text).toList();
                assertTrue(texts.contains(tab.titleKey()));
                assertFalse(texts.contains("rts.ui.storage.title"), "The shell owns the page title");
            }
        }
        // Policy PASSIVE and line PASSIVE are explicit display facts, not predictions.
        f.page.selectTab(StorageTabs.POLICY);
        Canvas2D policy = new Canvas2D(1200, 600);
        f.page.render(policy, new CommanderPage.PageFrame(new Rect(0, 0, 1200, 600), theme, text, 1L));
        assertTrue(policy.ops().stream().anyMatch(o -> o.text().contains("rts.ui.storage.policy.passive")));
        f.page.selectTab(StorageTabs.LINE);
        f.state.select(StorageViewState.SELECT_LINE, "line-passive", 0L);
        Canvas2D line = new Canvas2D(1200, 600);
        f.page.render(line, new CommanderPage.PageFrame(new Rect(0, 0, 1200, 600), theme, text, 1L));
        assertTrue(line.ops().stream().anyMatch(o -> o.text().contains("rts.ui.storage.line.mode.passive")));
        assertTrue(line.ops().stream().anyMatch(o -> o.text().contains("rts.ui.storage.policy.passive")));
        assertTrue(line.ops().stream().anyMatch(o -> o.text().contains("rts.ui.storage.state.outcomeUnknown")));
    }

    @Test
    void focusedTextFieldsConsumeBpkCharactersAndCompositionEnterOnlyCommitsPreedit() {
        StorageTestFixture f = new StorageTestFixture();
        f.refresh();
        StorageInputConsumer input = f.page.input();
        assertTrue(input.focusFilter());
        assertTrue(input.handle(InputOwner.PAGE, keyChar(Keyboard.KEY_B, 'B'), null).handled());
        assertTrue(input.handle(InputOwner.PAGE, keyChar(Keyboard.KEY_P, 'P'), null).handled());
        assertTrue(input.handle(InputOwner.PAGE, keyChar(Keyboard.KEY_K, 'K'), null).handled());
        assertEquals("BPK", input.draftText());
        assertEquals("BPK", f.state.filter(StorageViewState.FILTER_QUERY));
        assertTrue(f.commands.isEmpty(), "B/P/K in a focused field are characters, never shortcuts");
        assertTrue(input.handle(InputOwner.PAGE, text("ren", true), null).handled());
        assertTrue(input.composing());
        assertEquals("ren", input.preedit());
        assertTrue(f.commands.isEmpty(), "preedit is not a draft submit");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_RETURN), null).handled());
        assertFalse(input.composing());
        assertTrue(input.draftText().endsWith("ren"));
        assertTrue(f.commands.isEmpty(), "composition Enter only commits preedit, never submits command");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_ESCAPE), null).handled());
        assertFalse(input.focused());

        f.page.selectTab(StorageTabs.WORKSPACE);
        f.state.select(StorageViewState.SELECT_WORKSPACE, "ws-a", 0L);
        f.state.setDraft(StorageViewState.DRAFT_RENAME, "Renamed A", 0L);
        assertTrue(input.focusRenameWorkspace());
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_RETURN), null).handled());
        assertEquals(1, f.commands.size());
        assertEquals(StorageActions.WORKSPACE, f.commands.get(0).type());
        assertEquals("rename", f.commands.get(0).args().get("action"));
        assertEquals("ws-a", f.commands.get(0).args().get("workspaceId"));
        assertEquals("Renamed A", f.commands.get(0).args().get("name"));
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_RETURN), null).handled());
        assertEquals(1, f.commands.size(), "pending rename cannot be resubmitted");
    }

    @Test
    void escapeOrderComposingFocusLayerAndPageTabCycling() {
        StorageTestFixture f = new StorageTestFixture();
        f.refresh();
        StorageInputConsumer input = f.page.input();
        input.focusFilter();
        input.handle(InputOwner.PAGE, text("pre", true), null);
        assertTrue(input.composing());
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_ESCAPE), null).handled());
        assertFalse(input.composing());
        assertTrue(input.focused(), "first Esc only clears composition");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_ESCAPE), null).handled());
        assertFalse(input.focused(), "second Esc clears input focus");
        f.state.pushLayer("detail:ws-a");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_ESCAPE), null).handled());
        assertFalse(f.state.detailOpen(), "third Esc closes page-internal layer");
        assertFalse(input.handle(InputOwner.PAGE, key(Keyboard.KEY_ESCAPE), null).handled(), "next Esc belongs to host/page close");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_TAB), null).handled());
        assertEquals(StorageTabs.WORKSPACE, f.state.activeTab());
        assertFalse(input.handle(InputOwner.PAGE, key(Keyboard.KEY_RETURN), null).handled() && f.commands.size() > 0);
        assertEquals(0, f.commands.size());
    }

    @Test
    void missingSelectionClearsAndNeverUsesStaleIdWhileRefreshRevisionReleasesPending() {
        StorageTestFixture f = new StorageTestFixture();
        f.refresh();
        f.page.selectTab(StorageTabs.WORKSPACE);
        f.state.select(StorageViewState.SELECT_WORKSPACE, "ws-a", 0L);
        f.state.setDraft(StorageViewState.DRAFT_RENAME, "Draft Name", 0L);
        f.page.input().focusRenameWorkspace();
        f.page.input().handle(InputOwner.PAGE, key(Keyboard.KEY_RETURN), null);
        assertEquals(1, f.commands.size());
        assertTrue(f.actions.anyPending());
        f.page.input().blur();
        // Remove the selected workspace from the source; the refresh must clear selection.
        f.workspaceSnapshot = new StorageWorkspaceView.Snapshot("r3", List.of(), "", true);
        f.refresh();
        assertEquals("", f.state.selectedWorkspaceId());
        assertTrue(f.page.workspaceView().selected(f.state) == null);
        assertTrue(f.renderText(StorageTabs.WORKSPACE, 480, 270).contains("rts.ui.storage.workspace.none"));
        assertFalse(f.actions.anyPending(), "new readback revision releases pending guard without replay");
        int before = f.commands.size();
        f.state.setDraft(StorageViewState.DRAFT_RENAME, "Other", 0L);
        f.page.input().focusRenameWorkspace();
        f.page.input().handle(InputOwner.PAGE, key(Keyboard.KEY_RETURN), null);
        assertEquals(before, f.commands.size(), "missing old workspace never submits an old-id command");
    }

    @Test
    void realLwjglKeyCodesDriveFocusedTypingEditingAndUnfocusedNavigation() {
        StorageTestFixture f = new StorageTestFixture();
        f.refresh();
        StorageInputConsumer input = f.page.input();
        assertTrue(input.focusFilter());
        // Real host KEY_DOWN letters carry LWJGL code + typed char; none are AWT control codes.
        for (int[] typed : new int[][] {{Keyboard.KEY_H, 'h'}, {Keyboard.KEY_E, 'e'},
                {Keyboard.KEY_L, 'l'}, {Keyboard.KEY_L, 'l'}, {Keyboard.KEY_O, 'o'}}) {
            assertTrue(input.handle(InputOwner.PAGE, keyChar(typed[0], (char) typed[1]), null).handled());
        }
        assertEquals("hello", input.draftText());
        assertEquals("hello", f.state.filter(StorageViewState.FILTER_QUERY));
        assertTrue(f.commands.isEmpty());
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_BACK), null).handled());
        assertEquals("hell", input.draftText(), "KEY_BACK is Backspace; it edits the field and never commits");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_LEFT), null).handled());
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_DELETE), null).handled());
        assertEquals("hel", input.draftText(), "KEY_LEFT moves the caret and KEY_DELETE removes forward");
        assertTrue(input.handle(InputOwner.PAGE, keyChar(Keyboard.KEY_SPACE, ' '), null).handled());
        assertEquals("hel ", input.draftText(), "KEY_SPACE inserts a space into a focused field");
        assertTrue(f.commands.isEmpty(), "editing keys never submit a command");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_ESCAPE), null).handled());
        assertFalse(input.focused());

        f.page.selectTab(StorageTabs.WORKSPACE);
        f.state.select(StorageViewState.SELECT_WORKSPACE, "ws-a", 0L);
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_DOWN), null).handled());
        assertEquals("ws-b", f.state.selectedWorkspaceId(), "KEY_DOWN selects next visible workspace");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_UP), null).handled());
        assertEquals("ws-a", f.state.selectedWorkspaceId(), "KEY_UP selects previous workspace");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_NEXT), null).handled());
        assertEquals("ws-b", f.state.selectedWorkspaceId(), "KEY_NEXT pages/moves forward");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_PRIOR), null).handled());
        assertEquals("ws-a", f.state.selectedWorkspaceId(), "KEY_PRIOR pages/moves backward");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_END), null).handled());
        assertNotEquals("ws-a", f.state.selectedWorkspaceId(), "KEY_END moves to the last row");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_HOME), null).handled());
        assertEquals("ws-a", f.state.selectedWorkspaceId(), "KEY_HOME moves to the first row");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_RETURN), null).handled());
        assertTrue(f.state.detailOpen(), "KEY_RETURN opens the selected workspace detail layer");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_ESCAPE), null).handled());
        assertFalse(f.state.detailOpen(), "KEY_ESCAPE pops the page layer before releasing to the host");
        assertEquals(0, f.commands.size(), "navigation keys never submit storage commands");
    }
}

final class FakeConfirmSink implements StorageActions.ConfirmSink {
    final List<CommanderDialogs.ConfirmRequest> requests = new ArrayList<>();
    final Map<String, CommanderDialogs.ConfirmRequest> approved = new LinkedHashMap<>();
    @Override public String requestConfirm(CommanderDialogs.ConfirmRequest request) {
        requests.add(request);
        return request.id();
    }
    @Override public Optional<CommanderDialogs.ConfirmRequest> takeConfirmed(String dialogId) {
        return Optional.ofNullable(approved.remove(dialogId));
    }
    void approve(String dialogId) {
        for (CommanderDialogs.ConfirmRequest request : requests)
            if (request.id().equals(dialogId)) approved.put(dialogId, request);
    }
}

final class StorageTestFixture {
    final StorageViewState.MemoryPort port = new StorageViewState.MemoryPort();
    final StorageViewState state = new StorageViewState();
    final List<UiCommand> commands = new ArrayList<>();
    final FakeConfirmSink confirms = new FakeConfirmSink();
    Function<UiCommand, UiResult> responder;
    final StorageActions actions;
    StorageCatalogView.Snapshot catalogSnapshot;
    StorageWorkspaceView.Snapshot workspaceSnapshot;
    StoragePermissionView.Snapshot permissionSnapshot;
    StoragePolicyView.Snapshot policySnapshot;
    StorageRegionView.Snapshot regionSnapshot;
    StorageLineView.Snapshot lineSnapshot;
    final StorageCatalogView catalogView;
    final StorageWorkspaceView workspaceView;
    final StoragePermissionView permissionView;
    final StoragePolicyView policyView;
    final StorageRegionView regionView;
    final StorageLineView lineView;
    final StoragePage page;
    long tickValue;

    StorageTestFixture() {
        state.attach(port);
        catalogSnapshot = new StorageCatalogView.Snapshot("r1", List.of(
                new StorageCatalogView.Entry("storage:drawer", "drawer", "workspace-alpha",
                        StorageCatalogView.Availability.AVAILABLE, "CONFIRMED", false, ""),
                new StorageCatalogView.Entry("storage:chest", "chest", "warehouse",
                        StorageCatalogView.Availability.UNKNOWN, "OBSERVED", true, ""),
                new StorageCatalogView.Entry("storage:mod", "mod-storage", "warehouse",
                        StorageCatalogView.Availability.MISSING_MOD, "UNKNOWN", false, "rts.ui.storage.catalog.unavailable")
        ), true, "");
        workspaceSnapshot = new StorageWorkspaceView.Snapshot("r1", List.of(
                new StorageWorkspaceView.Workspace("ws-a", "Workspace A", true, false, "ALLOWED"),
                new StorageWorkspaceView.Workspace("ws-b", "Workspace B", true, false, "DENIED"),
                new StorageWorkspaceView.Workspace("ws-hidden", "Hidden", false, true, "UNKNOWN")
        ), "ws-a", true);
        permissionSnapshot = new StoragePermissionView.Snapshot("r1", List.of(
                new StoragePermissionView.Permission("p1", "ws-a", "team", StoragePage.PERM_WORKSPACE_MANAGE,
                        StoragePermissionView.Status.ALLOWED, "policy", false, true, true),
                new StoragePermissionView.Permission("p2", "ws-a", "team", StoragePage.PERM_REGION_MANAGE,
                        StoragePermissionView.Status.ALLOWED, "policy", false, true, false),
                new StoragePermissionView.Permission("p3", "ws-a", "team", StoragePage.PERM_LIST_MANAGE,
                        StoragePermissionView.Status.ALLOWED, "policy", false, true, false),
                new StoragePermissionView.Permission("p4", "ws-a", "team", StoragePage.PERM_PERMISSION_MANAGE,
                        StoragePermissionView.Status.ALLOWED, "policy", false, true, true),
                new StoragePermissionView.Permission("p5", "ws-a", "team", StoragePage.PERM_LINE_MANAGE,
                        StoragePermissionView.Status.ALLOWED, "policy", false, true, false),
                new StoragePermissionView.Permission("p6", "ws-b", "team", StoragePage.PERM_WORKSPACE_MANAGE,
                        StoragePermissionView.Status.DENIED, "policy", false, false, false)
        ), true);
        policySnapshot = new StoragePolicyView.Snapshot("r1", List.of(
                new StoragePolicyView.Rule("allow-list", "item", "minecraft:iron_ingot", StoragePolicyView.Mode.ALLOW, 10, true),
                new StoragePolicyView.Rule("deny-list", "item", "minecraft:diamond", StoragePolicyView.Mode.DENY, 5, true),
                new StoragePolicyView.Rule("passive-list", "fluid", "water", StoragePolicyView.Mode.PASSIVE, 1, false)
        ), true, false);
        regionSnapshot = new StorageRegionView.Snapshot("r1", List.of(
                new StorageRegionView.Region("region-home", StorageRegionView.RuleMode.ALLOW, 20,
                        StorageRegionView.ListMode.WHITELIST, true, List.of("minecraft:iron_ingot"), false),
                new StorageRegionView.Region("region-temple", StorageRegionView.RuleMode.DENY, 99,
                        StorageRegionView.ListMode.NONE, true, List.of(), false),
                new StorageRegionView.Region("region-farm", StorageRegionView.RuleMode.PASSIVE, 1,
                        StorageRegionView.ListMode.NONE, false, List.of(), true)
        ), true, false);
        lineSnapshot = new StorageLineView.Snapshot("r1", List.of(
                new StorageLineView.Line("line-proxy", "Smelter", LineMode.PROXY, true,
                        new StorageLineView.QueueSummary("q1", 3, 1, 10, true, false, false, false),
                        List.of(new StorageLineView.Binding("b1", "line-proxy", "out-endpoint", "chest-ref-a", "OBSERVED", true, false),
                                new StorageLineView.Binding("b2", "line-proxy", "in-endpoint", "chest-ref-b", "STALE", false, true)),
                        false, false),
                new StorageLineView.Line("line-blackbox", "Blackbox", LineMode.BLACK_BOX, false,
                        new StorageLineView.QueueSummary("q2", 0, 0, 0, false, true, false, false),
                        List.of(), false, false),
                new StorageLineView.Line("line-passive", "Passive", LineMode.PASSIVE, false,
                        new StorageLineView.QueueSummary("q3", 0, 0, 0, false, false, true, true),
                        List.of(), false, false)
        ), true, "");
        responder = cmd -> new UiResult(cmd.requestId(), true, "ACCEPTED", "rts.ui.storage.state.pending",
                true, state.revision(), null);
        actions = new StorageActions(cmd -> { commands.add(cmd); return responder.apply(cmd); }, confirms);
        catalogView = new StorageCatalogView(() -> catalogSnapshot);
        workspaceView = new StorageWorkspaceView(() -> workspaceSnapshot);
        permissionView = new StoragePermissionView(() -> permissionSnapshot);
        policyView = new StoragePolicyView(() -> policySnapshot);
        regionView = new StorageRegionView(() -> regionSnapshot);
        lineView = new StorageLineView(() -> lineSnapshot);
        page = new StoragePage(state, actions, catalogView, workspaceView, permissionView, policyView, regionView, lineView,
                () -> tickValue);
    }
    StorageTestFixture refresh() { page.refresh(); return this; }
    void acceptNext() {
        responder = cmd -> new UiResult(cmd.requestId(), true, "ACCEPTED", "rts.ui.storage.state.pending",
                true, state.revision(), null);
    }
    void rejectNext(String code) {
        responder = cmd -> new UiResult(cmd.requestId(), false, code, "rts.ui.storage.permission.denied",
                false, state.revision(), null);
    }
    List<String> renderText(StorageTabs tab, double w, double h) {
        page.selectTab(tab);
        Canvas2D canvas = new Canvas2D(w, h);
        ThemeStyle theme = ThemeStyle.of(new ThemeTokens("storage-test", false, Map.of(), Map.of(), false, false));
        TextMeasurer text = new TextMeasurer() {
            @Override public double width(String value, double scale) { return (value == null ? 0 : value.length()) * 6.0d * scale; }
            @Override public double lineHeight(double scale) { return 10.0d * scale; }
            @Override public double charWidth(int codePoint, double scale) { return 6.0d * scale; }
        };
        page.render(canvas, new CommanderPage.PageFrame(new Rect(0, 0, w, h), theme, text, 1L));
        return canvas.ops().stream().filter(o -> o.kind() == DrawOp.DrawOpKind.TEXT).map(DrawOp::text).toList();
    }
}
