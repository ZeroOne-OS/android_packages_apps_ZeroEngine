// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! The game's frames and the made ones between them.

use crate::engine::{smooth, Clocks, Engine, PARTS};
use crate::gl::*;
use crate::hooks::next;
use crate::judge::Judge;
use crate::screen::Screen;
use crate::shared::{inside, me, mine, Inside, ASKED, GAME, OWNER, WORKING};
use crate::sys::{draws_views, frame_rate, now, property, zlog};
use std::cell::OnceCell;
use std::mem::{take, transmute};
use std::sync::{LazyLock, Mutex, MutexGuard, PoisonError};

/// Without a word from ZeroEngine it does nothing. A build to try it by hand, outside of the system
/// image, is on and shows its sign.
const USUALLY: i32 = option_env!("ZEROFRAME_TRY").is_some() as i32;

pub fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

/// All that only the thread at the end of a frame needs
pub static LAYER: LazyLock<Mutex<Layer>> = LazyLock::new(Default::default);

/// The windows that surfaces were made for
static WINDOWS: Mutex<[(EGLSurface, EGLNativeWindowType); 8]> = Mutex::new([(0, 0); 8]);

pub fn add_window(s: EGLSurface, window: EGLNativeWindowType) {
    if let Some(w) = lock(&WINDOWS).iter_mut().find(|w| w.0 == 0 || w.0 == s) {
        *w = (s, window);
    }
}
pub fn remove_window(s: EGLSurface) {
    lock(&WINDOWS).iter_mut().filter(|w| w.0 == s).for_each(|w| *w = (0, 0));
}

/// What the game drew last, on its way to the display
#[derive(Clone, Copy)]
pub enum Show {
    Plain,
    Damage(*const EGLint, EGLint),
}
impl Show {
    pub fn show(self, d: EGLDisplay, s: EGLSurface) -> EGLBoolean {
        // SAFETY: what the game itself called with
        unsafe {
            match self {
                Show::Plain => next::eglSwapBuffers::call(d, s),
                Show::Damage(rects, n) => next::eglSwapBuffersWithDamageKHR::call(d, s, rects, n),
            }
        }
    }
}

// Things of a context that is not current: deleted once it is
#[derive(Default)]
struct Left {
    context: EGLContext,
    fbo: GLuint,
    world: [GLuint; 2],
}

type CreateSync = unsafe extern "C" fn(EGLDisplay, GLenum, *const EGLint) -> EGLSyncKHR;
type DestroySync = unsafe extern "C" fn(EGLDisplay, EGLSyncKHR) -> EGLBoolean;
type WaitSync = unsafe extern "C" fn(EGLDisplay, EGLSyncKHR, EGLint) -> EGLint;

#[derive(Clone, Copy)]
struct Syncs {
    create: CreateSync,
    destroy: DestroySync,
    wait: WaitSync,
}
impl Syncs {
    fn find() -> Option<Syncs> {
        // SAFETY: the types these names have in eglext.h; null becomes None
        unsafe {
            Some(Syncs {
                create: transmute::<*const _, Option<CreateSync>>(address(c"eglCreateSyncKHR"))?,
                destroy: transmute::<*const _, Option<DestroySync>>(address(c"eglDestroySyncKHR"))?,
                wait: transmute::<*const _, Option<WaitSync>>(address(c"eglWaitSyncKHR"))?,
            })
        }
    }

    fn mark(&self, d: EGLDisplay) -> EGLSyncKHR {
        // SAFETY: a fence takes no attributes
        let s = unsafe { (self.create)(d, EGL_SYNC_FENCE_KHR as GLenum, no_attributes()) };
        glFlush();
        s
    }

    // What was given to the GPU so far is done before what the next context gives it
    fn after(&self, d: EGLDisplay, s: EGLSyncKHR) {
        if s != 0 {
            // SAFETY: a sync of ours, used once
            unsafe {
                (self.wait)(d, s, 0);
                (self.destroy)(d, s);
            }
        }
    }
}

// Our own context and what lives in it
struct Maker {
    display: EGLDisplay,
    context: EGLContext,
    with: EGLContext, // the game's it shares with
    syncs: Syncs,
    engine: Engine,
    frames: u32, // real ones in a row
    done: [GLsync; 2],
    turn: usize,
    clocks: Clocks,
}

impl Maker {
    fn open(d: EGLDisplay, game: EGLContext) -> Option<Maker> {
        let syncs = Syncs::find()?;
        let config = config_of(d, query_context(d, game, EGL_CONFIG_ID)?)?;
        let version = [EGL_CONTEXT_MAJOR_VERSION, 3, EGL_CONTEXT_MINOR_VERSION, 2, EGL_NONE];
        // SAFETY: the list ends with EGL_NONE
        let context = unsafe { eglCreateContext(d, config, game, version.as_ptr()) };
        (context != 0).then(|| Maker {
            display: d,
            context,
            with: game,
            syncs,
            engine: Engine::default(),
            frames: 0,
            done: [0; 2],
            turn: 0,
            clocks: Clocks::default(),
        })
    }

    // Everything in our context is shared with the game's and would live on in there
    fn close(mut self) {
        let d = self.display;
        let (draw, read, was) = (eglGetCurrentSurface(EGL_DRAW), eglGetCurrentSurface(EGL_READ), eglGetCurrentContext());
        if eglMakeCurrent(d, 0, 0, self.context) != 0 {
            self.done.into_iter().for_each(|s| glDeleteSync(s));
            self.clocks.end();
            if self.engine.w != 0 {
                self.engine.end();
            }
            eglMakeCurrent(d, draw, read, was);
        }
        eglDestroyContext(d, self.context);
        eglGetError();
    }

    // The GPU has to be done with the frame before the last one
    fn caught_up(&mut self) -> bool {
        let old = take(&mut self.done[self.turn]);
        if old == 0 {
            return true;
        }
        let r = glClientWaitSync(old, GL_SYNC_FLUSH_COMMANDS_BIT, 250_000_000);
        glDeleteSync(old);
        r == GL_ALREADY_SIGNALED || r == GL_CONDITION_SATISFIED
    }

    fn fit(&mut self, w: i32, h: i32, format: GLenum) -> bool {
        let e = &mut self.engine;
        if e.w == w && e.h == h && e.format == format {
            return true;
        }
        if e.w != 0 {
            e.end();
        }
        let ok = e.start(w, h, format);
        self.frames = 0;
        self.clocks.able();
        zlog!("{} {w}x{h}", if ok { "ready," } else { "cannot start at" });
        ok
    }
}

/// What ZeroEngine wants
struct Wanted {
    on: i32, // 0 never, 1 when it helps, 2 always
    apart: bool,
    split: bool,
    even: bool,
    sign: bool,
    hz: i32, // the display's highest rate in this game
}

/// Of the last two seconds, for the log
#[derive(Default)]
struct Count {
    since: f64,
    real: u32,
    shown: u32,
    kept: u32,
}

pub struct Layer {
    // The game's window as far as only the end of a frame needs it
    pub context: EGLContext, // the one that shows frames
    pub format: GLenum,
    pub unfit: Option<&'static str>, // why frames can't be made for this window
    pub dead: bool,                  // something went wrong: the game goes on without us
    pub polls: u32,
    pub lately: f64, // when the owner showed a frame
    pub screen: Screen,
    maker: Option<Maker>,
    wanted: Wanted,
    count: Count,
    said: &'static str,
    judge: Judge,
    left: Left,
    rate: f32, // what we asked the display for
}

impl Default for Layer {
    fn default() -> Self {
        Layer {
            context: 0,
            format: GL_RGBA8,
            unfit: None,
            dead: false,
            polls: 0,
            lately: 0.,
            screen: Screen::default(),
            maker: None,
            wanted: Wanted { on: 0, apart: true, split: false, even: true, sign: false, hz: 120 },
            count: Count::default(),
            said: "",
            judge: Judge::default(),
            left: Left::default(),
            rate: 0.,
        }
    }
}

/// The window as it is now, before the next thing is drawn on it
pub fn keep() {
    let _i = Inside::new();
    let (read, draw) = (integer(GL_READ_FRAMEBUFFER_BINDING), integer(GL_DRAW_FRAMEBUFFER_BINDING));
    let cut = enabled(GL_SCISSOR_TEST);
    if cut {
        glDisable(GL_SCISSOR_TEST);
    }
    let (w, h) = (GAME.w.get(), GAME.h.get());
    glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, GAME.fbo.get());
    glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, GAME.next_world(), 0);
    glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, read as GLuint);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw as GLuint);
    if cut {
        glEnable(GL_SCISSOR_TEST);
    }
    GAME.taken.set(true);
}

// Whether this window's frames can be copied and drawn without losing anything, and as what
fn fits(d: EGLDisplay, s: EGLSurface) -> Result<GLenum, &'static str> {
    if query_surface(d, s, EGL_PROTECTED_CONTENT_EXT).is_some_and(|v| v != 0) {
        return Err("protected content");
    }
    let srgb = match query_surface(d, s, EGL_GL_COLORSPACE_KHR) {
        Some(EGL_GL_COLORSPACE_SRGB_KHR) => true,
        Some(EGL_GL_COLORSPACE_LINEAR_KHR) | None => false,
        Some(_) => return Err("a wide colour window"),
    };
    let mut format = if srgb { GL_SRGB8_ALPHA8 } else { GL_RGBA8 };
    if let Some(config) = query_surface(d, s, EGL_CONFIG_ID).and_then(|id| config_of(d, id)) {
        if config_attrib(d, config, EGL_SAMPLES).is_some_and(|v| v > 0) {
            return Err("a multisampled window");
        }
        let bits = [EGL_RED_SIZE, EGL_GREEN_SIZE, EGL_BLUE_SIZE].map(|c| config_attrib(d, config, c).unwrap_or(8));
        if bits == [10; 3] && !srgb {
            format = GL_RGB10_A2;
        } else if bits.iter().any(|&b| b > 8) {
            return Err("more colours than can be copied");
        }
    }
    eglGetError();
    Ok(format)
}

impl Layer {
    fn rate(&mut self, fps: f32) {
        if self.rate == fps {
            return;
        }
        self.rate = fps;
        let s = GAME.surface.get();
        lock(&WINDOWS).iter().filter(|w| w.0 == s && w.1 != 0).for_each(|w| frame_rate(w.1, fps));
    }

    // Frames start or stop being made, with the game's surface current
    fn begin(&mut self, d: EGLDisplay) {
        if WORKING.get() {
            return;
        }
        WORKING.set(true);
        // The whole rate of the display, not twice the game's: at 60 for a 30 fps game a frame that is
        // a little late waits twice as long, and the panel changes its mode each time we start and stop
        self.rate(self.wanted.hz as f32);
        if ASKED.interval.get() == 0 {
            // SAFETY: only numbers
            ASKED.held.set(unsafe { next::eglSwapInterval::call(d, 1) } != 0);
        }
    }

    fn stop(&mut self, d: EGLDisplay) {
        if !WORKING.get() {
            return;
        }
        WORKING.set(false);
        if let Some(m) = &mut self.maker {
            m.frames = 0;
        }
        ASKED.foreign.set(8);
        ASKED.wish(0.);
        self.rate(0.);
        if ASKED.held.get() {
            // SAFETY: only numbers
            unsafe { next::eglSwapInterval::call(d, ASKED.interval.get()) };
        }
        ASKED.held.set(false);
    }

    fn die(&mut self, why: &str) {
        zlog!("off: {why} (GL 0x{:x}, EGL 0x{:x})", glGetError(), eglGetError());
        self.dead = true;
        self.stop(eglGetCurrentDisplay());
    }

    // In the game's context: the pictures its world is kept in
    fn prepare(&mut self, w: i32, h: i32) {
        if GAME.fbo.get() != 0 {
            drop_framebuffers(&[GAME.fbo.get()]);
            drop_textures(&[GAME.world[0].get(), GAME.world[1].get()]);
        }
        GAME.forget();
        GAME.w.set(w);
        GAME.h.set(h);
        // The controls can only be kept apart with what OpenGL ES 3 has
        if string(GL_VERSION).strip_prefix("OpenGL ES ").is_none_or(|v| v < "3") {
            return;
        }
        let bound = integer(GL_DRAW_FRAMEBUFFER_BINDING);
        GAME.window.set(bound as GLuint);
        let unit = integer(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0);
        let was = integer(GL_TEXTURE_BINDING_2D);
        let world: [GLuint; 2] = new_textures();
        for (t, at) in world.into_iter().zip(&GAME.world) {
            glBindTexture(GL_TEXTURE_2D, t);
            glTexStorage2D(GL_TEXTURE_2D, 1, self.format, w, h);
            smooth(GL_LINEAR);
            at.set(t);
        }
        glBindTexture(GL_TEXTURE_2D, was as GLuint);
        glActiveTexture(unit as GLenum);
        let [fbo] = new_framebuffers();
        GAME.fbo.set(fbo);
        GAME.able.set(bound != 0 || integer(GL_SAMPLES) == 0);
    }

    fn leave(&mut self) {
        if GAME.fbo.get() != 0 {
            let world = [GAME.world[0].get(), GAME.world[1].get()];
            self.left = Left { context: self.context, fbo: GAME.fbo.get(), world };
        }
    }

    fn clean(&mut self, context: EGLContext) {
        if self.left.context != 0 && self.left.context == context {
            let left = take(&mut self.left);
            drop_framebuffers(&[left.fbo]);
            drop_textures(&left.world);
        }
    }

    // The surface or the thread that shows the game changed: start over. Our own context stays as
    // long as the game's does.
    fn restart(&mut self, thread: u32) {
        WORKING.set(false);
        self.rate(0.);
        self.leave();
        self.clean(eglGetCurrentContext());
        if let Some(m) = &mut self.maker {
            m.frames = 0;
        }
        GAME.reset();
        self.context = 0;
        self.unfit = None;
        self.format = GL_RGBA8;
        ASKED.held.set(false);
        ASKED.wish(0.);
        self.judge = Judge::default();
        OWNER.set(thread);
    }

    pub fn context_ends(&mut self, c: EGLContext) {
        if c == self.context {
            self.restart(0);
        }
        if c == self.left.context {
            self.clean(eglGetCurrentContext());
            self.left = Left::default();
        }
        if let Some(m) = self.maker.take_if(|m| m.with == c) {
            m.close();
        }
    }

    pub fn surface_ends(&mut self, s: EGLSurface) {
        if s == GAME.surface.get() {
            self.restart(0); // away, or a new size
        }
        if s == self.screen.surface {
            self.screen.surface = 0;
        }
    }

    pub fn all_ends(&mut self) {
        self.restart(0);
        if let Some(m) = self.maker.take() {
            m.close();
        }
        self.left = Left::default();
    }

    fn read_wanted(&mut self) {
        let polls = self.polls;
        self.polls = polls.wrapping_add(1);
        if !polls.is_multiple_of(32) {
            return;
        }
        self.wanted = Wanted {
            on: property(c"debug.zeroframe.on", USUALLY), // ZeroEngine turns it on, and off when the phone is hot
            apart: property(c"debug.zeroframe.apart", 1) != 0,
            split: property(c"debug.zeroframe.split", 0) != 0,
            even: property(c"debug.zeroframe.pace", 1) != 0,
            sign: property(c"debug.zeroframe.sign", USUALLY) != 0,
            hz: property(c"debug.zeroframe.hz", 120),
        };
        self.judge.display(self.wanted.hz as f64);
    }

    // The game finished a frame. None: it is to be shown as it is.
    fn finish(&mut self, d: EGLDisplay, surface: EGLSurface, show: Show) -> Option<EGLBoolean> {
        let (t, context) = (now(), eglGetCurrentContext());
        if context == 0 {
            return None;
        }
        if !mine() || surface != GAME.surface.get() {
            if t - self.lately < 1500. && GAME.surface.get() != 0 {
                // A second window beside the game's: what is drawn can't be told apart any more
                if mine() {
                    GAME.able.set(false);
                    GAME.covered.set(false);
                }
                return None;
            }
            self.restart(me());
            GAME.surface.set(surface);
            self.context = context;
            match fits(d, surface) {
                Ok(format) => self.format = format,
                Err(why) => {
                    self.unfit = Some(why);
                    zlog!("not for this window: {why}");
                }
            }
        }
        self.lately = t;
        self.clean(context);
        if ASKED.foreign.get() > 0 && !WORKING.get() {
            ASKED.foreign.set(ASKED.foreign.get() - 1);
        }
        self.read_wanted();
        let (on, helps) = (self.wanted.on, self.judge.frame(t));
        if on == 1 && self.unfit.is_none() && self.said != self.judge.why {
            self.said = self.judge.why;
            zlog!("{}, the game by itself {:.1} fps", self.said, self.judge.base);
        }
        let size = |what| query_surface(d, surface, what).unwrap_or(0);
        let want = self.unfit.is_none() && (on == 2 || (on == 1 && helps));
        let (w, h) = if want { (size(EGL_WIDTH), size(EGL_HEIGHT)) } else { (0, 0) };
        if w < 256 || h < 256 {
            self.stop(d);
            self.count = Count::default();
            self.forget_times();
            return None;
        }
        if context != self.context {
            self.leave();
            GAME.forget();
            self.context = context;
        }
        if w != GAME.w.get() || h != GAME.h.get() {
            self.prepare(w, h);
        }
        if let Some(m) = self.maker.take_if(|m| m.with != context) {
            m.close();
        }
        if self.maker.is_none() {
            self.maker = Maker::open(d, context);
        }
        let Some(mut m) = self.maker.take() else {
            self.die("no context of our own");
            return None;
        };
        let result = self.switch(d, surface, show, t, (w, h), &mut m);
        self.maker = Some(m);
        result
    }

    // To our own context and back
    fn switch(&mut self, d: EGLDisplay, surface: EGLSurface, show: Show, t: f64, size: (i32, i32), m: &mut Maker) -> Option<EGLBoolean> {
        let before = WORKING.get();
        if before && GAME.covered.get() {
            keep(); // nothing came on top
        }
        let world = if before && self.wanted.apart && GAME.taken.get() { GAME.next_world() } else { 0 };
        GAME.covered.set(false);
        GAME.taken.set(false);
        self.begin(d);

        let (draw, read) = (eglGetCurrentSurface(EGL_DRAW), eglGetCurrentSurface(EGL_READ));
        let theirs = m.syncs.mark(d);
        if eglMakeCurrent(d, surface, surface, m.context) == 0 {
            self.die("can't switch");
            eglMakeCurrent(d, draw, read, self.context);
            return None;
        }
        m.syncs.after(d, theirs);
        let ok = m.fit(size.0, size.1, self.format) && m.caught_up() && glGetGraphicsResetStatus() == GL_NO_ERROR;
        let (result, ok) = if ok { self.two(d, surface, t, world, m) } else { (1, false) };
        if ok {
            m.done[m.turn] = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        }
        m.turn ^= 1;
        let result = if result != 0 { show.show(d, surface) } else { result };
        let ours = m.syncs.mark(d);
        if !ok {
            self.die("an error while making a frame");
        }
        if eglMakeCurrent(d, draw, read, self.context) == 0 {
            self.die("can't switch back");
        }
        m.syncs.after(d, ours);
        if world != 0 {
            GAME.slot.set(!GAME.slot.get());
        }
        self.count.shown += 1;
        self.count.real += 1;
        self.count.kept += (world != 0) as u32;
        self.report(t, m);
        Some(result)
    }

    // Shows the frame between this one and the one before, and puts this one back on the window.
    // Returns what the swap did, and whether all went well.
    fn two(&mut self, d: EGLDisplay, surface: EGLSurface, t: f64, world: GLuint, m: &mut Maker) -> (EGLBoolean, bool) {
        self.screen.follow(d, surface);
        self.screen.learn(d, surface);
        let plan = self.screen.pace.plan(t).filter(|_| self.wanted.even);
        let (mut first, mut second) = plan.unwrap_or((0., 0.));
        m.frames = m.frames.saturating_add(1);
        let make = m.frames >= 2;
        // A game that keeps its own times: ours goes there, its own half a frame later
        let asked = ASKED.take_wish();
        if asked > 0. {
            first = asked;
            second = asked + if make { self.screen.pace.interval / 2. } else { 0. };
        } else if !make {
            second = 0.;
        }
        let own = asked <= 0.;
        if make {
            m.clocks.start();
        }
        let e = &mut m.engine;
        e.take(world, &mut m.clocks);
        let mut result = 1;
        if make {
            e.make(0, 0.5, &mut m.clocks);
            if self.wanted.split {
                e.half(0);
            }
            if self.wanted.sign {
                e.sign();
            }
            self.screen.remember(d, surface, t, true, first, own);
            result = Show::Plain.show(d, surface);
            self.count.shown += 1;
            e.show(0);
            if self.wanted.sign {
                e.sign();
            }
            m.clocks.lap();
        }
        m.clocks.read();
        self.screen.remember(d, surface, t, false, second, own);
        (result, glGetError() == GL_NO_ERROR)
    }

    fn forget_times(&mut self) {
        if let Some(m) = &mut self.maker {
            m.clocks.forget();
        }
    }

    fn report(&mut self, t: f64, m: &mut Maker) {
        let n = &mut self.count;
        if n.since == 0. {
            n.since = t;
        }
        if t - n.since < 2000. {
            return;
        }
        let s = (t - n.since) / 1e3;
        let g: [f64; PARTS] = m.clocks.ms.map(|ms| if m.clocks.frames > 0 { ms / m.clocks.frames as f64 } else { 0. });
        let (seen, p) = (take(&mut self.screen.tally), &self.screen.pace);
        if seen.gaps > 0 {
            zlog!(
                "on the display {:.1} fps ({} seen, {} dropped, {} unknown), neighbours differ {:.1} ms, wishes for {} of {}, \
                 drawn after {:.1} ms, needed {:.1} ms ahead, least left {:.1} ms, refresh {:.2} ms",
                1000. * seen.gaps as f64 / seen.sum, seen.seen, seen.dropped, seen.missed, seen.uneven / seen.gaps as f64,
                seen.wishes, n.shown, p.lead, p.latch, if p.least < 1e8 { p.least } else { 0. }, p.period
            );
        }
        zlog!(
            "game {:.1} fps (by itself {:.1}), shown {:.1}, GPU {:.2} ms: take {:.2} search {:.2} choose {:.2} controls {:.2} \
             draw {:.2} show {:.2}, controls {}, {}x{}",
            n.real as f64 / s, self.judge.base, n.shown as f64 / s, g.iter().sum::<f64>(), g[0], g[1], g[2], g[3], g[4], g[5],
            if n.kept * 2 > n.real { "apart" } else { "inside" }, m.engine.w, m.engine.h
        );
        *n = Count { since: t, ..Default::default() };
        m.clocks.forget();
    }
}

/// The end of a frame of whatever draws here
pub fn frame(d: EGLDisplay, s: EGLSurface, show: Show) -> EGLBoolean {
    thread_local! {
        static VIEWS: OnceCell<bool> = const { OnceCell::new() };
    }
    // The app's own menus and dialogs are drawn by Android on this thread, not by a game
    if inside() || VIEWS.with(|v| *v.get_or_init(draws_views)) {
        return show.show(d, s);
    }
    let shown = match LAYER.try_lock() {
        Ok(mut layer) if !layer.dead => {
            let _i = Inside::new();
            layer.finish(d, s, show)
        }
        _ => None,
    };
    shown.unwrap_or_else(|| show.show(d, s))
}
