package com.gtnhrts.ui.glass;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.Consumer;

/**
 * GTNH 2.9.0 / Angelica 2.2+ runtime bridge (100% pure reflection, zero hard dependency).
 *
 * <p>Verbatim port of MuoniumPlayer v2.7.1-gtnh.3's {@code ClientHooks.installAngelicaPostHudHook()}
 * and {@code AngelicaBackendBridge.isSdlGpu()}:
 * <ul>
 *   <li>Detects Angelica 2.2+ {@code SDL_GPU} (Vulkan/D3D12/Metal) vs OpenGL backend so GLSL shader
 *       calls are never invoked when the GL driver function table is null under SDL_GPU;</li>
 *   <li>Hooks {@code ClientEventType.POST_RENDER_HUD} when Angelica {@code HUDCaching} is active
 *       so the Dynamic Island renders at full smoothness after HUD composite instead of being
 *       trapped in the 20 FPS offscreen HUD cache FBO.</li>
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

    /** Installs Angelica 2.x {@code ClientEventType.POST_RENDER_HUD} listener if present and kicks off CPU UI pre-warming. */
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
