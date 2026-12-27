package com.gtnhrts.ui.glass;

import com.google.gson.JsonParser;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.IndexColorModel;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;

/**
 * Reads the original CozyUI+ bitmap providers without installing a global Minecraft font.
 * Only the Latin and common Chinese sheets are included. Missing glyphs use the normal fallback.
 */
final class CozyGlyphs {
    private static final String ROOT = "/assets/gtnhrts/textures/cozy/font/";
    private static final Set<String> PAGES = Set.of("mcsans_05_001.png", "mcsans_05_004.png",
            "mcsans_05_005.png", "mcsans_05_006.png");
    private static final IndexColorModel ALPHA = alphaPalette();
    private static final Cell[] CELLS = readProviders();

    private CozyGlyphs() {}

    private static final class Numbers {
        // Original Overflowing Bars sheet. Only the first row contains digits, spaced by 20 texels.
        static final BufferedImage IMAGE = load();

        private static BufferedImage load() {
            try (var in = CozyGlyphs.class.getResourceAsStream(ROOT + "tiny_numbers.png")) {
                if (in == null) return null;
                var image = ImageIO.read(in);
                if (image == null || image.getWidth() < 192 || image.getHeight() < 20) return null;
                var row = new BufferedImage(192, 20, BufferedImage.TYPE_INT_ARGB);
                row.setRGB(0, 0, 192, 20, image.getRGB(0, 0, 192, 20, null, 0, 192), 0, 192);
                return row;
            } catch (IOException | RuntimeException ignored) {
                return null;
            }
        }
    }

    static boolean hasSmallDigit(char c) {
        return c >= '0' && c <= '9' && Numbers.IMAGE != null;
    }

    static int digitWidth(int size) {
        return Math.max(1, Math.round(size * 0.48f));
    }

    static void drawDigit(Graphics2D g, char c, int x, int y, int size, int height) {
        int sx = (c - '0') * 20;
        int h = Math.round(size * .8f);
        int top = y + (height - h) / 2;
        g.drawImage(Numbers.IMAGE, x, top, x + digitWidth(size), top + h, sx, 0, sx + 12, 20, null);
    }

    private static IndexColorModel alphaPalette() {
        byte[] white = new byte[256], alpha = new byte[256];
        Arrays.fill(white, (byte) 255);
        for (int i = 2; i < 256; i++) alpha[i] = (byte) i;
        return new IndexColorModel(8, 256, white, white, white, alpha);
    }

    static Cell cell(char c) {
        Cell cell = CELLS[c];
        return cell != null && cell.sheet.image() != null ? cell : null;
    }

    static void prewarm() {
        // Trigger each lazy decode on the CPU worker instead of the first frame of a theme change.
        for (char c : "0库存物锭".toCharArray()) cell(c);
        hasSmallDigit('0');
    }

    private static Cell[] readProviders() {
        Cell[] cells = new Cell[Character.MAX_VALUE + 1];
        try (var data = CozyGlyphs.class.getResourceAsStream(ROOT + "default.json")) {
            if (data == null) return cells;
            var json = new JsonParser().parse(new InputStreamReader(data, StandardCharsets.UTF_8));
            for (var element : json.getAsJsonObject().getAsJsonArray("providers")) {
                var provider = element.getAsJsonObject();
                String id = provider.get("file").getAsString();
                String name = id.substring(id.lastIndexOf('/') + 1);
                if (!PAGES.contains(name)) continue;
                var rows = provider.getAsJsonArray("chars");
                int columns = rows.get(0).getAsString().length();
                Sheet sheet = new Sheet(name, columns, rows.size(), provider.get("height").getAsInt(),
                        provider.get("ascent").getAsInt());
                for (int y = 0; y < rows.size(); y++) {
                    String row = rows.get(y).getAsString();
                    if (row.length() != columns) continue;
                    for (int x = 0; x < columns; x++) {
                        char c = row.charAt(x);
                        if (c != 0 && cells[c] == null) cells[c] = new Cell(sheet, x, y);
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // A missing or incomplete optional sheet must not suppress system/Unicode fallback.
        }
        return cells;
    }

    private static final class Sheet {
        final String file;
        final int columns, rows, height, ascent;
        private volatile boolean loaded;
        private BufferedImage mask;

        Sheet(String file, int columns, int rows, int height, int ascent) {
            this.file = file;
            this.columns = columns;
            this.rows = rows;
            this.height = height;
            this.ascent = ascent;
        }

        BufferedImage image() {
            if (!loaded) load();
            return mask;
        }

        private synchronized void load() {
            if (loaded) return;
            try (var in = CozyGlyphs.class.getResourceAsStream(ROOT + file)) {
                if (in == null) return;
                BufferedImage source = ImageIO.read(in);
                if (source == null || source.getWidth() != columns * 36 || source.getHeight() != rows * height * 4) return;
                // White glyphs use only coverage. Retain one byte per texel instead of four.
                int w = source.getWidth(), h = source.getHeight();
                BufferedImage result = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_INDEXED, ALPHA);
                byte[] alpha = ((DataBufferByte) result.getRaster().getDataBuffer()).getData();
                int[] row = new int[w];
                for (int y = 0; y < h; y++) {
                    source.getRGB(0, y, w, 1, row, 0, w);
                    for (int x = 0; x < w; x++) alpha[y * w + x] = (byte) (row[x] >>> 24);
                }
                mask = result;
            } catch (IOException | RuntimeException ignored) {
                mask = null;
            } finally {
                loaded = true;
            }
        }
    }

    static final class Cell {
        private final Sheet sheet;
        private final int sx, sy;
        private volatile int advance;

        private Cell(Sheet sheet, int column, int row) {
            this.sheet = sheet;
            this.sx = column * 36;
            this.sy = row * sheet.height * 4;
        }

        int advance(int size, boolean mono) {
            if (sheet.height == 9) return size;
            if (mono) return Math.round(size * 0.6f);
            int cached = advance;
            if (cached == 0) {
                BufferedImage image = sheet.image();
                // The pack uses alpha=1 markers to reserve side bearings. Count them for metrics only.
                byte[] data = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
                int w = image.getWidth();
                scan: for (int x = 35; x >= 0; x--) {
                    for (int y = 0; y < sheet.height * 4; y++) {
                        if (data[(sy + y) * w + sx + x] != 0) {
                            cached = x + 1;
                            break scan;
                        }
                    }
                }
                advance = cached = Math.max(1, cached);
            }
            return Math.max(2, Math.round((cached + 4) * size / 36f));
        }

        void draw(Graphics2D target, int x, int y, int size, int lineHeight) {
            // The 48px Latin sheet has a taller em but shares its baseline with 36px Chinese cells.
            int top = y + (lineHeight - size) / 2 + Math.round((8 - sheet.ascent) * size / 9f);
            int bottom = top + Math.round(size * sheet.height / 9f);
            target.drawImage(sheet.image(), x, top, x + size, bottom,
                    sx, sy, sx + 36, sy + sheet.height * 4, null);
        }
    }
}
