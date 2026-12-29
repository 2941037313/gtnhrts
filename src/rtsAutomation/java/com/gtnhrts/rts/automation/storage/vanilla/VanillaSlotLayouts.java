package com.gtnhrts.rts.automation.storage.vanilla;

import com.gtnhrts.rts.api.interact.SlotRole;
import com.gtnhrts.rts.api.resource.ResourceKind;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Single source of slot roles/capacities/mapping. Combined container storage indices follow window
 * order: vanilla container slots, then player main inventory, then hotbar; the map is identity for
 * clickable container windows. Player-kind storage uses original player indices (hotbar 0..8,
 * main 9..35) and deliberately has no clickable window mapping.
 */
public final class VanillaSlotLayouts {
    public static final int ITEM_CAPACITY = 64;
    private VanillaSlotLayouts() {
    }

    public record VanillaSlotSpec(int storageIndex, SlotRole role, ResourceKind kind, int capacity,
            boolean canInsert, boolean canExtract) {
        public VanillaSlotSpec {
            if (storageIndex < 0 || role == null || kind == null || capacity <= 0) {
                throw new IllegalArgumentException("slot spec");
            }
        }
    }

    public record WindowSlotSpec(int index, SlotRole role, int maxStack) {
        public WindowSlotSpec {
            if (index < 0 || role == null || maxStack <= 0) throw new IllegalArgumentException("window spec");
        }
    }

    public record VanillaLayout(String containerType, int windowSlotCount, List<WindowSlotSpec> specs,
            Map<Integer, Integer> storageToWindow, String layoutDigest) {
        public VanillaLayout {
            if (containerType == null || containerType.isBlank() || windowSlotCount < 0
                    || specs == null || storageToWindow == null || layoutDigest == null) {
                throw new IllegalArgumentException("layout");
            }
            specs = List.copyOf(specs);
            storageToWindow = Collections.unmodifiableMap(new LinkedHashMap<>(storageToWindow));
        }
    }

    public static List<VanillaSlotSpec> specs(VanillaKind kind) {
        if (kind == null) throw new IllegalArgumentException("kind");
        List<VanillaSlotSpec> result = new ArrayList<>();
        if (kind == VanillaKind.PLAYER) {
            for (int i = 0; i < 36; i++) {
                result.add(new VanillaSlotSpec(i, i < 9 ? SlotRole.HOTBAR : SlotRole.PLAYER,
                        ResourceKind.ITEM, ITEM_CAPACITY, true, true));
            }
            return List.copyOf(result);
        }
        if (kind == VanillaKind.CRAFTING_TABLE) {
            // 0 = crafting result (extract-only), 1..9 = 3x3 craft grid row-major.
            result.add(new VanillaSlotSpec(0, SlotRole.OUTPUT, ResourceKind.ITEM, ITEM_CAPACITY, false, true));
            for (int i = 1; i < kind.storageSlots(); i++) {
                result.add(new VanillaSlotSpec(i, SlotRole.CRAFT_IN, ResourceKind.ITEM, ITEM_CAPACITY, true, true));
            }
            return List.copyOf(result);
        }
        for (int i = 0; i < kind.storageSlots(); i++) {
            boolean output = kind == VanillaKind.FURNACE && i == 2;
            result.add(new VanillaSlotSpec(i, output ? SlotRole.OUTPUT : SlotRole.NORMAL,
                    ResourceKind.ITEM, ITEM_CAPACITY, !output, true));
        }
        return List.copyOf(result);
    }

    public static VanillaLayout layout(VanillaKind kind) {
        if (kind == null) throw new IllegalArgumentException("kind");
        List<WindowSlotSpec> window = new ArrayList<>();
        if (kind == VanillaKind.PLAYER) {
            for (int i = 0; i < 36; i++) {
                window.add(new WindowSlotSpec(i, i < 9 ? SlotRole.HOTBAR : SlotRole.PLAYER, ITEM_CAPACITY));
            }
            return new VanillaLayout(kind.containerType(), kind.windowSlots(), window, Map.of(),
                    digest(kind.containerType(), kind.windowSlots(), window, Map.of()));
        }
        if (kind == VanillaKind.CRAFTING_TABLE) {
            // Vanilla ContainerWorkbench layout: 0 = result, 1..9 = grid, 10..36 = main inventory,
            // 37..45 = hotbar. The identity mapping describes storage indices 0..45 in window order.
            window.add(new WindowSlotSpec(0, SlotRole.OUTPUT, ITEM_CAPACITY));
            for (int i = 1; i < kind.storageSlots(); i++) {
                window.add(new WindowSlotSpec(i, SlotRole.CRAFT_IN, ITEM_CAPACITY));
            }
            for (int i = 0; i < 27; i++) {
                window.add(new WindowSlotSpec(kind.storageSlots() + i, SlotRole.PLAYER, ITEM_CAPACITY));
            }
            for (int i = 0; i < 9; i++) {
                window.add(new WindowSlotSpec(kind.storageSlots() + 27 + i, SlotRole.HOTBAR, ITEM_CAPACITY));
            }
            LinkedHashMap<Integer, Integer> mapping = new LinkedHashMap<>();
            for (int i = 0; i < kind.windowSlots(); i++) mapping.put(i, i);
            return new VanillaLayout(kind.containerType(), kind.windowSlots(), window, mapping,
                    digest(kind.containerType(), kind.windowSlots(), window, mapping));
        }
        int n = kind.storageSlots();
        for (int i = 0; i < n; i++) {
            boolean output = kind == VanillaKind.FURNACE && i == 2;
            window.add(new WindowSlotSpec(i, output ? SlotRole.OUTPUT : SlotRole.NORMAL, ITEM_CAPACITY));
        }
        for (int i = 0; i < 27; i++) {
            window.add(new WindowSlotSpec(n + i, SlotRole.PLAYER, ITEM_CAPACITY));
        }
        for (int i = 0; i < 9; i++) {
            window.add(new WindowSlotSpec(n + 27 + i, SlotRole.HOTBAR, ITEM_CAPACITY));
        }
        LinkedHashMap<Integer, Integer> mapping = new LinkedHashMap<>();
        for (int i = 0; i < kind.windowSlots(); i++) mapping.put(i, i);
        return new VanillaLayout(kind.containerType(), kind.windowSlots(), window, mapping,
                digest(kind.containerType(), kind.windowSlots(), window, mapping));
    }

    public static String expectedLayoutDigest(VanillaKind kind) {
        return layout(kind).layoutDigest();
    }

    private static String digest(String containerType, int windowSlotCount, List<WindowSlotSpec> specs,
            Map<Integer, Integer> mapping) {
        StringBuilder text = new StringBuilder("v1|").append(containerType).append('|').append(windowSlotCount).append('|');
        for (WindowSlotSpec spec : specs) {
            text.append(spec.index()).append(':').append(spec.role().name()).append(',').append(spec.maxStack()).append(';');
        }
        text.append('|');
        new java.util.TreeMap<>(mapping).forEach((from, to) ->
                text.append(from).append('=').append(to).append(','));
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 16);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }
}
