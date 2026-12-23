// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! The functions we stand in for, and the way into the layer.

#![allow(non_snake_case, clippy::too_many_arguments)]

use crate::gl::*;
use crate::layer::{add_window, frame, keep, lock, remove_window, Show, LAYER};
use crate::shared::{inside, mine, one_picture, Inside, ASKED, GAME, WORKING};
use crate::sys::zlog;
use std::ffi::{c_char, c_void, CStr};

type Ptr = *const c_void;

macro_rules! hooks {
    ($($name:ident($($a:ident: $t:ty),*) $(-> $r:ty)?;)*) => {
        /// The next one below us, driver or layer
        pub mod next {
            use super::*;
            $(pub mod $name {
                use super::*;
                use std::sync::atomic::{AtomicPtr, Ordering};
                static BELOW: AtomicPtr<c_void> = AtomicPtr::new(std::ptr::null_mut());
                pub fn set(f: Ptr) {
                    BELOW.store(f.cast_mut(), Ordering::Release);
                }
                /// Does nothing when there is none.
                ///
                /// # Safety
                /// As for the function itself.
                pub unsafe fn call($($a: $t),*) $(-> $r)? {
                    type F = unsafe extern "C" fn($($t),*) $(-> $r)?;
                    // SAFETY: Android gave us this pointer under the name of this function
                    match unsafe { std::mem::transmute::<*mut c_void, Option<F>>(BELOW.load(Ordering::Acquire)) } {
                        // SAFETY: the caller's part
                        Some(f) => unsafe { f($($a),*) },
                        None => Default::default(),
                    }
                }
            })*
        }

        fn hook(name: &[u8], below: Ptr) -> Ptr {
            $(if name == stringify!($name).as_bytes() {
                next::$name::set(below);
                return $name as *const c_void;
            })*
            below
        }
    };
}

hooks! {
    eglSwapBuffers(d: EGLDisplay, s: EGLSurface) -> EGLBoolean;
    eglSwapBuffersWithDamageKHR(d: EGLDisplay, s: EGLSurface, rects: *const EGLint, n: EGLint) -> EGLBoolean;
    eglDestroyContext(d: EGLDisplay, c: EGLContext) -> EGLBoolean;
    eglTerminate(d: EGLDisplay) -> EGLBoolean;
    eglCreateWindowSurface(d: EGLDisplay, c: EGLConfig, window: EGLNativeWindowType, attributes: *const EGLint) -> EGLSurface;
    eglDestroySurface(d: EGLDisplay, s: EGLSurface) -> EGLBoolean;
    eglQuerySurface(d: EGLDisplay, s: EGLSurface, what: EGLint, value: *mut EGLint) -> EGLBoolean;
    eglSwapInterval(d: EGLDisplay, interval: EGLint) -> EGLBoolean;
    eglPresentationTimeANDROID(d: EGLDisplay, s: EGLSurface, when: EGLnsecsANDROID) -> EGLBoolean;
    glBindFramebuffer(target: GLenum, fbo: GLuint);
    glBlitFramebuffer(a: GLint, b: GLint, c: GLint, d: GLint, x0: GLint, y0: GLint, x1: GLint, y1: GLint, mask: GLbitfield, filter: GLenum);
    glDrawArrays(mode: GLenum, first: GLint, n: GLsizei);
    glDrawElements(mode: GLenum, n: GLsizei, kind: GLenum, at: Ptr);
    glDrawArraysInstanced(mode: GLenum, first: GLint, n: GLsizei, times: GLsizei);
    glDrawElementsInstanced(mode: GLenum, n: GLsizei, kind: GLenum, at: Ptr, times: GLsizei);
    glDrawRangeElements(mode: GLenum, start: GLuint, end: GLuint, n: GLsizei, kind: GLenum, at: Ptr);
    glDrawElementsBaseVertex(mode: GLenum, n: GLsizei, kind: GLenum, at: Ptr, base: GLint);
    glDrawElementsInstancedBaseVertex(mode: GLenum, n: GLsizei, kind: GLenum, at: Ptr, times: GLsizei, base: GLint);
    glDrawArraysIndirect(mode: GLenum, at: Ptr);
    glDrawElementsIndirect(mode: GLenum, kind: GLenum, at: Ptr);
}

// In the order of what is quick to look up: a game asks this thousands of times for one frame
fn watched() -> bool {
    WORKING.get() && GAME.window.get() == 0 && GAME.able.get() && !inside() && mine()
}

// Before each draw. Games put their finished world on the window with one picture that covers it
// all, nothing blended; what comes after that is the controls.
fn before(count: GLsizei) {
    if !watched() {
        return;
    }
    let covers = one_picture(count) && ![GL_BLEND, GL_DEPTH_TEST, GL_SCISSOR_TEST].into_iter().any(enabled) && {
        let [x, y, w, h] = integers(GL_VIEWPORT);
        GAME.all(x, y, x.saturating_add(w), y.saturating_add(h))
    };
    if covers {
        GAME.cover();
    } else if GAME.covered.get() {
        keep();
        GAME.covered.set(false);
    }
}

// A draw of the game, looked at and passed on as it is
macro_rules! draws {
    ($($name:ident($($a:ident: $t:ty),*): $count:expr;)*) => { $(
        unsafe extern "C" fn $name($($a: $t),*) {
            before($count);
            // SAFETY: the game's own call
            unsafe { next::$name::call($($a),*) };
        }
    )* };
}
fn once(n: GLsizei, times: GLsizei) -> GLsizei {
    if times == 1 { n } else { 0 }
}
draws! {
    glDrawArrays(mode: GLenum, first: GLint, n: GLsizei): n;
    glDrawElements(mode: GLenum, n: GLsizei, kind: GLenum, at: Ptr): n;
    glDrawArraysInstanced(mode: GLenum, first: GLint, n: GLsizei, times: GLsizei): once(n, times);
    glDrawElementsInstanced(mode: GLenum, n: GLsizei, kind: GLenum, at: Ptr, times: GLsizei): once(n, times);
    glDrawRangeElements(mode: GLenum, start: GLuint, end: GLuint, n: GLsizei, kind: GLenum, at: Ptr): n;
    glDrawElementsBaseVertex(mode: GLenum, n: GLsizei, kind: GLenum, at: Ptr, base: GLint): n;
    glDrawElementsInstancedBaseVertex(mode: GLenum, n: GLsizei, kind: GLenum, at: Ptr, times: GLsizei, base: GLint): once(n, times);
    glDrawArraysIndirect(mode: GLenum, at: Ptr): 0;
    glDrawElementsIndirect(mode: GLenum, kind: GLenum, at: Ptr): 0;
}

unsafe extern "C" fn glBindFramebuffer(target: GLenum, fbo: GLuint) {
    if !inside() && target != GL_READ_FRAMEBUFFER && mine() {
        GAME.window.set(fbo);
    }
    // SAFETY: the game's own call
    unsafe { next::glBindFramebuffer::call(target, fbo) };
}

unsafe extern "C" fn glBlitFramebuffer(
    a: GLint, b: GLint, c: GLint, d: GLint, x0: GLint, y0: GLint, x1: GLint, y1: GLint, mask: GLbitfield, filter: GLenum,
) {
    if mask & GL_COLOR_BUFFER_BIT != 0 && watched() && GAME.all(x0.min(x1), y0.min(y1), x0.max(x1), y0.max(y1)) {
        GAME.cover();
    }
    // SAFETY: the game's own call
    unsafe { next::glBlitFramebuffer::call(a, b, c, d, x0, y0, x1, y1, mask, filter) };
}

unsafe extern "C" fn eglSwapBuffers(d: EGLDisplay, s: EGLSurface) -> EGLBoolean {
    frame(d, s, Show::Plain)
}

unsafe extern "C" fn eglSwapBuffersWithDamageKHR(d: EGLDisplay, s: EGLSurface, rects: *const EGLint, n: EGLint) -> EGLBoolean {
    // All of the window changes once frames are made
    frame(d, s, if WORKING.get() { Show::Plain } else { Show::Damage(rects, n) })
}

unsafe extern "C" fn eglDestroyContext(d: EGLDisplay, c: EGLContext) -> EGLBoolean {
    if !inside() && c != 0 {
        let mut layer = lock(&LAYER);
        let _i = Inside::new();
        layer.context_ends(c);
    }
    // SAFETY: the game's own call
    unsafe { next::eglDestroyContext::call(d, c) }
}

unsafe extern "C" fn eglTerminate(d: EGLDisplay) -> EGLBoolean {
    if !inside() {
        let mut layer = lock(&LAYER);
        let _i = Inside::new();
        layer.all_ends();
    }
    // SAFETY: the game's own call
    unsafe { next::eglTerminate::call(d) }
}

unsafe extern "C" fn eglCreateWindowSurface(d: EGLDisplay, c: EGLConfig, window: EGLNativeWindowType, attributes: *const EGLint) -> EGLSurface {
    // SAFETY: the game's own call
    let s = unsafe { next::eglCreateWindowSurface::call(d, c, window, attributes) };
    if s != 0 {
        add_window(s, window);
    }
    s
}

unsafe extern "C" fn eglDestroySurface(d: EGLDisplay, s: EGLSurface) -> EGLBoolean {
    if !inside() && s != 0 {
        {
            let mut layer = lock(&LAYER);
            let _i = Inside::new();
            layer.surface_ends(s);
        }
        remove_window(s);
    }
    // SAFETY: the game's own call
    unsafe { next::eglDestroySurface::call(d, s) }
}

// A game that only draws what changed asks how old a buffer's picture is. With our frames in
// between it is not one of its own: it has to draw all of it.
unsafe extern "C" fn eglQuerySurface(d: EGLDisplay, s: EGLSurface, what: EGLint, value: *mut EGLint) -> EGLBoolean {
    if what == EGL_BUFFER_AGE_EXT && !value.is_null() && !inside() && s == GAME.surface.get() && (WORKING.get() || ASKED.foreign.get() > 0) {
        // SAFETY: the game wants its answer there
        unsafe { *value = 0 };
        return 1;
    }
    // SAFETY: the game's own call
    unsafe { next::eglQuerySurface::call(d, s, what, value) }
}

unsafe extern "C" fn eglSwapInterval(d: EGLDisplay, interval: EGLint) -> EGLBoolean {
    let mut interval = interval;
    if !inside() && mine() {
        ASKED.interval.set(interval);
        let hold = WORKING.get() && interval == 0;
        ASKED.held.set(hold);
        if hold {
            interval = 1;
        }
    }
    // SAFETY: only numbers
    unsafe { next::eglSwapInterval::call(d, interval) }
}

unsafe extern "C" fn eglPresentationTimeANDROID(d: EGLDisplay, s: EGLSurface, when: EGLnsecsANDROID) -> EGLBoolean {
    if !inside() && WORKING.get() && mine() && s == GAME.surface.get() {
        ASKED.wish(when as f64 / 1e6);
        return 1;
    }
    // SAFETY: only numbers
    unsafe { next::eglPresentationTimeANDROID::call(d, s, when) }
}

/// Android calls this first
#[unsafe(no_mangle)]
pub extern "C" fn AndroidGLESLayer_Initialize(_id: Ptr, _next: Ptr) {
    zlog!("layer loaded");
}

/// Android asks this for every function: ours when we stand in for it, else the one `below`
///
/// # Safety
/// `name` is a text that ends with a zero, `below` the function of that name or null.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn AndroidGLESLayer_GetProcAddress(name: *const c_char, below: Ptr) -> Ptr {
    if name.is_null() || below.is_null() {
        return below;
    }
    // SAFETY: Android's part, see above
    hook(unsafe { CStr::from_ptr(name) }.to_bytes(), below)
}
