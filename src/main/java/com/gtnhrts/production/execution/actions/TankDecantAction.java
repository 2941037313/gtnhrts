package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.GtStorageTank;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.GtnhToolMatcher;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.ProductionJob.FluidContainerReservationPolicy;
import com.gtnhrts.production.execution.TankContainerFill;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.ChatComponentText;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.FluidStack;

import java.util.Map;

/** 在独立仓无法直接接受一整罐时，用真实储罐容器槽装一轮单元，然后带着罐回到原仓。 */
final class TankDecantAction implements IExecutionStep {
    private enum Phase { PREPARE, FETCH, EQUIP, PLACE, CONFIRM, OPEN, FILL, RECOVER_CELL, DRAIN_STANDALONE, REMOVE, PICKUP }
    private final ItemStack tank;
    private final boolean standaloneTank;
    private final FluidStack fluid;
    private final ItemKey empty = ItemKeyAdapter.getUniversalFluidCellKey();
    private final int reservedCells;
    private final int requestedCells;
    private final MeteredPortion meter;
    private final BlockPos3 destination;
    private final GuiClickDriver clicks = new GuiClickDriver();
    private Phase phase = Phase.PREPARE;
    private IExecutionStep child;
    private BlockPos3 pos;
    private TileEntity placed;
    private net.minecraft.world.World placementWorld;
    private Container window;
    private int tick, hotbar, previousSlot, quantity, beforeFilled, beforeTanks, standaloneCooldown;
    private boolean inserted;
    private boolean takingOutput;
    private int beforeInput;
    private int cellSlot = -1;
    private boolean splitCell, pickedCell, drainedCell, parkedCell;
    private String failure = "";

    private TankDecantAction(ItemStack source, FluidStack contents, int need, int reserved,
                             BlockPos3 destination, MeteredPortion meter) {
        tank = source.copy();
        tank.stackSize = 1;
        standaloneTank = isStandaloneDecantTank(source);
        fluid = contents.copy();
        this.meter = meter;
        requestedCells = meter == null ? Math.min(64, Math.min(need, contents.amount) / 1000) : 1;
        reservedCells = reserved;
        this.destination = destination;
    }

    /** AE2FC 赛特斯石英水槽等支持放地右键抽液且拆回自动保留 NBT 流体的便携独立方块储罐。 */
    static boolean isStandaloneDecantTank(ItemStack stack) {
        if (stack == null || stack.getItem() == null || !ItemKeyAdapter.isBulkFluidCarrier(stack)) return false;
        String reg = ItemKeyAdapter.getCachedRegistryId(stack.getItem());
        return "ae2fc:certus_quartz_tank".equalsIgnoreCase(reg);
    }

    static boolean canPlace(ItemStack stack) {
        if (stack == null || !ItemKeyAdapter.isBulkFluidCarrier(stack)) return false;
        if (isStandaloneDecantTank(stack)) return true;
        if (!(stack.getItem() instanceof gregtech.common.blocks.ItemMachines)) return false;
        // 只放置拆回时会把流体写入物品 NBT 的 GT 数字罐及 GT++ 分级罐。
        var tag = stack.getTagCompound();
        return tag == null || (!tag.getBoolean("mVoidFluidFull") && !tag.getBoolean("mVoidOverflow"));
    }

    static TankDecantAction select(Minecraft mc, String name, int need, Map<ItemKey, Integer> reserved,
                                   BlockPos3 destination) {
        if (need <= 0 || mc.thePlayer.capabilities.isCreativeMode) return null;
        for (var stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (need < 1000) {
                MeteredPortion dose = MeteredPortion.plan(stack, mc.thePlayer.inventory.mainInventory, name, need, reserved);
                if (dose != null) return new TankDecantAction(dose.tank, ItemKeyAdapter.getContainedFluid(stack),
                        need, 0, destination, dose);
                continue;
            }
            if (!canPlace(stack)) continue;
            var fs = ItemKeyAdapter.getContainedFluid(stack);
            if (fs == null || fs.amount <= need || !fs.getFluid().getName().equalsIgnoreCase(name)) continue;
            if (FluidContainerReservationPolicy.countMatchingSolidReservation(reserved, ItemKeyAdapter.fromStack(stack)) > 0) continue;
            int keep = FluidContainerReservationPolicy.countMatchingSolidReservation(reserved,
                    ItemKeyAdapter.getUniversalFluidCellKey());
            return new TankDecantAction(stack, fs, need, keep, destination, null);
        }
        return null;
    }

    MeteredPortion measured() { return meter; }

    static String requirements(int need) {
        if (need <= 0 || need >= 1000) return "";
        return com.gtnhrts.client.RtsI18n.zhEn(
                "。或在背包准备调至 " + need + " L 的空 GT 容量烧瓶，使用大型单元时另需能装下整份液体的空 GT 储罐和扳手",
                ". Alternatively carry an empty GT volumetric flask set to " + need
                + " L. Large cells also need an empty GT tank fitting all contents and a wrench");
    }

    private int initialAmount() { return meter == null ? fluid.amount : meter.initialTankAmount(); }
    private int returnedAmount() { return meter == null ? fluid.amount - quantity * 1000 : meter.finalTankAmount(); }

    private int countFilled(Minecraft mc) {
        if (meter != null) return MeteredPortion.count(mc.thePlayer.inventory.mainInventory, meter.output());
        int result = 0;
        for (var stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            var fs = FluidDisposeAction.filledUniversalCell(stack);
            if (fs != null && fs.amount == 1000 && fs.isFluidEqual(fluid)) result += stack.stackSize;
        }
        return result;
    }

    private int countTanks(Minecraft mc, int mb) {
        int count = 0;
        for (var stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (stack == null || !tank.isItemEqual(stack)) continue;
            FluidStack contents = ItemKeyAdapter.getContainedFluid(stack);
            if (mb == 0 ? contents == null : contents != null && contents.amount == mb && contents.isFluidEqual(fluid)) {
                count += stack.stackSize;
            }
        }
        return count;
    }

    private boolean isEmptyDecantCell(ItemStack stack) {
        if (stack == null || stack.stackSize <= 0) return false;
        if (meter != null) return MeteredPortion.same(meter.input(), stack);
        return ItemKeyAdapter.isEmptyUniversalFluidCell(stack)
                || (ItemKeyAdapter.stackMatches(stack, empty) && ItemKeyAdapter.isEmptyFluidContainer(stack));
    }

    private int usableCells(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return 0;
        int sum = 0;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (isEmptyDecantCell(st)) sum += st.stackSize;
        }
        ItemStack cursor = mc.thePlayer.inventory.getItemStack();
        if (isEmptyDecantCell(cursor)) sum += cursor.stackSize;
        return Math.max(0, sum - reservedCells);
    }

    private static boolean permitted(BlockPos3 p) {
        var rules = StorageAccessConfig.get();
        return rules.isMachinePartPermitted(p) && !rules.isManuallyBlocked(p);
    }

    private static InputOverrideHandler.AimHit support(Minecraft mc, BlockPos3 p) {
        var world = mc.theWorld;
        if (!world.blockExists(p.x, p.y, p.z) || !world.isAirBlock(p.x, p.y, p.z)
                || !permitted(p) || !permitted(p.offset(0, -1, 0)) || !world.checkNoEntityCollision(AxisAlignedBB.getBoundingBox(
                p.x, p.y, p.z, p.x + 1, p.y + 1, p.z + 1))) return null;
        BlockPos3 floor = p.offset(0, -1, 0);
        if (!world.isSideSolid(floor.x, floor.y, floor.z, ForgeDirection.UP)
                || !world.getBlock(floor.x, floor.y, floor.z).isOpaqueCube()) return null;
        // 不连上相邻的管道、漏斗、仓室或自动输出面。
        for (var side : ForgeDirection.VALID_DIRECTIONS) {
            if (world.getTileEntity(p.x + side.offsetX, p.y + side.offsetY, p.z + side.offsetZ) != null) return null;
        }
        return InputOverrideHandler.findReachableBlockSideHit(mc, floor, ForgeDirection.UP, false);
    }

    private static BlockPos3 findSite(Minecraft mc) {
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        for (int d = 1; d <= 3; d++) {
            for (int dx = -d; dx <= d; dx++) for (int dz = -d; dz <= d; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != d) continue;
                var p = feet.offset(dx, 0, dz);
                if (support(mc, p) != null) return p;
            }
        }
        return null;
    }

    private boolean sameTank(Minecraft mc) {
        var current = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        if (current != placed || current == null || current.isInvalid()) return false;
        if (standaloneTank) return UnifiedStorageBridge.isStandaloneFluidTank(current);
        return current instanceof IGregTechTileEntity gt
                && gt.getMetaTileID() == tank.getItemDamage() && UnifiedStorageBridge.isGtDigitalTank(current);
    }

    private boolean confirmedTankAmount(int expected) {
        var handlers = FluidGuiHelper.findFluidHandlers(window);
        if (handlers.size() != 1 || !handlers.get(0).canDrainSlot()) return false;
        FluidStack seen = handlers.get(0).getValue();
        return expected == 0 ? seen == null || seen.amount == 0
                : seen != null && seen.amount == expected && seen.isFluidEqual(fluid);
    }

    /** GT 实体灌装槽要求装满容器。剩余液量不足整单元时，只有真实 MUI2 流体槽可按余量抽取。 */
    private Status recoverCell(Minecraft mc) {
        if (!sameTank(mc) || window == null || window != HeadlessContainerHelper.getOpenServerContainer(mc)
                || !GtStorageTank.matchesWindow(window, placed)) return fail(mc, "回收余液时储罐窗口已变化");
        if (tick > 120) return fail(mc, "未确认大型单元余液和空罐，请核对容器");
        if (!clicks.isIdle()) {
            clicks.tick(mc);
            return Status.RUNNING;
        }
        var inventory = mc.thePlayer.inventory;
        var cursor = inventory.getItemStack();
        var slots = ContainerSlotAdapter.inspect(window, WorldStation.storage(pos, "临时储罐"), placed);
        if (slots.storageSlots.size() != 2 || slots.storageSlots.stream().anyMatch(s -> s.getHasStack()))
            return fail(mc, "回收余液时储罐物品槽已变化");
        if (!pickedCell) {
            if (cursor != null) return fail(mc, "回收余液前光标已被占用");
            if (!confirmedTankAmount(meter.tankBefore())) return Status.RUNNING;
            var source = slots.playerSlots.stream().filter(s -> isEmptyDecantCell(s.getStack()))
                    .min(java.util.Comparator.comparingInt(s -> s.getStack().stackSize)).orElse(null);
            if (source == null) return fail(mc, "未找到分装后的空单元");
            if (source.getStack().stackSize > 1) {
                if (splitCell) return Status.RUNNING;
                var spare = slots.playerSlots.stream().filter(s -> !s.getHasStack()).findFirst().orElse(null);
                if (spare == null) return fail(mc, "请留一个空格单独取出大型单元");
                clicks.enqueueMoveExact(window, source, spare, 1);
                splitCell = true;
                return Status.RUNNING;
            }
            beforeInput = MeteredPortion.count(inventory.mainInventory, meter.input());
            beforeFilled = countFilled(mc);
            cellSlot = source.slotNumber;
            clicks.enqueueLeftClick(window, cellSlot);
            pickedCell = true;
        } else if (!drainedCell) {
            if (cursor == null) return Status.RUNNING;
            if (!isEmptyDecantCell(cursor) || cursor.stackSize != 1 || !confirmedTankAmount(meter.tankBefore()))
                return fail(mc, "余液或大型单元已变化");
            var handler = FluidGuiHelper.findOutputTankWith(window, fluid.getFluid().getName());
            if (!FluidGuiHelper.canDrainInto(handler, cursor) || !FluidGuiHelper.clickFluidSlot(handler, false))
                return fail(mc, "无法从储罐回收余液");
            drainedCell = true;
        } else if (!parkedCell) {
            if (!MeteredPortion.same(meter.output(), cursor) || cursor.stackSize != 1 || !confirmedTankAmount(0))
                return Status.RUNNING;
            if (window.getSlot(cellSlot).getHasStack()) return fail(mc, "大型单元原位置已被占用");
            clicks.enqueueLeftClick(window, cellSlot);
            parkedCell = true;
        } else if (cursor == null && countFilled(mc) == beforeFilled + 1 && confirmedTankAmount(0)
                && MeteredPortion.count(inventory.mainInventory, meter.input()) == beforeInput - 1) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            beforeTanks = countTanks(mc, 0);
            next(Phase.REMOVE);
        }
        return Status.RUNNING;
    }

    private Status fail(Minecraft mc, String reason) {
        failure = reason + (pos == null ? "" : "，分装位置 " + pos);
        if (child != null) child.cancel(mc);
        clicks.clear();
        if (window != null && window == HeadlessContainerHelper.getOpenServerContainer(mc)) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
        return Status.FAILED;
    }

    private void next(Phase phase) {
        this.phase = phase;
        tick = 0;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return Status.FAILED;
        tick++;
        var player = mc.thePlayer;
        var inventory = player.inventory.mainInventory;
        if (placementWorld != null && mc.theWorld != placementWorld) return fail(mc, "分装期间世界发生了变化");
        if (player.capabilities.isCreativeMode || (pos != null && !permitted(pos))) {
            return fail(mc, "当前无法安全操作临时储罐");
        }
        switch (phase) {
            case PREPARE -> {
                if (HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    if (tick > 30) return fail(mc, "无法关闭原机器窗口");
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.RUNNING;
                }
                previousSlot = player.inventory.currentItem;
                if (!standaloneTank) {
                    boolean wrench = false;
                    for (var st : ProductionInventory.slots(inventory)) {
                        if (GtnhToolMatcher.isToolStackUsable(st) && GtnhToolMatcher.collectToolClasses(st).contains("wrench")
                                && !GtnhToolMatcher.isAreaOfEffectTool(st)) wrench = true;
                    }
                    if (!wrench) return fail(mc, "临时分装需要一把可用的单方块扳手");
                }
                if (meter != null && usableCells(mc) == 0) return fail(mc, "定量分装的来源或量具已变化");
                if (usableCells(mc) == 0) {
                    var registry = StationRegistry.get();
                    for (var source : registry.findStoragesContaining(empty)) {
                        if (registry.isAutomationBufferStorage(mc.theWorld, source)) continue;
                        int available = registry.getStoredCountIn(source, empty);
                        if (available > 0) {
                            child = new StorageFetchAction(source, Map.of(empty, Math.min(requestedCells, available)), destination);
                            next(Phase.FETCH);
                            return Status.RUNNING;
                        }
                    }
                    return fail(mc, "分装需要空通用流体单元 (no empty Fluid Cells available)");
                }
                next(Phase.EQUIP);
            }
            case FETCH -> {
                Status result = child.tick(mc);
                if (result == Status.RUNNING) return result;
                if (result == Status.FAILED || usableCells(mc) == 0) return fail(mc, "分装未取到空通用流体单元");
                child = null;
                next(Phase.EQUIP);
            }
            case EQUIP -> {
                if (tick > 30) return fail(mc, "分装容器或背包没有同步");
                if (HeadlessContainerHelper.isServerContainerOpen(mc) || player.inventory.getItemStack() != null) return Status.RUNNING;
                if (ProductionInventory.freeSlots(mc) < 1) return fail(mc, "请给分装和收回储罐留一个空格");
                int index = -1;
                for (int i = 0; i < ProductionInventory.limit(inventory); i++) {
                    if (inventory[i] != null && tank.isItemEqual(inventory[i])
                            && ItemStack.areItemStackTagsEqual(tank, inventory[i])) { index = i; break; }
                }
                if (index < 0) return fail(mc, "待分装的储罐已变化");
                hotbar = index;
                if (index >= 9) {
                    // 由公共换槽入口保护玩家原有物品，快捷栏全满时由 TaskManager 暂停并等待空位。
                    if (!HeadlessContainerHelper.swapMainInventoryToHotbar(mc, index, 8)) {
                        return fail(mc, "无法安全切换储罐");
                    }
                    hotbar = player.inventory.currentItem;
                }
                player.inventory.currentItem = hotbar;
                mc.playerController.updateController();
                next(Phase.PLACE);
            }
            case PLACE -> {
                if (tick < 4) return Status.RUNNING;
                var held = player.getCurrentEquippedItem();
                if (held == null || !tank.isItemEqual(held) || !ItemStack.areItemStackTagsEqual(tank, held)
                        || player.inventory.getItemStack() != null) return fail(mc, "待放置的储罐发生了变化");
                quantity = Math.min(usableCells(mc), requestedCells);
                placementWorld = mc.theWorld;
                if (quantity <= 0) return fail(mc, "用于分装的单元已变化");
                pos = findSite(mc);
                if (pos == null) return fail(mc, "附近没有可触及且与其他机器隔开的临时分装空位");
                var hit = support(mc, pos);
                if (hit == null) return fail(mc, "临时分装位置已变化");
                beforeFilled = countFilled(mc);
                beforeTanks = countTanks(mc, initialAmount());
                NavigationEngine.get().input().faceInteraction(player, hit.rotation);
                HeadlessContainerHelper.markAutoNonGuiInteraction(250L);
                boolean ok = InputOverrideHandler.withInteractionLook(player, hit.rotation,
                        () -> InputOverrideHandler.rightClickBlockWithSneak(mc, held, pos.x, pos.y - 1,
                                pos.z, 1, hit.hit.hitVec, true));
                if (!ok) return fail(mc, "无法放置临时储罐");
                next(Phase.CONFIRM);
            }
            case CONFIRM -> {
                if (tick > 60) return fail(mc, "无法核实刚放置的储罐，已停止操作");
                if (tick < 8 || countTanks(mc, initialAmount()) != beforeTanks - 1) return Status.RUNNING;
                placed = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
                if (!sameTank(mc)) return Status.RUNNING;
                var current = standaloneTank
                        ? UnifiedStorageBridge.readStandaloneFluidTank(placed)
                        : UnifiedStorageBridge.readGtDigitalTank(placed);
                if (current != null && (!current.isFluidEqual(fluid) || current.amount != initialAmount())) {
                    return fail(mc, "临时储罐的液体与原容器不符");
                }
                if (standaloneTank) {
                    standaloneCooldown = 0;
                    next(Phase.DRAIN_STANDALONE);
                    return Status.RUNNING;
                }
                var tool = GtnhToolMatcher.selectBestToolFromInventory(player, mc.theWorld, pos, true);
                if (tool.slot < 0 || !tool.matchedExactToolAndLevel) return fail(mc, "没有匹配该储罐的安全拆卸工具");
                child = WalkAndOpenAction.storage(pos, "临时储罐分装", destination);
                next(Phase.OPEN);
            }
            case OPEN -> {
                if (!sameTank(mc)) return fail(mc, "临时储罐已变化");
                Status result = child.tick(mc);
                if (result == Status.FAILED) return fail(mc, child.getFailureReason());
                if (result == Status.DONE) {
                    child = null;
                    window = HeadlessContainerHelper.getOpenServerContainer(mc);
                    next(Phase.FILL);
                }
            }
            case FILL -> {
                if (!sameTank(mc) || window == null || window != HeadlessContainerHelper.getOpenServerContainer(mc)
                        || !GtStorageTank.matchesWindow(window, placed)) return fail(mc, "临时储罐窗口已变化");
                if (tick > 100 + 12 * quantity) return fail(mc, "分装未确认，请检查罐内单元");
                if (!clicks.isIdle() || !clicks.ensureCursorEmpty(mc, window)) {
                    clicks.tick(mc);
                    return Status.RUNNING;
                }
                if (tick < 6 || HeadlessContainerHelper.isAsyncSlotSyncPending(window, tick)) return Status.RUNNING;
                var slots = ContainerSlotAdapter.inspect(window, WorldStation.storage(pos, "临时储罐"), placed);
                if (slots.storageSlots.size() != 2) return Status.RUNNING;
                var in = slots.storageSlots.get(0);
                var out = slots.storageSlots.get(1);
                if (in.getSlotIndex() != GtStorageTank.INPUT || out.getSlotIndex() != GtStorageTank.OUTPUT)
                    return fail(mc, "临时储罐槽位不符");
                if (!inserted) {
                    if (in.getHasStack() || out.getHasStack()) return fail(mc, "临时储罐内已有其他物品");
                    if (meter != null && !confirmedTankAmount(meter.tankBefore())) return Status.RUNNING;
                    for (var source : slots.playerSlots) {
                        if (!source.getHasStack() || !isEmptyDecantCell(source.getStack())) continue;
                        quantity = Math.min(quantity, Math.min(usableCells(mc), source.getStack().stackSize));
                        if (quantity <= 0) return fail(mc, "没有可用于分装的空单元");
                        if (meter != null) {
                            beforeInput = MeteredPortion.count(inventory, meter.input());
                            beforeFilled = countFilled(mc);
                        }
                        clicks.enqueueMoveExact(window, source, in, quantity);
                        inserted = true;
                        return Status.RUNNING;
                    }
                    return fail(mc, "没有可用于分装的空单元");
                }
                if (out.getHasStack()) {
                    if (meter != null) {
                        if (!MeteredPortion.same(meter.output(), out.getStack()) || out.getStack().stackSize != 1)
                            return fail(mc, "定量分装回执与预期不符，请检查储罐输出槽");
                        if (!takingOutput) {
                            takingOutput = true;
                            clicks.enqueueShiftClick(window, out.slotNumber);
                        }
                        return Status.RUNNING;
                    }
                    var actual = FluidDisposeAction.filledUniversalCell(out.getStack());
                    if (actual == null || actual.amount != 1000 || !fluid.isFluidEqual(actual))
                        return fail(mc, "分装单元内的液体或装量不符");
                    clicks.enqueueShiftClick(window, out.slotNumber);
                    return Status.RUNNING;
                }
                if (in.getHasStack() || countFilled(mc) - beforeFilled != quantity) return Status.RUNNING;
                if (meter != null) {
                    if (!takingOutput || MeteredPortion.count(inventory, meter.input()) != beforeInput - 1)
                        return Status.RUNNING;
                    if (meter.finalTankAmount() > 0 && !confirmedTankAmount(meter.finalTankAmount())) return Status.RUNNING;
                    if (!meter.advance()) {
                        inserted = takingOutput = false;
                        next(meter.recoveringCell() ? Phase.RECOVER_CELL : Phase.FILL);
                        return Status.RUNNING;
                    }
                }
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                beforeTanks = countTanks(mc, returnedAmount());
                next(Phase.REMOVE);
            }
            case RECOVER_CELL -> { return recoverCell(mc); }
            case DRAIN_STANDALONE -> {
                if (!sameTank(mc)) return fail(mc, "临时储罐已变化");
                int gained = countFilled(mc) - beforeFilled;
                if (meter != null && gained > 1) return fail(mc, "容量烧瓶实收数量不符");
                if (gained >= quantity) {
                    quantity = gained;
                    beforeTanks = countTanks(mc, returnedAmount());
                    next(Phase.REMOVE);
                    return Status.RUNNING;
                }
                if (tick > 100 + 16 * quantity) return fail(mc, "储罐右键分装超时，请检查空单元与储罐");
                if (meter != null && inserted) return Status.RUNNING;
                if (standaloneCooldown > 0) {
                    standaloneCooldown--;
                    return Status.RUNNING;
                }
                var tankFs = UnifiedStorageBridge.readStandaloneFluidTank(placed);
                if (tankFs == null || tankFs.amount < (meter == null ? 1000 : meter.amount) || !fluid.isFluidEqual(tankFs)) {
                    if (gained > 0) {
                        beforeTanks = countTanks(mc, tankFs == null ? 0 : tankFs.amount);
                        quantity = gained;
                        next(Phase.REMOVE);
                        return Status.RUNNING;
                    }
                    return fail(mc, "临时储罐液量不足以分装");
                }
                int cellSlot = -1;
                for (int i = 0; i < ProductionInventory.limit(inventory); i++) {
                    ItemStack st = inventory[i];
                    if (isEmptyDecantCell(st)) {
                        cellSlot = i;
                        break;
                    }
                }
                if (cellSlot < 0 || usableCells(mc) <= 0) {
                    if (gained > 0) {
                        beforeTanks = countTanks(mc, fluid.amount - gained * 1000);
                        quantity = gained;
                        next(Phase.REMOVE);
                        return Status.RUNNING;
                    }
                    return fail(mc, "没有可用于分装的空单元");
                }
                if (cellSlot >= 9) {
                    if (!HeadlessContainerHelper.swapMainInventoryToHotbar(mc, cellSlot, 8)) {
                        return fail(mc, "无法将空单元切到快捷栏");
                    }
                    standaloneCooldown = 2;
                    return Status.RUNNING;
                }
                if (player.inventory.currentItem != cellSlot) {
                    player.inventory.currentItem = cellSlot;
                    mc.playerController.updateController();
                }
                InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, pos, false);
                if (aim == null) return fail(mc, "无法触及临时储罐进行抽液");
                NavigationEngine.get().input().faceInteraction(player, aim.rotation);
                ItemStack heldCell = inventory[cellSlot];
                HeadlessContainerHelper.markAutoNonGuiInteraction(400L);
                boolean sneak = meter != null || TankContainerFill.check(heldCell, tankFs, true) == TankContainerFill.SNEAK;
                inserted = true;
                InputOverrideHandler.withInteractionLook(player, aim.rotation,
                        () -> InputOverrideHandler.rightClickBlockWithSneak(mc, heldCell, pos.x, pos.y,
                                pos.z, aim.hit.sideHit, aim.hit.hitVec, sneak));
                standaloneCooldown = 4;
                return Status.RUNNING;
            }
            case REMOVE -> {
                if (HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    if (tick > 25) return fail(mc, "无法安全关闭临时储罐");
                    return Status.RUNNING;
                }
                if (child == null) {
                    if (!sameTank(mc) || ProductionInventory.freeSlots(mc) < 1)
                        return fail(mc, "储罐已变化或没有空间收回储罐");
                    var mine = new MineBlockAction(pos, true, true);
                    child = standaloneTank ? mine : mine.requireMatchedTool();
                }
                if (!mc.theWorld.isAirBlock(pos.x, pos.y, pos.z) && !sameTank(mc))
                    return fail(mc, "临时储罐被替换，已停止拆卸");
                Status result = child.tick(mc);
                if (result == Status.FAILED) return fail(mc, child.getFailureReason());
                if (result == Status.DONE) {
                    child = null;
                    next(Phase.PICKUP);
                }
            }
            case PICKUP -> {
                if (mc.theWorld.isAirBlock(pos.x, pos.y, pos.z)
                        && countTanks(mc, returnedAmount()) == beforeTanks + 1) {
                    StationRegistry.get().forgetTemporaryTank(mc.theWorld, pos);
                    player.inventory.currentItem = previousSlot;
                    mc.playerController.updateController();
                    return Status.DONE;
                }
                if (tick > 60) return fail(mc, "未确认已收回原储罐和剩余液体，请检查掉落物");
            }
        }
        return Status.RUNNING;
    }

    @Override public String getStatusText() {
        if (meter != null) return "定量分装 " + fluid.getFluid().getName() + " " + meter.amount + " L"
                + (pos == null ? "" : " @" + pos);
        return "分装 " + fluid.getFluid().getName() + " × " + (quantity > 0 ? quantity : requestedCells)
                + (pos == null ? " 单元" : " 单元 @" + pos);
    }

    @Override public String getFailureReason() { return failure; }

    @Override public void cancel(Minecraft mc) {
        if (child != null) child.cancel(mc);
        clicks.clear();
        if (pos != null && mc != null && mc.thePlayer != null) {
            mc.thePlayer.addChatMessage(new ChatComponentText("[RTS] 分装中断，请检查临时储罐或掉落物 @" + pos));
        }
    }
}
