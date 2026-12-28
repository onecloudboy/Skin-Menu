package com.skinmenu.storage;

public record SkinEntry(
        String id,
        String name,
        String fileName,
        String variant,
        long addedAt
) {
    public boolean isSlim() {
        return "slim".equalsIgnoreCase(variant);
    }

    public SkinEntry withVariant(String newVariant) {
        String normalized = "slim".equalsIgnoreCase(newVariant) ? "slim" : "classic";
        return new SkinEntry(id, name, fileName, normalized, addedAt);
    }

    public SkinEntry withName(String newName) {
        return new SkinEntry(id, newName, fileName, variant, addedAt);
    }
}
