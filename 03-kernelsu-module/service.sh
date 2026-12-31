#!/system/bin/sh
# WeLumen — KernelSU 模块 service 脚本（boot 完成后启动）
# 把 LSPosed 模块 APK 拷进 /data/adb/lsposed/ 以便 LSPosed 扫描（可选路径，多数场景用 LSPosed 管理器装）
SKIP_UNMOUNT=y
MODDIR=${0%/*}
sleep 5

# 优雅重启微信，让 RRO + Hook 同时生效
am force-stop com.tencent.mm >/dev/null 2>&1 || true
