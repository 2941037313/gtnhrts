package com.gtnhrts.rts.ui.page.tasks;

/**
 * Display-key mapping for step-1 craft orders. Keys are prefixed {@code rts.ui.step1.} and live in
 * the paired {@code ui.step1.lang} fragments; pages never invent status text or claim completion.
 */
public final class OrderQueueLabels {
    public static final String PREFIX = "rts.ui.step1.order.";
    public static final String RECOVERING_HINT = PREFIX + "recovering.hint";
    public static final String RESUME_PENDING_HINT = PREFIX + "resume_pending.hint";
    public static final String PAUSED_HINT = PREFIX + "paused.hint";
    public static final String NEEDS_ATTENTION_HINT = PREFIX + "needs_attention.hint";
    public static final String PARKED_HINT = PREFIX + "parked.hint";

    private OrderQueueLabels() {
    }

    /** Queue position label: active / queued / paused / resume-requested / needs review / terminal. */
    public static String stateKey(Step1OrderQueue.Entry entry) {
        if (entry == null) return "";
        if (entry.recovering()) return PREFIX + "state.recovering";
        if (entry.cancelRequested()) return PREFIX + "state.cancel_requested";
        if (entry.pauseRequested() && entry.active()) return PREFIX + "state.pause_requested";
        if (entry.resumePending()) return PREFIX + "state.resume_requested";
        return switch (entry.state()) {
            case "READY", "RUNNING", "WAITING" -> PREFIX + "state.active";
            case "DRAFT" -> PREFIX + "state.queued";
            case "PAUSED" -> PREFIX + "state.paused";
            case "NEEDS_ATTENTION" -> PREFIX + "state.needs_attention";
            case "FAILED" -> PREFIX + "state.failed";
            case "COMPLETED" -> PREFIX + "state.completed";
            case "CANCELLED" -> PREFIX + "state.cancelled";
            case "RECOVERING" -> PREFIX + "state.recovering";
            default -> "rts.ui.tasks.status." + entry.state();
        };
    }

    /** One-line order detail for the queue rows: recipe id, craft count and current stage. */
    public static String detailKey(Step1OrderQueue.Entry entry) {
        if (entry == null) return "";
        StringBuilder out = new StringBuilder(stateKey(entry));
        if (!entry.recipeId().isBlank()) out.append(' ').append(entry.recipeId());
        if (entry.quantity() > 0) out.append(" ×").append(entry.quantity());
        if (entry.phase().isBlank()) out.append(' ').append(entry.state());
        return out.toString();
    }

    /** Stage line: progress phase plus done/quantity when known. */
    public static String phaseKey(Step1OrderQueue.Entry entry) {
        if (entry == null || entry.phase().isBlank()) return "";
        return PREFIX + "phase " + entry.phase() + (entry.quantity() > 0 ? " " + entry.done() + "/" + entry.quantity() : "");
    }

    /** Hint shown in the detail pane; RECOVERING never suggests continue/resume. */
    public static String hintKey(Step1OrderQueue.Entry entry) {
        if (entry == null) return "";
        if (entry.recovering()) return RECOVERING_HINT;
        if (entry.resumePending()) return RESUME_PENDING_HINT;
        if ("NEEDS_ATTENTION".equals(entry.state())) return NEEDS_ATTENTION_HINT;
        if (entry.parked()) return PARKED_HINT;
        if ("PAUSED".equals(entry.state())) return PAUSED_HINT;
        return "";
    }

    /** Queue-level block banner; recovery always wins over the active-order hint. */
    public static String blockKey(Step1OrderQueue queue) {
        if (queue == null || !queue.blocked() || queue.blockReason().isBlank()) return "";
        return switch (queue.blockReason()) {
            case "recovering" -> PREFIX + "block.recovering";
            case "active" -> PREFIX + "block.active";
            case "scene_draining" -> PREFIX + "block.scene_draining";
            case "scene_parked" -> PREFIX + "block.scene_parked";
            case "not_auto" -> PREFIX + "block.not_auto";
            case "gate_closed" -> PREFIX + "block.gate_closed";
            case "storage_active" -> PREFIX + "block.storage_active";
            default -> "";
        };
    }

    /** Whether the detail pane may offer a resume/continue control for this order. */
    public static boolean canOfferResume(Step1OrderQueue.Entry entry) {
        return entry != null && !entry.recovering() && entry.canResume() && !entry.resumePending();
    }

    /** Whether the detail pane may offer a pause control for this order. */
    public static boolean canOfferPause(Step1OrderQueue.Entry entry) {
        return entry != null && !entry.recovering() && entry.canPause();
    }

    /** RECOVERING orders only allow cancel/abandon and a fresh order afterwards. */
    public static boolean canOfferCancel(Step1OrderQueue.Entry entry, boolean terminal) {
        return entry == null ? !terminal : (entry.canCancel() || entry.recovering());
    }
}
