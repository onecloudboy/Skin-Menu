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
    private static final float PASTEL_SATURATION = 0.55f;
    private static final long RAINBOW_CYCLE_NANOS = 2_400_000_000L;

    // Clockwise 1px outline around the 10x14 logo silhouette (rounded outer corners).
    private static final int[] OUTLINE_X = {
            0, 1, 2, 3, 4, 5, 6, 7, 8, 9,
            10, 10, 10, 10, 10, 10,
            9, 9, 9, 9, 9,
            8, 8, 8,
            7, 6, 5, 4, 3, 2,
            1, 1, 1,
            0,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1
    };
    private static final int[] OUTLINE_Y = {
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            0, 1, 2, 3, 4, 5,
            6, 7, 8, 9, 10,
            11, 12, 13,
            14, 14, 14, 14, 14, 14,
            13, 12, 11,
            11,
            10, 9, 8, 7, 6, 5, 4, 3, 2, 1, 0
    };

    private final int borderColor;

    public SkinCustomizationButton(int width, int height, Component message, OnPress onPress) {
        super(0, 0, width, height, message, onPress, DEFAULT_NARRATION);
        this.borderColor = PreviewIcons.refreshButtonBorderColor();
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        extractDefaultSprite(graphics);
        Identifier icon = PreviewIcons.buttonIcon();
        if (icon != null) {
            int iconX = getX() + ICON_PAD_X;
            int iconY = getY() + (getHeight() - ICON_H) / 2;
            drawOutline(graphics, iconX, iconY, isHoveredOrFocused(), this.borderColor);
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

    private static void drawOutline(GuiGraphicsExtractor graphics, int iconX, int iconY, boolean rainbow, int borderColor) {
        int count = OUTLINE_X.length;
        if (!rainbow) {
            for (int i = 0; i < count; i++) {
                int px = iconX + OUTLINE_X[i];
                int py = iconY + OUTLINE_Y[i];
                graphics.fill(px, py, px + 1, py + 1, borderColor);
            }
            return;
        }
        float phase = (System.nanoTime() % RAINBOW_CYCLE_NANOS) / (float) RAINBOW_CYCLE_NANOS;
        for (int i = 0; i < count; i++) {
            float hue = phase - (i / (float) count);
            hue -= (float) Math.floor(hue);
            int px = iconX + OUTLINE_X[i];
            int py = iconY + OUTLINE_Y[i];
            graphics.fill(px, py, px + 1, py + 1, pastelRainbowArgb(hue));
        }
    }

    private static int pastelRainbowArgb(float hue) {
        float h = hue * 6.0f;
        int sector = (int) h % 6;
        float f = h - (int) h;
        float p = 1.0f - PASTEL_SATURATION;
        float q = 1.0f - f * PASTEL_SATURATION;
        float t = 1.0f - (1.0f - f) * PASTEL_SATURATION;
        float r;
        float g;
        float b;
        switch (sector) {
            case 0 -> { r = 1.0f; g = t; b = p; }
            case 1 -> { r = q; g = 1.0f; b = p; }
            case 2 -> { r = p; g = 1.0f; b = t; }
            case 3 -> { r = p; g = q; b = 1.0f; }
            case 4 -> { r = t; g = p; b = 1.0f; }
            default -> { r = 1.0f; g = p; b = q; }
        }
        return 0xFF000000 | (Math.round(r * 255.0f) << 16) | (Math.round(g * 255.0f) << 8) | Math.round(b * 255.0f);
    }

    private void extractLabel(ActiveTextCollector textCollector, boolean hasIcon) {
        if (!hasIcon) {
            extractDefaultLabel(textCollector);
            return;
        }
        int leftReserved = ICON_PAD_X + ICON_W + 1 + ICON_TEXT_GAP;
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
