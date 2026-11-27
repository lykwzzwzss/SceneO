#!/system/bin/sh

# 默认通常是 5555，但为了保持相对安全，改了个别的
port="33445"

case "$state" in
    1) requested_port=$port ;;
    0) requested_port=-1 ;;
    *) echo '无效的调试状态' >&2; return 1 ;;
esac

if ! setprop service.adb.tcp.port "$requested_port" || ! stop adbd || ! start adbd; then
    echo '无法更新远程调试服务' >&2
    return 1
fi

attempt=0
while [ "$attempt" -lt 4 ]; do
    current_port=$(getprop service.adb.tcp.port)
    running=$(getprop init.svc.adbd)
    if [ "$current_port" = "$requested_port" ] && [ "$running" = running ] &&
       [ "$(run adb_remote_get.sh)" = "$state" ]; then
        break
    fi
    attempt=$((attempt + 1))
    sleep 1
done
if [ "$attempt" -eq 4 ]; then
    echo '没有确认远程调试切换成功' >&2
    return 1
fi
if [ "$state" = 0 ]; then
    echo '远程调试服务已停止'
    return 0
fi

ip=""
for iface in wlan0 eth0; do
    ip=$(ip -4 addr show "$iface" 2>/dev/null | awk '/inet /{print $2}' | cut -d/ -f1 | head -n 1)
    if [[ -n "$ip" ]]; then break; fi
    ip=$(ifconfig "$iface" 2>/dev/null | awk '/inet addr:/{split($2,a,":"); print a[2]; exit} /inet /{print $2; exit}')
    if [[ -n "$ip" ]]; then break; fi
done

echo "在连接了和手机相同网络(局域网)的电脑上"
echo '通过下面的命令'
echo ''

if [[ -n "$ip" ]]
then
    echo "adb connect $ip:$port"
else
    echo "adb connect 手机IP:$port"
fi

echo '来连接手机'
