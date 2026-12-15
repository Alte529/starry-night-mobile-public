# Starry Night Mobile —— 工程现状备忘（续行用）

## 一、技术路线
- Capacitor 套壳（非 Flutter 重写、非纯网页发布），纯离线 Android，竖屏。
- appId `com.starrynight.player`，appName `Starry Night`，webDir `www`，背景 `#0b1626`。
- 版本：Capacitor **8.7.1**（core/cli/android 一致；9.x 要求 Node≥24，本机 Node22 不可用，勿升 9）。
- minSdk 30 / compileSdk 36 / targetSdk 36。

## 二、工具链（全部在 D 盘，下载件用完即清）
- JDK：`D:\android-toolchain\jdk-21`（Microsoft OpenJDK 21.0.13.1 LTS）
- SDK：`D:\android-toolchain\sdk`（platform-tools、cmdline-tools、build-tools 34.0.0/35.0.0、platforms android-30/34/36）
- Gradle：`D:\android-toolchain\gradle-home`（8.14.3 发行版 + 依赖缓存，复用不删）
- Node v22.23.2 / npm 10.9.8 / adb 1.0.41

### 构建命令基线（新开进程不继承环境变量，需显式设置）
```powershell
$env:GRADLE_USER_HOME="D:\android-toolchain\gradle-home"
$env:JAVA_HOME="D:\android-toolchain\jdk-21"
$env:ANDROID_HOME="D:\android-toolchain\sdk"
$env:ANDROID_SDK_ROOT="D:\android-toolchain\sdk"
$env:Path="$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:Path"
cd "C:\Users\Administrator\Desktop\第四稿\StarryNight-Mobile"
npx cap sync android
cd android
.\gradlew.bat assembleDebug
```
- 已知坑：① wrapper 已换腾讯云镜像、networkTimeout 120000，Maven 前置阿里云 google/central/public；② 路径含中文「第四稿」，`gradle.properties` 已加 `android.overridePathCheck=true`；③ androidx.core 1.17.0 要求 compileSdk≥36。

## 三、目录与源码
- `www/index.html`：线框主界面（内联脚本已把主键/曲目行/弹层动作交给 bridge.js）。
- `www/bridge.js`：Web 桥接层。探测 `window.Capacitor.Plugins`，无原生环境降级静态占位不报错。
- `www/parts/bg_moon_flower2.jpg`、`www/parts/ref/ring_dwg.png`。
- 原生源码 `android/app/src/main/java/com/starrynight/player/`：
  - `MainActivity.java`：`load()` 内 `registerPlugin(PlayerPlugin.class)`、`registerPlugin(LibraryPlugin.class)` 后 `super.load()`。
  - `service/MusicService.java`：MediaPlayer 内核 + MediaSessionCompat 媒体键/线控 + MediaStyle 通知 + 音频焦点 + 500ms 进度回调；队列/当前索引/重复模式（REPEAT_OFF 顺序 / REPEAT_ONE 单曲循环）；静态 instance 与静态委托方法供插件调用；`PresetReverb` 预设混响（MEDIUMROOM）随开关启用/停用，播放器重建后重新挂接。
  - `plugin/PlayerPlugin.java`：`setQueue / playTrack / togglePlay / next / prev / seekTo / setRepeat / setReverb / getState`；事件 `onState / onTrack / onEnded` 经 notifyListeners 推 Web；load() 内请求 POST_NOTIFICATIONS（API33+）。
  - `plugin/LibraryPlugin.java`：多库 `listLibraries / createLibrary / switchLibrary`；当前库 `getLibrary / stats / validate / removeTrack / pickAudio / pickCover / pickLrc / pickFolder`；SAF 选文件拷到私有目录；MediaMetadataRetriever 读元数据；每首歌独立文件夹落盘；enrich 回传 `coverData`(base64 dataURL)、`lyricText`(文本)。

## 四、已闭环（#60 原生桥接主体）
- 播放/暂停/上下曲/进度跳转/顺序 + 单曲循环。
- 音频/封面/歌词/文件夹选择（SAF），曲库持久化（私有目录 library.json）。
- 前台服务后台续播；通知栏三键媒体控件；媒体键/蓝牙/有线线控；音频焦点丢失暂停。
- Web 全量队列同步到原生（`setQueue`），切歌按索引定位，通知播放/暂停图标随状态刷新。
- **桌面原子组件（标准 AppWidget）**：`res/layout/widget_music.xml`（封面/歌名/歌手 + 上一首/播放暂停/下一首）、`res/xml/music_widget.xml`（尺寸/网格目标/可调整）、`widget/MusicWidgetProvider.java`；三键 PendingIntent 直接驱动 MusicService；切歌/播放/暂停/服务启动均刷新组件；点封面或歌名拉起主界面；Manifest 已注册 receiver（exported=true）。
- **整文件夹批量导入**：`LibraryPlugin.importFolder()` 用 DocumentFile 遍历所选目录一级子文件夹，自动找音频/封面（优先 cover-cut.png）/歌词（lyrics.lrc），拷到私有 tracks 目录并写库；`pickFolder` 回传 `{ imported, tracks }`，Web 合并重渲染并刷新统计。依赖 `androidx.documentfile:documentfile:1.0.1`。
- **静态适配与收尾**：index.html 补 viewport meta（device-width、禁缩放、viewport-fit=cover）；清理内联示例 TRACKS/未用播放状态变量；cancel 关闭弹层；stats（曲目数/占用空间）接 `Library.stats()` 回显；Service onCreate 立即 startForeground 挂占位通知，避免 Android 14+ 未及时前台化超时崩溃；PlayerPlugin 覆写 `handleOnDestroy()` 移除监听器，避免静态监听列表泄漏。
- **应用图标对齐桌面端**：桌面端无自定义品牌图标，exe 内嵌即 Electron 默认原子标（深炭圆底 `#2B2D3A`、青色三轨、三个空心圆环节点、中心青点）。已据此重做各密度 mipmap：`ic_launcher.png`/`ic_launcher_round.png`（深炭圆底+轨道）、`ic_launcher_foreground.png`（透明底轨道，置于 108dp 安全区约 76%）；adaptive 背景色 `#2B2D3A`；删除模板默认网格/机器人残留矢量。Manifest `android:icon`/`android:roundIcon` 指向 mipmap。旧默认图标已备份到 agent workspace `icon_backup_default`。
- 最近一次 `assembleDebug` BUILD SUCCESSFUL；APK 约 20.53MB；`assets/public/` 含 index.html、bridge.js、两素材；Widget 的 layout/xml/drawable 与 dex 完整进包。
- **2026-12-13 真机复测修复**：① 暂停位置回退——`pause()` 原 `dispatchState(0, durationMs)` 把位置写成 0，导致 Web 进度回 00:00、歌词跳回最前；改为传 `player.getCurrentPosition()`。② 媒体键接收器——Manifest 注册 `androidx.media.session.MediaButtonReceiver`（intent-filter MEDIA_BUTTON），Service `session.setMediaButtonReceiver(...)`，`onStartCommand` 先 `MediaButtonReceiver.handleIntent(session, intent)` 再走自定义 action，线控/蓝牙按键可进 session 回调。③ 通知封面兜底——`buildNotification` 解码曲目封面写 `setLargeIcon`（部分 ROM 不渲染 metadata albumArt）。
- **2026-12-13 后台保活 + 断线重连看门狗（#76）**：现象为退后台一段时间后被系统刷新杀掉。改动：① Manifest 服务加 `stopWithTask="false"`，划掉任务不终止播放；② `startForeground` 改三参版本显式传 `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK`，帮助系统归类媒体会话；③ 播放状态持久化到私有目录 `playback_state.json`（当前曲目/索引/进度/是否在播/重复模式），`onCreate` `restoreState()` 重建后续播到上次位置；④ 存活期 30s 心跳 `watchdogTick`，播放内核意外丢失自愈；⑤ `AlarmManager`（`setAndAllowWhileIdle`，15min）兜底 `WatchdogReceiver`，进程被彻底回收后定时拉起服务并按保存状态续播；`onTaskRemoved` 重排 Alarm。队尾自然结束 `clearState()` 清状态，不自动续播；`setQueue(-1)` 不再无条件 releasePlayer，避免冲掉恢复的播放。
- **媒体卡片/通知显示（#75，用户自验）**：vivo 控制中心/锁屏的本地音乐卡片由标准 `MediaSessionCompat` 驱动，无需接 vivo 私有 SDK；代码侧已正确注册会话/元数据/控件。不显示多为系统侧开关：允许通知、自启动/关联启动、后台高耗电、关闭智能通知/智能静默、后台卡片加锁，需在 vivo 设置核对（代码无法代劳）。
- **2026-12-13 多曲库（#78）+ 混响（#77）**：① 曲库索引 `filesDir/libraries.json`（currentId + libraries[{id,name,dir}]），每库曲目独立目录、库文件 `<dir>/library.json`；插件新增 `listLibraries / createLibrary / switchLibrary`，Web 更换曲库面板列库切换、新建曲库表单提交；旧版本根目录 `library.json` 首启自动迁移到默认库目录。② 混响：`MusicService` 持 `PresetReverb`，`onPrepared` 后挂 MEDIUMROOM 预设，`setReverb(on)` 开关启用/停用；`PlayerPlugin.setReverb` 桥接，Web 室内混响开关点击调原生。③ 3D 环绕标准 API 无空间化能力，未接原生，仅保留开关外观。`assembleDebug` BUILD SUCCESSFUL，Web 资源（bridge.js/index.html）已落包。
- **2026-12-13 进度条跳转修复（#79）**：现象为点进度条跳到较大位置后 MediaPlayer 定位回退到开头附近（FLAC/MP3 均复现）。根因：`PlayerPlugin.seekTo` 用 `call.getLong("position")` 读取位置，该 Capacitor 版本经 getLong 解析 number 失败返 0，原生收到 0 故回开头。修法：改 `call.getInt("position", 0)`（单首时长在 int 范围）；原生 `seekTo` 改用 `MediaPlayer.SEEK_CLOSEST_SYNC` 并保留旧重载兜底。真机复测：点 60% 进度条，position 正确跳到 95273ms（01:37 / 61.1%）并继续播放。
- **2026-12-13 真机复测补充**：① 通知中心媒体卡片封面/歌名/歌手/三键齐全且真机点击可控；② 媒体键 `KEYCODE_MEDIA_PAUSE/PLAY` 经 session 回调生效；③ 单曲循环 repeatMode 0↔1 双向；④ 多曲库 list/create/switch 真机通过；⑤ 冷启动 Web 回填：`refreshCurrentFromNative` 从原生会话恢复当前曲目/进度/播放态，不再回占位；⑥ Widget provider/布局/配置齐备，桌面添加需用户手动长按；⑦ SAF 导入代码路径完整，真机选文件回传待用户操作。Web 调试开关已关闭（`setWebContentsDebuggingEnabled(false)`），临时诊断日志已清。
- **当前产物（2026-12-14 02:16 出包，含 #92 事件监听修复）**：build 包 `android/app/build/outputs/apk/debug/app-debug.apk`（502.00MB，内置 17 首种子曲库：17 音频 + 17 封面 + 17 歌词 + library.json，共 52 条目）；桌面覆盖 `StarryNight-Mobile_v1.0_seed.apk`（502.00MB）与 `StarryNight-Mobile_v1.0_seed.zip`（523.20MB，内封同名 APK，Fastest 压缩）；APK SHA-256 `D39B6F24C7818EE0DE3E9457A9C20F5CA551AAD5A65C93177D8847FE01F60980`，debug 签名。`第四稿\StarryNight-Mobile_v1.0_debug.zip` 为旧源码包，未随本轮更新。

### 2026-12-14 轮次（#80–#90，已落真机包）
- **#80 移除点击高亮/反馈**：全局 tap-highlight 关闭、`user-select`/`touch-callout` 禁用；去掉点击蓝色拖影。
- **#81 列表拖拽排序并持久化**：长按 ghost 浮层跟手、边缘自动滚、`commitReorder()` 调原生 `reorderTracks` 写索引；reject 时 `loadLibrary()` 回滚磁盘真实顺序。真机反转 17 首写回，杀进程重开读回顺序一致；用户上手确认合格。
- **#82 禁用拖拽文本选择/复制菜单**：长按不再选中文件名、弹复制框。
- **#83 ghost 实时跟手**：拖拽浮层跟随手指，非延迟占位。
- **#84 播放记录留存**：重开后恢复上次曲目/索引/进度；冷启动 `refreshCurrentFromNative` 回填，不再回占位。
- **#85 修复拖拽占用后列表无法滚动**：普通上下滑恢复正常滚动。
- **#86 主键/循环键动画重设计**：主键 morph + 呼吸发光；循环键旋转 + 高亮。
- **#87 拖拽热区限定封面**：仅长按封面图可拖拽排序；点歌名/空白处不触发拖拽。
- **#88 启动黑屏淡入**：`.boot-mask` 全屏纯黑（z999/opacity1/transition .8s），双 rAF 提交后渐隐，900ms 后移除；2.5s 兜底 reveal；原生 WebView 背景 `#0b1626`。早期一段 WebView 冷启动合成黑帧属历史既有现象，非黑罩引入。
- **#89 持久化加固**：① `LibraryPlugin.writeJsonFile()` 原子写（`.tmp`+`getFD().sync()`+`Files.move` 原子改名，不支持 ATOMIC_MOVE 时退化 copy 替换并清临时文件）；② `readIndex()` 解析失败保留磁盘原文件不二次覆盖，返回内存默认索引；③ 重排失败回滚。
- **#90 循环模式持久化 + 高亮回填 + 稳定性复测**：`MusicService.setRepeatMode()` 末尾 `saveState()` 落盘并 `dispatchState()` 回推；`saveState()` 改原子写；Web `updateState()` 读 `s.repeatMode` 同步 `repeatMode` 变量并 toggle 循环键 `.on`。真机复测：`setRepeat(1)`→`getState()` `repeatMode:1`、按钮高亮；杀进程重开读回 `repeatMode:1`、`.on` 保留、17 首/标题/进度/选中行（`data-row` 与原生 `index` 一致）留存；连续切 5 首、反复进出 App 3 轮，无 FATAL/ANR。测试状态已恢复顺序播放（repeatMode 0）。
- **#92 修复事件监听早期被吞导致进度/按键/歌词卡住**：现象为原生播放正常（position 持续增长），但 Web 主键图标不翻、进度/歌词不动；原生日志 `Notifying listeners for event onState` 紧接 `No listeners found`。根因：bridge.js 在 bridge 握手完成前就 `addListener`，监听被早期丢弃；命令式 `getState` 往返成功后通道才就绪。修法：① `subscribe()` 改为可重入 `registerEvents()`，先 `removeAllListeners()` 清旧再登记（不叠加）；② 启动不再立即订阅，改在 `loadLibrary()` 命令式往返成功后调用；③ `init()` 末尾 1.6s 兜底重订阅一次。命令式 500ms 轮询 `pollState()` 保留作双保险。真机复测：4 秒收到 7 次 `onState` 回调（事件通道重新被原生收录）；进度走动、切歌标题/选中行与原生 index 一致、暂停/恢复图标类正确翻转、歌词随进度推进到正文。`setWebContentsDebuggingEnabled(false)` 已随本轮 clean 编译落包。
- **#94 修复重启后状态栏媒体卡片/会话不恢复**：现象为手机重启（非调试、未连 adb）后状态栏不显示歌曲播放。根因：Manifest 无 `BOOT_COMPLETED` 接收器；重启后 AlarmManager 已设闹钟被系统清空，看门狗无法兜底，`MusicService`/`MediaSessionCompat`/通知不自动拉起，媒体卡片自然不显示。修法：① 新增 `receiver/BootReceiver.java`，监听 `BOOT_COMPLETED` + `LOCKED_BOOT_COMPLETED`，存在持久化状态时 `startForegroundService` 拉起服务，服务 `restoreState()` 恢复上次曲目/进度/播放态并重建会话与通知；无可恢复状态不拉起，避免空挂前台通知；② Manifest 注册 BootReceiver（exported=true）并补 `RECEIVE_BOOT_COMPLETED` 权限。`gradlew clean assembleDebug` BUILD SUCCESSFUL，aapt 核验 Manifest 已合并权限与两个接收器；dex 核验 `BootReceiver` 已编入 classes7.dex。**已出桌面 V2 包人工验证**：`StarryNight-Mobile_V2_seed.apk`（501.97MB，SHA-256 `F1726E236D860F03D8BFBC94D38F6F09FC838154F8C86CDB2C8CD8FCEBEFA895`）及同名 `.zip`；旧包保留为 `V1_seed`（#92，不含本修复）。人工验证点：装机→重启手机→状态栏/控制中心媒体卡片是否自动出现、上次曲目与进度是否恢复；系统侧前提：手机给 App 放行自启动、首次打开允许通知。
- **#95 修复播放后通知栏媒体卡片不显示**：人工装 V2 后播放歌曲，通知中心无 App 媒体卡片（仅系统 USB 通知）。排查：① 通知权限申请原在 `PlayerPlugin.load()`，插件 load 时机可能早于 Activity attach，`getActivity()` 为 null 导致权限申请被静默跳过，Android 13 默认通知关闭；② 通知渠道原 IMPORTANCE_LOW，部分 OriginOS 归入次要列表。修法：MainActivity `onResume` 兜底复查并申请通知权限（Activity 必然就绪）；PlayerPlugin 新增 `getNotificationPermission`（回传 granted/denied/neverAskAgain）与 `openNotificationSettings`（跳系统 App 通知设置页）；渠道重要度调为 IMPORTANCE_DEFAULT、允许角标、振动置 0；前端 bridge.js 启动后查权限，被拒且不再询问时弹出提示条，按钮跳设置。`cap sync` + clean 编译 BUILD SUCCESSFUL；dex 核验新方法编入 classes8.dex、BootReceiver 在 classes7.dex；种子库 52 条目（17 音频+17 封面+17 歌词）完整。**已出桌面 V3 包人工验证**：`StarryNight-Mobile_V3_seed.apk`（501.97MB，SHA-256 `D5286B95458D99678BA34907C661D32F171839FD2CD7DDD6BE2CC51E54B513C0`）及同名 `.zip`。注意：若 OriginOS 在"通知管理"里把本 App 通知整体关闭，代码侧无法代开，需人工在设置放行。
- **#96 修复通知权限提示条开启后残留不消失**：状态栏卡片已正常显示，但跳系统设置确认通知开启后，返回 App 提示条不自动收起。根因：提示条仅在启动时查一次权限，从设置返回后未复查。修法：前端 `refreshNotificationPermission()` 已授权即移除提示条、被拒则补；监听 `visibilitychange` 回前台复查；函数挂 `window.refreshNotificationPermission`，原生 `MainActivity.onResume` 通过 `evaluateJavascript` 主动通知前端复查（双保险，覆盖 WebView 不触发 visibilitychange 的情况）。`cap sync` + clean 编译 BUILD SUCCESSFUL；dex 核验 `notifyWebRefresh`(classes6)/BootReceiver(classes7)/权限方法(classes8) 编入，种子库 52 条目完整。**已出桌面 V4 包人工验证**：`StarryNight-Mobile_V4_seed.apk`（501.97MB，SHA-256 `38C29554931367201004299637F2A5450019B4BD0AE63B4D06BA19F31E3E7832`）及同名 `.zip`。
- **#97 实测四项修复**：
  ① **歌词双语配对**：原解析把原文/翻译当独立行拆散，仅显 3 行。重写 `parseLrc`：识别日文假名/拉丁为原文、纯汉字无假名作中文翻译，按行序相邻配对（译句时间戳可晚数十秒，不按时间窗口），meta 标题/词曲/版权行过滤；`renderLrc` 布局为 上一句原文 / 当前原文主行 / 当前翻译副行(原文下方) / 下一句原文，无翻译时副行隐藏。Node 实测 5 句日中配对正确。
  ② **列表循环**：`onCompletion` 原队尾暂停结束；改为非单曲循环时直接 `next()`，由 `next()` 首尾环绕回第一首，实现顺序列表循环。
  ③ **背景月亮两侧留黑**：竖屏预览(1125×2436)背景图整宽铺满、两侧无黑边；真机若仍见深色空区，需顶部截图定位（clip 弧线/封面裁切比例）。
  ④ **顶部白色遮挡**：白底 splash 启动背景替换为深色纯色 drawable `bg_launch.xml`(#0b1626)；NoActionBarLaunch 状态栏/窗口背景透明；MainActivity `applyEdgeToEdge()` 状态栏透明、内容延伸顶部、浅色图标。
  `cap sync` + clean 编译 BUILD SUCCESSFUL；种子库 52、bg_launch.xml、bridge.js 配对逻辑、原生回调均核验进包。**已出桌面 V5 包**：`StarryNight-Mobile_V5_seed.apk`（501.97MB，SHA-256 `88DF7D976C9A86472613E5E9694842E6042A29617784D06F1F7E789A84CDE795`）及同名 `.zip`。

### 2026-12-14 轮次（图标搁置 + V6 重出包）
- 图标重绘未定稿，未替换进 `res/mipmap`，包内仍为旧原子图标；Web/原生代码相对 V5 无功能改动，本轮按最新 www（bridge.js 16:05 / index.html 16:15）clean 全量重出包。
- `cap sync` + `gradlew clean assembleDebug` BUILD SUCCESSFUL；核验 public 资源齐全，种子库 17 音频 + 17 封面 + 17 歌词；`setWebContentsDebuggingEnabled(false)` 保持关闭。
- **桌面 V6 包**：`StarryNight-Mobile_V6_seed.apk`（501.98MB，SHA-256 `AE387FC55B193E5AEE21709BE442B6635A87F75E94EDD2D0023109F1CD13462F`）及同名 `.zip`（523.2MB，Fastest 压缩）；debug 签名。

### ⚠ 出包前必须处理
- ~~MainActivity.java 第 22 行调试开关~~：已改回 `setWebContentsDebuggingEnabled(false)`（#92 随 clean 编译落包），出包前核对保持 false 即可。

## 五、未闭环 / 待办
1. **音效（部分落地）**：室内混响已通过原生 `PresetReverb`（MEDIUMROOM 预设）挂到播放器音频会话，并与设置开关桥接；**3D 环绕**标准 MediaPlayer 无空间化 API，真环绕需换 ExoPlayer/AudioProcessor 或 Oboe 重建声道，当前保留开关外观、未接原生，属已知限制。
2. **多曲库（已实现）**：原生支持多库索引 `libraries.json`，每库独立目录（默认 `tracks`，新库 `tracks_<id>`）；`listLibraries / createLibrary / switchLibrary` 已落地，Web 更换/新建弹窗接真实数据。旧包根目录 `library.json` 首启自动迁移到默认库目录。
3. **vivo 私有原子组件 SDK**：当前走标准 AppWidget（vivo OriginOS 桌面可长按添加）；若需 vivo 专属大组件/专属样式，需接 vivo 组件 SDK，当前无该 SDK 接入条件。
4. **#62 适配性核查与功能完整测试**：真机（iQOO Neo10 Pro+ / Android14）复测进行中。已通过：安装启动无崩溃、界面缩放适配、菜单/设置弹窗、17 首曲库读取渲染、时长回填、列表滚动、播放/暂停/继续、上下曲遍历、进度跳转（#79 修复）、切歌信息同步、通知卡片封面+三键可控、媒体键回调、单曲循环双向、多曲库列表/新建/切换、Web 冷启动回填、后台会话保留。待用户侧：桌面 Widget 添加与刷新、线控/蓝牙外设按键、锁屏媒体控件、SAF 导入回传、混响听感、后台回收看门狗拉起、大字/分辨率边界。
5. **release 包**：尚未出 release APK/AAB；签名方案待定。
6. 重复导入去重/同名覆盖提示未做；getLibrary 一次回传全部封面 base64，曲目多时体积偏大，后续可改按需加载。
7. 固定画布 1125×2436px 的响应式改造未做：真机不同分辨率/大字模式下是否溢出、错位、状态栏遮挡，待接入设备后实测，必要时再改相对布局。

## 五·补、安全封闭加固（#74，2026-12-13）
审计范围：Manifest / capacitor.config / MainActivity / 两个原生插件 / Service / FileProvider / Web 层脚本，全局扫描硬编码凭据、远程地址、外链、本地存储。

**已加固（改动已落二进制包并经 aapt 核对）**：
1. `allowBackup=false`：禁止 adb backup / 换机备份把私有曲库、歌词、封面导出。
2. `usesCleartextTraffic=false` + 新增 `res/xml/network_security_config.xml`（`base-config cleartextTrafficPermitted="false"`，无 domain 例外）：禁一切明文 HTTP。
3. **移除 INTERNET 权限**：纯离线，Web 层无 fetch/XHR/外链，无网络通信面。
4. **移除未使用的 FileProvider 与 `file_paths.xml`**：代码 0 处 `getUriForFile`/导出调用，原 `external-path="."` 暴露面一并去掉；包内剩余 provider 仅为 androidx.startup.InitializationProvider。
5. MainActivity `lockDownWebView()`：显式 `setAllowFileAccess(false)`、`setAllowContentAccess(false)`、`setAllowFileAccessFromFileURLs(false)`、`setAllowUniversalAccessFromFileURLs(false)`；`WebView.setWebContentsDebuggingEnabled(false)`。本地资源经 Capacitor 本地服务器（localhost）提供，不依赖 file:// 磁盘访问。
6. 复核通过：Web 层无 eval / window.open / 跳转 / XMLHttpRequest / fetch / localStorage / cookie / indexedDB / 外链资源；曲库与索引存私有 `filesDir`，其他应用不可读；MusicService、Library 相关组件 `exported=false`；自有 Java/JS 无硬编码 api_key/secret/password/token/远程端点（唯一 token 命中为 MediaSession sessionToken，非凭据）；插件文件路径均限定私有目录，无越权读文件。

**保留的导出组件（Android 标准必需）**：MainActivity（启动器入口）、MusicWidgetProvider（桌面组件由系统访问）、MediaButtonReceiver（媒体键标准分发，仅处理 session 命令，不回传数据）。

**待真机复核（设备当前未连接）**：加固后冷启动不白屏、不崩溃；播放/暂停/上下曲/进度跳转正常；前台后台通知卡片与三键保留；SAF 选音频/封面/歌词/文件夹流程可用；后台续播与 Widget 刷新不受影响。

**隐私可选项（本轮未动，需权衡）**：`READ_MEDIA_AUDIO/IMAGES` 理论上 SAF 按 URI 授权可移除，但 Android 13+ 文件选择枚举依赖该权限，保守保留；如后续走纯 SAF 选择器可再评估收紧。

## 六、条目结构
- 落盘：文件夹名「歌手 - 歌名」，内含同名音频、`cover-cut.png`、`lyrics.lrc`。
- Web/原生条目：`{ id, title, artist, duration, cover, src, lyric }`；enrich 后附加 `coverData`、`lyricText`。
- 原生 `src/cover/lyric` 均为相对私有 filesDir 的路径，Service 用 `new File(getFilesDir(), rel)` 解析；WebView 不直接读私有文件，封面走 base64 dataURL、歌词走文本回传。

## 七、已知死路 / 否决项
- Capacitor 9.x：CLI 要求 Node≥24，Node22 直接 fatal；固定 8.7.1，勿重装 9。
- 本机 GUI 桌面接管通道不可用（RDP 516 / main 超时）；无设备时不要重试接管。
- 纯浏览器预览（无 Capacitor 全局）时 bridge.js 降级静态占位，不报错。
