package com.gtnhrts.ui.glass;

import com.gtnhrts.ui.glass.RtsIcons.Icon;
import net.minecraft.client.renderer.texture.TextureUtil;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;

/** 单色线稿共用 24 单位坐标。按实际屏幕像素选最接近的字号，小图标无需缩小整张高分图。 */
final class LineIcons {
    private static final int[] SIZES = {16, 24, 36, 48};
    private static final int COLUMNS = 12;
    private static final int ROWS = (Icon.values().length + COLUMNS - 1) / COLUMNS;
    private static final int WIDTH = COLUMNS * 48;
    private static final int HEIGHT = ROWS * (16 + 24 + 36 + 48);
    private static volatile BufferedImage sheet;
    private static int texture;

    private final Graphics2D pen;

    private LineIcons(Graphics2D pen) { this.pen = pen; }

    static synchronized BufferedImage prepared() {
        if (sheet != null) return sheet;
        var atlas = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
        int top = 0;
        for (int size : SIZES) {
            var g = atlas.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                g.setColor(Color.WHITE);
                g.setStroke(new BasicStroke(size <= 16 ? 2.25f : 2.05f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                var pen = new LineIcons(g);
                for (Icon icon : Icon.values()) {
                    var before = g.getTransform();
                    g.translate(icon.ordinal() % COLUMNS * size, top + icon.ordinal() / COLUMNS * size);
                    g.scale(size / 24d, size / 24d);
                    pen.draw(icon);
                    g.setTransform(before);
                }
            } finally {
                g.dispose();
            }
            top += ROWS * size;
        }
        return sheet = atlas;
    }

    static boolean pending() { return sheet != null && texture == 0; }

    static int upload() {
        if (texture != 0) return 0;
        try {
            texture = LiquidGlassRenderer.uploadWhiteAlphaTexture(prepared());
            return 1;
        } catch (RuntimeException | LinkageError failure) {
            texture = -1;
            return 0;
        }
    }

    static synchronized void clear() {
        if (texture > 0) TextureUtil.deleteTexture(texture);
        texture = 0;
        sheet = null;
    }

    static void draw(Icon icon, double cx, double cy, double size, int color, float degrees) {
        if (color >>> 24 <= 1) return;
        RtsIcons.ensureReloadListener();
        if (texture == 0) upload();
        if (texture <= 0) {
            ForgeIcons.draw(icon, cx, cy, size, color, degrees);
            return;
        }
        double scale = ForgeIcons.scale();
        int px = ForgeIcons.room(size, scale);
        int top = 0, edge = 48;
        for (int n : SIZES) {
            if (px <= n + n / 5 || n == 48) { edge = n; break; }
            top += n * ROWS;
        }
        double u = icon.ordinal() % COLUMNS * edge;
        double v = top + icon.ordinal() / COLUMNS * edge;
        double x = (Math.round(cx * scale - px * .5) + px * .5) / scale;
        double y = (Math.round(cy * scale - px * .5) + px * .5) / scale;
        RtsIcons.drawSprite(texture, x, y, px / scale, px / scale, color, degrees,
                u / WIDTH, v / HEIGHT, (u + edge) / WIDTH, (v + edge) / HEIGHT);
    }

    private void line(double... xy) {
        var path = new Path2D.Double();
        path.moveTo(xy[0], xy[1]);
        for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
        pen.draw(path);
    }

    private void box(double x, double y, double w, double h, double r) {
        pen.draw(new RoundRectangle2D.Double(x, y, w, h, r * 2, r * 2));
    }

    private void fill(double x, double y, double w, double h, double r) {
        pen.fill(new RoundRectangle2D.Double(x, y, w, h, r * 2, r * 2));
    }

    private void ring(double x, double y, double r) {
        pen.draw(new Ellipse2D.Double(x - r, y - r, r * 2, r * 2));
    }

    private void dot(double x, double y, double r) { fill(x - r, y - r, 2 * r, 2 * r, r); }

    private void arc(double x, double y, double r, double from, double sweep) {
        pen.draw(new Arc2D.Double(x - r, y - r, r * 2, r * 2, from, sweep, Arc2D.OPEN));
    }

    private void ray(int count, double start, double end) {
        for (int i = 0; i < count; i++) {
            line(12, 12 - start, 12, 12 - end);
            pen.rotate(2 * Math.PI / count, 12, 12);
        }
    }

    private void cube() {
        line(3,7,12,2.5,21,7,21,17,12,21.5,3,17,3,7,12,11.5,21,7);
        line(12,11.5,12,21);
    }

    private void list(int rows) {
        for (int i = 0; i < rows; i++) {
            dot(4, 5.5 + i * 6.5, 1.5);
            line(9,5.5 + i * 6.5,20,5.5 + i * 6.5);
        }
    }

    private void corners() {
        for (int i = 0; i < 4; i++) {
            line(3,8,3,3,8,3);
            pen.rotate(Math.PI / 2, 12, 12);
        }
    }

    private void play(double x, double y, double s) {
        var p = new Path2D.Double();
        p.moveTo(x,y); p.lineTo(x + s * .86,y + s * .5); p.lineTo(x,y + s); p.closePath();
        pen.fill(p);
    }

    private void leaf() {
        var p = new Path2D.Double();
        p.moveTo(4,17); p.curveTo(-1,5,14,6,20,2); p.curveTo(22,13,16,23,7,19);
        pen.draw(p);
        line(3,21,14,10);
    }

    private void chain() {
        arc(15.5,8.5,5.5,-45,180); line(11.6,4.6,9.6,6.6); line(19.4,12.4,17.4,14.4);
        arc(8.5,15.5,5.5,135,180); line(4.6,11.6,6.6,9.6); line(12.4,19.4,14.4,17.4);
        line(9,15,15,9);
    }

    private void draw(Icon icon) {
        switch (icon) {
            case HOME -> {
                line(2.5,11,11,3.5,13,3.5,21.5,11);
                line(5,9,5,20,10,20,10,14,14,14,14,20,19,20,19,9);
            }
            case AI_SPARK -> {
                var p = new Path2D.Double();
                p.moveTo(10,3); p.quadTo(11,12,19,13); p.quadTo(11,14,10,22);
                p.quadTo(9,14,2,13); p.quadTo(9,12,10,3); pen.fill(p);
                line(18,3,18,8); line(15.5,5.5,20.5,5.5);
            }
            case CRAFTING -> {
                for (int y = 3; y < 21; y += 7)
                    for (int x = 3; x < 21; x += 7) fill(x, y, 4, 4, .9);
            }
            case BLUEPRINTS -> {
                box(3,4,18,16,2); line(3,10,12,10,12,20); line(16,5,16,13,21,13);
            }
            case STORAGE -> { box(3,5,18,15,2); line(3,10,21,10); box(10,10,4,4,1); }
            case LINES -> {
                ring(5,6,2.8); ring(19,6,2.8); ring(12,18,2.8);
                line(6.5,8.5,10.5,15.5); line(17.5,8.5,13.5,15.5);
            }
            case SPECIAL_LEAF -> leaf();
            case ORESIM -> { line(4,9,8,3,16,3,21,9,12,21,4,9,21,9); line(9,9,12,20,15,9,12,3,9,9); }
            case TINKERS -> { line(3,20,15,8); line(10,5,13,2,22,11,19,14,10,5); }
            case WORLD -> {
                ring(12,12,9); line(3,12,21,12); pen.draw(new Ellipse2D.Double(8,3,8,18));
            }
            case PLAY -> play(6,3.5,17);
            case PAUSE -> { fill(5,4,5,16,1.4); fill(14,4,5,16,1.4); }
            case CLOCK -> { ring(12,12,9); line(12,6.5,12,12,15.5,14); }
            case WARNING -> { line(3,20,2.5,18,11,3,13,3,21.5,18,21,20,3,20); line(12,9,12,13); dot(12,16.5,1.1); }
            case FLUID -> {
                var p = new Path2D.Double();
                p.moveTo(12,2.5); p.curveTo(10,6,5,10,5,14); p.curveTo(5,23.5,19,23.5,19,14);
                p.curveTo(19,10,14,6,12,2.5); pen.draw(p); arc(12,14,3.5,195,65);
            }
            case STOP -> fill(5,5,14,14,2);
            case RESUME -> { arc(12,12,8.5,148,297); line(3,4,3,9,8,9); play(10,8,8); }
            case BOLT -> line(13.5,2,5,13,11,13,10,22,19,10,13,10,13.5,2);
            case SEARCH -> { ring(10,10,6.7); line(15,15,21,21); }
            case MENU -> { for (int y = 5; y < 20; y += 7) line(3,y,21,y); }
            case CHEVRON_LEFT -> line(15.5,5,8.5,12,15.5,19);
            case CHEVRON_RIGHT -> line(8.5,5,15.5,12,8.5,19);
            case CHEVRON_DOWN -> line(5,9,12,16,19,9);
            case CHEVRON_UP -> line(5,15,12,8,19,15);
            case SETTINGS -> { ring(12,12,7.1); ring(12,12,2.5); ray(8,7.5,9.8); }
            case PALETTE -> {
                var p = new Path2D.Double(); p.moveTo(12,21); p.curveTo(-2,21,1,3,12,3);
                p.curveTo(23,3,24,16,16,14); p.curveTo(9,13,18,21,12,21); pen.draw(p);
                dot(7,11,1.5); dot(11,7.5,1.5); dot(16,9,1.5);
            }
            case CUBE_3D -> cube();
            case ISLAND_DOT -> { ring(12,12,8); dot(12,12,3); }
            case CLOSE -> { line(5,5,19,19); line(19,5,5,19); }
            case CHECK -> line(3,12,9,18,21,5.5);
            case PLUS -> { line(4,12,20,12); line(12,4,12,20); }
            case MINUS -> line(4,12,20,12);
            case MUSIC -> { line(9,17,9,5,20,3,20,15); dot(6,17,3); dot(17,15,3); }
            case SUN -> { ring(12,12,5); ray(8,8,10); }
            case MOON -> {
                var p = new Path2D.Double(); p.moveTo(14,3); p.curveTo(2,1,0,19,12,21);
                p.quadTo(18,21.5,21,16); p.curveTo(13,18,8,8,14,3); pen.draw(p);
            }
            case TARGET -> { ring(12,12,7.5); ring(12,12,3); ray(4,7,10); }
            case TRASH -> { line(3,6,21,6); line(9,3,15,3); line(6,6,7,21,17,21,18,6); line(10,10,10,16); line(14,10,14,16); }
            case EDIT -> { line(3,21,4.5,15,16.5,3,21,7.5,9,19.5,3,21); line(14,6,18,10); }
            case REFRESH -> { arc(12,12,8,25,132); arc(12,12,8,205,132); line(20,4,20,9,15,9); line(4,20,4,15,9,15); }
            case SAVE -> { line(4,3,16,3,21,8,21,21,3,21,3,3); line(8,3,8,9,15,9,15,3); line(8,21,8,14,16,14,16,21); }
            case FOLDER -> line(3,6,4,4,10,4,13,7,20,7,21,8,21,19,20,20,4,20,3,19,3,6);
            case FILTER -> line(3,4,21,4,14,12,14,19,10,21,10,12,3,4);
            case FIT -> corners();
            case MORE -> { dot(5,12,1.9); dot(12,12,1.9); dot(19,12,1.9); }
            case LOCK, UNLOCK -> {
                box(5,10,14,11,2); line(12,14,12,17);
                line(7.5,7.5,7.5,10);
                if (icon == Icon.LOCK) {
                    arc(12,7.5,4.5,0,180);
                    line(16.5,7.5,16.5,10);
                } else arc(12,7.5,4.5,28,152);
            }
            case TREE -> { box(9,2.5,6,5,1); box(2,16,6,5,1); box(16,16,6,5,1); line(12,8,12,12); line(5,16,5,12,19,12,19,16); }
            case LIST -> list(3);
            case SEND -> { line(3,10,21,3,15,21,11,13,3,10); line(11,13,20,4); }
            case COPY -> { box(8,8,13,13,2); line(4,16,3,15,3,5,5,3,15,3,16,4); }
            case DOCK -> { box(2.5,4,19,16,2); line(8,4,8,20); line(16,4,16,20); }
            case ROTATE -> { arc(12,12,8.5,80,280); line(17,8,21,12,17,16); }
            case BAN -> { ring(12,12,9); line(6,6,18,18); }
            case COLLAPSE -> { line(6,4,12,9,18,4); line(6,20,12,15,18,20); }
            case EXPAND -> { line(6,9,12,4,18,9); line(6,15,12,20,18,15); }
            case PIN -> { line(8,7,16,3,21,8,17,16,12,15,9,12,8,7); line(4,20,10,14); }
            case DOWNLOAD -> { line(12,3,12,15); line(7,10,12,15,17,10); line(4,15,4,20,20,20,20,15); }
            case STAR -> {
                var star = new Path2D.Double();
                star.moveTo(12, 1);
                star.lineTo(15.2, 8); star.lineTo(23, 9); star.lineTo(17.3, 14.4);
                star.lineTo(18.8, 22); star.lineTo(12, 18.2); star.lineTo(5.2, 22);
                star.lineTo(6.7, 14.4); star.lineTo(1, 9); star.lineTo(8.8, 8);
                star.closePath();
                pen.fill(star);
            }
            case HEART -> {
                var p = new Path2D.Double(); p.moveTo(12,20); p.curveTo(-8,8,7,0,12,7);
                p.curveTo(17,0,32,8,12,20); pen.draw(p);
            }
            case WORKAREA -> {
                line(3,21,3,3,7,3,7,12,14,8,14,12,21,8,21,21,3,21);
                line(7,16.5,8,16.5); line(12,16.5,13,16.5); line(17,16.5,18,16.5);
            }
            case TOOLBOX -> { box(3,6,18,14,2); line(8,6,8,3,16,3,16,6); line(8,11,8,15); line(16,11,16,15); line(3,13,21,13); }
            case SEARCH_GLOBAL -> { ring(10,10,7.5); line(16,16,21,21); line(3,10,17,10); pen.draw(new Ellipse2D.Double(7,3,6,14)); }
            case TASK -> { box(5,4,14,17,2); fill(8,2,8,5,1); line(8.5,13,11,15.5,16,10.5); }
            case BACK -> { line(3,12,21,12); line(10,5,3,12,10,19); }
            case QUEUE_ADD -> { list(2); line(4,18,9,18); line(13,18,21,18); line(17,14,17,22); }
            case QUEUE_NEXT -> { list(2); line(4,18,9,18); play(13,14,8); line(21,15,21,21); }
            case SCAN_STORAGE -> { corners(); box(7,8,10,8,1); line(7,11,17,11); }
            case SORT -> { line(7,20,7,4); line(3,8,7,4,11,8); line(17,4,17,20); line(13,16,17,20,21,16); }
            case PATTERN -> { line(5,3,15,3,20,8,20,21,5,21,5,3); line(15,3,15,8,20,8);
                for (int x : new int[]{8,13}) for (int y : new int[]{10,15}) fill(x,y,3,3,.5); }
            case STEPS -> { line(6,6,6,18); ring(6,5,2.4); ring(6,19,2.4); dot(6,12,2.7); line(13,5,21,5); line(13,12,18,12); line(13,19,21,19); }
            case MATERIALS -> { line(3,8,12,3,21,8,12,13,3,8); line(3,12,12,17,21,12); line(3,16,12,21,21,16); }
            case ERROR -> { ring(12,12,9); line(12,7,12,13); dot(12,17,1.4); }
            case INFO -> { ring(12,12,9); dot(12,7,1.3); line(10,11,12,11,12,16); line(10,16,14,16); }
            case ITEM -> { line(3,8,8,3,20,3,20,15,15,20,3,20,3,8,15,8,20,3); line(15,8,15,20); }
            case EYE -> {
                var p = new Path2D.Double(); p.moveTo(2,12); p.curveTo(8,2,16,2,22,12);
                p.curveTo(16,22,8,22,2,12); pen.draw(p); ring(12,12,3.2);
            }
            case MACHINE -> { box(3,3,18,18,2); ring(12,11,4.5); line(12,11,14,9); line(7,18,17,18); }
            case MULTIBLOCK -> {
                for (int x : new int[]{3,13}) for (int y : new int[]{3,13}) box(x,y,7.5,7.5,1);
                dot(16.75,6.75,1.7);
            }
            case STEAM -> {
                for (int x : new int[]{6,12,18}) {
                    var p = new Path2D.Double(); p.moveTo(x,16); p.curveTo(x+6,10,x-5,9,x,3); pen.draw(p);
                }
                line(4,20,20,20);
            }
            case FURNACE -> { box(3,3,18,18,2); line(4,9,20,9); line(8,6,16,6); line(8,17,8,15,12,12,16,15,16,17,8,17); }
            case CRAFT_TABLE -> { box(3,4,18,9,1.5); line(9,4,9,13); line(15,4,15,13); line(3,8.5,21,8.5); line(5,13,5,21); line(19,13,19,21); }
            case TANK -> { box(6,4,12,17,3); line(9,2,15,2); line(7,14,10,12,14,14,17,12); line(7,17,17,17); }
            case DRAWER -> { box(3,3,18,18,2); line(3,12,21,12); line(10,7,14,7); line(10,16,14,16); }
            case BARREL -> { box(5,3,14,18,4); line(4,7,20,7); line(4,17,20,17); line(12,7,12,17); }
            case ME_NETWORK -> { box(6,6,12,12,2); box(10,10,4,4,1);
                for (int i=0; i<4; i++) { line(9,3,9,6); line(15,3,15,6); pen.rotate(Math.PI/2,12,12); } }
            case WORK_RANGE -> { corners(); ring(12,12,4); }
            case CLAIM -> { line(5,21,5,3,13,3,15,5,21,5,21,14,15,14,13,12,5,12); }
            case LINE_CONTINUOUS -> { box(2,12,20,7,3.5); dot(6,15.5,1.3); dot(12,15.5,1.3); dot(18,15.5,1.3); box(7,4,10,6,1); }
            case LINE_AREA -> { corners(); line(6,14,10,10,14,14,18,10); }
            case WRENCH -> { line(12,6,15,3,15,8,20,8,21,5,21,10,17,13,13,13,6,21,3,18,11,10,11,7,12,6); }
            case ISLAND -> { box(2,6,20,12,6); dot(8,12,2); line(13,12,17,12); }
            case ROUTE -> { ring(5,6,2.5); ring(19,18,2.5); line(8,6,17,6,20,9,17,12,7,12,4,15,7,18,16,18); }
            case SPEAKER -> { line(3,9,7,9,12,5,12,19,7,15,3,15,3,9); arc(12,12,5,-43,86); arc(12,12,9,-45,90); }
            case KEYBOARD -> {
                box(2,5,20,14,2);
                for (int x = 6; x <= 18; x += 4) { dot(x,9,1); dot(x,12.5,1); }
                line(8,16,16,16);
            }
            case SERVER -> { box(3,3,18,7,2); box(3,14,18,7,2); dot(7,6.5,1.4); dot(7,17.5,1.4); line(14,6.5,17,6.5); line(14,17.5,17,17.5); }
            case FPS -> { line(3,4,3,20,21,20); line(6,14,11,9,14,12,21,4); }
            case PING -> { arc(12,20,16,55,70); arc(12,20,11,55,70); arc(12,20,6,55,70); dot(12,19,1.8); }
            case MODE_INTERACT -> line(4,3,20,11,13,13,18,20,15,22,10,15,6,19,4,3);
            case MODE_LINK -> chain();
            case MODE_FUNNEL -> { line(3,3,21,3,19,10,13,14,13,20,8,20,8,14,5,10,3,3); line(5,9,19,9); }
            case PROJECTION -> { cube(); line(12,3,12,6); line(7,15,9,14); line(17,15,15,14); }
            case CULL -> { arc(12,12,8,45,180); arc(12,12,8,225,180); line(4,4,20,20); line(12,6,18,12); line(6,12,12,18); }
            case DEMOLISH -> { line(3,20,13,10); line(7,6,11,2,22,13,18,17,7,6); line(15,19,20,19); }
            case REGION -> { box(3,3,18,18,1); for (int x : new int[]{3,21}) for (int y : new int[]{3,21}) fill(x-2,y-2,4,4,1); }
            case NAVIGATE -> { ring(12,12,9.5); line(16,8,13.5,13.5,8,16,10.5,10.5,16,8); }
            case CHUNK_VIEW -> { box(3,3,18,18,1); line(9,3,9,21); line(15,3,15,21); line(3,9,21,9); line(3,15,21,15); fill(9,9,6,6,0); }
            case DEVELOPER -> { line(7,6,2,12,7,18); line(17,6,22,12,17,18); line(14,4,10,20); }
            case FILTER_BLOCK -> { line(3,4,21,4,14,12,14,15,10,17,10,12,3,4); line(5,21,19,21); }
            case GUIDE -> { line(12,6,7,4,3,4,3,18,7,18,12,20,17,18,21,18,21,4,17,4,12,6,12,20); }
            case OPERATING_MODE -> { line(3,7,6,7); ring(9,7,3); line(12,7,21,7); line(3,17,12,17); ring(15,17,3); line(18,17,21,17); }
            case QUEST_DETECT -> { corners(); line(7,12,11,16,18,8); }
            case QUICK_BUILD -> { line(3,13,11,5,19,13); line(6,11,6,20,12,20); line(19,12,15,17,20,17,16,22); }
            case ULTIMINE -> { line(3,20,16,7); arc(7,17,14,14,63); line(4,9,7,6); line(15,20,20,15); }
            case SHAPE_SINGLE -> { box(5,5,14,14,1); dot(12,12,2); }
            case SHAPE_LINE -> { line(5,19,19,5); dot(5,19,3); dot(19,5,3); }
            case SHAPE_WALL -> { box(3,5,18,14,1); line(3,12,21,12); line(9,5,9,12); line(15,12,15,19); }
            case SHAPE_SURFACE -> { line(2,12,12,6,22,12,12,18,2,12); line(7,9,17,15); line(7,15,17,9); }
            case SHAPE_BOX -> { cube(); line(3,17,12,13,21,17); }
            case SHAPE_ROUND -> pen.draw(new Ellipse2D.Double(2.5,6.5,19,11));
            case SHAPE_CYLINDER -> { pen.draw(new Ellipse2D.Double(4,3,16,7)); line(4,7,4,17); line(20,7,20,17); pen.draw(new Arc2D.Double(4,13,16,8,180,180,Arc2D.OPEN)); }
            case SHAPE_BALL -> { ring(12,12,9.5); pen.draw(new Ellipse2D.Double(3,8,18,8)); pen.draw(new Ellipse2D.Double(8,3,8,18)); }
            case SHAPE_CHAIN -> { line(4,19,12,12,20,5); for(int i=0;i<3;i++) ring(4+8*i,19-7*i,2.5); }
            case SHAPE_STAIR -> line(3,20,3,15,9,15,9,9,15,9,15,3,21,3,21,20,3,20);
            case SHAPE_TREE_FELL -> { line(12,3,5,11,9,11,4,17,20,17,15,11,19,11,12,3); line(12,17,12,21); }
            case SHAPE_FILL_LAKE -> { line(3,14,7,17,12,14,17,17,21,14); line(4,20,20,20); line(12,3,12,11); line(8,7,12,11,16,7); }
            case SHAPE_FILL_CAVE -> { line(3,20,4,8,11,3,18,6,21,20,3,20); line(9,20,12,11,16,20); }
        }
    }
}
