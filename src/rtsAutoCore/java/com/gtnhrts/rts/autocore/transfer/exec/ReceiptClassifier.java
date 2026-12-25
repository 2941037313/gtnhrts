package com.gtnhrts.rts.autocore.transfer.exec;

import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.storage.*;
import java.util.*;

/** Pure before/after classifier. Only readback-confirmed endpoint deltas count as confirmed. */
public final class ReceiptClassifier {
    public record Classification(TransferReceipt receipt, String errorCode) {
        public boolean confirmed() { return receipt.state() == ReceiptState.CONFIRMED; }
    }
    public Classification classify(TransferStep step, StepGesture gesture, StepObservation obs, TransferExecPolicy policy) {
        return classify("plan", step, gesture, obs, policy);
    }
    public Classification classify(String planId, TransferStep step, StepGesture gesture, StepObservation obs, TransferExecPolicy policy) {
        Objects.requireNonNull(planId, "planId"); Objects.requireNonNull(step, "step"); Objects.requireNonNull(gesture, "gesture");
        Objects.requireNonNull(obs, "obs"); Objects.requireNonNull(policy, "policy");
        if (planId.isEmpty() || obs.stepIndex() != step.index() || gesture.stepIndex() != step.index()) throw new IllegalArgumentException("step mismatch");
        long requested = step.amount();
        long sourceDelta = obs.beforeSourceAmount() > obs.afterSourceAmount() ? obs.beforeSourceAmount() - obs.afterSourceAmount() : 0L;
        long destDelta = obs.afterDestAmount() > obs.beforeDestAmount() ? obs.afterDestAmount() - obs.beforeDestAmount() : 0L;
        List<ClickReceipt> receipts = obs.clickReceipts();
        boolean anySent = false;
        boolean anyTimeoutUnknown = false;
        boolean anyRejected = false;
        boolean anyAccepted = false;
        String code = null;
        for (ClickReceipt receipt : receipts) {
            if (receipt == null) throw new IllegalArgumentException("null click receipt");
            if (receipt.diagnosticCode() != null && code == null) code = receipt.diagnosticCode();
            switch (receipt.status()) {
                case ACCEPTED -> { anySent = true; anyAccepted = true; }
                case PARTIAL -> { anySent = true; anyAccepted = true; }
                case REJECTED -> { anySent = true; anyRejected = true; }
                case TIMEOUT, UNKNOWN -> { anySent = true; anyTimeoutUnknown = true; }
                case NOT_SENT -> { }
            }
        }
        ReceiptState state; long confirmed = 0L; long lost = 0L; String error;
        if (!obs.windowConfirmed() || obs.windowLost()) {
            if (anySent) { state = ReceiptState.UNCONFIRMED; error = obs.windowLost() ? "RTS-INT-006" : stable(gesture.unsupportedCode(), "RTS-INT-011"); }
            else { state = ReceiptState.CANCELLED; error = obs.windowLost() ? "RTS-INT-006" : stable(gesture.unsupportedCode(), "RTS-INT-011"); }
        } else if (!anySent) {
            state = ReceiptState.CANCELLED;
            error = stable(gesture.unsupportedCode(), code, anyRejected ? "RTS-INT-008" : "RTS-INT-008");
        } else if (obs.cursorAfterCount() > 0 || obs.cursorAfterToken() != null && !obs.cursorAfterToken().isEmpty()) {
            state = ReceiptState.UNCONFIRMED;
            error = "RTS-INT-010";
        } else if (anyRejected && sourceDelta == 0L && destDelta == 0L) {
            state = ReceiptState.CANCELLED; error = stable(code, "RTS-INT-008");
        } else if (sourceDelta == 0L && destDelta == 0L) {
            if (anyTimeoutUnknown) { state = ReceiptState.UNCONFIRMED; error = stable(code, "RTS-INT-009"); }
            else if (anyAccepted) { state = ReceiptState.CANCELLED; error = stable(code, "RTS-INT-008"); }
            else { state = ReceiptState.CANCELLED; error = stable(gesture.unsupportedCode(), code, "RTS-INT-008"); }
        } else if (anyTimeoutUnknown) {
            // P041 SERVER_ACK_UNAVAILABLE: even a later client readback cannot promote TIMEOUT/UNKNOWN to success.
            state = ReceiptState.UNCONFIRMED; error = stable(code, "RTS-INT-009");
        } else {
            confirmed = Math.min(requested, Math.min(sourceDelta, destDelta));
            lost = Math.min(requested - confirmed, Math.max(0L, sourceDelta - destDelta));
            if (lost > 0L) { state = ReceiptState.LOST; error = "RTS-RES-012"; }
            else if (confirmed >= requested) { state = ReceiptState.CONFIRMED; error = null; }
            else if (confirmed > 0L) { state = ReceiptState.PARTIAL; error = "RTS-INT-015"; }
            else { state = ReceiptState.UNCONFIRMED; error = anyTimeoutUnknown ? "RTS-INT-009" : stable(code, "RTS-INT-015"); }
        }
        Map<String, String> evidence = evidence(step, obs, state, confirmed, lost, sourceDelta, destDelta, error);
        TransferReceipt receipt = new TransferReceipt(planId + "@" + step.index(), step.index(), step.key(), requested,
                confirmed, lost, state, evidence, Math.max(0L, obs.observedAtTick()));
        return new Classification(receipt, error);
    }
    private static String stable(String... codes) {
        for (String code : codes) if (code != null && code.matches("RTS-(INT|RES)-[0-9]{3}")) return code;
        return null;
    }
    public static Map<String, String> evidence(TransferStep step, StepObservation obs, ReceiptState state,
            long confirmed, long lost, long sourceDelta, long destDelta, String error) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        map.put("state", state.name()); map.put("requested", Long.toString(step.amount()));
        map.put("before_source", Long.toString(obs.beforeSourceAmount())); map.put("after_source", Long.toString(obs.afterSourceAmount()));
        map.put("before_dest", Long.toString(obs.beforeDestAmount())); map.put("after_dest", Long.toString(obs.afterDestAmount()));
        map.put("source_delta", Long.toString(sourceDelta)); map.put("dest_delta", Long.toString(destDelta));
        map.put("confirmed", Long.toString(confirmed)); map.put("lost", Long.toString(lost));
        map.put("cursor_after_count", Integer.toString(obs.cursorAfterCount()));
        map.put("window_confirmed", Boolean.toString(obs.windowConfirmed())); map.put("window_lost", Boolean.toString(obs.windowLost()));
        map.put("dual_view_fluid", Boolean.toString(obs.dualViewFluid())); map.put("observed_at_tick", Long.toString(obs.observedAtTick()));
        map.put("click_count", Integer.toString(obs.clickReceipts().size()));
        map.put("last_click_state", obs.clickReceipts().isEmpty() ? "NONE" : obs.clickReceipts().get(obs.clickReceipts().size() - 1).status().name());
        if (error != null) map.put("error_code", error);
        return Collections.unmodifiableMap(map);
    }
}
