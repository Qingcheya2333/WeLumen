# WeLumen — 微信「lumen 浅色毛玻璃」美化包

按 `design-ref.html`（WeChat 浅色 / 侧栏 / 毛玻璃聊天页）实现，双通道：

| 通道 | 负责 | 依赖 |
|---|---|---|
| **RRO 覆盖层** (01) | 纯色 / 尺寸 / 主题样式收敛 | Android 8.1+，无需 root 即可 `cmd overlay` 安装 |
| **LSPosed Hook** (02) | 毛玻璃 / 渐变 / 动效 / 气泡阴影 | LSPosed (Zygisk) |
| **KernelSU 模块** (03) | 开机自动启用 RRO + 重启微信 | KernelSU |

## 设计稿 → 实现映射

| 设计稿 | 实现 |
|---|---|
| `--bg:#F7F8FA` `--layer:#F2F3F5` `--line:8%黑` | RRO `colors.xml` 纯色收敛 |
| `--grad: 135deg 35E08A→07C160→059B4C` | Hook `GradientDrawable.TL_BR`（发送按钮等） |
| 聊天页 `backdrop-filter: blur(8px)` + 径向绿微光 | Hook `GlassView` + Android 12 `FLAG_BLUR_BEHIND`（<12 降级为纯色微光层） |
| 气泡 `13dp` 圆角、自气泡 `#95EC69` | Hook `restyleBubbles`（ID 资源名特征匹配） |
| 角标 `#FA5151` | Hook `hookTabBadge` + RRO 色值双保险 |
| 头像 `42dp / 圆角 12dp` | Hook `roundedClone`（RoundedBitmapDrawableFactory） |
| spring 弹性 `cubic-bezier(.22,1.2,.28,1)` | Android 系统动效本身用 spring 插值，气泡/头像不额外加时长动画以免卡顿 |

## 安装

### A. 仅 RRO（免 root）
```bash
adb push welumen-overlay.apk /data/local/tmp/
adb shell cmd overlay install /data/local/tmp/welumen-overlay.apk
adb shell cmd overlay enable com.welumen.overlay
adb shell am force-stop com.tencent.mm
```

### B. LSPosed 模块
```bash
# Android Studio 打开 02-lsposed-hook，Build → APK
adb install app-release.apk
# LSPosed 管理器 → 模块 → 勾选 WeLumen → 作用域勾微信 → 重启微信
```

### C. KernelSU 模块
```bash
zip -r WeLumen-ksu.zip 03-kernelsu-module/ -x '*.git*'
# KernelSU 管理器 → 模块 → 从本地安装 WeLumen-ksu.zip → 重启
```

## 构建 RRO APK

```bash
aapt2 compile --dir res -o res.zip
aapt2 link -I android.jar --manifest AndroidManifest.xml -o welumen-overlay.apk res.zip
# 若 target 资源名不匹配，用 aapt2 link --emit-ids 或 apkanalyzer 核对微信 resources.arsc 后改资源名
```

## 跨版本适配说明

Hook 层所有定位均走 `getResources().getResourceEntryName(id)` 反查，
关键特征字符串：

- 聊天页：`ChattingUI` / `Chatting` / `boot.*Chat`
- 气泡：`chat*` / `bubble*` / `msg*`
- 角标：`badge*` / `dot*` / `tip*`
- 头像：`avatar*` / `portrait*`
- 输入：`input*` / `edit*` / `search*`

微信改版后只需在 `MainHook` 顶部 `C_*` 调色板和这几个特征串里更新，不用动 Hook 逻辑。
RRO 覆盖层资源名同理——不同微信版本 `resources.arsc` 资源名可能改名，
用 `apkanalyzer resources --file lib-arm64-v8a/resources.arsc` 比对后同步 `colors.xml` 即可。

## 回滚

```bash
# RRO
adb shell cmd overlay disable com.welumen.overlay
adb shell cmd overlay uninstall com.welumen.overlay
# LSPosed: 管理器里关掉模块开关 → 重启微信
# KernelSU: 管理器里移除模块 → 重启
```
