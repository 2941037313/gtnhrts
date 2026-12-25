package com.gtnhrts.rts.autocore.fluid;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.SlotRef;
import java.util.ArrayList;
import java.util.List;

/** Pure mB/container arithmetic. No world, stacks, clicks, reservations or receipts are touched. */
public final class FluidTransferMath {
    public static final String WHOLE_UNIT = "RTS-RES-008";
    public static final String CAPACITY_OR_SHELL = "RTS-RES-016";

    private FluidTransferMath() {
    }

    public record FillInput(
            SlotRef from,
            SlotRef to,
            FluidKey fluid,
            ItemKey fullContainerItem,
            FluidContainerKind targetKind,
            long containerCapacityMb,
            int availableContainers,
            long sourceAvailableMb,
            boolean wholeUnitOnly,
            int maxSteps) {
        public FillInput {
            if (from == null || to == null || fluid == null || targetKind == null || targetKind == FluidContainerKind.UNKNOWN) {
                throw new IllegalArgumentException("fill input");
            }
            if (containerCapacityMb <= 0L || availableContainers < 0 || sourceAvailableMb < 0L || maxSteps <= 0) {
                throw new IllegalArgumentException("fill bounds");
            }
            if ((targetKind == FluidContainerKind.BUCKET || targetKind == FluidContainerKind.CELL
                    || targetKind == FluidContainerKind.ITEM_CONTAINER) && fullContainerItem == null) {
                throw new IllegalArgumentException("container item required");
            }
        }
    }

    public record DrainInput(
            SlotRef from,
            SlotRef to,
            FluidKey fluid,
            ItemKey emptyShell,
            FluidContainerKind sourceKind,
            long containerCapacityMb,
            long fluidPerContainerMb,
            int availableContainers,
            boolean wholeUnitOnly,
            long targetFreeMb,
            int allowedShellSlots,
            int maxSteps) {
        public DrainInput {
            if (from == null || to == null || fluid == null || emptyShell == null || sourceKind == null
                    || sourceKind == FluidContainerKind.UNKNOWN) throw new IllegalArgumentException("drain input");
            if (containerCapacityMb <= 0L || fluidPerContainerMb <= 0L || fluidPerContainerMb > containerCapacityMb
                    || availableContainers < 0 || targetFreeMb < 0L || allowedShellSlots < 0 || maxSteps <= 0) {
                throw new IllegalArgumentException("drain bounds");
            }
        }
    }

    /** Fill empty containers or a partialable tank from a fluid source. */
    public static FluidTransferPlan planFill(long requestedMb, FillInput input) {
        if (input == null) throw new IllegalArgumentException("fill input");
        if (requestedMb <= 0L) throw new IllegalArgumentException("requestedMb must be > 0");
        boolean whole = input.wholeUnitOnly() || input.targetKind() == FluidContainerKind.BUCKET
                || input.targetKind() == FluidContainerKind.CELL;
        if (whole) {
            long unit = input.containerCapacityMb();
            long requestedUnits = requestedMb / unit;
            if (requestedUnits == 0L) return refuse(requestedMb, WHOLE_UNIT);
            long fitting = Math.min(requestedUnits, input.availableContainers());
            fitting = Math.min(fitting, input.sourceAvailableMb() / unit);
            fitting = Math.min(fitting, input.maxSteps());
            if (fitting <= 0L) {
                return refuse(requestedMb, input.sourceAvailableMb() / unit == 0L ? WHOLE_UNIT : CAPACITY_OR_SHELL);
            }
            List<FluidTransferPlan.FluidMove> moves = new ArrayList<>();
            for (int i = 0; i < fitting; i++) {
                moves.add(new FluidTransferPlan.FluidMove(i, input.from(), input.to(), input.fluid(), unit,
                        input.fullContainerItem(), 1, true));
            }
            long moved = Math.multiplyExact(fitting, unit);
            if (fitting < requestedUnits) {
                return new FluidTransferPlan(requestedMb, moved, 0L, requestedMb - moved, moves, 0, CAPACITY_OR_SHELL);
            }
            return new FluidTransferPlan(requestedMb, moved, requestedMb - moved, 0L, moves, 0, "");
        }
        long totalCapacity;
        try {
            totalCapacity = Math.multiplyExact(input.containerCapacityMb(), (long) input.availableContainers());
        } catch (ArithmeticException overflow) {
            return refuse(requestedMb, CAPACITY_OR_SHELL);
        }
        long planned = Math.min(requestedMb, Math.min(input.sourceAvailableMb(), totalCapacity));
        if (planned <= 0L) return refuse(requestedMb, CAPACITY_OR_SHELL);
        List<FluidTransferPlan.FluidMove> moves = new ArrayList<>();
        if (input.targetKind() == FluidContainerKind.TANK || input.targetKind() == FluidContainerKind.SUPER_TANK) {
            moves.add(new FluidTransferPlan.FluidMove(0, input.from(), input.to(), input.fluid(), planned,
                    null, 1, false));
        } else {
            long remaining = planned;
            int container = 0;
            while (remaining > 0L && container < input.availableContainers() && moves.size() < input.maxSteps()) {
                long amount = Math.min(remaining, input.containerCapacityMb());
                moves.add(new FluidTransferPlan.FluidMove(moves.size(), input.from(), input.to(), input.fluid(),
                        amount, input.fullContainerItem(), 1, false));
                remaining -= amount;
                container++;
            }
            if (remaining > 0L) {
                long moved = sum(moves);
                return new FluidTransferPlan(requestedMb, moved, 0L, requestedMb - moved, moves, 0, CAPACITY_OR_SHELL);
            }
        }
        long moved = sum(moves);
        return new FluidTransferPlan(requestedMb, moved, requestedMb - moved, 0L, moves, 0, "");
    }

    /** Drain full or partial containers/tanks into a destination, computing emptied shells exactly. */
    public static FluidTransferPlan planDrain(long requestedMb, DrainInput input) {
        if (input == null) throw new IllegalArgumentException("drain input");
        if (requestedMb <= 0L) throw new IllegalArgumentException("requestedMb must be > 0");
        boolean whole = input.wholeUnitOnly() || input.sourceKind() == FluidContainerKind.BUCKET
                || input.sourceKind() == FluidContainerKind.CELL;
        if (whole) {
            long unit = input.fluidPerContainerMb();
            long requestedUnits = requestedMb / unit;
            if (requestedUnits == 0L) return refuse(requestedMb, WHOLE_UNIT);
            if (input.allowedShellSlots() == 0) return refuse(requestedMb, CAPACITY_OR_SHELL);
            long fitting = Math.min(requestedUnits, input.availableContainers());
            fitting = Math.min(fitting, input.targetFreeMb() / unit);
            fitting = Math.min(fitting, input.allowedShellSlots());
            fitting = Math.min(fitting, input.maxSteps());
            if (fitting <= 0L) return refuse(requestedMb, CAPACITY_OR_SHELL);
            List<FluidTransferPlan.FluidMove> moves = new ArrayList<>();
            for (int i = 0; i < fitting; i++) {
                moves.add(new FluidTransferPlan.FluidMove(i, input.from(), input.to(), input.fluid(), unit,
                        input.emptyShell(), 1, true));
            }
            long moved = Math.multiplyExact(fitting, unit);
            int shells = (int) fitting;
            if (fitting < requestedUnits) {
                return new FluidTransferPlan(requestedMb, moved, 0L, requestedMb - moved, moves, shells, CAPACITY_OR_SHELL);
            }
            return new FluidTransferPlan(requestedMb, moved, requestedMb - moved, 0L, moves, shells, "");
        }
        long totalAvailable;
        try {
            totalAvailable = Math.multiplyExact(input.fluidPerContainerMb(), (long) input.availableContainers());
        } catch (ArithmeticException overflow) {
            return refuse(requestedMb, CAPACITY_OR_SHELL);
        }
        long planned = Math.min(requestedMb, Math.min(totalAvailable, input.targetFreeMb()));
        if (planned > 0L && input.allowedShellSlots() == 0) planned = 0L;
        if (planned <= 0L) return refuse(requestedMb, CAPACITY_OR_SHELL);
        List<FluidTransferPlan.FluidMove> moves = new ArrayList<>();
        long remaining = planned;
        int shells = 0;
        while (remaining > 0L && moves.size() < input.maxSteps()) {
            long amount = Math.min(remaining, input.fluidPerContainerMb());
            boolean emptied = amount == input.fluidPerContainerMb();
            if (emptied && shells >= input.allowedShellSlots()) break;
            moves.add(new FluidTransferPlan.FluidMove(moves.size(), input.from(), input.to(), input.fluid(),
                    amount, emptied ? input.emptyShell() : null, 1, false));
            if (emptied) shells++;
            remaining -= amount;
        }
        long moved = sum(moves);
        if (moved == 0L) return refuse(requestedMb, CAPACITY_OR_SHELL);
        boolean constrained = remaining > 0L || moved < planned;
        if (constrained) {
            return new FluidTransferPlan(requestedMb, moved, 0L, requestedMb - moved, moves, shells, CAPACITY_OR_SHELL);
        }
        return new FluidTransferPlan(requestedMb, moved, requestedMb - moved, 0L, moves, shells, "");
    }

    private static FluidTransferPlan refuse(long requestedMb, String code) {
        return new FluidTransferPlan(requestedMb, 0L, 0L, requestedMb, List.of(), 0, code);
    }

    private static long sum(List<FluidTransferPlan.FluidMove> moves) {
        long total = 0L;
        for (FluidTransferPlan.FluidMove move : moves) total = Math.addExact(total, move.mb());
        return total;
    }
}
