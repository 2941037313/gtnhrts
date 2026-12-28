package com.gtnhrts.rts.ui.page.build;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.ui.core.runtime.InputConsumer;
import com.gtnhrts.rts.ui.core.runtime.InputRouter;
import com.gtnhrts.rts.ui.kit.hit.HitRegion;
import com.gtnhrts.rts.ui.kit.hit.HitTester;
import java.util.Objects;
import java.util.Optional;
import org.lwjgl.input.Keyboard;

/** Page-local input only: hit regions, wheel scroll and page-local Escape/key navigation. */
public final class BuildInputConsumer implements InputConsumer {
    private final BuildPage page;
    private String pressedRegion = "";
    BuildInputConsumer(BuildPage page) { this.page = Objects.requireNonNull(page, "page"); }
    public String pressedRegion() { return pressedRegion; }
    public void reset() { pressedRegion = ""; }
    private static UiInputReply unhandled(boolean release) {
        return new UiInputReply(false, InputOwner.PAGE, false, false, false, release, false);
    }
    private static UiInputReply handled() {
        return new UiInputReply(true, InputOwner.PAGE, true, true, false, false, false);
    }
    private Optional<HitRegion> hit(UiInputEvent event) {
        HitTester tester = new HitTester();
        for (HitRegion region : page.hitRegions()) tester.add(region);
        return tester.hit(event.mouseX() + 0.5d, event.mouseY() + 0.5d);
    }
    @Override public UiInputReply handle(InputOwner owner, UiInputEvent event, InputRouter.Context context) {
        if (owner != InputOwner.PAGE || event == null) return unhandled(false);
        if (event.kind() == UiInputKind.FOCUS_LOST) { reset(); return unhandled(true); }
        if (event.kind() == UiInputKind.WHEEL) {
            if (event.wheel() == 0) return unhandled(false);
            page.scrollBy(event.wheel() > 0 ? -1 : 1);
            return handled();
        }
        if (event.kind() == UiInputKind.MOUSE_DOWN && event.button() == 0) {
            Optional<HitRegion> hit = hit(event);
            pressedRegion = hit.map(HitRegion::id).orElse("");
            if (hit.isPresent()) { page.activate(pressedRegion); pressedRegion = ""; return handled(); }
            return unhandled(false);
        }
        if (event.kind() == UiInputKind.MOUSE_UP) { pressedRegion = ""; return unhandled(false); }
        if (event.kind() == UiInputKind.KEY_DOWN) {
            int key = event.keyCode();
            // P107 host/CommandBar use LWJGL keyboard codes; never mix AWT VK codes.
            if (key == Keyboard.KEY_ESCAPE) return page.closeDetail() ? handled() : unhandled(false);
            if (key == Keyboard.KEY_PRIOR) { page.scrollBy(-1); return handled(); }
            if (key == Keyboard.KEY_NEXT) { page.scrollBy(1); return handled(); }
            if (key == Keyboard.KEY_UP) { page.moveSelection(-1); return handled(); }
            if (key == Keyboard.KEY_DOWN) { page.moveSelection(1); return handled(); }
            if (key == Keyboard.KEY_RETURN || key == Keyboard.KEY_SPACE) { page.openSelected(); return handled(); }
        }
        return unhandled(false);
    }
}
