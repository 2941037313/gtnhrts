package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.world.PortableGrid;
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
import com.gtnhrts.RtsConfig;
import com.gtnhrts.world.BackpackRules;

/**
 * 针对 GTNH 2.9.0 各类背包与便携存储模组的纯客户端软反射兼容桥接层（Bug #14）：
 * <ul>
 *   <li>冒险背包 AdventureBackpack（通过 {@code Wearing} 穿戴、放在物品栏/Baubles 栏位或放置为方块；包含流体储罐）</li>
 *   <li>林业背包 Forestry（矿工/挖掘/林务/猎人/冒险/建筑/养蜂/编织背包）</li>
 *   <li>更多实用设备 ExtraUtilities 金袋子（{@code items_0..items_53}）</li>
 *   <li>匠魂 TConstruct 背包（{@code ArmorProxyClient.knapsack} / {@code TPlayerStats} + {@code AccessoryInventoryPacket(102)}）</li>
 *   <li>Eydamos Backpacks! 背包模组（随身携带 + 通过 {@code GuiHelper.sendOpenPersonalGui} 打开穿戴的个人槽位）</li>
 *   <li>EnderStorage 末影袋（打开时缓存 + 右键打开）</li>
 *   <li>Et Futurum 潜影盒（{@code BlockEntityTag.Items}）&amp; GregTech 工具箱（{@code Inventory.Items}）</li>
 *   <li>通用 NBT 背包/挎包/袋子（{@code Items} / {@code Inventory} / {@code inventory} / {@code ItemList}）</li>
 * </ul>
 * 每个随身携带或穿戴的背包都会获得一个位于 {@code y == -1100} 的确定性零走位虚拟 {@link BlockPos3} 坐标，
 * 使得 {@link com.gtnhrts.world.StationRegistry}、{@link com.gtnhrts.production.recipe.ProductionPlanner} 以及
 * {@link com.gtnhrts.production.execution.actions.StorageFetchAction} 能够原地读取并合法取出其中的物品！
 */
public final class BackpackStorageBridge {
    /** 所有虚拟随身/穿戴背包站点使用的哨兵 Y 坐标（对应 AE2_WIRELESS_POS 的 y=-1000）。 */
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

    /** Native right-click message. A held pack uses FROM_HOLDING, a worn one uses FROM_WEARING. */
    public static boolean openAdventure(boolean worn) {
        initAdvNet();
        if (advNetworkInstance == null || ctorAdvGuiMessage == null || mAdvSendToServer == null) return false;
        try {
            Object msg = ctorAdvGuiMessage.newInstance((byte) 1, (byte) (worn ? 0 : 1));
            mAdvSendToServer.invoke(advNetworkInstance, msg);
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return false;
        }
    }

    public static PortableGrid grid(ItemStack stack, boolean worn) {
        return stack == null || stack.stackSize <= 0 || stack.getItem() == null ? null
                : PortableGrid.identify(ItemKeyAdapter.getCachedRegistryId(stack.getItem()), worn);
    }

    public static PortableGrid craftingGrid(ItemStack stack, boolean worn) {
        var type = grid(stack, worn);
        return type != null && type.backpack() && !RtsConfig.backpacks.allows(model(stack), BackpackRules.CRAFT)
                ? null : type;
    }

    public static List<WorldStation> portableGrids(EntityPlayer player) {
        if (player == null || player.inventory == null) return List.of();
        var result = new ArrayList<WorldStation>();
        ItemStack worn = wornAdventure(player);
        if (craftingGrid(worn, true) == PortableGrid.WORN)
            result.add(PortableGrid.WORN.station(0, safeDisplayName(worn, "Adventure Backpack")));
        ItemStack[] slots = player.inventory.mainInventory;
        for (int i = 0; i < ProductionInventory.limit(slots); i++) {
            var grid = craftingGrid(slots[i], false);
            if (grid != null) result.add(grid.station(i, safeDisplayName(slots[i], "3×3")));
        }
        return List.copyOf(result);
    }

    public static ItemStack wornAdventure(EntityPlayer player) {
        initAdvWearing();
        if (player == null || mGetWearingBackpack == null) return null;
        try {
            return (ItemStack) mGetWearingBackpack.invoke(null, player);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return null;
        }
    }

    public static boolean hasFireAbility(EntityPlayer player) {
        ItemStack worn = wornAdventure(player);
        if (worn == null || !worn.hasTagCompound() || !worn.getTagCompound().hasKey("wearableData", 10)) return false;
        try {
            Class<?> config = Class.forName("com.darkona.adventurebackpack.config.ConfigHandler");
            Class<?> types = Class.forName("com.darkona.adventurebackpack.reference.BackpackTypes");
            // getType can initialize missing tags. Never modify a live equipment stack while inspecting it.
            Enum<?> type = (Enum<?>) types.getMethod("getType", ItemStack.class).invoke(null, worn.copy());
            return type != null && com.gtnhrts.world.HazardPolicy.backpack(type.name(),
                    config.getField("backpackAbilities").getBoolean(null));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return false;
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

    /** 本地玩家随身携带或穿戴的背包描述符。 */
    public static final class CarriedBackpack {
        public final BlockPos3 virtualPos;
        public final String displayName;
        public final int kind;
        public final int slotIndex;
        public final boolean clientNbtReadable;
        public final Map<ItemKey, Integer> liveContents;
        public final ItemStack item;
        public final String model;
        private final int inventoryFree;

        public CarriedBackpack(BlockPos3 virtualPos, String displayName, int kind, int slotIndex,
                               boolean clientNbtReadable, Map<ItemKey, Integer> liveContents, ItemStack item) {
            this(virtualPos, displayName, kind, slotIndex, clientNbtReadable, liveContents, item, -1);
        }

        private CarriedBackpack(BlockPos3 virtualPos, String displayName, int kind, int slotIndex,
                                boolean clientNbtReadable, Map<ItemKey, Integer> liveContents, ItemStack item, int free) {
            this.inventoryFree = free;
            this.virtualPos = virtualPos;
            this.displayName = displayName;
            this.kind = kind;
            this.slotIndex = slotIndex;
            this.clientNbtReadable = clientNbtReadable;
            this.liveContents = liveContents;
            this.item = item;
            this.model = item == null ? wornKey(kind) : model(item);
        }
    }

    public static String wornKey(int kind) { return "gtnhrts:worn@" + kind; }

    /** Only a player-assigned name distinguishes two otherwise identical packs. Contents never enter the key. */
    public static String model(ItemStack item) {
        String id = ItemKeyAdapter.getCachedRegistryId(item.getItem());
        if (id == null || id.isBlank()) return "";
        if (item.hasDisplayName()) id += "." + java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(item.getDisplayName().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return id + "@" + item.getItemDamage();
    }

    public static int priority(String model) {
        return RtsConfig.backpacks.order.priority(model, 0);
    }

    private static volatile Map<BlockPos3, String> positions = Map.of();

    public static void index(List<CarriedBackpack> bags) {
        var next = new LinkedHashMap<BlockPos3, String>();
        for (var bag : bags) next.put(bag.virtualPos, bag.model);
        positions = Map.copyOf(next);
    }

    public static String at(BlockPos3 pos) { return positions.get(pos); }
    public static java.util.Set<BlockPos3> positions() { return positions.keySet(); }

    public static boolean crafting(BlockPos3 pos) {
        return RtsConfig.backpacks.allows(at(pos), BackpackRules.CRAFT);
    }

    public static int compare(BlockPos3 a, BlockPos3 b) {
        String x = at(a), y = at(b);
        if (x == null || y == null) return 0;
        int cmp = Integer.compare(priority(y), priority(x));
        return cmp == 0 ? x.compareTo(y) : cmp;
    }

    /** Only count real storage cells. Unknown server-side capacities are learned on first open. */
    public static int freeSlots(CarriedBackpack bag) {
        if (bag.inventoryFree >= 0) return bag.inventoryFree;
        ItemStack item = bag.item;
        if (item == null || item.getItem() == null || !bag.clientNbtReadable) return -1;
        String type = item.getItem().getClass().getSimpleName().toLowerCase(Locale.ROOT);
        NBTTagCompound nbt = item.hasTagCompound() ? item.getTagCompound() : new NBTTagCompound();
        if (type.contains("goldenbag")) {
            int free = GOLDEN_BAG_SLOT_KEYS.length;
            for (String key : GOLDEN_BAG_SLOT_KEYS) if (nbt.hasKey(key, 10)) free--;
            return free;
        }
        if (item.getItem().getClass().getName().startsWith("forestry.storage.items.")) {
            try {
                int size = (int) item.getItem().getClass().getMethod("getBackpackSize").invoke(item.getItem());
                var cells = nbt.getCompoundTag("Slots");
                int free = size;
                for (int i = 0; i < size; i++) if (cells.hasKey(Integer.toString(i, 36), 10)) free--;
                return free;
            } catch (ReflectiveOperationException ignored) { return -1; }
        }
        if (grid(item, bag.kind == KIND_WORN_ADVENTURE) != null) {
            var list = nbt.getCompoundTag("wearableData").getTagList("inventory", 10);
            int free = 39;
            for (int i = 0; i < list.tagCount(); i++) {
                var entry = list.getCompoundTagAt(i);
                if (PortableGrid.storageIndex(entry.hasKey("Slot") ? entry.getByte("Slot") & 255 : i)) free--;
            }
            return Math.max(0, free);
        }
        return -1;
    }

    public static List<CarriedBackpack> available(EntityPlayer player, int use) {
        return available(scanPlayerBackpacks(player), use);
    }

    public static List<CarriedBackpack> available(List<CarriedBackpack> scanned, int use) {
        var bags = new ArrayList<>(scanned);
        bags.removeIf(bag -> bag.kind == KIND_BAUBLES
                || bag.item != null && bag.item.getItem() instanceof net.minecraft.item.ItemBlock
                || !RtsConfig.backpacks.allows(bag.model, use));
        bags.sort(java.util.Comparator.comparingInt((CarriedBackpack bag) -> priority(bag.model)).reversed()
                .thenComparing(bag -> bag.model));
        return bags;
    }

    public static BlockPos3 virtualPos(int kind, int slotIndex) {
        return new BlockPos3(slotIndex, VIRTUAL_BACKPACK_Y, kind);
    }

    public static boolean isVirtualBackpackPos(BlockPos3 pos) {
        return WorldStation.isVirtualBackpackPos(pos);
    }

    /** 从主背包调到快捷栏后，重试和库存记录必须使用实际的新槽位。 */
    public static BlockPos3 prepareForOpen(Minecraft mc, BlockPos3 pos) {
        return prepareForOpen(mc, pos, BackpackRules.CRAFT);
    }

    public static BlockPos3 prepareForOpen(Minecraft mc, BlockPos3 pos, int use) {
        if (pos.z != KIND_MAIN_INV || pos.x < 9 || pos.x >= ProductionInventory.limit(mc.thePlayer.inventory.mainInventory)) return pos;
        ItemStack bag = mc.thePlayer.inventory.mainInventory[pos.x];
        if (!canOpen(bag, use)) return pos;
        int slot = pickSafeHotbarSlot(mc.thePlayer);
        if (slot < 0) return pos;
        if (!HeadlessContainerHelper.swapMainInventoryToHotbar(mc, pos.x, slot)) return pos;
        return virtualPos(KIND_MAIN_INV, mc.thePlayer.inventory.currentItem);
    }

    /** 纯 Java、支持无头测试的背包分类器（零 Minecraft 类引用，Bug #14）。 */
    public static final class Classifier {
        private Classifier() {}

        public static boolean isBackpackClassOrRegistry(String className, String registryName) {
            String cls = className != null ? className.toLowerCase(Locale.ROOT) : "";
            String reg = registryName != null ? registryName.toLowerCase(Locale.ROOT) : "";
            if (cls.contains("itemadventurebackpack") || cls.contains("itembackpackbase")
                    || cls.contains("forestry.storage.items.itembackpack")
                    || cls.contains("itemgoldenbag") || cls.contains("itemenderpouch")
                    || cls.contains("itemblockshulkerbox") || cls.contains("itemgttoolbox")
                    || cls.contains("itemknapsack") || cls.contains("itemsatchel")
                    || cls.contains("itembackpack") || cls.contains("itempouch")
                    || cls.contains("itemflowerbag") || cls.contains("itemfocuspouch")) {
                return true;
            }
            String name = reg.substring(reg.indexOf(':') + 1);
            return name.contains("backpack") || reg.contains("golden_bag") || reg.contains("enderpouch")
                    || reg.contains("shulker_box") || reg.contains("knapsack") || reg.contains("satchel")
                    || reg.contains("gt.toolbox") || reg.contains("gt.item_toolbox");
        }
    }

    public static boolean isBackpackClassOrRegistry(String className, String registryName) {
        return Classifier.isBackpackClassOrRegistry(className, registryName);
    }

    /** 若 {@code stack} 属于任意受支持的背包、便携袋、腰包、匠魂背包或潜影盒，则返回 true。 */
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

    /** 若 {@code stack} 是仅服务端存储的背包（Eydamos 背包 / 末影袋，其内容在打开前仅存于服务端），则返回 true。 */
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
     * 扫描玩家主物品栏、穿戴的冒险背包、匠魂背包、Eydamos 个人穿戴背包以及 Baubles 饰品槽位，
     * 枚举所有可用的便携存储容器。
     */
    public static List<CarriedBackpack> scanPlayerBackpacks(EntityPlayer player) {
        List<CarriedBackpack> out = new ArrayList<>();
        if (player == null) return out;

        // 1. 主物品栏中的背包（冒险背包、林业背包、金袋子、Eydamos、末影袋、潜影盒、GT 工具箱、挎包等）
        if (player.inventory != null && player.inventory.mainInventory != null) {
            for (int i = 0; i < ProductionInventory.limit(player.inventory.mainInventory); i++) {
                ItemStack st = player.inventory.mainInventory[i];
                if (st == null || st.stackSize <= 0 || !isAnyBackpackItem(st)) continue;
                boolean serverOnly = isServerSyncedCarriedBackpack(st);
                Map<ItemKey, Integer> live = serverOnly ? null : readItemStackBackpackContents(st);
                String name = safeDisplayName(st, RtsI18n.zhEn("背包 #", "Backpack #") + i);
                out.add(new CarriedBackpack(virtualPos(KIND_MAIN_INV, i), name, KIND_MAIN_INV, i, !serverOnly, live, st));
            }
        }

        // 2. 穿戴的冒险背包（com.darkona.adventurebackpack.util.Wearing）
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
                            KIND_WORN_ADVENTURE, 0, true, live, worn));
                }
            } catch (Throwable ignored) {}
        }

        // 3. 匠魂穿戴背包（tconstruct.armor.ArmorProxyClient.knapsack / TPlayerStats）
        var knapsack = readTinkersKnapsack(player);
        if (knapsack != null) out.add(knapsack);

        // 4. Eydamos 穿戴式个人背包（模组已加载时可检测；内容在打开时缓存）
        if (isEydamosBackpackModLoaded() && !player.getEntityData().getString("pBackpackUUID").isEmpty()) {
            out.add(new CarriedBackpack(
                    virtualPos(KIND_WORN_EYDAMOS, 0),
                    RtsI18n.zhEn("个人穿戴背包(Backpack)", "Worn Personal Backpack"),
                    KIND_WORN_EYDAMOS, 0, false, null, null));
        }

        // 5. Baubles 饰品槽位（兼容将林业背包/冒险背包/挎包穿在 BaublesExpanded 扩展槽中的情况）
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
                                KIND_BAUBLES, i, !serverOnly, live, st));
                    }
                }
            } catch (Throwable ignored) {}
        }

        return out;
    }

    /**
     * 读取随身背包 NBT 中存储的所有可读物品堆叠（以及冒险背包的流体储罐）。
     * 支持冒险背包、林业背包、ExtraUtils 金袋子、Et Futurum 潜影盒、
     * GT 工具箱以及通用 NBT 列表格式。
     */
    public static Map<ItemKey, Integer> readItemStackBackpackContents(ItemStack backpack) {
        Map<ItemKey, Integer> counts = new LinkedHashMap<>();
        if (backpack == null || !backpack.hasTagCompound()) return counts;
        NBTTagCompound tag = backpack.getTagCompound();
        if (tag == null) return counts;

        // 1. 冒险背包：wearableData.inventory（39 个普通槽）+ leftTank/rightTank 流体储罐
        if (tag.hasKey("wearableData", 10)) {
            NBTTagCompound wd = tag.getCompoundTag("wearableData");
            if (wd.hasKey("inventory", 9)) {
                NBTTagList list = wd.getTagList("inventory", 10);
                for (int i = 0; i < list.tagCount(); i++) {
                    NBTTagCompound itemTag = list.getCompoundTagAt(i);
                    int slot = itemTag.hasKey("Slot") ? (itemTag.getByte("Slot") & 0xFF) : i;
                    if (!PortableGrid.storageIndex(slot)) continue;
                    addStackToCounts(counts, ItemStack.loadItemStackFromNBT(itemTag));
                }
            }
            readFluidTankTag(counts, wd, "leftTank");
            readFluidTankTag(counts, wd, "rightTank");
            return counts;
        }

        // 2. 林业背包：使用 36 进制键名（"0".."z"、"10"..）的 Slots 复合标签
        if (tag.hasKey("Slots", 10)) {
            NBTTagCompound slotsTag = tag.getCompoundTag("Slots");
            for (String k : BASE36_SLOT_KEYS) {
                if (slotsTag.hasKey(k, 10)) {
                    addStackToCounts(counts, ItemStack.loadItemStackFromNBT(slotsTag.getCompoundTag(k)));
                }
            }
            return counts;
        }

        // 3. 更多实用设备金袋子：items_0..items_53
        boolean sawGoldenBagKeys = false;
        for (String k : GOLDEN_BAG_SLOT_KEYS) {
            if (tag.hasKey(k, 10)) {
                sawGoldenBagKeys = true;
                addStackToCounts(counts, ItemStack.loadItemStackFromNBT(tag.getCompoundTag(k)));
            }
        }
        if (sawGoldenBagKeys) return counts;

        // 4. Et Futurum 潜影盒：BlockEntityTag.Items
        if (tag.hasKey("BlockEntityTag", 10)) {
            NBTTagCompound bet = tag.getCompoundTag("BlockEntityTag");
            if (bet.hasKey("Items", 9)) {
                readNbtItemList(counts, bet.getTagList("Items", 10));
                return counts;
            }
        }

        // 5. GregTech 工具箱：Inventory.Items
        if (tag.hasKey("Inventory", 10)) {
            NBTTagCompound invTag = tag.getCompoundTag("Inventory");
            if (invTag.hasKey("Items", 9)) {
                readNbtItemList(counts, invTag.getTagList("Items", 10));
                return counts;
            }
        }

        // 6. 挎包、钢铁背包、ProjectRed、BetterStorage、植物魔法/神秘时代袋子使用的通用 NBT 列表标签
        for (String lk : GENERIC_LIST_KEYS) {
            if (tag.hasKey(lk, 9)) {
                readNbtItemList(counts, tag.getTagList(lk, 10));
                if (!counts.isEmpty()) return counts;
            }
        }
        return counts;
    }

    private static CarriedBackpack readTinkersKnapsack(EntityPlayer player) {
        initTicKnapsack();
        if (mTicStatsGet == null && fTicProxyKnapsack == null) return null;
        try {
            // 检查玩家是否在匠魂 ArmorExtended 的 2 号槽位实际穿戴了背包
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
            if (knapsackInv == null || armorInv == null) return null;
            ItemStack worn = armorInv.getStackInSlot(2);
            if (worn == null || worn.stackSize <= 0) return null;
            Map<ItemKey, Integer> counts = new LinkedHashMap<>();
            int free = 0;
            for (int i = 0; i < knapsackInv.getSizeInventory(); i++) {
                var stack = knapsackInv.getStackInSlot(i);
                if (stack == null || stack.stackSize <= 0) free++;
                else addStackToCounts(counts, stack);
            }
            return new CarriedBackpack(virtualPos(KIND_WORN_TIC_KNAPSACK, 0),
                    safeDisplayName(worn, RtsI18n.zhEn("匠魂行囊", "Tinkers' Knapsack")),
                    KIND_WORN_TIC_KNAPSACK, 0, true, counts, worn, free);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean canOpen(ItemStack bag, int use) {
        return isAnyBackpackItem(bag) && !(bag.getItem() instanceof net.minecraft.item.ItemBlock)
                && RtsConfig.backpacks.allows(model(bag), use);
    }

    public static int tryOpenVirtualBackpack(Minecraft mc, BlockPos3 vpos) {
        return tryOpenVirtualBackpack(mc, vpos, BackpackRules.CRAFT);
    }

    /** 1 已请求打开，0 等待切换到快捷栏，-1 当前背包不可用。 */
    public static int tryOpenVirtualBackpack(Minecraft mc, BlockPos3 vpos, int use) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || !isVirtualBackpackPos(vpos)) {
            return -1;
        }
        int kind = vpos.z;
        int slotIdx = vpos.x;
        if (kind != KIND_MAIN_INV && available(mc.thePlayer, use).stream().noneMatch(b -> vpos.equals(b.virtualPos)))
            return -1;

        if (kind == KIND_WORN_ADVENTURE) return openAdventure(true) ? 1 : -1;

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
            if (slotIdx < 0 || slotIdx >= ProductionInventory.limit(mc.thePlayer.inventory.mainInventory)) return -1;
            ItemStack bag = mc.thePlayer.inventory.mainInventory[slotIdx];
            if (!canOpen(bag, use)) return -1;
            if (slotIdx >= 9) return 0; // 仅由 prepareForOpen 执行交换并跟踪新位置
            mc.thePlayer.inventory.currentItem = slotIdx;
            mc.playerController.updateController();
            ItemStack held = mc.thePlayer.inventory.getCurrentItem();
            if (held == null || !isAnyBackpackItem(held)) return 0;
            if (grid(held, false) == PortableGrid.BACKPACK && openAdventure(false)) return 1;
            // 确保玩家未处于潜行状态，使右键能够正常打开背包 GUI 而不是放置方块或切换模式！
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
     * 解析手动打开的背包 {@link Container} 对应哪个虚拟背包 {@link BlockPos3}，
     * 以便 {@link com.gtnhrts.production.execution.TaskManager#trackManualStorageOpen} 缓存由服务端同步的背包（如 Eydamos、末影袋）！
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
        for (int i = 8; i >= 0; i--) if (!isAnyBackpackItem(player.inventory.mainInventory[i])) return i;
        return -1;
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
        if (st != null) StationRegistry.addStackAndContainedFluid(counts, st, st.stackSize);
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
