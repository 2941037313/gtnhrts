package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class ReadableStorageCacheTest {
    @Test void detachedAtBothLevelsAndRebuiltOnlyForChangedInputs() {
        var cache = new ReadableStorageCache();
        var pos = new BlockPos3(1, 2, 3);
        var live = new LinkedHashMap<ItemKey, Integer>();
        var key = new ItemKey("test:item", 0);
        live.put(key, 9);
        Consumer<BiConsumer<BlockPos3, Map<ItemKey, Integer>>> visit = sink -> sink.accept(pos, live);
        var original = cache.snapshot(1, 2, pos, visit);
        assertSame(original, cache.snapshot(1, 2, new BlockPos3(1, 2, 3), sink -> fail()));
        assertThrows(UnsupportedOperationException.class, original::clear);
        assertThrows(UnsupportedOperationException.class, original.get(pos)::clear);
        live.clear();
        assertEquals(9, original.get(pos).get(key));
        var changed = cache.snapshot(2, 2, pos, visit);
        assertTrue(changed.get(pos).isEmpty());
        var restricted = cache.snapshot(2, 3, pos, sink -> {});
        assertTrue(restricted.isEmpty());
        assertNotSame(restricted, cache.snapshot(2, 3, null, visit));
    }
}
