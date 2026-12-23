// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! A small game on a PC that runs through the layer as Android would do it: a world drawn into a
//! picture, put on the window, the controls on top. Checks what is shown and that the game's state
//! is as it left it. game <width> <height> <frames> [words of: inside split off hang direct blit
//! resize pace nopace]
#![allow(dead_code, unused_imports)]

include!("common.rs");
use layer::{lock, LAYER};
use shared::GAME;
use std::thread::sleep;
use std::time::Duration;
use sys::now;

const DT: f32 = 1. / 60.;
const GL_TIMEOUT_EXPIRED: GLenum = 0x911B;

static HANG: AtomicI32 = AtomicI32::new(i32::MAX);
static WAITS: AtomicI32 = AtomicI32::new(0);
static SHOWN: Mutex<Option<Vec<Image>>> = Mutex::new(None);
static SIZE: [AtomicI32; 2] = [AtomicI32::new(0), AtomicI32::new(0)];

/// In place of the driver's: a GPU that stops answering
#[unsafe(no_mangle)]
unsafe extern "C" fn glClientWaitSync(s: GLsync, flags: GLbitfield, ns: u64) -> GLenum {
    type Wait = unsafe extern "C" fn(GLsync, GLbitfield, u64) -> GLenum;
    if WAITS.fetch_add(1, SeqCst) + 1 >= HANG.load(SeqCst) {
        return GL_TIMEOUT_EXPIRED;
    }
    unsafe { std::mem::transmute::<*const c_void, Wait>(address(c"glClientWaitSync"))(s, flags, ns) }
}

/// A display with 50 refreshes that keeps to the wishes and tells when it showed what
mod panel {
    use super::*;
    pub const V: f64 = 20.;
    #[derive(Default)]
    pub struct Panel {
        pub on: bool,
        wish: f64,
        last: f64,
        frames: Vec<(f64, f64)>, // swapped, shown
    }
    pub static PANEL: Mutex<Panel> = Mutex::new(Panel { on: false, wish: 0., last: 0., frames: vec![] });

    pub fn swap() {
        let mut p = PANEL.lock().unwrap();
        if p.on {
            let t = now();
            let at = ((t + 3.).max(p.wish).max(p.last + V * 0.5) / V).ceil() * V;
            p.frames.push((t, at));
            p.last = at;
            p.wish = 0.;
        }
    }
    pub extern "C" fn wish(_: EGLDisplay, _: EGLSurface, ns: i64) -> EGLBoolean {
        PANEL.lock().unwrap().wish = ns as f64 / 1e6;
        1
    }
    pub unsafe extern "C" fn id(_: EGLDisplay, _: EGLSurface, id: *mut u64) -> EGLBoolean {
        unsafe { *id = PANEL.lock().unwrap().frames.len() as u64 };
        1
    }
    pub unsafe extern "C" fn times(_: EGLDisplay, _: EGLSurface, id: u64, n: EGLint, what: *const EGLint, to: *mut i64) -> EGLBoolean {
        let (swapped, shown) = PANEL.lock().unwrap().frames[id as usize];
        for i in 0..n as usize {
            let ms = if unsafe { *what.add(i) } == EGL_RENDERING_COMPLETE_TIME_ANDROID { swapped + 1. } else { shown };
            unsafe { *to.add(i) = if ms < now() { (ms * 1e6) as i64 } else { EGL_TIMESTAMP_PENDING_ANDROID } };
        }
        1
    }
    pub unsafe extern "C" fn timing(_: EGLDisplay, _: EGLSurface, _: EGLint, _: *const EGLint, to: *mut i64) -> EGLBoolean {
        unsafe { *to = (V * 1e6) as i64 };
        1
    }
    pub fn uneven() -> f64 {
        let p = PANEL.lock().unwrap();
        let half = &p.frames[p.frames.len() / 2..];
        half.windows(3).map(|w| (w[2].1 - 2. * w[1].1 + w[0].1).abs()).sum::<f64>() / (half.len() - 2) as f64
    }
}

extern "C" fn swap(_: EGLDisplay, _: EGLSurface) -> EGLBoolean {
    panel::swap();
    if let Some(shown) = &mut *SHOWN.lock().unwrap() {
        shown.push(grab_from(0, SIZE[0].load(SeqCst), SIZE[1].load(SeqCst)));
    }
    1
}
fn below(name: &CStr) -> *const c_void {
    if name == c"eglSwapBuffers" { swap as *const c_void } else { address(name) }
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let size = |i: usize| args[i].parse::<i32>().expect("a number");
    let (mut w, mut h, frames) = (size(1), size(2), size(3));
    let mode = args.get(4).map_or("", String::as_str);
    let has = |word: &str| mode.contains(word);
    LOUD.store(true, SeqCst);
    APART.store(!has("inside") as i32, SeqCst);
    SPLIT.store(has("split") as i32, SeqCst);
    ON.store(if has("off") { 0 } else { 2 }, SeqCst);
    EVEN.store(!has("nopace") as i32, SeqCst);
    if has("hang") {
        HANG.store(5, SeqCst);
    }
    let note = |w: i32, h: i32| {
        SIZE[0].store(w, SeqCst);
        SIZE[1].store(h, SeqCst);
    };
    note(w, h);

    let d = open_display();
    go::through(below);
    let mut g = Playing::new(d, w, h, false);
    g.way = if has("direct") { Way::Direct } else if has("blit") { Way::Blitted } else { Way::Drawn };
    let paced = has("pace");
    if paced {
        let mut l = lock(&LAYER);
        l.screen.surface = g.surface;
        l.screen.with = Some(screen::Functions { wish: panel::wish, id: panel::id, times: panel::times, timing: panel::timing });
        panel::PANEL.lock().unwrap().on = true;
    }

    let (mut all, mut least, mut real, mut made, mut changed, mut kept) = (0., 99f64, 99f64, 0, 0, 0);
    let mut at = now();
    for i in 0..frames {
        let t = 3. + i as f32 * DT;
        g.draw(t, true);
        // A state that must be the same afterwards
        glActiveTexture(GL_TEXTURE0 + 3);
        glBindTexture(GL_TEXTURE_2D, g.picture.tex);
        glUseProgram(g.paint.world);
        glEnable(GL_BLEND);
        glViewport(1, 2, 33, 44);
        go::bind_framebuffer(GL_FRAMEBUFFER, g.picture.fbo);
        let watch = i >= frames - 6;
        *SHOWN.lock().unwrap() = watch.then(Vec::new);
        if paced {
            at = (at + 80.).max(now());
            sleep(Duration::from_secs_f64((at - now()).max(0.) / 1e3));
        }
        let slot = GAME.slot.get();
        go::swap(d, g.surface);
        kept += (slot != GAME.slot.get()) as i32;
        let now_is = [GL_DRAW_FRAMEBUFFER_BINDING, GL_ACTIVE_TEXTURE, GL_TEXTURE_BINDING_2D, 0x8B8D, 0x85B5].map(integer);
        let was = [g.picture.fbo, GL_TEXTURE0 + 3, g.picture.tex, g.paint.world, g.paint.vao].map(|n| n as i32);
        let same = now_is == was && integers(GL_VIEWPORT) == [1, 2, 33, 44] && enabled(GL_BLEND) && glGetError() == 0;
        changed += (!same || eglGetCurrentContext() != g.context) as i32;
        let shown = SHOWN.lock().unwrap().take().unwrap_or_default();
        if let [between, frame] = &shown[..] {
            let at = |t| {
                g.draw(t, false);
                g.grab()
            };
            let e = psnr(between, &at(t - DT / 2.));
            real = real.min(psnr(frame, &at(t)));
            all += e;
            least = least.min(e);
            made += 1;
        }
        if has("resize") && i == frames / 2 {
            eglMakeCurrent(d, 0, 0, 0);
            let old = g.surface;
            (w, h) = (w * 3 / 4 & !1, h * 3 / 4 & !1);
            note(w, h);
            (g.w, g.h, g.surface) = (w, h, new_surface(d, g.config, w, h, false));
            eglMakeCurrent(d, g.surface, g.surface, g.context);
            go::destroy_surface(d, old);
            g.picture = Engine::default().picture(GL_RGBA8, w, h);
        }
    }
    println!(
        "{mode}: made {made}, mean {:.1} dB, worst {least:.1}, real frames {real:.1} dB, state changed {changed} times, dead {}, controls apart in {kept} of {frames}",
        if made > 0 { all / made as f64 } else { 0. },
        lock(&LAYER).dead as i32,
    );
    if paced {
        println!("{mode}: neighbours differ {:.1} ms", panel::uneven());
    }
    g.end();
    std::process::exit(changed);
}
