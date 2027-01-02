// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! Holds a Balanced or Battery game at a skin temperature: a port of `thermal/GameSkinLoop.kt`,
//! with mi_thermald still running underneath as the safety net.
//!
//! A [SkinController] follows [VirtualSkin] every [POLL_MS] and places each CPU cluster and the GPU
//! between a floor and a ceiling: a cluster follows output^exponent, so the prime cluster comes
//! down first and the little cluster last, and from the emergency temperature every cluster goes
//! to its emergency floor at once. Target, policies, floors, ceilings, exponents and the GPU range
//! come from device.json (game_skin_loop); a device without that block has no loop.
//!
//! The caps are added limits: scaling_max_freq and kgsl max_clock_mhz are requests of their own,
//! and the kernel takes the tightest of them, mi_thermald's included. Reading either node gives
//! that tightest limit, not the request behind the node, so what it reads is never put back: it
//! would turn a thermal limit of the moment into a request that holds until the next reboot. The
//! end of a game takes the request away instead, by writing the hardware's highest step, and
//! ZeroEngine then writes Expert mode's own limits again.
//!
//! Expert mode's maximums go to the same nodes, and a node holds one request for both: the loop
//! would raise a maximum chosen below its cap. What ZeroEngine last wrote is therefore kept
//! ([SkinLoop::client_wrote]) and no cap goes above it. The nodes held are kept in the [Store],
//! on disk, so they are also let go when the client dies, or when the daemon starts again after
//! dying in a game.
//!
//! The tick itself is driven from outside ([crate::engine]) so the loop stays testable.

use std::collections::BTreeMap;

use log::{info, warn};

use crate::config::GameSkinLoop as LoopConfig;
use crate::policy::is_gpu_devfreq;
use crate::skin::SkinController;
use crate::store::Store;
use crate::sys::Sys;
use crate::telemetry::Telemetry;
use crate::virtual_skin::VirtualSkin;

/// How often the loop ticks while a game is held.
pub const POLL_MS: u64 = 2_000;
const CPUFREQ: &str = "/sys/devices/system/cpu/cpufreq";
const GPU_DIR: &str = "/sys/class/kgsl/kgsl-3d0";
const DEVFREQ_DIR: &str = "/sys/class/devfreq";

#[derive(Clone, Debug, PartialEq)]
struct Cluster {
    node: String,
    steps: Vec<i64>,
    floor: i64,
    ceiling: i64,
    exponent: f64,
    emergency: i64,
    /// The highest step: no limit
    top: i64,
}

impl Cluster {
    /// The highest step at or below `position` of the way from the floor to the ceiling.
    fn cap(&self, position: f64) -> i64 {
        if self.ceiling <= self.floor {
            return self.ceiling;
        }
        let target = self.floor + ((self.ceiling - self.floor) as f64 * position) as i64;
        self.steps.iter().rev().find(|s| **s <= target).map(|s| (*s).max(self.floor)).unwrap_or(self.floor)
    }
}

#[derive(Clone, Debug, PartialEq)]
struct Gpu {
    node: String,
    /// Steps in the node's own unit (MHz for kgsl max_clock_mhz, Hz or kHz for devfreq max_freq).
    levels: Vec<i64>,
    floor: i64,
    ceiling: i64,
    /// The highest level: no limit
    top: i64,
}

impl Gpu {
    fn cap(&self, position: f64) -> i64 {
        let target = self.floor + ((self.ceiling - self.floor) as f64 * position.clamp(0.0, 1.0)) as i64;
        self.levels.iter().rev().find(|l| **l <= target).map(|l| (*l).max(self.floor)).unwrap_or(self.floor)
    }
}

/// The game skin loop, see the module documentation.
pub struct SkinLoop {
    sys: Sys,
    config: Option<LoopConfig>,
    skin: VirtualSkin,
    store: Store,
    telemetry_dir: Option<std::path::PathBuf>,
    clusters: Option<Vec<Cluster>>,
    gpu: Option<Option<Gpu>>,
    pkg: Option<String>,
    /// The maximum ZeroEngine last wrote, by node.
    chosen: BTreeMap<String, i64>,
    controller: SkinController,
    last_tick_ms: u64,
    logged_output: f64,
    telemetry: Telemetry,
}

impl SkinLoop {
    /// A loop over `sys` with the device's `config`, if it has one.
    pub fn new(
        sys: Sys,
        config: Option<LoopConfig>,
        skin: VirtualSkin,
        store: Store,
        telemetry_dir: Option<std::path::PathBuf>,
    ) -> Self {
        Self {
            sys,
            config,
            skin,
            store,
            telemetry_dir,
            clusters: None,
            gpu: None,
            pkg: None,
            chosen: BTreeMap::new(),
            controller: SkinController::default(),
            last_tick_ms: 0,
            logged_output: -1.0,
            telemetry: Telemetry::none(),
        }
    }

    /// The device has a loop (device.json game_skin_loop).
    pub fn configured(&self) -> bool {
        self.config.is_some()
    }

    /// The loop can work here: configured, a skin reading, and at least one node to cap.
    pub fn ready(&mut self) -> bool {
        if self.config.is_none() || self.skin.read_milli_c().is_none() {
            return false;
        }
        !self.clusters().is_empty() || self.gpu().is_some()
    }

    /// The game being held, if any.
    pub fn tracking(&self) -> Option<&str> {
        self.pkg.as_deref()
    }

    /// Follows `game`, the Balanced or Battery game being played, or None when there is none.
    /// Returns true when the loop should tick now (a new game).
    pub fn track(&mut self, game: Option<&str>) -> bool {
        if self.config.is_none() || game == self.pkg.as_deref() {
            return false;
        }
        self.pkg = game.map(str::to_string);
        let Some(game) = game else {
            self.telemetry = Telemetry::none();
            self.restore();
            return false;
        };
        self.controller = SkinController::default();
        self.last_tick_ms = 0;
        self.logged_output = -1.0;
        let mut nodes: Vec<String> = self.clusters().iter().map(|c| c.node.clone()).collect();
        if let Some(g) = self.gpu() {
            nodes.push(g.node.clone());
        }
        self.telemetry = match (&self.telemetry_dir, &self.config) {
            (Some(dir), Some(cfg)) => Telemetry::start(dir, game, cfg.target_mc, &nodes),
            _ => Telemetry::none(),
        };
        true
    }

    /// ZeroEngine wrote `value` to `node`: the most the loop may ask for there.
    pub fn client_wrote(&mut self, node: &str, value: &str) {
        let Ok(value) = value.trim().parse::<i64>() else { return };
        if self.top_of(node).is_some() {
            self.chosen.insert(node.to_string(), value);
        }
    }

    /// `cap`, or the maximum ZeroEngine chose for `node` when that is lower.
    fn within_chosen(&self, node: &str, cap: i64) -> i64 {
        self.chosen.get(node).map_or(cap, |c| cap.min(*c))
    }

    /// Puts back the limits an earlier run left applied.
    pub fn repair(&mut self) {
        if !self.store.is_empty() {
            info!("Putting back the limits of an earlier run");
            self.restore();
        }
    }

    /// One step of the loop at `now_ms` (monotonic).
    pub fn tick(&mut self, now_ms: u64) {
        let Some(cfg) = self.config.clone() else { return };
        if self.pkg.is_none() {
            return;
        }
        let Some(skin) = self.skin.read_milli_c() else { return };
        let dt = if self.last_tick_ms == 0 {
            POLL_MS as f64 / 1000.0
        } else {
            (now_ms.saturating_sub(self.last_tick_ms) as f64 / 1000.0).clamp(0.1, 10.0)
        };
        self.last_tick_ms = now_ms;
        let out = self.controller.update(skin, cfg.target_mc, dt);
        let emergency = skin >= cfg.emergency_mc;

        let mut caps = Vec::new();
        for cluster in self.clusters().clone() {
            let position = if out >= 1.0 {
                1.0
            } else if out <= 0.0 {
                0.0
            } else {
                out.powf(cluster.exponent)
            };
            let cap = if emergency { cluster.emergency } else { cluster.cap(position) };
            let cap = self.within_chosen(&cluster.node, cap);
            self.write(&cluster.node, cap, cluster.top);
            caps.push(cap.to_string());
        }
        if let Some(gpu) = self.gpu().cloned() {
            let cap = self.within_chosen(&gpu.node, gpu.cap(if emergency { 0.0 } else { out }));
            self.write(&gpu.node, cap, gpu.top);
            caps.push(cap.to_string());
        }
        self.telemetry.row(now_ms, skin, out, emergency, &caps);

        if (out - self.logged_output).abs() >= 0.1 || (out == 1.0) != (self.logged_output == 1.0) {
            self.logged_output = out;
            info!(
                "Skin {:.1} °C (target {:.1}) -> output {:.2}{}",
                skin as f64 / 1000.0,
                cfg.target_mc as f64 / 1000.0,
                out,
                if emergency { ", emergency floors" } else { "" }
            );
        }
    }

    /// Asks for `cap` on `node`; `top` is what lets go of it again.
    fn write(&mut self, node: &str, cap: i64, top: i64) {
        let Some(current) = self.sys.read(node) else { return };
        let value = cap.to_string();
        self.store.set_orig(node, &top.to_string());
        // Also when the node already reads `value`: that can be someone else's limit
        let asked = self.store.mine(node) == Some(value.as_str()) && current == value;
        if !asked && !self.put(node, &value) {
            return;
        }
        self.store.set_mine(node, &value);
    }

    fn restore(&mut self) {
        let held = self.store.orig().clone();
        for (node, saved) in &held {
            // A state saved by an older daemon holds what the node read, which may be a limit
            let top = self.top_of(node).map(|t| self.within_chosen(node, t).to_string());
            self.put(node, top.as_ref().unwrap_or(saved));
        }
        if !held.is_empty() {
            info!("Released, limits lifted");
        }
        self.store.clear();
    }

    fn top_of(&mut self, node: &str) -> Option<i64> {
        if let Some(c) = self.clusters().iter().find(|c| c.node == node) {
            return Some(c.top);
        }
        self.gpu().filter(|g| g.node == node).map(|g| g.top)
    }

    fn put(&self, node: &str, value: &str) -> bool {
        match self.sys.write(node, value) {
            Ok(()) => true,
            Err(e) => {
                warn!("Cannot write {value} to {node}: {e}");
                false
            }
        }
    }

    fn clusters(&mut self) -> &Vec<Cluster> {
        if self.clusters.is_none() {
            let found = self.find_clusters();
            self.clusters = Some(found);
        }
        self.clusters.as_ref().unwrap()
    }

    fn gpu(&mut self) -> Option<&Gpu> {
        if self.gpu.is_none() {
            let found = self.find_gpu();
            self.gpu = Some(found);
        }
        self.gpu.as_ref().unwrap().as_ref()
    }

    fn find_clusters(&self) -> Vec<Cluster> {
        let Some(cfg) = &self.config else { return Vec::new() };
        cfg.clusters
            .iter()
            .filter_map(|c| {
                let dir = format!("{CPUFREQ}/policy{}", c.policy);
                let mut steps: Vec<i64> = self
                    .sys
                    .words(&format!("{dir}/scaling_available_frequencies"))
                    .into_iter()
                    .chain(self.sys.words(&format!("{dir}/scaling_boost_frequencies")))
                    .filter_map(|w| w.parse::<i64>().ok())
                    .collect();
                steps.sort_unstable();
                steps.dedup();
                if steps.is_empty() || self.sys.read(&format!("{dir}/scaling_max_freq")).is_none() {
                    return None;
                }
                let top = *steps.last().unwrap();
                let step = |khz: i64| steps.iter().rev().find(|s| **s <= khz).copied().unwrap_or(steps[0]);
                Some(Cluster {
                    node: format!("{dir}/scaling_max_freq"),
                    floor: step(c.floor_khz),
                    ceiling: step(c.ceiling_khz.min(top)),
                    exponent: c.exponent,
                    emergency: step(c.emergency_khz),
                    top,
                    steps: steps.clone(),
                })
            })
            .collect()
    }

    fn find_gpu(&self) -> Option<Gpu> {
        let cfg = self.config.as_ref()?;
        let floor_mhz = cfg.gpu_floor_mhz?;
        let ceiling_mhz = cfg.gpu_ceiling_mhz?;

        // 1. Qualcomm Adreno (kgsl MHz node)
        let mut kgsl_levels: Vec<i64> = self
            .sys
            .words(&format!("{GPU_DIR}/gpu_available_frequencies"))
            .into_iter()
            .filter_map(|w| w.parse::<i64>().ok().map(|hz| hz / 1_000_000))
            .collect();
        kgsl_levels.sort_unstable();
        kgsl_levels.dedup();
        if !kgsl_levels.is_empty() && self.sys.read(&format!("{GPU_DIR}/max_clock_mhz")).is_some() {
            return Some(build_gpu(format!("{GPU_DIR}/max_clock_mhz"), kgsl_levels, floor_mhz, ceiling_mhz));
        }

        // 2. Generic Mali / MediaTek GPU devfreq (Hz or kHz max_freq node)
        let mut entries = self.sys.list(DEVFREQ_DIR);
        entries.sort();
        for name in entries {
            if !is_gpu_devfreq(&name) {
                continue;
            }
            let dir = format!("{DEVFREQ_DIR}/{name}");
            let mut levels: Vec<i64> = self
                .sys
                .words(&format!("{dir}/available_frequencies"))
                .into_iter()
                .filter_map(|w| w.parse::<i64>().ok())
                .filter(|v| *v > 0)
                .collect();
            levels.sort_unstable();
            levels.dedup();
            if levels.is_empty() || self.sys.read(&format!("{dir}/max_freq")).is_none() {
                continue;
            }
            let top = *levels.last().unwrap();
            let scale = if top >= 10_000_000 { 1_000_000 } else { 1_000 };
            return Some(build_gpu(
                format!("{dir}/max_freq"),
                levels,
                floor_mhz * scale,
                ceiling_mhz * scale,
            ));
        }
        None
    }
}

fn build_gpu(node: String, levels: Vec<i64>, floor_target: i64, ceiling_target: i64) -> Gpu {
    let level = |v: i64| levels.iter().rev().find(|l| **l <= v).copied().unwrap_or(levels[0]);
    // The floor is the lowest level at or above the requested floor
    let floor = levels.iter().find(|l| **l >= floor_target).copied().unwrap_or(*levels.last().unwrap());
    let top = *levels.last().unwrap();
    Gpu { node, floor, ceiling: floor.max(level(ceiling_target)), top, levels }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::{DeviceConfig, LoopCluster};
    use std::fs;
    use std::path::Path;

    fn put(root: &Path, path: &str, text: &str) {
        let p = root.join(path.trim_start_matches('/'));
        fs::create_dir_all(p.parent().unwrap()).unwrap();
        fs::write(p, text).unwrap();
    }

    fn get(root: &Path, path: &str) -> String {
        fs::read_to_string(root.join(path.trim_start_matches('/'))).unwrap().trim().to_string()
    }

    const MAX0: &str = "/sys/devices/system/cpu/cpufreq/policy0/scaling_max_freq";
    const MAX7: &str = "/sys/devices/system/cpu/cpufreq/policy7/scaling_max_freq";
    const GPU: &str = "/sys/class/kgsl/kgsl-3d0/max_clock_mhz";

    fn device(root: &Path, skin_mc: i64) {
        put(root, "/sys/devices/system/cpu/cpufreq/policy0/scaling_available_frequencies", "300000 1075200 1500000 1900800 2000000\n");
        put(root, MAX0, "2000000\n");
        put(root, "/sys/devices/system/cpu/cpufreq/policy7/scaling_available_frequencies", "787200 1094400 1600000\n");
        put(root, "/sys/devices/system/cpu/cpufreq/policy7/scaling_boost_frequencies", "2169600 3000000\n");
        put(root, MAX7, "3000000\n");
        put(root, "/sys/class/kgsl/kgsl-3d0/gpu_available_frequencies", "1100000000 965000000 644000000 515000000\n");
        put(root, GPU, "1100\n");
        put(root, "/sys/class/thermal/thermal_zone0/type", "battery\n");
        put(root, "/sys/class/thermal/thermal_zone0/temp", &format!("{skin_mc}\n"));
    }

    fn config() -> LoopConfig {
        LoopConfig {
            target_mc: 39000,
            emergency_mc: 50000,
            clusters: vec![
                LoopCluster { policy: 0, floor_khz: 1075200, ceiling_khz: 1900800, exponent: 0.45, emergency_khz: 1075200 },
                LoopCluster { policy: 7, floor_khz: 1094400, ceiling_khz: 2169600, exponent: 1.5, emergency_khz: 787200 },
            ],
            gpu_floor_mhz: Some(644),
            gpu_ceiling_mhz: Some(965),
        }
    }

    fn new_loop(root: &Path, store: Store) -> SkinLoop {
        let sys = Sys::rooted(root);
        let skin = VirtualSkin::new(sys.clone(), &DeviceConfig::default());
        SkinLoop::new(sys, Some(config()), skin, store, None)
    }

    #[test]
    fn caps_at_the_ceiling_when_cool_and_puts_back_at_the_end() {
        let dir = crate::testutil::TempDir::new();
        device(dir.path(), 30000);
        let mut l = new_loop(dir.path(), Store::memory());
        assert!(l.ready());
        assert!(l.track(Some("game")));
        l.tick(1000);
        assert_eq!(get(dir.path(), MAX0), "1900800");
        assert_eq!(get(dir.path(), MAX7), "2169600");
        assert_eq!(get(dir.path(), GPU), "965");
        l.track(None);
        assert_eq!(get(dir.path(), MAX0), "2000000");
        assert_eq!(get(dir.path(), MAX7), "3000000");
        assert_eq!(get(dir.path(), GPU), "1100");
    }

    #[test]
    fn emergency_floors() {
        let dir = crate::testutil::TempDir::new();
        device(dir.path(), 51000);
        let mut l = new_loop(dir.path(), Store::memory());
        l.track(Some("game"));
        l.tick(1000);
        assert_eq!(get(dir.path(), MAX0), "1075200");
        assert_eq!(get(dir.path(), MAX7), "787200");
        assert_eq!(get(dir.path(), GPU), "644");
        l.track(None);
        assert_eq!(get(dir.path(), MAX0), "2000000");
        assert_eq!(get(dir.path(), MAX7), "3000000");
        assert_eq!(get(dir.path(), GPU), "1100");
    }

    #[test]
    fn a_thermal_limit_is_never_put_back() {
        let dir = crate::testutil::TempDir::new();
        device(dir.path(), 30000);
        // mi_thermald holds the prime cluster and the GPU when the game starts: the nodes read it
        put(dir.path(), MAX7, "1600000\n");
        put(dir.path(), GPU, "644\n");
        let mut l = new_loop(dir.path(), Store::memory());
        l.track(Some("game"));
        l.tick(1000);
        // and tightens the little cluster below the loop's own cap while it is played
        put(dir.path(), MAX0, "1500000\n");
        l.tick(3000);
        put(dir.path(), MAX0, "1500000\n");
        l.track(None);
        assert_eq!(get(dir.path(), MAX0), "2000000");
        assert_eq!(get(dir.path(), MAX7), "3000000");
        assert_eq!(get(dir.path(), GPU), "1100");
    }

    #[test]
    fn a_chosen_maximum_is_never_raised() {
        let dir = crate::testutil::TempDir::new();
        device(dir.path(), 30000);
        let mut l = new_loop(dir.path(), Store::memory());
        l.client_wrote(MAX0, "1500000");
        l.client_wrote(GPU, "644\n");
        l.client_wrote("/sys/block/sda/queue/read_ahead_kb", "128");
        l.track(Some("game"));
        l.tick(1000);
        assert_eq!(get(dir.path(), MAX0), "1500000");
        assert_eq!(get(dir.path(), GPU), "644");
        // Nothing was chosen for this one
        assert_eq!(get(dir.path(), MAX7), "2169600");
        // Expert mode's reset writes the highest step, which limits nothing
        l.client_wrote(MAX0, "2000000");
        l.tick(3000);
        assert_eq!(get(dir.path(), MAX0), "1900800");
        // and what is still chosen at the end of the game stays
        l.track(None);
        assert_eq!(get(dir.path(), MAX0), "2000000");
        assert_eq!(get(dir.path(), GPU), "644");
    }

    #[test]
    fn a_state_of_an_older_daemon_does_not_bring_its_limit_back() {
        let dir = crate::testutil::TempDir::new();
        device(dir.path(), 30000);
        let state = dir.path().join("state");
        let mut old = Store::open(&state);
        old.set_orig(MAX7, "1600000");
        old.set_mine(MAX7, "2169600");
        new_loop(dir.path(), Store::open(&state)).repair();
        assert_eq!(get(dir.path(), MAX7), "3000000");
    }

    #[test]
    fn a_new_daemon_repairs_what_a_dead_one_left() {
        let dir = crate::testutil::TempDir::new();
        device(dir.path(), 30000);
        let state = dir.path().join("state");
        {
            let mut l = new_loop(dir.path(), Store::open(&state));
            l.track(Some("game"));
            l.tick(1000);
            // dies here
        }
        assert_eq!(get(dir.path(), MAX0), "1900800");
        let mut l = new_loop(dir.path(), Store::open(&state));
        l.repair();
        assert_eq!(get(dir.path(), MAX0), "2000000");
        assert_eq!(get(dir.path(), GPU), "1100");
        assert!(Store::open(&state).is_empty());
    }

    #[test]
    fn steps_follow_the_kotlin_rules() {
        let c = Cluster {
            node: String::new(),
            steps: vec![300000, 1075200, 1500000, 1900800],
            floor: 1075200,
            ceiling: 1900800,
            exponent: 1.0,
            emergency: 1075200,
            top: 1900800,
        };
        assert_eq!(c.cap(1.0), 1900800);
        assert_eq!(c.cap(0.0), 1075200);
        assert_eq!(c.cap(0.6), 1500000);
        assert_eq!(c.cap(0.5), 1075200);
    }

    #[test]
    fn caps_and_releases_mali_devfreq_gpu() {
        let dir = crate::testutil::TempDir::new();
        let mali_max = "/sys/class/devfreq/13000000.mali/max_freq";
        put(dir.path(), "/sys/devices/system/cpu/cpufreq/policy0/scaling_available_frequencies", "1075200 1900800 2000000\n");
        put(dir.path(), MAX0, "2000000\n");
        put(dir.path(), "/sys/class/devfreq/13000000.mali/available_frequencies", "515000000 644000000 965000000 1100000000\n");
        put(dir.path(), mali_max, "1100000000\n");
        put(dir.path(), "/sys/class/thermal/thermal_zone0/type", "battery\n");
        put(dir.path(), "/sys/class/thermal/thermal_zone0/temp", "30000\n");
        let mut l = new_loop(dir.path(), Store::memory());
        assert!(l.ready());
        assert!(l.track(Some("game")));
        l.tick(1000);
        assert_eq!(get(dir.path(), mali_max), "965000000");
        l.track(None);
        assert_eq!(get(dir.path(), mali_max), "1100000000");
    }
}
