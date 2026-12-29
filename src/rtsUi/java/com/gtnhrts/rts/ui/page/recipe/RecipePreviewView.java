package com.gtnhrts.rts.ui.page.recipe;

import java.util.List;
import java.util.Objects;

/**
 * Read-only preview/plan projection. Quantities and gaps arrive from the plan source; this view
 * never computes feasibility, cost, versions or submit tokens.
 */
public final class RecipePreviewView {
    public enum State {
        IDLE,
        AWAITING,
        READY,
        REFUSED,
        UNAVAILABLE,
        ERROR
    }

    public record Line(String key, String labelKey, long amount, long required, long missing) {
        public Line {
            if (key == null || key.isBlank() || amount < 0 || required < 0 || missing < 0) {
                throw new IllegalArgumentException("invalid preview line");
            }
        }
    }

    public record Step(int index, String labelKey, String detailKey) {
    }

    public record Preview(String planId, String recipeKey, String revision, long planVersion, boolean ready,
            boolean canSubmit, List<Line> materials, List<Step> steps, List<String> gapKeys,
            String summaryKey, boolean stale, boolean awaiting, String code,
            String cause, int quantity, int goalAmount, String shortage) {
        public Preview {
            planId = planId == null ? "" : planId;
            recipeKey = recipeKey == null ? "" : recipeKey;
            revision = revision == null ? "" : revision;
            materials = List.copyOf(Objects.requireNonNull(materials, "materials"));
            steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
            gapKeys = List.copyOf(Objects.requireNonNull(gapKeys, "gapKeys"));
            summaryKey = summaryKey == null ? "" : summaryKey;
            code = code == null ? "" : code;
            cause = cause == null ? "" : cause;
            if (quantity < 0 || goalAmount < 0) throw new IllegalArgumentException("negative order amount");
            shortage = shortage == null || "none".equals(shortage) ? "" : shortage;
        }

        /** Backward-compatible projection without the step-1 cause/quantity metadata. */
        public Preview(String planId, String recipeKey, String revision, long planVersion, boolean ready,
                boolean canSubmit, List<Line> materials, List<Step> steps, List<String> gapKeys,
                String summaryKey, boolean stale, boolean awaiting, String code) {
            this(planId, recipeKey, revision, planVersion, ready, canSubmit, materials, steps, gapKeys,
                    summaryKey, stale, awaiting, code, "", 0, 0, "");
        }
    }

    @FunctionalInterface
    public interface ReadPort {
        Preview read(String planId);
    }

    private final ReadPort port;
    private Preview preview;
    private State state = State.IDLE;
    private String errorCode = "";
    private String loadedPlanId = "";

    public RecipePreviewView(ReadPort port) {
        this.port = Objects.requireNonNull(port, "port");
    }

    public Preview preview() {
        return preview;
    }

    public State state() {
        return state;
    }

    public String errorCode() {
        return errorCode;
    }

    public Preview refresh(RecipeViewState view) {
        String planId = view == null ? "" : view.previewPlanId();
        return show(planId);
    }

    public Preview show(String planId) {
        if (planId == null || planId.isBlank()) {
            preview = null;
            loadedPlanId = "";
            state = State.IDLE;
            errorCode = "";
            return null;
        }
        Preview next;
        try {
            next = port.read(planId);
        } catch (RuntimeException failure) {
            errorCode = "RTS-UI-008";
            state = State.ERROR;
            return preview;
        }
        if (next == null || next.planId().isBlank() || !next.planId().equals(planId)) {
            errorCode = "RTS-UI-008";
            state = next != null && next.stale() ? State.ERROR : State.UNAVAILABLE;
            return preview;
        }
        preview = next;
        loadedPlanId = planId;
        errorCode = next.code();
        state = next.stale() ? State.REFUSED : next.awaiting() ? State.AWAITING
                : next.ready() ? State.READY : State.REFUSED;
        return preview;
    }

    public boolean canOrder(RecipeViewState view) {
        return preview != null && view != null && preview.planId().equals(view.previewPlanId())
                && state == State.READY && preview.ready() && preview.canSubmit() && !preview.stale()
                && !preview.awaiting();
    }

    public String loadedPlanId() {
        return loadedPlanId;
    }
}
