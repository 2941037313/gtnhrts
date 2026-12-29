package com.rtsforeman.legacy.ui.glass;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.Consumer;

/**
 * GTNH 2.9.0 / Angelica 2.2+ 运行时桥接层（100% 纯反射实现，零硬依赖）。
 *
 * <p>完整移植自 MuoniumPlayer v2.7.1-gtnh.3 的 {@code ClientHooks.installAngelicaPostHudHook()}
 * 与 {@code AngelicaBackendBridge.isSdlGpu()}：
 * <ul>
 *   <li>识别 Angelica 2.2+ 的 {@code SDL_GPU}（Vulkan/D3D12/Metal）与 OpenGL 后端，确保在 SDL_GPU 下
 *       GL 驱动函数表为空时绝不调用 GLSL 着色器接口；</li>
 *   <li>在 Angelica 启用 {@code HUDCaching} 时挂载 {@code ClientEventType.POST_RENDER_HUD}，
 *       使灵动岛在 HUD 合成之后以完整帧率流畅渲染，避免被困在 20 FPS 的离屏 HUD 缓存 FBO 中。</li>
 * </ul></p>
 */
public final class AngelicaHudHook {

    private static volatile boolean backendProbed;
    private static volatile boolean sdlGpuActive;
    private static volatile String backendName = "OpenGL";

    private static volatile boolean postHudHooked;
    private static volatile Field hudCacheOverrideField;
    private static Runnable postHudCallback;

    private AngelicaHudHook() {}

    public static boolean isSdlGpu() {
        if (backendProbed) {
            return sdlGpuActive;
        }
        synchronized (AngelicaHudHook.class) {
            if (backendProbed) {
                return sdlGpuActive;
            }
            boolean detected = false;
            String name = "OpenGL";
            try {
                Class<?> bm = Class.forName("com.gtnewhorizons.angelica.glsm.backend.BackendManager");
                Field f = bm.getField("RENDER_BACKEND");
                Object rb = f.get(null);
                if (rb == null) {
                    return false;
                }
                try {
                    Object res = rb.getClass().getMethod("isSDLGPU").invoke(rb);
                    detected = Boolean.TRUE.equals(res);
                } catch (NoSuchMethodException ignored) {
                    detected = rb.getClass().getName().contains("SDLGPU");
                }
                try {
                    Object n = rb.getClass().getMethod("getName").invoke(rb);
                    if (n != null) {
                        name = n.toString();
                    }
                } catch (Throwable ignored) {
                }
            } catch (Throwable ignored) {
                detected = false;
            }
            sdlGpuActive = detected;
            backendName = name;
            backendProbed = true;
            return sdlGpuActive;
        }
    }

    public static String getBackendName() {
        isSdlGpu();
        return backendName;
    }

    public static boolean isHudCacheOverrideActive() {
        if (!postHudHooked || hudCacheOverrideField == null) {
            return false;
        }
        try {
            return hudCacheOverrideField.getBoolean(null);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isPostHudHooked() {
        return postHudHooked;
    }

    /** 若存在 Angelica 2.x 的 {@code ClientEventType.POST_RENDER_HUD} 则安装监听器，并启动后台 CPU UI 预热。 */
    public static void installPostHudHook(Runnable callback) {
        postHudCallback = callback;
        UiPrewarmer.startBackgroundPrewarm();
        if (postHudHooked) return;
        try {
            Class<?> hudCachingClass = Class.forName("com.gtnewhorizons.angelica.hudcaching.HUDCaching");
            Field overrideField = hudCachingClass.getField("renderingCacheOverride");

            Class<?> clientEventClass = Class.forName("com.gtnewhorizons.angelica.event.ClientEvent");
            Class<?> eventTypeClass = Class.forName("com.gtnewhorizons.angelica.event.ClientEventType");
            Object bus = clientEventClass.getField("BUS").get(null);
            Field eventField = clientEventClass.getField("event");
            Object postRenderHud = eventTypeClass.getField("POST_RENDER_HUD").get(null);

            Class<?> eventBusInterface = Class.forName(
                    "com.gtnewhorizons.angelica.shadow.net.minecraftforge.eventbus.api.bus.EventBus");
            Method addListener = eventBusInterface.getMethod("addListener", Consumer.class);
            Consumer<Object> listener = new Consumer<Object>() {
                @Override
                public void accept(Object evt) {
                    try {
                        if (eventField.get(evt) == postRenderHud && postHudCallback != null) {
                            postHudCallback.run();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            };
            addListener.invoke(bus, listener);
            hudCacheOverrideField = overrideField;
            postHudHooked = true;
        } catch (Throwable ignored) {
            hudCacheOverrideField = null;
            postHudHooked = false;
        }
    }
}
