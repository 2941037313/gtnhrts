package com.rtsforeman.legacy.building.topdown.client.bootstrap;

import com.rtsforeman.legacy.building.topdown.client.compat.RtsClientOnboardingReminder;
import com.rtsforeman.legacy.building.topdown.client.camera.RtsCameraEntityRenderer;
import com.rtsforeman.legacy.building.topdown.client.pathfinding.RtsMovementModeRegistry;
import com.rtsforeman.legacy.building.topdown.common.entity.RtsCameraEntity;
import com.rtsforeman.legacy.client.lifecycle.ClientEventRegistrar;
import cpw.mods.fml.client.IModGuiFactory;
import cpw.mods.fml.client.registry.RenderingRegistry;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

import java.util.Collections;
import java.util.Set;

/** 1.7.10 客户端引导与模组列表配置界面工厂。 */
@SideOnly(Side.CLIENT)
public final class RtsClientBootstrap implements IModGuiFactory {
    private static final String CONFIG_SCREEN =
            "com.rtsforeman.legacy.building.topdown.client.screen.standalone.RtsModConfigScreen";

    private static boolean registered;

    public static synchronized void registerClient(FMLPreInitializationEvent event) {
        if (registered) return;
        RtsClientOnboardingReminder.registerClientCommand();
        ClientKeyMappings.register();
        RenderingRegistry.registerEntityRenderingHandler(RtsCameraEntity.class,
                new RtsCameraEntityRenderer(net.minecraft.client.renderer.entity.RenderManager.instance));

        // 只读 Forge 已经扫描出的建造客户端监听器。先挂接事件，再通知移动模式注册。
        ClientEventRegistrar events = new ClientEventRegistrar(ClientEventRegistrar.Scope.BUILDING);
        events.discover(event.getAsmData(), event.getSourceFile());
        events.registerAll();
        RtsMovementModeRegistry.init();
        RtsMovementModeRegistry.fireRegistrationEvent();
        registered = true;
    }

    @Override
    public void initialize(Minecraft minecraftInstance) {
        // BuildingModule.preInit 已经完成初始化，打开配置界面时无需重复注册。
    }

    @Override
    public Class<? extends GuiScreen> mainConfigGuiClass() {
        try {
            return Class.forName(CONFIG_SCREEN).asSubclass(GuiScreen.class);
        } catch (ReflectiveOperationException | ClassCastException failure) {
            throw new IllegalStateException("无法加载 RTSBuilding 1.7.10 配置界面", failure);
        }
    }

    @Override
    public Set<RuntimeOptionCategoryElement> runtimeGuiCategories() {
        return Collections.emptySet();
    }

    @Override
    public RuntimeOptionGuiHandler getHandlerFor(RuntimeOptionCategoryElement element) {
        return null;
    }
}
