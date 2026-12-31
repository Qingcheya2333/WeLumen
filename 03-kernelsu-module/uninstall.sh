#!/system/bin/sh
# WeLumen — 卸载脚本
cmd overlay disable com.welumen.overlay >/dev/null 2>&1 || true
idmap2 remove --overlay-package-name com.welumen.overlay >/dev/null 2>&1 || true
am force-stop com.tencent.mm >/dev/null 2>&1 || true
