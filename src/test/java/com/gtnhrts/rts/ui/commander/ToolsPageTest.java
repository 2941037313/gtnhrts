package com.gtnhrts.rts.ui.commander;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class ToolsPageTest {
    private static final class Source implements ToolsPage.Source {
        boolean ready = true, partial, fail;
        int reads;
        ToolsPage.Target requested;
        public boolean available() { return ready; }
        public boolean canPlan() { return ready; }
        public ToolsPage.Nearby scan(int dimension, boolean ores, ToolsPage.Target routeTo) {
            reads++;
            if (fail) throw new IllegalStateException("no world");
            requested = routeTo;
            String id = ores ? "minecraft:iron_ore" : "minecraft:stone";
            return new ToolsPage.Nearby(new BlockPos(0, 64, 0), 10, partial, List.of(
                    new ToolsPage.Target(new BlockPos(1, 64, 0), id, "m0", BlockFace.NORTH),
                    new ToolsPage.Target(new BlockPos(1, 65, 0), id, "m0", BlockFace.NORTH)), null);
        }
    }

    @Test void clicksUseCurrentSessionAndNeverRunWorldQueriesOnRender() {
        var fx = new CommanderShellTest.Fx();
        var source = new Source();
        assertTrue(fx.shell.register(new ToolsPage(source)));
        fx.shell.navigation().open(ToolsPage.ID);
        click(fx, "tools:exploration");
        for (int width : new int[]{480, 640, 1280}) {
            var frame = fx.frame(width, width * 9d / 16);
            assertTrue(frame.ops().stream().anyMatch(o -> o.text().startsWith("minecraft:iron_ore")));
        }
        click(fx, "tools:cell:61");
        assertEquals(1, source.reads);
        click(fx, "tools:plan");
        assertEquals(65, source.requested.pos().y());
        assertEquals(2, source.reads);
        source.partial = true;
        click(fx, "tools:refresh");
        assertFalse(hasHit(fx, "tools:plan"));
        source.fail = true;
        click(fx, "tools:refresh");
        assertFalse(hasHit(fx, "tools:cell:61"));
        assertTrue(hasHit(fx, "tools:refresh"));
        click(fx, "tools:back");
        source.fail = false;
        click(fx, "tools:world");
        assertTrue(hasHit(fx, "tools:refresh"));
        fx.runtime.updateSession(new SessionView("another", 1, true, new UUID(0, 1), "fixture", false, 2));
        assertFalse(hasHit(fx, "tools:refresh"));
        source.ready = false;
        assertFalse(hasHit(fx, "tools:world"));
        assertFalse(hasHit(fx, "tools:exploration"));
        assertEquals(0, fx.bus.calls);
    }

    private static boolean hasHit(CommanderShellTest.Fx fx, String id) {
        fx.frame(480, 270);
        return fx.shell.lastHits().regions().stream().anyMatch(r -> r.id().equals(id));
    }

    private static void click(CommanderShellTest.Fx fx, String id) {
        assertTrue(hasHit(fx, id), id);
        var b = fx.shell.lastHits().regions().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow().bounds();
        for (var kind : List.of(UiInputKind.MOUSE_DOWN, UiInputKind.MOUSE_UP)) {
            fx.runtime.onInput(new UiInputEvent(kind, 0, '\0', (int) (b.x() + b.w() / 2), (int) (b.y() + b.h() / 2),
                    0, 0, 0, false, ""));
        }
    }
}
