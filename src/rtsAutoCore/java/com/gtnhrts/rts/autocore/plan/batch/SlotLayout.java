package com.gtnhrts.rts.autocore.plan.batch;

import com.gtnhrts.rts.api.machine.MachineCapability;
import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Per-batch slot/mB accounting and conservative spec/capability intersection. */
public final class SlotLayout {

    private SlotLayout() {
    }

    public static SlotUsage perBatch(Recipe recipe) {
        Objects.requireNonNull(recipe, "recipe");
        int itemIn = 0;
        int itemOut = 0;
        int fluidIn = 0;
        int fluidOut = 0;
        long fluidInMb = 0L;
        long fluidOutMb = 0L;
        for (Ingredient ingredient : recipe.inputs()) {
            Objects.requireNonNull(ingredient, "ingredient");
            if (!ingredient.anyOfItems().isEmpty()) {
                itemIn = checkedAdd(itemIn, 1);
            }
            if (!ingredient.anyOfFluids().isEmpty()) {
                fluidIn = checkedAdd(fluidIn, 1);
                fluidInMb = checkedAdd(fluidInMb, ingredient.count());
            }
        }
        for (OutputSpec output : recipe.outputs()) {
            Objects.requireNonNull(output, "output");
            if (output.item() != null) {
                itemOut = checkedAdd(itemOut, 1);
            } else {
                fluidOut = checkedAdd(fluidOut, 1);
                fluidOutMb = checkedAdd(fluidOutMb, output.count());
            }
        }
        return new SlotUsage(itemIn, itemOut, fluidIn, fluidOut,
                checkedInt(fluidInMb), checkedInt(fluidOutMb));
    }

    public static SlotFit fit(Recipe recipe, Station station, int batches) {
        Objects.requireNonNull(recipe, "recipe");
        Objects.requireNonNull(station, "station");
        if (batches <= 0) {
            throw new IllegalArgumentException("batches must be > 0");
        }
        MachineSpec spec = station.spec();
        MachineCapability capability = station.capability();
        SlotUsage required = perBatch(recipe);
        // C04/P005 MachineCapability exposes live fluidInCapMb only; there is no live
        // fluidOutCapMb field. Output capacity therefore uses the catalog spec bound and the
        // gap is recorded as NEED_SHARED_CHANGE(P058,P005/P054). Input capacity still takes
        // the conservative min(spec, capability).
        SlotUsage capacity = new SlotUsage(
                Math.min(spec.itemInSlots(), capability.itemInSlots()),
                Math.min(spec.itemOutSlots(), capability.itemOutSlots()),
                Math.min(spec.fluidInSlots(), capability.fluidInSlots()),
                Math.min(spec.fluidOutSlots(), capability.fluidOutSlots()),
                Math.min(spec.fluidInCapMb(), capability.fluidInCapMb()),
                spec.fluidOutCapMb());
        List<String> exceeded = new ArrayList<>();
        compare(exceeded, "itemInSlots", required.itemInSlots(), capacity.itemInSlots());
        compare(exceeded, "itemOutSlots", required.itemOutSlots(), capacity.itemOutSlots());
        compare(exceeded, "fluidInSlots", required.fluidInSlots(), capacity.fluidInSlots());
        compare(exceeded, "fluidOutSlots", required.fluidOutSlots(), capacity.fluidOutSlots());
        compare(exceeded, "fluidInCapMb", required.fluidInMb(), capacity.fluidInMb());
        compare(exceeded, "fluidOutCapMb", required.fluidOutMb(), capacity.fluidOutMb());
        return new SlotFit(exceeded.isEmpty(), required, capacity, exceeded);
    }

    private static void compare(List<String> exceeded, String field, int required, int capacity) {
        if (required > capacity) {
            exceeded.add(field);
        }
    }

    private static int checkedAdd(int value, int delta) {
        return checkedInt((long) value + delta);
    }

    private static long checkedAdd(long value, long delta) {
        long sum = value + delta;
        if (sum > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("slot/mB total overflow");
        }
        return sum;
    }

    private static int checkedInt(long value) {
        if (value < 0 || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("slot/mB total overflow");
        }
        return (int) value;
    }
}
