package com.gtnhrts.rts.autocore.plan.fluid;

import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import java.util.Objects;

/** Frozen whole-unit start/collect arithmetic; all quantities are integer mB. */
public final class FluidStartRules {

    private FluidStartRules() {
    }

    public record Start(int startMb, int consumedMb, int residueMb, int wholeUnits,
            int returnedShells) {
        public Start {
            if (startMb < 0 || consumedMb < 0 || residueMb < 0 || wholeUnits < 0
                    || returnedShells < 0 || (long) consumedMb + residueMb != startMb) {
                throw new IllegalArgumentException("RTS-PLAN-010 invalid start arithmetic");
            }
        }
    }

    public record Collect(int producedMb, int collectedMb, int residueMb, int wholeUnits) {
        public Collect {
            if (producedMb < 0 || collectedMb < 0 || residueMb < 0 || wholeUnits < 0
                    || (long) collectedMb + residueMb != producedMb) {
                throw new IllegalArgumentException("RTS-PLAN-015 invalid collect arithmetic");
            }
        }
    }

    public static boolean returnsShell(FluidContainerKind kind) {
        Objects.requireNonNull(kind, "kind");
        return kind == FluidContainerKind.BUCKET || kind == FluidContainerKind.CELL;
    }

    /** Input demand may force whole-unit purchase even for otherwise continuous carriers. */
    public static boolean wholeUnitOnly(FluidContainerKind kind, boolean declaredWholeUnit) {
        Objects.requireNonNull(kind, "kind");
        if (kind == FluidContainerKind.UNKNOWN) {
            throw new IllegalArgumentException("RTS-PLAN-002 unknown container kind");
        }
        return declaredWholeUnit || kind == FluidContainerKind.BUCKET
                || kind == FluidContainerKind.CELL || kind == FluidContainerKind.ITEM_CONTAINER;
    }

    /** Output collection is whole-unit exactly for indivisible container kinds. */
    public static boolean outputWholeUnitOnly(FluidContainerKind kind) {
        Objects.requireNonNull(kind, "kind");
        if (kind == FluidContainerKind.UNKNOWN) {
            throw new IllegalArgumentException("RTS-PLAN-002 unknown container kind");
        }
        return kind == FluidContainerKind.BUCKET || kind == FluidContainerKind.CELL
                || kind == FluidContainerKind.ITEM_CONTAINER;
    }

    public static Start start(int requiredMb, FluidContainerKind kind, int capacityMb,
            boolean declaredWholeUnit) {
        if (requiredMb <= 0 || capacityMb <= 0) {
            throw new IllegalArgumentException("RTS-PLAN-010 required/capacity must be > 0");
        }
        boolean whole = wholeUnitOnly(kind, declaredWholeUnit);
        if (!whole) {
            return new Start(requiredMb, requiredMb, 0, requiredMb / capacityMb, 0);
        }
        long units = ((long) requiredMb + capacityMb - 1L) / capacityMb;
        long start = units * capacityMb;
        if (start > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("RTS-PLAN-010 whole-unit start overflow");
        }
        int shells = returnsShell(kind) ? (int) units : 0;
        return new Start((int) start, requiredMb, (int) start - requiredMb, (int) units, shells);
    }

    public static Collect collect(int producedMb, FluidContainerKind kind, int capacityMb) {
        if (producedMb < 0 || capacityMb <= 0) {
            throw new IllegalArgumentException("RTS-PLAN-015 produced/capacity invalid");
        }
        boolean whole = outputWholeUnitOnly(kind);
        if (!whole) {
            return new Collect(producedMb, producedMb, 0, producedMb / capacityMb);
        }
        int units = producedMb / capacityMb;
        int collected = units * capacityMb;
        return new Collect(producedMb, collected, producedMb - collected, units);
    }
}
