package com.gtnhrts.rts.autocore.recipe.favorite;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.core.store.CanonicalJson;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * P009 strict codec for one favorite list. The payload is versioned independently from the
 * P009 envelope; too-new entry/list versions map to {@code RTS-DATA-002}, strict shape failures to
 * {@code DataCodecException} paths, and payload-size breaches to {@code RTS-DATA-003}.
 */
public final class FavoriteCodec implements Codec<FavoriteList> {

    public static final int DATA_VERSION = 1;
    public static final String KIND = "recipe-favorite";
    private static final FavoriteLimits LIMITS = FavoriteLimits.DEFAULT;

    @Override
    public int dataVersion() {
        return DATA_VERSION;
    }

    @Override
    public Json encode(EncodeContext ctx, FavoriteList value) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(value, "value");
        if (!KIND.equals(ctx.kind())) {
            throw new DataCodecException("$.kind", "unexpected kind");
        }
        if (value.entries().size() > LIMITS.maxEntries()) {
            throw new DataStoreException("RTS-DATA-003", "rts.core.data.diag.limit",
                    Map.of("field", "entries"));
        }
        for (int index = 0; index < value.entries().size(); index++) {
            FavoriteEntry entry = value.entries().get(index);
            if (!ctx.scope().equals(entry.ownerScope())) {
                throw new DataCodecException("$.entries[" + index + "].ownerScope", "scope mismatch");
            }
            try {
                FavoriteRules.requireWithinLimits(entry, LIMITS);
            } catch (FavoriteException limit) {
                throw new DataCodecException("$.entries[" + index + "]", "entry exceeds limits");
            }
        }
        Json.Obj payload = FavoriteJson.encodeList(value);
        if (CanonicalJson.bytes(payload).length > LIMITS.maxBytes()) {
            throw new DataStoreException("RTS-DATA-003", "rts.core.data.diag.limit",
                    Map.of("field", "payload"));
        }
        return payload;
    }

    @Override
    public FavoriteList decode(DecodeContext ctx, Json json) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(json, "json");
        if (!KIND.equals(ctx.kind())) {
            throw new DataCodecException("$.kind", "unexpected kind");
        }
        if (!(json instanceof Json.Obj object)) {
            throw new DataCodecException("$", "expected object");
        }
        Integer version = FavoriteJson.peekInt(object, "formatVersion");
        if (version != null && version > FavoriteList.CURRENT_FORMAT_VERSION) {
            throw new DataStoreException("RTS-DATA-002", "rts.core.data.diag.tooNew",
                    Map.of("formatVersion", String.valueOf(version)));
        }
        try {
            byte[] bytes = CanonicalJson.bytes(json);
            if (bytes.length > LIMITS.maxBytes()) {
                throw new DataStoreException("RTS-DATA-003", "rts.core.data.diag.limit",
                        Map.of("field", "payload"));
            }
            FavoriteList list = FavoriteJson.decodeList(json, "$");
            if (list.entries().size() > LIMITS.maxEntries()) {
                throw new DataStoreException("RTS-DATA-003", "rts.core.data.diag.limit",
                        Map.of("field", "entries"));
            }
            for (int index = 0; index < list.entries().size(); index++) {
                FavoriteEntry entry = list.entries().get(index);
                if (!ctx.scope().equals(entry.ownerScope())) {
                    throw new DataCodecException("$.entries[" + index + "].ownerScope",
                            "scope mismatch");
                }
                try {
                    FavoriteRules.requireWithinLimits(entry, LIMITS);
                } catch (FavoriteException limit) {
                    throw new DataCodecException("$.entries[" + index + "]", "entry exceeds limits");
                }
            }
            return list;
        } catch (FavoriteJson.TooNewException tooNew) {
            throw new DataStoreException("RTS-DATA-002", "rts.core.data.diag.tooNew",
                    Map.of("formatVersion", String.valueOf(FavoriteList.CURRENT_FORMAT_VERSION + 1)));
        } catch (FavoriteJson.DecodeFailure invalid) {
            throw new DataCodecException(invalid.path, "invalid favorites payload");
        } catch (FavoriteException invalid) {
            if (FavoriteCodes.FORMAT_TOO_NEW.equals(invalid.code())) {
                throw new DataStoreException("RTS-DATA-002", "rts.core.data.diag.tooNew",
                        Map.of("formatVersion", String.valueOf(FavoriteList.CURRENT_FORMAT_VERSION + 1)));
            }
            throw new DataCodecException("$", "invalid favorites payload");
        } catch (DataStoreException failure) {
            throw failure;
        } catch (DataCodecException failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            throw new DataCodecException("$", "invalid favorites payload");
        }
    }
}
