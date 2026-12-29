package com.rtsforeman.telemetry;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * Read-only access to JourneyMap's rendered region tiles on disk.
 *
 * <p>JourneyMap 5.2 writes 512x512 PNG tiles per 512x512-block region under
 * {@code journeymap/data/sp/<save>/DIM<dim>/<layer>/<rx>,<rz>.png}
 * (multiplayer: {@code data/mp/<host>/...}). Tile pixel (px,py) maps to world
 * (rx*512+px, rz*512+py).</p>
 */
public final class JourneyMapStore {

    private static final Pattern TILE_NAME = Pattern.compile("^(-?\\d+),(-?\\d+)\\.png$");
    private static final Pattern LAYER_NAME = Pattern.compile("^[A-Za-z0-9_]{1,32}$");

    private static volatile File dataRoot;
    private static volatile int currentDim = Integer.MIN_VALUE;

    private JourneyMapStore() {}

    public static void setContext(File minecraftDir, int dim) {
        if (minecraftDir == null) return;
        File data = new File(new File(minecraftDir, "journeymap"), "data");
        if (!data.equals(dataRoot)) dataRoot = data;
        currentDim = dim;
    }

    public static int currentDim() {
        return currentDim;
    }

    /** Finds the most recently modified JourneyMap world folder for this dimension. */
    private static File resolveWorldDir(int dim) {
        File data = dataRoot;
        if (data == null || !data.isDirectory()) return null;
        File best = null;
        long bestTime = Long.MIN_VALUE;
        for (String kind : new String[] { "sp", "mp" }) {
            File k = new File(data, kind);
            File[] worlds = k.listFiles();
            if (worlds == null) continue;
            for (File w : worlds) {
                if (w == null || !w.isDirectory()) continue;
                File d = new File(w, "DIM" + dim);
                if (!d.isDirectory()) continue;
                long t = latestTileTime(d);
                if (t > bestTime) {
                    bestTime = t;
                    best = d;
                }
            }
        }
        return best;
    }

    private static long latestTileTime(File dimDir) {
        long best = dimDir.lastModified();
        File[] layers = dimDir.listFiles();
        if (layers == null) return best;
        for (File l : layers) {
            if (l == null || !l.isDirectory()) continue;
            File[] files = l.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (f.isFile() && TILE_NAME.matcher(f.getName())
                    .matches()) {
                    if (f.lastModified() > best) best = f.lastModified();
                }
            }
        }
        return best;
    }

    public static JsonObject tilesJson(String layer) {
        if (layer == null || !LAYER_NAME.matcher(layer)
            .matches()) layer = "day";
        JsonObject out = new JsonObject();
        out.addProperty("dim", currentDim);
        out.addProperty("layer", layer);
        JsonArray tiles = new JsonArray();
        JsonArray layers = new JsonArray();
        File dimDir = resolveWorldDir(currentDim);
        out.addProperty("available", dimDir != null);
        if (dimDir != null) {
            File[] dirs = dimDir.listFiles();
            if (dirs != null) {
                for (File d : dirs) {
                    if (d != null && d.isDirectory() && LAYER_NAME.matcher(d.getName())
                        .matches()) {
                        layers.add(new JsonPrimitive(d.getName()));
                    }
                }
            }
            File layerDir = new File(dimDir, layer);
            File[] files = layerDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f == null || !f.isFile()) continue;
                    Matcher m = TILE_NAME.matcher(f.getName());
                    if (!m.matches()) continue;
                    JsonObject t = new JsonObject();
                    t.addProperty("rx", Integer.parseInt(m.group(1)));
                    t.addProperty("rz", Integer.parseInt(m.group(2)));
                    t.addProperty(
                        "url",
                        "/rtsforeman/v1/map/tile?dim=" + currentDim
                            + "&layer="
                            + layer
                            + "&rx="
                            + m.group(1)
                            + "&rz="
                            + m.group(2));
                    tiles.add(t);
                }
            }
        }
        List<String> sortedLayers = new ArrayList<>();
        for (int i = 0; i < layers.size(); i++) sortedLayers.add(layers.get(i).getAsString());
        sortedLayers.sort(Comparator.naturalOrder());
        JsonArray ls = new JsonArray();
        for (String s : sortedLayers) ls.add(new JsonPrimitive(s));
        out.add("layers", ls);
        out.add("tiles", tiles);
        return out;
    }

    /** Returns the PNG bytes for one tile, or null when unavailable. Caller validates parameters. */
    public static byte[] readTile(int dim, String layer, int rx, int rz) throws IOException {
        if (layer == null || !LAYER_NAME.matcher(layer)
            .matches()) return null;
        File dimDir = resolveWorldDir(dim);
        if (dimDir == null) return null;
        File layerDir = new File(dimDir, layer);
        if (!layerDir.isDirectory()) return null;
        File file = new File(layerDir, rx + "," + rz + ".png");
        if (!file.isFile()) return null;
        String base = layerDir.getCanonicalPath() + File.separator;
        if (!file.getCanonicalPath()
            .startsWith(base)) return null;
        return Files.readAllBytes(file.toPath());
    }
}
