package com.gtnhrts.rts.ui.commander;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.ui.commander.InventoryPage.Row;
import com.gtnhrts.rts.ui.commander.InventoryPage.Snapshot;
import com.gtnhrts.rts.ui.core.theme.DefaultThemes;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.canvas.DrawOp;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

final class InventoryPageTest {
    private static final String KEY = "rts.ui.storage.inventory.";
    private static final Rect SMALL = new Rect(18, 42, 338, 198);
    private static final TextMeasurer TEXT = new TextMeasurer() {
        public double width(String text, double scale) { return text.length() * 6 * scale; }
        public double lineHeight(double scale) { return 10 * scale; }
        public double charWidth(int cp, double scale) { return 6 * scale; }
    };
    private Snapshot source = new Snapshot(36, List.of(new Row(0, "Copper", "mod:ore:2", 3),
            new Row(8, "Copper", "mod:ore:4", 64), new Row(35, "铁锭", "mod:iron:0", 20)));
    private final InventoryPage page = new InventoryPage(() -> source);

    private List<String> render(Rect bounds) {
        var canvas = new Canvas2D();
        var theme = ThemeStyle.of(DefaultThemes.defaultTokens());
        page.render(canvas, new CommanderPage.PageFrame(bounds, theme, TEXT, 1));
        assertTrue(canvas.invalidOps().isEmpty(), canvas.invalidOps().toString());
        for (var op : canvas.ops()) {
            Rect r = op.rect();
            assertTrue(r.x() >= bounds.x() && r.y() >= bounds.y()
                    && r.x() + r.w() <= bounds.x() + bounds.w() + .001
                    && r.y() + r.h() <= bounds.y() + bounds.h() + .001, op.toString());
        }
        return canvas.ops().stream().map(DrawOp::text).toList();
    }

    @Test void activeTicksRefreshWholeStacksAndNeverClaimMissingDataIsEmpty() {
        assertTrue(new CommanderPageRegistry().register(page));
        assertTrue(render(SMALL).contains(KEY + "loading"));
        assertTrue(page.tick(1));
        assertFalse(page.tick(2));
        var text = render(SMALL);
        assertTrue(text.containsAll(List.of(KEY + "total 87", KEY + "free 33/36", "#1", "#9", "×3", "×64",
                "mod:ore:2", "mod:ore:4", "1 / 2")));
        assertEquals(2, text.stream().filter("Copper"::equals).count());
        source = Snapshot.unavailable();
        assertTrue(page.tick(3));
        text = render(SMALL);
        assertTrue(text.contains(KEY + "unavailable"));
        assertFalse(text.contains("Copper"));
        assertFalse(text.contains(KEY + "empty"));
        source = new Snapshot(36, List.of());
        assertTrue(page.tick(4));
        assertTrue(render(SMALL).containsAll(List.of(KEY + "empty", KEY + "free 36/36", KEY + "total 0")));
    }

    @Test void searchMatchesLocalizedNameAndRegistryIdWithoutChangingBackpackTotals() {
        page.tick(1);
        render(SMALL);
        assertTrue(page.activate("inventory:search"));
        type("IRON");
        assertTrue(render(SMALL).containsAll(List.of("铁锭", "#36", KEY + "matches 1", KEY + "free 33/36", KEY + "total 87")));
        type("X");
        assertTrue(render(SMALL).contains(KEY + "noMatch"));
        assertTrue(page.activate("inventory:clear"));
        assertTrue(page.activate("inventory:search"));
        type("铁");
        assertTrue(render(SMALL).contains("mod:iron:0"));
        source = new Snapshot(36, List.of(new Row(1, "铁锭", "mod:iron:0", 5)));
        assertTrue(page.tick(2));
        assertTrue(render(SMALL).containsAll(List.of("#2", "×5", KEY + "free 35/36", KEY + "total 5")));
    }

    @Test void sortWheelPageButtonsAndResizeKeepAllSlotsReachable() {
        page.tick(1);
        render(SMALL);
        assertFalse(page.activate("inventory:prev"));
        assertTrue(page.input().handle(InputOwner.PAGE,
                new UiInputEvent(UiInputKind.WHEEL, 0, '\0', 42, 128, -1, -1, 0, false, ""), null).handled());
        assertTrue(render(SMALL).containsAll(List.of("2 / 2", "铁锭")));
        assertFalse(page.activate("inventory:next"));
        assertTrue(page.activate("inventory:prev"));
        assertTrue(page.activate("inventory:sort"));
        var sorted = render(SMALL);
        assertTrue(sorted.contains("×64") && sorted.indexOf("×64") < sorted.indexOf("×20"));
        assertTrue(page.activate("inventory:next"));
        source = new Snapshot(36, IntStream.range(0, 36).mapToObj(i -> new Row(i, "Item", "mod:item:" + i, 1)).toList());
        page.tick(2);
        var wide = render(new Rect(60, 60, 1064, 600));
        assertTrue(wide.containsAll(List.of("1 / 1", "#1", "#36", KEY + "free 0/36")));
        assertEquals(36, wide.stream().filter("Item"::equals).count());
    }

    private void type(String text) {
        var event = new UiInputEvent(UiInputKind.TEXT, 0, '\0', 0, 0, -1, 0, 0, false, text);
        assertTrue(page.input().handle(InputOwner.PAGE, event, null).handled());
    }
}
