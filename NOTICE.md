# NOTICE —— 第三方组件

本项目源码为 MIT 许可，但**依赖的第三方库各自有自己的许可**，分发二进制时请一并遵守。

## 预编译原生库（`lib/arm64-v8a/`）

| 文件 | 来源 | 许可 |
| --- | --- | --- |
| `libmpv.so`、`libplayer.so` | [mpv-android](https://github.com/mpv-android/mpv-android) 的 libmpv + JNI 桥 | GPL-2.0-or-later（含 libplacebo） |
| `libavcodec/libavformat/libavfilter/libavutil/libswresample/libswscale.so`、`libffmpegJNI.so` | FFmpeg | LGPL-2.1（部分构建配置为 GPL） |
| `libc++_shared.so` | LLVM libc++ | Apache-2.0 with LLVM exception |

⚠️ 打包成 APK 对外分发时，GPL 要求同时提供对应源代码。若不想承担该义务：
删除 `lib/` 目录后构建即可得到只带 ExoPlayer 的 Lite 版（功能缺少 MPV 内核与杜比视界上色）。

## Java 依赖（`libs/`）

| 库 | 许可 |
| --- | --- |
| AndroidX Media3（`media3-*`） | Apache-2.0 |
| AndroidX Annotation | Apache-2.0 |
| Guava | Apache-2.0 |
| Jsoup | MIT |
| nanojson | Apache-2.0 |
| Rhino | MPL-2.0 |
| protobuf-lite | BSD-3-Clause |
| NewPipeExtractor | GPL-3.0 |

## 资源

| 资源 | 说明 |
| --- | --- |
| `assets/opencc/` | OpenCC 简繁转换词典，Apache-2.0 |
| `assets/liquid/` | 液态玻璃 AGSL 着色器，本项目原创 |
| `assets/cacert.pem` | Mozilla CA 根证书（MPL-2.0） |
| `assets/licenses/lucide.txt` | 图标几何参考自 Lucide，ISC |
| `assets/shin-running.gif` | 进度条皮肤素材，仅作演示，正式发布请自行替换 |

## 品牌

「BP PLAYER」名称与图标仅用于本项目演示。二次分发请自行更名，避免与其他客户端混淆。
应用内不含任何服务端地址、账号或凭据；Emby 服务器需使用者自行添加。

## 许可组合

本仓库的**源代码**采用 MIT（见 LICENSE）。

`lib/arm64-v8a/` 下的预编译二进制（libmpv、FFmpeg 及依赖）来自 mpv-android 构建，
属于 GPL / LGPL 范畴；把它们打进 APK 对外分发时需同时履行 GPL 的源码提供义务。
若不想承担该义务，删除 `lib/` 目录后构建即为只带 ExoPlayer 的 Lite 版。
