package com.gtnhrts.rts.autocore.plan.diag;

import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.ShortageCause;
import com.gtnhrts.rts.api.plan.ShortageProof;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.plan.budget.BudgetSnapshot;
import com.gtnhrts.rts.autocore.plan.budget.BudgetOutcome;
import com.gtnhrts.rts.autocore.plan.core.AltAttempt;
import com.gtnhrts.rts.autocore.plan.core.FailureEvidence;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreDraft;
import com.gtnhrts.rts.autocore.plan.core.SearchOutcome;
import com.gtnhrts.rts.autocore.plan.core.StationReject;
import com.gtnhrts.rts.autocore.plan.core.*;
import com.gtnhrts.rts.autocore.plan.probability.ProbabilityPlan;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Pure evidence-to-proof builder. It never solves, allocates, reads stock/world or writes a Plan.
 * Only EXHAUSTED, untruncated and complete P057 evidence yields proofs; anything else fails closed.
 */
public final class ShortageProofBuilder {
    public static final int DEFAULT_MAX_ALTERNATIVES = 64;
    /**
     * Read-only P057/P060/P062 facts. Budget may be null for non-budget outcomes; probability is
     * an optional P060 result whose diagnostics are collected unchanged.
     */
    public record Input(PlanCoreDraft draft, ResourceKey target, BudgetSnapshot budget, ProbabilityPlan probability,
            boolean stale, boolean truncated, boolean evidenceComplete, int maxAlternativesPerIngredient) {
        public Input {
            Objects.requireNonNull(draft, "draft");
            if (maxAlternativesPerIngredient < 0) throw new IllegalArgumentException("maxAlternativesPerIngredient must be >= 0");
        }
        public Input(PlanCoreDraft draft, ResourceKey target, BudgetSnapshot budget, ProbabilityPlan probability) {
            this(draft, target, budget, probability, false, false, true, DEFAULT_MAX_ALTERNATIVES);
        }
    }
    public record Result(List<ShortageProof> shortages, DiagnosticTree tree, List<PlanDiagnostic> diagnostics,
            boolean complete, boolean truncatedSteps) {
        public Result {
            shortages = List.copyOf(Objects.requireNonNull(shortages)); Objects.requireNonNull(tree); diagnostics = List.copyOf(Objects.requireNonNull(diagnostics));
            if (!complete && !shortages.isEmpty()) throw new IllegalArgumentException("incomplete build cannot expose partial proofs");
        }
        public boolean hasShortages() { return !shortages.isEmpty(); }
    }
    private record Amounts(int required, int available) { }
    private record ProofParts(List<String> steps, boolean truncated) { }
    private record Built(FailureEvidence evidence, CauseClassifier.Classification classification, Amounts amounts,
            ProofParts parts) { }
    private ShortageProofBuilder() { }
    public static Result build(Input input) {
        Objects.requireNonNull(input, "input"); PlanCoreDraft draft = input.draft();
        DiagnosticCollector collector = new DiagnosticCollector(); collector.addAll(draft.diagnostics());
        if (input.probability() != null) collector.addAll(input.probability().diagnostics());
        DiagnosticTree tree = DiagnosticTree.empty();
        SearchOutcome outcome = draft.outcome();
        if (input.stale()) {
            collector.add(simple(DiagnosticText.STALE, PlanSeverity.ERROR, Map.of(), -1, "plan"));
            return new Result(List.of(), tree, collector.diagnostics(), true, false);
        }
        if (outcome == SearchOutcome.READY) return new Result(List.of(), tree, collector.diagnostics(), true, false);
        if (outcome == SearchOutcome.CANCELLED) {
            collector.add(simple(DiagnosticText.CANCELLED, PlanSeverity.INFO, Map.of(), -1, "plan"));
            return new Result(List.of(), tree, collector.diagnostics(), true, false);
        }
        if (outcome == SearchOutcome.UNSUPPORTED) {
            collector.add(simple(DiagnosticText.UNSUPPORTED, PlanSeverity.ERROR, Map.of(), -1, "plan"));
            return new Result(List.of(), tree, collector.diagnostics(), true, false);
        }
        if (outcome == SearchOutcome.WAITING_FOR_SELECTION) return new Result(List.of(), tree, collector.diagnostics(), true, false);
        if (outcome == SearchOutcome.BUDGET || outcome == SearchOutcome.TRUNCATED || input.truncated() || draft.terminal().kind() == SearchTerminationKind.TRUNCATED) {
            BudgetSnapshot snapshot = input.budget(); String field = snapshot == null ? "" : budgetField(snapshot.outcome());
            boolean known = !field.isEmpty(); String used = known ? field : "maxNodes";
            long nodes = snapshot != null ? snapshot.nodesVisited() : draft.nodesVisited();
            long elapsed = snapshot != null ? snapshot.elapsedMillis() : draft.elapsedMillis();
            LinkedHashMap<String,Object> args = new LinkedHashMap<>(); args.put("budgetField", used); args.put("nodesVisited", nodes); args.put("elapsedMillis", elapsed);
            collector.add(new PlanDiagnostic(DiagnosticText.BUDGET_EXHAUSTED, PlanSeverity.ERROR, DiagnosticText.diagKey(DiagnosticText.BUDGET_EXHAUSTED), args, -1, "plan"));
            return new Result(List.of(), tree, collector.diagnostics(), false, outcome == SearchOutcome.TRUNCATED || draft.terminal().kind() == SearchTerminationKind.TRUNCATED || input.truncated());
        }
        if (outcome != SearchOutcome.EXHAUSTED || !draft.terminal().exhaustive() || !draft.terminal().failuresAuthoritative()
                || draft.terminal().kind() != SearchTerminationKind.EXHAUSTED) return new Result(List.of(), tree, collector.diagnostics(), false, false);
        if (!input.evidenceComplete() || draft.failures().isEmpty()) return new Result(List.of(), tree, collector.diagnostics(), false, false);
        List<FailureEvidence> evidenceOrder = new ArrayList<>(draft.failures());
        evidenceOrder.sort(Comparator.comparingInt(FailureEvidence::stageIndex).thenComparing(e -> e.resource().canonical())
                .thenComparingInt(FailureEvidence::depth).thenComparingInt(e -> e.required()).reversed()
                .thenComparingInt(e -> e.available()));
        List<Built> built = new ArrayList<>(); boolean anyTruncated = false;
        for (FailureEvidence evidence : evidenceOrder) {
            CauseClassifier.Classification classification = CauseClassifier.classify(evidence, input.target());
            if (!classification.complete()) return incomplete(collector, tree);
            Amounts amounts = normalize(evidence, classification.cause());
            if (amounts.required() <= amounts.available()) continue;
            ProofParts parts = proofSteps(evidence, classification, amounts, input.maxAlternativesPerIngredient());
            if (parts.steps().isEmpty()) return incomplete(collector, tree);
            anyTruncated |= parts.truncated();
            built.add(new Built(evidence, classification, amounts, parts));
        }
        List<ShortageProof> proofs = new ArrayList<>();
        for (Built item : built) {
            ShortageProof proof = new ShortageProof(item.evidence().resource(), item.amounts().required(), item.amounts().available(),
                    item.classification().cause(), item.classification().routesConsidered(), item.classification().alternatives(), item.parts().steps());
            if (!valid(proof)) return incomplete(collector, tree);
            proofs.add(proof);
        }
        if (!built.isEmpty()) proofs.sort(Comparator.comparing((ShortageProof p) -> p.resource().canonical())
                .thenComparingInt(p -> CauseClassifier.priority(p.cause())).thenComparingInt(ShortageProof::required).thenComparingInt(ShortageProof::available));
        for (Built item : built) {
            ShortageProof proof = proofs.stream().filter(p -> p.resource().equals(item.evidence().resource())
                    && p.cause().equals(item.classification().cause()) && p.required()==item.amounts().required()
                    && p.available()==item.amounts().available()).findFirst().orElse(null);
            if (proof == null) return incomplete(collector, tree);
            DiagnosticNode node = node(item, proof);
            tree = tree.add(node); collector.add(node.diagnostic());
        }
        // Duplicate evidence for the same normalized shortage is merged deterministically.
        List<ShortageProof> unique = new ArrayList<>(); for (ShortageProof p : proofs) if (!unique.contains(p)) unique.add(p);
        return new Result(unique, tree, collector.diagnostics(), true, anyTruncated);
    }
    private static Result incomplete(DiagnosticCollector collector, DiagnosticTree tree) {
        return new Result(List.of(), tree, collector.diagnostics(), false, false);
    }
    private static PlanDiagnostic simple(String code, PlanSeverity severity, Map<String,Object> args, int stage, String node) {
        return new PlanDiagnostic(code, severity, DiagnosticText.diagKey(code), args, stage, node);
    }
    public static String budgetField(BudgetOutcome outcome) {
        if (outcome == null) return "";
        return switch (outcome) {
            case NODES_EXHAUSTED -> "maxNodes"; case DEPTH_EXHAUSTED -> "maxDepth"; case TIME_EXHAUSTED -> "maxMillis";
            case STAGES_EXHAUSTED -> "maxStages"; case CANDIDATES_EXHAUSTED -> "maxCandidatesPerNode";
            case ALTERNATIVES_EXHAUSTED -> "maxAlternativesPerIngredient"; default -> "";
        };
    }
    private static Amounts normalize(FailureEvidence evidence, ShortageCause cause) {
        if (cause != ShortageCause.BATCH_QUANTUM) return new Amounts(evidence.required(), evidence.available());
        long q = Math.max(1, evidence.quantum());
        long required = ((long) evidence.required() + q - 1L) / q * q;
        long available = (long) evidence.available() / q * q;
        return new Amounts(cap(required), cap(available));
    }
    private static int cap(long value) { return value > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(0, value); }
    private static ProofParts proofSteps(FailureEvidence evidence, CauseClassifier.Classification c, Amounts a, int maxAlt) {
        List<String> out = new ArrayList<>();
        String resource = evidence.resource().canonical();
        out.add("sum:" + resource + ":" + a.required() + "/" + a.available());
        Map<RecipeId,RouteAttemptOutcome> typedOutcome = new LinkedHashMap<>();
        for (CandidateRouteEvidence route : evidence.candidateRoutes()) typedOutcome.putIfAbsent(route.recipeId(), route.outcome());
        for (RecipeId route : c.routesConsidered()) out.add("route:" + route.canonical() + ":" + typedOutcome.getOrDefault(route, RouteAttemptOutcome.INTERNAL_ERROR).name());
        for (SlotAllocationEvidence slot : evidence.slotEvidence()) {
            List<ResourceKey> chosen = slot.chosenResources();
            if (!chosen.isEmpty()) out.add("slot:" + slot.slotOrdinal() + ":" + chosen.get(0).canonical());
            else if (!slot.satisfied() && evidence.available() < evidence.required()) out.add("slot:" + slot.slotOrdinal() + ":" + resource);
        }
        Map<String,AlternativeOutcome> altOutcome = new LinkedHashMap<>();
        for (AltAttempt attempt : c.alternativeAttempts()) altOutcome.putIfAbsent(attempt.resource().canonical(), attempt.outcome());
        for (ResourceKey alt : c.alternatives()) out.add("alt:" + alt.canonical() + ":" + altOutcome.getOrDefault(alt.canonical(), AlternativeOutcome.LEGACY_UNSPECIFIED).name());
        TreeMap<String,Integer> allocations = new TreeMap<>();
        for (AltAttempt attempt : c.alternativeAttempts()) if ((attempt.outcome() == AlternativeOutcome.STOCK_HELD
                || attempt.outcome() == AlternativeOutcome.PLAN_PRODUCED) && attempt.required() > 0) {
            allocations.merge(attempt.resource().canonical(), attempt.required(), (x, y) -> cap((long) x + y));
        }
        for (Map.Entry<String,Integer> entry : allocations.entrySet()) out.add("alloc:" + entry.getKey() + ":" + entry.getValue());
        int limit = 8 + Math.max(0, maxAlt);
        boolean truncated = out.size() > limit;
        if (truncated) out = new ArrayList<>(out.subList(0, limit));
        return new ProofParts(List.copyOf(out), truncated);
    }
    private static boolean valid(ShortageProof proof) {
        return proof.resource() != null && proof.required() > proof.available() && proof.required() > 0 && proof.available() >= 0
                && proof.cause() != null && !proof.proofSteps().isEmpty()
                && proof.routesConsidered().stream().allMatch(Objects::nonNull) && proof.alternatives().stream().allMatch(Objects::nonNull)
                && proof.proofSteps().stream().allMatch(step -> step != null && !step.isBlank());
    }
    private static DiagnosticNode node(Built item, ShortageProof proof) {
        FailureEvidence evidence = item.evidence(); CauseClassifier.Classification c = item.classification(); Amounts a = item.amounts();
        int stage = evidence.stageIndex(); String rootPath = "root/depth:" + evidence.depth();
        String rootKey = DiagnosticNode.key(proof.resource(), stage, rootPath);
        LinkedHashMap<String,Object> args = new LinkedHashMap<>();
        args.put("resource", proof.resource().canonical()); args.put("required", proof.required()); args.put("available", proof.available());
        args.put("cause", proof.cause().name()); args.put("routes", proof.routesConsidered().stream().map(RecipeId::canonical).toList());
        args.put("alternatives", proof.alternatives().stream().map(ResourceKey::canonical).toList()); args.put("stepCount", proof.proofSteps().size());
        if (item.parts().truncated()) args.put("truncatedSteps", true);
        List<DiagnosticNode> children = new ArrayList<>();
        for (RecipeId route : proof.routesConsidered()) {
            String routeOutcome = evidence.candidateRoutes().stream().filter(r -> r.recipeId().equals(route)).findFirst().map(r -> r.outcome().name()).orElse("INTERNAL_ERROR");
            String path = rootPath + "/route:" + route.canonical() + ":" + routeOutcome;
            children.add(DiagnosticNode.of(proof.resource(), stage, path, c.code(), PlanSeverity.ERROR, DiagnosticText.diagKey(c.code()),
                    Map.of("resource", proof.resource().canonical(), "cause", proof.cause().name()), route, List.of()));
        }
        for (ResourceKey alt : proof.alternatives()) {
            String path = rootPath + "/alt:" + alt.canonical();
            children.add(DiagnosticNode.of(alt, stage, path, c.code(), PlanSeverity.ERROR, DiagnosticText.diagKey(c.code()),
                    Map.of("resource", alt.canonical(), "cause", proof.cause().name()), null, List.of()));
        }
        for (StationReject reject : c.stationRejects()) {
            String childCode = reject.field().equals("circuit") ? DiagnosticText.MISSING_CAPABILITY
                    : Set.of("machine_group", "recipe_kind", "allowed_machine_id").contains(reject.field()) ? DiagnosticText.NO_MACHINE : DiagnosticText.MISSING_CAPABILITY;
            String station = reject.stationId().value().replace('/', '_');
            String path = rootPath + "/station:" + reject.field() + ":" + station;
            children.add(DiagnosticNode.of(proof.resource(), stage, path, childCode, PlanSeverity.ERROR, DiagnosticText.diagKey(childCode),
                    Map.of("resource", proof.resource().canonical(), "cause", proof.cause().name()), null, List.of()));
        }
        PlanDiagnostic diagnostic = new PlanDiagnostic(c.code(), DiagnosticText.severity(c.code()), DiagnosticText.causeKey(c.cause()), args, stage, rootKey);
        return new DiagnosticNode(rootKey, diagnostic, proof.resource(), null, children);
    }
}
