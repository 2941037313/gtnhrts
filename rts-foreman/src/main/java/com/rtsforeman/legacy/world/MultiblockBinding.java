package com.rtsforeman.legacy.world;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 一个控制器的完整物流配置。记住方块型号，避免拆换后继续按旧布局投料。 */
public record MultiblockBinding(int controllerId, Map<BlockPos3, Port> ports) {
    public enum Kind { ITEM_IN, ITEM_OUT, FLUID_IN, FLUID_OUT }
    public record Port(Kind kind, int metaId) {}
    public static final String TAG = "gt:manual_ports=";

    public MultiblockBinding {
        ports = Collections.unmodifiableMap(new LinkedHashMap<>(ports));
        if (!complete(ports)) throw new IllegalArgumentException("Missing input or output");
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
        return new MultiblockBinding(Integer.parseInt(parts[0]), ports);
    }
}
