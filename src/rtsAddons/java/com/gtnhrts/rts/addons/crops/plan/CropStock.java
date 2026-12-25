package com.gtnhrts.rts.addons.crops.plan;

import com.gtnhrts.rts.addons.crops.model.CropSpeciesId;
import com.gtnhrts.rts.addons.crops.model.CropStats;
import java.util.List;
import java.util.Objects;

/**
 * Accessible crop material only (never seed-bank history). Each seed/plant/parent unit is counted
 * once; the planner may assign a unit to at most one round action and never silently clones it.
 */
public record CropStock(List<Seed> seeds, List<Plant> plants, List<Parent> parents) {
    public CropStock {
        seeds = validCopy(seeds, "seeds");
        plants = validCopy(plants, "plants");
        parents = validCopy(parents, "parents");
    }

    private static <T extends Counted> List<T> validCopy(List<T> values, String name) {
        Objects.requireNonNull(values, name);
        List<T> copy = List.copyOf(values);
        if (copy.size() > 4096) {
            throw new IllegalArgumentException("too many stock lots");
        }
        return copy;
    }

    public static CropStock empty() {
        return new CropStock(List.of(), List.of(), List.of());
    }

    public interface Counted {
        int count();
    }

    public record Seed(CropSpeciesId species, CropStats stats, int count) implements Counted {
        public Seed {
            Objects.requireNonNull(species, "species");
            Objects.requireNonNull(stats, "stats");
            if (count < 1 || count > 10_000) throw new IllegalArgumentException("seed count out of range");
        }
    }

    public record Plant(CropSpeciesId species, CropStats stats, int count) implements Counted {
        public Plant {
            Objects.requireNonNull(species, "species");
            Objects.requireNonNull(stats, "stats");
            if (count < 1 || count > 10_000) throw new IllegalArgumentException("plant count out of range");
        }
    }

    public record Parent(CropSpeciesId species, CropStats stats, int count) implements Counted {
        public Parent {
            Objects.requireNonNull(species, "species");
            Objects.requireNonNull(stats, "stats");
            if (count < 1 || count > 10_000) throw new IllegalArgumentException("parent count out of range");
        }
    }
}
