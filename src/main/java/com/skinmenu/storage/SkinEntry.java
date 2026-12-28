package com.skinmenu.storage;

public record SkinEntry(
        String id,
        String name,
        String fileName,
        String variant,
        long addedAt,
        String hash,
        String sourceUrl
) {
    public boolean isSlim() {
        return "slim".equalsIgnoreCase(variant);
    }

    public SkinEntry withVariant(String newVariant) {
        String normalized = "slim".equalsIgnoreCase(newVariant) ? "slim" : "classic";
        return new SkinEntry(id, name, fileName, normalized, addedAt, hash, sourceUrl);
    }

    public SkinEntry withName(String newName) {
        return new SkinEntry(id, newName, fileName, variant, addedAt, hash, sourceUrl);
    }

    public SkinEntry withHash(String newHash) {
        return new SkinEntry(id, name, fileName, variant, addedAt, newHash, sourceUrl);
    }

    public SkinEntry withSourceUrl(String newSourceUrl) {
        return new SkinEntry(id, name, fileName, variant, addedAt, hash, newSourceUrl);
    }
}
