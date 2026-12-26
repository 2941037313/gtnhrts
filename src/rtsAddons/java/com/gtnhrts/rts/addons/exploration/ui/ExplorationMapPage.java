package com.gtnhrts.rts.addons.exploration.ui;

import com.gtnhrts.rts.api.ui.MapProjection;
import java.util.List;
import java.util.Objects;

/** Read-only map page; accepts no raw input and sends no commands. Rendering belongs to P107/P113. */
public final class ExplorationMapPage {
    private final ExplorationPageModel model;

    public ExplorationMapPage(ExplorationPageModel model) {
        this.model = Objects.requireNonNull(model, "model");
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

    public ExplorationViewModel setLayerVisible(MarkerLayer layer, boolean visible) {
        return model.setLayerVisible(layer, visible);
    }

    public ExplorationViewModel selectMarker(String markerId) {
        return model.selectMarker(markerId);
    }

    public ExplorationViewModel resetFilter() {
        return model.resetFilter();
    }

    public RoutePreview previewRoute(String routeId, MapProjection projection) {
        return model.previewRoute(routeId, projection);
    }

    /** Only read-only overlay values; no world query, no map rendering and no projection calculation here. */
    public List<ExplorationOverlayContribution> overlays(MapProjection projection) {
        return model.current().map(view -> ExplorationOverlayContribution.from(view, projection)).orElse(List.of());
    }

}
