package com.rtsforeman.legacy.compat;

import java.lang.reflect.Method;

import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;

/** 只读区块已同步的群系，避免对空白坐标调用世界生成器补值。 */
public final class ChunkBiomeReader {
    private ChunkBiomeReader() {}

    // EndlessIDs 给 Chunk 添加 16 位数组。RWG2 的群系 ID 可能大于 255。
    private static final Method SHORT_ARRAY = findShortArray();

    private static Method findShortArray() {
        try {
            return Chunk.class.getMethod("getBiomeShortArray");
        } catch (NoSuchMethodException absent) {
            return null;
        }
    }

    public static BiomeGenBase[] sample(Chunk chunk, int[] offsets) {
        if (chunk == null || !chunk.isChunkLoaded || chunk.isEmpty()) return null;
        short[] extended = null;
        byte[] vanilla = null;
        if (SHORT_ARRAY != null) {
            try {
                extended = (short[]) SHORT_ARRAY.invoke(chunk);
                if (extended == null || extended.length != 256) return null;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                return null;
            }
        } else {
            vanilla = chunk.getBiomeArray();
            if (vanilla == null || vanilla.length != 256) return null;
        }

        BiomeGenBase[] registry = BiomeGenBase.getBiomeGenArray();
        BiomeGenBase[] result = new BiomeGenBase[offsets.length];
        for (int i = 0; i < offsets.length; i++) {
            int offset = offsets[i];
            int id = extended != null ? extended[offset] & 0xffff : vanilla[offset] & 0xff;
            if (id == (extended != null ? 0xffff : 0xff) || id >= registry.length) continue;
            result[i] = registry[id];
        }
        return result;
    }
}
