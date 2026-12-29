package com.gtnhrts;

import com.gtnhrts.ai.AiAgentController;
import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.client.lifecycle.ClientEventRegistrar;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.features.mining.MiningConfig;
import com.gtnhrts.ui.glass.AngelicaHudHook;
import com.gtnhrts.ui.hud.RtsHudOverlay;
import com.gtnhrts.world.StorageAccessConfig;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;

import java.lang.reflect.InvocationTargetException;

/**
 * 客户端的启动入口。Forge 加载模组时，GtnhRtsMod 通过 proxy 依次调用下面三个方法。
 * extends 表示这个类继承 CommonProxy。@Override 表示这里重新实现了父类里的同名方法。
 *
 * 想跟着一次自动合成读代码，可以先看 RtsKeyHandler.onKeyInput 怎么响应按键，
 * 再看 TaskManager.onClientTick 怎么在游戏运行时一步步推进任务。
 */
public class ClientProxy extends CommonProxy {
    private final ClientEventRegistrar events = new ClientEventRegistrar(ClientEventRegistrar.Scope.COMMANDER);

    // 第一阶段，读取配置。event 是 Forge 传进来的启动事件，可以从中拿到当前实例的配置目录。
    @Override
    public void preInit(FMLPreInitializationEvent event) {
        // super 指父类。先调用 CommonProxy 的同名方法，目前父类里的方法体是空的。
        super.preInit(event);
        // 两套配置共用一个目录，分别管理 RTS 功能和矿脉模拟。
        RtsConfig.load(event.getModConfigurationDirectory());
        StorageAccessConfig.get().initializeWorkRange();
        com.gtnhrts.production.recipe.ProductionQueue.get().setRequirePatterns(RtsConfig.requirePatterns);
        MiningConfig.load(event.getModConfigurationDirectory());

        // Forge 启动时已经扫描过注解。只从本模组的记录中找带 @SubscribeEvent 的方法。
        events.discover(event.getAsmData(), event.getSourceFile());
    }

    // 第二阶段，告诉游戏在按键、逻辑更新和绘制画面时，分别要通知哪些对象。
    @Override
    public void init(FMLInitializationEvent event) {
        super.init(event);
        com.gtnhrts.ui.glass.UiScaleFrame.setPreferredScale(
                com.gtnhrts.building.topdown.common.persist.RtsClientUiStateStore.load().camera.rtsGuiScale);
        GtnhRtsMod.LOG.info("GTNH RTS 正在加载中");

        // 先绑定独立交互底座的宿主回调，再注册按键和事件监听器。
        com.gtnhrts.interaction.InteractionHost.bind(com.gtnhrts.production.execution.CommanderInteractionHost.INSTANCE);
        // 先让游戏的按键设置显示 RTS 快捷键，再注册监听器处理按键、Tick、绘制等事件。
        RtsKeyHandler.registerKeyBindings();
        // 新增监听方法只需写 @SubscribeEvent。注册器根据方法参数选择 FML 或 Forge 总线。
        events.registerAll();

        // 兼容 Angelica。这里把绘制操作包装成 Runnable 交给它，等 HUD 绘制结束时再调用 run()。
        AngelicaHudHook.installPostHudHook(new Runnable() {
            @Override
            public void run() {
                RtsHudOverlay.onAngelicaPostRenderHud();
            }
        });

        // 开发客户端优先运行界面性能测试，正式包不含这些入口。
        invokeOptional("com.gtnhrts.dev.DevWorldDifficulty", "register");
        if (!invokeOptional("com.gtnhrts.dev.UiPerfBenchmarkHarness", "initIfEnabled")) {
            invokeOptional("com.gtnhrts.dev.RtsDevE2EHarness", "initIfEnabled");
        }
        invokeOptional("com.gtnhrts.dev.RtsCommanderBridge", "initIfEnabled");
    }

    /** 只有入口明确返回 true 才算启用。缺少开发类或可选依赖时跳过，开发代码自身的错误仍需暴露。 */
    static boolean invokeOptional(String className, String methodName) {
        try {
            return Boolean.TRUE.equals(Class.forName(className).getMethod(methodName).invoke(null));
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof LinkageError) return false;
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException(className + "." + methodName, cause);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(className + "." + methodName, failure);
        }
    }

    // 第三阶段，在各模组完成 init 后连接外部功能。
    @Override
    public void postInit(FMLPostInitializationEvent event) {
        // 把 RTS 的配方操作接入 NEI 界面。
        NeiBridge.init();
        // 监听配方重载，让后续规划能用上修改后的配方。
        ClientWarmupManager.get().registerRecipeReloadListener();
        // 配置允许时才启动本地接口，供外部程序与指挥官交互。
        AiAgentController.get().startLocalServerIfEnabled();
        GtnhRtsMod.LOG.info("GTNH RTS Commander client ready.");
    }
}
