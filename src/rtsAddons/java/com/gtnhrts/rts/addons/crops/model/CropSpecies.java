package com.gtnhrts.rts.addons.crops.model;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Immutable crop species entry. Seeds/products are canonical {@link ItemKey}s supplied by the
 * normalized P030 identity layer; a name key is only a localization key and never an identity.
 */
public final class CropSpecies {

    private static final Pattern NAME_KEY = Pattern.compile("[a-z][a-z0-9_]*(?:\\.[a-z0-9_]+)+");
    private static final Pattern SOURCE_ID = Pattern.compile("[a-z0-9_][a-z0-9_.-]{0,63}");

    private final CropSpeciesId id;
    private final String nameKey;
    private final CropTier tier;
    private final CropStats stats;
    private final Set<ItemKey> seedKeys;
    private final Set<ItemKey> productKeys;
    private final CropRequirement requirement;
    private final String sourceId;
    private final String sourceVersion;

    public CropSpecies(CropSpeciesId id, String nameKey, CropTier tier, CropStats stats,
            Collection<ItemKey> seedKeys, Collection<ItemKey> productKeys, CropRequirement requirement,
            String sourceId, String sourceVersion) {
        this.id = Objects.requireNonNull(id, "id");
        this.nameKey = Objects.requireNonNull(nameKey, "nameKey");
        if (nameKey.length() > 128 || !NAME_KEY.matcher(nameKey).matches()) {
            throw new IllegalArgumentException("nameKey must be a localization key, not a display name");
        }
        this.tier = Objects.requireNonNull(tier, "tier");
        this.stats = Objects.requireNonNull(stats, "stats");
        this.seedKeys = normalizeKeys(seedKeys, "seedKeys");
        this.productKeys = normalizeKeys(productKeys, "productKeys");
        this.requirement = Objects.requireNonNull(requirement, "requirement");
        this.sourceId = validateSourceId(sourceId);
        this.sourceVersion = validateSourceVersion(sourceVersion);
    }

    private static Set<ItemKey> normalizeKeys(Collection<ItemKey> keys, String label) {
        Objects.requireNonNull(keys, label);
        if (keys.isEmpty()) {
            throw new IllegalArgumentException(label + " must not be empty");
        }
        if (keys.size() > 256) {
            throw new IllegalArgumentException(label + " exceeds 256 entries");
        }
        List<ItemKey> sorted = new ArrayList<>();
        Set<ItemKey> seen = new LinkedHashSet<>();
        for (ItemKey key : keys) {
            ItemKey present = Objects.requireNonNull(key, label + " entry");
            if (!seen.add(present)) {
                throw new IllegalArgumentException("duplicate " + label + " entry: " + present.canonical());
            }
            sorted.add(present);
        }
        sorted.sort((left, right) -> left.canonical().compareTo(right.canonical()));
        return Collections.unmodifiableSet(new LinkedHashSet<>(sorted));
    }

    static String validateSourceId(String sourceId) {
        Objects.requireNonNull(sourceId, "sourceId");
        if (!SOURCE_ID.matcher(sourceId).matches()) {
            throw new IllegalArgumentException("invalid sourceId");
        }
        return sourceId;
    }

    static String validateSourceVersion(String sourceVersion) {
        Objects.requireNonNull(sourceVersion, "sourceVersion");
        if (sourceVersion.isEmpty() || sourceVersion.length() > 64) {
            throw new IllegalArgumentException("sourceVersion must be 1..64 characters");
        }
        for (int i = 0; i < sourceVersion.length(); i++) {
            char c = sourceVersion.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                throw new IllegalArgumentException("sourceVersion must not contain control characters");
            }
        }
        return sourceVersion;
    }

    public CropSpeciesId id() {
        return id;
    }

    public String nameKey() {
        return nameKey;
    }

    public CropTier tier() {
        return tier;
    }

    public CropStats stats() {
        return stats;
    }

    public Set<ItemKey> seedKeys() {
        return seedKeys;
    }

    public Set<ItemKey> productKeys() {
        return productKeys;
    }

    public CropRequirement requirement() {
        return requirement;
    }

    public String sourceId() {
        return sourceId;
    }

    public String sourceVersion() {
        return sourceVersion;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof CropSpecies species)) {
            return false;
        }
        return id.equals(species.id) && nameKey.equals(species.nameKey) && tier.equals(species.tier)
                && stats.equals(species.stats) && seedKeys.equals(species.seedKeys)
                && productKeys.equals(species.productKeys) && requirement.equals(species.requirement)
                && sourceId.equals(species.sourceId) && sourceVersion.equals(species.sourceVersion);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, nameKey, tier, stats, seedKeys, productKeys, requirement, sourceId, sourceVersion);
    }

    @Override
    public String toString() {
        return "CropSpecies[" + id.canonical() + "@" + sourceId + ":" + sourceVersion + "]";
    }
}
