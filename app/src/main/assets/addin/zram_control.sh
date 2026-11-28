#!/system/bin/sh

node=/sys/block/zram0
device=/dev/block/zram0
requested_size=$1
requested_algorithm=$2

fail() {
    printf '%s\n' "$1"
    exit 1
}

case "$(getprop mmd.zram.enabled)" in true|1) fail MMD ;; esac
[ "$(getprop init.svc.mmd)" != running ] || fail MMD
[ -b "$device" ] || device=/dev/zram0
[ -b "$device" ] && [ -r "$node/disksize" ] && [ -e "$node/reset" ] || fail UNSUPPORTED
case "$requested_size" in ''|*[!0-9]*) fail INVALID ;; esac
case "$requested_algorithm" in *[!A-Za-z0-9_-]*) fail INVALID ;; esac

old_size=$(cat "$node/disksize") || fail FAILED_UNCHANGED
case "$old_size" in ''|*[!0-9]*) fail FAILED_UNCHANGED ;; esac
algorithms=$(cat "$node/comp_algorithm") || fail FAILED_UNCHANGED
old_algorithm=$(printf '%s\n' "$algorithms" | sed -n 's/.*\[\([^]]*\)\].*/\1/p')
[ -n "$old_algorithm" ] || fail FAILED_UNCHANGED
requested_algorithm=${requested_algorithm:-$old_algorithm}
case " $(printf '%s' "$algorithms" | tr -d '[]') " in
    *" $requested_algorithm "*) ;;
    *) fail INVALID ;;
esac

active_priority() {
    awk '$1 ~ /\/zram0$/ { print $5; exit }' /proc/swaps
}

old_priority=$(active_priority) || fail FAILED_UNCHANGED
if [ "$requested_size" = "$old_size" ] && {
    [ "$requested_size" = 0 ] ||
    { [ "$requested_algorithm" = "$old_algorithm" ] && [ -n "$old_priority" ]; }
}; then
    printf '%s\n' OK
    exit 0
fi

# The backing device can be owned by the system; resetting zram would detach it.
# Allow disabling ZRAM (requested_size = 0) since the user explicitly wants it off.
if [ "$requested_size" != 0 ] && [ -e "$node/backing_dev" ]; then
    backing=$(cat "$node/backing_dev") || fail FAILED_UNCHANGED
    [ "$backing" = none ] || fail BACKING
fi

stop_swap() {
    priority=$(active_priority) || return 1
    [ -z "$priority" ] || swapoff "$device" || return 1
    priority=$(active_priority) && [ -z "$priority" ]
}

start_swap() {
    priority=$1
    mkswap "$device" || return 1
    if [ -n "$priority" ] && [ "$priority" -ge 0 ]; then
        swapon -p "$priority" "$device" || return 1
    else
        swapon "$device" || return 1
    fi
    active=$(active_priority) && [ -n "$active" ] || return 1
    [ -z "$priority" ] || [ "$priority" -lt 0 ] || [ "$active" = "$priority" ]
}

configure() {
    size=$1
    algorithm=$2
    [ "$(cat "$node/disksize")" = 0 ] || return 1
    [ "$size" != 0 ] || return 0
    printf '%s\n' "$algorithm" > "$node/comp_algorithm" || return 1
    case "$(cat "$node/comp_algorithm")" in
        *"[$algorithm]"*) ;;
        *) return 1 ;;
    esac
    printf '%s\n' "$size" > "$node/disksize" &&
        [ "$(cat "$node/disksize")" = "$size" ]
}

if [ -n "$old_priority" ]; then
    swapoff "$device" >/dev/null 2>&1 || fail FAILED_UNCHANGED
    remaining=$(active_priority) || fail FAILED_RECOVERY
    [ -z "$remaining" ] || fail FAILED_UNCHANGED
fi
if ! { printf '1\n' > "$node/reset"; } 2>/dev/null; then
    # A failed reset leaves the original swap header in place.
    if [ -z "$old_priority" ]; then fail FAILED_UNCHANGED; fi
    if [ "$old_priority" -ge 0 ]; then
        swapon -p "$old_priority" "$device" >/dev/null 2>&1 || fail FAILED_RECOVERY
    else
        swapon "$device" >/dev/null 2>&1 || fail FAILED_RECOVERY
    fi
    restored=$(active_priority)
    [ -n "$restored" ] && { [ "$old_priority" -lt 0 ] || [ "$restored" = "$old_priority" ]; } ||
        fail FAILED_RECOVERY
    fail FAILED_RESTORED
fi

if { configure "$requested_size" "$requested_algorithm" &&
    { [ "$requested_size" = 0 ] || start_swap "$old_priority"; }; } >/dev/null 2>&1; then
    printf '%s\n' OK
    exit 0
fi

if { stop_swap && printf '1\n' > "$node/reset" && configure "$old_size" "$old_algorithm" &&
    { [ -z "$old_priority" ] || start_swap "$old_priority"; }; } >/dev/null 2>&1; then
    fail FAILED_RESTORED
fi
fail FAILED_RECOVERY
