package com.gtnhrts.rts.architect.mm.state;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Transform;
import com.gtnhrts.rts.api.build.MmState;
import com.gtnhrts.rts.api.build.ToolCapability;
import com.gtnhrts.rts.api.build.ToolKind;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * The single read-only entry point for Matter Manipulator state. Every {@link #read} call probes
 * the held item again, reads only the whitelisted NBT copy, evaluates capability and per-cell
 * range, and returns immutable {@link MmState}, {@link ToolCapability} and {@link MmEvidence}.
 *
 * <p>Failure precedence is {@code RTS-BLD-027} (not installed/non-MM/version mismatch) over
 * {@code RTS-BLD-028} (tier/upgrade/energy/mode/permission/NBT/transform/coordinate) over
 * {@code RTS-BLD-029} (range/dimension/unloaded). All simultaneously observed reasons are kept.
 * Nothing is executed, written, injected or cached as a successful observation.</p>
 */
public final class MmReadOnlyAdapter {

    public static final String STATE_SOURCE = "mm-readonly-adapter";
    public static final String PROBE_FAILED_SOURCE = "probe-failed";

    public record ReadResult(MmModDescriptor descriptor, MmState state, ToolCapability capability,
            MmEvidence evidence, String primaryCode, List<String> deniedReasons) {

        public ReadResult {
            Objects.requireNonNull(descriptor, "descriptor");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(capability, "capability");
            Objects.requireNonNull(evidence, "evidence");
            Objects.requireNonNull(primaryCode, "primaryCode");
            Objects.requireNonNull(deniedReasons, "deniedReasons");
            if (!(primaryCode.isEmpty() || primaryCode.equals(MmEvidence.CODE_MM_UNAVAILABLE)
                    || primaryCode.equals(MmEvidence.CODE_MM_CAPABILITY_DENIED)
                    || primaryCode.equals(MmEvidence.CODE_MM_OUT_OF_RANGE))) {
                throw new IllegalArgumentException("invalid primary code");
            }
            if (!primaryCode.equals(evidence.primaryCode())) {
                throw new IllegalArgumentException("primary code must match the evidence");
            }
            deniedReasons = MmCapabilityEvaluator.sortedDistinct(deniedReasons);
            if (primaryCode.isEmpty() && !deniedReasons.isEmpty()) {
                throw new IllegalArgumentException("a successful read cannot carry denied reasons");
            }
            if (!primaryCode.isEmpty() && deniedReasons.isEmpty()) {
                throw new IllegalArgumentException("a failed read must carry denied reasons");
            }
        }

        public boolean success() {
            return primaryCode.isEmpty() && deniedReasons.isEmpty() && state.detected()
                    && capability.canExecute();
        }
    }

    private final MmHeldItemProbe heldItemProbe;
    private final MmCapabilityEvaluator.Requirements requirements;

    public MmReadOnlyAdapter(MmHeldItemProbe heldItemProbe) {
        this(heldItemProbe, MmCapabilityEvaluator.Requirements.baseline());
    }

    public MmReadOnlyAdapter(MmHeldItemProbe heldItemProbe, MmCapabilityEvaluator.Requirements requirements) {
        this.heldItemProbe = Objects.requireNonNull(heldItemProbe, "heldItemProbe");
        this.requirements = Objects.requireNonNull(requirements, "requirements");
    }

    public MmCapabilityEvaluator.Requirements requirements() {
        return requirements;
    }

    public ReadResult read(WorldSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        return read(snapshot, snapshot.dimension());
    }

    /**
     * @param selectionDimension dimension in which the item's coordinates were selected; a value
     *                           different from the snapshot/player dimension is rejected per cell
     *                           with {@code RTS-BLD-015} evidence under primary {@code RTS-BLD-029}
     */
    public ReadResult read(WorldSnapshot snapshot, int selectionDimension) {
        Objects.requireNonNull(snapshot, "snapshot");
        MmHeldItemProbe.Facts facts = null;
        boolean probeFailed = false;
        try {
            facts = heldItemProbe.read();
            if (facts == null) {
                probeFailed = true;
            }
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) {
                if (failure instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException(failure);
            }
            probeFailed = true;
        }
        if (probeFailed) {
            return unavailable(snapshot, MmModDescriptor.unavailable(PROBE_FAILED_SOURCE),
                    MmEvidence.CODE_MM_UNAVAILABLE + ":probeFailed", "probeFailed");
        }
        MmModDescriptor descriptor = MmProbe.inspect(facts);
        if (!descriptor.detected()) {
            return unavailable(snapshot, descriptor, MmEvidence.CODE_MM_UNAVAILABLE + ":notMatterManipulator",
                    "notMatterManipulator");
        }
        if (!descriptor.compatible()) {
            String reason = descriptor.modVersion().isEmpty() ? "versionUnknown" : "versionMismatch";
            return unavailable(snapshot, descriptor, MmEvidence.CODE_MM_UNAVAILABLE + ":" + reason, reason);
        }

        MmNbtReader.Result nbtResult;
        try {
            nbtResult = MmNbtReader.read(facts.nbt());
        } catch (RuntimeException malformed) {
            nbtResult = new MmNbtReader.Result(MmNbtReader.Status.REJECTED, MmNbtSnapshot.empty(),
                    MmNbtReader.REJECTED_CODE, List.of("nbtMalformed"));
        }
        MmNbtSnapshot nbt = nbtResult.snapshot();
        TreeSet<String> denied = new TreeSet<>();
        TreeSet<String> notes = new TreeSet<>();
        if (!nbtResult.ok()) {
            denied.add("RTS-BLD-028:nbtRejected");
            notes.addAll(nbtResult.notes());
        }
        if (nbt.placeMode().isEmpty()) {
            denied.add("RTS-BLD-028:placeModeMissing");
        }
        if (nbt.arraySpan().isEmpty()) {
            denied.add("RTS-BLD-028:arraySpanMissing");
        }
        if (nbt.transform().isEmpty()) {
            denied.add("RTS-BLD-028:transformMissing");
        }
        if (nbt.charge().isEmpty()) {
            denied.add("RTS-BLD-028:chargeMissing");
        }
        if (nbt.installedUpgrades().isEmpty()) {
            denied.add("RTS-BLD-028:upgradesMissing");
        }

        MmSelection selection = MmSelection.from(nbt);
        MmCoordinates.Result coordinates = MmCoordinates.resolve(selection, selectionDimension,
                MmCoordinates.WORLD_COORDINATE_LIMIT);
        if (!coordinates.valid()) {
            denied.add("RTS-BLD-028:coordinateOutOfRange");
            notes.addAll(coordinates.notes());
        }
        Set<String> upgrades = nbt.installedUpgrades().orElse(Set.of());
        MmPermission permission = MmPermissionReader.read(facts);
        MmCapabilityEvaluator.Input capabilityInput = new MmCapabilityEvaluator.Input(
                facts.tier(), nbt.charge().orElse(0L), Boolean.TRUE.equals(facts.energySufficient()),
                nbt.placeMode().orElse(""), upgrades, facts.modes(), facts.rangeBlocks(), permission);
        MmCapabilityEvaluator.Result capabilityResult = MmCapabilityEvaluator.evaluate(capabilityInput,
                requirements);
        denied.addAll(capabilityResult.deniedReasons());

        TreeSet<String> evidenceCodes = new TreeSet<>();
        TreeSet<GridPos> rejectedPositions = new TreeSet<>((left, right) -> {
            int byX = Integer.compare(left.x(), right.x());
            if (byX != 0) {
                return byX;
            }
            int byY = Integer.compare(left.y(), right.y());
            return byY != 0 ? byY : Integer.compare(left.z(), right.z());
        });
        int checkedCells = 0;
        if (coordinates.valid() && facts.rangeBlocks() > 0) {
            MmRangeCheck.Result range = MmRangeCheck.check(coordinates, snapshot, facts.rangeBlocks());
            checkedCells = range.checkedCells();
            denied.addAll(range.deniedReasons());
            evidenceCodes.addAll(range.evidenceCodes());
            for (MmRangeCheck.RejectedCell cell : range.rejectedCells()) {
                rejectedPositions.add(cell.pos());
            }
        }
        List<String> deniedList = new ArrayList<>(denied);
        boolean hasCapabilityDenial = false;
        boolean hasRangeDenial = false;
        for (String reason : deniedList) {
            int separator = reason.indexOf(':');
            String code = separator < 0 ? reason : reason.substring(0, separator);
            if (code.startsWith("RTS-BLD-")) {
                evidenceCodes.add(code);
            }
            if (reason.startsWith(MmEvidence.CODE_MM_CAPABILITY_DENIED + ":")) {
                hasCapabilityDenial = true;
            } else if (reason.startsWith(MmEvidence.CODE_MM_OUT_OF_RANGE + ":")
                    || reason.startsWith(MmRangeCheck.CODE_DIMENSION_MISMATCH + ":")
                    || reason.startsWith(MmRangeCheck.CODE_CHUNK_UNLOADED + ":")) {
                hasRangeDenial = true;
            }
        }
        String primaryCode = hasCapabilityDenial ? MmEvidence.CODE_MM_CAPABILITY_DENIED
                : hasRangeDenial ? MmEvidence.CODE_MM_OUT_OF_RANGE : "";
        boolean canExecute = deniedList.isEmpty();
        boolean readOnly = !canExecute;
        long charge = nbt.charge().orElse(0L);
        boolean energySufficient = Boolean.TRUE.equals(facts.energySufficient());
        ToolCapability capability = new ToolCapability(ToolKind.MATTER_MANIPULATOR, readOnly, canExecute,
                facts.tier(), facts.rangeBlocks(), charge, energySufficient, facts.modes(), deniedList);
        Transform transform = nbt.transform().orElse(MmTransformReader.placeholder());
        GridPos arraySpan = nbt.arraySpan().orElse(new GridPos(0, 0, 0));
        MmState state = new MmState(true, descriptor.modVersion(), ToolKind.MATTER_MANIPULATOR, facts.tier(),
                nbt.placeMode().orElse(""), nbt.coordA(), nbt.coordB(), nbt.coordC(), arraySpan, transform,
                charge, upgrades, deniedList, snapshot.tick(), STATE_SOURCE);
        MmEvidence evidence = new MmEvidence(snapshot.tick(), snapshot.revision(), snapshot.dimension(),
                facts.source(), descriptor.modVersion(), primaryCode, new ArrayList<>(evidenceCodes),
                new ArrayList<>(notes), new ArrayList<>(rejectedPositions), checkedCells);
        MmStateValidator.requireValid(state, capability);
        return new ReadResult(descriptor, state, capability, evidence, primaryCode, deniedList);
    }

    private ReadResult unavailable(WorldSnapshot snapshot, MmModDescriptor descriptor, String reason,
            String note) {
        List<String> denied = List.of(reason);
        MmState state = new MmState(false, descriptor.modVersion(), ToolKind.MATTER_MANIPULATOR, 0, "",
                java.util.Optional.empty(), java.util.Optional.empty(), java.util.Optional.empty(),
                new GridPos(0, 0, 0), MmTransformReader.placeholder(), 0L, Set.of(), denied, snapshot.tick(),
                STATE_SOURCE);
        ToolCapability capability = new ToolCapability(ToolKind.MATTER_MANIPULATOR, true, false, 0, 0, 0L,
                false, Set.of(), denied);
        MmEvidence evidence = new MmEvidence(snapshot.tick(), snapshot.revision(), snapshot.dimension(),
                descriptor.source(), descriptor.modVersion(), MmEvidence.CODE_MM_UNAVAILABLE,
                List.of(MmEvidence.CODE_MM_UNAVAILABLE), List.of(note), List.of(), 0);
        MmStateValidator.requireValid(state, capability);
        return new ReadResult(descriptor, state, capability, evidence, MmEvidence.CODE_MM_UNAVAILABLE, denied);
    }
}
