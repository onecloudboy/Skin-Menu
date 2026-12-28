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
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public final class LocalSkinManager {
    private static final AtomicInteger COUNTER = new AtomicInteger();

    private final Map<String, Identifier> registeredTextures = new HashMap<>();
    private final Map<Identifier, int[]> textureSizes = new HashMap<>();

    private volatile boolean hasBodyOverride;
    private volatile ClientAsset.Texture overrideBody;
    private volatile PlayerModelType overrideModel;
    private volatile Identifier activeBodyTextureId;

    private volatile boolean hasCapeOverride;
    private volatile ClientAsset.Texture overrideCape;
    private volatile Identifier activeCapeTextureId;

    public Identifier getOrRegisterSkinTexture(String cacheKey, byte[] pngBytes) throws IOException {
        Identifier existing = this.registeredTextures.get(cacheKey);
        if (existing != null) {
            return existing;
        }
        NativeImage raw = NativeImage.read(pngBytes);
        NativeImage processed = SkinImageUtils.processSkinImage(raw);
        return registerImage(cacheKey, "skin", processed);
    }

    public Identifier getOrRegisterCapeTexture(String cacheKey, byte[] pngBytes) throws IOException {
        Identifier existing = this.registeredTextures.get(cacheKey);
        if (existing != null) {
            return existing;
        }
        NativeImage image = NativeImage.read(pngBytes);
        return registerImage(cacheKey, "cape", image);
    }

    public Identifier getCachedTexture(String cacheKey) {
        return this.registeredTextures.get(cacheKey);
    }

    public int[] getTextureSize(Identifier id) {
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

    public void releaseTexture(String cacheKey) {
        Identifier id = this.registeredTextures.get(cacheKey);
        if (id == null) {
            return;
        }
        // Keep textures alive if they are currently driving the in-world local player override.
        if (id.equals(this.activeBodyTextureId) || id.equals(this.activeCapeTextureId)) {
            return;
        }
        this.registeredTextures.remove(cacheKey);
        this.textureSizes.remove(id);
        Minecraft.getInstance().getTextureManager().release(id);
    }

    public void applyBodyOverride(ClientAsset.Texture body, PlayerModelType model, Identifier dynamicIdOrNull) {
        this.overrideBody = body;
        this.overrideModel = model != null ? model : PlayerModelType.WIDE;
        this.activeBodyTextureId = dynamicIdOrNull;
        this.hasBodyOverride = true;
    }

    public void applyCapeOverride(ClientAsset.Texture capeOrNull, Identifier dynamicIdOrNull) {
        this.overrideCape = capeOrNull;
        this.activeCapeTextureId = dynamicIdOrNull;
        this.hasCapeOverride = true;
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
        ClientAsset.Texture body = this.hasBodyOverride ? this.overrideBody : base.body();
        PlayerModelType model = this.hasBodyOverride ? this.overrideModel : base.model();
        ClientAsset.Texture cape = this.hasCapeOverride ? this.overrideCape : base.cape();
        ClientAsset.Texture elytra = this.hasCapeOverride ? null : base.elytra();
        return PlayerSkin.insecure(body, cape, elytra, model);
    }

    private static String sanitizeKey(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_");
        if (lower.isBlank()) {
            return "tex";
        }
        return lower.length() > 32 ? lower.substring(0, 32) : lower;
    }
}
