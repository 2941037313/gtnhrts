package com.gtnhrts.rts.automation.storage.registry.fakes;

import com.gtnhrts.rts.api.storage.StorageProvider;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.Objects;
import java.util.function.Function;

/** In-memory read-only provider double with call counters and injectable failures. */
public final class FakeStorageProvider implements StorageProvider {

    public final String providerId;
    public Function<StorageRef, StorageSnapshot> reader = ref -> null;
    public Throwable failure;
    public boolean supports = true;
    public int readCount;
    public int supportsCount;
    public StorageRef lastRef;
    public long lastTick = -1L;

    public FakeStorageProvider(String providerId) {
        this.providerId = Objects.requireNonNull(providerId, "providerId");
    }

    public FakeStorageProvider(String providerId, Function<StorageRef, StorageSnapshot> reader) {
        this(providerId);
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    @Override
    public String providerId() {
        return providerId;
    }

    @Override
    public boolean supports(StorageRef ref) {
        supportsCount++;
        return supports && ref != null && providerId.equals(ref.providerId());
    }

    @Override
    public StorageSnapshot read(StorageRef ref, long tick) {
        readCount++;
        lastRef = ref;
        lastTick = tick;
        Throwable configured = failure;
        if (configured instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (configured instanceof Error error) {
            throw error;
        }
        if (configured != null) {
            throw new IllegalStateException("configured checked failure");
        }
        return reader.apply(ref);
    }
}
