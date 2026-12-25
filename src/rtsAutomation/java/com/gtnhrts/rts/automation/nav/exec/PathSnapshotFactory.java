package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import java.util.List;
import java.util.Objects;

/** Copies the plan identity/nodes unchanged and only refreshes status/diagnosticCode. */
public final class PathSnapshotFactory {
    private PathSnapshotFactory() {
    }

    public static Path copy(Path original, NavigationStatus status, String diagnosticCode) {
        Objects.requireNonNull(original, "original");
        Objects.requireNonNull(status, "status");
        return new Path(original.pathId(), original.generation(), original.worldRevision(), status,
                original.nodes(), original.standingSpot(), original.target(), original.observation(),
                diagnosticCode);
    }

    public static Path synthetic(NavigationRequest request, NavigationStatus status, String diagnosticCode) {
        Objects.requireNonNull(request, "request");
        return new Path("exec:" + request.requestId() + ":" + request.generation(), request.generation(),
                request.snapshot().revision(), status, List.of(), null, request.target(),
                request.snapshot().observation(), diagnosticCode);
    }
}
