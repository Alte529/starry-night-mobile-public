# Starry Night（手机端 / Android）

> 一款纯离线的 Android 本地音乐播放器：本地导入歌曲、封面与歌词，后台播放、通知栏媒体卡片、桌面部件与线控一应俱全，不联网、不上传。

## 这是什么

Starry Night 手机端基于 **Capacitor 8** 搭建：Web 层（原生 HTML / CSS / JavaScript）跑在系统 WebView 里，原生 Java 负责音频播放、文件存取、后台服务、通知与桌面部件等系统能力。应用不请求在线接口，曲库与索引只存在本机私有目录。

- 包名：`com.starrynight.player`
- 平台：Android（minSdk 30 / compileSdk 36）
- 壳：Capacitor 8.7.1 + 原生 Java
- Web 层：无前端框架，原生 JS

## 功能特性

- **纯离线本地**：歌曲、封面、歌词、播放状态都存在应用私有目录，不联网、不上传。
- **本地曲库管理**：多曲库分类、曲目拖拽排序、重复导入识别、曲目封面与歌词绑定。
- **后台播放**：前台服务 + MediaSession，通知栏媒体卡片、锁屏线控 / 蓝牙键控。
- **桌面部件**：安卓桌面小部件显示当前曲目与快捷控制。
- **歌词**：LRC 解析、双语对齐，当前句与前后句软滚动切换。
- **播放体验**：顺序 / 单曲循环、3D 环绕与混响（默认关闭）、重开后恢复上次曲目与进度。
- **应用保活**：后台断线看门狗与重启自恢复。

## 目录结构

```
www/                        Web 层（界面与交互，由 WebView 加载）
  index.html
  bridge.js                 与原生桥接、播放队列、歌词与列表渲染
  parts/                    界面背景图与参考素材
android/
  app/src/main/java/com/starrynight/player/
    MainActivity.java        入口
    plugin/                 Library / Player 桥接插件
    service/                后台播放服务 MusicService
    receiver/               开机自启 / 看门狗广播
    widget/                 桌面部件 Provider
  app/src/main/res/         图标、启动图、布局、主题与部件配置
  app/src/main/AndroidManifest.xml
  gradle/                   Gradle Wrapper
```

## 构建

环境要求：Node.js 22+、JDK 21、Android SDK（platform 30 / 36，build-tools 34/35）。

```bash
npm install
npx cap sync android
cd android
./gradlew assembleDebug      # Windows: gradlew.bat assembleDebug
```

产物位于 `android/app/build/outputs/apk/debug/`。

> 说明：源码仓不含内置演示曲库；内置种子曲库仅随对应私有分发包提供，首次启动为空库时可自行导入本地音频。

## 版权与免责

- 本仓库不包含受版权保护的音乐、歌词与专辑封面；请导入你有合法来源的本地音频。
- 软件不提供在线搜歌、在线歌词下载，也不具备绕过付费或会员限制的能力。

## 许可证

ISC
