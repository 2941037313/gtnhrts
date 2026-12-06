package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.world.ToolSet1710;
import com.gtnhrts.client.RtsI18n;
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
import java.util.concurrent.ConcurrentHashMap;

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

    private static final String[] BASE36_SLOT_KEYS = new String[64];
    private static final String[] GOLDEN_BAG_SLOT_KEYS = new String[54];
    private static final String[] GENERIC_LIST_KEYS = {
            "Items", "Inventory", "inventory", "ItemList", "items", "Contents"
    };

    static {
        for (int i = 0; i < BASE36_SLOT_KEYS.length; i++) {
            BASE36_SLOT_KEYS[i] = Integer.toString(i, 36);
        }
        for (int i = 0; i < GOLDEN_BAG_SLOT_KEYS.length; i++) {
            GOLDEN_BAG_SLOT_KEYS[i] = "items_" + i;
        }
    }

    private static final ConcurrentHashMap<net.minecraft.item.Item, Boolean> BACKPACK_ITEM_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<net.minecraft.item.Item, Boolean> SERVER_SYNCED_BACKPACK_CACHE = new ConcurrentHashMap<>();

    private static volatile boolean advWearingInit;
    private static Method mGetWearingBackpack;

    private static volatile boolean ticKnapsackInit;
    private static Method mTicStatsGet;
    private static Field fTicStatsArmor;
    private static Field fTicStatsKnapsack;
    private static Field fTicProxyKnapsack;
    private static Field fTicProxyArmorExtended;

    private static volatile Boolean eydamosModLoaded;
    private static volatile boolean eydamosOpenInit;
    private static Method mEydamosSendOpenPersonalGui;

    private static volatile boolean baublesInit;
    private static Method mGetBaubles;

    private static volatile boolean advNetInit;
    private static Object advNetworkInstance;
    private static Constructor<?> ctorAdvGuiMessage;
    private static Method mAdvSendToServer;

    private static volatile boolean ticNetInit;
    private static Object ticPacketPipeline;
    private static Constructor<?> ctorTicAccessoryPacket;
    private static Method mTicSendToServer;

    private BackpackStorageBridge() {}

    private static void initAdvWearing() {
        if (advWearingInit) return;
        synchronized (BackpackStorageBridge.class) {
            if (advWearingInit) return;
            try {
                Class<?> wearingCls = Class.forName("com.darkona.adventurebackpack.util.Wearing");
                mGetWearingBackpack = wearingCls.getMethod("getWearingBackpack", EntityPlayer.class);
            } catch (Throwable ignored) {
                mGetWearingBackpack = null;
            } finally {
                advWearingInit = true;
            }
        }
    }

    private static void initTicKnapsack() {
        if (ticKnapsackInit) return;
        synchronized (BackpackStorageBridge.class) {
            if (ticKnapsackInit) return;
            try {
                Class<?> statsCls = Class.forName("tconstruct.armor.player.TPlayerStats");
                mTicStatsGet = statsCls.getMethod("get", EntityPlayer.class);
                fTicStatsArmor = statsCls.getField("armor");
                fTicStatsKnapsack = statsCls.getField("knapsack");
            } catch (Throwable ignored) {}
            try {
                Class<?> clientProxy = Class.forName("tconstruct.armor.ArmorProxyClient");
                fTicProxyKnapsack = clientProxy.getField("knapsack");
                fTicProxyArmorExtended = clientProxy.getField("armorExtended");
            } catch (Throwable ignored) {}
            ticKnapsackInit = true;
        }
    }

    private static void initBaubles() {
        if (baublesInit) return;
        synchronized (BackpackStorageBridge.class) {
            if (baublesInit) return;
            try {
                Class<?> baublesApi = Class.forName("baubles.api.BaublesApi");
                mGetBaubles = baublesApi.getMethod("getBaubles", EntityPlayer.class);
            } catch (Throwable ignored) {
                mGetBaubles = null;
            } finally {
                baublesInit = true;
            }
        }
    }

    private static void initAdvNet() {
        if (advNetInit) return;
        synchronized (BackpackStorageBridge.class) {
            if (advNetInit) return;
            try {
                Class<?> modNetCls = Class.forName("com.darkona.adventurebackpack.init.ModNetwork");
                advNetworkInstance = modNetCls.getField("net").get(null);
                Class<?> msgCls = Class.forName("com.darkona.adventurebackpack.network.GUIPacket$GUImessage");
                ctorAdvGuiMessage = msgCls.getConstructor(byte.class, byte.class);
                if (advNetworkInstance != null) {
                    mAdvSendToServer = advNetworkInstance.getClass().getMethod("sendToServer",
                            Class.forName("cpw.mods.fml.common.network.simpleimpl.IMessage"));
                }
            } catch (Throwable ignored) {
                advNetworkInstance = null;
            } finally {
                advNetInit = true;
            }
        }
    }

    private static void initTicNet() {
        if (ticNetInit) return;
        synchronized (BackpackStorageBridge.class) {
            if (ticNetInit) return;
            try {
                Class<?> tcCls = Class.forName("tconstruct.TConstruct");
                ticPacketPipeline = tcCls.getField("packetPipeline").get(null);
                Class<?> pktCls = Class.forName("tconstruct.util.network.AccessoryInventoryPacket");
                ctorTicAccessoryPacket = pktCls.getConstructor(int.class);
                if (ticPacketPipeline != null) {
                    mTicSendToServer = ticPacketPipeline.getClass().getMethod("sendToServer",
                            Class.forName("mantle.common.network.AbstractPacket"));
                }
            } catch (Throwable ignored) {
                ticPacketPipeline = null;
            } finally {
                ticNetInit = true;
            }
        }
    }

    private static void initEydamosOpen() {
        if (eydamosOpenInit) return;
        synchronized (BackpackStorageBridge.class) {
            if (eydamosOpenInit) return;
            try {
                Class<?> guiHelper = Class.forName("de.eydamos.backpack.helper.GuiHelper");
                mEydamosSendOpenPersonalGui = guiHelper.getMethod("sendOpenPersonalGui", byte.class);
            } catch (Throwable ignored) {
                mEydamosSendOpenPersonalGui = null;
            } finally {
                eydamosOpenInit = true;
            }
        }
    }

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
        net.minecraft.item.Item item = stack.getItem();
        Boolean cached = BACKPACK_ITEM_CACHE.get(item);
        if (cached != null) return cached;
        String cls = item.getClass().getName();
        String reg = ItemKeyAdapter.getCachedRegistryId(item);
        boolean match = isBackpackClassOrRegistry(cls, reg);
        BACKPACK_ITEM_CACHE.putIfAbsent(item, match);
        return match;
    }

    /** Returns true if {@code stack} is a server-only backpack (Eydamos / Ender Pouch) whose contents live server-side until opened. */
    public static boolean isServerSyncedCarriedBackpack(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        net.minecraft.item.Item item = stack.getItem();
        Boolean cached = SERVER_SYNCED_BACKPACK_CACHE.get(item);
        if (cached != null) return cached;
        String cls = item.getClass().getName().toLowerCase(Locale.ROOT);
        boolean match = cls.contains("eydamos.backpack") || cls.contains("itemenderpouch");
        SERVER_SYNCED_BACKPACK_CACHE.putIfAbsent(item, match);
        return match;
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
                String name = safeDisplayName(st, RtsI18n.zhEn("背包 #", "Backpack #") + i);
                out.add(new CarriedBackpack(virtualPos(KIND_MAIN_INV, i), name, KIND_MAIN_INV, i, !serverOnly, live));
            }
        }

        // 2. Worn Adventure Backpack (com.darkona.adventurebackpack.util.Wearing)
        initAdvWearing();
        if (mGetWearingBackpack != null) {
            try {
                Object wornObj = mGetWearingBackpack.invoke(null, player);
                if (wornObj instanceof ItemStack) {
                    ItemStack worn = (ItemStack) wornObj;
                    Map<ItemKey, Integer> live = readItemStackBackpackContents(worn);
                    out.add(new CarriedBackpack(
                            virtualPos(KIND_WORN_ADVENTURE, 0),
                            safeDisplayName(worn, RtsI18n.zhEn("冒险者背包(穿戴)", "Adventure Backpack (Worn)")),
                            KIND_WORN_ADVENTURE, 0, true, live));
                }
            } catch (Throwable ignored) {}
        }

        // 3. Tinkers' Construct Worn Knapsack (tconstruct.armor.ArmorProxyClient.knapsack / TPlayerStats)
        try {
            Map<ItemKey, Integer> knapsackItems = readTinkersKnapsackContents(player);
            if (knapsackItems != null) {
                out.add(new CarriedBackpack(
                        virtualPos(KIND_WORN_TIC_KNAPSACK, 0),
                        RtsI18n.zhEn("匠魂行囊(Knapsack)", "Tinkers' Knapsack"),
                        KIND_WORN_TIC_KNAPSACK, 0, true, knapsackItems));
            }
        } catch (Throwable ignored) {}

        // 4. Eydamos Worn Personal Backpack (detectable if mod is loaded; contents cached on open)
        if (isEydamosBackpackModLoaded()) {
            out.add(new CarriedBackpack(
                    virtualPos(KIND_WORN_EYDAMOS, 0),
                    RtsI18n.zhEn("个人穿戴背包(Backpack)", "Worn Personal Backpack"),
                    KIND_WORN_EYDAMOS, 0, false, null));
        }

        // 5. Baubles slots (in case a Forestry / Adventure / Satchel bag is worn in a BaublesExpanded slot)
        initBaubles();
        if (mGetBaubles != null) {
            try {
                Object invObj = mGetBaubles.invoke(null, player);
                if (invObj instanceof IInventory) {
                    IInventory inv = (IInventory) invObj;
                    for (int i = 0; i < inv.getSizeInventory(); i++) {
                        ItemStack st = inv.getStackInSlot(i);
                        if (st == null || st.stackSize <= 0 || !isAnyBackpackItem(st)) continue;
                        boolean serverOnly = isServerSyncedCarriedBackpack(st);
                        Map<ItemKey, Integer> live = serverOnly ? null : readItemStackBackpackContents(st);
                        out.add(new CarriedBackpack(
                                virtualPos(KIND_BAUBLES, i),
                                safeDisplayName(st, RtsI18n.zhEn("饰品栏背包 #", "Baubles Backpack #") + i),
                                KIND_BAUBLES, i, !serverOnly, live));
                    }
                }
            } catch (Throwable ignored) {}
        }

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
            for (String k : BASE36_SLOT_KEYS) {
                if (slotsTag.hasKey(k, 10)) {
                    addStackToCounts(counts, ItemStack.loadItemStackFromNBT(slotsTag.getCompoundTag(k)));
                }
            }
            return counts;
        }

        // 3. Extra Utilities Golden Bag of Holding: items_0..items_53
        boolean sawGoldenBagKeys = false;
        for (String k : GOLDEN_BAG_SLOT_KEYS) {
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
        for (String lk : GENERIC_LIST_KEYS) {
            if (tag.hasKey(lk, 9)) {
                readNbtItemList(counts, tag.getTagList(lk, 10));
                if (!counts.isEmpty()) return counts;
            }
        }
        return counts;
    }

    private static Map<ItemKey, Integer> readTinkersKnapsackContents(EntityPlayer player) {
        initTicKnapsack();
        if (mTicStatsGet == null && fTicProxyKnapsack == null) return null;
        try {
            // Check whether the player actually wears a Knapsack in TConstruct ArmorExtended slot 2
            IInventory armorInv = null;
            IInventory knapsackInv = null;
            if (mTicStatsGet != null && fTicStatsArmor != null && fTicStatsKnapsack != null) {
                Object stats = mTicStatsGet.invoke(null, player);
                if (stats != null) {
                    Object a = fTicStatsArmor.get(stats);
                    Object k = fTicStatsKnapsack.get(stats);
                    if (a instanceof IInventory) armorInv = (IInventory) a;
                    if (k instanceof IInventory) knapsackInv = (IInventory) k;
                }
            }
            if (knapsackInv == null && fTicProxyKnapsack != null && fTicProxyArmorExtended != null) {
                Object k = fTicProxyKnapsack.get(null);
                Object a = fTicProxyArmorExtended.get(null);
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
            initAdvNet();
            if (advNetworkInstance == null || ctorAdvGuiMessage == null || mAdvSendToServer == null) {
                return -1;
            }
            try {
                // GUIPacket.BACKPACK_GUI = 1, GUIPacket.FROM_WEARING = 0
                Object msg = ctorAdvGuiMessage.newInstance((byte) 1, (byte) 0);
                mAdvSendToServer.invoke(advNetworkInstance, msg);
                return 1;
            } catch (Throwable t) {
                GtnhRtsMod.LOG.debug("[BackpackBridge] Failed to open worn Adventure Backpack: {}", t.getMessage());
                return -1;
            }
        }

        if (kind == KIND_WORN_TIC_KNAPSACK) {
            initTicNet();
            if (ticPacketPipeline == null || ctorTicAccessoryPacket == null || mTicSendToServer == null) {
                return -1;
            }
            try {
                Object pkt = ctorTicAccessoryPacket.newInstance(102);
                mTicSendToServer.invoke(ticPacketPipeline, pkt);
                return 1;
            } catch (Throwable t) {
                GtnhRtsMod.LOG.debug("[BackpackBridge] Failed to open TConstruct Knapsack: {}", t.getMessage());
                return -1;
            }
        }

        if (kind == KIND_WORN_EYDAMOS) {
            initEydamosOpen();
            if (mEydamosSendOpenPersonalGui == null) {
                return -1;
            }
            try {
                mEydamosSendOpenPersonalGui.invoke(null, (byte) 0);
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
        Boolean cached = eydamosModLoaded;
        if (cached != null) return cached;
        boolean loaded = false;
        try {
            Class.forName("de.eydamos.backpack.helper.GuiHelper", false, BackpackStorageBridge.class.getClassLoader());
            loaded = true;
        } catch (Throwable ignored) {}
        eydamosModLoaded = loaded;
        return loaded;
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
