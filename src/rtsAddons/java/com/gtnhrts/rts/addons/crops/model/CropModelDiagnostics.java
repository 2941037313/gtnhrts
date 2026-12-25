package com.gtnhrts.rts.addons.crops.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Aggregates only stable reason code, affected axis/category and count in the {@code CROPS.MODEL.*}
 * segment. No world coordinates, field ids, display names, NBT or old data ever enter an entry.
 */
public final class CropModelDiagnostics {

    public static final String PREFIX = "CROPS.MODEL.";

    public record Entry(String code, String category, int count, String messageKey) {

        public Entry {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(category, "category");
            Objects.requireNonNull(messageKey, "messageKey");
            if (!code.startsWith(PREFIX) || count <= 0) {
                throw new IllegalArgumentException("diagnostic entries need a CROPS.MODEL.* code and a positive count");
            }
        }
    }

    private CropModelDiagnostics() {
    }

    public static List<Entry> summarize(FieldEvaluation evaluation) {
        Objects.requireNonNull(evaluation, "evaluation");
        return fromIssues(evaluation.issues());
    }

    public static List<Entry> summarize(FieldSetValidator.Result validation) {
        Objects.requireNonNull(validation, "validation");
        return fromIssues(validation.issues());
    }

    public static List<Entry> summarizeAll(Collection<FieldEvaluation> evaluations) {
        Objects.requireNonNull(evaluations, "evaluations");
        List<FieldIssue> issues = new ArrayList<>();
        for (FieldEvaluation evaluation : evaluations) {
            issues.addAll(Objects.requireNonNull(evaluation, "evaluation").issues());
        }
        return fromIssues(issues);
    }

    private static List<Entry> fromIssues(Collection<FieldIssue> issues) {
        Map<String, Integer> counts = new TreeMap<>();
        Map<String, FieldIssue.Code> codes = new TreeMap<>();
        for (FieldIssue issue : issues) {
            FieldIssue present = Objects.requireNonNull(issue, "issue");
            counts.merge(present.reasonCode(), 1, Integer::sum);
            codes.putIfAbsent(present.reasonCode(), present.code());
        }
        List<Entry> entries = new ArrayList<>();
        for (Map.Entry<String, Integer> count : counts.entrySet()) {
            FieldIssue.Code code = codes.get(count.getKey());
            entries.add(new Entry(code.reasonCode(), code.category(), count.getValue(), code.messageKey()));
        }
        return List.copyOf(entries);
    }
}
