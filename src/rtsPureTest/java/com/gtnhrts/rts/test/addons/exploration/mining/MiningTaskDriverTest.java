package com.gtnhrts.rts.test.addons.exploration.mining;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.test.addons.exploration.mining.fakes.PureMiningBasics;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Pure-classpath C01 basic contract fixtures only. rtsAddons is absent from this source set's
 * classpath, so full production driver tests live in r2Test MiningModuleSmokeTest (inner
 * MiningTaskDriverTest); these fixtures do not claim to invoke production code.
 */
final class MiningTaskDriverTest {
    private static final String KIND = "exploration.mining.mine";

    @Test
    void taskKindAndFailureCodeShapeAreValidForC01Seams() {
        TaskKind kind = TaskKind.of(KIND);
        assertEquals(KIND, kind.id());
        assertThrows(IllegalArgumentException.class, () -> TaskKind.of("Bad Kind"));
        TaskFailure failure = new TaskFailure("RTS-CORE-001", "rts.exploration.mining.invalid-task-params",
                Map.of("reason", "invalid-task-params"), false);
        assertEquals("RTS-CORE-001", failure.code());
        assertThrows(IllegalArgumentException.class, () -> new TaskFailure("bad", "rts.x", Map.of(), false));
        assertTrue(TaskState.RUNNING.isTerminal() == false);
        assertTrue(TaskState.FAILED.isTerminal());
        assertFalse(TaskState.NEEDS_ATTENTION.isTerminal());
        assertTrue(TaskState.NEEDS_ATTENTION != null);
    }

    @Test
    void requestShapeBasicValidationAndNoPredictionParameterStillHold() {
        assertTrue(PureMiningBasics.validRequestParams(Map.of("depositId", "dep-1", "dimension", "0",
                "maxOreBlocks", "1", "returnStorage", "v1/test/CHEST/0/0/0/0"), 64));
        assertFalse(PureMiningBasics.validRequestParams(Map.of("depositId", "dep-1", "dimension", "0",
                "maxOreBlocks", "0", "returnStorage", "v1/test/CHEST/0/0/0/0"), 64));
        assertFalse(PureMiningBasics.validRequestParams(Map.of("depositId", "dep-1", "dimension", "0",
                "maxOreBlocks", "1", "returnStorage", "v1/test/CHEST/0/0/0/0", "predictionId", "x"), 64));
        assertFalse(PureMiningBasics.validRequestParams(Map.of("depositId", "dep-1", "dimension", "0",
                "maxOreBlocks", "1", "returnStorage", "v1/test/CHEST/0/0/0/0", "seed", "42"), 64));
    }
}
