package com.gtnhrts.rts.automation.storage.policy;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.autocore.policy.PolicyConflict;
import com.gtnhrts.rts.autocore.policy.PolicyEvaluator;
import com.gtnhrts.rts.autocore.policy.PolicySnapshot;
import com.gtnhrts.rts.autocore.policy.PolicyVerdict;
import com.gtnhrts.rts.autocore.policy.TargetMask;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Read-only projection seam for P111; callers receive snapshots/verdicts, never files or stores. */
public final class PolicyViewSource {
    private final PolicyRepository repository;
    private final PolicyEvaluator evaluator = new PolicyEvaluator();

    public PolicyViewSource(PolicyRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    public Optional<PolicySnapshot> snapshot() {
        return repository.snapshot();
    }

    public PolicyVerdict evaluate(int dimension, TargetMask targetKind, String targetKey,
            GridPos pos, PolicyEvaluator.Action action, long revision, boolean worldLoaded) {
        PolicySnapshot snapshot = repository.snapshot().orElse(null);
        return evaluator.evaluate(snapshot, dimension, targetKind, targetKey, pos, action,
                revision, worldLoaded, snapshot != null);
    }

    public List<PolicyConflict> conflicts(PolicyVerdict verdict, String targetKey) {
        if (verdict == null || !"RTS-POL-007".equals(verdict.code()) || verdict.conflictIds().isEmpty()) {
            return List.of();
        }
        return List.of(new PolicyConflict(targetKey, List.copyOf(verdict.conflictIds()), verdict.reason()));
    }
}
