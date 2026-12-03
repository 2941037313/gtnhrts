package com.rtsbuilding.rtsbuilding;

import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLMissingMappingsEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Pure client-side RTSBuilding UI &amp; camera module bundled inside {@code gtnhrts}.
 *
 * <p>Strictly {@code clientSideOnly = true}: registers ZERO blocks, ZERO items, ZERO entities,
 * ZERO server commands, and ZERO custom Forge network channels so players can join any
 * vanilla/modded GTNH 2.9.0 multiplayer server with zero server-side installation.</p>
 */
@Mod(
        modid = RtsbuildingMod.MODID,
        version = RtsbuildingMod.VERSION,
        acceptableRemoteVersions = "*"
)
public final class RtsbuildingMod {
    public static final String MODID = "rtsbuilding";
    public static final String VERSION = "0.0.1";
    public static final Logger LOGGER = LogManager.getLogger(MODID);

    @Mod.Instance(MODID)
    public static RtsbuildingMod INSTANCE;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        Config.initialize(event.getModConfigurationDirectory(), true);
        if (event.getSide().isClient()) {
            initializeClientSide();
        }
    }

    /** Silently ignores legacy server-side rtsbuilding:* item/block IDs when upgrading existing singleplayer worlds to pure-client mode. */
    @Mod.EventHandler
    public void onMissingMappings(FMLMissingMappingsEvent event) {
        for (FMLMissingMappingsEvent.MissingMapping m : event.get()) {
            if (m != null && m.name != null && m.name.startsWith(MODID + ":")) {
                m.ignore();
            }
        }
    }

    private static void initializeClientSide() {
        try {
            Class<?> bootstrap = Class.forName(
                    "com.rtsbuilding.rtsbuilding.client.bootstrap.RtsClientBootstrap");
            bootstrap.getMethod("registerClient").invoke(null);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("注册 RTSBuilding 客户端生命周期失败", failure);
        }
    }
}
