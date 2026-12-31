package com.gtnhrts.production.execution.actions;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.compat.BackpackStorageBridge;
import com.gtnhrts.interaction.InteractionFailure;
import com.gtnhrts.interaction.open.IBlockOpener;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** An item window, never a block at the synthetic storage coordinates. */
final class BackpackOpener implements IBlockOpener {
    BlockPos3 pos;
    final String model;
    private final int use;
    private int hand = -1, wait;
    private boolean requested;
    private Container window;

    BackpackOpener(BlockPos3 pos, String model, int use) {
        this.pos = pos;
        this.model = model;
        this.use = use;
    }

    boolean permitted() { return RtsConfig.backpacks.allows(model, use); }

    @Override public Status tick(Minecraft mc) {
        if (!permitted() || mc.thePlayer == null) return Status.FAILED;
        if (HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return Status.RUNNING;
        if (requested) {
            window = HeadlessContainerHelper.getOpenServerContainer(mc);
            if (window != null) {
                var actual = BackpackStorageBridge.identifyOpenBackpackContainer(mc, window);
                if (actual != null && !pos.equals(actual)) return Status.FAILED;
                return Status.OPENED;
            }
            if (++wait < 60) return Status.RUNNING;
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1000L);
            return Status.FAILED;
        }
        if (HeadlessContainerHelper.isServerContainerOpen(mc) || mc.thePlayer.inventory.getItemStack() != null)
            return Status.FAILED;
        var inv = mc.thePlayer.inventory;
        if (hand < 0) hand = inv.currentItem;
        if (pos.z == BackpackStorageBridge.KIND_MAIN_INV) {
            ItemStack bag = inv.mainInventory[pos.x];
            if (!BackpackStorageBridge.isAnyBackpackItem(bag) || !model.equals(BackpackStorageBridge.model(bag))
                    || bag.getItem() instanceof net.minecraft.item.ItemBlock) return Status.FAILED;
            if (pos.x >= 9) {
                var moved = BackpackStorageBridge.prepareForOpen(mc, pos, use);
                if (moved.equals(pos)) return Status.FAILED;
                pos = moved;
                StationRegistry.get().refreshVirtualCarriedBackpacks(mc.thePlayer);
                return Status.RUNNING;
            }
        } else if (BackpackStorageBridge.available(mc.thePlayer, use).stream()
                .noneMatch(b -> pos.equals(b.virtualPos) && model.equals(b.model))) return Status.FAILED;
        requested = BackpackStorageBridge.tryOpenVirtualBackpack(mc, pos, use) > 0;
        if (!requested) return Status.FAILED;
        HeadlessContainerHelper.markAutoContainerOpenRequested();
        return Status.RUNNING;
    }

    void restore(Minecraft mc) {
        if (hand < 0 || mc == null || mc.thePlayer == null) return;
        if (pos.z == BackpackStorageBridge.KIND_MAIN_INV && mc.thePlayer.inventory.currentItem == pos.x) {
            mc.thePlayer.inventory.currentItem = hand;
            if (mc.playerController != null) mc.playerController.updateController();
        }
        hand = -1;
    }

    @Override public void cancel(Minecraft mc) { restore(mc); }
    @Override public Container openedContainer(Minecraft mc) { return window; }
    @Override public InteractionFailure failure() { return InteractionFailure.OPEN_TIMEOUT; }
    @Override public String failureDetail() { return zhEn("无法打开随身背包", "Could not open carried backpack"); }
    @Override public String statusText() { return zhEn("正在打开背包", "Opening backpack"); }
}
