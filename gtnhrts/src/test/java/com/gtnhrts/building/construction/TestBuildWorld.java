package com.gtnhrts.building.construction;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 纯内存的 {@link BuildWorldView} 测试替身：方块类型 + 玩家占位 + 是否加载。 */
final class TestBuildWorld implements BuildWorldView {
    enum Kind {
        SOLID,
        COVER,
        LIQUID,
        BEDROCK,
        CHEST,
        PROTECTED
    }

    private record Pos(int x, int y, int z) {
    }

    private final Map<Pos, Kind> blocks = new HashMap<>();
    private final Set<Pos> players = new HashSet<>();
    /** 额外标记为「受保护」的位置（可与空气/方块类型独立，模拟黑名单里的空气格）。 */
    private final Set<Pos> protectedCells = new HashSet<>();
    private boolean loaded = true;

    TestBuildWorld put(int x, int y, int z, Kind kind) {
        blocks.put(new Pos(x, y, z), kind);
        return this;
    }

    TestBuildWorld solid(int x, int y, int z) {
        return put(x, y, z, Kind.SOLID);
    }

    TestBuildWorld cover(int x, int y, int z) {
        return put(x, y, z, Kind.COVER);
    }

    TestBuildWorld liquid(int x, int y, int z) {
        return put(x, y, z, Kind.LIQUID);
    }

    TestBuildWorld bedrock(int x, int y, int z) {
        return put(x, y, z, Kind.BEDROCK);
    }

    TestBuildWorld chest(int x, int y, int z) {
        return put(x, y, z, Kind.CHEST);
    }

    TestBuildWorld protectedAt(int x, int y, int z) {
        return put(x, y, z, Kind.PROTECTED);
    }

    /** 标记该位置受保护（保持其方块类型不变；例如空气格仍可被 isProtected 判为 true）。 */
    TestBuildWorld protect(int x, int y, int z) {
        protectedCells.add(new Pos(x, y, z));
        return this;
    }

    TestBuildWorld remove(int x, int y, int z) {
        blocks.remove(new Pos(x, y, z));
        return this;
    }

    TestBuildWorld player(int x, int y, int z) {
        players.add(new Pos(x, y, z));
        return this;
    }

    TestBuildWorld noPlayer(int x, int y, int z) {
        players.remove(new Pos(x, y, z));
        return this;
    }

    TestBuildWorld loaded(boolean loaded) {
        this.loaded = loaded;
        return this;
    }

    /** 以指定高度铺满一块 solid 地面（不含空气列）。 */
    TestBuildWorld floor(int minX, int maxX, int minZ, int maxZ, int y) {
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                solid(x, y, z);
            }
        }
        return this;
    }

    Kind kind(int x, int y, int z) {
        return blocks.get(new Pos(x, y, z));
    }

    @Override
    public boolean isLoaded(int x, int y, int z) {
        return loaded;
    }

    @Override
    public boolean isAir(int x, int y, int z) {
        return kind(x, y, z) == null;
    }

    @Override
    public boolean isLiquid(int x, int y, int z) {
        return kind(x, y, z) == Kind.LIQUID;
    }

    @Override
    public boolean isReplaceable(int x, int y, int z) {
        Kind k = kind(x, y, z);
        return k == null || k == Kind.COVER;
    }

    @Override
    public boolean isClearableCover(int x, int y, int z) {
        return kind(x, y, z) == Kind.COVER;
    }

    @Override
    public boolean isSolidSupport(int x, int y, int z) {
        Kind k = kind(x, y, z);
        return k != null && k != Kind.LIQUID && k != Kind.COVER;
    }

    @Override
    public boolean isUnbreakable(int x, int y, int z) {
        return kind(x, y, z) == Kind.BEDROCK;
    }

    @Override
    public boolean hasTileEntity(int x, int y, int z) {
        return kind(x, y, z) == Kind.CHEST;
    }

    @Override
    public boolean isProtected(int x, int y, int z) {
        return kind(x, y, z) == Kind.PROTECTED || protectedCells.contains(new Pos(x, y, z));
    }

    @Override
    public boolean isPlayerAt(int x, int y, int z) {
        return players.contains(new Pos(x, y, z));
    }
}
