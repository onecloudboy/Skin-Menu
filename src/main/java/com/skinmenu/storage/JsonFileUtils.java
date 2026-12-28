package com.skinmenu.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.skinmenu.SkinMenuClient;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class JsonFileUtils {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private JsonFileUtils() {
    }

    static <T> T read(Path file, Type type) {
        if (!Files.exists(file)) {
            return null;
        }
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            return GSON.fromJson(raw, type);
        } catch (Exception e) {
            SkinMenuClient.LOGGER.warn("Failed to read {}", file, e);
            return null;
        }
    }

    static void writeAtomic(Path dir, Path target, Object value, Type type) {
        try {
            Files.createDirectories(dir);
            Path temp = target.resolveSibling(target.getFileName().toString() + ".tmp");
            Files.writeString(temp, GSON.toJson(value, type), StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Failed to write {}", target, e);
        }
    }
}
