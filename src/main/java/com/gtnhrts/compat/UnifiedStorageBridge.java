package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.FluidStack;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Unified soft-reflection storage bridge covering GTNH 2.9.0 high-capacity storage systems:
 * <ul>
 *   <li><b>Storage Drawers</b> (plus Controller/Slave deduplication so drawers aren't double-counted);</li>
 *   <li><b>GregTech Super Chests / Quantum Chests</b> ({@code MTEDigitalChestBase}) &amp;
 *       <b>Super/Quantum Tanks</b> ({@code MTEDigitalTankBase});</li>
 *   <li><b>JABBA Better Barrels</b> ({@code TileEntityBarrel} full multi-stack capacity);</li>
 *   <li><b>Applied Energistics 2</b> (ME Drive, ME Chest, ME Interface, ME Terminal / Crafting Terminal
 *       via {@code IGrid}/{@code IStorageGrid} on server, {@code GuiMEMonitorable} {@code ItemRepo} on client,
 *       and official {@code PacketInventoryAction} extraction).</li>
 * </ul>
 */
public final class UnifiedStorageBridge {
    public static final int MAX_SAFE_READ_COUNT = 10_000_000;

    public static final class StoredEntry {
        public final ItemStack template;
        public final int count;

        public StoredEntry(ItemStack template, int count) {
            this.template = template;
            this.count = count;
        }
    }

    private static boolean gtDigitalInit;
    private static Class<?> clsIGtTile;
    private static Method mGetMetaTe;
    private static Class<?> clsDigitalChest;
    private static Class<?> clsDigitalTank;
    private static Method mGetStoredItemData;
    private static Method mGetFillableStack;
    private static Method mGetLocalName;

    private static boolean jabbaInit;
    private static Class<?> clsJabbaBarrel;
    private static Method mBarrelGetStorage;

    private static boolean ae2Init;
    private static boolean ae2Available;
    private static Class<?> clsTileCableBus;
    private static Class<?> clsTileChest;
    private static Class<?> clsGuiMonitorable;
    private static Class<?> clsContainerMonitorable;
    private static Class<?> clsPacketMonitorableAction;
    private static Class<?> clsMonitorableAction;
    private static Class<?> clsPacketInventoryAction;
    private static Class<?> clsInventoryAction;
    private static Class<?> clsPacketPickBlock;
    private static Class<?> clsGuiCraftAmount;
    private static Object aeNetworkInstance;
    private static Method mAeSendToServer;
    private static Field fGuiRepo;
    private static Method mGetPart;

    private UnifiedStorageBridge() {}

    // ========================== Storage Drawers Deduplication ==========================

    /** Returns true for Storage Drawers Controller / Slave tiles (prevents double-counting individual drawers!). */
    public static boolean isDrawerControllerOrSlave(TileEntity te) {
        if (te == null) return false;
        String n = te.getClass().getName();
        return n.contains("storagedrawers") && (n.contains("Controller") || n.contains("Slave"));
    }

    /**
     * Bug #118: Returns true for restricted / specialized storage tiles (AE2 ME Drive, Security Station,
     * Pattern Chest, Drawers, Barrels, GT Digital Chest/Tank) that must NEVER be selected for generic item overflow deposits.
     */
    public static boolean isRestrictedNonDepositTile(TileEntity te) {
        if (te == null) return true;
        String n = te.getClass().getName();
        if (StorageDrawerBridge.isDrawerTile(te)
                || StorageDrawerBridge.isDrawerGroup(te)
                || isDrawerControllerOrSlave(te)
                || isJabbaBarrel(te)
                || isGtDigitalChest(te)
                || isGtDigitalTank(te)
                || n.contains("PatternChest")
                || n.contains("DecayablesChest")) {
            return true;
        }
        if (n.startsWith("appeng.")) {
            // Only AE2 ME Terminal / Crafting Terminal (TileCableBus with terminal part) can accept generic deposits;
            // ME Drive (TileDrive), ME Chest, ME Security Station, ME Interface, Inscriber, etc. MUST be skipped!
            return !n.contains("TileCableBus");
        }
        return false;
    }

    // ========================== GregTech Super/Quantum Chest & Tank ==========================

    private static void initGtDigital() {
        if (gtDigitalInit) return;
        gtDigitalInit = true;
        try {
            clsIGtTile = Class.forName("gregtech.api.interfaces.tileentity.IGregTechTileEntity");
            mGetMetaTe = clsIGtTile.getMethod("getMetaTileEntity");
            clsDigitalChest = Class.forName("gregtech.common.tileentities.storage.MTEDigitalChestBase");
            mGetStoredItemData = clsDigitalChest.getMethod("getStoredItemData");
            clsDigitalTank = Class.forName("gregtech.common.tileentities.storage.MTEDigitalTankBase");
            mGetFillableStack = clsDigitalTank.getMethod("getFillableStack");
            Class<?> clsIMte = Class.forName("gregtech.api.interfaces.metatileentity.IMetaTileEntity");
            mGetLocalName = clsIMte.getMethod("getLocalName");
        } catch (Throwable ignored) {}
    }

    public static boolean isGtDigitalChest(TileEntity te) {
        if (te == null) return false;
        initGtDigital();
        if (clsIGtTile == null || clsDigitalChest == null || !clsIGtTile.isInstance(te)) return false;
        try {
            Object mte = mGetMetaTe.invoke(te);
            return mte != null && clsDigitalChest.isInstance(mte);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isGtDigitalTank(TileEntity te) {
        if (te == null) return false;
        initGtDigital();
        if (clsIGtTile == null || clsDigitalTank == null || !clsIGtTile.isInstance(te)) return false;
        try {
            Object mte = mGetMetaTe.invoke(te);
            return mte != null && clsDigitalTank.isInstance(mte);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String getGtDigitalStorageName(TileEntity te) {
        initGtDigital();
        if (clsIGtTile == null || !clsIGtTile.isInstance(te)) return "GT Storage";
        try {
            Object mte = mGetMetaTe.invoke(te);
            if (mte != null && mGetLocalName != null) {
                Object n = mGetLocalName.invoke(mte);
                if (n instanceof String && !((String) n).isEmpty()) return (String) n;
            }
        } catch (Throwable ignored) {}
        return isGtDigitalTank(te) ? "GT Super Tank" : "GT Super Chest";
    }

    /** Reads exact multi-million stored item count from a GT Super Chest / Quantum Chest. */
    public static List<StoredEntry> readGtDigitalChest(TileEntity te) {
        if (!isGtDigitalChest(te)) return Collections.emptyList();
        try {
            Object mte = mGetMetaTe.invoke(te);
            if (mte == null) return Collections.emptyList();
            List<StoredEntry> out = new ArrayList<>();

            // Primary path: exact GT5u MTEQuantumChest / MTEDigitalChestBase internal bulk storage + output slot
            // (mirrors GT5u's own getWailaNBTData: getItemStack() + getItemCount() + matching getExtraItemStack()!)
            ItemStack mainProto = null;
            long mainTotal = 0L;
            try {
                Method mGetItemStack = mte.getClass().getMethod("getItemStack");
                Method mGetItemCount = mte.getClass().getMethod("getItemCount");
                Object stObj = mGetItemStack.invoke(mte);
                Object cntObj = mGetItemCount.invoke(mte);
                if (stObj instanceof ItemStack && cntObj instanceof Number) {
                    ItemStack st = (ItemStack) stObj;
                    if (st.getItem() != null) {
                        mainProto = st.copy();
                        mainProto.stackSize = 1;
                        mainTotal = Math.max(0L, ((Number) cntObj).longValue());
                    }
                }
            } catch (Throwable ignored) {}

            // Also include mInventory[1] (getExtraItemStack / output slot) if present
            try {
                Method mGetExtra = mte.getClass().getMethod("getExtraItemStack");
                Object extraObj = mGetExtra.invoke(mte);
                if (extraObj instanceof ItemStack) {
                    ItemStack extra = (ItemStack) extraObj;
                    if (extra.getItem() != null && extra.stackSize > 0) {
                        if (mainProto != null && ItemStack.areItemStacksEqual(
                                withSize1(mainProto), withSize1(extra))) {
                            mainTotal += extra.stackSize;
                        } else if (mainProto == null) {
                            mainProto = withSize1(extra);
                            mainTotal = extra.stackSize;
                        } else {
                            out.add(new StoredEntry(withSize1(extra), extra.stackSize));
                        }
                    }
                }
            } catch (Throwable ignored) {}

            if (mainProto != null && mainTotal > 0L) {
                out.add(0, new StoredEntry(mainProto, (int) Math.min(MAX_SAFE_READ_COUNT, mainTotal)));
                return out;
            }

            // Fallback: getStoredItemData()
            Object raw = mGetStoredItemData.invoke(mte);
            if (raw instanceof ItemStack[]) {
                for (ItemStack st : (ItemStack[]) raw) {
                    if (st != null && st.getItem() != null && st.stackSize > 0) {
                        out.add(new StoredEntry(withSize1(st), Math.min(MAX_SAFE_READ_COUNT, st.stackSize)));
                    }
                }
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static ItemStack withSize1(ItemStack st) {
        ItemStack c = st.copy();
        c.stackSize = 1;
        return c;
    }

    /** Reads exact FluidStack from a GT Super Tank / Quantum Tank. */
    public static FluidStack readGtDigitalTank(TileEntity te) {
        if (!isGtDigitalTank(te)) return null;
        try {
            Object mte = mGetMetaTe.invoke(te);
            if (mte == null) return null;
            Object fs = mGetFillableStack.invoke(mte);
            if (fs instanceof FluidStack && ((FluidStack) fs).amount > 0) {
                return (FluidStack) fs;
            }
            try {
                Object fs2 = mte.getClass().getMethod("getFluid").invoke(mte);
                if (fs2 instanceof FluidStack && ((FluidStack) fs2).amount > 0) {
                    return (FluidStack) fs2;
                }
            } catch (Throwable ignored) {}
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ========================== JABBA Better Barrels ==========================

    private static void initJabba() {
        if (jabbaInit) return;
        jabbaInit = true;
        try {
            clsJabbaBarrel = Class.forName("mcp.mobius.betterbarrels.common.blocks.TileEntityBarrel");
            mBarrelGetStorage = clsJabbaBarrel.getMethod("getStorage");
        } catch (Throwable ignored) {}
    }

    public static boolean isJabbaBarrel(TileEntity te) {
        if (te == null) return false;
        initJabba();
        return clsJabbaBarrel != null && clsJabbaBarrel.isInstance(te);
    }

    /** Reads full multi-stack item &amp; count from a JABBA Better Barrel (not capped at 64). */
    public static StoredEntry readJabbaBarrel(TileEntity te) {
        if (!isJabbaBarrel(te)) return null;
        try {
            Object storage = mBarrelGetStorage.invoke(te);
            if (storage == null) return null;
            Method mGetItem = storage.getClass().getMethod("getItem");
            Method mGetAmount = storage.getClass().getMethod("getAmount");
            ItemStack proto = (ItemStack) mGetItem.invoke(storage);
            int amount = (Integer) mGetAmount.invoke(storage);
            if (proto != null && proto.getItem() != null && amount > 0) {
                ItemStack single = proto.copy();
                single.stackSize = 1;
                return new StoredEntry(single, Math.min(MAX_SAFE_READ_COUNT, amount));
            }
        } catch (Throwable ignored) {}
        return null;
    }

    // ========================== Applied Energistics 2 (AE2) ==========================

    private static void initAe2() {
        if (ae2Init) return;
        ae2Init = true;
        try {
            clsTileCableBus = Class.forName("appeng.tile.networking.TileCableBus");
            mGetPart = clsTileCableBus.getMethod("getPart", ForgeDirection.class);
            clsTileChest = Class.forName("appeng.tile.storage.TileChest");
            clsContainerMonitorable = Class.forName("appeng.container.implementations.ContainerMEMonitorable");
            try {
                clsGuiMonitorable = Class.forName("appeng.client.gui.implementations.GuiMEMonitorable");
                fGuiRepo = clsGuiMonitorable.getDeclaredField("repo");
                fGuiRepo.setAccessible(true);
            } catch (Throwable ignored) {}
            try {
                clsPacketMonitorableAction = Class.forName("appeng.core.sync.packets.PacketMonitorableAction");
                clsMonitorableAction = Class.forName("appeng.helpers.MonitorableAction");
            } catch (Throwable ignored) {}
            try {
                clsPacketPickBlock = Class.forName("appeng.core.sync.packets.PacketPickBlock");
            } catch (Throwable ignored) {}
            try {
                clsGuiCraftAmount = Class.forName("appeng.client.gui.implementations.GuiCraftAmount");
            } catch (Throwable ignored) {}
            try {
                clsPacketInventoryAction = Class.forName("appeng.core.sync.packets.PacketInventoryAction");
                clsInventoryAction = Class.forName("appeng.helpers.InventoryAction");
                Class<?> netHandlerCls = Class.forName("appeng.core.sync.network.NetworkHandler");
                aeNetworkInstance = netHandlerCls.getField("instance").get(null);
                Class<?> aePacketCls = Class.forName("appeng.core.sync.AppEngPacket");
                mAeSendToServer = netHandlerCls.getMethod("sendToServer", aePacketCls);
            } catch (Throwable ignored) {}
            ae2Available = true;
        } catch (Throwable ignored) {
            ae2Available = false;
        }
    }

    public static boolean isAe2Available() {
        initAe2();
        return ae2Available;
    }

    /** Returns true if {@code stack} is a permanent carry utility (AE2 Wireless Terminal, Healing Axe, GT/IC2 Toolbox, Hologram Projector, or any Backpack/Bag/Pouch). */
    public static boolean isKeepUtilityItem(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        if (com.gtnhrts.projection.StructureLibBridge.isHologramProjector(stack)) return true;
        if (com.gtnhrts.compat.BackpackStorageBridge.isAnyBackpackItem(stack)) return true;
        String cls = stack.getItem().getClass().getName().toLowerCase(java.util.Locale.ROOT);
        String reg = String.valueOf(net.minecraft.item.Item.itemRegistry.getNameForObject(stack.getItem())).toLowerCase(java.util.Locale.ROOT);
        return cls.contains("wirelessterminal") || cls.contains("wirelesscraftingterminal")
                || cls.contains("itemhealingaxe") || cls.contains("itemgttoolbox") || cls.contains("itemtoolbox")
                || reg.contains("wirelessterminal") || reg.contains("defoliageaxe")
                || reg.contains("gt.toolbox") || reg.contains("gt.item_toolbox") || reg.contains("itemtoolbox");
    }

    /**
     * Finds the first linked AE2 Wireless Terminal in the player's main inventory ({@code 0..35}).
     * Returns {@code -1} if none is carried in main inventory (check {@link #hasLinkedWirelessTerminal} for Baubles!).
     */
    public static int findLinkedWirelessTerminalSlot(net.minecraft.entity.player.EntityPlayer player) {
        if (player == null || player.inventory == null || player.inventory.mainInventory == null) return -1;
        initAe2();
        if (!ae2Available) return -1;
        for (int i = 0; i < player.inventory.mainInventory.length; i++) {
            ItemStack st = player.inventory.mainInventory[i];
            if (isLinkedWirelessTerminal(st)) return i;
        }
        return -1;
    }

    /** Finds a linked AE2 / WCT / AE2FC Wireless Terminal worn in Baubles slots (matches AE2 PlayerInventoryUtil!). */
    public static ItemStack findLinkedWirelessTerminalInBaubles(net.minecraft.entity.player.EntityPlayer player) {
        if (player == null) return null;
        initAe2();
        if (!ae2Available) return null;
        try {
            Class<?> baublesApiCls = Class.forName("baubles.api.BaublesApi");
            Method mGetBaubles = baublesApiCls.getMethod("getBaubles", net.minecraft.entity.player.EntityPlayer.class);
            Object invObj = mGetBaubles.invoke(null, player);
            if (invObj instanceof net.minecraft.inventory.IInventory) {
                net.minecraft.inventory.IInventory baubles = (net.minecraft.inventory.IInventory) invObj;
                int sz = baubles.getSizeInventory();
                for (int i = 0; i < sz; i++) {
                    ItemStack st = baubles.getStackInSlot(i);
                    if (isLinkedWirelessTerminal(st)) return st;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** Returns true if the player carries a linked AE2 Wireless Terminal in EITHER main inventory OR Baubles! */
    public static boolean hasLinkedWirelessTerminal(net.minecraft.entity.player.EntityPlayer player) {
        return findLinkedWirelessTerminalSlot(player) >= 0
                || findLinkedWirelessTerminalInBaubles(player) != null;
    }

    /** Returns the first linked AE2 Wireless Terminal stack (checking Baubles first, matching AE2's own priority). */
    public static ItemStack findLinkedWirelessTerminalStack(net.minecraft.entity.player.EntityPlayer player) {
        ItemStack bauble = findLinkedWirelessTerminalInBaubles(player);
        if (bauble != null) return bauble;
        int slot = findLinkedWirelessTerminalSlot(player);
        return (slot >= 0 && player != null && player.inventory != null)
                ? player.inventory.mainInventory[slot]
                : null;
    }

    public static boolean isLinkedWirelessTerminal(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        try {
            // 1. Official AE2 IWirelessTermRegistry check (covers AE2, WCT, AE2FC, Universal Wireless Terminals!)
            Class<?> aeApiCls = Class.forName("appeng.api.AEApi");
            Object api = aeApiCls.getMethod("instance").invoke(null);
            Object regs = api.getClass().getMethod("registries").invoke(api);
            Object wReg = regs.getClass().getMethod("wireless").invoke(regs);
            boolean isW = (Boolean) wReg.getClass().getMethod("isWirelessTerminal", ItemStack.class).invoke(wReg, stack);
            if (isW) {
                Object handler = wReg.getClass().getMethod("getWirelessTerminalHandler", ItemStack.class).invoke(wReg, stack);
                if (handler != null) {
                    String key = (String) handler.getClass().getMethod("getEncryptionKey", ItemStack.class).invoke(handler, stack);
                    if (key != null && !key.isEmpty()) return true;
                }
            }
        } catch (Throwable ignored) {}
        try {
            Class<?> handlerCls = Class.forName("appeng.api.features.IWirelessTermHandler");
            if (!handlerCls.isInstance(stack.getItem())) return false;
            String key = (String) handlerCls.getMethod("getEncryptionKey", ItemStack.class).invoke(stack.getItem(), stack);
            return key != null && !key.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Pure-client official GTNH 2.9.0 AE2 {@code PacketPickBlock}: pulls up to a full stack of {@code prototype}
     * directly from the player's ME network via their linked Wireless Terminal (inventory OR Baubles!) into the
     * player's hotbar with ZERO GUI open and ZERO walking!
     */
    public static boolean sendAe2PickBlock(ItemStack prototype) {
        if (prototype == null || prototype.getItem() == null) return false;
        initAe2();
        if (!ae2Available || clsPacketPickBlock == null || aeNetworkInstance == null || mAeSendToServer == null) {
            return false;
        }
        try {
            ItemStack single = prototype.copy();
            single.stackSize = 1;
            Constructor<?> ctor = clsPacketPickBlock.getConstructor(ItemStack.class);
            Object pkt = ctor.newInstance(single);
            mAeSendToServer.invoke(aeNetworkInstance, pkt);
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[UnifiedStorage] AE2 PacketPickBlock failed: {}", t.toString());
            return false;
        }
    }

    public static boolean isAe2PickBlockSupported() {
        initAe2();
        return ae2Available && clsPacketPickBlock != null && aeNetworkInstance != null && mAeSendToServer != null;
    }

    public static boolean isAe2CraftAmountScreen(GuiScreen screen) {
        if (screen == null) return false;
        initAe2();
        if (clsGuiCraftAmount != null && clsGuiCraftAmount.isInstance(screen)) return true;
        return screen.getClass().getName().contains("GuiCraftAmount");
    }

    /**
     * Opens the player's linked AE2 Wireless Terminal using a 100% legit vanilla {@code sendUseItem} right-click
     * (or WCT's official {@code PacketOpenGui} when worn in Baubles!).
     * Returns {@code 1} if open request sent, {@code 0} if swapped to hotbar (wait 2 ticks before use), {@code -1} if missing.
     */
    public static int tryOpenPlayerWirelessTerminal(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return -1;
        int slot = findLinkedWirelessTerminalSlot(mc.thePlayer);
        if (slot < 0) {
            // Check Baubles-equipped Wireless Crafting Terminal (official WCT PacketOpenGui(0))
            ItemStack baubleTerm = findLinkedWirelessTerminalInBaubles(mc.thePlayer);
            if (baubleTerm != null && trySendWctOpenGuiPacket()) {
                return 1;
            }
            return -1;
        }
        if (slot >= 9) {
            int targetHotbar = 8;
            for (int i = 8; i >= 0; i--) {
                if (mc.thePlayer.inventory.mainInventory[i] == null) {
                    targetHotbar = i;
                    break;
                }
            }
            com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slot, targetHotbar);
            return 0;
        }
        mc.thePlayer.inventory.currentItem = slot;
        mc.playerController.updateController();
        ItemStack held = mc.thePlayer.inventory.mainInventory[slot];
        if (held == null) return -1;
        mc.playerController.sendUseItem(mc.thePlayer, mc.theWorld, held);
        return 1;
    }

    private static boolean trySendWctOpenGuiPacket() {
        try {
            Class<?> pktCls = Class.forName("net.p455w0rd.wirelesscraftingterminal.core.sync.packets.PacketOpenGui");
            Class<?> baseCls = Class.forName("net.p455w0rd.wirelesscraftingterminal.core.sync.WCTPacket");
            Class<?> netCls = Class.forName("net.p455w0rd.wirelesscraftingterminal.core.sync.network.NetworkHandler");
            Object inst = netCls.getField("instance").get(null);
            if (inst == null) return false;
            Object pkt = pktCls.getConstructor(int.class).newInstance(0);
            netCls.getMethod("sendToServer", baseCls).invoke(inst, pkt);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Returns true if {@code te} is an interactable AE2 storage access point (ME Terminal / Crafting Terminal / ME Chest). */
    public static boolean isAe2TerminalOrChest(TileEntity te) {
        if (te == null) return false;
        initAe2();
        if (!ae2Available) return false;
        if (clsTileChest != null && clsTileChest.isInstance(te)) return true;
        if (clsTileCableBus != null && clsTileCableBus.isInstance(te)) {
            return findTerminalPartDirection(te) != null;
        }
        return false;
    }

    /** Returns the ForgeDirection side of an attached AE2 Terminal / Crafting Terminal on a CableBus, or null. */
    public static ForgeDirection findTerminalPartDirection(TileEntity te) {
        if (te == null) return null;
        initAe2();
        if (!ae2Available || clsTileCableBus == null || !clsTileCableBus.isInstance(te)) return null;
        try {
            for (ForgeDirection dir : ForgeDirection.VALID_DIRECTIONS) {
                Object part = mGetPart.invoke(te, dir);
                if (part == null) continue;
                String cn = part.getClass().getName();
                if (cn.contains("PartTerminal") || cn.contains("PartCraftingTerminal")
                        || cn.contains("PartPatternTerminal") || cn.contains("PartFluidTerminal")) {
                    return dir;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static boolean isAe2MonitorableContainer(Container open) {
        if (open == null) return false;
        initAe2();
        return ae2Available && clsContainerMonitorable != null && clsContainerMonitorable.isInstance(open);
    }

    /**
     * Pure-client ME Network storage reader from the active AE2 {@code GuiMEMonitorable}'s live {@code ItemRepo}
     * (supports both visible GUI and headless RTS {@code BuilderScreen} mode).
     */
    public static List<StoredEntry> readOpenAe2GuiRepo(Minecraft mc) {
        if (mc == null) return Collections.emptyList();
        GuiScreen active = com.gtnhrts.execution.HeadlessContainerHelper.getActiveHeadlessGui();
        if (active != null) {
            List<StoredEntry> hidden = readOpenAe2GuiRepo(active);
            if (!hidden.isEmpty()) return hidden;
        }
        return readOpenAe2GuiRepo(mc.currentScreen);
    }

    /**
     * Pure-client ME Network storage reader from an open AE2 {@code GuiMEMonitorable}'s live {@code ItemRepo}.
     */
    public static List<StoredEntry> readOpenAe2GuiRepo(GuiScreen gui) {
        if (gui == null) return Collections.emptyList();
        initAe2();
        if (!ae2Available || clsGuiMonitorable == null || !clsGuiMonitorable.isInstance(gui) || fGuiRepo == null) {
            return Collections.emptyList();
        }
        try {
            Object repo = fGuiRepo.get(gui);
            if (repo == null) return Collections.emptyList();
            // ItemRepo exposes getList() or view field (List<IAEItemStack>)
            Iterable<?> list = null;
            for (String fn : new String[]{"list", "view"}) {
                try {
                    Field f = repo.getClass().getDeclaredField(fn);
                    f.setAccessible(true);
                    Object val = f.get(repo);
                    if (val instanceof Iterable) {
                        list = (Iterable<?>) val;
                        break;
                    }
                } catch (NoSuchFieldException ignored) {}
            }
            if (list == null) return Collections.emptyList();

            List<StoredEntry> out = new ArrayList<>();
            for (Object aeStack : list) {
                if (aeStack == null) continue;
                long qty = ((Number) aeStack.getClass().getMethod("getStackSize").invoke(aeStack)).longValue();
                if (qty <= 0L) continue;
                ItemStack mcStack = (ItemStack) aeStack.getClass().getMethod("getItemStack").invoke(aeStack);
                if (mcStack != null && mcStack.getItem() != null) {
                    mcStack.stackSize = 1;
                    out.add(new StoredEntry(mcStack, (int) Math.min(MAX_SAFE_READ_COUNT, qty)));
                }
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    /**
     * Pure-client ME Terminal withdrawal: sets {@code ContainerMEMonitorable}'s target AE stack (or matches
     * from server/client repo) and sends AE2's official {@code PacketInventoryAction(SHIFT_CLICK)} to extract
     * directly into the player's inventory without requiring a visible GUI!
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static boolean tryWithdrawFromOpenAe2Terminal(Minecraft mc, Container open, ItemKey wanted, boolean fullStack) {
        if (mc == null || open == null || wanted == null) return false;
        initAe2();
        if (!ae2Available || !isAe2MonitorableContainer(open)
                || aeNetworkInstance == null || mAeSendToServer == null) {
            return false;
        }
        try {
            // Find matching IAEItemStack from open Container's client monitor or current GuiMEMonitorable repo
            Object targetAeStack = findAeStackInOpenMonitorable(mc, open, wanted);
            if (targetAeStack == null) return false;

            // Set ContainerMEMonitorable.setTargetStack(IAEStack) — sends PacketCompressedNBT to server!
            for (Method m : open.getClass().getMethods()) {
                if ("setTargetStack".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    m.invoke(open, targetAeStack);
                    break;
                }
            }

            // Bug #79 (GTNH 2.9.0 AE2 rv3-beta-1095-GTNH): ME Terminal withdrawal uses PacketMonitorableAction(MonitorableAction, int)!
            if (clsPacketMonitorableAction != null && clsMonitorableAction != null) {
                Object actionEnum = Enum.valueOf((Class<Enum>) clsMonitorableAction,
                        fullStack ? "SHIFT_CLICK" : "PICKUP_SINGLE");
                Constructor<?> mCtor = clsPacketMonitorableAction.getConstructor(clsMonitorableAction, int.class);
                Object pkt = mCtor.newInstance(actionEnum, 0);
                mAeSendToServer.invoke(aeNetworkInstance, pkt);
                return true;
            }

            // Legacy AE2 fallback (PacketInventoryAction with valid InventoryAction enum constants)
            if (clsPacketInventoryAction == null || clsInventoryAction == null) return false;
            Object actionEnum = Enum.valueOf((Class<Enum>) clsInventoryAction,
                    fullStack ? "SHIFT_CLICK" : "PICKUP_OR_SET_DOWN");
            Constructor<?> ctor = null;
            for (Constructor<?> c : clsPacketInventoryAction.getConstructors()) {
                Class<?>[] pt = c.getParameterTypes();
                if (pt.length == 3 && pt[0] == clsInventoryAction && (pt[2] == long.class || pt[2] == int.class)) {
                    ctor = c;
                    break;
                }
            }
            if (ctor == null) return false;
            Class<?>[] pt = ctor.getParameterTypes();
            Object pkt = (pt[2] == long.class)
                    ? ctor.newInstance(actionEnum, -1, 0L)
                    : ctor.newInstance(actionEnum, -1, 0);
            mAeSendToServer.invoke(aeNetworkInstance, pkt);
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[UnifiedStorage] AE2 withdrawal failed: {}", t.toString());
            return false;
        }
    }

    private static Object findAeStackInOpenMonitorable(Minecraft mc, Container open, ItemKey wanted) {
        // 1. Check live GuiMEMonitorable repo (visible screen OR headless RTS BuilderScreen GUI)
        GuiScreen[] candidates = new GuiScreen[]{
                com.gtnhrts.execution.HeadlessContainerHelper.getActiveHeadlessGui(),
                mc.currentScreen
        };
        for (GuiScreen screen : candidates) {
            if (screen != null && clsGuiMonitorable != null && clsGuiMonitorable.isInstance(screen) && fGuiRepo != null) {
                try {
                    Object repo = fGuiRepo.get(screen);
                    if (repo != null) {
                        for (String fn : new String[]{"list", "view"}) {
                            try {
                                Field f = repo.getClass().getDeclaredField(fn);
                                f.setAccessible(true);
                                Object val = f.get(repo);
                                if (val instanceof Iterable) {
                                    for (Object aeStack : (Iterable<?>) val) {
                                        if (matchesAeStack(aeStack, wanted)) return aeStack;
                                    }
                                }
                            } catch (NoSuchFieldException ignored) {}
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
        // 2. Fallback: construct AEItemStack directly via AEApi.instance().storage().createItemStack(...)
        try {
            ItemStack mcProto = ItemKeyAdapter.toStack(wanted);
            if (mcProto != null) {
                Class<?> aeApiCls = Class.forName("appeng.api.AEApi");
                Object api = aeApiCls.getMethod("instance").invoke(null);
                Object storage = api.getClass().getMethod("storage").invoke(api);
                return storage.getClass().getMethod("createItemStack", ItemStack.class).invoke(storage, mcProto);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean matchesAeStack(Object aeStack, ItemKey wanted) {
        if (aeStack == null) return false;
        try {
            long qty = ((Number) aeStack.getClass().getMethod("getStackSize").invoke(aeStack)).longValue();
            if (qty <= 0L) return false;
            ItemStack mcStack = (ItemStack) aeStack.getClass().getMethod("getItemStack").invoke(aeStack);
            return mcStack != null && ItemKeyAdapter.stackMatches(mcStack, wanted);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
