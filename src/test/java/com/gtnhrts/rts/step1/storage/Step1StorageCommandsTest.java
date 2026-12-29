package com.gtnhrts.rts.step1.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageCodes;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageService;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaKind;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** W3 synchronous command contract: strict args, origin/readiness rejection, task creation/START. */
final class Step1StorageCommandsTest {

    @Test
    void registersThreeCommandsOnceAndRejectsDuplicateRegistration() {
        Step1StorageHarness h = new Step1StorageHarness();
        assertEquals(3, h.registry.names().size());
        assertTrue(h.registry.find(Step1StorageCodes.CMD_CHECK).isPresent());
        assertTrue(h.registry.find(Step1StorageCodes.CMD_FETCH).isPresent());
        assertTrue(h.registry.find(Step1StorageCodes.CMD_DEPOSIT).isPresent());
        assertEquals(h.OWNER, h.registry.find(Step1StorageCodes.CMD_CHECK).orElseThrow().owner());
        assertThrows(IllegalStateException.class, () -> Step1StorageHarnessCommands.registerAgain(h));
    }

    @Test
    void checkCommandCreatesAndStartsInventoryCheckAndIsIdempotentPerCommandId() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        UUID requestId = h.nextCommandId();
        CommandResult first = h.send(requestId, Step1StorageCodes.CMD_CHECK, Map.of());
        assertTrue(first.accepted(), first.code() + " " + first.messageKey());
        assertEquals("", first.code());
        assertEquals(Step1StorageCodes.MSG_OK, first.messageKey());
        assertTrue(first.data().containsKey("taskId"));
        assertEquals("step1.inventory_check", first.data().get("kind"));
        TaskId taskId = h.taskId(first);
        TaskView created = h.task(taskId);
        assertNotNull(created);
        assertEquals(Step1StorageService.INVENTORY_CHECK_KIND, created.spec().kind());
        assertEquals(TaskState.READY, created.state());
        assertTrue(created.spec().params().isEmpty());

        CommandResult replay = h.send(requestId, Step1StorageCodes.CMD_CHECK, Map.of());
        assertEquals(first, replay, "the P015 bus returns the recorded result for one CommandId");
        assertEquals(1, h.tasks.list(com.gtnhrts.rts.api.core.TaskFilter.all()).size(),
                "an identical requestId never creates a second task");

        h.runTask(taskId, 20);
        TaskView done = h.task(taskId);
        assertEquals(TaskState.COMPLETED, done.state());
        assertTrue(h.service().known());
        assertEquals(64, h.service().confirmedStock().get(Step1StorageHarness.STONE));
    }

    @Test
    void aSecondDistinctRequestIdCreatesASecondTask() {
        Step1StorageHarness h = new Step1StorageHarness();
        CommandResult first = h.check();
        CommandResult second = h.check();
        assertTrue(first.accepted());
        assertTrue(second.accepted());
        assertFalse(h.taskId(first).equals(h.taskId(second)));
        assertEquals(2, h.tasks.list(com.gtnhrts.rts.api.core.TaskFilter.all()).size());
    }

    @Test
    void fetchAndDepositEncodeStrictTaskParamsAndStartReady() {
        Step1StorageHarness h = new Step1StorageHarness();
        CommandResult fetch = h.fetch(h.chestId(0), Step1StorageHarness.STONE, 7);
        assertTrue(fetch.accepted(), fetch.code() + " " + fetch.messageKey());
        assertEquals("step1.storage_transfer", fetch.data().get("kind"));
        assertEquals("fetch", fetch.data().get("direction"));
        assertEquals(h.chestId(0), fetch.data().get("storage"));
        assertEquals("7", fetch.data().get("count"));
        TaskView fetchTask = h.task(h.taskId(fetch));
        assertEquals(TaskState.READY, fetchTask.state());
        Map<String, String> params = fetchTask.spec().params();
        assertEquals(Map.of("storage", h.chestId(0), "provider", "vanilla.chest",
                "item", Step1StorageHarness.STONE.canonical(), "count", "7", "direction", "fetch"), params);

        CommandResult deposit = h.deposit(h.chestId(0), Step1StorageHarness.STONE, 3);
        assertTrue(deposit.accepted(), deposit.code() + " " + deposit.messageKey());
        assertEquals("deposit", deposit.data().get("direction"));
        TaskView depositTask = h.task(h.taskId(deposit));
        assertEquals("deposit", depositTask.spec().params().get("direction"));
        assertEquals("3", depositTask.spec().params().get("count"));
        assertFalse(fetchTask.id().equals(depositTask.id()));
    }

    @Test
    void rejectsMalformedArgsStrictly() {
        Step1StorageHarness h = new Step1StorageHarness();
        String chest = h.chestId(0);
        ItemKey stone = Step1StorageHarness.STONE;

        // check takes no arguments at all
        assertRejected(h.send(Step1StorageCodes.CMD_CHECK, Map.of("x", "1")), Step1StorageCodes.INVALID_ARGS);
        // missing/extra/empty arguments
        Map<String, String> missingCount = new LinkedHashMap<>(Step1StorageHarness.transferArgs(chest, stone, 7));
        missingCount.remove("count");
        assertRejected(h.send(Step1StorageCodes.CMD_FETCH, missingCount), Step1StorageCodes.INVALID_ARGS);
        Map<String, String> extra = new LinkedHashMap<>(Step1StorageHarness.transferArgs(chest, stone, 7));
        extra.put("target", "player");
        assertRejected(h.send(Step1StorageCodes.CMD_FETCH, extra), Step1StorageCodes.INVALID_ARGS);
        // bad storage argument shapes
        assertRejected(h.send(Step1StorageCodes.CMD_FETCH,
                Step1StorageHarness.transferArgs("has space", stone, 1)), Step1StorageCodes.INVALID_ARGS);
        assertRejected(h.send(Step1StorageCodes.CMD_DEPOSIT,
                Step1StorageHarness.transferArgs("   ", stone, 1)), Step1StorageCodes.INVALID_ARGS);
        // bad item keys: non-canonical, plain text, truncated lengths, bogus ids, fluid
        for (String bad : new String[] {"minecraft:stone", "i:99:minecraft:stone:0:0:", "i:16:minecraft:stone:0:0",
                FluidKey.of("water", "").canonical(), "i:16:minecraft:stone:0:1:xy",
                "i:16:minecraft:stone:0:2:x", "i:16:minecraft:stone:0:0:"}) {
            Map<String, String> args = Step1StorageHarness.transferArgs(chest, stone, 1);
            args.put("item", bad);
            assertRejected(h.send(Step1StorageCodes.CMD_FETCH, args), Step1StorageCodes.INVALID_ARGS);
        }
        // bad counts: zero, over bound, negative, decimal, whitespace, text
        for (String bad : new String[] {"0", "65", "-1", "7.0", " 7", "7 ", "abc", "007"}) {
            Map<String, String> args = Step1StorageHarness.transferArgs(chest, stone, 1);
            args.put("count", bad);
            assertRejected(h.send(Step1StorageCodes.CMD_FETCH, args), Step1StorageCodes.INVALID_ARGS);
        }
        // item length bound
        Map<String, String> tooLong = Step1StorageHarness.transferArgs(chest, stone, 1);
        tooLong.put("item", "i:16:minecraft:stone:0:2000:" + "x".repeat(2000));
        assertRejected(h.send(Step1StorageCodes.CMD_FETCH, tooLong), Step1StorageCodes.INVALID_ARGS);

        assertEquals(0, h.tasks.list(com.gtnhrts.rts.api.core.TaskFilter.all()).size(),
                "no task is ever created for a rejected command");
    }

    @Test
    void rejectsNonPlayerUiOriginAndDryRunAttribute() {
        Step1StorageHarness h = new Step1StorageHarness();
        // The P015 bus authorizer denies network/AI origins before any handler runs (RTS-CORE-015).
        RtsCommand ai = new RtsCommand(CommandId.of(h.nextCommandId()), Step1StorageCodes.CMD_CHECK,
                Map.of(), CommandOrigin.AI_HTTP, "ai");
        assertRejected(h.bus.execute(ai), "RTS-CORE-015");
        // HOTKEY passes the local authorizer but the W3 handler only accepts PLAYER_UI (RTS-CORE-013).
        RtsCommand hotkey = new RtsCommand(CommandId.of(h.nextCommandId()), Step1StorageCodes.CMD_CHECK,
                Map.of(), CommandOrigin.HOTKEY, "hotkey");
        assertRejected(h.bus.execute(hotkey), Step1StorageCodes.INVALID_ARGS);
        // The handler itself rejects non-PLAYER_UI origins if invoked directly too.
        RtsCommand direct = new RtsCommand(CommandId.of(h.nextCommandId()), Step1StorageCodes.CMD_CHECK,
                Map.of(), CommandOrigin.CHAT, "chat");
        assertRejected(h.commands.handle(new com.gtnhrts.rts.api.core.CommandContext(direct.id(),
                CommandOrigin.CHAT, "chat", h.ticker.tick(), Map.of()), direct),
                Step1StorageCodes.INVALID_ARGS);
        // Storage moves are not dry-runnable: a dryRun attribute is rejected.
        RtsCommand dry = new RtsCommand(CommandId.of(h.nextCommandId()), Step1StorageCodes.CMD_CHECK,
                Map.of(), CommandOrigin.PLAYER_UI, "ui");
        assertRejected(h.bus.execute(dry, Map.of("dryRun", "true")), Step1StorageCodes.INVALID_ARGS);
        assertEquals(0, h.tasks.list(com.gtnhrts.rts.api.core.TaskFilter.all()).size());
    }

    @Test
    void rejectsUnknownAndUnreachableStorageAtCommand() {
        Step1StorageHarness h = new Step1StorageHarness();
        CommandResult unknown = h.fetch("v1/other/CHEST/0/1/2/3", Step1StorageHarness.STONE, 1);
        assertRejected(unknown, Step1StorageCodes.RES_UNKNOWN);
        assertEquals(Step1StorageCodes.MSG_UNKNOWN_STORAGE, unknown.messageKey());
        assertEquals("v1/other/CHEST/0/1/2/3", unknown.data().get("storage"));

        h.stations.hideTarget(h.chestId(0));
        CommandResult hidden = h.fetch(h.chestId(0), Step1StorageHarness.STONE, 1);
        assertRejected(hidden, Step1StorageCodes.INT_TARGET);
        assertEquals(Step1StorageCodes.MSG_UNREACHABLE_STORAGE, hidden.messageKey());
        CommandResult hiddenDeposit = h.deposit(h.chestId(0), Step1StorageHarness.STONE, 1);
        assertRejected(hiddenDeposit, Step1StorageCodes.INT_TARGET);

        // a discovered-but-unreachable entry also rejects
        String unreachableId = com.gtnhrts.rts.automation.storage.vanilla.VanillaStorageIds
                .encodeBlock(Step1StorageHarness.SCOPE_KEY, VanillaKind.CHEST, 0, 30, 64, 30).value();
        h.stations.addContainer(unreachableId, VanillaKind.CHEST, Step1StorageHarness.chestPos(0), false);
        CommandResult unreachable = h.fetch(unreachableId, Step1StorageHarness.STONE, 1);
        // The discovered-but-unreachable entry carries W2's reason code; it is propagated verbatim.
        assertRejected(unreachable, "RTS-WORLD-003");
        assertEquals(Step1StorageCodes.MSG_UNREACHABLE_STORAGE, unreachable.messageKey());
        assertEquals(0, h.tasks.list(com.gtnhrts.rts.api.core.TaskFilter.all()).size(),
                "no task is created for an unknown/unreachable storage");
    }

    @Test
    void rejectsWhenWorldSessionTaskServiceOrControlIsNotReady() {
        Step1StorageHarness h = new Step1StorageHarness();
        // A player-owned screen (e.g. the open Commander UI) owns control, but an explicit UI
        // command is still accepted and queued READY; Step1Runtime re-arms after the screen closes.
        h.controlToPlayer();
        assertTrue(h.check().accepted());
        assertTrue(h.fetch(h.chestId(0), Step1StorageHarness.STONE, 1).accepted());
        // Emergency stop rejects new work until the player explicitly re-arms.
        h.controlToAuto();
        h.controlToStopped();
        assertRejected(h.check(), Step1StorageCodes.NOT_READY);
        assertRejected(h.fetch(h.chestId(0), Step1StorageHarness.STONE, 1), Step1StorageCodes.NOT_READY);
        h.controlToAuto();
        assertTrue(h.check().accepted());

        // no world snapshot
        h.stations.available = false;
        assertRejected(h.fetch(h.chestId(0), Step1StorageHarness.STONE, 1), Step1StorageCodes.NOT_READY);
        h.stations.available = true;

        // a RECOVERING task blocks new work until acknowledged/cancelled
        CommandResult pending = h.fetch(h.chestId(0), Step1StorageHarness.STONE, 1);
        assertTrue(pending.accepted());
        TaskId pendingId = h.taskId(pending);
        TaskView view = h.task(pendingId);
        assertTrue(h.tasks.runtime().markRecovering(pendingId, view.revision()));
        assertRejected(h.check(), Step1StorageCodes.NOT_READY);
        assertRejected(h.fetch(h.chestId(0), Step1StorageHarness.STONE, 1), Step1StorageCodes.NOT_READY);

        // disposed world session
        h.sessionRef.set(null);
        assertRejected(h.check(), Step1StorageCodes.NOT_READY);
    }

    @Test
    void acceptedCheckDataIsSmallAndRejectionCarriesStableCode() {
        Step1StorageHarness h = new Step1StorageHarness();
        CommandResult ok = h.check();
        assertTrue(ok.accepted());
        assertEquals(2, ok.data().size(), "only taskId + kind in accepted data: " + ok.data());
        assertNotNull(ok.data().get("taskId"));
        assertNull(ok.data().get("item"));
        CommandResult bad = h.fetch(h.chestId(0), Step1StorageHarness.STONE, 0);
        assertFalse(bad.accepted());
        assertEquals("RTS-CORE-013", bad.code());
        assertEquals("RTS-CORE-013", bad.data().get("code"));
    }

    private static void assertRejected(CommandResult result, String code) {
        assertNotNull(result);
        assertFalse(result.accepted(), "expected rejection " + code + " but was " + result);
        assertEquals(code, result.code());
        assertFalse(result.code().isEmpty());
        assertFalse(result.messageKey().isEmpty());
    }

    /** Helper to attempt a second registration using the harness wiring. */
    static final class Step1StorageHarnessCommands {
        static void registerAgain(Step1StorageHarness h) {
            com.gtnhrts.rts.automation.step1.storage.Step1StorageCommands.register(h.registry, h.OWNER,
                    h.sessionRef::get, h.tasks);
        }
    }
}
