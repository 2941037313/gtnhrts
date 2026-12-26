package com.gtnhrts.api.ui;

import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.CrucibleRecipeInfo;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.CrucibleSnapshot;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.InfusionRecipeInfo;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.MatrixSnapshot;
import com.gtnhrts.features.thaumcraft.Tc4AspectMaterials;
import com.gtnhrts.features.thaumcraft.Tc4CrucibleAutoController;
import com.gtnhrts.features.thaumcraft.Tc4InfusionAutoController;
import com.gtnhrts.features.thaumcraft.Tc4ResearchAutoController;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;

import java.util.Collections;
import java.util.List;

/**
 * Thaumcraft 4 研究台解谜、坩埚自动炼金倍矿（Issue #38）与自动注魔（Issue #37）的完整 UI API。
 */
public final class Tc4UiApi {
    private static final Tc4UiApi INSTANCE = new Tc4UiApi();

    public static final class Tc4StatusSnapshot {
        public final boolean available;
        public final boolean busy;
        public final String lastStatus;
        public final boolean crucibleActive;
        public final boolean cruciblePaused;
        public final String crucibleStatus;
        public final int crucibleProduced;
        public final int crucibleTarget;
        public final boolean infusionActive;
        public final boolean infusionPaused;
        public final String infusionStatus;
        public final int infusionCompleted;
        public final int infusionTarget;

        public Tc4StatusSnapshot(boolean available, boolean busy, String lastStatus) {
            this(available, busy, lastStatus, false, false, "", 0, 0, false, false, "", 0, 0);
        }

        public Tc4StatusSnapshot(boolean available, boolean busy, String lastStatus,
                                 boolean crucibleActive, boolean cruciblePaused, String crucibleStatus,
                                 int crucibleProduced, int crucibleTarget,
                                 boolean infusionActive, boolean infusionPaused, String infusionStatus,
                                 int infusionCompleted, int infusionTarget) {
            this.available = available;
            this.busy = busy;
            this.lastStatus = lastStatus != null ? lastStatus : "";
            this.crucibleActive = crucibleActive;
            this.cruciblePaused = cruciblePaused;
            this.crucibleStatus = crucibleStatus != null ? crucibleStatus : "";
            this.crucibleProduced = crucibleProduced;
            this.crucibleTarget = crucibleTarget;
            this.infusionActive = infusionActive;
            this.infusionPaused = infusionPaused;
            this.infusionStatus = infusionStatus != null ? infusionStatus : "";
            this.infusionCompleted = infusionCompleted;
            this.infusionTarget = infusionTarget;
        }
    }

    private Tc4UiApi() {}

    public static Tc4UiApi get() {
        return INSTANCE;
    }

    public boolean isAvailable() {
        return Tc4ResearchAutoController.isAvailable() || ThaumcraftMagicBridge.isAvailable();
    }

    public Tc4StatusSnapshot getStatus() {
        Tc4ResearchAutoController r = Tc4ResearchAutoController.get();
        Tc4CrucibleAutoController cr = Tc4CrucibleAutoController.get();
        Tc4InfusionAutoController inf = Tc4InfusionAutoController.get();
        return new Tc4StatusSnapshot(
                isAvailable(),
                r.isBusy(),
                r.getLastStatus(),
                cr.isActive(),
                cr.isPaused(),
                cr.getStatusText(),
                cr.getProducedCount(),
                cr.getTargetCount(),
                inf.isActive() || inf.isWaitingForOrder(),
                inf.isPaused(),
                inf.getStatusText(),
                inf.getCompletedCount(),
                inf.getTargetCount());
    }

    public MagicTaskTarget activeCrucibleOrder() {
        var c = Tc4CrucibleAutoController.get();
        var recipe = c.getActiveRecipe();
        return recipe == null || !c.isActive() && !c.isPaused() ? null
                : new MagicTaskTarget(recipe.id, recipe.output.displayName, c.getCruciblePos());
    }

    public MagicTaskTarget activeInfusionOrder() {
        var c = Tc4InfusionAutoController.get();
        var recipe = c.getActiveRecipe();
        return recipe == null || !c.isActive() && !c.isPaused() ? null
                : new MagicTaskTarget(recipe.id, recipe.output.displayName, c.getMatrixPos());
    }

    /** 返回本存档当前玩家的要素目录和按单位含量排序的用料，仓库索引分帧更新。 */
    public Tc4AspectMaterials.Snapshot getAspectMaterials() {
        return Tc4AspectMaterials.get().snapshot(Minecraft.getMinecraft());
    }

    public boolean setAspectMaterial(String aspect, ItemKey material, boolean selected) {
        return Tc4AspectMaterials.get().setSelected(Minecraft.getMinecraft(), aspect, material, selected);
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

    public List<CrucibleRecipeInfo> getCrucibleRecipes(boolean includeLocked) {
        Minecraft mc = Minecraft.getMinecraft();
        String player = mc != null && mc.thePlayer != null ? mc.thePlayer.getCommandSenderName() : "";
        return ThaumcraftMagicBridge.getUnlockedCrucibleRecipes(player, includeLocked);
    }

    public List<CrucibleSnapshot> scanNearbyCrucibles() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return Collections.emptyList();
        return ThaumcraftMagicBridge.scanPermittedCrucibles(mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer), 48);
    }

    public String previewCrucibleFeed(CrucibleRecipeInfo recipe) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || recipe == null) return "";
        return Tc4CrucibleAutoController.get().previewAspectFeedSummary(mc, recipe);
    }

    public String previewCrucibleFeed(CrucibleRecipeInfo recipe, int count, CrucibleSnapshot pot) {
        return Tc4CrucibleAutoController.get().previewAspectFeedSummary(Minecraft.getMinecraft(), recipe, pot, count);
    }

    public UiActionResult startCrucible(CrucibleRecipeInfo recipe, int count, BlockPos3 preferredCrucible) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return UiActionResult.notInWorld();
        Tc4CrucibleAutoController c = Tc4CrucibleAutoController.get();
        boolean ok = c.start(mc, recipe, count, preferredCrucible);
        return ok ? UiActionResult.ok(c.getStatusText()) : UiActionResult.fail("TC4_CRUCIBLE_FAILED", c.getLastActionMessage());
    }

    public UiActionResult pauseCrucible() {
        Tc4CrucibleAutoController c = Tc4CrucibleAutoController.get();
        c.pause();
        return UiActionResult.ok(c.getStatusText());
    }

    public UiActionResult resumeCrucible() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return UiActionResult.notInWorld();
        Tc4CrucibleAutoController c = Tc4CrucibleAutoController.get();
        boolean ok = c.resume(mc);
        return ok ? UiActionResult.ok(c.getStatusText()) : UiActionResult.fail("TC4_CRUCIBLE_RESUME", c.getLastActionMessage());
    }

    public UiActionResult stopCrucible() {
        Tc4CrucibleAutoController c = Tc4CrucibleAutoController.get();
        c.stop();
        return UiActionResult.ok(c.getStatusText());
    }

    public List<InfusionRecipeInfo> getInfusionRecipes(boolean includeLocked) {
        Minecraft mc = Minecraft.getMinecraft();
        String player = mc != null && mc.thePlayer != null ? mc.thePlayer.getCommandSenderName() : "";
        return ThaumcraftMagicBridge.getUnlockedInfusionRecipes(player, includeLocked);
    }

    public List<MatrixSnapshot> scanNearbyMatrices() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return Collections.emptyList();
        return ThaumcraftMagicBridge.scanPermittedMatrices(mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer), 48);
    }

    public String previewInfusionFeed(InfusionRecipeInfo recipe, BlockPos3 preferredMatrix) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || recipe == null) return "";
        return Tc4InfusionAutoController.get().previewDistillFeedSummary(mc, recipe, preferredMatrix);
    }

    public UiActionResult startInfusion(InfusionRecipeInfo recipe, int count, BlockPos3 preferredMatrix) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return UiActionResult.notInWorld();
        Tc4InfusionAutoController c = Tc4InfusionAutoController.get();
        boolean ok = c.start(mc, recipe, count, preferredMatrix);
        return ok ? UiActionResult.ok(c.getStatusText()) : UiActionResult.fail("TC4_INFUSION_FAILED", c.getLastActionMessage());
    }

    public UiActionResult pauseInfusion() {
        Tc4InfusionAutoController c = Tc4InfusionAutoController.get();
        c.pause();
        return UiActionResult.ok(c.getStatusText());
    }

    public UiActionResult resumeInfusion() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return UiActionResult.notInWorld();
        Tc4InfusionAutoController c = Tc4InfusionAutoController.get();
        boolean ok = c.resume(mc);
        return ok ? UiActionResult.ok(c.getStatusText()) : UiActionResult.fail("TC4_INFUSION_RESUME", c.getLastActionMessage());
    }

    public UiActionResult stopInfusion() {
        Tc4InfusionAutoController c = Tc4InfusionAutoController.get();
        c.stop();
        return UiActionResult.ok(c.getStatusText());
    }
}
