package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.nav.NavigationHandle;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import java.util.Objects;

/** NavigationHandle facade over one executor; rejected id-reuse handles are terminal no-ops. */
public final class PathHandle implements NavigationHandle {
    private final String requestId;
    private final PathExecutor executor;
    private final Path fixedRejected;
    private final Path originalPath;

    PathHandle(String requestId, PathExecutor executor, Path originalPath) {
        this.requestId = Objects.requireNonNull(requestId, "requestId");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.fixedRejected = null;
        this.originalPath = originalPath;
    }

    PathHandle(String requestId, Path fixedRejected) {
        this.requestId = Objects.requireNonNull(requestId, "requestId");
        this.executor = null;
        this.fixedRejected = Objects.requireNonNull(fixedRejected, "fixedRejected");
        this.originalPath = null;
    }

    Path originalPath() {
        return originalPath;
    }

    @Override
    public String requestId() {
        return requestId;
    }

    @Override
    public NavigationStatus status() {
        return executor == null ? fixedRejected.status() : executor.status();
    }

    @Override
    public void tick() {
        if (executor != null) {
            executor.tick();
        }
    }

    @Override
    public void cancel() {
        if (executor != null) {
            executor.cancel();
        }
    }

    @Override
    public Path currentPath() {
        return executor == null ? fixedRejected : executor.currentPath();
    }

    public int usedTicks() {
        return executor == null ? 0 : executor.usedTicks();
    }
}
