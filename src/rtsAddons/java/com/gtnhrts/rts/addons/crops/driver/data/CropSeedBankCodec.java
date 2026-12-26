package com.gtnhrts.rts.addons.crops.driver.data;

import com.gtnhrts.rts.addons.crops.driver.CropSeedBankView;
import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.core.store.FailurePolicy;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.core.store.KindSpec;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict schemaVersion-1 seed lineage evidence codec; corrupt/too-new is quarantined read-only. */
public final class CropSeedBankCodec implements Codec<CropSeedBankView> {
    public static final int VERSION = 1;
    public static final String KIND = "crops-seedbank";
    public static final String OWNER = "crops";
    private static final Set<String> ROOT = Set.of("schemaVersion", "entries");
    private static final Set<String> ENTRY = Set.of("itemKey", "species", "source", "evidence", "observedAtTick");
    private static final int MAX_ENTRIES = 8192;

    @Override public int dataVersion() { return VERSION; }

    public static KindSpec kindSpec() {
        return new KindSpec(KIND, Set.of(ScopeKind.SOLO, ScopeKind.MULTIPLAYER, ScopeKind.PLAYER, ScopeKind.GLOBAL),
                false, FailurePolicy.QUARANTINE, OWNER, true, 8L * 1024L * 1024L, 2);
    }

    public static void register(KindRegistry registry) {
        registry.register(kindSpec());
    }

    @Override
    public Json encode(EncodeContext ctx, CropSeedBankView value) {
        if (value == null) throw new DataCodecException("value", "seed bank view is null");
        Map<String, Json> root = new LinkedHashMap<>();
        root.put("schemaVersion", num(VERSION));
        List<Json> entries = new ArrayList<>();
        for (CropSeedBankView.SeedEntry entry : value.entries()) {
            Map<String, Json> item = new LinkedHashMap<>();
            item.put("itemKey", new Json.Str(entry.itemKey()));
            item.put("species", new Json.Str(entry.species()));
            item.put("source", new Json.Str(entry.source()));
            item.put("evidence", new Json.Str(entry.evidence()));
            item.put("observedAtTick", num(entry.observedAtTick()));
            entries.add(new Json.Obj(item));
        }
        root.put("entries", new Json.Arr(entries));
        return new Json.Obj(root);
    }

    @Override
    public CropSeedBankView decode(DecodeContext ctx, Json json) {
        Map<String, Json> root = object(json, "root", ROOT);
        if ((int) longNum(root.get("schemaVersion"), "schemaVersion") != VERSION) {
            throw new DataCodecException("schemaVersion", "unsupported or too-new seed bank");
        }
        Json entriesJson = root.get("entries");
        if (!(entriesJson instanceof Json.Arr arr) || arr.items().size() > MAX_ENTRIES) {
            throw new DataCodecException("entries", "expected bounded array");
        }
        List<CropSeedBankView.SeedEntry> entries = new ArrayList<>();
        int index = 0;
        for (Json item : arr.items()) {
            String path = "entries[" + index++ + "]";
            Map<String, Json> entry = object(item, path, ENTRY);
            try {
                entries.add(new CropSeedBankView.SeedEntry(text(entry.get("itemKey"), path + ".itemKey", 256),
                        text(entry.get("species"), path + ".species", 160),
                        text(entry.get("source"), path + ".source", 160),
                        text(entry.get("evidence"), path + ".evidence", 256),
                        longNum(entry.get("observedAtTick"), path + ".observedAtTick")));
            } catch (RuntimeException invalid) {
                if (invalid instanceof DataCodecException codec) throw codec;
                throw new DataCodecException(path, "seed entry invariant failed");
            }
        }
        return new CropSeedBankView(entries);
    }

    private static Json num(long value) { return new Json.Num(BigDecimal.valueOf(value)); }

    private static long longNum(Json json, String path) {
        if (!(json instanceof Json.Num num) || num.value().scale() > 0
                || num.value().compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0
                || num.value().compareTo(BigDecimal.ZERO) < 0) {
            throw new DataCodecException(path, "expected non-negative integer");
        }
        try {
            return num.value().longValueExact();
        } catch (ArithmeticException overflow) {
            throw new DataCodecException(path, "integer out of range");
        }
    }

    private static String text(Json json, String path, int max) {
        if (!(json instanceof Json.Str str) || str.value().isBlank() || str.value().length() > max
                || !str.value().equals(str.value().strip())) {
            throw new DataCodecException(path, "invalid string");
        }
        return str.value();
    }

    private static Map<String, Json> object(Json json, String path, Set<String> keys) {
        if (!(json instanceof Json.Obj obj) || !obj.fields().keySet().equals(keys)) {
            throw new DataCodecException(path, "expected object with exact fields");
        }
        return obj.fields();
    }
}
