package com.rtsforeman.legacy.building.topdown.client.record;

import net.minecraft.item.ItemStack;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;

import java.util.Objects;

/**
 * 单个已链接存储方块的客户端显示行数据。
 *
 * <p>该行数据解码自服务端存储页网络载荷，仅供详情窗口渲染图标、名称、坐标与模式。
 * 它刻意不判定目标方块是否仍为有效存储或是否允许解除链接——这些规则均保留在服务端。
 */
public final class LinkedStorageEntry {
    private final BlockPos pos;
    private final String label;
    private final byte mode;
    private final int priority;
    private final ItemStack preview;
    private final boolean worldAvailable;

    public LinkedStorageEntry(BlockPos pos, String label, byte mode, int priority,
                              ItemStack preview, boolean worldAvailable) {
        this.pos = pos;
        this.label = label;
        this.mode = mode;
        this.priority = priority;
        this.preview = ClientRecordSupport.copyStack(preview);
        this.worldAvailable = worldAvailable;
    }

    public BlockPos pos() { return pos; }
    public String label() { return label; }
    public byte mode() { return mode; }
    public int priority() { return priority; }
    public ItemStack preview() { return ClientRecordSupport.copyStack(preview); }
    public boolean worldAvailable() { return worldAvailable; }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof LinkedStorageEntry)) return false;
        LinkedStorageEntry value = (LinkedStorageEntry) other;
        return mode == value.mode && priority == value.priority
                && worldAvailable == value.worldAvailable && Objects.equals(pos, value.pos)
                && Objects.equals(label, value.label)
                && ClientRecordSupport.stackEquals(preview, value.preview);
    }

    @Override
    public int hashCode() {
        return 31 * Objects.hash(pos, label, mode, priority, worldAvailable)
                + ClientRecordSupport.stackHash(preview);
    }

    @Override
    public String toString() {
        return "LinkedStorageEntry[pos=" + pos + ", label=" + label + ", mode=" + mode
                + ", priority=" + priority + ", preview=" + preview
                + ", worldAvailable=" + worldAvailable + ']';
    }
}
