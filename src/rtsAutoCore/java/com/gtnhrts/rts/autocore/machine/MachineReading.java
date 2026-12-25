package com.gtnhrts.rts.autocore.machine;

import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.world.TriState;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * One read-only machine probe result. A null number or set means that field could not be read;
 * UNKNOWN on a tri-state has the same meaning. Missing values are never zero or false.
 */
public record MachineReading(
        Integer tier,
        Integer heatK,
        TriState cleanroom,
        Set<Integer> circuits,
        Integer itemInSlots,
        Integer itemOutSlots,
        Integer fluidInSlots,
        Integer fluidOutSlots,
        Integer fluidInCapMb,
        Integer fluidOutCapMb,
        TriState powered,
        TriState structure,
        TriState maintenance,
        TriState active,
        Set<ItemKey> controllerItems) {

    public MachineReading {
        requireNonNegativeIfPresent(tier, "tier");
        requireNonNegativeIfPresent(heatK, "heatK");
        cleanroom = defaultTri(cleanroom);
        circuits = copyCircuits(circuits);
        requireNonNegativeIfPresent(itemInSlots, "itemInSlots");
        requireNonNegativeIfPresent(itemOutSlots, "itemOutSlots");
        requireNonNegativeIfPresent(fluidInSlots, "fluidInSlots");
        requireNonNegativeIfPresent(fluidOutSlots, "fluidOutSlots");
        requireNonNegativeIfPresent(fluidInCapMb, "fluidInCapMb");
        requireNonNegativeIfPresent(fluidOutCapMb, "fluidOutCapMb");
        powered = defaultTri(powered);
        structure = defaultTri(structure);
        maintenance = defaultTri(maintenance);
        active = defaultTri(active);
        controllerItems = copyControllers(controllerItems);
    }

    public static MachineReading unknown() {
        return new MachineReading(null, null, TriState.UNKNOWN, null, null, null, null, null, null,
                null, TriState.UNKNOWN, TriState.UNKNOWN, TriState.UNKNOWN, TriState.UNKNOWN,
                Set.of());
    }

    public static Builder builder() {
        return new Builder();
    }

    /** True when at least one capability-relevant live field was read. */
    public boolean hasLiveEvidence() {
        return tier != null || heatK != null || cleanroom != TriState.UNKNOWN || circuits != null
                || itemInSlots != null || itemOutSlots != null || fluidInSlots != null
                || fluidOutSlots != null || fluidInCapMb != null || powered != TriState.UNKNOWN
                || structure != TriState.UNKNOWN || maintenance != TriState.UNKNOWN
                || active != TriState.UNKNOWN || !controllerItems.isEmpty();
    }

    private static void requireNonNegativeIfPresent(Integer value, String name) {
        if (value != null && value < 0) {
            throw new IllegalArgumentException(name + " must be >= 0 when present");
        }
    }

    private static TriState defaultTri(TriState value) {
        return value == null ? TriState.UNKNOWN : value;
    }

    private static Set<Integer> copyCircuits(Set<Integer> source) {
        if (source == null) {
            return null;
        }
        TreeSet<Integer> copy = new TreeSet<>();
        for (Integer circuit : source) {
            copy.add(Objects.requireNonNull(circuit, "circuit"));
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(copy));
    }

    private static Set<ItemKey> copyControllers(Set<ItemKey> source) {
        if (source == null) {
            return Collections.emptySet();
        }
        LinkedHashSet<ItemKey> copy = new LinkedHashSet<>();
        for (ItemKey key : source) {
            copy.add(Objects.requireNonNull(key, "controller item key"));
        }
        return Collections.unmodifiableSet(copy);
    }

    public static final class Builder {
        private Integer tier;
        private Integer heatK;
        private TriState cleanroom = TriState.UNKNOWN;
        private Set<Integer> circuits;
        private Integer itemInSlots;
        private Integer itemOutSlots;
        private Integer fluidInSlots;
        private Integer fluidOutSlots;
        private Integer fluidInCapMb;
        private Integer fluidOutCapMb;
        private TriState powered = TriState.UNKNOWN;
        private TriState structure = TriState.UNKNOWN;
        private TriState maintenance = TriState.UNKNOWN;
        private TriState active = TriState.UNKNOWN;
        private Set<ItemKey> controllerItems = Collections.emptySet();

        private Builder() {
        }

        public Builder tier(Integer value) {
            this.tier = value;
            return this;
        }

        public Builder heatK(Integer value) {
            this.heatK = value;
            return this;
        }

        public Builder cleanroom(TriState value) {
            this.cleanroom = value;
            return this;
        }

        public Builder circuits(Set<Integer> value) {
            this.circuits = value;
            return this;
        }

        public Builder slots(Integer inSlots, Integer outSlots) {
            this.itemInSlots = inSlots;
            this.itemOutSlots = outSlots;
            return this;
        }

        public Builder fluidSlots(Integer inSlots, Integer outSlots) {
            this.fluidInSlots = inSlots;
            this.fluidOutSlots = outSlots;
            return this;
        }

        public Builder fluidCaps(Integer inCapMb, Integer outCapMb) {
            this.fluidInCapMb = inCapMb;
            this.fluidOutCapMb = outCapMb;
            return this;
        }

        public Builder itemInSlots(Integer value) {
            this.itemInSlots = value;
            return this;
        }

        public Builder itemOutSlots(Integer value) {
            this.itemOutSlots = value;
            return this;
        }

        public Builder fluidInSlots(Integer value) {
            this.fluidInSlots = value;
            return this;
        }

        public Builder fluidOutSlots(Integer value) {
            this.fluidOutSlots = value;
            return this;
        }

        public Builder fluidInCapMb(Integer value) {
            this.fluidInCapMb = value;
            return this;
        }

        public Builder fluidOutCapMb(Integer value) {
            this.fluidOutCapMb = value;
            return this;
        }

        public Builder powered(TriState value) {
            this.powered = value;
            return this;
        }

        public Builder structure(TriState value) {
            this.structure = value;
            return this;
        }

        public Builder maintenance(TriState value) {
            this.maintenance = value;
            return this;
        }

        public Builder active(TriState value) {
            this.active = value;
            return this;
        }

        public Builder controllerItems(Set<ItemKey> value) {
            this.controllerItems = value;
            return this;
        }

        public MachineReading build() {
            return new MachineReading(tier, heatK, cleanroom, circuits, itemInSlots, itemOutSlots,
                    fluidInSlots, fluidOutSlots, fluidInCapMb, fluidOutCapMb, powered, structure,
                    maintenance, active, controllerItems);
        }
    }
}
