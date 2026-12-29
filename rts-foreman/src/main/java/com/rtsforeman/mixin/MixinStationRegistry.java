package com.rtsforeman.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.inventory.Container;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.rtsforeman.legacy.client.lifecycle.ClientWarmupManager;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.WorldStation;
import com.rtsforeman.scan.ForemanStations;

/**
 * Replaces gtnhrts' automatic station discovery with the Foreman manual-binding ledger and closes
 * the write paths that would otherwise auto-register hovered/opened/synced containers or carried
 * backpacks. All hooks run on the client thread.
 */
@Mixin(value = StationRegistry.class, remap = false)
public abstract class MixinStationRegistry {

    @Inject(method = "scanAroundPlayer", at = @At("HEAD"), cancellable = true, remap = false)
    private void rtsforeman$scanAroundPlayer(CallbackInfoReturnable<Integer> cir) {
        cir.setReturnValue(ForemanStations.get().onScanRequested());
    }

    @Inject(method = "createIncrementalScanTask", at = @At("HEAD"), cancellable = true, remap = false)
    private void rtsforeman$createIncrementalScanTask(
        Minecraft mc,
        CallbackInfoReturnable<ClientWarmupManager.MainThreadSliceTask> cir) {
        cir.setReturnValue(null);
    }

    @Inject(method = "refreshSyncedMachines", at = @At("HEAD"), cancellable = true, remap = false)
    private void rtsforeman$refreshSyncedMachines(World world, BlockPos3 feet, CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "refreshController", at = @At("HEAD"), cancellable = true, remap = false)
    private void rtsforeman$refreshController(World world, BlockPos3 pos, BlockPos3 feet, CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "hasRecentStationScan", at = @At("HEAD"), cancellable = true, remap = false)
    private void rtsforeman$hasRecentStationScan(BlockPos3 feet, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(Boolean.TRUE);
    }

    /**
     * gtnhrts normally refreshes nearby synced storages from every stock query. Foreman replaces
     * that with a per-bound-storage refresh from its own client tick.
     */
    @Inject(method = "refreshNearbyClientSyncedStorages", at = @At("HEAD"), cancellable = true, remap = false)
    private void rtsforeman$blockNearbySyncedStorageScan(
        World world,
        BlockPos3 origin,
        CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(Boolean.FALSE);
    }

    /** Carried/worn virtual backpacks are not placed containers and must not enter the ledger by side effect. */
    @Inject(method = "refreshVirtualCarriedBackpacks", at = @At("HEAD"), cancellable = true, remap = false)
    private void rtsforeman$blockVirtualBackpacks(EntityPlayerSP player, CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "ensureStorageRegisteredAt", at = @At("HEAD"), cancellable = true, remap = false)
    private void rtsforeman$gateEnsureStorage(
        World world,
        BlockPos3 pos,
        CallbackInfoReturnable<Boolean> cir) {
        // P1a: ForemanStations works with its own com.rtsforeman.world.BlockPos3 now.
        com.rtsforeman.world.BlockPos3 ownPos = new com.rtsforeman.world.BlockPos3(pos.x, pos.y, pos.z);
        com.rtsforeman.world.BlockPos3 canonical = ForemanStations.get()
            .resolveBoundStorage(world, ownPos);
        if (canonical == null) {
            cir.setReturnValue(Boolean.FALSE);
        } else if (canonical.x != pos.x || canonical.y != pos.y || canonical.z != pos.z) {
            cir.setReturnValue(
                StationRegistry.get()
                    .ensureStorageRegisteredAt(world, toNative(canonical)));
        }
    }

    @Inject(method = "refreshClientSyncedStorageAt", at = @At("HEAD"), cancellable = true, remap = false)
    private void rtsforeman$gateRefreshClientSyncedStorage(World world, BlockPos3 pos, CallbackInfo ci) {
        com.rtsforeman.world.BlockPos3 ownPos = new com.rtsforeman.world.BlockPos3(pos.x, pos.y, pos.z);
        com.rtsforeman.world.BlockPos3 canonical = ForemanStations.get()
            .resolveBoundStorage(world, ownPos);
        if (canonical == null) {
            ci.cancel();
        } else if (canonical.x != pos.x || canonical.y != pos.y || canonical.z != pos.z) {
            ci.cancel();
            StationRegistry.get()
                .refreshClientSyncedStorageAt(world, toNative(canonical));
        }
    }

    @Inject(
        method = "recordOpenStorageContainer(Lcom/rtsforeman/legacy/world/BlockPos3;Lnet/minecraft/inventory/Container;Z)V",
        at = @At("HEAD"),
        cancellable = true,
        remap = false)
    private void rtsforeman$gateRecordOpenStorage(
        BlockPos3 pos,
        Container container,
        boolean allowEmptyAe2,
        CallbackInfo ci) {
        Minecraft mc = Minecraft.getMinecraft();
        World world = mc == null ? null : mc.theWorld;
        com.rtsforeman.world.BlockPos3 ownPos = new com.rtsforeman.world.BlockPos3(pos.x, pos.y, pos.z);
        com.rtsforeman.world.BlockPos3 canonical = ForemanStations.get()
            .resolveBoundStorage(world, ownPos);
        if (canonical == null) {
            ci.cancel();
        } else if (canonical.x != pos.x || canonical.y != pos.y || canonical.z != pos.z) {
            ci.cancel();
            StationRegistry.get()
                .recordOpenStorageContainer(toNative(canonical), container, allowEmptyAe2);
        }
    }

    /** Opening a machine cover pane must not auto-register an unbound machine. */
    @Inject(method = "registerScannedTile", at = @At("HEAD"), cancellable = true, remap = false)
    private void rtsforeman$gateRegisterScannedTile(
        WorldStation station,
        TileEntity te,
        BlockPos3 feet,
        CallbackInfo ci) {
        if (station == null || station.pos == null
            || !ForemanStations.get()
                .isBoundStationPos(new com.rtsforeman.world.BlockPos3(
                    station.pos.x, station.pos.y, station.pos.z))) {
            ci.cancel();
        }
    }

    @Inject(method = "refreshHolders", at = @At("HEAD"), cancellable = true, remap = false)
    private void rtsforeman$gateRefreshHolders(BlockPos3 pos, TileEntity tile, CallbackInfo ci) {
        if (pos == null || !ForemanStations.get()
            .isBoundStationPos(new com.rtsforeman.world.BlockPos3(pos.x, pos.y, pos.z))) {
            ci.cancel();
        }
    }

    /** rtsforeman 自有坐标 → gtnhrts 坐标（只在重定向 gtnhrts 调用时需要）。 */
    private static BlockPos3 toNative(com.rtsforeman.world.BlockPos3 p) {
        return new BlockPos3(p.x, p.y, p.z);
    }
}
