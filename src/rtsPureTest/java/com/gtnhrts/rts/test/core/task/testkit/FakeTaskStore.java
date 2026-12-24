package com.gtnhrts.rts.test.core.task.testkit;

import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.core.task.model.TaskDocument;
import com.gtnhrts.rts.core.task.store.TaskStorePort;
import java.util.Objects;
import java.util.Optional;

/** Deterministic TaskStorePort double with injectable load/save failures and CAS conflict. */
public final class FakeTaskStore implements TaskStorePort {

    public TaskDocument storedDoc;
    public String checksum;
    public int loadCalls;
    public int saveCalls;
    public RuntimeException loadFailure;
    public RuntimeException saveFailure;
    public boolean failNextSave;
    public String lastExpectedChecksum;
    public TaskDocument lastSaved;

    public FakeTaskStore seed(TaskDocument doc, String seededChecksum) {
        this.storedDoc = Objects.requireNonNull(doc, "doc");
        this.checksum = Objects.requireNonNull(seededChecksum, "seededChecksum");
        return this;
    }

    public FakeTaskStore failLoad(RuntimeException failure) {
        this.loadFailure = failure;
        return this;
    }

    public FakeTaskStore failSave(RuntimeException failure) {
        this.saveFailure = failure;
        return this;
    }

    @Override
    public Optional<StoredTasks> load() {
        loadCalls++;
        if (loadFailure != null) {
            throw loadFailure;
        }
        return storedDoc == null ? Optional.empty() : Optional.of(new StoredTasks(storedDoc, checksum));
    }

    @Override
    public String save(TaskDocument document, String expectedChecksum) {
        saveCalls++;
        lastExpectedChecksum = expectedChecksum;
        lastSaved = document;
        if (!Objects.equals(expectedChecksum, checksum)) {
            throw new DataStoreException("RTS-DATA-005", "rts.core.data.diag.conflict");
        }
        if (saveFailure != null) {
            throw saveFailure;
        }
        if (failNextSave) {
            failNextSave = false;
            throw new DataStoreException("RTS-DATA-004", "rts.core.data.diag.writeFailed");
        }
        storedDoc = document;
        checksum = "sha256:fake-" + saveCalls;
        return checksum;
    }
}
