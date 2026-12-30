package com.skinmenu.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;

final class RejoinConfirmScreen extends OverlayScreen {
    private static final int COLOR_SUBHEADING = 0xFFA0A0A0;

    private final ServerData server;
    private final Component subheading = Component.translatable("skinmenu.rejoin.description");
    private List<FormattedCharSequence> subheadingLines = List.of();

    private int cardX;
    private int cardY;
    private int cardW;
    private int cardH;
    private int innerX;
    private int innerW;
    private int titleY;
    private int subheadingY;

    RejoinConfirmScreen(SkinMenuScreen parent, ServerData server) {
        super(parent, Component.translatable("skinmenu.rejoin.confirm"));
        this.server = server;
    }

    @Override
    protected void init() {
        clearWidgets();

        int maxCardW = Math.max(80, Math.min(260, this.width - 24));
        int desiredW = Math.max(this.font.width(this.title), this.font.width(this.subheading)) + PAD * 2 + 8;
        this.cardW = Math.min(maxCardW, Math.max(Math.min(180, maxCardW), desiredW));
        this.innerW = this.cardW - PAD * 2;

        this.subheadingLines = this.font.split(this.subheading, this.innerW);
        int titleH = this.font.lineHeight;
        int subH = Math.max(1, this.subheadingLines.size()) * this.font.lineHeight;
        this.cardH = PAD + titleH + 4 + subH + 10 + BUTTON_H + PAD;
        this.cardX = (this.width - this.cardW) / 2;
        this.cardY = Math.max(12, (this.height - this.cardH) / 2);
        this.innerX = this.cardX + PAD;
        this.titleY = this.cardY + PAD;
        this.subheadingY = this.titleY + titleH + 4;

        int btnY = this.subheadingY + subH + 10;
        int leftW = (this.innerW - BUTTON_GAP) / 2;
        int rightW = this.innerW - leftW - BUTTON_GAP;

        addRenderableWidget(Button.builder(CommonComponents.GUI_YES, btn -> rejoin())
                .bounds(this.innerX, btnY, leftW, BUTTON_H)
                .build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_NO, btn -> onClose())
                .bounds(this.innerX + leftW + BUTTON_GAP, btnY, rightW, BUTTON_H)
                .build());
    }

    private void rejoin() {
        Minecraft mc = this.minecraft;
        if (mc == null || this.server == null || this.server.ip == null || !ServerAddress.isValidAddress(this.server.ip)) {
            onClose();
            return;
        }
        ServerAddress address = ServerAddress.parseString(this.server.ip);
        Screen multiplayerParent = new JoinMultiplayerScreen(new TitleScreen());
        if (mc.level != null) {
            mc.level.disconnect(ClientLevel.DEFAULT_QUIT_MESSAGE);
        }
        mc.disconnect(multiplayerParent, false);
        ConnectScreen.startConnecting(multiplayerParent, mc, address, this.server, false, null);
    }

    @Override
    public Component getNarrationMessage() {
        return this.title.copy().append(" ").append(this.subheading);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        drawCard(graphics, this.cardX, this.cardY, this.cardW, this.cardH);
        int centerX = this.cardX + this.cardW / 2;
        graphics.centeredText(this.font, this.title, centerX, this.titleY, COLOR_WHITE);
        int y = this.subheadingY;
        for (FormattedCharSequence line : this.subheadingLines) {
            graphics.centeredText(this.font, line, centerX, y, COLOR_SUBHEADING);
            y += this.font.lineHeight;
        }
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }
}
