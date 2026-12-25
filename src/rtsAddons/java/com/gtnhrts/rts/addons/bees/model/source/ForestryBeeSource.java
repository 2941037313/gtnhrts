package com.gtnhrts.rts.addons.bees.model.source;

import com.gtnhrts.rts.addons.bees.model.BeeCatalog;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.SourceStatus;
import com.gtnhrts.rts.addons.bees.model.BeeEvidence;
import com.gtnhrts.rts.addons.bees.model.BeeHiveKind;
import com.gtnhrts.rts.addons.bees.model.BeeHiveModel;
import com.gtnhrts.rts.addons.bees.model.BeeMutationRule;
import com.gtnhrts.rts.addons.bees.model.BeeProductRule;
import com.gtnhrts.rts.addons.bees.model.BeeSpeciesId;
import com.gtnhrts.rts.addons.bees.model.BeeUnit;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * Optional Forestry data source. Third-party class, field and method names live only in the
 * whitelist tables of this package. All reads are lazy, bounded and read-only; any missing member
 * or type mismatch degrades to UNKNOWN/PARTIAL with 102 and never guesses a default.
 *
 * <p>The Forestry API members used here follow the public Forestry API shape (IBeeRoot,
 * IAlleleRegistry, IMutation, IAlleleBeeSpecies). They have not been exercised against a real
 * Forestry installation in this headless delivery; P147 must record the real mod version and
 * freeze or adjust the whitelist before claiming live support.</p>
 */
public final class ForestryBeeSource {

    public static final String MOD_ID = "forestry";
    public static final int MAX_ALLELES = 8192;
    public static final int MAX_MUTATIONS = 16384;
    public static final int MAX_PRODUCTS_PER_SPECIES = 32;
    public static final int MAX_CONDITIONS = 32;

    private static final String ALLELE_MANAGER = "forestry.api.genetics.AlleleManager";
    private static final String ALLELE_REGISTRY = "forestry.api.genetics.IAlleleRegistry";
    private static final String SPECIES_ROOT = "forestry.api.genetics.ISpeciesRoot";
    private static final String ALLELE = "forestry.api.genetics.IAllele";
    private static final String MUTATION = "forestry.api.genetics.IMutation";
    private static final String BEE_SPECIES = "forestry.api.apiculture.IAlleleBeeSpecies";

    private static final BeeReflectionAccess.Whitelist WHITELIST = BeeReflectionAccess.Whitelist.builder()
            .allowField(ALLELE_MANAGER, "alleleRegistry")
            .allowMethod(ALLELE_REGISTRY, "getRegisteredAlleles", 0)
            .allowMethod(ALLELE_REGISTRY, "getSpeciesRoot", 1)
            .allowMethod(SPECIES_ROOT, "getMutations", 1)
            .allowMethod(ALLELE, "getUID", 0)
            .allowMethod(MUTATION, "getAllele0", 0)
            .allowMethod(MUTATION, "getAllele1", 0)
            .allowMethod(MUTATION, "getTemplate", 0)
            .allowMethod(MUTATION, "getBaseChance", 0)
            .allowMethod(MUTATION, "getSpecialConditions", 0)
            .allowMethod(BEE_SPECIES, "getProductChances", 0)
            .allowMethod(BEE_SPECIES, "getSpecialtyChances", 0)
            .build();

    private final ClassLoader loader;
    private final Function<String, String> versionLookup;
    private final BooleanSupplier mainThread;
    private final boolean enabled;
    private final Function<Object, ItemKey> itemKeyResolver;

    public ForestryBeeSource(ClassLoader loader, Function<String, String> versionLookup,
            BooleanSupplier mainThread, boolean enabled, Function<Object, ItemKey> itemKeyResolver) {
        this.loader = Objects.requireNonNull(loader, "loader");
        this.versionLookup = versionLookup;
        this.mainThread = mainThread == null ? () -> true : mainThread;
        this.enabled = enabled;
        this.itemKeyResolver = itemKeyResolver;
    }

    public static ForestryBeeSource disabled() {
        ClassLoader loader = ForestryBeeSource.class.getClassLoader();
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        return new ForestryBeeSource(loader, null, () -> true, false, null);
    }

    public static ForestryBeeSource enabled(ClassLoader loader, Function<String, String> versionLookup,
            BooleanSupplier mainThread, Function<Object, ItemKey> itemKeyResolver) {
        return new ForestryBeeSource(loader, versionLookup, mainThread, true, itemKeyResolver);
    }

    public boolean enabled() {
        return enabled;
    }

    /** Disabled sources return DISABLED without touching the loader or version lookup. */
    public OptionalModProbe.ProbeResult probe() {
        if (!enabled) {
            return new OptionalModProbe.ProbeResult(OptionalModProbe.OptionalMod.FORESTRY,
                    SourceStatus.DISABLED, "unknown", List.of());
        }
        return new OptionalModProbe(loader, versionLookup, mainThread)
                .probe(OptionalModProbe.OptionalMod.FORESTRY);
    }

    /**
     * Loads a catalog through the whitelisted read-only Forestry API. Missing Forestry is
     * UNAVAILABLE+101; readable-but-incomplete data is PARTIAL+102/104/105 with all readable
     * species/rules preserved. A failed extraction never throws to the caller.
     */
    public BeeCatalog catalog() {
        if (!enabled) {
            return BeeCatalog.empty(SourceStatus.DISABLED, List.of());
        }
        OptionalModProbe.ProbeResult probe = probe();
        if (probe.status() != SourceStatus.READY) {
            return BeeCatalog.empty(probe.status(), probe.diagnostics());
        }
        List<BeeDiagnostic> diagnostics = new ArrayList<>(probe.diagnostics());
        BeeReflectionAccess access = new BeeReflectionAccess(loader, WHITELIST, mainThread);
        Map<String, String> sourceVersions = new TreeMap<>();
        sourceVersions.put(MOD_ID, probe.version());
        try {
            BeeReflectionAccess.ReadResult<Object> registryResult = access.readStaticField(ALLELE_MANAGER, "alleleRegistry");
            if (!registryResult.ok()) {
                diagnostics.add(registryResult.diagnostic());
                return BeeCatalog.empty(SourceStatus.PARTIAL, diagnostics);
            }
            Object registry = registryResult.value();
            if (registry == null) {
                diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "alleleRegistryNull"));
                return BeeCatalog.empty(SourceStatus.PARTIAL, diagnostics);
            }
            BeeReflectionAccess.ReadResult<Object> allelesResult =
                    access.invokeNoArg(registry, ALLELE_REGISTRY, "getRegisteredAlleles");
            if (!allelesResult.ok()) {
                diagnostics.add(allelesResult.diagnostic());
                return BeeCatalog.empty(SourceStatus.PARTIAL, diagnostics);
            }
            List<Object> alleles = expand(allelesResult.value());
            if (alleles == null) {
                diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "registeredAllelesTypeUnsupported"));
                return BeeCatalog.empty(SourceStatus.PARTIAL, diagnostics);
            }

            boolean partial = false;
            List<BeeSpeciesId> species = new ArrayList<>();
            Set<BeeSpeciesId> speciesSet = new HashSet<>();
            List<BeeProductRule> productRules = new ArrayList<>();
            Set<String> productSignatures = new HashSet<>();
            int seenAlleles = 0;
            for (Object allele : alleles) {
                if (allele == null) {
                    continue;
                }
                if (++seenAlleles > MAX_ALLELES) {
                    partial = true;
                    diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "alleleLimitReached"));
                    break;
                }
                if (!implementsInterface(allele.getClass(), BEE_SPECIES)) {
                    continue;
                }
                BeeSpeciesId speciesId = speciesIdOfAllele(allele, access);
                if (speciesId == null) {
                    partial = true;
                    diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.IDENTITY_UNKNOWN, "speciesUidUnreadable"));
                    continue;
                }
                if (!speciesSet.add(speciesId)) {
                    continue;
                }
                species.add(speciesId);
                if (itemKeyResolver == null) {
                    partial = true;
                    diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "productKeyResolverUnavailable"));
                    continue;
                }
                for (String member : List.of("getProductChances", "getSpecialtyChances")) {
                    BeeReflectionAccess.ReadResult<Object> productsResult =
                            access.invokeNoArg(allele, BEE_SPECIES, member);
                    if (!productsResult.ok()) {
                        partial = true;
                        diagnostics.add(productsResult.diagnostic());
                        continue;
                    }
                    Object rawProducts = productsResult.value();
                    if (rawProducts == null) {
                        continue;
                    }
                    if (!(rawProducts instanceof Map<?, ?> productMap)) {
                        partial = true;
                        diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED,
                                "productMemberTypeMismatch:" + member));
                        continue;
                    }
                    int productCount = 0;
                    for (Map.Entry<?, ?> entry : productMap.entrySet()) {
                        if (++productCount > MAX_PRODUCTS_PER_SPECIES) {
                            partial = true;
                            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.RULE_INCOMPLETE, "productLimitReached"));
                            break;
                        }
                        Object rawStack = entry.getKey();
                        ItemKey key = null;
                        try {
                            key = rawStack == null ? null : itemKeyResolver.apply(rawStack);
                        } catch (Throwable failure) {
                            key = null;
                        }
                        if (key == null) {
                            partial = true;
                            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.IDENTITY_UNKNOWN, "productKeyUnresolved"));
                            continue;
                        }
                        Double chance = unitChance(entry.getValue());
                        if (chance == null && entry.getValue() != null) {
                            partial = true;
                            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.RULE_INCOMPLETE, "productChanceInvalid"));
                        }
                        try {
                            BeeProductRule rule = new BeeProductRule(speciesId,
                                    List.of(ResourceAmount.items(key, 1)),
                                    List.of(BeeMutationRule.Condition.unknown("productConditions")),
                                    chance, MOD_ID, probe.version());
                            if (productSignatures.add(rule.signature())) {
                                productRules.add(rule);
                            } else {
                                partial = true;
                                diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.RULE_INCOMPLETE,
                                        "duplicateProductRuleSkipped"));
                            }
                        } catch (RuntimeException rejected) {
                            partial = true;
                            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.RULE_INCOMPLETE, "productRuleRejected"));
                        }
                    }
                }
            }
            if (species.isEmpty()) {
                partial = true;
                diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "noBeeSpeciesFound"));
            }

            List<BeeMutationRule> rules = new ArrayList<>();
            BeeReflectionAccess.ReadResult<Object> rootResult = access.invoke(registry, ALLELE_REGISTRY,
                    "getSpeciesRoot", new Class<?>[] {String.class}, "rootBees");
            if (!rootResult.ok() || rootResult.value() == null) {
                partial = true;
                if (!rootResult.ok()) {
                    diagnostics.add(rootResult.diagnostic());
                } else {
                    diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "beeRootUnavailable"));
                }
            } else {
                BeeReflectionAccess.ReadResult<Object> mutationsResult = access.invoke(rootResult.value(),
                        SPECIES_ROOT, "getMutations", new Class<?>[] {boolean.class}, Boolean.FALSE);
                if (!mutationsResult.ok()) {
                    partial = true;
                    diagnostics.add(mutationsResult.diagnostic());
                } else {
                    List<Object> mutations = expand(mutationsResult.value());
                    if (mutations == null) {
                        if (mutationsResult.value() != null) {
                            partial = true;
                            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED,
                                    "mutationsTypeUnsupported"));
                        }
                    } else {
                        Set<String> ruleSignatures = new HashSet<>();
                        int seenMutations = 0;
                        for (Object mutation : mutations) {
                            if (mutation == null) {
                                continue;
                            }
                            if (++seenMutations > MAX_MUTATIONS) {
                                partial = true;
                                diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.RULE_INCOMPLETE, "mutationLimitReached"));
                                break;
                            }
                            BeeReflectionAccess.ReadResult<Object> allele0 = access.invokeNoArg(mutation, MUTATION, "getAllele0");
                            BeeReflectionAccess.ReadResult<Object> allele1 = access.invokeNoArg(mutation, MUTATION, "getAllele1");
                            if (!allele0.ok() || !allele1.ok()) {
                                partial = true;
                                diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.IDENTITY_UNKNOWN,
                                        "mutationParentUnreadable"));
                                continue;
                            }
                            BeeSpeciesId parentA = speciesIdOfAllele(allele0.value(), access);
                            BeeSpeciesId parentB = speciesIdOfAllele(allele1.value(), access);
                            BeeSpeciesId child = childOfMutation(mutation, access);
                            if (parentA == null || parentB == null || child == null) {
                                partial = true;
                                diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.IDENTITY_UNKNOWN,
                                        "mutationIdentityUnreadable"));
                                continue;
                            }
                            for (BeeSpeciesId id : List.of(parentA, parentB, child)) {
                                if (speciesSet.add(id)) {
                                    species.add(id);
                                }
                            }
                            Double chance = null;
                            BeeReflectionAccess.ReadResult<Object> chanceResult =
                                    access.invokeNoArg(mutation, MUTATION, "getBaseChance");
                            if (!chanceResult.ok()) {
                                partial = true;
                                diagnostics.add(chanceResult.diagnostic());
                            } else {
                                chance = mutationChance(chanceResult.value());
                                if (chance == null && chanceResult.value() != null) {
                                    partial = true;
                                    diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.RULE_INCOMPLETE,
                                            "mutationChanceInvalid"));
                                }
                            }
                            List<BeeMutationRule.Condition> conditions = new ArrayList<>();
                            BeeReflectionAccess.ReadResult<Object> conditionsResult =
                                    access.invokeNoArg(mutation, MUTATION, "getSpecialConditions");
                            if (!conditionsResult.ok()) {
                                partial = true;
                                diagnostics.add(conditionsResult.diagnostic());
                                conditions.add(BeeMutationRule.Condition.unknown("specialConditionsUnreadable"));
                            } else if (conditionsResult.value() != null) {
                                List<Object> special = expand(conditionsResult.value());
                                if (special == null) {
                                    partial = true;
                                    diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED,
                                            "specialConditionsTypeUnsupported"));
                                    conditions.add(BeeMutationRule.Condition.unknown("specialConditionsUnreadable"));
                                } else {
                                    int conditionIndex = 0;
                                    for (int i = 0; i < special.size(); i++) {
                                        if (conditionIndex >= MAX_CONDITIONS) {
                                            partial = true;
                                            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.RULE_INCOMPLETE,
                                                    "conditionLimitReached"));
                                            break;
                                        }
                                        conditions.add(BeeMutationRule.Condition.unknown(
                                                "specialCondition" + conditionIndex++));
                                    }
                                }
                            }
                            try {
                                BeeMutationRule rule = new BeeMutationRule(parentA, parentB, child, conditions,
                                        chance, MOD_ID, probe.version());
                                if (ruleSignatures.add(rule.signature())) {
                                    rules.add(rule);
                                } else {
                                    partial = true;
                                    diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.RULE_INCOMPLETE,
                                            "duplicateMutationRuleSkipped"));
                                }
                            } catch (RuntimeException rejected) {
                                partial = true;
                                diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.RULE_INCOMPLETE,
                                        "mutationRuleRejected"));
                            }
                        }
                    }
                }
            }
            SourceStatus status = partial ? SourceStatus.PARTIAL : SourceStatus.READY;
            try {
                return new BeeCatalog(species, rules, productRules, sourceVersions, status, diagnostics);
            } catch (RuntimeException assemblyFailed) {
                diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "catalogAssemblyFailed"));
                return BeeCatalog.empty(SourceStatus.PARTIAL, diagnostics);
            }
        } catch (RuntimeException unexpected) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "catalogExtractionFailed"));
            return BeeCatalog.empty(SourceStatus.PARTIAL, diagnostics);
        }
    }

    /**
     * Reads one Forestry hive. The snapshot gates everything: an unloaded/missing block is never
     * read and never becomes EMPTY. With the module disabled nothing is probed or read.
     *
     * <p>Base Forestry hive tile slot layouts are not frozen by a real-machine capture yet, so a
     * present tile handle is reported as UNKNOWN/PARTIAL with 102 rather than guessing slot roles
     * from unverified field names. Gendustry's industrial apiary layout is read by
     * {@link GendustryBeeSource}.</p>
     */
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
        BeeHiveKind kind = kindOf(block.blockId());
        if (kind == BeeHiveKind.UNKNOWN) {
            return BeeHiveModel.observe(pos, BeeHiveKind.UNKNOWN, List.of(), null, List.of(), List.of(),
                    List.of(), List.of(), tick, com.gtnhrts.rts.api.world.Confidence.UNKNOWN,
                    SourceStatus.PARTIAL,
                    List.of(BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "hiveKindUnknown")));
        }
        OptionalModProbe.ProbeResult probe = probe();
        if (probe.status() != SourceStatus.READY) {
            List<BeeDiagnostic> diagnostics = new ArrayList<>(probe.diagnostics());
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "hiveSourceUnavailable"));
            return BeeHiveModel.observe(pos, kind, List.of(), null, List.of(), List.of(), List.of(),
                    List.of(), tick, com.gtnhrts.rts.api.world.Confidence.UNKNOWN, probe.status(), diagnostics);
        }
        List<BeeDiagnostic> diagnostics = new ArrayList<>(probe.diagnostics());
        if (hiveTile == null) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "hiveHandleMissing"));
        } else {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "baseForestryHiveLayoutUnverified"));
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.HIVE_UNREADABLE, "hiveReadRefused"));
        }
        return BeeHiveModel.observe(pos, kind, List.of(), null, List.of(), List.of(), List.of(),
                List.of(), tick, com.gtnhrts.rts.api.world.Confidence.UNKNOWN, SourceStatus.PARTIAL, diagnostics);
    }

    /** Maps only explicitly whitelisted block ids; anything else is UNKNOWN, never assumed apiary. */
    static BeeHiveKind kindOf(String blockId) {
        if (blockId == null) {
            return BeeHiveKind.UNKNOWN;
        }
        return switch (blockId) {
            case "forestry:apiary", "forestry:alveary" -> BeeHiveKind.APIARY;
            case "forestry:beeHouse", "forestry:bee_house", "forestry:beehouse" -> BeeHiveKind.BEE_HOUSE;
            default -> BeeHiveKind.UNKNOWN;
        };
    }

    private static BeeSpeciesId speciesIdOfAllele(Object allele, BeeReflectionAccess access) {
        if (allele == null) {
            return null;
        }
        BeeReflectionAccess.ReadResult<Object> uid = access.invokeNoArg(allele, ALLELE, "getUID");
        if (!uid.ok() || !(uid.value() instanceof String text)) {
            return null;
        }
        return speciesIdFromUid(text, MOD_ID);
    }

    private static BeeSpeciesId childOfMutation(Object mutation, BeeReflectionAccess access) {
        BeeReflectionAccess.ReadResult<Object> template = access.invokeNoArg(mutation, MUTATION, "getTemplate");
        if (!template.ok()) {
            return null;
        }
        List<Object> alleles = expand(template.value());
        if (alleles == null) {
            return null;
        }
        int inspected = 0;
        for (Object allele : alleles) {
            if (allele == null) {
                continue;
            }
            if (++inspected > MAX_CONDITIONS) {
                break;
            }
            if (implementsInterface(allele.getClass(), BEE_SPECIES)) {
                return speciesIdOfAllele(allele, access);
            }
        }
        return null;
    }

    /** Stable species identity from a genetic UID (never from a localized display name). */
    static BeeSpeciesId speciesIdFromUid(String uid, String fallbackMod) {
        if (uid == null) {
            return null;
        }
        String trimmed = uid.trim();
        if (trimmed.isEmpty() || trimmed.length() > 160) {
            return null;
        }
        int dot = trimmed.indexOf('.');
        String mod;
        String path;
        if (dot > 0 && dot < trimmed.length() - 1 && trimmed.indexOf(':', dot) < 0 && trimmed.indexOf(':') < 0) {
            mod = trimmed.substring(0, dot);
            path = trimmed.substring(dot + 1);
        } else {
            mod = fallbackMod;
            path = trimmed;
        }
        try {
            return BeeSpeciesId.of(mod, path);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static boolean implementsInterface(Class<?> type, String interfaceName) {
        Class<?> current = type;
        while (current != null) {
            for (Class<?> implemented : current.getInterfaces()) {
                if (implemented.getName().equals(interfaceName) || implementsInterface(implemented, interfaceName)) {
                    return true;
                }
            }
            current = current.getSuperclass();
        }
        return false;
    }

    private static List<Object> expand(Object container) {
        if (container == null) {
            return null;
        }
        List<Object> values = new ArrayList<>();
        if (container instanceof Map<?, ?> map) {
            values.addAll(map.values());
            return values;
        }
        if (container instanceof Iterable<?> iterable) {
            for (Object value : iterable) {
                values.add(value);
            }
            return values;
        }
        if (container.getClass().isArray()) {
            int length = Array.getLength(container);
            for (int i = 0; i < length; i++) {
                values.add(Array.get(container, i));
            }
            return values;
        }
        return null;
    }

    private static Double unitChance(Object raw) {
        if (!(raw instanceof Number number)) {
            return null;
        }
        double value = number.doubleValue();
        if (!Double.isFinite(value) || value < 0.0d || value > 1.0d) {
            return null;
        }
        return value;
    }

    /**
     * Forestry exposes mutation base chance on a 0..100 scale; values above 1 are normalized to
     * [0,1]. Invalid values stay null (unknown), never 0 or 1 by default.
     */
    private static Double mutationChance(Object raw) {
        if (!(raw instanceof Number number)) {
            return null;
        }
        double value = number.doubleValue();
        if (!Double.isFinite(value) || value < 0.0d || value > 100.0d) {
            return null;
        }
        return value > 1.0d ? value / 100.0d : value;
    }

    /** Evidence factory for callers that attach an observed Forestry unit. */
    public static BeeEvidence evidence(String version, long observedAtTick,
            com.gtnhrts.rts.api.world.Confidence confidence, String detail) {
        return BeeEvidence.observed("forestry", version, observedAtTick, confidence, detail);
    }

    /** A Forestry unit whose identity could not be established keeps its key and explicit UNKNOWN. */
    public static BeeUnit unknownUnit(ItemKey itemKey, com.gtnhrts.rts.addons.bees.model.BeeUnitKind kind,
            BeeEvidence evidence) {
        return BeeUnit.unknownSpecies(itemKey, kind, com.gtnhrts.rts.addons.bees.model.BeeGenome.empty(), evidence);
    }
}
