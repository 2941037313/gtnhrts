package com.gtnhrts.building.projection;

import com.cleanroommc.modularui.factory.PosGuiData;
import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.value.sync.BooleanSyncValue;
import com.cleanroommc.modularui.value.sync.IntSyncValue;
import com.cleanroommc.modularui.value.sync.PanelSyncManager;
import com.cleanroommc.modularui.value.sync.SyncHandler;
import com.cleanroommc.modularui.value.sync.ValueSyncHandler;
import com.gtnhrts.interaction.window.NativeGuiOpenAttempt;
import com.gtnhrts.interaction.click.GtCircuitHelper;
import com.gtnhrts.world.BlockPos3;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.BaseMetaPipeEntity;
import gregtech.api.metatileentity.implementations.MTEBasicMachine;
import gregtech.api.metatileentity.implementations.MTEFluidPipe;
import gregtech.api.metatileentity.implementations.MTEHatchInputBus;
import net.minecraft.inventory.Container;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.HashSet;
import java.util.Set;

/** 只保存 GT 同步给玩家的配置。库存、加工进度、流体和所有者均不属于蓝图。 */
public final class BlueprintMachineConfig {
    private BlueprintMachineConfig() {}

    /**
     * 开窗时控件里可能还是客户端旧值。GT 初次同步会逐项发送，即使电路为空也会发索引 -1。
     * 在 GuiOpenEvent 里挂一次性监听，收到本次窗口的首包后恢复 GT 原有监听器。
     */
    public static final class InitialSync {
        public final NativeGuiOpenAttempt<Container> attempt = new NativeGuiOpenAttempt<>(this::observe);
        private final Set<ValueSyncHandler<?, ?>> pending = new HashSet<>();
        private final BlockPos3 pos;

        private final String[] controls;
        private boolean remote;
        private ValueSyncHandler<?, ?> power;
        private final java.util.Map<String, ValueSyncHandler<?, ?>> handlers = new java.util.LinkedHashMap<>();

        /** 只认本次正式窗口实际回调过的控件。0、false 和空列表均是有效回包。 */
        public Object received(Container window, String name) {
            var value = handlers.get(name);
            if (value == null || !attempt.accepted(window) || pending.contains(value)
                    || !(window instanceof ModularContainer gui)) return null;
            var panel = gui.getSyncManager().getMainPSM();
            return panel != null && panel.findSyncHandlerNullable(name) == value ? value.getValue() : null;
        }

        public boolean recognizes(Container window, String key) {
            return attempt.accepted(window) && handlers.containsKey(key);
        }

        public String diagnostic(Container window) {
            if (!attempt.accepted(window)) return "foreign window";
            return "controls=" + handlers.keySet() + " pending=" + handlers.entrySet().stream()
                    .filter(e -> pending.contains(e.getValue())).map(java.util.Map.Entry::getKey).toList();
        }

        public InitialSync(BlockPos3 pos, String... controls) {
            this.pos = pos;
            this.controls = controls;
        }

        public static InitialSync remote(BlockPos3 pos, String... controls) {
            var sync = new InitialSync(pos, controls);
            sync.remote = true;
            return sync;
        }

        public InitialSync remoteCopy() {
            return remote(pos, controls);
        }

        public boolean powerSynced(Container window) {
            return attempt.accepted(window) && power != null && !pending.contains(power)
                    && window instanceof ModularContainer gui
                    && gui.getSyncManager().getMainPSM().findSyncHandlerNullable("powerSwitch") == power;
        }

        private boolean observe(String name, Container container) {
            handlers.clear();
            pending.clear();
            power = null;
            if (!(container instanceof ModularContainer)) return controls.length > 0 && "powerSwitch".equals(controls[0]);
            ModularContainer gui = (ModularContainer) container;
            if (remote) {
                if (!(gui.getGuiData() instanceof gregtech.api.modularui2.ProxiedMteGui.ProxiedMteGuiData data)
                        || data.getX() != pos.x || data.getY() != pos.y || data.getZ() != pos.z) return false;
            } else if (!(gui.getGuiData() instanceof PosGuiData data)
                    || data.getX() != pos.x || data.getY() != pos.y || data.getZ() != pos.z) return false;
            PanelSyncManager panel = gui.getSyncManager().getMainPSM();
            if (panel == null) return false;
            for (String key : controls.length > 0 ? controls : new String[]{"ghostCircuitIndex", "fluidAutoOutput",
                    "itemAutoOutput", "powerSwitch", "mufflerSyncer"}) {
                SyncHandler<?> control = panel.findSyncHandlerNullable(key);
                if (!(control instanceof ValueSyncHandler)) continue;
                ValueSyncHandler<?, ?> value = (ValueSyncHandler<?, ?>) control;
                handlers.put(key, value);
                if ("powerSwitch".equals(key)) power = value;
                Runnable previous = value.getChangeListener();
                pending.add(value);
                value.setChangeListener(() -> {
                    value.setChangeListener(previous);
                    if (previous != null) previous.run();
                    pending.remove(value);
                });
            }
            return true;
        }

        public boolean ready() { return pending.isEmpty(); }
    }

    public static boolean needsGui(TileEntity te) {
        if (!(te instanceof IGregTechTileEntity)) return false;
        IMetaTileEntity machine = ((IGregTechTileEntity) te).getMetaTileEntity();
        return machine instanceof MTEBasicMachine
                || (machine instanceof MTEHatchInputBus && ((MTEHatchInputBus) machine).allowSelectCircuit());
    }

    // 客户端的机器方块只同步朝向，电路和开关须等打开界面后再读取。
    public static void capture(TileEntity te, NBTTagCompound out) {
        if (te instanceof BaseMetaPipeEntity) {
            // 只取六面的连接位，不把外观标志当成方向。
            int mask = ((BaseMetaPipeEntity) te).mConnections & 63;
            if (mask != 0) {
                out.setInteger("mConnections", mask);
                IMetaTileEntity pipe = ((BaseMetaPipeEntity) te).getMetaTileEntity();
                if (pipe instanceof MTEFluidPipe) {
                    out.setInteger("mDisableInput", ((MTEFluidPipe) pipe).mDisableInput & mask);
                }
                out.setBoolean("rtsConfig", true);
            }
        } else if (needsGui(te)) {
            captureFacing((IGregTechTileEntity) te, out);
        }
    }

    private static void captureFacing(IGregTechTileEntity gt, NBTTagCompound out) {
        ForgeDirection facing = gt.getFrontFacing();
        if (facing == null || facing == ForgeDirection.UNKNOWN) {
            throw new IllegalStateException("机器朝向尚未同步");
        }
        if (gt.getMetaTileEntity() instanceof MTEBasicMachine) {
            ForgeDirection main = ((MTEBasicMachine) gt.getMetaTileEntity()).mMainFacing;
            if (main == null || main.ordinal() < 2 || main == ForgeDirection.UNKNOWN || main == facing) {
                throw new IllegalStateException("机器正面和输出面尚未同步");
            }
            out.setInteger("mMainFacing", main.ordinal());
        }
        out.setInteger("mFacing", facing.ordinal());
    }

    public static void captureGui(TileEntity te, Container open, NBTTagCompound out) {
        Controls controls = new Controls(te, open);
        IGregTechTileEntity gt = (IGregTechTileEntity) te;
        if (out.hasKey("mID", 99) && out.getInteger("mID") != gt.getMetaTileID()) {
            throw new IllegalStateException("采集时机器型号已变化");
        }
        captureFacing(gt, out);
        out.setInteger("rtsCircuit", Math.max(0, controls.circuit));
        if (controls.bus) {
            out.setBoolean("rtsCircuitOnly", true);
        } else {
            out.setBoolean("mFluidTransfer", controls.fluid != null && controls.fluid.getBoolValue());
            out.setBoolean("mItemTransfer", controls.item != null && controls.item.getBoolValue());
            if (controls.power != null) out.setBoolean("rtsWorking", controls.power.getBoolValue());
            if (controls.muffler != null) out.setBoolean("rtsMuffled", controls.muffler.getBoolValue());
        }
        out.setBoolean("rtsConfig", true);
    }

    /** 返回 true 表示发出了修改请求，需要重新开窗确认。回读时不重复写入。 */
    public static boolean applyGui(TileEntity te, Container open, BlueprintSetup setup, boolean verifyOnly) {
        Controls controls = new Controls(te, open);
        if (controls.bus != (setup.outputFacing == ForgeDirection.UNKNOWN)) {
            throw new IllegalStateException("蓝图与机器类型不符");
        }
        if (!controls.hasCircuit && setup.circuit > 0) {
            throw new IllegalStateException("机器不支持编程电路");
        }
        boolean circuit = controls.circuit != setup.circuit;
        boolean fluid = needsChange(controls.fluid, setup.fluids, false, "流体自动输出");
        boolean item = needsChange(controls.item, setup.items, false, "物品自动输出");
        boolean power = needsChange(controls.power, setup.working, true, "工作开关");
        boolean muffler = needsChange(controls.muffler, setup.muffled, true, "消音开关");
        if (!(circuit || fluid || item || power || muffler)) return false;
        if (verifyOnly) {
            String mismatch = circuit ? "编程电路" : fluid ? "流体自动输出" : item ? "物品自动输出"
                    : power ? "工作开关" : "消音开关";
            throw new IllegalStateException("机器配置回读不符，请检查" + mismatch);
        }
        if (circuit && !GtCircuitHelper.trySetCircuit(open, null, setup.circuit)) {
            throw new IllegalStateException("无法设置编程电路");
        }
        if (fluid) controls.fluid.setBoolValue(setup.fluids);
        if (item) controls.item.setBoolValue(setup.items);
        if (muffler) controls.muffler.setBoolValue(setup.muffled);
        if (power) controls.power.setBoolValue(setup.working);
        return true;
    }

    private static boolean needsChange(BooleanSyncValue control, Boolean target, boolean required, String label) {
        if (target == null) return false; // 旧蓝图没有此设置，保持机器原值。
        if (control == null) {
            if (required || target) throw new IllegalStateException("机器不支持" + label);
            return false;
        }
        if (control.getBoolValue() == target) return false;
        if (!control.isAllowC2S()) throw new IllegalStateException("机器不允许修改" + label);
        return true;
    }

    private static final class Controls {
        final boolean bus, hasCircuit;
        final int circuit;
        final BooleanSyncValue fluid, item, power, muffler;

        Controls(TileEntity te, Container open) {
            if (!needsGui(te) || !(open instanceof ModularContainer)) {
                throw new IllegalStateException("未打开受支持的 GT 单机或输入总线界面");
            }
            ModularContainer gui = (ModularContainer) open;
            if (!(gui.getGuiData() instanceof PosGuiData) || ((PosGuiData) gui.getGuiData()).getTileEntity() != te) {
                throw new IllegalStateException("打开的机器界面与蓝图坐标不符");
            }
            PanelSyncManager panel = gui.getSyncManager().getMainPSM();
            if (panel == null || !panel.isInitialised() || !gui.getSyncManager().isOpen()) {
                throw new IllegalStateException("机器界面尚未同步");
            }
            IMetaTileEntity machine = ((IGregTechTileEntity) te).getMetaTileEntity();
            bus = machine instanceof MTEHatchInputBus;
            MTEBasicMachine basic = bus ? null : (MTEBasicMachine) machine;
            hasCircuit = bus || basic.allowSelectCircuit();
            IntSyncValue index = panel.findSyncHandlerNullable("ghostCircuitIndex", IntSyncValue.class);
            if (hasCircuit && (index == null || !GtCircuitHelper.hasGhostCircuit(gui, null))) {
                throw new IllegalStateException("未找到机器的编程电路控件");
            }
            int selected = hasCircuit ? index.getIntValue() : -1;
            circuit = selected < 0 ? -1 : selected + 1;
            if (selected < -1 || selected > 23 || (hasCircuit
                    && GtCircuitHelper.readCurrentCircuit(gui, te, null) != circuit)) {
                throw new IllegalStateException("编程电路与槽位同步不一致，请重新打开机器");
            }
            if (!bus && !basic.isSteampowered()) {
                fluid = panel.findSyncHandlerNullable("fluidAutoOutput", BooleanSyncValue.class);
                item = panel.findSyncHandlerNullable("itemAutoOutput", BooleanSyncValue.class);
                if (fluid == null || item == null) throw new IllegalStateException("缺少 GT 自动输出控件");
            } else {
                fluid = item = null;
            }
            power = bus ? null : panel.findSyncHandlerNullable("powerSwitch", BooleanSyncValue.class);
            muffler = bus ? null : panel.findSyncHandlerNullable("mufflerSyncer", BooleanSyncValue.class);
        }
    }
}
