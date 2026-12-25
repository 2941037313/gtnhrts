package com.gtnhrts.rts.automation.storage.transfer;

import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.autocore.fluid.*;
import com.gtnhrts.rts.autocore.transfer.exec.*;
import java.util.*;

/**
 * The only P042 class touching P038 execution math. Fluid plan math and whole-unit/container limits
 * are delegated unchanged; only container-unit moves are mapped to PICKUP/PLACE gestures.
 */
public final class FluidStepBridge {
    private final GesturePlanner planner = new GesturePlanner();
    public FluidTransferPlan planFill(long requestedMb, FluidTransferMath.FillInput input) {
        return FluidTransferMath.planFill(requestedMb, input);
    }
    public FluidTransferPlan planDrain(long requestedMb, FluidTransferMath.DrainInput input) {
        return FluidTransferMath.planDrain(requestedMb, input);
    }
    public List<FluidTransferPlan.FluidMove> moves(FluidTransferPlan plan) {
        return List.copyOf(Objects.requireNonNull(plan, "plan").moves());
    }
    public boolean isFluid(TransferStep step) { return step != null && step.unit() == Unit.MB; }
    /** Maps one concrete P038 container-unit move; refuses mismatch rather than guessing a conversion. */
    public StepGesture gestureFor(FluidTransferPlan.FluidMove move, TransferStep step, StepObservation before, TransferExecPolicy policy) {
        Objects.requireNonNull(move, "move"); Objects.requireNonNull(step, "step"); Objects.requireNonNull(before, "before"); Objects.requireNonNull(policy, "policy");
        if (!before.dualViewFluid() || move.from() == null || move.to() == null || !step.from().equals(move.from()) || !step.to().equals(move.to())
                || step.key().kind() != com.gtnhrts.rts.api.resource.ResourceKind.FLUID || step.unit() != Unit.MB
                || move.mb() <= 0L || move.containerCount() < 1 || move.containerItem() == null)
            return StepGesture.unsupported(step.index(), "RTS-RES-017");
        if (move.wholeUnit() && move.containerCount() < 1) return StepGesture.unsupported(step.index(), "RTS-RES-008");
        int count = move.containerCount();
        if (before.cursorBeforeCount() > 0) return StepGesture.unsupported(step.index(), "RTS-INT-016");
        StepObservation containerView = new StepObservation(step.index(), count, count, before.beforeDestAmount(), before.beforeDestAmount(),
                before.cursorBeforeToken(), before.cursorBeforeCount(), before.cursorAfterToken(), before.cursorAfterCount(),
                before.clickReceipts(), before.windowConfirmed(), before.windowLost(), before.observedAtTick(), true);
        TransferStep asItems = new TransferStep(step.index(), step.from(), step.to(), move.containerItem(), count, Unit.COUNT, move.wholeUnit());
        StepGesture planned = planner.plan(asItems, containerView, policy);
        return planned.supported() ? new StepGesture(step.index(), planned.intents(), null) : planned;
    }
    /** A shell return is not "stored" until placeable with a positive shell count and allowed slot. */
    public boolean shellReturnPlaced(ContainerReturn containerReturn) {
        return containerReturn != null && containerReturn.placeable() && containerReturn.shellCount() > 0 && !containerReturn.allowedDestinations().isEmpty();
    }
    public String shellReturnError(ContainerReturn containerReturn) {
        return shellReturnPlaced(containerReturn) ? null : FluidTransferMath.CAPACITY_OR_SHELL;
    }
}
