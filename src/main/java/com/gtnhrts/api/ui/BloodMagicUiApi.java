package com.gtnhrts.api.ui;

import com.gtnhrts.compat.bloodmagic.BloodMagicBridge;
import com.gtnhrts.compat.bloodmagic.BloodMagicBridge.AltarRecipeInfo;
import com.gtnhrts.compat.bloodmagic.BloodMagicBridge.AltarSnapshot;
import com.gtnhrts.features.bloodmagic.BloodMagicAutoController;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;

import java.util.Collections;
import java.util.List;

/**
 * 血魔法（Blood Magic）血祭坛自动献血与合成的 UI API（Issue #36）。
 */
public final class BloodMagicUiApi {
    private static final BloodMagicUiApi INSTANCE = new BloodMagicUiApi();

    public static final class StatusSnapshot {
        public final boolean available;
        public final boolean active;
        public final boolean paused;
        public final String phase;
        public final String statusText;
        public final int completedCount;
        public final int targetCount;
        public final boolean allowSelfSacrifice;
        public final float minSafeHealth;
        public final boolean waitForFullHealth;
        public final BlockPos3 altarPos;

        public StatusSnapshot(boolean available, boolean active, boolean paused, String phase,
                              String statusText, int completedCount, int targetCount,
                              boolean allowSelfSacrifice, float minSafeHealth,
                              boolean waitForFullHealth, BlockPos3 altarPos) {
            this.available = available;
            this.active = active;
            this.paused = paused;
            this.phase = phase != null ? phase : "IDLE";
            this.statusText = statusText != null ? statusText : "";
            this.completedCount = completedCount;
            this.targetCount = targetCount;
            this.allowSelfSacrifice = allowSelfSacrifice;
            this.minSafeHealth = minSafeHealth;
            this.waitForFullHealth = waitForFullHealth;
            this.altarPos = altarPos;
        }
    }

    private BloodMagicUiApi() {}

    public static BloodMagicUiApi get() {
        return INSTANCE;
    }

    public boolean isAvailable() {
        return BloodMagicBridge.isAvailable();
    }

    public StatusSnapshot getStatus() {
        BloodMagicAutoController c = BloodMagicAutoController.get();
        return new StatusSnapshot(
                BloodMagicBridge.isAvailable(),
                c.isActive(),
                c.isPaused(),
                c.getPhase().name(),
                c.getStatusText(),
                c.getCompletedCount(),
                c.getTargetCount(),
                c.isAllowSelfSacrifice(),
                c.getMinSafeHealth(),
                c.isWaitForFullHealth(),
                c.getAltarPos());
    }

    public List<AltarRecipeInfo> getRecipes() {
        return BloodMagicBridge.getRegisteredCraftRecipes();
    }

    public List<AltarSnapshot> scanNearbyAltars() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return Collections.emptyList();
        return BloodMagicBridge.scanPermittedAltars(mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer), 48);
    }

    public UiActionResult start(AltarRecipeInfo recipe, int count, BlockPos3 preferredAltar,
                                boolean allowSelfSacrifice, float minSafeHealth, boolean waitForFullHealth) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return UiActionResult.notInWorld();
        BloodMagicAutoController c = BloodMagicAutoController.get();
        boolean ok = c.start(mc, recipe, count, preferredAltar, allowSelfSacrifice, minSafeHealth, waitForFullHealth);
        return ok
                ? UiActionResult.ok(c.getStatusText())
                : UiActionResult.fail("BM_START_FAILED", c.getLastActionMessage());
    }

    public MagicTaskTarget activeOrder() {
        var c = BloodMagicAutoController.get();
        var recipe = c.getActiveRecipe();
        return recipe == null || !c.isActive() && !c.isPaused() ? null
                : new MagicTaskTarget(recipe.id, recipe.output.displayName, c.getAltarPos());
    }

    public boolean disableSelfSacrifice() {
        return BloodMagicAutoController.get().disableSelfSacrifice();
    }

    public UiActionResult pause() {
        BloodMagicAutoController c = BloodMagicAutoController.get();
        c.pause();
        return UiActionResult.ok(c.getStatusText());
    }

    public UiActionResult resume() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return UiActionResult.notInWorld();
        BloodMagicAutoController c = BloodMagicAutoController.get();
        boolean ok = c.resume(mc);
        return ok ? UiActionResult.ok(c.getStatusText()) : UiActionResult.fail("BM_RESUME_FAILED", c.getLastActionMessage());
    }

    public UiActionResult stop() {
        BloodMagicAutoController c = BloodMagicAutoController.get();
        c.stop();
        return UiActionResult.ok(c.getStatusText());
    }
}
