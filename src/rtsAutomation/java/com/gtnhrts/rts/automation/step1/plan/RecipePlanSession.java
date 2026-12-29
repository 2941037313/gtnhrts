package com.gtnhrts.rts.automation.step1.plan;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.api.plan.ShortageCause;
import com.gtnhrts.rts.api.plan.ShortageProof;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.automation.plan.PlanEventPublisher;
import com.gtnhrts.rts.automation.plan.PlanRequestFactory;
import com.gtnhrts.rts.automation.plan.PlanServiceAdapter;
import com.gtnhrts.rts.automation.recipe.vanilla.VanillaCraftingIndex;
import com.gtnhrts.rts.automation.recipe.vanilla.VanillaRecipeScanner;
import com.gtnhrts.rts.automation.step1.contract.Step1OrderIntake;
import com.gtnhrts.rts.automation.step1.contract.Step1RecipeSource;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource;
import com.gtnhrts.rts.automation.step1.contract.Step1StockSource;
import com.gtnhrts.rts.autocore.plan.service.PlanRevisionGuard;
import com.gtnhrts.rts.autocore.plan.service.PlanServiceEngine;
import com.gtnhrts.rts.core.event.DomainEventBus;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * World-scoped recipe planning session: owns the client-thread crafting index, the real snapshot
 * source, the {@link PlanServiceAdapter} and the bounded {@link RecipePlanPreviewStore}. W7 creates
 * one per world, injects it into the once-registered {@link RecipePlanCommands} supplier and
 * {@link RecipePlanService} facade, and drops/closes it on world exit or module disable.
 *
 * <p>Preview and order are synchronous main-thread operations. Preview never mutates the world;
 * order re-captures the snapshot, compares the content fingerprint of the preview (stock digest,
 * catalog revision/content, stations/storage, world revision/generation, preview age), re-plans via
 * {@code PlanService.submit}, and only then calls {@link Step1OrderIntake#accept}.
 */
public final class RecipePlanSession {

    public static final int DEFAULT_MAX_PREVIEW_AGE_TICKS = 200;

    private final String worldKey;
    private final LongSupplier generation;
    private final LongSupplier worldRevision;
    private final LongSupplier tick;
    private final VanillaCraftingIndex index;
    private final RecipePlanSnapshotSource snapshotSource;
    private final PlanRequestFactory requestFactory = new PlanRequestFactory();
    private final PlanServiceAdapter adapter;
    private final Step1OrderIntake intake;
    private final RecipePlanPreviewStore previews;
    private final int maxPreviewAgeTicks;
    private final AtomicLong requestSequence = new AtomicLong();
    private volatile boolean closed;

    public RecipePlanSession(String worldKey, LongSupplier generation, LongSupplier worldRevision,
            LongSupplier tick, Clock clock, Step1StationSource stations, Step1StockSource stock,
            Step1OrderIntake intake, VanillaRecipeScanner scanner, DomainEventBus events,
            DiagnosticSink diagnostics) {
        this(worldKey, generation, worldRevision, tick, clock, stations, stock, intake, scanner,
                events, diagnostics, DEFAULT_MAX_PREVIEW_AGE_TICKS);
    }

    public RecipePlanSession(String worldKey, LongSupplier generation, LongSupplier worldRevision,
            LongSupplier tick, Clock clock, Step1StationSource stations, Step1StockSource stock,
            Step1OrderIntake intake, VanillaRecipeScanner scanner, DomainEventBus events,
            DiagnosticSink diagnostics, int maxPreviewAgeTicks) {
        this(worldKey, generation, worldRevision, tick, clock, stations, stock, intake,
                new VanillaCraftingIndex(Objects.requireNonNull(scanner, "scanner")), events, diagnostics,
                maxPreviewAgeTicks);
    }

    public RecipePlanSession(String worldKey, LongSupplier generation, LongSupplier worldRevision,
            LongSupplier tick, Clock clock, Step1StationSource stations, Step1StockSource stock,
            Step1OrderIntake intake, VanillaCraftingIndex index, DomainEventBus events,
            DiagnosticSink diagnostics, int maxPreviewAgeTicks) {
        this.worldKey = worldKey == null ? "" : worldKey;
        this.generation = Objects.requireNonNull(generation, "generation");
        this.worldRevision = Objects.requireNonNull(worldRevision, "worldRevision");
        this.tick = Objects.requireNonNull(tick, "tick");
        Objects.requireNonNull(clock, "clock");
        this.index = Objects.requireNonNull(index, "index");
        this.intake = intake;
        if (maxPreviewAgeTicks <= 0) throw new IllegalArgumentException("maxPreviewAgeTicks must be > 0");
        this.maxPreviewAgeTicks = maxPreviewAgeTicks;
        this.snapshotSource = new RecipePlanSnapshotSource(this.worldKey, this.generation,
                this.worldRevision, this.tick, Objects.requireNonNull(stations, "stations"),
                Objects.requireNonNull(stock, "stock"), this.index);
        PlanRevisionGuard guard = () -> new PlanRevisionGuard.Revision(
                Math.max(0L, generation.getAsLong()), Math.max(0L, worldRevision.getAsLong()));
        PlanServiceEngine engine = new PlanServiceEngine(guard, clock);
        PlanEventPublisher publisher = events == null && diagnostics == null ? null
                : new PlanEventPublisher(events, diagnostics);
        this.adapter = new PlanServiceAdapter(engine, this.snapshotSource, requestFactory, publisher);
        this.previews = new RecipePlanPreviewStore();
    }

    public String worldKey() {
        return worldKey;
    }

    public VanillaCraftingIndex recipeIndex() {
        return index;
    }

    public Step1RecipeSource recipeSource() {
        return index;
    }

    public PlanServiceAdapter planService() {
        return adapter;
    }

    public RecipePlanSnapshotSource snapshotSource() {
        return snapshotSource;
    }

    public RecipePlanPreviewStore previews() {
        return previews;
    }

    public boolean closed() {
        return closed;
    }

    public int maxPreviewAgeTicks() {
        return maxPreviewAgeTicks;
    }

    /** Rescans the real registry on the client thread and advances the catalog revision. */
    public long refreshRecipes(long atTick) {
        return index.refresh(atTick);
    }

    public long refreshRecipes() {
        return index.refresh(Math.max(0L, tick.getAsLong()));
    }

    /** Clears previews/receipts and marks the session unusable; W7 calls this on world exit. */
    public void close() {
        closed = true;
        previews.clear();
    }

    public Optional<RecipePlanPreview> findPreview(PlanId planId) {
        return previews.find(planId);
    }

    public Optional<RecipePlanPreviewStore.OrderReceipt> findOrder(PlanId planId) {
        return previews.receipt(planId);
    }

    /** Result of a preview command: computed plans carry an outcome; local refusal carries a code. */
    public record PreviewOutcome(boolean ok, String code, String messageKey, RecipePlanPreview preview) {
        public PreviewOutcome {
            code = code == null ? "" : code;
            messageKey = messageKey == null ? "" : messageKey;
        }

        static PreviewOutcome rejected(String code, String messageKey) {
            return new PreviewOutcome(false, code, messageKey, null);
        }

        static PreviewOutcome computed(RecipePlanPreview preview) {
            return new PreviewOutcome(true, "", preview.messageKey(), preview);
        }

        public long revision() {
            return preview == null ? 0L : preview.revision();
        }
    }

    /** Result of an order command; only accepted outcomes ever call {@link Step1OrderIntake}. */
    public record OrderOutcome(boolean accepted, boolean idempotent, String code, String messageKey,
            String taskId, String acceptedPlanId, PlanId planId, RecipeId recipeId, int quantity,
            String status, boolean ready, boolean canSubmit, boolean stale, String staleReason,
            String cause, long revision) {
        public OrderOutcome {
            code = code == null ? "" : code;
            messageKey = messageKey == null ? "" : messageKey;
            taskId = taskId == null ? "" : taskId;
            acceptedPlanId = acceptedPlanId == null ? "" : acceptedPlanId;
            status = status == null ? "" : status;
            staleReason = staleReason == null ? "" : staleReason;
            cause = cause == null ? "" : cause;
        }
    }

    /**
     * Computes one preview from the current real stock/station/catalog facts and stores it under the
     * returned plan id. Unknown recipe or unreadable snapshot is refused; a computed non-READY plan
     * still returns {@code ok=true} with its status, code and material/shortage detail.
     */
    public PreviewOutcome preview(RecipeId recipeId, int quantity) {
        Objects.requireNonNull(recipeId, "recipeId");
        if (quantity < 1 || quantity > 64) throw new IllegalArgumentException("quantity must be in [1,64]");
        if (closed) return PreviewOutcome.rejected(RecipePlanCodes.CODE_NOT_READY, RecipePlanCodes.MSG_NO_SESSION);
        if (index.recipe(recipeId).isEmpty()) {
            try {
                index.ensureLoaded(Math.max(0L, tick.getAsLong()));
            } catch (RuntimeException unavailable) {
                return PreviewOutcome.rejected(RecipePlanCodes.CODE_UNSUPPORTED,
                        RecipePlanCodes.MSG_INDEX_UNAVAILABLE);
            }
            if (index.recipe(recipeId).isEmpty()) {
                return PreviewOutcome.rejected(RecipePlanCodes.CODE_NO_RECIPE,
                        RecipePlanCodes.MSG_UNKNOWN_RECIPE);
            }
        }
        RecipePlanSnapshotSource.Capture capture;
        try {
            Optional<RecipePlanSnapshotSource.Capture> maybe = snapshotSource.capture(recipeId, quantity);
            if (maybe.isEmpty()) {
                return PreviewOutcome.rejected(RecipePlanCodes.CODE_UNSUPPORTED,
                        RecipePlanCodes.MSG_UNKNOWN_RECIPE);
            }
            capture = maybe.get();
        } catch (RuntimeException unavailable) {
            return PreviewOutcome.rejected(RecipePlanCodes.CODE_UNSUPPORTED,
                    RecipePlanCodes.MSG_INDEX_UNAVAILABLE);
        }
        Recipe recipe = index.recipe(recipeId).orElse(null);
        if (recipe == null) {
            return PreviewOutcome.rejected(RecipePlanCodes.CODE_NO_RECIPE,
                    RecipePlanCodes.MSG_UNKNOWN_RECIPE);
        }
        Plan plan;
        try {
            Goal goal = new Goal(capture.outputKey(), capture.goalAmount());
            PlanRequest request = requestFactory.create(nextRequestId(), goal, capture.snapshot());
            plan = adapter.preview(request);
        } catch (RuntimeException unavailable) {
            return PreviewOutcome.rejected(RecipePlanCodes.CODE_UNSUPPORTED,
                    RecipePlanCodes.MSG_INDEX_UNAVAILABLE);
        }
        RecipePlanPreview preview = buildPreview(capture, plan, recipe);
        previews.put(preview);
        return PreviewOutcome.computed(preview);
    }

    /**
     * Validates a stored preview, re-captures facts, compares the content fingerprint and age, runs
     * {@code PlanService.submit} to recompute READY, and only then accepts the order once through
     * {@link Step1OrderIntake} with {@code planId} as the idempotency key.
     */
    public OrderOutcome order(PlanId planId, RecipeId recipeId, Integer requestedQuantity, String origin) {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(recipeId, "recipeId");
        if (closed) return rejectOrder(RecipePlanCodes.CODE_NOT_READY, RecipePlanCodes.MSG_NO_SESSION, null,
                "", "");
        String normalizedOrigin = origin == null || origin.isEmpty() ? CommandOrigin.PLAYER_UI.name() : origin;

        Optional<RecipePlanPreviewStore.OrderReceipt> receipt = previews.receipt(planId);
        if (receipt.isPresent()) {
            RecipePlanPreviewStore.OrderReceipt prior = receipt.get();
            if (!prior.recipeId().equals(recipeId)
                    || (requestedQuantity != null && requestedQuantity != prior.quantity())) {
                return new OrderOutcome(false, false, RecipePlanCodes.CODE_CONFLICT,
                        RecipePlanCodes.MSG_ORDER_CONFLICT, "", "", planId, recipeId,
                        requestedQuantity == null ? prior.quantity() : requestedQuantity, "READY", true,
                        false, false, "", "", prior.revision());
            }
            return acceptedOrder(prior, true);
        }

        RecipePlanPreview preview = previews.find(planId).orElse(null);
        if (preview == null) {
            return rejectOrder(RecipePlanCodes.CODE_STALE, RecipePlanCodes.MSG_PREVIEW_MISSING, null,
                    "preview_missing", "preview_missing");
        }
        if (!preview.recipeId().equals(recipeId)
                || (requestedQuantity != null && requestedQuantity != preview.quantity())) {
            return new OrderOutcome(false, false, RecipePlanCodes.CODE_CONFLICT,
                    RecipePlanCodes.MSG_ORDER_CONFLICT, "", "", planId, recipeId,
                    requestedQuantity == null ? preview.quantity() : requestedQuantity,
                    preview.status().name(), preview.ready(), preview.canSubmit(), preview.stale(), "",
                    preview.cause(), preview.revision());
        }
        if (preview.stale() || preview.status() == PlanStatus.STALE) {
            previews.markStale(planId);
            return rejectOrder(RecipePlanCodes.CODE_STALE, RecipePlanCodes.MSG_PREVIEW_STALE,
                    previews.find(planId).orElse(preview), "preview_stale", "preview_stale");
        }
        if (!preview.ready()) {
            return rejectOrder(preview.code().isBlank() ? RecipePlanCodes.CODE_UNSUPPORTED : preview.code(),
                    RecipePlanCodes.MSG_PREVIEW_NOT_READY_ORDER, preview, "", preview.cause());
        }
        if (intake == null) {
            return rejectOrder(RecipePlanCodes.CODE_NOT_READY, RecipePlanCodes.MSG_INTAKE_UNAVAILABLE,
                    preview, "", RecipePlanCodes.REASON_INTAKE_UNAVAILABLE);
        }
        if (!preview.canSubmit()) {
            return rejectOrder(RecipePlanCodes.CODE_NOT_READY,
                    RecipePlanCodes.MSG_PREVIEW_NOT_READY_ORDER, preview, "", "not_submittable");
        }

        long now = Math.max(0L, tick.getAsLong());
        RecipePlanSnapshotSource.Capture fresh;
        try {
            Optional<RecipePlanSnapshotSource.Capture> maybe =
                    snapshotSource.capture(preview.recipeId(), preview.quantity());
            if (maybe.isEmpty()) {
                previews.markStale(planId);
                return rejectOrder(RecipePlanCodes.CODE_STALE, RecipePlanCodes.MSG_PREVIEW_STALE,
                        previews.find(planId).orElse(preview), "recipe_missing", "recipe_missing");
            }
            fresh = maybe.get();
        } catch (RuntimeException unavailable) {
            return rejectOrder(RecipePlanCodes.CODE_UNSUPPORTED, RecipePlanCodes.MSG_INDEX_UNAVAILABLE,
                    preview, "", "snapshot_unavailable");
        }
        String mismatch = preview.fingerprint().mismatch(fresh.fingerprint());
        if (!mismatch.isEmpty()) {
            previews.markStale(planId);
            return rejectOrder(RecipePlanCodes.CODE_STALE, RecipePlanCodes.MSG_PREVIEW_STALE,
                    previews.find(planId).orElse(preview), mismatch, "stale_" + mismatch);
        }
        long age = fresh.tick() - preview.capturedAtTick();
        if (age < 0L || age > maxPreviewAgeTicks) {
            previews.markStale(planId);
            return rejectOrder(RecipePlanCodes.CODE_STALE, RecipePlanCodes.MSG_PREVIEW_STALE,
                    previews.find(planId).orElse(preview), "age", "preview_age");
        }

        Plan submitted;
        try {
            Goal goal = new Goal(preview.outputKey(), preview.goalAmount());
            PlanRequest latest = requestFactory.create(nextRequestId(), goal, fresh.snapshot());
            submitted = adapter.submit(latest, planId);
        } catch (RuntimeException unavailable) {
            previews.markStale(planId);
            return rejectOrder(RecipePlanCodes.CODE_STALE, RecipePlanCodes.MSG_PREVIEW_STALE,
                    previews.find(planId).orElse(preview), "submit_failed", "submit_failed");
        }
        if (submitted.status() != PlanStatus.READY) {
            previews.markStale(planId);
            boolean staleStatus = submitted.status() == PlanStatus.STALE;
            String code = staleStatus ? RecipePlanCodes.CODE_STALE : planCode(submitted, fresh);
            String message = staleStatus ? RecipePlanCodes.MSG_PREVIEW_STALE
                    : RecipePlanCodes.MSG_PREVIEW_NOT_READY_ORDER;
            String cause = staleStatus ? RecipePlanCodes.REASON_STALE : planCause(submitted, fresh);
            return rejectOrder(code, message, previews.find(planId).orElse(preview),
                    staleStatus ? "submit_stale" : "", cause);
        }

        Step1OrderIntake.Request request = new Step1OrderIntake.Request(planId, preview.recipeId(),
                preview.outputKey().canonical(), preview.quantity(), stationId(submitted, fresh),
                fresh.storageId(), planId.value(), normalizedOrigin);
        Step1OrderIntake.Result result;
        try {
            result = intake.accept(request, now);
        } catch (RuntimeException failed) {
            result = null;
        }
        if (result == null || !result.accepted()) {
            // PlanService.submit consumed the preview. Retrying the same id must re-preview instead of
            // creating another order attempt silently.
            previews.markStale(planId);
            String code = result == null || result.code().isBlank() ? RecipePlanCodes.CODE_NOT_READY
                    : result.code();
            String message = result == null || result.messageKey().isBlank()
                    ? RecipePlanCodes.MSG_ORDER_REJECTED : result.messageKey();
            return rejectOrder(code, message, previews.find(planId).orElse(preview), "",
                    RecipePlanCodes.REASON_INTAKE_UNAVAILABLE, submitted.worldRevision());
        }
        RecipePlanPreviewStore.OrderReceipt accepted = new RecipePlanPreviewStore.OrderReceipt(planId,
                preview.recipeId(), preview.quantity(), result.taskId(), submitted.id(), normalizedOrigin,
                now, submitted.worldRevision());
        previews.recordOrder(accepted);
        return acceptedOrder(accepted, false);
    }

    private OrderOutcome acceptedOrder(RecipePlanPreviewStore.OrderReceipt receipt, boolean idempotent) {
        return new OrderOutcome(true, idempotent, "", RecipePlanCodes.MSG_ORDER_ACCEPTED, receipt.taskId(),
                receipt.acceptedPlanId().value(), receipt.planId(), receipt.recipeId(), receipt.quantity(),
                PlanStatus.READY.name(), true, false, false, "", "", receipt.revision());
    }

    private static OrderOutcome rejectOrder(String code, String messageKey, RecipePlanPreview preview,
            String staleReason, String cause) {
        return rejectOrder(code, messageKey, preview, staleReason, cause,
                preview == null ? 0L : preview.revision());
    }

    private static OrderOutcome rejectOrder(String code, String messageKey, RecipePlanPreview preview,
            String staleReason, String cause, long revision) {
        boolean stale = preview == null || preview.stale() || RecipePlanCodes.CODE_STALE.equals(code);
        String status = preview == null ? PlanStatus.STALE.name() : preview.status().name();
        boolean ready = preview != null && preview.ready() && !stale;
        boolean canSubmit = preview != null && preview.canSubmit() && !stale;
        String causeText = cause == null || cause.isEmpty()
                ? (preview == null ? "" : preview.cause()) : cause;
        return new OrderOutcome(false, false, code, messageKey, "", "", preview == null ? null : preview.planId(),
                preview == null ? null : preview.recipeId(), preview == null ? 0 : preview.quantity(),
                status, ready, canSubmit, stale, staleReason == null ? "" : staleReason, causeText, revision);
    }

    private PlanId nextRequestId() {
        return new PlanId("step1-plan-request-" + requestSequence.incrementAndGet());
    }

    private RecipePlanPreview buildPreview(RecipePlanSnapshotSource.Capture capture, Plan plan,
            Recipe recipe) {
        PlanStatus status = plan.status();
        boolean ready = status == PlanStatus.READY;
        boolean stale = status == PlanStatus.STALE;
        boolean intakeAvailable = intake != null;
        String cause;
        String code;
        String messageKey;
        if (ready) {
            cause = intakeAvailable ? RecipePlanCodes.REASON_READY : RecipePlanCodes.REASON_INTAKE_UNAVAILABLE;
            code = "";
            messageKey = intakeAvailable ? RecipePlanCodes.MSG_PREVIEW_READY
                    : RecipePlanCodes.MSG_INTAKE_UNAVAILABLE;
        } else {
            cause = planCause(plan, capture);
            code = planCode(plan, capture);
            messageKey = planMessage(plan, capture);
        }
        boolean canSubmit = ready && !stale && intakeAvailable && capture.stockKnown()
                && capture.stationsTrusted()
                && plan.stages().size() <= 1;
        List<RecipePlanPreview.MaterialLine> materials = materials(capture, recipe, plan);
        String station = stationId(plan, capture);
        return new RecipePlanPreview(plan.id(), recipe.id(), capture.outputKey(), capture.outputPerCraft(),
                capture.quantity(), capture.goalAmount(), status, ready, canSubmit, stale, cause, code,
                messageKey, capture.snapshot().generation(), plan.worldRevision(), index.revision(),
                capture.tick(), capture.fingerprint(), materials, plan.diagnostics(), station,
                capture.storageId(), RecipePlanPreview.compactShortage(materials), plan.worldRevision());
    }

    private static String causeForMaterialShortage(Plan plan) {
        for (ShortageProof proof : plan.shortages()) {
            if (proof.cause() == ShortageCause.NO_MACHINE
                    || proof.cause() == ShortageCause.MISSING_CAPABILITY) return RecipePlanCodes.REASON_NO_STATION;
        }
        return RecipePlanCodes.REASON_MATERIAL_SHORTAGE;
    }

    /** True when the plan proved a shortage for an actual recipe input (not just the goal roll-up). */
    private static boolean hasInputShortage(Plan plan, RecipePlanSnapshotSource.Capture capture) {
        for (ShortageProof proof : plan.shortages()) {
            if (!capture.outputKey().equals(proof.resource())) return true;
        }
        return false;
    }

    private static String planCause(Plan plan, RecipePlanSnapshotSource.Capture capture) {
        return switch (plan.status()) {
            case READY -> RecipePlanCodes.REASON_READY;
            case NO_SOLUTION -> causeForMaterialShortage(plan);
            case STALE -> RecipePlanCodes.REASON_STALE;
            case CANCELLED -> RecipePlanCodes.REASON_CANCELLED;
            case BUDGET_EXHAUSTED -> RecipePlanCodes.REASON_BUDGET;
            case UNSUPPORTED -> {
                if (!capture.stockKnown()) yield RecipePlanCodes.REASON_UNKNOWN_STOCK;
                if (!capture.stationsTrusted()) yield RecipePlanCodes.REASON_UNKNOWN_WORLD;
                yield RecipePlanCodes.REASON_UNSUPPORTED;
            }
            default -> RecipePlanCodes.REASON_UNSUPPORTED;
        };
    }

    private static String planCode(Plan plan, RecipePlanSnapshotSource.Capture capture) {
        return switch (plan.status()) {
            case READY -> "";
            case NO_SOLUTION -> {
                if (RecipePlanCodes.REASON_NO_STATION.equals(planCause(plan, capture))) {
                    yield hasCraftingTable(capture) ? RecipePlanCodes.CODE_MISSING_CAPABILITY
                            : RecipePlanCodes.CODE_NO_MACHINE;
                }
                // The root roll-up diagnostic can be RTS-PLAN-003 even when the proved shortage is
                // a missing recipe input (RTS-PLAN-007); report the material shortage for inputs.
                if (hasInputShortage(plan, capture)) yield RecipePlanCodes.CODE_MATERIAL_SHORTAGE;
                String diagnostic = firstErrorCode(plan);
                yield diagnostic.isEmpty() ? RecipePlanCodes.CODE_MATERIAL_SHORTAGE : diagnostic;
            }
            case STALE -> RecipePlanCodes.CODE_STALE;
            case BUDGET_EXHAUSTED -> RecipePlanCodes.CODE_BUDGET_EXHAUSTED;
            case UNSUPPORTED -> {
                if (!capture.stockKnown()) yield RecipePlanCodes.CODE_STOCK_UNKNOWN;
                if (!capture.stationsTrusted()) yield RecipePlanCodes.CODE_STOCK_UNKNOWN;
                String diagnostic = firstErrorCode(plan);
                yield diagnostic.isEmpty() ? RecipePlanCodes.CODE_UNSUPPORTED : diagnostic;
            }
            default -> {
                String diagnostic = firstErrorCode(plan);
                yield diagnostic.isEmpty() ? RecipePlanCodes.CODE_UNSUPPORTED : diagnostic;
            }
        };
    }

    private static String planMessage(Plan plan, RecipePlanSnapshotSource.Capture capture) {
        return switch (plan.status()) {
            case READY -> RecipePlanCodes.MSG_PREVIEW_READY;
            case STALE -> RecipePlanCodes.MSG_PREVIEW_STALE;
            case UNSUPPORTED -> {
                if (!capture.stockKnown()) yield RecipePlanCodes.MSG_PREVIEW_UNKNOWN_STOCK;
                if (!capture.stationsTrusted()) yield RecipePlanCodes.MSG_PREVIEW_UNKNOWN_WORLD;
                yield RecipePlanCodes.MSG_PREVIEW_NOT_READY;
            }
            default -> RecipePlanCodes.MSG_PREVIEW_NOT_READY;
        };
    }

    private static String firstErrorCode(Plan plan) {
        for (PlanDiagnostic diagnostic : plan.diagnostics()) {
            if (diagnostic.severity() == PlanSeverity.ERROR) return diagnostic.code();
        }
        return "";
    }

    private static boolean hasCraftingTable(RecipePlanSnapshotSource.Capture capture) {
        for (Station station : capture.snapshot().stations()) {
            if (station.spec() != null
                    && VanillaCraftingIndex.CRAFTING_TABLE_GROUP.equals(station.spec().machineGroup())) {
                return true;
            }
        }
        return false;
    }

    private static String stationId(Plan plan, RecipePlanSnapshotSource.Capture capture) {
        for (PlanStage stage : plan.stages()) {
            if (stage.preferredStation().isPresent()) return stage.preferredStation().get().value();
        }
        return capture.stationId();
    }

    /**
     * Material/shortage detail. READY uses the exact consumed map chosen by the planner; NO_SOLUTION
     * uses proven shortage lines plus the remaining input requirements; unknown stock reports no
     * fabricated counts.
     */
    private static List<RecipePlanPreview.MaterialLine> materials(
            RecipePlanSnapshotSource.Capture capture, Recipe recipe, Plan plan) {
        Map<ResourceKey, Integer> stock = capture.snapshot().confirmedStock();
        if (plan.status() == PlanStatus.READY) {
            LinkedHashMap<String, RecipePlanPreview.MaterialLine> lines = new LinkedHashMap<>();
            for (PlanStage stage : plan.stages()) {
                for (Map.Entry<ResourceKey, Integer> entry : stage.consumed().entrySet()) {
                    ResourceKey key = entry.getKey();
                    int required = entry.getValue() == null ? 0 : entry.getValue();
                    RecipePlanPreview.MaterialLine prior = lines.get(key.canonical());
                    int aggregated = prior == null ? required : prior.required() + required;
                    lines.put(key.canonical(), new RecipePlanPreview.MaterialLine(key, aggregated,
                            stock.getOrDefault(key, 0), false, ""));
                }
            }
            return sorted(lines.values());
        }
        if (plan.status() != PlanStatus.NO_SOLUTION) return List.of();
        LinkedHashMap<String, RecipePlanPreview.MaterialLine> lines = new LinkedHashMap<>();
        LinkedHashMap<String, ShortageCause> proofCauses = new LinkedHashMap<>();
        boolean stationProblem = false;
        for (ShortageProof proof : plan.shortages()) {
            if (capture.outputKey().equals(proof.resource())) {
                // The goal roll-up proof is not a material line. It only marks a station problem
                // when the proved cause is machine/capability; material shortages roll up to inputs.
                if (proof.cause() == ShortageCause.NO_MACHINE
                        || proof.cause() == ShortageCause.MISSING_CAPABILITY) {
                    stationProblem = true;
                }
                continue;
            }
            proofCauses.putIfAbsent(proof.resource().canonical(), proof.cause());
        }
        // Aggregate per ingredient group: repeated slots of the same ingredient and alternative
        // sets are one material line, so 8 cobblestone slots read "8 required / N available"
        // instead of a single slot's proof (which may be 1/0 after earlier slots held stock).
        LinkedHashMap<String, IngredientGroup> groups = new LinkedHashMap<>();
        for (Ingredient ingredient : recipe.inputs()) {
            if (ingredient.anyOfItems().isEmpty()) continue;
            List<ItemKey> alternatives = new ArrayList<>(ingredient.anyOfItems());
            alternatives.sort(Comparator.comparing(ItemKey::canonical));
            StringBuilder signatureText = new StringBuilder();
            for (ItemKey option : alternatives) signatureText.append(option.canonical()).append(',');
            String signature = signatureText.toString();
            IngredientGroup group = groups.computeIfAbsent(signature,
                    ignored -> new IngredientGroup(alternatives));
            group.required += ingredient.count() * capture.quantity();
        }
        java.util.Set<String> coveredAlternatives = new java.util.HashSet<>();
        for (IngredientGroup group : groups.values()) {
            if (group.alternatives.isEmpty()) continue;
            int available = 0;
            ItemKey display = group.alternatives.get(0);
            boolean picked = false;
            ShortageCause proofCause = null;
            for (ItemKey option : group.alternatives) {
                int amount = stock.getOrDefault(option, 0);
                available += amount;
                if (!picked && amount > 0) {
                    display = option;
                    picked = true;
                }
                if (proofCauses.containsKey(option.canonical())) {
                    coveredAlternatives.add(option.canonical());
                    if (proofCause == null) proofCause = proofCauses.get(option.canonical());
                }
            }
            boolean shortage = proofCause != null || (!stationProblem && available < group.required);
            String cause = proofCause != null ? proofCause.name()
                    : (shortage ? "MATERIAL_SHORTAGE" : "");
            lines.put(display.canonical(), new RecipePlanPreview.MaterialLine(display, group.required,
                    available, shortage, cause));
        }
        // Proven shortages outside the recipe's item inputs (e.g. fuel) are kept verbatim.
        for (Map.Entry<String, ShortageCause> proof : proofCauses.entrySet()) {
            if (coveredAlternatives.contains(proof.getKey())) continue;
            for (ShortageProof raw : plan.shortages()) {
                if (!raw.resource().canonical().equals(proof.getKey())) continue;
                lines.putIfAbsent(proof.getKey(), new RecipePlanPreview.MaterialLine(raw.resource(),
                        raw.required(), raw.available(), true, proof.getValue().name()));
                break;
            }
        }
        return sorted(lines.values());
    }

    private static List<RecipePlanPreview.MaterialLine> sorted(
            java.util.Collection<RecipePlanPreview.MaterialLine> lines) {
        List<RecipePlanPreview.MaterialLine> out = new ArrayList<>(lines);
        out.sort(Comparator.comparing(line -> line.resource().canonical()));
        return List.copyOf(out);
    }

    private static final class IngredientGroup {
        final List<ItemKey> alternatives;
        int required;

        IngredientGroup(List<ItemKey> alternatives) {
            this.alternatives = alternatives;
        }
    }
}
