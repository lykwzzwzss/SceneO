use std::collections::HashMap;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::os::unix::fs::MetadataExt;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use crate::config::{is_valid_mode, DaemonConfig, APP_MODES_PATH, CUSTOM_MODES_PATH, PKG_NAME};
use crate::ipc::SharedState;
use crate::sys;

const FOREGROUND_POLL: Duration = Duration::from_millis(1500);
const IDLE_FOREGROUND_POLL: Duration = Duration::from_secs(5);
// The app pushes a foreground hint every 10s while accessibility is alive. A 15s lease
// keeps that path cheap, and an explicitly disabled accessibility service drops the hint
// immediately instead of leaving the engine on a stale foreground app for 25s.
const HINT_LEASE: Duration = Duration::from_secs(15);
const SCREEN_OFF_DELAY: Duration = Duration::from_secs(10);
const RETRY_DELAY: Duration = Duration::from_secs(2);

pub fn load_app_modes() -> HashMap<String, String> {
    let mut map = HashMap::new();
    let Ok(text) = fs::read_to_string(APP_MODES_PATH) else {
        return map;
    };
    for raw in text.lines() {
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if let Some((pkg, mode)) = line.split_once('\t') {
            let p = pkg.trim();
            let m = mode.trim();
            if is_valid_package_name(p) && is_valid_mode(m) {
                map.insert(p.to_string(), m.to_string());
            }
        }
    }
    map
}

pub fn is_valid_package_name(pkg: &str) -> bool {
    if pkg.is_empty() || pkg.len() > 160 || !pkg.contains('.') {
        return false;
    }
    pkg.bytes()
        .all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'_')
}

fn is_ignored_overlay_pkg(pkg: &str) -> bool {
    matches!(
        pkg,
        "com.android.systemui"
            | "android"
            | "com.android.permissioncontroller"
            | "com.google.android.permissioncontroller"
    )
}

/// Detect the current foreground package without relying on AccessibilityService.
fn detect_top_package() -> Option<String> {
    if let Some(out) = sys::run_command_capture(
        "/system/bin/dumpsys",
        &["-t", "2", "activity", "activities"],
    ) {
        for line in out.lines() {
            if line.contains("topResumedActivity=") || line.contains("mResumedActivity:") {
                if let Some(pkg) = extract_pkg_from_activity_line(line) {
                    if !is_ignored_overlay_pkg(&pkg) {
                        return Some(pkg);
                    }
                }
            }
        }
    }
    if let Some(out) =
        sys::run_command_capture("/system/bin/dumpsys", &["-t", "2", "window", "displays"])
    {
        for line in out.lines() {
            if line.contains("mCurrentFocus=") || line.contains("mFocusedApp=") {
                if let Some(pkg) = extract_pkg_from_activity_line(line) {
                    if !is_ignored_overlay_pkg(&pkg) {
                        return Some(pkg);
                    }
                }
            }
        }
    }
    None
}

fn extract_pkg_from_activity_line(line: &str) -> Option<String> {
    for token in line.split_whitespace() {
        let cleaned = token.trim_matches(|c| c == '{' || c == '}' || c == ',' || c == ')');
        if let Some((left, right)) = cleaned.split_once('/') {
            if !right.is_empty() && is_valid_package_name(left) {
                return Some(left.to_string());
            }
        }
    }
    None
}

fn is_root_only_script(path: &str) -> bool {
    let Ok(meta) = fs::symlink_metadata(path) else {
        return false;
    };
    if !meta.file_type().is_file() {
        return false;
    }
    meta.uid() == 0 && (meta.mode() & 0o022) == 0
}

pub static WRITE_LOCK: Mutex<()> = Mutex::new(());

#[derive(Clone, Debug, PartialEq)]
pub enum CustomModeOp {
    Write {
        path: String,
        value: String,
    },
    WriteVerify {
        path: String,
        value: String,
    },
    Freq {
        cluster: usize,
        dir: String,
        min: Option<String>,
        max: Option<String>,
    },
    Verify {
        path: String,
        expected: String,
    },
}

fn is_allowed_custom_sys_path(path: &str) -> bool {
    if path.is_empty() || path.contains("..") || path.contains('\0') {
        return false;
    }
    path.starts_with("/sys/") || path.starts_with("/dev/cpuset/") || path.starts_with("/proc/")
}

const ROOT_POWERCFG_PATH: &str = "/data/adb/scene_daemon/bin/powercfg.sh";
const ROOT_POWERCFG_BASE_PATH: &str = "/data/adb/scene_daemon/bin/powercfg-base.sh";
const OUTSIDE_POWERCFG_BASE_PATH: &str = "/data/powercfg-base.sh";
const BOOT_CPU_MARK_PATH: &str = "/data/adb/scene_daemon/run/boot_cpu_applied";

pub fn load_custom_modes() -> HashMap<String, Vec<CustomModeOp>> {
    let mut map: HashMap<String, Vec<CustomModeOp>> = HashMap::new();
    let Ok(text) = fs::read_to_string(CUSTOM_MODES_PATH) else {
        return map;
    };
    let mut current_mode: Option<String> = None;
    for raw in text.lines() {
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if line.starts_with('[') && line.ends_with(']') {
            let mode = line[1..line.len() - 1].trim();
            if (is_valid_mode(mode) && mode != "igoned") || mode == "boot" {
                current_mode = Some(mode.to_string());
                map.entry(mode.to_string()).or_default();
            } else {
                current_mode = None;
            }
            continue;
        }
        let Some(ref mode) = current_mode else {
            continue;
        };
        let parts: Vec<&str> = raw.split('\t').collect();
        let op = match parts.as_slice() {
            ["w", path, val] if is_allowed_custom_sys_path(path) => Some(CustomModeOp::Write {
                path: (*path).to_string(),
                value: (*val).to_string(),
            }),
            ["wv", path, val] if is_allowed_custom_sys_path(path) => {
                Some(CustomModeOp::WriteVerify {
                    path: (*path).to_string(),
                    value: (*val).to_string(),
                })
            }
            ["freq", cluster, dir, min, max] if is_allowed_custom_sys_path(dir) => {
                cluster.parse::<usize>().ok().map(|c| CustomModeOp::Freq {
                    cluster: c,
                    dir: (*dir).to_string(),
                    min: (!min.is_empty()).then(|| (*min).to_string()),
                    max: (!max.is_empty()).then(|| (*max).to_string()),
                })
            }
            ["verify", path, expected] if is_allowed_custom_sys_path(path) => {
                Some(CustomModeOp::Verify {
                    path: (*path).to_string(),
                    expected: (*expected).to_string(),
                })
            }
            _ => None,
        };
        if let Some(op) = op {
            if let Some(list) = map.get_mut(mode) {
                list.push(op);
            }
        }
    }
    map
}

pub fn available(path: &str) -> bool {
    is_root_only_script(path)
}

pub fn is_ready(config: &DaemonConfig, custom_modes: &HashMap<String, Vec<CustomModeOp>>) -> bool {
    if config.sched_custom_enabled {
        custom_modes.keys().any(|mode| mode != "boot")
    } else {
        available(&config.sched_powercfg_path)
    }
}

/// 自定义模式下目标模式必须在 custom_modes.conf 里定义；否则 apply_mode 必然返回 false，
/// 调度器会每 RETRY_DELAY(2s) 重试一次，无限循环。
fn mode_configured(
    config: &DaemonConfig,
    custom_modes: &HashMap<String, Vec<CustomModeOp>>,
    mode: &str,
) -> bool {
    mode == "igoned" || !config.sched_custom_enabled || custom_modes.contains_key(mode)
}

fn read_trimmed(path: &str) -> Option<String> {
    fs::read_to_string(path).ok().map(|s| s.trim().to_string())
}

fn write_node(path: &str, value: &str) -> bool {
    OpenOptions::new()
        .write(true)
        .open(path)
        .and_then(|mut f| f.write_all(value.as_bytes()))
        .is_ok()
}

fn write_and_verify(path: &str, value: &str, readback: &str) -> bool {
    write_node(path, value) && read_trimmed(readback).as_deref() == Some(value)
}

fn write_cluster_freq(cluster: usize, node: &str, vendor_node: &str, val: &str) -> bool {
    if write_and_verify(node, val, node) {
        return true;
    }
    if std::path::Path::new(vendor_node).is_file() {
        // PPM 节点只接受 "<cluster> <freq>"，读回验证的是 cpufreq 节点，
        // 因此比对的是 val 本身；拿整个 ppm_val 去比读回值永远不会相等。
        let ppm_val = format!("{cluster} {val}");
        return write_node(vendor_node, &ppm_val) && read_trimmed(node).as_deref() == Some(val);
    }
    false
}

fn apply_custom_mode(ops: &[CustomModeOp], app: &str) -> bool {
    const PPM_MIN: &str = "/proc/ppm/policy/hard_userlimit_min_cpu_freq";
    const PPM_MAX: &str = "/proc/ppm/policy/hard_userlimit_max_cpu_freq";

    let mut verified = true;
    for op in ops {
        match op {
            CustomModeOp::Write { path, value } => {
                if !write_node(path, value) {
                    verified = false;
                }
            }
            CustomModeOp::WriteVerify { path, value } => {
                if !write_and_verify(path, value, path) {
                    verified = false;
                }
            }
            CustomModeOp::Freq {
                cluster,
                dir,
                min,
                max,
            } => {
                let min_node = format!("{dir}/scaling_min_freq");
                let max_node = format!("{dir}/scaling_max_freq");
                match (min.as_deref(), max.as_deref()) {
                    (Some(min_val), Some(max_val)) => {
                        let cur_min = read_trimmed(&min_node)
                            .and_then(|s| s.parse::<i64>().ok())
                            .unwrap_or(0);
                        let target_max = max_val.parse::<i64>().unwrap_or(0);
                        let pairs = if cur_min > target_max {
                            [(&min_node, PPM_MIN, min_val), (&max_node, PPM_MAX, max_val)]
                        } else {
                            [(&max_node, PPM_MAX, max_val), (&min_node, PPM_MIN, min_val)]
                        };
                        if !pairs.iter().all(|(node, vendor, val)| {
                            write_cluster_freq(*cluster, node, vendor, val)
                        }) {
                            verified = false;
                        }
                    }
                    (Some(min_val), None) => {
                        if !write_cluster_freq(*cluster, &min_node, PPM_MIN, min_val) {
                            verified = false;
                        }
                    }
                    (None, Some(max_val)) => {
                        if !write_cluster_freq(*cluster, &max_node, PPM_MAX, max_val) {
                            verified = false;
                        }
                    }
                    (None, None) => {}
                }
            }
            CustomModeOp::Verify { path, expected } => {
                if read_trimmed(path).as_deref() != Some(expected.as_str()) {
                    verified = false;
                }
            }
        }
    }
    if verified {
        sync_app_property(app);
    }
    verified
}

fn sync_app_property(app: &str) {
    let app = if app == PKG_NAME { "" } else { app };
    let _ = sys::run_command_quiet("/system/bin/setprop", &["vtools.powercfg_app", app]);
}

fn apply_mode(
    config: &DaemonConfig,
    custom_modes: &HashMap<String, Vec<CustomModeOp>>,
    mode: &str,
    app: &str,
    init_powercfg: bool,
) -> bool {
    if mode == "igoned" {
        sync_app_property(app);
        return true;
    }
    if config.sched_custom_enabled {
        let Some(ops) = custom_modes.get(mode) else {
            return false;
        };
        if !apply_custom_mode(ops, app) {
            return false;
        }
        let _ = sys::run_command_quiet("/system/bin/setprop", &["vtools.powercfg", mode]);
        return true;
    }
    apply_powercfg_mode(&config.sched_powercfg_path, mode, app, init_powercfg)
}

fn apply_powercfg_mode(path: &str, mode: &str, app: &str, init_powercfg: bool) -> bool {
    if !available(path) {
        return false;
    }
    if mode != "igoned" {
        if init_powercfg && path == ROOT_POWERCFG_PATH {
            if std::path::Path::new(ROOT_POWERCFG_BASE_PATH).exists() {
                if !is_root_only_script(ROOT_POWERCFG_BASE_PATH) {
                    return false;
                }
            } else if std::path::Path::new(OUTSIDE_POWERCFG_BASE_PATH).exists()
                && !is_root_only_script(OUTSIDE_POWERCFG_BASE_PATH)
            {
                return false;
            }
            if !sys::run_bounded_script(path, "init", Duration::from_secs(5)) {
                return false;
            }
        }
        if !sys::run_bounded_script(path, mode, Duration::from_secs(5)) {
            return false;
        }
        let _ = sys::run_command_quiet("/system/bin/setprop", &["vtools.powercfg", mode]);
    }
    sync_app_property(app);
    true
}

pub fn handle_top_app_hint(state: &Arc<Mutex<SharedState>>, pkg: &str) -> bool {
    if !is_valid_package_name(pkg) || is_ignored_overlay_pkg(pkg) {
        return false;
    }
    let Ok(mut st) = state.lock() else {
        return false;
    };
    if st.staged
        || !st.is_cap_committed(crate::ipc::CAP_SCHED)
        || !st.config.sched_enabled
        || !st.scheduler_ready
    {
        return false;
    }
    if st.top_app != pkg {
        st.cancel_manual_mode();
        st.top_app = pkg.to_owned();
    }
    st.last_top_hint = Some(Instant::now());
    drop(st);
    sys::wake(&sys::SCHEDULER_THREAD);
    true
}

pub fn handle_manual_mode(
    state: &Arc<Mutex<SharedState>>,
    mode: &str,
    app: &str,
    seq: u64,
) -> Result<u64, &'static str> {
    if !is_valid_mode(mode) || (!app.is_empty() && !is_valid_package_name(app)) {
        return Err("invalid");
    }
    let Ok(mut st) = state.lock() else {
        return Err("lock");
    };
    if st.staged || !st.is_cap_committed(crate::ipc::CAP_SCHED) {
        return Err("unavailable");
    }
    if seq != 0 && seq <= st.manual_seq {
        return Err("stale");
    }
    // An app-specific request from the UI may complete after the user moved on.
    if st.config.sched_enabled && !app.is_empty() && !st.top_app.is_empty() && st.top_app != app {
        return Err("stale");
    }
    if !is_ready(&st.config, &st.custom_modes) {
        return Err("unsupported");
    }
    if st.config.sched_custom_enabled && mode != "igoned" && !st.custom_modes.contains_key(mode) {
        // 接受一个不存在的模式只会让调度器每 2s 重试到天荒地老；直接按不支持拒绝。
        return Err("unsupported");
    }
    let assigned_seq = if seq != 0 {
        seq
    } else {
        st.manual_seq.checked_add(1).ok_or("exhausted")?
    };
    st.manual_mode = Some((mode.to_owned(), app.to_owned()));
    st.manual_seq = assigned_seq;
    st.applied_manual_seq = 0;
    st.manual_attempts = 0;
    drop(st);
    sys::wake(&sys::SCHEDULER_THREAD);
    Ok(assigned_seq)
}

#[derive(Clone, PartialEq, Eq)]
struct Target {
    app: String,
    mode: String,
    generation: u64,
}

pub fn start_scheduler_thread(state: Arc<Mutex<SharedState>>) -> thread::JoinHandle<()> {
    thread::spawn(move || {
        let _ = sys::SCHEDULER_THREAD.set(thread::current());
        let mut last_screen_on = false;
        let mut screen_off_at = Instant::now();
        let mut poll_at = Instant::now();
        let mut unchanged = 0;
        let mut available_at = Instant::now();
        let mut known_generation = 0;
        let mut applied: Option<Target> = None;
        let mut pending: Option<Target> = None;
        let mut apply_at = Instant::now();
        let mut init_generation: u64 = 0;
        let mut boot_cpu_attempted_id: Option<String> = None;

        while !sys::stop_requested() {
            let now = Instant::now();
            let Ok(mut st) = state.lock() else { break };
            if !st.staged {
                let boot_generation = st.sched_generation;
                if let Some(boot_ops) = st
                    .custom_modes
                    .get("boot")
                    .filter(|ops| !ops.is_empty())
                    .cloned()
                {
                    if let Some(boot_id) = read_trimmed("/proc/sys/kernel/random/boot_id") {
                        if boot_cpu_attempted_id.as_deref() != Some(boot_id.as_str())
                            && read_trimmed(BOOT_CPU_MARK_PATH).as_deref() != Some(boot_id.as_str())
                        {
                            drop(st);
                            if let Ok(_write) = WRITE_LOCK.lock() {
                                if !state.lock().is_ok_and(|s| {
                                    !s.staged
                                        && s.sched_generation == boot_generation
                                        && s.custom_modes
                                            .get("boot")
                                            .is_some_and(|ops| !ops.is_empty())
                                }) {
                                    continue;
                                }
                                boot_cpu_attempted_id = Some(boot_id.clone());
                                if apply_custom_mode(&boot_ops, "") {
                                    let _ = fs::write(BOOT_CPU_MARK_PATH, format!("{boot_id}\n"));
                                } else {
                                    sys::log_line(
                                        "scheduler: boot cpu config apply failed or partial",
                                    );
                                }
                            }
                            let Ok(latest) = state.lock() else { break };
                            st = latest;
                        }
                    }
                }
            }
            if st.staged || !st.is_cap_committed(crate::ipc::CAP_SCHED) {
                let ready = is_ready(&st.config, &st.custom_modes);
                drop(st);
                if let Ok(mut st) = state.lock() {
                    st.scheduler_ready = ready;
                    st.probed_caps |= crate::ipc::CAP_SCHED;
                }
                sys::wait_for_work(Duration::from_secs(15), &sys::SCHEDULER_THREAD);
                continue;
            }
            let generation = st.sched_generation;
            let config = st.config.clone();
            let reload_triggered = generation != known_generation;
            if reload_triggered || now >= available_at {
                // 全量规则只在真需要重算时拷一次：这条循环 1.5s 一轮，
                // 每轮深拷贝整张 custom_modes 纯属给分配器加压。
                let custom_modes = st.custom_modes.clone();
                let ready = is_ready(&st.config, &custom_modes);
                st.scheduler_ready = ready;
                available_at = now + Duration::from_secs(15);
                known_generation = generation;
                if reload_triggered && st.screen_on && st.top_app.is_empty() {
                    poll_at = now;
                }
            }
            if !st.scheduler_ready {
                drop(st);
                applied = None;
                pending = None;
                last_screen_on = false;
                sys::wait_for_work(Duration::from_secs(15), &sys::SCHEDULER_THREAD);
                continue;
            }

            // 手动请求在排队/重试期间配置被改成不再包含该模式：给出确定的失败结论，别无限重试。
            let manual_unavailable = st
                .manual_mode
                .as_ref()
                .is_some_and(|(mode, _)| !mode_configured(&config, &st.custom_modes, mode));
            if manual_unavailable {
                st.cancel_manual_mode();
            }

            let screen = st.screen_on;
            let woke = screen && !last_screen_on;
            if !screen && last_screen_on {
                screen_off_at = now;
            }
            last_screen_on = screen;
            let a11y_alive = st.a11y_real.unwrap_or(st.config.a11y_enabled);
            let hint_until = st.last_top_hint.map(|hint| hint + HINT_LEASE);
            let hint_valid = a11y_alive && hint_until.is_some_and(|end| end > now);
            let mut next_wake = available_at;
            if config.sched_enabled && screen && !hint_valid {
                if now >= poll_at || woke {
                    let hint_before_poll = st.last_top_hint;
                    drop(st);
                    let detected = detect_top_package();
                    let Ok(latest) = state.lock() else { break };
                    st = latest;
                    if st.sched_generation != generation || !st.screen_on {
                        continue;
                    }
                    if st.last_top_hint == hint_before_poll {
                        if let Some(app) = detected {
                            if st.top_app != app {
                                st.top_app = app;
                                st.cancel_manual_mode();
                                unchanged = 0;
                            } else {
                                unchanged += 1;
                            }
                        }
                    }
                    let interval = if unchanged >= 4 {
                        IDLE_FOREGROUND_POLL
                    } else {
                        FOREGROUND_POLL
                    };
                    poll_at = Instant::now() + interval;
                }
                next_wake = next_wake.min(poll_at);
            } else if config.sched_enabled && screen {
                if let Some(until) = hint_until {
                    next_wake = next_wake.min(until);
                }
            }

            let (target, target_is_manual) = if let Some((mode, app)) = &st.manual_mode {
                if screen || !config.sched_enabled {
                    (
                        Some(Target {
                            app: app.clone(),
                            mode: mode.clone(),
                            generation,
                        }),
                        true,
                    )
                } else if now >= screen_off_at + SCREEN_OFF_DELAY
                    && config.sched_sleep_mode != "igoned"
                    && mode_configured(&config, &st.custom_modes, &config.sched_sleep_mode)
                {
                    (
                        Some(Target {
                            app: PKG_NAME.to_owned(),
                            mode: config.sched_sleep_mode.clone(),
                            generation,
                        }),
                        false,
                    )
                } else {
                    if now < screen_off_at + SCREEN_OFF_DELAY {
                        next_wake = next_wake.min(screen_off_at + SCREEN_OFF_DELAY);
                    }
                    (None, false)
                }
            } else if !config.sched_enabled {
                (None, false)
            } else if screen {
                if !st.top_app.is_empty() {
                    let app = st.top_app.clone();
                    let mode = st
                        .app_modes
                        .get(&app)
                        .cloned()
                        .unwrap_or_else(|| config.sched_default_mode.clone());
                    if mode_configured(&config, &st.custom_modes, &mode) {
                        (
                            Some(Target {
                                app,
                                mode,
                                generation,
                            }),
                            false,
                        )
                    } else {
                        (None, false)
                    }
                } else {
                    (None, false)
                }
            } else if now >= screen_off_at + SCREEN_OFF_DELAY
                && config.sched_sleep_mode != "igoned"
                && mode_configured(&config, &st.custom_modes, &config.sched_sleep_mode)
            {
                (
                    Some(Target {
                        app: PKG_NAME.to_owned(),
                        mode: config.sched_sleep_mode.clone(),
                        generation,
                    }),
                    false,
                )
            } else {
                if now < screen_off_at + SCREEN_OFF_DELAY {
                    next_wake = next_wake.min(screen_off_at + SCREEN_OFF_DELAY);
                }
                (None, false)
            };
            let manual = st.manual_mode.is_some();
            let manual_seq = st.manual_seq;
            drop(st);

            if target != pending {
                pending = target;
                let delay = screen
                    && !woke
                    && !manual
                    && config.sched_switch_delay
                    && applied
                        .as_ref()
                        .zip(pending.as_ref())
                        .is_some_and(|(old, new)| old.mode != new.mode);
                apply_at = if delay {
                    now + Duration::from_secs(5)
                } else {
                    now
                };
            }
            if let Some(target) = &pending {
                if applied.as_ref() == Some(target) {
                    if target_is_manual && manual_seq != 0 {
                        if let Ok(mut st) = state.lock() {
                            if st.manual_mode.is_some()
                                && st.manual_seq == manual_seq
                                && st.applied_manual_seq < manual_seq
                            {
                                st.applied_manual_seq = manual_seq;
                                st.manual_apply_ok = true;
                            }
                        }
                    }
                } else if Instant::now() >= apply_at {
                    let Ok(_write) = WRITE_LOCK.lock() else { break };
                    if !state.lock().is_ok_and(|st| {
                        !st.staged
                            && st.sched_generation == generation
                            && st.is_cap_committed(crate::ipc::CAP_SCHED)
                            && st.manual_seq == manual_seq
                            && st.manual_mode.is_some() == manual
                    }) {
                        continue;
                    }
                    let same_mode = applied.as_ref().is_some_and(|old| {
                        old.generation == target.generation && old.mode == target.mode
                    });
                    let success = if same_mode {
                        sync_app_property(&target.app);
                        true
                    } else {
                        // 只有真要执行时才拷规则表；上面那条热扫描路径不再每轮深拷贝。
                        let rules = state
                            .lock()
                            .map(|st| st.custom_modes.clone())
                            .unwrap_or_default();
                        let need_init =
                            !config.sched_custom_enabled && init_generation != generation;
                        let ok = apply_mode(&config, &rules, &target.mode, &target.app, need_init);
                        if ok && need_init {
                            init_generation = generation;
                        }
                        ok
                    };
                    if success {
                        if let Ok(mut st) = state.lock() {
                            if target.mode != "igoned" {
                                st.current_mode = target.mode.clone();
                            }
                            if target_is_manual
                                && st.manual_mode.is_some()
                                && st.manual_seq == manual_seq
                            {
                                st.applied_manual_seq = manual_seq;
                                st.manual_apply_ok = true;
                            }
                        }
                        applied = Some(target.clone());
                    } else {
                        // 不能留着上一次成功应用的记录：部分节点没写成功时，
                        // 它会让「切回旧模式」被判定成「已经处于该模式」而跳过恢复。
                        applied = None;
                        // 一次失败不是最终结论：daemon 会按 RETRY_DELAY 继续重试，
                        // 所以这里只记次数，不推进 applied_manual_seq。App 看到
                        // manual_tries>0 就报「仍在重试」，只有请求被取消或被新请求
                        // 替代时才由 cancel_manual_mode 给出最终失败。
                        if target_is_manual {
                            if let Ok(mut st) = state.lock() {
                                if st.manual_mode.is_some() && st.manual_seq == manual_seq {
                                    st.manual_attempts = st.manual_attempts.saturating_add(1);
                                }
                            }
                        }
                        apply_at = Instant::now() + RETRY_DELAY;
                        next_wake = next_wake.min(apply_at);
                    }
                } else {
                    next_wake = next_wake.min(apply_at);
                }
            }

            sys::wait_for_work(
                next_wake.saturating_duration_since(Instant::now()),
                &sys::SCHEDULER_THREAD,
            );
        }
    })
}
