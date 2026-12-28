package com.skinmenu.storage;

import java.util.Locale;

public record CachedSkinEntry(
        String id,
        String url,
        String name,
        String variant,
        long firstSeenAt,
        long lastSeenAt
) {
    public boolean isSlim() {
        return "slim".equalsIgnoreCase(variant);
    }

    public CachedSkinEntry withVariant(String newVariant) {
        String normalized = "slim".equalsIgnoreCase(newVariant) ? "slim" : "classic";
        return new CachedSkinEntry(id, url, name, normalized, firstSeenAt, lastSeenAt);
    }

    public CachedSkinEntry withName(String newName) {
        return new CachedSkinEntry(id, url, newName, variant, firstSeenAt, lastSeenAt);
    }

    public CachedSkinEntry withSeen(long seenAt, String newVariantOrNull) {
        String updatedVariant = variant;
        if ("slim".equalsIgnoreCase(newVariantOrNull) || "classic".equalsIgnoreCase(newVariantOrNull)) {
            updatedVariant = newVariantOrNull.toLowerCase(Locale.ROOT);
        }
        return new CachedSkinEntry(id, url, name, updatedVariant, firstSeenAt, Math.max(lastSeenAt, seenAt));
    }
}
