# homebox-image

Android 机顶盒定制固件工程：精简、开机直进 Kodi、内网媒体中心。
配套自研固件解包 / 重打包工具链（纯 Python）。

## 功能

- **精简系统**：移除运营商推广与遥测组件
- **开机直进 Kodi**：HarmonyHome 启动器（HOME category，含系统设置逃生口）
- **投屏接收**：AirPlay / DLNA / Miracast（预装 MiracastReceiver）
- **内网媒体库**：配合自建媒体服务（HTTP + Range 支持），strm 虚拟媒体库
- **工具链**：`tools-repo/` 固件分区解析 / sparse 转换 / 镜像组装，均可独立使用

## 结构

```
tools-repo/      固件工具链 (extract / repack-sparse / repack-bin)
harmony-home/    HOME 启动器源码 (Java)
kodi-launcher/   早期启动器原型
third-party/     第三方 APK 下载清单与校验 (仓库不分发二进制)
keys/            AOSP 公开 platform test-key
```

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
