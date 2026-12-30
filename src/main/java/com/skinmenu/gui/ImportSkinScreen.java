package com.skinmenu.gui;

import com.mojang.blaze3d.platform.InputConstants;
import com.skinmenu.SkinMenuClient;
import com.skinmenu.api.MinecraftServicesClient;
import com.skinmenu.api.MinecraftServicesClient.ResolvedSkin;
import com.skinmenu.storage.SkinEntry;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

final class ImportSkinScreen extends OverlayScreen {
    private enum Mode {
        CHOOSER,
        LINK,
        USERNAME
    }

    private Mode mode = Mode.CHOOSER;
    private boolean busy;
    private boolean closed;
    private String draftValue = "";
    private Component statusMessage = Component.empty();
    private Component cachedStatusMessage;
    private int cachedStatusWidth = -1;
    private List<FormattedCharSequence> statusLines = List.of();
    private int statusColor = COLOR_LABEL;

    private EditBox inputBox;
    private Button submitButton;
    private Button backButton;

    // Card bounds and label positions
    private int cardX;
    private int cardY;
    private int cardW;
    private int baseCardH;
    private int innerX;
    private int innerW;
    private int titleY;
    private int statusY;

    ImportSkinScreen(SkinMenuScreen parent) {
        super(parent, Component.translatable("skinmenu.import.title"));
    }

    @Override
    protected void init() {
        this.closed = false;
        clearWidgets();
        this.inputBox = null;
        this.submitButton = null;
        this.backButton = null;

        int centerX = this.width / 2;
        int labelH = this.font.lineHeight;

        if (this.mode == Mode.CHOOSER) {
            this.cardW = Math.min(200, this.width - 24);
            this.innerW = this.cardW - PAD * 2;
            int buttonsBlockH = BUTTON_H * 3 + BUTTON_GAP * 2;
            this.baseCardH = PAD + labelH + 8 + buttonsBlockH + 8 + BUTTON_H + PAD;
            this.cardX = centerX - this.cardW / 2;
            this.cardY = Math.max(12, (this.height - this.baseCardH) / 2);
            this.innerX = this.cardX + PAD;

            this.titleY = this.cardY + PAD;
            int y = this.titleY + labelH + 8;

            addRenderableWidget(Button.builder(Component.translatable("skinmenu.import.png"), btn -> {
                        if (this.minecraft != null) {
                            this.minecraft.gui.setScreen(this.parent);
                            this.parent.openImportDialog();
                        }
                    })
                    .bounds(this.innerX, y, this.innerW, BUTTON_H)
                    .tooltip(Tooltip.create(Component.translatable("skinmenu.import.png.tooltip")))
                    .build());
            y += BUTTON_H + BUTTON_GAP;

            addRenderableWidget(Button.builder(Component.translatable("skinmenu.import.link"), btn -> switchMode(Mode.LINK))
                    .bounds(this.innerX, y, this.innerW, BUTTON_H)
                    .tooltip(Tooltip.create(Component.translatable("skinmenu.import.link.tooltip")))
                    .build());
            y += BUTTON_H + BUTTON_GAP;

            addRenderableWidget(Button.builder(Component.translatable("skinmenu.import.username"), btn -> switchMode(Mode.USERNAME))
                    .bounds(this.innerX, y, this.innerW, BUTTON_H)
                    .tooltip(Tooltip.create(Component.translatable("skinmenu.import.username.tooltip")))
                    .build());
            y += BUTTON_H + 8;

            int cancelW = Math.min(100, this.innerW);
            addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL.copy().withStyle(ChatFormatting.RED), btn -> onClose())
                    .bounds(centerX - cancelW / 2, y, cancelW, BUTTON_H)
                    .build());
            return;
        }

        boolean isUsername = this.mode == Mode.USERNAME;
        this.cardW = isUsername ? Math.min(220, this.width - 24) : Math.min(260, this.width - 24);
        this.innerW = this.cardW - PAD * 2;
        this.baseCardH = PAD + labelH + 8 + BUTTON_H + 6 + BUTTON_H + PAD;
        this.cardX = centerX - this.cardW / 2;
        this.cardY = Math.max(12, (this.height - this.baseCardH) / 2);
        this.innerX = this.cardX + PAD;

        this.titleY = this.cardY + PAD;
        int boxY = this.titleY + labelH + 8;

        this.inputBox = new EditBox(this.font, this.innerX, boxY, this.innerW, BUTTON_H, Component.empty());
        this.inputBox.setMaxLength(isUsername ? 16 : 512);
        this.inputBox.setHint(Component.translatable(isUsername ? "skinmenu.import.username.hint" : "skinmenu.import.link.hint"));
        this.inputBox.setValue(this.draftValue);
        this.inputBox.setResponder(val -> this.draftValue = val);
        addRenderableWidget(this.inputBox);
        setInitialFocus(this.inputBox);

        int btnY = boxY + BUTTON_H + 6;
        int leftW = (this.innerW - BUTTON_GAP) / 2;
        int rightW = this.innerW - leftW - BUTTON_GAP;

        this.submitButton = addRenderableWidget(Button.builder(Component.translatable("skinmenu.import.confirm"), btn -> submitInput())
                .bounds(this.innerX, btnY, leftW, BUTTON_H)
                .tooltip(Tooltip.create(Component.translatable(
                        isUsername ? "skinmenu.import.confirm.username.tooltip" : "skinmenu.import.confirm.link.tooltip"
                )))
                .build());
        this.backButton = addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, btn -> {
                    if (!this.busy) {
                        switchMode(Mode.CHOOSER);
                    }
                })
                .bounds(this.innerX + leftW + BUTTON_GAP, btnY, rightW, BUTTON_H)
                .build());
        this.statusY = btnY + BUTTON_H + 6;
        updateInputState();
    }

    private void switchMode(Mode next) {
        this.mode = next;
        this.draftValue = "";
        this.statusMessage = Component.empty();
        init();
    }

    private void updateInputState() {
        if (this.inputBox != null) {
            this.inputBox.active = !this.busy;
        }
        if (this.submitButton != null) {
            this.submitButton.active = !this.busy;
        }
        if (this.backButton != null) {
            this.backButton.active = !this.busy;
        }
    }

    private void submitInput() {
        if (this.busy || this.inputBox == null) {
            return;
        }
        String raw = this.inputBox.getValue() == null ? "" : this.inputBox.getValue().trim();
        this.busy = true;
        this.statusColor = COLOR_LABEL;
        this.statusMessage = Component.translatable(
                this.mode == Mode.USERNAME ? "skinmenu.import.status.fetching" : "skinmenu.import.status.downloading"
        );
        updateInputState();

        CompletableFuture<ResolvedSkin> fetchFuture = this.mode == Mode.USERNAME
                ? SkinMenuClient.services().fetchSkinByUsername(raw)
                : SkinMenuClient.services().downloadSkinFromUrl(raw);

        fetchFuture.thenApplyAsync(resolved -> {
            try {
                SkinEntry saved = SkinMenuClient.library().saveBytes(
                        resolved.pngBytes(),
                        resolved.name(),
                        resolved.variant(),
                        resolved.sourceUrl()
                );
                if (resolved.sourceUrl() != null) {
                    SkinMenuClient.cache().removeByUrl(resolved.sourceUrl());
                }
                return new SavedResult(saved, resolved.pngBytes());
            } catch (IOException e) {
                throw new CompletionException(e);
            }
        }).whenComplete((result, error) -> {
            if (this.minecraft == null) {
                return;
            }
            this.minecraft.execute(() -> {
                this.busy = false;
                if (error != null || result == null) {
                    Throwable cause = error != null ? MinecraftServicesClient.unwrapCause(error) : null;
                    String msg = (cause != null && cause.getMessage() != null && !cause.getMessage().isBlank())
                            ? cause.getMessage()
                            : "Failed to import skin.";
                    if (!this.closed) {
                        this.statusMessage = Component.literal(msg);
                        this.statusColor = COLOR_ERROR;
                        updateInputState();
                    }
                    return;
                }

                if (!this.closed) {
                    this.minecraft.gui.setScreen(this.parent);
                    this.parent.onExternalSkinImported(result.entry(), result.pngBytes());
                }
            });
        });
    }

    private record SavedResult(SkinEntry entry, byte[] pngBytes) {
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (this.mode != Mode.CHOOSER && !this.busy) {
            if (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER) {
                submitInput();
                return true;
            }
            if (event.key() == InputConstants.KEY_ESCAPE) {
                switchMode(Mode.CHOOSER);
                return true;
            }
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return !this.busy && this.mode == Mode.CHOOSER;
    }

    @Override
    public void onClose() {
        if (this.busy) {
            return;
        }
        super.onClose();
    }

    @Override
    public void removed() {
        this.closed = true;
        super.removed();
    }

    private List<FormattedCharSequence> getStatusLines() {
        if (!this.statusMessage.equals(this.cachedStatusMessage) || this.innerW != this.cachedStatusWidth) {
            this.cachedStatusMessage = this.statusMessage;
            this.cachedStatusWidth = this.innerW;
            this.statusLines = this.statusMessage.getString().isEmpty()
                    ? List.of()
                    : this.font.split(this.statusMessage, this.innerW);
        }
        return this.statusLines;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        boolean showStatus = this.mode != Mode.CHOOSER && !this.statusMessage.getString().isEmpty();
        List<FormattedCharSequence> lines = showStatus ? getStatusLines() : List.of();
        int extraStatusH = 0;
        if (showStatus) {
            int lineCount = Math.max(1, lines.size());
            extraStatusH = 6 + lineCount * this.font.lineHeight;
        }
        int drawCardH = this.baseCardH + extraStatusH;

        drawCard(graphics, this.cardX, this.cardY, this.cardW, drawCardH);

        Component heading = switch (this.mode) {
            case CHOOSER -> Component.translatable("skinmenu.import.title");
            case LINK -> Component.translatable("skinmenu.import.link");
            case USERNAME -> Component.translatable("skinmenu.import.username");
        };
        graphics.centeredText(this.font, heading, this.cardX + this.cardW / 2, this.titleY, COLOR_WHITE);

        super.extractRenderState(graphics, mouseX, mouseY, partialTick);

        if (showStatus) {
            int centerX = this.cardX + this.cardW / 2;
            int y = this.statusY;
            for (FormattedCharSequence line : lines) {
                graphics.centeredText(this.font, line, centerX, y, this.statusColor);
                y += this.font.lineHeight;
            }
        }
    }
}
