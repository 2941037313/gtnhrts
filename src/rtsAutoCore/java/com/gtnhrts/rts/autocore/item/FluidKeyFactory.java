package com.gtnhrts.rts.autocore.item;

import com.gtnhrts.rts.api.resource.FluidKey;
import java.util.regex.Pattern;

/** Stateless validated FluidKey construction; amount/container never participate in identity. */
public final class FluidKeyFactory {

    private static final Pattern FLUID_NAME = Pattern.compile("[a-z0-9_.-]+(:[a-z0-9_./-]+)?");

    public static FluidKey fluid(String fluidName, NbtNode rawNbt) {
        if (fluidName == null || !FLUID_NAME.matcher(fluidName).matches()) {
            throw new ItemIdentityException(ItemIdentityException.UNKNOWN_OR_INVALID, "unknown-fluid");
        }
        String normalized = rawNbt == null ? "" : new CanonicalNbtText().write(new NbtNormalizer().normalize(rawNbt));
        return FluidKey.of(fluidName, normalized);
    }

    public static FluidKey fluid(String fluidName, CanonicalNbt normalizedNbt) {
        if (fluidName == null || !FLUID_NAME.matcher(fluidName).matches()) {
            throw new ItemIdentityException(ItemIdentityException.UNKNOWN_OR_INVALID, "unknown-fluid");
        }
        return FluidKey.of(fluidName, normalizedNbt == null ? "" : new CanonicalNbtText().write(normalizedNbt));
    }
}
