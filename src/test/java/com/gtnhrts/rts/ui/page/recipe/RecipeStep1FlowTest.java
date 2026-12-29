package com.gtnhrts.rts.ui.page.recipe;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeConditions;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.SearchItem;
import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.ui.ThemeTokens;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanFingerprint;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanPreview;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.ui.commander.CommanderPage;
import com.gtnhrts.rts.ui.commander.CommanderShell;
import com.gtnhrts.rts.ui.core.runtime.PendingCommand;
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
import org.lwjgl.input.Keyboard;

/**
 * W6 recipe page integration: the real production constructor ({@code recipe.preview}/
 * {@code recipe.order} + preview read port) reaches the terminal detail controls, reuses the P108
 * confirmation dialog, and never shows acceptance as completion.
 */
final class RecipeStep1FlowTest {
    private static final ItemKey COBBLE = new ItemKey("minecraft:cobblestone", 0, "");
    private static final ItemKey FURNACE = new ItemKey("minecraft:furnace", 0, "");
    private static final String RECIPE_ID = "minecraft:furnace";
    private static final Set<String> SYNC = Set.of("recipe.preview", "recipe.order");
    private static final TextMeasurer TEXT = new TextMeasurer() {
        @Override public double width(String value, double scale) { return (value == null ? 0 : value.length()) * 6.0d * scale; }
        @Override public double lineHeight(double scale) { return 10.0d * scale; }
        @Override public double charWidth(int codePoint, double scale) { return 6.0d * scale; }
    };
    private static final ThemeStyle THEME = ThemeStyle.of(new ThemeTokens("test", true, Map.of(),
            Map.of(ThemeKeys.FONT_SCALE, 1.0d), false, false));
    private static final RecipeBrowser.Pattern PATTERN = pattern();

    private static RecipeBrowser.Pattern pattern() {
        Ingredient cobble = new Ingredient(List.of(COBBLE), List.of(), 8, IngredientUse.CONSUME, 0, 0, 0);
        Recipe recipe = new Recipe(RecipeId.parse(RECIPE_ID), "test", RecipeKind.CRAFTING,
                "crafting.table", List.of(cobble),
                List.of(new OutputSpec(FURNACE, null, 1, 10_000, OutputRole.PRIMARY)),
                new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false),
                null, 0, Set.of());
        return new RecipeBrowser.Pattern(recipe, 3, List.of(0, 1, 2, 3, 4, 5, 6, 7, 8));
    }

    private static UiInputEvent keyDown(int keyCode, char ch) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, keyCode, ch, 0, 0, 0, 0, 0, false, "");
    }

    /** Local neutral projection for the page test (the production mapping lives in forge/ui). */
    private static RecipePreviewView.Preview mapPreview(RecipePlanPreview preview) {
        List<RecipePreviewView.Line> materials = new ArrayList<>();
        for (RecipePlanPreview.MaterialLine line : preview.materials()) {
            int missing = line.shortage() ? Math.max(0, line.required() - line.available()) : 0;
            materials.add(new RecipePreviewView.Line(line.resource().canonical(),
                    RecipePlanPreview.label(line.resource()), line.available(), line.required(), missing));
        }
        List<String> gaps = new ArrayList<>();
        for (var diagnostic : preview.diagnostics()) {
            if (diagnostic.messageKey() != null && !diagnostic.messageKey().isBlank()
                    && !gaps.contains(diagnostic.messageKey())) {
                gaps.add(diagnostic.messageKey());
            }
        }
        return new RecipePreviewView.Preview(preview.planId().value(), preview.recipeId().canonical(),
                Long.toString(preview.revision()), preview.revision(), preview.ready(), preview.canSubmit(),
                materials, List.of(), gaps, preview.messageKey(), preview.stale(), false, preview.code(),
                preview.cause(), preview.quantity(), preview.goalAmount(), preview.shortageCompact());
    }

    /** Fake W4/W5 command bus: validates the same args/token contract as the real handlers. */
    private static final class PlanBus implements CommandBus {
        final List<RtsCommand> calls = new ArrayList<>();
        final List<Map<String, String>> attributes = new ArrayList<>();
        final Map<String, RecipePlanPreview> previews = new LinkedHashMap<>();
        final List<String> orderTokens = new ArrayList<>();
        String previewMode = "ready";
        boolean orderStale;
        int orderCount;

        @Override public CommandResult execute(RtsCommand command) { return execute(command, Map.of()); }

        @Override public CommandResult execute(RtsCommand command, Map<String, String> attrs) {
            calls.add(command);
            attributes.add(Map.copyOf(attrs));
            if ("recipe.preview".equals(command.name())) return preview(command, attrs);
            if ("recipe.order".equals(command.name())) return order(command, attrs);
            return new CommandResult(command.id(), false, "RTS-CORE-013", "rts.core.command.invalid_args", Map.of(), 0L);
        }

        @Override public Optional<CommandResult> lookup(CommandId id) { return Optional.empty(); }

        private CommandResult preview(RtsCommand command, Map<String, String> attrs) {
            // W4 rejects unknown args such as the old planId preview argument.
            if (command.args().containsKey("planId") || !command.args().containsKey("recipeKey")
                    || !"true".equals(attrs.get("dryRun"))) {
                return new CommandResult(command.id(), false, "RTS-CORE-013", "rts.core.command.invalid_args", Map.of(), 0L);
            }
            int quantity = command.args().containsKey("quantity") ? Integer.parseInt(command.args().get("quantity")) : 1;
            String recipeKey = command.args().get("recipeKey");
            if (quantity < 1 || quantity > 64 || !RECIPE_ID.equals(recipeKey)) {
                return new CommandResult(command.id(), false, "RTS-CORE-013", "rts.core.command.invalid_args", Map.of(), 0L);
            }
            String planId = "plan-" + (previews.size() + 1);
            boolean stale = "stale".equals(previewMode);
            boolean shortage = "shortage".equals(previewMode);
            boolean ready = !stale && !shortage;
            String cause = ready ? "ready" : stale ? "stale" : "material_shortage";
            int required = 8 * quantity;
            List<RecipePlanPreview.MaterialLine> materials = List.of(new RecipePlanPreview.MaterialLine(
                    COBBLE, required, shortage ? 1 : 64, shortage, shortage ? "MISSING_RESOURCE" : ""));
            PlanStatus status = ready ? PlanStatus.READY : stale ? PlanStatus.STALE : PlanStatus.NO_SOLUTION;
            String code = ready ? "" : shortage ? "RTS-PLAN-007" : "RTS-PLAN-018";
            String message = ready ? "rts.automation.step1.plan.preview_ready"
                    : shortage ? "rts.automation.step1.plan.preview_not_ready"
                    : "rts.automation.step1.plan.preview_stale";
            RecipePlanPreview preview = new RecipePlanPreview(new PlanId(planId), RecipeId.parse(RECIPE_ID),
                    FURNACE, 1, quantity, quantity, status, ready, ready, stale, cause, code, message,
                    1L, 1L, 1L, 84L, new RecipePlanFingerprint("world:test", 1L, 1L, true, "s", 1L, "c", "st", "sg"),
                    materials, List.of(), "table-1", "storage-1", RecipePlanPreview.compactShortage(materials),
                    previews.size() + 1);
            previews.put(planId, preview);
            Map<String, String> data = new LinkedHashMap<>();
            data.put("planId", planId);
            data.put("recipeKey", RECIPE_ID);
            data.put("quantity", Integer.toString(quantity));
            data.put("goalAmount", Integer.toString(quantity));
            data.put("status", status.name());
            data.put("ready", Boolean.toString(ready));
            data.put("canSubmit", Boolean.toString(ready));
            data.put("stale", Boolean.toString(stale));
            data.put("revision", Long.toString(preview.revision()));
            data.put("shortage", preview.shortageCompact());
            data.put("cause", cause);
            data.put("code", code);
            return new CommandResult(command.id(), true, "", message, data, preview.revision());
        }

        private CommandResult order(RtsCommand command, Map<String, String> attrs) {
            String token = attrs.get("confirmToken");
            if (command.origin() != CommandOrigin.PLAYER_UI || token == null || token.isBlank()
                    || !command.args().containsKey("planId") || !command.args().containsKey("recipeKey")) {
                return new CommandResult(command.id(), false, "RTS-CORE-013", "rts.automation.step1.plan.confirm_required", Map.of(), 0L);
            }
            String planId = command.args().get("planId");
            RecipePlanPreview preview = previews.get(planId);
            Map<String, String> data = new LinkedHashMap<>();
            data.put("planId", planId);
            data.put("recipeKey", RECIPE_ID);
            if (preview == null) {
                data.put("code", "RTS-PLAN-018");
                return new CommandResult(command.id(), false, "RTS-PLAN-018",
                        "rts.automation.step1.plan.preview_missing", data, 0L);
            }
            data.put("quantity", Integer.toString(preview.quantity()));
            data.put("status", preview.status().name());
            data.put("revision", Long.toString(preview.revision()));
            if (orderStale || preview.stale()) {
                previews.put(planId, preview.withStale());
                data.put("stale", "true");
                data.put("staleReason", "stock");
                data.put("code", "RTS-PLAN-018");
                return new CommandResult(command.id(), false, "RTS-PLAN-018",
                        "rts.automation.step1.plan.preview_stale", data, preview.revision());
            }
            if (!preview.ready()) {
                data.put("ready", "false");
                data.put("canSubmit", "false");
                data.put("code", preview.code());
                return new CommandResult(command.id(), false, preview.code(),
                        "rts.automation.step1.plan.preview_not_ready_order", data, preview.revision());
            }
            orderTokens.add(token);
            String taskId = "task-" + (++orderCount);
            data.put("taskId", taskId);
            data.put("orderId", taskId);
            data.put("acceptedPlanId", "accepted-" + planId);
            data.put("idempotent", "false");
            data.put("ready", "true");
            data.put("canSubmit", "false");
            data.put("stale", "false");
            data.put("revision", Long.toString(preview.revision() + 1));
            return new CommandResult(command.id(), true, "", "rts.automation.step1.plan.order_accepted",
                    data, preview.revision() + 1);
        }
    }

    private static final class Fx {
        final List<Object> events = new ArrayList<>();
        final PlanBus bus = new PlanBus();
        final UiRuntime runtime;
        final CommanderShell shell = new CommanderShell();
        final RecipePage page;
        RecipeOrderFlow.TaskStatus taskStatus = new RecipeOrderFlow.TaskStatus("RUNNING", "", "");

        Fx() { this(SYNC); }

        Fx(Set<String> synchronous) {
            runtime = new UiRuntime(UiRuntimeConfig.standard(), new SessionView("world", 0, true,
                    new UUID(0, 1), "fixture", false, 1L), null, events::add);
            HostCommandBridge bridge = new HostCommandBridge(runtime, bus, events::add, synchronous);
            HostServices services = new HostServices(runtime, bridge, THEME, TEXT, events::add);
            shell.attach(services, runtime.state());
            RecipeSearchView.SearchPort search = (q, seq, rev) -> RecipeSearchView.result(
                    RecipeSearchView.SourceStatus.READY,
                    List.of(new SearchItem("minecraft:crafting_table", "item", List.of("Furnace"),
                            "minecraft", "", "", 1)), false, rev, seq);
            RecipeBrowser browser = new RecipeBrowser() {
                @Override public Matches lookup(String key) {
                    return new Matches(Status.AVAILABLE, List.of(PATTERN), false);
                }
                @Override public List<Line> tree(Pattern pattern) { return List.of(new Line(0, "tree-line")); }
                @Override public List<Line> preview(Pattern pattern) { return List.of(new Line(0, "legacy-line")); }
            };
            page = new RecipePage(search, browser,
                    planId -> {
                        RecipePlanPreview preview = bus.previews.get(planId);
                        return preview == null ? null : mapPreview(preview);
                    },
                    taskId -> taskStatus);
            assertTrue(shell.register(page), "production recipe page registers");
            assertTrue(shell.navigation().open(RecipePage.PAGE));
        }

        Canvas2D render() {
            Canvas2D canvas = new Canvas2D();
            page.render(canvas, new CommanderPage.PageFrame(new Rect(0, 0, 624, 300), THEME, TEXT, 1));
            assertTrue(canvas.invalidOps().isEmpty());
            return canvas;
        }

        void selectFurnace() {
            page.searchView().applyDraft("furnace", 0L, page.state());
            assertTrue(page.searchView().submitNow(0L, page.state()));
            clickPrefix(render(), "Furnace");
        }

        void preview() {
            click(render(), "rts.ui.step1.recipe.action.preview");
        }

        void click(Canvas2D canvas, String label) {
            clickPrefix(canvas, label);
        }

        void clickPrefix(Canvas2D canvas, String label) {
            DrawOp op = canvas.ops().stream().filter(o -> o.text().equals(label) || o.text().startsWith(label + " "))
                    .findFirst().orElseThrow(() -> new AssertionError("missing op " + label + " in " + texts(canvas)));
            Rect r = op.rect();
            UiInputEvent event = new UiInputEvent(UiInputKind.MOUSE_DOWN, 0, '\0',
                    (int) (r.x() + r.w() / 2), (int) (r.y() + r.h() / 2), 0, 0, 0, false, "");
            assertTrue(page.input().handle(InputOwner.PAGE, event, null).handled(), label);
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
    void previewReachesReadyAndConfirmationQueuesExactlyOneOrderWithoutClaimingCompletion() {
        Fx fx = new Fx();
        fx.selectFurnace();
        assertTrue(hasPrefix(fx.render(), "rts.ui.step1.recipe.quantity 1"), "quantity defaults to 1");

        fx.preview();
        assertEquals(1, fx.bus.calls.size());
        RtsCommand preview = fx.bus.calls.get(0);
        assertEquals("recipe.preview", preview.name());
        assertEquals("minecraft:furnace", preview.args().get("recipeKey"));
        assertEquals("1", preview.args().get("quantity"));
        assertFalse(preview.args().containsKey("planId"), "planId is returned by preview, never sent");
        assertTrue(preview.args().values().stream().allMatch(v -> v instanceof String));
        assertEquals("true", fx.bus.attributes.get(0).get("dryRun"));
        assertFalse(fx.bus.attributes.get(0).containsKey("confirmToken"));
        assertEquals(CommandOrigin.PLAYER_UI, preview.origin());

        Canvas2D ready = fx.render();
        assertTrue(has(ready, "rts.ui.step1.recipe.status.ready"), texts(ready).toString());
        assertTrue(hasPrefix(ready, "rts.ui.step1.recipe.material minecraft:cobblestone@0 64/8"));
        assertTrue(has(ready, "rts.ui.step1.recipe.action.order"));
        assertTrue(fx.page.orderFlow().canOrder());
        assertEquals("plan-1", fx.page.orderFlow().planId());
        assertEquals("plan-1", fx.page.state().previewPlanId());
        assertFalse(has(ready, "rts.ui.step1.recipe.action.accepted"));

        // First click only opens the P108 confirmation; nothing is sent before Enter.
        fx.click(ready, "rts.ui.step1.recipe.action.order");
        assertEquals(1, fx.bus.calls.size(), "opening the dialog sends no order");
        assertEquals(1, fx.shell.dialogs().openCount());
        String dialog = fx.page.orderFlow().phase() == RecipeOrderFlow.Phase.AWAITING_CONFIRM
                ? fx.page.actions().pendingOrderDialogId() : "";
        assertFalse(dialog.isBlank());
        assertTrue(fx.shell.dialogs().isOpen(dialog));

        // Duplicate click while the dialog is open never opens a second dialog nor submits.
        fx.click(fx.render(), "rts.ui.step1.recipe.action.confirmPending");
        assertEquals(1, fx.shell.dialogs().openCount());
        assertEquals(1, fx.bus.calls.size());

        assertTrue(fx.runtime.onInput(keyDown(28, '\n')).handled(), "Enter confirms through the shell");
        assertTrue(fx.shell.dialogs().isConfirmed(dialog));
        assertEquals(1, fx.bus.calls.size(), "confirmation input alone submits nothing");
        assertTrue(fx.shell.tick(31L));
        assertEquals(2, fx.bus.calls.size());
        RtsCommand order = fx.bus.calls.get(1);
        assertEquals("recipe.order", order.name());
        assertEquals("plan-1", order.args().get("planId"));
        assertEquals("minecraft:furnace", order.args().get("recipeKey"));
        assertEquals("1", order.args().get("quantity"));
        assertEquals(dialog, fx.bus.attributes.get(1).get("confirmToken"));
        assertFalse(fx.bus.attributes.get(1).containsKey("dryRun"));
        assertEquals(CommandOrigin.PLAYER_UI, order.origin());
        assertEquals(List.of(dialog), fx.bus.orderTokens);

        Canvas2D accepted = fx.render();
        assertTrue(hasPrefix(accepted, "rts.ui.step1.recipe.accepted task-1"), texts(accepted).toString());
        assertTrue(has(accepted, "rts.ui.step1.recipe.taskState RUNNING"), "accepted shows the real task state");
        assertFalse(has(accepted, "rts.ui.step1.recipe.taskDone"), "accepted is never shown as completed");
        assertFalse(has(accepted, "rts.ui.step1.recipe.status.ready"));
        assertTrue(has(accepted, "rts.ui.step1.recipe.action.accepted"));
        assertFalse(fx.page.orderFlow().canOrder(), "an accepted preview cannot be ordered twice");

        // Duplicate click on the accepted state never builds a second order.
        fx.click(accepted, "rts.ui.step1.recipe.action.accepted");
        assertTrue(fx.shell.tick(32L));
        assertEquals(2, fx.bus.calls.size(), "duplicate click created no second order");
        assertEquals(0, fx.shell.dialogs().openCount(), "no dialog is open (and no second dialog was opened)");
        assertTrue(hasPrefix(fx.render(), "rts.ui.step1.recipe.notice.alreadyAccepted"));

        // Only the real task state may turn accepted into completed; the UI just reports it.
        fx.taskStatus = new RecipeOrderFlow.TaskStatus("COMPLETED", "", "");
        Canvas2D done = fx.render();
        assertTrue(hasPrefix(done, "rts.ui.step1.recipe.accepted task-1"));
        assertTrue(hasPrefix(done, "rts.ui.step1.recipe.taskDone task-1"));
        assertEquals(2, fx.bus.calls.size());
    }

    @Test
    void quantityInputIsSentToPreviewAndOrderAndInvalidCountsNeverSubmit() {
        Fx fx = new Fx();
        fx.selectFurnace();
        Canvas2D detail = fx.render();
        fx.click(detail, "rts.ui.step1.recipe.quantity 1");
        assertTrue(fx.page.orderFlow().quantityFocused());
        assertTrue(fx.page.input().handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.TEXT, 0, '\0',
                0, 0, 0, 0, 0, false, "3"), null).handled());
        assertTrue(hasPrefix(fx.render(), "rts.ui.step1.recipe.quantity 3|"), "quantity field shows typed count");
        assertTrue(fx.page.input().handle(InputOwner.PAGE, keyDown(Keyboard.KEY_RETURN, '\0'), null).handled());
        assertEquals(1, fx.bus.calls.size(), "Enter in the quantity field runs one preview");
        assertEquals("recipe.preview", fx.bus.calls.get(0).name());
        assertEquals("3", fx.bus.calls.get(0).args().get("quantity"));
        Canvas2D ready = fx.render();
        assertTrue(hasPrefix(ready, "rts.ui.step1.recipe.material minecraft:cobblestone@0 64/24"), "required scales with crafts");
        assertTrue(hasPrefix(ready, "rts.ui.step1.recipe.quantityInfo 3 × 3"));

        fx.click(ready, "rts.ui.step1.recipe.action.order");
        assertTrue(fx.runtime.onInput(keyDown(28, '\n')).handled());
        assertTrue(fx.shell.tick(41L));
        assertEquals(2, fx.bus.calls.size());
        assertEquals("3", fx.bus.calls.get(1).args().get("quantity"));

        // Out-of-range/empty quantity is rejected locally: no preview command, clear notice.
        Fx other = new Fx();
        other.selectFurnace();
        other.click(other.render(), "rts.ui.step1.recipe.quantity 1");
        other.page.input().handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.TEXT, 0, '\0',
                0, 0, 0, 0, 0, false, "0"), null);
        other.page.input().handle(InputOwner.PAGE, keyDown(Keyboard.KEY_RETURN, '\0'), null);
        assertEquals(0, other.bus.calls.size(), "quantity 0 never previews");
        assertTrue(hasPrefix(other.render(), "rts.ui.step1.recipe.notice.quantityInvalid"));

        // Changing the count after READY drops the now-inconsistent preview; ordering stays blocked.
        Fx changed = new Fx();
        changed.selectFurnace();
        changed.preview();
        assertEquals(RecipeOrderFlow.Phase.READY, changed.page.orderFlow().phase());
        changed.click(changed.render(), "+");
        assertEquals("2", changed.page.orderFlow().quantityText());
        assertEquals(RecipeOrderFlow.Phase.IDLE, changed.page.orderFlow().phase());
        assertTrue(changed.page.orderFlow().planId().isBlank());
        assertTrue(hasPrefix(changed.render(), "rts.ui.step1.recipe.notice.quantityChanged"));
        changed.click(changed.render(), "rts.ui.step1.recipe.action.order");
        assertEquals(1, changed.bus.calls.size(), "no order is sent with an invalidated preview");
        assertEquals(0, changed.shell.dialogs().openCount());
    }

    @Test
    void shortageAndStalePreviewsDisableOrderingAndSendNothing() {
        Fx shortFx = new Fx();
        shortFx.bus.previewMode = "shortage";
        shortFx.selectFurnace();
        shortFx.preview();
        assertEquals(1, shortFx.bus.calls.size());
        Canvas2D shortage = shortFx.render();
        assertTrue(has(shortage, "rts.ui.step1.recipe.cause.material_shortage"), texts(shortage).toString());
        assertTrue(hasPrefix(shortage, "rts.ui.step1.recipe.materialShort minecraft:cobblestone@0 1/8"));
        assertFalse(shortFx.page.orderFlow().canOrder());
        assertEquals("rts.ui.step1.recipe.action.order", shortFx.page.orderFlow().orderActionKey());
        shortFx.click(shortage, "rts.ui.step1.recipe.action.order");
        assertEquals(1, shortFx.bus.calls.size(), "not-ready preview sends no order");
        assertEquals(0, shortFx.shell.dialogs().openCount(), "not-ready preview opens no confirmation");

        Fx staleFx = new Fx();
        staleFx.bus.previewMode = "stale";
        staleFx.selectFurnace();
        staleFx.preview();
        Canvas2D stale = staleFx.render();
        assertTrue(has(stale, "rts.ui.step1.recipe.status.stale"), texts(stale).toString());
        assertFalse(staleFx.page.orderFlow().canOrder());
        staleFx.click(stale, "rts.ui.step1.recipe.action.rePreview");
        assertEquals(1, staleFx.bus.calls.size());
        assertEquals(0, staleFx.shell.dialogs().openCount());
    }

    @Test
    void staleOrderRejectionMarksPreviewOutdatedAndBlocksBlindRetry() {
        Fx fx = new Fx();
        fx.selectFurnace();
        fx.preview();
        fx.click(fx.render(), "rts.ui.step1.recipe.action.order");
        String dialog = fx.page.actions().pendingOrderDialogId();
        fx.bus.orderStale = true;
        assertTrue(fx.runtime.onInput(keyDown(28, '\n')).handled());
        assertTrue(fx.shell.tick(51L));
        assertEquals(2, fx.bus.calls.size());
        assertEquals("recipe.order", fx.bus.calls.get(1).name());
        assertEquals(RecipeOrderFlow.Phase.ORDER_STALE, fx.page.orderFlow().phase());
        assertTrue(fx.page.orderFlow().taskId().isBlank(), "a rejected order never carries a task id");

        Canvas2D outdated = fx.render();
        assertTrue(has(outdated, "rts.ui.step1.recipe.status.outdated"), texts(outdated).toString());
        assertTrue(has(outdated, "rts.automation.step1.plan.preview_stale"), "detail carries the W4 stale message");
        assertTrue(has(outdated, "rts.ui.step1.recipe.action.rePreview"));
        assertFalse(fx.page.orderFlow().canOrder());
        assertFalse(hasPrefix(outdated, "rts.ui.step1.recipe.accepted"));

        fx.click(outdated, "rts.ui.step1.recipe.action.rePreview");
        assertTrue(fx.shell.tick(52L));
        assertEquals(2, fx.bus.calls.size(), "outdated preview cannot be ordered blindly");
        assertEquals(0, fx.shell.dialogs().openCount());
        assertEquals(fx.bus.orderCount, 0);

        // A fresh preview after the stock change can be ordered; the task id comes from the bus.
        fx.bus.orderStale = false;
        fx.click(fx.render(), "rts.ui.step1.recipe.action.preview");
        assertEquals(3, fx.bus.calls.size());
        assertTrue(fx.page.orderFlow().canOrder(), "fresh preview after re-check is READY again");
        fx.click(fx.render(), "rts.ui.step1.recipe.action.order");
        assertTrue(fx.runtime.onInput(keyDown(28, '\n')).handled());
        assertTrue(fx.shell.tick(53L));
        assertEquals(4, fx.bus.calls.size());
        assertEquals("task-1", fx.page.orderFlow().taskId());
        assertFalse(fx.page.orderFlow().idempotent());
        assertTrue(hasPrefix(fx.render(), "rts.ui.step1.recipe.accepted task-1"));
    }

    @Test
    void cancelledConfirmationSendsNoOrderAndShowsCancelled() {
        Fx fx = new Fx();
        fx.selectFurnace();
        fx.preview();
        fx.click(fx.render(), "rts.ui.step1.recipe.action.order");
        String dialog = fx.page.actions().pendingOrderDialogId();
        assertTrue(fx.shell.dialogs().isOpen(dialog));
        assertTrue(fx.runtime.onInput(keyDown(1, '\u001b')).handled(), "Esc cancels the modal");
        assertTrue(fx.shell.dialogs().isCancelled(dialog));
        assertTrue(fx.shell.tick(61L), "cancel cleanup reports a change");
        assertEquals(1, fx.bus.calls.size(), "cancelled confirmation never sends an order");
        assertEquals(0, fx.bus.orderCount);
        assertFalse(fx.page.actions().awaitingOrderConfirmation());
        assertEquals(RecipeOrderFlow.Phase.CANCELLED, fx.page.orderFlow().phase());
        Canvas2D cancelled = fx.render();
        assertTrue(has(cancelled, "rts.ui.step1.recipe.status.cancelled"), texts(cancelled).toString());
        assertFalse(hasPrefix(cancelled, "rts.ui.step1.recipe.accepted"));
        assertFalse(fx.shell.tick(62L), "no repeated change after cancellation");
        assertEquals(1, fx.bus.calls.size());
    }

    @Test
    void pendingAndUnknownOutcomesAreDistinctFromSuccessAndSettleWithoutReplay() {
        Fx fx = new Fx();
        fx.selectFurnace();
        fx.preview();
        RecipeOrderFlow flow = fx.page.orderFlow();
        assertEquals(RecipeOrderFlow.Phase.READY, flow.phase());

        // Async acknowledgement: accepted=true+pending=true is only "submitted", never accepted.
        flow.onOrderOutcome(new RecipeActions.Outcome(true, true, false, "req-pending", "",
                new UiResult("req-pending", true, "", "", true, null, Map.of())));
        assertEquals(RecipeOrderFlow.Phase.ORDER_PENDING, flow.phase());
        Canvas2D pending = fx.render();
        assertTrue(has(pending, "rts.ui.step1.recipe.status.orderPending"), texts(pending).toString());
        assertFalse(hasPrefix(pending, "rts.ui.step1.recipe.accepted"));
        assertFalse(flow.canOrder());

        // CommandTracker timeout/incoming terminal result: unknown, not success, no replay.
        UiCommand orderCommand = new UiCommand("req-pending", CommandOrigin.PLAYER_UI, "recipe.order",
                Map.of("planId", "plan-1", "recipeKey", RECIPE_ID), "token", false);
        UiResult unknown = new UiResult("req-pending", false, "RTS-UI-008",
                "rts.ui.runtime.outcomeUnknown", false, null, null);
        PendingCommand tracked = new PendingCommand("req-pending", orderCommand, 10L, 210L, 0L, false, unknown);
        assertTrue(flow.poll(List.of(tracked)), "polling settles our own tracked request");
        assertEquals(RecipeOrderFlow.Phase.ORDER_UNKNOWN, flow.phase());
        Canvas2D unsettled = fx.render();
        assertTrue(has(unsettled, "rts.ui.step1.recipe.status.orderUnknown"), texts(unsettled).toString());
        assertTrue(hasPrefix(unsettled, "rts.ui.step1.recipe.notice.orderUnknown"));
        assertFalse(hasPrefix(unsettled, "rts.ui.step1.recipe.accepted"));
        assertEquals(1, fx.bus.calls.size(), "polling never resubmits the order");

        // Unknown preview outcome is also distinct and keeps ordering disabled.
        flow.applyPreviewResult(new UiResult("req-p", false, "RTS-UI-008",
                "rts.ui.runtime.outcomeUnknown", false, null, null), RECIPE_ID, 1);
        assertEquals(RecipeOrderFlow.Phase.PREVIEW_UNKNOWN, flow.phase());
        assertFalse(flow.canOrder());
        Canvas2D previewUnknown = fx.render();
        assertTrue(has(previewUnknown, "rts.ui.step1.recipe.status.unknown"), texts(previewUnknown).toString());
    }
}
