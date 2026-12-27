package com.gtnhrts.ui.glass;

import net.minecraft.util.ResourceLocation;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;

/**
 * CozyUI+ v1.11 原图的取样范围。尺寸与边宽均为原图像素，游戏中按 4× 素材绘制。
 * 同一物品栏贴图包含多个部件，只用各自的 UV 区域，不复制或重绘图片。
 */
enum CozyTextures {
    // assets/roughlyenoughitems/textures/gui/sprites/widget/
    WINDOW("panel_default", 600, 264, 48, 48),
    WINDOW_DARK("panel_default_dark", 600, 264, 48, 48),
    SLOT_DARK("panel_slot_dark", 600, 264, 28, 28),

    // assets/jei/textures/jei/atlas/gui/ 的高亮不带原版长按钮两侧的箭头。
    HIGHLIGHT("button_highlight", 80, 80, 28, 32),
    TAB("tab_unselected", 96, 96, 4, 8, 88, 78, 28, 32, 4, 1),
    TAB_ACTIVE("tab_selected", 96, 96, 4, 0, 88, 86, 28, 32, 4, 1),

    // assets/minecraft/textures/gui/container/inventory.png 中的合成输出槽和选中效果。
    SLOT("inventory", 1024, 1024, 608, 104, 80, 76, 24, 24, 24, 1),
    SLOT_ACTIVE("inventory", 1024, 1024, 664, 668, 88, 88, 24, 24, 24, 1),
    // assets/minecraft/textures/gui/sprites/container/
    GLOW("slot_highlight_back", 96, 96, 8, 6, 80, 84, 24, 24, 24, 1),
    RING("slot_highlight_front", 96, 96, 6, 4, 84, 88, 28, 28, 28, 1),
    // assets/minecraft/textures/gui/sprites/tooltip/
    TOOLTIP("background", 240, 240, 28, 24, 184, 188, 40, 40, 40, 1),

    // assets/minecraft/textures/gui/sprites/widget/
    BUTTON("button", 800, 80, 32, 32),
    DISABLED("button_disabled", 800, 80, 32, 32),
    INPUT("text_field", 800, 80, 32, 32),
    INPUT_ACTIVE("text_field_highlighted", 800, 80, 32, 32),
    CHECK("checkbox_selected_highlighted", 80, 80, 0, 0),
    SCROLL_TRACK("scroller_background", 24, 128, 8, 8),
    SCROLL_THUMB("scroller", 24, 128, 8, 8),
    SLIDER("slider", 800, 80, 0, 12, 800, 56, 32, 20, 20, 1),
    HANDLE("slider_handle", 32, 80, 0, 0, 32, 80, 8, 8, 12, 1),
    HANDLE_ACTIVE("slider_handle_highlighted", 32, 320, 0, 0, 32, 80, 8, 8, 12, 4);

    final ResourceLocation resource;
    final int imageWidth, imageHeight;
    final int x, y, width, height, side, top, bottom, frames;

    CozyTextures(String name, int w, int h, int side, int cap) {
        this(name, w, h, 0, 0, w, h, side, cap, cap, 1);
    }

    CozyTextures(String name, int imageWidth, int imageHeight, int x, int y, int width, int height,
                 int side, int top, int bottom, int frames) {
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
        this.frames = frames;
    }

    static CozyTextures panel(boolean dark) { return dark ? WINDOW_DARK : WINDOW; }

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

    // 与 slider_handle_highlighted.png.mcmeta 的 33 个游戏刻一致，最后一帧向第一帧回落。
    static int handleFrame(long elapsedMillis) {
        int tick = (int) (Math.max(0, elapsedMillis) / 50 % 33);
        return Math.min(3, Math.min(tick, 33 - tick));
    }

    /** 同比缩小四角，保留至少一个源像素的中段。紧凑控件也不会出现互相覆盖的边。 */
    double scale(double w, double h, double density) {
        return Math.min(density * .25, Math.min(w / (2 * side + 1), h / (top + bottom + 1)));
    }

    /** 仅外沿缩进半个像素，内部拼缝共用同一采样点。线性过滤不会读到下一帧或隔壁图标。 */
    double u(int edge) {
        return (x + switch (edge) {
            case 0 -> .5;
            case 1 -> (double) side;
            case 2 -> (double) (width - side);
            default -> width - .5;
        }) / imageWidth;
    }

    double v(int edge, int frame) {
        return (y + height * frame + switch (edge) {
            case 0 -> .5;
            case 1 -> (double) top;
            case 2 -> (double) (height - bottom);
            default -> height - .5;
        }) / imageHeight;
    }

    void draw(double x, double y, double w, double h) {
        draw(x, y, w, h, 0xFFFFFFFF, 1);
    }

    void draw(double x, double y, double w, double h, int tint, double density) {
        LiquidGlassRenderer.drawCozy(this, x, y, w, h, tint, density, 0);
    }
}
