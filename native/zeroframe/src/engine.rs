// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! Makes the frame between two real ones with ordinary drawing: full-screen triangles and fragment
//! shaders, no closed driver functions, no compute, nothing read back.
//!
//! A real frame is two pictures: `scene`, the game's world, and `full`, with the controls on top.
//! Without a scene of its own the full one stands in, and the controls move with the world.

use crate::gl::*;
use crate::shaders::*;
use crate::sys::zlog;
use std::ffi::{c_char, CStr};

/// 1/4, 1/8, 1/16 and 1/32 of the picture
const LEVELS: usize = 4;

/// The parts the work is timed in: take, search, choose, controls, draw, show
pub const PARTS: usize = 6;

/// How long the GPU takes for each part. The clock runs from one part of the work to the next.
#[derive(Default)]
pub struct Clocks {
    queries: [[GLuint; PARTS]; 4],
    used: [bool; 4],
    able: bool,
    turn: usize,
    now: Option<(usize, usize)>, // which of the four, and the part
    pub ms: [f64; PARTS],
    pub frames: u32,
}

impl Clocks {
    pub fn able(&mut self) {
        self.able = has("GL_EXT_disjoint_timer_query");
        if self.able && self.queries[0][0] == 0 {
            self.queries = std::array::from_fn(|_| new_queries());
        }
    }

    pub fn start(&mut self) {
        let c = self.turn % 4;
        if self.able && !self.used[c] {
            self.turn = (c + 1) % 4;
            self.now = Some((c, 0));
            self.used[c] = true;
            glBeginQuery(GL_TIME_ELAPSED_EXT, self.queries[c][0]);
        }
    }

    pub fn lap(&mut self) {
        let Some((c, part)) = self.now else { return };
        glEndQuery(GL_TIME_ELAPSED_EXT);
        self.now = self.queries[c].get(part + 1).map(|&q| {
            glBeginQuery(GL_TIME_ELAPSED_EXT, q);
            (c, part + 1)
        });
    }

    /// Adds up what is ready by now
    pub fn read(&mut self) {
        for (c, queries) in self.queries.iter().enumerate() {
            if !self.used[c] || self.now.is_some_and(|n| n.0 == c) || query(queries[PARTS - 1], GL_QUERY_RESULT_AVAILABLE) == 0 {
                continue;
            }
            for (ms, &q) in self.ms.iter_mut().zip(queries) {
                *ms += query(q, GL_QUERY_RESULT) as f64 / 1e6;
            }
            self.used[c] = false;
            self.frames += 1;
        }
    }

    pub fn forget(&mut self) {
        self.ms = [0.; PARTS];
        self.frames = 0;
    }

    pub fn end(&mut self) {
        if self.queries[0][0] != 0 {
            drop_queries(self.queries.as_flattened());
        }
        *self = Clocks::default();
    }
}

#[derive(Clone, Copy, Default)]
pub struct Picture {
    pub tex: GLuint,
    pub fbo: GLuint,
    pub w: i32,
    pub h: i32,
}

impl Picture {
    fn drop(&mut self) {
        drop_framebuffers(&[self.fbo]);
        drop_textures(&[self.tex]);
        *self = Picture::default();
    }

    // What was in it is not needed any more
    fn paint_over(&self) {
        glBindFramebuffer(GL_FRAMEBUFFER, self.fbo);
        glViewport(0, 0, self.w, self.h);
        // SAFETY: one attachment is read
        unsafe { glInvalidateFramebuffer(GL_FRAMEBUFFER, 1, &GL_COLOR_ATTACHMENT0) };
    }
}

pub struct Engine {
    pub w: i32,
    pub h: i32,
    /// Of the window: also GL_SRGB8_ALPHA8 or GL_RGB10_A2
    pub format: GLenum,
    /// The window; a test puts a framebuffer of its own here
    pub front: GLuint,
    pub full: [Picture; 2],
    pub cur: usize,
    pub solved: u32,
    good: bool,
    vao: GLuint,
    copy: GLuint,
    luma: GLuint,
    search: GLuint,
    choose: GLuint,
    between: GLuint,
    apart: GLuint,
    solve: GLuint,
    chosen: Picture,
    lumas: [[Picture; LEVELS]; 2],
    fields: [[Picture; LEVELS]; 2],
    found: [Picture; 2],
    sums: [Picture; 2],
    scene: [GLuint; 2], // textures given from outside, 0 when there is none
    sum: usize,
}

impl Default for Engine {
    fn default() -> Self {
        let p = Picture::default();
        Engine {
            w: 0,
            h: 0,
            format: GL_RGBA8,
            front: 0,
            full: [p; 2],
            cur: 0,
            solved: 0,
            good: true,
            vao: 0,
            copy: 0,
            luma: 0,
            search: 0,
            choose: 0,
            between: 0,
            apart: 0,
            solve: 0,
            chosen: p,
            lumas: [[p; LEVELS]; 2],
            fields: [[p; LEVELS]; 2],
            found: [p; 2],
            sums: [p; 2],
            scene: [0; 2],
            sum: 0,
        }
    }
}

fn bind(p: GLuint, unit: u16, name: &CStr, tex: GLuint) {
    glActiveTexture(GL_TEXTURE0 + unit as GLenum);
    glBindTexture(GL_TEXTURE_2D, tex);
    glUniform1i(uniform(p, name), unit as GLint);
}

fn draw() {
    glDrawArrays(GL_TRIANGLES, 0, 3);
}

fn copy(from: GLuint, to: GLuint, w: i32, h: i32) {
    glBindFramebuffer(GL_READ_FRAMEBUFFER, from);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, to);
    glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL_COLOR_BUFFER_BIT, GL_NEAREST);
}

impl Engine {
    fn shader(&mut self, kind: GLenum, text: &str) -> GLuint {
        let s = glCreateShader(kind);
        let mut ok = 0;
        // SAFETY: one text with its length is read, one value written
        unsafe {
            glShaderSource(s, 1, &text.as_ptr().cast(), &(text.len() as GLint));
            glCompileShader(s);
            glGetShaderiv(s, GL_COMPILE_STATUS, &mut ok);
        }
        if ok == 0 {
            let mut log = [0 as c_char; 1000];
            // SAFETY: the log is cut to the room there is and ends with a zero
            let log = unsafe {
                glGetShaderInfoLog(s, log.len() as GLsizei, std::ptr::null_mut(), log.as_mut_ptr());
                CStr::from_ptr(log.as_ptr())
            };
            zlog!("shader error: {}", log.to_string_lossy());
            self.good = false;
        }
        s
    }

    pub fn program(&mut self, fragment: &str) -> GLuint {
        let (p, mut ok) = (glCreateProgram(), 0);
        let (v, f) = (self.shader(GL_VERTEX_SHADER, VERT), self.shader(GL_FRAGMENT_SHADER, fragment));
        glAttachShader(p, v);
        glAttachShader(p, f);
        glLinkProgram(p);
        // SAFETY: one value is written
        unsafe { glGetProgramiv(p, GL_LINK_STATUS, &mut ok) };
        self.good &= ok != 0;
        glDeleteShader(v);
        glDeleteShader(f);
        p
    }

    pub fn picture(&mut self, format: GLenum, w: i32, h: i32) -> Picture {
        let ([tex], [fbo]) = (new_textures(), new_framebuffers());
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexStorage2D(GL_TEXTURE_2D, 1, format, w, h);
        smooth(if format == GL_RGBA16F || format == GL_RG16F { GL_NEAREST } else { GL_LINEAR });
        glBindTexture(GL_TEXTURE_2D, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
        self.good &= glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
        glClearColor(0., 0., 0., 0.);
        glClear(GL_COLOR_BUFFER_BIT);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        Picture { tex, fbo, w, h }
    }

    /// `format`: what the window is made of
    pub fn start(&mut self, w: i32, h: i32, format: GLenum) -> bool {
        self.w = w;
        self.h = h;
        self.format = format;
        while glGetError() != GL_NO_ERROR {}
        [self.vao] = new_vertex_arrays();
        glBindVertexArray(self.vao);
        for what in [GL_DITHER, GL_DEPTH_TEST, GL_SCISSOR_TEST, GL_BLEND] {
            glDisable(what);
        }
        let head = if format == GL_SRGB8_ALPHA8 { LIGHT } else { PLAIN };
        self.copy = self.program(COPY);
        self.luma = self.program(&[head, LUMA].concat());
        self.search = self.program(SEARCH);
        self.choose = self.program(&[head, CHOOSE].concat());
        self.between = self.program(&[head, BETWEEN].concat());
        self.apart = self.program(&[head, "#define APART\n", BETWEEN].concat());
        self.solve = self.program(&[head, SOLVE].concat());
        self.full = std::array::from_fn(|_| self.picture(format, w, h));
        self.sums = std::array::from_fn(|_| self.picture(GL_RG16F, w, h));
        self.chosen = self.picture(GL_RGBA16F, (w + 3) / 4, (h + 3) / 4);
        let (mut lw, mut lh) = ((w + 1) / 2, (h + 1) / 2);
        for k in 0..LEVELS {
            lw = (lw + 1) / 2;
            lh = (lh + 1) / 2;
            for i in 0..2 {
                self.lumas[i][k] = self.picture(GL_R8, lw, lh);
                self.fields[i][k] = self.picture(GL_RGBA16F, (lw + 7) / 8, (lh + 7) / 8);
            }
        }
        let f = self.fields[0][0];
        self.found = std::array::from_fn(|_| self.picture(GL_RGBA16F, f.w, f.h));
        self.good && glGetError() == GL_NO_ERROR
    }

    /// Everything of the size is made again by start()
    pub fn end(&mut self) {
        let two = [&mut self.full, &mut self.sums, &mut self.found].into_iter().flatten();
        let levels = [&mut self.lumas, &mut self.fields].into_iter().flatten().flatten();
        two.chain(levels).chain([&mut self.chosen]).for_each(Picture::drop);
        for p in [self.copy, self.luma, self.search, self.choose, self.between, self.apart, self.solve] {
            glDeleteProgram(p);
        }
        drop_vertex_arrays(&[self.vao]);
        *self = Engine::default();
    }

    fn world(&self, which: usize) -> GLuint {
        if self.scene[which] != 0 { self.scene[which] } else { self.full[which].tex }
    }

    /// The window's picture is the next real frame. `behind`: the same without the controls, or 0.
    pub fn take(&mut self, behind: GLuint, clocks: &mut Clocks) {
        self.cur ^= 1;
        copy(self.front, self.full[self.cur].fbo, self.w, self.h);
        self.scene[self.cur] = behind;
        glUseProgram(self.luma);
        let mut from = self.world(self.cur);
        for (k, l) in self.lumas[self.cur].iter().enumerate() {
            l.paint_over();
            bind(self.luma, 0, c"A", from);
            glUniform1i(uniform(self.luma, c"M"), (k > 0) as GLint);
            draw();
            from = l.tex;
        }
        clocks.lap();
    }

    pub fn search(&self, way: usize, of: usize) {
        let p = self.search;
        glUseProgram(p);
        let fields = &self.fields[way];
        let step = |to: &Picture, level: usize, below: &Picture, mode: GLint| {
            to.paint_over();
            bind(p, 0, c"C", self.lumas[of][level].tex);
            bind(p, 1, c"R", self.lumas[of ^ 1][level].tex);
            bind(p, 2, c"Q", below.tex);
            glUniform1i(uniform(p, c"M"), mode);
            draw();
        };
        step(&fields[LEVELS - 1], LEVELS - 1, &fields[0], 0);
        for k in (0..LEVELS - 1).rev() {
            step(&fields[k], k, &fields[k + 1], 1);
        }
        step(&self.found[way], 0, &fields[0], 2);
    }

    /// Draws the frame `phase` of the way between the two real ones into the framebuffer `to`
    pub fn make(&mut self, to: GLuint, phase: f32, clocks: &mut Clocks) {
        let (cur, old) = (self.cur, self.cur ^ 1);
        let apart = self.scene[0] != 0 && self.scene[1] != 0;
        self.search(0, old);
        self.search(1, cur);
        clocks.lap();

        let p = self.choose;
        self.chosen.paint_over();
        glUseProgram(p);
        bind(p, 0, c"A", self.world(old));
        bind(p, 1, c"B", self.world(cur));
        bind(p, 2, c"F", self.found[0].tex);
        bind(p, 3, c"G", self.found[1].tex);
        glUniform1f(uniform(p, c"P"), phase);
        glUniform2f(uniform(p, c"K"), 4. / self.w as f32, 4. / self.h as f32);
        draw();
        clocks.lap();

        if apart {
            self.solve_controls(old, cur);
        } else {
            self.solved = 0;
        }
        clocks.lap();

        glBindFramebuffer(GL_FRAMEBUFFER, to);
        glViewport(0, 0, self.w, self.h);
        let p = if apart { self.apart } else { self.between };
        glUseProgram(p);
        bind(p, 0, c"A", self.world(old));
        bind(p, 1, c"B", self.world(cur));
        bind(p, 2, c"W", self.chosen.tex);
        if apart {
            bind(p, 3, c"T", self.full[cur].tex);
            bind(p, 4, c"H", self.sums[self.sum].tex);
        }
        glUniform1f(uniform(p, c"P"), phase);
        draw();
        clocks.lap();
    }

    // What is on top changes slowly: once it is known, every fourth frame is enough
    fn solve_controls(&mut self, old: usize, cur: usize) {
        if self.solved < 12 || self.solved.is_multiple_of(4) {
            if self.solved == 0 {
                glBindFramebuffer(GL_FRAMEBUFFER, self.sums[self.sum].fbo);
                glClearColor(0., 0., 0., 0.);
                glClear(GL_COLOR_BUFFER_BIT);
            }
            let p = self.solve;
            self.sums[self.sum ^ 1].paint_over();
            glUseProgram(p);
            bind(p, 0, c"S0", self.scene[old]);
            bind(p, 1, c"S1", self.scene[cur]);
            bind(p, 2, c"F0", self.full[old].tex);
            bind(p, 3, c"F1", self.full[cur].tex);
            bind(p, 4, c"H", self.sums[self.sum].tex);
            draw();
            self.sum ^= 1;
        }
        // Counts on in fours, never back to the start
        self.solved = if self.solved < 1 << 30 { self.solved + 1 } else { 13 };
    }

    /// The newest real frame again
    pub fn show(&self, to: GLuint) {
        copy(self.full[self.cur].fbo, to, self.w, self.h);
    }

    /// Left half: what would be there without a made frame, the last real one
    pub fn half(&self, to: GLuint) {
        copy(self.full[self.cur ^ 1].fbo, to, self.w / 2, self.h);
    }

    /// A small square in the corner, to see at a glance that frames are being made
    pub fn sign(&self) {
        glEnable(GL_SCISSOR_TEST);
        let a = self.h / 60 + 4;
        glScissor(a, self.h - 2 * a, a, a);
        glClearColor(0.1, 0.9, 0.4, 1.);
        glClear(GL_COLOR_BUFFER_BIT);
        glDisable(GL_SCISSOR_TEST);
    }
}

/// How the bound texture is read between and beyond its pixels
pub fn smooth(filter: GLenum) {
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter as GLint);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter as GLint);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE as GLint);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE as GLint);
}
