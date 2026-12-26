package com.gtnhrts.rts.autocore.production.ae2;

import com.gtnhrts.rts.api.plan.Ae2Request;
import com.gtnhrts.rts.api.plan.Ae2RequestKind;
import java.util.Objects;

/**
 * Pure craftability gate. A craft request is allowed only when the network is confirmed and the
 * terminal craftable count is explicitly confirmed to cover the requested amount. This gate never
 * writes an AE2 pattern, plans a CPU, encodes a packet or degrades to an unconfirmed request.
 */
public final class Ae2CraftGate {
    public record CraftObservation(boolean confirmed, int craftable, String sourceRef, String code, String detail) {
        public CraftObservation {
            if (craftable < 0) throw new IllegalArgumentException("craftable must be >= 0");
            if (sourceRef == null || sourceRef.isBlank() || sourceRef.length() > 128)
                throw new IllegalArgumentException("sourceRef must be a bounded non-blank token");
            code = code == null ? "" : code;
            detail = detail == null ? "" : detail;
            if (!code.isEmpty() && !code.matches("RTS-[A-Z0-9]+-[0-9]{3}"))
                throw new IllegalArgumentException("craft observation code must be stable");
            if (!detail.isEmpty() && !detail.matches("[A-Za-z0-9_.:+-]{1,96}"))
                throw new IllegalArgumentException("craft observation detail must be a stable token");
        }

        public static CraftObservation unconfirmed(String sourceRef, String code, String detail) {
            return new CraftObservation(false, 0, sourceRef, code, detail);
        }
    }

    public record Decision(boolean allowed, String code, String detail) {
        public Decision {
            Objects.requireNonNull(code, "code");
            if (detail == null || detail.isBlank() || detail.length() > 96)
                throw new IllegalArgumentException("detail must be a bounded stable token");
        }
    }

    private Ae2CraftGate() { }

    public static Decision check(Ae2Request draft, Ae2NetworkGate.Result network, CraftObservation observation) {
        Objects.requireNonNull(draft, "draft");
        if (draft.kind() != Ae2RequestKind.CRAFT_REQUEST)
            return new Decision(false, Ae2NetworkGate.NETWORK_UNKNOWN, "notCraftRequest");
        if (network == null || !network.usable()) {
            String code = network == null ? Ae2NetworkGate.NETWORK_UNKNOWN : network.code();
            String detail = network == null ? "networkUnknown" : network.detail();
            return new Decision(false, code.isEmpty() ? Ae2NetworkGate.NETWORK_UNKNOWN : code, detail);
        }
        if (observation == null || !observation.confirmed())
            return new Decision(false, Ae2NetworkGate.NETWORK_UNKNOWN, "craftableUnconfirmed");
        if (draft.requested() <= 0 || observation.craftable() < draft.requested())
            return new Decision(false, Ae2NetworkGate.NETWORK_UNKNOWN, "craftableInsufficient");
        return new Decision(true, "", "craftableConfirmed");
    }
}
