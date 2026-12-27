package com.gtnhrts.ui.screen;

import com.gtnhrts.building.topdown.util.RtsPinyinSearch;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig.Access;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** A tile is either a single address, a machine model and tier, or a confirmed ME network. */
final class DeviceCatalog {
    enum Category {
        SINGLE("单方块", "Single block"), MULTI("多方块", "Multiblock"), STEAM("蒸汽机器", "Steam"),
        BENCH("工作台", "Workbench"), FURNACE("熔炉", "Furnace"), TINKERS("匠魂", "Tinkers"),
        ENDER_IO("Ender IO", "Ender IO"), WATER("蓄水设备", "Water supply"), OTHER("其他", "Other"),
        CHEST("箱子", "Chest"), BARREL("木桶", "Barrel"), DRAWER("抽屉", "Drawer"),
        TANK("储罐", "Tank"), ME("ME 网络", "ME network"), STORAGE("其他仓储", "Other storage");

        private final String zh, en;
        Category(String zh, String en) { this.zh = zh; this.en = en; }
        String label() { return zhEn(zh, en); }

        static Category machine(WorldStation station) {
            return switch (station.type) {
                case GT_SINGLEBLOCK -> station.isBronzeSteam() || station.isHighPressureSteam() ? STEAM : SINGLE;
                case GT_MULTIBLOCK -> MULTI;
                case ENDER_IO -> ENDER_IO;
                case CRAFTING_STATION, NASA_T1_WORKBENCH -> BENCH;
                case VANILLA_FURNACE, RAILCRAFT_COKE_OVEN -> FURNACE;
                case TIC_STENCIL_TABLE, TIC_PART_BUILDER, TIC_TOOL_STATION, TIC_TOOL_FORGE, TIC_SMELTERY,
                        TIC_CASTING_TABLE, TIC_CASTING_BASIN -> TINKERS;
                case WATER_SOURCE -> WATER;
                default -> OTHER;
            };
        }
    }

    enum State { READY, RUNNING, FAULT, RESTRICTED, UNKNOWN, REMOVED }

    record Device(WorldStation station, Category category, Access reason, boolean fetch, boolean deposit,
                  BlockPos3 partner, BlockPos3 network, State state, String alias, StorageContents.FluidPreview fluid,
                  String model, boolean transfersPaused) {
        Device(WorldStation station, Category category, Access reason, boolean fetch, boolean deposit,
               BlockPos3 partner, BlockPos3 network, State state, String alias, StorageContents.FluidPreview fluid) {
            this(station, category, reason, fetch, deposit, partner, network, state, alias, fluid,
                    station.type == StationType.STORAGE ? station.displayName : station.machineId, false);
        }

        Device(WorldStation station, Category category, Access reason, boolean fetch, boolean deposit,
               BlockPos3 partner, BlockPos3 network, State state, String alias) {
            this(station, category, reason, fetch, deposit, partner, network, state, alias, null);
        }

        boolean storage() { return station.type == StationType.STORAGE; }
        boolean removed() { return state == State.REMOVED; }
        int priority() { return state == State.FAULT ? 0 : state == State.RESTRICTED ? 1 : 2; }
        boolean abnormal() { return state == State.FAULT || state == State.RESTRICTED; }
        // A failed structure check blocks use, but the controller was identified and can still be located.
        boolean identified() { return reason != Access.UNKNOWN || station.inspectionFailed(); }
        boolean available() { return storage() ? fetch || deposit : reason == Access.ALLOWED; }
        String name() { return alias.isBlank() ? station.displayName : alias + " · " + station.displayName; }
        boolean at(BlockPos3 pos) { return station.pos.equals(pos) || partner != null && partner.equals(pos); }

        String tier() {
            if (station.blast != null && station.blast.voltage() <= 0) return "";
            if (station.isBronzeSteam()) return zhEn("低压蒸汽", "Steam");
            if (station.isHighPressureSteam()) return zhEn("高压蒸汽", "HP steam");
            if (category != Category.SINGLE && category != Category.MULTI) return "";
            return station.tier >= 0 && station.tier < RtsTheme.GT_TIER_NAMES.length
                    ? RtsTheme.GT_TIER_NAMES[station.tier] : "";
        }

        String key() {
            if (storage()) return network != null ? "me/" + network : "pos/" + station.pos;
            if (!identified()) return "pos/" + station.pos;
            // Different machines may share a recipe map. Conversely, line ownership is per address.
            return station.type + "/" + station.machineId + "/" + tier() + "/"
                    + (station.metaTileId > 0 ? station.metaTileId : station.displayName);
        }
    }

    record Filter(Category category, String model, String tier, String query, boolean issues) {
        Filter(Category category, String model, String tier, String query) { this(category, model, tier, query, false); }
        static final Filter ALL = new Filter(null, "", "", "");
        Filter search(String value) { return new Filter(category, model, tier, value.trim().toLowerCase(Locale.ROOT), issues); }
        Filter toggleIssues() { return new Filter(category, model, tier, query, !issues); }
        boolean accepts(Device d) {
            return (category == null || d.category == category) && (model.isEmpty() || model.equals(d.station.machineId))
                    && (tier.isEmpty() || tier.equals(d.tier()));
        }
    }

    private static final Pattern COORDINATES = Pattern.compile("[-+0-9()（）,，\\s]+");
    private static final Pattern SEPARATORS = Pattern.compile("[,，\\s]+");

    static boolean matches(String name, String query) {
        return query.isEmpty() || name.toLowerCase(Locale.ROOT).contains(query)
                || RtsPinyinSearch.matchesPinyin(name, query);
    }

    private static Predicate<Device> search(String query) {
        if (query.isEmpty()) return d -> true;
        if (COORDINATES.matcher(query).matches()) {
            String q = SEPARATORS.matcher(query.replaceAll("[()（）+]", "").trim()).replaceAll(",");
            boolean full = q.indexOf(',') != q.lastIndexOf(',');
            return d -> coordinates(d.station.pos, q, full) || coordinates(d.partner, q, full)
                    || !full && d.name().contains(query);
        }
        return d -> matches(d.name(), query) || matches(d.category.label(), query)
                || d.fluid != null && matches(d.fluid.name(), query)
                || d.station.machineId.toLowerCase(Locale.ROOT).contains(query)
                || matches(d.tier(), query);
    }

    private static boolean coordinates(BlockPos3 p, String q, boolean full) {
        if (p == null || WorldStation.isZeroWalkVirtualStorage(p)) return false;
        String address = p.x + "," + p.y + "," + p.z;
        return full ? address.equals(q) : address.contains(q);
    }

    record Group(String key, List<Device> members) {
        Device first() { return members.get(0); }
        int count() { return members.size(); }
        boolean single() { return count() == 1; }
        int pausedCount() {
            int paused = 0;
            for (var d : members) if (d.transfersPaused) paused++;
            return paused;
        }
        boolean machineGroup() { return count() > 1 && !first().storage() && !first().removed(); }

        /** 只统计当前机型、等级和筛选结果。共用一个实体仓室的多台主机只计一次。 */
        List<BlockPos3> ports(Function<WorldStation, List<BlockPos3>> portList) {
            return members.stream().flatMap(d -> portList.apply(d.station()).stream()).distinct().toList();
        }

        String status() {
            int ready = 0, running = 0, faults = 0, limited = 0, unknown = 0;
            for (var d : members) switch (d.state()) {
                case READY -> ready++;
                case RUNNING -> running++;
                case FAULT -> faults++;
                case RESTRICTED -> limited++;
                case UNKNOWN -> unknown++;
            }
            return zhEn("可用 ", "Ready ") + ready + zhEn(" · 运行 ", " · Running ") + running
                    + zhEn(" · 异常 ", " · Faults ") + faults
                    + (limited > 0 ? zhEn(" · 受限 ", " · Restricted ") + limited : "")
                    + (unknown > 0 ? zhEn(" · 未知 ", " · Unknown ") + unknown : "");
        }
        Device member(BlockPos3 pos) {
            int i = position(pos);
            return i >= 0 ? members.get(i) : null;
        }
        int position(BlockPos3 pos) {
            if (pos != null) for (int i = 0; i < members.size(); i++)
                if (members.get(i).at(pos)) return i;
            return -1;
        }
        String badge() { return count() + (first().storage() ? zhEn("口", " in") : ""); }
        String title() {
            if (members.isEmpty()) return zhEn("组内没有异常", "No issues in group");
            if (single()) return first().name();
            return first().storage() ? Category.ME.label() + " · " + count() + zhEn(" 个入口", " entrances")
                    : first().station.displayName + " × " + count();
        }
    }

    record Result(List<Group> tiles, Group opened, int count, int removedCount) {
        Group containing(BlockPos3 pos) {
            if (pos != null) {
                if (opened != null) return opened.member(pos) == null ? null : opened;
                for (var group : tiles) if (group.member(pos) != null) return group;
            }
            return null;
        }

        Group overview(BlockPos3 pos) {
            if (opened != null) return null;
            var group = containing(pos);
            return group != null && group.machineGroup() ? group : null;
        }

        Device find(BlockPos3 pos) {
            if (pos != null) for (var group : tiles) {
                var match = group.member(pos);
                if (match != null) return match;
            }
            return null;
        }

        Device initial(BlockPos3 last) {
            Device previous = find(last);
            if (previous != null) return previous;
            Device first = null;
            for (var group : tiles) for (var device : group.members) {
                if (device.state == State.FAULT) return device;
                if (first == null) first = device;
            }
            return first;
        }

        Device neighbor(BlockPos3 pos, int delta) {
            var group = containing(pos);
            if (group == null) return null;
            int next = group.position(pos) + delta;
            return next < 0 || next >= group.count() ? null : group.members.get(next);
        }
    }

    /** One physical chest, even when only its farther half passes the saved allow list. */
    static List<Device> distinct(List<Device> stations) {
        var result = new ArrayList<Device>();
        var seen = new java.util.HashMap<BlockPos3, Integer>();
        for (var d : stations) {
            if (d.station.naturalWater) continue;
            Integer slot = seen.putIfAbsent(d.station.pos, result.size());
            if (slot == null) {
                if (d.partner != null) seen.put(d.partner, result.size());
                result.add(d);
            } else if (d.fetch && !result.get(slot).fetch || d.available() && !result.get(slot).available()) {
                result.set(slot, d);
            }
        }
        return result;
    }

    // 只排工作区的格子。保持每个容器的独立地址、机组内部的故障优先顺序和同型号的扫描顺序。
    private static final Comparator<Device> DISPLAY = Comparator
            .comparingInt((Device d) -> (d.category == Category.STEAM ? Category.SINGLE : d.category).ordinal())
            .thenComparing(Device::model, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
            .thenComparingInt(d -> d.station.tier)
            .thenComparingInt(d -> d.station.metaTileId);
    private static final Comparator<Group> TILE_ORDER = Comparator.comparing(Group::first, DISPLAY);

    static Result group(List<Device> devices, boolean storage, boolean removed, Filter filter, String opened) {
        var byKey = new LinkedHashMap<String, List<Device>>();
        var match = search(filter.query);
        int count = 0, removedCount = 0;
        for (Device d : devices) {
            if (d.station.naturalWater || d.storage() != storage) continue;
            if (d.removed()) removedCount++;
            if (d.removed() != removed || !filter.accepts(d) || !match.test(d)) continue;
            String key = d.key();
            if (filter.issues && !d.abnormal()) {
                // Keep an empty drill-down scoped to its model until the player clears the filter.
                if (key.equals(opened)) byKey.computeIfAbsent(key, ignored -> new ArrayList<>());
                continue;
            }
            byKey.computeIfAbsent(key, ignored -> new ArrayList<>()).add(d);
            count++;
        }
        var tiles = new ArrayList<Group>();
        if (opened != null && byKey.containsKey(opened)) {
            var members = byKey.get(opened);
            if (!storage) members.sort(java.util.Comparator.comparingInt(Device::priority));
            var group = new Group(opened, members);
            for (Device d : group.members) tiles.add(new Group(opened, List.of(d)));
            return new Result(tiles, group, group.count(), removedCount);
        }
        byKey.forEach((key, members) -> {
            if (!storage && members.size() > 1) members.sort(java.util.Comparator.comparingInt(Device::priority));
            tiles.add(new Group(key, members));
        });
        tiles.sort(TILE_ORDER);
        return new Result(tiles, null, count, removedCount);
    }

    private DeviceCatalog() {}
}
