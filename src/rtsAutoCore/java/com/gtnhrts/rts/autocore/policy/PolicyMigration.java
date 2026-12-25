package com.gtnhrts.rts.autocore.policy;

import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.Json;

/** Data-version gate; only v1 exists. Newer payloads are quarantined, never guessed or downgraded. */
public final class PolicyMigration {
    public static final int CURRENT_DATA_VERSION = 1;
    private final PolicyCodec codec = new PolicyCodec();

    public static final class VersionException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String code;

        public VersionException(String code) {
            super(code);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    public Json migrate(int fromVersion, Json payload) {
        if (payload == null) throw new DataCodecException("$", "payload required");
        if (fromVersion > CURRENT_DATA_VERSION) throw new VersionException(PolicyCodes.DATA_TOO_NEW);
        if (fromVersion < 1) throw new VersionException("RTS-DATA-001");
        return payload;
    }

    public PolicyRules decode(int dataVersion, DecodeContext context, Json payload) {
        Json migrated = migrate(dataVersion, payload);
        return codec.decode(context, migrated);
    }

    /** Reserved hook for a future released v2 schema; this release intentionally has no v2. */
    public Json migrateV1ToV2(Json v1) {
        throw new VersionException("RTS-DATA-003");
    }
}
