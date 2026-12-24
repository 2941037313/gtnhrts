package com.gtnhrts.rts.test.api.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.RtsCommand;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class RtsCommandNameCompatibilityTest {

    private static final CommandId ID = CommandId.of(UUID.fromString("00000000-0000-0000-0000-000000000001"));

    @Test
    void hyphenatedRts2SubcommandsAreAcceptedAsCommandNames() {
        RtsCommand hyphen = new RtsCommand(ID, "rts2.my-cmd2", Map.of(), CommandOrigin.PLAYER_UI, "player");
        assertEquals("rts2.my-cmd2", hyphen.name());
        RtsCommand underscore = new RtsCommand(ID, "rts2.my_cmd2", Map.of(), CommandOrigin.CHAT, "player");
        assertEquals("rts2.my_cmd2", underscore.name());
        RtsCommand dotted = new RtsCommand(ID, "addons.machine-health.status-check", Map.of(),
                CommandOrigin.MODULE, "module:core");
        assertEquals("addons.machine-health.status-check", dotted.name());
    }

    @Test
    void invalidCommandNameShapesRemainRejected() {
        IllegalArgumentException upper = assertThrows(IllegalArgumentException.class,
                () -> new RtsCommand(ID, "Rts2.demo", Map.of(), CommandOrigin.PLAYER_UI, "player"));
        assertTrue(upper.getMessage().contains("lowercase"));
        assertThrows(IllegalArgumentException.class,
                () -> new RtsCommand(ID, "rts2..demo", Map.of(), CommandOrigin.PLAYER_UI, "player"));
        assertThrows(IllegalArgumentException.class,
                () -> new RtsCommand(ID, "rts2.-demo", Map.of(), CommandOrigin.PLAYER_UI, "player"));
        assertThrows(IllegalArgumentException.class,
                () -> new RtsCommand(ID, "single", Map.of(), CommandOrigin.PLAYER_UI, "player"));
    }
}
