package com.skinmenu.storage;

import java.util.Locale;

public record CachedSkinEntry(
        String id,
        String url,
        String name,
        String variant,
        long firstSeenAt,
        long lastSeenAt,
        String hash
) {
    public CachedSkinEntry withVariant(String newVariant) {
        String normalized = "slim".equalsIgnoreCase(newVariant) ? "slim" : "classic";
        return new CachedSkinEntry(id, url, name, normalized, firstSeenAt, lastSeenAt, hash);
    }

    public CachedSkinEntry withSeen(long seenAt, String newVariantOrNull) {
        String updatedVariant = variant;
        if ("slim".equalsIgnoreCase(newVariantOrNull) || "classic".equalsIgnoreCase(newVariantOrNull)) {
            updatedVariant = newVariantOrNull.toLowerCase(Locale.ROOT);
        }
        return new CachedSkinEntry(id, url, name, updatedVariant, firstSeenAt, Math.max(lastSeenAt, seenAt), hash);
    }

    public CachedSkinEntry withHash(String newHash) {
        return new CachedSkinEntry(id, url, name, variant, firstSeenAt, lastSeenAt, newHash);
    }
}
