package com.gtnhrts.rts.addons.exploration.ui;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.ui.UiResult;
import java.util.Objects;
import java.util.Optional;

/**
 * Scan request page. It never scans itself; only a validated UiCommand goes to the injected
 * transport. Pending/running disables duplicates; a retry uses a fresh requestId after reread.
 */
public final class ExplorationScanPage {
    private final ExplorationPageModel model;
    private final ExplorationActions actions;

    public ExplorationScanPage(ExplorationPageModel model, ExplorationActions actions) {
        this.model = Objects.requireNonNull(model, "model");
        this.actions = Objects.requireNonNull(actions, "actions");
    }

    public ExplorationPageModel model() {
        return model;
    }

    public ExplorationViewModel refresh(String viewKey) {
        return model.refresh(viewKey);
    }

    public ExplorationViewModel refresh() {
        return model.refresh();
    }

    public ScanPanelView scanPanel() {
        return model.current().map(ExplorationViewModel::scan)
                .orElseGet(() -> ScanPanelView.unavailable(ExplorationUiKeys.UNAVAILABLE));
    }

    public boolean canSubmit(String viewKey) {
        ExplorationViewModel view = model.refresh(viewKey);
        return !view.unavailable() && view.scan().status() != ScanStatus.RUNNING
                && view.scan().status() != ScanStatus.UNAVAILABLE;
    }

    public boolean canRetry(String viewKey, String newRequestId) {
        ExplorationViewModel view = model.refresh(viewKey);
        if (view.unavailable() || newRequestId == null || newRequestId.isBlank()) return false;
        ScanPanelView scan = view.scan();
        return scan.status() != ScanStatus.RUNNING && scan.status() != ScanStatus.UNAVAILABLE
                && !newRequestId.equals(scan.requestId());
    }

    public Optional<UiResult> requestScan(String viewKey, String requestId, ScopeId scope, int dimension,
            ScanScope box, int maxBlocks) {
        ExplorationViewModel view = model.refresh(viewKey);
        if (view.unavailable() || view.scan().status() == ScanStatus.RUNNING
                || view.scan().status() == ScanStatus.UNAVAILABLE) return Optional.empty();
        return actions.requestScan(requestId, scope, dimension, box, maxBlocks);
    }

    /** Retry requires new requestId and a fresh read; never replays the old requestId. */
    public Optional<UiResult> retryScan(String viewKey, String newRequestId, ScopeId scope, int dimension,
            ScanScope box, int maxBlocks) {
        ExplorationViewModel view = model.refresh(viewKey);
        if (view.unavailable() || newRequestId == null || newRequestId.isBlank()) return Optional.empty();
        ScanPanelView scan = view.scan();
        if (scan.status() == ScanStatus.RUNNING || scan.status() == ScanStatus.UNAVAILABLE
                || newRequestId.equals(scan.requestId())) return Optional.empty();
        return actions.requestScan(newRequestId, scope, dimension, box, maxBlocks);
    }
}
