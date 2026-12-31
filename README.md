# Skin Menu

Upgrades the in-game Skin Customization screen so you can change your Minecraft skin and cape without leaving the game.

## Features

- **In-game skin & cape switching:** Replaces `Options > Skin Customization` with `Skin`, `Cape`, and `Options` tabs (also accessible from Mod Menu, no Fabric API required).
- **Interactive 3D preview:** Drag to rotate, double-click to reset, flip around, toggle a walk animation, and preview capes or elytra.
- **Easy skin imports:** Add PNG skins from a file, direct image link, or player username, or drag and drop PNGs onto the menu.
- **Skin library & history:** Automatically remembers skins you have worn before, detects `Classic` vs `Slim` models, and lets you rename, reorder by dragging, change models, or delete entries.
- **Cape switcher:** View all capes owned on your account and equip or hide them in-game.
- **Cape on Elytra Only:** Automatically turns your cape on while wearing an elytra and off when you take it off, alongside the vanilla skin part toggles.
- **Quick rejoin prompt:** After changing your skin or cape on a multiplayer server, offers to rejoin so other players see the update.
- **Offline preview:** Lets you preview skins locally when offline.

## Requirements

- Minecraft 26.2
- Fabric Loader 0.19.2 or newer
- Java 25

## Building

Requires Gradle 9.9.4 (no wrapper script is included in the repository):

```bash
gradle build
```

Output JAR: `build/libs/skin-menu-1.6.0-26.2.jar`

## Notes

- Changes made to your skin or cape are sent directly to `api.minecraftservices.com` using your active Minecraft session token. Your token is never written to disk or logged.
- Importing by username queries `api.mojang.com` and `sessionserver.mojang.com`, and importing by link connects to the user-supplied HTTPS URL. None of these requests include your session token.
- Other players on servers will see your updated skin or cape once they rejoin or Minecraft's session texture cache refreshes.

## License

Licensed under `GPL-3.0-only`. Preview and footer icon PNGs (`preview_play.png`, `preview_pause.png`, `preview_flip.png`, `preview_user.png`) are rasterized from `halfmage/pixelarticons` under the MIT License (see `src/main/resources/assets/skinmenu/textures/gui/PIXELARTICONS_LICENSE.txt`).
