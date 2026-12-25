package com.gtnhrts.rts.addons.crops.plan;

import com.gtnhrts.rts.addons.crops.model.CropSpeciesId;
import com.gtnhrts.rts.addons.crops.model.CropStats;
import java.util.Objects;

/** Public parent reference used in a planned round; identity beyond species/stats is not exposed. */
public record CropPlantRef(CropSpeciesId species, CropStats stats) {
    public CropPlantRef {
        Objects.requireNonNull(species, "species");
        Objects.requireNonNull(stats, "stats");
    }
}
