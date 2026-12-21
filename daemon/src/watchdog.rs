use std::collections::VecDeque;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use crate::config::{KEEP_ALIVE_SERVICE, PKG_NAME};
use crate::ipc::SharedState;
use crate::sys;

const SCREEN_POLL_SECS: u64 = 2;
const ALIVE_CHECK_INTERVAL_SECS: u64 = 15;
const REVIVE_WINDOW_SECS: u64 = 120;
const REVIVE_MAX_IN_WINDOW: usize = 5;
const CIRCUIT_BREAKER_PAUSE_SECS: u64 = 600;
const DEGRADED_DAEMON_ONLY_PAUSE_SECS: u64 = 1800;
const CONSECUTIVE_REVIVE_FAIL_LIMIT: u32 = 3;
const A11Y_POLL_SECS: u64 = 30;
/// 用户想要无障碍但被系统关掉时，最多每 10 分钟写回一次
const A11Y_KEEP_MIN_INTERVAL_SECS: u64 = 600;
/// 连续失败后拉长到 1 小时，避免和 ROM 反复打架
const A11Y_KEEP_BACKOFF_SECS: u64 = 3600;
const A11Y_KEEP_MAX_FAILS: u32 = 3;
const BATTERY_POLL_SCREEN_ON_SECS: u64 = 2;
const BATTERY_POLL_SCREEN_OFF_SECS: u64 = 30;

pub fn run_watchdog_loop(state: Arc<Mutex<SharedState>>, supervisor_pid: Option<i32>) -> bool {
    let _ = sys::WATCHDOG_THREAD.set(thread::current());
    let backlight_paths = sys::detect_backlight_paths();
    sys::log_line(&format!(
        "watchdog: started, backlight_nodes={}",
        backlight_paths.len()
    ));

    let mut was_screen_on = sys::is_screen_on(&backlight_paths);
    let mut last_check = Instant::now() - Duration::from_secs(ALIVE_CHECK_INTERVAL_SECS);
    let mut last_a11y_probe = Instant::now() - Duration::from_secs(A11Y_POLL_SECS);
    let mut last_a11y_restore = Instant::now() - Duration::from_secs(A11Y_KEEP_MIN_INTERVAL_SECS);
    let mut a11y_restore_fails: u32 = 0;
    let mut last_a11y_keep = false;
    let mut last_battery_probe = Instant::now() - Duration::from_secs(BATTERY_POLL_SCREEN_OFF_SECS);
    let mut revive_history: VecDeque<Instant> = VecDeque::new();
    let mut paused_until: Option<Instant> = None;
    let mut consecutive_revive_failures: u32 = 0;
    let mut protected_app = None;
    let mut supervisor_lost = false;

    while !sys::stop_requested() {
        if supervisor_pid.is_some_and(|pid| unsafe { sys::getppid() } != pid) {
            sys::log_line("watchdog: supervisor disappeared, restarting the process pair");
            supervisor_lost = true;
            break;
        }
        let screen_on = sys::is_screen_on(&backlight_paths);
        // 用户是否真的想要无障碍（动态调度/跳过广告在开）：这是配置里的意愿，与系统
        // 当前真实状态无关，每轮直接读内存即可，不需要 fork 任何进程。
        let a11y_keep = state.lock().map(|st| st.config.a11y_keep).unwrap_or(false);
        if a11y_keep != last_a11y_keep {
            if a11y_keep {
                // 用户刚打开依赖无障碍的功能：立刻给一次恢复机会，别等满节流窗口
                last_a11y_restore =
                    Instant::now() - Duration::from_secs(A11Y_KEEP_MIN_INTERVAL_SECS);
                a11y_restore_fails = 0;
            }
            last_a11y_keep = a11y_keep;
        }
        // a11y_keep 为假时永远不会写回，每 30 秒 fork 两个 settings 进程纯属浪费：
        // 读真实状态的探测只在用户确实想要无障碍时才做。
        // Read the real accessibility state from system settings instead of trusting the
        // value the app last wrote: the app may be dead, force-stopped, or the user may
        // have turned the service off. This is a read-only probe, never a settings write.
        if a11y_keep
            && (screen_on != was_screen_on
                || last_a11y_probe.elapsed() >= Duration::from_secs(A11Y_POLL_SECS))
        {
            last_a11y_probe = Instant::now();
            if let Some(real) = sys::probe_accessibility_enabled() {
                if let Ok(mut st) = state.lock() {
                    st.a11y_real = Some(real);
                }
                // 用户确实想要无障碍而现在被系统关掉了：有节制地写回。
                // 每次都只追加自己的服务项，不动别人的无障碍。
                let interval = if a11y_restore_fails >= A11Y_KEEP_MAX_FAILS {
                    Duration::from_secs(A11Y_KEEP_BACKOFF_SECS)
                } else {
                    Duration::from_secs(A11Y_KEEP_MIN_INTERVAL_SECS)
                };
                if !real && last_a11y_restore.elapsed() >= interval {
                    last_a11y_restore = Instant::now();
                    if sys::restore_our_accessibility_service() {
                        a11y_restore_fails = 0;
                        sys::log_line("watchdog: accessibility service restored (user opts in)");
                    } else {
                        a11y_restore_fails += 1;
                        sys::log_line(&format!(
                            "watchdog: accessibility restore failed (attempt {a11y_restore_fails})"
                        ));
                    }
                }
            }
        }
        // Single-source battery snapshot for the notification: the app only renders it.
        // Screen-on samples keep the notification fresh; screen-off backs off to save power.
        let battery_interval = if screen_on {
            BATTERY_POLL_SCREEN_ON_SECS
        } else {
            BATTERY_POLL_SCREEN_OFF_SECS
        };
        if last_battery_probe.elapsed() >= Duration::from_secs(battery_interval) {
            last_battery_probe = Instant::now();
            let unit = state.lock().map(|st| st.config.current_unit).unwrap_or(0);
            if let Some(reading) = crate::charge::read_battery(unit) {
                if let Ok(mut st) = state.lock() {
                    st.battery = Some(reading);
                    st.battery_at = Some(std::time::Instant::now());
                }
            }
        }
        let (staged, keepalive) = if let Ok(mut st) = state.lock() {
            if st.screen_on != screen_on {
                st.screen_on = screen_on;
                sys::wake(&sys::SAMPLER_THREAD);
                sys::wake(&sys::SCHEDULER_THREAD);
            }
            (st.staged, st.config.keepalive_enabled)
        } else {
            (true, false)
        };
        if !keepalive {
            restore_app_priority(&mut protected_app);
        }

        // Screen off or staged verification mode: do not revive app.
        if !screen_on || staged {
            was_screen_on = screen_on;
            sys::wait_for_work(Duration::from_secs(SCREEN_POLL_SECS), &sys::WATCHDOG_THREAD);
            continue;
        }

        let woke_up = !was_screen_on;
        was_screen_on = true;

        let due = woke_up || last_check.elapsed() >= Duration::from_secs(ALIVE_CHECK_INTERVAL_SECS);
        if due {
            last_check = Instant::now();
            check_once(
                &state,
                &backlight_paths,
                &mut revive_history,
                &mut paused_until,
                &mut consecutive_revive_failures,
                &mut protected_app,
                woke_up,
            );
        }

        sys::wait_for_work(Duration::from_secs(SCREEN_POLL_SECS), &sys::WATCHDOG_THREAD);
    }

    restore_app_priority(&mut protected_app);
    sys::log_line("watchdog: exiting");
    supervisor_lost
}

fn adjust_app_priority(pid: i32, score: i32, saved: &mut Option<(i32, i32, i32)>) {
    let Some(current) = sys::read_oom_score_adj(pid) else {
        return;
    };
    if current == score || !sys::set_oom_score_adj(pid, score) {
        return;
    }
    // 同一 pid 再次调分（配置的 oom_adj 变了）时保留最初保存的原值，
    // 不能把上一轮 daemon 自己写入的值当成“原值”覆盖掉，否则关闭保活后恢复不回去。
    let original = match *saved {
        Some((saved_pid, original, applied)) if saved_pid == pid && current == applied => original,
        _ => current,
    };
    *saved = Some((pid, original, score));
}

fn restore_app_priority(saved: &mut Option<(i32, i32, i32)>) {
    if let Some((pid, original, applied)) = saved.take() {
        if sys::find_process_pid(PKG_NAME) == Some(pid)
            && sys::read_oom_score_adj(pid) == Some(applied)
            && !sys::set_oom_score_adj(pid, original)
        {
            sys::log_line("watchdog: couldn't restore app process priority");
        }
    }
}

fn check_once(
    state: &Arc<Mutex<SharedState>>,
    backlight_paths: &[std::path::PathBuf],
    revive_history: &mut VecDeque<Instant>,
    paused_until: &mut Option<Instant>,
    consecutive_revive_failures: &mut u32,
    protected_app: &mut Option<(i32, i32, i32)>,
    woke_up: bool,
) {
    let cfg = match state.lock() {
        Ok(st) => st.config.clone(),
        Err(_) => return,
    };

    // 上一轮找到的进程还在时直接复用，不必每轮把 /proc 全表扫一遍。
    // 进程被杀后 pid_is_package 会失败，再退回去扫表。
    let cached_pid = match state.lock() {
        Ok(st) => st.app_pid,
        Err(_) => -1,
    };
    let found = if sys::pid_is_package(cached_pid, PKG_NAME) {
        Some(cached_pid)
    } else {
        sys::find_process_pid(PKG_NAME)
    };
    if let Some(pid) = found {
        *consecutive_revive_failures = 0;
        if pid != cached_pid {
            if let Ok(mut st) = state.lock() {
                st.app_pid = pid;
            }
        }
        if cfg.keepalive_enabled {
            adjust_app_priority(pid, cfg.oom_adj, protected_app);
        }
        return;
    }

    if let Ok(mut st) = state.lock() {
        st.app_pid = -1;
    }

    if !cfg.keepalive_enabled {
        return;
    }

    // A cached screen reading must not revive the app after the display has turned off.
    sys::invalidate_screen_cache();
    if !sys::is_screen_on(backlight_paths) {
        return;
    }

    let now = Instant::now();
    if let Some(until) = *paused_until {
        if now < until {
            return;
        }
        *paused_until = None;
        revive_history.clear();
        sys::log_line("watchdog: circuit breaker reset");
    }

    while let Some(&front) = revive_history.front() {
        if now.duration_since(front) > Duration::from_secs(REVIVE_WINDOW_SECS) {
            revive_history.pop_front();
        } else {
            break;
        }
    }
    if revive_history.len() >= REVIVE_MAX_IN_WINDOW {
        *paused_until = Some(now + Duration::from_secs(CIRCUIT_BREAKER_PAUSE_SECS));
        sys::log_line("watchdog: circuit breaker tripped (too many revives)");
        return;
    }

    sys::log_line(&format!(
        "watchdog: app missing (woke_up={woke_up}), reviving..."
    ));
    revive_history.push_back(now);

    // 1. Start KeepAliveService silently in foreground (no Activity UI)
    let ok = sys::run_command_quiet(
        "/system/bin/am",
        &["start-foreground-service", "-n", KEEP_ALIVE_SERVICE],
    );
    if !ok {
        let _ = sys::run_command_quiet(
            "/system/bin/am",
            &["startservice", "-n", KEEP_ALIVE_SERVICE],
        );
    }

    // AccessibilityManager owns the binding of enabled services. Never change the user's
    // enabled service list to retry an app restart.
    // Apply oom_score_adj to the newly spawned app process.
    sleep_interruptible(2);
    if let Some(new_pid) = sys::find_process_pid(PKG_NAME) {
        *consecutive_revive_failures = 0;
        adjust_app_priority(new_pid, cfg.oom_adj, protected_app);
        if let Ok(mut st) = state.lock() {
            st.app_pid = new_pid;
            st.revive_count += 1;
        }
        sys::log_line(&format!("watchdog: revived app pid={new_pid}"));
    } else {
        *consecutive_revive_failures = consecutive_revive_failures.saturating_add(1);
        sys::log_line(&format!(
            "watchdog: revive attempted, app pid not visible yet (failures={consecutive_revive_failures})"
        ));
        if *consecutive_revive_failures >= CONSECUTIVE_REVIVE_FAIL_LIMIT {
            *paused_until = Some(now + Duration::from_secs(DEGRADED_DAEMON_ONLY_PAUSE_SECS));
            *consecutive_revive_failures = 0;
            sys::log_line(&format!(
                "watchdog: app revive blocked or unstable, degrading to daemon-only mode for {DEGRADED_DAEMON_ONLY_PAUSE_SECS}s"
            ));
        }
    }
}

fn sleep_interruptible(secs: u64) {
    for _ in 0..secs {
        if sys::stop_requested() {
            return;
        }
        thread::sleep(Duration::from_secs(1));
    }
}
