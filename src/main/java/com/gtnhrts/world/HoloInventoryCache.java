package com.gtnhrts.world;

import com.gtnhrts.GtnhRtsMod;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 只读取 HoloInventory 已收到的方块缓存，绝不请求实体或其他维度的库存。 */
final class HoloInventoryCache {
    private final Map<?, ?> entries, fluids;
    private final Field x, y, z, dimension, data;
    private boolean warned;

    static HoloInventoryCache connect() {
        try {
            Class<?> renderer = Class.forName("net.dries007.holoInventory.client.Renderer");
            Map<?, ?> fluids = Map.of();
            try {
                if (renderer.getField("tileFluidHandlerMap").get(null) instanceof Map<?, ?> map) fluids = map;
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // 老版本没有独立的储罐缓存，仍可读取物品。
            }
            return new HoloInventoryCache((Map<?, ?>) renderer.getField("tileInventoryMap").get(null), fluids,
                    Class.forName("net.dries007.holoInventory.util.Coord"),
                    Class.forName("net.dries007.holoInventory.util.NamedData"));
        } catch (ClassNotFoundException absent) {
            GtnhRtsMod.LOG.debug("HoloInventory unavailable: {}", absent.getMessage());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            GtnhRtsMod.LOG.warn("Cannot read HoloInventory cache", ex);
        }
        return null;
    }

    HoloInventoryCache(Map<?, ?> entries, Class<?> coord, Class<?> namedData) throws NoSuchFieldException {
        this(entries, Map.of(), coord, namedData);
    }

    HoloInventoryCache(Map<?, ?> entries, Map<?, ?> fluids, Class<?> coord, Class<?> namedData)
            throws NoSuchFieldException {
        this.entries = java.util.Objects.requireNonNull(entries);
        this.fluids = fluids;
        x = coord.getField("x");
        y = coord.getField("y");
        z = coord.getField("z");
        Field dim;
        try {
            dim = coord.getField("dim");
        } catch (NoSuchFieldException legacy) {
            dim = null;
        }
        dimension = dim;
        data = namedData.getField("data");
    }

    private static int blockCoordinate(Field field, Object coord) throws IllegalAccessException {
        // GTNH 2.9 的 Coord 用 double 存储方块位置。getDouble 同样能无损读取旧版 int。
        double value = field.getDouble(coord);
        int block = (int) value;
        if (value != block) throw new IllegalArgumentException("Invalid block coordinate: " + value);
        return block;
    }

    @FunctionalInterface
    interface Snapshot {
        void accept(BlockPos3 pos, Object packet, ItemStack[] stacks);
    }

    void ignoreCurrent(Set<Object> ignored) {
        try {
            ignored.addAll(entries.values());
            ignored.addAll(fluids.values());
        } catch (RuntimeException | LinkageError ex) {
            warnOnce("Cannot invalidate HoloInventory cache", ex);
        }
    }

    /** Renderer 有界淘汰。按对象身份去重，内容相同的两个罐仍是两个独立的包。 */
    void retainCurrent(Set<Object> seen) {
        if (seen.size() <= 256) return;
        Set<Object> live = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        ignoreCurrent(live);
        seen.retainAll(live);
    }

    void read(int dim, Snapshot receive) {
        visit(dim, entries, (pos, packet) -> {
            if (data.get(packet) instanceof ItemStack[] stacks) receive.accept(pos, packet, stacks);
        });
    }

    void readFluids(int dim, java.util.function.BiConsumer<BlockPos3, List<?>> receive) {
        visit(dim, fluids, (pos, packet) -> {
            if (packet instanceof List<?> tanks) receive.accept(pos, tanks);
        });
    }

    @FunctionalInterface
    private interface Visitor {
        void accept(BlockPos3 pos, Object packet) throws IllegalAccessException;
    }

    private void visit(int dim, Map<?, ?> source, Visitor receive) {
        try {
            for (var entry : source.entrySet()) {
                try {
                    Object coord = entry.getKey();
                    Object named = entry.getValue();
                    if (coord == null || named == null || (dimension != null && dimension.getInt(coord) != dim)) continue;
                    BlockPos3 pos = new BlockPos3(blockCoordinate(x, coord), blockCoordinate(y, coord),
                            blockCoordinate(z, coord));
                    receive.accept(pos, named);
                } catch (IllegalAccessException | RuntimeException | LinkageError ex) {
                    // 只跳过这一条。错误的旧条目不能打断随后箱子的导入。
                    warnOnce("Skipping invalid HoloInventory entry", ex);
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            warnOnce("Cannot iterate HoloInventory cache", ex);
        }
    }

    private void warnOnce(String message, Throwable ex) {
        if (!warned) {
            warned = true;
            GtnhRtsMod.LOG.warn(message, ex);
        }
    }
}
