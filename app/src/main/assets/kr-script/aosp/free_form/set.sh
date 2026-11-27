#!/system/bin/sh

case "$state" in 0|1) ;; *) return 1 ;; esac
if settings put global enable_freeform_support "$state" &&
   [ "$(settings get global enable_freeform_support)" = "$state" ]; then
    echo '自由窗口设置已保存，重新打开最近任务后查看'
else
    echo '自由窗口设置未生效' >&2
    return 1
fi
