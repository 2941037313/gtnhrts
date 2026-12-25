package com.gtnhrts.rts.autocore.plan.batch;

import com.gtnhrts.rts.autocore.plan.core.BatchChain;
import com.gtnhrts.rts.autocore.plan.core.BatchShard;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Deterministic batch-to-shard distribution and its serial dependency chains. */
public record ShardPlan(int shardCount, int remainder, List<BatchShard> shards,
        List<BatchChain> chains) {

    public ShardPlan {
        if (shardCount <= 0 || remainder < 0 || remainder >= shardCount) {
            throw new IllegalArgumentException("shardCount/remainder invalid");
        }
        List<BatchShard> shardCopy = new ArrayList<>();
        long sum = 0L;
        for (BatchShard shard : Objects.requireNonNull(shards, "shards")) {
            shardCopy.add(Objects.requireNonNull(shard, "shard"));
            sum += shard.batches();
        }
        shardCopy.sort(Comparator.comparingInt(BatchShard::index));
        if (shardCopy.size() != shardCount) {
            throw new IllegalArgumentException("shardCount must equal shards size");
        }
        for (int i = 0; i < shardCopy.size(); i++) {
            if (shardCopy.get(i).index() != i || shardCopy.get(i).batches() <= 0) {
                throw new IllegalArgumentException("shards must be positive and indexed from zero");
            }
        }
        if (sum > Integer.MAX_VALUE || (int) (sum % shardCount) != remainder) {
            throw new IllegalArgumentException("remainder must equal totalBatches % shardCount");
        }
        int totalBatches = (int) sum;
        int quotient = totalBatches / shardCount;
        for (int i = 0; i < shardCopy.size(); i++) {
            int expected = quotient + (i < remainder ? 1 : 0);
            if (shardCopy.get(i).batches() != expected) {
                throw new IllegalArgumentException("shards must follow quotient plus remainder rule");
            }
        }
        ShardPlan.validateChains(shardCopy.size(), chains);
        shards = Collections.unmodifiableList(shardCopy);
        List<BatchChain> chainCopy = new ArrayList<>();
        for (BatchChain chain : chains) {
            chainCopy.add(Objects.requireNonNull(chain, "chain"));
        }
        chainCopy.sort(Comparator.comparingInt(BatchChain::fromShard)
                .thenComparingInt(BatchChain::toShard).thenComparing(BatchChain::sharedPort));
        for (int i = 1; i < chainCopy.size(); i++) {
            BatchChain previous = chainCopy.get(i - 1);
            BatchChain current = chainCopy.get(i);
            if (previous.fromShard() == current.fromShard()
                    && previous.toShard() == current.toShard()) {
                throw new IllegalArgumentException("only one chain per shard pair is allowed");
            }
        }
        chains = Collections.unmodifiableList(chainCopy);
    }

    public static ShardPlan of(List<BatchShard> shards, List<BatchChain> chains) {
        Objects.requireNonNull(shards, "shards");
        if (shards.isEmpty()) {
            throw new IllegalArgumentException("at least one shard required");
        }
        long total = 0L;
        for (BatchShard shard : shards) {
            Objects.requireNonNull(shard, "shard");
            total += shard.batches();
        }
        if (total > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("shard batches overflow");
        }
        int count = shards.size();
        return new ShardPlan(count, (int) (total % count), shards, chains);
    }

    private static void validateChains(int shardCount, List<BatchChain> chains) {
        Objects.requireNonNull(chains, "chains");
        for (BatchChain chain : chains) {
            Objects.requireNonNull(chain, "chain");
            if (chain.fromShard() >= shardCount || chain.toShard() >= shardCount) {
                throw new IllegalArgumentException("chain references unknown shard");
            }
        }
    }
}
