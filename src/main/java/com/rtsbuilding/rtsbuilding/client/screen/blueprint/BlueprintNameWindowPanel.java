package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import com.rtsbuilding.rtsbuilding.client.screen.panel.RtsWindowPanel;
import com.rtsbuilding.rtsbuilding.client.input.overlay.LegacyGuiGraphics;
import com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen;
import com.rtsbuilding.rtsbuilding.common.persist.PersistableProperty;
import com.rtsbuilding.rtsbuilding.uikit.layout.BlueprintWindowLayout;
import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintUiAction;
import com.rtsbuilding.rtsbuilding.uicore.blueprint.BlueprintUiState;
import com.rtsbuilding.rtsbuilding.platform.math.MathHelper;
import net.minecraft.util.IChatComponent;
import net.minecraft.util.ChatComponentTranslation;
import org.lwjgl.input.Keyboard;

import java.util.List;
import java.util.Collections;

/**
 * 蓝图保存/重命名输入弹窗的浮动窗口外壳。
 *
 * <p>蓝图文件操作状态仍保留在 {@link BlueprintPanel} 中；本类仅通过共享的 RTS 浮动窗口框架
 * 暴露该状态，使其能够与设置、指南、存储及蓝图控制窗口正常叠放管理。
 */
public final class BlueprintNameWindowPanel extends RtsWindowPanel {
    private static final int DEFAULT_W = BlueprintWindowLayout.NAME_W;
    private static final int DEFAULT_H = BlueprintWindowLayout.NAME_H;
    private static final int MIN_W = 300;
    private static final int MIN_H = 122;
    private final com.gtnhrts.ui.screen.ImeFocusBridge imeBridge = new com.gtnhrts.ui.screen.ImeFocusBridge();

    public void releaseImeFocus() {
        imeBridge.release();
    }

    @Override
    public void init(BuilderScreen screen, ClientRtsController controller) {
        super.init(screen, controller);
    }

    public void syncWithBlueprintState() {
        if (BlueprintUiStateAdapter.snapshot().nameWindowOpen) {
            if (!isOpen()) {
                setOpen(true);
                markBroughtToFront();
            }
            imeBridge.setActive(true);
        } else if (isOpen()) {
            setOpen(false);
            imeBridge.release();
        } else {
            imeBridge.setActive(false);
        }
    }

    @Override
    protected void renderContent(LegacyGuiGraphics g, int mouseX, int mouseY, float partialTick) {
        BlueprintUiState state = BlueprintUiStateAdapter.snapshot();
        if (!state.nameWindowOpen) {
            imeBridge.setActive(false);
            return;
        }
        imeBridge.setActive(true);
        imeBridge.updateCandidateRectMcGui(contentX() + 12, contentY() + 26, Math.max(40, contentWidth() - 24), 18);
        BlueprintNameDialog.renderCoreContent(g,
                net.minecraft.client.Minecraft.getMinecraft().fontRenderer, contentX(), contentY(),
                contentWidth(), contentHeight(), mouseX, mouseY, state);
    }

    @Override
    protected void handleContentClick(double mouseX, double mouseY, int button) {
        if (button != 0 || !BlueprintUiStateAdapter.snapshot().nameWindowOpen) {
            return;
        }
        BlueprintNameDialog.ClickResult click = BlueprintNameDialog.clickContent(
                mouseX, mouseY, contentX(), contentY(), contentWidth(), contentHeight());
        if (click == BlueprintNameDialog.ClickResult.CONFIRM) {
            imeBridge.release();
            BlueprintUiStateAdapter.dispatch(BlueprintUiAction.simple(
                    BlueprintUiAction.Type.CONFIRM_NAME), controller);
            setOpen(false);
        } else if (click == BlueprintNameDialog.ClickResult.CANCEL) {
            imeBridge.release();
            BlueprintUiStateAdapter.dispatch(BlueprintUiAction.simple(
                    BlueprintUiAction.Type.CANCEL_NAME), controller);
            setOpen(false);
        }
    }

    @Override
    protected boolean handleWindowKeyPressed(int keyCode, int scanCode, int modifiers) {
        BlueprintUiState state = BlueprintUiStateAdapter.snapshot();
        if (!state.nameWindowOpen) {
            return false;
        }
        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            imeBridge.release();
            BlueprintUiStateAdapter.dispatch(BlueprintUiAction.simple(
                    BlueprintUiAction.Type.CONFIRM_NAME), controller);
            setOpen(false);
            return true;
        }
        if (keyCode == Keyboard.KEY_BACK) {
            BlueprintUiStateAdapter.dispatch(BlueprintUiAction.simple(
                    BlueprintUiAction.Type.BACKSPACE_NAME), controller);
            return true;
        }
        return true;
    }

    @Override
    protected boolean handleWindowCharTyped(char codePoint, int modifiers) {
        if (Character.isISOControl(codePoint)) {
            return true;
        }
        return BlueprintUiStateAdapter.dispatch(BlueprintUiAction.text(
                BlueprintUiAction.Type.APPEND_NAME_CHAR, Character.toString(codePoint)), controller);
    }

    @Override
    protected void onClose() {
        imeBridge.release();
        if (BlueprintUiStateAdapter.snapshot().nameWindowOpen) {
            BlueprintUiStateAdapter.dispatch(BlueprintUiAction.simple(
                    BlueprintUiAction.Type.CANCEL_NAME), controller);
        }
    }

    @Override
    protected IChatComponent getTitle() {
        return new ChatComponentTranslation(BlueprintUiStateAdapter.snapshot().captureNameMode
                ? "screen.rtsbuilding.blueprints.name_dialog_capture_title"
                : "screen.rtsbuilding.blueprints.name_dialog_rename_title");
    }

    @Override
    protected int getDefaultWidth() {
        return DEFAULT_W;
    }

    @Override
    protected int getDefaultHeight() {
        return DEFAULT_H;
    }

    @Override
    protected int getMinWindowWidth() {
        return MIN_W;
    }

    @Override
    protected int getMinWindowHeight() {
        return MIN_H;
    }

    @Override
    protected boolean isModalWindow() {
        return true;
    }

    @Override
    protected void computeDefaultPosition() {
        this.windowX = Math.max(8, (this.screen.width - this.windowWidth) / 2);
        this.windowY = MathHelper.clamp((this.screen.height - this.windowHeight) / 2,
                24, Math.max(24, this.screen.height - this.windowHeight - 8));
    }

    private final List<PersistableProperty> properties = Collections.singletonList(
            PersistableProperty.bounds("blueprint_name", this)
    );

    @Override
    public List<PersistableProperty> persistableProperties() {
        return properties;
    }
}
