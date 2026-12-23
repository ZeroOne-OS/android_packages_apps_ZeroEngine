// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

// What the tests share: the layer's own source, a PC in place of Android, and a small game.

#[path = "../src/engine.rs"]
mod engine;
#[path = "../src/gl.rs"]
mod gl;
#[path = "../src/hooks.rs"]
mod hooks;
#[path = "../src/judge.rs"]
mod judge;
#[path = "../src/layer.rs"]
mod layer;
#[path = "../src/pace.rs"]
mod pace;
mod scene;
#[path = "../src/screen.rs"]
mod screen;
#[path = "../src/shaders.rs"]
mod shaders;
#[path = "../src/shared.rs"]
mod shared;
#[path = "../src/sys.rs"]
mod sys;

use engine::{Clocks, Engine, Picture};
use gl::*;
use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::sync::atomic::{AtomicBool, AtomicI32, Ordering::SeqCst};
use std::sync::Mutex;

const GL_SRC_ALPHA: GLenum = 0x0302;
const GL_ONE_MINUS_SRC_ALPHA: GLenum = 0x0303;
const EGL_ALPHA_SIZE: EGLint = 0x3021;

unsafe extern "C" {
    fn glReadPixels(x: GLint, y: GLint, w: GLsizei, h: GLsizei, format: GLenum, kind: GLenum, to: *mut u8);
    safe fn glBlendFunc(from: GLenum, to: GLenum);
    fn eglInitialize(d: EGLDisplay, major: *mut EGLint, minor: *mut EGLint) -> EGLBoolean;
    fn eglCreatePbufferSurface(d: EGLDisplay, c: EGLConfig, attributes: *const EGLint) -> EGLSurface;
}

/// ZeroEngine's switches
static ON: AtomicI32 = AtomicI32::new(2);
static APART: AtomicI32 = AtomicI32::new(1);
static SPLIT: AtomicI32 = AtomicI32::new(0);
static EVEN: AtomicI32 = AtomicI32::new(1);
static LOUD: AtomicBool = AtomicBool::new(false);

#[unsafe(no_mangle)]
unsafe extern "C" fn __android_log_write(_: c_int, _: *const c_char, text: *const c_char) -> c_int {
    if LOUD.load(SeqCst) {
        println!("  log: {}", unsafe { CStr::from_ptr(text) }.to_string_lossy());
    }
    0
}
#[unsafe(no_mangle)]
unsafe extern "C" fn __system_property_get(name: *const c_char, value: *mut c_char) -> c_int {
    let v = match unsafe { CStr::from_ptr(name) }.to_bytes() {
        b"debug.zeroframe.on" => ON.load(SeqCst),
        b"debug.zeroframe.apart" => APART.load(SeqCst),
        b"debug.zeroframe.split" => SPLIT.load(SeqCst),
        b"debug.zeroframe.pace" => EVEN.load(SeqCst),
        b"debug.zeroframe.hz" => 120,
        _ => 0,
    };
    let v = CString::new(v.to_string()).unwrap();
    unsafe { value.copy_from(v.as_ptr(), v.as_bytes_with_nul().len()) };
    v.as_bytes().len() as c_int
}

type Image = Vec<u8>;
fn grab_from(fbo: GLuint, w: i32, h: i32) -> Image {
    let mut v = vec![0; (w * h * 4) as usize];
    let was = integer(GL_READ_FRAMEBUFFER_BINDING) as GLuint;
    glBindFramebuffer(GL_READ_FRAMEBUFFER, fbo);
    unsafe { glReadPixels(0, 0, w, h, 0x1908, 0x1401, v.as_mut_ptr()) }; // GL_RGBA, GL_UNSIGNED_BYTE
    glBindFramebuffer(GL_READ_FRAMEBUFFER, was);
    v
}
/// How alike two pictures are, in dB, where `of` is true
fn likeness(a: &Image, b: &Image, of: impl Fn(usize) -> bool) -> f64 {
    let (mut s, mut n) = (0., 0.);
    for (_, (p, q)) in a.chunks(4).zip(b.chunks(4)).enumerate().filter(|x| of(x.0)) {
        s += (0..3).map(|c| (p[c] as f64 - q[c] as f64).powi(2)).sum::<f64>();
        n += 3.;
    }
    10. * (65025. / (s / n + 1e-3)).log10()
}
fn psnr(a: &Image, b: &Image) -> f64 {
    likeness(a, b, |_| true)
}

fn open_display() -> EGLDisplay {
    type Get = unsafe extern "C" fn(GLenum, usize, *const EGLint) -> EGLDisplay;
    let get: Get = unsafe { std::mem::transmute(address(c"eglGetPlatformDisplayEXT")) };
    unsafe {
        let d = get(0x31DD, 0, no_attributes()); // EGL_PLATFORM_SURFACELESS_MESA
        eglInitialize(d, std::ptr::null_mut(), std::ptr::null_mut());
        d
    }
}
fn configs(d: EGLDisplay, bits: EGLint) -> Vec<EGLConfig> {
    // EGL_SURFACE_TYPE a pbuffer, EGL_RENDERABLE_TYPE OpenGL ES 3
    let want = [0x3033, 1, 0x3040, 0x40, EGL_RED_SIZE, bits, EGL_GREEN_SIZE, bits, EGL_BLUE_SIZE, bits, EGL_NONE];
    let (mut l, mut n) = ([0; 64], 0);
    unsafe { eglChooseConfig(d, want.as_ptr(), l.as_mut_ptr(), 64, &mut n) };
    l[..n as usize].iter().copied().filter(|&c| config_attrib(d, c, EGL_RED_SIZE) == Some(bits)).collect()
}
fn new_surface(d: EGLDisplay, c: EGLConfig, w: i32, h: i32, srgb: bool) -> EGLSurface {
    let a = [EGL_WIDTH, w, EGL_HEIGHT, h, if srgb { EGL_GL_COLORSPACE_KHR } else { EGL_NONE }, EGL_GL_COLORSPACE_SRGB_KHR, EGL_NONE];
    unsafe { eglCreatePbufferSurface(d, c, a.as_ptr()) }
}

/// The functions as a game gets them on Android, through the layer
mod go {
    use super::*;
    type Below = fn(&CStr) -> *const c_void;
    static BELOW: Mutex<Option<Below>> = Mutex::new(None);
    pub fn through(below: Below) {
        *BELOW.lock().unwrap() = Some(below);
        hooks::AndroidGLESLayer_Initialize(std::ptr::null(), std::ptr::null());
    }
    pub fn get(name: &CStr) -> *const c_void {
        let below = BELOW.lock().unwrap().expect("not through the layer yet")(name);
        unsafe { hooks::AndroidGLESLayer_GetProcAddress(name.as_ptr(), below) }
    }
    macro_rules! go {
        ($($name:ident $text:literal ($($a:ident: $t:ty),*) $(-> $r:ty)?;)*) => { $(
            pub fn $name($($a: $t),*) $(-> $r)? {
                static F: std::sync::OnceLock<usize> = std::sync::OnceLock::new();
                let f = *F.get_or_init(|| get($text) as usize);
                unsafe { std::mem::transmute::<*const c_void, unsafe extern "C" fn($($t),*) $(-> $r)?>(f as *const c_void)($($a),*) }
            }
        )* };
    }
    go! {
        swap c"eglSwapBuffers" (d: EGLDisplay, s: EGLSurface) -> EGLBoolean;
        interval c"eglSwapInterval" (d: EGLDisplay, i: EGLint) -> EGLBoolean;
        wish c"eglPresentationTimeANDROID" (d: EGLDisplay, s: EGLSurface, ns: EGLnsecsANDROID) -> EGLBoolean;
        query c"eglQuerySurface" (d: EGLDisplay, s: EGLSurface, what: EGLint, v: *mut EGLint) -> EGLBoolean;
        destroy_context c"eglDestroyContext" (d: EGLDisplay, c: EGLContext) -> EGLBoolean;
        destroy_surface c"eglDestroySurface" (d: EGLDisplay, s: EGLSurface) -> EGLBoolean;
        terminate c"eglTerminate" (d: EGLDisplay) -> EGLBoolean;
        bind_framebuffer c"glBindFramebuffer" (target: GLenum, f: GLuint);
        draw_arrays c"glDrawArrays" (mode: GLenum, first: GLint, n: GLsizei);
        blit c"glBlitFramebuffer" (a: GLint, b: GLint, c: GLint, d: GLint, x: GLint, y: GLint, z: GLint, w: GLint, mask: GLbitfield, filter: GLenum);
    }
}

/// Draws a moment of the street, and the controls. Everything follows from the time.
#[derive(Clone, Copy)]
struct Painter {
    world: GLuint,
    hud: GLuint,
    vao: GLuint,
    fine: i32, // samples for each pixel
}
impl Painter {
    fn new(e: &mut Engine, fine: i32) -> Painter {
        let [vao] = new_vertex_arrays();
        Painter { world: e.program(scene::SCENE), hud: e.program(scene::HUD), vao, fine }
    }
    fn set(&self, p: GLuint, w: i32, h: i32, t: f32) {
        glBindVertexArray(self.vao);
        glViewport(0, 0, w, h);
        glUseProgram(p);
        glUniform2f(uniform(p, c"R"), w as f32, h as f32);
        glUniform1f(uniform(p, c"T"), t);
        glUniform1f(uniform(p, c"S"), 1.);
        glUniform1i(uniform(p, c"L"), self.fine);
    }
    fn world(&self, fbo: GLuint, w: i32, h: i32, t: f32) {
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glDisable(GL_BLEND);
        self.set(self.world, w, h, t);
        glDrawArrays(GL_TRIANGLES, 0, 3);
    }
    fn controls(&self, fbo: GLuint, w: i32, h: i32, t: f32) {
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        self.set(self.hud, w, h, t);
        blended();
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glDisable(GL_BLEND);
    }
}
fn blended() {
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
}

/// How a game puts its world on the window
#[derive(Clone, Copy, PartialEq)]
enum Way {
    Drawn,
    Blitted,
    Direct,
}
struct Playing {
    d: EGLDisplay,
    config: EGLConfig,
    context: EGLContext,
    surface: EGLSurface,
    paint: Painter,
    copy: GLuint,
    picture: Picture,
    w: i32,
    h: i32,
    way: Way,
}
impl Playing {
    fn new(d: EGLDisplay, w: i32, h: i32, srgb: bool) -> Playing {
        let c = configs(d, 8)[0];
        Self::with(d, c, w, h, srgb)
    }
    fn with(d: EGLDisplay, config: EGLConfig, w: i32, h: i32, srgb: bool) -> Playing {
        let version = [EGL_CONTEXT_MAJOR_VERSION, 3, EGL_CONTEXT_MINOR_VERSION, 2, EGL_NONE];
        let context = unsafe { eglCreateContext(d, config, 0, version.as_ptr()) };
        let surface = new_surface(d, config, w, h, srgb);
        assert!(eglMakeCurrent(d, surface, surface, context) != 0, "EGL error {:x}", eglGetError());
        let mut e = Engine::default();
        let (paint, copy, picture) = (Painter::new(&mut e, 1), e.program(shaders::COPY), e.picture(GL_RGBA8, w, h));
        Playing { d, config, context, surface, paint, copy, picture, w, h, way: Way::Drawn }
    }
    /// One frame as a game draws it; not `real`: around the layer
    fn draw(&self, t: f32, real: bool) {
        let (w, h) = (self.w, self.h);
        let to = |f| if real { go::bind_framebuffer(GL_FRAMEBUFFER, f) } else { glBindFramebuffer(GL_FRAMEBUFFER, f) };
        let paint = || if real { go::draw_arrays(GL_TRIANGLES, 0, 3) } else { glDrawArrays(GL_TRIANGLES, 0, 3) };
        glDisable(GL_BLEND);
        glDisable(GL_DEPTH_TEST);
        to(if self.way == Way::Direct { 0 } else { self.picture.fbo });
        self.paint.set(self.paint.world, w, h, t);
        if self.way == Way::Direct {
            glEnable(GL_DEPTH_TEST);
        }
        paint();
        glDisable(GL_DEPTH_TEST);
        match self.way {
            Way::Direct => {}
            Way::Blitted => {
                if real {
                    go::bind_framebuffer(GL_READ_FRAMEBUFFER, self.picture.fbo);
                    go::bind_framebuffer(GL_DRAW_FRAMEBUFFER, 0);
                    go::blit(0, 0, w, h, 0, 0, w, h, GL_COLOR_BUFFER_BIT, GL_NEAREST);
                } else {
                    glBindFramebuffer(GL_READ_FRAMEBUFFER, self.picture.fbo);
                    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0);
                    glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL_COLOR_BUFFER_BIT, GL_NEAREST);
                }
                to(0);
            }
            Way::Drawn => {
                to(0);
                glUseProgram(self.copy);
                glActiveTexture(GL_TEXTURE0);
                glBindTexture(GL_TEXTURE_2D, self.picture.tex);
                glUniform1i(uniform(self.copy, c"A"), 0);
                paint();
            }
        }
        self.paint.set(self.paint.hud, w, h, t);
        blended();
        paint();
    }
    fn grab(&self) -> Image {
        grab_from(0, self.w, self.h)
    }
    fn end(self) {
        eglMakeCurrent(self.d, 0, 0, 0);
        go::destroy_context(self.d, self.context);
        go::destroy_surface(self.d, self.surface);
    }
}
