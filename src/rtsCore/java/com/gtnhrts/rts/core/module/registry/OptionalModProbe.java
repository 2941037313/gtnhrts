package com.gtnhrts.rts.core.module.registry;

/** Platform probe for optional mods; P014 injects the real implementation, tests use a fake. */
@FunctionalInterface
public interface OptionalModProbe {

    ProbeResult probe(String modId);

    /** Result of probing one optional mod. */
    record ProbeResult(boolean present, String versionDetail) {

        public static ProbeResult absent(String detail) {
            return new ProbeResult(false, detail == null ? "" : detail);
        }

        public static ProbeResult present(String version) {
            return new ProbeResult(true, version == null ? "" : version);
        }
    }
}
