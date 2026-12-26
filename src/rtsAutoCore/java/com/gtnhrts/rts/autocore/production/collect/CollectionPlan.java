package com.gtnhrts.rts.autocore.production.collect;

import com.gtnhrts.rts.api.plan.MachineRun;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Explicit OutputSpec projection plus receipted count maps. C05 MachineRun's string/integer
 * maps cannot recover chanceBp/role, so callers must supply the projection from the plan's
 * recipe/catalog; this record validates that projection without redefining C04/C05 types.
 */
public record CollectionPlan(String runId, String recipeRef, int batches, List<OutputSpec> outputs,
        Map<String, Integer> expectedOutputs, Map<String, Integer> receivedOutputs,
        Map<String, Integer> receivedExtras) {
    public CollectionPlan {
        requireText(runId, "runId");
        requireText(recipeRef, "recipeRef");
        if (batches < 0) throw new IllegalArgumentException("batches must be >= 0");
        outputs = List.copyOf(Objects.requireNonNull(outputs, "outputs"));
        OutputClassifier.Classification classification = OutputClassifier.classify(outputs);
        expectedOutputs = nonNegative(expectedOutputs, "expectedOutputs");
        receivedOutputs = nonNegative(receivedOutputs, "receivedOutputs");
        receivedExtras = nonNegative(receivedExtras, "receivedExtras");
        Map<String, OutputSpec> specs = OutputClassifier.byKey(outputs);
        for (OutputSpec spec : outputs) {
            String key = OutputClassifier.key(spec);
            if (OutputClassifier.requiresCountedTarget(spec) && !expectedOutputs.containsKey(key)) {
                throw new IllegalArgumentException("missing expectedOutputs for primary/guaranteed output");
            }
        }
        for (String key : expectedOutputs.keySet()) {
            if (!specs.containsKey(key)) throw new IllegalArgumentException("expected key has no OutputSpec");
        }
        for (String key : receivedOutputs.keySet()) {
            if (!specs.containsKey(key)) throw new IllegalArgumentException("received key has no OutputSpec");
            if (!expectedOutputs.containsKey(key)) {
                throw new IllegalArgumentException("receivedOutputs key is not an expected counted output");
            }
        }
        for (String key : receivedExtras.keySet()) {
            OutputSpec spec = specs.get(key);
            if (spec == null || spec.role() != com.gtnhrts.rts.api.recipe.OutputRole.EXTRA || spec.guaranteed()) {
                throw new IllegalArgumentException("receivedExtras only accepts chanced EXTRA outputs");
            }
        }
        // Validate classifier can reconstruct all categories and primary uniqueness.
        Objects.requireNonNull(classification, "classification");
    }

    public static CollectionPlan from(MachineRun run, List<OutputSpec> outputs) {
        Objects.requireNonNull(run, "run");
        Objects.requireNonNull(outputs, "outputs");
        return new CollectionPlan(run.runId(), run.recipeRef(), run.batches(), outputs, run.expectedOutputs(),
                run.receivedOutputs(), run.receivedExtras());
    }

    public OutputClassifier.Classification classification() {
        return OutputClassifier.classify(outputs);
    }

    public OutputSpec spec(String key) {
        return OutputClassifier.byKey(outputs).get(key);
    }

    public int expectedFor(String key) {
        return expectedOutputs.getOrDefault(key, 0);
    }

    public int receivedFor(String key) {
        return receivedOutputs.getOrDefault(key, 0);
    }

    private static Map<String, Integer> nonNegative(Map<String, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        LinkedHashMap<String, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), name + " key");
            Integer value = Objects.requireNonNull(entry.getValue(), name + " value");
            if (key.isBlank() || value < 0) throw new IllegalArgumentException(name + " must be non-blank/non-negative");
            copy.put(key, value);
        }
        return Collections.unmodifiableMap(copy);
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
    }
}
