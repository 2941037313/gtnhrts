package com.gtnhrts.rts.automation.nav.world;

import com.gtnhrts.rts.api.nav.NavigationHandle;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationService;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.autocore.nav.NavCodes;
import com.gtnhrts.rts.autocore.nav.NavPlanner;
import com.gtnhrts.rts.autocore.nav.NavShapeSource;
import com.gtnhrts.rts.automation.nav.exec.PathExecutionService;
import com.gtnhrts.rts.automation.nav.exec.PathExecutionDiagnostics;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * P039's single NavigationService integration adapter. Planning is delegated to the real
 * {@link NavPlanningFacade}; execution start is delegated to P045 {@link PathExecutionService}.
 * This is not a second navigation engine and adds no API types, static mutable state or threads.
 */
public final class DefaultNavigationService implements NavigationService {
    /**
     * Constructs the execution delegate with {@code this} as planner, avoiding a two-phase setter
     * or a circular constructor. The factory must only construct/return the service, not invoke it.
     */
    @FunctionalInterface
    public interface ExecutionFactory {
        PathExecutionService create(NavigationService planner);
    }

    private final NavPlanningFacade planning;
    private final PathExecutionService execution;
    private final Object startLock = new Object();
    private final Map<String, NavigationHandle> started = new LinkedHashMap<>();

    /**
     * Direct delegate injection for an execution service already wired to this adapter. For
     * automatic P045 reroute wiring use the {@link ExecutionFactory} constructor or {@link #wire}.
     */
    public DefaultNavigationService(NavPlanningFacade planning, PathExecutionService execution) {
        if (planning == null || execution == null) throw new IllegalArgumentException("navigation delegates");
        this.planning = planning;
        this.execution = execution;
    }

    public DefaultNavigationService(NavPlanningFacade planning, ExecutionFactory factory) {
        if (planning == null || factory == null) throw new IllegalArgumentException("navigation wiring");
        this.planning = planning;
        PathExecutionService created = factory.create(this);
        if (created == null) throw new IllegalArgumentException("execution factory returned null");
        this.execution = created;
    }

    public static DefaultNavigationService wire(Clock clock, NavShapeSource shapes, ExecutionFactory factory) {
        return new DefaultNavigationService(new NavPlanningFacade(clock, shapes), factory);
    }

    /** Live shape source entry; real Minecraft runtime remains blocked by the harness. */
    public static DefaultNavigationService live(Clock clock, ExecutionFactory factory) {
        return new DefaultNavigationService(NavPlanningFacade.live(clock), factory);
    }

    @Override
    public Path plan(NavigationRequest request) {
        if (request == null) throw new IllegalArgumentException("request");
        try {
            Path path = planning.compileAndPlan(request.snapshot(), request);
            if (path != null) return path;
        } catch (RuntimeException unavailable) {
            // No exception text escapes; use existing C03 stale/unavailable code as failed plan.
        }
        return failedPath(request, NavCodes.STALE);
    }

    /**
     * Interface delegation: the supplied path is handed unchanged to P045; validation/failure
     * statuses belong to the executor. Returns the same PathHandle (also idempotent by requestId).
     */
    @Override
    public NavigationHandle start(NavigationRequest request, Path path) {
        if (request == null) throw new IllegalArgumentException("request");
        try {
            NavigationHandle handle = execution.start(request, path);
            remember(request.requestId(), handle);
            return handle;
        } catch (RuntimeException unavailable) {
            NavigationHandle terminal = new FailedHandle(request.requestId(),
                    failedPath(request, PathExecutionDiagnostics.STUCK));
            remember(request.requestId(), terminal);
            return terminal;
        }
    }

    /**
     * Convenience overload matching the one-request start workflow: plan first, delegate only a
     * PLANNED path to P045, and preserve a planning FAILED path as a terminal handle without
     * starting execution or inventing success.
     */
    public NavigationHandle start(NavigationRequest request) {
        if (request == null) throw new IllegalArgumentException("request");
        Path path = plan(request);
        if (path.status() == NavigationStatus.PLANNED) return start(request, path);
        Path terminal = path.status() == NavigationStatus.FAILED
                ? path : failedPath(request, NavCodes.STALE);
        NavigationHandle handle = new FailedHandle(request.requestId(), terminal);
        remember(request.requestId(), handle);
        return handle;
    }

    @Override
    public void cancel(String requestId) {
        if (requestId == null || requestId.isEmpty()) return;
        purgeTerminal();
        NavigationHandle handle;
        synchronized (startLock) {
            handle = started.get(requestId);
        }
        // Strictly only handles started and remembered through this service are cancellable.
        // Never query execution.handle here: external direct P045 handles are not ours to alter.
        if (handle == null) return;
        handle.cancel();
        if (terminal(handle.status())) {
            synchronized (startLock) {
                started.remove(requestId, handle);
            }
        }
    }

    /**
     * Lookup among still-active handles started through this facade. Terminal handles are evicted
     * on observation; a completed/yielded/cancelled/failed handle is never returned as active.
     */
    public Optional<NavigationHandle> handle(String requestId) {
        if (requestId == null) return Optional.empty();
        purgeTerminal();
        NavigationHandle found;
        synchronized (startLock) {
            found = started.get(requestId);
        }
        if (found != null && terminal(found.status())) {
            synchronized (startLock) {
                started.remove(requestId, found);
            }
            return Optional.empty();
        }
        return Optional.ofNullable(found);
    }

    public NavPlanningFacade planning() {
        return planning;
    }

    public PathExecutionService execution() {
        return execution;
    }

    private void remember(String requestId, NavigationHandle handle) {
        if (handle == null) return;
        purgeTerminal();
        if (terminal(handle.status())) return;
        synchronized (startLock) {
            started.putIfAbsent(requestId, handle);
        }
    }

    /**
     * Opportunistic eviction of terminal handles. Status is sampled outside the adapter lock so
     * executor locks are never nested with this lock; conditional remove protects newer entries.
     */
    private void purgeTerminal() {
        List<Map.Entry<String, NavigationHandle>> snapshot;
        synchronized (startLock) {
            if (started.isEmpty()) return;
            snapshot = new ArrayList<>(started.entrySet());
        }
        for (Map.Entry<String, NavigationHandle> entry : snapshot) {
            NavigationHandle handle = entry.getValue();
            if (terminal(handle.status())) {
                synchronized (startLock) {
                    started.remove(entry.getKey(), handle);
                }
            }
        }
    }

    private static boolean terminal(NavigationStatus status) {
        return status != NavigationStatus.PLANNED && status != NavigationStatus.MOVING;
    }

    private static Path failedPath(NavigationRequest request, String code) {
        return new Path(NavPlanner.pathId(request), request.generation(), request.snapshot().revision(),
                NavigationStatus.FAILED, java.util.List.of(), null, request.target(),
                request.snapshot().observation(), code);
    }

    /** Terminal handle only for planning failure or an execution-delegate exception, never success. */
    private static final class FailedHandle implements NavigationHandle {
        private final String requestId;
        private final Path path;

        FailedHandle(String requestId, Path path) {
            this.requestId = Objects.requireNonNull(requestId, "requestId");
            this.path = Objects.requireNonNull(path, "path");
        }

        @Override public String requestId() { return requestId; }
        @Override public NavigationStatus status() { return path.status(); }
        @Override public void tick() { }
        @Override public void cancel() { }
        @Override public Path currentPath() { return path; }
    }
}
