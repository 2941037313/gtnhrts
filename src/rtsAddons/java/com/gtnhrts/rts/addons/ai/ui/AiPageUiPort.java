package com.gtnhrts.rts.addons.ai.ui;

import com.gtnhrts.rts.api.ext.ai.ApprovalBinding;
import com.gtnhrts.rts.api.ui.UiCommand;
import java.util.Optional;

/**
 * Injected host adapter for P108/P114/P130. rtsAddons cannot see rtsUi/rtsAutomation; no real
 * adapter is shipped by P133. Reads are snapshots, submit only emits whitelisted UI commands.
 */
public interface AiPageUiPort {
    AiPageState read(long nowMs);
    Optional<ApprovalBinding> currentBinding(String approvalId);
    boolean submit(UiCommand command);
}
