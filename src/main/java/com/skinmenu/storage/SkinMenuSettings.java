package com.skinmenu.storage;

import java.nio.file.Path;

public final class SkinMenuSettings {
    private record Data(boolean elytraOnlyCape, Boolean savedCapePartBeforeAuto) {
    }

    private final Path configDir;
    private final Path settingsFile;
    private volatile boolean loaded;
    private volatile boolean elytraOnlyCape;
    private Boolean savedCapePartBeforeAuto;

    public SkinMenuSettings(Path configDir) {
        this.configDir = configDir;
        this.settingsFile = configDir.resolve("settings.json");
    }

    public boolean elytraOnlyCape() {
        if (this.loaded) {
            return this.elytraOnlyCape;
        }
        synchronized (this) {
            if (!this.loaded) {
                load();
            }
            return this.elytraOnlyCape;
        }
    }

    public synchronized void load() {
        Data parsed = JsonFileUtils.read(this.settingsFile, Data.class);
        if (parsed != null) {
            this.elytraOnlyCape = parsed.elytraOnlyCape();
            this.savedCapePartBeforeAuto = parsed.savedCapePartBeforeAuto();
        } else {
            this.elytraOnlyCape = false;
            this.savedCapePartBeforeAuto = null;
        }
        this.loaded = true;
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
