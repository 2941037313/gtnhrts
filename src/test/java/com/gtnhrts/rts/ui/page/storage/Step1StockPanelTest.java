package com.gtnhrts.rts.ui.page.storage;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.ui.ThemeTokens;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.ui.commander.CommanderPage;
import com.gtnhrts.rts.ui.commander.CommanderShell;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.core.runtime.UiRuntimeConfig;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.host.HostCommandBridge;
import com.gtnhrts.rts.ui.host.HostServices;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.canvas.DrawOp;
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

/**
 * W6 storage panel: real catalog/confirmed-count projection, check/fetch/deposit commands,
 * pending/accepted/failed/unknown/completed states, duplicate-click guarding and unknown != 0.
 */
final class Step1StockPanelTest {
    private static final ItemKey COBBLE = new ItemKey("minecraft:cobblestone", 0, "");
    private static final ItemKey PLANKS = new ItemKey("minecraft:planks", 0, "");
    private static final String STORAGE_ID = "v1/scope/CHEST/0/10/64/20";
    private static final Set<String> SYNC = Set.of("step1.storage.check", "step1.storage.fetch", "step1.storage.deposit");
    private static final TextMeasurer TEXT = new TextMeasurer() {
        @Override public double width(String value, double scale) { return (value == null ? 0 : value.length()) * 6.0d * scale; }
        @Override public double lineHeight(double scale) { return 10.0d * scale; }
        @Override public double charWidth(int codePoint, double scale) { return 6.0d * scale; }
    };
    private static final ThemeStyle THEME = ThemeStyle.of(new ThemeTokens("test", true, Map.of(),
            Map.of(ThemeKeys.FONT_SCALE, 1.0d), false, false));

    private static Step1StockPanel.StockLine line(ItemKey key, String label, int count) {
        return new Step1StockPanel.StockLine(key.canonical(), label, count);
    }

    private static Step1StockPanel.Snapshot unknownSnapshot() {
        return new Step1StockPanel.Snapshot(false, "RTS-INT-003", 1L, 0L, 0L, List.of("RTS-WORLD-002"),
                List.of(new Step1StockPanel.StorageRow(STORAGE_ID, "vanilla.chest", "minecraft:chest",
                        "chest @ 10,64,20", true, false, List.of(), "")),
                List.of(), List.of(), List.of());
    }

    private static Step1StockPanel.Snapshot knownSnapshot(int cobbleInStorage, int cobbleInPlayer) {
        Step1StockPanel.StockLine stored = line(COBBLE, "minecraft:cobblestone@0", cobbleInStorage);
        Step1StockPanel.StockLine planks = line(PLANKS, "minecraft:planks@0", 2);
        List<Step1StockPanel.StockLine> player = new ArrayList<>();
        if (cobbleInPlayer > 0) player.add(line(COBBLE, "minecraft:cobblestone@0", cobbleInPlayer));
        player.add(planks);
        List<Step1StockPanel.StockLine> storage = cobbleInStorage > 0 ? List.of(stored) : List.of();
        List<Step1StockPanel.StockLine> confirmed = new ArrayList<>();
        if (cobbleInStorage > 0 || cobbleInPlayer > 0)
            confirmed.add(line(COBBLE, "minecraft:cobblestone@0", cobbleInPlayer + cobbleInStorage));
        confirmed.add(planks);
        return new Step1StockPanel.Snapshot(true, "", 2L, 10L, 5L, List.of(),
                List.of(new Step1StockPanel.StorageRow(STORAGE_ID, "vanilla.chest", "minecraft:chest",
                        "chest @ 10,64,20", true, true, storage, "")),
                player, storage, confirmed);
    }

    private static final class FakeBus implements CommandBus {
        final List<RtsCommand> calls = new ArrayList<>();
        final List<Map<String, String>> attributes = new ArrayList<>();
        String mode = "accept";
        String taskId = "task-default";
        String taskKind = "step1.inventory_check";
        boolean throwNow;

        @Override public CommandResult execute(RtsCommand command) { return execute(command, Map.of()); }

        @Override public CommandResult execute(RtsCommand command, Map<String, String> attrs) {
            calls.add(command);
            attributes.add(Map.copyOf(attrs));
            if (throwNow) throw new IllegalStateException("transport lost");
            if ("reject".equals(mode)) {
                Map<String, String> data = new LinkedHashMap<>();
                data.put("code", "RTS-RES-003");
                data.put("storage", STORAGE_ID);
                return new CommandResult(command.id(), false, "RTS-RES-003",
                        "rts.step1.storage.command.unknownStorage", data, 0L);
            }
            if ("unknown".equals(mode)) {
                return new CommandResult(command.id(), false, "RTS-UI-008",
                        "rts.ui.runtime.outcomeUnknown", Map.of(), 0L);
            }
            Map<String, String> data = new LinkedHashMap<>();
            data.put("taskId", taskId);
            data.put("kind", taskKind);
            if (command.args().containsKey("direction")) data.put("direction", command.args().get("direction"));
            return new CommandResult(command.id(), true, "", "rts.core.command.ok", data, 7L);
        }

        @Override public Optional<CommandResult> lookup(CommandId id) { return Optional.empty(); }
    }

    private static final class FakeSource implements Step1StockPanel.Source {
        Step1StockPanel.Snapshot snapshot;
        final Map<String, Step1StockPanel.TaskInfo> tasks = new LinkedHashMap<>();

        @Override public Step1StockPanel.Snapshot read() { return snapshot; }
        @Override public Step1StockPanel.TaskInfo task(String taskId) { return tasks.get(taskId); }
    }

    private static final class Fx {
        final List<Object> events = new ArrayList<>();
        final FakeBus bus = new FakeBus();
        final FakeSource source = new FakeSource();
        final UiRuntime runtime;
        final CommanderShell shell = new CommanderShell();
        final StoragePage page;

        Fx(Step1StockPanel.Snapshot initial) {
            source.snapshot = initial;
            runtime = new UiRuntime(UiRuntimeConfig.standard(), new SessionView("world", 0, true,
                    new UUID(0, 1), "fixture", false, 1L), null, events::add);
            HostCommandBridge bridge = new HostCommandBridge(runtime, bus, events::add, SYNC);
            HostServices services = new HostServices(runtime, bridge, THEME, TEXT, events::add);
            shell.attach(services, runtime.state());
            StorageCatalogView catalog = new StorageCatalogView(() -> new StorageCatalogView.Snapshot(
                    "r1", List.of(), true, ""));
            page = new StoragePage(catalog, new Step1StockPanel(source));
            assertTrue(shell.register(page), "storage page with stock panel registers");
            assertTrue(shell.navigation().open(StoragePage.PAGE));
        }

        Canvas2D render() {
            Canvas2D canvas = new Canvas2D();
            page.render(canvas, new CommanderPage.PageFrame(new Rect(0, 0, 640, 300), THEME, TEXT, 1));
            assertTrue(canvas.invalidOps().isEmpty());
            return canvas;
        }

        void click(Canvas2D canvas, String label) {
            DrawOp op = canvas.ops().stream().filter(o -> o.text().equals(label) || o.text().startsWith(label + " "))
                    .findFirst().orElseThrow(() -> new AssertionError("missing op " + label + " in " + texts(canvas)));
            Rect r = op.rect();
            UiInputEvent event = new UiInputEvent(UiInputKind.MOUSE_DOWN, 0, '\0',
                    (int) (r.x() + r.w() / 2), (int) (r.y() + r.h() / 2), 0, 0, 0, false, "");
            assertTrue(page.input().handle(InputOwner.PAGE, event, null).handled(), label);
        }

        void type(String text) {
            assertTrue(page.input().handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.TEXT, 0, '\0',
                    0, 0, 0, 0, 0, false, text), null).handled());
        }
    }

    private static List<String> texts(Canvas2D canvas) {
        return canvas.ops().stream().map(DrawOp::text).filter(t -> !t.isEmpty()).toList();
    }

    private static boolean has(Canvas2D canvas, String exact) {
        return texts(canvas).stream().anyMatch(t -> t.equals(exact));
    }

    private static boolean hasPrefix(Canvas2D canvas, String prefix) {
        return texts(canvas).stream().anyMatch(t -> t.equals(prefix) || t.startsWith(prefix + " "));
    }

    @Test
    void unknownStockIsNeverZeroAndCheckIsAcceptedAsATaskNotCompletion() {
        Fx fx = new Fx(unknownSnapshot());
        Canvas2D initial = fx.render();
        assertTrue(has(initial, "rts.ui.step1.stock.status.unknown RTS-INT-003"), texts(initial).toString());
        assertTrue(hasPrefix(initial, "rts.ui.step1.stock.storage chest @ 10,64,20"));
        assertTrue(has(initial, "rts.ui.step1.stock.row.unchecked"));
        assertTrue(has(initial, "rts.ui.step1.stock.items.unknown"));
        assertTrue(has(initial, "rts.ui.step1.stock.worldCodes RTS-WORLD-002"));
        assertTrue(has(initial, "rts.ui.step1.stock.action.check"));
        assertFalse(texts(initial).contains("0"), "unknown counts are never rendered as 0");

        fx.bus.taskId = "task-check-1";
        fx.bus.taskKind = "step1.inventory_check";
        fx.source.tasks.put("task-check-1", new Step1StockPanel.TaskInfo("task-check-1",
                "step1.inventory_check", "RUNNING", "", ""));
        fx.click(initial, "rts.ui.step1.stock.action.check");
        assertEquals(1, fx.bus.calls.size());
        RtsCommand check = fx.bus.calls.get(0);
        assertEquals("step1.storage.check", check.name());
        assertTrue(check.args().isEmpty(), "check takes no arguments");
        assertEquals(CommandOrigin.PLAYER_UI, check.origin());
        assertFalse(fx.bus.attributes.get(0).containsKey("dryRun"));
        assertFalse(fx.bus.attributes.get(0).containsKey("confirmToken"));

        Canvas2D accepted = fx.render();
        assertTrue(has(accepted, "rts.ui.step1.stock.feedback.accepted task-check-1 [RUNNING]"),
                texts(accepted).toString());
        assertTrue(hasPrefix(accepted, "rts.ui.step1.stock.footer.task task-check-1"));
        assertFalse(has(accepted, "rts.ui.step1.stock.feedback.completed task-check-1"), "accepted is not completed");
        // Duplicate click while the check task is non-terminal never creates a second task.
        fx.click(accepted, "rts.ui.step1.stock.action.check");
        assertEquals(1, fx.bus.calls.size(), "duplicate check click is guarded while the task runs");
        assertTrue(hasPrefix(fx.render(), "rts.ui.step1.stock.notice.busy"));

        // Task completes and the real snapshot is re-read: counts become visible as confirmed data.
        fx.source.snapshot = knownSnapshot(64, 8);
        fx.source.tasks.put("task-check-1", new Step1StockPanel.TaskInfo("task-check-1",
                "step1.inventory_check", "COMPLETED", "", ""));
        assertTrue(fx.shell.tick(20L));
        Canvas2D checked = fx.render();
        assertTrue(has(checked, "rts.ui.step1.stock.status.known 2"), texts(checked).toString());
        assertTrue(hasPrefix(checked, "rts.ui.step1.stock.row.checked minecraft:cobblestone@0×64"));
        assertTrue(hasPrefix(checked, "rts.ui.step1.stock.item minecraft:cobblestone@0 8/64"));
        assertTrue(hasPrefix(checked, "rts.ui.step1.stock.item minecraft:planks@0 2/0"));
        assertTrue(has(checked, "rts.ui.step1.stock.feedback.completed task-check-1"));
        assertFalse(has(checked, "rts.ui.step1.stock.items.unknown"));
    }

    @Test
    void fetchAndDepositEmitTheW3ArgsAndGuardAgainstDuplicateClicks() {
        Fx fx = new Fx(knownSnapshot(64, 8));
        Canvas2D ready = fx.render();
        assertTrue(has(ready, "rts.ui.step1.stock.status.known 2"));
        // No storage/item selected: fetch/deposit are not actionable and never emit a command.
        fx.click(ready, "rts.ui.step1.stock.action.fetch");
        fx.click(ready, "rts.ui.step1.stock.action.deposit");
        assertEquals(0, fx.bus.calls.size());
        Canvas2D notice = fx.render();
        assertTrue(hasPrefix(notice, "rts.ui.step1.stock.notice.fetchUnavailable")
                        || hasPrefix(notice, "rts.ui.step1.stock.notice.depositUnavailable"),
                texts(notice).toString());

        // Select the storage and the cobblestone item (8 in player, 64 in storage).
        fx.click(notice, "rts.ui.step1.stock.storage chest @ 10,64,20");
        fx.click(fx.render(), "rts.ui.step1.stock.item minecraft:cobblestone@0 8/64");
        Canvas2D selected = fx.render();

        // Count 7 through the input field; clicking Fetch blurs/commits the count first.
        fx.click(selected, "rts.ui.step1.stock.count 1");
        fx.type("7");
        assertTrue(hasPrefix(fx.render(), "rts.ui.step1.stock.count 7|"));

        fx.bus.taskId = "task-fetch-1";
        fx.bus.taskKind = "step1.storage_transfer";
        fx.source.tasks.put("task-fetch-1", new Step1StockPanel.TaskInfo("task-fetch-1",
                "step1.storage_transfer", "RUNNING", "", ""));
        fx.click(fx.render(), "rts.ui.step1.stock.action.fetch");
        assertEquals(1, fx.bus.calls.size());
        RtsCommand fetch = fx.bus.calls.get(0);
        assertEquals("step1.storage.fetch", fetch.name());
        assertEquals(STORAGE_ID, fetch.args().get("storage"));
        assertEquals(COBBLE.canonical(), fetch.args().get("item"), "item is the exact canonical ResourceKey");
        assertEquals("7", fetch.args().get("count"));
        assertEquals(CommandOrigin.PLAYER_UI, fetch.origin());
        Canvas2D running = fx.render();
        assertTrue(has(running, "rts.ui.step1.stock.feedback.accepted task-fetch-1 [RUNNING]"),
                texts(running).toString());
        assertFalse(has(running, "rts.ui.step1.stock.feedback.completed task-fetch-1"));
        // Duplicate fetch while the transfer task runs never emits a second command.
        fx.click(running, "rts.ui.step1.stock.action.fetch");
        assertEquals(1, fx.bus.calls.size());

        // Transfer completes; the snapshot reflects box 57 / player 15 and the state says completed.
        fx.source.snapshot = knownSnapshot(57, 15);
        fx.source.tasks.put("task-fetch-1", new Step1StockPanel.TaskInfo("task-fetch-1",
                "step1.storage_transfer", "COMPLETED", "", ""));
        assertTrue(fx.shell.tick(30L));
        Canvas2D done = fx.render();
        assertTrue(has(done, "rts.ui.step1.stock.feedback.completed task-fetch-1"), texts(done).toString());
        assertTrue(hasPrefix(done, "rts.ui.step1.stock.row.checked minecraft:cobblestone@0×57"));
        assertTrue(hasPrefix(done, "rts.ui.step1.stock.item minecraft:cobblestone@0 15/57"));

        // Deposit uses the same real item/count and the reverse command.
        fx.bus.taskId = "task-deposit-1";
        fx.source.tasks.put("task-deposit-1", new Step1StockPanel.TaskInfo("task-deposit-1",
                "step1.storage_transfer", "RUNNING", "", ""));
        fx.click(fx.render(), "rts.ui.step1.stock.count 7");
        fx.type("3");
        fx.click(fx.render(), "rts.ui.step1.stock.action.deposit");
        assertEquals(2, fx.bus.calls.size());
        RtsCommand deposit = fx.bus.calls.get(1);
        assertEquals("step1.storage.deposit", deposit.name());
        assertEquals(STORAGE_ID, deposit.args().get("storage"));
        assertEquals(COBBLE.canonical(), deposit.args().get("item"));
        assertEquals("3", deposit.args().get("count"));
    }

    @Test
    void actionAvailabilityFollowsReachabilityAndWhereTheItemActuallyExists() {
        Fx fx = new Fx(knownSnapshot(64, 8));
        fx.render();
        // Cobblestone is only in the player, planks only in the box: only deposit is allowed for cobble.
        Step1StockPanel.Snapshot mixed = new Step1StockPanel.Snapshot(true, "", 3L, 11L, 5L, List.of(),
                List.of(new Step1StockPanel.StorageRow(STORAGE_ID, "vanilla.chest", "minecraft:chest",
                        "chest @ 10,64,20", true, true,
                        List.of(line(PLANKS, "minecraft:planks@0", 2)), "")),
                List.of(line(COBBLE, "minecraft:cobblestone@0", 15), line(PLANKS, "minecraft:planks@0", 2)),
                List.of(line(PLANKS, "minecraft:planks@0", 2)),
                List.of(line(COBBLE, "minecraft:cobblestone@0", 15), line(PLANKS, "minecraft:planks@0", 2)));
        fx.source.snapshot = mixed;
        assertTrue(fx.shell.tick(1L));
        Canvas2D canvas = fx.render();
        fx.click(canvas, "rts.ui.step1.stock.storage chest @ 10,64,20");
        fx.click(fx.render(), "rts.ui.step1.stock.item minecraft:cobblestone@0 15/0");
        Canvas2D selected = fx.render();
        assertTrue(fx.page.stockPanel().canDeposit());
        assertFalse(fx.page.stockPanel().canFetch(), "cobblestone is not in storage");
        fx.click(selected, "rts.ui.step1.stock.action.fetch");
        assertEquals(0, fx.bus.calls.size(), "fetch is not emitted when the item is absent from storage");
        fx.click(fx.render(), "rts.ui.step1.stock.action.deposit");
        assertEquals(1, fx.bus.calls.size());
        assertEquals("step1.storage.deposit", fx.bus.calls.get(0).name());
        assertEquals(CommandOrigin.PLAYER_UI, fx.bus.calls.get(0).origin());

        // Unreachable storage disables both transfer actions.
        Fx blocked = new Fx(new Step1StockPanel.Snapshot(true, "", 2L, 10L, 5L, List.of(),
                List.of(new Step1StockPanel.StorageRow(STORAGE_ID, "vanilla.chest", "minecraft:chest",
                        "chest @ 10,64,20", false, false, List.of(), "RTS-WORLD-003")),
                List.of(line(COBBLE, "minecraft:cobblestone@0", 8)), List.of(), List.of(line(COBBLE, "minecraft:cobblestone@0", 8))));
        Canvas2D blockedCanvas = blocked.render();
        assertTrue(has(blockedCanvas, "rts.ui.step1.stock.row.unreachable"), texts(blockedCanvas).toString());
        blocked.click(blockedCanvas, "rts.ui.step1.stock.storage chest @ 10,64,20");
        blocked.click(blocked.render(), "rts.ui.step1.stock.item minecraft:cobblestone@0 8/0");
        assertFalse(blocked.page.stockPanel().canFetch());
        assertFalse(blocked.page.stockPanel().canDeposit());
        blocked.click(blocked.render(), "rts.ui.step1.stock.action.deposit");
        assertEquals(0, blocked.bus.calls.size());
    }

    @Test
    void rejectedFailedUnknownAndFalseCompletionAreDistinct() {
        Fx fx = new Fx(knownSnapshot(64, 8));
        Canvas2D ready = fx.render();
        fx.bus.mode = "reject";
        fx.click(ready, "rts.ui.step1.stock.action.check");
        assertEquals(1, fx.bus.calls.size());
        Canvas2D rejected = fx.render();
        assertTrue(has(rejected, "rts.step1.storage.command.unknownStorage  RTS-RES-003"),
                texts(rejected).toString());
        assertFalse(hasPrefix(rejected, "rts.ui.step1.stock.feedback.accepted"));
        assertFalse(hasPrefix(rejected, "rts.ui.step1.stock.footer.task"));

        // Unknown outcome (transport/timeout) is explicit and never shown as success.
        Fx other = new Fx(knownSnapshot(64, 8));
        Canvas2D otherReady = other.render();
        other.bus.mode = "unknown";
        other.click(otherReady, "rts.ui.step1.stock.action.check");
        Canvas2D unknown = other.render();
        assertTrue(hasPrefix(unknown, "rts.ui.step1.stock.feedback.unknown"), texts(unknown).toString());
        assertTrue(has(unknown, "rts.ui.step1.stock.feedback.unknown.hint"));
        assertFalse(hasPrefix(unknown, "rts.ui.step1.stock.feedback.accepted"));
        assertFalse(hasPrefix(unknown, "rts.ui.step1.stock.feedback.completed"));

        // Transport exception -> bridge rejection -> unknown, never accepted.
        Fx thrown = new Fx(knownSnapshot(64, 8));
        Canvas2D thrownReady = thrown.render();
        thrown.bus.throwNow = true;
        thrown.click(thrownReady, "rts.ui.step1.stock.action.check");
        Canvas2D transport = thrown.render();
        assertTrue(hasPrefix(transport, "rts.ui.step1.stock.feedback.unknown"), texts(transport).toString());
        assertTrue(has(transport, "rts.ui.step1.stock.feedback.unknown.hint"));
        assertFalse(hasPrefix(transport, "rts.ui.step1.stock.feedback.accepted"));

        // Accepted task that fails later: task failure code/reason come from TaskService, not a fake success.
        Fx failing = new Fx(knownSnapshot(64, 8));
        Canvas2D failingReady = failing.render();
        failing.click(failingReady, "rts.ui.step1.stock.action.check");
        // The accepted task (bus default id task-default) later fails; state and reason come from TaskService.
        failing.source.tasks.put("task-default", new Step1StockPanel.TaskInfo("task-default",
                "step1.inventory_check", "FAILED", "RTS-RES-003", "rts.step1.storage.reason.unknownStorage"));
        assertTrue(failing.shell.tick(40L));
        Canvas2D failed = failing.render();
        assertTrue(has(failed, "rts.ui.step1.stock.feedback.taskFailed task-default [FAILED] RTS-RES-003"),
                texts(failed).toString());
        assertTrue(has(failed, "rts.step1.storage.reason.unknownStorage"));
        assertFalse(hasPrefix(failed, "rts.ui.step1.stock.feedback.completed"));
        assertFalse(hasPrefix(failed, "rts.ui.step1.stock.feedback.accepted"));
    }
}
