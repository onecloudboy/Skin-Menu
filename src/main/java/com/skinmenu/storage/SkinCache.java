package com.skinmenu.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.skinmenu.SkinMenuClient;

import java.io.IOException;
import java.lang.reflect.Type;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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

public final class SkinCache {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type LIST_TYPE = new TypeToken<List<CachedSkinEntry>>() {}.getType();
    private static final String ALLOWED_TEXTURE_HOST = "textures.minecraft.net";
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("MMM d, yyyy HH:mm", Locale.ENGLISH);
    private static final long MIN_TOUCH_SAVE_INTERVAL_MS = 60_000L;

    private final Path configDir;
    private final Path cacheFile;
    private final List<CachedSkinEntry> entries = new ArrayList<>();
    private boolean loaded;

    public SkinCache(Path configDir) {
        this.configDir = configDir;
        this.cacheFile = configDir.resolve("cache.json");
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
        if (!Files.exists(this.cacheFile)) {
            return;
        }
        try {
            String raw = Files.readString(this.cacheFile, StandardCharsets.UTF_8);
            List<CachedSkinEntry> parsed = GSON.fromJson(raw, LIST_TYPE);
            if (parsed == null) {
                return;
            }
            for (CachedSkinEntry entry : parsed) {
                if (entry == null || entry.url() == null) {
                    continue;
                }
                String normalizedUrl = normalizeTextureUrl(entry.url());
                if (normalizedUrl == null) {
                    continue;
                }
                String id = (entry.id() == null || entry.id().isBlank()) ? buildId(normalizedUrl) : entry.id();
                String variant = "slim".equalsIgnoreCase(entry.variant()) ? "slim" : "classic";
                long firstSeen = entry.firstSeenAt() > 0L ? entry.firstSeenAt() : System.currentTimeMillis();
                long lastSeen = entry.lastSeenAt() > 0L ? entry.lastSeenAt() : firstSeen;
                String name = (entry.name() == null || entry.name().isBlank()) ? formatDate(firstSeen, false) : entry.name();
                if (!containsUrl(normalizedUrl)) {
                    this.entries.add(new CachedSkinEntry(id, normalizedUrl, name, variant, firstSeen, lastSeen));
                }
            }
            this.entries.sort(Comparator.comparingLong(CachedSkinEntry::lastSeenAt).reversed());
        } catch (Exception e) {
            SkinMenuClient.LOGGER.warn("Failed to load skin cache {}", this.cacheFile, e);
        }
    }

    public synchronized CachedSkinEntry record(String rawUrl, String variantOrNull) {
        String normalizedUrl = normalizeTextureUrl(rawUrl);
        if (normalizedUrl == null) {
            return null;
        }
        if (!this.loaded) {
            load();
        }

        long now = System.currentTimeMillis();
        String normalizedVariant = ("slim".equalsIgnoreCase(variantOrNull) || "classic".equalsIgnoreCase(variantOrNull))
                ? variantOrNull.toLowerCase(Locale.ROOT)
                : null;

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
                    save();
                }
                return updated;
            }
        }

        String variant = normalizedVariant != null ? normalizedVariant : "classic";
        String name = generateDisplayName(now);
        CachedSkinEntry entry = new CachedSkinEntry(buildId(normalizedUrl), normalizedUrl, name, variant, now, now);
        this.entries.add(0, entry);
        save();
        return entry;
    }

    public synchronized CachedSkinEntry updateVariant(String id, String variant) {
        if (!this.loaded) {
            load();
        }
        for (int i = 0; i < this.entries.size(); i++) {
            CachedSkinEntry current = this.entries.get(i);
            if (current.id().equals(id)) {
                CachedSkinEntry updated = current.withVariant(variant);
                this.entries.set(i, updated);
                save();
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
                save();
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

    public static boolean isSameUrl(String a, String b) {
        String normA = normalizeTextureUrl(a);
        String normB = normalizeTextureUrl(b);
        return normA != null && normA.equals(normB);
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

    private static String buildId(String normalizedUrl) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(normalizedUrl.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(18);
            hex.append("c_");
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", hash[i]));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            return "c_" + Integer.toHexString(normalizedUrl.hashCode());
        }
    }

    private void save() {
        try {
            Files.createDirectories(this.configDir);
            Path temp = this.cacheFile.resolveSibling(this.cacheFile.getFileName().toString() + ".tmp");
            String json = GSON.toJson(this.entries, LIST_TYPE);
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            try {
                Files.move(temp, this.cacheFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, this.cacheFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Failed to save skin cache {}", this.cacheFile, e);
        }
    }
}
