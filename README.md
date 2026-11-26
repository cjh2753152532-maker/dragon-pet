# 龙娘桌宠

Windows 上可拖动的龙娘桌宠。站姿会眨眼、独立扇翅，拖到左右边缘会探头。右键气泡提供缩放、立即睡觉、防自动睡眠和隐藏。隐藏后，单击通知区域里的龙娘图标可恢复。

## 运行

从 GitHub Releases 下载 **DragonDesktopPet.exe** 后双击运行。它使用 Windows 自带的 PowerShell 和 .NET Framework，素材内嵌于 EXE。用量气泡从本机 Codex 会话日志读取可用的 Token 和五小时额度快照。

## 构建

在 Windows PowerShell 或 PowerShell 7 中运行：

    powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Build-Windows.ps1

如果桌宠正在运行，可以先从右键菜单退出，或给构建脚本传入另一个输出路径。

## Android

从 GitHub Releases 下载 **DragonDesktopPet.apk**，适用于 Android 8.0 及以上。安装并授予悬浮窗权限后，点「显示桌宠」。长按角色打开分页气泡菜单，双击打开 ChatGPT，贴边时可上下滑动或单击解除吸附。

在 Windows 上可运行 android/Build-Android.ps1 构建 Android 版本。脚本使用 JDK 17、Android 36 SDK 和相应构建工具。覆盖安装需要与旧版相同的签名密钥。
