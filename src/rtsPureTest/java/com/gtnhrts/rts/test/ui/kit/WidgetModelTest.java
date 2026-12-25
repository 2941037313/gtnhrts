package com.gtnhrts.rts.test.ui.kit;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.runtime.ScrollState;
import com.gtnhrts.rts.ui.core.theme.DefaultThemes;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.canvas.DrawOp;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import com.gtnhrts.rts.ui.kit.widget.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class WidgetModelTest {
    @Test void textInputUsesCodePointBoundariesSelectionAndDisplayOnlyPreedit() {
        TextInputModel m = new TextInputModel("A😀中", 5, false, "placeholder");
        assertEquals(3, m.codePointLength()); assertEquals(4, m.caret());
        m.setPreedit("か"); m.setComposing(true);
        assertEquals("A😀中", m.text()); assertEquals(3, m.codePointLength());
        assertTrue(m.insert("B")); assertEquals("A😀中B", m.text()); assertEquals(4, m.codePointLength());
        assertEquals("か", m.commitPreedit()); assertFalse(m.composing()); assertEquals("", m.preedit()); assertEquals("A😀中B", m.text());
        assertTrue(m.backspace()); assertEquals("A😀中", m.text());
        assertTrue(m.backspace()); assertEquals("A😀", m.text()); assertEquals(3, m.caret());
        m.moveCaret(-1); assertEquals(1, m.caret()); assertTrue(m.backspace()); assertEquals("😀", m.text());
        m = new TextInputModel(3, false, "");
        assertTrue(m.insert("中文😀a")); assertEquals("中文😀", m.text()); assertEquals(3, m.codePointLength());
        assertFalse(m.insert("x")); m.moveCaret(-1); assertEquals(2, m.caret());
        assertTrue(m.backspace()); assertEquals("中😀", m.text());
        m.select(0, 1); assertTrue(m.hasSelection()); assertEquals("中", m.selectedText());
        assertTrue(m.insert("x")); assertEquals("x😀", m.text()); assertEquals(2, m.codePointLength());
        m.select(0, 2); assertEquals(0, m.moveCaret(-1)); assertFalse(m.hasSelection());
        m.selectAll(); assertTrue(m.deleteSelection()); assertEquals("", m.text()); assertFalse(m.deleteSelection());
        m = new TextInputModel(1, true, "p"); assertTrue(m.insert("a")); assertFalse(m.insert("b"));
        m.setPreedit("か"); assertTrue(m.composing() == false); assertTrue(m.insert("b") == false);
        m.cancelPreedit(); assertEquals("", m.preedit());
        m.setComposing(true); assertTrue(m.composing()); m.setPreedit("x"); assertEquals("a", m.text());
        m.cancelPreedit(); assertFalse(m.composing()); assertFalse(m.insert("b")); assertEquals("a", m.text());
        assertTrue(m.backspace()); assertTrue(m.insert("b")); assertEquals("b", m.text());
    }

    @Test void largeListOnlyVisibleRangeIsLaidOutAndItsThemeRolesArePainted() {
        List<ListModel.Item> items = new ArrayList<>();
        for (int i = 0; i < 1000; i++) items.add(new ListModel.Item("i" + i, "Row " + i, i != 502));
        ListModel model = new ListModel(items, "i500", "i501", 20.0, 2);
        ScrollState scroll = new ScrollState(new PageId("home"), "list", 10000, 19900, 100, 20000);
        ListModel.VisibleRange range = model.visibleRange(scroll, 100.0);
        assertEquals(498, range.startIndex()); assertEquals(507, range.endExclusive()); assertEquals(9, range.count());
        assertTrue(range.contains(500)); assertFalse(range.contains(497)); assertFalse(range.contains(507));
        assertEquals(9, model.visibleItems(scroll, 100.0).size());
        assertTrue(model.visibleRange(scroll, 0.0).isEmpty()); assertTrue(new ListModel(List.of(), "", "", 20, 2).visibleRange(scroll, 100).isEmpty());
        ThemeStyle style = ThemeStyle.of(DefaultThemes.defaultTokens());
        Canvas2D c = new Canvas2D(300, 200);
        ListPainter.paint(c, model, scroll, new Rect(0, 0, 200, 100), style, TextLayoutTest.M, "empty");
        List<String> texts = c.ops().stream().filter(o -> o.kind() == DrawOp.DrawOpKind.TEXT).map(DrawOp::text).toList();
        assertEquals(9, texts.size()); assertTrue(texts.stream().allMatch(t -> t.startsWith("Row "))); assertFalse(texts.contains("Row 1"));
        assertTrue(c.ops().stream().anyMatch(o -> o.kind() == DrawOp.DrawOpKind.TEXT && o.text().equals("Row 502") && o.color() == style.argb("text.muted")));
        assertTrue(c.ops().stream().anyMatch(o -> o.kind() == DrawOp.DrawOpKind.STROKE_RECT && o.color() == style.argb("focus")));
        Canvas2D empty = new Canvas2D(300, 200);
        ListPainter.paint(empty, new ListModel(List.of(), "", "", 20, 2), scroll, new Rect(0,0,200,100), style, TextLayoutTest.M, "Nothing here");
        assertTrue(empty.ops().stream().anyMatch(o -> o.kind() == DrawOp.DrawOpKind.TEXT && o.text().equals("Nothing here") && o.color() == style.argb("text.muted")));
    }

    @Test void scrollbarGeometryDragWheelClampAndSmallContent() {
        ThemeStyle style = ThemeStyle.of(DefaultThemes.defaultTokens());
        Scrollbar sb = new Scrollbar(style);
        assertTrue(sb.minThumb() >= style.metric("spacing") * 2.0d);
        Rect track = new Rect(0, 0, 10, 100);
        Rect top = sb.thumbRect(track, 1000, 100, 0);
        assertEquals(0.0, top.y(), 1e-9); assertTrue(top.h() >= sb.minThumb()); assertEquals(10.0, top.h(), 1e-9);
        Rect bottom = sb.thumbRect(track, 1000, 100, 900);
        assertEquals(100.0, bottom.y() + bottom.h(), 1e-9); assertTrue(bottom.y() >= track.y()); assertTrue(bottom.y() + bottom.h() <= track.y() + track.h() + 1e-9);
        assertEquals(10.0, bottom.h(), 1e-9);
        assertEquals(900.0, sb.offsetForDrag(99999, track, 1000, 100), 1e-9);
        assertEquals(0.0, sb.offsetForDrag(-99999, track, 1000, 100), 1e-9);
        assertEquals(900.0, sb.scrollByWheel(950, 100, 1000, 100), 1e-9);
        assertEquals(0.0, sb.scrollByWheel(10, -100, 1000, 100), 1e-9);
        Rect full = sb.thumbRect(track, 50, 100, 999);
        assertEquals(track, full); assertEquals(0.0, sb.offsetForDrag(50, track, 50, 100), 1e-9);
        assertEquals(0.0, Scrollbar.maxOffset(50, 100), 1e-9);
        assertEquals(new Rect(0,0,0,0), sb.thumbRect(null, 100, 10, 0));
    }
}
