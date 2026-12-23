// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! When the display should show a made frame and the real one after it, so that both stay for the
//! same time. Handed over without a wish they come right after each other and the second one stays
//! until the game is done with the next, which at 30 fps means 8 ms and then 25.
//!
//! A frame has to be drawn a while before the refresh that shows it: SurfaceFlinger puts the screen
//! together ahead of time (latch). Whether the made frames are in time is not guessed but looked up
//! afterwards, and the whole line of frames moves by one refresh when they are not.

/// All times in ms
pub struct Pace {
    /// Of the display. 0: not known, no wishes
    pub period: f64,
    /// A moment something was shown
    pub anchor: f64,
    /// How long before a refresh its frame has to be drawn
    pub latch: f64,
    /// Of the game, smoothed
    pub interval: f64,
    /// From the end of the game's frame until the made one is drawn, smoothed
    pub lead: f64,
    /// The least time a made frame had left lately
    pub least: f64,
    last: f64,
    line: f64,
    tick: f64,
    from: f64,
    late: f64,
    seen: u32,
    hold: u32,
    // The game's mean interval without wishes, since when it is taken, and its mean with wishes when
    // it seemed slower
    before: f64,
    since: f64,
    doubt: f64,
    asked: u32,
    rest: u32,
    // How long frames wait, smoothed, and the interval before a look without wishes
    full: f64,
    was: f64,
    quick: u32,
    deaf: u32,
    wait: u32,
}

impl Default for Pace {
    fn default() -> Self {
        Pace {
            period: 0.,
            anchor: 0.,
            latch: 0.,
            interval: 0.,
            lead: 0.,
            least: 1e9,
            last: 0.,
            line: 0.,
            tick: 0.,
            from: 0.,
            late: 0.,
            seen: 0,
            hold: 0,
            before: 0.,
            since: 0.,
            doubt: 0.,
            asked: 0,
            rest: 0,
            full: 0.,
            was: 0.,
            quick: 0,
            deaf: 0,
            wait: 300,
        }
    }
}

impl Pace {
    pub fn drawn(&mut self, ms: f64) {
        if ms > 0. && ms < 100. {
            let by = if ms > self.lead { 0.25 } else { 0.05 };
            self.lead = if self.lead > 0. { self.lead + (ms - self.lead) * by } else { ms };
        }
    }

    /// A made frame that was to be shown at `target` was drawn at `at`. Returns how much time was left.
    pub fn ready(&mut self, target: f64, at: f64) -> f64 {
        let spare = target - self.latch - at;
        if target < self.from {
            return spare; // from before the line moved
        }
        self.seen += 1;
        self.least = self.least.min(spare);
        self.late = if spare < 0. { self.late + 1. } else { self.late * 0.85 };
        spare
    }

    /// What became of it. Shown a refresh too late although it was drawn in time: in time is earlier.
    /// Shown when it was to be: what it had left was enough, and a bit less may be as well. Without
    /// the way down one bad moment, or a first idea that is too high, would hold every frame back for
    /// good.
    pub fn shown(&mut self, target: f64, at: f64, spare: f64) {
        if target < self.from || self.latch <= 0. {
            return;
        }
        if at > target + 0.5 * self.period {
            if spare > 0. && self.latch < 3. * self.period {
                self.latch += 0.1 * self.period;
            }
        } else {
            self.latch += spare.min(0.);
            self.latch = (self.latch - 0.004 * self.period).max(0.25 * self.period);
        }
    }

    // The refresh for a moment on the line. One that keeps the step is preferred to the nearest, else
    // a line in the middle between two would go back and forth.
    fn refresh(&mut self, t: f64, step: f64) -> f64 {
        let next = self.tick + (step / self.period).round() * self.period;
        let t = if self.tick > 0. && (t - next).abs() < 0.8 * self.period { next } else { t };
        self.tick = self.anchor + ((t - self.anchor) / self.period).round() * self.period;
        self.tick
    }

    fn shift(&mut self, by: f64) {
        self.line += by;
        self.from = self.line - 0.5 * self.period;
        self.least = 1e9;
        self.late = 0.;
        self.seen = 0;
        self.hold = 4;
    }

    fn let_go(&mut self) {
        self.line = 0.;
        self.tick = 0.;
        self.asked = 0;
    }

    fn none(&mut self) -> Option<(f64, f64)> {
        self.let_go();
        self.before = 0.;
        None
    }

    /// The game ended a frame at t. When to show the made one and the real one, or None: both as soon
    /// as possible.
    pub fn plan(&mut self, t: f64) -> Option<(f64, f64)> {
        let gap = t - self.last;
        self.last = t;
        if gap <= 0. || gap > 200. {
            self.interval = 0.;
            return self.none();
        }
        let by = if self.quick > 0 { 0.3 } else { 0.05 };
        self.interval = if self.interval > 0. { self.interval + (gap - self.interval) * by } else { gap };
        let (period, half) = (self.period, self.interval / 2.);
        // Up to 1.75 refreshes for each it is one and then two at best, which is what comes by itself.
        // And with the GPU behind, frames that wait only take buffers away from the game.
        self.rest = self.rest.saturating_sub(1);
        let known = period >= 4. && self.anchor > 0. && self.lead > 0.;
        if !known || half < 1.75 * period || self.lead > self.interval || self.rest > 0 {
            return self.none();
        }
        if !self.worth_it(t) {
            return None;
        }
        if self.quick > 0 {
            self.let_go();
            self.quick -= 1;
            if self.quick == 0 {
                self.before = self.before.min(self.interval);
                let faster = self.interval < 0.94 * self.was;
                self.wait = if faster { 300 } else { (2 * self.wait).min(4800) };
                self.deaf = if faster { 0 } else { self.wait };
            }
            return None;
        }
        if self.latch <= 0. {
            self.latch = 1.25 * period;
        }
        let soonest = t + self.lead + self.latch;
        self.line += half;
        // The game could be faster now, and it is our frames waiting for their time that keep it at
        // its old pace: then they wait longer and longer. A few without wishes show its real one.
        self.full += (self.line - soonest - self.full) * 0.12;
        if self.deaf > 0 {
            self.deaf -= 1;
        } else if self.full > 2. * period {
            self.full = 0.;
            self.was = self.interval;
            self.quick = 10;
            self.line = 0.;
            self.tick = 0.;
            return None;
        }
        if self.line < soonest - 2. * period || self.line > soonest + self.interval + 2. * period {
            // the first, or lost
            self.tick = 0.;
            self.line = soonest;
            self.shift(0.5 * period);
        } else if self.hold > 0 {
            self.hold -= 1;
        } else if self.late >= 2. {
            // more than now and then
            self.shift(period);
        } else if self.seen >= 60 {
            // never later than needed
            if self.least > 1.3 * period {
                self.shift(-period);
            }
            self.least = 1e9;
            self.seen = 0;
        }
        // A wish is the middle of the time before the refresh: early enough for it, too late for the
        // one before
        let made = self.refresh(self.line, half) - 0.5 * period;
        self.line += half;
        let real = self.refresh(self.line, half) - 0.5 * period;
        Some((made, if real - made < 0.5 * period { made + period } else { real }))
    }

    // Waiting must not slow the game down: its mean over a while, first without wishes, then with
    fn worth_it(&mut self, t: f64) -> bool {
        if self.asked == 0 {
            self.since = t;
        }
        self.asked += 1;
        if self.before <= 0. {
            if self.asked <= 40 {
                return false;
            }
            self.before = (t - self.since) / 40.;
            let ours = self.doubt > 1.08 * self.before; // else the game got slower by itself
            self.doubt = 0.;
            if ours {
                self.rest = 900;
                self.none();
                return false;
            }
        } else if self.asked > 90 {
            let mean = (t - self.since) / 90.;
            if mean > 1.08 * self.before {
                self.doubt = mean;
                self.none();
                return false;
            }
        } else {
            return true;
        }
        self.asked = 1;
        self.since = t;
        true
    }
}
