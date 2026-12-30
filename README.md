# VibeWindow

离线优先的沉浸式风景窗与专注陪伴应用，提供 PICO Spatial UI 空间版本与通用 Android 兼容版本。应用以原生 Android View 呈现四幅 AI 生成的实景风格窗景与贴合照片的动态光影、纤细窗框、双耳六轨环境音景与陪伴小组件，不依赖网络即可开箱使用。

## 运行入口与双变体

| 变体 | 应用包名 | 最低系统版本 | 宿主入口与窗口形态 |
| --- | --- | --- | --- |
| `spatial` | `dev.lethewind.vibewindow` | Android 15（API 35，`arm64-v8a`） | `SpatialApp` 与 `MainActivity`（继承 `SpatialLaunchActivity`），通过 `DefaultWindowContainer` 嵌入 `VibeWindow`（默认 `1280×800 dp`，最小约束 `720×480 dp`，支持缩放） |
| `compat3d` | `dev.lethewind.vibewindow.compat3d` | Android 12L（API 32） | 普通 `ComponentActivity` 隐藏系统栏后直接加载 `VibeWindow`（默认布局 `1280×800 dp`），零 PICO Spatial SDK 依赖，适用于常规 Android / 3D 兼容环境 |

在 `spatial` 变体中，点击 **进入透视** 可打开 Mixed（混合现实）舞台，风景窗会显示在固定透明附件面板上。点击 **返回窗口** 即可回到标准空间窗口。两端共享计时、混音和播放会话。切换时音景与电台沿用原播放器和焦点，已显示首帧的本地视频尝试把解码器接到新画面。若新窗口未接管，最多保留播放两秒。睡眠倒计时和系统焦点事件在交接期间继续生效。

## 使用指南

### 1. 景观、窗框与亮度

内置 4 幅原创 AI 生成的实景风格图，与 4 种纤细窗框（`任意门`、`暖木`、`列车舷窗`、`磨砂玻璃`）自由搭配：

| 景观 | 默认窗框 |
| --- | --- |
| 东京雨夜 | 任意门 |
| 雪山列车 | 列车舷窗 |
| 北欧木屋 | 暖木 |
| 极光星空 | 磨砂玻璃 |

- **窗框偏好**：手选窗框只对当前景观或本地文件生效。重新选中同一景观或重启应用会保留手选值。切换景观、更换文件或从失效文件回退时，自动应用目标景观的推荐窗框。本地文件默认使用任意门。
- **画面亮度**：支持连续调节整体窗口亮度。
- **窗景与动态光影**：照片从中心裁切铺满窗口，不拉伸。补光把照片自身按柔和蒙版叠加，木地板、石板与湖面按各自的反光变亮。东京雨夜有细雨、折射倒置街景的水滴与呼吸的灯笼；雪山近处雪坡与远峰有缓慢视差，并飘落三层景深的雪；木屋炉火摇曳并映亮房间，雪只落在窗外；极光的辉光沿光带游走，星光与湖面微闪。
- **素材规格**：照片存放于 `app/src/main/assets/scenery/`，为 1920×1080 WebP（由 1344×756 原图高质量重采样），不含 EXIF 等元数据。
- **窗框裁切**：任意门无边框，仅 28 dp 圆角与 1 px 镜面微光；胡桃木框宽 16 dp，钛金属舷窗宽 12 dp，磨砂边宽 14 dp。木框与舷窗为不透明框体，风景只画到框体内侧；磨砂玻璃框与控制坞、面板共用同一份低分辨率柔化背景，两个变体效果一致，不依赖系统模糊能力。

### 2. 本地循环窗景与自动时段

在 **场景** 里点 **本地视频** 或 **本地照片**，通过系统文档选择器选取本机文件。

- MP4 和 WebM 由系统解码器居中裁切、连续循环。原声默认静音，可在场景面板开启并单独调节音量。原声在视频首帧和音频输出均就绪后播放。
- 照片支持 JPEG、PNG、WebP、HEIF、HEIC 和 AVIF，按方向居中裁切，每分钟完成一次缓慢推近和回拉。照片在后台逐张解码，最长边不超过 4096、总像素约 410 万，不透明照片使用 `RGB_565`。具体编解码能力由系统提供。
- 通过选择器打开的文件会保存只读授权、文档 URI、类型与显示名，重启后恢复。选用其他文件或内置窗景会释放未收藏文件的授权。文件丢失、授权撤销或解码失败时恢复上一次内置窗景。
- **我的收藏**：导入后点 **收藏当前**，最多保留 40 个照片或视频。**上一张 / 下一张** 循环切换，轮播可设为 1、5 或 15 分钟。翻页保留当前窗框与混音。失效文件自动跳过，全部不可用时恢复内置窗景；手动翻页会重新尝试。移出收藏后，文件不再显示时释放授权。分享打开的临时视频不能收藏。
- 在 PicoDrop 点按视频可以直接打开动态窗景。两种变体都接收带临时只读授权的 `ACTION_VIEW` 视频，原声默认静音，视频地址只在当前会话使用。
- **自动** 跟随当地时间，清晨为 05–10 时，日间为 10–17 时，黄昏为 17–20 时，深夜为 20 时至次日 05 时。色温、明暗与六轨增益在各分界点前后 15 分钟平滑过渡。点选具体时段可固定预览，点 **自动** 恢复跟随。亮度滑块和混音预设保留各自的原值。

### 3. 六轨双耳音景、景观预设与 HTTPS 电台

内置 6 条独立离线合成音轨，均支持独立音量调节、一键静音与恢复当前景观默认混音。窗口足够宽时，面板左侧以听者为中心画出极细的球形方位图，光点亮度与大小随音量变化：

| 音轨 | 双耳空间方位 |
| --- | --- |
| 雨声 | 上方 |
| 远雷 | 右后 |
| 柴火 | 左前 |
| 铁轨 | 下方 |
| 夜风 | 两侧 |
| Lo-Fi | 环绕 |

两个变体都使用 PicoAcoustics-FDN，默认 Route A，核心延迟为 3 帧。六轨拆为七个发声体，夜风占左右两个独立位置。48 kHz 的每四个 480 帧混音块对应十五个 128 帧原生块。原生库直接映射内嵌声学表，首次启用时校验随包的 `assets/tables.bin`。库或表不可用时使用 Kotlin 双耳混音。系统二次空间化始终关闭。

透视舞台按帧采集相机相对世界锚点的头姿。SDK 实体和音频使用右手系，单位为米，+X 向右、+Y 向上、−Z 向前。传入 `p = R(anchor)ᵀ · (pCamera − pAnchor)` 和 `q = conjugate(qAnchor) × qCamera`，四元数按 `xyzw` 排列。姿态与音频播放位置使用同源的单调纳秒时钟。

- **与视频 / 阅读共存** 开启后，环境音、视频原声与电台的总增益降至 32%，收到系统闪避通知时再降到当前增益的 20%。关闭后使用独占播放策略。切入后台或睡眠到期时释放焦点和播放器。
- **每景一个自定义预设**：每个景观独立维护一份自定义六轨混音预设。用户可点击保存当前混音；切换景观时默认仍加载该景观的标准混音，需要时显式点击加载预设即可应用，避免静默覆盖。
- **声场预设**：把当前六轨、景观与时段存成一个命名预设，最多 24 个。点按即整体切换；以同名保存会覆盖，选中自己的预设后可重命名或删除。内置「雨夜专注」「极光冥想」「林间午休」可用同名保存覆盖，不能重命名或删除；点 **恢复内置** 即可全部还原，自己的预设不受影响。在本地文件上保存的预设只记录混音与时段，应用时保留当前画面。
- **平滑过渡**：景观、预设、单轨、静音与系统闪避共用 200 ms 线性增益斜坡。停止播放或交还焦点前先把斜坡播完，再关闭音频输出。
- **手动启用 HTTPS 电台**：默认完全离线。用户可在音频面板手动输入有效的 `https://` 音频流地址（拒绝明文 HTTP、本地 URI 及含凭据/片段的地址）并显式开启，用于替代内置 Lo-Fi 轨。电台地址与开关状态**仅存放在内存中**，不写入本地存储；若流媒体不可用或连接中断，会自动关闭电台并回退到本地离线音景。

### 4. 陪伴小组件（翻页钟与专注计时）

窗口上层提供 **翻页钟** 与 **专注** 两个独立可开关的小组件（默认显示翻页钟、隐藏专注卡片），并支持 **左侧 / 分列 / 右侧** 三种布局排布（默认分列）：

- **翻页钟**：烟熏玻璃上的等宽细体数字，中央一道细缝保留翻页动作；支持 `24 小时制 / 12 小时制` 切换、日期与星期开关（默认关闭），以及独立的时钟调光；调暗时数字会同时偏向烛光色。
- **专注计时**：默认 `25 分钟` 专注 / `5 分钟` 休息，可一键切换 `25 / 5`、`45 / 10`、`50 / 10` 档位，也可用滑条调节。倒计时基于单调时钟推进，暂停会保留余秒；单轮结束时触发一次提示并切换到下一阶段（专注 ↔ 休息），下一阶段**等待用户显式点击开始**，不会自动连跑。仅当一轮专注完整结束时累加完成次数并持久化。点按「重置」会停止计时、回到专注起点并清零已完成轮次。调整时长保留轮次；已开始的一轮（含暂停中）保持原时长，新时长从下一轮或重置后生效。卡片另显示当日轮次与专注分钟数，按本地自然日归零，可在小组件面板清零，不受「重置」影响。
- **风铃提示音**：专注结束时三个音依次下行，休息结束时上行，由代码实时合成，约两秒。专注卡片上的铃铛或 **小组件 → 专注提示音** 可一键关闭。提示音跟随主音量、静音、共存与系统闪避。没有其他声音在播时，只短暂借用可混音焦点。

### 5. 睡眠定时、纯净态与并排挂窗

- **自动隐藏**：控制栏 5 秒无操作后淡出，底部留下一条细线。轻点窗景任意处、点细线、把指针移到窗口底部或按返回键即可唤醒。打开面板或指针停在底部时不会隐藏。**常驻** 可锁定控制栏，此时误触窗景也不会收起。系统开启触摸浏览时不自动隐藏，并遵循系统的“操作等待时间”设置。

- **挂窗** 收起控制坞、空间按钮与小组件，改用 2 dp 烟熏窄框。可与 OmniRead 或 BiliSpace 并排放置，专注与睡眠计时继续运行。轻点窗景或返回即可恢复原窗框与组件。

- **睡眠定时**：可选关闭或 `15 / 30 / 45 / 60` 分钟。控制栏与面板显示剩余时间，**延长 15 分钟** 可多次点按，剩余时间最多 120 分钟。最后 15 秒，画面亮度与总音量按余弦曲线同步淡出，到点停止播放并清零倒计时。淡出途中取消、改时长或延长，会在 0.6 秒内平滑恢复；定时期间不会改写用户原有的亮度与混音配置，休眠后点击画面或关闭定时即可即时唤醒恢复。
- **纯净态**：点击 **纯净** 立即进入，不留细线，仅保留风景、窗框与已启用的小组件；时钟去掉玻璃底，专注卡片收拢为圆形烟熏玻璃上的 2 dp 白色细环，按钮随控制栏一起恢复；轻点画面（或触发返回操作）即可恢复下栏。应用重启后控制栏默认恢复可见。

## 架构与隔离边界

单元测试静态扫描 `main` 与 `compat3d` 源码集及清单，确保 PICO Spatial SDK 引用仅出现在空间宿主层。

```text
app/src/
├── spatial/    # PICO Spatial UI 宿主：SpatialApp（DefaultWindowContainer + Mixed 透视附件面板）、SpatialLaunchActivity 与空间清单元数据
├── compat3d/   # 通用兼容宿主：ComponentActivity 全屏承载 VibeWindow，零 PICO Spatial SDK 依赖
└── main/       # 跨变体共享的核心模型、会话、媒体与原生 View 组合
    └── java/dev/lethewind/vibewindow/
        ├── WindowModel.kt      # Scene、FrameStyle、Track、Placement、FocusState、WindowState 与 WindowActions 契约
        ├── WindowSession.kt    # 跨窗口/透视舞台共享的状态机（不持有 Activity）
        ├── DockIdle.kt         # 控制栏自动隐藏、保持与悬停唤醒的计时逻辑
        ├── SoundPreset.kt      # 内置与自定义声场预设及其存储格式
        ├── WindowPlayback.kt   # 跨宿主交接音景、焦点、电台与视频解码器
        ├── WindowStore.kt      # SharedPreferences 保存偏好、声场预设、收藏及当前本地媒体信息，电台 URL 和睡眠计时仅在内存中
        ├── LocalMedia.kt       # 文档类型、授权与照片解码
        ├── Daylight.kt         # 本地时段、光影与六轨增益曲线
        ├── Timers.kt           # FocusTimer 与 SleepTimer（基于单调时钟）
        ├── LoopPlayer.kt       # 异步单源 MediaPlayer（授权本地视频循环 / HTTPS 电台流）与 VideoPane
        ├── WindowBindings.kt   # 宿主生命周期、OpenDocument 选择器与返回键绑定
        ├── WindowFrame.kt      # 四种纤细窗框的绘制
        ├── LandscapeView.kt    # 景观渲染视图，并定期为玻璃取样
        ├── Backdrop.kt         # 低分辨率柔化背景，供所有玻璃材质共用
        ├── Glass.kt            # 黑曜石烟熏玻璃（控制坞、面板、小组件）
        ├── Palette.kt          # 中性界面色板
        ├── VibeWindow.kt       # 原生 Android View 根容器，统一组合 scenery/*、WindowFrame、audio/*、controls/*、widgets/*
        ├── scenery/            # 实景图与动态光影（Scenery 契约、Photograph 基类及 4 组景观）
        ├── audio/              # 双耳六轨离线合成引擎（Soundscape 契约）
        ├── controls/           # 底部控制栏、场景/窗框/混音/电台/小组件/睡眠面板
        └── widgets/            # 翻页钟与专注计时陪伴小组件
```

- **依赖边界**：仅 `spatial` 变体引入 PICO Spatial BOM 与空间 UI 库，并在 Gradle 配置中排除了冲突的 `androidx.compose.ui` 与 `androidx.compose.foundation` 传递依赖；`compat3d` 不包含任何空间运行时依赖。

## 权限与隐私说明

- `android.permission.INTERNET`：仅在用户手动输入 HTTPS 地址并显式启用电台时使用；清单启用 `android:usesCleartextTraffic="false"` 拒绝明文流量，且 `android:allowBackup="false"` 关闭自动备份。
- `android.hardware.vr.headtracking`（仅 `spatial` 变体，`required="false"`）：声明头显空间追踪能力但非强依赖。
- **文件权限**仅限系统文档选择器或外部应用授予的单个文件读取权，无需存储、媒体库、麦克风、相机或定位权限。

## 构建与验证

### 环境要求

- **JDK**：JDK 21（编译目标字节码兼容性为 Java 17）
- **Android SDK**：`compileSdk 37`、`buildToolsVersion 37.0.0`、`targetSdk 35`
- **构建工具链**：Gradle Wrapper（9.8.2）、AGP 9.5.0、Kotlin 2.4.21、Robolectric 4.17（共享测试运行于 API 35，`compat3d` 兼容入口测试运行于 API 32）

请确保当前 shell 进程的 `JAVA_HOME` 指向 JDK 21，`ANDROID_HOME`（或 `ANDROID_SDK_ROOT`）指向已安装 SDK 37 与 Build Tools 37.0.0 的 Android SDK 目录。

**公开构建**

安装上述工具链后，`compat3d` 只需要 Google Maven 和 Maven Central 的公开依赖。在仓库根目录执行以下命令即可测试、检查和打包。

```bash
./gradlew :app:testCompat3dDebugUnitTest :app:lintCompat3dDebug :app:assembleCompat3dDebug
```

**空间构建**

`spatial` 依赖专有 PICO Spatial SDK，需取得使用授权和对应 Maven 仓库的访问权限。按以下优先级读取第一个非空地址，仅向该源请求 `com.pico.*`。省略全部配置时 Gradle 跳过此源。

1. Gradle 命令行参数 `-PpicoSpatialMavenUrl=<授权仓库地址>`。
2. 环境变量 `PICO_SPATIAL_MAVEN_URL`。
3. 未跟踪的根目录 `local.properties` 中的 `pico.spatial.maven.url=<授权仓库地址>`。

下方涉及 `spatial` 或汇总两个变体的命令需要上述配置。地址与凭据请保留在本机。

**开源预检**

在仓库根目录运行 `python3 -B tools/oss_preflight.py`（Python 3.10+、Git，离线）。退出码 0 表示通过，1 表示发现待处理项，2 表示检查未完成。`INFO-` 开头的规则提醒核对历史和本地引用。首次公开前在独立发布副本执行 `python3 -B tools/oss_preflight.py --release`，严格检查待发布历史。

可追加 `--compat-apk <兼容版 APK 路径>` 检查打包后的空间 SDK 引用，或用 `--denylist <仓外文件>` 补充本机敏感词，每行一项。

项目原创部分采用 [MIT 许可](LICENSE)。参见[依赖与素材授权](THIRD_PARTY_NOTICES.md)及[安全报告方式](SECURITY.md)。

### 常用命令

```bash
# 1. 构建双变体 Debug APK
./gradlew assembleSpatialDebug assembleCompat3dDebug

# 2. 运行双变体单元测试（含纯 JVM 契约测试、共享测试 API 35 与 compat3d 兼容入口测试 API 32）
./gradlew testSpatialDebugUnitTest testCompat3dDebugUnitTest

# 3. 汇总运行双变体 Debug Lint 检查
./gradlew lintDebug

# 4. 一次性执行构建、单元测试与 Lint（含两项显式 Debug Lint 与 lint）
./gradlew assembleSpatialDebug assembleCompat3dDebug \
  testSpatialDebugUnitTest testCompat3dDebugUnitTest \
  lintSpatialDebug lintCompat3dDebug lint
```

- **离线模式**：以上命令均支持追加 `--offline`。由于单测同时覆盖共享测试（API 35）与 `compat3d` 兼容入口测试（最低 API 32），离线运行需本机 Maven 缓存已预置 Robolectric `android-all-instrumented` 的 `12.1-robolectric-8229987-i7` 与 `15-robolectric-13954326-i7`。

- **原生验证** 运行单测时追加 `-Dpico.hostLibrary="$VIBE_PICO_HOST_LIBRARY"`，变量指向兼容当前 CPU 的 Linux 版 `libpico.so` 绝对路径。省略参数时 JVM 运行回退路径，跳过依赖宿主库的 JNI 用例。
- **切换路线** 构建或测试时追加 `-PpicoRoute=B` 启用 HOA 解码。用 `adb logcat -s PicoAcoustics` 查看引擎、路线、表校验、核心延迟和释放时的帧数对账。

### 产物与报告路径

所有路径均相对于仓库根目录：

| 产物类型 | `spatial` 变体相对路径 | `compat3d` 变体相对路径 |
| --- | --- | --- |
| Debug APK | `app/build/outputs/apk/spatial/debug/app-spatial-debug.apk` | `app/build/outputs/apk/compat3d/debug/app-compat3d-debug.apk` |
| 视觉核查截图目录（`vibe.visualDir`） | `app/build/visual-checks/testSpatialDebugUnitTest/` | `app/build/visual-checks/testCompat3dDebugUnitTest/` |
| 单元测试报告 | `app/build/reports/tests/testSpatialDebugUnitTest/index.html` | `app/build/reports/tests/testCompat3dDebugUnitTest/index.html` |
| Lint 报告 | `app/build/reports/lint-results-spatialDebug.html` | `app/build/reports/lint-results-compat3dDebug.html` |

## 真机待验项

宿主编译、Robolectric（API 35 / API 32）单元测试与 Lint 检查无法替代真实设备表现，发布前需在目标硬件上逐项实测：

1. **PICO 空间窗口与透视舞台**：验证 `DefaultWindowContainer` 初始尺寸（`1280×800 dp`）、最小缩放边界（`720×480 dp`）、透明背景裁切，以及点击 **进入透视** 和 **返回窗口** 时的播放连续性、系统日志中窗口 `minScale`/`maxScale` 不再为 `NaN`、焦点保持与视频画面恢复。
2. **双耳六轨音频与焦点管理**：实机耳机/头显扬声器听感校验，包括六轨方位分离度、长时播放无爆音杂音、系统音频焦点打断与恢复、专注结束提示音，以及睡眠最后 15 秒淡出与点击唤醒时的平滑度。
3. **本地视频与在线电台**：验证头显/平板系统文档选择器交互、常见编码本地视频的静音循环播放、不同宽高比居中裁切与异常回退，以及真实 HTTPS 电台流在断网或失效时自动切回离线音景的表现。
4. **交互体验与性能功耗**：验证射线/手势/触控点击与滑块调节精度、控制栏自动淡出与底部悬停唤醒、纯净态隐藏与点击恢复、翻页钟与动态景观长时运行、切换景观时的照片解码耗时的帧率稳定性、内存占用及发热控制。
