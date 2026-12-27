package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.ui.planner.RecipeTreeSummary;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Whole-order totals below the tree. Every category can scroll without moving the graph. */
final class RecipeShelf {
    enum Kind {
        INPUTS, PARTS, OUTPUTS, STATIONS;

        String label() {
            return switch (this) {
                case INPUTS -> zhEn("原料", "Inputs");
                case PARTS -> zhEn("中间产物", "Parts");
                case OUTPUTS -> zhEn("成品", "Output");
                case STATIONS -> zhEn("工作台与设备", "Stations");
            };
        }
    }

    record Cell(ItemKey item, int amount, int missing, RecipeTreeSummary.StationUse use) {}

    static final class Group {
        final Kind kind;
        final List<Cell> cells;
        private int first, capacity;
        private CommanderBounds bounds;

        Group(Kind kind, List<Cell> cells) {
            this.kind = kind;
            this.cells = List.copyOf(cells);
        }

        int first() { return first; }
        int visible() { return capacity; }
        CommanderBounds bounds() { return bounds; }
        boolean scrollable() { return cells.size() > capacity; }

        void scroll(int amount) {
            first = Math.max(0, Math.min(first + amount, cells.size() - capacity));
        }

        void place(CommanderBounds area, int pitch) {
            bounds = area;
            capacity = Math.min(cells.size(), Math.max(1, area.w() / pitch));
            scroll(0);
        }
    }

    final List<Group> groups = new ArrayList<>(4);
    private CommanderBounds bounds;
    private int pitch;

    RecipeShelf(RecipeTreeSummary summary) {
        // Show shortages first in the input grid, without listing the same material twice.
        var inputs = new LinkedHashMap<>(summary.missing);
        inputs.putAll(summary.materials);
        add(Kind.INPUTS, inputs, summary.missing);
        add(Kind.PARTS, summary.intermediates, Map.of());
        add(Kind.OUTPUTS, summary.products, Map.of());
        if (!summary.stations.isEmpty()) groups.add(new Group(Kind.STATIONS, summary.stations.stream()
                .map(use -> new Cell(use.recipe().primaryOutput, use.count(), 0, use)).toList()));
    }

    private void add(Kind kind, Map<ItemKey, Integer> counts, Map<ItemKey, Integer> missing) {
        if (counts.isEmpty()) return;
        var cells = new ArrayList<Cell>(counts.size());
        counts.forEach((key, count) -> cells.add(new Cell(key, count, missing.getOrDefault(key, 0), null)));
        groups.add(new Group(kind, cells));
    }

    void layout(CommanderBounds area, int pitch) {
        if (groups.isEmpty()) return;
        pitch = Math.max(1, pitch);
        if (area.equals(bounds) && this.pitch == pitch) return;
        this.pitch = pitch;
        bounds = area;
        int gap = Math.min(12, area.w() / (groups.size() * 7));
        int available = area.w() - gap * (groups.size() - 1);
        int[] widths = new int[groups.size()];
        int left = available;
        for (int i = 0; i < groups.size(); i++) {
            int heading = groups.get(i).kind == Kind.STATIONS ? 82 : 66;
            widths[i] = Math.min(available / groups.size(), Math.max(pitch, heading));
            left -= widths[i];
        }
        // Allocate whole extra slots to the category with the most pages still hidden.
        while (left > 0) {
            int best = -1, cost = 0;
            double most = 1;
            for (int i = 0; i < groups.size(); i++) {
                int slots = Math.max(1, widths[i] / pitch);
                int extra = (slots + 1) * pitch - widths[i];
                double pages = groups.get(i).cells.size() / (double) slots;
                if (extra <= left && pages > most) {
                    best = i;
                    most = pages;
                    cost = extra;
                }
            }
            if (best < 0) break;
            widths[best] += cost;
            left -= cost;
        }
        int x = area.x() + left / 2;
        for (int i = 0; i < groups.size(); i++) {
            groups.get(i).place(new CommanderBounds(x, area.y(), widths[i], area.h()), pitch);
            x += widths[i] + gap;
        }
    }

    boolean wheel(int mx, int my, int delta) {
        if (groups.isEmpty() || bounds == null || !bounds.contains(mx, my)) return false;
        for (var group : groups) if (group.bounds.contains(mx, my))
            group.scroll(-Integer.signum(delta) * LiquidWidgets.computeWheelNotches(delta));
        return true;
    }
}
