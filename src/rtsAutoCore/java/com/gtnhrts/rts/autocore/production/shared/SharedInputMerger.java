package com.gtnhrts.rts.autocore.production.shared;

import com.gtnhrts.rts.api.plan.SharedGroup;
import com.gtnhrts.rts.api.plan.SharedKind;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Explicit shared-input merge ledger. One merge is one physical feed with one stock
 * deduction; contributions are attributed once to each (order, stage). Retrying the same
 * logical merge returns the original feed with newlyDeducted=0. It never reads stock.
 */
public final class SharedInputMerger {

    public record Contribution(String orderId, int stageIndex, int amount) {
        public Contribution {
            requireText(orderId, "orderId");
            if (stageIndex < 0 || amount <= 0) {
                throw new IllegalArgumentException("stageIndex must be >= 0 and amount must be > 0");
            }
        }
    }

    public record Feed(String mergeId, String groupId, SharedKind kind, String key, int total,
            List<Contribution> contributions, int physicalDeposits, long tick) {
        public Feed {
            requireText(mergeId, "mergeId");
            requireText(groupId, "groupId");
            Objects.requireNonNull(kind, "kind");
            requireText(key, "key");
            if (total <= 0 || physicalDeposits != 1 || tick < 0) {
                throw new IllegalArgumentException("invalid feed total/deposits/tick");
            }
            contributions = List.copyOf(Objects.requireNonNull(contributions, "contributions"));
            long sum = 0;
            for (Contribution contribution : contributions) {
                sum += contribution.amount();
            }
            if (sum != total) {
                throw new IllegalArgumentException("feed attribution must equal total");
            }
        }
    }

    public record Result(Feed feed, int newlyDeducted, int availableAfter, boolean newlyCommitted) {
        public Result {
            Objects.requireNonNull(feed, "feed");
            if (newlyDeducted < 0 || availableAfter < 0) {
                throw new IllegalArgumentException("negative deduction/availability");
            }
        }
    }

    private final Map<String, Feed> feeds = new TreeMap<>();

    public synchronized Result merge(SharedGroup group, String key, List<Contribution> contributions,
            int availableBefore, long tick) {
        Objects.requireNonNull(group, "group");
        if (group.kind() != SharedKind.INPUT_ITEM && group.kind() != SharedKind.INPUT_FLUID) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-006", "not a mergeable shared input group");
        }
        Objects.requireNonNull(key, "key");
        if (key.isBlank()) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-006", "blank merge key");
        }
        if (group.kind() == SharedKind.INPUT_FLUID && !key.equals(group.fluidKeyOrNull())) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-006", "fluid key differs from group liquid");
        }
        if (availableBefore < 0 || tick < 0) {
            throw new IllegalArgumentException("availableBefore and tick must be >= 0");
        }
        Objects.requireNonNull(contributions, "contributions");
        if (contributions.isEmpty()) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-006", "empty input merge");
        }
        List<Contribution> sorted = new ArrayList<>();
        for (Contribution contribution : contributions) {
            sorted.add(Objects.requireNonNull(contribution, "contribution"));
        }
        sorted.sort(Comparator.comparing(Contribution::orderId).thenComparingInt(Contribution::stageIndex));
        String lastOrder = null;
        int lastStage = -1;
        long sum = 0;
        for (Contribution c : sorted) {
            if (c.orderId().equals(lastOrder) && c.stageIndex() == lastStage) {
                throw new SharedGroupRegistry.Rejection("RTS-EXEC-006", "duplicate order/stage contribution");
            }
            lastOrder = c.orderId();
            lastStage = c.stageIndex();
            sum += c.amount();
        }
        if (sum > Integer.MAX_VALUE || sum > availableBefore) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-006", "insufficient explicit available stock or total overflow");
        }
        List<Contribution> attribution = List.copyOf(sorted);
        String mergeId = mergeId(group.groupId(), group.kind(), key, attribution);
        Feed existing = feeds.get(mergeId);
        if (existing != null) {
            if (!existing.groupId().equals(group.groupId()) || existing.kind() != group.kind()
                    || !existing.key().equals(key) || existing.total() != (int) sum
                    || !existing.contributions().equals(attribution)) {
                throw new SharedGroupRegistry.Rejection("RTS-EXEC-006", "merge identity collision");
            }
            return new Result(existing, 0, availableBefore, false);
        }
        Feed feed = new Feed(mergeId, group.groupId(), group.kind(), key, (int) sum, attribution, 1, tick);
        feeds.put(mergeId, feed);
        return new Result(feed, (int) sum, availableBefore - (int) sum, true);
    }

    public synchronized Optional<Feed> find(String mergeId) {
        return Optional.ofNullable(mergeId == null ? null : feeds.get(mergeId));
    }

    /** Feeds sorted by deterministic mergeId. */
    public synchronized List<Feed> feeds() {
        return List.copyOf(feeds.values());
    }

    /** Total attributed to an order/stage across all committed feeds (each feed counted once). */
    public synchronized int attributedTo(String orderId, int stageIndex) {
        int total = 0;
        for (Feed feed : feeds.values()) {
            for (Contribution contribution : feed.contributions()) {
                if (contribution.orderId().equals(orderId) && contribution.stageIndex() == stageIndex) {
                    total = Math.addExact(total, contribution.amount());
                }
            }
        }
        return total;
    }

    private static String mergeId(String groupId, SharedKind kind, String key, List<Contribution> contributions) {
        StringBuilder text = new StringBuilder("rts-p068-input-merge-v1\n");
        field(text, "group", groupId);
        field(text, "kind", kind.name());
        field(text, "key", key);
        for (Contribution c : contributions) {
            field(text, "order", c.orderId());
            field(text, "stage", Integer.toString(c.stageIndex()));
            field(text, "amount", Integer.toString(c.amount()));
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            return "merge-" + HexFormat.of().formatHex(digest).substring(0, 24);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void field(StringBuilder data, String name, String value) {
        data.append(name).append('=').append(value.length()).append(':').append(value).append('\n');
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
