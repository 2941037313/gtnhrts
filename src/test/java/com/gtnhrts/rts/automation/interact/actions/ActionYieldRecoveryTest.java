package com.gtnhrts.rts.automation.interact.actions;

import static com.gtnhrts.rts.automation.interact.actions.ActionHandlerContractTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.interact.CloseReason;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ActionYieldRecoveryTest {
    @Test
    void playerPauseOwnershipOrEmergencyBeforeAnyEffectCancelsNonSentInput() {
        Fixture f = new Fixture();
        ActionInstructionHandler h = f.rawHandler("automation.use");
        Instruction ins = f.instruction("automation.use", f.targetArgs("WEST"));
        assertEquals(InstructionStatus.RUN, h.begin(f, ins).status());
        f.control.requestPlayerOwnership(com.gtnhrts.rts.api.nav.PlayerControl.Reason.MANUAL_INPUT, 2L);
        InstructionResult yielded = h.tick(f);
        assertEquals(InstructionStatus.CANCELLED, yielded.status(), String.valueOf(yielded.code()));
        assertEquals(ActionCodes.INT_CANCELLED, yielded.code());
        assertEquals("control-not-auto", yielded.evidence().get("yielded"));
        assertTrue(f.input.events.isEmpty());
        InstructionResult again = h.tick(f);
        assertEquals(InstructionStatus.CANCELLED, again.status());
        assertTrue(f.input.events.isEmpty(), "no automatic resume or late click after ownership change");
        assertEquals(com.gtnhrts.rts.api.nav.ControlOwner.PLAYER, f.control.owner());

        Fixture stop = new Fixture();
        ActionInstructionHandler sh = stop.rawHandler("automation.use");
        assertEquals(InstructionStatus.RUN, sh.begin(stop, stop.instruction("automation.use",
                stop.targetArgs("WEST"))).status());
        stop.control.requestEmergencyStop(2L);
        InstructionResult stopped = sh.tick(stop);
        assertEquals(InstructionStatus.CANCELLED, stopped.status());
        assertEquals(ActionCodes.INT_CANCELLED, stopped.code());
        assertTrue(stop.input.events.isEmpty());

        Fixture cancelled = new Fixture();
        cancelled.cancel = true;
        InstructionResult already = cancelled.beginTick("automation.use", cancelled.instruction("automation.use",
                cancelled.targetArgs("WEST")));
        assertEquals(InstructionStatus.CANCELLED, already.status());
        assertTrue(cancelled.input.events.isEmpty());
    }

    @Test
    void nonWorldInputOwnerMidBreakStopsSyntheticInputAndPendingBecomesUncertain011() {
        Fixture f = new Fixture().protection(ProtectionDecision.ALLOW)
                .heldMain(new HeldToolView("test:pick", 1, "pickaxe", 3, 30, 100, true, false));
        ActionInstructionHandler h = f.rawHandler("automation.break");
        Instruction ins = f.instruction("automation.break", f.targetArgs("WEST", "toolClass", "pickaxe",
                "maxBreakTicks", "3"));
        assertEquals(InstructionStatus.RUN, h.begin(f, ins).status());
        assertEquals(InstructionStatus.RUN, h.tick(f).status());
        assertEquals(1, f.input.events.size());
        assertEquals(0, f.input.releases.size());
        f.routeOwner = InputOwner.IME_COMPOSING;
        InstructionResult yielded = h.tick(f);
        assertEquals(InstructionStatus.UNCERTAIN, yielded.status(), String.valueOf(yielded.code()));
        assertEquals(ActionCodes.INT_YIELDED, yielded.code());
        assertEquals("input-owner-not-world", yielded.evidence().get("yielded"));
        assertEquals(1, f.input.events.size(), "yield tick emits no more movement/attack input");
        assertTrue(f.input.releases.contains("yield"));
        assertEquals(InstructionStatus.UNCERTAIN, h.tick(f).status());
        assertEquals(1, f.input.events.size(), "yielded pending action never retries");
        assertEquals(InputOwner.IME_COMPOSING, f.routeOwner);

        Fixture paused = new Fixture().protection(ProtectionDecision.ALLOW)
                .heldMain(new HeldToolView("test:pick", 1, "pickaxe", 3, 30, 100, true, false));
        ActionInstructionHandler ph = paused.rawHandler("automation.break");
        assertEquals(InstructionStatus.RUN, ph.begin(paused, paused.instruction("automation.break",
                paused.targetArgs("WEST", "toolClass", "pickaxe", "maxBreakTicks", "3"))).status());
        assertEquals(InstructionStatus.RUN, ph.tick(paused).status());
        paused.control.requestPause(com.gtnhrts.rts.api.nav.PlayerControl.Reason.USER_PAUSE, 2L);
        InstructionResult pause = ph.tick(paused);
        assertEquals(InstructionStatus.UNCERTAIN, pause.status());
        assertEquals(ActionCodes.INT_YIELDED, pause.code());
        assertEquals(1, paused.input.events.size());
        assertTrue(paused.input.releases.contains("yield"));
        assertEquals(com.gtnhrts.rts.api.nav.ControlOwner.PAUSED, paused.control.owner());
    }

    @Test
    void cancelAfterSwingOrConfigurePendingNeverClaimsCancelledWithoutUncertainReadback() {
        Fixture f = new Fixture().protection(ProtectionDecision.ALLOW)
                .heldMain(new HeldToolView("test:pick", 1, "pickaxe", 3, 30, 100, true, false));
        ActionInstructionHandler h = f.rawHandler("automation.break");
        assertEquals(InstructionStatus.RUN, h.begin(f, f.instruction("automation.break",
                f.targetArgs("WEST", "toolClass", "pickaxe", "maxBreakTicks", "3"))).status());
        assertEquals(InstructionStatus.RUN, h.tick(f).status());
        f.cancel = true;
        InstructionResult pending = h.tick(f);
        assertEquals(InstructionStatus.UNCERTAIN, pending.status(), String.valueOf(pending.code()));
        assertEquals(ActionCodes.INT_CANCELLED, pending.code());
        assertEquals("unconfirmed", pending.evidence().get("pending"));
        assertEquals(1, f.input.events.size());
        assertTrue(f.input.releases.contains("cancel"));
        assertEquals(InstructionStatus.UNCERTAIN, h.tick(f).status());
        assertEquals(1, f.input.events.size());

        Fixture cfg = new Fixture().withConfigureArgs(null, "QUICK_MOVE", "test:wand", 1);
        cfg.interaction.register();
        ActionInstructionHandler ch = cfg.rawHandler("automation.configure");
        Instruction ins = cfg.instruction("automation.configure", cfg.cfgArgs);
        assertEquals(InstructionStatus.RUN, ch.begin(cfg, ins).status());
        assertEquals(InstructionStatus.RUN, ch.tick(cfg).status());
        cfg.control.requestPause(com.gtnhrts.rts.api.nav.PlayerControl.Reason.USER_PAUSE, 2L);
        InstructionResult yield = ch.tick(cfg);
        assertEquals(InstructionStatus.UNCERTAIN, yield.status(), String.valueOf(yield.code()));
        assertEquals(ActionCodes.INT_YIELDED, yield.code());
        assertEquals(0, cfg.interaction.clickCalls);
        assertEquals(1, cfg.interaction.abortCalls);
        assertEquals(1, cfg.interaction.closeCalls);
        assertEquals(List.of(CloseReason.YIELD), cfg.interaction.closes);
        assertTrue(cfg.input.events.isEmpty());
        assertEquals(InstructionStatus.UNCERTAIN, ch.tick(cfg).status());
        assertEquals(0, cfg.interaction.clickCalls);
        assertEquals(1, cfg.interaction.openCalls);
    }

    @Test
    void reconcileIsReadOnlyAndCanConfirmBrokenTargetOrReportChangedStillPresent() {
        Fixture air = new Fixture();
        air.blocks.put(TARGET, Fixture.block(TARGET, "minecraft:air", true, true, false, false, Set.of("rts:air")));
        air.refresh();
        ActionInstructionHandler h = air.rawHandler("automation.break");
        Instruction ins = air.instruction("automation.break", air.targetArgs("WEST", "toolClass", "pickaxe",
                "maxBreakTicks", "2", "expectedBlockId", "test:machine"));
        InstructionResult completed = h.reconcile(air, ins);
        assertEquals(InstructionStatus.COMPLETED, completed.status(), String.valueOf(completed.code()));
        assertEquals("broken-readback", completed.evidence().get("reconcile"));
        assertEquals("forbidden", completed.evidence().get("replay"));
        assertTrue(air.input.events.isEmpty());
        assertEquals(0, air.protectionCalls);
        assertEquals(0, air.interaction.openCalls);
        assertEquals(0, air.interaction.clickCalls);

        Fixture replaced = new Fixture();
        replaced.blocks.put(TARGET, Fixture.block(TARGET, "test:stone", true, false, true, false, Set.of()));
        replaced.refresh();
        InstructionResult failed = h.reconcile(replaced, ins);
        assertEquals(InstructionStatus.FAILED, failed.status());
        assertEquals(ActionCodes.TARGET_CHANGED, failed.code());
        assertTrue(replaced.input.events.isEmpty());

        Fixture same = new Fixture();
        InstructionResult uncertain = h.reconcile(same, ins);
        assertEquals(InstructionStatus.UNCERTAIN, uncertain.status());
        assertEquals(ActionCodes.UNCONFIRMED, uncertain.code());
        assertTrue(same.input.events.isEmpty(), "reconcile never re-sends old break input");
        assertEquals(0, same.protectionCalls);
        assertEquals(0, same.interaction.clickCalls);
        assertEquals(InstructionStatus.UNCERTAIN, h.reconcile(same, ins).status());
        assertTrue(same.input.events.isEmpty());
    }
}
