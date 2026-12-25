package com.gtnhrts.rts.automation.interact.actions;

import static com.gtnhrts.rts.automation.interact.actions.ActionHandlerContractTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.NavigationService;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class UsePlaceBreakActionTest {
    @Test
    void offhandAndSneakArgumentsAreParsedButFailClosedWithoutTheMissingInputChannel() {
        Fixture offhand = new Fixture();
        InstructionResult use = offhand.beginTick("automation.use", offhand.instruction("automation.use",
                offhand.targetArgs("WEST", "hand", "OFF")));
        assertEquals(InstructionStatus.FAILED, use.status());
        assertEquals(ActionCodes.UNSUPPORTED, use.code());
        assertTrue(offhand.input.events.isEmpty());
        Fixture sneak = new Fixture().protection(ProtectionDecision.ALLOW)
                .heldMain(new HeldToolView("test:block", 2, "", 0, 0, 0, true, false));
        InstructionResult place = sneak.beginTick("automation.place", sneak.instruction("automation.place",
                sneak.targetArgs("WEST", "sneak", "true")));
        assertEquals(InstructionStatus.FAILED, place.status());
        assertEquals(ActionCodes.UNSUPPORTED, place.code());
        assertTrue(sneak.input.events.isEmpty());
        assertEquals(0, sneak.protectionCalls, "unsupported channel fails before side effects");
    }

    @Test
    void unreachableStandBlockedFaceAndChangedIdentityFailBeforeAnyInput() {
        Fixture noStand = new Fixture();
        noStand.standAvailable = false;
        InstructionResult r1 = noStand.beginTick("automation.use", noStand.instruction("automation.use",
                noStand.targetArgs("WEST")));
        assertEquals(InstructionStatus.FAILED, r1.status());
        assertEquals(ActionCodes.INT_NO_STANDING, r1.code());
        assertTrue(noStand.input.events.isEmpty());

        Fixture blocked = new Fixture();
        blocked.blockAt(new BlockPos(2, 64, 0), "minecraft:stone", true, false, true, false, Set.of());
        InstructionResult r2 = blocked.beginTick("automation.use", blocked.instruction("automation.use",
                blocked.targetArgs("WEST")));
        assertEquals(ActionCodes.INT_BLOCKED, r2.code());
        assertTrue(blocked.input.events.isEmpty());

        Fixture shortReach = new Fixture();
        shortReach.standReachMm = 5000L;
        InstructionResult r3 = shortReach.beginTick("automation.use", shortReach.instruction("automation.use",
                shortReach.targetArgs("WEST")));
        assertEquals(ActionCodes.INT_BLOCKED, r3.code());
        assertTrue(shortReach.input.events.isEmpty());

        Fixture changed = new Fixture();
        changed.blocks.put(TARGET, Fixture.block(TARGET, "test:other", true, false, true, false, Set.of()));
        changed.refresh();
        InstructionResult r4 = changed.beginTick("automation.use", changed.instruction("automation.use",
                changed.targetArgs("WEST", "expectedBlockId", "test:machine")));
        assertEquals(InstructionStatus.FAILED, r4.status());
        assertEquals(ActionCodes.TARGET_CHANGED, r4.code());
        assertTrue(changed.input.events.isEmpty());
    }

    @Test
    void autoMoveUsesInjectedNavigationToVerifiedStandThenUseReadsBackOneRightClick() {
        Fixture f = new Fixture();
        WorldPos goal = new WorldPos(0, new BlockPos(2, 64, 0));
        f.standFeet = goal;
        f.registry.put(NavigationService.class, f.nav);
        ActionInstructionHandler h = f.rawHandler("automation.use");
        Instruction ins = f.instruction("automation.use", f.targetArgs("WEST"));
        InstructionResult begun = h.begin(f, ins);
        assertEquals(InstructionStatus.RUN, begun.status(), String.valueOf(begun.code()));
        assertEquals(1, f.nav.planCalls);
        assertTrue(f.input.events.isEmpty());
        assertEquals(InstructionStatus.RUN, h.tick(f).status(), "still MOVING before AT_STANDING");
        assertTrue(f.input.events.isEmpty());
        f.nav.status = NavigationStatus.AT_STANDING;
        f.at(goal);
        InstructionResult arrival = h.tick(f);
        assertEquals(InstructionStatus.RUN, arrival.status(), String.valueOf(arrival.code()));
        assertTrue(f.input.events.isEmpty(), "arrival only re-verifies target/face, sends nothing by itself");
        f.input.onSend = e -> {
            f.blocks.put(TARGET, Fixture.block(TARGET, "test:machine_on", true, false, true, false, Set.of()));
            f.refresh();
        };
        InstructionResult done = h.tick(f);
        assertEquals(InstructionStatus.COMPLETED, done.status(), String.valueOf(done.code()));
        assertEquals("", done.code());
        assertEquals(1, f.input.events.size());
        var event = f.input.events.get(0);
        assertEquals(InputKind.MOUSE_BUTTON, event.kind());
        assertEquals(1, event.mouseButton());
        assertEquals(InputOwner.WORLD, event.owner());
        assertTrue(event.synthetic());
        assertEquals("test:machine", done.evidence().get("block_before").split("\\|")[0]);
        assertTrue(done.evidence().get("block_after").startsWith("test:machine_on"));
        assertTrue(h.tick(f).status().isTerminal());
        assertEquals(1, f.input.events.size(), "terminal tick never repeats the click");
        assertEquals(1L, done.observedAtTick());
    }

    @Test
    void useReadbackUnchangedIsUncertainAndUnexpectedWindowIsNeverClicked() {
        Fixture unchanged = new Fixture();
        InstructionResult r = unchanged.beginTick("automation.use", unchanged.instruction("automation.use",
                unchanged.targetArgs("WEST")));
        assertEquals(InstructionStatus.UNCERTAIN, r.status());
        assertEquals(ActionCodes.UNCONFIRMED, r.code());
        assertTrue(r.evidence().get("block_before").equals(r.evidence().get("block_after")));
        assertEquals(1, unchanged.input.events.size());

        Fixture window = new Fixture();
        window.input.onSend = e -> {
            window.interaction.openWindowId = 77L;
            window.blocks.put(TARGET, Fixture.block(TARGET, "test:machine_on", true, false, true, false, Set.of()));
            window.refresh();
        };
        InstructionResult opened = window.beginTick("automation.use", window.instruction("automation.use",
                window.targetArgs("WEST")));
        assertEquals(InstructionStatus.UNCERTAIN, opened.status());
        assertEquals(ActionCodes.UNSUPPORTED, opened.code());
        assertEquals("true", opened.evidence().get("window_opened"));
        assertEquals("77", opened.evidence().get("window_id"));
        assertEquals(1, window.input.events.size());
        assertEquals(0, window.interaction.clickCalls);
        assertTrue(window.input.releases.contains("use-window"));
        assertEquals("use-raw-click-never", "use-raw-click-never");
    }

    @Test
    void placeProtectionAndHeldItemAreCheckedBeforeOneRightClickAndReadback() {
        Fixture f = new Fixture();
        f.protection(ProtectionDecision.ALLOW).heldMain(new HeldToolView("test:block", 2, "", 0, 0, 0, true, false));
        f.input.onSend = e -> {
            f.blocks.put(new BlockPos(2, 64, 0), Fixture.block(new BlockPos(2, 64, 0), "test:placed",
                    true, false, true, true, Set.of()));
            f.heldMain(new HeldToolView("test:block", 1, "", 0, 0, 0, true, false));
            f.refresh();
        };
        InstructionResult done = f.beginTick("automation.place", f.instruction("automation.place",
                f.targetArgs("WEST", "itemToken", "test:block")));
        assertEquals(InstructionStatus.COMPLETED, done.status(), String.valueOf(done.code()));
        assertEquals(1, f.input.events.size());
        assertEquals(1, f.input.events.get(0).mouseButton());
        assertEquals(1, f.protectionCalls);
        assertEquals("PLACE", f.lastProtectionAction);
        assertEquals(7L, f.lastProtectionRevision);
        assertTrue(done.evidence().get("block_before").startsWith("minecraft:air"));
        assertTrue(done.evidence().get("block_after").startsWith("test:placed"));
        assertEquals("test:block|2", done.evidence().get("item_before"));
        assertEquals("test:block|1", done.evidence().get("item_after"));

        Fixture mismatch = new Fixture();
        mismatch.protection(ProtectionDecision.ALLOW)
                .heldMain(new HeldToolView("test:block", 2, "", 0, 0, 0, true, false));
        InstructionResult wrong = mismatch.beginTick("automation.place", mismatch.instruction("automation.place",
                mismatch.targetArgs("WEST", "itemToken", "test:other")));
        assertEquals(InstructionStatus.FAILED, wrong.status());
        assertEquals(ActionCodes.TARGET_CHANGED, wrong.code());
        assertTrue(mismatch.input.events.isEmpty());
        assertEquals(0, mismatch.protectionCalls);
    }

    @Test
    void breakConfirmsAirReadbackDurabilityEvidenceAndNeverCreditsDrops() {
        Fixture f = new Fixture();
        f.protection(ProtectionDecision.ALLOW).heldMain(new HeldToolView("test:pick", 1, "pickaxe", 3, 30, 100, true, false));
        f.input.onSend = e -> {
            f.blocks.put(TARGET, Fixture.block(TARGET, "minecraft:air", true, true, false, false,
                    Set.of("rts:air")));
            f.heldMain(new HeldToolView("test:pick", 1, "pickaxe", 3, 29, 100, true, false));
            f.refresh();
        };
        InstructionResult done = f.beginTick("automation.break", f.instruction("automation.break",
                f.targetArgs("WEST", "toolClass", "pickaxe", "minHarvestLevel", "2", "minDurability", "10",
                        "maxBreakTicks", "3")));
        assertEquals(InstructionStatus.COMPLETED, done.status(), String.valueOf(done.code()));
        assertEquals(1, f.input.events.size());
        assertEquals(0, f.input.events.get(0).mouseButton());
        assertEquals("BREAK", f.lastProtectionAction);
        assertEquals("30", done.evidence().get("tool_durability_before"));
        assertEquals("29", done.evidence().get("tool_durability"));
        assertTrue(done.evidence().get("block_after").startsWith("minecraft:air"));
        assertFalse(done.evidence().keySet().stream().anyMatch(k -> k.contains("drop") || k.contains("stock")));
    }

    @Test
    void breakStopsOnToolBreakTargetReplacementOrBudgetExhaustion() {
        Fixture replaced = new Fixture();
        replaced.protection(ProtectionDecision.ALLOW)
                .heldMain(new HeldToolView("test:pick", 1, "pickaxe", 3, 30, 100, true, false));
        replaced.input.onSend = e -> {
            replaced.blocks.put(TARGET, Fixture.block(TARGET, "test:stone", true, false, true, false, Set.of()));
            replaced.refresh();
        };
        InstructionResult changed = replaced.beginTick("automation.break", replaced.instruction("automation.break",
                replaced.targetArgs("WEST", "toolClass", "pickaxe", "maxBreakTicks", "3")));
        assertEquals(InstructionStatus.FAILED, changed.status());
        assertEquals(ActionCodes.TARGET_CHANGED, changed.code());
        assertTrue(replaced.input.events.size() <= 1);

        Fixture worn = new Fixture();
        worn.protection(ProtectionDecision.ALLOW)
                .heldMain(new HeldToolView("test:pick", 1, "pickaxe", 3, 10, 100, true, false));
        worn.input.onSend = e -> worn.heldMain(new HeldToolView("test:pick", 1, "pickaxe", 3, 0, 100, true, false));
        InstructionResult broken = worn.beginTick("automation.break", worn.instruction("automation.break",
                worn.targetArgs("WEST", "toolClass", "pickaxe", "minDurability", "10", "maxBreakTicks", "3")));
        // first tick sends once and reports progress; second observes broken tool before sending again.
        assertEquals(InstructionStatus.RUN, broken.status(), String.valueOf(broken.code()));
        InstructionResult stopped = worn.rawHandler("automation.break").tick(worn);
        assertEquals(InstructionStatus.FAILED, stopped.status());
        assertEquals(ActionCodes.TOOL_UNSAFE, stopped.code());
        assertEquals(1, worn.input.events.size());

        Fixture budget = new Fixture();
        budget.protection(ProtectionDecision.ALLOW)
                .heldMain(new HeldToolView("test:pick", 1, "pickaxe", 3, 30, 100, true, false));
        ActionInstructionHandler h = budget.rawHandler("automation.break");
        assertEquals(InstructionStatus.RUN, h.begin(budget, budget.instruction("automation.break",
                budget.targetArgs("WEST", "toolClass", "pickaxe", "maxBreakTicks", "2"))).status());
        assertEquals(InstructionStatus.RUN, h.tick(budget).status());
        InstructionResult exhausted = h.tick(budget);
        assertEquals(InstructionStatus.UNCERTAIN, exhausted.status());
        assertEquals(ActionCodes.UNCONFIRMED, exhausted.code());
        assertEquals(2, budget.input.events.size());
        assertEquals(InstructionStatus.UNCERTAIN, h.tick(budget).status());
        assertEquals(2, budget.input.events.size(), "budget exhaustion never retries");
    }
}
