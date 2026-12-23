// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! When frames are shown: tells the display when to, and looks up afterwards what it did.

use crate::gl::*;
use crate::hooks::next;
use crate::pace::Pace;
use std::mem::transmute;

type Wish = unsafe extern "C" fn(EGLDisplay, EGLSurface, EGLnsecsANDROID) -> EGLBoolean;
type NextId = unsafe extern "C" fn(EGLDisplay, EGLSurface, *mut u64) -> EGLBoolean;
type Times = unsafe extern "C" fn(EGLDisplay, EGLSurface, u64, EGLint, *const EGLint, *mut EGLnsecsANDROID) -> EGLBoolean;
type Timing = unsafe extern "C" fn(EGLDisplay, EGLSurface, EGLint, *const EGLint, *mut EGLnsecsANDROID) -> EGLBoolean;

#[derive(Clone, Copy)]
pub struct Functions {
    pub wish: Wish,
    pub id: NextId,
    pub times: Times,
    pub timing: Timing,
}

/// Android remembers the last eight frames and no more
const KNOWN: u32 = 8;

#[derive(Clone, Copy, Default)]
struct Frame {
    id: u64,
    from: f64,
    made: bool,
    target: f64,
    spare: f64,
}

/// What the display really did, for the log
#[derive(Default)]
pub struct Tally {
    pub sum: f64,
    pub uneven: f64,
    pub gaps: u32,
    pub wishes: u32,
    pub seen: u32,
    pub dropped: u32,
    pub missed: u32,
}

#[derive(Default)]
pub struct Screen {
    pub surface: EGLSurface,
    pub with: Option<Functions>, // None: this window can't tell
    pub pace: Pace,
    pub tally: Tally,
    frames: [Frame; 16],
    // Frames handed over, and of how many it is known when they were drawn, and shown
    put: u32,
    drew: u32,
    got: u32,
    polls: u32,
    shown: f64,
    gap: f64,
}

impl Screen {
    pub fn follow(&mut self, d: EGLDisplay, surface: EGLSurface) {
        if self.surface == surface {
            return;
        }
        *self = Screen { surface, ..Default::default() };
        let have = egl_string(d, EGL_EXTENSIONS);
        if !have.contains("EGL_ANDROID_get_frame_timestamps") || !have.contains("EGL_ANDROID_presentation_time") {
            return;
        }
        // SAFETY: the types these names have in eglext.h; null becomes None
        let (wish, id, times, timing) = unsafe {
            (
                transmute::<*const _, Option<Wish>>(address(c"eglPresentationTimeANDROID")),
                transmute::<*const _, Option<NextId>>(address(c"eglGetNextFrameIdANDROID")),
                transmute::<*const _, Option<Times>>(address(c"eglGetFrameTimestampsANDROID")),
                transmute::<*const _, Option<Timing>>(address(c"eglGetCompositorTimingANDROID")),
            )
        };
        let (Some(wish), Some(id), Some(times), Some(timing)) = (wish, id, times, timing) else { return };
        if eglSurfaceAttrib(d, surface, EGL_TIMESTAMPS_ANDROID, 1) != 0 {
            self.with = Some(Functions { wish, id, times, timing });
        } else {
            eglGetError();
        }
    }

    /// Before a swap: remembers the frame, to ask later what became of it. `wish`: when to show it, or
    /// 0. `ours`: it was our choice, not the game's.
    pub fn remember(&mut self, d: EGLDisplay, s: EGLSurface, from: f64, made: bool, wish: f64, ours: bool) {
        let ns = (wish * 1e6) as EGLnsecsANDROID;
        let Some(with) = self.with else {
            if wish > 0. {
                // SAFETY: only numbers
                unsafe { next::eglPresentationTimeANDROID::call(d, s, ns) };
            }
            return;
        };
        let mut id = 0;
        // SAFETY: one value is written
        if unsafe { (with.id)(d, s, &mut id) } != 0 {
            let target = if ours && wish > 0. { wish + self.pace.period / 2. } else { 0. };
            self.frames[self.put as usize % 16] = Frame { id, from, made, target, spare: 0. };
            self.put = self.put.wrapping_add(1);
        }
        // SAFETY: only numbers
        if wish > 0. && unsafe { (with.wish)(d, s, ns) } != 0 {
            self.tally.wishes += 1;
        }
    }

    pub fn learn(&mut self, d: EGLDisplay, s: EGLSurface) {
        let Some(with) = self.with else { return };
        if self.polls.is_multiple_of(16) {
            let mut ns = 0;
            // SAFETY: one name is read, one value written
            if unsafe { (with.timing)(d, s, 1, &EGL_COMPOSITE_INTERVAL_ANDROID, &mut ns) } != 0 && ns > 0 {
                self.pace.period = ns as f64 / 1e6;
            }
        }
        self.polls = self.polls.wrapping_add(1);
        // When something happened to a frame. Err: nothing is known about it.
        let when = |f: &Frame, what: EGLint| {
            let mut ns = 0;
            // SAFETY: one name is read, one value written
            if unsafe { (with.times)(d, s, f.id, 1, &what, &mut ns) } != 0 { Ok(ns) } else { Err(()) }
        };
        let behind = self.put.wrapping_sub(self.got);
        if behind > KNOWN {
            self.tally.missed += behind - KNOWN;
            self.got = self.put.wrapping_sub(KNOWN);
            self.shown = 0.;
            self.gap = 0.;
        }
        if self.put.wrapping_sub(self.drew) > KNOWN {
            self.drew = self.put.wrapping_sub(KNOWN);
        }
        // When each was drawn is known well before when it was shown
        while self.drew != self.put {
            let f = &mut self.frames[self.drew as usize % 16];
            if f.made {
                match when(f, EGL_RENDERING_COMPLETE_TIME_ANDROID) {
                    Ok(EGL_TIMESTAMP_PENDING_ANDROID) => break,
                    Ok(ns) if ns > 0 => {
                        let at = ns as f64 / 1e6;
                        self.pace.drawn(at - f.from);
                        if f.target > 0. {
                            f.spare = self.pace.ready(f.target, at);
                        }
                    }
                    _ => {}
                }
            }
            self.drew = self.drew.wrapping_add(1);
        }
        while self.got != self.put {
            let f = self.frames[self.got as usize % 16];
            match when(&f, EGL_DISPLAY_PRESENT_TIME_ANDROID) {
                Ok(EGL_TIMESTAMP_PENDING_ANDROID) => break, // still on its way
                Ok(ns) if ns > 0 => self.saw(&f, ns as f64 / 1e6),
                Ok(_) => self.tally.dropped += 1,
                Err(()) => {
                    // Nor is anything known about the time to the next one
                    self.tally.missed += 1;
                    self.shown = 0.;
                    self.gap = 0.;
                }
            }
            self.got = self.got.wrapping_add(1);
        }
        while eglGetError() != EGL_SUCCESS {}
    }

    fn saw(&mut self, f: &Frame, t: f64) {
        self.tally.seen += 1;
        let gap = t - self.shown;
        if f.made && f.target > 0. {
            self.pace.shown(f.target, t, f.spare);
        }
        if self.shown > 0. && gap > 0. && gap < 200. {
            if self.gap > 0. {
                self.tally.uneven += (gap - self.gap).abs();
            }
            self.tally.sum += gap;
            self.tally.gaps += 1;
            self.gap = gap;
        }
        self.shown = t;
        self.pace.anchor = t;
    }
}
