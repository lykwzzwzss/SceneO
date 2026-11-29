use std::env;
use std::fs;
use std::path::Path;
use std::process::Command;

fn fnv1a_update(hash: &mut u64, bytes: &[u8]) {
    for &b in bytes {
        *hash ^= u64::from(b);
        *hash = hash.wrapping_mul(0x100000001b3);
    }
}

fn main() {
    println!("cargo:rerun-if-changed=build.rs");
    println!("cargo:rerun-if-changed=Cargo.toml");
    println!("cargo:rerun-if-changed=Cargo.lock");
    println!("cargo:rerun-if-changed=.cargo/config.toml");
    println!("cargo:rerun-if-changed=src");
    println!("cargo:rerun-if-env-changed=RUSTFLAGS");
    println!("cargo:rerun-if-env-changed=CARGO_ENCODED_RUSTFLAGS");
    println!("cargo:rerun-if-env-changed=RUSTC");

    let mut hash: u64 = 0xcbf29ce484222325;

    for file in ["Cargo.toml", "Cargo.lock", ".cargo/config.toml"] {
        if let Ok(bytes) = fs::read(file) {
            fnv1a_update(&mut hash, file.as_bytes());
            fnv1a_update(&mut hash, &bytes);
        }
    }

    let mut src_files = Vec::new();
    if let Ok(entries) = fs::read_dir(Path::new("src")) {
        for entry in entries.flatten() {
            let path = entry.path();
            if path.extension().and_then(|s| s.to_str()) == Some("rs") {
                src_files.push(path);
            }
        }
    }
    src_files.sort();
    for path in src_files {
        println!("cargo:rerun-if-changed={}", path.display());
        if let Ok(bytes) = fs::read(&path) {
            fnv1a_update(&mut hash, path.to_string_lossy().as_bytes());
            fnv1a_update(&mut hash, &bytes);
        }
    }

    for key in [
        "CARGO_PKG_VERSION",
        "TARGET",
        "PROFILE",
        "RUSTFLAGS",
        "CARGO_ENCODED_RUSTFLAGS",
    ] {
        if let Ok(val) = env::var(key) {
            fnv1a_update(&mut hash, key.as_bytes());
            fnv1a_update(&mut hash, val.as_bytes());
        }
    }

    let rustc = env::var("RUSTC").unwrap_or_else(|_| "rustc".to_string());
    if let Ok(out) = Command::new(rustc).arg("--version").output() {
        fnv1a_update(&mut hash, &out.stdout);
    }

    let pkg_ver = env::var("CARGO_PKG_VERSION").unwrap_or_else(|_| "0.1.0".to_string());
    let build_id = format!("{pkg_ver}-{hash:016x}");
    println!("cargo:rustc-env=SCENE_BUILD_ID={build_id}");
}
