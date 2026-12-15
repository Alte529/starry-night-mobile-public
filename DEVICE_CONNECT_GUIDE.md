# 手机连接规范操作指南（本机调试专用）

> 用途：仅用于把本机编译的 Starry Night debug 包装到自己的 Android 手机上做功能验证。
> 原则：**只读调试、不改动手机其他软件、不读取/导出任何个人数据、全程离线、不留残留**。
> 本机环境：Windows 10.0.22621；adb 1.0.41（platform-tools 37.0.3）；JDK 21；工程根 `C:\Users\Administrator\Desktop\第四稿\StarryNight-Mobile`。

## 一、安全红线（必须遵守）
- **不读取个人数据**：不拉取相册、联系人、短信、通话记录、文件管理、聊天记录；不执行 `adb pull` 导出手机内容。
- **不改手机系统**：不刷机、不解锁 Bootloader、不刷分区、不改系统设置、不清用户数据、不卸载手机上原有 App。
- **不动其他 App**：只安装/调试本应用 `com.starrynight.player`，不碰手机上任何第三方应用的数据。
- **全程离线**：不联网上传音乐、封面、歌词或设备信息；adb 仅走本地 USB（无线调试也仅限同一局域网回环，不做远程连接）。
- **不使用第三方工具**：不用手机助手、刷机精灵、各类“一键”工具；只使用本机 SDK 自带的 `adb`。
- **用毕即清**：调试结束卸载本应用（如不需要保留），并撤销 USB 调试授权或关闭开关。

## 二、本机环境速查
| 项 | 值 |
|---|---|
| adb 路径 | `D:\android-toolchain\sdk\platform-tools\adb.exe` |
| JAVA_HOME | `D:\android-toolchain\jdk-21` |
| ANDROID_HOME | `D:\android-toolchain\sdk` |
| 应用包名 | `com.starrynight.player` |
| debug APK | `android\app\build\outputs\apk\debug\app-debug.apk`（工程根下） |
| 最低系统 | Android 11（API 30） |

> 新开的 PowerShell 进程不会自动继承环境变量，每条命令前先执行下面的初始化块：
```powershell
$env:JAVA_HOME="D:\android-toolchain\jdk-21"
$env:ANDROID_HOME="D:\android-toolchain\sdk"
$env:ANDROID_SDK_ROOT="D:\android-toolchain\sdk"
$env:Path="$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:Path"
```

## 三、连接前准备（手机侧，vivo / OriginOS / Funtouch）
1. **打开开发者选项**：设置 → 更多设置 → 关于本机 → 连续点击「版本号」7 次，提示“已处于开发者模式”。
2. **打开 USB 调试**：设置 → 更多设置 → 开发者选项 → 打开「USB 调试」。
3. **允许安装**：同页打开「USB 安装」；若有「USB 调试（安全设置）」也一并允许（仅安装本调试包需要）。
4. **数据线要求**：用**能传数据的原装/正规数据线**（部分附赠线只能充电），手机直连电脑 USB 口，不经过 Hub。
5. **USB 模式**：插线后通知栏若可选择 USB 用途，选「传输文件 / MTP」；不要停在“仅充电”。

## 四、标准连接步骤
1. 数据线连接手机与电脑。
2. 手机弹出「是否允许 USB 调试？」→ 勾选「一律允许使用这台计算机进行调试」→ 确定。
   - 没弹窗：拔掉重插；或在开发者选项里撤销 USB 调试授权后重新打开。
3. 电脑侧核对设备是否识别：
```powershell
adb devices -l
```
4. 输出中应看到一行设备，格式为 `序列号  device  型号 …`。状态为 `device` 才算连接成功；`unauthorized` 需回手机授权；`offline` 见第六节排查。

## 五、允许执行的调试命令
> 以下命令只作用于本应用，不读取个人数据。路径以工程根 `StarryNight-Mobile` 为基准。

### 1. 安装 / 覆盖安装 debug 包
```powershell
adb install -r "android\app\build\outputs\apk\debug\app-debug.apk"
```
- `-r`：覆盖安装，保留已导入曲目；首次安装可省略。
- 输出 `Success` 即安装完成。

### 2. 启动应用
```powershell
adb shell monkey -p com.starrynight.player -c android.intent.category.LAUNCHER 1
```

### 3. 查看实时日志（排查崩溃/报错）
```powershell
adb logcat -v time --pid=$(adb shell pidof com.starrynight.player)
```
- 只看本应用进程；不抓取其他 App 日志。
- 中断按 `Ctrl + C`。

### 4. 查看应用是否在运行 / 设备基础信息
```powershell
adb shell pidof com.starrynight.player
adb shell getprop ro.build.version.release
adb shell getprop ro.product.model
```

### 5. 卸载本应用（用毕清理）
```powershell
adb uninstall com.starrynight.player
```
- 卸载即移除本应用及其私有目录；不影响手机其他软件与数据。

## 六、故障排查
| 现象 | 处理 |
|---|---|
| `adb devices` 列表为空 | 换数据线 / 换 USB 口；确认 USB 调试已开；通知栏切到 MTP；重新拔插。 |
| 状态 `unauthorized` | 回手机点「允许」调试授权；必要时开发者选项→撤销 USB 调试授权，重插后重新授权。 |
| 状态 `offline` | `adb kill-server` 后重新 `adb start-server`，再拔插；仍异常则重启手机和 adb。 |
| 安装报 `INSTALL_FAILED_VERIFICATION_FAILURE` | 开发者选项中关闭“允许安装未知来源应用”的校验拦截，或确认 USB 安装已开。 |
| 识别不到设备 | 检查 Windows 设备管理器有无黄色感叹号的 ADB 设备；驱动由 SDK platform-tools 提供，勿装第三方手机助手。 |
| 无线调试（Android 11+ 备选） | 手机与电脑同一 Wi-Fi，开发者选项→无线调试→配对码配对；仅用于本机调试，不做远程端口转发。 |

## 七、调试完成收尾
1. 如需保留测试包：留在手机即可；不需要则 `adb uninstall com.starrynight.player`。
2. 手机侧：开发者选项 → 撤销 USB 调试授权；或直接关闭「USB 调试」开关。
3. 拔下数据线。
4. 电脑侧不保留任何从手机导出的数据；本工程内仅含自编译安装包与源码。

## 八、禁止事项（明确不做）
- ❌ 读取、备份、导出手机相册/联系人/短信/文件/聊天记录。
- ❌ 刷机、解锁、改系统分区、重置手机、清除手机数据。
- ❌ 安装或运行手机上原有应用的修改版、外挂、破解工具。
- ❌ 把调试端口暴露到公网、做远程控制或端口转发。
- ❌ 在未授权情况下连接他人设备。
