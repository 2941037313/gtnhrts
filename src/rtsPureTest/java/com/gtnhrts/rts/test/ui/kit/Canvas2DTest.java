package com.gtnhrts.rts.test.ui.kit;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.canvas.*;
import com.gtnhrts.rts.ui.kit.text.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class Canvas2DTest {
    @Test void recordsFlattenedOpsNestedClipsAndImmutableDrawList() {
        Canvas2D c = new Canvas2D(480, 270);
        c.clear(0xff000000);
        c.fillRect(new Rect(1, 2, 3, 4), 0xff112233);
        c.strokeRect(new Rect(1, 2, 3, 4), 0xff445566, 1.5);
        c.fillRoundRect(new Rect(2, 2, 8, 8), 0xff777777, 3);
        c.strokeRoundRect(new Rect(2, 2, 8, 8), 0xff888888, 2, 4);
        c.drawIcon("item:minecraft:stone", new Rect(4, 4, 16, 16), 0xff999999);
        c.pushClip(new Rect(10, 10, 100, 100));
        c.pushClip(new Rect(50, 20, 100, 50));
        assertEquals(2, c.clipDepth());
        assertEquals(new Rect(50, 20, 60, 50), c.currentClip().orElseThrow());
        c.pushTranslate(5, 7);
        c.fillRect(new Rect(1, 1, 10, 10), 0xff010203);
        c.drawLine(0, 0, 10, 5, 0xffabcdef, 2);
        c.pushTranslate(1, 2);
        c.drawText("x", new Rect(0, 0, 20, 10), new TextStyle(1, 0xff123456, false, TextAlign.LEFT));
        c.pop(); c.pop(); c.popClip(); c.popClip();
        assertEquals(0, c.clipDepth());
        List<DrawOp> ops = c.ops();
        assertEquals(DrawOp.DrawOpKind.FILL_RECT, ops.get(0).kind()); assertEquals(480.0, ops.get(0).rect().w());
        DrawOp moved = ops.stream().filter(o -> o.kind() == DrawOp.DrawOpKind.FILL_RECT && o.rect().w() == 10.0).findFirst().orElseThrow();
        assertEquals(6.0, moved.rect().x()); assertEquals(8.0, moved.rect().y());
        DrawOp line = ops.stream().filter(o -> o.kind() == DrawOp.DrawOpKind.LINE).findFirst().orElseThrow();
        assertEquals(5.0, line.rect().x()); assertEquals(7.0, line.rect().y()); assertEquals(15.0, line.secondary().x()); assertEquals(12.0, line.secondary().y());
        DrawOp text = ops.stream().filter(o -> o.kind() == DrawOp.DrawOpKind.TEXT).findFirst().orElseThrow();
        assertEquals(6.0, text.rect().x()); assertEquals(9.0, text.rect().y());
        DrawList list = c.finish();
        assertTrue(list.size() >= 10); assertEquals(c.ops(), list.ops());
        assertThrows(UnsupportedOperationException.class, () -> list.ops().add(ops.get(0)));
        assertTrue(list.bounds().w() > 0 && list.bounds().h() > 0);
        assertEquals(List.of(DrawOp.DrawOpKind.PUSH_CLIP, DrawOp.DrawOpKind.PUSH_CLIP, DrawOp.DrawOpKind.POP_CLIP, DrawOp.DrawOpKind.POP_CLIP),
                ops.stream().filter(o -> o.kind() == DrawOp.DrawOpKind.PUSH_CLIP || o.kind() == DrawOp.DrawOpKind.POP_CLIP).map(DrawOp::kind).toList());
    }

    @Test void invalidGeometryAndWidthsAreIgnoredOrClampedWithMarkers() {
        Canvas2D c = new Canvas2D(100, 100);
        c.fillRect(new Rect(0, 0, 0, 10), 1);
        c.fillRect(new Rect(Double.NaN, 0, 10, 10), 1);
        c.strokeRect(new Rect(0, 0, 10, 10), 1, -3);
        c.fillRoundRect(new Rect(0, 0, 10, 10), 1, Double.NaN);
        c.drawLine(0, 0, Double.POSITIVE_INFINITY, 1, 1, 1);
        c.drawIcon("x", new Rect(0, 0, -1, 5), 1);
        c.popClip(); c.pop();
        assertEquals(2, c.ops().size());
        assertEquals(0.0, c.ops().get(0).strokeWidth());
        assertEquals(0.0, c.ops().get(1).radius());
        assertTrue(c.invalidOps().size() >= 7);
        assertThrows(UnsupportedOperationException.class, () -> c.invalidOps().add("x"));
        DrawList empty = new DrawList(new ArrayList<>());
        assertTrue(empty.isEmpty()); assertEquals(new Rect(0, 0, 0, 0), empty.bounds());
    }
}
