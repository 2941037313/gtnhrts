package com.gtnhrts.rts.architect.mm.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Transform;
import com.gtnhrts.rts.api.build.MmState;
import com.gtnhrts.rts.api.build.ToolCapability;
import com.gtnhrts.rts.api.build.ToolKind;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** P100 adapter contract tests: boundaries 1, 2, 7, 8 and end-to-end read-only projection. */
final class MmReadOnlyAdapterTest {

    static final class Fixtures {
        static final String SOURCE = "test-probe";
        static final String MM_TOOLTIP = "Matter Manipulator\nowner=ALLOW security=ALLOW claim=ALLOW ae=ALLOW uplink=ALLOW";

        private Fixtures() {
        }

        static Map<String, Object> grid(int x, int y, int z) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("x", x);
            map.put("y", y);
            map.put("z", z);
            return map;
        }

        static Map<String, Object> transform(String forward, String up, Object mirrorMask) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("forward", forward);
            map.put("up", up);
            map.put("mirrorMask", mirrorMask);
            return map;
        }

        static Map<String, Object> fullNbt() {
            Map<String, Object> nbt = new LinkedHashMap<>();
            nbt.put("placeMode", "MOVING");
            nbt.put("coordA", grid(1, 64, 0));
            nbt.put("coordB", grid(2, 64, 0));
            nbt.put("coordC", grid(3, 64, 0));
            nbt.put("arraySpan", grid(2, 0, -1));
            nbt.put("transform", transform("south", "up", 5));
            nbt.put("cable", "mm:wire");
            nbt.put("charge", 125L);
            nbt.put("installedUpgrades", new ArrayList<>());
            return nbt;
        }

        static MmHeldItemProbe.Facts facts(boolean present, String registryName, String className, String tooltip,
                String chat, String version, int tier, int rangeBlocks, Boolean energySufficient, Set<String> modes,
                Map<String, Object> nbt) {
            return new MmHeldItemProbe.Facts(present, registryName, className, tooltip, chat, version, tier,
                    rangeBlocks, energySufficient, modes, nbt, SOURCE);
        }

        static MmHeldItemProbe.Facts goodFacts() {
            return facts(true, "mm:matter_manipulator", "com.example.MatterManipulatorItem", MM_TOOLTIP, "",
                    "0.1.77", 2, 8, true, Set.of("MOVING"), fullNbt());
        }

        static BlockView block(BlockPos pos, boolean loaded) {
            return new BlockView(pos, loaded ? "minecraft:stone" : "", "", loaded, loaded, loaded, false,
                    loaded, loaded, Set.of(), new Observation(5L, 1L, "test", Confidence.OBSERVED));
        }

        static WorldSnapshot snapshot(int dimension, long revision, long tick, BlockPos eye,
                Map<BlockPos, Boolean> blocks) {
            List<BlockView> views = new ArrayList<>();
            for (Map.Entry<BlockPos, Boolean> entry : blocks.entrySet()) {
                views.add(block(entry.getKey(), entry.getValue()));
            }
            WorldPos eyePos = new WorldPos(dimension, eye);
            PlayerView player = new PlayerView(eyePos, eyePos, BlockFace.NORTH, true, false, 0L);
            return new WorldSnapshot(revision, dimension, tick,
                    new Observation(tick, revision, "test", Confidence.OBSERVED), player, views, List.of());
        }

        static Map<BlockPos, Boolean> goodBlocks() {
            Map<BlockPos, Boolean> blocks = new LinkedHashMap<>();
            blocks.put(new BlockPos(1, 64, 0), true);
            blocks.put(new BlockPos(2, 64, 0), true);
            blocks.put(new BlockPos(3, 64, 0), true);
            return blocks;
        }

        static WorldSnapshot goodSnapshot() {
            return snapshot(0, 1L, 40L, new BlockPos(0, 64, 0), goodBlocks());
        }
    }

    @Test
    void absentNonMmUnknownVersionAndMalformedProbeAllYield027WithoutUsableState() {
        WorldSnapshot snapshot = Fixtures.goodSnapshot();
        MmReadOnlyAdapter adapter = new MmReadOnlyAdapter(
                MmHeldItemProbe.fixed(MmHeldItemProbe.Facts.absent(Fixtures.SOURCE)));
        MmReadOnlyAdapter.ReadResult absent = adapter.read(snapshot);
        assertEquals("RTS-BLD-027", absent.primaryCode());
        assertFalse(absent.success());
        assertFalse(absent.descriptor().detected());
        assertFalse(absent.descriptor().compatible());
        assertFalse(absent.state().detected());
        assertFalse(absent.capability().canExecute());
        assertTrue(absent.capability().readOnly());
        assertEquals(List.of("RTS-BLD-027:notMatterManipulator"), absent.deniedReasons());
        assertEquals(absent.deniedReasons(), absent.state().deniedReasons());
        assertEquals(absent.deniedReasons(), absent.capability().deniedReasons());
        assertEquals("RTS-BLD-027", absent.evidence().primaryCode());
        assertEquals(List.of("RTS-BLD-027"), absent.evidence().codes());
        assertEquals(40L, absent.evidence().observedAtTick());
        assertEquals(1L, absent.evidence().worldRevision());
        assertTrue(absent.state().coordA().isEmpty());
        assertEquals("", absent.state().placeMode());
        assertEquals(0L, absent.state().charge());
        assertTrue(MmStateValidator.isValid(absent.state(), absent.capability()));

        MmReadOnlyAdapter nonMm = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(Fixtures.facts(true,
                "minecraft:stick", "net.minecraft.item.ItemStick", "Stick", "", "0.1.77", 1, 4, true,
                Set.of(), new LinkedHashMap<>())));
        MmReadOnlyAdapter.ReadResult stick = nonMm.read(snapshot);
        assertEquals("RTS-BLD-027", stick.primaryCode());
        assertFalse(stick.descriptor().detected());
        assertTrue(stick.deniedReasons().contains("RTS-BLD-027:notMatterManipulator"));

        MmReadOnlyAdapter oldVersion = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(Fixtures.facts(true,
                "mm:matter_manipulator", "com.example.MatterManipulatorItem", Fixtures.MM_TOOLTIP, "", "0.1.76",
                2, 8, true, Set.of("MOVING"), Fixtures.fullNbt())));
        MmReadOnlyAdapter.ReadResult mismatch = oldVersion.read(snapshot);
        assertEquals("RTS-BLD-027", mismatch.primaryCode());
        assertTrue(mismatch.descriptor().detected());
        assertFalse(mismatch.descriptor().compatible());
        assertEquals("0.1.76", mismatch.descriptor().modVersion());
        assertFalse(mismatch.state().detected());
        assertTrue(mismatch.deniedReasons().contains("RTS-BLD-027:versionMismatch"));
        assertTrue(mismatch.evidence().notes().contains("versionMismatch"));
        assertTrue(MmStateValidator.isValid(mismatch.state(), mismatch.capability()));

        MmReadOnlyAdapter unknownVersion = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(Fixtures.facts(true,
                "", "com.example.MatterManipulatorItem", "", "", "", 2, 8, true, Set.of("MOVING"),
                Fixtures.fullNbt())));
        MmReadOnlyAdapter.ReadResult versionUnknown = unknownVersion.read(snapshot);
        assertEquals("RTS-BLD-027", versionUnknown.primaryCode());
        assertTrue(versionUnknown.descriptor().detected());
        assertFalse(versionUnknown.descriptor().compatible());
        assertTrue(versionUnknown.deniedReasons().contains("RTS-BLD-027:versionUnknown"));

        // Detection can come from any observed registry/class/tooltip/chat marker, never from NBT.
        assertTrue(MmProbe.inspect(Fixtures.facts(true, "", "com.example.MatterManipulatorItem", "", "",
                "0.1.77", 1, 1, true, Set.of(), Map.of())).usable());
        assertTrue(MmProbe.inspect(Fixtures.facts(true, "mm:matter-manipulator", "", "", "", "0.1.77", 1, 1,
                true, Set.of(), Map.of())).usable());
        assertTrue(MmProbe.inspect(Fixtures.facts(true, "mod:item", "Item", "Some Matter Manipulator", "",
                "0.1.77", 1, 1, true, Set.of(), Map.of())).usable());
        assertTrue(MmProbe.inspect(Fixtures.facts(true, "", "", "", "chat: matter manipulator", "0.1.77", 1, 1,
                true, Set.of(), Map.of())).usable());
        assertFalse(MmProbe.inspect(Fixtures.facts(false, "mm:matter_manipulator", "MatterManipulator", "", "",
                "0.1.77", 1, 1, true, Set.of(), Map.of())).detected());
    }

    @Test
    void successfulReadBuildsAllFieldsAndNeverMutatesOrRetainsMutableInput() {
        Map<String, Object> raw = Fixtures.fullNbt();
        Map<String, Object> before = Fixtures.fullNbt();
        MmHeldItemProbe.Facts facts = Fixtures.facts(true, "mm:matter_manipulator",
                "com.example.MatterManipulatorItem", Fixtures.MM_TOOLTIP, "", "0.1.77", 2, 8, true,
                Set.of("MOVING"), raw);
        MmReadOnlyAdapter adapter = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(facts));
        WorldSnapshot snapshot = Fixtures.goodSnapshot();
        MmReadOnlyAdapter.ReadResult result = adapter.read(snapshot);

        assertTrue(result.success());
        assertEquals("", result.primaryCode());
        assertTrue(result.deniedReasons().isEmpty());
        assertTrue(result.descriptor().detected());
        assertTrue(result.descriptor().compatible());
        assertEquals("0.1.77", result.descriptor().modVersion());
        MmState state = result.state();
        assertTrue(state.detected());
        assertEquals("0.1.77", state.modVersion());
        assertEquals(ToolKind.MATTER_MANIPULATOR, state.kind());
        assertEquals(2, state.tier());
        assertEquals("MOVING", state.placeMode());
        assertEquals(Optional.of(new GridPos(1, 64, 0)), state.coordA());
        assertEquals(Optional.of(new GridPos(2, 64, 0)), state.coordB());
        assertEquals(Optional.of(new GridPos(3, 64, 0)), state.coordC());
        assertEquals(new GridPos(2, 0, -1), state.arraySpan());
        assertEquals(new Transform(Face.SOUTH, Face.UP, 5), state.transform());
        assertEquals(125L, state.charge());
        assertTrue(state.upgrades().isEmpty());
        assertTrue(state.deniedReasons().isEmpty());
        assertEquals(40L, state.observedAtTick());
        assertEquals(MmReadOnlyAdapter.STATE_SOURCE, state.source());
        assertThrows(UnsupportedOperationException.class, () -> state.upgrades().add("speed"));

        ToolCapability capability = result.capability();
        assertEquals(ToolKind.MATTER_MANIPULATOR, capability.kind());
        assertFalse(capability.readOnly());
        assertTrue(capability.canExecute());
        assertEquals(2, capability.tier());
        assertEquals(8, capability.rangeBlocks());
        assertEquals(125L, capability.charge());
        assertTrue(capability.energySufficient());
        assertEquals(Set.of("MOVING"), capability.modes());
        assertTrue(capability.deniedReasons().isEmpty());
        assertTrue(MmStateValidator.isValid(state, capability));
        assertTrue(MmStateValidator.problems(state, capability).isEmpty());

        MmEvidence evidence = result.evidence();
        assertEquals(40L, evidence.observedAtTick());
        assertEquals(1L, evidence.worldRevision());
        assertEquals(0, evidence.dimension());
        assertEquals(Fixtures.SOURCE, evidence.source());
        assertEquals("0.1.77", evidence.modVersion());
        assertEquals("", evidence.primaryCode());
        assertTrue(evidence.codes().isEmpty());
        assertTrue(evidence.notes().isEmpty());
        assertTrue(evidence.rejectedCells().isEmpty());
        assertEquals(3, evidence.checkedCells());
        assertTrue(evidence.success());

        // Read-only boundary 8: raw input compound is unchanged and snapshot holds value copies only.
        assertEquals(before, raw);
        raw.put("placeMode", "TAMPERED");
        ((Map<?, ?>) raw.get("coordA")).toString();
        assertEquals("MOVING", state.placeMode());
        assertEquals(Optional.of(new GridPos(1, 64, 0)), state.coordA());
        assertTrue(result.evidence().success());
    }

    @Test
    void everyReadReprobesAgainAndNeverCachesASuccessfulObservation() {
        AtomicInteger reads = new AtomicInteger();
        MmHeldItemProbe.Facts good = Fixtures.goodFacts();
        MmHeldItemProbe probe = () -> {
            int call = reads.incrementAndGet();
            if (call == 1) {
                return good;
            }
            if (call == 2) {
                return MmHeldItemProbe.Facts.absent(Fixtures.SOURCE);
            }
            return Fixtures.facts(true, "mm:matter_manipulator", "com.example.MatterManipulatorItem",
                    Fixtures.MM_TOOLTIP, "", "0.1.77", 3, 6, true, Set.of("MOVING"), Fixtures.fullNbt());
        };
        MmReadOnlyAdapter adapter = new MmReadOnlyAdapter(probe);
        WorldSnapshot firstSnapshot = Fixtures.snapshot(0, 1L, 40L, new BlockPos(0, 64, 0),
                Fixtures.goodBlocks());
        WorldSnapshot secondSnapshot = Fixtures.snapshot(0, 2L, 41L, new BlockPos(0, 64, 0),
                Fixtures.goodBlocks());
        WorldSnapshot thirdSnapshot = Fixtures.snapshot(0, 3L, 42L, new BlockPos(0, 64, 0),
                Fixtures.goodBlocks());

        MmReadOnlyAdapter.ReadResult first = adapter.read(firstSnapshot);
        assertTrue(first.success());
        assertEquals(40L, first.state().observedAtTick());
        assertEquals(1, reads.get());

        // Swapping away the MM must be observed immediately; the previous success is not reused.
        MmReadOnlyAdapter.ReadResult second = adapter.read(secondSnapshot);
        assertEquals("RTS-BLD-027", second.primaryCode());
        assertFalse(second.success());
        assertEquals(41L, second.evidence().observedAtTick());
        assertEquals(2, reads.get());

        MmReadOnlyAdapter.ReadResult third = adapter.read(thirdSnapshot);
        assertTrue(third.success());
        assertEquals(3, third.state().tier());
        assertEquals(6, third.capability().rangeBlocks());
        assertEquals(42L, third.state().observedAtTick());
        assertEquals(3, reads.get());
        assertEquals(3, third.evidence().checkedCells());
        // A fresh adapter has no hidden static cache either.
        assertTrue(new MmReadOnlyAdapter(MmHeldItemProbe.fixed(good)).read(firstSnapshot).success());
    }

    @Test
    void probeExceptionOrLinkageFailureDegradesTo027WithoutLeakingExceptionText() {
        WorldSnapshot snapshot = Fixtures.goodSnapshot();
        MmReadOnlyAdapter throwing = new MmReadOnlyAdapter(() -> {
            throw new IllegalStateException("secret failure text");
        });
        MmReadOnlyAdapter.ReadResult runtime = throwing.read(snapshot);
        assertEquals("RTS-BLD-027", runtime.primaryCode());
        assertTrue(runtime.deniedReasons().contains("RTS-BLD-027:probeFailed"));
        assertTrue(runtime.evidence().notes().contains("probeFailed"));
        assertFalse(runtime.deniedReasons().toString().contains("secret"));
        assertFalse(runtime.evidence().toString().contains("secret"));
        assertTrue(MmStateValidator.isValid(runtime.state(), runtime.capability()));

        MmReadOnlyAdapter linkage = new MmReadOnlyAdapter(() -> {
            throw new LinkageError("NoSuchMmClass with secret detail");
        });
        MmReadOnlyAdapter.ReadResult linked = linkage.read(snapshot);
        assertEquals("RTS-BLD-027", linked.primaryCode());
        assertTrue(linked.deniedReasons().contains("RTS-BLD-027:probeFailed"));
        assertFalse(linked.evidence().toString().contains("secret"));

        MmReadOnlyAdapter nullFacts = new MmReadOnlyAdapter(() -> null);
        MmReadOnlyAdapter.ReadResult nullResult = nullFacts.read(snapshot);
        assertEquals("RTS-BLD-027", nullResult.primaryCode());
        assertTrue(nullResult.deniedReasons().contains("RTS-BLD-027:probeFailed"));
        assertEquals("probe-failed", nullResult.descriptor().source());

        MmReadOnlyAdapter assertionFailure = new MmReadOnlyAdapter(() -> {
            throw new AssertionError("adapter probe invariant failed");
        });
        MmReadOnlyAdapter.ReadResult asserted = assertionFailure.read(snapshot);
        assertEquals("RTS-BLD-027", asserted.primaryCode());
        assertTrue(asserted.deniedReasons().contains("RTS-BLD-027:probeFailed"));
        assertFalse(asserted.evidence().toString().contains("secret"));
        assertThrows(NullPointerException.class, () -> new MmReadOnlyAdapter(null));
    }

    @Test
    void missingOrMalformedNbtInvalidTransformCoordinatesModeAndUpgradeYield028() {
        WorldSnapshot snapshot = Fixtures.goodSnapshot();
        MmReadOnlyAdapter adapter = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(Fixtures.facts(true,
                "mm:matter_manipulator", "com.example.MatterManipulatorItem", Fixtures.MM_TOOLTIP, "",
                "0.1.77", 2, 8, true, Set.of("MOVING"), Map.of())));
        MmReadOnlyAdapter.ReadResult emptyNbt = adapter.read(snapshot);
        assertEquals("RTS-BLD-028", emptyNbt.primaryCode());
        assertTrue(emptyNbt.state().detected());
        assertFalse(emptyNbt.capability().canExecute());
        assertTrue(emptyNbt.capability().readOnly());
        for (String reason : List.of("RTS-BLD-028:placeModeMissing", "RTS-BLD-028:arraySpanMissing",
                "RTS-BLD-028:transformMissing", "RTS-BLD-028:chargeMissing",
                "RTS-BLD-028:upgradesMissing")) {
            assertTrue(emptyNbt.deniedReasons().contains(reason), reason);
        }
        assertEquals(emptyNbt.deniedReasons(), emptyNbt.state().deniedReasons());
        assertEquals(emptyNbt.deniedReasons(), emptyNbt.capability().deniedReasons());
        assertEquals("RTS-BLD-028", emptyNbt.evidence().primaryCode());
        assertTrue(emptyNbt.evidence().hasCode("RTS-BLD-028"));
        assertTrue(MmStateValidator.isValid(emptyNbt.state(), emptyNbt.capability()));

        // Malformed NBT / invalid transform are rejected by the bounded whitelist reader.
        Map<String, Object> badTransform = Fixtures.fullNbt();
        badTransform.put("transform", Fixtures.transform("UP", "DOWN", 0));
        MmReadOnlyAdapter.ReadResult invalidTransform = new MmReadOnlyAdapter(
                MmHeldItemProbe.fixed(Fixtures.facts(true, "mm:matter_manipulator",
                        "com.example.MatterManipulatorItem", Fixtures.MM_TOOLTIP, "", "0.1.77", 2, 8, true,
                        Set.of("MOVING"), badTransform))).read(snapshot);
        assertEquals("RTS-BLD-028", invalidTransform.primaryCode());
        assertTrue(invalidTransform.deniedReasons().contains("RTS-BLD-028:nbtRejected"));
        assertTrue(invalidTransform.deniedReasons().contains("RTS-BLD-028:transformMissing"));
        assertTrue(invalidTransform.evidence().notes().contains("invalidTransform:notOrthogonal"));
        assertTrue(MmStateValidator.isValid(invalidTransform.state(), invalidTransform.capability()));

        Map<String, Object> malformedType = Fixtures.fullNbt();
        malformedType.put("placeMode", 17);
        MmReadOnlyAdapter.ReadResult badType = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(Fixtures.facts(true,
                "mm:matter_manipulator", "com.example.MatterManipulatorItem", Fixtures.MM_TOOLTIP, "", "0.1.77",
                2, 8, true, Set.of("MOVING"), malformedType))).read(snapshot);
        assertEquals("RTS-BLD-028", badType.primaryCode());
        assertTrue(badType.deniedReasons().contains("RTS-BLD-028:nbtRejected"));
        assertTrue(badType.evidence().notes().contains("invalidPlaceMode"));

        // Coordinate outside the integer-safe world limit is denied, never clamped.
        Map<String, Object> farCoord = Fixtures.fullNbt();
        farCoord.put("coordA", Fixtures.grid(30_000_001, 64, 0));
        MmReadOnlyAdapter.ReadResult coordinate = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(Fixtures.facts(true,
                "mm:matter_manipulator", "com.example.MatterManipulatorItem", Fixtures.MM_TOOLTIP, "", "0.1.77",
                2, 8, true, Set.of("MOVING"), farCoord))).read(snapshot);
        assertEquals("RTS-BLD-028", coordinate.primaryCode());
        assertTrue(coordinate.deniedReasons().contains("RTS-BLD-028:coordinateOutOfRange"));
        assertTrue(coordinate.evidence().notes().contains("coordinateOutOfRange:coordA"));
        assertFalse(coordinate.capability().canExecute());

        // Unknown mode and unknown upgrade are denied and never participate in guidance.
        Map<String, Object> unknownMode = Fixtures.fullNbt();
        unknownMode.put("placeMode", "TELEPORT");
        MmReadOnlyAdapter.ReadResult mode = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(Fixtures.facts(true,
                "mm:matter_manipulator", "com.example.MatterManipulatorItem", Fixtures.MM_TOOLTIP, "", "0.1.77",
                2, 8, true, Set.of("MOVING"), unknownMode))).read(snapshot);
        assertEquals("RTS-BLD-028", mode.primaryCode());
        assertTrue(mode.deniedReasons().contains("RTS-BLD-028:modeUnknown:TELEPORT"));
        assertEquals("TELEPORT", mode.state().placeMode());
        assertFalse(mode.capability().canExecute());

        Map<String, Object> unknownUpgrade = Fixtures.fullNbt();
        unknownUpgrade.put("installedUpgrades", List.of("warp"));
        MmReadOnlyAdapter.ReadResult upgrade = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(Fixtures.facts(true,
                "mm:matter_manipulator", "com.example.MatterManipulatorItem", Fixtures.MM_TOOLTIP, "", "0.1.77",
                2, 8, true, Set.of("MOVING"), unknownUpgrade))).read(snapshot);
        assertEquals("RTS-BLD-028", upgrade.primaryCode());
        assertTrue(upgrade.deniedReasons().contains("RTS-BLD-028:unknownUpgrade:warp"));
        assertTrue(upgrade.state().upgrades().contains("warp"));
        assertTrue(MmStateValidator.isValid(upgrade.state(), upgrade.capability()));
    }

    @Test
    void stateValidatorRejectsTamperedContradictionsAndRequireValidThrows() {
        MmReadOnlyAdapter.ReadResult good = new MmReadOnlyAdapter(MmHeldItemProbe.fixed(Fixtures.goodFacts()))
                .read(Fixtures.goodSnapshot());
        assertTrue(MmStateValidator.isValid(good.state(), good.capability()));

        MmState undetectedWithoutDenial = new MmState(false, "", ToolKind.MATTER_MANIPULATOR, 1, "MOVING",
                Optional.empty(), Optional.empty(), Optional.empty(), new GridPos(0, 0, 0),
                MmTransformReader.placeholder(), 10L, Set.of(), List.of(), 1L, "test");
        ToolCapability silent = new ToolCapability(ToolKind.MATTER_MANIPULATOR, true, false, 1, 8, 10L, true,
                Set.of("MOVING"), List.of());
        List<String> silentProblems = MmStateValidator.problems(undetectedWithoutDenial, silent);
        assertTrue(silentProblems.contains("undetectedWithoutDenial"));
        assertTrue(silentProblems.contains("nonExecutableWithoutDenial"));
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> MmStateValidator.requireValid(undetectedWithoutDenial, silent));
        assertTrue(failure.getMessage().contains("undetectedWithoutDenial"));

        MmState executableWithInvalidTransform = new MmState(true, "0.1.77", ToolKind.MATTER_MANIPULATOR, 1,
                "MOVING", Optional.empty(), Optional.empty(), Optional.empty(), new GridPos(0, 0, 0),
                new Transform(Face.UP, Face.UP, 0), 10L, Set.of(), List.of(), 1L, "test");
        ToolCapability executable = new ToolCapability(ToolKind.MATTER_MANIPULATOR, false, true, 1, 8, 10L,
                true, Set.of("MOVING"), List.of());
        List<String> invalidProblems = MmStateValidator.problems(executableWithInvalidTransform, executable);
        assertTrue(invalidProblems.contains("executableWithInvalidTransform"));
        assertTrue(invalidProblems.contains("invalidTransformWithoutDenial"));

        MmState mismatchedDenial = new MmState(good.state().detected(), good.state().modVersion(),
                ToolKind.MATTER_MANIPULATOR, good.state().tier(), good.state().placeMode(), good.state().coordA(),
                good.state().coordB(), good.state().coordC(), good.state().arraySpan(), good.state().transform(),
                good.state().charge(), good.state().upgrades(), List.of("RTS-BLD-028:tampered"), 1L, "test");
        List<String> mismatch = MmStateValidator.problems(mismatchedDenial, good.capability());
        assertTrue(mismatch.contains("deniedReasonsMismatch"));
        assertFalse(mismatch.isEmpty());
        assertFalse(MmStateValidator.isValid(undetectedWithoutDenial, silent));
        assertThrows(NullPointerException.class, () -> MmStateValidator.problems(null, good.capability()));
        assertThrows(NullPointerException.class, () -> MmStateValidator.problems(good.state(), null));
    }
}
