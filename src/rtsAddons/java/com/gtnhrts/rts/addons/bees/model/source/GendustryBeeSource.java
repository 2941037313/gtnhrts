package com.gtnhrts.rts.addons.bees.model.source;

import com.gtnhrts.rts.addons.bees.model.BeeCatalog;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.SourceStatus;
import com.gtnhrts.rts.addons.bees.model.BeeEvidence;
import com.gtnhrts.rts.addons.bees.model.BeeGenome;
import com.gtnhrts.rts.addons.bees.model.BeeHiveKind;
import com.gtnhrts.rts.addons.bees.model.BeeHiveModel;
import com.gtnhrts.rts.addons.bees.model.BeeHiveSlot;
import com.gtnhrts.rts.addons.bees.model.BeeUnit;
import com.gtnhrts.rts.addons.bees.model.BeeUnitKind;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * Optional Gendustry adapter. Gendustry has no independent bee-species catalog of its own in this
 * model: mutations it registers are visible through Forestry's root extraction. This source
 * probes Gendustry lazily and reads the documented industrial-apiary inventory layout
 * (slot 0 queen, slot 1 drone, slots 2..5 upgrades, slots 6..14 outputs) strictly read-only.
 *
 * <p>Caveat recorded for P147: the inventory layout follows the public Gendustry industrial
 * apiary documentation and has not been exercised on a live installation here. If inventory
 * members are missing or any slot cannot be mapped, the whole hive is UNKNOWN/PARTIAL with 102;
 * no generic-apiary layout is ever substituted.</p>
 */
public final class GendustryBeeSource {

    public static final String MOD_ID = "gendustry";
    public static final String BLOCK_ID = "gendustry:apiary";
    private static final String TILE_APIARY = "net.bdew.gendustry.machines.apiary.TileApiary";
    private static final String ITEM_STACK = "net.minecraft.item.ItemStack";
    private static final int EXPECTED_SIZE = 15;
    private static final int MAX_SIZE = 64;
    private static final int QUEEN_SLOT = 0;
    private static final int DRONE_SLOT = 1;
    private static final int OUTPUT_FIRST = 6;
    private static final int OUTPUT_LAST = 14;

    private static final BeeReflectionAccess.Whitelist WHITELIST = BeeReflectionAccess.Whitelist.builder()
            .allowMethod(TILE_APIARY, "getSizeInventory", 0)
            .allowMethod(TILE_APIARY, "getStackInSlot", 1)
            .allowField(ITEM_STACK, "stackSize")
            .build();

    private final ClassLoader loader;
    private final Function<String, String> versionLookup;
    private final BooleanSupplier mainThread;
    private final boolean enabled;
    private final Function<Object, ItemKey> itemKeyResolver;

    public GendustryBeeSource(ClassLoader loader, Function<String, String> versionLookup,
            BooleanSupplier mainThread, boolean enabled, Function<Object, ItemKey> itemKeyResolver) {
        this.loader = Objects.requireNonNull(loader, "loader");
        this.versionLookup = versionLookup;
        this.mainThread = mainThread == null ? () -> true : mainThread;
        this.enabled = enabled;
        this.itemKeyResolver = itemKeyResolver;
    }

    public static GendustryBeeSource disabled() {
        ClassLoader loader = GendustryBeeSource.class.getClassLoader();
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        return new GendustryBeeSource(loader, null, () -> true, false, null);
    }

    public static GendustryBeeSource enabled(ClassLoader loader, Function<String, String> versionLookup,
            BooleanSupplier mainThread, Function<Object, ItemKey> itemKeyResolver) {
        return new GendustryBeeSource(loader, versionLookup, mainThread, true, itemKeyResolver);
    }

    public boolean enabled() {
        return enabled;
    }

    public OptionalModProbe.ProbeResult probe() {
        if (!enabled) {
            return new OptionalModProbe.ProbeResult(OptionalModProbe.OptionalMod.GENDUSTRY,
                    SourceStatus.DISABLED, "unknown", List.of());
        }
        return new OptionalModProbe(loader, versionLookup, mainThread)
                .probe(OptionalModProbe.OptionalMod.GENDUSTRY);
    }

    /**
     * Gendustry extends Forestry's mutation registry rather than owning a separate bee catalog,
     * so its own extension catalog declares no additional species/rules. Missing Gendustry is
     * UNAVAILABLE+101 and never affects the base Forestry source.
     */
    public BeeCatalog extensionCatalog() {
        OptionalModProbe.ProbeResult probe = probe();
        if (probe.status() != SourceStatus.READY) {
            return BeeCatalog.empty(probe.status(), probe.diagnostics());
        }
        return new BeeCatalog(List.of(), List.of(), List.of(), Map.of(MOD_ID, probe.version()));
    }

    public BeeHiveModel readHive(BeeCatalog catalog, WorldSnapshot snapshot, WorldPos pos, Object hiveTile) {
        Objects.requireNonNull(catalog, "catalog");
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(pos, "pos");
        long tick = snapshot.tick();
        if (!enabled) {
            return BeeHiveModel.unloaded(pos, BeeHiveKind.UNKNOWN, tick, SourceStatus.DISABLED,
                    List.of(BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "hiveSourceDisabled")));
        }
        if (pos.dimension() != snapshot.dimension()) {
            return BeeHiveModel.unloaded(pos, BeeHiveKind.UNKNOWN, tick, SourceStatus.PARTIAL,
                    List.of(BeeDiagnostics.of(BeeDiagnostics.SNAPSHOT_STALE, "snapshotDimensionMismatch"),
                            BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "hiveUnreadable")));
        }
        BlockView block = null;
        for (BlockView candidate : snapshot.blocks()) {
            if (candidate.pos().equals(pos.pos())) {
                block = candidate;
                break;
            }
        }
        if (block == null || !block.loaded()) {
            return BeeHiveModel.unloaded(pos, BeeHiveKind.UNKNOWN, tick, SourceStatus.PARTIAL,
                    List.of(BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "hiveNotLoaded")));
        }
        if (!BLOCK_ID.equals(block.blockId())) {
            return BeeHiveModel.observe(pos, BeeHiveKind.UNKNOWN, List.of(), null, List.of(), List.of(),
                    List.of(), List.of(), tick, Confidence.UNKNOWN, SourceStatus.PARTIAL,
                    List.of(BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "industrialApiaryBlockMismatch")));
        }
        OptionalModProbe.ProbeResult probe = probe();
        if (probe.status() != SourceStatus.READY) {
            List<BeeDiagnostic> diagnostics = new ArrayList<>(probe.diagnostics());
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "hiveSourceUnavailable"));
            return BeeHiveModel.observe(pos, BeeHiveKind.INDUSTRIAL_APIARY, List.of(), null, List.of(),
                    List.of(), List.of(), List.of(), tick, Confidence.UNKNOWN, probe.status(), diagnostics);
        }
        List<BeeDiagnostic> diagnostics = new ArrayList<>(probe.diagnostics());
        if (hiveTile == null) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "hiveHandleMissing"));
            return BeeHiveModel.observe(pos, BeeHiveKind.INDUSTRIAL_APIARY, List.of(), null, List.of(),
                    List.of(), List.of(), List.of(), tick, Confidence.UNKNOWN, SourceStatus.PARTIAL, diagnostics);
        }
        if (itemKeyResolver == null) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "itemKeyResolverUnavailable"));
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "hiveUnreadable"));
            return BeeHiveModel.observe(pos, BeeHiveKind.INDUSTRIAL_APIARY, List.of(), null, List.of(),
                    List.of(), List.of(), List.of(), tick, Confidence.UNKNOWN, SourceStatus.PARTIAL, diagnostics);
        }
        BeeReflectionAccess access = new BeeReflectionAccess(loader, WHITELIST, mainThread);
        BeeReflectionAccess.ReadResult<Object> sizeResult =
                access.invokeNoArg(hiveTile, TILE_APIARY, "getSizeInventory");
        if (!sizeResult.ok() || !(sizeResult.value() instanceof Number sizeNumber)) {
            if (!sizeResult.ok()) {
                diagnostics.add(sizeResult.diagnostic());
            } else {
                diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "inventorySizeMissing"));
            }
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "hiveUnreadable"));
            return BeeHiveModel.observe(pos, BeeHiveKind.INDUSTRIAL_APIARY, List.of(), null, List.of(),
                    List.of(), List.of(), List.of(), tick, Confidence.UNKNOWN, SourceStatus.PARTIAL, diagnostics);
        }
        int inventorySize = sizeNumber.intValue();
        if (inventorySize < EXPECTED_SIZE || inventorySize > MAX_SIZE) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "inventorySizeUnexpected"));
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "hiveUnreadable"));
            return BeeHiveModel.observe(pos, BeeHiveKind.INDUSTRIAL_APIARY, List.of(), null, List.of(),
                    List.of(), List.of(), List.of(), tick, Confidence.UNKNOWN, SourceStatus.PARTIAL, diagnostics);
        }
        Confidence confidence = snapshot.observation() == null ? Confidence.UNKNOWN
                : snapshot.observation().confidence();
        List<BeeHiveSlot> slots = new ArrayList<>();
        BeeUnit queen = null;
        List<BeeUnit> drones = new ArrayList<>();
        List<ResourceAmount> products = new ArrayList<>();
        boolean failed = false;
        boolean unknownSpecies = false;
        for (int index = 0; index <= OUTPUT_LAST; index++) {
            if (index > DRONE_SLOT && index < OUTPUT_FIRST) {
                continue; // upgrade slots are not part of the bee model
            }
            BeeReflectionAccess.ReadResult<Object> stackResult = access.invoke(hiveTile, TILE_APIARY,
                    "getStackInSlot", new Class<?>[] {int.class}, Integer.valueOf(index));
            if (!stackResult.ok()) {
                diagnostics.add(stackResult.diagnostic());
                failed = true;
                break;
            }
            Object stack = stackResult.value();
            int count = 0;
            if (stack != null) {
                BeeReflectionAccess.ReadResult<Object> countResult =
                        access.readField(stack, ITEM_STACK, "stackSize");
                if (!countResult.ok() || !(countResult.value() instanceof Number countNumber)) {
                    if (!countResult.ok()) {
                        diagnostics.add(countResult.diagnostic());
                    } else {
                        diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "stackSizeUnreadable"));
                    }
                    failed = true;
                    break;
                }
                count = countNumber.intValue();
            }
            BeeHiveSlot.Role role;
            if (index == QUEEN_SLOT) {
                role = BeeHiveSlot.Role.QUEEN;
            } else if (index == DRONE_SLOT) {
                role = BeeHiveSlot.Role.DRONE;
            } else {
                role = BeeHiveSlot.Role.OUTPUT;
            }
            if (count <= 0) {
                slots.add(BeeHiveSlot.empty(role, index));
                continue;
            }
            ItemKey key;
            try {
                key = itemKeyResolver.apply(stack);
            } catch (Throwable failure) {
                key = null;
            }
            if (key == null) {
                diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.IDENTITY_UNKNOWN, "itemKeyUnresolved:" + index));
                failed = true;
                break;
            }
            slots.add(BeeHiveSlot.item(role, index, key, count));
            BeeEvidence evidence = BeeEvidence.observed("gendustry", probe.version(), tick, confidence,
                    "slot=" + index);
            if (role == BeeHiveSlot.Role.QUEEN) {
                unknownSpecies = true;
                diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.IDENTITY_UNKNOWN, "beeSpeciesIdentityUnknown"));
                queen = BeeUnit.unknownSpecies(key, BeeUnitKind.QUEEN, BeeGenome.empty(), evidence);
            } else if (role == BeeHiveSlot.Role.DRONE) {
                unknownSpecies = true;
                drones.add(BeeUnit.unknownSpecies(key, BeeUnitKind.DRONE, BeeGenome.empty(), evidence));
            } else {
                products.add(ResourceAmount.items(key, count));
            }
        }
        if (unknownSpecies) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.IDENTITY_UNKNOWN, "beeSpeciesIdentityUnknown"));
        }
        if (failed) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "hiveUnreadable"));
            return BeeHiveModel.observe(pos, BeeHiveKind.INDUSTRIAL_APIARY, List.of(), null, List.of(),
                    List.of(), List.of(), List.of(), tick, Confidence.UNKNOWN, SourceStatus.PARTIAL, diagnostics);
        }
        return BeeHiveModel.observe(pos, BeeHiveKind.INDUSTRIAL_APIARY, slots, queen, List.of(), drones,
                products, List.of(), tick, confidence, SourceStatus.PARTIAL, diagnostics);
    }
}
