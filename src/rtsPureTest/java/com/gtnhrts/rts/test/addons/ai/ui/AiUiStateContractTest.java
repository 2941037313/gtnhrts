package com.gtnhrts.rts.test.addons.ai.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.ext.ai.ApprovalBinding;
import com.gtnhrts.rts.api.ext.ai.ToolRequestState;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** Pure-source-set C08 contract guard; rtsPureTest does not include rtsAddons, so UI models are tested in r2Test. */
final class AiUiStateContractTest {
    @Test void c08StateSetHasEightAndApprovalBindingRequiresBothFullHashes() {
        assertEquals(8, ToolRequestState.values().length);
        assertEquals("[PENDING, APPROVED, EXECUTING, SUCCEEDED, FAILED, UNCERTAIN, DENIED, CANCELLED]", Arrays.toString(ToolRequestState.values()));
        String h = "a".repeat(64);
        ApprovalBinding b = new ApprovalBinding("ap","req","ai.write","target",1,"scope",h,h,"player","session",123L);
        assertEquals(64,b.planHash().length()); assertEquals(64,b.argsHash().length());
        assertThrows(IllegalArgumentException.class, () -> new ApprovalBinding("ap","req","ai.write","target",1,"scope","short",h,"player","session",123L));
    }
}
