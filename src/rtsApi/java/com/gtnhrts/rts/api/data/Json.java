package com.gtnhrts.rts.api.data;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Pure JDK JSON value tree; records are immutable. Canonical encoding lives in core.store. */
public interface Json {

    record Obj(Map<String, Json> fields) implements Json {
        public Obj {
            Objects.requireNonNull(fields, "fields");
            for (Map.Entry<String, Json> entry : fields.entrySet()) {
                Objects.requireNonNull(entry.getKey(), "field key");
                Objects.requireNonNull(entry.getValue(), "field value");
            }
            fields = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(fields));
        }
    }

    record Arr(List<Json> items) implements Json {
        public Arr {
            items = List.copyOf(Objects.requireNonNull(items, "items"));
        }
    }

    record Str(String value) implements Json {
        public Str {
            Objects.requireNonNull(value, "value");
        }
    }

    record Num(BigDecimal value) implements Json {
        public Num {
            Objects.requireNonNull(value, "value");
            value = value.signum() == 0 ? BigDecimal.ZERO : value;
        }
    }

    record Bool(boolean value) implements Json {}

    record Nil() implements Json {}
}
