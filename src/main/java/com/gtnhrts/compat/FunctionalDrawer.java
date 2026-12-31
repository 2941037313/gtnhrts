package com.gtnhrts.compat;

import com.gtnhrts.compat.StorageDrawerBridge.TakeResult;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Rotation;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TankContainerFill.PourThenDrain;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.item.Item;
import net.minecraft.item.ItemTool;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.C0BPacketEntityAction;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.Vec3;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Functional Storage Classic 1.2.5. IInventory is a routed automation view, not the drawer face. */
public final class FunctionalDrawer {
    private static final String ROOT = "com.hfstudio.functionalstorage.";
    private static final String TILE = ROOT + "common.tile.";
    private static final String ENDER = TILE + "EnderDrawerTile";
    private static final String COMPACT = TILE + "compact.CompactingDrawerTile";
    private static final String FLUID = TILE + "FluidDrawerTile";

    private FunctionalDrawer() {}

    /** Only server time can rule out a second activation within the drawer's ten-tick sweep window. */
    public interface ServerTime {
        Activations gtnhrts$drawerActivations();
    }

    /** One connection's recent block activations. Left-click withdrawals never arm a double deposit. */
    public static final class Activations {
        private final java.util.Map<BlockPos3, RepeatGuard> recent = new java.util.HashMap<>();
        private long lastTick = Long.MIN_VALUE;

        public synchronized void sent(BlockPos3 pos) {
            recent.put(pos, new RepeatGuard(lastTick));
        }

        public synchronized void update(long tick) {
            lastTick = tick;
            recent.values().removeIf(guard -> guard.elapsed(tick));
        }

        public synchronized boolean ready(BlockPos3 pos) {
            return !recent.containsKey(pos);
        }

        public synchronized long lastTick() { return lastTick; }
    }

    public static long serverTick(Minecraft mc) {
        return mc.getNetHandler() instanceof ServerTime time
                ? time.gtnhrts$drawerActivations().lastTick() : Long.MIN_VALUE;
    }

    public static boolean canActivate(Minecraft mc, BlockPos3 pos, int waited) {
        return mc.getNetHandler() instanceof ServerTime time
                ? time.gtnhrts$drawerActivations().ready(pos) : waited >= 12;
    }

    public static final class RepeatGuard {
        private final long initial;
        private long first = Long.MIN_VALUE;

        public RepeatGuard(long initial) {
            this.initial = initial;
        }

        public boolean elapsed(long tick) {
            if (tick == Long.MIN_VALUE || tick == initial) return false;
            if (first == Long.MIN_VALUE || tick < first) first = tick;
            return tick - first > 10;
        }
    }

    static boolean itemFace(String name) {
        return name.equals(TILE + "WoodDrawerTile") || name.equals(TILE + "FramedDrawerTile")
                || name.equals(COMPACT) || name.equals(ENDER);
    }

    public static boolean isDrawer(TileEntity tile) {
        return tile != null && itemFace(tile.getClass().getName());
    }

    public static boolean isFluidDrawer(TileEntity tile) {
        return tile != null && FLUID.equals(tile.getClass().getName());
    }

    /** Adaptive faces and extension grids expose their controller's contents, even on WoodDrawer subclasses. */
    public static boolean networkView(String name) {
        return name.startsWith(TILE + "controller.") || name.startsWith(TILE + "Adaptive");
    }

    public static boolean shared(String tileKey) {
        return tileKey != null && tileKey.startsWith(ENDER + "#");
    }

    /** Only read the existing frequency. getOrCreateFrequency would mutate the tile. */
    public static String sharedKey(TileEntity tile) {
        if (tile == null || !ENDER.equals(tile.getClass().getName())) return null;
        try {
            Object frequency = Api.FREQUENCY.invoke(tile);
            return frequency instanceof UUID ? ENDER + "#" + frequency : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static final class Api {
        private static final Class<?> BASE = type("common.tile.base.ControllableDrawerTile");
        private static final Class<?> HANDLER = type("api.storage.IStorageHandler");
        private static final Class<?> STACK = type("api.storage.BigItemStack");
        private static final Class<?> LIQUID = type("api.storage.BigFluidStack");
        private static final Class<?> BLOCK = type("common.block.base.DrawerBlock");
        private static final Class<?> UPGRADE = type("api.upgrade.IStorageUpgrade");
        private static final Method ITEMS = method(BASE, "getItemHandler");
        private static final Method FLUIDS = method(BASE, "getFluidHandler");
        private static final Method CREATIVE = method(BASE, "isCreative");
        private static final Method VOID = method(BASE, "voidsOverflow");
        private static final Method COUNT = method(HANDLER, "getStorageCount");
        private static final Method SNAPSHOT = method(HANDLER, "getSnapshot", int.class);
        private static final Method CAPACITY = method(HANDLER, "getCapacity", int.class);
        private static final Method LOCKED = method(HANDLER, "isLocked", int.class);
        private static final Method TEMPLATE = method(STACK, "getTemplate");
        private static final Method AMOUNT = method(STACK, "getAmount");
        private static final Method FLUID_TEMPLATE = method(LIQUID, "getTemplate");
        private static final Method FLUID_AMOUNT = method(LIQUID, "getAmount");
        private static final Method FRONT = method(BLOCK, "getFrontFacing", int.class);
        private static final Method SLOT = method(BLOCK, "getHitSlot", int.class, int.class,
                double.class, double.class, double.class);
        private static final Method FREQUENCY = method(type("common.tile.EnderDrawerTile"), "getFrequency");

        private static Class<?> type(String name) {
            try {
                return Class.forName(ROOT + name, false, FunctionalDrawer.class.getClassLoader());
            } catch (ClassNotFoundException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private static Method method(Class<?> target, String name, Class<?>... parameters) {
            try {
                return target.getMethod(name, parameters);
            } catch (NoSuchMethodException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }

    public record Slot(int index, ItemStack template, long amount, long capacity, boolean locked) {
        public int count() {
            return (int) Math.min(UnifiedStorageBridge.MAX_SAFE_READ_COUNT, amount);
        }

        public boolean empty() { return template == null && !locked && capacity > 0; }

        public boolean matches(ItemStack stack) {
            return template != null && template.isItemEqual(stack) && ItemStack.areItemStackTagsEqual(template, stack);
        }
    }

    /** Keep the uncapped slot amount, even when the public stock is at the display limit. */
    public record Transfer(TileEntity tile, String frequency, Slot before, ItemStack sample, int held, int delta) {
        public static Transfer begin(Minecraft mc, TileEntity tile, Slot slot, ItemStack sample, int toPlayer) {
            return new Transfer(tile, sharedKey(tile), slot, sample.copy(), count(mc, sample), toPlayer);
        }

        private static int count(Minecraft mc, ItemStack sample) {
            int total = 0;
            for (ItemStack stack : mc.thePlayer.inventory.mainInventory) {
                if (stack != null && sample.isItemEqual(stack) && ItemStack.areItemStackTagsEqual(stack, sample))
                    total += stack.stackSize;
            }
            return total;
        }

        public boolean matchesInventory(Minecraft mc, TileEntity current, int change) {
            return tile == current && java.util.Objects.equals(frequency, sharedKey(tile))
                    && count(mc, sample) - held == change;
        }

        public boolean confirmed(Minecraft mc, TileEntity current) {
            if (!matchesInventory(mc, current, delta)) return false;
            View view = read(tile);
            if (view == null || view.slots.size() <= before.index) return false;
            Slot after = view.slots.get(before.index);
            return (after.matches(sample) || after.amount == 0 && after.template == null)
                    && before.amount - after.amount == (view.creative && delta > 0 ? 0 : delta);
        }
    }

    /** A zero-quantity template is a filter. Never reset it or add it to stock. */
    public record View(List<Slot> slots, boolean creative, boolean voidOverflow, boolean compact) {
        public int freeSlots() {
            if (creative || voidOverflow || compact) return 0;
            int n = 0;
            for (Slot slot : slots) if (slot.empty()) n++;
            return n;
        }

        public Slot destination(ItemStack stack) {
            if (creative || voidOverflow || stack == null || stack.stackSize <= 0
                    || stack.stackSize > stack.getMaxStackSize()) return null;
            Slot firstEmpty = null;
            for (Slot slot : slots) {
                if (slot.capacity - slot.amount < stack.stackSize) continue;
                if (slot.matches(stack)) return slot;
                if (!compact && slot.empty() && firstEmpty == null) firstEmpty = slot;
            }
            return firstEmpty;
        }

        public StorageDrawerBridge.SlotMatch find(ItemKey wanted) {
            for (Slot slot : slots) {
                if (slot.amount > 0 && ItemKeyAdapter.stackMatches(slot.template, wanted))
                    return new StorageDrawerBridge.SlotMatch(slot.index, slot.template, slot.count());
            }
            return null;
        }
    }

    /** Null means no complete, usable read. Do not fall back to the virtual input/output slots. */
    public static View read(TileEntity tile) {
        if (!isDrawer(tile) || tile.isInvalid()) return null;
        try {
            Object handler = Api.ITEMS.invoke(tile);
            int size = (int) Api.COUNT.invoke(handler);
            if (size < 1 || size > 4) return null;
            List<Slot> slots = new ArrayList<>(size);
            for (int index = 0; index < size; index++) {
                Object raw = Api.SNAPSHOT.invoke(handler, index);
                ItemStack template = (ItemStack) Api.TEMPLATE.invoke(raw);
                long amount = (long) Api.AMOUNT.invoke(raw);
                long capacity = (long) Api.CAPACITY.invoke(handler, index);
                if (amount < 0 || capacity < 0 || template == null && amount > 0
                        || template != null && template.getItem() == null) return null;
                slots.add(new Slot(index, template, amount, capacity, (boolean) Api.LOCKED.invoke(handler, index)));
            }
            return new View(slots, (boolean) Api.CREATIVE.invoke(tile), (boolean) Api.VOID.invoke(tile),
                    COMPACT.equals(tile.getClass().getName()));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    public static Slot destination(TileEntity tile, ItemStack stack) {
        View view = read(tile);
        if (view == null || stack == null || stack.getItem() == null || Api.UPGRADE.isInstance(stack.getItem())
                || stack.getItem().getClass().getName().startsWith(ROOT + "common.item.")
                && stack.getItem().getClass().getName().endsWith("ToolItem")) return null;
        return view.destination(stack);
    }

    public record Tank(int index, FluidStack template, long amount, long capacity, boolean locked) {
        public ItemKey key() {
            return template == null || template.tag != null ? null : ItemKeyAdapter.fromFluid(template);
        }

        public FluidStack offered() {
            if (amount <= 0 || key() == null) return null;
            var copy = template.copy();
            copy.amount = (int) Math.min(Integer.MAX_VALUE, amount);
            return copy;
        }
    }

    public record Tanks(List<Tank> slots, boolean creative, boolean voidOverflow) {
        public record Withdrawal(UnifiedStorageBridge.FluidExchange net, PourThenDrain refill) {}

        public UnifiedStorageBridge.FluidExchange withdrawal(Tank tank, ItemStack source, int need) {
            var plan = planWithdrawal(tank, source, need);
            return plan == null ? null : plan.net();
        }

        public Withdrawal planWithdrawal(Tank tank, ItemStack source, int need) {
            if (creative || tank == null || need <= 0 || tank.amount <= 0 || tank.amount > tank.capacity) return null;
            var held = ItemKeyAdapter.getContainedFluid(source);
            if (held != null) {
                if (voidOverflow || source.stackSize != 1 || tank.key() == null) return null;
                // Functional Storage 1.2.5 的 insertMutable 要求整罐存入，放不下时直接尝试 fillMutable。
                if (held.amount <= tank.capacity - tank.amount) {
                    var plan = PourThenDrain.simulate(source, tank.offered(), tank.amount, tank.capacity, need);
                    if (plan == null || plan.poured() != held.amount) return null;
                    var net = UnifiedStorageBridge.FluidExchange.verified(source.copy(), plan.result(),
                            tank.offered(), plan.gain(), false);
                    return net == null ? null : new Withdrawal(net, plan);
                }
            }
            var result = exchange(source, tank.offered(), !voidOverflow);
            return result != null && !result.deposit() && result.amount() <= need ? new Withdrawal(result, null) : null;
        }

        public Tank destination(ItemKey fluid, int amount) {
            if (creative || voidOverflow || fluid == null || !fluid.isFluid() || amount <= 0) return null;
            Tank unused = null;
            for (Tank tank : slots) {
                if (tank.capacity - tank.amount < amount) continue;
                if (fluid.equals(tank.key())) return tank;
                if (unused == null && tank.template == null && !tank.locked) unused = tank;
            }
            return unused;
        }

        public void addStock(java.util.Map<ItemKey, Integer> counts) {
            if (creative) return;
            for (Tank tank : slots) {
                var key = tank.key();
                if (key != null && tank.amount > 0) counts.merge(key, (int) Math.min(1_000_000_000L, tank.amount),
                        (a, b) -> (int) Math.min(1_000_000_000L, (long) a + b));
            }
        }
    }

    /** The generic Forge tank view loses the drawer's face and slot identity. */
    public static Tanks tanks(TileEntity tile) {
        if (!isFluidDrawer(tile) || tile.isInvalid()) return null;
        try {
            Object handler = Api.FLUIDS.invoke(tile);
            int size = (int) Api.COUNT.invoke(handler);
            if (size < 1 || size > 4) return null;
            List<Tank> tanks = new ArrayList<>(size);
            for (int index = 0; index < size; index++) {
                Object raw = Api.SNAPSHOT.invoke(handler, index);
                FluidStack template = (FluidStack) Api.FLUID_TEMPLATE.invoke(raw);
                long amount = (long) Api.FLUID_AMOUNT.invoke(raw);
                long capacity = (long) Api.CAPACITY.invoke(handler, index);
                if (amount < 0 || capacity < 0 || template == null && amount > 0
                        || template != null && template.getFluid() == null) return null;
                tanks.add(new Tank(index, template, amount, capacity, (boolean) Api.LOCKED.invoke(handler, index)));
            }
            return new Tanks(tanks, (boolean) Api.CREATIVE.invoke(tile), (boolean) Api.VOID.invoke(tile));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    /** A fluid drawer offers the entire slot, not an arbitrary requested volume. Never simulate on a live stack. */
    public static UnifiedStorageBridge.FluidExchange exchange(ItemStack source, FluidStack offered) {
        return exchange(source, offered, false);
    }

    private static UnifiedStorageBridge.FluidExchange exchange(ItemStack source, FluidStack offered, boolean refill) {
        if (source == null || source.stackSize <= 0 || source.getItem() == null) return null;
        try {
            ItemStack input = source.copy();
            input.stackSize = 1;
            if (!ItemKeyAdapter.canSupplyMachineFluid(input.copy())) return null;
            boolean deposit = offered == null;
            FluidStack contained = ItemKeyAdapter.getContainedFluid(input.copy());
            var fluid = deposit ? contained : offered;
            if (fluid == null || fluid.amount <= 0 || fluid.getFluid() == null || fluid.tag != null
                    || !deposit && contained != null && (!refill || !contained.isFluidEqual(fluid)
                    || !ItemKeyAdapter.isBulkFluidCarrier(input))) return null;
            ItemStack result = input.copy();
            int amount;
            if (input.getItem() instanceof IFluidContainerItem container) {
                if (deposit) {
                    var drained = container.drain(result, fluid.amount, true);
                    if (drained == null || !fluid.isFluidEqual(drained)) return null;
                    amount = drained.amount;
                } else amount = container.fill(result, fluid.copy(), true);
            } else if (deposit) {
                result = FluidContainerRegistry.drainFluidContainer(result);
                amount = fluid.amount;
            } else {
                if (!FluidContainerRegistry.isEmptyContainer(result)) return null;
                result = FluidContainerRegistry.fillFluidContainer(fluid.copy(), result);
                if (result == null) return null;
                var filled = FluidContainerRegistry.getFluidForFilledItem(result);
                if (filled == null) return null;
                amount = filled.amount;
            }
            return UnifiedStorageBridge.FluidExchange.verified(input, result, fluid, amount, deposit);
        } catch (RuntimeException | LinkageError unsupported) {
            return null;
        }
    }

    static int front(TileEntity tile) {
        try {
            return ((ForgeDirection) Api.FRONT.invoke(null, tile.getBlockMetadata())).ordinal();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return -1;
        }
    }

    private static int resolve(Block block, int metadata, int side, double x, double y, double z) {
        try {
            return (int) Api.SLOT.invoke(block, metadata, side, x, y, z);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return -1;
        }
    }

    /** Ask the installed block about wall, floor and ceiling rotations. Never guess a fallback slot. */
    static float[] point(TileEntity tile, int slot) {
        int side = front(tile);
        if (side < 0 || slot < 0) return null;
        for (float[] uv : StorageDrawerBridge.HitCoordMath.candidateUvsForDrawerCount(4)) {
            float[] p = StorageDrawerBridge.HitCoordMath.facePoint(side, uv[0], uv[1], false);
            if (resolve(tile.getBlockType(), tile.getBlockMetadata(), side, p[0], p[1], p[2]) == slot) return p;
        }
        return null;
    }

    public static InputOverrideHandler.AimHit aim(Minecraft mc, BlockPos3 pos, TileEntity tile, int slot) {
        float[] point = point(tile, slot);
        if (point == null || mc.playerController == null || mc.thePlayer.boundingBox == null) return null;
        double reach = mc.playerController.getBlockReachDistance();
        return aimFrom(mc, pos, tile, slot, point, InputOverrideHandler.getEyePosition(mc.thePlayer),
                isDrawer(tile) ? takeReach(reach) : reach);
    }

    // GTNeverReset 的万能杖可临时增加 8 格触距。切换到空手或普通物品时不能沿用这段距离。
    static double takeReach(double reach) { return Math.min(4.5D, reach); }

    public static BlockPos3 standForTake(Minecraft mc, BlockPos3 pos, TileEntity tile, int slot) {
        float[] point = point(tile, slot);
        if (point == null || mc.playerController == null) return null;
        double reach = takeReach(mc.playerController.getBlockReachDistance()) - 0.35D;
        return InputOverrideHandler.findBestLineOfSightStandPosForSide(mc, pos, ForgeDirection.getOrientation(front(tile)),
                false, true, eye -> aimFrom(mc, pos, tile, slot, point, eye, reach) != null);
    }

    private static InputOverrideHandler.AimHit aimFrom(Minecraft mc, BlockPos3 pos, TileEntity tile, int slot,
                                                       float[] point, Vec3 eye, double reach) {
        Rotation look = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord,
                pos.x + point[0], pos.y + point[1], pos.z + point[2]);
        var hit = InputOverrideHandler.rayTraceFromEye(mc.theWorld, eye, look, reach);
        if (hit == null || hit.blockX != pos.x || hit.blockY != pos.y || hit.blockZ != pos.z
                || hit.sideHit != front(tile) || resolve(tile.getBlockType(), tile.getBlockMetadata(), hit.sideHit,
                hit.hitVec.xCoord - pos.x, hit.hitVec.yCoord - pos.y, hit.hitVec.zCoord - pos.z) != slot) return null;
        return new InputOverrideHandler.AimHit(look, hit);
    }

    // DrawerClickHandler 拦截连接工具。GT 工具和万能杖还可能通过 Forge 或方块破坏回调处理左键。
    private static boolean ordinaryItem(ItemStack stack) {
        Item item = stack.getItem();
        if (item == null || item instanceof ItemTool || item instanceof net.minecraft.item.ItemSword) return false;
        try {
            if (!item.getToolClasses(stack).isEmpty()) return false;
            for (Class<?> type = item.getClass(); type != Item.class; type = type.getSuperclass()) {
                if (type.getName().startsWith(ROOT + "common.item.") && type.getName().endsWith("ToolItem")) return false;
                for (Method method : type.getDeclaredMethods()) {
                    switch (method.getName()) {
                        case "onBlockStartBreak", "onBlockDestroyed", "func_150894_a", "onEntitySwing",
                                "onLeftClick", "onLeftClickEntity" -> { return false; }
                    }
                }
            }
            return true;
        } catch (RuntimeException | LinkageError unsupported) {
            return false;
        }
    }

    /** The server ray-traces the player's look on a vanilla left click. It has no StorageDrawers click packet. */
    static TakeResult take(Minecraft mc, BlockPos3 pos, TileEntity tile, int slot, boolean whole) {
        var player = mc.thePlayer;
        if (player.capabilities.isCreativeMode) return TakeResult.CREATIVE;
        if (player.inventory.getItemStack() != null) return TakeResult.CURSOR;
        if (HeadlessContainerHelper.isServerContainerOpen(mc)) return TakeResult.WINDOW;
        if (mc.getNetHandler() == null || mc.playerController == null) return TakeResult.DISCONNECTED;
        if (player.isUsingItem() || player.ridingEntity != null) return TakeResult.BUSY;
        int previous = player.inventory.currentItem;
        boolean sneaking = player.isSneaking();
        boolean toggled = false;
        boolean synced = false;
        try {
            boolean tested = false, safe = false;
            for (int pass = 0; pass < 2 && !safe; pass++) {
                for (int i = 0; i < 9; i++) {
                    ItemStack stack = player.inventory.mainInventory[i];
                    if (pass == 0 ? stack != null : stack == null || !ordinaryItem(stack)) continue;
                    player.inventory.currentItem = i;
                    tested = true;
                    float speed = tile.getBlockType().getPlayerRelativeBlockHardness(player, mc.theWorld, pos.x, pos.y, pos.z);
                    if (speed < 1.0F) {
                        safe = true;
                        break;
                    }
                }
            }
            if (!safe) return tested ? TakeResult.INSTANT_BREAK : TakeResult.NO_HAND;
            var target = aim(mc, pos, tile, slot);
            if (target == null) return TakeResult.MISS;
            mc.playerController.updateController();
            synced = true;
            NavigationEngine.get().input().faceInteraction(player, target.rotation);
            InputOverrideHandler.syncPlayerPosAndLookPacket(mc, target.rotation);
            if (sneaking != whole) {
                mc.getNetHandler().addToSendQueue(new C0BPacketEntityAction(player, whole ? 1 : 2));
                toggled = true;
            }
            player.swingItem();
            mc.playerController.clickBlock(pos.x, pos.y, pos.z, target.hit.sideHit);
            mc.playerController.resetBlockRemoving();
            return TakeResult.SENT;
        } finally {
            if (toggled) mc.getNetHandler().addToSendQueue(new C0BPacketEntityAction(player, sneaking ? 1 : 2));
            player.inventory.currentItem = previous;
            if (synced) mc.playerController.updateController();
        }
    }
}
