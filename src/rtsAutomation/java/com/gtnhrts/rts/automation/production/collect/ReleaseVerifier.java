package com.gtnhrts.rts.automation.production.collect;

import com.gtnhrts.rts.api.plan.MachinePhase;
import com.gtnhrts.rts.api.plan.MachineRun;
import com.gtnhrts.rts.api.plan.OutputOwner;
import com.gtnhrts.rts.api.plan.OutputPolicy;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.plan.SharedGroup;
import com.gtnhrts.rts.api.plan.SharedKind;
import com.gtnhrts.rts.autocore.production.collect.CollectionPlan;
import com.gtnhrts.rts.autocore.production.collect.ReleaseGate;
import com.gtnhrts.rts.autocore.production.shared.PortClaimScheduler;
import com.gtnhrts.rts.autocore.production.shared.SharedGroupRegistry;
import com.gtnhrts.rts.autocore.production.shared.SharedOutputCoordinator;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Re-reads the output after collection and evaluates the pure release gate. When an explicit
 * P068 output ownership exists it records this member's collection and empty reads per claimed
 * port/revision, and releases only through the scheduler's beginRelease/confirmReleased path.
 */
public final class ReleaseVerifier {
    public record Verification(boolean canRelease, String blockerCode, ReleaseGate.Decision gate,
            MachineOutputReader.Observation output, boolean sharedOwned, String claimId) {
        public Verification {
            Objects.requireNonNull(blockerCode, "blockerCode");
            Objects.requireNonNull(gate, "gate");
            Objects.requireNonNull(output, "output");
            Objects.requireNonNull(claimId, "claimId");
            if (canRelease && !blockerCode.isEmpty()) throw new IllegalArgumentException("release conflict");
        }
    }

    public record ReleaseOutcome(boolean released, Receipt releaseReceipt, String blockerCode) {
        public ReleaseOutcome {
            Objects.requireNonNull(blockerCode, "blockerCode");
            if (released && (releaseReceipt == null || !blockerCode.isEmpty())) {
                throw new IllegalArgumentException("released needs receipt and no blocker");
            }
            if (!released && blockerCode.isEmpty()) throw new IllegalArgumentException("blocked needs code");
        }
    }

    private final MachineOutputReader reader;
    private final PortClaimScheduler scheduler;

    public ReleaseVerifier(MachineOutputReader reader) {
        this(reader, null);
    }

    public ReleaseVerifier(MachineOutputReader reader, PortClaimScheduler scheduler) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.scheduler = scheduler;
    }

    public Verification verify(MachineRun run, CollectionPlan projected, OutputPolicy policy,
            TailingsDrainer.Outcome tailings, Set<String> explicitLeaveConfirmed, int localTopUpsUsed,
            int orderReplansUsed, boolean memberOutputsComplete, long tick) {
        Objects.requireNonNull(run, "run");
        Objects.requireNonNull(projected, "projected");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(tailings, "tailings");
        Objects.requireNonNull(explicitLeaveConfirmed, "explicitLeaveConfirmed");
        if (tick < 0) throw new IllegalArgumentException("tick must be >= 0");
        MachineOutputReader.Observation after = reader.read(run);
        String claimId = run.outputOwner().claimId();
        boolean sharedOwned = false;
        boolean sharedGroupReady = true;
        String coordinatorError = "";
        PortClaim claim = claimFor(run, claimId);
        if (scheduler != null) {
            SharedOutputCoordinator coordinator = scheduler.outputs();
            Optional<OutputOwner> owner = coordinator.ownerOfClaim(claimId);
            if (owner.isPresent()) {
                if (!owner.get().equals(run.outputOwner())) {
                    sharedGroupReady = false;
                    coordinatorError = ReleaseGate.OWNERSHIP_AMBIGUOUS;
                } else {
                    sharedOwned = true;
                    if (!after.confirmed()) {
                        sharedGroupReady = false;
                    } else {
                        try {
                            if (memberOutputsComplete) {
                                coordinator.recordMemberCollected(claimId, run.stationId());
                            }
                            if (after.empty() && claim != null) {
                                for (String port : claim.ports()) {
                                    coordinator.confirmPortEmpty(claimId, port, after.revision());
                                }
                            }
                            sharedGroupReady = coordinator.canRelease(claimId);
                        } catch (SharedGroupRegistry.Rejection rejected) {
                            sharedGroupReady = false;
                            coordinatorError = rejected.code();
                        } catch (RuntimeException rejected) {
                            sharedGroupReady = false;
                            coordinatorError = ReleaseGate.OWNERSHIP_AMBIGUOUS;
                        }
                    }
                }
            } else if (claim != null) {
                Optional<SharedGroup> group = scheduler.registry().find(claim.groupId());
                if (group.isPresent() && (group.get().kind() == SharedKind.OUTPUT_ITEM
                        || group.get().kind() == SharedKind.OUTPUT_FLUID)) {
                    sharedGroupReady = false;
                    coordinatorError = ReleaseGate.OWNERSHIP_AMBIGUOUS;
                }
            }
        }
        boolean machineStopped = run.phase() == MachinePhase.DONE || run.phase() == MachinePhase.FAILED;
        ReleaseGate.Input input = new ReleaseGate.Input(projected, policy, machineStopped, tailings.tailingsResolved(),
                tailings.catalystsResolved(), after.confirmed(), after.empty(), after.blockedByInventory(),
                sharedGroupReady, explicitLeaveConfirmed, localTopUpsUsed, orderReplansUsed);
        ReleaseGate.Decision gate = ReleaseGate.evaluate(input);
        String code = gate.blockerCode();
        if (!gate.canRelease() && "SHARED_OUTPUT".equals(gate.recoveryAction()) && !coordinatorError.isEmpty()) {
            code = coordinatorError;
        }
        return new Verification(gate.canRelease(), code, gate, after, sharedOwned, claimId);
    }

    public ReleaseOutcome performRelease(MachineRun run, Verification verification, long tick) {
        Objects.requireNonNull(run, "run");
        Objects.requireNonNull(verification, "verification");
        if (tick < 0) throw new IllegalArgumentException("tick must be >= 0");
        if (!verification.canRelease()) {
            return new ReleaseOutcome(false, null, verification.blockerCode());
        }
        if (verification.sharedOwned()) {
            if (scheduler == null) return new ReleaseOutcome(false, null, ReleaseGate.OWNERSHIP_AMBIGUOUS);
            try {
                scheduler.beginRelease(verification.claimId());
                scheduler.confirmReleased(verification.claimId());
            } catch (SharedGroupRegistry.Rejection rejected) {
                return new ReleaseOutcome(false, null, rejected.code());
            } catch (RuntimeException failure) {
                return new ReleaseOutcome(false, null, "RTS-EXEC-025");
            }
        }
        String source = verification.sharedOwned() ? "shared:" + verification.claimId()
                : "machine:" + run.stationId();
        Receipt receipt = new Receipt(run.runId() + ":RELEASE:" + tick, ReceiptKind.RELEASE, run.recipeRef(), 1, 1,
                ReceiptStatus.CONFIRMED, source, tick,
                "sharedOwned=" + verification.sharedOwned() + ";owner=" + run.outputOwner().claimId());
        return new ReleaseOutcome(true, receipt, "");
    }

    private static PortClaim claimFor(MachineRun run, String claimId) {
        for (PortClaim claim : run.claims()) {
            if (claim.claimId().equals(claimId)) return claim;
        }
        return null;
    }
}
