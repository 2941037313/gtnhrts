package com.gtnhrts.rts.automation.interact.actions;

import static com.gtnhrts.rts.automation.interact.actions.ActionHandlerContractTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionPolicy;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.world.BlockPos;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ProtectionGuardTest {
    @Test
    void placeAndBreakDenyUnknownMissingOrThrowingPolicyFailClosedBeforeAnyInput() {
        for (ProtectionDecision decision : new ProtectionDecision[]{ProtectionDecision.DENY, ProtectionDecision.UNKNOWN}) {
            Fixture place = new Fixture().protection(decision)
                    .heldMain(new HeldToolView("test:block", 2, "", 0, 0, 0, true, false));
            InstructionResult p = place.beginTick("automation.place", place.instruction("automation.place",
                    place.targetArgs("WEST", "itemToken", "test:block")));
            assertEquals(InstructionStatus.FAILED, p.status());
            assertEquals(ActionCodes.PROTECTION_DENIED, p.code());
            assertTrue(place.input.events.isEmpty());
            assertEquals(1, place.protectionCalls);
            assertEquals("PLACE", place.lastProtectionAction);
            assertEquals(7L, place.lastProtectionRevision);

            Fixture brk = new Fixture().protection(decision)
                    .heldMain(new HeldToolView("test:pick", 1, "pickaxe", 3, 30, 100, true, false));
            InstructionResult b = brk.beginTick("automation.break", brk.instruction("automation.break",
                    brk.targetArgs("WEST", "toolClass", "pickaxe", "maxBreakTicks", "3")));
            assertEquals(InstructionStatus.FAILED, b.status());
            assertEquals(ActionCodes.PROTECTION_DENIED, b.code());
            assertTrue(brk.input.events.isEmpty());
            assertEquals("BREAK", brk.lastProtectionAction);
        }
        Fixture missing = new Fixture().heldMain(new HeldToolView("test:block", 2, "", 0, 0, 0, true, false));
        InstructionResult noPolicy = missing.beginTick("automation.place", missing.instruction("automation.place",
                missing.targetArgs("WEST", "itemToken", "test:block")));
        assertEquals(InstructionStatus.FAILED, noPolicy.status());
        assertEquals(ActionCodes.PROTECTION_DENIED, noPolicy.code());
        assertTrue(noPolicy.evidence().values().stream().anyMatch(v -> v.contains("policy-missing")));
        assertTrue(missing.input.events.isEmpty());

        Fixture thrown = new Fixture().heldMain(new HeldToolView("test:block", 2, "", 0, 0, 0, true, false));
        thrown.registry.put(ProtectionPolicy.class, (ProtectionPolicy) (pos, action, revision) -> {
            throw new IllegalStateException("secret-policy-error");
        });
        InstructionResult failed = thrown.beginTick("automation.place", thrown.instruction("automation.place",
                thrown.targetArgs("WEST", "itemToken", "test:block")));
        assertEquals(InstructionStatus.FAILED, failed.status());
        assertEquals(ActionCodes.PROTECTION_DENIED, failed.code());
        assertFalse(failed.toString().contains("secret-policy-error"));
        assertTrue(thrown.input.events.isEmpty());
    }

    @Test
    void optionalUseAndConfigurePolicyIsCheckedWhenRegisteredButAbsentDoesNotAuthorizeBreak() {
        Fixture optionalAbsent = new Fixture();
        optionalAbsent.input.onSend = e -> {
            optionalAbsent.blocks.put(TARGET, Fixture.block(TARGET, "test:machine_on", true, false, true, true, Set.of()));
            optionalAbsent.refresh();
        };
        InstructionResult allowed = optionalAbsent.beginTick("automation.use", optionalAbsent.instruction(
                "automation.use", optionalAbsent.targetArgs("WEST")));
        assertEquals(InstructionStatus.COMPLETED, allowed.status(), String.valueOf(allowed.code()));
        assertEquals(0, optionalAbsent.protectionCalls, "absent optional policy is recorded as no assertion");

        Fixture deniedUse = new Fixture().protection(ProtectionDecision.DENY);
        InstructionResult denied = deniedUse.beginTick("automation.use", deniedUse.instruction("automation.use",
                deniedUse.targetArgs("WEST")));
        assertEquals(InstructionStatus.FAILED, denied.status());
        assertEquals(ActionCodes.PROTECTION_DENIED, denied.code());
        assertTrue(deniedUse.input.events.isEmpty());
        assertEquals(1, deniedUse.protectionCalls);
        assertTrue(deniedUse.lastProtectionAction.equals("CONFIGURE"));
    }

    @Test
    void allowedPolicyDoesNotReplaceToolTargetCooldownAndGuardCheckEachBreakTick() {
        Fixture f = new Fixture().protection(ProtectionDecision.ALLOW)
                .heldMain(new HeldToolView("test:pick", 1, "pickaxe", 3, 30, 100, true, false));
        ActionInstructionHandler h = f.rawHandler("automation.break");
        assertEquals(InstructionStatus.RUN, h.begin(f, f.instruction("automation.break",
                f.targetArgs("WEST", "toolClass", "pickaxe", "maxBreakTicks", "2"))).status());
        assertEquals(InstructionStatus.RUN, h.tick(f).status());
        assertEquals(1, f.protectionCalls);
        assertEquals(InstructionStatus.UNCERTAIN, h.tick(f).status());
        assertEquals(2, f.protectionCalls, "every side-effect tick rechecks current policy/revision");
        assertEquals(2, f.input.events.size());
        assertEquals("BREAK", f.lastProtectionAction);
    }
}
