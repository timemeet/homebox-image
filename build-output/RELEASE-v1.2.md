# MstarUpgrade-HarmonyTV-v1.2.bin

SHA256: 39e7c4f12fc5df943201e1daf4ce665a47b86d909f5ae52a758bff6e0105ada9
大小: 1,120,328,136 bytes (1.04 GiB)
基线: 原厂 MstarUpgrade.bin (sha256 e195e9d2e0fcdb3e...)

## 相对 v1.1 的增量
- system/priv-app/Kodi/Kodi.apk: Kodi 21.0 Omega armv7 系统级预装
- system/harmony/: kodi-seed.tar.gz (38MB 配置种子) + install-seed.sh (幂等安装)
- system/etc/init/harmony.rc: 开机自动解种子到用户数据目录
- ro.build.harmony_version=3.0

## 种子内容(addons + userdata)
- addons: a4kSubtitles / pvr.iptvsimple / metadata.douban.com / script.service.harmony-sync / resource.language.zh_cn + 5 依赖模块 + skin.estuary
- userdata: guisettings / sources.xml (MEDIA_SERVER_HOST) / advancedsettings (150MB 缓存等社区推荐配置) / strm 库种子

## 刷入
U 盘 FAT32 根目录放 MstarUpgrade.bin(改名), 盒子断电插 U 盘长按待机键上电进升级模式。
刷后首启: boot_completed → harmony-seed 服务 → 种子解包 → Kodi 全配置就位。
