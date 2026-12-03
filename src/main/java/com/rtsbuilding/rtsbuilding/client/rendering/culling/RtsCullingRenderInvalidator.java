package com.rtsbuilding.rtsbuilding.client.rendering.culling;

import com.rtsbuilding.rtsbuilding.platform.math.BlockPos;
import net.minecraft.client.Minecraft;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * 让隐藏区域对应的区块网格立即失效并重新编译。
 *
 * <p>优先直连 GTNH 2.9.0 的 Angelica / Celeritas ({@code CeleritasWorldRenderer.getInstanceOrNull()}
 * 的 {@code scheduleRebuildForBlockArea(..., true)}，{@code important = true} 保证下一帧立即可见)，
 * 同时兼容 Sodium / Embeddium，并兜底调用原版 {@code RenderGlobal.markBlockRangeForRenderUpdate}。</p>
 */
public final class RtsCullingRenderInvalidator {
    private static final RendererMethods ANGELICA_CELERITAS = RendererMethods.find(
            "com.gtnewhorizons.angelica.rendering.celeritas.CeleritasWorldRenderer",
            "getInstanceOrNull",
            true);
    private static final RendererMethods SODIUM = RendererMethods.find(
            "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer",
            "instanceNullable",
            true);
    private static final RendererMethods EMBEDDIUM = RendererMethods.find(
            "org.embeddedt.embeddium.impl.render.EmbeddiumWorldRenderer",
            "instanceNullable",
            true);

    private RtsCullingRenderInvalidator() {
    }

    public static void markBlocksDirty(BlockPos min, BlockPos max) {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft == null || minecraft.renderGlobal == null || min == null || max == null) {
            return;
        }

        // Expand by +/-1 so boundary blocks adjacent to the culling box also remesh with exposed faces!
        int minX = Math.min(min.getX(), max.getX()) - 1;
        int minY = Math.max(0, Math.min(min.getY(), max.getY()) - 1);
        int minZ = Math.min(min.getZ(), max.getZ()) - 1;
        int maxX = Math.max(min.getX(), max.getX()) + 1;
        int maxY = Math.min(255, Math.max(min.getY(), max.getY()) + 1);
        int maxZ = Math.max(min.getZ(), max.getZ()) + 1;

        if (ANGELICA_CELERITAS.schedule(minX, minY, minZ, maxX, maxY, maxZ)
                || SODIUM.schedule(minX, minY, minZ, maxX, maxY, maxZ)
                || EMBEDDIUM.schedule(minX, minY, minZ, maxX, maxY, maxZ)) {
            return;
        }
        minecraft.renderGlobal.markBlockRangeForRenderUpdate(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static final class RendererMethods {
        private final Method instanceGetter;
        private final Method scheduleRebuild;
        private final boolean important;

        private RendererMethods(Method instanceGetter, Method scheduleRebuild, boolean important) {
            this.instanceGetter = instanceGetter;
            this.scheduleRebuild = scheduleRebuild;
            this.important = important;
        }

        private static RendererMethods find(String className, String getterName, boolean important) {
            try {
                Class<?> renderer = Class.forName(
                        className,
                        false,
                        RtsCullingRenderInvalidator.class.getClassLoader());
                return new RendererMethods(
                        renderer.getMethod(getterName),
                        renderer.getMethod("scheduleRebuildForBlockArea",
                                int.class, int.class, int.class, int.class, int.class, int.class, boolean.class),
                        important);
            } catch (ClassNotFoundException | NoSuchMethodException ignored) {
                return new RendererMethods(null, null, important);
            }
        }

        private boolean schedule(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            if (instanceGetter == null || scheduleRebuild == null) {
                return false;
            }
            try {
                Object renderer = instanceGetter.invoke(null);
                if (renderer == null) {
                    return false;
                }
                scheduleRebuild.invoke(renderer, minX, minY, minZ, maxX, maxY, maxZ, important);
                return true;
            } catch (IllegalAccessException | InvocationTargetException ignored) {
                return false;
            }
        }
    }
}
