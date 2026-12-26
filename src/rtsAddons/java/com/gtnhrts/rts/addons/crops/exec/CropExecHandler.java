package com.gtnhrts.rts.addons.crops.exec;

import com.gtnhrts.rts.addons.crops.model.CropCatalog;
import com.gtnhrts.rts.addons.crops.model.CropSpecies;
import com.gtnhrts.rts.addons.crops.model.CropSpeciesId;
import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionContext;
import com.gtnhrts.rts.api.core.InstructionHandler;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One bounded handler per crops kind. All world/stock effects go through explicit injected ports.
 * Per-instruction state lives only in InstructionContext; no static cache, retry, thread or clock.
 */
public final class CropExecHandler implements InstructionHandler {
    private static final class State {
        final CropExecArgs args;
        final CropWorldActions world;
        final CropStockActions stock;
        final CropWorldActions.FieldInspection inspection;
        final FieldSiteVerifier.Report site;
        final ItemKey seed;
        final CropStockActions.StockObservation stockBefore;
        final int reserveAmount;
        final String reservationId;
        CropStockActions.Reservation reservation;
        InstructionResult lastResult;
        boolean sent;
        State(CropExecArgs args, CropWorldActions world, CropStockActions stock,
                CropWorldActions.FieldInspection inspection, FieldSiteVerifier.Report site, ItemKey seed,
                CropStockActions.StockObservation stockBefore, int reserveAmount, String reservationId) {
            this.args = args; this.world = world; this.stock = stock; this.inspection = inspection;
            this.site = site; this.seed = seed; this.stockBefore = stockBefore;
            this.reserveAmount = reserveAmount; this.reservationId = reservationId;
        }
    }
    private final String kind;
    public CropExecHandler(String kind) {
        if (!CropExecKinds.isKind(kind)) throw new IllegalArgumentException("invalid crops handler kind");
        this.kind = kind;
    }
    @Override public String kind() { return kind; }

    @Override public InstructionResult begin(InstructionContext c, Instruction i) {
        if (c == null || i == null) return InstructionResult.terminal(i == null ? new InstructionId(
                new java.util.UUID(0, 0)) : i.id(), InstructionStatus.FAILED, CropExecDiagnostics.INVALID_ARGS,
                CropExecDiagnostics.messageKey(CropExecDiagnostics.INVALID_ARGS),
                Map.of(CropExecEvidence.CHECKED, "invalid-input"), 0L);
        if (!kind.equals(i.kind()) || c.state(State.class) != null) {
            return CropExecDiagnostics.failed(i.id(), CropExecDiagnostics.INVALID_ARGS,
                    new CropExecEvidence().set(CropExecEvidence.CHECKED, "kind-or-duplicate"), c.tick());
        }
        CropExecArgs args;
        try {
            args = CropExecArgs.parse(i);
        } catch (RuntimeException invalid) {
            return CropExecDiagnostics.failed(i.id(), CropExecDiagnostics.INVALID_ARGS,
                    new CropExecEvidence().set(CropExecEvidence.CHECKED, "arguments"), c.tick());
        }
        CropExecEvidence base = new CropExecEvidence().set(CropExecEvidence.FIELD_ID, args.fieldId());
        Optional<CropWorldActions> world;
        try { world = c.services().find(CropWorldActions.class); }
        catch (RuntimeException unavailable) { world = Optional.empty(); }
        if (world.isEmpty()) return CropExecDiagnostics.failed(i.id(), CropExecDiagnostics.RECEIPT_UNCONFIRMED,
                base.set(CropExecEvidence.CHECKED, "world-port-unavailable"), c.tick());
        CropWorldActions.FieldInspection inspection;
        try { inspection = world.get().inspect(i.id().canonical(), args, c.tick()); }
        catch (RuntimeException unavailable) { inspection = null; }
        if (inspection == null) return CropExecDiagnostics.failed(i.id(),
                CropExecDiagnostics.RECEIPT_UNCONFIRMED, base.set(CropExecEvidence.CHECKED, "inspection-unavailable"),
                c.tick());
        CropExecSafety.Verdict safety = CropExecSafety.assess(inspection, args);
        if (!safety.ready()) {
            return CropExecDiagnostics.failed(i.id(), safety.code(), base.set(CropExecEvidence.CHECKED, safety.detail()),
                    c.tick());
        }
        FieldSiteVerifier.Report site = FieldSiteVerifier.verify(inspection);
        CropExecArgs parsed = args;
        CropStockActions stock = null;
        CropStockActions.StockObservation stockBefore = null;
        ItemKey seed = null;
        int reserve = 0;
        switch (kind) {
            case CropExecKinds.BUILD_FIELD -> {
                if (site.hasUnknown()) return CropExecDiagnostics.failed(i.id(),
                        CropExecDiagnostics.DANGEROUS_SITE, base.set(CropExecEvidence.CHECKED, "site-unknown"),
                        c.tick());
                if (site.allOk()) return complete(i.id(), base.set(CropExecEvidence.CHECKED, "already-ok")
                        .set(CropExecEvidence.PLACED, 0), c.tick());
            }
            case CropExecKinds.PLANT, CropExecKinds.REPLENISH_PARENT -> {
                CropWorldActions.CellObservation target = inspection.cellAt(args.pos());
                if (target == null) return CropExecDiagnostics.failed(i.id(), CropExecDiagnostics.NOT_PLANNED_TARGET,
                        base.set(CropExecEvidence.CHECKED, "target-not-in-field"), c.tick());
                if (site.hasUnknown()) return CropExecDiagnostics.failed(i.id(),
                        CropExecDiagnostics.DANGEROUS_SITE, base.set(CropExecEvidence.CHECKED, "site-unknown"),
                        c.tick());
                if (!site.allOk()) return CropExecDiagnostics.failed(i.id(),
                        CropExecDiagnostics.SITE_REQUIREMENT, base.set(CropExecEvidence.CHECKED,
                        String.join("+", site.missing())), c.tick());
                if (kind.equals(CropExecKinds.PLANT) && target.plantPresent()) {
                    return CropExecDiagnostics.failed(i.id(), CropExecDiagnostics.NOT_PLANNED_TARGET,
                            base.set(CropExecEvidence.CHECKED, "already-planted"), c.tick());
                }
                int parentsNeeded = kind.equals(CropExecKinds.REPLENISH_PARENT)
                        ? Math.max(0, inspection.plannedParents() - inspection.aliveParents()) : 1;
                if (kind.equals(CropExecKinds.REPLENISH_PARENT) && parentsNeeded == 0) {
                    return complete(i.id(), base.set(CropExecEvidence.CHECKED, "parents-already-sufficient")
                            .set(CropExecEvidence.PLANTED, 0), c.tick());
                }
                Optional<CropStockActions> found;
                try { found = c.services().find(CropStockActions.class); }
                catch (RuntimeException unavailable) { found = Optional.empty(); }
                if (found.isEmpty()) return CropExecDiagnostics.failed(i.id(),
                        CropExecDiagnostics.RECEIPT_UNCONFIRMED, base.set(CropExecEvidence.CHECKED,
                        "stock-port-unavailable"), c.tick());
                stock = found.get();
                seed = resolveSeed(c, args, base, i);
                if (seed == null) {
                    return CropExecDiagnostics.failed(i.id(), CropExecDiagnostics.MATERIAL_UNAVAILABLE,
                            base.set(CropExecEvidence.CHECKED, "seed-token-not-in-crop-catalog")
                                    .set(CropExecEvidence.SEED_KEY, args.seedToken() == null ? "" : args.seedToken())
                                    .set(CropExecEvidence.SPECIES, args.expectedSpecies().canonical()), c.tick());
                }
                base.set(CropExecEvidence.SEED_KEY, seed.canonical())
                        .set(CropExecEvidence.SPECIES, args.expectedSpecies().canonical());
                try { stockBefore = stock.inspect(seed); }
                catch (RuntimeException unavailable) { stockBefore = null; }
                if (stockBefore == null || !stockBefore.known()) {
                    return CropExecDiagnostics.failed(i.id(), CropExecDiagnostics.RECEIPT_UNCONFIRMED,
                            base.set(CropExecEvidence.CHECKED, "stock-observation-unknown"), c.tick());
                }
                if (kind.equals(CropExecKinds.REPLENISH_PARENT)
                        && stockBefore.usable() - parentsNeeded < stockBefore.keepLastSources()) {
                    return CropExecDiagnostics.failed(i.id(), CropExecDiagnostics.LAST_SOURCE_PROTECTED,
                            base.set(CropExecEvidence.CHECKED, "last-parent-seed-protected")
                                    .set(CropExecEvidence.CONFIRMED_AMOUNT, 0)
                                    .set(CropExecEvidence.PLANTED, 0), c.tick());
                }
                if (stockBefore.usable() < parentsNeeded) {
                    return CropExecDiagnostics.failed(i.id(), CropExecDiagnostics.MATERIAL_UNAVAILABLE,
                            base.set(CropExecEvidence.CHECKED, "insufficient-actual-seed-stock")
                                    .set(CropExecEvidence.CONFIRMED_AMOUNT, 0)
                                    .set(CropExecEvidence.PLANTED, 0), c.tick());
                }
                if (stockBefore.usable() < parentsNeeded) reserve = 0;
                reserve = parentsNeeded;
            }
            case CropExecKinds.HARVEST -> {
                CropWorldActions.CellObservation target = inspection.cellAt(args.pos());
                if (target == null || !target.plantPresent() || target.displayCrop()
                        || target.buildingOrDisplay()) {
                    return CropExecDiagnostics.failed(i.id(), CropExecDiagnostics.NOT_PLANNED_TARGET,
                            base.set(CropExecEvidence.CHECKED, "not-a-planned-crop"), c.tick());
                }
                if (target.species() == null || !target.species().equals(args.expectedSpecies())) {
                    return CropExecDiagnostics.failed(i.id(), CropExecDiagnostics.NOT_PLANNED_TARGET,
                            base.set(CropExecEvidence.CHECKED, "species-mismatch-or-neighbour"), c.tick());
                }
                if (!target.alive() || !target.mature()) {
                    return CropExecDiagnostics.failed(i.id(), CropExecDiagnostics.SITE_REQUIREMENT,
                            base.set(CropExecEvidence.CHECKED, "crop-not-mature-or-not-alive"), c.tick());
                }
                ToolDurabilityGuard.Verdict tool = ToolDurabilityGuard.check(inspection.tool());
                if (!tool.allowed()) return CropExecDiagnostics.failed(i.id(), tool.code(),
                        base.set(CropExecEvidence.CHECKED, tool.detail())
                                .set(CropExecEvidence.TOOL_REMAINING, tool.remainingAfter()), c.tick());
            }
            case CropExecKinds.CLEAR -> {
                CropWorldActions.CellObservation target = inspection.cellAt(args.pos());
                if (target == null) return CropExecDiagnostics.failed(i.id(),
                        CropExecDiagnostics.NOT_PLANNED_TARGET, base.set(CropExecEvidence.CHECKED, "target-missing"),
                        c.tick());
                if (!args.allowShovel()) return CropExecDiagnostics.failed(i.id(),
                        CropExecDiagnostics.MATERIAL_UNAVAILABLE, base.set(CropExecEvidence.CHECKED,
                        "shovel-not-allowed"), c.tick());
                if (!inspection.tool().required()) return CropExecDiagnostics.failed(i.id(),
                        CropExecDiagnostics.TOOL_DURABILITY, base.set(CropExecEvidence.CHECKED,
                        "required-tool-not-readable"), c.tick());
                ToolDurabilityGuard.Verdict tool = ToolDurabilityGuard.check(inspection.tool());
                if (!tool.allowed()) return CropExecDiagnostics.failed(i.id(), tool.code(),
                        base.set(CropExecEvidence.CHECKED, tool.detail())
                                .set(CropExecEvidence.TOOL_REMAINING, tool.remainingAfter()), c.tick());
            }
            default -> throw new IllegalStateException();
        }
        State state = new State(parsed, world.get(), stock, inspection, site, seed, stockBefore, reserve,
                i.id().canonical() + "#seed-reservation");
        c.state(state);
        return InstructionResult.running(i.id(), "", c.tick());
    }

    private static ItemKey resolveSeed(InstructionContext c, CropExecArgs args, CropExecEvidence base,
            Instruction i) {
        Optional<CropCatalog> catalog;
        try { catalog = c.services().find(CropCatalog.class); }
        catch (RuntimeException unavailable) { catalog = Optional.empty(); }
        if (catalog.isEmpty() || !catalog.get().usable()) return null;
        Optional<CropSpecies> species = catalog.get().speciesById(args.expectedSpecies());
        if (species.isEmpty()) return null;
        for (ItemKey key : species.get().seedKeys()) if (key.canonical().equals(args.seedToken())) return key;
        return null;
    }

    @Override public InstructionResult tick(InstructionContext c) {
        State state = c.state(State.class);
        if (state == null) {
            return InstructionResult.terminal(c.instructionId(), InstructionStatus.FAILED,
                    CropExecDiagnostics.RECEIPT_UNCONFIRMED,
                    CropExecDiagnostics.messageKey(CropExecDiagnostics.RECEIPT_UNCONFIRMED),
                    Map.of(CropExecEvidence.CHECKED, "state-missing"), c.tick());
        }
        if (state.lastResult != null) return state.lastResult;
        CropExecEvidence evidence = new CropExecEvidence().set(CropExecEvidence.FIELD_ID, state.args.fieldId())
                .set(CropExecEvidence.CHECKED, "ready");
        if (state.seed != null) evidence.set(CropExecEvidence.SEED_KEY, state.seed.canonical())
                .set(CropExecEvidence.SPECIES, state.args.expectedSpecies().canonical());
        if (c.cancelRequested()) {
            state.lastResult = CropExecDiagnostics.result(c.instructionId(), InstructionStatus.CANCELLED, "",
                    evidence.set(CropExecEvidence.CHECKED, "cancelled-before-dispatch")
                            .set(CropExecEvidence.CONFIRMED_AMOUNT, 0), c.tick());
            return state.lastResult;
        }
        if (state.stock != null && state.reserveAmount > 0) {
            try {
                state.reservation = state.stock.reserveExact(c.instructionId().canonical(), state.reservationId,
                        state.seed, state.reserveAmount);
            } catch (RuntimeException unavailable) { state.reservation = null; }
            if (state.reservation == null || !state.reservation.confirmed()) {
                state.lastResult = CropExecDiagnostics.failed(c.instructionId(),
                        CropExecDiagnostics.MATERIAL_UNAVAILABLE,
                        evidence.set(CropExecEvidence.CHECKED, "exact-seed-reservation-failed")
                                .set(CropExecEvidence.CONFIRMED_AMOUNT, 0).set(CropExecEvidence.PLANTED, 0), c.tick());
                return state.lastResult;
            }
            evidence.set(CropExecEvidence.RECEIPT_IDS, String.join(",", state.reservation.receiptIds()));
        }
        if (kind.equals(CropExecKinds.BUILD_FIELD) && state.site.allOk()) {
            state.lastResult = complete(c.instructionId(), evidence.set(CropExecEvidence.CHECKED, "already-ok")
                    .set(CropExecEvidence.PLACED, 0), c.tick());
            return state.lastResult;
        }
        state.sent = true;
        CropWorldActions.ActionReceipt receipt;
        try {
            receipt = state.world.apply(c.instructionId().canonical(), c.instructionId().canonical() + "#crops:apply",
                    state.args, c.tick());
        } catch (RuntimeException uncertain) { receipt = null; }
        if (receipt == null) {
            state.lastResult = CropExecDiagnostics.result(c.instructionId(), InstructionStatus.UNCERTAIN,
                    CropExecDiagnostics.RECEIPT_UNCONFIRMED, evidence.set(CropExecEvidence.CHECKED,
                    "world-port-exception-unknown").set(CropExecEvidence.CONFIRMED_AMOUNT, 0), c.tick());
            return state.lastResult;
        }
        evidence.set(CropExecEvidence.CONFIRMED_AMOUNT, receipt.confirmedAmount())
                .set(CropExecEvidence.LOST_AMOUNT, receipt.lostAmount())
                .set(CropExecEvidence.DROPS_SEEN, receipt.dropsSeen()).set(CropExecEvidence.STORED,
                        receipt.storedAmount()).set(CropExecEvidence.RECEIPT_IDS, ids(evidence, receipt));
        populateActionCount(evidence, kind, receipt.confirmedAmount());
        if (!receipt.receiptIds().isEmpty()) evidence.set(CropExecEvidence.RECEIPT_IDS,
                String.join(",", receipt.receiptIds()));
        if (receipt.toolRemainingAfter() >= 0) evidence.set(CropExecEvidence.TOOL_REMAINING,
                receipt.toolRemainingAfter());
        if (receipt.status() == CropWorldActions.Status.REJECTED) {
            settle(state, c, 0);
            String code = receipt.detail().startsWith("RTS-") ? receipt.detail() : switch (kind) {
                case CropExecKinds.BUILD_FIELD -> CropExecDiagnostics.MATERIAL_UNAVAILABLE;
                case CropExecKinds.PLANT -> CropExecDiagnostics.SITE_REQUIREMENT;
                case CropExecKinds.CLEAR -> CropExecDiagnostics.MATERIAL_UNAVAILABLE;
                default -> CropExecDiagnostics.RECEIPT_UNCONFIRMED;
            };
            state.lastResult = CropExecDiagnostics.failed(c.instructionId(), code,
                    evidence.set(CropExecEvidence.CHECKED, receipt.detail()), c.tick());
            return state.lastResult;
        }
        if (receipt.status() == CropWorldActions.Status.UNCONFIRMED) {
            state.lastResult = CropExecDiagnostics.result(c.instructionId(), InstructionStatus.UNCERTAIN,
                    CropExecDiagnostics.RECEIPT_UNCONFIRMED,
                    evidence.set(CropExecEvidence.CHECKED, "receipt-unconfirmed-no-replay")
                            .set(CropExecEvidence.CONFIRMED_AMOUNT, 0), c.tick());
            return state.lastResult;
        }
        if (receipt.confirmedAmount() <= 0) {
            if (receipt.status() == CropWorldActions.Status.PARTIAL && receipt.lostAmount() > 0) {
                state.lastResult = CropExecDiagnostics.result(c.instructionId(), InstructionStatus.PARTIAL,
                        CropExecDiagnostics.DROPS_NOT_STORED, evidence.set(CropExecEvidence.CHECKED,
                        "partial-without-confirmed-effect"), c.tick());
            } else {
                state.lastResult = CropExecDiagnostics.result(c.instructionId(), InstructionStatus.UNCERTAIN,
                        CropExecDiagnostics.RECEIPT_UNCONFIRMED,
                        evidence.set(CropExecEvidence.CHECKED, "receipt-no-confirmed-effect"), c.tick());
            }
            return state.lastResult;
        }
        if (state.stock != null && !settle(state, c, receipt.confirmedAmount())) {
            state.lastResult = CropExecDiagnostics.result(c.instructionId(), InstructionStatus.UNCERTAIN,
                    CropExecDiagnostics.RECEIPT_UNCONFIRMED, evidence.set(CropExecEvidence.CHECKED,
                    "stock-settlement-unconfirmed"), c.tick());
            return state.lastResult;
        }
        if ((kind.equals(CropExecKinds.HARVEST) || kind.equals(CropExecKinds.CLEAR))
                && state.inspection.tool().required()) {
            ToolDurabilityGuard.Verdict after = ToolDurabilityGuard.afterReceipt(state.inspection.tool(),
                    receipt.toolRemainingAfter() < 0 ? state.inspection.tool().remaining()
                            - state.inspection.tool().damagePerAction() : receipt.toolRemainingAfter());
            evidence.set(CropExecEvidence.TOOL_REMAINING, after.remainingAfter());
            if (!after.allowed()) {
                evidence.set(CropExecEvidence.CHECKED, after.detail());
                state.lastResult = CropExecDiagnostics.result(c.instructionId(), InstructionStatus.PARTIAL,
                        after.code(), evidence, c.tick());
                return state.lastResult;
            }
        }
        if (kind.equals(CropExecKinds.HARVEST)) {
            if (receipt.storedAmount() > receipt.dropsSeen()) {
                state.lastResult = CropExecDiagnostics.result(c.instructionId(), InstructionStatus.UNCERTAIN,
                        CropExecDiagnostics.RECEIPT_UNCONFIRMED,
                        evidence.set(CropExecEvidence.CHECKED, "stored-exceeds-drops-seen"), c.tick());
                return state.lastResult;
            }
            if (receipt.lostAmount() > 0 || receipt.storedAmount() < receipt.dropsSeen()) {
                state.lastResult = CropExecDiagnostics.result(c.instructionId(), InstructionStatus.PARTIAL,
                        CropExecDiagnostics.DROPS_NOT_STORED, evidence.set(CropExecEvidence.CHECKED,
                        "drops-not-fully-stored").set(CropExecEvidence.HARVESTED, receipt.confirmedAmount()), c.tick());
                return state.lastResult;
            }
            evidence.set(CropExecEvidence.HARVESTED, receipt.confirmedAmount())
                    .set(CropExecEvidence.STORED, receipt.storedAmount());
        } else if (kind.equals(CropExecKinds.CLEAR)) {
            evidence.set(CropExecEvidence.CLEARED, receipt.confirmedAmount());
        } else if (kind.equals(CropExecKinds.PLANT) || kind.equals(CropExecKinds.REPLENISH_PARENT)) {
            evidence.set(CropExecEvidence.PLANTED, receipt.confirmedAmount());
        } else {
            evidence.set(CropExecEvidence.PLACED, receipt.confirmedAmount());
        }
        if (receipt.status() == CropWorldActions.Status.PARTIAL) {
            state.lastResult = CropExecDiagnostics.result(c.instructionId(), InstructionStatus.PARTIAL,
                    kind.equals(CropExecKinds.HARVEST) && receipt.storedAmount() < receipt.dropsSeen()
                            ? CropExecDiagnostics.DROPS_NOT_STORED
                            : CropExecDiagnostics.RECEIPT_UNCONFIRMED,
                    evidence.set(CropExecEvidence.CHECKED, "partial-confirmed-amount"), c.tick());
            return state.lastResult;
        }
        state.lastResult = complete(c.instructionId(), evidence.set(CropExecEvidence.CHECKED, "confirmed"), c.tick());
        return state.lastResult;
    }

    private static String ids(CropExecEvidence evidence, CropWorldActions.ActionReceipt receipt) {
        return receipt.receiptIds().isEmpty() ? "" : String.join(",", receipt.receiptIds());
    }
    private static void populateActionCount(CropExecEvidence evidence, String kind, int amount) {
        switch (kind) {
            case CropExecKinds.HARVEST -> evidence.set(CropExecEvidence.HARVESTED, amount);
            case CropExecKinds.CLEAR -> evidence.set(CropExecEvidence.CLEARED, amount);
            case CropExecKinds.PLANT, CropExecKinds.REPLENISH_PARENT -> evidence.set(CropExecEvidence.PLANTED, amount);
            default -> evidence.set(CropExecEvidence.PLACED, amount);
        }
    }
    private static boolean settle(State state, InstructionContext c, int consumed) {
        if (state.stock == null || state.reservation == null || !state.reservation.confirmed()) return true;
        try {
            CropStockActions.Settlement settlement = state.stock.settle(c.instructionId().canonical(),
                    state.reservationId, state.seed, consumed, state.reservation.reserved());
            return settlement != null && settlement.confirmed();
        } catch (RuntimeException unavailable) { return false; }
    }
    private static InstructionResult complete(InstructionId id, CropExecEvidence evidence, long tick) {
        return CropExecDiagnostics.result(id, InstructionStatus.COMPLETED, "", evidence, tick);
    }

    @Override public InstructionResult reconcile(InstructionContext c, Instruction i) {
        State existing = c.state(State.class);
        if (existing != null && existing.lastResult != null) return existing.lastResult;
        CropExecArgs args;
        try { args = CropExecArgs.parse(i); }
        catch (RuntimeException invalid) {
            return CropExecDiagnostics.result(c.instructionId(), InstructionStatus.UNCERTAIN,
                    CropExecDiagnostics.INVALID_ARGS,
                    new CropExecEvidence().set(CropExecEvidence.CHECKED, "invalid-args"), c.tick());
        }
        CropExecEvidence evidence = new CropExecEvidence().set(CropExecEvidence.FIELD_ID, args.fieldId())
                .set(CropExecEvidence.CHECKED, "read-only-unconfirmed");
        Optional<CropWorldActions> world;
        try { world = c.services().find(CropWorldActions.class); }
        catch (RuntimeException unavailable) { world = Optional.empty(); }
        if (world.isEmpty()) return CropExecDiagnostics.result(c.instructionId(), InstructionStatus.UNCERTAIN,
                CropExecDiagnostics.RECEIPT_UNCONFIRMED, evidence, c.tick());
        CropWorldActions.FieldInspection inspection;
        try { inspection = world.get().inspect(i.id().canonical(), args, c.tick()); }
        catch (RuntimeException unavailable) { inspection = null; }
        if (inspection == null) return CropExecDiagnostics.result(c.instructionId(), InstructionStatus.UNCERTAIN,
                CropExecDiagnostics.RECEIPT_UNCONFIRMED, evidence, c.tick());
        CropExecSafety.Verdict safety = CropExecSafety.assess(inspection, args);
        if (!safety.ready()) return CropExecDiagnostics.result(c.instructionId(), InstructionStatus.UNCERTAIN,
                CropExecDiagnostics.RECEIPT_UNCONFIRMED, evidence.set(CropExecEvidence.CHECKED, safety.detail()),
                c.tick());
        FieldSiteVerifier.Report site = FieldSiteVerifier.verify(inspection);
        if (kind.equals(CropExecKinds.BUILD_FIELD) && site.allOk()) {
            return complete(i.id(), evidence.set(CropExecEvidence.CHECKED, "readback-site-ok")
                    .set(CropExecEvidence.PLACED, 0), c.tick());
        }
        CropWorldActions.CellObservation target = inspection.cellAt(args.pos());
        if (kind.equals(CropExecKinds.PLANT) && target != null && target.plantPresent() && target.alive()
                && target.species() != null && target.species().equals(args.expectedSpecies())
                && !target.displayCrop()) {
            return complete(i.id(), evidence.set(CropExecEvidence.CHECKED, "readback-plant-present")
                    .set(CropExecEvidence.SPECIES, args.expectedSpecies().canonical())
                    .set(CropExecEvidence.PLANTED, 1), c.tick());
        }
        if (kind.equals(CropExecKinds.REPLENISH_PARENT) && inspection.aliveParents() >= inspection.plannedParents()) {
            return complete(i.id(), evidence.set(CropExecEvidence.CHECKED, "readback-parents-sufficient")
                    .set(CropExecEvidence.PLANTED, 0), c.tick());
        }
        return CropExecDiagnostics.result(c.instructionId(), InstructionStatus.UNCERTAIN,
                CropExecDiagnostics.RECEIPT_UNCONFIRMED, evidence, c.tick());
    }
}
