package com.gtnhrts.rts.automation.tinkers;

import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.SlotRef;
import java.util.List;
import java.util.Objects;

/**
 * Read-only observation of one Tinkers tool. Every field comes from a host observation; nothing
 * here writes NBT or derives tool stats. Unknown fields must be represented by a non-AVAILABLE
 * {@link TinkersStatus} at the observation boundary, never by zero-filled guesses.
 */
public record TinkersToolState(
        String toolId,
        ItemKey itemKey,
        SlotRef sourceSlot,
        String toolClass,
        List<Part> parts,
        int durability,
        int maxDurability,
        List<Modifier> modifiers,
        int freeUpgradeSlots,
        String heldIn,
        long observedAtTick,
        long revision) {

    /** One observed material part; {@code slot} is the stable part role (head/handle/...). */
    public record Part(String slot, String materialId, ItemKey itemKey, int durability) {
        public Part {
            requireToken(slot, "slot");
            requireToken(materialId, "materialId");
            Objects.requireNonNull(itemKey, "itemKey");
            if (durability < 0) throw new IllegalArgumentException("durability must be >= 0");
        }
    }

    /** One observed modifier/upgrade entry. */
    public record Modifier(String modifierId, int level, int remainingUses) {
        public Modifier {
            requireToken(modifierId, "modifierId");
            if (level < 0 || remainingUses < 0) throw new IllegalArgumentException("modifier values must be >= 0");
        }
    }

    public TinkersToolState {
        requireToken(toolId, "toolId");
        Objects.requireNonNull(itemKey, "itemKey");
        Objects.requireNonNull(sourceSlot, "sourceSlot");
        requireToken(toolClass, "toolClass");
        parts = List.copyOf(Objects.requireNonNull(parts, "parts"));
        modifiers = List.copyOf(Objects.requireNonNull(modifiers, "modifiers"));
        for (Part part : parts) Objects.requireNonNull(part, "part");
        for (Modifier modifier : modifiers) Objects.requireNonNull(modifier, "modifier");
        if (durability < 0 || maxDurability < 0 || durability > maxDurability) {
            throw new IllegalArgumentException("durability must be in [0, maxDurability]");
        }
        if (freeUpgradeSlots < 0) throw new IllegalArgumentException("freeUpgradeSlots must be >= 0");
        Objects.requireNonNull(heldIn, "heldIn");
        if (observedAtTick < 0 || revision < 0) throw new IllegalArgumentException("tick/revision must be >= 0");
    }

    /** A tool is safe to operate only when it is present with positive durability and all parts. */
    public boolean safe() {
        return maxDurability > 0 && durability > 0 && !parts.isEmpty();
    }

    public Part part(String slot) {
        if (slot == null) return null;
        for (Part part : parts) if (part.slot().equals(slot)) return part;
        return null;
    }

    public boolean hasModifier(String modifierId) {
        return modifierLevel(modifierId) > 0;
    }

    public int modifierLevel(String modifierId) {
        for (Modifier modifier : modifiers) if (modifier.modifierId().equals(modifierId)) return modifier.level();
        return 0;
    }

    private static void requireToken(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.length() > 128 || !value.matches("[A-Za-z0-9_.:/-]+")) {
            throw new IllegalArgumentException("invalid " + name);
        }
    }
}
