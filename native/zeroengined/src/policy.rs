// SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
// SPDX-License-Identifier: Apache-2.0

//! Which nodes a client may have the daemon write, and what it may write there.
//!
//! The daemon writes for ZeroEngine only the nodes ZeroEngine wrote itself before: the thermal
//! scenario, KProfiles, the touch driver's game nodes, and Expert mode's CPU, GPU and storage
//! knobs. A path is matched against that list exactly, never opened as given: no "..", no other
//! directory. SELinux stays the hard limit on top of this.
//!
//! A value is one short line of printable ASCII, as every one of these nodes takes. Expert mode's
//! safe limits (and its Full range override) stay ZeroEngine's decision, as they were.

use crate::config::DeviceConfig;

const MAX_VALUE: usize = 64;

const CPUFREQ: &str = "/sys/devices/system/cpu/cpufreq/";
const CPUFREQ_KNOBS: [&str; 3] = ["scaling_governor", "scaling_min_freq", "scaling_max_freq"];
const KGSL: &str = "/sys/class/kgsl/kgsl-3d0/";
const KGSL_KNOBS: [&str; 5] =
    ["min_clock_mhz", "max_clock_mhz", "devfreq/governor", "devfreq/min_freq", "devfreq/max_freq"];
const DEVFREQ: &str = "/sys/class/devfreq/";
const DEVFREQ_KNOBS: [&str; 3] = ["governor", "min_freq", "max_freq"];
const GPU_DEVFREQ_HINTS: [&str; 5] = ["mali", "gpufreq", "gpu", "rgx", "pvr"];
const KPROFILES: [&str; 2] = ["/sys/kernel/kprofiles/kp_mode", "/sys/kernel/kprofiles/frame_boost"];
const TOUCH_KNOBS: [&str; 3] = ["touch_filters", "game_mode", "bump_sample_rate"];
const TOUCH_DIR: &str = "/sys/class/touch/touch_dev";
const REPORT_RATE: &str = "/proc/xm_htc_report_rate";

/// The kind of node a path is, for the log and the status.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Node {
    /// The thermal scenario node.
    Scenario,
    /// KProfiles mode or frame boost.
    KProfiles,
    /// A touch driver node.
    Touch,
    /// A cpufreq knob.
    Cpu,
    /// A kgsl knob.
    Gpu,
    /// A block queue knob.
    Storage,
}

/// The allow-list, built from device.json.
pub struct Policy {
    scenario: Option<String>,
    touch_dir: String,
    report_rate: String,
}

impl Policy {
    /// The allow-list for `config`.
    pub fn new(config: &DeviceConfig) -> Self {
        Self {
            scenario: config.scenario_node.clone(),
            touch_dir: config.touch_sysfs_dir.clone().unwrap_or_else(|| TOUCH_DIR.to_string()),
            report_rate: config.touch_report_rate_node.clone().unwrap_or_else(|| REPORT_RATE.to_string()),
        }
    }

    /// What `path` is, or None when the daemon does not write it for anyone.
    pub fn node(&self, path: &str) -> Option<Node> {
        if path.contains("..") || path.contains("//") || !path.starts_with('/') {
            return None;
        }
        if self.scenario.as_deref() == Some(path) {
            return Some(Node::Scenario);
        }
        if KPROFILES.contains(&path) {
            return Some(Node::KProfiles);
        }
        if path == self.report_rate {
            return Some(Node::Touch);
        }
        if let Some(rest) = path.strip_prefix(self.touch_dir.as_str()) {
            if let Some(name) = rest.strip_prefix('/') {
                if TOUCH_KNOBS.contains(&name) {
                    return Some(Node::Touch);
                }
            }
        }
        if let Some(rest) = path.strip_prefix(CPUFREQ) {
            // policyN/<knob>
            if let Some((policy, knob)) = rest.split_once('/') {
                let digits = policy.strip_prefix("policy").unwrap_or("");
                if !digits.is_empty() && digits.bytes().all(|b| b.is_ascii_digit()) && CPUFREQ_KNOBS.contains(&knob) {
                    return Some(Node::Cpu);
                }
            }
        }
        if let Some(rest) = path.strip_prefix(KGSL) {
            if KGSL_KNOBS.contains(&rest) {
                return Some(Node::Gpu);
            }
        }
        if let Some(rest) = path.strip_prefix(DEVFREQ) {
            // <gpu-devfreq>/{governor,min_freq,max_freq} (e.g. MediaTek / Mali devfreq)
            if let Some((dev, knob)) = rest.split_once('/') {
                if is_gpu_devfreq(dev) && DEVFREQ_KNOBS.contains(&knob) {
                    return Some(Node::Gpu);
                }
            }
        }
        if let Some(rest) = path.strip_prefix("/sys/block/") {
            // <disk>/queue/{scheduler,read_ahead_kb}
            if let Some((disk, knob)) = rest.split_once("/queue/") {
                if is_disk(disk) && (knob == "scheduler" || knob == "read_ahead_kb") {
                    return Some(Node::Storage);
                }
            }
        }
        None
    }

    /// A value the nodes take: one short line of printable ASCII.
    pub fn value_ok(value: &str) -> bool {
        let v = value.strip_suffix('\n').unwrap_or(value);
        !v.is_empty() && v.len() <= MAX_VALUE && v.bytes().all(|b| (0x20..0x7f).contains(&b))
    }
}

/// A GPU devfreq device name under `/sys/class/devfreq` (e.g. Mali / MediaTek gpufreq).
pub fn is_gpu_devfreq(name: &str) -> bool {
    if name.is_empty() || name.contains('/') || name == "." || name == ".." {
        return false;
    }
    let lower = name.to_ascii_lowercase();
    GPU_DEVFREQ_HINTS.iter().any(|h| lower.contains(h))
        && !lower.contains("bus")
        && !lower.contains("llcc")
}

/// sd[a-z]+, mmcblk\d+ or nvme\d+n\d+, the disks KernelTweaks.kt tunes.
fn is_disk(name: &str) -> bool {
    if let Some(rest) = name.strip_prefix("sd") {
        return !rest.is_empty() && rest.bytes().all(|b| b.is_ascii_lowercase());
    }
    if let Some(rest) = name.strip_prefix("mmcblk") {
        return !rest.is_empty() && rest.bytes().all(|b| b.is_ascii_digit());
    }
    if let Some(rest) = name.strip_prefix("nvme") {
        if let Some((a, b)) = rest.split_once('n') {
            let num = |s: &str| !s.is_empty() && s.bytes().all(|b| b.is_ascii_digit());
            return num(a) && num(b);
        }
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;

    fn policy() -> Policy {
        Policy::new(&DeviceConfig {
            scenario_node: Some("/sys/devices/virtual/thermal/thermal_message/sconfig".into()),
            ..Default::default()
        })
    }

    #[test]
    fn allows_only_the_known_nodes() {
        let p = policy();
        assert_eq!(p.node("/sys/devices/virtual/thermal/thermal_message/sconfig"), Some(Node::Scenario));
        assert_eq!(p.node("/sys/kernel/kprofiles/kp_mode"), Some(Node::KProfiles));
        assert_eq!(p.node("/sys/devices/system/cpu/cpufreq/policy7/scaling_max_freq"), Some(Node::Cpu));
        assert_eq!(p.node("/sys/class/kgsl/kgsl-3d0/max_clock_mhz"), Some(Node::Gpu));
        assert_eq!(p.node("/sys/class/devfreq/13000000.mali/max_freq"), Some(Node::Gpu));
        assert_eq!(p.node("/sys/class/devfreq/13000000.mali/governor"), Some(Node::Gpu));
        assert_eq!(p.node("/sys/block/sda/queue/read_ahead_kb"), Some(Node::Storage));
        assert_eq!(p.node("/sys/block/nvme0n1/queue/scheduler"), Some(Node::Storage));
        assert_eq!(p.node("/sys/class/touch/touch_dev/game_mode"), Some(Node::Touch));
        assert_eq!(p.node("/proc/xm_htc_report_rate"), Some(Node::Touch));

        for bad in [
            "/sys/devices/system/cpu/cpufreq/policy7/../../../../../data/x",
            "/sys/devices/system/cpu/cpufreq/policyX/scaling_max_freq",
            "/sys/devices/system/cpu/cpufreq/policy0/scaling_setspeed",
            "/sys/class/kgsl/kgsl-3d0/force_clk_on",
            "/sys/class/kgsl/kgsl-3d0/max_pwrlevel",
            "/sys/class/devfreq/soc:qcom,cpu-cpu-llcc-bw/max_freq",
            "/sys/class/devfreq/13000000.mali/polling_interval",
            "/sys/block/dm-0/queue/scheduler",
            "/sys/class/touch/touch_dev/touch_thp_cmd",
            "/proc/sys/kernel/panic",
            "sys/kernel/kprofiles/kp_mode",
            "/sys//kernel/kprofiles/kp_mode",
        ] {
            assert_eq!(p.node(bad), None, "{bad}");
        }
    }

    #[test]
    fn values_are_one_short_line() {
        assert!(Policy::value_ok("1900800"));
        assert!(Policy::value_ok("schedutil"));
        assert!(Policy::value_ok("3 1\n"));
        assert!(!Policy::value_ok(""));
        assert!(!Policy::value_ok("a\nb"));
        assert!(!Policy::value_ok(&"9".repeat(65)));
    }
}
