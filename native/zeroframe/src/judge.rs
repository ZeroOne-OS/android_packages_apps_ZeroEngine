// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! Decides when frames are made. First it only watches how fast the game is by itself. Made frames
//! are worth it when the game is steady and slower than the display, and they stay only as long as
//! clearly more is shown than before and the game itself keeps its pace. If not, it is measured by
//! itself again: a game slows down on its own as well, in a heavy scene or with another limit set.
//! Only when it was us the game gets its rest from us, longer each time.

pub struct Judge {
    // The game's own fps outside of these: nothing to gain
    pub fast: f64,
    pub slow: f64,
    /// The game by itself
    pub base: f64,
    pub making: bool,
    pub why: &'static str,
    since: f64,
    until: f64,
    pause: f64,
    // Its fps with us when that began to look wrong, and when to look again
    doubt: f64,
    look: f64,
    frames: u32,
    bad: u32,
    more: u32,
    last: f64,
    longest: f64,
}

impl Default for Judge {
    fn default() -> Self {
        Judge {
            fast: 75.,
            slow: 22.,
            base: 0.,
            making: false,
            why: "watching",
            since: 0.,
            until: 0.,
            pause: 15000.,
            doubt: 0.,
            look: 0.,
            frames: 0,
            bad: 0,
            more: 0,
            last: 0.,
            longest: 0.,
        }
    }
}

impl Judge {
    /// The highest rate the display runs at in this game. Above about 60 % of it there is no room
    /// for a second frame.
    pub fn display(&mut self, hz: f64) {
        self.fast = if (48. ..=480.).contains(&hz) { hz * 0.625 } else { 75. };
    }

    // Two are shown for each one of the game's
    fn costs(&self, with: f64, alone: f64) -> bool {
        2. * with < 1.35 * alone || with < 0.72 * alone || with < self.slow
    }

    fn window(&mut self, t: f64) {
        self.since = t;
        self.frames = 0;
        self.longest = 0.;
    }

    fn no(&mut self, why: &'static str) -> bool {
        self.why = why;
        false
    }

    /// Once per frame of the game, t in ms. Returns whether to make a frame.
    pub fn frame(&mut self, t: f64) -> bool {
        let gap = if self.last > 0. { t - self.last } else { 0. };
        self.last = t;
        if gap > 500. || self.since == 0. {
            // loading, or away
            self.making = false;
            self.doubt = 0.;
            self.bad = 0;
            self.more = 0;
            self.window(t);
            return false;
        }
        self.frames += 1;
        self.longest = self.longest.max(gap);
        let took = t - self.since;
        if took < if self.making { 1500. } else { 1200. } {
            return self.making;
        }
        let fps = self.frames as f64 * 1000. / took;
        let steady = self.longest < 3.5 * took / self.frames as f64;
        self.window(t);
        if self.making {
            self.go_on(t, fps)
        } else {
            self.begin(t, fps, steady)
        }
    }

    fn begin(&mut self, t: f64, fps: f64, steady: bool) -> bool {
        if t < self.until {
            return false;
        }
        if !steady {
            return self.no("uneven");
        }
        if fps > self.fast {
            return self.no("fast enough by itself");
        }
        if fps < self.slow {
            return self.no("too slow");
        }
        if self.doubt > 0. {
            if self.costs(self.doubt, fps) {
                self.doubt = 0.;
                self.until = t + self.pause;
                self.pause = (self.pause * 2.).min(120000.);
                return self.no("costs the game too much");
            }
            self.look = t + 10000.;
        }
        self.doubt = 0.;
        self.base = fps;
        self.bad = 0;
        self.more = 0;
        self.making = true;
        self.why = "making";
        true
    }

    fn go_on(&mut self, t: f64, fps: f64) -> bool {
        self.bad = if self.costs(fps, self.base) { self.bad + 1 } else { 0 };
        // A lot faster now: maybe it does not need us any more
        self.more = if fps > 1.3 * self.base { self.more + 1 } else { 0 };
        if self.bad == 0 && self.pause > 15000. {
            self.pause -= 500.;
        }
        if (self.bad < 2 && self.more < 2) || t < self.look {
            return true;
        }
        self.making = false;
        self.doubt = fps;
        self.no("looking again")
    }
}
