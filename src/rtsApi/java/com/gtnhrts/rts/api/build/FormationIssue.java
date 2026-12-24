package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/**
 * Formation diagnostic with a frozen {@code RTS-BLD-012/013/014} code and the world cell it concerns.
 */
public record FormationIssue(String code, GridPos worldPos, String detail) {

    public FormationIssue {
        Objects.requireNonNull(code, "code");
        if (code.isEmpty()) {
            throw new IllegalArgumentException("issue code must not be empty");
        }
        Objects.requireNonNull(worldPos, "worldPos");
        Objects.requireNonNull(detail, "detail");
    }
}
