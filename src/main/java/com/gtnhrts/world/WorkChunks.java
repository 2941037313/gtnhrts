package com.gtnhrts.world;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 单个存档和维度的不可变水平工作范围。认领模式使用 ServerUtilities 的最新领地快照。 */
public final class WorkChunks {
    public record Cell(int x, int z) {
        public static final int LIMIT = 30_000_000 >> 4;
        public static Cell at(BlockPos3 p) { return new Cell(p.x >> 4, p.z >> 4); }
        public int blockX() { return x << 4; }
        public int blockZ() { return z << 4; }
        public boolean valid() { return x >= -LIMIT && x < LIMIT && z >= -LIMIT && z < LIMIT; }
    }

    private final WorkRange follow;
    private final BlockPos3 origin;
    private final Set<Cell> claims;
    private final List<Cell> ordered;

    private WorkChunks(WorkRange follow, BlockPos3 origin, Collection<Cell> cells) {
        this.follow = Objects.requireNonNull(follow);
        this.origin = origin;
        claims = cells == null ? null : Set.copyOf(cells);
        ordered = claims == null ? List.of() : claims.stream()
                .sorted(Comparator.comparingInt(Cell::x).thenComparingInt(Cell::z)).toList();
    }

    public static WorkChunks following(WorkRange follow) { return new WorkChunks(follow, null, null); }

    static WorkChunks forSession(WorkRange follow, boolean requireClaims) {
        return new WorkChunks(follow, null, requireClaims ? Set.of() : null);
    }

    /** 固定本轮生产的扫描中心。null 的查询只核对静态限制，不能因生产中的走位改变语义。 */
    WorkChunks duringProduction(BlockPos3 start) {
        return usesClaims() || origin != null ? this : new WorkChunks(follow, Objects.requireNonNull(start), null);
    }

    WorkChunks afterProduction() { return origin == null ? this : following(follow); }
    WorkChunks resized(WorkRange range) { return usesClaims() ? this : new WorkChunks(range, origin, null); }
    public BlockPos3 productionOrigin() { return origin; }
    public BlockPos3 center(BlockPos3 feet) { return feet == null || origin == null ? feet : origin; }

    /** 零个已确认的认领区块就是空范围。不能退回到附近扫描。 */
    public WorkChunks withClaims(Set<Cell> cells) {
        if (cells.stream().anyMatch(c -> !c.valid())) throw new IllegalArgumentException("Invalid claim");
        return cells.equals(claims) ? this : new WorkChunks(follow, null, cells);
    }

    public boolean usesClaims() { return claims != null; }
    public int size() { return usesClaims() ? ordered.size() : follow.side * follow.side; }
    public WorkRange followRange() { return follow; }

    public boolean contains(BlockPos3 feet, BlockPos3 pos) {
        return usesClaims() ? pos != null && claims.contains(Cell.at(pos)) : follow.contains(center(feet), pos);
    }

    /** 直接枚举区块。相隔很远的领地不会触发中间空白区域的扫描。 */
    public List<Cell> cells(BlockPos3 feet) {
        if (usesClaims()) return ordered;
        var result = new ArrayList<Cell>(size());
        BlockPos3 center = center(feet);
        int startX = follow.firstBlock(center.x) >> 4;
        int startZ = follow.firstBlock(center.z) >> 4;
        for (int x = startX; x < startX + follow.side; x++) {
            for (int z = startZ; z < startZ + follow.side; z++) {
                var cell = new Cell(x, z);
                if (cell.valid()) result.add(cell);
            }
        }
        return List.copyOf(result);
    }
}
