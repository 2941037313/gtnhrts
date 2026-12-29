package com.gtnhrts.rts.step1.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandContext;
import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.automation.plan.PlanRequestFactory;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanCommands;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanFingerprint;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanPreview;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanPreviewStore;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanService;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanSession;
import com.gtnhrts.rts.core.command.CommandRegistryImpl;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** Registration, single-publication facade and bounded-store contracts for W4/W7 wiring. */
final class RecipePlanRegistrationTest {

    private static CommandResult invoke(CommandHandler handler, RecipePlanSession session,
            String name, Map<String, String> args, Map<String, String> attributes) {
        CommandId id = CommandId.of(UUID.randomUUID());
        return handler.handle(new CommandContext(id, CommandOrigin.PLAYER_UI, "ui", 100L, attributes),
                new RtsCommand(id, name, args, CommandOrigin.PLAYER_UI, "ui"));
    }

    private interface CommandHandler {
        CommandResult handle(CommandContext context, RtsCommand command);
    }

    @Test
    void commandsRegisterOnceUnderModuleOwnerAndResolveTheCurrentSessionPerCall() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        AtomicReference<RecipePlanSession> current = new AtomicReference<>();
        RecipePlanCommands commands = new RecipePlanCommands(current::get);
        CommandRegistryImpl registry = new CommandRegistryImpl(event -> { });
        ModuleId owner = new ModuleId("automation");
        assertEquals(2, commands.register(registry, owner));
        assertEquals(0, commands.register(registry, owner), "first registration wins; never duplicate");
        assertEquals(2, registry.names().size());
        assertTrue(registry.names().containsAll(List.of("recipe.preview", "recipe.order")));
        assertEquals(owner, registry.find("recipe.preview").orElseThrow().owner());
        assertEquals(owner, registry.find("recipe.order").orElseThrow().owner());
        com.gtnhrts.rts.core.command.CommandHandler previewHandler =
                registry.find("recipe.preview").orElseThrow().handler();
        com.gtnhrts.rts.core.command.CommandHandler orderHandler =
                registry.find("recipe.order").orElseThrow().handler();

        // No world/session yet: both commands fail closed as not ready.
        CommandId noSessionId = CommandId.of(UUID.randomUUID());
        CommandResult noSessionPreview = previewHandler.handle(new CommandContext(noSessionId,
                        CommandOrigin.PLAYER_UI, "ui", 100L, Map.of("dryRun", "true")),
                new RtsCommand(noSessionId, "recipe.preview",
                        Map.of("recipeKey", h.furnaceId.canonical()), CommandOrigin.PLAYER_UI, "ui"));
        assertFalse(noSessionPreview.accepted());
        assertEquals("RTS-CMD-002", noSessionPreview.code());
        assertEquals("rts.automation.step1.plan.no_session", noSessionPreview.messageKey());

        // Binding the session at call time makes the same registered handler work.
        current.set(h.session());
        CommandId previewId = CommandId.of(UUID.randomUUID());
        CommandResult preview = previewHandler.handle(new CommandContext(previewId,
                        CommandOrigin.PLAYER_UI, "ui", 100L, Map.of("dryRun", "true")),
                new RtsCommand(previewId, "recipe.preview",
                        Map.of("recipeKey", h.furnaceId.canonical()), CommandOrigin.PLAYER_UI, "ui"));
        assertTrue(preview.accepted(), preview.code() + " " + preview.messageKey());
        assertEquals("READY", preview.data().get("status"));

        // Unbinding the session again (world exit) rejects orders for the old plan id.
        current.set(null);
        CommandId orderId = CommandId.of(UUID.randomUUID());
        CommandResult order = orderHandler.handle(new CommandContext(orderId, CommandOrigin.PLAYER_UI,
                        "ui", 100L, Map.of("confirmToken", "token-1")),
                new RtsCommand(orderId, "recipe.order", Map.of("planId",
                        preview.data().get("planId"), "recipeKey", h.furnaceId.canonical()),
                        CommandOrigin.PLAYER_UI, "ui"));
        assertFalse(order.accepted());
        assertEquals("RTS-CMD-002", order.code());
        assertEquals(0, h.intake.acceptCalls.get());
    }

    @Test
    void planServiceFacadeDelegatesToCurrentSessionAndFailsClosedWithoutOne() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        AtomicReference<RecipePlanSession> current = new AtomicReference<>();
        RecipePlanService service = new RecipePlanService(current::get);
        PlanRequest request = new PlanRequestFactory().create(new PlanId("facade-request-1"),
                new Goal(PlanFixtures.FURNACE, 1),
                h.session().snapshotSource().capture(h.furnaceId, 1).orElseThrow().snapshot());

        Plan unavailable = service.preview(request);
        assertEquals(PlanStatus.STALE, unavailable.status());
        assertTrue(unavailable.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-PLAN-018")));
        assertTrue(unavailable.stages().isEmpty());
        assertEquals(PlanStatus.STALE, service.status(unavailable.id()));
        Plan unavailableSubmit = service.submit(request, unavailable.id());
        assertEquals(PlanStatus.STALE, unavailableSubmit.status());
        service.cancel(unavailable.id());
        assertTrue(service.preview(request).stages().isEmpty());

        current.set(h.session());
        Plan preview = service.preview(request);
        assertEquals(PlanStatus.READY, preview.status());
        assertEquals(PlanStatus.READY, service.status(preview.id()));
        Plan submitted = service.submit(request, preview.id());
        assertEquals(PlanStatus.READY, submitted.status(), submitted.diagnostics().toString());
        assertNotEquals(preview.id(), submitted.id());
        assertEquals(preview.id(), submitted.previewOf());
        assertEquals(PlanStatus.READY, service.status(submitted.id()));
        service.cancel(submitted.id());
        assertEquals(PlanStatus.CANCELLED, service.status(submitted.id()));

        // A closed session is treated exactly like no session.
        h.session().close();
        Plan afterClose = service.preview(request);
        assertEquals(PlanStatus.STALE, afterClose.status());
        assertEquals(PlanStatus.STALE, service.status(submitted.id()));
    }

    @Test
    void previewStoreIsBoundedAndClearsOnWorldExit() {
        RecipePlanPreviewStore store = new RecipePlanPreviewStore(2, 2);
        store.put(preview("p1"));
        store.put(preview("p2"));
        store.put(preview("p3"));
        assertEquals(2, store.previewCount());
        assertTrue(store.find(new PlanId("p1")).isEmpty(), "oldest preview evicted");
        assertTrue(store.find(new PlanId("p2")).isPresent());
        assertTrue(store.find(new PlanId("p3")).isPresent());
        for (int i = 0; i < 4; i++) {
            store.recordOrder(new RecipePlanPreviewStore.OrderReceipt(new PlanId("p" + i),
                    com.gtnhrts.rts.api.recipe.RecipeId.parse("test:r"), 1, "task-" + i,
                    new PlanId("accepted-" + i), "PLAYER_UI", 100L, 7L));
        }
        assertEquals(2, store.receiptCount());
        assertTrue(store.receipt(new PlanId("p0")).isEmpty());
        assertTrue(store.receipt(new PlanId("p3")).isPresent());
        store.clear();
        assertEquals(0, store.previewCount());
        assertEquals(0, store.receiptCount());
        assertThrows(IllegalArgumentException.class, () -> new RecipePlanPreviewStore(0, 1));
    }

    private static RecipePlanPreview preview(String planId) {
        RecipePlanFingerprint fingerprint = new RecipePlanFingerprint("world:test", 1L, 7L, true,
                "stock", 1L, "catalog", "stations", "storage");
        return new RecipePlanPreview(new PlanId(planId),
                com.gtnhrts.rts.api.recipe.RecipeId.parse("vanilla:crafting/shaped/3x3/0123456789abcdef"),
                PlanFixtures.FURNACE, 1, 1, 1, PlanStatus.READY, true, true, false,
                "ready", "", "rts.automation.step1.plan.preview_ready", 1L, 7L, 1L, 100L,
                fingerprint, List.of(), List.of(), "", "", "none", 7L);
    }
}
