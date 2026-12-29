package com.skinmenu.storage;

import com.google.gson.reflect.TypeToken;
import com.skinmenu.SkinMenuClient;
import com.skinmenu.api.MinecraftServicesClient;
import com.skinmenu.texture.SkinImageUtils;

import java.lang.reflect.Type;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class SkinCache {
    public record RecordResult(CachedSkinEntry entry, boolean listChanged) {
    }

    private static final Type LIST_TYPE = new TypeToken<List<CachedSkinEntry>>() {}.getType();
    private static final String ALLOWED_TEXTURE_HOST = "textures.minecraft.net";
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("MMM d, yyyy HH:mm", Locale.ENGLISH);
    private static final long MIN_TOUCH_SAVE_INTERVAL_MS = 60_000L;

    private final Path configDir;
    private final Path cacheFile;
    private final List<CachedSkinEntry> entries = new ArrayList<>();
    private final ExecutorService diskExecutor;
    private boolean loaded;

    public SkinCache(Path configDir) {
        this.configDir = configDir;
        this.cacheFile = configDir.resolve("cache.json");
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                1,
                1,
                30L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                runnable -> {
                    Thread thread = new Thread(runnable, "skinmenu-cache");
                    thread.setDaemon(true);
                    return thread;
                }
        );
        pool.allowCoreThreadTimeOut(true);
        this.diskExecutor = pool;
    }

    public synchronized List<CachedSkinEntry> getEntries() {
        if (!this.loaded) {
            load();
        }
        return Collections.unmodifiableList(new ArrayList<>(this.entries));
    }

    public synchronized void load() {
        this.entries.clear();
        this.loaded = true;
        List<CachedSkinEntry> parsed = JsonFileUtils.read(this.cacheFile, LIST_TYPE);
        if (parsed == null) {
            return;
        }
        for (CachedSkinEntry entry : parsed) {
            if (entry == null || entry.url() == null) {
                continue;
            }
            String normalizedUrl = normalizeTextureUrl(entry.url());
            if (normalizedUrl == null || containsUrl(normalizedUrl)) {
                continue;
            }
            String id = (entry.id() == null || entry.id().isBlank()) ? idForUrl(normalizedUrl) : entry.id();
            String variant = "slim".equalsIgnoreCase(entry.variant()) ? "slim" : "classic";
            long firstSeen = entry.firstSeenAt() > 0L ? entry.firstSeenAt() : System.currentTimeMillis();
            long lastSeen = entry.lastSeenAt() > 0L ? entry.lastSeenAt() : firstSeen;
            String name = (entry.name() == null || entry.name().isBlank()) ? formatDate(firstSeen, false) : entry.name();
            String hash = (entry.hash() == null || entry.hash().isBlank()) ? null : entry.hash();
            this.entries.add(new CachedSkinEntry(id, normalizedUrl, name, variant, firstSeen, lastSeen, hash));
        }
        this.entries.sort(Comparator.comparingLong(CachedSkinEntry::lastSeenAt).reversed());
    }

    /**
     * Records a texture URL in the background cache unless its URL or pixel hash already exists in SkinLibrary.
     * Downloads PNG bytes only when checking a brand-new unseen URL while saved skins exist.
     */
    public CompletableFuture<RecordResult> recordAsync(
            String rawUrl,
            String variantOrNull,
            SkinLibrary library,
            MinecraftServicesClient services
    ) {
        String normalizedUrl = normalizeTextureUrl(rawUrl);
        if (normalizedUrl == null) {
            return CompletableFuture.completedFuture(null);
        }
        String normalizedVariant = normalizeVariantOrNull(variantOrNull);

        return CompletableFuture.supplyAsync(() -> {
            if (library != null && library.hasSourceUrl(normalizedUrl)) {
                return Optional.<RecordResult>empty();
            }
            synchronized (this) {
                if (!this.loaded) {
                    load();
                }
                if (containsUrl(normalizedUrl)) {
                    return Optional.of(updateExistingLocked(normalizedUrl, normalizedVariant));
                }
                if (library == null || !library.hasAnyEntries()) {
                    return Optional.of(insertNewLocked(normalizedUrl, normalizedVariant, null));
                }
            }
            return null;
        }, this.diskExecutor).thenCompose(decided -> {
            if (decided != null) {
                return CompletableFuture.completedFuture(decided.orElse(null));
            }
            return services.downloadTexture(normalizedUrl).handleAsync((bytes, error) -> {
                String computedHash = null;
                if (error == null && bytes != null) {
                    try {
                        computedHash = SkinImageUtils.computeSkinHash(bytes);
                        if (library.hasHash(computedHash)) {
                            library.recordSourceUrlForHash(computedHash, normalizedUrl);
                            removeByUrl(normalizedUrl);
                            return null;
                        }
                    } catch (Exception e) {
                        SkinMenuClient.LOGGER.warn("Failed to compute skin hash for duplicate check: {}", normalizedUrl, e);
                    }
                } else if (error != null) {
                    SkinMenuClient.LOGGER.debug("Skipping duplicate hash check after download error for {}", normalizedUrl, error);
                }

                if (library.hasSourceUrl(normalizedUrl)) {
                    removeByUrl(normalizedUrl);
                    return null;
                }
                synchronized (this) {
                    if (!this.loaded) {
                        load();
                    }
                    if (containsUrl(normalizedUrl)) {
                        if (computedHash != null) {
                            recordHashByUrlLocked(normalizedUrl, computedHash);
                        }
                        return updateExistingLocked(normalizedUrl, normalizedVariant);
                    }
                    return insertNewLocked(normalizedUrl, normalizedVariant, computedHash);
                }
            }, this.diskExecutor);
        });
    }

    public CompletableFuture<Boolean> pruneSavedDuplicatesAsync(SkinLibrary library, MinecraftServicesClient services) {
        if (library == null || !library.hasAnyEntries()) {
            return CompletableFuture.completedFuture(false);
        }
        List<CachedSkinEntry> snapshot = getEntries();
        if (snapshot.isEmpty()) {
            return CompletableFuture.completedFuture(false);
        }

        CompletableFuture<Boolean> chain = CompletableFuture.completedFuture(false);
        for (CachedSkinEntry entry : snapshot) {
            chain = chain.thenCompose(removedAny -> {
                if (library.hasSourceUrl(entry.url())) {
                    boolean removed = removeByUrl(entry.url());
                    return CompletableFuture.completedFuture(removedAny || removed);
                }
                if (entry.hash() != null && !entry.hash().isBlank()) {
                    if (library.hasHash(entry.hash())) {
                        library.recordSourceUrlForHash(entry.hash(), entry.url());
                        boolean removed = removeByUrl(entry.url());
                        return CompletableFuture.completedFuture(removedAny || removed);
                    }
                    return CompletableFuture.completedFuture(removedAny);
                }
                return services.downloadTexture(entry.url()).handleAsync((bytes, error) -> {
                    if (error != null || bytes == null) {
                        return removedAny;
                    }
                    try {
                        String hash = SkinImageUtils.computeSkinHash(bytes);
                        if (library.hasHash(hash)) {
                            library.recordSourceUrlForHash(hash, entry.url());
                            boolean removed = removeByUrl(entry.url());
                            return removedAny || removed;
                        }
                        recordHashByUrl(entry.url(), hash);
                    } catch (Exception e) {
                        SkinMenuClient.LOGGER.debug("Failed to check cached skin duplicate for {}", entry.url(), e);
                    }
                    return removedAny;
                }, this.diskExecutor);
            });
        }
        return chain;
    }

    public synchronized void recordHashByUrl(String rawUrl, String hash) {
        String normalizedUrl = normalizeTextureUrl(rawUrl);
        if (normalizedUrl == null || hash == null || hash.isBlank()) {
            return;
        }
        if (!this.loaded) {
            load();
        }
        recordHashByUrlLocked(normalizedUrl, hash);
    }

    private void recordHashByUrlLocked(String normalizedUrl, String hash) {
        for (int i = 0; i < this.entries.size(); i++) {
            CachedSkinEntry current = this.entries.get(i);
            if (current.url().equals(normalizedUrl)) {
                if (!hash.equalsIgnoreCase(current.hash())) {
                    this.entries.set(i, current.withHash(hash));
                    JsonFileUtils.writeAtomic(this.configDir, this.cacheFile, this.entries, LIST_TYPE);
                }
                return;
            }
        }
    }

    public synchronized boolean removeByUrl(String rawUrl) {
        String normalizedUrl = normalizeTextureUrl(rawUrl);
        if (normalizedUrl == null) {
            return false;
        }
        if (!this.loaded) {
            load();
        }
        for (int i = 0; i < this.entries.size(); i++) {
            if (this.entries.get(i).url().equals(normalizedUrl)) {
                this.entries.remove(i);
                JsonFileUtils.writeAtomic(this.configDir, this.cacheFile, this.entries, LIST_TYPE);
                return true;
            }
        }
        return false;
    }

    private RecordResult updateExistingLocked(String normalizedUrl, String normalizedVariant) {
        long now = System.currentTimeMillis();
        for (int i = 0; i < this.entries.size(); i++) {
            CachedSkinEntry existing = this.entries.get(i);
            if (existing.url().equals(normalizedUrl)) {
                boolean variantChanged = normalizedVariant != null && !normalizedVariant.equalsIgnoreCase(existing.variant());
                boolean movedToTop = i != 0;
                boolean staleTimestamp = (now - existing.lastSeenAt()) >= MIN_TOUCH_SAVE_INTERVAL_MS;
                CachedSkinEntry updated = existing.withSeen(now, normalizedVariant);
                if (variantChanged || movedToTop || staleTimestamp) {
                    this.entries.remove(i);
                    this.entries.add(0, updated);
                    JsonFileUtils.writeAtomic(this.configDir, this.cacheFile, this.entries, LIST_TYPE);
                }
                return new RecordResult(updated, variantChanged || movedToTop);
            }
        }
        return insertNewLocked(normalizedUrl, normalizedVariant, null);
    }

    private RecordResult insertNewLocked(String normalizedUrl, String normalizedVariant, String hashOrNull) {
        long now = System.currentTimeMillis();
        String variant = normalizedVariant != null ? normalizedVariant : "classic";
        String name = generateDisplayName(now);
        CachedSkinEntry entry = new CachedSkinEntry(idForUrl(normalizedUrl), normalizedUrl, name, variant, now, now, hashOrNull);
        this.entries.add(0, entry);
        JsonFileUtils.writeAtomic(this.configDir, this.cacheFile, this.entries, LIST_TYPE);
        return new RecordResult(entry, true);
    }

    private static String normalizeVariantOrNull(String variantOrNull) {
        if ("slim".equalsIgnoreCase(variantOrNull) || "classic".equalsIgnoreCase(variantOrNull)) {
            return variantOrNull.toLowerCase(Locale.ROOT);
        }
        return null;
    }

    public synchronized CachedSkinEntry updateVariant(String id, String variant) {
        if (!this.loaded) {
            load();
        }
        String normalized = "slim".equalsIgnoreCase(variant) ? "slim" : "classic";
        for (int i = 0; i < this.entries.size(); i++) {
            CachedSkinEntry current = this.entries.get(i);
            if (current.id().equals(id)) {
                if (normalized.equalsIgnoreCase(current.variant())) {
                    return current;
                }
                CachedSkinEntry updated = current.withVariant(normalized);
                this.entries.set(i, updated);
                JsonFileUtils.writeAtomic(this.configDir, this.cacheFile, this.entries, LIST_TYPE);
                return updated;
            }
        }
        return null;
    }

    public synchronized boolean delete(String id) {
        if (!this.loaded) {
            load();
        }
        for (int i = 0; i < this.entries.size(); i++) {
            if (this.entries.get(i).id().equals(id)) {
                this.entries.remove(i);
                JsonFileUtils.writeAtomic(this.configDir, this.cacheFile, this.entries, LIST_TYPE);
                return true;
            }
        }
        return false;
    }

    public static String normalizeTextureUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        URI parsed;
        try {
            parsed = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
        String scheme = parsed.getScheme();
        if (scheme == null || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))) {
            return null;
        }
        String host = parsed.getHost();
        if (host == null || !ALLOWED_TEXTURE_HOST.equalsIgnoreCase(host)) {
            return null;
        }
        String path = parsed.getPath();
        if (path == null || path.isBlank() || "/".equals(path)) {
            return null;
        }
        try {
            return new URI("https", null, ALLOWED_TEXTURE_HOST, -1, path, null, null).toString();
        } catch (Exception e) {
            return null;
        }
    }

    public static String idForUrl(String normalizedUrl) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(normalizedUrl.getBytes(StandardCharsets.UTF_8));
            char[] chars = new char[18];
            chars[0] = 'c';
            chars[1] = '_';
            for (int i = 0; i < 8; i++) {
                int value = hash[i] & 0xFF;
                chars[2 + i * 2] = HEX_DIGITS[value >>> 4];
                chars[3 + i * 2] = HEX_DIGITS[value & 0x0F];
            }
            return new String(chars);
        } catch (NoSuchAlgorithmException e) {
            return "c_" + Integer.toHexString(normalizedUrl.hashCode());
        }
    }

    public static String textureKeyForUrl(String normalizedUrl) {
        return "cached_" + idForUrl(normalizedUrl);
    }

    private boolean containsUrl(String normalizedUrl) {
        for (CachedSkinEntry entry : this.entries) {
            if (entry.url().equals(normalizedUrl)) {
                return true;
            }
        }
        return false;
    }

    private String generateDisplayName(long epochMillis) {
        String dateOnly = formatDate(epochMillis, false);
        boolean sameDayExists = false;
        for (CachedSkinEntry entry : this.entries) {
            if (entry.name().startsWith(dateOnly)) {
                sameDayExists = true;
                break;
            }
        }
        if (!sameDayExists) {
            return dateOnly;
        }
        String dateTime = formatDate(epochMillis, true);
        if (!nameExists(dateTime)) {
            return dateTime;
        }
        int suffix = 2;
        while (nameExists(dateTime + " #" + suffix)) {
            suffix++;
        }
        return dateTime + " #" + suffix;
    }

    private boolean nameExists(String candidate) {
        for (CachedSkinEntry entry : this.entries) {
            if (entry.name().equalsIgnoreCase(candidate)) {
                return true;
            }
        }
        return false;
    }

    private static String formatDate(long epochMillis, boolean includeTime) {
        DateTimeFormatter formatter = includeTime ? DATE_TIME_FORMAT : DATE_FORMAT;
        return formatter.format(Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()));
    }
}
