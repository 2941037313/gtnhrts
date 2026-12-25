package com.gtnhrts.rts.addons.seed;

import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable atomic prediction batch. Every record is PREDICTED, carries exactly this batch's
 * model provenance and contains no seed. Digest covers provenance + stable record content;
 * batchId is derived deterministically from that digest.
 */
public record SeedPredictionBatch(
        String batchId,
        Provenance provenance,
        List<Deposit> records,
        String digest) {

    public SeedPredictionBatch {
        requireText(batchId, "batchId", 128);
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(records, "records");
        List<Deposit> sorted = new ArrayList<>(records.size());
        Set<String> ids = new java.util.HashSet<>();
        for (Deposit deposit : records) {
            Objects.requireNonNull(deposit, "record");
            if (deposit.grade() != EvidenceGrade.PREDICTED) {
                throw new IllegalArgumentException("prediction batch accepts only PREDICTED deposits");
            }
            if (!provenance.modelId().equals(deposit.modelId())
                    || !provenance.modelVersion().equals(deposit.modelVersion())
                    || !provenance.modelDigest().equals(deposit.modelDigest())) {
                throw new IllegalArgumentException("record provenance differs from batch provenance");
            }
            if (!ids.add(deposit.id())) {
                throw new IllegalArgumentException("duplicate prediction id in batch");
            }
            sorted.add(deposit);
        }
        sorted.sort(RECORD_ORDER);
        records = List.copyOf(sorted);
        requireText(digest, "digest", 128);
        String expected = computeDigest(provenance, records);
        if (!expected.equals(digest)) {
            throw new IllegalArgumentException("batch digest does not match content");
        }
        String expectedId = deriveBatchId(digest);
        if (!expectedId.equals(batchId)) {
            throw new IllegalArgumentException("batchId does not match digest");
        }
    }

    /** Provenance shared by every record; never contains a seed or simulation coordinate. */
    public record Provenance(
            String modelId,
            String modelVersion,
            String modelDigest,
            String gameVersion,
            String gtnhVersion,
            String randomAlgorithm,
            String oreTableVersion,
            String oilFieldTableVersion) {

        public Provenance {
            requireText(modelId, "modelId", 64);
            requireText(modelVersion, "modelVersion", 64);
            requireText(modelDigest, "modelDigest", 256);
            requireText(gameVersion, "gameVersion", 64);
            requireText(gtnhVersion, "gtnhVersion", 64);
            requireText(randomAlgorithm, "randomAlgorithm", 64);
            requireText(oreTableVersion, "oreTableVersion", 64);
            requireText(oilFieldTableVersion, "oilFieldTableVersion", 64);
        }
    }

    private static final Comparator<Deposit> RECORD_ORDER = Comparator
            .comparingInt((Deposit deposit) -> deposit.kind().ordinal())
            .thenComparing(Deposit::primaryKey)
            .thenComparingInt(deposit -> deposit.bounds().minX())
            .thenComparingInt(deposit -> deposit.bounds().minY())
            .thenComparingInt(deposit -> deposit.bounds().minZ())
            .thenComparingInt(deposit -> deposit.bounds().maxX())
            .thenComparingInt(deposit -> deposit.bounds().maxY())
            .thenComparingInt(deposit -> deposit.bounds().maxZ())
            .thenComparing(Deposit::id);

    /** Canonical SHA-256 digest of provenance and all public record fields. */
    public static String computeDigest(Provenance provenance, List<Deposit> records) {
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(records, "records");
        List<Deposit> sorted = new ArrayList<>(records);
        sorted.sort(RECORD_ORDER);
        StringBuilder canonical = new StringBuilder("seed-prediction-batch-v1\n");
        field(canonical, provenance.modelId());
        field(canonical, provenance.modelVersion());
        field(canonical, provenance.modelDigest());
        field(canonical, provenance.gameVersion());
        field(canonical, provenance.gtnhVersion());
        field(canonical, provenance.randomAlgorithm());
        field(canonical, provenance.oreTableVersion());
        field(canonical, provenance.oilFieldTableVersion());
        for (Deposit deposit : sorted) {
            field(canonical, deposit.id());
            field(canonical, deposit.kind().name());
            field(canonical, Integer.toString(deposit.dimension()));
            field(canonical, deposit.oreKey());
            field(canonical, deposit.fluidKey());
            field(canonical, deposit.grade().name());
            field(canonical, Integer.toString(deposit.samples()));
            field(canonical, Long.toString(deposit.firstSeenTick()));
            field(canonical, Long.toString(deposit.lastSeenTick()));
            field(canonical, deposit.source());
            field(canonical, number(deposit.pressureKpa()));
            field(canonical, number(deposit.yieldMbPerTick()));
            field(canonical, deposit.modelId());
            field(canonical, deposit.modelVersion());
            field(canonical, deposit.modelDigest());
            field(canonical, deposit.depletionReason());
            field(canonical, Integer.toString(deposit.bounds().minX()));
            field(canonical, Integer.toString(deposit.bounds().minY()));
            field(canonical, Integer.toString(deposit.bounds().minZ()));
            field(canonical, Integer.toString(deposit.bounds().maxX()));
            field(canonical, Integer.toString(deposit.bounds().maxY()));
            field(canonical, Integer.toString(deposit.bounds().maxZ()));
        }
        return sha256(canonical.toString());
    }

    public static String deriveBatchId(String digest) {
        requireText(digest, "digest", 128);
        return "pred-" + digest.substring(0, Math.min(24, digest.length()));
    }

    /** Builds digest/id and returns the immutable validated batch. */
    public static SeedPredictionBatch create(Provenance provenance, List<Deposit> records) {
        List<Deposit> copy = List.copyOf(Objects.requireNonNull(records, "records"));
        String digest = computeDigest(provenance, copy);
        return new SeedPredictionBatch(deriveBatchId(digest), provenance, copy, digest);
    }

    public boolean isEmpty() {
        return records.isEmpty();
    }

    private static String number(Double value) {
        if (value == null) {
            return null;
        }
        return Double.toString(value == 0.0d ? 0.0d : value);
    }

    private static void field(StringBuilder out, String value) {
        if (value == null) {
            out.append("-1:");
        } else {
            out.append(value.length()).append(':').append(value);
        }
        out.append('\n');
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private static void requireText(String value, String field, int maxLength) {
        if (value == null || value.trim().isEmpty() || value.length() > maxLength || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(field + " must be non-blank and at most " + maxLength + " chars");
        }
    }
}
