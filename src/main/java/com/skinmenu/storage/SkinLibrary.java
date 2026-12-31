package com.skinmenu.storage;

import com.google.gson.reflect.TypeToken;
import com.mojang.blaze3d.platform.NativeImage;
import com.skinmenu.SkinMenuClient;
import com.skinmenu.texture.SkinImageUtils;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class SkinLibrary {
    private static final Type LIST_TYPE = new TypeToken<List<SkinEntry>>() {}.getType();
    private static final int MAX_SKIN_FILE_BYTES = 1024 * 1024;
    private static final int MAX_NAME_LENGTH = 48;

    private final Path configDir;
    private final Path skinsDir;
    private final Path indexFile;
    private final List<SkinEntry> entries = new ArrayList<>();
    private boolean loaded;

    public SkinLibrary(Path configDir) {
        this.configDir = configDir;
        this.skinsDir = configDir.resolve("skins");
        this.indexFile = configDir.resolve("skins.json");
    }

    public Path getSkinsDir() {
        try {
            Files.createDirectories(this.skinsDir);
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Failed to create skins directory {}", this.skinsDir, e);
        }
        return this.skinsDir;
    }

    public synchronized List<SkinEntry> getEntries() {
        if (!this.loaded) {
            load();
        }
        return Collections.unmodifiableList(new ArrayList<>(this.entries));
    }

    public synchronized boolean hasAnyEntries() {
        if (!this.loaded) {
            load();
        }
        return !this.entries.isEmpty();
    }

    public synchronized boolean hasHash(String hash) {
        if (hash == null || hash.isBlank()) {
            return false;
        }
        if (!this.loaded) {
            load();
        }
        for (SkinEntry entry : this.entries) {
            if (hash.equalsIgnoreCase(entry.hash())) {
                return true;
            }
        }
        return false;
    }

    public synchronized boolean hasSourceUrl(String normalizedUrl) {
        if (normalizedUrl == null || normalizedUrl.isBlank()) {
            return false;
        }
        if (!this.loaded) {
            load();
        }
        for (SkinEntry entry : this.entries) {
            if (normalizedUrl.equals(entry.sourceUrl())) {
                return true;
            }
        }
        return false;
    }

    public synchronized void load() {
        this.entries.clear();
        this.loaded = true;
        try {
            Files.createDirectories(this.skinsDir);
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Could not create skins directory", e);
            return;
        }
        List<SkinEntry> parsed = JsonFileUtils.read(this.indexFile, LIST_TYPE);
        if (parsed == null) {
            return;
        }
        boolean migrated = false;
        List<SkinEntry> needsHashBackfill = new ArrayList<>();
        for (SkinEntry entry : parsed) {
            if (entry == null || entry.id() == null || entry.fileName() == null || !isSafeFileName(entry.fileName())) {
                continue;
            }
            Path file = resolveSafe(entry.fileName());
            if (file != null && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                String variant = "slim".equalsIgnoreCase(entry.variant()) ? "slim" : "classic";
                String name = (entry.name() == null || entry.name().isBlank()) ? "Skin" : entry.name();
                String hash = (entry.hash() == null || entry.hash().isBlank()) ? null : entry.hash();
                String sourceUrl = SkinCache.normalizeTextureUrl(entry.sourceUrl());
                if (entry.sourceUrl() != null && !entry.sourceUrl().equals(sourceUrl)) {
                    migrated = true;
                }
                SkinEntry loadedEntry = new SkinEntry(entry.id(), name, entry.fileName(), variant, entry.addedAt(), hash, sourceUrl);
                this.entries.add(loadedEntry);
                if (hash == null) {
                    needsHashBackfill.add(loadedEntry);
                }
            }
        }
        if (migrated) {
            JsonFileUtils.writeAtomic(this.configDir, this.indexFile, this.entries, LIST_TYPE);
        }
        if (!needsHashBackfill.isEmpty()) {
            CompletableFuture.runAsync(() -> backfillMissingHashes(needsHashBackfill));
        }
    }

    private void backfillMissingHashes(List<SkinEntry> pending) {
        boolean updated = false;
        for (SkinEntry item : pending) {
            Path file = resolveSafe(item.fileName());
            if (file == null || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            String computed;
            try {
                computed = SkinImageUtils.computeSkinHash(readBoundedFileBytes(file));
            } catch (IOException e) {
                SkinMenuClient.LOGGER.warn("Failed to compute hash for saved skin {}", item.fileName(), e);
                continue;
            }
            synchronized (this) {
                for (int i = 0; i < this.entries.size(); i++) {
                    SkinEntry current = this.entries.get(i);
                    if (current.id().equals(item.id()) && (current.hash() == null || current.hash().isBlank())) {
                        this.entries.set(i, new SkinEntry(
                                current.id(), current.name(), current.fileName(), current.variant(),
                                current.addedAt(), computed, current.sourceUrl()
                        ));
                        updated = true;
                        break;
                    }
                }
            }
        }
        if (updated) {
            synchronized (this) {
                JsonFileUtils.writeAtomic(this.configDir, this.indexFile, this.entries, LIST_TYPE);
            }
        }
    }

    public synchronized SkinEntry importFile(Path source) throws IOException {
        if (!this.loaded) {
            load();
        }
        if (source == null || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Selected file does not exist.");
        }
        byte[] bytes = readBoundedFileBytes(source);
        String originalName = source.getFileName().toString();
        String displayName = stripExtension(originalName);
        return saveBytes(bytes, displayName, null, null);
    }

    public synchronized SkinEntry saveBytes(
            byte[] bytes,
            String displayName,
            String variantOverrideOrNull,
            String sourceUrlOrNull
    ) throws IOException {
        if (!this.loaded) {
            load();
        }
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_SKIN_FILE_BYTES) {
            throw new IOException("Skin file must be a PNG under 1 MB.");
        }
        SkinImageUtils.validateSkinIhdr(bytes);

        String detectedVariant;
        String hash;
        NativeImage raw = NativeImage.read(bytes);
        try {
            SkinImageUtils.validateSkinDimensions(raw);
            detectedVariant = SkinImageUtils.detectModelVariant(raw);
        } catch (Throwable t) {
            raw.close();
            throw t;
        }
        try (NativeImage processed = SkinImageUtils.processSkinImage(raw)) {
            hash = SkinImageUtils.computeSkinHash(processed);
        }

        Files.createDirectories(this.skinsDir);
        String cleanedName = normalizeName(displayName);
        if (cleanedName == null) {
            cleanedName = "Skin";
        }
        String variant = ("slim".equalsIgnoreCase(variantOverrideOrNull) || "classic".equalsIgnoreCase(variantOverrideOrNull))
                ? variantOverrideOrNull.toLowerCase(Locale.ROOT)
                : detectedVariant;
        String normalizedUrl = SkinCache.normalizeTextureUrl(sourceUrlOrNull);

        String fileBase = sanitizeFileName(cleanedName);
        String id;
        String targetFileName;
        Path target;
        int attempts = 0;
        do {
            if (attempts++ >= 16) {
                throw new IOException("Could not allocate a unique destination filename.");
            }
            id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            targetFileName = fileBase + "-" + id.substring(0, 6) + ".png";
            target = resolveSafe(targetFileName);
            if (target == null) {
                throw new IOException("Could not create safe destination path.");
            }
        } while (Files.exists(target, LinkOption.NOFOLLOW_LINKS));
        Files.write(target, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);

        SkinEntry entry = new SkinEntry(id, cleanedName, targetFileName, variant, System.currentTimeMillis(), hash, normalizedUrl);
        this.entries.add(0, entry);
        JsonFileUtils.writeAtomic(this.configDir, this.indexFile, this.entries, LIST_TYPE);
        return entry;
    }

    public synchronized void recordSourceUrl(String id, String rawUrl) {
        String normalizedUrl = SkinCache.normalizeTextureUrl(rawUrl);
        if (id == null || normalizedUrl == null) {
            return;
        }
        updateSourceUrlMatching(normalizedUrl, entry -> entry.id().equals(id));
    }

    public synchronized void recordSourceUrlForHash(String hash, String rawUrl) {
        String normalizedUrl = SkinCache.normalizeTextureUrl(rawUrl);
        if (hash == null || hash.isBlank() || normalizedUrl == null) {
            return;
        }
        updateSourceUrlMatching(normalizedUrl, entry -> hash.equalsIgnoreCase(entry.hash()));
    }

    private void updateSourceUrlMatching(String normalizedUrl, java.util.function.Predicate<SkinEntry> matcher) {
        if (!this.loaded) {
            load();
        }
        for (int i = 0; i < this.entries.size(); i++) {
            SkinEntry current = this.entries.get(i);
            if (matcher.test(current)) {
                if (!normalizedUrl.equals(current.sourceUrl())) {
                    this.entries.set(i, current.withSourceUrl(normalizedUrl));
                    JsonFileUtils.writeAtomic(this.configDir, this.indexFile, this.entries, LIST_TYPE);
                }
                return;
            }
        }
    }

    public synchronized SkinEntry updateVariant(String id, String variant) {
        if (!this.loaded) {
            load();
        }
        String normalized = "slim".equalsIgnoreCase(variant) ? "slim" : "classic";
        for (int i = 0; i < this.entries.size(); i++) {
            SkinEntry current = this.entries.get(i);
            if (current.id().equals(id)) {
                if (normalized.equalsIgnoreCase(current.variant())) {
                    return current;
                }
                SkinEntry updated = current.withVariant(normalized);
                this.entries.set(i, updated);
                JsonFileUtils.writeAtomic(this.configDir, this.indexFile, this.entries, LIST_TYPE);
                return updated;
            }
        }
        return null;
    }

    public synchronized SkinEntry rename(String id, String newName) {
        String cleaned = normalizeName(newName);
        if (cleaned == null) {
            return null;
        }
        if (!this.loaded) {
            load();
        }
        for (int i = 0; i < this.entries.size(); i++) {
            SkinEntry current = this.entries.get(i);
            if (current.id().equals(id)) {
                if (cleaned.equals(current.name())) {
                    return current;
                }
                SkinEntry updated = current.withName(cleaned);
                this.entries.set(i, updated);
                JsonFileUtils.writeAtomic(this.configDir, this.indexFile, this.entries, LIST_TYPE);
                return updated;
            }
        }
        return null;
    }

    private static String normalizeName(String rawName) {
        if (rawName == null) {
            return null;
        }
        String cleaned = rawName.trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        if (cleaned.length() > MAX_NAME_LENGTH) {
            cleaned = cleaned.substring(0, MAX_NAME_LENGTH).trim();
        }
        return cleaned.isEmpty() ? null : cleaned;
    }

    public synchronized boolean reorderSubset(List<String> orderedIds) {
        if (!this.loaded) {
            load();
        }
        if (orderedIds == null || orderedIds.size() < 2) {
            return false;
        }
        Map<String, SkinEntry> byId = new HashMap<>(this.entries.size());
        for (SkinEntry entry : this.entries) {
            byId.put(entry.id(), entry);
        }
        List<SkinEntry> orderedEntries = new ArrayList<>(orderedIds.size());
        Set<String> targetIds = new HashSet<>(orderedIds.size());
        for (String id : orderedIds) {
            SkinEntry entry = id != null ? byId.get(id) : null;
            if (entry != null && targetIds.add(id)) {
                orderedEntries.add(entry);
            }
        }
        if (orderedEntries.size() < 2) {
            return false;
        }
        boolean changed = false;
        int cursor = 0;
        for (int i = 0; i < this.entries.size() && cursor < orderedEntries.size(); i++) {
            SkinEntry current = this.entries.get(i);
            if (targetIds.contains(current.id())) {
                SkinEntry replacement = orderedEntries.get(cursor++);
                if (!current.id().equals(replacement.id())) {
                    this.entries.set(i, replacement);
                    changed = true;
                }
            }
        }
        if (changed) {
            JsonFileUtils.writeAtomic(this.configDir, this.indexFile, this.entries, LIST_TYPE);
        }
        return changed;
    }

    public synchronized boolean delete(String id) {
        if (!this.loaded) {
            load();
        }
        for (int i = 0; i < this.entries.size(); i++) {
            SkinEntry entry = this.entries.get(i);
            if (entry.id().equals(id)) {
                this.entries.remove(i);
                JsonFileUtils.writeAtomic(this.configDir, this.indexFile, this.entries, LIST_TYPE);
                Path file = resolveSafe(entry.fileName());
                if (file != null) {
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException e) {
                        SkinMenuClient.LOGGER.warn("Failed to delete skin file {}", file, e);
                    }
                }
                return true;
            }
        }
        return false;
    }

    public synchronized byte[] readPngBytes(SkinEntry entry) throws IOException {
        Path file = resolveSafe(entry.fileName());
        if (file == null || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Saved skin file is missing.");
        }
        return readBoundedFileBytes(file);
    }

    private static byte[] readBoundedFileBytes(Path file) throws IOException {
        long size = Files.size(file);
        if (size <= 0 || size > MAX_SKIN_FILE_BYTES) {
            throw new IOException("Skin file must be a PNG under 1 MB.");
        }
        return Files.readAllBytes(file);
    }

    private Path resolveSafe(String fileName) {
        if (!isSafeFileName(fileName)) {
            return null;
        }
        Path base = this.skinsDir.toAbsolutePath().normalize();
        Path resolved = base.resolve(fileName).normalize();
        if (!resolved.startsWith(base) || resolved.equals(base)) {
            return null;
        }
        if (Files.isSymbolicLink(resolved)) {
            return null;
        }
        if (Files.exists(base, LinkOption.NOFOLLOW_LINKS) && Files.exists(resolved, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Path realBase = base.toRealPath();
                Path realResolved = resolved.toRealPath();
                if (!realResolved.startsWith(realBase) || realResolved.equals(realBase)) {
                    return null;
                }
            } catch (IOException e) {
                return null;
            }
        }
        return resolved;
    }

    private static boolean isSafeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return false;
        }
        if (fileName.contains("/") || fileName.contains("\\") || fileName.contains("..") || fileName.contains(":")) {
            return false;
        }
        for (int i = 0; i < fileName.length(); i++) {
            char ch = fileName.charAt(i);
            if (ch < 0x20 || ch == 0x7F) {
                return false;
            }
        }
        return fileName.toLowerCase(Locale.ROOT).endsWith(".png");
    }

    private static String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        return base.replace('_', ' ').replace('-', ' ').trim();
    }

    private static String sanitizeFileName(String name) {
        String cleaned = name.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        if (cleaned.isEmpty()) {
            return "skin";
        }
        return cleaned.length() > 32 ? cleaned.substring(0, 32) : cleaned;
    }
}
