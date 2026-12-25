package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.archcore.wire.model.WireObservedCell;
import com.gtnhrts.rts.archcore.wire.model.WireObservedView;
import com.gtnhrts.rts.api.wire.LoadState;
import com.gtnhrts.rts.api.wire.WireRoute;
import com.gtnhrts.rts.api.wire.WiringFamily;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Conservative load verifier: VERIFIED only from explicit capacity/load/voltage or AE-channel basis. */
public final class WireLoadVerifier {
    public record Evidence(String basis, boolean capacityKnown, boolean declaredLoadKnown,
            boolean voltageMatched, boolean channelBoundaryConfirmed) {
        public Evidence {
            basis = basis == null ? "" : basis.trim();
        }
    }
    private final Map<GridPos, Evidence> evidence;
    public WireLoadVerifier(Map<GridPos, Evidence> explicitEvidence) {
        this.evidence = Map.copyOf(Objects.requireNonNull(explicitEvidence, "explicitEvidence"));
    }
    public static WireLoadVerifier none() { return new WireLoadVerifier(Map.of()); }
    public static WireLoadVerifier withEvidence(Map<GridPos, Evidence> explicit) {
        return new WireLoadVerifier(explicit);
    }
    public WireLoadVerification verify(WiringSpec spec, WireRoute route, WireObservedView observed,
            WireReadbackResult readback) {
        if (spec == null || route == null) return new WireLoadVerification(Map.of(), false, "invalid-input");
        LinkedHashMap<GridPos, LoadState> states = new LinkedHashMap<>();
        int verified = 0;
        for (GridPos pos : route.path()) {
            boolean eligible = false;
            Evidence fact = evidence.get(pos);
            if (fact != null && observed != null && readback != null && readback.ok() && observed.loaded(pos)) {
                Optional<WireObservedCell> cell = observed.wireAt(pos);
                boolean matchingWire = cell != null && cell.isPresent()
                        && spec.cableId().equals(cell.get().cableId());
                boolean explicit = !fact.basis().isEmpty() && fact.capacityKnown() && fact.declaredLoadKnown()
                        && (spec.family() == WiringFamily.AE_CABLE ? fact.channelBoundaryConfirmed()
                        : fact.voltageMatched());
                eligible = matchingWire && explicit;
            }
            states.put(pos, eligible ? LoadState.VERIFIED : LoadState.UNVERIFIED);
            if (eligible) verified++;
        }
        boolean all = !states.isEmpty() && verified == states.size();
        String summary = "basis=explicit;verified=" + verified + ";unverified=" + (states.size() - verified);
        return new WireLoadVerification(states, all, summary);
    }
}
