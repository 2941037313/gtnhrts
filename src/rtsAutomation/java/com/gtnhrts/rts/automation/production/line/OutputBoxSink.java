package com.gtnhrts.rts.automation.production.line;

import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.IoRole;
import com.gtnhrts.rts.api.plan.LineBinding;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.autocore.production.line.ExternalIoDelta;
import com.gtnhrts.rts.autocore.production.line.OutputBoxGate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Deposit-into-output-box adapter. Reads the destination fresh, admits only free capacity via
 * OutputBoxGate, calls the readback-confirming deposit port for accepted keys and never overwrites
 * old goods or retries. No receipt is fabricated; only CONFIRMED/PARTIAL observed deposits count.
 */
public final class OutputBoxSink {
    @FunctionalInterface
    public interface DepositPort {
        Receipt deposit(LineBinding line, ExternalIoBinding binding, String key, int amount, long tick);
    }

    public record Outcome(OutputBoxGate.Admission admission, List<Receipt> receipts,
            Map<String, Integer> deposited, boolean complete, String blockerCode) {
        public Outcome {
            Objects.requireNonNull(admission, "admission");
            receipts = List.copyOf(Objects.requireNonNull(receipts, "receipts"));
            deposited = copy(deposited, "deposited");
            Objects.requireNonNull(blockerCode, "blockerCode");
            if (complete && !blockerCode.isEmpty()) throw new IllegalArgumentException("complete carries no blocker");
        }
    }

    private final LineOutputReader reader;
    private final DepositPort port;

    public OutputBoxSink(LineOutputReader reader, DepositPort port) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.port = Objects.requireNonNull(port, "port");
    }

    public Outcome store(LineBinding line, ExternalIoBinding binding, Map<String, Integer> requested, long tick) {
        Objects.requireNonNull(line, "line");
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(requested, "requested");
        if (tick < 0) throw new IllegalArgumentException("tick must be >= 0");
        TreeMap<String, Integer> request = new TreeMap<>(copy(requested, "requested"));
        if (!line.lineId().equals(binding.lineId()) || binding.role() != IoRole.OUTPUT || !line.enabled()) {
            return new Outcome(new OutputBoxGate.Admission(false, Map.of(), Map.of(), "RTS-EXEC-014", false),
                    List.of(), Map.of(), false, "RTS-EXEC-014");
        }
        LineOutputReader.Observation box = reader.read(line, binding);
        if (!box.confirmed()) {
            return new Outcome(new OutputBoxGate.Admission(false, Map.of(), request, ExternalIoDelta.UNSTABLE, true),
                    List.of(), Map.of(), false, ExternalIoDelta.UNSTABLE);
        }
        OutputBoxGate gate = new OutputBoxGate(true, box.revision(), box.counts(), box.remainingCapacity());
        OutputBoxGate.Admission admission = gate.admit(request);
        List<Receipt> receipts = new ArrayList<>();
        LinkedHashMap<String, Integer> deposited = new LinkedHashMap<>();
        boolean confirmedAll = true;
        String receiptBlocker = "";
        for (Map.Entry<String, Integer> accepted : admission.accepted().entrySet()) {
            int planned = accepted.getValue();
            Receipt receipt;
            try {
                receipt = port.deposit(line, binding, accepted.getKey(), planned, tick);
            } catch (RuntimeException unavailable) {
                receipt = null;
            }
            if (receipt == null || (receipt.kind() != ReceiptKind.DEPOSIT && receipt.kind() != ReceiptKind.COLLECT)
                    || !accepted.getKey().equals(receipt.key()) || receipt.observed() > planned) {
                receipts.add(new Receipt(line.lineId() + ":DEPOSIT:" + accepted.getKey() + ":" + tick,
                        ReceiptKind.DEPOSIT, accepted.getKey(), planned, 0, ReceiptStatus.UNCONFIRMED,
                        "sink:" + binding.bindingId(), tick, "reason=invalid_deposit_receipt"));
                confirmedAll = false;
                if (receiptBlocker.isEmpty()) receiptBlocker = ExternalIoDelta.UNSTABLE;
                break;
            }
            receipts.add(receipt);
            if (receipt.status() == ReceiptStatus.CONFIRMED || receipt.status() == ReceiptStatus.PARTIAL) {
                if (receipt.observed() > 0) deposited.merge(accepted.getKey(), receipt.observed(), Integer::sum);
                if (receipt.status() != ReceiptStatus.CONFIRMED || receipt.observed() != planned) {
                    confirmedAll = false;
                    if (receiptBlocker.isEmpty()) receiptBlocker = ExternalIoDelta.UNSTABLE;
                }
            } else {
                confirmedAll = false;
                if (receiptBlocker.isEmpty()) {
                    receiptBlocker = receipt.status() == ReceiptStatus.STALE
                            ? ExternalIoDelta.UNSTABLE : ExternalIoDelta.UNSTABLE;
                }
                if (receipt.status() == ReceiptStatus.UNCONFIRMED || receipt.status() == ReceiptStatus.STALE) break;
            }
        }
        String blocker = !admission.blockerCode().isEmpty() ? admission.blockerCode()
                : !confirmedAll ? (receiptBlocker.isEmpty() ? ExternalIoDelta.UNSTABLE : receiptBlocker)
                : deposited.values().stream().mapToInt(Integer::intValue).sum()
                        < admission.accepted().values().stream().mapToInt(Integer::intValue).sum()
                        ? ExternalIoDelta.UNSTABLE : "";
        return new Outcome(admission, receipts, deposited, blocker.isEmpty(), blocker);
    }

    private static Map<String, Integer> copy(Map<String, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        TreeMap<String, Integer> sorted = new TreeMap<>();
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), name + " key");
            Integer value = Objects.requireNonNull(entry.getValue(), name + " value");
            if (key.isBlank() || value < 0) throw new IllegalArgumentException(name + " key/amount");
            sorted.put(key, value);
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }
}
