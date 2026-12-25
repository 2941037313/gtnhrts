package com.gtnhrts.rts.addons.bees.model;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.SourceStatus;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable observed model of one bee hive.
 *
 * <p>A hive is only read after the world snapshot confirmed it is loaded. Unloaded, unreadable,
 * non-actionable or unknown-family observations are state {@link BeeHiveState#UNKNOWN}; they are
 * never reported as {@link BeeHiveState#EMPTY}. Nothing in this class reads or writes the world.</p>
 */
public final class BeeHiveModel {

    private final WorldPos pos;
    private final BeeHiveKind kind;
    private final boolean loaded;
    private final BeeHiveState state;
    private final List<BeeHiveSlot> slots;
    private final BeeUnit queen;
    private final List<BeeUnit> princesses;
    private final List<BeeUnit> drones;
    private final List<ResourceAmount> products;
    private final List<BeeMutationRule.Condition> conditions;
    private final long observedAtTick;
    private final Confidence confidence;
    private final SourceStatus sourceStatus;
    private final List<BeeDiagnostic> diagnostics;

    private BeeHiveModel(WorldPos pos, BeeHiveKind kind, boolean loaded, BeeHiveState state,
            List<BeeHiveSlot> slots, BeeUnit queen, List<BeeUnit> princesses, List<BeeUnit> drones,
            List<ResourceAmount> products, List<BeeMutationRule.Condition> conditions,
            long observedAtTick, Confidence confidence, SourceStatus sourceStatus,
            List<BeeDiagnostic> diagnostics) {
        this.pos = pos;
        this.kind = kind;
        this.loaded = loaded;
        this.state = state;
        this.slots = slots;
        this.queen = queen;
        this.princesses = princesses;
        this.drones = drones;
        this.products = products;
        this.conditions = conditions;
        this.observedAtTick = observedAtTick;
        this.confidence = confidence;
        this.sourceStatus = sourceStatus;
        this.diagnostics = diagnostics;
    }

    /**
     * Records an observed (loaded) hive and derives its state from the observed units, product
     * slots, conditions and diagnostics. Missing fields stay unknown/empty; no probabilities or
     * future outputs are invented.
     */
    public static BeeHiveModel observe(WorldPos pos, BeeHiveKind kind, Collection<BeeHiveSlot> slots,
            BeeUnit queen, Collection<BeeUnit> princesses, Collection<BeeUnit> drones,
            Collection<ResourceAmount> products, Collection<BeeMutationRule.Condition> conditions,
            long observedAtTick, Confidence confidence, SourceStatus sourceStatus,
            Collection<BeeDiagnostic> diagnostics) {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(confidence, "confidence");
        Objects.requireNonNull(sourceStatus, "sourceStatus");
        if (observedAtTick < 0) {
            throw new IllegalArgumentException("observedAtTick must be >= 0");
        }
        if (queen != null && queen.kind() != BeeUnitKind.QUEEN) {
            throw new IllegalArgumentException("queen slot contains a non-queen unit");
        }
        List<BeeUnit> princessList = requireKind(princesses, BeeUnitKind.PRINCESS, "princesses");
        List<BeeUnit> droneList = requireKind(drones, BeeUnitKind.DRONE, "drones");
        List<BeeHiveSlot> slotList = normalizeSlots(slots);
        List<ResourceAmount> productList = normalizeProducts(products);
        List<BeeMutationRule.Condition> conditionList =
                BeeMutationRule.normalizeConditions(Objects.requireNonNull(conditions, "conditions"));
        List<BeeDiagnostic> diagnosticList = diagnostics == null
                ? List.of() : BeeDiagnostics.normalize(diagnostics);

        BeeHiveState state = deriveState(kind, slotList, queen, princessList, droneList,
                productList, conditionList, confidence, sourceStatus);
        boolean degraded = kind == BeeHiveKind.UNKNOWN || !sourceStatus.usable() || !actionable(confidence);
        if ((degraded || state == BeeHiveState.UNKNOWN)
                && !BeeDiagnostics.contains(diagnosticList, BeeDiagnostics.HIVE_UNREADABLE)) {
            diagnosticList = BeeDiagnostics.append(diagnosticList, BeeDiagnostics.of(
                    BeeDiagnostics.HIVE_UNREADABLE,
                    degraded ? "observationNotActionable" : "observationIncomplete"));
        }
        List<BeeUnit> sortedPrincesses = sortUnits(princessList);
        List<BeeUnit> sortedDrones = sortUnits(droneList);
        return new BeeHiveModel(pos, kind, true, state, slotList, queen, sortedPrincesses,
                sortedDrones, productList, conditionList, observedAtTick, confidence,
                sourceStatus, diagnosticList);
    }

    public static BeeHiveModel observe(WorldPos pos, BeeHiveKind kind, Collection<BeeHiveSlot> slots,
            BeeUnit queen, Collection<BeeUnit> princesses, Collection<BeeUnit> drones,
            Collection<ResourceAmount> products, Collection<BeeMutationRule.Condition> conditions,
            long observedAtTick, Confidence confidence, SourceStatus sourceStatus) {
        return observe(pos, kind, slots, queen, princesses, drones, products, conditions,
                observedAtTick, confidence, sourceStatus, List.of());
    }

    /**
     * Explicitly unloaded/unreadable hive placeholder: never EMPTY, no slots or units fabricated.
     * Diagnostic 103 is always present.
     */
    public static BeeHiveModel unloaded(WorldPos pos, BeeHiveKind kind, long observedAtTick,
            SourceStatus sourceStatus, Collection<BeeDiagnostic> diagnostics) {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(sourceStatus, "sourceStatus");
        if (observedAtTick < 0) {
            throw new IllegalArgumentException("observedAtTick must be >= 0");
        }
        List<BeeDiagnostic> diagnosticList = diagnostics == null
                ? List.of() : BeeDiagnostics.normalize(diagnostics);
        if (!BeeDiagnostics.contains(diagnosticList, BeeDiagnostics.HIVE_UNREADABLE)) {
            diagnosticList = BeeDiagnostics.append(diagnosticList,
                    BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "hiveNotLoaded"));
        }
        return new BeeHiveModel(pos, kind, false, BeeHiveState.UNKNOWN, List.of(), null,
                List.of(), List.of(), List.of(), List.of(), observedAtTick, Confidence.UNKNOWN,
                sourceStatus, diagnosticList);
    }

    private static boolean actionable(Confidence confidence) {
        return confidence == Confidence.CONFIRMED || confidence == Confidence.OBSERVED;
    }

    private static List<BeeUnit> requireKind(Collection<BeeUnit> units, BeeUnitKind kind, String name) {
        Objects.requireNonNull(units, name);
        List<BeeUnit> copy = new ArrayList<>();
        for (BeeUnit unit : units) {
            BeeUnit present = Objects.requireNonNull(unit, name + " unit");
            if (present.kind() != kind) {
                throw new IllegalArgumentException(name + " contains a unit of kind " + present.kind());
            }
            copy.add(present);
        }
        return copy;
    }

    private static List<BeeUnit> sortUnits(List<BeeUnit> units) {
        List<BeeUnit> copy = new ArrayList<>(units);
        copy.sort(Comparator
                .comparing((BeeUnit unit) -> unit.species() == null ? "" : unit.species().canonical())
                .thenComparing(unit -> unit.itemKey().canonical())
                .thenComparing(unit -> unit.evidence().source()));
        return Collections.unmodifiableList(copy);
    }

    private static List<BeeHiveSlot> normalizeSlots(Collection<BeeHiveSlot> slots) {
        Objects.requireNonNull(slots, "slots");
        if (slots.size() > 4096) {
            throw new IllegalArgumentException("too many hive slots");
        }
        Set<String> identities = new HashSet<>();
        List<BeeHiveSlot> copy = new ArrayList<>();
        for (BeeHiveSlot slot : slots) {
            BeeHiveSlot present = Objects.requireNonNull(slot, "slot");
            if (!identities.add(present.role().name() + "#" + present.index())) {
                throw new IllegalArgumentException("duplicate hive slot " + present.role() + "#" + present.index());
            }
            copy.add(present);
        }
        copy.sort(Comparator.comparingInt((BeeHiveSlot slot) -> slot.role().ordinal())
                .thenComparingInt(BeeHiveSlot::index));
        return Collections.unmodifiableList(copy);
    }

    private static List<ResourceAmount> normalizeProducts(Collection<ResourceAmount> products) {
        Objects.requireNonNull(products, "products");
        List<ResourceAmount> copy = new ArrayList<>();
        for (ResourceAmount product : products) {
            ResourceAmount present = Objects.requireNonNull(product, "product");
            if (present.amount() > 0) {
                copy.add(present);
            }
        }
        copy.sort(Comparator.comparing((ResourceAmount amount) -> amount.key().canonical())
                .thenComparing(amount -> amount.unit().name())
                .thenComparingLong(ResourceAmount::amount));
        return Collections.unmodifiableList(copy);
    }

    private static BeeHiveState deriveState(BeeHiveKind kind, List<BeeHiveSlot> slots, BeeUnit queen,
            List<BeeUnit> princesses, List<BeeUnit> drones, List<ResourceAmount> products,
            List<BeeMutationRule.Condition> conditions, Confidence confidence, SourceStatus sourceStatus) {
        if (kind == BeeHiveKind.UNKNOWN || !sourceStatus.usable() || !actionable(confidence)) {
            return BeeHiveState.UNKNOWN;
        }
        for (BeeMutationRule.Condition condition : conditions) {
            if (condition.violated()) {
                return BeeHiveState.BLOCKED;
            }
        }
        if (productSlotsFull(slots)) {
            return BeeHiveState.BLOCKED;
        }
        boolean anyBee = queen != null || !princesses.isEmpty() || !drones.isEmpty();
        boolean anyProduct = !products.isEmpty() || hasOccupiedProductSlot(slots);
        if (!anyBee && !anyProduct) {
            // Only a complete READY observation may confirm an empty hive. A PARTIAL observation
            // could be missing the very field that holds a bee or product, so it stays UNKNOWN.
            return sourceStatus == SourceStatus.READY ? BeeHiveState.EMPTY : BeeHiveState.UNKNOWN;
        }
        if (!anyBee) {
            return BeeHiveState.IDLE;
        }
        if (anyProduct) {
            return BeeHiveState.PRODUCING;
        }
        if (queen != null || (!princesses.isEmpty() && !drones.isEmpty())) {
            return BeeHiveState.BREEDING;
        }
        return BeeHiveState.IDLE;
    }

    private static boolean hasOccupiedProductSlot(List<BeeHiveSlot> slots) {
        for (BeeHiveSlot slot : slots) {
            if (slot.isProductRole() && slot.occupied()) {
                return true;
            }
        }
        return false;
    }

    private static boolean productSlotsFull(List<BeeHiveSlot> slots) {
        boolean any = false;
        for (BeeHiveSlot slot : slots) {
            if (slot.isProductRole()) {
                any = true;
                if (!slot.occupied()) {
                    return false;
                }
            }
        }
        return any;
    }

    public WorldPos pos() {
        return pos;
    }

    public int dim() {
        return pos.dimension();
    }

    public BeeHiveKind kind() {
        return kind;
    }

    public boolean loaded() {
        return loaded;
    }

    public BeeHiveState state() {
        return state;
    }

    public List<BeeHiveSlot> slots() {
        return slots;
    }

    /** Observed queen, or null when none was observed. */
    public BeeUnit queen() {
        return queen;
    }

    public Optional<BeeUnit> queenOptional() {
        return Optional.ofNullable(queen);
    }

    public List<BeeUnit> princesses() {
        return princesses;
    }

    public List<BeeUnit> drones() {
        return drones;
    }

    /** Actual observed products only; predicted products never appear here. */
    public List<ResourceAmount> products() {
        return products;
    }

    public List<BeeMutationRule.Condition> conditions() {
        return conditions;
    }

    public long observedAtTick() {
        return observedAtTick;
    }

    public Confidence confidence() {
        return confidence;
    }

    public SourceStatus sourceStatus() {
        return sourceStatus;
    }

    public List<BeeDiagnostic> diagnostics() {
        return diagnostics;
    }

    public List<String> diagnosticCodes() {
        return BeeDiagnostics.codes(diagnostics);
    }

    public boolean hasDiagnostic(String code) {
        return BeeDiagnostics.contains(diagnostics, code);
    }

    /** All observed units of this hive; empty for an unloaded/unknown hive. */
    public List<BeeUnit> units() {
        List<BeeUnit> all = new ArrayList<>();
        if (queen != null) {
            all.add(queen);
        }
        all.addAll(princesses);
        all.addAll(drones);
        return List.copyOf(all);
    }

    public List<BeeHiveSlot> productSlots() {
        List<BeeHiveSlot> copy = new ArrayList<>();
        for (BeeHiveSlot slot : slots) {
            if (slot.isProductRole()) {
                copy.add(slot);
            }
        }
        return List.copyOf(copy);
    }

    public boolean hasProductSlots() {
        return !productSlots().isEmpty();
    }

    /** True only when at least one product/output slot exists and every one is occupied. */
    public boolean productSlotsFull() {
        return productSlotsFull(slots);
    }

    public boolean emptyConfirmed() {
        return state == BeeHiveState.EMPTY;
    }

    public boolean actionable() {
        return loaded && state != BeeHiveState.UNKNOWN && actionable(confidence) && sourceStatus.usable();
    }
}
