package com.gtnhrts.rts.archcore.build.plan;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable material requirement/availability/missing plan projected from P087 only. */
public record MaterialGapPlan(boolean known, Map<ItemKey, Integer> required, Map<ItemKey, Integer> available,
        Map<ItemKey, Integer> missing, List<MaterialGap> gaps, List<ProductionNeed> productionNeeds) {
    public MaterialGapPlan {
        required = itemMap(required, "required");
        available = itemMap(available, "available");
        missing = itemMap(missing, "missing");
        Objects.requireNonNull(gaps, "gaps");
        Objects.requireNonNull(productionNeeds, "productionNeeds");
        List<MaterialGap> gapCopy = new ArrayList<>(gaps);
        gapCopy.sort(Comparator.comparing((MaterialGap gap) -> gap.key().canonical()));
        List<ProductionNeed> needCopy = new ArrayList<>(productionNeeds);
        needCopy.sort(Comparator.comparing((ProductionNeed need) -> need.key().canonical()));
        if (!known && (!gapCopy.isEmpty() || !needCopy.isEmpty()))
            throw new IllegalArgumentException("unknown material must not carry gaps or production needs");
        for (MaterialGap gap : gapCopy) {
            if (missing.getOrDefault(gap.key(), 0) != gap.missing()
                    || required.getOrDefault(gap.key(), 0) != gap.required()
                    || available.getOrDefault(gap.key(), 0) != gap.available())
                throw new IllegalArgumentException("material gap must match projection maps");
        }
        for (ProductionNeed need : needCopy) {
            if (!missing.containsKey(need.key()) || missing.getOrDefault(need.key(), 0) != need.amount())
                throw new IllegalArgumentException("production need must equal missing amount");
        }
        gaps = List.copyOf(gapCopy);
        productionNeeds = List.copyOf(needCopy);
    }

    private static Map<ItemKey, Integer> itemMap(Map<ItemKey, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        List<ItemKey> keys = new ArrayList<>(source.keySet());
        keys.sort(Comparator.comparing(ItemKey::canonical));
        LinkedHashMap<ItemKey, Integer> copy = new LinkedHashMap<>();
        for (ItemKey key : keys) {
            Objects.requireNonNull(key, name + " key");
            Integer amount = Objects.requireNonNull(source.get(key), name + " amount");
            if (amount < 0) throw new IllegalArgumentException(name + " amounts must be >= 0");
            copy.put(key, amount);
        }
        return Collections.unmodifiableMap(copy);
    }
}
