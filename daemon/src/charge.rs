use std::fs::{self, OpenOptions};
use std::io::Write;
use std::os::unix::fs::OpenOptionsExt;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use crate::config::CHARGE_STATE_PATH;
use crate::ipc::SharedState;
use crate::sys;

/// Generic battery sysfs snapshot read directly without spawning shell processes.
#[derive(Clone, Debug, PartialEq)]
pub struct BatteryReading {
    pub capacity: i32,
    pub status_int: i32, // Android BatteryManager.BATTERY_STATUS_*: 2=Charging, 3=Discharging, 4=NotCharging, 5=Full
    pub is_charging: bool,
    pub temp_c: f64,
    pub current_ma: i64,
    pub voltage_v: f64,
}

struct PauseNode {
    path: &'static str,
    pause_val: &'static str,
}

// Generic cross-OEM charging enable/suspend sysfs nodes (Qualcomm, MTK, OPlus, Xiaomi, AOSP).
const PAUSE_NODES: &[PauseNode] = &[
    PauseNode {
        path: "/sys/class/power_supply/battery/battery_charging_enabled",
        pause_val: "0",
    },
    PauseNode {
        path: "/sys/class/power_supply/battery/charging_enabled",
        pause_val: "0",
    },
    PauseNode {
        path: "/sys/class/power_supply/battery/mmi_charging_enable",
        pause_val: "0",
    },
    PauseNode {
        path: "/sys/class/oplus_chg/battery/mmi_charging_enable",
        pause_val: "0",
    },
    PauseNode {
        path: "/sys/class/power_supply/battery/input_suspend",
        pause_val: "1",
    },
    PauseNode {
        path: "/sys/class/qcom-battery/input_suspend",
        pause_val: "1",
    },
    PauseNode {
        path: "/sys/class/power_supply/usb/input_suspend",
        pause_val: "1",
    },
];

// Linux power_supply class defines constant_charge_current* in microamperes (uA).
const CURRENT_LIMIT_NODES: &[&str] = &[
    "/sys/class/power_supply/main/constant_charge_current_max",
    "/sys/class/power_supply/battery/constant_charge_current_max",
    "/sys/class/power_supply/battery/constant_charge_current",
];

const LOW_SPEED_MEDIUM_MA: i32 = 1000;
const LOW_SPEED_HIGH_MA: i32 = 500;
const LOW_SPEED_EXTREME_MA: i32 = 100;

const CAPACITY: &str = "/sys/class/power_supply/battery/capacity";

#[derive(Clone)]
struct SavedNode {
    path: String,
    value: i64,
}

pub struct Controller {
    state_path: String,
    pause: Option<SavedNode>,
    limit: Option<SavedNode>,
    manual: Option<bool>,
    unresolved: bool,
}

impl Default for Controller {
    fn default() -> Self {
        Self {
            state_path: CHARGE_STATE_PATH.to_owned(),
            pause: None,
            limit: None,
            manual: None,
            unresolved: false,
        }
    }
}

impl Controller {
    pub fn load() -> Self {
        Self::load_from(CHARGE_STATE_PATH)
    }

    pub fn load_from(state_path: &str) -> Self {
        let mut state = Self {
            state_path: state_path.to_owned(),
            ..Self::default()
        };
        let raw = match fs::read_to_string(state_path) {
            Ok(raw) => raw,
            Err(error) => {
                state.unresolved = error.kind() != std::io::ErrorKind::NotFound;
                return state;
            }
        };
        state.parse_record(&raw, read_sysfs_i64);
        state
    }

    fn parse_record(&mut self, raw: &str, read_node: impl Fn(&str) -> Option<i64>) {
        for line in raw.lines().map(str::trim).filter(|line| !line.is_empty()) {
            if matches!(line, "paused=1" | "paused=0") || line.starts_with("saved_max_ua=") {
                continue;
            }
            let mut fields = line.split('\t');
            let (Some(kind), Some(path), Some(raw_value)) =
                (fields.next(), fields.next(), fields.next())
            else {
                self.unresolved = true;
                continue;
            };
            let Ok(value) = raw_value.parse() else {
                self.unresolved = true;
                continue;
            };
            let node = SavedNode {
                path: path.to_owned(),
                value,
            };
            if kind == "pause"
                && (CURRENT_LIMIT_NODES.contains(&path)
                    || PAUSE_NODES.iter().any(|entry| entry.path == path))
            {
                self.unresolved |= self.pause.replace(node).is_some();
            } else if kind == "limit" && CURRENT_LIMIT_NODES.contains(&path) {
                self.unresolved |= self.limit.replace(node).is_some();
            } else {
                self.unresolved = true;
            }
        }
        if self.pause.is_none() && raw.lines().any(|line| line.trim() == "paused=1") {
            let saved_limit = raw
                .lines()
                .find_map(|line| line.trim().strip_prefix("saved_max_ua="));
            let mut candidates = Vec::new();
            match saved_limit {
                Some(raw_value) if raw_value.parse::<i64>().is_ok_and(|value| value > 0) => {
                    if let Ok(value) = raw_value.parse::<i64>() {
                        for &path in CURRENT_LIMIT_NODES {
                            if read_node(path) == Some(0) {
                                candidates.push(SavedNode {
                                    path: path.to_owned(),
                                    value,
                                });
                            }
                        }
                    }
                }
                None | Some("0") => {
                    for node in PAUSE_NODES {
                        if read_node(node.path) == node.pause_val.parse::<i64>().ok() {
                            candidates.push(SavedNode {
                                path: node.path.to_owned(),
                                value: if node.pause_val == "0" { 1 } else { 0 },
                            });
                        }
                    }
                }
                _ => {}
            }
            if candidates.len() == 1 {
                self.pause = candidates.pop();
            } else {
                self.unresolved = true;
            }
        }
    }

    fn persist(&self) -> bool {
        if self.unresolved {
            return false;
        }
        if self.pause.is_none() && self.limit.is_none() {
            return match fs::remove_file(&self.state_path) {
                Ok(()) => true,
                Err(e) if e.kind() == std::io::ErrorKind::NotFound => true,
                Err(e) => {
                    sys::log_line(&format!("charge: cannot remove state: {e}"));
                    false
                }
            };
        }
        let tmp = format!("{}.tmp", self.state_path);
        let result = (|| -> std::io::Result<()> {
            let mut file = OpenOptions::new()
                .write(true)
                .create(true)
                .truncate(true)
                .mode(0o600)
                .custom_flags(sys::O_NOFOLLOW)
                .open(&tmp)?;
            for (kind, node) in [("pause", &self.pause), ("limit", &self.limit)] {
                if let Some(node) = node {
                    writeln!(file, "{kind}\t{}\t{}", node.path, node.value)?;
                }
            }
            fs::rename(&tmp, &self.state_path)
        })();
        if let Err(error) = result {
            sys::log_line(&format!("charge: cannot save state: {error}"));
            return false;
        }
        true
    }

    pub fn restore_defaults(&mut self) -> bool {
        if self.unresolved {
            return false;
        }
        let pause = self.restore(true);
        let limit = self.restore(false);
        pause && limit && self.persist()
    }

    pub fn recovery_is_blocked(&self) -> bool {
        self.unresolved
    }

    pub fn has_pending_recovery(&self) -> bool {
        self.unresolved || self.pause.is_some() || self.limit.is_some()
    }

    pub fn paused(&self) -> bool {
        self.pause.is_some()
    }

    fn slot(&mut self, pause: bool) -> &mut Option<SavedNode> {
        if pause {
            &mut self.pause
        } else {
            &mut self.limit
        }
    }

    fn restore(&mut self, pause: bool) -> bool {
        if self.unresolved {
            return false;
        }
        let Some(saved) = self.slot(pause).clone() else {
            return true;
        };
        if !write_sysfs(&saved.path, saved.value)
            || read_sysfs_i64(&saved.path) != Some(saved.value)
        {
            return false;
        }
        *self.slot(pause) = None;
        if !self.persist() {
            *self.slot(pause) = Some(saved);
            return false;
        }
        if pause {
            set_pause_property(false);
        }
        true
    }

    fn remember_and_write(&mut self, path: &str, target: i64, pause: bool) -> bool {
        let Some(value) = read_sysfs_i64(path) else {
            return false;
        };
        if value == target {
            return !pause;
        }
        *self.slot(pause) = Some(SavedNode {
            path: path.to_owned(),
            value,
        });
        // 内核可能拒写（节点被别的驱动占用），write 成功不代表真的生效；
        // 不读回就会把「没暂停」当成功上报，用户看到已暂停但仍在充电。
        if self.persist() && write_sysfs(path, target) && read_sysfs_i64(path) == Some(target) {
            return true;
        }
        // 写失败时节点可能已被写动但读回不一致：先尽力恢复原值，确认已恢复才丢弃记录。
        // 回滚也确认不了就保留 SavedNode（状态文件仍有原始值），交给 restore_defaults 重试。
        if read_sysfs_i64(path) != Some(value) {
            let _ = write_sysfs(path, value);
        }
        if read_sysfs_i64(path) == Some(value) {
            *self.slot(pause) = None;
            self.persist();
        }
        false
    }

    fn set_paused(&mut self, paused: bool) -> bool {
        if self.unresolved {
            return false;
        }
        if !paused {
            return self.restore(true);
        }
        if self.paused() {
            return true;
        }
        if !self.restore(false) {
            return false;
        }
        for (path, value) in PAUSE_NODES
            .iter()
            .map(|node| (node.path, if node.pause_val == "0" { 0 } else { 1 }))
            .chain(CURRENT_LIMIT_NODES.iter().map(|&path| (path, 0)))
        {
            if self.remember_and_write(path, value, true) {
                set_pause_property(true);
                return true;
            }
            if self.paused() {
                // 上一个节点写动后无法确认恢复，记录仍是待恢复状态，不能再用下一个节点覆盖它。
                return false;
            }
        }
        false
    }

    pub fn manual_pause(&mut self, paused: bool) -> bool {
        if !self.set_paused(paused) {
            return false;
        }
        self.manual = Some(paused);
        true
    }

    pub fn clear_manual_override(&mut self) {
        self.manual = None;
    }

    fn set_limit(&mut self, limit_ma: Option<i32>) -> bool {
        if self.unresolved {
            return false;
        }
        let Some(limit) = limit_ma else {
            return self.restore(false);
        };
        let target = i64::from(limit.clamp(100, 12000)) * 1000;
        if let Some(node) = &self.limit {
            return read_sysfs_i64(&node.path) == Some(target)
                || (write_sysfs(&node.path, target) && read_sysfs_i64(&node.path) == Some(target));
        }
        for path in CURRENT_LIMIT_NODES {
            if self.remember_and_write(path, target, false) {
                return true;
            }
            if self.limit.is_some() {
                // 写动后无法确认恢复，保留原值记录，避免尝试下一个节点时把它覆盖掉。
                return false;
            }
        }
        false
    }
}

fn set_pause_property(paused: bool) {
    let _ = sys::run_command_quiet(
        "/system/bin/setprop",
        &["vtools.bp", if paused { "1" } else { "0" }],
    );
}

pub fn can_manage(_config: &crate::config::DaemonConfig) -> bool {
    let writable = |path: &str| {
        read_sysfs_i64(path).is_some() && OpenOptions::new().write(true).open(path).is_ok()
    };
    let can_limit = CURRENT_LIMIT_NODES.iter().any(|path| writable(path));
    let can_pause = can_limit || PAUSE_NODES.iter().any(|node| writable(node.path));
    can_pause && read_charge_status().is_some() && read_sysfs_i64(CAPACITY).is_some()
}

pub fn read_charge_status() -> Option<i32> {
    let status = fs::read_to_string("/sys/class/power_supply/battery/status").ok()?;
    Some(match status.trim() {
        "Charging" => 2,
        "Discharging" => 3,
        "Not charging" => 4,
        "Full" => 5,
        "Unknown" => 1,
        _ => return None,
    })
}

pub fn read_battery(current_unit: i32) -> Option<BatteryReading> {
    let cap = read_sysfs_i64("/sys/class/power_supply/battery/capacity")? as i32;
    let status_int = read_charge_status()?;
    let is_charging = status_int == 2;

    let temp_c = read_sysfs_i64("/sys/class/power_supply/battery/temp")
        .map_or(-1.0, |value| value as f64 / 10.0);

    let safe_unit = if current_unit == 0 {
        -1000
    } else {
        current_unit
    } as i64;
    let raw_cur = read_sysfs_i64("/sys/class/power_supply/battery/current_now")?;
    // current_now 的单位跟驱动走：高通和部分 MTK 给微安（-1500000），
    // realme / OPLUS 这类直接给毫安（-63）。配置按微安算（单位绝对值 >= 1000）
    // 却读回个位数时，说明驱动给的是毫安 —— 先补到微安再换算。
    // 用户手动校准成 ±1（表示 raw 本身就是毫安）时走原路径，不覆盖他的手选。
    // current_max 与 current_now 同单位、量级更大，用它判断比猜读数本身可靠 ——
    // 待机电流太小，单看读数分不开 8mA 和 8A。读不到时才按自身量级兜底。
    let microamps = match read_sysfs_i64("/sys/class/power_supply/battery/current_max") {
        Some(max) if max > 0 => max > 20_000,
        _ => raw_cur.unsigned_abs() > 10_000,
    };
    let current_ma = if safe_unit.unsigned_abs() >= 1000 && !microamps {
        raw_cur.saturating_mul(1000).checked_div(safe_unit)?
    } else {
        raw_cur.checked_div(safe_unit)?
    };

    let raw_volt =
        read_sysfs_i64("/sys/class/power_supply/battery/voltage_now").unwrap_or(3_850_000);
    let voltage_v = if raw_volt > 100_000 {
        (raw_volt as f64) / 1_000_000.0
    } else if raw_volt > 100 {
        (raw_volt as f64) / 1_000.0
    } else if raw_volt > 0 {
        raw_volt as f64
    } else {
        3.85
    };

    Some(BatteryReading {
        capacity: cap.clamp(0, 100),
        status_int,
        is_charging,
        temp_c,
        current_ma,
        voltage_v,
    })
}

fn read_sysfs_i64(path: &str) -> Option<i64> {
    fs::read_to_string(path).ok()?.trim().parse::<i64>().ok()
}

fn write_sysfs(path: &str, value: i64) -> bool {
    OpenOptions::new()
        .write(true)
        .open(path)
        .and_then(|mut file| write!(file, "{value}"))
        .is_ok()
}

fn is_in_sleep_window(now_min: i32, sleep_min: i32, get_up_min: i32) -> bool {
    if get_up_min > sleep_min {
        now_min >= sleep_min && now_min <= get_up_min
    } else if get_up_min < sleep_min {
        now_min >= sleep_min || now_min <= get_up_min
    } else {
        false
    }
}

fn minutes_until_get_up(now_min: i32, get_up_min: i32) -> i32 {
    if get_up_min >= now_min {
        get_up_min - now_min
    } else {
        (1440 - now_min) + get_up_min
    }
}

pub fn start_charge_thread(
    state: Arc<Mutex<SharedState>>,
    controller: Arc<Mutex<Controller>>,
) -> thread::JoinHandle<bool> {
    thread::spawn(move || {
        let _ = sys::CHARGE_THREAD.set(thread::current());
        let mut generation = 0;
        let mut supported = false;
        let mut probe_at = Instant::now();
        let mut previous_limit = None;
        let mut wrote_hardware = false;
        let mut pending_startup_recovery =
            controller.lock().is_ok_and(|hw| hw.has_pending_recovery());
        while !sys::stop_requested() {
            let Ok(st) = state.lock() else { break };
            let next_generation = st.config_generation;
            let config = st.config.clone();
            let active = !st.staged && st.is_cap_committed(crate::ipc::CAP_CHARGE);
            drop(st);

            let changed = next_generation != generation;
            if changed || Instant::now() >= probe_at {
                generation = next_generation;
                supported = can_manage(&config)
                    && controller.lock().is_ok_and(|hw| !hw.recovery_is_blocked());
                probe_at = Instant::now() + Duration::from_secs(30);
            }

            if !active {
                if let Ok(mut st) = state.lock() {
                    st.charge_ready = supported;
                    st.probed_caps |= crate::ipc::CAP_CHARGE;
                }
                sys::wait_for_work(Duration::from_secs(15), &sys::CHARGE_THREAD);
                continue;
            }

            if pending_startup_recovery {
                let mut blocked = true;
                let mut paused_now = false;
                if let Ok(mut hw) = controller.lock() {
                    if !hw.has_pending_recovery() || hw.restore_defaults() {
                        pending_startup_recovery = false;
                        blocked = false;
                    }
                    paused_now = hw.paused();
                }
                if let Ok(mut st) = state.lock() {
                    st.charge_recovery_needed = blocked;
                    st.charge_paused = paused_now;
                    if blocked {
                        st.charge_ready = false;
                    }
                }
                if blocked {
                    sys::wait_for_work(Duration::from_secs(15), &sys::CHARGE_THREAD);
                    continue;
                }
            }

            wrote_hardware = true;

            let mut seconds = 15;
            {
                let Ok(mut hw) = controller.lock() else { break };
                if !state.lock().is_ok_and(|st| {
                    st.config_generation == generation
                        && !st.staged
                        && st.is_cap_committed(crate::ipc::CAP_CHARGE)
                }) {
                    continue;
                }
                if hw.recovery_is_blocked() {
                    if let Ok(mut st) = state.lock() {
                        st.charge_recovery_needed = true;
                        st.charge_ready = false;
                    }
                    drop(hw);
                    sys::wait_for_work(Duration::from_secs(15), &sys::CHARGE_THREAD);
                    continue;
                }
                let mut ready = supported;
                if !supported && hw.manual.is_none() {
                    let restored_pause = hw.restore(true);
                    let restored_limit = hw.restore(false);
                    ready = !restored_pause || !restored_limit;
                    previous_limit = None;
                } else if let (Some(status), Some(capacity)) =
                    (read_charge_status(), read_sysfs_i64(CAPACITY))
                {
                    let capacity = capacity.clamp(0, 100) as i32;
                    if status == 2 || hw.paused() {
                        seconds = 5;
                    }
                    let paused = hw.manual.unwrap_or_else(|| {
                        config.charge_bp_enabled
                            && (capacity >= config.charge_bp_level
                                || (hw.paused() && capacity > config.charge_bp_level - 20))
                    });
                    if paused != hw.paused() && !hw.set_paused(paused) {
                        ready = hw.paused() || hw.limit.is_some();
                    }
                    let target = if status == 2 && !hw.paused() {
                        target_limit(&config, capacity)
                    } else {
                        None
                    };
                    if changed
                        || target != previous_limit
                        || (target.is_none() && hw.limit.is_some())
                        || (target.is_some()
                            && hw.limit.as_ref().is_some_and(|node| {
                                read_sysfs_i64(&node.path) != target.map(|ma| i64::from(ma) * 1000)
                            }))
                    {
                        if hw.set_limit(target) {
                            previous_limit = target;
                        } else {
                            ready = hw.paused() || hw.limit.is_some();
                        }
                    }
                } else {
                    ready = hw.paused() || hw.limit.is_some();
                }
                if let Ok(mut st) = state.lock() {
                    st.charge_paused = hw.paused();
                    st.charge_ready = ready;
                }
            }
            sys::wait_for_work(Duration::from_secs(seconds), &sys::CHARGE_THREAD);
        }
        if !wrote_hardware {
            return true;
        }
        let Ok(mut hw) = controller.lock() else {
            return false;
        };
        let restored = hw.restore_defaults();
        if !restored {
            sys::log_line("charge: shutdown could not restore the original hardware settings");
        }
        restored
    })
}

fn target_limit(config: &crate::config::DaemonConfig, capacity: i32) -> Option<i32> {
    let regular = config
        .charge_qc_enabled
        .then_some(config.charge_qc_limit_ma);
    if !config.charge_night_mode || capacity < 20 {
        return regular;
    }
    let Some(now) = sys::local_minutes_of_day() else {
        return regular;
    };
    if !is_in_sleep_window(now, config.charge_sleep_min, config.charge_get_up_min) {
        return regular;
    }
    let target = if config.charge_bp_enabled {
        config.charge_bp_level
    } else {
        100
    };
    let minutes = i64::from(minutes_until_get_up(now, config.charge_get_up_min).max(1));
    let needed =
        i64::from((target - capacity).max(0)) * i64::from(config.battery_capacity_mah) / 100;
    let avg = (needed * 60 / minutes) as i32;
    let limit = [LOW_SPEED_EXTREME_MA, LOW_SPEED_HIGH_MA, LOW_SPEED_MEDIUM_MA]
        .into_iter()
        .find(|&step| avg <= step)
        .unwrap_or(avg);
    Some(limit.min(config.charge_qc_limit_ma))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ambiguous_legacy_pause_keeps_partial_limit_record_unresolved() {
        for matches in [0, 1, 2] {
            let mut controller = Controller::default();
            let record = format!(
                "paused=1\nsaved_max_ua=2000000\nlimit\t{}\t2500000\n",
                CURRENT_LIMIT_NODES[0]
            );
            controller.parse_record(&record, |path| {
                CURRENT_LIMIT_NODES[..matches].contains(&path).then_some(0)
            });
            assert_eq!(controller.recovery_is_blocked(), matches != 1);
            assert_eq!(controller.paused(), matches == 1);
            if matches != 1 {
                assert!(!controller.restore_defaults());
                assert!(controller.limit.is_some());
            }
        }
    }

    #[test]
    #[allow(clippy::permissions_set_readonly_false)]
    fn restore_keeps_saved_node_when_readback_does_not_match() {
        let dir = std::env::temp_dir().join(format!("scene_charge_test_{}", std::process::id()));
        let _ = fs::create_dir_all(&dir);
        let state_path = dir.join("charge.state");
        let node_path = dir.join("fake_node");
        fs::write(&node_path, "0\n").unwrap();

        let mut controller = Controller {
            state_path: state_path.to_string_lossy().into_owned(),
            pause: Some(SavedNode {
                path: node_path.to_string_lossy().into_owned(),
                value: 1,
            }),
            ..Controller::default()
        };
        // Make the fake node read-only so write_sysfs fails, or verify mismatch keeps slot.
        let mut perms = fs::metadata(&node_path).unwrap().permissions();
        perms.set_readonly(true);
        fs::set_permissions(&node_path, perms).unwrap();
        assert!(!controller.restore(true));
        assert!(controller.pause.is_some());

        let mut perms = fs::metadata(&node_path).unwrap().permissions();
        perms.set_readonly(false);
        fs::set_permissions(&node_path, perms).unwrap();
        assert!(controller.manual_pause(false));
        assert_eq!(controller.manual, Some(false));
        assert!(controller.pause.is_none());
        assert_eq!(read_sysfs_i64(&node_path.to_string_lossy()), Some(1));

        let _ = fs::remove_dir_all(&dir);
    }
}
