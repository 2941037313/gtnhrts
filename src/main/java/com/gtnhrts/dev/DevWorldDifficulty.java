package com.gtnhrts.dev;

import com.gtnhrts.GtnhRtsMod;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.launchwrapper.Launch;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.world.EnumDifficulty;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.WorldEvent;

import java.util.regex.Pattern;

/** MC 1.7.10 re-applies the global options difficulty after WorldEvent.Load. A test save
 * must enforce its own difficulty before spawning, without changing options.txt. */
public final class DevWorldDifficulty {
    private static final String MARKER = "gtnhrtsDevPeaceful";
    private static final Pattern TEMPORARY = Pattern.compile("gtnhrts-(?:ui-[0-9]{13}|e2e-ckpt-[0-9]{3,})");
    private static volatile String requested;
    private volatile IntegratedServer owner;

    public static void register() {
        var guard = new DevWorldDifficulty();
        MinecraftForge.EVENT_BUS.register(guard);
        FMLCommonHandler.instance().bus().register(guard);
    }

    static boolean reserved(String folder) {
        return folder != null && ("gtnhrts-e2e-world".equals(folder) || "GTNH-RTS-DrawerWall".equals(folder)
                || TEMPORARY.matcher(folder).matches());
    }

    /** Only the test harness can opt in a save. The commander can also open ordinary player saves. */
    static void prepare(String folder) {
        requested = reserved(folder) ? folder : null;
    }

    static boolean applies(String folder, boolean marked, boolean development, String pending,
                           boolean legacyRules) {
        return marked || reserved(folder) && (development || folder.equals(pending) || legacyRules);
    }

    @SubscribeEvent
    public void load(WorldEvent.Load event) {
        if (!(event.world instanceof WorldServer world)
                || !(world.func_73046_m() instanceof IntegratedServer server)) return;
        if (world.provider.dimensionId == 0) {
            String folder = server.getFolderName();
            var rules = world.getGameRules();
            boolean marked = rules.getGameRuleBooleanValue(MARKER);
            // Older drawer-wall and workshop saves can also be opened from a packaged client.
            // Check their original test rules as well as the reserved folder before marking them.
            boolean legacyRules = rules.getGameRuleBooleanValue("keepInventory")
                    && !rules.getGameRuleBooleanValue("doDaylightCycle")
                    && !rules.getGameRuleBooleanValue("doMobSpawning");
            boolean enabled = applies(folder, marked, Boolean.TRUE.equals(Launch.blackboard.get("fml.deobfuscatedEnvironment")),
                    requested, legacyRules);
            requested = null;
            owner = enabled ? server : null;
            if (!enabled) return;
            if (!marked) rules.setOrCreateGameRule(MARKER, "true");
            GtnhRtsMod.LOG.info("[E2E] Enforcing peaceful in test save {} (reopened={})", folder, marked);
        }
        if (owner == server) enforce(world);
    }

    @SubscribeEvent
    public void unload(WorldEvent.Unload event) {
        if (event.world instanceof WorldServer world && world.provider.dimensionId == 0
                && owner == world.func_73046_m()) owner = null;
    }

    @SubscribeEvent
    public void beforeSpawn(TickEvent.WorldTickEvent event) {
        if (event.phase == TickEvent.Phase.START && owner != null
                && event.world instanceof WorldServer world && world.func_73046_m() == owner) enforce(world);
    }

    private static void enforce(WorldServer world) {
        world.difficultySetting = EnumDifficulty.PEACEFUL;
        world.setAllowedSpawnTypes(false, false);
        var rules = world.getGameRules();
        if (rules.getGameRuleBooleanValue("doMobSpawning")) rules.setOrCreateGameRule("doMobSpawning", "false");
    }

    @SubscribeEvent
    public void client(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.START) return;
        var server = owner;
        if (server == null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld != null && mc.isIntegratedServerRunning() && mc.getIntegratedServer() == server)
            mc.theWorld.difficultySetting = EnumDifficulty.PEACEFUL;
    }
}
