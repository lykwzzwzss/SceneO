use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use crate::charge;
use crate::config::{read_lifecycle_caps, DaemonConfig, BUILD_ID, PKG_NAME};
use crate::kprop;
use crate::sampler;
use crate::scheduler;
use crate::sys::{
    self, accept, bind, close, connect, get_app_uid, get_peer_uid, listen, make_abstract_addr,
    read_line_fd, request_stop, set_cloexec, set_socket_timeout, socket, stop_requested,
    write_all_fd, AF_UNIX, SOCK_CLOEXEC, SOCK_STREAM,
};

pub const SOCKET_NAME: &str = "scene_o_daemon";
pub const CAP_CHARGE: u8 = 1;
pub const CAP_CURVE: u8 = 2;
pub const CAP_SCHED: u8 = 4;

pub fn parse_caps_mask(spec: &str) -> u8 {
    let mut mask = 0;
    for token in spec.split(',') {
        match token.trim() {
            "charge" => mask |= CAP_CHARGE,
            "curve" => mask |= CAP_CURVE,
            "sched" => mask |= CAP_SCHED,
            _ => {}
        }
    }
    mask
}

pub struct SharedState {
    pub config: DaemonConfig,
    pub app_modes: HashMap<String, String>,
    pub custom_modes: HashMap<String, Vec<scheduler::CustomModeOp>>,
    pub config_generation: u64,
    /// 只在调度相关配置变化时推进。充电/保活设置变更不再触发当前模式重跑。
    pub sched_generation: u64,
    pub power_generation: u64,
    pub worker_pid: i32,
    pub app_pid: i32,
    pub screen_on: bool,
    pub a11y_real: Option<bool>,
    pub battery: Option<crate::charge::BatteryReading>,
    /// 最近一次电池快照的采样时刻，BATT 用它决定是复用还是重读 sysfs
    pub battery_at: Option<Instant>,
    pub staged: bool,
    pub committed_caps: u8,
    pub probed_caps: u8,
    pub revive_count: u64,
    pub charge_paused: bool,
    pub charge_ready: bool,
    pub charge_recovery_needed: bool,
    pub curve_ready: bool,
    pub scheduler_ready: bool,
    pub manual_mode: Option<(String, String)>,
    pub manual_seq: u64,
    pub applied_manual_seq: u64,
    pub manual_apply_ok: bool,
    /// 本次手动请求已尝试但未成功的次数。大于 0 且未推进 applied_manual_seq，
    /// 表示 daemon 仍在按 RETRY_DELAY 重试，App 应报「仍在重试」而不是最终失败。
    pub manual_attempts: u64,
    pub current_mode: String,
    pub top_app: String,
    pub last_top_hint: Option<Instant>,
    pub last_power_hint: Option<Instant>,
}

impl SharedState {
    pub fn new(config: DaemonConfig, worker_pid: i32, staged: bool) -> Self {
        let app_modes = scheduler::load_app_modes();
        let custom_modes = scheduler::load_custom_modes();
        // 已提交的能力说明此前探测过并提交过，直接视为"已探测"。
        // 否则以 committed 而非 staged 启动时（例如手动拉起），诊断输出会出现
        // active_caps=7 但 probed_caps=0 这种自相矛盾的值。
        // staged 启动仍必须从 0 开始，App 正是靠 probed_caps=7 判断探测完成再提交。
        let committed_caps = if staged { 0 } else { read_lifecycle_caps() };
        Self {
            config,
            app_modes,
            custom_modes,
            config_generation: 1,
            sched_generation: 1,
            power_generation: 0,
            worker_pid,
            app_pid: -1,
            screen_on: false,
            a11y_real: None,
            battery: None,
            battery_at: None,
            staged,
            committed_caps,
            probed_caps: committed_caps,
            revive_count: 0,
            charge_paused: false,
            charge_ready: false,
            charge_recovery_needed: false,
            curve_ready: false,
            scheduler_ready: false,
            manual_mode: None,
            manual_seq: 0,
            applied_manual_seq: 0,
            manual_apply_ok: true,
            manual_attempts: 0,
            current_mode: String::new(),
            top_app: String::new(),
            last_top_hint: None,
            last_power_hint: None,
        }
    }

    pub fn cancel_manual_mode(&mut self) {
        if self.manual_mode.take().is_some() && self.applied_manual_seq < self.manual_seq {
            self.applied_manual_seq = self.manual_seq;
            self.manual_apply_ok = false;
        }
    }

    pub fn is_cap_committed(&self, cap: u8) -> bool {
        (self.committed_caps & cap) != 0
    }
}

pub fn start_ipc_server(
    state: Arc<Mutex<SharedState>>,
    controller: Arc<Mutex<charge::Controller>>,
) -> Result<thread::JoinHandle<()>, &'static str> {
    let fd = unsafe { socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0) };
    if fd < 0 {
        return Err("socket() failed");
    }
    let (addr, addr_len) = make_abstract_addr(SOCKET_NAME);
    if unsafe { bind(fd, &addr, addr_len) } != 0 || unsafe { listen(fd, 8) } != 0 {
        unsafe { close(fd) };
        return Err("bind/listen failed");
    }
    set_socket_timeout(fd, 1);
    Ok(thread::spawn(move || {
        let mut last_accept_error_log: Option<Instant> = None;
        while !stop_requested() {
            let client = unsafe { accept(fd, std::ptr::null_mut(), std::ptr::null_mut()) };
            if client < 0 {
                let error = std::io::Error::last_os_error();
                if !matches!(
                    error.kind(),
                    std::io::ErrorKind::Interrupted | std::io::ErrorKind::WouldBlock
                ) {
                    // EMFILE/ENFILE 等持续性错误：不能空转烧 CPU，退避后重试（日志最多每分钟一条）。
                    if last_accept_error_log
                        .is_none_or(|at| at.elapsed() >= Duration::from_secs(60))
                    {
                        last_accept_error_log = Some(Instant::now());
                        sys::log_line(&format!("ipc: accept failed: {error}"));
                    }
                    thread::sleep(Duration::from_millis(100));
                }
                continue;
            }
            set_cloexec(client);
            // 帧的总截止时间由 read_line_fd 的 3s 控制；单次 read 1s 唤醒一次，
            // 避免不带换行的连接把唯一的 accept 循环占住超过截止时间。
            set_socket_timeout(client, 1);
            let uid = get_peer_uid(client);
            let root = uid == Some(0);
            let allowed = root || uid.is_some_and(|uid| Some(uid) == get_app_uid(PKG_NAME));
            if allowed {
                if let Some(cmd) = read_line_fd(client, 9 * 1024, Duration::from_secs(3)) {
                    let cmd = cmd.trim().to_string();
                    // 本循环是唯一的 IPC 分发线程：任何慢命令都会让其它客户端排队到超时。
                    // A11Y_SET 要 fork 2~3 个 settings 进程；COMMIT 要读配置、抢四把锁再写
                    // active_caps；CLEAR_/DRAIN_ 要动采样文件；CHARGE_PAUSE/RESUME 要写 sysfs
                    // 并可能调用 setprop（最长 5s）。这些都挪到独立线程。
                    let slow = cmd.starts_with("A11Y_SET ")
                        || cmd == "RELOAD"
                        || cmd == "COMMIT"
                        || cmd.starts_with("COMMIT ")
                        || cmd.starts_with("CLEAR_")
                        || cmd.starts_with("DRAIN_")
                        || cmd == "CHARGE_PAUSE"
                        || cmd == "CHARGE_RESUME";
                    if slow {
                        let state = Arc::clone(&state);
                        let controller = Arc::clone(&controller);
                        let fd = client;
                        thread::spawn(move || {
                            let reply = handle_command(&cmd, &state, &controller, root) + "\n";
                            let _ = write_all_fd(fd, reply.as_bytes());
                            unsafe { close(fd) };
                        });
                        continue;
                    }
                    let reply = handle_command(&cmd, &state, &controller, root) + "\n";
                    let _ = write_all_fd(client, reply.as_bytes());
                }
            }
            unsafe { close(client) };
        }
        unsafe { close(fd) };
    }))
}

fn handle_command(
    cmd: &str,
    state: &Arc<Mutex<SharedState>>,
    controller: &Arc<Mutex<charge::Controller>>,
    root: bool,
) -> String {
    match cmd {
        "PING" => "PONG".to_string(),
        "STATUS" => {
            if let Ok(st) = state.lock() {
                let battery = match &st.battery {
                    Some(b) => format!(
                        " batt_cap={} batt_ma={} batt_temp10={} batt_mv={} batt_chg={}",
                        b.capacity,
                        b.current_ma,
                        (b.temp_c * 10.0).round() as i64,
                        (b.voltage_v * 1000.0).round() as i64,
                        u8::from(b.is_charging)
                    ),
                    None => String::new(),
                };
                format!(
                    "OK proto=4 build_id={} caps=charge,curve,sched,kget pid={} app_pid={} screen={} staged={} active_caps={} probed_caps={} revives={} oom_adj={} a11y={} keepalive={} bp={} charge_paused={} charge_ready={} charge_recovery_needed={} curve_ready={} sched={} sched_ready={} mode={} top_app={} manual_seq={} applied_manual_seq={} manual_ok={} manual_tries={}{}",
                    BUILD_ID,
                    st.worker_pid,
                    st.app_pid,
                    if st.screen_on { "on" } else { "off" },
                    u8::from(st.staged),
                    st.committed_caps,
                    st.probed_caps,
                    st.revive_count,
                    st.config.oom_adj,
                    u8::from(st.a11y_real.unwrap_or(st.config.a11y_enabled)),
                    if st.config.keepalive_enabled { 1 } else { 0 },
                    if st.config.charge_bp_enabled { 1 } else { 0 },
                    u8::from(st.charge_paused),
                    u8::from(st.charge_ready),
                    u8::from(st.charge_recovery_needed),
                    u8::from(st.curve_ready),
                    u8::from(st.config.sched_enabled),
                    u8::from(st.scheduler_ready),
                    if st.current_mode.is_empty() { "none" } else { &st.current_mode },
                    if st.top_app.is_empty() { "none" } else { &st.top_app },
                    st.manual_seq,
                    st.applied_manual_seq,
                    u8::from(st.manual_apply_ok),
                    st.manual_attempts,
                    battery
                )
            } else {
                "ERR lock".to_string()
            }
        }
        // 通知栏展开时的快刷路径：一次只读的 sysfs 采样，不改变任何状态。
        "BATT" => {
            // 亮屏时通知每 2s 要一次读数，watchdog 也在采同一批 sysfs 节点。
            // 900ms 内直接复用它的快照，避免两边重复读。
            let cached = match state.lock() {
                Ok(st) => match st.battery_at {
                    Some(at) if at.elapsed() <= std::time::Duration::from_millis(900) => {
                        st.battery.clone()
                    }
                    _ => None,
                },
                Err(_) => None,
            };
            let reading = cached.or_else(|| {
                let unit = state.lock().map(|st| st.config.current_unit).unwrap_or(0);
                crate::charge::read_battery(unit)
            });
            match reading {
                Some(b) => format!(
                    "OK batt_cap={} batt_ma={} batt_temp10={} batt_mv={} batt_chg={}",
                    b.capacity,
                    b.current_ma,
                    (b.temp_c * 10.0).round() as i64,
                    (b.voltage_v * 1000.0).round() as i64,
                    u8::from(b.is_charging)
                ),
                None => "ERR enoent".to_string(),
            }
        }
        "DRAIN_CHARGE" => {
            if sampler::drain_charge_samples() {
                "OK".to_string()
            } else {
                "EMPTY".to_string()
            }
        }
        "DRAIN_POWER" => {
            if sampler::drain_power_samples() {
                "OK".to_string()
            } else {
                "EMPTY".to_string()
            }
        }
        "CLEAR_CHARGE" if root => {
            if sampler::clear_charge_samples() {
                "OK".to_string()
            } else {
                "ERR clear_failed".to_string()
            }
        }
        "CLEAR_POWER" if root => {
            if sampler::clear_power_samples() {
                "OK".to_string()
            } else {
                "ERR clear_failed".to_string()
            }
        }
        "POWER_CHANGED" => {
            if let Ok(mut st) = state.lock() {
                st.power_generation = st.power_generation.wrapping_add(1);
                st.last_power_hint = Some(Instant::now());
            }
            sys::wake(&sys::CHARGE_THREAD);
            sys::wake(&sys::SAMPLER_THREAD);
            "OK".to_string()
        }
        "COMMIT" if root => update_configuration(state, controller, Some(0)),
        _ if root && cmd.starts_with("COMMIT ") => update_configuration(
            state,
            controller,
            Some(parse_caps_mask(cmd.strip_prefix("COMMIT ").unwrap_or(""))),
        ),
        "CHARGE_PAUSE" | "CHARGE_RESUME" => {
            if !state
                .lock()
                .is_ok_and(|st| !st.staged && st.is_cap_committed(CAP_CHARGE))
            {
                return "ERR unavailable".to_string();
            }
            let Ok(mut hardware) = controller.lock() else {
                return "ERR lock".to_string();
            };
            if stop_requested() {
                return "ERR stopping".to_string();
            }
            if cmd == "CHARGE_RESUME" && hardware.has_pending_recovery() {
                if !hardware.manual_pause(false) {
                    if let Ok(mut st) = state.lock() {
                        st.charge_recovery_needed = true;
                        st.charge_paused = hardware.paused();
                    }
                    return "ERR recovery_needed".to_string();
                }
                if let Ok(mut st) = state.lock() {
                    st.charge_recovery_needed = false;
                    st.charge_paused = false;
                }
                sys::wake(&sys::CHARGE_THREAD);
                return "OK paused=0".to_string();
            }
            if hardware.recovery_is_blocked() {
                if let Ok(mut st) = state.lock() {
                    st.charge_recovery_needed = true;
                }
                return "ERR recovery_needed".to_string();
            }
            if !hardware.manual_pause(cmd == "CHARGE_PAUSE") {
                return "ERR unsupported".to_string();
            }
            let paused_now = hardware.paused();
            if let Ok(mut st) = state.lock() {
                st.charge_paused = paused_now;
                st.charge_recovery_needed = false;
            }
            sys::wake(&sys::CHARGE_THREAD);
            format!("OK paused={}", u8::from(paused_now))
        }
        "RELOAD" if root => update_configuration(state, controller, None),
        "STOP" if root => {
            sys::log_line("ipc: stop requested");
            request_stop();
            "OK".to_string()
        }
        _ => {
            if let Some(path) = cmd.strip_prefix("KGET ") {
                kprop::handle_kget(path)
            } else if let Some(paths) = cmd.strip_prefix("KGETM ") {
                kprop::handle_kget_multi(paths, false)
            } else if let Some(paths) = cmd.strip_prefix("KGETM2 ") {
                kprop::handle_kget_multi(paths, true)
            } else if let Some(pkg) = cmd.strip_prefix("SET_TOP_APP ") {
                if scheduler::handle_top_app_hint(state, pkg.trim()) {
                    "OK".to_string()
                } else {
                    "ERR unavailable".to_string()
                }
            } else if let Some(flag) = cmd.strip_prefix("A11Y_SET ") {
                // 只接受明确的 0/1：错误参数绝不能在"!= 1"时被当成关闭，把用户的障碍服务关掉
                match flag.trim() {
                    "0" | "1" => {
                        let enabled = flag.trim() == "1";
                        let ok = sys::set_our_accessibility_service(enabled);
                        sys::log_line(&format!("ipc: a11y set enabled={enabled} ok={ok}"));
                        if ok {
                            "OK".to_string()
                        } else {
                            "ERR unavailable".to_string()
                        }
                    }
                    _ => "ERR bad_arg".to_string(),
                }
            } else if matches!(cmd, "SCREEN_CHANGED on" | "SCREEN_CHANGED off") {
                sys::invalidate_screen_cache();
                sys::wake(&sys::WATCHDOG_THREAD);
                "OK".to_string()
            } else if let Some(rest) = cmd.strip_prefix("SET_MODE ") {
                let mut parts = rest.split_whitespace();
                let mode = parts.next().unwrap_or("");
                let raw_pkg = parts.next().unwrap_or("");
                let pkg = if raw_pkg == "-" { "" } else { raw_pkg };
                let seq = parts
                    .next()
                    .and_then(|s| s.parse::<u64>().ok())
                    .unwrap_or(0);
                match scheduler::handle_manual_mode(state, mode, pkg, seq) {
                    Ok(assigned_seq) => format!("OK seq={assigned_seq}"),
                    Err(reason) => format!("ERR {reason}"),
                }
            } else {
                "ERR unknown".to_string()
            }
        }
    }
}

fn update_configuration(
    state: &Arc<Mutex<SharedState>>,
    controller: &Arc<Mutex<charge::Controller>>,
    requested: Option<u8>,
) -> String {
    let config = DaemonConfig::load();
    let modes = scheduler::load_app_modes();
    let custom_modes = scheduler::load_custom_modes();
    let Ok(mut hw) = controller.lock() else {
        return "ERR lock".to_string();
    };
    let Ok(_sched_write) = scheduler::WRITE_LOCK.lock() else {
        return "ERR lock".to_string();
    };
    let Ok(_curve_write) = sampler::WRITE_LOCK.lock() else {
        return "ERR lock".to_string();
    };
    let Ok(mut st) = state.lock() else {
        return "ERR lock".to_string();
    };

    let charge_ready = !hw.recovery_is_blocked() && charge::can_manage(&config);
    let curve_ready = config.curve_enabled && charge::read_battery(config.current_unit).is_some();
    let sched_ready = scheduler::is_ready(&config, &custom_modes);
    let allowed = (u8::from(charge_ready) * CAP_CHARGE)
        | (u8::from(curve_ready) * CAP_CURVE)
        | (u8::from(sched_ready) * CAP_SCHED);
    let mask = requested.unwrap_or(st.committed_caps) & allowed;
    if requested.is_some_and(|requested| requested != mask) {
        return "ERR capability changed".to_string();
    }
    if st.is_cap_committed(CAP_CHARGE) && mask & CAP_CHARGE == 0 && !hw.restore_defaults() {
        return "ERR charging restoration failed".to_string();
    }
    if mask != st.committed_caps || requested.is_some() {
        if let Err(error) = crate::config::write_active_caps(mask) {
            sys::log_line(&format!("ipc: cannot persist authorization: {error}"));
            return "ERR authorization could not be saved".to_string();
        }
        st.committed_caps = mask;
    }
    if requested.is_some() {
        st.staged = false;
    }
    st.charge_paused = hw.paused();
    st.charge_ready = charge_ready;
    st.curve_ready = curve_ready;
    st.scheduler_ready = sched_ready;
    if st.config.charge_bp_enabled != config.charge_bp_enabled
        || st.config.charge_bp_level != config.charge_bp_level
    {
        hw.clear_manual_override();
    }
    if !config.sched_enabled {
        st.top_app.clear();
        st.last_top_hint = None;
    }
    if !st.is_cap_committed(CAP_SCHED) {
        st.cancel_manual_mode();
    }
    // App 每次 prefs 变动都会同步一次配置，其中大部分与调度无关。配置和模式表完全
    // 没变时不要推进 generation：调度器看到 generation 变化会把当前模式重新执行一遍，
    // 连 powercfg.sh 的 init 也会重跑。COMMIT 例外，提交本身必须唤醒各线程重新评估。
    let unchanged = requested.is_none()
        && st.config == config
        && st.app_modes == modes
        && st.custom_modes == custom_modes;
    // 调度域单独记代次：只有影响调度结果的字段变化才让它重跑脚本。
    // 改充电或保活设置时全局代次会变（充电线程要重新探测），但调度不该跟着重来。
    let sched_changed = st.config.sched_enabled != config.sched_enabled
        || st.config.sched_custom_enabled != config.sched_custom_enabled
        || st.config.sched_switch_delay != config.sched_switch_delay
        || st.config.sched_default_mode != config.sched_default_mode
        || st.config.sched_sleep_mode != config.sched_sleep_mode
        || st.config.sched_powercfg_path != config.sched_powercfg_path
        || st.app_modes != modes
        || st.custom_modes != custom_modes;
    st.config = config;
    st.app_modes = modes;
    st.custom_modes = custom_modes;
    if !unchanged {
        st.config_generation = st.config_generation.wrapping_add(1);
    }
    if sched_changed {
        st.sched_generation = st.sched_generation.wrapping_add(1);
    }
    drop(st);
    if unchanged {
        return "OK".to_string();
    }
    for worker in [
        &sys::CHARGE_THREAD,
        &sys::SAMPLER_THREAD,
        &sys::SCHEDULER_THREAD,
        &sys::WATCHDOG_THREAD,
    ] {
        sys::wake(worker);
    }
    "OK".to_string()
}

pub fn send_cli_command(cmd: &str) -> Result<String, String> {
    let fd = unsafe { socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0) };
    if fd < 0 {
        return Err("socket failed".to_string());
    }
    set_socket_timeout(fd, 2);
    let (addr, addr_len) = make_abstract_addr(SOCKET_NAME);
    if unsafe { connect(fd, &addr, addr_len) } != 0 {
        unsafe { close(fd) };
        return Err("daemon not running".to_string());
    }
    if get_peer_uid(fd) != Some(0) {
        unsafe { close(fd) };
        return Err("unexpected daemon UID".to_string());
    }
    let payload = format!("{cmd}\n");
    if !write_all_fd(fd, payload.as_bytes()) {
        unsafe { close(fd) };
        return Err("write failed".to_string());
    }
    // 服务端慢命令（例如 COMMIT/CHARGE_* 里的 setprop）最长可能阻塞 5s，CLI 必须等得比它久；
    // 单次 read 仍由 SO_RCVTIMEO=2s 唤醒以检查总截止时间。
    let reply = read_line_fd(fd, 2 * 1024 * 1024 + 64, Duration::from_secs(8));
    unsafe { close(fd) };
    reply.ok_or_else(|| "incomplete daemon reply".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn disabling_automatic_scheduling_allows_manual_mode_for_another_app() {
        let config = DaemonConfig {
            sched_custom_enabled: true,
            ..DaemonConfig::default()
        };
        let mut shared = SharedState::new(config, 0, true);
        shared.staged = false;
        shared.committed_caps = CAP_SCHED;
        shared.top_app = "com.example.old".to_owned();
        shared.custom_modes.insert("balance".to_owned(), Vec::new());
        let state = Arc::new(Mutex::new(shared));

        let seq = scheduler::handle_manual_mode(&state, "balance", "com.example.new", 0).unwrap();
        let mut shared = state.lock().unwrap();
        shared.cancel_manual_mode();
        assert_eq!(shared.applied_manual_seq, seq);
        assert!(!shared.manual_apply_ok);
    }

    #[test]
    fn commit_parses_only_explicit_capabilities() {
        assert_eq!(parse_caps_mask(""), 0);
        assert_eq!(parse_caps_mask("charge, sched"), CAP_CHARGE | CAP_SCHED);
        assert_eq!(parse_caps_mask("unknown"), 0);
    }

    #[test]
    fn manual_mode_rejects_undefined_custom_mode_and_seq_overflow() {
        let config = DaemonConfig {
            sched_custom_enabled: true,
            ..DaemonConfig::default()
        };
        let mut shared = SharedState::new(config, 0, false);
        shared.staged = false;
        shared.committed_caps = CAP_SCHED;
        shared.custom_modes.insert("balance".to_owned(), Vec::new());
        let state = Arc::new(Mutex::new(shared));

        assert_eq!(
            scheduler::handle_manual_mode(&state, "performance", "", 0).unwrap_err(),
            "unsupported"
        );
        assert_eq!(
            scheduler::handle_manual_mode(&state, "balance", "", u64::MAX).unwrap(),
            u64::MAX
        );
        assert_eq!(
            scheduler::handle_manual_mode(&state, "balance", "", 0).unwrap_err(),
            "exhausted"
        );
    }
}
