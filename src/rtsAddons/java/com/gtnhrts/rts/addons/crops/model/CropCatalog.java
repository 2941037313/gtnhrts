package com.gtnhrts.rts.addons.crops.model;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Immutable versioned crop catalog. Duplicate species ids / rule ids / conflicting entries are
 * rejected and diagnosed (first valid declaration wins, never silently overwritten or merged).
 * {@link #version()} / {@link #digest()} is a SHA-256 over the final accepted content, sources and
 * diagnostics, so optional-source appearance/removal or data changes produce a new digest.
 */
public final class CropCatalog {

    public record SourceInfo(String sourceId, String sourceVersion, CropDataSource.Status status, String digest) {

        public SourceInfo {
            CropSpecies.validateSourceId(sourceId);
            CropSpecies.validateSourceVersion(sourceVersion);
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(digest, "digest");
            if (!digest.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("source digest must be a 64-char lower-case SHA-256 hex");
            }
        }
    }

    private final List<CropSpecies> speciesList;
    private final Map<CropSpeciesId, CropSpecies> speciesById;
    private final Map<ParentPair, List<MutationRule>> mutationsByPair;
    private final List<SourceInfo> sources;
    private final List<String> availableSources;
    private final List<String> diagnostics;
    private final String version;

    private CropCatalog(List<CropSpecies> speciesList, Map<CropSpeciesId, CropSpecies> speciesById,
            Map<ParentPair, List<MutationRule>> mutationsByPair, List<SourceInfo> sources,
            List<String> availableSources, List<String> diagnostics) {
        this.speciesList = Collections.unmodifiableList(new ArrayList<>(speciesList));
        this.speciesById = Collections.unmodifiableMap(new LinkedHashMap<>(speciesById));
        Map<ParentPair, List<MutationRule>> ruleCopy = new TreeMap<>();
        for (Map.Entry<ParentPair, List<MutationRule>> entry : mutationsByPair.entrySet()) {
            ruleCopy.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        this.mutationsByPair = Collections.unmodifiableMap(ruleCopy);
        this.sources = List.copyOf(sources);
        this.availableSources = List.copyOf(availableSources);
        this.diagnostics = List.copyOf(diagnostics);
        this.version = computeVersion(this.speciesList, this.mutationsByPair, this.sources, this.diagnostics);
    }

    public static CropCatalog build(Collection<CropDataSource.Snapshot> snapshots) {
        Objects.requireNonNull(snapshots, "snapshots");
        List<CropDataSource.Snapshot> ordered = new ArrayList<>();
        for (CropDataSource.Snapshot snapshot : snapshots) {
            ordered.add(Objects.requireNonNull(snapshot, "snapshot"));
        }
        TreeSet<String> diagnostics = new TreeSet<>();
        LinkedHashMap<CropSpeciesId, CropSpecies> species = new LinkedHashMap<>();
        List<MutationRule> pendingRules = new ArrayList<>();
        List<SourceInfo> sourceInfos = new ArrayList<>();
        Set<String> seenSources = new TreeSet<>();
        for (CropDataSource.Snapshot snapshot : ordered) {
            if (!seenSources.add(snapshot.sourceId())) {
                diagnostics.add("duplicateSource:" + snapshot.sourceId());
                continue;
            }
            sourceInfos.add(new SourceInfo(snapshot.sourceId(), snapshot.sourceVersion(), snapshot.status(),
                    sha256(snapshotCanonical(snapshot))));
            diagnostics.addAll(snapshot.diagnostics());
            if (snapshot.status() != CropDataSource.Status.READY) {
                if (snapshot.diagnostics().isEmpty()) {
                    diagnostics.add("sourceUnavailable:" + snapshot.sourceId());
                }
                continue;
            }
            for (CropSpecies entry : snapshot.species()) {
                if (!entry.sourceId().equals(snapshot.sourceId())
                        || !entry.sourceVersion().equals(snapshot.sourceVersion())) {
                    diagnostics.add("speciesSourceMismatch:" + entry.id().canonical());
                    continue;
                }
                if (species.containsKey(entry.id())) {
                    diagnostics.add("duplicateSpecies:" + entry.id().canonical());
                    continue;
                }
                species.put(entry.id(), entry);
            }
            for (MutationRule rule : snapshot.mutations()) {
                if (!rule.sourceId().equals(snapshot.sourceId())
                        || !rule.sourceVersion().equals(snapshot.sourceVersion())) {
                    diagnostics.add("mutationSourceMismatch:" + rule.ruleId());
                    continue;
                }
                pendingRules.add(rule);
            }
        }
        TreeSet<String> seenRuleIds = new TreeSet<>();
        List<MutationRule> acceptedRules = new ArrayList<>();
        for (MutationRule rule : pendingRules) {
            if (!seenRuleIds.add(rule.ruleId())) {
                diagnostics.add("duplicateMutationRule:" + rule.ruleId());
                continue;
            }
            if (!species.containsKey(rule.parents().first()) || !species.containsKey(rule.parents().second())
                    || !species.containsKey(rule.child())) {
                diagnostics.add("mutationUnknownSpecies:" + rule.ruleId());
                continue;
            }
            acceptedRules.add(rule);
        }
        acceptedRules.sort((left, right) -> {
            int byId = left.ruleId().compareTo(right.ruleId());
            return byId != 0 ? byId : left.signature().compareTo(right.signature());
        });
        Map<ParentPair, List<MutationRule>> byPair = new TreeMap<>();
        for (MutationRule rule : acceptedRules) {
            byPair.computeIfAbsent(rule.parents(), key -> new ArrayList<>()).add(rule);
        }
        List<CropSpecies> speciesList = new ArrayList<>(species.values());
        speciesList.sort((left, right) -> left.id().compareTo(right.id()));
        LinkedHashMap<CropSpeciesId, CropSpecies> sortedById = new LinkedHashMap<>();
        for (CropSpecies entry : speciesList) {
            sortedById.put(entry.id(), entry);
        }
        sourceInfos.sort((left, right) -> left.sourceId().compareTo(right.sourceId()));
        TreeSet<String> available = new TreeSet<>();
        for (SourceInfo info : sourceInfos) {
            if (info.status() == CropDataSource.Status.READY) {
                available.add(info.sourceId());
            }
        }
        return new CropCatalog(speciesList, sortedById, byPair, sourceInfos, new ArrayList<>(available),
                new ArrayList<>(diagnostics));
    }

    public static CropCatalog disabled() {
        return new CropCatalog(List.of(), Map.of(), Map.of(), List.of(), List.of(), List.of("moduleDisabled"));
    }

    public static CropCatalog unavailable(String reason) {
        String token = CropDataSource.normalizeDiagnostics(List.of(reason)).get(0);
        return new CropCatalog(List.of(), Map.of(), Map.of(), List.of(), List.of(), List.of(token));
    }

    public Collection<CropSpecies> species() {
        return speciesList;
    }

    public Optional<CropSpecies> speciesById(CropSpeciesId id) {
        return id == null ? Optional.empty() : Optional.ofNullable(speciesById.get(id));
    }

    public List<MutationRule> mutationsFor(ParentPair pair) {
        if (pair == null) {
            return List.of();
        }
        return mutationsByPair.getOrDefault(pair, List.of());
    }

    public List<MutationRule> mutationsFor(CropSpeciesId first, CropSpeciesId second) {
        if (first == null || second == null) {
            return List.of();
        }
        return mutationsFor(ParentPair.of(first, second));
    }

    public List<SourceInfo> sources() {
        return sources;
    }

    public List<String> availableSources() {
        return availableSources;
    }

    public boolean hasSource(String sourceId) {
        return sourceId != null && availableSources.contains(sourceId);
    }

    public List<String> diagnostics() {
        return diagnostics;
    }

    public String version() {
        return version;
    }

    public String digest() {
        return version;
    }

    public boolean usable() {
        return !availableSources.isEmpty();
    }

    private static String snapshotCanonical(CropDataSource.Snapshot snapshot) {
        StringBuilder builder = new StringBuilder("crops-source-snapshot-v1\n");
        builder.append(snapshot.sourceId()).append('|').append(snapshot.sourceVersion()).append('|')
                .append(snapshot.status().name()).append('\n');
        for (CropSpecies entry : snapshot.species()) {
            builder.append("S ").append(speciesCanonical(entry)).append('\n');
        }
        for (MutationRule rule : snapshot.mutations()) {
            builder.append("R ").append(ruleCanonical(rule)).append('\n');
        }
        for (String diagnostic : snapshot.diagnostics()) {
            builder.append("D ").append(diagnostic).append('\n');
        }
        return builder.toString();
    }

    private static String computeVersion(List<CropSpecies> species, Map<ParentPair, List<MutationRule>> rules,
            List<SourceInfo> sources, List<String> diagnostics) {
        StringBuilder builder = new StringBuilder("crops-catalog-v1\n");
        for (CropSpecies entry : species) {
            builder.append("S ").append(speciesCanonical(entry)).append('\n');
        }
        for (Map.Entry<ParentPair, List<MutationRule>> entry : rules.entrySet()) {
            for (MutationRule rule : entry.getValue()) {
                builder.append("R ").append(ruleCanonical(rule)).append('\n');
            }
        }
        for (SourceInfo source : sources) {
            builder.append("O ").append(source.sourceId()).append('|').append(source.sourceVersion()).append('|')
                    .append(source.status().name()).append('|').append(source.digest()).append('\n');
        }
        for (String diagnostic : diagnostics) {
            builder.append("D ").append(diagnostic).append('\n');
        }
        return sha256(builder.toString());
    }

    private static String speciesCanonical(CropSpecies species) {
        StringBuilder builder = new StringBuilder();
        builder.append(species.id().canonical()).append('|').append(species.nameKey()).append('|')
                .append(species.tier().level()).append('|').append(species.stats().growth()).append(',')
                .append(species.stats().gain()).append(',').append(species.stats().resistance()).append('|');
        for (ItemKey key : species.seedKeys()) {
            builder.append(key.canonical()).append(';');
        }
        builder.append('|');
        for (ItemKey key : species.productKeys()) {
            builder.append(key.canonical()).append(';');
        }
        builder.append('|');
        requirementCanonical(builder, species.requirement());
        builder.append('|').append(species.sourceId()).append(':').append(species.sourceVersion());
        return builder.toString();
    }

    private static String ruleCanonical(MutationRule rule) {
        StringBuilder builder = new StringBuilder();
        builder.append(rule.ruleId()).append('|').append(rule.parents().canonical()).append('|')
                .append(rule.child().canonical()).append('|').append(rule.minParentStats().growth()).append(',')
                .append(rule.minParentStats().gain()).append(',').append(rule.minParentStats().resistance())
                .append('|').append(Double.toString(rule.weight())).append('|').append(rule.sourceId()).append(':')
                .append(rule.sourceVersion()).append('|');
        if (rule.environment() == null) {
            builder.append("env=none");
        } else {
            builder.append("env=");
            requirementCanonical(builder, rule.environment());
        }
        return builder.toString();
    }

    private static void requirementCanonical(StringBuilder builder, CropRequirement requirement) {
        builder.append("soil=");
        for (String id : requirement.soil().allowedBlockIds()) {
            builder.append(id).append(',');
        }
        builder.append(':').append(requirement.soil().minMoisture());
        builder.append(";water=");
        for (String id : requirement.water().allowedBlockIds()) {
            builder.append(id).append(',');
        }
        builder.append(':').append(requirement.water().horizontalRadius()).append(':')
                .append(requirement.water().minDy()).append(':').append(requirement.water().maxDy());
        builder.append(";light=").append(requirement.light().minStrength()).append(':')
                .append(requirement.light().channel().name());
    }

    static String sha256(String canonical) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                hex.append(Character.forDigit((value >>> 4) & 0xF, 16));
                hex.append(Character.forDigit(value & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", impossible);
        }
    }
}
