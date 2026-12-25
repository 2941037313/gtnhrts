package com.gtnhrts.rts.addons.crops.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * Immutable read-only source of crop species and mutation declarations. A base source is supplied
 * by the caller; the optional CropsNH source is probed lazily by name without ever linking or
 * importing a CropsNH class. Loading never writes, never creates files and never caches globally.
 */
public interface CropDataSource {

    String sourceId();

    /** Performs one read/probe and returns a fresh immutable snapshot. */
    Snapshot load();

    enum Status {
        READY,
        UNAVAILABLE,
        DISABLED;

        public boolean usable() {
            return this == READY;
        }
    }

    /** Immutable result of one source read. Only READY snapshots may carry entries. */
    record Snapshot(String sourceId, String sourceVersion, Status status, List<CropSpecies> species,
            List<MutationRule> mutations, List<String> diagnostics) {

        public Snapshot {
            CropSpecies.validateSourceId(sourceId);
            CropSpecies.validateSourceVersion(sourceVersion);
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(species, "species");
            Objects.requireNonNull(mutations, "mutations");
            List<CropSpecies> speciesCopy = new ArrayList<>();
            for (CropSpecies entry : species) {
                speciesCopy.add(Objects.requireNonNull(entry, "species entry"));
            }
            List<MutationRule> ruleCopy = new ArrayList<>();
            for (MutationRule entry : mutations) {
                ruleCopy.add(Objects.requireNonNull(entry, "mutation entry"));
            }
            if (status != Status.READY && (!speciesCopy.isEmpty() || !ruleCopy.isEmpty())) {
                throw new IllegalArgumentException("a non-ready source snapshot must not carry entries");
            }
            speciesCopy.sort((left, right) -> left.id().compareTo(right.id()));
            ruleCopy.sort((left, right) -> {
                int byId = left.ruleId().compareTo(right.ruleId());
                return byId != 0 ? byId : left.signature().compareTo(right.signature());
            });
            species = Collections.unmodifiableList(speciesCopy);
            mutations = Collections.unmodifiableList(ruleCopy);
            diagnostics = normalizeDiagnostics(diagnostics);
        }

        public static Snapshot ready(String sourceId, String sourceVersion, Collection<CropSpecies> species,
                Collection<MutationRule> mutations, Collection<String> diagnostics) {
            List<CropSpecies> speciesCopy = species == null ? new ArrayList<>() : new ArrayList<>(species);
            List<MutationRule> mutationCopy = mutations == null ? new ArrayList<>() : new ArrayList<>(mutations);
            return new Snapshot(sourceId, sourceVersion, Status.READY, speciesCopy, mutationCopy,
                    diagnostics == null ? List.of() : normalizeDiagnostics(diagnostics));
        }

        public static Snapshot unavailable(String sourceId, String sourceVersion, String reason) {
            return new Snapshot(sourceId, sourceVersion, Status.UNAVAILABLE, List.of(), List.of(), List.of(reason));
        }

        public static Snapshot disabled(String sourceId, String sourceVersion) {
            return new Snapshot(sourceId, sourceVersion, Status.DISABLED, List.of(), List.of(), List.of());
        }
    }

    static List<String> normalizeDiagnostics(Collection<String> diagnostics) {
        Objects.requireNonNull(diagnostics, "diagnostics");
        TreeSet<String> tokens = new TreeSet<>();
        for (String token : diagnostics) {
            String present = Objects.requireNonNull(token, "diagnostic token").trim();
            if (present.isEmpty() || present.length() > 180) {
                throw new IllegalArgumentException("diagnostic token must be 1..180 characters");
            }
            for (int i = 0; i < present.length(); i++) {
                char c = present.charAt(i);
                if (c < 0x20 || c == 0x7f) {
                    throw new IllegalArgumentException("diagnostic token must not contain control characters");
                }
            }
            tokens.add(present);
        }
        return Collections.unmodifiableList(new ArrayList<>(tokens));
    }

    /** Fixed base/optional source built from already-normalized in-memory data. */
    static CropDataSource base(String sourceId, String sourceVersion, Collection<CropSpecies> species,
            Collection<MutationRule> mutations) {
        String checkedId = CropSpecies.validateSourceId(sourceId);
        String checkedVersion = CropSpecies.validateSourceVersion(sourceVersion);
        List<CropSpecies> speciesCopy = List.copyOf(Objects.requireNonNull(species, "species"));
        List<MutationRule> mutationsCopy = List.copyOf(Objects.requireNonNull(mutations, "mutations"));
        return new CropDataSource() {
            @Override
            public String sourceId() {
                return checkedId;
            }

            @Override
            public Snapshot load() {
                return Snapshot.ready(checkedId, checkedVersion, speciesCopy, mutationsCopy, List.of());
            }
        };
    }

    static CropDataSource unavailable(String sourceId, String sourceVersion, String reason) {
        String checkedId = CropSpecies.validateSourceId(sourceId);
        String checkedVersion = CropSpecies.validateSourceVersion(sourceVersion);
        String checkedReason = CropDataSource.normalizeDiagnostics(List.of(reason)).get(0);
        return new CropDataSource() {
            @Override
            public String sourceId() {
                return checkedId;
            }

            @Override
            public Snapshot load() {
                return Snapshot.unavailable(checkedId, checkedVersion, checkedReason);
            }
        };
    }

    /**
     * Optional CropsNH source. When disabled it returns DISABLED without touching the loader or
     * version lookup. When enabled it probes only {@code Class.forName(..., false, loader)} for
     * the main class, checks the declared version prefix and maps already-normalized entries.
     * Missing/unsupported/unmappable CropsNH data is UNAVAILABLE for this source only; the base
     * catalog and field evaluation continue unaffected.
     */
    static CropDataSource cropsNh(boolean enabled, ClassLoader loader,
            Function<String, String> versionLookup, BooleanSupplier mainThread, String mappedSourceVersion,
            Collection<CropSpecies> mappedSpecies, Collection<MutationRule> mappedMutations,
            Collection<String> mappedDiagnostics) {
        final String modId = "cropsnh";
        final String presenceClass = "com.gtnewhorizons.cropsnh.CropsNH";
        final String supportedPrefix = "2.";
        final String fallbackVersion = mappedSourceVersion == null || mappedSourceVersion.isBlank()
                ? "unknown" : mappedSourceVersion;
        final List<CropSpecies> speciesCopy = mappedSpecies == null ? List.of() : List.copyOf(mappedSpecies);
        final List<MutationRule> rulesCopy = mappedMutations == null ? List.of() : List.copyOf(mappedMutations);
        final List<String> diagnosticCopy = mappedDiagnostics == null ? List.of()
                : CropDataSource.normalizeDiagnostics(mappedDiagnostics);
        final ClassLoader effectiveLoader = loader == null ? CropDataSource.class.getClassLoader() : loader;
        final BooleanSupplier threadCheck = mainThread == null ? () -> true : mainThread;
        return new CropDataSource() {
            @Override
            public String sourceId() {
                return modId;
            }

            @Override
            public Snapshot load() {
                if (!enabled) {
                    return Snapshot.disabled(modId, fallbackVersion);
                }
                boolean onMainThread;
                try {
                    onMainThread = threadCheck.getAsBoolean();
                } catch (RuntimeException failure) {
                    onMainThread = false;
                }
                if (!onMainThread) {
                    return Snapshot.unavailable(modId, fallbackVersion, "optionalSourceUnavailable:cropsnh:offMainThread");
                }
                String version = fallbackVersion;
                if (versionLookup != null) {
                    try {
                        String reported = versionLookup.apply(modId);
                        if (reported != null && !reported.isBlank()) {
                            version = sanitizeVersion(reported);
                        }
                    } catch (RuntimeException failure) {
                        return Snapshot.unavailable(modId, fallbackVersion,
                                "optionalSourceUnavailable:cropsnh:versionLookupFailed");
                    }
                }
                if (!"unknown".equals(version) && !version.startsWith(supportedPrefix)) {
                    return Snapshot.unavailable(modId, version, "optionalSourceUnavailable:cropsnh:versionUnsupported");
                }
                boolean present = false;
                boolean refused = false;
                try {
                    Class.forName(presenceClass, false, effectiveLoader);
                    present = true;
                } catch (ClassNotFoundException | LinkageError absent) {
                    present = false;
                } catch (RuntimeException denied) {
                    refused = true;
                } catch (Throwable other) {
                    refused = true;
                }
                if (!present) {
                    return Snapshot.unavailable(modId, version, refused
                            ? "optionalSourceUnavailable:cropsnh:classRefused"
                            : "optionalSourceUnavailable:cropsnh:missing");
                }
                if (speciesCopy.isEmpty() && rulesCopy.isEmpty()) {
                    return Snapshot.unavailable(modId, version,
                            "optionalSourceUnavailable:cropsnh:dataUnmappable");
                }
                return Snapshot.ready(modId, version, speciesCopy, rulesCopy, diagnosticCopy);
            }
        };
    }

    private static String sanitizeVersion(String raw) {
        String trimmed = raw.trim();
        if (trimmed.length() > 48) {
            trimmed = trimmed.substring(0, 48);
        }
        StringBuilder safe = new StringBuilder();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c >= 0x21 && c <= 0x7e) {
                safe.append(c);
            }
        }
        String value = safe.toString();
        return value.isEmpty() ? "unknown" : value;
    }
}
