package com.gtnhrts.dev;

import com.gtnhrts.api.ui.RecipeTreeSelection;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.world.EnumDifficulty;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraftforge.common.DimensionManager;

import java.util.Queue;
import java.util.function.BiConsumer;

/** Perturb a disposable test world's server settings, then load it again without a trigger. */
final class DevWorldReloadE2E {
    private final EnumDifficulty original = Minecraft.getMinecraft().gameSettings.difficulty;
    private String folder;
    private int stage, after;
    private volatile boolean done, peaceful, ordinary;
    private boolean waitingForMenu;

    boolean tick(Minecraft mc, int tick, Queue<Runnable> tasks, BiConsumer<Boolean, String> check) {
        if (tick < after) return false;
        if (waitingForMenu) {
            // The first server sets isServerStopped() before Forge has finished unloading mod data.
            // Re-enter on a later main-menu tick, once the previous server has completely shut down.
            if (mc.getIntegratedServer() != null || mc.theWorld != null) return false;
            waitingForMenu = false;
            mc.displayGuiScreen(null);
            WorldSettings settings = null;
            if (stage == 6) {
                // A separate, disposable control world with no marker and no reserved name.
                folder = "unmarked-control-" + System.currentTimeMillis();
                settings = new WorldSettings(12345L, WorldSettings.GameType.SURVIVAL, false, false, WorldType.FLAT);
            }
            mc.launchIntegratedServer(folder, folder, settings);
            after = tick + 60;
            return false;
        }
        if (mc.theWorld == null || mc.thePlayer == null || mc.getIntegratedServer() == null) return false;
        if (stage == 0) {
            folder = mc.getIntegratedServer().getFolderName();
            if (!DevWorldDifficulty.reserved(folder)) throw new IllegalStateException("Not a disposable test world");
        }
        if (stage % 2 == 0) {
            done = false;
            boolean disturb = stage == 0 || stage == 6;
            tasks.add(() -> {
                var world = DimensionManager.getWorld(0);
                peaceful = world.difficultySetting == EnumDifficulty.PEACEFUL
                        && !world.getGameRules().getGameRuleBooleanValue("doMobSpawning");
                ordinary = world.difficultySetting == EnumDifficulty.HARD
                        && world.getGameRules().getGameRuleBooleanValue("doMobSpawning");
                if (disturb) {
                    world.difficultySetting = EnumDifficulty.HARD;
                    world.setAllowedSpawnTypes(true, true);
                    world.getGameRules().setOrCreateGameRule("doMobSpawning", "true");
                }
                done = true;
            });
            stage++;
            after = tick + 12;
            return false;
        }
        if (!done) return false;
        if (stage == 5 || stage == 7) {
            check.accept(RecipeTreeSelection.current().draft(ProductionQueue.get()) == null,
                    stage == 5 ? "Same-save reconnect discarded the previous crafting tree"
                            : "A different save cannot restore the last crafting tree");
        }
        if (stage == 7 || stage == 9) {
            if (stage == 9) {
                check.accept(ordinary && original == mc.gameSettings.difficulty
                                && folder.equals(mc.getIntegratedServer().getFolderName()),
                        "An unmarked world opened afterwards can keep hard difficulty and spawning enabled");
                return true;
            }
            stage++;
            return false;
        }
        check.accept(peaceful && mc.theWorld.difficultySetting == EnumDifficulty.PEACEFUL
                        && original == mc.gameSettings.difficulty && folder.equals(mc.getIntegratedServer().getFolderName()),
                switch (stage) {
                    case 1 -> "New test world is peaceful without changing options";
                    case 3 -> "Hard difficulty and spawning reset before the next world tick";
                    default -> "Reopened the same save without a new trigger, peaceful and spawning off";
                });
        if (stage == 3 || stage == 5) {
            var tree = RecipeTreeSelection.current();
            tree.remember(new ProductionQueue.QueueEntry(ItemKey.of("minecraft:chest"), null, 2), false);
            check.accept(tree.draft(ProductionQueue.get()) != null, "An unsubmitted crafting tree exists before disconnect");
            mc.theWorld.sendQuittingDisconnectingPacket();
            mc.loadWorld(null);
            mc.displayGuiScreen(new net.minecraft.client.gui.GuiMainMenu());
            waitingForMenu = true;
            after = tick + 60;
        }
        stage++;
        return false;
    }
}
