package com.skinmenu.gui;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

final class DeleteSkinConfirmScreen extends OverlayScreen {
    private final Component message;
    private final Runnable onConfirm;

    private int cardX;
    private int cardY;
    private int cardW;
    private int cardH;
    private int innerX;
    private int innerW;
    private int messageY;

    DeleteSkinConfirmScreen(SkinMenuScreen parent, String skinName, Runnable onConfirm) {
        super(parent, Component.empty());
        this.message = Component.translatable("skinmenu.skin.delete.confirm", skinName);
        this.onConfirm = onConfirm;
    }

    @Override
    protected void init() {
        clearWidgets();

        int maxCardW = Math.max(80, Math.min(260, this.width - 24));
        int desiredW = this.font.width(this.message) + PAD * 2 + 8;
        this.cardW = Math.min(maxCardW, Math.max(Math.min(180, maxCardW), desiredW));
        this.innerW = this.cardW - PAD * 2;

        int lineCount = Math.max(1, this.font.split(this.message, this.innerW).size());
        int msgH = lineCount * this.font.lineHeight;
        this.cardH = PAD + msgH + 10 + BUTTON_H + PAD;
        this.cardX = (this.width - this.cardW) / 2;
        this.cardY = Math.max(12, (this.height - this.cardH) / 2);
        this.innerX = this.cardX + PAD;
        this.messageY = this.cardY + PAD;

        int btnY = this.messageY + msgH + 10;
        int leftW = (this.innerW - BUTTON_GAP) / 2;
        int rightW = this.innerW - leftW - BUTTON_GAP;

        addRenderableWidget(Button.builder(
                        Component.translatable("skinmenu.skin.delete").withStyle(ChatFormatting.RED),
                        btn -> {
                            this.onConfirm.run();
                            if (this.minecraft != null) {
                                this.minecraft.gui.setScreen(this.parent);
                            }
                        }
                )
                .bounds(this.innerX, btnY, leftW, BUTTON_H)
                .build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, btn -> onClose())
                .bounds(this.innerX + leftW + BUTTON_GAP, btnY, rightW, BUTTON_H)
                .build());
    }

    @Override
    public Component getNarrationMessage() {
        return this.message;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        drawCard(graphics, this.cardX, this.cardY, this.cardW, this.cardH);
        String text = this.message.getString();
        if (this.font.width(text) <= this.innerW) {
            graphics.centeredText(this.font, text, this.cardX + this.cardW / 2, this.messageY, COLOR_WHITE);
        } else {
            graphics.textWithWordWrap(this.font, this.message, this.innerX, this.messageY, this.innerW, COLOR_WHITE, false);
        }
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }
}
