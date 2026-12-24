package com.gtnhrts.rts.api.ext;

import com.gtnhrts.rts.api.module.ModuleId;
import java.util.Objects;

public record Contribution<T>(ExtensionPoint<T> point, ModuleId owner, T value, int priority) {

    public Contribution {
        Objects.requireNonNull(point, "point");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(value, "value");
    }
}
