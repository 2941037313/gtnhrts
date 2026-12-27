package com.gtnhrts.dev;

import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import gregtech.api.enums.ItemList;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEBasicMachine;
import gregtech.api.util.GTOreDictUnificator;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.IFluidContainerItem;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 实机核对组装机出料与定量单元余液。只在新建的开发存档内运行。 */
final class AssemblerRemainderCheck {
    private static final int SENT = 2016, COST = 144, MISSING = 52;
    private String fluid;
    private ItemKey target, previousHull;
    private int previousPolymer, supplyReadyAt;
    private volatile String setup;
    private boolean started;
    private final boolean autoOutput, disabled, below, blocked, fixedCell, polyethylene;
    private volatile boolean openedBox, sampledBox, sawNewCable;
    private int cellVolume, initialCells;
    private boolean requestedReceipt, secondOrder;
    private volatile Receipt measured;
    private record Receipt(int products, int stored, int input, int held, boolean emptyCursor,
                           boolean previousOrderIntact) {}

    private final boolean distant;
    private BlockPos3 west, east;
    private boolean visitedWest, visitedEast;
    private int idle;

    AssemblerRemainderCheck(String scenario) {
        disabled = "ui_assembler_disabled_e2e".equalsIgnoreCase(scenario)
                || "ui_assembler_disabled_blocked_e2e".equalsIgnoreCase(scenario);
        blocked = "ui_assembler_blocked_e2e".equalsIgnoreCase(scenario)
                || "ui_assembler_disabled_blocked_e2e".equalsIgnoreCase(scenario);
        below = blocked || "ui_assembler_below_e2e".equalsIgnoreCase(scenario);
        autoOutput = !disabled && (below || "ui_assembler_chest_e2e".equalsIgnoreCase(scenario));
        polyethylene = "ui_assembler_polyethylene_e2e".equalsIgnoreCase(scenario);
        fixedCell = polyethylene || "ui_assembler_residual_e2e".equalsIgnoreCase(scenario);
        fluid = polyethylene ? "molten.plastic" : "molten.rubber";
        distant = "ui_work_range_e2e".equalsIgnoreCase(scenario);
    }

    boolean tick(Minecraft mc, int tick, Consumer<Runnable> server, BiConsumer<Boolean, String> check) {
        var tasks = TaskManager.get();
        if (tick == 1) {
            var origin = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            east = origin.offset(distant ? 40 : 2, below ? 1 : 0, 0);
            west = origin.offset(-40, 0, 0);
            if (distant) StorageAccessConfig.get().setWorkRadius(56);
            server.accept(() -> place(east));
        }
        if (fixedCell && tick % 20 == 0) {
            server.accept(() -> {
                if (DimensionManager.getWorld(0).getTileEntity(east.x, east.y, east.z) instanceof IGregTechTileEntity tile)
                    tile.increaseStoredEnergyUnits(tile.getEUCapacity(), true);
            });
        }
        if (tick < 60 || tick < supplyReadyAt) return false;
        if (started && (autoOutput || disabled)) server.accept(() -> {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayerMP) world.playerEntities.get(0);
            var box = world.getTileEntity(east.x, east.y - (below ? 1 : 0), east.z + (below ? 0 : 1));
            var window = player.openContainer;
            if (!(box instanceof net.minecraft.inventory.IInventory inventory) || window == player.inventoryContainer
                    || window.inventorySlots.isEmpty() || window.getSlot(0).inventory != inventory) return;
            openedBox = true;
            int old = below || disabled ? 2 : 0;
            int count = products(inventory, target);
            if (sampledBox && count == old + 1) sawNewCable = true;
            if (count == old) sampledBox = true;
        });
        if (!started) {
            if (!"ready".equals(setup)) {
                check.accept(false, "Set up the assembler and fluid supply: " + setup);
                return true;
            }
            var index = InGameRecipeSource.get();
            if (!index.isIndexed() && tick < 600) return false;
            StationRegistry.get().scanAroundPlayer();
            // 开发版 GT 的低压电池外壳使用锡线缆、电池合金板和熔融聚乙烯，一批产出一个。
            ItemStack output = polyethylene && previousHull == null ? ItemList.Battery_Hull_LV.get(1)
                    : GTOreDictUnificator.get(OrePrefixes.cableGt01, Materials.Copper, 1);
            target = ItemKeyAdapter.fromStack(output);
            var recipe = index.enabledProductionRecipes(target).stream()
                    .filter(r -> r.machineId.equals("gt.recipe.assembler") && r.primaryOutputCount == 1
                            && r.inputs.stream().anyMatch(i -> i.count == COST
                                    && i.alternatives.stream().anyMatch(k -> k.isFluid() && fluid.equals(k.getFluidName()))))
                    .findFirst().orElse(null);
            int expected = fixedCell && previousHull == null ? (initialCells - (secondOrder ? 1 : 0)) * cellVolume : SENT;
            int held = heldFluid(mc.thePlayer);
            String detail = "";
            if (polyethylene && !secondOrder && ItemList.Circuit_Data.hasBeenSet()) {
                var workstation = ItemKeyAdapter.fromStack(ItemList.Circuit_Data.get(1));
                long direct = index.enabledProductionRecipes(workstation).stream()
                        .filter(step -> step.inputs.stream().anyMatch(i -> i.alternatives.stream()
                                .anyMatch(k -> k.isFluid() && fluid.equals(k.getFluidName())))).count();
                detail = ", missing=" + MISSING + " L, Workstation recipes directly using this fluid=" + direct;
            }
            check.accept(recipe != null && held == expected,
                    output.getDisplayName() + " using " + COST + " L " + fluid + ", expected inventory="
                            + expected + " L, indexed=" + (recipe != null) + ", actual=" + held + detail);
            if (recipe == null || held != expected) return true;
            int quantity = fixedCell && !secondOrder ? 4 : 1;
            int i = ProductionQueue.get().addWithPinnedRecipe(target, output, quantity, PinnedRecipeSpec.encodeIndexedChoice(recipe));
            started = tasks.startQueueEntry(i);
            check.accept(started, "Start " + quantity + " assembler batches using the exact " + fluid + " recipe");
            return !started;
        }
        if (tasks.terminalBusy() && tick < 1600) {
            if (distant) {
                var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                var rules = StorageAccessConfig.get();
                if (!visitedWest && feet.x < west.x + 10) {
                    visitedWest = true;
                    check.accept(rules.inMachineRange(east, feet), "Eastern assembler remains available from western wiremill");
                }
                if (!visitedEast && feet.x > east.x - 10) {
                    visitedEast = true;
                    check.accept(rules.inMachineRange(west, feet) && rules.isStorageReadable(west.offset(0, 0, 2), feet),
                            "Wiremill and storage remain accessible from the assembler 80 blocks away");
                }
            }
            return false;
        }
        if (++idle < 3) return false;
        if (distant) {
            var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            check.accept(visitedWest && visitedEast && !StorageAccessConfig.get().inMachineRange(west, feet),
                    "Visited both machines and resumed following the player when the order finished");
        }
        int products = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer).getOrDefault(target, 0);
        if (fixedCell || autoOutput || disabled) {
            if (!requestedReceipt) {
                requestedReceipt = true;
                server.accept(this::measure);
                return false;
            }
            var receipt = measured;
            if (receipt == null) return false;
            if (blocked && !disabled) {
                String notice = tasks.getLastNotice();
                check.accept(!openedBox && !tasks.terminalBusy() && products == 0 && receipt.products == 0 && receipt.stored == 2
                                && receipt.emptyCursor && receipt.input == 0 && heldFluid(mc.thePlayer) == SENT
                                && (notice.contains("箱盖") || notice.toLowerCase(java.util.Locale.ROOT).contains("lid")),
                        "A blocked vanilla chest stops before loading, both existing wires intact. " + notice);
                return true;
            }
            int want = fixedCell && previousHull == null ? secondOrder ? 5 : 4 : 1;
            boolean delivered = !tasks.terminalBusy() && products == want && receipt.products == want
                    && receipt.emptyCursor && mc.thePlayer.inventory.getItemStack() == null;
            check.accept(delivered, "Delivered " + want + " " + target.displayName + ", client=" + products + ", server=" + receipt
                    + ", " + tasks.getLastNotice());
            if (previousHull != null) {
                check.accept(receipt.previousOrderIntact && intact(mc.thePlayer) && receipt.input == 0
                                && receipt.held == SENT - COST && heldFluid(mc.thePlayer) == receipt.held,
                        "Same assembler switched to rubber, both sides retain 5 hulls and " + previousPolymer
                                + " L polymer, spent exactly " + COST + " L rubber. " + receipt);
                return true;
            }
            if (fixedCell) {
                // 4 x 144 L, with 524 L already in the machine, leaves a shortfall of exactly 52 L.
                int used = secondOrder && cellVolume - MISSING < COST ? 2 : 1;
                int left = used * cellVolume - MISSING - (secondOrder ? COST : 0);
                int held = heldFluid(mc.thePlayer);
                boolean conserved = receipt.input == left && held == (initialCells - used) * cellVolume && receipt.held == held;
                check.accept(conserved, "Fixed cell, actual " + receipt.input + " L retained, expected " + left
                        + " L, remaining in inventory " + held + " L");
                if (!delivered || !conserved || secondOrder && !polyethylene) return true;
                if (secondOrder) {
                    // 不碰原机器、不清背包。给玩家补一只空罐和新单材料，要求先取回聚乙烯再装橡胶。
                    previousHull = target;
                    previousPolymer = held + left;
                    fluid = "molten.rubber";
                    setup = null;
                    supplyReadyAt = tick + 15;
                    server.accept(() -> supplyRubber((EntityPlayerMP) DimensionManager.getWorld(0).playerEntities.get(0)));
                }
                started = requestedReceipt = false;
                measured = null;
                secondOrder = true;
                idle = 0;
                return false;
            }
            check.accept(receipt.stored == (below || disabled ? 2 : 0), "Output chest retains its original cable stock");
            if (disabled) check.accept(!openedBox,
                    "Item export disabled, collected from the assembler without opening its " + (below ? "covered" : "side") + " chest");
            else check.accept(sampledBox && sawNewCable, "Server saw original stock then one new cable in the open output container");
        } else {
            check.accept(!tasks.terminalBusy() && products == 1, "Delivered one cable. " + tasks.getLastNotice());
        }
        int remaining = heldFluid(mc.thePlayer);
        check.accept(remaining == SENT - COST && mc.thePlayer.inventory.getItemStack() == null,
                "Recovered 1,872 L in the tank with an empty cursor. Actual " + remaining + " L");
        return true;
    }

    private int heldFluid(EntityPlayer player) {
        return heldFluid(player, fluid);
    }

    private static int heldFluid(EntityPlayer player, String fluid) {
        int amount = 0;
        for (ItemStack stack : player.inventory.mainInventory) {
            if (stack == null) continue;
            var held = ItemKeyAdapter.getContainedFluid(stack);
            if (held != null && held.getFluid() == FluidRegistry.getFluid(fluid)) amount += held.amount * stack.stackSize;
        }
        return amount;
    }

    private boolean intact(EntityPlayer player) {
        return previousHull == null || products(player.inventory, previousHull) == 5
                && heldFluid(player, "molten.plastic") == previousPolymer;
    }

    private static int products(net.minecraft.inventory.IInventory inventory, ItemKey target) {
        int count = 0;
        for (int i = 0; i < inventory.getSizeInventory(); i++) {
            var slot = inventory.getStackInSlot(i);
            if (slot != null && ItemKeyAdapter.stackMatches(slot, target)) count += slot.stackSize;
        }
        return count;
    }

    private void measure() {
        var world = DimensionManager.getWorld(0);
        var player = (EntityPlayerMP) world.playerEntities.get(0);
        var tile = (IGregTechTileEntity) world.getTileEntity(east.x, east.y, east.z);
        var input = ((MTEBasicMachine) tile.getMetaTileEntity()).getFillableStack();
        var box = world.getTileEntity(east.x, east.y - (below ? 1 : 0), east.z + (below ? 0 : 1));
        measured = new Receipt(products(player.inventory, target), box instanceof net.minecraft.inventory.IInventory inv ? products(inv, target) : -1,
                input == null ? 0 : input.getFluid() == FluidRegistry.getFluid(fluid) ? input.amount : -1,
                heldFluid(player), player.inventory.getItemStack() == null, intact(player));
    }

    private void place(BlockPos3 pos) {
        var world = DimensionManager.getWorld(0);
        var player = (EntityPlayerMP) world.playerEntities.get(0);
        if (!GtE2EScenario.placeGtMachine(world, player, pos, ItemList.Machine_LV_Assembler.get(1))) {
            setup = "Cannot place machine";
            return;
        }
        if (distant) {
            if (!GtE2EScenario.placeGtMachine(world, player, west, ItemList.Machine_LV_Wiremill.get(1))) {
                setup = "Cannot place wiremill";
                return;
            }
            world.setBlock(west.x, west.y, west.z + 2, Blocks.chest);
        }
        if (autoOutput || disabled) {
            var tile = (IGregTechTileEntity) world.getTileEntity(pos.x, pos.y, pos.z);
            var machine = (MTEBasicMachine) tile.getMetaTileEntity();
            machine.setMainFacing(ForgeDirection.NORTH);
            tile.setFrontFacing(below ? ForgeDirection.DOWN : ForgeDirection.SOUTH);
            machine.mItemTransfer = autoOutput;
            var output = pos.offset(0, below ? -1 : 0, below ? 0 : 1);
            world.setBlock(output.x, output.y, output.z, below && !blocked ? Blocks.dropper : Blocks.chest);
            if (below || disabled) {
                var box = (net.minecraft.inventory.IInventory) world.getTileEntity(output.x, output.y, output.z);
                box.setInventorySlotContents(0, GTOreDictUnificator.get(OrePrefixes.cableGt01, Materials.Copper, 2));
                box.markDirty();
            }
            world.markBlockForUpdate(pos.x, pos.y, pos.z);
        }
        if (fixedCell) {
            var tile = (IGregTechTileEntity) world.getTileEntity(pos.x, pos.y, pos.z);
            var machine = (MTEBasicMachine) tile.getMetaTileEntity();
            machine.setFillableStack(FluidRegistry.getFluidStack(fluid, 4 * COST - MISSING));
            var initial = machine.getFillableStack();
            if (initial == null || initial.amount != 4 * COST - MISSING
                    || polyethylene && initial.getFluid() != Materials.Polyethylene.getMolten(1).getFluid()) {
                setup = "Unexpected initial " + fluid + " level " + initial;
                return;
            }
            world.markBlockForUpdate(pos.x, pos.y, pos.z);
            var cell = FluidContainerRegistry.fillFluidContainer(FluidRegistry.getFluidStack(fluid, 1000),
                    ItemList.Cell_Empty.get(1));
            if (cell == null) {
                setup = "No fixed " + fluid + " cell";
                return;
            }
            var contents = ItemKeyAdapter.getContainedFluid(cell);
            if (contents == null || contents.amount < MISSING || contents.getFluid() != initial.getFluid()) {
                setup = "No usable fixed " + fluid + " cell, " + cell;
                return;
            }
            cellVolume = contents.amount;
            initialCells = Math.max(2, (4 * COST + cellVolume - 1) / cellVolume);
            cell.stackSize = initialCells;
            player.inventory.setInventorySlotContents(10, cell);
            if (polyethylene) {
                player.inventory.setInventorySlotContents(11, GTOreDictUnificator.get(OrePrefixes.cableGt01, Materials.Tin, 5));
                player.inventory.setInventorySlotContents(12, GTOreDictUnificator.get(OrePrefixes.plate, Materials.BatteryAlloy, 5));
            } else {
                player.inventory.setInventorySlotContents(11, GTOreDictUnificator.get(OrePrefixes.wireGt01, Materials.Copper, 5));
            }
            player.inventoryContainer.detectAndSendChanges();
            setup = "ready";
            return;
        }
        supplyRubber(player);
    }

    private void supplyRubber(EntityPlayerMP player) {
        for (var item : ItemList.values()) {
            if (!item.name().startsWith("Large_Fluid_Cell_") || !item.hasBeenSet()) continue;
            var tank = item.get(1);
            if (!(tank.getItem() instanceof IFluidContainerItem carrier) || carrier.getCapacity(tank) != 32000) continue;
            if (carrier.fill(tank, FluidRegistry.getFluidStack(fluid, SENT), true) != SENT) continue;
            var wire = GTOreDictUnificator.get(distant ? OrePrefixes.ingot : OrePrefixes.wireGt01, Materials.Copper, 1);
            if (previousHull != null) {
                if (!player.inventory.addItemStackToInventory(item.get(1))
                        || !player.inventory.addItemStackToInventory(tank)
                        || !player.inventory.addItemStackToInventory(wire)) {
                    setup = "Not enough room to test a different fluid";
                    return;
                }
            } else {
                player.inventory.setInventorySlotContents(10, tank);
                player.inventory.setInventorySlotContents(11, wire);
            }
            player.inventoryContainer.detectAndSendChanges();
            setup = "ready";
            return;
        }
        setup = "No compatible 32,000 L container";
    }
}
