package com.gtnhrts.ui.glass;

import net.minecraft.util.ResourceLocation;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;

/**
 * CozyUI+ v1.11 的取样范围，尺寸与边宽均为原图像素。
 * 同一物品栏贴图包含多个部件，只用各自的 UV 区域，不复制或重绘图片。
 */
enum CozyTextures {
    WINDOW("panel_default", 600, 264, 48, 48),
    HIGHLIGHT("button_highlight", 80, 80, 28, 32),
    TAB("tab_unselected", 96, 96, 4, 8, 88, 78, 28, 32, 4),
    TAB_ACTIVE("tab_selected", 96, 96, 4, 0, 88, 86, 28, 32, 4),
    SLOT("inventory", 1024, 1024, 608, 104, 80, 76, 24, 24, 24),
    BUTTON("button", 800, 80, 32, 32),
    DISABLED("button_disabled", 800, 80, 32, 32),
    INPUT("text_field", 800, 80, 32, 32),
    SCROLL_TRACK("scroller_background", 24, 128, 8, 8),
    SCROLL_THUMB("scroller", 24, 128, 8, 8);

    final ResourceLocation resource;
    final int imageWidth, imageHeight;
    final int x, y, width, height, side, top, bottom;

    CozyTextures(String name, int w, int h, int side, int cap) {
        this(name, w, h, 0, 0, w, h, side, cap, cap);
    }

    CozyTextures(String name, int imageWidth, int imageHeight, int x, int y, int width, int height,
                 int side, int top, int bottom) {
        resource = new ResourceLocation("gtnhrts", "textures/cozy/skin/" + name + ".png");
        this.imageWidth = imageWidth;
        this.imageHeight = imageHeight;
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.side = side;
        this.top = top;
        this.bottom = bottom;
    }

    /** CPU 端预解码结果只保留到上传。比较实际资源内容，避免预热覆盖玩家的资源包或热重载。 */
    record Pixels(byte[] png, int width, int height, int[] argb) {
        static Pixels read(byte[] png, Pixels prepared) throws IOException {
            if (prepared != null && Arrays.equals(png, prepared.png)) return prepared;
            var image = ImageIO.read(new ByteArrayInputStream(png));
            if (image == null) throw new IOException("Invalid CozyUI texture");
            int w = image.getWidth(), h = image.getHeight();
            return new Pixels(png, w, h, image.getRGB(0, 0, w, h, null, 0, w));
        }
    }

    /** 同一张原图可以给多个控件提供材质。按需解码，保留同一组方形压边。 */
    static Map<SkinSprite, SkinSprite.Surface> materials(Map<ResourceLocation, Pixels> images) {
        var result = new EnumMap<SkinSprite, SkinSprite.Surface>(SkinSprite.class);
        for (var sprite : SkinSprite.values()) {
            CozyTextures tile = sprite.cozy;
            if (tile == null) continue;
            var data = images.get(tile.resource);
            if (data == null || data.width != tile.imageWidth || data.height != tile.imageHeight) continue;
            float weight = switch (sprite) {
                case FIELD -> .25f;
                case TRACK, SLOT, ACCENT, PLATE -> .46f;
                case TAB, TAB_ACTIVE -> .58f;
                default -> .85f;
            };
            result.put(sprite, SkinSprite.Surface.from(data.argb, data.width,
                    tile.x + tile.side, tile.y + tile.top, tile.width - tile.side * 2,
                    tile.height - tile.top - tile.bottom, weight));
        }
        return result;
    }
}
