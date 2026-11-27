#!/system/bin/sh

set_portal_setting() {
    settings put global "$1" "$2" &&
        [ "$(settings get global "$1")" = "$2" ]
}

case "$state" in
    default)
        for key in captive_portal_server captive_portal_http_url captive_portal_https_url \
                   captive_portal_use_https captive_portal_mode captive_portal_detection_enabled; do
            if ! settings delete global "$key" >/dev/null ||
               [ "$(settings get global "$key")" != null ]; then
                echo "网络验证配置未完全还原：$key" >&2
                return 1
            fi
        done
        ;;
    disable)
        if ! set_portal_setting captive_portal_mode 0; then
            echo '未能关闭网络验证' >&2
            return 1
        fi
        ;;
    miui|google)
        case "$state" in
            miui) host=connect.rom.miui.com ;;
            google) host=www.google.cn ;;
        esac
        if ! { set_portal_setting captive_portal_https_url "https://$host/generate_204" &&
               set_portal_setting captive_portal_http_url "http://$host/generate_204" &&
               set_portal_setting captive_portal_server "$host" &&
               set_portal_setting captive_portal_use_https 1 &&
               set_portal_setting captive_portal_detection_enabled 1 &&
               set_portal_setting captive_portal_mode 1; }; then
            echo '网络验证配置未完整保存' >&2
            return 1
        fi
        ;;
    *) echo '不支持的网络验证选项' >&2; return 1 ;;
esac
echo '已保存网络验证设置，系统会在下次验证网络时应用'
