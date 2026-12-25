package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import java.util.Objects;
import java.util.Optional;

/** Default protects running, non-empty, stored-energy and active-process work; stale or unknown is UNKNOWN. */
public final class WorkInProgressGuard implements ProtectionSourceProvider {
    private final WorkFactsSource source;
    public WorkInProgressGuard(WorkFactsSource source) { this.source = Objects.requireNonNull(source, "source"); }
    public Optional<WorkFacts> observe(GridPos pos, long revision) { try { return source.read(pos, revision); } catch (RuntimeException failure) { return Optional.empty(); } }
    @Override public ProtectionVerdict check(GridPos pos, SafetyAction action, long revision) {
        Optional<WorkFacts> observed = observe(pos, revision);
        if (observed == null || observed.isEmpty()) return new ProtectionVerdict(ProtectionDecision.UNKNOWN, ProtectionSource.IN_PROGRESS, "work facts unknown");
        WorkFacts w = observed.get();
        if (!w.target().equals(pos) || w.observedRevision() != revision || w.state() == WorkFacts.WorkState.UNKNOWN)
            return new ProtectionVerdict(ProtectionDecision.UNKNOWN, ProtectionSource.IN_PROGRESS, w.state() == WorkFacts.WorkState.UNKNOWN ? "work state unknown" : "work facts stale");
        return switch (w.state()) {
            case IDLE_EMPTY -> new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.IN_PROGRESS, "idle and empty");
            case RUNNING, HAS_CONTENTS, HAS_ENERGY, ACTIVE_PROCESS -> new ProtectionVerdict(ProtectionDecision.DENY, ProtectionSource.IN_PROGRESS, "work in progress: " + w.state());
            case UNKNOWN -> new ProtectionVerdict(ProtectionDecision.UNKNOWN, ProtectionSource.IN_PROGRESS, "work state unknown");
        };
    }
    public SafetyVerdict evaluate(GridPos pos, SafetyAction action, long revision) {
        ProtectionVerdict v = check(pos, action, revision);
        if (v.decision() == ProtectionDecision.ALLOW) return SafetyCodes.allow(ProtectionSource.IN_PROGRESS, revision);
        if (v.decision() == ProtectionDecision.DENY) return SafetyCodes.deny(SafetyCodes.PROTECTION_DENIED, ProtectionSource.IN_PROGRESS, v.reason(), java.util.List.of("IN_PROGRESS"), revision);
        return SafetyCodes.unknown(SafetyCodes.PROTECTION_UNKNOWN, ProtectionSource.IN_PROGRESS, v.reason(), revision);
    }
}
