package com.gtnhrts.ui.glass;

import com.gtnhrts.ui.glass.RtsBadges.Badge;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon;
import com.gtnhrts.ui.kit.theme.ClassicColors;
import com.gtnhrts.ui.kit.theme.CozyColors;
import com.gtnhrts.ui.kit.theme.ForgePalette;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.ui.theme.RtsTheme.Palette;
import com.gtnhrts.ui.theme.RtsTheme.ThemeDef;
import com.gtnhrts.ui.theme.RtsTheme.UiStyle;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;

import static com.gtnhrts.ui.theme.RtsTheme.blendColor;

/** 线性图标纹理不可用时的像素图集。物品、流体和机器仍由游戏渲染。 */
final class ForgeIcons {
    static final int SIDE = 256;
    private static volatile Atlas atlas;
    private static final Sheet SHEET = new Sheet();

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

    /** 把原 PNG 和小尺寸手绘字形都编码成相同的六档明暗和两档警示色。 */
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

    /** 每种状态的像素轮廓与间隔完全相同，只对不透明色重新映射。 */
    record Ramp(int outline, int shadow, int shade, int face, int light, int shine) {
        static Ramp tinted(int color, boolean dark) {
            int outline = dark ? 0xFF0C1019 : 0xFF19132D;
            int face = color | 0xFF000000;
            int value = ((face >> 16 & 255) * 3 + (face >> 8 & 255) * 6 + (face & 255)) / 10;
            // 自定义强调色很暗或很浅时，至少保留一档与底板分离的主色。
            if (dark && value < 116) face = blendColor(face, 0xFFFFFFFF, (116f - value) / (255 - value));
            if (!dark && value > 119) face = blendColor(face, outline, (value - 119f) / (value - 24));
            return new Ramp(outline, blendColor(outline, face, .37f), blendColor(outline, face, .72f),
                    face, blendColor(face, 0xFFFFFFFF, .36f), blendColor(face, 0xFFFFFFFF, .82f));
        }

        void paint(int[] source, int[] pixels, boolean dark) {
            for (int i = 0; i < source.length; i++) pixels[i] = switch (source[i]) {
                case ForgePalette.SHADOW -> outline;
                case ForgePalette.BRONZE -> shadow;
                case ForgePalette.BRASS -> shade;
                case ForgePalette.GOLD -> face;
                case ForgePalette.GOLD_HOVER -> light;
                case ForgePalette.TEXT -> shine;
                case ForgePalette.RED -> dark ? 0xFFFFA297 : 0xFFEA6C61;
                case ForgePalette.RED_FILL -> dark ? 0xFFB4413D : 0xFF962932;
                default -> 0;
            };
        }
    }

    /** 经典暗色采用实机样张中的八组色阶。状态由调用方当前配色决定，不依赖主题 ID。 */
    enum State {
        NORMAL(new Ramp(0xFF0C1019, 0xFF3D536B, 0xFF7899B7, 0xFFB9D9F2, ClassicColors.TEXT, 0xFFFFFFFF)),
        ACTIVE(new Ramp(0xFF071421, 0xFF174A78, 0xFF267FCD, ClassicColors.ACCENT, 0xFF84CFFF, 0xFFE2F6FF)),
        MUTED(new Ramp(0xFF0D121A, 0xFF3B4B61, 0xFF657B91, 0xFF98A8BA, 0xFFBDCCDD, 0xFFDFE7F2)),
        DANGER(new Ramp(0xFF250C13, 0xFF73282D, 0xFFB54144, ClassicColors.DANGER, 0xFFFFAD9E, 0xFFFFE1DA)),
        WARNING(new Ramp(0xFF241506, 0xFF784215, 0xFFD98220, ClassicColors.WARN, 0xFFFFD986, 0xFFFFF1CE)),
        SUCCESS(new Ramp(0xFF081E18, 0xFF17583B, 0xFF2F9E6A, ClassicColors.OK, 0xFF94F1BD, 0xFFE3FFF0)),
        DISABLED(new Ramp(0xFF0E1217, 0xFF333F4B, 0xFF505D68, 0xFF687683, 0xFF8696A6, ClassicColors.DISABLED_TEXT)),
        HOVER(new Ramp(0xFF0B1421, 0xFF497EA6, 0xFF99CDFA, 0xFFD9EEFF, 0xFFE8F6FF, 0xFFFFFFFF));

        private final Ramp classic;
        State(Ramp classic) { this.classic = classic; }

        static State resolve(Palette p, int tint) {
            int color = tint | 0xFF000000;
            if (color == p.trmDanger() || color == p.trmDangerFill()) return DANGER;
            if (color == p.trmWarn()) return WARNING;
            if (color == p.trmOk()) return SUCCESS;
            if (color == p.accent || color == p.accentHover) return ACTIVE;
            if (color == p.muted) return MUTED;
            if (color == p.ink) return NORMAL;
            if (color == p.disabledText() || color == ClassicColors.DISABLED_TEXT || color == ForgePalette.DISABLED_TEXT
                    || color == CozyColors.DISABLED_TEXT || color == CozyColors.LIGHT_DISABLED_TEXT) return DISABLED;
            return color == 0xFFFFFFFF ? HOVER : NORMAL;
        }

        Ramp ramp(ThemeDef theme, Palette p) {
            if (this == ACTIVE && p.accent != theme.base.accent) return Ramp.tinted(p.accent, p.dark);
            if (this == NORMAL && p.ink != theme.base.ink) return Ramp.tinted(p.ink, p.dark);
            if (this == MUTED && p.muted != theme.base.muted) return Ramp.tinted(p.muted, p.dark);
            if (theme.style == UiStyle.CLASSIC) return classic;
            if (theme.style == UiStyle.CLEAR) {
                return Ramp.tinted(switch (this) {
                    case NORMAL -> p.ink;
                    case HOVER -> p.accentHover;
                    case ACTIVE -> p.accent;
                    case MUTED -> p.muted;
                    case DISABLED -> p.disabledText();
                    case DANGER -> p.trmDanger();
                    case SUCCESS -> p.trmOk();
                    case WARNING -> p.trmWarn();
                }, false);
            }
            if (theme.style == UiStyle.STONEBORN) {
                return switch (this) {
                    case NORMAL -> new Ramp(ForgePalette.SHADOW, ForgePalette.BRONZE, ForgePalette.BRASS,
                            ForgePalette.GOLD, ForgePalette.GOLD_HOVER, ForgePalette.TEXT);
                    case ACTIVE -> new Ramp(ForgePalette.SHADOW, ForgePalette.BRASS, ForgePalette.GOLD_EDGE,
                            ForgePalette.GOLD_HOVER, ForgePalette.TEXT, ForgePalette.WHITE);
                    case MUTED -> Ramp.tinted(p.muted, true);
                    case HOVER -> Ramp.tinted(ForgePalette.TEXT, true);
                    default -> classic;
                };
            }
            return switch (this) {
                case NORMAL -> new Ramp(0xFF19132D, 0xFF332861, 0xFF4E4291, 0xFF695AB2, 0xFFB5ABED, 0xFFF2EEFF);
                case ACTIVE -> Ramp.tinted(p.accent, false);
                case MUTED -> Ramp.tinted(0xFF625E76, false);
                case HOVER -> Ramp.tinted(0xFF5148BC, false);
                case DISABLED -> Ramp.tinted(0xFF787482, false);
                case DANGER -> Ramp.tinted(p.trmDanger(), false);
                case SUCCESS -> Ramp.tinted(0xFF16654E, false);
                case WARNING -> Ramp.tinted(0xFF924A06, false);
            };
        }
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

    /** 所有状态分成两列，换色只更新像素，纹理在资源重载前一直复用。 */
    static class Sheet {
        private static final State[] STATES = State.values();
        private static final int COLUMNS = 2, ROWS = (STATES.length + COLUMNS - 1) / COLUMNS;
        int texture;
        private Palette uploaded;

        boolean pending(Palette palette) {
            return texture >= 0 && uploaded != palette;
        }

        int upload(Atlas source, ThemeDef theme, Palette palette) {
            if (!pending(palette)) return 0;
            try {
                if (texture == 0) allocate();
                int[] pixels = new int[SIDE * SIDE];
                for (State state : STATES) {
                    state.ramp(theme, palette).paint(source.argb, pixels, palette.dark);
                    write(state.ordinal() % COLUMNS * SIDE, state.ordinal() / COLUMNS * SIDE, pixels);
                }
                uploaded = palette;
                return 1;
            } catch (RuntimeException | LinkageError error) {
                clear();
                texture = -1;
                return 0;
            }
        }

        void clear() {
            if (texture > 0) release();
            texture = 0;
            uploaded = null;
        }

        void allocate() {
            texture = TextureUtil.glGenTextures();
            TextureUtil.allocateTexture(texture, SIDE * COLUMNS, SIDE * ROWS);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }

        void write(int x, int y, int[] pixels) {
            LiquidGlassRenderer.uploadSubImagePixels(texture, x, y, SIDE, SIDE, pixels);
        }

        void release() { TextureUtil.deleteTexture(texture); }
    }

    static boolean hasPending() { return atlas != null && SHEET.pending(RtsTheme.resolvedPalette()); }

    static int upload() {
        if (atlas == null) return 0;
        var theme = RtsTheme.active();
        return SHEET.upload(atlas, theme, RtsTheme.resolvedPalette(theme));
    }

    static synchronized void clear() {
        SHEET.clear();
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
        var theme = RtsTheme.active();
        var palette = RtsTheme.resolvedPalette(theme);
        if (SHEET.pending(palette)) SHEET.upload(prepared(), theme, palette);
        if (SHEET.texture <= 0) return;
        int pw = fitWidth(tile, w, h);
        int ph = pw * tile.height / tile.width;
        double x = (Math.round(cx * scale - pw * .5) + pw * .5) / scale;
        double y = (Math.round(cy * scale - ph * .5) + ph * .5) / scale;
        int state = State.resolve(palette, argb).ordinal();
        int col = state % Sheet.COLUMNS, row = state / Sheet.COLUMNS;
        RtsIcons.drawSprite(SHEET.texture, x, y, pw / scale, ph / scale, argb | 0x00FFFFFF, degrees,
                (col + tile.u0()) / Sheet.COLUMNS, (row + tile.v0()) / Sheet.ROWS,
                (col + tile.u1()) / Sheet.COLUMNS, (row + tile.v1()) / Sheet.ROWS);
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

    static void draw(Badge badge, double cx, double cy, double width, double height, int spriteTint, int fallbackTint) {
        double ratio = scale();
        int w = room(width, ratio), h = room(height, ratio);
        var tiles = prepared();
        var tile = tiles.select(badge, w, h);
        int tint = tile == tiles.badges[badge.ordinal()] ? spriteTint
                : (fallbackTint & 0xFFFFFF) | (((spriteTint >>> 24) * (fallbackTint >>> 24) + 127) / 255 << 24);
        draw(tile, cx, cy, w, h, ratio, tint, 0);
    }
}
