package com.gtnhrts.rts.test.store;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.test.store.testkit.TestCodec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class ScopeKeyTest {
    @Test
    void scopeKeysAreDeterministicCanonicalAndDatasetsFailClosed() throws Exception {
        String hash8 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest("gtnhrts-r2/scope/v1\0solo\0My World!".getBytes(StandardCharsets.UTF_8))).substring(0, 8);
        ScopeId solo = ScopeId.solo("My World!");
        assertEquals("solo/s_my-world-" + hash8, ScopeKey.of(solo).value());
        assertEquals(ScopeKey.of(ScopeId.solo("My World!")), ScopeKey.of(solo));
        assertEquals("solo/s_save-00000000".length(), "solo/s_save-00000000".length());
        String text = "Example.COM";
        String h16 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest("gtnhrts-r2/scope/v1\0multi\0example.com:25565".getBytes(StandardCharsets.UTF_8))).substring(0, 16);
        ScopeId multi = ScopeId.multiplayer(text, 25565);
        assertEquals("multi/m_" + h16, ScopeKey.of(multi).value());
        assertEquals(ScopeKind.MULTIPLAYER, multi.kind());
        assertNull(multi.playerId());
        UUID player = UUID.fromString("ABCDEF00-0000-0000-0000-0000000000AA");
        ScopeKey playerKey = ScopeKey.of(solo.player(player));
        assertTrue(playerKey.value().endsWith("/players/abcdef00-0000-0000-0000-0000000000aa"));
        assertEquals(solo.worldKey(), solo.player(player).worldKey());
        assertThrows(IllegalArgumentException.class, () -> ScopeId.global().player(player));
        assertThrows(IllegalArgumentException.class, () -> ScopeId.multiplayer(" ", 1));
        assertThrows(IllegalArgumentException.class, () -> ScopeId.multiplayer("host", 0));
        assertThrows(IllegalArgumentException.class, () -> ScopeId.multiplayer("host", 65536));
        assertEquals("global", ScopeKey.of(ScopeId.global()).value());

        var fx = DataEnvelopeChecksumTest.fixture();
        for (DataKey bad : new DataKey[] {
                new DataKey(solo, DataKey.NO_DIMENSION, "unknown", "x"),
                new DataKey(solo, 0, "queue", "x"),
                new DataKey(solo, DataKey.NO_DIMENSION, "storage-cache", "x"),
                new DataKey(solo, DataKey.NO_DIMENSION, "queue", "../escape"),
                new DataKey(ScopeId.global(), DataKey.NO_DIMENSION, "tasks", "x")}) {
            assertEquals("RTS-DATA-010", assertThrows(DataStoreException.class,
                    () -> fx.store().handle(bad, TestCodec.V1).load()).code());
        }
        DataKey crops = new DataKey(solo, 0, "crops", "field");
        assertTrue(ScopePaths.data(fx.root(), crops, fx.store().kinds().require(crops)).toString().replace('\\', '/')
                .contains("/modules/crops/solo/"));
        assertTrue(ScopePaths.data(fx.root(), crops, fx.store().kinds().require(crops)).toString().replace('\\', '/')
                .endsWith("/d0/crops/field.rtsd"));
    }
}
