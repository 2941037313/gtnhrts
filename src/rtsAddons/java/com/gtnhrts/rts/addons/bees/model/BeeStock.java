package com.gtnhrts.rts.addons.bees.model;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.api.world.Confidence;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable observed bee stock assembled from C02 storage facts and confirmed hive units.
 *
 * <p>Only entries whose evidence is CONFIRMED or OBSERVED are usable. Unknown or estimated units
 * are retained for transparency but never counted as supply or as a protected source.</p>
 */
public final class BeeStock {

    private static final int MAX_STORAGE_UNITS = 4096;

    /** One observed product amount. It is an actual observation, never a predicted drop. */
    public record ProductObservation(ResourceAmount amount, BeeEvidence evidence) {

        public ProductObservation {
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(evidence, "evidence");
            if (amount.amount() <= 0) {
                throw new IllegalArgumentException("observed product amount must be > 0");
            }
        }

        public boolean actionable() {
            return evidence.actionable();
        }
    }

    private final List<BeeUnit> units;
    private final List<ProductObservation> products;
    private final List<BeeDiagnostic> diagnostics;

    public BeeStock(Collection<BeeUnit> units, Collection<ProductObservation> products,
            Collection<BeeDiagnostic> diagnostics) {
        Objects.requireNonNull(units, "units");
        Objects.requireNonNull(products, "products");
        List<BeeUnit> unitCopy = new ArrayList<>();
        for (BeeUnit unit : units) {
            unitCopy.add(Objects.requireNonNull(unit, "unit"));
        }
        unitCopy.sort(Comparator
                .comparing((BeeUnit unit) -> unit.species() == null ? "" : unit.species().canonical())
                .thenComparing(BeeUnit::kind)
                .thenComparing(unit -> unit.itemKey().canonical())
                .thenComparing(unit -> unit.evidence().source())
                .thenComparing(unit -> unit.evidence().confidence()));
        this.units = Collections.unmodifiableList(unitCopy);
        List<ProductObservation> productCopy = new ArrayList<>();
        for (ProductObservation product : products) {
            productCopy.add(Objects.requireNonNull(product, "product"));
        }
        productCopy.sort(Comparator
                .comparing((ProductObservation observation) -> observation.amount().key().canonical())
                .thenComparing(observation -> observation.amount().unit().name())
                .thenComparingLong(observation -> observation.amount().amount())
                .thenComparing(observation -> observation.evidence().confidence()));
        this.products = Collections.unmodifiableList(productCopy);
        this.diagnostics = diagnostics == null ? List.of() : BeeDiagnostics.normalize(diagnostics);
    }

    public static BeeStock empty() {
        return new BeeStock(List.of(), List.of(), List.of());
    }

    public static BeeStock of(Collection<BeeUnit> units, Collection<ProductObservation> products) {
        return new BeeStock(units, products, List.of());
    }

    public List<BeeUnit> units() {
        return units;
    }

    public List<ProductObservation> products() {
        return products;
    }

    public List<BeeDiagnostic> diagnostics() {
        return diagnostics;
    }

    public List<String> diagnosticCodes() {
        return BeeDiagnostics.codes(diagnostics);
    }

    public List<BeeUnit> actionableUnits() {
        List<BeeUnit> usable = new ArrayList<>();
        for (BeeUnit unit : units) {
            if (unit.actionable()) {
                usable.add(unit);
            }
        }
        return Collections.unmodifiableList(usable);
    }

    public List<ProductObservation> actionableProducts() {
        List<ProductObservation> usable = new ArrayList<>();
        for (ProductObservation product : products) {
            if (product.actionable()) {
                usable.add(product);
            }
        }
        return Collections.unmodifiableList(usable);
    }

    /** Usable units of exactly this species and kind; species null or unknown never matches. */
    public long count(BeeSpeciesId species, BeeUnitKind kind) {
        if (species == null || kind == null) {
            return 0L;
        }
        long count = 0L;
        for (BeeUnit unit : units) {
            if (unit.actionable() && species.equals(unit.species()) && unit.kind() == kind) {
                count++;
            }
        }
        return count;
    }

    public long countSpecies(BeeSpeciesId species) {
        if (species == null) {
            return 0L;
        }
        long count = 0L;
        for (BeeUnit unit : units) {
            if (unit.actionable() && species.equals(unit.species())) {
                count++;
            }
        }
        return count;
    }

    public boolean hasUsable(BeeSpeciesId species, BeeUnitKind kind) {
        return count(species, kind) > 0L;
    }

    public boolean hasUsable(BeeSpeciesId species) {
        return countSpecies(species) > 0L;
    }

    /** Concatenates two observations without inventing evidence or dropping diagnostics. */
    public BeeStock merge(BeeStock other) {
        Objects.requireNonNull(other, "other");
        List<BeeUnit> mergedUnits = new ArrayList<>(units);
        mergedUnits.addAll(other.units);
        List<ProductObservation> mergedProducts = new ArrayList<>(products);
        mergedProducts.addAll(other.products);
        List<BeeDiagnostic> mergedDiagnostics = new ArrayList<>(diagnostics);
        mergedDiagnostics.addAll(other.diagnostics);
        return new BeeStock(mergedUnits, mergedProducts, mergedDiagnostics);
    }

    /**
     * Adds the observed units of a hive when that hive is itself actionable. An unknown/blocked
     * hive contributes no supply; its diagnostics are retained.
     */
    public BeeStock plusHive(BeeHiveModel hive) {
        Objects.requireNonNull(hive, "hive");
        List<BeeUnit> mergedUnits = new ArrayList<>(units);
        if (hive.actionable()) {
            for (BeeUnit unit : hive.units()) {
                if (unit.actionable()) {
                    mergedUnits.add(unit);
                }
            }
        }
        List<BeeDiagnostic> mergedDiagnostics = new ArrayList<>(diagnostics);
        mergedDiagnostics.addAll(hive.diagnostics());
        return new BeeStock(mergedUnits, products, mergedDiagnostics);
    }

    /**
     * Builds stock from actionable C02 entries. The caller supplies an explicit key -> unit
     * template map; keys without an explicit identified bee unit are ignored, never guessed from
     * names. Non-actionable snapshot/entry confidence contributes no usable units.
     */
    public static BeeStock fromStorage(StorageSnapshot snapshot, Map<ItemKey, BeeUnit> identifiedUnits) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(identifiedUnits, "identifiedUnits");
        List<BeeDiagnostic> diagnostics = new ArrayList<>();
        if (!storageActionable(snapshot.confidence())) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.SNAPSHOT_STALE, "storageSnapshotNotActionable"));
            return new BeeStock(List.of(), List.of(), diagnostics);
        }
        List<StorageEntry> entries = new ArrayList<>(snapshot.entries());
        entries.sort(Comparator
                .comparing((StorageEntry entry) -> entry.slot().storageId().value())
                .thenComparingInt(entry -> entry.slot().index())
                .thenComparing(entry -> entry.key().canonical())
                .thenComparingLong(StorageEntry::amount));
        List<BeeUnit> observedUnits = new ArrayList<>();
        boolean capped = false;
        boolean identityDropped = false;
        for (StorageEntry entry : entries) {
            if (!storageActionable(entry.confidence()) || entry.amount() <= 0L) {
                continue;
            }
            if (!(entry.key() instanceof ItemKey itemKey)) {
                continue;
            }
            BeeUnit template = identifiedUnits.get(itemKey);
            if (template == null) {
                continue;
            }
            if (template.species() == null) {
                identityDropped = true;
                continue;
            }
            Confidence confidence = Confidence.valueOf(entry.confidence().name());
            BeeEvidence evidence = new BeeEvidence("storage", "rev:" + snapshot.revision(),
                    snapshot.observedAt(), confidence, "slot=" + entry.slot().index());
            for (long i = 0L; i < entry.amount(); i++) {
                if (observedUnits.size() >= MAX_STORAGE_UNITS) {
                    capped = true;
                    break;
                }
                observedUnits.add(new BeeUnit(template.itemKey(), template.species(), template.kind(),
                        template.traits(), evidence));
            }
            if (capped) {
                break;
            }
        }
        if (identityDropped) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.IDENTITY_UNKNOWN, "storageUnitIdentityUnknown"));
        }
        if (capped) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.SNAPSHOT_STALE, "storageUnitLimitExceeded"));
        }
        return new BeeStock(observedUnits, List.of(), diagnostics);
    }

    private static boolean storageActionable(com.gtnhrts.rts.api.storage.Confidence confidence) {
        return confidence == com.gtnhrts.rts.api.storage.Confidence.CONFIRMED
                || confidence == com.gtnhrts.rts.api.storage.Confidence.OBSERVED;
    }
}
