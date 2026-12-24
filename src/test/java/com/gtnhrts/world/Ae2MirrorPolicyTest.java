package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.gtnhrts.world.Ae2MirrorPolicy.*;

class Ae2MirrorPolicyTest {
    private final BlockPos3 a = new BlockPos3(5, 1, 0), b = a.offset(1,0,0), c = a.offset(2,0,0);
    private final ItemKey ore = ItemKey.of("test:ore"), tin = ItemKey.of("test:tin");

    @Test void knownGridsAreDistinctEvenForEqualStockAndEqualLookingIds() {
        var first = new String("same");
        var second = new String("same");
        var stock = Map.of(ore, 32);
        assertEquals(Map.of(a, stock, b, stock), select(List.of(
                new View(a, first, 1, stock), new View(b, second, 1, stock)), Map.of(), (p,k) -> true));
    }

    @Test void latestSampleWinsAndOnlyExhaustedItemsSwitchToAPeer() {
        Object grid = new Object();
        var one = new View(a, grid, 10, Map.of(ore, 600, tin, 1));
        var two = new View(b, grid, 11, Map.of(ore, 12, tin, 4));
        assertEquals(Map.of(b, two.items()), select(List.of(one, two), Map.of(), (p,k) -> true));
        var skip = Map.of(ore, Set.of(b));
        assertEquals(Map.of(a, Map.of(ore, 12), b, Map.of(tin, 4)),
                select(List.of(one, two), skip, (p,k) -> true));
        assertEquals(Map.of(b, Map.of(tin, 4)), select(List.of(one, two), skip, (p,k) -> !p.equals(a)));
        assertTrue(select(List.of(one, two, new View(c, grid, 12, Map.of())), Map.of(), (p,k) -> true).isEmpty());
    }

    @Test void unknownNetworksContributeDistinctRowsAndRemainAvailableAsFallbacks() {
        var one = new View(a, null, 1, Map.of(ore, 32, tin, 8));
        var two = new View(b, null, 2, Map.of(ore, 31));
        var known = new View(c, new Object(), 1, Map.of(tin, 7));
        assertEquals(Map.of(a, Map.of(tin, 8), b, Map.of(ore, 31)),
                select(List.of(one, two), Map.of(), (p,k) -> true));
        assertEquals(Map.of(c, Map.of(tin, 7), a, Map.of(ore, 32)),
                select(List.of(one, two, known), Map.of(ore, Set.of(b)), (p,k) -> true));
        assertEquals(Map.of(tin, 8, ore, 32), one.items());
    }
}
