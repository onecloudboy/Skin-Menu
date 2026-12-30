package com.skinmenu.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ActiveTextCollector;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

public final class SkinCustomizationButton extends Button {
    private static final int ICON_W = 10;
    private static final int ICON_H = 14;
    private static final int ICON_PAD_X = 5;
    private static final int ICON_TEXT_GAP = 3;

    public SkinCustomizationButton(int width, int height, Component message, OnPress onPress) {
        super(0, 0, width, height, message, onPress, DEFAULT_NARRATION);
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        extractDefaultSprite(graphics);
        Identifier icon = PreviewIcons.buttonIcon();
        if (icon != null) {
            int iconX = getX() + ICON_PAD_X;
            int iconY = getY() + (getHeight() - ICON_H) / 2;
            graphics.blit(
                    RenderPipelines.GUI_TEXTURED,
                    icon,
                    iconX,
                    iconY,
                    0.0f,
                    0.0f,
                    ICON_W,
                    ICON_H,
                    ICON_W,
                    ICON_H
            );
        }
        ActiveTextCollector textCollector = graphics.textRendererForWidget(
                this, GuiGraphicsExtractor.HoveredTextEffects.NONE
        );
        extractLabel(textCollector, icon != null);
    }

    private void extractLabel(ActiveTextCollector textCollector, boolean hasIcon) {
        if (!hasIcon) {
            extractDefaultLabel(textCollector);
            return;
        }
        int leftReserved = ICON_PAD_X + ICON_W + ICON_TEXT_GAP;
        int textW = Minecraft.getInstance().font.width(getMessage());
        if (textW <= getWidth() - leftReserved * 2) {
            extractDefaultLabel(textCollector);
            return;
        }
        int minX = getX() + leftReserved;
        int maxX = getX() + getWidth() - 4;
        textCollector.acceptScrollingWithDefaultCenter(getMessage(), minX, maxX, getY(), getY() + getHeight());
    }
}
