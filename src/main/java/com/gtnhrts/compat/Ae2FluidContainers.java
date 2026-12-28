package com.gtnhrts.compat;

import appeng.api.storage.data.IAEFluidStack;
import appeng.container.implementations.ContainerMEMonitorable;
import appeng.core.sync.network.NetworkHandler;
import appeng.core.sync.packets.PacketMonitorableAction;
import appeng.helpers.MonitorableAction;
import appeng.util.item.AEFluidStack;
import appeng.util.item.AEFluidStackType;
import com.gtnhrts.compat.UnifiedStorageBridge.FluidExchange;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Snapshot;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

/** AE2 GTNH 的终端单容器交互。所有库存变更和权限检查均由原生终端完成。 */
final class Ae2FluidContainers {
    private Ae2FluidContainers() {}

    static FluidExchange preview(ItemStack source, FluidStack request) {
        var type = AEFluidStackType.FLUID_STACK_TYPE;
        ItemStack input = source.copy();
        input.stackSize = 1;
        if (!type.isContainerItemForType(input.copy()) || !ItemKeyAdapter.canSupplyMachineFluid(input.copy())
                || Ae2Repository.Rows.displayOnly(input)) return null;
        boolean deposit = request == null;
        FluidStack contained = ItemKeyAdapter.getContainedFluid(input.copy());
        FluidStack fluid = deposit ? contained : request;
        if (fluid == null || fluid.getFluid() == null || fluid.amount <= 0 || fluid.tag != null
                || !deposit && contained != null && (!contained.isFluidEqual(request)
                || !ItemKeyAdapter.isBulkFluidCarrier(input))) return null;
        // The ME target is the net addition, independent of the volume already in the carrier.
        if (!deposit && contained != null) {
            int room = ItemKeyAdapter.getContainerCapacity(input) - contained.amount;
            if (room <= 0) return null;
            fluid = request.copy();
            fluid.amount = Math.min(room, request.amount);
        }
        IAEFluidStack stack = deposit ? type.getStackFromContainerItem(input.copy()) : AEFluidStack.create(fluid.copy());
        if (stack == null || stack.getStackSize() != fluid.amount || !fluid.isFluidEqual(stack.getFluidStack())) return null;
        var result = deposit ? type.drainStackFromContainer(input.copy(), stack) : type.fillContainer(input.copy(), stack);
        return FluidExchange.verified(input, result.left(), fluid, result.rightLong(), deposit);
    }

    static boolean send(Minecraft mc, Container open, Ae2Snapshot prior, FluidExchange exchange)
            throws IllegalAccessException {
        ItemStack cursor = mc.thePlayer.inventory.getItemStack();
        if (!(open instanceof ContainerMEMonitorable terminal) || !prior.available() || !prior.fluidChannel()
                || !ClickPrediction.sameKind(cursor, exchange.input()) || cursor.stackSize != 1
                || !Ae2Repository.fluidsEnabled(mc, open) || !terminal.isPowered()) return false;
        IAEFluidStack target = null;
        if (!exchange.deposit()) {
            target = Ae2Repository.selectFluid(mc, open, prior, exchange.fluid(), exchange.amount());
            if (target == null) return false;
        }
        // setTargetStack 的同类判断忽略数量。同一流体连续取不同装量时强制刷新上限。
        if (target != null && target.equals(terminal.getTargetStack())
                && terminal.getTargetStack().getStackSize() != target.getStackSize()) terminal.setTargetStack(null);
        terminal.setTargetStack(target);
        if (target != null && (!target.equals(terminal.getTargetStack())
                || terminal.getTargetStack().getStackSize() != exchange.amount())) return false;
        var action = exchange.deposit() ? MonitorableAction.DRAIN_SINGLE_CONTAINER : MonitorableAction.FILL_SINGLE_CONTAINER;
        NetworkHandler.instance.sendToServer(new PacketMonitorableAction(action, -1));
        return true;
    }
}
