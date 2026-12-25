package com.gtnhrts.rts.test.ui.kit;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.layout.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class LayoutEngineTest {
    static final LayoutEngine E = new LayoutEngine();
    static LayoutSpec leaf(String id, double w, double h) { return new LayoutSpec(id, LayoutSpec.Direction.STACK, 0, Insets.zero(), w, h, 0, 0, List.of(), true); }
    static LayoutSpec flex(String id, int flex) { return new LayoutSpec(id, LayoutSpec.Direction.STACK, 0, Insets.zero(), 0, 0, flex, 0, List.of(), true); }

    @Test void rowFlexGapPaddingAndInvisibleChildrenAreExact() {
        LayoutSpec root = new LayoutSpec("root", LayoutSpec.Direction.ROW, 5, Insets.xy(4, 2), 0, 0, 0, 0,
                List.of(leaf("a", 30, 20), flex("b", 1), leaf("c", 40, 0), leaf("hidden", 100, 30).withVisible(false)), true);
        LayoutResult r = E.layout(root, new Rect(0, 0, 200, 100));
        assertTrue(r.valid()); assertNull(r.code()); assertTrue(r.overflowIds().isEmpty());
        assertEquals(new Rect(4, 2, 30, 20), r.boxes().get("a"));
        assertEquals(new Rect(39, 2, 112, 96), r.boxes().get("b"));
        assertEquals(new Rect(156, 2, 40, 96), r.boxes().get("c"));
        assertFalse(r.boxes().containsKey("hidden"));
        assertEquals(200.0, r.contentWidth()); assertEquals(100.0, r.contentHeight());
        assertFalse(r.boxes().get("a").x() + r.boxes().get("a").w() > r.boxes().get("b").x());
    }

    @Test void columnFlexNestedAndStackOverlay() {
        LayoutSpec body = new LayoutSpec("body", LayoutSpec.Direction.COLUMN, 0, Insets.zero(), 0, 0, 0, 0,
                List.of(leaf("x", 20, 10), flex("y", 1)), true);
        LayoutSpec root = new LayoutSpec("root", LayoutSpec.Direction.COLUMN, 1, Insets.all(2), 0, 0, 0, 0,
                List.of(leaf("header", 0, 10), new LayoutSpec("body", LayoutSpec.Direction.COLUMN, 0, Insets.zero(), 0, 0, 1, 0, body.children(), true)), true);
        LayoutResult r = E.layout(root, new Rect(0, 0, 100, 100));
        assertTrue(r.valid()); assertEquals(new Rect(2, 2, 96, 10), r.boxes().get("header"));
        assertEquals(new Rect(2, 13, 96, 85), r.boxes().get("body"));
        assertEquals(new Rect(2, 13, 20, 10), r.boxes().get("x"));
        assertEquals(new Rect(2, 23, 96, 75), r.boxes().get("y"));
        LayoutSpec stack = new LayoutSpec("stack", LayoutSpec.Direction.STACK, 20, Insets.zero(), 0, 0, 0, 0,
                List.of(leaf("one", 0, 0), leaf("two", 30, 20)), true);
        LayoutResult s = E.layout(stack, new Rect(0, 0, 100, 50));
        assertTrue(s.valid()); assertEquals(new Rect(0,0,100,50), s.boxes().get("one")); assertEquals(new Rect(0,0,30,20), s.boxes().get("two"));
    }

    @Test void gridEqualColumnsRowsAndInvisibleSkip() {
        LayoutSpec root = new LayoutSpec("grid", LayoutSpec.Direction.GRID, 4, Insets.zero(), 0, 0, 0, 2,
                List.of(leaf("a", 0, 10), leaf("skip", 0, 0).withVisible(false), leaf("b", 0, 0), leaf("c", 0, 0)), true);
        LayoutResult r = E.layout(root, new Rect(0, 0, 100, 100));
        assertTrue(r.valid()); assertEquals(new Rect(0,0,48,48), r.boxes().get("a")); assertEquals(new Rect(52,0,48,48), r.boxes().get("b"));
        assertEquals(new Rect(0,52,48,48), r.boxes().get("c")); assertFalse(r.boxes().containsKey("skip"));
    }

    @Test void invalidAvailableFallsBackAndOverflowIsReportedWithoutThrowing() {
        for (Rect bad : new Rect[]{null, new Rect(0,0,0,100), new Rect(Double.NaN,0,100,100), new Rect(0,0,-1,100)}) {
            LayoutResult r = E.layout(leaf("root", 0, 0), bad);
            assertFalse(r.valid()); assertEquals("RTS-UI-007", r.code());
            assertEquals(new Rect(0,0,480,270), r.boxes().get("root"));
        }
        LayoutSpec wide = new LayoutSpec("root", LayoutSpec.Direction.ROW, 0, Insets.zero(), 0, 0, 0, 0, List.of(leaf("tooWide", 150, 100)), true);
        LayoutResult o = E.layout(wide, new Rect(0,0,100,100));
        assertFalse(o.valid()); assertEquals("RTS-UI-007", o.code()); assertTrue(o.overflowIds().contains("tooWide"));
        LayoutResult hugeRoot = E.layout(leaf("root", 1000, 1000), new Rect(0,0,100,100));
        assertFalse(hugeRoot.valid()); assertTrue(hugeRoot.overflowIds().contains("root"));
        assertFalse(E.layout(null, new Rect(0,0,100,100)).valid());
    }
}
