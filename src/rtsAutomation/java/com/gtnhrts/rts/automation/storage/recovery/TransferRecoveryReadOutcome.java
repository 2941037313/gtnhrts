package com.gtnhrts.rts.automation.storage.recovery;

import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.automation.interact.diag.WindowEvidence;
import java.util.Objects;

/** Non-blocking result of one read-only endpoint observation attempt. */
public record TransferRecoveryReadOutcome(TransferRecoveryReadStatus status, StorageSnapshot snapshot,
        String reasonCode, String sessionId, WindowEvidence evidence, String messageKey) {
    private static final String PREFIX = "rts.automation.storage.recovery.";
    public TransferRecoveryReadOutcome {
        Objects.requireNonNull(status, "status");
        if (status == TransferRecoveryReadStatus.READ && snapshot == null) throw new IllegalArgumentException("READ needs snapshot");
        if (status != TransferRecoveryReadStatus.READ && snapshot != null) throw new IllegalArgumentException("only READ carries snapshot");
        if (reasonCode != null && !reasonCode.matches("RTS-(RES|INT|CORE)-[0-9]{3}")) throw new IllegalArgumentException("reasonCode");
        sessionId = sessionId == null ? "" : sessionId;
        if (sessionId.length() > 128 || sessionId.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("sessionId");
        if (messageKey != null && (!messageKey.startsWith(PREFIX) || messageKey.length() > 128)) throw new IllegalArgumentException("messageKey");
    }
    public static TransferRecoveryReadOutcome pending() {
        return new TransferRecoveryReadOutcome(TransferRecoveryReadStatus.PENDING, null, null, "", null, null);
    }
    public static TransferRecoveryReadOutcome read(StorageSnapshot snapshot, String sessionId) {
        return new TransferRecoveryReadOutcome(TransferRecoveryReadStatus.READ, snapshot, null, sessionId, null, null);
    }
    public static TransferRecoveryReadOutcome failure(TransferRecoveryReadStatus status, String reasonCode, String sessionId,
            WindowEvidence evidence, String messageKey) {
        return new TransferRecoveryReadOutcome(status, null, reasonCode, sessionId, evidence, messageKey);
    }
}
