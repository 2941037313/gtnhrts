package com.gtnhrts.rts.addons.crops.plan;

import com.gtnhrts.rts.addons.crops.model.CropCatalog;
import com.gtnhrts.rts.addons.crops.model.CropField;
import com.gtnhrts.rts.addons.crops.model.FieldEvaluation;
import com.gtnhrts.rts.addons.crops.model.FieldOrder;
import com.gtnhrts.rts.addons.crops.model.FieldSet;
import com.gtnhrts.rts.addons.crops.model.FieldSetValidator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * P121 field snapshot plus per-field evaluations. Only VALID, current-catalog, non-disabled fields
 * with crop cells are usable; missing/UNKNOWN is reported, never assumed suitable. FieldOrder is
 * P121 priority ascending then fieldId.
 */
public record CropFieldModel(FieldSet fields, Map<String, FieldEvaluation> evaluations) {
    public CropFieldModel {
        Objects.requireNonNull(fields, "fields");
        Objects.requireNonNull(evaluations, "evaluations");
        LinkedHashMap<String, FieldEvaluation> copy = new LinkedHashMap<>();
        for (Map.Entry<String, FieldEvaluation> entry : evaluations.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                throw new IllegalArgumentException("null evaluation entry");
            }
            copy.put(entry.getKey(), entry.getValue());
        }
        evaluations = Map.copyOf(copy);
    }

    public static CropFieldModel unverified(FieldSet fields) {
        return new CropFieldModel(fields, Map.of());
    }

    public record Selection(List<CropField> usable, List<String> missing, List<CropPlanDiagnostic> diagnostics) {
        public Selection {
            usable = List.copyOf(usable);
            missing = List.copyOf(missing);
            diagnostics = List.copyOf(diagnostics);
        }

        public boolean isEmpty() {
            return usable.isEmpty();
        }
    }

    public Selection select(CropCatalog catalog, CropPolicy policy) {
        Objects.requireNonNull(catalog, "catalog");
        Objects.requireNonNull(policy, "policy");
        List<String> missing = new ArrayList<>();
        List<CropPlanDiagnostic> diagnostics = new ArrayList<>();
        FieldSetValidator.Result structural = FieldSetValidator.validate(fields);
        if (!structural.valid()) {
            for (String reason : structural.reasonCodes()) {
                if (missing.size() < 32) {
                    missing.add("field-structure:" + reason);
                }
            }
            diagnostics.add(CropPlanDiagnostic.field("structure"));
            return new Selection(List.of(), missing, diagnostics);
        }
        List<CropField> ordered = new ArrayList<>(new FieldOrder(fields).fields());
        if (!policy.fieldPriority().isEmpty()) {
            Map<String, Integer> rank = new LinkedHashMap<>();
            for (int i = 0; i < policy.fieldPriority().size(); i++) {
                rank.put(policy.fieldPriority().get(i), i);
            }
            ordered.sort(Comparator.comparingInt((CropField field) -> {
                Integer index = rank.get(field.fieldId());
                return index == null ? Integer.MAX_VALUE : index;
            }));
        }
        List<CropField> usable = new ArrayList<>();
        for (CropField field : ordered) {
            if (field.disabled()) {
                continue;
            }
            FieldEvaluation evaluation = evaluations.get(field.fieldId());
            String reason = null;
            if (evaluation == null) {
                reason = "field-unverified:" + field.fieldId();
            } else if (!catalog.version().equals(evaluation.catalogVersion())) {
                reason = "field-stale:" + field.fieldId();
            } else if (evaluation.status() == FieldEvaluation.Status.UNKNOWN) {
                reason = "field-unverified:" + field.fieldId();
            } else if (evaluation.status() == FieldEvaluation.Status.INVALID) {
                reason = "field-unsuitable:" + field.fieldId();
            } else if (field.cropCells().isEmpty()) {
                reason = "field-no-crops:" + field.fieldId();
            }
            if (reason != null) {
                missing.add(reason);
                diagnostics.add(CropPlanDiagnostic.field(reason));
                continue;
            }
            if (usable.size() < policy.maxFields()) {
                usable.add(field);
            }
        }
        if (usable.isEmpty() && missing.isEmpty()) {
            missing.add("field:none");
            diagnostics.add(CropPlanDiagnostic.field("none"));
        }
        return new Selection(usable, missing, diagnostics);
    }
}
