package com.gtnhrts.rts.test.store.testkit;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/** Strict small payload codec used by storage tests. */
public record TestCodec(int dataVersion) implements Codec<TestCodec.Doc> {
    public record Doc(String name, int count) {}
    public static final TestCodec V1 = new TestCodec(1);

    public TestCodec {
        if (dataVersion < 1) {
            throw new IllegalArgumentException("version");
        }
    }

    @Override
    public Json encode(EncodeContext ctx, Doc value) {
        Map<String, Json> fields = new LinkedHashMap<>();
        fields.put("name", new Json.Str(value.name()));
        fields.put("count", new Json.Num(BigDecimal.valueOf(value.count())));
        return new Json.Obj(fields);
    }

    @Override
    public Doc decode(DecodeContext ctx, Json json) {
        if (!(json instanceof Json.Obj obj)) {
            throw new DataCodecException("$", "object required");
        }
        for (String key : obj.fields().keySet()) {
            if (!key.equals("name") && !key.equals("count")) {
                throw new DataCodecException("$." + key, "unknown field");
            }
        }
        if (!(obj.fields().get("name") instanceof Json.Str name)) {
            throw new DataCodecException("$.name", "string required");
        }
        if (!(obj.fields().get("count") instanceof Json.Num number)) {
            throw new DataCodecException("$.count", "number required");
        }
        try {
            return new Doc(name.value(), number.value().intValueExact());
        } catch (ArithmeticException invalid) {
            throw new DataCodecException("$.count", "integer required");
        }
    }
}
