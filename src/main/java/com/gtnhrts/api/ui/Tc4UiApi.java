package com.gtnhrts.api.ui;

import com.gtnhrts.thaumcraft.Tc4ResearchAutoController;
import net.minecraft.client.Minecraft;

/**
 * Complete UI API for Thaumcraft 4 Research Table auto-puzzle solving.
 */
public final class Tc4UiApi {
    private static final Tc4UiApi INSTANCE = new Tc4UiApi();

    public static final class Tc4StatusSnapshot {
        public final boolean available;
        public final boolean busy;
        public final String lastStatus;

        public Tc4StatusSnapshot(boolean available, boolean busy, String lastStatus) {
            this.available = available;
            this.busy = busy;
            this.lastStatus = lastStatus != null ? lastStatus : "";
        }
    }

    private Tc4UiApi() {}

    public static Tc4UiApi get() {
        return INSTANCE;
    }

    public boolean isAvailable() {
        return Tc4ResearchAutoController.isAvailable();
    }

    public Tc4StatusSnapshot getStatus() {
        Tc4ResearchAutoController c = Tc4ResearchAutoController.get();
        return new Tc4StatusSnapshot(
                Tc4ResearchAutoController.isAvailable(),
                c.isBusy(),
                c.getLastStatus());
    }

    public UiActionResult solveOpenResearchTable() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return UiActionResult.notInWorld();
        Tc4ResearchAutoController c = Tc4ResearchAutoController.get();
        boolean ok = c.solveOpenResearchTable(mc);
        return ok
                ? UiActionResult.ok(c.getLastStatus())
                : UiActionResult.fail("TC4_SOLVE_FAILED", c.getLastStatus());
    }
}
