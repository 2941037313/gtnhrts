package com.gtnhrts.rts.autocore.production.line;

import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.IoRole;
import com.gtnhrts.rts.api.plan.LineBinding;
import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.api.plan.OutputPolicy;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.autocore.production.collect.OutputClassifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Frozen line/binding projection for one external IO collection gate. P070 consumes P069-supplied
 * LineBinding/ExternalIoBinding and never persists/recreates them. PASSIVE plans are represented
 * only to reject collection (observer is the read-only path).
 */
public record LineCollectPlan(LineBinding line, ExternalIoBinding binding, List<OutputSpec> outputs,
        Map<String, Integer> expectedOutputs, Map<String, Integer> receivedOutputs,
        Map<String, Integer> receivedExtras, OutputPolicy policy, boolean creditExtras,
        boolean sharedOutputReady) {
    public LineCollectPlan {
        Objects.requireNonNull(line, "line");
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(policy, "policy");
        if (!line.lineId().equals(binding.lineId())) {
            throw new IllegalArgumentException("line and binding lineId differ");
        }
        if (line.mode() == LineMode.PASSIVE) {
            if (binding.role() != IoRole.PASSIVE_OUTPUT) {
                throw new IllegalArgumentException("PASSIVE line needs PASSIVE_OUTPUT binding");
            }
        } else if (binding.role() != IoRole.OUTPUT) {
            throw new IllegalArgumentException("PROXY/BLACK_BOX external collection needs OUTPUT binding");
        }
        outputs = List.copyOf(Objects.requireNonNull(outputs, "outputs"));
        Map<String, OutputSpec> specs = OutputClassifier.byKey(outputs);
        OutputClassifier.classify(outputs);
        expectedOutputs = copy(expectedOutputs, "expectedOutputs");
        receivedOutputs = copy(receivedOutputs, "receivedOutputs");
        receivedExtras = copy(receivedExtras, "receivedExtras");
        if (line.mode() == LineMode.PASSIVE) {
            if (!expectedOutputs.isEmpty() || !receivedOutputs.isEmpty() || !receivedExtras.isEmpty()) {
                throw new IllegalArgumentException("PASSIVE line plan cannot carry supply/completion counts");
            }
        } else {
            for (String key : expectedOutputs.keySet()) {
                if (!specs.containsKey(key)) throw new IllegalArgumentException("expected key has no OutputSpec");
            }
            for (String key : receivedOutputs.keySet()) {
                OutputSpec spec = specs.get(key);
                if (spec == null || (!OutputClassifier.requiresCountedTarget(spec) && spec.role() != OutputRole.PRIMARY)) {
                    throw new IllegalArgumentException("receivedOutputs accepts only primary/guaranteed outputs");
                }
            }
            for (String key : receivedExtras.keySet()) {
                OutputSpec spec = specs.get(key);
                if (spec == null || spec.role() != OutputRole.EXTRA || spec.guaranteed()) {
                    throw new IllegalArgumentException("receivedExtras accepts only chanced EXTRA outputs");
                }
            }
            for (OutputSpec spec : outputs) {
                String key = OutputClassifier.key(spec);
                boolean counted = spec.role() == OutputRole.PRIMARY
                        || (spec.role() == OutputRole.EXTRA && spec.guaranteed() && creditExtras);
                if (counted && !expectedOutputs.containsKey(key)) {
                    throw new IllegalArgumentException("missing expected output for credited/primary output");
                }
            }
        }
    }

    public static LineCollectPlan bind(LineBinding line, ExternalIoBinding binding, List<OutputSpec> outputs,
            Map<String, Integer> expectedOutputs, Map<String, Integer> receivedOutputs,
            Map<String, Integer> receivedExtras, OutputPolicy policy, boolean creditExtras) {
        return new LineCollectPlan(line, binding, outputs, expectedOutputs, receivedOutputs, receivedExtras, policy,
                creditExtras, true);
    }

    public LineCollectPlan withSharedOutputReady(boolean ready) {
        return new LineCollectPlan(line, binding, outputs, expectedOutputs, receivedOutputs, receivedExtras, policy,
                creditExtras, ready);
    }

    public boolean passive() {
        return line.mode() == LineMode.PASSIVE;
    }

    public boolean collectable() {
        return !passive() && line.enabled() && binding.role() == IoRole.OUTPUT;
    }

    public int expectedFor(String key) {
        return expectedOutputs.getOrDefault(key, 0);
    }

    /** Outputs participating in the P067 completion gate; uncredited guaranteed extras are omitted. */
    public List<OutputSpec> gateOutputs() {
        if (passive()) return List.of();
        List<OutputSpec> selected = new ArrayList<>();
        for (OutputSpec spec : outputs) {
            if (!creditExtras && spec.role() == OutputRole.EXTRA && spec.guaranteed()) continue;
            selected.add(spec);
        }
        return List.copyOf(selected);
    }

    public Map<String, Integer> gateExpectedOutputs() {
        TreeMap<String, Integer> out = new TreeMap<>();
        for (OutputSpec spec : gateOutputs()) {
            if (OutputClassifier.requiresCountedTarget(spec)) {
                out.put(OutputClassifier.key(spec), expectedOutputs.getOrDefault(OutputClassifier.key(spec), 0));
            }
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(out));
    }

    public Map<String, Integer> gateReceivedOutputs() {
        TreeMap<String, Integer> out = new TreeMap<>();
        for (OutputSpec spec : gateOutputs()) {
            String key = OutputClassifier.key(spec);
            if (receivedOutputs.containsKey(key)) out.put(key, receivedOutputs.get(key));
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(out));
    }

    public Map<String, Integer> gateReceivedExtras() {
        TreeMap<String, Integer> out = new TreeMap<>();
        for (OutputSpec spec : gateOutputs()) {
            String key = OutputClassifier.key(spec);
            if (receivedExtras.containsKey(key)) out.put(key, receivedExtras.get(key));
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(out));
    }

    private static Map<String, Integer> copy(Map<String, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        TreeMap<String, Integer> sorted = new TreeMap<>();
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), name + " key");
            Integer value = Objects.requireNonNull(entry.getValue(), name + " value");
            if (key.isBlank() || value < 0) throw new IllegalArgumentException(name + " key/amount");
            sorted.put(key, value);
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }
}
