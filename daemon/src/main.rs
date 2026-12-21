mod charge;
mod config;
mod ipc;
mod kprop;
mod sampler;
mod scheduler;
mod sys;
mod watchdog;

use std::env;
use std::fs;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

use config::{
    ensure_runtime_dirs, read_lifecycle_staged, DaemonConfig, BOOT_MARK_PATH, BUILD_ID,
    LEGACY_CHARGE_STATE_PATH, LOCK_PATH, PID_PATH,
};
use ipc::SharedState;

#[used]
static EMBEDDED_BUILD_ID: &str = concat!("SCENE_DAEMON_BUILD_ID=", env!("SCENE_BUILD_ID"), "\0");

fn main() {
    let args: Vec<String> = env::args().collect();
    let cmd = args.get(1).map(|s| s.as_str()).unwrap_or("--help");
    let staged_flag = args.iter().any(|a| a == "--staged");
    let boot_script_flag = args.iter().any(|a| a == "--boot-script");

    match cmd {
        "--version" => {
            println!("{BUILD_ID}");
            std::process::exit(0);
        }
        "--ping" => match ipc::send_cli_command("PING") {
            Ok(reply) => {
                println!("{reply}");
                std::process::exit(0);
            }
            Err(e) => {
                eprintln!("{e}");
                std::process::exit(1);
            }
        },
        "--status" => match ipc::send_cli_command("STATUS") {
            Ok(reply) => {
                println!("{reply}");
                std::process::exit(0);
            }
            Err(e) => {
                eprintln!("{e}");
                std::process::exit(1);
            }
        },
        "--reload" => match ipc::send_cli_command("RELOAD") {
            Ok(reply) => {
                println!("{reply}");
                std::process::exit(0);
            }
            Err(e) => {
                eprintln!("{e}");
                std::process::exit(1);
            }
        },
        "--drain-charge" => match ipc::send_cli_command("DRAIN_CHARGE") {
            Ok(reply) => {
                println!("{reply}");
                std::process::exit(0);
            }
            Err(e) => {
                eprintln!("{e}");
                std::process::exit(1);
            }
        },
        "--drain-power" => match ipc::send_cli_command("DRAIN_POWER") {
            Ok(reply) => {
                println!("{reply}");
                std::process::exit(0);
            }
            Err(e) => {
                eprintln!("{e}");
                std::process::exit(1);
            }
        },
        "--clear-charge" => match ipc::send_cli_command("CLEAR_CHARGE") {
            Ok(reply) => {
                println!("{reply}");
                std::process::exit(0);
            }
            Err(e) => {
                eprintln!("{e}");
                std::process::exit(1);
            }
        },
        "--clear-power" => match ipc::send_cli_command("CLEAR_POWER") {
            Ok(reply) => {
                println!("{reply}");
                std::process::exit(0);
            }
            Err(e) => {
                eprintln!("{e}");
                std::process::exit(1);
            }
        },
        "--charge-pause" => match ipc::send_cli_command("CHARGE_PAUSE") {
            Ok(reply) => {
                println!("{reply}");
                std::process::exit(0);
            }
            Err(e) => {
                eprintln!("{e}");
                std::process::exit(1);
            }
        },
        "--charge-resume" => match ipc::send_cli_command("CHARGE_RESUME") {
            Ok(reply) => {
                println!("{reply}");
                std::process::exit(0);
            }
            Err(e) => {
                eprintln!("{e}");
                std::process::exit(1);
            }
        },
        "--kget" => {
            let path = args.get(2).map(|s| s.as_str()).unwrap_or("");
            match ipc::send_cli_command(&format!("KGET {path}")) {
                Ok(reply) => {
                    println!("{reply}");
                    std::process::exit(0);
                }
                Err(e) => {
                    eprintln!("{e}");
                    std::process::exit(1);
                }
            }
        }
        "--set-mode" => {
            let mode = args.get(2).map(|s| s.as_str()).unwrap_or("");
            let pkg = args.get(3).map(|s| s.as_str()).unwrap_or("");
            let seq = args.get(4).map(|s| s.as_str()).unwrap_or("");
            let cmd = match (pkg.is_empty(), seq.is_empty()) {
                (true, _) => format!("SET_MODE {mode}"),
                (false, true) => format!("SET_MODE {mode} {pkg}"),
                (false, false) => format!("SET_MODE {mode} {pkg} {seq}"),
            };
            match ipc::send_cli_command(&cmd) {
                Ok(reply) => {
                    println!("{reply}");
                    std::process::exit(0);
                }
                Err(e) => {
                    eprintln!("{e}");
                    std::process::exit(1);
                }
            }
        }
        "--set-top-app" => {
            let pkg = args.get(2).map(|s| s.as_str()).unwrap_or("");
            match ipc::send_cli_command(&format!("SET_TOP_APP {pkg}")) {
                Ok(reply) => {
                    println!("{reply}");
                    std::process::exit(0);
                }
                Err(e) => {
                    eprintln!("{e}");
                    std::process::exit(1);
                }
            }
        }
        "--stop" => stop_daemon(),
        "--is-stopped" => {
            if let Some(_lock) = sys::acquire_lock(LOCK_PATH) {
                if recovery_complete() {
                    println!("STOPPED");
                    return;
                }
            }
            std::process::exit(1);
        }
        "--commit" => {
            let caps = args.get(2).map(|s| s.as_str()).unwrap_or("");
            let cmd = if caps.is_empty() {
                "COMMIT".to_string()
            } else {
                format!("COMMIT {caps}")
            };
            match ipc::send_cli_command(&cmd) {
                Ok(reply) => {
                    println!("{reply}");
                    std::process::exit(0);
                }
                Err(e) => {
                    eprintln!("{e}");
                    std::process::exit(1);
                }
            }
        }
        "--daemon" => {
            ensure_runtime_dirs();
            if let Err(e) = sys::daemonize() {
                eprintln!("daemonize failed: {e}");
                std::process::exit(1);
            }
            run_supervisor(staged_flag, boot_script_flag);
        }
        "--recover-supervisor" => {
            // The old worker holds the lock until it exits. Respect App shutdown or migration.
            for _ in 0..20 {
                if !lifecycle_allows_recovery() {
                    return;
                }
                if let Some(lock) = sys::acquire_lock(LOCK_PATH) {
                    drop(lock);
                    run_supervisor(false, false);
                    return;
                }
                thread::sleep(Duration::from_millis(100));
            }
            sys::log_line("supervisor: replacement could not acquire the daemon lock");
        }
        "--worker" => {
            ensure_runtime_dirs();
            sys::install_signal_handlers();
            let Some(_lock) = sys::acquire_lock(LOCK_PATH) else {
                std::process::exit(1)
            };
            std::process::exit(run_worker(
                staged_flag || read_lifecycle_staged(),
                false,
                None,
            ));
        }
        _ => {
            // cargo 包名/产物名与部署名一致（均为 scene_daemon），避免两套写法互相混淆。
            println!("scene_daemon [--version|--daemon|--worker|--staged|--ping|--status|--reload|--commit|--stop|--is-stopped|--drain-charge|--drain-power|--charge-pause|--charge-resume|--kget|--set-mode|--set-top-app]");
        }
    }
}

fn stop_daemon() {
    // Only the lock proves both the supervisor and its worker have stopped.
    // Never signal an unverified PID from a persisted file.
    let initial_lock = sys::acquire_lock(LOCK_PATH);
    if initial_lock.is_none() {
        let _ = ipc::send_cli_command("STOP");
    }
    let deadline = std::time::Instant::now() + Duration::from_secs(8);
    let mut lock = initial_lock;
    let mut ticks = 0u32;
    while lock.is_none() && std::time::Instant::now() < deadline {
        thread::sleep(Duration::from_millis(100));
        lock = sys::acquire_lock(LOCK_PATH);
        // supervisor 重启 worker 期间，一次 STOP 可能落到刚退出的 worker 上而丢失。
        // 等待锁的同时定期重发，保证最终一定有一次被活着的 worker 收到。
        ticks += 1;
        if lock.is_none() && ticks.is_multiple_of(5) {
            let _ = ipc::send_cli_command("STOP");
        }
    }
    let Some(_lock) = lock else {
        eprintln!("ERR stop timeout");
        std::process::exit(1);
    };
    let current_ok = charge::Controller::load().restore_defaults();
    let legacy_ok = if std::path::Path::new(LEGACY_CHARGE_STATE_PATH).exists() {
        charge::Controller::load_from(LEGACY_CHARGE_STATE_PATH).restore_defaults()
    } else {
        true
    };
    if !current_ok || !legacy_ok || !recovery_complete() {
        eprintln!("ERR charging restoration failed");
        std::process::exit(1);
    }
    let _ = fs::remove_file(PID_PATH);
    println!("OK");
}

fn recovery_complete() -> bool {
    [config::CHARGE_STATE_PATH, LEGACY_CHARGE_STATE_PATH]
        .iter()
        .all(|path| match fs::symlink_metadata(path) {
            Ok(meta) => meta.is_file() && meta.len() == 0,
            Err(error) => error.kind() == std::io::ErrorKind::NotFound,
        })
}

fn write_boot_verified_marker() {
    let boot_id = fs::read_to_string("/proc/sys/kernel/random/boot_id")
        .map(|s| s.trim().to_string())
        .unwrap_or_default();
    if boot_id.is_empty() {
        return;
    }
    let tmp = format!("{BOOT_MARK_PATH}.tmp");
    let content = format!("boot_id={boot_id}\nbuild_id={BUILD_ID}\n");
    if fs::write(&tmp, content).is_ok() {
        let _ = fs::rename(&tmp, BOOT_MARK_PATH);
    }
}

fn run_supervisor(mut staged_flag: bool, boot_script_flag: bool) {
    sys::install_signal_handlers();
    let Some(_lock_file) = sys::acquire_lock(LOCK_PATH) else {
        sys::log_line("supervisor: already running, exiting");
        return;
    };

    let sup_pid = unsafe { sys::getpid() };
    let _ = fs::write(PID_PATH, format!("{sup_pid}\n"));
    sys::log_line(&format!(
        "supervisor: started pid={sup_pid} build={BUILD_ID}"
    ));

    let mut backoff_secs: u64 = 1;

    while !sys::stop_requested() {
        let worker_staged = staged_flag || read_lifecycle_staged();
        staged_flag = false;
        let child = unsafe { sys::fork() };
        if child < 0 {
            sys::log_line("supervisor: fork worker failed");
            thread::sleep(Duration::from_secs(5));
            continue;
        }
        if child == 0 {
            // Keep the inherited flock until the worker exits, even if the supervisor dies.
            std::process::exit(run_worker(worker_staged, boot_script_flag, Some(sup_pid)));
        }
        sys::log_line(&format!("supervisor: spawned worker pid={child}"));
        let mut status: i32 = 0;
        let mut reaped = false;
        loop {
            if sys::stop_requested() {
                unsafe { sys::kill(child, sys::SIGTERM) };
                loop {
                    if unsafe { sys::waitpid(child, &mut status, 0) } >= 0
                        || std::io::Error::last_os_error().kind() != std::io::ErrorKind::Interrupted
                    {
                        reaped = true;
                        break;
                    }
                }
                break;
            }
            let waited = unsafe { sys::waitpid(child, &mut status, sys::WNOHANG) };
            if waited == child {
                reaped = true;
                break;
            }
            if waited < 0 {
                let error = std::io::Error::last_os_error();
                if error.kind() == std::io::ErrorKind::Interrupted {
                    continue;
                }
                sys::log_line(&format!("supervisor: waitpid failed: {error}"));
                break;
            }
            thread::sleep(Duration::from_millis(500));
        }

        if sys::stop_requested() {
            break;
        }

        // Exit code 0 means worker received graceful STOP via IPC; supervisor should exit too.
        // waitpid 失败时 status 仍是初始值 0，不能把它当成正常退出而让 supervisor 直接消失。
        let exited_cleanly =
            reaped && (status & 0x7f) == 0 && matches!((status >> 8) & 0xff, 0 | 2);
        if exited_cleanly {
            sys::log_line("supervisor: worker stopped gracefully, exiting");
            break;
        }

        sys::log_line(&format!(
            "supervisor: worker exited (status={status}), restarting in {backoff_secs}s"
        ));
        for _ in 0..backoff_secs {
            if sys::stop_requested() {
                break;
            }
            thread::sleep(Duration::from_secs(1));
        }
        backoff_secs = (backoff_secs * 2).min(30);
    }

    let _ = fs::remove_file(PID_PATH);
    sys::log_line("supervisor: exiting cleanly");
}

fn lifecycle_allows_recovery() -> bool {
    fs::read_to_string(config::LIFECYCLE_PATH).is_ok_and(|text| {
        text.lines().any(|line| line == "disabled=0")
            && text.lines().any(|line| line == "stage=committed")
    })
}

fn run_worker(staged: bool, boot_script: bool, supervisor_pid: Option<i32>) -> i32 {
    let worker_pid = unsafe { sys::getpid() };
    let state = Arc::new(Mutex::new(SharedState::new(
        DaemonConfig::load(),
        worker_pid,
        staged,
    )));
    let hardware = Arc::new(Mutex::new(charge::Controller::load()));
    let ipc_thread = match ipc::start_ipc_server(Arc::clone(&state), Arc::clone(&hardware)) {
        Ok(thread) => thread,
        Err(error) => {
            sys::log_line(&format!("ipc: {error}"));
            return 1;
        }
    };
    if boot_script && !staged {
        write_boot_verified_marker();
    }
    let charge_thread = charge::start_charge_thread(Arc::clone(&state), hardware);
    let sampler_thread = sampler::start_sampler_thread(Arc::clone(&state));
    let scheduler_thread = scheduler::start_scheduler_thread(Arc::clone(&state));
    let supervisor_lost = watchdog::run_watchdog_loop(state, supervisor_pid);
    sys::request_stop();
    let restored = charge_thread.join().unwrap_or(false);
    let _ = ipc_thread.join();
    // 调度线程可能正卡在旧模式的 powercfg.sh 里。不等它退出就拉起新引擎，
    // 会让两个脚本并发写同一批 freq 节点，最终状态取决于谁后写。
    let _ = scheduler_thread.join();
    let _ = sampler_thread.join();
    if restored && supervisor_lost && !staged && lifecycle_allows_recovery() {
        let result = env::current_exe().and_then(|exe| {
            std::process::Command::new(exe)
                .arg("--recover-supervisor")
                .spawn()
        });
        if let Err(error) = result {
            sys::log_line(&format!("supervisor: recovery launch failed: {error}"));
        }
    }
    if restored {
        0
    } else {
        2
    }
}
