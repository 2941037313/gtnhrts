package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;

import java.util.Objects;

/** 库存的来源和物理归属。重新读盘、读取渲染缓存都不是一次新的开箱观测。 */
record StorageObservation(Source source, String tile, BlockPos3 partner, boolean restored,
                          boolean complete, TankAmount tankAmount) {
    /** 记录单一储罐的实际升数，仅用于详情，不改变参与规划的限额。 */
    record TankAmount(ItemKey fluid, int amount) {}

    /** complete 仅说明本次读数是否完整，供详情判空。 */
    StorageObservation(Source source, String tile, BlockPos3 partner, boolean restored) {
        this(source, tile, partner, restored, true, null);
    }

    enum Source { WINDOW, SYNCED, HOLO, TILE, LEGACY, LOCAL, WAILA, MTEGUI }

    /** 展示用的精确升数、完整性只影响存盘，不改变可规划的数量。 */
    boolean sameCacheSource(StorageObservation previous) {
        return previous != null && source == previous.source && restored == previous.restored
                && Objects.equals(tile, previous.tile) && Objects.equals(partner, previous.partner);
    }

    // 仅决定显式巡查是否需要再开一次。旧库存仍可用于规划、选路和到箱复核。
    private static final long INSPECTION_INTERVAL_MS = 60_000L;
    static final long LOCAL_INTERVAL_MS = 5_000L;

    StorageObservation historical() {
        return new StorageObservation(source, tile, partner, true, complete, tankAmount);
    }

    boolean expired(long timestamp, long now) {
        return restored || stale(timestamp, now, source == Source.LOCAL ? LOCAL_INTERVAL_MS : INSPECTION_INTERVAL_MS);
    }

    boolean needsInspection(long timestamp, long now) {
        return !complete && source != Source.SYNCED || source == Source.TILE || source == Source.LEGACY
                || expired(timestamp, now);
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
        return source == Source.TILE || incoming == Source.HOLO && source == Source.HOLO
                || source == Source.WAILA && (incoming == Source.HOLO || incoming == Source.WAILA);
    }

    /** 主动请求有发出时间，且回包时已核对箱子和窗口版本。渲染缓存只能刷新旧记录。 */
    boolean acceptsReading(Source incoming, long previous, long observed) {
        if (observed <= 0 || previous > observed && !restored) return false;
        if (source == Source.SYNCED && !restored) return false;
        if (incoming == Source.WAILA) return source != Source.LOCAL || expired(previous, observed);
        return acceptsPassive(incoming) || expired(previous, observed);
    }
}
