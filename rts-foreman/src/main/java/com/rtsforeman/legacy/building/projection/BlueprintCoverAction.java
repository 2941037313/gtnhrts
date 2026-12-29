package com.rtsforeman.legacy.building.projection;

import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.utils.MouseData;
import com.cleanroommc.modularui.value.sync.BooleanSyncValue;
import com.cleanroommc.modularui.value.sync.EnumSyncValue;
import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.cleanroommc.modularui.value.sync.IntSyncValue;
import com.cleanroommc.modularui.value.sync.InteractionSyncHandler;
import com.cleanroommc.modularui.value.sync.ModularSyncManager;
import com.cleanroommc.modularui.value.sync.PanelSyncManager;
import com.cleanroommc.modularui.value.sync.PhantomItemSlotSH;
import com.cleanroommc.modularui.value.sync.SyncHandler;
import com.cleanroommc.modularui.value.sync.ValueSyncHandler;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.execution.NativeGuiOpenAttempt;
import com.rtsforeman.legacy.production.execution.actions.IExecutionStep;
import com.rtsforeman.legacy.production.execution.actions.WalkAndOpenAction;
import com.rtsforeman.legacy.world.BlockPos3;
import cpw.mods.fml.relauncher.Side;
import gregtech.api.covers.CoverRegistry;
import gregtech.api.modularui2.CoverGuiData;
import gregtech.common.covers.Cover;
import gregtech.common.covers.CoverArm;
import gregtech.common.covers.CoverControlsWork;
import gregtech.common.covers.CoverFluidfilter;
import gregtech.common.covers.CoverIOBase;
import gregtech.common.covers.CoverItemFilter;
import gregtech.common.covers.CoverShutter;
import gregtech.common.covers.conditions.RedstoneCondition;
import gregtech.common.covers.modes.BlockMode;
import gregtech.common.covers.modes.FilterDirectionMode;
import gregtech.common.covers.modes.FilterType;
import gregtech.common.covers.modes.MachineProcessingCondition;
import gregtech.common.covers.modes.ShutterMode;
import gregtech.common.covers.modes.TransferMode;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 打开 GT 独立覆盖板界面。只使用界面允许的同步操作，重新开窗后才判断写入是否成功。 */
final class BlueprintCoverAction implements IExecutionStep {
    private final BlockPos3 pos;
    private final BlueprintCover target;
    private final boolean reading;
    private WalkAndOpenAction open;
    private ModularContainer window;
    private InitialSync initial;
    private boolean verifying, sent;
    private int settle, timerClicks, syncWait;
    private InteractionSyncHandler timerButton;
    private String error = "";

    BlueprintCoverAction(BlockPos3 pos, BlueprintCover target, boolean reading) {
        this.pos = pos;
        this.target = target;
        this.reading = reading;
        prepareOpen();
    }

    private void prepareOpen() {
        window = null;
        sent = false;
        syncWait = 0;
        initial = new InitialSync();
        open = WalkAndOpenAction.forCover(pos, target.side, initial.attempt);
    }

    /**
     * 覆盖板的客户端对象在开窗时也可能留着上一次的值。监听这次打开的 MUI2 面板，
     * 等服务端同步所有选项后再读。物品过滤槽为空时 GT 不发物品包，因此初始样品设为空。
     */
    private static final class InitialSync {
        final NativeGuiOpenAttempt<Container> attempt = new NativeGuiOpenAttempt<>(this::observe);
        final Set<ValueSyncHandler<?, ?>> pending = new HashSet<>();
        ItemStack sample;
        Cover bound;

        private boolean observe(String gui, Container container) {
            if (!(container instanceof ModularContainer)) return false;
            ModularContainer modular = (ModularContainer) container;
            if (!(modular.getGuiData() instanceof CoverGuiData)) return false;
            CoverGuiData data = (CoverGuiData) modular.getGuiData();
            if (!(data.getTileEntity() instanceof gregtech.api.interfaces.tileentity.ICoverable)) return false;
            // 预览窗口与服务器窗口可能各触发一次，不能等待旧窗口的同步包。
            pending.clear();
            sample = null;
            bound = data.getCover();
            PanelSyncManager panel = modular.getSyncManager().getMainPSM();
            for (String key : new String[]{"filter_type", "io_mode", "block_mode", "condition_mode", "isExport",
                    "tickRateAddition", "mode"}) {
                watch(panel.findSyncHandlerNullable(key));
            }
            for (SyncHandler<?> handler : automaticControls(panel)) {
                if (handler instanceof PhantomItemSlotSH) {
                    ((PhantomItemSlotSH) handler).getSlot().changeListener((stack, amount, client, init) -> {
                        if (client) sample = ItemStack.copyItemStack(stack);
                    });
                } else {
                    watch(handler);
                }
            }
            return true;
        }

        private void watch(SyncHandler<?> control) {
            if (!(control instanceof ValueSyncHandler)) return;
            ValueSyncHandler<?, ?> value = (ValueSyncHandler<?, ?>) control;
            Runnable previous = value.getChangeListener();
            pending.add(value);
            value.setChangeListener(() -> {
                pending.remove(value);
                value.setChangeListener(previous);
                if (previous != null) previous.run();
            });
        }
    }

    @Override
    public Status tick(Minecraft mc) {
        try {
            if (mc == null || mc.thePlayer == null || mc.theWorld == null) return fail(mc, "世界已切换");
            TileEntity tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
            if (!target.matches(BlueprintCover.installed(tile, target.side))) return fail(mc, "板已被移除或更换");
            if (window == null) {
                Status stage = open.tick(mc);
                if (stage == Status.RUNNING) return stage;
                if (stage == Status.FAILED) return fail(mc, open.getFailureReason());
                Container container = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (!initial.attempt.accepted(container)) return fail(mc, "未打开 GT 覆盖板界面");
                window = (ModularContainer) container;
                settle = 2;
            }
            if (window != HeadlessContainerHelper.getOpenServerContainer(mc)
                    || !(window.getGuiData() instanceof CoverGuiData) || !window.getSyncManager().isOpen()) {
                return fail(mc, "覆盖板界面已切换");
            }
            CoverGuiData data = (CoverGuiData) window.getGuiData();
            if (data.getTileEntity() != tile || data.getSide() != target.side || data.getCover() != initial.bound
                    || data.getCoverID() != data.getCover().getCoverID() || data.isPopUp()) {
                return fail(mc, "打开的覆盖板与目标位置或朝向不符");
            }
            if (!initial.pending.isEmpty()) {
                if (++syncWait > 60) return fail(mc, "等待服务端同步配置超时");
                return Status.RUNNING;
            }
            if (timerClicks != 0) {
                // 与沙漏按钮相同，按住 Ctrl 一次调整五档。每 tick 最多一次，不直接写只读数值。
                boolean five = Math.abs(timerClicks) >= 5;
                MouseData mouse = new MouseData(Side.CLIENT, timerClicks > 0 ? 0 : 1, false, five, false);
                timerButton.syncToServer(1, mouse::writeToPacket);
                timerClicks -= Integer.signum(timerClicks) * (five ? 5 : 1);
                return Status.RUNNING;
            }
            if (--settle > 0) return Status.RUNNING;
            if (sent) {
                open.cancel(mc);
                prepareOpen();
                verifying = true;
                return Status.RUNNING;
            }

            Cover cover = data.getCover();
            PanelSyncManager panel = window.getSyncManager().getMainPSM();
            // GT 的同步器把服务端值写回当前界面绑定的 Cover，避免读取未开窗时仅用于渲染的默认值。
            NBTTagCompound current = BlueprintCoverConfig.snapshot(cover, initial.sample);
            BlueprintCoverConfig.validate(target.stack, current);
            if (!reading) BlueprintCoverConfig.validate(target.stack, target.config);
            List<Runnable> changes = collectChanges(cover, panel, current, reading ? current : target.config);
            if (reading) {
                for (String key : current.func_150296_c()) target.config.setTag(key, current.getTag(key).copy());
            } else if (!current.equals(target.config)) {
                if (verifying) return fail(mc, "回读不符，请核对传输模式、过滤目标或节拍");
                changes.forEach(Runnable::run);
                sent = true;
                settle = 4;
                return Status.RUNNING;
            }
            open.cancel(mc);
            return Status.DONE;
        } catch (RuntimeException | LinkageError ex) {
            return fail(mc, ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        }
    }

    /** 先核对整套控件，再发送任何改变，避免界面版本不符时写了一半。 */
    private List<Runnable> collectChanges(Cover cover, PanelSyncManager panel, NBTTagCompound current,
                                          NBTTagCompound wanted) {
        List<Runnable> actions = new ArrayList<>();
        if (cover instanceof CoverItemFilter) {
            PhantomItemSlotSH slot = auto(panel, PhantomItemSlotSH.class, 1).get(0);
            ItemStack sample = BlueprintCoverConfig.sample(wanted);
            if (!slot.isPhantom() || (sample != null && !slot.isItemValid(sample))) {
                throw new IllegalArgumentException("物品过滤槽不接受该样品");
            }
            if (!ItemStack.areItemStacksEqual(BlueprintCoverConfig.sample(current), sample)) {
                actions.add(() -> slot.updateFromClient(sample, 0));
            }
            option(actions, panel, "filter_type", wanted, "filter", FilterType.class);
        } else if (cover instanceof CoverFluidfilter) {
            FluidSlotSyncHandler slot = auto(panel, FluidSlotSyncHandler.class, 1).get(0);
            if (!slot.isPhantom()) throw new IllegalArgumentException("目标不是流体过滤槽");
            String name = wanted.getString("fluid");
            if (!name.equals(current.getString("fluid"))) {
                FluidStack sample = name.isEmpty() ? null : new FluidStack(FluidRegistry.getFluid(name), 1);
                actions.add(() -> slot.setValue(sample, false, true));
            }
            option(actions, panel, "filter_type", wanted, "filter", FilterType.class);
            option(actions, panel, "io_mode", wanted, "direction", FilterDirectionMode.class);
            option(actions, panel, "block_mode", wanted, "block", BlockMode.class);
        } else if (cover instanceof CoverIOBase) {
            option(actions, panel, "io_mode", wanted, "direction", TransferMode.class);
            option(actions, panel, "condition_mode", wanted, "condition", MachineProcessingCondition.class);
            option(actions, panel, "block_mode", wanted, "block", BlockMode.class);
        } else if (cover instanceof CoverArm) {
            BooleanSyncValue export = writable(panel.findSyncHandler("isExport", BooleanSyncValue.class));
            // CoverArmGui 按内部槽、相邻槽的顺序创建两个无名数字框。
            List<IntSyncValue> slots = auto(panel, IntSyncValue.class, 2);
            int internal = wanted.getInteger("internal"), external = wanted.getInteger("external");
            if (slots.get(0).getIntValue() != current.getInteger("internal")
                    || slots.get(1).getIntValue() != current.getInteger("external")) {
                throw new IllegalArgumentException("机械臂槽位尚未同步");
            }
            if (!reading) {
                TileEntity adjacent = cover.getTile().getTileEntityAtSide(target.side);
                if (internal >= cover.getTile().getSizeInventory() || (external >= 0
                        && (!(adjacent instanceof IInventory) || external >= ((IInventory) adjacent).getSizeInventory()))) {
                    throw new IllegalArgumentException("机械臂指定的内部或相邻槽位不存在");
                }
            }
            if (slots.get(0).getIntValue() != internal) actions.add(() -> slots.get(0).setIntValue(internal, false, true));
            if (slots.get(1).getIntValue() != external) actions.add(() -> slots.get(1).setIntValue(external, false, true));
            if (export.getBoolValue() != wanted.getBoolean("export")) {
                actions.add(() -> export.setBoolValue(wanted.getBoolean("export"), false, true));
            }
        } else if (cover instanceof CoverShutter) {
            option(actions, panel, "mode", wanted, "mode", ShutterMode.class);
        } else if (cover instanceof CoverControlsWork) {
            BooleanSyncValue safe = auto(panel, BooleanSyncValue.class, 1).get(0);
            if (safe.getBoolValue() != wanted.getBoolean("safe")) {
                actions.add(() -> safe.setBoolValue(wanted.getBoolean("safe"), false, true));
            }
            option(actions, panel, "condition_mode", wanted, "condition", RedstoneCondition.class);
        }
        if (BlueprintCoverConfig.hasTimer(cover)) {
            int before = panel.findSyncHandler("tickRateAddition", IntSyncValue.class).getIntValue();
            if (before != current.getInteger("tick")) throw new IllegalArgumentException("覆盖板节拍尚未同步");
            if (before != wanted.getInteger("tick")) {
                timerButton = auto(panel, InteractionSyncHandler.class, 1).get(0);
                timerClicks = clicksForTimer(before, wanted.getInteger("tick"));
            }
        }
        return actions;
    }

    private int clicksForTimer(int before, int goal) {
        // 在独立样板上沿用 GT 的实际步长及上限，目标值无法通过原版按钮到达时直接提示。
        Cover copy = CoverRegistry.buildCover(target.stack, target.side, null);
        copy.setTickRateAddition(before);
        boolean decrease = before > goal;
        for (int n = 1; n <= 80; n++) {
            copy.adjustTickRateMultiplier(decrease);
            int next = copy.getTickRateAddition();
            if (next == goal) return decrease ? -n : n;
            if (next == before || (next > goal) != decrease) break;
            before = next;
        }
        throw new IllegalArgumentException("当前覆盖板不能调到蓝图指定的节拍");
    }

    private static <E extends Enum<E>> void option(List<Runnable> actions, PanelSyncManager panel, String name,
                                                    NBTTagCompound wanted, String key, Class<E> type) {
        EnumSyncValue<?, ?> control = writable(panel.findSyncHandler(name, EnumSyncValue.class));
        if (control.getEnumClass() != type) throw new IllegalArgumentException("覆盖板选项类型不符 " + name);
        E value = BlueprintCoverConfig.choice(wanted, key, type);
        if (control.getValue() != value) actions.add(() -> control.setIntValue(value.ordinal(), false, true));
    }

    private static <T extends SyncHandler<?>> T writable(T handler) {
        if (!handler.isValid() || !handler.isAllowC2S()) throw new IllegalArgumentException("覆盖板控件不可写");
        return handler;
    }

    /** MUI2 为无名控件按顺序分配 auto_sync 键，不依赖反射或屏幕像素位置。 */
    private static List<SyncHandler<?>> automaticControls(PanelSyncManager panel) {
        String key = ModularSyncManager.AUTO_SYNC_PREFIX + panel.getPanelName();
        List<SyncHandler<?>> controls = new ArrayList<>();
        for (int index = 0; ; index++) {
            SyncHandler<?> handler = panel.findSyncHandlerNullable(key, index);
            if (handler == null) return controls;
            controls.add(handler);
        }
    }

    private static <T extends SyncHandler<?>> List<T> auto(PanelSyncManager panel, Class<T> type, int count) {
        List<T> found = new ArrayList<>();
        for (SyncHandler<?> handler : automaticControls(panel)) {
            if (type.isInstance(handler)) found.add(writable(type.cast(handler)));
        }
        if (found.size() != count) throw new IllegalArgumentException("覆盖板控件数量不符 " + type.getSimpleName());
        return found;
    }

    private Status fail(Minecraft mc, String reason) {
        error = pos + " " + target.side + " 覆盖板 " + reason;
        cancel(mc);
        return Status.FAILED;
    }

    @Override public String getStatusText() {
        return (reading ? "读取" : verifying ? "核验" : "设置") + "覆盖板 " + pos + " " + target.side;
    }

    @Override public String getFailureReason() { return error; }
    @Override public void cancel(Minecraft mc) {
        if (mc != null && mc.thePlayer != null) open.cancel(mc);
    }
}
