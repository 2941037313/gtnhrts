package com.gtnhrts.production.execution.actions;

import com.cleanroommc.modularui.factory.PosGuiData;
import com.cleanroommc.modularui.screen.ModularContainer;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.InventoryLargeChest;
import net.minecraft.inventory.Slot;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.world.World;

import java.util.List;
import java.util.Objects;

import static com.gtnhrts.world.StationRegistry.loadedStorageChunk;

/** 一次实体仓储盘点。每换一个目标就丢弃上一轮的计时、交互和窗口凭据。 */
final class InspectionVisit {
    static final int AUTO_TICKS = 200;
    static final int MANUAL_TICKS = 300;
    private static final int OPEN_TICKS = 50;

    record Session(World world, EntityPlayer player, int dimension, String workspace) {
        Session(Minecraft mc) {
            this(mc.theWorld, mc.thePlayer, mc.thePlayer.dimension, StorageAccessConfig.get().worldId());
        }

        boolean current(Minecraft mc) {
            return mc != null && world == mc.theWorld && player == mc.thePlayer
                    && player.dimension == dimension && world.provider != null && world.provider.dimensionId == dimension
                    && !workspace.isEmpty() && workspace.equals(StorageAccessConfig.get().worldId());
        }
    }

    final BlockPos3 pos, partner;
    TileEntity tile;
    private final OpeningInventory openingInventory;
    private final TileEntity other;
    private int ticks;
    private int lastProgress;
    private int handOffAt = -1;
    private int requested = -OPEN_TICKS;
    private Container window;
    private int windowId;

    private InspectionVisit(BlockPos3 pos, BlockPos3 partner, TileEntity tile, TileEntity other) {
        this.pos = pos;
        this.partner = partner;
        this.tile = tile;
        this.openingInventory = OpeningInventory.capture(tile, pos);
        this.other = other;
    }

    static InspectionVisit start(World world, BlockPos3 pos, StorageAccessConfig access, BlockPos3 feet) {
        if (WorldStation.isZeroWalkVirtualStorage(pos)) return null;
        TileEntity tile = loaded(world, pos);
        if (tile == null) return null;
        BlockPos3 partner = access.chestPartner(pos);
        TileEntity other = partner == null ? null : loaded(world, partner);
        if (partner != null && other == null) return null;
        var visit = new InspectionVisit(pos, partner, tile, other);
        return visit.valid(world, access, feet) ? visit : null;
    }

    private static TileEntity loaded(World world, BlockPos3 pos) {
        if (loadedStorageChunk(world, pos.x, pos.y, pos.z) == null) return null;
        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        return te != null && !te.isInvalid() && te.getWorldObj() == world ? te : null;
    }

    boolean valid(World world, StorageAccessConfig access, BlockPos3 feet) {
        TileEntity live = loaded(world, pos);
        if (openingInventory != null) {
            if (!openingInventory.matches(live)) return false;
            tile = live;
        }
        if (live != tile || !Objects.equals(access.chestPartner(pos), partner)
                || !access.isStorageReadable(pos, feet)) return false;
        if (partner != null && (loaded(world, partner) != other || !pos.equals(access.chestPartner(partner))
                || !access.isStorageReadable(partner, feet))) return false;
        return tile instanceof TileEntityChest ? chestMatches(world, pos, partner) : partner == null;
    }

    /** 巡查和实际开箱共用。区块边界之外可能是受保护的另一半，无法确认时保留原记录。 */
    static boolean chestMatches(World world, BlockPos3 pos, BlockPos3 partner) {
        if (loadedStorageChunk(world, pos.x - 1, pos.y, pos.z) == null
                || loadedStorageChunk(world, pos.x + 1, pos.y, pos.z) == null
                || loadedStorageChunk(world, pos.x, pos.y, pos.z - 1) == null
                || loadedStorageChunk(world, pos.x, pos.y, pos.z + 1) == null)
            return false;
        return Objects.equals(StationRegistry.findPairedDoubleChestPos(world, pos), partner);
    }

    void recordProgress() { lastProgress = ticks; }
    boolean tickExpired() { return ++ticks > (manual() ? handOffAt + MANUAL_TICKS : lastProgress + AUTO_TICKS); }
    boolean manual() { return handOffAt >= 0; }
    int secondsLeft() { return (handOffAt + MANUAL_TICKS - ticks + 19) / 20; }

    void handOff() {
        handOffAt = ticks;
    }

    // 按键事件与选目标在同一客户端线程立即处理。刚切换时也要给玩家时间看到新目标。
    boolean canSkip() { return ticks >= 5; }

    boolean exclude(World world, StorageAccessConfig access, BlockPos3 feet) {
        if (!canSkip() || !valid(world, access, feet)) return false;
        access.setRemoved(List.of(pos), true, true);
        return access.removed(pos, true);
    }

    /** 只接受玩家实际发出的方块交互。瞄准、自动右键和旧窗口均不作为打开证据。 */
    void playerClicked(BlockPos3 clicked) {
        window = null;
        requested = manual() && clicked != null && (pos.equals(clicked) || clicked.equals(partner)) ? ticks : -OPEN_TICKS;
    }

    void playerOpened(Container incoming) {
        // GuiOpenEvent 发生时还没有 windowId。先锁定唯一对象，S30 应用后再核对编号和槽数。
        window = manual() && ticks - requested < OPEN_TICKS && !ChestWindowSync.received(incoming) ? incoming : null;
        windowId = window == null ? 0 : window.windowId;
        requested = -OPEN_TICKS;
    }

    boolean owns(Container open) {
        if (open == null || open != window || open.windowId <= 0) return false;
        if (windowId == 0) windowId = open.windowId;
        return open.windowId == windowId;
    }

    boolean inventoryReady(Container open) {
        if ((manual() && !owns(open)) || !ChestWindowSync.received(open)) return false;
        if (openingInventory != null) return openingInventory.matchesWindow(open);
        if (open instanceof ModularContainer modular && modular.getGuiData() instanceof PosGuiData data)
            return data.getTileEntity() == tile || other != null && data.getTileEntity() == other;
        // 原版客户端收到的是 InventoryBasic，没有坐标。须结合本次点击、实际配对、标题和容量。
        if (open.getClass() == ContainerChest.class && tile instanceof IInventory inv) {
            IInventory lower = ((ContainerChest) open).getLowerChestInventory();
            if (lower instanceof InventoryBasic) {
                IInventory expected = inv;
                if (other instanceof IInventory second) {
                    boolean first = StationRegistry.DoubleChestPolicy.isCanonicalHalf(pos, partner);
                    expected = new InventoryLargeChest("container.chestDouble", first ? inv : second, first ? second : inv);
                }
                return lower.getSizeInventory() == expected.getSizeInventory()
                        && Objects.equals(expected.getInventoryName(), lower.getInventoryName());
            }
        }
        boolean linked = false;
        for (Object entry : open.inventorySlots) {
            if (entry instanceof Slot slot && slot.inventory instanceof TileEntity owner) {
                if (owner != tile && owner != other) return false;
                linked = true;
            }
        }
        // 自动开箱已由 WalkAndOpenAction.storage 关联请求。手动打开的模组界面须能反查实际方块。
        return linked || !manual();
    }
}
