package com.skinmenu.storage;

import java.nio.file.Path;

public final class SkinMenuSettings {
    private record Data(boolean elytraOnlyCape, Boolean savedCapePartBeforeAuto) {
    }

    private final Path configDir;
    private final Path settingsFile;
    private boolean loaded;
    private boolean elytraOnlyCape;
    private Boolean savedCapePartBeforeAuto;

    public SkinMenuSettings(Path configDir) {
        this.configDir = configDir;
        this.settingsFile = configDir.resolve("settings.json");
    }

    public synchronized boolean elytraOnlyCape() {
        if (!this.loaded) {
            load();
        }
        return this.elytraOnlyCape;
    }

    public synchronized Boolean savedCapePartBeforeAuto() {
        if (!this.loaded) {
            load();
        }
        return this.savedCapePartBeforeAuto;
    }

    public synchronized void load() {
        this.loaded = true;
        Data parsed = JsonFileUtils.read(this.settingsFile, Data.class);
        if (parsed != null) {
            this.elytraOnlyCape = parsed.elytraOnlyCape();
            this.savedCapePartBeforeAuto = parsed.savedCapePartBeforeAuto();
        } else {
            this.elytraOnlyCape = false;
            this.savedCapePartBeforeAuto = null;
        }
    }

    public synchronized void enableElytraOnlyCape(boolean currentCapePart) {
        if (!this.loaded) {
            load();
        }
        if (this.elytraOnlyCape && this.savedCapePartBeforeAuto != null) {
            return;
        }
        this.elytraOnlyCape = true;
        if (this.savedCapePartBeforeAuto == null) {
            this.savedCapePartBeforeAuto = currentCapePart;
        }
        save();
    }

    public synchronized Boolean disableElytraOnlyCape() {
        if (!this.loaded) {
            load();
        }
        Boolean toRestore = this.savedCapePartBeforeAuto;
        this.elytraOnlyCape = false;
        this.savedCapePartBeforeAuto = null;
        save();
        return toRestore;
    }

    private void save() {
        JsonFileUtils.writeAtomic(
                this.configDir,
                this.settingsFile,
                new Data(this.elytraOnlyCape, this.savedCapePartBeforeAuto),
                Data.class
        );
    }
}
