package com.rtsforeman.legacy.building.topdown.client.screen.blueprint;

import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.screen.panel.RtsWindowPanel;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;
import com.rtsforeman.legacy.building.topdown.common.persist.PersistableProperty;
import com.rtsforeman.legacy.ui.kit.layout.BlueprintWindowLayout;
import com.rtsforeman.legacy.ui.core.blueprint.BlueprintUiAction;
import com.rtsforeman.legacy.ui.core.blueprint.BlueprintUiState;
import com.rtsforeman.legacy.building.topdown.platform.math.MathHelper;
import net.minecraft.util.IChatComponent;
import net.minecraft.util.ChatComponentTranslation;
import org.lwjgl.input.Keyboard;

import java.util.List;
import java.util.Collections;

/**
 * 蓝图保存、重命名和删除确认弹窗的浮动窗口外壳。
 *
 * <p>蓝图文件操作状态仍保留在 {@link BlueprintPanel} 中；本类仅通过共享的 RTS 浮动窗口框架
 * 暴露该状态，使其能够与设置、指南、存储及蓝图控制窗口正常叠放管理。
 */
public final class BlueprintNameWindowPanel extends RtsWindowPanel {
    private static final int DEFAULT_W = BlueprintWindowLayout.NAME_W;
    private static final int DEFAULT_H = BlueprintWindowLayout.NAME_H;
    private static final int MIN_W = 300;
    private static final int MIN_H = 122;
    private final com.rtsforeman.legacy.ui.screen.ImeFocusBridge imeBridge = new com.rtsforeman.legacy.ui.screen.ImeFocusBridge();

    public void releaseImeFocus() {
        BlueprintPanel.finishDeleteDialog(false);
        imeBridge.release();
    }

    @Override
    public void init(BuilderScreen screen, ClientRtsController controller) {
        super.init(screen, controller);
    }

    public void syncWithBlueprintState() {
        boolean deleting = BlueprintPanel.pendingDeleteFileName() != null;
        if (deleting || BlueprintUiStateAdapter.snapshot().nameWindowOpen) {
            if (!isOpen()) {
                setOpen(true);
                markBroughtToFront();
            }
            imeBridge.setActive(!deleting);
        } else if (isOpen()) {
            setOpen(false);
            imeBridge.release();
        } else {
            imeBridge.setActive(false);
        }
    }

    @Override
    protected void renderContent(LegacyGuiGraphics g, int mouseX, int mouseY, float partialTick) {
        String fileName = BlueprintPanel.pendingDeleteFileName();
        if (fileName != null) {
            BlueprintNameDialog.renderDeleteContent(g,
                    net.minecraft.client.Minecraft.getMinecraft().fontRenderer, contentX(), contentY(),
                    contentWidth(), contentHeight(), mouseX, mouseY, fileName);
            return;
        }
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
        boolean deleting = BlueprintPanel.pendingDeleteFileName() != null;
        if (button != 0 || (!deleting && !BlueprintUiStateAdapter.snapshot().nameWindowOpen)) {
            return;
        }
        BlueprintNameDialog.ClickResult click = BlueprintNameDialog.clickContent(
                mouseX, mouseY, contentX(), contentY(), contentWidth(), contentHeight());
        if (deleting) {
            if (click != BlueprintNameDialog.ClickResult.NONE) {
                BlueprintPanel.finishDeleteDialog(click == BlueprintNameDialog.ClickResult.CONFIRM);
                setOpen(false);
            }
            return;
        }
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
        // 删除只能显式点确认；Esc 由窗口框架关闭。
        if (BlueprintPanel.pendingDeleteFileName() != null) return true;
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
        if (BlueprintPanel.pendingDeleteFileName() != null || Character.isISOControl(codePoint)) {
            return true;
        }
        return BlueprintUiStateAdapter.dispatch(BlueprintUiAction.text(
                BlueprintUiAction.Type.APPEND_NAME_CHAR, Character.toString(codePoint)), controller);
    }

    @Override
    protected void onClose() {
        releaseImeFocus();
        if (BlueprintUiStateAdapter.snapshot().nameWindowOpen) {
            BlueprintUiStateAdapter.dispatch(BlueprintUiAction.simple(
                    BlueprintUiAction.Type.CANCEL_NAME), controller);
        }
    }

    @Override
    protected IChatComponent getTitle() {
        if (BlueprintPanel.pendingDeleteFileName() != null) {
            return new ChatComponentTranslation("screen.rtsbuilding.blueprints.delete_confirm_title");
        }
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
