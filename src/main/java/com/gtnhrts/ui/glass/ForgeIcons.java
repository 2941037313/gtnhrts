package com.gtnhrts.ui.glass;

import com.gtnhrts.ui.glass.RtsBadges.Badge;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon;
import com.gtnhrts.ui.kit.theme.ForgePalette;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;

/** STONEBORN 的功能图标始终使用铜金像素画。物品、流体和机器本身仍由游戏渲染。 */
final class ForgeIcons {
    static final int SIDE = 256;
    private static volatile Atlas atlas;
    private static int texture;

    private ForgeIcons() {}

    record Tile(int x, int y, int width, int height) {
        double u0() { return x / (double) SIDE; }
        double v0() { return y / (double) SIDE; }
        double u1() { return (x + width) / (double) SIDE; }
        double v1() { return (y + height) / (double) SIDE; }

        int fitted(int room) {
            return room / width * width;
        }
    }

    static Icon action(PixelIcon icon) {
        return switch (icon) {
            case NEI_ORDER -> Icon.QUEUE_ADD;
            case NEI_SELECT -> Icon.CHECK;
            default -> icon.fallback;
        };
    }

    private static PixelIcon local(Icon icon) {
        return switch (icon) {
            case HOME -> PixelIcon.NAV_HOME;
            case CRAFTING -> PixelIcon.NAV_CRAFTING;
            case STORAGE -> PixelIcon.NAV_STORAGE;
            case LINES -> PixelIcon.NAV_LINES;
            case TINKERS -> PixelIcon.NEI_ORDER;
            case DOCK -> PixelIcon.CTRL_NEI_DOCK;
            case ISLAND -> PixelIcon.CTRL_ISLAND;
            case SUN -> PixelIcon.CTRL_THEME_LIGHT;
            case MOON -> PixelIcon.CTRL_THEME_DARK;
            case SETTINGS -> PixelIcon.CTRL_SETTINGS;
            case BACK -> PixelIcon.HDR_BACK;
            case CHEVRON_RIGHT -> PixelIcon.HDR_FORWARD;
            case SEARCH -> PixelIcon.HDR_SEARCH;
            case PLAY -> PixelIcon.ACT_PLAY;
            case PAUSE -> PixelIcon.ACT_PAUSE;
            case STOP -> PixelIcon.ACT_STOP;
            case REFRESH -> PixelIcon.ACT_RESUME;
            case BOLT -> PixelIcon.ACT_AUTOBUILD;
            case LIST -> PixelIcon.ACT_QUEUE;
            case ISLAND_DOT -> PixelIcon.STATUS_CORE;
            default -> null;
        };
    }

    /** 游戏内只读取资源管理器，测试时也能从类路径检查项目自身的图片。 */
    private static BufferedImage image(String file) {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.getResourceManager() != null) {
                var id = new ResourceLocation("gtnhrts", file);
                try (var input = mc.getResourceManager().getResource(id).getInputStream()) {
                    return ImageIO.read(input);
                }
            }
        } catch (IOException | LinkageError | RuntimeException skipped) {
            // 资源包可能正在重载。
        }
        try (InputStream input = ForgeIcons.class.getResourceAsStream("/assets/gtnhrts/" + file)) {
            return input == null ? null : ImageIO.read(input);
        } catch (IOException | RuntimeException skipped) {
            return null;
        }
    }

    /** 项目既有像素画按明暗映射到统一金属色阶。 */
    private static int metal(int color) {
        int red = color >> 16 & 255, green = color >> 8 & 255, blue = color & 255;
        int light = (red * 3 + green * 6 + blue) / 10;
        if (light < 48) return ForgePalette.SHADOW;
        if (red > green * 2 && red > blue * 2) return light < 115 ? ForgePalette.RED_FILL : ForgePalette.RED;
        if (light < 84) return ForgePalette.BRONZE;
        if (light < 116) return ForgePalette.BRASS;
        if (light < 170) return ForgePalette.GOLD;
        if (light < 206) return ForgePalette.GOLD_HOVER;
        return ForgePalette.TEXT;
    }

    /** 所有图标共用一张纹理，每图留一像素透明间隔，避免旋转采样到相邻图案。 */
    static final class Atlas {
        final int[] argb = new int[SIDE * SIDE];
        private final Tile[] regular = new Tile[Icon.values().length];
        private final Tile[] compact = new Tile[regular.length];
        private final Tile[] detailed = new Tile[regular.length];
        private final Tile[] badges = new Tile[Badge.values().length];
        private int x = 1, y = 1, rowHeight;

        Atlas() {
            // 大图在前，同行与相邻两行共用一格透明间隔。
            for (var badge : Badge.values()) {
                var art = pixelArt(RtsBadges.TEXTURE_ROOT + badge.fileName + ".png",
                        badge.nativeWidth, badge.nativeHeight);
                if (art != null && badge != Badge.SETTINGS_HEADER && art.width == 32 && art.height == 32) {
                    art = toolBounds(art);
                }
                badges[badge.ordinal()] = art;
            }
            for (var icon : Icon.values()) {
                var own = local(icon);
                if (own != null) detailed[icon.ordinal()] = pixelArt(RtsPixelIcons.TEXTURE_ROOT + own.fileName + ".png", 16, 16);
                else {
                    String mask = ForgeGlyphs.large(icon);
                    if (mask != null) detailed[icon.ordinal()] = add(16, 16, ForgeGlyphs.pixels(mask, 16));
                }
            }
            for (var icon : Icon.values()) {
                regular[icon.ordinal()] = add(12, 12, ForgeGlyphs.pixels(ForgeGlyphs.regular(icon), 12));
            }
            for (var icon : Icon.values()) {
                String mask = ForgeGlyphs.compact(icon);
                compact[icon.ordinal()] = add(8, 8, ForgeGlyphs.pixels(mask, 8));
            }
        }

        // 工具原图四周有至少三格留白。只调整 UV，保留整圈描边，也允许 60px 的常用栏容纳两倍像素画。
        private Tile toolBounds(Tile art) {
            int pad = 3;
            for (int dy = 0; dy < art.height; dy++) {
                for (int dx = 0; dx < art.width; dx++) {
                    if (argb[(art.y + dy) * SIDE + art.x + dx] == 0) continue;
                    pad = Math.min(pad, Math.min(dx, art.width - 1 - dx));
                    pad = Math.min(pad, Math.min(dy, art.height - 1 - dy));
                }
            }
            return new Tile(art.x + pad, art.y + pad, art.width - 2 * pad, art.height - 2 * pad);
        }

        private Tile pixelArt(String file, int width, int height) {
            var image = image(file);
            if (image == null || image.getWidth() != width || image.getHeight() != height) return null;
            int[] pixels = image.getRGB(0, 0, width, height, null, 0, width);
            int visible = 0;
            for (int i = 0; i < pixels.length; i++) {
                int alpha = pixels[i] >>> 24;
                if (alpha == 0) pixels[i] = 0;
                else if (alpha != 255) return null;
                else {
                    visible++;
                    pixels[i] = metal(pixels[i]);
                }
            }
            return visible == 0 ? null : add(width, height, pixels);
        }

        private Tile add(int w, int h, int[] pixels) {
            if (x + w >= SIDE) {
                x = 1;
                y += rowHeight + 1;
                rowHeight = 0;
            }
            if (y + h >= SIDE) throw new IllegalStateException("Pixel icon atlas overflow");
            var tile = new Tile(x, y, w, h);
            for (int i = 0; i < h; i++) System.arraycopy(pixels, i * w, argb, (y + i) * SIDE + x, w);
            x += w + 1;
            rowHeight = Math.max(rowHeight, h);
            return tile;
        }

        Tile select(Icon icon, int room) {
            int index = icon.ordinal();
            var chosen = regular[index];
            var large = detailed[index];
            var small = compact[index];
            if (large != null && room >= large.width && large.fitted(room) >= chosen.fitted(room)) chosen = large;
            if (room < chosen.width || small.fitted(room) > chosen.fitted(room)) chosen = small;
            return chosen;
        }

        Tile select(Badge badge, int width, int height) {
            var tile = badges[badge.ordinal()];
            if (tile != null && tile.width <= width && tile.height <= height) return tile;
            return select(badge.fallback, Math.min(width, height));
        }

        Tile select(PixelIcon icon, int width, int height) {
            var badge = RtsBadges.fromPixelIcon(icon);
            return badge == null ? select(action(icon), Math.min(width, height)) : select(badge, width, height);
        }
    }

    static Atlas prepared() {
        var current = atlas;
        if (current != null) return current;
        synchronized (ForgeIcons.class) {
            if (atlas == null) atlas = new Atlas();
            return atlas;
        }
    }

    static boolean hasPending() { return atlas != null && texture == 0; }

    static int upload() {
        if (!hasPending()) return 0;
        int id = TextureUtil.glGenTextures();
        try {
            TextureUtil.allocateTexture(id, SIDE, SIDE);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            LiquidGlassRenderer.uploadSubImagePixels(id, 0, 0, SIDE, SIDE, atlas.argb);
            texture = id;
            return 1;
        } catch (RuntimeException | LinkageError error) {
            TextureUtil.deleteTexture(id);
            texture = -1;
            return 0;
        }
    }

    static synchronized void clear() {
        if (texture > 0) TextureUtil.deleteTexture(texture);
        texture = 0;
        atlas = null;
    }

    static double scale() {
        return UiScaleFrame.isActive() ? UiScaleFrame.dpr() : LiquidGlassRenderer.getScaleFactor(Minecraft.getMinecraft());
    }

    static int room(double size, double scale) {
        return Math.max(1, (int) Math.round(size * scale));
    }

    static int fitWidth(Tile tile, int w, int h) {
        int multiples = Math.min(w / tile.width, h / tile.height);
        return multiples == 0 ? Math.min(w, h * tile.width / tile.height) : tile.width * multiples;
    }

    static void draw(Tile tile, double cx, double cy, int w, int h, double scale, int argb, float degrees) {
        if ((argb >>> 24) <= 1) return;
        RtsIcons.ensureReloadListener();
        if (texture == 0) upload();
        if (texture <= 0) return;
        int pw = fitWidth(tile, w, h);
        int ph = pw * tile.height / tile.width;
        double x = (Math.round(cx * scale - pw * .5) + pw * .5) / scale;
        double y = (Math.round(cy * scale - ph * .5) + ph * .5) / scale;
        RtsIcons.drawSprite(texture, x, y, pw / scale, ph / scale, argb | 0x00FFFFFF, degrees,
                tile.u0(), tile.v0(), tile.u1(), tile.v1());
    }

    static void draw(Icon icon, double cx, double cy, double size, int argb, float degrees) {
        double ratio = scale();
        int room = room(size, ratio);
        draw(prepared().select(icon, room), cx, cy, room, room, ratio, argb, degrees);
    }

    static void draw(PixelIcon icon, double cx, double cy, double width, double height, int argb) {
        double ratio = scale();
        int w = room(width, ratio), h = room(height, ratio);
        draw(prepared().select(icon, w, h), cx, cy, w, h, ratio, argb, 0);
    }

    static void draw(Badge badge, double cx, double cy, double width, double height, int argb) {
        double ratio = scale();
        int w = room(width, ratio), h = room(height, ratio);
        draw(prepared().select(badge, w, h), cx, cy, w, h, ratio, argb, 0);
    }
}
