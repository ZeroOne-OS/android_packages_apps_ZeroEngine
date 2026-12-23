// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! The parts of EGL and OpenGL ES that are used here, with the names they have there. What takes no
//! pointer is safe to call: the driver checks the values itself, and without a context it does nothing.

#![allow(non_snake_case, non_camel_case_types)]

use std::ffi::{c_char, c_void, CStr};
use std::ptr::null;

// Displays, surfaces, contexts, configs, syncs and windows belong to the driver: only numbers to us.
pub type EGLDisplay = usize;
pub type EGLSurface = usize;
pub type EGLContext = usize;
pub type EGLConfig = usize;
pub type EGLSyncKHR = usize;
pub type EGLNativeWindowType = usize;
pub type EGLBoolean = u32;
pub type EGLint = i32;
pub type EGLnsecsANDROID = i64;
pub type GLsync = usize;
pub type GLenum = u32;
pub type GLuint = u32;
pub type GLint = i32;
pub type GLsizei = i32;
pub type GLbitfield = u32;
pub type GLboolean = u8;

pub const EGL_NONE: EGLint = 0x3038;
pub const EGL_SUCCESS: EGLint = 0x3000;
pub const EGL_CONFIG_ID: EGLint = 0x3028;
pub const EGL_SAMPLES: EGLint = 0x3031;
pub const EGL_RED_SIZE: EGLint = 0x3024;
pub const EGL_GREEN_SIZE: EGLint = 0x3023;
pub const EGL_BLUE_SIZE: EGLint = 0x3022;
pub const EGL_WIDTH: EGLint = 0x3057;
pub const EGL_HEIGHT: EGLint = 0x3056;
pub const EGL_DRAW: EGLint = 0x3059;
pub const EGL_READ: EGLint = 0x305A;
pub const EGL_EXTENSIONS: EGLint = 0x3055;
pub const EGL_CONTEXT_MAJOR_VERSION: EGLint = 0x3098;
pub const EGL_CONTEXT_MINOR_VERSION: EGLint = 0x30FB;
pub const EGL_PROTECTED_CONTENT_EXT: EGLint = 0x32C0;
pub const EGL_GL_COLORSPACE_KHR: EGLint = 0x309D;
pub const EGL_GL_COLORSPACE_SRGB_KHR: EGLint = 0x3089;
pub const EGL_GL_COLORSPACE_LINEAR_KHR: EGLint = 0x308A;
pub const EGL_BUFFER_AGE_EXT: EGLint = 0x313D;
pub const EGL_SYNC_FENCE_KHR: EGLint = 0x30F9;
pub const EGL_TIMESTAMPS_ANDROID: EGLint = 0x3430;
pub const EGL_COMPOSITE_INTERVAL_ANDROID: EGLint = 0x3432;
pub const EGL_RENDERING_COMPLETE_TIME_ANDROID: EGLint = 0x3435;
pub const EGL_DISPLAY_PRESENT_TIME_ANDROID: EGLint = 0x343A;
pub const EGL_TIMESTAMP_PENDING_ANDROID: EGLnsecsANDROID = -2;

pub const GL_TRIANGLES: GLenum = 0x0004;
pub const GL_COLOR_BUFFER_BIT: GLbitfield = 0x4000;
pub const GL_BLEND: GLenum = 0x0BE2;
pub const GL_DEPTH_TEST: GLenum = 0x0B71;
pub const GL_SCISSOR_TEST: GLenum = 0x0C11;
pub const GL_DITHER: GLenum = 0x0BD0;
pub const GL_VIEWPORT: GLenum = 0x0BA2;
pub const GL_NO_ERROR: GLenum = 0;
pub const GL_VERSION: GLenum = 0x1F02;
pub const GL_EXTENSIONS: GLenum = 0x1F03;
pub const GL_NUM_EXTENSIONS: GLenum = 0x821D;
pub const GL_SAMPLES: GLenum = 0x80A9;
pub const GL_TEXTURE_2D: GLenum = 0x0DE1;
pub const GL_TEXTURE0: GLenum = 0x84C0;
pub const GL_ACTIVE_TEXTURE: GLenum = 0x84E0;
pub const GL_TEXTURE_BINDING_2D: GLenum = 0x8069;
pub const GL_TEXTURE_MIN_FILTER: GLenum = 0x2801;
pub const GL_TEXTURE_MAG_FILTER: GLenum = 0x2800;
pub const GL_TEXTURE_WRAP_S: GLenum = 0x2802;
pub const GL_TEXTURE_WRAP_T: GLenum = 0x2803;
pub const GL_NEAREST: GLenum = 0x2600;
pub const GL_LINEAR: GLenum = 0x2601;
pub const GL_CLAMP_TO_EDGE: GLenum = 0x812F;
pub const GL_RGBA8: GLenum = 0x8058;
pub const GL_SRGB8_ALPHA8: GLenum = 0x8C43;
pub const GL_RGB10_A2: GLenum = 0x8059;
pub const GL_RGBA16F: GLenum = 0x881A;
pub const GL_RG16F: GLenum = 0x822F;
pub const GL_R8: GLenum = 0x8229;
pub const GL_FRAMEBUFFER: GLenum = 0x8D40;
pub const GL_READ_FRAMEBUFFER: GLenum = 0x8CA8;
pub const GL_DRAW_FRAMEBUFFER: GLenum = 0x8CA9;
pub const GL_DRAW_FRAMEBUFFER_BINDING: GLenum = 0x8CA6;
pub const GL_READ_FRAMEBUFFER_BINDING: GLenum = 0x8CAA;
pub const GL_COLOR_ATTACHMENT0: GLenum = 0x8CE0;
pub const GL_FRAMEBUFFER_COMPLETE: GLenum = 0x8CD5;
pub const GL_FRAGMENT_SHADER: GLenum = 0x8B30;
pub const GL_VERTEX_SHADER: GLenum = 0x8B31;
pub const GL_COMPILE_STATUS: GLenum = 0x8B81;
pub const GL_LINK_STATUS: GLenum = 0x8B82;
pub const GL_SYNC_GPU_COMMANDS_COMPLETE: GLenum = 0x9117;
pub const GL_SYNC_FLUSH_COMMANDS_BIT: GLbitfield = 0x0001;
pub const GL_ALREADY_SIGNALED: GLenum = 0x911A;
pub const GL_CONDITION_SATISFIED: GLenum = 0x911C;
pub const GL_TIME_ELAPSED_EXT: GLenum = 0x88BF;
pub const GL_QUERY_RESULT: GLenum = 0x8866;
pub const GL_QUERY_RESULT_AVAILABLE: GLenum = 0x8867;

// SAFETY: these are the functions of libEGL and libGLESv3 as their headers declare them, with the
// driver's handles as numbers of the same size.
unsafe extern "C" {
    pub safe fn eglGetError() -> EGLint;
    pub safe fn eglGetCurrentDisplay() -> EGLDisplay;
    pub safe fn eglGetCurrentContext() -> EGLContext;
    pub safe fn eglGetCurrentSurface(which: EGLint) -> EGLSurface;
    pub safe fn eglMakeCurrent(d: EGLDisplay, draw: EGLSurface, read: EGLSurface, c: EGLContext) -> EGLBoolean;
    pub safe fn eglDestroyContext(d: EGLDisplay, c: EGLContext) -> EGLBoolean;
    pub safe fn eglSurfaceAttrib(d: EGLDisplay, s: EGLSurface, what: EGLint, value: EGLint) -> EGLBoolean;
    pub fn eglCreateContext(d: EGLDisplay, c: EGLConfig, share: EGLContext, attributes: *const EGLint) -> EGLContext;
    pub fn eglChooseConfig(d: EGLDisplay, want: *const EGLint, found: *mut EGLConfig, room: EGLint, n: *mut EGLint) -> EGLBoolean;
    pub fn eglGetConfigAttrib(d: EGLDisplay, c: EGLConfig, what: EGLint, value: *mut EGLint) -> EGLBoolean;
    pub fn eglQuerySurface(d: EGLDisplay, s: EGLSurface, what: EGLint, value: *mut EGLint) -> EGLBoolean;
    pub fn eglQueryContext(d: EGLDisplay, c: EGLContext, what: EGLint, value: *mut EGLint) -> EGLBoolean;
    pub fn eglQueryString(d: EGLDisplay, what: EGLint) -> *const c_char;
    pub fn eglGetProcAddress(name: *const c_char) -> *const c_void;

    pub safe fn glGetError() -> GLenum;
    pub safe fn glFlush();
    pub safe fn glEnable(what: GLenum);
    pub safe fn glDisable(what: GLenum);
    pub safe fn glIsEnabled(what: GLenum) -> GLboolean;
    pub safe fn glViewport(x: GLint, y: GLint, w: GLsizei, h: GLsizei);
    pub safe fn glScissor(x: GLint, y: GLint, w: GLsizei, h: GLsizei);
    pub safe fn glClearColor(r: f32, g: f32, b: f32, a: f32);
    pub safe fn glClear(what: GLbitfield);
    pub safe fn glActiveTexture(unit: GLenum);
    pub safe fn glBindTexture(target: GLenum, t: GLuint);
    pub safe fn glTexStorage2D(target: GLenum, levels: GLsizei, format: GLenum, w: GLsizei, h: GLsizei);
    pub safe fn glTexParameteri(target: GLenum, what: GLenum, value: GLint);
    pub safe fn glBindFramebuffer(target: GLenum, f: GLuint);
    pub safe fn glFramebufferTexture2D(target: GLenum, at: GLenum, kind: GLenum, t: GLuint, level: GLint);
    pub safe fn glCheckFramebufferStatus(target: GLenum) -> GLenum;
    pub safe fn glBlitFramebuffer(
        x0: GLint, y0: GLint, x1: GLint, y1: GLint, tx0: GLint, ty0: GLint, tx1: GLint, ty1: GLint,
        mask: GLbitfield, filter: GLenum,
    );
    pub safe fn glBindVertexArray(a: GLuint);
    pub safe fn glDrawArrays(mode: GLenum, first: GLint, count: GLsizei);
    pub safe fn glUseProgram(p: GLuint);
    pub safe fn glCreateProgram() -> GLuint;
    pub safe fn glDeleteProgram(p: GLuint);
    pub safe fn glAttachShader(p: GLuint, s: GLuint);
    pub safe fn glLinkProgram(p: GLuint);
    pub safe fn glCreateShader(kind: GLenum) -> GLuint;
    pub safe fn glCompileShader(s: GLuint);
    pub safe fn glDeleteShader(s: GLuint);
    pub safe fn glUniform1i(at: GLint, v: GLint);
    pub safe fn glUniform1f(at: GLint, v: f32);
    pub safe fn glUniform2f(at: GLint, x: f32, y: f32);
    pub safe fn glGetGraphicsResetStatus() -> GLenum;
    pub safe fn glBeginQuery(target: GLenum, q: GLuint);
    pub safe fn glEndQuery(target: GLenum);
    pub safe fn glFenceSync(what: GLenum, flags: GLbitfield) -> GLsync;
    // A sync is checked by the driver against those it knows
    pub safe fn glDeleteSync(s: GLsync);
    pub safe fn glClientWaitSync(s: GLsync, flags: GLbitfield, ns: u64) -> GLenum;
    pub fn glGetIntegerv(what: GLenum, v: *mut GLint);
    pub fn glGetString(what: GLenum) -> *const c_char;
    pub fn glGetStringi(what: GLenum, i: GLuint) -> *const c_char;
    pub fn glGetShaderiv(s: GLuint, what: GLenum, v: *mut GLint);
    pub fn glGetProgramiv(p: GLuint, what: GLenum, v: *mut GLint);
    pub fn glGetShaderInfoLog(s: GLuint, room: GLsizei, len: *mut GLsizei, text: *mut c_char);
    pub fn glShaderSource(s: GLuint, n: GLsizei, text: *const *const c_char, len: *const GLint);
    pub fn glGetUniformLocation(p: GLuint, name: *const c_char) -> GLint;
    pub fn glGetQueryObjectuiv(q: GLuint, what: GLenum, v: *mut GLuint);
    pub fn glInvalidateFramebuffer(target: GLenum, n: GLsizei, what: *const GLenum);
    pub fn glGenTextures(n: GLsizei, t: *mut GLuint);
    pub fn glDeleteTextures(n: GLsizei, t: *const GLuint);
    pub fn glGenFramebuffers(n: GLsizei, f: *mut GLuint);
    pub fn glDeleteFramebuffers(n: GLsizei, f: *const GLuint);
    pub fn glGenVertexArrays(n: GLsizei, a: *mut GLuint);
    pub fn glDeleteVertexArrays(n: GLsizei, a: *const GLuint);
    pub fn glGenQueries(n: GLsizei, q: *mut GLuint);
    pub fn glDeleteQueries(n: GLsizei, q: *const GLuint);
}

macro_rules! names {
    ($($make:ident $drop:ident $gl_make:ident $gl_drop:ident;)*) => { $(
        pub fn $make<const N: usize>() -> [GLuint; N] {
            let mut n = [0; N];
            // SAFETY: there is room for N names
            unsafe { $gl_make(N as GLsizei, n.as_mut_ptr()) };
            n
        }
        pub fn $drop(n: &[GLuint]) {
            // SAFETY: as many names are read as there are
            unsafe { $gl_drop(n.len() as GLsizei, n.as_ptr()) };
        }
    )* };
}
names! {
    new_textures drop_textures glGenTextures glDeleteTextures;
    new_framebuffers drop_framebuffers glGenFramebuffers glDeleteFramebuffers;
    new_vertex_arrays drop_vertex_arrays glGenVertexArrays glDeleteVertexArrays;
    new_queries drop_queries glGenQueries glDeleteQueries;
}

/// A value of the current context. Only GL_VIEWPORT has four of what is asked for here.
pub fn integers(what: GLenum) -> [GLint; 4] {
    let mut v = [0; 4];
    // SAFETY: nothing that is asked for has more than four values
    unsafe { glGetIntegerv(what, v.as_mut_ptr()) };
    v
}
pub fn integer(what: GLenum) -> GLint {
    integers(what)[0]
}
pub fn enabled(what: GLenum) -> bool {
    glIsEnabled(what) != 0
}

fn text(p: *const c_char) -> &'static str {
    if p.is_null() {
        return "";
    }
    // SAFETY: the driver's texts end with a zero and stay as long as it does
    unsafe { CStr::from_ptr(p) }.to_str().unwrap_or("")
}
pub fn string(what: GLenum) -> &'static str {
    // SAFETY: returns a text or nothing
    text(unsafe { glGetString(what) })
}
pub fn egl_string(d: EGLDisplay, what: EGLint) -> &'static str {
    // SAFETY: returns a text or nothing
    text(unsafe { eglQueryString(d, what) })
}
pub fn has(extension: &str) -> bool {
    // SAFETY: returns a text or nothing
    (0..integer(GL_NUM_EXTENSIONS)).any(|i| text(unsafe { glGetStringi(GL_EXTENSIONS, i as GLuint) }) == extension)
}
pub fn uniform(p: GLuint, name: &CStr) -> GLint {
    // SAFETY: the name ends with a zero
    unsafe { glGetUniformLocation(p, name.as_ptr()) }
}
pub fn query(q: GLuint, what: GLenum) -> GLuint {
    let mut v = 0;
    // SAFETY: one value is written
    unsafe { glGetQueryObjectuiv(q, what, &mut v) };
    v
}

pub fn query_surface(d: EGLDisplay, s: EGLSurface, what: EGLint) -> Option<EGLint> {
    let mut v = 0;
    // SAFETY: one value is written
    (unsafe { eglQuerySurface(d, s, what, &mut v) } != 0).then_some(v)
}
pub fn query_context(d: EGLDisplay, c: EGLContext, what: EGLint) -> Option<EGLint> {
    let mut v = 0;
    // SAFETY: one value is written
    (unsafe { eglQueryContext(d, c, what, &mut v) } != 0).then_some(v)
}
pub fn config_attrib(d: EGLDisplay, c: EGLConfig, what: EGLint) -> Option<EGLint> {
    let mut v = 0;
    // SAFETY: one value is written
    (unsafe { eglGetConfigAttrib(d, c, what, &mut v) } != 0).then_some(v)
}
pub fn config_of(d: EGLDisplay, id: EGLint) -> Option<EGLConfig> {
    let (want, mut found, mut n) = ([EGL_CONFIG_ID, id, EGL_NONE], 0, 0);
    // SAFETY: the list ends with EGL_NONE and there is room for the one config
    (unsafe { eglChooseConfig(d, want.as_ptr(), &mut found, 1, &mut n) } != 0 && n > 0).then_some(found)
}
/// The function of an extension, or null
pub fn address(name: &CStr) -> *const c_void {
    // SAFETY: the name ends with a zero
    unsafe { eglGetProcAddress(name.as_ptr()) }
}
pub fn no_attributes() -> *const EGLint {
    null()
}
