package com.gtnhrts.rts.autocore.transfer.exec;

import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.api.storage.TransferStep;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Pure, deterministic item gesture planner. Fluids are explicitly delegated to the automation bridge. */
public final class GesturePlanner {
    private static final int ITEM_STACK_CAP = 64;
    public StepGesture plan(TransferStep step, StepObservation before, TransferExecPolicy policy) {
        Objects.requireNonNull(step, "step"); Objects.requireNonNull(before, "before"); Objects.requireNonNull(policy, "policy");
        if (before.stepIndex() != step.index()) return StepGesture.unsupported(step.index(), "RTS-RES-017");
        if (!before.windowConfirmed() || before.windowLost()) return StepGesture.unsupported(step.index(), before.windowLost() ? "RTS-INT-006" : "RTS-INT-007");
        if (step.unit() != Unit.COUNT) return StepGesture.unsupported(step.index(), "RTS-INT-016");
        if (before.cursorBeforeCount() > 0 || before.cursorBeforeToken() != null && !before.cursorBeforeToken().isEmpty())
            return StepGesture.unsupported(step.index(), "RTS-INT-016");
        long source = before.beforeSourceAmount(), want = step.amount(), dest = before.beforeDestAmount();
        if (source < want || source <= 0L) return StepGesture.unsupported(step.index(), "RTS-RES-017");
        if (want > ITEM_STACK_CAP || dest < 0L || dest + want > ITEM_STACK_CAP) return StepGesture.unsupported(step.index(), "RTS-RES-016");
        if (step.wholeContainer() && want != source) return StepGesture.unsupported(step.index(), "RTS-RES-016");
        if ((step.wholeContainer() || dest != 0L) && want != source && step.wholeContainer()) return StepGesture.unsupported(step.index(), "RTS-RES-016");
        String token = step.key().canonical();
        int from = step.from().index(), to = step.to().index();
        String destToken = dest > 0L ? token : "";
        List<ClickIntent> clicks = new ArrayList<>();
        if (want == source) {
            clicks.add(new ClickIntent(ClickKind.PICKUP, from, 0, token, (int) source));
            clicks.add(new ClickIntent(ClickKind.PLACE, to, 0, destToken, (int) dest));
        } else if (want == (source + 1L) / 2L) {
            // P041 authorizeClick / the real bridge validate the click against the pre-click slot
            // state, so a right-click half pickup must carry the full source count, not the half.
            clicks.add(new ClickIntent(ClickKind.PICKUP, from, 1, token, (int) source));
            clicks.add(new ClickIntent(ClickKind.PLACE, to, 0, destToken, (int) dest));
        } else if (want <= policy.maxSinglePlaceClicks() && want + 2L <= policy.maxClicksPerStep()) {
            clicks.add(new ClickIntent(ClickKind.PICKUP, from, 0, token, (int) source));
            for (int i = 0; i < want; i++) {
                int destBefore = (int) dest + i;
                clicks.add(new ClickIntent(ClickKind.PLACE, to, 1, destBefore > 0 ? token : "", destBefore));
            }
            long remainder = source - want;
            clicks.add(new ClickIntent(ClickKind.PLACE, from, 0, "", 0));
        } else {
            return StepGesture.unsupported(step.index(), "RTS-INT-016");
        }
        if (clicks.size() > policy.maxClicksPerStep()) return StepGesture.unsupported(step.index(), "RTS-INT-016");
        return new StepGesture(step.index(), clicks, null);
    }
}
