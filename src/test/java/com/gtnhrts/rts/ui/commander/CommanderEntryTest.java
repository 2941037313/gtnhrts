package com.gtnhrts.rts.ui.commander;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.lwjgl.input.Keyboard;

final class CommanderEntryTest {
    private static UiInputEvent key(int code, int mods) { return new UiInputEvent(UiInputKind.KEY_DOWN, code, (char) code, 0, 0, -1, 0, mods, false, ""); }
    private static CommanderEntry.Context ctx(boolean available, boolean screen, boolean text, boolean composing, InputOwner owner, boolean modal, boolean emergency) {
        return new CommanderEntry.Context(available, screen, text, composing, owner, modal, emergency, p -> p.value().equals("tasks"));
    }
    @Test
    void candidateBOnlyOpensWhenAllHigherPriorityOwnersAreAbsent() {
        CommanderEntry entry = new CommanderEntry(); List<PageId> opened = new ArrayList<>();
        assertEquals(Keyboard.KEY_B, CommanderEntry.ENTRY_KEY, "ENTRY_KEY must be the real LWJGL B, not AWT VK_B=66");
        assertTrue(entry.offer(key(Keyboard.KEY_B, 0), ctx(true, false, false, false, InputOwner.WORLD, false, false), opened::add)); assertEquals(new PageId("home"), opened.get(0));
        entry.remember(new PageId("tasks")); assertTrue(entry.offer(key(Keyboard.KEY_B, 0), ctx(true, false, false, false, InputOwner.WORLD, false, false), opened::add)); assertEquals(new PageId("tasks"), opened.get(1));
        entry.remember(new PageId("stale")); assertTrue(entry.offer(key(Keyboard.KEY_B, 0), ctx(true, false, false, false, InputOwner.PAGE, false, false), opened::add)); assertEquals(new PageId("home"), opened.get(2), "unavailable remembered page falls home");
        int before = opened.size();
        assertFalse(entry.offer(key(Keyboard.KEY_B, 0), ctx(false, false, false, false, InputOwner.WORLD, false, false), opened::add));
        assertFalse(entry.offer(key(Keyboard.KEY_B, 0), ctx(true, true, false, false, InputOwner.WORLD, false, false), opened::add));
        assertFalse(entry.offer(key(Keyboard.KEY_B, 0), ctx(true, false, true, false, InputOwner.WORLD, false, false), opened::add));
        assertFalse(entry.offer(key(Keyboard.KEY_B, 0), ctx(true, false, false, true, InputOwner.WORLD, false, false), opened::add));
        assertFalse(entry.offer(key(Keyboard.KEY_B, 0), ctx(true, false, false, false, InputOwner.NEI, false, false), opened::add));
        assertFalse(entry.offer(key(Keyboard.KEY_B, 0), ctx(true, false, false, false, InputOwner.TEXT_FIELD, false, false), opened::add));
        assertFalse(entry.offer(key(Keyboard.KEY_B, 0), ctx(true, false, false, false, InputOwner.IME_COMPOSING, false, false), opened::add));
        assertFalse(entry.offer(key(Keyboard.KEY_B, 0), ctx(true, false, false, false, InputOwner.MODAL, false, false), opened::add));
        assertFalse(entry.offer(key(Keyboard.KEY_B, 0), ctx(true, false, false, false, InputOwner.WORLD, true, false), opened::add));
        assertFalse(entry.offer(key(Keyboard.KEY_B, 0), ctx(true, false, false, false, InputOwner.WORLD, false, true), opened::add));
        assertFalse(entry.offer(key(Keyboard.KEY_B, 2), ctx(true, false, false, false, InputOwner.WORLD, false, false), opened::add));
        assertFalse(entry.offer(key(Keyboard.KEY_P, 0), ctx(true, false, false, false, InputOwner.WORLD, false, false), opened::add));
        assertFalse(entry.offer(key(66, 0), ctx(true, false, false, false, InputOwner.WORLD, false, false), opened::add),
                "AWT VK_B=66 (LWJGL F8) must not open the commander");
        assertEquals(before, opened.size(), "gated keys must not open screens or steal NEI/text/IME/modal/emergency input");
        assertTrue(entry.offer(new UiInputEvent(UiInputKind.KEY_DOWN, Keyboard.KEY_B, 'b', 0, 0, -1, 0, 1, false, "b"), ctx(true, false, false, false, InputOwner.WORLD, false, false), opened::add), "shift+B remains candidate B");
    }
}
