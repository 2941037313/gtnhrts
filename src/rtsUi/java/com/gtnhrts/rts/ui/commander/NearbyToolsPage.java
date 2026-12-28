package com.gtnhrts.rts.ui.commander;

import static com.gtnhrts.rts.ui.commander.ToolsPage.RADIUS;
import static com.gtnhrts.rts.ui.core.theme.ThemeKeys.*;

import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.ui.commander.ToolsPage.Nearby;
import com.gtnhrts.rts.ui.commander.ToolsPage.Target;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import java.util.HashMap;
import java.util.Map;

/** North-up projection of an explicit observation, not a live radar. No world reads while rendering. */
final class NearbyToolsPage {
    private static final String KEY = "rts.ui.tools.";
    private static final int SIDE = RADIUS * 2 + 1;
    private final ToolsPage.Source source;
    private final int dimension;
    private final boolean ores;
    private final Map<String, Integer> cells = new HashMap<>();
    private Nearby scan;
    private int index;
    private String warning;

    NearbyToolsPage(ToolsPage.Source source, int dimension, boolean ores) {
        this.source = source;
        this.dimension = dimension;
        this.ores = ores;
        refresh(null);
    }

    private void refresh(Target requested) {
        cells.clear();
        index = 0;
        warning = null;
        try {
            scan = source.scan(dimension, ores, requested);
            if (requested != null) {
                int found = scan.targets().indexOf(requested);
                if (found >= 0) index = found;
                if (found < 0) warning = KEY + "changed";
                else if (scan.route() == null && !scan.partial()) warning = KEY + "unavailable";
            }
            indexColumns();
        } catch (RuntimeException | LinkageError unavailable) {
            scan = null;
            warning = KEY + "failed";
        }
    }

    private boolean canPlan() {
        return scan != null && !scan.partial() && !scan.targets().isEmpty() && source.canPlan();
    }

    boolean activate(String id) {
        if (id.equals("tools:refresh")) { refresh(null); return true; }
        if (scan == null || scan.targets().isEmpty()) return false;
        if (id.equals("tools:plan")) {
            if (!canPlan()) return false;
            refresh(scan.targets().get(index));
            return true;
        }
        Integer next = switch (id) {
            case "tools:prev" -> Math.floorMod(index - 1, scan.targets().size());
            case "tools:next" -> (index + 1) % scan.targets().size();
            default -> cells.get(id);
        };
        if (next == null) return false;
        index = next;
        indexColumns();
        warning = null;
        return true;
    }

    void render(CommanderWidgets k, Rect b) {
        double x = b.x() + 9, y = b.y() + 7, w = b.w() - 18;
        double row = Math.min(28, (b.h() - 18) / 8);
        k.button("tools:back", "rts.ui.commander.allTools", new Rect(x, y, 82, row), false);
        k.label(KEY + (ores ? "exploration" : "world"), new Rect(x + 84, y, w - 168, row), ACCENT, 1.1, TextAlign.CENTER);
        k.button("tools:refresh", KEY + "refresh", new Rect(x + w - 82, y, 82, row), false);
        if (scan == null) {
            k.label(warning, new Rect(x, y + row * 3, w, row), WARN, 1, TextAlign.CENTER);
            return;
        }
        y += row + 4;
        double size = Math.min(w * .43, b.h() - row - 20);
        double mapY = y + (b.h() - row - 20 - size) / 2;
        drawMap(k, x, mapY, size / SIDE);
        x += size + 10;
        w -= size + 10;
        y += (b.h() - 18 - row * 8) / 2;
        k.label(KEY + "origin " + coords(scan.feet()) + "  /  t" + scan.tick(), new Rect(x, y, w, row), TEXT, 1, TextAlign.LEFT);
        k.label(KEY + (scan.partial() ? "partial" : "map"), new Rect(x, y + row, w, row),
                scan.partial() ? WARN : TEXT_MUTED, 1, TextAlign.LEFT);
        int count = scan.targets().size();
        if (count == 0) {
            k.label(KEY + (ores ? "noOre" : "empty"), new Rect(x, y + 3 * row, w, row), TEXT, 1, TextAlign.LEFT);
            return;
        }
        Target target = scan.targets().get(index);
        k.button(count > 1 ? "tools:prev" : null, "<", new Rect(x, y + row * 2, 34, row), false);
        k.label((index + 1) + " / " + count, new Rect(x + 35, y + row * 2, w - 70, row), TEXT, 1, TextAlign.CENTER);
        k.button(count > 1 ? "tools:next" : null, ">", new Rect(x + w - 34, y + row * 2, 34, row), false);
        k.label(target.block() + "  " + target.state(), new Rect(x, y + row * 3, w, row), ACCENT, 1, TextAlign.LEFT);
        k.label(KEY + "target " + coords(target.pos()), new Rect(x, y + row * 4, w, row), TEXT, 1, TextAlign.LEFT);
        k.button(canPlan() ? "tools:plan" : null, KEY + "plan", new Rect(x, y + row * 5, w, row), false);
        String status = KEY + (source.canPlan() ? "preview" : "unavailable");
        String color = TEXT_MUTED;
        if (warning != null) { status = warning; color = WARN; }
        else if (routeSelected()) {
            var path = scan.route();
            if (path.status() == NavigationStatus.PLANNED && path.standingSpot() != null) {
                status = KEY + "stand " + coords(path.standingSpot().feet().pos()) + "  /  " + Math.max(0, path.nodes().size() - 1);
                color = OK;
            } else { status = KEY + "noPath " + path.diagnosticCode(); color = WARN; }
        }
        k.label(status, new Rect(x, y + row * 6, w, row), color, 1, TextAlign.LEFT);
    }

    private boolean routeSelected() {
        return scan.route() != null && scan.route().target().pos().pos().equals(scan.targets().get(index).pos());
    }

    /** Repeated clicks on a column cycle its heights. Unknown and empty columns have no hit region. */
    private void indexColumns() {
        cells.clear();
        int count = scan.targets().size();
        for (int i = 1; i <= count; i++) {
            int candidate = (i + index) % count;
            cells.putIfAbsent("tools:cell:" + column(scan.targets().get(candidate).pos()), candidate);
        }
    }

    private void drawMap(CommanderWidgets k, double x, double y, double pitch) {
        int selected = scan.targets().isEmpty() ? -1 : column(scan.targets().get(index).pos());
        for (int cell = 0; cell < SIDE * SIDE; cell++) {
            var r = new Rect(x + (cell % SIDE) * pitch, y + (cell / SIDE) * pitch, pitch - 1, pitch - 1);
            String id = "tools:cell:" + cell;
            Integer candidate = cells.get(id);
            boolean hover = candidate != null && k.target(id, r, coords(scan.targets().get(candidate).pos()));
            k.canvas.fillRect(r, k.ink(hover ? ACCENT : candidate == null ? BG_SCREEN : MAP_REGION));
            if (cell == SIDE * SIDE / 2) k.label("+", r, TEXT, 1, TextAlign.CENTER);
            if (cell == selected) k.canvas.strokeRect(r, k.ink(WARN), 2);
        }
        if (!routeSelected() || scan.route().status() != NavigationStatus.PLANNED) return;
        for (var node : scan.route().nodes()) {
            int cell = column(node.pos().pos());
            k.canvas.fillRect(new Rect(x + (cell % SIDE + .34) * pitch, y + (cell / SIDE + .34) * pitch,
                    pitch * .32, pitch * .32), k.ink(MAP_PATH));
        }
    }

    private int column(BlockPos pos) {
        return (pos.z() - scan.feet().z() + RADIUS) * SIDE + pos.x() - scan.feet().x() + RADIUS;
    }

    private static String coords(BlockPos p) { return p.x() + ", " + p.y() + ", " + p.z(); }
}
