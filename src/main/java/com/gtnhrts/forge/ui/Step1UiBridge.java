package com.gtnhrts.forge.ui;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource;
import com.gtnhrts.rts.automation.step1.order.OrderQueueView;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanPreview;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanSession;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageService;
import com.gtnhrts.rts.ui.page.recipe.RecipeOrderFlow;
import com.gtnhrts.rts.ui.page.recipe.RecipePreviewView;
import com.gtnhrts.rts.ui.page.storage.Step1StockPanel;
import com.gtnhrts.rts.ui.page.storage.StorageCatalogView;
import com.gtnhrts.rts.ui.page.tasks.Step1OrderQueue;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * World-scoped step-1 UI data bridge. It is the only place where the Commander pages meet
 * automation services: {@link Step1StockPanel}, {@link RecipePreviewView.ReadPort},
 * {@link RecipeOrderFlow.TaskStatusPort} and {@link Step1OrderQueue} are neutral projections, and
 * the page layer never imports {@code rtsAutomation}. All reads are live (no cached counts) and
 * unknown values stay unknown instead of becoming zero.
 *
 * <p>W7 builds one instance per world session (or rebinds the suppliers when the world changes) and
 * passes it to {@link Step1UiWiring}; after world exit the suppliers return null/empty and the pages
 * show "unavailable"/"unknown" rather than stale data.
 */
public final class Step1UiBridge {
    /** Task lookup kept narrow so tests do not need a TaskService implementation. */
    @FunctionalInterface
    public interface TaskLookup {
        Optional<TaskView> find(String taskId);

        TaskLookup NONE = taskId -> Optional.empty();
    }

    private final Supplier<Step1StationSource> stations;
    private final Supplier<Step1StorageService.UiSnapshot> stock;
    private final Supplier<OrderQueueView> orders;
    private final Function<String, RecipePlanPreview> previews;
    private final TaskLookup tasks;

    public Step1UiBridge(Supplier<Step1StationSource> stations,
            Supplier<Step1StorageService.UiSnapshot> stock, Supplier<OrderQueueView> orders,
            Function<String, RecipePlanPreview> previews, TaskLookup tasks) {
        this.stations = stations;
        this.stock = stock;
        this.orders = orders;
        this.previews = previews == null ? planId -> null : previews;
        this.tasks = tasks == null ? TaskLookup.NONE : tasks;
    }

    /**
     * Production factory used by W7. {@code plans} resolves the current world-scoped plan session
     * (same supplier as the recipe commands); {@code services} resolves the world TaskService.
     */
    public static Step1UiBridge of(Supplier<Step1StationSource> stations,
            Supplier<Step1StorageService.UiSnapshot> stock, Supplier<OrderQueueView> orders,
            Supplier<RecipePlanSession> plans, RtsServices services) {
        Function<String, RecipePlanPreview> previewLookup = planIdText -> {
            if (planIdText == null || planIdText.isBlank()) return null;
            try {
                RecipePlanSession session = plans == null ? null : plans.get();
                if (session == null || session.closed()) return null;
                return session.findPreview(new PlanId(planIdText)).orElse(null);
            } catch (RuntimeException unavailable) {
                return null;
            }
        };
        TaskLookup lookup = taskId -> {
            if (taskId == null || taskId.isBlank() || services == null) return Optional.empty();
            try {
                TaskService service = services.find(TaskService.class).orElse(null);
                if (service == null) return Optional.empty();
                return service.find(TaskId.parse(taskId));
            } catch (RuntimeException invalid) {
                return Optional.empty();
            }
        };
        return new Step1UiBridge(stations, stock, orders, previewLookup, lookup);
    }

    // ------------------------------------------------------------------ storage / stock

    /** Stock panel source: W3 confirmed snapshot, with a W2 catalog-only fallback when W3 is absent. */
    public Step1StockPanel.Source stockPanelSource() {
        return new Step1StockPanel.Source() {
            @Override public Step1StockPanel.Snapshot read() {
                Step1StorageService.UiSnapshot snapshot = readStock();
                if (snapshot != null) return mapStock(snapshot);
                return mapCatalogOnly();
            }

            @Override public Step1StockPanel.TaskInfo task(String taskId) {
                return taskInfo(taskId);
            }
        };
    }

    /** Storage catalog view over the same W2/W3 storage rows; no fake "available" entries. */
    public StorageCatalogView.Source catalogSource() {
        return () -> {
            Step1StockPanel.Snapshot snapshot = stockPanelSource().read();
            if (snapshot == null) {
                return new StorageCatalogView.Snapshot("", List.of(), false,
                        "rts.ui.step1.stock.status.unavailable");
            }
            List<StorageCatalogView.Entry> entries = new ArrayList<>();
            for (Step1StockPanel.StorageRow row : snapshot.storages()) {
                StorageCatalogView.Availability availability = row.reachable()
                        ? StorageCatalogView.Availability.AVAILABLE : StorageCatalogView.Availability.UNAVAILABLE;
                String reason = row.reasonKey();
                entries.add(new StorageCatalogView.Entry(row.label(), row.providerId().isBlank() ? "step1" : row.providerId(),
                        row.storageId(), availability, row.read() ? "CONFIRMED" : "OBSERVED", false, reason));
            }
            return new StorageCatalogView.Snapshot("step1:" + snapshot.stockRevision(), entries, true, "");
        };
    }

    private Step1StorageService.UiSnapshot readStock() {
        try {
            return stock == null ? null : stock.get();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private Step1StockPanel.Snapshot mapStock(Step1StorageService.UiSnapshot snapshot) {
        List<Step1StockPanel.StockLine> player = stockLines(snapshot.playerStock());
        List<Step1StockPanel.StockLine> storage = stockLines(snapshot.storageStock());
        List<Step1StockPanel.StockLine> confirmed = stockLines(snapshot.confirmedStock());
        List<Step1StockPanel.StorageRow> rows = new ArrayList<>();
        for (Step1StorageService.StorageStatus status : snapshot.storages()) {
            rows.add(new Step1StockPanel.StorageRow(status.storageId(), status.providerId(), status.kind(),
                    storageLabel(status.kind(), status.providerId(), status.storageId()),
                    status.reachable(), status.read(), stockLines(status.stock()), status.reasonKey()));
        }
        return new Step1StockPanel.Snapshot(snapshot.known(), snapshot.unknownReasonKey(),
                snapshot.stockRevision(), snapshot.observedAtTick(), snapshot.worldRevision(),
                snapshot.discoveryStatusCodes(), rows, player, storage, confirmed);
    }

    /** Catalog-only snapshot from W2 discovery: counts stay unknown; W3 check is what fills them. */
    private Step1StockPanel.Snapshot mapCatalogOnly() {
        Step1StationSource source = stations == null ? null : stations.get();
        if (source == null) return null;
        Step1StationSource.Snapshot snapshot;
        try {
            snapshot = source.snapshot().orElse(null);
        } catch (RuntimeException unavailable) {
            snapshot = null;
        }
        List<String> codes;
        try {
            codes = snapshot != null && !snapshot.statusCodes().isEmpty() ? snapshot.statusCodes() : source.statusCodes();
        } catch (RuntimeException unavailable) {
            codes = List.of();
        }
        List<Step1StockPanel.StorageRow> rows = new ArrayList<>();
        if (snapshot != null) {
            for (Step1StationSource.StorageCatalogEntry entry : snapshot.storageEntries()) {
                if (entry.providerId().startsWith("vanilla.player") || "player".equalsIgnoreCase(entry.kind())) continue;
                rows.add(new Step1StockPanel.StorageRow(entry.storageId(), entry.providerId(), entry.kind(),
                        storageLabel(entry.kind(), entry.providerId(), entry.storageId()),
                        entry.reachable(), false, List.of(), entry.reasonKey()));
            }
        }
        return new Step1StockPanel.Snapshot(false, "", 0L, snapshot == null ? 0L : snapshot.tick(),
                snapshot == null ? 0L : snapshot.worldRevision(), codes, rows,
                List.of(), List.of(), List.of());
    }

    private Step1StockPanel.TaskInfo taskInfo(String taskId) {
        Optional<TaskView> view = tasks.find(taskId);
        if (view.isEmpty()) return null;
        TaskView task = view.get();
        String code = task.failure() == null ? "" : task.failure().code();
        String message = task.failure() == null ? "" : task.failure().messageKey();
        return new Step1StockPanel.TaskInfo(task.id().canonical(), task.spec().kind().id(),
                task.state().name(), code, message);
    }

    // ------------------------------------------------------------------ recipe preview/order

    /** Real preview read port: maps the world-scoped {@link RecipePlanPreview} to the page view. */
    public RecipePreviewView.ReadPort recipePreviewPort() {
        return planId -> {
            RecipePlanPreview preview;
            try {
                preview = planId == null || planId.isBlank() ? null : previews.apply(planId);
            } catch (RuntimeException unavailable) {
                preview = null;
            }
            return preview == null ? null : mapPreview(preview);
        };
    }

    /** Maps the world-scoped plan preview to the neutral page projection (also exercised by tests). */
    public static RecipePreviewView.Preview mapPreview(RecipePlanPreview preview) {
        List<RecipePreviewView.Line> materials = new ArrayList<>();
        for (RecipePlanPreview.MaterialLine line : preview.materials()) {
            int missing = line.shortage() ? Math.max(0, line.required() - line.available()) : 0;
            materials.add(new RecipePreviewView.Line(line.resource().canonical(),
                    RecipePlanPreview.label(line.resource()), line.available(), line.required(), missing));
        }
        List<String> gaps = new ArrayList<>();
        for (var diagnostic : preview.diagnostics()) {
            if (diagnostic.messageKey() != null && !diagnostic.messageKey().isBlank()
                    && !gaps.contains(diagnostic.messageKey())) {
                gaps.add(diagnostic.messageKey());
            }
        }
        return new RecipePreviewView.Preview(preview.planId().value(), preview.recipeId().canonical(),
                Long.toString(preview.revision()), preview.revision(), preview.ready(), preview.canSubmit(),
                materials, List.of(), gaps, preview.messageKey(), preview.stale(), false, preview.code(),
                preview.cause(), preview.quantity(), preview.goalAmount(), preview.shortageCompact());
    }

    /** Task state port for accepted recipe orders (taskId -> live TaskView state/failure). */
    public RecipeOrderFlow.TaskStatusPort recipeTaskStatus() {
        return taskId -> {
            Optional<TaskView> view = tasks.find(taskId);
            if (view.isEmpty()) return RecipeOrderFlow.TaskStatus.EMPTY;
            TaskView task = view.get();
            String code = task.failure() == null ? "" : task.failure().code();
            String message = task.failure() == null ? "" : task.failure().messageKey();
            return new RecipeOrderFlow.TaskStatus(task.state().name(), code, message);
        };
    }

    // ------------------------------------------------------------------ order queue

    /** Live craft-order queue projection for the tasks page; empty when the queue is not wired. */
    public Step1OrderQueue orderQueue() {
        OrderQueueView view;
        try {
            view = orders == null ? null : orders.get();
        } catch (RuntimeException unavailable) {
            view = null;
        }
        if (view == null) return Step1OrderQueue.empty();
        List<Step1OrderQueue.Entry> entries = new ArrayList<>();
        for (OrderQueueView.Entry entry : view.entries()) {
            entries.add(new Step1OrderQueue.Entry(entry.taskId(), entry.recipeId(), entry.goalKey(),
                    entry.quantity(), entry.done(), entry.state(), entry.revision(), entry.queuedDraft(),
                    entry.active(), entry.resumePending(), entry.pauseRequested(), entry.cancelRequested(),
                    entry.parked(), entry.parkReason(), entry.phase(), entry.failureCode(),
                    entry.failureMessageKey(), entry.planId(), entry.canPause(), entry.canResume(),
                    entry.canCancel(), entry.canAcknowledge(), entry.recovering()));
        }
        return new Step1OrderQueue(view.tick(), view.activeTaskId(), entries, view.recovering(),
                view.blocked(), view.blockReason(), view.blockTaskId());
    }

    // ------------------------------------------------------------------ mapping helpers

    static List<Step1StockPanel.StockLine> stockLines(Map<ResourceKey, Integer> stock) {
        if (stock == null || stock.isEmpty()) return List.of();
        List<Step1StockPanel.StockLine> lines = new ArrayList<>();
        for (Map.Entry<ResourceKey, Integer> entry : stock.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) continue;
            lines.add(new Step1StockPanel.StockLine(entry.getKey().canonical(), resourceLabel(entry.getKey()),
                    entry.getValue()));
        }
        lines.sort(Comparator.comparing(Step1StockPanel.StockLine::label)
                .thenComparing(Step1StockPanel.StockLine::itemKey));
        return List.copyOf(lines);
    }

    static String resourceLabel(ResourceKey key) {
        if (key instanceof ItemKey item) {
            return item.itemId() + "@" + (item.meta() == 32767 ? "*" : item.meta())
                    + (item.normalizedNbt().isEmpty() ? "" : "#" + item.normalizedNbt());
        }
        if (key instanceof FluidKey fluid) {
            return fluid.fluidName() + (fluid.normalizedNbt().isEmpty() ? "" : "#" + fluid.normalizedNbt());
        }
        return key.canonical();
    }

    /** Human label for a storage row: container type plus block coordinates when encoded in the id. */
    static String storageLabel(String kind, String providerId, String storageId) {
        String label = kind == null || kind.isBlank() ? (providerId == null || providerId.isBlank() ? "storage" : providerId) : kind;
        if (storageId != null) {
            String[] parts = storageId.split("/");
            if (parts.length >= 4) {
                try {
                    int x = Integer.parseInt(parts[parts.length - 3]);
                    int y = Integer.parseInt(parts[parts.length - 2]);
                    int z = Integer.parseInt(parts[parts.length - 1]);
                    return label + " @ " + x + "," + y + "," + z;
                } catch (NumberFormatException ignored) {
                    // Not a coordinate-encoded storage id; keep the plain kind label.
                }
            }
        }
        return label;
    }
}
