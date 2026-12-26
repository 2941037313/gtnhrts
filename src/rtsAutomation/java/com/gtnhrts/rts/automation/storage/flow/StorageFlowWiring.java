package com.gtnhrts.rts.automation.storage.flow;

import com.gtnhrts.rts.api.core.InstructionHandler;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.ledger.ReservationLedger;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.storage.StorageService;
import com.gtnhrts.rts.core.action.InstructionHandlerRegistry;
import com.gtnhrts.rts.core.runtime.Ticker;
import java.util.List;
import java.util.Objects;

/**
 * Startup wiring bridge for the five P043 instruction kinds. It uses P020's existing
 * InstructionHandlerRegistry; it does not create or replace a registry or task service.
 */
public final class StorageFlowWiring {
    private StorageFlowWiring() {
    }

    public static List<InstructionHandler> handlers(StorageFlowOrchestrator.Factory factory) {
        Objects.requireNonNull(factory, "factory");
        return List.of(new FetchInstructionHandler(factory), new DepositInstructionHandler(factory),
                new StashInstructionHandler(factory), new ReturnInstructionHandler(factory),
                new SurplusInstructionHandler(factory));
    }

    public static void register(InstructionHandlerRegistry registry, StorageFlowOrchestrator.Factory factory) {
        Objects.requireNonNull(registry, "registry");
        for (InstructionHandler handler : handlers(factory)) {
            registry.register(handler);
        }
    }

    public static StorageFlowOrchestrator.Factory factory(RtsServices services, StorageService storage,
            ReservationLedger ledger, PlayerControl control, Ticker ticker, TransferStepRunner runner) {
        Objects.requireNonNull(services, "services");
        Objects.requireNonNull(storage, "storage");
        Objects.requireNonNull(ledger, "ledger");
        Objects.requireNonNull(control, "control");
        Objects.requireNonNull(ticker, "ticker");
        Objects.requireNonNull(runner, "runner");
        return () -> new StorageFlowOrchestrator(services, storage, ledger, control, ticker, runner);
    }

    public static void register(InstructionHandlerRegistry registry, RtsServices services, StorageService storage,
            ReservationLedger ledger, PlayerControl control, Ticker ticker, TransferStepRunner runner) {
        register(registry, factory(services, storage, ledger, control, ticker, runner));
    }
}
