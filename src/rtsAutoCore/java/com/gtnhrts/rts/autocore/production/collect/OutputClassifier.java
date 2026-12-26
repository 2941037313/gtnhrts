package com.gtnhrts.rts.autocore.production.collect;

import com.gtnhrts.rts.api.plan.OutputDisposition;
import com.gtnhrts.rts.api.plan.OutputPolicy;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** C05/C04 classification by role + chanceBp; never treats a chance output as guaranteed. */
public final class OutputClassifier {
    public enum Category { PRIMARY_GUARANTEED, PRIMARY_CHANCED, EXTRA_GUARANTEED, EXTRA_CHANCED }

    public record Classification(List<OutputSpec> primaryGuaranteed, List<OutputSpec> primaryChanced,
            List<OutputSpec> guaranteedExtras, List<OutputSpec> chancedExtras) {
        public Classification {
            primaryGuaranteed = List.copyOf(Objects.requireNonNull(primaryGuaranteed, "primaryGuaranteed"));
            primaryChanced = List.copyOf(Objects.requireNonNull(primaryChanced, "primaryChanced"));
            guaranteedExtras = List.copyOf(Objects.requireNonNull(guaranteedExtras, "guaranteedExtras"));
            chancedExtras = List.copyOf(Objects.requireNonNull(chancedExtras, "chancedExtras"));
        }

        public List<OutputSpec> all() {
            List<OutputSpec> all = new ArrayList<>();
            all.addAll(primaryGuaranteed);
            all.addAll(primaryChanced);
            all.addAll(guaranteedExtras);
            all.addAll(chancedExtras);
            return List.copyOf(all);
        }
    }

    private OutputClassifier() {
    }

    public static String key(OutputSpec spec) {
        Objects.requireNonNull(spec, "spec");
        return spec.item() != null ? spec.item().canonical() : spec.fluid().canonical();
    }

    public static Category category(OutputSpec spec) {
        Objects.requireNonNull(spec, "spec");
        boolean guaranteed = spec.guaranteed();
        if (spec.role() == OutputRole.PRIMARY) {
            return guaranteed ? Category.PRIMARY_GUARANTEED : Category.PRIMARY_CHANCED;
        }
        return guaranteed ? Category.EXTRA_GUARANTEED : Category.EXTRA_CHANCED;
    }

    public static boolean isGuaranteedExtra(OutputSpec spec) {
        return spec.role() == OutputRole.EXTRA && spec.guaranteed();
    }

    public static boolean isChancedExtra(OutputSpec spec) {
        return spec.role() == OutputRole.EXTRA && !spec.guaranteed();
    }

    public static boolean requiresCountedTarget(OutputSpec spec) {
        return spec.role() == OutputRole.PRIMARY || spec.guaranteed();
    }

    public static OutputDisposition disposition(OutputPolicy policy, OutputSpec spec) {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(spec, "spec");
        if (spec.role() == OutputRole.PRIMARY) return policy.main();
        return spec.guaranteed() ? policy.guaranteedExtras() : policy.chancedExtras();
    }

    public static Classification classify(List<OutputSpec> outputs) {
        Objects.requireNonNull(outputs, "outputs");
        List<OutputSpec> primaryGuaranteed = new ArrayList<>();
        List<OutputSpec> primaryChanced = new ArrayList<>();
        List<OutputSpec> guaranteedExtras = new ArrayList<>();
        List<OutputSpec> chancedExtras = new ArrayList<>();
        Map<String, OutputSpec> seen = new LinkedHashMap<>();
        int primaries = 0;
        for (OutputSpec spec : outputs) {
            Objects.requireNonNull(spec, "output spec");
            String key = key(spec);
            if (seen.put(key, spec) != null) {
                throw new IllegalArgumentException("duplicate output key in projection");
            }
            if (spec.role() == OutputRole.PRIMARY) {
                primaries++;
                if (primaries > 1) throw new IllegalArgumentException("at most one primary output is supported");
            }
            switch (category(spec)) {
                case PRIMARY_GUARANTEED -> primaryGuaranteed.add(spec);
                case PRIMARY_CHANCED -> primaryChanced.add(spec);
                case EXTRA_GUARANTEED -> guaranteedExtras.add(spec);
                case EXTRA_CHANCED -> chancedExtras.add(spec);
            }
        }
        return new Classification(primaryGuaranteed, primaryChanced, guaranteedExtras, chancedExtras);
    }

    public static Map<String, OutputSpec> byKey(List<OutputSpec> outputs) {
        LinkedHashMap<String, OutputSpec> map = new LinkedHashMap<>();
        for (OutputSpec spec : outputs) {
            String key = key(Objects.requireNonNull(spec, "output spec"));
            if (map.put(key, spec) != null) throw new IllegalArgumentException("duplicate output key");
        }
        return Collections.unmodifiableMap(map);
    }
}
