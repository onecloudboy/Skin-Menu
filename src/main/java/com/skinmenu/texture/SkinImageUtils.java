package com.skinmenu.texture;

import com.mojang.blaze3d.platform.NativeImage;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class SkinImageUtils {
    private static final byte[] PNG_SIGNATURE = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    private SkinImageUtils() {
    }

    private static final int PNG_IHDR_MIN_BYTES = 24;
    private static final int PNG_IHDR_LENGTH = 13;

    public static boolean hasPngHeader(byte[] bytes) {
        if (bytes == null || bytes.length < PNG_SIGNATURE.length) {
            return false;
        }
        for (int i = 0; i < PNG_SIGNATURE.length; i++) {
            if (bytes[i] != PNG_SIGNATURE[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Reads and validates the PNG IHDR dimensions without decompressing pixel data.
     * Requires at least 24 bytes starting with the PNG signature and an IHDR chunk.
     */
    public static int[] validatePngIhdr(byte[] bytes, int maxWidth, int maxHeight) throws IOException {
        if (!hasPngHeader(bytes)) {
            throw new IOException("File is not a valid PNG image.");
        }
        if (bytes.length < PNG_IHDR_MIN_BYTES) {
            throw new IOException("PNG file is truncated or missing IHDR header.");
        }
        long chunkLength = readUnsignedInt(bytes, 8);
        if (chunkLength != PNG_IHDR_LENGTH
                || bytes[12] != 'I'
                || bytes[13] != 'H'
                || bytes[14] != 'D'
                || bytes[15] != 'R') {
            throw new IOException("PNG file has an invalid IHDR header.");
        }
        long width = readUnsignedInt(bytes, 16);
        long height = readUnsignedInt(bytes, 20);
        if (width < 1 || height < 1 || width > maxWidth || height > maxHeight) {
            throw new IOException("PNG dimensions exceed allowed limit (" + width + "x" + height + ").");
        }
        return new int[]{(int) width, (int) height};
    }

    public static void validateSkinIhdr(byte[] bytes) throws IOException {
        if (!hasPngHeader(bytes)) {
            throw new IOException("File is not a valid PNG image.");
        }
        if (bytes.length < PNG_IHDR_MIN_BYTES) {
            throw new IOException("PNG file is truncated or missing IHDR header.");
        }
        long chunkLength = readUnsignedInt(bytes, 8);
        if (chunkLength != PNG_IHDR_LENGTH
                || bytes[12] != 'I'
                || bytes[13] != 'H'
                || bytes[14] != 'D'
                || bytes[15] != 'R') {
            throw new IOException("PNG file has an invalid IHDR header.");
        }
        long width = readUnsignedInt(bytes, 16);
        long height = readUnsignedInt(bytes, 20);
        if (width != 64 || (height != 64 && height != 32)) {
            throw new IOException("Skin must be 64x64 or 64x32 PNG (got " + width + "x" + height + ").");
        }
    }

    private static long readUnsignedInt(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFFL) << 24)
                | ((bytes[offset + 1] & 0xFFL) << 16)
                | ((bytes[offset + 2] & 0xFFL) << 8)
                | (bytes[offset + 3] & 0xFFL);
    }

    public static void validateSkinDimensions(NativeImage image) throws IOException {
        int width = image.getWidth();
        int height = image.getHeight();
        if (width != 64 || (height != 64 && height != 32)) {
            throw new IOException("Skin must be 64x64 or 64x32 PNG (got " + width + "x" + height + ").");
        }
    }

    public static String detectModelVariant(NativeImage image) {
        if (image.getWidth() != 64 || image.getHeight() != 64) {
            return "classic";
        }
        // On a 64x64 slim skin, columns 54-55 of the right arm base layer are unused and transparent.
        for (int y = 20; y < 32; y++) {
            for (int x = 54; x < 56; x++) {
                int alpha = (image.getPixel(x, y) >>> 24) & 0xFF;
                if (alpha != 0) {
                    return "classic";
                }
            }
        }
        for (int y = 16; y < 20; y++) {
            for (int x = 50; x < 52; x++) {
                int alpha = (image.getPixel(x, y) >>> 24) & 0xFF;
                if (alpha != 0) {
                    return "classic";
                }
            }
        }
        return "slim";
    }

    /**
     * Converts legacy 64x32 skins into 64x64 format and normalizes base-layer alpha to match vanilla rendering.
     * Consumes the input image (closes it if replaced with a new image).
     */
    public static NativeImage processSkinImage(NativeImage source) throws IOException {
        int width = source.getWidth();
        int height = source.getHeight();
        if (width != 64 || (height != 64 && height != 32)) {
            source.close();
            throw new IOException("Skin must be 64x64 or 64x32 PNG (got " + width + "x" + height + ").");
        }

        NativeImage image = source;
        boolean legacy = height == 32;
        if (legacy) {
            image = new NativeImage(NativeImage.Format.RGBA, 64, 64, true);
            image.copyFrom(source);
            source.close();
            image.fillRect(0, 32, 64, 32, 0);
            image.copyRect(4, 16, 16, 32, 4, 4, true, false);
            image.copyRect(8, 16, 16, 32, 4, 4, true, false);
            image.copyRect(0, 20, 24, 32, 4, 12, true, false);
            image.copyRect(4, 20, 16, 32, 4, 12, true, false);
            image.copyRect(8, 20, 8, 32, 4, 12, true, false);
            image.copyRect(12, 20, 16, 32, 4, 12, true, false);
            image.copyRect(44, 16, -8, 32, 4, 4, true, false);
            image.copyRect(48, 16, -8, 32, 4, 4, true, false);
            image.copyRect(40, 20, 0, 32, 4, 12, true, false);
            image.copyRect(44, 20, -8, 32, 4, 12, true, false);
            image.copyRect(48, 20, -16, 32, 4, 12, true, false);
            image.copyRect(52, 20, -8, 32, 4, 12, true, false);
        }

        setNoAlpha(image, 0, 0, 32, 16);
        if (legacy) {
            stripOpaqueOverlay(image, 32, 0, 64, 32);
        }
        setNoAlpha(image, 0, 16, 64, 32);
        setNoAlpha(image, 16, 48, 48, 64);
        return image;
    }

    public static String computeSkinHash(byte[] pngBytes) throws IOException {
        validateSkinIhdr(pngBytes);
        NativeImage raw = NativeImage.read(pngBytes);
        try (NativeImage processed = processSkinImage(raw)) {
            return computeSkinHash(processed);
        }
    }

    public static String computeSkinHash(NativeImage processed) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            int width = processed.getWidth();
            int height = processed.getHeight();
            updateInt(digest, width);
            updateInt(digest, height);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int pixel = processed.getPixel(x, y);
                    // Ignore RGB values of fully transparent pixels so re-encoding does not change the hash.
                    if ((pixel >>> 24) == 0) {
                        pixel = 0;
                    }
                    updateInt(digest, pixel);
                }
            }
            byte[] hash = digest.digest();
            char[] hex = new char[hash.length * 2];
            for (int i = 0; i < hash.length; i++) {
                int value = hash[i] & 0xFF;
                hex[i * 2] = HEX_DIGITS[value >>> 4];
                hex[i * 2 + 1] = HEX_DIGITS[value & 0x0F];
            }
            return new String(hex);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static void updateInt(MessageDigest digest, int value) {
        digest.update((byte) (value >>> 24));
        digest.update((byte) (value >>> 16));
        digest.update((byte) (value >>> 8));
        digest.update((byte) value);
    }

    private static void setNoAlpha(NativeImage image, int x0, int y0, int x1, int y1) {
        for (int x = x0; x < x1; x++) {
            for (int y = y0; y < y1; y++) {
                image.setPixel(x, y, image.getPixel(x, y) | 0xFF000000);
            }
        }
    }

    private static void stripOpaqueOverlay(NativeImage image, int x0, int y0, int x1, int y1) {
        for (int x = x0; x < x1; x++) {
            for (int y = y0; y < y1; y++) {
                int alpha = (image.getPixel(x, y) >>> 24) & 0xFF;
                if (alpha < 128) {
                    return;
                }
            }
        }
        for (int x = x0; x < x1; x++) {
            for (int y = y0; y < y1; y++) {
                image.setPixel(x, y, image.getPixel(x, y) & 0x00FFFFFF);
            }
        }
    }
}
