package com.gtnhrts.rts.autocore.production.ae2;

import com.gtnhrts.rts.api.plan.Ae2Request;
import com.gtnhrts.rts.api.plan.Ae2RequestKind;
import com.gtnhrts.rts.api.plan.Ae2RequestState;
import java.util.Objects;

/**
 * Pure continuation decision for a terminal PARTIAL or automatically failed STORAGE_UNAVAILABLE
 * request. It creates only a DRAFT with a new requestId and requested = original requested -
 * original confirmed. It never records/submits/settles anything, never reuses the original id,
 * never continues a manual failure, and never continues a FAILED/window-interrupt loop.
 */
public final class Ae2ContinuationPlanner {
    public enum Outcome { CONTINUE, NONE, FAILED }

    public record Result(Outcome outcome, Ae2Request draft, String code, String detail) {
        public Result {
            Objects.requireNonNull(outcome, "outcome");
            if (detail == null || detail.isBlank() || detail.length() > 96)
                throw new IllegalArgumentException("detail must be a bounded stable token");
            Objects.requireNonNull(code, "code");
            if (outcome == Outcome.CONTINUE) {
                if (draft == null || !code.isEmpty()) throw new IllegalArgumentException("CONTINUE needs draft and no code");
            } else if (draft != null) {
                throw new IllegalArgumentException("non-CONTINUE result has no draft");
            }
        }
    }

    private Ae2ContinuationPlanner() { }

    public static Result plan(Ae2Request original, int observedConfirmed, String nextRequestId,
            String nextTerminalRef, boolean automatic, Ae2NetworkGate.TerminalView freshNetwork,
            Ae2CraftGate.CraftObservation craft) {
        Objects.requireNonNull(original, "original");
        if (observedConfirmed != original.confirmed())
            return failed("RTS-EXEC-008", "confirmedMismatch");
        int remaining = original.requested() - original.confirmed();
        if (remaining <= 0) return none("alreadyComplete");
        Ae2RequestState state = original.state();
        if (state == Ae2RequestState.PARTIAL) {
            if (nextTerminalRef == null || !nextTerminalRef.equals(original.terminalRef()))
                return failed("RTS-EXEC-017", "terminalSwitchNotAllowed");
        } else if (state == Ae2RequestState.STORAGE_UNAVAILABLE || state == Ae2RequestState.TIMEOUT) {
            if (!automatic) return failed("RTS-EXEC-019", "manualNoFailover");
        } else if (state == Ae2RequestState.AWAITING || state == Ae2RequestState.SUBMITTED
                || state == Ae2RequestState.RECORDED || state == Ae2RequestState.WINDOW_INTERRUPTED) {
            return none("inFlightMustReconcile");
        } else {
            return none("notContinuable");
        }
        if (nextRequestId == null || nextRequestId.isBlank() || nextRequestId.equals(original.requestId()))
            return failed("RTS-EXEC-017", "requestIdInvalid");
        if (nextTerminalRef == null || nextTerminalRef.isBlank()) return failed("RTS-EXEC-017", "terminalMissing");
        Ae2NetworkGate.Result network = Ae2NetworkGate.evaluate(freshNetwork);
        if (!network.usable()) {
            String code = network.code().isEmpty() ? Ae2NetworkGate.NETWORK_UNKNOWN : network.code();
            return failed(code, network.detail());
        }
        if (!network.gridIdentity().equals(original.gridIdentity()))
            return failed("RTS-EXEC-017", "gridIdentityChanged");
        if (original.kind() == Ae2RequestKind.WITHDRAW_EXISTING) {
            if (network.status() != Ae2NetworkGate.Status.CONFIRMED_STOCK
                    || Ae2NetworkGate.confirmedAmount(freshNetwork.snapshot(), original.key()) < remaining)
                return failed("RTS-EXEC-017", "confirmedStockInsufficient");
        } else if (original.kind() == Ae2RequestKind.CRAFT_REQUEST) {
            if (craft == null || !craft.confirmed()) return failed("RTS-EXEC-017", "craftableUnconfirmed");
            if (craft.craftable() < remaining) return failed("RTS-EXEC-017", "craftableInsufficient");
        } else {
            return failed("RTS-EXEC-017", "unsupportedKind");
        }
        String evidence = "continuation:of=" + original.requestId() + ";requested=" + remaining
                + ";automatic=" + automatic;
        Ae2Request draft = new Ae2Request(nextRequestId, original.orderId(), original.stageId(),
                original.requestId(), original.kind(), original.gridIdentity(), nextTerminalRef, original.key(),
                remaining, 0, Ae2RequestState.DRAFT, 0L, evidence);
        return new Result(Outcome.CONTINUE, draft, "", "continuationDraft");
    }

    private static Result failed(String code, String detail) {
        return new Result(Outcome.FAILED, null, code, detail);
    }

    private static Result none(String detail) {
        return new Result(Outcome.NONE, null, "", detail);
    }
}
