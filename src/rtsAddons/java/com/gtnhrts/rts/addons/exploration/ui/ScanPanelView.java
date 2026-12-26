package com.gtnhrts.rts.addons.exploration.ui;

import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import java.util.List;
import java.util.Objects;

/**
 * Immutable projection of P117 scan facts and explicit command lifecycle status. ok(accepted)
 * never maps to DONE: DONE requires complete coverage with no skipped/unloaded/budget cut.
 */
public record ScanPanelView(String requestId, ScanStatus status, String scope, int dimension, ScanScope box,
        int maxBlocks, int hits, int skipped, int unloaded, boolean budgetExhausted, List<String> resultMarkerIds,
        String messageKey, long observedAtTick, boolean awaitingVerification, boolean canCancel,
        boolean canRetry) {
    public ScanPanelView {
        if (requestId == null) requestId = "";
        if (scope == null) scope = "";
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(box, "box");
        if (dimension < 0 || maxBlocks < 0 || hits < 0 || skipped < 0 || unloaded < 0 || observedAtTick < 0) {
            throw new IllegalArgumentException("invalid scan panel counters");
        }
        resultMarkerIds = List.copyOf(Objects.requireNonNull(resultMarkerIds, "resultMarkerIds"));
        Objects.requireNonNull(messageKey, "messageKey");
    }

    public static ScanPanelView idle(ScanScope box) {
        return new ScanPanelView("", ScanStatus.IDLE, "", 0, box, ScanRequestDefaults.MAX_BLOCKS, 0, 0, 0,
                false, List.of(), ExplorationUiKeys.SCAN_IDLE, 0L, false, false, false);
    }

    public static ScanPanelView fromResult(String requestId, ScanResult result, List<String> resultMarkers) {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(result, "result");
        ScanStatus status = result.complete() ? ScanStatus.DONE : ScanStatus.PARTIAL;
        String message = status == ScanStatus.DONE ? ExplorationUiKeys.SCAN_DONE
                : result.budgetExhausted() ? ExplorationUiKeys.SCAN_PARTIAL_BUDGET
                : result.unloadedBlocks() > 0 ? ExplorationUiKeys.SCAN_PARTIAL_UNLOADED
                : ExplorationUiKeys.SCAN_PARTIAL_SKIPPED;
        return new ScanPanelView(requestId, status, result.scope(), result.dimension(), result.box(),
                result.maxBlocks(), result.hits().size(), result.skippedBlocks(), result.unloadedBlocks(),
                result.budgetExhausted(), resultMarkers, message, result.observedAtTick(), false, false, false);
    }

    public static ScanPanelView running(String requestId, String scope, int dimension, ScanScope box,
            int maxBlocks, long observedAtTick, boolean awaitingVerification) {
        return new ScanPanelView(requestId, ScanStatus.RUNNING, scope, dimension, box, maxBlocks, 0, 0, 0,
                false, List.of(), awaitingVerification ? ExplorationUiKeys.SCAN_RUNNING_RECHECK
                : ExplorationUiKeys.SCAN_RUNNING, observedAtTick, awaitingVerification, false, false);
    }

    public static ScanPanelView failed(String requestId, String scope, int dimension, ScanScope box,
            int maxBlocks, String messageKey, long observedAtTick) {
        return new ScanPanelView(requestId, ScanStatus.FAILED, scope, dimension, box, maxBlocks, 0, 0, 0,
                false, List.of(), messageKey, observedAtTick, false, false, true);
    }

    public static ScanPanelView unavailable(String messageKey) {
        return new ScanPanelView("", ScanStatus.UNAVAILABLE, "", 0, ScanScope.at(new com.gtnhrts.rts.api.world.BlockPos(0, 0, 0)),
                0, 0, 0, 0, false, List.of(), messageKey, 0L, false, false, false);
    }

    /** Map an accepted/pending UI command result without ever treating acceptance as completion. */
    public static ScanPanelView accepted(String requestId, String scope, int dimension, ScanScope box,
            int maxBlocks, long observedAtTick, boolean pending) {
        return new ScanPanelView(requestId, ScanStatus.RUNNING, scope, dimension, box, maxBlocks, 0, 0, 0,
                false, List.of(), pending ? ExplorationUiKeys.SCAN_ACCEPTED_PENDING : ExplorationUiKeys.SCAN_RUNNING,
                observedAtTick, false, false, false);
    }

    public boolean completed() {
        return status == ScanStatus.DONE && !budgetExhausted && skipped == 0 && unloaded == 0;
    }

    public static final class ScanRequestDefaults {
        public static final int MAX_BLOCKS = com.gtnhrts.rts.api.exploration.ScanRequest.DEFAULT_MAX_BLOCKS;

        private ScanRequestDefaults() {
        }
    }
}
