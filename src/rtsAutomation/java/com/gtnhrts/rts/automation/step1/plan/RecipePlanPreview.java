package com.gtnhrts.rts.automation.step1.plan;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.List;
import java.util.Objects;

/**
 * In-memory preview detail kept by {@link RecipePlanPreviewStore} and keyed by plan id. Command data
 * maps only carry compact fields; the full material/shortage lines live here for W6 pages and W5.
 */
public record RecipePlanPreview(
        PlanId planId,
        RecipeId recipeId,
        ItemKey outputKey,
        int outputPerCraft,
        int quantity,
        int goalAmount,
        PlanStatus status,
        boolean ready,
        boolean canSubmit,
        boolean stale,
        String cause,
        String code,
        String messageKey,
        long generation,
        long worldRevision,
        long catalogRevision,
        long capturedAtTick,
        RecipePlanFingerprint fingerprint,
        List<MaterialLine> materials,
        List<PlanDiagnostic> diagnostics,
        String stationId,
        String storageId,
        String shortageCompact,
        long revision) {

    public RecipePlanPreview {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(recipeId, "recipeId");
        Objects.requireNonNull(outputKey, "outputKey");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(cause, "cause");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(messageKey, "messageKey");
        Objects.requireNonNull(fingerprint, "fingerprint");
        materials = List.copyOf(Objects.requireNonNull(materials, "materials"));
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
        stationId = stationId == null ? "" : stationId;
        storageId = storageId == null ? "" : storageId;
        shortageCompact = shortageCompact == null ? "none" : shortageCompact;
    }

    /** Compact, persistence-safe shortage summary (bounded; full lines stay in this record). */
    public static String compactShortage(List<MaterialLine> materials) {
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (MaterialLine line : materials) {
            if (line == null || !line.shortage()) continue;
            if (count == 3) {
                out.append(";+");
                break;
            }
            if (count > 0) out.append(';');
            out.append(label(line.resource())).append(' ').append(line.available()).append('/')
                    .append(line.required());
            count++;
        }
        String text = out.length() == 0 ? "none" : out.toString();
        return text.length() <= 240 ? text : text.substring(0, 240);
    }

    /** Stable compact label for UI/material lines; full identity stays in {@link ResourceKey#canonical()}. */
    public static String label(ResourceKey resource) {
        if (resource == null) return "?";
        if (resource instanceof ItemKey item) {
            String nbt = item.normalizedNbt().isEmpty() ? "" : "#" + item.normalizedNbt();
            return item.itemId() + "@" + (item.meta() == 32767 ? "*" : item.meta()) + nbt;
        }
        return resource.canonical();
    }

    public RecipePlanPreview withStale() {
        if (stale && !canSubmit) return this;
        return new RecipePlanPreview(planId, recipeId, outputKey, outputPerCraft, quantity, goalAmount,
                PlanStatus.STALE, false, false, true, RecipePlanCodes.REASON_STALE, RecipePlanCodes.CODE_STALE,
                RecipePlanCodes.MSG_PREVIEW_STALE, generation, worldRevision, catalogRevision,
                capturedAtTick, fingerprint, materials, diagnostics, stationId, storageId,
                shortageCompact, revision);
    }

    /** One required material line: stock count vs required count; shortage marks a proven gap. */
    public record MaterialLine(ResourceKey resource, int required, int available, boolean shortage,
            String cause) {
        public MaterialLine {
            Objects.requireNonNull(resource, "resource");
            if (required < 0 || available < 0) throw new IllegalArgumentException("negative material amount");
            cause = cause == null ? "" : cause;
        }
    }
}
