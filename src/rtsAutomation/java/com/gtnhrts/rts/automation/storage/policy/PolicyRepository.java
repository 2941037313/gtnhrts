package com.gtnhrts.rts.automation.storage.policy;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.autocore.policy.PolicyCodes;
import com.gtnhrts.rts.autocore.policy.PolicyCodec;
import com.gtnhrts.rts.autocore.policy.PolicyRegion;
import com.gtnhrts.rts.autocore.policy.PolicyRules;
import com.gtnhrts.rts.autocore.policy.PolicySnapshot;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.StoreBatch;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Serial in-process policy repository. Writes are revision-CAS checked; both P009 datasets are
 * updated before a new immutable snapshot becomes visible. A failed second write rolls the first
 * back and never exposes the candidate.
 */
public final class PolicyRepository {
    public record SaveOutcome(boolean accepted, PolicySnapshot snapshot, String code, String messageKey) {
        public SaveOutcome {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(messageKey, "messageKey");
        }
    }

    private final PolicyStore storageRules;
    private final PolicyStore passiveBlacklist;
    private PolicySnapshot snapshot;
    private boolean loaded;

    public PolicyRepository(PolicyStore storageRules, PolicyStore passiveBlacklist) {
        this.storageRules = Objects.requireNonNull(storageRules, "storageRules");
        this.passiveBlacklist = Objects.requireNonNull(passiveBlacklist, "passiveBlacklist");
    }

    public PolicyRepository(DataStore store, ScopeId scope, int dimension, DiagnosticSink diagnostics) {
        Objects.requireNonNull(store, "store");
        this.storageRules = new PolicyStore(store,
                new DataKey(Objects.requireNonNull(scope, "scope"), dimension, "storage-rules", "policy"),
                diagnostics);
        this.passiveBlacklist = new PolicyStore(store,
                new DataKey(scope, dimension, "passive-blacklist", "policy"), diagnostics);
    }

    public synchronized Optional<PolicySnapshot> snapshot() {
        return Optional.ofNullable(snapshot);
    }

    public synchronized PolicySnapshot load(long tick) {
        if (tick < 0L) throw new IllegalArgumentException(PolicyCodes.INVALID_PARAMETER);
        storageRules.load(tick);
        passiveBlacklist.load(tick);
        boolean readOnly = storageRules.state() != PolicyStore.State.READY
                || passiveBlacklist.state() != PolicyStore.State.READY;
        PolicyRules main = storageRules.state() == PolicyStore.State.READY
                ? storageRules.rules() : PolicyRules.empty();
        PolicyRules passive = passiveBlacklist.state() == PolicyStore.State.READY
                ? passiveBlacklist.rules() : PolicyRules.empty();
        List<PolicyRegion> regions = new ArrayList<>();
        for (PolicyRegion region : main.regions()) {
            if (!region.isPassive()) regions.add(region);
        }
        if (!readOnly) {
            for (PolicyRegion region : passive.regions()) {
                if (region.isPassive()) regions.add(region);
            }
        }
        PolicyRules merged;
        try {
            merged = new PolicyRules(regions, main.storageRules(), main.machineRules(), main.settings());
        } catch (IllegalArgumentException invalid) {
            merged = PolicyRules.empty();
            readOnly = true;
        }
        long revision = snapshot == null ? 1L
                : (snapshot.rules().equals(merged) && snapshot.readOnly() == readOnly
                        ? snapshot.revision() : snapshot.revision() + 1L);
        snapshot = new PolicySnapshot(merged, revision, readOnly, tick);
        loaded = true;
        return snapshot;
    }

    public synchronized SaveOutcome save(PolicyRules candidate, long expectedRevision, long tick) {
        if (tick < 0L || candidate == null) {
            return reject(PolicyCodes.INVALID_PARAMETER, PolicyCodes.INVALID_RULE_MESSAGE_KEY);
        }
        if (!loaded || snapshot == null) {
            return reject(PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED, PolicyCodes.WRITE_BLOCKED_MESSAGE_KEY);
        }
        if (snapshot.readOnly() || storageRules.state() != PolicyStore.State.READY
                || passiveBlacklist.state() != PolicyStore.State.READY) {
            return reject(PolicyCodes.READ_ONLY_OR_CORRUPT, PolicyCodes.READ_ONLY_MESSAGE_KEY);
        }
        if (expectedRevision != snapshot.revision()) {
            return reject(PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED, PolicyCodes.WRITE_BLOCKED_MESSAGE_KEY);
        }
        if (candidate.equals(snapshot.rules())) {
            return new SaveOutcome(true, snapshot, "", "");
        }
        PolicyRules mainCandidate = withoutPassive(candidate);
        PolicyRules passiveCandidate = passiveOnly(candidate);
        PolicyRules oldMain = storageRules.rules();
        PolicyRules oldPassive = passiveBlacklist.rules();
        boolean mainChanged = !oldMain.equals(mainCandidate);
        boolean passiveChanged = !oldPassive.equals(passiveCandidate);
        if ((mainChanged || passiveChanged) && storageRules.dataStore() != null
                && storageRules.dataStore() == passiveBlacklist.dataStore()) {
            return saveBatch(mainCandidate, passiveCandidate, mainChanged, passiveChanged, tick);
        }
        boolean mainSaved = !mainChanged || storageRules.save(mainCandidate);
        if (!mainSaved) {
            String code = storageRules.state() == PolicyStore.State.READY
                    ? PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED : PolicyCodes.READ_ONLY_OR_CORRUPT;
            return reject(code, code.equals(PolicyCodes.READ_ONLY_OR_CORRUPT)
                    ? PolicyCodes.READ_ONLY_MESSAGE_KEY : PolicyCodes.WRITE_BLOCKED_MESSAGE_KEY);
        }
        boolean passiveSaved = !passiveChanged || passiveBlacklist.save(passiveCandidate);
        if (!passiveSaved) {
            if (mainChanged) storageRules.save(oldMain);
            String code = passiveBlacklist.state() == PolicyStore.State.READY
                    ? PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED : PolicyCodes.READ_ONLY_OR_CORRUPT;
            return reject(code, code.equals(PolicyCodes.READ_ONLY_OR_CORRUPT)
                    ? PolicyCodes.READ_ONLY_MESSAGE_KEY : PolicyCodes.WRITE_BLOCKED_MESSAGE_KEY);
        }
        snapshot = new PolicySnapshot(candidate, snapshot.revision() + 1L, false, tick);
        return new SaveOutcome(true, snapshot, "", "");
    }

    private SaveOutcome saveBatch(PolicyRules mainCandidate, PolicyRules passiveCandidate,
            boolean mainChanged, boolean passiveChanged, long tick) {
        PolicyCodec codec = new PolicyCodec();
        StoreBatch batch;
        try {
            batch = storageRules.dataStore().batch(storageRules.key().scope());
            if (mainChanged) batch.put(storageRules.key(), codec, mainCandidate, storageRules.checksum());
            if (passiveChanged) batch.put(passiveBlacklist.key(), codec, passiveCandidate,
                    passiveBlacklist.checksum());
            batch.commit();
        } catch (RuntimeException failure) {
            return reject(PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED, PolicyCodes.WRITE_BLOCKED_MESSAGE_KEY);
        }
        if (mainChanged) storageRules.adoptBatchSaved(mainCandidate);
        if (passiveChanged) passiveBlacklist.adoptBatchSaved(passiveCandidate);
        PolicyRules merged = new PolicyRules(
                concat(mainCandidate, passiveCandidate), mainCandidate.storageRules(),
                mainCandidate.machineRules(), mainCandidate.settings());
        snapshot = new PolicySnapshot(merged, snapshot.revision() + 1L, false, tick);
        return new SaveOutcome(true, snapshot, "", "");
    }

    private static List<PolicyRegion> concat(PolicyRules main, PolicyRules passive) {
        List<PolicyRegion> regions = new ArrayList<>(main.regions());
        regions.addAll(passive.regions());
        return regions;
    }

    private SaveOutcome reject(String code, String messageKey) {
        return new SaveOutcome(false, snapshot, code, messageKey);
    }

    private static PolicyRules withoutPassive(PolicyRules rules) {
        List<PolicyRegion> regions = new ArrayList<>();
        for (PolicyRegion region : rules.regions()) if (!region.isPassive()) regions.add(region);
        return new PolicyRules(regions, rules.storageRules(), rules.machineRules(), rules.settings());
    }

    private static PolicyRules passiveOnly(PolicyRules rules) {
        List<PolicyRegion> regions = new ArrayList<>();
        for (PolicyRegion region : rules.regions()) if (region.isPassive()) regions.add(region);
        return new PolicyRules(regions, List.of(), List.of(), List.of());
    }

    public PolicyStore storageRulesStore() {
        return storageRules;
    }

    public PolicyStore passiveBlacklistStore() {
        return passiveBlacklist;
    }
}
