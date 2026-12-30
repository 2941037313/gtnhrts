package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ItemMovements;
import com.gtnhrts.production.execution.ProductionRecorder;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.actions.IExecutionStep.Status;
import com.gtnhrts.production.execution.actions.RequestTableNetwork.Kind;
import com.gtnhrts.production.execution.actions.RequestTableNetwork.Node;
import com.gtnhrts.interaction.click.GuiClickDriver;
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
import net.minecraftforge.common.util.ForgeDirection;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** Optional drawer route. The drawer remains the indexed source of stock. */
final class RequestTableFetch {
    private static final int TABLE_SLOTS = 27;
    private static final String FS = "com.hfstudio.functionalstorage.common.tile.";

    private final BlockPos3 source;
    private final String worldId;
    private final RequestTableOrders orders;
    private final TileEntity tile;
    private final BlockPos3 pos;
    private final Object inventory;
    private final Map<ItemKey, Integer> remaining;
    private final WalkAndOpenAction walk;
    private final GuiClickDriver clicks = new GuiClickDriver();
    private RequestTableBatch batch;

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
                              Map<ItemKey, Integer> remaining, BlockPos3 hint,
                              BlockPos3 source, String worldId, RequestTableOrders orders) {
        this.source = source;
        this.worldId = worldId;
        this.orders = orders;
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
                 FS + "compact.CompactingDrawerTile" -> true;
            default -> false;
        };
    }

    static RequestTableFetch find(Minecraft mc, BlockPos3 source, Map<ItemKey, Integer> needs, BlockPos3 hint)
            throws IOException {
        if (!RtsConfig.useLpRequestTable || !Loader.isModLoaded("LogisticsPipes")
                || source == null || source.y < 0 || source.y > 255 || needs.isEmpty()) return null;
        if (!drawer(loaded(mc, source))) return null;
        String world = StorageAccessConfig.get().worldId();
        if (world.isEmpty()) return null;
        RequestTableOrders orders = new RequestTableOrders(mc.mcDataDir.toPath().resolve("config/gtnhrts/lp_orders"),
                world, mc.thePlayer.getUniqueID());
        BlockPos3 required = null;
        boolean compatible = true;
        for (var entry : needs.entrySet()) {
            if (entry.getValue() <= 0) continue;
            ItemKey item = entry.getKey();
            if (item == null || item.isFluid() || item.meta == ItemKey.WILDCARD_META) {
                compatible = false;
                continue;
            }
            var order = orders.read(item.canonicalKey());
            if (order != null) {
                if (required != null && !required.equals(order.table())) throw new IOException("多个请求桌有未收齐订单，请分别收货");
                required = order.table();
            }
        }
        BlockPos3 table = compatible ? select(mc, source, required, needs) : null;
        if (table != null) {
            TileEntity tile = loaded(mc, table);
            if (tile != null) {
                try {
                    Object pipe = tile.getClass().getField("pipe").get(tile);
                    Object inv = pipe.getClass().getField("inv").get(pipe);
                    if (inv != null) return new RequestTableFetch(tile, table, inv, needs, hint, source, world, orders);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                    // 不兼容时仅在没有在途订单的情况下回退。
                }
            }
        }
        if (required != null) throw new IOException("未收齐订单，请核对原请求桌 " + required);
        return null;
    }

    private static TileEntity loaded(Minecraft mc, BlockPos3 pos) {
        if (!mc.theWorld.blockExists(pos.x, pos.y, pos.z)) return null;
        TileEntity tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        return tile == null || tile.isInvalid() ? null : tile;
    }

    private static BlockPos3 select(Minecraft mc, BlockPos3 source, BlockPos3 required, Map<ItemKey, Integer> needs) {
        double x = mc.thePlayer.posX, y = mc.thePlayer.posY, z = mc.thePlayer.posZ;
        BlockPos3 feet = new BlockPos3((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        Map<BlockPos3, Node> cache = new HashMap<>();
        return RequestTableNetwork.nearest(source, required, x, y, z,
                pos -> cache.computeIfAbsent(pos, p -> inspect(loaded(mc, p))), p -> allowed(p, feet, needs));
    }

    private static Node inspect(TileEntity tile) {
        if (tile == null) return null;
        if (drawer(tile)) return new Node(Kind.DRAWER, 0);
        String type = tile.getClass().getName();
        if (type.equals("logisticspipes.blocks.powertile.LogisticsPowerJunctionTileEntity")) return new Node(Kind.POWER, 0);
        if (!type.equals("logisticspipes.pipes.basic.LogisticsTileGenericPipe")) return null;
        try {
            Object pipe = tile.getClass().getField("pipe").get(tile);
            if (pipe == null) return null;
            Kind kind = RequestTableNetwork.pipeKind(pipe.getClass().getName());
            if (kind == null) return null;
            var connected = tile.getClass().getMethod("isPipeConnected", ForgeDirection.class);
            int mask = 0;
            for (ForgeDirection side : ForgeDirection.VALID_DIRECTIONS) {
                if (Boolean.TRUE.equals(connected.invoke(tile, side))) mask |= side.flag;
            }
            return new Node(kind, mask);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            return null;
        }
    }

    private static boolean allowed(BlockPos3 target, BlockPos3 feet, Map<ItemKey, Integer> needs) {
        for (Map.Entry<ItemKey, Integer> e : needs.entrySet()) {
            if (e.getValue() > 0 && !StorageAccessConfig.get().isStorageReadable(target, feet, e.getKey())) return false;
        }
        return true;
    }

    boolean hasPendingTransfer() {
        return destination != null || clicks.hasQueuedOps() || batch != null && batch.pending();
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
        for (ItemStack stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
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
        if (!worldId.equals(StorageAccessConfig.get().worldId()) || !drawer(loaded(mc, source))
                || !allowed(pos, null, remaining)) return fail("来源、维度或仓储权限已变更");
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
            batch = new RequestTableBatch();
            try {
                var pending = orders.read(key.canonicalKey());
                if (pending != null) {
                    if (!pos.equals(pending.table())) return fail("原请求桌已改变");
                    batch.start(pending.quantity(), pending.quantity(), pending.quantity());
                }
            } catch (IOException ex) {
                return fail("无法核对在途订单 " + ex.getMessage());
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
        boolean ordered = batch.pending();
        if (stableTicks < 8 || !batch.credit(gain, landed, need)) return fail("请核对背包内的 " + key.displayName);
        if (ordered) {
            try {
                orders.credit(key.canonicalKey(), pos, gain);
            } catch (IOException ex) {
                return fail("到货记录未更新，请核对 " + key.displayName);
            }
        }
        com.gtnhrts.world.StationRegistry.get().rememberMove(pos, key, -gain, false);
        ItemMovements.move(ItemMovements.Action.FETCH, key, gain, ItemMovements.at(pos, -1), ItemMovements.bag(-1));
        ProductionRecorder.observe(r -> r.transfer("FETCH", pos, key, gain));
        received = gain;
        remaining.put(key, need - gain);
        if (need == gain) key = null;
        destination = null;
        syncTicks = 0;
        return Status.RUNNING;
    }

    private Status collectOrRequest(Minecraft mc) {
        if (HotItemSafetyHelper.unsafeCarrier(mc.thePlayer, sample)) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            return fail(HotItemSafetyHelper.carrierWarning(sample));
        }
        int space = 0;
        Slot dst = null;
        for (Object o : window.inventorySlots) {
            Slot slot = (Slot) o;
            if (slot.inventory != mc.thePlayer.inventory || !slot.isItemValid(sample)) continue;
            ItemStack stack = slot.getStack();
            if (stack != null && !matches(stack)) continue;
            int capacity = Math.min(sample.getMaxStackSize(), slot.getSlotStackLimit()) - amount(slot);
            if (capacity <= 0) continue;
            space += capacity;
            if (dst == null || dst.getStack() == null) dst = slot;
        }
        if (dst == null) {
            full = true;
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            return fail("背包已满，无法取出 " + key.displayName);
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
            if (!pos.equals(select(mc, source, pos, remaining))) return fail("管网或供货权限已改变");
            destination = dst;
            slotBefore = amount(dst);
            before = count(mc);
            lastGain = stableTicks = syncTicks = 0;
            int room = Math.min(sample.getMaxStackSize(), dst.getSlotStackLimit()) - slotBefore;
            int move = batch.limitMove(Math.min(need, Math.min(amount(src), room)));
            clicks.enqueueMoveExact(window, src, dst, move);
        } else if (batch.timedOut()) {
            return fail(key.displayName + " 到货超时，保留原订单，检查供能和管网后重试");
        } else if (available == 0 && !batch.pending()) {
            if (!free) return fail("请求桌已满");
            if (!pos.equals(select(mc, source, pos, remaining))) return fail("管网或供货权限已改变");
            int quantity = batch.start(need, space, sample.getMaxStackSize());
            try {
                Runnable submit = Submit.prepare(mc, tile, sample, quantity);
                orders.submit(key.canonicalKey(), pos, quantity);
                submit.run();
            } catch (IOException ex) {
                return fail("无法登记订单，已停止发送 " + key.displayName);
            } catch (LinkageError | RuntimeException ex) {
                return fail("无法发送请求 " + ex.getClass().getSimpleName());
            }
        }
        return Status.RUNNING;
    }

    // Keep LP references out of classes loaded when the optional mod is absent.
    private static final class Submit {
        static Runnable prepare(Minecraft mc, TileEntity tile, ItemStack sample, int amount) {
            var packet = PacketHandler.getPacket(RequestSubmitPacket.class)
                    .setDimension(MainProxy.getDimensionForWorld(mc.theWorld))
                    .setStack(ItemIdentifier.get(sample).makeStack(amount)).setTilePos(tile);
            return () -> MainProxy.sendPacketToServer(packet);
        }
    }
}
