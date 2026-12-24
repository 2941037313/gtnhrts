package com.gtnhrts.rts.api.data;

public interface Codec<T> {

    int dataVersion();

    Json encode(EncodeContext ctx, T value);

    T decode(DecodeContext ctx, Json json);
}
