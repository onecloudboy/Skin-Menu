package com.skinmenu.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

abstract class OverlayScreen extends Screen {
    protected static final int COLOR_CARD_BG = 0xFF141414;
    protected static final int COLOR_CARD_BORDER = 0xFFA0A0A0;
    protected static final int COLOR_WHITE = 0xFFFFFFFF;
    protected static final int COLOR_LABEL = 0xFFE0E0E0;
    protected static final int COLOR_ERROR = 0xFFFF5555;

    protected static final int PAD = 10;
    protected static final int BUTTON_H = 20;
    protected static final int BUTTON_GAP = 4;

    protected final SkinMenuScreen parent;

    protected OverlayScreen(SkinMenuScreen parent, Component title) {
        super(title);
        this.parent = parent;
    }

    @Override
    protected void repositionElements() {
        if (this.parent != null && (this.parent.width != this.width || this.parent.height != this.height)) {
            this.parent.resize(this.width, this.height);
        }
        init();
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        if (this.minecraft != null && this.minecraft.level == null) {
            extractPanorama(graphics, partialTick);
        }
        // Keep vanilla MENU_BACKGROUND / INWORLD_MENU_BACKGROUND behind SkinMenuScreen, without blurring behind the pop-up.
        extractMenuBackground(graphics);
        if (this.parent != null) {
            this.parent.extractRenderState(graphics, -1, -1, partialTick);
        }
        graphics.nextStratum();
    }

    protected static void drawCard(GuiGraphicsExtractor graphics, int x, int y, int w, int h) {
        graphics.fill(x, y, x + w, y + h, COLOR_CARD_BG);
        graphics.outline(x, y, w, h, COLOR_CARD_BORDER);
    }
}
