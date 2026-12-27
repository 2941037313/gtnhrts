package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.gui.ChestWindowSync;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.ISidedInventory;
import net.minecraft.inventory.Slot;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 通过匠魂合成站取组合箱物品时，只能使用已核实、完整映射到目标组合箱的槽位。 */
public final class CompartmentProxyHelper {
    public static final String BINNIE_CONTAINER_CLASS = "binnie.core.craftgui.minecraft.ContainerCraftGUI";
    public static final String TCON_STATION_TILE_CLASS = "tconstruct.tools.logic.CraftingStationLogic";
    public static final String TCON_STATION_CONTAINER_CLASS = "tconstruct.tools.inventory.CraftingStationContainer";
    public static final String TCON_CHEST_SLOT_CLASS = "tconstruct.tools.gui.ChestSlot";
    public static final String TCON_PATTERN_CHEST_CLASS = "tconstruct.tools.logic.PatternChestLogic";
    public static final String TCON_FURNACE_CLASS = "tconstruct.tools.logic.FurnaceLogic";
    public static final String TCON_TOOL_STATION_CLASS = "tconstruct.tools.logic.ToolStationLogic";
    public static final String TCON_CONFIG_CLASS = "tconstruct.util.config.PHConstruct";

    private CompartmentProxyHelper() {}

    /**
     * Binnie 多页组合箱的异步槽注册与点击模式纯策略（零 Minecraft 依赖）。
     *
     * <p>Binnie 服务端建窗时仅有 0 个槽位，客户端打开 GUI 后本地立即构造 436 个槽位，
     * 再分批发送 {@code MessageCraftGUI(slot-reg)}；服务端分两次下发 {@code S30(400)} 与 {@code S30(436)}。
     * 在完整 {@code S30(436)} 到达前，服务端尚未注册玩家槽或全部箱格，此时任何点击都会失效或被
     * {@code transferStackInSlot} 恒返回 {@code null} 掩盖成伪确认 {@code S32(true)}。
     */
    public static final class BinnieSyncPolicy {
        public static final int MAX_BINNIE_FULL_SYNC_WAIT_TICKS = 60;

        private BinnieSyncPolicy() {}

        public static boolean isBinnieContainerClass(String containerClassName) {
            return BINNIE_CONTAINER_CLASS.equals(containerClassName);
        }

        public static boolean isCraftingStationContainerClass(String containerClassName) {
            return TCON_STATION_CONTAINER_CLASS.equals(containerClassName);
        }

        public static boolean isFullSlotRegistrationComplete(int playerSlots,
                                                             int storageSlots,
                                                             int expectedStorageSlots,
                                                             boolean fullWindowSynced) {
            return playerSlots == 36
                    && expectedStorageSlots > 0 && storageSlots == expectedStorageSlots
                    && fullWindowSynced;
        }

        /**
         * Binnie {@code ContainerCraftGUI.transferStackInSlot} 恒返回 {@code null}（绕过原版 {@code S32} 校验）且优先塞入快捷栏；
         * TConstruct {@code CraftingStationContainer.transferStackInSlot} 会在 {@code shiftClickToGrid} 或匠魂工具/箭矢上
         * 把物品吸进合成格。两者一律禁用 Shift 取物，统一走精确 {@code MODE_PICKUP} 搬运。
         */
        public static boolean allowShiftClickWithdraw(String containerClassName, boolean craftingStationProxy) {
            return !craftingStationProxy && !isBinnieContainerClass(containerClassName)
                    && !isCraftingStationContainerClass(containerClassName);
        }
    }

    /**
     * 严格镜像 TConstruct {@code CraftingStationLogic.getGuiContainer} 按 {@code ForgeDirection.VALID_DIRECTIONS}
     * 顺序（DOWN, UP, NORTH, SOUTH, WEST, EAST）扫描首个相邻容器的纯 Java 判定策略。
     */
    public static final class CraftingStationBindPolicy {
        private CraftingStationBindPolicy() {}

        public record NeighborTile(BlockPos3 pos,
                                   String className,
                                   boolean isInventory,
                                   boolean isSidedInventory,
                                   int accessibleSlotsFromOppositeSide,
                                   boolean isCraftingStation,
                                   boolean isPatternChest,
                                   boolean isFurnace,
                                   boolean isToolStation) {}

        public record ProxyCandidate(BlockPos3 stationPos, boolean permitted, boolean bindsTarget) {}

        public static boolean isIgnoredByCraftingStation(NeighborTile neighbor, Set<?> blacklist) {
            if (neighbor == null || !neighbor.isInventory) return true;
            if (neighbor.isCraftingStation || neighbor.isPatternChest || neighbor.isFurnace || neighbor.isToolStation) {
                return true;
            }
            if (blacklist != null && neighbor.className != null && blacklist.contains(neighbor.className)) {
                return true;
            }
            return neighbor.isSidedInventory && neighbor.accessibleSlotsFromOppositeSide <= 0;
        }

        public static BlockPos3 selectPrimaryInventory(List<NeighborTile> orderedNeighbors, Set<?> blacklist) {
            if (orderedNeighbors == null || orderedNeighbors.isEmpty()) return null;
            for (NeighborTile neighbor : orderedNeighbors) {
                if (!isIgnoredByCraftingStation(neighbor, blacklist)) {
                    return neighbor.pos;
                }
            }
            return null;
        }

        public static boolean doesStationBindTarget(BlockPos3 targetChestPos,
                                                    List<NeighborTile> orderedNeighbors,
                                                    Set<?> blacklist) {
            if (targetChestPos == null) return false;
            return targetChestPos.equals(selectPrimaryInventory(orderedNeighbors, blacklist));
        }

        public static BlockPos3 selectBestProxyStation(BlockPos3 playerFeet, List<ProxyCandidate> candidates) {
            if (candidates == null || candidates.isEmpty()) return null;
            BlockPos3 best = null;
            double bestDistSq = Double.MAX_VALUE;
            for (ProxyCandidate candidate : candidates) {
                if (candidate == null || candidate.stationPos == null || !candidate.permitted || !candidate.bindsTarget) {
                    continue;
                }
                double distSq = playerFeet == null ? 0.0D : candidate.stationPos.distSq(playerFeet);
                if (best == null || distSq < bestDistSq
                        || (distSq == bestDistSq && comparePos(candidate.stationPos, best) < 0)) {
                    best = candidate.stationPos;
                    bestDistSq = distSq;
                }
            }
            return best;
        }

        private static int comparePos(BlockPos3 a, BlockPos3 b) {
            int c = Integer.compare(a.x, b.x);
            if (c != 0) return c;
            c = Integer.compare(a.y, b.y);
            if (c != 0) return c;
            return Integer.compare(a.z, b.z);
        }
    }

    /**
     * 打开 {@code CraftingStationContainer} 后的运行时代理身份与槽位完整性核验策略（零 Minecraft 依赖）。
     */
    public static final class RuntimeProxyVerificationPolicy {
        private RuntimeProxyVerificationPolicy() {}

        public static boolean isValidProxyWindow(boolean isCraftingStationContainer,
                                                 boolean fullWindowSynced,
                                                 boolean logicMatchesProxyTile,
                                                 boolean proxyTileValid,
                                                 boolean targetTileValid,
                                                 boolean firstInventoryMatchesTarget,
                                                 boolean secondInventoryNull,
                                                 int verifiedTargetSlotCount,
                                                 int expectedTargetSlotCount) {
            if (!isCraftingStationContainer || !fullWindowSynced || !logicMatchesProxyTile
                    || !proxyTileValid || !targetTileValid
                    || !firstInventoryMatchesTarget || !secondInventoryNull) {
                return false;
            }
            return expectedTargetSlotCount > 0 && verifiedTargetSlotCount == expectedTargetSlotCount;
        }
    }

    public static boolean isBinnieContainer(Container container) {
        return container != null && BinnieSyncPolicy.isBinnieContainerClass(container.getClass().getName());
    }

    public static boolean isCraftingStationContainer(Container container) {
        return container != null && BinnieSyncPolicy.isCraftingStationContainerClass(container.getClass().getName());
    }

    public static boolean isCraftingStationTile(TileEntity te) {
        return te != null && TCON_STATION_TILE_CLASS.equals(te.getClass().getName());
    }

    /** 校验已打开的 Binnie {@code ContainerCraftGUI} 确实绑定到 {@code targetTile}。 */
    public static boolean matchesBinnieTargetTile(Container open, TileEntity targetTile) {
        if (!isBinnieContainer(open) || targetTile == null || targetTile.isInvalid()) return false;
        if (Binnie.INSTANCE != null) {
            try {
                Object window = Binnie.INSTANCE.window.get(open);
                return window != null && sameCompartment(Binnie.INSTANCE.inventory.invoke(window), targetTile);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return false;
            }
        }
        // 旧版没有 Window.getInventory() 时，至少要能从槽位确认同一个方块实体。
        boolean matched = false;
        for (Object obj : open.inventorySlots) {
            if (obj instanceof Slot slot && slot.inventory instanceof TileEntity owner) {
                if (!sameCompartment(owner, targetTile)) return false;
                matched = true;
            }
        }
        return matched;
    }

    /** Binnie can retain its pre-sync inventory in Window while a new tile is registered at the same position. */
    static boolean sameCompartment(Object owner, TileEntity target) {
        if (owner == target) return true;
        return owner instanceof TileEntity old && old instanceof IInventory before && target instanceof IInventory live
                && old.getClass() == target.getClass() && old.getWorldObj() != null && old.getWorldObj() == target.getWorldObj()
                && old.xCoord == target.xCoord && old.yCoord == target.yCoord && old.zCoord == target.zCoord
                && old.isInvalid() && !target.isInvalid() && before.getSizeInventory() > 0
                && before.getSizeInventory() == live.getSizeInventory()
                && StationRegistry.isBinnieCompartmentTile(old) && StationRegistry.isBinnieCompartmentTile(target);
    }

    public static boolean matchesCraftingStationTile(Container open, TileEntity proxyTile) {
        if (!isCraftingStationContainer(open) || proxyTile == null || proxyTile.isInvalid()) return false;
        return stationFor(open) == proxyTile;
    }

    static boolean permitsStation(StorageAccessConfig access, BlockPos3 pos, BlockPos3 feet) {
        return pos != null && !access.isManuallyBlocked(pos) && access.isStationPermitted(pos, feet)
                && access.inStorageRange(pos, feet);
    }

    /**
     * 仅为 Binnie 组合箱寻找紧邻且可确认指向同一箱子的匠魂合成站代理。
     * 若目标箱不是 Binnie 组合箱、合成站被黑名单/禁区拦截，或合成站按原版方向优先级会绑定到其他箱子，均返回 {@code null}。
     */
    public static BlockPos3 findProxyCraftingStation(Minecraft mc,
                                                     BlockPos3 targetChestPos,
                                                     TileEntity targetTile,
                                                     BlockPos3 playerFeet) {
        if (mc == null || mc.theWorld == null || targetChestPos == null
                || targetTile == null || targetTile.isInvalid()
                || !StationRegistry.isBinnieCompartmentTile(targetTile)) {
            return null;
        }
        Set<?> blacklist = stationBlacklist();
        if (blacklist == null || blacklist.contains(targetTile.getClass().getName())) {
            return null;
        }
        World world = mc.theWorld;
        StorageAccessConfig access = StorageAccessConfig.get();
        List<CraftingStationBindPolicy.ProxyCandidate> candidates = new ArrayList<>();
        for (ForgeDirection dir : ForgeDirection.VALID_DIRECTIONS) {
            BlockPos3 stationPos = new BlockPos3(
                    targetChestPos.x + dir.offsetX,
                    targetChestPos.y + dir.offsetY,
                    targetChestPos.z + dir.offsetZ);
            if (StationRegistry.loadedStorageChunk(world, stationPos.x, stationPos.y, stationPos.z) == null) {
                continue;
            }
            TileEntity stationTe = world.getTileEntity(stationPos.x, stationPos.y, stationPos.z);
            if (!isCraftingStationTile(stationTe) || stationTe.isInvalid()) {
                continue;
            }
            boolean permitted = permitsStation(access, stationPos, playerFeet);
            if (!permitted) continue;
            List<CraftingStationBindPolicy.NeighborTile> neighbors = inspectStationNeighbors(world, stationPos);
            boolean bindsTarget = neighbors != null
                    && CraftingStationBindPolicy.doesStationBindTarget(targetChestPos, neighbors, blacklist);
            candidates.add(new CraftingStationBindPolicy.ProxyCandidate(stationPos, true, bindsTarget));
        }
        return CraftingStationBindPolicy.selectBestProxyStation(playerFeet, candidates);
    }

    /**
     * 运行时核验已打开的 {@code CraftingStationContainer} 是否严格绑定到 {@code proxyTile} 与 {@code targetTile}，
     * 并仅提取 {@code ChestSlot} 中属于 {@code targetTile} 且槽位索引完整、无重复的槽位列表。
     * 任一条件不满足即返回 {@code null}，严禁误碰合成格或其他相邻箱子。
     */
    public static List<Slot> extractVerifiedProxyStorageSlots(Container open,
                                                              TileEntity proxyTile,
                                                              TileEntity targetTile) {
        Tinker api = Tinker.INSTANCE;
        if (api == null || !isCraftingStationContainer(open) || proxyTile == null
                || !(targetTile instanceof IInventory inv) || !StationRegistry.isBinnieCompartmentTile(targetTile)) {
            return null;
        }
        TileEntity logic = stationFor(open);
        if (logic == null) return null;
        Object firstInv, secondInv;
        try {
            firstInv = api.first.invoke(logic);
            secondInv = api.second.invoke(logic);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
        int expectedSlots = inv.getSizeInventory();
        List<Slot> verified = collectVerifiedChestSlots(open, targetTile, expectedSlots);
        boolean ok = RuntimeProxyVerificationPolicy.isValidProxyWindow(
                isCraftingStationContainer(open),
                ChestWindowSync.received(open),
                logic == proxyTile,
                !proxyTile.isInvalid(),
                !targetTile.isInvalid(),
                firstInv == targetTile,
                secondInv == null,
                verified == null ? 0 : verified.size(),
                expectedSlots);
        return ok ? verified : null;
    }

    /**
     * 供 {@link StationRegistry} 在记录打开容器快照时核验 {@code CraftingStationContainer} 是否严格绑定到 {@code liveStorageTe}。
     */
    public static List<Slot> verifyProxyWindowForRecord(Container open, TileEntity liveStorageTe) {
        if (!isCraftingStationContainer(open) || liveStorageTe == null || liveStorageTe.isInvalid()) {
            return null;
        }
        return extractVerifiedProxyStorageSlots(open, stationFor(open), liveStorageTe);
    }

    private static List<Slot> collectVerifiedChestSlots(Container open, TileEntity targetTile, int expectedSlots) {
        if (expectedSlots <= 0 || expectedSlots > open.inventorySlots.size()) return null;
        List<Slot> result = new ArrayList<>(expectedSlots);
        boolean[] seen = new boolean[expectedSlots];
        for (Object obj : open.inventorySlots) {
            if (!(obj instanceof Slot slot)) continue;
            if (!TCON_CHEST_SLOT_CLASS.equals(slot.getClass().getName())) continue;
            if (slot.inventory != targetTile) {
                return null;
            }
            int idx = slot.getSlotIndex();
            if (idx < 0 || idx >= seen.length || seen[idx]) return null;
            seen[idx] = true;
            result.add(slot);
        }
        return result;
    }

    private static List<CraftingStationBindPolicy.NeighborTile> inspectStationNeighbors(World world, BlockPos3 stationPos) {
        List<CraftingStationBindPolicy.NeighborTile> list = new ArrayList<>(6);
        for (ForgeDirection dir : ForgeDirection.VALID_DIRECTIONS) {
            int nx = stationPos.x + dir.offsetX;
            int ny = stationPos.y + dir.offsetY;
            int nz = stationPos.z + dir.offsetZ;
            // 若合成站的任一相邻区块尚未加载，无法确认是否有优先级更高的相邻箱子，保守放弃代理。
            if (StationRegistry.loadedStorageChunk(world, nx, ny, nz) == null) {
                return null;
            }
            TileEntity te = world.getTileEntity(nx, ny, nz);
            if (te == null || te.isInvalid()) {
                continue;
            }
            String clsName = te.getClass().getName();
            boolean isInv = te instanceof IInventory;
            boolean isSided = te instanceof ISidedInventory;
            int accessibleSlots = -1;
            if (isSided) {
                try {
                    int[] slots = ((ISidedInventory) te).getAccessibleSlotsFromSide(dir.getOpposite().ordinal());
                    accessibleSlots = slots == null ? 0 : slots.length;
                } catch (RuntimeException | LinkageError unavailable) {
                    return null;
                }
            }
            list.add(new CraftingStationBindPolicy.NeighborTile(
                    new BlockPos3(nx, ny, nz),
                    clsName,
                    isInv,
                    isSided,
                    accessibleSlots,
                    TCON_STATION_TILE_CLASS.equals(clsName),
                    isClassOrSuper(te.getClass(), TCON_PATTERN_CHEST_CLASS),
                    te instanceof TileEntityFurnace || isClassOrSuper(te.getClass(), TCON_FURNACE_CLASS),
                    isClassOrSuper(te.getClass(), TCON_TOOL_STATION_CLASS)));
        }
        return list;
    }

    private static boolean isClassOrSuper(Class<?> type, String className) {
        Class<?> current = type;
        while (current != null && current != Object.class) {
            if (className.equals(current.getName())) return true;
            current = current.getSuperclass();
        }
        return false;
    }

    // 延迟加载可选模组。任何一步无法核实绑定关系时，改走箱子本身。
    private record Binnie(Field window, Method inventory) {
        private static final Binnie INSTANCE = load();

        private static Binnie load() {
            try {
                Field window = Class.forName(BINNIE_CONTAINER_CLASS).getDeclaredField("window");
                window.setAccessible(true);
                return new Binnie(window, window.getType().getMethod("getInventory"));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                return null;
            }
        }
    }

    private record Tinker(Field logic, Method first, Method second, Field blacklist) {
        private static final Tinker INSTANCE = load();

        private static Tinker load() {
            try {
                Class<?> station = Class.forName(TCON_STATION_TILE_CLASS);
                return new Tinker(Class.forName(TCON_STATION_CONTAINER_CLASS).getField("logic"),
                        station.getMethod("getFirstInventory"), station.getMethod("getSecondInventory"),
                        Class.forName(TCON_CONFIG_CLASS).getField("craftingStationBlacklist"));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                return null;
            }
        }
    }

    private static TileEntity stationFor(Container open) {
        Tinker api = Tinker.INSTANCE;
        if (api == null) return null;
        try {
            return api.logic.get(open) instanceof TileEntity tile ? tile : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    private static Set<?> stationBlacklist() {
        Tinker api = Tinker.INSTANCE;
        if (api == null) return null;
        try {
            return api.blacklist.get(null) instanceof Set<?> entries ? entries : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }
}
