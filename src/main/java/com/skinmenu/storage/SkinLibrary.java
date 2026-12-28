package com.skinmenu.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.mojang.blaze3d.platform.NativeImage;
import com.skinmenu.SkinMenuClient;
import com.skinmenu.texture.SkinImageUtils;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class SkinLibrary {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type LIST_TYPE = new TypeToken<List<SkinEntry>>() {}.getType();
    private static final int MAX_SKIN_FILE_BYTES = 1024 * 1024;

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

    public synchronized void load() {
        this.entries.clear();
        this.loaded = true;
        try {
            Files.createDirectories(this.skinsDir);
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Could not create skins directory", e);
            return;
        }
        if (!Files.exists(this.indexFile)) {
            return;
        }
        try {
            String raw = Files.readString(this.indexFile, StandardCharsets.UTF_8);
            List<SkinEntry> parsed = GSON.fromJson(raw, LIST_TYPE);
            if (parsed == null) {
                return;
            }
            for (SkinEntry entry : parsed) {
                if (entry == null || entry.id() == null || entry.fileName() == null) {
                    continue;
                }
                if (!isSafeFileName(entry.fileName())) {
                    continue;
                }
                Path file = resolveSafe(entry.fileName());
                if (file != null && Files.isRegularFile(file)) {
                    String variant = "slim".equalsIgnoreCase(entry.variant()) ? "slim" : "classic";
                    String name = (entry.name() == null || entry.name().isBlank()) ? "Skin" : entry.name();
                    this.entries.add(new SkinEntry(entry.id(), name, entry.fileName(), variant, entry.addedAt()));
                }
            }
        } catch (Exception e) {
            SkinMenuClient.LOGGER.warn("Failed to load skins index {}", this.indexFile, e);
        }
    }

    public synchronized SkinEntry importFile(Path source) throws IOException {
        if (!this.loaded) {
            load();
        }
        if (source == null || !Files.isRegularFile(source)) {
            throw new IOException("Selected file does not exist.");
        }
        long size = Files.size(source);
        if (size <= 0 || size > MAX_SKIN_FILE_BYTES) {
            throw new IOException("Skin file must be a PNG under 1 MB.");
        }
        byte[] bytes = Files.readAllBytes(source);
        if (!SkinImageUtils.hasPngHeader(bytes)) {
            throw new IOException("File is not a valid PNG image.");
        }

        String detectedVariant;
        try (NativeImage image = NativeImage.read(bytes)) {
            SkinImageUtils.validateSkinDimensions(image);
            detectedVariant = SkinImageUtils.detectModelVariant(image);
        }

        Files.createDirectories(this.skinsDir);
        String originalName = source.getFileName().toString();
        String displayName = stripExtension(originalName);
        if (displayName.isBlank()) {
            displayName = "Skin";
        }
        String fileBase = sanitizeFileName(displayName);
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String targetFileName = fileBase + "-" + id.substring(0, 6) + ".png";
        Path target = resolveSafe(targetFileName);
        if (target == null) {
            throw new IOException("Could not create safe destination path.");
        }
        Files.write(target, bytes);

        SkinEntry entry = new SkinEntry(id, displayName, targetFileName, detectedVariant, System.currentTimeMillis());
        this.entries.add(0, entry);
        save();
        return entry;
    }

    public synchronized SkinEntry updateVariant(String id, String variant) {
        if (!this.loaded) {
            load();
        }
        for (int i = 0; i < this.entries.size(); i++) {
            SkinEntry current = this.entries.get(i);
            if (current.id().equals(id)) {
                SkinEntry updated = current.withVariant(variant);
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
            SkinEntry entry = this.entries.get(i);
            if (entry.id().equals(id)) {
                this.entries.remove(i);
                save();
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
        if (file == null || !Files.isRegularFile(file)) {
            throw new IOException("Saved skin file is missing.");
        }
        return Files.readAllBytes(file);
    }

    private void save() {
        try {
            Files.createDirectories(this.configDir);
            Path temp = this.configDir.resolve("skins.json.tmp");
            String json = GSON.toJson(this.entries, LIST_TYPE);
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            try {
                Files.move(temp, this.indexFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, this.indexFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Failed to save skins index {}", this.indexFile, e);
        }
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
        return resolved;
    }

    private static boolean isSafeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return false;
        }
        if (fileName.contains("/") || fileName.contains("\\") || fileName.contains("..")) {
            return false;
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
