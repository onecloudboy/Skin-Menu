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

    private final Map<String, Identifier> registeredTextures = new HashMap<>();
    private final Map<Identifier, int[]> textureSizes = new HashMap<>();
    private final Set<Identifier> pendingReleases = new HashSet<>();

    private volatile boolean hasBodyOverride;
    private volatile ClientAsset.Texture overrideBody;
    private volatile PlayerModelType overrideModel;
    private volatile Identifier activeBodyTextureId;

    private record CachedOverride(PlayerSkin base, PlayerSkin result) {
    }

    private volatile boolean hasCapeOverride;
    private volatile ClientAsset.Texture overrideCape;
    private volatile Identifier activeCapeTextureId;
    private volatile CachedOverride lastOverride;

    public static NativeImage decodeSkinImage(byte[] pngBytes) throws IOException {
        NativeImage raw = NativeImage.read(pngBytes);
        return SkinImageUtils.processSkinImage(raw);
    }

    public static NativeImage decodeCapeImage(byte[] pngBytes) throws IOException {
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
        DynamicTexture texture = new DynamicTexture(() -> id.toString(), image);
        Minecraft.getInstance().getTextureManager().register(id, texture);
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
        if (id.equals(this.activeBodyTextureId) || id.equals(this.activeCapeTextureId)) {
            this.pendingReleases.add(id);
            return;
        }
        this.textureSizes.remove(id);
        Minecraft.getInstance().getTextureManager().release(id);
    }

    public synchronized void applyBodyOverride(ClientAsset.Texture body, PlayerModelType model, Identifier dynamicIdOrNull) {
        Identifier previous = this.activeBodyTextureId;
        this.overrideBody = body;
        this.overrideModel = model != null ? model : PlayerModelType.WIDE;
        this.activeBodyTextureId = dynamicIdOrNull;
        this.hasBodyOverride = true;
        this.lastOverride = null;
        flushPendingRelease(previous);
    }

    public synchronized void applyCapeOverride(ClientAsset.Texture capeOrNull, Identifier dynamicIdOrNull) {
        Identifier previous = this.activeCapeTextureId;
        this.overrideCape = capeOrNull;
        this.activeCapeTextureId = dynamicIdOrNull;
        this.hasCapeOverride = true;
        this.lastOverride = null;
        flushPendingRelease(previous);
    }

    private void flushPendingRelease(Identifier id) {
        if (id == null || id.equals(this.activeBodyTextureId) || id.equals(this.activeCapeTextureId)) {
            return;
        }
        if (this.pendingReleases.remove(id)) {
            this.textureSizes.remove(id);
            Minecraft.getInstance().getTextureManager().release(id);
        }
    }

    public boolean hasCapeOverride() {
        return this.hasCapeOverride;
    }

    public boolean hasOverride() {
        return this.hasBodyOverride || this.hasCapeOverride;
    }

    public PlayerSkin applyOverride(PlayerSkin base) {
        if (!hasOverride() || base == null) {
            return base;
        }
        CachedOverride cached = this.lastOverride;
        if (cached != null && cached.base() == base) {
            return cached.result();
        }
        ClientAsset.Texture body = this.hasBodyOverride ? this.overrideBody : base.body();
        PlayerModelType model = this.hasBodyOverride ? this.overrideModel : base.model();
        ClientAsset.Texture cape = this.hasCapeOverride ? this.overrideCape : base.cape();
        ClientAsset.Texture elytra = this.hasCapeOverride ? null : base.elytra();
        PlayerSkin result = PlayerSkin.insecure(body, cape, elytra, model);
        this.lastOverride = new CachedOverride(base, result);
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
