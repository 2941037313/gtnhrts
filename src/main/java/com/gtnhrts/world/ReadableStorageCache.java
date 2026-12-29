package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** One detached projection, in selection order. Callers can retain it across later observations. */
final class ReadableStorageCache {
    private int storageRevision, accessRevision;
    private BlockPos3 feet;
    private Map<BlockPos3, Map<ItemKey, Integer>> contents;

    void clear() { contents = null; }

    Map<BlockPos3, Map<ItemKey, Integer>> snapshot(int storage, int access, BlockPos3 at,
            Consumer<BiConsumer<BlockPos3, Map<ItemKey, Integer>>> project) {
        if (contents != null && storage == storageRevision && access == accessRevision && Objects.equals(at, feet))
            return contents;
        var copy = new LinkedHashMap<BlockPos3, Map<ItemKey, Integer>>();
        project.accept((pos, items) -> copy.put(pos, Collections.unmodifiableMap(new LinkedHashMap<>(items))));
        contents = Collections.unmodifiableMap(copy);
        feet = at;
        storageRevision = storage;
        accessRevision = access;
        return contents;
    }
}
