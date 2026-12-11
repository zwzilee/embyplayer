# BP PLAYER — TV 版

Emby 播放客户端的 Android TV / 电视盒子适配版。纯 Java（无 Kotlin、无 Gradle）构建，不需要 Android Studio。

> 只提供**客户端**。应用内不含任何服务器地址、账号或 API 凭据，需自行添加你的 Emby 服务器。

---

## 下载

当前版本 **2.93.7**（arm64 / arm32 / legacy 三个包同版本）。

| 安装包 | 架构 | 大小 | 播放内核 | 适合 |
| --- | --- | --- | --- | --- |
| `BP-PLAYER-<版本>-arm64.apk` | ARM64（arm64-v8a） | ≈59 MB | ExoPlayer + libmpv | 主流电视盒子、智能电视、电视棒 |
| `BP-PLAYER-<版本>-arm32.apk` | ARM32（armeabi-v7a） | ≈40 MB | ExoPlayer | 老款 32 位盒子 |
| `BP-PLAYER-<版本>-legacy.apk` | ARM32（arm32） | ≈40 MB | 系统 MediaPlayer | **Android 4.0+** 老电视 / 机顶盒 |

### 系统要求

| 包 | 最低系统 | 播放内核 |
| --- | --- | --- |
| arm64 / arm32 | **Android 8.0（API 26）**，targetSdk 34 | ExoPlayer（arm64 另有 libmpv） |
| legacy | **Android 4.0（API 14）**，targetSdk 34 | 系统 `MediaPlayer` |

- 需要能装第三方 APK（电视上打开「未知来源」）
- 遥控器操作；不支持触屏机型的手势那套

arm64 / arm32 两个包的区别只有原生库：

- **ARM64 包**带 `libmpv` + FFmpeg，播放中可切 ExoPlayer / libmpv 双内核，支持杜比视界 P5 修正、软件解码等；
- **ARM32 包不含 `libmpv`**（32 位那组原生库没有编译产物），播放固定走 ExoPlayer，其余功能一致。

legacy 包是另一套源码树（`src-legacy/`）：把播放层整个换成系统 `MediaPlayer`，并去掉了 media3 / YouTube 预告片的依赖，所以它能跑在 API 14 上。

---

## 功能

**媒体浏览**
- 首页剧场式轮播（封面 / 预告片两种模式，预告片默认静音）
- 继续观看、媒体库横排、分类网格、聚合搜索
- 详情页：hero 背景 + 标题 / 元信息 / 简介 / 演员 / 类型 / 按钮行
- 详情页：资源版本卡、演员阵容圆头像、分类、More like `<片名>`、外部链接
- 多版本（MediaSource）与音轨**播放前预选**，剧集列表，演职人员，相似推荐

**播放**
- 双内核：ExoPlayer（默认）/ libmpv，播放中可切换（仅 ARM64 包）
- 顶栏 HW / HW+ / SW 徽章，一点即切解码模式（运行时 `hwdec`）
- 杜比视界 P5：关闭（Exo 直通）/ 软件修正 / 硬件修正 三档
- 播放菜单内直接切换**版本**与**线路**，进度不丢
- 遥控器：焦点链、屏幕常亮保持、控件 6 秒无操作自动隐藏、倍率在弹幕按钮旁
- 三套进度条皮肤（细条 / 草地小新 / 彩虹猫）
- 弹幕（可选源）、外挂字幕、音轨与字幕记忆

**服务器管理**
- 多服务器、自定义图标、备注、秘密基地（密码保护，不进聚合搜索）
- 多线路 + 故障自动切换
- 从剪贴板**自动识别**服务器/端口/账号/密码，多地址自动进备用线路
- 服务器二维码扫描（手机 App 扫码直连）
- 备份互导：Hills / CapyPlayer / Yamby / 本机加密备份（PBKDF2 + AES-GCM）
- WebDAV 备份与还原（可直接写入 CapyPlayer 目录，格式互通）

**外观**
- 四套主题风格：液态玻璃 / 磨砂玻璃 / 莫奈取色（Material You）/ 影院暗室
- 深浅色、自定义字体（导入 .ttf/.otf）、调色板与圆角密度

---

## 构建

不需要 Android Studio，也不需要 Gradle。

### 依赖
- Android SDK：**build-tools 34.0.0**、**platforms/android-34**
- JDK **17**
- `d8`（build-tools 自带，或指定 `D8_JAR` 指向 r8.jar）

### 步骤

```bash
# 1. 生成自己的签名（不要复用别人的 keystore）
keytool -genkeypair -keystore keystore/my.jks -alias mykey \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass 你的密码 -keypass 你的密码 -dname "CN=BP Player"

# 2. 构建 ARM64
ANDROID_HOME=/path/to/android-sdk \
KS=keystore/my.jks KS_PASS=你的密码 KS_ALIAS=mykey \
./build.sh

# 3. 构建 ARM32
ANDROID_HOME=/path/to/android-sdk \
KS=keystore/my.jks KS_PASS=你的密码 KS_ALIAS=mykey \
ABI=armeabi-v7a ./build.sh

# 4. 构建 Android 4.0+ legacy 包（Windows，无 Gradle）
.\build-tv.ps1 -Legacy -Abi armeabi-v7a -VName 2.93.7-legacy -VCode 437
```

legacy 包编译 `src-legacy/`、`--min-sdk-version 14`、`--min-api 14`，并且不从 `libs/` 里带 media3（4.x 加载不了它，也省得撑爆单 dex）。

产物：`out/BP-PLAYER-<版本>.apk`

脚本可调环境变量：`ANDROID_HOME`、`BUILD_TOOLS`、`ANDROID_JAR`、`D8_JAR`、
`VCODE`、`VNAME`、`KS`、`KS_PASS`、`KS_KEY_PASS`、`KS_ALIAS`、`OUT`、`ABI`。
在非 x86-64 主机上可设 `QEMU=qemu-x86_64` 让 aapt2 / zipalign 通过模拟器运行。

---

## 目录结构

```
AndroidManifest.xml      清单（minSdk 26 / targetSdk 34）
build.sh                 命令行构建脚本
src/com/yamada/embypocket/
  MainActivity.java      外壳：左导轨 / 页面切换 / 搜索 / 主题刷新
  HomePage.java          首页：轮播 + 继续观看 + 媒体库
  HeroPager.java         剧场轮播（含预告片播放与静音策略）
  DetailActivity.java    详情页：hero、资源、演员阵容、More like、预选版本/音轨
  PlayerActivity.java    播放器：OSD、遥控器焦点链、内核切换、版本/线路切换
  play/                  ExoBackend / MpvBackend / PlaybackBackend 抽象
src-legacy/              Android 4.0+ 用的源码树（同包名，MediaPlayer 版播放层）
  Glass.java             液态玻璃材质（AGSL + 回退 CPU 实现）
  UiStyle.java           视觉 Token 引擎（角色 → 字号/字重/颜色）
  Theme.java             四套主题预设与调色
  TraktSync.java         Trakt OAuth / 同步
  ServerClip.java        剪贴板服务器信息识别
  QrCode.java            二维码扫描
libs/                    Java 依赖 jar（不带源码，见 NOTICE）
lib/arm64-v8a/           ARM64 原生库（libmpv / FFmpeg / mihomo / tun2socks）
lib/armeabi-v7a/           ARM32 原生库（mihomo / tun2socks / hevtun，无 libmpv）
assets/                  着色器、词典、证书、图标资源
res/                     图标与资源
```

---

## 需要你自己准备的东西

| 项 | 说明 |
| --- | --- |
| Trakt Client ID | 到 <https://trakt.tv/oauth/applications> 新建应用，Redirect URI 填 `urn:ietf:wg:oauth:2.0:oob`，把 Client ID 填进「同步 Trakt」。**本项目不内置任何凭据。** |
| 弹幕源 | 设置 → 弹幕 里自行添加 |
| 服务器 | 自行添加你的 Emby 地址与账号 |

客户端身份固定为 `BaiPiaoPlayer/1.0.0 (Android)`，见 `PlaybackUa.java`；
需要接入按客户端白名单放行的站点时，请自行在编译期修改该常量。

---

## 已知限制

- 杜比视界 P5 的硬件修正依赖设备 MediaCodec 是否回传 RPU，部分机型会发绿，建议优先「关闭（Exo 直通）」或「软件修正」
- ARM32 包不含 libmpv，只能 ExoPlayer 播放；遇到 Exo 解不了的编码就没办法了
- **legacy 包（Android 4.0+）**：播放器是系统 `MediaPlayer`，只认设备自己能解的封装与编码——实际就是 H.264/AAC 的 mp4。
  **4K / H.265 片源播不了**（4.x 设备本身也解不动，且 Emby 的转码输出是 HLS，`MediaPlayer` 同样不支持）。
  弹幕、外挂字幕、后台保活、音轨 / 版本切换在 legacy 包里都不可用；它的定位是让 4.x 老电视能进界面、能浏览、能播兼容片源。
- 投屏、下载、离线缓存未实现

## 许可

源代码 MIT，第三方组件许可见 [NOTICE.md](NOTICE.md)。
预编译的 libmpv / FFmpeg 属 GPL 范畴，对外分发 APK 时需履行 GPL 的源码提供义务；
不想承担请构建不带 `lib/arm64-v8a` 的版本。
