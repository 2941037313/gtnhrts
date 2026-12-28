package com.gtnhrts.rts.ui.page.recipe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Read-only recipe tree projection with stable keys; never sorts, solves or computes costs. */
public record RecipeTreeState(String revision, boolean loading, boolean stale, boolean unavailable,
        List<Node> nodes, List<String> rootKeys, List<String> problems) {
    public enum Availability {
        AVAILABLE,
        UNAVAILABLE,
        UNKNOWN
    }

    public record Material(String key, String labelKey, long amount, long available, long missing) {
        public Material {
            if (key == null || key.isBlank() || amount < 0 || available < 0 || missing < 0) {
                throw new IllegalArgumentException("invalid material line");
            }
        }
    }

    public record Step(String stepKey, String detailKey, int ordinal) {
        public Step {
            if (stepKey == null || stepKey.isBlank()) throw new IllegalArgumentException("stepKey required");
        }
    }

    public record Alternative(String recipeKey, String labelKey, boolean alternative, Availability availability,
            List<String> factKeys) {
        public Alternative {
            if (recipeKey == null || recipeKey.isBlank()) throw new IllegalArgumentException("recipeKey required");
            Objects.requireNonNull(availability, "availability");
            factKeys = List.copyOf(Objects.requireNonNull(factKeys, "factKeys"));
        }
    }

    public record Node(String nodeKey, String parentKey, String labelKey, String productKey, String recipeKey,
            List<String> recipeKeys, List<Material> inputs, List<Step> steps, List<String> gapKeys,
            List<Alternative> alternatives, Availability availability, List<String> childKeys, boolean selected) {
        public Node {
            if (nodeKey == null || nodeKey.isBlank()) throw new IllegalArgumentException("nodeKey required");
            if (recipeKey == null) recipeKey = "";
            recipeKeys = List.copyOf(Objects.requireNonNull(recipeKeys, "recipeKeys"));
            inputs = List.copyOf(Objects.requireNonNull(inputs, "inputs"));
            steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
            gapKeys = List.copyOf(Objects.requireNonNull(gapKeys, "gapKeys"));
            alternatives = List.copyOf(Objects.requireNonNull(alternatives, "alternatives"));
            Objects.requireNonNull(availability, "availability");
            childKeys = List.copyOf(Objects.requireNonNull(childKeys, "childKeys"));
        }
    }

    public record Snapshot(boolean loading, boolean unavailable, String revision, List<Node> nodes,
            List<String> problems) {
        public Snapshot {
            if (revision == null) revision = "";
            nodes = List.copyOf(Objects.requireNonNull(nodes, "nodes"));
            problems = List.copyOf(Objects.requireNonNull(problems, "problems"));
        }
    }

    @FunctionalInterface
    public interface ReadPort {
        Snapshot read();
    }

    public RecipeTreeState {
        if (revision == null) revision = "";
        nodes = List.copyOf(Objects.requireNonNull(nodes, "nodes"));
        rootKeys = List.copyOf(Objects.requireNonNull(rootKeys, "rootKeys"));
        problems = List.copyOf(Objects.requireNonNull(problems, "problems"));
    }

    public static RecipeTreeState empty() {
        return new RecipeTreeState("", false, false, false, List.of(), List.of(), List.of());
    }

    /**
     * Keyed incremental merge: retains previous view during loading/unavailable refresh; replaces
     * only when a new usable snapshot arrives, preserving input order and never sorting/recomputing.
     */
    public static RecipeTreeState merge(RecipeTreeState previous, Snapshot incoming) {
        RecipeTreeState old = previous == null ? empty() : previous;
        if (incoming == null || incoming.unavailable()) {
            return new RecipeTreeState(old.revision(), false, true, true, old.nodes(), old.rootKeys(),
                    incoming == null ? List.of("unavailable") : incoming.problems());
        }
        if (incoming.loading() && incoming.nodes().isEmpty()) {
            return new RecipeTreeState(old.revision(), true, true, false, old.nodes(), old.rootKeys(),
                    incoming.problems());
        }
        LinkedHashMap<String, Node> unique = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>(incoming.problems());
        boolean duplicate = false;
        for (Node node : incoming.nodes()) {
            if (unique.putIfAbsent(node.nodeKey(), node) != null) duplicate = true;
        }
        if (duplicate) problems.add("duplicate-node-key");
        List<String> roots = new ArrayList<>();
        for (Node node : unique.values()) {
            if (node.parentKey() != null && !node.parentKey().isBlank()
                    && !unique.containsKey(node.parentKey())) {
                problems.add("missing-parent:" + node.parentKey());
            }
            if (node.parentKey() == null || node.parentKey().isBlank()) roots.add(node.nodeKey());
        }
        boolean same = incoming.revision().equals(old.revision()) && List.copyOf(unique.values()).equals(old.nodes())
                && roots.equals(old.rootKeys());
        if (same && problems.equals(old.problems())) return old;
        return new RecipeTreeState(incoming.revision(), false, false, false, List.copyOf(unique.values()),
                List.copyOf(roots), List.copyOf(problems));
    }

    public Optional<Node> find(String nodeKey) {
        if (nodeKey == null) return Optional.empty();
        for (Node node : nodes) if (node.nodeKey().equals(nodeKey)) return Optional.of(node);
        return Optional.empty();
    }

    public Set<String> keys() {
        Set<String> out = new LinkedHashSet<>();
        for (Node node : nodes) out.add(node.nodeKey());
        return out;
    }
}
