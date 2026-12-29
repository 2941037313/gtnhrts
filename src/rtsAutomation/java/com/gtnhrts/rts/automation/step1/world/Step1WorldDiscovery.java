package com.gtnhrts.rts.automation.step1.world;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.autocore.storage.registry.ProviderDescriptorRegistry;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessMode;
import com.gtnhrts.rts.autocore.storage.registry.StorageCapability;
import com.gtnhrts.rts.autocore.storage.registry.StorageCategory;
import com.gtnhrts.rts.autocore.storage.registry.StorageProviderDescriptor;
import com.gtnhrts.rts.automation.storage.registry.StorageDiscoveryService;
import com.gtnhrts.rts.automation.world.WorldReadSource;
import com.gtnhrts.rts.automation.world.WorldTileEntityQuery;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Wiring helpers for W2 discovery (no state, no Minecraft import):
 *
 * <ul>
 *   <li>{@link #vanillaDescriptors()} builds the read-only discovery descriptors for ordinary
 *       vanilla containers plus the player inventory. They classify blocks/tiles only; they never
 *       read contents. A double chest has no discovery rule (its halves share the chest block id):
 *       discovery yields one two-block {@code vanilla.chest}/{@code vanilla.trapped_chest} entry and
 *       {@link Step1WorldService} remaps it to {@code vanilla.double_chest}; W1's container lookup
 *       still verifies DOUBLE_CHEST before any click.</li>
 *   <li>{@link #newDiscovery} constructs a {@link StorageDiscoveryService} over a fresh registry.</li>
 *   <li>{@link #stableScopeKey} derives a stable per-world-session token (safe for
 *       {@code VanillaStorageIds}) from {@link WorldReadSource#worldIdentity()}. Storage ids are
 *       never reused across worlds/sessions because the identity hash changes.</li>
 * </ul>
 *
 * <p>W3/W7 that want one shared {@link ProviderDescriptorRegistry} between a {@code StorageRegistry}
 * and discovery must register providers first and then pass {@code storageRegistry.descriptors()}
 * into {@code new StorageDiscoveryService(world, tiles, scopeKeys, diagnostics, descriptors)};
 * registering this helper's descriptors into the same registry afterwards would be rejected as a
 * duplicate provider.
 */
public final class Step1WorldDiscovery {

    public static final String MODULE_ID = "automation.step1.world";
    /** Prefix of the opaque storage-id scope token; {@code w}+24 hex chars. */
    public static final String SCOPE_PREFIX = "w";
    /** Fallback discovery scope token when no world identity is available. */
    public static final String UNAVAILABLE_SCOPE = "w-unavailable";

    private Step1WorldDiscovery() {
    }

    /**
     * Fresh registry with the vanilla discovery descriptors: chest, trapped chest, hopper, furnace
     * and the player inventory entry. No block/tile rules are registered for double chest or other
     * providers.
     */
    public static ProviderDescriptorRegistry vanillaDescriptors() {
        ProviderDescriptorRegistry registry = new ProviderDescriptorRegistry();
        container(registry, "vanilla.chest", Set.of("minecraft:chest"));
        container(registry, "vanilla.trapped_chest", Set.of("minecraft:trapped_chest"));
        container(registry, "vanilla.hopper", Set.of("minecraft:hopper"));
        container(registry, "vanilla.furnace", Set.of("minecraft:furnace", "minecraft:lit_furnace"));
        boolean player = registry.register(new StorageProviderDescriptor("player.inventory",
                StorageCategory.PLAYER_INVENTORY, StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW,
                        StorageCapability.DEPOSIT, StorageCapability.PLAYER_SLOTS),
                Set.of(), Set.of(), false, false, 20), MODULE_ID);
        if (!player) {
            throw new IllegalStateException("player discovery descriptor rejected");
        }
        return registry;
    }

    /** The vanilla discovery descriptor list, exposed for W3/W7 registry alignment diagnostics. */
    public static List<StorageProviderDescriptor> vanillaDescriptorList() {
        return vanillaDescriptors().all();
    }

    /** A ready discovery service over a fresh vanilla discovery registry. */
    public static StorageDiscoveryService newDiscovery(WorldQuery world, WorldTileEntityQuery tiles,
            Function<ViewScope, String> scopeKeys, DiagnosticSink diagnostics) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(tiles, "tiles");
        Objects.requireNonNull(scopeKeys, "scopeKeys");
        Objects.requireNonNull(diagnostics, "diagnostics");
        return new StorageDiscoveryService(world, tiles, scopeKeys, diagnostics, vanillaDescriptors());
    }

    /** A ready discovery service over a fresh registry using {@link #stableScopeKeys}. */
    public static StorageDiscoveryService newDiscovery(WorldQuery world, WorldTileEntityQuery tiles,
            WorldReadSource source, DiagnosticSink diagnostics) {
        return newDiscovery(world, tiles, stableScopeKeys(source), diagnostics);
    }

    /** Discovery scope-key function pinned to one world session (not to the moving view). */
    public static Function<ViewScope, String> stableScopeKeys(WorldReadSource source) {
        Objects.requireNonNull(source, "source");
        return scope -> {
            String token = stableScopeKey(source);
            return token.isEmpty() ? UNAVAILABLE_SCOPE : token;
        };
    }

    /**
     * Stable per-world-session scope token: {@code "w" + sha256(worldIdentity)[0..24)}; empty when
     * no world identity is available. {@code worldIdentity} already carries the dimension, so a
     * dimension change yields a different token.
     */
    public static String stableScopeKey(WorldReadSource source) {
        if (source == null) {
            return "";
        }
        Optional<String> identity;
        try {
            identity = source.worldIdentity();
        } catch (RuntimeException unavailable) {
            return "";
        }
        if (identity == null || identity.isEmpty() || identity.get().isBlank()) {
            return "";
        }
        return SCOPE_PREFIX + sha256Hex(identity.get()).substring(0, 24);
    }

    private static void container(ProviderDescriptorRegistry registry, String providerId,
            Set<String> blockIds) {
        boolean registered = registry.register(new StorageProviderDescriptor(providerId,
                StorageCategory.CONTAINER, StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW,
                        StorageCapability.DEPOSIT),
                blockIds, Set.of(), false, false, 10), MODULE_ID);
        if (!registered) {
            throw new IllegalStateException("discovery descriptor rejected: " + providerId);
        }
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                out.append(Character.forDigit((b >>> 4) & 0x0f, 16)).append(Character.forDigit(b & 0x0f, 16));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
