package com.gtnhrts.rts.addons.crops.model;

import java.util.Objects;

/**
 * One local grid cell. CROP cells require a canonical species id; WATER and UNUSED cells carry
 * no species. Coordinates may be out of range during raw construction so that the validator can
 * report the structural issue instead of crashing evaluation.
 */
public record FieldCell(int localX, int localZ, Role role, CropSpeciesId species) {

    public enum Role {
        CROP,
        WATER,
        UNUSED
    }

    public FieldCell {
        Objects.requireNonNull(role, "role");
        if (role == Role.CROP) {
            Objects.requireNonNull(species, "CROP cell requires a species");
        } else if (species != null) {
            throw new IllegalArgumentException("only CROP cells may carry a species");
        }
    }

    public static FieldCell crop(int localX, int localZ, CropSpeciesId species) {
        return new FieldCell(localX, localZ, Role.CROP, species);
    }

    public static FieldCell water(int localX, int localZ) {
        return new FieldCell(localX, localZ, Role.WATER, null);
    }

    public static FieldCell unused(int localX, int localZ) {
        return new FieldCell(localX, localZ, Role.UNUSED, null);
    }
}
