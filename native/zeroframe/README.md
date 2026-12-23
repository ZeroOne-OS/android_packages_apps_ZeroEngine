<!-- SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
     SPDX-License-Identifier: Apache-2.0 -->
# ZeroFrame

Shows a made frame between every two of a game, for games that draw with OpenGL ES. Ordinary
shaders of our own, no closed driver functions, nothing read back from the GPU.

## Which devices have it

Off by default. A device turns it on with `IS_DEVICE_SUPPORT_ZEROFRAME := true` in its product
makefile, before `zeroengine.mk`. Without that the library is not built into the image, ZeroEngine
hides the feature, and no app is touched.

## How it gets into a game

1. The user turns it on for a game in ZeroEngine (`games/FrameGeneration.kt`), which puts the package
   into `Settings.Global.ZEROFRAME_GAMES` and closes the game.
2. When the game starts, `GraphicsEnvironment` (frameworks/base) names `libzeroframe.so` as its
   OpenGL ES layer. Every other app gets nothing.
3. `egl_layers.cpp` (frameworks/native) loads exactly `/system_ext/lib64/libzeroframe.so`.

While the game is in front ZeroEngine writes `debug.zeroframe.on`, `.hz` (the display's rate),
`.apart` (controls) and `.sign` (the green square). Unset means off.

## Files (`src/`, all Rust; `shaders.rs` holds the GPU's part in GLSL)

- `hooks.rs`: the functions we stand in for, and the way in from Android
- `layer.rs`: which window and thread is the game's, when a frame ends, our own context
- `shared.rs`: what is looked at on every call of the game, in atomics; the rest is behind one lock
- `engine.rs`, `shaders.rs`: makes the frame
- `judge.rs`: whether it is worth it: measures the game by itself first, stops when more frames
  aren't shown or the game suffers
- `pace.rs`, `screen.rs`: when each frame is shown, below about 34 fps, and what the display did
- `gl.rs`, `sys.rs`: the parts of EGL, OpenGL ES and Android that are used

libstd is linked into it, so nothing is shared with what the game brings. The ROM ends the process on
a panic: no unwrap, no index that isn't bounded, and counters that wrap or stop.

## It passes frames on untouched when

the game is fast enough by itself (above 5/8 of the display's rate), too slow (under 22 fps) or
uneven; the window is protected, multisampled, wide colour or deeper than 10 bits; a second window or
thread shows frames beside the game's; the thread is Android's own; anything goes wrong (then for
the rest of the process).

## Tests (`test/`, on a PC with a software driver)

`cases.rs`: what games do: pause and return, lose the context, a second window or thread, no vsync,
their own frame times, buffer age, sRGB, 10 bit. `game.rs`: the picture, the game's state, a GPU that
hangs. `rules.rs`: the judge, and the wishes against a model of the display; needs no driver.
`quality.rs`: made against true frames.
