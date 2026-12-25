package com.gtnhrts.rts.automation.storage.vanilla;

import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.autocore.item.ResourceKeyValidator;
import com.gtnhrts.rts.automation.item.ForgeItemKeyReader;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Converts only occupied vanilla inventory slots into immutable P030/P031 values. */
public final class VanillaSnapshotBuilder {
    private final ForgeItemKeyReader keys;

    public VanillaSnapshotBuilder() {
        this(new ForgeItemKeyReader());
    }

    public VanillaSnapshotBuilder(ForgeItemKeyReader keys) {
        if (keys == null) throw new IllegalArgumentException("keys");
        this.keys = keys;
    }

    public StorageSnapshot build(StorageId id, Source source, IInventory inventory, VanillaKind kind,
            long tick, long revision) {
        if (id == null || source == null || kind == null) throw new IllegalArgumentException("snapshot arguments");
        if (tick < 0L || revision < 0L) return unknown(id, source, tick, revision, "RTS-RES-015");
        try {
            if (inventory == null) return unknown(id, source, tick, revision, "RTS-RES-001");
            int size = inventory.getSizeInventory();
            if (size != kind.storageSlots()) return unknown(id, source, tick, revision, "RTS-RES-015");
            List<StorageEntry> entries = new ArrayList<>();
            for (int index = 0; index < size; index++) {
                ItemStack stack = inventory.getStackInSlot(index);
                if (stack == null || stack.stackSize == 0) continue;
                if (stack.stackSize < 0) return unknown(id, source, tick, revision, "RTS-RES-015");
                if (stack.getItem() == null) return unknown(id, source, tick, revision, "RTS-RES-015");
                int max = stack.getMaxStackSize();
                if (max <= 0 || stack.stackSize > max) return unknown(id, source, tick, revision, "RTS-RES-015");
                Optional<ItemKey> key = keys.keyOf(stack);
                if (key.isEmpty() || ResourceKeyValidator.problem(key.get()).isPresent()) {
                    return unknown(id, source, tick, revision, "RTS-RES-015");
                }
                entries.add(new StorageEntry(new SlotRef(id, index), key.get(), (long) stack.stackSize,
                        Unit.COUNT, max, Confidence.OBSERVED, tick));
            }
            return new StorageSnapshot(id, tick, revision, source, Confidence.OBSERVED,
                    entries, List.of());
        } catch (RuntimeException failure) {
            return unknown(id, source, tick, revision, "RTS-RES-001");
        }
    }

    static StorageSnapshot unknown(StorageId id, Source source, long tick, long revision, String code) {
        return new StorageSnapshot(id, Math.max(0L, tick), Math.max(0L, revision), source,
                Confidence.UNKNOWN, List.of(), List.of(code));
    }
}
