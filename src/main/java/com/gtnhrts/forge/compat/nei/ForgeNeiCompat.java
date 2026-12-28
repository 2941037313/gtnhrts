package com.gtnhrts.forge.compat.nei;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.ui.compat.nei.NeiBridge;
import com.gtnhrts.rts.ui.compat.nei.NeiFavorites;

/**
 * Assembly and optional Forge-side helpers for P116. The returned bridge only reports AVAILABLE for
 * NEI 2.8.x on Forge's mod list; the bookmark reader and client state sampler are otherwise never
 * used. Wiring into the Forge lifecycle/input host is intentionally not done here.
 */
public final class ForgeNeiCompat {
    private ForgeNeiCompat() {
    }

    public static NeiBridge createBridge(DiagnosticSink diagnostics) {
        return new NeiBridge(new ForgeNeiProbe(), diagnostics,
                new NeiFavorites(new NeiBookmarkReader()), null);
    }

    public static NeiClientState clientState(NeiBridge bridge) {
        return new NeiClientState(bridge);
    }
}
