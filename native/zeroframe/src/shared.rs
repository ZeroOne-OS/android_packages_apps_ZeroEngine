// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! What is looked at on every call of the game, without a lock.

use crate::gl::{GLint, GLsizei, GLuint};
use std::cell::Cell;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU32, AtomicU64, AtomicUsize, Ordering};

macro_rules! shared {
    ($($name:ident $atomic:ident $t:ty;)*) => { $(
        #[derive(Default)]
        pub struct $name($atomic);
        impl $name {
            pub const fn new(v: $t) -> Self {
                Self($atomic::new(v))
            }
            pub fn get(&self) -> $t {
                self.0.load(Ordering::Acquire)
            }
            pub fn set(&self, v: $t) {
                self.0.store(v, Ordering::Release)
            }
        }
    )* };
}
shared! {
    Flag AtomicBool bool;
    Int AtomicI32 i32;
    Name AtomicU32 u32;
    Handle AtomicUsize usize;
    Bits AtomicU64 u64;
}

/// Frames are being made: only then is anything looked at
pub static WORKING: Flag = Flag::new(false);

/// One thread shows the game's frames; others (an ad, a web view) are left alone. Another one takes
/// over when that one has been quiet for a while. 0: nobody.
pub static OWNER: Name = Name::new(0);

/// The game's window and what is drawn into it
pub static GAME: Game = Game {
    surface: Handle::new(0),
    window: Name::new(0),
    w: Int::new(0),
    h: Int::new(0),
    fbo: Name::new(0),
    world: [Name::new(0), Name::new(0)],
    slot: Flag::new(false),
    covered: Flag::new(false),
    taken: Flag::new(false),
    able: Flag::new(false),
};
pub struct Game {
    pub surface: Handle,
    pub window: Name, // what it draws into: 0 is the window
    pub w: Int,
    pub h: Int,
    pub fbo: Name,
    pub world: [Name; 2], // the last two frames without their controls
    pub slot: Flag,       // which of them is next
    pub covered: Flag,    // the whole window was just painted over
    pub taken: Flag,      // the next one is this frame's
    pub able: Flag,
}

impl Game {
    pub fn reset(&self) {
        self.able.set(false);
        self.surface.set(0);
        self.forget();
    }

    /// All but the surface
    pub fn forget(&self) {
        self.able.set(false);
        for f in [&self.covered, &self.taken, &self.slot] {
            f.set(false);
        }
        for n in [&self.window, &self.fbo, &self.world[0], &self.world[1]] {
            n.set(0);
        }
        self.w.set(0);
        self.h.set(0);
    }

    pub fn next_world(&self) -> GLuint {
        self.world[self.slot.get() as usize].get()
    }

    /// Whether this covers all of the window
    pub fn all(&self, left: GLint, bottom: GLint, right: GLint, top: GLint) -> bool {
        left <= 0 && bottom <= 0 && right >= self.w.get() && top >= self.h.get()
    }

    /// The world was put on the window again: what is drawn from now on is on top of it
    pub fn cover(&self) {
        self.covered.set(true);
        self.taken.set(false);
    }
}

/// What the game asked of the display
pub static ASKED: Asked = Asked { interval: Int::new(1), held: Flag::new(false), wish: Bits::new(0), foreign: Int::new(0) };
pub struct Asked {
    pub interval: Int, // of its swaps. 0 drops frames that are not shown yet: ours would be
    pub held: Flag,    // the display waits for each frame because of us
    wish: Bits,        // when it wants its next frame shown, in ms
    pub foreign: Int,  // so many swaps the window's buffers may still hold our frames
}
impl Asked {
    pub fn wish(&self, ms: f64) {
        self.wish.set(ms.to_bits());
    }
    pub fn take_wish(&self) -> f64 {
        let ms = f64::from_bits(self.wish.get());
        self.wish(0.);
        ms
    }
}

thread_local! {
    static INSIDE: Cell<bool> = const { Cell::new(false) };
    static ME: Cell<u32> = const { Cell::new(0) };
}

/// This thread, a number of its own that is never given again
pub fn me() -> u32 {
    static LAST: AtomicU32 = AtomicU32::new(0);
    if ME.get() == 0 {
        ME.set(LAST.fetch_add(1, Ordering::Relaxed) + 1);
    }
    ME.get()
}
pub fn mine() -> bool {
    OWNER.get() == me()
}

/// Our own calls come back through the layer: let them pass
pub fn inside() -> bool {
    INSIDE.get()
}
pub struct Inside(bool);
impl Inside {
    pub fn new() -> Self {
        Inside(INSIDE.replace(true))
    }
}
impl Drop for Inside {
    fn drop(&mut self) {
        INSIDE.set(self.0);
    }
}

/// Whether a draw of so many corners can be one picture over everything
pub fn one_picture(count: GLsizei) -> bool {
    (3..=6).contains(&count)
}
