package com.gtnhrts.rts.architect.build.diag;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.ArraySpec;
import com.gtnhrts.rts.api.blueprint.Severity;
import com.gtnhrts.rts.api.build.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Composes read-back progress with the injected P085 verifier; never decides FORMED itself. */
public final class BuildAcceptanceVerifier {
    private final FormationVerifier formationVerifier;
    private final BuildWorldView world;
    public BuildAcceptanceVerifier(FormationVerifier formationVerifier, BuildWorldView world) {
        this.formationVerifier = formationVerifier;
        this.world = world;
    }
    public BuildAcceptanceReport verify(BuildPlan plan, BuildSite site, long currentRevision, long tick,
            String activePlanHash, BuildProgress progress, List<BuildFinding> observed,
            List<StructureSpec> structures, BuildReportEvidence evidence) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(site, "site");
        Objects.requireNonNull(progress, "progress");
        Objects.requireNonNull(structures, "structures");
        Objects.requireNonNull(evidence, "evidence");
        List<BuildFinding> all = new ArrayList<>(observed == null ? List.of() : observed);
        boolean stale = progress.stale() || !plan.planId().equals(progress.planId())
                || !plan.planHash().equals(progress.planHash()) || activePlanHash == null
                || !plan.planHash().equals(activePlanHash) || currentRevision != plan.worldRevision()
                || site.worldRevision() != plan.worldRevision() || progress.revision() != currentRevision;
        BuildEvidence ev = new BuildEvidence("formation", "plan:" + progress.planHash(), "readback",
                Math.max(0, currentRevision), Math.max(0, tick));
        Optional<FormationState> formation = Optional.empty();
        boolean formationOk = true;
        boolean unknown = false;
        if (!stale) {
            if (!structures.isEmpty()) {
                FormationState aggregate = FormationState.FORMED;
                int copies = copyCount(plan);
                if (copies <= 0) {
                    // An array count outside the validated plan limits is not a single-copy success.
                    aggregate = FormationState.UNKNOWN;
                    unknown = true;
                    all.add(BuildFinding.of("RTS-BLD-014", -1, Optional.empty(), "FORMED", "UNKNOWN",
                            "formation-copy-limit", ev));
                } else {
                    for (StructureSpec spec : structures) {
                        for (int copyIndex = 0; copyIndex < copies; copyIndex++) {
                            FormationResult result = verifyCopy(spec, site, copyIndex);
                            if (result == null) {
                                aggregate = aggregate == FormationState.INCOMPLETE ? aggregate : FormationState.UNKNOWN;
                                all.add(BuildFinding.of("RTS-BLD-014", -1, Optional.empty(), "FORMED", "UNKNOWN",
                                        "formation-verifier-unavailable", ev));
                                unknown = true;
                                continue;
                            }
                            if (result.state() == FormationState.UNKNOWN) {
                                aggregate = aggregate == FormationState.INCOMPLETE ? aggregate : FormationState.UNKNOWN;
                                unknown = true;
                            } else if (result.state() == FormationState.INCOMPLETE && aggregate == FormationState.FORMED) {
                                aggregate = FormationState.INCOMPLETE;
                            }
                            if (result.state() != FormationState.FORMED && result.issues().isEmpty()) {
                                String code = result.state() == FormationState.UNKNOWN ? "RTS-BLD-014" : "RTS-BLD-012";
                                all.add(BuildFinding.of(code, -1, Optional.empty(), "FORMED", result.state().name(),
                                        "formation-not-formed", ev));
                            }
                            for (FormationIssue issue : result.issues()) {
                                String code = supportedFormationCode(issue.code());
                                if (code == null) {
                                    code = "RTS-BLD-014";
                                }
                                all.add(BuildFinding.of(code, -1, Optional.of(issue.worldPos()), "FORMED",
                                        result.state().name(), "formation-issue", ev));
                            }
                        }
                    }
                }
                formation = Optional.of(aggregate);
                formationOk = aggregate == FormationState.FORMED;
            }
        }
        if (stale && all.stream().noneMatch(f -> f.code().equals("RTS-BLD-035"))) {
            all.add(BuildFinding.of("RTS-BLD-035", -1, Optional.empty(), "current-plan-and-revision", "stale",
                    "acceptance-revision-or-plan-stale", ev));
        }
        List<BuildFinding> findings = all.stream().distinct().sorted(FINDING_ORDER).toList();
        boolean hasUnknown = findings.stream().anyMatch(f -> f.code().equals("RTS-BLD-014")
                || f.code().equals("RTS-BLD-016"));
        boolean onlyIncomplete = findings.stream().allMatch(f -> f.severity() == Severity.INFO
                || f.code().equals("RTS-BLD-012") || f.code().equals("RTS-BLD-013")
                || f.code().equals("RTS-BLD-019") || f.code().equals("RTS-BLD-020"));
        boolean blockers = findings.stream().anyMatch(f -> f.severity() == Severity.BLOCKER);
        boolean accepted = !stale && progress.remaining() == 0 && progress.blocked() == 0 && progress.failed() == 0
                && !blockers && formationOk && !unknown && findings.stream().noneMatch(f -> f.severity() != Severity.INFO);
        BuildAcceptanceReport.Outcome outcome;
        if (stale) outcome = BuildAcceptanceReport.Outcome.STALE;
        else if (unknown || hasUnknown) outcome = BuildAcceptanceReport.Outcome.UNKNOWN;
        else if (accepted) outcome = BuildAcceptanceReport.Outcome.ACCEPTED;
        else if (blockers && !onlyIncomplete) outcome = BuildAcceptanceReport.Outcome.BLOCKED;
        else outcome = BuildAcceptanceReport.Outcome.INCOMPLETE;
        return new BuildAcceptanceReport(plan.planId(), plan.planHash(), plan.worldRevision(), site.observedAtTick(),
                tick, outcome, accepted, progress, formation, findings, evidence);
    }
    private FormationResult verifyCopy(StructureSpec spec, BuildSite site, int copyIndex) {
        if (formationVerifier == null || world == null) return null;
        try {
            return formationVerifier.verify(spec, site, copyIndex, world);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
    /**
     * Number of array copies that must each pass formation read-back. Mirrors P090's copy formula
     * (counts include copy 0, non-positive counts fold to one) and caps at the validated array
     * placement limit; an out-of-range descriptor fails closed instead of checking only copy 0.
     */
    private static int copyCount(BuildPlan plan) {
        long copies = 1L;
        for (int count : new int[]{plan.array().countX(), plan.array().countY(), plan.array().countZ()}) {
            long axis = Math.max(1, count);
            if (copies > ArraySpec.MAX_ARRAY_COPIES / axis) return 0;
            copies *= axis;
        }
        return copies <= 0 || copies > ArraySpec.MAX_ARRAY_COPIES ? 0 : (int) copies;
    }
    private static String supportedFormationCode(String raw) {
        if (raw == null) return null;
        String code = raw.startsWith("RTS-BLD-") ? raw : raw.matches("[0-9]{3}") ? "RTS-BLD-" + raw : null;
        try { return BuildDiagCodeMap.mapping(code).code(); }
        catch (RuntimeException unsupported) { return null; }
    }
    public static final Comparator<BuildFinding> FINDING_ORDER = Comparator
            .comparingInt(BuildFinding::stepIndex)
            .thenComparing(f -> f.worldPos().isPresent(), Comparator.reverseOrder())
            .thenComparing(f -> f.worldPos().map(GridPos::x).orElse(Integer.MAX_VALUE))
            .thenComparing(f -> f.worldPos().map(GridPos::y).orElse(Integer.MAX_VALUE))
            .thenComparing(f -> f.worldPos().map(GridPos::z).orElse(Integer.MAX_VALUE))
            .thenComparing(BuildFinding::code).thenComparing(BuildFinding::expected)
            .thenComparing(BuildFinding::actual).thenComparing(BuildFinding::detail);
}
