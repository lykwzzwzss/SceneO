#!/system/bin/sh

port=$(getprop service.adb.tcp.port)
case "$port" in
    ''|*[!0-9]*) echo 0; return ;;
esac
if [ "${#port}" -gt 5 ] || [ "$port" -lt 1 ] || [ "$port" -gt 65535 ] ||
   [ "$(getprop init.svc.adbd)" != running ]; then
    echo 0
    return
fi

port_hex=$(printf '%04X' "$port")
awk -v port="$port_hex" '$2 ~ (":" port "$") && $4 == "0A" { found=1 }
    END { print found ? 1 : 0 }' /proc/net/tcp /proc/net/tcp6 2>/dev/null
