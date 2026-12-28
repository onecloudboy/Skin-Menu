package com.skinmenu;

import com.skinmenu.api.MinecraftServicesClient;
import com.skinmenu.storage.SkinCache;
import com.skinmenu.storage.SkinLibrary;
import com.skinmenu.texture.LocalSkinManager;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.Minecraft;
import net.minecraft.core.ClientAsset;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

public final class SkinMenuClient implements ClientModInitializer {
    public static final String MOD_ID = "skinmenu";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final AtomicBoolean CAPTURE_IN_FLIGHT = new AtomicBoolean(false);

    private static MinecraftServicesClient servicesClient;
    private static SkinLibrary skinLibrary;
    private static SkinCache skinCache;
    private static LocalSkinManager localSkinManager;

    @Override
    public void onInitializeClient() {
        Minecraft minecraft = Minecraft.getInstance();
        Path configDir = minecraft.gameDirectory.toPath().resolve("config").resolve(MOD_ID);
        servicesClient = new MinecraftServicesClient();
        skinLibrary = new SkinLibrary(configDir);
        skinCache = new SkinCache(configDir);
        localSkinManager = new LocalSkinManager();
        LOGGER.info("SkinMenu initialized");
        captureCurrentSkinAsync();
    }

    public static MinecraftServicesClient services() {
        if (servicesClient == null) {
            servicesClient = new MinecraftServicesClient();
        }
        return servicesClient;
    }

    public static SkinLibrary library() {
        if (skinLibrary == null) {
            Path configDir = Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve(MOD_ID);
            skinLibrary = new SkinLibrary(configDir);
        }
        return skinLibrary;
    }

    public static SkinCache cache() {
        if (skinCache == null) {
            Path configDir = Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve(MOD_ID);
            skinCache = new SkinCache(configDir);
        }
        return skinCache;
    }

    public static LocalSkinManager skinManager() {
        if (localSkinManager == null) {
            localSkinManager = new LocalSkinManager();
        }
        return localSkinManager;
    }

    /**
     * Records only the active skin's textures.minecraft.net URL and model variant into cache.json.
     * Never downloads PNG bytes during background capture.
     */
    public static void captureCurrentSkinAsync() {
        if (!CAPTURE_IN_FLIGHT.compareAndSet(false, true)) {
            return;
        }
        MinecraftServicesClient services = services();
        if (services.hasValidToken()) {
            services.fetchProfile().whenComplete((profile, error) -> {
                if (error == null && profile != null) {
                    if (profile.activeSkin() != null && !profile.activeSkin().url().isBlank()) {
                        cache().record(profile.activeSkin().url(), profile.activeSkin().variant());
                    }
                    CAPTURE_IN_FLIGHT.set(false);
                } else {
                    if (error != null) {
                        LOGGER.debug("Profile capture failed, falling back to SkinManager", error);
                    }
                    captureFromSkinManager();
                }
            });
        } else {
            captureFromSkinManager();
        }
    }

    private static void captureFromSkinManager() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            CAPTURE_IN_FLIGHT.set(false);
            return;
        }
        CompletableFuture.supplyAsync(() -> {
            try {
                return minecraft.getGameProfile();
            } catch (Throwable t) {
                LOGGER.debug("Failed to resolve GameProfile for skin cache capture", t);
                return null;
            }
        }).thenAccept(profile -> {
            if (profile == null) {
                CAPTURE_IN_FLIGHT.set(false);
                return;
            }
            minecraft.execute(() -> {
                if (minecraft.getSkinManager() == null) {
                    CAPTURE_IN_FLIGHT.set(false);
                    return;
                }
                minecraft.getSkinManager().get(profile).whenComplete((optSkin, error) -> {
                    try {
                        if (error == null && optSkin != null && optSkin.isPresent()) {
                            PlayerSkin skin = optSkin.get();
                            if (skin.body() instanceof ClientAsset.DownloadedTexture downloaded) {
                                String variant = skin.model() == PlayerModelType.SLIM ? "slim" : "classic";
                                cache().record(downloaded.url(), variant);
                            }
                        }
                    } finally {
                        CAPTURE_IN_FLIGHT.set(false);
                    }
                });
            });
        }).exceptionally(t -> {
            CAPTURE_IN_FLIGHT.set(false);
            return null;
        });
    }
}
