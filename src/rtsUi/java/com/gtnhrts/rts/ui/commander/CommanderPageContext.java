package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.ui.Overlay;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.api.ui.UiSnapshot;
import com.gtnhrts.rts.ui.core.runtime.DraftStore;
import com.gtnhrts.rts.ui.core.runtime.PageState;
import com.gtnhrts.rts.ui.host.HostServices;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Read-only page view plus the only three side-effect seams: submit, confirm, own overlays. */
public final class CommanderPageContext {
    private final HostServices services; private final PageId page; private final CommanderDialogs dialogs;
    CommanderPageContext(HostServices services, PageId page, CommanderDialogs dialogs) { this.services = Objects.requireNonNull(services); this.page = Objects.requireNonNull(page); this.dialogs = Objects.requireNonNull(dialogs); }
    public PageId page() { return page; }
    public UiSnapshot snapshot() { return services.runtime().snapshot(); }
    public ThemeStyle theme() { return services.theme(); }
    public void cycleTheme() {
        services.setTheme(ThemeStyle.of(com.gtnhrts.rts.ui.core.theme.DefaultThemes.nextCommander(theme().id())));
    }
    public TextMeasurer text() { return services.text(); }
    public String translate(String label) { return services.label(label); }
    public PageState pageState() { return services.runtime().pageState().state(page); }
    public Optional<DraftStore.DraftRecord> draft(String fieldId) { return services.runtime().drafts().find(page, Objects.requireNonNull(fieldId)); }
    public DraftStore.DraftRecord editDraft(String fieldId, String content, long tick) { return services.runtime().editDraft(page, fieldId, content, tick); }
    public List<DraftStore.DraftRecord> drafts() { return services.runtime().drafts().all().stream().filter(d -> d.page().equals(page)).toList(); }
    public UiResult submit(UiCommand command) { return services.commands().submit(Objects.requireNonNull(command)); }
    public String confirm(CommanderDialogs.ConfirmRequest request) { return dialogs.request(page, request); }
    public Optional<CommanderDialogs.ConfirmRequest> takeConfirmed(String dialogId) { return dialogs.takeConfirmed(dialogId); }
    public boolean isDialogConfirmed(String dialogId) { return dialogs.isConfirmed(dialogId); }
    public boolean isDialogCancelled(String dialogId) { return dialogs.isCancelled(dialogId); }
    public boolean publishOverlay(Overlay overlay) { if (overlay == null || !page.equals(overlay.owner())) return false; return services.runtime().publishOverlay(overlay); }
    public int clearOwnOverlays() { return services.runtime().clearOverlays(page); }
}
