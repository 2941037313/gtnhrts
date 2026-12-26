package com.gtnhrts.rts.addons.research.thaum;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Read-only neutral view model for the P114/P113 host boundary. It carries keys and visible
 * step descriptions only; it does not register a page, draw, capture input or call services.
 */
public final class ResearchUiModel {
    public record View(String titleKey, String statusKey, String reasonKey, boolean available,
            boolean executable, List<String> plannedSteps) {
        public View {
            Objects.requireNonNull(titleKey, "titleKey");
            Objects.requireNonNull(statusKey, "statusKey");
            Objects.requireNonNull(reasonKey, "reasonKey");
            plannedSteps = List.copyOf(Objects.requireNonNull(plannedSteps, "plannedSteps"));
        }
    }

    private ResearchUiModel() { }

    public static String reasonKey(ResearchDriver.StopReason reason) {
        if (reason == null) return "";
        return switch (reason) {
            case NONE -> "";
            case SOURCE_UNAVAILABLE -> "rts.research.thaum.reason.unavailable";
            case OBSERVATION_INVALID -> "rts.research.thaum.reason.observationInvalid";
            case UNSUPPORTED -> "rts.research.thaum.reason.unsupported";
            case NO_PROOF -> "rts.research.thaum.reason.noProof";
            case UNSOLVABLE -> "rts.research.thaum.reason.unsolvable";
            case BUDGET_EXHAUSTED -> "rts.research.thaum.reason.budget";
            case CANCELLED -> "rts.research.thaum.reason.cancelled";
            case STALE_PLAN_RECOMPUTED -> "rts.research.thaum.reason.changed";
            case PLAN_INVALID -> "rts.research.thaum.reason.planInvalid";
            case ACTION_NOT_APPLIED -> "rts.research.thaum.reason.actionNotApplied";
            case READBACK_NO_CHANGE, READBACK_UNEXPECTED, READBACK_UNAVAILABLE -> "rts.research.thaum.reason.readback";
            case ACTION_EXCEPTION -> "rts.research.thaum.reason.actionException";
            case REPLAY_HALTED -> "rts.research.thaum.reason.replayHalted";
        };
    }

    public static View view(ResearchDriver.Outcome outcome) {
        if (outcome == null) return new View("rts.research.thaum.title", "rts.research.thaum.status.unavailable",
                "rts.research.thaum.reason.unavailable", false, false, List.of());
        ResearchPlan plan = outcome.plan();
        String statusKey = switch (outcome.state()) {
            case IDLE -> "rts.research.thaum.status.idle";
            case READY -> "rts.research.thaum.status.ready";
            case COMPLETE -> "rts.research.thaum.status.complete";
            case STOPPED -> outcome.reason() == ResearchDriver.StopReason.SOURCE_UNAVAILABLE
                    ? "rts.research.thaum.status.unavailable" : "rts.research.thaum.status.stopped";
        };
        if (outcome.status() == ResearchDriver.Status.REPLAN_REQUIRED)
            statusKey = "rts.research.thaum.status.replan";
        List<String> steps = new ArrayList<>();
        if (plan != null && plan.status() == ResearchPlanStatus.READY) for (ResearchMove move : plan.moves()) {
            if (move.kind() == ResearchMove.Kind.PLACE)
                steps.add("rts.research.thaum.step.place " + move.aspect() + " " + move.target());
            else steps.add("rts.research.thaum.step.combine " + move.firstIngredient() + " "
                    + move.secondIngredient() + " " + move.aspect());
        }
        return new View("rts.research.thaum.title", statusKey, reasonKey(outcome.reason()),
                plan != null && plan.actionable(), plan != null && plan.status() == ResearchPlanStatus.READY, steps);
    }
}
