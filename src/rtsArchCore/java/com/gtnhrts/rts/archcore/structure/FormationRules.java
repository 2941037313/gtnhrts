package com.gtnhrts.rts.archcore.structure;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.world.TriState;
import java.util.*;

/** Frozen tri-state formation evaluator. Only matched world cells + readable controller confirmation yield FORMED. */
public final class FormationRules {
    private FormationRules() { }
    public static FormationResult evaluate(StructureTemplate template, FormationEvidence evidence) {
        Objects.requireNonNull(template, "template"); Objects.requireNonNull(evidence, "evidence");
        if (template.variable()) return unknown(evidence, template.templateId(), "variable_template_not_fixed");
        StructureSpec spec = template.toSpec();
        StructureMatcher.Match match = StructureMatcher.match(spec, evidence);
        List<FormationIssue> issues = new ArrayList<>(match.issues());
        ControllerFacts c = evidence.controller();
        String base = "template=" + template.templateId() + " revision=" + evidence.worldRevision()
                + " tick=" + evidence.observedAtTick();
        // 1. Unloaded/unknown world observations always win, never treated as air/missing/matched.
        if (!evidence.chunksLoaded() || match.unknown() > 0)
            return result(FormationState.UNKNOWN, evidence.controllerWorld(), issues, base
                    + " controller=" + ctrl(c) + " unknown=" + Math.max(1, match.unknown()) + " result=UNKNOWN:016");
        // Scan issues with priority semantics are merged before declaring a formed state.
        List<String> scanCodes = new ArrayList<>();
        for (FormationIssue issue : evidence.scanIssues()) scanCodes.add(issue.code());
        if (scanCodes.contains(StructureCodes.UNLOADED)) {
            issues.addAll(evidence.scanIssues());
            return result(FormationState.UNKNOWN, evidence.controllerWorld(), issues, base + " scan=UNLOADED result=UNKNOWN:016");
        }
        if (scanCodes.contains(StructureCodes.UNREADABLE)) {
            issues.addAll(evidence.scanIssues());
            return result(FormationState.UNKNOWN, evidence.controllerWorld(), issues, base + " scan=UNREADABLE result=UNKNOWN:014");
        }
        // 2. Missing required cells -> INCOMPLETE 012.
        if (match.missing() > 0) {
            issues.addAll(evidence.scanIssues());
            return result(FormationState.INCOMPLETE, evidence.controllerWorld(), issues, base
                    + " controller=" + ctrl(c) + " missing=" + match.missing() + " result=INCOMPLETE:012");
        }
        // 3. Mismatch/optional wrong block/orientation -> INCOMPLETE 013.
        if (match.mismatched() > 0) {
            issues.addAll(evidence.scanIssues());
            return result(FormationState.INCOMPLETE, evidence.controllerWorld(), issues, base
                    + " controller=" + ctrl(c) + " mismatch=" + match.mismatched() + " result=INCOMPLETE:013");
        }
        if (scanCodes.contains(StructureCodes.MISSING)) {
            issues.addAll(evidence.scanIssues());
            return result(FormationState.INCOMPLETE, evidence.controllerWorld(), issues, base + " scan=MISSING result=INCOMPLETE:012");
        }
        if (scanCodes.contains(StructureCodes.MISMATCH)) {
            issues.addAll(evidence.scanIssues());
            return result(FormationState.INCOMPLETE, evidence.controllerWorld(), issues, base + " scan=MISMATCH result=INCOMPLETE:013");
        }
        // 4. Controller unreadable/unsupported/unknown error classification.
        if (!c.readable() || !c.supported() || c.errorKind() == ControllerErrorKind.UNSUPPORTED || c.errorKind() == ControllerErrorKind.UNKNOWN) {
            issues.add(new FormationIssue(StructureCodes.UNREADABLE, evidence.controllerWorld(), "controller_unreadable_or_unsupported"));
            return result(FormationState.UNKNOWN, evidence.controllerWorld(), issues, base
                    + " controller=" + ctrl(c) + " result=UNKNOWN:014");
        }
        // 5. Classified structure errors from controller.
        if (c.errorKind() == ControllerErrorKind.STRUCTURE_MISSING) {
            issues.add(new FormationIssue(StructureCodes.MISSING, evidence.controllerWorld(), "controller_structure_missing"));
            return result(FormationState.INCOMPLETE, evidence.controllerWorld(), issues, base
                    + " controller=" + ctrl(c) + " result=INCOMPLETE:012");
        }
        if (c.errorKind() == ControllerErrorKind.STRUCTURE_MISMATCH) {
            issues.add(new FormationIssue(StructureCodes.MISMATCH, evidence.controllerWorld(), "controller_structure_mismatch"));
            return result(FormationState.INCOMPLETE, evidence.controllerWorld(), issues, base
                    + " controller=" + ctrl(c) + " result=INCOMPLETE:013");
        }
        // MAINTENANCE is reported downstream, not a structural formation failure.
        if (c.formedFlag() == TriState.UNKNOWN) {
            issues.add(new FormationIssue(StructureCodes.UNREADABLE, evidence.controllerWorld(), "controller_formed_flag_unknown"));
            return result(FormationState.UNKNOWN, evidence.controllerWorld(), issues, base
                    + " controller=" + ctrl(c) + " result=UNKNOWN:014");
        }
        if (c.formedFlag() == TriState.NO) {
            issues.add(new FormationIssue(StructureCodes.MISSING, evidence.controllerWorld(), "controller_not_formed"));
            return result(FormationState.INCOMPLETE, evidence.controllerWorld(), issues, base
                    + " controller=" + ctrl(c) + " result=INCOMPLETE:012");
        }
        return result(FormationState.FORMED, evidence.controllerWorld(), issues, base
                + " controller=" + ctrl(c) + " matched=" + match.matched() + " optional_missing=" + match.optionalMissing()
                + " maintenance=" + c.maintenanceDue() + " result=FORMED");
    }
    private static FormationResult result(FormationState state, GridPos controllerWorld, List<FormationIssue> issues, String evidence) {
        List<FormationIssue> unique = new ArrayList<>(new LinkedHashSet<>(issues));
        unique.sort(Comparator.comparing(FormationIssue::code).thenComparing(FormationIssue::detail));
        return new FormationResult(state, controllerWorld, List.copyOf(unique), evidence);
    }
    private static FormationResult unknown(FormationEvidence e, String templateId, String reason) {
        return new FormationResult(FormationState.UNKNOWN, e.controllerWorld(),
                List.of(new FormationIssue(StructureCodes.UNREADABLE, e.controllerWorld(), reason)),
                "template=" + templateId + " revision=" + e.worldRevision() + " tick=" + e.observedAtTick() + " result=UNKNOWN:014");
    }
    private static String ctrl(ControllerFacts c) {
        return "readable=" + c.readable() + ",supported=" + c.supported() + ",formed=" + c.formedFlag()
                + ",error=" + c.errorKind() + ",raw=" + c.rawErrorCode() + ",maintenance=" + c.maintenanceDue();
    }
}
