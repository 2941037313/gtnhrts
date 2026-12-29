package com.gtnhrts.rts.automation.storage.vanilla;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageProvider;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.InventoryLargeChest;

/** One read-only provider per vanilla kind; no clicking/opening/writing/NBT mutation. */
public final class VanillaStorageProvider implements StorageProvider {
    @FunctionalInterface
    public interface VanillaPlayerSource {
        PlayerRead read(com.gtnhrts.rts.api.storage.StorageId id, long tick);
    }

    public record PlayerRead(IInventory inventory, String code) {
        public PlayerRead {
            if (code == null) throw new IllegalArgumentException("code");
            if (!code.isEmpty()) inventory = null;
            else if (inventory == null) throw new IllegalArgumentException("inventory");
        }

        public static PlayerRead found(IInventory inventory) {
            return new PlayerRead(inventory, "");
        }

        public static PlayerRead unavailable(String code) {
            return new PlayerRead(null, code == null || code.isBlank() ? "RTS-RES-001" : code);
        }
    }

    private final VanillaContainerLookup lookup;
    private final VanillaPlayerSource players;
    private final VanillaSnapshotBuilder builder;
    private final VanillaKind kind;
    private final Map<com.gtnhrts.rts.api.storage.StorageId, Long> revisions = new HashMap<>();

    public VanillaStorageProvider(VanillaContainerLookup lookup, VanillaPlayerSource players,
            VanillaSnapshotBuilder builder, VanillaKind kind) {
        this.lookup = Objects.requireNonNull(lookup, "lookup");
        this.players = Objects.requireNonNull(players, "players");
        this.builder = Objects.requireNonNull(builder, "builder");
        this.kind = Objects.requireNonNull(kind, "kind");
    }

    public VanillaStorageProvider(VanillaContainerLookup lookup, VanillaPlayerSource players, VanillaKind kind) {
        this(lookup, players, new VanillaSnapshotBuilder(), kind);
    }

    public VanillaKind kind() {
        return kind;
    }

    @Override
    public String providerId() {
        return kind.providerId();
    }

    @Override
    public boolean supports(StorageRef ref) {
        if (ref == null || ref.id() == null || !kind.providerId().equals(ref.providerId())) return false;
        // The crafting table is a block-only window target with no TileEntity/inventory; it is never
        // a storage provider (fail-closed: no lookup, no observed/empty snapshot).
        if (kind == VanillaKind.CRAFTING_TABLE) return false;
        Optional<VanillaStorageIds.Decoded> decoded = VanillaStorageIds.decode(ref.id());
        if (decoded.isEmpty()) return false;
        if (kind == VanillaKind.PLAYER) return decoded.get() instanceof VanillaStorageIds.PlayerKey;
        return decoded.get() instanceof VanillaStorageIds.BlockKey key && key.kind() == kind;
    }

    @Override
    public synchronized StorageSnapshot read(StorageRef ref, long tick) {
        if (ref == null || ref.id() == null) {
            return VanillaSnapshotBuilder.unknown(new com.gtnhrts.rts.api.storage.StorageId("invalid"),
                    source(), tick, 0L, "RTS-RES-003");
        }
        long prior;
        try {
            prior = revisions.getOrDefault(ref.id(), 0L);
        } catch (RuntimeException failure) {
            return VanillaSnapshotBuilder.unknown(ref.id(), source(), tick, 0L, "RTS-RES-003");
        }
        if (prior == Long.MAX_VALUE) {
            return VanillaSnapshotBuilder.unknown(ref.id(), source(), tick, prior, "RTS-RES-015");
        }
        long revision = prior + 1L;
        revisions.put(ref.id(), revision);
        try {
            if (!supports(ref) || tick < 0L) {
                return VanillaSnapshotBuilder.unknown(ref.id(), source(), tick, revision,
                        tick < 0L ? "RTS-RES-015" : "RTS-RES-003");
            }
            if (kind == VanillaKind.PLAYER) {
                PlayerRead read = players.read(ref.id(), tick);
                if (read == null) return unknown(ref, tick, revision, "RTS-RES-001");
                if (!read.code().isEmpty()) return unknown(ref, tick, revision, safeCode(read.code()));
                return builder.build(ref.id(), Source.PLAYER_INVENTORY, read.inventory(), kind, tick, revision);
            }
            VanillaStorageIds.BlockKey key = (VanillaStorageIds.BlockKey) VanillaStorageIds.decode(ref.id())
                    .orElseThrow();
            VanillaContainerLookup.LookupResult result = lookup.resolve(key, tick);
            if (result == null || result.status() == VanillaContainerLookup.Status.UNKNOWN) {
                return unknown(ref, tick, revision,
                        result == null ? "RTS-RES-001" : safeCode(result.code()));
            }
            if (result.status() == VanillaContainerLookup.Status.DOUBLE) {
                if (kind != VanillaKind.DOUBLE_CHEST || result.kind() != kind) {
                    return unknown(ref, tick, revision, "RTS-RES-005");
                }
                InventoryLargeChest combined = new InventoryLargeChest("container.chestDouble",
                        result.first(), result.second());
                return builder.build(ref.id(), Source.CONTAINER, combined, kind, tick, revision);
            }
            if (kind == VanillaKind.DOUBLE_CHEST || result.kind() != kind || result.first() == null) {
                return unknown(ref, tick, revision, "RTS-RES-005");
            }
            return builder.build(ref.id(), Source.CONTAINER, result.first(), kind, tick, revision);
        } catch (RuntimeException failure) {
            return unknown(ref, tick, revision, "RTS-RES-001");
        }
    }

    private Source source() {
        return kind == VanillaKind.PLAYER ? Source.PLAYER_INVENTORY : Source.CONTAINER;
    }

    private StorageSnapshot unknown(StorageRef ref, long tick, long revision, String code) {
        return VanillaSnapshotBuilder.unknown(ref.id(), source(), tick, revision, code);
    }

    private static String safeCode(String code) {
        return switch (code) {
            case "RTS-RES-001", "RTS-RES-003", "RTS-RES-005", "RTS-RES-015" -> code;
            default -> "RTS-RES-001";
        };
    }

    /** Production source for the local client player's already-loaded inventory; never opens UI. */
    public static VanillaPlayerSource clientPlayerSource() {
        return (id, tick) -> {
            try {
                Minecraft minecraft = Minecraft.getMinecraft();
                if (minecraft == null || minecraft.thePlayer == null) {
                    return PlayerRead.unavailable("RTS-RES-001");
                }
                Optional<VanillaStorageIds.Decoded> decoded = VanillaStorageIds.decode(id);
                if (!(decoded.orElse(null) instanceof VanillaStorageIds.PlayerKey key)
                        || !key.playerUuid().equals(minecraft.thePlayer.getUniqueID())) {
                    return PlayerRead.unavailable("RTS-RES-003");
                }
                return PlayerRead.found(minecraft.thePlayer.inventory);
            } catch (RuntimeException unavailable) {
                return PlayerRead.unavailable("RTS-RES-001");
            }
        };
    }
}
