package com.skinmenu.gui;

import com.mojang.blaze3d.platform.NativeImage;
import com.skinmenu.SkinMenuClient;
import com.skinmenu.texture.SkinImageUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

final class PreviewIcons {
    private static final Identifier ELYTRA_ITEM_TEXTURE = Identifier.withDefaultNamespace("textures/item/elytra.png");
    private static final Identifier BUTTON_SPRITE_TEXTURE = Identifier.withDefaultNamespace("textures/gui/sprites/widget/button.png");
    private static final Identifier PLAY_ID = Identifier.fromNamespaceAndPath(SkinMenuClient.MOD_ID, "gui/preview_play");
    private static final Identifier PAUSE_ID = Identifier.fromNamespaceAndPath(SkinMenuClient.MOD_ID, "gui/preview_pause");
    private static final Identifier FLIP_ID = Identifier.fromNamespaceAndPath(SkinMenuClient.MOD_ID, "gui/preview_flip");
    private static final Identifier USER_ID = Identifier.fromNamespaceAndPath(SkinMenuClient.MOD_ID, "gui/preview_user");
    private static final Identifier BUTTON_ICON_ID = Identifier.fromNamespaceAndPath(SkinMenuClient.MOD_ID, "gui/skin_customization_icon");
    private static final Identifier ELYTRA_SILHOUETTE_ID = Identifier.fromNamespaceAndPath(SkinMenuClient.MOD_ID, "gui/preview_elytra");

    private static final int ELYTRA_ICON_SIZE = 12;
    private static final int MAX_ELYTRA_TEXTURE_BYTES = 1024 * 1024;
    private static final int MAX_BUTTON_TEXTURE_BYTES = 1024 * 1024;
    private static final int MAX_RESOURCE_ICON_DIMENSION = 1024;
    private static final int DEFAULT_BUTTON_BORDER_COLOR = 0xFF000000;

    private static boolean bundledLoaded;
    private static boolean playAvailable;
    private static boolean pauseAvailable;
    private static boolean flipAvailable;
    private static boolean userAvailable;
    private static boolean buttonIconLoaded;
    private static boolean buttonIconAvailable;

    private static boolean elytraAvailable;
    private static byte[] cachedElytraBytes;
    private static byte[] cachedButtonBytes;
    private static int cachedButtonBorderColor = DEFAULT_BUTTON_BORDER_COLOR;

    private PreviewIcons() {
    }

    static void ensureLoaded() {
        if (!bundledLoaded) {
            bundledLoaded = true;
            playAvailable = registerBundledIcon(PLAY_ID, "preview_play.png");
            pauseAvailable = registerBundledIcon(PAUSE_ID, "preview_pause.png");
            flipAvailable = registerBundledIcon(FLIP_ID, "preview_flip.png");
            userAvailable = registerBundledIcon(USER_ID, "preview_user.png");
        }
        refreshElytraSilhouette();
    }

    static Identifier playIcon() {
        return playAvailable ? PLAY_ID : null;
    }

    static Identifier pauseIcon() {
        return pauseAvailable ? PAUSE_ID : null;
    }

    static Identifier flipIcon() {
        return flipAvailable ? FLIP_ID : null;
    }

    static Identifier refreshIcon() {
        return flipIcon();
    }

    static Identifier userIcon() {
        return userAvailable ? USER_ID : null;
    }

    static Identifier buttonIcon() {
        if (!buttonIconLoaded) {
            buttonIconLoaded = true;
            buttonIconAvailable = registerBundledIcon(BUTTON_ICON_ID, "skin_customization_icon.png");
        }
        return buttonIconAvailable ? BUTTON_ICON_ID : null;
    }

    static int refreshButtonBorderColor() {
        Optional<Resource> resource = Minecraft.getInstance().getResourceManager().getResource(BUTTON_SPRITE_TEXTURE);
        if (resource.isEmpty()) {
            cachedButtonBytes = null;
            cachedButtonBorderColor = DEFAULT_BUTTON_BORDER_COLOR;
            return cachedButtonBorderColor;
        }

        byte[] rawBytes;
        try (InputStream stream = resource.get().open()) {
            rawBytes = stream.readNBytes(MAX_BUTTON_TEXTURE_BYTES + 1);
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Failed to read button sprite texture", e);
            cachedButtonBytes = null;
            cachedButtonBorderColor = DEFAULT_BUTTON_BORDER_COLOR;
            return cachedButtonBorderColor;
        }
        if (rawBytes.length > MAX_BUTTON_TEXTURE_BYTES) {
            SkinMenuClient.LOGGER.warn("Skipping oversized button sprite texture ({} bytes+)", MAX_BUTTON_TEXTURE_BYTES);
            cachedButtonBytes = null;
            cachedButtonBorderColor = DEFAULT_BUTTON_BORDER_COLOR;
            return cachedButtonBorderColor;
        }

        if (cachedButtonBytes != null && Arrays.equals(rawBytes, cachedButtonBytes)) {
            return cachedButtonBorderColor;
        }

        try {
            SkinImageUtils.validatePngIhdr(rawBytes, MAX_RESOURCE_ICON_DIMENSION, MAX_RESOURCE_ICON_DIMENSION);
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Skipping invalid button sprite texture: {}", e.getMessage());
            cachedButtonBytes = null;
            cachedButtonBorderColor = DEFAULT_BUTTON_BORDER_COLOR;
            return cachedButtonBorderColor;
        }

        try (NativeImage image = NativeImage.read(rawBytes)) {
            cachedButtonBorderColor = sampleEdgeBorderColor(image);
            cachedButtonBytes = rawBytes;
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Failed to decode button sprite texture", e);
            cachedButtonBytes = null;
            cachedButtonBorderColor = DEFAULT_BUTTON_BORDER_COLOR;
        }
        return cachedButtonBorderColor;
    }

    private static int sampleEdgeBorderColor(NativeImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        if (w < 3 || h < 3) {
            return DEFAULT_BUTTON_BORDER_COLOR;
        }
        Map<Integer, Integer> counts = new HashMap<>();
        int bestColor = DEFAULT_BUTTON_BORDER_COLOR;
        int bestCount = 0;

        for (int x = 1; x < w - 1; x++) {
            int top = image.getPixel(x, 0);
            if ((top >>> 24) == 0xFF) {
                int c = counts.merge(top, 1, Integer::sum);
                if (c > bestCount) {
                    bestCount = c;
                    bestColor = top;
                }
            }
            int bottom = image.getPixel(x, h - 1);
            if ((bottom >>> 24) == 0xFF) {
                int c = counts.merge(bottom, 1, Integer::sum);
                if (c > bestCount) {
                    bestCount = c;
                    bestColor = bottom;
                }
            }
        }
        for (int y = 1; y < h - 1; y++) {
            int left = image.getPixel(0, y);
            if ((left >>> 24) == 0xFF) {
                int c = counts.merge(left, 1, Integer::sum);
                if (c > bestCount) {
                    bestCount = c;
                    bestColor = left;
                }
            }
            int right = image.getPixel(w - 1, y);
            if ((right >>> 24) == 0xFF) {
                int c = counts.merge(right, 1, Integer::sum);
                if (c > bestCount) {
                    bestCount = c;
                    bestColor = right;
                }
            }
        }
        return bestCount > 0 ? bestColor : DEFAULT_BUTTON_BORDER_COLOR;
    }

    static Identifier elytraIcon() {
        return elytraAvailable ? ELYTRA_SILHOUETTE_ID : null;
    }

    private static boolean registerBundledIcon(Identifier id, String fileName) {
        String resourcePath = "/assets/" + SkinMenuClient.MOD_ID + "/textures/gui/" + fileName;
        try (InputStream stream = PreviewIcons.class.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                SkinMenuClient.LOGGER.warn("Missing bundled preview icon: {}", resourcePath);
                return false;
            }
            NativeImage image = NativeImage.read(stream);
            DynamicTexture texture = new DynamicTexture(() -> id.toString(), image);
            Minecraft.getInstance().getTextureManager().register(id, texture);
            return true;
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Failed to load bundled preview icon: {}", resourcePath, e);
            return false;
        }
    }

    private static void refreshElytraSilhouette() {
        Optional<Resource> resource = Minecraft.getInstance().getResourceManager().getResource(ELYTRA_ITEM_TEXTURE);
        if (resource.isEmpty()) {
            SkinMenuClient.LOGGER.warn("Missing built-in elytra item texture: {}", ELYTRA_ITEM_TEXTURE);
            clearElytraSilhouette();
            return;
        }

        byte[] rawBytes;
        try (InputStream stream = resource.get().open()) {
            rawBytes = stream.readNBytes(MAX_ELYTRA_TEXTURE_BYTES + 1);
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Failed to read built-in elytra item texture", e);
            clearElytraSilhouette();
            return;
        }
        if (rawBytes.length > MAX_ELYTRA_TEXTURE_BYTES) {
            SkinMenuClient.LOGGER.warn("Skipping oversized built-in elytra item texture ({} bytes+)", MAX_ELYTRA_TEXTURE_BYTES);
            clearElytraSilhouette();
            return;
        }

        if (elytraAvailable && Arrays.equals(rawBytes, cachedElytraBytes)) {
            return;
        }

        try {
            SkinImageUtils.validatePngIhdr(rawBytes, MAX_RESOURCE_ICON_DIMENSION, MAX_RESOURCE_ICON_DIMENSION);
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Skipping invalid built-in elytra item texture: {}", e.getMessage());
            clearElytraSilhouette();
            return;
        }

        try (NativeImage source = NativeImage.read(rawBytes)) {
            NativeImage silhouette = downsampleToWhiteSilhouette(source, ELYTRA_ICON_SIZE, ELYTRA_ICON_SIZE);
            if (silhouette == null) {
                SkinMenuClient.LOGGER.warn("Skipping empty built-in elytra item texture");
                clearElytraSilhouette();
                return;
            }
            DynamicTexture texture;
            try {
                texture = new DynamicTexture(() -> ELYTRA_SILHOUETTE_ID.toString(), silhouette);
            } catch (Throwable t) {
                silhouette.close();
                throw t;
            }
            try {
                Minecraft.getInstance().getTextureManager().register(ELYTRA_SILHOUETTE_ID, texture);
            } catch (Throwable t) {
                texture.close();
                throw t;
            }
            cachedElytraBytes = rawBytes;
            elytraAvailable = true;
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Failed to decode built-in elytra item texture", e);
            clearElytraSilhouette();
        }
    }

    private static void clearElytraSilhouette() {
        cachedElytraBytes = null;
        if (elytraAvailable) {
            elytraAvailable = false;
            Minecraft.getInstance().getTextureManager().release(ELYTRA_SILHOUETTE_ID);
        }
    }

    private static NativeImage downsampleToWhiteSilhouette(NativeImage source, int targetW, int targetH) {
        int srcW = source.getWidth();
        int srcH = source.getHeight();
        if (srcW <= 0 || srcH <= 0) {
            return null;
        }
        NativeImage out = new NativeImage(targetW, targetH, true);
        for (int y = 0; y < targetH; y++) {
            int y0 = y * srcH;
            int y1 = (y + 1) * srcH;
            int syStart = y0 / targetH;
            int syEnd = (y1 - 1) / targetH;
            for (int x = 0; x < targetW; x++) {
                int x0 = x * srcW;
                int x1 = (x + 1) * srcW;
                int sxStart = x0 / targetW;
                int sxEnd = (x1 - 1) / targetW;

                long alphaSum = 0L;
                long weightSum = 0L;
                for (int sy = syStart; sy <= syEnd; sy++) {
                    int wy = Math.min(y1, (sy + 1) * targetH) - Math.max(y0, sy * targetH);
                    for (int sx = sxStart; sx <= sxEnd; sx++) {
                        int wx = Math.min(x1, (sx + 1) * targetW) - Math.max(x0, sx * targetW);
                        long weight = (long) wx * wy;
                        int alpha = (source.getPixel(sx, sy) >>> 24) & 0xFF;
                        alphaSum += alpha * weight;
                        weightSum += weight;
                    }
                }
                out.setPixel(x, y, alphaSum > (weightSum * 255L) / 2L ? 0xFFFFFFFF : 0x00000000);
            }
        }
        return out;
    }
}
