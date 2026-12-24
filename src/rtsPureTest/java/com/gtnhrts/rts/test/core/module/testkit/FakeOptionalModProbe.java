package com.gtnhrts.rts.test.core.module.testkit;

import com.gtnhrts.rts.core.module.registry.OptionalModProbe;
import java.util.LinkedHashMap;
import java.util.Map;

/** Deterministic optional mod probe; mismatches are represented by a detail containing "incompatible". */
public final class FakeOptionalModProbe implements OptionalModProbe {

    private final Map<String, ProbeResult> results = new LinkedHashMap<>();

    public FakeOptionalModProbe present(String id, String version) {
        results.put(id, ProbeResult.present(version));
        return this;
    }

    public FakeOptionalModProbe missing(String id) {
        results.put(id, ProbeResult.absent("missing"));
        return this;
    }

    public FakeOptionalModProbe incompatible(String id, String detail) {
        results.put(id, new ProbeResult(true, detail));
        return this;
    }

    @Override
    public ProbeResult probe(String modId) {
        ProbeResult result = results.get(modId);
        return result != null ? result : ProbeResult.absent("not-detected");
    }
}
