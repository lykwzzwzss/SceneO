use std::ffi::CString;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::os::unix::fs::OpenOptionsExt;
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use crate::charge;
use crate::config::{CHARGE_DRAIN_PATH, CHARGE_SAMPLES_PATH, POWER_DRAIN_PATH, POWER_SAMPLES_PATH};
use crate::ipc::SharedState;
use crate::sys;

const MAX_CHARGE_FILE_BYTES: u64 = 512 * 1024;
const MAX_POWER_FILE_BYTES: u64 = 1024 * 1024;
const CHARGE_INTERVAL: Duration = Duration::from_secs(2);
const CHARGER_PROBE_INTERVAL: Duration = Duration::from_secs(5);
const POWER_SCREEN_ON_INTERVAL_SECS: u64 = 3;
const POWER_SCREEN_OFF_INTERVAL_SECS: u64 = 60;

pub static WRITE_LOCK: Mutex<()> = Mutex::new(());
static CHARGE_FILE_LOCK: Mutex<()> = Mutex::new(());
static POWER_FILE_LOCK: Mutex<()> = Mutex::new(());

fn now_ms() -> u128 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis())
        .unwrap_or(0)
}

fn append_secure_line(path: &str, max_bytes: u64, line: &str) -> bool {
    if let Ok(meta) = fs::symlink_metadata(path) {
        if meta.file_type().is_symlink() {
            return false;
        }
        if meta.len() + line.len() as u64 > max_bytes
            && trim_oldest_samples(path, max_bytes).is_err()
        {
            return false;
        }
    }
    let Ok(cpath) = CString::new(path) else {
        return false;
    };
    let fd = unsafe {
        sys::open(
            cpath.as_ptr().cast(),
            sys::O_WRONLY | sys::O_CREAT | sys::O_APPEND | sys::O_NOFOLLOW | sys::O_CLOEXEC,
            0o600,
        )
    };
    if fd >= 0 {
        let wrote = sys::write_all_fd(fd, line.as_bytes());
        unsafe { sys::close(fd) };
        return wrote;
    }
    false
}

// Keep roughly the newest 75% of the active window on rollover, with whole TSV rows.
fn trim_oldest_samples(path: &str, max_bytes: u64) -> std::io::Result<()> {
    let data = fs::read(path)?;
    let target = (max_bytes * 3 / 4) as usize;
    let start = data.len().saturating_sub(target);
    let start = if start == 0 || data[start - 1] == b'\n' {
        start
    } else {
        data[start..]
            .iter()
            .position(|&value| value == b'\n')
            .map_or(data.len(), |n| start + n + 1)
    };
    let discarded_session_start = data[..start]
        .split(|&byte| byte == b'\n')
        .any(|line| line == b"#RESET");
    let tmp = format!("{path}.trim");
    let mut file = OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .mode(0o600)
        .custom_flags(sys::O_NOFOLLOW)
        .open(&tmp)?;
    if discarded_session_start {
        file.write_all(b"#RESET\n")?;
    }
    file.write_all(&data[start..])?;
    fs::rename(tmp, path)
}

fn drain_samples(lock: &Mutex<()>, source: &str, pending: &str) -> bool {
    let Ok(_guard) = lock.lock() else {
        return false;
    };
    // One outstanding batch per stream. A retry must see the same bytes.
    if Path::new(pending).is_file() {
        return true;
    }
    fs::rename(source, pending).is_ok()
}

pub fn drain_charge_samples() -> bool {
    drain_samples(&CHARGE_FILE_LOCK, CHARGE_SAMPLES_PATH, CHARGE_DRAIN_PATH)
}

pub fn drain_power_samples() -> bool {
    drain_samples(&POWER_FILE_LOCK, POWER_SAMPLES_PATH, POWER_DRAIN_PATH)
}

fn clear_samples(lock: &Mutex<()>, source: &str, pending: &str) -> bool {
    let Ok(_guard) = lock.lock() else {
        return false;
    };
    let remove = |path: &str| match fs::remove_file(path) {
        Ok(()) => true,
        Err(err) if err.kind() == std::io::ErrorKind::NotFound => true,
        Err(_) => false,
    };
    remove(source) && remove(pending)
}

pub fn clear_charge_samples() -> bool {
    clear_samples(&CHARGE_FILE_LOCK, CHARGE_SAMPLES_PATH, CHARGE_DRAIN_PATH)
}

pub fn clear_power_samples() -> bool {
    clear_samples(&POWER_FILE_LOCK, POWER_SAMPLES_PATH, POWER_DRAIN_PATH)
}

fn external_power_online() -> Option<bool> {
    let mut found = false;
    for source in ["usb", "ac", "mains", "wireless"] {
        let path = format!("/sys/class/power_supply/{source}/online");
        if let Ok(value) = fs::read_to_string(path) {
            match value.trim() {
                "1" => return Some(true),
                "0" => found = true,
                _ => {}
            }
        }
    }
    found.then_some(false)
}

pub fn start_sampler_thread(state: Arc<Mutex<SharedState>>) -> thread::JoinHandle<()> {
    thread::spawn(move || {
        let _ = sys::SAMPLER_THREAD.set(thread::current());
        let mut charge_due = Instant::now();
        let mut last_charge_sample: Option<Instant> = None;
        let mut last_power_sample: Option<Instant> = None;
        let mut last_screen = None;
        let mut was_connected = None;
        let mut session_reset = false;
        let mut observed_power_generation = 0;
        let mut sensor_failures: u8 = 0;
        let mut write_failures: u8 = 0;

        while !sys::stop_requested() {
            let Ok(write) = WRITE_LOCK.lock() else { break };
            let (
                enabled,
                screen,
                unit,
                charge_unit_revision,
                power_generation,
                active,
                has_recent_power_hint,
            ) = match state.lock() {
                Ok(st) => (
                    st.config.curve_enabled,
                    st.screen_on,
                    st.config.current_unit,
                    st.config.charge_unit_revision,
                    st.power_generation,
                    !st.staged && st.is_cap_committed(crate::ipc::CAP_CURVE),
                    st.last_power_hint
                        .is_some_and(|t| t.elapsed() < Duration::from_secs(300)),
                ),
                Err(_) => break,
            };
            if !active {
                let ready = enabled && charge::read_battery(unit).is_some();
                if let Ok(mut st) = state.lock() {
                    st.curve_ready = ready;
                    st.probed_caps |= crate::ipc::CAP_CURVE;
                }
                sensor_failures = 0;
                write_failures = 0;
                drop(write);
                sys::wait_for_work(Duration::from_secs(15), &sys::SAMPLER_THREAD);
                continue;
            }
            if !enabled {
                if let Ok(mut st) = state.lock() {
                    st.curve_ready = false;
                }
                drop(write);
                sys::wait_for_work(Duration::from_secs(60), &sys::SAMPLER_THREAD);
                continue;
            }

            let now = Instant::now();
            let power_interval = Duration::from_secs(if screen {
                POWER_SCREEN_ON_INTERVAL_SECS
            } else {
                POWER_SCREEN_OFF_INTERVAL_SECS
            });
            let power_due = last_screen != Some(screen)
                || last_power_sample.is_none_or(|sample| now >= sample + power_interval);
            last_screen = Some(screen);
            let power_changed = power_generation != observed_power_generation;
            observed_power_generation = power_generation;
            let charge_probe = power_changed || now >= charge_due;
            let status = if charge_probe {
                charge::read_charge_status()
            } else {
                None
            };
            let charging = status == Some(2);
            if charge_probe {
                charge_due = now
                    + if charging {
                        CHARGE_INTERVAL
                    } else if has_recent_power_hint {
                        Duration::from_secs(15)
                    } else {
                        CHARGER_PROBE_INTERVAL
                    };
                let connected = external_power_online().unwrap_or(charging);
                if connected && was_connected == Some(false) {
                    session_reset = true;
                    last_charge_sample = None;
                } else if !charging {
                    last_charge_sample = None;
                }
                was_connected = Some(connected);
            }

            let mut sensors_ok = None;
            let mut write_ok = None;
            if power_due || charging || charge_probe {
                if power_due {
                    last_power_sample = Some(now);
                }
                sensors_ok = Some(false);
                if let Some(bat) = charge::read_battery(unit) {
                    sensors_ok = Some(true);
                    let ts = now_ms();
                    if charging && bat.is_charging && bat.current_ma.unsigned_abs() > 100 {
                        let duration_ms = last_charge_sample
                            .map_or(CHARGE_INTERVAL, |previous| {
                                now.duration_since(previous).min(CHARGE_INTERVAL * 2)
                            })
                            .as_millis();
                        last_charge_sample = Some(now);
                        let mut line = String::new();
                        if session_reset {
                            line.push_str("#RESET\n");
                        }
                        line.push_str(&format!(
                            "{ts}\t{}\t{}\t{:.1}\t{duration_ms}\t{charge_unit_revision}\n",
                            bat.current_ma, bat.capacity, bat.temp_c
                        ));
                        let persisted = CHARGE_FILE_LOCK.lock().is_ok_and(|_guard| {
                            append_secure_line(CHARGE_SAMPLES_PATH, MAX_CHARGE_FILE_BYTES, &line)
                        });
                        write_ok = Some(persisted);
                        if persisted {
                            session_reset = false;
                        }
                    }
                    if power_due && bat.current_ma != 0 {
                        let (mode, top) = state
                            .lock()
                            .ok()
                            .map(|st| (st.current_mode.clone(), st.top_app.clone()))
                            .unwrap_or_default();
                        let power_mw =
                            (bat.current_ma.unsigned_abs() as f64 * bat.voltage_v).round() as i64;
                        let line = format!(
                            "{ts}\t{:.1}\t{}\t{mode}\t{}\t{top}\t{}\t{}\t{power_mw}\n",
                            bat.temp_c,
                            bat.status_int,
                            bat.current_ma,
                            u8::from(screen),
                            bat.capacity
                        );
                        let persisted = POWER_FILE_LOCK.lock().is_ok_and(|_guard| {
                            append_secure_line(POWER_SAMPLES_PATH, MAX_POWER_FILE_BYTES, &line)
                        });
                        write_ok = Some(write_ok.unwrap_or(true) && persisted);
                    }
                }
            }
            if let Some(ok) = sensors_ok {
                sensor_failures = if ok {
                    0
                } else {
                    sensor_failures.saturating_add(1)
                };
                // 已提交运行时不会再走上面的"未激活"探测分支，这里顺带维护 curve_ready，
                // 否则以 committed（而非 staged）启动时 --status 会一直报 curve_ready=0
                if let Ok(mut st) = state.lock() {
                    st.curve_ready = ok;
                    if ok {
                        st.probed_caps |= crate::ipc::CAP_CURVE;
                    }
                }
            }
            if let Some(ok) = write_ok {
                write_failures = if ok {
                    0
                } else {
                    write_failures.saturating_add(1)
                };
            }
            if sensor_failures >= 3 || write_failures >= 3 {
                if let Ok(mut st) = state.lock() {
                    let mask = st.committed_caps & !crate::ipc::CAP_CURVE;
                    if crate::config::write_active_caps(mask).is_ok() {
                        st.committed_caps = mask;
                        st.curve_ready = false;
                        sys::log_line(
                            "sampler: released ownership after repeated sampling failures",
                        );
                    }
                }
            }

            drop(write);
            let next = charge_due
                .min(last_power_sample.map_or(now + power_interval, |t| t + power_interval));
            sys::wait_for_work(
                next.saturating_duration_since(Instant::now()),
                &sys::SAMPLER_THREAD,
            );
        }
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rollover_keeps_recent_complete_rows_and_session_boundary() {
        let path =
            std::env::temp_dir().join(format!("scene-roll-{}-{}", std::process::id(), now_ms()));
        let path_str = path.to_str().unwrap();
        let before = "#RESET\n0\tAAAA\n1\tBBBB\n2\tCCCC\n3\tDDDD\n";
        fs::write(&path, before).unwrap();
        assert!(append_secure_line(
            path_str,
            before.len() as u64,
            "4\tEEEE\n"
        ));
        let after = fs::read_to_string(&path).unwrap();
        assert!(!after.contains("0\tAAAA"));
        assert!(after.starts_with("#RESET\n1\tBBBB\n"));
        assert!(after.ends_with("3\tDDDD\n4\tEEEE\n"));
        fs::remove_file(path).unwrap();
    }

    #[test]
    fn drain_keeps_unacknowledged_batch_until_consumer_removes_it() {
        let dir =
            std::env::temp_dir().join(format!("scene-drain-{}-{}", std::process::id(), now_ms()));
        fs::create_dir(&dir).unwrap();
        let source = dir.join("active");
        let pending = dir.join("pending");
        let lock = Mutex::new(());
        let drain = || drain_samples(&lock, source.to_str().unwrap(), pending.to_str().unwrap());

        fs::write(&source, "first").unwrap();
        assert!(drain());
        fs::write(&source, "second").unwrap();
        assert!(drain());
        assert_eq!(fs::read_to_string(&pending).unwrap(), "first");
        assert_eq!(fs::read_to_string(&source).unwrap(), "second");

        fs::remove_file(&pending).unwrap();
        assert!(drain());
        assert_eq!(fs::read_to_string(&pending).unwrap(), "second");
        assert!(!source.exists());
        fs::remove_file(&pending).unwrap();
        fs::remove_dir(&dir).unwrap();
    }
}
