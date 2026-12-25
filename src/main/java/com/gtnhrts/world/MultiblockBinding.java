package com.gtnhrts.world;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.EnumSet;

/** 仅覆盖玩家改动过的仓室类型。历史完整绑定仍覆盖四类端口，包括明确留空的类型。 */
public record MultiblockBinding(int controllerId, Map<BlockPos3, Port> ports, Set<Kind> overrides) {
    public enum Kind { ITEM_IN, ITEM_OUT, FLUID_IN, FLUID_OUT }
    public record Port(Kind kind, int metaId) {}
    /** 一份草稿也能撤销已有修正。前值用于拒绝已经过期的草稿。 */
    public record Change(MultiblockBinding before, MultiblockBinding after) {}
    public static final String TAG = "gt:manual_ports=";

    public MultiblockBinding(int controllerId, Map<BlockPos3, Port> ports) {
        this(controllerId, ports, EnumSet.allOf(Kind.class));
    }

    public MultiblockBinding {
        overrides = Set.copyOf(overrides);
        if (overrides.isEmpty()) throw new IllegalArgumentException("No port overrides");
        for (var port : ports.values()) if (!overrides.contains(port.kind())) throw new IllegalArgumentException("Port type");
        ports = Collections.unmodifiableMap(new LinkedHashMap<>(ports));
        if (overrides.size() == Kind.values().length && !complete(ports)) throw new IllegalArgumentException("Missing input or output");
    }

    public static boolean complete(Map<BlockPos3, Port> ports) {
        boolean input = false, output = false;
        for (Port port : ports.values()) {
            switch (port.kind) {
                case ITEM_IN, FLUID_IN -> input = true;
                case ITEM_OUT, FLUID_OUT -> output = true;
            }
        }
        return input && output;
    }

    public boolean partial() { return overrides.size() < Kind.values().length; }

    void apply(Kind kind, Set<BlockPos3> detected) {
        if (!overrides.contains(kind)) return;
        detected.clear();
        detected.addAll(positions(kind));
    }

    List<BlockPos3> positions(Kind kind) {
        return ports.entrySet().stream().filter(e -> e.getValue().kind == kind).map(Map.Entry::getKey).toList();
    }

    static String key(BlockPos3 p) { return p.x + "," + p.y + "," + p.z; }

    static BlockPos3 position(String s) {
        String[] xyz = s.split(",");
        if (xyz.length != 3) throw new IllegalArgumentException(s);
        return new BlockPos3(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]));
    }

    String encode() {
        StringBuilder out = new StringBuilder().append(controllerId);
        if (partial()) for (Kind kind : Kind.values()) if (overrides.contains(kind)) out.append('/').append(kind);
        ports.forEach((pos, port) -> out.append(';').append(key(pos)).append(':')
                .append(port.kind).append(':').append(port.metaId));
        return out.toString();
    }

    static MultiblockBinding decode(String text) {
        String[] parts = text.split(";");
        Map<BlockPos3, Port> ports = new LinkedHashMap<>();
        for (int i = 1; i < parts.length; i++) {
            String[] fields = parts[i].split(":");
            if (fields.length != 3) throw new IllegalArgumentException(parts[i]);
            ports.put(position(fields[0]), new Port(Kind.valueOf(fields[1]), Integer.parseInt(fields[2])));
        }
        String[] flags = parts[0].split("/");
        int id = Integer.parseInt(flags[0]);
        if (flags.length == 1) return new MultiblockBinding(id, ports);
        var kinds = EnumSet.noneOf(Kind.class);
        for (int i = 1; i < flags.length; i++) kinds.add(Kind.valueOf(flags[i]));
        return new MultiblockBinding(id, ports, kinds);
    }
}
