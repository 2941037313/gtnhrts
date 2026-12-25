package com.gtnhrts.rts.addons.bees.model;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Objects;

/**
 * One observed bee unit. {@code species == null} explicitly means UNKNOWN identity: the original
 * {@link ItemKey} is retained and the unit is never guessed into a species, route or stock count.
 */
public record BeeUnit(ItemKey itemKey, BeeSpeciesId species, BeeUnitKind kind, BeeGenome traits, BeeEvidence evidence) {

    public BeeUnit {
        Objects.requireNonNull(itemKey, "itemKey");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(traits, "traits");
        Objects.requireNonNull(evidence, "evidence");
    }

    public static BeeUnit identified(ItemKey itemKey, BeeSpeciesId species, BeeUnitKind kind,
            BeeGenome traits, BeeEvidence evidence) {
        Objects.requireNonNull(species, "species");
        return new BeeUnit(itemKey, species, kind, traits, evidence);
    }

    public static BeeUnit unknownSpecies(ItemKey itemKey, BeeUnitKind kind, BeeGenome traits, BeeEvidence evidence) {
        return new BeeUnit(itemKey, null, kind, traits, evidence);
    }

    public boolean identityKnown() {
        return species != null;
    }

    /** Only CONFIRMED/OBSERVED evidence may back stock, routing or protection decisions. */
    public boolean actionable() {
        return evidence.actionable();
    }

    public BeeUnit withEvidence(BeeEvidence replacement) {
        return new BeeUnit(itemKey, species, kind, traits, replacement);
    }

    public BeeUnit withTraits(BeeGenome replacement) {
        return new BeeUnit(itemKey, species, kind, replacement, evidence);
    }
}
