package com.skinmenu;

import com.skinmenu.api.MinecraftServicesClient;
import com.skinmenu.api.ProfileData;
import com.skinmenu.storage.SkinCache;
import com.skinmenu.storage.SkinCache.RecordResult;
import com.skinmenu.storage.SkinLibrary;
import com.skinmenu.storage.SkinMenuSettings;
import com.skinmenu.texture.LocalSkinManager;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.ClientAsset;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public final class SkinMenuClient implements ClientModInitializer {
    public static final String MOD_ID = "skinmenu";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final AtomicBoolean CAPTURE_IN_FLIGHT = new AtomicBoolean(false);
    private static final AtomicLong LAST_CAPTURE_ATTEMPT_NANOS = new AtomicLong(0L);
    private static final long LOGIN_CAPTURE_COOLDOWN_NANOS = 30_000_000_000L;
    private static final Object STATE_LOCK = new Object();
    private static final AtomicLong STATE_REVISION = new AtomicLong(0);

    private static volatile ProfileData lastProfile;
    private static volatile String activeAccountSkinUrl;

    private static volatile MinecraftServicesClient servicesClient;
    private static volatile SkinLibrary skinLibrary;
    private static volatile SkinCache skinCache;
    private static volatile SkinMenuSettings settings;
    private static volatile LocalSkinManager localSkinManager;

    @Override
    public void onInitializeClient() {
        ensureInitialized();
        LOGGER.info("Skin Menu initialized");
        captureCurrentSkinAsync();
    }

    private static synchronized void ensureInitialized() {
        if (servicesClient != null && skinLibrary != null && skinCache != null && settings != null && localSkinManager != null) {
            return;
        }
        Path configDir = Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve(MOD_ID);
        if (servicesClient == null) {
            servicesClient = new MinecraftServicesClient();
        }
        if (skinLibrary == null) {
            skinLibrary = new SkinLibrary(configDir);
        }
        if (skinCache == null) {
            skinCache = new SkinCache(configDir);
        }
        if (settings == null) {
            settings = new SkinMenuSettings(configDir);
        }
        if (localSkinManager == null) {
            localSkinManager = new LocalSkinManager();
        }
    }

    public static MinecraftServicesClient services() {
        ensureInitialized();
        return servicesClient;
    }

    public static SkinLibrary library() {
        ensureInitialized();
        return skinLibrary;
    }

    public static SkinCache cache() {
        ensureInitialized();
        return skinCache;
    }

    public static SkinMenuSettings settings() {
        ensureInitialized();
        return settings;
    }

    public static LocalSkinManager skinManager() {
        LocalSkinManager manager = localSkinManager;
        if (manager != null) {
            return manager;
        }
        ensureInitialized();
        return localSkinManager;
    }

    public static LocalSkinManager skinManagerIfInitialized() {
        return localSkinManager;
    }

    public static void setElytraOnlyCape(boolean enabled, Options options) {
        if (options == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (enabled) {
            settings().enableElytraOnlyCape(options.isModelPartEnabled(PlayerModelPart.CAPE));
            if (minecraft != null && minecraft.player != null) {
                syncElytraCape(minecraft.player);
            }
        } else {
            Boolean restore = settings().disableElytraOnlyCape();
            if (restore != null) {
                options.setModelPart(PlayerModelPart.CAPE, restore);
                options.save();
                if (minecraft != null && minecraft.player != null && minecraft.player.connection != null) {
                    options.broadcastOptions();
                }
            }
        }
    }

    public static void syncElytraCape(LocalPlayer player) {
        SkinMenuSettings currentSettings = settings;
        if (player == null || currentSettings == null || !currentSettings.elytraOnlyCape()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.options == null) {
            return;
        }
        boolean wantCape = isWearingElytra(player);
        if (minecraft.options.isModelPartEnabled(PlayerModelPart.CAPE) != wantCape) {
            minecraft.options.setModelPart(PlayerModelPart.CAPE, wantCape);
            if (player.connection != null) {
                minecraft.options.broadcastOptions();
            }
        }
    }

    private static boolean isWearingElytra(LocalPlayer player) {
        ItemStack chest = player.getItemBySlot(EquipmentSlot.CHEST);
        if (chest.isEmpty()) {
            return false;
        }
        return chest.is(Items.ELYTRA) || chest.get(DataComponents.GLIDER) != null;
    }

    public static long currentRevision() {
        return STATE_REVISION.get();
    }

    public static ProfileData lastProfile() {
        return lastProfile;
    }

    public static String activeAccountSkinUrl() {
        return activeAccountSkinUrl;
    }

    /**
     * Records a local skin or profile change and advances the revision so older in-flight fetches are discarded.
     */
    public static long markLocalProfileChange(ProfileData newProfile, String normalizedSkinUrlOrNull, String variantOrNull) {
        long revision;
        synchronized (STATE_LOCK) {
            revision = STATE_REVISION.incrementAndGet();
            lastProfile = newProfile;
            activeAccountSkinUrl = normalizedSkinUrlOrNull;
        }
        if (normalizedSkinUrlOrNull != null) {
            cache().recordAsync(normalizedSkinUrlOrNull, variantOrNull, library(), services());
        }
        return revision;
    }

    /**
     * Applies a fetched /minecraft/profile snapshot only if no newer local change superseded it.
     * Returns the normalized active skin URL (or null if the account has no custom skin), or empty optional-like null via revision check.
     */
    public static CompletableFuture<RecordResult> applyFetchedProfile(long expectedRevision, ProfileData data) {
        String normalizedUrl = data.activeSkin() != null ? SkinCache.normalizeTextureUrl(data.activeSkin().url()) : null;
        synchronized (STATE_LOCK) {
            if (STATE_REVISION.get() != expectedRevision) {
                return CompletableFuture.completedFuture(null);
            }
            lastProfile = data;
            activeAccountSkinUrl = normalizedUrl;
        }
        if (normalizedUrl != null) {
            return cache().recordAsync(normalizedUrl, data.activeSkin().variant(), library(), services());
        }
        return CompletableFuture.completedFuture(null);
    }

    /**
     * Background capture triggered on startup and world/server login.
     * Never downloads PNG bytes, and only falls back to SkinManager when offline or /minecraft/profile fails.
     */
    public static void captureCurrentSkinAsync() {
        long now = System.nanoTime();
        long previous = LAST_CAPTURE_ATTEMPT_NANOS.get();
        if (previous != 0L && (now - previous) < LOGIN_CAPTURE_COOLDOWN_NANOS) {
            return;
        }
        if (!CAPTURE_IN_FLIGHT.compareAndSet(false, true)) {
            return;
        }
        LAST_CAPTURE_ATTEMPT_NANOS.set(now);
        long revision = STATE_REVISION.get();
        try {
            MinecraftServicesClient services = services();
            if (services.hasValidToken()) {
                services.fetchProfile().whenComplete((profile, error) -> {
                    try {
                        if (error == null && profile != null) {
                            applyFetchedProfile(revision, profile).whenComplete((unused, cacheError) -> {
                                if (cacheError != null) {
                                    LOGGER.debug("Background skin cache update failed", cacheError);
                                }
                                CAPTURE_IN_FLIGHT.set(false);
                            });
                        } else {
                            if (error != null) {
                                LOGGER.debug("Profile capture failed, falling back to SkinManager", error);
                            }
                            captureFromSkinManager(revision);
                        }
                    } catch (Throwable t) {
                        LOGGER.debug("Background profile capture callback failed", t);
                        CAPTURE_IN_FLIGHT.set(false);
                    }
                });
            } else {
                captureFromSkinManager(revision);
            }
        } catch (Throwable t) {
            LOGGER.debug("Background skin capture failed to start", t);
            CAPTURE_IN_FLIGHT.set(false);
        }
    }

    private static void captureFromSkinManager(long expectedRevision) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || STATE_REVISION.get() != expectedRevision || activeAccountSkinUrl != null) {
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
            if (profile == null || STATE_REVISION.get() != expectedRevision || activeAccountSkinUrl != null) {
                CAPTURE_IN_FLIGHT.set(false);
                return;
            }
            try {
                minecraft.execute(() -> {
                    try {
                        if (minecraft.getSkinManager() == null || STATE_REVISION.get() != expectedRevision || activeAccountSkinUrl != null) {
                            CAPTURE_IN_FLIGHT.set(false);
                            return;
                        }
                        minecraft.getSkinManager().get(profile).whenComplete((optSkin, error) -> {
                            try {
                                if (error == null && optSkin != null && optSkin.isPresent()
                                        && STATE_REVISION.get() == expectedRevision && activeAccountSkinUrl == null) {
                                    PlayerSkin skin = optSkin.get();
                                    if (skin.body() instanceof ClientAsset.DownloadedTexture downloaded) {
                                        String normalized = SkinCache.normalizeTextureUrl(downloaded.url());
                                        if (normalized != null) {
                                            boolean accepted;
                                            synchronized (STATE_LOCK) {
                                                accepted = STATE_REVISION.get() == expectedRevision && activeAccountSkinUrl == null;
                                                if (accepted) {
                                                    activeAccountSkinUrl = normalized;
                                                }
                                            }
                                            if (accepted) {
                                                String variant = skin.model() == PlayerModelType.SLIM ? "slim" : "classic";
                                                cache().recordAsync(normalized, variant, library(), services())
                                                        .whenComplete((unused, cacheError) -> CAPTURE_IN_FLIGHT.set(false));
                                                return;
                                            }
                                        }
                                    }
                                }
                                CAPTURE_IN_FLIGHT.set(false);
                            } catch (Throwable t) {
                                LOGGER.debug("Failed processing SkinManager capture result", t);
                                CAPTURE_IN_FLIGHT.set(false);
                            }
                        });
                    } catch (Throwable t) {
                        LOGGER.debug("Failed querying SkinManager for capture", t);
                        CAPTURE_IN_FLIGHT.set(false);
                    }
                });
            } catch (Throwable t) {
                LOGGER.debug("Failed scheduling SkinManager capture on render thread", t);
                CAPTURE_IN_FLIGHT.set(false);
            }
        }).exceptionally(t -> {
            CAPTURE_IN_FLIGHT.set(false);
            return null;
        });
    }
}
