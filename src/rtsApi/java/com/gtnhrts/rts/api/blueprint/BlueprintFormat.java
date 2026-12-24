package com.gtnhrts.rts.api.blueprint;

/**
 * Blueprint serialization formats. R2 JSON and vanilla NBT are export targets; the other formats
 * are import-only. Unsupported formats are reported as {@code RTS-BLD-008}.
 */
public enum BlueprintFormat {
    R2_JSON,
    VANILLA_NBT,
    SPONGE_SCHEM,
    LITEMATIC,
    BUILDING_GADGETS_JSON
}
