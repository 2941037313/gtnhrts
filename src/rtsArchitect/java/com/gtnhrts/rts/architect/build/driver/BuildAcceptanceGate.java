package com.gtnhrts.rts.architect.build.driver;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.build.BuildSite;
import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.build.BuildStepKind;
import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.build.FormationResult;
import com.gtnhrts.rts.api.build.FormationState;
import com.gtnhrts.rts.api.build.FormationVerifier;
import com.gtnhrts.rts.api.build.PlacementCell;
import com.gtnhrts.rts.api.build.ProjectionStatus;
import com.gtnhrts.rts.api.build.StructureSpec;
import com.gtnhrts.rts.archcore.build.plan.BuildStage;
import com.gtnhrts.rts.archcore.build.plan.WorkOrder;
import com.gtnhrts.rts.archcore.projection.ProjectionCell;
import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Read-back acceptance: block identity/meta/machineId, wire connections and FormationVerifier. */
public final class BuildAcceptanceGate {
    public BuildAcceptanceResult verifyStep(WorkOrder order, BuildStage stage, BuildStep step,
            ProjectionModel model, BuildWorldView world) {
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(step, "step");
        Objects.requireNonNull(world, "world");
        List<GridPos> failed = new ArrayList<>();
        int verified = 0;
        String code = "";
        String evidence = "readback";
        for (PlacementCell cell : step.cells()) {
            ProjectionCell pc = model == null ? null : model.cells().get(cell.target());
            if (pc != null && pc.status() == ProjectionStatus.ALREADY_MATCHED) {
                verified++;
                continue;
            }
            if (!world.chunkLoaded(cell.target())) {
                failed.add(cell.target());
                if (code.isEmpty()) code = "RTS-BLD-016";
                evidence = "chunk-unloaded";
                continue;
            }
            BlockIdentity actual = world.blockAt(cell.target());
            if (actual == null) {
                failed.add(cell.target());
                if (code.isEmpty()) code = "RTS-BLD-014";
                evidence = "block-unreadable";
                continue;
            }
            if (step.kind() == BuildStepKind.WIRE) {
                String cable = world.cableIdAt(cell.target());
                int connections = world.connectionsAt(cell.target());
                if (cable == null || cable.isBlank() || connections < 0) {
                    failed.add(cell.target());
                    if (code.isEmpty()) code = "RTS-BLD-032";
                    evidence = "wire-unreadable";
                    continue;
                }
                String expectedConnections = cell.expectedConfig().get("connections");
                if (expectedConnections != null) {
                    try {
                        if (Integer.parseInt(expectedConnections) != connections) {
                            failed.add(cell.target());
                            if (code.isEmpty()) code = "RTS-BLD-032";
                            evidence = "wire-connections-mismatch";
                            continue;
                        }
                    } catch (NumberFormatException invalid) {
                        failed.add(cell.target());
                        if (code.isEmpty()) code = "RTS-BLD-032";
                        evidence = "wire-connections-invalid";
                        continue;
                    }
                }
                verified++;
                evidence = "wire-load-unverified";
                continue;
            }
            if (!actual.blockId().equals(cell.expectedBlockId()) || actual.meta() != cell.expectedMeta()) {
                failed.add(cell.target());
                if (code.isEmpty()) code = "RTS-BLD-032";
                evidence = "block-mismatch";
                continue;
            }
            Map<String, String> expectedConfig = cell.expectedConfig();
            if (!expectedConfig.isEmpty()) {
                String expectedMachine = expectedConfig.get("machineId");
                if (expectedMachine != null && !Objects.equals(expectedMachine, actual.machineId())) {
                    failed.add(cell.target());
                    if (code.isEmpty()) code = "RTS-BLD-032";
                    evidence = "machine-mismatch";
                    continue;
                }
                boolean unreadable = false;
                for (String key : expectedConfig.keySet())
                    if (!key.equals("machineId")) { unreadable = true; break; }
                if (unreadable) {
                    failed.add(cell.target());
                    if (code.isEmpty()) code = "RTS-BLD-032";
                    evidence = "config-unreadable";
                    continue;
                }
            }
            verified++;
        }
        int remaining = step.cells().size() - verified;
        boolean accepted = failed.isEmpty() && remaining == 0;
        return new BuildAcceptanceResult(accepted, verified, Math.max(0, remaining), failed,
                accepted ? "" : (code.isEmpty() ? "RTS-BLD-032" : code), evidence + ":verified=" + verified);
    }

    public BuildAcceptanceResult verifyFormation(WorkOrder order, BuildWorldView world, FormationVerifier verifier,
            BuildSite site, int copies) {
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(verifier, "verifier");
        Objects.requireNonNull(site, "site");
        if (copies <= 0) throw new IllegalArgumentException("copies must be > 0");
        if (order.structures().isEmpty())
            return new BuildAcceptanceResult(true, 0, 0, List.of(), "", "no-structures");
        int checked = 0;
        for (StructureSpec spec : order.structures()) {
            for (int copy = 0; copy < copies; copy++) {
                FormationResult result = verifier.verify(spec, site, copy, world);
                if (result == null) {
                    return new BuildAcceptanceResult(false, checked, 1, List.of(), "RTS-BLD-014",
                            "formation-unreadable");
                }
                if (result.state() == FormationState.FORMED) {
                    checked++;
                    continue;
                }
                String code = result.state() == FormationState.UNKNOWN ? "RTS-BLD-014"
                        : (result.issues().isEmpty() ? "RTS-BLD-012" : result.issues().get(0).code());
                if (!code.startsWith("RTS-BLD-012") && !code.startsWith("RTS-BLD-013")
                        && !code.startsWith("RTS-BLD-014")) code = "RTS-BLD-012";
                List<GridPos> failed = result.issues().isEmpty() ? List.of(result.controllerWorld())
                        : List.of(result.issues().get(0).worldPos());
                return new BuildAcceptanceResult(false, checked, 1, failed, code,
                        "formation:" + result.state().name());
            }
        }
        return new BuildAcceptanceResult(true, checked, 0, List.of(), "", "formation:formed=" + checked);
    }
}
