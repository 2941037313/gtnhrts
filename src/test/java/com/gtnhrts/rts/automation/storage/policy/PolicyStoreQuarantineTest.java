package com.gtnhrts.rts.automation.storage.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.autocore.policy.AccessMode;
import com.gtnhrts.rts.autocore.policy.ListMode;
import com.gtnhrts.rts.autocore.policy.PolicyBox;
import com.gtnhrts.rts.autocore.policy.PolicyCodes;
import com.gtnhrts.rts.autocore.policy.PolicyRegion;
import com.gtnhrts.rts.autocore.policy.PolicyRules;
import com.gtnhrts.rts.autocore.policy.PolicySettings;
import com.gtnhrts.rts.autocore.policy.PolicySnapshot;
import com.gtnhrts.rts.autocore.policy.RegionKind;
import com.gtnhrts.rts.autocore.policy.StorageRule;
import com.gtnhrts.rts.autocore.policy.TargetMask;
import com.gtnhrts.rts.core.store.Backup;
import com.gtnhrts.rts.core.store.DataStoreImpl;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.core.store.NioStoreFileOps;
import com.gtnhrts.rts.core.store.StoreFileOps;
import com.gtnhrts.rts.core.store.StoreHandle;
import com.gtnhrts.rts.core.scope.DataRoot;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class PolicyStoreQuarantineTest {

    static final class FakeHandle implements StoreHandle<PolicyRules> {
        PolicyRules value;
        String checksum;
        RuntimeException saveFailure;
        RuntimeException loadFailure;
        int loads;
        int saves;
        final List<String> expectedChecksums = new ArrayList<>();
        boolean closed;

        @Override
        public Optional<PolicyRules> load() {
            loads++;
            if (loadFailure != null) throw loadFailure;
            return value == null ? Optional.empty() : Optional.of(value);
        }

        @Override
        public String save(PolicyRules next, String expectedChecksum) {
            saves++;
            expectedChecksums.add(expectedChecksum);
            if (saveFailure != null) throw saveFailure;
            if (!Objects.equals(expectedChecksum, checksum)) {
                throw new DataStoreException("RTS-DATA-005", "rts.core.data.diag.conflict");
            }
            value = next;
            checksum = "sha256:test-" + saves;
            return checksum;
        }

        @Override
        public Backup backup(String reason) {
            throw new UnsupportedOperationException("not needed");
        }

        @Override
        public void delete(String expectedChecksum) {
            throw new UnsupportedOperationException("not needed");
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    static final class FailingOps implements StoreFileOps {
        private final NioStoreFileOps delegate = new NioStoreFileOps();
        boolean failStaged;

        @Override
        public byte[] readAllBytes(Path path) throws IOException {
            return delegate.readAllBytes(path);
        }

        @Override
        public boolean exists(Path path) throws IOException {
            return delegate.exists(path);
        }

        @Override
        public long size(Path path) throws IOException {
            return delegate.size(path);
        }

        @Override
        public void createDirectories(Path path) throws IOException {
            delegate.createDirectories(path);
        }

        @Override
        public List<Path> list(Path directory) throws IOException {
            return delegate.list(directory);
        }

        @Override
        public void writeNew(Path path, byte[] bytes) throws IOException {
            if (failStaged && path.getFileName().toString().endsWith(".staged")) {
                throw new IOException("injected staged write failure");
            }
            delegate.writeNew(path, bytes);
        }

        @Override
        public void forceFile(Path path) throws IOException {
            delegate.forceFile(path);
        }

        @Override
        public void moveAtomic(Path source, Path target) throws IOException {
            delegate.moveAtomic(source, target);
        }

        @Override
        public void forceDir(Path directory) throws IOException {
            delegate.forceDir(directory);
        }

        @Override
        public void delete(Path path) throws IOException {
            delegate.delete(path);
        }

        @Override
        public void deleteDir(Path directory) throws IOException {
            delegate.deleteDir(directory);
        }

        @Override
        public boolean isSymbolicLink(Path path) throws IOException {
            return delegate.isSymbolicLink(path);
        }
    }

    static final class Rig {
        final PolicyRepository repository;
        final PolicyStore mainStore;
        final PolicyStore passiveStore;
        final FakeHandle mainHandle;
        final FakeHandle passiveHandle;

        Rig(PolicyRepository repository, PolicyStore mainStore, PolicyStore passiveStore,
                FakeHandle mainHandle, FakeHandle passiveHandle) {
            this.repository = repository;
            this.mainStore = mainStore;
            this.passiveStore = passiveStore;
            this.mainHandle = mainHandle;
            this.passiveHandle = passiveHandle;
        }
    }

    static Rig rig() {
        ScopeId scope = ScopeId.solo("world-policy-tests");
        DataKey mainKey = new DataKey(scope, 0, "storage-rules", "policy");
        DataKey passiveKey = new DataKey(scope, 0, "passive-blacklist", "policy");
        PolicyDiagnostics diagnostics = new PolicyDiagnostics(event -> { });
        FakeHandle main = new FakeHandle();
        FakeHandle passive = new FakeHandle();
        PolicyStore mainStore = new PolicyStore(main, mainKey, diagnostics);
        PolicyStore passiveStore = new PolicyStore(passive, passiveKey, diagnostics);
        return new Rig(new PolicyRepository(mainStore, passiveStore), mainStore, passiveStore, main, passive);
    }

    static PolicyRules sampleRules() {
        return new PolicyRules(
                List.of(new PolicyRegion("base", RegionKind.WORKSPACE, 0,
                                new PolicyBox(0, 60, 0, 16, 80, 16), TargetMask.BOTH, ListMode.NONE, true),
                        new PolicyRegion("home", RegionKind.PASSIVE_PROTECTION, 0,
                                new PolicyBox(2, 60, 2, 8, 80, 8), TargetMask.BOTH, ListMode.NONE, true)),
                List.of(new StorageRule("chest:a", 0, ListMode.WHITELIST, AccessMode.FETCH_ONLY)),
                List.of(), List.of(PolicySettings.defaults(0)));
    }

    @Test
    void missingFileLoadsDefaultUnrestrictedAndFirstSaveUsesNullExpectedChecksum() {
        Rig rig = rig();
        PolicySnapshot snapshot = rig.repository.load(42L);
        assertEquals(1L, snapshot.revision());
        assertFalse(snapshot.readOnly());
        assertEquals(PolicyRules.empty(), snapshot.rules());
        assertEquals(42L, snapshot.loadedAtTick());
        assertEquals(1, rig.mainHandle.loads);
        assertNull(rig.mainHandle.checksum);
        PolicyRepository.SaveOutcome saved = rig.repository.save(sampleRules(), 1L, 50L);
        assertTrue(saved.accepted());
        assertEquals(2L, saved.snapshot().revision());
        assertEquals(50L, saved.snapshot().loadedAtTick());
        assertNull(rig.mainHandle.expectedChecksums.get(0), "new dataset expected checksum is null");
        assertTrue(rig.mainHandle.value.regions().stream().noneMatch(PolicyRegion::isPassive));
        assertTrue(rig.passiveHandle.value.regions().stream().allMatch(PolicyRegion::isPassive));
    }

    @Test
    void corruptOversizeTooNewAndIoLoadFailuresBecomeReadOnlyEmptyAndRefuseWrites() {
        for (RuntimeException failure : List.of(
                new DataStoreException("RTS-DATA-002", "rts.core.data.diag.corrupt"),
                new DataStoreException("RTS-DATA-003", "rts.core.data.diag.size"),
                new DataStoreException("RTS-DATA-007", "rts.core.data.diag.tooNew"),
                new DataCodecException("$.regions[0]", "bad payload"))) {
            Rig rig = rig();
            rig.mainHandle.loadFailure = failure;
            rig.mainHandle.value = sampleRules();
            PolicySnapshot snapshot = rig.repository.load(1L);
            assertTrue(snapshot.readOnly(), failure.getClass().getSimpleName());
            assertEquals(PolicyRules.empty(), snapshot.rules());
            assertEquals(1L, snapshot.revision());
            assertEquals(PolicyStore.State.READ_ONLY, rig.mainStore.state());
            assertEquals(PolicyCodes.READ_ONLY_OR_CORRUPT, rig.mainStore.lastCode());
            int saves = rig.mainHandle.saves;
            PolicyRepository.SaveOutcome rejected = rig.repository.save(sampleRules(), snapshot.revision(), 2L);
            assertFalse(rejected.accepted());
            assertEquals(PolicyCodes.READ_ONLY_OR_CORRUPT, rejected.code());
            assertEquals(PolicyCodes.READ_ONLY_MESSAGE_KEY, rejected.messageKey());
            assertEquals(saves, rig.mainHandle.saves);
            assertEquals(sampleRules(), rig.mainHandle.value, "original/quarantined bytes/object untouched");
            assertEquals(PolicyStore.State.READY, rig.passiveStore.state());
        }
    }

    @Test
    void staleRevisionFailsWith004LeavingMemoryAndFileUnchanged() {
        Rig rig = rig();
        rig.repository.load(1L);
        assertTrue(rig.repository.save(sampleRules(), 1L, 2L).accepted());
        PolicySnapshot before = rig.repository.snapshot().orElseThrow();
        PolicyRules valueBefore = rig.mainHandle.value;
        int saves = rig.mainHandle.saves + rig.passiveHandle.saves;
        PolicyRepository.SaveOutcome stale = rig.repository.save(PolicyRules.empty(), 1L, 3L);
        assertFalse(stale.accepted());
        assertEquals(PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED, stale.code());
        assertEquals(before, rig.repository.snapshot().orElseThrow());
        assertEquals(valueBefore, rig.mainHandle.value);
        assertEquals(saves, rig.mainHandle.saves + rig.passiveHandle.saves);
    }

    @Test
    void firstDatasetSaveFailureLeavesOldSnapshotAndFile() {
        Rig rig = rig();
        rig.repository.load(1L);
        assertTrue(rig.repository.save(sampleRules(), 1L, 2L).accepted());
        PolicySnapshot before = rig.repository.snapshot().orElseThrow();
        PolicyRules oldMain = rig.mainHandle.value;
        rig.mainHandle.saveFailure = new DataStoreException("RTS-DATA-005", "conflict");
        PolicyRules changed = before.rules().withStorageRules(List.of(
                new StorageRule("chest:b", 0, ListMode.BLACKLIST, AccessMode.NONE)));
        PolicyRepository.SaveOutcome failed = rig.repository.save(changed, before.revision(), 3L);
        assertFalse(failed.accepted());
        assertEquals(PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED, failed.code());
        assertEquals(before, rig.repository.snapshot().orElseThrow());
        assertEquals(oldMain, rig.mainHandle.value);
    }

    @Test
    void secondDatasetFailureRollsBackFirstAndNeverExposesPartialSnapshot() {
        Rig rig = rig();
        rig.repository.load(1L);
        assertTrue(rig.repository.save(sampleRules(), 1L, 2L).accepted());
        PolicySnapshot before = rig.repository.snapshot().orElseThrow();
        PolicyRules oldMain = rig.mainHandle.value;
        PolicyRules oldPassive = rig.passiveHandle.value;
        rig.passiveHandle.saveFailure = new DataStoreException("RTS-DATA-004", "io failure");
        PolicyRules changed = before.rules().withRegions(List.of(
                new PolicyRegion("new-workspace", RegionKind.WORKSPACE, 0,
                        new PolicyBox(0, 0, 0, 1, 1, 1), TargetMask.BOTH, ListMode.NONE, true),
                new PolicyRegion("new-line", RegionKind.PASSIVE_LINE, 0,
                        new PolicyBox(5, 5, 5, 9, 9, 9), TargetMask.BOTH, ListMode.NONE, true)));
        PolicyRepository.SaveOutcome failed = rig.repository.save(changed, before.revision(), 3L);
        assertFalse(failed.accepted());
        assertEquals(PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED, failed.code());
        assertEquals(before, rig.repository.snapshot().orElseThrow());
        assertEquals(oldMain, rig.mainHandle.value, "main write rolled back after passive failure");
        assertEquals(oldPassive, rig.passiveHandle.value);
    }

    @Test
    void reloadIncrementsRevisionOnlyWhenContentChangesAndIsolatesDatasets() {
        Rig rig = rig();
        rig.repository.load(1L);
        assertTrue(rig.repository.save(sampleRules(), 1L, 2L).accepted());
        PolicySnapshot first = rig.repository.load(3L);
        assertEquals(2L, first.revision());
        assertEquals(sampleRules(), first.rules());
        PolicySnapshot same = rig.repository.load(4L);
        assertEquals(2L, same.revision());
        rig.mainHandle.value = first.rules().withRegions(List.of());
        PolicySnapshot changed = rig.repository.load(5L);
        assertEquals(3L, changed.revision());
        assertTrue(changed.rules().regions().stream().noneMatch(r -> r.id().equals("base")));
        assertTrue(rig.mainHandle.value.regions().isEmpty());
    }

    private static DataStoreImpl realStore(Path temp, Clock clock, String session,
            StoreFileOps ops, DiagnosticSink sink) {
        return new DataStoreImpl(DataRoot.of(temp.resolve("game")), new KindRegistry(), ops, clock, sink, session);
    }

    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-12-25T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void realP009ReopenDerivesChecksumAndPersistsBothDatasets(@TempDir Path temp) {
        DiagnosticSink sink = event -> { };
        ScopeId scope = ScopeId.solo("save-p047");
        PolicyRepository first = new PolicyRepository(realStore(temp, FIXED, "one", new NioStoreFileOps(), sink),
                scope, 0, sink);
        PolicySnapshot initial = first.load(10L);
        assertFalse(initial.readOnly());
        assertEquals(PolicyRules.empty(), initial.rules());
        PolicyRules initialRules = sampleRules();
        assertTrue(first.save(initialRules, 1L, 11L).accepted());
        assertTrue(first.storageRulesStore().checksum() != null && first.passiveBlacklistStore().checksum() != null);

        PolicyRepository reopened = new PolicyRepository(
                realStore(temp, FIXED, "two", new NioStoreFileOps(), sink), scope, 0, sink);
        PolicySnapshot loaded = reopened.load(20L);
        assertFalse(loaded.readOnly());
        assertEquals(initialRules, loaded.rules());
        assertTrue(reopened.storageRulesStore().checksum() != null, "checksum derived from public EnvelopeCodec");
        assertTrue(reopened.passiveBlacklistStore().checksum() != null);
        PolicyRegion line = new PolicyRegion("line-new", RegionKind.PASSIVE_LINE, 0,
                new PolicyBox(20, 60, 20, 22, 70, 22), TargetMask.BOTH, ListMode.NONE, true);
        List<PolicyRegion> changedRegions = List.of(
                new PolicyRegion("base", RegionKind.WORKSPACE, 0, new PolicyBox(0, 60, 0, 16, 80, 16),
                        TargetMask.BOTH, ListMode.NONE, true), line);
        PolicyRules changed = initialRules.withRegions(changedRegions).withStorageRules(List.of(
                new StorageRule("chest:new", 0, ListMode.WHITELIST, AccessMode.DEPOSIT_ONLY)));
        PolicyRepository.SaveOutcome saved = reopened.save(changed, loaded.revision(), 21L);
        assertTrue(saved.accepted(), () -> saved.code() + " " + saved.messageKey());
        assertEquals(2L, saved.snapshot().revision());

        PolicyRepository third = new PolicyRepository(
                realStore(temp, FIXED, "three", new NioStoreFileOps(), sink), scope, 0, sink);
        PolicySnapshot afterRestart = third.load(30L);
        assertFalse(afterRestart.readOnly());
        assertEquals(changed, afterRestart.rules());
        assertEquals(2, afterRestart.rules().regions().size());
    }

    @Test
    void realP009BatchCasConflictAndStagedWriteFailureKeepBothDatasetsOld(@TempDir Path temp) {
        DiagnosticSink sink = event -> { };
        ScopeId scope = ScopeId.solo("save-p047-cas");
        PolicyRepository original = new PolicyRepository(
                realStore(temp, FIXED, "original", new NioStoreFileOps(), sink), scope, 0, sink);
        original.load(1L);
        assertTrue(original.save(sampleRules(), 1L, 2L).accepted());
        PolicyRegion extraLine = new PolicyRegion("line-two", RegionKind.PASSIVE_LINE, 0,
                new PolicyBox(30, 60, 30, 32, 70, 32), TargetMask.BOTH, ListMode.NONE, true);
        PolicyRules passiveChanged = new PolicyRules(List.of(
                sampleRules().regions().get(0), extraLine), sampleRules().storageRules(), List.of(), sampleRules().settings());
        PolicyRepository competing = new PolicyRepository(
                realStore(temp, FIXED, "competing", new NioStoreFileOps(), sink), scope, 0, sink);
        PolicySnapshot competingLoaded = competing.load(3L);
        assertTrue(competing.save(passiveChanged, competingLoaded.revision(), 4L).accepted());

        PolicySnapshot oldSnapshot = original.snapshot().orElseThrow();
        PolicyRules attempted = sampleRules().withRegions(List.of(
                sampleRules().regions().get(0),
                new PolicyRegion("line-attempt", RegionKind.PASSIVE_LINE, 0,
                        new PolicyBox(40, 60, 40, 42, 70, 42), TargetMask.BOTH, ListMode.NONE, true)))
                .withStorageRules(List.of(new StorageRule("chest:attempt", 0, ListMode.BLACKLIST, AccessMode.NONE)));
        PolicyRepository.SaveOutcome stale = original.save(attempted, oldSnapshot.revision(), 5L);
        assertFalse(stale.accepted());
        assertEquals(PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED, stale.code());
        assertEquals(oldSnapshot, original.snapshot().orElseThrow());
        PolicyRepository verify = new PolicyRepository(
                realStore(temp, FIXED, "verify-cas", new NioStoreFileOps(), sink), scope, 0, sink);
        assertEquals(passiveChanged, verify.load(6L).rules(), "no main/passive partial write on CAS failure");

        // Real filesystem write fault before WAL commit leaves both old datasets intact.
        FailingOps failingOps = new FailingOps();
        PolicyRepository writeFault = new PolicyRepository(
                realStore(temp.resolve("fault"), FIXED, "fault-one", failingOps, sink), scope, 0, sink);
        writeFault.load(1L);
        assertTrue(writeFault.save(sampleRules(), 1L, 2L).accepted());
        PolicySnapshot beforeFault = writeFault.snapshot().orElseThrow();
        failingOps.failStaged = true;
        PolicyRepository.SaveOutcome fault = writeFault.save(attempted, beforeFault.revision(), 3L);
        assertFalse(fault.accepted());
        assertEquals(PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED, fault.code());
        assertEquals(beforeFault, writeFault.snapshot().orElseThrow());
        PolicyRepository afterFault = new PolicyRepository(
                realStore(temp.resolve("fault"), FIXED, "fault-verify", new NioStoreFileOps(), sink), scope, 0, sink);
        assertEquals(sampleRules(), afterFault.load(4L).rules());
        failingOps.failStaged = false;
        PolicyRepository.SaveOutcome retried = writeFault.save(attempted, beforeFault.revision(), 5L);
        assertTrue(retried.accepted(), () -> retried.code() + " " + retried.messageKey());
        PolicyRepository finalRead = new PolicyRepository(
                realStore(temp.resolve("fault"), FIXED, "fault-final", new NioStoreFileOps(), sink), scope, 0, sink);
        assertEquals(attempted, finalRead.load(6L).rules());
    }

    @Test
    void realP009CorruptFileQuarantinesAndRepositoryIsReadOnlyWithoutOverwriting(@TempDir Path temp)
            throws IOException {
        DiagnosticSink sink = event -> { };
        ScopeId scope = ScopeId.solo("save-p047-corrupt");
        PolicyRepository healthy = new PolicyRepository(
                realStore(temp, FIXED, "healthy", new NioStoreFileOps(), sink), scope, 0, sink);
        healthy.load(1L);
        assertTrue(healthy.save(sampleRules(), 1L, 2L).accepted());
        Path target = null;
        try (var walk = Files.walk(temp.resolve("game"))) {
            target = walk.filter(Files::isRegularFile).filter(path -> path.getFileName().toString().equals("policy.rtsd"))
                    .filter(path -> path.toString().replace('\\', '/').contains("storage-rules"))
                    .findFirst().orElseThrow();
        }
        byte[] corrupt = "{not-json-corrupt-policy".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(target, corrupt);
        PolicyRepository after = new PolicyRepository(
                realStore(temp, FIXED, "after-corrupt", new NioStoreFileOps(), sink), scope, 0, sink);
        PolicySnapshot snapshot = after.load(3L);
        assertTrue(snapshot.readOnly());
        assertEquals(PolicyRules.empty(), snapshot.rules());
        assertEquals(PolicyStore.State.READ_ONLY, after.storageRulesStore().state());
        assertEquals(PolicyCodes.READ_ONLY_OR_CORRUPT, after.storageRulesStore().lastCode());
        PolicyRepository.SaveOutcome denied = after.save(sampleRules(), snapshot.revision(), 4L);
        assertFalse(denied.accepted());
        assertEquals(PolicyCodes.READ_ONLY_OR_CORRUPT, denied.code());
        assertTrue(Files.exists(target), "corrupt original is preserved/quarantined, not deleted");
        assertEquals(new String(corrupt, java.nio.charset.StandardCharsets.UTF_8), Files.readString(target));
    }
}
