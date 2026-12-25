package com.gtnhrts.rts.automation.storage.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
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
import com.gtnhrts.rts.core.store.StoreHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.junit.jupiter.api.Test;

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
}
