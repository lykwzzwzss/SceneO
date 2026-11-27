#!/system/bin/sh

swapfile=/data/swapfile
loop_prop=vtools.swap.loop

fail() {
    printf '%s\n' "$1"
    exit 1
}

loop=$(getprop "$loop_prop")
loop_row() {
    [ -n "$1" ] && printf '%s\n' "$2" | awk -v name="${1##*/}" '
        $1 == "/dev/" name || $1 == "/dev/block/" name {print $1, $5; exit}'
}

owns_loop() {
    case "$loop" in /dev/block/loop[0-9]*|/dev/loop[0-9]*) ;; *) return 1 ;; esac
    case "${loop##*/loop}" in ''|*[!0-9]*) return 1 ;; esac
    losetup "$loop" 2>/dev/null | grep -Eq '[ (]/data/swapfile[ )]*$'
}

swaps=$(cat /proc/swaps) || fail FAILED
direct_priority=$(printf '%s\n' "$swaps" | awk '$1 == "/data/swapfile" || $1 == "/swapfile" {print $5; exit}')
loop_priority=
active_loop=$(loop_row "$loop" "$swaps")
if owns_loop; then
    loop_priority=${active_loop#* }
elif [ -n "$active_loop" ]; then
    fail LOOP
fi

case "$1" in
    create)
        case "$2" in ''|0|*[!0-9]*) fail INVALID ;; esac
        [ -z "$direct_priority$loop_priority" ] || fail ACTIVE
        if owns_loop; then losetup -d "$loop" >/dev/null 2>&1 || fail LOOP; fi
        umask 077
        temp=$(mktemp "${swapfile}.XXXXXX") || fail FAILED
        trap 'rm -f "$temp"' EXIT
        dd if=/dev/zero of="$temp" bs=1048576 count="$2" >/dev/null 2>&1 &&
            mv -f "$temp" "$swapfile" || fail FAILED
        ;;
    disable_swap|delete)
        if [ -n "$direct_priority" ]; then
            active_path=$(printf '%s\n' "$swaps" | awk '$1 == "/data/swapfile" || $1 == "/swapfile" {print $1; exit}')
            swapoff "$active_path" >/dev/null 2>&1 || fail FAILED
        fi
        if [ -n "$loop_priority" ]; then swapoff "${active_loop%% *}" >/dev/null 2>&1 || fail FAILED; fi
        swaps=$(cat /proc/swaps) || fail FAILED
        [ -z "$(loop_row "$loop" "$swaps")" ] || fail FAILED
        printf '%s\n' "$swaps" | awk '
            $1 == "/data/swapfile" || $1 == "/swapfile" {active=1}
            END {exit active}' || fail FAILED
        if owns_loop; then losetup -d "$loop" >/dev/null 2>&1 || fail LOOP; fi
        setprop "$loop_prop" "" >/dev/null 2>&1
        [ "$1" != delete ] || rm -f "$swapfile" || fail FAILED
        ;;
    enable_swap)
        [ -f "$swapfile" ] || fail MISSING
        case "$2:$3" in 0:-2|0:0|0:5|1:-2|1:0|1:5) ;; *) fail INVALID ;; esac
        zram_priority=$(printf '%s\n' "$swaps" | awk '$1 ~ /\/zram[0-9]+$/ && (!found || $5 > max) {max=$5; found=1} END { if (found) print max }')
        priority=$3
        case "$priority" in
            0)
                if [ -n "$zram_priority" ]; then
                    [ "$zram_priority" -ge 0 ] || fail PRIORITY
                    priority=$zram_priority
                fi
                ;;
            5)
                if [ -n "$zram_priority" ] && [ "$zram_priority" -ge 5 ]; then
                    [ "$zram_priority" -lt 32767 ] || fail PRIORITY
                    priority=$((zram_priority + 1))
                fi
                ;;
        esac
        priority_matches() {
            [ -n "$1" ] || return 1
            if [ "$priority" -ge 0 ]; then
                [ "$1" = "$priority" ]
            else
                [ -z "$zram_priority" ] || [ "$1" -lt "$zram_priority" ]
            fi
        }
        if [ -n "$direct_priority$loop_priority" ]; then
            if { [ "$2" = 0 ] && priority_matches "$direct_priority"; } ||
                { [ "$2" = 1 ] && priority_matches "$loop_priority"; }; then
                printf '%s\n' OK
                exit 0
            fi
            fail ACTIVE
        fi

        target=$swapfile
        attached=0
        if [ "$2" = 1 ]; then
            if ! owns_loop; then
                loop=$(losetup -f 2>/dev/null) || fail LOOP
                [ -b "$loop" ] || fail LOOP
                losetup "$loop" "$swapfile" >/dev/null 2>&1 || fail LOOP
                attached=1
            fi
            if ! setprop "$loop_prop" "$loop" >/dev/null 2>&1; then
                [ "$attached" = 0 ] || losetup -d "$loop" >/dev/null 2>&1
                fail LOOP
            fi
            target=$loop
        elif owns_loop; then
            losetup -d "$loop" >/dev/null 2>&1 || fail LOOP
            setprop "$loop_prop" "" >/dev/null 2>&1
        fi

        if ! { mkswap "$target" && {
            if [ "$priority" -ge 0 ]; then swapon -p "$priority" "$target"; else swapon "$target"; fi
        }; } >/dev/null 2>&1; then
            if [ "$attached" = 1 ] && losetup -d "$loop" >/dev/null 2>&1; then
                setprop "$loop_prop" "" >/dev/null 2>&1
            fi
            fail FAILED
        fi
        swaps=$(cat /proc/swaps) || fail FAILED
        if [ "$2" = 1 ]; then
            active_loop=$(loop_row "$loop" "$swaps")
            actual=${active_loop#* }
        else
            actual=$(printf '%s\n' "$swaps" | awk '$1 == "/data/swapfile" || $1 == "/swapfile" {print $5; exit}')
        fi
        if ! priority_matches "$actual"; then
            swapoff "$target" >/dev/null 2>&1 || fail FAILED
            if [ "$attached" = 1 ] && losetup -d "$loop" >/dev/null 2>&1; then
                setprop "$loop_prop" "" >/dev/null 2>&1
            fi
            fail PRIORITY
        fi
        ;;
    *) fail INVALID ;;
esac

printf '%s\n' OK
