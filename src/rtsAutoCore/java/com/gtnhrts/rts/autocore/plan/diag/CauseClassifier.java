package com.gtnhrts.rts.autocore.plan.diag;

import com.gtnhrts.rts.api.plan.ShortageCause;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.plan.core.*;
import com.gtnhrts.rts.autocore.recipe.direction.RouteRejectionReason;
import java.util.*;

/**
 * P063 is the sole typed-evidence classifier. It reads P057 typed root causes, ordered candidate
 * route outcomes, slot attempts, station evidence and authoritative terminal only; legacy display
 * strings and legacy flags never authorize a shortage proof.
 */
public final class CauseClassifier {
    public record Classification(ShortageCause cause, String code, List<RecipeId> routesConsidered,
            List<ResourceKey> alternatives, List<AltAttempt> alternativeAttempts, List<StationReject> stationRejects,
            boolean complete) {
        public Classification {
            Objects.requireNonNull(cause); Objects.requireNonNull(code);
            routesConsidered = List.copyOf(routesConsidered); alternatives = List.copyOf(alternatives);
            alternativeAttempts = List.copyOf(alternativeAttempts); stationRejects = List.copyOf(stationRejects);
        }
    }
    private static final Set<String> NO_MACHINE_FIELDS = Set.of("machine_group", "recipe_kind", "allowed_machine_id");
    private CauseClassifier() { }
    public static int priority(ShortageCause cause) {
        return switch (Objects.requireNonNull(cause)) {
            case CYCLE -> 0; case ONLY_RECYCLE -> 1; case DISABLED_BY_PIN -> 2; case BATCH_QUANTUM -> 3;
            case MISSING_FUEL -> 4; case MISSING_TOOL -> 5; case MISSING_CIRCUIT -> 6;
            case MISSING_CAPABILITY -> 7; case NO_MACHINE -> 8; case NO_RECIPE -> 9;
        };
    }
    public static String codeFor(ShortageCause cause, boolean target) {
        return switch (Objects.requireNonNull(cause)) {
            case CYCLE, ONLY_RECYCLE -> DiagnosticText.ONLY_RECYCLE;
            case DISABLED_BY_PIN -> DiagnosticText.DISABLED_BY_PIN;
            case BATCH_QUANTUM -> DiagnosticText.BATCH_QUANTUM;
            case MISSING_FUEL -> DiagnosticText.MISSING_FUEL;
            case MISSING_TOOL -> DiagnosticText.MISSING_TOOL;
            case MISSING_CIRCUIT, MISSING_CAPABILITY -> DiagnosticText.MISSING_CAPABILITY;
            case NO_MACHINE -> DiagnosticText.NO_MACHINE;
            case NO_RECIPE -> target ? DiagnosticText.NO_RECIPE : DiagnosticText.MATERIAL_SHORTAGE;
        };
    }
    public static Classification classify(FailureEvidence evidence, ResourceKey target) {
        Objects.requireNonNull(evidence, "evidence");
        EnumSet<ShortageCause> causes = EnumSet.noneOf(ShortageCause.class);
        boolean complete = authoritative(evidence.terminal()) && evidence.rootCause() != RouteFailureCause.LEGACY_UNSPECIFIED
                && evidence.rootCause() != RouteFailureCause.NONE;
        List<RecipeId> routes = new ArrayList<>();
        for (CandidateRouteEvidence route : evidence.candidateRoutes()) {
            if (!routes.contains(route.recipeId())) routes.add(route.recipeId());
            if (!route.succeeded()) addCause(causes, causeOf(route.cause(), route.code(), evidence, route.outcome()));
        }
        if (complete) addCause(causes, causeOf(evidence.rootCause(), "", evidence, null));
        // Typed slot attempts are the only source for anyOf alternatives (legacy root-level attempts are never guessed).
        List<AltAttempt> alternativeAttempts = new ArrayList<>();
        LinkedHashMap<String,ResourceKey> altByCanonical = new LinkedHashMap<>();
        for (SlotAllocationEvidence slot : evidence.slotEvidence()) {
            for (AltAttempt attempt : slot.attempts()) {
                if (attempt.outcome() == AlternativeOutcome.LEGACY_UNSPECIFIED) { complete = false; continue; }
                alternativeAttempts.add(attempt);
                if (!attempt.resource().equals(evidence.resource())) altByCanonical.putIfAbsent(attempt.resource().canonical(), attempt.resource());
            }
        }
        List<ResourceKey> alternatives = new ArrayList<>(altByCanonical.values());
        alternatives.sort(Comparator.comparing(ResourceKey::canonical));
        // Port constraints are preserved as evidence but never turned into a fabricated material shortage.
        if (evidence.rootCause() == RouteFailureCause.SHARED_PORT_CONFLICT && causes.isEmpty()) complete = false;
        if (causes.isEmpty() && mayFallbackNoRecipe(evidence.rootCause())) causes.add(ShortageCause.NO_RECIPE);
        if (causes.isEmpty()) complete = false;
        ShortageCause best = causes.stream().min(Comparator.comparingInt(CauseClassifier::priority)).orElse(ShortageCause.NO_RECIPE);
        boolean targetHit = target != null && target.equals(evidence.resource());
        String code = codeFor(best, targetHit);
        return new Classification(best, code, List.copyOf(routes), List.copyOf(alternatives), List.copyOf(alternativeAttempts),
                evidence.stationRejects(), complete);
    }
    private static boolean authoritative(SearchTerminationEvidence terminal) {
        return terminal != null && terminal.kind() == SearchTerminationKind.EXHAUSTED && terminal.outcome() == SearchOutcome.EXHAUSTED
                && terminal.exhaustive() && terminal.failuresAuthoritative();
    }
    private static boolean mayFallbackNoRecipe(RouteFailureCause root) {
        return root == RouteFailureCause.ROUTE_REJECTED || root == RouteFailureCause.MISSING_RESOURCE
                || root == RouteFailureCause.STAGE_INPUT_MISSING;
    }
    private static ShortageCause causeOf(RouteFailureCause cause, String code, FailureEvidence evidence, RouteAttemptOutcome outcome) {
        if (cause == null) return null;
        switch (cause) {
            case CYCLE: return ShortageCause.CYCLE;
            case RECYCLE_RESTRICTED: return ShortageCause.ONLY_RECYCLE;
            case PIN_RESTRICTED: return ShortageCause.DISABLED_BY_PIN;
            case QUANTUM_BLOCKED: return ShortageCause.BATCH_QUANTUM;
            case RESERVED_TOOL_PROTECTED: return ShortageCause.MISSING_TOOL;
            case STAGE_INPUT_MISSING: return stageMissingCause(code, evidence);
            case NO_ELIGIBLE_STATION: return stationCause(evidence.stationRejects(), outcome);
            case STAGE_HOOK_UNSUPPORTED, STAGE_HOOK_INVALID, BATCH_HOOK_INVALID, STATION_SELECTOR_INVALID,
                    ROUTE_INVALID, NON_EXECUTABLE_ROUTE, TARGET_PROTECTED, CHANCED_TARGET_DISALLOWED,
                    BATCH_REJECTED, BATCH_LIMIT, BATCH_YIELD_INSUFFICIENT, STAGE_REJECTED:
                return stageOrCapabilityCause(cause, code, evidence, outcome);
            case MISSING_RESOURCE, ROUTE_REJECTED:
                if (outcome == RouteAttemptOutcome.NO_STATION) return stationCause(evidence.stationRejects(), outcome);
                return null;
            default: return null;
        }
    }
    private static ShortageCause stageMissingCause(String code, FailureEvidence evidence) {
        String suffix = code != null && code.matches("RTS-PLAN-[0-9]{3}") ? code.substring(code.length() - 3) : "";
        switch (suffix) { case "008": return ShortageCause.MISSING_TOOL; case "009": return ShortageCause.MISSING_FUEL; case "005": return ShortageCause.MISSING_CIRCUIT; default: break; }
        for (StationReject reject : evidence.stationRejects()) if (reject.field().equals("circuit")) return ShortageCause.MISSING_CIRCUIT;
        return ShortageCause.MISSING_CAPABILITY;
    }
    private static ShortageCause stageOrCapabilityCause(RouteFailureCause cause, String code, FailureEvidence evidence, RouteAttemptOutcome outcome) {
        if (outcome == RouteAttemptOutcome.NO_STATION || cause == RouteFailureCause.NO_ELIGIBLE_STATION) return stationCause(evidence.stationRejects(), outcome);
        if (cause == RouteFailureCause.STAGE_HOOK_UNSUPPORTED || cause == RouteFailureCause.STAGE_HOOK_INVALID
                || cause == RouteFailureCause.BATCH_HOOK_INVALID || cause == RouteFailureCause.STATION_SELECTOR_INVALID)
            return ShortageCause.MISSING_CAPABILITY;
        if (cause == RouteFailureCause.STAGE_REJECTED) {
            String suffix = code != null && code.matches("RTS-PLAN-[0-9]{3}") ? code.substring(code.length() - 3) : "";
            if (suffix.equals("005")) return ShortageCause.MISSING_CIRCUIT;
            if (suffix.equals("008")) return ShortageCause.MISSING_TOOL;
            if (suffix.equals("009")) return ShortageCause.MISSING_FUEL;
            return ShortageCause.MISSING_CAPABILITY;
        }
        return null;
    }
    private static ShortageCause stationCause(List<StationReject> rejects, RouteAttemptOutcome outcome) {
        if (rejects == null || rejects.isEmpty()) return ShortageCause.MISSING_CAPABILITY;
        boolean machine = rejects.stream().allMatch(r -> NO_MACHINE_FIELDS.contains(r.field()));
        if (machine) return ShortageCause.NO_MACHINE;
        for (StationReject r : rejects) if (r.field().equals("circuit")) return ShortageCause.MISSING_CIRCUIT;
        return ShortageCause.MISSING_CAPABILITY;
    }
    private static void addCause(EnumSet<ShortageCause> causes, ShortageCause cause) { if (cause != null) causes.add(cause); }
    /** Compatibility helper: classification never parses these display strings; retained for callers. */
    public static boolean isRouteLevelReason(String reason) { return reason != null && !reason.isEmpty(); }
}
