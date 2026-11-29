# 第三方 APK 下载清单与校验

> 仓库不存二进制。按此清单下载并用 sha256 校验。
> 用法：`bash download-apks.sh`（脚本在本目录，自动校验）

| 组件 | 版本 | 架构 | 官方下载 | sha256 |
|---|---|---|---|---|
| MiracastReceiver | v1.2.17 | armeabi-v7a | https://github.com/weekdayjast/MiracastReceiver/releases/download/v1.2.17/miracast-receiver-v1.2.17-armeabi-v7a.apk | dd79781bb75778a77ecf673d7dafa4cbf7063e396425a1a608230e27b105b6a2 |
| CastBay | 1.11.0 | universal | https://github.com/weenas/castbay/releases/download/v1.11.0/CastBay-1.11.0.apk | fc8a480695995d3c30a89e0d272c5460123e1bc9a2c647677e8a27c1e886ff00 |
| Kodi | 21.3 Omega | armeabi-v7a | https://kodi.tv/download (选 Android 32-bit) | 见官方发布页 |
| AdAway | 6.1.4 | any | https://github.com/AdAway/AdAway/releases | 见官方发布页 |
| Tailscale | 1.104.7 | universal | https://github.com/tailscale/tailscale-android/releases | 见官方发布页 |
| Termux | latest | arm64-v8a | https://github.com/termux/termux-app/releases | 见官方发布页 |
| Wallpanel | 0.9.6.0 | any | https://github.com/TheTimeWalker/wallpanel-android/releases | 见官方发布页 |

安装示例（盒已 root/adb）：
```bash
adb install -r miracast-receiver-v1.2.17-armeabi-v7a.apk
```
