# THIRD-PARTY-NOTICES / 第三方开源组件声明

本项目（homebox-image）在构建和使用过程中涉及以下第三方开源项目。
**本仓库不分发其二进制文件**（均已从 git 历史移除），仅提供下载清单与校验值（`third-party/APK-MANIFEST.md`）。
各组件的版权归其原作者所有，按其各自许可证分发。

## 1. MiracastReceiver — 投屏接收端（AirPlay / DLNA / Miracast）

- 上游：<https://github.com/weekdayjast/MiracastReceiver>
- 版本：v1.2.17（armeabi-v7a，32 位）
- 上游致谢：基于 [UxPlay](https://github.com/FDH2/UxPlay) 与
  [android-airplay-server](https://github.com/jqssun/android-airplay-server)
- 许可：以仓库上游 LICENSE 为准（GPL 系），仅作设备端**安装使用**（不修改、不二次分发源码）。
  若后续将其固化进固件镜像再分发，需遵循其许可证的源码提供义务（本仓库已链接其完整源码归档）。

## 2. CastBay — 投屏接收端（AirPlay / DLNA）

- 上游：<https://github.com/weenas/castbay>
- 版本：1.11.0
- 上游致谢：基于 UxPlay
- 许可：以上游仓库 LICENSE 为准。用途同上（设备端安装使用）。

## 3. Kodi — 媒体中心（主界面）

- 上游：<https://github.com/xbmc/xbmc>，官网 <https://kodi.tv>
- 版本：21.3 Omega（armeabi-v7a）
- 许可：GPL-2.0（含附加条款）。仅设备端安装使用；固件若分发需遵循 GPL 源码可得性
  （Kodi 源码在上游公开仓库可得，满足要求时需在本文件维护版本指向）。

## 4. AdAway / Tailscale / Termux / Wallpanel

- AdAway：<https://github.com/AdAway/AdAway>（GPL-3.0）
- Tailscale Android：<https://github.com/tailscale/tailscale-android>（BSD-3）
- Termux：<https://github.com/termux/termux-app>（GPL-3.0）
- Wallpanel：<https://github.com/Dil Tech Ltd/wallpanel-android>（Apache-2.0）
- 用途：可选安装的工具类 APK，仅安装使用，不再分发。

## 5. AOSP platform test-key

- `keys/platform.pk8` / `keys/platform.x509.pem` 为 **AOSP 公开测试密钥**，源出
  <https://android.googlesource.com/platform/build/+/master/target/product/security/>
  （`platform.test-key`），非私密凭据，任何 AOSP 设备通用。
- 用途：系统应用（HarmonyHome）签名以获得 system 权限。

## 6. 本项目自研部分

- `tools-repo/`（extract.py / repack-sparse.py / repack-bin.py）：纯 Python 固件解包/重打包工具，MIT（本项目 LICENSE）。
- `harmony-home/`：自研 HOME 启动器（Java，Android SDK 构建），MIT。
- `kodi-launcher/`：早期启动器原型，MIT。
- `addons/script.service.harmony-sync/`：自研 Kodi 媒体库同步插件（评分同步 + strm 管理），MIT。
- `dsh/`：自研电视端 AI 助手（Android 源码 + 构建脚本），MIT。
- `dsh/assets/harness.js`：Harness 框架内核构建产物（v0.1.0-rc.5），版权归 EyeMouthMind，
  MIT 许可（<https://github.com/> 上游 EyeMouMind 项目），本仓库仅随 dsh APK 分发。

## 合规说明

- 本仓库不包含任何原厂固件二进制（`MstarUpgrade.bin` 及解包产物 `*.img` 均被 .gitignore 排除）。
- 固件定制思路基于对自有设备的分区结构分析，重打包工具链全部自研。
- 任何再分发场景请先阅读各上游 LICENSE 并履行相应义务。

## 7. v1.1 变更: MiracastReceiver 固化

- MiracastReceiver v1.2.17 预装至 `system/priv-app/MiracastReceiver/`（上游 GPL 系许可证,
  固件镜像再分发时需保证源码可得性——上游源码归档: 上游 Releases 的
  `uxplay-native-source-v1.2.17.tar.gz` 与仓库 tag v1.2.17）。
