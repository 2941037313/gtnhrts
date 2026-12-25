package com.gtnhrts.rts.test.ui.kit;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.ui.kit.text.*;
import org.junit.jupiter.api.Test;

class TextLayoutTest {
    static class FixedMeasurer implements TextMeasurer {
        public double charWidth(int cp, double fs) { return (cp < 128 ? 1.0d : 2.0d) * fs; }
        public double width(String text, double fs) {
            if (text == null) return 0.0d; double w = 0.0d;
            for (int i = 0; i < text.length();) { int cp = text.codePointAt(i); i += Character.charCount(cp); w += charWidth(cp, fs); }
            return w;
        }
        public double lineHeight(double fs) { return 10.0d * fs; }
    }
    static final TextMeasurer M = new FixedMeasurer();
    static TextLayout.Result lay(String text, double width, int lines) { return TextLayout.layout(M, text, 1.0d, width, lines, TextAlign.LEFT); }
    static String joined(TextLayout.Result r) { return String.join("|", r.lines().stream().map(TextLayout.Line::text).toList()); }

    @Test void explicitNewlinesWhitespaceAndLatinWordWrap() {
        assertEquals("a b|c", joined(lay("  a   b \n c ", 20, 10)));
        assertEquals("hello|world", joined(lay("hello world", 6, 10)));
        assertEquals("hello world", joined(lay("hello world", 11, 10)));
        assertEquals("hi 你好", joined(lay("  hi   你好  ", 20, 10)));
        assertEquals("", joined(lay("", 100, 2))); assertEquals(0.0, lay("", 100, 2).width());
    }

    @Test void cjkWrapsPerCharacterAndLongTokensHardBreakAtGraphemeBoundaries() {
        assertEquals("你好|世界", joined(lay("你好世界", 4, 10)));
        assertEquals("abc|def|gh", joined(lay("abcdefgh", 3, 10)));
        assertEquals("😀😀|a", joined(lay("😀😀a", 4, 10)));
        TextLayout.Result r = lay("你好世界", 4, 10);
        for (TextLayout.Line line : r.lines()) assertTrue(line.width() <= 4.0d);
        assertEquals(2, r.lines().size()); assertEquals(20.0, r.height());
    }

    @Test void maxLinesEllipsisAlignmentAndInvalidWidthAreClamped() {
        TextLayout.Result cut = lay("abcdefghij", 3, 2);
        assertTrue(cut.truncated()); assertEquals(2, cut.lines().size()); assertEquals("abc", cut.lines().get(0).text());
        assertEquals("d" + TextLayout.ELLIPSIS, cut.lines().get(1).text()); assertTrue(cut.lines().get(1).width() <= 3.0d);
        assertFalse(lay("abc", 10, 2).truncated());
        assertTrue(lay("abcdef", 0, 2).isEmpty()); assertTrue(lay("abcdef", -1, 2).isEmpty());
        TextLayout.Result center = TextLayout.layout(M, "abc", 1.0d, 10.0d, 2, TextAlign.CENTER);
        assertEquals(3.5, center.lines().get(0).x());
        TextLayout.Result right = TextLayout.layout(M, "abc", 1.0d, 10.0d, 2, TextAlign.RIGHT);
        assertEquals(7.0, right.lines().get(0).x());
        assertEquals(3.0, center.width()); assertEquals(10.0, center.height());
    }
}
