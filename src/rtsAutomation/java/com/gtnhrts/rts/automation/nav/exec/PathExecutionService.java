package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationService;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.SyntheticInputPort;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.automation.input.InputOwnerSource;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Execution delegate endpoint: start(request,path) returns PathHandle. This is intentionally NOT a
 * second NavigationService implementation; P039/integration must delegate its start to this API.
 */
public final class PathExecutionService {
    private final PathExecutionConfig config;
    private final PlayerControl control;
    private final WorldQuery world;
    private final InputOwnerSource ownerSource;
    private final SyntheticInputPort input;
    private final NavigationService planner;
    private final PathExecutionDiagnostics diagnostics;
    private final Map<String, PathHandle> handles = new LinkedHashMap<>();

    public PathExecutionService(PathExecutionConfig config, PlayerControl control, WorldQuery world,
            InputOwnerSource ownerSource, SyntheticInputPort input, NavigationService planner,
            PathExecutionDiagnostics diagnostics) {
        this.config = Objects.requireNonNull(config, "config");
        this.control = Objects.requireNonNull(control, "control");
        this.world = Objects.requireNonNull(world, "world");
        this.ownerSource = Objects.requireNonNull(ownerSource, "ownerSource");
        this.input = Objects.requireNonNull(input, "input");
        this.planner = planner;
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public synchronized PathHandle start(NavigationRequest request, Path path) {
        Objects.requireNonNull(request, "request");
        PathHandle existing = handles.get(request.requestId());
        if (existing != null) {
            if (Objects.equals(existing.originalPath(), path)) {
                return existing;
            }
            Path rejected = path == null
                    ? PathSnapshotFactory.synthetic(request, NavigationStatus.FAILED,
                            PathExecutionDiagnostics.REUSE_CONFLICT)
                    : PathSnapshotFactory.copy(path, NavigationStatus.FAILED,
                            PathExecutionDiagnostics.REUSE_CONFLICT);
            diagnostics.recordError(PathExecutionDiagnostics.REUSE_CONFLICT, request.requestId(),
                    request.generation(), request.snapshot().revision(), -1, request.snapshot().tick(),
                    "request-id-reuse");
            return new PathHandle(request.requestId(), rejected);
        }
        PathExecutor executor = new PathExecutor(request, path, config, control, world, ownerSource, input, planner,
                diagnostics);
        PathHandle handle = new PathHandle(request.requestId(), executor, path);
        handles.put(request.requestId(), handle);
        return handle;
    }

    public synchronized Optional<PathHandle> handle(String requestId) {
        return Optional.ofNullable(handles.get(requestId));
    }
}
