# Android (arm64) build and first run

Unofficial port of Sonic Heroes (GameCube NTSC-U, `G9SE8P`). Like the desktop build, no game data is
included: you need your own disc image.

## 1. Build the APK (CI)

`.github/workflows/android.yml` (manual run or push to `main`) needs the repository secret
`GAME_DISC_URL`: a direct download URL of your own `G9SE8P` image. CI uses it only to recompile
`main.dol` into C++ (`ppc/`); the disc is deleted from the runner afterwards. The APK contains code
derived from the game, so keep the artifact private.

The APK ships only our own drawings (`SonicHeroes.pak`: HD font and button art).

## 2. Put your disc on the phone

The game keeps its files in the app's folder on external storage:

    /storage/emulated/0/Android/data/com.heroesrecomp.sonicheroes/files/

Copy your disc image there with adb (name it without spaces, for example `disc.rvz`):

    adb push disc.rvz /storage/emulated/0/Android/data/com.heroesrecomp.sonicheroes/files/

ISO, RVZ, WIA, CISO, GCZ, GCM and WBFS are accepted.

## 3. First launch

The first launch exports the disc to `files/game/` (several minutes, with no on-screen progress). The
export is checked by the recompiled game itself: if `main.dol` does not match the build, the game
stops with a message. Later launches skip the export.

If no disc is found, or it is not `G9SE8P`, the game shows a message and exits.

## Logs and troubleshooting

- `adb logcat -s SDL` and `adb logcat | grep -i sonic`: live output.
- `SonicHeroes.log` in the same folder as above: `adb pull .../files/SonicHeroes.log`.
- The export writes `files/game.partial/` while it runs and renames it to `files/game/` when done.
  If an export was interrupted, the next launch starts it again from zero.

## Known limits

- The menus and HD font load from `SonicHeroes.pak` (copied out of the APK on each start). Without it
  the game still runs, with the system font.
- Updates are not checked on Android: install a new APK to update.
- Shader and pipeline caches are kept under `files/cache/`.
