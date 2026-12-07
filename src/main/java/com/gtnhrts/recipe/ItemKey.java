package com.gtnhrts.recipe;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Pure, immutable item or fluid identity decoupled from Minecraft's ItemStack/FluidStack so the production planner
 * can run deterministically both in-game and in headless JUnit tests.
 * Fluids use {@code registryId = "fluid:<fluidName>"} with quantities measured in millibuckets (mB / L).
 */
public final class ItemKey {
    public static final int WILDCARD_META = 32767;
    public static final String FLUID_PREFIX = "fluid:";
    /** Virtual fluid key for molten metals/liquids inside a Tinkers' Construct Smeltery (never bottled in GT cells). */
    public static final String SMELTERY_FLUID_PREFIX = "ticfluid:";

    private static final byte KIND_SOLID = 0;
    private static final byte KIND_FLUID = 1;
    private static final byte KIND_SMELTERY_FLUID = 2;

    public final String registryId;
    public final int meta;
    public final String displayName;
    public final Set<String> oreTags;

    private final int cachedHash;
    private final byte kind;
    private final String fluidName;
    private final String canonicalKey;

    public ItemKey(String registryId, int meta) {
        this(registryId, meta,
                registryId != null && meta != 0 && meta != WILDCARD_META ? (registryId + ":" + meta) : registryId,
                Collections.emptySet(), true);
    }

    public ItemKey(String registryId, int meta, String displayName, Set<String> oreTags) {
        this(registryId, meta, displayName,
                oreTags == null || oreTags.isEmpty()
                        ? Collections.emptySet()
                        : Collections.unmodifiableSet(new LinkedHashSet<>(oreTags)),
                true);
    }

    /** Package-private constructor accepting an already-unmodifiable {@code oreTags} set from {@link ItemKeyAdapter}. */
    ItemKey(String registryId, int meta, String displayName, Set<String> trustedImmutableOreTags, boolean trusted) {
        this.registryId = Objects.requireNonNull(registryId, "registryId");
        this.meta = meta;
        this.displayName = displayName == null || displayName.isEmpty() ? registryId : displayName;
        this.oreTags = trustedImmutableOreTags == null ? Collections.emptySet() : trustedImmutableOreTags;
        this.cachedHash = 31 * this.registryId.hashCode() + this.meta;
        if (this.registryId.startsWith(FLUID_PREFIX)) {
            this.kind = KIND_FLUID;
            this.fluidName = this.registryId.substring(FLUID_PREFIX.length());
        } else if (this.registryId.startsWith(SMELTERY_FLUID_PREFIX)) {
            this.kind = KIND_SMELTERY_FLUID;
            this.fluidName = this.registryId.substring(SMELTERY_FLUID_PREFIX.length());
        } else {
            this.kind = KIND_SOLID;
            this.fluidName = null;
        }
        this.canonicalKey = this.registryId + "@" + this.meta;
    }

    public static ItemKey of(String registryId, int meta, String displayName) {
        return new ItemKey(registryId, meta, displayName, Collections.emptySet(), true);
    }

    public static ItemKey of(String registryId, int meta) {
        return new ItemKey(registryId, meta);
    }

    public static ItemKey of(String registryId) {
        return new ItemKey(registryId, 0);
    }

    public static ItemKey fluid(String fluidName, String displayName) {
        String norm = Objects.requireNonNull(fluidName, "fluidName").toLowerCase(Locale.ROOT);
        return new ItemKey(FLUID_PREFIX + norm, 0,
                displayName != null && !displayName.isEmpty() ? displayName : fluidName,
                Collections.emptySet(), true);
    }

    public static ItemKey fluid(String fluidName) {
        return fluid(fluidName, fluidName);
    }

    public boolean isFluid() {
        return kind == KIND_FLUID;
    }

    public String getFluidName() {
        return kind == KIND_FLUID ? fluidName : null;
    }

    public static ItemKey smelteryFluid(String fluidName, String displayName) {
        String norm = Objects.requireNonNull(fluidName, "fluidName").toLowerCase(Locale.ROOT);
        return new ItemKey(SMELTERY_FLUID_PREFIX + norm, 0,
                displayName != null && !displayName.isEmpty() ? displayName : fluidName,
                Collections.emptySet(), true);
    }

    public static ItemKey smelteryFluid(String fluidName) {
        return smelteryFluid(fluidName, fluidName);
    }

    public boolean isSmelteryFluid() {
        return kind == KIND_SMELTERY_FLUID;
    }

    public String getSmelteryFluidName() {
        return kind == KIND_SMELTERY_FLUID ? fluidName : null;
    }

    /**
     * Checks whether this concrete item satisfies {@code pattern} (supporting wildcard metadata).
     */
    public boolean matches(ItemKey pattern) {
        if (pattern == null) return false;
        if (this == pattern) return true;
        if (pattern.meta != WILDCARD_META && this.meta != WILDCARD_META) {
            if (this.meta != pattern.meta || this.cachedHash != pattern.cachedHash) return false;
        }
        return this.registryId.equals(pattern.registryId);
    }

    public boolean hasOreTag(String tag) {
        return oreTags.contains(tag);
    }

    public String canonicalKey() {
        return canonicalKey;
    }

    public static ItemKey fromCanonicalKey(String canonical) {
        if (canonical == null || canonical.isEmpty()) return null;
        int at = canonical.lastIndexOf('@');
        if (at <= 0) return of(canonical, 0);
        String reg = canonical.substring(0, at);
        int m = 0;
        try {
            m = Integer.parseInt(canonical.substring(at + 1));
        } catch (NumberFormatException ignored) {}
        return of(reg, m);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ItemKey)) return false;
        ItemKey that = (ItemKey) o;
        if (this.cachedHash != that.cachedHash) return false;
        return this.meta == that.meta && this.registryId.equals(that.registryId);
    }

    @Override
    public int hashCode() {
        return cachedHash;
    }

    @Override
    public String toString() {
        if (kind == KIND_FLUID) {
            return displayName + " (fluid:" + fluidName + ")";
        }
        if (kind == KIND_SMELTERY_FLUID) {
            return displayName + " (ticfluid:" + fluidName + ")";
        }
        return displayName + " (" + registryId + (meta != 0 ? ":" + meta : "") + ")";
    }
}
