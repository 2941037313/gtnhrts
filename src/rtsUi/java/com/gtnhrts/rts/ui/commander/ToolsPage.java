package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import java.util.List;
import static com.gtnhrts.rts.ui.core.theme.ThemeKeys.*;

/** Original shelf order. Only installed read ports enable the local survey tools. */
public final class ToolsPage extends ShelfPage {
    static final PageId ID = new PageId("rts.ui.tools");
    public static final int RADIUS = 5;
    public record Target(BlockPos pos, String block, String state, BlockFace face) { }
    public record Nearby(BlockPos feet, long tick, boolean partial, List<Target> targets, Path route) {
        public Nearby { targets = List.copyOf(targets); }
    }
    public interface Source {
        boolean available();
        boolean canPlan();
        /** Capture on click only. A route request must recheck the selected block in the fresh snapshot. */
        Nearby scan(int dimension, boolean ores, Target routeTo);
    }
    private final Source source;
    private NearbyToolsPage detail;
    private SessionView session;
    public ToolsPage() { this(null); }
    public ToolsPage(Source source) { this.source = source; }
    private record Tool(String icon, String name, String target) { }
    private static final List<Tool> TOOLS = List.of(
            new Tool("WORLD", "world", "tools:world"), new Tool("BLUEPRINTS", "blueprints", "blueprints"),
            new Tool("ORESIM", "exploration", "tools:exploration"), new Tool("SPECIAL_LEAF", "special", null),
            new Tool("TINKERS", "tinkers", null), new Tool("AI_SPARK", "ai", null));

    @Override public PageId page() { return ID; }
    @Override public String titleKey() { return "rts.ui.commander.tools"; }
    @Override public int order() { return 0; }

    private boolean available() {
        SessionView current = context() == null ? null : context().snapshot().session();
        if (current == null || !current.inWorld() || source == null || !source.available()) {
            dispose();
            return false;
        }
        if (session == null || current.sessionGeneration() != session.sessionGeneration()
                || current.dimension() != session.dimension() || !current.worldKey().equals(session.worldKey())
                || !current.playerId().equals(session.playerId())) detail = null;
        session = current;
        return true;
    }

    @Override public boolean activate(String region) {
        if (!region.startsWith("tools:") || !available()) return false;
        if (region.equals("tools:back")) { detail = null; return true; }
        if (detail != null) return detail.activate(region);
        if (!region.equals("tools:world") && !region.equals("tools:exploration")) return false;
        detail = new NearbyToolsPage(source, session.dimension(), region.equals("tools:exploration"));
        return true;
    }

    @Override public void dispose() { detail = null; session = null; }

    @Override void render(CommanderWidgets k, PageFrame frame) {
        var b = frame.bounds();
        k.panel(b);
        boolean ready = available();
        if (detail != null) { detail.render(k, b); return; }
        k.icon("FOLDER", new Rect(b.x() + 8, b.y(), 24, 32), 17, ACCENT);
        k.label("rts.ui.commander.allTools", new Rect(b.x() + 36, b.y(), b.w() - 42, 32), TEXT, 1.22, TextAlign.LEFT);
        double row = (b.h() - 38) / TOOLS.size();
        for (int i = 0; i < TOOLS.size(); i++) {
            Tool t = TOOLS.get(i);
            boolean local = t.target() != null && t.target().startsWith("tools:");
            String target = local && !ready ? null : t.target();
            String key = (local && ready ? "rts.ui.tools." : "rts.ui.commander.") + t.name();
            var r = new Rect(b.x() + 7, b.y() + 32 + row * i, b.w() - 14, row - 2);
            boolean hover = k.target(target, r, key);
            k.canvas.fillRoundRect(r, k.ink(hover ? BG_PANEL_ALT : BG_SCREEN), 5);
            k.icon(t.icon(), new Rect(r.x() + 4, r.y(), 36, r.h()), Math.min(26, row - 8), target == null ? TEXT_MUTED : ACCENT);
            k.label(key, new Rect(r.x() + 46, r.y(), r.w() - 82, r.h()), target == null ? TEXT_MUTED : TEXT, 1.1, TextAlign.LEFT);
            k.icon(target == null ? "LOCK" : "CHEVRON_RIGHT", new Rect(r.x() + r.w() - 32, r.y(), 26, r.h()), 14, TEXT_MUTED);
        }
    }
}
