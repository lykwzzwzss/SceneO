root=/data/adb/scene_daemon
conf="$root/config/lifecycle.conf"
bin="$root/bin/scene_daemon"

boot_allowed() {
    [ -f "$conf" ] &&
        grep -Fxq 'disabled=0' "$conf" &&
        grep -Fxq 'autostart=1' "$conf" &&
        grep -Fxq 'stage=committed' "$conf" &&
        [ -x "$bin" ]
}

log_boot() {
    printf '[%s] module boot: %s\n' "$(date +%s)" "$1" >> "$root/run/daemon.log"
}

boot_allowed || exit 0
for attempt in $(seq 1 120); do
    [ "$(getprop sys.boot_completed)" = 1 ] && break
    sleep 2
done
if [ "$(getprop sys.boot_completed)" != 1 ]; then
    log_boot 'Android did not finish booting'
    exit 1
fi

for attempt in 1 2 3; do
    boot_allowed || exit 0
    status=$("$bin" --status 2>/dev/null)
    case "$status" in OK\ *' staged=0 '*) exit 0 ;; esac
    "$bin" --daemon --boot-script
    for check in 1 2 3 4; do
        sleep 1
        boot_allowed || exit 0
        status=$("$bin" --status 2>/dev/null)
        case "$status" in OK\ *' staged=0 '*) exit 0 ;; esac
    done
done

log_boot 'daemon did not become ready after three attempts'
exit 1
