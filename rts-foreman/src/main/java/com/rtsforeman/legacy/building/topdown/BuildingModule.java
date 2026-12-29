package com.rtsforeman.legacy.building.topdown;

import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLMissingMappingsEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * 内置在 {@code gtnhrts} 中的纯客户端 RTSBuilding UI 与镜头模块。
 *
 * <p>严格保持 {@code clientSideOnly = true}：注册零方块、零物品、零实体、
 * 零服务端指令以及零自定义 Forge 网络通道，使玩家无需安装任何服务端模组
 * 即可直接加入任意原版或含模组的 GTNH 2.9.0 多人服务器。</p>
 */
@Mod(
        modid = BuildingModule.MODID,
        version = BuildingModule.VERSION,
        acceptableRemoteVersions = "*"
)
public final class BuildingModule {
    public static final String MODID = "rtsbuilding";
    public static final String VERSION = "0.0.1";
    public static final Logger LOGGER = LogManager.getLogger(MODID);

    @Mod.Instance(MODID)
    public static BuildingModule INSTANCE;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        Config.initialize(event.getModConfigurationDirectory(), true);
        if (event.getSide().isClient()) {
            initializeClientSide(event);
        }
    }

    /** 将旧单人存档升级至纯客户端模式时，静默忽略遗留的服务端 rtsbuilding:* 物品/方块 ID。 */
    @Mod.EventHandler
    public void onMissingMappings(FMLMissingMappingsEvent event) {
        for (FMLMissingMappingsEvent.MissingMapping m : event.get()) {
            if (m != null && m.name != null && m.name.startsWith(MODID + ":")) {
                m.ignore();
            }
        }
    }

    private static void initializeClientSide(FMLPreInitializationEvent event) {
        try {
            Class<?> bootstrap = Class.forName(
                    "com.rtsforeman.legacy.building.topdown.client.bootstrap.RtsClientBootstrap");
            bootstrap.getMethod("registerClient", FMLPreInitializationEvent.class).invoke(null, event);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("注册俯视建造客户端事件失败", failure);
        }
    }
}
