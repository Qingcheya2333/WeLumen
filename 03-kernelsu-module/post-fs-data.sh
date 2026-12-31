#!/system/bin/sh
# WeLumen — KernelSU 模块安装脚本
MODDIR=${0%/*}
until [ "$(getprop sys.boot_completed)" = "1" ]; do sleep 2; done

# 1) 挂载 RRO 覆盖层（idmap2 注册，微信进程重启后生效）
OVERLAY_APK="$MODDIR/overlay/welumen-overlay.apk"
if [ -f "$OVERLAY_APK" ]; then
    cmd overlay enable com.welumen.overlay >/dev/null 2>&1 || \
    idmap2 create --target-package-name com.tencent.mm \
                  --overlay-package-name com.welumen.overlay \
                  --policy public --enable >/dev/null 2>&1
fi

# 2) 强制刷新微信资源缓存（不改系统，只让覆盖层生效）
am force-stop com.tencent.mm >/dev/null 2>&1 || true
