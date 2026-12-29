package com.rtsforeman.mixin;

import java.util.Map;

import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.WorldStation;
import com.rtsforeman.legacy.production.recipe.ItemKey;

/**
 * Access to gtnhrts' StationRegistry internals for the Foreman station ledger.
 * Used as a Mixin accessor interface; no gtnhrts source is modified.
 */
@Mixin(value = StationRegistry.class, remap = false)
public interface StationRegistryAccess {

    @Accessor("allDiscoveredStations")
    Map<BlockPos3, WorldStation> rtsforeman$allDiscoveredStations();

    @Accessor("stations")
    Map<BlockPos3, WorldStation> rtsforeman$activeStations();

    /** Full content cache (including entries hidden by the current StorageAccessConfig filters). */
    @Accessor("storageContents")
    Map<BlockPos3, Map<ItemKey, Integer>> rtsforeman$storageContents();

    @Invoker("classifyTileEntity")
    WorldStation rtsforeman$classifyTileEntity(World world, TileEntity te, BlockPos3 pos);

    /** Invalidate gtnhrts' stock/UI revision caches after the ledger changes what it exposes. */
    @Invoker("bumpStorageRevision")
    void rtsforeman$bumpStorageRevision();

    /** Remove a station and all of its gtnhrts side tables (inventory cells, timestamps, ...). */
    @Invoker("forgetRemovedStation")
    void rtsforeman$forgetRemovedStation(BlockPos3 pos);

    /** Import HoloInventory client snapshots for the bound storages currently in gtnhrts' map. */
    @Invoker("importHoloInventoryCache")
    void rtsforeman$importHoloInventoryCache(int dim);
}
