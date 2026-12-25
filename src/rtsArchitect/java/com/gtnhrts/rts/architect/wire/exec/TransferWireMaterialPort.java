package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.ReceiptState;
import com.gtnhrts.rts.api.storage.TransferReceipt;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Receipt-validating adapter over an injected host material gateway. rtsArchitect cannot see
 * rtsAutomation P042/P041 types, so no direct executor call is fabricated here.
 */
public final class TransferWireMaterialPort implements WireMaterialPort {
    /** Host supplies actual P042/P041-backed moves and receipts; absent means fail closed. */
    public interface MaterialGateway {
        List<TransferReceipt> prepare(String operationId, WireExecRequest request, Map<ItemKey, Integer> required);
        Optional<TransferReceipt> ensureHand(String operationId, WireExecRequest request, ItemKey item);
        List<TransferReceipt> returnLeftover(String operationId, WireExecRequest request,
                Map<ItemKey, Integer> leftover);
    }
    private final MaterialGateway gateway;
    public TransferWireMaterialPort(MaterialGateway gateway) { this.gateway = Objects.requireNonNull(gateway, "gateway"); }

    @Override
    public PrepareResult prepare(WireExecRequest request, Map<ItemKey, Integer> required) {
        LinkedHashMap<ItemKey, Integer> need = copy(required);
        List<TransferReceipt> receipts;
        try {
            receipts = gateway.prepare("wire-prepare:" + request.spec().wiringId(), request, need);
        } catch (RuntimeException unavailable) {
            receipts = List.of();
        }
        receipts = receipts == null ? List.of() : List.copyOf(receipts);
        LinkedHashMap<ItemKey, Integer> withdrawn = new LinkedHashMap<>();
        int shortage = need.values().stream().mapToInt(Integer::intValue).sum();
        boolean allConfirmed = true;
        for (Map.Entry<ItemKey, Integer> entry : need.entrySet()) {
            int confirmed = 0;
            for (TransferReceipt receipt : receipts) {
                if (receipt == null || !entry.getKey().equals(receipt.key())
                        || receipt.state() != ReceiptState.CONFIRMED) continue;
                confirmed += (int) Math.min(Integer.MAX_VALUE, receipt.confirmedAmount());
            }
            confirmed = Math.min(confirmed, entry.getValue());
            if (confirmed > 0) withdrawn.put(entry.getKey(), confirmed);
            shortage -= confirmed;
            if (confirmed != entry.getValue()) allConfirmed = false;
        }
        return new PrepareResult(shortage == 0 && allConfirmed, Math.max(0, shortage), receipts, withdrawn);
    }

    @Override
    public HandResult ensureHand(WireExecRequest request, ItemKey piece) {
        Objects.requireNonNull(piece, "piece");
        Optional<TransferReceipt> receipt;
        try {
            receipt = gateway.ensureHand("wire-hand:" + request.spec().wiringId(), request, piece);
        } catch (RuntimeException unavailable) {
            receipt = Optional.empty();
        }
        if (receipt == null || receipt.isEmpty()) return HandResult.unsupported();
        TransferReceipt value = receipt.get();
        if (value == null || !piece.equals(value.key()) || value.state() != ReceiptState.CONFIRMED
                || value.confirmedAmount() < 1L) return HandResult.unsupported();
        return new HandResult(true, value, "");
    }

    @Override
    public LeftoverResult returnLeftover(WireExecRequest request, Map<ItemKey, Integer> leftover) {
        LinkedHashMap<ItemKey, Integer> remaining = copy(leftover);
        if (remaining.isEmpty()) return new LeftoverResult(true, 0, List.of());
        List<TransferReceipt> receipts;
        try {
            receipts = gateway.returnLeftover("wire-return:" + request.spec().wiringId(), request, remaining);
        } catch (RuntimeException unavailable) {
            receipts = List.of();
        }
        receipts = receipts == null ? List.of() : List.copyOf(receipts);
        int returned = 0;
        for (TransferReceipt receipt : receipts) {
            if (receipt != null && receipt.state() == ReceiptState.CONFIRMED && remaining.containsKey(receipt.key())) {
                returned += (int) Math.min(Integer.MAX_VALUE, receipt.confirmedAmount());
            }
        }
        int expected = remaining.values().stream().mapToInt(Integer::intValue).sum();
        return new LeftoverResult(returned == expected, returned, receipts);
    }

    private static LinkedHashMap<ItemKey, Integer> copy(Map<ItemKey, Integer> source) {
        LinkedHashMap<ItemKey, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> entry : Objects.requireNonNull(source, "amounts").entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) {
                throw new IllegalArgumentException("material amount");
            }
            copy.put(entry.getKey(), entry.getValue());
        }
        return copy;
    }
}
