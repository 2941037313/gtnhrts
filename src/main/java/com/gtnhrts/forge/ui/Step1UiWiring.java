package com.gtnhrts.forge.ui;

import com.gtnhrts.rts.api.core.TaskFilter;
import com.gtnhrts.rts.api.core.TaskGroup;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.diag.DiagnosticView;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.core.diag.DiagnosticService;
import com.gtnhrts.rts.core.task.queue.QueueSnapshot;
import com.gtnhrts.rts.ui.page.recipe.RecipeBrowser;
import com.gtnhrts.rts.ui.page.recipe.RecipePage;
import com.gtnhrts.rts.ui.page.recipe.RecipeSearchView;
import com.gtnhrts.rts.ui.page.storage.Step1StockPanel;
import com.gtnhrts.rts.ui.page.storage.StorageCatalogView;
import com.gtnhrts.rts.ui.page.storage.StoragePage;
import com.gtnhrts.rts.ui.page.tasks.Step1OrderQueue;
import com.gtnhrts.rts.ui.page.tasks.TasksPage;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * W7 call sites for the step-1 Commander wiring. UiModule stays the single assembly writer: it
 * constructs one {@link Step1UiBridge} per world session and calls the helpers below instead of
 * hand-building pages.
 *
 * <p>UiModule integration (W7 owns the file; wired in this tree):
 * <ol>
 *   <li>{@link #SYNCHRONOUS_COMMANDS} is added to the {@code HostCommandBridge} synchronous set so
 *       {@code recipe.preview/order} and {@code step1.storage.check/fetch/deposit} settle as
 *       terminal acknowledgements instead of remaining pending until timeout;</li>
 *   <li>the bridge is built once with {@link Step1UiBridge#of} from the world-scoped
 *       {@code Step1Runtime} suppliers, so world switches need no page rebuild;</li>
 *   <li>the 5-arg {@code registerPages} overload selects {@link #recipePage},
 *       {@link #storagePage} and {@link #tasksSource}; the old 4-arg overload without a bridge
 *       keeps working for tests.</li>
 * </ol>
 */
public final class Step1UiWiring {
    /** Commands whose handler returns a terminal result; all must be in HostCommandBridge's set. */
    public static final Set<String> SYNCHRONOUS_COMMANDS = Set.of(
            "recipe.preview", "recipe.order",
            "step1.storage.check", "step1.storage.fetch", "step1.storage.deposit");

    private Step1UiWiring() {
    }

    /** Step-1 production recipe page: real preview/order commands plus the preview read port. */
    public static RecipePage recipePage(RecipeSearchView.SearchPort search, RecipeBrowser browser,
            Step1UiBridge bridge) {
        return new RecipePage(search, browser, bridge.recipePreviewPort(), bridge.recipeTaskStatus());
    }

    /** Step-1 production storage page: real catalog, confirmed counts and check/fetch/deposit. */
    public static StoragePage storagePage(Step1UiBridge bridge) {
        return new StoragePage(new StorageCatalogView(bridge.catalogSource()),
                new Step1StockPanel(bridge.stockPanelSource()));
    }

    /** Step-1 tasks data: live TaskService rows, root queue groups, diagnostics and order queue. */
    public static TasksPage.TasksReadOnlySource tasksSource(RtsServices services, Step1UiBridge bridge) {
        return () -> {
            TaskService taskService = null;
            List<TaskView> views = List.of();
            List<QueueSnapshot> queues = List.of();
            if (services != null) {
                try {
                    taskService = services.find(TaskService.class).orElse(null);
                    if (taskService != null) views = taskService.list(TaskFilter.all());
                } catch (RuntimeException unavailable) {
                    taskService = null;
                    views = List.of();
                }
            }
            if (taskService != null) queues = rootQueue(taskService);
            List<DiagnosticView> messages = List.of();
            if (services != null) {
                try {
                    DiagnosticService diagnostics = services.find(DiagnosticService.class).orElse(null);
                    if (diagnostics != null) {
                        var events = diagnostics.events();
                        messages = events.stream().skip(Math.max(0, events.size() - 100)).map(e -> new DiagnosticView(
                                Long.toString(e.seq()), e.reasonCode(), null, e.severity(),
                                e.fields().getOrDefault("message_key", e.reasonCode()), List.of(), List.of(),
                                true, null)).toList();
                    }
                } catch (RuntimeException unavailable) {
                    messages = List.of();
                }
            }
            Step1OrderQueue orders = bridge == null ? Step1OrderQueue.empty() : bridge.orderQueue();
            return new TasksPage.TasksData(views, queues, List.of(), messages, orders);
        };
    }

    /** Step-1 tasks page with the live source; locate stays unavailable (not opened in step 1). */
    public static TasksPage tasksPage(RtsServices services, Step1UiBridge bridge) {
        return new TasksPage(tasksSource(services, bridge), false);
    }

    private static List<QueueSnapshot> rootQueue(TaskService taskService) {
        try {
            TaskGroup root = taskService.rootGroup();
            if (root == null || root.orderedChildren().isEmpty()) return List.of();
            List<TaskView> members = new ArrayList<>();
            for (TaskId id : root.orderedChildren()) {
                Optional<TaskView> view = taskService.find(id);
                if (view.isEmpty()) return List.of();
                members.add(view.get());
            }
            return List.of(new QueueSnapshot(root, members));
        } catch (RuntimeException unavailable) {
            return List.of();
        }
    }
}
