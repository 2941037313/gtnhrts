package com.gtnhrts.client;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.MachineReading;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorkshopObservations;
import com.gtnhrts.world.WorldStation;

import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 现有设备提示和调度记录共用来源说明。所有现场产量都与订单实收分开。 */
public final class ObservationText {
    private ObservationText() {}

    private static String source(String name) {
        return switch (name) {
            case "LOCAL" -> zhEn("单人存档", "Local server");
            case "WAILA" -> "Waila";
            case "HOLO" -> "HoloInventory";
            case "WINDOW" -> zhEn("窗口回执", "Window");
            case "SYNCED" -> zhEn("原生同步", "Native sync");
            default -> zhEn("库存缓存", "Cache");
        };
    }

    public static String storage(BlockPos3 pos) {
        var registry = StationRegistry.get();
        var evidence = pos == null || registry == null ? null : registry.storageEvidence(pos);
        if (evidence == null) return zhEn("库存未知，需核对", "Unknown stock, check needed");
        var reason = switch (evidence.confidence()) {
            case UNKNOWN -> zhEn("库存未知，需核对", "Unknown stock, check needed");
            case CONFLICT -> zhEn("读数冲突，需复核", "Conflicting readings, verify contents");
            case HISTORICAL -> zhEn("上次记录，到箱复核", "Historical stock, verify on arrival");
            case RECENT -> zhEn("仅作找料线索，到箱复核", "Partial reading, verify on arrival");
            case CONFIRMED -> zhEn("最近确认", "Confirmed");
        };
        if (evidence.source().isEmpty()) return reason;
        long age = System.currentTimeMillis() - evidence.observedMs();
        return source(evidence.source()) + " · " + reason + (age >= 0 && evidence.observedMs() > 0
                ? " · " + age / 1000 + zhEn(" 秒前", "s ago") : "");
    }

    public static String tank(BlockPos3 pos) {
        var reading = WorkshopObservations.get().contents(pos);
        if (reading == null) return "";
        if (reading.emptyCapacity() != null) return "\n" + source(reading.source())
                + zhEn(" · 空罐 0 / ", " · Empty tank 0 / ") + reading.emptyCapacity() + " L";
        if (reading.entries().size() != 1 || reading.entries().get(0).capacity() == null) return "";
        var tank = reading.entries().get(0);
        return "\n" + source(reading.source()) + " · " + tank.key().displayName + " " + tank.amount()
                + " / " + tank.capacity() + " L";
    }

    public static String machine(WorldStation station) {
        var observations = WorkshopObservations.get();
        observations.watch(station);
        var sample = observations.sample(station);
        var text = new StringBuilder();
        if (sample != null) {
            var reading = sample.current();
            var work = reading.work();
            text.append('\n').append(source(reading.source().name()));
            if (sample.conflict()) text.append(zhEn(" · 运行信号冲突，待复核", " · Signal mismatch, verify"));
            if (Boolean.FALSE.equals(work.allowed())) text.append(zhEn(" · 已禁用", " · Disabled"));
            if (Boolean.TRUE.equals(work.stuttering())) text.append(zhEn(" · 能源不足", " · Stuttering"));
            if (Boolean.TRUE.equals(work.ventBlocked())) text.append(zhEn(" · 排气受阻", " · Vent blocked"));
            if (Boolean.TRUE.equals(work.outputBlocked())) text.append(zhEn(" · 输出受阻", " · Output blocked"));
            if (sample.stalled()) text.append(zhEn(" · 进度停滞", " · Stalled"));
            if (work.total() != null && work.total() > 0 && work.progress() != null && work.progress() >= 0) {
                text.append(zhEn(" · 本轮 ", " · Cycle ")).append(work.progress()).append('/').append(work.total());
                long eta = sample.remainingTicks(System.currentTimeMillis());
                if (eta > 0) text.append(zhEn(" · 约 ", " · ~")).append((eta + 19) / 20).append(zhEn(" 秒", "s"));
            }
            var power = reading.power();
            if (power.stored() != null && power.capacity() != null && power.capacity() > 0)
                text.append("\n").append(power.stored()).append('/').append(power.capacity()).append(" EU");
            if (power.usage() != null) text.append(" · ").append(power.usage()).append(" EU/t");
            var structure = reading.structure();
            if (Boolean.TRUE.equals(structure.incomplete())) text.append(zhEn(" · 结构不完整", " · Incomplete structure"));
            if (Boolean.TRUE.equals(structure.maintenance())) text.append(zhEn(" · 需维护", " · Needs maintenance"));
            if (structure.maxParallel() != null) text.append(zhEn(" · 并行上限 ", " · Max parallel ")).append(structure.maxParallel());
            if (structure.efficiency() != null) text.append(zhEn(" · 效率 ", " · Efficiency ")).append(structure.efficiency()).append('%');
            append(text, zhEn("输入", "Input"), reading.inputs());
            append(text, zhEn("输出槽", "Output slots"), reading.outputs());
            append(text, zhEn("预计产物", "Expected"), reading.expected());
        }
        int shown = 0;
        for (var group : List.of(station.inputBuses, station.inputHatches, station.outputBuses, station.outputHatches)) {
            for (var pos : group) {
                var bay = observations.contents(pos);
                if (bay == null || bay.entries().isEmpty() && !bay.complete()) continue;
                if (++shown > 4) return text.append("\n…").toString();
                boolean input = group == station.inputBuses || group == station.inputHatches;
                String label = (input ? zhEn("输入仓 ", "Input bay ") : zhEn("输出仓 ", "Output bay ")) + pos;
                if (bay.entries().isEmpty()) text.append('\n').append(label).append(zhEn(" · 空", " · Empty"));
                else append(text, label, bay.entries());
            }
        }
        return text.toString();
    }

    private static void append(StringBuilder text, String label, List<MachineReading.Content> entries) {
        if (entries.isEmpty()) return;
        text.append('\n').append(label);
        for (int i = 0; i < Math.min(3, entries.size()); i++) {
            var entry = entries.get(i);
            text.append(" · ").append(entry.key().displayName).append(' ').append(entry.amount());
            if (entry.capacity() != null) text.append('/').append(entry.capacity());
            if (entry.key().isFluid()) text.append(" L");
        }
        if (entries.size() > 3) text.append(" …");
    }
}
