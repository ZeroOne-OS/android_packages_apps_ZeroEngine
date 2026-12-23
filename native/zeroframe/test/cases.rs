// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! What real games do to a layer: windows that come and go, a second window or thread, sRGB, no
//! waiting for the display, their own times, asking for the age of a buffer. On a PC.
#![allow(dead_code, unused_imports)]

include!("common.rs");
use layer::{lock, Layer, LAYER};
use shared::{Inside, GAME};
use std::thread;
use std::time::Duration;
use sys::now;

const W: i32 = 480;
const H: i32 = 272;
const DT: f32 = 1. / 60.;

/// The driver under the layer
#[derive(Default)]
struct Below {
    interval: EGLint,
    wish: f64,
    watch: bool,
    wishes: Vec<f64>,
    on: Vec<EGLSurface>,
    seen: Vec<Image>,
}
static BELOW: Mutex<Below> = Mutex::new(Below { interval: 1, wish: 0., watch: false, wishes: vec![], on: vec![], seen: vec![] });
static SWAPS: AtomicI32 = AtomicI32::new(0);

extern "C" fn swap(_: EGLDisplay, s: EGLSurface) -> EGLBoolean {
    SWAPS.fetch_add(1, SeqCst);
    let mut b = BELOW.lock().unwrap();
    if b.watch {
        let wish = std::mem::take(&mut b.wish);
        b.wishes.push(wish);
        b.on.push(s);
        b.seen.push(grab_from(0, W, H));
    }
    1
}
extern "C" fn interval(_: EGLDisplay, i: EGLint) -> EGLBoolean {
    BELOW.lock().unwrap().interval = i;
    1
}
extern "C" fn wish(_: EGLDisplay, _: EGLSurface, ns: EGLnsecsANDROID) -> EGLBoolean {
    BELOW.lock().unwrap().wish = ns as f64 / 1e6;
    1
}
unsafe extern "C" fn query(d: EGLDisplay, s: EGLSurface, what: EGLint, v: *mut EGLint) -> EGLBoolean {
    if what == EGL_BUFFER_AGE_EXT {
        unsafe { *v = 7 };
        return 1;
    }
    unsafe { eglQuerySurface(d, s, what, v) }
}
fn below(name: &CStr) -> *const c_void {
    match name.to_bytes() {
        b"eglSwapBuffers" => swap as *const c_void,
        b"eglSwapInterval" => interval as *const c_void,
        b"eglPresentationTimeANDROID" => wish as *const c_void,
        b"eglQuerySurface" => query as *const c_void,
        _ => address(name),
    }
}

fn swaps() -> i32 {
    SWAPS.load(SeqCst)
}
fn watch(on: bool) {
    let mut b = BELOW.lock().unwrap();
    b.watch = on;
    if on {
        b.wishes.clear();
        b.on.clear();
        b.seen.clear();
    }
}
fn layer<T>(f: impl FnOnce(&mut Layer) -> T) -> T {
    f(&mut lock(&LAYER))
}
fn alive() -> bool {
    layer(|l| !l.dead)
}
fn switch(on: i32) {
    ON.store(on, SeqCst);
    layer(|l| l.polls = 0);
}
fn play(g: &Playing, n: i32, t: &mut f32) -> i32 {
    let before = swaps();
    for _ in 0..n {
        *t += DT;
        g.draw(*t, true);
        go::swap(g.d, g.surface);
    }
    swaps() - before
}
fn age(g: &Playing) -> i32 {
    let mut v = -1;
    go::query(g.d, g.surface, EGL_BUFFER_AGE_EXT, &mut v);
    v
}
fn wait(ms: u64) {
    thread::sleep(Duration::from_millis(ms));
}
fn texture_name() -> GLuint {
    let [n] = new_textures();
    drop_textures(&[n]);
    n
}

struct Checks(i32);
impl Checks {
    fn check(&mut self, what: &str, ok: bool) {
        println!("{what:<66} {}", if ok { "ok" } else { "WRONG" });
        self.0 += !ok as i32;
    }
}

fn main() {
    LOUD.store(std::env::args().len() > 1, SeqCst);
    let d = open_display();
    go::through(below);
    let mut c = Checks(0);
    let mut t = 3.;
    one_game(d, &mut c, &mut t);
    srgb_window(d, &mut c, &mut t);
    srgb_engine(d, &mut c);
    ten_bits(d, &mut c, &mut t);
    let g = Playing::new(d, W, H, false);
    play(&g, 6, &mut t);
    eglMakeCurrent(d, 0, 0, 0);
    c.check("the game closes EGL with us in the middle", go::terminate(d) != 0 && layer(|l| l.context) == 0);
    println!("{} wrong", c.0);
    std::process::exit(c.0);
}

fn one_game(d: EGLDisplay, c: &mut Checks, t: &mut f32) {
    let mut g = Playing::new(d, W, H, false);
    c.check("two are shown for each frame of the game", play(&g, 10, t) == 19 && alive());

    go::interval(d, 0);
    c.check("a game without vsync: the display waits while frames are made", BELOW.lock().unwrap().interval == 1);
    switch(0);
    let n = play(&g, 3, t);
    c.check("switched off: one for one again, and its vsync choice is back", n == 3 && BELOW.lock().unwrap().interval == 0);
    go::interval(d, 1);
    switch(2);
    play(&g, 4, t);

    let with_us = age(&g);
    switch(0);
    play(&g, 12, t);
    c.check("buffer age: unknown while frames are made, the driver's afterwards", with_us == 0 && age(&g) == 7);

    switch(2);
    for _ in 0..20 {
        wait(16);
        play(&g, 1, t);
    }
    watch(true);
    wait(16);
    let at = now() + 30.;
    go::wish(d, g.surface, (at * 1e6) as i64);
    play(&g, 1, t);
    watch(false);
    let w = BELOW.lock().unwrap().wishes.clone();
    c.check(
        "a game with its own times: ours at its time, its frame half a frame on",
        w.len() == 2 && (w[0] - at).abs() < 0.01 && w[1] - at > 5. && w[1] - at < 40.,
    );
    switch(0);
    play(&g, 2, t);
    watch(true);
    go::wish(d, g.surface, (at * 1e6) as i64);
    play(&g, 1, t);
    watch(false);
    let w = BELOW.lock().unwrap().wishes.clone();
    c.check("its times go through untouched when no frames are made", w.len() == 1 && (w[0] - at).abs() < 0.01);
    switch(2);
    play(&g, 3, t);

    let small = new_surface(d, g.config, 300, 260, false);
    let mut other = 0;
    watch(true);
    for _ in 0..12 {
        play(&g, 1, t);
        eglMakeCurrent(d, small, small, g.context);
        let b = swaps();
        go::swap(d, small);
        other += swaps() - b;
        eglMakeCurrent(d, g.surface, g.surface, g.context);
    }
    watch(false);
    let main = BELOW.lock().unwrap().on.iter().filter(|&&s| s == g.surface).count();
    c.check("a second window on the same thread is left alone, the game goes on", other == 12 && main == 24 && alive());
    go::destroy_surface(d, small);

    let (run, own) = (AtomicBool::new(true), AtomicI32::new(0));
    let before = swaps();
    thread::scope(|s| {
        s.spawn(|| {
            let b = Playing::new(d, 320, 256, false);
            let mut t = 9.;
            while run.load(SeqCst) {
                t += 0.02;
                b.draw(t, true);
                go::swap(d, b.surface);
                own.fetch_add(1, SeqCst);
            }
            eglMakeCurrent(d, 0, 0, 0);
        });
        play(&g, 15, t);
        run.store(false, SeqCst);
    });
    let more = swaps() - before - 30 - own.load(SeqCst);
    c.check("a second thread with a window of its own is left alone", more.abs() <= 2 && alive());

    let shown = thread::Builder::new()
        .name("RenderThread".into())
        .spawn(move || {
            let b = Playing::new(d, 320, 256, false);
            layer(|l| l.lately = 0.);
            let n = play(&b, 6, &mut 9.);
            eglMakeCurrent(d, 0, 0, 0);
            n
        })
        .unwrap()
        .join()
        .unwrap();
    c.check("Android's own menus and dialogs are left alone", shown == 6);

    let before = texture_name();
    for _ in 0..25 {
        eglMakeCurrent(d, 0, 0, g.context);
        go::destroy_surface(d, g.surface);
        g.surface = new_surface(d, g.config, W, H, false);
        eglMakeCurrent(d, g.surface, g.surface, g.context);
        play(&g, 3, t);
    }
    let after = texture_name();
    let n = play(&g, 5, t);
    c.check("paused and opened again 25 times: goes on, no memory piles up", n == 10 && alive() && after.abs_diff(before) < 60);
    println!("    texture names {before} -> {after}");

    g.end();
    let h = Playing::new(d, W, H, false);
    c.check("a new context after the old one is gone", play(&h, 10, t) == 19 && alive());

    glEnable(0x1234);
    play(&h, 1, t);
    c.check("the game's own GL error is no reason to stop", alive());
    while glGetError() != 0 {}
    h.end();
}

fn srgb_window(d: EGLDisplay, c: &mut Checks, t: &mut f32) {
    let g = Playing::new(d, W, H, true);
    if query_surface(d, g.surface, EGL_GL_COLORSPACE_KHR) != Some(EGL_GL_COLORSPACE_SRGB_KHR) {
        println!("no sRGB window here, not checked");
    } else {
        let n = play(&g, 20, t);
        watch(true);
        play(&g, 1, t);
        watch(false);
        let seen = std::mem::take(&mut BELOW.lock().unwrap().seen);
        let at = |t| {
            g.draw(t, false);
            g.grab()
        };
        let (real, half, old) = (at(*t), at(*t - DT / 2.), at(*t - DT));
        let ok = seen.len() == 2 && psnr(&seen[1], &real) > 60. && psnr(&seen[0], &half) > psnr(&old, &half) + 3.;
        c.check("an sRGB window: the game's frames unchanged, made ones good", n >= 39 && ok && alive());
    }
    g.end();
}

/// The same without an sRGB window of the driver: a framebuffer in its place
fn srgb_engine(d: EGLDisplay, c: &mut Checks) {
    let g = Playing::new(d, W, H, false);
    let _i = Inside::new();
    let (mut e, mut k) = (Engine::default(), Clocks::default());
    let ok = e.start(W, H, GL_SRGB8_ALPHA8);
    let [window, a, b] = [(); 3].map(|_| e.picture(GL_SRGB8_ALPHA8, W, H));
    e.front = window.fbo;
    while glGetError() != 0 {}
    let read = || grab_from(window.fbo, W, H);
    // The game draws as an sRGB window has it: encoded on writing
    let paint = |t: f32, keep: Option<&Picture>| {
        g.paint.world(window.fbo, W, H, t);
        if let Some(p) = keep {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, window.fbo);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, p.fbo);
            glBlitFramebuffer(0, 0, W, H, 0, 0, W, H, GL_COLOR_BUFFER_BIT, GL_NEAREST);
        }
        g.paint.controls(window.fbo, W, H, t);
    };
    let (mut made, mut real, mut was) = (vec![], vec![], vec![]);
    for i in 0..16 {
        let kept = if i % 2 == 0 { &b } else { &a };
        paint(5. + i as f32 / 60., Some(kept));
        match i {
            15 => real = read(),
            14 => was = read(),
            _ => {}
        }
        e.take(kept.tex, &mut k);
        if i > 0 {
            e.make(window.fbo, 0.5, &mut k);
        }
        if i == 15 {
            made = read();
        }
        e.show(window.fbo);
    }
    let again = read();
    paint(5. + 15. / 60. - 1. / 120., None);
    let truth = read();
    let error = glGetError();
    let (r, m, n) = (psnr(&again, &real), psnr(&made, &truth), psnr(&was, &truth));
    println!("    sRGB engine: real {r:.1} dB, made {m:.1} dB, without {n:.1} dB, error {error:x}");
    c.check("sRGB pictures: the game's frame unchanged, the made one good", ok && error == 0 && r > 70. && m > n + 3.);
    eglMakeCurrent(d, 0, 0, 0);
    eglDestroyContext(d, g.context);
}

fn ten_bits(d: EGLDisplay, c: &mut Checks, t: &mut f32) {
    let Some(&config) = configs(d, 10).first() else {
        println!("no 10 bit window here, not checked");
        return;
    };
    let g = Playing::with(d, config, W, H, false);
    let n = play(&g, 12, t);
    watch(true);
    play(&g, 1, t);
    watch(false);
    let seen = std::mem::take(&mut BELOW.lock().unwrap().seen);
    g.draw(*t, false);
    let x = g.grab();
    g.draw(*t, false);
    println!("    10 bit: real {:.1} dB, drawn twice {:.1} dB", psnr(&x, &seen[1]), psnr(&x, &g.grab()));
    let fits = layer(|l| l.unfit.is_none() && l.format == GL_RGB10_A2);
    c.check("a 10 bit window works too", n == 23 && fits && alive());
    g.end();
}
