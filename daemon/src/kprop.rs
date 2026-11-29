use std::fs::{self, OpenOptions};
use std::io::{ErrorKind, Read};
use std::os::unix::fs::OpenOptionsExt;
use std::os::unix::io::AsRawFd;
use std::path::Path;

use crate::sys;

const MAX_READ_BYTES: usize = 64 * 1024;
const MAX_MULTI_PATHS: usize = 32;

const ALLOWED_PROC_EXACT: &[&str] = &[
    "/proc/stat",
    "/proc/meminfo",
    "/proc/loadavg",
    "/proc/uptime",
    "/proc/vmstat",
    "/proc/swaps",
    "/proc/cpuinfo",
    "/proc/version",
    "/proc/diskstats",
];

const ALLOWED_PROC_PREFIXES: &[&str] = &["/proc/sys/", "/proc/pressure/", "/proc/gpufreq/"];

fn is_allowed_canonical_path(canonical: &str) -> bool {
    if canonical.starts_with("/sys/") {
        return true;
    }
    if ALLOWED_PROC_EXACT.contains(&canonical) {
        return true;
    }
    ALLOWED_PROC_PREFIXES
        .iter()
        .any(|&prefix| canonical.starts_with(prefix))
}

pub fn is_allowed_request_path(path: &str) -> bool {
    if path.is_empty() || path.len() > 256 {
        return false;
    }
    if path.contains("..") || path.contains('\0') || path.contains('\n') || path.contains('\r') {
        return false;
    }
    is_allowed_canonical_path(path)
}

pub fn read_kernel_prop(path: &str) -> Result<String, &'static str> {
    if !is_allowed_request_path(path) {
        return Err("denied");
    }
    let resolved = match fs::canonicalize(Path::new(path)) {
        Ok(p) => p,
        Err(e) if e.kind() == ErrorKind::NotFound => return Err("enoent"),
        Err(_) => return Err("eio"),
    };
    let Some(resolved_str) = resolved.to_str() else {
        return Err("denied");
    };
    if !is_allowed_canonical_path(resolved_str) {
        return Err("denied");
    }
    let file = match OpenOptions::new()
        .read(true)
        .custom_flags(sys::O_NONBLOCK | sys::O_NOFOLLOW)
        .open(&resolved)
    {
        Ok(f) => f,
        Err(e) if e.kind() == ErrorKind::NotFound => return Err("enoent"),
        Err(_) => return Err("eio"),
    };
    if !file.metadata().is_ok_and(|meta| meta.is_file()) {
        return Err("denied");
    }
    let fd_path = format!("/proc/self/fd/{}", file.as_raw_fd());
    if fs::read_link(fd_path).as_deref().ok() != Some(resolved.as_path()) {
        return Err("denied");
    }
    let mut buf = Vec::with_capacity(256);
    if file
        .take(MAX_READ_BYTES as u64)
        .read_to_end(&mut buf)
        .is_err()
    {
        return Err("eio");
    }
    let text = std::str::from_utf8(&buf).map_err(|_| "eio")?;
    Ok(text.trim_end_matches(&['\n', '\r'][..]).to_string())
}

pub fn escape_inline(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    for ch in value.chars() {
        match ch {
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\t' => out.push_str("\\t"),
            '\r' => {}
            other => out.push(other),
        }
    }
    out
}

pub fn handle_kget(path: &str) -> String {
    match read_kernel_prop(path.trim()) {
        Ok(val) => format!("OK {}", escape_inline(&val)),
        Err(code) => format!("ERR {code}"),
    }
}

pub fn handle_kget_multi(arg: &str, typed: bool) -> String {
    let mut results = Vec::new();
    for path in arg.split('|').take(MAX_MULTI_PATHS) {
        results.push(match read_kernel_prop(path.trim()) {
            Ok(val) if typed => format!("+{}", escape_inline(&val)),
            Ok(val) => escape_inline(&val),
            Err("enoent") if typed => "-".to_string(),
            Err(_) if typed => "!".to_string(),
            Err(_) => String::new(),
        });
    }
    format!("OK {}", results.join("\t"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn typed_batch_distinguishes_missing_nodes_from_denied_paths() {
        assert_eq!(
            handle_kget_multi("/sys/scene_test_missing_node|/proc/self", true),
            "OK -\t!"
        );
    }
}
