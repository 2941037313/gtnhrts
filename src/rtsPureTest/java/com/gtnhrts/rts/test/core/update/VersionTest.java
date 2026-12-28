package com.gtnhrts.rts.test.core.update;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.core.update.Version;
import com.gtnhrts.rts.core.update.VersionRange;
import org.junit.jupiter.api.Test;
final class VersionTest {
    @Test void integerComparisonIsNotLexicographic() {
        assertTrue(Version.parse("0.1.15.9").compareTo(Version.parse("0.1.15.10")) < 0);
        assertTrue(Version.parse("0.1.15.10").compareTo(Version.parse("0.2.0.0")) < 0);
        assertTrue(Version.parse("0.2.0.0").compareTo(Version.parse("0.2.0.0")) == 0);
        assertTrue(Version.parse("1.0.0.0").compareTo(Version.parse("0.99.99.99")) > 0);
    }
    @Test void tagsAndShortFormNormalizeToFourParts() {
        assertEquals("0.1.15.0", Version.parse("v0.1.15").canonical());
        assertEquals("0.2.0.0", Version.parse("0.2.0.0").canonical());
        assertEquals(Version.parse("0.1.15"), Version.parse("v0.1.15.0"));
    }
    @Test void malformedVersionsAreRejected() {
        for (String bad : new String[]{"", "v", "0.1", "0.1.2.3.4", "-1.0.0.0", "a.b.c.d", "0.1.15.99999999999", "vv0.1.15"}) {
            assertThrows(RuntimeException.class, () -> Version.parse(bad), bad);
        }
    }
    @Test void rangeIsHalfOpenAndValidated() {
        VersionRange range = new VersionRange(Version.parse("0.1.0.0"), Version.parse("0.3.0.0"));
        assertTrue(range.contains(Version.parse("0.1.0.0")));
        assertTrue(range.contains(Version.parse("0.2.9.9")));
        assertFalse(range.contains(Version.parse("0.3.0.0")));
        assertFalse(range.contains(Version.parse("0.0.9.9")));
        assertEquals("0.1.0.0..0.3.0.0", VersionRange.parse("0.1.0..0.3.0.0").canonical());
        assertThrows(IllegalArgumentException.class, () -> new VersionRange(Version.parse("0.3.0.0"), Version.parse("0.3.0.0")));
    }
}
