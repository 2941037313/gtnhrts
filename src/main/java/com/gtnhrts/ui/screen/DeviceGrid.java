package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.value.ObjectValue;
import com.cleanroommc.modularui.widget.ParentWidget;
import com.cleanroommc.modularui.widget.Widget;
import com.cleanroommc.modularui.widgets.FluidDisplayWidget;
import com.cleanroommc.modularui.widgets.ItemDisplayWidget;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.LiquidGlassRenderer.LedState;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.screen.DeviceCatalog.Device;
import com.gtnhrts.ui.screen.DeviceCatalog.Group;
import com.gtnhrts.ui.screen.DeviceCatalog.State;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/** Only visible rows plus one are mounted. Device tiles also need room for a status light. */
final class DeviceGrid extends VirtualGrid<Group> {
    static int pitch() { return UiDensity.current().station; }

    static TerminalCatalog.Grid layout(CommanderBounds box) {
        int pitch = pitch();
        return new TerminalCatalog.Grid(columns(box, pitch), box.h() / pitch, pitch);
    }

    DeviceGrid(CommanderWidgets k, CommanderBounds box, List<Group> entries, Position position, Group selected,
               Consumer<Group> hover, BiConsumer<Group, Integer> press) {
        this(k, box, entries, position, selected, hover, press, null);
    }

    DeviceGrid(CommanderWidgets k, CommanderBounds box, List<Group> entries, Position position, Group selected,
               Consumer<Group> hover, BiConsumer<Group, Integer> press, ToIntFunction<Group> checked) {
        super(box, entries, position, pitch(), pitch());
        boolean showFluids = entries.stream().anyMatch(g -> g.single() && g.first().fluid() != null);
        populate(cell -> tile(k, cell, selected, hover, press, checked, showFluids));
    }

    private static final class Cell {
        Group painted;
        ItemStack stack;
        FluidStack fluid;
        State state;
        int checked;
        int paused;
        int voltageColor;
        int paintedOffset = -1;

        void bind(Group next) {
            if (painted == next) return;
            painted = next;
            var preview = next != null && next.single() ? next.first().fluid() : null;
            fluid = preview == null ? null : StorageContents.icon(preview.key());
            stack = next != null && next.first().identified() ? DeviceIcons.icon(next.first().station()) : null;
            if (next == null) {
                voltageColor = 0;
                return;
            }
            paused = next.pausedCount();
            voltageColor = voltageColor(next.first());
            state = next.first().state();
            for (var member : next.members()) {
                if (member.state() == State.FAULT) { state = State.FAULT; break; }
                if (member.state() == State.RESTRICTED || member.state() == State.RUNNING && state != State.RESTRICTED)
                    state = member.state();
            }
        }
    }

    /** 直接读取 GT 自带的电压等级颜色常量；蒸汽、仓储或未知电压返回 0（不绘制色带）。 */
    static int voltageColor(Device device) {
        if (device == null || device.station() == null) return 0;
        var st = device.station();
        if (st.isBronzeSteam() || st.isHighPressureSteam() || device.tier().isEmpty()) return 0;
        return RtsTheme.gtTierColor(st.tier);
    }

    static LedState ledState(State state) {
        if (state == null) return LedState.UNKNOWN;
        return switch (state) {
            case RUNNING -> LedState.RUNNING;
            case READY -> LedState.READY;
            case RESTRICTED -> LedState.RESTRICTED;
            case FAULT -> LedState.FAULT;
            case UNKNOWN, REMOVED -> LedState.UNKNOWN;
        };
    }

    private IWidget tile(CommanderWidgets k, int cell, Group selected, Consumer<Group> hover,
                         BiConsumer<Group, Integer> press, ToIntFunction<Group> checked, boolean showFluids) {
        var current = new Cell();
        int pitch = pitch();
        var p = k.colors;
        var button = k.action(pitch, pitch, (w,h,over) -> {
            current.bind(at(cell));
            current.paintedOffset = offset();
            var tile = current.painted;
            if (tile == null) return;
            current.checked = checked == null ? 0 : checked.applyAsInt(tile);
            boolean chosen = checked == null ? selected == tile : current.checked > 0;
            boolean removed = tile.first().removed();
            CommanderSkin.deviceTile(p, 0, 0, w - 1, h - 1, over, chosen, removed, current.voltageColor);
            if (current.stack == null) {
                int icoCol = removed ? RtsTheme.withAlpha(p.muted, 0.50f) : p.muted;
                RtsIcons.draw(placeholderIcon(tile.first()), w / 2d, h / 2d, w - 10, icoCol);
            }
            if (over) {
                k.ui.hoverItem(null, current.stack);
                hover.accept(tile);
            }
        }, mouse -> {
            // Scroll animations can advance between the last draw and the press.
            var live = at(cell);
            if (live == null || live != current.painted || current.paintedOffset != offset()) return;
            remember();
            press.accept(live, mouse);
        });
        // ButtonWidget is a SingleChildWidget. Keep the icons and the status layer in the same child.
        var layers = new ParentWidget<>().size(pitch).invisible();
        layers.child(new ItemDisplayWidget().item(new ObjectValue.Dynamic<>(ItemStack.class, () -> current.stack, null))
                .displayAmount(false).pos(2,2).size(pitch - 5).invisible());
        // A sibling after ItemDisplayWidget paints above the item, including GT's custom renderer.
        layers.child(new Widget<>().size(pitch).invisible().overlay((ctx,x,y,w,h,theme) -> {
            var tile = current.painted;
            if (tile == null) return;
            var device = tile.first();
            if (device.removed()) {
                CommanderSkin.badge(p, 1, 1, w - 3, h - 3, RtsTheme.withAlpha(p.plate(), .50f));
            }
            if (current.checked > 0) {
                CommanderSkin.badge(p, 1, 1, 11, 11, p.accent);
                RtsIcons.draw(current.checked == tile.count() ? RtsIcons.Icon.CHECK : RtsIcons.Icon.MINUS,
                        6.5, 6.5, 10, p.onAccent());
            } else CommanderSkin.led(p, 2, 2, 4, ledState(current.state));
            if (current.paused > 0) {
                // 右上角始终可见，避开左上的多选勾、左侧状态点和右下角的数量与流体。
                int width = Math.min(15, w / 2);
                int left = w - width - 2;
                CommanderSkin.badge(p, left, 1, width, width, p.plate());
                RtsIcons.draw(RtsIcons.Icon.PAUSE, left + width / 2d, 1 + width / 2d, width - 1, p.trmWarn());
            }
            if (tile.single()) return;
            int offset = current.voltageColor != 0 && !device.removed() ? 3 : 1;
            SlotBadge.draw(tile.badge(), 0, -offset, w - 1, 0xFFFFFFFF);
        }));
        // Share the tile's hit area. The top left remains available for status and multi-selection.
        if (showFluids) {
            int size = pitch / 2 - 1;
            int start = pitch - size - 3;
            layers.child(new Widget<>().size(pitch).invisible().overlay((ctx,x,y,w,h,theme) -> {
                if (current.painted == null || !current.painted.single() || current.painted.first().fluid() == null) return;
                CommanderSkin.badge(p, start, start, size, size, p.muted);
                CommanderSkin.badge(p, start + 1, start + 1, size - 2, size - 2, p.plate());
                if (current.fluid == null) RtsIcons.draw(RtsIcons.Icon.FLUID,
                        start + size / 2d, start + size / 2d, size - 3, p.accent);
            }));
            layers.child(new FluidDisplayWidget().value(new ObjectValue.Dynamic<>(FluidStack.class, () -> current.fluid, null))
                    .contentPadding(2).displayAmount(false).pos(start, start).size(size).invisible());
        }
        return button.child(layers);
    }

    static RtsIcons.Icon placeholderIcon(Device device) {
        return switch (device.category()) {
            case SINGLE -> RtsIcons.Icon.MACHINE;
            case MULTI -> RtsIcons.Icon.MULTIBLOCK;
            case STEAM -> RtsIcons.Icon.STEAM;
            case BENCH -> RtsIcons.Icon.CRAFT_TABLE;
            case FURNACE -> RtsIcons.Icon.FURNACE;
            case TANK -> RtsIcons.Icon.TANK;
            case DRAWER -> RtsIcons.Icon.DRAWER;
            case BARREL -> RtsIcons.Icon.BARREL;
            case ME -> RtsIcons.Icon.ME_NETWORK;
            case CHEST, STORAGE -> RtsIcons.Icon.STORAGE;
            default -> RtsIcons.Icon.CUBE_3D;
        };
    }

    static int color(State state, RtsTheme.Palette p) {
        return switch (state) {
            case READY -> p.trmOk();
            case RUNNING -> p.accent;
            case FAULT -> p.trmDanger();
            case RESTRICTED -> p.trmWarn();
            case UNKNOWN, REMOVED -> p.muted;
        };
    }
}
