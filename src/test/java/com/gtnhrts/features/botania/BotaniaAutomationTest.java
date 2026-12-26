package com.gtnhrts.features.botania;

import com.gtnhrts.api.ui.BotaniaUiApi;
import com.gtnhrts.compat.botania.BotaniaBridge;
import com.gtnhrts.compat.botania.BotaniaBridge.Catalyst;
import com.gtnhrts.compat.botania.BotaniaBridge.Kind;
import com.gtnhrts.features.botania.PureDaisyCycle.Ownership;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BotaniaAutomationTest {
    private static final ItemKey WHITE = ItemKey.of("Botania:petal", 0);
    private static final ItemKey RED = ItemKey.of("Botania:petal", 14);
    private static final ItemKey ANY = ItemKey.of("Botania:petal", ItemKey.WILDCARD_META);
    private static final ItemKey STONE = ItemKey.of("minecraft:stone", 0);

    @Test
    void optionalBridgeAndIdleControlsNeedNeitherLoaderNorWorld() {
        var facade = BotaniaUiApi.get();
        assertEquals(Set.of(Kind.APOTHECARY, Kind.MANA_POOL, Kind.RUNIC_ALTAR, Kind.TERRA_PLATE, Kind.PURE_DAISY),
                Set.of(Kind.values()));
        assertFalse(facade.getStatus().active);
        assertFalse(facade.getStatus().paused);
        assertTrue(facade.pause().ok);
        assertTrue(facade.stop().ok);
        assertEquals("IDLE", facade.getStatus().phase);
        assertTrue(BotaniaBridge.scanPermitted(null, Kind.APOTHECARY).isEmpty());
        assertNull(BotaniaBridge.readStation(null, null, Kind.MANA_POOL));
        if (!BotaniaBridge.isAvailable()) {
            assertDoesNotThrow(BotaniaBridge::prepareRecipeIdentities);
            for (var kind : Kind.values()) assertTrue(facade.getRecipes(kind).isEmpty());
        }
    }

    @Test
    void wildcardReleasesAnExactPetalToAnotherSlotAndCountsEachCopy() {
        var needs = List.of(List.of(ANY), List.of(RED), List.of(RED), List.of(WHITE));
        var carried = Map.of(RED, 1, WHITE, 1);
        var selected = BotaniaPlan.select(needs, Map.of(RED, 2, WHITE, 2), carried);
        assertTrue(selected.complete());
        assertEquals(List.of(WHITE, RED, RED, WHITE), selected.items());
        assertEquals(Map.of(WHITE, 1, RED, 1), selected.deficits(carried));
        assertFalse(BotaniaPlan.select(needs, Map.of(WHITE, 3, RED, 1), carried).complete());
    }

    @Test
    void scarceSpecificItemCanDisplaceAChainOfOtherAssignments() {
        var slots = List.of(List.of(WHITE, RED), List.of(RED, STONE), List.of(WHITE));
        var capacity = Map.of(WHITE, 2, RED, 1, STONE, 1);
        var carried = Map.of(WHITE, 2, RED, 1);
        assertEquals(Map.of(), BotaniaPlan.select(slots, capacity, carried).deficits(carried));
        assertEquals(List.of(RED, STONE, WHITE),
                BotaniaPlan.select(slots, Map.of(WHITE, 1, RED, 1, STONE, 1), carried).items());
    }

    @Test
    void matchingAgreesWithExhaustiveSmallInventories() {
        Random random = new Random(106031L);
        var keys = List.of(WHITE, RED, STONE, ItemKey.of("Botania:rune", 8));
        for (int sample = 0; sample < 800; sample++) {
            var stock = new HashMap<ItemKey, Integer>();
            for (var item : keys) stock.put(item, random.nextInt(3));
            var needs = new ArrayList<List<ItemKey>>();
            int slots = 1 + random.nextInt(7);
            for (int j = 0; j < slots; j++) {
                var slot = new ArrayList<ItemKey>();
                for (ItemKey item : keys) if (random.nextBoolean()) slot.add(item);
                if (slot.isEmpty()) slot.add(ANY);
                needs.add(slot);
            }
            var carried = new HashMap<ItemKey, Integer>();
            for (var item : keys) carried.put(item, random.nextInt(stock.get(item) + 1));
            var plan = BotaniaPlan.select(needs, stock, carried);
            assertEquals(exhaustive(needs, new HashMap<>(stock), 0), plan.complete());
            if (plan.complete()) {
                assertTrue(plan.deficits(stock).isEmpty());
                if (exhaustive(needs, new HashMap<>(carried), 0)) assertTrue(plan.deficits(carried).isEmpty());
                for (int i = 0; i < slots; i++) assertTrue(needs.get(i).stream().anyMatch(plan.items().get(i)::matches));
            }
        }
    }

    private static boolean exhaustive(List<List<ItemKey>> slots, Map<ItemKey, Integer> stock, int i) {
        if (i == slots.size()) return true;
        for (var item : stock.keySet()) {
            int count = stock.get(item);
            if (count == 0 || slots.get(i).stream().noneMatch(item::matches)) continue;
            stock.put(item, count - 1);
            if (exhaustive(slots, stock, i + 1)) return true;
            stock.put(item, count);
        }
        return false;
    }

    @Test
    void exactFlowerVariantsAndNamedAlternativesDoNotAlias() {
        ItemKey pure = ItemKey.of("Botania:specialFlower#nbt=purity", 0);
        ItemKey day = ItemKey.of("Botania:specialFlower#nbt=day", 0);
        assertFalse(accepts(pure, day));
        assertFalse(accepts(pure, ItemKey.of("Botania:specialFlower", 0)));
        assertFalse(accepts(ItemKey.of("TConstruct:hammer#tic=2,5", 0), ItemKey.of("TConstruct:hammer", 0)));
        assertTrue(accepts(pure, pure));
    }

    private static boolean accepts(ItemKey available, ItemKey required) {
        return BotaniaPlan.select(List.of(List.of(required)), Map.of(available, 1), Map.of()).complete();
    }

    @Test
    void missingOneIngredientDoesNotTriggerRedundantWithdrawalsOfLocalAlternatives() {
        var needs = List.of(List.of(ANY), List.of(ANY), List.of(STONE));
        var local = Map.of(WHITE, 1, RED, 1);
        var plan = BotaniaPlan.select(needs, Map.of(WHITE, 4, RED, 4, STONE, 9), local);
        assertEquals(Map.of(STONE, 1), plan.deficits(local));
    }

    @Test
    void catalystPreconditionsMatchPoolBehavior() {
        for (Catalyst state : Catalyst.values()) {
            assertTrue(state.allows(Catalyst.NONE));
            assertEquals(state == Catalyst.ALCHEMY, state.allows(Catalyst.ALCHEMY));
            assertEquals(state == Catalyst.CONJURATION, state.allows(Catalyst.CONJURATION));
        }
    }

    @Test
    void returnedInputsAndExistingItemsAreNotNewOutput() {
        assertEquals(1, BotaniaPlan.netOutput(RED, 2, List.of(RED)));
        assertEquals(0, BotaniaPlan.netOutput(RED, 1, List.of(RED)));
        assertEquals(2, BotaniaPlan.netOutput(RED, 2, List.of(WHITE)));
        assertEquals(0, BotaniaPlan.confirmedGain(10, 10, 1, true, true));
        assertEquals(0, BotaniaPlan.confirmedGain(10, 11, 2, true, true));
        assertEquals(0, BotaniaPlan.confirmedGain(10, 12, 2, false, true));
        assertEquals(0, BotaniaPlan.confirmedGain(10, 12, 2, true, false));
        assertEquals(2, BotaniaPlan.confirmedGain(10, 12, 2, true, true));
        assertEquals(2, BotaniaPlan.confirmedGain(10, 50, 2, true, true));
    }

    @Test
    void daisyOnlyOwnsPaidAndObservedInputsAndLosesOwnershipPermanently() {
        assertEquals(Ownership.UNCONFIRMED, Ownership.UNCONFIRMED.observe(false, true, false));
        assertEquals(Ownership.UNCONFIRMED, Ownership.UNCONFIRMED.observe(true, false, true));
        var planted = Ownership.UNCONFIRMED.observe(true, true, false);
        assertEquals(Ownership.PLANTED, planted);
        var ripe = planted.observe(true, false, true);
        assertEquals(Ownership.PURIFIED, ripe);
        assertEquals(Ownership.LOST, planted.observe(true, false, false));
        assertEquals(Ownership.LOST, ripe.observe(true, true, false));
        assertEquals(Ownership.LOST, Ownership.LOST.observe(true, false, true));
    }

    @Test
    void daisyNeverIncludesItsOwnCellOrAnotherLayer() {
        BlockPos3 flower = new BlockPos3(-16, 72, 31);
        var sites = PureDaisyCycle.neighbors(flower);
        assertEquals(8, Set.copyOf(sites).size());
        for (var pos : sites) {
            assertEquals(flower.y, pos.y);
            assertTrue(pos.distSq(flower) == 1 || pos.distSq(flower) == 2);
        }
    }

    @Test
    void waterRequiresASealedBasinAndCannotBePlacedInAnEvaporatingDimension() {
        assertTrue(PureDaisyCycle.safeBasin(false, true, 4));
        assertFalse(PureDaisyCycle.safeBasin(true, true, 4));
        assertFalse(PureDaisyCycle.safeBasin(false, false, 4));
        for (int walls = 0; walls < 4; walls++)
            assertFalse(PureDaisyCycle.safeBasin(false, true, walls));
    }

    @Test
    void snowAndPackedIceCannotFallBackToAnUnsafeOrUnsuitableTool() {
        assertTrue(SilkHarvest.suitable(1, true, false, true));
        assertFalse(SilkHarvest.suitable(0, true, false, true));
        assertFalse(SilkHarvest.suitable(1, false, false, true));
        assertFalse(SilkHarvest.suitable(1, true, true, true));
        assertFalse(SilkHarvest.suitable(1, true, false, false));
    }

    @Test
    void nearTheAltarAndPoolThrowAtDifferentAngles() {
        float altar = BotaniaMovement.pitch(1.0, 1.32 - 1.25);
        float pool = BotaniaMovement.pitch(1.0, 1.32 - 0.50);
        assertTrue(altar < pool && altar >= -20 && pool <= 90);
        assertTrue(BotaniaMovement.pitch(0, 1.32) > 87);
        assertTrue(BotaniaMovement.pitch(1.4, 0.82) < pool);
    }

    @Test
    void plateStandExcludesTheWholePickupBoxIncludingDiagonalCorners() {
        var plate = BotaniaMovement.Approach.PLATE;
        assertFalse(BotaniaMovement.suitable(plate, 1.3, 0, -1.3));
        assertFalse(BotaniaMovement.suitable(plate, 0, 0, 1.0));
        assertTrue(BotaniaMovement.suitable(plate, 2.0, 0, -1.0));
    }
}
