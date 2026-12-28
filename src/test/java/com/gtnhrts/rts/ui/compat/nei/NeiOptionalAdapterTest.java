package com.gtnhrts.rts.ui.compat.nei;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The optional Forge-side reader must degrade cleanly when NEI is not running (headless test).
 * It is loaded by name because R2 test sources may only import com.gtnhrts.rts.* (P016 rule);
 * the class lives in the main-forge adapter package and is not a test compile dependency.
 */
final class NeiOptionalAdapterTest {
    private static final String READER = "com.gtnhrts.forge.compat.nei.NeiBookmarkReader";

    private static NeiFavorites.Snapshot readWithoutLiveNei() throws Exception {
        Class<?> readerType = Class.forName(READER);
        Object reader = readerType.getDeclaredConstructor().newInstance();
        assertTrue(reader instanceof NeiFavorites.ReadPort);
        return (NeiFavorites.Snapshot) readerType.getMethod("read").invoke(reader);
    }

    @Test
    void bookmarkReaderWithoutLiveNeiReturnsExplicitNonReadySnapshot() throws Exception {
        NeiFavorites.Snapshot snapshot = readWithoutLiveNei();
        assertNotNull(snapshot);
        assertFalse(snapshot.readable(), "no live NEI bookmark panel exists in a headless JVM");
        assertTrue(snapshot.status() == NeiFavorites.SourceStatus.UNAVAILABLE
                || snapshot.status() == NeiFavorites.SourceStatus.UNREADABLE);
        assertFalse(snapshot.detailCode().isBlank());
    }

    @Test
    void bridgeAssembledFromOptionalReaderStillTreatsNeiUnavailableAsFallback() throws Exception {
        Class<?> readerType = Class.forName(READER);
        NeiFavorites.ReadPort reader = (NeiFavorites.ReadPort) readerType.getDeclaredConstructor().newInstance();
        NeiBridge absent = new NeiBridge(() -> NeiBridge.Detection.absent(), null,
                new NeiFavorites(reader), null);
        assertFalse(absent.available());
        NeiFavorites.Snapshot snapshot = absent.readFavorites();
        assertTrue(snapshot.status() == NeiFavorites.SourceStatus.UNAVAILABLE);
        assertFalse(snapshot.readable());
    }
}
