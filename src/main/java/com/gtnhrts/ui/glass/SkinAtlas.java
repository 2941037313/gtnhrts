package com.gtnhrts.ui.glass;

import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.ui.theme.RtsTheme.Palette;
import com.gtnhrts.ui.theme.RtsTheme.UiStyle;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

import java.io.IOException;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/** 每种风格一张最近邻采样的控件图集，由游戏的纹理管理器负责重载及释放。 */
final class SkinAtlas extends AbstractTexture {
    private static final Map<UiStyle, ResourceLocation> PATHS = new EnumMap<>(UiStyle.class);
    static {
        for (var theme : RtsTheme.all()) {
            PATHS.put(theme.style, new ResourceLocation("gtnhrts", "dynamic/widgets/" + theme.id));
        }
    }

    private record Prepared(UiStyle style, Map<ResourceLocation, CozyTextures.Pixels> images) {}
    private static final AtomicReference<Prepared> PENDING = new AtomicReference<>();

    private final UiStyle style;
    private Map<SkinSprite, SkinSprite.Surface> surfaces;
    private Palette uploaded;

    private SkinAtlas(UiStyle style) {
        this.style = style;
    }

    /** 后台只预解码当前风格实际会用到的本地原图，不能在这里读取游戏资源栈或调用 GL。 */
    static int prewarm() {
        UiStyle style = RtsTheme.style();
        Map<ResourceLocation, CozyTextures.Pixels> images = new HashMap<>();
        if (style == UiStyle.COZY) {
            for (var sprite : SkinSprite.values()) {
                if (sprite.cozy == null) continue;
                var path = sprite.cozy.resource;
                if (images.containsKey(path)) continue;
                try (var in = SkinAtlas.class.getResourceAsStream("/assets/gtnhrts/" + path.getResourcePath())) {
                    if (in != null) images.put(path, CozyTextures.Pixels.read(in.readAllBytes(), null));
                } catch (IOException ignored) {
                    // 资源包可以在渲染时提供这张图片。
                }
            }
        }
        PENDING.set(new Prepared(style, images));
        return Math.max(1, images.size());
    }

    static boolean pending() { return PENDING.get() != null; }

    static int uploadPending() {
        var prepared = PENDING.get();
        if (prepared == null) return 0;
        boolean same = prepared.style == RtsTheme.style();
        if (same) active();
        PENDING.compareAndSet(prepared, null);
        return same ? 1 : 0;
    }

    static SkinAtlas active() {
        var style = RtsTheme.style();
        var manager = Minecraft.getMinecraft().getTextureManager();
        var path = PATHS.get(style);
        var previous = manager.getTexture(path);
        SkinAtlas atlas;
        if (previous instanceof SkinAtlas existing) {
            atlas = existing;
        } else {
            atlas = new SkinAtlas(style);
            manager.loadTexture(path, atlas);
        }
        var p = CommanderSkin.palette();
        if (p != atlas.uploaded) {
            int side = SkinSprite.ATLAS_SIZE;
            if (atlas.uploaded == null)
                atlas.glTextureId = LiquidGlassRenderer.allocateClampTexture(side, side, GL11.GL_NEAREST);
            LiquidGlassRenderer.uploadSubImagePixels(atlas.glTextureId, 0, 0, side, side,
                    SkinSprite.atlas(style, p, atlas.surfaces));
            atlas.uploaded = p;
        }
        return atlas;
    }

    boolean external() {
        return style == UiStyle.STONEBORN && !surfaces.isEmpty();
    }

    @Override public void loadTexture(IResourceManager resources) {
        if (surfaces != null) {
            deleteGlTexture();
            uploaded = null;
            CommanderSkin.invalidateResources();
        }
        var warm = PENDING.getAndSet(null);
        surfaces = switch (style) {
            case CLASSIC, CLEAR -> Map.of();
            case STONEBORN -> StonebornPack.materials(resources);
            case COZY -> cozyMaterials(resources, warm == null ? Map.of() : warm.images);
        };
    }

    private static Map<SkinSprite, SkinSprite.Surface> cozyMaterials(
            IResourceManager resources, Map<ResourceLocation, CozyTextures.Pixels> warm) {
        Map<ResourceLocation, CozyTextures.Pixels> images = new HashMap<>();
        for (var sprite : SkinSprite.values()) {
            if (sprite.cozy == null) continue;
            var path = sprite.cozy.resource;
            if (images.containsKey(path)) continue;
            try (var in = resources.getResource(path).getInputStream()) {
                images.put(path, CozyTextures.Pixels.read(in.readAllBytes(), warm.get(path)));
            } catch (IOException | RuntimeException ignored) {
                // 缺图或尺寸不匹配时，该控件仍有本主题的完整底色和压边。
            }
        }
        return CozyTextures.materials(images);
    }
}
