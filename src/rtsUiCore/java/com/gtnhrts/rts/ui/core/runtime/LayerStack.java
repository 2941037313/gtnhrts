package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.Overlay;
import com.gtnhrts.rts.api.ui.OverlayKind;
import com.gtnhrts.rts.api.ui.PageId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Ordered overlay stack: zOrder descending, id ascending; pass-through HUD layers never own input. */
public final class LayerStack {
    private final Map<String, Overlay> byId = new LinkedHashMap<>();
    private static final Comparator<Overlay> ORDER = Comparator.comparingDouble(Overlay::zOrder).reversed().thenComparing(Overlay::id);
    public boolean publish(Overlay overlay) {
        Objects.requireNonNull(overlay, "overlay");
        if (overlay.modal() && overlay.passThrough()) return false;
        Overlay old = byId.get(overlay.id());
        if (old != null && (!old.owner().equals(overlay.owner()) || old.kind() != overlay.kind())) return false;
        if (overlay.equals(old)) return false;
        byId.put(overlay.id(), overlay); return true;
    }
    public boolean remove(String id) { return id != null && byId.remove(id) != null; }
    public int clearOwner(PageId owner) {
        int before = byId.size(); byId.values().removeIf(o -> o.owner().equals(owner)); return before - byId.size();
    }
    public List<Overlay> overlays() {
        List<Overlay> list = new ArrayList<>(byId.values()); list.sort(ORDER); return List.copyOf(list);
    }
    public Optional<Overlay> topInteractive() { return overlays().stream().filter(o -> !o.passThrough()).findFirst(); }
    public Optional<InputOwner> topInputOwner() {
        return topInteractive().map(o -> o.kind() == OverlayKind.SCREEN_MODAL ? InputOwner.MODAL : o.kind() == OverlayKind.POPUP ? InputOwner.POPUP : InputOwner.OVERLAY);
    }
    public List<String> interactiveLayerIdsBottomUp() {
        List<Overlay> list = overlays(); List<String> ids = new ArrayList<>();
        for (int i = list.size() - 1; i >= 0; i--) if (!list.get(i).passThrough()) ids.add("overlay:" + list.get(i).id());
        return List.copyOf(ids);
    }
}
