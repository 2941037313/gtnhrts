package com.gtnhrts.rts.automation.plan;

import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.PlanBudget;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.world.Observation;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Read-only snapshot seam for assembling a PlanRequest. Real P029/P031/P051–P055 aggregation
 * is injected by the host; this interface never reads a GUI, task, reservation or world itself.
 */
@FunctionalInterface
public interface PlanSnapshotSource {
    Optional<Snapshot> read();

    /**
     * Goal-aware read used when pins/policy depend on the requested target (for example a pinned
     * crafting recipe). Legacy sources keep implementing {@link #read()}; the default delegates so
     * existing behaviour is unchanged.
     */
    default Optional<Snapshot> read(Goal goal) {
        return read();
    }

    record Snapshot(long generation, long worldRevision, Observation observation, boolean confirmedStockKnown,
            Map<ResourceKey, Integer> confirmedStock, RecipeCatalog catalog, List<Station> stations,
            PortTopology topology, PlanPolicy policy, PlanBudget budget) {
        public Snapshot {
            if (generation < 0L || worldRevision < 0L) throw new IllegalArgumentException("negative snapshot revision");
            Objects.requireNonNull(observation, "observation");
            Objects.requireNonNull(confirmedStock, "confirmedStock");
            Objects.requireNonNull(catalog, "catalog");
            Objects.requireNonNull(stations, "stations");
            Objects.requireNonNull(topology, "topology");
            Objects.requireNonNull(policy, "policy");
            Objects.requireNonNull(budget, "budget");
            if (observation.worldRevision() != worldRevision)
                throw new IllegalArgumentException("observation worldRevision must match snapshot");
            TreeMap<String, ResourceKey> order = new TreeMap<>();
            for (ResourceKey key : confirmedStock.keySet()) {
                Objects.requireNonNull(key, "stock key");
                order.put(key.canonical(), key);
            }
            LinkedHashMap<ResourceKey, Integer> copy = new LinkedHashMap<>();
            for (ResourceKey key : order.values()) {
                Integer amount = Objects.requireNonNull(confirmedStock.get(key), "stock amount");
                if (amount < 0) throw new IllegalArgumentException("negative confirmed stock");
                if (amount > 0) copy.put(key, amount);
            }
            confirmedStock = Collections.unmodifiableMap(copy);
            stations = List.copyOf(stations);
        }
    }
}
