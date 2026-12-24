package com.gtnhrts.rts.testkit;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class McTestKitTest {
    @Test
    void gameDirLayoutStaysInsideProvidedTempRoot(@TempDir Path temp) throws Exception {
        Path game = McTestKit.gameDir(temp.resolve("case"));
        assertEquals(temp.resolve("case"), game);
        assertTrue(Files.isDirectory(game.resolve("config/gtnhrts/r2")));
        assertTrue(Files.isDirectory(game.resolve("config/gtnhrts")));
        assertTrue(Files.isDirectory(game.resolve("logs/gtnhrts-r2")));
        assertFalse(Files.exists(temp.resolve("saves")));
    }
    @Test
    void clockIsDeterministicAndMonotonic() {
        McTestClock clock = new McTestClock(10_000L);
        clock.advanceMillis(500L);
        clock.advanceWallMillis(-1000L);
        assertEquals(9_500L, clock.epochMillis());
        assertEquals(500_000_000L, clock.monotonicNanos());
        clock.advanceNanos(25L);
        assertEquals(500_000_025L, clock.monotonicNanos());
        assertEquals(java.time.ZoneOffset.UTC, clock.getZone());
        assertSame(clock, clock.withZone(java.time.ZoneId.of("Asia/Shanghai")));
    }
}
