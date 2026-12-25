package com.gtnhrts.rts.addons.ai.core;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.ext.ai.*;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.perm.*;
import java.util.*;

final class AiTestFixtures {
    private AiTestFixtures() {}
    static ToolRegistry registry() {
        var assembly = new PermissionPolicyAssembler().assemble(UUID.fromString("00000000-0000-0000-0000-000000000130"),
                ScopeId.solo("save-a"), Set.of(new ModuleId("core"), new ModuleId("ai"), new ModuleId("exploration")), List.of(), true);
        ToolRegistry r = new ToolRegistry(new DefaultPermissionService(assembly.policy()));
        for (String n : List.of("ai.read", "ai.control", "ai.write", "ai.destroy")) {
            ToolRisk risk = n.equals("ai.write") ? ToolRisk.MUTATING : n.equals("ai.destroy") ? ToolRisk.DESTRUCTIVE
                    : n.equals("ai.control") ? ToolRisk.CONTROL : ToolRisk.READ_ONLY;
            if (!r.register(AiToolSpec.of(n, "ai", risk, Map.of("type", "object")))) throw new AssertionError(n);
        }
        return r;
    }
    static ToolCallRequest request(String id, String tool, String target) {
        return new ToolCallRequest(id, "call-" + id, tool, target, 2, "world", Map.of("secretArg", "RAW_ARG_SECRET_130"),
                Map.of("command", "doThing", "count", "2"), "player:alice", "session-1");
    }
}
