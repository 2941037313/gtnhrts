package com.gtnhrts.rts.step1.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageCodes;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageKeys;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageService;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaKind;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * S01 / inventory-check coverage: real WindowExecutor + fake bridge window readback fills exact
 * stock, NBT keys stay distinct, empty vs unknown are distinguished, and every failure leaves
 * stock explicitly unknown (never zero, never stale, never a fake success).
 */
final class Step1StorageCheckTest {

    private static TaskView runCheck(Step1StorageHarness h) {
        return runCheck(h, 60);
    }

    private static TaskView runCheck(Step1StorageHarness h, int maxTicks) {
        CommandResult accepted = h.check();
        assertTrue(accepted.accepted(), "check should be accepted: " + accepted.code() + " " + accepted.messageKey());
        TaskId taskId = h.taskId(accepted);
        h.runTask(taskId, maxTicks);
        return h.task(taskId);
    }

    @Test
    void checkReadsRealWindowContentsAndKeepsExactNbtKeysSeparate() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        h.chestPut(0, 1, Step1StorageHarness.COBBLE, 32);
        h.chestPut(0, 2, Step1StorageHarness.WOOL_PLAIN, 10);
        h.chestPut(0, 3, Step1StorageHarness.WOOL_NBT, 3);
        h.chestPut(0, 5, Step1StorageHarness.STONE, 5);
        h.playerPut(0, Step1StorageHarness.STONE, 7);
        h.playerPut(1, Step1StorageHarness.DIRT, 5);
        h.playerPut(2, Step1StorageHarness.WOOL_NBT, 2);
        // The raw provider read is deliberately wrong here: the check must trust the window readback.
        h.fakeStorage.rawOverride.put(h.chestId(0), Map.of(Step1StorageHarness.STONE, 1));

        TaskView view = runCheck(h);
        assertEquals(TaskState.COMPLETED, view.state(), String.valueOf(view.failure()));
        Step1StorageService stock = h.service();
        assertTrue(stock.known());
        assertEquals("", stock.unknownReasonKey());
        assertEquals(1L, stock.stockRevision());
        assertEquals(Confidence.OBSERVED, stock.observation().confidence());
        assertEquals(Step1StorageHarness.WORLD_REVISION, stock.observation().worldRevision());
        assertTrue(stock.observation().observedAtTick() > 0L);

        Map<ResourceKey, Integer> storage = stock.storageStock();
        assertEquals(Map.of(Step1StorageHarness.STONE, 69, Step1StorageHarness.COBBLE, 32,
                Step1StorageHarness.WOOL_PLAIN, 10, Step1StorageHarness.WOOL_NBT, 3), storage);
        Map<ResourceKey, Integer> player = stock.playerStock();
        assertEquals(Map.of(Step1StorageHarness.STONE, 7, Step1StorageHarness.DIRT, 5,
                Step1StorageHarness.WOOL_NBT, 2), player);
        Map<ResourceKey, Integer> confirmed = stock.confirmedStock();
        assertEquals(Map.of(Step1StorageHarness.STONE, 76, Step1StorageHarness.COBBLE, 32,
                Step1StorageHarness.WOOL_PLAIN, 10, Step1StorageHarness.WOOL_NBT, 5,
                Step1StorageHarness.DIRT, 5), confirmed);
        assertNotEqualsKey(Step1StorageHarness.WOOL_PLAIN, Step1StorageHarness.WOOL_NBT, confirmed);
        assertEquals(Map.of(Step1StorageHarness.STONE, 69, Step1StorageHarness.COBBLE, 32,
                        Step1StorageHarness.WOOL_PLAIN, 10, Step1StorageHarness.WOOL_NBT, 3),
                stock.confirmedByStorage().get(h.chestId(0)),
                "per-storage counts are container slots only (player slots are excluded)");
        assertEquals(1, stock.confirmedByStorage().size());
        Step1StorageService.UiSnapshot ui = stock.uiSnapshot();
        assertTrue(ui.known());
        assertEquals(1, ui.storages().size());
        assertTrue(ui.storages().get(0).read());
        assertEquals(69, ui.storages().get(0).stock().get(Step1StorageHarness.STONE));

        // Real window was opened once, read, and closed; no clicks, cursor untouched, no duplicates.
        assertEquals(1, h.bridge.activations);
        assertEquals(1, h.bridge.closedCount);
        assertEquals(0, h.bridge.sentOps);
        assertFalse(h.bridge.owned);
        assertEquals(0, h.bridge.cursor.count);
        assertTrue(h.windows.evidence().isEmpty(), "a read-only check produces no click evidence");
    }

    @Test
    void emptyChestIsKnownEmptyWhileNoContainersMeansPlayerOnlyKnown() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.playerPut(0, Step1StorageHarness.DIRT, 3);
        TaskView view = runCheck(h);
        assertEquals(TaskState.COMPLETED, view.state());
        assertTrue(h.service().known());
        assertEquals(Map.of(Step1StorageHarness.DIRT, 3), h.service().confirmedStock());
        assertTrue(h.service().storageStock().isEmpty());
        assertTrue(h.service().confirmedByStorage().containsKey(h.chestId(0)),
                "a read empty chest is present with an empty count map, not unknown");
        assertTrue(h.service().confirmedByStorage().get(h.chestId(0)).isEmpty());

        // When discovery finds no containers at all, player-only stock is still fully known.
        Step1StorageHarness bare = new Step1StorageHarness();
        bare.playerPut(0, Step1StorageHarness.DIRT, 3);
        bare.stations.entries.clear();
        bare.stations.targets.clear();
        TaskView bareView = runCheck(bare);
        assertEquals(TaskState.COMPLETED, bareView.state());
        assertTrue(bare.service().known());
        assertEquals(Map.of(Step1StorageHarness.DIRT, 3), bare.service().confirmedStock());
        assertTrue(bare.service().confirmedByStorage().isEmpty());
        assertEquals(0, bare.bridge.activations, "no discovered container means no window is opened");
    }

    @Test
    void unreachableTargetAtOpenFailsUnknownNeverZero() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        h.stations.hideTarget(h.chestId(0)); // W2 lazily resolves the target as empty
        TaskView view = runCheck(h);
        assertEquals(TaskState.FAILED, view.state());
        assertEquals(Step1StorageCodes.INT_TARGET, view.failure().code());
        Step1StorageService stock = h.service();
        assertFalse(stock.known());
        assertTrue(stock.confirmedStock().isEmpty());
        assertTrue(stock.playerStock().isEmpty());
        assertTrue(stock.storageStock().isEmpty());
        assertTrue(stock.confirmedByStorage().isEmpty());
        assertEquals(Step1StorageCodes.INT_TARGET, stock.unknownReasonKey());
        assertEquals(Confidence.UNKNOWN, stock.observation().confidence());
        assertEquals(1L, stock.stockRevision(), "a failed check is still a completed check observation");
        assertEquals(0, h.bridge.activations);
        assertEquals(0, h.bridge.sentOps);
    }

    @Test
    void unreachableDiscoveredEntryFailsUnknownWithItsReason() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        String unreachableId = com.gtnhrts.rts.automation.storage.vanilla.VanillaStorageIds
                .encodeBlock(Step1StorageHarness.SCOPE_KEY, VanillaKind.CHEST, 0, 30, 64, 30).value();
        h.stations.addContainer(unreachableId, VanillaKind.CHEST, Step1StorageHarness.chestPos(0), false);
        TaskView view = runCheck(h);
        assertEquals(TaskState.FAILED, view.state());
        assertEquals("RTS-WORLD-003", view.failure().code());
        assertEquals(Step1StorageCodes.REASON_UNREADABLE_CONTAINER, view.failure().messageKey());
        assertFalse(h.service().known());
        assertEquals("RTS-WORLD-003", h.service().unknownReasonKey());
        assertTrue(h.service().confirmedStock().isEmpty());
        assertEquals(0, h.bridge.activations, "no container is opened when the directory is already incomplete");
    }

    @Test
    void openTimeoutFailsUnknownWithoutClicksAndReleasesTheWindow() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        h.bridge.confirmOnOpen = false;
        TaskView view = runCheck(h, 420);
        assertEquals(TaskState.FAILED, view.state());
        assertEquals(Step1StorageCodes.INT_OPEN, view.failure().code());
        assertEquals(Step1StorageCodes.REASON_OPEN_TIMEOUT, view.failure().messageKey());
        assertFalse(h.service().known());
        assertEquals(Step1StorageCodes.INT_OPEN, h.service().unknownReasonKey());
        assertEquals(0, h.bridge.sentOps);
        assertTrue(h.bridge.activations >= 1);
        assertEquals(0, h.bridge.closedCount, "a never-confirmed window is not force-closed");
        // The executor has released the failed attempt; a later healthy check can run.
        h.bridge.confirmOnOpen = true;
        h.bridge.activations = 0;
        h.bridge.closedCount = 0;
        TaskView retry = runCheck(h);
        assertEquals(TaskState.COMPLETED, retry.state(), String.valueOf(retry.failure()));
        assertTrue(h.service().known());
        assertEquals(64, h.service().storageStock().get(Step1StorageHarness.STONE));
    }

    @Test
    void unopenableTargetFailsWithoutOpeningOrClicking() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        h.bridge.unopenable.add(Step1StorageHarness.chestPos(0));
        TaskView view = runCheck(h);
        assertEquals(TaskState.FAILED, view.state());
        assertEquals(Step1StorageCodes.INT_TARGET, view.failure().code());
        assertEquals(Step1StorageCodes.REASON_OPEN_FAILED, view.failure().messageKey());
        assertFalse(h.service().known());
        assertEquals(Step1StorageCodes.INT_TARGET, h.service().unknownReasonKey());
        assertEquals(0, h.bridge.activations);
        assertEquals(0, h.bridge.sentOps);
    }

    @Test
    void incompleteDiscoveryAndUnavailablePlayerLeaveStockUnknown() {
        // Discovery incomplete -> command is accepted (world exists) but the task fails unknown.
        Step1StorageHarness incomplete = new Step1StorageHarness();
        incomplete.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        incomplete.stations.complete = false;
        TaskView view = runCheck(incomplete);
        assertEquals(TaskState.FAILED, view.state());
        assertEquals(Step1StorageCodes.RES_UNKNOWN, view.failure().code());
        assertEquals(Step1StorageCodes.REASON_DISCOVERY_INCOMPLETE, view.failure().messageKey());
        assertFalse(incomplete.service().known());
        assertEquals(Step1StorageCodes.RES_UNKNOWN, incomplete.service().unknownReasonKey());
        assertTrue(incomplete.service().confirmedStock().isEmpty());
        assertEquals(0, incomplete.bridge.activations);

        // World disappears between command acceptance and the task tick.
        Step1StorageHarness gone = new Step1StorageHarness();
        gone.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        CommandResult accepted = gone.check();
        assertTrue(accepted.accepted());
        gone.stations.available = false;
        gone.runTask(gone.taskId(accepted), 20);
        TaskView goneView = gone.task(gone.taskId(accepted));
        assertEquals(TaskState.FAILED, goneView.state());
        assertEquals(Step1StorageCodes.RES_UNKNOWN, goneView.failure().code());
        assertEquals(Step1StorageCodes.REASON_WORLD_UNAVAILABLE, goneView.failure().messageKey());
        assertFalse(gone.service().known());
        assertEquals(0, gone.bridge.activations);

        // Player inventory provider unreadable.
        Step1StorageHarness noPlayer = new Step1StorageHarness();
        noPlayer.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        noPlayer.fakeStorage.playerReadable = false;
        TaskView noPlayerView = runCheck(noPlayer);
        assertEquals(TaskState.FAILED, noPlayerView.state());
        assertEquals(Step1StorageCodes.RES_UNAVAILABLE, noPlayerView.failure().code());
        assertEquals(Step1StorageCodes.REASON_PLAYER_UNAVAILABLE, noPlayerView.failure().messageKey());
        assertFalse(noPlayer.service().known());
        assertEquals(Step1StorageCodes.RES_UNAVAILABLE, noPlayer.service().unknownReasonKey());
        assertEquals(0, noPlayer.bridge.activations);
    }

    @Test
    void hopperAndDoubleChestFormsAreReadWithTheirOwnLayouts() {
        Step1StorageHarness hopper = new Step1StorageHarness(VanillaKind.HOPPER);
        hopper.chestPut(0, 0, Step1StorageHarness.STONE, 5);
        hopper.chestPut(0, 4, Step1StorageHarness.DIRT, 3);
        assertEquals(TaskState.COMPLETED, runCheck(hopper).state());
        assertEquals(Map.of(Step1StorageHarness.STONE, 5, Step1StorageHarness.DIRT, 3),
                hopper.service().storageStock());
        assertEquals(1, hopper.bridge.activations);

        Step1StorageHarness doubleChest = new Step1StorageHarness(VanillaKind.DOUBLE_CHEST);
        doubleChest.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        doubleChest.chestPut(0, 53, Step1StorageHarness.STONE, 61);
        doubleChest.chestPut(0, 27, Step1StorageHarness.DIRT, 2);
        assertEquals(TaskState.COMPLETED, runCheck(doubleChest).state());
        assertEquals(Map.of(Step1StorageHarness.STONE, 125, Step1StorageHarness.DIRT, 2),
                doubleChest.service().storageStock());
    }

    @Test
    void canonicalKeyParserRoundTripsExactNbtAndRejectsNonCanonicalText() {
        String plain = Step1StorageHarness.WOOL_PLAIN.canonical();
        String nbt = Step1StorageHarness.WOOL_NBT.canonical();
        assertFalse(plain.equals(nbt));
        ResourceKey parsedPlain = Step1StorageKeys.parse(plain);
        ResourceKey parsedNbt = Step1StorageKeys.parse(nbt);
        assertEquals(Step1StorageHarness.WOOL_PLAIN, parsedPlain);
        assertEquals(Step1StorageHarness.WOOL_NBT, parsedNbt);
        assertFalse(parsedPlain.equals(parsedNbt));
        assertEquals(plain, parsedPlain.canonical());
        assertEquals(nbt, parsedNbt.canonical());
        // NBT text with separators must use length prefixes, not delimiter splitting.
        ResourceKey tricky = com.gtnhrts.rts.api.resource.ItemKey.of("minecraft:wool", 3,
                "tag:0:0:1:1:x:1:0:3:a:b:1:2");
        assertEquals(tricky, Step1StorageKeys.parse(tricky.canonical()));
        for (String bad : new String[] {null, "", "minecraft:stone", "i:16:minecraft:stone:0:0",
                "i:16:minecraft:stone:0:1:xy", "i:16:minecraft:stone:0:2:x", "i:99:minecraft:stone:0:0:",
                "f:5:water:1:xy"}) {
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> Step1StorageKeys.parse(bad), String.valueOf(bad));
        }
    }

    private static void assertNotEqualsKey(ResourceKey a, ResourceKey b, Map<ResourceKey, Integer> map) {
        assertNotNull(map.get(a));
        assertNotNull(map.get(b));
        assertFalse(a.equals(b));
        assertFalse(a.canonical().equals(b.canonical()));
    }
}
