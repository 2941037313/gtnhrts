package com.gtnhrts.rts.ui.page.build;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.ui.ThemeTokens;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.ui.commander.CommanderShell;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.core.runtime.UiRuntimeConfig;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.host.HostCommandBridge;
import com.gtnhrts.rts.ui.host.HostSceneBuilder;
import com.gtnhrts.rts.ui.host.HostServices;
import com.gtnhrts.rts.ui.kit.canvas.DrawList;
import com.gtnhrts.rts.ui.kit.canvas.DrawOp;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.lwjgl.input.Keyboard;

/** P112 blueprint/read-only UI/commands/draft tests; no real world, P079 implementation or render host. */
final class BlueprintLibraryTest {
    static final TextMeasurer TEXT = new TextMeasurer() {
        @Override public double width(String s, double scale) { return (s == null ? 0 : s.length()) * 6.0d * scale; }
        @Override public double lineHeight(double scale) { return 10.0d * scale; }
        @Override public double charWidth(int cp, double scale) { return 6.0d * scale; }
    };
    static String sceneText(DrawList frame) {
        StringBuilder b = new StringBuilder();
        for (DrawOp op : frame.ops()) if (!op.text().isEmpty()) b.append(op.text()).append('\n');
        return b.toString();
    }
    static BlueprintLibraryView.Entry bp(String id, String tag) {
        return new BlueprintLibraryView.Entry(id, "rts.ui.build.blueprint.capture", 3, 4, 5, 2, 3,
                "rts.ui.build.plan.repair", true, Set.of(tag));
    }
    static ProjectionView.Projection projection(String id, String state, boolean stale) {
        return new ProjectionView.Projection(id, "bp-1", "rts.ui.build.tab.projection", state, stale, 1L,
                List.of(new ProjectionView.Material("material:gear", 4, 2, 2, true)), List.of("reason:test"),
                List.of("placement-1"));
    }
    static WiringView.Routing routing(String id, boolean dryRun) {
        return new WiringView.Routing(id, "plan-1", "route-1", "rts.ui.build.tab.wire", dryRun, false, 1L,
                List.of(new WiringView.WireStep("rts.ui.build.wire.corner", true, false, false, false, 3L),
                        new WiringView.WireStep("rts.ui.build.wire.reuse", false, true, false, false, 1L)), 4L);
    }
    static BuildPlanView.Plan plan(String id, String kind, boolean confirmed, boolean linked) {
        return new BuildPlanView.Plan(id, "bp-1", kind, "rts.ui.build.plan.phase", "phase:collect", confirmed, 1L,
                List.of("phase:collect", "phase:build"), List.of("dep-1"),
                List.of(new ProjectionView.Material("material:gear", 2, 1, 1, true)), List.of("missing-child"),
                linked);
    }
    static BuildPage.BuildData sampleData() {
        return new BuildPage.BuildData(List.of(bp("bp-1", "base"), bp("bp-2", "decoration")),
                List.of(projection("proj-1", ProjectionView.PLACEABLE, false),
                        projection("proj-2", ProjectionView.MISSING_MATERIAL, true)),
                List.of(routing("wire-1", true), routing("wire-2", false)),
                List.of(plan("plan-1", "BUILD", false, false), plan("plan-2", "DEMOLISH", false, true),
                        plan("plan-3", "REPAIR", true, true)),
                MmGuideView.Guide.absent());
    }
    static final class FakeBus implements CommandBus {
        int calls;
        boolean accepted = true;
        RtsCommand last;
        Map<String, String> lastAttrs = Map.of();
        @Override public CommandResult execute(RtsCommand c) { return execute(c, Map.of()); }
        @Override public CommandResult execute(RtsCommand c, Map<String, String> attrs) {
            calls++; last = c; lastAttrs = Map.copyOf(attrs);
            return new CommandResult(c.id(), accepted, accepted ? "RTS-UI-002" : "RTS-UI-008",
                    accepted ? "" : "rts.ui.build.state.outcomeUnknown", Map.of("k", "v"), 1L);
        }
        @Override public Optional<CommandResult> lookup(CommandId id) { return Optional.empty(); }
    }
    static final class Fx {
        final List<Object> events = new ArrayList<>();
        final FakeBus bus = new FakeBus();
        final UiRuntime runtime;
        final ThemeStyle theme;
        final HostServices services;
        final HostCommandBridge bridge;
        final CommanderShell shell = new CommanderShell();
        final BuildPage page;
        Fx(BuildPage.BuildSource source) { this(source, null); }
        Fx(BuildPage.BuildSource source, String seededDraft) { this(source, seededDraft, true); }
        Fx(BuildPage.BuildSource source, String seededDraft, boolean commands) {
            runtime = new UiRuntime(UiRuntimeConfig.standard(), new SessionView("world", 0, true, new UUID(0, 1),
                    "fixture", false, 1L), null, events::add);
            theme = ThemeStyle.of(new ThemeTokens("test", true, Map.of(), Map.of(ThemeKeys.FONT_SCALE, 1.0d),
                    false, false));
            bridge = new HostCommandBridge(runtime, bus, events::add);
            services = new HostServices(runtime, bridge, theme, TEXT, events::add);
            if (seededDraft != null) runtime.editDraft(BuildPage.PAGE, BuildPage.DRAFT_FIELD, seededDraft, 0L);
            shell.attach(services, runtime.state());
            page = new BuildPage(source, commands);
            assertTrue(shell.register(page));
            assertTrue(shell.navigation().open(BuildPage.PAGE));
        }
        DrawList scene(double w, double h) {
            return shell.buildScene(new HostSceneBuilder.RenderFrame(Viewport.of(w, h, 1, 1), theme, TEXT,
                    runtime.revisionNumber()));
        }
        UiResult complete(UiResult pending, boolean ok, String code, String messageKey) {
            bridge.acceptResult(new UiResult(pending.requestId(), ok, code, messageKey, false, null, Map.of()));
            bridge.tick(1L);
            page.actions().refresh();
            return pending;
        }
        UiInputReply click(String id) {
            for (var region : page.hitRegions()) if (region.id().equals(id)) {
                return page.input().handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.MOUSE_DOWN, 0, '\0',
                        (int) region.bounds().x(), (int) region.bounds().y(), 0, 0, 0, false, ""), null);
            }
            return null;
        }
    }

    @Test
    void identitySixInPageTabsLayoutsAndEmptyDraftStateAreHeadless() {
        Fx f = new Fx(BuildPage.EMPTY_SOURCE);
        assertEquals(new PageId("build"), f.page.page());
        assertEquals("rts.ui.build.title", f.page.titleKey());
        assertEquals(0, f.page.order());
        String text = sceneText(f.scene(1280, 720));
        assertTrue(text.contains("rts.ui.build.title"));
        assertTrue(text.contains("rts.ui.build.tab.blueprint") && text.contains("rts.ui.build.tab.projection")
                && text.contains("rts.ui.build.tab.wire") && text.contains("rts.ui.build.tab.build"));
        assertTrue(text.contains("rts.ui.build.blueprint.empty"));
        assertTrue(f.page.lastLayout().wide());
        assertEquals(6, f.page.hitRegions().stream().filter(r -> r.id().startsWith("build:tab:")).count());
        assertTrue(text.contains("rts.ui.build.tab.demolition") && text.contains("rts.ui.build.tab.navigation"));
        f.scene(900, 600);
        assertTrue(f.page.lastLayout().medium() && !f.page.lastLayout().wide());
        f.scene(640, 480);
        assertTrue(f.page.lastLayout().narrow());
        assertFalse(f.scene(480, 270).isEmpty());
        assertTrue(f.page.lastLayout().primary().w() <= 480.0d && f.page.lastLayout().primary().x() >= 0.0d);
        BuildViewState state = new BuildViewState();
        state.setTab(BuildTabs.WIRING); state.selectBlueprint("bp-2"); state.setScroll(3);
        state.setWireStepIndex(2); state.setMmStepIndex(4); state.setMaterialExpanded(true);
        assertEquals(state.serialize(), BuildViewState.restore(state.serialize()).serialize());
        assertEquals(2, BuildViewState.restore(state.serialize()).wireStepIndex());
        assertEquals(4, BuildViewState.restore(state.serialize()).mmStepIndex(),
                "MM guide step index is persisted separately from the wiring step index");
        BuildViewState corrupted = BuildViewState.restore("unknown=1\nbad");
        assertTrue(corrupted.corrupted());
        assertEquals(BuildTabs.BLUEPRINTS, corrupted.tab());
        Fx corrupt = new Fx(BuildPage.EMPTY_SOURCE, "unknown=1\nbad");
        assertTrue(corrupt.page.stateReadOnly());
        assertTrue(sceneText(corrupt.scene(640, 480)).contains("rts.ui.build.state.outcomeUnknown"));
    }

    @Test
    void libraryOnlyHostShowsActualSizesAndToolsButDoesNotExposeWorldCommands() {
        Fx f = new Fx(BlueprintLibraryTest::sampleData, null, false);
        assertTrue(sceneText(f.scene(480, 270)).contains("3 × 4 × 5"));
        assertTrue(f.click("build:blueprint-row:bp-2").handled());
        String detail = sceneText(f.scene(480, 270));
        assertTrue(detail.contains("decoration") && detail.contains("rts.ui.build.tool.delete"));
        assertTrue(f.page.hitRegions().stream().noneMatch(r -> r.id().startsWith("build:blueprint-action:")));
        f.page.activate("build:blueprint-action:delete:bp-2");
        assertTrue(f.page.lastConfirmationId().isEmpty());
        assertTrue(f.click("build:back").handled());
        for (String tab : List.of("projection", "demolition", "navigation", "wire", "build")) {
            f.scene(480, 270);
            assertTrue(f.click("build:tab:" + tab).handled());
            assertTrue(sceneText(f.scene(480, 270)).contains("rts.ui.build.tool."));
            assertTrue(f.page.hitRegions().stream().allMatch(r -> r.id().startsWith("build:tab:")));
        }
        assertEquals(0, f.bus.calls);
    }

    @Test
    void blueprintCaptureSelectDeleteOnlySubmitWhitelistedPlayerUiCommandsAndNeedConfirmation() {
        Fx f = new Fx(BlueprintLibraryTest::sampleData);
        BuildActions actions = f.page.actions();
        assertNotNull(actions.blueprintSelect("bp-1"));
        assertEquals(1, f.bus.calls);
        assertEquals("build.blueprint", f.bus.last.name());
        assertEquals(CommandOrigin.PLAYER_UI, f.bus.last.origin());
        assertEquals(Map.of("action", "select", "blueprintId", "bp-1"), f.bus.last.args());
        assertFalse(f.bus.lastAttrs.containsKey("dryRun") || f.bus.lastAttrs.containsKey("confirmToken"));
        assertEquals(1, actions.pendingCount());
        String request = actions.pendingRequestId("build.blueprint:select:bp-1");
        assertNotNull(request);
        actions.blueprintSelect("bp-1");
        assertEquals(1, f.bus.calls, "pending action key is never resubmitted");
        assertEquals("RTS-UI-003", actions.failureCode());
        assertEquals("rts.ui.build.state.pending", actions.failureMessageKey());
        f.complete(new UiResult(request, true, "", "", true, null, Map.of()), true, "", "");
        assertEquals(0, actions.pendingCount());
        assertEquals(request, actions.lastAcceptedRequestId(), "ok=true is accepted only, not business success");
        assertNotNull(actions.blueprintCapture("selection-ref-1"));
        assertEquals(Map.of("action", "capture", "selectionRef", "selection-ref-1"), f.bus.last.args());
        assertFalse(actions.allowedArgs("build.blueprint", Map.of("action", "capture", "selectionRef", "x",
                "x", "coord")));
        assertFalse(actions.allowedArgs("build.plan", Map.of("action", "create", "blueprintId", "bp-1",
                "kind", "BUILD", "placementRef", "p", "nbt", "x")));
        assertFalse(actions.allowedArgs("build.wire", Map.of("action", "apply", "wirePlanId", "w",
                "routeKey", "r", "planId", "p", "coords", "0,0,0")));

        int before = f.bus.calls;
        String dialog = actions.requestBlueprintDelete("bp-1");
        assertNotNull(dialog);
        assertEquals(before, f.bus.calls, "delete request sends nothing before confirmation");
        assertTrue(actions.hasPendingConfirmation("build.blueprint:delete:bp-1"));
        assertNull(actions.confirm("unknown-dialog"));
        assertEquals("RTS-UI-003", actions.failureCode());
        assertEquals(before, f.bus.calls);
        String current = dialog;
        assertNull(actions.confirm(current), "unconfirmed dialog never submits");
        assertTrue(f.shell.dialogs().confirm(current));
        UiResult submitted = actions.confirm(current);
        assertNotNull(submitted);
        assertEquals(before + 1, f.bus.calls);
        assertEquals("build.blueprint", f.bus.last.name());
        assertEquals(Map.of("action", "delete", "blueprintId", "bp-1"), f.bus.last.args());
        assertEquals(current, f.bus.lastAttrs.get("confirmToken"));
        assertNull(actions.confirm(current), "confirmation token is consumed once");
        assertEquals(before + 1, f.bus.calls);
    }

    @Test
    void draftSurvivesReattachSelectionScrollAndKeyboardAreLocalOnly() {
        Fx f = new Fx(BlueprintLibraryTest::sampleData);
        f.scene(1280, 720);
        assertTrue(f.click("build:blueprint-row:bp-2").handled());
        assertEquals("bp-2", f.page.viewState().selectedBlueprintId());
        f.scene(640, 480);
        assertTrue(f.click("build:blueprint-row:bp-1").handled());
        assertTrue(f.page.viewState().detailLayer(), "narrow row opens local detail layer");
        // Narrow single-column layout shows the detail layer instead of the list; its buttons are hit-testable.
        f.scene(640, 480);
        assertTrue(f.page.hitRegions().stream().noneMatch(r -> r.id().startsWith("build:blueprint-row:")));
        assertTrue(f.page.hitRegions().stream().anyMatch(r -> r.id().startsWith("build:blueprint-action:")));
        // UiInputEvent(kind, keyCode, ch, mouseX, mouseY, button, wheel, modifiers, composing, text):
        // Esc is keyCode 1 (same key code in P104/P108/P109); the previous fixture put 1 in the button slot.
        UiInputReply closed = f.page.input().handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.KEY_DOWN, Keyboard.KEY_ESCAPE, '\0',
                0, 0, 0, 0, 0, false, ""), null);
        assertTrue(closed.handled());
        assertFalse(f.page.viewState().detailLayer());
        f.scene(640, 480);
        assertTrue(f.page.hitRegions().stream().anyMatch(r -> r.id().startsWith("build:blueprint-row:")));
        assertFalse(f.page.closeDetail());
        String serialized = f.page.viewState().serialize();
        assertFalse(serialized.contains("confirmToken") || serialized.contains("coordinate")
                || serialized.contains("inventory"));
        String draft = f.runtime.drafts().find(BuildPage.PAGE, BuildPage.DRAFT_FIELD).orElseThrow().content();
        assertEquals(serialized, draft);
        assertTrue(f.page.input().handle(InputOwner.NEI, new UiInputEvent(UiInputKind.KEY_DOWN, Keyboard.KEY_ESCAPE, '\0', 0, 0,
                0, 0, 0, false, ""), null).handled() == false, "NEI own input is not captured");
        int before = f.bus.calls;
        UiInputReply scrolled = f.page.input().handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.WHEEL, 0, '\0',
                0, 0, 0, 2, 0, false, ""), null);
        assertTrue(scrolled.handled());
        assertEquals(before, f.bus.calls, "local scroll never submits commands");
    }

    @Test
    void realLwjglNavigationPageAndEnterKeysDriveLocalSelectionAndDetail() {
        Fx f = new Fx(BlueprintLibraryTest::sampleData);
        f.scene(1280, 720);
        var input = f.page.input();
        int before = f.bus.calls;
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_DOWN), null).handled());
        assertEquals("bp-2", f.page.viewState().selectedBlueprintId());
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_UP), null).handled());
        assertEquals("bp-1", f.page.viewState().selectedBlueprintId());
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_NEXT), null).handled());
        assertEquals(1, f.page.viewState().scroll(), "KEY_NEXT pages forward");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_PRIOR), null).handled());
        assertEquals(0, f.page.viewState().scroll(), "KEY_PRIOR pages back");
        f.scene(640, 480);
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_RETURN), null).handled());
        assertTrue(f.page.viewState().detailLayer(), "KEY_RETURN opens the narrow detail layer");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_ESCAPE), null).handled());
        assertFalse(f.page.viewState().detailLayer(), "KEY_ESCAPE closes the narrow detail layer");
        assertTrue(input.handle(InputOwner.PAGE, key(Keyboard.KEY_SPACE), null).handled());
        assertTrue(f.page.viewState().detailLayer(), "KEY_SPACE also opens the selected narrow detail");
        assertEquals(before, f.bus.calls, "local navigation keys never submit commands");
    }

    private static UiInputEvent key(int code) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, code, '\0', 0, 0, 0, 0, 0, false, "");
    }
}
