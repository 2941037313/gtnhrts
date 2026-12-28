package com.gtnhrts.rts.automation.tinkers;

import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickReceipt;
import com.gtnhrts.rts.api.interact.ClickStatus;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.CloseReceipt;
import com.gtnhrts.rts.api.interact.CloseStatus;
import com.gtnhrts.rts.api.interact.CursorView;
import com.gtnhrts.rts.api.interact.InteractionPort;
import com.gtnhrts.rts.api.interact.InteractionSession;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.interact.OpenPolicy;
import com.gtnhrts.rts.api.interact.SessionState;
import com.gtnhrts.rts.api.interact.SlotRole;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSlot;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.api.plan.ToolJobState;
import com.gtnhrts.rts.api.plan.ToolOperation;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Shared pure fixtures and fakes; contains no Minecraft classes and performs no real I/O. */
final class TinkersTestSupport {
    static final StorageId STORAGE = new StorageId("tinkers-test:storage");
    static final SlotRef SLOT = new SlotRef(STORAGE, 0);
    static final ItemKey DIAMOND = ItemKey.of("minecraft:diamond", 0, "");
    static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot", 0, "");
    static final ItemKey MOLD = ItemKey.of("tconstruct:cast", 0, "");
    static final ItemKey UPGRADE = ItemKey.of("tconstruct:upgrade", 0, "");
    static final ItemKey HEAD = ItemKey.of("tconstruct:part.head", 0, "");
    static final ItemKey HANDLE = ItemKey.of("tconstruct:part.handle", 0, "");
    static final FluidKey LAVA = FluidKey.of("lava", "");
    static final FluidKey MANYULI = FluidKey.of("manyullyn", "");

    private TinkersTestSupport() { }

    static TinkersToolState tool(String id, String toolClass, String headMaterial, int durability) {
        return new TinkersToolState(id, ItemKey.of("tconstruct:tool." + toolClass, 0, "n"),
                SLOT, toolClass,
                List.of(new TinkersToolState.Part("head", headMaterial, HEAD, 0),
                        new TinkersToolState.Part("handle", "wood", HANDLE, 0)),
                durability, 100, List.of(), 2, "hotbar", 10L, 1L);
    }

    static TinkersToolState withHead(TinkersToolState tool, String material) {
        List<TinkersToolState.Part> parts = new ArrayList<>();
        for (TinkersToolState.Part part : tool.parts()) {
            parts.add(part.slot().equals("head")
                    ? new TinkersToolState.Part("head", material, HEAD, 0) : part);
        }
        return new TinkersToolState(tool.toolId(), tool.itemKey(), tool.sourceSlot(), tool.toolClass(),
                parts, tool.durability(), tool.maxDurability(), tool.modifiers(), tool.freeUpgradeSlots(),
                tool.heldIn(), tool.observedAtTick() + 1, tool.revision() + 1);
    }

    static TinkersToolState withModifier(TinkersToolState tool, String modifierId, int level) {
        List<TinkersToolState.Modifier> modifiers = new ArrayList<>(tool.modifiers());
        modifiers.add(new TinkersToolState.Modifier(modifierId, level, 0));
        return new TinkersToolState(tool.toolId(), tool.itemKey(), tool.sourceSlot(), tool.toolClass(),
                tool.parts(), tool.durability(), tool.maxDurability(), modifiers,
                Math.max(0, tool.freeUpgradeSlots() - 1), tool.heldIn(), tool.observedAtTick() + 1,
                tool.revision() + 1);
    }

    static TinkersToolState withDurability(TinkersToolState tool, int durability) {
        return new TinkersToolState(tool.toolId(), tool.itemKey(), tool.sourceSlot(), tool.toolClass(),
                tool.parts(), durability, tool.maxDurability(), tool.modifiers(), tool.freeUpgradeSlots(),
                tool.heldIn(), tool.observedAtTick() + 1, tool.revision() + 1);
    }

    static TinkersStation station(TinkersStationType type) {
        InteractionTarget target = new InteractionTarget(new WorldPos(0, new BlockPos(1, 2, 3)),
                BlockFace.UP, "tconstruct." + type.name().toLowerCase(), Set.of("tinkers.workshop"), 5000L);
        return new TinkersStation("station:" + type.name().toLowerCase(), type, target, true, true, 1L);
    }

    static List<TinkersStation> allStations() {
        List<TinkersStation> out = new ArrayList<>();
        for (TinkersStationType type : TinkersStationType.values()) out.add(station(type));
        return List.copyOf(out);
    }

    static TinkersStep step(String id, ToolOperation operation, TinkersStationType station,
            Map<ItemKey, Integer> consumeItems, Map<FluidKey, Integer> consumeFluids,
            Map<ItemKey, Integer> reusableItems, List<String> dependsOn) {
        return new TinkersStep(id, operation, station, "rts.automation.tinkers.step.operateStation", "", "", "",
                consumeItems, consumeFluids, reusableItems, Map.of(), dependsOn, 0, ClickKind.PICKUP, 0, 1);
    }

    /** Multi-step planner recipe: part builder first, tool station second. */
    static TinkersRecipe multiStepReplaceRecipe() {
        return new TinkersRecipe("tinkers:replace-head-diamond", ToolOperation.REPLACE_PART, "pickaxe",
                "head", "diamond", "", List.of(
                step("make-part", ToolOperation.REPLACE_PART, TinkersStationType.PART_BUILDER,
                        Map.of(DIAMOND, 1), Map.of(), Map.of(MOLD, 1), List.of()),
                step("fit-part", ToolOperation.REPLACE_PART, TinkersStationType.TOOL_STATION,
                        Map.of(), Map.of(), Map.of(), List.of("make-part"))));
    }

    /** Single-step recipe used by focused driver tests; its click changes the observed tool. */
    static TinkersRecipe singleStepReplaceRecipe() {
        return new TinkersRecipe("tinkers:tool-station-replace-head", ToolOperation.REPLACE_PART, "pickaxe",
                "head", "diamond", "", List.of(step("fit-part", ToolOperation.REPLACE_PART,
                TinkersStationType.TOOL_STATION, Map.of(DIAMOND, 1), Map.of(), Map.of(), List.of())));
    }

    static TinkersRecipe singleStepNewBuildRecipe() {
        return new TinkersRecipe("tinkers:tool-station-build-pickaxe", ToolOperation.BUILD_NEW, "pickaxe",
                "", "", "", List.of(step("assemble-new", ToolOperation.BUILD_NEW,
                TinkersStationType.TOOL_STATION, Map.of(IRON, 2, DIAMOND, 1), Map.of(), Map.of(), List.of())));
    }

    static TinkersRecipe upgradeRecipe() {
        return new TinkersRecipe("tinkers:tool-station-upgrade", ToolOperation.REPLACE_PART, "pickaxe",
                "", "", "diamond", List.of(step("apply-upgrade", ToolOperation.REPLACE_PART,
                TinkersStationType.TOOL_STATION, Map.of(UPGRADE, 1), Map.of(), Map.of(), List.of())));
    }

    static TinkersStock fullStock() {
        Map<ItemKey, Integer> items = new LinkedHashMap<>();
        items.put(DIAMOND, 4); items.put(IRON, 4); items.put(MOLD, 1); items.put(UPGRADE, 1);
        return new TinkersStock(items, Map.of(LAVA, 1000));
    }

    static TinkersWorkshopPorts.TinkersObservation observation(TinkersStatus status,
            List<TinkersToolState> tools, List<TinkersStation> stations, TinkersStock stock,
            List<TinkersRecipe> recipes) {
        return new TinkersWorkshopPorts.TinkersObservation(status, tools, stations, stock, recipes, 20L, 3L);
    }

    static final class MemoryJournal implements TinkersWorkshopPorts.Journal {
        private final Map<String, TinkersWorkshopPorts.TinkersJobRecord> records = new LinkedHashMap<>();
        int saves;

        @Override public Optional<TinkersWorkshopPorts.TinkersJobRecord> load(String jobId) {
            return Optional.ofNullable(records.get(jobId));
        }

        @Override public void save(TinkersWorkshopPorts.TinkersJobRecord record) {
            saves++;
            records.put(record.jobId(), record);
        }
    }

    static final class RecordingReservations implements TinkersWorkshopPorts.Reservations {
        final List<String> reserved = new ArrayList<>();
        final List<String> confirmed = new ArrayList<>();
        final List<String> released = new ArrayList<>();
        final Set<String> active = new HashSet<>();
        boolean reject;

        @Override public boolean reserveStep(String jobId, int stepIndex, TinkersStep step) {
            if (reject) return false;
            String key = jobId + ":" + stepIndex;
            if (!active.add(key)) return false;
            reserved.add(key);
            return true;
        }

        @Override public void confirmStep(String jobId, int stepIndex, TinkersStep step) {
            String key = jobId + ":" + stepIndex;
            confirmed.add(key);
            active.remove(key);
        }

        @Override public void releaseStep(String jobId, int stepIndex, String reasonKey) {
            String key = jobId + ":" + stepIndex;
            if (active.remove(key)) released.add(reasonKey);
        }
    }

    /**
     * In-memory C03 port double plus neutral P075 host ports. Tests mutate the observation from an
     * accepted click to simulate the actual tool change; the driver must read it back to succeed.
     */
    static final class FakeWorkshop implements TinkersWorkshopPorts, InteractionPort {
        TinkersWorkshopPorts.TinkersObservation observation;
        final MemoryJournal journal = new MemoryJournal();
        final RecordingReservations reservations = new RecordingReservations();
        final List<ClickOp> clicks = new ArrayList<>();
        final List<OpenPolicy> policies = new ArrayList<>();
        final List<CloseReason> closeReasons = new ArrayList<>();
        final List<String> aborts = new ArrayList<>();
        ClickStatus nextStatus = ClickStatus.ACCEPTED;
        int acceptedCount = 1;
        Runnable onAccepted = () -> { };
        boolean yieldOnNextRead;
        int opens;
        int reads;
        private FakeSession session;
        private WindowSnapshot snapshot;

        FakeWorkshop(TinkersWorkshopPorts.TinkersObservation observation) {
            this.observation = observation;
        }

        @Override public TinkersWorkshopPorts.TinkersObservation observe() { return observation; }
        @Override public InteractionPort interaction() { return this; }
        @Override public TinkersWorkshopPorts.Journal journal() { return journal; }
        @Override public TinkersWorkshopPorts.Reservations reservations() { return reservations; }

        @Override public InteractionSession open(InteractionTarget target, OpenPolicy policy) {
            opens++;
            policies.add(policy);
            WindowIdentity identity = new WindowIdentity(target.pos(), target.expectedType(), 7, opens, 3,
                    "layout-digest");
            session = new FakeSession("session-" + opens, target, identity, opens);
            snapshot = new WindowSnapshot(identity, List.of(
                    new WindowSlot(0, SlotRole.NORMAL, "slot-token-0", 1, 64),
                    new WindowSlot(1, SlotRole.NORMAL, "slot-token-1", 1, 64),
                    new WindowSlot(2, SlotRole.RESULT, "slot-token-2", 1, 64)),
                    new CursorView("", 0), true,
                    new Observation(observation.tick(), observation.revision(), "fake-window", Confidence.CONFIRMED));
            return session;
        }

        @Override public WindowSnapshot read(InteractionSession current) {
            reads++;
            if (yieldOnNextRead && current instanceof FakeSession fake) {
                fake.state = SessionState.YIELDED;
                yieldOnNextRead = false;
            }
            return snapshot;
        }

        @Override public ClickReceipt click(InteractionSession current, ClickOp op) {
            clicks.add(op);
            if (nextStatus == ClickStatus.ACCEPTED) onAccepted.run();
            return new ClickReceipt(op.opId(), nextStatus, nextStatus == ClickStatus.ACCEPTED ? acceptedCount : 0,
                    snapshot.identity(), new Observation(observation.tick(), observation.revision(),
                    "fake-click", Confidence.CONFIRMED), "");
        }

        @Override public CloseReceipt close(InteractionSession current, CloseReason reason) {
            closeReasons.add(reason);
            if (current instanceof FakeSession fake) fake.state = SessionState.CLOSED;
            return new CloseReceipt(current.sessionId(), CloseStatus.CLOSED, new CursorView("", 0),
                    new Observation(observation.tick(), observation.revision(), "fake-close", Confidence.CONFIRMED), "");
        }

        @Override public void abortPending(InteractionSession current, String reason) {
            aborts.add(reason);
        }

        static final class FakeSession implements InteractionSession {
            private final String sessionId;
            private final InteractionTarget target;
            private final WindowIdentity identity;
            private final long openedAtTick;
            SessionState state = SessionState.CONFIRMED;

            FakeSession(String sessionId, InteractionTarget target, WindowIdentity identity, long openedAtTick) {
                this.sessionId = sessionId;
                this.target = target;
                this.identity = identity;
                this.openedAtTick = openedAtTick;
            }

            @Override public String sessionId() { return sessionId; }
            @Override public InteractionTarget target() { return target; }
            @Override public SessionState state() { return state; }
            @Override public WindowIdentity identity() { return identity; }
            @Override public long openedAtTick() { return openedAtTick; }
        }
    }
}
