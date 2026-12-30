package com.skinmenu.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.skinmenu.SkinMenuClient;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class JsonFileUtils {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final long MAX_JSON_BYTES = 4L * 1024L * 1024L;

    private JsonFileUtils() {
    }

    static <T> T read(Path file, Type type) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            long size = Files.size(file);
            if (size <= 0 || size > MAX_JSON_BYTES) {
                SkinMenuClient.LOGGER.warn("Skipping JSON file outside size limits: {}", file);
                return null;
            }
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            return GSON.fromJson(raw, type);
        } catch (Exception e) {
            SkinMenuClient.LOGGER.warn("Failed to read {}", file, e);
            return null;
        }
    }

    static void writeAtomic(Path dir, Path target, Object value, Type type) {
        Path temp = null;
        try {
            Files.createDirectories(dir);
            temp = Files.createTempFile(dir, target.getFileName().toString() + ".", ".tmp");
            Files.writeString(temp, GSON.toJson(value, type), StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Failed to write {}", target, e);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                }
            }
        }
    }
}
