package com.gtnhrts.rts.api.ledger;

import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

public record ReservationId(UUID value) {

    public ReservationId {
        Objects.requireNonNull(value, "value");
    }

    public static ReservationId of(UUID value) {
        return new ReservationId(value);
    }

    public static ReservationId parse(String text) {
        Objects.requireNonNull(text, "text");
        if (!text.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            throw new IllegalArgumentException("ReservationId must be a standard 8-4-4-4-12 UUID");
        }
        return new ReservationId(UUID.fromString(text));
    }

    public String canonical() {
        return value.toString().toLowerCase(Locale.ROOT);
    }
}
