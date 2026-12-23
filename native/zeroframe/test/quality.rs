// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! Made frames against true ones, on a PC with a software driver. quality <width> <height> <moments>
#![allow(dead_code, unused_imports)]

include!("common.rs");

fn main() {
    let a: Vec<i32> = std::env::args().skip(1).map(|a| a.parse().expect("a number")).collect();
    let (w, h, moments) = (a[0], a[1], a[2]);
    LOUD.store(true, SeqCst);
    let d = open_display();
    let g = Playing::new(d, w, h, false);
    let (mut e, mut k) = (Engine::default(), Clocks::default());
    assert!(e.start(w, h, GL_RGBA8), "start failed");
    let p = Painter::new(&mut e, 2);
    let [s0, s1, out] = [(); 3].map(|_| e.picture(GL_RGBA8, w, h));
    let s = [s0, s1];
    let clear = |v: f32| {
        glBindFramebuffer(GL_FRAMEBUFFER, out.fbo);
        glClearColor(v, v, v, 1.);
        glClear(GL_COLOR_BUFFER_BIT);
        p.controls(out.fbo, w, h, 5.);
        grab_from(out.fbo, w, h)
    };
    let (dark, light) = (clear(0.), clear(1.));
    let hud: Vec<bool> = dark.chunks(4).zip(light.chunks(4)).map(|(d, l)| 255 - (l[0] as i32 - d[0] as i32) > 8).collect();
    let truth = |t: f32| {
        p.world(out.fbo, w, h, t);
        p.controls(out.fbo, w, h, t);
        grab_from(out.fbo, w, h)
    };
    for fps in [30, 60] {
        for apart in [false, true] {
            let (mut all, mut controls, mut without) = (0., 0., 0.);
            for i in 0..moments {
                let (t, dt) = (3. + i as f32 * 1.61, 1. / fps as f32);
                let before = if apart { 14 } else { 1 };
                e.solved = 0;
                for q in (0..=before).rev() {
                    let (at, kept) = (t - q as f32 * dt, &s[(before - q) as usize % 2]);
                    p.world(kept.fbo, w, h, at);
                    p.world(0, w, h, at);
                    p.controls(0, w, h, at);
                    glBindVertexArray(p.vao);
                    e.take(if apart { kept.tex } else { 0 }, &mut k);
                    if q == 0 {
                        let old = grab_from(e.full[e.cur ^ 1].fbo, w, h);
                        without += psnr(&truth(t - dt / 2.), &old);
                    }
                    if q < before {
                        e.make(out.fbo, 0.5, &mut k);
                    }
                }
                let made = grab_from(out.fbo, w, h);
                let true_one = truth(t - dt / 2.);
                all += psnr(&true_one, &made);
                controls += likeness(&true_one, &made, |i| hud[i]);
            }
            let n = moments as f64;
            println!(
                "{fps} fps, controls {}: all {:.2}, controls {:.2}, without {:.2}",
                if apart { "apart" } else { "inside" }, all / n, controls / n, without / n
            );
        }
    }
    println!("error {:x}", glGetError());
    drop(g);
}
