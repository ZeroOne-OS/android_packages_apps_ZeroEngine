// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! The judge against games that behave in known ways, and the wishes of Pace against a model of a
//! game, a GPU, four buffers and a display with 120 refreshes that takes a frame only when it was
//! drawn 10.3 ms ahead. What Pace learns of a frame it learns two game frames later, and of one in
//! three nothing.
#![allow(dead_code)]

#[path = "../src/judge.rs"]
mod judge;
#[path = "../src/pace.rs"]
mod pace;

use judge::Judge;
use pace::Pace;
use std::collections::VecDeque;

fn main() {
    let wrong = judges() + paces();
    println!("{wrong} wrong");
    std::process::exit(wrong);
}

fn verdict(ok: bool) -> &'static str {
    if ok { "ok" } else { "WRONG" }
}

fn judges() -> i32 {
    let mut wrong = 0;
    // Fps by itself, and while frames are made; whether they should be, and how often it may start
    for (name, own, with, want, most) in [
        ("60 fps, room left", 60., 59., true, 1),
        ("60 fps, no room", 60., 37., false, 4),
        ("120 fps", 120., 60., false, 0),
        ("30 fps, room left", 30., 30., true, 1),
        ("30 fps, a little slower", 30., 26., true, 1),
        ("15 fps", 15., 15., false, 0),
    ] {
        let (mut j, mut t, mut starts, mut on, mut n, mut was) = (Judge::default(), 1000., 0, 0, 0, false);
        while t < 61000. {
            let m = j.frame(t);
            starts += (m && !was) as i32;
            was = m;
            on += m as i32;
            n += 1;
            t += 1000. / if m { with } else { own };
        }
        let share = on as f64 / n as f64;
        let ok = starts <= most && if want { share > 0.9 } else { share < 0.35 };
        println!("judge, {name}: made in {on} of {n} frames, started {starts} times, {}: {}", j.why, verdict(ok));
        wrong += !ok as i32;
    }
    let (mut j, mut t) = (Judge::default(), 1000.);
    for i in 0..200 {
        t += if i % 2 == 1 { 25. } else { 15. };
        j.frame(t);
    }
    t += 2000.;
    for _ in 0..600 {
        t += 8.33;
        j.frame(t);
    }
    println!("judge, loads slowly then 120 fps: {}", verdict(!j.making));
    wrong += j.making as i32;
    // Games that change after 20 s: how soon frames are made all the time again
    for (name, own, with, own2, with2, want, within) in [
        ("limit from 60 to 30", 60., 59., 30., 30., true, 6.),
        ("limit from 30 to 60", 30., 30., 60., 59., true, 6.),
        ("limit from 30 to none", 30., 30., 120., 60., false, 0.),
        ("heavy scene, 60 to 38", 60., 58., 38., 36., true, 6.),
        ("heavy scene, no room any more", 60., 58., 50., 30., false, 0.),
        ("menu at 120, then a race at 30", 120., 60., 30., 30., true, 4.),
    ] {
        let (mut j, mut t, mut off, mut on, mut n) = (Judge::default(), 1000., 21000., 0, 0);
        while t < 61000. {
            let (m, late) = (j.frame(t), t > 21000.);
            if late {
                n += 1;
                on += m as i32;
                off = if m { off } else { t };
            }
            t += 1000. / if late { if m { with2 } else { own2 } } else if m { with } else { own };
        }
        let (share, took) = (on as f64 / n as f64, (off - 21000.) / 1000.);
        let ok = if want { took < within || share > 0.85 } else { share < 0.4 };
        println!("judge, {name}: made in {on} of {n} frames after, last one without after {took:.1} s, {}: {}", j.why, verdict(ok));
        wrong += !ok as i32;
    }
    wrong
}

struct Random(u64);
impl Random {
    fn next(&mut self) -> f64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        (self.0 >> 11) as f64 / (1u64 << 53) as f64
    }
    /// ms, more or less
    fn about(&mut self, ms: f64, jitter: f64) -> f64 {
        let n = (-2. * (1. - self.next()).ln()).sqrt() * (std::f64::consts::TAU * self.next()).cos();
        ms * (jitter * n).exp()
    }
}

#[derive(Clone, Copy)]
struct Play {
    cap: f64,  // fps the game is held to
    then: f64, // and after 8 s, 0: the same
    cpu: f64,
    gpu: f64,
    make: f64,
    jitter: f64,
    told: f64, // what the latch starts from
    miss: f64, // how often the display misses a refresh for reasons of its own
}
#[derive(Clone, Copy)]
struct Buffer {
    ready: f64,
    wish: f64,
    born: f64, // of a real frame: when the game began it
    id: Option<usize>,
}
#[derive(Clone, Copy)]
struct Seen {
    target: f64,
    ready: f64,
    shown: f64,
}
struct Display {
    queue: VecDeque<Buffer>,
    free: u32,
    now: f64,
    shown: f64,
    gap: f64,
    seen: Vec<Seen>,
    miss: f64,
    random: Random,
    sum: f64,
    uneven: f64,
    n: f64,
    delay: f64,
    reals: f64,
}
const V: f64 = 1000. / 120.;
const LATCH: f64 = 10.3;

impl Display {
    fn refresh(&mut self) {
        self.now += V;
        if self.random.next() < self.miss {
            return;
        }
        let vs = self.now;
        let due = |b: &Buffer| b.ready <= vs - LATCH && b.wish <= vs;
        if !self.queue.front().is_some_and(due) {
            return;
        }
        // One that has a wish does not wait behind another that is due as well: the first is lost
        while self.queue.get(1).is_some_and(|b| b.wish > 0. && due(b)) {
            self.queue.pop_front();
            self.free += 1;
        }
        let b = self.queue.pop_front().unwrap();
        self.free += (self.shown > 0.) as u32;
        if let Some(id) = b.id {
            self.seen[id].shown = vs;
        }
        if vs > 5000. {
            let gap = vs - self.shown;
            if self.gap > 0. {
                self.uneven += (gap - self.gap).abs();
            }
            self.gap = gap;
            self.sum += gap;
            self.n += 1.;
            if b.born > 0. {
                self.delay += vs - b.born;
                self.reals += 1.;
            }
        }
        self.shown = vs;
    }
    fn until(&mut self, t: f64) {
        while self.now + V <= t {
            self.refresh();
        }
    }
    fn take(&mut self, t: &mut f64) {
        self.until(*t);
        while self.free == 0 {
            self.refresh();
            *t = t.max(self.now);
        }
        self.free -= 1;
    }
}

/// Frames shown in a second, how much neighbours differ, and from a frame's start to the display
fn run(x: Play, wishes: bool) -> (f64, f64, f64) {
    let mut s = Display {
        queue: VecDeque::new(), free: 4, now: 0., shown: 0., gap: 0., seen: vec![], miss: x.miss, random: Random(3),
        sum: 0., uneven: 0., n: 0., delay: 0., reals: 0.,
    };
    let mut p = Pace::default();
    p.period = V;
    p.latch = x.told;
    let mut r = Random(7);
    let (mut t, mut next, mut gpu, mut told, mut cap) = (0f64, 0f64, 0f64, 0, x.cap);
    while t < 35000. {
        if x.then > 0. && t > 8000. {
            cap = x.then;
        }
        s.take(&mut t);
        let start = t.max(next);
        let step = 1000. / cap;
        next = if next + step > start { next } else { start } + step;
        t = start + r.about(x.cpu, x.jitter);
        s.until(t);
        while told + 2 < s.seen.len() {
            let f = s.seen[told];
            told += 1;
            if f.target > 0. {
                let left = p.ready(f.target, f.ready);
                if told % 3 != 0 && f.shown > 0. {
                    p.shown(f.target, f.shown, left);
                }
            }
        }
        if s.shown > 0. {
            p.anchor = s.shown;
        }
        let (made, real) = p.plan(t).filter(|_| wishes).unwrap_or((0., 0.));
        let done = (gpu.max(start) + r.about(x.gpu, x.jitter)).max(t) + r.about(x.make, x.jitter);
        gpu = done;
        p.drawn(done - t);
        s.seen.push(Seen { target: if made > 0. { made + V / 2. } else { 0. }, ready: done, shown: 0. });
        s.queue.push_back(Buffer { ready: done, wish: made, born: 0., id: Some(s.seen.len() - 1) });
        s.take(&mut t);
        s.queue.push_back(Buffer { ready: done + 0.3, wish: real, born: start, id: None });
        t = t.max(gpu - 30.);
    }
    (1000. * s.n / s.sum, s.uneven / s.n, s.delay / s.reals)
}

fn paces() -> i32 {
    let mut wrong = 0;
    let mut compare = |name: String, x: Play| {
        let (a, b) = (run(x, false), run(x, true));
        let ok = b.0 > a.0 * 0.97 && b.1 < a.1 * 1.05 + 0.2;
        println!(
            "pace, {name:<34} shown {:5.1} -> {:5.1}, neighbours differ {:4.1} -> {:4.1} ms, start to display {:4.1} -> {:4.1} ms: {}",
            a.0, b.0, a.1, b.1, a.2, b.2, verdict(ok)
        );
        wrong += !ok as i32;
    };
    for told in [0., 4., 20.8] {
        for miss in [0., 0.004] {
            for (name, cap, cpu, gpu, make, jitter) in [
                ("60 fps, light", 60., 5., 6., 5., 0.1),
                ("50 fps", 50., 6., 9., 5., 0.1),
                ("45 fps", 45., 6., 10., 5., 0.15),
                ("40 fps", 40., 8., 12., 5., 0.15),
                ("30 fps", 30., 8., 12., 5., 0.15),
                ("30 fps, race", 29.9, 9., 12., 7.5, 0.2),
                ("30 fps, heavy", 30., 10., 20., 7., 0.15),
                ("30 fps, rough", 30., 14., 14., 6., 0.35),
                ("24 fps", 24., 10., 15., 5., 0.15),
                ("GPU full", 60., 6., 24., 5., 0.15),
            ] {
                let x = Play { cap, then: 0., cpu, gpu, make, jitter, told, miss };
                compare(format!("{name}, told {told}, missed {:.1}%", miss * 100.), x);
            }
        }
    }
    // The game changes its pace on the way
    for (cap, then) in [(30., 26.), (33., 28.), (60., 30.), (30., 40.), (30., 33.), (30., 60.), (24., 30.)] {
        let x = Play { cap, then, cpu: 8., gpu: 12., make: 6., jitter: 0.15, told: 0., miss: 0. };
        compare(format!("{cap} to {then} fps"), x);
    }
    wrong
}
