package com.gtnhrts.rts.addons.bees.model;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.SourceStatus;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Immutable, versioned bee data catalog. Species, mutation rules and product rules exist only
 * here; no rule is inferred from names or similarity. {@link #version()} is a SHA-256 digest of
 * all canonical catalog content, so any changed species/rule/condition/chance/source version
 * invalidates routes planned against an older version.
 */
public final class BeeCatalog {

    private static final Pattern SOURCE_ID = Pattern.compile("[a-z0-9_][a-z0-9_.-]{0,63}");

    private final Set<BeeSpeciesId> species;
    private final List<BeeMutationRule> rules;
    private final List<BeeProductRule> products;
    private final Map<String, String> sourceVersions;
    private final SourceStatus status;
    private final List<BeeDiagnostic> diagnostics;
    private final String version;

    public BeeCatalog(Collection<BeeSpeciesId> species, Collection<BeeMutationRule> rules,
            Collection<BeeProductRule> products, Map<String, String> sourceVersions) {
        this(species, rules, products, sourceVersions, SourceStatus.READY, List.of());
    }

    public BeeCatalog(Collection<BeeSpeciesId> species, Collection<BeeMutationRule> rules,
            Collection<BeeProductRule> products, Map<String, String> sourceVersions,
            SourceStatus status, Collection<BeeDiagnostic> diagnostics) {
        Objects.requireNonNull(species, "species");
        Objects.requireNonNull(rules, "rules");
        Objects.requireNonNull(products, "products");
        Objects.requireNonNull(sourceVersions, "sourceVersions");
        Objects.requireNonNull(status, "status");
        TreeSet<BeeSpeciesId> speciesCopy = new TreeSet<>();
        for (BeeSpeciesId id : species) {
            speciesCopy.add(Objects.requireNonNull(id, "species id"));
        }
        this.species = Collections.unmodifiableSet(speciesCopy);

        List<BeeMutationRule> ruleCopy = new ArrayList<>();
        Set<String> ruleSignatures = new HashSet<>();
        for (BeeMutationRule rule : rules) {
            BeeMutationRule present = Objects.requireNonNull(rule, "mutation rule");
            requireDeclared(speciesCopy, present.parentA());
            requireDeclared(speciesCopy, present.parentB());
            requireDeclared(speciesCopy, present.child());
            if (!ruleSignatures.add(present.signature())) {
                throw new IllegalArgumentException("duplicate mutation rule signature: " + present.signature());
            }
            ruleCopy.add(present);
        }
        ruleCopy.sort(Comparator.comparing(BeeMutationRule::signature));
        this.rules = Collections.unmodifiableList(ruleCopy);

        List<BeeProductRule> productCopy = new ArrayList<>();
        Set<String> productSignatures = new HashSet<>();
        for (BeeProductRule product : products) {
            BeeProductRule present = Objects.requireNonNull(product, "product rule");
            requireDeclared(speciesCopy, present.species());
            if (!productSignatures.add(present.signature())) {
                throw new IllegalArgumentException("duplicate product rule signature: " + present.signature());
            }
            productCopy.add(present);
        }
        productCopy.sort(Comparator.comparing((BeeProductRule rule) -> rule.species().canonical())
                .thenComparing(BeeProductRule::signature));
        this.products = Collections.unmodifiableList(productCopy);

        TreeMap<String, String> versions = new TreeMap<>();
        for (Map.Entry<String, String> entry : sourceVersions.entrySet()) {
            String sourceId = Objects.requireNonNull(entry.getKey(), "source id");
            String sourceVersion = Objects.requireNonNull(entry.getValue(), "source version");
            if (!SOURCE_ID.matcher(sourceId).matches()) {
                throw new IllegalArgumentException("invalid source id");
            }
            if (sourceVersion.isEmpty() || sourceVersion.length() > 64) {
                throw new IllegalArgumentException("source version must be 1..64 characters");
            }
            for (int i = 0; i < sourceVersion.length(); i++) {
                char c = sourceVersion.charAt(i);
                if (c < 0x20 || c == 0x7f) {
                    throw new IllegalArgumentException("source version must not contain control characters");
                }
            }
            versions.put(sourceId, sourceVersion);
        }
        this.sourceVersions = Collections.unmodifiableMap(versions);
        this.status = status;
        this.diagnostics = diagnostics == null ? List.of() : BeeDiagnostics.normalize(diagnostics);
        this.version = digest();
    }

    public static BeeCatalog empty(SourceStatus status, Collection<BeeDiagnostic> diagnostics) {
        return new BeeCatalog(List.of(), List.of(), List.of(), Map.of(), status, diagnostics);
    }

    private static void requireDeclared(Set<BeeSpeciesId> species, BeeSpeciesId id) {
        if (!species.contains(id)) {
            throw new IllegalArgumentException("catalog rule references undeclared species: " + id);
        }
    }

    private String digest() {
        StringBuilder canonical = new StringBuilder("bees-catalog-v1\n");
        canonical.append("status=").append(status.name()).append('\n');
        for (BeeSpeciesId id : species) {
            canonical.append("S ").append(id.canonical()).append('\n');
        }
        for (BeeMutationRule rule : rules) {
            canonical.append("R ").append(rule.signature())
                    .append("|chance=").append(rule.chance() == null ? "?" : Double.toString(rule.chance()));
            appendConditions(canonical, rule.conditions());
            canonical.append('\n');
        }
        for (BeeProductRule rule : products) {
            canonical.append("P ").append(rule.signature())
                    .append("|chance=").append(rule.chance() == null ? "?" : Double.toString(rule.chance()));
            appendConditions(canonical, rule.conditions());
            canonical.append('\n');
        }
        for (Map.Entry<String, String> entry : sourceVersions.entrySet()) {
            canonical.append("V ").append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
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

    private static void appendConditions(StringBuilder builder, List<BeeMutationRule.Condition> conditions) {
        builder.append("|conditions=");
        for (BeeMutationRule.Condition condition : conditions) {
            builder.append(condition.key()).append(':').append(condition.state().name()).append(';');
        }
    }

    public Set<BeeSpeciesId> species() {
        return species;
    }

    public List<BeeMutationRule> rules() {
        return rules;
    }

    public List<BeeProductRule> products() {
        return products;
    }

    public Map<String, String> sourceVersions() {
        return sourceVersions;
    }

    public SourceStatus status() {
        return status;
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

    public boolean usable() {
        return status.usable();
    }

    public boolean knowsSpecies(BeeSpeciesId id) {
        return id != null && species.contains(id);
    }

    public String version() {
        return version;
    }

    /** Rules whose declared child is {@code child}; stable signature order. */
    public List<BeeMutationRule> rulesProducing(BeeSpeciesId child) {
        if (child == null) {
            return List.of();
        }
        List<BeeMutationRule> matches = new ArrayList<>();
        for (BeeMutationRule rule : rules) {
            if (rule.child().equals(child)) {
                matches.add(rule);
            }
        }
        return List.copyOf(matches);
    }

    /** Product rules declared for exactly this species; stable order. */
    public List<BeeProductRule> productsFor(BeeSpeciesId speciesId) {
        if (speciesId == null) {
            return List.of();
        }
        List<BeeProductRule> matches = new ArrayList<>();
        for (BeeProductRule rule : products) {
            if (rule.species().equals(speciesId)) {
                matches.add(rule);
            }
        }
        return List.copyOf(matches);
    }
}
