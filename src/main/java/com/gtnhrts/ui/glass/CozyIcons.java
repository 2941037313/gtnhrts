package com.gtnhrts.ui.glass;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.util.ResourceLocation;
import javax.imageio.ImageIO;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * CozyUI+ 原图。保留 assets/ 下的相对路径；图集只取纹理坐标，独立图片保留原宽高比。
 * 字形行号取自资源包 minecraft/font/default.json，每行 48 像素，行号从零开始。
 */
final class CozyIcons {
    static final String ROOT = "textures/cozy/icons/";
    private static final String MC = "minecraft/textures/gui/sprites/";
    private static final String JEI = "jei/textures/jei/atlas/gui/icons/";
    private static final String REI = "roughlyenoughitems/textures/gui/";
    private static final String LITEMATICA = "litematica/textures/gui/gui_widgets.png";
    private static final String REPLAY = "replaymod/replay_gui.png";
    private static final String MAP = "xaeroworldmap/gui/gui.png";
    private static final int GLYPH = 48;
    private static final int PAGE_ROWS = 20;

    /** 7680 高的原图按 20 行一页上传，保证纹理边长不超过 1024。 */
    record Page(String file, int width, int height, int left, int top, int pageWidth, int pageHeight) {}

    /** x、y 相对于原图。采样边界退半个纹素，避免线性过滤混入相邻图标。 */
    record Sprite(Page page, int x, int y, int width, int height, boolean tint, int angle) {
        double left() { return (x - page.left + 0.5) / page.pageWidth; }
        double right() { return (x - page.left + width - 0.5) / page.pageWidth; }
        double top() { return (y - page.top + 0.5) / page.pageHeight; }
        double bottom() { return (y - page.top + height - 0.5) / page.pageHeight; }

        Sprite tinted() { return new Sprite(page, x, y, width, height, true, angle); }
        Sprite onPage(Page clipped) { return new Sprite(clipped, x, y, width, height, tint, angle); }
        Sprite rotate(int degrees) { return new Sprite(page, x, y, width, height, tint, degrees); }
    }

    private static Sprite emoji(int sheet, int row) {
        String source = "minecraft/textures/font/emoji_05_00" + sheet + ".png";
        var page = new Page(source, GLYPH, GLYPH * 160, 0, row / PAGE_ROWS * PAGE_ROWS * GLYPH, GLYPH, PAGE_ROWS * GLYPH);
        return new Sprite(page, 0, row * GLYPH, GLYPH, GLYPH, false, 0);
    }

    private static Sprite atlas(String source, int x, int y, int w, int h, boolean tint) {
        return new Sprite(new Page(source, 1024, 1024, 0, 0, 1024, 1024), x, y, w, h, tint, 0);
    }

    private static Sprite image(String source, int w, int h, boolean tint) {
        return new Sprite(new Page(source + ".png", w, h, 0, 0, w, h), 0, 0, w, h, tint, 0);
    }

    private static Sprite symbol(String source, int size) { return image(source, size, size, true); }
    private static Sprite color(String source, int size) { return image(source, size, size, false); }

    private static Sprite arrow(int degrees) {
        return atlas(LITEMATICA, 960, 2, 52, 56, false).rotate(degrees);
    }

    // 每项都显式选择包里的图案。扩展功能时，由编译器提醒补充映射。
    private static Sprite choose(RtsIcons.Icon icon) {
        return switch (icon) {
            case HOME -> emoji(4, 80);                 // 房屋
            case AI_SPARK -> emoji(4, 2);
            case CRAFTING -> symbol(JEI + "craftable_first", 64);
            case BLUEPRINTS -> emoji(9, 77);           // 三角尺
            case STORAGE -> emoji(6, 124);             // 纸箱
            case LINES -> emoji(2, 22).tinted();                // 链条
            case SPECIAL_LEAF -> emoji(4, 54);
            case ORESIM -> emoji(3, 150);
            case TINKERS -> emoji(4, 30);
            case WORLD -> emoji(3, 158);
            case PLAY, RESUME -> atlas(REPLAY, 21, 14, 44, 48, true);
            case PAUSE -> atlas(REPLAY, 21, 94, 42, 48, true);
            case CLOCK -> emoji(3, 26);
            case WARNING -> emoji(9, 123);
            case FLUID -> emoji(3, 15);
            case STOP -> atlas(REPLAY, 296, 140, 20, 20, false);
            case BOLT -> emoji(4, 56);
            case SEARCH -> symbol(MC + "icon/search", 48);
            case MENU -> symbol(REI + "config/layout", 64);
            case CHEVRON_UP -> arrow(0);
            case CHEVRON_DOWN -> arrow(180);
            case CHEVRON_LEFT, BACK -> arrow(-90);
            case CHEVRON_RIGHT -> arrow(90);
            case SETTINGS -> symbol(JEI + "config_button", 64);
            case PALETTE -> symbol(REI + "config/appearance", 64);
            case CUBE_3D, SHAPE_SINGLE -> emoji(4, 87);
            case ISLAND_DOT -> emoji(4, 12);
            case CLOSE -> color(MC + "friends/reject", 72);
            case CHECK -> color(MC + "friends/accept", 72);
            case PLUS, QUEUE_ADD -> symbol(JEI + "recipe_transfer", 28);
            case MINUS -> atlas(REPLAY, 164, 124, 28, 28, true);
            case MUSIC -> emoji(6, 43);
            case SUN -> emoji(9, 5);
            case MOON -> emoji(2, 105);
            case TARGET -> atlas(MAP, 790, 7, 56, 52, false);
            case TRASH -> emoji(9, 124).tinted();
            case EDIT -> emoji(6, 150);
            case REFRESH -> color(REI + "config/reset", 64);
            case SAVE -> emoji(3, 114);
            case FOLDER -> emoji(3, 91);
            case FILTER -> symbol(REI + "config/filtering", 64);
            case FIT, EXPAND -> symbol(REI + "expand", 36);
            case MORE -> atlas(LITEMATICA, 466, 390, 52, 54, true);
            case LOCK -> atlas(LITEMATICA, 674, 204, 40, 44, false);
            case UNLOCK -> atlas(LITEMATICA, 674, 160, 40, 42, false);
            case TREE -> emoji(2, 134);
            case LIST -> symbol(REI + "config/list", 64);
            case SEND -> color(MC + "friends/send_request", 60);
            case COPY -> symbol(REI + "clipboard", 36);
            case DOCK -> emoji(9, 157);
            case ROTATE -> emoji(2, 58);
            case BAN -> color(MC + "friends/cancel", 72);
            case COLLAPSE -> symbol(REI + "shrink", 36);
            case PIN -> symbol(JEI + "bookmark_button_enabled", 64);
            case DOWNLOAD -> emoji(4, 93);
            case HEART -> emoji(4, 24);

            case WORKAREA -> emoji(3, 74);              // 工厂
            case TOOLBOX -> emoji(9, 61);
            case SEARCH_GLOBAL -> symbol(REI + "config/search_options", 64);
            case TASK -> emoji(2, 57);
            case QUEUE_NEXT -> emoji(6, 62);
            case SCAN_STORAGE -> emoji(2, 10);
            case SORT -> emoji(9, 104);
            case PATTERN -> symbol(JEI + "recipe_bookmark", 36);
            case STEPS -> emoji(3, 125);
            case MATERIALS -> emoji(2, 12);
            case ERROR -> color(MC + "icon/unseen_notification", 40);
            case INFO -> color(MC + "icon/info", 80);
            case ITEM -> emoji(6, 79);
            case EYE -> emoji(3, 47);

            case MACHINE -> emoji(3, 149).tinted();
            case MULTIBLOCK -> emoji(2, 48);
            case STEAM -> emoji(4, 76);
            case FURNACE -> emoji(3, 94);
            case CRAFT_TABLE -> emoji(4, 29);
            case TANK -> emoji(4, 126);
            case DRAWER -> emoji(3, 90);
            case BARREL -> emoji(6, 86);
            case ME_NETWORK -> emoji(2, 141);
            case WORK_RANGE -> emoji(9, 0);
            case CLAIM -> emoji(9, 76);
            case LINE_CONTINUOUS -> emoji(4, 97);
            case LINE_AREA -> emoji(2, 86);
            case WRENCH -> emoji(4, 31);
            case ISLAND -> emoji(2, 140);
            case ROUTE -> emoji(6, 29);
            case SPEAKER -> color("voicechat/textures/icons/speaker", 64);
            case KEYBOARD -> emoji(4, 134);
            case SERVER -> emoji(4, 0);
            case FPS -> emoji(2, 25);
            case PING -> image(MC + "icon/ping_4", 40, 32, false);

            case MODE_INTERACT -> emoji(2, 82);
            case MODE_LINK -> emoji(4, 159);
            case MODE_FUNNEL -> emoji(9, 66);
            case PROJECTION -> emoji(3, 93);
            case CULL -> emoji(4, 6);
            case DEMOLISH -> emoji(2, 78);
            case REGION -> emoji(9, 153);
            case NAVIGATE -> emoji(2, 80);
            case CHUNK_VIEW -> emoji(4, 3);
            case DEVELOPER -> symbol(MC + "pause_menu/bug", 64);
            case FILTER_BLOCK -> emoji(2, 51);
            case GUIDE -> emoji(6, 105);
            case OPERATING_MODE -> emoji(2, 88);
            case QUEST_DETECT -> emoji(6, 2);
            case QUICK_BUILD -> emoji(2, 87);
            case ULTIMINE -> emoji(6, 31);

            case SHAPE_LINE -> emoji(9, 0);
            case SHAPE_WALL -> emoji(2, 86);
            case SHAPE_SURFACE -> emoji(4, 15);
            case SHAPE_BOX -> emoji(6, 124);
            case SHAPE_ROUND -> emoji(4, 63);
            case SHAPE_CYLINDER -> emoji(6, 86);
            case SHAPE_BALL -> emoji(9, 117);
            case SHAPE_CHAIN -> emoji(2, 22);
            case SHAPE_STAIR -> symbol(REI + "config/performance", 64);
            case SHAPE_TREE_FELL -> emoji(2, 15);
            case SHAPE_FILL_LAKE -> emoji(9, 129);
            case SHAPE_FILL_CAVE -> emoji(4, 62);
        };
    }

    private static Sprite choose(RtsPixelIcons.PixelIcon icon) {
        return switch (icon) {
            case NEI_ORDER -> sprite(RtsIcons.Icon.QUEUE_ADD);
            case NEI_SELECT -> sprite(RtsIcons.Icon.PIN);
            case EMPTY_QUEUE -> emoji(4, 79);
            case EMPTY_PATTERNS -> emoji(6, 125);
            case EMPTY_SEARCH -> emoji(9, 36);
            case EMPTY_LINES -> emoji(2, 86);
            default -> sprite(icon.fallback);
        };
    }

    private static Sprite choose(RtsBadges.Badge badge) {
        return switch (badge) {
            case HOME_EMPTY_QUEUE -> sprite(RtsPixelIcons.PixelIcon.EMPTY_QUEUE);
            case EMPTY_SEARCH -> sprite(RtsPixelIcons.PixelIcon.EMPTY_SEARCH);
            case EMPTY_PATTERNS -> sprite(RtsPixelIcons.PixelIcon.EMPTY_PATTERNS);
            case EMPTY_LINES -> sprite(RtsPixelIcons.PixelIcon.EMPTY_LINES);
            case SETTINGS_HEADER -> sprite(RtsIcons.Icon.SETTINGS);
            default -> sprite(badge.fallback);
        };
    }

    private static final Sprite[] SYMBOLS = Arrays.stream(RtsIcons.Icon.values()).map(CozyIcons::choose).toArray(Sprite[]::new);
    private static final Sprite[] PIXELS = Arrays.stream(RtsPixelIcons.PixelIcon.values()).map(CozyIcons::choose).toArray(Sprite[]::new);
    private static final Sprite[] BADGES = Arrays.stream(RtsBadges.Badge.values()).map(CozyIcons::choose).toArray(Sprite[]::new);

    static Sprite sprite(RtsIcons.Icon icon) { return SYMBOLS[icon.ordinal()]; }
    static Sprite sprite(RtsPixelIcons.PixelIcon icon) { return PIXELS[icon.ordinal()]; }
    static Sprite sprite(RtsBadges.Badge badge) { return BADGES[badge.ordinal()]; }

    private CozyIcons() {}

    // 每个文件只解码一次。后台只准备像素，分配和释放 GL 纹理都留给渲染线程。
    private static final Map<String, Set<Page>> PAGES = pages();
    private static final Set<String> DECODED = new LinkedHashSet<>();
    private static final Map<Page, BufferedImage> READY = new ConcurrentHashMap<>();
    private static final Map<Page, Integer> TEXTURES = new HashMap<>();

    private static Map<String, Set<Page>> pages() {
        // 初始化时只算一次每页引用范围。原始 PNG 与图标坐标不变，显卡无需为未使用的行列分配纹理。
        var groups = new Sprite[][] {SYMBOLS, PIXELS, BADGES};
        Map<Page, Rectangle> bounds = new LinkedHashMap<>();
        for (var group : groups) {
            for (Sprite sprite : group) {
                var region = new Rectangle(sprite.x, sprite.y, sprite.width, sprite.height);
                bounds.merge(sprite.page, region, Rectangle::union);
            }
        }
        Map<Page, Page> clipped = new HashMap<>();
        Map<String, Set<Page>> files = new LinkedHashMap<>();
        bounds.forEach((source, rect) -> {
            var page = new Page(source.file, source.width, source.height, rect.x, rect.y, rect.width, rect.height);
            clipped.put(source, page);
            files.computeIfAbsent(source.file, unused -> new LinkedHashSet<>()).add(page);
        });
        for (var group : groups) {
            for (int index = 0; index < group.length; index++) {
                var sprite = group[index];
                group[index] = sprite.onPage(clipped.get(sprite.page));
            }
        }
        return files;
    }

    private static BufferedImage read(String file) throws IOException {
        String rel = ROOT + file;
        try {
            var mc = Minecraft.getMinecraft();
            if (mc != null && mc.getResourceManager() != null) {
                try (var in = mc.getResourceManager().getResource(new ResourceLocation("gtnhrts", rel)).getInputStream()) {
                    return ImageIO.read(in);
                }
            }
        } catch (IOException | RuntimeException | LinkageError unavailable) {
            // 无头测试与资源重载期间也可读取模组自带的图集。
        }
        try (InputStream in = CozyIcons.class.getResourceAsStream("/assets/gtnhrts/" + rel)) {
            return in == null ? null : ImageIO.read(in);
        }
    }

    private static synchronized int decode(String file) {
        if (!DECODED.add(file)) return 0;
        try {
            BufferedImage image = read(file);
            var pages = PAGES.get(file);
            var first = pages.iterator().next();
            if (image == null || image.getWidth() != first.width || image.getHeight() != first.height) return 0;
            for (var page : pages) READY.put(page, image);
            return pages.size();
        } catch (IOException | RuntimeException | LinkageError unavailable) {
            return 0;
        }
    }

    static int prewarm() {
        int prepared = 0;
        for (String file : PAGES.keySet()) prepared += decode(file);
        return prepared;
    }

    static boolean hasPending() { return !READY.isEmpty(); }

    static int uploadPending(long deadlineNs) {
        int uploaded = 0;
        for (Page page : READY.keySet()) {
            if (uploaded > 0 && System.nanoTime() >= deadlineNs) break;
            if (texture(page) > 0) uploaded++;
        }
        return uploaded;
    }

    private static int texture(Page page) {
        Integer cached = TEXTURES.get(page);
        if (cached != null) return cached;
        BufferedImage pixels = READY.remove(page);
        if (pixels == null) {
            decode(page.file);
            pixels = READY.remove(page);
        }
        int id = -1;
        if (pixels != null) {
            try {
                int[] argb = LiquidGlassRenderer.extractSubPixels(pixels, page.left, page.top,
                        page.pageWidth, page.pageHeight, false);
                id = LiquidGlassRenderer.allocateLinearClampTexture(page.pageWidth, page.pageHeight);
                LiquidGlassRenderer.uploadSubImagePixels(id, 0, 0, page.pageWidth, page.pageHeight, argb);
            } catch (RuntimeException | LinkageError invalid) {
                if (id > 0) TextureUtil.deleteTexture(id);
                id = -1;
            }
        }
        TEXTURES.put(page, id);
        return id;
    }

    static synchronized void clear() {
        for (int id : TEXTURES.values()) {
            if (id > 0) {
                try { TextureUtil.deleteTexture(id); } catch (RuntimeException | LinkageError ignored) {}
            }
        }
        TEXTURES.clear();
        READY.clear();
        DECODED.clear();
    }

    static boolean draw(Sprite sprite, double cx, double cy, double size, int argb, float degrees) {
        if ((argb >>> 24) <= 1) return true;
        RtsIcons.ensureReloadListener();
        int texture = texture(sprite.page);
        if (texture <= 0) return false;
        double scale = size / Math.max(sprite.width, sprite.height);
        // 全彩图案只继承控件透明度，浅色功能符号跟随当前文字色。
        int color = sprite.tint ? argb : argb | 0x00FFFFFF;
        RtsIcons.drawSprite(texture, cx, cy, sprite.width * scale, sprite.height * scale, color,
                degrees + sprite.angle, sprite.left(), sprite.top(), sprite.right(), sprite.bottom());
        return true;
    }
}
