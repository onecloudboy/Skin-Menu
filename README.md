# Skin Menu

Upgrades the in-game Skin Customization screen so you can change your Minecraft skin and cape without leaving the game.

## Features

- Replaces the vanilla `Options > Skin Customization` screen with a tabbed layout: `Skin`, `Cape`, and `Options`.
- Optional Mod Menu integration (opens Skin Menu from Mod Menu's config button, no Fabric API required) with a custom mod logo.
- Interactive 3D player preview with drag rotation, inertia, double-click front reset, head tracking, and compact top-right `Flip`, `Play`/`Pause`, and `Elytra` controls that live-reflect outer skin layers, model type, capes, and elytra wings.
- Skin management:
  - Import 64x64 or 64x32 PNG skins from a local file, direct image URL, or Java Edition player username via `+ Import`, or drag and drop PNG files onto the screen.
  - Auto-detects `Classic` vs `Slim` arm models on import and lets you toggle the model per saved skin.
  - Stores a local skin library under `config/skinmenu/skins/`.
  - Automatically caches previously worn skin URLs in `config/skinmenu/cache.json` (no PNG files downloaded to disk, no entry cap) on startup, world/server join, opening Skin Customization, and applying a skin, including skins changed outside the mod.
  - Supports deleting both saved and cached skins from the menu.
  - Uploads skins directly through the official Minecraft Services API using your active launcher session token, and updates your local player immediately.
- Cape management:
  - Fetches all capes owned on your account and shows cape thumbnails.
  - Equip any owned cape or hide your active cape directly in-game.
- Organizes the `Options` tab with a `Parts` sub-section containing all vanilla toggles (Cape, Jacket, Sleeves, Pants Legs, Hat, and Main Hand), plus a `Cape` sub-section with `Cape on Elytra Only` to automatically toggle the vanilla Cape part based on whether an elytra is equipped.
- Gracefully handles offline sessions by allowing local skin previews without crashing or spamming errors.
- Clean 33px footer with auto-clearing status messages on the left, centered `Done`, and a right-aligned account box with attached profile refresh button that reflects offline status in yellow.
- Prompts with a `"Rejoin?"` pop-up after applying a skin or cape in multiplayer so you can reconnect immediately (skipped on the main menu, offline previews, singleplayer/LAN host worlds, and Realms).

## Requirements

- Minecraft 26.2
- Fabric Loader 0.19.2 or newer
- Java 25

## Building

```bash
gradle build
```

Or with the Gradle wrapper if generated:

```bash
./gradlew build
```

Output JAR: `build/libs/skin-menu-1.5.0-26.2.jar`

## Notes

- Changes made to your skin or cape are sent directly to `api.minecraftservices.com` using your active Minecraft session token. Your token is never written to disk or logged.
- Other players on servers will see your updated skin or cape once they rejoin or Minecraft's session texture cache refreshes.

## License

Licensed under the GNU General Public License v3.0. Preview and footer icon PNGs (`preview_play.png`, `preview_pause.png`, `preview_flip.png`, `preview_user.png`) are rasterized from `halfmage/pixelarticons` under the MIT License (see `src/main/resources/assets/skinmenu/textures/gui/PIXELARTICONS_LICENSE.txt`).
