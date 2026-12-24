package com.gtnhrts.rts.test.store;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.core.store.EnvelopeCodec;
import com.gtnhrts.rts.test.store.testkit.TestCodec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class CodecStrictTest {
    @Test
    void unknownFieldsPathsAndDepthLimitsFailWithStableCodes() throws Exception {
        var fx = DataEnvelopeChecksumTest.fixture();
        DataKey key = new DataKey(DataEnvelopeChecksumTest.SOLO, DataKey.NO_DIMENSION, "queue", "strict");
        Path target = ScopePaths.data(fx.root(), key);
        Files.createDirectories(target.getParent());
        Codec<TestCodec.Doc> extra = new Codec<>() {
            @Override public int dataVersion() { return 1; }
            @Override public Json encode(EncodeContext ctx, TestCodec.Doc v) {
                Map<String, Json> f = new LinkedHashMap<>();
                f.put("name", new Json.Str(v.name()));
                f.put("count", new Json.Num(BigDecimal.valueOf(v.count())));
                f.put("extra", new Json.Bool(true));
                return new Json.Obj(f);
            }
            @Override public TestCodec.Doc decode(DecodeContext ctx, Json json) { return TestCodec.V1.decode(ctx, json); }
        };
        Files.write(target, EnvelopeCodec.encode(extra, "queue", ScopeKey.of(DataEnvelopeChecksumTest.SOLO).value(),
                new TestCodec.Doc("x", 1), "2026-12-23T15:20:00Z"));
        DataStoreException ex = assertThrows(DataStoreException.class,
                () -> fx.store().handle(key, TestCodec.V1).load());
        assertEquals("RTS-DATA-001", ex.code());
        assertEquals("$.extra", ex.fields().get("field"));

        DataKey deep = new DataKey(DataEnvelopeChecksumTest.SOLO, DataKey.NO_DIMENSION, "queue", "deep");
        Codec<TestCodec.Doc> nested = new Codec<>() {
            @Override public int dataVersion() { return 1; }
            @Override public Json encode(EncodeContext ctx, TestCodec.Doc v) {
                Json node = new Json.Nil();
                for (int i = 0; i < 40; i++) node = new Json.Arr(List.of(node));
                return node;
            }
            @Override public TestCodec.Doc decode(DecodeContext ctx, Json json) { return new TestCodec.Doc("x", 1); }
        };
        assertEquals("RTS-DATA-003", assertThrows(DataStoreException.class,
                () -> fx.store().handle(deep, nested).save(new TestCodec.Doc("x", 1), null)).code());
        assertFalse(fx.files().exists(ScopePaths.data(fx.root(), deep)));
    }
}
