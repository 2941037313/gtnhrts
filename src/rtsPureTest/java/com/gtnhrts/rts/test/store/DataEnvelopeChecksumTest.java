package com.gtnhrts.rts.test.store;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.test.store.testkit.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class DataEnvelopeChecksumTest {
    static final Instant NOW = Instant.parse("2026-12-23T15:20:00Z");
    static final ScopeId SOLO = ScopeId.solo("World");
    static final ModuleIdPlaceholder MODULE = new ModuleIdPlaceholder();
    static final class ModuleIdPlaceholder {}

    record Fixture(FakeStoreFileOps files, RecordingSink sink, DataRoot root, DataStoreImpl store) {}

    static Fixture fixture() {
        FakeStoreFileOps files = new FakeStoreFileOps();
        RecordingSink sink = new RecordingSink();
        DataRoot root = DataRoot.of(files.root.resolve("game"));
        DataStoreImpl store = new DataStoreImpl(root, new KindRegistry(), files,
                Clock.fixed(NOW, ZoneOffset.UTC), sink, "s1");
        return new Fixture(files, sink, root, store);
    }

    static String hex(byte[] bytes, String algorithm) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(bytes));
    }

    @Test
    void canonicalEnvelopeChecksumMatchesIndependentVectorAndTamperFails() throws Exception {
        byte[] payload = "{\"count\":7,\"name\":\"铜板\"}".getBytes(StandardCharsets.UTF_8);
        String checksum = "sha256:" + hex(payload, "SHA-256");
        byte[] encoded = EnvelopeCodec.encode(TestCodec.V1, "queue", "solo/s_x-00000000",
                new TestCodec.Doc("铜板", 7), "2026-12-23T15:20:00Z");
        String text = new String(encoded, StandardCharsets.UTF_8);
        assertTrue(text.startsWith("{\"checksum\":\"" + checksum + "\","));
        assertTrue(text.contains("\"payload\":{\"count\":7,\"name\":\"铜板\"}"));
        assertEquals(1, count(text, "\"formatVersion\":1"));
        DataEnvelope<TestCodec.Doc> env = EnvelopeCodec.decode(encoded, TestCodec.V1, "queue", "solo/s_x-00000000");
        assertEquals(new TestCodec.Doc("铜板", 7), env.payload());
        assertEquals(checksum, env.checksum());
        byte[] tampered = text.replace("\"铜板\"", "\"坏板\"").getBytes(StandardCharsets.UTF_8);
        DataStoreException ex = assertThrows(DataStoreException.class,
                () -> EnvelopeCodec.decode(tampered, TestCodec.V1, "queue", "solo/s_x-00000000"));
        assertEquals("RTS-DATA-001", ex.code());
        byte[] bom = ("\uFEFF" + text).getBytes(StandardCharsets.UTF_8);
        assertEquals("RTS-DATA-001", assertThrows(DataStoreException.class,
                () -> EnvelopeCodec.decode(bom, TestCodec.V1, "queue", "solo/s_x-00000000")).code());
    }

    private static int count(String text, String token) {
        int count = 0;
        for (int i = text.indexOf(token); i >= 0; i = text.indexOf(token, i + 1)) {
            count++;
        }
        return count;
    }
}
