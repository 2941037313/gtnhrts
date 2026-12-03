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

    public final String registryId;
    public final int meta;
    public final String displayName;
    public final Set<String> oreTags;

    public ItemKey(String registryId, int meta) {
        this(registryId, meta, registryId + (meta != 0 && meta != WILDCARD_META ? ":" + meta : ""), Collections.emptySet());
    }

    public ItemKey(String registryId, int meta, String displayName, Set<String> oreTags) {
        this.registryId = Objects.requireNonNull(registryId, "registryId");
        this.meta = meta;
        this.displayName = displayName == null || displayName.isEmpty() ? registryId : displayName;
        this.oreTags = oreTags == null || oreTags.isEmpty()
                ? Collections.emptySet()
                : Collections.unmodifiableSet(new LinkedHashSet<>(oreTags));
    }

    public static ItemKey of(String registryId, int meta, String displayName) {
        return new ItemKey(registryId, meta, displayName, Collections.emptySet());
    }

    public static ItemKey of(String registryId) {
        return new ItemKey(registryId, 0);
    }

    public static ItemKey fluid(String fluidName, String displayName) {
        String norm = Objects.requireNonNull(fluidName, "fluidName").toLowerCase(Locale.ROOT);
        return new ItemKey(FLUID_PREFIX + norm, 0,
                displayName != null && !displayName.isEmpty() ? displayName : fluidName,
                Collections.emptySet());
    }

    public static ItemKey fluid(String fluidName) {
        return fluid(fluidName, fluidName);
    }

    public boolean isFluid() {
        return registryId.startsWith(FLUID_PREFIX);
    }

    public String getFluidName() {
        return isFluid() ? registryId.substring(FLUID_PREFIX.length()) : null;
    }

    public static ItemKey smelteryFluid(String fluidName, String displayName) {
        String norm = Objects.requireNonNull(fluidName, "fluidName").toLowerCase(Locale.ROOT);
        return new ItemKey(SMELTERY_FLUID_PREFIX + norm, 0,
                displayName != null && !displayName.isEmpty() ? displayName : fluidName,
                Collections.emptySet());
    }

    public static ItemKey smelteryFluid(String fluidName) {
        return smelteryFluid(fluidName, fluidName);
    }

    public boolean isSmelteryFluid() {
        return registryId.startsWith(SMELTERY_FLUID_PREFIX);
    }

    public String getSmelteryFluidName() {
        return isSmelteryFluid() ? registryId.substring(SMELTERY_FLUID_PREFIX.length()) : null;
    }

    /**
     * Checks whether this concrete item satisfies {@code pattern} (supporting wildcard metadata).
     */
    public boolean matches(ItemKey pattern) {
        if (pattern == null) return false;
        if (!this.registryId.equals(pattern.registryId)) return false;
        return pattern.meta == WILDCARD_META || this.meta == WILDCARD_META || this.meta == pattern.meta;
    }

    public boolean hasOreTag(String tag) {
        return oreTags.contains(tag);
    }

    public String canonicalKey() {
        return registryId + "@" + meta;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ItemKey)) return false;
        ItemKey that = (ItemKey) o;
        return meta == that.meta && registryId.equals(that.registryId);
    }

    @Override
    public int hashCode() {
        return 31 * registryId.hashCode() + meta;
    }

    @Override
    public String toString() {
        if (isFluid()) {
            return displayName + " (fluid:" + getFluidName() + ")";
        }
        if (isSmelteryFluid()) {
            return displayName + " (ticfluid:" + getSmelteryFluidName() + ")";
        }
        return displayName + " (" + registryId + (meta != 0 ? ":" + meta : "") + ")";
    }
}
