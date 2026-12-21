#![allow(non_camel_case_types)]

use std::ffi::{c_void, CString};
use std::fs::{self, OpenOptions};
use std::io::{ErrorKind, Read};
use std::os::unix::fs::OpenOptionsExt;
use std::os::unix::io::{AsRawFd, RawFd};
use std::os::unix::process::CommandExt;
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::OnceLock;
use std::thread::{self, Thread};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use crate::config::LOG_PATH;

pub const LOCK_EX: i32 = 2;
pub const LOCK_NB: i32 = 4;
pub const SIGTERM: i32 = 15;
pub const SIGKILL: i32 = 9;
pub const SIGINT: i32 = 2;
pub const SIGPIPE: i32 = 13;
pub const SIG_IGN: usize = 1;
pub const AF_UNIX: i32 = 1;
pub const SOCK_STREAM: i32 = 1;
pub const SOCK_CLOEXEC: i32 = 0o2000000;
pub const SOL_SOCKET: i32 = 1;
pub const SO_PEERCRED: i32 = 17;
pub const SO_RCVTIMEO: i32 = 20;
pub const SO_SNDTIMEO: i32 = 21;
pub const WNOHANG: i32 = 1;
pub const O_WRONLY: i32 = 1;
pub const O_CREAT: i32 = 0o100;
pub const O_APPEND: i32 = 0o2000;
pub const O_NONBLOCK: i32 = 0o4000;
pub const O_NOFOLLOW: i32 = 0o400000;
pub const O_CLOEXEC: i32 = 0o2000000;
pub const F_SETFD: i32 = 2;
pub const FD_CLOEXEC: i32 = 1;

#[repr(C)]
pub struct sockaddr_un {
    pub sun_family: u16,
    pub sun_path: [u8; 108],
}

#[repr(C)]
pub struct ucred {
    pub pid: i32,
    pub uid: u32,
    pub gid: u32,
}

#[repr(C)]
pub struct timeval {
    pub tv_sec: isize,
    pub tv_usec: isize,
}

extern "C" {
    pub fn flock(fd: i32, operation: i32) -> i32;
    pub fn fork() -> i32;
    pub fn setsid() -> i32;
    pub fn waitpid(pid: i32, status: *mut i32, options: i32) -> i32;
    pub fn kill(pid: i32, sig: i32) -> i32;
    pub fn getpid() -> i32;
    pub fn getppid() -> i32;
    pub fn close(fd: i32) -> i32;
    pub fn open(path: *const u8, oflag: i32, ...) -> i32;
    pub fn dup2(oldfd: i32, newfd: i32) -> i32;
    pub fn signal(sig: i32, handler: usize) -> usize;
    pub fn socket(domain: i32, ty: i32, protocol: i32) -> i32;
    pub fn bind(sockfd: i32, addr: *const sockaddr_un, addrlen: u32) -> i32;
    pub fn listen(sockfd: i32, backlog: i32) -> i32;
    pub fn accept(sockfd: i32, addr: *mut sockaddr_un, addrlen: *mut u32) -> i32;
    pub fn connect(sockfd: i32, addr: *const sockaddr_un, addrlen: u32) -> i32;
    pub fn getsockopt(
        sockfd: i32,
        level: i32,
        optname: i32,
        optval: *mut u8,
        optlen: *mut u32,
    ) -> i32;
    pub fn setsockopt(sockfd: i32, level: i32, optname: i32, optval: *const u8, optlen: u32)
        -> i32;
    pub fn read(fd: i32, buf: *mut c_void, count: usize) -> isize;
    pub fn write(fd: i32, buf: *const c_void, count: usize) -> isize;
    pub fn fcntl(fd: i32, cmd: i32, ...) -> i32;
}

pub static CHARGE_THREAD: OnceLock<Thread> = OnceLock::new();
pub static SAMPLER_THREAD: OnceLock<Thread> = OnceLock::new();
pub static SCHEDULER_THREAD: OnceLock<Thread> = OnceLock::new();
pub static WATCHDOG_THREAD: OnceLock<Thread> = OnceLock::new();

pub fn wake(worker: &OnceLock<Thread>) {
    if let Some(thread) = worker.get() {
        thread.unpark();
    }
}

pub fn wait_for_work(timeout: Duration, worker: &OnceLock<Thread>) {
    debug_assert!(worker.get().is_some());
    if !stop_requested() {
        thread::park_timeout(timeout);
    }
}

static STOP_REQUESTED: AtomicBool = AtomicBool::new(false);

extern "C" fn handle_stop_signal(_sig: i32) {
    STOP_REQUESTED.store(true, Ordering::SeqCst);
}

pub fn install_signal_handlers() {
    unsafe {
        signal(SIGPIPE, SIG_IGN);
        signal(SIGTERM, handle_stop_signal as *const () as usize);
        signal(SIGINT, handle_stop_signal as *const () as usize);
    }
}

pub fn stop_requested() -> bool {
    STOP_REQUESTED.load(Ordering::SeqCst)
}

pub fn request_stop() {
    STOP_REQUESTED.store(true, Ordering::SeqCst);
    for worker in [
        &CHARGE_THREAD,
        &SAMPLER_THREAD,
        &SCHEDULER_THREAD,
        &WATCHDOG_THREAD,
    ] {
        wake(worker);
    }
}

pub fn log_line(msg: &str) {
    let ts = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    if let Ok(meta) = fs::symlink_metadata(LOG_PATH) {
        if meta.file_type().is_symlink() {
            return;
        }
        if meta.len() > 262_144 {
            let _ = fs::rename(LOG_PATH, format!("{LOG_PATH}.1"));
        }
    }
    let Ok(cpath) = CString::new(LOG_PATH) else {
        return;
    };
    let fd = unsafe {
        open(
            cpath.as_ptr().cast(),
            O_WRONLY | O_CREAT | O_APPEND | O_NOFOLLOW | O_CLOEXEC,
            0o600,
        )
    };
    if fd >= 0 {
        let line = format!("[{ts}] {msg}\n");
        let _ = write_all_fd(fd, line.as_bytes());
        unsafe { close(fd) };
    }
}

pub fn acquire_lock(path: &str) -> Option<fs::File> {
    let file = OpenOptions::new()
        .create(true)
        .truncate(false)
        .mode(0o600)
        .custom_flags(O_NOFOLLOW)
        .read(true)
        .write(true)
        .open(path)
        .ok()?;
    let rc = unsafe { flock(file.as_raw_fd(), LOCK_EX | LOCK_NB) };
    if rc == 0 {
        Some(file)
    } else {
        None
    }
}

pub fn daemonize() -> Result<(), String> {
    let pid = unsafe { fork() };
    if pid < 0 {
        return Err("first fork failed".to_string());
    }
    if pid > 0 {
        std::process::exit(0);
    }
    if unsafe { setsid() } < 0 {
        return Err("setsid failed".to_string());
    }
    let pid2 = unsafe { fork() };
    if pid2 < 0 {
        return Err("second fork failed".to_string());
    }
    if pid2 > 0 {
        std::process::exit(0);
    }
    let _ = std::env::set_current_dir("/");
    let devnull = CString::new("/dev/null").unwrap();
    unsafe {
        let fd = open(devnull.as_ptr().cast(), 2); // O_RDWR
        if fd >= 0 {
            dup2(fd, 0);
            dup2(fd, 1);
            dup2(fd, 2);
            if fd > 2 {
                close(fd);
            }
        }
    }
    Ok(())
}

pub fn set_socket_timeout(fd: RawFd, secs: isize) {
    let tv = timeval {
        tv_sec: secs,
        tv_usec: 0,
    };
    unsafe {
        setsockopt(
            fd,
            SOL_SOCKET,
            SO_RCVTIMEO,
            (&tv as *const timeval) as *const u8,
            std::mem::size_of::<timeval>() as u32,
        );
        setsockopt(
            fd,
            SOL_SOCKET,
            SO_SNDTIMEO,
            (&tv as *const timeval) as *const u8,
            std::mem::size_of::<timeval>() as u32,
        );
    }
}

/// accept() 返回的 fd 默认不带 CLOEXEC；不设置的话子进程（settings/am 以及 --recover-supervisor）
/// 会继承正在使用的客户端连接，导致对端迟迟等不到 EOF。
pub fn set_cloexec(fd: RawFd) {
    unsafe {
        fcntl(fd, F_SETFD, FD_CLOEXEC);
    }
}

pub fn make_abstract_addr(name: &str) -> (sockaddr_un, u32) {
    let mut addr = sockaddr_un {
        sun_family: AF_UNIX as u16,
        sun_path: [0u8; 108],
    };
    let bytes = name.as_bytes();
    let copy_len = bytes.len().min(106);
    addr.sun_path[0] = 0; // abstract namespace
    addr.sun_path[1..1 + copy_len].copy_from_slice(&bytes[..copy_len]);
    let len = (2 + 1 + copy_len) as u32;
    (addr, len)
}

pub fn get_peer_uid(fd: RawFd) -> Option<u32> {
    let mut cred = ucred {
        pid: 0,
        uid: u32::MAX,
        gid: u32::MAX,
    };
    let mut len = std::mem::size_of::<ucred>() as u32;
    let rc = unsafe {
        getsockopt(
            fd,
            SOL_SOCKET,
            SO_PEERCRED,
            (&mut cred as *mut ucred) as *mut u8,
            &mut len,
        )
    };
    if rc == 0 {
        Some(cred.uid)
    } else {
        None
    }
}

pub fn get_app_uid(pkg: &str) -> Option<u32> {
    use std::os::unix::fs::MetadataExt;
    let path = format!("/data/data/{pkg}");
    fs::metadata(path).ok().map(|m| m.uid())
}

/// Zero-fork scan of /proc/<pid>/cmdline to find the exact package process.
pub fn find_process_pid(target_cmdline: &str) -> Option<i32> {
    let entries = fs::read_dir("/proc").ok()?;
    let target = target_cmdline.as_bytes();
    let mut buf = [0u8; 256];
    for entry in entries.flatten() {
        let name = entry.file_name();
        let Some(name_str) = name.to_str() else {
            continue;
        };
        let Ok(pid) = name_str.parse::<i32>() else {
            continue;
        };
        let cmdline_path = format!("/proc/{pid}/cmdline");
        let Ok(mut f) = fs::File::open(cmdline_path) else {
            continue;
        };
        let Ok(n) = f.read(&mut buf) else {
            continue;
        };
        if n == 0 {
            continue;
        }
        let end = buf[..n].iter().position(|&b| b == 0).unwrap_or(n);
        if &buf[..end] == target {
            return Some(pid);
        }
    }
    None
}

pub fn read_oom_score_adj(pid: i32) -> Option<i32> {
    fs::read_to_string(format!("/proc/{pid}/oom_score_adj"))
        .ok()?
        .trim()
        .parse()
        .ok()
}

pub fn set_oom_score_adj(pid: i32, score: i32) -> bool {
    let path = format!("/proc/{pid}/oom_score_adj");
    if let Ok(cur) = fs::read_to_string(&path) {
        if cur.trim().parse::<i32>().ok() == Some(score) {
            return true;
        }
    }
    fs::write(&path, format!("{score}\n")).is_ok()
}

pub fn detect_backlight_paths() -> Vec<PathBuf> {
    let mut found = Vec::new();
    if let Ok(entries) = fs::read_dir("/sys/class/backlight") {
        for entry in entries.flatten() {
            let p = entry.path().join("actual_brightness");
            if p.exists() {
                found.push(p);
            }
        }
    }
    found
}

use std::sync::Mutex;
use std::time::Instant;

static DUMPSYS_SCREEN_CACHE: Mutex<Option<(Instant, bool)>> = Mutex::new(None);

static SCREEN_REFRESH_REQUESTED: AtomicBool = AtomicBool::new(false);

pub fn invalidate_screen_cache() {
    // Consume on the watchdog thread so an in-flight older dumpsys cannot overwrite the hint.
    SCREEN_REFRESH_REQUESTED.store(true, Ordering::Release);
}

pub fn is_screen_on(backlight_paths: &[PathBuf]) -> bool {
    let mut read_any = false;
    for p in backlight_paths {
        if let Some(parent) = p.parent() {
            if fs::read_to_string(parent.join("bl_power")).is_ok_and(|power| power.trim() == "4") {
                read_any = true;
                continue;
            }
        }
        if let Ok(text) = fs::read_to_string(p) {
            if let Ok(val) = text.trim().parse::<i64>() {
                read_any = true;
                if val > 0 {
                    return true;
                }
            }
        }
    }
    if read_any {
        return false;
    }

    // Fallback when no sysfs backlight node is readable:
    // throttle dumpsys to once per 15s and fail closed (false) so screen-off never revives.
    if let Ok(mut guard) = DUMPSYS_SCREEN_CACHE.lock() {
        if SCREEN_REFRESH_REQUESTED.swap(false, Ordering::AcqRel) {
            *guard = None;
        }
        if let Some((ts, cached)) = *guard {
            if ts.elapsed().as_secs() < 15 {
                return cached;
            }
        }
    }
    let detected = run_command_capture("/system/bin/dumpsys", &["-t", "2", "power"])
        .and_then(|text| {
            if let Some(line) = text
                .lines()
                .find(|line| line.contains("Display Power: state="))
            {
                return Some(line.contains("state=ON"));
            }
            text.lines()
                .find(|line| line.contains("mWakefulness="))
                .map(|line| line.contains("Awake"))
        })
        .unwrap_or(false);
    if let Ok(mut guard) = DUMPSYS_SCREEN_CACHE.lock() {
        *guard = Some((Instant::now(), detected));
    }
    detected
}

/// settings/am 这类系统命令偶尔会在系统 server 繁忙时挂住。它们现在跑在 watchdog
/// 主循环和 IPC 线程里，一旦永久阻塞就没人再保活、刷新电池或响应客户端，所以统一加
/// deadline，超时就按进程组 SIGKILL（与 run_bounded_script 同一套做法）。
const HELPER_TIMEOUT: Duration = Duration::from_secs(5);

fn run_bounded_piped(mut cmd: Command, timeout: Duration, capture: bool) -> Option<(bool, String)> {
    cmd.stdin(Stdio::null()).stderr(Stdio::null());
    if capture {
        cmd.stdout(Stdio::piped());
    } else {
        cmd.stdout(Stdio::null());
    }
    let mut child = cmd.process_group(0).spawn().ok()?;
    // 必须边等边把 stdout 抽干。管道只有 64 KiB，dumpsys -t 2 power 的输出轻松超过它，
    // 子进程会卡在 write 上永远不退出：主线程 try_wait 一直等，最后按超时 SIGKILL，
    // 探测失败又被 is_screen_on 当成 false，无背光节点的机型就被判成一直灭屏。
    let mut reader = child.stdout.take().map(|mut out| {
        thread::spawn(move || {
            use std::io::Read;
            let mut buf = Vec::new();
            let _ = out.read_to_end(&mut buf);
            buf
        })
    });
    let deadline = Instant::now() + timeout;
    loop {
        match child.try_wait() {
            Ok(Some(status)) => {
                let text = reader
                    .take()
                    .and_then(|handle| handle.join().ok())
                    .map(|bytes| String::from_utf8_lossy(&bytes).trim().to_string())
                    .unwrap_or_default();
                return Some((status.success(), text));
            }
            Ok(None) if !stop_requested() && Instant::now() < deadline => {
                thread::sleep(Duration::from_millis(20));
            }
            _ => {
                unsafe { kill(-(child.id() as i32), SIGKILL) };
                let _ = child.wait();
                // 写端已随进程组一起关闭，读者线程会读到 EOF 并结束
                if let Some(handle) = reader.take() {
                    let _ = handle.join();
                }
                return None;
            }
        }
    }
}

/// 判断某个 pid 现在是不是这个包名的进程（读 /proc/<pid>/cmdline，不扫进程表）
pub fn pid_is_package(pid: i32, package: &str) -> bool {
    if pid <= 0 {
        return false;
    }
    match fs::read(format!("/proc/{pid}/cmdline")) {
        Ok(bytes) => bytes
            .split(|byte| *byte == 0)
            .next()
            .is_some_and(|name| name == package.as_bytes()),
        Err(_) => false,
    }
}

pub fn run_command_capture(bin: &str, args: &[&str]) -> Option<String> {
    let mut cmd = Command::new(bin);
    cmd.args(args);
    let (ok, text) = run_bounded_piped(cmd, HELPER_TIMEOUT, true)?;
    if !ok {
        return None;
    }
    Some(text)
}

/// Passive read of the real accessibility state from system settings.
/// Some(true) only when the master switch is on and our service is still listed;
/// None when the settings cannot be read. Never writes any setting.
pub fn probe_accessibility_enabled() -> Option<bool> {
    let enabled = run_command_capture(
        "/system/bin/settings",
        &["get", "secure", "accessibility_enabled"],
    )?;
    if enabled != "1" {
        return Some(false);
    }
    let services = run_command_capture(
        "/system/bin/settings",
        &["get", "secure", "enabled_accessibility_services"],
    )?;
    Some(services.split(':').any(|item| {
        let item = item.trim();
        item.starts_with("com.omarea.vtools/") && item.ends_with("AccessibilityScenceMode")
    }))
}

/// Best-effort restore of our own accessibility component.
/// Only ever appends our entry to the existing list — every other accessibility
/// service keeps running — then switches the master toggle back on.
pub fn restore_our_accessibility_service() -> bool {
    set_our_accessibility_service(true)
}

/// 把我们的无障碍服务加入/移出系统列表。只动我们这一项，其他服务（TalkBack、输入法）
/// 原样保留——整值覆盖会连带把别人的无障碍关掉。
pub fn set_our_accessibility_service(enabled: bool) -> bool {
    const COMPONENT: &str = "com.omarea.vtools/com.omarea.vtools.AccessibilityScenceMode";
    let Some(raw) = run_command_capture(
        "/system/bin/settings",
        &["get", "secure", "enabled_accessibility_services"],
    ) else {
        return false;
    };
    let raw = raw.trim();
    // 读失败（某些 ROM 会返回字符串 error）时绝不写回，否则会把垃圾写进无障碍列表
    if raw.is_empty() || raw == "error" {
        return false;
    }
    let mut services: Vec<String> = raw
        .split(':')
        .map(|item| item.trim().to_string())
        .filter(|item| !item.is_empty() && item != "null")
        .collect();
    let present = services.iter().any(|item| {
        item.starts_with("com.omarea.vtools/") && item.ends_with("AccessibilityScenceMode")
    });
    if enabled {
        if !present {
            services.push(COMPONENT.to_string());
            let joined = services.join(":");
            if !run_command_quiet(
                "/system/bin/settings",
                &[
                    "put",
                    "secure",
                    "enabled_accessibility_services",
                    joined.as_str(),
                ],
            ) {
                return false;
            }
        }
        if present
            && run_command_capture(
                "/system/bin/settings",
                &["get", "secure", "accessibility_enabled"],
            )
            .as_deref()
                == Some("1")
        {
            // 服务已在列表、总开关也已打开：不重复写设置，省一次无谓的 settings put
            return true;
        }
        return run_command_quiet(
            "/system/bin/settings",
            &["put", "secure", "accessibility_enabled", "1"],
        );
    }
    if !present {
        return true;
    }
    services.retain(|item| {
        !(item.starts_with("com.omarea.vtools/") && item.ends_with("AccessibilityScenceMode"))
    });
    let joined = services.join(":");
    if !run_command_quiet(
        "/system/bin/settings",
        &[
            "put",
            "secure",
            "enabled_accessibility_services",
            joined.as_str(),
        ],
    ) {
        return false;
    }
    if services.is_empty() {
        // 列表清空时必须把总开关一起关掉，否则系统设置里会显示"无障碍开着但没有服务"
        return run_command_quiet(
            "/system/bin/settings",
            &["put", "secure", "accessibility_enabled", "0"],
        );
    }
    // 列表里还有别的无障碍服务：总开关保持原值。这里只负责摘掉我们自己的一项，
    // 不该顺手把用户手动关掉的无障碍重新打开。
    true
}

pub fn run_command_quiet(bin: &str, args: &[&str]) -> bool {
    let mut cmd = Command::new(bin);
    cmd.args(args);
    run_bounded_piped(cmd, HELPER_TIMEOUT, false).is_some_and(|(ok, _)| ok)
}

pub fn run_bounded_script(path: &str, mode: &str, timeout: Duration) -> bool {
    let Ok(mut child) = Command::new("/system/bin/sh")
        .args([path, mode])
        .process_group(0)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
    else {
        return false;
    };
    let deadline = std::time::Instant::now() + timeout;
    loop {
        match child.try_wait() {
            Ok(Some(status)) => return status.success(),
            Ok(None) if !stop_requested() && std::time::Instant::now() < deadline => {
                thread::sleep(Duration::from_millis(40));
            }
            _ => {
                // The child has not been reaped, so this group ID is still ours.
                unsafe { kill(-(child.id() as i32), SIGKILL) };
                let _ = child.wait();
                return false;
            }
        }
    }
}

pub fn write_all_fd(fd: RawFd, data: &[u8]) -> bool {
    let mut off = 0;
    while off < data.len() {
        let n = unsafe { write(fd, data[off..].as_ptr() as *const c_void, data.len() - off) };
        if n <= 0 {
            return false;
        }
        off += n as usize;
    }
    true
}

// Each IPC connection carries exactly one newline-terminated frame.
// `timeout` bounds the total wait; SO_RCVTIMEO only bounds a single read, so an EAGAIN/超时
// 只是让这里检查总截止时间后继续等（否则 2s 的 SO_RCVTIMEO 会把合法的慢命令回复截断）。
pub fn read_line_fd(fd: RawFd, max_len: usize, timeout: Duration) -> Option<String> {
    let mut buffer = Vec::with_capacity(256);
    let mut chunk = [0u8; 4096];
    let started = std::time::Instant::now();
    loop {
        if started.elapsed() >= timeout {
            return None;
        }
        let count = unsafe { read(fd, chunk.as_mut_ptr().cast(), chunk.len()) };
        if count == 0 {
            return None;
        }
        if count < 0 {
            let error = std::io::Error::last_os_error();
            if matches!(error.kind(), ErrorKind::Interrupted | ErrorKind::WouldBlock) {
                continue;
            }
            return None;
        }
        let bytes = &chunk[..count as usize];
        let end = bytes.iter().position(|&byte| byte == b'\n');
        let length = end.unwrap_or(bytes.len());
        if buffer.len() + length > max_len {
            return None;
        }
        buffer.extend_from_slice(&bytes[..length]);
        if end.is_some() {
            if buffer.last() == Some(&b'\r') {
                buffer.pop();
            }
            return String::from_utf8(buffer).ok();
        }
    }
}

#[repr(C)]
struct LocalTime {
    second: i32,
    minute: i32,
    hour: i32,
    day: i32,
    month: i32,
    year: i32,
    weekday: i32,
    year_day: i32,
    daylight_saving: i32,
    utc_offset: isize,
    zone: *const u8,
}

extern "C" {
    fn localtime_r(time: *const isize, result: *mut LocalTime) -> *mut LocalTime;
}

pub fn local_minutes_of_day() -> Option<i32> {
    let now = SystemTime::now().duration_since(UNIX_EPOCH).ok()?.as_secs() as isize;
    let mut result = std::mem::MaybeUninit::<LocalTime>::uninit();
    if unsafe { localtime_r(&now, result.as_mut_ptr()) }.is_null() {
        return None;
    }
    let time = unsafe { result.assume_init() };
    Some(time.hour * 60 + time.minute)
}
