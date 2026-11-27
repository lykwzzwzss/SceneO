case "$state" in
  0) mode=auto ;;
  1) mode=no ;;
  2) mode=yes ;;
  *) echo '无效的夜间模式' >&2; return 1 ;;
esac
if ! cmd uimode night "$mode" >/dev/null ||
   [ "$(cmd uimode night)" != "Night mode: $mode" ]; then
  echo '没有确认夜间模式切换成功' >&2
  return 1
fi
echo '已切换夜间模式'
if [[ $hotreboot = "1" ]]; then
  echo '3秒后自动重启'
  sync
  sleep 3
  reboot
fi
