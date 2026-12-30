package com.skinmenu.texture;

import com.mojang.blaze3d.platform.NativeImage;
import com.skinmenu.SkinMenuClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

public final class LocalSkinManager {
    private static final AtomicInteger COUNTER = new AtomicInteger();
    private static final int MAX_CAPE_DIMENSION = 512;

    private record OverrideState(
            boolean hasBody,
            ClientAsset.Texture body,
            PlayerModelType model,
            Identifier bodyTextureId,
            boolean hasCape,
            ClientAsset.Texture cape,
            Identifier capeTextureId
    ) {
        static final OverrideState EMPTY = new OverrideState(false, null, PlayerModelType.WIDE, null, false, null, null);
    }

    private record CachedOverride(OverrideState state, PlayerSkin base, PlayerSkin result) {
    }

    private final Map<String, Identifier> registeredTextures = new HashMap<>();
    private final Map<Identifier, int[]> textureSizes = new HashMap<>();
    private final Set<Identifier> pendingReleases = new HashSet<>();

    private volatile OverrideState overrideState = OverrideState.EMPTY;
    private volatile CachedOverride lastOverride;

    public static NativeImage decodeSkinImage(byte[] pngBytes) throws IOException {
        SkinImageUtils.validateSkinIhdr(pngBytes);
        NativeImage raw = NativeImage.read(pngBytes);
        return SkinImageUtils.processSkinImage(raw);
    }

    public static NativeImage decodeCapeImage(byte[] pngBytes) throws IOException {
        SkinImageUtils.validatePngIhdr(pngBytes, MAX_CAPE_DIMENSION, MAX_CAPE_DIMENSION);
        return NativeImage.read(pngBytes);
    }

    public synchronized Identifier getOrRegisterSkinTexture(String cacheKey, byte[] pngBytes) throws IOException {
        Identifier existing = this.registeredTextures.get(cacheKey);
        if (existing != null) {
            this.pendingReleases.remove(existing);
            return existing;
        }
        return registerImage(cacheKey, "skin", decodeSkinImage(pngBytes));
    }

    public synchronized Identifier getOrRegisterCapeTexture(String cacheKey, byte[] pngBytes) throws IOException {
        Identifier existing = this.registeredTextures.get(cacheKey);
        if (existing != null) {
            this.pendingReleases.remove(existing);
            return existing;
        }
        return registerImage(cacheKey, "cape", decodeCapeImage(pngBytes));
    }

    public synchronized Identifier getOrRegisterDecodedTexture(String cacheKey, String kind, NativeImage image) {
        Identifier existing = this.registeredTextures.get(cacheKey);
        if (existing != null) {
            this.pendingReleases.remove(existing);
            image.close();
            return existing;
        }
        return registerImage(cacheKey, kind, image);
    }

    public synchronized Identifier getCachedTexture(String cacheKey) {
        return this.registeredTextures.get(cacheKey);
    }

    public synchronized int[] getTextureSize(Identifier id) {
        int[] size = this.textureSizes.get(id);
        return size != null ? size : new int[]{64, 32};
    }

    private Identifier registerImage(String cacheKey, String kind, NativeImage image) {
        int idNum = COUNTER.incrementAndGet();
        Identifier id = Identifier.fromNamespaceAndPath(
                SkinMenuClient.MOD_ID,
                kind + "/" + sanitizeKey(cacheKey) + "_" + idNum
        );
        int width = image.getWidth();
        int height = image.getHeight();
        DynamicTexture texture;
        try {
            texture = new DynamicTexture(() -> id.toString(), image);
        } catch (Throwable t) {
            image.close();
            throw t;
        }
        try {
            Minecraft.getInstance().getTextureManager().register(id, texture);
        } catch (Throwable t) {
            texture.close();
            throw t;
        }
        this.registeredTextures.put(cacheKey, id);
        this.textureSizes.put(id, new int[]{width, height});
        return id;
    }

    public synchronized void releaseTexture(String cacheKey) {
        Identifier id = this.registeredTextures.remove(cacheKey);
        if (id == null) {
            return;
        }
        // Defer GPU release if this texture is currently driving the in-world local player override.
        OverrideState state = this.overrideState;
        if (id.equals(state.bodyTextureId()) || id.equals(state.capeTextureId())) {
            this.pendingReleases.add(id);
            return;
        }
        this.textureSizes.remove(id);
        Minecraft.getInstance().getTextureManager().release(id);
    }

    public synchronized void applyBodyOverride(ClientAsset.Texture body, PlayerModelType model, Identifier dynamicIdOrNull) {
        OverrideState current = this.overrideState;
        Identifier previous = current.bodyTextureId();
        this.overrideState = new OverrideState(
                true,
                body,
                model != null ? model : PlayerModelType.WIDE,
                dynamicIdOrNull,
                current.hasCape(),
                current.cape(),
                current.capeTextureId()
        );
        this.lastOverride = null;
        flushPendingRelease(previous);
    }

    public synchronized void applyCapeOverride(ClientAsset.Texture capeOrNull, Identifier dynamicIdOrNull) {
        OverrideState current = this.overrideState;
        Identifier previous = current.capeTextureId();
        this.overrideState = new OverrideState(
                current.hasBody(),
                current.body(),
                current.model(),
                current.bodyTextureId(),
                true,
                capeOrNull,
                dynamicIdOrNull
        );
        this.lastOverride = null;
        flushPendingRelease(previous);
    }

    private void flushPendingRelease(Identifier id) {
        OverrideState state = this.overrideState;
        if (id == null || id.equals(state.bodyTextureId()) || id.equals(state.capeTextureId())) {
            return;
        }
        if (this.pendingReleases.remove(id)) {
            this.textureSizes.remove(id);
            Minecraft.getInstance().getTextureManager().release(id);
        }
    }

    public boolean hasCapeOverride() {
        return this.overrideState.hasCape();
    }

    public boolean hasOverride() {
        OverrideState state = this.overrideState;
        return state.hasBody() || state.hasCape();
    }

    public PlayerSkin applyOverride(PlayerSkin base) {
        OverrideState state = this.overrideState;
        if ((!state.hasBody() && !state.hasCape()) || base == null) {
            return base;
        }
        CachedOverride cached = this.lastOverride;
        if (cached != null && cached.state() == state && cached.base() == base) {
            return cached.result();
        }
        ClientAsset.Texture body = state.hasBody() ? state.body() : base.body();
        PlayerModelType model = state.hasBody() ? state.model() : base.model();
        ClientAsset.Texture cape = state.hasCape() ? state.cape() : base.cape();
        ClientAsset.Texture elytra = state.hasCape() ? null : base.elytra();
        PlayerSkin result = PlayerSkin.insecure(body, cape, elytra, model);
        this.lastOverride = new CachedOverride(state, base, result);
        return result;
    }

    private static String sanitizeKey(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_");
        if (lower.isBlank()) {
            return "tex";
        }
        return lower.length() > 32 ? lower.substring(0, 32) : lower;
    }
}
