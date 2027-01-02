# ZeroEngine device config

ZeroEngine works out most of a device by itself: CPU clusters and their frequency steps, GPU
levels, the block device, whether KProfiles and the touch HAL are there. What it cannot know is
written in one file in the device tree:

```make
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/zeroengine/device.json:$(TARGET_COPY_OUT_PRODUCT)/etc/zeroengine/device.json
```

`/product` is labeled `system_file`, which ZeroEngine (`system_app`) reads without a rule of its
own. `/system_ext/etc/zeroengine/device.json` is read too when `/product` has none.

Every block is optional. A block that is missing is never filled with another device's numbers:
the feature is either worked out from sysfs or switched off and hidden. A block that does not
parse is logged (`ZeroEngineDeviceConfig`) and skipped; the other blocks still apply.

The POCO F7 file is `device/xiaomi/onyx/configs/zeroengine/device.json`.

## Without a config

| Feature | Without its block |
|---|---|
| Thermal scenarios (Performance tab modes, a game's own scenario) | Off and hidden. Game profiles still set KProfiles and the GameManager mode |
| Skin temperature (HUD, Heat Guard, session reports) | The skin zone is unknown; the battery temperature stands in where a skin value is needed |
| Board temperature | Xiaomi's `thermal_message/board_sensor_temp` when the device has it, else unknown |
| Game skin loop (Balanced and Battery games held at a skin temperature) | Off |
| Expert mode CPU limits | The lowest maximum is half a cluster's top frequency, the highest minimum 60 % of it |
| Expert mode GPU limits | The floor is the middle GPU level |
| Expert mode storage | The first `sd*`, `mmcblk*` or `nvme*n*` disk |
| Touch driver nodes (when there is no touch HAL) | Xiaomi's `/sys/class/touch/touch_dev` and `/proc/xm_htc_report_rate`, used only when they exist |
| TCP congestion control (BBR / CUBIC) | Shown only when the kernel exposes at least 2 algorithms in `/proc/sys/net/ipv4/tcp_available_congestion_control` |
| Bypass Charging | Shown only when `BypassCharging` (`dev.fakhrads.bypasscharging.control`) is installed |
| Frame generation (`native/zeroframe`) | Not in this file: off and hidden unless the product sets `IS_DEVICE_SUPPORT_ZEROFRAME := true` before it inherits `zeroengine.mk` |
| Wet touch rejection | Shown only when Xiaomi's `touchfeature` HAL is declared |

## Schema (version 1)

```json
{
  "version": 1,
  "device": "codename",
  "thermal": {
    "scenario_node": "/sys/devices/virtual/thermal/thermal_message/sconfig",
    "scenarios": { "normal": 0, "game": 18, "strict_game": 19, "heavy_game": 20 },
    "skin_zone": "quiet_therm",
    "board_temp_node": "/sys/devices/virtual/thermal/thermal_message/board_sensor_temp",
    "virtual_skin": { "compensation_mc": 1034, "weights": { "quiet_therm": 715, "battery": 242 } }
  },
  "game_skin_loop": {
    "target_mc": 39000,
    "emergency_mc": 50000,
    "clusters": [
      { "policy": 0, "floor_khz": 1075200, "ceiling_khz": 1900800, "exponent": 0.45, "emergency_khz": 1075200 }
    ],
    "gpu": { "floor_mhz": 644, "ceiling_mhz": 965 }
  },
  "limits": {
    "cpu": [ { "first_cpu": 0, "min_freq_at_most_khz": 1516800, "max_freq_at_least_khz": 1248000 } ],
    "gpu_floor_mhz": 644
  },
  "storage": { "block": "sda" },
  "touch": { "sysfs_dir": "/sys/class/touch/touch_dev", "report_rate_node": "/proc/xm_htc_report_rate" },
  "disabled_features": ["tcp", "wet_touch"]
}
```

### thermal

Xiaomi devices only: the scenarios are mi_thermald's, picked by writing a number to
`scenario_node`.

- `scenarios`: the device's number for each scenario ZeroEngine uses. `normal` is required,
  without it the block is ignored. A scenario that is not listed falls back to `normal` and is
  not offered as a game's own scenario. Names:

  | Name | Used for | POCO F7 |
  |---|---|---|
  | `normal` | Everything not listed below | 0 |
  | `normal_plus` | Normal+ mode | 50 (per-normal) |
  | `no_limits` | No limits / Bypass mode | 6 (evaluation) |
  | `navigation` | Not used at the moment (maps apps get normal) | 10 |
  | `video` | Ultra Cool mode | 11 |
  | `videochat` | A video call | 14 |
  | `camera` | Camera apps | 15 |
  | `game` | Performance game profile | 18 (tgame) |
  | `strict_game` | Balanced game profile | 19 (mgame) |
  | `heavy_game` | Heavy game profile | 20 (yuanshen) |

  The numbers are in the device's thermal configs: look for the `thermal-<scenario>.conf` files
  under `/vendor/etc` and for the scenario map in PowerKeeper or Joyose of the stock ROM. Check
  every number on the device: write it to the node and confirm with
  `cat /sys/class/thermal/thermal_message/sconfig` and the thermal daemon's log that the matching
  config was loaded.
- `skin_zone`: the thermal zone `type` that reads the back of the phone.
- `board_temp_node`: a node with the board temperature in millidegrees.
- `virtual_skin`: the skin sensor the thermal daemon itself follows, as weighted zones
  (`weights`, by zone `type`) plus `compensation_mc`, the way Xiaomi's VIRTUAL-SENSOR configs are
  written. Without it the skin is `skin_zone`.

The node has to be writable by ZeroEngine: give `system_app` the file in the device's sepolicy
(the POCO F7 does it in `sepolicy/vendor/zeroengine.te`).

### game_skin_loop

Holds a Balanced or Battery game at `target_mc` (skin, from `virtual_skin` or `skin_zone`) by
lowering `scaling_max_freq` of each listed cpufreq `policy` between `floor_khz` and `ceiling_khz`,
and kgsl `max_clock_mhz` between the `gpu` floor and ceiling. A cluster follows
`output^exponent`, so the cluster with the highest exponent comes down first. From
`emergency_mc` every cluster drops to `emergency_khz`. Values are snapped to the steps the kernel
lists. Leave the block out until the numbers have been measured on the device: pick ceilings at
the frequency where a cluster's power per MHz climbs steeply, floors where a game still runs.

### limits

The range Expert mode offers, so a limit that makes the device unusable cannot be picked.

- `cpu`: per cluster, by its first CPU (an entry covers every cluster up to the next one):
  `min_freq_at_most_khz` is the highest minimum, `max_freq_at_least_khz` the lowest maximum.
- `gpu_floor_mhz`: no GPU maximum below it and no GPU minimum above it. Use the floor the power
  HAL holds while SurfaceFlinger blurs, if the device has one.

### storage

`block`: the disk under `/sys/block` whose scheduler and read-ahead Expert mode sets. Expert mode
shows them only when ZeroEngine can write them: label the nodes and grant `system_app` in the
device's sepolicy.

### touch

The touch driver's nodes, used only when the device has no `vendor.xiaomi.hw.touchfeature` HAL.
`sysfs_dir` has to hold `touch_filters`, `game_mode` and `bump_sample_rate` like Xiaomi's driver.

### disabled_features

Optional list of feature keys to force-disable and hide in the UI even if the underlying sysfs node,
HAL, or companion app is present on the device. Unknown entries are logged and ignored.

| Key | Effect |
|---|---|
| `tcp` | Hides TCP congestion control (BBR/CUBIC) picker and skips boot restore |
| `kprofiles` | Treats KProfiles as unavailable |
| `thermal` | Treats thermal scenarios as unavailable |
| `bypass_charging` | Hides Bypass Charging / Battery Hold entries |
| `wet_touch` | Hides Wet touch rejection settings |
| `expert` | Hides Expert mode entry |
| `heat_guard` | Hides Heat Guard controls |
| `mobile_data_always_on` | Hides Mobile data always on toggle |

## MediaTek vs Qualcomm notes

- **Qualcomm (Adreno / KGSL):** `BoardConfig.mk` automatically adds `sepolicy/qcom` when
  `BOARD_USES_QCOM_HARDWARE := true`. GPU telemetry, Expert mode GPU limits, DDR frequency, and
  `BoostFramework` perf locks (`SchedBoost` / `GpuFloor`) are auto-detected.
- **MediaTek (Mali / Immortalis / Dimensity):**
  - GPU monitoring automatically falls back from KGSL to `/sys/class/devfreq/*mali*`,
    `/sys/kernel/ged/hal/{gpu_utilization,current_freqency}`, `/proc/gpufreqv2/gpufreq_status`,
    and `/proc/mali/utilization`.
  - DDR monitoring falls back from `bus_dcvs` to `/sys/class/devfreq/*dvfsrc*/cur_freq`.
  - Expert mode GPU limits and `game_skin_loop` GPU capping support `/sys/class/devfreq/*mali*`
    (`governor`, `min_freq`, `max_freq`).
  - Because MediaTek vendor trees use different SELinux type names for GED/gpufreq/devfreq nodes,
    grant read (and optional write) permissions for `system_app` and `zeroengined` in your device's
    own `sepolicy/vendor/zeroengine.te`.
