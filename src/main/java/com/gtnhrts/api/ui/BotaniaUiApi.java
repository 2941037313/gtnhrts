package com.gtnhrts.api.ui;

import com.gtnhrts.compat.botania.BotaniaBridge;
import com.gtnhrts.compat.botania.BotaniaBridge.Kind;
import com.gtnhrts.compat.botania.BotaniaBridge.RecipeInfo;
import com.gtnhrts.compat.botania.BotaniaBridge.StationSnapshot;
import com.gtnhrts.features.botania.BotaniaAutoController;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;

import java.util.List;

/** 植物魔法专项任务，数量按实际收进背包的成品计算。 */
public final class BotaniaUiApi {
    private static final BotaniaUiApi INSTANCE = new BotaniaUiApi();

    public static final class StatusSnapshot {
        public final boolean available, active, paused;
        public final String phase, statusText;
        public final int completedCount, targetCount;
        public final BlockPos3 stationPos;
        public final RecipeInfo recipe;

        private StatusSnapshot(BotaniaAutoController task) {
            available = BotaniaBridge.isAvailable();
            active = task.isActive();
            paused = task.isPaused();
            phase = task.getPhase().name();
            statusText = task.getStatusText();
            completedCount = task.getCompletedCount();
            targetCount = task.getTargetCount();
            stationPos = task.getStationPos();
            recipe = task.getActiveRecipe();
        }
    }

    private BotaniaUiApi() {}

    public static BotaniaUiApi get() { return INSTANCE; }
    public boolean isAvailable() { return BotaniaBridge.isAvailable(); }
    public StatusSnapshot getStatus() { return new StatusSnapshot(BotaniaAutoController.get()); }
    public List<RecipeInfo> getRecipes(Kind kind) { return BotaniaBridge.getRecipes(kind); }

    public List<StationSnapshot> scanNearby(Kind kind) {
        return BotaniaBridge.scanPermitted(Minecraft.getMinecraft(), kind);
    }

    public UiActionResult start(RecipeInfo recipe, int count, BlockPos3 preferred) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return UiActionResult.notInWorld();
        var task = BotaniaAutoController.get();
        return task.start(mc, recipe, count, preferred)
                ? UiActionResult.ok(task.getStatusText())
                : UiActionResult.fail("BOTANIA_START_FAILED", task.getLastActionMessage());
    }

    public UiActionResult pause() {
        var task = BotaniaAutoController.get();
        task.pause();
        return UiActionResult.ok(task.getStatusText());
    }

    public UiActionResult resume() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return UiActionResult.notInWorld();
        var task = BotaniaAutoController.get();
        return task.resume(mc)
                ? UiActionResult.ok(task.getStatusText())
                : UiActionResult.fail("BOTANIA_RESUME_FAILED", task.getLastActionMessage());
    }

    public UiActionResult stop() {
        var task = BotaniaAutoController.get();
        task.stop();
        return UiActionResult.ok(task.getStatusText());
    }
}
