// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! An OpenGL ES layer that shows a made frame between every two frames of a game.
//!
//! It sits between the game and the driver (frameworks/native/opengl/libs/EGL/GLES_layers.md) and
//! looks at two things only: what is drawn into the window, to keep a picture of the game's world
//! before its controls come on top, and the end of a frame. The making itself runs in a context of
//! its own, so the game's state is left alone.

mod engine;
mod gl;
mod hooks;
mod judge;
mod layer;
mod pace;
mod screen;
mod shaders;
mod shared;
mod sys;
