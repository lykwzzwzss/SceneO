#!/system/bin/sh

#[dalvik.vm.boot-dex2oat-threads]: [8]
#[dalvik.vm.dex2oat-threads]: [4]
#[dalvik.vm.image-dex2oat-threads]: [4]
#[ro.sys.fw.dex2oat_thread_count]: [4]

filepath=""
if [[ -n "$MAGISK_PATH" ]];
then
    filepath="${MAGISK_PATH}/system.prop"
    echo "你已安装Magisk，本次修改将通过操作进行"
    echo 'Step1.挂载System为读写（跳过）...'
    if [ ! -f "$filepath" ]; then
        mkdir -p "$MAGISK_PATH" && touch "$filepath" || { echo "无法创建 $filepath，已中止"; exit 1; }
    fi
else
    filepath="/system/build.prop"

    echo 'Step1.挂载System为读写...'

    source ./kr-script/common/mount.sh
    mount_all

    if [ ! -r "$filepath" ]; then
        echo "无法读取 $filepath，已中止"
        exit 1
    fi

    if [[ ! -e "/system/build.prop.bak" ]]; then
        cp /system/build.prop /system/build.prop.bak && chmod 0755 /system/build.prop.bak
    fi;
fi;

tmp="/data/build.prop.$$"
echo 'Step2.移除已有配置'
if [ -s "$filepath" ]; then
    if ! $BUSYBOX sed '/dalvik.vm.boot-dex2oat-threads=.*/'d "$filepath" > "$tmp" || \
       ! $BUSYBOX sed -i '/dalvik.vm.dex2oat-threads=.*/'d "$tmp" || \
       ! $BUSYBOX sed -i '/dalvik.vm.image-dex2oat-threads=.*/'d "$tmp" || \
       ! $BUSYBOX sed -i '/ro.sys.fw.dex2oat_thread_count=.*/'d "$tmp"; then
        rm -f "$tmp"
        echo "读取或处理 $filepath 失败，已中止（未覆盖原文件）"
        exit 1
    fi
    if [ -z "$MAGISK_PATH" ] && [ ! -s "$tmp" ]; then
        rm -f "$tmp"
        echo "生成内容为空，已中止（未覆盖 $filepath）"
        exit 1
    fi
else
    : > "$tmp" || { echo '创建临时文件失败，已中止'; exit 1; }
fi


echo 'Step2.更新配置'
if [[ -n $boot ]]; then
    { echo "dalvik.vm.boot-dex2oat-threads=$boot" >> "$tmp" && \
      echo "ro.sys.fw.dex2oat_thread_count=$boot" >> "$tmp"; } || { rm -f "$tmp"; echo '写入临时配置失败，已中止'; exit 1; }
    setprop dalvik.vm.boot-dex2oat-threads "$boot" 2> /dev/null
    setprop ro.sys.fw.dex2oat_thread_count "$boot" 2> /dev/null
fi;

if [[ -n $dex2oat ]]; then
    echo "dalvik.vm.dex2oat-threads=$dex2oat" >> "$tmp" || { rm -f "$tmp"; echo '写入临时配置失败，已中止'; exit 1; }
    setprop dalvik.vm.dex2oat-threads "$dex2oat" 2> /dev/null
fi;

if [[ -n $image ]]; then
    echo "dalvik.vm.image-dex2oat-threads=$image" >> "$tmp" || { rm -f "$tmp"; echo '写入临时配置失败，已中止'; exit 1; }
    setprop dalvik.vm.image-dex2oat-threads "$image" 2> /dev/null
fi;

echo 'Step3.写入文件'
if ! cp "$tmp" "$filepath"; then
    rm -f "$tmp"
    echo "写入 $filepath 失败，已中止"
    exit 1
fi
chmod 0755 "$filepath"
rm -f "$tmp"
sync

echo '操作完成...'
echo '现在，请重启手机使修改生效！'
