package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;

import java.util.Objects;

/** 库存的来源和物理归属。重新读盘、读取渲染缓存都不是一次新的开箱观测。 */
record StorageObservation(Source source, String tile, BlockPos3 partner, boolean restored,
                          boolean complete, TankAmount tankAmount) {
    /** 仅和当前读数一起使用，不写进旧版库存缓存，也不改变参与规划的限额。 */
    record TankAmount(ItemKey fluid, int amount) {}

    /** complete 仅说明本次读数是否完整，供详情判空。巡查时机和持久化仍采用原规则。 */
    StorageObservation(Source source, String tile, BlockPos3 partner, boolean restored) {
        this(source, tile, partner, restored, true, null);
    }

    enum Source { WINDOW, SYNCED, HOLO, TILE, LEGACY }

    /** 详情专用的完整性和大罐读数不改变可规划的数量，也不需要重写磁盘缓存。 */
    boolean sameCacheSource(StorageObservation previous) {
        return previous != null && source == previous.source && restored == previous.restored
                && Objects.equals(tile, previous.tile) && Objects.equals(partner, previous.partner);
    }

    // 仅决定显式巡查是否需要再开一次。旧库存仍可用于规划、选路和到箱复核。
    private static final long INSPECTION_INTERVAL_MS = 60_000L;

    boolean needsInspection(long timestamp, long now) {
        if (restored || source == Source.HOLO || source == Source.TILE || source == Source.LEGACY) return true;
        return stale(timestamp, now, INSPECTION_INTERVAL_MS);
    }

    static boolean stale(long timestamp, long now, long age) {
        return timestamp <= 0 || timestamp > now || now - timestamp >= age;
    }

    boolean replaced(String currentTile, BlockPos3 currentPartner) {
        // v4 及更老的文件没有方块和配对信息，无法仅凭缺少字段断定方块已更换。
        return (!tile.isEmpty() && !tile.equals(currentTile))
                || (source != Source.LEGACY && !Objects.equals(partner, currentPartner));
    }

    /** 没有服务端时间的被动来源不能覆盖已开窗或已直接同步的库存（包括已确认的空箱）。 */
    boolean acceptsPassive(Source incoming) {
        return source == Source.TILE || (incoming == Source.HOLO && source == Source.HOLO);
    }
}
