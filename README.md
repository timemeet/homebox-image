# homebox-image

Android 机顶盒定制固件工程：精简、开机直进 Kodi、内网媒体中心。
配套自研固件解包 / 重打包工具链（纯 Python）。

## 功能

- **精简系统**：移除运营商推广与遥测组件
- **开机直进 Kodi**：HarmonyHome 启动器（HOME category，含系统设置逃生口）
- **投屏接收**：AirPlay / DLNA / Miracast（预装 MiracastReceiver）
- **内网媒体库**：可选配合自建媒体服务（HTTP + Range 支持），strm 虚拟媒体库；未配置时纯本地 Kodi 也能正常使用
- **评分同步**：`script.service.harmony-sync` 插件定期从媒体服务同步评分与片单，地址在 Kodi 插件设置中填写
- **工具链**：`tools-repo/` 固件分区解析 / sparse 转换 / 镜像组装，均可独立使用

## 结构

```
tools-repo/      固件工具链 (extract / repack-sparse / repack-bin)
harmony-home/    HOME 启动器源码 (Java)
kodi-launcher/   早期启动器原型
addons/          Kodi 插件 (媒体库同步)
third-party/     第三方 APK 下载清单与校验 (仓库不分发二进制)
keys/            AOSP 公开 platform test-key
```

## 媒体服务配置（可选）

固件开箱即可作为独立 Kodi 媒体中心使用。若你有自建媒体服务并希望同步评分/片单：

1. Kodi → 插件 → 我的插件 → Harmony Library Sync → 设置
2. 填写「服务器地址」（即扫描服务根 URL，例如 `http://<your-host>:8099/scanner`）
3. 按需调整轮询间隔；留空服务器地址即为纯本地模式，不发起任何网络请求

服务接口约定见 `addons/script.service.harmony-sync/service.py` 头部注释。

## 快速开始

```bash
# 解包固件(12 分区, sparse 自动重建)
python3 tools-repo/extract.py <firmware.bin> extract/

# 定制 system-root 后重打包
python3 tools-repo/repack-sparse.py <system.ext4> build/segments 6
python3 tools-repo/repack-bin.py <原厂.bin> build/segments build/output.bin
```

详见各脚本头部说明。U 盘刷入流程参考设备通用 MStar 卡刷方式。

## 第三方组件

本工程使用多个开源项目，二进制不入库，见
`THIRD-PARTY-NOTICES.md` 与 `third-party/APK-MANIFEST.md`（含 sha256 校验）。

## License

MIT（自研部分）。第三方组件遵循各自许可证。
