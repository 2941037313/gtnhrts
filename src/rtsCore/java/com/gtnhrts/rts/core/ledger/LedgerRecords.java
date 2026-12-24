package com.gtnhrts.rts.core.ledger;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.ledger.ClaimState;
import com.gtnhrts.rts.api.ledger.Reservation;
import com.gtnhrts.rts.api.ledger.ReservationId;
import com.gtnhrts.rts.api.ledger.ReservationKind;
import com.gtnhrts.rts.api.ledger.ReservationState;
import com.gtnhrts.rts.api.ledger.SupplyClaim;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Gson 2.2.4 compatible codec and strict validator for ledger intent lines. */
public final class LedgerRecords {

    public static final String RESERVE = "RESERVE";
    public static final String MARK_LOADED = "MARK_LOADED";
    public static final String CONFIRM = "CONFIRM";
    public static final String RELEASE = "RELEASE";
    public static final String MARK_LOST = "MARK_LOST";
    public static final String EXPIRE = "EXPIRE";
    public static final String INFLIGHT_NOTE = "INFLIGHT_NOTE";
    public static final String INFLIGHT_CLEAR = "INFLIGHT_CLEAR";
    public static final String CLAIM_CREATE = "CLAIM_CREATE";
    public static final String CLAIM_DELIVER = "CLAIM_DELIVER";
    public static final String CLAIM_CONSUME = "CLAIM_CONSUME";
    public static final String CLAIM_RELEASE = "CLAIM_RELEASE";
    public static final String CLAIM_LOSE = "CLAIM_LOSE";
    public static final String BATCH = "BATCH";

    private static final Set<String> RESERVATION_OPS = Set.of(
            RESERVE, MARK_LOADED, CONFIRM, RELEASE, MARK_LOST, EXPIRE);
    private static final Set<String> CLAIM_OPS = Set.of(
            CLAIM_CREATE, CLAIM_DELIVER, CLAIM_CONSUME, CLAIM_RELEASE, CLAIM_LOSE);

    private LedgerRecords() {
    }

    public record Parsed(
            String op,
            long atTick,
            Reservation reservation,
            SupplyClaim claim,
            InstructionId instructionId,
            ResourceKey key,
            Long amount,
            boolean wholeUnitOnly,
            List<Parsed> batch) {
    }

    /** Encodes several state changes as one atomic journal append. */
    public static String encodeBatch(long atTick, List<String> encodedRecords) {
        if (encodedRecords == null) {
            throw new IllegalArgumentException("records must not be null");
        }
        if (encodedRecords.isEmpty()) {
            throw new IllegalArgumentException("empty batch");
        }
        if (encodedRecords.size() == 1) {
            return encodedRecords.get(0);
        }
        JsonObject root = base(BATCH, atTick);
        com.google.gson.JsonArray records = new com.google.gson.JsonArray();
        for (String line : encodedRecords) {
            if (line == null) {
                throw new IllegalArgumentException("null record");
            }
            records.add(new JsonParser().parse(line));
        }
        root.add("records", records);
        return root.toString();
    }

    /** Expands one line into its validated ledger records; non-ledger lines yield an empty list. */
    public static List<Parsed> parseAll(String line) {
        Parsed parsed = parse(line);
        if (parsed == null) {
            return List.of();
        }
        return BATCH.equals(parsed.op()) ? parsed.batch() : List.of(parsed);
    }

    public static String encodeReservation(
            String op, Reservation reservation, boolean wholeUnitOnly) {
        if (!RESERVATION_OPS.contains(op) || reservation == null) {
            throw new IllegalArgumentException("invalid reservation record");
        }
        JsonObject root = base(op, reservation.updatedAtTick());
        root.add("reservation", reservationJson(reservation, wholeUnitOnly));
        return root.toString();
    }

    public static String encodeClaim(String op, SupplyClaim claim) {
        if (!CLAIM_OPS.contains(op) || claim == null) {
            throw new IllegalArgumentException("invalid claim record");
        }
        JsonObject root = base(op, claim.updatedAtTick());
        root.add("claim", claimJson(claim));
        return root.toString();
    }

    public static String encodeInFlightNote(
            InstructionId instructionId, ResourceKey key, long amount, long tick) {
        JsonObject root = base(INFLIGHT_NOTE, tick);
        root.addProperty("instructionId", instructionId.canonical());
        root.add("key", keyJson(key));
        root.addProperty("amount", amount);
        return root.toString();
    }

    public static String encodeInFlightClear(InstructionId instructionId, long tick) {
        JsonObject root = base(INFLIGHT_CLEAR, tick);
        root.addProperty("instructionId", instructionId.canonical());
        return root.toString();
    }

    /** Returns null for a valid JSON line belonging to another record family. */
    public static Parsed parse(String line) {
        if (line == null) {
            throw new IllegalArgumentException("line is null");
        }
        final JsonElement rootElement;
        try {
            rootElement = new JsonParser().parse(line);
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("malformed JSON", failure);
        }
        if (rootElement == null || !rootElement.isJsonObject()) {
            throw new IllegalArgumentException("record is not a JSON object");
        }
        JsonObject root = rootElement.getAsJsonObject();
        JsonElement record = root.get("record");
        if (record == null || !record.isJsonPrimitive()) {
            throw new IllegalArgumentException("missing record field");
        }
        if (!"ledger".equals(string(record, "record"))) {
            return null;
        }
        String op = string(required(root, "op"), "op");
        long atTick = nonNegativeLong(required(root, "atTick"), "atTick");
        JsonElement versionElement = required(root, "v");
        if (!versionElement.isJsonPrimitive()
                || !versionElement.getAsJsonPrimitive().isNumber()
                || !"1".equals(versionElement.getAsString())) {
            throw new IllegalArgumentException("unsupported ledger record version");
        }
        if (RESERVATION_OPS.contains(op)) {
            exactKeys(root, "record", "v", "op", "atTick", "reservation");
            DecodedReservation decoded = parseReservation(required(root, "reservation"));
            if (decoded.reservation().updatedAtTick() != atTick) {
                throw new IllegalArgumentException("reservation atTick mismatch");
            }
            return new Parsed(op, atTick, decoded.reservation(), null, null, null, null,
                    decoded.wholeUnitOnly(), List.of());
        }
        if (CLAIM_OPS.contains(op)) {
            exactKeys(root, "record", "v", "op", "atTick", "claim");
            SupplyClaim claim = parseClaim(required(root, "claim"));
            if (claim.updatedAtTick() != atTick) {
                throw new IllegalArgumentException("claim atTick mismatch");
            }
            return new Parsed(op, atTick, null, claim, null, null, null, false, List.of());
        }
        if (INFLIGHT_NOTE.equals(op)) {
            exactKeys(root, "record", "v", "op", "atTick", "instructionId", "key", "amount");
            InstructionId instructionId = InstructionId.parse(
                    string(required(root, "instructionId"), "instructionId"));
            ResourceKey key = parseKey(required(root, "key"));
            long amount = positiveLong(required(root, "amount"), "amount");
            return new Parsed(op, atTick, null, null, instructionId, key, amount, false, List.of());
        }
        if (INFLIGHT_CLEAR.equals(op)) {
            exactKeys(root, "record", "v", "op", "atTick", "instructionId");
            InstructionId instructionId = InstructionId.parse(
                    string(required(root, "instructionId"), "instructionId"));
            return new Parsed(op, atTick, null, null, instructionId, null, null, false, List.of());
        }
        if (BATCH.equals(op)) {
            exactKeys(root, "record", "v", "op", "atTick", "records");
            JsonElement recordsElement = required(root, "records");
            if (!recordsElement.isJsonArray()) {
                throw new IllegalArgumentException("records must be an array");
            }
            com.google.gson.JsonArray array = recordsElement.getAsJsonArray();
            if (array.size() < 2) {
                throw new IllegalArgumentException("batch must contain at least two records");
            }
            List<Parsed> records = new ArrayList<>();
            for (JsonElement item : array) {
                if (item == null || !item.isJsonObject()) {
                    throw new IllegalArgumentException("batch item must be an object");
                }
                Parsed nested = parse(item.toString());
                if (nested == null || BATCH.equals(nested.op())) {
                    throw new IllegalArgumentException("invalid nested batch item");
                }
                records.add(nested);
            }
            return new Parsed(BATCH, atTick, null, null, null, null, null, false,
                    List.copyOf(records));
        }
        throw new IllegalArgumentException("unknown ledger op: " + op);
    }

    private static JsonObject base(String op, long atTick) {
        if (atTick < 0L) {
            throw new IllegalArgumentException("atTick must be >= 0");
        }
        JsonObject root = new JsonObject();
        root.addProperty("record", "ledger");
        root.addProperty("v", 1);
        root.addProperty("op", op);
        root.addProperty("atTick", atTick);
        return root;
    }

    private static JsonObject reservationJson(Reservation r, boolean wholeUnitOnly) {
        JsonObject o = new JsonObject();
        o.addProperty("id", r.id().canonical());
        o.addProperty("taskId", r.taskId().canonical());
        o.addProperty("kind", r.kind().name());
        o.add("key", keyJson(r.key()));
        o.addProperty("reservedAmount", r.reservedAmount());
        o.addProperty("loadedAmount", r.loadedAmount());
        o.addProperty("confirmedAmount", r.confirmedAmount());
        o.addProperty("releasedAmount", r.releasedAmount());
        o.addProperty("lostAmount", r.lostAmount());
        o.addProperty("state", r.state().name());
        if (r.sourceSlot() == null) {
            o.add("sourceSlot", com.google.gson.JsonNull.INSTANCE);
        } else {
            JsonObject slot = new JsonObject();
            slot.addProperty("storageId", r.sourceSlot().storageId().value());
            slot.addProperty("index", r.sourceSlot().index());
            o.add("sourceSlot", slot);
        }
        o.addProperty("updatedAtTick", r.updatedAtTick());
        o.addProperty("expiresAtTick", r.expiresAtTick());
        o.addProperty("wholeUnitOnly", wholeUnitOnly);
        return o;
    }

    private static JsonObject claimJson(SupplyClaim c) {
        JsonObject o = new JsonObject();
        o.addProperty("claimId", c.claimId().canonical());
        o.addProperty("parentTaskId", c.parentTaskId().canonical());
        o.addProperty("childTaskId", c.childTaskId().canonical());
        o.add("key", keyJson(c.key()));
        o.addProperty("amount", c.amount());
        o.addProperty("deliveredAmount", c.deliveredAmount());
        o.addProperty("consumedAmount", c.consumedAmount());
        o.addProperty("state", c.state().name());
        if (c.deliveryStorage() == null) {
            o.add("deliveryStorage", com.google.gson.JsonNull.INSTANCE);
        } else {
            o.addProperty("deliveryStorage", c.deliveryStorage().value());
        }
        o.addProperty("updatedAtTick", c.updatedAtTick());
        return o;
    }

    private static JsonObject keyJson(ResourceKey key) {
        JsonObject o = new JsonObject();
        if (key instanceof ItemKey item) {
            o.addProperty("type", "item");
            o.addProperty("itemId", item.itemId());
            o.addProperty("meta", item.meta());
            o.addProperty("normalizedNbt", item.normalizedNbt());
        } else if (key instanceof FluidKey fluid) {
            o.addProperty("type", "fluid");
            o.addProperty("fluidName", fluid.fluidName());
            o.addProperty("normalizedNbt", fluid.normalizedNbt());
        } else {
            throw new IllegalArgumentException("unsupported resource key");
        }
        return o;
    }

    private record DecodedReservation(Reservation reservation, boolean wholeUnitOnly) {
    }

    private static DecodedReservation parseReservation(JsonElement element) {
        JsonObject o = object(element, "reservation");
        exactKeys(o, "id", "taskId", "kind", "key", "reservedAmount", "loadedAmount",
                "confirmedAmount", "releasedAmount", "lostAmount", "state", "sourceSlot",
                "updatedAtTick", "expiresAtTick", "wholeUnitOnly");
        ReservationId id = ReservationId.parse(string(required(o, "id"), "id"));
        TaskId taskId = TaskId.parse(string(required(o, "taskId"), "taskId"));
        ReservationKind kind = ReservationKind.valueOf(string(required(o, "kind"), "kind"));
        ResourceKey key = parseKey(required(o, "key"));
        long reserved = nonNegativeLong(required(o, "reservedAmount"), "reservedAmount");
        long loaded = nonNegativeLong(required(o, "loadedAmount"), "loadedAmount");
        long confirmed = nonNegativeLong(required(o, "confirmedAmount"), "confirmedAmount");
        long released = nonNegativeLong(required(o, "releasedAmount"), "releasedAmount");
        long lost = nonNegativeLong(required(o, "lostAmount"), "lostAmount");
        ReservationState state = ReservationState.valueOf(string(required(o, "state"), "state"));
        SlotRef sourceSlot = parseNullableSlot(required(o, "sourceSlot"));
        long updated = nonNegativeLong(required(o, "updatedAtTick"), "updatedAtTick");
        long expires = nonNegativeLong(required(o, "expiresAtTick"), "expiresAtTick");
        JsonElement whole = required(o, "wholeUnitOnly");
        if (!whole.isJsonPrimitive() || !whole.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("wholeUnitOnly must be boolean");
        }
        try {
            Reservation reservation = new Reservation(id, taskId, kind, key, reserved, loaded,
                    confirmed, released, lost, state, sourceSlot, updated, expires);
            return new DecodedReservation(reservation, whole.getAsBoolean());
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("invalid reservation snapshot", failure);
        }
    }

    private static SupplyClaim parseClaim(JsonElement element) {
        JsonObject o = object(element, "claim");
        exactKeys(o, "claimId", "parentTaskId", "childTaskId", "key", "amount",
                "deliveredAmount", "consumedAmount", "state", "deliveryStorage", "updatedAtTick");
        ReservationId claimId = ReservationId.parse(string(required(o, "claimId"), "claimId"));
        TaskId parent = TaskId.parse(string(required(o, "parentTaskId"), "parentTaskId"));
        TaskId child = TaskId.parse(string(required(o, "childTaskId"), "childTaskId"));
        ResourceKey key = parseKey(required(o, "key"));
        long amount = positiveLong(required(o, "amount"), "amount");
        long delivered = nonNegativeLong(required(o, "deliveredAmount"), "deliveredAmount");
        long consumed = nonNegativeLong(required(o, "consumedAmount"), "consumedAmount");
        ClaimState state = ClaimState.valueOf(string(required(o, "state"), "state"));
        JsonElement storageElement = required(o, "deliveryStorage");
        StorageId storage = storageElement.isJsonNull() ? null
                : new StorageId(string(storageElement, "deliveryStorage"));
        long updated = nonNegativeLong(required(o, "updatedAtTick"), "updatedAtTick");
        try {
            return new SupplyClaim(claimId, parent, child, key, amount, delivered, consumed,
                    state, storage, updated);
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("invalid claim snapshot", failure);
        }
    }

    private static ResourceKey parseKey(JsonElement element) {
        JsonObject o = object(element, "key");
        String type = string(required(o, "type"), "key.type");
        if ("item".equals(type)) {
            exactKeys(o, "type", "itemId", "meta", "normalizedNbt");
            String itemId = string(required(o, "itemId"), "itemId");
            long metaLong = longValue(required(o, "meta"), "meta");
            if (metaLong < Integer.MIN_VALUE || metaLong > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("meta out of range");
            }
            String nbt = string(required(o, "normalizedNbt"), "normalizedNbt");
            try {
                return ItemKey.of(itemId, (int) metaLong, nbt);
            } catch (RuntimeException failure) {
                throw new IllegalArgumentException("invalid item key", failure);
            }
        }
        if ("fluid".equals(type)) {
            exactKeys(o, "type", "fluidName", "normalizedNbt");
            String fluidName = string(required(o, "fluidName"), "fluidName");
            String nbt = string(required(o, "normalizedNbt"), "normalizedNbt");
            try {
                return FluidKey.of(fluidName, nbt);
            } catch (RuntimeException failure) {
                throw new IllegalArgumentException("invalid fluid key", failure);
            }
        }
        throw new IllegalArgumentException("unknown key type");
    }

    private static SlotRef parseNullableSlot(JsonElement element) {
        if (element.isJsonNull()) {
            return null;
        }
        JsonObject o = object(element, "sourceSlot");
        exactKeys(o, "storageId", "index");
        StorageId storage = new StorageId(string(required(o, "storageId"), "storageId"));
        long indexLong = longValue(required(o, "index"), "index");
        if (indexLong < Integer.MIN_VALUE || indexLong > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("slot index out of range");
        }
        try {
            return new SlotRef(storage, (int) indexLong);
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("invalid source slot", failure);
        }
    }

    private static JsonObject object(JsonElement element, String name) {
        if (element == null || !element.isJsonObject()) {
            throw new IllegalArgumentException(name + " must be an object");
        }
        return element.getAsJsonObject();
    }

    private static JsonElement required(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null) {
            throw new IllegalArgumentException("missing field " + key);
        }
        return value;
    }

    private static String string(JsonElement element, String name) {
        if (element == null || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(name + " must be a string");
        }
        return element.getAsString();
    }

    private static long longValue(JsonElement element, String name) {
        if (element == null || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(name + " must be an integer");
        }
        String text = element.getAsString();
        if (!text.matches("-?(0|[1-9][0-9]*)")) {
            throw new IllegalArgumentException(name + " must be an integer");
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(name + " out of range", failure);
        }
    }

    private static long nonNegativeLong(JsonElement element, String name) {
        long value = longValue(element, name);
        if (value < 0L) {
            throw new IllegalArgumentException(name + " must be >= 0");
        }
        return value;
    }

    private static long positiveLong(JsonElement element, String name) {
        long value = longValue(element, name);
        if (value <= 0L) {
            throw new IllegalArgumentException(name + " must be > 0");
        }
        return value;
    }

    private static void exactKeys(JsonObject object, String... expected) {
        Set<String> keys = new LinkedHashSet<>();
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            keys.add(entry.getKey());
        }
        Set<String> wanted = new LinkedHashSet<>(Arrays.asList(expected));
        if (!keys.equals(wanted)) {
            throw new IllegalArgumentException("unexpected or missing fields: " + keys);
        }
    }
}
