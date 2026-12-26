package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.AlembicSnapshot;
import com.gtnhrts.features.thaumcraft.Tc4EssentiaRecovery.Status;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.features.thaumcraft.EssentiaContainers.*;
import static org.junit.jupiter.api.Assertions.*;

class EssentiaRecoveryTest {
    private static final BlockPos3 FURNACE = new BlockPos3(8, 64, -7);
    private static final Map<String, Integer> SIX = Map.of("terra", 6);

    private static AlembicSnapshot at(int height, String tag, int amount) {
        return new AlembicSnapshot(FURNACE.up(height), tag, amount, 32, height == 1);
    }

    private static AlembicSnapshot empty(int height) {
        return at(height, "", 0);
    }

    @Test
    void exactPhialByproductKeepsLastJarForMatrixEvenWhileMainIsStillInFurnace() {
        var batch = EssentiaBatch.start(List.of(empty(1), empty(2)), Map.of("ignis", 8, "potentia", 8),
                Map.of("potentia", 8), Map.of());
        assertNotNull(batch);
        var fire = at(1, "ignis", 8);
        assertTrue(batch.observe(List.of(fire, empty(2))));
        assertTrue(batch.reserveForMatrix(1));
        assertFalse(batch.reserveForMatrix(2));
        var supplies = new Tc4EssentiaSupply(PHIAL, 1, true, 1);
        assertFalse(supplies.enough(1, 1), "the reserved main jar cannot fulfill the phial order");
        assertTrue(supplies.enough(1, 2), "an extra jar from storage is usable");
        assertTrue(supplies.enough(0, 1), "the new phial arrived");
        var power = at(2, "potentia", 8);
        assertTrue(batch.observe(List.of(fire, power)));
        assertTrue(batch.reserveForMatrix(1));
        batch.drawn(fire, 8);
        batch.drawn(power, 8);
        assertFalse(batch.reserveForMatrix(1));
    }

    @Test
    void onlyUsesFiveContinuousPermittedAlembicsDirectlyAboveThisFurnace() {
        var first = empty(1);
        var distant = new AlembicSnapshot(FURNACE.offset(1, 1, 0), "terra", 6, 32, true);
        assertEquals(List.of(first), Tc4EssentiaRecovery.column(FURNACE, List.of(distant, empty(3), first)));
        assertTrue(Tc4EssentiaRecovery.column(FURNACE, List.of(empty(2), distant)).isEmpty());
        assertEquals(5, Tc4EssentiaRecovery.column(FURNACE,
                List.of(empty(6), empty(5), empty(2), first, empty(3), empty(4))).size());
    }

    @Test
    void respectsTheRealFiftyPointFurnaceLimitIncludingEveryByproduct() {
        var recovery = new Tc4EssentiaRecovery();
        var column = List.of(empty(1));
        assertTrue(recovery.accepts(FURNACE, column, Map.of("aer", 40, "terra", 10)));
        assertFalse(recovery.accepts(FURNACE, column, Map.of("aer", 41, "terra", 10)));
        assertFalse(recovery.accepts(FURNACE, column, Map.of("aer", Integer.MAX_VALUE, "terra", 10)));
        assertFalse(recovery.accepts(FURNACE, column, Map.of()));
    }

    @Test
    void protectsUnrelatedStockAndRejectsMixingBeforeFeeding() {
        var old = at(1, "aqua", 4);
        var column = List.of(old, empty(2));
        assertNull(EssentiaBatch.start(column, Map.of("aqua", 2), SIX, Map.of()));
        var batch = EssentiaBatch.start(column, SIX, SIX, Map.of());
        assertNotNull(batch);
        var owned = at(2, "terra", 6);
        assertTrue(batch.observe(List.of(old, owned)));
        assertSame(owned, batch.nextDraw(0));
        assertThrows(IllegalStateException.class, () -> batch.drawn(old, 4));
        batch.drawn(owned, 6);
        assertTrue(batch.finished(0));
    }

    @Test
    void threeTwoPointDosesUseOneJarForSixInsteadOfThreeJars() {
        Map<BlockPos3, AlembicSnapshot> pooled = new HashMap<>();
        var previous = empty(1);
        for (int amount : List.of(2, 4, 6)) {
            var batch = EssentiaBatch.start(List.of(previous), Map.of("terra", 2), SIX, pooled);
            assertNotNull(batch);
            assertFalse(batch.finished(0));
            var now = at(1, "terra", amount);
            assertTrue(batch.observe(List.of(now)));
            if (amount < 6) {
                assertNull(batch.nextDraw(0));
                assertTrue(batch.finished(0));
            } else {
                assertSame(now, batch.nextDraw(0));
                assertFalse(batch.finished(0));
                batch.drawn(now, 6);
                assertTrue(batch.finished(0));
            }
            batch.savePool(pooled);
            previous = now;
        }
        assertTrue(pooled.isEmpty());
    }

    @Test
    void cannotAdoptAnOldPoolAfterItsQuantityChanges() {
        var mine = at(1, "terra", 2);
        assertNull(EssentiaBatch.start(List.of(at(1, "terra", 3)), SIX, SIX, Map.of(mine.pos, mine)));
        assertNull(EssentiaBatch.start(List.of(at(1, "ignis", 2)), Map.of("ignis", 1), SIX, Map.of(mine.pos, mine)));
    }

    @Test
    void severalFurnacesCanJointlySatisfyTheDemand() {
        var mine = at(1, "terra", 3);
        var other = new AlembicSnapshot(FURNACE.offset(8, 1, 0), "terra", 3, 32, true);
        assertTrue(EssentiaBatch.keepPooling(mine, mine, 6, List.of(mine, at(2, "aer", 3))));
        assertFalse(EssentiaBatch.keepPooling(mine, mine, 6, List.of(mine, other)));
        assertFalse(EssentiaBatch.keepPooling(null, mine, 6, List.of(mine)));
    }

    @Test
    void changingFurnacesDoesNotStrandAnEarlierByproductOrCountNewOutputFromTheOldFurnace() {
        var old = new AlembicSnapshot(FURNACE.offset(6, 1, 0), "terra", 3, 32, true);
        var side = new AlembicSnapshot(FURNACE.offset(6, 2, 0), "ignis", 2, 32, false);
        var batch = EssentiaBatch.start(List.of(empty(1)), Map.of("terra", 3), SIX, Map.of());
        batch.includeEarlier(old);
        batch.includeEarlier(side);
        assertTrue(batch.observe(List.of(at(1, "terra", 3), old, side)));
        assertSame(side, batch.nextDraw(0));
        batch.drawn(side, 2);
        batch.drawn(batch.nextDraw(0), 3);
        batch.drawn(batch.nextDraw(0), 3);
        assertTrue(batch.finished(0));

        var replacement = EssentiaBatch.start(List.of(empty(1)), Map.of("terra", 3), SIX, Map.of());
        replacement.includeEarlier(old);
        assertFalse(replacement.observe(List.of(empty(1), new AlembicSnapshot(old.pos, "terra", 4, 32, true))));
    }

    @Test
    void fourDosesOfCoalPoolTheSecondAspectForOneExistingPhial() {
        var pool = new HashMap<BlockPos3, AlembicSnapshot>();
        var before = List.of(empty(1), empty(2));
        for (int n = 1; n <= 4; n++) {
            var batch = EssentiaBatch.start(before, Map.of("potentia", 2, "ignis", 2), Map.of("potentia", 8), pool);
            assertNotNull(batch);
            var fire = at(1, "ignis", n * 2);
            var power = at(2, "potentia", n * 2);
            assertTrue(batch.observe(List.of(fire, before.get(1))));
            if (n < 4) assertNull(batch.nextDraw(2), "do not spend the jar while power is arriving");
            before = List.of(fire, power);
            assertTrue(batch.observe(before));
            if (n < 4) {
                assertNull(batch.nextDraw(0));
            } else {
                var byproduct = batch.nextDraw(0);
                assertSame(fire, byproduct);
                assertTrue(fitsPhials(byproduct.amount, batch.needsJar(byproduct.aspectTag)));
                batch.drawn(fire, PHIAL_CAPACITY);
                assertSame(power, batch.nextDraw(0));
                batch.drawn(power, 8);
            }
            assertTrue(batch.finished(0));
            batch.savePool(pool);
        }
        assertTrue(pool.isEmpty());
    }

    @Test
    void theLastDoseBottlesEvenASmallRemainderAndASingleBlockedReceiverIsFreed() {
        var yield = Map.of("terra", 2, "ignis", 2);
        var one = EssentiaBatch.start(List.of(empty(1)), yield, SIX, Map.of());
        var fire = at(1, "ignis", 2);
        assertTrue(one.observe(List.of(fire)));
        assertNull(one.nextDraw(2));
        for (int i = 0; i < 60; i++) assertTrue(one.observe(List.of(fire)));
        assertSame(fire, one.nextDraw(2));
        var earth = at(2, "terra", 4);
        var last = EssentiaBatch.start(List.of(fire, earth), yield, SIX, Map.of(fire.pos, fire, earth.pos, earth));
        var remainder = at(1, "ignis", 4);
        assertTrue(last.observe(List.of(remainder, at(2, "terra", 6))));
        assertSame(remainder, last.nextDraw(0));
        assertFalse(fitsPhials(remainder.amount, false));
        assertFalse(last.finished(0));
    }

    @Test
    void freesOneReceiverForAnotherAspectButDoesNotSplitWhileFurnaceStillTransferring() {
        var batch = EssentiaBatch.start(List.of(empty(1)), Map.of("terra", 2, "aer", 3), SIX, Map.of());
        assertNotNull(batch);
        assertTrue(batch.observe(List.of(at(1, "terra", 1))));
        assertNull(batch.nextDraw(4));
        var earth = at(1, "terra", 2);
        assertTrue(batch.observe(List.of(earth)));
        for (int i = 0; i < 59; i++) {
            assertTrue(batch.observe(List.of(earth)));
            assertNull(batch.nextDraw(3));
        }
        assertTrue(batch.observe(List.of(earth)));
        assertSame(earth, batch.nextDraw(3));
        batch.drawn(earth, 2);
        var air = at(1, "aer", 3);
        assertTrue(batch.observe(List.of(air)));
        assertSame(air, batch.nextDraw(0));
        assertFalse(batch.needsJar("aer"));
        batch.drawn(air, 3);
        assertTrue(batch.finished(0));
    }

    @Test
    void recoversTheWholeByproductBeforeCompletingTheDose() {
        var batch = EssentiaBatch.start(List.of(empty(1), empty(2)), Map.of("terra", 6, "aer", 9), SIX, Map.of());
        var main = at(1, "terra", 6);
        var side = at(2, "aer", 9);
        assertTrue(batch.observe(List.of(main, side)));
        assertSame(side, batch.nextDraw(0));
        batch.drawn(side, 3);
        assertEquals(6, batch.nextDraw(0).amount);
        batch.drawn(batch.nextDraw(0), 6);
        assertSame(main, batch.nextDraw(0));
        batch.drawn(main, 6);
        assertFalse(batch.finished(1));
        assertTrue(batch.finished(0));
    }

    @Test
    void aFiftyPointDoseMayTakeOverTwoThousandTicksAndNeedsTwoDraws() {
        var required = Map.of("terra", 50);
        var batch = EssentiaBatch.start(List.of(empty(1)), required, required, Map.of());
        int amount = 0;
        for (int generated = 1; generated <= 50; generated++) {
            amount++;
            var now = at(1, "terra", amount);
            for (int t = 0; t < 40; t++) assertTrue(batch.observe(List.of(now)));
            assertFalse(batch.timedOut());
            if (generated == 32 || generated == 50) {
                assertSame(now, batch.nextDraw(50 - generated));
                batch.drawn(now, amount);
                amount = 0;
            } else assertNull(batch.nextDraw(50 - generated));
        }
        assertTrue(batch.finished(0));
    }

    @Test
    void externalChangesAndMissingOutputsCannotBeCredited() {
        var batch = EssentiaBatch.start(List.of(empty(1)), SIX, SIX, Map.of());
        assertFalse(batch.observe(List.of(at(1, "aqua", 1))));
        assertFalse(batch.observe(List.of(at(1, "terra", 7))));
        assertTrue(batch.observe(List.of(at(1, "terra", 3))));
        assertFalse(batch.observe(List.of(at(1, "terra", 2))));
        assertFalse(batch.observe(List.of()));
        assertFalse(batch.finished(0));
        for (int i = 0; i <= 720; i++) assertTrue(batch.observe(List.of(at(1, "terra", 3))));
        assertTrue(batch.timedOut());
    }

    @Test
    void phialsAlwaysTakeEightAndAnOrdinaryJarStopsAtSixtyFour() {
        var phial = new Vessel(0, true, 0);
        assertEquals(0, phial.transfer(7));
        assertEquals(8, phial.transfer(13));
        assertTrue(fitsPhials(16, false));
        assertFalse(fitsPhials(16, true));
        assertFalse(fitsPhials(9, false));
        assertEquals(1, new Vessel(0, false, 63).transfer(14));
        assertEquals(2, new Vessel(0, false, 0).transfer(2));
        assertEquals("Thaumcraft:ItemEssence", PHIAL.registryId);
        assertEquals("Thaumcraft:blockJar", JAR.registryId);
        assertEquals(0, PHIAL.meta);
        assertEquals(0, JAR.meta);
    }

    @Test
    void choosingAPhialFirstAvoidsOrphaningARemainderThatWouldNeedANewJar() {
        assertTrue(phialBeforeRefill(8, false, 1));
        assertTrue(phialBeforeRefill(10, false, 3));
        assertTrue(phialBeforeRefill(18, false, 2));
        assertFalse(phialBeforeRefill(10, true, 3));
        assertFalse(phialBeforeRefill(10, false, 10));
        assertFalse(phialBeforeRefill(7, false, 0));
    }

    @Test
    void filtersAndMultipleTagsCannotBeMisreadAsCompatibleContents() {
        var tag = ThaumcraftMagicBridge.buildFilledJarNbtFromSuffix("#jar=terra=5");
        assertEquals(5, singleAspect(tag, "terra"));
        assertEquals(0, singleAspect(tag, "aer"));
        tag.setString("AspectFilter", "aer");
        assertEquals(0, singleAspect(tag, "terra"));
        tag.setString("AspectFilter", "terra");
        assertEquals(5, singleAspect(tag, "terra"));
        tag.getTagList("Aspects", 10).appendTag(new net.minecraft.nbt.NBTTagCompound());
        assertEquals(0, singleAspect(tag, "terra"));
    }

    @Test
    void requiresBothTheEmptyContainerAndSourceDeltasAsWellAsTheCorrectOutputIncrease() {
        var source = at(1, "aer", 8);
        var draw = new Tc4EssentiaRecovery.Draw(source, new Vessel(2, true, 0), 8, 16, 4);
        assertFalse(draw.confirmed(16, 3, empty(1)));
        assertFalse(draw.confirmed(24, 4, empty(1)));
        assertFalse(draw.confirmed(24, 3, source));
        assertFalse(draw.confirmed(24, 3, empty(2)));
        assertTrue(draw.confirmed(24, 3, empty(1)));
        var refill = new Tc4EssentiaRecovery.Draw(source, new Vessel(7, false, 60), 4, 60, 0);
        assertTrue(refill.confirmed(64, 0, at(1, "aer", 4)));
        assertFalse(refill.confirmed(68, 0, empty(1)));
    }

    @Test
    void neverChangesTheSelectedOrderOrAddsDuplicateSupplies() {
        var q = new ProductionQueue();
        int first = q.addNewEntryWithPinnedRecipe(ItemKey.of("minecraft:stone", 0), null, 5, "manual");
        var selected = q.getSelectedEntry();
        String id = Tc4EssentiaSupply.addIndependent(q, JAR, null, 1);
        assertNotNull(id);
        assertEquals(first, q.getSelectedIndex());
        assertSame(selected, q.getSelectedEntry());
        assertEquals(1, q.findByEntryId(id).getCount());
        assertNull(Tc4EssentiaSupply.addIndependent(q, JAR, null, 4));
        assertEquals(2, q.size());
        q.removeByEntryId(id);
        assertSame(selected, q.getSelectedEntry());
        assertEquals(5, selected.getCount());
        assertEquals("manual", selected.getPinnedRecipeOverride());
    }

    @Test
    void refusedDispatchRemovesOnlyItsOwnRowAndReleasesTheController() {
        var q = new ProductionQueue();
        q.addNewEntryWithPinnedRecipe(JAR, null, 9, "held");
        var original = q.getSelectedEntry();
        var supply = new Tc4EssentiaSupply(PHIAL, 3, true);
        assertFalse(supply.startOrder(q, null, 3, index -> {
            assertTrue(supply.waitingForOrder());
            assertEquals(3, q.getEntries().get(index).getCount());
            assertEquals(PHIAL, q.getEntries().get(index).target);
            return false;
        }));
        assertFalse(supply.waitingForOrder());
        assertEquals(List.of(original), q.getEntries());
        assertSame(original, q.getSelectedEntry());
    }

    @Test
    void receiptReleasesTheControllerOnlyAfterTheSupplyOrderLeavesTheQueue() {
        var q = new ProductionQueue();
        var supply = new Tc4EssentiaSupply(PHIAL, 2, true);
        assertTrue(supply.startOrder(q, null, 2, index -> true));
        assertFalse(supply.startOrder(q, null, 2, index -> fail("duplicate start")));
        q.remove(0);
        assertEquals(Status.BUSY, supply.checkDelivery(q, false));
        assertTrue(supply.waitingForOrder());
        assertEquals(Status.READY, supply.checkDelivery(q, true));
        assertFalse(supply.waitingForOrder());
        assertFalse(supply.startOrder(q, null, 2, index -> fail("repeated delivered order")));
    }

    @Test
    void cancellationDoesNotPretendDeliveryAndRetainedJobsAreNotAutoRetried() {
        var q = new ProductionQueue();
        var cancelled = new Tc4EssentiaSupply(PHIAL, 1, true);
        assertTrue(cancelled.startOrder(q, null, 1, index -> true));
        q.remove(0);
        for (int i = 0; i < 20; i++) assertEquals(Status.BUSY, cancelled.checkDelivery(q, false));
        assertFalse(cancelled.waitingForOrder());
        assertFalse(cancelled.startOrder(q, null, 1, index -> fail("repeated cancelled order")));
        var retained = new Tc4EssentiaSupply(PHIAL, 1, true);
        assertTrue(retained.startOrder(q, null, 1, index -> true));
        assertEquals(Status.FAILED, retained.checkDelivery(q, false));
        assertFalse(retained.waitingForOrder());
        assertEquals(1, q.size());
        assertFalse(retained.startOrder(q, null, 1, index -> fail("duplicate retained order")));
    }

    @Test
    void jarMaterialsUseWhatIsCarriedThenOnlyRemainingStockAcrossOreAlternatives() {
        var a = ItemKey.of("minecraft:glass_pane", 0);
        var b = ItemKey.of("test:clear_pane", 1);
        var plate = ItemKey.of("test:rubber_plate", 0);
        var pane = List.of(a, b);
        List<List<ItemKey>> recipe = List.of(pane, List.of(plate), pane, pane, List.of(), pane, pane, pane, pane);
        var plan = Tc4EssentiaJarCraft.plan(recipe, Map.of(b, 1), Map.of(a, 1, b, 2));
        assertArrayEquals(new ItemKey[]{b, plate, b, a, null, b, a, a, a}, plan);
    }
}
