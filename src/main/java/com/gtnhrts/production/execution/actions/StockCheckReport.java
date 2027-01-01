package com.gtnhrts.production.execution.actions;

import com.gtnhrts.FailureLog;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationRegistry.StorageEvidence;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 一次盘点中每个物理容器只记一行。结果仅供展示，不参与扣料或确认点击。 */
public final class StockCheckReport {
    public enum Result {
        SYNCED("已同步", "Synced"), UPDATED("已刷新", "Updated"), PARTIAL("部分更新", "Partial"),
        KEPT("沿用记录", "Kept"), UNKNOWN("未读到", "Unknown");

        private final String zh, en;
        Result(String zh, String en) { this.zh = zh; this.en = en; }
        public String label() { return zhEn(zh, en); }
    }

    public record Entry(BlockPos3 pos, String name, Result result, String source, String reason) {}
    private final List<Entry> entries = new ArrayList<>();
    private final int[] counts = new int[Result.values().length];
    private final java.lang.ref.WeakReference<net.minecraft.world.World> world;
    private final java.lang.ref.WeakReference<net.minecraft.entity.player.EntityPlayer> player;

    public StockCheckReport(Minecraft mc) {
        world = new java.lang.ref.WeakReference<>(mc.theWorld);
        player = new java.lang.ref.WeakReference<>(mc.thePlayer);
    }

    public boolean current(Minecraft mc) {
        return mc != null && mc.theWorld != null && mc.theWorld == world.get() && mc.thePlayer == player.get();
    }

    public List<Entry> entries() { return List.copyOf(entries); }

    public String summary() {
        var parts = new ArrayList<String>();
        for (var result : Result.values()) {
            int count = counts[result.ordinal()];
            if (count > 0) parts.add(result.label() + " " + count);
        }
        return parts.isEmpty() ? zhEn("没有可检查的仓储", "No accessible storage") : String.join(" · ", parts);
    }

    public void currentStock(WorldStation station) {
        var evidence = StationRegistry.get().storageEvidence(station.pos);
        add(station, evidence, evidence, false, "current");
    }

    static Result classify(StorageEvidence before, StorageEvidence after, boolean read, boolean current) {
        if (after == null || after.confidence() == StationRegistry.Confidence.UNKNOWN
                || after.confidence() == StationRegistry.Confidence.CONFLICT) return Result.UNKNOWN;
        if (current || "SYNCED".equals(after.source()) && after.confidence() == StationRegistry.Confidence.CONFIRMED)
            return Result.SYNCED;
        if (read || before == null || after.observedMs() > before.observedMs())
            return after.complete() ? Result.UPDATED : Result.PARTIAL;
        return Result.KEPT;
    }

    void add(WorldStation station, StorageEvidence before, StorageEvidence after, boolean read, String reason) {
        Result result = classify(before, after, read, "current".equals(reason));
        String source = after == null ? "" : after.source();
        entries.add(new Entry(station.pos, station.displayName, result, source, reason));
        counts[result.ordinal()]++;
        log(station, before, after, result, reason);
    }

    static void log(WorldStation station, StorageEvidence before, StorageEvidence after, Result result, String reason) {
        FailureLog.event("库存检查 " + station.displayName + "@" + station.pos + " 结果=" + result
                + " 方式/回包=" + reason + " 原读数=" + reading(before) + " 当前=" + reading(after)
                + " " + StationRegistry.get().stockDigest(station.pos));
    }

    private static String reading(StorageEvidence value) {
        return value == null ? "-" : value.source() + "/" + value.confidence() + "/" + value.observedMs();
    }
}
