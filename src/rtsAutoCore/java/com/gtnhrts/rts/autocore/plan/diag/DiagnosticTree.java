package com.gtnhrts.rts.autocore.plan.diag;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Immutable forest of sorted diagnostic nodes plus deterministic flattening helpers. */
public record DiagnosticTree(List<DiagnosticNode> roots) {
    public DiagnosticTree {
        List<DiagnosticNode> copy = new ArrayList<>();
        for (DiagnosticNode root : Objects.requireNonNull(roots, "roots")) copy.add(Objects.requireNonNull(root, "root"));
        copy.sort(DiagnosticNode.ORDER); roots = List.copyOf(copy);
    }
    public DiagnosticTree add(DiagnosticNode root) {
        Objects.requireNonNull(root); List<DiagnosticNode> copy = new ArrayList<>(roots); copy.add(root); return new DiagnosticTree(copy);
    }
    public DiagnosticTree merge(DiagnosticTree other) {
        Objects.requireNonNull(other); List<DiagnosticNode> copy = new ArrayList<>(roots); copy.addAll(other.roots); return new DiagnosticTree(copy);
    }
    public static DiagnosticTree empty() { return new DiagnosticTree(List.of()); }
    public static DiagnosticTree of(List<DiagnosticNode> roots) { return new DiagnosticTree(roots); }
    public static DiagnosticTree of(DiagnosticNode... roots) { return new DiagnosticTree(List.of(roots)); }
    /** Deterministic preorder: root then already-sorted children. */
    public List<DiagnosticNode> allNodes() {
        List<DiagnosticNode> out = new ArrayList<>(); for (DiagnosticNode root : roots) visit(root, out); return List.copyOf(out);
    }
    private static void visit(DiagnosticNode node, List<DiagnosticNode> out) {
        out.add(node); for (DiagnosticNode child : node.children()) visit(child, out);
    }
    public List<PlanDiagnostic> diagnostics() {
        DiagnosticCollector collector = new DiagnosticCollector(); for (DiagnosticNode node : allNodes()) collector.add(node.diagnostic()); return collector.diagnostics();
    }
    public List<PlanExplanation> explanations() {
        List<PlanExplanation> out = new ArrayList<>(); for (PlanDiagnostic diagnostic : diagnostics()) out.add(PlanExplanation.of(diagnostic)); return List.copyOf(out);
    }
    public Optional<DiagnosticNode> node(String nodeKey) {
        Objects.requireNonNull(nodeKey); for (DiagnosticNode node : allNodes()) if (node.nodeKey().equals(nodeKey)) return Optional.of(node); return Optional.empty();
    }
    public int size() { return allNodes().size(); }
}
