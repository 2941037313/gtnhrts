package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;

/** Built-in pages whose shortcuts are handled by the shell's navigation/input layer. */
abstract class ShelfPage implements CommanderPage {
    private CommanderPageContext context;
    @Override public void attach(CommanderPageContext context) { this.context = context; }
    CommanderPageContext context() { return context; }
    boolean activate(String region) { return false; }
    @Override public void render(Canvas2D canvas, PageFrame frame) {
        render(new CommanderWidgets(canvas, frame.theme(), s -> s, -1, -1), frame);
    }
    abstract void render(CommanderWidgets widgets, PageFrame frame);
}
