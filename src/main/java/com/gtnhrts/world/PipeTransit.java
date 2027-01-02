package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.FluidStack;

/** 只读已加载管段的客户端渲染数据。在途物品没有订单归属，不能作为收货凭证。 */
public final class PipeTransit {
    private static final String LP_TILE = "logisticspipes.pipes.basic.LogisticsTileGenericPipe";

    static boolean isPipe(TileEntity tile) {
        return tile != null && LP_TILE.equals(tile.getClass().getName());
    }

    // 不把整个 LP 仓网当成自动出料箱。遇到分叉只跟踪可见包裹，不猜路由表。
    static Integer through(TileEntity tile, ForgeDirection travel, boolean fluid) {
        try {
            var pipe = Reader.pipe(tile);
            if (pipe == null || fluid && !Reader.liquid(pipe)) return null;
            return singleExit(Reader.connections(tile), travel);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            return null;
        }
    }

    static Integer singleExit(int mask, ForgeDirection travel) {
        var exits = GtMachineInspector.connectedExits(mask, travel);
        return exits != null && Integer.bitCount(exits) == 1 ? exits : null;
    }

    private record Cargo(int id, ForgeDirection exit, int amount) {}

    // 只在实际遇到 LP 方块时加载可选依赖。避免链接方块类实现的 OC、BC 等可选接口。
    private static final class Reader {
        static Object pipe(TileEntity tile) throws ReflectiveOperationException {
            var raw = tile.getClass().getField("pipe").get(tile);
            return raw == null ? null : raw.getClass().getField("transport").get(raw);
        }

        static boolean liquid(Object transport) {
            return transport instanceof logisticspipes.transport.PipeFluidTransportLogistics;
        }

        static int connections(TileEntity tile) throws ReflectiveOperationException {
            var connected = tile.getClass().getMethod("isPipeConnected", ForgeDirection.class);
            int mask = 0;
            for (var d : ForgeDirection.VALID_DIRECTIONS) if ((boolean) connected.invoke(tile, d)) mask |= d.flag;
            return mask;
        }

        static Cargo read(TileEntity tile, ItemKey key, ForgeDirection travel, int following)
                throws ReflectiveOperationException {
            if (!(pipe(tile) instanceof logisticspipes.transport.PipeTransportLogistics transport)) return null;
            for (var item : transport.items) {
                if (item.input != travel || following >= 0 && item.getId() != following
                        || item.output == travel.getOpposite() || item.getItemIdentifierStack() == null) continue;
                var stack = item.getItemIdentifierStack().makeNormalStack();
                if (stack == null || stack.stackSize <= 0) continue;
                if (!key.isFluid() && ItemKeyAdapter.stackMatches(stack, key))
                    return new Cargo(item.getId(), item.output, stack.stackSize);
                if (key.isFluid() && stack.hasTagCompound()
                        && stack.getItem().getClass().getName().equals("logisticspipes.items.LogisticsFluidContainer")) {
                    var fluid = FluidStack.loadFluidStackFromNBT(stack.getTagCompound());
                    if (matches(fluid, key)) return new Cargo(item.getId(), item.output, fluid.amount);
                }
            }
            if (following < 0 && key.isFluid()
                    && transport instanceof logisticspipes.transport.PipeFluidTransportLogistics pipe
                    && pipe.renderCache != null) {
                // 渲染液面可能静止，不能把中心和侧面相加，也不能由其推断流向。
                for (var fluid : pipe.renderCache) if (matches(fluid, key)) return new Cargo(-1, null, fluid.amount);
            }
            return null;
        }

        private static boolean matches(FluidStack fluid, ItemKey key) {
            return fluid != null && fluid.amount > 0 && fluid.getFluid() != null
                    && key.getFluidName().equalsIgnoreCase(fluid.getFluid().getName());
        }
    }

    private int credited = -1;
    private long deadline = -1;
    private long nextRead = -1;
    private int tracking = -1;
    private BlockPos3 next;
    private ForgeDirection travel;
    private String last = "";

    public String detail() { return last; }

    // 同一段实收进度只有一个宽限期。静止的渲染缓存、循环管和其他订单都不能反复延期。
    boolean waiting(int received, long tick, boolean seen) {
        if (received != credited) {
            credited = received;
            deadline = -1;
            last = "";
            tracking = -1;
            next = null;
        }
        if (seen && deadline < 0) deadline = tick + 80;
        return tick < deadline;
    }

    public boolean observe(World world, Iterable<BlockPos3> sources, ItemKey product, int received) {
        long tick = world.getTotalWorldTime();
        boolean pending = waiting(received, tick, false);
        if (tick < nextRead || deadline >= 0 && !pending) return pending;
        nextRead = tick + 4;
        try {
            if (next != null && follow(world, next, travel, product, tracking)) return true;
            for (var source : sources) {
                for (var side : ForgeDirection.VALID_DIRECTIONS) {
                    var start = source.offset(side.offsetX, side.offsetY, side.offsetZ);
                    if (follow(world, start, side, product, -1)) return waiting(received, tick, true);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            // LP 可选，缺少渲染数据时仍按机器和实物判断。
        }
        return pending;
    }

    private boolean follow(World world, BlockPos3 pos, ForgeDirection side, ItemKey product, int id)
            throws ReflectiveOperationException {
        if (!world.blockExists(pos.x, pos.y, pos.z)) return false;
        var tile = world.getTileEntity(pos.x, pos.y, pos.z);
        if (!isPipe(tile) || tile.isInvalid()) return false;
        var cargo = Reader.read(tile, product, side, id);
        if (cargo == null || (Reader.connections(tile) & side.getOpposite().flag) == 0) return false;
        var exit = cargo.exit;
        next = exit == null || exit == ForgeDirection.UNKNOWN ? null : pos.offset(exit.offsetX, exit.offsetY, exit.offsetZ);
        travel = exit;
        tracking = cargo.id;
        String reading = "LP " + product.displayName + " ×" + cargo.amount + (product.isFluid() ? " L" : "")
                + " @" + pos + (next == null ? " 方向未知" : " → " + next) + (tracking < 0 ? " 液面" : " id=" + tracking);
        if (!reading.equals(last)) com.gtnhrts.FailureLog.event(reading);
        last = reading;
        return true;
    }
}
