package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.world.ToolSet1710;
import com.gtnhrts.execution.HeadlessContainerHelper;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraftforge.fluids.FluidStack;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-client soft-reflection compatibility bridge for GTNH 2.9.0 backpack &amp; portable storage mods (Bug #14):
 * <ul>
 *   <li>Adventure Backpack (worn via {@code Wearing}, carried in inventory/Baubles, or placed block; includes fluid tanks)</li>
 *   <li>Forestry Backpacks (Miner's / Digger's / Forester's / Hunter's / Adventurer's / Builder's / Apiarist's / Woven)</li>
 *   <li>Extra Utilities Golden Bag of Holding ({@code items_0..items_53})</li>
 *   <li>Tinkers' Construct Knapsack ({@code ArmorProxyClient.knapsack} / {@code TPlayerStats} + {@code AccessoryInventoryPacket(102)})</li>
 *   <li>Eydamos Backpacks! mod (carried in inventory + worn personal slot via {@code GuiHelper.sendOpenPersonalGui})</li>
 *   <li>EnderStorage Ender Pouch (cached on open + right-click open)</li>
 *   <li>Et Futurum Shulker Box ({@code BlockEntityTag.Items}) &amp; GregTech Toolbox ({@code Inventory.Items})</li>
 *   <li>Generic NBT backpacks / satchels / pouches ({@code Items} / {@code Inventory} / {@code inventory} / {@code ItemList})</li>
 * </ul>
 * Each carried or worn backpack gets a deterministic zero-walk virtual {@link BlockPos3} at {@code y == -1100},
 * allowing {@link com.gtnhrts.world.StationRegistry}, {@link com.gtnhrts.recipe.ProductionPlanner}, and
 * {@link com.gtnhrts.execution.actions.StorageFetchAction} to read AND legitimately withdraw items in-place!
 */
public final class BackpackStorageBridge {
    /** Sentinel Y coordinate for all virtual carried/worn backpack stations (mirrors AE2_WIRELESS_POS y=-1000). */
    public static final int VIRTUAL_BACKPACK_Y = -1100;

    public static final int KIND_MAIN_INV = 0;
    public static final int KIND_WORN_ADVENTURE = 1;
    public static final int KIND_WORN_TIC_KNAPSACK = 2;
    public static final int KIND_WORN_EYDAMOS = 3;
    public static final int KIND_BAUBLES = 4;

    private BackpackStorageBridge() {}

    /** Descriptor for a carried or worn backpack on the local player. */
    public static final class CarriedBackpack {
        public final BlockPos3 virtualPos;
        public final String displayName;
        public final int kind;
        public final int slotIndex;
        public final boolean clientNbtReadable;
        public final Map<ItemKey, Integer> liveContents;

        public CarriedBackpack(BlockPos3 virtualPos, String displayName, int kind, int slotIndex,
                               boolean clientNbtReadable, Map<ItemKey, Integer> liveContents) {
            this.virtualPos = virtualPos;
            this.displayName = displayName;
            this.kind = kind;
            this.slotIndex = slotIndex;
            this.clientNbtReadable = clientNbtReadable;
            this.liveContents = liveContents;
        }
    }

    public static BlockPos3 virtualPos(int kind, int slotIndex) {
        return new BlockPos3(slotIndex, VIRTUAL_BACKPACK_Y, kind);
    }

    public static boolean isVirtualBackpackPos(BlockPos3 pos) {
        return WorldStation.isVirtualBackpackPos(pos);
    }

    /** Pure-Java headless-testable backpack classifier (zero Minecraft class references, Bug #14). */
    public static final class Classifier {
        private Classifier() {}

        public static boolean isBackpackClassOrRegistry(String className, String registryName) {
            String cls = className != null ? className.toLowerCase(Locale.ROOT) : "";
            String reg = registryName != null ? registryName.toLowerCase(Locale.ROOT) : "";
            if (cls.contains("adventurebackpack") || cls.contains("eydamos.backpack")
                    || cls.contains("forestry.storage.items.itembackpack")
                    || cls.contains("itemgoldenbag") || cls.contains("itemenderpouch")
                    || cls.contains("itemblockshulkerbox") || cls.contains("itemgttoolbox")
                    || cls.contains("itemknapsack") || cls.contains("itemsatchel")
                    || cls.contains("itembackpack") || cls.contains("itempouch")
                    || cls.contains("itemflowerbag") || cls.contains("itemfocuspouch")) {
                return true;
            }
            return reg.contains("backpack") || reg.contains("golden_bag") || reg.contains("enderpouch")
                    || reg.contains("shulker_box") || reg.contains("knapsack") || reg.contains("satchel")
                    || reg.contains("gt.toolbox") || reg.contains("gt.item_toolbox");
        }
    }

    public static boolean isBackpackClassOrRegistry(String className, String registryName) {
        return Classifier.isBackpackClassOrRegistry(className, registryName);
    }

    /** Returns true if {@code stack} is any supported backpack, portable bag, pouch, knapsack, or shulker box. */
    public static boolean isAnyBackpackItem(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String cls = stack.getItem().getClass().getName();
        String reg = "";
        try {
            Object name = net.minecraft.item.Item.itemRegistry.getNameForObject(stack.getItem());
            if (name != null) reg = String.valueOf(name);
        } catch (Throwable ignored) {}
        return isBackpackClassOrRegistry(cls, reg);
    }

    /** Returns true if {@code stack} is a server-only backpack (Eydamos / Ender Pouch) whose contents live server-side until opened. */
    public static boolean isServerSyncedCarriedBackpack(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String cls = stack.getItem().getClass().getName().toLowerCase(Locale.ROOT);
        return cls.contains("eydamos.backpack") || cls.contains("itemenderpouch");
    }

    /**
     * Scans the player's main inventory, worn Adventure Backpack, Tinkers' Construct Knapsack,
     * Eydamos worn personal backpack, and Baubles slots to enumerate all active portable storages.
     */
    public static List<CarriedBackpack> scanPlayerBackpacks(EntityPlayer player) {
        List<CarriedBackpack> out = new ArrayList<>();
        if (player == null) return out;

        // 1. Main inventory backpacks (Adventure Backpack, Forestry, Golden Bag, Eydamos, Ender Pouch, Shulker, GT Toolbox, Satchel...)
        if (player.inventory != null && player.inventory.mainInventory != null) {
            for (int i = 0; i < player.inventory.mainInventory.length; i++) {
                ItemStack st = player.inventory.mainInventory[i];
                if (st == null || st.stackSize <= 0 || !isAnyBackpackItem(st)) continue;
                boolean serverOnly = isServerSyncedCarriedBackpack(st);
                Map<ItemKey, Integer> live = serverOnly ? null : readItemStackBackpackContents(st);
                String name = safeDisplayName(st, "背包 #" + i);
                out.add(new CarriedBackpack(virtualPos(KIND_MAIN_INV, i), name, KIND_MAIN_INV, i, !serverOnly, live));
            }
        }

        // 2. Worn Adventure Backpack (com.darkona.adventurebackpack.util.Wearing)
        try {
            Class<?> wearingCls = Class.forName("com.darkona.adventurebackpack.util.Wearing");
            Method getWearing = wearingCls.getMethod("getWearingBackpack", EntityPlayer.class);
            Object wornObj = getWearing.invoke(null, player);
            if (wornObj instanceof ItemStack) {
                ItemStack worn = (ItemStack) wornObj;
                Map<ItemKey, Integer> live = readItemStackBackpackContents(worn);
                out.add(new CarriedBackpack(
                        virtualPos(KIND_WORN_ADVENTURE, 0),
                        safeDisplayName(worn, "冒险者背包(穿戴)"),
                        KIND_WORN_ADVENTURE, 0, true, live));
            }
        } catch (Throwable ignored) {}

        // 3. Tinkers' Construct Worn Knapsack (tconstruct.armor.ArmorProxyClient.knapsack / TPlayerStats)
        try {
            Map<ItemKey, Integer> knapsackItems = readTinkersKnapsackContents(player);
            if (knapsackItems != null) {
                out.add(new CarriedBackpack(
                        virtualPos(KIND_WORN_TIC_KNAPSACK, 0),
                        "匠魂行囊(Knapsack)",
                        KIND_WORN_TIC_KNAPSACK, 0, true, knapsackItems));
            }
        } catch (Throwable ignored) {}

        // 4. Eydamos Worn Personal Backpack (detectable if mod is loaded; contents cached on open)
        if (isEydamosBackpackModLoaded()) {
            out.add(new CarriedBackpack(
                    virtualPos(KIND_WORN_EYDAMOS, 0),
                    "个人穿戴背包(Backpack)",
                    KIND_WORN_EYDAMOS, 0, false, null));
        }

        // 5. Baubles slots (in case a Forestry / Adventure / Satchel bag is worn in a BaublesExpanded slot)
        try {
            Class<?> baublesApi = Class.forName("baubles.api.BaublesApi");
            Method getBaubles = baublesApi.getMethod("getBaubles", EntityPlayer.class);
            Object invObj = getBaubles.invoke(null, player);
            if (invObj instanceof IInventory) {
                IInventory inv = (IInventory) invObj;
                for (int i = 0; i < inv.getSizeInventory(); i++) {
                    ItemStack st = inv.getStackInSlot(i);
                    if (st == null || st.stackSize <= 0 || !isAnyBackpackItem(st)) continue;
                    boolean serverOnly = isServerSyncedCarriedBackpack(st);
                    Map<ItemKey, Integer> live = serverOnly ? null : readItemStackBackpackContents(st);
                    out.add(new CarriedBackpack(
                            virtualPos(KIND_BAUBLES, i),
                            safeDisplayName(st, "饰品栏背包 #" + i),
                            KIND_BAUBLES, i, !serverOnly, live));
                }
            }
        } catch (Throwable ignored) {}

        return out;
    }

    /**
     * Reads all readable item stacks (and Adventure Backpack fluid tanks) stored inside a carried backpack's NBT.
     * Supports Adventure Backpack, Forestry Backpacks, ExtraUtils Golden Bag of Holding, Et Futurum Shulker Box,
     * GT Toolbox, and generic NBT list formats.
     */
    public static Map<ItemKey, Integer> readItemStackBackpackContents(ItemStack backpack) {
        Map<ItemKey, Integer> counts = new LinkedHashMap<>();
        if (backpack == null || !backpack.hasTagCompound()) return counts;
        NBTTagCompound tag = backpack.getTagCompound();
        if (tag == null) return counts;

        // 1. Adventure Backpack: wearableData.inventory (slots 0..38) + leftTank/rightTank fluids
        if (tag.hasKey("wearableData", 10)) {
            NBTTagCompound wd = tag.getCompoundTag("wearableData");
            if (wd.hasKey("inventory", 9)) {
                NBTTagList list = wd.getTagList("inventory", 10);
                for (int i = 0; i < list.tagCount(); i++) {
                    NBTTagCompound itemTag = list.getCompoundTagAt(i);
                    int slot = itemTag.hasKey("Slot") ? (itemTag.getByte("Slot") & 0xFF) : i;
                    // Adventure Backpack: slots 0..38 are main storage; 39..47 are 3x3 crafting grid; 48+ are tank I/O
                    if (slot >= 39) continue;
                    addStackToCounts(counts, ItemStack.loadItemStackFromNBT(itemTag));
                }
            }
            readFluidTankTag(counts, wd, "leftTank");
            readFluidTankTag(counts, wd, "rightTank");
            return counts;
        }

        // 2. Forestry Backpacks: Slots compound with base-36 keys ("0".."z", "10"..)
        if (tag.hasKey("Slots", 10)) {
            NBTTagCompound slotsTag = tag.getCompoundTag("Slots");
            for (int i = 0; i < 64; i++) {
                String k = Integer.toString(i, 36);
                if (slotsTag.hasKey(k, 10)) {
                    addStackToCounts(counts, ItemStack.loadItemStackFromNBT(slotsTag.getCompoundTag(k)));
                }
            }
            return counts;
        }

        // 3. Extra Utilities Golden Bag of Holding: items_0..items_53
        boolean sawGoldenBagKeys = false;
        for (int i = 0; i < 54; i++) {
            String k = "items_" + i;
            if (tag.hasKey(k, 10)) {
                sawGoldenBagKeys = true;
                addStackToCounts(counts, ItemStack.loadItemStackFromNBT(tag.getCompoundTag(k)));
            }
        }
        if (sawGoldenBagKeys) return counts;

        // 4. Et Futurum Shulker Box: BlockEntityTag.Items
        if (tag.hasKey("BlockEntityTag", 10)) {
            NBTTagCompound bet = tag.getCompoundTag("BlockEntityTag");
            if (bet.hasKey("Items", 9)) {
                readNbtItemList(counts, bet.getTagList("Items", 10));
                return counts;
            }
        }

        // 5. GregTech Toolbox: Inventory.Items
        if (tag.hasKey("Inventory", 10)) {
            NBTTagCompound invTag = tag.getCompoundTag("Inventory");
            if (invTag.hasKey("Items", 9)) {
                readNbtItemList(counts, invTag.getTagList("Items", 10));
                return counts;
            }
        }

        // 6. Generic NBT tag lists used by Satchels, Iron Backpacks, ProjectRed, BetterStorage, Botania/Thaumcraft pouches
        String[] listKeys = { "Items", "Inventory", "inventory", "ItemList", "items", "Contents" };
        for (String lk : listKeys) {
            if (tag.hasKey(lk, 9)) {
                readNbtItemList(counts, tag.getTagList(lk, 10));
                if (!counts.isEmpty()) return counts;
            }
        }
        return counts;
    }

    private static Map<ItemKey, Integer> readTinkersKnapsackContents(EntityPlayer player) {
        try {
            // Check whether the player actually wears a Knapsack in TConstruct ArmorExtended slot 2
            Class<?> statsCls = Class.forName("tconstruct.armor.player.TPlayerStats");
            Method mGet = statsCls.getMethod("get", EntityPlayer.class);
            Object stats = mGet.invoke(null, player);
            IInventory armorInv = null;
            IInventory knapsackInv = null;
            if (stats != null) {
                Field fArmor = statsCls.getField("armor");
                Field fKnap = statsCls.getField("knapsack");
                Object a = fArmor.get(stats);
                Object k = fKnap.get(stats);
                if (a instanceof IInventory) armorInv = (IInventory) a;
                if (k instanceof IInventory) knapsackInv = (IInventory) k;
            }
            if (knapsackInv == null) {
                Class<?> clientProxy = Class.forName("tconstruct.armor.ArmorProxyClient");
                Object k = clientProxy.getField("knapsack").get(null);
                Object a = clientProxy.getField("armorExtended").get(null);
                if (k instanceof IInventory) knapsackInv = (IInventory) k;
                if (a instanceof IInventory) armorInv = (IInventory) a;
            }
            if (knapsackInv == null) return null;
            if (armorInv != null) {
                ItemStack slot2 = armorInv.getStackInSlot(2);
                if (slot2 == null || slot2.stackSize <= 0) return null;
            }
            Map<ItemKey, Integer> counts = new LinkedHashMap<>();
            for (int i = 0; i < knapsackInv.getSizeInventory(); i++) {
                addStackToCounts(counts, knapsackInv.getStackInSlot(i));
            }
            return counts;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Attempts to open a virtual carried/worn backpack GUI legitimately on the server (zero walking!).
     *
     * @return {@code 1} if an open packet / right-click was sent (caller should wait for container sync),
     *         {@code 0} if a hotbar swap was performed (retry in 3 ticks),
     *         {@code -1} if the backpack is no longer present or cannot be opened.
     */
    public static int tryOpenVirtualBackpack(Minecraft mc, BlockPos3 vpos) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || !isVirtualBackpackPos(vpos)) {
            return -1;
        }
        int kind = vpos.z;
        int slotIdx = vpos.x;

        if (kind == KIND_WORN_ADVENTURE) {
            try {
                Class<?> modNetCls = Class.forName("com.darkona.adventurebackpack.init.ModNetwork");
                Object net = modNetCls.getField("net").get(null);
                Class<?> msgCls = Class.forName("com.darkona.adventurebackpack.network.GUIPacket$GUImessage");
                Constructor<?> ctor = msgCls.getConstructor(byte.class, byte.class);
                // GUIPacket.BACKPACK_GUI = 1, GUIPacket.FROM_WEARING = 0
                Object msg = ctor.newInstance((byte) 1, (byte) 0);
                Method sendToServer = net.getClass().getMethod("sendToServer",
                        Class.forName("cpw.mods.fml.common.network.simpleimpl.IMessage"));
                sendToServer.invoke(net, msg);
                return 1;
            } catch (Throwable t) {
                GtnhRtsMod.LOG.debug("[BackpackBridge] Failed to open worn Adventure Backpack: {}", t.getMessage());
                return -1;
            }
        }

        if (kind == KIND_WORN_TIC_KNAPSACK) {
            try {
                Class<?> tcCls = Class.forName("tconstruct.TConstruct");
                Object pipeline = tcCls.getField("packetPipeline").get(null);
                Class<?> pktCls = Class.forName("tconstruct.util.network.AccessoryInventoryPacket");
                Object pkt = pktCls.getConstructor(int.class).newInstance(102);
                Method send = pipeline.getClass().getMethod("sendToServer",
                        Class.forName("mantle.common.network.AbstractPacket"));
                send.invoke(pipeline, pkt);
                return 1;
            } catch (Throwable t) {
                GtnhRtsMod.LOG.debug("[BackpackBridge] Failed to open TConstruct Knapsack: {}", t.getMessage());
                return -1;
            }
        }

        if (kind == KIND_WORN_EYDAMOS) {
            try {
                Class<?> guiHelper = Class.forName("de.eydamos.backpack.helper.GuiHelper");
                Method sendOpen = guiHelper.getMethod("sendOpenPersonalGui", byte.class);
                sendOpen.invoke(null, (byte) 0);
                return 1;
            } catch (Throwable t) {
                GtnhRtsMod.LOG.debug("[BackpackBridge] Failed to open worn Eydamos Backpack: {}", t.getMessage());
                return -1;
            }
        }

        if (kind == KIND_MAIN_INV) {
            if (slotIdx < 0 || slotIdx >= mc.thePlayer.inventory.mainInventory.length) return -1;
            ItemStack bag = mc.thePlayer.inventory.mainInventory[slotIdx];
            if (bag == null || !isAnyBackpackItem(bag)) return -1;
            if (slotIdx >= 9) {
                int hotbarTarget = pickSafeHotbarSlot(mc.thePlayer);
                HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slotIdx, hotbarTarget);
                return 0; // wait 3 ticks for server swap sync, then right-click
            }
            mc.thePlayer.inventory.currentItem = slotIdx;
            mc.playerController.updateController();
            ItemStack held = mc.thePlayer.inventory.getCurrentItem();
            if (held == null || !isAnyBackpackItem(held)) return 0;
            // Ensure player is NOT sneaking so right-clicking opens the backpack GUI rather than placing/toggling mode!
            boolean wasSneak = mc.thePlayer.isSneaking();
            if (wasSneak) {
                mc.thePlayer.setSneaking(false);
            }
            mc.playerController.sendUseItem(mc.thePlayer, mc.theWorld, held);
            return 1;
        }

        return -1;
    }

    /**
     * Resolves which virtual backpack {@link BlockPos3} corresponds to a manually opened backpack {@link Container}
     * so {@link com.gtnhrts.execution.TaskManager#trackManualStorageOpen} caches server-synced backpacks (Eydamos, Ender Pouch)!
     */
    public static BlockPos3 identifyOpenBackpackContainer(Minecraft mc, Container open) {
        if (mc == null || mc.thePlayer == null || open == null) return null;
        String cls = open.getClass().getName().toLowerCase(Locale.ROOT);
        if (cls.contains("adventurebackpack")) {
            ItemStack held = mc.thePlayer.inventory.getCurrentItem();
            if (held != null && held.getItem().getClass().getName().toLowerCase(Locale.ROOT).contains("adventurebackpack")) {
                return virtualPos(KIND_MAIN_INV, mc.thePlayer.inventory.currentItem);
            }
            return virtualPos(KIND_WORN_ADVENTURE, 0);
        }
        if (cls.contains("knapsack")) {
            return virtualPos(KIND_WORN_TIC_KNAPSACK, 0);
        }
        if (cls.contains("eydamos.backpack")) {
            ItemStack held = mc.thePlayer.inventory.getCurrentItem();
            if (held != null && held.getItem().getClass().getName().toLowerCase(Locale.ROOT).contains("eydamos.backpack")) {
                return virtualPos(KIND_MAIN_INV, mc.thePlayer.inventory.currentItem);
            }
            return virtualPos(KIND_WORN_EYDAMOS, 0);
        }
        if (cls.contains("containerenderitemstorage") || cls.contains("containerholdingbag")
                || cls.contains("forestry.storage") || cls.contains("toolbox")
                || cls.contains("backpack") || cls.contains("satchel") || cls.contains("pouch")) {
            ItemStack held = mc.thePlayer.inventory.getCurrentItem();
            if (held != null && isAnyBackpackItem(held)) {
                return virtualPos(KIND_MAIN_INV, mc.thePlayer.inventory.currentItem);
            }
        }
        return null;
    }

    private static boolean isEydamosBackpackModLoaded() {
        try {
            Class.forName("de.eydamos.backpack.helper.GuiHelper", false, BackpackStorageBridge.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int pickSafeHotbarSlot(EntityPlayer player) {
        for (int i = 8; i >= 0; i--) {
            if (player.inventory.mainInventory[i] == null) return i;
        }
        return 8;
    }

    private static void readNbtItemList(Map<ItemKey, Integer> counts, NBTTagList list) {
        if (list == null) return;
        for (int i = 0; i < list.tagCount(); i++) {
            addStackToCounts(counts, ItemStack.loadItemStackFromNBT(list.getCompoundTagAt(i)));
        }
    }

    private static void readFluidTankTag(Map<ItemKey, Integer> counts, NBTTagCompound parent, String key) {
        if (parent == null || !parent.hasKey(key, 10)) return;
        try {
            FluidStack fs = FluidStack.loadFluidStackFromNBT(parent.getCompoundTag(key));
            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                ItemKey fk = ItemKeyAdapter.fromFluid(fs);
                if (fk != null) {
                    counts.merge(fk, fs.amount, (a, b) -> (int) Math.min(1_000_000_000L, (long) a + b));
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void addStackToCounts(Map<ItemKey, Integer> counts, ItemStack st) {
        if (st == null || st.stackSize <= 0) return;
        if (ToolSet1710.isBrokenOrNearBreaking(st)) return;
        ItemKey key = ItemKeyAdapter.fromStack(st);
        if (key != null) {
            counts.merge(key, st.stackSize, (a, b) -> (int) Math.min(1_000_000_000L, (long) a + b));
        }
        FluidStack contained = ItemKeyAdapter.getContainedFluid(st);
        if (contained != null && contained.getFluid() != null && contained.amount > 0) {
            ItemKey fk = ItemKeyAdapter.fromFluid(contained);
            if (fk != null) {
                int flAmt = (int) Math.min(1_000_000_000L, (long) contained.amount * (long) st.stackSize);
                counts.merge(fk, flAmt, (a, b) -> (int) Math.min(1_000_000_000L, (long) a + b));
            }
        }
    }

    private static String safeDisplayName(ItemStack st, String fallback) {
        try {
            String n = st.getDisplayName();
            return (n != null && !n.trim().isEmpty()) ? n : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
