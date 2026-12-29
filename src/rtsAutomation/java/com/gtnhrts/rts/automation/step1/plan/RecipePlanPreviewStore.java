package com.gtnhrts.rts.automation.step1.plan;

import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.recipe.RecipeId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * World-scoped, bounded in-memory preview/order store. It is owned by a {@link RecipePlanSession};
 * replacing/clearing the session drops every preview and order receipt, so a plan id from a previous
 * world can never be ordered in the current world. Both maps are insertion-ordered and bounded.
 */
public final class RecipePlanPreviewStore {
    public static final int DEFAULT_MAX_PREVIEWS = 64;
    public static final int DEFAULT_MAX_RECEIPTS = 128;

    private final LinkedHashMap<PlanId, RecipePlanPreview> previews = new LinkedHashMap<>();
    private final LinkedHashMap<PlanId, OrderReceipt> receipts = new LinkedHashMap<>();
    private final int maxPreviews;
    private final int maxReceipts;

    public RecipePlanPreviewStore() {
        this(DEFAULT_MAX_PREVIEWS, DEFAULT_MAX_RECEIPTS);
    }

    public RecipePlanPreviewStore(int maxPreviews, int maxReceipts) {
        if (maxPreviews <= 0 || maxReceipts <= 0) throw new IllegalArgumentException("store bounds must be > 0");
        this.maxPreviews = maxPreviews;
        this.maxReceipts = maxReceipts;
    }

    public synchronized void put(RecipePlanPreview preview) {
        Objects.requireNonNull(preview, "preview");
        previews.put(preview.planId(), preview);
        trim(previews, maxPreviews);
    }

    public synchronized Optional<RecipePlanPreview> find(PlanId planId) {
        return planId == null ? Optional.empty() : Optional.ofNullable(previews.get(planId));
    }

    public synchronized void markStale(PlanId planId) {
        RecipePlanPreview current = planId == null ? null : previews.get(planId);
        if (current != null) previews.put(planId, current.withStale());
    }

    public synchronized void recordOrder(OrderReceipt receipt) {
        Objects.requireNonNull(receipt, "receipt");
        receipts.put(receipt.planId(), receipt);
        trim(receipts, maxReceipts);
    }

    public synchronized Optional<OrderReceipt> receipt(PlanId planId) {
        return planId == null ? Optional.empty() : Optional.ofNullable(receipts.get(planId));
    }

    public synchronized int previewCount() {
        return previews.size();
    }

    public synchronized int receiptCount() {
        return receipts.size();
    }

    public synchronized void clear() {
        previews.clear();
        receipts.clear();
    }

    private static <K, V> void trim(LinkedHashMap<K, V> map, int max) {
        while (map.size() > max) {
            java.util.Iterator<Map.Entry<K, V>> iterator = map.entrySet().iterator();
            iterator.next();
            iterator.remove();
        }
    }

    /**
     * Accepted order receipt; keyed by the confirmed preview plan id and the intake idempotency key.
     * {@code acceptedPlanId} is the recomputed READY plan returned by {@code PlanService.submit}.
     */
    public record OrderReceipt(PlanId planId, RecipeId recipeId, int quantity, String taskId,
            PlanId acceptedPlanId, String origin, long acceptedAtTick, long revision) {
        public OrderReceipt {
            Objects.requireNonNull(planId, "planId");
            Objects.requireNonNull(recipeId, "recipeId");
            taskId = taskId == null ? "" : taskId;
            acceptedPlanId = acceptedPlanId == null ? planId : acceptedPlanId;
            origin = origin == null || origin.isEmpty() ? "PLAYER_UI" : origin;
        }
    }
}
