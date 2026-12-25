package com.gtnhrts.rts.architect.select;

import java.util.Objects;

/** X/Z footprint plus a base/current layer and explicit LayerSelection; Y comes from world layers. */
public record SelectionRegion(int minX, int maxX, int minZ, int maxZ, int baseY, LayerSelection layers) {
    public SelectionRegion {
        if (minX > maxX || minZ > maxZ) {
            throw new IllegalArgumentException("invalid region footprint");
        }
        Objects.requireNonNull(layers, "layers");
    }

    public static SelectionRegion first(GridPosHit hit, LayerSelection layers) {
        return new SelectionRegion(hit.x(), hit.x(), hit.z(), hit.z(), hit.y(), layers);
    }

    public SelectionRegion withFootprint(int x1, int x2, int z1, int z2, int y, LayerSelection nextLayers) {
        return new SelectionRegion(Math.min(x1, x2), Math.max(x1, x2), Math.min(z1, z2), Math.max(z1, z2), y,
                nextLayers);
    }

    public int widthX() {
        return maxX - minX + 1;
    }

    public int widthZ() {
        return maxZ - minZ + 1;
    }

    /** Pure coordinate pair helper for region footprint growth. */
    public record GridPosHit(int x, int y, int z) {
    }

    public GridPosHit firstCorner() {
        return new GridPosHit(minX, baseY, minZ);
    }

    public GridPosHit oppositeCorner() {
        return new GridPosHit(maxX, baseY, maxZ);
    }
}
