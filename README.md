# BP PLAYER

一个纯 Java（无 Kotlin、无 Gradle）的 Emby 播放客户端，为 Android 手机与平板设计。
双播放内核（ExoPlayer + libmpv）、液态玻璃材质、多主题、版本/线路切换、Trakt 同步。

> 本项目只提供**客户端**。应用内不含任何服务器地址、账号或 API 凭据，需自行添加你的 Emby 服务器。

---

## 功能

**媒体浏览**
- 首页剧场式轮播（封面 / 预告片两种模式，预告片默认静音）
- 继续观看、媒体库横排、分类网格、聚合搜索
- 详情页：多版本（MediaSource）与音轨**播放前预选**，剧集列表，演职人员，相似推荐
- 追剧日历：3D 掀页/翻页动画，已入库与仅元数据分离显示

**播放**
- 双内核：ExoPlayer（默认）/ libmpv，播放中可切换
- 顶栏 HW / HW+ / SW 徽章，一点即切解码模式（运行时 `hwdec`）
- 杜比视界 P5：关闭（Exo 直通）/ 软件修正 / 硬件修正 三档
- 播放菜单内直接切换**版本**与**线路**，进度不丢
- 手势：左右滑进度、左半屏亮度、右半屏音量；长按倍速
- 三套进度条皮肤（细条 / 草地小新 / 彩虹猫）
- 弹幕（可选源）、外挂字幕、音轨与字幕记忆

**服务器管理**
- 多服务器、自定义图标、备注、秘密基地（密码保护，不进聚合搜索）
- 多线路 + 故障自动切换
- 从剪贴板**自动识别**服务器/端口/账号/密码，多地址自动进备用线路
- 备份互导：Hills / CapyPlayer / Yamby / 本机加密备份（PBKDF2 + AES-GCM）
- WebDAV 备份与还原（可直接写入 CapyPlayer 目录，格式互通）

**外观**
- 四套主题风格：液态玻璃 / 磨砂玻璃 / 莫奈取色（Material You）/ 影院暗室
- 深浅色、自定义字体（导入 .ttf/.otf）、调色板与圆角密度
- 平板适配：内容限宽居中，网格按宽度自适应列数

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

# 2. 构建
ANDROID_HOME=/path/to/android-sdk \
KS=keystore/my.jks KS_PASS=你的密码 KS_ALIAS=mykey \
./build.sh
```

产物：`out/BP-PLAYER-<版本>.apk`

脚本可调环境变量：`ANDROID_HOME`、`BUILD_TOOLS`、`ANDROID_JAR`、`D8_JAR`、
`VCODE`、`VNAME`、`KS`、`KS_PASS`、`KS_KEY_PASS`、`KS_ALIAS`、`OUT`。
在非 x86-64 主机（如 Apple Silicon 的 Rosetta 之外场景）上可设 `QEMU=qemu-x86_64` 让
x86 版 aapt2 / zipalign 通过模拟器运行。

### Lite 构建（去掉 MPV，只有 ExoPlayer）

```bash
mv lib /tmp/lib-backup && ./build.sh     # 产物体积从 31MB 降到约 15MB，可装 armeabi-v7a 老机器
```

---

## 目录结构

```
AndroidManifest.xml      清单
build.sh                 命令行构建脚本
src/com/yamada/embypocket/
  MainActivity.java      外壳：底部 Dock / 左导轨、页面切换、搜索、主题刷新
  HomePage.java          首页：轮播 + 继续观看 + 媒体库
  HeroPager.java         剧场轮播（含预告片播放与静音策略）
  DetailActivity.java    详情页：预选版本/音轨、剧集、演职人员
  PlayerActivity.java    播放器：OSD、手势、内核切换、版本/线路切换、播放诊断
  play/                  ExoBackend / MpvBackend / PlaybackBackend 抽象
  Glass.java             液态玻璃材质（AGSL + 回退 CPU 实现）
  UiStyle.java           视觉 Token 引擎（角色 → 字号/字重/颜色）
  Theme.java             四套主题预设与调色
  TraktSync.java         Trakt OAuth / 同步
  CapyBackup.java 等     第三方备份格式读写
  ServerClip.java        剪贴板服务器信息识别
libs/                    Java 依赖 jar（不带源码，见 NOTICE）
lib/arm64-v8a/           预编译原生库（libmpv / FFmpeg）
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
- 只打包 `arm64-v8a` 原生库；32 位设备请用 Lite 构建
- 投屏、下载、离线缓存未实现

## 许可

源代码 MIT，第三方组件许可见 [NOTICE.md](NOTICE.md)。
预编译的 libmpv / FFmpeg 属 GPL 范畴，对外分发 APK 时需履行 GPL 的源码提供义务；
不想承担可用上面的 Lite 构建。
