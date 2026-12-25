package com.gtnhrts.rts.automation.interact.actions;

import static com.gtnhrts.rts.automation.interact.actions.ActionHandlerContractTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.InputOwner;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class AttackActionTest {
    private static Fixture fixture(AtomicReference<AttackAction.EntityState> state) {
        Fixture f = new Fixture();
        f.registry.put(AttackAction.EntityProbe.class, (AttackAction.EntityProbe) (view, id, target, tick) ->
                Optional.ofNullable(state.get()));
        return f;
    }

    private static java.util.LinkedHashMap<String, String> args(Fixture f, int maxSwings) {
        return f.targetArgs("WEST", "entityId", "mob-1", "entityType", "test:zombie",
                "maxSwings", Integer.toString(maxSwings), "swingCooldownTicks", "0");
    }

    @Test
    void oneRealSyntheticLeftSwingAndDamageReadbackConfirmWithoutLootOrAoE() {
        AtomicReference<AttackAction.EntityState> state = new AtomicReference<>(
                new AttackAction.EntityState("mob-1", "test:zombie", false, false, 10.0d, true));
        Fixture f = fixture(state);
        f.input.onSend = e -> state.set(new AttackAction.EntityState("mob-1", "test:zombie", false, false, 7.0d, true));
        InstructionResult done = f.beginTick("automation.attack", f.instruction("automation.attack", args(f, 4)));
        assertEquals(InstructionStatus.COMPLETED, done.status(), String.valueOf(done.code()));
        assertEquals("", done.code());
        assertEquals(1, f.input.events.size());
        assertEquals(InputKind.MOUSE_BUTTON, f.input.events.get(0).kind());
        assertEquals(0, f.input.events.get(0).mouseButton());
        assertEquals(InputOwner.WORLD, f.input.events.get(0).owner());
        assertTrue(f.input.events.get(0).synthetic());
        assertEquals("10.0", done.evidence().get("entity_health_before"));
        assertEquals("7.0", done.evidence().get("entity_health_after"));
        assertEquals("1", done.evidence().get("swings"));
        assertTrue(done.evidence().keySet().stream().noneMatch(k -> k.contains("loot") || k.contains("drop")));
        assertEquals(InstructionStatus.COMPLETED, f.rawHandler("automation.attack").tick(f).status());
        assertEquals(1, f.input.events.size(), "confirmed attack never repeats");
    }

    @Test
    void playersAndTamedEntitiesAreForbiddenWithoutAnyInput() {
        for (AttackAction.EntityState forbidden : new AttackAction.EntityState[]{
                new AttackAction.EntityState("mob-1", "test:zombie", true, false, 20.0d, true),
                new AttackAction.EntityState("mob-1", "test:zombie", false, true, 20.0d, true)}) {
            Fixture f = fixture(new AtomicReference<>(forbidden));
            InstructionResult r = f.beginTick("automation.attack", f.instruction("automation.attack", args(f, 4)));
            assertEquals(InstructionStatus.FAILED, r.status());
            assertEquals(ActionCodes.TARGET_FORBIDDEN, r.code());
            assertEquals("RTS-ACT-011", r.code());
            assertTrue(f.input.events.isEmpty());
        }
    }

    @Test
    void wrongIdentityTypeOrDisappearanceFailsClosedAndNeverFabricatesDamage() {
        Fixture type = fixture(new AtomicReference<>(
                new AttackAction.EntityState("mob-1", "test:pig", false, false, 10.0d, true)));
        InstructionResult mismatch = type.beginTick("automation.attack", type.instruction("automation.attack", args(type, 4)));
        assertEquals(InstructionStatus.FAILED, mismatch.status());
        assertEquals(ActionCodes.TARGET_CHANGED, mismatch.code());
        assertTrue(type.input.events.isEmpty());

        Fixture id = fixture(new AtomicReference<>(
                new AttackAction.EntityState("other", "test:zombie", false, false, 10.0d, true)));
        InstructionResult wrongId = id.beginTick("automation.attack", id.instruction("automation.attack", args(id, 4)));
        assertEquals(InstructionStatus.FAILED, wrongId.status());
        assertEquals(ActionCodes.TARGET_CHANGED, wrongId.code());
        assertTrue(id.input.events.isEmpty());

        AtomicReference<AttackAction.EntityState> vanished = new AtomicReference<>(
                new AttackAction.EntityState("mob-1", "test:zombie", false, false, 10.0d, true));
        Fixture gone = fixture(vanished);
        gone.input.onSend = e -> vanished.set(null);
        InstructionResult disappeared = gone.beginTick("automation.attack", gone.instruction("automation.attack", args(gone, 4)));
        assertEquals(InstructionStatus.FAILED, disappeared.status());
        assertEquals(ActionCodes.INT_NO_STANDING, disappeared.code());
        assertEquals(1, gone.input.events.size(), "one swing occurred then stopped on disappearance");
        InstructionResult after = gone.rawHandler("automation.attack").tick(gone);
        assertEquals(InstructionStatus.FAILED, after.status());
        assertEquals(1, gone.input.events.size(), "gone target is never attacked again");

        Fixture noProbe = new Fixture();
        InstructionResult unsupported = noProbe.beginTick("automation.attack", noProbe.instruction("automation.attack",
                args(noProbe, 2)));
        assertEquals(InstructionStatus.FAILED, unsupported.status());
        assertEquals(ActionCodes.UNSUPPORTED, unsupported.code());
        assertTrue(noProbe.input.events.isEmpty());
    }

    @Test
    void noDamageStopsAtMaxSwingsAndLethalReadbackIsConfirmed() {
        AtomicReference<AttackAction.EntityState> immortal = new AtomicReference<>(
                new AttackAction.EntityState("mob-1", "test:zombie", false, false, 10.0d, true));
        Fixture f = fixture(immortal);
        ActionInstructionHandler h = f.rawHandler("automation.attack");
        assertEquals(InstructionStatus.RUN, h.begin(f, f.instruction("automation.attack", args(f, 2))).status());
        assertEquals(InstructionStatus.RUN, h.tick(f).status());
        InstructionResult capped = h.tick(f);
        assertEquals(InstructionStatus.UNCERTAIN, capped.status());
        assertEquals(ActionCodes.UNCONFIRMED, capped.code());
        assertEquals("2", capped.evidence().get("swings"));
        assertEquals(2, f.input.events.size());
        assertEquals(InstructionStatus.UNCERTAIN, h.tick(f).status());
        assertEquals(2, f.input.events.size(), "never exceeds maxSwings / infinite combo");

        AtomicReference<AttackAction.EntityState> dying = new AtomicReference<>(
                new AttackAction.EntityState("mob-1", "test:zombie", false, false, 1.0d, true));
        Fixture lethal = fixture(dying);
        lethal.input.onSend = e -> dying.set(new AttackAction.EntityState("mob-1", "test:zombie", false, false, 0.0d, false));
        InstructionResult killed = lethal.beginTick("automation.attack", lethal.instruction("automation.attack", args(lethal, 2)));
        assertEquals(InstructionStatus.COMPLETED, killed.status(), String.valueOf(killed.code()));
        assertEquals("0", killed.evidence().get("entity_health_after"));
    }
}
