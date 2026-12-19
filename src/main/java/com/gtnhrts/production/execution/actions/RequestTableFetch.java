package com.gtnhrts.production.execution.actions;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.actions.IExecutionStep.Status;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;

import cpw.mods.fml.common.Loader;
import logisticspipes.network.PacketHandler;
import logisticspipes.network.packets.orderer.RequestSubmitPacket;
import logisticspipes.proxy.MainProxy;
import logisticspipes.utils.item.ItemIdentifier;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.util.Map;

/** Optional drawer route. The drawer remains the indexed source of stock. */
final class RequestTableFetch {
    private static final int TABLE_SLOTS = 27;
    private static final String FS = "com.hfstudio.functionalstorage.common.tile.";

    private final TileEntity tile;
    private final BlockPos3 pos;
    private final Object inventory;
    private final Map<ItemKey, Integer> remaining;
    private final WalkAndOpenAction walk;
    private final GuiClickDriver clicks = new GuiClickDriver();
    private final RequestTableBatch batch = new RequestTableBatch();

    private Container window;
    private int initialTicks = 8;
    private ItemKey key;
    private ItemStack sample;
    private Slot destination;
    private int before, slotBefore, lastGain, stableTicks, syncTicks;
    private int received;
    private boolean full;
    private String failure = "";

    private RequestTableFetch(TileEntity tile, BlockPos3 pos, Object inventory,
                              Map<ItemKey, Integer> remaining, BlockPos3 hint) {
        this.tile = tile;
        this.pos = pos;
        this.inventory = inventory;
        this.remaining = remaining;
        this.walk = new WalkAndOpenAction(pos, "LP 物流请求桌", hint);
    }

    private static boolean drawer(TileEntity source) {
        if (source == null) return false;
        if (StorageDrawerBridge.isDrawerTile(source)) return true;
        return switch (source.getClass().getName()) {
            case FS + "WoodDrawerTile", FS + "FramedDrawerTile", FS + "AdaptiveDrawerTile",
                 FS + "EnderDrawerTile", FS + "compact.CompactingDrawerTile",
                 FS + "controller.DrawerControllerTile", FS + "controller.ControllerExtensionTile" -> true;
            default -> false;
        };
    }

    static RequestTableFetch find(Minecraft mc, BlockPos3 source, Map<ItemKey, Integer> needs, BlockPos3 hint) {
        if (!RtsConfig.useLpRequestTable || !Loader.isModLoaded("LogisticsPipes")
                || source == null || source.y < 0 || source.y > 255 || needs.isEmpty()) return null;
        for (ItemKey item : needs.keySet()) {
            if (item == null || item.isFluid() || item.meta == ItemKey.WILDCARD_META) return null;
        }
        if (!drawer(mc.theWorld.getTileEntity(source.x, source.y, source.z))) return null;

        double x = mc.thePlayer.posX, y = mc.thePlayer.posY, z = mc.thePlayer.posZ;
        BlockPos3 feet = new BlockPos3((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        double best = Double.POSITIVE_INFINITY;
        RequestTableFetch nearest = null;
        for (Object entry : mc.theWorld.loadedTileEntityList) {
            if (!(entry instanceof TileEntity t) || t.isInvalid()
                    || !t.getClass().getName().equals("logisticspipes.pipes.basic.LogisticsTileGenericPipe")) continue;
            double dx = t.xCoord + 0.5 - x, dy = t.yCoord + 0.5 - y, dz = t.zCoord + 0.5 - z;
            double distance = dx * dx + dy * dy + dz * dz;
            if (distance >= best) continue;
            BlockPos3 target = new BlockPos3(t.xCoord, t.yCoord, t.zCoord);
            if (!allowed(target, feet, needs)) continue;
            try {
                Object pipe = t.getClass().getField("pipe").get(t);
                if (pipe == null || !pipe.getClass().getName().equals("logisticspipes.pipes.PipeBlockRequestTable")) continue;
                Object inv = pipe.getClass().getField("inv").get(pipe);
                if (inv == null) continue;
                nearest = new RequestTableFetch(t, target, inv, needs, hint);
                best = distance;
            } catch (ReflectiveOperationException | LinkageError incompatible) {
                return null;
            }
        }
        return nearest;
    }

    private static boolean allowed(BlockPos3 target, BlockPos3 feet, Map<ItemKey, Integer> needs) {
        for (Map.Entry<ItemKey, Integer> e : needs.entrySet()) {
            if (e.getValue() > 0 && !StorageAccessConfig.get().isStorageReadable(target, feet, e.getKey())) return false;
        }
        return true;
    }

    int received() { return received; }
    boolean full() { return full; }
    String failure() { return failure; }

    String status() {
        if (window == null) return walk.getStatusText();
        return key == null ? "LP 物流请求桌" : "LP 物流请求桌 " + key.displayName + " × " + remaining.get(key);
    }

    void cancel(Minecraft mc) {
        clicks.clear();
        walk.cancel(mc);
    }

    private Status fail(String why) {
        failure = "LP 物流请求桌 " + pos + " " + why;
        return Status.FAILED;
    }

    private boolean matches(ItemStack stack) {
        return stack != null && stack.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(stack, sample);
    }

    private int count(Minecraft mc) {
        int total = 0;
        for (ItemStack stack : mc.thePlayer.inventory.mainInventory) {
            if (matches(stack)) total += stack.stackSize;
        }
        return total;
    }

    private int amount(Slot slot) {
        ItemStack stack = slot.getStack();
        return matches(stack) ? stack.stackSize : 0;
    }

    Status tick(Minecraft mc) {
        received = 0;
        if (!allowed(pos, null, remaining)) return fail("仓储权限已变更");
        if (window == null) {
            Status result = walk.tick(mc);
            if (result == Status.FAILED) return fail(walk.getFailureReason());
            if (result != Status.DONE) return Status.RUNNING;
            window = HeadlessContainerHelper.getOpenServerContainer(mc);
            if (window == null || window.inventorySlots.size() < TABLE_SLOTS + 36) return fail("窗口不匹配");
            for (int i = 0; i < TABLE_SLOTS; i++) {
                if (((Slot) window.inventorySlots.get(i)).inventory != inventory) return fail("取料槽不匹配");
            }
        }
        if (window != HeadlessContainerHelper.getOpenServerContainer(mc) || tile.isInvalid()
                || mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != tile) return fail("请求桌窗口已关闭或变更");
        if (initialTicks-- > 0) return Status.RUNNING;
        if (!clicks.isIdle()) {
            clicks.tick(mc);
            return Status.RUNNING;
        }
        if (mc.thePlayer.inventory.getItemStack() != null) {
            if (++syncTicks > 60) return fail("鼠标上仍有物品");
            clicks.ensureCursorEmpty(mc, window);
            return Status.RUNNING;
        }
        if (destination != null) return confirmMove(mc);
        if (key == null) {
            for (Map.Entry<ItemKey, Integer> e : remaining.entrySet()) {
                if (e.getValue() > 0) {
                    key = e.getKey();
                    break;
                }
            }
            if (key == null) {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                return Status.DONE;
            }
            sample = ItemKeyAdapter.toStack(key, 1);
            if (sample == null || !ItemKeyAdapter.stackMatches(sample, key)) return fail("无法识别 " + key.displayName);
        }
        return collectOrRequest(mc);
    }

    private Status confirmMove(Minecraft mc) {
        int gain = count(mc) - before;
        int landed = amount(destination) - slotBefore;
        stableTicks = gain > 0 && gain == lastGain && gain == landed ? stableTicks + 1 : 0;
        lastGain = gain;
        if (++syncTicks < 60 && stableTicks < 8) return Status.RUNNING;
        int need = remaining.get(key);
        if (stableTicks < 8 || !batch.credit(gain, landed, need)) return fail("请核对背包内的 " + key.displayName);
        received = gain;
        remaining.put(key, need - gain);
        if (need == gain) key = null;
        destination = null;
        syncTicks = 0;
        return Status.RUNNING;
    }

    private Status collectOrRequest(Minecraft mc) {
        int space = 0;
        Slot dst = null;
        for (Object o : window.inventorySlots) {
            Slot slot = (Slot) o;
            if (slot.inventory != mc.thePlayer.inventory) continue;
            ItemStack stack = slot.getStack();
            if (stack != null && !matches(stack)) continue;
            int capacity = sample.getMaxStackSize() - amount(slot);
            if (capacity <= 0) continue;
            space += capacity;
            if (dst == null || dst.getStack() == null) dst = slot;
        }
        if (dst == null) {
            full = true;
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            return Status.DONE;
        }
        int available = 0;
        boolean free = false;
        Slot src = null;
        for (int i = 0; i < TABLE_SLOTS; i++) {
            Slot slot = (Slot) window.inventorySlots.get(i);
            if (slot.getStack() == null) free = true;
            int n = amount(slot);
            if (n > 0 && src == null) src = slot;
            available += n;
        }
        int need = remaining.get(key);
        if (batch.ready(available) && src != null) {
            destination = dst;
            slotBefore = amount(dst);
            before = count(mc);
            lastGain = stableTicks = syncTicks = 0;
            int move = Math.min(need, Math.min(amount(src), sample.getMaxStackSize() - slotBefore));
            clicks.enqueueMoveExact(window, src, dst, move);
        } else if (batch.timedOut()) {
            return fail(key.displayName + " 到货超时，请检查供能和管网连接");
        } else if (available == 0 && !batch.pending()) {
            if (!free) return fail("请求桌已满");
            int quantity = batch.start(need, space, sample.getMaxStackSize());
            try {
                Submit.send(mc, tile, sample, quantity);
            } catch (LinkageError | RuntimeException ex) {
                return fail("无法发送请求 " + ex.getClass().getSimpleName());
            }
        }
        return Status.RUNNING;
    }

    // Keep LP references out of classes loaded when the optional mod is absent.
    private static final class Submit {
        static void send(Minecraft mc, TileEntity tile, ItemStack sample, int amount) {
            MainProxy.sendPacketToServer(PacketHandler.getPacket(RequestSubmitPacket.class)
                    .setDimension(MainProxy.getDimensionForWorld(mc.theWorld))
                    .setStack(ItemIdentifier.get(sample).makeStack(amount)).setTilePos(tile));
        }
    }
}
