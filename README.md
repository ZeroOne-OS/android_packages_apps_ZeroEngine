# ZeroEngine

Game engine settings for ZeroOne OS, first written for the POCO F7 / Redmi Turbo 4 Pro (onyx). It
replaces GameSpace and NotGameTurbo. The numbers below are the POCO F7's: another device gives its
own in a device config (see [docs/device-config.md](docs/device-config.md)).

- **Games**: the list the framework already reads (`gamespace_game_list`). Installed games are
  added once, new installs too: apps that declare themselves as games, use Play Games Services or
  ship a Unity, Unreal, Godot or Cocos library. A removed game stays removed.
- **Profiles per game**:
  - *Heavy*: Xiaomi's scenario for the heaviest games (mi_thermald scenario 20, yuanshen): CPU
    and GPU run free until the phone body reaches 48 °C.
  - *Performance*: Xiaomi's game thermal profile (mi_thermald scenario 18, tgame): the CPU runs
    free up to a 43.5 °C body. The device's thermal break daemon lifts its limits while the
    screen is touched.
  - *Balanced*: the everyday thermal profile (scenario 0), with its own touch boost.
  - *Battery saver*: the everyday profile and the frame rate capped at 60 fps.

  The profile is also the game's GameManager mode, so games that use the Game Mode API follow it.
- **Thermal profile per app** for everything else: camera, video and navigation get Xiaomi's
  scenarios for them, the rest gets normal. It can also be pinned to normal, game, or no limits.
- **Touch game mode** while a game is in front: 240 Hz reporting (480 Hz super report), and the
  touch tuning per game, manual or an expert preset. It works through the touchfeature HAL or the
  touch nodes in sysfs.
- The foreground app comes from the task stack. A floating window over a game keeps the game in
  front. ZeroEngine runs as the system uid: only system or SystemUI may start a task that stays
  on top.
- **Game panel**: a handle on the screen edge in games (tap to open, drag to move). The panel
  shows the frame rate, board and battery temperature, CPU and GPU load and clock and RAM in use,
  switches the game's profile, and has screenshot, screen recording, do not disturb, an on-screen
  FPS counter or system monitor, brightness lock and touch mode. Do not disturb can also go on by
  itself while playing.
- **System monitor**: every core's clock and load, each cluster's allowed range, GPU clock and
  load, DDR clock, RAM and swap, battery voltage, current and power, and the main temperatures,
  live with a load graph. Over games it is a small readout in the corner.
- **Floating apps**: pinned apps (WhatsApp, Instagram, Telegram and so on) sit on a dock beside
  the panel and in the quick rail; a tap opens one in an LMOFreeform window over the game, which
  stays the front app. The app picker lists the pinned apps first, then every app, and the pin on
  each tile puts it on the dock or takes it off.
- **Polling rate test** and a debug view of the touch modes.

Build it in the tree, which needs `ZeroOneExpressiveUI` from `vendor/support` (the look all ZeroOne apps
share): include `zeroengine.mk` from the device makefile and `BoardConfig.mk` from
the board config, and install the device's `device.json` to `/product/etc/zeroengine/`
([docs/device-config.md](docs/device-config.md)). Without it ZeroEngine runs on what sysfs tells
and leaves the Xiaomi thermal scenarios and the game skin loop off.

## Credits

- Adarsh Grewal ([AdarshGrewal](https://gitlab.com/AdarshGrewal)): NotGameTurbo. Touch game mode,
  the touch tuning, the per-app thermal profiles, the game engine detection and the polling rate
  test first came from it. ZeroEngine is a rewrite with those features.
- The GameSpace authors (Chaldeaprjkt, crDroid, AxionOS): the game list format and the framework
  side of it.

## License

Apache-2.0
