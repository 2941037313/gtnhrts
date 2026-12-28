package com.gtnhrts.rts.addons.crops.driver.data;

import com.gtnhrts.rts.addons.crops.driver.CropSeedBankView;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.util.Objects;
import java.util.Optional;

/**
 * P009-backed seed lineage evidence store. Only append after confirmed receipt; view is not stock.
 * A corrupt/too-new dataset is quarantined read-only: no overwrite and no seed-based execution.
 */
public final class CropSeedBankStore {
    public static final String NAME = "seedbank";
    public record LoadResult(Optional<CropSeedBankView> view, boolean corrupt, boolean tooNew, String detail) {
        public LoadResult {
            Objects.requireNonNull(view, "view");
            Objects.requireNonNull(detail, "detail");
        }
    }
    public record AppendResult(boolean saved, CropSeedBankView view, String detail) {
        public AppendResult {
            Objects.requireNonNull(view, "view");
            Objects.requireNonNull(detail, "detail");
        }
    }

    private final StoreHandle<CropSeedBankView> handle;
    private String expectedChecksum;
    private boolean corrupt;
    private CropSeedBankView loaded = CropSeedBankView.empty();

    public CropSeedBankStore(DataStore store, ScopeId scope) {
        Objects.requireNonNull(store, "store");
        Objects.requireNonNull(scope, "scope");
        this.handle = store.handle(new DataKey(scope, DataKey.NO_DIMENSION, CropSeedBankCodec.KIND, NAME),
                new CropSeedBankCodec());
    }

    public synchronized LoadResult load() {
        if (corrupt) return new LoadResult(Optional.empty(), true, false, "quarantined");
        try {
            Optional<String> before;
            try {
                before = handle.currentChecksum();
            } catch (RuntimeException probeFailure) {
                // Let the owning store apply its canonical corrupt/quarantine policy, never overwrite it.
                Optional<CropSeedBankView> recovered = handle.load();
                if (recovered.isPresent()) throw probeFailure;
                return new LoadResult(recovered, false, false, "loaded-rebuilt");
            }
            Optional<CropSeedBankView> value = handle.load();
            Optional<String> after = handle.currentChecksum();
            if (!before.equals(after) || before.isPresent() && value.isEmpty()) {
                throw new IllegalStateException("checksum-changed");
            }
            // The P009 default empty is also used by legacy fakes without checksum support. Preserve
            // an already observed/saved checksum in that case; real DataStoreImpl always reports a
            // non-empty envelope checksum for an existing valid file and null enables first create.
            if (after.isPresent()) expectedChecksum = after.get();
            if (value.isPresent()) loaded = value.get();
            return new LoadResult(value, false, false, "loaded");
        } catch (RuntimeException failure) {
            corrupt = true;
            String detail = failure.getClass().getSimpleName();
            if (failure instanceof com.gtnhrts.rts.api.data.DataCodecException codec && codec.fieldPath() != null) {
                detail = codec.fieldPath();
            }
            return new LoadResult(Optional.empty(), true, false, detail);
        }
    }

    /** Appends one confirmed evidence entry; existing corrupt data is never replaced. */
    public synchronized AppendResult append(CropSeedBankView.SeedEntry entry) {
        Objects.requireNonNull(entry, "entry");
        if (corrupt) return new AppendResult(false, loaded, "quarantined");
        CropSeedBankView next = loaded.append(entry);
        if (next == loaded) return new AppendResult(true, loaded, "duplicate");
        try {
            String saved = handle.save(next, expectedChecksum);
            expectedChecksum = saved;
            loaded = next;
            return new AppendResult(true, loaded, "saved");
        } catch (RuntimeException failure) {
            return new AppendResult(false, loaded, failure.getClass().getSimpleName());
        }
    }

    public synchronized CropSeedBankView view() {
        return loaded;
    }

    public synchronized boolean quarantined() {
        return corrupt;
    }
}
