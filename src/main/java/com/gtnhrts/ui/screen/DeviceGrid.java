package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.value.ObjectValue;
import com.cleanroommc.modularui.widget.ParentWidget;
import com.cleanroommc.modularui.widget.Widget;
import com.cleanroommc.modularui.widgets.ItemDisplayWidget;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.screen.DeviceCatalog.Group;
import com.gtnhrts.ui.screen.DeviceCatalog.State;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.item.ItemStack;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static com.gtnhrts.ui.screen.CommanderWidgets.rect;

/** Only visible rows plus one are mounted. Device tiles also need room for a status light. */
final class DeviceGrid extends VirtualGrid<Group> {
    static final int PITCH = 26;

    static TerminalCatalog.Grid layout(CommanderBounds box) {
        return new TerminalCatalog.Grid(columns(box, PITCH),
                box.h() / PITCH, PITCH);
    }

    DeviceGrid(CommanderWidgets k, CommanderBounds box, List<Group> entries, Position position, Group selected,
               Consumer<Group> hover, BiConsumer<Group, Integer> press) {
        super(box, entries, position, PITCH, PITCH);
        populate(cell -> tile(k, cell, selected, hover, press));
    }

    private static final class Cell {
        Group painted;
        ItemStack stack;
        State state;
        int paintedOffset = -1;

        void bind(Group next) {
            if (painted == next) return;
            painted = next;
            stack = next != null && next.first().identified() ? DeviceIcons.icon(next.first().station()) : null;
            if (next == null) return;
            state = next.first().state();
            for (var member : next.members()) {
                if (member.state() == State.FAULT) { state = State.FAULT; break; }
                if (member.state() == State.RESTRICTED || member.state() == State.RUNNING && state != State.RESTRICTED)
                    state = member.state();
            }
        }
    }

    private IWidget tile(CommanderWidgets k, int cell, Group selected, Consumer<Group> hover,
                         BiConsumer<Group, Integer> press) {
        var current = new Cell();
        int pitch = PITCH;
        var p = k.colors;
        var button = k.action(pitch, pitch, (w,h,over) -> {
            current.bind(at(cell));
            current.paintedOffset = offset();
            var tile = current.painted;
            if (tile == null) return;
            boolean chosen = selected == tile;
            CommanderWidgets.tileBackground(p, 0, 0, w - 1, h - 1, over, chosen);
            if (current.stack == null) RtsIcons.draw(tile.first().storage() ? RtsIcons.Icon.STORAGE
                    : RtsIcons.Icon.CUBE_3D, w / 2d, h / 2d, w - 10, p.muted);
            if (over) hover.accept(tile);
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
            rect(1,1,7,7,3,p.surface);
            rect(2,2,5,5,2,color(current.state, p));
            if (tile.single()) return;
            String text = tile.badge();
            int width = Math.min(w - 1, text.length() * 6 + (tile.first().storage() ? 7 : 4));
            rect(w - width - 1,h - 12,width,11,2,0xDC10151D);
            CommanderWidgets.center(text,w - width - 1,h - 12,width,11,text.length() >= 4 ? 9 : 10,0xFFFFFFFF);
        }));
        return button.child(layers);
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
