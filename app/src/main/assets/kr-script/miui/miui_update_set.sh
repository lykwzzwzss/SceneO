file="/system/etc/hosts"

if [[ "$MAGISK_PATH" != "" ]]; then
    # Magisk 替换

    if [[ ! -f "$MAGISK_PATH$file" ]]; then
        mkdir -p "$MAGISK_PATH/system/etc" || { echo '创建Magisk目录失败，已中止'; exit 1; }
        cp "$file" "$MAGISK_PATH$file" || { echo '复制hosts到Magisk模块失败，已中止'; exit 1; }
    fi

    if [[ $state == 1 ]]; then
        # 恢复更新 移除规则
        $BUSYBOX sed -i '/127.0.0.1\ \ \ \ \ \ \ update.miui.com/'d "$MAGISK_PATH$file" || { echo '修改hosts失败，已中止'; exit 1; }
    else
        # 屏蔽更新 添加规则
        echo '127.0.0.1        update.miui.com' >> "$MAGISK_PATH$file" || { echo '修改hosts失败，已中止'; exit 1; }
    fi
    pm clear com.android.updater 2> /dev/null

    echo '此操作需要重启手机方可生效！'
else
    # 非 Magisk 替换

    source ./kr-script/common/mount.sh
    mount_all

    echo '屏蔽MIUI在线更新下载地址(需要解锁System分区)...'

    path="/system/etc/hosts"
    if [ ! -r "$path" ]; then
        echo "无法读取 $path，已中止"
        exit 1
    fi

    tmp="/cache/hosts.$$"
    if ! $BUSYBOX sed '/127.0.0.1\ \ \ \ \ \ \ update.miui.com/'d "$path" > "$tmp" || [ ! -s "$tmp" ]; then
        rm -f "$tmp"
        echo "读取或处理 $path 失败，已中止（未覆盖原文件）"
        exit 1
    fi

    if [[ ! $state = 1 ]]; then
        if ! echo '127.0.0.1        update.miui.com' >> "$tmp"; then
            rm -f "$tmp"
            echo '写入临时hosts失败，已中止（未覆盖原文件）'
            exit 1
        fi
        pm clear com.android.updater 2> /dev/null
        echo '已添加“127.0.0.1        update.miui.com”到hosts'
    fi;

    if ! cp "$tmp" "$path"; then
        rm -f "$tmp"
        echo "写入 $path 失败，已中止"
        exit 1
    fi
    chmod 0755 "$path"
    rm -f "$tmp"
    sync

    echo '可能需要重启手机才会生效！'
fi

