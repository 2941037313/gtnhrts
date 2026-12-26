package com.gtnhrts.rts.autocore.plan.diag;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** One stable diagnostic node. nodeKey is always resource@stageIndex/path; children are sorted. */
public record DiagnosticNode(String nodeKey, PlanDiagnostic diagnostic, ResourceKey resource, RecipeId recipeId,
        List<DiagnosticNode> children) {
    public static final Comparator<DiagnosticNode> ORDER = Comparator
            .comparing((DiagnosticNode n) -> n.diagnostic().code())
            .thenComparing(n -> n.resource().canonical())
            .thenComparing(n -> n.recipeId() == null ? "" : n.recipeId().canonical())
            .thenComparing(n -> n.nodeKey());
    public DiagnosticNode {
        Objects.requireNonNull(nodeKey); Objects.requireNonNull(diagnostic); Objects.requireNonNull(resource);
        List<DiagnosticNode> copy = new ArrayList<>();
        for (DiagnosticNode child : Objects.requireNonNull(children, "children")) copy.add(Objects.requireNonNull(child, "child"));
        copy.sort(ORDER); children = List.copyOf(copy);
        String prefix = resource.canonical() + "@" + diagnostic.stageIndex() + "/";
        if (!nodeKey.startsWith(prefix) || nodeKey.length() == prefix.length()) throw new IllegalArgumentException("nodeKey must be resource@stageIndex/path");
        PlanExplanation.of(diagnostic);
    }
    public static String key(ResourceKey resource, int stageIndex, String path) {
        Objects.requireNonNull(resource); Objects.requireNonNull(path);
        if (stageIndex < -1 || path.isEmpty() || path.startsWith("/") || path.contains("//")) throw new IllegalArgumentException("invalid diagnostic path");
        return resource.canonical() + "@" + stageIndex + "/" + path;
    }
    public static DiagnosticNode of(ResourceKey resource, int stageIndex, String path, String code,
            PlanSeverity severity, String messageKey, Map<String,Object> args, RecipeId recipeId, List<DiagnosticNode> children) {
        String full = DiagnosticText.normalizeCode(code);
        String nodeKey = key(resource, stageIndex, path);
        String message = messageKey == null || messageKey.isEmpty() ? DiagnosticText.diagKey(full) : messageKey;
        return new DiagnosticNode(nodeKey, new PlanDiagnostic(full, severity, message, args, stageIndex, nodeKey), resource, recipeId, children);
    }
    public List<PlanDiagnostic> childDiagnostics() {
        List<PlanDiagnostic> out = new ArrayList<>(); for (DiagnosticNode child : children) out.add(child.diagnostic()); return List.copyOf(out);
    }
}
