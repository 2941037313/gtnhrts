package com.gtnhrts.crops;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.recipe.ItemKey;

import java.util.Objects;

/**
 * Player-designated rectangular 2D+Y CropsNH farm zone ("杂交位置我自己定").
 *
 * <p>Coordinate convention:
 * <ul>
 *   <li>{@code y}: Crop-stick &amp; player feet Y level (blocks {@code y..y+1} are cleared to air).</li>
 *   <li>{@code y - 1}: Soil layer ({@code minecraft:farmland} + optimal hydrated water pits).</li>
 *   <li>{@code y - 2}: Optional under-soil environment block layer (e.g. Iron/Ore/Sand required by special CropsNH crops).</li>
 * </ul>
 * The auto-farm builder and {@link CropsNhAutoController} strictly operate ONLY inside the player's designated bounds
 * and never modify or dig blocks outside this zone.</p>
 */
public final class CropsFarmZone {
    public final String id;
    public final String name;
    public final int minX;
    public final int maxX;
    /** Crop / player feet Y level. Soil / farmland / water sits at {@code y - 1}. */
    public final int y;
    public final int minZ;
    public final int maxZ;
    /** Optional block required beneath every farmland tile at {@code y - 2} (null for normal crops). */
    public final ItemKey underSoilBlock;

    public CropsFarmZone(String id, String name, int x1, int z1, int x2, int z2, int cropY, ItemKey underSoilBlock) {
        this.id = Objects.requireNonNull(id, "id").trim();
        this.name = (name == null || name.trim().isEmpty()) ? this.id : name.trim();
        this.minX = Math.min(x1, x2);
        this.maxX = Math.max(x1, x2);
        this.y = cropY;
        this.minZ = Math.min(z1, z2);
        this.maxZ = Math.max(z1, z2);
        this.underSoilBlock = underSoilBlock;
    }

    /** Convenience factory creating a centered square farm zone of odd size (e.g. 3x3, 5x5, 7x7, 9x9) around {@code center}. */
    public static CropsFarmZone centeredSquare(String id, String name, BlockPos3 center, int halfRadius, ItemKey underSoilBlock) {
        int r = Math.max(1, halfRadius);
        return new CropsFarmZone(id, name,
                center.x - r, center.z - r,
                center.x + r, center.z + r,
                center.y, underSoilBlock);
    }

    public int widthX() {
        return maxX - minX + 1;
    }

    public int lengthZ() {
        return maxZ - minZ + 1;
    }

    public int area() {
        return widthX() * lengthZ();
    }

    public int soilY() {
        return y - 1;
    }

    public int underSoilY() {
        return y - 2;
    }

    /** Valid CropsNH cross-breeding zone requires at least 3x3 footprint and Y >= 3. */
    public boolean isValid() {
        return !id.isEmpty() && widthX() >= 3 && lengthZ() >= 3 && y >= 3 && y <= 250;
    }

    public BlockPos3 centerPos() {
        return new BlockPos3((minX + maxX) / 2, y, (minZ + maxZ) / 2);
    }

    public boolean containsXZ(int x, int z) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    public boolean containsCropPos(BlockPos3 pos) {
        return pos != null && pos.y == y && containsXZ(pos.x, pos.z);
    }

    public boolean containsSoilPos(BlockPos3 pos) {
        return pos != null && pos.y == soilY() && containsXZ(pos.x, pos.z);
    }

    @Override
    public String toString() {
        return name + " [" + minX + ".." + maxX + ", y=" + y + ", " + minZ + ".." + maxZ + "]"
                + " (" + widthX() + "x" + lengthZ() + ")"
                + (underSoilBlock != null ? (" under=" + underSoilBlock.canonicalKey()) : "");
    }
}
