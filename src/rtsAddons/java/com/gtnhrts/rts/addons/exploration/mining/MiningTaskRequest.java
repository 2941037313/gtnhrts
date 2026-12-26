package com.gtnhrts.rts.addons.exploration.mining;

import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.storage.StorageId;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Strict task-parameter projection. Only the four documented keys are accepted; seed/prediction
 * ids and unknown keys are rejected before any task or action exists.
 */
public record MiningTaskRequest(String depositId, int dimension, int maxOreBlocks, StorageId returnStorage,
        MiningPolicy policy) {
    public static final String KEY_DEPOSIT_ID = "depositId";
    public static final String KEY_DIMENSION = "dimension";
    public static final String KEY_MAX_ORE_BLOCKS = "maxOreBlocks";
    public static final String KEY_RETURN_STORAGE = "returnStorage";
    public static final Set<String> ALLOWED_KEYS = Set.of(KEY_DEPOSIT_ID, KEY_DIMENSION, KEY_MAX_ORE_BLOCKS,
            KEY_RETURN_STORAGE);

    public MiningTaskRequest {
        Objects.requireNonNull(depositId, "depositId");
        if (depositId.isBlank() || depositId.length() > 160) throw new IllegalArgumentException("depositId invalid");
        Objects.requireNonNull(returnStorage, "returnStorage");
        Objects.requireNonNull(policy, "policy");
        if (maxOreBlocks < 1 || maxOreBlocks > policy.maxOreBlocks()) {
            throw new IllegalArgumentException("maxOreBlocks must be within 1..policy.maxOreBlocks");
        }
    }

    public static MiningTaskRequest decode(TaskSpec spec) {
        return decode(spec, MiningPolicy.standard());
    }

    public static MiningTaskRequest decode(TaskSpec spec, MiningPolicy policy) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(policy, "policy");
        Map<String, String> params = spec.params();
        for (String key : params.keySet()) {
            if (!ALLOWED_KEYS.contains(key)) {
                throw new IllegalArgumentException("unknown or forbidden mining parameter: " + key);
            }
            String lower = key.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("seed") || lower.contains("predict") || lower.contains("model")) {
                throw new IllegalArgumentException("prediction/seed parameters are forbidden");
            }
        }
        for (String required : ALLOWED_KEYS) {
            if (!params.containsKey(required)) throw new IllegalArgumentException("missing mining parameter: " + required);
        }
        String depositId = params.get(KEY_DEPOSIT_ID);
        if (depositId.isBlank() || depositId.length() > 160) throw new IllegalArgumentException("depositId invalid");
        int dimension;
        int maxOreBlocks;
        try {
            dimension = Integer.parseInt(params.get(KEY_DIMENSION));
            maxOreBlocks = Integer.parseInt(params.get(KEY_MAX_ORE_BLOCKS));
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("invalid numeric mining parameter");
        }
        if (maxOreBlocks < 1 || maxOreBlocks > policy.maxOreBlocks()) {
            throw new IllegalArgumentException("maxOreBlocks out of range");
        }
        String storage = params.get(KEY_RETURN_STORAGE);
        if (storage.isBlank() || storage.length() > 256 || storage.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("returnStorage invalid");
        }
        StorageId returnStorage;
        try {
            returnStorage = new StorageId(storage);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("returnStorage unparsable");
        }
        return new MiningTaskRequest(depositId, dimension, maxOreBlocks, returnStorage, policy);
    }
}
