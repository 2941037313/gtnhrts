package com.gtnhrts.rts.automation.storage.ae2;

import com.gtnhrts.rts.api.storage.StorageId;
import java.util.Objects;

/**
 * Bound identity: stable storage id derived from world key + server-confirmed grid identity +
 * terminal type, plus the terminal ref used for window checks and a monotonically increasing
 * binding sequence. Terminal position is deliberately not part of the storage id: several item
 * terminals on the same grid share one id and one cached network view.
 */
public record Ae2TerminalIdentity(StorageId storageId, Ae2GridKey grid, Ae2TerminalRef terminal,
        long bindingSeq) {

    public Ae2TerminalIdentity {
        Objects.requireNonNull(storageId, "storageId");
        Objects.requireNonNull(grid, "grid");
        Objects.requireNonNull(terminal, "terminal");
        if (bindingSeq <= 0) {
            throw new IllegalArgumentException("bindingSeq must be > 0");
        }
        StorageId expected = storageIdFor(grid, terminal.terminalType());
        if (!expected.equals(storageId)) {
            throw new IllegalArgumentException("storageId does not match grid/terminal type");
        }
    }

    public static StorageId storageIdFor(Ae2GridKey grid, String terminalType) {
        Objects.requireNonNull(grid, "grid");
        Objects.requireNonNull(terminalType, "terminalType");
        if (terminalType.isEmpty()) {
            throw new IllegalArgumentException("terminalType must not be empty");
        }
        return new StorageId("ae2.terminal:" + grid.worldKey().length() + ":" + grid.worldKey() + ":"
                + grid.gridIdentity().length() + ":" + grid.gridIdentity() + ":" + terminalType.length() + ":"
                + terminalType);
    }
}
