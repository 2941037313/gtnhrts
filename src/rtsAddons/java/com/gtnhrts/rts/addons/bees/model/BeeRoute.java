package com.gtnhrts.rts.addons.bees.model;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Result of {@link BeeRoutePlanner}. A route is bound to one exact {@link BeeCatalog#version()};
 * once the catalog version changes the route is stale and must be rebuilt, never reused.
 */
public final class BeeRoute {

    private final BeeSpeciesId target;
    private final boolean found;
    private final boolean alreadyInStock;
    private final List<BeeRouteStep> steps;
    private final List<String> missing;
    private final List<String> uncertainties;
    private final Map<String, String> sourceVersions;
    private final String catalogVersion;
    private final List<BeeDiagnostic> diagnostics;

    private BeeRoute(BeeSpeciesId target, boolean found, boolean alreadyInStock,
            Collection<BeeRouteStep> steps, Collection<String> missing, Collection<String> uncertainties,
            Map<String, String> sourceVersions, String catalogVersion,
            Collection<BeeDiagnostic> diagnostics) {
        this.target = Objects.requireNonNull(target, "target");
        this.found = found;
        this.alreadyInStock = alreadyInStock;
        List<BeeRouteStep> stepCopy = new ArrayList<>();
        for (BeeRouteStep step : steps) {
            stepCopy.add(Objects.requireNonNull(step, "step"));
        }
        this.steps = Collections.unmodifiableList(stepCopy);
        this.missing = normalizeTokens(missing);
        this.uncertainties = normalizeTokens(uncertainties);
        TreeMap<String, String> versions = new TreeMap<>();
        for (Map.Entry<String, String> entry : Objects.requireNonNull(sourceVersions, "sourceVersions").entrySet()) {
            versions.put(Objects.requireNonNull(entry.getKey(), "source id"),
                    Objects.requireNonNull(entry.getValue(), "source version"));
        }
        this.sourceVersions = Collections.unmodifiableMap(versions);
        Objects.requireNonNull(catalogVersion, "catalogVersion");
        if (catalogVersion.isEmpty() || catalogVersion.length() > 128) {
            throw new IllegalArgumentException("catalogVersion must be non-empty and bounded");
        }
        this.catalogVersion = catalogVersion;
        this.diagnostics = diagnostics == null ? List.of() : BeeDiagnostics.normalize(diagnostics);
    }

    public static BeeRoute found(BeeSpeciesId target, Collection<BeeRouteStep> steps,
            Collection<String> uncertainties, Map<String, String> sourceVersions, String catalogVersion,
            boolean alreadyInStock, Collection<BeeDiagnostic> diagnostics) {
        List<BeeRouteStep> copy = steps == null ? List.of() : new ArrayList<>(steps);
        if (alreadyInStock && !copy.isEmpty()) {
            throw new IllegalArgumentException("a route already satisfied by stock has no steps");
        }
        if (!alreadyInStock && copy.isEmpty()) {
            throw new IllegalArgumentException("a found breeding route needs at least one step");
        }
        return new BeeRoute(target, true, alreadyInStock, copy, List.of(), uncertainties,
                sourceVersions, catalogVersion, diagnostics);
    }

    public static BeeRoute notFound(BeeSpeciesId target, Collection<String> missing,
            Collection<String> uncertainties, Map<String, String> sourceVersions, String catalogVersion,
            Collection<BeeDiagnostic> diagnostics) {
        return new BeeRoute(target, false, false, List.of(), missing, uncertainties,
                sourceVersions, catalogVersion, diagnostics);
    }

    private static List<String> normalizeTokens(Collection<String> tokens) {
        if (tokens == null) {
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String token : tokens) {
            String present = Objects.requireNonNull(token, "token").trim();
            if (present.isEmpty() || present.length() > 200) {
                throw new IllegalArgumentException("route token must be 1..200 characters");
            }
            for (int i = 0; i < present.length(); i++) {
                char c = present.charAt(i);
                if (c < 0x20 || c == 0x7f) {
                    throw new IllegalArgumentException("route token must not contain control characters");
                }
            }
            unique.add(present);
        }
        List<String> sorted = new ArrayList<>(unique);
        Collections.sort(sorted);
        return Collections.unmodifiableList(sorted);
    }

    public BeeSpeciesId target() {
        return target;
    }

    public boolean found() {
        return found;
    }

    /** True when target species already has an actionable unit, so no breeding step is needed. */
    public boolean alreadyInStock() {
        return alreadyInStock;
    }

    public List<BeeRouteStep> steps() {
        return steps;
    }

    public List<String> missing() {
        return missing;
    }

    public List<String> uncertainties() {
        return uncertainties;
    }

    public Map<String, String> sourceVersions() {
        return sourceVersions;
    }

    public String catalogVersion() {
        return catalogVersion;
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

    /** A route is valid only for the exact catalog version it was planned against. */
    public boolean isValidFor(BeeCatalog catalog) {
        return catalog != null && catalogVersion.equals(catalog.version());
    }

    public boolean isValidFor(String version) {
        return version != null && catalogVersion.equals(version);
    }

    public long uncertainConditionCount() {
        long count = 0L;
        for (BeeRouteStep step : steps) {
            count += step.uncertainConditionCount();
        }
        return count;
    }

    public boolean hasUncertainty() {
        return !uncertainties.isEmpty() || uncertainConditionCount() > 0L;
    }
}
