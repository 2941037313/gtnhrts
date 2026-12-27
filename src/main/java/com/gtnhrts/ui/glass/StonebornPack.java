package com.gtnhrts.ui.glass;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

/** 仅在客户端渲染线程解析当前的资源优先级。原版图集直接复用游戏已有的纹理。 */
final class StonebornPack {
    private StonebornPack() {}

    /** STONEBORN 1.7.10 V2.1.1 的 UV 依赖这四张原图。高优先级包覆盖其中任意一张时整体回退。 */
    enum Sheet {
        WIDGETS("widgets", 6326, "f86bc548fdd5f7e897bffaa8f903390c70dbef7c5e95c89cfd7174de86d155c2"),
        DEMO("demo_background", 1316, "9154b127924e38485e74077f5c09f0f0056d22a072f4371fd18274f3c56e73b7"),
        INVENTORY("container/inventory", 10005, "dea42d5432ad965965a7b72810967fa398dd734bdc2f9d1627cab8cdde296cc1"),
        BEACON("container/beacon", 6209, "b6f3341153e9af21f8d892feb39353c909166dfcf06ef04e4274d36d017ac064");

        final String path;
        final int bytes;
        private final String digest;

        Sheet(String name, int bytes, String digest) {
            this.path = "textures/gui/" + name + ".png";
            this.bytes = bytes;
            this.digest = digest;
        }

        boolean matches(InputStream stream) throws IOException {
            byte[] raw = stream.readNBytes(bytes + 1);
            if (raw.length != bytes) return false;
            try {
                return digest.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw)));
            } catch (NoSuchAlgorithmException ignored) {
                return false;
            }
        }
    }

    private static final AtomicReference<int[]> PREPARED = new AtomicReference<>();
    private static IResourceManager observed;
    private static ITextureObject[] sheets;
    private static ITextureObject local;
    private static boolean resolved;

    static void prewarm() {
        if (PREPARED.get() == null) PREPARED.compareAndSet(null, SkinSprite.fallbackAtlas());
    }

    static boolean pending() { return PREPARED.get() != null; }

    static void clearPending() { PREPARED.set(null); }

    static boolean external() {
        if (!resolved) resolve();
        return sheets != null;
    }

    static int texture(SkinSprite sprite) {
        if (external()) return sheets[sprite.sheet.ordinal()].getGlTextureId();
        return local.getGlTextureId();
    }

    static void warmOnRenderThread() {
        external();
        PREPARED.set(null);
    }

    static boolean isCandidate(String name, String description) {
        return name != null && name.toLowerCase(Locale.ROOT).contains("stoneborn") && description != null
                && description.contains("Tolkien-inspired Dwarven-Fantasy UI overhaul");
    }

    private static void invalidate(IResourceManager manager) {
        // 注册时也会立即收到一次回调，保留本次首次上传尚未使用的预热像素。
        if (manager != observed || !resolved) return;
        // TextureManager 正在遍历已加载的纹理，留到下一个绘制点再读取新的资源栈。
        resolved = false;
        sheets = null;
        local = null;
        PREPARED.set(null);
    }

    private static void resolve() {
        Minecraft client = Minecraft.getMinecraft();
        if (client == null || client.getTextureManager() == null || client.getResourceManager() == null) return;
        IResourceManager resources = client.getResourceManager();
        if (observed != resources && resources instanceof IReloadableResourceManager reloadable) {
            observed = resources;
            reloadable.registerReloadListener(StonebornPack::invalidate);
        }
        try {
            if (client.getResourcePackRepository().getRepositoryEntries().stream()
                    .anyMatch(e -> isCandidate(e.getResourcePackName(), e.getTexturePackDescription()))) {
                sheets = resolveSheets(client, resources);
            }
        } catch (IOException | RuntimeException ignored) {
            // 文件损坏、卸载和第三方资源管理器异常均使用本地绘制的铁板。
            sheets = null;
        }
        if (sheets == null) {
            var manager = client.getTextureManager();
            var path = new ResourceLocation("gtnhrts", "dynamic/iron_plate");
            local = manager.getTexture(path);
            if (!(local instanceof IronPlate)) {
                local = new IronPlate();
                manager.loadTexture(path, local);
            }
        }
        PREPARED.set(null);
        resolved = true;
    }

    private static ITextureObject[] resolveSheets(Minecraft client, IResourceManager resources) throws IOException {
        Sheet[] all = Sheet.values();
        ResourceLocation[] paths = new ResourceLocation[all.length];
        for (Sheet sheet : all) {
            var path = new ResourceLocation("minecraft", sheet.path);
            try (var stream = resources.getResource(path).getInputStream()) {
                if (!sheet.matches(stream)) return null;
            }
            paths[sheet.ordinal()] = path;
        }
        var manager = client.getTextureManager();
        ITextureObject[] result = new ITextureObject[paths.length];
        for (int i = 0; i < paths.length; i++) {
            ResourceLocation path = paths[i];
            if (manager.getTexture(path) == null && !manager.loadTexture(path, new SimpleTexture(path))) return null;
            result[i] = manager.getTexture(path);
            if (result[i] == null || result[i] == TextureUtil.missingTexture) return null;
        }
        return result;
    }

    private static final class IronPlate extends AbstractTexture {
        @Override public void loadTexture(IResourceManager resources) {
            int[] pixels = PREPARED.getAndSet(null);
            if (pixels == null) pixels = SkinSprite.fallbackAtlas();
            deleteGlTexture();
            int n = SkinSprite.ATLAS_SIZE;
            glTextureId = LiquidGlassRenderer.allocateClampTexture(n, n, GL11.GL_NEAREST);
            LiquidGlassRenderer.uploadSubImagePixels(glTextureId, 0, 0, n, n, pixels);
        }
    }
}
