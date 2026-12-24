package com.gtnhrts.rts.api.data;

import java.util.Objects;

/** Typed envelope returned by codecs/storage; checksum covers canonical payload JSON bytes. */
public record DataEnvelope<T>(
        int formatVersion,
        int dataVersion,
        String kind,
        String scope,
        String writtenAt,
        String checksum,
        T payload) {

    public DataEnvelope {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(writtenAt, "writtenAt");
        Objects.requireNonNull(checksum, "checksum");
        Objects.requireNonNull(payload, "payload");
    }
}
