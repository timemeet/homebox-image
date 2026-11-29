# MstarUpgrade-HarmonyTV-v1.3.bin

SHA256: da43ad3fbcc4bea1ce913dbaebba1ed9c045dfd62af6bfc894a09c516a0a990e
大小: 1,120,397,780 bytes (1.04 GiB)
基线: 原厂 MstarUpgrade.bin

## 相对 v1.2 的增量(harmony 命名定版)
- HarmonyHome.apk (com.harmony.home) 替换 HarmonyHome — 平台签名, HOME intent, 拉起 Kodi
- system/harmony/: 种子含 harmony-sync addon v1.1.1 (strm 目录保持 /sdcard/HarmonyMovies 兼容现有库)
- system/etc/init/harmony.rc: 开机种子安装服务
- build.prop: ro.build.harmony_version=4.0, ro.config.harmony=true
- companion node 侧配套: /opt/harmony + systemd harmony-* 单元 + nginx harmony-media

## 全部内置内容(同 v1.2)
Kodi 21 Omega + a4kSubtitles + pvr.iptvsimple + metadata.douban.com +
harmony-sync + 中文化 + 社区推荐 advancedsettings + strm 种子
