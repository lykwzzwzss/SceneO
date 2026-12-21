use std::fs;
use std::os::unix::fs::PermissionsExt;
use std::path::Path;

pub const BUILD_ID: &str = env!("SCENE_BUILD_ID");
pub const LOCK_PATH: &str = "/data/adb/scene_daemon.lock";
pub const BASE_DIR: &str = "/data/adb/scene_daemon";
pub const BIN_DIR: &str = "/data/adb/scene_daemon/bin";
pub const CONFIG_DIR: &str = "/data/adb/scene_daemon/config";
pub const RUN_DIR: &str = "/data/adb/scene_daemon/run";
pub const STATE_DIR: &str = "/data/adb/scene_daemon/state";

pub const CONFIG_PATH: &str = "/data/adb/scene_daemon/config/scene_daemon.conf";
pub const APP_MODES_PATH: &str = "/data/adb/scene_daemon/config/scene_app_modes.tsv";
pub const CUSTOM_MODES_PATH: &str = "/data/adb/scene_daemon/config/custom_modes.conf";
pub const CAPS_PATH: &str = "/data/adb/scene_daemon/config/active_caps";
pub const LIFECYCLE_PATH: &str = "/data/adb/scene_daemon/config/lifecycle.conf";
pub const PID_PATH: &str = "/data/adb/scene_daemon/run/daemon.pid";
pub const LOG_PATH: &str = "/data/adb/scene_daemon/run/daemon.log";
pub const BOOT_MARK_PATH: &str = "/data/adb/scene_daemon/run/boot_started";
pub const CHARGE_STATE_PATH: &str = "/data/adb/scene_daemon/state/charge_state";
pub const LEGACY_CHARGE_STATE_PATH: &str = "/data/adb/scene_charge_state";
pub const CHARGE_SAMPLES_PATH: &str = "/data/adb/scene_daemon/state/charge_samples.tsv";
pub const CHARGE_DRAIN_PATH: &str = "/data/adb/scene_daemon/state/charge_drain.tsv";
pub const POWER_SAMPLES_PATH: &str = "/data/adb/scene_daemon/state/power_samples.tsv";
pub const POWER_DRAIN_PATH: &str = "/data/adb/scene_daemon/state/power_drain.tsv";
pub const PKG_NAME: &str = "com.omarea.vtools";
pub const KEEP_ALIVE_SERVICE: &str = "com.omarea.vtools/.services.KeepAliveService";

pub fn ensure_runtime_dirs() {
    for dir in [BASE_DIR, BIN_DIR, CONFIG_DIR, RUN_DIR, STATE_DIR] {
        if fs::create_dir_all(dir).is_ok() {
            if let Ok(meta) = fs::symlink_metadata(dir) {
                if !meta.file_type().is_symlink() {
                    let _ = fs::set_permissions(Path::new(dir), fs::Permissions::from_mode(0o700));
                }
            }
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct DaemonConfig {
    pub keepalive_enabled: bool,
    pub a11y_enabled: bool,
    /// 用户明确想要无障碍（动态调度或跳过广告在开）时，掉线后由 daemon 写回
    pub a11y_keep: bool,
    pub oom_adj: i32,

    // Charge control
    pub charge_bp_enabled: bool,
    pub charge_bp_level: i32,
    pub charge_qc_enabled: bool,
    pub charge_qc_limit_ma: i32,
    pub charge_night_mode: bool,
    pub charge_sleep_min: i32,
    pub charge_get_up_min: i32,
    pub battery_capacity_mah: i32,

    // Curve sampling
    pub curve_enabled: bool,
    pub current_unit: i32,
    pub charge_unit_revision: u64,

    // Dynamic performance scheduler
    pub sched_enabled: bool,
    pub sched_custom_enabled: bool,
    pub sched_switch_delay: bool,
    pub sched_default_mode: String,
    pub sched_sleep_mode: String,
    pub sched_powercfg_path: String,
}

impl Default for DaemonConfig {
    fn default() -> Self {
        Self {
            keepalive_enabled: true,
            a11y_enabled: false,
            a11y_keep: false,
            oom_adj: -800,
            charge_bp_enabled: false,
            charge_bp_level: 90,
            charge_qc_enabled: false,
            charge_qc_limit_ma: 3000,
            charge_night_mode: false,
            charge_sleep_min: 22 * 60 + 30,
            charge_get_up_min: 7 * 60,
            battery_capacity_mah: 4500,
            curve_enabled: true,
            current_unit: -1000,
            charge_unit_revision: 0,
            sched_enabled: false,
            sched_custom_enabled: false,
            sched_switch_delay: false,
            sched_default_mode: "balance".to_string(),
            sched_sleep_mode: "powersave".to_string(),
            sched_powercfg_path: "/data/adb/scene_daemon/bin/powercfg.sh".to_string(),
        }
    }
}

pub fn read_lifecycle_staged() -> bool {
    let Ok(content) = fs::read_to_string(LIFECYCLE_PATH) else {
        return false;
    };
    for raw_line in content.lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if let Some((k, v)) = line.split_once('=') {
            if k.trim() == "stage" {
                return v.trim() == "pending";
            }
        }
    }
    false
}

pub fn write_active_caps(mask: u8) -> std::io::Result<()> {
    use std::io::Write;
    use std::os::unix::fs::OpenOptionsExt;
    let tmp = format!("{CAPS_PATH}.tmp");
    let mut file = fs::OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .mode(0o600)
        .custom_flags(crate::sys::O_NOFOLLOW)
        .open(&tmp)?;
    let written = (|| -> std::io::Result<()> {
        writeln!(file, "{mask}")?;
        // COMMIT 的授权结果要能扛住掉电/重启：先 fsync 临时文件，再原子 rename。
        file.sync_all()
    })();
    drop(file);
    if let Err(error) = written {
        let _ = fs::remove_file(&tmp);
        return Err(error);
    }
    match fs::rename(&tmp, CAPS_PATH) {
        Ok(()) => Ok(()),
        Err(error) => {
            let _ = fs::remove_file(&tmp);
            Err(error)
        }
    }
}

pub fn read_lifecycle_caps() -> u8 {
    match fs::read_to_string(CAPS_PATH) {
        Ok(raw) => return raw.trim().parse().unwrap_or(0),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
        Err(_) => return 0,
    }
    let Ok(content) = fs::read_to_string(LIFECYCLE_PATH) else {
        return 0;
    };
    for raw_line in content.lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if let Some((k, v)) = line.split_once('=') {
            if k.trim() == "caps" {
                return crate::ipc::parse_caps_mask(v.trim());
            }
        }
    }
    0
}

impl DaemonConfig {
    pub fn load() -> Self {
        let mut cfg = Self::default();
        let Ok(content) = fs::read_to_string(CONFIG_PATH) else {
            return cfg;
        };
        for raw_line in content.lines() {
            let line = raw_line.trim();
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            let Some((k, v)) = line.split_once('=') else {
                continue;
            };
            let key = k.trim();
            let val = v.trim();
            let as_bool = || val == "1" || val.eq_ignore_ascii_case("true");
            match key {
                "keepalive_enabled" => cfg.keepalive_enabled = as_bool(),
                "a11y_enabled" => cfg.a11y_enabled = as_bool(),
                "a11y_keep" => cfg.a11y_keep = as_bool(),
                "oom_adj" => {
                    if let Ok(parsed) = val.parse::<i32>() {
                        cfg.oom_adj = parsed.clamp(-950, 0);
                    }
                }
                "charge_bp_enabled" => cfg.charge_bp_enabled = as_bool(),
                "charge_bp_level" => {
                    if let Ok(parsed) = val.parse::<i32>() {
                        cfg.charge_bp_level = parsed.clamp(30, 100);
                    }
                }
                "charge_qc_enabled" => cfg.charge_qc_enabled = as_bool(),
                "charge_qc_limit_ma" => {
                    if let Ok(parsed) = val.parse::<i32>() {
                        cfg.charge_qc_limit_ma = parsed.clamp(100, 12000);
                    }
                }
                "charge_night_mode" => cfg.charge_night_mode = as_bool(),
                "charge_sleep_min" => {
                    if let Ok(parsed) = val.parse::<i32>() {
                        cfg.charge_sleep_min = parsed.clamp(0, 1439);
                    }
                }
                "charge_get_up_min" => {
                    if let Ok(parsed) = val.parse::<i32>() {
                        cfg.charge_get_up_min = parsed.clamp(0, 1439);
                    }
                }
                "battery_capacity_mah" => {
                    if let Ok(parsed) = val.parse::<i32>() {
                        cfg.battery_capacity_mah = parsed.clamp(1000, 20000);
                    }
                }
                "curve_enabled" => cfg.curve_enabled = as_bool(),
                "current_unit" => {
                    if let Ok(parsed) = val.parse::<i32>() {
                        if parsed != 0 {
                            cfg.current_unit = parsed;
                        }
                    }
                }
                "charge_unit_revision" => {
                    if let Ok(parsed) = val.parse::<u64>() {
                        cfg.charge_unit_revision = parsed;
                    }
                }
                "sched_enabled" => cfg.sched_enabled = as_bool(),
                "sched_custom_enabled" => cfg.sched_custom_enabled = as_bool(),
                "sched_switch_delay" => cfg.sched_switch_delay = as_bool(),
                "sched_default_mode" => {
                    if is_valid_mode(val) {
                        cfg.sched_default_mode = val.to_string();
                    }
                }
                "sched_sleep_mode" => {
                    if is_valid_mode(val) {
                        cfg.sched_sleep_mode = val.to_string();
                    }
                }
                // 空值表示当前没有可用的调度源（App 不内置脚本，只认外部模块）
                "sched_powercfg_path" if val.is_empty() => {
                    cfg.sched_powercfg_path.clear();
                }
                "sched_powercfg_path" if val.starts_with('/') && !val.contains("..") => {
                    cfg.sched_powercfg_path = val.to_string();
                }
                _ => {}
            }
        }
        cfg
    }
}

pub fn is_valid_mode(mode: &str) -> bool {
    matches!(
        mode,
        "powersave" | "balance" | "performance" | "fast" | "igoned"
    )
}
