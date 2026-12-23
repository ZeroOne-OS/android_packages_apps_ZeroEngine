// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! What is needed of Android itself: the log, properties, the clock, the name of a thread.

use std::ffi::{c_char, c_int, c_ulong, CStr, CString};

#[repr(C)]
struct Timespec {
    s: i64,
    ns: i64,
}

// SAFETY: functions of bionic and liblog as their headers declare them, for 64 bit
unsafe extern "C" {
    fn __android_log_write(priority: c_int, tag: *const c_char, text: *const c_char) -> c_int;
    fn __system_property_get(name: *const c_char, value: *mut c_char) -> c_int;
    fn clock_gettime(clock: c_int, t: *mut Timespec) -> c_int;
    fn prctl(what: c_int, ...) -> c_int;
}

pub fn log(text: String) {
    const INFO: c_int = 4;
    let Ok(text) = CString::new(text) else { return };
    // SAFETY: both texts end with a zero
    unsafe { __android_log_write(INFO, c"ZeroFrame".as_ptr(), text.as_ptr()) };
}
macro_rules! zlog {
    ($($a:tt)*) => { $crate::sys::log(format!($($a)*)) };
}
pub(crate) use zlog;

pub fn property(name: &CStr, otherwise: i32) -> i32 {
    let mut v = [0; 92]; // PROP_VALUE_MAX
    // SAFETY: there is room for the longest value there can be
    if unsafe { __system_property_get(name.as_ptr(), v.as_mut_ptr()) } <= 0 {
        return otherwise;
    }
    // SAFETY: the value ends with a zero
    unsafe { CStr::from_ptr(v.as_ptr()) }.to_str().ok().and_then(|v| v.trim().parse().ok()).unwrap_or(0)
}

/// CLOCK_MONOTONIC in ms, the clock the display's times are given in
pub fn now() -> f64 {
    let mut t = Timespec { s: 0, ns: 0 };
    // SAFETY: one timespec is written
    unsafe { clock_gettime(1, &mut t) };
    t.s as f64 * 1e3 + t.ns as f64 / 1e6
}

/// Whether Android's own menus and dialogs are drawn on this thread
pub fn draws_views() -> bool {
    const PR_GET_NAME: c_int = 16;
    let mut name = [0 as c_char; 17];
    // SAFETY: at most 16 characters with their zero are written
    unsafe { prctl(PR_GET_NAME, name.as_mut_ptr() as c_ulong, 0 as c_ulong, 0 as c_ulong, 0 as c_ulong) };
    // SAFETY: the last one is a zero in any case
    let name = unsafe { CStr::from_ptr(name.as_ptr()) }.to_bytes();
    name == b"RenderThread" || name.starts_with(b"hwui")
}

#[cfg(target_os = "android")]
pub fn frame_rate(window: usize, fps: f32) {
    // SAFETY: as in android/native_window.h; the caller knows that the window still exists
    unsafe extern "C" {
        fn ANativeWindow_setFrameRate(window: usize, fps: f32, compatibility: i8) -> i32;
    }
    // SAFETY: the window belongs to a surface that was not destroyed yet
    unsafe { ANativeWindow_setFrameRate(window, fps, 0) };
}
#[cfg(not(target_os = "android"))]
pub fn frame_rate(_window: usize, _fps: f32) {}
